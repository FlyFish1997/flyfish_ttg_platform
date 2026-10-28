<script setup lang="ts">
import { computed, h, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox, ElRadio, ElRadioGroup } from 'element-plus'
import { ApiError } from '../../../api/client'
import {
  battleApi,
  campaignApi,
  campaignCharacterApi,
  characterAbilityApi,
  characterItemApi,
  itemApi,
  mapApi,
  scenarioApi
} from '../../../api/endpoints'
import type {
  BattleActionView,
  BattleBuffView,
  BattleDetailView,
  BattleFinishView,
  BattleParticipantView,
  BattleView,
  CampaignCharacterView,
  CampaignView,
  CharacterItemView,
  CharacterSkillView,
  ExpAwardView,
  ItemView,
  MapView
} from '../../../api/types'
import { dict } from '../../../stores/dict'
import { auth } from '../../../stores/auth'
import { levelUpLabel, professionLevelUpLabel } from '../../character/progressDisplay'

/**
 * 战斗控制台（店家侧，契约 §16 + **批次 31 · §38**）。
 *
 * 已经冻结、必须照做的口径：
 * 1. **写接口全是「该战役的店家」**（§16.1）：所以本页 `shopOnly` 路由 + 页面按角色渲染；
 * 2. **行动类型**：`MOVE`（坐标）与**批次 32（§39.3）新增的 `ITEM_USE`（使用物品）/ `SKILL_CAST`（施放技能）**
 *    都在本页；`SKILL_DAMAGE` 仍留位——本批只做**增益型施放、不产伤害**（伤害公式基数 0，D54）；
 *    **批次 37（§44.3）把 `WEAPON_DAMAGE` 落地**：本页新增「武器伤害」面板（选目标 + 可选武器 / 空手）；
 * 3. **`null` 不是 0**（§16.2）：`MOVE` 下起止格之外全是 `null`——界面显示「—」；
 * 4. **参战者必须先「在用」**：加参战者的下拉只列 `status === 'ACTIVE'` 的战役角色卡（否则 `40400`）；
 * 5. **批次 31 的四件事**（§38.3 / §38.8）：
 *    - 参战者表加「参战状态 / 加入回合 / 退出回合」+「中途退出」（二次确认）；
 *    - 「增益」面板：列表 + 施加表单（目标参战者 / 属性 / 修正值 / 来源类别 / 来源 ID / 剩余回合）；
 *    - 「结束战斗」= **选结果对话框**（NPC 方胜 / 玩家方胜 / 平 / 中止，**默认中止**）；
 *    - 结束后显示结果中文与 `endedAt`；本页结束时用 `expAwards` 显示「已结算经验 N 人，共 M 点」。
 * 6. **批次 32 的两件事**（§39.3 / §39.7，D53 —— 全部由本页真实端点完成，不走假输入）：
 *    - 「使用物品」：选行动者 → 它身上 `HELD` 且治疗量 > 0 的消耗品 → 目标参战者；显示治疗量；
 *    - 「施放技能」：选行动者 → 它**已装配**（`EQUIPPED`）的技能 → 目标参战者；显示点数消耗 / 持续回合；
 *    - 行动记录的类型走字典中文（使用物品 / 施放技能），`ITEM_USE` 额外显示 `itemId` 对应的物品名。
 * 7. **批次 37 的武器伤害**（§44.3 / §44.6）：选行动者 → **可选**武器（只列它左手 / 右手**已装备**的武器，
 *    含「空手」）→ 目标参战者。**空手 = 不传 `characterItemId`**（契约：省略即武器修正 0，不是错误）；
 *    结果区照 `BattleActionView` 显示命中值 / 骰值 / 是否命中 / 伤害 / 目标生命前后。
 *    本页**不自己算**命中与伤害：公式只在后端一处，前端只把响应原样展示（避免两个真源）。
 * 8. **批次 38 的升级回执**（§45.3 ② / §45.4）：本页「结束战斗」的经验明细追加每人的升级结果
 *    （`levelsGained` / `professionLevelsGained` → 「等级 1 → 2（+1 级）」；无职业不显示职业行）。
 *    升级本身在服务端唯一实现点完成（经验到账即升级、只重算上限），前端只显示回执。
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

// ---------- 批次 31 · §38：增益（写接口店家专属，读接口战斗可见者即可） ----------
/** 本场战斗的增益行（`GET /api/battles/{id}/buffs`，按 `createdAt` 升序）。 */
const buffs = ref<BattleBuffView[]>([])
const buffsLoading = ref(false)
/** 施加表单：目标参战者用 **campaignCharacterId**（契约 §38.3 的 body 字段名就是它）。 */
const buffTargetId = ref('')
const buffAttrCode = ref('')
const buffModifier = ref<number | undefined>(undefined)
const buffSourceType = ref('')
const buffSourceId = ref('')
const buffRounds = ref<number | undefined>(undefined)
/**
 * 必然先手（批次 47 · §52.2 / §52.5）：0 = 不声明（缺省）/ 1 = 声明。
 *
 * 只在本场 `remainingRounds > 0` 的增益行上生效，而且**先手重算**时才计入顺序（§52.10：
 * 先手结算发生在战斗开始时，中途施加不自动重排）。
 */
const buffFirstStrike = ref(0)

// ---------- 批次 32 · §39：使用物品 / 施放技能（actionType = ITEM_USE / SKILL_CAST） ----------
/** 物品定义（`GET /api/items`，默认只返回启用项）：给「治疗量」「物品名」做映射，本视图不带名称 / 治疗量。 */
const itemDefs = ref<ItemView[]>([])
/** 使用物品：行动者参战者 ID（其 `characterId` 用来读持有物品）。 */
const itemActorId = ref('')
/** 行动者**本次可用的**持有物品行（`HELD` + 消耗品 + 定义治疗量 > 0）。 */
const itemRows = ref<CharacterItemView[]>([])
const itemLoading = ref(false)
const selectedItemId = ref('')
const itemTargetId = ref('')
/** 施放技能：行动者参战者 ID（其 `characterId` 用来读已装配技能）。 */
const castActorId = ref('')
const castSkills = ref<CharacterSkillView[]>([])
const castLoading = ref(false)
const selectedSkillId = ref('')
const castTargetId = ref('')
/** 上一次「使用物品」/「施放技能」的可见回执（契约 §39.7 要求把治疗结果 / 消耗说清楚）。 */
const itemUseHint = ref('')
const skillCastHint = ref('')

