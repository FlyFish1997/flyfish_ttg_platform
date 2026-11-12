import type { RaceAttrView } from '../../api/types'

/**
 * 建卡数值的**客户端镜像校验**（接口契约 §25.2 的 2/3/4/5 条 + **§90** 批次 97 的额度口径 +
 * 业务规则契约 **§42** 的 R1 / R2 / R3 / R4）。
 *
 * 为什么单独一个纯函数模块：这套判据在**三处**出现——「总额度 / 已分配 / 剩余」的实时显示、
 * 表单里的实时红字、点「创建」时的拦截。三处各写一份是这类规则最容易长歪的地方
 * （同 `components/building/shapeRules.ts` 的做法）。
 *
 * **服务端仍是唯一权威**：这里只提前拦，报文用与后端一致的错误码（`40000` / `40010`），
 * 让用户看到的提示与真打到服务端时一致，不出现「前端说合法、后端拒了」。
 *
 * 批次 97（契约 §90 / 业务规则 §42）三条口径直接体现在本模块：
 * 1. **额度随等级**：额度 = {@link quotaOf}（`10 + 5 × max(0, 等级 − 1)`，等级空按 0），
 *    与后端 `CharacterService#quotaOf` **同式**——本模块不另立公式，常量只此一处。
 * 2. **严格性分层（§42 R2）**：
 *    - **前端严格**：已分配（`Σ(属性 − 种族值)`）只允许两种状态——「**未分配**」（`Σ = 0`，
 *      五项恰好等于种族值，可以直接建卡）与「**正好用完额度**」（`Σ = 额度`）；
 *      `0 < Σ ≠ 额度`（填了却没填满 / 填超了）→ 拦。
 *    - **后端宽松**：只拦 `Σ > 额度`（`400/40010`），少于额度不拒（兼容演示 / 验收种子）。
 *    - 五项的「空」（`undefined` / `null`）永远合法，与「未分配」（填了但等于种族值）是**两种**状态：
 *      前者不往请求里带数值，后者会带五个等于种族值的数。
 * 3. **切种族整块重置（§42 R3）**：种族值只是**下限**；建卡表单里换种族时由页面把五项**整块写成**
 *    新种族值（已分配归 0、剩余 = 额度）。**这属于 UI 状态，不在本模块**——
 *    本模块只提供纯函数，两个建卡表单各有一个 `watch(raceNumbers)` 调各自的
 *    `applyRaceValuesToAttrs(...)`，`NpcDetailView`（编辑已落库的卡）**不做重置**。
 *
 * （批次 88 / D110）**输入框的上下界**也由本模块给：下界 = 该种族值（每项 ≥ 种族值），
 * 上界 = {@link attrMaxOf}（当前值 + 剩余点数，剩余按**该等级的额度**算）；
 * **玩家卡建卡与 NPC 建卡共用同一份**，不在两个页面里各写一套。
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

/**
 * **建卡基础额度**：等级未填（按 0）/ 0 / 1 时额度都是这个数（契约 §90.3 第 2 条 / 业务规则 §42 R1）。
 *
 * ⚠️ 不再是「总额度」——总额度随等级变化，见 {@link quotaOf}。
 */
export const QUOTA_BASE = 10

/** **每多一级追加的额度**（额度 = `QUOTA_BASE + QUOTA_PER_LEVEL × max(0, 等级 − 1)`，§42 R1）。 */
export const QUOTA_PER_LEVEL = 5

/**
 * 自由分配点的**基础额度 10 点**：批次 97 之前它叫「固定 10 点、不随种族变化」，现在额度随等级变化。
 *
 * 保留这个名字是给既有调用点 / 旧文案一个**无歧义的基础额度别名**（= {@link QUOTA_BASE}）；
 * 需要某一等级的**真实额度**请用 {@link quotaOf}，**不要**再把这个常量当总额度用。
 */
export const FREE_ATTR_POINTS = QUOTA_BASE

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
 * 属性点**总额度** = `10 + 5 × max(0, 等级 − 1)`，等级未填 / `null` / 非有限数一律按 0（§42 R1）。
 *
 * 与后端 `CharacterService#quotaOf` **同一个公式**（建卡与编辑入口共用）。前端另有
 * `NpcDetailView`（编辑页）也调本函数，不再各写一份。
 */
export function quotaOf(level: number | null | undefined): number {
  const effective = typeof level === 'number' && Number.isFinite(level) ? level : 0
  return QUOTA_BASE + QUOTA_PER_LEVEL * Math.max(0, effective - 1)
}

