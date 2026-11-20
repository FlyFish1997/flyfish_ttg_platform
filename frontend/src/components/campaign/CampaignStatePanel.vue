<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { ApiError } from '../../api/client'
import { campaignCharacterApi, characterApi, positionApi } from '../../api/endpoints'
import type {
  CampaignBoardCharacterView,
  CharacterSkillView,
  CharacterTalentView,
  EffectiveAttrsView
} from '../../api/types'
import { dict } from '../../stores/dict'
import { skillCostText } from '../ability/abilityShared'
import { levelUpLabel, mindPointText, professionLevelUpLabel } from '../../views/character/progressDisplay'
import CharacterGrowthBlock from '../character/CharacterGrowthBlock.vue'
import {
  GROWTH_ATTRS,
  growthErrText,
  type GrowthAttrKey,
  type GrowthAttrValues
} from '../character/growthShared'

/**
 * 当前行动者的**状态**面板（契约 §56.3 第 4 块；加角色详情；加天赋 / 技能）。
 *
 * 数据源有四处，**刻意分开**：
 * 1. **角色详情**（契约 **§60.1 第 3 条 / §21.3**）：等级 / 职业 / 职业等级 / 经验 /
 *    生命值 / 精神值 / 职业点 / 心灵点 / 体力 / **行动点**（批次 86 · D108）—— 全部取 `/board` 的角色聚合（`boardCharacter`），
 *    **不新增接口**、也不额外读角色卡详情；**角色数值空值一律按 0 显示**（批次 95 / §88.2 第 2 条，
 *    含批次 96 / §89.3 起改公式值的 `maxMindPoint`），非数值字段（职业名 / 卡主 / 枚举）仍按「—」。
 * 2. **天赋 / 技能列表**（契约 **§61.1**）：同样来自 `boardCharacter.talents` /
 *    `boardCharacter.skills`（与 `GET /api/characters/{id}/abilities` **同源同形状**，
 *    含失效天赋 / 已拆下技能），点击开只读详情抽屉；装配 / 拆下 / 启停仍走角色卡页（§61.3）。
 * 3. **有效属性**：`GET /api/characters/{characterId}/effective-attrs`（契约 §40.3）——
 *    `{characterId, base, modifiers, effective}`。这个端点**不带资源点**。
 * 4. **体力兜底**：`GET /api/characters/{characterId}/position?mapId=` 的
 *    `staminaPoint` / `maxStaminaPoint`——只在 `/board` 还没带体力字段（老后端）时才用。
 *
 * （契约 §81 / 批次 84）另有两处**写**入口，都落在这张卡上：**手动升级** `POST .../level-up`
 * 与**属性点加点** `POST .../attributes`；成功后 `emit('changed')` 让父层重拉 `/board`
 * （真值仍以 `/board` 为准，面板不在前端自己拼升级后的数值）。
 * 店家模式可在本页顶部切换查看 / 操作本战役**全部在用卡**；玩家模式固定自己的卡。
 *
 * 为什么资源点不并进有效属性接口：那要改后端契约（§40.3 冻结了形状）；
 * 前端多读一次是只读、可接受。
 */
const props = defineProps<{
  characterId: string | null
  characterName: string | null
  /** 角色所在地图（体力兜底要用；为空则跳过）。 */
  mapId?: string | null
  /**
   * **`/board` 里这张卡的角色聚合**（契约 §60.1 第 3 条；§61 再加天赋 / 技能）。
   *
   * 详情区与天赋 / 技能列表的唯一数据源；角色数值缺字段按 0 显示（§88.2），非数值字段按「—」、
   * 列表缺字段按空列表显示（后端字段落地前也安全）。
   * 体力优先取这里的 `staminaPoint` / `maxStaminaPoint`（已是推导上限，§60.1 第 2 条）。
   */
  boardCharacter?: CampaignBoardCharacterView | null
  /**
   * **本战役 ID**（契约 **§81** / 批次 84）：升级 / 加点端点的路径参数
   * （`POST /api/campaigns/{id}/characters/{campaignCharacterId}/...`）。
   * 为空时「升级 / 加点」按钮禁用（只读展示）。
   */
  campaignId?: string | null
  /**
   * **本战役全部在用（ACTIVE）角色卡** = `/board` 的 `characters[]`（契约 §81.6 店家模式）。
   *
   * 店家模式下是**顶部角色下拉**的候选（含 NPC 与玩家卡）；玩家模式**不用**它
   * （固定 {@link boardCharacter} 那张自己的卡）。缺省 / 空数组时退化为「只有绑定卡」。
   */
  characters?: CampaignBoardCharacterView[]
  /**
   * 玩家模式（路由 `/my-campaigns/:id` 的战役桌面）：**没有角色下拉**，固定面板绑定的卡。
   * 店家模式（`/campaigns/:id`）可以切本战役全部在用卡——**只影响本状态页**，
   * 不动背包 / 装备页签（那两块仍按父层传入的 `characterId` 读）。
   */
  isPlayerMode?: boolean
}>()

