<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  adminDictApi,
  cellTypeStaminaApi,
  professionApi,
  professionCurveApi,
  raceApi,
  raceAttrApi,
  skillApi,
  talentApi
} from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { DICT_TYPE_LABELS } from '../../constants/dictTypes.generated'
import { auth } from '../../stores/auth'
import { dict } from '../../stores/dict'
import type {
  CellTypeStaminaView,
  DictGroupView,
  DictItemView,
  ProfessionCurveView,
  ProfessionView,
  RaceAttrView,
  RaceView,
  ReplaceRaceAttrsRequest,
  SkillView,
  TalentView
} from '../../api/types'

/**
 * 管理员 · 基础数据维护（`docs/接口契约.md` **§35.4 / §35.5** ；
 * **§36.3 / §36.5** -a 扩展；**§50.6** 新增「职业曲线」页签；
 * **§59.4** 新增「格类型体力」页签；**§68.9** 天赋 / 技能两个页签**已搬出**成独立页）。
 *
 * **五个页签**、五套端点：
 * 1. **字典**：`GET /api/admin/dicts`（**全量含停用**）+ 4 个写端点（新增 / 改名称排序颜色 / 启用 / 停用）。
 *    公开读 `GET /api/dicts` **一行未改**：停用后立刻从公开读消失、再启用立刻恢复，所以本页的
 *    「停用」只该改**状态列**，不该让行消失（§35.2）；
 * 2. **种族 / 职业**：复用既有已冻结的 12 个端点（§27.2）。列表 =
 *    `GET /api/races`（启用）∪ `GET /api/races?status=DISABLED`（管理员）按 `raceId` 合并去重；
 *    此后起每行多「自带能力」弹窗（`GET/PUT .../abilities`，整体替换清单，§36.3），
 *    职业表单 / 列表多 `skillSlotLimit`（0~99，0 = 不能装配技能，空按 3 读）；
 *    **批次 87（契约 §84 / D109）**：种族新建 / 编辑弹窗加**五项基础值**（力量 / 体质 / 精神 / 敏捷 / 魅力），
 *    保存时在种族写完之后调 `PUT /api/race-attrs/{raceId}`（管理员、整体替换；留空 = 未配置 = `NULL`），
 *    列表多「基础值」列（`2/1/0/2/1`，全部未配置显示「未配置」）。
 * 3. **职业曲线**：新增（§50）——`/api/professions/{professionId}/level-exp` 的 5 个端点，
 *    职业下拉（取**启用**职业）→ 表格（等级 / 所需经验 / 状态 / 操作）→「新增行」弹窗 + 行内
 *    「编辑」（只改所需经验）/「停用」/「启用」。**没有删除**（删除一律用停用表达，§50.1 口径 3）。
 * 4. **格类型体力**：新增（§59.1 第 5 条）——`GET/PUT /api/admin/cell-type-stamina` 两个端点。
 *    五行（字典 `MAP_CELL_TYPE`：FLOOR / WALL / OBSTACLE / WATER / RUINS），库中没有的行按默认值
 *    （1 / 1 / 1 / 2 / 1）返回；**建图**时每格的 `move_cost` 取这里（既有地图不回填）。
 *
 * ⚠️ **天赋 / 技能定义不在本页**（§68.1 口径 1）：把它们**提级成独立页**
 * `/talents`、`/skills`，菜单各一项（`audience: 'shop'`），因为店家也要能维护它们，而本页是
 * `adminOnly`。原先那两个页签的 script 状态、方法与 template **已整段删除**（搬走，不是复制）——
 * 本页只保留「种族 / 职业自带能力」弹窗里**读**定义下拉所需的那两个 `list()` 调用。
 *
 * 三条必须由界面体现的口径（照抄契约，不在这里另解释）：
 * - **没有删除**：字典码值 / 种族 / 职业 / 职业曲线都只停用（§35.2 / §27.8 / §50.1）；
 * - **代码列只读**：字典的改接口 `PUT .../items/{id}` **不收 `itemCode`**（§35.2），所以编辑弹窗里
 *   `itemCode` 是禁用输入框；`status` 走独立启停端点，`PUT` 也不收。曲线行同理：`PUT` **只收 `requiredExp`**；
 * - **新建码值恒启用**，且 `dictType` 必须已存在——本页**不提供「新增字典类型」**（§35.1 不做）；
 *   曲线行新增也**恒启用**（§50.2）。
 *
 * 枚举中文一律走字典（约定 6）：状态列用 `ENABLE_STATUS` 的文案，自带能力弹窗里的类型用
 * `TALENT_TYPE` / `SKILL_TYPE`。
 *
 * **字典类型下拉显示中文名 + 支持中文模糊查询**（2026-11-13）：`dictType` 是代码
 * （`AI_DECISION_STATUS` 这种）没人看得懂。中文名不在数据库里（字典是单表方案，没有
 * 「类型中文名」列），来自种子 `dictTypes[]._typeName`，由 `node tools/schema/generate.mjs`
 * 渲染成 `constants/dictTypes.generated.ts`；`--check` 会拦住「加了字典类型没重跑」的漂移。
 *
 * 错误码按后端 `code` 分支提示（§35.3 / §27.4 / §50.4）：`40932` 码值重复（停用项也占名）/
 * `40421` 字典项不存在 / `40422` / `40423` 天赋 / 技能不存在 / `40417` / `40418` 种族 / 职业不存在 /
 * `40429` 曲线行不存在（或不属于该职业）/ `40947` 同职业同等级曲线行已存在 /
 * `40000` 参数不合法 / `40300` 非管理员。
 *
 * 路由：`/admin/base-data`，`meta.adminOnly`（店家 / 玩家敲 URL 会被守卫挡回自己的首页）。
 */

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'
/** 五个页签：字典（D30）/ 种族 / 职业（+28）/ 职业曲线（§50）/ 格类型体力（§59）。 */
type TabName = 'dict' | 'race' | 'profession' | 'curve' | 'cell-stamina'

const isAdmin = computed(() => auth.isAdmin.value)
const activeTab = ref<TabName>('dict')

/** 码值格式（契约 §35.3：`itemCode` 不匹配 → `40000`）。 */
const DICT_CODE_RE = /^[A-Z][A-Z0-9_]{0,63}$/
/** 颜色格式（契约 §35.3：`colorValue` 非 `#RRGGBB` → `40000`）。 */
const COLOR_RE = /^#[0-9A-Fa-f]{6}$/

// ---------- 错误文案（与 ItemListView / AdminGroupView 同一套写法：后端 message 已是人话，前端只补「这一码该怎么办」）----------

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return (
        '参数不合法：请对照契约 §35.3 / §50.3 检查字段——码值 ^[A-Z][A-Z0-9_]{0,63}$、名称必填 ≤ 200、' +
        '排序 0..9999、颜色 #RRGGBB、技能装配上限 0~99、格类型体力 0~99、' +
        '职业曲线的等级 1..999 与所需经验 1..999999、种族基础值 ≥ 0 的整数（留空 = 未配置）'
      )
    case 40300:
      return '需要管理员账号（基础数据只有管理员能维护）'
    case 40417:
      return '种族不存在（可能刚被别的管理员处理过），刷新列表再试'
    case 40418:
      return '职业不存在（可能刚被别的管理员处理过），刷新列表再试'
    case 40421:
      return '字典项不存在，或它不属于这个字典类型，刷新列表再试'
    case 40422:
      // 只剩「自带能力」弹窗会碰它：保存的自带清单里有一个不存在 / 不可见的天赋
      return '天赋不存在，或不在可见范围内（§68.4），刷新「自带能力」弹窗再试'
    case 40423:
      return '技能不存在，或不在可见范围内（§68.4），刷新「自带能力」弹窗再试'
    case 40429:
      return '职业曲线行不存在，或它不属于这个职业，刷新列表再试'
    case 40932:
      return '该字典类型下已存在这个码值（**停用项也占名**），换一个 code 或先启用旧项'
    case 40947:
      return '该职业已存在同等级的曲线行（**停用行也占这个等级**），换一个等级，或直接编辑那一行'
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

/** 数值列的「无值」显示：`null` 是「不适用 / 未填」，不要显示 0。 */
function numText(v: number | null | undefined): string {
  return v === null || v === undefined ? '—' : String(v)
}

/** 状态码 → 中文。**中文来自字典 `ENABLE_STATUS`**（约定 6）；字典没加载时退回码值原文。 */
function statusCodeLabel(code: string): string {
  return dict.label('ENABLE_STATUS', code)
}

/** 字典项的 `status` 是数字（`1` 启用 / `0` 停用，§35.2「新建恒 status = 1」），映射到 `ENABLE_STATUS` 码。 */
function dictStatusCode(status: number | null): string {
  return status === 1 ? 'ENABLED' : 'DISABLED'
}

function dictStatusLabel(status: number | null): string {
  return statusCodeLabel(dictStatusCode(status))
}

function statusTagOf(code: string): TagType {
  switch (code) {
    case 'ENABLED':
      return 'success'
    case 'DISABLED':
      return 'warning'
    default:
      return 'info'
  }
}

/** 颜色色块的样式：值合法才上色，不合法 / 为空就走默认样式（不造假颜色）。 */
function swatchStyle(color: string | null | undefined): Record<string, string> {
  return color && COLOR_RE.test(color) ? { backgroundColor: color } : {}
}

// =====================================================================================
// 页签一：字典码值（契约 §35.2）
// =====================================================================================

const groups = ref<DictGroupView[]>([])
const dictType = ref('')
const dictLoading = ref(false)
const dictError = ref('')
/** 正在启用 / 停用的那一行（防连点）。 */
const dictActingId = ref('')

/**
 * 字典类型的中文名（2026-11-13）：`dictType` 是代码（`AI_DECISION_STATUS` 这种），
 * 下拉里只显示代码没人看得懂。中文名来自种子 `dictTypes[]._typeName`，由
 * `node tools/schema/generate.mjs` 渲染成 `dictTypes.generated.ts`（字典表没有这一列）。
 * 种子没配中文名的类型回退显示代码本身——不造假名字。
 */
function dictTypeLabel(code: string): string {
  return DICT_TYPE_LABELS[code] ?? code
}

/** 类型下拉的搜索词：中文名与代码都能搜（默认过滤只按 label，搜不到代码）。 */
const dictTypeQuery = ref('')

