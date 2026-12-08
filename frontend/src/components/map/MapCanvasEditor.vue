<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { dict } from '../../stores/dict'
import { cellImages } from '../../stores/cellImages'
import type { CellUpsert, MapBuildingDetailView, MapCellView } from '../../api/types'

/**
 * 父层传进来的「图上角色标记」批次 74（D94）：地图编辑里放 / 移 NPC 的**只读展示数据**。
 * 坐标是 0 起的行列（与格子同一套）；`status = ON_MAP` 的行才画，`OFF_MAP` 不画。
 */
export interface MapCharacterMark {
  characterId: string
  characterName: string
  rowNo: number | null
  colNo: number | null
  status: string
}

/**
 * 图形化地图格子编辑器（**canvas 渲染**）。
 *
 * 为什么必须是 canvas：地图上限 200×200 = 40000 格，一DOM节点一格会直接卡死。
 * 但 canvas 有三层尺寸，必须一起算对，否则会「看得见但点不准」：
 * - **CSS 尺寸** = `colCount*cellSize × rowCount*cellSize`（滚动容器 `overflow:auto` 承载大图）；
 * - **内部像素尺寸（attr）** = CSS × `devicePixelRatio`（Retina 不处理就发虚）；
 * - 鼠标坐标一律用 `getBoundingClientRect()` 反算，**滚动偏移天然包含在 rect 里**。
 *
 * 重绘只走 `requestAnimationFrame`（`scheduleDraw`），mousemove / scroll 不触发重排；
 * 且每帧只画**可视窗口**（外扩一屏），所以 4 万格的大图也只在可见范围内循环。
 *
 * 口径（都不在这里改契约）：
 * - 颜色/文案全部走 `dict.color` / `dict.label`（`MAP_CELL_TYPE`），组件里不写死枚举色；
 * - `update:pending` 只发**与原始值不同**的格子（null/不传 = 这一项不改，所以字段级 diff）；
 * - 擦除 = 恢复默认格（GRASS / 可通行 / 消耗 1），口径同后端 `MapDefaults`；
 * - 落位覆盖层：`INTACT` 半透明底 + 描边 + 出入口 ▲；`DESTROYED` 用 RUINS 字典色 + 深色斜纹；
 *   `REMOVED` 只画虚线轮廓（不填充 = 让位给地图底色），且**默认由父层过滤掉、根本不传进来**；
 *   ▲ 与落位状态**解耦**：该格 `isEntrance === 1` 且落位不是 `REMOVED` 就画，
 *   哪怕这一格自己是 `RUINS`（整栋摧毁后门口也还在画）——白色填充 + 深色描边；
 * - **生效格优先**（跨表决策 29）：通行性 / 消耗标记按「有完好 / 已摧毁覆盖就用覆盖值，否则用底色格」
 *   画在**覆盖层之上**——否则 RUINS 实填会把底色的「不可通行叉」整片盖掉（用户验收缺陷 B）。
 *
 * ## （契约 §62.1 第 4 条）：**消耗不再手工填**
 *
 * 画笔只选「类型 / 通行」；**落笔 / 擦除 / 矩形填充 / 表格改类型**时，`move_cost` 按该类型的
 * 格类型体力自动带入（父层 `MapDetailView` 进入编辑时读一次 `GET /api/admin/cell-type-stamina`
 * 并传 `cellTypeCosts`，未加载到的类型按 1 兜底）。格子上仍画自动带入的数字（只读）。
 */

/** 父层传进来的「待摆放建筑」：只需要建筑 ID、显示名与**局部坐标**集合。 */
interface PlaceShape {
  buildingId: string
  label: string
  cells: Array<{ rowNo: number; colNo: number }>
}

type Tool = 'brush' | 'erase' | 'rect' | 'place' | 'npc' | 'select'

interface CellValues {
  cellType: string
  passable: number
  moveCost: number
  effectDesc: string
}

/** 与后端 `MapDefaults` 同口径：擦除就是恢复这三项（批次 134 / D158：默认格 = GRASS 草地）。 */
const DEFAULT_CELL_TYPE = 'GRASS'
const DEFAULT_PASSABLE = 1
const DEFAULT_MOVE_COST = 1
/** 字典没给 colorValue 时的兜底（刻意不用任何字典色值，避免和枚举色混淆）。 */
const FALLBACK_COLOR = '#e8eaed'
/** 「待保存」标记色：与已保存的格子一眼区分开。 */
const PENDING_COLOR = '#e11d48'
/** 选区/预览用的界面色（不是枚举色，属于界面 chrome）。 */
const HOVER_COLOR = 'rgba(64,158,255,0.95)'
const SELECT_COLOR = '#7c3aed'
/** canvas 后备存储的像素上限：大图 + 大格子时也不能把显存/内存打爆。 */
const MAX_BACKING_PIXELS = 40_000_000
/**
 * 格类型图片的**性能闸**（批次 134 / D158；阈值推导见 `draw()` 里 `useTypeImages` 的注释）：
 * 格宽小于它不贴图（糊成噪点），可见格数超过上限也不贴图（逐格 drawImage 会拖慢滚动）。
 */
const MIN_IMAGE_CELL_SIZE = 8
const MAX_IMAGE_CELLS = 20_000

// ---- 格子大小（用户验收：原来的 12px 默认 / 32px 上限在大屏上太小，没法点）----

/** 滑杆范围：下限 4，**上限 32 → 128**。 */
const CELL_MIN = 4
const CELL_MAX = 128
/** 自动适配的下限：再小就点不准；200×200 的图此时是「整图 1600px」那个量级。 */
const AUTO_MIN = 8
/** 浏览器 canvas 单边 CSS 尺寸的安全上限（自动值再夹一道，避免撑爆画布）。 */
const CANVAS_MAX_CSS = 8192

const props = withDefaults(
  defineProps<{
    cells: MapCellView[]
    placements: MapBuildingDetailView[]
    rowCount: number
    colCount: number
    /** 可选：当前要摆放的建筑模板（父层用 buildingApi.get 取到它的局部坐标格子）。 */
    placeShape?: PlaceShape | null
    /** 可选：选中落位的操作禁用原因（父层按建筑 destructible / 状态算出来）。空串 = 可用。 */
    selectionBlocked?: { destroy: string; remove: string } | null
    /** 可选：整栋复原请求进行中（按钮 loading + 防重复点击；）。 */
    restoringAll?: boolean
    /**
     * **格类型 → 体力消耗**映射（契约 §62.1 第 4 条）。
     *
     * 父层进入编辑时读一次 `GET /api/admin/cell-type-stamina`（店家已可读）并传进来；
     * 落笔 / 矩形填充 / 表格改类型时按它自动写 `move_cost`。**未加载到的类型按 1 兜底**（不阻断编辑）。
     */
    cellTypeCosts?: Record<string, number>
    /**
     * （批次 74 / D94）图上角色标记（只读展示 + 「放 NPC」工具点击目标）：
     * 父层从 `GET /api/maps/{id}/characters` 读回来传进来；画布只负责画 ◆ 与点击回传。
     */
    characters?: MapCharacterMark[]
  }>(),
  { placeShape: null, selectionBlocked: null, restoringAll: false, cellTypeCosts: () => ({}), characters: () => [] }
)

const emit = defineEmits<{
  (e: 'update:pending', pending: Map<string, CellUpsert>): void
  (e: 'place', payload: { buildingId: string; originRow: number; originCol: number }): void
  (e: 'destroy', mapBuildingId: string): void
  (e: 'remove', mapBuildingId: string): void
  (e: 'select', mapBuildingId: string | null): void
  /** 逐格变废墟（§12.3）：被建筑占用的格子只能走这两个动作。 */
  (e: 'ruin', payload: { mapBuildingId: string; rowNo: number; colNo: number }): void
  /** 逐格恢复原状（§12.3）。 */
  (e: 'restore', payload: { mapBuildingId: string; rowNo: number; colNo: number }): void
  /** 整栋复原（ / §30.3）：只对「已摧毁」落位出现。 */
  (e: 'restoreAll', mapBuildingId: string): void
  /**
   * （批次 74 / D94）「放 NPC」工具下点了一格：父层调 `PUT /api/characters/{id}/position`
   * 完成放置 / 移动（判定全在服务端）；画布只回传坐标。
   */
  (e: 'npcCell', payload: { rowNo: number; colNo: number }): void
}>()

// ---------- 状态 ----------

/** 首帧占位值：挂载后立刻按容器宽度自动适配（见 `applyAutoCellSize`）。 */
const cellSize = ref(12)
/** 自动适配模式：默认开；用户一动滑杆就转手动，之后不再被自动值覆盖（「适配宽度」恢复）。 */
const autoFit = ref(true)
/** 自动适配被上下限夹过 / 被画布上限限制时的说明文案。 */
const autoFitNote = ref('')
const tool = ref<Tool>('brush')
/**
 * 画笔（§62.1 第 4 条）：**只选 类型 / 通行**，不再手工填「消耗」。
 * 消耗由 `cellTypeCosts[cellType]` 自动带入（落笔 / 矩形填充 / 擦除都走 {@link autoMoveCost}）。
 */
const brush = reactive({
  cellType: DEFAULT_CELL_TYPE,
  passable: DEFAULT_PASSABLE as number
})

/**
 * 某类型的**自动体力消耗**：映射里有就用，没有按 1 兜底。
 *
 * 为什么兜底 1 而不是阻断：基础数据暂时读不到时编辑器仍要能用（契约 §62 第 1 条「不阻断编辑」）。
 */
function autoMoveCost(cellType: string): number {
  const mapped = props.cellTypeCosts[cellType]
  return typeof mapped === 'number' && Number.isFinite(mapped) ? mapped : DEFAULT_MOVE_COST
}

/** 当前画笔类型会带入的消耗（工具栏只读展示，让用户知道落笔会写多少）。 */
const brushAutoCost = computed(() => autoMoveCost(brush.cellType))
const localHint = ref('')
const hover = ref<{ row: number; col: number } | null>(null)
const selectedId = ref<string | null>(null)
/** 选中的「被建筑占用」的格：只能逐格变废墟 / 恢复原状（§12.3）。 */
const selectedCell = ref<{ row: number; col: number } | null>(null)
const scrollLeft = ref(0)
const scrollTop = ref(0)
const viewW = ref(0)
const viewH = ref(0)

/** 本地编辑（含尚未产生差异的项）；对外只发 diff 后的结果。 */
const pendingRaw = ref<Map<string, CellValues>>(new Map())

const dragging = ref(false)
const rectAnchor = ref<{ row: number; col: number } | null>(null)
const rectEnd = ref<{ row: number; col: number } | null>(null)
const lastPaint = ref<{ row: number; col: number } | null>(null)

