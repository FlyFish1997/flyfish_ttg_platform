<script setup lang="ts">
import { computed, h, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, ElRadio, ElRadioGroup } from 'element-plus'
import { ApiError } from '../../api/client'
import {
  battleApi,
  campaignApi,
  campaignCharacterApi,
  characterAbilityApi,
  characterItemApi,
  itemApi,
  mapApi,
  scenarioApi
} from '../../api/endpoints'
import type {
  CampaignActionView,
  BattleBuffApplyRequest,
  BattleBuffView,
  BattleDetailView,
  BattleFinishView,
  BattleParticipantView,
  BattleView,
  CampaignCharacterView,
  CampaignSkillCooldownView,
  CampaignView,
  CharacterItemView,
  CharacterSkillView,
  ExpAwardView,
  ItemView,
  MapView,
  SkillCostView
} from '../../api/types'
import { dict } from '../../stores/dict'
import { skillCostRowLabel, skillCostText } from '../ability/abilityShared'
import { levelUpLabel, professionLevelUpLabel } from '../../views/character/progressDisplay'

/**
 * **战役桌面「主持」区**（契约 **§57.7 第 2 点**）。
 *
 * 战斗台独立页已删，原战斗控制台**整体**并入桌面「主持」区，testid 前缀统一 `board-host-`：
 * 六个主持动作（建战斗 / 加参战者 / 结算先手 / 施加增益 / 中途退出 / 结束战斗）+ 战斗内的
 * 移动 / 使用物品 / 施放技能 / 武器伤害 / 下一回合——判据语义一条不减（§57.8）。
 * 全部沿用既有 `battleApi`（`frontend/src/api/endpoints.ts`，路径不变）。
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

// ---------- 移动（MOVE） ----------
const actorId = ref('')
const toRowNo = ref<number | undefined>(undefined)
const toColNo = ref<number | undefined>(undefined)
const battleMapSize = ref<{ rowCount: number; colCount: number } | null>(null)
const actionResult = ref<CampaignActionView | null>(null)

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

// ---------- 使用物品 / 施放技能 / 武器伤害（§39 / §44） ----------
const itemDefs = ref<ItemView[]>([])
const itemActorId = ref('')
const itemRows = ref<CharacterItemView[]>([])
const itemLoading = ref(false)
const selectedItemId = ref('')
const itemTargetId = ref('')
const castActorId = ref('')
const castSkills = ref<CharacterSkillView[]>([])
const castLoading = ref(false)
/** 行动者当前仍在冷却中的技能（只含 `remainingRounds >= 1` 的行；只按查询结果禁选，不做本地推算）。 */
const castCooldowns = ref<CampaignSkillCooldownView[]>([])
const castCooldownsLoading = ref(false)
/** 冷却查询失败时的说明（读不到不挡施放：后端仍会判）。 */
const castCooldownsNote = ref('')
const selectedSkillId = ref('')
const castTargetId = ref('')
const itemUseHint = ref('')
const skillCastHint = ref('')
const weaponActorId = ref('')
const weaponRows = ref<CharacterItemView[]>([])
const weaponLoading = ref(false)
const weaponRowsNote = ref('')
const selectedWeaponRowId = ref('')
const weaponTargetId = ref('')
const weaponDamageHint = ref('')

// ---------- 结束战斗（§38.3 / §45.3） ----------
const finishResult = ref('ABORTED')
const finishInfo = ref<BattleFinishView | null>(null)

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '请求被拒（参数不合法或前置不满足）：移动最常见的原因是行动者在这张战斗地图上还没有「在图中」的位置记录（移动前要先放位）；也可能是行动类型 / 参数不合法（ITEM_USE 缺 characterItemId、SKILL_CAST 的技能未装配或定义已停用）；施加增益时还可能是属性码 / 修正值（非 0 且绝对值 ≤ 999）/ 剩余回合（1~99）/ 来源类别不合法；武器伤害还可能是 characterItemId 不是武器 / 没装备在左手或右手 / 武器定义已停用（契约 §44.3 第 1 步，一律 40000）'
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
    case 40415:
      return '物品不存在，或物品定义已停用（使用物品要求定义启用、类型 = 消耗品、治疗量 ≥ 1）'
    case 40416:
      return '行动者身上没有这件持有物品（行不存在 / 不属于这个角色 / 不是 HELD / 数量为 0）'
    case 40423:
      return '技能不存在，或技能定义已停用（40422 是天赋不存在）'
    case 40018:
      return '该物品不能使用：只有启用的消耗品且治疗量 ≥ 1 才能用'
    case 40937:
      return '资源或物品不足，不能施放这个技能（后端 message 写明缺哪种：生命值 / 精神值 / 职业点 / 心灵点 / 物品）'
    case 40961:
      return '这个技能有多件可消耗的物品，请指定消耗哪一件（在「施放技能」区的物品消耗下拉里选）'
    case 40938:
      return '这个技能当前不能施放：战斗内施放要求定义增益持续回合 ≥ 1 且技能有可施放的效果行'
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
    case 40935:
      return '这个参战者已退出这场战斗（不能再行动、不能作为目标 / 增益目标，也不能重复退出）'
    case 40936:
      return '这个参战者是中途加入的，要到下一回合才能行动（契约 §38.3）'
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

