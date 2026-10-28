/**
 * 战役桌面的**可达格计算**（`docs/接口契约.md` §54.7 / §54.10，批次 49）。
 *
 * ## 口径（照抄契约，别在这里加规则）
 *
 * - 「移动仍是**任意可达格**」：前端按 `move_cost` 与**剩余体力**求可达集并高亮；
 *   **后端不新增可达性复核**（§54.7 末句 / §54.13 末条），所以这是**展示层**的提示，
 *   不是安全边界——真正的移动仍由后端那 8 条规则判（不可通行 `40009` / 同格占用 `40913` /
 *   体力不足 `40915` / 建筑内外 `40909` / `40910` / `40911`）。
 * - 邻接：**4 邻（上下左右）**。选 4 邻而不是 8 邻的理由是「邻格」在 §54.7 定义为
 *   **曼哈顿距离 = 1（不含对角线）**——物品 / 技能 / 对话的目标范围就是它；
 *   移动用同一套邻接，界面上「能走过去」与「能对它用物品」才是同一个几何直觉。
 * - 进入一格的代价 = **目标格**自己的 `moveCost`（与 `PositionService` /
 *   `BattleService.move` 扣体力的口径一致：扣的是"进入目标格"那一格）。
 * - `passable` / `moveCost` 缺失时按后端 `MapDefaults` 兜底（可通行 / 消耗 1）——
 *   与 `MapCanvasEditor.defaultValues()` 同一口径。
 *
 * ## 为什么单独一个文件
 *
 * 这是纯计算，页面与（将来的）其它桌面视图都要用；放在 `.vue` 里既不能单独测，
 * 也会让 SFC 越写越厚。这里是 `frontend/src/**` 内唯一允许被页面直接 import 的算法模块。
 */

import type { BoardCanvasCell } from '../../components/campaign/boardTypes'

/** 后端 `MapDefaults`：一格默认可通行、进入消耗 1。 */
const DEFAULT_PASSABLE = 1
const DEFAULT_MOVE_COST = 1

export function cellKey(rowNo: number, colNo: number): string {
  return `${rowNo}:${colNo}`
}

/** 一个可达格：坐标 + 从起点走到它的累计体力消耗（界面可据此排序 / 显示）。 */
export interface ReachableCell {
  rowNo: number
  colNo: number
  cost: number
}

export interface ReachableOptions {
  rowCount: number
  colCount: number
  cells: BoardCanvasCell[]
  /** 起点（行动者的当前格）。 */
  startRow: number
  startCol: number
  /** 剩余体力。`<= 0` 时可达集为空（连 0 消耗的格子也走不了：契约没有「免费移动」）。 */
  stamina: number
  /**
   * 不可进入的格子（**别的角色已占**）：移动是同格互斥的（`40913`），
   * 所以把它们挡在前面，避免高亮一堆"点了必然被拒"的格子。
   */
  blocked?: Set<string>
}

export interface ReachableResult {
  /** `rowNo:colNo` 集合（画布高亮直接用它）。 */
  keys: Set<string>
  /** 列表形式（含累计消耗；按消耗升序，稳定顺序便于测试比对）。 */
  list: ReachableCell[]
  /** 起点格本身**不进集合**（原地重放不是移动）。 */
}

/**
 * 4 邻 BFS：从 `(startRow, startCol)` 出发，按「进入目标格的 `moveCost`」累加体力，
 * 累计消耗 ≤ 剩余体力的格子都算可达。
 *
 * 复杂度 `O(行列数)`（4 万格量级也在毫秒级）；同一个格子可能被更便宜的路径先访问到，
 * 因为边权非负、`moveCost ≥ 0`，BFS + 「首次赋值即最优」在这里成立（代价是 0 或 1 的边用
 * 普通队列也仍然正确：0 消耗不会让总代价变大，只是可能少一次入队）。
 */
export function reachableCells(options: ReachableOptions): ReachableResult {
  const rowCount = Math.max(0, Math.floor(options.rowCount ?? 0))
  const colCount = Math.max(0, Math.floor(options.colCount ?? 0))
  const startRow = Math.floor(options.startRow)
  const startCol = Math.floor(options.startCol)
  const keys = new Set<string>()
  const empty: ReachableResult = { keys, list: [] }
  if (rowCount <= 0 || colCount <= 0) {
    return empty
  }
  if (startRow < 0 || startCol < 0 || startRow >= rowCount || startCol >= colCount) {
    return empty
  }
  const stamina = Math.floor(options.stamina)
  if (!Number.isFinite(stamina) || stamina <= 0) {
    return empty
  }

  const byKey = new Map<string, BoardCanvasCell>()
  for (const cell of options.cells ?? []) {
    byKey.set(cellKey(cell.rowNo, cell.colNo), cell)
  }
  const blocked = options.blocked ?? new Set<string>()

  const cost = new Map<string, number>()
  const startKey = cellKey(startRow, startCol)
  cost.set(startKey, 0)
  // 队列里存 (row, col)：用数组 + 头指针，避免 shift() 的 O(n)
  const queue: Array<[number, number]> = [[startRow, startCol]]
  let head = 0
  while (head < queue.length) {
    const [rowNo, colNo] = queue[head]
    head += 1
    const base = cost.get(cellKey(rowNo, colNo)) ?? 0
    const neighbours: Array<[number, number]> = [
      [rowNo - 1, colNo],
      [rowNo + 1, colNo],
      [rowNo, colNo - 1],
      [rowNo, colNo + 1]
    ]
    for (const [nr, nc] of neighbours) {
      if (nr < 0 || nc < 0 || nr >= rowCount || nc >= colCount) {
        continue
      }
      const key = cellKey(nr, nc)
      if (blocked.has(key)) {
        continue
      }
      const cell = byKey.get(key)
      const passable = cell?.passable ?? DEFAULT_PASSABLE
      if (passable !== 1) {
        continue
      }
      const moveCost = Math.max(0, cell?.moveCost ?? DEFAULT_MOVE_COST)
      const next = base + moveCost
      if (next > stamina) {
        continue
      }
      const known = cost.get(key)
      if (known !== undefined && known <= next) {
        continue
      }
      cost.set(key, next)
      queue.push([nr, nc])
    }
  }

  const list: ReachableCell[] = []
  for (const [key, value] of cost) {
    if (key === startKey) {
      continue
    }
    const parts = key.split(':')
    const rowNo = Number(parts[0])
    const colNo = Number(parts[1])
    keys.add(key)
    list.push({ rowNo, colNo, cost: value })
  }
  list.sort((a, b) => (a.cost !== b.cost ? a.cost - b.cost : a.rowNo !== b.rowNo ? a.rowNo - b.rowNo : a.colNo - b.colNo))
  return { keys, list }
}

/** 曼哈顿距离（§54.7：邻格 = 曼哈顿 1，**不含对角线**）。 */
export function manhattan(
  a: { rowNo: number | null; colNo: number | null },
  b: { rowNo: number | null; colNo: number | null }
): number | null {
  if (a.rowNo === null || a.colNo === null || b.rowNo === null || b.colNo === null) {
    return null
  }
  return Math.abs(a.rowNo - b.rowNo) + Math.abs(a.colNo - b.colNo)
}

/** 是否邻格（曼哈顿 1）；任一方没位置 → `false`（后端同样按 `40949` 处理）。 */
export function isAdjacent(
  a: { rowNo: number | null; colNo: number | null },
  b: { rowNo: number | null; colNo: number | null }
): boolean {
  return manhattan(a, b) === 1
}
