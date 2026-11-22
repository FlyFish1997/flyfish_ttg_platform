/**
 * 战役桌面的**可达格计算**（`docs/接口契约.md` §54.7 / §54.10 / **§60.1**，/ 55 / 56）。
 *
 * ## 口径（照抄契约，别在这里加规则）
 *
 * - 「移动仍是**任意可达格**」：前端按 `move_cost` 与**剩余体力**求可达集并高亮；
 *   **后端不新增可达性复核**（§54.7 末句 / §54.13 末条），所以这是**展示层**的提示，
 *   不是安全边界——真正的移动仍由后端那 8 条规则判（不可通行 `40009` / 同格占用 `40913` /
 *   体力不足 `40915` / 建筑内外 `40909` / `40910` / `40911`）。
 * - 邻接（**契约 §60.1 改口径**）：**8 邻（四正 + 四斜）**，距离用**切比雪夫**
 *   `max(|行差|, |列差|)`。移动、物品、技能、攻击、对话全部按这一个口径；
 *   旧口径「4 邻 / 曼哈顿」已被取代（§60.1 第 1 条）。
 * - **移动允许斜走**：寻路邻居同样是 8 邻；斜走**不额外加价**，消耗仍 = **进入目标格**的
 *   `moveCost`（与 `PositionService` / `BattleService.move` 扣体力的口径一致）。
 * - 进入一格的代价 = **目标格**自己的 `moveCost`（同上）。
 * - `passable` / `moveCost` 缺失时按后端 `MapDefaults` 兜底（可通行 / 消耗 1）——
 *   与 `MapCanvasEditor.defaultValues()` 同一口径。
 * - **建筑出入口「四邻相邻」不受影响**（§60.1 第 1 条末句）：那是地图规则，不是角色邻格。
 *
 * ## 为什么单独一个文件
 *
 * 这是纯计算，页面与（将来的）其它桌面视图都要用；放在 `.vue` 里既不能单独测，
 * 也会让 SFC 越写越厚。这里是 `frontend/src/**` 内唯一允许被页面直接 import 的算法模块。
 */

import type { BoardCanvasBuilding, BoardCanvasCell } from '../../components/campaign/boardTypes'

/** 后端 `MapDefaults`：一格默认可通行、进入消耗 1。 */
const DEFAULT_PASSABLE = 1
const DEFAULT_MOVE_COST = 1

/** 建筑格索引项：这一格属于哪栋楼、是不是出入口（批次 122：寻路也要遵守「进出必须经入口」）。 */
interface BuildingCellInfo {
  buildingId: string
  entrance: boolean
}

/** 建筑格索引：`row:col` → 建筑身份；不在 index 里的格 = 建筑外。 */
function buildingCellIndex(buildings?: BoardCanvasBuilding[]): Map<string, BuildingCellInfo> {
  const index = new Map<string, BuildingCellInfo>()
  for (const building of buildings ?? []) {
    for (const cell of building.cells ?? []) {
      index.set(cellKey(cell.rowNo, cell.colNo), {
        buildingId: building.mapBuildingId,
        entrance: cell.isEntrance === 1
      })
    }
  }
  return index
}

/**
 * 两相邻格之间能否走（与后端 `BuildingEntranceRules` 同口径）：
 * 外→建筑格只允许出入口；建筑内→外只允许当前格是出入口；楼 A→楼 B 两侧都得是出入口；同一栋内部自由。
 */
function canStepBetween(prevKey: string, nextKey: string, index: Map<string, BuildingCellInfo>): boolean {
  const prev = index.get(prevKey)
  const next = index.get(nextKey)
  if (!prev && !next) {
    return true
  }
  if (!prev && next) {
    return next.entrance
  }
  if (prev && !next) {
    return prev.entrance
  }
  if (prev && next && prev.buildingId === next.buildingId) {
    return true
  }
  return !!prev?.entrance && !!next?.entrance
}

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
  /** 生效建筑（批次 122）：可达集也要排除「从入口以外进出建筑」的边。 */
  buildings?: BoardCanvasBuilding[]
}

