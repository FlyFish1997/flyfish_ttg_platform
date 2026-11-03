<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ApiError } from '../../../api/client'
import { campaignApi, campaignCharacterApi, npcApi } from '../../../api/endpoints'
import type { CampaignCharacterView, CampaignView, NpcCharacterView } from '../../../api/types'
import { dict } from '../../../stores/dict'
import { auth } from '../../../stores/auth'
import PositionDialog from '../../../components/position/PositionDialog.vue'
import CharacterAbilitiesPanel from '../../../components/character/CharacterAbilitiesPanel.vue'
import CharacterItemsPanel from '../../character/CharacterItemsPanel.vue'
import { levelUpLabel, professionLevelUpLabel } from '../../character/progressDisplay'

/**
 * 战役角色卡（店家侧，契约 §18 + **批次 31 · §38.8 的两个店家入口**）。
 *
 * 三条口径写死在界面上（都是 §18 冻结的，不是我发明的规则）：
 * 1. **店家只放自己名下的 NPC 卡**（R3 / §18.3）：下拉只列 `npcApi.listMine()` 里**已启用**的卡
 *    （`status === 'ACTIVE'`；草稿卡直接加会 `40902`，所以根本不给选）；
 * 2. **加卡不报错、只降级**（R6）：同战役已有在用卡、或这张卡在别的未结束战役里在用 →
 *    响应里的 `status` 是 `INACTIVE`。界面**照响应显示**，并给一句"为什么"，不自己猜；
 * 3. **启停只有卡主能做**（R9）：不是卡主 → `40302`。**玩家的卡一律不给按钮**——
 *    界面不该摆一个必然被拒的按钮。
 *
 * 批次 31（§38.8 第二段）在本页补两个**店家 / 管理员**入口（不新增路由）：
 * - **恢复可战斗**（`POST .../restore-combat`，§38.3 第 4 个新端点）：只对「不可战斗」的行出现；
 * - **经验补发**（`POST .../exp`，§38.3 第 5 个新端点）：数量 + 原因。
 *   批次 38（§45.6）起数量**只能是正整数**（`≤ 0` → `40000`，不再有「扣经验」语义）；
 *   回执同时显示升级结果（`levelsGained` / `professionLevelsGained`，§45.3 ② / §45.4）。
 *
 * 批次 34（§41.6 / D56）再补两个**战斗外**入口（本页 = 已固定战役，所以直接传 `campaignId` +
 * 该行的 `campaignCharacterId` 进面板）：
 * - **战斗外施放**：打开天赋 / 技能面板，可把主动技能施放到本战役**任意在用卡**（角色状态生成到目标卡）；
 * - **战斗外使用**：打开物品面板，可用本卡持有的消耗品治疗本战役**任意在用卡**（物品仍从本卡扣）。
 */
const route = useRoute()
const router = useRouter()

const campaignId = computed(() => String(route.params.campaignId ?? ''))
const isShop = computed(() => auth.isShop.value)
const myUserId = computed(() => auth.state.user?.userId ?? '')

const campaign = ref<CampaignView | null>(null)
const rows = ref<CampaignCharacterView[]>([])
const myNpcs = ref<NpcCharacterView[]>([])

const loading = ref(false)
const acting = ref(false)
const errorText = ref('')
const npcError = ref('')

const addCharacterId = ref('')
/** 最近一次「加卡」的响应（降级提示要用它 —— 不猜，看 `status`）。 */
const lastAdded = ref<CampaignCharacterView | null>(null)
const addedHint = ref('')

/** 站位面板（批次 26 · §33.4 / D16）：只给自己的 NPC 卡放位；玩家卡由玩家自己的页面处理。 */
const positionVisible = ref(false)
const positionCharacterId = ref('')
const positionCharacterName = ref('')

