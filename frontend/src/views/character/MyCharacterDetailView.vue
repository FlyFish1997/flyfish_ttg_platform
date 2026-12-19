<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { characterApi, playerApi, professionApi, raceApi, assetDefaults } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import CharacterItemsPanel from './CharacterItemsPanel.vue'
import CharacterAbilitiesPanel from '../../components/character/CharacterAbilitiesPanel.vue'
import CharacterEffectiveAttrs from '../../components/character/CharacterEffectiveAttrs.vue'
import EquippedSlotsPanel from '../../components/item/EquippedSlotsPanel.vue'
import { effectiveAttrText } from '../../components/character/effectiveAttrText'
import CharacterGrowthBlock from '../../components/character/CharacterGrowthBlock.vue'
import {
  GROWTH_ATTRS,
  growthErrText,
  type GrowthAttrKey,
  type GrowthAttrValues
} from '../../components/character/growthShared'
import CopyableIdText from '../../components/common/CopyableIdText.vue'
import ImageUploadField from '../../components/common/ImageUploadField.vue'
import type {
  CharacterProgressView,
  EffectiveAttrsView,
  PlayerBriefView,
  PlayerCharacterView,
  ProfessionView,
  RaceView
} from '../../api/types'
import {
  expProgressText,
  hasProfession,
  levelUpLabel,
  numText,
  professionLevelUpLabel
} from './progressDisplay'

/**
 * 玩家角色卡**详情页**（批次 104 / 契约 §96 / 业务规则 §48）。
 *
 * 用户 2026-11-17 口径：「玩家角色卡这部分的列表和详情，都应该采用 NPC 角色卡这部分的样式。
 * 但是要注意一下有些东西是 NPC 角色卡独有的，不应该在玩家角色卡中体现」。
 *
 * 本页 = **NPC 详情页（NpcDetailView）的同款版式**，去掉 NPC 独有的东西：
 * 1. **同款**：右上角动作按钮条（返回列表 / 刷新 / 持有物品 / 天赋 · 技能）、立绘大图、
 *    两列身份描述列表、数值描述列表（五维显示有效值 4（3+1））、六个上限区块（每个标签带「?」
 *    悬浮给出计算规则）、已装备六槽、有效属性与来源、身份类字段编辑表单、启停 / 转让。
 * 2. **契约 §96 明确不搬的 NPC 独有项**：
 *    - **编辑数值区**（等级 / 职业 / 职业等级 / 五项属性的**直接改写**）：PUT /api/characters/{id}
 *      不收数值（§28.2 末段），玩家卡职业固定「无职业」（§80.1 / §36 R2 / R3）。
 *      **批次 106 / 契约 §98.1 起例外**：等级与五项属性可以通过**成长动作**改
 *      （「升级」与「属性点加点」，两处都在下方「升级与属性点」区块里，
 *      与战役桌面状态页**同一份实现**）——但那不是「随便填一个数」，仍要过经验门槛 / 属性点与上限校验。
 *      战役中这两个动作禁用（§91.9 战役锁，服务端 40960）。
 *    - **AI 人格绑定**：人格只对 NPC 卡有意义（§46.4 第 13 行）。
 *    - **复制授权 / 复制我的 NPC / 可复制的 NPC**：玩家角色卡不可复制（§43.5 返回 40000）。
 *    - **职业下拉 / 职业等级输入**：职业与等级均不可改，只做只读展示 + 「不可修改」提示。
 * 3. **战役锁**（批次 99 第二部分 / D122 / 契约 §91.9）：卡在未结束战役里 ACTIVE 时，
 *    战役外不得改**立绘 / 物品 / 装备 / 技能 / 天赋**；批次 105 起**角色介绍**也进同一条锁。
 *    本页据此禁用立绘上传与角色介绍输入，并给出「战役中」提示。
 *    **只读查阅**：右上角「持有物品」「天赋 / 技能」在战役中仍可打开，但弹窗内以 `readonly`
 *    只展示列表与只读详情，不渲染/不发起任何写请求（调整仍只能在战役桌面里做）。
 * 4. **身份不可编辑**（批次 105 / 契约 §97，用户 2026-11-18）：玩家卡的**角色名 / 性别 / 种族**
 *    创建后不可修改，本页只读展示；可编辑项只剩**立绘 / 角色介绍**（后者战役中禁用）。
 *
 * 测试位（data-testid）说明：本页**沿用**旧详情抽屉的 my-card-detail-* 与
 * player-items-* / player-abilities-* 命名，冒烟判据只改「从哪里打开」，不改读数语义。
 */
const props = defineProps<{ characterId: string }>()

const router = useRouter()

const detail = ref<PlayerCharacterView | null>(null)
const loading = ref(false)
const saving = ref(false)
const acting = ref(false)
const errorText = ref('')

/** 有职业才渲染职业轨两行（历史卡可能带职业；新卡恒「无职业」）。 */
const professionVisible = computed(() => hasProfession(detail.value))

/**
 * 战役锁（D122 / §91.9）：服务端判、前端只按视图字段 campaignLocked 禁用入口。
 * 禁用只是「点不出必然失败的操作」，最终拒绝仍在服务端（40960）。
 */
const campaignLocked = computed(() => detail.value?.campaignLocked === true)
const CAMPAIGN_LOCK_HINT =
  '这张卡在战役中：不能调整物品 / 装备 / 技能 / 天赋 / 立绘；可在本页右上角「持有物品」「天赋 / 技能」' +
  '只读查阅，调整请到战役桌面对应页签'

// 战役锁的文案**不在这里另写一份**：成长区块与 40960 错误统一用
// `growthShared#growthLockedText`（「这张卡在战役中：升级与加点禁用，请到战役桌面「状态」页调整」）。
// 页内另一句 {@link CAMPAIGN_LOCK_HINT} 讲的是**物品 / 装备 / 技能 / 天赋 / 立绘**，是另一组动作，
// 刻意不合并——但「升级 / 加点」这一组只能有一种说法。

