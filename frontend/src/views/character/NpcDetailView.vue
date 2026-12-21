<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { npcApi, professionApi, raceAttrApi, raceApi, aiApi, personaApi, worldviewApi, assetDefaults } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import CharacterItemsPanel from './CharacterItemsPanel.vue'
import CharacterAbilitiesPanel from '../../components/character/CharacterAbilitiesPanel.vue'
import CharacterEffectiveAttrs from '../../components/character/CharacterEffectiveAttrs.vue'
import EquippedSlotsPanel from '../../components/item/EquippedSlotsPanel.vue'
import { effectiveAttrText } from '../../components/character/effectiveAttrText'
import CopyableIdText from '../../components/common/CopyableIdText.vue'
import ImageUploadField from '../../components/common/ImageUploadField.vue'
import type {
  CharacterShareView,
  EffectiveAttrsView,
  NpcCharacterView,
  PersonaView,
  ProfessionView,
  RaceAttrView,
  RaceView,
  UpdateNpcNumbersPatch
} from '../../api/types'
import { expProgressText, hasProfession, numText, professionExpProgressText } from './progressDisplay'
import {
  NPC_ATTR_KEYS,
  NPC_ATTR_LABELS,
  RACE_ATTR_ZERO,
  quotaOf,
  raceNumbersOf,
  type NpcAttrKey,
  type RaceAttrNumbers
} from './attrRules'

/**
 * NPC 角色卡详情（契约 §5 + **§25.4** 的数值展示 + **§88** 批次 95 的数值编辑）：改身份类字段 /
 * 改数值 / 启用停用 / 转让。
 *
 * 口径直接体现在实现里：
 * 1. **只改非空项**：`PUT` 里没传的字段保持原样，所以这里**只提交真正改动过的字段**；
 *    清空一个原来有值的身份类字段在后端没有口径（传空串会被当成值写进去），所以本页给出明确提示。
 * 2. **数值可编辑**（批次 95 / 契约 §88.1 / §88.3 / 业务规则 §40）：等级 / 职业等级 / 五项属性
 *    在「编辑数值」区改，保存走同一个 `PUT`；保存后服务端按新属性重算三项上限并回满当前值。
 *    属性点额度 = `10 + 5 × max(0, 等级 − 1)`，属性上限 = `等级 × 10`，每项 ≥ 种族值。
 *    **批次 96 / 契约 §89 / 业务规则 §41**：生命 / 精神上限改为按公式落列（体质/精神 ×10 + 等级 +
 *    floor(职业等级/2) + 种族族值 + 常驻修正），值会变大；本页**只展示接口返回值、不在前端算公式**。
 * 3. **空值一律按 0**（契约 §88.2）：数值展示与逻辑都把 `null` 当 0 显示（`num()`），
 *    不再显示「—」；唯一例外是行动点的「NULL 按上限读」满值语义。
 *
 * （批次 98，2026-11-13 用户口径）：只读区的展示形状改了三条——
 * ① **五项属性直接显示有效值**，格式「有效（基础+加成）」= `4（3+1）`，数据取
 *    `GET /api/characters/{id}/effective-attrs`（经 `CharacterEffectiveAttrs` 的 `@loaded` 回传，本页不另发请求）；
 *    同时**删掉**了与它重复的「基础 / 加成 / 有效」三列表格，「属性来源」明细保留。
 * ② **生命 / 精神 / 体力 / 行动 / 心灵点只显示上限**（当前值不在详情页出现）。
 * ③ **职业点也只显示上限**（2026-11-14 用户后续口径；批次 121 起上限 =
 *    `floor(max(0, 职业等级) / 10) + 1`（下限 1），业务规则 §4.2 / Q-09，天赋 / 物品修正当前恒 0；
 *    后端 `maxProfessionPoint`，前端不算公式）。
 * ④ **持有物品从页面最下面的内嵌列表改成右上角「持有物品」按钮 + 弹窗**（2026-11-14 用户口径；
 *    弹窗内仍是同一个 `CharacterItemsPanel`，testid 不变）。
 * 4. **转让后就不是我的卡了**：读接口对非卡主返回 40406，所以转让成功后回列表页。
 * 5. **种族 / 职业显示名称、改卡用启用项下拉**（§27.6）：上面只读区显示名称
 *    （拿不到名称回退 ID），下面的表单从手填 ID 改成下拉（选项显示名称、值用 ID）；
 *    定义列表加载失败时降级为手填，**不挡改卡**。
 * 6. **「无职业」显示与选项**（批次 83 · §80.1 / §36 R1 / R4）：只读区 `professionId` 为空时显示「无职业」；
 *    改卡职业下拉多一个值为空串的「无职业」选项（NPC **不受玩家卡锁职业的限制**，职业仍可改）。
 *    数值编辑区里无职业时职业等级显示 0 且不可编辑（§88.3 第 1 条）。
 *
 * （批次 100，2026-11-15 用户口径）：**职业与职业等级收进同一个编辑区，一次保存**——
 * ① 职业下拉从「身份类字段」区移到「编辑数值」区，与职业等级相邻（同一个 `PUT` 提交，
 *    `professionId` + `professionLevel` 一次写完；服务端 `applyNumericEdit` 已按**本次请求**的职业判）；
 * ② 「无职业」现在**真的保存**（空串 = 清空职业，后端把 `profession_level` 一并置 NULL），
 *    不再走身份类字段「清空不保存」的老口径；
 * ③ 职业等级是否可编辑按**表单里当前选的职业**判（不是库里已保存的），所以「改成有职业」当场就能填等级；
 * ④ 六个上限（心灵点 / 职业点 / 生命 / 精神 / 体力 / 行动点）合并成**同一个区块**，每个标签带「?」
 *    悬浮说明计算规则（公式文案与后端唯一实现逐项对应，前端不参与计算）。
 *
 * （契约 §43 / D61）：新增**复制授权**区。
 * - 「复制我的 NPC」= 卡主自复制：**不占授权、不消耗次数**；副本 = 全卡复制（数值 / 持有物品 / 天赋 / 技能），
 *   名称固定加 `（副本）`（§43.4.4）。
 * - 授权是**一次性同组授权**：被授权者复制成功 → 该行置 `USED` 并落 `usedAt`；用掉后可**再次授权**
 *   （同一「卡 + 店家」只有一行，复用并置回 `ACTIVE`、清空 `usedAt`）。
 * - 玩家角色卡不可复制 → `40000`；无有效授权 → `40307`；授权记录不属于本卡 → `40427`。
 *
 * （契约 §45.3 / §45.4 / D65 / D66）：数值区补**成长展示**——
 * 经验改成「当前 / 到下一级还需 X」（用只读派生字段 `expToNextLevel`），五项属性当时显示「当前值 / 上限 `attrCap`」
 * （批次 98 起改为有效值 `4（3+1）`，上限只在「属性上限（等级×10）」格出现，见上）；
 * **无职业不渲染职业行**（`professionId` 为空时后端职业轨字段无意义）。
 */
const props = defineProps<{ characterId: string }>()

const router = useRouter()

const detail = ref<NpcCharacterView | null>(null)
const loading = ref(false)
const saving = ref(false)
const acting = ref(false)
const errorText = ref('')
/** （§45.4）：只读区「职业等级 / 职业经验」两行按**已保存的**职业决定是否渲染。 */
const professionVisible = computed(() => hasProfession(detail.value))
const toUserId = ref('')

// ---- 复制授权（§43 / D61）----
const shares = ref<CharacterShareView[]>([])
const sharesLoading = ref(false)
/** 授权区单独的错误位：40000 / 40302 / 40427 / 40307 都落这里（不整页报错）。 */
const sharesError = ref('')
const shareToUserId = ref('')
const shareActing = ref(false)
const copyActing = ref(false)
/** 「复制我的 NPC」单独的错误位（玩家卡不可复制 40000 等）。 */
const copyError = ref('')

// ---------- 人格绑定（· 契约 §46.4 第 13 行 / D28）----------
//
// 口径：AI 托管只对**已绑定人格**的 NPC 发起决策（`personaId` 为空 → 40000）；
// 人格 ID 由外部 AI 中心维护，项目只存一个字符串，**空串 = 解绑**。
// 权限：NPC 卡主 / 同组店家 / 管理员；玩家卡一律 40000。本页是店家页，所以总能读。
const personaLoading = ref(false)
const personaSaving = ref(false)
const personaError = ref('')
const personaHint = ref('')
const personaValue = ref('')
/** 服务端当前真正落库的人格 ID（`''` = 未绑定）；用来显示「已绑定 / 未绑定」。 */
const personaBound = ref('')
/** 可绑定的有效本地人格：启用、已同步到 AI 中心，且所属世界观已同步。 */
const personaOptions = ref<PersonaView[]>([])
const personaBoundLabel = computed(
  () => personaOptions.value.find((p) => p.personaId === personaBound.value)?.personaName ?? personaBound.value
)
const personaBoundInvalid = computed(
  () => !!personaBound.value && !personaOptions.value.some((p) => p.personaId === personaBound.value)
)

/** 后端 message 已经是人话，这里只补「这一码该怎么办」（契约 §43.5）。 */
function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '目标不合法：授权 / 转让对象必须是**同组店家**（不能是自己 / 管理员 / 玩家 / 别组店家）；玩家角色卡不可复制'
    case 40300:
      return '需要店家（或管理员）账号才能管理 NPC 角色卡'
    case 40302:
      return '只有这张 NPC 的卡主能授权 / 撤回 / 查看授权列表'
    case 40307:
      return '没有这个 NPC 的复制授权：可能还没授权、授权已使用、或已撤回'
    case 40406:
      return '角色卡不存在，或对你不可见（别人的卡）'
    case 40427:
      return '授权记录不存在，或不属于这张 NPC（可能已被撤回）'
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

/**
 * 天赋 / 技能面板（§37.6 / D44-b）：卡主 = 店家（NPC 卡），弹窗里挂
 * `CharacterAbilitiesPanel`（与玩家侧「我的角色卡」共用同一个组件）。
 * 关闭即卸载（`v-if`）→ 再次打开重新拉取，不展示陈旧行。
 */
const abilitiesVisible = ref(false)

/**
 * 持有物品弹窗（2026-11-14 用户口径）：原来 `CharacterItemsPanel` 内嵌在页面最下面，
 * 现在改成右上角「持有物品」按钮打开的弹窗。关闭即卸载（`v-if`）→ 再次打开重新拉取。
 */
const itemsVisible = ref(false)