// ---------- 批次 31 · §38.8：恢复可战斗 / 经验补发（店家 / 管理员入口） ----------
/** 最近一次「恢复可战斗」的结果提示（持久显示，不靠一闪而过的 message）。 */
const restoreHint = ref('')
/** 经验补发弹窗：目标行 + 数量（**正整数**，批次 38 起无「扣经验」）+ 原因。 */
const expVisible = ref(false)
const expRow = ref<CampaignCharacterView | null>(null)
const expAmount = ref<number | undefined>(undefined)
const expReason = ref('')
const expSubmitting = ref(false)
/** 最近一次经验补发的回执（`expNow` 来自 `ExpAdjustView`——列表视图本身不带经验字段）。 */
const expHint = ref('')

// ---------- 批次 34（§41.6 / D56）：战斗外施放 / 使用（固定本战役 + 施放者行 ID） ----------
//
// 本页本来就在某个战役下，所以直接把它作为**固定战役**传给两个面板：目标候选只取本战役在用卡，
// 战役内端点需要的 `campaignCharacterId`（施放者在本战役的行）就是表格这一行。
const abilitiesVisible = ref(false)
const abilitiesRow = ref<CampaignCharacterView | null>(null)
const itemsVisible = ref(false)
const itemsRow = ref<CampaignCharacterView | null>(null)

function openAbilities(row: CampaignCharacterView): void {
  abilitiesRow.value = row
  abilitiesVisible.value = true
}

function openItems(row: CampaignCharacterView): void {
  itemsRow.value = row
  itemsVisible.value = true
}

/** 物品面板要显式传卡类别（NPC / PLAYER）：`T_CHARACTER.character_kind` 由后端派生，不猜。 */
function characterKindOf(row: CampaignCharacterView | null): 'PLAYER' | 'NPC' {
  return row?.characterKind === 'PLAYER' ? 'PLAYER' : 'NPC'
}

function openPosition(row: CampaignCharacterView): void {
  positionCharacterId.value = row.characterId
  positionCharacterName.value = row.characterName ?? ''
  positionVisible.value = true
}

/** 已启用的、我名下的 NPC 卡（草稿卡加不进战役：R4 → `40902`）。 */
const selectableNpcs = computed(() => myNpcs.value.filter((n) => n.status === 'ACTIVE'))

const availableNpcs = computed(() => selectableNpcs.value.filter((n) => !addedCharacterIds.value.has(n.characterId)))

const addedCharacterIds = computed(() => new Set(rows.value.map((r) => r.characterId)))

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '参数不合法：放卡必须带 characterId；经验补发的 amount 必须是「大于 0 的整数」（批次 38 · §45.6：≤ 0 → 40000，不再支持扣经验）'
    case 40300:
      return '需要店家（或管理员）账号才能做这个操作'
    case 40302:
      return '不是这张卡的卡主——店家只能放自己名下的 NPC 卡，玩家的卡由玩家自己在「我的战役」里放'
    case 40406:
      return '角色卡不存在，或它的类别不是已知的两种（NPC / 玩家角色）'
    case 40411:
      return '战役不存在，或你不是它的店家 / 成员'
    case 40414:
      return '目标不是这个战役的角色卡（恢复可战斗 / 经验补发都要求目标在本战役里）'
    case 40902:
      return '当前状态不允许这个操作：卡必须是「已启用」（草稿卡请先启用），已完结 / 已取消的战役只能看'
    case 40919:
      return '这张玩家卡已在另一个未结束的战役里在用（校验 14）'
    case 40920:
      return '这张卡已经在这个战役里了（同一张卡同一战役只有一行）'
    case 40921:
      return '这个战役里你已有一张在用的卡（校验 19）'
    // ⚠️ 刻意**没有** `40955`（批次 70 · 契约 §69.5 / 业务规则 §27，拉卡被禁用清单拦）：
    // 后端的 message 已经带了卡名与命中的技能 / 天赋 / 物品名字，自己造文案等于把信息丢掉。
    // 走 `default` → `errText` 的「直接用 e.message」那一支（与玩家侧 MyCampaignView 同一口径）。
    default:
      return ''
  }
}

function errText(e: unknown): string {
  if (e instanceof ApiError) {
    const hint = hintOf(e.code)
    return `${e.message}（错误码 ${e.code}）${hint ? '，' + hint : ''}`
  }
  return e instanceof Error ? e.message : '操作失败，请稍后再试'
}