const viewportRef = ref<HTMLDivElement | null>(null)
const canvasRef = ref<HTMLCanvasElement | null>(null)

const passableOptions = [
  { label: '可通行', value: 1 },
  { label: '不可通行', value: 0 }
]

// ---------- 基础数据 ----------

const rows = computed(() => Math.max(0, Math.floor(props.rowCount ?? 0)))
const cols = computed(() => Math.max(0, Math.floor(props.colCount ?? 0)))
const hasGrid = computed(() => rows.value > 0 && cols.value > 0)
const hasCells = computed(() => (props.cells ?? []).length > 0)

const cellTypeItems = computed(() => dict.items('MAP_CELL_TYPE'))
const ruinLabel = computed(() => dict.label('MAP_CELL_TYPE', 'RUINS'))
const ruinColor = computed(() => dict.color('MAP_CELL_TYPE', 'RUINS') ?? FALLBACK_COLOR)

/**
 * 图例色块的样式：**有类型图片就用图片，没有就用字典色**（与画布同一口径）。
 * 图片以小缩略块铺满色块，看不出接缝（`background-size: cover`）。
 */
function legendSwatchStyle(cellType: string): Record<string, string> {
  const url = cellImages.urlFor(cellType)
  const color = dict.color('MAP_CELL_TYPE', cellType) ?? FALLBACK_COLOR
  if (url) {
    return { backgroundColor: color, backgroundImage: `url("${url}")`, backgroundSize: 'cover' }
  }
  return { backgroundColor: color }
}

// ---------- 格子大小：默认「自动适配容器宽度」 ----------

/**
 * 画布安全上限换算成「每格最多多少 px」：单边 CSS 尺寸不超 {@link CANVAS_MAX_CSS}。
 * 200×200 时是 40px/格 —— 滑杆上限与自动适配都要服从它，否则画布会被撑到浏览器上限外。
 */
const canvasCellCap = computed(() => {
  const c = cols.value
  const r = rows.value
  if (c <= 0 || r <= 0) {
    return CELL_MAX
  }
  const byCol = Math.floor(CANVAS_MAX_CSS / c)
  const byRow = Math.floor(CANVAS_MAX_CSS / r)
  return Math.max(CELL_MIN, Math.min(byCol, byRow))
})

/** 滑杆上限：`CELL_MAX` 再受画布上限约束（动态 max，用户手动也撑不爆画布）。 */
const sliderMax = computed(() => Math.max(CELL_MIN, Math.min(CELL_MAX, canvasCellCap.value)))

/** 被画布上限限制时的说明（一直显示，免得让人以为滑杆坏了）。 */
const sizeNote = computed(() => {
  if (autoFitNote.value) {
    return autoFitNote.value
  }
  if (canvasCellCap.value < CELL_MAX) {
    return `已按画布上限限制：${cols.value}×${rows.value} 时每格最多 ${canvasCellCap.value}px（画布单边 ≤ ${CANVAS_MAX_CSS}px）`
  }
  return ''
})

/** 碰到 128 滑杆上限时的中性说明（正常现象，不是警告）。 */
const sizeInfo = computed(() =>
  !sizeNote.value && cellSize.value >= CELL_MAX ? `已是最大格 ${CELL_MAX}px（容器更宽也不会再放大）` : ''
)

/** 自动值 = clamp(floor(可用宽度 / 列数), 8, 128)，再夹画布上限；只有「被画布上限压住」才给提示。 */
function computeAutoCellSize(available: number): { value: number; note: string } {
  const colCount = cols.value
  const rowCount = rows.value
  if (colCount <= 0 || rowCount <= 0) {
    return { value: AUTO_MIN, note: '' }
  }
  const raw = Math.floor(available / colCount)
  const cap = canvasCellCap.value
  const upper = Math.min(CELL_MAX, cap)
  if (raw < AUTO_MIN) {
    return {
      value: AUTO_MIN,
      note: `已按最小格 ${AUTO_MIN}px 显示：${colCount} 列按容器宽度算每格只有 ${raw}px，再小就点不准了`
    }
  }
  if (raw > upper) {
    return {
      value: upper,
      note:
        cap < CELL_MAX
          ? `已按画布上限限制为 ${upper}px/格：${colCount}×${rowCount} 时画布单边最多 ${CANVAS_MAX_CSS}px`
          : ''
    }
  }
  return { value: raw, note: '' }
}

/** 按当前容器宽度自动适配一次（手动模式下不做任何事——用户的选择优先）。 */
function applyAutoCellSize(): void {
  if (!autoFit.value) {
    return
  }
  const vp = viewportRef.value
  if (!vp) {
    return
  }
  const available = vp.clientWidth
  if (available <= 0 || cols.value <= 0) {
    return
  }
  const next = computeAutoCellSize(available)
  autoFitNote.value = next.note
  if (cellSize.value !== next.value) {
    cellSize.value = next.value
  }
}

/** 用户动过滑杆 → 手动模式（自动适配不再覆盖）。 */
function onCellSizeChange(): void {
  autoFit.value = false
  autoFitNote.value = ''
}

/** 「适配宽度」按钮：回到自动模式并立刻按容器宽度算一次。 */
function resetAutoFit(): void {
  autoFit.value = true
  applyAutoCellSize()
  scheduleDraw()
}

/** 尺寸变化时也要守住画布上限（手动模式下同样夹一次，避免越界把画布撑爆）。 */
function clampCellSizeToLimits(): void {
  const max = sliderMax.value
  if (cellSize.value > max) {
    cellSize.value = max
    if (!autoFitNote.value) {
      autoFitNote.value = `已按画布上限限制为 ${max}px/格（画布单边 ≤ ${CANVAS_MAX_CSS}px）`
    }
  }
  if (cellSize.value < CELL_MIN) {
    cellSize.value = CELL_MIN
  }
}

function keyOf(rowNo: number, colNo: number): string {
  return `${rowNo}:${colNo}`
}

/** 服务端原值（判定「这一格到底改没改」的基准）。 */
const baseByKey = computed(() => {
  const m = new Map<string, CellValues>()
  for (const c of props.cells ?? []) {
    m.set(keyOf(c.rowNo, c.colNo), {
      cellType: c.cellType ?? DEFAULT_CELL_TYPE,
      passable: c.passable ?? DEFAULT_PASSABLE,
      moveCost: c.moveCost ?? DEFAULT_MOVE_COST,
      effectDesc: c.effectDesc ?? ''
    })
  }
  return m
})

function defaultValues(): CellValues {
  return {
    cellType: DEFAULT_CELL_TYPE,
    passable: DEFAULT_PASSABLE,
    moveCost: DEFAULT_MOVE_COST,
    effectDesc: ''
  }
}

/** 当前该显示的值：本地编辑优先，其次服务端原值，都没有就按默认格。 */
function valuesAt(rowNo: number, colNo: number): CellValues {
  const key = keyOf(rowNo, colNo)
  return pendingRaw.value.get(key) ?? baseByKey.value.get(key) ?? defaultValues()
}

/** 对外提交用的集合：**逐字段 diff**，与原始值相同的格子不进集合。 */
const pendingCells = computed<Map<string, CellUpsert>>(() => {
  const out = new Map<string, CellUpsert>()
  for (const [key, cur] of pendingRaw.value) {
    const parts = key.split(':')
    const rowNo = Number(parts[0])
    const colNo = Number(parts[1])
    const base = baseByKey.value.get(key) ?? defaultValues()
    const patch: CellUpsert = { rowNo, colNo }
    let dirty = false
    if (cur.cellType !== base.cellType) {
      patch.cellType = cur.cellType
      dirty = true
    }
    if (cur.passable !== base.passable) {
      patch.passable = cur.passable
      dirty = true
    }
    if (cur.moveCost !== base.moveCost) {
      patch.moveCost = cur.moveCost
      dirty = true
    }
    if (cur.effectDesc !== base.effectDesc) {
      patch.effectDesc = cur.effectDesc
      dirty = true
    }
    if (dirty) {
      out.set(key, patch)
    }
  }
  return out
})

/** 落位覆盖：格子 → 落位（用于命中测试与悬停说明；后建的落位在上层）。 */
const placementCells = computed(() => {
  const m = new Map<string, MapBuildingDetailView>()
  for (const p of props.placements ?? []) {
    for (const cell of p.cells ?? []) {
      m.set(keyOf(cell.rowNo, cell.colNo), p)
    }
  }
  return m
})

/** 完好落位占用的格子（后端重叠判定 40905 只看 INTACT；撤下 / 摧毁让位）。 */
const intactCells = computed(() => {
  const s = new Set<string>()
  for (const p of props.placements ?? []) {
    if (p.status !== 'INTACT') {
      continue
    }
    for (const cell of p.cells ?? []) {
      s.add(keyOf(cell.rowNo, cell.colNo))
    }
  }
  return s
})

/**
 * 「当前生效格」的通行性 / 消耗（跨表决策 29：通行性属于「这一格现在能不能走」）：
 * 有 `INTACT` / `DESTROYED` 覆盖就用落位物化格的值，否则用地图底色格。
 * `REMOVED` 不算覆盖——它已让位，露出的就是地图底色（只在开关打开时画虚线轮廓）。
 * 后建的落位覆盖先建的，与绘制层叠顺序一致。
 *
 * 这个集合同时也是「**被建筑占用的格子**」：与后端 `MapService.occupiedCoords`
 * 同一口径（完好 ∪ 已摧毁；已撤下不算）——普通笔刷一律不许写这些格子（40908）。
 */
const overlayValues = computed(() => {
  const m = new Map<string, { cellType: string; passable: number; moveCost: number }>()
  for (const p of props.placements ?? []) {
    if (p.status !== 'INTACT' && p.status !== 'DESTROYED') {
      continue
    }
    for (const cell of p.cells ?? []) {
      m.set(keyOf(cell.rowNo, cell.colNo), {
        cellType: cell.cellType ?? DEFAULT_CELL_TYPE,
        passable: cell.passable ?? DEFAULT_PASSABLE,
        moveCost: cell.moveCost ?? DEFAULT_MOVE_COST
      })
    }
  }
  return m
})

/** 这一格是否被生效落位占用（占用格只能逐格变废墟 / 恢复原状）。 */
function isOccupied(rowNo: number, colNo: number): boolean {
  return overlayValues.value.has(keyOf(rowNo, colNo))
}

/**
 * （批次 74 / D94）「这一格站着谁」：`status = ON_MAP` 的角色标记按坐标索引。
 * 同格理论上放不下两个角色（后端同格唯一 40913），所以每格至多一个标记。
 */
const characterCells = computed(() => {
  const m = new Map<string, MapCharacterMark>()
  for (const ch of props.characters ?? []) {
    if (ch.status !== 'ON_MAP' || ch.rowNo === null || ch.colNo === null) {
      continue
    }
    m.set(keyOf(ch.rowNo, ch.colNo), ch)
  }
  return m
})

