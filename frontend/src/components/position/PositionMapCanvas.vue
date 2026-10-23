<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { dict } from '../../stores/dict'
import type { PositionMapCellView, PositionMapDetailView, PositionPlacementCellView } from '../../api/types'

/**
 * 站位面板的**只读地图画布**（`docs/接口契约.md` **§33.2 / §33.4**，批次 26 · D16；
 * 批次 37 / D63 把「一格一个 `<button>`」改成 **canvas 2D 绘制**）。
 *
 * 三条纪律（都是契约原文，别在这里加编辑器能力）：
 * 1. **只读**：没有画笔、没有拖拽、没有编辑动作——只有「点一格」这一个交互（选目标格）；
 * 2. **生效落位覆盖地形**：`T_MAP_CELL` 与落位物化格是两份并列数据，服务端不合并（§33.3 /
 *    跨表决策 29），所以这里按 `placements` 覆盖 `cells` 的口径画；`REMOVED` 落位后端根本不返回；
 * 3. **配色走字典**：格子底色取 `dict.color('MAP_CELL_TYPE', ...)`，不在组件里写死枚举色；
 *    出入口 ▲、不可通行 ✕、移动消耗数字、当前站位 ◆ 都是**标记**，不改变底色。
 *
 * ## 为什么是 canvas（批次 37 / D63）
 *
 * 地图上限 200×200 = 40000 格；一 DOM 节点一格会生成约 4 万个节点（D48 探针实测 40,008 节点 /
 * 建 219ms + 布局 324ms / JS 堆 1.93MB）。改成 canvas 后 **DOM 与图大小无关**：
 * 根 wrap 内只有 `canvas` + 图例，元素节点数固定（≤ 15），没有任何 `<button>`。
 *
 * ## 尺寸的三层口径（D63 的硬要求，点击换算必须用同一套）
 *
 * - **逻辑坐标（logical px）**：`GAP=1`、`PAD=2`、格子 `cellSize`（18~30）；第 c 列左缘 =
 *   `PAD + c*(cellSize+GAP)`。`data-cell-size / data-gap / data-pad` 暴露的都是**逻辑值**。
 * - **CSS 尺寸** = 逻辑尺寸 × `scale`：`scale = min(1, 4096/逻辑宽, 4096/逻辑高)`——大图按比例缩小，
 *   保证 `canvas` 每边 ≤ 4096 px；`data-scale` 就是这个值（≤ 200 的图恒为 1）。
 *   点击换算：`逻辑 = (clientX - rect.left) / scale`，再按 `PAD / GAP / cellSize` 反算行列。
 * - **后备存储（attr 像素）** = CSS 尺寸 × `backingRatio`（dpr 与单边 ≤4096 / 像素预算三重夹取）；
 *   `ctx.setTransform(scale*backingRatio)` 后**所有绘制都用逻辑坐标**，所以像素断言只需
 *   `逻辑坐标 × canvas.width / 逻辑宽` 就能落到正确像素（见冒烟 `b26CanvasPixel`）。
 *
 * 逐格 `title` 退化：canvas 不再有逐格 DOM，所以 hover 提示改为**一个** `aria-label` 概括
 * （行×列 + 交互 + 当前站位标记）；逐格明细（类型 / 通行 / 消耗 / 落位状态）不再逐格可读——
 * 这是本批次付出的可读性代价，记入契约实现的效力边界。
 *
 * 叠放顺序（与旧实现一致）：落位覆盖（半透明底 + 状态描边）→ 废墟斜纹 → 出入口 ▲ / 不可通行叉 /
 * 移动消耗 → 当前站位（红色描边 + ◆）。当前站位画在最上面，保证一眼能看到"我在哪"。
 */

const props = defineProps<{
  /** 面板数据（`GET .../position/maps/{mapId}` 的整包；`null` 时画布不画）。 */
  detail: PositionMapDetailView | null
  /** 请求进行中：暂时禁点（防连点放位 / 移动）。 */
  busy?: boolean
}>()

const emit = defineEmits<{
  /** 点了某一格（绝对坐标）。调用方决定放位 / 移动，本组件不发请求。 */
  cellClick: [rowNo: number, colNo: number]
}>()

