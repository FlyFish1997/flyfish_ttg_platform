<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { dict } from '../../stores/dict'
import { cellImages } from '../../stores/cellImages'
import type { CellUpsert, MapBuildingDetailView, MapCellView } from '../../api/types'

/**
 * 地图格编辑器 **3D 版**（批次 158）。
 *
 * ## 与 2D 版（MapCanvasEditor.vue）的关系
 *
 * - **props / emits / defineExpose 与 2D 版逐项相同**（这是契约）。父层 MapDetailView 只按
 *   use3d 决定挂哪一版，其余动线（待保存 diff / 放建筑 / 放 NPC / 落位操作）一行都不分支；
 * - **工具语义、待保存 diff、建筑覆盖、▲ 出入口、NPC 标记、图例、提示文案全部照抄 2D**
 *   （2D 是行为基准，见契约 §6 / §7 / §12.3 / §62.1 / §71 / §127），本组件只把
 *   「渲染 + 命中判定」从 canvas 2D 换成 three.js；
 * - 用户拍板：**3D 为主**；浏览器拿不到 WebGL2 时由**父页面**降级回原 2D 编辑器。
 *   本组件只负责「创建失败时显示可见错误文案 + 不发布 data-three-ready」，不做降级本身。
 *
 * ## 相机（与战役桌面 CampaignBoard3D.vue 同一套最小轨道控制器）
 *
 * 不引 OrbitControls（多一份体积与版本耦合，这里只要两个自由度）：
 * - **右键 / 中键拖拽 = 旋转**（yaw 水平、pitch 俯仰，pitch 夹在 0.18 ~ π/2.2）；
 * - **滚轮 = 缩放**（zoom 0.35 ~ 3，缩放只改相机距离，不重建场景）；
 * - **左键单击 = 执行当前工具**；笔刷 / 擦除 / 矩形支持**按住左键拖拽**（逐格连续涂 / 拉框）。
 *   canvas 内 contextmenu 一律 preventDefault（右键菜单不弹出）。
 *
 * ## 拾取
 *
 * 不逐格建不可见 picker（4 万格会变成 4 万个对象的射线遍历）。这里用**一张与地图同尺寸的
 * 不可见平面**做 Raycaster 拾取，命中点世界坐标反算行列（col = floor(x + colCount/2)，
 * row = floor(z + rowCount/2)）——O(1)，与投影标尺 data-cell-centers 同一套相机矩阵。
 * 格心像素坐标在每次渲染后用 Vector3.project(camera) 投影发布，供冒烟点格。
 *
 * ## 性能
 *
 * - 地面用 **每个格类型一个 InstancedMesh**（材质带该类型贴图，贴图未到用字典色兜底），
 *   4 万格只有「1 + 出现的格类型数」次 draw call，绝不逐格建 Mesh；
 * - 「刚画过、还没保存」的格子单独一层 InstancedMesh（只覆盖 diff 里的少数格），
 *   所以拖动笔刷时**不重建 4 万格地面**；
 * - 建筑体块按「状态 × 格类型」分组的 InstancedMesh（高度用实例矩阵 scale.y 表达）；
 * - 出入口 ▲ / 不可通行叉 / 待保存红框 / 选中 / 矩形预览 / 落位预览都是「一个 InstancedMesh」，
 *   数量按当前实际格数分配；
 * - 格类型贴图缓存**跨场景重建复用**（cellTextures），到货后就地改材质（不重建场景）；
 * - 卸载时统一释放 geometry / material / texture / InstancedMesh 实例缓冲。
 *
 * ## 降级
 *
 * WebGL2 不可用 / three 加载失败 / 创建 renderer 抛错 → webglFailed = true，容器里显示
 * 错误文案，画布保留 data-testid="map-editor-canvas"，但**不发布 data-three-ready**。
 * 父层据此回退 2D（父层另做 WebGL2 探测，不依赖本组件）。
 */

/**
 * 父层传进来的「图上角色标记」批次 74（D94）：与 2D 版导出的 MapCharacterMark **同形状**。
 *
 * 为什么在这里重复声明：2D 组件是 .vue，从它 import 类型会把两个组件绑成循环依赖；
 * 结构相同即满足父层 :characters="mapCharacters"（MapCharacterView[]）的兼容性。
 */
interface MapCharacterMarkLike {
  characterId: string
  characterName: string
  rowNo: number | null
  colNo: number | null
  status: string
}

/** 父层传进来的「待摆放建筑」：只需要建筑 ID、显示名与**局部坐标**集合。 */
interface PlaceShape {
  buildingId: string
  label: string
  cells: Array<{ rowNo: number; colNo: number }>
}

type Tool = 'brush' | 'erase' | 'rect' | 'place' | 'npc' | 'npcRemove' | 'select'

interface CellValues {
  cellType: string
  passable: number
  moveCost: number
  effectDesc: string
}

type ThreeModule = typeof import('three')

/** 与后端 MapDefaults 同口径：擦除就是恢复这三项（批次 134 / D158：默认格 = GRASS 草地）。 */
const DEFAULT_CELL_TYPE = 'GRASS'
const DEFAULT_PASSABLE = 1
const DEFAULT_MOVE_COST = 1
/** 字典没给 colorValue 时的兜底（刻意不用任何字典色值，避免和枚举色混淆）。 */
const FALLBACK_COLOR = '#e8eaed'
/** 「待保存」标记色：与已保存的格子一眼区分开。 */
const PENDING_COLOR = '#e11d48'
/** 选区 / 预览用的界面色（不是枚举色，属于界面 chrome）。 */
const HOVER_COLOR = '#409eff'
const SELECT_COLOR = '#7c3aed'
/** 选中「被建筑占用格」的警示色（与 2D 的 #f59e0b 一致）。 */
const SELECTED_CELL_COLOR = '#f59e0b'

// ---------- 3D 世界常量（与战役桌面同一套几何口径，1 格 = 1 世界单位） ----------

/** 地面薄板：格间留 0.06 缝隙，侧面能看到 0.08 厚度（立体感）。 */
const CELL_BOX_WIDTH = 0.94
const CELL_BOX_HEIGHT = 0.08
const CELL_BOX_DEPTH = 0.94
/** 地面顶面高度（= 0.08 盒体中心在 y=0 时顶面 0.04）。 */
const PICK_PLANE_Y = 0.04
/** 建筑体块高度：完好 = 0.5；已摧毁 = 0.28（像断墙）。 */
const BUILDING_HEIGHT_INTACT = 0.5
const BUILDING_HEIGHT_DESTROYED = 0.28
/** 出入口 ▲ 的贴地高度（高于完好建筑顶面 0.54，任何相机角度都看得见）。 */
const ENTRANCE_MARK_Y = 0.58
/** 场景底色。 */
const COLOR_BG = 0xeef2f7
/** 缺格 / 缺字典色时的地面兜底色（界面 chrome，不是枚举色）。 */
const COLOR_FLOOR = 0xe9edf2
/** 已摧毁建筑贴图染色（与战役桌面同一色值）。 */
const COLOR_BUILDING_DESTROYED_TINT = 0x9aa4b2
/** 棋盘格明暗：亮格纯白、暗格约 0.92（乘在实例色上，贴图 / 纯色两种状态都有起伏）。 */
const CELL_SHADE_ODD = 0xebebeb
/** 发布格心投影标尺的格数上限（超过就不发布，避免 DOM 属性无限膨胀）。 */
const MAX_PUBLISHED_CELL_CENTERS = 20000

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
    /** 可选：整栋复原请求进行中（按钮 loading + 防重复点击）。 */
    restoringAll?: boolean
    /**
     * **格类型 → 体力消耗**映射（契约 §62.1 第 4 条）。
     * 落笔 / 矩形填充 / 表格改类型时按它自动写 move_cost；未加载到的类型按 1 兜底。
     */
    cellTypeCosts?: Record<string, number>
    /**
     * （批次 74 / D94）图上角色标记（只读展示 + 「放 NPC」工具点击目标）：
     * 父层从 GET /api/maps/{id}/characters 读回来传进来；画布只负责画标记与点击回传。
     */
    characters?: MapCharacterMarkLike[]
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
  /** 整栋复原（/ §30.3）：只对「已摧毁」落位出现。 */
  (e: 'restoreAll', mapBuildingId: string): void
  /** （批次 74 / D94）「放 NPC」工具下点了一格：父层调位置端点完成放置 / 移动。 */
  (e: 'npcCell', payload: { rowNo: number; colNo: number }): void
  /** 批次 172：「撤下 NPC」工具点到一个角色身上 → 父层调离场端点（带二次确认）。 */
  (e: 'npcRemove', payload: { characterId: string }): void
}>()

// ---------- 状态（与 2D 版逐项对应） ----------

const tool = ref<Tool>('brush')
/**
 * 画笔（§62.1 第 4 条）：**只选 类型 / 通行**，不手工填「消耗」。
 * 消耗由 cellTypeCosts[cellType] 自动带入（落笔 / 矩形填充 / 擦除都走 autoMoveCost）。
 */
const brush = reactive({
  cellType: DEFAULT_CELL_TYPE,
  passable: DEFAULT_PASSABLE as number
})
const localHint = ref('')
const hover = ref<{ row: number; col: number } | null>(null)
const selectedId = ref<string | null>(null)
/** 选中的「被建筑占用」的格：只能逐格变废墟 / 恢复原状（§12.3）。 */
const selectedCell = ref<{ row: number; col: number } | null>(null)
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

// ---------- 3D 状态 ----------

/** WebGL2 / three 创建失败：显示可见错误（父层据 data-three-ready 缺失回退 2D）。 */
const webglFailed = ref(false)
const errorText = ref('')
/** 首帧渲染后 = '1'（冒烟据此判 3D 真在跑）。 */
const threeReady = ref(false)
/** 已载入的格类型贴图数（未加载 = 0）。 */
const textureReadyCount = ref(0)

/** 缩放档位（滚轮 / 滑杆改变；1 = 初始）。 */
const zoom = ref(1)
/** 相机水平旋转角（弧度；右键拖拽改变）。 */
const yaw = ref(Math.PI / 4)
/** 相机俯仰角（弧度；初始 45°）。 */
const pitch = ref(Math.PI / 4)
/** 是否正在用右键 / 中键拖拽旋转（只影响光标）。 */
const rotating = ref(false)

/** data-cell-centers：row-major、空格分隔的 "x,y" CSS 像素格心（仅 ≤ 20000 格时发布）。 */
const cellCentersText = ref('')
/** 悬停格 / 选中占用格在 canvas 里的像素坐标（浮层定位用；每帧渲染后更新）。 */
const hoverScreen = ref<{ x: number; y: number } | null>(null)
const selectedScreen = ref<{ x: number; y: number } | null>(null)

// ---------- 基础数据（与 2D 同口径） ----------

const rows = computed(() => Math.max(0, Math.floor(props.rowCount ?? 0)))
const cols = computed(() => Math.max(0, Math.floor(props.colCount ?? 0)))
const hasGrid = computed(() => rows.value > 0 && cols.value > 0)
const hasCells = computed(() => (props.cells ?? []).length > 0)

const cellTypeItems = computed(() => dict.items('MAP_CELL_TYPE'))
const ruinLabel = computed(() => dict.label('MAP_CELL_TYPE', 'RUINS'))
const ruinColor = computed(() => dict.color('MAP_CELL_TYPE', 'RUINS') ?? FALLBACK_COLOR)

/** 图例色块：有类型图片就用图片，没有就用字典色（与画布同一口径）。 */
function legendSwatchStyle(cellType: string): Record<string, string> {
  const url = cellImages.urlFor(cellType)
  const color = dict.color('MAP_CELL_TYPE', cellType) ?? FALLBACK_COLOR
  if (url) {
    return { backgroundColor: color, backgroundImage: 'url("' + url + '")', backgroundSize: 'cover' }
  }
  return { backgroundColor: color }
}

