<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { assetDefaults, itemApi, skillApi } from '../../api/endpoints'
import { auth } from '../../stores/auth'
import { dict } from '../../stores/dict'
import ImageUploadField from '../../components/common/ImageUploadField.vue'
import ListPagination from '../../components/common/ListPagination.vue'
import AbilityEffectRows from '../../components/ability/AbilityEffectRows.vue'
import AbilityBuffRows from '../../components/ability/AbilityBuffRows.vue'
import AbilityPriceDialog from '../../components/ability/AbilityPriceDialog.vue'
import AbilityGrantToPlayersDialog from '../../components/ability/AbilityGrantToPlayersDialog.vue'
import { useClientPagination } from '../../composables/useClientPagination'
import {
  abilityErrText,
  buffsSummaryOf,
  buffRowsOfView,
  effectsLabelOf,
  effectsPayload,
  firstStrikeOf,
  skillCostText,
  reviveEffectOf,
  skillBuffsPayload,
  statusCodeLabel,
  statusTagOf,
  validateBuffRows,
  validateEffects,
  type BuffFormRow,
  type EffectFormRow
} from '../../components/ability/abilityShared'
import type { ItemView, SaveSkillCostItem, SaveSkillRequest, SkillCostView, SkillView } from '../../api/types'

/**
 * 技能定义（`docs/接口契约.md` **§36.3 / §36.5**，-a；**§68.3 / §68.9** 提级为独立页）。
 *
 * 本页是「基础数据维护」页第五页签的**整段搬出**（不是复制）：原来那一段的 script 状态、方法与
 * template 已从 `admin/BaseDataView.vue` 删除，那页现在只剩五个页签。搬出来是为了让**店家**能维护
 * 技能定义（`/admin/base-data` 是 `adminOnly`，店家进不去）。
 *
 * 口径（照抄契约，别在页面里另解释）：
 * 1. **归属与写权限**（§68.3，与物品定义 §53.3 同形）：新建时 `creator_id` 由服务端按令牌填
 *    （请求体里没有这一项）；改 / 启停要求 `creator_id = 调用者`，管理员放行，否则 `40302`；
 *    `creatorId = null` 的历史技能**只有管理员**能维护。所以行内「编辑 / 停用 / 启用 / 定价」
 *    只在 `isAdmin || creatorId === 我的 userId` 时显示（**显示层**收窄，防线在后端）。
 * 2. **列表按组过滤**（§68.4）：店家看到「自己建的 ∪ 历史 ∪ 同组店家建的」，管理员看全部。
 *    列表 = 启用 ∪ 停用（`list()` 与 `listDisabled()` 按 `skillId` 合并去重）——停用项必须留在维护
 *    列表里，否则没有「启用」入口（§36.1 没有删除端点）。
 * 3. **新建恒 `status = ENABLED`**；`PUT` **整体替换**（可空字段传 null = 清空、`effects` 不传 = 清空），
 *    **不收 `status`**（启停走独立端点、幂等）；**没有删除**。
 * 4. **技能没有等级**（契约 **§107**，批次 115）：`skillLevel` 已从定义 / 保存请求 / 角色技能行三处删除，
 *    「等级上限取类型字典项 `num_value`」的逻辑**整段删除**（类型下拉也不再显示等级上限）。
 *    取而代之的是**技能基础伤害** `damageValue`（0~999 的整数，缺省 0）：它只在战役内的
 *    「**技能伤害**」行动（`SKILL_DAMAGE`）生效，「施放技能」（`SKILL_CAST`）**不产伤害**。
 *    **消耗明细**（§39.6）是多条行、类型取字典 `SKILL_COST_TYPE`；增益回合 0~99（0 = 不产生增益）；
 *    释放距离 **0~99**（**空 = 1**，后端口径；批次 80 起下界放开，见第 9 条）。
 * 5. **图标**（默认素材通用规则 §25 R3 / R4 / R5）：表单恒带 1:1 图标控件，**空串 = 用默认技能图标**
 *    （默认图地址绝不写进表单，否则保存一次就固化成自定义值）；列表显示服务端算出的生效值 + 「默认」角标。
 * 6. **定价在行内**（§68.9）：每行「定价」按钮打开价格弹窗（货币下拉只列 `is_currency = 1` 的启用物品 +
 *    单价 + 已有价格行 + 上架 / 下架）。
 * 7. **复活效果**（契约 **§75.2 / §75.3**，业务规则 **§32 R4**）：`reviveEffect` 取 **0 / 1**，
 *    缺省 0（关）；列表里开着的行挂「复活」标签。语义是「生命值归 0 的角色只能被拥有复活效果的
 *    技能 / 物品加血」——技能当前没有加血路径，这一列在技能上只落库 / 可维护（契约 §75.6），
 *    不影响技能施放与属性增益。
 * 8. **作用距离**（契约 **§76.2 / §76.5**，业务规则 **§33 R1**）：`effectRange` 取 **0~99** 的整数，
 *    缺省 0；语义 = 以**释放点**为中心的**切比雪夫距离地图格**，**0 = 只作用释放点那一格**。
 *    列表加「作用距离」列；表单恒显式提交（`PUT` 整体替换，缺省发 0）。
 * 9. **释放距离放开到 0**（契约 **§77.2 / §77.5**，业务规则 **§34 R1**，批次 80 / 待办 D101）：
 *    `useRange` 从 **1~99** 改为 **0~99**，空 / null 仍是 1（**0 是合法值，不是「空」**）。
 *    `useRange = 0` 的语义 = **只可以作用于自身**：目标只能是施放者本人、释放点只能是施放者所在格
 *    （距离 0 恒合法），任何距离 ≥ 1 的释放点 / 目标都被后端 `40949` 拦下。
 *    它与上面的「作用距离」**互不否决**：`useRange = 0` + `effectRange > 0` 时目标仍只有自己，
 *    但作用集合照样以自己所在格为中心扩散。
 *    本页因此**不能**把 0 当 falsy（禁止 `if (!form.useRange)` / `form.useRange || 1`）——
 *    `null` / `undefined` 才是「空」；`?? 1` 只在 null / undefined 生效，可以保留。
 * 10. **增减益行**（契约 **§78.2**，业务规则契约 **§35 R1**，批次 81 / D102）：技能可挂零个及以上
 *    「增减益行」（增减益定义 + 作用回合数 + 作用对象：自身 / 被施放对象）。`buffs` 读写都嵌在既有
 *    `POST` / `PUT` 里（没有独立端点），`PUT` 是**整体替换**（空数组 = 清空全部行，所以每次显式提交）。
 *    前端先拦：行数 ≤ 50、同一增减益 + 同一作用对象不能重复、**被动技能的行只允许自身**
 *    （作用回合显示「无限」，提交 `-1`；不给输入框）。编辑回显以 `GET /api/skills/{id}` 的 `buffs`
 *    为权威值（列表行可能不含子表）。
 * 11. **数量口径**（契约 **§107**）：每条消耗行多一个 `amountMode`（字典 `SKILL_COST_MODE`：
 *    `FIXED` 固定数量 / `PERCENT` 按上限比例，**可空、缺省 `FIXED`**）。`PERCENT` **只有**
 *    `HEALTH`（生命值）/ `SPIRIT`（精神值）允许，此时 `costAmount` 是 **1~100 的百分比**；
 *    `FIXED` 仍是 1~999。物品行恒 `FIXED`（不给口径下拉）。
 * 12. **类型与消耗联动**（契约 **§107**，后端 `40000` 口径）：`PASSIVE` **不得有消耗**
 *    （整块消耗区隐藏、显示提示、提交 `costs = []`）；非 `PASSIVE`（主动）**必须至少一条**，
 *    前端先拦；从被动切到主动且一行都没有时**自动补一行**。
 *
 * 路由：`/skills`，`meta.shopOnly`（店家 / 管理员可进；玩家敲 URL 会被守卫挡回玩家首页）。
 */

const isAdmin = computed(() => auth.isAdmin.value)
/** 当前登录用户的 `user_id`（§68.3：归属判定用它，不是登录名）。 */
const myUserId = computed(() => auth.state.user?.userId ?? '')

/**
 * 行操作可见性（§68.3 / §68.9）：`isAdmin || skill.creatorId === 当前用户 userId`。
 *
 * `creatorId` 为 `null` = 本批之前创建的历史技能 → **只有管理员**能维护（店家看到「无权维护」）。
 * 这是**显示层**的收窄，真正的防线在后端（§68.3 判序：存在 → 归属 → 字段）。
 */
function canManage(row: { creatorId: string | null }): boolean {
  if (isAdmin.value) {
    return true
  }
  return row.creatorId !== null && row.creatorId !== '' && row.creatorId === myUserId.value
}

// ---------- 字典 ----------