const toRowMax = computed(() => (battleMapSize.value ? battleMapSize.value.rowCount - 1 : undefined))
const toColMax = computed(() => (battleMapSize.value ? battleMapSize.value.colCount - 1 : undefined))
const coordRangeNote = computed(() => {
  const size = battleMapSize.value
  return size
    ? `地图坐标从 0 开始：行列必须在 0..${size.rowCount - 1}（行）/ 0..${size.colCount - 1}（列）之内`
    : '地图坐标从 0 开始：行列必须在 0..行数−1 / 0..列数−1 之内'
})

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

const itemDefMap = computed(() => {
  const map = new Map<string, ItemView>()
  for (const def of itemDefs.value) {
    map.set(def.itemId, def)
  }
  return map
})

function itemNameOf(itemId: string | null | undefined): string {
  if (!itemId) {
    return '—'
  }
  return itemDefMap.value.get(itemId)?.itemName ?? itemId
}

function healOf(itemId: string | null | undefined): number {
  if (!itemId) {
    return 0
  }
  return itemDefMap.value.get(itemId)?.healAmount ?? 0
}

function weaponDamageOf(itemId: string | null | undefined): number {
  if (!itemId) {
    return 0
  }
  return itemDefMap.value.get(itemId)?.weaponDamage ?? 0
}

function characterIdOf(campaignCharacterId: string): string {
  return (
    campaignCharacters.value.find((c) => c.campaignCharacterId === campaignCharacterId)?.characterId ?? ''
  )
}

function participantNameOf(campaignCharacterId: string): string {
  const p = (detail.value?.participants ?? []).find((x) => x.campaignCharacterId === campaignCharacterId)
  return p ? participantName(p) : campaignCharacterId
}

const usableItemOptions = computed(() =>
  itemRows.value
    .filter((row) => row.status === 'HELD' && row.itemType === 'CONSUMABLE' && healOf(row.itemId) > 0)
    .map((row) => ({
      value: row.characterItemId,
      label: `${row.itemName ?? row.itemId}（治疗 ${healOf(row.itemId)} · 持有 ${row.quantity ?? 0} 件）`,
      row
    }))
)

const selectedItemRow = computed(
  () => itemRows.value.find((row) => row.characterItemId === selectedItemId.value) ?? null
)
const selectedItemHeal = computed(() => (selectedItemRow.value ? healOf(selectedItemRow.value.itemId) : 0))

const equippedWeaponOptions = computed(() =>
  weaponRows.value
    .filter(
      (row) =>
        row.status === 'HELD' &&
        row.itemType === 'WEAPON' &&
        (row.equipSlot === 'LEFT_HAND' || row.equipSlot === 'RIGHT_HAND')
    )
    .map((row) => ({
      value: row.characterItemId,
      label:
        `${row.itemName ?? row.itemId}` +
        `（${dict.label('EQUIP_SLOT', row.equipSlot ?? '') || row.equipSlot} · 武器伤害 ${weaponDamageOf(row.itemId)}）`,
      row
    }))
)

const selectedWeaponRow = computed(
  () => weaponRows.value.find((row) => row.characterItemId === selectedWeaponRowId.value) ?? null
)
const selectedWeaponDamage = computed(() =>
  selectedWeaponRow.value ? weaponDamageOf(selectedWeaponRow.value.itemId) : 0
)

function skillCostLabel(skill: CharacterSkillView): string {
  // 契约 §39.6：多条消耗明细，与技能列表 / 详情抽屉同一格式（无消耗 = 「不消耗」）
  return skillCostText(skill.costs)
}

function skillRoundsLabel(skill: CharacterSkillView): string {
  const rounds = skill.buffDurationRounds
  return rounds && rounds > 0 ? `${rounds} 回合` : '不产生增益'
}

/**
 * 冷却中行按 `skillId` 索引（只按后端查询结果禁选，**不做本地推算**）。
 *
 * 冷却按（战役角色卡, 技能）独立：同一技能在不同角色卡上各算各的。
 */
const castCooldownMap = computed<Map<string, CampaignSkillCooldownView>>(() => {
  const map = new Map<string, CampaignSkillCooldownView>()
  for (const row of castCooldowns.value) {
    if (row?.skillId) {
      map.set(row.skillId, row)
    }
  }
  return map
})

/** 某技能还需等几个回合（0 = 不在冷却中 / 可施放）。 */
function castCooldownRemainingOf(skillId: string): number {
  return castCooldownMap.value.get(skillId)?.remainingRounds ?? 0
}

const equippedSkillOptions = computed(() =>
  castSkills.value
    .filter((skill) => skill.status === 'EQUIPPED')
    .map((skill) => {
      const remaining = castCooldownRemainingOf(skill.skillId)
      const cooldownText = remaining > 0 ? ` · 冷却中（还需 ${remaining} 回合）` : ''
      return {
        value: skill.characterSkillId,
        label:
          `${skill.skillName ?? skill.skillId}（消耗 ${skillCostLabel(skill)} · 增益 ${skillRoundsLabel(skill)}）` +
          cooldownText,
        disabled: remaining > 0,
        skill
      }
    })
)

const selectedCastSkill = computed(
  () => castSkills.value.find((skill) => skill.characterSkillId === selectedSkillId.value) ?? null
)