/**
 * 已装备六槽（批次 101 / 契约 §93.3，2026-11-16 用户口径：「这个页面需要有位置展示角色已装备上的
 * 【装备】，要显示图标，要能查看装备的详情」）。
 *
 * 三个要求分别落在：① **有位置** = 页面上固定一块六槽区（空槽也占位，不是「没装备就整块消失」）；
 * ② **显示图标** = 图标取**服务端生效值**（持有行 `iconUrl`，§93.2），前端不拼文件名；
 * ③ **能看详情** = 点槽位里的物品打开只读详情抽屉（`ItemDetailDrawer`，与战役桌面同一个组件）。
 *
 * 数据与物品弹窗**同一个端点**（`GET /api/characters/{id}/items`），本页不新增接口、不算汇总。
 * 只读：装备 / 卸下仍在「持有物品」弹窗里操作；那边成功后本区跟着重读（见 `onItemsChanged`）。
 */
const equippedRef = ref<InstanceType<typeof EquippedSlotsPanel> | null>(null)

/**
 * 物品面板里发生写动作后：重拉有效属性（§40.6），并**同步重读六槽**——
 * 否则在弹窗里装上 / 卸下一件，关掉弹窗后页面上那块「已装备」还是旧内容（看起来像没生效）。
 */
function onItemsChanged(): void {
  reloadEffectiveAttrs()
  void equippedRef.value?.reload()
}

/**
 * 有效属性区（§40.3 / §40.6）：基础五项 + 天赋（生效行）+ 已装配被动技能 + 已装备物品。
 *
 * 授予 / 禁用天赋、装配 / 拆下技能、装备 / 卸下物品都会改变它，所以两个面板成功后都调
 * {@link reloadEffectiveAttrs} 重新拉取（面板只发 `changed`，不自己算有效属性——两处算就是两个真源）。
 */
const effectiveAttrsRef = ref<InstanceType<typeof CharacterEffectiveAttrs> | null>(null)

/**
 * 有效属性数据（批次 98，2026-11-13 用户口径）：五维格直接显示「有效值（基础+加成）」，
 * 例如 `4（3+1）`。数据由下方 {@link CharacterEffectiveAttrs} 拉取后经 `@loaded` 回传，
 * 本页**不再自己请求同一端点**（两个请求早晚不一致），也不自己求和（两处算就是两个真源）。
 */
const effectiveView = ref<EffectiveAttrsView | null>(null)

/** 五维格文案：`4（3+1）`（没拉到有效属性时退化成「基础（基础+0）」）。 */
function attrText(key: 'strength' | 'constitution' | 'spirit' | 'agility' | 'charm'): string {
  return effectiveAttrText(effectiveView.value, key, detail.value?.[key])
}

function reloadEffectiveAttrs(): void {
  void effectiveAttrsRef.value?.reload()
}

/**
 * 六个上限的展示项（批次 100，2026-11-15 用户要求 2 / 3）。
 *
 * 顺序按用户口径：心灵点 / 职业点 / 生命 / 精神 / 体力 / 行动点——三列布局正好两行。
 * 每项的 `ruleLines` 是**标签右侧「?」悬浮时显示的计算规则**：文案逐条对应后端唯一实现，
 * 前端只负责说明、不参与计算（`value` 直接取接口字段）。
 *
 * 公式出处（改公式必须同步改这里，否则悬浮说明会与实现分叉）：
 * - 心灵点：`CharacterCapService#mindCapOf`（契约 §89.3 / 业务规则 §41 R3）；
 * - 职业点：`CharacterCapService#professionCapOf`（业务规则 §4.2 / Q-09）；
 * - 生命 / 精神：`CharacterCapService#capsOf`（契约 §89.1 / 业务规则 §41 R1）；
 * - 体力：`CharacterStaminaStore#capOf`（契约 §60.1 第 2 条 / 业务规则 §21.2）；
 * - 行动点：`CharacterProgressService#actionPointCapOf`（契约 §83.2 / 业务规则 §39）。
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
    testid: 'npc-mind-point',
    value: detail.value?.maxMindPoint,
    ruleLines: [
      '心灵点上限 = floor(max(0, 等级) / 10)（按十取整；等级空 / 负按 0）',
      '例：等级 9 → 0；等级 17 → 1；等级 20 → 2。0 就是 0，不是「无上限」。'
    ]
  },
  {
    key: 'profession',
    label: '职业点上限',
    testid: 'npc-profession-point',
    value: detail.value?.maxProfessionPoint,
    ruleLines: [
      '职业点上限 = floor(max(0, 职业等级) / 10) + 1 + 天赋修正 + 物品修正（两项修正当前恒 0，下限 1）',
      '例：职业等级 1 → 1；9 → 1；10 → 2；20 → 3。职业等级空 / 负按 0 读（即上限 1）。每战役回合推进时回满，也允许店家手动发放。'
    ]
  },
  {
    key: 'health',
    label: '生命上限',
    testid: 'npc-health',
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
    testid: 'npc-spirit',
    value: detail.value?.maxSpiritPoint,
    ruleLines: [
      '精神上限 = 精神 × 10 + 等级 + floor(职业等级 / 2) + 种族精神族值 + 精神常驻修正',
      '「常驻修正」= 天赋 + 已装配被动技能 + 已装备物品（不含临时状态）',
      '等级 / 职业等级为空按 0；无职业时职业等级项按 0'
    ]
  },
  {
    key: 'stamina',
    label: '体力上限',
    testid: 'npc-stamina',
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
    testid: 'npc-detail-action-point',
    value: detail.value?.actionPointCap,
    ruleLines: [
      '行动点上限 = floor(等级 / 10) + floor(职业等级 / 10) + 1（向下取整，结果恒 ≥ 1）',
      '等级 / 职业等级为空按 0；无职业时职业等级项按 0。每战役回合推进时回满。'
    ]
  }
])

/** 页面「刷新」：角色卡本体、有效属性与已装备六槽一起重读（三块同源，不能各刷各的）。 */
async function refreshAll(): Promise<void> {
  await load()
  reloadEffectiveAttrs()
  void equippedRef.value?.reload()
}

const form = reactive({
  characterName: '',
  gender: '',
  raceId: '',
  /**
   * 职业（批次 100 起**在「编辑数值」区**，与职业等级同一个保存按钮）。
   *
   * 空串 = 「无职业」，而且这一项**真的会保存**（空串 = 清空职业；与身份类字段
   * 「清空不保存」的老口径不同，用户 2026-11-15 明确要求职业可调整）。
   */
  professionId: '',
  /**
   * **自定义**立绘 URL（契约 §4.2 / §4.3），空串 = 用默认立绘。
   *
   * 注意它**不是** `detail.portraitUrl`：那个是**生效值**（后端补好默认图，永不为空）。
   * 把生效值塞进表单会让"用户从没传过立绘"变成"用户传了默认图地址"，
   * 保存一次就把它固化成自定义值——以后换默认图，这张卡不会跟着变（违反 §4.3）。
   * 所以回填用 {@link customPortraitOf}。
   */
  portraitUrl: '',
  /** （D165 / 契约 §135）残血 / 死亡立绘的自定义值（空串 = 用该状态的默认图）。 */
  portraitLowUrl: '',
  portraitDeadUrl: '',
  background: ''
})

/**
 * （批次 100）**表单里当前选的**职业是否非空：决定「职业等级」能不能填。
 *
 * 为什么不用 {@link professionVisible}（它看的是**库里已保存**的职业）：那会让
 * 「从无职业改成有职业」时等级框仍是禁用的，用户必须先存一次职业、再存一次等级——
 * 两步都不报错，但看起来像「改了职业还是填不进去」。职业与职业等级本来同一次 `PUT` 提交，
 * 而服务端就按**本次请求**的职业判（`CharacterService#applyNumericEdit` 的
 * `effectiveProfessionId`），所以这里按表单值判，与口径一致。
 */
const formHasProfession = computed(() => form.professionId.trim() !== '')

/**
 * 从视图取**自定义**立绘：`portraitIsDefault = true` → 空串（用户没填）；
 * 否则就是用户填的那个地址。这是表单回填的唯一读法。
 */
function customPortraitOf(c: NpcCharacterView): string {
  return c.portraitIsDefault ? '' : (c.portraitUrl ?? '')
}

/** （D165 / 契约 §135）残血 / 死亡立绘的「自定义值」读法，与正常立绘同一口径。 */
function customLowPortraitOf(c: NpcCharacterView): string {
  return c.portraitLowIsDefault ? '' : (c.portraitLowUrl ?? '')
}

function customDeadPortraitOf(c: NpcCharacterView): string {
  return c.portraitDeadIsDefault ? '' : (c.portraitDeadUrl ?? '')
}

/** 立绘控件的默认图：这张卡**当前生效**的那张（后端已按种族 × 性别选好）。 */
const defaultPortraitUrl = computed(() => detail.value?.portraitUrl ?? assetDefaults.portraitGeneric)
const defaultLowPortraitUrl = computed(() => detail.value?.portraitLowUrl ?? assetDefaults.portraitLow)
const defaultDeadPortraitUrl = computed(() => detail.value?.portraitDeadUrl ?? assetDefaults.portraitDead)

/** 立绘控件的当前值（`v-model:custom-value` 双向绑定到表单字段）。 */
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

const genderItems = computed(() => dict.items('GENDER'))
const isActive = computed(() => detail.value?.status === 'ACTIVE')
/**
 * （D164 / 契约 §134）固定物建筑是场景物件：没有 AI 人格、不能复制授权、也不转让。
 * 详情页对这类卡把那几块**整个不渲染**——不摆一个点了必然被拒的按钮。
 */
const isFixedBuilding = computed(() => detail.value?.characterKind === 'FIXED_BUILDING')

/**
 * 种族 / 职业**定义**（· 契约 §27）：本页用来看名称、改卡时换 ID。
 *
 * 两个列表默认只返回**启用项**（§27.1）。加载失败**不挡改卡**：对应项降级成手填 ID
 * （§27.6「加载失败时降级为可手填输入」）；名称显示按「拿不到名称回退 ID」。
 */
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

/** 下拉选项文案：**显示名称，值用 ID**（§27.6）；名称取不到退成 ID。 */
function raceLabel(r: RaceView): string {
  return r.raceName?.trim() || r.raceId
}

function professionLabel(p: ProfessionView): string {
  return p.professionName?.trim() || p.professionId
}

/** 详情显示用：先查名称，**拿不到名称回退 ID**（§27.6）。 */
function raceNameOf(raceId: string | null | undefined): string {
  if (!raceId) {
    return '—'
  }
  const def = raceDefById.value.get(raceId)
  return def ? raceLabel(def) : raceId
}

function professionNameOf(professionId: string | null | undefined): string {
  if (!professionId) {
    // 批次 83（§80.1 / §36 R1）：无职业 = `profession_id` 为空 → 详情显示「无职业」
    return '无职业'
  }
  const def = professionDefById.value.get(professionId)
  return def ? professionLabel(def) : professionId
}