/** 选中的占用格（含它属于哪个落位、当前生效类型），给浮层里的两个逐格动作面板用。 */
const selectedCellInfo = computed(() => {
  const c = selectedCell.value
  if (!c) {
    return null
  }
  const key = keyOf(c.row, c.col)
  const owner = placementCells.value.get(key)
  const cover = overlayValues.value.get(key)
  if (!owner || !cover) {
    return null
  }
  const cell = (owner.cells ?? []).find((x) => x.rowNo === c.row && x.colNo === c.col)
  return {
    row: c.row,
    col: c.col,
    mapBuildingId: owner.mapBuildingId,
    /** §13.3：落位视图自带的建筑名（可能为 null：后端若还没带出来就退回 ID） */
    buildingName: owner.buildingName ?? '',
    status: owner.status,
    cellType: cover.cellType,
    passable: cover.passable,
    moveCost: cover.moveCost,
    isEntrance: cell?.isEntrance === 1,
    /** 已经是废墟 → 「变成废墟」没有意义（禁用并说明） */
    isRuins: cover.cellType === 'RUINS'
  }
})

const selectedPlacement = computed(() => {
  const id = selectedId.value
  if (!id) {
    return null
  }
  return (props.placements ?? []).find((p) => p.mapBuildingId === id) ?? null
})

const blockedDestroyReason = computed(() => props.selectionBlocked?.destroy ?? '')
const blockedRemoveReason = computed(() => props.selectionBlocked?.remove ?? '')

function statusStyle(status: string): Record<string, string> {
  const color = dict.color('MAP_BUILDING_STATUS', status)
  return color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
}

function entranceCountOf(p: MapBuildingDetailView): number {
  return (p.cells ?? []).filter((c) => c.isEntrance === 1).length
}

/** 摆放预览：包围盒越界（40004）或压到完好落位（40905）都要能看出来。 */
const placePreview = computed(() => {
  const shape = props.placeShape
  const h = hover.value
  if (!shape || !h || (shape.cells ?? []).length === 0) {
    return null
  }
  let boxRows = 0
  let boxCols = 0
  const abs: string[] = []
  for (const cell of shape.cells) {
    boxRows = Math.max(boxRows, cell.rowNo + 1)
    boxCols = Math.max(boxCols, cell.colNo + 1)
    abs.push(keyOf(h.row + cell.rowNo, h.col + cell.colNo))
  }
  const outOfBounds = h.row + boxRows > rows.value || h.col + boxCols > cols.value
  const overlap = abs.some((k) => intactCells.value.has(k))
  return {
    originRow: h.row,
    originCol: h.col,
    boxRows,
    boxCols,
    abs,
    outOfBounds,
    overlap,
    ok: !outOfBounds && !overlap
  }
})

const hoverInfo = computed(() => {
  const h = hover.value
  if (!h) {
    return null
  }
  const key = keyOf(h.row, h.col)
  const mapv = valuesAt(h.row, h.col)
  const cover = overlayValues.value.get(key)
  return {
    row: h.row,
    col: h.col,
    // 通行性 / 消耗 / 类型都显示**生效值**（与画布上画的叉、消耗、覆盖色一致）
    cur: cover
      ? { ...mapv, cellType: cover.cellType, passable: cover.passable, moveCost: cover.moveCost }
      : mapv,
    /** 底色格类型：被覆盖且与生效类型不同时，浮层里单独说明一句 */
    mapCellType: mapv.cellType,
    covered: cover !== undefined,
    /** 被生效落位占用 = 普通笔刷改不了（只能逐格变废墟 / 恢复原状） */
    occupied: cover !== undefined,
    changed: pendingCells.value.has(key),
    placement: placementCells.value.get(key) ?? null,
    /** （批次 74 / D94）这一格站着谁（ON_MAP 角色标记；没有则 null）。 */
    character: characterCells.value.get(key) ?? null
  }
})

const hoverInfoStyle = computed<Record<string, string>>(() => {
  const h = hover.value
  if (!h) {
    // 必须显式断言：直接写 `return {}` 时 TS 会把它推成 `{ left?: undefined; top?: undefined }`，
    // 联合上另一支后不满足 `Record<string, string>`（vue-tsc 实测报 TS2769）。
    return {} as Record<string, string>
  }
  const size = cellSize.value
  // §13.3 之后浮层多了「建筑名 + 说明」两行，底部留出的余量跟着放大一点
  const left = Math.min((h.col + 1) * size - scrollLeft.value + 8, Math.max(4, viewW.value - 280))
  const top = Math.min((h.row + 1) * size - scrollTop.value + 8, Math.max(4, viewH.value - 210))
  return { left: `${Math.max(4, left)}px`, top: `${Math.max(4, top)}px` }
})

// ---------- 逐格操作浮层（§13.5）：跟着选中的格走 + 贴边自动翻侧 ----------

const cellPanelRef = ref<HTMLDivElement | null>(null)
/** 浮层实测尺寸（先按估值定位，量到真值后再纠正一次，避免被裁掉）。 */
const cellPanelSize = ref({ w: 300, h: 168 })

async function measureCellPanel(): Promise<void> {
  await nextTick()
  const el = cellPanelRef.value
  if (!el) {
    return
  }
  const w = el.offsetWidth
  const h = el.offsetHeight
  if (w !== cellPanelSize.value.w || h !== cellPanelSize.value.h) {
    cellPanelSize.value = { w, h }
  }
}

/**
 * 浮层位置：以「格在可视区里的位置」为锚。
 * - 默认贴在格的右侧、与格顶对齐；
 * - 右侧放不下就翻到左侧，上方/下方放不下就翻到另一侧；
 * - 最后再夹进可视区（画布滚动、格子缩放后依然跟着走，且不会被裁掉）。
 */
const cellPanelStyle = computed<Record<string, string>>(() => {
  const c = selectedCell.value
  const vp = viewportRef.value
  if (!c) {
    return {} as Record<string, string>
  }
  const size = cellSize.value
  const vieww = viewW.value || vp?.clientWidth || 0
  const viewh = viewH.value || vp?.clientHeight || 0
  const pw = cellPanelSize.value.w
  const ph = cellPanelSize.value.h
  const gap = 10
  const cellLeft = c.col * size - scrollLeft.value
  const cellTop = c.row * size - scrollTop.value
  let left = cellLeft + size + gap
  if (left + pw > vieww) {
    left = cellLeft - gap - pw
  }
  left = Math.max(4, Math.min(left, Math.max(4, vieww - pw - 4)))
  let top = cellTop
  if (top + ph > viewh) {
    top = cellTop + size - ph
  }
  top = Math.max(4, Math.min(top, Math.max(4, viewh - ph - 4)))
  return { left: `${Math.round(left)}px`, top: `${Math.round(top)}px` }
})

// 浮层出现 / 内容变化（例如逐格操作后建筑名回来、出入口与否变了）时量一次尺寸。
// 只量尺寸，不量位置：位置由 cellPanelStyle 按「格的位置 + 滚动 + 缩放」算，滚动时不强制重排。
watch(selectedCellInfo, () => {
  void measureCellPanel()
})

const canvasCursor = computed(() => {
  if (tool.value === 'select' || tool.value === 'npc') {
    return 'pointer'
  }
  // 普通笔刷不许改被建筑占用的格子 → 光标直接给禁止反馈（悬停浮层另有文字说明）
  const paintTool = tool.value === 'brush' || tool.value === 'erase' || tool.value === 'rect'
  const h = hover.value
  if (paintTool && h && isOccupied(h.row, h.col)) {
    return 'not-allowed'
  }
  return 'crosshair'
})

// ---------- 编辑 ----------

function paintMany(list: Array<{ row: number; col: number }>, mode: 'brush' | 'erase'): void {
  if (list.length === 0) {
    return
  }
  const next = new Map(pendingRaw.value)
  let wrote = false
  for (const pos of list) {
    if (pos.row < 0 || pos.col < 0 || pos.row >= rows.value || pos.col >= cols.value) {
      continue
    }
    // 被生效落位（完好 / 已摧毁）占用的格子：**普通笔刷 / 擦除 / 矩形一律不写**
    // ——后端对这种格子整批 40908，只能逐格走 ruin / restore（§12.3）
    if (isOccupied(pos.row, pos.col)) {
      continue
    }
    const key = keyOf(pos.row, pos.col)
    const cur = valuesAt(pos.row, pos.col)
    if (mode === 'erase') {
      // 口径：擦除只恢复默认的「类型 / 通行 / 消耗」，说明列不动（不丢已有文本）。
      // ：默认格的消耗也按基础数据带入（GRASS 的配置值；读不到 = 1）。
      next.set(key, {
        ...cur,
        cellType: DEFAULT_CELL_TYPE,
        passable: DEFAULT_PASSABLE,
        moveCost: autoMoveCost(DEFAULT_CELL_TYPE)
      })
    } else {
      // （§62.1 第 4 条）：落笔的消耗 = 该类型的格类型体力（自动带入，不再手工填）
      next.set(key, {
        ...cur,
        cellType: brush.cellType,
        passable: brush.passable,
        moveCost: autoMoveCost(brush.cellType)
      })
    }
    wrote = true
  }
  if (!wrote) {
    return
  }
  pendingRaw.value = next
}

/** 拖动时补齐两点之间的格子（否则鼠标跳格会画成虚线）。 */
function lineCells(a: { row: number; col: number }, b: { row: number; col: number }): Array<{ row: number; col: number }> {
  const steps = Math.max(Math.abs(b.row - a.row), Math.abs(b.col - a.col))
  const out: Array<{ row: number; col: number }> = []
  for (let i = 0; i <= steps; i++) {
    const t = steps === 0 ? 0 : i / steps
    out.push({ row: Math.round(a.row + (b.row - a.row) * t), col: Math.round(a.col + (b.col - a.col) * t) })
  }
  return out
}

function rectCells(a: { row: number; col: number }, b: { row: number; col: number }): Array<{ row: number; col: number }> {
  const out: Array<{ row: number; col: number }> = []
  const r0 = Math.min(a.row, b.row)
  const r1 = Math.max(a.row, b.row)
  const c0 = Math.min(a.col, b.col)
  const c1 = Math.max(a.col, b.col)
  for (let r = r0; r <= r1; r++) {
    for (let c = c0; c <= c1; c++) {
      out.push({ row: r, col: c })
    }
  }
  return out
}

function clearPending(): void {
  pendingRaw.value = new Map()
}

/**
 * 给父层「表格视图」用的按字段微调入口：**同一个待保存集合**，所以 diff / 保存口径完全一致
 * （包括格子说明 effectDesc —— 画布的笔刷不画说明，但表格能填）。
 */
