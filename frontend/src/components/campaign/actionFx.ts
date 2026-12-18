/**
 * 战役桌面角色动效 · 第三、四层：**动作反馈表演库 + 队列编排的纯时间轴**（D184 / 契约 §162）。
 *
 * 与 `moveMotion.ts` / `tokenFx.ts` 同一纪律：本模块不做任何 IO、不读时钟、不用随机数，
 * 3D 与 2D 两套渲染器、以及页面层的队列编排共用这里的数学与决策；渲染器只负责按采样结果画。
 *
 * ## 第三层：按「效果类型」选表演（不按武器 / 技能 / 物品的名字）
 *
 * 输入 = 后端**即时回执**（`actionType`、目标、`isHit`、`damageValue`、`healthBefore/After`、
 * `hitRolls[]`、`triggeredBuffs`、`targetResults[]`）+ 技能 / 物品**定义字段**
 * （`damageValue`、`healAmount`、`effectRange`、`attackRange`、`useRange`、`reviveEffect`、
 * `buffDurationRounds`、`rangeType`）。
 *
 * 效果类型（固定表演库）：
 * - `SINGLE_DAMAGE` 单体伤害：飘红色 `-N` + 目标受击抖动 + 冲击环；
 * - `AREA_DAMAGE` 范围伤害：范围技能**每个目标各自**一条（各自 `-N`、各自受击）；
 * - `HEAL` 治疗：飘绿色 `+N` + 柔和扩散环；
 * - `REVIVE` 复活：金色 `复活` + 光环；
 * - `BUFF` 增益：蓝色 `增益` + 上升光环；
 * - `MISS` 未命中：灰白 `未命中` + 目标闪避抖动；
 * - `SAY` 对话：行动者头顶悬浮短句 / 省略号 + 声波脉冲；
 * - `GIVE_ITEM` 赠予：小包裹光点从行动者飞向目标 + 金色 `赠予`；
 * - `EXPLORE` 探索：行动者脚下紫色扩散环 + `探索`；
 * - `FALLBACK` 兜底：认不出的新效果播中性小脉冲 + `效果`；
 * - `NONE`：不发表演（`MOVE` 已有第一层移动动画、`END_TURN` 无演出）。
 *
 * 近战 / 远程按**定义的距离字段**区分（用户 2026-12-17 拍板 ②）：
 * `attackRange`（武器）/ `useRange`（技能 / 物品）> 1 格 → `BOLT` 光弹飞行；≤ 1 格 → `DASH` 前冲；
 * 目标是行动者自己（同格 / 同 ID）→ `PULSE` 原地脉冲。缺定义按后端默认值 1 兜底。
 *
 * ## 第四层：编排与节流
 *
 * - 同一动作的多个目标在**同一段表演内**并行展示、按目标序做 ≤ 45ms 的轻微错峰；
 * - **整段演出总时长封顶 `FX_TOTAL_CAP_MS = 1000` ms**（错峰被压缩，保证最后一条也在封顶内结束）；
 * - 多个演出同时到达时由**页面层**排队串行播放（本模块提供 `planActionFx` / `sampleActionFx`）；
 * - `applyReducedMotion(plan)`：`prefers-reduced-motion` 下跳过一切位移动画（`motion = NONE`、
 *   不抖动、不飞行、不扩散），只保留结果提示文字；
 * - 玩家可跳过或加速由页面层按 `sampleActionFx(plan, effectiveElapsed)` 的同一时间轴驱动；
 * - 只读标尺 `data-action-fx` 的格式由 `formatActionFxMarker` 固定：
 *   `kind,motion,progress,cueIndex,cueCount,text,targetId,reduced`（共 8 段；progress 三位小数）。
 */

export type ActionFxKind =
  | 'SINGLE_DAMAGE'
  | 'AREA_DAMAGE'
  | 'HEAL'
  | 'REVIVE'
  | 'BUFF'
  | 'MISS'
  | 'SAY'
  | 'GIVE_ITEM'
  | 'EXPLORE'
  | 'FALLBACK'
  | 'NONE'

export type ActionFxMotion = 'DASH' | 'BOLT' | 'PULSE' | 'NONE'

/** 一格坐标（0 起；与桌面 `rowNo` / `colNo` 同口径）。 */
export interface FxCell {
  rowNo: number
  colNo: number
}