function fail(e: unknown): void {
  errorText.value = errText(e)
  ElMessage.error(errorText.value)
}

function fmtDateTime(v: string | null | undefined): string {
  return v ? new Date(v).toLocaleString() : '—'
}

/** 只有「我的 NPC 卡」这一行的卡主是我：不是卡主的行不给启停按钮（后端 `40302`）。 */
function canToggle(row: CampaignCharacterView): boolean {
  return row.characterKind === 'NPC' && row.ownerUserId !== null && row.ownerUserId === myUserId.value
}

const rowViews = computed(() =>
  rows.value.map((r) => ({
    ...r,
    kindLabel: dict.label('CHARACTER_KIND', r.characterKind) || '—',
    ownerLabel: r.ownerNickname ?? '（无昵称）',
    statusLabel: dict.label('CAMPAIGN_CHARACTER_STATUS', r.status),
    statusStyle: tagStyle('CAMPAIGN_CHARACTER_STATUS', r.status),
    combatLabel: r.combatStatus ? dict.label('CAMPAIGN_COMBAT_STATUS', r.combatStatus) : '—',
    combatStyle: r.combatStatus ? tagStyle('CAMPAIGN_COMBAT_STATUS', r.combatStatus) : {},
    statusCode: r.status,
    canToggle: canToggle(r),
    /**
     * 批次 34（§41.6）：战斗外施放 / 使用入口。**只对「我名下 + 在用」的卡出现**——
     * 面板的读接口（能力 / 物品清单）按**卡主**判（非卡主 `40302`），别的卡连面板都读不出来；
     * 但**目标**可以是本战役任意在用卡（目标卡主不设限，§41.3 权限细则）。
     */
    canCampaignUse: r.status === 'ACTIVE' && r.ownerUserId !== null && r.ownerUserId === myUserId.value,
    /**
     * 「恢复可战斗」（§38.3）只对**不可战斗**的行出现：可战斗时后端是幂等 200，
     * 摆一个点了也不改变状态的按钮等于骗人。
     */
    canRestore: r.combatStatus === 'UNFIGHTABLE'
  }))
)

function tagStyle(dictType: string, code: string | null | undefined): Record<string, string> {
  const color = dict.color(dictType, code)
  return color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
}

function npcLabel(n: NpcCharacterView): string {
  return `${n.characterName}（${dict.label('CHARACTER_STATUS', n.status)}）`
}

async function loadNpcs(): Promise<void> {
  npcError.value = ''
  try {
    myNpcs.value = (await npcApi.listMine()) ?? []
  } catch (e) {
    myNpcs.value = []
    npcError.value = `读不到我名下的 NPC 卡列表，放卡下拉会是空的：${errText(e)}`
  }
}

async function loadRows(): Promise<void> {
  try {
    rows.value = (await campaignCharacterApi.list(campaignId.value)) ?? []
  } catch (e) {
    rows.value = []
    fail(e)
  }
}

