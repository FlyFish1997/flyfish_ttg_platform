<script setup lang="ts">
import { computed, h, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, ElRadio, ElRadioGroup } from 'element-plus'
import { ApiError } from '../../api/client'
import {
  battleApi,
  campaignApi,
  campaignCharacterApi,
  mapApi,
  scenarioApi
} from '../../api/endpoints'
import type {
  BattleBuffApplyRequest,
  BattleBuffView,
  BattleDetailView,
  BattleFinishView,
  BattleParticipantView,
  BattleView,
  CampaignCharacterView,
  CampaignView,
  MapView
} from '../../api/types'
import { dict } from '../../stores/dict'
import { levelUpLabel, professionLevelUpLabel } from '../../views/character/progressDisplay'

/**
 * **战役桌面「主持」区**（契约 **§57.7 第 2 点**，批次 52）。
 *
 * 战斗台独立页已删，原战斗控制台的六个主持动作搬到这里，testid 前缀统一 `board-host-`：
 * 建战斗 / 加参战者 / 结算先手 / 施加增益 / 中途退出 / 结束战斗。
 * 全部沿用既有 `battleApi`（`frontend/src/api/endpoints.ts`，路径不变）。
 *
 * 只承载「管理一场战斗」的动作；角色在回合里的行动（移动 / 物品 / 技能 / 攻击 / 对话）在桌面的
 * 「行动」页签里完成。
 */
const props = defineProps<{
  campaignId: string
}>()

const emit = defineEmits<{
  (e: 'changed'): void
}>()

const loading = ref(false)
const acting = ref(false)
const errorText = ref('')
const mapError = ref('')

const campaign = ref<CampaignView | null>(null)
const battles = ref<BattleView[]>([])
const selectableMaps = ref<MapView[]>([])
const usedMapIds = ref<Set<string>>(new Set())
const campaignCharacters = ref<CampaignCharacterView[]>([])
const mapsLoading = ref(false)

const createMapId = ref('')
const selectedBattleId = ref('')
const detail = ref<BattleDetailView | null>(null)
const detailLoading = ref(false)
const addCharacterId = ref('')

// ---------- 增益（§38.3 / §52.2 / §52.5） ----------
const buffs = ref<BattleBuffView[]>([])
const buffsLoading = ref(false)
const buffTargetId = ref('')
const buffAttrCode = ref('')
const buffModifier = ref<number | undefined>(undefined)
const buffSourceType = ref('')
const buffSourceId = ref('')
const buffRounds = ref<number | undefined>(undefined)
const buffFirstStrike = ref(0)

// ---------- 结束战斗（§38.3 / §45.3） ----------
const finishResult = ref('ABORTED')
const finishInfo = ref<BattleFinishView | null>(null)

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '请求被拒（参数不合法或前置不满足）'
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
    case 40415:
      return '物品不存在，或物品定义已停用'
    case 40423:
      return '技能不存在，或技能定义已停用（40422 是天赋不存在）'
    case 40917:
      return '这场战斗已经结束'
    case 40918:
      return '这张角色卡已经在这场战斗的参战名单里'
    case 40935:
      return '这个参战者已退出这场战斗'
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

function nz(v: number | null | undefined): string {
  return v === null || v === undefined ? '—' : String(v)
}

function fmtModifier(v: number | null | undefined): string {
  if (v === null || v === undefined) {
    return '—'
  }
  return v > 0 ? `+${v}` : String(v)
}

function isFirstStrikeOn(v: number | boolean | null | undefined): boolean {
  return v === true || v === 1
}

const finished = computed(() => detail.value !== null && detail.value.status !== 'ONGOING')

