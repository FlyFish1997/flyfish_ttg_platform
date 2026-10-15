<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ApiError } from '../../../api/client'
import { battleApi, campaignApi, campaignCharacterApi, mapApi, scenarioApi } from '../../../api/endpoints'
import type {
  BattleActionView,
  BattleDetailView,
  BattleParticipantView,
  BattleView,
  CampaignCharacterView,
  CampaignView,
  MapView
} from '../../../api/types'
import { dict } from '../../../stores/dict'
import { auth } from '../../../stores/auth'

/**
 * 战斗控制台（店家侧，契约 §16）。
 *
 * 已经冻结、必须照做的口径：
 * 1. **写接口全是「该战役的店家」**（§16.1）：所以本页 `shopOnly` 路由 + 页面按角色渲染；
 * 2. **`SKILL_DAMAGE` 本批不做**：它要 `skillId`，而技能必须是角色**已装配**的技能——
 *    技能模块还没建（无包、无端点、种子 0），所以这里**只留位、给一句说明，不放假输入框**；
 *    `WEAPON_DAMAGE` 从批次 8 起就是 `40000`；
 * 3. **`null` 不是 0**（§16.2）：`MOVE` 下起止格之外全是 `null`——界面显示「—」；
 * 4. **参战者必须先「在用」**：加参战者的下拉只列 `status === 'ACTIVE'` 的战役角色卡（否则 `40400`）。
 *
 * 建战斗的地图**必须是本战役所用剧本下章节的地图**（否则 `40407`）——候选是前端用
 * `campaignApi.get` → `scenarioApi.listChapters` → `mapApi.listMine` 三段拼出来的，没有新增接口。
 */
const route = useRoute()
const router = useRouter()

const campaignId = computed(() => String(route.params.campaignId ?? ''))
const isShop = computed(() => auth.isShop.value)

const campaign = ref<CampaignView | null>(null)
const battles = ref<BattleView[]>([])
const selectableMaps = ref<MapView[]>([])
const usedMapIds = ref<Set<string>>(new Set())
const campaignCharacters = ref<CampaignCharacterView[]>([])

const loading = ref(false)
const acting = ref(false)
const errorText = ref('')
const mapError = ref('')
/** 地图下拉这一件事自己也有 loading：不能在还没读完时就说「这个剧本下还没有地图」。 */
const mapsLoading = ref(false)

const createMapId = ref('')
const selectedBattleId = ref('')
const detail = ref<BattleDetailView | null>(null)
const detailLoading = ref(false)

const addCharacterId = ref('')
const actorId = ref('')
const toRowNo = ref<number | undefined>(undefined)
const toColNo = ref<number | undefined>(undefined)
/**
 * 这场战斗所用地图的行列数。
 *
 * **为什么要有它**：地图坐标是 **0 起**的（契约 §6 地图「坐标必须落在 `0..n-1 / 0..m-1`」，
 * §16.2 的 `toRowNo/toColNo` 越界即 `40003`）——所以合法行号是 `0..rowCount-1`。
 * 之前这里把坐标当成 1 起（`min=1`）：第 0 行 / 第 0 列**永远走不到**，按提示填 `rowCount` 必得 `40003`。
 *
 * `BattleDetailView` 只带 `mapId`（不带行列数），所以行列数要自己取（见 `resolveMapSize`）；
 * **取不到就不给 `:max`**（上界给错比不给更坏），但 `:min="0"` 无条件。
 */
const battleMapSize = ref<{ rowCount: number; colCount: number } | null>(null)
const actionResult = ref<BattleActionView | null>(null)