/** 即时回执 `targetResults[]` 的一项（只列本模块读的字段，全部可缺省以兼容老后端）。 */
export interface ActionFxTargetResult {
  targetCampaignCharacterId?: string | null
  isHit?: number | null
  hitValue?: number | null
  hitRoll?: number | null
  critical?: boolean | null
  damageValue?: number | null
  healValue?: number | null
  healthBefore?: number | null
  healthAfter?: number | null
}

/** 即时回执里本模块读取的最小字段集（结构上是 `CampaignActionView` 的子集）。 */
export interface ActionFxReceipt {
  actionType: string
  actorCampaignCharacterId: string
  targetCampaignCharacterId?: string | null
  skillId?: string | null
  itemId?: string | null
  hitValue?: number | null
  hitRoll?: number | null
  isHit?: number | null
  damageValue?: number | null
  healthBefore?: number | null
  healthAfter?: number | null
  sayText?: string | null
  hitRolls?: Array<{
    targetCampaignCharacterId?: string | null
    hitValue?: number | null
    hitRoll?: number | null
    isHit?: number | null
    critical?: boolean | null
  }> | null
  triggeredBuffs?: unknown[] | null
  targetResults?: ActionFxTargetResult[] | null
}

/** 技能 / 物品 / 武器定义上选表演要读的字段（读不到的一律走各自默认值）。 */
export interface ActionFxDefinition {
  damageValue?: number | null
  healAmount?: number | null
  effectRange?: number | null
  attackRange?: number | null
  useRange?: number | null
  reviveEffect?: number | null
  buffDurationRounds?: number | null
  rangeType?: string | null
  itemType?: string | null
}

/** `planActionFx` 的输入。 */
export interface ActionFxInput {
  receipt: ActionFxReceipt
  /** `WEAPON_DAMAGE` 传武器定义（空手传 null）；`SKILL_*` 传技能定义；`ITEM_USE` / `GIVE_ITEM` 传物品定义。 */
  definition?: ActionFxDefinition | null
  /** 行动者 ID（缺省 = `receipt.actorCampaignCharacterId`）。 */
  actorId?: string | null
  /** 战役角色卡 ID → 当前所在格（从 `/board.characters` 取；不在图上的角色没有条目）。 */
  positions?: Record<string, FxCell> | null
}

/** 一条表演指令（一个作用目标一条）。 */
export interface ActionFxCue {
  index: number
  kind: Exclude<ActionFxKind, 'NONE'>
  motion: ActionFxMotion
  /** 飘字 / 标尺里的短文本（伤害 `-N`、治疗 `+N`、`未命中`、`增益` 等）。 */
  text: string
  color: string
  actorId: string
  targetId: string | null
  from: FxCell | null
  to: FxCell | null
  /** 目标是否做受击 / 闪避抖动。 */
  shake: boolean
  /** 是否画扩散环（治疗 / 增益 / 复活 / 探索 / 冲击 / 兜底）。 */
  pulse: boolean
  /** 本段从整段开始起算的起点（毫秒，含错峰）。 */
  startMs: number
  /** 位移 / 飞行持续（DASH 170ms、BOLT 170ms、PULSE / NONE 0）。 */
  travelMs: number
  /** 命中 / 受击开始的时刻（相对本段起点；DASH 取前冲顶点、BOLT 取到达时刻、PULSE 取 0）。 */
  impactAtMs: number
  /** 飘字持续（毫秒）。 */
  floatMs: number
  /** 本段总寿命 = impactAtMs + floatMs。 */
  lifeMs: number
}

/** 整段表演计划（页面层排队一项 = 一个 plan）。 */
export interface ActionFxPlan {
  cues: ActionFxCue[]
  /** 整段总时长（毫秒，≤ `FX_TOTAL_CAP_MS`）；无表演 = 0。 */
  durationMs: number
  /** 是否已按 `prefers-reduced-motion` 降级（只留结果提示）。 */
  reduced: boolean
}

/** 采样后一条表演的逐帧状态（渲染器直接拿来画）。 */
export interface ActionFxCueSample {
  cue: ActionFxCue
  started: boolean
  active: boolean
  /** 本段内进度 [0, 1]。 */
  localProgress: number
  /** DASH / BOLT 位移 / 飞行进度 [0, 1]；PULSE / NONE 恒 1。 */
  travel01: number
  /** 命中后的受击进度 [0, 1]（未到命中时刻 = 0）。 */
  impact01: number
  /** 飘字进度 [0, 1]（未到命中时刻 = 0）。 */
  float01: number
  /** DASH 前冲位移量（0 → 1 → 0 的正弦；格数乘数由渲染器乘 `FX_DASH_FRACTION`）。 */
  dash01: number
  /** BOLT 飞行进度 [0, 1]（非 BOLT 恒 0）。 */
  bolt01: number
  /** 目标受击 / 闪避抖动偏移（-1 ~ 1；非抖动或已结束 = 0）。 */
  shake: number
  /** 扩散环进度 [0, 1]（不画环 = 0）。 */
  pulse01: number
  /** 飘字不透明度 [0, 1]（淡入快、末段淡出）。 */
  textOpacity: number
}