const skillTypeItems = computed(() => dict.items('SKILL_TYPE'))
/** 消耗类型（契约 §39.6）：字典 `SKILL_COST_TYPE`。 */
const costTypeItems = computed(() => dict.items('SKILL_COST_TYPE'))
/** 物品消耗「按类型」时用的字典（契约 §39.6）：`ITEM_TYPE`。 */
const itemTypeItems = computed(() => dict.items('ITEM_TYPE'))
/**
 * 数量口径下拉（契约 **§107**）：中文取字典 `SKILL_COST_MODE`（`FIXED` 固定数量 / `PERCENT` 按上限比例）。
 * 字典没加载时兜底成这两项（不让用户在没字典的环境里失去「按上限比例」这个能力）。
 */
const costModeOptions = computed<{ value: string; label: string }[]>(() => {
  const items = dict.items('SKILL_COST_MODE')
  if (items.length > 0) {
    return items.map((item) => ({ value: item.itemCode, label: item.itemLabel }))
  }
  return [
    { value: 'FIXED', label: '固定数量' },
    { value: 'PERCENT', label: '按上限比例' }
  ]
})
/** 物品消耗「按具体物品」的候选：物品库启用物品（`itemApi.list()` 默认只返回启用项）。 */
const enabledItems = ref<ItemView[]>([])

// ---------- 列表 ----------

const skills = ref<SkillView[]>([])
const loading = ref(false)
const listError = ref('')
/** 正在启用 / 停用的那一行（防连点）。 */
const actingId = ref('')

/** 列表「消耗」列：多条明细用「、」连接（与详情 / 战斗面板同一口径，契约 §39.6）。 */

const rowViews = computed(() =>
  skills.value.map((s) => ({
    ...s,
    /** §68.9：这一行能不能改 / 启停 / 定价（`isAdmin || creatorId === 我的 userId`）。 */
    manageable: canManage(s),
    typeLabel: dict.label('SKILL_TYPE', s.skillType),
    statusLabel: statusCodeLabel(s.status),
    statusTag: statusTagOf(s.status),
    isEnabled: s.status === 'ENABLED',
    /**
     * 技能基础伤害（契约 §107）：0~999 的整数，读侧已把历史 NULL 归一成 0，
     * 所以列表恒显示数字（不再有「—」，因为 0 是真实值 = 不产伤害）。
     */
    damageText: String(s.damageValue ?? 0),
    costText: skillCostText(s.costs),
    /** 增益持续回合（§39.2）：0 / 空 = 不产生增益。 */
    buffRoundsText: s.buffDurationRounds && s.buffDurationRounds > 0 ? String(s.buffDurationRounds) : '—',
    /**
     * 冷却时长（回合）：0 / null = 可连续施放（不是「空」），列表显示 `0`——
     * 与「伤害」列同一口径，0 是真实值，不能显示「—」。
     */
    cooldownText: String(s.cooldownRounds ?? 0),
    /**
     * 释放距离（§59.1 / §77.2，批次 80 起 0~99）：空 / null = 1（后端归一），显示「—」表示按默认 1 格；
     * **0 是真实值不是「空」**（0 = 只可以作用于自身），必须显示 `0` 而不是「—」。
     */
    useRangeText: s.useRange === null || s.useRange === undefined ? '—' : String(s.useRange),
    /**
     * 作用距离（§76.2 / §76.5）：0~99；读侧后端把 NULL 归一成 0，所以 **0 是真实值不是「空」**
     * （0 = 只作用释放点那一格），列表显示 `0` 而不是「—」，与列头「作用距离」语义一致。
     */
    effectRangeText:
      typeof s.effectRange === 'number' && Number.isFinite(s.effectRange) ? String(s.effectRange) : '0',
    /** 范围类型（契约 §109）：读侧恒有值（历史行按作用距离推断），列表只显示中文。 */
    rangeTypeText: s.rangeType === 'AREA' ? '范围' : '单体',
    /** 复活效果（契约 §75.2）：0 = 无（缺省）/ 1 = 有；列表只给开着的行挂「复活」标签。 */
    reviveEffectOn: reviveEffectOf(s.reviveEffect) === 1,
    effectsText: effectsLabelOf(s.effects, s.effectDesc),
    /**
     * 增减益行摘要（契约 §78.2 列表列）：`2 条：回血（无限）、中毒`；无行 = `—`。
     * 无限回合（`-1`，被动技能自身行）在名称后标「无限」（业务规则 §35 R8）。
     */
    buffsText: buffsSummaryOf(s.buffs)
  }))
)

const { currentPage, pageSize, total, pagedRows, resetPage } = useClientPagination(rowViews)

/** 启用 ∪ 停用，按 `skillId` 去重合并（维护列表要含停用项，§36.3）。 */
async function load(): Promise<void> {
  if (!auth.isShop.value) {
    // 玩家不白跑一次必然 40300 的请求（路由守卫本来就会先挡下）
    skills.value = []
    return
  }
  loading.value = true
  listError.value = ''
  try {
    const [enabled, disabled] = await Promise.all([skillApi.list(), skillApi.listDisabled()])
    const merged = new Map<string, SkillView>()
    for (const s of [...(enabled ?? []), ...(disabled ?? [])]) {
      if (s?.skillId && !merged.has(s.skillId)) {
        merged.set(s.skillId, s)
      }
    }
    skills.value = Array.from(merged.values())
  } catch (e) {
    skills.value = []
    listError.value = abilityErrText(e)
  } finally {
    loading.value = false
  }
}

// ---------- 建 / 改（同一张弹窗）----------

/**
 * 一条消耗行的表单状态（契约 §39.6 / §107）：类型 + 数量口径 + 数量；
 * `ITEM` 行再选「具体物品 / 物品类型」之一。
 */
interface CostFormRow {
  costType: string
  /** 数量口径（字典 `SKILL_COST_MODE`，§107）：`FIXED` 固定数量 / `PERCENT` 按上限比例。 */
  amountMode: 'FIXED' | 'PERCENT'
  costAmount: number | undefined
  /** `ITEM` = 具体物品 / `TYPE` = 物品类型（只在 `costType = ITEM` 时有意义）。 */
  itemMode: 'ITEM' | 'TYPE'
  itemId: string
  itemType: string
}

interface SkillForm {
  skillName: string
  skillDesc: string
  effectDesc: string
  skillType: string
  /**
   * **技能基础伤害**（契约 **§107**）：0~999 的整数，缺省 0（表单用 0 而不是 `undefined`，
   * 因为「没填」与「0 伤害」是同一个含义，`PUT` 整体替换时直接发 0）。
   */
  damageValue: number
  /** 消耗明细（契约 §39.6）：主动技能至少一条；被动技能恒为空（`PUT` 整体替换，每次显式提交）。 */
  costs: CostFormRow[]
  costDesc: string
  /** 增益持续回合（§39.2 / §39.7）：0~99，0 = 不产生增益。 */
  buffDurationRounds: number | undefined
  /**
   * **技能冷却时长（回合）**：0~99 的整数，缺省 0（表单用 0 而不是 `undefined`，
   * 因为「没填」与「0 = 可连续施放」是同一个含义，`PUT` 整体替换时直接发 0）。
   */
  cooldownRounds: number
  /**
   * **技能释放距离**（§59.1 / §59.2，批次 80 起 §77.2）：**0~99** 的整数；**空 = 1**（后端口径）。
   * 表单用 `undefined` 表示「空」，提交时显式 `null`（`PUT` 整体替换，漏字段会退回 1）。
   * **0 是合法值**（0 = 只可以作用于自身），只有 `undefined` / `null` 才算「没填」。
   */
  useRange: number | undefined
  /**
   * **作用距离**（契约 **§76.2 / §76.5**，业务规则 **§33 R1**）：`0~99` 的整数，缺省 0。
   * 语义 = 以释放点为中心的切比雪夫距离（格），**0 = 只作用释放点那一格**。
   * 与 `useRange`（释放距离，批次 80 起 0~99、空 = 1、0 = 只可以作用于自身）不是一回事，两者互不影响。
   */
  effectRange: number
  /**
   * **范围类型**（契约 §109）：`SINGLE` 单体 / `AREA` 范围。
   * 单体技能的作用距离恒为 0，且只能选角色作为施放目标；范围技能可选地图格或角色作为施放点。
   */
  rangeType: string
  /**
   * **技能图标**（默认素材通用规则 §25 R3 / R5）：**空串 = 用默认技能图标**
   * （与 `SkillView.iconUrl` 的生效值不是一回事）。
   *
   * 表单里绝不存默认图地址（`ImageUploadField` 头注释第 2 条）：一旦把默认图写进这里，
   * 用户保存一次就把它固化成了自定义值，以后换默认图历史技能不跟着变。
   */
  iconUrl: string
  /** 必然先手（§52.2）：0 = 不声明（缺省）/ 1 = 声明。 */
  firstStrike: number
  /** 复活效果（契约 §75.2 / §75.3）：0 = 无（缺省）/ 1 = 有；提交与回显都折成 0/1。 */
  reviveEffect: number
  effects: EffectFormRow[]
  /**
   * **增减益行**（契约 **§78.2**，批次 81）：一行 = 增减益 + 作用回合数 + 作用对象。
   * 独立于 `effects`（旧属性效果行）；`PUT` 整体替换，所以提交时**始终显式带 `buffs`**（空数组 = 清空）。
   */
  buffs: BuffFormRow[]
}