function paintCell(
  rowNo: number,
  colNo: number,
  patch: { cellType?: string; passable?: number; moveCost?: number; effectDesc?: string }
): void {
  if (rowNo < 0 || colNo < 0 || rowNo >= rows.value || colNo >= cols.value) {
    return
  }
  // 最后一道闸：被建筑占用的格子连「按字段微调」也不许进待保存集合（父层还会先拦一次）
  if (isOccupied(rowNo, colNo)) {
    return
  }
  const key = keyOf(rowNo, colNo)
  const cur = valuesAt(rowNo, colNo)
  const next = new Map(pendingRaw.value)
  const nextCellType = patch.cellType ?? cur.cellType
  // （§62.1 第 4 条）：**表格里改类型**时，消耗按该类型的格类型体力自动带入；
  // 类型没变就不动 moveCost（避免把历史图里显式设置过的消耗悄悄改掉）。
  const typeChanged = patch.cellType !== undefined && patch.cellType !== cur.cellType
  const nextMoveCost =
    patch.moveCost !== undefined
      ? patch.moveCost
      : typeChanged
        ? autoMoveCost(nextCellType)
        : cur.moveCost
  next.set(key, {
    cellType: nextCellType,
    passable: patch.passable ?? cur.passable,
    moveCost: nextMoveCost,
    effectDesc: patch.effectDesc ?? cur.effectDesc
  })
  pendingRaw.value = next
}

function setTool(next: Tool): void {
  tool.value = next
}

function selectPlacement(id: string | null): void {
  selectedId.value = id
  if (!id) {
    // 「取消选中」要连占用格的选中一起清掉，否则下面的逐格动作面板会指向看不见的目标
    selectedCell.value = null
  }
  emit('select', id)
  scheduleDraw()
}

function selectAt(rowNo: number, colNo: number): void {
  const owner = placementCells.value.get(keyOf(rowNo, colNo))
  // 自由格：只切落位选中，占用格的选中在 onMouseDown 里处理（它要连带给出两个逐格动作）
  selectedCell.value = null
  selectPlacement(owner ? owner.mapBuildingId : null)
}

/** 选中落位的操作：写成函数而不是模板内联，避免在事件回调里对可空值做窄化。 */
function destroySelected(): void {
  const id = selectedId.value
  if (id) {
    emit('destroy', id)
  }
}

function removeSelected(): void {
  const id = selectedId.value
  if (id) {
    emit('remove', id)
  }
}

/** 整栋复原（只对「已摧毁」落位出现；模板里写成函数，别在事件回调里做可空窄化）。 */
function restoreAllSelected(): void {
  const id = selectedId.value
  if (id) {
    emit('restoreAll', id)
  }
}

/** 逐格变废墟（占用格专用；模板里写成函数，别在事件回调里做可空窄化）。 */
function ruinSelected(): void {
  const info = selectedCellInfo.value
  if (info && !info.isRuins) {
    emit('ruin', { mapBuildingId: info.mapBuildingId, rowNo: info.row, colNo: info.col })
  }
}

/** 逐格恢复原状（占用格专用）。 */
function restoreSelected(): void {
  const info = selectedCellInfo.value
  if (info) {
    emit('restore', { mapBuildingId: info.mapBuildingId, rowNo: info.row, colNo: info.col })
  }
}

/**
 * 落位变化后，待保存集合里可能混进「刚被建筑占用」的格子（先画、后落位）：
 * 留着只会让整批保存吃 40908，所以就地移出并**明确告知**（不是静默丢改动）。
 */
function dropOccupiedPending(): void {
  if (pendingRaw.value.size === 0 || overlayValues.value.size === 0) {
    return
  }
  const next = new Map(pendingRaw.value)
  let dropped = 0
  for (const key of Array.from(next.keys())) {
    if (overlayValues.value.has(key)) {
      next.delete(key)
      dropped += 1
    }
  }
  if (dropped > 0) {
    pendingRaw.value = next
    localHint.value =
      `有 ${dropped} 个待保存改动落在建筑占用的格子上，已移出待保存集合：` +
      '这类格子只能逐格「变成废墟」或「恢复原状」（后端 40908）。'
  }
}

/** 占用格的选中：同时给出「整栋（摧毁/撤下）」与「这一格（变废墟/恢复原状）」两组动作。 */
function selectOccupiedCell(rowNo: number, colNo: number): void {
  const owner = placementCells.value.get(keyOf(rowNo, colNo))
  if (!owner) {
    return
  }
  selectedCell.value = { row: rowNo, col: colNo }
  if (selectedId.value !== owner.mapBuildingId) {
    selectPlacement(owner.mapBuildingId)
  } else {
    scheduleDraw()
  }
  localHint.value =
    `这一格 (${rowNo}, ${colNo}) 被建筑占用：普通笔刷 / 擦除 / 矩形填充都改不了它，` +
    '只能逐格「变成废墟」或「恢复原状」（后端 40908）。'
}

/** 摆放前的前端预校验：越界 / 重叠都不发请求，直接给可读提示（后端还会 40004 / 40905 兜底）。 */
function placeAt(rowNo: number, colNo: number): void {
  const shape = props.placeShape
  if (!shape) {
    localHint.value = '还没有选择要摆放的建筑：先在上方「选建筑 → 点画布定左上角」下拉里选一栋我名下的建筑。'
    return
  }
  const probe = hoverPreviewAt(rowNo, colNo)
  if (!probe) {
    localHint.value = '这个建筑没有形状格子，无法落位。'
    return
  }
  if (probe.outOfBounds) {
    localHint.value =
      `落位越界：形状 ${probe.boxRows}×${probe.boxCols}，左上角 (${rowNo}, ${colNo}) 放不进 ${rows.value}×${cols.value} 的地图（后端会返回 40004）。`
    return
  }
  if (probe.overlap) {
    localHint.value = `落位与已有「完好」落位重叠（后端会返回 40905）——撤下或摧毁那栋后才能同位置再摆。`
    return
  }
  localHint.value = ''
  emit('place', { buildingId: shape.buildingId, originRow: rowNo, originCol: colNo })
}

function hoverPreviewAt(rowNo: number, colNo: number) {
  const shape = props.placeShape
  if (!shape || (shape.cells ?? []).length === 0) {
    return null
  }
  let boxRows = 0
  let boxCols = 0
  const abs: string[] = []
  for (const cell of shape.cells) {
    boxRows = Math.max(boxRows, cell.rowNo + 1)
    boxCols = Math.max(boxCols, cell.colNo + 1)
    abs.push(keyOf(rowNo + cell.rowNo, colNo + cell.colNo))
  }
  const outOfBounds = rowNo + boxRows > rows.value || colNo + boxCols > cols.value
  const overlap = abs.some((k) => intactCells.value.has(k))
  return { boxRows, boxCols, abs, outOfBounds, overlap }
}

// ---------- 鼠标 ----------

/** 事件坐标 → 格子。用 rect 反算，所以滚动偏移自动算进去了。 */
function cellFromEvent(ev: MouseEvent): { row: number; col: number } | null {
  const canvas = canvasRef.value
  if (!canvas) {
    return null
  }
  const rect = canvas.getBoundingClientRect()
  const size = cellSize.value
  if (size <= 0) {
    return null
  }
  const col = Math.floor((ev.clientX - rect.left) / size)
  const row = Math.floor((ev.clientY - rect.top) / size)
  if (row < 0 || col < 0 || row >= rows.value || col >= cols.value) {
    return null
  }
  return { row, col }
}

function onMouseDown(ev: MouseEvent): void {
  if (ev.button !== 0) {
    return
  }
  const pos = cellFromEvent(ev)
  if (!pos) {
    return
  }
  hover.value = pos
  localHint.value = ''

  // 「摆放建筑」先走它自己的预校验：点在**被占用的格子**上是合法试探，
  // 必须照旧给出「越界 40004 / 与完好落位重叠 40905」的提示（别被下面的占用格分支抢走）。
  if (tool.value === 'place') {
    placeAt(pos.row, pos.col)
    scheduleDraw()
    return
  }

  // （批次 74 / D94）「放 NPC」：选了角色后点一格 = 放置 / 移动（判定全在服务端）；
  // 没选角色给可读提示。点被建筑占用的格也是合法试探——后端会给 40909 / 40911。
  if (tool.value === 'npc') {
    emit('npcCell', { rowNo: pos.row, colNo: pos.col })
    scheduleDraw()
    return
  }

  // 被生效落位占用的格子：**任何工具下都不写地图格**（后端整批 40908）。
  // 顺手把它选中——下面会给出「变成废墟 / 恢复原状」两个逐格动作，点了不是没反应。
  if (isOccupied(pos.row, pos.col)) {
    selectOccupiedCell(pos.row, pos.col)
    return
  }
  if (selectedCell.value) {
    selectedCell.value = null
  }

  if (tool.value === 'select') {
    selectAt(pos.row, pos.col)
    return
  }
  if (tool.value === 'rect') {
    dragging.value = true
    rectAnchor.value = pos
    rectEnd.value = pos
    scheduleDraw()
    return
  }
  dragging.value = true
  lastPaint.value = pos
  paintMany([pos], tool.value === 'erase' ? 'erase' : 'brush')
  scheduleDraw()
}

function onMouseMove(ev: MouseEvent): void {
  const pos = cellFromEvent(ev)
  if (!pos) {
    if (hover.value) {
      hover.value = null
      scheduleDraw()
    }
    return
  }
  const moved = !hover.value || hover.value.row !== pos.row || hover.value.col !== pos.col
  if (moved) {
    hover.value = pos
    scheduleDraw()
  }
  if (!dragging.value) {
    return
  }
  if (tool.value === 'rect') {
    if (!rectEnd.value || rectEnd.value.row !== pos.row || rectEnd.value.col !== pos.col) {
      rectEnd.value = pos
      scheduleDraw()
    }
    return
  }
  if (tool.value === 'brush' || tool.value === 'erase') {
    const from = lastPaint.value ?? pos
    lastPaint.value = pos
    paintMany(lineCells(from, pos), tool.value === 'erase' ? 'erase' : 'brush')
    scheduleDraw()
  }
}

function onMouseLeave(): void {
  if (hover.value) {
    hover.value = null
    scheduleDraw()
  }
}

/** 松开鼠标在 window 上收口：拖到画布外再松手也能正确结束。 */
function onWindowMouseUp(): void {
  if (tool.value === 'rect' && dragging.value && rectAnchor.value && rectEnd.value) {
    paintMany(rectCells(rectAnchor.value, rectEnd.value), 'brush')
  }
  dragging.value = false
  lastPaint.value = null
  rectAnchor.value = null
  rectEnd.value = null
  scheduleDraw()
}