function keyOf(rowNo: number, colNo: number): string {
  return rowNo + ':' + colNo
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

/** 某类型的**自动体力消耗**：映射里有就用，没有按 1 兜底（不阻断编辑，§62 第 1 条）。 */
function autoMoveCost(cellType: string): number {
  const mapped = props.cellTypeCosts[cellType]
  return typeof mapped === 'number' && Number.isFinite(mapped) ? mapped : DEFAULT_MOVE_COST
}

/** 当前画笔类型会带入的消耗（工具栏只读展示）。 */
const brushAutoCost = computed(() => autoMoveCost(brush.cellType))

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
 * 「当前生效格」的通行性 / 消耗（跨表决策 29）：有 INTACT / DESTROYED 覆盖就用落位物化格的值，
 * 否则用地图底色格。REMOVED 不算覆盖（它已让位）。这个集合同时也是「被建筑占用的格子」，
 * 与后端 MapService.occupiedCoords 同一口径——普通笔刷一律不许写这些格子（40908）。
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
 * （批次 74 / D94）「这一格站着谁」：status = ON_MAP 的角色标记按坐标索引。
 * 同格理论上放不下两个角色（后端同格唯一 40913），所以每格至多一个标记。
 */
const characterCells = computed(() => {
  const m = new Map<string, MapCharacterMarkLike>()
  for (const ch of props.characters ?? []) {
    if (ch.status !== 'ON_MAP' || ch.rowNo === null || ch.colNo === null) {
      continue
    }
    m.set(keyOf(ch.rowNo, ch.colNo), ch)
  }
  return m
})

/** 图上的角色标记（只读展示；3D 画 ◆ 菱形 + 立柱）。 */
const characterMarks = computed(() =>
  (props.characters ?? []).filter(
    (ch) => ch.status === 'ON_MAP' && ch.rowNo !== null && ch.colNo !== null
  )
)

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

/** 当前画面上应画出的落位覆盖格数（INTACT / DESTROYED，不含 REMOVED）—— 冒烟只读标尺。 */
const buildingCellCount = computed(() =>
  (props.placements ?? []).reduce(
    (sum, p) => (p.status === 'INTACT' || p.status === 'DESTROYED' ? sum + (p.cells?.length ?? 0) : sum),
    0
  )
)

/** 当前画面上应画出的出入口 ▲ 格（INTACT / DESTROYED 且 isEntrance === 1）—— 冒烟只读标尺。 */
const entranceCells = computed<Array<{ rowNo: number; colNo: number }>>(() => {
  const list: Array<{ rowNo: number; colNo: number }> = []
  for (const p of props.placements ?? []) {
    if (p.status !== 'INTACT' && p.status !== 'DESTROYED') {
      continue
    }
    for (const cell of p.cells ?? []) {
      if (cell.isEntrance === 1) {
        list.push({ rowNo: cell.rowNo, colNo: cell.colNo })
      }
    }
  }
  return list
})
const entranceCellCount = computed(() => entranceCells.value.length)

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
    cur: cover
      ? { ...mapv, cellType: cover.cellType, passable: cover.passable, moveCost: cover.moveCost }
      : mapv,
    mapCellType: mapv.cellType,
    covered: cover !== undefined,
    occupied: cover !== undefined,
    changed: pendingCells.value.has(key),
    placement: placementCells.value.get(key) ?? null,
    character: characterCells.value.get(key) ?? null
  }
})