export interface ReachableResult {
  /** `rowNo:colNo` 集合（画布高亮直接用它）。 */
  keys: Set<string>
  /** 列表形式（含累计消耗；按消耗升序，稳定顺序便于测试比对）。 */
  list: ReachableCell[]
  /** 起点格本身**不进集合**（原地重放不是移动）。 */
}

/**
 * **8 邻**松弛求可达集（契约 §60.1）：从 `(startRow, startCol)` 出发，
 * 按「进入目标格的 `moveCost`」累加体力，累计消耗 ≤ 剩余体力的格子都算可达。
 *
 * 邻居 = 四正 + 四斜（**允许斜走**，斜走不加价）；边权非负且**不相等**（`moveCost` 可 0~99），
 * 所以这里用「可再入队的松弛」（SPFA 形态）：某格被更便宜的路径发现时会重新入队，
 * 保证最终 `cost` 是真正的最小累计消耗（普通"首次赋值即最优"的 BFS 只对等权图成立）。
 * 代价是 0 的边会让 0 消耗的连通块互相松弛，但每次松弛都严格减小 `cost`，必然收敛。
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
  const buildingIndex = buildingCellIndex(options.buildings)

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
    // 8 邻（§60.1）：四正 + 四斜；斜走消耗同样只算「进入目标格」的 moveCost。
    // 批次 121：**可达集合与累计消耗不变**——「同消耗时四正优先」只作用于 `findPath`
    // 的次级键（路径决策），不改变哪些格可达、代价多少。
    const neighbours: Array<[number, number]> = [
      [rowNo - 1, colNo],
      [rowNo + 1, colNo],
      [rowNo, colNo - 1],
      [rowNo, colNo + 1],
      [rowNo - 1, colNo - 1],
      [rowNo - 1, colNo + 1],
      [rowNo + 1, colNo - 1],
      [rowNo + 1, colNo + 1]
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
      if (!canStepBetween(cellKey(rowNo, colNo), key, buildingIndex)) {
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

/**
 * 曼哈顿距离 `|行差| + |列差|`（**此后起不再是判定口径**，见 {@link chebyshev}）。
 *
 * 保留导出只是为了不打断历史调用方 / 说明用（例如对照「四邻」的建筑出入口规则）；
 * **角色相关的一切距离判定一律用切比雪夫**（契约 §60.1）。
 */
export function manhattan(
  a: { rowNo: number | null; colNo: number | null },
  b: { rowNo: number | null; colNo: number | null }
): number | null {
  if (a.rowNo === null || a.colNo === null || b.rowNo === null || b.colNo === null) {
    return null
  }
  return Math.abs(a.rowNo - b.rowNo) + Math.abs(a.colNo - b.colNo)
}

/**
 * **切比雪夫距离** `max(|行差|, |列差|)`（契约 **§60.1**，此后起的唯一距离口径）。
 *
 * 口径细节（与后端逐字一致）：
 * - 邻格 = 8 邻 ⇔ 切比雪夫距离 = 1（四正四斜都算相邻）；
 * - **任一方没有位置（`rowNo` / `colNo` 为 `null`）→ 返回 `null`**，表示「判不了」；
 *   后端在同样情形下**不判距离**（契约「能判才判」），调用方必须把 `null` 当"放行"，
 *   不要当成 0 或无穷大。
 */
export function chebyshev(
  a: { rowNo: number | null; colNo: number | null },
  b: { rowNo: number | null; colNo: number | null }
): number | null {
  if (a.rowNo === null || a.colNo === null || b.rowNo === null || b.colNo === null) {
    return null
  }
  return Math.max(Math.abs(a.rowNo - b.rowNo), Math.abs(a.colNo - b.colNo))
}

// ---------- 移动路径（契约 §59.1 第 4 条）----------