/** 移动表单的上下界：行 `0..rowCount-1`、列 `0..colCount-1`（拿不到行列数时不给上界）。 */
const toRowMax = computed(() => (battleMapSize.value ? battleMapSize.value.rowCount - 1 : undefined))
const toColMax = computed(() => (battleMapSize.value ? battleMapSize.value.colCount - 1 : undefined))
const coordRangeNote = computed(() => {
  const size = battleMapSize.value
  return size
    ? `地图坐标从 0 开始：行列必须在 0..${size.rowCount - 1}（行）/ 0..${size.colCount - 1}（列）之内`
    : '地图坐标从 0 开始：行列必须在 0..行数−1 / 0..列数−1 之内'
})

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      /**
       * ⚠️ `40000` 在本项目里是通用「参数不合法 / 前置不满足」，**不能**只归因到技能模块：
       * 移动（本批唯一做出来的行动）最常见的失败其实是**行动者在这张战斗地图上还没有「在图中」的位置记录**
       * （后端原文），所以这里把真实常见原因写在前面。
       */
      return '请求被拒（参数不合法或前置不满足）：可能是行动者在这张战斗地图上还没有「在图中」的位置记录（移动前要先放位），也可能是行动类型 / 参数不合法（本批行动类型只做了 MOVE）'
    case 40003:
      return '坐标超出地图范围——行列必须在 0..(地图行/列数 − 1) 之内（地图坐标 0 起，不是 1 起）'
    case 40009:
      return '目标格不可通行（passable = 0）'
    case 40300:
      return '需要店家（或管理员）账号才能操作战斗（战斗写接口店家专属）'
    case 40302:
      return '只能操作自己开的战役下的战斗'
    case 40400:
      return '这张角色卡不存在 / 不属于这个战役 / 不是「在用」——只有本战役里「在用」的卡能加进参战名单'
    case 40407:
      return '地图不存在，或不是这个战役所用剧本下章节的地图'
    case 40411:
      return '战役不存在，或你不是它的店家 / 成员'
    case 40412:
      return '战斗不存在（或不可见）'
    case 40413:
      return '参战者不存在（或不属于这场战斗）'
    case 40913:
      return '这一格已经有角色了'
    case 40915:
      return '体力点不足，走不进这一格'
    case 40916:
      return '这个角色已进入「不可战斗」，不能发起战斗行动'
    case 40917:
      return '这场战斗已经结束'
    case 40918:
      return '这张角色卡已经在这场战斗的参战名单里'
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

const finished = computed(() => detail.value !== null && detail.value.status !== 'ONGOING')

/** 参战名单：只列本战役「在用」的卡（不在用 → 后端 `40400`，界面不该给）。 */
const participantOptions = computed(() => campaignCharacters.value.filter((c) => c.status === 'ACTIVE'))

const candidateMaps = computed(() => selectableMaps.value.filter((m) => !usedMapIds.value.has(m.mapId)))

const createDisabledReason = computed(() => {
  if (mapsLoading.value) {
    return '正在读本战役剧本下的地图……'
  }
  if (selectableMaps.value.length === 0) {
    return '这个战役的剧本下还没有地图：先去地图页建一张'
  }
  if (candidateMaps.value.length === 0) {
    return '本战役剧本下已有的地图都已经被别的战斗用了：再去地图页建一张'
  }
  return ''
})

const canCreate = computed(() => createDisabledReason.value === '')

const battleStatusStyle = computed<Record<string, Record<string, string>>>(() => {
  const map: Record<string, Record<string, string>> = {}
  for (const b of battles.value) {
    const color = dict.color('BATTLE_STATUS', b.status)
    map[b.battleId] = color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
  }
  return map
})

const participantViews = computed(() =>
  (detail.value?.participants ?? []).map((p) => ({
    ...p,
    nameLabel: p.characterName ?? p.campaignCharacterId,
    // 结算先手前是 null —— 显示「—」，不要拿 0 顶替
    initiativeLabel: p.initiativeOrder === null ? '—' : String(p.initiativeOrder),
    combatLabel: p.combatStatus ? dict.label('CAMPAIGN_COMBAT_STATUS', p.combatStatus) : '—',
    combatStyle: p.combatStatus ? tagStyle('CAMPAIGN_COMBAT_STATUS', p.combatStatus) : {}
  }))
)

function tagStyle(dictType: string, code: string | null | undefined): Record<string, string> {
  const color = dict.color(dictType, code)
  return color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
}

function mapLabel(m: MapView): string {
  return `${m.mapName}（${m.rowCount}×${m.colCount}）`
}