const dictTypeOptions = computed(() => {
  const q = dictTypeQuery.value.trim().toLowerCase()
  if (!q) return groups.value
  return groups.value.filter(
    (g) =>
      dictTypeLabel(g.dictType).toLowerCase().includes(q) || g.dictType.toLowerCase().includes(q)
  )
})

function filterDictType(query: string): void {
  dictTypeQuery.value = query
}

/** 下拉收起时清掉搜索词：否则下次打开只剩上次过滤的那几个类型。 */
function onDictTypeVisibleChange(visible: boolean): void {
  if (!visible) dictTypeQuery.value = ''
}

const dictRows = computed<DictItemView[]>(
  () => groups.value.find((g) => g.dictType === dictType.value)?.items ?? []
)

const dictRowViews = computed(() =>
  dictRows.value.map((it) => ({
    ...it,
    statusLabel: dictStatusLabel(it.status),
    statusTag: (it.status === 1 ? 'success' : 'warning') as TagType,
    isEnabled: it.status === 1,
    colorStyle: swatchStyle(it.colorValue)
  }))
)

async function loadDicts(): Promise<void> {
  if (!isAdmin.value) {
    groups.value = []
    return
  }
  dictLoading.value = true
  dictError.value = ''
  try {
    groups.value = (await adminDictApi.all()) ?? []
    // 首次进入 / 当前类型消失时给一个确定默认值：优先 `ITEM_TYPE`（本页最常见的维护对象）
    if (!dictType.value || !groups.value.some((g) => g.dictType === dictType.value)) {
      dictType.value = groups.value.some((g) => g.dictType === 'ITEM_TYPE')
        ? 'ITEM_TYPE'
        : (groups.value[0]?.dictType ?? '')
    }
  } catch (e) {
    groups.value = []
    dictError.value = errText(e)
  } finally {
    dictLoading.value = false
  }
}

// ---------- 建 / 改码值（同一张弹窗；新建带 code，编辑时 code 禁用）----------

interface DictForm {
  itemCode: string
  itemLabel: string
  sortNo: number | undefined
  colorValue: string
}

const dictDialogVisible = ref(false)
/** `''` = 新建；否则是被编辑的 `dictId`。 */
const dictEditingId = ref('')
const dictSaving = ref(false)
const dictFormError = ref('')
const dictForm = reactive<DictForm>({ itemCode: '', itemLabel: '', sortNo: 0, colorValue: '' })

const dictDialogTitle = computed(() => (dictEditingId.value === '' ? '新建码值' : '编辑码值'))

function resetDictForm(): void {
  dictForm.itemCode = ''
  dictForm.itemLabel = ''
  dictForm.sortNo = 0
  dictForm.colorValue = ''
  dictFormError.value = ''
}

function openDictCreate(): void {
  if (!dictType.value) {
    dictError.value = '先选择一个字典类型（类型是代码里引用的码值集合，本页不能新增类型）'
    return
  }
  dictEditingId.value = ''
  resetDictForm()
  dictDialogVisible.value = true
}

function openDictEdit(row: DictItemView): void {
  dictEditingId.value = row.dictId
  resetDictForm()
  dictForm.itemCode = row.itemCode
  dictForm.itemLabel = row.itemLabel
  dictForm.sortNo = row.sortNo ?? 0
  dictForm.colorValue = row.colorValue ?? ''
  dictDialogVisible.value = true
}

/** 前端校验（**镜像**契约 §35.3；后端仍独立校验，前端拦只为少一次白发请求）。 */
function validateDictForm(): string {
  if (dictEditingId.value === '') {
    const code = dictForm.itemCode.trim()
    if (code === '') {
      return '码值（itemCode）必填'
    }
    if (!DICT_CODE_RE.test(code)) {
      return `码值格式不合法（需匹配 ^[A-Z][A-Z0-9_]{0,63}$）：实际「${code}」`
    }
  }
  const label = dictForm.itemLabel.trim()
  if (label === '') {
    return '名称（itemLabel）必填'
  }
  if (label.length > 200) {
    return '名称最长 200 个字符'
  }
  if (!dictType.value) {
    return '没有选中的字典类型'
  }
  const sortNo = dictForm.sortNo ?? 0
  if (!Number.isInteger(sortNo) || sortNo < 0 || sortNo > 9999) {
    return '排序必须是 0..9999 的整数'
  }
  const color = dictForm.colorValue.trim()
  if (color !== '' && !COLOR_RE.test(color)) {
    return `颜色需为 #RRGGBB 形式（如 #123456）：实际「${color}」`
  }
  return ''
}

async function submitDict(): Promise<void> {
  dictFormError.value = ''
  if (!isAdmin.value) {
    dictFormError.value = '只有管理员能维护字典码值'
    return
  }
  const invalid = validateDictForm()
  if (invalid !== '') {
    dictFormError.value = invalid
    return
  }

  const sortNo = dictForm.sortNo ?? 0
  const colorValue = dictForm.colorValue.trim() || null
  dictSaving.value = true
  try {
    if (dictEditingId.value === '') {
      const code = dictForm.itemCode.trim()
      await adminDictApi.create(dictType.value, {
        itemCode: code,
        itemLabel: dictForm.itemLabel.trim(),
        sortNo,
        colorValue
      })
      ElMessage.success(`码值「${code}」已创建（默认启用）`)
    } else {
      await adminDictApi.update(dictType.value, dictEditingId.value, {
        itemLabel: dictForm.itemLabel.trim(),
        sortNo,
        colorValue
      })
      ElMessage.success('码值已保存')
    }
    dictDialogVisible.value = false
    // 字典缓存也要跟着刷新：其他页面的枚举下拉 / 文案读的是 `stores/dict`（约定 6）
    await Promise.all([loadDicts(), dict.load(true)])
  } catch (e) {
    // 40932 = 同类型下 code 重复（停用项也占名）；40421 = 字典项没了；40000 = 字段不合法
    dictFormError.value = errText(e)
  } finally {
    dictSaving.value = false
  }
}

/** 启用 / 停用（独立端点、**幂等**）。停用后立刻从公开读消失（§35.2），但本页仍看得到它。 */
async function toggleDict(row: DictItemView): Promise<void> {
  const enable = row.status !== 1
  try {
    await ElMessageBox.confirm(
      enable
        ? `确定启用码值「${row.itemLabel}（${row.itemCode}）」吗？启用后它会立刻出现在公开读 / 下拉里。`
        : `确定停用码值「${row.itemLabel}（${row.itemCode}）」吗？停用后：公开读 / 下拉立刻看不到它、` +
            '新写入引用它会按 40000 拒绝，历史数据不改写；随时可以重新启用（停用项仍占码值名）。',
      enable ? '启用码值' : '停用码值',
      { type: enable ? 'info' : 'warning', confirmButtonText: enable ? '确认启用' : '确认停用', cancelButtonText: '取消' }
    )
  } catch {
    return // 用户取消：ElMessageBox 用 reject 表示取消，不是错误
  }

  dictActingId.value = row.dictId
  dictError.value = ''
  try {
    if (enable) {
      await adminDictApi.enable(dictType.value, row.dictId)
      ElMessage.success(`已启用「${row.itemCode}」`)
    } else {
      await adminDictApi.disable(dictType.value, row.dictId)
      ElMessage.success(`已停用「${row.itemCode}」（仍占码值名）`)
    }
    await Promise.all([loadDicts(), dict.load(true)])
  } catch (e) {
    dictError.value = errText(e)
    ElMessage.error(dictError.value)
  } finally {
    dictActingId.value = ''
  }
}

// =====================================================================================
// 页签二：种族（契约 §27.2 的 6 个端点，只是补管理入口）
// =====================================================================================

const races = ref<RaceView[]>([])
const raceLoading = ref(false)
const raceError = ref('')
const raceActingId = ref('')

// ---- 批次 87（契约 §84 / D109）：种族五项基础值（`GET/PUT /api/race-attrs`）----

/**
 * 五项基础值的**唯一顺序**（冻结稿 §2；与 `T_RACE_ATTR` 五列同名，也是弹窗 testid 的后缀）：
 * 力量 / 体质 / 精神 / 敏捷 / 魅力。
 */
type RaceAttrKey = 'strength' | 'constitution' | 'spirit' | 'agility' | 'charm'

const RACE_ATTR_FIELDS: Array<{ key: RaceAttrKey; label: string }> = [
  { key: 'strength', label: '力量' },
  { key: 'constitution', label: '体质' },
  { key: 'spirit', label: '精神' },
  { key: 'agility', label: '敏捷' },
  { key: 'charm', label: '魅力' }
]

/** `GET /api/race-attrs` 按 `raceId` 建的映射（列表「基础值」列与编辑弹窗回显的唯一来源）。 */
const raceAttrsById = ref<Map<string, RaceAttrView>>(new Map())
/** 基础值列表读失败：**不阻断**种族列表，只提示一次、该列显示「未配置」（冻结稿 §3 第 1 条）。 */
const raceAttrsError = ref('')

/** 五项值（`null` / `undefined` 都算未配置）→ 紧凑文本 `力/体/精/敏/魅`；全部未配置 → 「未配置」。 */
function raceAttrTextOf(attr: RaceAttrView | undefined): string {
  if (!attr) {
    return '未配置'
  }
  const values = RACE_ATTR_FIELDS.map((row) => attr[row.key])
  if (values.every((v) => v === null || v === undefined)) {
    return '未配置'
  }
  return values.map((v) => (v === null || v === undefined ? '未配置' : String(v))).join('/')
}

const raceRowViews = computed(() =>
  races.value.map((r) => ({
    ...r,
    statusLabel: statusCodeLabel(r.status),
    statusTag: statusTagOf(r.status),
    isEnabled: r.status === 'ENABLED',
    attrText: raceAttrTextOf(raceAttrsById.value.get(r.raceId))
  }))
)

/**
 * 启用 ∪ 停用，按 `raceId` 去重合并（§35.4：管理员能看到停用项）。
 *
 * 基础值（批次 87）与种族列表**并行**读；它失败时只置 {@link raceAttrsError}，
 * 种族列表照常可用（「基础值」列显示「未配置」），不把整页打成错误。
 */
