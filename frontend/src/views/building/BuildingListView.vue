<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { buildingApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import BuildingShapeEditor from '../../components/building/BuildingShapeEditor.vue'
import { entranceIssuesOf } from '../../components/building/shapeRules'
import type { ShapeCellLike, ShapeIssue } from '../../components/building/shapeRules'
import type { BuildingView, CellSpec, CopyableBuildingView } from '../../api/types'

/**
 * 建筑列表 + 新建（契约 §7）+ **删除**与**放弃复制授权**（契约 §12.2）。
 *
 * 形状用**点格子编辑器**画（；原来的坐标表格保留为「坐标表」页签）：
 * 局部坐标从 0 起、**不可为负、不可重复**，且**至少一个出入口**（否则后端 40002）。
 * 建筑没有独立的尺寸入参——尺寸由形状的包围盒推出。
 *
 * （契约 §13.1）：每个出入口格还要满足三条——**自己可通行**（显式 `passable=0` → `40008`）、
 * **4 邻里要有本建筑 `passable=1` 的格子**（否则 `40006`：进门后进不了楼里）、**至少一侧不在形状内**
 * （否则 `40007`：门口被自己的格子包住）。**报码顺序与后端逐字对齐**：规则优先
 * （40008 → 40006 → 40007，后端就是按这三条分三趟全扫）→ 同规则内按 (行, 列)；
 * 提交时 payload 也按 (行, 列) 排序，所以「后端第一个抛的码」= 用户看到的第一条。
 * 规则实现在 `components/building/shapeRules.ts`：点格子编辑器实时报警、坐标表上方实时列问题、
 * 提交前 `validateShape` 再拦一道，三处**共用同一个函数**（不各写一份）。
 *
 * 两个页签**共用同一份 `rows`**（单一数据源）：点格子编辑器绑的是由 `rows` 派生并写回的
 * `shapeCells`，所以不会出现「画了但提交的是另一份数据」。
 *
 * 两件事（§12.2）：
 * - **删除 = 改状态 `DELETED`**，不是删行；有「生效落位」（完好 / 已摧毁）→ `40907`
 *   （**只有「已撤下」才算让位**；撤下对「完好」与「已摧毁」两种状态都允许——task-20 放宽后
 *   「撤下就是让位，不论完好还是废墟」），前端给可读说明而不是只弹错误码；
 * - **放弃授权**是**被授权者**那一侧的动作（作者那侧是详情页的「撤回」）；放弃后
 *   `/copyable` 不再返回它，但**已经复制出来的副本不受影响**。
 *
 * 建筑状态走**新字典 `BUILDING_STATUS`**（启用 / 停用 / **已删除**）；建筑**格子**的
 * `status` 仍走 `ENABLE_STATUS`（见后端 `BuildingStatuses` 的注释：两组字典别混用）。
 */
const router = useRouter()

const buildings = ref<BuildingView[]>([])
const copyable = ref<CopyableBuildingView[]>([])
const loading = ref(false)
const errorText = ref('')
const copyableErrorText = ref('')
const saving = ref(false)
const copyingId = ref('')
/** 正在删除的建筑 id / 正在放弃的授权 id：只用来做行内 loading，避免连点。 */
const deletingId = ref('')
const abandoningId = ref('')

const dialogVisible = ref(false)

interface ShapeRow {
  rowNo: number | undefined
  colNo: number | undefined
  cellType: string
  passable: number | undefined
  moveCost: number | undefined
  isEntrance: number
  effectDesc: string
}

interface BuildingForm {
  buildingName: string
  buildingDesc: string
  destructible: number
}

const form = reactive<BuildingForm>({ buildingName: '', buildingDesc: '', destructible: 1 })
const rows = ref<ShapeRow[]>([])
/** 新建弹窗里形状区域的页签（点格子编辑器 / 坐标表）。 */
const shapeTab = ref('grid')

/**
 * 形状格子的默认值：与后端 `BuildingService` 的缺省常量同口径（1 / 1）。
 *
 * 批次 134 / D158：字典 `MAP_CELL_TYPE` 改成 8 码值后，缺省格类型 = **GRASS**
 * （FLOOR 与 WALL 已废止，再写 FLOOR 会撞后端「码值不在字典」的 40000）。
 */
function newShapeRow(rowNo: number, colNo: number): ShapeRow {
  return {
    rowNo,
    colNo,
    cellType: 'GRASS',
    passable: 1,
    moveCost: 1,
    isEntrance: 0,
    effectDesc: ''
  }
}

/**
 * 点格子编辑器的 `v-model`：读 = 从 `rows` 派生 `CellSpec[]`；写 = 把编辑器给的形状**写回 `rows`**。
 * 「格子说明」只有坐标表能填，所以写回时按坐标把旧值带过去，不会被编辑器清掉。
 */
const shapeCells = computed<CellSpec[]>({
  get: () =>
    rows.value
      .filter((r) => r.rowNo !== undefined && r.colNo !== undefined)
      .map((r) => ({
        rowNo: r.rowNo as number,
        colNo: r.colNo as number,
        cellType: r.cellType || undefined,
        passable: r.passable,
        moveCost: r.moveCost,
        isEntrance: r.isEntrance,
        effectDesc: r.effectDesc.trim() || undefined
      })),
  set: (next) => {
    const keepDesc = new Map<string, string>()
    for (const r of rows.value) {
      if (r.rowNo !== undefined && r.colNo !== undefined) {
        keepDesc.set(`${r.rowNo}:${r.colNo}`, r.effectDesc)
      }
    }
    rows.value = next
      .slice()
      .sort((a, b) => a.rowNo - b.rowNo || a.colNo - b.colNo)
      .map((cell) => ({
        rowNo: cell.rowNo,
        colNo: cell.colNo,
        cellType: cell.cellType || 'GRASS',
        passable: cell.passable ?? 1,
        moveCost: cell.moveCost ?? 1,
        isEntrance: cell.isEntrance ?? 0,
        effectDesc: keepDesc.get(`${cell.rowNo}:${cell.colNo}`) ?? cell.effectDesc ?? ''
      }))
  }
})

const cellTypeItems = computed(() => dict.items('MAP_CELL_TYPE'))
const passableOptions = [
  { label: '可通行', value: 1 },
  { label: '不可通行', value: 0 }
]
const flagOptions = [
  { label: '是', value: 1 },
  { label: '否', value: 0 }
]
const destructibleOptions = [
  { label: '可摧毁（1）', value: 1 },
  { label: '不可摧毁（0）', value: 0 }
]

/** 包围盒是**推出来的**（建筑没有独立尺寸入参）：最大行/列 + 1。 */

const quickRows = ref<number | undefined>(2)
const quickCols = ref<number | undefined>(2)

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    buildings.value = await buildingApi.listMine()
  } catch (e) {
    errorText.value = e instanceof ApiError ? e.message : '加载建筑列表失败，请稍后再试'
  } finally {
    loading.value = false
  }
}