/** 一帧采样结果（页面层写标尺、两套渲染器画图共用）。 */
export interface ActionFxSample {
  active: boolean
  done: boolean
  elapsedMs: number
  durationMs: number
  /** 整段进度 [0, 1]。 */
  progress: number
  /** 当前主导段下标（第一段活动段；全部结束取最后一段；空计划为 -1）。 */
  primaryIndex: number
  kind: ActionFxKind
  motion: ActionFxMotion
  reduced: boolean
  cues: ActionFxCueSample[]
  /** 只读标尺 `data-action-fx` 的完整字符串。 */
  marker: string
}

// ---------------------------------------------------------------- 口径常量

/** 整段演出总时长封顶（毫秒，用户口径「约 1 秒量级」）。 */
export const FX_TOTAL_CAP_MS = 1000
/** 前冲 / 光弹飞行 / 原地脉冲的位移阶段时长（毫秒）。 */
export const FX_TRAVEL_MS = 170
/** 受击抖动 / 冲击环扩散时长（毫秒）。 */
export const FX_IMPACT_MS = 170
/** 飘字持续（上升 + 淡出，毫秒）。 */
export const FX_FLOAT_MS = 520
/** `prefers-reduced-motion` 下只留结果提示时的文字时长（毫秒）。 */
export const FX_REDUCED_FLOAT_MS = 440
/** 多目标之间的轻微错峰上限（毫秒；总时长封顶时会被压缩）。 */
export const FX_STAGGER_MS = 45
/** DASH 前冲的最大位移（格）。 */
export const FX_DASH_FRACTION = 0.42
/** 受击抖动幅度（格）。 */
export const FX_SHAKE_CELLS = 0.07
/** 飘字上升幅度（格）。 */
export const FX_TEXT_RISE_CELLS = 0.5
/** 6 的后端默认攻击距离 / 使用距离（定义缺失时按「空 = 1」兜底）。 */
const DEFAULT_RANGE = 1

/** 固定表演库的全部效果类型（不含 `NONE`）。 */
export const ACTION_FX_KINDS: ActionFxKind[] = [
  'SINGLE_DAMAGE',
  'AREA_DAMAGE',
  'HEAL',
  'REVIVE',
  'BUFF',
  'MISS',
  'SAY',
  'GIVE_ITEM',
  'EXPLORE',
  'FALLBACK'
]

/** 效果类型 → 主色（飘字 / 光弹 / 扩散环；2D 与 3D 共用）。 */
export function fxColorOf(kind: ActionFxKind): string {
  switch (kind) {
    case 'SINGLE_DAMAGE':
      return '#ff5a4d'
    case 'AREA_DAMAGE':
      return '#ff8a3d'
    case 'HEAL':
      return '#3ddc84'
    case 'REVIVE':
      return '#ffd54a'
    case 'BUFF':
      return '#5ab8ff'
    case 'MISS':
      return '#e2e8f0'
    case 'SAY':
      return '#ffffff'
    case 'GIVE_ITEM':
      return '#ffd166'
    case 'EXPLORE':
      return '#a78bfa'
    case 'FALLBACK':
      return '#cbd5e1'
    default:
      return '#cbd5e1'
  }
}

/** 效果类型 → 中文名（UI 提示 / 标尺说明）。 */
export function fxKindLabel(kind: ActionFxKind): string {
  switch (kind) {
    case 'SINGLE_DAMAGE':
      return '单体伤害'
    case 'AREA_DAMAGE':
      return '范围伤害'
    case 'HEAL':
      return '治疗'
    case 'REVIVE':
      return '复活'
    case 'BUFF':
      return '增益'
    case 'MISS':
      return '未命中'
    case 'SAY':
      return '对话'
    case 'GIVE_ITEM':
      return '赠予'
    case 'EXPLORE':
      return '探索'
    case 'FALLBACK':
      return '兜底'
    default:
      return '无'
  }
}