/** 选中技能仍在冷却中时的禁用原因（按钮禁用 + 文案，不做无声禁用）。 */
const selectedCastSkillCooldownReason = computed(() => {
  const skill = selectedCastSkill.value
  if (!skill) {
    return ''
  }
  const row = castCooldownMap.value.get(skill.skillId)
  if (!row || row.remainingRounds < 1) {
    return ''
  }
  return `该技能冷却中（还需 ${row.remainingRounds} 回合，第 ${row.readyRoundNo} 回合才能再施放）：换一个技能，或推进到该回合。`
})
const selectedCastSkillOnCooldown = computed(() => selectedCastSkillCooldownReason.value !== '')

/** 施放技能区的冷却汇总（有冷却行才显示）。 */
const castCooldownSummary = computed(() => {
  if (castCooldowns.value.length === 0) {
    return ''
  }
  const parts = castCooldowns.value.map(
    (row) =>
      `${row.skillName || row.skillId}（还需 ${row.remainingRounds} 回合，第 ${row.readyRoundNo} 回合可再施放）`
  )
  return `冷却中：${parts.join('、')}`
})

// ---------- 施放技能的物品消耗（契约 §39.6）----------
//
// 技能里有 ITEM 消耗行时，每条行都要指定扣哪一件持有物品。候选规则与后端同口径：
// `status = HELD`、`equipSlot` 为空（散放）、数量 ≥ 该行消耗量、匹配 `itemId` 或 `itemType`。
// 候选只有 1 件自动选中；多件必须由用户选（未选 → 前端先拦，后端回 40961）。
const castItemRows = ref<CharacterItemView[]>([])
const castItemRowsLoading = ref(false)
const castItemRowsError = ref('')
/** 每条 ITEM 消耗行 → 选中的持有行 id（键 = `skillCostId`）。 */
const castCostItemChoice = ref<Record<string, string>>({})

const itemCostRows = computed<SkillCostView[]>(() =>
  (selectedCastSkill.value?.costs ?? []).filter((cost) => cost.costType === 'ITEM')
)

/** 某条 ITEM 消耗行的候选持有行（规则见上方注释；与后端 `itemCandidates` 同一口径）。 */
function castCostCandidates(cost: SkillCostView): CharacterItemView[] {
  return castItemRows.value.filter(
    (row) =>
      row.status === 'HELD' &&
      !row.equipSlot &&
      (row.quantity ?? 1) >= cost.costAmount &&
      (cost.itemId ? row.itemId === cost.itemId : cost.itemType ? row.itemType === cost.itemType : false)
  )
}

/** 切换技能 / 行动者时重算：候选唯一就自动选中，多件留空等用户选。 */
function resetCastCostChoices(): void {
  const next: Record<string, string> = {}
  for (const cost of itemCostRows.value) {
    const candidates = castCostCandidates(cost)
    next[cost.skillCostId] = candidates.length === 1 ? candidates[0].characterItemId : ''
  }
  castCostItemChoice.value = next
}

async function loadCastItemRows(): Promise<void> {
  const characterId = characterIdOf(castActorId.value)
  castItemRowsError.value = ''
  if (!characterId) {
    castItemRows.value = []
    castCostItemChoice.value = {}
    return
  }
  castItemRowsLoading.value = true
  try {
    const data = await characterItemApi.list(characterId)
    castItemRows.value = (data?.items ?? []).filter((row) => row.status === 'HELD')
  } catch (e) {
    castItemRows.value = []
    if (e instanceof ApiError && (e.code === 40406 || e.code === 40302)) {
      castItemRowsError.value =
        '读不到该行动者身上的物品（玩家卡的持有物品只有卡主本人能读，§26.3）：本面板无法替你选物品消耗；' +
        '候选唯一时服务端会自动扣，多件候选请让卡主自行处理。'
    } else {
      castItemRowsError.value = errText(e)
    }
  } finally {
    castItemRowsLoading.value = false
    resetCastCostChoices()
  }
}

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

function awardUpgradeText(award: ExpAwardView): string {
  return [
    levelUpLabel(award.levelAfter, award.levelsGained),
    professionLevelUpLabel(award.professionLevelAfter, award.professionLevelsGained)
  ]
    .filter((part) => part !== '')
    .join('；')
}

const expTotal = computed(() =>
  (finishInfo.value?.expAwards ?? []).reduce((sum, a) => sum + a.expAwarded, 0)
)