function onScroll(): void {
  const vp = viewportRef.value
  if (!vp) {
    return
  }
  scrollLeft.value = vp.scrollLeft
  scrollTop.value = vp.scrollTop
  scheduleDraw()
}

// ---------- 绘制 ----------

let rafId = 0
let appliedCssW = -1
let appliedCssH = -1
let prevWinX = 0
let prevWinY = 0
let prevWinR = 0
let prevWinB = 0
let hasPrevWin = false

function scheduleDraw(): void {
  if (rafId !== 0) {
    return
  }
  rafId = requestAnimationFrame(() => {
    rafId = 0
    draw()
  })
}

/** 后备存储倍率：默认跟 dpr，但超大画布按像素预算降倍（不至于把内存打爆）。 */
function backingScale(cssW: number, cssH: number): number {
  const dpr = window.devicePixelRatio || 1
  const area = cssW * cssH
  if (area <= 0) {
    return dpr
  }
  const cap = Math.sqrt(MAX_BACKING_PIXELS / area)
  return Math.max(1, Math.min(dpr, cap))
}

function draw(): void {
  const canvas = canvasRef.value
  const vp = viewportRef.value
  if (!canvas || !vp) {
    return
  }
  const rowCount = rows.value
  const colCount = cols.value
  if (rowCount <= 0 || colCount <= 0) {
    return
  }
  const size = cellSize.value
  const cssW = colCount * size
  const cssH = rowCount * size
  const clientW = vp.clientWidth
  const clientH = vp.clientHeight
  viewW.value = clientW
  viewH.value = clientH
  if (clientW <= 0 || clientH <= 0) {
    // 视图被 v-show 隐藏时不画（clientWidth 为 0），切回来由 ResizeObserver 触发重绘
    return
  }

  const scale = backingScale(cssW, cssH)
  const attrW = Math.round(cssW * scale)
  const attrH = Math.round(cssH * scale)
  const resized = canvas.width !== attrW || canvas.height !== attrH
  if (resized) {
    canvas.width = attrW
    canvas.height = attrH
  }
  if (appliedCssW !== cssW) {
    canvas.style.width = `${cssW}px`
    appliedCssW = cssW
  }
  if (appliedCssH !== cssH) {
    canvas.style.height = `${cssH}px`
    appliedCssH = cssH
  }

  const ctx = canvas.getContext('2d')
  if (!ctx) {
    return
  }
  // 内部像素 = CSS × scale：画的时候仍按 CSS 像素写坐标
  ctx.setTransform(scale, 0, 0, scale, 0, 0)

  const sl = vp.scrollLeft
  const st = vp.scrollTop
  scrollLeft.value = sl
  scrollTop.value = st

  // 只画可视窗口，外扩半屏（滚动时不至于先露白，又不至于在 4 万格图上做无用功）
  const marginX = clientW * 0.5
  const marginY = clientH * 0.5
  const winX = Math.max(0, sl - marginX)
  const winY = Math.max(0, st - marginY)
  const winR = Math.min(cssW, sl + clientW + marginX)
  const winB = Math.min(cssH, st + clientH + marginY)
  const winW = Math.max(0, winR - winX)
  const winH = Math.max(0, winB - winY)
  if (winW <= 0 || winH <= 0) {
    return
  }
  if (resized || !hasPrevWin) {
    ctx.clearRect(winX, winY, winW, winH)
  } else {
    const cx = Math.min(prevWinX, winX)
    const cy = Math.min(prevWinY, winY)
    ctx.clearRect(cx, cy, Math.max(prevWinR, winR) - cx, Math.max(prevWinB, winB) - cy)
  }
  prevWinX = winX
  prevWinY = winY
  prevWinR = winR
  prevWinB = winB
  hasPrevWin = true

  const c0 = Math.max(0, Math.floor(winX / size))
  const c1 = Math.min(colCount, Math.ceil((winX + winW) / size))
  const r0 = Math.max(0, Math.floor(winY / size))
  const r1 = Math.min(rowCount, Math.ceil((winY + winH) / size))

  /**
   * 按**格类型**分桶（不是按颜色）：批次 134 / D158 起一格要先铺字典色再叠类型图片，
   * 两者都以「码值」为键，所以直接按码值分组，一次循环里既攒颜色也攒图片。
   *
   * 图片是否真的画，取决于下面 `useTypeImages` 的两道性能闸（见常量注释）；
   * 不管画不画图，**字典色底座一定会先铺满**——所以关掉图片只会让画面「素」，
   * 不会出现空洞 / 白格 / 碎图。
   */
  const typeGroups = new Map<string, { color: string; cells: Array<[number, number]> }>()
  const blocked: Array<[number, number]> = []
  const costs: Array<[number, number, number]> = []
  const changed: Array<[number, number]> = []
  const pending = pendingRaw.value
  const base = baseByKey.value
  const diff = pendingCells.value
  /**
   * 每帧的类型缓存：4 万格时 `dict.color` 的线性查找、`cellImages.imageFor` 的 Map 查询
   * 不该按格重复做。值 = 该类型的字典色（图片另外查，因为图片会随加载进度变化）。
   */
  const colorCache = new Map<string, string>()
  /**
   * 这一帧画不画类型图片。两道闸：
   * 1. 格宽 < {@link MIN_IMAGE_CELL_SIZE}：纹理缩到 8px 以下已经糊成噪点，纯色反而更易读，
   *    也没必要为看不见的细节付 4 万次 `drawImage`；
   * 2. 可见格数 > {@link MAX_IMAGE_CELLS}：这是「一屏塞满小格」的极端档，逐格 `drawImage`
   *    会明显拖慢滚动重绘（实测比纯色慢一个量级），而这时图片本来也看不清 → 退回纯色。
   *
   * 阈值是按「1080p 上一屏」定的：8px 格 × 1920×960 ≈ 2.8 万格，取 2 万作上限，
   * 再大的图就只在放大后才贴图（用户放大 → 格宽变大 + 可见格数变少，两道闸自然放行）。
   */
  const useTypeImages =
    size >= MIN_IMAGE_CELL_SIZE && (c1 - c0) * (r1 - r0) <= MAX_IMAGE_CELLS

  for (let r = r0; r < r1; r++) {
    for (let c = c0; c < c1; c++) {
      const key = keyOf(r, c)
      const cur = pending.get(key) ?? base.get(key)
      // 生效值（跨表决策 29 + §13.4）：有「完好 / 已摧毁」覆盖就用落位物化格的值，
      // 否则用地图底色格；已撤下 = 让位，不算覆盖（它只在开关打开时画虚线轮廓）。
      // **类型也走生效值**——这是真缺陷修复：逐格变废墟 / 恢复原状要立刻在画面上生效，
      // 而不是"整栋是什么状态就整栋画什么"。
      const cover = overlayValues.value.get(key)
      const cellType = cover ? cover.cellType : (cur?.cellType ?? DEFAULT_CELL_TYPE)
      const passable = cover ? cover.passable : (cur?.passable ?? DEFAULT_PASSABLE)
      const moveCost = cover ? cover.moveCost : (cur?.moveCost ?? DEFAULT_MOVE_COST)
      const x = c * size
      const y = r * size
      let color = colorCache.get(cellType)
      if (color === undefined) {
        color = dict.color('MAP_CELL_TYPE', cellType) ?? FALLBACK_COLOR
        colorCache.set(cellType, color)
      }
      let group = typeGroups.get(cellType)
      if (!group) {
        group = { color, cells: [] }
        typeGroups.set(cellType, group)
      }
      group.cells.push([x, y])
      if (passable === 0) {
        blocked.push([x, y])
      }
      if (size >= 20) {
        costs.push([x, y, moveCost])
      }
      if (diff.has(key)) {
        changed.push([x, y])
      }
    }
  }

  // 1) 底色：**图片优先、字典色兜底**（批次 134 / D158）
  //    - 同一类型的格子先整片铺字典色（一次 fillStyle 切换、一段 fillRect 循环）；
  //    - 图片可用且过得了性能闸，再逐格 drawImage 盖上去。
  //    顺序保证「图片没加载完 / 该码值没图 / 加载失败」时下面是真实的地形色，
  //    不会出现白格或空洞；图片若是半透明（草地的边缘羽化），字典色正好透出来当底色。
  for (const [cellType, group] of typeGroups) {
    ctx.fillStyle = group.color
    for (const [x, y] of group.cells) {
      ctx.fillRect(x, y, size, size)
    }
    if (!useTypeImages) {
      continue
    }
    const image = cellImages.imageFor(cellType)
    if (!image) {
      continue
    }
    // 铺满整格：图片按格宽等比拉伸（素材是正方形，格子也是正方形，不会变形）
    for (const [x, y] of group.cells) {
      ctx.drawImage(image, x, y, size, size)
    }
  }

  // 2) 网格线：cellSize ≥ 8 才有意义
  if (size >= 8) {
    ctx.strokeStyle = 'rgba(0,0,0,0.14)'
    ctx.lineWidth = 1
    ctx.beginPath()
    for (let c = c0; c <= c1; c++) {
      const x = c * size + 0.5
      ctx.moveTo(x, winY)
      ctx.lineTo(x, Math.min(winY + winH, cssH))
    }
    for (let r = r0; r <= r1; r++) {
      const y = r * size + 0.5
      ctx.moveTo(winX, y)
      ctx.lineTo(Math.min(winX + winW, cssW), y)
    }
    ctx.stroke()
  }

  // 3) 落位覆盖层
  drawPlacements(ctx, size)

  // 4) **生效格**的通行性 / 消耗标记必须画在覆盖层之上：
  //    已摧毁的 RUINS 是实填，画在它下面的「不可通行叉」会被整片盖掉——用户验收缺陷 B
  //    （同一片废墟里 passable=0 / 1 看不出区别）。斜纹仍避开格心，不破坏定点取色。
  if (blocked.length > 0) {
    const inset = Math.max(1, size * 0.2)
    ctx.strokeStyle = 'rgba(30,30,30,0.75)'
    ctx.lineWidth = Math.max(1, Math.round(size / 10))
    ctx.beginPath()
    for (const [x, y] of blocked) {
      ctx.moveTo(x + inset, y + inset)
      ctx.lineTo(x + size - inset, y + size - inset)
      ctx.moveTo(x + size - inset, y + inset)
      ctx.lineTo(x + inset, y + size - inset)
    }
    ctx.stroke()
  }

  // 5) 单元格内的移动消耗：cellSize ≥ 20 才放得下；画在右下角，别糊住格心
  if (size >= 20 && costs.length > 0) {
    ctx.fillStyle = 'rgba(0,0,0,0.62)'
    ctx.font = `${Math.max(9, Math.min(12, Math.round(size / 2.4)))}px sans-serif`
    ctx.textAlign = 'right'
    ctx.textBaseline = 'bottom'
    for (const [x, y, cost] of costs) {
      ctx.fillText(String(cost), x + size - 2, y + size - 1)
    }
  }

  // 6) 待保存改动：红框（与「已保存」一眼区分）
  if (changed.length > 0) {
    ctx.strokeStyle = PENDING_COLOR
    ctx.lineWidth = 2
    ctx.beginPath()
    for (const [x, y] of changed) {
      ctx.rect(x + 1, y + 1, Math.max(1, size - 2), Math.max(1, size - 2))
    }
    ctx.stroke()
  }

  // 7) 选中的落位
  drawSelection(ctx, size)

  // 7.5) 选中的「被占用格」：警示色描边，与下面两个逐格动作面板一一对应
  if (selectedCell.value) {
    ctx.strokeStyle = '#f59e0b'
    ctx.lineWidth = 3
    ctx.strokeRect(
      selectedCell.value.col * size + 1.5,
      selectedCell.value.row * size + 1.5,
      Math.max(1, size - 3),
      Math.max(1, size - 3)
    )
  }

  // 7.6)（批次 74 / D94）图上角色标记 ◆：画在格子中央，白填深边（与出入口 ▲ 同一套高对比画法）；
  // 「放 NPC」工具下悬停的格再给一圈青色预览描边，让人看清这一下会落到哪格。
  drawCharacterMarks(ctx, size)

  // 8) 矩形填充预览：**按格画**，被建筑占用的格子不填（预览与实际写入口径一致）
  if (tool.value === 'rect' && dragging.value && rectAnchor.value && rectEnd.value) {
    const a = rectAnchor.value
    const b = rectEnd.value
    const x = Math.min(a.col, b.col) * size
    const y = Math.min(a.row, b.row) * size
    const w = (Math.abs(a.col - b.col) + 1) * size
    const h = (Math.abs(a.row - b.row) + 1) * size
    ctx.fillStyle = 'rgba(64,158,255,0.22)'
    for (const cell of rectCells(a, b)) {
      if (isOccupied(cell.row, cell.col)) {
        continue
      }
      ctx.fillRect(cell.col * size, cell.row * size, size, size)
    }
    ctx.strokeStyle = HOVER_COLOR
    ctx.lineWidth = 2
    ctx.setLineDash([4, 3])
    ctx.strokeRect(x + 1, y + 1, Math.max(1, w - 2), Math.max(1, h - 2))
    ctx.setLineDash([])
  }

  // 9) 摆放建筑预览
  if (tool.value === 'place' && placePreview.value) {
    const pv = placePreview.value
    const okColor = 'rgba(22,163,74,0.30)'
    const badColor = 'rgba(220,38,38,0.34)'
    ctx.fillStyle = pv.ok ? okColor : badColor
    for (const k of pv.abs) {
      const parts = k.split(':')
      const r = Number(parts[0])
      const c = Number(parts[1])
      ctx.fillRect(c * size, r * size, size, size)
    }
    ctx.strokeStyle = pv.ok ? '#16a34a' : '#dc2626'
    ctx.lineWidth = 2
    ctx.setLineDash([6, 3])
    ctx.strokeRect(pv.originCol * size + 1, pv.originRow * size + 1, Math.max(1, pv.boxCols * size - 2), Math.max(1, pv.boxRows * size - 2))
    ctx.setLineDash([])
  }

  // 10) 悬停高亮：只描边（不动格心像素）
  if (hover.value) {
    ctx.strokeStyle = HOVER_COLOR
    ctx.lineWidth = 2
    ctx.strokeRect(hover.value.col * size + 1, hover.value.row * size + 1, Math.max(1, size - 2), Math.max(1, size - 2))
  }
}