// ---------------------------------------------------------------- 内部工具

function numOrNull(value: unknown): number | null {
  return typeof value === 'number' && Number.isFinite(value) ? value : null
}

function clamp01(value: number): number {
  if (!Number.isFinite(value)) {
    return 0
  }
  return Math.max(0, Math.min(1, value))
}

function sameCell(a: FxCell | null, b: FxCell | null): boolean {
  return !!a && !!b && a.rowNo === b.rowNo && a.colNo === b.colNo
}

/** 逐目标结果：优先即时回执的 `targetResults[]`；老后端没有时退回顶层字段 / `hitRolls[]`。 */
interface Outcome {
  targetId: string | null
  isHit: number | null
  hitValue: number | null
  hitRoll: number | null
  critical: boolean | null
  damageValue: number | null
  healValue: number | null
  healthBefore: number | null
  healthAfter: number | null
}

function outcomesOf(receipt: ActionFxReceipt): Outcome[] {
  const raw = receipt.targetResults
  if (Array.isArray(raw) && raw.length > 0) {
    return raw.map((row) => {
      const hitRoll = numOrNull(row.hitRoll)
      return {
        targetId: row.targetCampaignCharacterId ?? null,
        isHit: numOrNull(row.isHit),
        hitValue: numOrNull(row.hitValue),
        hitRoll,
        critical: typeof row.critical === 'boolean' ? row.critical : hitRoll === 20 ? true : null,
        damageValue: numOrNull(row.damageValue),
        healValue: numOrNull(row.healValue),
        healthBefore: numOrNull(row.healthBefore),
        healthAfter: numOrNull(row.healthAfter)
      }
    })
  }
  const before = numOrNull(receipt.healthBefore)
  const after = numOrNull(receipt.healthAfter)
  const hasTopLevel =
    (receipt.targetCampaignCharacterId ?? null) !== null ||
    numOrNull(receipt.isHit) !== null ||
    numOrNull(receipt.damageValue) !== null ||
    before !== null ||
    after !== null
  if (hasTopLevel) {
    const hitRoll = numOrNull(receipt.hitRoll)
    return [
      {
        targetId: receipt.targetCampaignCharacterId ?? null,
        isHit: numOrNull(receipt.isHit),
        hitValue: numOrNull(receipt.hitValue),
        hitRoll,
        critical: hitRoll === 20 ? true : hitRoll === null ? null : false,
        damageValue: numOrNull(receipt.damageValue),
        healValue:
          receipt.actionType === 'ITEM_USE' && before !== null && after !== null
            ? Math.max(0, after - before)
            : null,
        healthBefore: before,
        healthAfter: after
      }
    ]
  }
  if (Array.isArray(receipt.hitRolls) && receipt.hitRolls.length > 0) {
    return receipt.hitRolls.map((roll) => {
      const hitRoll = numOrNull(roll.hitRoll)
      return {
        targetId: roll.targetCampaignCharacterId ?? null,
        isHit: numOrNull(roll.isHit),
        hitValue: numOrNull(roll.hitValue),
        hitRoll,
        critical: typeof roll.critical === 'boolean' ? roll.critical : hitRoll === 20 ? true : null,
        damageValue: null,
        healValue: null,
        healthBefore: null,
        healthAfter: null
      }
    })
  }
  return []
}

interface CueDraft {
  kind: Exclude<ActionFxKind, 'NONE'>
  motion: ActionFxMotion
  text: string
  actorId: string
  targetId: string | null
  from: FxCell | null
  to: FxCell | null
  shake: boolean
  pulse: boolean
}

function draft(
  kind: Exclude<ActionFxKind, 'NONE'>,
  motion: ActionFxMotion,
  text: string,
  actorId: string,
  targetId: string | null,
  from: FxCell | null,
  to: FxCell | null,
  shake: boolean,
  pulse: boolean
): CueDraft {
  return { kind, motion, text, actorId, targetId, from, to, shake, pulse }
}

function shortSayText(text: string | null | undefined): string {
  const trimmed = (text ?? '').replace(/\s+/g, ' ').trim()
  if (trimmed === '') {
    return '…'
  }
  return trimmed.length > 16 ? trimmed.slice(0, 16) + '…' : trimmed
}

/**
 * 伤害显示口径（2026-12-18 用户口径）：伤害算出负值时按 0 显示。
 * `null` / `undefined` / 非数字显示 `—`（不适用本行动）；0 与负数都显示 `0`。
 */
