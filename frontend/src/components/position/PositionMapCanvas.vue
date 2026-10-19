<script setup lang="ts">
import { computed } from 'vue'
import { dict } from '../../stores/dict'
import type { PositionMapCellView, PositionMapDetailView, PositionPlacementCellView } from '../../api/types'

/**
 * 站位面板的**只读地图画布**（`docs/接口契约.md` **§33.2 / §33.4**，批次 26 · D16）。
 *
 * 三条纪律（都是契约原文，别在这里加编辑器能力）：
 * 1. **只读**：没有画笔、没有拖拽、没有编辑动作——只有「点一格」这一个交互（选目标格）；
 * 2. **生效落位覆盖地形**：`T_MAP_CELL` 与落位物化格是两份并列数据，服务端不合并（§33.3 /
 *    跨表决策 29），所以这里按 `placements` 覆盖 `cells` 的口径画；`REMOVED` 落位后端根本不返回；
 * 3. **配色走字典**：格子底色取 `dict.color('MAP_CELL_TYPE', ...)`，不在组件里写死枚举色；
 *    出入口 ▲、不可通行 ✕、移动消耗数字、当前站位 ◆ 都是**标记**，不改变底色。
 *
 * 叠放顺序（与地图编辑器一致）：落位覆盖（半透明底 + 状态描边）→ 出入口 ▲ / 不可通行叉 /
 * 移动消耗 → 当前站位高亮。当前站位画在最上面，保证一眼能看到"我在哪"。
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

interface DisplayCell {
  rowNo: number
  colNo: number
  /** 生效类型：落位格优先，否则地形格。 */
  cellType: string
  passable: boolean
  moveCost: number
  isEntrance: boolean
  /** 这一格在某个生效落位的物化格里（画落位描边用）。 */
  inPlacement: boolean
  placementStatus: string | null
  isCurrent: boolean
}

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

/** 全部格子（按行列顺序生成，保证 DOM 顺序 = 视觉顺序，冒烟按 data-row/data-col 定位）。 */
const displayCells = computed<DisplayCell[]>(() => {
  const summary = props.detail?.map
  if (!summary) {
    return []
  }
  const cells: DisplayCell[] = []
  for (let rowNo = 0; rowNo < summary.rowCount; rowNo += 1) {
    for (let colNo = 0; colNo < summary.colCount; colNo += 1) {
      const key = `${rowNo}:${colNo}`
      const terrain = terrainMap.value.get(key)
      const covered = placementMap.value.get(key)
      const cellType = covered?.cell.cellType ?? terrain?.cellType ?? DEFAULT_CELL_TYPE
      const effectivePassable = covered?.cell.passable ?? terrain?.passable ?? 1
      const moveCost = terrain?.moveCost ?? DEFAULT_MOVE_COST
      cells.push({
        rowNo,
        colNo,
        cellType,
        passable: effectivePassable === 1,
        moveCost,
        isEntrance: covered?.cell.isEntrance === 1,
        inPlacement: !!covered,
        placementStatus: covered?.status ?? null,
        isCurrent: currentPosition.value?.rowNo === rowNo && currentPosition.value?.colNo === colNo
      })
    }
  }
  return cells
})

/** 格子边长（px）：按列数自适应，尽量把整张图放进弹窗又不小于 18px。 */
const cellSize = computed(() => {
  const colCount = props.detail?.map.colCount ?? 0
  if (colCount <= 0) {
    return 24
  }
  return Math.max(18, Math.min(30, Math.floor(720 / colCount)))
})

const gridStyle = computed(() => ({
  gridTemplateColumns: `repeat(${props.detail?.map.colCount ?? 1}, ${cellSize.value}px)`,
  gridAutoRows: `${cellSize.value}px`
}))

/** 格子底色：字典色（`MAP_CELL_TYPE`），字典没加载时退化成中性灰。 */
function cellColor(cellType: string): string {
  return dict.color('MAP_CELL_TYPE', cellType) ?? FALLBACK_COLOR
}

function cellTypeLabel(cellType: string): string {
  return dict.label('MAP_CELL_TYPE', cellType) || cellType
}

function cellTitle(cell: DisplayCell): string {
  const parts = [`(${cell.rowNo}, ${cell.colNo})`, cellTypeLabel(cell.cellType)]
  parts.push(cell.passable ? '可通行' : '不可通行')
  if (cell.moveCost > 0) {
    parts.push(`移动消耗 ${cell.moveCost}`)
  }
  if (cell.inPlacement) {
    parts.push(`落位：${dict.label('MAP_BUILDING_STATUS', cell.placementStatus) || cell.placementStatus}`)
  }
  if (cell.isEntrance) {
    parts.push('出入口')
  }
  if (cell.isCurrent) {
    parts.push('当前站位')
  }
  return parts.join(' · ')
}