const FALLBACK_COLOR = '#dcdfe6'
const DEFAULT_CELL_TYPE = 'FLOOR'
const DEFAULT_MOVE_COST = 1
/** 格子之间的间隙 / 画布内边距（逻辑 px；`data-gap` / `data-pad` 暴露的就是这两个值）。 */
const GAP = 1
const PAD = 2
/** canvas（CSS 与 attr 像素）单边硬上限（D63：大图按比例缩小，绝不超过它）。 */
const MAX_CANVAS_SIDE = 4096
/** 后备存储像素预算（宽×高；200×200 图约 14.5M，取 16.7M 留余量），防止 Retina 下内存爆掉。 */
const MAX_BACKING_PIXELS = 16_777_216
/** 格子间隙的底色（旧实现的容器背景 `--el-border-color-lighter` 近似值；属于界面 chrome，不是枚举色）。 */
const CANVAS_BG = '#ebeef5'
/** 当前站位的高亮色（旧实现的 `--el-color-danger` / ◆ 色）。 */
const CURRENT_COLOR = '#f56c6c'
const CURRENT_MARK_COLOR = '#c45656'

const canvasRef = ref<HTMLCanvasElement | null>(null)
/** 画布绘制失败（拿不到 2D context）时给一句可读提示；DOM 结构不变。 */
const canvasError = ref('')
/** 实际用于 CSS 的缩放（`data-scale`）；≤ 200 的地图恒为 1。 */
const layoutScale = ref(1)

const displayRows = computed(() => Math.max(0, props.detail?.map.rowCount ?? 0))
const displayCols = computed(() => Math.max(0, props.detail?.map.colCount ?? 0))

const canvasScaleText = computed(() => String(Math.round(layoutScale.value * 1e6) / 1e6))

const canvasAriaLabel = computed(() => {
  if (!props.detail) {
    return '地图画布（没有地图数据）'
  }
  return (
    `只读地图画布：${displayRows.value} 行 × ${displayCols.value} 列；` +
    '点击格子放位或移动（出入口 ▲、不可通行 ✕、数字 = 移动消耗、红色 ◆ = 当前站位）'
  )
})

/** 地形格：`rowNo:colNo → 格`。 */
const terrainMap = computed(() => {
  const map = new Map<string, PositionMapCellView>()
  for (const cell of props.detail?.cells ?? []) {
    map.set(`${cell.rowNo}:${cell.colNo}`, cell)
  }
  return map
})

/** 生效落位格：`rowNo:colNo → { 格, 落位状态 }`（同一格被两栋覆盖是脏数据；后者覆盖前者，仅用于展示）。 */
const placementMap = computed(() => {
  const map = new Map<string, { cell: PositionPlacementCellView; status: string }>()
  for (const placement of props.detail?.placements ?? []) {
    for (const cell of placement.cells ?? []) {
      map.set(`${cell.rowNo}:${cell.colNo}`, { cell, status: placement.status })
    }
  }
  return map
})

/** 当前站位（只有 `ON_MAP` 才算"站在图上"——`OFF_MAP` 是离场，行还在但不该高亮）。 */
const currentPosition = computed(() => {
  const position = props.detail?.position
  if (!position || position.status !== 'ON_MAP' || position.rowNo === null || position.colNo === null) {
    return null
  }
  return { rowNo: position.rowNo, colNo: position.colNo }
})

/** 格子边长（逻辑 px，按列数自适应；与旧实现的 18~30 一致）。 */
const cellSize = computed(() => {
  const colCount = displayCols.value
  if (colCount <= 0) {
    return 24
  }
  return Math.max(18, Math.min(30, Math.floor(720 / colCount)))
})

/** 逻辑尺寸（含 pad / gap）。 */
const logicalSize = computed(() => {
  const rowCount = displayRows.value
  const colCount = displayCols.value
  const size = cellSize.value
  return {
    width: PAD * 2 + colCount * size + Math.max(0, colCount - 1) * GAP,
    height: PAD * 2 + rowCount * size + Math.max(0, rowCount - 1) * GAP
  }
})