/**
 * 「升级 / 加点成功，请父层重拉 `/board`」（契约 §81.6）。
 *
 * 父层只做一件事：调它已有的 `/board` 加载函数——面板不自己造第二套刷新逻辑。
 */
const emit = defineEmits<{ (e: 'changed'): void }>()

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

const attrs = ref<EffectiveAttrsView | null>(null)
/** 体力兜底（位置端点；只有 board 没带体力字段时才用）。 */
const positionStamina = ref<{ current: number | null; max: number | null }>({ current: null, max: null })
const loading = ref(false)
const errorText = ref('')

// ---------- （契约 §81.6 / 批次 84）：店家模式状态页的「角色选择」 ----------
//
// 口径：店家在他自己的战役桌面可以查看 / 操作**本战役全部角色**（NPC + 玩家卡）；
// 玩家只能看自己的卡。下拉**只影响本状态页**（角色详情 / 天赋技能 / 有效属性 / 升级与属性点），
// 不动父层的背包 / 装备页签——那两块的数据源仍是父层传入的 `characterId`。

/** 下拉选中的**战役角色行** ID（空 = 跟随父层绑定卡；玩家模式恒等于绑定卡）。 */
const selectedCampaignCharacterId = ref('')

/**
 * 店家是否**亲手**选过角色。
 *
 * 为什么需要这个标记：父层绑定卡（当前行动者）会随回合切换，而「默认 = 当前绑定角色」只该在
 * 用户没选过时跟随；用户亲手选过就保持他的选择（否则一换行动者状态页就跳走）。
 */
const userPickedRole = ref(false)

/** 父层绑定那张卡在**本战役的行 ID**（店家模式的默认值 / 玩家模式的固定值）。 */
const boundCampaignCharacterId = computed(() => props.boardCharacter?.campaignCharacterId ?? '')

/** 下拉候选 = `/board` 的 `characters[]`（后端只返回在用卡；这里不再二次过滤）。 */
const characterOptions = computed<CampaignBoardCharacterView[]>(() => props.characters ?? [])

/**
 * 当前状态页**正在看**的角色：下拉选择优先，未选 / 已失效 → 父层绑定卡。
 *
 * 玩家模式强制用绑定卡（没有下拉，也不允许通过状态页看别人的卡）。
 */
const activeBoardCharacter = computed<CampaignBoardCharacterView | null>(() => {
  if (props.isPlayerMode) {
    return props.boardCharacter ?? null
  }
  const picked = characterOptions.value.find(
    (c) => c.campaignCharacterId === selectedCampaignCharacterId.value
  )
  return picked ?? props.boardCharacter ?? null
})

/** 状态页实际读数据的角色卡主键；两者都没有时退回父层 `characterId`（老后端 / 空 board）。 */
const activeCharacterId = computed(
  () => activeBoardCharacter.value?.characterId ?? props.characterId ?? null
)

// ---------- （契约 §81 / 批次 84；§98.3 抽公共实现）：升级与属性点 ----------
//
// ⚠️ **规则不在这里**：五项顺序 / 单项 max / 增量合计 / 错误码文案 / 按钮禁用，全部由
// `components/character/growthShared.ts` 与 `components/character/CharacterGrowthBlock.vue`
// 提供——本页只负责「调哪个端点、成功后怎么刷新、提示什么」。
// 同一份 UI 也用在「我的角色卡」详情页（契约 §98.1），两处**禁止**各写一份规则。

/** 「升级与属性点」区块的组件引用（成功后清空输入用）。 */
const growthRef = ref<InstanceType<typeof CharacterGrowthBlock> | null>(null)

/**
 * 五项基础属性「当前值」（来自 `/board` 的战役生效值；空值按 0 显示，§88.2）。
 *
 * 没有在用卡时给 **`null`**（不是全 `undefined` 的对象）：区块据此区分「这张卡五项没初始化」
 * 与「本页还没有可操作的卡」，否则两种空态会显示成同一句提示。
 */
const growthAttrs = computed<GrowthAttrValues | null>(() => {
  const c = activeBoardCharacter.value
  if (!c) {
    return null
  }
  return {
    strength: c?.strength,
    constitution: c?.constitution,
    spirit: c?.spirit,
    agility: c?.agility,
    charm: c?.charm
  }
})