/** 路径上的一格（**不含起点**；最后一项就是目标格）。 */
export interface PathStep {
  rowNo: number
  colNo: number
}

export interface PathResult {
  /** 从起点到目标的**最短路径**（不含起点；`[]` = 起点即目标）。 */
  path: PathStep[]
  /** 沿这条路径**进入目标格**的累计体力消耗（起点格不计；与后端 MOVE 的 `stamina_cost` 同口径）。 */
  cost: number
}

export interface PathOptions {
  rowCount: number
  colCount: number
  cells: BoardCanvasCell[]
  /** 起点（行动者的当前格）。 */
  startRow: number
  startCol: number
  /** 目标格（用户点的格子）。 */
  targetRow: number
  targetCol: number
  /** 不可进入的格子（别的角色已占）：移动同格互斥（`40913`），所以路径不能穿过去。 */
  blocked?: Set<string>
  /** 生效建筑（批次 122）：寻路必须从出入口进出建筑，不允许穿墙。 */
  buildings?: BoardCanvasBuilding[]
}

/**
 * **8 邻最短路径**（契约 §59.1 第 4 条 + **§60.1 第 1 条**：此后起允许斜走）。
 *
 * ## 口径（与 {@link reachableCells} 同一套，别在这里另加规则）
 *
 * - 邻接 = **8 邻**（上下左右 + 四个对角）；
 * - 边的代价 = **进入那一格**的 `moveCost`（`passable !== 1` 的格子不可进入）；
 *   **斜走不加价**（§60.1：斜走消耗仍按进入目标格的 `move_cost`）；
 * - 被占格（`blocked`）不可进入——与移动的 `40913` 互斥口径一致；
 * - 返回 `{path, cost}`：`path` **不含起点**、最后一项是目标；`cost` 是累计消耗。
 *   起点 = 目标时返回 `{path: [], cost: 0}`；**没有路径**（含目标不可进入 / 越界）返回 `null`。
 * - **同消耗时四正优先**（批次 121）：总消耗相同的两条路里，**斜走步数更少**者优先，
 *   再按「行 → 列」确定性决胜；**总消耗更低者仍然优先**（见下节「次级排序」）。
 *
 * ## 为什么是 Dijkstra 而不是 BFS
 *
 * `moveCost` 可以是 0~99 的任意值（梯度地形 / 0 权格），边权不全是 1；普通 BFS 只在
 * 「边权全相同」时成立。这里用 **Dijkstra + 二叉堆**（非负权，0 权也正确）。
 *
 * ## 次级排序：总消耗相同 → 少斜走（四正优先，批次 121）
 *
 * 用户口径：**斜走不该在同价时与四正抢路线**——两条路径的**累计消耗完全相同**时，优先
 * **斜走步数更少**的那条（「行列都变」的步数更少）；斜走步数也相同才按「行 → 列」确定性
 * 决胜（同一张图每次都给同一条路径）。**总消耗更低者仍然优先**：四正优先只是同价决胜键，
 * 绝不会选一条更贵的路。
 *
 * 实现口径：Dijkstra 的距离是二元组 `(cost, diagSteps)`，按**字典序**比较（边权
 * `(moveCost, 0|1)` 两个分量都非负 → 二元组上的 Dijkstra 仍成立）；`cost` 相同而
 * `diagSteps` 更少的松弛会覆盖旧值。所以本函数与 {@link reachableCells} 的**可达集合 /
 * 累计消耗完全一致**，变的只是同价时的走法。
 *
 * ## 体力不在这里判
 *
 * 剩余体力是**行动者**的属性，不是地图的属性：本函数只回答「怎么走最短、代价多少」，
 * 体力门槛由调用方按与 `reachableCells` **同一个口径**比较（体力 ≤ 0 时不能移动；
 * `cost > 剩余体力` → 后端 `40915`，前端先提示）。这样「可达集」与「路径」不会各算一套体力规则。
 */