function characterLabel(c: CampaignCharacterView): string {
  const name = c.characterName ?? c.characterId
  const kind = c.characterKind ? dict.label('CHARACTER_KIND', c.characterKind) : ''
  return kind ? `${name}（${kind}）` : name
}

function participantName(p: BattleParticipantView): string {
  return p.characterName ?? p.campaignCharacterId
}

function nz(v: number | null | undefined): string {
  return v === null || v === undefined ? '—' : String(v)
}

/** `MOVE` 下这些字段都是 `null`（§16.2）——显示「—」，**不要当 0**。 */
const resultFields = computed(() => {
  const r = actionResult.value
  if (!r) {
    return []
  }
  return [
    { label: '行动ID', value: r.actionId },
    { label: '回合号', value: nz(r.roundNo) },
    { label: '行动类型', value: dict.label('BATTLE_ACTION_TYPE', r.actionType) || r.actionType },
    { label: '行动者参战ID', value: r.actorParticipantId ?? '—' },
    { label: '目标参战ID', value: r.targetParticipantId ?? '—' },
    { label: '起点行', value: nz(r.fromRowNo) },
    { label: '起点列', value: nz(r.fromColNo) },
    { label: '终点行', value: nz(r.toRowNo) },
    { label: '终点列', value: nz(r.toColNo) },
    { label: '体力消耗', value: nz(r.staminaCost) },
    { label: '技能ID', value: r.skillId ?? '—' },
    { label: '命中值', value: nz(r.hitValue) },
    { label: '骰值', value: nz(r.hitRoll) },
    { label: '是否命中', value: r.isHit === null || r.isHit === undefined ? '—' : r.isHit === 1 ? '命中' : '未命中' },
    { label: '伤害值', value: nz(r.damageValue) },
    { label: '生命值(前)', value: nz(r.healthBefore) },
    { label: '生命值(后)', value: nz(r.healthAfter) },
    { label: '记录时间', value: fmtDateTime(r.createdAt) }
  ]
})

async function loadBattles(): Promise<void> {
  try {
    battles.value = (await battleApi.list(campaignId.value)) ?? []
    usedMapIds.value = new Set(battles.value.map((b) => b.mapId))
  } catch (e) {
    battles.value = []
    usedMapIds.value = new Set()
    fail(e)
  }
}

/** 建战斗的候选地图：本战役剧本 → 章节 → 我名下的地图。 */
async function loadMaps(scenarioId: string): Promise<void> {
  mapError.value = ''
  mapsLoading.value = true
  try {
    const chapters = (await scenarioApi.listChapters(scenarioId)) ?? []
    const chapterIds = new Set(chapters.map((c) => c.chapterId))
    const mine = (await mapApi.listMine()) ?? []
    selectableMaps.value = mine.filter((m) => chapterIds.has(m.chapterId))
  } catch (e) {
    selectableMaps.value = []
    mapError.value = `读不到本战役剧本的章节 / 我的地图，建战斗暂时不可用：${errText(e)}`
  } finally {
    mapsLoading.value = false
  }
}

async function loadCampaignCharacters(): Promise<void> {
  try {
    campaignCharacters.value = (await campaignCharacterApi.list(campaignId.value)) ?? []
  } catch (e) {
    campaignCharacters.value = []
    fail(e)
  }
}

/**
 * 取这场战斗所用地图的行列数（给移动表单的 `:max` 用）。
 *
 * 两条路：先在本页已经读到的地图列表里按 `mapId` 找（**不额外发请求**，`selectableMaps`
 * 就是本战役剧本下章节里我名下的地图）；找不到再 `GET /api/maps/{id}`。
 * **两条路都拿不到就返回 `null`**（→ 不给 `:max`，但 `:min="0"` 不变），不猜、不拿别的图的尺寸顶替。
 */
async function resolveMapSize(mapId: string | undefined): Promise<{ rowCount: number; colCount: number } | null> {
  if (!mapId) {
    return null
  }
  const known = selectableMaps.value.find((m) => m.mapId === mapId)
  if (known) {
    return { rowCount: known.rowCount, colCount: known.colCount }
  }
  try {
    const fetched = await mapApi.get(mapId)
    return fetched ? { rowCount: fetched.rowCount, colCount: fetched.colCount } : null
  } catch {
    return null
  }
}