// ---- （契约 §98.1 / 批次 106）：战役外升级与属性点 ----
//
// 规则与 UI 全部来自 components/character/growthShared.ts + CharacterGrowthBlock.vue
// （与战役桌面状态页**同一份实现**，§98.3 明令禁止两份规则）；本页只负责
// 「调 /api/characters/{id}/level-up|attributes、成功后**就地**刷新本页数值」。

/** 区块组件引用（加点成功后清空输入）。 */
const growthRef = ref<InstanceType<typeof CharacterGrowthBlock> | null>(null)

/** 五项基础属性当前值（`GET /api/characters/{id}` 的数值段；空按 0 展示，§88.2）。 */
const growthAttrs = computed<GrowthAttrValues | null>(() => {
  const d = detail.value
  if (!d) {
    return null
  }
  return {
    strength: d?.strength,
    constitution: d?.constitution,
    spirit: d?.spirit,
    agility: d?.agility,
    charm: d?.charm
  }
})

/** 未分配属性点（§98.1-a 字段；老后端没有时按 0）。 */
const growthAttrPoint = computed(() => detail.value?.attrPoint ?? 0)

/** 属性上限 = 等级 × 10（后端派生字段 `attrCap`，五项共用）。 */
const growthAttrCap = computed(() => detail.value?.attrCap ?? null)

/**
 * 「升级」按钮是否可点（契约 §98.1-a）。
 *
 * 三态刻意区分：`roleLevelUpAvailable === true` 可点；=== false 置灰（经验不足）；
 * **`undefined`（老后端 / 字段未落地）不禁用**——由后端 `40958` 兜底：宁可多一次失败请求，
 * 也不要让新后端上按钮永远点不动。
 */
const growthLevelUpEnabled = computed(() => detail.value?.roleLevelUpAvailable !== false)

const growthActing = ref(false)
const growthError = ref('')

/**
 * 用**回执**就地刷新本页数值（§98.3「成功后用回执就地刷新本页数值，不要整页 reload」）。
 *
 * 只覆盖回执里确实带回来的成长字段（等级 / 经验 / 五项属性 / 属性点 / 属性上限 / 三项上限），
 * 身份字段、立绘、启停状态一概不动——那些与本次操作无关，重新拼反而可能覆盖掉别人刚改的值。
 * 之后**再补**有效属性与六槽的重读：加点会改变有效属性以及生命 / 精神 / 体力上限。
 */
function applyProgressResult(result: CharacterProgressView): void {
  const d = detail.value
  if (!d) {
    return
  }
  d.level = result.levelAfter ?? d.level
  d.exp = result.exp ?? d.exp
  d.attrPoint = result.attrPointAfter ?? d.attrPoint
  d.attrCap = result.attrCap ?? d.attrCap
  d.strength = result.attrsAfter?.strength ?? d.strength
  d.constitution = result.attrsAfter?.constitution ?? d.constitution
  d.spirit = result.attrsAfter?.spirit ?? d.spirit
  d.agility = result.attrsAfter?.agility ?? d.agility
  d.charm = result.attrsAfter?.charm ?? d.charm
  d.maxHealthPoint = result.maxHealthPoint ?? d.maxHealthPoint
  d.maxSpiritPoint = result.maxSpiritPoint ?? d.maxSpiritPoint
  d.maxStaminaPoint = result.maxStaminaPoint ?? d.maxStaminaPoint
}

/**
 * 成长相关的**派生数据**重读：有效属性（§40.3）+ 已装备六槽（§93.3）。
 *
 * 这两个组件各自独立取数，回执给不到它们（有效属性还含天赋 / 被动技能 / 装备修正），
 * 所以写动作之后必须让它们自己重读一次，否则同一页会出现「属性变了、属性来源没变」。
 * 都是只读请求，失败不影响已刷新的数值（各自内部已兜错）。
 */
async function refreshDerived(): Promise<void> {
  reloadEffectiveAttrs()
  void equippedRef.value?.reload()
}

/** 「升级」：调 §98.1 第 1 个端点；成功后提示两轨结果并就地刷新。 */
async function doLevelUp(): Promise<void> {
  const current = detail.value
  if (!current || campaignLocked.value || growthActing.value) {
    return
  }
  growthActing.value = true
  growthError.value = ''
  try {
    const result = await characterApi.levelUp(current.characterId)
    const parts: string[] = []
    if ((result.levelsGained ?? 0) > 0) {
      parts.push(levelUpLabel(result.levelAfter, result.levelsGained))
    }
    if ((result.professionLevelsGained ?? 0) > 0) {
      parts.push(professionLevelUpLabel(result.professionLevelAfter, result.professionLevelsGained))
    }
    ElMessage.success(parts.length > 0 ? '升级成功：' + parts.join('；') : '升级成功')
    applyProgressResult(result)
    await refreshDerived()
  } catch (e) {
    growthError.value = growthErrText(e)
  } finally {
    growthActing.value = false
  }
}

/** 「确定加点」：调 §98.1 第 2 个端点；成功后提示加了什么、剩多少点，并就地刷新。 */
async function doAllocateAttrs(deltas: Partial<Record<GrowthAttrKey, number>>): Promise<void> {
  const current = detail.value
  if (!current || campaignLocked.value || growthActing.value || Object.keys(deltas).length === 0) {
    return
  }
  growthActing.value = true
  growthError.value = ''
  try {
    const result = await characterApi.allocateAttrs(current.characterId, deltas)
    const parts = GROWTH_ATTRS.filter((attr) => (deltas[attr.key] ?? 0) > 0).map(
      (attr) => attr.label + ' +' + deltas[attr.key]
    )
    ElMessage.success(
      '加点成功：' + parts.join('、') + '（未分配属性点 ' + (result.attrPointBefore ?? 0) + ' → ' +
        (result.attrPointAfter ?? 0) + '）'
    )
    applyProgressResult(result)
    growthRef.value?.resetInputs()
    await refreshDerived()
  } catch (e) {
    growthError.value = growthErrText(e)
  } finally {
    growthActing.value = false
  }
}

/** 后端 message 已是人话，这里只补「这一码该怎么办」。 */
function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '参数不合法：转让对象必须是玩家账号、不能是你自己；搜索关键字至少 2 个字'
    case 40300:
      return '这个接口对账号类型有要求'
    case 40302:
      return '可见但没有写权限'
    case 40406:
      return '角色卡不存在，或它不是你的（别人的卡一律按不存在处理）'
    case 40960:
      return '这张卡在战役中：战役外不能改立绘 / 物品 / 装备 / 技能 / 天赋'
    default:
      return ''
  }
}

