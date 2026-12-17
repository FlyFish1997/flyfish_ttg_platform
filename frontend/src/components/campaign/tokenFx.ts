/**
 * 战役桌面角色动效 · 第二层：**常驻「活着」+ 悬浮过渡**（纯时间/缓动函数，零渲染库依赖）。
 *
 * 与第一层 `moveMotion.ts` 同一纪律：3D 与 2D 两套渲染器共用这里的数学部分，渲染器只负责画。
 * 本模块不做任何 IO、不读时钟、不用随机数——同一输入永远同一输出，纯函数断言可复现。
 *
 * ## 口径（用户 2026-12-17「做第 2 层」）
 *
 * | 动效 | 对象 | 幅度 / 时长 | 说明 |
 * |---|---|---|---|
 * | 光环呼吸 | 当前行动者脚下的光环 | 周期 1.6 s；半径 ×[1, 1.045]；不透明度 0.30 ↔ 0.55 | 慢速正弦，幅度克制 |
 * | 轻浮动 | 只给当前行动者 | 幅度 0.015 格；周期 2.4 s | 其他角色静止（避免满屏都在动） |
 * | 悬浮名字 | 鼠标指着的棋子 | 基础缩放 ×1 → ×2；过渡 120 ms easeOutCubic | 进 / 出同一过渡，不再瞬跳 |
 *
 * 呼吸相位由调用方按棋子 ID 散开传入（`phase`），同一棋子在每次重建后仍是同一相位。
 * 「当前行动者」之外的角色光环 / 浮动幅度恒为 0（`ambient = false`）。
 */

/** 光环呼吸周期（毫秒）。 */
export const BREATH_PERIOD_MS = 1600
/** 立绘轻浮动周期（毫秒）：比光环慢一点，两者不同步（不然像机械抖动）。 */
export const FLOAT_PERIOD_MS = 2400

/** 光环呼吸半径最大放大倍数（静止 1 → 顶点 1.045；只放大不缩小，光环不会缩进底座里）。 */
export const RING_BREATH_RADIUS_GAIN = 0.045
/** 光环呼吸不透明度：最亮 0.55（= 原静态值）→ 最淡 0.30。 */
export const RING_OPACITY_MAX = 0.55
export const RING_OPACITY_MIN = 0.3

/** 当前行动者立绘轻浮动的最大抬高量，单位「格」（0.015 格 ≈ 立绘高度的 1.7%）。 */
export const FLOAT_AMPLITUDE_CELLS = 0.015

/** 悬浮名字放大倍数（既有口径：×2）。 */
export const HOVER_SCALE_FACTOR = 2
/** 悬浮过渡时长（毫秒）。 */
export const HOVER_TRANSITION_MS = 120

/** 一行棋子的第二层动效状态。 */
export interface TokenFx {
  /** 呼吸相位（弧度；调用方按棋子 ID 给定，重建前后保持不变）。 */
  phase: number
  /** 是否参与常驻动画（只有当前行动者 = true）。 */
  ambient: boolean
  /** 悬浮过渡的目标进度：0 = 原样，1 = 放大到 ×2。 */
  hoverTarget: number
  /** 过渡起点（改目标那一刻的 hover 值）。 */
  hoverFrom: number
  /** 过渡开始的时刻（performance.now 口径）。 */
  hoverStartAt: number
  /** 当前悬浮放大进度 [0, 1]（= 由 hoverFrom → hoverTarget 的缓动结果）。 */
  hover: number
}

/** 中性（无悬浮、静止）状态。 */
export function neutralTokenFx(phase = 0, ambient = false): TokenFx {
  return { phase, ambient, hoverTarget: 0, hoverFrom: 0, hoverStartAt: 0, hover: 0 }
}

/**
 * 呼吸相位：按棋子 ID 确定性散列到 [0, 2π)。
 * 不用随机数——重建前后同一棋子的相位不变，3D 与 2D 两个渲染器对同一棋子给同一相位。
 */
export function tokenPhaseOf(id: string): number {
  let h = 0
  for (let i = 0; i < id.length; i += 1) {
    h = (h * 31 + id.charCodeAt(i)) >>> 0
  }
  return ((h % 1000) / 1000) * Math.PI * 2
}

/** easeOutCubic：起步快、收尾缓（与重置视角同一曲线）。 */
export function easeOutCubic(t: number): number {
  const p = 1 - Math.min(1, Math.max(0, t))
  return 1 - p * p * p
}

/**
 * 改悬浮目标：`hovered` 真 → 目标 1（放大），假 → 目标 0（复原）。
 * 目标是同一值 → 原样返回（不动过渡起点）；变了 → 以当前 `hover` 为新起点、此刻为新起点时刻。
 */
