<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { itemApi, itemIconOfType } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { auth } from '../../stores/auth'
import { dict } from '../../stores/dict'
import ImageUploadField from '../../components/common/ImageUploadField.vue'
import ListPagination from '../../components/common/ListPagination.vue'
import AbilityBuffRows from '../../components/ability/AbilityBuffRows.vue'
import { useClientPagination } from '../../composables/useClientPagination'
import {
  buffsSummaryOf,
  buffRowsOfView,
  itemBuffsPayload,
  validateBuffRows,
  type BuffFormRow
} from '../../components/ability/abilityShared'
import type { ItemUpsertRequest, ItemView } from '../../api/types'

/**
 * 物品定义（`docs/接口契约.md` **§26.2 / §26.5** ；写权限 **§53.3 / §53.5** 放开）。
 *
 * 口径照抄契约，别在前端抄成另一个版本：
 * 1. **物品定义是全局库**（§5.4 第 3 条 / §53.10）：`T_ITEM.creator_id` **只决定谁能改**，
 *    不决定「谁能发放 / 谁能定价」。4 个写端点都是 `SHOP_OR_ADMIN`（**店家可进本页、可新建**）；
 *    店家只能改 / 启停**自己创建的**物品，否则后端 `40302`；管理员可维护全部；
 *    `creatorId = null` 的历史物品**只有管理员**能维护（店家一律 `40302`）。
 *    列表**默认只返回启用项**；「看停用」（`status=DISABLED`）店家也可用，玩家传仍 `40300`。
 *    所以行内「编辑 / 停用 / 启用」只对 `isAdmin || row.creatorId === 当前用户 userId` 显示（§53.5），
 *    别人的物品 / 历史物品行显示「无权维护」，点不出必然 40302 的按钮。
 * 2. **启停是独立端点**（`enable` / `disable`，幂等）：`PUT` **不收 `status`**，所以本页的行操作
 *    把「编辑」与「启停」分成两组按钮，不塞进同一个表单。
 * 3. **两个「仅某种类型」的字段**（§26.2）：`armorPart` 只在防具必填、`capacity` 只在背包必填，
 *    其它类型**必须为空**（否则后端 `40000`）。所以表单按类型显示 / 隐藏，提交时对不适用的字段
 *    显式传 `null`——**不是省略**（省略在"只改非空项"的语义下会把旧值留在库里）。
 * 4. **`effects` 是「属性 + 数值」成对**（§26.2）：`attrCode` 取字典 **`CHAR_ATTR`**（不是 `MAP_ATTR`），
 *    `numValue` 是整数、可负。本批**只存不算**（§5.4 第 9 条）。
 * 5. **货币物品（§32.2 / 校验 47）**：`is_currency = 1 ⟺ item_type = CURRENCY`——
 *    选了类型「货币」就**自动**提交 `isCurrency = 1`，并锁定「体积 = 0、可堆叠 = 1」、
 *    部位 / 容量保持为空；其它类型恒提交 `isCurrency = 0`。后端 PUT 是**整体替换**，
 *    所以编辑货币物品时也必须带上 `isCurrency = 1`（本页由类型推导，天然满足）。
 * 6. **治疗量（§39.2 / §39.7）**：`healAmount` **仅消耗品可 > 0**（1~999），
 *    `0` / 空 = 不治疗；其它类型**必须 0 / 空**（否则后端 `40000`）。表单按类型禁用并自动置 0。
 * 7. **武器伤害（§44.2 / §44.4）**：`weaponDamage` **仅武器可 > 0**（0~999），
 *    `0` / 空 = 无加成；其它类型**必须 0 / 空**（否则后端 `40000`）。它只被 `WEAPON_DAMAGE` 行动读取，
 *    不并入有效属性——所以列表里单独一列展示，提交规则与 `healAmount` 同构（非武器显式 0，PUT 整体替换不漏旧值）。
 * 8. **手持方式（§49.2 / 校验 65）**：`handHoldMode` **仅武器可填**（取字典 `HAND_HOLD_MODE`：
 *    `ONE_HAND` / `TWO_HAND`），武器缺省 = 单手；其它类型必须为空（填非空 → `40000`）。
 *    所以表单里「手持方式」下拉**仅 `itemType = WEAPON` 时渲染**，非武器提交显式 `null`；
 *    双手武器占左右两个手部槽，装备判定在后端（§49.3），本页只负责录入这个值。
 * 9. **必然先手（§52.2 / §52.5）**：`firstStrike` 取 **0 / 1**，缺省 0（关）；不按物品类型限制。
 *    先手结算时，该物品被角色**已装备**（`HELD` + 装备槽非空）且定义启用才计入（§52.3 第 3 路）。
 *    `PUT` 是整体替换，所以提交时始终显式带 0 / 1，避免漏字段把已开的开关关掉。
 * 10. **复活效果（契约 §75.2 / §75.3，业务规则 §32 R4）**：`reviveEffect` 取 **0 / 1**，缺省 0（关）；
 *    不按物品类型限制。语义：目标生命值 ≤ 0 时，**只有** `reviveEffect = 1` 的物品能给它增加生命值
 *    （普通治疗的 `healAmount` 不生效、物品照常消耗；契约 §75.4 第 4 条）；生命值 > 0 时不看这一列。
 *    列表里开着的行挂「复活」标签；`PUT` 整体替换，提交时始终显式带 0 / 1。
 * 11. **作用距离（契约 §76.2 / §76.5，业务规则 §33 R1）**：`effectRange` 取 **0~99** 的整数，缺省 0；
 *    不按物品类型限制。语义 = 以**释放点**为中心的**切比雪夫距离地图格**，**0 = 只作用释放点那一格**。
 *    列表加「作用距离」列；`PUT` 整体替换，提交时始终显式带 `effectRange`（缺省 0）。
 * 12. **使用距离放开到 0（契约 §77.2 / §77.5，业务规则 §34 R1，批次 80 / 待办 D101）**：
 *    `useRange` 从 **1~99** 改为 **0~99**，空 / null 仍是 1（**0 是合法值，不是「空」**）。
 *    `useRange = 0` 的语义 = **只可以作用于自身**：目标只能是使用者本人（距离 0 恒合法），
 *    任何距离 ≥ 1 的目标都被后端 `40949` 拦下。它与上面的「作用距离」**互不否决**：
 *    `useRange = 0` + `effectRange > 0` 时目标仍只有自己，但作用集合照样以自己所在格为中心扩散。
 *    本页因此**不能**把 0 当 falsy（禁止 `if (!form.useRange)` / `form.useRange || 1`）——
 *    `null` / `undefined` 才是「空」；`?? 1` 只在 null / undefined 生效，可以保留。
 * 13. **增减益行**（契约 **§78.2**，业务规则契约 **§35 R1**，批次 81 / D102）：物品可挂零个及以上
 *    「增减益行」（增减益 + 作用回合数 + 作用对象：自身 / 被使用对象 + 作用时点：持有 / 使用）。
 *    **作用对象 = 被使用对象时作用时点固定为「使用」**（§78.2 校验第 9 条）；**「使用」行只允许出现在
 *    消耗品上**（校验第 10 条，前端先拦）。`buffs` 读写嵌在既有 `POST` / `PUT` 里，`PUT` 是**整体替换**
 *    （空数组 = 清空全部行，所以每次显式提交）；编辑回显以 `GET /api/items/{id}` 的 `buffs` 为权威值。
 *
 * 路由：`/items`，`meta.shopOnly`（**店家 / 管理员可进**；玩家敲 URL 会被守卫挡回玩家首页，
 * 见 `router/index.ts`）。
 *
 * 变更（§53.5）：原先「只有管理员能维护」的整页限制**已作废**——店家可进、可新建，
 * 只在「编辑 / 停用 / 启用」上按归属收窄；「看停用」对店家开放。
 */

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

const isAdmin = computed(() => auth.isAdmin.value)
/** 当前登录用户的 `user_id`（§53.3：归属判定用它，不是登录名）。 */
const myUserId = computed(() => auth.state.user?.userId ?? '')

