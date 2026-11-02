<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  adminDictApi,
  assetDefaults,
  cellTypeStaminaApi,
  professionApi,
  professionCurveApi,
  raceApi,
  skillApi,
  talentApi
} from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { auth } from '../../stores/auth'
import { dict } from '../../stores/dict'
import ImageUploadField from '../../components/common/ImageUploadField.vue'
import type {
  AbilityEffectsView,
  CellTypeStaminaView,
  DictGroupView,
  DictItemView,
  ProfessionCurveView,
  ProfessionView,
  RaceView,
  SaveSkillRequest,
  SaveTalentRequest,
  SkillView,
  TalentView
} from '../../api/types'

/**
 * 管理员 · 基础数据维护（`docs/接口契约.md` **§35.4 / §35.5** 批次 28 · D30；
 * **§36.3 / §36.5** 批次 29 · D44-a 扩展；**§50.6** 批次 44 新增「职业曲线」页签）。
 *
 * **七个页签**、六套端点：
 * 1. **字典**：`GET /api/admin/dicts`（**全量含停用**）+ 4 个写端点（新增 / 改名称排序颜色 / 启用 / 停用）。
 *    公开读 `GET /api/dicts` **一行未改**：停用后立刻从公开读消失、再启用立刻恢复，所以本页的
 *    「停用」只该改**状态列**，不该让行消失（§35.2）；
 * 2. **种族 / 职业**：复用批次 20 已冻结的 12 个端点（§27.2）。列表 =
 *    `GET /api/races`（启用）∪ `GET /api/races?status=DISABLED`（管理员）按 `raceId` 合并去重；
 *    批次 29 起每行多「自带能力」弹窗（`GET/PUT .../abilities`，整体替换清单，§36.3），
 *    职业表单 / 列表多 `skillSlotLimit`（0~99，0 = 不能装配技能，空按 3 读）；
 * 3. **天赋 / 技能**：批次 29 新增（§36.3）——定义 6 端点 × 2，效果写 `T_ATTR_VALUE`
 *    （`owner_type = TALENT / SKILL`，属性取字典 `CHAR_ATTR`）；批次 32（§39.2 / §39.7）技能表单
 *    加**增益持续回合**（0~99，0 = 不产生增益）、物品定义页（`/items`）加**治疗量**。效果仍只存不算（§36.6）；
 *    天赋与技能都带**图标**（默认素材通用规则 §25 R1 / R4 / R5）：表单恒带 1:1 图标控件
 *    （不传 = 用对应的默认图标），列表显示服务端算出的生效值 + 「默认」角标。
 * 4. **职业曲线**：批次 44 新增（§50）——`/api/professions/{professionId}/level-exp` 的 5 个端点，
 *    职业下拉（取**启用**职业）→ 表格（等级 / 所需经验 / 状态 / 操作）→「新增行」弹窗 + 行内
 *    「编辑」（只改所需经验）/「停用」/「启用」。**没有删除**（删除一律用停用表达，§50.1 口径 3）。
 * 5. **格类型体力**：批次 55 新增（§59.1 第 5 条）——`GET/PUT /api/admin/cell-type-stamina` 两个端点。
 *    五行（字典 `MAP_CELL_TYPE`：FLOOR / WALL / OBSTACLE / WATER / RUINS），库中没有的行按默认值
 *    （1 / 1 / 1 / 2 / 1）返回；**建图**时每格的 `move_cost` 取这里（既有地图不回填）。
 *
 * 四条必须由界面体现的口径（照抄契约，不在这里另解释）：
 * - **没有删除**：字典码值 / 种族 / 职业 / 天赋 / 技能 / 职业曲线都只停用（§35.2 / §27.8 / §36.1 / §50.1）；
 * - **代码列只读**：字典的改接口 `PUT .../items/{id}` **不收 `itemCode`**（§35.2），所以编辑弹窗里
 *   `itemCode` 是禁用输入框；`status` 走独立启停端点，`PUT` 也不收。曲线行同理：`PUT` **只收 `requiredExp`**；
 * - **新建码值恒启用**，且 `dictType` 必须已存在——本页**不提供「新增字典类型」**（§35.1 不做）；
 *   曲线行新增也**恒启用**（§50.2）；
 * - **枚举中文一律走字典**（约定 6）：状态列用 `ENABLE_STATUS` 的文案，天赋 / 技能类型与
 *   消耗点类型分别用 `TALENT_TYPE` / `SKILL_TYPE` / `POINT_TYPE`，效果属性用 `CHAR_ATTR`。
 *
 * 错误码按后端 `code` 分支提示（§35.3 / §27.4 / §36.4 / §50.4）：`40932` 码值重复（停用项也占名）/
 * `40421` 字典项不存在 / `40422` / `40423` 天赋 / 技能不存在 / `40417` / `40418` 种族 / 职业不存在 /
 * `40429` 曲线行不存在（或不属于该职业）/ `40947` 同职业同等级曲线行已存在 /
 * `40000` 参数不合法 / `40300` 非管理员。
 *
 * 路由：`/admin/base-data`，`meta.adminOnly`（店家 / 玩家敲 URL 会被守卫挡回自己的首页）。
 */

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'
/** 六个页签：字典（D30）/ 种族 / 职业（批次 20+28）/ 天赋 / 技能（批次 29 · D44-a）/ 职业曲线（批次 44 · §50）。 */
type TabName = 'dict' | 'race' | 'profession' | 'talent' | 'skill' | 'curve' | 'cell-stamina'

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
        '参数不合法：请对照契约 §35.3 / §36.4 / §50.3 检查字段——码值 ^[A-Z][A-Z0-9_]{0,63}$、名称必填 ≤ 200、' +
        '排序 0..9999、颜色 #RRGGBB、等级 ≥ 1 且不超过类型字典项的 num_value、' +
        '效果属性取字典 CHAR_ATTR 且同一属性不能重复、消耗点数量 0~999、技能装配上限 0~99、' +
        '技能释放距离 1~99、格类型体力 0~99、' +
        '职业曲线的等级 1..999 与所需经验 1..999999'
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
      return '天赋不存在（可能刚被别的管理员处理过），刷新列表再试'
    case 40423:
      return '技能不存在（可能刚被别的管理员处理过），刷新列表再试'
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
// 页签二：种族（契约 §27.2 的 6 个端点，批次 28 只是补管理入口）
// =====================================================================================

const races = ref<RaceView[]>([])
const raceLoading = ref(false)
const raceError = ref('')
const raceActingId = ref('')

const raceRowViews = computed(() =>
  races.value.map((r) => ({
    ...r,
    statusLabel: statusCodeLabel(r.status),
    statusTag: statusTagOf(r.status),
    isEnabled: r.status === 'ENABLED'
  }))
)

/** 启用 ∪ 停用，按 `raceId` 去重合并（§35.4：管理员能看到停用项）。 */
async function loadRaces(): Promise<void> {
  if (!isAdmin.value) {
    races.value = []
    return
  }
  raceLoading.value = true
  raceError.value = ''
  try {
    const [enabled, disabled] = await Promise.all([raceApi.list(), raceApi.listDisabled()])
    const merged = new Map<string, RaceView>()
    for (const r of [...(enabled ?? []), ...(disabled ?? [])]) {
      if (r?.raceId && !merged.has(r.raceId)) {
        merged.set(r.raceId, r)
      }
    }
    races.value = Array.from(merged.values())
  } catch (e) {
    races.value = []
    raceError.value = errText(e)
  } finally {
    raceLoading.value = false
  }
}