export function retargetHover(fx: TokenFx, hovered: boolean, now: number): TokenFx {
  const target = hovered ? 1 : 0
  if (fx.hoverTarget === target) {
    return fx
  }
  return { ...fx, hoverTarget: target, hoverFrom: fx.hover, hoverStartAt: now }
}

/**
 * 悬浮过渡推进到 `now`：按 `easeOutCubic((now − 起点时刻) / 120ms)` 在
 * `hoverFrom → hoverTarget` 之间插值；走完后精确落定在目标值。返回新状态（不改入参）。
 */
export function advanceHover(fx: TokenFx, now: number, durationMs: number = HOVER_TRANSITION_MS): TokenFx {
  if (fx.hover === fx.hoverTarget) {
    return fx
  }
  const duration = durationMs > 0 ? durationMs : HOVER_TRANSITION_MS
  const t = Math.min(1, Math.max(0, (now - fx.hoverStartAt) / duration))
  const hover = t >= 1 ? fx.hoverTarget : fx.hoverFrom + (fx.hoverTarget - fx.hoverFrom) * easeOutCubic(t)
  return { ...fx, hover }
}

/** 名字当前缩放倍数 = 1 + (×2 − 1) × hover ∈ [1, 2]。 */
export function labelScaleOf(fx: TokenFx): number {
  return 1 + (HOVER_SCALE_FACTOR - 1) * fx.hover
}

/** 悬浮过渡是否还在半途（需要继续排帧）。 */
export function hoverInFlight(fx: TokenFx): boolean {
  return fx.hover !== fx.hoverTarget
}

/**
 * 只读标尺里公布的「当前悬浮进度」：
 * - 有被指着（或仍处于进入过渡中）的棋子 → 它的 `hover`；
 * - 已经离开（`hoveredId === null`）→ 正在复原的棋子里最大的 `hover`（离开后的过渡仍在读得到，
 *   直到回 0）；都没有则为 0。
 */
export function displayHover(
  entries: Iterable<[string, TokenFx]>,
  hoveredId: string | null
): number {
  let max = 0
  for (const [id, fx] of entries) {
    if (id === hoveredId) {
      return fx.hover
    }
    if (hoveredId === null && fx.hover > max) {
      max = fx.hover
    }
  }
  return max
}

/**
 * 常驻呼吸在 `now` 时刻的归一化值 `b ∈ [0, 1]`：
 * `b = (1 − cos(2π·now/period + phase)) / 2`——0 是最淡 / 最小，1 是最亮 / 最大。
 */
export function breath01(now: number, periodMs: number, phase: number): number {
  if (!(periodMs > 0)) {
    return 0.5
  }
  return (1 - Math.cos((now / periodMs) * Math.PI * 2 + phase)) / 2
}

/** 光环呼吸：半径倍数与不透明度（仅对当前行动者调用）。 */
export function ringBreath(now: number, phase: number): { radiusScale: number; opacity: number } {
  const b = breath01(now, BREATH_PERIOD_MS, phase)
  return {
    radiusScale: 1 + RING_BREATH_RADIUS_GAIN * b,
    opacity: RING_OPACITY_MIN + (RING_OPACITY_MAX - RING_OPACITY_MIN) * b
  }
}

/** 当前行动者轻浮动：抬高量（格，∈ [0, FLOAT_AMPLITUDE_CELLS]）；非当前行动者恒 0。 */
export function floatOffsetCells(now: number, phase: number, ambient: boolean): number {
  if (!ambient) {
    return 0
  }
  return FLOAT_AMPLITUDE_CELLS * breath01(now, FLOAT_PERIOD_MS, phase)
}

/**
 * 整个桌面此刻是否需要继续逐帧刷新：
 * - 有任一棋子的悬浮过渡在半途（`hover ≠ hoverTarget`）；或
 * - 存在当前行动者（光环呼吸 / 轻浮动是常驻的）。
 * 都没有 → 不置 `needsRender`、不画下一帧（按需渲染纪律）。
 */
export function needsAmbientFrame(fxById: Iterable<TokenFx>): boolean {
  for (const fx of fxById) {
    if (fx.ambient || fx.hover !== fx.hoverTarget) {
      return true
    }
  }
  return false
}

/**
 * 画布上的只读标尺 `data-token-fx`：
 * `hoveredId,hoverProgress,ringRadiusScale,ringOpacity,floatCells`。
 * 无悬浮对象 / 无当前行动者时对应项为 `-`。数字各保留 3 位小数。
 */
export function formatTokenFx(args: {
  hoveredId: string | null
  hover: number
  ringRadiusScale: number
  ringOpacity: number
  floatCells: number
}): string {
  const h = args.hoveredId ?? '-'
  const n = (v: number) => v.toFixed(3)
  return `${h},${n(args.hover)},${n(args.ringRadiusScale)},${n(args.ringOpacity)},${n(args.floatCells)}`
}