/** 第 c 列 / r 行的逻辑左上角（点击换算与绘制共用同一公式，避免两边各算一套）。 */
function cellLeft(colNo: number): number {
  return PAD + colNo * (cellSize.value + GAP)
}

function cellTop(rowNo: number): number {
  return PAD + rowNo * (cellSize.value + GAP)
}

/** 格子底色：字典色（`MAP_CELL_TYPE`），字典没加载时退化成中性灰。 */
function cellColor(cellType: string): string {
  return dict.color('MAP_CELL_TYPE', cellType) ?? FALLBACK_COLOR
}

/** `MAP_BUILDING_STATUS` 字典色（落位描边用）。 */
function placementBorderColor(status: string | null): string {
  if (!status) {
    return 'transparent'
  }
  return dict.color('MAP_BUILDING_STATUS', status) ?? '#606266'
}

interface CellRender {
  x: number
  y: number
  size: number
  color: string
  inPlacement: boolean
  placementStatus: string | null
  placementBorder: string
  isRuins: boolean
  isDestroyed: boolean
  isEntrance: boolean
  passable: boolean
  moveCost: number
  isCurrent: boolean
}

/** 逐格生成绘制数据（只做一次 40k 级遍历，肉眼不可感的量级；不做逐格 DOM）。 */
function buildRenderCells(): CellRender[] {
  const rowCount = displayRows.value
  const colCount = displayCols.value
  const size = cellSize.value
  const cells: CellRender[] = []
  for (let rowNo = 0; rowNo < rowCount; rowNo += 1) {
    for (let colNo = 0; colNo < colCount; colNo += 1) {
      const key = `${rowNo}:${colNo}`
      const terrain = terrainMap.value.get(key)
      const covered = placementMap.value.get(key)
      const cellType = covered?.cell.cellType ?? terrain?.cellType ?? DEFAULT_CELL_TYPE
      const effectivePassable = covered?.cell.passable ?? terrain?.passable ?? 1
      cells.push({
        x: cellLeft(colNo),
        y: cellTop(rowNo),
        size,
        color: cellColor(cellType),
        inPlacement: !!covered,
        placementStatus: covered?.status ?? null,
        placementBorder: placementBorderColor(covered?.status ?? null),
        isRuins: cellType === 'RUINS',
        isDestroyed: covered?.status === 'DESTROYED',
        isEntrance: covered?.cell.isEntrance === 1,
        passable: effectivePassable === 1,
        moveCost: terrain?.moveCost ?? DEFAULT_MOVE_COST,
        isCurrent: currentPosition.value?.rowNo === rowNo && currentPosition.value?.colNo === colNo
      })
    }
  }
  return cells
}

/** 圆角矩形路径（格子半径 2，与旧 CSS `border-radius: 2px` 一致）。 */
function roundedRectPath(ctx: CanvasRenderingContext2D, x: number, y: number, size: number, radius: number): void {
  const r = Math.max(0, Math.min(radius, size / 2))
  ctx.beginPath()
  ctx.moveTo(x + r, y)
  ctx.lineTo(x + size - r, y)
  ctx.arcTo(x + size, y, x + size, y + r, r)
  ctx.lineTo(x + size, y + size - r)
  ctx.arcTo(x + size, y + size, x + size - r, y + size, r)
  ctx.lineTo(x + r, y + size)
  ctx.arcTo(x, y + size, x, y + size - r, r)
  ctx.lineTo(x, y + r)
  ctx.arcTo(x, y, x + r, y, r)
  ctx.closePath()
}

/** 废墟斜纹（45°，间距 7px，与旧 `repeating-linear-gradient` 同观感；裁在格内）。 */
function drawRuinsStripes(ctx: CanvasRenderingContext2D, x: number, y: number, size: number): void {
  ctx.save()
  ctx.beginPath()
  ctx.rect(x, y, size, size)
  ctx.clip()
  ctx.strokeStyle = 'rgba(0, 0, 0, 0.18)'
  ctx.lineWidth = 3
  ctx.beginPath()
  for (let offset = -size; offset <= size; offset += 7) {
    ctx.moveTo(x + offset, y + size)
    ctx.lineTo(x + offset + size, y)
  }
  ctx.stroke()
  ctx.restore()
}