async function loadRaces(): Promise<void> {
  if (!isAdmin.value) {
    races.value = []
    return
  }
  raceLoading.value = true
  raceError.value = ''
  raceAttrsError.value = ''
  try {
    const [enabled, disabled, attrList] = await Promise.all([
      raceApi.list(),
      raceApi.listDisabled(),
      raceAttrApi.list().catch((e: unknown) => {
        raceAttrsError.value = errText(e)
        return [] as RaceAttrView[]
      })
    ])
    const merged = new Map<string, RaceView>()
    for (const r of [...(enabled ?? []), ...(disabled ?? [])]) {
      if (r?.raceId && !merged.has(r.raceId)) {
        merged.set(r.raceId, r)
      }
    }
    const attrMap = new Map<string, RaceAttrView>()
    for (const a of attrList ?? []) {
      if (a?.raceId) {
        attrMap.set(a.raceId, a)
      }
    }
    races.value = Array.from(merged.values())
    raceAttrsById.value = attrMap
  } catch (e) {
    races.value = []
    raceAttrsById.value = new Map()
    raceError.value = errText(e)
  } finally {
    raceLoading.value = false
  }
}

interface RaceForm {
  raceName: string
  raceDesc: string
  /** 五项基础值（批次 87）：`null` / `undefined` = 留空 = 未配置（保存时写 `NULL`）。 */
  strength: number | null | undefined
  constitution: number | null | undefined
  spirit: number | null | undefined
  agility: number | null | undefined
  charm: number | null | undefined
}

const raceDialogVisible = ref(false)
const raceEditingId = ref('')
const raceSaving = ref(false)
const raceFormError = ref('')
const raceForm = reactive<RaceForm>({
  raceName: '',
  raceDesc: '',
  strength: null,
  constitution: null,
  spirit: null,
  agility: null,
  charm: null
})

const raceDialogTitle = computed(() => (raceEditingId.value === '' ? '新建种族' : '编辑种族'))

/** 清空 / 回填五项（新建清空；编辑用 `GET /api/race-attrs` 的映射回显，无行 / 列空 → 空输入）。 */
function fillRaceAttrs(attr: RaceAttrView | undefined): void {
  for (const row of RACE_ATTR_FIELDS) {
    raceForm[row.key] = attr?.[row.key] ?? null
  }
}

function openRaceCreate(): void {
  raceEditingId.value = ''
  raceForm.raceName = ''
  raceForm.raceDesc = ''
  fillRaceAttrs(undefined)
  raceFormError.value = ''
  raceDialogVisible.value = true
}

function openRaceEdit(row: RaceView): void {
  raceEditingId.value = row.raceId
  raceForm.raceName = row.raceName
  raceForm.raceDesc = row.raceDesc ?? ''
  fillRaceAttrs(raceAttrsById.value.get(row.raceId))
  raceFormError.value = ''
  raceDialogVisible.value = true
}

/** 五项基础值校验：**有值必须 ≥ 0 的整数**；留空放行（= 未配置）。后端 `40000` 兜底。 */
function validateRaceAttrs(): string {
  for (const row of RACE_ATTR_FIELDS) {
    const value = raceForm[row.key]
    if (value === null || value === undefined) {
      continue
    }
    if (!Number.isInteger(value)) {
      return `${row.label}基础值必须是整数（留空 = 未配置；小数不允许）`
    }
    if (value < 0) {
      return `${row.label}基础值不能为负数（留空 = 未配置）`
    }
  }
  return ''
}

/** 五项是否**任一有值**（新建时全空就不建 `T_RACE_ATTR` 行 = 未配置）。 */
function hasRaceAttrsValue(): boolean {
  return RACE_ATTR_FIELDS.some((row) => {
    const value = raceForm[row.key]
    return value !== null && value !== undefined
  })
}

/** 整体替换的请求体：五项**全部显式上送**（空 = `null`），不靠「缺省」表达清空（冻结稿 §2）。 */
function raceAttrsBody(): ReplaceRaceAttrsRequest {
  return {
    strength: raceForm.strength ?? null,
    constitution: raceForm.constitution ?? null,
    spirit: raceForm.spirit ?? null,
    agility: raceForm.agility ?? null,
    charm: raceForm.charm ?? null
  }
}

function validateRaceForm(): string {
  const name = raceForm.raceName.trim()
  if (name === '') {
    return '种族名称必填'
  }
  if (name.length > 200) {
    return '种族名称最长 200 个字符'
  }
  if (raceForm.raceDesc.length > 2000) {
    return '种族说明最长 2000 个字符'
  }
  return validateRaceAttrs()
}

async function submitRace(): Promise<void> {
  raceFormError.value = ''
  if (!isAdmin.value) {
    raceFormError.value = '只有管理员能维护种族'
    return
  }
  const invalid = validateRaceForm()
  if (invalid !== '') {
    raceFormError.value = invalid
    return
  }
  const body = { raceName: raceForm.raceName.trim(), raceDesc: raceForm.raceDesc.trim() || null }
  const creating = raceEditingId.value === ''
  let raceId = raceEditingId.value
  raceSaving.value = true
  try {
    // 第一段：名称 / 说明（既有逻辑）：新建 → POST，编辑 → PUT。
    try {
      if (creating) {
        const created = await raceApi.create(body)
        raceId = created.raceId
        // ⚠️ 立刻转入「编辑态」：第二段失败后用户重试时走 PUT，不会把同一个种族再 POST 一遍
        //   （否则一失败就建出同名重复种族）。此时弹窗标题变成「编辑种族」是有意的。
        raceEditingId.value = created.raceId
      } else {
        await raceApi.update(raceId, body)
      }
    } catch (e) {
      raceFormError.value = errText(e)
      return
    }

    // 第二段：五项基础值（整体替换）。**新建且五项全空** → 不建行（= 未配置）；
    // 编辑无论空不空都要 PUT——把某一项清空也要落 NULL，这就是「整体替换」的语义。
    if (!creating || hasRaceAttrsValue()) {
      try {
        await raceAttrApi.replace(raceId, raceAttrsBody())
      } catch (e) {
        raceFormError.value =
          `名称 / 说明已保存，基础值保存失败：${errText(e)}。` +
          '弹窗保留，改好后点「保存」只重试基础值（不会重复创建种族）。'
        await loadRaces()
        return
      }
    }

    ElMessage.success(
      creating ? `种族「${body.raceName}」已创建（默认启用）` : `种族「${body.raceName}」已保存`
    )
    raceDialogVisible.value = false
    await loadRaces()
  } finally {
    raceSaving.value = false
  }
}

async function toggleRace(row: RaceView): Promise<void> {
  const enable = row.status !== 'ENABLED'
  try {
    await ElMessageBox.confirm(
      enable
        ? `确定启用种族「${row.raceName}」吗？启用后建卡下拉里会重新出现它。`
        : `确定停用种族「${row.raceName}」吗？停用后建卡下拉里立刻看不到它（历史卡不受影响），随时可以重新启用。`,
      enable ? '启用种族' : '停用种族',
      { type: enable ? 'info' : 'warning', confirmButtonText: enable ? '确认启用' : '确认停用', cancelButtonText: '取消' }
    )
  } catch {
    return
  }

  raceActingId.value = row.raceId
  raceError.value = ''
  try {
    if (enable) {
      await raceApi.enable(row.raceId)
      ElMessage.success(`已启用「${row.raceName}」`)
    } else {
      await raceApi.disable(row.raceId)
      ElMessage.success(`已停用「${row.raceName}」`)
    }
    await loadRaces()
  } catch (e) {
    raceError.value = errText(e)
    ElMessage.error(raceError.value)
  } finally {
    raceActingId.value = ''
  }
}

// =====================================================================================
// 页签三：职业（与种族一一对应，`/api/professions`）
// =====================================================================================

const professions = ref<ProfessionView[]>([])
const professionLoading = ref(false)
const professionError = ref('')
const professionActingId = ref('')

const professionRowViews = computed(() =>
  professions.value.map((p) => ({
    ...p,
    statusLabel: statusCodeLabel(p.status),
    statusTag: statusTagOf(p.status),
    isEnabled: p.status === 'ENABLED'
  }))
)

async function loadProfessions(): Promise<void> {
  if (!isAdmin.value) {
    professions.value = []
    return
  }
  professionLoading.value = true
  professionError.value = ''
  try {
    const [enabled, disabled] = await Promise.all([professionApi.list(), professionApi.listDisabled()])
    const merged = new Map<string, ProfessionView>()
    for (const p of [...(enabled ?? []), ...(disabled ?? [])]) {
      if (p?.professionId && !merged.has(p.professionId)) {
        merged.set(p.professionId, p)
      }
    }
    professions.value = Array.from(merged.values())
  } catch (e) {
    professions.value = []
    professionError.value = errText(e)
  } finally {
    professionLoading.value = false
  }
}

interface ProfessionForm {
  professionName: string
  professionDesc: string
  /** 同时装配技能数量上限（0~99，0 = 不能装配技能；契约 §36.3 / §36.4）。 */
  skillSlotLimit: number | undefined
}

const professionDialogVisible = ref(false)
const professionEditingId = ref('')
const professionSaving = ref(false)
const professionFormError = ref('')
const professionForm = reactive<ProfessionForm>({
  professionName: '',
  professionDesc: '',
  skillSlotLimit: 3
})

const professionDialogTitle = computed(() =>
  professionEditingId.value === '' ? '新建职业' : '编辑职业'
)

function openProfessionCreate(): void {
  professionEditingId.value = ''
  professionForm.professionName = ''
  professionForm.professionDesc = ''
  // 契约 §36.3：不传 = 后端按 3 处理；表单默认就显示 3，避免"看起来没填"却被按 3 存
  professionForm.skillSlotLimit = 3
  professionFormError.value = ''
  professionDialogVisible.value = true
}

function openProfessionEdit(row: ProfessionView): void {
  professionEditingId.value = row.professionId
  professionForm.professionName = row.professionName
  professionForm.professionDesc = row.professionDesc ?? ''
  // 后端把库内为空读成 3（§36.3）；这里兜一次，避免 `undefined` 让输入框空着
  professionForm.skillSlotLimit = row.skillSlotLimit ?? 3
  professionFormError.value = ''
  professionDialogVisible.value = true
}