/**
 * 行操作可见性（§53.5）：`isAdmin || item.creatorId === 当前用户 userId`。
 *
 * `creatorId` 为 `null` = 本批之前创建的历史物品 → **只有管理员**能维护（店家看到「无权维护」，
 * 点不出必然 `40302` 的按钮）。这是**显示层**的收窄，真正的防线在后端（§53.3 判序：40415 → 归属 → 字段）。
 */
function canManage(row: { creatorId: string | null }): boolean {
  if (isAdmin.value) {
    return true
  }
  return row.creatorId !== null && row.creatorId !== '' && row.creatorId === myUserId.value
}

// ---------- 错误文案（与 AdminShopView 同一套写法：后端 message 已是人话，前端只补「这一码该怎么办」）----------

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '参数不合法：名称 / 类型 / 部位 / 容量 / 效果属性与数值需符合契约 §26.2'
    case 40300:
      return '需要店家 / 管理员账号（玩家不能维护物品定义）'
    case 40302:
      return '只能维护自己创建的物品：别人建的要找管理员改；本批之前创建的历史物品只有管理员能维护（§53.3）'
    case 40415:
      return '物品不存在（可能已被删除，刷新列表再看）'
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

function statusTagOf(status: string | null): TagType {
  return status === 'ENABLED' ? 'success' : status === 'DISABLED' ? 'info' : 'info'
}

/** 数值列的「无值」显示：`null` 是「不适用」，不要显示 0（否则读起来像"容量为零的背包"）。 */
function numText(v: number | null | undefined): string {
  return v === null || v === undefined ? '—' : String(v)
}

/**
 * 必然先手（§52.2）归一成 0 / 1：后端按 0/1 整数返回，但也容忍 `true` / `null` / 缺字段，
 * 免得旧响应或序列化差异把「已开」显示成关。
 */
function firstStrikeOf(v: number | boolean | null | undefined): number {
  return v === true || v === 1 ? 1 : 0
}

/**
 * 复活效果（契约 **§75.2 / §75.3**）归一成 0 / 1：后端读侧把 `NULL` 归一成 `0`，
 * 这里与 {@link firstStrikeOf} 同一套容忍（`true` / `null` / 缺字段都不该把「已开」显示成关）。
 */
function reviveEffectOf(v: number | boolean | null | undefined): number {
  return v === true || v === 1 ? 1 : 0
}

// ---------- 字典 ----------

const typeItems = computed(() => dict.items('ITEM_TYPE'))
const armorPartItems = computed(() => dict.items('ARMOR_PART'))
const attrItems = computed(() => dict.items('CHAR_ATTR'))
/** 手持方式（§49.2）：字典 `HAND_HOLD_MODE`——单手 / 双手。 */
const handHoldModeItems = computed(() => dict.items('HAND_HOLD_MODE'))

// ---------- 列表 ----------

const rows = ref<ItemView[]>([])
const loading = ref(false)
const listError = ref('')
/**
 * 筛选。`status` 只有两个取值：
 * - `''`（默认，**不传**）：契约 §26.2 的默认行为 = **只返回启用项**；
 * - `'DISABLED'`：看停用项（§53.3：**店家也可用**，原「仅管理员」；玩家传仍 `40300`）。
 * 刻意**不提供「只看启用」**这个选项：它就是默认行为，多一个会让"传 status=ENABLED 后端认不认"变成新问题。
 */
const filter = reactive<{ itemType: string; status: '' | 'DISABLED' }>({ itemType: '', status: '' })
/** 正在启用 / 停用的那一行（防连点）。 */
const actingId = ref('')

const rowViews = computed(() =>
  rows.value.map((it) => ({
    ...it,
    /** （§53.5）：这一行能不能改 / 启停（`isAdmin || creatorId === 我的 userId`）。 */
    manageable: canManage(it),
    itemTypeLabel: dict.label('ITEM_TYPE', it.itemType),
    armorPartLabel: it.armorPart ? dict.label('ARMOR_PART', it.armorPart) : '—',
    statusLabel: dict.label('ENABLE_STATUS', it.status),
    statusTag: statusTagOf(it.status),
    isEnabled: it.status === 'ENABLED',
    stackableLabel: it.stackable === 1 ? '可堆叠' : '不可堆叠',
    /** 货币行显示「货币」标签（§32.2；后端 `isCurrency` 缺失时按 `itemType` 兜底）。 */
    isCurrency: it.isCurrency === 1 || it.itemType === 'CURRENCY',
    /** 治疗量（§39.2）：只有消耗品可 > 0；`null` / 0 = 不治疗，显示「—」。 */
    healLabel: it.healAmount !== null && it.healAmount !== undefined && it.healAmount > 0 ? String(it.healAmount) : '—',
    /**
     * 武器伤害（§44.2 / §44.4）：只有武器可 > 0；`null` / 0 = 无加成，显示「—」。
     * 与治疗量同一套显示口径——**0 不是值**，显示成 0 会让人以为武器有 0 点伤害修正这回事。
     */
    weaponDamageLabel:
      it.weaponDamage !== null && it.weaponDamage !== undefined && it.weaponDamage > 0
        ? String(it.weaponDamage)
        : '—',
    /**
     * 手持方式（§49.2）：**只有武器有值**（视图口径：武器恒 `ONE_HAND` / `TWO_HAND`，
     * 非武器 `null`）。非武器显示「—」——「不适用」不是「单手」。
     */
    handHoldModeLabel: it.handHoldMode ? dict.label('HAND_HOLD_MODE', it.handHoldMode) || it.handHoldMode : '—',
    /** 攻击距离（§59.1）：只有武器有值；空 / null = 1（后端口径），列表显示「—」= 按默认 1。 */
    attackRangeLabel:
      it.attackRange === null || it.attackRange === undefined ? '—' : String(it.attackRange),
    /**
     * 使用距离（§59.1 / §77.2，批次 80 起 0~99）：空 / null = 1 → 列表显示「—」= 按默认 1；
     * **0 是真实值不是「空」**（0 = 只可以作用于自身），必须显示 `0` 而不是「—」。
     */
    useRangeLabel: it.useRange === null || it.useRange === undefined ? '—' : String(it.useRange),
    /**
     * 作用距离（§76.2 / §76.5）：0~99；读侧后端把 NULL 归一成 0，所以 **0 是真实值不是「空」**
     * （0 = 只作用释放点那一格），列表显示 `0` 而不是「—」，与列头「作用距离」语义一致。
     */
    effectRangeLabel:
      typeof it.effectRange === 'number' && Number.isFinite(it.effectRange) ? String(it.effectRange) : '0',
    /** 复活效果（契约 §75.2）：0 = 无（缺省）/ 1 = 有；列表只给开着的行挂「复活」标签。 */
    reviveEffectOn: reviveEffectOf(it.reviveEffect) === 1,
    effectsLabel:
      it.effects.length === 0
        ? '—'
        : it.effects
            .map((e) => `${dict.label('CHAR_ATTR', e.attrCode) || e.attrCode} ${e.numValue > 0 ? '+' : ''}${e.numValue}`)
            .join('、'),
    /**
     * 增减益行摘要（契约 §78.2 列表列）：`2 条：回血、中毒`；无行 = `—`。
     * 无限回合（`-1`，只有被动技能自身行，物品没有）在名称后标「无限」。
     */
    buffsText: buffsSummaryOf(it.buffs)
  }))
)

const { currentPage, pageSize, total, pagedRows, resetPage } = useClientPagination(rowViews)

async function load(): Promise<void> {
  if (!auth.isShop.value) {
    // 玩家不白跑一次必然 40300 的请求（路由守卫本来就会先挡下）
    rows.value = []
    return
  }
  loading.value = true
  listError.value = ''
  try {
    rows.value = (await itemApi.list({ itemType: filter.itemType || undefined, status: filter.status || undefined })) ?? []
  } catch (e) {
    rows.value = []
    listError.value = errText(e)
  } finally {
    loading.value = false
  }
}

function onFilterChange(): void {
  resetPage()
  void load()
}

function resetFilter(): void {
  filter.itemType = ''
  filter.status = ''
  resetPage()
  void load()
}

// ---------- 建 / 改表单 ----------

interface EffectForm {
  attrCode: string
  /** 置空（用户清掉输入框）时是 `undefined`；提交前先校验，不硬转 0。 */
  numValue: number | undefined
}