/** `MAP_BUILDING_STATUS` 字典色（落位描边用）。 */
function placementBorderColor(status: string | null): string {
  if (!status) {
    return 'transparent'
  }
  return dict.color('MAP_BUILDING_STATUS', status) ?? '#606266'
}

function onCellClick(cell: DisplayCell): void {
  if (props.busy) {
    return
  }
  emit('cellClick', cell.rowNo, cell.colNo)
}
</script>

<template>
  <div class="canvas-wrap" data-testid="position-canvas-wrap">
    <el-empty v-if="!detail" description="还没有地图数据" />

    <template v-else>
      <div class="canvas" :style="gridStyle" data-testid="position-canvas">
        <button
          v-for="cell in displayCells"
          :key="`${cell.rowNo}:${cell.colNo}`"
          type="button"
          class="cell"
          :class="{
            'is-blocked': !cell.passable,
            'is-placement': cell.inPlacement,
            'is-destroyed': cell.placementStatus === 'DESTROYED',
            'is-ruins': cell.cellType === 'RUINS',
            'is-current': cell.isCurrent
          }"
          :style="{
            backgroundColor: cellColor(cell.cellType),
            '--placement-border': placementBorderColor(cell.placementStatus)
          }"
          :title="cellTitle(cell)"
          :disabled="busy"
          :data-testid="cell.isCurrent ? 'position-cell-current' : 'position-cell'"
          :data-row="cell.rowNo"
          :data-col="cell.colNo"
          @click="onCellClick(cell)"
        >
          <span v-if="cell.isCurrent" class="mark current-mark" data-testid="position-current-mark">◆</span>
          <span v-if="cell.isEntrance" class="mark entrance-mark" data-testid="position-entrance-mark">▲</span>
          <span v-if="!cell.passable" class="mark blocked-mark">✕</span>
          <span v-if="cell.moveCost > 1" class="mark cost-mark">{{ cell.moveCost }}</span>
        </button>
      </div>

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
.canvas {
  display: grid;
  gap: 1px;
  width: max-content;
  max-width: 100%;
  overflow: auto;
  padding: 2px;
  background: var(--el-border-color-lighter);
  border: 1px solid var(--el-border-color-light);
}
.cell {
  position: relative;
  padding: 0;
  margin: 0;
  border: 1px solid transparent;
  border-radius: 2px;
  cursor: pointer;
  font-size: 11px;
  line-height: 1;
  color: #303133;
  overflow: hidden;
}
.cell:hover {
  outline: 2px solid var(--el-color-primary);
  outline-offset: -2px;
}
.cell:disabled {
  cursor: not-allowed;
}
/* 落位覆盖：状态色描边 + 半透明底（与地图编辑器同一口径：落位覆盖地形） */
.cell.is-placement {
  border: 2px solid var(--placement-border);
  box-shadow: inset 0 0 0 999px rgba(255, 255, 255, 0.18);
}
.cell.is-destroyed {
  box-shadow: inset 0 0 0 999px rgba(0, 0, 0, 0.12);
}
/* 废墟斜纹：与编辑器一致的"已摧毁"视觉 */
.cell.is-ruins {
  background-image: repeating-linear-gradient(
    45deg,
    rgba(0, 0, 0, 0.18) 0,
    rgba(0, 0, 0, 0.18) 3px,
    transparent 3px,
    transparent 7px
  );
}
.cell.is-current {
  outline: 3px solid var(--el-color-danger);
  outline-offset: -3px;
  z-index: 1;
}
.mark {
  position: absolute;
  pointer-events: none;
}
.current-mark {
  top: 50%;
  left: 50%;
  transform: translate(-50%, -50%);
  color: #c45656;
  font-size: 14px;
  font-weight: 700;
  text-shadow: 0 0 2px #fff, 0 0 2px #fff;
}
.entrance-mark {
  top: 1px;
  left: 2px;
  color: #303133;
  background: #fff;
  border: 1px solid #303133;
  border-radius: 2px;
  padding: 0 1px;
  font-size: 9px;
  line-height: 11px;
}
.blocked-mark {
  top: 50%;
  left: 50%;
  transform: translate(-50%, -50%);
  color: rgba(0, 0, 0, 0.6);
  font-size: 13px;
  font-weight: 700;
  text-shadow: 0 0 2px #fff;
}
.cost-mark {
  right: 1px;
  bottom: 0;
  font-size: 9px;
  color: rgba(0, 0, 0, 0.7);
  background: rgba(255, 255, 255, 0.7);
  border-radius: 2px;
  padding: 0 1px;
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