/** 未分配属性点（`attr_point` 列，`NULL` 按 **0** 展示）。 */
const growthAttrPoint = computed(() => activeBoardCharacter.value?.attrPoint ?? 0)

/** 属性上限 = `等级 × 10`（五项共用；等级空按 0、缺字段按 0 展示，§88.2 第 2 条）。 */
const growthAttrCap = computed(() => activeBoardCharacter.value?.attrCap ?? null)

/** 两轨**任一**可升 → 「升级」按钮可点（契约 §81.6）。 */
const canLevelUp = computed(
  () =>
    !!activeBoardCharacter.value?.roleLevelUpAvailable ||
    !!activeBoardCharacter.value?.professionLevelUpAvailable
)

const growthActing = ref(false)
const growthError = ref('')

/** 「升级」：调 §81.1；成功后提示两轨结果并让父层重拉 `/board`。 */
async function doLevelUp(): Promise<void> {
  const campaignId = props.campaignId
  const row = activeBoardCharacter.value
  if (!campaignId || !row || !canLevelUp.value || growthActing.value) {
    return
  }
  growthActing.value = true
  growthError.value = ''
  try {
    const result = await campaignCharacterApi.levelUp(campaignId, row.campaignCharacterId)
    const parts: string[] = []
    if ((result.levelsGained ?? 0) > 0) {
      parts.push(levelUpLabel(result.levelAfter, result.levelsGained))
    }
    if ((result.professionLevelsGained ?? 0) > 0) {
      parts.push(professionLevelUpLabel(result.professionLevelAfter, result.professionLevelsGained))
    }
    ElMessage.success(parts.length > 0 ? `升级成功：${parts.join('；')}` : '升级成功')
    emit('changed')
    await load()
  } catch (e) {
    growthError.value = growthErrText(e)
  } finally {
    growthActing.value = false
  }
}

/** 「确定加点」：调 §81.2；成功后提示加了什么、剩多少点，并让父层重拉 `/board`。 */
async function doAllocateAttrs(deltas: Partial<Record<GrowthAttrKey, number>>): Promise<void> {
  const campaignId = props.campaignId
  const row = activeBoardCharacter.value
  if (!campaignId || !row || growthActing.value || Object.keys(deltas).length === 0) {
    return
  }
  growthActing.value = true
  growthError.value = ''
  try {
    const result = await campaignCharacterApi.allocateAttrs(campaignId, row.campaignCharacterId, deltas)
    const parts = GROWTH_ATTRS.filter((attr) => (deltas[attr.key] ?? 0) > 0).map(
      (attr) => `${attr.label} +${deltas[attr.key]}`
    )
    ElMessage.success(
      `加点成功：${parts.join('、')}（未分配属性点 ${result.attrPointBefore ?? 0} → ` +
        `${result.attrPointAfter ?? 0}）`
    )
    growthRef.value?.resetInputs()
    emit('changed')
    await load()
  } catch (e) {
    growthError.value = growthErrText(e)
  } finally {
    growthActing.value = false
  }
}

// 换角色：清掉上一张卡的加点输入与错误（切卡时不能把 A 的输入用到 B 上）。
watch(
  () => activeCharacterId.value,
  () => {
    growthRef.value?.resetInputs()
    growthError.value = ''
  }
)

// 默认选择（契约 §81.6）：店家模式 = 父层绑定卡（用户亲手选过就保持）；玩家模式恒 = 自己的卡。
watch(
  () => [
    props.isPlayerMode,
    boundCampaignCharacterId.value,
    characterOptions.value.map((c) => c.campaignCharacterId).join(',')
  ] as const,
  () => {
    if (props.isPlayerMode) {
      userPickedRole.value = false
      selectedCampaignCharacterId.value = boundCampaignCharacterId.value
      return
    }
    if (!userPickedRole.value) {
      selectedCampaignCharacterId.value = boundCampaignCharacterId.value
      return
    }
    // 亲手选过：候选里还有它就保持；它被停用 / 移出后回落绑定卡
    const ids = characterOptions.value.map((c) => c.campaignCharacterId)
    if (!selectedCampaignCharacterId.value || !ids.includes(selectedCampaignCharacterId.value)) {
      userPickedRole.value = false
      selectedCampaignCharacterId.value = boundCampaignCharacterId.value
    }
  },
  { immediate: true }
)

/** 店家亲手选角色（`el-select` 只在用户交互时抛 `change`，程序赋值不会触发本函数）。 */
function onRolePicked(): void {
  userPickedRole.value = true
}