/** 出入口 ▲（旧实现是白底 + 深色描边的角标；这里画白底小方块 + 深色实心三角）。 */
function drawEntranceMark(ctx: CanvasRenderingContext2D, x: number, y: number, size: number): void {
  const badge = Math.min(12, Math.max(9, Math.round(size * 0.4)))
  const bx = x + 1
  const by = y + 1
  ctx.fillStyle = '#ffffff'
  ctx.fillRect(bx, by, badge, badge)
  ctx.strokeStyle = '#303133'
  ctx.lineWidth = 1
  ctx.strokeRect(bx + 0.5, by + 0.5, badge - 1, badge - 1)
  const cx = bx + badge / 2
  const cy = by + badge / 2
  const r = Math.max(2, badge * 0.28)
  ctx.beginPath()
  ctx.moveTo(cx, cy - r)
  ctx.lineTo(cx + r, cy + r * 0.85)
  ctx.lineTo(cx - r, cy + r * 0.85)
  ctx.closePath()
  ctx.fillStyle = '#303133'
  ctx.fill()
}

/** 不可通行 ✕（深色双斜线；格心留白以免与 ◆ 互相覆盖时完全糊住）。 */
function drawBlockedMark(ctx: CanvasRenderingContext2D, x: number, y: number, size: number): void {
  const inset = Math.max(3, size * 0.22)
  ctx.strokeStyle = 'rgba(0, 0, 0, 0.62)'
  ctx.lineWidth = Math.max(1.5, Math.round(size / 11))
  ctx.beginPath()
  ctx.moveTo(x + inset, y + inset)
  ctx.lineTo(x + size - inset, y + size - inset)
  ctx.moveTo(x + size - inset, y + inset)
  ctx.lineTo(x + inset, y + size - inset)
  ctx.stroke()
}

/** 移动消耗数字（>1 才画；右下角白底小标签，与旧实现一致）。 */
function drawMoveCost(ctx: CanvasRenderingContext2D, x: number, y: number, size: number, cost: number): void {
  const fontSize = Math.max(9, Math.min(12, Math.round(size / 2.4)))
  const text = String(cost)
  ctx.font = `${fontSize}px sans-serif`
  const textWidth = ctx.measureText(text).width
  const bx = x + size - textWidth - 4
  const by = y + size - fontSize - 2
  ctx.fillStyle = 'rgba(255, 255, 255, 0.7)'
  ctx.fillRect(bx, by, textWidth + 3, fontSize + 1)
  ctx.fillStyle = 'rgba(0, 0, 0, 0.7)'
  ctx.textAlign = 'left'
  ctx.textBaseline = 'top'
  ctx.fillText(text, bx + 1.5, by + 0.5)
}

/** 当前站位：红色描边 + 实心 ◆（旧实现：3px danger 描边 + 红 ◆ 白晕）。 */
function drawCurrentMark(ctx: CanvasRenderingContext2D, x: number, y: number, size: number): void {
  ctx.strokeStyle = CURRENT_COLOR
  ctx.lineWidth = 3
  ctx.strokeRect(x + 1.5, y + 1.5, Math.max(1, size - 3), Math.max(1, size - 3))
  const cx = x + size / 2
  const cy = y + size / 2
  const r = Math.max(3, size * 0.3)
  ctx.beginPath()
  ctx.moveTo(cx, cy - r)
  ctx.lineTo(cx + r, cy)
  ctx.lineTo(cx, cy + r)
  ctx.lineTo(cx - r, cy)
  ctx.closePath()
  // 白色底衬（旧实现的 text-shadow 白晕）：保证在深色 / 落位底色上也看得清
  ctx.strokeStyle = '#ffffff'
  ctx.lineWidth = 2
  ctx.stroke()
  ctx.fillStyle = CURRENT_MARK_COLOR
  ctx.fill()
}

/** 后备存储倍率：dpr、单边 ≤4096、像素预算三者一起夹。 */
function backingRatioOf(cssW: number, cssH: number): number {
  const dpr = window.devicePixelRatio || 1
  const bySide = Math.min(MAX_CANVAS_SIDE / Math.max(1, cssW), MAX_CANVAS_SIDE / Math.max(1, cssH))
  const byArea = Math.sqrt(MAX_BACKING_PIXELS / Math.max(1, cssW * cssH))
  return Math.max(1, Math.min(dpr, bySide, byArea))
}