interface RaceForm {
  raceName: string
  raceDesc: string
}

const raceDialogVisible = ref(false)
const raceEditingId = ref('')
const raceSaving = ref(false)
const raceFormError = ref('')
const raceForm = reactive<RaceForm>({ raceName: '', raceDesc: '' })

const raceDialogTitle = computed(() => (raceEditingId.value === '' ? '新建种族' : '编辑种族'))

function openRaceCreate(): void {
  raceEditingId.value = ''
  raceForm.raceName = ''
  raceForm.raceDesc = ''
  raceFormError.value = ''
  raceDialogVisible.value = true
}

function openRaceEdit(row: RaceView): void {
  raceEditingId.value = row.raceId
  raceForm.raceName = row.raceName
  raceForm.raceDesc = row.raceDesc ?? ''
  raceFormError.value = ''
  raceDialogVisible.value = true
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
  return ''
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
  raceSaving.value = true
  try {
    if (raceEditingId.value === '') {
      const created = await raceApi.create(body)
      ElMessage.success(`种族「${created.raceName}」已创建（默认启用）`)
    } else {
      const updated = await raceApi.update(raceEditingId.value, body)
      ElMessage.success(`种族「${updated.raceName}」已保存`)
    }
    raceDialogVisible.value = false
    await loadRaces()
  } catch (e) {
    raceFormError.value = errText(e)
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
// 页签四 / 五：天赋与技能定义（契约 §36.3 / §36.5，批次 29 · D44-a）
//
// 两个页签共用一套形态：表格 + 弹窗（名称 / 描述 / 效果说明 / 类型（显示等级上限）/ 等级 /
// 效果行（属性 CHAR_ATTR + 数值，可增删），技能另有消耗点类型 + 数量 + 消耗说明）。
// 口径（照抄契约，别在页面里另解释）：
// - 列表默认只出启用项；管理员列表 = 启用 ∪ `?status=DISABLED`（与种族 / 职业同一套合并写法）；
// - 新建恒 `status = ENABLED`；`PUT` **整体替换**（可空字段传 null = 清空、`effects` 不传 = 清空），
//   **不收 `status`**（启停走独立端点、幂等）；**没有删除**（§36.1）；
// - **等级上限取类型字典项的 `num_value`**（为空 = 不限）——前端用 max 先拦一次，后端仍独立判 `40000`；
// - 效果写 `T_ATTR_VALUE`（`owner_type = TALENT / SKILL`，属性取字典 `CHAR_ATTR`），**本批只存不算**
//   （§36.6 效力边界③：角色 / 战斗里天赋 / 技能修正仍按 0 计，D42 再改公式）。
// =====================================================================================

interface EffectFormRow {
  attrCode: string
  numValue: number | undefined
}

const attrItems = computed(() => dict.items('CHAR_ATTR'))
const talentTypeItems = computed(() => dict.items('TALENT_TYPE'))
const skillTypeItems = computed(() => dict.items('SKILL_TYPE'))
const pointTypeItems = computed(() => dict.items('POINT_TYPE'))

/** 类型字典项的等级上限（`num_value`，契约 §36.2；`null` = 不限）。 */
function levelCapOf(items: DictItemView[], code: string): number | null {
  const cap = items.find((i) => i.itemCode === code)?.numValue
  return cap === null || cap === undefined ? null : Number(cap)
}

/** 类型下拉文案：**显示该类型等级上限**（§36.5 明确要求）。 */
function typeOptionLabel(items: DictItemView[], code: string): string {
  const label = items.find((i) => i.itemCode === code)?.itemLabel ?? code
  const cap = levelCapOf(items, code)
  return cap === null ? `${label}（不限等级）` : `${label}（等级上限 ${cap}）`
}

/** 效果行校验（镜像 §36.4：属性必须是 CHAR_ATTR 启用码值、数值必填、同一属性不能重复）。 */
function validateEffects(rows: EffectFormRow[]): string {
  const seen = new Set<string>()
  for (const [index, row] of rows.entries()) {
    if (!row.attrCode) {
      return `第 ${index + 1} 条效果没选属性（取字典 CHAR_ATTR）`
    }
    if (seen.has(row.attrCode)) {
      return `属性「${dict.label('CHAR_ATTR', row.attrCode) || row.attrCode}」出现了两次：同一属性只能配一条效果`
    }
    seen.add(row.attrCode)
    if (row.numValue === undefined || row.numValue === null || !Number.isFinite(row.numValue)) {
      return `第 ${index + 1} 条效果的数值必填（整数，可负）`
    }
    if (!Number.isInteger(row.numValue)) {
      return `第 ${index + 1} 条效果的数值必须是整数`
    }
  }
  return ''
}

/** 效果行 → 请求体（空行已经被校验挡下，这里才把数值转 Number）。 */
function effectsPayload(rows: EffectFormRow[]): AbilityEffectsView[] {
  return rows.map((row) => ({ attrCode: row.attrCode, numValue: Number(row.numValue) }))
}

/** 列表里的效果文案：有数值行就列出「属性 ±N」，否则退回效果说明。 */
function effectsLabelOf(effects: AbilityEffectsView[] | undefined, effectDesc: string | null): string {
  if (!effects || effects.length === 0) {
    return effectDesc || '—'
  }
  return effects
    .map((e) => `${dict.label('CHAR_ATTR', e.attrCode) || e.attrCode} ${e.numValue >= 0 ? '+' : ''}${e.numValue}`)
    .join('、')
}

/**
 * 必然先手（批次 47 · §52.2）归一成 0 / 1。
 *
 * 后端按 0/1 整数返回；这里同时容忍 `true` / `null` / 缺字段，避免「已开」被显示成关。
 * 天赋与技能两个页签共用（两条定义的「必然先手」语义一致，§52.3 第 1 / 2 路）。
 */
function firstStrikeOf(v: number | boolean | null | undefined): number {
  return v === true || v === 1 ? 1 : 0
}

// ---------- 页签四：天赋 ----------

const talents = ref<TalentView[]>([])
const talentLoading = ref(false)
const talentError = ref('')
/** 正在启用 / 停用的那一行（防连点）。 */
const talentActingId = ref('')

const talentRowViews = computed(() =>
  talents.value.map((t) => ({
    ...t,
    typeLabel: dict.label('TALENT_TYPE', t.talentType),
    statusLabel: statusCodeLabel(t.status),
    statusTag: statusTagOf(t.status),
    isEnabled: t.status === 'ENABLED',
    effectsText: effectsLabelOf(t.effects, t.effectDesc)
  }))
)

/** 启用 ∪ 停用，按 `talentId` 去重合并（管理员列表含停用项，§36.3）。 */
async function loadTalents(): Promise<void> {
  if (!isAdmin.value) {
    talents.value = []
    return
  }
  talentLoading.value = true
  talentError.value = ''
  try {
    const [enabled, disabled] = await Promise.all([talentApi.list(), talentApi.listDisabled()])
    const merged = new Map<string, TalentView>()
    for (const t of [...(enabled ?? []), ...(disabled ?? [])]) {
      if (t?.talentId && !merged.has(t.talentId)) {
        merged.set(t.talentId, t)
      }
    }
    talents.value = Array.from(merged.values())
  } catch (e) {
    talents.value = []
    talentError.value = errText(e)
  } finally {
    talentLoading.value = false
  }
}

interface TalentForm {
  talentName: string
  talentDesc: string
  effectDesc: string
  talentType: string
  talentLevel: number | undefined
  /** 必然先手（批次 47 · §52.2）：0 = 不声明（缺省）/ 1 = 声明。 */
  firstStrike: number
  /**
   * **天赋图标**（默认素材通用规则 §25 R3 / R5）：**空串 = 用默认天赋图标**
   * （与 `TalentView.iconUrl` 的生效值不是一回事）。
   *
   * 表单里绝不存默认图地址（`ImageUploadField` 头注释第 2 条）：一旦把默认图写进这里，
   * 用户保存一次就把它固化成了自定义值，以后换默认图历史天赋不跟着变。
   */
  iconUrl: string
  effects: EffectFormRow[]
}

const talentDialogVisible = ref(false)
const talentEditingId = ref('')
const talentSaving = ref(false)
const talentFormError = ref('')
const talentForm = reactive<TalentForm>({
  talentName: '',
  talentDesc: '',
  effectDesc: '',
  talentType: '',
  talentLevel: 1,
  firstStrike: 0,
  iconUrl: '',
  effects: []
})

const talentDialogTitle = computed(() => (talentEditingId.value === '' ? '新建天赋' : '编辑天赋'))
const talentLevelCap = computed(() => levelCapOf(talentTypeItems.value, talentForm.talentType))

function resetTalentForm(): void {
  talentForm.talentName = ''
  talentForm.talentDesc = ''
  talentForm.effectDesc = ''
  talentForm.talentType = ''
  talentForm.talentLevel = 1
  talentForm.firstStrike = 0
  // 空串 = 用默认天赋图标（默认图地址不进表单，见 `TalentForm.iconUrl` 的注释）
  talentForm.iconUrl = ''
  talentForm.effects = []
  talentFormError.value = ''
}

/**
 * 从视图取**自定义**天赋图标（默认素材通用规则 §25 R4）：`iconIsDefault = true` → 空串。
 *
 * 回填不能直接用 `iconUrl`（生效值）：那会把服务端补的默认图标当成用户填的值，
 * 保存一次就固化下来，以后换默认图历史天赋不跟着变（与 `customSkillIconOf` 同一条理由，§25 R3）。
 */
function customTalentIconOf(row: TalentView): string {
  return row.iconIsDefault ? '' : (row.iconUrl ?? '')
}

function openTalentCreate(): void {
  talentEditingId.value = ''
  resetTalentForm()
  talentDialogVisible.value = true
}

function openTalentEdit(row: TalentView): void {
  talentEditingId.value = row.talentId
  resetTalentForm()
  talentForm.talentName = row.talentName
  talentForm.talentDesc = row.talentDesc ?? ''
  talentForm.effectDesc = row.effectDesc ?? ''
  talentForm.talentType = row.talentType
  talentForm.talentLevel = row.talentLevel
  talentForm.firstStrike = firstStrikeOf(row.firstStrike)
  talentForm.iconUrl = customTalentIconOf(row)
  talentForm.effects = (row.effects ?? []).map((e) => ({ attrCode: e.attrCode, numValue: e.numValue }))
  talentDialogVisible.value = true
}

/** 类型变化：若当前等级超过新类型的上限，就压到上限（后端仍会独立判 40000）。 */
function onTalentTypeChange(): void {
  const cap = talentLevelCap.value
  const level = talentForm.talentLevel ?? 1
  if (level < 1) {
    talentForm.talentLevel = 1
  } else if (cap !== null && level > cap) {
    talentForm.talentLevel = cap
  }
}

function addTalentEffect(): void {
  talentForm.effects.push({ attrCode: '', numValue: undefined })
}

function removeTalentEffect(index: number): void {
  talentForm.effects.splice(index, 1)
}

function validateTalentForm(): string {
  const name = talentForm.talentName.trim()
  if (name === '') {
    return '天赋名称必填'
  }
  if (name.length > 200) {
    return '天赋名称最长 200 个字符'
  }
  if (talentForm.talentDesc.length > 2000) {
    return '天赋描述最长 2000 个字符'
  }
  if (talentForm.effectDesc.length > 2000) {
    return '效果说明最长 2000 个字符'
  }
  if (!talentForm.talentType) {
    return '天赋类型必填（取字典 TALENT_TYPE）'
  }
  const level = talentForm.talentLevel
  if (level === undefined || level === null || !Number.isInteger(level) || level < 1) {
    return '等级必须是 ≥ 1 的整数'
  }
  const cap = talentLevelCap.value
  if (cap !== null && level > cap) {
    return `等级不能超过类型「${dict.label('TALENT_TYPE', talentForm.talentType)}」的上限 ${cap}（取字典 TALENT_TYPE 的 num_value）`
  }
  // 图标地址可选、≤ 500 字符（默认素材通用规则 §25 R5：超长后端回 40000，前端先按同一口径拦）
  if (talentForm.iconUrl.length > 500) {
    return '天赋图标地址最长 500 个字符'
  }
  return validateEffects(talentForm.effects)
}

async function submitTalent(): Promise<void> {
  talentFormError.value = ''
  if (!isAdmin.value) {
    talentFormError.value = '只有管理员能维护天赋'
    return
  }
  const invalid = validateTalentForm()
  if (invalid !== '') {
    talentFormError.value = invalid
    return
  }
  const body: SaveTalentRequest = {
    talentName: talentForm.talentName.trim(),
    talentDesc: talentForm.talentDesc.trim() || null,
    talentType: talentForm.talentType,
    talentLevel: Number(talentForm.talentLevel),
    effectDesc: talentForm.effectDesc.trim() || null,
    // 批次 47（§52.2 / §52.5）：只收 0 / 1；PUT 整体替换，始终显式提交
    firstStrike: firstStrikeOf(talentForm.firstStrike),
    // 图标地址可选、空串与 null 同等 = 用默认天赋图标（默认素材通用规则 §25 R3 / R5）。
    // `PUT` 是整体替换，所以**始终显式提交**（用户点「使用默认图」时发空串，不是省略字段）
    iconUrl: talentForm.iconUrl.trim(),
    effects: effectsPayload(talentForm.effects)
  }
  talentSaving.value = true
  try {
    if (talentEditingId.value === '') {
      const created = await talentApi.create(body)
      ElMessage.success(`天赋「${created.talentName}」已创建（默认启用）`)
    } else {
      const updated = await talentApi.update(talentEditingId.value, body)
      ElMessage.success(`天赋「${updated.talentName}」已保存`)
    }
    talentDialogVisible.value = false
    await loadTalents()
  } catch (e) {
    // 40000 = 等级超类型上限 / 效果属性非法 / 名称非法；40422 = 天赋没了；40300 = 不是管理员
    talentFormError.value = errText(e)
  } finally {
    talentSaving.value = false
  }
}

async function toggleTalent(row: TalentView): Promise<void> {
  const enable = row.status !== 'ENABLED'
  try {
    await ElMessageBox.confirm(
      enable
        ? `确定启用天赋「${row.talentName}」吗？启用后它才会出现在「自带能力」的可选列表里。`
        : `确定停用天赋「${row.talentName}」吗？停用只挡「新授予 / 新写入」，已有清单与历史行不重写（§36.6），随时可以重新启用。`,
      enable ? '启用天赋' : '停用天赋',
      { type: enable ? 'info' : 'warning', confirmButtonText: enable ? '确认启用' : '确认停用', cancelButtonText: '取消' }
    )
  } catch {
    return
  }

  talentActingId.value = row.talentId
  talentError.value = ''
  try {
    if (enable) {
      await talentApi.enable(row.talentId)
      ElMessage.success(`已启用「${row.talentName}」`)
    } else {
      await talentApi.disable(row.talentId)
      ElMessage.success(`已停用「${row.talentName}」`)
    }
    await loadTalents()
  } catch (e) {
    talentError.value = errText(e)
    ElMessage.error(talentError.value)
  } finally {
    talentActingId.value = ''
  }
}

// ---------- 页签五：技能（与天赋一一对应，多消耗点类型 / 数量 / 消耗说明）----------

const skills = ref<SkillView[]>([])
const skillLoading = ref(false)
const skillError = ref('')
const skillActingId = ref('')

/** 消耗文案：不消耗点数时显示「不消耗」，否则「职业点 2」（中文取字典 POINT_TYPE）。 */
function costLabelOf(costPointType: string | null, costAmount: number | null): string {
  if (!costPointType) {
    return '不消耗'
  }
  return `${dict.label('POINT_TYPE', costPointType) || costPointType} ${costAmount ?? 0}`
}

const skillRowViews = computed(() =>
  skills.value.map((s) => ({
    ...s,
    typeLabel: dict.label('SKILL_TYPE', s.skillType),
    statusLabel: statusCodeLabel(s.status),
    statusTag: statusTagOf(s.status),
    isEnabled: s.status === 'ENABLED',
    costText: costLabelOf(s.costPointType, s.costAmount),
    /** 增益持续回合（批次 32 · §39.2）：0 / 空 = 不产生增益。 */
    buffRoundsText: s.buffDurationRounds && s.buffDurationRounds > 0 ? String(s.buffDurationRounds) : '—',
    /** 释放距离（批次 55 · §59.1）：空 / null = 1（后端归一），显示「—」表示按默认 1 格。 */
    useRangeText: s.useRange === null || s.useRange === undefined ? '—' : String(s.useRange),
    effectsText: effectsLabelOf(s.effects, s.effectDesc)
  }))
)

async function loadSkills(): Promise<void> {
  if (!isAdmin.value) {
    skills.value = []
    return
  }
  skillLoading.value = true
  skillError.value = ''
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
    skillError.value = errText(e)
  } finally {
    skillLoading.value = false
  }
}

interface SkillForm {
  skillName: string
  skillDesc: string
  effectDesc: string
  skillType: string
  skillLevel: number | undefined
  costPointType: string
  costAmount: number | undefined
  costDesc: string
  /** 增益持续回合（批次 32 · §39.2 / §39.7）：0~99，0 = 不产生增益。 */
  buffDurationRounds: number | undefined
  /**
   * **技能释放距离**（批次 55 · §59.1 / §59.2）：1~99 的整数；**空 = 1**（后端口径）。
   * 表单用 `undefined` 表示「空」，提交时显式 `null`（`PUT` 整体替换，漏字段会退回 1）。
   */
  useRange: number | undefined
  /**
   * **技能图标**（默认素材通用规则 §25 R3 / R5）：**空串 = 用默认技能图标**
   * （与 `SkillView.iconUrl` 的生效值不是一回事）。
   *
   * 表单里绝不存默认图地址（`ImageUploadField` 头注释第 2 条）：一旦把默认图写进这里，
   * 用户保存一次就把它固化成了自定义值，以后换默认图历史技能不跟着变。
   */
  iconUrl: string
  /** 必然先手（批次 47 · §52.2）：0 = 不声明（缺省）/ 1 = 声明。 */
  firstStrike: number
  effects: EffectFormRow[]
}

const skillDialogVisible = ref(false)
const skillEditingId = ref('')
const skillSaving = ref(false)
const skillFormError = ref('')
const skillForm = reactive<SkillForm>({
  skillName: '',
  skillDesc: '',
  effectDesc: '',
  skillType: '',
  skillLevel: 1,
  costPointType: '',
  costAmount: 0,
  costDesc: '',
  buffDurationRounds: 0,
  useRange: undefined,
  iconUrl: '',
  firstStrike: 0,
  effects: []
})

const skillDialogTitle = computed(() => (skillEditingId.value === '' ? '新建技能' : '编辑技能'))
const skillLevelCap = computed(() => levelCapOf(skillTypeItems.value, skillForm.skillType))

function resetSkillForm(): void {
  skillForm.skillName = ''
  skillForm.skillDesc = ''
  skillForm.effectDesc = ''
  skillForm.skillType = ''
  skillForm.skillLevel = 1
  skillForm.costPointType = ''
  skillForm.costAmount = 0
  skillForm.costDesc = ''
  skillForm.buffDurationRounds = 0
  skillForm.useRange = undefined
  // 空串 = 用默认技能图标（默认图地址不进表单，见 `SkillForm.iconUrl` 的注释）
  skillForm.iconUrl = ''
  skillForm.firstStrike = 0
  skillForm.effects = []
  skillFormError.value = ''
}

/**
 * 从视图取**自定义**图标（默认素材通用规则 §25 R4）：`iconIsDefault = true` → 空串。
 *
 * 回填不能直接用 `iconUrl`（生效值）：那会把服务端补的默认图标当成用户填的值，
 * 保存一次就固化下来，以后换默认图历史技能不跟着变（与 `customCoverOf` 同一条理由，§25 R3）。
 */
function customSkillIconOf(row: SkillView): string {
  return row.iconIsDefault ? '' : (row.iconUrl ?? '')
}

function openSkillCreate(): void {
  skillEditingId.value = ''
  resetSkillForm()
  skillDialogVisible.value = true
}

function openSkillEdit(row: SkillView): void {
  skillEditingId.value = row.skillId
  resetSkillForm()
  skillForm.skillName = row.skillName
  skillForm.skillDesc = row.skillDesc ?? ''
  skillForm.effectDesc = row.effectDesc ?? ''
  skillForm.skillType = row.skillType
  skillForm.skillLevel = row.skillLevel
  skillForm.costPointType = row.costPointType ?? ''
  skillForm.costAmount = row.costAmount ?? 0
  skillForm.costDesc = row.costDesc ?? ''
  skillForm.buffDurationRounds = row.buffDurationRounds ?? 0
  // 批次 55（§59.1）：空 / null = 1（后端归一），表单用 undefined 表示「空」
  skillForm.useRange = row.useRange ?? undefined
  skillForm.iconUrl = customSkillIconOf(row)
  skillForm.firstStrike = firstStrikeOf(row.firstStrike)
  skillForm.effects = (row.effects ?? []).map((e) => ({ attrCode: e.attrCode, numValue: e.numValue }))
  skillDialogVisible.value = true
}

function onSkillTypeChange(): void {
  const cap = skillLevelCap.value
  const level = skillForm.skillLevel ?? 1
  if (level < 1) {
    skillForm.skillLevel = 1
  } else if (cap !== null && level > cap) {
    skillForm.skillLevel = cap
  }
}

/** 消耗点类型变化：**清空类型时数量必须归 0**（§36.4「类型为空而数量非 0 → 40000」）；
 *  选上类型后数量从 0 补成 1（后端在「类型非空」分支要求 1~999，0 会被 `40000`）。 */
function onSkillCostTypeChange(): void {
  if (!skillForm.costPointType) {
    skillForm.costAmount = 0
  } else if ((skillForm.costAmount ?? 0) < 1) {
    skillForm.costAmount = 1
  }
}

function addSkillEffect(): void {
  skillForm.effects.push({ attrCode: '', numValue: undefined })
}

function removeSkillEffect(index: number): void {
  skillForm.effects.splice(index, 1)
}

function validateSkillForm(): string {
  const name = skillForm.skillName.trim()
  if (name === '') {
    return '技能名称必填'
  }
  if (name.length > 200) {
    return '技能名称最长 200 个字符'
  }
  if (skillForm.skillDesc.length > 2000) {
    return '技能描述最长 2000 个字符'
  }
  if (skillForm.effectDesc.length > 2000) {
    return '效果说明最长 2000 个字符'
  }
  if (skillForm.costDesc.length > 500) {
    return '消耗说明最长 500 个字符'
  }
  if (!skillForm.skillType) {
    return '技能类型必填（取字典 SKILL_TYPE）'
  }
  const level = skillForm.skillLevel
  if (level === undefined || level === null || !Number.isInteger(level) || level < 1) {
    return '等级必须是 ≥ 1 的整数'
  }
  const cap = skillLevelCap.value
  if (cap !== null && level > cap) {
    return `等级不能超过类型「${dict.label('SKILL_TYPE', skillForm.skillType)}」的上限 ${cap}（取字典 SKILL_TYPE 的 num_value）`
  }
  if (!skillForm.costPointType) {
    if ((skillForm.costAmount ?? 0) !== 0) {
      return '不选消耗点类型时，消耗数量必须为 0（§36.4）'
    }
  } else {
    const amount = skillForm.costAmount
    // 后端在「类型非空」分支要求 1~999（0 与「不消耗」重复，被 40000 拒），前端先按同一口径拦
    if (amount === undefined || amount === null || !Number.isInteger(amount) || amount < 1 || amount > 999) {
      return `选了消耗点类型时，消耗数量必须是 1~999 的整数：实际 ${JSON.stringify(amount)}`
    }
  }
  // 批次 32（§39.2 / §39.7）：增益持续回合 0~99 的整数（0 = 不产生增益）
  const rounds = skillForm.buffDurationRounds ?? 0
  if (!Number.isInteger(rounds) || rounds < 0 || rounds > 99) {
    return `增益持续回合必须是 0~99 的整数（0 = 不产生增益）：实际 ${JSON.stringify(rounds)}`
  }
  // 批次 55（§59.1 / §59.2）：释放距离**可空**（空 = 1），填了就必须是 1~99 的整数
  const useRange = skillForm.useRange
  if (useRange !== undefined && useRange !== null) {
    if (!Number.isInteger(useRange) || useRange < 1 || useRange > 99) {
      return `释放距离必须是 1~99 的整数（空 = 1；§59.1）：实际 ${JSON.stringify(useRange)}`
    }
  }
  // 图标地址可选、≤ 500 字符（§25 R5：超长后端回 40000，前端先按同一口径拦）
  if (skillForm.iconUrl.length > 500) {
    return '技能图标地址最长 500 个字符'
  }
  return validateEffects(skillForm.effects)
}

async function submitSkill(): Promise<void> {
  skillFormError.value = ''
  if (!isAdmin.value) {
    skillFormError.value = '只有管理员能维护技能'
    return
  }
  const invalid = validateSkillForm()
  if (invalid !== '') {
    skillFormError.value = invalid
    return
  }
  const body: SaveSkillRequest = {
    skillName: skillForm.skillName.trim(),
    skillDesc: skillForm.skillDesc.trim() || null,
    skillType: skillForm.skillType,
    skillLevel: Number(skillForm.skillLevel),
    effectDesc: skillForm.effectDesc.trim() || null,
    costDesc: skillForm.costDesc.trim() || null,
    costPointType: skillForm.costPointType || null,
    // 契约：类型为空 ⇔ 数量为 0；0 是合法值，不能用 `|| 3` 那类写法吞掉
    costAmount: skillForm.costPointType ? Number(skillForm.costAmount ?? 0) : 0,
    // 批次 32（§39.2）：增益持续回合 0~99（0 = 不产生增益）；PUT 整体替换必须带上
    buffDurationRounds: Number(skillForm.buffDurationRounds ?? 0),
    // 批次 55（§59.1 / §59.2）：释放距离 1~99，空 = 1（后端归一）。PUT 整体替换，始终显式提交
    useRange: skillForm.useRange === undefined ? null : Number(skillForm.useRange),
    // 图标地址可选、空串与 null 同等 = 用默认图标（§25 R3 / R5）。
    // `PUT` 是整体替换，所以**始终显式提交**（用户点「使用默认图」时发空串，不是省略字段）
    iconUrl: skillForm.iconUrl.trim(),
    // 批次 47（§52.2 / §52.5）：必然先手只收 0 / 1；PUT 整体替换，始终显式提交
    firstStrike: firstStrikeOf(skillForm.firstStrike),
    effects: effectsPayload(skillForm.effects)
  }
  skillSaving.value = true
  try {
    if (skillEditingId.value === '') {
      const created = await skillApi.create(body)
      ElMessage.success(`技能「${created.skillName}」已创建（默认启用）`)
    } else {
      const updated = await skillApi.update(skillEditingId.value, body)
      ElMessage.success(`技能「${updated.skillName}」已保存`)
    }
    skillDialogVisible.value = false
    await loadSkills()
  } catch (e) {
    // 40000 = 等级超类型上限 / 消耗字段矛盾 / 效果属性非法；40423 = 技能没了；40300 = 不是管理员
    skillFormError.value = errText(e)
  } finally {
    skillSaving.value = false
  }
}

async function toggleSkill(row: SkillView): Promise<void> {
  const enable = row.status !== 'ENABLED'
  try {
    await ElMessageBox.confirm(
      enable
        ? `确定启用技能「${row.skillName}」吗？启用后它才会出现在「自带能力」的可选列表里。`
        : `确定停用技能「${row.skillName}」吗？停用只挡「新授予 / 新写入」，已有清单与历史行不重写（§36.6），随时可以重新启用。`,
      enable ? '启用技能' : '停用技能',
      { type: enable ? 'info' : 'warning', confirmButtonText: enable ? '确认启用' : '确认停用', cancelButtonText: '取消' }
    )
  } catch {
    return
  }

  skillActingId.value = row.skillId
  skillError.value = ''
  try {
    if (enable) {
      await skillApi.enable(row.skillId)
      ElMessage.success(`已启用「${row.skillName}」`)
    } else {
      await skillApi.disable(row.skillId)
      ElMessage.success(`已停用「${row.skillName}」`)
    }
    await loadSkills()
  } catch (e) {
    skillError.value = errText(e)
    ElMessage.error(skillError.value)
  } finally {
    skillActingId.value = ''
  }
}

// =====================================================================================
// 页签六：职业经验曲线（契约 §50，批次 44）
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
// 页签七：格类型体力（契约 §59.1 第 5 条 / §59.2；批次 61 / §62.1 改为**按字典动态列出**）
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
 * 启停归一（批次 61）：后端返回数字 `1` / `0`（与 `DictItemEntity` 同一口径），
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

/** 弹窗内锚点按来源类型分（与批次 28 的命名风格一致）：`race-abilities-dialog` 等。 */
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
  void loadTalents()
  void loadSkills()
})