// ---------- 批次 37 · §44.3：武器伤害（actionType = WEAPON_DAMAGE） ----------
/** 行动者参战者 ID（其 `characterId` 用来读已装备的武器）。 */
const weaponActorId = ref('')
/** 行动者身上 `HELD` 的物品行；下拉只取其中**已装备在左手 / 右手**的武器（§44.3 第 1 步）。 */
const weaponRows = ref<CharacterItemView[]>([])
const weaponLoading = ref(false)
/**
 * 「读不到行动者持有物品」的说明（不是页面级错误）。
 *
 * 为什么单独一条：玩家卡的持有物品**只有卡主本人能读**（§26.3 / `CharacterService.requireVisibleToAnyKind`
 * → `40406`）。店主在战斗控制台选到玩家卡时这是**权限边界**而不是故障——面板按「空手」处理，
 * 只提示原因；要选武器就选店主自己的 NPC 卡（那些卡店主能读）。
 */
const weaponRowsNote = ref('')
/** 选中的武器行；`''` = **空手**（契约 §44.3：不传 `characterItemId` → 武器修正按 0）。 */
const selectedWeaponRowId = ref('')
const weaponTargetId = ref('')
/** 上一次「武器伤害」的可见回执（命中 / 伤害 / 目标剩余生命，§44.6）。 */
const weaponDamageHint = ref('')

// ---------- 批次 31 · §38：结束战斗（选结果）与经验结算提示 ----------
/** 选结果对话框里当前选中的码值（**默认中止**，§38.3「缺省 / 为空 → ABORTED」）。 */
const finishResult = ref('ABORTED')
/** 本页「结束战斗」的响应（带 `expAwards`）；换一场战斗就清掉。 */
const finishInfo = ref<BattleFinishView | null>(null)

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
      return '请求被拒（参数不合法或前置不满足）：移动最常见的原因是行动者在这张战斗地图上还没有「在图中」的位置记录（移动前要先放位）；也可能是行动类型 / 参数不合法（ITEM_USE 缺 characterItemId、SKILL_CAST 的技能**未装配**或定义已停用）；施加增益时还可能是属性码 / 修正值（非 0 且绝对值 ≤ 999）/ 剩余回合（1~99）/ 来源类别不合法；武器伤害还可能是 `characterItemId` 不是武器 / 没装备在左手或右手 / 武器定义已停用（契约 §44.3 第 1 步，一律 40000）'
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
      return '物品不存在，或物品定义已停用（使用物品要求定义**启用**、类型 = 消耗品、治疗量 ≥ 1）'
    case 40416:
      return '行动者身上没有这件持有物品（行不存在 / 不属于这个角色 / 不是 HELD / 数量为 0）——刷新后再选；武器伤害还要求该行属于**行动者本人**的角色卡（§44.3 第 1 步）'
    case 40423:
      return '技能不存在，或技能定义已停用（40422 是天赋不存在）'
    case 40018:
      return '该物品不能使用：只有**启用**的消耗品且治疗量 ≥ 1 才能用；武器 / 防具 / 背包 / 材料 / 其它类型一律不行'
    case 40937:
      return '点数不足，不能施放这个技能：先看技能定义的消耗点类型与数量，点数不足时先恢复点数'
    case 40938:
      return '这个技能当前不能施放：战斗内施放要求定义**增益持续回合 ≥ 1** 且技能有可施放的效果行（五项属性之一）'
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
    combatStyle: p.combatStatus ? tagStyle('CAMPAIGN_COMBAT_STATUS', p.combatStatus) : {},
    // 批次 31 · §38.3：参战状态 / 加入回合 / 退出回合（`null` 一律「—」，不拿 0 顶替）
    statusLabel: p.participantStatus ? dict.label('BATTLE_PARTICIPANT_STATUS', p.participantStatus) : '—',
    statusStyle: p.participantStatus ? tagStyle('BATTLE_PARTICIPANT_STATUS', p.participantStatus) : {},
    joinRoundLabel: nz(p.joinRound),
    leftRoundLabel: nz(p.leftRound),
    /** 已退出的人不能再「中途退出」（后端 `40935`），界面不该给按钮。 */
    canLeave: !finished.value && p.participantStatus !== 'LEFT',
    isLeft: p.participantStatus === 'LEFT'
  }))
)

/**
 * 战斗结果的显示文案（§38.3）：**进行中 = `result` 为 `null` → 显示「进行中」**；
 * 已结束取字典 `BATTLE_RESULT` 的中文（码值兜底）。
 */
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

const resultStyle = computed(() =>
  detail.value?.result ? tagStyle('BATTLE_RESULT', detail.value.result) : {}
)

/** 施加增益时可选的属性：取字典 `CHAR_ATTR` 的**启用项**（列表本来只返回启用项，§38.4 第 4 条）。 */
const buffAttrItems = computed(() => dict.items('CHAR_ATTR'))

/** 来源类别：取字典 `BATTLE_BUFF_SOURCE`（技能 / 物品）。 */
const buffSourceItems = computed(() => dict.items('BATTLE_BUFF_SOURCE'))

/**
 * 增益目标下拉：**列出全部参战者**（含已退出）。
 *
 * 为什么含已退出：契约 §38.3 明确规定「目标已退出 → `40935`」，这是一条**可被界面打红**的负判据
 * （冒烟第 57 条就是往已退出者身上挂增益）。如果这里只列在战者，那条错误路径在界面上就走不到了。
 */
const buffTargetOptions = computed(() =>
  (detail.value?.participants ?? []).map((p) => ({
    campaignCharacterId: p.campaignCharacterId,
    label: p.participantStatus
      ? `${participantName(p)}（${dict.label('BATTLE_PARTICIPANT_STATUS', p.participantStatus)}）`
      : participantName(p)
  }))
)

function fmtModifier(v: number | null | undefined): string {
  if (v === null || v === undefined) {
    return '—'
  }
  return v > 0 ? `+${v}` : String(v)
}

/** 必然先手（批次 47 · §52.2）归一：后端按 0/1 返回，同时容忍 `true` / `null` / 缺字段。 */
function isFirstStrikeOn(v: number | boolean | null | undefined): boolean {
  return v === true || v === 1
}