/** 参战名单候选：只列本战役「在用」的卡（不在用 → 后端 40400）。 */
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
    initiativeLabel: p.initiativeOrder === null ? '—' : String(p.initiativeOrder),
    combatLabel: p.combatStatus ? dict.label('CAMPAIGN_COMBAT_STATUS', p.combatStatus) : '—',
    combatStyle: p.combatStatus ? tagStyle('CAMPAIGN_COMBAT_STATUS', p.combatStatus) : {},
    statusLabel: p.participantStatus ? dict.label('BATTLE_PARTICIPANT_STATUS', p.participantStatus) : '—',
    statusStyle: p.participantStatus ? tagStyle('BATTLE_PARTICIPANT_STATUS', p.participantStatus) : {},
    joinRoundLabel: nz(p.joinRound),
    leftRoundLabel: nz(p.leftRound),
    canLeave: !finished.value && p.participantStatus !== 'LEFT',
    isLeft: p.participantStatus === 'LEFT'
  }))
)

const resultLabel = computed(() => {
  const d = detail.value
  if (!d) {
    return '—'
  }
  if (!d.result) {
    return '进行中'
  }
  return dict.label('BATTLE_RESULT', d.result) || d.result
})

const resultStyle = computed(() => (detail.value?.result ? tagStyle('BATTLE_RESULT', detail.value.result) : {}))

const buffAttrItems = computed(() => dict.items('CHAR_ATTR'))
const buffSourceItems = computed(() => dict.items('BATTLE_BUFF_SOURCE'))

const buffTargetOptions = computed(() =>
  (detail.value?.participants ?? []).map((p) => ({
    campaignCharacterId: p.campaignCharacterId,
    label: p.participantStatus
      ? `${participantName(p)}（${dict.label('BATTLE_PARTICIPANT_STATUS', p.participantStatus)}）`
      : participantName(p)
  }))
)

const buffViews = computed(() =>
  buffs.value.map((b) => ({
    ...b,
    targetLabel: b.characterName ?? b.campaignCharacterId,
    attrLabel: dict.label('CHAR_ATTR', b.attrCode) || b.attrCode,
    modifierLabel: fmtModifier(b.modifierValue),
    sourceLabel: `${dict.label('BATTLE_BUFF_SOURCE', b.sourceType) || b.sourceType} · ${b.sourceId}`,
    roundsLabel: b.remainingRounds > 0 ? String(b.remainingRounds) : `${b.remainingRounds}（已失效）`,
    effective: b.remainingRounds > 0,
    firstStrikeOn: isFirstStrikeOn(b.firstStrike)
  }))
)

function tagStyle(dictType: string, code: string | null | undefined): Record<string, string> {
  const color = dict.color(dictType, code)
  return color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
}

function participantName(p: BattleParticipantView): string {
  return p.characterName ?? p.campaignCharacterId
}

function mapLabel(m: MapView): string {
  return `${m.mapName}（${m.rowCount}×${m.colCount}）`
}

function characterLabel(c: CampaignCharacterView): string {
  const name = c.characterName ?? c.characterId
  const kind = c.characterKind ? dict.label('CHARACTER_KIND', c.characterKind) : ''
  return kind ? `${name}（${kind}）` : name
}

function statusLabel(status: string | null | undefined): string {
  return dict.label('BATTLE_STATUS', status) || '—'
}

function awardUpgradeText(award: {
  levelAfter: number
  levelsGained: number
  professionLevelAfter: number | null
  professionLevelsGained: number | null
}): string {
  return [
    levelUpLabel(award.levelAfter, award.levelsGained),
    professionLevelUpLabel(award.professionLevelAfter, award.professionLevelsGained)
  ]
    .filter((part) => part !== '')
    .join('；')
}

const expSummary = computed(() => {
  const info = finishInfo.value
  if (!info || !detail.value || info.battleId !== detail.value.battleId || info.expAwards.length === 0) {
    return null
  }
  const total = info.expAwards.reduce((sum, a) => sum + a.expAwarded, 0)
  return { count: info.expAwards.length, total, awards: info.expAwards }
})

const finishNoExpNote = computed(() => {
  const info = finishInfo.value
  if (!info || !detail.value || info.battleId !== detail.value.battleId || info.expAwards.length > 0) {
    return ''
  }
  return '本场按「中止」结束：中止不结算经验（§38.7）。'
})

