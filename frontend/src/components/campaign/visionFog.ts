/**
 * 战役桌面迷雾的**唯一解码与分类实现**（批次 148 / 契约 §140.5）。
 *
 * 为什么单独一个 `.ts`：2D 渲染器（`CampaignBoardCanvas.vue`）与 3D 渲染器（`CampaignBoard3D.vue`）
 * 都要按同一套规则把 `/board` 的 `vision` 块变成「这一格是可见 / 已探索 / 未探索」。
 * 两份实现迟早折出不同的格数（判据 `data-fog-*` 会先红），所以判定只留这一份。
 *
 * 口径（业务规则 §84 R4）：
 * - **2 可见**：当前在某个观察者的视野内 → 全画；
 * - **1 已探索**：记忆里有、但当前不在视野内 → 只画地形与建筑轮廓（压暗），不画角色与增减益；
 * - **0 未探索**：从没见过 → 全黑。
 *
 * `vision.enabled === false`（主持人视角）时**没有迷雾**：所有格一律按「可见」算，
 * 三个计数分别是 `totalCount / 0 / 0`，渲染器据此不画任何蒙层。
 */
import type { BoardCanvasVision, BoardFogState } from './boardTypes'

/** 迷雾分类结果：渲染器只读它，不再自己判状态。 */
export interface VisionGrid {
  /** `false` = 主持人视角，没有迷雾（`stateAt` 恒返回 2）。 */
  enabled: boolean
  rowCount: number
  colCount: number
  /** 总格数 = `rowCount × colCount`。 */
  totalCount: number
  /** 当前可见格数。 */
  visibleCount: number
  /** 已探索但当前不可见的格数（不含可见格）。 */
  exploredCount: number
  /** 未探索格数。 */
  hiddenCount: number
  /** 这一格的三态；坐标越界按未探索（0）算——渲染器不该查到越界格，越界即视为不可见。 */
  stateAt(rowNo: number, colNo: number): BoardFogState
  /** `stateAt(...) === 2` 的简写。 */
  isVisible(rowNo: number, colNo: number): boolean
}

/** 坐标 → 整数键。列号上限远小于 10 万（地图最大 200×200），不会撞键。 */
function cellKey(rowNo: number, colNo: number): number {
  return rowNo * 100000 + colNo
}

function maskInto(target: Set<number>, rows: { rowNo: number; mask: string }[] | undefined): void {
  for (const row of rows ?? []) {
    const mask = row.mask ?? ''
    for (let col = 0; col < mask.length; col++) {
      if (mask.charCodeAt(col) === 49) {
        target.add(cellKey(row.rowNo, col))
      }
    }
  }
}

/**
 * 把 `/board` 的 `vision` 块解成可查询的分类结果。
 *
 * @param vision   `/board` 顶层 `vision`；缺失（老后端）按「没有迷雾」处理。
 * @param rowCount 地图行数（`/board` 的 `rowCount`；无图时传 0）。
 * @param colCount 地图列数。
 */
export function decodeVision(
  vision: BoardCanvasVision | null | undefined,
  rowCount: number,
  colCount: number,
): VisionGrid {
  const rows = Number.isFinite(rowCount) && rowCount > 0 ? Math.floor(rowCount) : 0
  const cols = Number.isFinite(colCount) && colCount > 0 ? Math.floor(colCount) : 0
  const totalCount = rows * cols
  const enabled = !!vision && vision.enabled === true

  if (!enabled) {
    return {
      enabled: false,
      rowCount: rows,
      colCount: cols,
      totalCount,
      visibleCount: totalCount,
      exploredCount: 0,
      hiddenCount: 0,
      stateAt: () => 2,
      isVisible: () => true,
    }
  }

  const visible = new Set<number>()
  const explored = new Set<number>()
  maskInto(visible, vision?.visibleRows)
  maskInto(explored, vision?.exploredRows)

  let visibleCount = 0
  let exploredCount = 0
  let hiddenCount = 0
  for (let row = 0; row < rows; row++) {
    for (let col = 0; col < cols; col++) {
      const key = cellKey(row, col)
      if (visible.has(key)) {
        visibleCount++
      } else if (explored.has(key)) {
        exploredCount++
      } else {
        hiddenCount++
      }
    }
  }

  const stateAt = (rowNo: number, colNo: number): BoardFogState => {
    if (rowNo < 0 || colNo < 0 || rowNo >= rows || colNo >= cols) {
      return 0
    }
    const key = cellKey(rowNo, colNo)
    if (visible.has(key)) {
      return 2
    }
    return explored.has(key) ? 1 : 0
  }

  return {
    enabled: true,
    rowCount: rows,
    colCount: cols,
    totalCount,
    visibleCount,
    exploredCount,
    hiddenCount,
    stateAt,
    isVisible: (rowNo: number, colNo: number) => stateAt(rowNo, colNo) === 2,
  }
}