function validateProfessionForm(): string {
  const name = professionForm.professionName.trim()
  if (name === '') {
    return '职业名称必填'
  }
  if (name.length > 200) {
    return '职业名称最长 200 个字符'
  }
  if (professionForm.professionDesc.length > 2000) {
    return '职业说明最长 2000 个字符'
  }
  const slotLimit = professionForm.skillSlotLimit
  if (slotLimit === undefined || slotLimit === null || !Number.isInteger(slotLimit)) {
    return '技能装配数量上限必填（0~99 的整数，0 = 不能装配技能）'
  }
  if (slotLimit < 0 || slotLimit > 99) {
    return `技能装配数量上限必须在 0~99 之间（契约 §36.4）：实际 ${slotLimit}`
  }
  return ''
}

async function submitProfession(): Promise<void> {
  professionFormError.value = ''
  if (!isAdmin.value) {
    professionFormError.value = '只有管理员能维护职业'
    return
  }
  const invalid = validateProfessionForm()
  if (invalid !== '') {
    professionFormError.value = invalid
    return
  }
  const body = {
    professionName: professionForm.professionName.trim(),
    professionDesc: professionForm.professionDesc.trim() || null,
    // 0 是合法值（= 不能装配技能），所以不能用 `|| 3` 之类把 0 吞掉
    skillSlotLimit: Number(professionForm.skillSlotLimit)
  }
  professionSaving.value = true
  try {
    if (professionEditingId.value === '') {
      const created = await professionApi.create(body)
      ElMessage.success(`职业「${created.professionName}」已创建（默认启用）`)
    } else {
      const updated = await professionApi.update(professionEditingId.value, body)
      ElMessage.success(`职业「${updated.professionName}」已保存`)
    }
    professionDialogVisible.value = false
    await loadProfessions()
  } catch (e) {
    professionFormError.value = errText(e)
  } finally {
    professionSaving.value = false
  }
}

async function toggleProfession(row: ProfessionView): Promise<void> {
  const enable = row.status !== 'ENABLED'
  try {
    await ElMessageBox.confirm(
      enable
        ? `确定启用职业「${row.professionName}」吗？启用后建卡下拉里会重新出现它。`
        : `确定停用职业「${row.professionName}」吗？停用后建卡下拉里立刻看不到它（历史卡不受影响），随时可以重新启用。`,
      enable ? '启用职业' : '停用职业',
      { type: enable ? 'info' : 'warning', confirmButtonText: enable ? '确认启用' : '确认停用', cancelButtonText: '取消' }
    )
  } catch {
    return
  }

  professionActingId.value = row.professionId
  professionError.value = ''
  try {
    if (enable) {
      await professionApi.enable(row.professionId)
      ElMessage.success(`已启用「${row.professionName}」`)
    } else {
      await professionApi.disable(row.professionId)
      ElMessage.success(`已停用「${row.professionName}」`)
    }
    await loadProfessions()
  } catch (e) {
    professionError.value = errText(e)
    ElMessage.error(professionError.value)
  } finally {
    professionActingId.value = ''
  }
}

// =====================================================================================
// 页签四：职业经验曲线（契约 §50）
//
// 曲线是**职业轨升级**的唯一数据源（`CharacterProgressService#curveOf` 只读 `status = ENABLED` 的行、
// 按 `professionLevel` 升序累加）。本页只做维护，不解释升级算法。
// 口径（照抄契约，别在页面里另解释）：
// - **职业下拉取启用职业**（§50.6）：`GET /api/professions` 默认只返回启用项（§27.1）；
// - 列表 = 启用 ∪ 停用（`GET .../level-exp` 默认只出启用行；管理员再读 `?status=DISABLED` 合并）——
//   停用行必须留在维护列表里，否则没有「启用」入口（§50.2 没有删除端点）；
// - **新增恒启用**；`PUT` **只收 `requiredExp`**（等级只读，启停走独立端点且幂等）；
// - 无曲线时显示「该职业还没有曲线，职业轨不会升级」——**职业轨不升级是数据缺失，不是 bug**（§50.6）；
// - 停用一行 = **该级门槛消失**，升级判定按剩余启用行继续；已超过该级的角色不会被降级（§50.10）。
// =====================================================================================

/** 职业下拉只取**启用**职业（停用职业不参与维护；再启用后曲线仍在）。 */
const curveProfessions = ref<ProfessionView[]>([])
const curveProfessionId = ref('')
const curveProfessionsLoading = ref(false)
const curveRows = ref<ProfessionCurveView[]>([])
const curveLoading = ref(false)
const curveError = ref('')
/** 正在启用 / 停用的那一行（防连点）。 */
const curveActingId = ref('')

const curveRowViews = computed(() =>
  curveRows.value.map((r) => ({
    ...r,
    statusLabel: statusCodeLabel(r.status),
    statusTag: statusTagOf(r.status),
    isEnabled: r.status === 'ENABLED'
  }))
)

const curveProfessionName = computed(
  () => curveProfessions.value.find((p) => p.professionId === curveProfessionId.value)?.professionName ?? ''
)

/** 表格空态文案：契约 §50.6 的原文必须出现在「选了职业但没有行」时。 */
const curveEmptyText = computed(() => {
  if (curveError.value) {
    return '加载失败，点上面的「刷新」重试'
  }
  if (!curveProfessionId.value) {
    return '先选择一个启用职业（职业下拉取自启用职业）'
  }
  return '该职业还没有曲线，职业轨不会升级'
})

/** 只重读职业下拉（不重读曲线行）：进页签 / 刷新时由 `refreshCurveTab` 串起来调。 */
async function loadCurveProfessions(): Promise<void> {
  if (!isAdmin.value) {
    curveProfessions.value = []
    return
  }
  curveProfessionsLoading.value = true
  curveError.value = ''
  try {
    // 公开列表默认只返回启用项（§27.1），正好就是 §50.6 要的「取启用职业」
    const list = (await professionApi.list()) ?? []
    curveProfessions.value = list.filter((p) => p.status === 'ENABLED')
    if (
      !curveProfessionId.value ||
      !curveProfessions.value.some((p) => p.professionId === curveProfessionId.value)
    ) {
      // 首次进入 / 当前职业被停用：给一个确定默认值（有职业就选第一个）
      curveProfessionId.value = curveProfessions.value[0]?.professionId ?? ''
    }
  } catch (e) {
    curveProfessions.value = []
    curveError.value = errText(e)
  } finally {
    curveProfessionsLoading.value = false
  }
}

/** 读所选职业的曲线行：启用 ∪ 停用，按 `levelExpId` 去重、按等级升序（后端已排序，这里再兜一次）。 */
async function loadCurve(): Promise<void> {
  const professionId = curveProfessionId.value
  if (!isAdmin.value || !professionId) {
    curveRows.value = []
    return
  }
  curveLoading.value = true
  curveError.value = ''
  try {
    const [enabled, disabled] = await Promise.all([
      professionCurveApi.list(professionId),
      professionCurveApi.list(professionId, 'DISABLED')
    ])
    // 连点 / 快速切职业时，旧响应可能后到：只认当前选中职业的结果
    if (curveProfessionId.value !== professionId) {
      return
    }
    const merged = new Map<string, ProfessionCurveView>()
    for (const r of [...(enabled ?? []), ...(disabled ?? [])]) {
      if (r?.levelExpId && !merged.has(r.levelExpId)) {
        merged.set(r.levelExpId, r)
      }
    }
    curveRows.value = Array.from(merged.values()).sort(
      (a, b) => a.professionLevel - b.professionLevel
    )
  } catch (e) {
    curveRows.value = []
    curveError.value = errText(e)
  } finally {
    curveLoading.value = false
  }
}

/** 进页签 / 点「刷新」：先重读启用职业（可能刚在「职业」页签新增 / 启停），再读曲线行。 */
async function refreshCurveTab(): Promise<void> {
  await loadCurveProfessions()
  await loadCurve()
}

function onCurveProfessionChange(): void {
  void loadCurve()
}

// ---------- 新增 / 编辑曲线行（同一张弹窗；编辑时等级只读、只改所需经验）----------

interface CurveForm {
  professionLevel: number | undefined
  requiredExp: number | undefined
}

const curveDialogVisible = ref(false)
/** `''` = 新增行；否则是被编辑的 `levelExpId`。 */
const curveEditingId = ref('')
const curveSaving = ref(false)
const curveFormError = ref('')
const curveForm = reactive<CurveForm>({ professionLevel: 1, requiredExp: 100 })

const curveDialogTitle = computed(() => (curveEditingId.value === '' ? '新增曲线行' : '编辑曲线行'))

function resetCurveForm(): void {
  curveForm.professionLevel = 1
  curveForm.requiredExp = 100
  curveFormError.value = ''
}

function openCurveCreate(): void {
  if (!curveProfessionId.value) {
    curveError.value = '先在职业下拉里选一个启用职业'
    return
  }
  curveEditingId.value = ''
  resetCurveForm()
  // 默认等级给「当前最大等级 + 1」（上限 999）：少点几次；仍可手改（§50.10 允许空档）
  const maxLevel = curveRows.value.reduce((max, r) => Math.max(max, r.professionLevel), 0)
  curveForm.professionLevel = maxLevel >= 999 ? 999 : maxLevel + 1
  curveDialogVisible.value = true
}

function openCurveEdit(row: ProfessionCurveView): void {
  curveEditingId.value = row.levelExpId
  resetCurveForm()
  curveForm.professionLevel = row.professionLevel
  curveForm.requiredExp = row.requiredExp
  curveDialogVisible.value = true
}

/** 前端校验（**镜像**契约 §50.3；后端仍独立校验，前端拦只为少一次白发请求）。 */
function validateCurveForm(): string {
  if (curveEditingId.value === '') {
    const level = curveForm.professionLevel
    if (level === undefined || level === null || !Number.isInteger(level) || level < 1 || level > 999) {
      return `职业等级必须是 1..999 的整数（契约 §50.3）：实际 ${JSON.stringify(level)}`
    }
  }
  const exp = curveForm.requiredExp
  if (exp === undefined || exp === null || !Number.isInteger(exp) || exp < 1 || exp > 999999) {
    return `所需经验必须是 1..999999 的整数（契约 §50.3；0 / 负数会让该级永远升不上去）：实际 ${JSON.stringify(exp)}`
  }
  return ''
}