/** 五项属性（契约 §3.5 的顺序：力量 / 体质 / 精神 / 敏捷 / 魅力）。 */
const attrRows = computed(() => {
  const e = attrs.value?.effective
  if (!e) {
    return []
  }
  return [
    { code: 'STRENGTH', label: '力量', value: e.strength },
    { code: 'CONSTITUTION', label: '体质', value: e.constitution },
    { code: 'SPIRIT', label: '精神', value: e.spirit },
    { code: 'AGILITY', label: '敏捷', value: e.agility },
    { code: 'CHARM', label: '魅力', value: e.charm }
  ]
})

/**
 * 角色数值字段的空值一律 **`0`**（批次 95 / 契约 §88.2 第 2 条 / 业务规则 §40 R4：`/board` 的
 * `CharacterView` 数值段与成长字段同样 0 代替 null；前端格式化再兜一层 0）。
 * 非数值字段（职业名 / 卡主 / 时间 / 枚举中文）仍显示「—」，见 {@link detailRows} 里的 `?? '—'`。
 *
 * 批次 96 / 契约 §89.3 起 `maxMindPoint` 不再是事实性 null（批次 105 起公式 = floor(等级 / 10)，仍恒非空），
 * 所以本页**没有**「事实性 null 显示 —」的数值特例了；数值一律 0 兜底。
 */
function nz(value: number | null | undefined): string {
  return value === null || value === undefined ? '0' : String(value)
}

/** 「当前 / 上限」；两边各自独立判空（角色数值空值按 0）。 */
function pair(current: number | null | undefined, max: number | null | undefined): string {
  return `${nz(current)} / ${nz(max)}`
}

/** 体力：**board 优先**（店家也读得到，且上限是推导值），老后端才退回位置接口。 */
const stamina = computed<{ current: number | null; max: number | null }>(() => {
  const char = activeBoardCharacter.value
  if (char && char.staminaPoint !== undefined) {
    return { current: char.staminaPoint ?? null, max: char.maxStaminaPoint ?? null }
  }
  if (char && char.maxStaminaPoint !== undefined) {
    return { current: null, max: char.maxStaminaPoint ?? null }
  }
  return positionStamina.value
})

/** 角色详情区：契约 §60.1 第 3 条 / §21.3 列出的字段（外加卡主昵称）。 */
const detailRows = computed(() => {
  const char = activeBoardCharacter.value
  return [
    { key: 'level', label: '等级', value: nz(char?.level) },
    { key: 'profession', label: '职业', value: char?.professionName ?? '—' },
    { key: 'profession-level', label: '职业等级', value: nz(char?.professionLevel) },
    { key: 'exp', label: '经验', value: nz(char?.exp) },
    { key: 'health', label: '生命值', value: pair(char?.healthPoint, char?.maxHealthPoint) },
    { key: 'spirit', label: '精神值', value: pair(char?.spiritPoint, char?.maxSpiritPoint) },
    {
      key: 'profession-point',
      label: '职业点',
      value: pair(char?.professionPoint, char?.maxProfessionPoint)
    },
    // 批次 96（契约 §89.3 / 业务规则 §41 R3；批次 105 起公式 = floor(max(0, 等级) / 10)，推导值、恒非空），
    // 不再是「没有上限」的事实性 null；显示「当前 / 上限」，老后端字段缺失时降级为只显示当前值。
    { key: 'mind-point', label: '心灵点', value: mindPointText(char?.mindPoint, char?.maxMindPoint) },
    { key: 'stamina', label: '体力', value: pair(stamina.value.current, stamina.value.max) },
    // 批次 86（D108）：行动点**只展示**，本批不消耗、不拦截任何动作；
    // 当前值列 `NULL` 时按上限读（后端已兜底，这里再 `??` 一次，兼容字段未落地的老后端）。
    {
      key: 'action-point',
      label: '行动点',
      value: pair(char?.actionPoint ?? char?.actionPointCap, char?.actionPointCap)
    },
    { key: 'owner', label: '卡主', value: char?.ownerNickname ?? '—' }
  ]
})

// ---------- （契约 §61）：天赋 / 技能列表 + 只读详情抽屉 ----------

/**
 * 该角色卡**拥有的**天赋 / 技能（含 `INVALID` 失效天赋、`UNEQUIPPED` 已拆下技能）。
 *
 * 数据全部来自 `/board` 的角色聚合（与 abilities 端点同源，§61.1 第 3 条）；
 * 这里**不再单独请求 abilities**，避免同一份数据两个真源。
 */