function draw(): void {
  const canvas = canvasRef.value
  if (!canvas || !props.detail || displayRows.value <= 0 || displayCols.value <= 0) {
    return
  }
  canvasError.value = ''
  const { width: logicalW, height: logicalH } = logicalSize.value
  const scale = Math.min(1, MAX_CANVAS_SIDE / logicalW, MAX_CANVAS_SIDE / logicalH)
  layoutScale.value = scale
  const cssW = logicalW * scale
  const cssH = logicalH * scale
  const ratio = backingRatioOf(cssW, cssH)
  const backingW = Math.max(1, Math.round(cssW * ratio))
  const backingH = Math.max(1, Math.round(cssH * ratio))
  if (canvas.width !== backingW) {
    canvas.width = backingW
  }
  if (canvas.height !== backingH) {
    canvas.height = backingH
  }
  canvas.style.width = `${cssW}px`
  canvas.style.height = `${cssH}px`

  const ctx = canvas.getContext('2d')
  if (!ctx) {
    canvasError.value = '浏览器不支持 canvas 2D，无法绘制地图'
    return
  }

  // 逻辑坐标 → 后备像素：一次 transform 后所有绘制 / 清除都用逻辑坐标
  ctx.setTransform(scale * ratio, 0, 0, scale * ratio, 0, 0)
  ctx.clearRect(0, 0, logicalW, logicalH)
  ctx.fillStyle = CANVAS_BG
  ctx.fillRect(0, 0, logicalW, logicalH)

  const cells = buildRenderCells()
  const size = cellSize.value
  const radius = Math.min(2, size / 4)

  for (const cell of cells) {
    // 1) 底色
    ctx.fillStyle = cell.color
    roundedRectPath(ctx, cell.x, cell.y, cell.size, radius)
    ctx.fill()

    // 2) 落位覆盖（半透明底 + 状态描边；DESTROYED 再加一层深色，与旧 box-shadow 同观感）
    if (cell.inPlacement) {
      roundedRectPath(ctx, cell.x, cell.y, cell.size, radius)
      ctx.fillStyle = cell.isDestroyed ? 'rgba(0, 0, 0, 0.12)' : 'rgba(255, 255, 255, 0.18)'
      ctx.fill()
      ctx.strokeStyle = cell.placementBorder
      ctx.lineWidth = 2
      ctx.strokeRect(cell.x + 1, cell.y + 1, Math.max(1, cell.size - 2), Math.max(1, cell.size - 2))
    }

    // 3) 废墟斜纹
    if (cell.isRuins) {
      drawRuinsStripes(ctx, cell.x, cell.y, cell.size)
    }
  }

  // 4) 标记层（▲ / ✕ / 消耗 / ◆）：单独一轮，保证不被后画的底色盖住
  for (const cell of cells) {
    if (cell.isEntrance) {
      drawEntranceMark(ctx, cell.x, cell.y, cell.size)
    }
    if (!cell.passable) {
      drawBlockedMark(ctx, cell.x, cell.y, cell.size)
    }
    if (cell.moveCost > 1) {
      drawMoveCost(ctx, cell.x, cell.y, cell.size, cell.moveCost)
    }
    if (cell.isCurrent) {
      drawCurrentMark(ctx, cell.x, cell.y, cell.size)
    }
  }
  ctx.setTransform(1, 0, 0, 1, 0, 0)
}

/** 绘制入口：DOM 更新后一帧再画（`detail` 变为非空时 canvas 才刚插入）。 */
function scheduleDraw(): void {
  void nextTick(() => {
    draw()
  })
}

