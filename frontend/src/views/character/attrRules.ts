import type { RaceAttrView } from '../../api/types'

/**
 * NPC 建卡数值的**客户端镜像校验**（契约 §25.2 的第 2/3/4/5 条）。
 *
 * 为什么单独一个纯函数模块：这套判据在**三处**出现——「种族值 / 已分配 / 剩余」的实时显示、
 * 表单里的实时红字、点「创建」时的拦截。三处各写一份是这类规则最容易长歪的地方
 * （同 `components/building/shapeRules.ts` 的做法）。
 *
 * **服务端仍是唯一权威**：这里只提前拦，报文用与后端一致的错误码（`40000` / `40010`），
 * 让用户看到的提示与真打到服务端时一致，不出现「前端说合法、后端拒了」。
 *
 * （批次 88 / D110）**输入框的上下界**也由本模块给：下界 = 该种族值（每项 ≥ 种族值），
 * 上界 = {@link attrMaxOf}（当前值 + 剩余点数）；**玩家卡建卡与 NPC 建卡共用同一份**，
 * 不在两个页面里各写一套。`el-input-number` 的 `:min` / `:max` 只夹「用户下一次操作」，
 * 所以两处表单另有一份「切种族后把已填旧值抬到新种族值」的 watch（本模块不涉及 UI 状态）。
 *
 * 刻意不判的事：
 * - **上限与资源点当前值**由服务端按公式推导（§25.3），客户端既不算也不提交；
 * - 五项属性**都不填**是合法的（§25.2 第 6 条，旧请求兼容），所以「空」不是错；
 * - 只给等级、不给属性也合法（第 7 条：上限不猜）。
 */

/** 五项属性的**固定顺序**（与契约 §25.2 表、`T_RACE_ATTR` / `T_CHARACTER` 的列顺序一致）。 */
export const NPC_ATTR_KEYS = ['strength', 'constitution', 'spirit', 'agility', 'charm'] as const

export type NpcAttrKey = (typeof NPC_ATTR_KEYS)[number]

/** 属性中文名（报错文案与表单标签都取这里，一处定义）。 */
export const NPC_ATTR_LABELS: Record<NpcAttrKey, string> = {
  strength: '力量',
  constitution: '体质',
  spirit: '精神',
  agility: '敏捷',
  charm: '魅力'
}

/** 自由分配点：**固定 10 点、不随种族变化**（口径第 4 条 / §25.2 第 5 条）。 */
export const FREE_ATTR_POINTS = 10

/** 五项种族值（已把 `null` 归一成 0）。 */
export type RaceAttrNumbers = Record<NpcAttrKey, number>

/** 全 0：**行不存在 / 列为 NULL / 种族ID 没匹配到** 都读成这个（§25.1 的读法）。 */
export const RACE_ATTR_ZERO: RaceAttrNumbers = {
  strength: 0,
  constitution: 0,
  spirit: 0,
  agility: 0,
  charm: 0
}

/**
 * 表单里的属性值。`undefined` / `null` 都表示**这一项没填**
 * （`el-input-number` 清空后给的是 `null`，初始值是 `undefined`；**0 是填了 0**，不是"没填"）。
 */
export type NpcAttrInput = Partial<Record<NpcAttrKey, number | null | undefined>>

/**
 * 把 `GET /api/race-attrs` 的一项读成五个数字：**行不存在或列为 NULL 一律按 0**（§25.1）。
 * 传 `null` / `undefined`（没匹配到种族）也按全 0——这是契约给的读法，不是保守估计。
 */
export function raceNumbersOf(race: RaceAttrView | null | undefined): RaceAttrNumbers {
  const out: RaceAttrNumbers = { ...RACE_ATTR_ZERO }
  if (!race) {
    return out
  }
  for (const key of NPC_ATTR_KEYS) {
    const value = race[key]
    out[key] = typeof value === 'number' && Number.isFinite(value) ? value : 0
  }
  return out
}