const dialogVisible = ref(false)
const editingId = ref('')
const saving = ref(false)
const formError = ref('')
const form = reactive<SkillForm>({
  skillName: '',
  skillDesc: '',
  effectDesc: '',
  skillType: '',
  damageValue: 0,
  costs: [],
  costDesc: '',
  buffDurationRounds: 0,
  // 冷却时长缺省 0（可连续施放；PUT 整体替换，缺省就显式发 0）
  cooldownRounds: 0,
  useRange: undefined,
  // 作用距离缺省 0（契约 §76.5：0 = 只作用释放点那一格）
  effectRange: 0,
  // 范围类型缺省单体（契约 §109：新建默认单体；改范围后再放开作用距离）
  rangeType: 'SINGLE',
  iconUrl: '',
  firstStrike: 0,
  reviveEffect: 0,
  effects: [],
  // 增减益行：无行 = 空数组（契约 §78.2：读侧不返回 null；PUT 整体替换时显式提交空数组 = 清空）
  buffs: []
})

const dialogTitle = computed(() => (editingId.value === '' ? '新建技能' : '编辑技能'))
/** 技能类型 = 被动（契约 §78.2 校验第 7 条：增减益行只允许自身 + 无限回合；§40.4：被动不得施放）。 */
const isPassive = computed(() => form.skillType === 'PASSIVE')

/** 契约 §109：切回「单体」时作用距离归 0（单体技能不允许作用距离 > 0）。 */
function onRangeTypeChange(value: string): void {
  if (value === 'SINGLE') {
    form.effectRange = 0
  }
}

// 契约 §109：填了作用距离 > 0 就自动切到「范围」——单体不允许 > 0，
// 这样用户先填数也不会在提交时被拦；也避免「作用距离输入被锁住」这种需要先理解规则的交互。
watch(
  () => form.effectRange,
  (value) => {
    if (typeof value === 'number' && value > 0 && form.rangeType === 'SINGLE') {
      form.rangeType = 'AREA'
    }
  }
)

function resetForm(): void {
  form.skillName = ''
  form.skillDesc = ''
  form.effectDesc = ''
  form.skillType = ''
  // 伤害缺省 0（契约 §107：缺省 = 0，PUT 整体替换就显式发 0）
  form.damageValue = 0
  form.costs = []
  // 类型切换的「上一值」跟着表单复位（否则新建时会被上一张弹窗的类型带偏）
  lastSkillType = ''
  form.costDesc = ''
  form.buffDurationRounds = 0
  // 冷却时长缺省 0（可连续施放）
  form.cooldownRounds = 0
  form.useRange = undefined
  // 作用距离缺省 0（契约 §76.5；PUT 整体替换，缺省就显式发 0）
  form.effectRange = 0
  // 范围类型缺省单体（契约 §109）
  form.rangeType = 'SINGLE'
  // 空串 = 用默认技能图标（默认图地址不进表单，见 `SkillForm.iconUrl` 的注释）
  form.iconUrl = ''
  form.firstStrike = 0
  // 复活效果缺省关（契约 §75.3：缺省 0）
  form.reviveEffect = 0
  form.effects = []
  // 增减益行缺省空（契约 §78.2：无行 = 空数组；PUT 整体替换，空数组 = 清空）
  form.buffs = []
  formError.value = ''
}

/**
 * 从视图取**自定义**图标（默认素材通用规则 §25 R4）：`iconIsDefault = true` → 空串。
 *
 * 回填不能直接用 `iconUrl`（生效值）：那会把服务端补的默认图标当成用户填的值，
 * 保存一次就固化下来，以后换默认图历史技能不跟着变（与天赋页 `customIconOf` 同一条理由，§25 R3）。
 */
function customIconOf(row: SkillView): string {
  return row.iconIsDefault ? '' : (row.iconUrl ?? '')
}

// ---------- 消耗明细（契约 §39.6）----------

/** 契约 §39.6：`costs` 最多 20 行。 */
const MAX_COST_ROWS = 20

function newCostRow(): CostFormRow {
  return {
    costType: '',
    amountMode: 'FIXED',
    costAmount: 1,
    itemMode: 'ITEM',
    itemId: '',
    itemType: ''
  }
}

function addCostRow(): void {
  if (form.costs.length >= MAX_COST_ROWS) {
    formError.value = `消耗行最多 ${MAX_COST_ROWS} 条`
    return
  }
  form.costs.push(newCostRow())
}

function removeCostRow(index: number): void {
  form.costs.splice(index, 1)
}

/** §107：只有生命值（`HEALTH`）/ 精神值（`SPIRIT`）允许「按上限比例」，物品行恒固定数量。 */
function supportsPercent(row: CostFormRow): boolean {
  return row.costType === 'HEALTH' || row.costType === 'SPIRIT'
}

/** 数量上限按口径取值（§107）：`PERCENT` 1~100（百分比）、`FIXED` 1~999。 */
function costAmountMax(row: CostFormRow): number {
  return row.amountMode === 'PERCENT' ? 100 : 999
}

/** 数量夹回当前口径的合法区间（点按有 min / max 管着，手输和切口径后要再兜一次）。 */
function clampCostAmount(row: CostFormRow): void {
  const amount = row.costAmount
  if (amount === undefined || amount === null || !Number.isFinite(amount)) {
    row.costAmount = 1
    return
  }
  row.costAmount = Math.min(costAmountMax(row), Math.max(1, Math.trunc(amount)))
}

/** 口径切换（§107）：切到 `PERCENT` 时只有生命值 / 精神值合法，其它类型强制回 `FIXED`。 */
function onCostModeChange(row: CostFormRow): void {
  if (!supportsPercent(row)) {
    row.amountMode = 'FIXED'
  }
  clampCostAmount(row)
}

/** 类型变化：非 `ITEM` 行必须清掉物品定位（后端对非 ITEM 带 itemId / itemType 回 40000）。 */
function onCostRowTypeChange(row: CostFormRow): void {
  if (row.costType !== 'ITEM') {
    row.itemId = ''
    row.itemType = ''
  }
  // §107：换到生命值 / 精神值以外的类型时，「按上限比例」不再合法 → 回到固定数量
  if (!supportsPercent(row)) {
    row.amountMode = 'FIXED'
  }
  clampCostAmount(row)
}

/** 重复行判据与后端同口径：同一 `(costType, itemId, itemType)` 只能出现一次。 */
function costRowKey(row: CostFormRow): string {
  if (row.costType !== 'ITEM') {
    return row.costType
  }
  return row.itemMode === 'ITEM'
    ? `${row.costType}|${row.itemId}`
    : `${row.costType}|${row.itemType}`
}

/**
 * 消耗行校验（镜像契约 §39.6 / §107 的 40000 口径）：类型必填、数量按口径 1~999 / 1~100、
 * `PERCENT` 只有生命值 / 精神值、ITEM 二选一、不重复、≤ 20 行。
 */
function validateCostRows(): string {
  if (form.costs.length > MAX_COST_ROWS) {
    return `消耗行最多 ${MAX_COST_ROWS} 条，当前 ${form.costs.length} 条`
  }
  const seen = new Set<string>()
  for (const [index, row] of form.costs.entries()) {
    const no = index + 1
    if (!row.costType) {
      return `第 ${no} 条消耗没选类型（取字典 SKILL_COST_TYPE）`
    }
    // §107：口径与类型联动（后端口径同序：先判类型允不允许 PERCENT，再判数量区间）
    if (row.amountMode === 'PERCENT' && !supportsPercent(row)) {
      return `第 ${no} 条消耗只有生命值 / 精神值能「按上限比例」（PERCENT）：当前类型 ${row.costType}`
    }
    const amount = row.costAmount
    const max = costAmountMax(row)
    if (
      amount === undefined ||
      amount === null ||
      !Number.isInteger(amount) ||
      amount < 1 ||
      amount > max
    ) {
      return row.amountMode === 'PERCENT'
        ? `第 ${no} 条消耗的比例必须是 1~100 的整数（按上限比例）：实际 ${JSON.stringify(amount)}`
        : `第 ${no} 条消耗的数量必须是 1~999 的整数：实际 ${JSON.stringify(amount)}`
    }
    if (row.costType === 'ITEM') {
      if (row.itemMode === 'ITEM') {
        if (!row.itemId) {
          return `第 ${no} 条物品消耗没选具体物品（物品库启用物品）`
        }
      } else if (!row.itemType) {
        return `第 ${no} 条物品消耗没选物品类型（字典 ITEM_TYPE）`
      }
    } else if (row.itemId || row.itemType) {
      return `第 ${no} 条消耗不是物品类型，不能指定 itemId / itemType`
    }
    const key = costRowKey(row)
    if (seen.has(key)) {
      return `第 ${no} 条消耗与前面的行重复（同一类型 + 同一物品）`
    }
    seen.add(key)
  }
  // （契约 §112 / 批次 119）不允许只消耗物品：物品消耗必须伴随至少一条其它类型消耗。
  const hasItemCost = form.costs.some((row) => row.costType === 'ITEM')
  const hasNonItemCost = form.costs.some((row) => !!row.costType && row.costType !== 'ITEM')
  if (hasItemCost && !hasNonItemCost) {
    return '技能消耗不能只有物品：有物品消耗时必须同时有至少一条其它类型消耗（生命值 / 精神值 / 职业点 / 心灵点）'
  }
  return ''
}