interface ItemForm {
  itemName: string
  itemType: string
  armorPart: string
  volume: number | undefined
  capacity: number | undefined
  /** 治疗量（§39.2）：仅消耗品可 > 0；其它类型固定 0。 */
  healAmount: number | undefined
  /** 武器伤害（§44.2）：仅武器可 > 0；其它类型固定 0。 */
  weaponDamage: number | undefined
  /** 手持方式（§49.2）：仅武器可填；其它类型提交时显式 null。 */
  handHoldMode: 'ONE_HAND' | 'TWO_HAND'
  /**
   * 武器攻击距离（§59.1 / §59.2）：**仅武器可填**，1~99 的整数；`undefined` = 空（后端按 1 读）。
   * 其它类型提交时显式 null。
   */
  attackRange: number | undefined
  /**
   * 物品使用距离（§59.1 / §59.2，批次 80 起 §77.2）：**0~99** 的整数；`undefined` / `null` = 空（后端按 1 读）。
   * **0 是合法值**（0 = 只可以作用于自身），只有 `undefined` / `null` 才算「没填」。
   */
  useRange: number | undefined
  /**
   * **作用距离**（契约 **§76.2 / §76.5**，业务规则 **§33 R1**）：`0~99` 的整数，缺省 0。
   * 语义 = 以释放点为中心的切比雪夫距离（格），**0 = 只作用释放点那一格**。
   * 与 `useRange`（使用距离，批次 80 起 0~99、空 = 1、0 = 只可以作用于自身）不是一回事，两者互不影响。
   */
  effectRange: number
  /** 必然先手（§52.2）：0 = 不声明（缺省）/ 1 = 声明；提交与回显都折成 0/1。 */
  firstStrike: number
  /** 复活效果（契约 §75.2 / §75.3）：0 = 无（缺省）/ 1 = 有；提交与回显都折成 0/1。 */
  reviveEffect: number
  stackable: number
  itemDesc: string
  effectDesc: string
  effects: EffectForm[]
  /**
   * **增减益行**（契约 **§78.2**，批次 81 / D102）：一行 = 增减益 + 作用回合数 + 作用对象
   * （自身 / 被使用对象）+ 作用时点（持有 / 使用）。独立于 `effects`（旧属性效果行）。
   * `PUT` 整体替换，所以提交时**始终显式带 `buffs`**（空数组 = 清空）。
   */
  buffs: BuffFormRow[]
  /**
   * **物品图标**（默认素材通用规则 §25 R3 / R5）：**空串 = 用默认物品图标**
   * （与 `ItemView.iconUrl` 的生效值不是一回事）。
   *
   * 表单里绝不存默认图地址（`ImageUploadField` 头注释第 2 条）：一旦把默认图写进这里，
   * 用户保存一次就把它固化成了自定义值，以后换默认图 / 改类型历史物品不跟着变。
   */
  iconUrl: string
}

const dialogVisible = ref(false)
/** `''` = 新建；否则是被编辑的 `itemId`。 */
const editingId = ref('')
const saving = ref(false)
const formError = ref('')

const form = reactive<ItemForm>({
  itemName: '',
  itemType: '',
  armorPart: '',
  volume: 0,
  capacity: undefined,
  healAmount: 0,
  weaponDamage: 0,
  handHoldMode: 'ONE_HAND',
  attackRange: undefined,
  useRange: undefined,
  // 作用距离缺省 0（契约 §76.5：0 = 只作用释放点那一格）
  effectRange: 0,
  firstStrike: 0,
  reviveEffect: 0,
  stackable: 0,
  itemDesc: '',
  effectDesc: '',
  effects: [],
  // 增减益行：无行 = 空数组（契约 §78.2；PUT 整体替换时显式提交空数组 = 清空）
  buffs: [],
  iconUrl: ''
})

const dialogTitle = computed(() => (editingId.value === '' ? '新建物品' : '编辑物品'))
const isArmor = computed(() => form.itemType === 'ARMOR')
const isBackpack = computed(() => form.itemType === 'BACKPACK')
/** 货币物品（§32.2）：体积恒 0、必须可堆叠、不可装备（部位 / 容量为空）。 */
const isCurrency = computed(() => form.itemType === 'CURRENCY')
/** 消耗品（§39.2）：**唯一**允许填治疗量 > 0 的类型。 */
const isConsumable = computed(() => form.itemType === 'CONSUMABLE')
/** 武器（§44.2）：**唯一**允许填武器伤害 > 0 的类型。 */
const isWeapon = computed(() => form.itemType === 'WEAPON')

function resetForm(): void {
  form.itemName = ''
  form.itemType = ''
  form.armorPart = ''
  form.volume = 0
  form.capacity = undefined
  form.healAmount = 0
  form.weaponDamage = 0
  form.handHoldMode = 'ONE_HAND'
  form.attackRange = undefined
  form.useRange = undefined
  // 作用距离缺省 0（契约 §76.5；PUT 整体替换，缺省就显式发 0）
  form.effectRange = 0
  form.firstStrike = 0
  // 复活效果缺省关（契约 §75.3：缺省 0）
  form.reviveEffect = 0
  form.stackable = 0
  form.itemDesc = ''
  form.effectDesc = ''
  form.effects = []
  // 增减益行缺省空（契约 §78.2：无行 = 空数组；PUT 整体替换时显式提交空数组 = 清空）
  form.buffs = []
  // 空串 = 用默认物品图标（默认图地址不进表单，见 `ItemForm.iconUrl` 的注释）
  form.iconUrl = ''
  formError.value = ''
}

/**
 * 从视图取**自定义**物品图标（默认素材通用规则 §25 R4）：`iconIsDefault = true` → 空串。
 *
 * 回填不能直接用 `iconUrl`（生效值）：那会把服务端按类型补的默认图标当成用户填的值，
 * 保存一次就固化下来，以后换默认图 / 改物品类型历史物品不跟着变（§25 R3）。
 */
function customItemIconOf(row: ItemView): string {
  return row.iconIsDefault ? '' : (row.iconUrl ?? '')
}

function openCreate(): void {
  editingId.value = ''
  resetForm()
  dialogVisible.value = true
}