/**
 * 落位覆盖层（§13.4 的口径）：
 * - **每一格按它自己的生效 `cellType` 渲染**（底色的填充已经在主循环里按生效值画好了），
 *   所以「逐格变废墟 / 恢复原状」会**立刻**在画面上生效——某格是 `RUINS` 就加废墟斜纹，
 *   恢复后斜纹消失、回到该格自己的颜色；
 * - **整栋状态只决定外框与整体标记**：
 *   `INTACT` = 实线描边 + ▲（出入口）、半透明底（只压非废墟格，废墟格保持本色）；
 *   `DESTROYED` = 深色描边（"废墟基调"由各格自己的 RUINS 值呈现，不再整栋刷色）；
 *   `REMOVED` = 虚线轮廓、不填充（让位给地图底色）。
 * - ▲ 按**格**判、与落位状态**解耦**（ / 契约 §30.6）：只要该格 `isEntrance === 1`
 *   （且落位不是 `REMOVED`）就画——**不再排除 `RUINS`**：整栋摧毁后门口仍是「门的位置」，
 *   ▲ 继续画（白填 + 深色描边）；逐格恢复把 `is_entrance` 抄回来时它本来也该在。
 */
function drawPlacements(ctx: CanvasRenderingContext2D, size: number): void {
  for (const p of props.placements ?? []) {
    const cells = p.cells ?? []
    if (cells.length === 0) {
      continue
    }
    const own = new Set<string>()
    for (const cell of cells) {
      own.add(keyOf(cell.rowNo, cell.colNo))
    }
    const removed = p.status === 'REMOVED'

    // 1) 半透明底：完整落位的"整体标记"（只压非废墟格；废墟格保持 RUINS 本色，便于定点取色）
    if (p.status === 'INTACT') {
      ctx.fillStyle = 'rgba(15,23,42,0.20)'
      for (const cell of cells) {
        if (cell.cellType === 'RUINS') {
          continue
        }
        ctx.fillRect(cell.colNo * size, cell.rowNo * size, size, size)
      }
    }

    // 2) 逐格废墟斜纹：某格自己是 RUINS 就加（与整栋状态无关）；已撤下让位，不画
    if (!removed) {
      const ruins = cells.filter((cell) => cell.cellType === 'RUINS')
      if (ruins.length > 0) {
        ctx.strokeStyle = 'rgba(0,0,0,0.45)'
        ctx.lineWidth = Math.max(1, Math.round(size / 12))
        ctx.beginPath()
        for (const cell of ruins) {
          const x = cell.colNo * size
          const y = cell.rowNo * size
          // 两段 45° 斜纹贴角走，避开格心（定点取色不会被纹理污染）
          ctx.moveTo(x + 1, y + size * 0.55)
          ctx.lineTo(x + size * 0.45, y + 1)
          ctx.moveTo(x + size * 0.55, y + size - 1)
          ctx.lineTo(x + size - 1, y + size * 0.45)
        }
        ctx.stroke()
      }
    }

    // 3) 边界描边（只画不与同落位相邻的边）：整栋状态决定线型与颜色
    ctx.save()
    ctx.lineWidth = 2
    if (removed) {
      ctx.setLineDash([Math.max(3, size / 3), Math.max(3, size / 4)])
      ctx.strokeStyle = 'rgba(90,100,115,0.95)'
    } else if (p.status === 'DESTROYED') {
      ctx.strokeStyle = 'rgba(60,66,75,0.95)'
    } else {
      ctx.strokeStyle = 'rgba(31,45,61,0.95)'
    }
    ctx.beginPath()
    for (const cell of cells) {
      const x = cell.colNo * size
      const y = cell.rowNo * size
      if (!own.has(keyOf(cell.rowNo - 1, cell.colNo))) {
        ctx.moveTo(x, y + 0.5)
        ctx.lineTo(x + size, y + 0.5)
      }
      if (!own.has(keyOf(cell.rowNo + 1, cell.colNo))) {
        ctx.moveTo(x, y + size - 0.5)
        ctx.lineTo(x + size, y + size - 0.5)
      }
      if (!own.has(keyOf(cell.rowNo, cell.colNo - 1))) {
        ctx.moveTo(x + 0.5, y)
        ctx.lineTo(x + 0.5, y + size)
      }
      if (!own.has(keyOf(cell.rowNo, cell.colNo + 1))) {
        ctx.moveTo(x + size - 0.5, y)
        ctx.lineTo(x + size - 0.5, y + size)
      }
    }
    ctx.stroke()
    ctx.restore()

    // 4) 出入口 ▲：**按格判、与落位状态解耦**（ / 契约 §30.6）：
    //    只要这一格 isEntrance === 1 就画，**该格自己是 RUINS 也画**（整栋摧毁后门口仍要能看见）；
    //    画法 = 白色填充 + 深色描边：白色在 RUINS 灰 / 地面绿上都够醒目，
    //    描边取画布既有的深色系（与整栋边框 rgba(31,45,61) 同色），线宽随格子缩放但不小于 2px。
    //    已撤下只留虚线轮廓，不画 ▲（那栋已经让位了）。
    if (!removed) {
      const triLineWidth = Math.max(2, Math.round(size / 24))
      for (const cell of cells) {
        if (cell.isEntrance !== 1) {
          continue
        }
        const cx = cell.colNo * size + size / 2
        const cy = cell.rowNo * size + size / 2
        const rr = Math.max(1.5, size * 0.3)
        ctx.beginPath()
        ctx.moveTo(cx, cy - rr)
        ctx.lineTo(cx + rr, cy + rr * 0.85)
        ctx.lineTo(cx - rr, cy + rr * 0.85)
        ctx.closePath()
        ctx.fillStyle = '#ffffff'
        ctx.fill()
        ctx.lineWidth = triLineWidth
        ctx.strokeStyle = '#1f2d3d'
        ctx.stroke()
      }
    }
  }
}

function drawSelection(ctx: CanvasRenderingContext2D, size: number): void {
  const p = selectedPlacement.value
  if (!p) {
    return
  }
  const cells = p.cells ?? []
  if (cells.length === 0) {
    return
  }
  ctx.save()
  ctx.strokeStyle = SELECT_COLOR
  ctx.lineWidth = 3
  ctx.setLineDash([])
  for (const cell of cells) {
    ctx.strokeRect(cell.colNo * size + 1.5, cell.rowNo * size + 1.5, Math.max(1, size - 3), Math.max(1, size - 3))
  }
  ctx.restore()
}

/**
 * （批次 74 / D94）图上角色标记：`status = ON_MAP` 的角色画一个 ◆（白填 + 深色描边），
 * 只画可视窗口内的格子；格子 ≥ 20px 时在 ◆ 旁边写角色名首两字（避免整名糊住小图）。
 */
