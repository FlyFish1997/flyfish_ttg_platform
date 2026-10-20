<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminDictApi, professionApi, raceApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { auth } from '../../stores/auth'
import { dict } from '../../stores/dict'
import type { DictGroupView, DictItemView, ProfessionView, RaceView } from '../../api/types'

/**
 * 管理员 · 基础数据维护（`docs/接口契约.md` **§35.4 / §35.5**，批次 28 · D30）。
 *
 * 三个页签、两套端点：
 * 1. **字典**：`GET /api/admin/dicts`（**全量含停用**）+ 4 个写端点（新增 / 改名称排序颜色 / 启用 / 停用）。
 *    公开读 `GET /api/dicts` **一行未改**：停用后立刻从公开读消失、再启用立刻恢复，所以本页的
 *    「停用」只该改**状态列**，不该让行消失（§35.2）；
 * 2. **种族 / 职业**：复用批次 20 已冻结的 12 个端点（§27.2，**后端零改动**）。列表 =
 *    `GET /api/races`（启用）∪ `GET /api/races?status=DISABLED`（管理员）按 `raceId` 合并去重。
 *
 * 四条必须由界面体现的口径（照抄契约，不在这里另解释）：
 * - **没有删除**：字典码值 / 种族 / 职业都只停用（§35.2「无删除路由」/ §27.8）；
 * - **代码列只读**：字典的改接口 `PUT .../items/{id}` **不收 `itemCode`**（§35.2），所以编辑弹窗里
 *   `itemCode` 是禁用输入框；`status` 走独立启停端点，`PUT` 也不收；
 * - **新建码值恒启用**，且 `dictType` 必须已存在——本页**不提供「新增字典类型」**（§35.1 不做）；
 * - **枚举中文一律走字典**（约定 6）：状态列用 `ENABLE_STATUS` 的文案，不在这里硬编码另一种说法。
 *
 * 错误码按后端 `code` 分支提示（§35.3 / §27.4）：`40932` 码值重复（停用项也占名）/ `40421` 字典项不存在 /
 * `40417` / `40418` 种族 / 职业不存在 / `40000` 参数不合法 / `40300` 非管理员。
 *
 * 路由：`/admin/base-data`，`meta.adminOnly`（店家 / 玩家敲 URL 会被守卫挡回自己的首页）。
 */

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'
type TabName = 'dict' | 'race' | 'profession'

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
      return '参数不合法：码值需匹配 ^[A-Z][A-Z0-9_]{0,63}$、名称必填 ≤ 200、排序 0..9999、颜色 #RRGGBB'
    case 40300:
      return '需要管理员账号（基础数据只有管理员能维护）'
    case 40417:
      return '种族不存在（可能刚被别的管理员处理过），刷新列表再试'
    case 40418:
      return '职业不存在（可能刚被别的管理员处理过），刷新列表再试'
    case 40421:
      return '字典项不存在，或它不属于这个字典类型，刷新列表再试'
    case 40932:
      return '该字典类型下已存在这个码值（**停用项也占名**），换一个 code 或先启用旧项'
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
}

const professionDialogVisible = ref(false)
const professionEditingId = ref('')
const professionSaving = ref(false)
const professionFormError = ref('')
const professionForm = reactive<ProfessionForm>({ professionName: '', professionDesc: '' })

const professionDialogTitle = computed(() =>
  professionEditingId.value === '' ? '新建职业' : '编辑职业'
)

function openProfessionCreate(): void {
  professionEditingId.value = ''
  professionForm.professionName = ''
  professionForm.professionDesc = ''
  professionFormError.value = ''
  professionDialogVisible.value = true
}

function openProfessionEdit(row: ProfessionView): void {
  professionEditingId.value = row.professionId
  professionForm.professionName = row.professionName
  professionForm.professionDesc = row.professionDesc ?? ''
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
    professionDesc: professionForm.professionDesc.trim() || null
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

onMounted(() => {
  void dict.load()
  if (!isAdmin.value) {
    // 非管理员不白跑必然 40300 的请求（路由守卫本来就会先挡下）
    return
  }
  void loadDicts()
  void loadRaces()
  void loadProfessions()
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
            <el-table-column label="操作" width="170" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" data-testid="race-edit" @click="openRaceEdit(row)">编辑</el-button>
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
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag size="small" :type="row.statusTag" data-testid="profession-row-status">
                  {{ row.statusLabel }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="170" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" data-testid="profession-edit" @click="openProfessionEdit(row)">
                  编辑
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
</style>