/**
 * 页签切到「职业曲线」时才拉数据：职业列表可能刚在「职业」页签里新增 / 启停过，
 * 曲线行也可能刚被别的管理员改过——每次进页签都重读，不拿缓存当结论。
 *
 * 「格类型体力」（批次 55）同理：只在切到这个页签时读（5 行，代价小；每次进页签都读真值）。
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
            字典码值 / 种族 / 职业：**只停用、不删除**；枚举中文取字典（约定 6）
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
              placeholder="选择字典类型"
              data-testid="dict-type-select"
            >
              <el-option v-for="g in groups" :key="g.dictType" :label="g.dictType" :value="g.dictType" />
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
            历史卡不受影响。种族**值**五项不在本页（`PUT /api/race-attrs/{raceId}` 仍是接口形态）。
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

        <!-- ================= 页签四：天赋（契约 §36.3 / §36.5，批次 29 · D44-a）================= -->
        <el-tab-pane name="talent">
          <template #label>
            <span data-testid="base-data-tab-talent">天赋</span>
          </template>

          <div class="toolbar">
            <el-button :loading="talentLoading" @click="loadTalents">刷新</el-button>
            <el-button type="primary" data-testid="talent-create-button" @click="openTalentCreate">新建天赋</el-button>
            <el-text size="small" type="info">
              列表 = 启用 ∪ 停用（管理员可见停用项）；等级上限取类型字典项的 num_value
            </el-text>
          </div>

          <el-alert
            v-if="talentError"
            :title="talentError"
            type="error"
            :closable="false"
            class="alert"
            data-testid="talent-list-error"
          />

          <el-table v-loading="talentLoading" :data="talentRowViews" border data-testid="talent-table">
            <!-- 图标列显示服务端给的**生效值**（默认素材通用规则 §25 R4：没自定义图标时就是默认天赋图标）。
                 用原生 `<img>`：要断言的正是 `src` 本身，`el-image` 会再包一层、判据得往下钻一层。 -->
            <el-table-column label="图标" width="88">
              <template #default="{ row }">
                <div class="row-icon-cell">
                  <img
                    :src="row.iconUrl"
                    :alt="row.talentName"
                    loading="lazy"
                    class="row-icon"
                    data-testid="talent-icon-cell"
                  />
                  <el-tag
                    v-if="row.iconIsDefault"
                    size="small"
                    type="info"
                    effect="plain"
                    class="row-icon-badge"
                    data-testid="talent-icon-default-badge"
                  >
                    默认
                  </el-tag>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="名称" min-width="180">
              <template #default="{ row }">
                <span data-testid="talent-row-name">{{ row.talentName }}</span>
              </template>
            </el-table-column>
            <el-table-column label="类型" width="120">
              <template #default="{ row }">
                <span data-testid="talent-row-type">{{ row.typeLabel }}</span>
              </template>
            </el-table-column>
            <el-table-column label="等级" width="80">
              <template #default="{ row }">
                <span data-testid="talent-row-level">{{ row.talentLevel }}</span>
              </template>
            </el-table-column>
            <el-table-column label="效果" min-width="200">
              <template #default="{ row }">
                <span data-testid="talent-row-effect">{{ row.effectsText }}</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag size="small" :type="row.statusTag" data-testid="talent-row-status">
                  {{ row.statusLabel }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="170" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" data-testid="talent-edit" @click="openTalentEdit(row)">编辑</el-button>
                <el-button
                  v-if="row.isEnabled"
                  link
                  type="danger"
                  :loading="talentActingId === row.talentId"
                  data-testid="talent-disable"
                  @click="toggleTalent(row)"
                >
                  停用
                </el-button>
                <el-button
                  v-else
                  link
                  type="success"
                  :loading="talentActingId === row.talentId"
                  data-testid="talent-enable"
                  @click="toggleTalent(row)"
                >
                  启用
                </el-button>
              </template>
            </el-table-column>

            <template #empty>
              <el-empty
                :description="talentError ? '加载失败，点上面的「刷新」重试' : '还没有天赋，点右上角「新建天赋」'"
              />
            </template>
          </el-table>

          <el-text size="small" type="info" class="note">
            天赋定义（`T_TALENT` + 效果写 `T_ATTR_VALUE`，owner_type = TALENT）：**只停用、不删除**；
            等级上限来自类型字典项 `num_value`（为空 = 不限）；效果本批只存不算（§36.6，D42 再改公式）。
          </el-text>
        </el-tab-pane>

        <!-- ================= 页签五：技能（契约 §36.3 / §36.5，批次 29 · D44-a）================= -->
        <el-tab-pane name="skill">
          <template #label>
            <span data-testid="base-data-tab-skill">技能</span>
          </template>

          <div class="toolbar">
            <el-button :loading="skillLoading" @click="loadSkills">刷新</el-button>
            <el-button type="primary" data-testid="skill-create-button" @click="openSkillCreate">新建技能</el-button>
            <el-text size="small" type="info">
              列表 = 启用 ∪ 停用；消耗点类型取字典 POINT_TYPE（可空 = 不消耗）；增益回合 0~99（0 = 不产生增益）
            </el-text>
          </div>

          <el-alert v-if="skillError" :title="skillError" type="error" :closable="false" class="alert" data-testid="skill-list-error" />

          <el-table v-loading="skillLoading" :data="skillRowViews" border data-testid="skill-table">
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
              </template>
            </el-table-column>
            <el-table-column label="类型" width="120">
              <template #default="{ row }">
                <span data-testid="skill-row-type">{{ row.typeLabel }}</span>
              </template>
            </el-table-column>
            <el-table-column label="等级" width="80">
              <template #default="{ row }">
                <span data-testid="skill-row-level">{{ row.skillLevel }}</span>
              </template>
            </el-table-column>
            <el-table-column label="消耗" width="140">
              <template #default="{ row }">
                <span data-testid="skill-row-cost">{{ row.costText }}</span>
              </template>
            </el-table-column>
            <!-- 批次 32（§39.2 / §39.7）：增益持续回合（战斗内施放生成的增益回合数；0 / 空 = 不产生增益） -->
            <el-table-column label="增益回合" width="100">
              <template #default="{ row }">
                <span data-testid="skill-row-buff-rounds">{{ row.buffRoundsText }}</span>
              </template>
            </el-table-column>
            <!-- 批次 55（§59.1）：技能释放距离（1~99 格；空 = 1，显示「—」） -->
            <el-table-column label="释放距离" width="100">
              <template #default="{ row }">
                <span data-testid="skill-row-use-range">{{ row.useRangeText }}</span>
              </template>
            </el-table-column>
            <el-table-column label="效果" min-width="180">
              <template #default="{ row }">
                <span data-testid="skill-row-effect">{{ row.effectsText }}</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag size="small" :type="row.statusTag" data-testid="skill-row-status">
                  {{ row.statusLabel }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="170" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" data-testid="skill-edit" @click="openSkillEdit(row)">编辑</el-button>
                <el-button
                  v-if="row.isEnabled"
                  link
                  type="danger"
                  :loading="skillActingId === row.skillId"
                  data-testid="skill-disable"
                  @click="toggleSkill(row)"
                >
                  停用
                </el-button>
                <el-button
                  v-else
                  link
                  type="success"
                  :loading="skillActingId === row.skillId"
                  data-testid="skill-enable"
                  @click="toggleSkill(row)"
                >
                  启用
                </el-button>
              </template>
            </el-table-column>

            <template #empty>
              <el-empty :description="skillError ? '加载失败，点上面的「刷新」重试' : '还没有技能，点右上角「新建技能」'" />
            </template>
          </el-table>

          <el-text size="small" type="info" class="note">
            技能定义（`T_SKILL` + 效果写 `T_ATTR_VALUE`，owner_type = SKILL）：**只停用、不删除**；
            消耗点类型 `POINT_TYPE`（可空）与数量 0~999 必须一致（类型为空 ⇔ 数量为 0）；
            增益回合（批次 32 · §39.2）是**战斗内施放**生成的增益持续回合（0 = 不产生增益），战斗外施放只扣点、不产生战斗效果；
            释放距离（批次 55 · §59.1）1~99 格、空 = 1，判定为「曼哈顿距离 ≤ 该值」，超距后端回 40949；
            图标（默认素材通用规则 §25 R1 / R4）不传就用默认技能图标，列表里显示的是服务端算出的**生效值**。
          </el-text>
        </el-tab-pane>

        <!-- ================= 页签六：职业曲线（契约 §50，批次 44）================= -->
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

        <!-- ================= 页签七：格类型体力（契约 §59.1 第 5 条；批次 61 / §62.1 动态化）================= -->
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
          <el-input :model-value="dictType" disabled data-testid="dict-form-type" />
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

    <!-- ================= 新建 / 编辑天赋（契约 §36.3：类型下拉显示等级上限 + 效果行编辑器）================= -->
    <el-dialog v-model="talentDialogVisible" :title="talentDialogTitle" width="700px" destroy-on-close>
      <el-form label-width="96px">
        <!--
          §25 R5「上传或默认二选一」由**这个控件**保证——
          天赋表单恒带图标控件，默认值就是默认天赋图标（`customValue` 为空时预览 `defaultUrl`）。
          所以「没传图标」不是缺值，而是「用默认图」这一合法选择，提交时发空串。
        -->
        <el-form-item label="图标">
          <ImageUploadField
            v-model:custom-value="talentForm.iconUrl"
            :default-url="assetDefaults.talentIcon"
            label="天赋图标"
            aspect="portrait"
            :disabled="talentSaving"
            scope="talent-icon"
          />
        </el-form-item>
        <el-form-item label="名称" required>
          <el-input
            v-model="talentForm.talentName"
            maxlength="200"
            show-word-limit
            placeholder="必填，≤ 200 字"
            data-testid="talent-form-name"
          />
        </el-form-item>
        <el-form-item label="类型" required>
          <el-select
            v-model="talentForm.talentType"
            placeholder="取字典 TALENT_TYPE"
            data-testid="talent-form-type"
            @change="onTalentTypeChange"
          >
            <el-option
              v-for="o in talentTypeItems"
              :key="o.itemCode"
              :label="typeOptionLabel(talentTypeItems, o.itemCode)"
              :value="o.itemCode"
            />
          </el-select>
          <el-text v-if="!talentTypeItems.length" size="small" type="warning" class="tip">
            字典 TALENT_TYPE 未加载（刷新页面重试）
          </el-text>
        </el-form-item>
        <el-form-item label="等级" required>
          <el-input-number
            v-model="talentForm.talentLevel"
            :min="1"
            :max="talentLevelCap ?? 9999"
            :step="1"
            :precision="0"
            data-testid="talent-form-level"
          />
          <el-text size="small" type="info" class="tip" data-testid="talent-form-level-hint">
            {{ talentLevelCap === null ? '该类型不限等级（类型字典项 num_value 为空）' : `该类型等级上限 ${talentLevelCap}` }}
          </el-text>
        </el-form-item>
        <!-- 批次 47（§52.2）：必然先手（0/1，缺省关）——角色持有该天赋且生效时先手结算排进「必然先手」组 -->
        <el-form-item label="必然先手">
          <el-switch
            v-model="talentForm.firstStrike"
            :active-value="1"
            :inactive-value="0"
            data-testid="talent-form-first-strike"
          />
          <el-text size="small" type="info" class="tip">
            角色持有该天赋且生效（定义启用）时，先手结算把它排进「必然先手」组（§52.3）；缺省关。
          </el-text>
        </el-form-item>
        <el-form-item label="描述">
          <el-input
            v-model="talentForm.talentDesc"
            type="textarea"
            :rows="2"
            maxlength="2000"
            show-word-limit
            placeholder="可选，≤ 2000 字"
            data-testid="talent-form-desc"
          />
        </el-form-item>
        <el-form-item label="效果说明">
          <el-input
            v-model="talentForm.effectDesc"
            type="textarea"
            :rows="2"
            maxlength="2000"
            show-word-limit
            placeholder="可选，≤ 2000 字"
            data-testid="talent-form-effect-desc"
          />
        </el-form-item>
        <el-form-item label="数值效果">
          <div class="effects">
            <div v-for="(effect, index) in talentForm.effects" :key="index" class="effect-row">
              <el-select
                v-model="effect.attrCode"
                placeholder="属性（CHAR_ATTR）"
                class="effect-attr"
                data-testid="talent-effect-attr"
              >
                <el-option v-for="o in attrItems" :key="o.itemCode" :label="o.itemLabel" :value="o.itemCode" />
              </el-select>
              <el-input-number
                v-model="effect.numValue"
                :step="1"
                :precision="0"
                placeholder="数值（可负）"
                data-testid="talent-effect-value"
              />
              <el-button link type="danger" data-testid="talent-effect-remove" @click="removeTalentEffect(index)">
                删掉
              </el-button>
            </div>
            <el-button data-testid="talent-effect-add" @click="addTalentEffect">添加一条效果</el-button>
          </div>
        </el-form-item>
      </el-form>

      <el-alert
        v-if="talentFormError"
        :title="talentFormError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="talent-form-error"
      />

      <template #footer>
        <el-button @click="talentDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="talentSaving" data-testid="talent-submit" @click="submitTalent">
          {{ talentEditingId === '' ? '创建' : '保存' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- ================= 新建 / 编辑技能（比天赋多消耗点类型 / 数量 / 消耗说明）================= -->
    <el-dialog v-model="skillDialogVisible" :title="skillDialogTitle" width="700px" destroy-on-close>
      <el-form label-width="96px">
        <!--
          §25 R5「上传或默认二选一」由**这个控件**保证——
          技能表单恒带图标控件，默认值就是默认技能图标（`customValue` 为空时预览 `defaultUrl`）。
          所以「没传图标」不是缺值，而是「用默认图」这一合法选择，提交时发空串。
        -->
        <el-form-item label="图标">
          <ImageUploadField
            v-model:custom-value="skillForm.iconUrl"
            :default-url="assetDefaults.skillIcon"
            label="技能图标"
            aspect="portrait"
            :disabled="skillSaving"
            scope="skill-icon"
          />
        </el-form-item>
        <el-form-item label="名称" required>
          <el-input
            v-model="skillForm.skillName"
            maxlength="200"
            show-word-limit
            placeholder="必填，≤ 200 字"
            data-testid="skill-form-name"
          />
        </el-form-item>
        <el-form-item label="类型" required>
          <el-select
            v-model="skillForm.skillType"
            placeholder="取字典 SKILL_TYPE"
            data-testid="skill-form-type"
            @change="onSkillTypeChange"
          >
            <el-option
              v-for="o in skillTypeItems"
              :key="o.itemCode"
              :label="typeOptionLabel(skillTypeItems, o.itemCode)"
              :value="o.itemCode"
            />
          </el-select>
          <el-text v-if="!skillTypeItems.length" size="small" type="warning" class="tip">
            字典 SKILL_TYPE 未加载（刷新页面重试）
          </el-text>
        </el-form-item>
        <el-form-item label="等级" required>
          <el-input-number
            v-model="skillForm.skillLevel"
            :min="1"
            :max="skillLevelCap ?? 9999"
            :step="1"
            :precision="0"
            data-testid="skill-form-level"
          />
          <el-text size="small" type="info" class="tip" data-testid="skill-form-level-hint">
            {{ skillLevelCap === null ? '该类型不限等级（类型字典项 num_value 为空）' : `该类型等级上限 ${skillLevelCap}` }}
          </el-text>
        </el-form-item>
        <el-form-item label="消耗点类型">
          <el-select
            v-model="skillForm.costPointType"
            clearable
            placeholder="不消耗（可空）"
            data-testid="skill-form-cost-type"
            @change="onSkillCostTypeChange"
          >
            <el-option v-for="o in pointTypeItems" :key="o.itemCode" :label="o.itemLabel" :value="o.itemCode" />
          </el-select>
        </el-form-item>
        <el-form-item label="消耗数量">
          <!--
            ⚠️ `:key` 不是装饰：Element Plus 2.14.5 的 `el-input-number` 只在 **onMounted** 里写
            `aria-disabled`（onUpdated 只重写 `aria-valuenow`）。本字段「没选消耗点类型」时 disabled、
            选了类型后变 enabled，但输入框上的 `aria-disabled` 会**停在 "true"**——原生 `disabled` 属性其实
            已被移除、真人能输入，可读屏器与 Playwright 的 enabled 判定（role=spinbutton 认 `aria-disabled`）
            会一直认为它是禁用态。按「有没有消耗点类型」重挂载这个输入，让 onMounted 写对 ARIA；
            **disabled 语义保持不变**（没选类型仍然不可填，契约 §36.4）。
          -->
          <el-input-number
            :key="skillForm.costPointType ? 'cost-amount-on' : 'cost-amount-off'"
            v-model="skillForm.costAmount"
            :min="skillForm.costPointType ? 1 : 0"
            :max="999"
            :step="1"
            :precision="0"
            :disabled="!skillForm.costPointType"
            data-testid="skill-form-cost-amount"
          />
          <el-text size="small" type="info" class="tip">
            不选消耗点类型时必须为 0；选了类型后 1~999（契约 §36.4 / 后端同一口径）
          </el-text>
        </el-form-item>
        <el-form-item label="消耗说明">
          <el-input
            v-model="skillForm.costDesc"
            maxlength="500"
            show-word-limit
            placeholder="可选，≤ 500 字"
            data-testid="skill-form-cost-desc"
          />
        </el-form-item>
        <!-- 批次 32（§39.2 / §39.7）：战斗内施放生成的增益持续回合（0~99，0 = 不产生增益） -->
        <el-form-item label="增益回合">
          <el-input-number
            v-model="skillForm.buffDurationRounds"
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
        <!-- 批次 55（§59.1 / §59.2）：技能释放距离（1~99 格；空 = 1） -->
        <el-form-item label="释放距离">
          <el-input-number
            v-model="skillForm.useRange"
            :min="1"
            :max="99"
            :step="1"
            :precision="0"
            placeholder="空 = 1"
            data-testid="skill-form-use-range"
          />
          <el-text size="small" type="info" class="tip" data-testid="skill-form-use-range-tip">
            技能释放距离（1~99 格；**空 = 1**）。判定口径是「曼哈顿距离 ≤ 该值」（§59.1），
            目标是自己时距离按 0 算、恒合法；超距后端回 40949（语义已改为「目标超出距离」）。
          </el-text>
        </el-form-item>
        <!-- 批次 47（§52.2）：必然先手（0/1，缺省关）——已装配该技能时先手结算排进「必然先手」组 -->
        <el-form-item label="必然先手">
          <el-switch
            v-model="skillForm.firstStrike"
            :active-value="1"
            :inactive-value="0"
            data-testid="skill-form-first-strike"
          />
          <el-text size="small" type="info" class="tip">
            角色已装配该技能（主动 / 被动都算）且定义启用时，先手结算把它排进「必然先手」组（§52.3）；缺省关。
          </el-text>
        </el-form-item>
        <el-form-item label="描述">
          <el-input
            v-model="skillForm.skillDesc"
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
            v-model="skillForm.effectDesc"
            type="textarea"
            :rows="2"
            maxlength="2000"
            show-word-limit
            placeholder="可选，≤ 2000 字"
            data-testid="skill-form-effect-desc"
          />
        </el-form-item>
        <el-form-item label="数值效果">
          <div class="effects">
            <div v-for="(effect, index) in skillForm.effects" :key="index" class="effect-row">
              <el-select
                v-model="effect.attrCode"
                placeholder="属性（CHAR_ATTR）"
                class="effect-attr"
                data-testid="skill-effect-attr"
              >
                <el-option v-for="o in attrItems" :key="o.itemCode" :label="o.itemLabel" :value="o.itemCode" />
              </el-select>
              <el-input-number
                v-model="effect.numValue"
                :step="1"
                :precision="0"
                placeholder="数值（可负）"
                data-testid="skill-effect-value"
              />
              <el-button link type="danger" data-testid="skill-effect-remove" @click="removeSkillEffect(index)">
                删掉
              </el-button>
            </div>
            <el-button data-testid="skill-effect-add" @click="addSkillEffect">添加一条效果</el-button>
          </div>
        </el-form-item>
      </el-form>

      <el-alert
        v-if="skillFormError"
        :title="skillFormError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="skill-form-error"
      />

      <template #footer>
        <el-button @click="skillDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="skillSaving" data-testid="skill-submit" @click="submitSkill">
          {{ skillEditingId === '' ? '创建' : '保存' }}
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
.ability-select {
  width: 100%;
}
/* 技能 / 天赋列表的图标格——1:1 缩略图 + 「默认」角标（§25 R4 的可见标记；角标压在盒内左下，照世界观封面的写法） */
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
</style>