// ---------- 批次 32 · §39：物品 / 技能行动面板的派生数据 ----------

/** 物品定义映射（本视图不带 `healAmount` / 物品名，只能从定义列表里取；拿不到就回退 ID）。 */
const itemDefMap = computed(() => {
  const map = new Map<string, ItemView>()
  for (const def of itemDefs.value) {
    map.set(def.itemId, def)
  }
  return map
})

/** 物品名（`ITEM_USE` 的行动记录只带 `itemId`，名称由定义列表映射）。 */
function itemNameOf(itemId: string | null | undefined): string {
  if (!itemId) {
    return '—'
  }
  return itemDefMap.value.get(itemId)?.itemName ?? itemId
}

/** 物品治疗量：定义没读到（已停用 / 列表没拉到）按 0 处理——界面上不给出「能治疗」的错误预期。 */
function healOf(itemId: string | null | undefined): number {
  if (!itemId) {
    return 0
  }
  return itemDefMap.value.get(itemId)?.healAmount ?? 0
}

/**
 * 武器伤害（批次 37 · §44.2）：定义没读到按 0 处理——界面上不给出「有伤害加成」的错误预期。
 * 只用于**展示**；真正的武器修正由后端读 `T_ITEM.weapon_damage` 结算（前端不算公式）。
 */
function weaponDamageOf(itemId: string | null | undefined): number {
  if (!itemId) {
    return 0
  }
  return itemDefMap.value.get(itemId)?.weaponDamage ?? 0
}

/** 参战者的**角色卡** ID（物品持有 / 技能装配都按 `characterId` 读，战斗端点收的是 `campaignCharacterId`）。 */
function characterIdOf(campaignCharacterId: string): string {
  return (
    campaignCharacters.value.find((c) => c.campaignCharacterId === campaignCharacterId)?.characterId ?? ''
  )
}

/** 参战者显示名（`detail.participants` 里拿不到就回退 ID）。 */
function participantNameOf(campaignCharacterId: string): string {
  const p = (detail.value?.participants ?? []).find((x) => x.campaignCharacterId === campaignCharacterId)
  return p ? participantName(p) : campaignCharacterId
}

/**
 * 「使用物品」的候选物品行：**持有中 + 消耗品 + 定义治疗量 > 0**（契约 §39.4 第 1、2 条）。
 *
 * 只列出「能过前置」的行：定义停用 / 治疗量 0 / 非消耗品**不摆出来**（点下去必然是 `40018`）；
 * 但数量、持有状态仍由后端复核，界面不做唯一真源。
 */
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

// ---------- 批次 37 · §44.3：「武器伤害」的候选武器 ----------

/**
 * 「武器伤害」的候选：行动者身上 **`HELD` + 类型 = 武器 + 已装备在左手 / 右手** 的行（§44.3 第 1 步）。
 *
 * 只列「能过前置」的行：没装备的武器点下去必然 `40000`（契约 §44.5），不摆出来误导人；
 * 「空手」不是物品行，由下拉的**空值**表达（见模板里的显式「空手」选项）。
 */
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

/** 「施放技能」的候选：行动者**已装配**（`EQUIPPED`）的技能；文案带点数消耗与增益持续回合。 */
function skillCostLabel(skill: CharacterSkillView): string {
  if (!skill.costPointType) {
    return '不消耗点数'
  }
  const point = dict.label('POINT_TYPE', skill.costPointType) || skill.costPointType
  return `${point} ${skill.costAmount ?? 0}`
}

function skillRoundsLabel(skill: CharacterSkillView): string {
  const rounds = skill.buffDurationRounds
  return rounds && rounds > 0 ? `${rounds} 回合` : '不产生增益'
}

const equippedSkillOptions = computed(() =>
  castSkills.value
    .filter((skill) => skill.status === 'EQUIPPED')
    .map((skill) => ({
      value: skill.characterSkillId,
      label: `${skill.skillName ?? skill.skillId}（消耗 ${skillCostLabel(skill)} · 增益 ${skillRoundsLabel(skill)}）`,
      skill
    }))
)

const selectedCastSkill = computed(
  () => castSkills.value.find((skill) => skill.characterSkillId === selectedSkillId.value) ?? null
)

/** 物品定义（治疗量 / 物品名）只在战斗可见时读一次；拿不到退化成空映射，不阻塞战斗页其它功能。 */
async function loadItemDefs(): Promise<void> {
  try {
    itemDefs.value = (await itemApi.list()) ?? []
  } catch {
    itemDefs.value = []
  }
}

/** 读某个参战者身上的持有物品（只用于「使用物品」下拉；失败走页面统一错误条）。 */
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

/**
 * 读某个参战者身上的持有物品（只用于「武器伤害」的武器下拉；失败走页面统一错误条）。
 *
 * 与 `loadItemRows` 分开而不是复用：两个面板的「能用的子集」不同（消耗品 vs 已装备武器），
 * 共用一份状态会在切换行动者时互相清掉对方的候选。
 */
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
    // 玩家卡的持有物品只有卡主本人能读（`40406`，§26.3）——这是权限边界，不是页面故障：
    // 只说清「武器下拉读不到」，不弹页面级错误条 / 错误 toast（空手路径仍然合法可用）。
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

/** 读某个参战者的技能清单（只用于「施放技能」下拉；只需 `EQUIPPED` 行）。 */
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

watch(itemActorId, () => {
  selectedItemId.value = ''
  itemRows.value = []
  void loadItemRows()
})

watch(castActorId, () => {
  selectedSkillId.value = ''
  castSkills.value = []
  void loadCastSkills()
})

watch(weaponActorId, () => {
  // 换行动者必须清掉上一把武器：`characterItemId` 是**行 ID**，换人后那把行不属于新行动者（40416）
  selectedWeaponRowId.value = ''
  weaponRows.value = []
  void loadWeaponRows()
})

/** 使用物品（`ITEM_USE`，契约 §39.4）：界面只做「必填」这一层，其余校验交给后端。 */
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
    const result = await battleApi.act(battleId, {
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
    // 数量变了（可能整行变「已移除」）：重读行动者的持有物品，让下拉回到真值
    await loadItemRows()
  })
}