/**
 * 已分配点数 = `Σ(属性 − 种族值)`；没填的项按 0 计。
 *
 * **本函数如实计算**（低到种族值以下时会出现负数）——它是判据函数、**不做夹取**；
 * 正常路径不会为负：表单输入框已用 `min = 种族值` 拦住（批次 88 / D110），
 * 切种族时两个建卡表单会把五项**整块重置**成新种族值（§90.3 第 3 条 / §42 R3）。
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

/** 剩余点数 = 该等级的额度 − 已分配（负 = 超了）。 */
export function remainingPoints(
  input: NpcAttrInput,
  race: RaceAttrNumbers,
  level: number | null | undefined
): number {
  return quotaOf(level) - assignedPoints(input, race)
}

/** 单个属性相对种族值的净增量（表单里那一行的小灰字用）。 */
export function attrDeltaOf(key: NpcAttrKey, input: NpcAttrInput, race: RaceAttrNumbers): number | null {
  const value = input[key]
  return isFilled(value) ? value - race[key] : null
}

/**
 * 单个属性输入框的**输入上限**：`当前值 + 剩余点数`（未填时 = `种族值 + 剩余点数`）。
 *
 * 剩余按**当前等级的额度**算（§90.3 第 2 条：五项输入框的 `max` 随等级变化）；
 * 剩余为 0 时上限 = 当前值 → **加不上去**（契约 §28.6 第 34 条「超过可分配点数时不能增加」）；
 * 剩余为负（历史脏值 / 理论不可达）按 0 处理，避免上限反而小于当前值把输入框卡死。
 *
 * 这只是输入层的便利（`el-input-number` 的 `:max`）；真正的拦截仍在 {@link checkNpcAttrs} + 服务端。
 * **玩家卡建卡与 NPC 建卡共用这一份**（批次 88 / D110 提取，避免两份实现各自长歪）。
 */