export function findPath(options: PathOptions): PathResult | null {
  const rowCount = Math.max(0, Math.floor(options.rowCount ?? 0))
  const colCount = Math.max(0, Math.floor(options.colCount ?? 0))
  const startRow = Math.floor(options.startRow)
  const startCol = Math.floor(options.startCol)
  const targetRow = Math.floor(options.targetRow)
  const targetCol = Math.floor(options.targetCol)
  if (rowCount <= 0 || colCount <= 0) {
    return null
  }
  const inside = (rowNo: number, colNo: number): boolean =>
    rowNo >= 0 && colNo >= 0 && rowNo < rowCount && colNo < colCount
  if (!inside(startRow, startCol) || !inside(targetRow, targetCol)) {
    return null
  }
  const startKey = cellKey(startRow, startCol)
  const targetKey = cellKey(targetRow, targetCol)
  if (startKey === targetKey) {
    return { path: [], cost: 0 }
  }

  const byKey = new Map<string, BoardCanvasCell>()
  for (const cell of options.cells ?? []) {
    byKey.set(cellKey(cell.rowNo, cell.colNo), cell)
  }
  const blocked = options.blocked ?? new Set<string>()
  const buildingIndex = buildingCellIndex(options.buildings)
  /** 目标格本身不可进入（不可通行 / 被占）→ 没有可完成的移动。 */
  const targetCell = byKey.get(targetKey)
  if (blocked.has(targetKey) || (targetCell?.passable ?? DEFAULT_PASSABLE) !== 1) {
    return null
  }

  const dist = new Map<string, number>()
  /** 次级键：走到该格的**斜走步数**（只用于同消耗决胜，不参与累计消耗）。 */
  const diagSteps = new Map<string, number>()
  const prev = new Map<string, string>()
  const heap: Array<{ key: string; rowNo: number; colNo: number; cost: number; diag: number }> = []
  dist.set(startKey, 0)
  diagSteps.set(startKey, 0)
  heapPush(heap, { key: startKey, rowNo: startRow, colNo: startCol, cost: 0, diag: 0 })

  while (heap.length > 0) {
    const current = heapPop(heap)
    if (!current) {
      break
    }
    const known = dist.get(current.key)
    const knownDiag = diagSteps.get(current.key)
    if (
      known === undefined ||
      current.cost > known ||
      // 同消耗但斜走更多 → 已被更优（四正优先）的松弛取代，同样是过期项
      (current.cost === known && knownDiag !== undefined && current.diag > knownDiag)
    ) {
      continue // 堆里的过期项
    }
    if (current.key === targetKey) {
      break
    }
    // 8 邻（§60.1）：四正 + 四斜，斜走与其他方向同价
    const neighbours: Array<[number, number]> = [
      [current.rowNo - 1, current.colNo],
      [current.rowNo + 1, current.colNo],
      [current.rowNo, current.colNo - 1],
      [current.rowNo, current.colNo + 1],
      [current.rowNo - 1, current.colNo - 1],
      [current.rowNo - 1, current.colNo + 1],
      [current.rowNo + 1, current.colNo - 1],
      [current.rowNo + 1, current.colNo + 1]
    ]
    for (const [nr, nc] of neighbours) {
      if (!inside(nr, nc)) {
        continue
      }
      const key = cellKey(nr, nc)
      if (blocked.has(key)) {
        continue
      }
      const cell = byKey.get(key)
      if ((cell?.passable ?? DEFAULT_PASSABLE) !== 1) {
        continue
      }
      if (!canStepBetween(cellKey(current.rowNo, current.colNo), key, buildingIndex)) {
        continue
      }
      const next = current.cost + Math.max(0, cell?.moveCost ?? DEFAULT_MOVE_COST)
      // 次级键（批次 121）：本步行列都变 = 斜走一步；同消耗时优先斜走更少的走法
      const nextDiag = current.diag + (nr !== current.rowNo && nc !== current.colNo ? 1 : 0)
      const seen = dist.get(key)
      const seenDiag = diagSteps.get(key)
      if (
        seen !== undefined &&
        (seen < next || (seen === next && seenDiag !== undefined && seenDiag <= nextDiag))
      ) {
        continue
      }
      dist.set(key, next)
      diagSteps.set(key, nextDiag)
      prev.set(key, current.key)
      heapPush(heap, { key, rowNo: nr, colNo: nc, cost: next, diag: nextDiag })
    }
  }

  const total = dist.get(targetKey)
  if (total === undefined) {
    return null
  }
  const reversed: PathStep[] = []
  let cursor = targetKey
  while (cursor !== startKey) {
    const parts = cursor.split(':')
    reversed.push({ rowNo: Number(parts[0]), colNo: Number(parts[1]) })
    const parent = prev.get(cursor)
    if (parent === undefined) {
      return null // 不该发生（dist 有值必有前驱链）
    }
    cursor = parent
  }
  reversed.reverse()
  return { path: reversed, cost: total }
}