/** 编辑回显：详情接口的 `costs` 是权威值（按 `sortNo` 升序）。 */
function costRowsOfView(costs: SkillCostView[] | null | undefined): CostFormRow[] {
  return [...(costs ?? [])]
    .sort((a, b) => (a.sortNo ?? 0) - (b.sortNo ?? 0))
    .map((cost) => ({
      costType: cost.costType,
      // §107：读侧空值已归一成 FIXED；只有生命值 / 精神值的 PERCENT 才回显成比例（其它类型按固定数量编辑）
      amountMode:
        cost.amountMode === 'PERCENT' && (cost.costType === 'HEALTH' || cost.costType === 'SPIRIT')
          ? ('PERCENT' as const)
          : ('FIXED' as const),
      costAmount: cost.costAmount ?? 1,
      itemMode: cost.itemId ? 'ITEM' : cost.itemType ? 'TYPE' : 'ITEM',
      itemId: cost.itemId ?? '',
      itemType: cost.itemType ?? ''
    }))
}

/**
 * 提交载荷：每行都带类型 + **数量口径**（§107，固定数量也显式发 `FIXED`）+ 数量；
 * **只有 ITEM 行**才带 itemId 或 itemType（二选一），物品行恒 `FIXED`。
 */
function costPayload(rows: CostFormRow[]): SaveSkillCostItem[] {
  return rows.map((row) => {
    const payload: SaveSkillCostItem = {
      costType: row.costType,
      amountMode: row.amountMode === 'PERCENT' && supportsPercent(row) ? 'PERCENT' : 'FIXED',
      costAmount: Number(row.costAmount ?? 0)
    }
    if (row.costType === 'ITEM') {
      if (row.itemMode === 'ITEM') {
        payload.itemId = row.itemId
      } else {
        payload.itemType = row.itemType
      }
    }
    return payload
  })
}

/** 物品消耗的候选（具体物品）：物品库启用物品，label 用 `itemName`（契约 §39.6）。 */
async function loadEnabledItems(): Promise<void> {
  try {
    enabledItems.value = (await itemApi.list()) ?? []
  } catch {
    // 物品库读不到不该挡住技能维护：物品下拉为空，用户改天再选（保存时后端仍会判）
    enabledItems.value = []
  }
}

function openCreate(): void {
  editingId.value = ''
  resetForm()
  dialogVisible.value = true
}

/**
 * 编辑：先按列表行回填（让弹窗立刻有内容），再**按 id 现查详情**覆盖成权威值。
 *
 * 为什么要查详情（照 `ItemListView.openEdit` 的既有做法）：列表行不保证带全子表——
 * 本批新增的增减益行（契约 §78.2 `buffs`）只有 `GET /api/skills/{id}` 是权威真值，
 * 拿列表行回填会把「有增减益行」显示成「没有」，用户保存一次就整体替换成空数组。
 */
async function openEdit(row: SkillView): Promise<void> {
  editingId.value = row.skillId
  resetForm()
  form.skillName = row.skillName
  form.skillDesc = row.skillDesc ?? ''
  form.effectDesc = row.effectDesc ?? ''
  form.skillType = row.skillType
  lastSkillType = row.skillType
  // §107：伤害缺省 0（读侧已把历史 NULL 归一成 0，这里再兜一层）
  form.damageValue = Number(row.damageValue ?? 0)
  form.costs = costRowsOfView(row.costs)
  form.costDesc = row.costDesc ?? ''
  form.buffDurationRounds = row.buffDurationRounds ?? 0
  // 冷却时长：读侧历史 NULL 按 0 回显（0 = 可连续施放；这里再兜一层）
  form.cooldownRounds = Number(row.cooldownRounds ?? 0)
  // §59.1 / §77.2：空 / null = 1（后端归一），表单用 undefined 表示「空」；
  // `?? undefined` 只在 null / undefined 生效，**0 会原样回显**（0 = 只可以作用于自身）
  form.useRange = row.useRange ?? undefined
  // §76.2：读侧后端已把 NULL 归一成 0；这里再兜一层，避免旧后端缺字段时表单变 undefined
  form.effectRange = typeof row.effectRange === 'number' && Number.isFinite(row.effectRange) ? row.effectRange : 0
  // 契约 §109：读侧恒有值；只有 AREA 才算范围，其余按单体回填
  form.rangeType = row.rangeType === 'AREA' ? 'AREA' : 'SINGLE'
  form.iconUrl = customIconOf(row)
  form.firstStrike = firstStrikeOf(row.firstStrike)
  // 复活效果（契约 §75.2）：后端读侧把 NULL 归一成 0，这里再折一次 0/1 回填
  form.reviveEffect = reviveEffectOf(row.reviveEffect)
  form.effects = (row.effects ?? []).map((e) => ({ attrCode: e.attrCode, numValue: e.numValue }))
  form.buffs = buffRowsOfView(row.buffs)
  dialogVisible.value = true
  try {
    const fresh = await skillApi.get(row.skillId)
    form.skillName = fresh.skillName
    form.skillDesc = fresh.skillDesc ?? ''
    form.effectDesc = fresh.effectDesc ?? ''
    form.skillType = fresh.skillType
    lastSkillType = fresh.skillType
    form.damageValue = Number(fresh.damageValue ?? 0)
    form.costs = costRowsOfView(fresh.costs)
    form.costDesc = fresh.costDesc ?? ''
    form.buffDurationRounds = fresh.buffDurationRounds ?? 0
    form.cooldownRounds = Number(fresh.cooldownRounds ?? 0)
    form.useRange = fresh.useRange ?? undefined
    form.effectRange =
      typeof fresh.effectRange === 'number' && Number.isFinite(fresh.effectRange) ? fresh.effectRange : 0
    form.rangeType = fresh.rangeType === 'AREA' ? 'AREA' : 'SINGLE'
    form.firstStrike = firstStrikeOf(fresh.firstStrike)
    form.reviveEffect = reviveEffectOf(fresh.reviveEffect)
    form.iconUrl = customIconOf(fresh)
    form.effects = (fresh.effects ?? []).map((e) => ({ attrCode: e.attrCode, numValue: e.numValue }))
    // 增减益行：详情接口是权威值（契约 §78.2：`buffs` 无行 = 空数组）
    form.buffs = buffRowsOfView(fresh.buffs)
  } catch (e) {
    // 详情读失败不关弹窗：列表行已经回填，用户仍能按列表行编辑（真正保存时后端会再判一次）
    formError.value = abilityErrText(e)
  }
}

/**
 * 上一次的类型码值：类型下拉的 `change` 回调里 `form.skillType` **已经变了**，
 * 想判断「被动 → 主动」这种**切换**就必须自己记一份上一值（见 {@link onTypeChange}）。
 */
let lastSkillType = ''

/**
 * 类型切换（契约 **§107** 的类型与消耗联动）：
 *
 * - 切到**被动**：消耗区整块隐藏、提交 `[]`；行本身**先留着不删**（切回主动时原样回来，
 *   避免用户误点一下类型就把填好的消耗丢掉）；
 * - **从被动切到主动**且一行都没有：自动补一行（后端要求主动技能至少一条消耗，否则 `40000`）。
 *   新建时直接选「主动」不自动补——用户自己点「+ 添加消耗」，也免得把两条行混在一起。
 */
function onTypeChange(): void {
  const wasPassive = lastSkillType === 'PASSIVE'
  lastSkillType = form.skillType
  if (isPassive.value || !wasPassive) {
    return
  }
  if (form.costs.length === 0) {
    form.costs.push(newCostRow())
  }
}