/** 编辑：**按 id 现查**（列表里的 `effects` 可能不完整——详情接口明确带 `effects`）。 */
async function openEdit(row: ItemView): Promise<void> {
  editingId.value = row.itemId
  resetForm()
  form.itemName = row.itemName
  form.itemType = row.itemType
  form.armorPart = row.armorPart ?? ''
  form.volume = row.volume
  form.capacity = row.capacity ?? undefined
  form.healAmount = row.healAmount ?? 0
  form.weaponDamage = row.weaponDamage ?? 0
  form.handHoldMode = row.itemType === 'WEAPON' ? row.handHoldMode ?? 'ONE_HAND' : 'ONE_HAND'
  // （§59.1）：攻击距离仅武器有值；使用距离与类型无关（空 = 1 → 表单用 undefined）
  form.attackRange = row.itemType === 'WEAPON' ? row.attackRange ?? undefined : undefined
  form.useRange = row.useRange ?? undefined
  // §76.2：读侧后端已把 NULL 归一成 0；这里再兜一层，避免旧后端缺字段时表单变 undefined
  form.effectRange = typeof row.effectRange === 'number' && Number.isFinite(row.effectRange) ? row.effectRange : 0
  form.firstStrike = firstStrikeOf(row.firstStrike)
  // 复活效果（契约 §75.2）：后端读侧把 NULL 归一成 0，这里再折一次 0/1 回填
  form.reviveEffect = reviveEffectOf(row.reviveEffect)
  form.stackable = row.stackable
  form.itemDesc = row.itemDesc ?? ''
  form.effectDesc = row.effectDesc ?? ''
  // 增减益行（契约 §78.2）：列表行可能不含子表，先按它回填、稍后用详情覆盖（详情才是权威值）
  form.buffs = buffRowsOfView(row.buffs)
  // 图标（默认素材通用规则 §25 R4）：默认图必须还原成空串，否则保存一次就固化（见 `customItemIconOf`）
  form.iconUrl = customItemIconOf(row)
  dialogVisible.value = true
  try {
    const fresh = await itemApi.get(row.itemId)
    form.itemName = fresh.itemName
    form.itemType = fresh.itemType
    form.armorPart = fresh.armorPart ?? ''
    form.volume = fresh.volume
    form.capacity = fresh.capacity ?? undefined
    // （§39.2）：治疗量只在消耗品上合法；非消耗品的旧值（数据异常）不展示成可提交的值
    form.healAmount = fresh.itemType === 'CONSUMABLE' ? fresh.healAmount ?? 0 : 0
    // （§44.2）：武器伤害只在武器上合法；非武器的旧值（数据异常）同样不展示成可提交的值
    form.weaponDamage = fresh.itemType === 'WEAPON' ? fresh.weaponDamage ?? 0 : 0
    // （§49.2）：手持方式只在武器上合法；武器缺省 / 空 = 单手（后端也归一，前端不区分 null）
    form.handHoldMode =
      fresh.itemType === 'WEAPON' ? fresh.handHoldMode ?? 'ONE_HAND' : 'ONE_HAND'
    // （§59.1）：攻击距离只在武器上合法（非武器的异常旧值不展示成可提交的值）；
    // 使用距离与类型无关，空 / null = 1 → 表单用 undefined 表示「空」
    form.attackRange = fresh.itemType === 'WEAPON' ? fresh.attackRange ?? undefined : undefined
    form.useRange = fresh.useRange ?? undefined
    // §76.2：详情接口是权威值（读侧已把 NULL 归一成 0），同样兜一层类型
    form.effectRange =
      typeof fresh.effectRange === 'number' && Number.isFinite(fresh.effectRange) ? fresh.effectRange : 0
    // （§52.2）：必然先手与物品类型无关；后端按 0/1 返回，统一折成 0/1 回填
    form.firstStrike = firstStrikeOf(fresh.firstStrike)
    // 复活效果（契约 §75.2）：详情接口是权威值，同样折成 0/1（与列表行同一个归一函数）
    form.reviveEffect = reviveEffectOf(fresh.reviveEffect)
    form.stackable = fresh.stackable
    form.itemDesc = fresh.itemDesc ?? ''
    form.effectDesc = fresh.effectDesc ?? ''
    form.effects = (fresh.effects ?? []).map((e) => ({ attrCode: e.attrCode, numValue: e.numValue }))
    // 增减益行（契约 §78.2）：详情接口是权威值（`buffs` 无行 = 空数组）——
    // 拿列表行当证据会把「有增减益行」显示成「没有」，保存一次就整体替换成空数组
    form.buffs = buffRowsOfView(fresh.buffs)
    // 图标回填同样走「默认 → 空串」（§25 R4；详情接口才是权威值，不拿列表行当证据）
    form.iconUrl = customItemIconOf(fresh)
    // 货币物品的合法值由类型推导（· 校验 47）：编辑时也锁成 0 / 1，避免展示出可改的幻象
    if (fresh.itemType === 'CURRENCY') {
      form.volume = 0
      form.stackable = 1
    }
  } catch (e) {
    formError.value = errText(e)
  }
}

/** 类型变化：不适用的两个字段**立刻清空**（否则会带着旧值提交，后端一定 `40000`）。
 *  货币（· 校验 47）还要求**体积 0、可堆叠 1**——这里一并自动锁成合法值。 */
function onTypeChange(): void {
  if (!isArmor.value) {
    form.armorPart = ''
  }
  if (!isBackpack.value) {
    form.capacity = undefined
  }
  // （§39.2）：非消耗品必须没有治疗量——切类型时立刻置 0（否则带着旧值提交必被 40000）
  if (!isConsumable.value) {
    form.healAmount = 0
  }
  // （§44.2）：非武器必须没有武器伤害——同一个理由：旧值不能跟着类型切换混进提交体
  if (!isWeapon.value) {
    form.weaponDamage = 0
  }
  // （§49.2）：手持方式只对武器有意义；非武器固定「单手」占位（提交时显式 null）
  if (!isWeapon.value) {
    form.handHoldMode = 'ONE_HAND'
    // （§59.1）：攻击距离**仅武器可填**——切走武器类型时立刻清空（否则带着旧值提交必被 40000）
    form.attackRange = undefined
  }
  if (isCurrency.value) {
    form.volume = 0
    form.stackable = 1
    form.armorPart = ''
    form.capacity = undefined
  }
  // 物品图标（默认素材通用规则 §25 R3 / R5）：这里**刻意不动** `form.iconUrl`。
  // 默认图由模板的 `:default-url="itemIconOfType(form.itemType)"` 随类型重算——只有 iconUrl
  // 为空（= 用默认图）时预览才跟着类型变；用户已选的自定义图**必须原样保留**（切类型不清图）。
}

function addEffect(): void {
  form.effects.push({ attrCode: '', numValue: undefined })
}

function removeEffect(index: number): void {
  form.effects.splice(index, 1)
}

/**
 * 前端校验（**镜像**契约 §26.2；后端仍会独立校验，前端拦只为少一次白发请求）：
 * 名称必填 ≤200、类型必填、防具必须选部位、背包必须填容量、体积必填且 ≥0，
 * 两个「不适用」字段必须被清空（这里由 `onTypeChange` 保证），效果行必须成对且属性不重复。
 */