const hoverInfoStyle = computed<Record<string, string>>(() => {
  const screen = hoverScreen.value
  if (!screen) {
    return {} as Record<string, string>
  }
  const left = Math.min(screen.x + 16, Math.max(4, viewW.value - 300))
  const top = Math.min(screen.y + 16, Math.max(4, viewH.value - 230))
  return { left: Math.max(4, left) + 'px', top: Math.max(4, top) + 'px' }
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

/** 浮层位置：以「格在画布里的投影位置」为锚，右侧放不下翻左侧，最后夹进视口。 */
const cellPanelStyle = computed<Record<string, string>>(() => {
  const screen = selectedScreen.value
  if (!selectedCell.value || !screen) {
    return {} as Record<string, string>
  }
  const vieww = viewW.value || viewportRef.value?.clientWidth || 0
  const viewh = viewH.value || viewportRef.value?.clientHeight || 0
  const pw = cellPanelSize.value.w
  const ph = cellPanelSize.value.h
  const gap = 14
  let left = screen.x + gap
  if (left + pw > vieww) {
    left = screen.x - gap - pw
  }
  left = Math.max(4, Math.min(left, Math.max(4, vieww - pw - 4)))
  const top = Math.max(4, Math.min(screen.y - ph / 2, Math.max(4, viewh - ph - 4)))
  return { left: Math.round(left) + 'px', top: Math.round(top) + 'px' }
})

watch(selectedCellInfo, () => {
  void measureCellPanel()
})

/** 缩放百分比（滑杆用；3D 下「格子大小」改为「视图缩放」）。 */
const zoomPercent = computed<number>({
  get: () => Math.round(zoom.value * 100),
  set: (value: number) => {
    const next = Math.min(300, Math.max(35, Math.round(value)))
    zoom.value = next / 100
    fitCamera()
  }
})

/** 「适配视图」：回到初始 45° 俯视 + 适配整张图的缩放（批次 172 起同时把平移中心归零）。 */
function resetView(): void {
  zoom.value = 1
  yaw.value = Math.PI / 4
  pitch.value = Math.PI / 4
  focusX = 0
  focusZ = 0
  fitCamera()
}

/**
 * 批次 172：**按住空格 + 左键拖动 = 平移视角**（用户拍板），中键拖动同样平移。
 *
 * 为什么不用左键直接平移：左键已被绘画工具占用（笔刷 / 擦除 / 矩形 / 放建筑 / 放 NPC），
 * 改成平移会牺牲「按住左键连续涂」。空格是画图软件的通用修饰键，不占工具位。
 *
 * 这两个标志必须是 `ref`：上面 `canvasCursor` 要跟着它变（grab / grabbing），
 * 普通 `let` 不会触发重算。
 */
const spaceDown = ref(false)
/** 当前是否正在平移（只影响光标与事件分支）。 */
const panningPointer = ref(false)

const canvasCursor = computed(() => {
  if (rotating.value) {
    return 'grabbing'
  }
  // 批次 172：按住空格 = 平移态，光标改成抓手，让人一眼看出「现在拖是移视角，不是画画」。
  if (panningPointer.value) {
    return 'grabbing'
  }
  if (spaceDown.value) {
    return 'grab'
  }
  if (tool.value === 'select' || tool.value === 'npc' || tool.value === 'npcRemove') {
    return 'pointer'
  }
  const paintTool = tool.value === 'brush' || tool.value === 'erase' || tool.value === 'rect'
  const h = hover.value
  if (paintTool && h && isOccupied(h.row, h.col)) {
    return 'not-allowed'
  }
  return 'crosshair'
})

// ---------- 编辑（与 2D 版逐条一致） ----------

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
    // 被生效落位（完好 / 已摧毁）占用的格子：普通笔刷 / 擦除 / 矩形一律不写 —— 后端整批 40908
    if (isOccupied(pos.row, pos.col)) {
      continue
    }
    const key = keyOf(pos.row, pos.col)
    const cur = valuesAt(pos.row, pos.col)
    if (mode === 'erase') {
      // 口径：擦除只恢复默认的「类型 / 通行 / 消耗」，说明列不动（不丢已有文本）。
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
function lineCells(
  a: { row: number; col: number },
  b: { row: number; col: number }
): Array<{ row: number; col: number }> {
  const steps = Math.max(Math.abs(b.row - a.row), Math.abs(b.col - a.col))
  const out: Array<{ row: number; col: number }> = []
  for (let i = 0; i <= steps; i++) {
    const t = steps === 0 ? 0 : i / steps
    out.push({ row: Math.round(a.row + (b.row - a.row) * t), col: Math.round(a.col + (b.col - a.col) * t) })
  }
  return out
}

function rectCells(
  a: { row: number; col: number },
  b: { row: number; col: number }
): Array<{ row: number; col: number }> {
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

/** 给父层「表格视图」用的按字段微调入口：**同一个待保存集合**（diff / 保存口径一致）。 */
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
  // （§62.1 第 4 条）：表格里改类型时，消耗按该类型的格类型体力自动带入；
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
    // 「取消选中」要连占用格的选中一起清掉，否则逐格动作面板会指向看不见的目标
    selectedCell.value = null
  }
  emit('select', id)
  needsRender = true
}

function selectAt(rowNo: number, colNo: number): void {
  const owner = placementCells.value.get(keyOf(rowNo, colNo))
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

/** 整栋复原（只对「已摧毁」落位出现）。 */
function restoreAllSelected(): void {
  const id = selectedId.value
  if (id) {
    emit('restoreAll', id)
  }
}

/** 逐格变废墟（占用格专用）。 */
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
 * 留着只会让整批保存吃 40908，所以就地移出并明确告知（不是静默丢改动）。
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
      '有 ' + dropped + ' 个待保存改动落在建筑占用的格子上，已移出待保存集合：' +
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
  }
  localHint.value =
    '这一格 (' + rowNo + ', ' + colNo + ') 被建筑占用：普通笔刷 / 擦除 / 矩形填充都改不了它，' +
    '只能逐格「变成废墟」或「恢复原状」（后端 40908）。'
  needsRender = true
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
      '落位越界：形状 ' + probe.boxRows + '×' + probe.boxCols + '，左上角 (' + rowNo + ', ' + colNo +
      ') 放不进 ' + rows.value + '×' + cols.value + ' 的地图（后端会返回 40004）。'
    return
  }
  if (probe.overlap) {
    localHint.value = '落位与已有「完好」落位重叠（后端会返回 40905）——撤下或摧毁那栋后才能同位置再摆。'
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

// =====================================================================================
// three.js 运行时：渲染 / 相机 / 拾取 / 图层
// =====================================================================================

type ThreeMesh = import('three').Mesh
type ThreeGroup = import('three').Group
type ThreeTexture = import('three').Texture
type ThreeMaterial = import('three').Material
type ThreeLambert = import('three').MeshLambertMaterial
type ThreeInstanced = import('three').InstancedMesh
type ThreeBufferGeometry = import('three').BufferGeometry

let THREE: ThreeModule | null = null
let renderer: import('three').WebGLRenderer | null = null
let scene: import('three').Scene | null = null
let camera: import('three').PerspectiveCamera | null = null
let raycaster: import('three').Raycaster | null = null
let pointer: import('three').Vector2 | null = null
let resizeObserver: ResizeObserver | null = null
let rafId = 0
let needsRender = true
/** 格心投影标尺需要重算（相机 / 尺寸 / 地图尺寸变了才置真，避免悬停时每帧重算 2 万次投影）。 */
let centersDirty = true
let unmounted = false
let initStarted = false

// 场景图层（每层独立重建，笔刷拖动不会重建整张地面）
let groundGroup: ThreeGroup | null = null
let editedGroup: ThreeGroup | null = null
let blockedGroup: ThreeGroup | null = null
let buildingGroup: ThreeGroup | null = null
let entranceGroup: ThreeGroup | null = null
let npcGroup: ThreeGroup | null = null
let pendingGroup: ThreeGroup | null = null
let selectionGroup: ThreeGroup | null = null
let rectGroup: ThreeGroup | null = null
let placeGroup: ThreeGroup | null = null
let hoverMesh: ThreeMesh | null = null
let selectedCellMesh: ThreeMesh | null = null
let pickPlane: ThreeMesh | null = null
let pickMaterial: import('three').MeshBasicMaterial | null = null

// 共享几何 / 材质 / 贴图（全部由本组件持有，卸载时统一释放）
let cellBoxGeo: ThreeBufferGeometry | null = null
let buildingBoxGeo: ThreeBufferGeometry | null = null
let planeUnitGeo: ThreeBufferGeometry | null = null
let npcTowerGeo: ThreeBufferGeometry | null = null
const sharedGeometries: ThreeBufferGeometry[] = []
const overlayMaterials: ThreeMaterial[] = []
const overlayTextures: ThreeTexture[] = []
let hoverMat: import('three').MeshBasicMaterial | null = null
let pendingMat: import('three').MeshBasicMaterial | null = null
let selectionMat: import('three').MeshBasicMaterial | null = null
let selectedCellMat: import('three').MeshBasicMaterial | null = null
let blockedMat: import('three').MeshBasicMaterial | null = null
let rectMat: import('three').MeshBasicMaterial | null = null
let placeOkMat: import('three').MeshBasicMaterial | null = null
let placeBadMat: import('three').MeshBasicMaterial | null = null
let entranceMat: import('three').MeshBasicMaterial | null = null
let npcGroundMat: import('three').MeshBasicMaterial | null = null
let npcTowerMat: ThreeLambert | null = null
let projectionPoint: import('three').Vector3 | null = null

/**
 * 批次 172：NPC 立绘贴图缓存（URL → Texture，跨场景重建复用；卸载时统一释放）。
 *
 * 与战役桌面同思路：`TextureLoader` 异步载入 `portraitUrl`，失败 / 空 URL 一律静默降级，
 * 保留原来的「菱形 + 立柱」标记作为兜底——立绘只是把它盖住，不是替换掉命中/提示能力。
 */
const npcPortraitTextures = new Map<string, ThreeTexture>()
const npcPortraitPending = new Set<string>()
/** 立绘代：卸载时 +1，在途回调回来发现代数对不上就丢弃。 */
let npcPortraitEpoch = 0

/** 格类型贴图缓存（跨场景重建复用；卸载时统一释放）。 */
const cellTextures = new Map<string, ThreeTexture>()
const pendingCellTextures = new Set<string>()
/** 贴图代：卸载时 +1，在途回调回来发现代数对不上就就地丢弃。 */
let cellTextureEpoch = 0
/** 当前场景里「格类型 → 地面 / 编辑层材质」（贴图到货后就地改）。 */
const cellMaterials = new Map<string, ThreeLambert>()
/** 当前场景里「状态|格类型 → 建筑材质」。 */
const buildingMaterials = new Map<string, ThreeLambert>()
/** 哪些材质属于哪个格类型（贴图到货后按类型就地更新）。 */
interface MaterialTarget {
  material: ThreeLambert
  destroyed: boolean
}
const materialTargets = new Map<string, MaterialTarget[]>()

// ---------- 颜色工具（与战役桌面同一套口径） ----------

/** 把 #rrggbb 解析成 three 的数值色；解析不了返回 null。 */
function parseHexColor(value: string | undefined | null): number | null {
  if (!value) {
    return null
  }
  const match = /^#?([0-9a-f]{6})$/i.exec(value.trim())
  return match ? Number.parseInt(match[1], 16) : null
}

/** 按格类型取字典色（与 2D 的 dict.color 同一真源）；取不到用 COLOR_FLOOR 兜底。 */
function cellTypeColor(cellType: string | null | undefined): number {
  const fromDict = parseHexColor(dict.color('MAP_CELL_TYPE', cellType ?? DEFAULT_CELL_TYPE))
  return fromDict ?? COLOR_FLOOR
}

/** 亮度微调（逐通道缩放并夹到 0~255）。 */
function shadeColor(hex: number, factor: number): number {
  const clamp = (value: number): number => Math.max(0, Math.min(255, Math.round(value)))
  const r = clamp(((hex >> 16) & 0xff) * factor)
  const g = clamp(((hex >> 8) & 0xff) * factor)
  const b = clamp((hex & 0xff) * factor)
  return (r << 16) | (g << 8) | b
}

// ---------- canvas 贴图（红框 / 叉 / ▲ / ◆：不引字体/图片加载器） ----------

function makeOutlineTexture(T: ThreeModule, color: string): ThreeTexture {
  const canvas = document.createElement('canvas')
  const size = 128
  canvas.width = size
  canvas.height = size
  const ctx = canvas.getContext('2d')
  if (ctx) {
    ctx.clearRect(0, 0, size, size)
    ctx.strokeStyle = color
    ctx.lineWidth = 14
    ctx.strokeRect(9, 9, size - 18, size - 18)
  }
  const texture = new T.CanvasTexture(canvas)
  texture.colorSpace = T.SRGBColorSpace
  texture.needsUpdate = true
  return texture
}

function makeCrossTexture(T: ThreeModule): ThreeTexture {
  const canvas = document.createElement('canvas')
  const size = 128
  canvas.width = size
  canvas.height = size
  const ctx = canvas.getContext('2d')
  if (ctx) {
    ctx.clearRect(0, 0, size, size)
    ctx.lineCap = 'round'
    // 先画白色粗线做衬底，再画深色细线：不管底下是草地还是废墟都看得清
    ctx.strokeStyle = 'rgba(255,255,255,0.85)'
    ctx.lineWidth = 22
    ctx.beginPath()
    ctx.moveTo(30, 30)
    ctx.lineTo(size - 30, size - 30)
    ctx.moveTo(size - 30, 30)
    ctx.lineTo(30, size - 30)
    ctx.stroke()
    ctx.strokeStyle = 'rgba(30,30,30,0.78)'
    ctx.lineWidth = 12
    ctx.beginPath()
    ctx.moveTo(30, 30)
    ctx.lineTo(size - 30, size - 30)
    ctx.moveTo(size - 30, 30)
    ctx.lineTo(30, size - 30)
    ctx.stroke()
  }
  const texture = new T.CanvasTexture(canvas)
  texture.colorSpace = T.SRGBColorSpace
  texture.needsUpdate = true
  return texture
}

/** ▲ 出入口：白填 + 深色描边（与 2D 画法同一套色值）。 */
function makeEntranceTexture(T: ThreeModule): ThreeTexture {
  const canvas = document.createElement('canvas')
  const size = 128
  canvas.width = size
  canvas.height = size
  const ctx = canvas.getContext('2d')
  if (ctx) {
    ctx.clearRect(0, 0, size, size)
    ctx.beginPath()
    ctx.moveTo(size / 2, 16)
    ctx.lineTo(size - 14, size - 16)
    ctx.lineTo(14, size - 16)
    ctx.closePath()
    ctx.fillStyle = '#ffffff'
    ctx.fill()
    ctx.lineWidth = 10
    ctx.strokeStyle = '#1f2d3d'
    ctx.stroke()
  }
  const texture = new T.CanvasTexture(canvas)
  texture.colorSpace = T.SRGBColorSpace
  texture.needsUpdate = true
  return texture
}

/** ◆ 图上角色：白填 + 深青描边（与 2D 的 #0f766e 一致）。 */
function makeDiamondTexture(T: ThreeModule): ThreeTexture {
  const canvas = document.createElement('canvas')
  const size = 128
  canvas.width = size
  canvas.height = size
  const ctx = canvas.getContext('2d')
  if (ctx) {
    ctx.clearRect(0, 0, size, size)
    ctx.beginPath()
    ctx.moveTo(size / 2, 10)
    ctx.lineTo(size - 12, size / 2)
    ctx.lineTo(size / 2, size - 10)
    ctx.lineTo(12, size / 2)
    ctx.closePath()
    ctx.fillStyle = '#ffffff'
    ctx.fill()
    ctx.lineWidth = 10
    ctx.strokeStyle = '#0f766e'
    ctx.stroke()
  }
  const texture = new T.CanvasTexture(canvas)
  texture.colorSpace = T.SRGBColorSpace
  texture.needsUpdate = true
  return texture
}

// ---------- 共享资源 / 图层 ----------

function createSharedResources(T: ThreeModule): void {
  cellBoxGeo = new T.BoxGeometry(CELL_BOX_WIDTH, CELL_BOX_HEIGHT, CELL_BOX_DEPTH)
  // 建筑体块用「高 1」的盒子 + 实例 matrix 的 scale.y 表达高度（免去每个状态一份几何）
  buildingBoxGeo = new T.BoxGeometry(0.9, 1, 0.9)
  planeUnitGeo = new T.PlaneGeometry(1, 1)
  npcTowerGeo = new T.CylinderGeometry(0, 0.16, 0.4, 4)
  sharedGeometries.push(cellBoxGeo, buildingBoxGeo, planeUnitGeo, npcTowerGeo)

  const hoverTex = makeOutlineTexture(T, HOVER_COLOR)
  const pendingTex = makeOutlineTexture(T, PENDING_COLOR)
  const selectionTex = makeOutlineTexture(T, SELECT_COLOR)
  const selectedCellTex = makeOutlineTexture(T, SELECTED_CELL_COLOR)
  const blockedTex = makeCrossTexture(T)
  const entranceTex = makeEntranceTexture(T)
  const diamondTex = makeDiamondTexture(T)
  overlayTextures.push(hoverTex, pendingTex, selectionTex, selectedCellTex, blockedTex, entranceTex, diamondTex)

  const hMat = new T.MeshBasicMaterial({ map: hoverTex, transparent: true, depthWrite: false })
  const pMat = new T.MeshBasicMaterial({ map: pendingTex, transparent: true, depthWrite: false })
  const sMat = new T.MeshBasicMaterial({ map: selectionTex, transparent: true, depthWrite: false })
  const scMat = new T.MeshBasicMaterial({ map: selectedCellTex, transparent: true, depthWrite: false })
  const bMat = new T.MeshBasicMaterial({ map: blockedTex, transparent: true, depthWrite: false })
  const rMat = new T.MeshBasicMaterial({ color: 0x409eff, transparent: true, opacity: 0.24, depthWrite: false })
  const pOkMat = new T.MeshBasicMaterial({ color: 0x16a34a, transparent: true, opacity: 0.32, depthWrite: false })
  const pBadMat = new T.MeshBasicMaterial({ color: 0xdc2626, transparent: true, opacity: 0.36, depthWrite: false })
  const eMat = new T.MeshBasicMaterial({ map: entranceTex, transparent: true, depthWrite: false })
  const nGroundMat = new T.MeshBasicMaterial({ map: diamondTex, transparent: true, depthWrite: false })
  const nTowerMat = new T.MeshLambertMaterial({ color: 0x0f766e })
  hoverMat = hMat
  pendingMat = pMat
  selectionMat = sMat
  selectedCellMat = scMat
  blockedMat = bMat
  rectMat = rMat
  placeOkMat = pOkMat
  placeBadMat = pBadMat
  entranceMat = eMat
  npcGroundMat = nGroundMat
  npcTowerMat = nTowerMat
  overlayMaterials.push(hMat, pMat, sMat, scMat, bMat, rMat, pOkMat, pBadMat, eMat, nGroundMat, nTowerMat)

  projectionPoint = new T.Vector3()
}

function createGroups(T: ThreeModule): void {
  groundGroup = new T.Group()
  editedGroup = new T.Group()
  blockedGroup = new T.Group()
  buildingGroup = new T.Group()
  entranceGroup = new T.Group()
  npcGroup = new T.Group()
  pendingGroup = new T.Group()
  selectionGroup = new T.Group()
  rectGroup = new T.Group()
  placeGroup = new T.Group()
  if (scene) {
    scene.add(
      groundGroup,
      editedGroup,
      blockedGroup,
      buildingGroup,
      entranceGroup,
      npcGroup,
      pendingGroup,
      selectionGroup,
      rectGroup,
      placeGroup
    )
  }
  if (THREE && planeUnitGeo && hoverMat) {
    hoverMesh = new THREE.Mesh(planeUnitGeo, hoverMat)
    hoverMesh.rotation.x = -Math.PI / 2
    hoverMesh.scale.set(0.99, 0.99, 1)
    hoverMesh.position.set(0, PICK_PLANE_Y + 0.04, 0)
    hoverMesh.visible = false
    scene?.add(hoverMesh)
    if (selectedCellMat) {
      selectedCellMesh = new THREE.Mesh(planeUnitGeo, selectedCellMat)
      selectedCellMesh.rotation.x = -Math.PI / 2
      selectedCellMesh.scale.set(0.96, 0.96, 1)
      selectedCellMesh.position.set(0, PICK_PLANE_Y + 0.036, 0)
      selectedCellMesh.visible = false
      scene?.add(selectedCellMesh)
    }
  }
}

/** 释放一层 InstancedMesh 的实例缓冲（几何 / 材质是共享的，不在这里释放）。 */
interface DisposableInstanced {
  instanceMatrix?: unknown
  dispose?: () => void
}
function clearInstancedGroup(group: ThreeGroup | null): void {
  if (!group) {
    return
  }
  for (const child of [...group.children]) {
    group.remove(child)
    const holder = child as unknown as DisposableInstanced
    if (holder.instanceMatrix !== undefined && typeof holder.dispose === 'function') {
      holder.dispose()
    }
  }
}

/** 清空一层普通网格（NPC 标记等；共享几何 / 材质不释放）。 */
function clearPlainGroup(group: ThreeGroup | null): void {
  if (!group) {
    return
  }
  for (const child of [...group.children]) {
    group.remove(child)
  }
}

// ---------- 世界坐标 ----------

/** 行列 → 世界坐标（格中心；第 0 行在 -Z 远端）。 */
function worldX(colNo: number): number {
  return colNo - (cols.value - 1) / 2
}
function worldZ(rowNo: number): number {
  return rowNo - (rows.value - 1) / 2
}

// ---------- 格类型贴图（与战役桌面同一套「缓存 + 就地更新」） ----------

function registerMaterialTarget(cellType: string, material: ThreeLambert, destroyed: boolean): void {
  let targets = materialTargets.get(cellType)
  if (!targets) {
    targets = []
    materialTargets.set(cellType, targets)
  }
  targets.push({ material, destroyed })
  const cached = cellTextures.get(cellType)
  if (cached) {
    material.map = cached
    material.color.setHex(destroyed ? COLOR_BUILDING_DESTROYED_TINT : 0xffffff)
    material.needsUpdate = true
  }
}

function groundMaterialFor(T: ThreeModule, cellType: string): ThreeLambert {
  let material = cellMaterials.get(cellType)
  if (!material) {
    material = new T.MeshLambertMaterial({ color: cellTypeColor(cellType) })
    cellMaterials.set(cellType, material)
    registerMaterialTarget(cellType, material, false)
  }
  return material
}

function buildingMaterialFor(T: ThreeModule, status: string, cellType: string): ThreeLambert {
  const key = status + '|' + cellType
  let material = buildingMaterials.get(key)
  if (material) {
    return material
  }
  const destroyed = status === 'DESTROYED'
  material = new T.MeshLambertMaterial({
    color: destroyed ? shadeColor(cellTypeColor(cellType), 0.72) : cellTypeColor(cellType)
  })
  buildingMaterials.set(key, material)
  registerMaterialTarget(cellType, material, destroyed)
  return material
}

/** 贴图到货：就地改所有引用该类型的材质（贴图优先、字典色兜底）。 */
function applyTextureToType(cellType: string, texture: ThreeTexture): void {
  const targets = materialTargets.get(cellType)
  if (!targets) {
    return
  }
  for (const target of targets) {
    target.material.map = texture
    target.material.color.setHex(target.destroyed ? COLOR_BUILDING_DESTROYED_TINT : 0xffffff)
    target.material.needsUpdate = true
  }
  needsRender = true
}

function loadCellTexture(cellType: string, url: string): void {
  const T = THREE
  if (!T || cellTextures.has(cellType) || pendingCellTextures.has(cellType)) {
    return
  }
  const epoch = cellTextureEpoch
  pendingCellTextures.add(cellType)
  const loader = new T.TextureLoader()
  loader.load(
    url,
    (texture) => {
      pendingCellTextures.delete(cellType)
      if (epoch !== cellTextureEpoch || !THREE) {
        // 组件已卸载：缓存已清空，这张贴图没人要了
        texture.dispose()
        return
      }
      // 默认素材是 sRGB PNG：不声明的话贴到地上会整体偏暗
      texture.colorSpace = THREE.SRGBColorSpace
      texture.needsUpdate = true
      cellTextures.set(cellType, texture)
      textureReadyCount.value = cellTextures.size
      applyTextureToType(cellType, texture)
    },
    undefined,
    () => {
      // 载入失败：静默保持字典色（格类型图片只是好看，缺了地图照常可读可点）
      pendingCellTextures.delete(cellType)
    }
  )
}

/**
 * 让当前场景的材质与贴图缓存对齐（有缓存就地贴，没有就发起一次加载）。
 *
 * 这里**不只是**加载当前场景出现过的格类型：地址表里的每一类都预载一次
 * （字典 MAP_CELL_TYPE 共 8 类，各一张默认图）。原因有两个：
 * 1. 用户随时会把地面刷成任意类型，提前备好贴图，落笔后第一帧就有图可贴；
 * 2. `data-cell-texture-ready`（已载入的格类型贴图数）是冒烟判「3D 地面真的贴了图、
 *    而不是只铺字典色」的只读标尺，它应当反映**素材整体就绪度**（8 类齐 = 8），
 *    而不是「这张图碰巧用了几类」。
 */
function syncCellTextures(): void {
  if (!THREE) {
    return
  }
  const urls = cellImages.state.urls
  // ① 预载地址表里的全部格类型贴图（同一码值只发一次，在途去重）
  for (const cellType of Object.keys(urls)) {
    if (cellTextures.has(cellType) || pendingCellTextures.has(cellType)) {
      continue
    }
    const url = urls[cellType]
    if (url) {
      loadCellTexture(cellType, url)
    }
  }
  // ② 把已到货的贴图就地贴到当前场景的材质上（新出现的类型也不用重建场景）
  for (const cellType of materialTargets.keys()) {
    const cached = cellTextures.get(cellType)
    if (cached) {
      applyTextureToType(cellType, cached)
    }
  }
}

/** 字典到货后颜色会变：把地面 / 建筑材质整组换掉（只发生一次，代价可忽略）。 */
function resetTypeMaterials(): void {
  clearInstancedGroup(groundGroup)
  clearInstancedGroup(editedGroup)
  clearInstancedGroup(buildingGroup)
  for (const material of cellMaterials.values()) {
    material.dispose()
  }
  cellMaterials.clear()
  for (const material of buildingMaterials.values()) {
    material.dispose()
  }
  buildingMaterials.clear()
  materialTargets.clear()
}

// ---------- 场景重建（分层：地面 / 编辑层 / 不可通行 / 建筑 / ▲ / NPC / 待保存 / 选中 / 预览） ----------

/** 地面：按「格类型」分组的 InstancedMesh（贴图优先、字典色兜底）；只读服务端原值。 */
function rebuildGround(): void {
  const T = THREE
  if (!T || !groundGroup || !cellBoxGeo) {
    return
  }
  clearInstancedGroup(groundGroup)
  const rowCount = rows.value
  const colCount = cols.value
  const total = rowCount * colCount
  if (total <= 0) {
    rebuildPickPlane()
    return
  }

  // ① 先数一遍：每个格类型各几格（InstancedMesh 的 count 建时就要定死）
  const base = baseByKey.value
  const typeCounts = new Map<string, number>()
  const typesByCell: string[] = new Array(total)
  for (let rowNo = 0; rowNo < rowCount; rowNo++) {
    for (let colNo = 0; colNo < colCount; colNo++) {
      const cellType = base.get(keyOf(rowNo, colNo))?.cellType ?? DEFAULT_CELL_TYPE
      typesByCell[rowNo * colCount + colNo] = cellType
      typeCounts.set(cellType, (typeCounts.get(cellType) ?? 0) + 1)
    }
  }

  // ② 每个格类型一个 InstancedMesh（材质 = 该类型的字典色 / 贴图）
  const meshes = new Map<string, ThreeInstanced>()
  const cursors = new Map<string, number>()
  for (const [cellType, count] of typeCounts) {
    const mesh = new T.InstancedMesh(cellBoxGeo, groundMaterialFor(T, cellType), count)
    mesh.userData.cellType = cellType
    meshes.set(cellType, mesh)
    cursors.set(cellType, 0)
    groundGroup.add(mesh)
  }

  // ③ 填矩阵与棋盘格明暗
  const dummy = new T.Object3D()
  const color = new T.Color()
  for (let rowNo = 0; rowNo < rowCount; rowNo++) {
    for (let colNo = 0; colNo < colCount; colNo++) {
      const cellType = typesByCell[rowNo * colCount + colNo]
      const mesh = meshes.get(cellType)
      if (!mesh) {
        continue
      }
      const index = cursors.get(cellType) ?? 0
      cursors.set(cellType, index + 1)
      dummy.position.set(worldX(colNo), 0, worldZ(rowNo))
      dummy.rotation.set(0, 0, 0)
      dummy.scale.set(1, 1, 1)
      dummy.updateMatrix()
      mesh.setMatrixAt(index, dummy.matrix)
      color.setHex((rowNo + colNo) % 2 === 0 ? 0xffffff : CELL_SHADE_ODD)
      mesh.setColorAt(index, color)
    }
  }
  for (const mesh of meshes.values()) {
    mesh.instanceMatrix.needsUpdate = true
    if (mesh.instanceColor) {
      mesh.instanceColor.needsUpdate = true
    }
  }

  rebuildPickPlane()
  syncCellTextures()
}

/** 拾取平面：一张与地图同尺寸的不可见平面（命中点反算行列，O(1)）。 */
function rebuildPickPlane(): void {
  const T = THREE
  if (!T || !scene) {
    return
  }
  if (pickPlane) {
    scene.remove(pickPlane)
    pickPlane = null
  }
  const rowCount = rows.value
  const colCount = cols.value
  if (rowCount <= 0 || colCount <= 0 || !planeUnitGeo) {
    return
  }
  if (!pickMaterial) {
    pickMaterial = new T.MeshBasicMaterial({ visible: false })
  }
  const mesh = new T.Mesh(planeUnitGeo, pickMaterial)
  mesh.rotation.x = -Math.PI / 2
  mesh.position.set(0, PICK_PLANE_Y, 0)
  mesh.scale.set(colCount, rowCount, 1)
  scene.add(mesh)
  pickPlane = mesh
}

/** 「刚画过、还没保存」的格子：按新类型铺一层薄平面，笔刷落笔立刻可见（不重建地面）。 */
function rebuildEditedLayer(): void {
  const T = THREE
  if (!T || !editedGroup || !planeUnitGeo) {
    return
  }
  clearInstancedGroup(editedGroup)
  const diff = pendingCells.value
  if (diff.size === 0) {
    return
  }
  const cells: Array<{ rowNo: number; colNo: number; cellType: string }> = []
  const counts = new Map<string, number>()
  for (const patch of diff.values()) {
    const cellType = patch.cellType ?? valuesAt(patch.rowNo, patch.colNo).cellType
    cells.push({ rowNo: patch.rowNo, colNo: patch.colNo, cellType })
    counts.set(cellType, (counts.get(cellType) ?? 0) + 1)
  }
  const meshes = new Map<string, ThreeInstanced>()
  const cursors = new Map<string, number>()
  for (const [cellType, count] of counts) {
    const mesh = new T.InstancedMesh(planeUnitGeo, groundMaterialFor(T, cellType), count)
    meshes.set(cellType, mesh)
    cursors.set(cellType, 0)
    editedGroup.add(mesh)
  }
  const dummy = new T.Object3D()
  const white = new T.Color(0xffffff)
  for (const cell of cells) {
    const mesh = meshes.get(cell.cellType)
    if (!mesh) {
      continue
    }
    const index = cursors.get(cell.cellType) ?? 0
    cursors.set(cell.cellType, index + 1)
    dummy.position.set(worldX(cell.colNo), PICK_PLANE_Y + 0.004, worldZ(cell.rowNo))
    dummy.rotation.set(-Math.PI / 2, 0, 0)
    dummy.scale.set(CELL_BOX_WIDTH, CELL_BOX_DEPTH, 1)
    dummy.updateMatrix()
    mesh.setMatrixAt(index, dummy.matrix)
    mesh.setColorAt(index, white)
  }
  for (const mesh of meshes.values()) {
    mesh.instanceMatrix.needsUpdate = true
    if (mesh.instanceColor) {
      mesh.instanceColor.needsUpdate = true
    }
  }
}

/** 不可通行（叉）：按**生效值**（落位覆盖 > 本地编辑 > 底色）算，与 2D 的叉同一口径。 */
function rebuildBlockedLayer(): void {
  const T = THREE
  if (!T || !blockedGroup || !planeUnitGeo || !blockedMat) {
    return
  }
  clearInstancedGroup(blockedGroup)
  // 只遍历「有显式值」的集合：底色格默认 passable=1，不需要扫全图
  const blocked = new Set<string>()
  for (const [key, values] of baseByKey.value) {
    if (values.passable === 0) {
      blocked.add(key)
    }
  }
  for (const [key, values] of pendingRaw.value) {
    if (values.passable === 0) {
      blocked.add(key)
    } else {
      blocked.delete(key)
    }
  }
  for (const [key, cover] of overlayValues.value) {
    if (cover.passable === 0) {
      blocked.add(key)
    } else {
      blocked.delete(key)
    }
  }
  if (blocked.size === 0) {
    return
  }
  const mesh = new T.InstancedMesh(planeUnitGeo, blockedMat, blocked.size)
  const dummy = new T.Object3D()
  let index = 0
  for (const key of blocked) {
    const parts = key.split(':')
    const rowNo = Number(parts[0])
    const colNo = Number(parts[1])
    dummy.position.set(worldX(colNo), PICK_PLANE_Y + 0.01, worldZ(rowNo))
    dummy.rotation.set(-Math.PI / 2, 0, 0)
    dummy.scale.set(0.8, 0.8, 1)
    dummy.updateMatrix()
    mesh.setMatrixAt(index, dummy.matrix)
    index += 1
  }
  mesh.instanceMatrix.needsUpdate = true
  blockedGroup.add(mesh)
}

/** 建筑：按「状态 × 格类型」分组，高度用实例矩阵 scale.y 表达（4 万格也只多几次 draw call）。 */
function rebuildBuildings(): void {
  const T = THREE
  if (!T || !buildingGroup || !buildingBoxGeo) {
    return
  }
  clearInstancedGroup(buildingGroup)
  const buckets = new Map<string, { status: string; cellType: string; cells: Array<{ rowNo: number; colNo: number }> }>()
  for (const p of props.placements ?? []) {
    if (p.status !== 'INTACT' && p.status !== 'DESTROYED') {
      continue
    }
    for (const cell of p.cells ?? []) {
      if (cell.rowNo < 0 || cell.colNo < 0 || cell.rowNo >= rows.value || cell.colNo >= cols.value) {
        continue
      }
      const cellType = cell.cellType ?? DEFAULT_CELL_TYPE
      const key = p.status + '|' + cellType
      let bucket = buckets.get(key)
      if (!bucket) {
        bucket = { status: p.status, cellType, cells: [] }
        buckets.set(key, bucket)
      }
      bucket.cells.push({ rowNo: cell.rowNo, colNo: cell.colNo })
    }
  }
  const dummy = new T.Object3D()
  for (const bucket of buckets.values()) {
    const destroyed = bucket.status === 'DESTROYED'
    const height = destroyed ? BUILDING_HEIGHT_DESTROYED : BUILDING_HEIGHT_INTACT
    const mesh = new T.InstancedMesh(
      buildingBoxGeo,
      buildingMaterialFor(T, bucket.status, bucket.cellType),
      bucket.cells.length
    )
    bucket.cells.forEach((cell, index) => {
      dummy.position.set(worldX(cell.colNo), PICK_PLANE_Y + height / 2, worldZ(cell.rowNo))
      dummy.rotation.set(0, 0, 0)
      dummy.scale.set(1, height, 1)
      dummy.updateMatrix()
      mesh.setMatrixAt(index, dummy.matrix)
    })
    mesh.instanceMatrix.needsUpdate = true
    buildingGroup.add(mesh)
  }
  syncCellTextures()
}

/** 出入口 ▲：贴地三角形（白填 + 深色描边），与落位状态解耦（INTACT / DESTROYED 都画）。 */
function rebuildEntrances(): void {
  const T = THREE
  if (!T || !entranceGroup || !planeUnitGeo || !entranceMat) {
    return
  }
  clearInstancedGroup(entranceGroup)
  const cells = entranceCells.value
  if (cells.length === 0) {
    return
  }
  const mesh = new T.InstancedMesh(planeUnitGeo, entranceMat, cells.length)
  const dummy = new T.Object3D()
  cells.forEach((cell, index) => {
    dummy.position.set(worldX(cell.colNo), ENTRANCE_MARK_Y, worldZ(cell.rowNo))
    dummy.rotation.set(-Math.PI / 2, 0, 0)
    dummy.scale.set(0.66, 0.66, 1)
    dummy.updateMatrix()
    mesh.setMatrixAt(index, dummy.matrix)
  })
  mesh.instanceMatrix.needsUpdate = true
  entranceGroup.add(mesh)
}

/**
 * 图上角色：**立绘**（批次 172，与战役桌面视觉一致）+ 贴地菱形兜底。
 *
 * 三条口径：
 * 1. **立绘优先**：有 `portraitUrl` 就贴一张面向相机的 Sprite；贴图未到 / 失败静默降级成
 *    原来的「菱形 + 立柱」标记（不闪、不空白）。命中与「放 / 撤下 NPC」都不依赖立绘。
 * 2. **建筑格上抬**：角色与一栋生效落位（INTACT / DESTROYED）同格时，整组抬到建筑顶面，
 *    与战役桌面「棋子站在建筑上」同一观感——否则立绘会被建筑体块埋掉。
 * 3. 名字仍走悬停浮层（画布不常驻文字，避免 4 万格时糊成一片）。
 */
function rebuildNpcs(): void {
  const T = THREE
  if (!T || !npcGroup || !planeUnitGeo || !npcTowerGeo || !npcGroundMat || !npcTowerMat) {
    return
  }
  clearPlainGroup(npcGroup)
  let portraitCount = 0
  for (const mark of characterMarks.value) {
    const rowNo = mark.rowNo
    const colNo = mark.colNo
    if (rowNo === null || colNo === null) {
      continue
    }
    if (rowNo < 0 || colNo < 0 || rowNo >= rows.value || colNo >= cols.value) {
      continue
    }
    // 建筑格上抬：取该格所在生效落位的高度（与 rebuildBuildings 同一份常量）
    const occupied = placementCells.value.get(rowNo + ':' + colNo)
    const lift =
      occupied && (occupied.status === 'INTACT' || occupied.status === 'DESTROYED')
        ? occupied.status === 'DESTROYED'
          ? BUILDING_HEIGHT_DESTROYED
          : BUILDING_HEIGHT_INTACT
        : 0

    const group = new T.Group()
    group.position.set(worldX(colNo), PICK_PLANE_Y + lift, worldZ(rowNo))
    const diamond = new T.Mesh(planeUnitGeo, npcGroundMat)
    diamond.rotation.x = -Math.PI / 2
    diamond.scale.set(0.5, 0.5, 1)
    diamond.position.y = 0.006
    group.add(diamond)
    const tower = new T.Mesh(npcTowerGeo, npcTowerMat)
    tower.position.y = 0.22
    tower.rotation.y = Math.PI / 4
    group.add(tower)
    // 立绘：有 URL 且贴图已缓存时才挂（未到货的由回调触发一次重建）
    const url = (mark as { portraitUrl?: string | null }).portraitUrl
    if (url) {
      const texture = npcPortraitTextures.get(url)
      if (texture) {
        const sprite = new T.Sprite(
          new T.SpriteMaterial({ map: texture, transparent: true, depthWrite: false })
        )
        sprite.scale.set(NPC_PORTRAIT_SIZE, NPC_PORTRAIT_SIZE * NPC_PORTRAIT_ASPECT, 1)
        sprite.position.y = NPC_PORTRAIT_SIZE * NPC_PORTRAIT_ASPECT * 0.5
        group.add(sprite)
        portraitCount += 1
      } else {
        requestNpcPortrait(T, url)
      }
    }
    npcGroup.add(group)
  }
  if (npcPortraitCount.value !== portraitCount) {
    npcPortraitCount.value = portraitCount
  }
}

/** 立绘在场景里的宽度（世界单位；1 格 = 1 单位，留一点余量避免压到邻格）。 */
const NPC_PORTRAIT_SIZE = 0.82
/** 立绘宽高比：角色立绘是竖构图，高度按宽度乘这个系数。 */
const NPC_PORTRAIT_ASPECT = 1.6

/** 请求一张 NPC 立绘贴图（同一 URL 只发一次；到货后触发一次 NPC 层重建）。 */
function requestNpcPortrait(T: ThreeModule, url: string): void {
  if (npcPortraitPending.has(url)) {
    return
  }
  npcPortraitPending.add(url)
  const epoch = npcPortraitEpoch
  const loader = new T.TextureLoader()
  loader.load(
    url,
    (texture: ThreeTexture) => {
      npcPortraitPending.delete(url)
      if (epoch !== npcPortraitEpoch) {
        return
      }
      npcPortraitTextures.set(url, texture)
      rebuildNpcs()
      needsRender = true
    },
    undefined,
    () => {
      // 静默降级：保持「菱形 + 立柱」，不提示、不重试
      npcPortraitPending.delete(url)
    }
  )
}

/** 待保存改动：红框（与「已保存」一眼区分），只画 diff 里的格子。 */
function rebuildPendingLayer(): void {
  const T = THREE
  if (!T || !pendingGroup || !planeUnitGeo || !pendingMat) {
    return
  }
  clearInstancedGroup(pendingGroup)
  const diff = pendingCells.value
  if (diff.size === 0) {
    return
  }
  const mesh = new T.InstancedMesh(planeUnitGeo, pendingMat, diff.size)
  const dummy = new T.Object3D()
  let index = 0
  for (const patch of diff.values()) {
    dummy.position.set(worldX(patch.colNo), PICK_PLANE_Y + 0.02, worldZ(patch.rowNo))
    dummy.rotation.set(-Math.PI / 2, 0, 0)
    dummy.scale.set(CELL_BOX_WIDTH, CELL_BOX_DEPTH, 1)
    dummy.updateMatrix()
    mesh.setMatrixAt(index, dummy.matrix)
    index += 1
  }
  mesh.instanceMatrix.needsUpdate = true
  pendingGroup.add(mesh)
}

/** 选中的落位：紫色描边逐格铺。 */
function rebuildSelection(): void {
  const T = THREE
  if (!T || !selectionGroup || !planeUnitGeo || !selectionMat) {
    return
  }
  clearInstancedGroup(selectionGroup)
  const p = selectedPlacement.value
  const cells = p?.cells ?? []
  if (!p || cells.length === 0) {
    return
  }
  const mesh = new T.InstancedMesh(planeUnitGeo, selectionMat, cells.length)
  const dummy = new T.Object3D()
  cells.forEach((cell, index) => {
    dummy.position.set(worldX(cell.colNo), PICK_PLANE_Y + 0.032, worldZ(cell.rowNo))
    dummy.rotation.set(-Math.PI / 2, 0, 0)
    dummy.scale.set(0.96, 0.96, 1)
    dummy.updateMatrix()
    mesh.setMatrixAt(index, dummy.matrix)
  })
  mesh.instanceMatrix.needsUpdate = true
  selectionGroup.add(mesh)
}

/** 矩形填充预览：按格铺半透明蓝（被建筑占用的格不铺，与实际写入口径一致）。 */
function rebuildRectPreview(): void {
  const T = THREE
  if (!T || !rectGroup || !planeUnitGeo || !rectMat) {
    return
  }
  clearInstancedGroup(rectGroup)
  if (tool.value !== 'rect' || !dragging.value || !rectAnchor.value || !rectEnd.value) {
    return
  }
  const cells = rectCells(rectAnchor.value, rectEnd.value).filter((c) => !isOccupied(c.row, c.col))
  if (cells.length === 0) {
    return
  }
  const mesh = new T.InstancedMesh(planeUnitGeo, rectMat, cells.length)
  const dummy = new T.Object3D()
  cells.forEach((cell, index) => {
    dummy.position.set(worldX(cell.col), PICK_PLANE_Y + 0.026, worldZ(cell.row))
    dummy.rotation.set(-Math.PI / 2, 0, 0)
    dummy.scale.set(0.9, 0.9, 1)
    dummy.updateMatrix()
    mesh.setMatrixAt(index, dummy.matrix)
  })
  mesh.instanceMatrix.needsUpdate = true
  rectGroup.add(mesh)
}

/** 摆放建筑预览：绿 = 可放、红 = 越界 / 压到完好落位。 */
function rebuildPlacePreview(): void {
  const T = THREE
  if (!T || !placeGroup || !planeUnitGeo || !placeOkMat || !placeBadMat) {
    return
  }
  clearInstancedGroup(placeGroup)
  const preview = placePreview.value
  const shape = props.placeShape
  if (tool.value !== 'place' || !preview || !shape) {
    return
  }
  const material = preview.ok ? placeOkMat : placeBadMat
  const cells: Array<{ rowNo: number; colNo: number }> = []
  for (const cell of shape.cells) {
    const rowNo = preview.originRow + cell.rowNo
    const colNo = preview.originCol + cell.colNo
    if (rowNo < 0 || colNo < 0 || rowNo >= rows.value || colNo >= cols.value) {
      continue
    }
    cells.push({ rowNo, colNo })
  }
  if (cells.length === 0) {
    return
  }
  const mesh = new T.InstancedMesh(planeUnitGeo, material, cells.length)
  const dummy = new T.Object3D()
  cells.forEach((cell, index) => {
    dummy.position.set(worldX(cell.colNo), PICK_PLANE_Y + 0.03, worldZ(cell.rowNo))
    dummy.rotation.set(-Math.PI / 2, 0, 0)
    dummy.scale.set(0.9, 0.9, 1)
    dummy.updateMatrix()
    mesh.setMatrixAt(index, dummy.matrix)
  })
  mesh.instanceMatrix.needsUpdate = true
  placeGroup.add(mesh)
}

/** 悬停高亮：单个平面移来移去，不重建任何层。 */
function updateHoverVisual(): void {
  if (!hoverMesh) {
    return
  }
  const h = hover.value
  if (!h) {
    hoverMesh.visible = false
    needsRender = true
    return
  }
  hoverMesh.visible = true
  hoverMesh.position.set(worldX(h.col), PICK_PLANE_Y + 0.04, worldZ(h.row))
  needsRender = true
}

/** 选中「被占用格」的警示描边。 */
function updateSelectedCellVisual(): void {
  if (!selectedCellMesh) {
    return
  }
  const c = selectedCell.value
  if (!c) {
    selectedCellMesh.visible = false
    needsRender = true
    return
  }
  selectedCellMesh.visible = true
  selectedCellMesh.position.set(worldX(c.col), PICK_PLANE_Y + 0.036, worldZ(c.row))
  needsRender = true
}

/** 全量重建（尺寸 / 服务端数据 / 字典到货时才走；笔刷拖动只走增量层）。 */
function rebuildAll3d(): void {
  if (!THREE) {
    return
  }
  rebuildGround()
  rebuildEditedLayer()
  rebuildBlockedLayer()
  rebuildBuildings()
  rebuildEntrances()
  rebuildNpcs()
  rebuildPendingLayer()
  rebuildSelection()
  rebuildRectPreview()
  rebuildPlacePreview()
  updateHoverVisual()
  updateSelectedCellVisual()
  needsRender = true
}

// ---------- 相机 / 渲染循环 ----------

/** 相机对准整张图（按图大小算距离；旋转 / 缩放都只是改这个距离与角度）。 */
/** 批次 172：视角中心（空格 / 中键拖拽平移改这两个值；与战役桌面同一口径）。 */
let focusX = 0
let focusZ = 0

function fitCamera(): void {
  const cam = camera
  if (!cam) {
    return
  }
  const span = Math.max(cols.value, rows.value, 1)
  const distance = (span * 1.35) / zoom.value
  cam.position.set(
    focusX + distance * Math.cos(pitch.value) * Math.sin(yaw.value),
    distance * Math.sin(pitch.value),
    focusZ + distance * Math.cos(pitch.value) * Math.cos(yaw.value)
  )
  cam.lookAt(focusX, 0, focusZ)
  // 批次 172 标尺：模板不追踪模块级 let，这里显式写进 ref
  const focusText = Math.round(focusX * 1000) / 1000 + ',' + Math.round(focusZ * 1000) / 1000
  if (cameraFocusText.value !== focusText) {
    cameraFocusText.value = focusText
  }
  centersDirty = true
  needsRender = true
}

/** 尺寸变化：重设 drawing buffer 与相机 aspect。 */
function resize(): void {
  const host = viewportRef.value
  const canvas = canvasRef.value
  if (!host || !canvas || !renderer || !camera) {
    return
  }
  const width = Math.max(1, Math.round(host.clientWidth))
  const height = Math.max(1, Math.round(host.clientHeight))
  renderer.setSize(width, height, false)
  canvas.style.width = width + 'px'
  canvas.style.height = height + 'px'
  camera.aspect = width / height
  camera.updateProjectionMatrix()
  viewW.value = width
  viewH.value = height
  centersDirty = true
  needsRender = true
}

/** 把格心投影到 canvas CSS 像素（浮层定位 / 标尺发布共用）。 */
function projectCellScreen(
  canvas: HTMLCanvasElement,
  rowNo: number,
  colNo: number
): { x: number; y: number } | null {
  if (!THREE || !camera || !projectionPoint) {
    return null
  }
  const rect = canvas.getBoundingClientRect()
  if (rect.width <= 0 || rect.height <= 0) {
    return null
  }
  projectionPoint.set(worldX(colNo), PICK_PLANE_Y, worldZ(rowNo)).project(camera)
  return {
    x: (projectionPoint.x + 1) * 0.5 * rect.width,
    y: (1 - projectionPoint.y) * 0.5 * rect.height
  }
}

/**
 * 发布格心投影标尺 data-cell-centers（row-major、空格分隔的 "x,y" CSS 像素）。
 * 3D 是透视投影，2D 那套线性公式不成立；冒烟靠这份只读标尺点格。
 */
function publishCellCenters(canvas: HTMLCanvasElement): void {
  const T = THREE
  const cam = camera
  if (!T || !cam || !projectionPoint) {
    if (cellCentersText.value !== '') {
      cellCentersText.value = ''
    }
    return
  }
  const rowCount = rows.value
  const colCount = cols.value
  const total = rowCount * colCount
  if (total <= 0 || total > MAX_PUBLISHED_CELL_CENTERS) {
    if (cellCentersText.value !== '') {
      cellCentersText.value = ''
    }
    return
  }
  const rect = canvas.getBoundingClientRect()
  if (rect.width <= 0 || rect.height <= 0) {
    return
  }
  const parts: string[] = []
  for (let rowNo = 0; rowNo < rowCount; rowNo++) {
    for (let colNo = 0; colNo < colCount; colNo++) {
      projectionPoint.set(worldX(colNo), PICK_PLANE_Y, worldZ(rowNo)).project(cam)
      const x = Math.round((projectionPoint.x + 1) * 0.5 * rect.width)
      const y = Math.round((1 - projectionPoint.y) * 0.5 * rect.height)
      parts.push(x + ',' + y)
    }
  }
  cellCentersText.value = parts.join(' ')
}

/** 更新悬停 / 选中格在屏幕上的像素位置（浮层跟着相机走）。 */
function publishScreenPositions(canvas: HTMLCanvasElement): void {
  const h = hover.value
  hoverScreen.value = h ? projectCellScreen(canvas, h.row, h.col) : null
  const c = selectedCell.value
  selectedScreen.value = c ? projectCellScreen(canvas, c.row, c.col) : null
}

function renderFrame(): void {
  if (!renderer || !scene || !camera) {
    return
  }
  const canvas = canvasRef.value
  if (!canvas) {
    return
  }
  renderer.render(scene, camera)
  if (!threeReady.value) {
    threeReady.value = true
  }
  if (centersDirty) {
    centersDirty = false
    publishCellCenters(canvas)
  }
  publishScreenPositions(canvas)
}

function tick(): void {
  rafId = requestAnimationFrame(tick)
  if (!needsRender) {
    return
  }
  needsRender = false
  renderFrame()
}

// ---------- 指针交互：右键 / 中键旋转、滚轮缩放、左键执行工具 ----------

let rotatingPointer = false
let lastPointerX = 0
let lastPointerY = 0

// 平移标志在 `canvasCursor` 之前声明（computed 要读它）。

function onKeyDown(event: KeyboardEvent): void {
  if (event.code === 'Space' || event.key === ' ') {
    spaceDown.value = true
    // 焦点不在输入框里时，空格会**滚动页面**（浏览器默认行为）：
    // 一旦页面滚动，「按住空格再拖」拖到的就不是原来的位置了（实测会把画布拖出视口）。
    // 所以只在非输入态拦掉滚动；输入框里打字仍要能出空格。
    if (!isTextEntry(event.target)) {
      event.preventDefault()
    }
  }
}

/**
 * 焦点是否在可输入元素里（输入框 / 文本域 / 内容可编辑）。
 * 空格在这类元素里是**字符**，不是快捷键，必须放行。
 */
function isTextEntry(target: EventTarget | null): boolean {
  const el = target as HTMLElement | null
  if (!el) {
    return false
  }
  const tag = el.tagName
  return tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || el.isContentEditable === true
}

function onKeyUp(event: KeyboardEvent): void {
  if (event.code === 'Space' || event.key === ' ') {
    spaceDown.value = false
  }
}

/** 平移一格屏幕像素对应的世界位移（随缩放同步，拖动手感一致）。 */
function panBy(dx: number, dy: number): void {
  const span = Math.max(cols.value, rows.value, 1)
  const rect = canvasRef.value?.getBoundingClientRect()
  const width = Math.max(1, rect?.width ?? 800)
  const rate = span / width / zoom.value
  focusX -= dx * rate * Math.cos(yaw.value)
  focusZ += dx * rate * Math.sin(yaw.value)
  focusZ -= dy * rate * Math.sin(pitch.value)
  fitCamera()
}

/** 事件坐标 → 格子：射线打「拾取平面」，命中点反算行列（3D 没有线性格心公式）。 */
function cellFromEvent(event: PointerEvent): { row: number; col: number } | null {
  const canvas = canvasRef.value
  const cam = camera
  const rc = raycaster
  const p = pointer
  if (!canvas || !cam || !rc || !p || !pickPlane) {
    return null
  }
  const rect = canvas.getBoundingClientRect()
  if (rect.width <= 0 || rect.height <= 0) {
    return null
  }
  // 相机世界矩阵平时由 renderer.render 刷新；用户在**首帧之前**点画布的极端情况下
  // 矩阵还可能是旧的（射线全偏），这里手动刷一次。three 的 shim 没声明 updateMatrixWorld，
  // 所以按运行时能力做可选调用（组件无法改 three-shim.d.ts，只能新建本文件）。
  const updatable = cam as unknown as { updateMatrixWorld?: (force?: boolean) => void }
  updatable.updateMatrixWorld?.(true)
  p.x = ((event.clientX - rect.left) / rect.width) * 2 - 1
  p.y = -((event.clientY - rect.top) / rect.height) * 2 + 1
  rc.setFromCamera(p, cam)
  const hits = rc.intersectObjects([pickPlane], false)
  if (hits.length === 0) {
    return null
  }
  // 本仓库 three 的 shim 只声明了 { object, distance }；真实 API 还带 point，这里按运行时取用
  const hit = hits[0] as unknown as { point?: { x: number; z: number } }
  const point = hit.point
  if (!point) {
    return null
  }
  const colNo = Math.floor(point.x + cols.value / 2)
  const rowNo = Math.floor(point.z + rows.value / 2)
  if (rowNo < 0 || colNo < 0 || rowNo >= rows.value || colNo >= cols.value) {
    return null
  }
  return { row: rowNo, col: colNo }
}

/** 悬停 / 摆放预览联动（统一入口，避免每个事件各写一遍）。 */
function syncHover(): void {
  updateHoverVisual()
  if (tool.value === 'place') {
    rebuildPlacePreview()
  }
  needsRender = true
}

function onPointerDown(event: PointerEvent): void {
  const canvas = canvasRef.value
  if (!canvas) {
    return
  }
  // 暂停：中键拖动 = 平移（批次 172）；右键 = 旋转
  if (event.button === 1) {
    event.preventDefault()
    panningPointer.value = true
    rotating.value = true
    lastPointerX = event.clientX
    lastPointerY = event.clientY
    try {
      canvas.setPointerCapture(event.pointerId)
    } catch {
      // 某些浏览器 / 测试环境不支持指针捕获：不影响后续事件
    }
    return
  }
  // 右键：拖拽旋转相机（顺带把浏览器右键菜单挡掉）
  if (event.button === 2) {
    event.preventDefault()
    rotatingPointer = true
    rotating.value = true
    lastPointerX = event.clientX
    lastPointerY = event.clientY
    try {
      canvas.setPointerCapture(event.pointerId)
    } catch {
      // 同上
    }
    return
  }
  // 空格 + 左键：平移视角（不进入任何绘画工具分支）
  if (event.button === 0 && spaceDown.value) {
    event.preventDefault()
    panningPointer.value = true
    lastPointerX = event.clientX
    lastPointerY = event.clientY
    try {
      canvas.setPointerCapture(event.pointerId)
    } catch {
      // 同上
    }
    return
  }
  if (event.button !== 0) {
    return
  }
  const pos = cellFromEvent(event)
  if (!pos) {
    return
  }
  hover.value = pos
  localHint.value = ''
  syncHover()

  // 「摆放建筑」先走它自己的预校验：点在**被占用的格子**上是合法试探，
  // 必须照旧给出「越界 40004 / 与完好落位重叠 40905」的提示（别被下面的占用格分支抢走）。
  if (tool.value === 'place') {
    placeAt(pos.row, pos.col)
    return
  }

  // 「放 NPC」：点了就回传坐标（判定全在服务端）。地图编辑期不判建筑出入口、不扣体力，
  // 所以这里**不受占用格分支影响**：点到建筑格 / 建筑内也照常回传。
  if (tool.value === 'npc') {
    emit('npcCell', { rowNo: pos.row, colNo: pos.col })
    return
  }

  // 批次 172「撤下 NPC」：点到那一格上的角色 → 回传它的 characterId，由父层弹二次确认并调离场端点。
  // 点空格给出提示（不静默失败）；判定（谁在图上）仍以后端为准。
  if (tool.value === 'npcRemove') {
    const target = characterMarks.value.find(
      (m) => m.rowNo === pos.row && m.colNo === pos.col
    )
    if (target) {
      emit('npcRemove', { characterId: target.characterId })
    } else {
      localHint.value = '这一格没有已放置的 NPC。要用「撤下 NPC」请点在角色立绘所在的格子上。'
      needsRender = true
    }
    return
  }

  // 被生效落位占用的格子：**任何工具下都不写地图格**（后端整批 40908），顺手选中给出逐格动作。
  if (isOccupied(pos.row, pos.col)) {
    selectOccupiedCell(pos.row, pos.col)
    return
  }
  if (selectedCell.value) {
    selectedCell.value = null
    updateSelectedCellVisual()
  }

  if (tool.value === 'select') {
    selectAt(pos.row, pos.col)
    return
  }

  // 笔刷 / 擦除 / 矩形：按住左键拖拽
  dragging.value = true
  try {
    canvas.setPointerCapture(event.pointerId)
  } catch {
    // 同上的兼容处理
  }
  if (tool.value === 'rect') {
    rectAnchor.value = pos
    rectEnd.value = pos
    rebuildRectPreview()
    needsRender = true
    return
  }
  lastPaint.value = pos
  paintMany([pos], tool.value === 'erase' ? 'erase' : 'brush')
  needsRender = true
}

function onPointerMove(event: PointerEvent): void {
  if (panningPointer.value) {
    const dx = event.clientX - lastPointerX
    const dy = event.clientY - lastPointerY
    lastPointerX = event.clientX
    lastPointerY = event.clientY
    panBy(dx, dy)
    return
  }
  if (rotatingPointer) {
    const dx = event.clientX - lastPointerX
    const dy = event.clientY - lastPointerY
    lastPointerX = event.clientX
    lastPointerY = event.clientY
    yaw.value -= dx * 0.01
    pitch.value = Math.min(Math.PI / 2.2, Math.max(0.18, pitch.value + dy * 0.008))
    fitCamera()
    return
  }
  const pos = cellFromEvent(event)
  if (!pos) {
    if (hover.value) {
      hover.value = null
      syncHover()
    }
    return
  }
  const moved = !hover.value || hover.value.row !== pos.row || hover.value.col !== pos.col
  if (moved) {
    hover.value = pos
    syncHover()
  }
  if (!dragging.value) {
    return
  }
  if (tool.value === 'rect') {
    if (!rectEnd.value || rectEnd.value.row !== pos.row || rectEnd.value.col !== pos.col) {
      rectEnd.value = pos
      rebuildRectPreview()
      needsRender = true
    }
    return
  }
  if (tool.value === 'brush' || tool.value === 'erase') {
    const from = lastPaint.value ?? pos
    lastPaint.value = pos
    paintMany(lineCells(from, pos), tool.value === 'erase' ? 'erase' : 'brush')
    needsRender = true
  }
}

function onPointerLeave(): void {
  // 拖动 / 旋转有指针捕获，离开画布不应清悬停（否则拖到边缘会闪）
  if (dragging.value || rotatingPointer) {
    return
  }
  if (hover.value) {
    hover.value = null
    syncHover()
  }
}

function onPointerUp(event: PointerEvent): void {
  const canvas = canvasRef.value
  if (event.button === 2 || event.button === 1) {
    if (rotatingPointer) {
      rotatingPointer = false
      rotating.value = false
      if (canvas) {
        try {
          canvas.releasePointerCapture(event.pointerId)
        } catch {
          // 忽略：捕获可能已被浏览器自动释放
        }
      }
      needsRender = true
    }
    return
  }
  if (event.button !== 0) {
    return
  }
  if (dragging.value) {
    finishDrag()
    if (canvas) {
      try {
        canvas.releasePointerCapture(event.pointerId)
      } catch {
        // 忽略
      }
    }
  }
}

/** 结束一次左键拖拽：矩形在这里一次性落笔（松开才写，与 2D 一致）。 */
function finishDrag(): void {
  if (tool.value === 'rect' && dragging.value && rectAnchor.value && rectEnd.value) {
    paintMany(rectCells(rectAnchor.value, rectEnd.value), 'brush')
  }
  dragging.value = false
  lastPaint.value = null
  rectAnchor.value = null
  rectEnd.value = null
  rebuildRectPreview()
  needsRender = true
}

/** 窗口级 pointerup 兜底：拖到画布外再松手也能收口（与 2D 的 window mouseup 同一用途）。 */
function onWindowPointerUp(): void {
  if (dragging.value) {
    finishDrag()
  }
  if (panningPointer.value) {
    panningPointer.value = false
    rotating.value = false
    needsRender = true
  }
  if (rotatingPointer) {
    rotatingPointer = false
    rotating.value = false
    needsRender = true
  }
}

function onWheel(event: WheelEvent): void {
  event.preventDefault()
  const factor = event.deltaY > 0 ? 0.92 : 1.08
  zoom.value = Math.min(3, Math.max(0.35, zoom.value * factor))
  fitCamera()
}

/** 画布内禁止浏览器右键菜单（右键是相机旋转）。 */
function onContextMenu(event: Event): void {
  event.preventDefault()
}

// ---------- 生命周期 ----------

/** 视口可能是后来才出现的（地图数据到位前整块是 el-empty），拿到元素就挂尺寸监听。 */
function observeViewport(el: HTMLDivElement | null): void {
  if (!el || resizeObserver || typeof ResizeObserver === 'undefined') {
    return
  }
  resizeObserver = new ResizeObserver(() => resize())
  resizeObserver.observe(el)
}

function fail(message: string): void {
  webglFailed.value = true
  errorText.value = message
  threeReady.value = false
}

async function init(): Promise<void> {
  if (initStarted || renderer || webglFailed.value) {
    return
  }
  const canvas = canvasRef.value
  const host = viewportRef.value
  if (!canvas || !host) {
    return
  }
  initStarted = true
  let T: ThreeModule
  try {
    T = await import('three')
  } catch (e) {
    fail('3D 渲染库加载失败：' + (e instanceof Error ? e.message : String(e)))
    return
  }
  if (unmounted) {
    return
  }
  try {
    renderer = new T.WebGLRenderer({ canvas, antialias: true, alpha: false })
  } catch (e) {
    // 没有 WebGL2 / 上下文被禁用 → 让页面回退到 2D
    fail('本机不能创建 WebGL 上下文：' + (e instanceof Error ? e.message : String(e)))
    return
  }
  if (unmounted) {
    renderer.dispose()
    renderer = null
    return
  }
  THREE = T
  renderer.setPixelRatio(Math.min(2, window.devicePixelRatio || 1))
  renderer.setClearColor(COLOR_BG, 1)

  scene = new T.Scene()
  camera = new T.PerspectiveCamera(45, 1, 0.1, 5000)
  raycaster = new T.Raycaster()
  pointer = new T.Vector2()

  const ambient = new T.AmbientLight(0xffffff, 0.85)
  const direction = new T.DirectionalLight(0xffffff, 0.7)
  direction.position.set(6, 12, 8)
  scene.add(ambient, direction)

  createSharedResources(T)
  createGroups(T)
  resize()
  fitCamera()
  rebuildAll3d()

  observeViewport(host)
  rafId = requestAnimationFrame(tick)
}

function disposeAll3dResources(): void {
  for (const geometry of sharedGeometries) {
    geometry.dispose()
  }
  sharedGeometries.length = 0
  for (const texture of overlayTextures) {
    texture.dispose()
  }
  overlayTextures.length = 0
  cellTextureEpoch += 1
  for (const texture of cellTextures.values()) {
    texture.dispose()
  }
  cellTextures.clear()
  pendingCellTextures.clear()
  for (const material of cellMaterials.values()) {
    material.dispose()
  }
  cellMaterials.clear()
  for (const material of buildingMaterials.values()) {
    material.dispose()
  }
  buildingMaterials.clear()
  for (const material of overlayMaterials) {
    material.dispose()
  }
  overlayMaterials.length = 0
  materialTargets.clear()
  textureReadyCount.value = 0
  cellCentersText.value = ''
}

function teardown(): void {
  unmounted = true
  threeReady.value = false
  hoverScreen.value = null
  selectedScreen.value = null
  if (rafId) {
    cancelAnimationFrame(rafId)
    rafId = 0
  }
  resizeObserver?.disconnect()
  resizeObserver = null
  scene?.clear()
  renderer?.dispose()
  renderer = null
  scene = null
  camera = null
  raycaster = null
  pointer = null
  THREE = null
  groundGroup = null
  editedGroup = null
  blockedGroup = null
  buildingGroup = null
  entranceGroup = null
  npcGroup = null
  pendingGroup = null
  selectionGroup = null
  rectGroup = null
  placeGroup = null
  hoverMesh = null
  selectedCellMesh = null
  pickPlane = null
  pickMaterial = null
  hoverMat = null
  pendingMat = null
  selectionMat = null
  selectedCellMat = null
  blockedMat = null
  rectMat = null
  placeOkMat = null
  placeBadMat = null
  entranceMat = null
  npcGroundMat = null
  npcTowerMat = null
  projectionPoint = null
  cellBoxGeo = null
  buildingBoxGeo = null
  planeUnitGeo = null
  npcTowerGeo = null
  disposeAll3dResources()
}

onMounted(() => {
  // 格类型图片（与字典同一个「进页面拉一次」的时机；失败静默降级为字典色）
  void cellImages.load()
  window.addEventListener('pointerup', onWindowPointerUp)
  // 批次 172：空格 = 平移修饰键（只标状态，不拦默认行为）
  window.addEventListener('keydown', onKeyDown)
  window.addEventListener('keyup', onKeyUp)
  observeViewport(viewportRef.value)
  void init()
})

onBeforeUnmount(() => {
  window.removeEventListener('pointerup', onWindowPointerUp)
  window.removeEventListener('keydown', onKeyDown)
  window.removeEventListener('keyup', onKeyUp)
  teardown()
})

// ---------- watchers：数据变化 → 重建对应图层 ----------

watch(pendingCells, (next) => {
  emit('update:pending', new Map(next))
  rebuildEditedLayer()
  rebuildBlockedLayer()
  rebuildPendingLayer()
})

watch(hasGrid, () => {
  needsRender = true
  rebuildAll3d()
})

// 地图尺寸变化：相机重新对准整张图，并重建全部图层
watch([rows, cols], () => {
  fitCamera()
  rebuildAll3d()
})

watch(
  () => props.cells,
  () => {
    // 服务端值刷新（保存后重新拉取）＝本地待保存集合清零
    clearPending()
    rebuildAll3d()
  }
)

watch(
  () => props.placements,
  () => {
    // 落位一变，「占用格」集合就变了：把待保存集合里刚被占用的格子移出（否则保存整批 40908）
    dropOccupiedPending()
    rebuildBuildings()
    rebuildEntrances()
    rebuildBlockedLayer()
    rebuildSelection()
    rebuildPlacePreview()
    needsRender = true
  },
  { deep: true }
)

watch(
  () => props.characters,
  () => {
    rebuildNpcs()
    needsRender = true
  },
  { deep: true }
)

watch(tool, () => {
  localHint.value = ''
  rebuildRectPreview()
  rebuildPlacePreview()
  needsRender = true
})

watch(selectedId, () => {
  rebuildSelection()
  needsRender = true
})

watch(selectedCell, () => {
  updateSelectedCellVisual()
})

watch(
  () => props.placeShape,
  () => {
    localHint.value = ''
    rebuildPlacePreview()
    needsRender = true
  },
  { deep: true }
)

watch(
  () => dict.state.loaded,
  () => {
    // 字典是异步到的：颜色会变，整组换掉地面 / 建筑材质后重建（只发生一次）
    resetTypeMaterials()
    rebuildAll3d()
  }
)

/**
 * 批次 134 / D158：格类型图片是异步到的（每张到货 revision +1）。
 * 这里**不重建场景**（贴图到货只是换一张 map），只把已缓存贴图就地贴到材质上，
 * 再对还没缓存的类型发起加载。
 */
watch(
  () => cellImages.state.revision,
  () => {
    syncCellTextures()
  }
)

watch(
  [canvasRef, viewportRef],
  () => {
    observeViewport(viewportRef.value)
    if (canvasRef.value && viewportRef.value) {
      resize()
      void init()
    }
  },
  { flush: 'post' }
)

/** 工具箱提示：摆放建筑时显示「已载入哪栋」/「还没选」——写成 computed 避免模板里拼字符串。 */
const placeShapeHint = computed(() => {
  const shape = props.placeShape
  if (!shape) {
    return '还没选建筑：先在上方「选建筑 → 点画布定左上角」下拉里选一栋我名下已启用的建筑'
  }
  return '已载入「' + shape.label + '」（' + shape.cells.length +
    ' 格）：点画布定左上角；绿框可放、红框 = 越界或压到完好落位'
})

/** data-hover-cell 的取值（"row,col" 或空串）。 */
const hoverCellText = computed(() => {
  const h = hover.value
  return h ? h.row + ',' + h.col : ''
})

/**
 * 批次 172：相机标尺（只读，供真浏览器判据读）。
 *
 * `focus` 必须用响应式来源：`focusX/focusZ` 是模块级 let，模板不会追踪它们，
 * 所以这里把「最近一次 fitCamera 时的中心」记进一个 ref。
 */
const cameraFocusText = ref('0,0')
/** 已经画出立绘的 NPC 数量（立绘贴图到货后才计入；供判据区分「有立绘」与「只有兜底标记」）。 */
const npcPortraitCount = ref(0)

/** 图例右侧的格数文案（与 2D 版文案一致）。 */
const gridSizeText = computed(() =>
  hasGrid.value ? cols.value + ' × ' + rows.value + ' = ' + cols.value * rows.value + ' 格' : '0 格'
)

defineExpose({ clearPending, setTool, select: selectPlacement, paintCell })
</script>

<template>
  <div
    class="editor"
    :data-row-count="rows"
    :data-col-count="cols"
    :data-three-ready="threeReady ? '1' : '0'"
    :data-cell-texture-ready="textureReadyCount"
  >
    <div class="toolbar">
      <el-radio-group v-model="tool" size="small">
        <el-radio-button value="brush">画笔</el-radio-button>
        <el-radio-button value="erase">擦除</el-radio-button>
        <el-radio-button value="rect">矩形填充</el-radio-button>
        <el-radio-button value="place">摆放建筑</el-radio-button>
        <el-radio-button value="npc">放 NPC</el-radio-button>
        <!-- 批次 172：在画布上直接把已放置的 NPC 撤下（点角色即可，父层弹二次确认） -->
        <el-radio-button value="npcRemove" data-testid="editor-tool-npc-remove">撤下 NPC</el-radio-button>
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
        <!-- 批次 61（契约 §62.1 第 4 条）：消耗不再手工填，按「基础数据维护 → 格类型体力」自动带入 -->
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
        {{ placeShapeHint }}
      </el-text>
      <el-text v-else-if="tool === 'npc'" size="small" type="info" data-testid="map-npc-tool-hint">
        「放 NPC」：在上方下拉选一个我名下的 NPC，再点画布放位 / 移动；地图编辑期不扣体力、不判建筑出入口（只判越界 / 不可通行 / 同格占用 / 跨图唯一），判定全在服务端
      </el-text>
      <el-text v-else size="small" type="info">
        点落位格子选中：整栋给「摧毁 / 撤下」（已摧毁的还有「整体复原」），被建筑占用的那一格给「变成废墟 / 恢复原状」
      </el-text>

      <span class="spacer" />
      <span class="size-box">
        <el-text size="small" type="info">视图缩放</el-text>
        <el-slider v-model="zoomPercent" :min="35" :max="300" :step="5" class="slider" />
        <el-text size="small" class="mono">{{ zoomPercent }}%</el-text>
        <el-button size="small" :type="zoomPercent !== 100 ? 'primary' : 'default'" @click="resetView">适配视图</el-button>
      </span>
      <el-text size="small" type="info" class="size-note">
        3D 操作：右键 / 中键拖拽旋转相机 · 滚轮缩放 · 左键执行当前工具（画笔 / 擦除 / 矩形可按住左键拖拽）
      </el-text>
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
        {{ gridSizeText }}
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
        <div ref="viewportRef" class="viewport" data-testid="map-editor-viewport">
          <canvas
            ref="canvasRef"
            class="canvas"
            data-testid="map-editor-canvas"
            :data-row-count="rows"
            :data-col-count="cols"
            :data-three-ready="threeReady ? '1' : '0'"
            :data-cell-texture-ready="textureReadyCount"
            :data-tool="tool"
            :data-hover-cell="hoverCellText"
            :data-cell-centers="cellCentersText"
            :data-entrance-cells="entranceCellCount"
            :data-building-cells="buildingCellCount"
            :data-zoom="zoom"
            :data-focus="cameraFocusText"
            :data-npc-portrait-count="npcPortraitCount"
            :style="{ cursor: canvasCursor }"
            @pointerdown="onPointerDown"
            @pointermove="onPointerMove"
            @pointerup="onPointerUp"
            @pointercancel="onPointerUp"
            @pointerleave="onPointerLeave"
            @wheel="onWheel"
            @contextmenu="onContextMenu"
          />
          <div v-if="webglFailed" class="fallback-hint" data-testid="map-editor-3d-fallback">
            3D 编辑器不可用（{{ errorText }}）。请让页面降级回 2D 平面编辑器。
          </div>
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
          <div v-if="hoverInfo.placement && hoverInfo.placement.buildingName" class="line wrap">
            建筑：{{ hoverInfo.placement.buildingName }}
          </div>
          <div v-if="hoverInfo.placement && hoverInfo.placement.buildingDesc" class="line wrap muted">
            说明：{{ hoverInfo.placement.buildingDesc }}
          </div>
        </div>

        <!-- §13.5 逐格操作浮层：跟着选中的格走，贴边自动翻侧 -->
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
/* ▲ 出入口：白填 + 深色描边的三角形 */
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
/* 3D 视口：固定高度、不滚动（平移由相机负责）；保留 2D 版的 .viewport 类名便于旧选择器兜底 */
.viewport {
  position: relative;
  height: 620px;
  overflow: hidden;
  border: 1px solid var(--el-border-color);
  border-radius: 4px;
  background: var(--el-fill-color-blank);
}
.canvas {
  display: block;
  width: 100%;
  height: 100%;
  touch-action: none;
}
.fallback-hint {
  position: absolute;
  inset: 38% 12% auto 12%;
  padding: 14px 18px;
  border: 1px solid #f59e0b;
  border-radius: 6px;
  background: rgba(254, 243, 199, 0.96);
  color: #92400e;
  font-size: 13px;
  text-align: center;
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
