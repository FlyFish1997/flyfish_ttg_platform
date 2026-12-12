<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { campaignApi, campaignCharacterApi, characterApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import type { CampaignCharacterView, JoinedCampaignView, PlayerCharacterView } from '../../api/types'
import MyCampaignDetailDrawer from './MyCampaignDetailDrawer.vue'

/**
 * 我的战役（`docs/接口契约.md` §14.3 玩家侧，`GET /api/campaigns/joined`）。
 *
 * 口径：
 * - 只返回**我参加的**战役（进行中 / 筹备中）；已经完结或取消的走「历史对局」页；
 * - **玩家不能拉人、也不能自助报名**（用户明确：拉人只能店家拉）——所以本页**没有任何"加成员 / 拉人"入口**，
 *   也没请求过成员写接口，页面底部把那句话写给你看，免得以为功能漏了；
 * - 剧本**只有名字可见**（`scenarioName` 由战役 DTO 带出）、**内容不可见**（§14.1 澄清）——
 *   本页不调任何 `/api/scenarios/**` 接口；
 * - **带卡进团**（契约 §18.3 R3）：玩家只能放**自己的玩家卡**；加卡不报错、只降级，
 *   而 `activate` 会按校验 19 / 14 给出 `40921` / `40919`——界面把两个码翻译成人话。
 *
 * （契约 §54.10）：每一行多一个「战役桌面」入口 → `/my-campaigns/{id}`（同一个
 * `CampaignWorkbenchView`，玩家模式：只操作自己的卡，轮到自己时行动面板才可用）。
 * 「详情」抽屉**照旧保留**——它是玩家唯一能看到「我的出勤 / 叙事消息」的地方。
 */
const router = useRouter()

const rows = ref<JoinedCampaignView[]>([])
const loading = ref(false)
const errorText = ref('')

// 战役详情抽屉（Lead 裁定：**不新增路由**，点行或点「详情」打开；抽屉里只读）
const detailVisible = ref(false)
const detailRow = ref<JoinedCampaignView | null>(null)

// 「我的角色卡（本战役）」：`campaignCharacterApi.mine/add/activate/deactivate`（契约 §18）
const cardVisible = ref(false)
const cardCampaign = ref<JoinedCampaignView | null>(null)
const cardRows = ref<CampaignCharacterView[]>([])
const myCharacters = ref<PlayerCharacterView[]>([])
const cardLoading = ref(false)
const cardActing = ref(false)
const cardError = ref('')
const addCharacterId = ref('')
const addedHint = ref('')
const lastAdded = ref<CampaignCharacterView | null>(null)

function openDetail(row: JoinedCampaignView): void {
  detailRow.value = row
  detailVisible.value = true
}

/** 玩家侧战役桌面（§54.10）：只显示自己的卡、轮到自己时才能操作。 */
function openBoard(row: JoinedCampaignView): void {
  void router.push(`/my-campaigns/${row.campaignId}`)
}

/** 用户 2026-12-12 第 7 条：新版桌面与老版桌面各自独立入口、并列展示；新版不覆盖老版。 */
function openDesktopV2(row: JoinedCampaignView): void {
  void router.push(`/my-campaigns/${row.campaignId}/desktop`)
}

function hintOf(code: number): string {
  switch (code) {
    case 40302:
      return '只能操作自己名下的角色卡'
    case 40406:
      return '角色卡不存在，或类别不是已知的两种（NPC / 玩家角色）'
    case 40411:
      return '战役不存在，或你不在其中'
    case 40414:
      return '战役角色卡不存在（或不属于这个战役）'
    case 40902:
      return '当前状态不允许这个操作：卡必须是「已启用」，且已完结 / 已取消的战役只能看'
    case 40919:
      return '这张卡已在另一个未结束的战役里在用（校验 14）'
    case 40920:
      return '这张卡已经在这个战役里了'
    case 40921:
      return '这个战役里你已有一张在用的卡（校验 19）——先把那张停用，再启用这张'
    // ⚠️ 刻意**没有** `40955`（· 契约 §69.5 / 业务规则 §27，拉卡被禁用清单拦）：
    // 后端的 message 已经带上了「哪张卡 + 哪几个技能 / 天赋 / 物品的名字」（§5.2 逐字格式），
    // 这里再造一句人话就是把最有用的信息覆盖掉。走下面的 `default` → `errText` 的
    // 「直接用 e.message」那一支，页面显示 `角色卡「X」不能进这个战役：…技能「A」、天赋「B」、物品「C」`。
    default:
      return ''
  }
}

function errText(e: unknown): string {
  if (e instanceof ApiError) {
    const hint = hintOf(e.code)
    return `${e.message}（错误码 ${e.code}）${hint ? '，' + hint : ''}`
  }
  return e instanceof Error ? e.message : '加载失败，请稍后再试'
}

function fmt(t: string | null): string {
  return t ? t.replace('T', ' ').slice(0, 19) : '—'
}

/** 字典色值 → 标签内联样式；字典没给颜色就用 Element Plus 默认样式。 */
function statusStyle(code: string | null): Record<string, string> {
  const color = dict.color('CAMPAIGN_STATUS', code)
  return color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
}

/** 展示字段在脚本里算好：模板里不必层层判空，也不硬编码中文。 */
const rowViews = computed(() =>
  rows.value.map((c) => ({
    ...c,
    statusLabel: dict.label('CAMPAIGN_STATUS', c.status),
    statusStyle: statusStyle(c.status),
    nextSessionText: fmt(c.nextSessionAt),
    dateText: `${c.startDate ?? '—'} ~ ${c.endDate ?? '—'}`
  }))
)

const cardViews = computed(() =>
  cardRows.value.map((r) => {
    const color = dict.color('CAMPAIGN_CHARACTER_STATUS', r.status)
    return {
      ...r,
      statusLabel: dict.label('CAMPAIGN_CHARACTER_STATUS', r.status),
      statusStyle: color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {},
      kindLabel: dict.label('CHARACTER_KIND', r.characterKind) || '—',
      combatLabel: r.combatStatus ? dict.label('CAMPAIGN_COMBAT_STATUS', r.combatStatus) : '—',
      isActive: r.status === 'ACTIVE'
    }
  })
)

/** 已启用的、我名下的**玩家卡**（草稿卡加了会被拒 `40902`）。 */
const selectableCharacters = computed(() => myCharacters.value.filter((c) => c.status === 'ACTIVE'))

const addedCharacterIds = computed(() => new Set(cardRows.value.map((r) => r.characterId)))

const availableCharacters = computed(() =>
  selectableCharacters.value.filter((c) => !addedCharacterIds.value.has(c.characterId))
)

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    rows.value = (await campaignApi.joinedMine()) ?? []
  } catch (e) {
    rows.value = []
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

async function loadCardRows(): Promise<void> {
  const campaignId = cardCampaign.value?.campaignId
  if (!campaignId) {
    cardRows.value = []
    return
  }
  try {
    cardRows.value = (await campaignCharacterApi.mine(campaignId)) ?? []
  } catch (e) {
    cardRows.value = []
    cardError.value = errText(e)
  }
}

async function loadMyCharacters(): Promise<void> {
  try {
    myCharacters.value = (await characterApi.listMine()) ?? []
  } catch (e) {
    myCharacters.value = []
    cardError.value = `读不到我的角色卡列表，放卡下拉会是空的：${errText(e)}`
  }
}

async function openCards(row: JoinedCampaignView): Promise<void> {
  cardCampaign.value = row
  cardVisible.value = true
  cardError.value = ''
  addedHint.value = ''
  lastAdded.value = null
  addCharacterId.value = ''
  cardLoading.value = true
  try {
    await Promise.all([loadCardRows(), loadMyCharacters()])
  } finally {
    cardLoading.value = false
  }
}

/** 放卡：状态由服务端定（R6）——降级要能看出来并说清原因。 */
async function doAddCard(): Promise<void> {
  const campaignId = cardCampaign.value?.campaignId
  if (!campaignId) {
    return
  }
  if (!addCharacterId.value) {
    ElMessage.warning('请先在下拉里选一张我名下「已启用」的玩家角色卡')
    return
  }
  cardActing.value = true
  cardError.value = ''
  addedHint.value = ''
  lastAdded.value = null
  try {
    const added = await campaignCharacterApi.add(campaignId, addCharacterId.value)
    lastAdded.value = added
    if (added.status === 'INACTIVE') {
      addedHint.value =
        `「${added.characterName ?? addCharacterId.value}」已加入，但当前为「已停用」` +
        '（本战役你已有一张在用的卡，或这张卡在别的未结束战役里在用）——要用它请先把同战役在用的那张停用，再点「启用」。'
      ElMessage.warning(addedHint.value)
    } else {
      addedHint.value = `「${added.characterName ?? addCharacterId.value}」已加入，状态：${dict.label('CAMPAIGN_CHARACTER_STATUS', added.status)}`
      ElMessage.success(addedHint.value)
    }
    addCharacterId.value = ''
    await loadCardRows()
  } catch (e) {
    cardError.value = errText(e)
    ElMessage.error(cardError.value)
  } finally {
    cardActing.value = false
  }
}

async function doToggleCard(row: CampaignCharacterView): Promise<void> {
  const campaignId = cardCampaign.value?.campaignId
  if (!campaignId) {
    return
  }
  cardActing.value = true
  cardError.value = ''
  addedHint.value = ''
  try {
    const updated =
      row.status === 'ACTIVE'
        ? await campaignCharacterApi.deactivate(campaignId, row.campaignCharacterId)
        : await campaignCharacterApi.activate(campaignId, row.campaignCharacterId)
    ElMessage.success(
      `「${updated.characterName ?? row.characterName ?? row.characterId}」现在${dict.label('CAMPAIGN_CHARACTER_STATUS', updated.status)}`
    )
    await loadCardRows()
  } catch (e) {
    cardError.value = errText(e)
    ElMessage.error(cardError.value)
  } finally {
    cardActing.value = false
  }
}

function confirmToggleCard(row: CampaignCharacterView): void {
  const next = row.status === 'ACTIVE' ? '停用' : '启用'
  void ElMessageBox.confirm(
    `确定${next}「${row.characterName ?? row.characterId}」吗？${next === '停用' ? '停用后这张卡不能再加进战斗的参战名单。' : '启用会校验：这个战役里你只能有一张在用卡，且这张卡不能在别的未结束战役里在用。'}`,
    '请确认',
    { type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消' }
  )
    .then(() => doToggleCard(row))
    .catch(() => undefined)
}

onMounted(() => {
  void dict.load()
  void load()
})
</script>

<template>
  <div class="page">
    <el-card>
      <template #header>
        <div class="head">
          <span>我的战役</span>
          <el-button :loading="loading" @click="load">刷新</el-button>
        </div>
      </template>

      <el-text size="small" type="info" class="hint">
        只显示「我参加的」战役。拉人 / 加成员只能由店家操作——玩家侧没有报名与拉人入口（契约 §14.1）。
      </el-text>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

      <el-table v-loading="loading" :data="rowViews" border @row-click="openDetail">
        <el-table-column prop="campaignName" label="战役名" min-width="180" />
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag size="small" :style="row.statusStyle">{{ row.statusLabel }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="剧本" min-width="150">
          <template #default="{ row }">{{ row.scenarioName ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="店家" min-width="130">
          <template #default="{ row }">{{ row.shopName ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="成员数" width="90">
          <template #default="{ row }">{{ row.memberCount }}</template>
        </el-table-column>
        <el-table-column label="下一场" width="180">
          <template #default="{ row }">{{ row.nextSessionText }}</template>
        </el-table-column>
        <el-table-column label="起止日期" min-width="200">
          <template #default="{ row }">{{ row.dateText }}</template>
        </el-table-column>
        <el-table-column label="操作" width="330" fixed="right">
          <template #default="{ row }">
            <!-- 批次 49（契约 §54.10）：玩家侧的**战役桌面**——地图 + 回合 + 轮到自己时才能操作 -->
            <el-button link type="primary" data-testid="my-campaign-board" @click.stop="openBoard(row)">
              战役桌面
            </el-button>
            <el-button link type="primary" @click="openDetail(row)">详情</el-button>
            <!-- 用户 2026-12-12 第 7 条：新版桌面与老版桌面各自独立入口、并列展示；新版不覆盖老版。 -->
            <el-button link type="primary" data-testid="my-campaign-desktop-v2-button" @click="openDesktopV2(row)">新版桌面</el-button>
            <el-button
              link
              type="primary"
              data-testid="my-cards-button"
              @click.stop="openCards(row)"
            >
              我的角色卡（本战役）
            </el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="还没有参加任何战役。战役由店家拉人组成，玩家不能自助报名。" />
        </template>
      </el-table>

      <el-text size="small" type="info" class="note">
        剧本只显示名字：玩家看不到剧本内容（契约 §14.1 澄清）。已经完结或取消的战役在「历史对局」里回看。点行可看战役详情与场次。
        「我的角色卡（本战役）」里可以把自己<b>已启用</b>的玩家卡放进战役（契约 §18.3 R3：玩家只能放自己的玩家卡）。
      </el-text>
    </el-card>

    <MyCampaignDetailDrawer :visible="detailVisible" :row="detailRow" @update:visible="detailVisible = $event" />

    <el-dialog
      v-model="cardVisible"
      :title="`我的角色卡（本战役）· ${cardCampaign?.campaignName ?? ''}`"
      width="820px"
    >
      <div v-loading="cardLoading">
        <el-text size="small" type="info" class="hint">
          只能放<b>我名下「已启用」的玩家卡</b>（草稿卡会被拒 40902）。加卡<b>不报错</b>：
          本战役你已有一张在用卡、或这张卡在别的未结束战役里在用，新行会落成「已停用」。
        </el-text>

        <el-alert v-if="cardError" :title="cardError" type="error" :closable="false" class="alert" data-testid="my-cards-error" />

        <div class="row">
          <el-select
            v-model="addCharacterId"
            data-testid="my-cards-add-select"
            filterable
            clearable
            placeholder="选一张我名下「已启用」的玩家卡"
            class="w320"
          >
            <el-option
              v-for="c in availableCharacters"
              :key="c.characterId"
              :label="c.characterName"
              :value="c.characterId"
            />
          </el-select>
          <el-button type="primary" :loading="cardActing" data-testid="my-cards-add-button" @click="doAddCard">
            放进这个战役
          </el-button>
          <el-text v-if="selectableCharacters.length === 0" size="small" type="warning">
            我名下还没有「已启用」的玩家卡：先去「我的角色卡」页新建并启用一张。
          </el-text>
        </div>

        <el-alert
          v-if="addedHint"
          :title="addedHint"
          :type="lastAdded?.status === 'INACTIVE' ? 'warning' : 'success'"
          :closable="false"
          class="alert mt12"
          data-testid="my-cards-added-hint"
        />

        <el-table :data="cardViews" border class="mt12" data-testid="my-cards-table">
          <el-table-column label="卡名" min-width="160">
            <template #default="{ row }">{{ row.characterName ?? row.characterId }}</template>
          </el-table-column>
          <el-table-column label="类别" width="110">
            <template #default="{ row }">{{ row.kindLabel }}</template>
          </el-table-column>
          <el-table-column label="状态" width="110">
            <template #default="{ row }">
              <el-tag size="small" :style="row.statusStyle" data-testid="my-cards-status">{{ row.statusLabel }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="战斗状态" width="110">
            <template #default="{ row }">{{ row.combatLabel }}</template>
          </el-table-column>
          <el-table-column label="操作" width="100" fixed="right">
            <template #default="{ row }">
              <el-button
                link
                :type="row.isActive ? 'danger' : 'primary'"
                :loading="cardActing"
                :data-testid="row.isActive ? 'my-cards-deactivate' : 'my-cards-activate'"
                @click="confirmToggleCard(row)"
              >
                {{ row.isActive ? '停用' : '启用' }}
              </el-button>
            </template>
          </el-table-column>
          <template #empty>
            <el-empty description="这个战役里还没有我的角色卡。用上面的下拉放一张。" />
          </template>
        </el-table>

        <el-text size="small" type="info" class="note">
          状态「已停用」的两种原因：这个战役里你已有一张在用卡（校验 19 → 启用被拒 <b>40921</b>），
          或这张卡已在另一个未结束的战役里在用（校验 14 → <b>40919</b>）。要换卡：先停用旧的在用卡，再启用这张。
        </el-text>
      </div>

      <template #footer>
        <el-button @click="cardVisible = false">关闭</el-button>
      </template>
    </el-dialog>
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
.hint {
  display: block;
  margin-bottom: 12px;
}
.alert {
  margin-bottom: 12px;
}
.note {
  display: block;
  margin-top: 8px;
}
.row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.w320 {
  width: 320px;
}
.mt12 {
  margin-top: 12px;
}
</style>