async function loadCopyable(): Promise<void> {
  copyableErrorText.value = ''
  try {
    copyable.value = await buildingApi.copyable()
  } catch (e) {
    copyableErrorText.value = e instanceof ApiError ? e.message : '加载「被授权给我复制的建筑」失败'
  }
}

/** 错误码 → 一句「该怎么办」（后端为准，这里只补上下文；风格同 shelf / content 各页的 `hintOf`）。 */
function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '形状不合法：坐标要从 0 起的非负整数且不重复，每格 cellType 必填，moveCost 不能为负'
    case 40002:
      return '形状里至少要有一个出入口（isEntrance=1）'
    case 40006:
      return '出入口在建筑内没有可通行的相邻格（进门后进不了楼里）：把它的上下左右某格设为可通行，或换个出入口位置'
    case 40007:
      return '出入口不在建筑边缘（上下左右都被自己的格子包住，地图上没人能踏上它）：把它挪到形状边缘'
    case 40008:
      return '出入口自己不可通行（门口就是你要踏上去的那一格）：把这一格改成可通行，或换个出入口位置'
    case 40300:
      return '需要店家（或管理员）账号才能创建建筑'
    default:
      return ''
  }
}

function errText(e: unknown): string {
  if (e instanceof ApiError) {
    const hint = hintOf(e.code)
    return `${e.message}（错误码 ${e.code}）${hint ? '，' + hint : ''}`
  }
  return e instanceof Error ? e.message : '创建建筑失败，请稍后再试'
}