async function loadDetail(): Promise<void> {
  const battleId = selectedBattleId.value
  if (!battleId) {
    detail.value = null
    battleMapSize.value = null
    return
  }
  detailLoading.value = true
  try {
    const loaded = await battleApi.get(battleId)
    detail.value = loaded
    battleMapSize.value = await resolveMapSize(loaded.mapId)
  } catch (e) {
    detail.value = null
    battleMapSize.value = null
    fail(e)
  } finally {
    detailLoading.value = false
  }
}

async function loadAll(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    const detailOfCampaign = await campaignApi.get(campaignId.value)
    campaign.value = detailOfCampaign
    await Promise.all([
      loadBattles(),
      loadMaps(detailOfCampaign.scenarioId),
      loadCampaignCharacters()
    ])
    await loadDetail()
  } catch (e) {
    campaign.value = null
    battles.value = []
    selectableMaps.value = []
    campaignCharacters.value = []
    detail.value = null
    battleMapSize.value = null
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

async function run(fn: () => Promise<void>): Promise<void> {
  acting.value = true
  errorText.value = ''
  try {
    await fn()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

function statusLabel(status: string | null | undefined): string {
  return dict.label('BATTLE_STATUS', status) || '—'
}

async function openBattle(row: BattleView): Promise<void> {
  selectedBattleId.value = row.battleId
  actorId.value = ''
  addCharacterId.value = ''
  toRowNo.value = undefined
  toColNo.value = undefined
  actionResult.value = null
  await loadDetail()
}

async function doCreateBattle(): Promise<void> {
  if (!canCreate.value) {
    ElMessage.warning(createDisabledReason.value)
    return
  }
  await run(async () => {
    const created = await battleApi.create(campaignId.value, createMapId.value)
    ElMessage.success(`战斗已创建（状态：${statusLabel(created.status)}，回合号 ${nz(created.roundNo)}）`)
    createMapId.value = ''
    await loadBattles()
    await openBattle(created)
  })
}

async function doAddParticipant(): Promise<void> {
  const battleId = selectedBattleId.value
  if (!battleId || !addCharacterId.value) {
    ElMessage.warning('请先选一张本战役里「在用」的角色卡')
    return
  }
  await run(async () => {
    const added = await battleApi.addParticipant(battleId, addCharacterId.value)
    ElMessage.success(`已把「${added.characterName ?? addCharacterId.value}」加进参战名单`)
    addCharacterId.value = ''
    await loadDetail()
  })
}

async function doInitiative(): Promise<void> {
  const battleId = selectedBattleId.value
  if (!battleId) {
    return
  }
  await run(async () => {
    const settled = (await battleApi.initiative(battleId)) ?? []
    ElMessage.success(`先手已结算（按先手序号升序）：${settled.map((p) => participantName(p)).join(' → ') || '（没有参战者）'}`)
    await loadDetail()
  })
}

async function doMove(): Promise<void> {
  const battleId = selectedBattleId.value
  if (!battleId) {
    return
  }
  if (!actorId.value) {
    ElMessage.warning('请先选行动者（必须是参战名单里的角色卡）')
    return
  }
  if (toRowNo.value === undefined || toColNo.value === undefined) {
    ElMessage.warning('请填目标格的行与列（MOVE 必填）')
    return
  }
  await run(async () => {
    actionResult.value = await battleApi.act(battleId, {
      actionType: 'MOVE',
      actorCampaignCharacterId: actorId.value,
      toRowNo: toRowNo.value,
      toColNo: toColNo.value
    })
    ElMessage.success('移动已执行，见下面的「本次行动结果」')
    await loadDetail()
  })
}

async function doNextRound(): Promise<void> {
  const battleId = selectedBattleId.value
  if (!battleId) {
    return
  }
  await run(async () => {
    const updated = await battleApi.nextRound(battleId)
    ElMessage.success(`已进入第 ${nz(updated.roundNo)} 回合（全体参战者体力点回满）`)
    await loadBattles()
    await loadDetail()
  })
}

function doFinish(): void {
  const battleId = selectedBattleId.value
  if (!battleId) {
    return
  }
  void ElMessageBox.confirm(
    '确定结束这场战斗吗？结束后状态变「已结束」，所有写操作（加参战者 / 结算先手 / 移动 / 下一回合）都不能再用。战斗**不判胜负**（胜负规则未定，Q-71）。',
    '请确认',
    { type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消' }
  )
    .then(() =>
      run(async () => {
        const updated = await battleApi.finish(battleId)
        ElMessage.success(`战斗已结束（状态：${statusLabel(updated.status)}）`)
        await loadBattles()
        await loadDetail()
      })
    )
    .catch(() => undefined)
}

watch(
  () => campaignId.value,
  () => {
    void dict.load()
    if (!isShop.value) {
      return
    }
    selectedBattleId.value = ''
    void loadAll()
  },
  { immediate: true }
)
</script>

<template>
  <div v-if="!isShop" class="page">
    <el-card>
      <el-empty description="这是店家侧的战斗控制台（战斗写接口店家专属）。玩家没有战斗操作入口。" />
    </el-card>
  </div>

  <div v-else class="page">
    <el-card v-loading="loading">
      <template #header>
        <div class="head">
          <span>战斗 · {{ campaign?.campaignName ?? campaignId }}</span>
          <div class="actions">
            <el-button @click="router.push(`/campaigns/${campaignId}`)">返回战役详情</el-button>
            <el-button @click="loadAll">刷新</el-button>
          </div>
        </div>
      </template>

      <el-text size="small" type="info" class="hint">
        战斗的地图<b>必须是本战役所用剧本下章节的地图</b>（否则 40407）；参战者只能是本战役里<b>「在用」</b>的角色卡
        （先到「战役角色卡」页放卡并启用）。本批只做<b>移动</b>与先手结算：技能伤害要 `skillId`，而技能模块未建。
      </el-text>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />
      <el-alert v-if="mapError" :title="mapError" type="warning" :closable="false" class="alert" />

      <div class="row">
        <el-select
          v-model="createMapId"
          data-testid="bt-map-select"
          filterable
          clearable
          placeholder="选一张本战役剧本下的地图"
          class="w360"
        >
          <el-option v-for="m in candidateMaps" :key="m.mapId" :label="mapLabel(m)" :value="m.mapId" />
        </el-select>
        <el-button
          type="primary"
          :loading="acting"
          :disabled="!canCreate"
          data-testid="bt-create-button"
          @click="doCreateBattle"
        >
          建战斗
        </el-button>
        <el-text v-if="!canCreate" size="small" type="warning" data-testid="bt-create-reason">
          {{ createDisabledReason }}
        </el-text>
      </div>
    </el-card>

    <el-card>
      <template #header>
        <div class="head">
          <span>战斗列表</span>
          <el-button @click="loadBattles">刷新列表</el-button>
        </div>
      </template>

      <el-table v-loading="loading" :data="battles" border data-testid="bt-table">
        <el-table-column label="地图ID" min-width="220">
          <template #default="{ row }">
            <el-button link type="primary" @click="openBattle(row)">{{ row.mapId }}</el-button>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag size="small" :style="battleStatusStyle[row.battleId]">{{ statusLabel(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="回合号" width="90">
          <template #default="{ row }">{{ nz(row.roundNo) }}</template>
        </el-table-column>
        <el-table-column label="随机种子" width="120">
          <template #default="{ row }">{{ nz(row.randomSeed) }}</template>
        </el-table-column>
        <el-table-column label="开始时间" width="180">
          <template #default="{ row }">{{ fmtDateTime(row.startedAt) }}</template>
        </el-table-column>
        <el-table-column label="结束时间" width="180">
          <template #default="{ row }">{{ fmtDateTime(row.endedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="110" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openBattle(row)">详情 / 操作</el-button>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty description="这个战役还没有战斗。用上面的「建战斗」开一场。" />
        </template>
      </el-table>
    </el-card>

    <el-card v-loading="detailLoading" data-testid="bt-detail">
      <template #header>
        <span>战斗详情{{ detail ? ` · ${detail.battleId}` : '' }}</span>
      </template>

      <el-empty v-if="!detail" description="点上面战斗列表里的任意一行，看详情并操作。" />

      <template v-else>
        <el-descriptions :column="2" border>
          <el-descriptions-item label="状态">
            <el-tag size="small" :style="tagStyle('BATTLE_STATUS', detail.status)">
              {{ statusLabel(detail.status) }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="回合号">{{ nz(detail.roundNo) }}</el-descriptions-item>
          <el-descriptions-item label="随机种子">
            {{ nz(detail.randomSeed) }}
            <el-text size="small" type="info">（只读：可复现的骰值种子）</el-text>
          </el-descriptions-item>
          <el-descriptions-item label="地图ID">{{ detail.mapId }}</el-descriptions-item>
          <el-descriptions-item label="开始时间">{{ fmtDateTime(detail.startedAt) }}</el-descriptions-item>
          <el-descriptions-item label="结束时间">{{ fmtDateTime(detail.endedAt) }}</el-descriptions-item>
          <el-descriptions-item label="创建时间" :span="2">{{ fmtDateTime(detail.createdAt) }}</el-descriptions-item>
        </el-descriptions>

        <el-divider content-position="left">参战者</el-divider>

        <el-table :data="participantViews" border data-testid="bt-participants">
          <el-table-column label="角色名" min-width="180">
            <template #default="{ row }">{{ row.nameLabel }}</template>
          </el-table-column>
          <el-table-column label="先手序号" width="110">
            <template #default="{ row }">
              <span data-testid="bt-initiative">{{ row.initiativeLabel }}</span>
            </template>
          </el-table-column>
          <el-table-column label="战斗状态" width="130">
            <template #default="{ row }">
              <el-tag v-if="row.combatStatus" size="small" :style="row.combatStyle">{{ row.combatLabel }}</el-tag>
              <span v-else>—</span>
            </template>
          </el-table-column>
          <template #empty>
            <el-empty description="还没有参战者。用下面的下拉从本战役「在用」的角色卡里加。" />
          </template>
        </el-table>
      </template>
    </el-card>

    <el-card v-if="detail">
      <template #header>
        <div class="head">
          <span>操作</span>
          <el-text v-if="finished" size="small" type="info" data-testid="bt-finished-note">
            战斗已结束：所有写操作都已禁用。
          </el-text>
        </div>
      </template>

      <div class="row">
        <el-select
          v-model="addCharacterId"
          data-testid="bt-participant-select"
          filterable
          clearable
          :disabled="finished"
          placeholder="选一张本战役「在用」的角色卡"
          class="w360"
        >
          <!--
            ⚠️ `value` 必须是 **campaignCharacterId**（本战役那一行的主键），**不是** `characterId`：
            契约 §16.2 的 `POST /battles/{id}/participants` 收的是 `campaignCharacterId`；
            传 `characterId` → 服务端查不到「属于本战役且在用」的行 → `40400`（实测踩过）。
          -->
          <el-option
            v-for="c in participantOptions"
            :key="c.campaignCharacterId"
            :label="characterLabel(c)"
            :value="c.campaignCharacterId"
          />
        </el-select>
        <el-button :loading="acting" :disabled="finished" data-testid="bt-add-participant" @click="doAddParticipant">
          加参战者
        </el-button>
        <el-button :loading="acting" :disabled="finished" data-testid="bt-initiative-button" @click="doInitiative">
          结算先手
        </el-button>
        <el-text v-if="participantOptions.length === 0" size="small" type="warning">
          本战役还没有「在用」的角色卡：先去「战役角色卡」页放卡并启用。
        </el-text>
      </div>

      <el-divider content-position="left">移动（本批唯一的行动类型）</el-divider>

      <!--
        ⚠️ **坐标是 0 起的**（契约 §6 地图 / §16.2）：`:min="0"` 是硬要求——写成 1 会让
        第 0 行 / 第 0 列永远走不到。`:max` 取这场战斗地图的行列数 − 1（拿不到就不给）。
      -->
      <div class="row">
        <el-select
          v-model="actorId"
          data-testid="bt-actor-select"
          filterable
          clearable
          :disabled="finished"
          placeholder="选行动者（参战名单里的卡）"
          class="w360"
        >
          <el-option
            v-for="p in detail.participants"
            :key="p.participantId"
            :label="participantName(p)"
            :value="p.campaignCharacterId"
          />
        </el-select>
        <el-input-number
          v-model="toRowNo"
          :min="0"
          :max="toRowMax"
          :disabled="finished"
          data-testid="bt-to-row"
          placeholder="目标行"
        />
        <el-input-number
          v-model="toColNo"
          :min="0"
          :max="toColMax"
          :disabled="finished"
          data-testid="bt-to-col"
          placeholder="目标列"
        />
        <el-button type="primary" :loading="acting" :disabled="finished" data-testid="bt-move-button" @click="doMove">
          移动
        </el-button>
      </div>

      <div class="row mt8">
        <el-text size="small" type="info" data-testid="bt-coord-base-note">{{ coordRangeNote }}</el-text>
      </div>

      <!--
        D2：`40000` 的**真实常见原因**是行动者在这张图上没有位置记录——这条前置以前页面上没写，
        只靠一句"技能模块未建"会把人引错方向。位置接口本批没有界面，所以这里写明要先用它放位。
      -->
      <div class="row mt8">
        <el-text size="small" type="warning" data-testid="bt-move-precondition">
          移动的前置：行动者必须在这张战斗地图上<b>已有「在图中」的位置记录</b>——位置接口本批没有界面，
          需先用 <code>PUT /api/characters/{id}/position</code> 放位（坐标同样是 0 起），否则移动会被拒 40000。
        </el-text>
      </div>

      <div class="row mt12">
        <el-button :loading="acting" :disabled="finished" data-testid="bt-next-round" @click="doNextRound">
          下一回合
        </el-button>
        <el-button type="danger" :loading="acting" :disabled="finished" data-testid="bt-finish-button" @click="doFinish">
          结束战斗
        </el-button>
        <el-text size="small" type="info">「下一回合」= 回合号 +1，且全体参战者体力点回满（§16.2）。</el-text>
      </div>
    </el-card>

    <!--
      伤害**留位**（刻意不随「选中战斗」出现 / 消失）：技能模块未建，本页不做假的技能输入框，
      但要把「这里本批没有」这件事一直摆在页面上，免得以为功能漏了。
    -->
    <el-card>
      <template #header>
        <span>伤害（留位，本批不做）</span>
      </template>

      <div class="row">
        <el-button disabled data-testid="bt-skill-damage">技能伤害（待技能模块）</el-button>
        <el-text size="small" type="info" data-testid="bt-skill-damage-note">
          技能伤害需要 <code>skillId</code>，而该技能必须是角色<b>已装配</b>的技能（`SKILL_HOLD_STATUS = EQUIPPED`）——
          技能 / 天赋模块尚未建立（无包、无端点、种子 0），所以这里<b>只留位、不放假的技能ID输入框</b>。
          武器伤害从批次 8 起就是 <b>40000</b>。
        </el-text>
      </div>
    </el-card>

    <el-card v-if="detail" data-testid="bt-action-result">
      <template #header>
        <span>本次行动结果</span>
      </template>

      <el-empty v-if="!actionResult" description="还没有执行过行动。上面「移动」成功后，这里显示这一次行动的结果。" />

      <el-descriptions v-else :column="3" border>
        <el-descriptions-item v-for="f in resultFields" :key="f.label" :label="f.label">
          {{ f.value }}
        </el-descriptions-item>
      </el-descriptions>

      <el-text v-if="actionResult" size="small" type="info" class="note">
        不适用本次行动的字段一律是 <b>null</b>，这里显示为「—」（<b>不是 0</b>）：移动没有命中 / 伤害 / 生命值变化，
        起止格与体力消耗才有值。
      </el-text>
    </el-card>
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
.mt8 {
  margin-top: 8px;
}
.note {
  display: block;
  margin-top: 8px;
}
.w360 {
  width: 360px;
}
</style>