function validateForm(): string {
  const name = form.itemName.trim()
  if (name === '') {
    return '物品名必填'
  }
  if (name.length > 200) {
    return '物品名最长 200 个字符'
  }
  if (!form.itemType) {
    return '物品类型必填（取字典 ITEM_TYPE）'
  }
  if (form.itemType === 'ARMOR' && !form.armorPart) {
    return '防具必须选择部位（取字典 ARMOR_PART）—— 其它类型必须为空'
  }
  // 货币物品（· 校验 47）：体积 0、必须可堆叠、不可装备（部位 / 容量为空）。
  // 表单在选类型时已自动锁成这些值；这里再兜一次，防止将来有人把锁去掉。
  if (isCurrency.value) {
    if (form.volume !== 0) {
      return '货币物品的体积必须为 0（选择「货币」类型时会自动锁定）'
    }
    if (form.stackable !== 1) {
      return '货币物品必须可堆叠（选择「货币」类型时会自动锁定）'
    }
    if (form.armorPart || form.capacity !== undefined) {
      return '货币物品不能有部位 / 容量（不适用字段必须为空）'
    }
  }
  if (form.volume === undefined || form.volume === null || !Number.isFinite(form.volume)) {
    return '体积必填（≥ 0 的整数）'
  }
  if (!Number.isInteger(form.volume) || form.volume < 0) {
    return '体积必须是 ≥ 0 的整数'
  }
  if (form.itemType === 'BACKPACK') {
    if (form.capacity === undefined || form.capacity === null || !Number.isFinite(form.capacity)) {
      return '背包必须填容量（≥ 0 的整数）'
    }
    if (!Number.isInteger(form.capacity) || form.capacity < 0) {
      return '背包容量必须是 ≥ 0 的整数'
    }
  }
  // （§39.2）：治疗量仅消耗品可 > 0（0 / 空 = 不治疗）；其它类型必须 0 / 空。
  if (form.healAmount !== undefined && form.healAmount !== null && !Number.isFinite(form.healAmount)) {
    return '治疗量必须是整数'
  }
  const heal = form.healAmount ?? 0
  if (!isConsumable.value && heal !== 0) {
    return '只有「消耗品」可以填治疗量（其它类型必须为 0）'
  }
  if (isConsumable.value && (!Number.isInteger(heal) || heal < 0 || heal > 999)) {
    return '治疗量必须是 0~999 的整数（0 = 不治疗；契约 §39.2）'
  }
  // （§44.4）：武器伤害仅武器可 > 0（0 / 空 = 无加成）；其它类型必须 0 / 空。
  if (form.weaponDamage !== undefined && form.weaponDamage !== null && !Number.isFinite(form.weaponDamage)) {
    return '武器伤害必须是整数'
  }
  const weaponDamage = form.weaponDamage ?? 0
  if (!isWeapon.value && weaponDamage !== 0) {
    return '只有「武器」可以填武器伤害（其它类型必须为 0）'
  }
  if (isWeapon.value && (!Number.isInteger(weaponDamage) || weaponDamage < 0 || weaponDamage > 999)) {
    return '武器伤害必须是 0~999 的整数（0 = 无加成；契约 §44.4）'
  }
  // （§49.2）：手持方式仅武器可填（字典 HAND_HOLD_MODE：ONE_HAND / TWO_HAND）。
  if (isWeapon.value && form.handHoldMode !== 'ONE_HAND' && form.handHoldMode !== 'TWO_HAND') {
    return '手持方式只能是「单手」或「双手」（字典 HAND_HOLD_MODE；契约 §49.2）'
  }
  // （§59.1 / §59.2）：攻击距离**仅武器可填**、1~99；空 = 1（后端归一）。非武器必须为空。
  if (!isWeapon.value && form.attackRange !== undefined && form.attackRange !== null) {
    return '只有「武器」可以填攻击距离（其它类型必须为空；契约 §59.1）'
  }
  if (form.attackRange !== undefined && form.attackRange !== null) {
    if (!Number.isInteger(form.attackRange) || form.attackRange < 1 || form.attackRange > 99) {
      return '攻击距离必须是 1~99 的整数（空 = 1；契约 §59.1）'
    }
  }
  // （§59.1 / §59.2，批次 80 起 §77.2）：使用距离与物品类型无关；空 = 1，填了就必须 0~99 的整数。
  // **0 合法**（= 只可以作用于自身），下界不能写成 1；只有 undefined / null 才是「空」。
  if (form.useRange !== undefined && form.useRange !== null) {
    if (!Number.isInteger(form.useRange) || form.useRange < 0 || form.useRange > 99) {
      return '使用距离必须是 0~99 的整数（空 = 1；0 = 只可以作用于自身；契约 §59.1 / §77.2）'
    }
  }
  // （§76.2 / §76.5）：作用距离与物品类型无关；0~99 的整数（0 = 只作用释放点那一格）。
  if (
    typeof form.effectRange !== 'number' ||
    !Number.isInteger(form.effectRange) ||
    form.effectRange < 0 ||
    form.effectRange > 99
  ) {
    return '作用距离必须是 0~99 的整数（0 = 只作用释放点那一格；契约 §76.2）'
  }
  // 图标地址可选、≤ 500 字符（默认素材通用规则 §25 R5：超长后端回 40000，前端先按同一口径拦）
  if (form.iconUrl.length > 500) {
    return '物品图标地址最长 500 个字符'
  }
  const seen = new Set<string>()
  for (const [index, effect] of form.effects.entries()) {
    if (!effect.attrCode) {
      return `第 ${index + 1} 条效果没选属性`
    }
    if (seen.has(effect.attrCode)) {
      return `属性「${dict.label('CHAR_ATTR', effect.attrCode) || effect.attrCode}」出现了两次：同一属性只能配一条效果`
    }
    seen.add(effect.attrCode)
    if (effect.numValue === undefined || effect.numValue === null || !Number.isFinite(effect.numValue)) {
      return `第 ${index + 1} 条效果的数值必填（整数，可负）`
    }
    if (!Number.isInteger(effect.numValue)) {
      return `第 ${index + 1} 条效果的数值必须是整数`
    }
  }
  // 增减益行（契约 §78.2 校验 1 / 2 / 5 / 6 / 9 / 10）：行数 ≤ 50、增减益必填且不重复、
  // 作用对象 / 作用时点取字典值、回合 1~99、**非消耗品不能配「使用」行**（被使用对象行时点锁定使用）。
  return validateBuffRows(form.buffs, { kind: 'item', consumable: isConsumable.value })
}

async function submit(): Promise<void> {
  formError.value = ''
  const invalid = validateForm()
  if (invalid !== '') {
    formError.value = invalid
    return
  }

  const body: ItemUpsertRequest = {
    itemName: form.itemName.trim(),
    itemType: form.itemType,
    // （§32.2 / 校验 47）：`is_currency = 1 ⟺ item_type = CURRENCY`。
    // 由类型推导而不是单独开关——PUT 是整体替换，省得改货币物品时漏带 1 被后端 40000。
    isCurrency: form.itemType === 'CURRENCY' ? 1 : 0,
    // 不适用 = 显式 null（契约：其它类型必须为空）
    armorPart: form.itemType === 'ARMOR' ? form.armorPart : null,
    volume: Number(form.volume),
    capacity: form.itemType === 'BACKPACK' ? Number(form.capacity) : null,
    // （§39.2）：治疗量仅消耗品可 > 0；其它类型显式提交 0（PUT 整体替换，漏字段会留下旧值）
    healAmount: isConsumable.value ? Number(form.healAmount ?? 0) : 0,
    // （§44.2 / §44.4）：武器伤害仅武器可 > 0；其它类型显式提交 0（同一个整体替换理由）
    weaponDamage: isWeapon.value ? Number(form.weaponDamage ?? 0) : 0,
    // （§49.2）：手持方式仅武器可填；非武器显式 null（PUT 整体替换，漏字段会留下旧值 → 40000）
    handHoldMode: isWeapon.value ? form.handHoldMode : null,
    // （§59.1 / §59.2）：攻击距离仅武器可填（非武器显式 null）；使用距离与类型无关。
    // 空 = 1 是**后端**口径，前端把「空」提交成 null（不是 1）——1 也是合法值，显式 1 会让人分不清
    // 「用户主动填了 1」和「留空按 1」。
    attackRange: isWeapon.value
      ? form.attackRange === undefined || form.attackRange === null
        ? null
        : Number(form.attackRange)
      : null,
    useRange:
      form.useRange === undefined || form.useRange === null ? null : Number(form.useRange),
    // （§76.2 / §76.5）：作用距离 0~99（0 = 只作用释放点那一格）；PUT 整体替换，始终显式提交
    effectRange: Number(form.effectRange ?? 0),
    // 图标地址可选、空串与 null 同等 = 用默认物品图标（默认素材通用规则 §25 R3 / R5）。
    // 空串 = 「跟随物品类型」：默认图是**读侧**由服务端按 itemType 挑的，前端绝不写默认图地址。
    // `PUT` 是整体替换，所以**始终显式提交**（用户点「使用默认图」时发空串，不是省略字段）。
    iconUrl: form.iconUrl.trim(),
    // （§52.2 / §52.5）：必然先手只收 0 / 1；PUT 整体替换，始终显式提交
    firstStrike: firstStrikeOf(form.firstStrike),
    // 契约 §75.3：复活效果只收 0 / 1；PUT 整体替换，始终显式提交
    reviveEffect: reviveEffectOf(form.reviveEffect),
    itemDesc: form.itemDesc.trim() || null,
    effectDesc: form.effectDesc.trim() || null,
    stackable: form.stackable,
    effects: form.effects.map((e) => ({ attrCode: e.attrCode, numValue: Number(e.numValue) })),
    // 契约 §78.2：增减益行嵌在保存接口里；PUT 是**整体替换**，所以**始终显式提交** `buffs`
    // （空数组 = 清空全部行；被使用对象行自动归一为「使用」时点，非消耗品不允许「使用」行）
    buffs: itemBuffsPayload(form.buffs)
  }

  saving.value = true
  try {
    if (editingId.value === '') {
      const created = await itemApi.create(body)
      ElMessage.success(`物品「${created.itemName}」已创建`)
    } else {
      const updated = await itemApi.update(editingId.value, body)
      ElMessage.success(`物品「${updated.itemName}」已保存`)
    }
    dialogVisible.value = false
    await load()
  } catch (e) {
    // 40000 = 字段与类型不匹配 / 效果码值非法 / 名称缺失；40300 = 不是管理员；40415 = 物品没了
    formError.value = errText(e)
  } finally {
    saving.value = false
  }
}

// ---------- 启停（独立端点，幂等）----------

async function toggleStatus(row: ItemView): Promise<void> {
  const enable = !rowViews.value.find((r) => r.itemId === row.itemId)?.isEnabled
  try {
    await ElMessageBox.confirm(
      enable
        ? `确定启用「${row.itemName}」吗？启用后店家 / 玩家的物品选择器里就能看到它。`
        : `确定停用「${row.itemName}」吗？停用后：列表默认不再返回它、加物品会被拒（40000），已持有的物品记录不受影响。`,
      enable ? '启用物品' : '停用物品',
      { type: enable ? 'info' : 'warning', confirmButtonText: enable ? '确认启用' : '确认停用', cancelButtonText: '取消' }
    )
  } catch {
    return // 用户取消：ElMessageBox 用 reject 表示取消，不是错误
  }

  actingId.value = row.itemId
  listError.value = ''
  try {
    if (enable) {
      await itemApi.enable(row.itemId)
      ElMessage.success(`已启用「${row.itemName}」`)
    } else {
      await itemApi.disable(row.itemId)
      ElMessage.success(`已停用「${row.itemName}」`)
    }
    await load()
  } catch (e) {
    listError.value = errText(e)
    ElMessage.error(listError.value)
  } finally {
    actingId.value = ''
  }
}