export function displayDamageValue(value: number | null | undefined): string {
  if (value === null || value === undefined || !Number.isFinite(value)) {
    return '—'
  }
  return String(Math.max(0, value))
}

/** 飘字用的伤害文本：正伤害显示 `-N`，0 或负数显示 `0`（不出现 `-0` / `--30`）。 */
function formatDamageFloat(value: number | null): string {
  const safe = value === null ? 0 : Math.max(0, value)
  return safe === 0 ? '0' : `-${safe}`
}

// ---------------------------------------------------------------- 第三层：选表演

/**
 * 输入即时回执 + 定义字段 → 输出**一段**表演计划（按效果类型选库，不按名字）。
 *
 * 纯函数：不读时钟 / 环境变量 / 随机数；同输入永远同输出。`positions` 缺失时
 * `from` / `to` 为 null（渲染器跳过位移，仅凭目标 ID 尝试定位），不影响选型。
 */
export function planActionFx(input: ActionFxInput): ActionFxPlan {
  const receipt = input.receipt
  const def = input.definition ?? null
  const actionType = String(receipt.actionType ?? '').trim().toUpperCase()
  const actorId = input.actorId ?? receipt.actorCampaignCharacterId
  const positions = input.positions ?? {}
  const from = positions[actorId] ?? null
  const cellOf = (id: string | null): FxCell | null => (id && positions[id] ? positions[id] : null)

  const defDamage = numOrNull(def?.damageValue) ?? 0
  const defHeal = numOrNull(def?.healAmount) ?? 0
  const defEffectRange = numOrNull(def?.effectRange) ?? 0
  const isAreaDef = def?.rangeType === 'AREA' || (def?.rangeType == null && defEffectRange > 0)
  const rawUseRange = numOrNull(def?.useRange)
  const useRange = rawUseRange === null ? DEFAULT_RANGE : rawUseRange
  const rawAttackRange = numOrNull(def?.attackRange)
  const attackRange = rawAttackRange === null ? DEFAULT_RANGE : rawAttackRange
  const reviveEffect = (numOrNull(def?.reviveEffect) ?? 0) === 1
  const buffRounds = numOrNull(def?.buffDurationRounds) ?? 0
  /** 定义距离字段 > 1 格 → 光弹；≤ 1 格 → 前冲。 */
  const rangeMotion = (rangeField: number): ActionFxMotion => (rangeField > 1 ? 'BOLT' : 'DASH')
  /** 目标是行动者自己 → 原地脉冲；否则按定义距离区分前冲 / 光弹。 */
  const motionFor = (targetId: string | null, to: FxCell | null, rangeField: number): ActionFxMotion => {
    if (targetId !== null && targetId === actorId) {
      return 'PULSE'
    }
    if (sameCell(from, to)) {
      return 'PULSE'
    }
    return rangeMotion(rangeField)
  }

  const drafts: CueDraft[] = []
  const outs = outcomesOf(receipt)

  const pushDamage = (area: boolean, rangeField: number): void => {
    for (const out of outs) {
      const to = cellOf(out.targetId)
      const motion = motionFor(out.targetId, to, rangeField)
      if (out.isHit === 0) {
        drafts.push(draft('MISS', motion, '未命中', actorId, out.targetId, from, to, true, false))
      } else if (out.isHit === 1 || out.damageValue !== null) {
        const kind = area ? 'AREA_DAMAGE' : 'SINGLE_DAMAGE'
        drafts.push(draft(kind, motion, formatDamageFloat(out.damageValue), actorId, out.targetId, from, to, true, true))
      } else {
        drafts.push(draft('FALLBACK', 'PULSE', '效果', actorId, out.targetId ?? actorId, from, to ?? from, false, true))
      }
    }
  }

  switch (actionType) {
    case 'WEAPON_DAMAGE': {
      pushDamage(false, attackRange)
      break
    }
    case 'SKILL_DAMAGE': {
      pushDamage(isAreaDef, useRange)
      break
    }
    case 'SKILL_CAST': {
      const dealsDamage = defDamage > 0 || outs.some((out) => out.isHit !== null || out.damageValue !== null)
      if (dealsDamage) {
        pushDamage(isAreaDef, useRange)
      } else if (reviveEffect && outs.some((out) => out.healthBefore !== null && out.healthBefore <= 0)) {
        for (const out of outs) {
          const to = cellOf(out.targetId)
          drafts.push(
            draft('REVIVE', motionFor(out.targetId, to, useRange), '复活', actorId, out.targetId, from, to, false, true)
          )
        }
      } else if (buffRounds > 0) {
        const targets = outs.length > 0 ? outs.map((out) => out.targetId) : [actorId]
        for (const targetId of targets) {
          const to = cellOf(targetId)
          drafts.push(draft('BUFF', 'PULSE', '增益', actorId, targetId, from, to ?? from, false, true))
        }
      } else {
        const first = outs[0] ?? null
        drafts.push(
          draft('FALLBACK', 'PULSE', '效果', actorId, first?.targetId ?? actorId, from, cellOf(first?.targetId ?? null) ?? from, false, true)
        )
      }
      break
    }
    case 'ITEM_USE': {
      for (const out of outs) {
        const to = cellOf(out.targetId)
        const motion = motionFor(out.targetId, to, useRange)
        const healed =
          out.healValue !== null
            ? out.healValue
            : out.healthBefore !== null && out.healthAfter !== null
              ? Math.max(0, out.healthAfter - out.healthBefore)
              : null
        const revived =
          reviveEffect &&
          out.healthBefore !== null &&
          out.healthBefore <= 0 &&
          (out.healthAfter === null || out.healthAfter > 0)
        const hasHeal = (healed !== null && healed > 0) || defHeal > 0
        if (revived) {
          drafts.push(draft('REVIVE', motion, '复活', actorId, out.targetId, from, to, false, true))
        } else if (hasHeal) {
          drafts.push(
            draft(
              'HEAL',
              motion,
              `+${healed !== null && healed > 0 ? healed : defHeal}`,
              actorId,
              out.targetId,
              from,
              to,
              false,
              true
            )
          )
        } else if (buffRounds > 0) {
          drafts.push(draft('BUFF', 'PULSE', '增益', actorId, out.targetId, from, to ?? from, false, true))
        } else {
          drafts.push(draft('FALLBACK', 'PULSE', '效果', actorId, out.targetId, from, to ?? from, false, true))
        }
      }
      break
    }
    case 'SAY': {
      const targetId = receipt.targetCampaignCharacterId ?? actorId
      const to = cellOf(targetId) ?? from
      drafts.push(draft('SAY', 'PULSE', shortSayText(receipt.sayText), actorId, targetId, from, to, false, true))
      break
    }
    case 'GIVE_ITEM': {
      const targetId = receipt.targetCampaignCharacterId ?? null
      const to = cellOf(targetId)
      const motion: ActionFxMotion = targetId !== null && targetId !== actorId && !sameCell(from, to) ? 'BOLT' : 'PULSE'
      drafts.push(draft('GIVE_ITEM', motion, '赠予', actorId, targetId, from, to, false, true))
      break
    }
    case 'EXPLORE': {
      drafts.push(draft('EXPLORE', 'PULSE', '探索', actorId, actorId, from, from, false, true))
      break
    }
    case 'MOVE':
    case 'END_TURN': {
      // 已知但无第三层表演：MOVE 由第一层移动动画负责；END_TURN 纯状态切换。
      return { cues: [], durationMs: 0, reduced: false }
    }
    default: {
      // 认不出的新效果：中性小脉冲兜底（不猜语义、不报错）。
      const targetId = receipt.targetCampaignCharacterId ?? actorId
      const to = cellOf(targetId) ?? from
      drafts.push(draft('FALLBACK', 'PULSE', '效果', actorId, targetId, from, to, false, true))
      break
    }
  }

  // 适用行动但没有任何可用结果（例如回执缺字段 / 空作用集合）→ 中性兜底，保证「每次行动都有反馈」。
  if (drafts.length === 0 && actionType !== 'MOVE' && actionType !== 'END_TURN') {
    const targetId = receipt.targetCampaignCharacterId ?? actorId
    drafts.push(draft('FALLBACK', 'PULSE', '效果', actorId, targetId, from, cellOf(targetId) ?? from, false, true))
  }

  return assemblePlan(drafts, false)
}