function openCreate(): void {
  form.buildingName = ''
  form.buildingDesc = ''
  form.destructible = 1
  // 从空形状开始：点格子编辑器里点几格就是几格（0 格 / 没有出入口都会被本地校验拦住）
  rows.value = []
  shapeTab.value = 'grid'
  dialogVisible.value = true
}

function addRow(): void {
  const index = rows.value.length
  rows.value.push(newShapeRow(0, index))
}

function removeRow(index: number): void {
  rows.value.splice(index, 1)
}

function addEntranceRow(): void {
  const index = rows.value.length
  const next = newShapeRow(0, index)
  next.isEntrance = 1
  rows.value.push(next)
}

/** 「按网格生成」只是把坐标表**可见地填满**，提交的还是表里的内容，不含任何隐藏状态。 */
async function fillGrid(): Promise<void> {
  const r = quickRows.value
  const c = quickCols.value
  if (r === undefined || c === undefined || !Number.isInteger(r) || !Number.isInteger(c) || r < 1 || c < 1) {
    ElMessage.warning('行数与列数必须是 ≥1 的整数')
    return
  }
  if (r * c > 400) {
    ElMessage.warning('这个工具只用于手填小形状，格子数不要超过 400')
    return
  }
  try {
    await ElMessageBox.confirm(`用 ${r} × ${c} 的默认格覆盖当前坐标表？入口会标在 (0,0)。`, '快速排布', {
      type: 'warning'
    })
  } catch {
    return
  }
  const next: ShapeRow[] = []
  for (let rowNo = 0; rowNo < r; rowNo++) {
    for (let colNo = 0; colNo < c; colNo++) {
      const cell = newShapeRow(rowNo, colNo)
      if (rowNo === 0 && colNo === 0) {
        cell.isEntrance = 1
      }
      next.push(cell)
    }
  }
  rows.value = next
}

/**
 * 坐标表当前形状的 §13.1 出入口问题（**实时**，与点格子编辑器共用同一个规则函数）。
 * 坐标表这一侧没有点格子编辑器那种格子标红，所以直接在表上方把问题列出来。
 */
const shapeIssues = computed<ShapeIssue[]>(() => {
  const normalized: ShapeCellLike[] = []
  for (const r of rows.value) {
    const rowNo = r.rowNo
    const colNo = r.colNo
    if (rowNo === undefined || colNo === undefined) {
      continue
    }
    normalized.push({ rowNo, colNo, passable: r.passable, isEntrance: r.isEntrance })
  }
  return entranceIssuesOf(normalized)
})

/** 提交前的本地校验，逐条对应后端的 40000 / 40002 / 40006 / 40007。 */
function validateShape(): string {
  if (rows.value.length === 0) {
    return '形状至少要有 1 个格子（后端 40000）'
  }
  const seen = new Set<string>()
  for (let index = 0; index < rows.value.length; index++) {
    const r = rows.value[index]
    if (!r) {
      continue
    }
    if (
      r.rowNo === undefined ||
      r.colNo === undefined ||
      !Number.isInteger(r.rowNo) ||
      !Number.isInteger(r.colNo) ||
      r.rowNo < 0 ||
      r.colNo < 0
    ) {
      return `第 ${index + 1} 行：坐标必须是从 0 起的整数（不可为负）`
    }
    const key = `${r.rowNo}:${r.colNo}`
    if (seen.has(key)) {
      return `第 ${index + 1} 行：坐标 (${r.rowNo}, ${r.colNo}) 与前面的行重复（后端 40000）`
    }
    seen.add(key)
  }
  if (!rows.value.some((r) => r.isEntrance === 1)) {
    return '至少一个出入口（isEntrance=1），否则后端 40002'
  }
  // 契约 §13.1：每个出入口格都要「楼里能走进去」（40006）且「至少一侧在建筑边缘」（40007）
  const issues = shapeIssues.value
  if (issues.length > 0) {
    const more = issues.length > 1 ? `；另有 ${issues.length - 1} 条，见形状下面的清单` : ''
    return `出入口不满足规则：${issues[0].text}${more}`
  }
  return ''
}