const finishedElsewhereNote = computed(() => {
  const d = detail.value
  if (!d || d.status === 'ONGOING' || finishInfo.value !== null) {
    return ''
  }
  return `这场比赛已经结束（结果：${resultLabel.value}）。结束时的经验结算不在本页展示：请到玩家角色卡查看经验。`
})

async function loadBattles(): Promise<void> {
  try {
    battles.value = (await battleApi.list(props.campaignId)) ?? []
    usedMapIds.value = new Set(battles.value.map((b) => b.mapId))
  } catch (e) {
    battles.value = []
    usedMapIds.value = new Set()
    fail(e)
  }
}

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
    campaignCharacters.value = (await campaignCharacterApi.list(props.campaignId)) ?? []
  } catch (e) {
    campaignCharacters.value = []
    fail(e)
  }
}

async function loadDetail(): Promise<void> {
  const battleId = selectedBattleId.value
  if (!battleId) {
    detail.value = null
    buffs.value = []
    return
  }
  detailLoading.value = true
  try {
    detail.value = await battleApi.get(battleId)
    await loadBuffs()
  } catch (e) {
    detail.value = null
    buffs.value = []
    fail(e)
  } finally {
    detailLoading.value = false
  }
}

async function loadBuffs(): Promise<void> {
  const battleId = selectedBattleId.value
  if (!battleId) {
    buffs.value = []
    return
  }
  buffsLoading.value = true
  try {
    buffs.value = (await battleApi.buffs(battleId)) ?? []
  } catch (e) {
    buffs.value = []
    fail(e)
  } finally {
    buffsLoading.value = false
  }
}