/** 给每条草稿排时间：位移 / 受击 / 飘字按运动类型取不同相位；整段总时长封顶。 */
function assemblePlan(drafts: CueDraft[], reduced: boolean): ActionFxPlan {
  if (drafts.length === 0) {
    return { cues: [], durationMs: 0, reduced }
  }
  const floatMs = reduced ? FX_REDUCED_FLOAT_MS : FX_FLOAT_MS
  const timing = drafts.map((item) => {
    const motion: ActionFxMotion = reduced ? 'NONE' : item.motion
    let travelMs = 0
    let impactAtMs = 0
    if (motion === 'DASH') {
      travelMs = FX_TRAVEL_MS
      impactAtMs = Math.round(FX_TRAVEL_MS / 2) // 前冲顶点即命中
    } else if (motion === 'BOLT') {
      travelMs = FX_TRAVEL_MS
      impactAtMs = FX_TRAVEL_MS // 光弹到达即命中
    }
    return { motion, travelMs, impactAtMs, floatMs, lifeMs: impactAtMs + floatMs }
  })
  const maxLife = Math.max(...timing.map((t) => t.lifeMs))
  const maxStart = Math.max(0, FX_TOTAL_CAP_MS - maxLife)
  const stagger =
    timing.length > 1 ? Math.min(FX_STAGGER_MS, Math.floor(maxStart / (timing.length - 1))) : 0
  const cues: ActionFxCue[] = drafts.map((item, index) => {
    const t = timing[index]
    return {
      index,
      kind: item.kind,
      motion: t.motion,
      text: item.text,
      color: fxColorOf(item.kind),
      actorId: item.actorId,
      targetId: item.targetId,
      from: item.from,
      to: item.to,
      shake: reduced ? false : item.shake,
      pulse: item.pulse && !reduced,
      startMs: stagger * index,
      travelMs: t.travelMs,
      impactAtMs: t.impactAtMs,
      floatMs: t.floatMs,
      lifeMs: t.lifeMs
    }
  })
  // 浮点极端情况（DASH 半程取整）：显式再夹一次封顶。
  const durationMs = Math.min(
    FX_TOTAL_CAP_MS,
    Math.max(...cues.map((cue) => cue.startMs + cue.lifeMs))
  )
  return { cues, durationMs, reduced }
}