/** 定义列表读不到时的提示（降级为手填，不影响改卡）。 */
const defsErrorText = computed(() => {
  const parts = [raceDefsError.value, professionDefsError.value].filter(Boolean)
  return parts.length > 0 ? `${parts.join('；')}（已降级为手填 ID，不影响改卡）` : ''
})

interface NpcPatch {
  characterName?: string
  gender?: string
  raceId?: string
  portraitUrl?: string
  portraitLowUrl?: string
  portraitDeadUrl?: string
  background?: string
}

/**
 * 「编辑数值」区的提交体（批次 100）：7 个数值字段 + **职业**。
 *
 * 职业与数值共用同一个 `PUT /api/npc-characters/{id}`：服务端先按 §88.1 校验数值 1..8
 * （「无职业不能给职业等级」用的是**本次请求的**职业），全部通过才写库——所以
 * 「改成有职业 + 同时填职业等级」在一个请求里就能成立。
 */
type NpcEditPatch = UpdateNpcNumbersPatch & { professionId?: string }

function fill(c: NpcCharacterView): void {
  form.characterName = c.characterName
  form.gender = c.gender ?? ''
  form.raceId = c.raceId ?? ''
  form.professionId = c.professionId ?? ''
  // （§4.3）：回填的是**自定义**值（默认立绘 → 空串），见 customPortraitOf 的注释
  form.portraitUrl = customPortraitOf(c)
  form.portraitLowUrl = customLowPortraitOf(c)
  form.portraitDeadUrl = customDeadPortraitOf(c)
  form.background = c.background ?? ''
}

// =====================================================================================
// 数值编辑（批次 95 / 契约 §88.1 / §88.3 / 业务规则 §40；批次 100 起并入职业）
//
// - 可改：等级（≥0）+ 职业（含「无职业」）+ 职业等级（表单里选了职业才可改、≥0）
//   + 五项属性；
// - 额度 = 10 + 5 × max(0, 等级 − 1)；已分配 = Σ(属性 − 种族值)；剩余 = 额度 − 已分配（负 → 红字禁用保存）；
// - 前端先镜像服务端校验（错误码同后端 40000 / 40010），服务端仍是唯一权威；
// - 只提交**改动过的**字段：等级 / 职业 / 职业等级各自按是否改动；五项属性「同给同省」——
//   只要有一项变了就整组五项一起提交（只提交一部分必被服务端 40000 拒）。
//
// （批次 100 口径要点）职业是否可填等级按**表单当前选的职业**判（{@link formHasProfession}），
// 不是库里已保存的那个——否则「从无职业改成有职业」当场没法填等级，必须存两次。
// =====================================================================================

/** 数值编辑表单：`null` / `undefined` = 用户清空了输入框（等级空按 0 读，§88.2）。 */
const numberForm = reactive<{
  level: number | null | undefined
  professionLevel: number | null | undefined
  attrs: Record<NpcAttrKey, number | null | undefined>
}>({
  level: 0,
  professionLevel: 0,
  attrs: { strength: 0, constitution: 0, spirit: 0, agility: 0, charm: 0 }
})

/** 回填时的基线（「改动过」的比较对象）；数值一律按 0 读（§88.2）。 */
interface NpcNumbersSnapshot {
  level: number
  professionLevel: number
  /** 基线里的职业（空串 = 无职业）：用来判「职业改过没有」。 */
  professionId: string
  attrs: Record<NpcAttrKey, number>
}

const numbersOriginal = ref<NpcNumbersSnapshot>({
  level: 0,
  professionLevel: 0,
  professionId: '',
  attrs: { strength: 0, constitution: 0, spirit: 0, agility: 0, charm: 0 }
})
const numbersSaving = ref(false)
/** 服务端返回的错误（含错误码）/ 前端预检的详细说明，单独一块，不把整页打成错误。 */
const numbersError = ref('')

// ---- 种族值（契约 §88.3 第 4 条）：`GET /api/race-attrs`，按卡的 raceId 精确匹配；读不到降级 0 ----
const raceAttrs = ref<RaceAttrView[]>([])
const raceAttrsLoading = ref(false)
const raceAttrsError = ref('')

const raceAttrById = computed(() => {
  const m = new Map<string, RaceAttrView>()
  for (const row of raceAttrs.value) {
    m.set(row.raceId, row)
  }
  return m
})

/** 按 `raceId` **精确匹配**（不做模糊匹配）；匹配不到 → `null`。 */
const matchedRaceAttr = computed<RaceAttrView | null>(() => {
  const id = detail.value?.raceId
  return id ? (raceAttrById.value.get(id) ?? null) : null
})

/** 五项种族值：行 / 列为空一律按 0（§25.1 / §88.3 第 4 条）。 */
const raceNumbers = computed<RaceAttrNumbers>(() => {
  const matched = matchedRaceAttr.value
  return matched ? raceNumbersOf(matched) : RACE_ATTR_ZERO
})

/** 种族值说明：把「为什么是 0」讲明白，避免用户以为读到了真值（读不到也不挡编辑）。 */
const raceAttrNote = computed(() => {
  if (raceAttrsLoading.value) {
    return '正在读取种族值……'
  }
  if (raceAttrsError.value) {
    return '种族值没读到：五项按 0 计算（不挡编辑，提交仍以服务端为准）。'
  }
  const id = detail.value?.raceId
  if (!id) {
    return '这张卡没有种族：五项种族值按 0 计算。'
  }
  const matched = matchedRaceAttr.value
  if (!matched) {
    return `种族「${id}」不在种族值表里：五项按 0 计算。`
  }
  const configured = NPC_ATTR_KEYS.some((key) => typeof matched[key] === 'number')
  const tail = configured ? '' : '；该种族还没配种族值，五项按 0 计算'
  return `已匹配种族「${matched.raceName ?? matched.raceId}」（按 raceId 精确匹配）${tail}。`
})

/** 表单里的「等级」生效值（空按 0，§88.2）。 */
const effectiveLevel = computed(() => Math.max(0, numberForm.level ?? 0))

/** 属性上限（表单动态值）= 等级 × 10；等级空按 0。 */
const attrCapForForm = computed(() => effectiveLevel.value * 10)

/**
 * 属性点总额度 = `10 + 5 × max(0, 等级 − 1)`（§88.1 校验 7 / 业务规则 §40 R2）。
 *
 * 批次 97 起公式的唯一实现对在 `attrRules#quotaOf`（与后端 `CharacterService#quotaOf` 同式），
 * 本页只调用、不再自己算一遍——**数值与行为一字不变**（编辑入口额度仍随等级走）。
 */
const quota = computed(() => quotaOf(effectiveLevel.value))

/** 已分配 = Σ(属性 − 种族值)（表单当前值；§88.3 第 2 条）。 */
const assigned = computed(() => {
  let sum = 0
  for (const key of NPC_ATTR_KEYS) {
    sum += (numberForm.attrs[key] ?? 0) - raceNumbers.value[key]
  }
  return sum
})

/** 剩余 = 额度 − 已分配；负数红字并禁用保存（§88.3 第 2 条）。 */
const remaining = computed(() => quota.value - assigned.value)

/**
 * 回填数值表单。
 *
 * 属性输入的下界是种族值（§88.3 第 1 条），而空值按 0 读（§88.2）——对「建卡没填数值」的卡，
 * 直接把 0 放进 `min = 种族值` 的输入框会是一个非法初值，还会让「已分配」显示成负数。
 * 所以这里把**低于种族值的空值**抬到种族值作为编辑基线（显示与提交都从合法值出发），
 * 并把它同时写进 {@link numbersOriginal}——「没改过」的判断以用户看到的值算，不会被误判成改动。
 *
 * 批次 100：职业也进同一个表单（`form.professionId`），基线里记一份，用于判「职业改过没有」。
 */
function fillNumbers(c: NpcCharacterView): void {
  const race = raceNumbers.value
  const attrs = {} as Record<NpcAttrKey, number>
  for (const key of NPC_ATTR_KEYS) {
    const raw = c[key] ?? 0
    attrs[key] = Math.max(raw, race[key])
    numberForm.attrs[key] = attrs[key]
  }
  const level = c.level ?? 0
  const professionLevel = c.professionLevel ?? 0
  const professionId = c.professionId ?? ''
  numberForm.level = level
  numberForm.professionLevel = professionLevel
  form.professionId = professionId
  numbersOriginal.value = { level, professionLevel, professionId, attrs }
  numbersError.value = ''
}

/**
 * 本次要提交的字段（**只含改动过的**）：数值 7 项 + 批次 100 起并入的**职业**。
 *
 * 五项属性：只要有一项与基线不同 → 整组五项都提交（服务端要求「同给同省」，只给一部分 40000）。
 *
 * 职业 / 职业等级两条规则：
 * - **职业**：与基线不同就提交（`''` = 清空成「无职业」，后端把 `profession_level` 一并置 NULL）；
 * - **职业等级**：只有**表单里选了职业**时才提交；无职业时一个字节都不提交，否则服务端按
 *   §88.1 第 3 条回 `40000`（「无职业不能提交职业等级」）。
 */
const numbersPatch = computed<NpcEditPatch>(() => {
  const patch: NpcEditPatch = {}
  const orig = numbersOriginal.value
  if ((numberForm.level ?? 0) !== orig.level) {
    patch.level = numberForm.level ?? 0
  }
  const professionId = form.professionId.trim()
  if (professionId !== orig.professionId) {
    patch.professionId = professionId
  }
  if (formHasProfession.value && (numberForm.professionLevel ?? 0) !== orig.professionLevel) {
    patch.professionLevel = numberForm.professionLevel ?? 0
  }
  let attrsChanged = false
  for (const key of NPC_ATTR_KEYS) {
    if ((numberForm.attrs[key] ?? 0) !== orig.attrs[key]) {
      attrsChanged = true
      break
    }
  }
  if (attrsChanged) {
    for (const key of NPC_ATTR_KEYS) {
      patch[key] = numberForm.attrs[key] ?? 0
    }
  }
  return patch
})

/** 数值是否有改动（保存按钮「没有改动时禁用」用）。 */
const numbersDirty = computed(() => Object.keys(numbersPatch.value).length > 0)

interface NumberIssue {
  /** 与后端一致的业务码：`40000` = 请求本身不合法；`40010` = 属性低于种族值。 */
  code: 40000 | 40010
  text: string
}

/**
 * 前端镜像校验（契约 §88.1 第 2/4/5/6/7 条，另加第 1/8 条与「无职业不能有职业等级」）。
 *
 * 顺序与服务端保持一致：等级 / 职业等级 → 同给同省 → 低于种族值（40010）→ 超等级×10 → 超额度；
 * 只改等级 / 职业等级而不提交属性时，另走第 8 条「等级不能降到已有属性之上」。
 * 返回第一条 / 全部问题都列出来（页面只展示第一条，与建卡表单的做法一致）。
 */