const talents = computed<CharacterTalentView[]>(() => activeBoardCharacter.value?.talents ?? [])
const skills = computed<CharacterSkillView[]>(() => activeBoardCharacter.value?.skills ?? [])

/** 枚举中文一律走字典（约定 6）：没有码值时显示「—」，查不到时退回码值原文。 */
function dictLabel(dictType: string, code: string | null | undefined): string {
  if (!code) {
    return '—'
  }
  return dict.label(dictType, code) || code
}

/** 属性码 → 中文（字典 `CHAR_ATTR`）。 */
function attrLabelOf(attrCode: string): string {
  return dict.label('CHAR_ATTR', attrCode) || attrCode
}

/** 带符号整数：`+3` / `-1` / `0`（与有效属性 / 能力面板同一写法）。 */
function signedOf(value: number): string {
  return value > 0 ? `+${value}` : String(value)
}

function talentTypeLabel(row: CharacterTalentView): string {
  return dictLabel('TALENT_TYPE', row.talentType)
}

/** 天赋状态：字典 `TALENT_HOLD_STATUS`（`EFFECTIVE` 生效 / `INVALID` 失效）。 */
function talentStatusLabel(row: CharacterTalentView): string {
  return dictLabel('TALENT_HOLD_STATUS', row.status)
}

function talentStatusTag(row: CharacterTalentView): TagType {
  return row.status === 'EFFECTIVE' ? 'success' : 'info'
}

function skillTypeLabel(row: CharacterSkillView): string {
  return dictLabel('SKILL_TYPE', row.skillType)
}

/** 技能状态：字典 `SKILL_HOLD_STATUS`（`EQUIPPED` 已装配 / `UNEQUIPPED` 已拆下）。 */
function skillStatusLabel(row: CharacterSkillView): string {
  return dictLabel('SKILL_HOLD_STATUS', row.status)
}

function skillStatusTag(row: CharacterSkillView): TagType {
  return row.status === 'EQUIPPED' ? 'success' : 'info'
}

/** 来源：字典 `ABILITY_SOURCE`（`RACE` 种族自带 / `PROFESSION` 职业自带 / `MANUAL` 手动授予）。 */
function sourceLabel(row: CharacterTalentView | CharacterSkillView): string {
  return dictLabel('ABILITY_SOURCE', row.sourceType)
}

/**
 * 技能消耗文案（与 `CharacterAbilitiesPanel` 同一口径，契约 §39.6）：
 * 多条明细用「、」连接；无消耗 = 「不消耗」。
 */
function costLabelOf(row: CharacterSkillView): string {
  return skillCostText(row.costs)
}

/** 增益持续回合（`0` / `null` = 不产生增益）。 */
function buffLabelOf(row: CharacterSkillView): string {
  const rounds = row.buffDurationRounds
  return rounds && rounds > 0 ? `${rounds} 回合` : '不产生增益'
}

/** 抽屉里要展示的是哪一类能力（天赋 / 技能）以及对应的行数据。 */
type AbilityKind = 'talent' | 'skill'

interface AbilityDetailState {
  kind: AbilityKind
  talent: CharacterTalentView | null
  skill: CharacterSkillView | null
}

const abilityDrawerVisible = ref(false)
const abilityDetail = ref<AbilityDetailState | null>(null)

const detailTalent = computed(() =>
  abilityDetail.value?.kind === 'talent' ? abilityDetail.value.talent : null
)
const detailSkill = computed(() =>
  abilityDetail.value?.kind === 'skill' ? abilityDetail.value.skill : null
)
const abilityDrawerTitle = computed(() =>
  abilityDetail.value?.kind === 'skill' ? '技能详情' : '天赋详情'
)

function openTalentDetail(row: CharacterTalentView): void {
  abilityDetail.value = { kind: 'talent', talent: row, skill: null }
  abilityDrawerVisible.value = true
}

function openSkillDetail(row: CharacterSkillView): void {
  abilityDetail.value = { kind: 'skill', talent: null, skill: row }
  abilityDrawerVisible.value = true
}

async function load(): Promise<void> {
  // 状态页看哪张卡：下拉选择（店家模式）→ 父层绑定卡；都没有就空态。
  const characterId = activeCharacterId.value
  if (!characterId) {
    attrs.value = null
    positionStamina.value = { current: null, max: null }
    return
  }
  loading.value = true
  errorText.value = ''
  try {
    attrs.value = await characterApi.effectiveAttrs(characterId)
  } catch (e) {
    attrs.value = null
    errorText.value =
      e instanceof ApiError ? `${e.message}（${e.code}）` : '读取角色状态失败'
  } finally {
    loading.value = false
  }

  // 体力兜底：位置端点（卡主 / 该战役店家可读）。board 带了体力时它只作备用。
  if (characterId && props.mapId) {
    try {
      const pos = await positionApi.get(characterId, props.mapId)
      positionStamina.value = {
        current: pos?.staminaPoint ?? null,
        max: pos?.maxStaminaPoint ?? null
      }
    } catch {
      positionStamina.value = { current: null, max: null }
    }
  }
}