async function submit(): Promise<void> {
  if (!form.buildingName.trim()) {
    ElMessage.warning('建筑名必填')
    return
  }
  const shapeError = validateShape()
  if (shapeError) {
    ElMessage.warning(shapeError)
    return
  }

  // 按 (行, 列) 排序后再提交：后端是「**按规则分三趟全扫**（40008 → 40006 → 40007）、
  // 每趟按请求里的格子顺序」，所以把请求顺序固定成 (行, 列) 之后，
  // 「后端第一个抛的码」= 「前端清单里的第一条」（清单本身就是规则优先 + 同规则按行列）。
  const ordered = rows.value
    .slice()
    .sort((a, b) => (a.rowNo ?? 0) - (b.rowNo ?? 0) || (a.colNo ?? 0) - (b.colNo ?? 0))

  const cells: CellSpec[] = []
  for (const r of ordered) {
    const rowNo = r.rowNo
    const colNo = r.colNo
    if (rowNo === undefined || colNo === undefined) {
      ElMessage.warning('坐标必须是从 0 起的整数')
      return
    }
    cells.push({
      rowNo,
      colNo,
      cellType: r.cellType || undefined,
      passable: r.passable,
      moveCost: r.moveCost,
      isEntrance: r.isEntrance,
      effectDesc: r.effectDesc.trim() || undefined
    })
  }

  saving.value = true
  try {
    const created = await buildingApi.create({
      buildingName: form.buildingName.trim(),
      buildingDesc: form.buildingDesc.trim() || undefined,
      destructible: form.destructible,
      cells
    })
    ElMessage.success(`建筑已创建，形状 ${created.cells.length} 格（创建后形状不可改）`)
    dialogVisible.value = false
    await load()
    await router.push(`/buildings/${created.buildingId}`)
  } catch (e) {
    // 本地已拦一道（validateShape），这里兜底：后端仍返回 40006 / 40007 时给可读提示
    ElMessage.error(errText(e))
  } finally {
    saving.value = false
  }
}

async function copyBuilding(item: CopyableBuildingView): Promise<void> {
  try {
    await ElMessageBox.confirm(
      `复制「${item.buildingName}」成你自己的新建筑？复制品是独立的，且不记来源。`,
      '复制建筑',
      { type: 'warning' }
    )
  } catch {
    return
  }
  copyingId.value = item.buildingId
  try {
    const created = await buildingApi.copy(item.buildingId)
    ElMessage.success('已复制成我自己的建筑')
    await Promise.all([load(), loadCopyable()])
    await router.push(`/buildings/${created.buildingId}`)
  } catch (e) {
    // 授权被撤回 → 40304
    ElMessage.error(e instanceof ApiError ? e.message : '复制失败，请稍后再试')
  } finally {
    copyingId.value = ''
  }
}

/**
 * 删除建筑（契约 §12.2）：**是改状态（DELETED）不是删行**。
 *
 * 有「生效落位」（完好 / 已摧毁）→ 后端 `40907`：给**可读提示**——
 * **先到地图上把这些落位「撤下」**（撤下对「完好」和「已摧毁」都可以；**「已撤下」才算让位**），
 * 并把后端原文一起显示出来。
 */