const numberIssues = computed<NumberIssue[]>(() => {
  const issues: NumberIssue[] = []
  const patch = numbersPatch.value

  // 1. 等级不得为负（非整数也在这里兜底；输入框已 precision=0）
  if (patch.level !== undefined) {
    if (!Number.isInteger(patch.level)) {
      issues.push({ code: 40000, text: `等级必须是整数（当前 ${patch.level}）→ 后端返回 40000` })
    } else if (patch.level < 0) {
      issues.push({ code: 40000, text: `等级不能为负（当前 ${patch.level}）→ 后端返回 40000（等级不得为负）` })
    }
  }

  // 2 / 3. 职业等级不得为负；无职业不得提交职业等级
  if (patch.professionLevel !== undefined) {
    if (!Number.isInteger(patch.professionLevel)) {
      issues.push({ code: 40000, text: `职业等级必须是整数（当前 ${patch.professionLevel}）→ 后端返回 40000` })
    } else if (patch.professionLevel < 0) {
      issues.push({ code: 40000, text: `职业等级不能为负（当前 ${patch.professionLevel}）→ 后端返回 40000` })
    } else if (!formHasProfession.value) {
      // 判据用**表单里选的**职业（批次 100）：服务端也按本次请求的职业判，两边同口径
      issues.push({ code: 40000, text: '这张卡没有职业：不能提交职业等级 → 后端返回 40000（无职业不能有职业等级）' })
    }
  }

  const submittedAttrKeys = NPC_ATTR_KEYS.filter((key) => patch[key] !== undefined)

  if (submittedAttrKeys.length > 0) {
    // 4. 五项属性同给同省（本页构造保证；兜底）
    if (submittedAttrKeys.length !== NPC_ATTR_KEYS.length) {
      issues.push({ code: 40000, text: '五项属性必须同时提供（同给同省）→ 后端返回 40000' })
      return issues
    }

    const levelForCheck = patch.level ?? numbersOriginal.value.level
    const capForCheck = Math.max(0, levelForCheck) * 10
    // 额度公式走 attrRules#quotaOf（唯一实现，§42 R1）；本页「只拦超过额度」的后端口径不变。
    const quotaForCheck = quotaOf(levelForCheck)

    // 5. 任一项低于种族值 → 40010
    for (const key of NPC_ATTR_KEYS) {
      const value = patch[key] as number
      if (value < raceNumbers.value[key]) {
        issues.push({
          code: 40010,
          text:
            `${NPC_ATTR_LABELS[key]} ${value} 低于该种族的种族值 ${raceNumbers.value[key]}` +
            '（属性 = 种族值 + 分配点，分配点不能为负）→ 后端返回 40010（属性不得低于种族值）'
        })
      }
    }

    // 6. 任一项高于等级 × 10 → 40000
    for (const key of NPC_ATTR_KEYS) {
      const value = patch[key] as number
      if (value > capForCheck) {
        issues.push({
          code: 40000,
          text: `${NPC_ATTR_LABELS[key]} ${value} 超过等级 ${levelForCheck} 的属性上限 ${capForCheck}（等级×10）→ 后端返回 40000`
        })
      }
    }

    // 7. 已分配 > 额度 → 40000
    let submittedAssigned = 0
    for (const key of NPC_ATTR_KEYS) {
      submittedAssigned += (patch[key] as number) - raceNumbers.value[key]
    }
    if (submittedAssigned > quotaForCheck) {
      issues.push({
        code: 40000,
        text:
          `已分配 ${submittedAssigned} 点超过总额度 ${quotaForCheck} 点（10 + 5 × max(0, 等级−1)）` +
          `，超出 ${submittedAssigned - quotaForCheck} 点 → 后端返回 40000（额度不足）`
      })
    }
  } else if (patch.level !== undefined || patch.professionLevel !== undefined) {
    // 8. 只改等级 / 职业等级、不提交属性：已有属性不得高于新等级 × 10
    const levelForCheck = patch.level ?? numbersOriginal.value.level
    const capForCheck = Math.max(0, levelForCheck) * 10
    for (const key of NPC_ATTR_KEYS) {
      const stored = detail.value?.[key]
      if (typeof stored === 'number' && stored > capForCheck) {
        issues.push({
          code: 40000,
          text:
            `等级不能降到已有属性之上：${NPC_ATTR_LABELS[key]} ${stored} > 新等级 ${levelForCheck} 的上限 ${capForCheck}` +
            '（只改等级不提交属性时服务端按本条拒绝）→ 后端返回 40000'
        })
      }
    }
  }

  return issues
})

/** 数值保存按钮：有未解决问题 / 剩余为负 / 没有改动时禁用（§88.3 第 2 条「剩余为负禁用保存」）。 */
const numbersSaveDisabled = computed(
  () => numbersSaving.value || numberIssues.value.length > 0 || remaining.value < 0 || !numbersDirty.value
)

/** 数值错误码的「该怎么办」补充（后端 message 已是人话，这里只补这一码的含义）。 */
function numberHintOf(code: number): string {
  switch (code) {
    case 40000:
      return '数值不合法：等级 / 职业等级不得为负；五项属性必须同给同省；每项不得超等级×10；已分配不得超额度；无职业不能提交职业等级'
    case 40010:
      return '属性不得低于该种族的种族值'
    default:
      return ''
  }
}

function numberErrText(e: unknown): string {
  if (e instanceof ApiError) {
    const hint = numberHintOf(e.code)
    return `${e.message}（错误码 ${e.code}）${hint ? '，' + hint : ''}`
  }
  return e instanceof Error ? e.message : '保存数值失败，请稍后再试'
}

/**
 * 保存职业 / 数值（`PUT /api/npc-characters/{id}`）：只提交改动过的字段（数值 7 项 + 职业）。
 *
 * 成功后按任务口径**重新 `load()` 详情 + 重新拉有效属性**（基础属性变了，有效属性随之变）；
 * 服务端已按新数值重算上限，所以重读后的只读区就是权威值。
 *
 * ⚠️ 「当前值回满」**只发生在五项属性同时提交时**（§88.1 / §89.2）：只改等级、职业、职业等级时
 * 服务端**只重算上限、不补满当前值**。所以成功提示必须分两句——批次 100 的独立验证把这里
 * 报成 P3-1：原来的无条件「当前值已回满」在「只改职业」这条新主路径上必然是假话。
 */
async function saveNumbers(): Promise<void> {
  if (!numbersDirty.value) {
    if (numbersError.value === '') {
      ElMessage.info('没有需要保存的改动')
    }
    return
  }
  if (numberIssues.value.length > 0) {
    numbersError.value = numberIssues.value[0].text
    ElMessage.warning(numberIssues.value[0].text)
    return
  }
  if (remaining.value < 0) {
    numbersError.value = `剩余属性点 ${remaining.value} 为负：已分配超过额度，无法保存`
    ElMessage.warning(numbersError.value)
    return
  }

  // 本次是否提交了五项属性：只有这一条路径会回满当前值（§88.1 写库段）
  const refillsCurrentValues = NPC_ATTR_KEYS.every((key) => numbersPatch.value[key] !== undefined)

  numbersSaving.value = true
  numbersError.value = ''
  try {
    await npcApi.update(props.characterId, numbersPatch.value)
    await load()
    reloadEffectiveAttrs()
    ElMessage.success(
      refillsCurrentValues
        ? '已保存：上限已按新数值重算，当前值已回满'
        : '已保存：上限已按新数值重算；当前值不动（只有五项属性一起提交才会回满）'
    )
  } catch (e) {
    numbersError.value = numberErrText(e)
    ElMessage.error(numbersError.value)
  } finally {
    numbersSaving.value = false
  }
}

/**
 * 种族值读回来（或种族切换）后：**当前没有未保存改动**时按新种族值重建编辑基线，
 * 让「空值按 0 读」的属性从合法下界（种族值）出发；用户已经开始改数值时不动他的输入。
 */
watch(raceNumbers, () => {
  const current = detail.value
  if (current && !numbersDirty.value) {
    fillNumbers(current)
  }
})

/** 拉种族值表（§88.3 第 4 条；登录即可）。失败只提示并降级「种族值按 0」，**不挡编辑**。 */
async function loadRaceAttrs(): Promise<void> {
  raceAttrsLoading.value = true
  raceAttrsError.value = ''
  try {
    raceAttrs.value = (await raceAttrApi.list()) ?? []
  } catch (e) {
    raceAttrs.value = []
    raceAttrsError.value = e instanceof ApiError ? e.message : '读取种族值失败'
  } finally {
    raceAttrsLoading.value = false
  }
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    const c = await npcApi.get(props.characterId)
    detail.value = c
    fill(c)
    // 数值编辑表单（批次 95 / §88.3）：用详情响应回填基线
    fillNumbers(c)
    // 复制授权列表（只有卡主能看；非卡主会在服务端 40406 之前就看不到这张卡）
    await loadShares()
    // 人格绑定：读不到只影响这一块，不把整页打成错误
    await loadPersona()
  } catch (e) {
    // 不可见即 404（契约 §5：别人的卡对调用方返回 40406，不是 403）
    errorText.value = e instanceof ApiError ? e.message : '加载角色卡失败，请稍后再试'
  } finally {
    loading.value = false
  }
}

/** 读人格绑定（`GET /api/characters/{id}/persona`）。 */
async function loadPersona(): Promise<void> {
  personaLoading.value = true
  personaError.value = ''
  personaHint.value = ''
  try {
    const [view, personas, worldviews] = await Promise.all([
      aiApi.persona(props.characterId),
      personaApi.list(),
      worldviewApi.listMine()
    ])
    const syncedWorldviewIds = new Set(
      (worldviews ?? []).filter((w) => !!w.aiCenterWorldviewId).map((w) => w.worldviewId)
    )
    personaOptions.value = (personas ?? []).filter(
      (p) =>
        p.status === 'ENABLED' &&
        !!p.aiCenterPersonaId &&
        syncedWorldviewIds.has(p.worldviewId)
    )
    personaValue.value = view.personaId ?? ''
    personaBound.value = view.personaId ?? ''
  } catch (e) {
    personaOptions.value = []
    personaError.value = errText(e)
  } finally {
    personaLoading.value = false
  }
}