async function submitCurve(): Promise<void> {
  curveFormError.value = ''
  if (!isAdmin.value) {
    curveFormError.value = '只有管理员能维护职业曲线'
    return
  }
  const professionId = curveProfessionId.value
  if (!professionId) {
    curveFormError.value = '先在职业下拉里选一个启用职业'
    return
  }
  const invalid = validateCurveForm()
  if (invalid !== '') {
    curveFormError.value = invalid
    return
  }
  curveSaving.value = true
  try {
    if (curveEditingId.value === '') {
      const created = await professionCurveApi.create(professionId, {
        professionLevel: Number(curveForm.professionLevel),
        requiredExp: Number(curveForm.requiredExp)
      })
      ElMessage.success(`职业曲线第 ${created.professionLevel} 级已创建（默认启用）`)
    } else {
      const updated = await professionCurveApi.update(professionId, curveEditingId.value, {
        requiredExp: Number(curveForm.requiredExp)
      })
      ElMessage.success(`职业曲线第 ${updated.professionLevel} 级的所需经验已保存`)
    }
    curveDialogVisible.value = false
    await loadCurve()
  } catch (e) {
    // 40947 = 同职业同等级已存在（停用行也占等级）；40429 = 行没了；40000 = 等级 / 经验越界
    curveFormError.value = errText(e)
  } finally {
    curveSaving.value = false
  }
}

async function toggleCurve(row: ProfessionCurveView): Promise<void> {
  const enable = row.status !== 'ENABLED'
  const professionId = curveProfessionId.value
  if (!professionId) {
    return
  }
  try {
    await ElMessageBox.confirm(
      enable
        ? `确定启用职业曲线第 ${row.professionLevel} 级（所需经验 ${row.requiredExp}）吗？启用后它会立刻参与职业轨升级判定。`
        : `确定停用职业曲线第 ${row.professionLevel} 级吗？停用后：该级门槛消失、升级判定按剩余启用行继续，` +
            '已超过该级的角色不会被降级；随时可以重新启用。',
      enable ? '启用曲线行' : '停用曲线行',
      { type: enable ? 'info' : 'warning', confirmButtonText: enable ? '确认启用' : '确认停用', cancelButtonText: '取消' }
    )
  } catch {
    return // 用户取消：ElMessageBox 用 reject 表示取消，不是错误
  }

  curveActingId.value = row.levelExpId
  curveError.value = ''
  try {
    if (enable) {
      await professionCurveApi.enable(professionId, row.levelExpId)
      ElMessage.success(`已启用第 ${row.professionLevel} 级（所需经验 ${row.requiredExp}）`)
    } else {
      await professionCurveApi.disable(professionId, row.levelExpId)
      ElMessage.success(`已停用第 ${row.professionLevel} 级（该级门槛消失）`)
    }
    await loadCurve()
  } catch (e) {
    curveError.value = errText(e)
    ElMessage.error(curveError.value)
  } finally {
    curveActingId.value = ''
  }
}

// =====================================================================================
// 页签五：格类型体力（契约 §59.1 第 5 条 / §59.2；§62.1 改为**按字典动态列出**）
//
// 口径（照抄契约，别在这里另解释）：
// - `GET /api/admin/cell-type-stamina` 返回字典 `MAP_CELL_TYPE` 的**全部码值**（含停用），
//   按字典 `sortNo` 排序；新增码值自动出现（默认消耗 1），**这里不再硬编码 5 类**；
// - 每行一个 `staminaCost`（0~99），保存调用 `PUT /api/admin/cell-type-stamina/{cellType}`；
//   码值不在字典 `40000`、越界 `40000`、非管理员 `40300`；
// - **类型码值的增 / 改 / 停用仍走「字典」页签（`MAP_CELL_TYPE`）**，本页只维护消耗；
//   停用类型不再出现在地图编辑器，但**已建地图格保留原值**（§62.1 第 5 条）。
// =====================================================================================

/** 一行：`cellType` 是键；`label` / `status` 来自后端（字典带出），`draft` 是输入框里**未保存**的值。 */
interface CellStaminaRow {
  cellType: string
  /** 字典中文标签（后端带出；可能为空，展示时退回 `dict.label` / 码值）。 */
  label: string | null
  /**
   * 字典启停状态（停用类型也列出来，方便先设值再启用）。
   *
   * 后端与字典表同口径返回 **`1` / `0`**（不是 `ENABLED` / `DISABLED` 字符串）；
   * 这里类型放宽成联合，页面统一走 {@link isCellTypeEnabled} 归一。
   */
  status: number | string
  staminaCost: number
  draft: number | undefined
}

const cellStaminaRows = ref<CellStaminaRow[]>([])
const cellStaminaLoading = ref(false)
const cellStaminaError = ref('')
/** 正在保存的那一行（防连点）。 */
const cellStaminaSavingType = ref('')

/** 格类型中文：优先用后端带出的 label，其次字典 `MAP_CELL_TYPE`，最后码值原文。 */
function cellTypeLabel(cellType: string): string {
  return dict.label('MAP_CELL_TYPE', cellType) || cellType
}

/**
 * 启停归一：后端返回数字 `1` / `0`（与 `DictItemEntity` 同一口径），
 * 也兼容 `'ENABLED'` / `'DISABLED'` 字符串；缺省按「启用」。
 */
function isCellTypeEnabled(status: number | string | undefined): boolean {
  if (typeof status === 'number') {
    return status === 1
  }
  return (status ?? 'ENABLED').toUpperCase() !== 'DISABLED' && (status ?? '1') !== '0'
}

/** 状态文案：走字典 `ENABLE_STATUS`（启用 / 停用）；字典没加载时用同义兜底。 */
function cellStaminaStatusLabel(row: CellStaminaRow): string {
  const code = isCellTypeEnabled(row.status) ? 'ENABLED' : 'DISABLED'
  return dict.label('ENABLE_STATUS', code) || (code === 'ENABLED' ? '启用' : '停用')
}

/** 行展示文案：`label（code）`。 */
function cellStaminaLabel(row: CellStaminaRow): string {
  return `${row.label || cellTypeLabel(row.cellType)}（${row.cellType}）`
}

async function loadCellTypeStamina(): Promise<void> {
  cellStaminaLoading.value = true
  cellStaminaError.value = ''
  try {
    const list = (await cellTypeStaminaApi.list()) ?? []
    cellStaminaRows.value = list.map((row: CellTypeStaminaView) => ({
      cellType: row.cellType,
      label: row.cellTypeLabel ?? null,
      status: row.status ?? 1,
      staminaCost: row.staminaCost,
      draft: row.staminaCost
    }))
  } catch (e) {
    cellStaminaRows.value = []
    cellStaminaError.value = errText(e)
  } finally {
    cellStaminaLoading.value = false
  }
}

/** 保存一行：前端先按 0~99 拦（镜像后端校验），成功后就地回显、失败给提示。 */
async function saveCellTypeStamina(row: CellStaminaRow): Promise<void> {
  cellStaminaError.value = ''
  const draft = row.draft
  if (draft === undefined || draft === null || !Number.isInteger(draft) || draft < 0 || draft > 99) {
    cellStaminaError.value = `「${cellTypeLabel(row.cellType)}」的体力消耗必须是 0~99 的整数：实际 ${JSON.stringify(draft)}`
    return
  }
  cellStaminaSavingType.value = row.cellType
  try {
    const saved = await cellTypeStaminaApi.update(row.cellType, draft)
    row.staminaCost = saved.staminaCost
    row.draft = saved.staminaCost
    // 后端可能带回新的 label / status（例如刚在字典页改了标签）：就地刷新，避免显示过期文案
    if (saved.cellTypeLabel !== undefined) {
      row.label = saved.cellTypeLabel ?? null
    }
    if (saved.status !== undefined) {
      row.status = saved.status
    }
    ElMessage.success(`已保存「${cellStaminaLabel(row)}」的体力消耗：${saved.staminaCost}`)
  } catch (e) {
    // 40000 = 越界 / 码值不在字典；40300 = 不是管理员
    cellStaminaError.value = errText(e)
    ElMessage.error(cellStaminaError.value)
  } finally {
    cellStaminaSavingType.value = ''
  }
}

// =====================================================================================
// 种族 / 职业「自带能力」弹窗（契约 §36.3：管理员**整体替换**自带清单）
//
// 一个弹窗服务两个页签（来源类型决定端点与锚点前缀：`race-abilities-*` / `profession-abilities-*`）：
// - 回显：`GET .../abilities`（只含启用清单行；定义可能已停用 → 选项里补进来并标「已停用」，
//   避免「已挂但下拉里看不到」被静默丢掉）；
// - 保存：`PUT {talentIds, skillIds}`——不在新列表里的已有行由后端置 `DISABLED`（不删行，§36.3）；
// - 保存后**关闭弹窗**；重开时重新 GET，界面不靠回包猜（回包形状未在契约冻结）。
// =====================================================================================

type AbilityOwnerKind = 'race' | 'profession'

const abilitiesVisible = ref(false)
const abilitiesKind = ref<AbilityOwnerKind>('race')
const abilitiesTargetId = ref('')
const abilitiesTargetName = ref('')
const abilitiesLoading = ref(false)
const abilitiesSaving = ref(false)
const abilitiesError = ref('')
const abilityTalentOptions = ref<TalentView[]>([])
const abilitySkillOptions = ref<SkillView[]>([])
const abilitiesForm = reactive<{ talentIds: string[]; skillIds: string[] }>({ talentIds: [], skillIds: [] })

const abilitiesTitle = computed(
  () => `${abilitiesKind.value === 'race' ? '种族' : '职业'}自带能力：${abilitiesTargetName.value}`
)

/** 弹窗内锚点按来源类型分（与命名风格一致）：`race-abilities-dialog` 等。 */
function abilitiesTestId(suffix: string): string {
  return `${abilitiesKind.value}-abilities-${suffix}`
}

function talentOptionLabel(t: TalentView): string {
  const typeLabel = dict.label('TALENT_TYPE', t.talentType) || t.talentType
  return `${t.talentName}（${typeLabel}）${t.status === 'ENABLED' ? '' : '·已停用'}`
}

function skillOptionLabel(s: SkillView): string {
  const typeLabel = dict.label('SKILL_TYPE', s.skillType) || s.skillType
  return `${s.skillName}（${typeLabel}）${s.status === 'ENABLED' ? '' : '·已停用'}`
}

/** 启用项 ∪ 当前已挂（可能已停用）的定义，按 id 去重。 */
function mergeById<T>(base: T[], extra: T[], idOf: (item: T) => string): T[] {
  const merged = [...base]
  const seen = new Set(base.map(idOf))
  for (const item of extra) {
    const id = idOf(item)
    if (!seen.has(id)) {
      merged.push(item)
      seen.add(id)
    }
  }
  return merged
}