const expSummary = computed(() => {
  const info = finishInfo.value
  if (!info || !detail.value || info.battleId !== detail.value.battleId || info.expAwards.length === 0) {
    return null
  }
  return { count: info.expAwards.length, total: expTotal.value, awards: info.expAwards }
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

const resultFields = computed(() => {
  const r = actionResult.value
  if (!r) {
    return []
  }
  return [
    { label: '行动ID', value: r.actionId },
    { label: '回合号', value: nz(r.roundNo) },
    {
      label: '行动类型',
      value:
        dict.label('CAMPAIGN_ACTION_TYPE', r.actionType) ||
        dict.label('BATTLE_ACTION_TYPE', r.actionType) ||
        r.actionType
    },
    { label: '行动者战役角色ID', value: r.actorCampaignCharacterId ?? '—' },
    { label: '目标战役角色ID', value: r.targetCampaignCharacterId ?? '—' },
    { label: '起点行', value: nz(r.fromRowNo) },
    { label: '起点列', value: nz(r.fromColNo) },
    { label: '终点行', value: nz(r.toRowNo) },
    { label: '终点列', value: nz(r.toColNo) },
    { label: '体力消耗', value: nz(r.staminaCost) },
    { label: '技能ID', value: r.skillId ?? '—' },
    { label: '物品ID', value: r.itemId ?? '—' },
    { label: '物品名', value: r.itemId ? itemNameOf(r.itemId) : '—' },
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

async function loadItemDefs(): Promise<void> {
  try {
    itemDefs.value = (await itemApi.list()) ?? []
  } catch {
    itemDefs.value = []
  }
}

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
    buffs.value = []
    return
  }
  detailLoading.value = true
  try {
    const loaded = await battleApi.get(battleId)
    detail.value = loaded
    battleMapSize.value = await resolveMapSize(loaded.mapId)
    await loadBuffs()
  } catch (e) {
    detail.value = null
    battleMapSize.value = null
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

async function loadItemRows(): Promise<void> {
  const characterId = characterIdOf(itemActorId.value)
  if (!characterId) {
    itemRows.value = []
    return
  }
  itemLoading.value = true
  try {
    const data = await characterItemApi.list(characterId)
    itemRows.value = (data?.items ?? []).filter((row) => row.status === 'HELD')
  } catch (e) {
    itemRows.value = []
    fail(e)
  } finally {
    itemLoading.value = false
  }
}

async function loadWeaponRows(): Promise<void> {
  const characterId = characterIdOf(weaponActorId.value)
  weaponRowsNote.value = ''
  if (!characterId) {
    weaponRows.value = []
    return
  }
  weaponLoading.value = true
  try {
    const data = await characterItemApi.list(characterId)
    weaponRows.value = (data?.items ?? []).filter((row) => row.status === 'HELD')
  } catch (e) {
    weaponRows.value = []
    if (e instanceof ApiError && (e.code === 40406 || e.code === 40302)) {
      weaponRowsNote.value =
        '读不到该行动者身上的装备（玩家卡的持有物品只有卡主本人能读，§26.3）：本面板按「空手」结算；' +
        '要选武器请选店主自己的 NPC 卡。'
    } else {
      weaponRowsNote.value = errText(e)
    }
  } finally {
    weaponLoading.value = false
  }
}

async function loadCastSkills(): Promise<void> {
  const characterId = characterIdOf(castActorId.value)
  if (!characterId) {
    castSkills.value = []
    return
  }
  castLoading.value = true
  try {
    const data = await characterAbilityApi.get(characterId)
    castSkills.value = data?.skills ?? []
  } catch (e) {
    castSkills.value = []
    fail(e)
  } finally {
    castLoading.value = false
  }
}

/**
 * 读**行动者**的技能冷却（`GET /api/campaigns/{campaignId}/characters/{id}/skill-cooldowns`）。
 *
 * `castActorId` 存的就是战役角色卡行 id（不是 characterId），直接拼路径。
 * 读失败不挡施放（后端仍会回 40965），只在面板上给一句说明。
 */
async function loadCastCooldowns(): Promise<void> {
  const campaignCharacterId = castActorId.value
  castCooldowns.value = []
  castCooldownsNote.value = ''
  if (!campaignCharacterId) {
    return
  }
  castCooldownsLoading.value = true
  try {
    const data = await campaignCharacterApi.skillCooldowns(props.campaignId, campaignCharacterId)
    // 换行动者后旧回包直接丢弃（同一套「后发起胜出」的写法）
    if (campaignCharacterId !== castActorId.value) {
      return
    }
    castCooldowns.value = data?.cooldowns ?? []
  } catch (e) {
    if (campaignCharacterId !== castActorId.value) {
      return
    }
    castCooldowns.value = []
    castCooldownsNote.value = `读不到技能冷却（${errText(e)}）：冷却中的技能后端仍会拦（40965）`
  } finally {
    if (campaignCharacterId === castActorId.value) {
      castCooldownsLoading.value = false
    }
  }
}

watch(itemActorId, () => {
  selectedItemId.value = ''
  itemRows.value = []
  void loadItemRows()
})

watch(castActorId, () => {
  selectedSkillId.value = ''
  castSkills.value = []
  castCooldowns.value = []
  castCooldownsNote.value = ''
  castItemRows.value = []
  castItemRowsError.value = ''
  castCostItemChoice.value = {}
  void loadCastSkills()
  // 选行动者后读冷却（与技能清单并行；换人时旧回包由 loadCastCooldowns 自己丢弃）
  void loadCastCooldowns()
  void loadCastItemRows()
})

// 换技能时重算物品消耗候选（唯一候选自动选中；契约 §39.6）
watch(selectedSkillId, () => {
  resetCastCostChoices()
})

watch(weaponActorId, () => {
  selectedWeaponRowId.value = ''
  weaponRows.value = []
  void loadWeaponRows()
})

async function loadAll(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    const detailOfCampaign = await campaignApi.get(props.campaignId)
    campaign.value = detailOfCampaign
    await Promise.all([
      loadBattles(),
      loadMaps(detailOfCampaign.scenarioId),
      loadCampaignCharacters(),
      loadItemDefs()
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

async function openBattle(row: BattleView): Promise<void> {
  selectedBattleId.value = row.battleId
  actorId.value = ''
  addCharacterId.value = ''
  toRowNo.value = undefined
  toColNo.value = undefined
  actionResult.value = null
  finishInfo.value = null
  buffTargetId.value = ''
  buffModifier.value = undefined
  buffSourceId.value = ''
  buffRounds.value = undefined
  itemActorId.value = ''
  itemTargetId.value = ''
  selectedItemId.value = ''
  itemRows.value = []
  itemUseHint.value = ''
  castActorId.value = ''
  castTargetId.value = ''
  selectedSkillId.value = ''
  castSkills.value = []
  castCooldowns.value = []
  castCooldownsNote.value = ''
  castItemRows.value = []
  castItemRowsError.value = ''
  castCostItemChoice.value = {}
  skillCastHint.value = ''
  weaponActorId.value = ''
  weaponRows.value = []
  weaponRowsNote.value = ''
  selectedWeaponRowId.value = ''
  weaponTargetId.value = ''
  weaponDamageHint.value = ''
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
    actionResult.value = await campaignApi.act(props.campaignId, {
      battleId,
      actionType: 'MOVE',
      actorCampaignCharacterId: actorId.value,
      toRowNo: toRowNo.value,
      toColNo: toColNo.value
    })
    ElMessage.success('移动已执行，见下面的「本次行动结果」')
    await loadDetail()
    emit('changed')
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

async function doUseItem(): Promise<void> {
  const battleId = selectedBattleId.value
  if (!battleId) {
    return
  }
  if (!itemActorId.value) {
    ElMessage.warning('请先选行动者（物品必须由该角色本人持有）')
    return
  }
  if (!selectedItemId.value) {
    ElMessage.warning('请选要使用的消耗品（只列行动者身上「持有中 + 治疗量 > 0」的消耗品）')
    return
  }
  if (!itemTargetId.value) {
    ElMessage.warning('请选目标参战者（可以是本场「不可战斗」的参战者，但不能是已退出者）')
    return
  }
  const row = selectedItemRow.value
  const targetId = itemTargetId.value
  itemUseHint.value = ''
  await run(async () => {
    const result = await campaignApi.act(props.campaignId, {
      battleId,
      actionType: 'ITEM_USE',
      actorCampaignCharacterId: itemActorId.value,
      targetCampaignCharacterId: targetId,
      characterItemId: selectedItemId.value
    })
    actionResult.value = result
    itemUseHint.value =
      `已使用「${row?.itemName ?? itemNameOf(result.itemId)}」：` +
      `${participantNameOf(targetId)} 生命 ${nz(result.healthBefore)} → ${nz(result.healthAfter)}（消耗 1 件）`
    ElMessage.success(itemUseHint.value)
    selectedItemId.value = ''
    await loadDetail()
    await loadItemRows()
  })
}

async function doCastSkill(): Promise<void> {
  const battleId = selectedBattleId.value
  if (!battleId) {
    return
  }
  if (!castActorId.value) {
    ElMessage.warning('请先选行动者（技能必须是它已装配的技能）')
    return
  }
  if (!selectedSkillId.value) {
    ElMessage.warning('请选要施放的技能（只列行动者「已装配」的技能）')
    return
  }
  // 冷却（只按后端查询结果拦，不做本地推算）：按钮已禁用，这里再兜一层，避免旧选中值残留
  if (selectedCastSkillOnCooldown.value) {
    ElMessage.warning(selectedCastSkillCooldownReason.value)
    return
  }
  if (!castTargetId.value) {
    ElMessage.warning('请选目标参战者（可以是本场「不可战斗」的参战者，但不能是已退出者）')
    return
  }
  const skill = selectedCastSkill.value
  const targetId = castTargetId.value
  // 物品消耗（契约 §39.6）：候选多件必须指定；候选唯一已在切换技能时自动选中。
  // 持有物品读不到时不在这里拦（玩家卡的物品只有卡主能读），交给后端按候选数判定。
  if (castItemRowsError.value === '') {
    for (const cost of itemCostRows.value) {
      const candidates = castCostCandidates(cost)
      const chosen = castCostItemChoice.value[cost.skillCostId]
      if (candidates.length === 0) {
        ElMessage.warning(
          `行动者没有可消耗的「${skillCostRowLabel(cost)}」：需要 ${cost.costAmount} 件、` +
            '且必须是散放（未装备）且数量足够的持有物品'
        )
        return
      }
      if (candidates.length > 1 && !chosen) {
        ElMessage.warning(`「${skillCostRowLabel(cost)}」有多件可消耗的物品，请指定消耗哪一件`)
        return
      }
    }
  }
  const costItems = itemCostRows.value
    .map((cost) => ({
      skillCostId: cost.skillCostId,
      characterItemId: castCostItemChoice.value[cost.skillCostId] ?? ''
    }))
    .filter((choice) => choice.characterItemId !== '')
  const actBody: Parameters<typeof campaignApi.act>[1] = {
    battleId,
    actionType: 'SKILL_CAST',
    actorCampaignCharacterId: castActorId.value,
    targetCampaignCharacterId: targetId,
    skillId: skill?.skillId ?? ''
  }
  if (costItems.length > 0) {
    actBody.costItems = costItems
  }
  skillCastHint.value = ''
  await run(async () => {
    actionResult.value = await campaignApi.act(props.campaignId, actBody)
    skillCastHint.value =
      `已施放「${skill?.skillName ?? skill?.skillId ?? ''}」：目标 ${participantNameOf(targetId)}，` +
      `消耗 ${skill ? skillCostLabel(skill) : '—'}；增益持续 ${skill ? skillRoundsLabel(skill) : '—'}（不产伤害）`
    ElMessage.success(skillCastHint.value)
    await loadDetail()
    // 扣完物品后重读持有行：数量 / 候选会变，选中的行也可能已被扣光（契约 §39.6）
    await loadCastItemRows()
    // 施放成功后冷却 / 战役回合可能变化：按后端查询结果重读（不做本地推算）
    await loadCastCooldowns()
  })
}

async function doWeaponDamage(): Promise<void> {
  const battleId = selectedBattleId.value
  if (!battleId) {
    return
  }
  if (!weaponActorId.value) {
    ElMessage.warning('请先选行动者（必须是参战名单里的角色卡）')
    return
  }
  if (!weaponTargetId.value) {
    ElMessage.warning('请选目标参战者（可以是本场「不可战斗」的参战者，但不能是已退出者）')
    return
  }
  const targetId = weaponTargetId.value
  const weaponRow = selectedWeaponRow.value
  const body: Parameters<typeof campaignApi.act>[1] = {
    battleId,
    actionType: 'WEAPON_DAMAGE',
    actorCampaignCharacterId: weaponActorId.value,
    targetCampaignCharacterId: targetId
  }
  if (selectedWeaponRowId.value) {
    body.characterItemId = selectedWeaponRowId.value
  }
  weaponDamageHint.value = ''
  await run(async () => {
    const result = await campaignApi.act(props.campaignId, body)
    actionResult.value = result
    const weaponName = weaponRow ? (weaponRow.itemName ?? itemNameOf(weaponRow.itemId)) : '空手（武器修正 0）'
    const outcome =
      result.isHit === 1
        ? `命中：伤害 ${nz(result.damageValue)}，目标生命 ${nz(result.healthBefore)} → ${nz(result.healthAfter)}`
        : `未命中：不扣生命（伤害相关字段留空），目标生命 ${nz(result.healthBefore)} → ${nz(result.healthAfter)}`
    weaponDamageHint.value =
      `${weaponName} → ${participantNameOf(targetId)}；` +
      `命中值 ${nz(result.hitValue)} / 骰值 ${nz(result.hitRoll)}；${outcome}`
    ElMessage.success(`武器伤害已结算（${result.isHit === 1 ? '命中' : '未命中'}）`)
    selectedWeaponRowId.value = ''
    await loadDetail()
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
        地图必须是本战役所用剧本下章节的地图（否则 40407）；参战者只能是本战役里「在用」的角色卡。
      </el-text>
      <div v-if="errorText" data-testid="board-host-error" class="host-alert">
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
          <el-descriptions-item label="开始时间">{{ fmtDateTime(detail.startedAt) }}</el-descriptions-item>
          <el-descriptions-item label="结束时间">
            <span data-testid="board-host-ended-at">{{ fmtDateTime(detail.endedAt) }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <div v-if="expSummary" data-testid="board-host-exp-hint" class="host-alert">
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
        <div v-else-if="finishNoExpNote" data-testid="board-host-exp-none" class="host-alert">
          <el-alert type="info" :closable="false" :title="finishNoExpNote" />
        </div>
        <div v-else-if="finishedElsewhereNote" data-testid="board-host-finished-elsewhere-note" class="host-alert">
          <el-alert type="info" :closable="false" :title="finishedElsewhereNote" />
        </div>

        <el-divider content-position="left">参战者</el-divider>

        <el-table :data="participantViews" border data-testid="board-host-participants" size="small">
          <el-table-column label="角色名" min-width="160">
            <template #default="{ row }">{{ row.nameLabel }}</template>
          </el-table-column>
          <el-table-column label="先手序号" width="100">
            <template #default="{ row }">
              <span data-testid="board-host-initiative-cell">{{ row.initiativeLabel }}</span>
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
            data-testid="board-host-participant-select"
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
          <el-button :loading="acting" :disabled="finished" data-testid="board-host-initiative" @click="doInitiative">
            结算先手
          </el-button>
          <el-text v-if="participantOptions.length === 0" size="small" type="warning">
            本战役还没有「在用」的角色卡：先去「战役角色卡」页放卡并启用。
          </el-text>
        </div>

        <el-divider content-position="left">移动（MOVE）</el-divider>

        <div class="host-row">
          <el-select
            v-model="actorId"
            data-testid="board-host-actor-select"
            filterable
            clearable
            :disabled="finished"
            placeholder="选行动者（参战名单里的卡）"
            class="host-w360"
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
            data-testid="board-host-to-row"
            placeholder="目标行"
          />
          <el-input-number
            v-model="toColNo"
            :min="0"
            :max="toColMax"
            :disabled="finished"
            data-testid="board-host-to-col"
            placeholder="目标列"
          />
          <el-button type="primary" :loading="acting" :disabled="finished" data-testid="board-host-move-button" @click="doMove">
            移动
          </el-button>
        </div>
        <div class="host-row">
          <el-text size="small" type="info" data-testid="board-host-coord-base-note">{{ coordRangeNote }}</el-text>
        </div>
        <div class="host-row">
          <el-text size="small" type="warning" data-testid="board-host-move-precondition">
            移动的前置：行动者必须在这张战斗地图上已有「在图中」的位置记录，否则移动会被拒 40000。
          </el-text>
        </div>

        <el-divider content-position="left">使用物品（ITEM_USE）</el-divider>

        <div class="host-row">
          <el-select
            v-model="itemActorId"
            data-testid="board-host-item-actor"
            filterable
            clearable
            :disabled="finished"
            placeholder="选行动者（物品的持有者）"
            class="host-w260"
          >
            <el-option
              v-for="p in detail.participants"
              :key="p.participantId"
              :label="participantName(p)"
              :value="p.campaignCharacterId"
            />
          </el-select>
          <el-select
            v-model="selectedItemId"
            data-testid="board-host-item-select"
            filterable
            clearable
            :disabled="finished || itemLoading || !itemActorId"
            :loading="itemLoading"
            placeholder="选行动者身上的消耗品"
            class="host-w360"
          >
            <el-option v-for="o in usableItemOptions" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
          <el-select
            v-model="itemTargetId"
            data-testid="board-host-item-target"
            filterable
            clearable
            :disabled="finished"
            placeholder="目标参战者（可为不可战斗者）"
            class="host-w260"
          >
            <el-option
              v-for="p in buffTargetOptions"
              :key="p.campaignCharacterId"
              :label="p.label"
              :value="p.campaignCharacterId"
            />
          </el-select>
          <el-button type="primary" :loading="acting" :disabled="finished" data-testid="board-host-item-use" @click="doUseItem">
            使用物品
          </el-button>
        </div>
        <div v-if="selectedItemRow" class="host-row">
          <el-text size="small" type="info" data-testid="board-host-item-heal">
            治疗量 <b>{{ selectedItemHeal }}</b>；持有 {{ selectedItemRow.quantity ?? 0 }} 件；
            使用后消耗 1 件（满血也能用，物品照样消耗；目标当前生命 ≤ 0 时从 0 起算）
          </el-text>
        </div>

        <el-divider content-position="left">施放技能（SKILL_CAST）</el-divider>

        <div class="host-row">
          <el-select
            v-model="castActorId"
            data-testid="board-host-cast-actor"
            filterable
            clearable
            :disabled="finished"
            placeholder="选行动者（技能的装配者）"
            class="host-w260"
          >
            <el-option
              v-for="p in detail.participants"
              :key="p.participantId"
              :label="participantName(p)"
              :value="p.campaignCharacterId"
            />
          </el-select>
          <el-select
            v-model="selectedSkillId"
            data-testid="board-host-cast-skill"
            filterable
            clearable
            :disabled="finished || castLoading || castCooldownsLoading || !castActorId"
            :loading="castLoading || castCooldownsLoading"
            placeholder="选行动者已装配的技能"
            class="host-w360"
          >
            <el-option
              v-for="o in equippedSkillOptions"
              :key="o.value"
              :label="o.label"
              :value="o.value"
              :disabled="o.disabled"
            />
          </el-select>
          <el-select
            v-model="castTargetId"
            data-testid="board-host-cast-target"
            filterable
            clearable
            :disabled="finished"
            placeholder="目标参战者（可为不可战斗者）"
            class="host-w260"
          >
            <el-option
              v-for="p in buffTargetOptions"
              :key="p.campaignCharacterId"
              :label="p.label"
              :value="p.campaignCharacterId"
            />
          </el-select>
          <el-button
            type="primary"
            :loading="acting"
            :disabled="finished || (itemCostRows.length > 0 && castItemRowsLoading) || selectedCastSkillOnCooldown"
            data-testid="board-host-cast-button"
            @click="doCastSkill"
          >
            施放技能
          </el-button>
        </div>
        <!-- 冷却（只按后端查询结果禁选，不做本地推算）：有冷却行时点名「还需 N 回合」 -->
        <div v-if="castCooldownSummary" class="host-row">
          <el-text size="small" type="warning" data-testid="board-host-cast-cooldown">
            {{ castCooldownSummary }}
          </el-text>
        </div>
        <div v-if="castCooldownsNote" class="host-row">
          <el-text size="small" type="info" data-testid="board-host-cast-cooldown-note">
            {{ castCooldownsNote }}
          </el-text>
        </div>
        <div v-if="selectedCastSkillOnCooldown" class="host-row">
          <el-text size="small" type="warning" data-testid="board-host-cast-cooldown-blocked">
            {{ selectedCastSkillCooldownReason }}
          </el-text>
        </div>
        <div v-if="selectedCastSkill" class="host-row">
          <el-text size="small" type="info" data-testid="board-host-cast-cost">
            消耗 <b>{{ skillCostLabel(selectedCastSkill) }}</b>；增益持续
            <b>{{ skillRoundsLabel(selectedCastSkill) }}</b>（战斗内生成增益、不产伤害；资源 / 物品不足 40937、
            多件物品未指定 40961 / 技能不可施放 40938）
          </el-text>
        </div>
        <!--
          物品消耗（契约 §39.6）：技能每条 ITEM 消耗行一个下拉。候选 = 行动者持有行里
          status = HELD、未装备（散放）、数量 ≥ 该行消耗量、匹配 itemId / itemType 的那些；
          候选只有一件时切换技能即自动选中，多件必须由用户选（未选点「施放技能」会被拦下）。
        -->
        <div
          v-for="cost in itemCostRows"
          :key="cost.skillCostId"
          class="host-row"
          data-testid="board-cast-cost-row"
        >
          <el-text size="small" type="info">消耗物品：{{ skillCostRowLabel(cost) }}</el-text>
          <el-select
            v-model="castCostItemChoice[cost.skillCostId]"
            :data-testid="`board-cast-cost-item-${cost.skillCostId}`"
            filterable
            clearable
            :disabled="finished || castItemRowsLoading"
            :loading="castItemRowsLoading"
            placeholder="选要消耗的持有物品"
            class="host-w360"
          >
            <el-option
              v-for="candidate in castCostCandidates(cost)"
              :key="candidate.characterItemId"
              :label="`${candidate.itemName ?? candidate.itemId}（持有 ${candidate.quantity ?? 1} 件）`"
              :value="candidate.characterItemId"
            />
          </el-select>
        </div>
        <div v-if="castItemRowsError" class="host-row">
          <el-text size="small" type="warning" data-testid="board-host-cast-cost-note">
            {{ castItemRowsError }}
          </el-text>
        </div>

        <el-divider content-position="left">武器伤害（WEAPON_DAMAGE）</el-divider>

        <div class="host-row">
          <el-select
            v-model="weaponActorId"
            data-testid="board-host-weapon-actor"
            filterable
            clearable
            :disabled="finished"
            placeholder="选行动者（武器的持有与装备者）"
            class="host-w260"
          >
            <el-option
              v-for="p in detail.participants"
              :key="p.participantId"
              :label="participantName(p)"
              :value="p.campaignCharacterId"
            />
          </el-select>
          <el-select
            v-model="selectedWeaponRowId"
            data-testid="board-host-weapon-select"
            filterable
            clearable
            :disabled="finished || weaponLoading || !weaponActorId"
            :loading="weaponLoading"
            placeholder="选武器（不选 = 空手）"
            class="host-w360"
          >
            <el-option label="空手（武器修正 0）" value="" />
            <el-option v-for="o in equippedWeaponOptions" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
          <el-select
            v-model="weaponTargetId"
            data-testid="board-host-weapon-target"
            filterable
            clearable
            :disabled="finished"
            placeholder="目标参战者（可为不可战斗者）"
            class="host-w260"
          >
            <el-option
              v-for="p in buffTargetOptions"
              :key="p.campaignCharacterId"
              :label="p.label"
              :value="p.campaignCharacterId"
            />
          </el-select>
          <el-button
            type="primary"
            :loading="acting"
            :disabled="finished"
            data-testid="board-host-weapon-damage"
            @click="doWeaponDamage"
          >
            武器伤害
          </el-button>
        </div>
        <div v-if="selectedWeaponRow" class="host-row">
          <el-text size="small" type="info" data-testid="board-host-weapon-damage-tip">
            武器 <b>{{ selectedWeaponRow.itemName ?? selectedWeaponRow.itemId }}</b>
            （{{ dict.label('EQUIP_SLOT', selectedWeaponRow.equipSlot ?? '') || selectedWeaponRow.equipSlot }}）：
            武器修正 <b>{{ selectedWeaponDamage }}</b>；命中 / 伤害仍按 §44.3 公式在后端结算（前端不重算）
          </el-text>
        </div>
        <div v-else class="host-row">
          <el-text size="small" type="info" data-testid="board-host-weapon-damage-tip">
            未选武器 = <b>空手</b>：行动成立，武器修正按 0（契约 §44.1 决策 3；不是错误）。
          </el-text>
        </div>
        <div v-if="weaponRowsNote" class="host-row">
          <el-text size="small" type="warning" data-testid="board-host-weapon-rows-note">{{ weaponRowsNote }}</el-text>
        </div>

        <div v-if="itemUseHint" data-testid="board-host-item-hint" class="host-alert">
          <el-alert type="success" :closable="false" :title="itemUseHint" />
        </div>
        <div v-if="skillCastHint" data-testid="board-host-cast-hint" class="host-alert">
          <el-alert type="success" :closable="false" :title="skillCastHint" />
        </div>
        <div v-if="weaponDamageHint" data-testid="board-host-weapon-hint" class="host-alert">
          <el-alert type="success" :closable="false" :title="weaponDamageHint" />
        </div>

        <div class="host-row">
          <el-button :loading="acting" :disabled="finished" data-testid="board-host-next-round" @click="doNextRound">
            下一回合
          </el-button>
          <el-button type="danger" :loading="acting" :disabled="finished" data-testid="board-host-finish" @click="doFinish">
            结束战斗
          </el-button>
          <el-text size="small" type="info">
            「下一回合」= 回合号 +1、全体参战者体力点回满、本场全部增益剩余回合 −1（§38.4）。
            「结束战斗」会先让你选结果（NPC 方胜 / 玩家方胜 / 平 / 中止，默认中止）——除中止外按 §38.7 结算经验。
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

    <!-- 技能伤害留位 -->
    <div class="host-section">
      <div class="host-section-title">技能伤害（留位，本批不做）</div>
      <div class="host-row">
        <el-button disabled data-testid="board-host-skill-damage">技能伤害（待伤害公式批次）</el-button>
        <el-text size="small" type="info" data-testid="board-host-skill-damage-note">
          技能伤害需要 skillId，而该技能必须是角色已装配的技能；伤害公式的**基础伤害**自批次 115（契约 §107）起取
          技能定义里的「伤害」（`damageValue`，0~999），不再是 0。本页仍未提供该动作的入口（「施放技能」不产伤害）。
          武器伤害已由批次 37 落地为真实行动。
        </el-text>
      </div>
    </div>

    <!-- 本次行动结果 -->
    <div class="host-section" v-if="detail" data-testid="board-host-action-result">
      <div class="host-section-title">本次行动结果</div>
      <el-empty v-if="!actionResult" description="还没有执行过行动。上面「移动」成功后，这里显示这一次行动的结果。" />
      <el-descriptions v-else :column="3" border size="small">
        <el-descriptions-item v-for="f in resultFields" :key="f.label" :label="f.label">
          {{ f.value }}
        </el-descriptions-item>
      </el-descriptions>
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