function validate(): string {
  const name = form.skillName.trim()
  if (name === '') {
    return '技能名称必填'
  }
  if (name.length > 200) {
    return '技能名称最长 200 个字符'
  }
  if (form.skillDesc.length > 2000) {
    return '技能描述最长 2000 个字符'
  }
  if (form.effectDesc.length > 2000) {
    return '效果说明最长 2000 个字符'
  }
  if (form.costDesc.length > 500) {
    return '消耗说明最长 500 个字符'
  }
  if (!form.skillType) {
    return '技能类型必填（取字典 SKILL_TYPE）'
  }
  // 契约 §107：技能**没有等级**了，取而代之的是基础伤害 0~999（缺省 0）
  if (!Number.isInteger(form.damageValue) || form.damageValue < 0 || form.damageValue > 999) {
    return `伤害必须是 0~999 的整数（缺省 0）：实际 ${JSON.stringify(form.damageValue)}`
  }
  // 契约 §107：类型与消耗联动——被动不需要消耗（隐藏且提交空数组），主动必须至少一条
  if (!isPassive.value && form.costs.length === 0) {
    return '主动技能必须有至少一条消耗：点「+ 添加消耗」加一行（被动技能才允许没有消耗）'
  }
  // 消耗明细（契约 §39.6 / §107）：被动技能不校验（块已隐藏、提交空数组），主动技能逐行校验
  if (!isPassive.value) {
    const costsError = validateCostRows()
    if (costsError !== '') {
      return costsError
    }
  }
  // §39.2 / §39.7：增益持续回合 0~99 的整数（0 = 不产生增益）
  const rounds = form.buffDurationRounds ?? 0
  if (!Number.isInteger(rounds) || rounds < 0 || rounds > 99) {
    return `增益持续回合必须是 0~99 的整数（0 = 不产生增益）：实际 ${JSON.stringify(rounds)}`
  }
  // 冷却时长（回合）：0~99 的整数（0 = 可连续施放、1 = 下个战役回合才能再施放）
  const cooldown = form.cooldownRounds ?? 0
  if (!Number.isInteger(cooldown) || cooldown < 0 || cooldown > 99) {
    return `冷却时长必须是 0~99 的整数（0 = 可连续施放）：实际 ${JSON.stringify(cooldown)}`
  }
  // §59.1 / §59.2 / §77.2：释放距离**可空**（空 = 1），填了就必须是 **0~99** 的整数
  // （批次 80 起下界 0 合法 = 只可以作用于自身；只有 undefined / null 才算「空」）
  const useRange = form.useRange
  if (useRange !== undefined && useRange !== null) {
    if (!Number.isInteger(useRange) || useRange < 0 || useRange > 99) {
      return `释放距离必须是 0~99 的整数（空 = 1；0 = 只可以作用于自身；§59.1 / §77.2）：实际 ${JSON.stringify(useRange)}`
    }
  }
  // §76.2 / §76.5：作用距离是 0~99 的整数（0 = 只作用释放点那一格），与释放距离是两个字段
  if (
    typeof form.effectRange !== 'number' ||
    !Number.isInteger(form.effectRange) ||
    form.effectRange < 0 ||
    form.effectRange > 99
  ) {
    return `作用距离必须是 0~99 的整数（0 = 只作用释放点那一格；§76.2）：实际 ${JSON.stringify(form.effectRange)}`
  }
  // 契约 §109：范围类型只收两个码值；单体技能的作用距离只能为 0
  if (form.rangeType !== 'SINGLE' && form.rangeType !== 'AREA') {
    return `范围类型只接受 SINGLE / AREA：实际 ${JSON.stringify(form.rangeType)}`
  }
  if (form.rangeType === 'SINGLE' && form.effectRange !== 0) {
    return '单体技能的作用距离只能为 0（§109）：要范围效果请把范围类型改为「范围」'
  }
  // 图标地址可选、≤ 500 字符（§25 R5：超长后端回 40000，前端先按同一口径拦）
  if (form.iconUrl.length > 500) {
    return '技能图标地址最长 500 个字符'
  }
  const effectsError = validateEffects(form.effects)
  if (effectsError !== '') {
    return effectsError
  }
  // 增减益行（契约 §78.2 校验 1 / 2 / 5~8）：行数 ≤ 50、增减益必填且不重复、
  // **被动技能的行只允许自身**（作用回合恒无限）、主动技能的行 1~99。
  return validateBuffRows(form.buffs, { kind: 'skill', passive: isPassive.value })
}

async function submit(): Promise<void> {
  formError.value = ''
  const invalid = validate()
  if (invalid !== '') {
    formError.value = invalid
    return
  }
  const body: SaveSkillRequest = {
    skillName: form.skillName.trim(),
    skillDesc: form.skillDesc.trim() || null,
    skillType: form.skillType,
    // 契约 §107：技能基础伤害 0~999（缺省 0）；PUT 整体替换，始终显式提交
    damageValue: Number(form.damageValue ?? 0),
    effectDesc: form.effectDesc.trim() || null,
    costDesc: form.costDesc.trim() || null,
    // 契约 §39.6 / §107：被动技能**不能有消耗**（提交空数组）；主动技能至少一条（已在上面的校验里拦）
    costs: isPassive.value ? [] : costPayload(form.costs),
    // §39.2：增益持续回合 0~99（0 = 不产生增益）；PUT 整体替换必须带上
    buffDurationRounds: Number(form.buffDurationRounds ?? 0),
    // 冷却时长 0~99（0 = 可连续施放）；PUT 整体替换，始终显式提交
    cooldownRounds: Number(form.cooldownRounds ?? 0),
    // §59.1 / §59.2 / §77.2：释放距离 **0~99**（批次 80 起下界放开；0 = 只可以作用于自身），空 = 1（后端归一）。
    // PUT 整体替换、始终显式提交；只有 undefined / null 才发 null —— **0 必须原样发出**，不能被 `|| 1` 吞掉
    useRange: form.useRange === undefined || form.useRange === null ? null : Number(form.useRange),
    // §76.2 / §76.5：作用距离 0~99（0 = 只作用释放点那一格）；PUT 整体替换，始终显式提交
    effectRange: Number(form.effectRange ?? 0),
    // §109：范围类型（单体 / 范围）；PUT 整体替换，始终显式提交
    rangeType: form.rangeType === 'AREA' ? 'AREA' : 'SINGLE',
    // 图标地址可选、空串与 null 同等 = 用默认图标（§25 R3 / R5）。
    // `PUT` 是整体替换，所以**始终显式提交**（用户点「使用默认图」时发空串，不是省略字段）
    iconUrl: form.iconUrl.trim(),
    // §52.2 / §52.5：必然先手只收 0 / 1；PUT 整体替换，始终显式提交
    firstStrike: firstStrikeOf(form.firstStrike),
    // 契约 §75.3：复活效果只收 0 / 1；PUT 整体替换，始终显式提交
    reviveEffect: reviveEffectOf(form.reviveEffect),
    effects: effectsPayload(form.effects),
    // 契约 §78.2：增减益行嵌在保存接口里；PUT 是**整体替换**，所以**始终显式提交** `buffs`
    // （空数组 = 清空全部行；被动技能的行 durationRounds 归一为 -1、targetType 恒 SELF）
    buffs: skillBuffsPayload(form.buffs, isPassive.value)
  }
  saving.value = true
  try {
    if (editingId.value === '') {
      const created = await skillApi.create(body)
      ElMessage.success(`技能「${created.skillName}」已创建（默认启用）`)
    } else {
      const updated = await skillApi.update(editingId.value, body)
      ElMessage.success(`技能「${updated.skillName}」已保存`)
    }
    dialogVisible.value = false
    await load()
  } catch (e) {
    // 40000 = 等级超类型上限 / 消耗字段矛盾 / 效果属性非法；40302 = 不是自己建的；40423 = 技能没了 / 不可见
    formError.value = abilityErrText(e)
  } finally {
    saving.value = false
  }
}

async function toggleStatus(row: SkillView): Promise<void> {
  const enable = row.status !== 'ENABLED'
  try {
    await ElMessageBox.confirm(
      enable
        ? `确定启用技能「${row.skillName}」吗？启用后它才会出现在「自带能力」的可选列表与商城里。`
        : `确定停用技能「${row.skillName}」吗？停用只挡「新授予 / 新写入 / 商城上架」，已有清单与历史行不重写（§36.6），随时可以重新启用。`,
      enable ? '启用技能' : '停用技能',
      { type: enable ? 'info' : 'warning', confirmButtonText: enable ? '确认启用' : '确认停用', cancelButtonText: '取消' }
    )
  } catch {
    return
  }

  actingId.value = row.skillId
  listError.value = ''
  try {
    if (enable) {
      await skillApi.enable(row.skillId)
      ElMessage.success(`已启用「${row.skillName}」`)
    } else {
      await skillApi.disable(row.skillId)
      ElMessage.success(`已停用「${row.skillName}」`)
    }
    await load()
  } catch (e) {
    // 40302 = 不是自己建的（历史定义只有管理员能动）
    listError.value = abilityErrText(e)
    ElMessage.error(listError.value)
  } finally {
    actingId.value = ''
  }
}