/**
 * `prefers-reduced-motion`：跳过位移动画（前冲 / 光弹 / 抖动 / 扩散），只保留结果提示文字。
 * 幂等；不修改入参（返回新计划）。
 */
export function applyReducedMotion(plan: ActionFxPlan): ActionFxPlan {
  if (plan.reduced || plan.cues.length === 0) {
    return plan
  }
  const drafts: CueDraft[] = plan.cues.map((cue) => ({
    kind: cue.kind,
    motion: 'NONE',
    text: cue.text,
    actorId: cue.actorId,
    targetId: cue.targetId,
    from: cue.from,
    to: cue.to,
    shake: false,
    pulse: false
  }))
  return assemblePlan(drafts, true)
}

/** 不在棋盘上的角色也可给坐标的辅助：把 `/board.characters` 投影成 `positions`。 */
export function positionsOfCharacters(
  characters: Array<{ campaignCharacterId: string; rowNo?: number | null; colNo?: number | null }> | null | undefined
): Record<string, FxCell> {
  const map: Record<string, FxCell> = {}
  for (const row of characters ?? []) {
    if (typeof row.rowNo === 'number' && typeof row.colNo === 'number') {
      map[row.campaignCharacterId] = { rowNo: row.rowNo, colNo: row.colNo }
    }
  }
  return map
}

// ---------------------------------------------------------------- 第四层：采样

/**
 * 把计划采样到 `elapsedMs`（有效时间，已由页面层扣除跳过 / 加速）。
 * 纯函数；返回的 `marker` 即写到画布 `data-action-fx` 的只读标尺。
 */