async function removeBuilding(item: BuildingView): Promise<void> {
  try {
    await ElMessageBox.confirm(
      `确认删除「${item.buildingName}」？` +
        '删除是把状态改成「已删除」，不是抹掉数据——行还留在库里，只是之后不再出现在列表里，' +
        '也不能再被摆放 / 授权 / 复制。若这栋楼还摆在地图上（落位是「完好」或「已摧毁」），后端会拒绝（40907）：' +
        '要先到那张地图上把落位「撤下」（撤下对「完好」和「已摧毁」都可以），只有「已撤下」才算让位。',
      '删除建筑',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  deletingId.value = item.buildingId
  try {
    const updated = await buildingApi.delete(item.buildingId)
    ElMessage.success(
      `已删除「${updated.buildingName}」（状态：${dict.label('BUILDING_STATUS', updated.status)}）—— 只是改了状态，数据没被抹掉`
    )
    await load()
  } catch (e) {
    if (e instanceof ApiError && e.code === 40907) {
      // 只弹错误码等于没说：这里给「为什么不能删 + 该怎么办 + 后端原文」。
      // 口径（task-20 放宽后，与后端实现逐条对齐）：
      // 后端把「完好」与「已摧毁」都算**生效落位** → 删除前必须先把落位**撤下**；
      // 而**撤下对「完好」与「已摧毁」两种状态都允许**（「撤下就是让位，不论完好还是废墟」），
      // 「已撤下」才是唯一的不占用状态。
      // 另外：ElMessageBox 的 message 走 `toDisplayString`，**传 VNode 会被当成对象处理**，
      // 所以这里用纯文本（不会误渲染成 [object Object] / JSON）。
      void ElMessageBox.alert(
        '这栋建筑上还有「生效中的落位」（完好 / 已摧毁），所以不能删除。' +
          '请先到它所在的地图上把这些落位「撤下」——撤下对「完好」和「已摧毁」都可以，' +
          '只有「已撤下」才算让位。' +
          `后端说明：${e.message}`,
        '不能删除（40907）',
        { type: 'warning', confirmButtonText: '知道了' }
      ).catch(() => undefined)
    } else if (e instanceof ApiError && e.code === 40408) {
      ElMessage.warning(`${e.message}（也可能这栋建筑刚刚已被删除——删除后对所有人不可见）`)
    } else {
      ElMessage.error(e instanceof ApiError ? e.message : '删除失败，请稍后再试')
    }
  } finally {
    deletingId.value = ''
  }
}

/**
 * **被授权者**放弃这条复制授权（契约 §12.2）。
 *
 * 放弃后 `/copyable` 不再返回它；**已经复制出来的副本不受影响**（副本是独立的建筑）。
 */
async function abandonShare(item: CopyableBuildingView): Promise<void> {
  try {
    await ElMessageBox.confirm(
      `确认放弃对「${item.buildingName}」的复制授权？放弃后它不再出现在这一区块，` +
        '但已经复制出来的副本不受影响（副本是你名下独立的建筑）。',
      '放弃复制授权',
      { type: 'warning', confirmButtonText: '放弃', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  abandoningId.value = item.shareId
  try {
    const updated = await buildingApi.abandon(item.buildingId, item.shareId)
    ElMessage.success(
      `已放弃复制授权（状态：${dict.label('SHARE_STATUS', updated.status)}）—— 已经复制出来的副本不受影响`
    )
    await loadCopyable()
  } catch (e) {
    // 不是被授权者 → 40302；授权记录不存在 / 不属于这个建筑 → 40404；建筑不可见 → 40408
    ElMessage.error(e instanceof ApiError ? e.message : '放弃授权失败，请稍后再试')
  } finally {
    abandoningId.value = ''
  }
}

function fmt(t: string | null): string {
  return t ? t.replace('T', ' ').slice(0, 19) : '—'
}

function dictTagStyle(dictType: string, code: string | null | undefined): Record<string, string> {
  const color = dict.color(dictType, code)
  return color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
}

onMounted(() => {
  void load()
  void loadCopyable()
})
</script>

<template>
  <div class="page">
    <el-card>
      <template #header>
        <div class="head">
          <span>我的建筑</span>
          <el-button type="primary" @click="openCreate">新建建筑</el-button>
        </div>
      </template>

      <el-text size="small" type="info" class="hint">
        建筑是「可复用的整体」：形状 = 相对左上角的坐标集合，<b>至少一个出入口</b>，而且每个出入口
        <b>自己必须可通行</b>（本身是墙就进不去，后端 40008）、<b>4 邻里要有本建筑可通行的格子</b>
        （否则进门后进不了楼里，后端 40006）、<b>至少一侧要在建筑边缘</b>
        （否则门口被自己的格子包住，后端 40007）——推论：<b>建筑至少要 2 格</b>（门口旁边要有能站的一格），
        单格形状必然命中 40006；<b>形状一经创建不可改</b>（要新形状就新建一个建筑）。
        落位到地图上时格子由服务端物化。
        「删除」是把状态改成「已删除」<b>不是抹掉数据</b>：删掉后不再出现在本列表；但若它还摆在地图上
        （落位是「完好」或「已摧毁」），删除会被后端拒（40907）——要先到那张地图上把这些落位<b>「撤下」</b>
        （撤下对「完好」和「已摧毁」都可以），只有<b>「已撤下」才算让位</b>。
      </el-text>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

      <el-table v-loading="loading" :data="buildings" border>
        <el-table-column prop="buildingName" label="建筑名" min-width="180">
          <template #default="{ row }">
            <el-button link type="primary" @click="router.push(`/buildings/${row.buildingId}`)">
              {{ row.buildingName }}
            </el-button>
          </template>
        </el-table-column>
        <el-table-column label="说明" min-width="200">
          <template #default="{ row }">{{ row.buildingDesc || '—' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag size="small" :style="dictTagStyle('BUILDING_STATUS', row.status)">
              {{ dict.label('BUILDING_STATUS', row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="可摧毁" width="100">
          <template #default="{ row }">
            <el-tag size="small" :type="row.destructible === 0 ? 'danger' : 'success'">
              {{ row.destructible === 0 ? '不可摧毁' : '可摧毁' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="170">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="更新时间" width="170">
          <template #default="{ row }">{{ fmt(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="180" fixed="right">
          <template #default="{ row, $index }">
            <el-button link type="primary" @click="router.push(`/buildings/${row.buildingId}`)">详情</el-button>
            <el-button
              link
              type="danger"
              :loading="deletingId === row.buildingId"
              @click="removeBuilding(buildings[$index])"
            >
              删除
            </el-button>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty description="还没有建筑，点右上角「新建建筑」" />
        </template>
      </el-table>
    </el-card>

    <el-card>
      <template #header>被授权给我复制的建筑</template>

      <el-alert v-if="copyableErrorText" :title="copyableErrorText" type="error" :closable="false" class="alert" />
      <el-text size="small" type="info" class="hint">
        这里是别人（店家）授权给我复制的建筑。<b>必须先复制成我自己的建筑</b>，才能把它落位到地图上
        ——拿着授权直接落位会被后端拒（40302）。不想要这条授权可以「放弃授权」：放弃后本区块不再显示它，
        <b>已经复制出来的副本不受影响</b>（副本是你名下独立的建筑）。
      </el-text>

      <el-table :data="copyable" border>
        <el-table-column prop="buildingName" label="建筑名" min-width="180" />
        <el-table-column label="说明" min-width="200">
          <template #default="{ row }">{{ row.buildingDesc || '—' }}</template>
        </el-table-column>
        <el-table-column label="所有者" width="220">
          <template #default="{ row }">{{ row.ownerId }}</template>
        </el-table-column>
        <el-table-column label="可摧毁" width="100">
          <template #default="{ row }">{{ row.destructible === 0 ? '不可摧毁' : '可摧毁' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag size="small" :style="dictTagStyle('BUILDING_STATUS', row.status)">
              {{ dict.label('BUILDING_STATUS', row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="210" fixed="right">
          <template #default="{ row, $index }">
            <el-button
              link
              type="primary"
              :loading="copyingId === row.buildingId"
              @click="copyBuilding(copyable[$index])"
            >
              复制成我的
            </el-button>
            <el-button
              link
              type="danger"
              :loading="abandoningId === row.shareId"
              @click="abandonShare(copyable[$index])"
            >
              放弃授权
            </el-button>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty description="没有别人授权给我复制的建筑" />
        </template>
      </el-table>
    </el-card>

    <el-dialog v-model="dialogVisible" title="新建建筑（形状用点格子编辑器画）" width="1000px">
      <el-form label-width="110px">
        <el-form-item label="建筑名" required>
          <el-input v-model="form.buildingName" maxlength="200" show-word-limit class="w360" />
        </el-form-item>
        <el-form-item label="说明">
          <el-input v-model="form.buildingDesc" type="textarea" :rows="2" class="w520" />
        </el-form-item>
        <el-form-item label="可摧毁">
          <el-select v-model="form.destructible" class="w240">
            <el-option v-for="opt in destructibleOptions" :key="opt.value" :label="opt.label" :value="opt.value" />
          </el-select>
          <el-text size="small" type="info" class="tip">
            缺省可摧毁；destructible=0 的建筑在地图上不能被摧毁（后端 40906）
          </el-text>
        </el-form-item>
      </el-form>

      <el-divider content-position="left">
        形状（至少一个出入口；出入口须「自己可通行」「楼里能走进去」「在建筑边缘」；局部坐标从 0 起）
      </el-divider>

      <el-tabs v-model="shapeTab">
        <el-tab-pane label="点格子编辑器" name="grid">
          <BuildingShapeEditor v-model="shapeCells" />
        </el-tab-pane>

        <el-tab-pane label="坐标表" name="table">
          <div class="shape-tools">
        <el-button size="small" @click="addRow">加一行</el-button>
        <el-button size="small" @click="addEntranceRow">加一行（标为出入口）</el-button>
        <span class="quick">
          <el-input-number v-model="quickRows" size="small" :min="1" :max="20" />
          <span class="times">×</span>
          <el-input-number v-model="quickCols" size="small" :min="1" :max="20" />
          <el-button size="small" @click="fillGrid">按网格生成（覆盖）</el-button>
        </span>
        <el-text size="small" type="info">坐标表与「点格子编辑器」是同一份数据（这里能填每格的说明）</el-text>
      </div>

      <el-table :data="rows" border size="small" max-height="320">
        <el-table-column label="行 No" width="120">
          <template #default="{ row }">
            <el-input-number v-model="row.rowNo" size="small" :min="0" :controls="false" class="w100" />
          </template>
        </el-table-column>
        <el-table-column label="列 No" width="120">
          <template #default="{ row }">
            <el-input-number v-model="row.colNo" size="small" :min="0" :controls="false" class="w100" />
          </template>
        </el-table-column>
        <el-table-column label="格子类型" width="150">
          <template #default="{ row }">
            <el-select v-model="row.cellType" size="small">
              <el-option
                v-for="item in cellTypeItems"
                :key="item.itemCode"
                :label="item.itemLabel"
                :value="item.itemCode"
              />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column label="可通行" width="120">
          <template #default="{ row }">
            <el-select v-model="row.passable" size="small">
              <el-option v-for="opt in passableOptions" :key="opt.value" :label="opt.label" :value="opt.value" />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column label="消耗" width="110">
          <template #default="{ row }">
            <el-input-number v-model="row.moveCost" size="small" :min="0" :controls="false" class="w90" />
          </template>
        </el-table-column>
        <el-table-column label="出入口" width="110">
          <template #default="{ row }">
            <el-select v-model="row.isEntrance" size="small">
              <el-option v-for="opt in flagOptions" :key="opt.value" :label="opt.label" :value="opt.value" />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column label="格子说明" min-width="160">
          <template #default="{ row }">
            <el-input v-model="row.effectDesc" size="small" placeholder="可留空" />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="80" fixed="right">
          <template #default="{ $index }">
            <el-button link type="danger" @click="removeRow($index)">删除</el-button>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty description="形状为空——加一行，或按网格生成" :image-size="50" />
        </template>
      </el-table>

      <el-alert
        v-if="shapeIssues.length > 0"
        type="error"
        :closable="false"
        class="alert shape-note"
        :title="
          `出入口不满足规则（${shapeIssues.length} 条）：` +
          shapeIssues.map((issue) => issue.text).join('；')
        "
      />

      <el-alert
        type="info"
        :closable="false"
        class="alert shape-note"
        title="坐标是相对左上角的局部坐标（从 0 起）。缺省值：地面 / 可通行 / 消耗 1；出入口至少一个，且每个出入口「自己可通行」「4 邻里要有本建筑可通行的格子」「至少一侧在建筑边缘」（否则后端 40008 / 40006 / 40007）。形状创建后不可改。"
      />
        </el-tab-pane>
      </el-tabs>

      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submit">
          创建建筑（{{ rows.length }} 格）
        </el-button>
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
}
.hint {
  display: block;
  margin-bottom: 12px;
}
.alert {
  margin-bottom: 12px;
}
.shape-tools {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}
.quick {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.times {
  color: var(--el-text-color-secondary);
}
.tip {
  margin-left: 12px;
}
.shape-note {
  margin-top: 10px;
  margin-bottom: 0;
}
.w90 {
  width: 90px;
}
.w100 {
  width: 100px;
}
.w240 {
  width: 240px;
}
.w360 {
  width: 360px;
}
.w520 {
  width: 520px;
}
</style>