/**
 * 最小堆的序：`cost` 升序 → **斜走步数**升序（四正优先，批次 121）→「行 → 列」稳定排序
 * （同一张图每次给同一条路径）。
 */
function heapLess(
  a: { rowNo: number; colNo: number; cost: number; diag: number },
  b: { rowNo: number; colNo: number; cost: number; diag: number }
): boolean {
  if (a.cost !== b.cost) {
    return a.cost < b.cost
  }
  if (a.diag !== b.diag) {
    return a.diag < b.diag
  }
  if (a.rowNo !== b.rowNo) {
    return a.rowNo < b.rowNo
  }
  return a.colNo < b.colNo
}

/** 往二叉堆里压入一项（原地修改）。 */
function heapPush(
  heap: Array<{ key: string; rowNo: number; colNo: number; cost: number; diag: number }>,
  entry: { key: string; rowNo: number; colNo: number; cost: number; diag: number }
): void {
  heap.push(entry)
  let index = heap.length - 1
  while (index > 0) {
    const parent = (index - 1) >> 1
    if (!heapLess(heap[index], heap[parent])) {
      break
    }
    const tmp = heap[parent]
    heap[parent] = heap[index]
    heap[index] = tmp
    index = parent
  }
}

/** 弹出最小项（空堆返回 `undefined`）。 */
function heapPop(
  heap: Array<{ key: string; rowNo: number; colNo: number; cost: number; diag: number }>
): { key: string; rowNo: number; colNo: number; cost: number; diag: number } | undefined {
  if (heap.length === 0) {
    return undefined
  }
  const top = heap[0]
  const last = heap.pop() as { key: string; rowNo: number; colNo: number; cost: number; diag: number }
  if (heap.length > 0) {
    heap[0] = last
    let index = 0
    for (;;) {
      const left = index * 2 + 1
      const right = left + 1
      let smallest = index
      if (left < heap.length && heapLess(heap[left], heap[smallest])) {
        smallest = left
      }
      if (right < heap.length && heapLess(heap[right], heap[smallest])) {
        smallest = right
      }
      if (smallest === index) {
        break
      }
      const tmp = heap[smallest]
      heap[smallest] = heap[index]
      heap[index] = tmp
      index = smallest
    }
  }
  return top
}

/**
 * 是否邻格（**§60.1：切比雪夫距离 ≤ 1**，即 8 邻含四斜）；
 * 任一方没位置 → `false`（后端同样按 `40949` 处理）。
 *
 * ⚠️ 距离「判不了」在**后端**是放行口径（能判才判），所以做**目标过滤**时不要只看本函数的
 * `false`——要先判 `chebyshev(...) === null` 再决定是否放行（见页面里的 `withinRange`）。
 * 本函数只回答"这两个已知坐标是否相邻"。
 */
export function isAdjacent(
  a: { rowNo: number | null; colNo: number | null },
  b: { rowNo: number | null; colNo: number | null }
): boolean {
  const distance = chebyshev(a, b)
  return distance !== null && distance <= 1
}