function errText(e: unknown): string {
  if (e instanceof ApiError) {
    const hint = hintOf(e.code)
    return e.message + '（错误码 ' + e.code + '）' + (hint ? '，' + hint : '')
  }
  return e instanceof Error ? e.message : '操作失败，请稍后再试'
}

function fmt(t: string | null | undefined): string {
  return t ? t.replace('T', ' ').slice(0, 19) : '—'
}

/** 字典色值 → 标签内联样式；字典没给颜色就用 Element Plus 默认样式。 */
function dictTagStyle(dictType: string, code: string | null | undefined): Record<string, string> {
  const color = dict.color(dictType, code)
  return color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
}

// ---- 有效属性（§40.3 / §40.6）：与 NPC 详情同一个组件，本页不另发请求、也不自己求和 ----
const effectiveAttrsRef = ref<InstanceType<typeof CharacterEffectiveAttrs> | null>(null)
const effectiveView = ref<EffectiveAttrsView | null>(null)

/** 五维格文案：4（3+1）（没拉到有效属性时退化成「基础（基础+0）」）。 */
function attrText(key: 'strength' | 'constitution' | 'spirit' | 'agility' | 'charm'): string {
  return effectiveAttrText(effectiveView.value, key, detail.value?.[key])
}

function reloadEffectiveAttrs(): void {
  void effectiveAttrsRef.value?.reload()
}

// ---- 已装备六槽（批次 101 / 契约 §93.3）：与 NPC 详情同一个组件；只读，写入口在「持有物品」弹窗 ----
const equippedRef = ref<InstanceType<typeof EquippedSlotsPanel> | null>(null)

/** 物品面板里发生写动作后：重拉有效属性 + 重读六槽（否则关掉弹窗后页面还是旧内容）。 */
function onItemsChanged(): void {
  reloadEffectiveAttrs()
  void equippedRef.value?.reload()
}

// ---- 物品 / 天赋 · 技能弹窗：关闭即卸载，再打开重新拉取，不展示陈旧行 ----
const itemsVisible = ref(false)
const abilitiesVisible = ref(false)

/**
 * 六个上限的展示项（批次 100 口径，玩家侧沿用同一批文案）。
 *
 * 顺序按 NPC 详情同一口径：心灵点 / 职业点 / 生命 / 精神 / 体力 / 行动点——三列布局正好两行。
 * 每项的 ruleLines 是「?」悬浮时的计算规则；本页只负责说明，不参与计算
 * （唯一实现在后端：CharacterCapService / CharacterStaminaStore / CharacterProgressService）。
 */
const capRules = computed<
  {
    key: string
    label: string
    testid: string
    value: number | null | undefined
    ruleLines: string[]
  }[]
>(() => [
  {
    key: 'mind',
    label: '心灵点上限',
    testid: 'my-card-detail-mind-point',
    value: detail.value?.maxMindPoint,
    ruleLines: [
      '心灵点上限 = floor(max(0, 等级) / 10)（按十取整；等级空 / 负按 0）',
      '例：等级 9 → 0；等级 17 → 1；等级 20 → 2。0 就是 0，不是「无上限」。'
    ]
  },
  {
    key: 'profession',
    label: '职业点上限',
    testid: 'my-card-detail-profession-point',
    value: detail.value?.maxProfessionPoint,
    ruleLines: [
      '职业点上限 = floor(max(0, 职业等级) / 10) + 1 + 天赋修正 + 物品修正（两项修正当前恒 0，下限 1）',
      '例：职业等级 1 → 1；9 → 1；10 → 2；20 → 3。职业等级空 / 负按 0 读（即上限 1）。每战役回合推进时回满，也允许店家手动发放。'
    ]
  },
  {
    key: 'health',
    label: '生命上限',
    testid: 'my-card-detail-max-health',
    value: detail.value?.maxHealthPoint,
    ruleLines: [
      '生命上限 = 体质 × 10 + 等级 + floor(职业等级 / 2) + 种族体质族值 + 体质常驻修正',
      '「常驻修正」= 天赋 + 已装配被动技能 + 已装备物品（不含临时状态）',
      '等级 / 职业等级为空按 0；无职业时职业等级项按 0；向下取整只作用于「职业等级 / 2」'
    ]
  },
  {
    key: 'spirit',
    label: '精神上限',
    testid: 'my-card-detail-max-spirit',
    value: detail.value?.maxSpiritPoint,
    ruleLines: [
      '精神上限 = 精神 × 10 + 等级 + floor(职业等级 / 2) + 种族精神族值 + 精神常驻修正',
      '「常驻修正」= 天赋 + 已装配被动技能 + 已装备物品（不含临时状态）',
      '等级 / 职业等级为空按 0；无职业时职业等级按 0'
    ]
  },
  {
    key: 'stamina',
    label: '体力上限',
    testid: 'my-card-detail-max-stamina',
    value: detail.value?.maxStaminaPoint,
    ruleLines: [
      '体力上限 = 等级 × 2 + 敏捷 + 敏捷常驻修正',
      '「敏捷常驻修正」= 天赋 + 已装配被动技能 + 已装备物品的敏捷加成（不含临时状态与增益）；等级 / 敏捷为空按 0',
      '移动按途经格扣体力；每战役回合推进时全体回满（回满只发生在这一个时点）'
    ]
  },
  {
    key: 'action',
    label: '行动点上限',
    testid: 'my-card-detail-action-point',
    value: detail.value?.actionPointCap,
    ruleLines: [
      '行动点上限 = floor(等级 / 10) + floor(职业等级 / 10) + 1（向下取整，结果恒 ≥ 1）',
      '等级 / 职业等级为空按 0；无职业时职业等级项按 0。每战役回合推进时回满。'
    ]
  }
])

/** 上限「?」图标的 testid：拼成 my-card-cap-help-<key>。 */
function capHelpTestid(key: string): string {
  return 'my-card-cap-help-' + key
}