async function loadAll(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    campaign.value = await campaignApi.get(campaignId.value)
    await Promise.all([loadRows(), loadNpcs()])
  } catch (e) {
    campaign.value = null
    rows.value = []
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

/** 放卡：状态由服务端定（R6）——**照响应的 `status` 显示**，降级要说得出原因。 */
async function doAdd(): Promise<void> {
  const characterId = addCharacterId.value
  if (!characterId) {
    ElMessage.warning('请先在下拉里选一张我名下的、已启用的 NPC 卡')
    return
  }
  acting.value = true
  errorText.value = ''
  addedHint.value = ''
  lastAdded.value = null
  try {
    const added = await campaignCharacterApi.add(campaignId.value, characterId)
    lastAdded.value = added
    if (added.status === 'INACTIVE') {
      addedHint.value =
        `「${added.characterName ?? characterId}」已加入，但当前为「已停用」` +
        '（本战役已有在用卡，或这张卡在别的未结束战役里在用）——要用它在战斗里上场，请先停用同战役的其他在用卡再点「启用」。'
      ElMessage.warning(addedHint.value)
    } else {
      addedHint.value = `「${added.characterName ?? characterId}」已加入，状态：${dict.label('CAMPAIGN_CHARACTER_STATUS', added.status)}`
      ElMessage.success(addedHint.value)
    }
    addCharacterId.value = ''
    await loadRows()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

async function doToggle(row: CampaignCharacterView): Promise<void> {
  acting.value = true
  errorText.value = ''
  addedHint.value = ''
  try {
    const updated =
      row.status === 'ACTIVE'
        ? await campaignCharacterApi.deactivate(campaignId.value, row.campaignCharacterId)
        : await campaignCharacterApi.activate(campaignId.value, row.campaignCharacterId)
    ElMessage.success(`「${updated.characterName ?? row.characterName ?? row.characterId}」现在${dict.label('CAMPAIGN_CHARACTER_STATUS', updated.status)}`)
    await loadRows()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

function confirmToggle(row: CampaignCharacterView): void {
  const next = row.status === 'ACTIVE' ? '停用' : '启用'
  void ElMessageBox.confirm(
    `确定${next}「${row.characterName ?? row.characterId}」吗？${next === '停用' ? '停用后这张卡不能再加进战斗的参战名单。' : '启用前会校验：本战役你只能有一张在用卡，且这张卡不能在别的未结束战役里在用。'}`,
    '请确认',
    { type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消' }
  )
    .then(() => doToggle(row))
    .catch(() => undefined)
}

// ---------- 批次 31 · §38.3 第 4 / 5 个新端点：恢复可战斗 / 经验补发 ----------

/**
 * 恢复可战斗（店家手动，§38.3）：置 `combat_status = FIGHTABLE`，且**当前生命值 ≤ 0 时置 1**
 * （否则派生规则会立刻再判不可战斗）。已经是可战斗 → 幂等 200；写操作日志 `BATTLE_COMBAT_RESTORE`。
 */
async function doRestoreCombat(row: CampaignCharacterView): Promise<void> {
  restoreHint.value = ''
  acting.value = true
  errorText.value = ''
  try {
    const updated = await campaignCharacterApi.restoreCombat(campaignId.value, row.campaignCharacterId)
    restoreHint.value =
      `「${updated.characterName ?? row.characterName ?? row.characterId}」已恢复为` +
      `${dict.label('CAMPAIGN_COMBAT_STATUS', updated.combatStatus) || updated.combatStatus}` +
      '（生命值 ≤ 0 时已置为 1；操作已写日志 BATTLE_COMBAT_RESTORE）'
    ElMessage.success(restoreHint.value)
    await loadRows()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

function openExpDialog(row: CampaignCharacterView): void {
  expRow.value = row
  expAmount.value = undefined
  expReason.value = ''
  expHint.value = ''
  expVisible.value = true
}

/**
 * 经验补发（§38.3，批次 38 · §45.6 收紧）：`amount` 必须是**大于 0 的整数**（`≤ 0` → `40000`）。
 * 后端在**同一事务**里写经验 + 自动升级（两轨）+ 重算上限；响应 `ExpAdjustView` 带升级结果。
 * 回执 = 「补发量 + 现在经验 + 等级/职业等级的升级结果」（§45.4 要求显示升级结果），
 * 无职业时不显示职业行（`professionLevelAfter = null`）。
 */
async function submitExpAdjust(): Promise<void> {
  const row = expRow.value
  if (!row) {
    return
  }
  const amount = expAmount.value
  if (amount === undefined || amount === null) {
    ElMessage.warning('请填经验数量（大于 0 的整数）')
    return
  }
  if (!Number.isInteger(amount) || amount <= 0) {
    ElMessage.warning('经验数量必须是大于 0 的整数（批次 38 · §45.6，否则后端 40000）')
    return
  }
  expSubmitting.value = true
  expHint.value = ''
  try {
    const reason = expReason.value.trim()
    const adjusted = await campaignCharacterApi.adjustExp(campaignId.value, row.campaignCharacterId, {
      amount,
      ...(reason ? { reason } : {})
    })
    const upgradeParts = [
      levelUpLabel(adjusted.levelAfter, adjusted.levelsGained),
      professionLevelUpLabel(adjusted.professionLevelAfter, adjusted.professionLevelsGained)
    ].filter((part) => part !== '')
    expHint.value =
      `已补发经验：+${adjusted.expAwarded}` +
      `${reason ? `（原因：${reason}）` : ''}，` +
      `「${adjusted.characterName ?? row.characterName ?? row.characterId}」现在经验 ${adjusted.expNow}` +
      (upgradeParts.length > 0 ? `；${upgradeParts.join('；')}` : '')
    ElMessage.success(expHint.value)
    expVisible.value = false
  } catch (e) {
    fail(e)
  } finally {
    expSubmitting.value = false
  }
}

watch(
  () => campaignId.value,
  () => {
    void dict.load()
    if (!isShop.value) {
      return
    }
    void loadAll()
  },
  { immediate: true }
)
</script>

<template>
  <div v-if="!isShop" class="page">
    <el-card>
      <el-empty description="这是店家侧的战役角色卡页。玩家请在「我的战役」里管理自己放进战役的角色卡。" />
    </el-card>
  </div>

  <div v-else class="page">
    <el-card v-loading="loading">
      <template #header>
        <div class="head">
          <span data-testid="cc-page-title">战役角色卡 · {{ campaign?.campaignName ?? campaignId }}</span>
          <div class="actions">
            <el-button data-testid="cc-back-board" @click="router.push(`/campaigns/${campaignId}`)">返回战役桌面</el-button>
            <el-button @click="router.push(`/campaigns/${campaignId}/manage`)">返回战役详情</el-button>
            <el-button @click="loadAll">刷新</el-button>
          </div>
        </div>
      </template>

      <el-text size="small" type="info" class="hint">
        店家<b>只放自己名下的 NPC 卡</b>（已启用的才给选：草稿卡加了会被拒 <b>40902</b>）。
        加卡<b>不会报错</b>——同战役已有在用卡、或这张卡在别的未结束战役里在用，服务端会把新行落成「已停用」，
        界面照响应显示真实状态。
      </el-text>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />
      <el-alert v-if="npcError" :title="npcError" type="warning" :closable="false" class="alert" />

      <div class="row">
        <el-select
          v-model="addCharacterId"
          data-testid="cc-add-select"
          filterable
          clearable
          placeholder="选一张我名下「已启用」的 NPC 卡"
          class="w360"
        >
          <el-option
            v-for="n in availableNpcs"
            :key="n.characterId"
            :label="npcLabel(n)"
            :value="n.characterId"
          />
        </el-select>
        <el-button type="primary" :loading="acting" data-testid="cc-add-button" @click="doAdd">
          放进这个战役
        </el-button>
        <el-text v-if="selectableNpcs.length === 0" size="small" type="warning">
          我名下还没有「已启用」的 NPC 卡：先去「NPC 角色卡」页新建并启用一张。
        </el-text>
        <el-text v-else-if="availableNpcs.length === 0" size="small" type="info">
          我名下已启用的 NPC 卡都已在这个战役里了。
        </el-text>
      </div>

      <el-alert
        v-if="addedHint"
        :title="addedHint"
        :type="lastAdded?.status === 'INACTIVE' ? 'warning' : 'success'"
        :closable="false"
        class="alert mt12"
        data-testid="cc-added-hint"
      />
    </el-card>

    <el-card>
      <template #header>
        <div class="head">
          <span>本战役的角色卡（含已停用）</span>
          <el-button @click="loadRows">刷新列表</el-button>
        </div>
      </template>

      <el-table v-loading="loading" :data="rowViews" border data-testid="cc-table">
        <el-table-column label="卡名" min-width="180">
          <template #default="{ row }">{{ row.characterName ?? row.characterId }}</template>
        </el-table-column>
        <el-table-column label="类别" width="110">
          <template #default="{ row }">
            <el-tag size="small" :style="tagStyle('CHARACTER_KIND', row.characterKind)">{{ row.kindLabel }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="卡主" min-width="130">
          <template #default="{ row }">{{ row.ownerLabel }}</template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag size="small" :style="row.statusStyle" data-testid="cc-status">{{ row.statusLabel }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="战斗状态" width="120">
          <template #default="{ row }">
            <el-tag
              v-if="row.combatStatus"
              size="small"
              :style="row.combatStyle"
              data-testid="cc-combat-status"
            >
              {{ row.combatLabel }}
            </el-tag>
            <span v-else>—</span>
          </template>
        </el-table-column>
        <el-table-column label="加入时间" width="180">
          <template #default="{ row }">{{ fmtDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="520" fixed="right">
          <template #default="{ row }">
            <!-- 批次 26（§33.4 / D16）：给自己的 NPC 卡放位（玩家卡不在这页放位） -->
            <el-button
              v-if="row.canToggle"
              link
              type="primary"
              data-testid="cc-position"
              @click="openPosition(row)"
            >
              站位
            </el-button>
            <el-button
              v-if="row.canToggle"
              link
              :type="row.statusCode === 'ACTIVE' ? 'danger' : 'primary'"
              :loading="acting"
              :data-testid="row.statusCode === 'ACTIVE' ? 'cc-deactivate' : 'cc-activate'"
              @click="confirmToggle(row)"
            >
              {{ row.statusCode === 'ACTIVE' ? '停用' : '启用' }}
            </el-button>
            <!--
              批次 34（§41.6 / D56）：战斗外施放 / 使用。**只对「我名下 + 在用」的卡出现**——
              面板的读接口按卡主判，别人的卡连清单都读不出来；指名的**目标**在面板里再选
              （候选 = 本战役在用卡，目标卡主不设限）。
            -->
            <el-button
              v-if="row.canCampaignUse"
              link
              type="success"
              data-testid="cc-abilities"
              @click="openAbilities(row)"
            >
              战斗外施放
            </el-button>
            <el-button
              v-if="row.canCampaignUse"
              link
              type="success"
              data-testid="cc-items"
              @click="openItems(row)"
            >
              战斗外使用
            </el-button>
            <!--
              批次 31 · §38.3：恢复可战斗（店家手动）。**只对「不可战斗」的行出现**——
              可战斗时后端是幂等 200，摆一个点了也不改变状态的按钮等于骗人。
            -->
            <el-button
              v-if="row.canRestore"
              link
              type="success"
              :loading="acting"
              data-testid="cc-restore-combat"
              @click="doRestoreCombat(row)"
            >
              恢复可战斗
            </el-button>
            <!-- 批次 38（§45.6）：经验补发只加不减 → 数量**正整数**（min=1） -->
            <el-button
              link
              type="warning"
              data-testid="cc-exp-adjust"
              @click="openExpDialog(row)"
            >
              经验补发
            </el-button>
            <el-text
              v-if="!row.canToggle && !row.canRestore && !row.canCampaignUse"
              size="small"
              type="info"
            >
              —
            </el-text>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty description="这个战役还没有角色卡。用上面的下拉把我名下的 NPC 卡放进来。" />
        </template>
      </el-table>

      <!-- 批次 31：两个新写端点的持久回执（message 一闪而过，判据要能读到可见文本）。
           `data-testid` 放在原生 div 上而不是 `el-alert` 上：`el-alert` 的根是 `<Transition>`。 -->
      <div v-if="restoreHint" data-testid="cc-restore-hint" class="alert mt12">
        <el-alert type="success" :closable="false" :title="restoreHint" />
      </div>
      <div v-if="expHint" data-testid="cc-exp-hint" class="alert mt12">
        <el-alert type="success" :closable="false" :title="expHint" />
      </div>

      <el-text size="small" type="info" class="note">
        启停只有<b>卡主</b>能做（契约 §18.3 R9）：所以玩家的卡在这页<b>没有</b>启停按钮——点了也会被后端拒
        <b>40302</b>。玩家的卡由玩家在「我的战役」里自己放、自己启停。「站位」= 放位 / 移动 / 离场
        （批次 26 · §33.4），只对自己名下的 NPC 卡出现。
        「恢复可战斗」（§38.3）= 店家手动把<b>不可战斗</b>的卡改回可战斗（生命 ≤ 0 时置 1）；
        「经验补发」（§38.3 / 批次 38 · §45.6）= 给本战役角色卡<b>只加经验</b>（数量必须大于 0）；
        到账后<b>自动升级</b>（角色轨按等级×100、职业轨按曲线表，可连升），回执里显示升级结果。
      </el-text>
    </el-card>

    <!-- 经验补发弹窗（§38.3 第 5 个新端点） -->
    <el-dialog
      v-model="expVisible"
      :title="`经验补发：${expRow?.characterName ?? expRow?.characterId ?? ''}`"
      width="520px"
      data-testid="cc-exp-dialog"
    >
      <el-form label-width="96px">
        <el-form-item label="数量">
          <el-input-number
            v-model="expAmount"
            :min="1"
            :precision="0"
            :step="1"
            data-testid="cc-exp-amount"
            placeholder="正整数（≥ 1）"
          />
        </el-form-item>
        <el-form-item label="原因">
          <el-input
            v-model="expReason"
            maxlength="200"
            show-word-limit
            data-testid="cc-exp-reason"
            placeholder="选填（会写进操作日志的 detail）"
          />
        </el-form-item>
      </el-form>
      <el-alert
        type="info"
        :closable="false"
        title="口径（§45.6）：amount 必须是「大于 0 的整数」（≤ 0 → 40000，不再有扣经验）；经验只累加。到账后自动升级（角色轨按等级×100、职业轨按曲线表，可连升），升级只重算上限、当前值不变。每次写一行 CHAR_EXP_ADJUST 操作日志。"
      />
      <template #footer>
        <el-button @click="expVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="expSubmitting"
          data-testid="cc-exp-submit"
          @click="submitExpAdjust"
        >
          确认补发
        </el-button>
      </template>
    </el-dialog>

    <!--
      批次 34（§41.6 / D56）：战斗外施放。本页已固定战役 → 传 campaignId / campaignCharacterId，
      目标候选只取本战役在用角色卡（面板里选，默认自己）。
    -->
    <el-dialog
      v-model="abilitiesVisible"
      :title="`战斗外施放：${abilitiesRow?.characterName ?? abilitiesRow?.characterId ?? ''}`"
      width="1080px"
      top="6vh"
      destroy-on-close
      data-testid="cc-abilities-dialog"
    >
      <CharacterAbilitiesPanel
        v-if="abilitiesVisible"
        :character-id="abilitiesRow?.characterId ?? ''"
        :character-name="abilitiesRow?.characterName ?? ''"
        :campaign-id="campaignId"
        :campaign-character-id="abilitiesRow?.campaignCharacterId ?? ''"
        :campaign-name="campaign?.campaignName ?? ''"
      />
    </el-dialog>

    <!-- 批次 34（§41.6 / D56）：战斗外使用（物品仍从本卡扣，治疗目标在面板里选）。 -->
    <el-dialog
      v-model="itemsVisible"
      :title="`战斗外使用：${itemsRow?.characterName ?? itemsRow?.characterId ?? ''}`"
      width="1100px"
      top="6vh"
      destroy-on-close
      data-testid="cc-items-dialog"
    >
      <CharacterItemsPanel
        v-if="itemsVisible"
        :character-id="itemsRow?.characterId ?? ''"
        :character-kind="characterKindOf(itemsRow)"
        :character-name="itemsRow?.characterName ?? ''"
        :campaign-id="campaignId"
        :campaign-character-id="itemsRow?.campaignCharacterId ?? ''"
        :campaign-name="campaign?.campaignName ?? ''"
      />
    </el-dialog>

    <PositionDialog
      v-model="positionVisible"
      :character-id="positionCharacterId"
      :character-name="positionCharacterName"
    />
  </div>
</template>

<style scoped>
.page {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.actions {
  display: flex;
  gap: 8px;
}
.row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.hint {
  display: block;
  margin-bottom: 12px;
}
.alert {
  margin-bottom: 12px;
}
.mt12 {
  margin-top: 12px;
}
.note {
  display: block;
  margin-top: 8px;
}
.w360 {
  width: 360px;
}
</style>