/** 保存人格（`PUT`）：**空串 = 解绑**；成功后回填服务端返回值。 */
async function savePersona(): Promise<void> {
  personaSaving.value = true
  personaError.value = ''
  personaHint.value = ''
  try {
    const view = await aiApi.bindPersona(props.characterId, personaValue.value.trim())
    personaValue.value = view.personaId ?? ''
    personaBound.value = view.personaId ?? ''
    personaHint.value = personaBound.value
      ? `已绑定人格：${personaOptions.value.find((p) => p.personaId === personaBound.value)?.personaName ?? personaBound.value}`
      : '已解绑人格'
    ElMessage.success(personaHint.value)
  } catch (e) {
    personaError.value = errText(e)
    ElMessage.error(personaError.value)
  } finally {
    personaSaving.value = false
  }
}

/** 读该 NPC 的复制授权记录（含已使用 / 已撤回；仅卡主）。 */
async function loadShares(): Promise<void> {
  sharesLoading.value = true
  sharesError.value = ''
  try {
    shares.value = (await npcApi.listShares(props.characterId)) ?? []
  } catch (e) {
    shares.value = []
    sharesError.value = errText(e)
  } finally {
    sharesLoading.value = false
  }
}

/** 授权给同组店家（一次性；重复授权复用同一行并置回 ACTIVE）。 */
async function doShare(): Promise<void> {
  const target = shareToUserId.value.trim()
  if (!target) {
    sharesError.value = '请填写被授权店家的用户ID'
    return
  }
  shareActing.value = true
  sharesError.value = ''
  try {
    await npcApi.share(props.characterId, target)
    ElMessage.success('已授权：对方可在「可复制的 NPC」里复制一次（同组店家；用掉后可再次授权）')
    shareToUserId.value = ''
    await loadShares()
  } catch (e) {
    sharesError.value = errText(e)
  } finally {
    shareActing.value = false
  }
}

/** 撤回授权（ACTIVE / USED → REVOKED，幂等；不影响已经复制出来的副本）。 */
function doRevoke(share: CharacterShareView): void {
  void (async () => {
    try {
      await ElMessageBox.confirm(
        `确定撤回对 ${share.toUserId} 的复制授权吗？撤回后对方不能再复制；已经复制出来的副本不受影响。`,
        '撤回复制授权',
        { type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消' }
      )
    } catch {
      return // 用户取消
    }
    shareActing.value = true
    sharesError.value = ''
    try {
      await npcApi.revokeShare(props.characterId, share.shareId)
      ElMessage.success('已撤回授权')
      await loadShares()
    } catch (e) {
      // 40427：授权记录不存在 / 不属于这张卡
      sharesError.value = errText(e)
      ElMessage.error(sharesError.value)
    } finally {
      shareActing.value = false
    }
  })()
}

/**
 * 「复制我的 NPC」：卡主自复制，**不占授权、不消耗次数**（§43.4.5）。
 * 复制成功刷新本页（源卡不变），并把副本信息提示出来；副本 = 全卡复制，名字加「（副本）」。
 */
async function copySelf(): Promise<void> {
  copyActing.value = true
  copyError.value = ''
  try {
    const copied = await npcApi.copy(props.characterId)
    ElMessage.success(`已复制为「${copied.characterName}」（全卡复制；可到列表页打开副本）`)
    await load()
    reloadEffectiveAttrs()
  } catch (e) {
    copyError.value = errText(e)
    ElMessage.error(copyError.value)
  } finally {
    copyActing.value = false
  }
}

/**
 * 拉种族 / 职业**定义**（· 契约 §27.2）：本页用来看名称、改卡时换 ID。
 * 加载失败**不挡改卡**：对应项降级成手填 ID（§27.6）。两个请求互不牵连。
 */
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

async function save(): Promise<void> {
  const c = detail.value
  if (!c) {
    return
  }
  const name = form.characterName.trim()
  if (!name) {
    ElMessage.warning('角色名不能为空（后端口径：空名 = 不改名字）')
    return
  }

  const patch: NpcPatch = {}
  const cleared: string[] = []

  if (name !== c.characterName) {
    patch.characterName = name
  }
  const gender = form.gender.trim()
  if (gender !== (c.gender ?? '')) {
    if (gender === '') {
      cleared.push('性别')
    } else {
      patch.gender = gender
    }
  }
  const raceId = form.raceId.trim()
  if (raceId !== (c.raceId ?? '')) {
    if (raceId === '') {
      cleared.push('种族ID')
    } else {
      patch.raceId = raceId
    }
  }
  /**
   * 职业（批次 100 起移到「编辑数值」区，`professionId` 也由 {@link numbersPatch} 提交）。
   *
   * 这里**不再**处理职业：它的清空（「无职业」）是有口径的（后端把 `profession_level`
   * 一并置 NULL），与「清空字段不保存」的身份类字段不是一类，所以不能混在这个 patch 里。
   */
  /**
   * 立绘（契约 §4.1 / §4.2）：这里**不同于**其它字段。
   *
   * 别的字段是「只改非空项」——清空没有口径，所以清空只提示不保存。
   * 立绘不一样：后端把 `portraitUrl` 传**空串**定义为「清空自定义、回到默认立绘」
   * （`DefaultAssets.portraitUrl` 里"非空白才用自定义值"的直接推论）。
   * 所以这里清空要**真的发空串**，否则「使用默认图」按钮在详情页等于没功能。
   */
  const portraitUrl = form.portraitUrl.trim()
  if (portraitUrl !== customPortraitOf(c)) {
    patch.portraitUrl = portraitUrl
  }
  // （D165 / 契约 §135）残血 / 死亡立绘同一条「空串 = 清空回默认」。
  const portraitLowUrl = form.portraitLowUrl.trim()
  if (portraitLowUrl !== customLowPortraitOf(c)) {
    patch.portraitLowUrl = portraitLowUrl
  }
  const portraitDeadUrl = form.portraitDeadUrl.trim()
  if (portraitDeadUrl !== customDeadPortraitOf(c)) {
    patch.portraitDeadUrl = portraitDeadUrl
  }
  const background = form.background.trim()
  if (background !== (c.background ?? '')) {
    if (background === '') {
      cleared.push('角色介绍')
    } else {
      patch.background = background
    }
  }

  if (cleared.length > 0) {
    ElMessage.warning(`后端「只改非空项」：${cleared.join('、')} 的清空不会保存`)
  }
  if (Object.keys(patch).length === 0) {
    if (cleared.length === 0) {
      ElMessage.info('没有需要保存的改动')
    }
    return
  }

  saving.value = true
  try {
    const updated = await npcApi.update(props.characterId, patch)
    detail.value = updated
    fill(updated)
    ElMessage.success('已保存')
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? e.message : '保存失败，请稍后再试')
  } finally {
    saving.value = false
  }
}

async function setStatus(next: 'enable' | 'disable'): Promise<void> {
  acting.value = true
  try {
    const updated = next === 'enable' ? await npcApi.enable(props.characterId) : await npcApi.disable(props.characterId)
    detail.value = updated
    ElMessage.success(next === 'enable' ? '已启用' : '已停用')
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? e.message : '操作失败，请稍后再试')
  } finally {
    acting.value = false
  }
}

async function transfer(): Promise<void> {
  const target = toUserId.value.trim()
  if (!target) {
    ElMessage.warning('请填写接收方用户ID')
    return
  }
  try {
    await ElMessageBox.confirm(
      `确认把「${detail.value?.characterName ?? ''}」转让给用户 ${target}？转让后这张卡不再属于你（接收方必须是店家账号）。`,
      '转让角色卡',
      { type: 'warning' }
    )
  } catch {
    return
  }
  acting.value = true
  try {
    await npcApi.transfer(props.characterId, target)
    ElMessage.success('已转让，回列表页')
    await router.push('/npc-characters')
  } catch (e) {
    // 接收方不存在 → 40400；存在但不是店家 → 40000；一律照原样显示后端文案
    ElMessage.error(e instanceof ApiError ? e.message : '转让失败，请稍后再试')
  } finally {
    acting.value = false
  }
}

function fmt(t: string | null): string {
  return t ? t.replace('T', ' ').slice(0, 19) : '—'
}

/**
 * 数值字段的空值一律显示 **`0`**（批次 95 / 契约 §88.2 第 1 条 / 业务规则 §40 R4）。
 *
 * 时间 / 名称这类**非数值**字段仍显示「—」（见 {@link fmt} / `raceNameOf`）——两者不要混。
 */
function num(value: number | null | undefined): string {
  return value === null || value === undefined ? '0' : String(value)
}

/** 字典色值 → 标签内联样式；字典没给颜色就用 Element Plus 默认样式。 */
function dictTagStyle(dictType: string, code: string | null | undefined): Record<string, string> {
  const color = dict.color(dictType, code)
  return color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
}

onMounted(() => {
  void load()
  void loadDefinitions()
  // 种族值供数值编辑区算「已分配 / 剩余」；读不到降级 0 并提示，不挡编辑（§88.3 第 4 条）
  void loadRaceAttrs()
})
</script>