/** 填了的属性键（按 {@link NPC_ATTR_KEYS} 的顺序）。 */
export function filledAttrKeys(input: NpcAttrInput): NpcAttrKey[] {
  return NPC_ATTR_KEYS.filter((key) => isFilled(input[key]))
}

/** 五项属性**全部**填了 —— 只有这时才往请求里带数值（§25.2 第 2 条）。 */
export function isAttrComplete(input: NpcAttrInput): boolean {
  return filledAttrKeys(input).length === NPC_ATTR_KEYS.length
}

/**
 * 已分配点数 = `Σ(属性 − 种族值)`；没填的项按 0 计。
 *
 * **本函数如实计算**（低到种族值以下时会出现负数）——它是判据函数、**不做夹取**；
 * 正常路径不会为负：表单输入框已用 `min = 种族值` 拦住（批次 88 / D110），
 * 切种族时也会把已填的旧值抬到新种族值（见两处建卡表单的夹取 watch）。
 */
export function assignedPoints(input: NpcAttrInput, race: RaceAttrNumbers): number {
  let sum = 0
  for (const key of NPC_ATTR_KEYS) {
    const value = input[key]
    if (isFilled(value)) {
      sum += value - race[key]
    }
  }
  return sum
}

/** 剩余点数 = 10 − 已分配（负 = 超了）。 */
export function remainingPoints(input: NpcAttrInput, race: RaceAttrNumbers): number {
  return FREE_ATTR_POINTS - assignedPoints(input, race)
}

/** 单个属性相对种族值的净增量（表单里那一行的小灰字用）。 */
export function attrDeltaOf(key: NpcAttrKey, input: NpcAttrInput, race: RaceAttrNumbers): number | null {
  const value = input[key]
  return isFilled(value) ? value - race[key] : null
}

/**
 * 单个属性输入框的**输入上限**：`当前值 + 剩余点数`（未填时 = `种族值 + 剩余点数`）。
 *
 * 剩余为 0 时上限 = 当前值 → **加不上去**（契约 §28.6 第 34 条「超过可分配点数时不能增加」）；
 * 剩余为负（历史脏值 / 理论不可达）按 0 处理，避免上限反而小于当前值把输入框卡死。
 *
 * 这只是输入层的便利（`el-input-number` 的 `:max`）；真正的拦截仍在 {@link checkNpcAttrs} + 服务端。
 * **玩家卡建卡与 NPC 建卡共用这一份**（批次 88 / D110 提取，避免两份实现各自长歪）。
 */
export function attrMaxOf(key: NpcAttrKey, input: NpcAttrInput, race: RaceAttrNumbers): number {
  const current = input[key]
  const base = isFilled(current) ? current : race[key]
  const cap = base + Math.max(remainingPoints(input, race), 0)
  // 防御：输入框的 `min` 恒为种族值，而 Element Plus 在 `max < min` 时会往控制台抛错。
  // 正常路径不会出现（`max = 当前值 + 剩余 ≥ 当前值 ≥ 种族值`），但「切种族夹取」生效前的
  // 瞬间 / 历史脏值仍可能算出 `< 种族值` 的上限，这里直接抬到种族值，保证 `max ≥ min`。
  return Math.max(cap, race[key])
}

/** 后端错误码的子集：**只有这两条会落在数值校验上**（§25.6）。 */
export type AttrIssueCode = 40000 | 40010

export interface AttrIssue {
  /** 与后端一致的业务码：`40000` = 请求本身不合法；`40010` = 属性自由分配点不合法。 */
  code: AttrIssueCode
  /** 人话：**哪一项 + 哪一条不满足**，末尾带上错误码。 */
  text: string
}

/**
 * `40010` 有**两种**服务端文案（同一个码，两种原因），提示里逐字抄对应那一句
 * （`ErrorCode.ATTRIBUTE_ALLOCATION_INVALID` 的默认文案 = 合计那一条；低于种族值时后端另给一句）。
 * 这样用户在前端看到的说法，和真打到服务端时看到的一样。
 */
