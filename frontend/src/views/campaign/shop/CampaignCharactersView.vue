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

/**
 * 战役角色卡（店家侧，契约 §18）。
 *
 * 三条口径写死在界面上（都是 §18 冻结的，不是我发明的规则）：
 * 1. **店家只放自己名下的 NPC 卡**（R3 / §18.3）：下拉只列 `npcApi.listMine()` 里**已启用**的卡
 *    （`status === 'ACTIVE'`；草稿卡直接加会 `40902`，所以根本不给选）；
 * 2. **加卡不报错、只降级**（R6）：同战役已有在用卡、或这张卡在别的未结束战役里在用 →
 *    响应里的 `status` 是 `INACTIVE`。界面**照响应显示**，并给一句"为什么"，不自己猜；
 * 3. **启停只有卡主能做**（R9）：不是卡主 → `40302`。**玩家的卡一律不给按钮**——
 *    界面不该摆一个必然被拒的按钮。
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
      return '参数不合法：请求里必须带 characterId'
    case 40300:
      return '需要店家（或管理员）账号才能放卡'
    case 40302:
      return '不是这张卡的卡主——店家只能放自己名下的 NPC 卡，玩家的卡由玩家自己在「我的战役」里放'
    case 40406:
      return '角色卡不存在，或它的类别不是已知的两种（NPC / 玩家角色）'
    case 40411:
      return '战役不存在，或你不是它的店家 / 成员'
    case 40902:
      return '当前状态不允许这个操作：卡必须是「已启用」（草稿卡请先启用），已完结 / 已取消的战役只能看'
    case 40919:
      return '这张玩家卡已在另一个未结束的战役里在用（校验 14）'
    case 40920:
      return '这张卡已经在这个战役里了（同一张卡同一战役只有一行）'
    case 40921:
      return '这个战役里你已有一张在用的卡（校验 19）'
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
    canToggle: canToggle(r)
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
            <el-button @click="router.push(`/campaigns/${campaignId}`)">返回战役详情</el-button>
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
            <el-tag v-if="row.combatStatus" size="small" :style="row.combatStyle">{{ row.combatLabel }}</el-tag>
            <span v-else>—</span>
          </template>
        </el-table-column>
        <el-table-column label="加入时间" width="180">
          <template #default="{ row }">{{ fmtDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="200" fixed="right">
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
            <el-text v-else size="small" type="info">—</el-text>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty description="这个战役还没有角色卡。用上面的下拉把我名下的 NPC 卡放进来。" />
        </template>
      </el-table>

      <el-text size="small" type="info" class="note">
        启停只有<b>卡主</b>能做（契约 §18.3 R9）：所以玩家的卡在这页<b>没有</b>启停按钮——点了也会被后端拒
        <b>40302</b>。玩家的卡由玩家在「我的战役」里自己放、自己启停。「站位」= 放位 / 移动 / 离场
        （批次 26 · §33.4），只对自己名下的 NPC 卡出现。
      </el-text>
    </el-card>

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