async function openAbilities(kind: AbilityOwnerKind, id: string, name: string): Promise<void> {
  abilitiesKind.value = kind
  abilitiesTargetId.value = id
  abilitiesTargetName.value = name
  abilitiesForm.talentIds = []
  abilitiesForm.skillIds = []
  abilityTalentOptions.value = []
  abilitySkillOptions.value = []
  abilitiesError.value = ''
  abilitiesVisible.value = true
  abilitiesLoading.value = true
  try {
    // 三个请求并发：启用天赋选项 / 启用技能选项 / 当前清单（登录即可读，§36.3）
    const [talentOptions, skillOptions, current] = await Promise.all([
      talentApi.list(),
      skillApi.list(),
      kind === 'race' ? raceApi.abilities(id) : professionApi.abilities(id)
    ])
    const attachedTalents = current?.talents ?? []
    const attachedSkills = current?.skills ?? []
    abilityTalentOptions.value = mergeById(talentOptions ?? [], attachedTalents, (t) => t.talentId)
    abilitySkillOptions.value = mergeById(skillOptions ?? [], attachedSkills, (s) => s.skillId)
    abilitiesForm.talentIds = attachedTalents.map((t) => t.talentId)
    abilitiesForm.skillIds = attachedSkills.map((s) => s.skillId)
  } catch (e) {
    abilitiesError.value = errText(e)
  } finally {
    abilitiesLoading.value = false
  }
}

async function submitAbilities(): Promise<void> {
  abilitiesError.value = ''
  const body = { talentIds: [...abilitiesForm.talentIds], skillIds: [...abilitiesForm.skillIds] }
  abilitiesSaving.value = true
  try {
    if (abilitiesKind.value === 'race') {
      await raceApi.updateAbilities(abilitiesTargetId.value, body)
    } else {
      await professionApi.updateAbilities(abilitiesTargetId.value, body)
    }
    abilitiesVisible.value = false
    ElMessage.success(
      `已保存${abilitiesKind.value === 'race' ? '种族' : '职业'}「${abilitiesTargetName.value}」的自带能力（整体替换：不在列表里的旧行置停用）`
    )
  } catch (e) {
    // 40422 / 40423 = 列表里有不存在的能力；40417 / 40418 = 来源没了；40000 = id 重复或定义非启用
    abilitiesError.value = errText(e)
  } finally {
    abilitiesSaving.value = false
  }
}

// =====================================================================================

onMounted(() => {
  void dict.load()
  if (!isAdmin.value) {
    // 非管理员不白跑必然 40300 的请求（路由守卫本来就会先挡下）
    return
  }
  void loadDicts()
  void loadRaces()
  void loadProfessions()
  // ⚠️ 这里**没有** `loadTalents()` / `loadSkills()`：天赋 / 技能定义已搬出成独立页（§68.9），
  // 本页唯一的消费点是「种族 / 职业自带能力」弹窗里的选项下拉，它在 `openAbilities` 里自己读。
})

/**
 * 页签切到「职业曲线」时才拉数据：职业列表可能刚在「职业」页签里新增 / 启停过，
 * 曲线行也可能刚被别的管理员改过——每次进页签都重读，不拿缓存当结论。
 *
 * 「格类型体力」同理：只在切到这个页签时读（5 行，代价小；每次进页签都读真值）。
 */
watch(activeTab, (tab) => {
  if (!isAdmin.value) {
    return
  }
  if (tab === 'curve') {
    void refreshCurveTab()
  }
  if (tab === 'cell-stamina') {
    void loadCellTypeStamina()
  }
})
</script>