// ---- 种族 / 职业定义（§27.6）：显示名称；改卡时种族用启用项下拉 ----
const raceDefs = ref<RaceView[]>([])
const professionDefs = ref<ProfessionView[]>([])
const defsLoading = ref(false)
const raceDefsError = ref('')
const professionDefsError = ref('')

const raceDefById = computed(() => {
  const m = new Map<string, RaceView>()
  for (const r of raceDefs.value) {
    m.set(r.raceId, r)
  }
  return m
})
const professionDefById = computed(() => {
  const m = new Map<string, ProfessionView>()
  for (const p of professionDefs.value) {
    m.set(p.professionId, p)
  }
  return m
})

function raceLabel(r: RaceView): string {
  return r.raceName?.trim() || r.raceId
}

function professionLabel(p: ProfessionView): string {
  return p.professionName?.trim() || p.professionId
}

/** 显示用：先查名称，拿不到名称回退 ID（§27.6）。 */
function raceNameOf(raceId: string | null | undefined): string {
  if (!raceId) {
    return '—'
  }
  const def = raceDefById.value.get(raceId)
  return def ? raceLabel(def) : raceId
}

function professionNameOf(professionId: string | null | undefined): string {
  if (!professionId) {
    // 批次 83（§80.1 / §36 R1）：无职业 = profession_id 为空 → 展示层写「无职业」
    return '无职业'
  }
  const def = professionDefById.value.get(professionId)
  return def ? professionLabel(def) : professionId
}

/** 定义列表读不到时的提示：不影响读详情，只影响种族 / 职业的**名称显示**（拿不到名称回退 ID）。 */
const defsErrorText = computed(() => {
  const parts = [raceDefsError.value, professionDefsError.value].filter(Boolean)
  return parts.length > 0 ? parts.join('；') + '（只影响种族 / 职业的名称显示，名称拿不到时回退显示 ID）' : ''
})

// ---- 可编辑项（批次 105 / 契约 §97：只剩立绘与角色介绍；其余身份字段只读）----
const form = reactive({
  /**
   * **自定义**立绘 URL（§4.2 / §4.3）：空串 = 用默认立绘。
   * 回填用 customPortraitOf——不能把生效值塞回表单，否则保存一次就把默认图固化成自定义值。
   */
  portraitUrl: '',
  /** （D165 / 契约 §135）残血 / 死亡立绘的自定义值（空串 = 用该状态的默认图）。 */
  portraitLowUrl: '',
  portraitDeadUrl: '',
  background: ''
})

/** 从视图取**自定义**立绘：portraitIsDefault = true → 空串。 */
function customPortraitOf(c: PlayerCharacterView): string {
  return c.portraitIsDefault ? '' : (c.portraitUrl ?? '')
}

/** （D165 / 契约 §135）残血 / 死亡立绘的「自定义值」读法，与正常立绘同一口径。 */
function customLowPortraitOf(c: PlayerCharacterView): string {
  return c.portraitLowIsDefault ? '' : (c.portraitLowUrl ?? '')
}

function customDeadPortraitOf(c: PlayerCharacterView): string {
  return c.portraitDeadIsDefault ? '' : (c.portraitDeadUrl ?? '')
}

/** 立绘控件的默认图：这张卡当前生效的那张（后端已按种族 × 性别选好）。 */
const defaultPortraitUrl = computed(() => detail.value?.portraitUrl ?? assetDefaults.portraitGeneric)
const defaultLowPortraitUrl = computed(() => detail.value?.portraitLowUrl ?? assetDefaults.portraitLow)
const defaultDeadPortraitUrl = computed(() => detail.value?.portraitDeadUrl ?? assetDefaults.portraitDead)

/** 立绘控件的当前值（v-model:custom-value 双向绑定到表单字段）。 */
const customPortrait = computed({
  get: () => form.portraitUrl,
  set: (value: string) => {
    form.portraitUrl = value
  }
})

const customLowPortrait = computed({
  get: () => form.portraitLowUrl,
  set: (value: string) => {
    form.portraitLowUrl = value
  }
})

const customDeadPortrait = computed({
  get: () => form.portraitDeadUrl,
  set: (value: string) => {
    form.portraitDeadUrl = value
  }
})

/** 用详情回填表单（批次 105：只有立绘 / 角色介绍两个可编辑项）。 */
function fill(c: PlayerCharacterView): void {
  form.portraitUrl = customPortraitOf(c)
  form.portraitLowUrl = customLowPortraitOf(c)
  form.portraitDeadUrl = customDeadPortraitOf(c)
  form.background = c.background ?? ''
}