/** 鼠标 / 触摸点 → 格子坐标（含 CSS 缩放、PAD、GAP；落在间隙或 padding 上不算点中）。 */
function cellFromEvent(ev: MouseEvent): { rowNo: number; colNo: number } | null {
  const canvas = canvasRef.value
  if (!canvas || props.busy) {
    return null
  }
  const scale = layoutScale.value
  const size = cellSize.value
  if (!(scale > 0) || !(size > 0)) {
    return null
  }
  const rect = canvas.getBoundingClientRect()
  // 先换回逻辑坐标，再按 PAD / GAP / cellSize 反算（与 cellLeft / cellTop 同一公式）
  const logicalX = (ev.clientX - rect.left) / scale
  const logicalY = (ev.clientY - rect.top) / scale
  if (logicalX < PAD || logicalY < PAD) {
    return null
  }
  const colNo = Math.floor((logicalX - PAD) / (size + GAP))
  const rowNo = Math.floor((logicalY - PAD) / (size + GAP))
  if (rowNo < 0 || colNo < 0 || rowNo >= displayRows.value || colNo >= displayCols.value) {
    return null
  }
  // 排除落在格子之间的 1px 间隙（那里旧实现也不是格子）
  const insideX = logicalX - PAD - colNo * (size + GAP)
  const insideY = logicalY - PAD - rowNo * (size + GAP)
  if (insideX >= size || insideY >= size) {
    return null
  }
  return { rowNo, colNo }
}

function onCanvasClick(ev: MouseEvent): void {
  const pos = cellFromEvent(ev)
  if (!pos) {
    return
  }
  emit('cellClick', pos.rowNo, pos.colNo)
}

watch(
  () => props.detail,
  () => scheduleDraw(),
  { deep: true, flush: 'post' }
)
// 字典异步加载完成 → 用真正的枚举色重画一次（首帧可能还在兜底色）
watch(
  () => dict.state.loaded,
  () => scheduleDraw()
)

onMounted(() => {
  void dict.load()
  draw()
})
</script>

<template>
  <div ref="wrapRef" class="canvas-wrap" data-testid="position-canvas-wrap">
    <el-empty v-if="!detail" description="还没有地图数据" />

    <template v-else>
      <div class="canvas-scroll">
        <canvas
          ref="canvasRef"
          class="canvas"
          :class="{ 'is-busy': busy }"
          data-testid="position-canvas"
          role="img"
          :aria-label="canvasAriaLabel"
          :data-cell-size="cellSize"
          :data-row-count="displayRows"
          :data-col-count="displayCols"
          :data-gap="GAP"
          :data-pad="PAD"
          :data-scale="canvasScaleText"
          :data-busy="busy ? '1' : '0'"
          @click="onCanvasClick"
        />
      </div>
      <el-text v-if="canvasError" size="small" type="danger" data-testid="position-canvas-error">
        {{ canvasError }}
      </el-text>

      <div class="legend" data-testid="position-legend">
        <span class="legend-item"><i class="swatch swatch-entrance" />▲ 出入口</span>
        <span class="legend-item"><i class="swatch swatch-blocked" />✕ 不可通行</span>
        <span class="legend-item"><i class="swatch swatch-cost" />数字 = 移动消耗</span>
        <span class="legend-item"><i class="swatch swatch-current" />◆ 当前站位</span>
        <span class="legend-item"><i class="swatch swatch-placement" />描边 = 生效落位（颜色取落位状态字典）</span>
      </div>
    </template>
  </div>
</template>

<style scoped>
.canvas-wrap {
  width: 100%;
}
.canvas-scroll {
  max-width: 100%;
  max-height: 70vh;
  overflow: auto;
  background: var(--el-border-color-lighter);
  border: 1px solid var(--el-border-color-light);
}
.canvas {
  display: block;
  cursor: pointer;
  /* 不设 border / padding：点击坐标（Playwright 的 position 与 MouseEvent）都以它的盒子左上角为原点 */
}
.canvas.is-busy {
  cursor: not-allowed;
  opacity: 0.85;
}
.legend {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
  margin-top: 8px;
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
  width: 12px;
  height: 12px;
  border: 1px solid var(--el-border-color-dark);
}
.swatch-entrance {
  background: #fff;
  border-color: #303133;
}
.swatch-blocked {
  background: #dcdfe6;
}
.swatch-cost {
  background: #fff;
}
.swatch-current {
  border: 3px solid var(--el-color-danger);
}
.swatch-placement {
  border: 2px solid #606266;
  background: rgba(96, 98, 102, 0.18);
}
</style>