function drawCharacterMarks(ctx: CanvasRenderingContext2D, size: number): void {
  const marks = characterCells.value
  if (marks.size === 0) {
    return
  }
  const showName = size >= 20
  ctx.save()
  ctx.fillStyle = '#ffffff'
  ctx.strokeStyle = '#0f766e'
  ctx.lineWidth = Math.max(1.5, Math.round(size / 20))
  for (const [key, ch] of marks) {
    const parts = key.split(':')
    const r = Number(parts[0])
    const c = Number(parts[1])
    const cx = c * size + size / 2
    const cy = r * size + size / 2
    const rr = Math.max(2.5, size * 0.3)
    ctx.beginPath()
    ctx.moveTo(cx, cy - rr)
    ctx.lineTo(cx + rr, cy)
    ctx.lineTo(cx, cy + rr)
    ctx.lineTo(cx - rr, cy)
    ctx.closePath()
    ctx.fill()
    ctx.stroke()
    if (showName) {
      ctx.fillStyle = '#0f172a'
      ctx.font = `${Math.max(9, Math.min(12, Math.round(size / 2.8)))}px sans-serif`
      ctx.textAlign = 'left'
      ctx.textBaseline = 'top'
      ctx.fillText(ch.characterName.slice(0, 2), c * size + 2, r * size + 1)
      ctx.fillStyle = '#ffffff'
    }
  }
  ctx.restore()
}

// ---------- 生命周期 ----------

let ro: ResizeObserver | null = null

/** 视口可能是后来才出现的（地图数据到位前整块是 el-empty），所以拿到元素就挂尺寸监听。 */
function observeViewport(el: HTMLDivElement | null): void {
  if (!el || ro || typeof ResizeObserver === 'undefined') {
    return
  }
  ro = new ResizeObserver(() => {
    // 容器尺寸变了：自动模式下重算格子大小，然后重绘
    applyAutoCellSize()
    scheduleDraw()
  })
  ro.observe(el)
}

watch(pendingCells, (next) => {
  emit('update:pending', new Map(next))
})

watch(hasGrid, () => scheduleDraw())

// 地图尺寸变化：先守住画布上限，再（自动模式下）重新适配宽度
watch([rows, cols], () => {
  clampCellSizeToLimits()
  applyAutoCellSize()
  scheduleDraw()
})

watch(
  () => props.cells,
  () => {
    // 服务端值刷新（保存后重新拉取）＝本地待保存集合清零
    clearPending()
    scheduleDraw()
  }
)

watch(
  () => props.placements,
  () => {
    // 落位一变，「占用格」集合就变了：把待保存集合里刚被占用的格子移出（否则保存整批 40908）
    dropOccupiedPending()
    scheduleDraw()
  },
  { deep: true }
)
watch(pendingRaw, () => scheduleDraw())
watch(cellSize, () => scheduleDraw())
watch(
  () => props.characters,
  () => scheduleDraw(),
  { deep: true }
)
watch(tool, () => {
  localHint.value = ''
  scheduleDraw()
})
watch(selectedId, () => scheduleDraw())
watch(
  () => props.placeShape,
  () => {
    localHint.value = ''
    scheduleDraw()
  },
  { deep: true }
)
watch(
  () => dict.state.loaded,
  () => scheduleDraw()
)
/**
 * 批次 134 / D158：格类型图片是异步到的（每张到货 `revision` +1）。
 * 一到货就重画一帧——图片是「锦上添花」，晚一帧也照样是字典色，不会闪白。
 */
watch(
  () => cellImages.state.revision,
  () => scheduleDraw()
)
watch(
  viewportRef,
  (el) => {
    observeViewport(el)
    // 视口是量「可用宽度」的唯一依据：拿到它就立刻自动适配一次
    applyAutoCellSize()
    scheduleDraw()
  },
  { flush: 'post' }
)

onMounted(() => {
  void dict.load()
  // 批次 134 / D158：格类型图片（与字典同一个「进页面拉一次」的时机；失败静默降级为字典色）
  void cellImages.load()
  window.addEventListener('mouseup', onWindowMouseUp)
  observeViewport(viewportRef.value)
  // 首帧就用自动适配的值画（否则会先闪一下 12px 的占位值）
  applyAutoCellSize()
  scheduleDraw()
})

onBeforeUnmount(() => {
  window.removeEventListener('mouseup', onWindowMouseUp)
  if (ro) {
    ro.disconnect()
    ro = null
  }
  if (rafId !== 0) {
    cancelAnimationFrame(rafId)
    rafId = 0
  }
})

defineExpose({ clearPending, setTool, select: selectPlacement, paintCell })
</script>