onMounted(() => {
  void dict.load()
  void load()
})
</script>

<template>
  <div class="wrap">
    <!--
      批次 48（§53.5）：原先「只有管理员能维护」的整页阻拦**已作废**——页面路由是 `shopOnly`，
      店家也能进；写权限收窄到行级（`isAdmin || row.creatorId === 我的 userId`），见操作列。
    -->
    <el-card class="block">
      <template #header>
        <div class="card-header">
          <span class="title">物品定义（{{ rowViews.length }}）</span>
          <div class="filters">
            <el-select
              v-model="filter.itemType"
              class="type-select"
              placeholder="全部类型"
              clearable
              data-testid="item-filter-type"
              @change="onFilterChange"
            >
              <el-option v-for="o in typeItems" :key="o.itemCode" :label="o.itemLabel" :value="o.itemCode" />
            </el-select>
            <el-select
              v-model="filter.status"
              class="status-select"
              placeholder="默认只看启用"
              data-testid="item-filter-status"
              @change="onFilterChange"
            >
              <el-option label="只看启用（默认）" value="" />
              <el-option label="看停用" value="DISABLED" />
            </el-select>
            <el-button @click="resetFilter">重置</el-button>
            <el-button type="primary" :loading="loading" @click="load">刷新</el-button>
            <el-button type="success" data-testid="item-create-button" @click="openCreate">新建物品</el-button>
          </div>
        </div>
      </template>

      <el-alert v-if="listError" :title="listError" type="error" :closable="false" class="alert" data-testid="item-list-error" />

      <el-table v-loading="loading" :data="pagedRows" border data-testid="item-table">
        <!-- 图标列显示服务端给的**生效值**（默认素材通用规则 §25 R4：没自定义图标时就是
             该物品类型的默认物品图标）。用原生 `<img>`：要断言的正是 `src` 本身。 -->
        <el-table-column label="图标" width="88">
          <template #default="{ row }">
            <div class="item-icon-cell">
              <img
                :src="row.iconUrl"
                :alt="row.itemName"
                loading="lazy"
                class="item-icon"
                data-testid="item-icon-cell"
              />
              <el-tag
                v-if="row.iconIsDefault"
                size="small"
                type="info"
                effect="plain"
                class="item-icon-badge"
                data-testid="item-icon-default-badge"
              >
                默认
              </el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="名称" min-width="170">
          <template #default="{ row }">
            <span data-testid="item-name">{{ row.itemName }}</span>
          </template>
        </el-table-column>
        <el-table-column label="类型" width="130">
          <template #default="{ row }">
            <span data-testid="item-type">{{ row.itemTypeLabel }}</span>
            <!-- 批次 25（§32.2）：货币物品单独给一个标签，列表里一眼能认出来 -->
            <el-tag
              v-if="row.isCurrency"
              size="small"
              type="warning"
              class="currency-tag"
              data-testid="item-currency-tag"
            >
              货币
            </el-tag>
            <!-- 契约 §75.2：拥有复活效果的定义单独挂标签，列表里一眼能认出来 -->
            <el-tag
              v-if="row.reviveEffectOn"
              size="small"
              type="success"
              class="revive-tag"
              data-testid="item-revive-tag"
            >
              复活
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="部位" width="100">
          <template #default="{ row }">
            <span data-testid="item-armor-part">{{ row.armorPartLabel }}</span>
          </template>
        </el-table-column>
        <el-table-column label="体积" width="80">
          <template #default="{ row }">
            <span data-testid="item-volume">{{ numText(row.volume) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="容量" width="80">
          <template #default="{ row }">
            <span data-testid="item-capacity">{{ numText(row.capacity) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="堆叠" width="100">
          <template #default="{ row }">
            <span data-testid="item-stackable">{{ row.stackableLabel }}</span>
          </template>
        </el-table-column>
        <!-- 批次 32（§39.2 / §39.7）：治疗量（仅消耗品可 > 0；0 / 空 = 不治疗，显示「—」） -->
        <el-table-column label="治疗量" width="90">
          <template #default="{ row }">
            <span data-testid="item-heal-amount">{{ row.healLabel }}</span>
          </template>
        </el-table-column>
        <!-- 批次 37（§44.2 / §44.6）：武器伤害（仅武器可 > 0；0 / 空 = 无加成，显示「—」） -->
        <el-table-column label="武器伤害" width="90">
          <template #default="{ row }">
            <span data-testid="item-weapon-damage">{{ row.weaponDamageLabel }}</span>
          </template>
        </el-table-column>
        <!-- 批次 43（§49.2 / 校验 65）：手持方式（视图口径：武器恒有值、非武器 null → 显示「—」） -->
        <el-table-column label="手持方式" width="100">
          <template #default="{ row }">
            <span data-testid="item-hand-hold-mode">{{ row.handHoldModeLabel }}</span>
          </template>
        </el-table-column>
        <!-- 批次 55（§59.1）：攻击距离（仅武器可填，1~99；空 = 1 → 显示「—」） -->
        <el-table-column label="攻击距离" width="100">
          <template #default="{ row }">
            <span data-testid="item-attack-range">{{ row.attackRangeLabel }}</span>
          </template>
        </el-table-column>
        <!-- 批次 55（§59.1），批次 80 起 0~99（§77.2）：使用距离（空 = 1 → 显示「—」；0 = 只作用于自身，显示 0） -->
        <el-table-column label="使用距离" width="100">
          <template #default="{ row }">
            <span data-testid="item-use-range">{{ row.useRangeLabel }}</span>
          </template>
        </el-table-column>
        <!-- §76.2 / §76.5：作用距离（0~99 格；0 = 只作用释放点那一格，显示 0） -->
        <el-table-column label="作用距离" width="100">
          <template #default="{ row }">
            <span data-testid="item-effect-range">{{ row.effectRangeLabel }}</span>
          </template>
        </el-table-column>
        <el-table-column label="效果（属性 修正）" min-width="180">
          <template #default="{ row }">
            <span data-testid="item-effects">{{ row.effectsLabel }}</span>
          </template>
        </el-table-column>
        <!-- 批次 81（§78.2）：增减益行摘要（条数 + 名称；物品没有无限回合） -->
        <el-table-column label="增减益" min-width="180">
          <template #default="{ row }">
            <span data-testid="item-row-buffs">{{ row.buffsText }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag size="small" :type="row.statusTag" data-testid="item-status">{{ row.statusLabel }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="190" fixed="right">
          <template #default="{ row }">
            <!--
              批次 48（§53.3 / §53.5）：写权限按创建者归属收窄。能改的行给按钮；
              别人的 / 历史物品（`creatorId = null`）只给「无权维护」提示——点不出必然 40302 的按钮。
            -->
            <template v-if="row.manageable">
              <el-button link type="primary" data-testid="item-edit" @click="openEdit(row)">编辑</el-button>
              <el-button
                v-if="row.isEnabled"
                link
                type="danger"
                :loading="actingId === row.itemId"
                data-testid="item-disable"
                @click="toggleStatus(row)"
              >
                停用
              </el-button>
              <el-button
                v-else
                link
                type="success"
                :loading="actingId === row.itemId"
                data-testid="item-enable"
                @click="toggleStatus(row)"
              >
                启用
              </el-button>
            </template>
            <el-text v-else size="small" type="info" data-testid="item-no-permission">无权维护</el-text>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty :description="listError ? '加载失败，点上面的「刷新」重试' : '没有符合条件的物品（列表默认只返回启用项）'" />
        </template>
      </el-table>

      <ListPagination
        v-model:current-page="currentPage"
        v-model:page-size="pageSize"
        :total="total"
        testid="item-pagination"
        @size-change="resetPage"
      />

      <el-text size="small" type="info" class="note">
        物品定义是全局库：所有已登录用户都能读、店家 / 管理员能建，但「编辑 / 停用 / 启用」只对
        「管理员 / 该物品的创建人」开放（批次 48 · §53.3：店家改别人的物品后端回 40302；本批之前创建的历史
        物品 creatorId 为空，只有管理员能维护）。归属只决定「谁能改」，不改变发放 / 定价口径。
        列表默认只返回启用项；切「看停用」可看停用项（店家也可用）。
        防具必须填部位、背包必须填容量，其它类型的这两个字段必须为空，否则后端回 40000。
        类型选「货币」= 货币物品（批次 25 · §32.2）：体积固定 0、必须可堆叠、不可装备，提交 `isCurrency = 1`；
        其它类型恒提交 `isCurrency = 0`。数值效果取字典 CHAR_ATTR，本批只存不算（不参与战斗计算）。
        「治疗量」（批次 32 · §39.2）只有消耗品可填（1~999，0 = 不治疗），其它类型固定 0；战斗外「使用」只治疗本人。
        「武器伤害」（批次 37 · §44.4）只有武器可填（0~999，0 = 无加成），其它类型固定 0；只被战斗里的
        `WEAPON_DAMAGE` 行动读取（不并入有效属性）。
        「手持方式」（批次 43 · §49.2）只有武器可填（字典 HAND_HOLD_MODE：单手 / 双手，缺省单手），其它类型固定为空；
        双手武器占左右两个手部槽——装备时两槽都必须空，装上后另一手不能再装任何武器（§49.3 / 校验 65）。
        「攻击距离」（批次 55 · §59.1）只有武器可填（1~99 格，空 = 1），非武器固定为空；
        「使用距离」（批次 55 · §59.1，批次 80 起 §77.2 为 0~99 格，空 = 1；**0 = 只可以作用于自身**）
        与类型无关。两处距离的判定都是「距离 ≤ 该值」，超距后端回 40949（语义已从「目标不在邻格」改为
        「目标超出距离」）；使用距离为 0 时只有「距离 0（= 自己所在格）」合法。
        「作用距离」（§76.2）与类型无关（0~99 格，0 = 只作用释放点那一格），按以释放点为中心的
        切比雪夫距离命中范围内**全部角色**（含施放者、不分敌我）。
        「图标」（默认素材通用规则 §25 R3 / R4 / R5）不传就用**按物品类型**挑的默认物品图标；
        列表显示服务端算出的生效值 + 「默认」角标；切换类型只影响默认图的预览，不清已选的自定义图。
      </el-text>
    </el-card>

    <!-- 建 / 改共用一张表单（契约 §26.2 的 POST 与 PUT 是同一套字段） -->
    <el-dialog v-model="dialogVisible" :title="dialogTitle" width="640px" destroy-on-close>
      <el-form label-width="96px">
        <el-form-item label="物品名" required>
          <el-input v-model="form.itemName" maxlength="200" show-word-limit placeholder="必填，≤ 200 字" data-testid="item-name-input" />
        </el-form-item>

        <el-form-item label="类型" required>
          <el-select v-model="form.itemType" placeholder="取字典 ITEM_TYPE" data-testid="item-type-select" @change="onTypeChange">
            <el-option v-for="o in typeItems" :key="o.itemCode" :label="o.itemLabel" :value="o.itemCode" />
          </el-select>
          <el-text v-if="!typeItems.length" size="small" type="warning" class="tip">字典 ITEM_TYPE 未加载（刷新页面重试）</el-text>
        </el-form-item>

        <!--
          默认素材通用规则 §25 R3 / R5：「上传或默认二选一」由**这个控件**保证——
          物品表单恒带 1:1 图标控件，没自定义图时预览的就是**按当前类型**挑的默认物品图标
          （`itemIconOfType`）。所以「没传图标」不是缺值，而是「用默认图」这一合法选择，提交时发空串。

          ⚠️ 默认图随「类型」下拉变化是**只读预览**的变化：`customValue` 非空时控件始终显示
          用户选的自定义图，切换类型**不会**把它清掉；只有空串（= 用默认图）时才跟随类型变。
        -->
        <el-form-item label="图标">
          <ImageUploadField
            v-model:custom-value="form.iconUrl"
            :default-url="itemIconOfType(form.itemType)"
            label="物品图标"
            aspect="portrait"
            :disabled="saving"
            scope="item-icon"
          />
        </el-form-item>

        <!-- 批次 25（§32.2 / 校验 47）：货币物品的合法值由类型自动推导并锁定 -->
        <el-alert
          v-if="isCurrency"
          type="warning"
          :closable="false"
          class="currency-tip"
          data-testid="item-currency-hint"
          title="货币物品：体积固定 0、必须可堆叠、不可装备；部位 / 容量必须为空（提交 isCurrency = 1）。"
        />

        <!-- 只有防具才有部位 -->
        <el-form-item v-if="isArmor" label="防具部位" required>
          <el-select v-model="form.armorPart" placeholder="取字典 ARMOR_PART" data-testid="item-armor-part-select">
            <el-option v-for="o in armorPartItems" :key="o.itemCode" :label="o.itemLabel" :value="o.itemCode" />
          </el-select>
        </el-form-item>

        <el-form-item label="体积" required>
          <el-input-number
            v-model="form.volume"
            :min="0"
            :step="1"
            :precision="0"
            :disabled="isCurrency"
            data-testid="item-volume-input"
          />
          <el-text v-if="isCurrency" size="small" type="info" class="tip" data-testid="item-volume-locked-tip">
            货币物品体积固定为 0（不占仓库容量，已锁定）
          </el-text>
          <el-text v-else size="small" type="info" class="tip">每件占用的体积（≥ 0 的整数，可为 0）</el-text>
        </el-form-item>

        <!-- 只有背包才有容量 -->
        <el-form-item v-if="isBackpack" label="背包容量" required>
          <el-input-number v-model="form.capacity" :min="0" :step="1" :precision="0" data-testid="item-capacity-input" />
          <el-text size="small" type="info" class="tip">可容纳的体积上限（≥ 0 的整数）</el-text>
        </el-form-item>

        <el-form-item label="可堆叠">
          <el-switch
            v-model="form.stackable"
            :active-value="1"
            :inactive-value="0"
            :disabled="isCurrency"
            data-testid="item-stackable-switch"
          />
          <el-text v-if="isCurrency" size="small" type="info" class="tip" data-testid="item-stackable-locked-tip">
            货币物品必须可堆叠（已锁定）
          </el-text>
          <el-text v-else size="small" type="info" class="tip">可堆叠物品不得装上装备槽（40015），只能放背包</el-text>
        </el-form-item>

        <!-- 批次 47（§52.2 / §52.5）：必然先手（0/1，缺省关；与物品类型无关） -->
        <el-form-item label="必然先手">
          <el-switch
            v-model="form.firstStrike"
            :active-value="1"
            :inactive-value="0"
            data-testid="item-first-strike-switch"
          />
          <el-text size="small" type="info" class="tip">
            声明后，该物品被角色已装备（持有中 + 装备槽非空）时先手结算把它排进「必然先手」组（§52.3）。
          </el-text>
        </el-form-item>

        <!-- 契约 §75.2 / §75.3：复活效果（0/1，缺省关）——生命值归 0 的角色只能被拥有复活效果的物品加血 -->
        <el-form-item label="复活效果">
          <el-switch
            v-model="form.reviveEffect"
            :active-value="1"
            :inactive-value="0"
            data-testid="item-form-revive-effect"
          />
          <el-text size="small" type="info" class="tip">
            目标生命值归 0 时，只有拥有复活效果的物品能给它加血（业务规则 §32 R4）；缺省关。
            生命值 > 0 时这一项不影响普通治疗（契约 §75.4 第 4 条）。
          </el-text>
        </el-form-item>

        <!-- 批次 32（§39.2 / §39.7）：治疗量只对「消耗品」开放；其它类型锁定 0（契约要求必须 0 / 空） -->
        <el-form-item label="治疗量">
          <!--
            `:key` 不是装饰：`el-input-number` 只在 onMounted 写 `aria-disabled`，字段从 disabled
            变 enabled 后 ARIA 可能停在 true（与技能页历史上按类型启用数量的字段同一个坑）。
            按「是否消耗品」重挂载，让真人输入与 Playwright 的 enabled 判定都拿到正确语义。
          -->
          <el-input-number
            :key="isConsumable ? 'heal-on' : 'heal-off'"
            v-model="form.healAmount"
            :min="0"
            :max="999"
            :step="1"
            :precision="0"
            :disabled="!isConsumable"
            data-testid="item-heal-amount-input"
          />
          <el-text v-if="isConsumable" size="small" type="info" class="tip" data-testid="item-heal-amount-tip">
            使用该消耗品时恢复的生命值（1~999；0 = 不治疗，满血使用也会消耗 1 件）
          </el-text>
          <el-text v-else size="small" type="info" class="tip" data-testid="item-heal-amount-locked-tip">
            只有「消耗品」可以填治疗量；当前类型固定为 0（已锁定）
          </el-text>
        </el-form-item>

        <!--
          批次 37（§44.2 / §44.4）：武器伤害只对「武器」开放；其它类型**整块不渲染**（提交时显式 0）。
          用 `v-if` 而不是 `:disabled`：字段根本不存在，就不存在「disabled → enabled 后 ARIA 停在旧值」
          那个坑（批次 32 治疗量那次踩过，`el-input-number` 只在挂载时写 `aria-disabled`）。
        -->
        <el-form-item v-if="isWeapon" label="武器伤害">
          <el-input-number
            v-model="form.weaponDamage"
            :min="0"
            :max="999"
            :step="1"
            :precision="0"
            data-testid="item-weapon-damage-input"
          />
          <el-text size="small" type="info" class="tip" data-testid="item-weapon-damage-tip">
            武器提供的伤害修正（0~999；0 = 无加成）。只被战斗里的「武器伤害」行动读取，不并入五项属性。
          </el-text>
        </el-form-item>

        <!--
          批次 43（§49.2 / 校验 65）：手持方式只对「武器」开放；非武器**整块不渲染**（提交时显式 null）。
          与武器伤害同一个理由用 `v-if`：字段不存在，就不存在 disabled → enabled 后 ARIA 停在旧值的坑。
        -->
        <el-form-item v-if="isWeapon" label="手持方式">
          <el-select v-model="form.handHoldMode" data-testid="item-hand-hold-mode-select">
            <el-option
              v-for="o in handHoldModeItems"
              :key="o.itemCode"
              :label="o.itemLabel"
              :value="o.itemCode"
            />
          </el-select>
          <el-text size="small" type="info" class="tip" data-testid="item-hand-hold-mode-tip">
            单手 / 双手（字典 HAND_HOLD_MODE）。双手武器占左右两个手部槽，装备时两槽都必须空（§49.3）。
          </el-text>
        </el-form-item>

        <!--
          批次 55（§59.1 / §59.2）：**攻击距离仅武器可填**（1~99；空 = 1）。
          非武器整块不渲染 + 提交显式 null（与「武器伤害 / 手持方式」同一个 v-if 理由：不制造
          disabled → enabled 后 ARIA 停在旧值的坑）。
        -->
        <el-form-item v-if="isWeapon" label="攻击距离">
          <el-input-number
            v-model="form.attackRange"
            :min="1"
            :max="99"
            :step="1"
            :precision="0"
            placeholder="空 = 1"
            data-testid="item-attack-range-input"
          />
          <el-text size="small" type="info" class="tip" data-testid="item-attack-range-tip">
            武器攻击距离（1~99 格；**空 = 1**）。判定口径是「切比雪夫距离 ≤ 该值」（§59.1 / §60.1）；
            空手（未装备武器）= 1，超距后端回 40949。**批次 80 不放开它的下界**（不能用 0，§77.3）。
          </el-text>
        </el-form-item>

        <!-- 批次 55（§59.1 / §59.2），批次 80 放开下界（§77.2）：物品使用距离与类型无关（0~99；空 = 1；0 = 只作用于自身） -->
        <el-form-item label="使用距离">
          <el-input-number
            v-model="form.useRange"
            :min="0"
            :max="99"
            :step="1"
            :precision="0"
            placeholder="空 = 1"
            data-testid="item-use-range-input"
          />
          <el-text size="small" type="info" class="tip" data-testid="item-use-range-tip">
            物品使用距离（0~99 格；**空 = 1**）。**0 = 只可以作用于自身**（目标只能是使用者本人）；
            与「作用距离」是两个字段（§77.2）。距自己恒合法（距离按 0 算），超距后端回 40949。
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
            data-testid="item-effect-range-input"
          />
          <el-text size="small" type="info" class="tip" data-testid="item-effect-range-tip">
            以释放点为中心的切比雪夫距离（格）；**0 = 只作用释放点那一格**（= 单目标），1 = 3×3、2 = 5×5。
            与上面的「使用距离」是两个字段（§76.2 / §76.5）。
          </el-text>
        </el-form-item>

        <el-form-item label="物品描述">
          <el-input v-model="form.itemDesc" type="textarea" :rows="2" maxlength="2000" show-word-limit data-testid="item-desc-input" />
        </el-form-item>
        <el-form-item label="效果说明">
          <el-input v-model="form.effectDesc" type="textarea" :rows="2" maxlength="2000" show-word-limit data-testid="item-effect-desc-input" />
        </el-form-item>

        <el-form-item label="数值效果">
          <div class="effects">
            <div v-for="(effect, index) in form.effects" :key="index" class="effect-row">
              <el-select v-model="effect.attrCode" placeholder="属性（CHAR_ATTR）" class="effect-attr" data-testid="item-effect-attr">
                <el-option v-for="o in attrItems" :key="o.itemCode" :label="o.itemLabel" :value="o.itemCode" />
              </el-select>
              <el-input-number
                v-model="effect.numValue"
                :step="1"
                :precision="0"
                placeholder="数值（可负）"
                data-testid="item-effect-value"
              />
              <el-button link type="danger" data-testid="item-effect-remove" @click="removeEffect(index)">删掉</el-button>
            </div>
            <el-button data-testid="item-effect-add" @click="addEffect">添加一条效果</el-button>
          </div>
        </el-form-item>

        <!--
          批次 81（契约 §78.2 / 业务规则 §35 R1）：增减益行——增减益 + 作用回合数 + 作用对象
          （自身 / 被使用对象）+ 作用时点（持有 / 使用）。被使用对象 → 时点锁定「使用」；
          非消耗品不能配「使用」行（校验第 10 条，提交前前端先拦）。
        -->
        <el-form-item label="增减益">
          <AbilityBuffRows
            :rows="form.buffs"
            prefix="item-buff"
            kind="item"
            :consumable="isConsumable"
          />
        </el-form-item>
      </el-form>

      <el-alert v-if="formError" :title="formError" type="error" :closable="false" class="alert" data-testid="item-form-error" />

      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" data-testid="item-submit" @click="submit">
          {{ editingId === '' ? '创建' : '保存' }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.wrap {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.block {
  width: 100%;
}
.title {
  font-weight: 600;
}
.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.filters {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.type-select {
  width: 150px;
}
.status-select {
  width: 170px;
}
.alert {
  margin-bottom: 12px;
}
.currency-tag {
  margin-left: 6px;
}
/* 复活效果标签（契约 §75.2）：与货币标签同一套排布 */
.revive-tag {
  margin-left: 6px;
}
.currency-tip {
  margin-bottom: 12px;
}
.note {
  display: block;
  margin-top: 8px;
}
.tip {
  margin-left: 12px;
}
.effects {
  display: flex;
  flex-direction: column;
  gap: 8px;
  width: 100%;
}
.effect-row {
  display: flex;
  align-items: center;
  gap: 8px;
}
.effect-attr {
  width: 160px;
}
/* 物品列表的图标格——1:1 缩略图 + 「默认」角标（默认素材通用规则 §25 R4 的可见标记；角标压在盒内左下） */
.item-icon-cell {
  position: relative;
  width: 40px;
  height: 40px;
}
.item-icon {
  display: block;
  width: 40px;
  height: 40px;
  object-fit: cover;
  border: 1px solid var(--el-border-color-light);
  border-radius: 4px;
  background-color: var(--el-fill-color-light);
}
.item-icon-badge {
  position: absolute;
  left: 0;
  bottom: 0;
  transform: scale(0.66);
  transform-origin: left bottom;
}
</style>
