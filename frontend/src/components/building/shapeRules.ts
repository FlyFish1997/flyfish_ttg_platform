import type { CellSpec } from '../../api/types'

/**
 * 建筑形状的**出入口校验**（契约 §13.1，批次 5）。
 *
 * 规则（对**每一个** `isEntrance = 1` 的格子）：
 * 1. **这一格自己必须可通行**（显式 `passable = 0` → `40008`「门口不可通行，进不去」；
 *    `passable` 缺省按 `1` 通过——缺省 = 可通行，不算违规）；
 * 2. **4 邻**（上下左右、**不含对角**）里形状内**至少有一个可通行的相邻格**
 *    → 否则 `40006`「进门后进不了楼里」；
 * 3. **至少有一个 4 邻位置不在形状内** → 否则 `40007`「门口被自己的格子包住，地图上没人能踏上它」。
 *
 * **报码顺序与后端一致**（`cellType` 必填 → `40008` → `40006` → `40007`）：
 * 同一个形状两边必须报同一个码，否则用户会看到「前端说 40006、后端说 40008」这种自相矛盾。
 * 实现上由 {@link KIND_ORDER} 保证（先按格、格内按这个顺序）。
 *
 * 这里只放**纯函数**，让「点格子编辑器」的实时报警、「坐标表」的实时清单与「提交前」的本地校验
 * **共用同一条规则**——两处各写一份是这类规则最容易长歪的地方。
 *
 * 刻意不判的事：门外那一格在地图上**是否真的能走**——模板看不到地图周围，
 * 那由摆放时的地图校验负责（契约 §13.1 末条）。
 */

/** 与后端 `BuildingService.newCell` 同口径：`passable` 缺省 = 1（可通行）。 */
export const DEFAULT_PASSABLE = 1

/** 一个格的输入形状：比 `CellSpec` 更宽松，网格编辑器与坐标表两种来源都能直接喂进来。 */
export type ShapeCellLike = Pick<CellSpec, 'rowNo' | 'colNo' | 'passable' | 'isEntrance'>

export type ShapeIssueKind = 'entranceNotPassable' | 'noPassableNeighbour' | 'notOnEdge'

export interface ShapeIssue {
  rowNo: number
  colNo: number
  kind: ShapeIssueKind
  /** 人话：**哪一格 + 哪一条不满足**（含对应的后端错误码）。 */
  text: string
}

/** 4 邻偏移（上下左右）。顺序固定，报错顺序才稳定。 */
const NEIGHBOUR_OFFSETS: ReadonlyArray<readonly [number, number]> = [
  [-1, 0],
  [1, 0],
  [0, -1],
  [0, 1]
]

/** 报码优先级（**规则优先**，不是格优先）：与后端 `BuildingService.assertEntrancesUsable` 三趟全扫的顺序一致。 */
const KIND_ORDER: Record<ShapeIssueKind, number> = {
  entranceNotPassable: 1,
  noPassableNeighbour: 2,
  notOnEdge: 3
}

/** 短原因（tooltip / 标签用），与长文案说同一件事。 */
export function shortReason(kind: ShapeIssueKind): string {
  switch (kind) {
    case 'entranceNotPassable':
      return '门口自己不可通行（后端 40008）'
    case 'noPassableNeighbour':
      return '楼里没有可通行的相邻格（后端 40006）'
    default:
      return '不在建筑边缘（后端 40007）'
  }
}

function keyOf(rowNo: number, colNo: number): string {
  return `${rowNo}:${colNo}`
}

/**
 * 逐个出入口格返回不满足的条目（**一格可能多条都不满足，就返回多条**）。
 *
 * **顺序与后端逐字对齐**：后端 `assertEntrancesUsable` 是**三趟全扫**（先把所有出入口的
 * 40008 扫完，再扫 40006，最后扫 40007），同一条规则内按**请求里的格子顺序**。
 * 所以这里是**规则优先**（{@link KIND_ORDER}）→ 同规则内按 (行, 列)：
 * 于是 `issues[0].kind` 对应的码 == 后端第一个抛出的码，用户不会看到
 * 「前端说 40006、后端说 40008」这种自相矛盾。
 * （提交时 payload 也按 (行, 列) 排序，见 `BuildingListView.submit`——两件事合起来才成立。）
 *
 * 形状为空 / 没有出入口时返回空数组——「没有出入口」是另一条规则（`40002`），不在这里判。
 */
export function entranceIssuesOf(cells: ReadonlyArray<ShapeCellLike>): ShapeIssue[] {
  const passableByKey = new Map<string, number>()
  for (const cell of cells) {
    passableByKey.set(keyOf(cell.rowNo, cell.colNo), cell.passable ?? DEFAULT_PASSABLE)
  }

  const issues: ShapeIssue[] = []
  for (const cell of cells) {
    if (cell.isEntrance !== 1) {
      continue
    }

    // 规则 1（40008）：门口就是你要踏上去的那一格，自己不可通行就进不去。
    // 只看**显式** passable=0；缺省/不传 = 缺省值 1（可通行），不算违规。
    if (cell.passable === 0) {
      issues.push({
        rowNo: cell.rowNo,
        colNo: cell.colNo,
        kind: 'entranceNotPassable',
        text:
          `(${cell.rowNo}, ${cell.colNo}) 出入口：这一格自己不可通行（passable=0）` +
          '→ 后端会返回 40008（门口就是你要踏上去的那一格，进不去）'
      })
    }

    // 规则 2/3（40006 / 40007）：看它的 4 邻（上下左右，不含对角）
    let hasPassableNeighbour = false
    let hasOutsideNeighbour = false
    for (const [dr, dc] of NEIGHBOUR_OFFSETS) {
      const passable = passableByKey.get(keyOf(cell.rowNo + dr, cell.colNo + dc))
      if (passable === undefined) {
        // 这个 4 邻位置不在形状里 → 出入口就在建筑边缘这一侧
        hasOutsideNeighbour = true
        continue
      }
      if (passable === 1) {
        hasPassableNeighbour = true
      }
    }

    if (!hasPassableNeighbour) {
      issues.push({
        rowNo: cell.rowNo,
        colNo: cell.colNo,
        kind: 'noPassableNeighbour',
        text:
          `(${cell.rowNo}, ${cell.colNo}) 出入口：楼里没有可通行的相邻格` +
          '（上下左右 4 邻里没有本建筑 passable=1 的格子）→ 后端会返回 40006（进门后进不了楼里）'
      })
    }
    if (!hasOutsideNeighbour) {
      issues.push({
        rowNo: cell.rowNo,
        colNo: cell.colNo,
        kind: 'notOnEdge',
        text:
          `(${cell.rowNo}, ${cell.colNo}) 出入口：上下左右 4 个位置都在本建筑形状内（不在建筑边缘）` +
          '→ 后端会返回 40007（门口被自己的格子包住，地图上没人能踏上它）'
      })
    }
  }

  // 规则优先 + 同规则内按 (行, 列)：与后端「三趟全扫、每趟按请求顺序」的报码顺序一致
  issues.sort(
    (a, b) => KIND_ORDER[a.kind] - KIND_ORDER[b.kind] || a.rowNo - b.rowNo || a.colNo - b.colNo
  )
  return issues
}