async function loadAll(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    const detailOfCampaign = await campaignApi.get(props.campaignId)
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

async function openBattle(row: BattleView): Promise<void> {
  selectedBattleId.value = row.battleId
  addCharacterId.value = ''
  finishInfo.value = null
  buffTargetId.value = ''
  buffModifier.value = undefined
  buffSourceId.value = ''
  buffRounds.value = undefined
  if (!buffSourceType.value) {
    buffSourceType.value = 'SKILL'
  }
  await loadDetail()
  emit('changed')
}

async function doCreateBattle(): Promise<void> {
  if (!canCreate.value) {
    ElMessage.warning(createDisabledReason.value)
    return
  }
  await run(async () => {
    const created = await battleApi.create(props.campaignId, createMapId.value)
    ElMessage.success(`战斗已创建（状态：${statusLabel(created.status)}，回合号 ${nz(created.roundNo)}）`)
    createMapId.value = ''
    await loadBattles()
    await openBattle(created)
    emit('changed')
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
    emit('changed')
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
    emit('changed')
  })
}

const FINISH_RESULT_CODES = ['NPC_WIN', 'PLAYER_WIN', 'DRAW', 'ABORTED'] as const

function finishResultNode() {
  return h('div', { class: 'finish-pick' }, [
    h(
      'p',
      { class: 'finish-pick-tip' },
      '请选择这场战斗的结果（默认「中止」）：中止不结算经验，其余三种按 §38.7 结算。'
    ),
    h(
      ElRadioGroup,
      {
        modelValue: finishResult.value,
        'onUpdate:modelValue': (value: string | number | boolean | undefined) => {
          finishResult.value = String(value ?? 'ABORTED')
        },
        'data-testid': 'board-host-finish-result'
      },
      () =>
        FINISH_RESULT_CODES.map((code) =>
          h(ElRadio, { key: code, value: code }, () =>
            h('span', { 'data-testid': `board-host-finish-${code}` }, dict.label('BATTLE_RESULT', code) || code)
          )
        )
    )
  ])
}

function doFinish(): void {
  const battleId = selectedBattleId.value
  if (!battleId) {
    return
  }
  finishResult.value = 'ABORTED'
  void ElMessageBox.confirm(() => finishResultNode(), '结束战斗 · 选择结果', {
    type: 'warning',
    confirmButtonText: '确定',
    cancelButtonText: '取消',
    customClass: 'board-host-finish-box'
  })
    .then(() =>
      run(async () => {
        const done = await battleApi.finish(battleId, finishResult.value)
        finishInfo.value = done
        const resultText = done.result ? dict.label('BATTLE_RESULT', done.result) || done.result : '中止'
        ElMessage.success(
          `战斗已结束（结果：${resultText}）` +
            (done.expAwards.length > 0 ? `；已结算经验 ${done.expAwards.length} 人` : '；中止不结算经验')
        )
        await loadBattles()
        await loadDetail()
        emit('changed')
      })
    )
    .catch(() => undefined)
}

function confirmLeave(row: BattleParticipantView & { nameLabel?: string }): void {
  const battleId = selectedBattleId.value
  if (!battleId) {
    return
  }
  const name = row.characterName ?? row.campaignCharacterId
  void ElMessageBox.confirm(
    `确定让「${name}」中途退出这场战斗吗？退出后不能再行动、不能作为目标或增益目标，也不能重新加入；` +
      '已产生的行动记录会保留，退出者不参与经验结算。',
    '中途退出',
    { type: 'warning', confirmButtonText: '确定退出', cancelButtonText: '取消' }
  )
    .then(() =>
      run(async () => {
        const updated = await battleApi.leaveParticipant(battleId, row.participantId)
        ElMessage.success(
          `「${updated.characterName ?? name}」已退出这场战斗（退出回合 ${nz(updated.leftRound)}）`
        )
        await loadDetail()
        emit('changed')
      })
    )
    .catch(() => undefined)
}

async function doApplyBuff(): Promise<void> {
  const battleId = selectedBattleId.value
  if (!battleId) {
    return
  }
  if (!buffTargetId.value) {
    ElMessage.warning('请先选目标参战者')
    return
  }
  if (!buffAttrCode.value) {
    ElMessage.warning('请先选要修正的属性（字典 CHAR_ATTR）')
    return
  }
  if (buffModifier.value === undefined || buffModifier.value === null || buffModifier.value === 0) {
    ElMessage.warning('修正值必须是非 0 整数（契约 §38.3：|修正值| ≤ 999）')
    return
  }
  if (!buffSourceType.value) {
    ElMessage.warning('请先选来源类别（技能 / 物品）')
    return
  }
  if (!buffSourceId.value.trim()) {
    ElMessage.warning('请填来源 ID（技能 ID 或物品 ID，必须是真实存在且启用的定义）')
    return
  }
  if (buffRounds.value === undefined || buffRounds.value === null) {
    ElMessage.warning('请填剩余回合（1~99）')
    return
  }
  const body: BattleBuffApplyRequest = {
    targetCampaignCharacterId: buffTargetId.value,
    attrCode: buffAttrCode.value,
    modifierValue: buffModifier.value as number,
    sourceType: buffSourceType.value,
    sourceId: buffSourceId.value.trim(),
    remainingRounds: buffRounds.value as number,
    firstStrike: buffFirstStrike.value === 1 ? 1 : 0
  }
  await run(async () => {
    const created = await battleApi.applyBuff(battleId, body)
    ElMessage.success(
      `增益已施加：${created.characterName ?? created.campaignCharacterId} ` +
        `${dict.label('CHAR_ATTR', created.attrCode) || created.attrCode} ${fmtModifier(created.modifierValue)}，` +
        `剩余 ${created.remainingRounds} 回合` +
        (isFirstStrikeOn(created.firstStrike) ? '（必然先手）' : '')
    )
    buffModifier.value = undefined
    buffSourceId.value = ''
    buffRounds.value = undefined
    buffFirstStrike.value = 0
    await loadBuffs()
  })
}

watch(
  () => props.campaignId,
  () => {
    void dict.load()
    selectedBattleId.value = ''
    void loadAll()
  },
  { immediate: true }
)
</script>

<template>
  <div class="battle-host-panel" v-loading="loading" data-testid="board-host-panel">
    <!-- 建战斗 -->
    <div class="host-section">
      <div class="host-section-title">建战斗</div>
      <el-text size="small" type="info" class="host-hint">
        地图必须是本战役所用剧本下章节的地图（否则 40407）。
      </el-text>
      <div v-if="errorText" class="host-alert">
        <el-alert :title="errorText" type="error" :closable="false" />
      </div>
      <el-alert v-if="mapError" :title="mapError" type="warning" :closable="false" class="host-alert" />

      <div class="host-row">
        <el-select
          v-model="createMapId"
          data-testid="board-host-map-select"
          filterable
          clearable
          placeholder="选一张本战役剧本下的地图"
          class="host-w360"
        >
          <el-option v-for="m in candidateMaps" :key="m.mapId" :label="mapLabel(m)" :value="m.mapId" />
        </el-select>
        <el-button
          type="primary"
          :loading="acting"
          :disabled="!canCreate"
          data-testid="board-host-create"
          @click="doCreateBattle"
        >
          建战斗
        </el-button>
        <el-text v-if="!canCreate" size="small" type="warning" data-testid="board-host-create-reason">
          {{ createDisabledReason }}
        </el-text>
      </div>
    </div>

    <!-- 战斗列表 + 选中 -->
    <div class="host-section">
      <div class="host-section-title">
        战斗列表
        <el-button size="small" @click="loadBattles">刷新列表</el-button>
      </div>
      <el-table v-loading="loading" :data="battles" border data-testid="board-host-table" size="small">
        <el-table-column label="地图ID" min-width="200">
          <template #default="{ row }">
            <el-button link type="primary" @click="openBattle(row)">{{ row.mapId }}</el-button>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag size="small" :style="battleStatusStyle[row.battleId]">{{ statusLabel(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="回合号" width="80">
          <template #default="{ row }">{{ nz(row.roundNo) }}</template>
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
    </div>

    <!-- 选中战斗的详情与操作 -->
    <div class="host-section" v-loading="detailLoading" data-testid="board-host-detail">
      <div class="host-section-title">
        战斗详情{{ detail ? ` · ${detail.battleId}` : '' }}
      </div>
      <el-empty v-if="!detail" description="点上面战斗列表里的任意一行，看详情并操作。" />

      <template v-else>
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="状态">
            <el-tag size="small" :style="tagStyle('BATTLE_STATUS', detail.status)">
              {{ statusLabel(detail.status) }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="结果">
            <el-tag v-if="detail.result" size="small" :style="resultStyle" data-testid="board-host-result">
              {{ resultLabel }}
            </el-tag>
            <span v-else data-testid="board-host-result">{{ resultLabel }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="回合号">{{ nz(detail.roundNo) }}</el-descriptions-item>
          <el-descriptions-item label="地图ID">{{ detail.mapId }}</el-descriptions-item>
          <el-descriptions-item label="开始时间">{{ detail.startedAt ? new Date(detail.startedAt).toLocaleString() : '—' }}</el-descriptions-item>
          <el-descriptions-item label="结束时间">
            <span data-testid="board-host-ended-at">{{ detail.endedAt ? new Date(detail.endedAt).toLocaleString() : '—' }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <div v-if="expSummary" class="host-alert">
          <el-alert type="success" :closable="false">
            <template #title>
              已结算经验 {{ expSummary.count }} 人，共 {{ expSummary.total }} 点
              <span class="exp-detail">
                （<template v-for="(a, i) in expSummary.awards" :key="a.campaignCharacterId">
                  <template v-if="i > 0">、</template>{{ a.characterName ?? a.characterId }} {{ fmtModifier(a.expAwarded) }} → 现 {{ a.expNow }}<template
                    v-if="awardUpgradeText(a)"
                  >，{{ awardUpgradeText(a) }}</template>
                </template>）
              </span>
            </template>
          </el-alert>
        </div>
        <div v-else-if="finishNoExpNote" class="host-alert">
          <el-alert type="info" :closable="false" :title="finishNoExpNote" />
        </div>
        <div v-else-if="finishedElsewhereNote" class="host-alert">
          <el-alert type="info" :closable="false" :title="finishedElsewhereNote" />
        </div>

        <el-divider content-position="left">参战者</el-divider>

        <el-table :data="participantViews" border data-testid="board-host-participants" size="small">
          <el-table-column label="角色名" min-width="160">
            <template #default="{ row }">{{ row.nameLabel }}</template>
          </el-table-column>
          <el-table-column label="先手序号" width="100">
            <template #default="{ row }">
              <span data-testid="board-host-initiative">{{ row.initiativeLabel }}</span>
            </template>
          </el-table-column>
          <el-table-column label="战斗状态" width="120">
            <template #default="{ row }">
              <el-tag v-if="row.combatStatus" size="small" :style="row.combatStyle">{{ row.combatLabel }}</el-tag>
              <span v-else>—</span>
            </template>
          </el-table-column>
          <el-table-column label="参战状态" width="110">
            <template #default="{ row }">
              <el-tag size="small" :style="row.statusStyle" data-testid="board-host-participant-status">
                {{ row.statusLabel }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="加入回合" width="90">
            <template #default="{ row }">
              <span data-testid="board-host-join-round">{{ row.joinRoundLabel }}</span>
            </template>
          </el-table-column>
          <el-table-column label="退出回合" width="90">
            <template #default="{ row }">
              <span data-testid="board-host-left-round">{{ row.leftRoundLabel }}</span>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="110">
            <template #default="{ row }">
              <el-button
                v-if="row.canLeave"
                link
                type="warning"
                :loading="acting"
                data-testid="board-host-leave"
                @click="confirmLeave(row)"
              >
                中途退出
              </el-button>
              <span v-else data-testid="board-host-leave-none">—</span>
            </template>
          </el-table-column>
          <template #empty>
            <el-empty description="还没有参战者。用下面的下拉从本战役「在用」的角色卡里加。" />
          </template>
        </el-table>

        <el-divider content-position="left">主持操作</el-divider>

        <div class="host-row">
          <el-select
            v-model="addCharacterId"
            data-testid="board-host-add-participant-select"
            filterable
            clearable
            :disabled="finished"
            placeholder="选一张本战役「在用」的角色卡"
            class="host-w360"
          >
            <el-option
              v-for="c in participantOptions"
              :key="c.campaignCharacterId"
              :label="characterLabel(c)"
              :value="c.campaignCharacterId"
            />
          </el-select>
          <el-button :loading="acting" :disabled="finished" data-testid="board-host-add-participant" @click="doAddParticipant">
            加参战者
          </el-button>
          <el-button :loading="acting" :disabled="finished" data-testid="board-host-initiative-button" @click="doInitiative">
            结算先手
          </el-button>
          <el-button type="danger" :loading="acting" :disabled="finished" data-testid="board-host-finish" @click="doFinish">
            结束战斗
          </el-button>
          <el-text v-if="participantOptions.length === 0" size="small" type="warning">
            本战役还没有「在用」的角色卡：先去「战役角色卡」页放卡并启用。
          </el-text>
        </div>
        <el-text v-if="finished" size="small" type="info" data-testid="board-host-finished-note">
          战斗已结束：所有写操作都已禁用。
        </el-text>
      </template>
    </div>

    <!-- 增益 -->
    <div class="host-section" v-if="detail" v-loading="buffsLoading" data-testid="board-host-buff-card">
      <div class="host-section-title">
        增益（本场战斗）
        <el-button size="small" @click="loadBuffs">刷新增益</el-button>
      </div>

      <el-table :data="buffViews" border data-testid="board-host-buffs" size="small">
        <el-table-column label="目标" min-width="150">
          <template #default="{ row }">
            <span data-testid="board-host-buff-target">{{ row.targetLabel }}</span>
          </template>
        </el-table-column>
        <el-table-column label="属性" width="90">
          <template #default="{ row }">
            <span data-testid="board-host-buff-attr">{{ row.attrLabel }}</span>
          </template>
        </el-table-column>
        <el-table-column label="修正值" width="90">
          <template #default="{ row }">
            <span data-testid="board-host-buff-modifier">{{ row.modifierLabel }}</span>
          </template>
        </el-table-column>
        <el-table-column label="来源" min-width="220">
          <template #default="{ row }">
            <span data-testid="board-host-buff-source">{{ row.sourceLabel }}</span>
          </template>
        </el-table-column>
        <el-table-column label="先手" width="80">
          <template #default="{ row }">
            <el-tag v-if="row.firstStrikeOn" size="small" type="warning" data-testid="board-host-buff-first-strike">
              先手
            </el-tag>
            <span v-else data-testid="board-host-buff-first-strike">—</span>
          </template>
        </el-table-column>
        <el-table-column label="剩余回合" width="110">
          <template #default="{ row }">
            <el-tag v-if="row.effective" size="small" type="success" data-testid="board-host-buff-rounds">
              {{ row.roundsLabel }}
            </el-tag>
            <span v-else data-testid="board-host-buff-rounds">{{ row.roundsLabel }}</span>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="这场比赛还没有增益。用下面的表单施加一条。" />
        </template>
      </el-table>

      <el-divider content-position="left">施加增益</el-divider>

      <div class="host-row">
        <el-select
          v-model="buffTargetId"
          data-testid="board-host-buff-form-target"
          filterable
          clearable
          :disabled="finished"
          placeholder="目标参战者（含已退出者）"
          class="host-w260"
        >
          <el-option
            v-for="p in buffTargetOptions"
            :key="p.campaignCharacterId"
            :label="p.label"
            :value="p.campaignCharacterId"
          />
        </el-select>
        <el-select
          v-model="buffAttrCode"
          data-testid="board-host-buff-form-attr"
          clearable
          :disabled="finished"
          placeholder="属性（CHAR_ATTR）"
          class="host-w180"
        >
          <el-option
            v-for="item in buffAttrItems"
            :key="item.itemCode"
            :label="item.itemLabel"
            :value="item.itemCode"
          />
        </el-select>
        <el-input-number
          v-model="buffModifier"
          :precision="0"
          :min="-999"
          :max="999"
          :disabled="finished"
          data-testid="board-host-buff-form-modifier"
          placeholder="修正值（非 0）"
        />
        <el-select
          v-model="buffSourceType"
          data-testid="board-host-buff-form-source-type"
          :disabled="finished"
          placeholder="来源类别"
          class="host-w150"
        >
          <el-option
            v-for="item in buffSourceItems"
            :key="item.itemCode"
            :label="item.itemLabel"
            :value="item.itemCode"
          />
        </el-select>
        <el-input
          v-model="buffSourceId"
          :disabled="finished"
          data-testid="board-host-buff-form-source-id"
          placeholder="来源 ID（技能 ID / 物品 ID）"
          class="host-w260"
        />
        <el-input-number
          v-model="buffRounds"
          :precision="0"
          :min="1"
          :max="99"
          :disabled="finished"
          data-testid="board-host-buff-form-rounds"
          placeholder="剩余回合 1~99"
        />
        <el-switch
          v-model="buffFirstStrike"
          :active-value="1"
          :inactive-value="0"
          :disabled="finished"
          data-testid="board-host-buff-form-first-strike"
        />
        <el-text size="small" type="info">必然先手</el-text>
        <el-button type="primary" :loading="acting" :disabled="finished" data-testid="board-host-apply-buff" @click="doApplyBuff">
          施加增益
        </el-button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.battle-host-panel {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.host-section {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.host-section-title {
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 8px;
}
.host-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.host-hint {
  display: block;
}
.host-alert {
  margin-bottom: 4px;
}
.host-w360 {
  width: 360px;
}
.host-w260 {
  width: 260px;
}
.host-w180 {
  width: 180px;
}
.host-w150 {
  width: 150px;
}
.exp-detail {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
</style>

<style>
.board-host-finish-box .el-message-box__message {
  width: 100%;
}
.finish-pick {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.finish-pick-tip {
  margin: 0;
  color: var(--el-text-color-regular);
  font-size: 13px;
  line-height: 1.6;
}
.finish-pick .el-radio-group {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 16px;
}
</style>