export function sampleActionFx(plan: ActionFxPlan, elapsedMs: number): ActionFxSample {
  const duration = plan.durationMs
  const elapsed = Math.max(0, Number.isFinite(elapsedMs) ? elapsedMs : 0)
  if (plan.cues.length === 0 || duration <= 0) {
    return {
      active: false,
      done: true,
      elapsedMs: elapsed,
      durationMs: 0,
      progress: 1,
      primaryIndex: -1,
      kind: 'NONE',
      motion: 'NONE',
      reduced: plan.reduced,
      cues: [],
      marker: formatActionFxMarker('NONE', 'NONE', 1, -1, 0, '', null, plan.reduced)
    }
  }
  const done = elapsed >= duration
  const progress = clamp01(elapsed / duration)
  const cues: ActionFxCueSample[] = plan.cues.map((cue) => {
    const localMs = elapsed - cue.startMs
    const started = localMs >= 0
    const active = started && localMs < cue.lifeMs && !done
    const localProgress = started ? clamp01(localMs / cue.lifeMs) : 0
    const travel01 =
      cue.motion === 'DASH' || cue.motion === 'BOLT'
        ? clamp01(localMs / Math.max(1, cue.travelMs))
        : 1
    const impactReached = started && localMs >= cue.impactAtMs
    const impact01 = impactReached ? clamp01((localMs - cue.impactAtMs) / FX_IMPACT_MS) : 0
    const float01 = impactReached ? clamp01((localMs - cue.impactAtMs) / Math.max(1, cue.floatMs)) : 0
    const dash01 =
      cue.motion === 'DASH' && started ? Math.sin(Math.PI * clamp01(localMs / Math.max(1, cue.travelMs))) : 0
    const bolt01 = cue.motion === 'BOLT' && started ? travel01 : 0
    const shake =
      cue.shake && impactReached && impact01 < 1
        ? Math.sin(impact01 * Math.PI * 6) * (1 - impact01)
        : 0
    const pulse01 = cue.pulse
      ? cue.motion === 'PULSE'
        ? started
          ? clamp01(localMs / FX_IMPACT_MS)
          : 0
        : impactReached
          ? impact01
          : 0
      : 0
    const textOpacity = impactReached
      ? Math.min(1, float01 / 0.12) * (float01 > 0.72 ? Math.max(0, 1 - (float01 - 0.72) / 0.28) : 1)
      : 0
    return {
      cue,
      started,
      active,
      localProgress,
      travel01,
      impact01,
      float01,
      dash01,
      bolt01,
      shake,
      pulse01,
      textOpacity
    }
  })
  let primaryIndex = cues.findIndex((row) => row.active)
  if (primaryIndex < 0) {
    primaryIndex = elapsed <= 0 ? 0 : plan.cues.length - 1
  }
  const primary = cues[primaryIndex]
  const active = !done && cues.some((row) => row.started)
  const kind: ActionFxKind = primary ? primary.cue.kind : 'NONE'
  const motion: ActionFxMotion = primary ? primary.cue.motion : 'NONE'
  const marker = formatActionFxMarker(
    kind,
    motion,
    progress,
    primaryIndex,
    plan.cues.length,
    primary ? primary.cue.text : '',
    primary ? primary.cue.targetId : null,
    plan.reduced
  )
  return {
    active,
    done,
    elapsedMs: elapsed,
    durationMs: duration,
    progress,
    primaryIndex,
    kind,
    motion,
    reduced: plan.reduced,
    cues,
    marker
  }
}

/** 标尺文本清洗：逗号 / 换行会破坏分段，替换为空格。 */
function markerSafe(text: string): string {
  return String(text ?? '')
    .replace(/[,\r\n]+/g, ' ')
    .trim()
}

/**
 * 只读标尺 `data-action-fx` 的固定格式（8 段）：
 * `kind,motion,progress,cueIndex,cueCount,text,targetId,reduced`
 * - `progress`：整段进度，三位小数；
 * - `text`：当前主导段飘字（无则空串）；`targetId`：无则 `-`；
 * - `reduced`：`1` = 减少动态效果已生效（只留结果提示）/ `0` = 完整演出。
 */
export function formatActionFxMarker(
  kind: ActionFxKind,
  motion: ActionFxMotion,
  progress: number,
  cueIndex: number,
  cueCount: number,
  text: string,
  targetId: string | null,
  reduced: boolean
): string {
  return [
    kind,
    motion,
    clamp01(progress).toFixed(3),
    String(cueIndex),
    String(cueCount),
    markerSafe(text),
    targetId && targetId.trim() !== '' ? markerSafe(targetId) : '-',
    reduced ? '1' : '0'
  ].join(',')
}

/** 把标尺字符串解析回对象（冒烟 / 单测共用；格式不符返回 null）。 */
export function parseActionFxMarker(marker: string | null | undefined): {
  kind: string
  motion: string
  progress: number
  cueIndex: number
  cueCount: number
  text: string
  targetId: string | null
  reduced: boolean
} | null {
  if (typeof marker !== 'string' || marker === '') {
    return null
  }
  const parts = marker.split(',')
  if (parts.length !== 8) {
    return null
  }
  return {
    kind: parts[0],
    motion: parts[1],
    progress: Number(parts[2]),
    cueIndex: Number(parts[3]),
    cueCount: Number(parts[4]),
    text: parts[5],
    targetId: parts[6] === '-' ? null : parts[6],
    reduced: parts[7] === '1'
  }
}