export function attrMaxOf(
  key: NpcAttrKey,
  input: NpcAttrInput,
  race: RaceAttrNumbers,
  level: number | null | undefined
): number {
  const current = input[key]
  const base = isFilled(current) ? current : race[key]
  const cap = base + Math.max(remainingPoints(input, race, level), 0)
  // 防御：输入框的 `min` 恒为种族值，而 Element Plus 在 `max < min` 时会往控制台抛错。
  // 正常路径不会出现（`max = 当前值 + 剩余 ≥ 当前值 ≥ 种族值`），但「切种族整块重置」生效前的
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
 * （批次 97 / 契约 §90.2：默认文案已由「属性自由分配点必须合计 10」改成「属性自由分配点超出额度」；
 * 低于种族值时后端另给一句）。这样用户在前端看到的说法，和真打到服务端时看到的一样。
 */
const CODE_40010_SUM_NOTE = '后端返回 40010（属性自由分配点超出额度）'
const CODE_40010_RACE_NOTE = '后端返回 40010（属性不得低于种族值）'

function isFilled(value: number | null | undefined): value is number {
  return typeof value === 'number' && Number.isFinite(value)
}

/**
 * 等级的校验（§25.2 第 1 条 / 业务规则 §42 R4）：**不得为负** → `40000`；非整数也在这里拦
 * （服务端只写「整数」，`el-input-number` 已按 `:precision="0"` 与 `:min="0"` 取整，这里只是兜底）。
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
 * **职业等级**的校验（批次 97 / 契约 §90.1 的第 2、3 条 / 业务规则 §42 R4）。
 *
 * 1. 非整数 → `40000`（输入框已 `:precision="0"`，这里兜底）；
 * 2. 为负 → `40000`（「职业等级不得为负」）；
 * 3. 有值但没有职业（`professionId` 为空 / 空白）→ `40000`（「无职业的角色卡不能提交职业等级」）。
 *
 * 返回 `null` = 通过；`professionLevel` 为 `null` / `undefined` = 没填，也通过（不传就不写列）。
 */
export function checkNpcProfessionLevel(
  professionId: string | null | undefined,
  professionLevel: number | null | undefined
): AttrIssue | null {
  if (professionLevel === null || professionLevel === undefined) {
    return null
  }
  if (!Number.isFinite(professionLevel) || !Number.isInteger(professionLevel)) {
    return { code: 40000, text: `职业等级必须是整数（当前 ${professionLevel}）→ 后端返回 40000` }
  }
  if (professionLevel < 0) {
    return {
      code: 40000,
      text: `职业等级不能为负（当前 ${professionLevel}）→ 后端返回 40000（职业等级不得为负）`
    }
  }
  if (!(professionId ?? '').trim()) {
    return {
      code: 40000,
      text: '无职业的角色卡不能提交职业等级：请先选一个职业，或把职业等级留在 0 → 后端返回 40000（无职业不能有职业等级）'
    }
  }
  return null
}

/** {@link checkNpcAttrs} 的可选项。 */
export interface CheckNpcAttrsOptions {
  /**
   * 是否用**前端严格口径**（业务规则 §42 R2）：只允许「一点没分配」或「正好用完额度」两种，
   * `0 < Σ(属性 − 种族值) ≠ 额度` 一律拦。
   *
   * 默认 `true`（两份建卡表单都是这个口径）；传 `false` 退化成**后端口径**（只拦「超过额度」，
   * 少于额度 / 填了没填满都不拒），供将来复用同一份判据时按调用方选严格性，不必再抄一份公式。
   */
  requireExactQuota?: boolean
}

/**
 * 属性的校验：**契约 §25.2 第 2/3/4/5 条 + §90.1 第 7 条 + §90.3 第 4 条，顺序逐条对齐**
 * （返回第一条不满足的就够，但这里把全部不满足的都返回，好让表单一次把问题说全）。
 *
 * 1. 只给一部分 → `40000`（「五项属性必须同时提供」）；
 * 2. 任一项为负 → `40000`；
 * 3. 任一项 < 该种族族值 → `40010`；
 * 4. **已分配**这一档只认两种合法状态（**前端严格口径**，§42 R2 / §90.3 第 4 条）：
 *    「**未分配**」（`Σ = 0`，五项恰好 = 种族值）或「**正好用完额度**」（`Σ = 额度`）；
 *    `0 < Σ ≠ 额度` → `40010`（`options.requireExactQuota === false` 时只判 `Σ > 额度`，即后端口径）。
 *
 * 额度 = {@link quotaOf}(`level`) = `10 + 5 × max(0, 等级 − 1)`；`level` 未填按 0 → 额度 10。
 *
 * 五项都不给 → 返回空数组（合法，§25.2 第 6 条）。
 */
export function checkNpcAttrs(
  input: NpcAttrInput,
  race: RaceAttrNumbers,
  level: number | null | undefined,
  options: CheckNpcAttrsOptions = {}
): AttrIssue[] {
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

  // 第 5 条：**已分配**这一档只有两种合法状态——「一点没分配」或「正好用完额度」
  //
  // 语义（批次 97 用户 2026-11-12 补拍板 / 契约 §90.3 第 4 条 / 业务规则 §42 R2）：
  // - **未分配**（`Σ = 0`，五项恰好等于种族值）：合法。用户选「一点没分配视为合法」，
  //   这样「五项被切种族整块填成种族值 + 只填身份 / 等级」也能直接建卡，不会因为漏点分配被挡住；
  // - **正好用完额度**（`Σ = 额度`）：合法（前端**严格**口径，§42 R2）；
  // - **填了却没填满额度**（`0 < Σ ≠ 额度`）：拦 → `40010`。这才是严格口径真正要防的那种。
  //
  // 注意不要把它写成「`Σ = 0` 或 `Σ = 额度` 两个魔数」——这里表达的是「未分配 / 已用满」这两种**语义**，
  // 所以判据写成「未分配不拦，其余必须等于额度」（后端口径 `requireExactQuota: false` 时只判
  // `assigned > quota`，即只拦超额、连「填了没填满」也放行）。
  if (issues.length === 0) {
    const quota = quotaOf(level)
    const assigned = assignedPoints(input, race)
    const levelText = level === null || level === undefined ? '未填（按 0 算）' : String(level)
    /** 未分配 = 五项恰好都是该种族的种族值（`Σ = 0`）——合法，见上面注释。 */
    const notAllocatedYet = assigned === 0
    const exact = options.requireExactQuota !== false
    const rejected = exact ? !notAllocatedYet && assigned !== quota : assigned > quota
    if (rejected) {
      const diff = assigned - quota
      const diffText = diff > 0 ? `多 ${diff} 点` : `少 ${-diff} 点`
      issues.push({
        code: 40010,
        text:
          `已分配 ${assigned} 点：要分配就必须正好用完额度 ${quota} 点` +
          `（额度 = 10 + 5 × max(0, 等级 − 1)，当前等级 ${levelText}；${diffText}，剩余 ${quota - assigned} 点）。` +
          '一点没分配（五项 = 种族值）可以直接建卡；' +
          `→ ${CODE_40010_SUM_NOTE}`
      })
    }
  }

  return issues
}