// ---------- 定价（§68.6 / §68.9）----------

const priceVisible = ref(false)
const priceTarget = ref<SkillView | null>(null)

function openPrice(row: SkillView): void {
  priceTarget.value = row
  priceVisible.value = true
}

// ---------- 授予给玩家（契约 §100.5，批次 108：店家 / 管理员把定义发给玩家）----------

const grantVisible = ref(false)
const grantTarget = ref<SkillView | null>(null)

/**
 * 打开「授予给玩家」弹窗（行内按钮在**所有可见行**都显示，停用行禁用；见模板注释与 §100.5）。
 * 弹窗自己读玩家名单（`GET /api/shop/players`，§53.4）并调 `skillApi.grant`，本页不重复实现。
 */
function openGrant(row: SkillView): void {
  grantTarget.value = row
  grantVisible.value = true
}

onMounted(() => {
  void dict.load()
  void loadEnabledItems()
  void load()
})
</script>

<template>
  <div class="page">
    <el-card class="block">
      <template #header>
        <div class="card-header">
          <span class="title" data-testid="skill-list-title">技能定义（{{ rowViews.length }}）</span>
          <div class="actions">
            <el-button :loading="loading" data-testid="skill-refresh" @click="load">刷新</el-button>
            <el-button type="primary" data-testid="skill-create-button" @click="openCreate">新建技能</el-button>
          </div>
        </div>
      </template>

      <el-alert
        v-if="listError"
        :title="listError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="skill-list-error"
      />

      <el-text size="small" type="info" class="note">
        列表 = 启用 ∪ 停用（§36.3：维护列表要含停用项，否则没有「启用」入口）；可见范围按组过滤（§68.4）：
        店家看到「自己建的 ∪ 历史 ∪ 同组店家建的」。技能**没有等级**（§107），列表「伤害」列 = 技能基础伤害（只在「技能伤害」行动生效）；
        消耗明细类型取字典 SKILL_COST_TYPE、数量口径取 SKILL_COST_MODE（主动至少一条、被动不能有，物品行二选一）；增益回合 0~99。
      </el-text>

      <el-table v-loading="loading" :data="pagedRows" border data-testid="skill-table">
        <!-- 图标列显示服务端给的**生效值**（§25 R4：没自定义图标时就是默认技能图标）。
             用原生 `<img>`：要断言的正是 `src` 本身，`el-image` 会再包一层、判据得往下钻一层。 -->
        <el-table-column label="图标" width="88">
          <template #default="{ row }">
            <div class="row-icon-cell">
              <img
                :src="row.iconUrl"
                :alt="row.skillName"
                loading="lazy"
                class="row-icon"
                data-testid="skill-icon-cell"
              />
              <el-tag
                v-if="row.iconIsDefault"
                size="small"
                type="info"
                effect="plain"
                class="row-icon-badge"
                data-testid="skill-icon-default-badge"
              >
                默认
              </el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="名称" min-width="180">
          <template #default="{ row }">
            <span data-testid="skill-row-name">{{ row.skillName }}</span>
            <!-- 契约 §75.2：拥有复活效果的定义单独挂标签，列表里一眼能认出来 -->
            <el-tag
              v-if="row.reviveEffectOn"
              size="small"
              type="success"
              class="revive-tag"
              data-testid="skill-revive-tag"
            >
              复活
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="类型" width="120">
          <template #default="{ row }">
            <span data-testid="skill-row-type">{{ row.typeLabel }}</span>
          </template>
        </el-table-column>
        <!-- 契约 §109：单体 / 范围（单体：作用距离恒 0、只能选角色目标、伤害全额；范围：可选地图格/角色作为施放点、伤害分摊） -->
        <el-table-column label="范围类型" width="100">
          <template #default="{ row }">
            <span data-testid="skill-row-range-type">{{ row.rangeTypeText }}</span>
          </template>
        </el-table-column>
        <!-- 契约 §107：技能没有等级了（skillLevel 已删除），这一列换成「伤害」（只在「技能伤害」行动生效） -->
        <el-table-column label="伤害" width="80">
          <template #default="{ row }">
            <span data-testid="skill-row-damage">{{ row.damageText }}</span>
          </template>
        </el-table-column>
        <el-table-column label="消耗" width="140">
          <template #default="{ row }">
            <span data-testid="skill-row-cost">{{ row.costText }}</span>
          </template>
        </el-table-column>
        <!-- §39.2 / §39.7：增益持续回合（战斗内施放生成的增益回合数；0 / 空 = 不产生增益） -->
        <el-table-column label="增益回合" width="100">
          <template #default="{ row }">
            <span data-testid="skill-row-buff-rounds">{{ row.buffRoundsText }}</span>
          </template>
        </el-table-column>
        <!-- 冷却时长（回合）：0 = 可连续施放、1 = 下个战役回合才能再施放（冷却按角色卡 × 技能独立算） -->
        <el-table-column label="冷却时长" width="100">
          <template #default="{ row }">
            <span data-testid="skill-row-cooldown">{{ row.cooldownText }}</span>
          </template>
        </el-table-column>
        <!-- §59.1，批次 80 起 0~99（§77.2）：技能释放距离（空 = 1，显示「—」；0 = 只作用于自身，显示 0） -->
        <el-table-column label="释放距离" width="100">
          <template #default="{ row }">
            <span data-testid="skill-row-use-range">{{ row.useRangeText }}</span>
          </template>
        </el-table-column>
        <!-- §76.2 / §76.5：作用距离（0~99 格；0 = 只作用释放点那一格，显示 0） -->
        <el-table-column label="作用距离" width="100">
          <template #default="{ row }">
            <span data-testid="skill-row-effect-range">{{ row.effectRangeText }}</span>
          </template>
        </el-table-column>
        <el-table-column label="效果" min-width="180">
          <template #default="{ row }">
            <span data-testid="skill-row-effect">{{ row.effectsText }}</span>
          </template>
        </el-table-column>
        <!-- 批次 81（§78.2）：增减益行摘要（条数 + 名称；无限回合的名称后标「无限」） -->
        <el-table-column label="增减益" min-width="180">
          <template #default="{ row }">
            <span data-testid="skill-row-buffs">{{ row.buffsText }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag size="small" :type="row.statusTag" data-testid="skill-row-status">
              {{ row.statusLabel }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="230" fixed="right">
          <template #default="{ row }">
            <!--
              §68.3 / §68.9：写权限按创建者归属收窄。能改的行给按钮；
              别人的 / 历史技能（`creatorId = null`）只给「无权维护」提示——点不出必然 40302 的按钮。
            -->
            <!--
              契约 §100.5（批次 108）：**所有可见行都显示「授予」**（可发范围 = §68.4 的可见范围，
              q3 = A），**停用行按钮禁用**（§100.3 判序 ②：定义必须启用才能发）。
              「授予」与「维护」是两条权力线——发放不按 creatorId 收窄，所以它在 manageable 分支之外，
              非可维护行也照常显示在「无权维护」提示左边。
            -->
            <el-button
              link
              type="success"
              :disabled="!row.isEnabled"
              data-testid="skill-grant"
              @click="openGrant(row)"
            >
              授予
            </el-button>
            <template v-if="row.manageable">
              <el-button link type="primary" data-testid="skill-edit" @click="openEdit(row)">编辑</el-button>
              <el-button link type="warning" data-testid="skill-price" @click="openPrice(row)">定价</el-button>
              <el-button
                v-if="row.isEnabled"
                link
                type="danger"
                :loading="actingId === row.skillId"
                data-testid="skill-disable"
                @click="toggleStatus(row)"
              >
                停用
              </el-button>
              <el-button
                v-else
                link
                type="success"
                :loading="actingId === row.skillId"
                data-testid="skill-enable"
                @click="toggleStatus(row)"
              >
                启用
              </el-button>
            </template>
            <el-text v-else size="small" type="info" data-testid="skill-no-permission">无权维护</el-text>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty :description="listError ? '加载失败，点上面的「刷新」重试' : '还没有技能，点右上角「新建技能」'" />
        </template>
      </el-table>

      <ListPagination
        v-model:current-page="currentPage"
        v-model:page-size="pageSize"
        :total="total"
        testid="skill-pagination"
        @size-change="resetPage"
      />

      <el-text size="small" type="info" class="note">
        技能定义（`T_SKILL` + 效果写 `T_ATTR_VALUE`，owner_type = SKILL）：**只停用、不删除**；
        技能**已无等级**（§107 删掉 `skillLevel`、不再有等级上限）：改为「伤害」0~999，只在「技能伤害」行动生效，「施放技能」不产伤害；
        消耗明细（§39.6 / §107）是多条行（`T_SKILL_COST`）：类型取字典 `SKILL_COST_TYPE`、数量口径取 `SKILL_COST_MODE`
        （`FIXED` 固定数量 1~999 / `PERCENT` 按上限比例 1~100，**比例只有生命值 / 精神值允许**）；
        **被动技能不得有消耗、主动技能必须至少一条**（否则后端 40000）；
        `ITEM` 行必须且只能指定「具体物品」或「物品类型」之一；同一类型 + 同一物品不能重复、最多 20 行；
        增益回合（§39.2）是**战斗内施放**生成的增益持续回合（0 = 不产生增益），战斗外施放只扣消耗、不产生战斗效果；
        冷却时长（回合）0~99：0 = 可连续施放、1 = 下个战役回合才能再施放，冷却按（战役角色卡, 技能）独立计算；
        战役桌面与战斗控制台按 `GET .../skill-cooldowns` 的查询结果把冷却中的技能标「冷却中（还需 N 回合）」并禁用；
        释放距离（§59.1，批次 80 起 §77.2 为 0~99 格、空 = 1；**0 = 只可以作用于自身**），超距后端回 40949；
        作用距离（§76.2）0~99 格（0 = 只作用释放点那一格），按以释放点为中心的切比雪夫距离命中范围内全部角色；
        图标（默认素材通用规则 §25 R1 / R4）不传就用默认技能图标，列表里显示的是服务端算出的**生效值**。
        「定价」（§68.6）= 给这个技能配「货币物品 + 单价」：定价权 = 定义写权；
        下架只是 status = DISABLED，价格行不删除。商城里只出现**启用且有启用价格行**的技能（§68.7）。
        「授予」（§100.5）= 把本行技能发给玩家，落点是玩家的「我已拥有」凭据（PENDING，玩家自己再授予到卡）；
        可发范围 = 本页可见范围（§68.4），停用行不能发。
      </el-text>
    </el-card>

    <!-- 新建 / 编辑技能（比天赋多消耗明细 / 消耗说明，以及增益回合 / 释放距离） -->
    <el-dialog v-model="dialogVisible" :title="dialogTitle" width="700px" destroy-on-close>
      <el-form label-width="96px">
        <!--
          §25 R5「上传或默认二选一」由**这个控件**保证——
          技能表单恒带图标控件，默认值就是默认技能图标（`customValue` 为空时预览 `defaultUrl`）。
          所以「没传图标」不是缺值，而是「用默认图」这一合法选择，提交时发空串。
        -->
        <el-form-item label="图标">
          <ImageUploadField
            v-model:custom-value="form.iconUrl"
            :default-url="assetDefaults.skillIcon"
            label="技能图标"
            aspect="portrait"
            :disabled="saving"
            scope="skill-icon"
          />
        </el-form-item>
        <el-form-item label="名称" required>
          <el-input
            v-model="form.skillName"
            maxlength="200"
            show-word-limit
            placeholder="必填，≤ 200 字"
            data-testid="skill-form-name"
          />
        </el-form-item>
        <el-form-item label="类型" required>
          <el-select
            v-model="form.skillType"
            placeholder="取字典 SKILL_TYPE"
            data-testid="skill-form-type"
            @change="onTypeChange"
          >
            <el-option
              v-for="o in skillTypeItems"
              :key="o.itemCode"
              :label="o.itemLabel"
              :value="o.itemCode"
            />
          </el-select>
          <el-text v-if="!skillTypeItems.length" size="small" type="warning" class="tip">
            字典 SKILL_TYPE 未加载（刷新页面重试）
          </el-text>
        </el-form-item>
        <!-- 契约 §107：技能没有等级（skillLevel 已删除），改为「伤害」0~999；只在「技能伤害」行动生效 -->
        <el-form-item label="伤害">
          <el-input-number
            v-model="form.damageValue"
            :min="0"
            :max="999"
            :step="1"
            :precision="0"
            data-testid="skill-form-damage"
          />
          <el-text size="small" type="info" class="tip" data-testid="skill-form-damage-hint">
            技能基础伤害 0~999（缺省 0）：只在战役内的「技能伤害」行动生效，「施放技能」不产伤害。
          </el-text>
        </el-form-item>
        <el-form-item label="消耗">
          <!--
            契约 §39.6 / §107：消耗是**多条明细**。每行 = 类型（字典 SKILL_COST_TYPE）
            +（生命值 / 精神值才有）数量口径（固定数量 / 按上限比例）+ 数量；
            物品行排布 = 类型 → 物品方式 → 物品 / 物品类型选择 → 数量（最右）→ 删除。
            行数上限 20（后端同口径），前端在「添加」按钮上先拦。
            §107 类型联动：**被动技能不得有消耗** → 整块隐藏、只留提示、提交 costs = []。
          -->
          <div v-if="isPassive" class="cost-editor">
            <el-text size="small" type="info" data-testid="skill-cost-passive-note">
              被动技能不需要消耗（契约 §107：PASSIVE 的 costs 必须为空，保存时提交空数组）。
            </el-text>
          </div>
          <div v-else class="cost-editor">
            <el-text size="small" type="info" class="tip" data-testid="skill-cost-item-rule">
              物品消耗必须搭配至少一种其它消耗（生命值 / 精神值 / 职业点 / 心灵点）：不允许只消耗物品（契约 §112）。
            </el-text>
            <div
              v-for="(row, index) in form.costs"
              :key="index"
              class="cost-row"
              data-testid="skill-cost-row"
            >
              <el-select
                v-model="row.costType"
                placeholder="消耗类型"
                data-testid="skill-cost-type"
                class="cost-type"
                @change="onCostRowTypeChange(row)"
              >
                <el-option v-for="o in costTypeItems" :key="o.itemCode" :label="o.itemLabel" :value="o.itemCode" />
              </el-select>
              <!-- 物品行：类型 → 物品方式 → 物品 / 物品类型选择（数量统一放最右） -->
              <template v-if="row.costType === 'ITEM'">
                <el-select v-model="row.itemMode" data-testid="skill-cost-item-mode" class="cost-mode">
                  <el-option label="具体物品" value="ITEM" />
                  <el-option label="物品类型" value="TYPE" />
                </el-select>
                <el-select
                  v-if="row.itemMode === 'ITEM'"
                  v-model="row.itemId"
                  filterable
                  clearable
                  placeholder="选具体物品（物品库启用物品）"
                  data-testid="skill-cost-item"
                  class="cost-target"
                >
                  <el-option
                    v-for="item in enabledItems"
                    :key="item.itemId"
                    :label="item.itemName"
                    :value="item.itemId"
                  />
                </el-select>
                <el-select
                  v-else
                  v-model="row.itemType"
                  clearable
                  placeholder="选物品类型（字典 ITEM_TYPE）"
                  data-testid="skill-cost-item-type"
                  class="cost-target"
                >
                  <el-option
                    v-for="o in itemTypeItems"
                    :key="o.itemCode"
                    :label="o.itemLabel"
                    :value="o.itemCode"
                  />
                </el-select>
              </template>
              <!--
                §107 数量口径：只有生命值 / 精神值允许「按上限比例」，所以只在这两种类型给下拉
                （其它类型的行恒 FIXED，物品行也不给口径）。
              -->
              <el-select
                v-if="row.costType === 'HEALTH' || row.costType === 'SPIRIT'"
                v-model="row.amountMode"
                data-testid="skill-cost-mode"
                class="cost-mode"
                @change="onCostModeChange(row)"
              >
                <el-option
                  v-for="o in costModeOptions"
                  :key="o.value"
                  :label="o.label"
                  :value="o.value"
                />
              </el-select>
              <!-- 数量放最右（用户要求）：上限按口径取，比例 1~100、固定数量 1~999 -->
              <el-input-number
                v-model="row.costAmount"
                :min="1"
                :max="costAmountMax(row)"
                :step="1"
                :precision="0"
                :placeholder="row.amountMode === 'PERCENT' ? '百分比 1~100' : '数量 1~999'"
                data-testid="skill-cost-amount"
                class="cost-amount"
              />
              <el-button link type="danger" data-testid="skill-cost-remove" @click="removeCostRow(index)">
                删除
              </el-button>
            </div>
            <el-button
              :disabled="form.costs.length >= MAX_COST_ROWS"
              data-testid="skill-cost-add"
              @click="addCostRow"
            >
              + 添加消耗
            </el-button>
            <el-text size="small" type="info" class="tip">
              主动技能至少一条消耗（被动技能不需要消耗）；每行类型必填；数量口径「固定数量」填 1~999，
              「按上限比例」只有生命值 / 精神值可选、填 1~100 的百分比；物品消耗必须二选一（具体物品 / 物品类型）；
              同一类型 + 同一物品不能重复；最多 20 行。
            </el-text>
          </div>
        </el-form-item>

        <el-form-item label="消耗说明">
          <el-input
            v-model="form.costDesc"
            maxlength="500"
            show-word-limit
            placeholder="可选，≤ 500 字"
            data-testid="skill-form-cost-desc"
          />
        </el-form-item>
        <!-- §39.2 / §39.7：战斗内施放生成的增益持续回合（0~99，0 = 不产生增益） -->
        <el-form-item label="增益回合">
          <el-input-number
            v-model="form.buffDurationRounds"
            :min="0"
            :max="99"
            :step="1"
            :precision="0"
            data-testid="skill-form-buff-rounds"
          />
          <el-text size="small" type="info" class="tip" data-testid="skill-form-buff-rounds-tip">
            战斗内施放后增益的持续回合（0 = 不产生增益；1~99 生效，回合开始递减）。战斗外施放不产生增益。
          </el-text>
        </el-form-item>
        <!-- 冷却时长（回合）：0 = 可连续施放；1 = 下个战役回合才能再施放；冷却按（战役角色卡, 技能）独立 -->
        <el-form-item label="冷却时长（回合）">
          <el-input-number
            v-model="form.cooldownRounds"
            :min="0"
            :max="99"
            :step="1"
            :precision="0"
            data-testid="skill-form-cooldown"
          />
          <el-text size="small" type="info" class="tip" data-testid="skill-form-cooldown-tip">
            0 = 可连续施放（同一战役回合可再次施放）；1 = 下个战役回合才能再施放。冷却按（战役角色卡, 技能）
            独立计算：A 冷却不影响 B。施放被冷却拦住时后端回 409 / 40965（SKILL_ON_COOLDOWN）。
          </el-text>
        </el-form-item>
        <!-- §59.1 / §59.2，批次 80 放开下界（§77.2）：技能释放距离（0~99 格；空 = 1；0 = 只可以作用于自身） -->
        <el-form-item label="释放距离">
          <el-input-number
            v-model="form.useRange"
            :min="0"
            :max="99"
            :step="1"
            :precision="0"
            placeholder="空 = 1"
            data-testid="skill-form-use-range"
          />
          <el-text size="small" type="info" class="tip" data-testid="skill-form-use-range-tip">
            技能释放距离（0~99 格；**空 = 1**）。**0 = 只可以作用于自身**（目标只能是施放者本人、
            释放点只能是施放者所在格）；与「作用距离」是两个字段（§77.2）。
            超距后端回 40949（语义已改为「目标超出距离」）。
          </el-text>
        </el-form-item>
        <!-- 契约 §109：范围类型（单体 / 范围）——单体锁死作用距离 0，且只能选角色作为施放目标 -->
        <el-form-item label="范围类型">
          <el-select
            v-model="form.rangeType"
            style="width: 160px"
            data-testid="skill-form-range-type"
            @change="onRangeTypeChange"
          >
            <el-option label="单体" value="SINGLE" />
            <el-option label="范围" value="AREA" />
          </el-select>
          <el-text size="small" type="info" class="tip" data-testid="skill-form-range-type-tip">
            单体：作用距离恒为 0、只能选角色作为施放目标、伤害由该目标全额承受；
            范围：可选地图格或角色作为施放点，伤害由作用范围内全部目标分摊（向上取整）。
          </el-text>
        </el-form-item>
        <!-- §76.2 / §76.5：作用距离（0~99 格；0 = 只作用释放点那一格） -->
        <el-form-item label="作用距离">
          <el-input-number
            v-model="form.effectRange"
            :min="0"
            :max="99"
            :step="1"
            :precision="0"
            data-testid="skill-form-effect-range"
          />
          <el-text size="small" type="info" class="tip" data-testid="skill-form-effect-range-tip">
            以释放点为中心的切比雪夫距离（格）；**0 = 只作用释放点那一格**（= 单目标），1 = 3×3、2 = 5×5。
            范围类型为「单体」时只能为 0；填大于 0 会自动切为「范围」。与上面的「释放距离」是两个字段（§76.2 / §76.5 / §109）。
          </el-text>
        </el-form-item>
        <!-- §52.2：必然先手（0/1，缺省关）——已装配该技能时先手结算排进「必然先手」组 -->
        <el-form-item label="必然先手">
          <el-switch
            v-model="form.firstStrike"
            :active-value="1"
            :inactive-value="0"
            data-testid="skill-form-first-strike"
          />
          <el-text size="small" type="info" class="tip">
            角色已装配该技能（主动 / 被动都算）且定义启用时，先手结算把它排进「必然先手」组（§52.3）；缺省关。
          </el-text>
        </el-form-item>
        <!-- 契约 §75.2 / §75.3：复活效果（0/1，缺省关）——生命值归 0 的角色只能被拥有复活效果的技能加血 -->
        <el-form-item label="复活效果">
          <el-switch
            v-model="form.reviveEffect"
            :active-value="1"
            :inactive-value="0"
            data-testid="skill-form-revive-effect"
          />
          <el-text size="small" type="info" class="tip">
            生命值归 0 的角色只能被拥有复活效果的技能 / 物品加血（业务规则 §32 R4）；缺省关。
            技能当前没有「加血」实现路径，开这一项只是把属性落库、供将来读取（契约 §75.6）。
          </el-text>
        </el-form-item>
        <el-form-item label="描述">
          <el-input
            v-model="form.skillDesc"
            type="textarea"
            :rows="2"
            maxlength="2000"
            show-word-limit
            placeholder="可选，≤ 2000 字"
            data-testid="skill-form-desc"
          />
        </el-form-item>
        <el-form-item label="效果说明">
          <el-input
            v-model="form.effectDesc"
            type="textarea"
            :rows="2"
            maxlength="2000"
            show-word-limit
            placeholder="可选，≤ 2000 字"
            data-testid="skill-form-effect-desc"
          />
        </el-form-item>
        <el-form-item label="数值效果">
          <AbilityEffectRows :rows="form.effects" prefix="skill-effect" />
        </el-form-item>
        <!--
          批次 81（契约 §78.2 / 业务规则 §35 R1）：增减益行——增减益 + 作用回合数 + 作用对象
          （自身 / 被施放对象）。被动技能的行恒「无限回合」且只允许自身（组件内显示「无限」、
          目标下拉只留自身；提交时归一为 -1 / SELF）。
        -->
        <el-form-item label="增减益">
          <AbilityBuffRows
            :rows="form.buffs"
            prefix="skill-buff"
            kind="skill"
            :passive="isPassive"
          />
        </el-form-item>
      </el-form>

      <el-alert
        v-if="formError"
        :title="formError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="skill-form-error"
      />

      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" data-testid="skill-submit" @click="submit">
          {{ editingId === '' ? '创建' : '保存' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 行内定价（§68.6）：技能页与天赋页共用同一个弹窗组件 -->
    <AbilityPriceDialog
      v-model="priceVisible"
      ability-kind="skill"
      :ability-id="priceTarget?.skillId ?? ''"
      :ability-name="priceTarget?.skillName ?? ''"
    />

    <!-- 授予给玩家（契约 §100.5，批次 108）：技能页与天赋页共用同一个弹窗组件 -->
    <AbilityGrantToPlayersDialog
      v-model="grantVisible"
      ability-kind="skill"
      :ability-id="grantTarget?.skillId ?? ''"
      :ability-name="grantTarget?.skillName ?? ''"
    />
  </div>
</template>

<style scoped>
.page {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.block {
  width: 100%;
}
.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.title {
  font-weight: 600;
}
.actions {
  display: flex;
  align-items: center;
  gap: 8px;
}
.alert {
  margin-bottom: 12px;
}
.note {
  display: block;
  margin-bottom: 12px;
}
.tip {
  margin-left: 12px;
}
/* 复活效果标签（契约 §75.2）：跟在名称后面，别挤在一起 */
.revive-tag {
  margin-left: 6px;
}
/* 图标格——1:1 缩略图 + 「默认」角标（§25 R4 的可见标记；角标压在盒内左下，照物品定义页的写法） */
.row-icon-cell {
  position: relative;
  width: 40px;
  height: 40px;
}
.row-icon {
  display: block;
  width: 40px;
  height: 40px;
  object-fit: cover;
  border: 1px solid var(--el-border-color-light);
  border-radius: 4px;
  background-color: var(--el-fill-color-light);
}
.row-icon-badge {
  position: absolute;
  left: 0;
  bottom: 0;
  transform: scale(0.66);
  transform-origin: left bottom;
}
/* 消耗行编辑器（契约 §39.6）：一行 = 类型 + 数量 +（ITEM 时）物品定位 + 删除 */
.cost-editor {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 8px;
  width: 100%;
}
.cost-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  width: 100%;
}
.cost-type {
  width: 130px;
}
.cost-amount {
  width: 120px;
}
.cost-mode {
  width: 120px;
}
.cost-target {
  min-width: 200px;
  flex: 1 1 200px;
}
</style>