/** 施放技能（`SKILL_CAST`，契约 §39.5）：技能必须已装配，战斗内会生成增益行。 */
async function doCastSkill(): Promise<void> {
  const battleId = selectedBattleId.value
  if (!battleId) {
    return
  }
  if (!castActorId.value) {
    ElMessage.warning('请先选行动者（技能必须是它**已装配**的技能）')
    return
  }
  if (!selectedSkillId.value) {
    ElMessage.warning('请选要施放的技能（只列行动者「已装配」的技能）')
    return
  }
  if (!castTargetId.value) {
    ElMessage.warning('请选目标参战者（可以是本场「不可战斗」的参战者，但不能是已退出者）')
    return
  }
  const skill = selectedCastSkill.value
  const targetId = castTargetId.value
  skillCastHint.value = ''
  await run(async () => {
    actionResult.value = await battleApi.act(battleId, {
      actionType: 'SKILL_CAST',
      actorCampaignCharacterId: castActorId.value,
      targetCampaignCharacterId: targetId,
      skillId: skill?.skillId ?? ''
    })
    skillCastHint.value =
      `已施放「${skill?.skillName ?? skill?.skillId ?? ''}」：目标 ${participantNameOf(targetId)}，` +
      `消耗 ${skill ? skillCostLabel(skill) : '—'}；增益持续 ${skill ? skillRoundsLabel(skill) : '—'}（不产伤害）`
    ElMessage.success(skillCastHint.value)
    await loadDetail()
  })
}

/**
 * 武器伤害（`WEAPON_DAMAGE`，契约 §44.3）：
 *
 * - **空手**是合法路径：不传 `characterItemId`（省略 ≠ 传空串），武器修正按 0（§44.1 决策 3）；
 * - 给了武器就必须是行动者身上**已装备**的武器——下拉已按这个子集过滤，后端仍独立复核；
 * - 命中 / 伤害公式**只在后端一处**：本页只把 `BattleActionView` 的命中值 / 骰值 / 伤害 / 生命前后
 *   原样展示（未命中时伤害相关字段是 `null`，显示「—」，不是 0）。
 */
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
  const body: Parameters<typeof battleApi.act>[1] = {
    actionType: 'WEAPON_DAMAGE',
    actorCampaignCharacterId: weaponActorId.value,
    targetCampaignCharacterId: targetId
  }
  // 空手 = **省略该字段**（契约 §44.3：不传 → 武器修正 0）；传空串会被后端当成「给了但找不到」→ 40000
  if (selectedWeaponRowId.value) {
    body.characterItemId = selectedWeaponRowId.value
  }
  weaponDamageHint.value = ''
  await run(async () => {
    const result = await battleApi.act(battleId, body)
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


/** 增益列表行（目标 / 属性 / 修正值 / 来源 / 剩余回合；`remainingRounds = 0` 标注「已失效」）。
 *  批次 47（§52.6）：列表展示「先手」标记（`firstStrike = 1`）。 */
const buffViews = computed(() =>
  buffs.value.map((b) => ({
    ...b,
    targetLabel: b.characterName ?? b.campaignCharacterId,
    attrLabel: dict.label('CHAR_ATTR', b.attrCode) || b.attrCode,
    modifierLabel: fmtModifier(b.modifierValue),
    sourceLabel: `${dict.label('BATTLE_BUFF_SOURCE', b.sourceType) || b.sourceType} · ${b.sourceId}`,
    roundsLabel: b.remainingRounds > 0 ? String(b.remainingRounds) : `${b.remainingRounds}（已失效）`,
    // §38.4 第 2 条：0 回合的行**保留但不生效**，所以「生效中」按 > 0 判
    effective: b.remainingRounds > 0,
    /** 必然先手（§52.2）：只影响先手重算，与属性修正无关。 */
    firstStrikeOn: isFirstStrikeOn(b.firstStrike)
  }))
)

/**
 * 批次 38（§45.3 ② / §45.4）：一条结算明细的**升级文案**（如「等级 1 → 2（+1 级）」）。
 *
 * 无职业时 `professionLevel*` 为 `null` → 不拼职业行；`levelsGained = 0` 写「未升级」，
 * 不显示「+0 级」这种噪声。升级字段来自 `ExpAwardView`——不需要再读一次角色卡（同一事务的真值）。
 */
function awardUpgradeText(award: ExpAwardView): string {
  return [
    levelUpLabel(award.levelAfter, award.levelsGained),
    professionLevelUpLabel(award.professionLevelAfter, award.professionLevelsGained)
  ]
    .filter((part) => part !== '')
    .join('；')
}

/** 本次「结束战斗」结算的经验合计（§38.7：每人 `expAwarded` 之和）。 */
const expTotal = computed(() =>
  (finishInfo.value?.expAwards ?? []).reduce((sum, a) => sum + a.expAwarded, 0)
)

/** 「已结算经验 N 人，共 M 点」；没有本页结束的响应（或中止导致 0 人）时为 null。 */
const expSummary = computed(() => {
  const info = finishInfo.value
  if (!info || !detail.value || info.battleId !== detail.value.battleId || info.expAwards.length === 0) {
    return null
  }
  return {
    count: info.expAwards.length,
    total: expTotal.value,
    awards: info.expAwards
  }
})

/** 本页按「中止」结束（`ABORTED` 不结算经验，§38.7）：说清楚，而不是显示「已结算 0 人」。 */
const finishNoExpNote = computed(() => {
  const info = finishInfo.value
  if (!info || !detail.value || info.battleId !== detail.value.battleId || info.expAwards.length > 0) {
    return ''
  }
  return '本场按「中止」结束：中止不结算经验（§38.7）。'
})

/**
 * 已结束但**不是本页结束的**（例如自动判定 / 别处结束 / 刷新后重开）：本页拿不到 `expAwards`
 * （自动判定的响应是 `BattleActionView`，契约 §38.3），所以只能说清「结果」并指向角色卡，
 * **不编造人数与点数**。
 */
const finishedElsewhereNote = computed(() => {
  const d = detail.value
  if (!d || d.status === 'ONGOING' || finishInfo.value !== null) {
    return ''
  }
  return `这场比赛已经结束（结果：${resultLabel.value}）。结束时的经验结算不在本页展示：请到玩家角色卡查看经验。`
})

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
    { label: '物品ID', value: r.itemId ?? '—' },
    // `ITEM_USE` 的 itemId 只给 ID：名称用物品定义列表映射（契约 §39.3 的 BattleActionView 不带物品名）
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

/**
 * 读本场战斗的增益（契约 §38.3：**战斗可见者**即可，所以店家 / 管理员都能读）。
 * 列表按 `createdAt` 升序由后端保证，前端不再排序（两处排序就是两个真源）。
 */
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
    const detailOfCampaign = await campaignApi.get(campaignId.value)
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
  // 换一场战斗就把「上一次结束」的经验回执清掉：提示条只属于当前这场战斗（§38.8）
  finishInfo.value = null
  buffTargetId.value = ''
  buffModifier.value = undefined
  buffSourceId.value = ''
  buffRounds.value = undefined
  // 批次 32：换一场战斗就把「使用物品 / 施放技能」的选择与回执一起清掉（回执只属于当前这场战斗）
  itemActorId.value = ''
  itemTargetId.value = ''
  selectedItemId.value = ''
  itemRows.value = []
  itemUseHint.value = ''
  castActorId.value = ''
  castTargetId.value = ''
  selectedSkillId.value = ''
  castSkills.value = []
  skillCastHint.value = ''
  // 批次 37（§44.3）：换战斗时「武器伤害」的选择与回执也只属于上一场，一并清掉
  weaponActorId.value = ''
  weaponRows.value = []
  weaponRowsNote.value = ''
  selectedWeaponRowId.value = ''
  weaponTargetId.value = ''
  weaponDamageHint.value = ''
  await loadDetail()
  // 默认把来源类别摆到「技能」——两种来源都需要手填定义 ID，默认值不改变任何校验
  if (!buffSourceType.value) {
    buffSourceType.value = 'SKILL'
  }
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

/** 「结束战斗」可选的四个结果（字典 `BATTLE_RESULT`，§38.3；顺序照字典 sort）。 */
const FINISH_RESULT_CODES = ['NPC_WIN', 'PLAYER_WIN', 'DRAW', 'ABORTED'] as const

/**
 * 选结果对话框（§38.8「「结束战斗」改为选结果对话框」）。
 *
 * 用 `ElMessageBox` 承载**是有意保留的**：既有冒烟第 3 条（批次 11）就在点完「结束战斗」之后
 * 等 `.el-message-box` 并点「确定」——那是既有 56 条判据，**一个字都不能改**。所以结果选择器
 * 挂在同一个消息框里（`message` 传 VNode），而不是另开一个 `el-dialog`。
 */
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
        'data-testid': 'bt-finish-result'
      },
      () =>
        FINISH_RESULT_CODES.map((code) =>
          h(ElRadio, { key: code, value: code }, () =>
            h('span', { 'data-testid': `bt-finish-${code}` }, dict.label('BATTLE_RESULT', code) || code)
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
  // **默认中止**（§38.3「缺省 / 为空 → ABORTED」）：每次打开都重置，不沿用上一次的选择
  finishResult.value = 'ABORTED'
  void ElMessageBox.confirm(() => finishResultNode(), '结束战斗 · 选择结果', {
    type: 'warning',
    confirmButtonText: '确定',
    cancelButtonText: '取消',
    customClass: 'bt-finish-box'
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
      })
    )
    .catch(() => undefined)
}

/**
 * 中途退出（§38.3 第 3 个新端点）：二次确认后置「已退出」，**行动记录保留**。
 *
 * 已退出的人界面不给按钮（后端也会 `40935`）；战斗结束后整个操作区禁用。
 */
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
      })
    )
    .catch(() => undefined)
}