watch(() => [activeCharacterId.value, props.mapId], () => void load(), { immediate: true })

/**
 * 状态面板头部「刷新」（批次 84 补）：**先重拉本页有效属性，再让父层重拉 `/board`**。
 *
 * 为什么要多这一步：升级 / 加点的成长字段（等级、属性点、上限、可升级标记）来自 `/board`，
 * 面板自己只持有父层传进来的快照；只 `load()` 的话手动点「刷新」看不到成长块变化。
 * 顺序按 Lead 定的「先 load()、再 emit」；不会重复请求（父层 loadBoard 不回调本组件的 load）。
 */
async function refresh(): Promise<void> {
  await load()
  emit('changed')
}

defineExpose({ reload: load })
</script>

<template>
  <div v-loading="loading" class="state-panel" data-testid="board-state-panel">
    <div class="panel-head">
      <span>状态</span>
      <el-text size="small" type="info" data-testid="board-state-actor-name">
        {{ activeBoardCharacter?.characterName ?? characterName ?? '—' }}
      </el-text>
      <!-- 契约 §75.3 / 业务规则 §32 R1：鬼魂态（生效生命值 ≤ 0）在状态面板同样给可见标记；
           生命值行在下方「角色详情」里（`board-state-health`），两处说的是同一张生效卡面。 -->
      <el-tag
        v-if="activeBoardCharacter?.ghost"
        size="small"
        type="info"
        effect="dark"
        data-testid="board-ghost-badge"
      >
        鬼魂
      </el-tag>
      <el-button link type="primary" data-testid="board-state-refresh" @click="refresh">
        刷新
      </el-button>
    </div>

    <!--
      批次 84（契约 §81.6）：**店家模式**状态页顶部的角色下拉。
      候选 = 本战役全部在用（ACTIVE）角色（NPC + 玩家卡）；默认 = 父层绑定的当前行动者。
      选择**只影响本状态页**（角色详情 / 天赋技能 / 有效属性 / 升级与属性点），不动背包 / 装备页签；
      玩家模式**没有**这个下拉（固定自己的卡）。
    -->
    <div
      v-if="!isPlayerMode && characterOptions.length > 0"
      class="actor-picker"
      data-testid="board-state-role-picker"
    >
      <span class="picker-label">查看角色</span>
      <el-select
        v-model="selectedCampaignCharacterId"
        size="small"
        class="picker-select"
        placeholder="选择本战役角色（在用）"
        data-testid="board-state-role-select"
        @change="onRolePicked"
      >
        <el-option
          v-for="row in characterOptions"
          :key="row.campaignCharacterId"
          :label="row.characterName ?? row.characterId"
          :value="row.campaignCharacterId"
        />
      </el-select>
      <el-text size="small" type="info">只影响「状态」页</el-text>
    </div>

    <el-alert v-if="errorText" :title="errorText" type="warning" :closable="false" class="alert" />

    <!-- 批次 56（契约 §60.1 第 3 条 / §21.3）：角色详情区，数据全部来自 `/board` 的角色聚合 -->
    <div class="detail-block" data-testid="board-state-detail">
      <div class="group-title">角色详情</div>
      <el-descriptions :column="2" border size="small" class="detail-grid">
        <el-descriptions-item v-for="row in detailRows" :key="row.key" :label="row.label">
          <span :data-testid="`board-state-${row.key}`">{{ row.value }}</span>
        </el-descriptions-item>
      </el-descriptions>
    </div>

    <!--
      批次 84（契约 §81 / 冻结稿 §6）；批次 106（§98.3）抽成两页共用的
      `components/character/CharacterGrowthBlock.vue`——**规则只有一份**：
      - 升级 = 手动：经验只累加，达门槛后按钮才可点（两轨任一可升）；点一次每条满足门槛的轨 +1 级；
      - 每升 1 级发 5 点未分配属性点；加点受「等级 × 10」上限约束（`el-input-number` 的 max 已卡好）；
      - 只增不减（不做洗点 / 减点 / 重置）。
      本页只负责「调哪个端点 + 成功后怎么刷新」；testid 仍是冒烟脚本依赖的 board-growth-* 一组。
    -->
    <CharacterGrowthBlock
      ref="growthRef"
      mode="campaign"
      :attrs="growthAttrs"
      :attr-point="growthAttrPoint"
      :attr-cap="growthAttrCap"
      :level-up-enabled="canLevelUp"
      :editable="!!campaignId && !!activeBoardCharacter"
      :busy="growthActing"
      :error="growthError"
      @level-up="doLevelUp"
      @allocate="doAllocateAttrs"
    />

    <!--
      批次 57（契约 §61.1 第 2 条）：状态页的**天赋 / 技能只读列表**。
      每项 = 名称 + 等级 + 状态标签；点击任意一项打开详情抽屉（本页只读，写操作仍走角色卡页）。
    -->
    <div class="ability-block" data-testid="board-state-talents">
      <div class="group-title">天赋（{{ talents.length }}）</div>
      <div v-if="talents.length === 0" class="empty-line" data-testid="board-state-talents-empty">
        暂无天赋
      </div>
      <ul v-else class="ability-list">
        <li v-for="row in talents" :key="row.characterTalentId">
          <button
            type="button"
            class="ability-row"
            data-testid="board-talent-row"
            @click="openTalentDetail(row)"
          >
            <span class="ability-name" data-testid="board-talent-name">
              {{ row.talentName || row.talentId }}
            </span>
            <span class="ability-level" data-testid="board-talent-level">
              等级 {{ nz(row.talentLevel) }}
            </span>
            <el-tag size="small" :type="talentStatusTag(row)" data-testid="board-talent-status">
              {{ talentStatusLabel(row) }}
            </el-tag>
          </button>
        </li>
      </ul>
    </div>

    <div class="ability-block" data-testid="board-state-skills">
      <div class="group-title">技能（{{ skills.length }}）</div>
      <div v-if="skills.length === 0" class="empty-line" data-testid="board-state-skills-empty">
        暂无技能
      </div>
      <ul v-else class="ability-list">
        <li v-for="row in skills" :key="row.characterSkillId">
          <button
            type="button"
            class="ability-row"
            data-testid="board-skill-row"
            @click="openSkillDetail(row)"
          >
            <span class="ability-name" data-testid="board-skill-name">
              {{ row.skillName || row.skillId }}
            </span>
            <!-- 契约 §107：技能没有等级（skillLevel 已删除），改为显示「伤害」 -->
            <span class="ability-level" data-testid="board-skill-damage">
              伤害 {{ nz(row.damageValue) }}
            </span>
            <el-tag size="small" :type="skillStatusTag(row)" data-testid="board-skill-status">
              {{ skillStatusLabel(row) }}
            </el-tag>
          </button>
        </li>
      </ul>
    </div>

    <template v-if="attrs">
      <div class="group-title">有效属性</div>
      <div class="attr-grid">
        <div v-for="row in attrRows" :key="row.code" class="attr-cell">
          <div class="attr-label">{{ row.label }}</div>
          <div class="attr-value" :data-testid="`board-attr-${row.code.toLowerCase()}`">
            {{ row.value ?? '—' }}
          </div>
        </div>
      </div>

      <div v-if="attrs.modifiers && attrs.modifiers.length > 0" class="modifier-list">
        <div class="group-title">修正来源</div>
        <el-tag v-for="(mod, index) in attrs.modifiers" :key="index" size="small" type="info">
          {{ dict.label('CHAR_ATTR', mod.attrCode) || mod.attrCode }}
          {{ mod.value > 0 ? '+' : '' }}{{ mod.value }}
          <span v-if="mod.sourceName">（{{ mod.sourceName }}）</span>
        </el-tag>
      </div>
    </template>

    <!--
      批次 57：天赋 / 技能**只读详情抽屉**（沿用桌面右键详情抽屉的 `el-drawer` + `el-descriptions` 风格）。
      字段 testid 见设计：`board-ability-*`；技能多「消耗点数 / 增益回合」两项。
    -->
    <el-drawer
      v-model="abilityDrawerVisible"
      :title="abilityDrawerTitle"
      size="420px"
      data-testid="board-ability-drawer"
    >
      <div data-testid="board-ability-detail">
        <!-- 天赋详情 -->
        <el-descriptions v-if="detailTalent" :column="1" border size="small">
          <el-descriptions-item label="名称">
            <span data-testid="board-ability-name">{{ detailTalent.talentName || detailTalent.talentId }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="类型">
            <span data-testid="board-ability-type">{{ talentTypeLabel(detailTalent) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="等级">
            <span data-testid="board-ability-level">{{ nz(detailTalent.talentLevel) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag size="small" :type="talentStatusTag(detailTalent)">
              <span data-testid="board-ability-status">{{ talentStatusLabel(detailTalent) }}</span>
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="效果说明">
            <span data-testid="board-ability-effect">{{ detailTalent.effectDesc || '—' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="效果明细">
            <div class="effect-list" data-testid="board-ability-effects">
              <div
                v-for="(effect, index) in detailTalent.effects || []"
                :key="index"
                class="effect-row"
                data-testid="board-ability-effect-row"
              >
                {{ attrLabelOf(effect.attrCode) }} {{ signedOf(effect.numValue) }}
              </div>
              <span v-if="!detailTalent.effects || detailTalent.effects.length === 0">—</span>
            </div>
          </el-descriptions-item>
          <el-descriptions-item label="来源">
            <span data-testid="board-ability-source">{{ sourceLabel(detailTalent) }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <!-- 技能详情（比天赋多「伤害 / 消耗 / 增益回合」，且**没有等级**——契约 §107） -->
        <el-descriptions v-else-if="detailSkill" :column="1" border size="small">
          <el-descriptions-item label="名称">
            <span data-testid="board-ability-name">{{ detailSkill.skillName || detailSkill.skillId }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="类型">
            <span data-testid="board-ability-type">{{ skillTypeLabel(detailSkill) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="伤害">
            <span data-testid="board-ability-damage">{{ nz(detailSkill.damageValue) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag size="small" :type="skillStatusTag(detailSkill)">
              <span data-testid="board-ability-status">{{ skillStatusLabel(detailSkill) }}</span>
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="效果说明">
            <span data-testid="board-ability-effect">{{ detailSkill.effectDesc || '—' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="效果明细">
            <div class="effect-list" data-testid="board-ability-effects">
              <div
                v-for="(effect, index) in detailSkill.effects || []"
                :key="index"
                class="effect-row"
                data-testid="board-ability-effect-row"
              >
                {{ attrLabelOf(effect.attrCode) }} {{ signedOf(effect.numValue) }}
              </div>
              <span v-if="!detailSkill.effects || detailSkill.effects.length === 0">—</span>
            </div>
          </el-descriptions-item>
          <el-descriptions-item label="消耗">
            <span data-testid="board-ability-cost">{{ costLabelOf(detailSkill) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="增益回合">
            <span data-testid="board-ability-buff">{{ buffLabelOf(detailSkill) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="来源">
            <span data-testid="board-ability-source">{{ sourceLabel(detailSkill) }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <el-empty v-else description="没有可展示的天赋 / 技能详情" />
      </div>
      <el-text size="small" type="info" class="note">
        只读详情：数据来自桌面聚合（`GET /campaigns/{id}/board`，契约 §61.1）；装配 / 拆下 / 启停仍走角色卡页。
      </el-text>
    </el-drawer>
  </div>
</template>

<style scoped>
.state-panel {
  min-height: 120px;
}
.panel-head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 8px;
  font-weight: 600;
}
.detail-block {
  margin-bottom: 10px;
}
.detail-grid {
  margin-top: 4px;
}
/* ：店家模式状态页顶部的角色下拉（只影响本状态页；玩家模式不渲染） */
.actor-picker {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
}
.picker-label {
  font-size: 12px;
  color: #64748b;
}
.picker-select {
  width: 220px;
}
/* ：升级与属性点块的样式已随组件搬到 components/character/CharacterGrowthBlock.vue（scoped） */
/* ：天赋 / 技能只读列表（横向排布，窄屏自然折行） */
.ability-block {
  margin-bottom: 10px;
}
.ability-list {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 4px 0 0;
  padding: 0;
  list-style: none;
}
.ability-row {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 5px 10px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  background: var(--el-fill-color-blank);
  color: var(--el-text-color-primary);
  font-size: 13px;
  cursor: pointer;
  text-align: left;
}
.ability-row:hover {
  border-color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}
.ability-name {
  font-weight: 600;
}
.ability-level {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.empty-line {
  margin-top: 4px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}
.effect-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.effect-row {
  font-size: 13px;
}
.note {
  display: block;
  margin-top: 10px;
}
.attr-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(84px, 1fr));
  gap: 8px;
}
.attr-cell {
  padding: 6px 8px;
  background: #f8fafc;
  border-radius: 6px;
}
.attr-label {
  font-size: 12px;
  color: #64748b;
}
.attr-value {
  font-size: 18px;
  font-weight: 600;
}
.modifier-list {
  margin-top: 8px;
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: center;
}
.group-title {
  font-size: 12px;
  color: #64748b;
  width: 100%;
}
.alert {
  margin-bottom: 8px;
}
</style>