<template>
  <div class="editor">
    <div class="toolbar">
      <el-radio-group v-model="tool" size="small">
        <el-radio-button value="brush">画笔</el-radio-button>
        <el-radio-button value="erase">擦除</el-radio-button>
        <el-radio-button value="rect">矩形填充</el-radio-button>
        <el-radio-button value="place">摆放建筑</el-radio-button>
        <el-radio-button value="npc">放 NPC</el-radio-button>
        <el-radio-button value="select">选择</el-radio-button>
      </el-radio-group>

      <template v-if="tool === 'brush' || tool === 'rect'">
        <el-select v-model="brush.cellType" size="small" class="w130" placeholder="格子类型" data-testid="map-brush-type">
          <el-option
            v-for="item in cellTypeItems"
            :key="item.itemCode"
            :label="item.itemLabel"
            :value="item.itemCode"
          />
        </el-select>
        <el-select v-model="brush.passable" size="small" class="w110">
          <el-option v-for="opt in passableOptions" :key="opt.value" :label="opt.label" :value="opt.value" />
        </el-select>
        <!--
          批次 61（契约 §62.1 第 4 条）：**消耗不再手工填**——按「基础数据维护 → 格类型体力」自动带入。
          这里只读展示落笔会写入的数值，让用户心里有数。
        -->
        <el-tag size="small" type="info" data-testid="map-brush-auto-cost">
          消耗 {{ brushAutoCost }}（按类型自动）
        </el-tag>
        <el-text size="small" type="info" data-testid="map-brush-cost-hint">
          笔刷：类型 / 通行 —— 消耗由「基础数据维护 → 格类型体力」按类型自动带入
        </el-text>
      </template>
      <el-text v-else-if="tool === 'erase'" size="small" type="info">
        擦除 = 恢复默认格（GRASS / 可通行 / 按基础数据带入的消耗）
      </el-text>
      <el-text v-else-if="tool === 'place'" size="small" :type="placeShape ? 'info' : 'warning'">
        {{
          placeShape
            ? `已载入「${placeShape.label}」（${placeShape.cells.length} 格）：点画布定左上角；绿框可放、红框 = 越界或压到完好落位`
            : '还没选建筑：先在上方「选建筑 → 点画布定左上角」下拉里选一栋我名下已启用的建筑'
        }}
      </el-text>
      <el-text v-else-if="tool === 'npc'" size="small" type="info" data-testid="map-npc-tool-hint">
        「放 NPC」：在上方下拉选一个我名下的 NPC，再点画布放位 / 移动；地图编辑期**不扣体力、不判建筑出入口**（只判越界 / 不可通行 / 同格占用 / 跨图唯一），判定全在服务端
      </el-text>
      <el-text v-else size="small" type="info">
        点落位格子选中：整栋给「摧毁 / 撤下」（已摧毁的还有「整体复原」），被建筑占用的那一格给「变成废墟 / 恢复原状」
      </el-text>

      <span class="spacer" />
      <span class="size-box">
        <el-text size="small" type="info">格子大小</el-text>
        <el-slider
          v-model="cellSize"
          :min="CELL_MIN"
          :max="sliderMax"
          :step="1"
          class="slider"
          @input="onCellSizeChange"
          @change="onCellSizeChange"
        />
        <el-text size="small" class="mono">{{ cellSize }}px</el-text>
        <el-button size="small" :type="autoFit ? 'primary' : 'default'" @click="resetAutoFit">适配宽度</el-button>
        <el-text v-if="!autoFit" size="small" type="info">（手动）</el-text>
      </span>
      <el-text v-if="sizeNote" size="small" type="warning" class="size-note">{{ sizeNote }}</el-text>
      <el-text v-else-if="sizeInfo" size="small" type="info" class="size-note">{{ sizeInfo }}</el-text>
    </div>

    <div class="legend">
      <span v-for="item in cellTypeItems" :key="item.itemCode" class="legend-item">
        <i class="swatch" :style="legendSwatchStyle(item.itemCode)" />
        {{ item.itemLabel }}
      </span>
      <span class="legend-item"><i class="swatch swatch-cross" />不可通行（叉）</span>
      <span class="legend-item"><i class="swatch swatch-pending" />未保存改动（红框）</span>
      <span class="legend-item"><i class="swatch swatch-intact" />落位描边（完好 / 已摧毁）</span>
      <span class="legend-item">
        <i class="swatch swatch-entrance" />▲ 出入口（完好 / 已摧毁都画：白填 + 深色描边）
      </span>
      <span class="legend-item">
        <i class="swatch" :style="{ backgroundColor: ruinColor }" />{{ ruinLabel }}（已摧毁）
      </span>
      <span class="legend-item"><i class="swatch swatch-removed" />已撤下（虚线轮廓）</span>
      <span class="legend-item"><i class="swatch swatch-locked" />被建筑占用（普通笔刷改不了）</span>
      <span class="legend-item">
        <i class="swatch" style="color: #0f766e">◆</i>图上角色（ON_MAP）
      </span>
      <el-text size="small" type="info" class="grid-size">
        {{ hasGrid ? `${cols} × ${rows} = ${cols * rows} 格` : '0 格' }}
      </el-text>
    </div>

    <el-empty v-if="!hasGrid" description="这张图没有格子（0 行 / 0 列），没有可编辑的画布" />
    <template v-else>
      <el-alert
        v-if="!hasCells"
        type="info"
        :closable="false"
        class="alert"
        title="还没有读到格子数据（可能未加载完成）：画布先按默认格显示，绘制后保存即可。"
      />

      <div class="canvas-wrap">
        <div ref="viewportRef" class="viewport" data-testid="map-editor-viewport" @scroll="onScroll">
          <canvas
            ref="canvasRef"
            class="canvas"
            data-testid="map-editor-canvas"
            :style="{ cursor: canvasCursor }"
            @mousedown.prevent="onMouseDown"
            @mousemove="onMouseMove"
            @mouseleave="onMouseLeave"
          />
        </div>

        <div v-if="hoverInfo" class="hover-info" :style="hoverInfoStyle">
          <div class="line">坐标 ({{ hoverInfo.row }}, {{ hoverInfo.col }})</div>
          <div class="line">
            类型：{{ dict.label('MAP_CELL_TYPE', hoverInfo.cur.cellType) }}
            <span class="mono">{{ hoverInfo.cur.cellType }}</span>
            <span v-if="hoverInfo.covered" class="mono">（落位覆盖的生效值）</span>
          </div>
          <div v-if="hoverInfo.covered && hoverInfo.mapCellType !== hoverInfo.cur.cellType" class="line">
            底色格：{{ dict.label('MAP_CELL_TYPE', hoverInfo.mapCellType) }}
            <span class="mono">{{ hoverInfo.mapCellType }}</span>
          </div>
          <div class="line">
            通行：{{ hoverInfo.cur.passable === 1 ? '可通行' : '不可通行' }} · 消耗：{{ hoverInfo.cur.moveCost }}
            <span v-if="hoverInfo.covered" class="mono">（通行/消耗取落位覆盖的生效值）</span>
          </div>
          <div v-if="hoverInfo.cur.effectDesc" class="line">说明：{{ hoverInfo.cur.effectDesc }}</div>
          <div v-if="hoverInfo.occupied" class="line locked">
            这一格被建筑占用：普通笔刷 / 擦除 / 矩形都改不了，只能逐格「变成废墟」或「恢复原状」（后端 40908）
          </div>
          <div v-if="hoverInfo.changed" class="line pending">待保存：这一格已改动（还没提交）</div>
          <div v-else class="line">已保存：与服务端一致</div>
          <div v-if="hoverInfo.character" class="line wrap">
            站着：{{ hoverInfo.character.characterName }}
          </div>
          <div v-if="hoverInfo.placement" class="line">
            落位 {{ hoverInfo.placement.mapBuildingId }} ·
            {{ dict.label('MAP_BUILDING_STATUS', hoverInfo.placement.status) }}
          </div>
          <!-- §13.3：落位视图自带建筑名与说明（建筑可被转让，前端按 buildingId 查不到） -->
          <div v-if="hoverInfo.placement && hoverInfo.placement.buildingName" class="line wrap">
            建筑：{{ hoverInfo.placement.buildingName }}
          </div>
          <div v-if="hoverInfo.placement && hoverInfo.placement.buildingDesc" class="line wrap muted">
            说明：{{ hoverInfo.placement.buildingDesc }}
          </div>
        </div>

        <!-- §13.5 逐格操作浮层：跟着选中的格走，贴边自动翻侧（替代原来跑到页面底部去点） -->
        <div v-if="selectedCellInfo" ref="cellPanelRef" class="cell-panel" :style="cellPanelStyle">
          <div class="cell-panel-head">
            <el-tag size="small" type="warning" effect="plain">只动这一格</el-tag>
            <span class="mono">({{ selectedCellInfo.row }}, {{ selectedCellInfo.col }})</span>
            <el-tag size="small" :style="statusStyle(selectedCellInfo.status)">
              {{ dict.label('MAP_BUILDING_STATUS', selectedCellInfo.status) }}
            </el-tag>
          </div>
          <div class="cell-panel-line">
            类型：{{ dict.label('MAP_CELL_TYPE', selectedCellInfo.cellType) }}
            <span class="mono">{{ selectedCellInfo.cellType }}</span>
          </div>
          <div class="cell-panel-line">
            通行：{{ selectedCellInfo.passable === 1 ? '可通行' : '不可通行' }} · 消耗 {{ selectedCellInfo.moveCost }}
            · 出入口：{{ selectedCellInfo.isEntrance ? '是' : '否' }}
          </div>
          <div v-if="selectedCellInfo.buildingName" class="cell-panel-line wrap">
            建筑：{{ selectedCellInfo.buildingName }}
          </div>
          <div class="cell-panel-actions">
            <el-tooltip :disabled="!selectedCellInfo.isRuins" content="这一格已经是废墟了">
              <span>
                <el-button
                  size="small"
                  type="warning"
                  :disabled="selectedCellInfo.isRuins"
                  @click="ruinSelected"
                >
                  变成废墟
                </el-button>
              </span>
            </el-tooltip>
            <el-button size="small" @click="restoreSelected">恢复原状</el-button>
            <el-button size="small" link @click="selectPlacement(null)">关闭</el-button>
          </div>
          <div class="cell-panel-note">只改这一格、不动整栋状态；整栋操作在下面那条</div>
        </div>
      </div>

      <el-alert v-if="localHint" :title="localHint" type="warning" :closable="false" class="alert" />

      <div v-if="selectedPlacement" class="selection-bar">
        <el-tag size="small" type="info" effect="plain">动整栋状态</el-tag>
        <el-text size="small">
          已选落位
          <span v-if="selectedPlacement.buildingName">{{ selectedPlacement.buildingName }}</span>
          <span class="mono">{{ selectedPlacement.mapBuildingId }}</span>
        </el-text>
        <el-tag size="small" :style="statusStyle(selectedPlacement.status)">
          {{ dict.label('MAP_BUILDING_STATUS', selectedPlacement.status) }}
        </el-tag>
        <el-text size="small" type="info">
          左上角 ({{ selectedPlacement.originRow }}, {{ selectedPlacement.originCol }}) ·
          物化 {{ selectedPlacement.cells.length }} 格 · 出入口 {{ entranceCountOf(selectedPlacement) }} 个
        </el-text>
        <el-tooltip :disabled="!blockedDestroyReason" :content="blockedDestroyReason">
          <span>
            <el-button
              size="small"
              type="danger"
              :disabled="blockedDestroyReason !== ''"
              @click="destroySelected"
            >
              摧毁
            </el-button>
          </span>
        </el-tooltip>
        <el-tooltip :disabled="!blockedRemoveReason" :content="blockedRemoveReason">
          <span>
            <el-button
              size="small"
              :disabled="blockedRemoveReason !== ''"
              @click="removeSelected"
            >
              撤下
            </el-button>
          </span>
        </el-tooltip>
        <el-tooltip v-if="selectedPlacement.status === 'DESTROYED'" :disabled="!restoringAll" content="正在整体复原，请稍候…">
          <span>
            <el-button
              size="small"
              type="success"
              :loading="restoringAll"
              :disabled="restoringAll"
              data-testid="map-canvas-restore-all"
              @click="restoreAllSelected"
            >
              整体复原
            </el-button>
          </span>
        </el-tooltip>
        <el-text v-if="blockedDestroyReason" size="small" type="danger">摧毁被挡住：{{ blockedDestroyReason }}</el-text>
        <el-text size="small" type="info">
          「摧毁 / 撤下」动的是整栋状态：摧毁 → 已摧毁（全格变废墟）；撤下 → 已撤下（让位、格子数据保留）。
          完好与已摧毁都能撤下，只有「已撤下」不能再撤
        </el-text>
        <el-text v-if="selectedPlacement.status === 'DESTROYED'" size="small" type="info">
          「整体复原」（批次 23 · D33）：一次事务把这栋全部物化格按建筑模板抄回、状态回「完好」，只对已摧毁的落位出现。
        </el-text>
        <el-text v-if="blockedRemoveReason" size="small" type="danger">撤下被挡住：{{ blockedRemoveReason }}</el-text>
        <el-button size="small" link @click="selectPlacement(null)">取消选中</el-button>
      </div>
    </template>
  </div>
</template>

<style scoped>
.editor {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.spacer {
  flex: 1 1 auto;
}
.size-box {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}
/* 说明占满一整行（.toolbar 是 flex-wrap），别把工具行挤变形 */
.size-note {
  flex-basis: 100%;
}
.slider {
  /* 12 个数量级的步进（4~128）要拖得准，给宽一点 */
  width: 180px;
}
.legend {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  font-size: 12px;
  color: var(--el-text-color-regular);
}
.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.swatch {
  display: inline-block;
  width: 14px;
  height: 14px;
  border: 1px solid var(--el-border-color);
  border-radius: 2px;
}
.swatch-cross {
  background: repeating-linear-gradient(45deg, #d0d3d9 0 3px, #6b7280 3px 4px);
}
.swatch-pending {
  background: #fff;
  border: 2px solid #e11d48;
}
.swatch-intact {
  background: rgba(15, 23, 42, 0.2);
  border: 2px solid #1f2d3d;
}
/* ▲ 出入口：白填 + 深色描边的三角形（；画布上完好 / 已摧毁都画） */
.swatch-entrance {
  border-color: transparent;
  background: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 14 14'%3E%3Cpath d='M7 1.5 L13 12.5 L1 12.5 Z' fill='%23ffffff' stroke='%231f2d3d' stroke-width='2'/%3E%3C/svg%3E")
    center / 14px 14px no-repeat;
}
.swatch-removed {
  background: #fff;
  border: 2px dashed #5a6473;
}
.swatch-locked {
  background: repeating-linear-gradient(45deg, #cfd4dc 0 3px, #9aa2ae 3px 4px);
  border: 1px solid #7c8593;
}
.grid-size {
  margin-left: auto;
}
.alert {
  margin-top: 4px;
}
.canvas-wrap {
  position: relative;
}
.viewport {
  overflow: auto;
  max-height: 640px;
  border: 1px solid var(--el-border-color);
  background: var(--el-fill-color-blank);
}
.canvas {
  display: block;
}
.hover-info {
  position: absolute;
  z-index: 5;
  max-width: 280px;
  max-height: 260px;
  overflow: hidden;
  padding: 6px 8px;
  border: 1px solid var(--el-border-color);
  border-radius: 4px;
  background: var(--el-bg-color-overlay);
  box-shadow: var(--el-box-shadow-light);
  font-size: 12px;
  line-height: 1.6;
  pointer-events: none;
}
.hover-info .line {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
/* 建筑名 / 说明这种长文本允许换行，别被省略号吃掉 */
.hover-info .line.wrap {
  white-space: normal;
  word-break: break-word;
}
.hover-info .muted {
  color: var(--el-text-color-secondary);
}
.hover-info .pending {
  color: #e11d48;
}
.hover-info .locked {
  color: #b45309;
}
.selection-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding: 6px 8px;
  border: 1px dashed var(--el-border-color);
  border-radius: 4px;
  background: var(--el-fill-color-lighter);
}
/* §13.5 逐格操作浮层：贴着选中的格走，所以绝对定位在画布容器里 */
.cell-panel {
  position: absolute;
  z-index: 6;
  width: 300px;
  padding: 8px 10px;
  border: 1px solid var(--el-color-warning);
  border-radius: 6px;
  background: var(--el-bg-color-overlay);
  box-shadow: var(--el-box-shadow);
  font-size: 12px;
  line-height: 1.7;
}
.cell-panel-head {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  margin-bottom: 4px;
}
.cell-panel-line {
  color: var(--el-text-color-regular);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.cell-panel-line.wrap {
  white-space: normal;
  word-break: break-word;
}
.cell-panel-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 6px;
}
.cell-panel-note {
  margin-top: 4px;
  color: var(--el-text-color-secondary);
}
.mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}
.w80 {
  width: 80px;
}
.w110 {
  width: 110px;
}
.w130 {
  width: 130px;
}
</style>