const CODE_40010_SUM_NOTE = '后端返回 40010（属性自由分配点必须合计 10）'
const CODE_40010_RACE_NOTE = '后端返回 40010（属性不得低于种族值）'

function isFilled(value: number | null | undefined): value is number {
  return typeof value === 'number' && Number.isFinite(value)
}

/**
 * 等级的校验（§25.2 第 1 条）：**不得为负** → `40000`；非整数也在这里拦
 * （服务端只写「整数」，`el-input-number` 已按 `:precision="0"` 取整，这里只是兜底）。
 * 返回 `null` = 通过。
 */
export function checkNpcLevel(level: number | null | undefined): AttrIssue | null {
  if (level === null || level === undefined) {
    return null
  }
  if (!Number.isFinite(level) || !Number.isInteger(level)) {
    return { code: 40000, text: `等级必须是整数（当前 ${level}）→ 后端返回 40000` }
  }
  if (level < 0) {
    return { code: 40000, text: `等级不能为负（当前 ${level}）→ 后端返回 40000（等级不得为负）` }
  }
  return null
}

/**
 * 属性的校验：**契约 §25.2 第 2/3/4/5 条，顺序逐条对齐**（返回第一条不满足的就够，
 * 但这里把全部不满足的都返回，好让表单一次把问题说全）。
 *
 * 1. 只给一部分 → `40000`（「五项属性必须同时提供」）；
 * 2. 任一项为负 → `40000`；
 * 3. 任一项 < 该种族族值 → `40010`；
 * 4. `Σ(属性 − 种族值) ≠ 10` → `40010`。
 *
 * 五项都不给 → 返回空数组（合法，§25.2 第 6 条）。
 */
export function checkNpcAttrs(input: NpcAttrInput, race: RaceAttrNumbers): AttrIssue[] {
  const issues: AttrIssue[] = []
  const filled = filledAttrKeys(input)
  if (filled.length === 0) {
    return issues
  }

  // 第 2 条：同给同省（只给一部分时后面几条都无从谈起，报完就返回）
  if (filled.length !== NPC_ATTR_KEYS.length) {
    const missing = NPC_ATTR_KEYS.filter((key) => !isFilled(input[key])).map((key) => NPC_ATTR_LABELS[key])
    issues.push({
      code: 40000,
      text:
        `五项属性必须同时提供：还差 ${missing.join('、')}` +
        '（只填等级是可以的，但填了属性就得五项都填）→ 后端返回 40000（五项属性必须同时提供）'
    })
    return issues
  }

  // 第 3 条：任一项为负
  for (const key of NPC_ATTR_KEYS) {
    const value = input[key]
    if (isFilled(value) && value < 0) {
      issues.push({
        code: 40000,
        text: `${NPC_ATTR_LABELS[key]}不能为负（当前 ${value}）→ 后端返回 40000（属性不得为负）`
      })
    }
  }

  // 第 4 条：任一项低于种族值（自由分配点不能为负）
  for (const key of NPC_ATTR_KEYS) {
    const value = input[key]
    if (isFilled(value) && value >= 0 && value < race[key]) {
      issues.push({
        code: 40010,
        text:
          `${NPC_ATTR_LABELS[key]} ${value} 低于该种族的种族值 ${race[key]}` +
          `（属性 = 种族值 + 分配点，分配点不能为负）→ ${CODE_40010_RACE_NOTE}`
      })
    }
  }

  // 第 5 条：合计必须正好 10 点
  if (issues.length === 0) {
    const assigned = assignedPoints(input, race)
    if (assigned !== FREE_ATTR_POINTS) {
      const diff = assigned - FREE_ATTR_POINTS
      issues.push({
        code: 40010,
        text:
          `已分配 ${assigned} 点，自由分配点必须正好 ${FREE_ATTR_POINTS} 点` +
          `（${diff > 0 ? `多 ${diff}` : `少 ${-diff}`} 点；剩余 ${FREE_ATTR_POINTS - assigned} 点）` +
          `→ ${CODE_40010_SUM_NOTE}`
      })
    }
  }

  return issues
}