<template>
  <div class="page">
    <el-card>
      <template #header>
        <div class="head">
          <span>NPC 角色卡详情</span>
          <div>
            <el-button @click="router.push('/npc-characters')">返回列表</el-button>
            <el-button :loading="loading" @click="refreshAll">刷新</el-button>
            <!-- 2026-11-14 用户口径：持有物品从页面最下面的内嵌列表改成右上角按钮（弹窗内仍是同一个面板） -->
            <el-button type="primary" data-testid="npc-detail-items" @click="itemsVisible = true">
              持有物品
            </el-button>
            <!-- 批次 30（§37.6 / D44-b）：角色卡天赋 / 技能（授予 / 装配 / 启停 / 刷新同步种族职业自带） -->
            <el-button type="primary" data-testid="npc-detail-abilities" @click="abilitiesVisible = true">
              天赋 / 技能
            </el-button>
          </div>
        </div>
      </template>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />
      <el-empty v-else-if="!detail && !loading" description="没有读到角色卡（可能不存在或不是你的）" />

      <template v-else-if="detail">
        <!--
          立绘大图（批次 63 · 契约 §6.2）：`portraitUrl` 是生效值（后端补好默认立绘），直接画；
          `portraitIsDefault` 为真时给「默认立绘」标签，让店家知道这卡还没专属立绘。
          `el-image` + `preview-src-list` 支持点开看原尺寸（立绘 512×512）。
        -->
        <div class="portrait-head" data-testid="npc-detail-portrait-wrap">
          <el-image
            :src="detail.portraitUrl"
            :preview-src-list="[detail.portraitUrl]"
            :preview-teleported="true"
            fit="cover"
            class="portrait-large"
            data-testid="npc-detail-portrait"
          />
          <el-tag
            v-if="detail.portraitIsDefault"
            size="small"
            type="info"
            effect="plain"
            data-testid="npc-detail-portrait-default"
          >
            默认立绘
          </el-tag>
        </div>

        <el-descriptions :column="2" border class="meta">
          <el-descriptions-item label="角色ID">{{ detail?.characterId }}</el-descriptions-item>
          <el-descriptions-item label="卡主(userId)">{{ detail?.userId }}</el-descriptions-item>
          <el-descriptions-item label="类别">
            {{ dict.label('CHARACTER_KIND', detail?.characterKind) }}
          </el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag size="small" :style="dictTagStyle('CHARACTER_STATUS', detail?.status)">
              {{ dict.label('CHARACTER_STATUS', detail?.status) }}
            </el-tag>
          </el-descriptions-item>
          <!-- 批次 20 · §27.6：种族 / 职业**显示名称**（拿不到名称回退 ID）。 -->
          <el-descriptions-item label="种族">
            <span data-testid="npc-race-name">{{ raceNameOf(detail?.raceId) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="职业">
            <span data-testid="npc-profession-name">{{ professionNameOf(detail?.professionId) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="创建时间">{{ fmt(detail?.createdAt ?? null) }}</el-descriptions-item>
          <el-descriptions-item label="更新时间">{{ fmt(detail?.updatedAt ?? null) }}</el-descriptions-item>
        </el-descriptions>

        <!--
          数值展示区（§25.4 的 17 个字段 + §45 的派生字段）：**当前生效值（只读）**。
          批次 95 / §88.2 起空值一律按 0 显示（等级 / 属性 / 资源点 / 派生上限都不再显示「—」）；
          可编辑入口在下方「编辑数值」区（等级 / 职业 / 职业等级 / 五项属性），与这里显示的是同一份卡面。

          ⚠️ `:key` 不是装饰（批次 100 实测）：`ElDescriptions` 在 `getRows()` 里对 `slots.default()`
          做 `flattedChildren` 分组，**同一实例内**「两个 `v-if` 子项从无到有」不会重排表格——
          现象是「改成有职业并保存后，只读区职业名变了、但『职业等级』两行不出现，刷新页面才出现」。
          让 key 跟着 `professionVisible` 走，就是在这两种行数之间**换一个新实例**，DOM 必对新。
        -->
        <el-descriptions
          :key="professionVisible ? 'numbers-with-profession' : 'numbers-without-profession'"
          :column="4"
          border
          class="meta"
          data-testid="npc-numbers"
        >
          <el-descriptions-item label="等级">
            <span data-testid="npc-level">{{ num(detail?.level) }}</span>
          </el-descriptions-item>
          <!-- 批次 148（契约 §140.1 / 业务规则 §84 R1）：只读展示，没有编辑控件（建卡表单也不出现）。 -->
          <el-descriptions-item label="视野距离">
            <span data-testid="npc-vision-range">{{ detail?.visionRange ?? 5 }}</span>
            <el-text size="small" type="info">（不可修改）</el-text>
          </el-descriptions-item>
          <!-- 批次 38（§45.4）：无职业不显示职业行；有职业时职业轨同样给「经验 / 到下一级还需」 -->
          <el-descriptions-item v-if="professionVisible" label="职业等级">
            <span data-testid="npc-profession-level">{{ num(detail?.professionLevel) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="经验（当前 / 到下一级还需）">
            <span data-testid="npc-exp-progress">{{ expProgressText(detail) }}</span>
          </el-descriptions-item>
          <el-descriptions-item v-if="professionVisible" label="职业经验（当前 / 到下一级还需）">
            <span data-testid="npc-profession-exp-progress">{{ professionExpProgressText(detail) }}</span>
          </el-descriptions-item>
          <!--
            批次 98（2026-11-13 用户口径）：五项属性**直接显示有效值**，格式「有效（基础+加成）」= `4（3+1）`；
            数值取 `GET /api/characters/{id}/effective-attrs`（基础 + 天赋 / 被动技能 / 物品 / 状态），
            不再显示「当前 / 上限」——上限统一由下面那格「属性上限（等级×10）」给出。
            删掉的「基础 / 加成 / 有效」三列表格与这里重复，只保留「属性来源」明细。
          -->
          <el-descriptions-item label="力量（有效）">
            <span data-testid="npc-attr-strength">{{ attrText('strength') }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="体质（有效）">
            <span data-testid="npc-attr-constitution">{{ attrText('constitution') }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="精神（有效）">
            <span data-testid="npc-attr-spirit">{{ attrText('spirit') }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="敏捷（有效）">
            <span data-testid="npc-attr-agility">{{ attrText('agility') }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="魅力（有效）">
            <span data-testid="npc-attr-charm">{{ attrText('charm') }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="属性上限（等级×10）">
            <span data-testid="npc-attr-cap">{{ numText(detail?.attrCap) }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <!--
          六个上限（批次 100，2026-11-15 用户口径）：心灵点 / 职业点 / 生命 / 精神 / 体力 / 行动点
          **合并成同一个区块**展示（原来分散在 `npc-numbers` 与 `npc-resource-points` 两块里）；
          每个标签带「?」，悬浮显示**计算规则**（文案见脚本里的 {@link capRules}，
          逐项对应后端唯一实现，本页只展示接口值、不参与计算）。

          值仍然**只显示上限**（批次 98 口径不变；当前值不在详情页出现）。
          testid 全部沿用：`npc-mind-point` / `npc-profession-point` / `npc-health` / `npc-spirit` /
          `npc-stamina` / `npc-detail-action-point`，冒烟判据按同一批 testid 读。
        -->
        <el-descriptions :column="3" border class="meta cap-block" data-testid="npc-resource-points">
          <el-descriptions-item
            v-for="cap in capRules"
            :key="cap.key"
            :label-class-name="'cap-label'"
          >
            <template #label>
              <span class="cap-label-text">{{ cap.label }}</span>
              <el-tooltip placement="top" :show-after="120" effect="dark" popper-class="cap-rule-tip">
                <!-- 规则文案按 `\n` 拆行：悬浮框里一行一句，比一大段更容易读 -->
                <template #content>
                  <div class="cap-rule-body">
                    <div v-for="(line, i) in cap.ruleLines" :key="i" class="cap-rule-line">{{ line }}</div>
                  </div>
                </template>
                <span
                  class="cap-help"
                  :data-testid="`npc-cap-help-${cap.key}`"
                  :aria-label="`${cap.label}计算规则`"
                  tabindex="0"
                >?</span>
              </el-tooltip>
            </template>
            <span :data-testid="cap.testid">{{ numText(cap.value) }}</span>
          </el-descriptions-item>
        </el-descriptions>
        <!-- 批次 98（2026-11-13 用户口径）：五维显示有效值，这里给一句话说明读法 -->
        <el-text size="small" type="info" class="action-point-note" data-testid="npc-attr-effective-note">
          五项属性显示有效值：4（3+1） = 有效（基础 + 加成）；加成来源见下方「属性来源」，上限见「属性上限（等级×10）」。
        </el-text>
        <!--
          已装备六槽（批次 101 / 契约 §93.3；2026-11-16 用户口径）。
          位置：放在只读数值区之后、「编辑数值」区之前——装备决定有效属性与上面那些上限（§40.4 / §89.2），
          读的人先看「穿的是什么」，再看「数值怎么来的」。
          **空槽也占位**（显示「空」）：用户要的是「有位置展示已装备」，整块消失会被读成「这块还没做」。
          槽位里的物品可点开只读详情（同一个 `ItemDetailDrawer`，与战役桌面共用）。
          装备 / 卸下仍走右上角「持有物品」弹窗（那边写成功后本区跟着重读，见 onItemsChanged）。
        -->
        <div class="equipped-block" data-testid="npc-equipped-block">
          <EquippedSlotsPanel
            ref="equippedRef"
            :character-id="characterId"
            :character-name="detail?.characterName ?? ''"
            panel-testid="npc-equipped-panel"
            slot-testid-prefix="npc-equipped-slot-"
            item-testid="npc-equipped-item"
            refresh-testid="npc-equipped-refresh"
          />
          <el-text size="small" type="info" class="action-point-note" data-testid="npc-equipped-note">
            图标为物品的生效图标（没有自定义图标时由服务端按物品类型给默认图）；点物品名可看只读详情。
            装备 / 卸下请用右上角「持有物品」——本区只展示，不在页面上直接改（避免出现第二套写入口）。
          </el-text>
        </div>

        <!--
          上限口径：上面六个上限的算法都在标签的「?」里，这里只说明「值从哪来」与「何时重算」 -->
        <el-text size="small" type="info" class="action-point-note" data-testid="npc-cap-note">
          六个上限都是服务端按规则推导的值（本页只展示，不在前端另算）；改等级 / 职业等级 / 五项属性并保存后，
          服务端按新数值重算并回写。
        </el-text>

        <!--
          数值编辑（批次 95 · 契约 §88.1 / §88.3 / 业务规则 §40；**批次 100 起并入职业**）：
          - 等级（≥0）/ 职业（含「无职业」= 清空）/ 职业等级（**表单里选了职业**才可改、≥0）/
            五项属性（min = 种族值，max = 等级×10）；
          - 「总额度 / 已分配 / 剩余」实时显示；剩余为负红字并禁用保存；
          - 与「保存身份类字段」**分开**一个按钮，只提交改动过的字段；职业与等级同一个请求提交；
            属性一项变了就五项一起提交（服务端要求「同给同省」）；
          - 保存后服务端按新属性重算三项上限并回满当前值，本页重读详情与有效属性。
        -->
        <div class="numbers-edit" data-testid="npc-numbers-edit">
          <el-divider content-position="left">编辑数值</el-divider>
          <el-alert
            type="info"
            :closable="false"
            class="alert"
            data-testid="npc-numbers-rule"
            title="可改职业 / 等级 / 职业等级 / 五项属性。职业选「无职业」= 清空职业（职业等级一并清空）；属性点总额度 = 10 + 5 × max(0, 等级 − 1)；每项属性 ≥ 种族值、≤ 等级 × 10；保存后服务端按新属性重算生命 / 精神 / 体力上限，并把当前值回满。"
          />
          <el-alert
            v-if="raceAttrsError"
            type="warning"
            :closable="false"
            class="alert"
            data-testid="npc-race-attr-error"
            :title="`${raceAttrsError}（已降级：五项种族值按 0 计算，不挡编辑；提交仍以服务端为准）`"
          />
          <el-alert
            v-if="numberIssues.length > 0"
            type="error"
            :closable="false"
            class="alert"
            data-testid="npc-numbers-error"
            :title="numberIssues[0].text"
          />
          <el-alert
            v-else-if="numbersError"
            type="error"
            :closable="false"
            class="alert"
            data-testid="npc-numbers-error"
            :title="numbersError"
          />
          <el-form label-width="96px" class="form">
            <!--
              职业（批次 100，2026-11-15 用户要求 1）：原来在下面「身份类字段」区，现在与职业等级相邻，
              两者**同一次保存**（同一个 `PUT`）。选「无职业」= 空串 = 清空职业，后端把职业等级一并置 NULL。
              NPC 不受玩家卡锁职业的限制（§80.1 / §36 R4），所以这一项对 NPC 始终可改。

              ⚠️ `:value-on-clear="''"` 不是可选项（批次 100 修 P2）：Element Plus 2.14.5 的
              `clearable` 默认把值写成 `undefined`（`use-empty-values` 的 `DEFAULT_VALUE_ON_CLEAR`），
              而全页把「空 = 清空职业」一律读成**空串**（`form.professionId.trim()`）。不给这个 prop，
              点下拉的「×」会在**渲染期**把 `form.professionId` 变成 `undefined` → `.trim()` 抛错 →
              整块「编辑数值」区冻结（改不动、保存按钮恒禁用），直到刷新页面。
              显式给空串，`undefined` 这个第三种状态就根本不出现。
            -->
            <el-form-item label="职业">
              <div class="inline">
                <el-select
                  v-if="!professionDefsError"
                  v-model="form.professionId"
                  clearable
                  filterable
                  :value-on-clear="''"
                  :loading="defsLoading"
                  placeholder="选启用中的职业（可清空）"
                  class="w240"
                  data-testid="npc-detail-profession-select"
                >
                  <el-option
                    v-for="p in professionDefs"
                    :key="p.professionId"
                    :label="professionLabel(p)"
                    :value="p.professionId"
                  />
                  <!-- 显式「无职业」选项，值 = 空串（= 清空）。与其它字段不同，这里清空**会保存**。 -->
                  <el-option label="无职业" value="" data-testid="npc-detail-profession-option-none" />
                </el-select>
                <el-input
                  v-else
                  v-model="form.professionId"
                  maxlength="32"
                  placeholder="职业列表没读到：可手填职业ID（须真实存在，否则 40400）"
                  data-testid="npc-detail-profession-id"
                />
                <el-text size="small" type="info" data-testid="npc-detail-profession-note">
                  选「无职业」= 清空职业（保存后职业等级一并清空）；改职业与改等级同一次保存
                </el-text>
              </div>
            </el-form-item>
            <el-form-item label="等级">
              <div class="inline">
                <el-input-number
                  v-model="numberForm.level"
                  :precision="0"
                  :min="0"
                  data-testid="npc-detail-level-input"
                />
                <el-text size="small" type="info">等级空按 0 读；属性上限 = 等级 × 10</el-text>
              </div>
            </el-form-item>
            <el-form-item label="职业等级">
              <div class="inline">
                <el-input-number
                  v-model="numberForm.professionLevel"
                  :precision="0"
                  :min="0"
                  :disabled="!formHasProfession"
                  data-testid="npc-detail-profession-level-input"
                />
                <el-text size="small" type="info" data-testid="npc-detail-profession-level-note">
                  {{
                    formHasProfession
                      ? '职业等级影响职业经验进度、行动点上限，以及生命 / 精神上限的职业等级项（floor(职业等级/2)）'
                      : '先选职业才能填职业等级（无职业时按 0 显示且不可编辑，§88.3 第 1 条）'
                  }}
                </el-text>
              </div>
            </el-form-item>
            <el-form-item label="五项属性">
              <div class="attrs">
                <div v-for="key in NPC_ATTR_KEYS" :key="key" class="attr">
                  <span class="attr-label">{{ NPC_ATTR_LABELS[key] }}</span>
                  <!--
                    min = 该种族值、max = 等级×10（契约 §88.3 第 1 条）。
                    `Math.max(attrCapForForm, raceNumbers[key])` 只是**防御**：等级 0 时上限（0）会小于
                    种族值（>0），Element Plus 在 `max < min` 时会报错；真正的「≤ 等级×10」仍由
                    numberIssues 第 6 条与服务端拦（这里不改变判据）。
                  -->
                  <el-input-number
                    v-model="numberForm.attrs[key]"
                    :precision="0"
                    :min="raceNumbers[key]"
                    :max="Math.max(attrCapForForm, raceNumbers[key])"
                    class="attr-input"
                    :data-testid="`npc-detail-attr-${key}`"
                  />
                  <el-text size="small" type="info" class="attr-meta">
                    种族 {{ raceNumbers[key] }} · 上限 {{ attrCapForForm }}
                  </el-text>
                </div>
                <el-text size="small" type="info" class="race-note" data-testid="npc-race-attr-note">
                  {{ raceAttrNote }}
                </el-text>
                <div class="points-summary" data-testid="npc-numbers-points">
                  <el-text size="small" type="info">
                    总额度 <b data-testid="npc-numbers-quota">{{ quota }}</b> · 已分配
                    <b data-testid="npc-numbers-assigned">{{ assigned }}</b> · 剩余
                    <b :class="remaining < 0 ? 'points-over' : ''" data-testid="npc-numbers-remaining">
                      {{ remaining }}
                    </b>
                  </el-text>
                  <el-text
                    v-if="remaining < 0"
                    size="small"
                    type="danger"
                    data-testid="npc-numbers-over"
                  >
                    剩余为负：已分配超过额度，无法保存
                  </el-text>
                </div>
                <el-text size="small" type="info">
                  五项要么都不改，要么全改（同给同省）；每项 ≥ 种族值，且 Σ(属性 − 种族值) ≤ 总额度。
                </el-text>
              </div>
            </el-form-item>
            <el-form-item>
              <el-button
                type="primary"
                :loading="numbersSaving"
                :disabled="numbersSaveDisabled"
                data-testid="npc-numbers-save"
                @click="saveNumbers"
              >
                保存职业与数值
              </el-button>
              <el-text size="small" type="info" class="tip">
                只提交改动过的字段（职业与等级同一个请求；属性一项变了就五项一起提交）
              </el-text>
            </el-form-item>
          </el-form>
        </div>

        <!--
          有效属性（批次 33 · §40.3 / §40.6 / D54）：基础五项 + 天赋（生效行）+ 已装配被动技能 + 已装备物品，
          由 `GET /api/characters/{id}/effective-attrs` 算；下面「属性来源」逐条列 来源名 · 属性 +N。
          授予 / 禁用天赋、装配 / 拆下技能、装备 / 卸下物品后面板会发 `changed` → 这里重新拉取。
        -->
        <div class="effective-block" data-testid="npc-effective-attrs">
          <CharacterEffectiveAttrs
            ref="effectiveAttrsRef"
            :character-id="characterId"
            hide-table
            @loaded="effectiveView = $event"
          />
        </div>

        <el-alert
          type="info"
          :closable="false"
          class="alert"
          data-testid="npc-numbers-readonly-note"
          title="上面这几块是当前生效数值（只读）：空值一律按 0 显示（§88.2）；生命 / 精神 / 体力上限与当前值由服务端按属性推导。等级 / 职业等级 / 五项属性请在上方「编辑数值」区修改，保存后服务端按新属性重算上限并回满当前值。"
        />
        <el-alert
          v-if="defsErrorText"
          type="warning"
          :closable="false"
          class="alert"
          :title="defsErrorText"
          data-testid="npc-detail-defs-error"
        />

        <el-form label-width="96px" class="form">
          <el-form-item label="角色名" required>
            <el-input v-model="form.characterName" maxlength="200" show-word-limit data-testid="npc-detail-name" />
          </el-form-item>
          <!--
            性别 / 种族：**启用项下拉**（批次 20 · §27.6：选项显示名称、值用 ID）。
            改卡「只提交改动过的字段」的口径不变：清空仍不给保存（后端没有"清空"口径）。
            定义列表加载失败时降级为手填 ID，不挡改卡。

            （批次 100）**职业**已移到上面「编辑数值」区（与职业等级同一个保存按钮），
            不再出现在这个身份类字段表单里。

            ⚠️ `:value-on-clear="''"`（批次 100 修 P2 的同类隐患）：Element Plus 的 `clearable` 默认把
            值写成 `undefined`，而这里所有读法都是 `form.xxx.trim()`（把「空串 = 清空」当唯一空态）。
            不显式给空串时，点「×」后按「保存身份类字段」会抛 `Cannot read properties of undefined
            (reading 'trim')`，保存直接失败。职业那一格是渲染期就读 `.trim()`（会冻结整块区域），
            这两格只在点击时读（表现为保存失败），但根因同一个，一起修掉。
          -->
          <el-form-item label="性别">
            <el-select v-model="form.gender" clearable :value-on-clear="''" placeholder="取字典 GENDER" class="w240">
              <el-option
                v-for="item in genderItems"
                :key="item.itemCode"
                :label="item.itemLabel"
                :value="item.itemCode"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="种族">
            <el-select
              v-if="!raceDefsError"
              v-model="form.raceId"
              clearable
              filterable
              :value-on-clear="''"
              :loading="defsLoading"
              placeholder="选启用中的种族（可清空）"
              class="w240"
              data-testid="npc-detail-race-select"
            >
              <el-option v-for="r in raceDefs" :key="r.raceId" :label="raceLabel(r)" :value="r.raceId" />
            </el-select>
            <el-input
              v-else
              v-model="form.raceId"
              maxlength="32"
              placeholder="种族列表没读到：可手填种族ID（须真实存在，否则 40400）"
              data-testid="npc-detail-race-id"
            />
          </el-form-item>
          <!--
            批次 63（§6.1 / §6.2）：立绘控件替换掉原来那个「图片 URL」输入框。
            默认图显示这张卡当前生效的那张（`defaultPortraitUrl`），所以"取消自定义"时
            缩略图不会突然跳到兜底图——看到的就是它将会变成的样子。
            改卡这里「使用默认图」发的是**空串**（后端语义：清空自定义 = 回到默认），
            与其它字段「清空不发」的规则不同，见 save() 里的注释。
          -->
          <el-form-item label="正常立绘">
            <ImageUploadField
              v-model:custom-value="customPortrait"
              :default-url="defaultPortraitUrl"
              label="角色立绘（正常状态）"
              aspect="portrait"
              :disabled="saving"
              scope="npc-detail-portrait-upload"
            />
          </el-form-item>
          <!-- （D165 / 契约 §135）残血 / 死亡两张：空串 = 清空回该状态的默认图。 -->
          <el-form-item label="残血立绘">
            <ImageUploadField
              v-model:custom-value="customLowPortrait"
              :default-url="defaultLowPortraitUrl"
              label="角色立绘（残血状态）"
              aspect="portrait"
              :disabled="saving"
              scope="npc-detail-portrait-low-upload"
            />
            <el-text size="small" type="info">生命值低于上限 20% 时展示。</el-text>
          </el-form-item>
          <el-form-item label="死亡立绘">
            <ImageUploadField
              v-model:custom-value="customDeadPortrait"
              :default-url="defaultDeadPortraitUrl"
              label="角色立绘（死亡状态）"
              aspect="portrait"
              :disabled="saving"
              scope="npc-detail-portrait-dead-upload"
            />
            <el-text size="small" type="info">生命值归零时展示。</el-text>
          </el-form-item>
          <el-form-item label="角色介绍">
            <el-input v-model="form.background" type="textarea" :rows="4" maxlength="2000" show-word-limit />
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="saving" @click="save">保存身份类字段</el-button>
            <el-text size="small" type="info" class="tip">只提交改动过的字段（后端「只改非空项」）</el-text>
          </el-form-item>
        </el-form>

        <el-divider />

        <div class="actions">
          <el-button v-if="isActive" :loading="acting" @click="setStatus('disable')">停用</el-button>
          <el-button v-else type="success" :loading="acting" @click="setStatus('enable')">启用</el-button>

          <div v-if="!isFixedBuilding" class="transfer">
            <el-input v-model="toUserId" placeholder="接收方 userId（必须是店家账号）" class="w300" />
            <el-button type="warning" :loading="acting" @click="transfer">转让</el-button>
          </div>
        </div>
      </template>
    </el-card>

    <!--
      AI 人格绑定（批次 39 · 契约 §46.4 第 13 行 / D28）：
      AI 托管只对**已绑定人格**的 NPC 发起决策（personaId 为空 → 40000）；空串 = 解绑。
    -->
    <el-card v-if="detail && !isFixedBuilding" data-testid="npc-persona-card">
      <template #header>
        <div class="head">
          <span>AI 人格绑定</span>
          <el-text size="small" type="info">
            当前：<span data-testid="npc-persona-current">{{ personaBound ? personaBoundLabel : '未绑定' }}</span>
          </el-text>
        </div>
      </template>

      <el-alert
        type="info"
        :closable="false"
        class="alert"
        title="只能选择本人名下已启用、已同步到 AI 中心、且所属世界观已同步的本地人格；留空保存 = 解绑。"
      />
      <el-alert
        v-if="personaBoundInvalid"
        type="warning"
        :closable="false"
        class="alert"
        data-testid="npc-persona-invalid"
        title="当前绑定的人格已停用或尚未同步，不能用于 AI 托管；请重新选择有效人格或解绑。"
      />
      <el-alert
        v-if="!personaLoading && personaOptions.length === 0"
        type="warning"
        :closable="false"
        class="alert"
        data-testid="npc-persona-empty"
        title="还没有可绑定的有效人格：请先到「人格」页启用并同步人格，以及它所属的世界观。"
      />
      <el-alert v-if="personaError" :title="personaError" data-testid="npc-persona-error" type="error" :closable="false" class="alert" />
      <el-alert v-if="personaHint" :title="personaHint" data-testid="npc-persona-hint" type="success" :closable="false" class="alert" />

      <div class="persona-row">
        <el-select
          v-model="personaValue"
          clearable
          filterable
          :loading="personaLoading"
          placeholder="选择已启用且已同步的有效人格；留空 = 解绑"
          class="persona-select"
          data-testid="npc-persona-select"
        >
          <el-option
            v-for="p in personaOptions"
            :key="p.personaId"
            :label="`${p.personaName}（${p.worldviewName ?? p.worldviewId}）`"
            :value="p.personaId"
          />
        </el-select>
        <el-button type="primary" :loading="personaSaving" data-testid="npc-persona-save" @click="savePersona">
          保存人格绑定
        </el-button>
        <el-button :loading="personaLoading" data-testid="npc-persona-refresh" @click="loadPersona">刷新</el-button>
      </div>
    </el-card>

    <!--
      复制授权（批次 36 · 契约 §43 / D61）：
      卡主自复制不占授权；授权是**一次性同组授权**（复制成功 → USED + usedAt，可再次授权复用同一行）。
      列表只对卡主开放；被授权者从 NPC 列表页的「可复制的 NPC」入口复制。
    -->
    <el-card v-if="detail && !isFixedBuilding" data-testid="npc-share-card">
      <template #header>
        <div class="head">
          <span>复制授权（一次性）</span>
          <div class="copy-actions">
            <el-button
              type="primary"
              :loading="copyActing"
              data-testid="npc-copy-self"
              @click="copySelf"
            >
              复制我的 NPC
            </el-button>
          </div>
        </div>
      </template>

      <el-alert
        type="info"
        :closable="false"
        class="alert"
        title="卡主可直接「复制我的 NPC」（不占授权、不消耗次数）。授权只给同组店家：对方在 NPC 列表页的「可复制的 NPC」里复制一次，复制成功该授权即变「已使用」；用掉后可再次授权（复用同一条记录）。复制 = 全卡复制（身份 / 数值 / 持有物品 / 天赋 / 技能），副本名固定加「（副本）」。"
      />
      <el-alert
        v-if="copyError"
        data-testid="npc-copy-error"
        :title="copyError"
        type="warning"
        :closable="false"
        class="alert"
      />

      <div class="share-row">
        <el-input
          v-model="shareToUserId"
          placeholder="被授权店家的用户ID（必须同组）"
          class="w300"
          data-testid="npc-share-to"
        />
        <el-button type="primary" :loading="shareActing" data-testid="npc-share-submit" @click="doShare">
          授权
        </el-button>
        <el-button :loading="sharesLoading" data-testid="npc-shares-refresh" @click="loadShares">刷新</el-button>
      </div>

      <el-alert
        v-if="sharesError"
        data-testid="npc-share-error"
        :title="sharesError"
        type="warning"
        :closable="false"
        class="alert share-error"
      />

      <el-table v-loading="sharesLoading" :data="shares" border class="table" data-testid="npc-share-table">
        <el-table-column label="被授权店家" min-width="290">
          <template #default="{ row }">
            <CopyableIdText :value="row.toUserId" testid="npc-share-row-to" name="被授权店家ID" />
          </template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag
              size="small"
              :type="row.status === 'ACTIVE' ? 'success' : row.status === 'USED' ? 'warning' : 'info'"
              data-testid="npc-share-row-status"
            >
              {{ dict.label('CHARACTER_SHARE_STATUS', row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="已使用时间" width="170">
          <template #default="{ row }">
            <span data-testid="npc-share-row-usedat">{{ fmt(row.usedAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="授权时间" width="170">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="授权ID" min-width="290">
          <template #default="{ row }">
            <CopyableIdText :value="row.shareId" name="授权ID" />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="100" fixed="right">
          <template #default="{ row }">
            <el-button
              link
              type="danger"
              :disabled="shareActing"
              data-testid="npc-share-revoke"
              @click="doRevoke(row)"
            >
              撤回
            </el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="还没有授权给任何店家（卡主自复制不需要授权）" />
        </template>
      </el-table>
    </el-card>

    <!--
      物品与装备面板（批次 18 · 契约 §26.3 / §26.5）：**卡主 = 店家**才用得上，只挂在 NPC 详情页。
      2026-11-14 用户口径：从「页面最下面的内嵌列表」改成右上角按钮 + 弹窗；面板本身（含 testid）不变。
      `character-kind="NPC"`（批次 24 · §31.5）：NPC 卡保留「加物品」入口、卸下回背包、移除 = 丢弃。
    -->
    <el-dialog
      v-model="itemsVisible"
      :title="`持有物品：${detail?.characterName ?? ''}`"
      width="1080px"
      top="6vh"
      destroy-on-close
      data-testid="npc-items-dialog"
    >
      <CharacterItemsPanel
        v-if="itemsVisible && detail"
        :character-id="characterId"
        character-kind="NPC"
        :character-name="detail.characterName ?? ''"
        @changed="onItemsChanged"
      />
    </el-dialog>

    <!--
      天赋 / 技能面板（批次 30 · §37.3 / §37.6）：与玩家侧「我的角色卡」共用 CharacterAbilitiesPanel。
      `v-if="abilitiesVisible"` 是行为要求：关闭即卸载，再打开重新拉取（不展示陈旧行）。
    -->
    <el-dialog
      v-model="abilitiesVisible"
      :title="`天赋 / 技能：${detail?.characterName ?? ''}`"
      width="1080px"
      top="6vh"
      destroy-on-close
      data-testid="npc-abilities-dialog"
      @closed="reloadEffectiveAttrs"
    >
      <!-- 面板成功后发 `changed` → 本页重拉有效属性（§40.6：授予 / 禁用 / 装配 / 拆下后即更新） -->
      <CharacterAbilitiesPanel
        v-if="abilitiesVisible"
        :character-id="characterId"
        :character-name="detail?.characterName ?? ''"
        @changed="reloadEffectiveAttrs"
      />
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
.alert {
  margin-bottom: 12px;
}
.meta {
  margin-bottom: 16px;
}
/* 批次 86（D108）：行动点口径注释；紧跟在资源点描述列表之后 */
.action-point-note {
  display: block;
  margin-bottom: 16px;
}
/*
 * 批次 100（2026-11-15 用户要求 2 / 3）：六个上限合并成一个区块。
 * - `.cap-block` 是整块；标签格用一个浅底色，让「标签 + ?」这一列与数值列一眼分开；
 * - `.cap-help` 是「?」图标：圆形、低对比、悬浮变主色，`cursor: help` 给出「可悬浮」的提示；
 *   用 `<span>` 不用图标库（项目没装 `@element-plus/icons-vue`，见 frontend/package.json）。
 */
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
/* 立绘大图：128px 正方形，跟棋盘上的 1:1 立绘同比例 */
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
/* 批次 101（契约 §93.3）：已装备六槽区；与「编辑数值」区之间靠 divider 分隔 */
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
.transfer {
  display: flex;
  align-items: center;
  gap: 8px;
}
.copy-actions {
  display: inline-flex;
  gap: 8px;
}
.share-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.persona-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.persona-select {
  width: 320px;
}
.share-error {
  margin-top: 12px;
}
.table {
  width: 100%;
  margin-top: 12px;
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
/* 批次 95（契约 §88.3）：数值编辑区 —— 与「我的角色卡」建卡表单同一套排布，少一处各写一份 */
.inline {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.numbers-edit {
  margin-bottom: 16px;
}
.attrs {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.attr {
  display: flex;
  align-items: center;
  gap: 10px;
}
.attr-label {
  width: 40px;
  color: var(--el-text-color-regular);
}
.attr-input {
  width: 160px;
}
.attr-meta {
  white-space: nowrap;
}
.race-note {
  display: block;
}
.points-summary {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.points-over {
  color: var(--el-color-danger);
  font-weight: 600;
}
</style>

<!--
  悬浮提示的内容是 teleport 到 body 里的，`<style scoped>` 选不到它，所以这一块**不加 scoped**。
  类名带 `cap-rule-` 前缀，不会和页面其它样式撞。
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