/** 施加增益（§38.3 第 2 个新端点）：全部校验都交给后端，界面只做「必填」这一层。 */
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
  await run(async () => {
    const created = await battleApi.applyBuff(battleId, {
      targetCampaignCharacterId: buffTargetId.value,
      attrCode: buffAttrCode.value,
      modifierValue: buffModifier.value as number,
      sourceType: buffSourceType.value,
      sourceId: buffSourceId.value.trim(),
      remainingRounds: buffRounds.value as number,
      // 批次 47（§52.2 / §52.5）：只收 0 / 1；1 时该参战者在**先手重算**里进入「必然先手」组
      firstStrike: buffFirstStrike.value === 1 ? 1 : 0
    })
    ElMessage.success(
      `增益已施加：${created.characterName ?? created.campaignCharacterId} ` +
        `${dict.label('CHAR_ATTR', created.attrCode) || created.attrCode} ${fmtModifier(created.modifierValue)}，` +
        `剩余 ${created.remainingRounds} 回合` +
        (isFirstStrikeOn(created.firstStrike) ? '（必然先手）' : '')
    )
    buffModifier.value = undefined
    buffSourceId.value = ''
    buffRounds.value = undefined
    // 必然先手恢复缺省关：避免下一条增益被无意打上「必然先手」
    buffFirstStrike.value = 0
    await loadBuffs()
  })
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
            <el-button data-testid="bt-back-board" @click="router.push(`/campaigns/${campaignId}`)">返回战役桌面</el-button>
            <el-button @click="router.push(`/campaigns/${campaignId}/manage`)">返回战役详情</el-button>
            <el-button @click="loadAll">刷新</el-button>
          </div>
        </div>
      </template>

      <el-text size="small" type="info" class="hint">
        战斗的地图<b>必须是本战役所用剧本下章节的地图</b>（否则 40407）；参战者只能是本战役里<b>「在用」</b>的角色卡
        （先到「战役角色卡」页放卡并启用）。行动支持<b>移动</b>、<b>使用物品</b>与<b>施放技能</b>（批次 32 · §39）；
        技能<b>伤害</b>仍留位（本批只做增益型施放、不产伤害）；增益也可由店家在本页<b>手动施加</b>，
        恢复可战斗 / 经验补发在<b>战役角色卡</b>页操作。
      </el-text>

      <!--
        错误条：`data-testid` 放在**原生 div** 上而不是 `el-alert` 上——`el-alert` 的根是
        `<Transition>`，冒烟要用它做「可见文本」判据，不能赌属性穿透到最终 DOM 的哪一层。
      -->
      <div v-if="errorText" data-testid="bt-error" class="alert">
        <el-alert :title="errorText" type="error" :closable="false" />
      </div>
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
          <el-descriptions-item label="结果">
            <!-- 批次 31 · §38.3：进行中 display 「进行中」（result 为 null），结束后取字典 BATTLE_RESULT -->
            <el-tag v-if="detail.result" size="small" :style="resultStyle" data-testid="bt-result">
              {{ resultLabel }}
            </el-tag>
            <span v-else data-testid="bt-result">{{ resultLabel }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="回合号">{{ nz(detail.roundNo) }}</el-descriptions-item>
          <el-descriptions-item label="随机种子">
            {{ nz(detail.randomSeed) }}
            <el-text size="small" type="info">（只读：可复现的骰值种子）</el-text>
          </el-descriptions-item>
          <el-descriptions-item label="地图ID">{{ detail.mapId }}</el-descriptions-item>
          <el-descriptions-item label="开始时间">{{ fmtDateTime(detail.startedAt) }}</el-descriptions-item>
          <el-descriptions-item label="结束时间">
            <span data-testid="bt-ended-at">{{ fmtDateTime(detail.endedAt) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="创建时间">{{ fmtDateTime(detail.createdAt) }}</el-descriptions-item>
        </el-descriptions>

        <!--
          批次 31 · §38.8：本页「结束战斗」后，用 finish 响应的 `expAwards` 显示「已结算经验 N 人，共 M 点」。
          自动判定结束的响应是 `BattleActionView`（拿不到 expAwards 人数），所以另一条提示只指向角色卡，不编造数字。
        -->
        <div v-if="expSummary" data-testid="bt-exp-hint" class="alert mt12">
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
        <div v-else-if="finishNoExpNote" data-testid="bt-exp-none" class="alert mt12">
          <el-alert type="info" :closable="false" :title="finishNoExpNote" />
        </div>
        <div v-else-if="finishedElsewhereNote" data-testid="bt-finished-elsewhere-note" class="alert mt12">
          <el-alert type="info" :closable="false" :title="finishedElsewhereNote" />
        </div>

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
          <!-- 批次 31 · §38.3：参战状态（在战 / 已退出）/ 加入回合 / 退出回合 -->
          <el-table-column label="参战状态" width="120">
            <template #default="{ row }">
              <el-tag size="small" :style="row.statusStyle" data-testid="bt-participant-status">
                {{ row.statusLabel }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="加入回合" width="110">
            <template #default="{ row }">
              <span data-testid="bt-join-round">{{ row.joinRoundLabel }}</span>
            </template>
          </el-table-column>
          <el-table-column label="退出回合" width="110">
            <template #default="{ row }">
              <span data-testid="bt-left-round">{{ row.leftRoundLabel }}</span>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="120">
            <template #default="{ row }">
              <el-button
                v-if="row.canLeave"
                link
                type="warning"
                :loading="acting"
                data-testid="bt-leave"
                @click="confirmLeave(row)"
              >
                中途退出
              </el-button>
              <span v-else data-testid="bt-leave-none">—</span>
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

      <el-divider content-position="left">移动（MOVE）</el-divider>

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

      <!--
        批次 32 · §39.3 / §39.7：使用物品（ITEM_USE）。
        行动者 → 它身上「持有中 + 消耗品 + 定义治疗量 > 0」的物品 → 目标参战者。
        ⚠️ 目标下拉**列出全部参战者（含已退出）**是有意的：契约 §39.3 规定「目标已退出 → 40935」，
        这条负路径要能在界面上真的点到（只列在战者就永远走不到）。
      -->
      <el-divider content-position="left">使用物品（ITEM_USE）</el-divider>

      <div class="row">
        <el-select
          v-model="itemActorId"
          data-testid="bt-item-actor"
          filterable
          clearable
          :disabled="finished"
          placeholder="选行动者（物品的持有者）"
          class="w260"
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
          data-testid="bt-item-select"
          filterable
          clearable
          :disabled="finished || itemLoading || !itemActorId"
          :loading="itemLoading"
          placeholder="选行动者身上的消耗品"
          class="w360"
        >
          <el-option v-for="o in usableItemOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-select
          v-model="itemTargetId"
          data-testid="bt-item-target"
          filterable
          clearable
          :disabled="finished"
          placeholder="目标参战者（可为不可战斗者）"
          class="w260"
        >
          <el-option
            v-for="p in buffTargetOptions"
            :key="p.campaignCharacterId"
            :label="p.label"
            :value="p.campaignCharacterId"
          />
        </el-select>
        <el-button type="primary" :loading="acting" :disabled="finished" data-testid="bt-item-use" @click="doUseItem">
          使用物品
        </el-button>
      </div>
      <div v-if="selectedItemRow" class="row mt8">
        <el-text size="small" type="info" data-testid="bt-item-heal">
          治疗量 <b>{{ selectedItemHeal }}</b>；持有 {{ selectedItemRow.quantity ?? 0 }} 件；
          使用后消耗 1 件（满血也能用，物品照样消耗；目标当前生命 ≤ 0 时从 0 起算）
        </el-text>
      </div>

      <!-- 批次 32 · §39.3 / §39.7：施放技能（SKILL_CAST）：行动者已装配技能 → 目标参战者 -->
      <el-divider content-position="left">施放技能（SKILL_CAST）</el-divider>

      <div class="row">
        <el-select
          v-model="castActorId"
          data-testid="bt-cast-actor"
          filterable
          clearable
          :disabled="finished"
          placeholder="选行动者（技能的装配者）"
          class="w260"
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
          data-testid="bt-cast-skill"
          filterable
          clearable
          :disabled="finished || castLoading || !castActorId"
          :loading="castLoading"
          placeholder="选行动者已装配的技能"
          class="w360"
        >
          <el-option v-for="o in equippedSkillOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-select
          v-model="castTargetId"
          data-testid="bt-cast-target"
          filterable
          clearable
          :disabled="finished"
          placeholder="目标参战者（可为不可战斗者）"
          class="w260"
        >
          <el-option
            v-for="p in buffTargetOptions"
            :key="p.campaignCharacterId"
            :label="p.label"
            :value="p.campaignCharacterId"
          />
        </el-select>
        <el-button type="primary" :loading="acting" :disabled="finished" data-testid="bt-cast-button" @click="doCastSkill">
          施放技能
        </el-button>
      </div>
      <div v-if="selectedCastSkill" class="row mt8">
        <el-text size="small" type="info" data-testid="bt-cast-cost">
          消耗 <b>{{ skillCostLabel(selectedCastSkill) }}</b>；增益持续
          <b>{{ skillRoundsLabel(selectedCastSkill) }}</b>（战斗内生成增益、不产伤害；点数不足 40937 / 技能不可施放 40938）
        </el-text>
      </div>

      <!--
        批次 37 · §44.3 / §44.6：武器伤害（WEAPON_DAMAGE）。
        - 武器下拉只列行动者**已装备在左手 / 右手**的武器（未装备 / 非武器点下去必然 40000）；
        - 「空手」是**显式的一项**（值 = 空串）：契约允许空手，且它要能在界面上真的被选中、被冒烟验到；
        - 目标下拉与「使用物品 / 施放技能」同一份（含已退出者）：目标已退出 → 40935 这条负路径要能点到。
      -->
      <el-divider content-position="left">武器伤害（WEAPON_DAMAGE）</el-divider>

      <div class="row">
        <el-select
          v-model="weaponActorId"
          data-testid="bt-weapon-actor"
          filterable
          clearable
          :disabled="finished"
          placeholder="选行动者（武器的持有与装备者）"
          class="w260"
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
          data-testid="bt-weapon-select"
          filterable
          clearable
          :disabled="finished || weaponLoading || !weaponActorId"
          :loading="weaponLoading"
          placeholder="选武器（不选 = 空手）"
          class="w360"
        >
          <el-option label="空手（武器修正 0）" value="" />
          <el-option v-for="o in equippedWeaponOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-select
          v-model="weaponTargetId"
          data-testid="bt-weapon-target"
          filterable
          clearable
          :disabled="finished"
          placeholder="目标参战者（可为不可战斗者）"
          class="w260"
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
          data-testid="bt-weapon-damage"
          @click="doWeaponDamage"
        >
          武器伤害
        </el-button>
      </div>
      <div v-if="selectedWeaponRow" class="row mt8">
        <el-text size="small" type="info" data-testid="bt-weapon-damage-tip">
          武器 <b>{{ selectedWeaponRow.itemName ?? selectedWeaponRow.itemId }}</b>
          （{{ dict.label('EQUIP_SLOT', selectedWeaponRow.equipSlot ?? '') || selectedWeaponRow.equipSlot }}）：
          武器修正 <b>{{ selectedWeaponDamage }}</b>；命中 / 伤害仍按 §44.3 公式在后端结算（前端不重算）
        </el-text>
      </div>
      <div v-else class="row mt8">
        <el-text size="small" type="info" data-testid="bt-weapon-damage-tip">
          未选武器 = <b>空手</b>：行动成立，武器修正按 0（契约 §44.1 决策 3；不是错误）。
        </el-text>
      </div>
      <div v-if="weaponRowsNote" class="row mt8">
        <el-text size="small" type="warning" data-testid="bt-weapon-rows-note">{{ weaponRowsNote }}</el-text>
      </div>

      <div class="row mt12">
        <el-text size="small" type="warning" data-testid="bt-action-hint">
          使用物品（§39.4）：行动者须可战斗且可行动（40916 / 40936）；目标须是本战斗参战者且未退出
          （40413 / 40935，**可以是不可战斗者**）；物品须启用、类型 = 消耗品、治疗量 ≥ 1（40018）；
          持有行须属于行动者、`HELD` 且数量 ≥ 1（40416）。治疗后生命 > 0 会把本战役该角色置回「可战斗」。
          施放技能（§39.5）：技能须已装配（40000）、定义启用（40423）、**增益持续回合 ≥ 1 且有可施放效果行**
          （40938）、点数足够（40937）。
          武器伤害（§44.3）：行动者 / 目标前置同上；`characterItemId` **省略 = 空手**（修正 0）；
          给了就必须是行动者身上 `HELD` 且已装备在左手 / 右手、定义启用的武器（否则 40000 / 40416）。
        </el-text>
      </div>

      <!-- 上一次「使用物品 / 施放技能 / 武器伤害」的可见回执（§39.7 / §44.6 要求把结果说清楚） -->
      <div v-if="itemUseHint" data-testid="bt-item-hint" class="alert mt12">
        <el-alert type="success" :closable="false" :title="itemUseHint" />
      </div>
      <div v-if="skillCastHint" data-testid="bt-cast-hint" class="alert mt12">
        <el-alert type="success" :closable="false" :title="skillCastHint" />
      </div>
      <div v-if="weaponDamageHint" data-testid="bt-weapon-hint" class="alert mt12">
        <el-alert type="success" :closable="false" :title="weaponDamageHint" />
      </div>

      <div class="row mt12">
        <el-button :loading="acting" :disabled="finished" data-testid="bt-next-round" @click="doNextRound">
          下一回合
        </el-button>
        <el-button type="danger" :loading="acting" :disabled="finished" data-testid="bt-finish-button" @click="doFinish">
          结束战斗
        </el-button>
        <el-text size="small" type="info">
          「下一回合」= 回合号 +1、全体参战者体力点回满、<b>本场全部增益剩余回合 −1</b>（§38.4）。
          「结束战斗」会先让你<b>选结果</b>（NPC 方胜 / 玩家方胜 / 平 / 中止，默认中止）——除中止外按 §38.7 结算经验。
        </el-text>
      </div>
    </el-card>

    <!--
      批次 31 · §38.8：增益面板。列表（目标 / 属性 / 修正值 / 来源 / 剩余回合）+ 施加表单。
      ⚠️ 目标下拉**含已退出者**是有意的：契约 §38.3 规定「目标已退出 → 40935」，冒烟第 57 条要用它打红。
    -->
    <el-card v-if="detail" v-loading="buffsLoading" data-testid="bt-buff-card">
      <template #header>
        <div class="head">
          <span>增益（本场战斗）</span>
          <el-button size="small" @click="loadBuffs">刷新增益</el-button>
        </div>
      </template>

      <el-text size="small" type="info" class="hint">
        增益 = <b>目标参战者 + 五项属性之一 + 修正值 + 来源（技能 / 物品）+ 剩余回合</b>；
        每次「下一回合」全体减 1，<b>减到 0 即不生效但行保留</b>（§38.4）。批次 47 起可另勾
        <b>「必然先手」</b>（§52.2 / 第 4 路）：只影响<b>先手重算</b>，不参与属性修正。
        本批<b>由店家手动施加</b>，不做技能施放 / 物品使用（§38.1 → 待办 D53）。
      </el-text>

      <el-table :data="buffViews" border data-testid="bt-buffs">
        <el-table-column label="目标" min-width="170">
          <template #default="{ row }">
            <span data-testid="bt-buff-target">{{ row.targetLabel }}</span>
          </template>
        </el-table-column>
        <el-table-column label="属性" width="100">
          <template #default="{ row }">
            <span data-testid="bt-buff-attr">{{ row.attrLabel }}</span>
          </template>
        </el-table-column>
        <el-table-column label="修正值" width="100">
          <template #default="{ row }">
            <span data-testid="bt-buff-modifier">{{ row.modifierLabel }}</span>
          </template>
        </el-table-column>
        <el-table-column label="来源" min-width="260">
          <template #default="{ row }">
            <span data-testid="bt-buff-source">{{ row.sourceLabel }}</span>
          </template>
        </el-table-column>
        <!-- 批次 47（§52.2 / §52.6）：必然先手标记（只影响先手重算，不改属性修正） -->
        <el-table-column label="先手" width="80">
          <template #default="{ row }">
            <el-tag v-if="row.firstStrikeOn" size="small" type="warning" data-testid="bt-buff-first-strike">
              先手
            </el-tag>
            <span v-else data-testid="bt-buff-first-strike">—</span>
          </template>
        </el-table-column>
        <el-table-column label="剩余回合" width="130">
          <template #default="{ row }">
            <el-tag v-if="row.effective" size="small" type="success" data-testid="bt-buff-rounds">
              {{ row.roundsLabel }}
            </el-tag>
            <span v-else data-testid="bt-buff-rounds">{{ row.roundsLabel }}</span>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="这场比赛还没有增益。用下面的表单施加一条。" />
        </template>
      </el-table>

      <el-divider content-position="left">施加增益</el-divider>

      <div class="row">
        <el-select
          v-model="buffTargetId"
          data-testid="bt-buff-form-target"
          filterable
          clearable
          :disabled="finished"
          placeholder="目标参战者（含已退出者）"
          class="w260"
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
          data-testid="bt-buff-form-attr"
          clearable
          :disabled="finished"
          placeholder="属性（CHAR_ATTR）"
          class="w180"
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
          data-testid="bt-buff-form-modifier"
          placeholder="修正值（非 0）"
        />
        <el-select
          v-model="buffSourceType"
          data-testid="bt-buff-form-source-type"
          :disabled="finished"
          placeholder="来源类别"
          class="w150"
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
          data-testid="bt-buff-form-source-id"
          placeholder="来源 ID（技能 ID / 物品 ID）"
          class="w260"
        />
        <el-input-number
          v-model="buffRounds"
          :precision="0"
          :min="1"
          :max="99"
          :disabled="finished"
          data-testid="bt-buff-form-rounds"
          placeholder="剩余回合 1~99"
        />
        <!-- 批次 47（§52.2 / §52.6）：必然先手（缺省关；先手重算时才影响顺序） -->
        <el-switch
          v-model="buffFirstStrike"
          :active-value="1"
          :inactive-value="0"
          :disabled="finished"
          data-testid="bt-buff-form-first-strike"
        />
        <el-text size="small" type="info">必然先手</el-text>
        <el-button type="primary" :loading="acting" :disabled="finished" data-testid="bt-buff-apply" @click="doApplyBuff">
          施加增益
        </el-button>
      </div>
      <el-text size="small" type="warning" class="note">
        校验（§38.3）：战斗必须进行中（40917）；目标必须在战（不在 40413、已退出 40935）；
        属性必须是字典 CHAR_ATTR 启用项；修正值非 0 且 |值| ≤ 999；来源定义必须存在且启用
        （物品 40415 / 技能 40423）；剩余回合 1~99；必然先手只收 0 / 1（参数类一律 40000，§52.2）。
      </el-text>
    </el-card>

    <!--
      伤害**留位**（刻意不随「选中战斗」出现 / 消失）：批次 32 做的「施放技能」是**增益型**
      （`SKILL_CAST` → 写 `T_BATTLE_BUFF`），`SKILL_DAMAGE` 的伤害公式本批不动（基础伤害仍 0，
      天赋 / 技能效果并入常驻属性留 D54），所以这里**只留位、不放假的技能输入框**。
      批次 37 起 `WEAPON_DAMAGE` 已是真实行动（见上方「武器伤害」面板），这里的说明只针对技能伤害。
    -->
    <el-card>
      <template #header>
        <span>技能伤害（留位，本批不做）</span>
      </template>

      <div class="row">
        <el-button disabled data-testid="bt-skill-damage">技能伤害（待伤害公式批次）</el-button>
        <el-text size="small" type="info" data-testid="bt-skill-damage-note">
          技能伤害需要 <code>skillId</code>，而该技能必须是角色<b>已装配</b>的技能（`SKILL_HOLD_STATUS = EQUIPPED`）。
          批次 32 只做了**增益型**施放（`SKILL_CAST`，不产伤害）；伤害公式的基础伤害仍取 0、天赋 / 技能效果并入
          常驻属性留 <b>D54</b>。<b>武器伤害</b>已由批次 37 落地为真实行动（§44.3，见上方「武器伤害」面板）。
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
        不适用本次行动的字段一律是 <b>null</b>，这里显示为「—」（<b>不是 0</b>）：移动只有起止格 / 体力消耗；
        <b>使用物品</b>只有 `itemId` 与目标治疗前后的生命值（`healthBefore` / `healthAfter`）；
        <b>施放技能</b>只有 `skillId` 与行动者 / 目标，伤害与生命值字段留空；
        <b>武器伤害</b>（§44.3）有 `itemId`（空手留空）、`hitValue` / `hitRoll` / `isHit` / `damageValue`
        与目标生命前后——<b>未命中</b>时伤害与生命字段全为 `null`（显示「—」）。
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
.w260 {
  width: 260px;
}
.w180 {
  width: 180px;
}
.w150 {
  width: 150px;
}
/* 结束战斗的「选结果」消息框内容（message 传的是 VNode，样式靠全局 class 生效） */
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
.exp-detail {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
</style>

<style>
/* message-box 的内容是运行时 VNode，scoped 选择器选不到，所以给「选结果」单独一条全局样式 */
.bt-finish-box .el-message-box__message {
  width: 100%;
}
.finish-pick .el-radio-group {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 16px;
}
</style>