<template>
  <div class="wrap">
    <el-alert
      v-if="!isAdmin"
      class="block"
      type="warning"
      :closable="false"
      title="只有管理员能进入「基础数据维护」（非管理员调用会返回 40300）"
      data-testid="base-data-admin-only"
    />

    <el-card v-if="isAdmin" class="block">
      <template #header>
        <div class="card-header">
          <span class="title" data-testid="base-data-title">基础数据维护</span>
          <el-text size="small" type="info">
            字典码值 / 种族 / 职业 / 职业曲线 / 格类型体力：**只停用、不删除**；枚举中文取字典（约定 6）
          </el-text>
        </div>
      </template>

      <el-tabs v-model="activeTab" data-testid="base-data-tabs">
        <!-- ================= 页签一：字典 ================= -->
        <el-tab-pane name="dict">
          <template #label>
            <span data-testid="base-data-tab-dict">字典</span>
          </template>

          <div class="toolbar">
            <span class="field-label">字典类型</span>
            <el-select
              v-model="dictType"
              class="type-select"
              placeholder="选择字典类型（可输入中文或代码搜索）"
              filterable
              :filter-method="filterDictType"
              data-testid="dict-type-select"
              @visible-change="onDictTypeVisibleChange"
            >
              <el-option
                v-for="g in dictTypeOptions"
                :key="g.dictType"
                :label="dictTypeLabel(g.dictType)"
                :value="g.dictType"
              >
                <span data-testid="dict-type-option-label">{{ dictTypeLabel(g.dictType) }}</span>
                <span class="dict-type-option-code">{{ g.dictType }}</span>
              </el-option>
            </el-select>
            <el-button :loading="dictLoading" @click="loadDicts">刷新</el-button>
            <el-button
              type="primary"
              :disabled="!dictType"
              data-testid="dict-create-button"
              @click="openDictCreate"
            >
              新建码值
            </el-button>
            <el-text v-if="!groups.length && !dictLoading" size="small" type="warning" data-testid="dict-empty-tip">
              没有可维护的字典类型（`GET /api/admin/dicts` 没返回 groups）
            </el-text>
          </div>

          <el-alert v-if="dictError" :title="dictError" type="error" :closable="false" class="alert" data-testid="dict-list-error" />

          <el-table v-loading="dictLoading" :data="dictRowViews" border data-testid="dict-table">
            <el-table-column label="代码" min-width="180">
              <template #default="{ row }">
                <code data-testid="dict-row-code">{{ row.itemCode }}</code>
              </template>
            </el-table-column>
            <el-table-column label="名称" min-width="160">
              <template #default="{ row }">
                <span data-testid="dict-row-label">{{ row.itemLabel }}</span>
              </template>
            </el-table-column>
            <el-table-column label="简称" width="110">
              <template #default="{ row }">
                <span data-testid="dict-row-short">{{ row.itemShort || '—' }}</span>
              </template>
            </el-table-column>
            <el-table-column label="排序" width="80">
              <template #default="{ row }">
                <span data-testid="dict-row-sort">{{ numText(row.sortNo) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="颜色" width="130">
              <template #default="{ row }">
                <span class="color-cell" data-testid="dict-row-color">
                  <span class="swatch" :style="row.colorStyle" data-testid="dict-row-swatch" />
                  <code class="color-text">{{ row.colorValue || '—' }}</code>
                </span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag size="small" :type="row.statusTag" data-testid="dict-row-status">
                  {{ row.statusLabel }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="170" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" data-testid="dict-edit" @click="openDictEdit(row)">编辑</el-button>
                <el-button
                  v-if="row.isEnabled"
                  link
                  type="danger"
                  :loading="dictActingId === row.dictId"
                  data-testid="dict-disable"
                  @click="toggleDict(row)"
                >
                  停用
                </el-button>
                <el-button
                  v-else
                  link
                  type="success"
                  :loading="dictActingId === row.dictId"
                  data-testid="dict-enable"
                  @click="toggleDict(row)"
                >
                  启用
                </el-button>
              </template>
            </el-table-column>

            <template #empty>
              <el-empty
                :description="
                  dictError
                    ? '加载失败，点上面的「刷新」重试'
                    : '这个字典类型下还没有码值（本页不能新增字典类型）'
                "
              />
            </template>
          </el-table>

          <el-text size="small" type="info" class="note">
            改接口只收**名称 / 排序 / 颜色**（代码列只读）；启停是独立端点且幂等。**没有删除**：
            停用项仍占码值名，公开读 / 下拉立刻看不到它，新写入引用它会按 40000 拒绝（历史数据不改写）。
          </el-text>
        </el-tab-pane>

        <!-- ================= 页签二：种族 ================= -->
        <el-tab-pane name="race">
          <template #label>
            <span data-testid="base-data-tab-race">种族</span>
          </template>

          <div class="toolbar">
            <el-button :loading="raceLoading" @click="loadRaces">刷新</el-button>
            <el-button type="primary" data-testid="race-create-button" @click="openRaceCreate">新建种族</el-button>
            <el-text size="small" type="info">列表 = 启用 ∪ 停用（管理员可见停用项）</el-text>
          </div>

          <el-alert v-if="raceError" :title="raceError" type="error" :closable="false" class="alert" data-testid="race-list-error" />
          <!-- 批次 87（D109）：基础值列表读失败**不阻断**种族列表，只提示一次；该列显示「未配置」 -->
          <el-alert
            v-if="raceAttrsError"
            :title="`种族基础值读取失败（种族列表仍可用，基础值列显示「未配置」）：${raceAttrsError}`"
            type="warning"
            :closable="false"
            class="alert"
            data-testid="race-attrs-error"
          />

          <el-table v-loading="raceLoading" :data="raceRowViews" border data-testid="race-table">
            <el-table-column label="名称" min-width="200">
              <template #default="{ row }">
                <span data-testid="race-row-name">{{ row.raceName }}</span>
              </template>
            </el-table-column>
            <el-table-column label="说明" min-width="320">
              <template #default="{ row }">
                <span data-testid="race-row-desc">{{ row.raceDesc || '—' }}</span>
              </template>
            </el-table-column>
            <!-- 批次 87（D109）：五项基础值紧凑文本（力/体/精/敏/魅）；全部未配置显示「未配置」 -->
            <el-table-column label="基础值" min-width="150">
              <template #default="{ row }">
                <span data-testid="base-data-race-attrs">{{ row.attrText }}</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag size="small" :type="row.statusTag" data-testid="race-row-status">
                  {{ row.statusLabel }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="260" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" data-testid="race-edit" @click="openRaceEdit(row)">编辑</el-button>
                <el-button
                  link
                  type="warning"
                  data-testid="race-abilities-button"
                  @click="openAbilities('race', row.raceId, row.raceName)"
                >
                  自带能力
                </el-button>
                <el-button
                  v-if="row.isEnabled"
                  link
                  type="danger"
                  :loading="raceActingId === row.raceId"
                  data-testid="race-disable"
                  @click="toggleRace(row)"
                >
                  停用
                </el-button>
                <el-button
                  v-else
                  link
                  type="success"
                  :loading="raceActingId === row.raceId"
                  data-testid="race-enable"
                  @click="toggleRace(row)"
                >
                  启用
                </el-button>
              </template>
            </el-table-column>

            <template #empty>
              <el-empty :description="raceError ? '加载失败，点上面的「刷新」重试' : '还没有种族，点右上角「新建种族」'" />
            </template>
          </el-table>

          <el-text size="small" type="info" class="note">
            种族维护复用批次 20 已冻结的端点（PUT 只改名称 / 说明，不含状态）；停用后建卡下拉立刻看不到它，
            历史卡不受影响。**批次 87（D109）起基础值五项也在本页维护**：弹窗里填、保存走
            `PUT /api/race-attrs/{raceId}`（管理员、**整体替换**）；留空 = 未配置（写 NULL，建卡校验按 0 读）；
            改基础值**不回溯**已建卡（建卡时属性已落库）。
          </el-text>
        </el-tab-pane>

        <!-- ================= 页签三：职业 ================= -->
        <el-tab-pane name="profession">
          <template #label>
            <span data-testid="base-data-tab-profession">职业</span>
          </template>

          <div class="toolbar">
            <el-button :loading="professionLoading" @click="loadProfessions">刷新</el-button>
            <el-button type="primary" data-testid="profession-create-button" @click="openProfessionCreate">
              新建职业
            </el-button>
            <el-text size="small" type="info">列表 = 启用 ∪ 停用（管理员可见停用项）</el-text>
          </div>

          <el-alert
            v-if="professionError"
            :title="professionError"
            type="error"
            :closable="false"
            class="alert"
            data-testid="profession-list-error"
          />

          <el-table v-loading="professionLoading" :data="professionRowViews" border data-testid="profession-table">
            <el-table-column label="名称" min-width="200">
              <template #default="{ row }">
                <span data-testid="profession-row-name">{{ row.professionName }}</span>
              </template>
            </el-table-column>
            <el-table-column label="说明" min-width="320">
              <template #default="{ row }">
                <span data-testid="profession-row-desc">{{ row.professionDesc || '—' }}</span>
              </template>
            </el-table-column>
            <el-table-column label="技能上限" width="100">
              <template #default="{ row }">
                <span data-testid="profession-row-slot-limit">{{ row.skillSlotLimit }}</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag size="small" :type="row.statusTag" data-testid="profession-row-status">
                  {{ row.statusLabel }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="260" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" data-testid="profession-edit" @click="openProfessionEdit(row)">
                  编辑
                </el-button>
                <el-button
                  link
                  type="warning"
                  data-testid="profession-abilities-button"
                  @click="openAbilities('profession', row.professionId, row.professionName)"
                >
                  自带能力
                </el-button>
                <el-button
                  v-if="row.isEnabled"
                  link
                  type="danger"
                  :loading="professionActingId === row.professionId"
                  data-testid="profession-disable"
                  @click="toggleProfession(row)"
                >
                  停用
                </el-button>
                <el-button
                  v-else
                  link
                  type="success"
                  :loading="professionActingId === row.professionId"
                  data-testid="profession-enable"
                  @click="toggleProfession(row)"
                >
                  启用
                </el-button>
              </template>
            </el-table-column>

            <template #empty>
              <el-empty
                :description="professionError ? '加载失败，点上面的「刷新」重试' : '还没有职业，点右上角「新建职业」'"
              />
            </template>
          </el-table>

          <el-text size="small" type="info" class="note">
            职业维护与种族一一对应（`/api/professions`）；停用后建卡下拉立刻看不到它，随时可以重新启用。
          </el-text>
        </el-tab-pane>

        <!-- ================= 页签四：职业曲线（契约 §50，批次 44）================= -->
        <el-tab-pane name="curve">
          <template #label>
            <span data-testid="base-data-tab-curve">职业曲线</span>
          </template>

          <div class="toolbar">
            <span class="field-label">职业</span>
            <el-select
              v-model="curveProfessionId"
              class="type-select"
              placeholder="选择启用职业"
              data-testid="curve-profession-select"
              @change="onCurveProfessionChange"
            >
              <el-option
                v-for="p in curveProfessions"
                :key="p.professionId"
                :label="p.professionName"
                :value="p.professionId"
              />
            </el-select>
            <el-button :loading="curveLoading || curveProfessionsLoading" @click="refreshCurveTab">刷新</el-button>
            <el-button
              type="primary"
              :disabled="!curveProfessionId"
              data-testid="curve-create-button"
              @click="openCurveCreate"
            >
              新增行
            </el-button>
            <el-text v-if="!curveProfessions.length && !curveProfessionsLoading" size="small" type="warning" data-testid="curve-no-profession-tip">
              没有启用的职业（先在「职业」页签新建 / 启用一个）
            </el-text>
            <el-text v-else size="small" type="info">
              列表 = 启用 ∪ 停用（管理员可见停用项）；没有删除，停用一行 = 该级门槛消失
            </el-text>
          </div>

          <el-alert v-if="curveError" :title="curveError" type="error" :closable="false" class="alert" data-testid="curve-list-error" />

          <el-table v-loading="curveLoading" :data="curveRowViews" border data-testid="curve-table">
            <el-table-column label="等级" width="100">
              <template #default="{ row }">
                <span data-testid="curve-row-level">{{ row.professionLevel }}</span>
              </template>
            </el-table-column>
            <el-table-column label="所需经验" min-width="160">
              <template #default="{ row }">
                <span data-testid="curve-row-required-exp">{{ row.requiredExp }}</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag size="small" :type="row.statusTag" data-testid="curve-row-status">
                  {{ row.statusLabel }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="170" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" data-testid="curve-edit" @click="openCurveEdit(row)">
                  编辑
                </el-button>
                <el-button
                  v-if="row.isEnabled"
                  link
                  type="danger"
                  :loading="curveActingId === row.levelExpId"
                  data-testid="curve-disable"
                  @click="toggleCurve(row)"
                >
                  停用
                </el-button>
                <el-button
                  v-else
                  link
                  type="success"
                  :loading="curveActingId === row.levelExpId"
                  data-testid="curve-enable"
                  @click="toggleCurve(row)"
                >
                  启用
                </el-button>
              </template>
            </el-table-column>

            <template #empty>
              <div data-testid="curve-empty-tip">
                <el-empty :description="curveEmptyText" />
              </div>
            </template>
          </el-table>

          <el-text size="small" type="info" class="note">
            职业经验曲线（`T_PROFESSION_LEVEL_EXP`）：**没有删除、只停用**；启停是独立端点且幂等。
            升级只累加**启用**行、按等级升序；停用一行 = 该级门槛消失（已超过该级的角色不会被降级，§50.10）。
            职业轨不升级通常就是这里没配曲线。
          </el-text>
        </el-tab-pane>

        <!-- ================= 页签五：格类型体力（契约 §59.1 第 5 条；批次 61 / §62.1 动态化）================= -->
        <el-tab-pane name="cell-stamina">
          <template #label>
            <span data-testid="base-data-tab-cell-stamina">格类型体力</span>
          </template>

          <div class="toolbar">
            <el-button :loading="cellStaminaLoading" data-testid="cell-stamina-refresh" @click="loadCellTypeStamina">
              刷新
            </el-button>
            <el-text size="small" type="info">
              行 = 字典 MAP_CELL_TYPE 的**全部码值**（含停用，按字典排序）：新增类型自动出现（默认消耗 1）
            </el-text>
          </div>

          <!-- 批次 61（§62.1 第 1 条）：类型码值的维护入口在「字典」页签，本页只说清边界 -->
          <el-alert
            type="info"
            :closable="false"
            class="alert"
            data-testid="cell-stamina-type-hint"
            title="类型码值的增 / 改 / 停用请到「字典」页签（MAP_CELL_TYPE）；停用后不再出现在地图编辑器，已建地图不变。本页只维护每个类型的体力消耗（0~99）。"
          />

          <el-alert
            v-if="cellStaminaError"
            :title="cellStaminaError"
            type="error"
            :closable="false"
            class="alert"
            data-testid="cell-stamina-error"
          />

          <el-table v-loading="cellStaminaLoading" :data="cellStaminaRows" border data-testid="cell-stamina-table">
            <el-table-column label="格类型" min-width="220">
              <template #default="{ row }">
                <span data-testid="cell-stamina-cell-type">{{ cellStaminaLabel(row) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="110">
              <template #default="{ row }">
                <el-tag
                  size="small"
                  :type="isCellTypeEnabled(row.status) ? 'success' : 'info'"
                  data-testid="cell-stamina-status"
                >
                  {{ cellStaminaStatusLabel(row) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="体力消耗" width="180">
              <template #default="{ row }">
                <el-input-number
                  v-model="row.draft"
                  :min="0"
                  :max="99"
                  :step="1"
                  :precision="0"
                  data-testid="cell-stamina-input"
                />
              </template>
            </el-table-column>
            <el-table-column label="操作" width="130" fixed="right">
              <template #default="{ row }">
                <el-button
                  link
                  type="primary"
                  :loading="cellStaminaSavingType === row.cellType"
                  data-testid="cell-stamina-save"
                  @click="saveCellTypeStamina(row)"
                >
                  保存
                </el-button>
              </template>
            </el-table-column>

            <template #empty>
              <el-empty :description="cellStaminaError ? '加载失败，点上面的「刷新」重试' : '没有可维护的格类型'" />
            </template>
          </el-table>

          <el-text size="small" type="info" class="note">
            格类型体力（`T_CELL_TYPE_STAMINA`，键 = 字典 `MAP_CELL_TYPE` 码值）：每行 0~99，
            保存调用 `PUT /api/admin/cell-type-stamina/{cellType}`（upsert；码值必须在字典里，含停用）。
            **建图**与**地图编辑器落笔**都按类型自动带入 `move_cost`；既有地图不回填，
            逐格 upsert 仍以请求体为准（§62.1 第 4 / 5 条）。
          </el-text>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- ================= 新建 / 编辑码值（同一张弹窗；编辑时 code 禁用）================= -->
    <el-dialog v-model="dictDialogVisible" :title="dictDialogTitle" width="560px" destroy-on-close>
      <el-form label-width="96px">
        <el-form-item label="字典类型">
          <el-input :model-value="`${dictTypeLabel(dictType)}（${dictType}）`" disabled data-testid="dict-form-type" />
        </el-form-item>
        <el-form-item label="代码" required>
          <el-input
            v-model="dictForm.itemCode"
            :disabled="dictEditingId !== ''"
            maxlength="64"
            placeholder="大写字母开头，如 ITEM_TYPE"
            data-testid="dict-form-code"
          />
          <el-text v-if="dictEditingId !== ''" size="small" type="info" class="tip" data-testid="dict-code-readonly-tip">
            代码列只读（PUT 不收 itemCode）
          </el-text>
        </el-form-item>
        <el-form-item label="名称" required>
          <el-input
            v-model="dictForm.itemLabel"
            maxlength="200"
            show-word-limit
            placeholder="必填，≤ 200 字"
            data-testid="dict-form-label"
          />
        </el-form-item>
        <el-form-item label="排序">
          <el-input-number
            v-model="dictForm.sortNo"
            :min="0"
            :max="9999"
            :step="1"
            :precision="0"
            data-testid="dict-form-sort"
          />
          <el-text size="small" type="info" class="tip">0..9999，缺省 0</el-text>
        </el-form-item>
        <el-form-item label="颜色">
          <el-input v-model="dictForm.colorValue" maxlength="7" placeholder="#RRGGBB（可空）" data-testid="dict-form-color" />
          <el-text size="small" type="info" class="tip">可空；填就是 #RRGGBB，如 #123456</el-text>
        </el-form-item>
      </el-form>

      <el-alert v-if="dictFormError" :title="dictFormError" type="error" :closable="false" class="alert" data-testid="dict-form-error" />

      <template #footer>
        <el-button @click="dictDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="dictSaving" data-testid="dict-submit" @click="submitDict">
          {{ dictEditingId === '' ? '创建' : '保存' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- ================= 新建 / 编辑种族 ================= -->
    <el-dialog v-model="raceDialogVisible" :title="raceDialogTitle" width="560px" destroy-on-close>
      <el-form label-width="96px">
        <el-form-item label="名称" required>
          <el-input
            v-model="raceForm.raceName"
            maxlength="200"
            show-word-limit
            placeholder="必填，≤ 200 字"
            data-testid="race-form-name"
          />
        </el-form-item>
        <el-form-item label="说明">
          <el-input
            v-model="raceForm.raceDesc"
            type="textarea"
            :rows="3"
            maxlength="2000"
            show-word-limit
            placeholder="可选，≤ 2000 字"
            data-testid="race-form-desc"
          />
        </el-form-item>

        <!--
          批次 87（契约 §84 / D109）：五项**种族基础值**（`T_RACE_ATTR` 五列，顺序固定）。
          留空 = 未配置（写 NULL，建卡校验按 0 读）；负数不允许；保存为整体替换。
        -->
        <el-divider content-position="left">种族基础值（五项，可留空）</el-divider>
        <el-text size="small" type="info" class="note" data-testid="race-form-attrs-hint">
          留空 = 未配置（建卡校验按 0 读）；负数不允许；保存为整体替换。
        </el-text>
        <div class="race-attrs">
          <el-form-item v-for="row in RACE_ATTR_FIELDS" :key="row.key" :label="row.label">
            <el-input-number
              v-model="raceForm[row.key]"
              :min="0"
              :step="1"
              :precision="0"
              placeholder="留空 = 未配置"
              class="race-attr-input"
              :data-testid="`race-form-${row.key}`"
            />
          </el-form-item>
        </div>
      </el-form>

      <el-alert v-if="raceFormError" :title="raceFormError" type="error" :closable="false" class="alert" data-testid="race-form-error" />

      <template #footer>
        <el-button @click="raceDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="raceSaving" data-testid="race-submit" @click="submitRace">
          {{ raceEditingId === '' ? '创建' : '保存' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- ================= 新建 / 编辑职业 ================= -->
    <el-dialog v-model="professionDialogVisible" :title="professionDialogTitle" width="560px" destroy-on-close>
      <el-form label-width="96px">
        <el-form-item label="名称" required>
          <el-input
            v-model="professionForm.professionName"
            maxlength="200"
            show-word-limit
            placeholder="必填，≤ 200 字"
            data-testid="profession-form-name"
          />
        </el-form-item>
        <el-form-item label="说明">
          <el-input
            v-model="professionForm.professionDesc"
            type="textarea"
            :rows="3"
            maxlength="2000"
            show-word-limit
            placeholder="可选，≤ 2000 字"
            data-testid="profession-form-desc"
          />
        </el-form-item>
        <el-form-item label="技能上限">
          <el-input-number
            v-model="professionForm.skillSlotLimit"
            :min="0"
            :max="99"
            :step="1"
            :precision="0"
            data-testid="profession-slot-limit"
          />
          <el-text size="small" type="info" class="tip">
            同时装配技能数量上限（0~99；0 = 不能装配技能，库内为空按 3 读——契约 §36.3）
          </el-text>
        </el-form-item>
      </el-form>

      <el-alert
        v-if="professionFormError"
        :title="professionFormError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="profession-form-error"
      />

      <template #footer>
        <el-button @click="professionDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="professionSaving" data-testid="profession-submit" @click="submitProfession">
          {{ professionEditingId === '' ? '创建' : '保存' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- ================= 新增 / 编辑职业曲线行（契约 §50.3：新增收等级 + 所需经验；编辑只改所需经验）================= -->
    <el-dialog v-model="curveDialogVisible" :title="curveDialogTitle" width="560px" destroy-on-close>
      <el-form label-width="96px">
        <el-form-item label="职业">
          <el-input :model-value="curveProfessionName" disabled data-testid="curve-form-profession" />
        </el-form-item>
        <el-form-item label="等级" required>
          <el-input-number
            v-model="curveForm.professionLevel"
            :min="1"
            :max="999"
            :step="1"
            :precision="0"
            :disabled="curveEditingId !== ''"
            data-testid="curve-form-level"
          />
          <el-text v-if="curveEditingId !== ''" size="small" type="info" class="tip" data-testid="curve-level-readonly-tip">
            等级只读（PUT 只收 requiredExp）
          </el-text>
          <el-text v-else size="small" type="info" class="tip">1..999 的整数（同职业同等级唯一，重复 → 40947）</el-text>
        </el-form-item>
        <el-form-item label="所需经验" required>
          <el-input-number
            v-model="curveForm.requiredExp"
            :min="1"
            :max="999999"
            :step="1"
            :precision="0"
            data-testid="curve-form-required-exp"
          />
          <el-text size="small" type="info" class="tip">
            1..999999 的整数（0 / 负数会让该级永远升不上去，后端按 40000 拒）
          </el-text>
        </el-form-item>
      </el-form>

      <el-alert
        v-if="curveFormError"
        :title="curveFormError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="curve-form-error"
      />

      <template #footer>
        <el-button @click="curveDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="curveSaving" data-testid="curve-submit" @click="submitCurve">
          {{ curveEditingId === '' ? '创建' : '保存' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- ================= 种族 / 职业「自带能力」（整体替换清单，契约 §36.3）================= -->
    <el-dialog v-model="abilitiesVisible" :title="abilitiesTitle" width="660px" destroy-on-close>
      <div v-loading="abilitiesLoading" :data-testid="abilitiesTestId('dialog')">
        <el-form label-width="96px">
          <el-form-item label="天赋">
            <el-select
              v-model="abilitiesForm.talentIds"
              multiple
              filterable
              class="ability-select"
              placeholder="选择启用天赋（可空）"
              :data-testid="abilitiesTestId('talent-select')"
            >
              <el-option v-for="t in abilityTalentOptions" :key="t.talentId" :label="talentOptionLabel(t)" :value="t.talentId" />
            </el-select>
          </el-form-item>
          <el-form-item label="技能">
            <el-select
              v-model="abilitiesForm.skillIds"
              multiple
              filterable
              class="ability-select"
              placeholder="选择启用技能（可空）"
              :data-testid="abilitiesTestId('skill-select')"
            >
              <el-option v-for="s in abilitySkillOptions" :key="s.skillId" :label="skillOptionLabel(s)" :value="s.skillId" />
            </el-select>
          </el-form-item>
        </el-form>
        <el-text size="small" type="info" class="note">
          保存 = **整体替换**：不在列表里的已有清单行会被置为停用（不删行，§36.3）；下拉只列**启用**的天赋 / 技能，
          已挂但定义被停用的项会带「已停用」标记保留，避免保存时被静默丢掉。
        </el-text>
      </div>

      <el-alert
        v-if="abilitiesError"
        :title="abilitiesError"
        type="error"
        :closable="false"
        class="alert"
        :data-testid="abilitiesTestId('error')"
      />

      <template #footer>
        <el-button :data-testid="abilitiesTestId('cancel')" @click="abilitiesVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="abilitiesSaving"
          :data-testid="abilitiesTestId('submit')"
          @click="submitAbilities"
        >
          保存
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
.toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.field-label {
  font-size: 13px;
  color: var(--el-text-color-regular);
}
.type-select {
  width: 220px;
}
/* 字典类型下拉：中文名后面跟一个灰色代码（代码只给维护者认领，不抢中文名） */
.dict-type-option-code {
  margin-left: 8px;
  font-size: 12px;
  color: var(--el-text-color-placeholder);
}
.alert {
  margin-bottom: 12px;
}
.color-cell {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.swatch {
  display: inline-block;
  width: 16px;
  height: 16px;
  border: 1px solid var(--el-border-color);
  border-radius: 3px;
  background-color: var(--el-fill-color-light);
}
.color-text {
  font-size: 12px;
}
.note {
  display: block;
  margin-top: 8px;
}
.tip {
  margin-left: 12px;
}
/* 「自带能力」弹窗里的两个多选下拉（种族 / 职业共用一张弹窗） */
.ability-select {
  width: 100%;
}
/* 批次 87（D109）：种族弹窗里五项基础值的两列布局 */
.race-attrs {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0 12px;
}
.race-attr-input {
  width: 100%;
}
</style>