const isActive = computed(() => detail.value?.status === 'ACTIVE')

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    const view = await characterApi.get(props.characterId)
    detail.value = view
    fill(view)
  } catch (e) {
    detail.value = null
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

async function loadDefinitions(): Promise<void> {
  defsLoading.value = true
  raceDefsError.value = ''
  professionDefsError.value = ''
  try {
    try {
      raceDefs.value = (await raceApi.list()) ?? []
    } catch (e) {
      raceDefs.value = []
      raceDefsError.value = e instanceof ApiError ? e.message : '读取种族列表失败'
    }
    try {
      professionDefs.value = (await professionApi.list()) ?? []
    } catch (e) {
      professionDefs.value = []
      professionDefsError.value = e instanceof ApiError ? e.message : '读取职业列表失败'
    }
  } finally {
    defsLoading.value = false
  }
}

/** 页面「刷新」：角色卡本体、有效属性与已装备六槽一起重读（三块同源，不能各刷各的）。 */
async function refreshAll(): Promise<void> {
  await load()
  reloadEffectiveAttrs()
  void equippedRef.value?.reload()
}

/**
 * 保存角色信息（批次 105 / 契约 §97：可编辑项只剩**立绘 / 角色介绍**）：
 * - 角色名 / 性别 / 种族创建后不可修改（服务端 400/40000），职业 / 等级同样固定（§80.2）；
 * - **立绘不同**：清空要发空串（后端定义 = 回到默认立绘，§4.2 / §4.3），所以这一项清空真的会保存；
 * - 角色介绍清空仍无保存口径 → 明确提示，不静默失败；
 * - 战役中：立绘与角色介绍都在锁定清单里，按钮已禁用，这里再兜底拦一次（服务端 40960）。
 */
async function save(): Promise<void> {
  const original = detail.value
  if (!original) {
    return
  }
  if (campaignLocked.value) {
    ElMessage.warning(CAMPAIGN_LOCK_HINT)
    return
  }
  const patch: {
    portraitUrl?: string
    portraitLowUrl?: string
    portraitDeadUrl?: string
    background?: string
  } = {}
  const cleared: string[] = []

  const portraitUrl = form.portraitUrl.trim()
  if (portraitUrl !== customPortraitOf(original)) {
    patch.portraitUrl = portraitUrl
  }
  // （D165 / 契约 §135）残血 / 死亡立绘同一条「空串 = 清空回默认」。
  const portraitLowUrl = form.portraitLowUrl.trim()
  if (portraitLowUrl !== customLowPortraitOf(original)) {
    patch.portraitLowUrl = portraitLowUrl
  }
  const portraitDeadUrl = form.portraitDeadUrl.trim()
  if (portraitDeadUrl !== customDeadPortraitOf(original)) {
    patch.portraitDeadUrl = portraitDeadUrl
  }
  const background = form.background.trim()
  if (background !== (original.background ?? '')) {
    if (background === '') {
      cleared.push('角色介绍')
    } else {
      patch.background = background
    }
  }

  if (cleared.length > 0) {
    ElMessage.warning('后端「只改非空项」：' + cleared.join('、') + ' 的清空不会保存')
  }
  if (Object.keys(patch).length === 0) {
    if (cleared.length === 0) {
      ElMessage.info('没有需要保存的改动')
    }
    return
  }

  saving.value = true
  try {
    await characterApi.update(original.characterId, patch)
    ElMessage.success('已保存')
    await load()
    reloadEffectiveAttrs()
    void equippedRef.value?.reload()
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    saving.value = false
  }
}

async function setStatus(next: 'enable' | 'disable'): Promise<void> {
  if (!detail.value) {
    return
  }
  acting.value = true
  try {
    if (next === 'enable') {
      await characterApi.enable(detail.value.characterId)
    } else {
      await characterApi.disable(detail.value.characterId)
    }
    ElMessage.success(next === 'enable' ? '已启用' : '已停用')
    await load()
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    acting.value = false
  }
}

// ---- 转让（§14.5：接收方必须是玩家账号；选人走远程搜索，keyword ≥ 2 字、最多 20 条）----
const transferVisible = ref(false)
const transferToUserId = ref('')
const playerOptions = ref<PlayerBriefView[]>([])
const playerSearching = ref(false)
const playerSearchHint = ref('')

function playerLabel(p: PlayerBriefView): string {
  return (p.nickname ?? p.loginName) + '（' + p.loginName + '）'
}

async function searchPlayers(keyword: string): Promise<void> {
  const kw = keyword.trim()
  if (kw.length < 2) {
    playerOptions.value = []
    playerSearchHint.value = '输入至少 2 个字（登录名或昵称）才能搜索玩家'
    return
  }
  playerSearching.value = true
  playerSearchHint.value = ''
  try {
    playerOptions.value = (await playerApi.search(kw)) ?? []
    if (playerOptions.value.length === 0) {
      playerSearchHint.value = '没有匹配的玩家账号'
    }
  } catch (e) {
    playerOptions.value = []
    playerSearchHint.value = errText(e)
  } finally {
    playerSearching.value = false
  }
}

function openTransfer(): void {
  transferToUserId.value = ''
  playerOptions.value = []
  playerSearchHint.value = '输入至少 2 个字（登录名或昵称）才能搜索玩家'
  transferVisible.value = true
}

async function doTransfer(): Promise<void> {
  if (!detail.value) {
    return
  }
  const target = transferToUserId.value
  if (!target) {
    ElMessage.warning('请先搜索并选中接收方玩家')
    return
  }
  const picked = playerOptions.value.find((p) => p.userId === target)
  const who = picked ? playerLabel(picked) : target
  try {
    await ElMessageBox.confirm(
      '确认把「' + detail.value.characterName + '」转让给 ' + who + '？转让后这张卡不再属于你，你也看不到它了。' +
        '（接收方必须是玩家账号，且不能是你自己）',
      '转让角色卡',
      { type: 'warning', confirmButtonText: '确认转让', cancelButtonText: '取消' }
    )
  } catch {
    return // 用户取消：ElMessageBox 用 reject 表示取消，不是错误
  }
  acting.value = true
  try {
    await characterApi.transfer(detail.value.characterId, target)
    ElMessage.success('已转让，这张卡不再属于你')
    transferVisible.value = false
    router.push('/my-characters')
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    acting.value = false
  }
}

onMounted(() => {
  void dict.load()
  void load()
  void loadDefinitions()
})
</script>

<template>
  <div class="page" data-testid="my-card-detail-page">
    <el-card>
      <template #header>
        <div class="head">
          <span>玩家角色卡详情</span>
          <div class="head-actions">
            <el-button @click="router.push('/my-characters')">返回列表</el-button>
            <el-button :loading="loading" @click="refreshAll">刷新</el-button>
            <!--
              玩家卡与 NPC 卡同一套入口（批次 104 / 契约 §96）：右上角「持有物品」「天赋 / 技能」。
              D122 / §91.9：战役中的卡在战役外不能调整，但**仍可打开这两个弹窗只读查阅**
              （弹窗内传 readonly=campaignLocked，只展示、不渲染写入口；服务端 40960 仍兜底）。
            -->
            <el-button
              type="primary"
              :title="campaignLocked ? '战役中只读查阅（不能调整）' : ''"
              data-testid="my-card-detail-items"
              @click="itemsVisible = true"
            >
              持有物品
            </el-button>
            <el-button
              type="primary"
              :title="campaignLocked ? '战役中只读查阅（不能调整）' : ''"
              data-testid="my-card-detail-abilities"
              @click="abilitiesVisible = true"
            >
              天赋 / 技能
            </el-button>
          </div>
        </div>
      </template>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />
      <el-empty v-else-if="!detail && !loading" description="没有读到角色卡（可能不存在或不是你的）" />

      <template v-else-if="detail">
        <!-- 战役锁提示（D122 / §91.9）：与列表页「战役中」标签同一口径 -->
        <el-alert
          v-if="campaignLocked"
          type="warning"
          :closable="false"
          class="alert"
          data-testid="my-card-detail-campaign-locked"
          :title="CAMPAIGN_LOCK_HINT"
        />

        <!-- 立绘大图（批次 63 · 契约 §6.2）：portraitUrl 是生效值，直接画 -->
        <div class="portrait-head" data-testid="my-card-detail-portrait-wrap">
          <el-image
            :src="detail.portraitUrl"
            :preview-src-list="[detail.portraitUrl]"
            :preview-teleported="true"
            fit="cover"
            class="portrait-large"
            data-testid="my-card-detail-portrait"
          />
          <el-tag
            v-if="detail.portraitIsDefault"
            size="small"
            type="info"
            effect="plain"
            data-testid="my-card-detail-portrait-default"
          >
            默认立绘
          </el-tag>
        </div>

        <!-- 身份类只读区（与 NPC 详情同款两列描述列表） -->
        <el-descriptions :column="2" border class="meta">
          <el-descriptions-item label="角色名">
            <span data-testid="my-card-detail-name">{{ detail.characterName }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="角色卡ID">{{ detail.characterId }}</el-descriptions-item>
          <el-descriptions-item label="归属方(userId)">
            <CopyableIdText :value="detail.userId" testid="my-card-detail-user-id" name="用户ID" />
          </el-descriptions-item>
          <el-descriptions-item label="类别">{{ dict.label('CHARACTER_KIND', detail.characterKind) }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag size="small" :style="dictTagStyle('CHARACTER_STATUS', detail.status)">
              {{ dict.label('CHARACTER_STATUS', detail.status) }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="性别">{{ dict.label('GENDER', detail.gender) || '—' }}</el-descriptions-item>
          <el-descriptions-item label="种族">
            <span data-testid="my-card-detail-race">{{ raceNameOf(detail.raceId) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="职业">
            <span data-testid="my-card-detail-profession">{{ professionNameOf(detail.professionId) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="创建时间">{{ fmt(detail.createdAt) }}</el-descriptions-item>
          <el-descriptions-item label="更新时间">{{ fmt(detail.updatedAt) }}</el-descriptions-item>
        </el-descriptions>

        <!--
          数值只读区（与 NPC 详情同款）：等级 / 经验进度 / 五维有效值 / 属性上限。
          :key 跟着 professionVisible 走——ElDescriptions 对「两个 v-if 子项从无到有」不会重排表格
          （批次 100 实测），换实例才能让历史卡（带职业）的职业轨两行正确出现。
        -->
        <el-descriptions
          :key="professionVisible ? 'numbers-with-profession' : 'numbers-without-profession'"
          :column="4"
          border
          class="meta"
          data-testid="my-card-numbers"
        >
          <el-descriptions-item label="等级">
            <span data-testid="my-card-detail-level">{{ numText(detail.level) }}</span>
          </el-descriptions-item>
          <!-- 批次 148（契约 §140.1 / 业务规则 §84 R1）：只读展示，没有编辑控件。 -->
          <el-descriptions-item label="视野距离">
            <span data-testid="my-card-detail-vision-range">{{ detail?.visionRange ?? 5 }}</span>
            <el-text size="small" type="info">（不可修改）</el-text>
          </el-descriptions-item>
          <el-descriptions-item v-if="professionVisible" label="职业等级">
            <span data-testid="my-card-detail-profession-level">{{ numText(detail.professionLevel) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="经验（当前 / 到下一级还需）">
            <span data-testid="my-card-detail-exp">{{ expProgressText(detail) }}</span>
          </el-descriptions-item>
          <el-descriptions-item v-if="professionVisible" label="职业经验（当前 / 到下一级还需）">
            <span data-testid="my-card-detail-profession-exp">{{ numText(detail?.professionExp) }}</span>
          </el-descriptions-item>
          <!-- 批次 98（2026-11-13 用户口径）：五维直接显示有效值「有效（基础+加成）」= 4（3+1） -->
          <el-descriptions-item label="力量（有效）">
            <span data-testid="my-card-detail-strength">{{ attrText('strength') }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="体质（有效）">
            <span data-testid="my-card-detail-constitution">{{ attrText('constitution') }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="精神（有效）">
            <span data-testid="my-card-detail-spirit">{{ attrText('spirit') }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="敏捷（有效）">
            <span data-testid="my-card-detail-agility">{{ attrText('agility') }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="魅力（有效）">
            <span data-testid="my-card-detail-charm">{{ attrText('charm') }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="属性上限（等级×10）">
            <span data-testid="my-card-detail-attr-cap">{{ numText(detail.attrCap) }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <!-- 六个上限区块（与 NPC 详情同款，标签带「?」悬浮说明计算规则） -->
        <el-descriptions :column="3" border class="meta cap-block" data-testid="my-card-resource-points">
          <el-descriptions-item v-for="cap in capRules" :key="cap.key" :label-class-name="'cap-label'">
            <template #label>
              <span class="cap-label-text">{{ cap.label }}</span>
              <el-tooltip placement="top" :show-after="120" effect="dark" popper-class="cap-rule-tip">
                <template #content>
                  <div class="cap-rule-body">
                    <div v-for="(line, i) in cap.ruleLines" :key="i" class="cap-rule-line">{{ line }}</div>
                  </div>
                </template>
                <span
                  class="cap-help"
                  :data-testid="capHelpTestid(cap.key)"
                  :aria-label="cap.label + '计算规则'"
                  tabindex="0"
                >?</span>
              </el-tooltip>
            </template>
            <span :data-testid="cap.testid">{{ numText(cap.value) }}</span>
          </el-descriptions-item>
        </el-descriptions>
        <el-text size="small" type="info" class="action-point-note" data-testid="my-card-attr-effective-note">
          五项属性显示有效值：4（3+1） = 有效（基础 + 加成）；加成来源见下方「属性来源」，上限见「属性上限（等级×10）」。
        </el-text>

        <!--
          批次 106（契约 §98.1 / §98.3）：**升级与属性点**区块。
          - 战役外也能点「升级」（用户当轮拍板 q1 = B）；两个动作与战役桌面**同一份实现**；
          - UI 与规则来自 components/character/CharacterGrowthBlock.vue（与状态页共用，禁止两份规则）；
          - 战役中（campaignLocked）：两个动作禁用 + 提示去战役桌面「状态」页（服务端 40960 兜底）；
          - 成功后用回执**就地**刷新本页数值（不整页 reload），再让有效属性 / 六槽各自重读。
        -->
        <CharacterGrowthBlock
          ref="growthRef"
          mode="player"
          :attrs="growthAttrs"
          :attr-point="growthAttrPoint"
          :attr-cap="growthAttrCap"
          :level-up-enabled="growthLevelUpEnabled"
          :locked="campaignLocked"
          :busy="growthActing"
          :error="growthError"
          @level-up="doLevelUp"
          @allocate="doAllocateAttrs"
        />

        <!-- 已装备六槽（批次 101 / 契约 §93.3；批次 104 起玩家详情同样展示） -->
        <div class="equipped-block" data-testid="my-card-equipped-block">
          <EquippedSlotsPanel
            ref="equippedRef"
            :character-id="detail.characterId"
            :character-name="detail.characterName ?? ''"
            panel-testid="my-card-equipped-panel"
            slot-testid-prefix="my-card-equipped-slot-"
            item-testid="my-card-equipped-item"
            refresh-testid="my-card-equipped-refresh"
          />
          <el-text size="small" type="info" class="action-point-note" data-testid="my-card-equipped-note">
            图标为物品的生效图标（没有自定义图标时由服务端按物品类型给默认图）；点物品名可看只读详情。
            装备 / 卸下请用右上角「持有物品」——本区只展示，不在页面上直接改（避免出现第二套写入口）。
          </el-text>
        </div>

        <!-- 有效属性（§40.3 / §40.6）：基础五项 + 天赋 + 已装配被动技能 + 已装备物品，下面「属性来源」逐条列 -->
        <div class="effective-block" data-testid="my-card-effective-attrs">
          <CharacterEffectiveAttrs
            ref="effectiveAttrsRef"
            :character-id="detail.characterId"
            hide-table
            @loaded="effectiveView = $event"
          />
        </div>

        <el-text size="small" type="info" class="action-point-note" data-testid="my-card-numbers-readonly-note">
          上面是当前生效数值（只读）：空值一律按 0 显示；生命 / 精神 / 体力 / 心灵点 / 职业点 / 行动点上限都由服务端按规则推导，
          本页只展示、不在前端另算。玩家卡的**职业固定「无职业」**（§80.1）；**升级与加点**在下方
          「升级与属性点」区块（契约 §98.1：不在战役中可直接做，战役中请去战役桌面「状态」页）。
        </el-text>

        <el-divider content-position="left">编辑角色信息</el-divider>
        <el-alert
          v-if="defsErrorText"
          type="warning"
          :closable="false"
          class="alert"
          data-testid="my-card-detail-defs-error"
          :title="defsErrorText"
        />

        <!-- 批次 105（契约 §97）：角色名 / 性别 / 种族创建后不可编辑；这里只有立绘与角色介绍可改 -->
        <el-text size="small" type="info" class="action-point-note" data-testid="my-card-identity-locked">
          角色名 / 性别 / 种族在创建后<b>不可修改</b>；职业固定「无职业」、等级只由游戏内经验成长改变。
          下方只可编辑<b>立绘</b>与<b>角色介绍</b>（战役中两者都禁用）。
        </el-text>
        <el-form label-width="96px" class="form">
          <el-form-item label="正常立绘">
            <ImageUploadField
              v-model:custom-value="customPortrait"
              :default-url="defaultPortraitUrl"
              label="角色立绘（正常状态）"
              aspect="portrait"
              :disabled="saving || campaignLocked"
              scope="my-card-detail-portrait-upload"
            />
            <el-text v-if="campaignLocked" size="small" type="warning" class="tip">
              战役中：立绘不能在战役外更换（{{ CAMPAIGN_LOCK_HINT }}）
            </el-text>
          </el-form-item>
          <!-- （D165 / 契约 §135）残血 / 死亡立绘：空串 = 清空回该状态的默认图。 -->
          <el-form-item label="残血立绘">
            <ImageUploadField
              v-model:custom-value="customLowPortrait"
              :default-url="defaultLowPortraitUrl"
              label="角色立绘（残血状态）"
              aspect="portrait"
              :disabled="saving || campaignLocked"
              scope="my-card-detail-portrait-low-upload"
            />
            <el-text size="small" type="info" class="tip">生命值低于上限 20% 时展示。</el-text>
          </el-form-item>
          <el-form-item label="死亡立绘">
            <ImageUploadField
              v-model:custom-value="customDeadPortrait"
              :default-url="defaultDeadPortraitUrl"
              label="角色立绘（死亡状态）"
              aspect="portrait"
              :disabled="saving || campaignLocked"
              scope="my-card-detail-portrait-dead-upload"
            />
            <el-text size="small" type="info" class="tip">生命值归零时展示。</el-text>
          </el-form-item>
          <el-form-item label="角色介绍">
            <el-input
              v-model="form.background"
              type="textarea"
              :rows="4"
              maxlength="2000"
              show-word-limit
              :disabled="campaignLocked"
              data-testid="my-card-detail-background-input"
            />
            <el-text v-if="campaignLocked" size="small" type="warning" class="tip" data-testid="my-card-background-locked">
              战役中：角色介绍不能在战役外修改（{{ CAMPAIGN_LOCK_HINT }}）
            </el-text>
          </el-form-item>
          <el-form-item>
            <el-button
              type="primary"
              :loading="saving"
              :disabled="campaignLocked"
              data-testid="my-card-detail-save"
              @click="save"
            >
              保存角色信息
            </el-button>
            <el-text size="small" type="info" class="tip">
              只提交改动过的立绘 / 角色介绍（后端「只改非空项」）
            </el-text>
          </el-form-item>
        </el-form>

        <el-divider />

        <div class="actions">
          <el-button v-if="isActive" :loading="acting" data-testid="my-card-detail-disable" @click="setStatus('disable')">
            停用
          </el-button>
          <el-button
            v-else
            type="success"
            :loading="acting"
            data-testid="my-card-detail-enable"
            @click="setStatus('enable')"
          >
            启用
          </el-button>
          <el-button type="warning" data-testid="my-card-detail-transfer" @click="openTransfer">转让</el-button>
        </div>
      </template>
    </el-card>

    <!-- 持有物品（与 NPC 详情同一个面板；玩家卡 = 「从仓库取出」、卸下 / 移除回仓库，§31.5） -->
    <el-dialog
      v-model="itemsVisible"
      :title="'持有物品：' + (detail?.characterName ?? '')"
      width="1100px"
      top="6vh"
      destroy-on-close
      data-testid="player-items-dialog"
    >
      <div data-testid="player-items-panel">
        <CharacterItemsPanel
          v-if="itemsVisible && detail"
          :character-id="detail.characterId"
          character-kind="PLAYER"
          :character-name="detail.characterName ?? ''"
          :readonly="campaignLocked"
          @changed="onItemsChanged"
        />
      </div>
    </el-dialog>

    <!-- 天赋 / 技能（与 NPC 详情同一个面板；玩家卡没有授予控件，走商城购买后授予） -->
    <el-dialog
      v-model="abilitiesVisible"
      :title="'天赋 / 技能：' + (detail?.characterName ?? '')"
      width="1080px"
      top="6vh"
      destroy-on-close
      data-testid="player-abilities-dialog"
      @closed="reloadEffectiveAttrs"
    >
      <div data-testid="player-abilities-panel">
        <CharacterAbilitiesPanel
          v-if="abilitiesVisible && detail"
          :character-id="detail.characterId"
          :character-name="detail.characterName ?? ''"
          character-kind="PLAYER"
          :readonly="campaignLocked"
          @changed="reloadEffectiveAttrs"
        />
      </div>
    </el-dialog>

    <!-- 转让（§14.5：接收方必须是玩家账号；选人远程搜索 keyword ≥ 2 字） -->
    <el-dialog v-model="transferVisible" title="转让角色卡" width="580px">
      <el-alert
        type="warning"
        :closable="false"
        title="转让后这张卡不再属于你，你也看不到它了。接收方必须是玩家账号，且不能是你自己；店家与管理员账号会被拒（40000）。"
        class="alert"
      />
      <el-form label-width="120px">
        <el-form-item label="角色卡">
          <el-text>{{ detail?.characterName }}</el-text>
        </el-form-item>
        <el-form-item label="接收方玩家">
          <el-select
            v-model="transferToUserId"
            filterable
            remote
            clearable
            reserve-keyword
            class="w300"
            placeholder="输入至少 2 个字搜索玩家"
            :remote-method="searchPlayers"
            :loading="playerSearching"
          >
            <el-option v-for="p in playerOptions" :key="p.userId" :label="playerLabel(p)" :value="p.userId">
              <div class="option-cell">
                <span>{{ playerLabel(p) }}</span>
                <CopyableIdText :value="p.userId" testid="my-card-transfer-user-id" name="用户ID" />
              </div>
            </el-option>
          </el-select>
          <CopyableIdText
            v-if="transferToUserId"
            :value="transferToUserId"
            testid="my-card-transfer-selected-user-id"
            name="用户ID"
            class="selected-id"
          />
        </el-form-item>
      </el-form>
      <el-text size="small" type="info">{{ playerSearchHint }}</el-text>
      <template #footer>
        <el-button @click="transferVisible = false">取消</el-button>
        <el-button type="warning" :loading="acting" @click="doTransfer">确认转让</el-button>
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
  gap: 12px;
  flex-wrap: wrap;
}
.head-actions {
  display: inline-flex;
  gap: 8px;
  flex-wrap: wrap;
}
.alert {
  margin-bottom: 12px;
}
.meta {
  margin-bottom: 16px;
}
.action-point-note {
  display: block;
  margin-bottom: 16px;
}
/* 六个上限区块：标签列浅底色 + 「?」圆形图标（与 NPC 详情同款样式） */
.cap-block :deep(.el-descriptions__cell) {
  vertical-align: middle;
}
.cap-block :deep(.cap-label) {
  white-space: nowrap;
  background: var(--el-fill-color-light);
  color: var(--el-text-color-regular);
}
.cap-label-text {
  margin-right: 4px;
}
.cap-help {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 14px;
  height: 14px;
  border: 1px solid var(--el-text-color-placeholder);
  border-radius: 50%;
  color: var(--el-text-color-placeholder);
  font-size: 10px;
  line-height: 1;
  cursor: help;
  user-select: none;
  transition: color 0.15s, border-color 0.15s;
}
.cap-help:hover,
.cap-help:focus {
  color: var(--el-color-primary);
  border-color: var(--el-color-primary);
  outline: none;
}
.portrait-head {
  display: flex;
  align-items: flex-end;
  gap: 10px;
  margin-bottom: 16px;
}
.portrait-large {
  width: 128px;
  height: 128px;
  border: 1px solid var(--el-border-color-light);
  border-radius: 6px;
  background: var(--el-fill-color-light);
}
.effective-block {
  margin-bottom: 16px;
}
.equipped-block {
  margin-bottom: 16px;
}
.form {
  max-width: 720px;
}
.actions {
  display: flex;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
}
.option-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
  line-height: 1.3;
}
.selected-id {
  display: block;
  margin-top: 4px;
}
.w240 {
  width: 240px;
}
.w300 {
  width: 300px;
}
.tip {
  margin-left: 12px;
}
.inline {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
</style>

<!--
  悬浮提示的内容是 teleport 到 body 里的，<style scoped> 选不到它，所以这一块**不加 scoped**。
  类名带 cap-rule- 前缀，与 NPC 详情页同一套样式（不会和页面其它样式撞）。
-->
<style>
.cap-rule-tip {
  max-width: 460px;
  line-height: 1.6;
}
.cap-rule-line + .cap-rule-line {
  margin-top: 4px;
}
</style>
