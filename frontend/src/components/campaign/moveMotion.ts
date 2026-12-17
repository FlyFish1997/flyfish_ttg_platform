/**
 * 战役桌面角色移动动画的**纯时间轴**（第一层：缓动 + 上跳 + 起落屈伸）。
 *
 * ## 为什么单独一个模块
 *
 * 3D（`CampaignBoard3D.vue`）与 2D 回退（`CampaignBoardCanvas.vue`）是两套渲染器，
 * 但观感必须一致；而「第几格、跳到多高、什么时候压扁」全是纯数学，不需要 three / canvas 就能
 * 逐帧断言。这里不 import 任何渲染库，两个渲染器共用同一份，渲染器只负责把结果画出来。
 *
 * ## 视觉口径（一拍一格）
 *
 * 每一格 150 ms（`DEFAULT_STEP_MS`，沿用用户口径 120~180 ms/格）分成三段：
 *
 * | 阶段 | 时长 | 棋子 | 说明 |
 * |---|---|---|---|
 * | 蓄力 | `ANTICIPATION_SHARE`（18%） | 原地微微压扁 | 起步前的「下沉」，约 27ms |
 * | 腾空 | 剩余的前 58% | 水平缓入缓出 + 向上抛物线 | 跨过这一格，约 87ms |
 * | 落地 | 剩余的后 24% | 已到格心，压扁回弹 | 落地时再压一次，然后复原，约 36ms |
 *
 * 150ms 一拍在 60fps 下约 9 帧：蓄力 1~2 帧、腾空 5 帧、落地 2 帧。三段首尾的缩放与位置都连续
 * （每段两端导数为 0），所以拍与拍的衔接不会「顿」一下。
 *
 * 若干格连走：每拍的动作相同；拍与拍之间横向速度在格心处归零（每格都是从静止到静止），
 * 看上去是「一格一格地跳」，这正是逐格移动动画想要的观感。
 *
 * ## 为什么是纯函数
 *
 * 输入只有「已过时间 + 每格时长」，输出是一个 `MovePose`；**不存状态、不调 `Math.random`、
 * 不读时钟**。因此同一个时刻永远得到同一个姿态，渲染器可以在任意重绘时机重算，
 * 判据也可以直接传时刻断言（`tests/moveMotion.test.mjs`）。
 */

/** 每格默认时长（毫秒）。契约 §59.1：用户口径 120~180 ms/格，取中值。 */
export const DEFAULT_STEP_MS = 150

/** 蓄力（原地压扁）占一拍的份额。 */
export const ANTICIPATION_SHARE = 0.18
/** 落地（压扁回弹）占一拍的份额。 */
export const LANDING_SHARE = 0.24
/** 腾空段 = 1 − 蓄力 − 落地。 */
const FLIGHT_SHARE = 1 - ANTICIPATION_SHARE - LANDING_SHARE

/**
 * 上跳的最大高度，单位「格」（1 格 = 1 世界单位 / 2D 里按一格在屏幕上的竖向尺寸换算）。
 * 0.12 格：立绘约 0.9 格高，跳起来约八分之一身高，看得出「跃」而不像弹射。
 */
export const HOP_HEIGHT_CELLS = 0.12

/** 蓄力压扁的下限缩放（y × 0.88）。 */
export const CROUCH_SQUASH = 0.88
/** 腾空顶点时的轻微拉伸（y × 1.05）。 */
export const AIR_STRETCH = 1.05
/** 落地冲击时的压扁（y × 0.90）。 */
export const LAND_SQUASH = 0.9

/** 一个时刻的移动姿态。 */
export interface MovePose {
  /** 已走过的「拍数」（整数部分 = 当前拍下标，小数部分 = 拍内进度；到终点时等于总拍数）。 */
  beats: number
  /** 当前拍内进度 [0, 1)。 */
  fraction: number
  /** 拍内沿路径前进的比例 [0, 1]（腾空段以外的时刻贴在起 / 终点）。 */
  travel: number
  /** 垂直抬高量，单位「格」，≥ 0。 */
  hopCells: number
  /** 竖向缩放系数（1 = 原样；< 1 压扁，> 1 拉伸）。 */
  liftScaleY: number
  /** 横向缩放系数（与竖向互补：压扁时略宽，拉伸时略窄；保体积的观感）。 */
  liftScaleX: number
}

/** 平滑起步与收尾（smoothstep）：f(0)=0、f(1)=1、两端导数为 0。 */
function smoothstep(t: number): number {
  const p = Math.min(1, Math.max(0, t))
  return p * p * (3 - 2 * p)
}

/** 一拍之内的姿态（入参 t ∈ [0, 1]）。 */
export function poseWithinBeat(t: number): Omit<MovePose, 'beats'> {
  const clamped = Math.min(1, Math.max(0, t))
  // 蓄力：从原样压到 CROUCH_SQUASH（smoothstep 让压下去是「渐进」而不是瞬跳）
  if (clamped < ANTICIPATION_SHARE) {
    const k = smoothstep(clamped / ANTICIPATION_SHARE)
    const sy = 1 + (CROUCH_SQUASH - 1) * k
    return { fraction: clamped, travel: 0, hopCells: 0, liftScaleY: sy, liftScaleX: 1 / sy }
  }
  // 落地：从 LAND_SQUASH 回弹到原样，同时横向摊回去
  if (clamped >= ANTICIPATION_SHARE + FLIGHT_SHARE) {
    const k = smoothstep((clamped - ANTICIPATION_SHARE - FLIGHT_SHARE) / LANDING_SHARE)
    const sy = LAND_SQUASH + (1 - LAND_SQUASH) * k
    return { fraction: clamped, travel: 1, hopCells: 0, liftScaleY: sy, liftScaleX: 1 / sy }
  }
  // 腾空：水平 smoothstep 跨格 + 抛物线 y = 4h·u(1−u)；缩放从蓄力末端过渡到落地初值
  const u = (clamped - ANTICIPATION_SHARE) / FLIGHT_SHARE
  const travel = smoothstep(u)
  const hopCells = 4 * HOP_HEIGHT_CELLS * u * (1 - u)
  // 竖向基准曲线：蓄力末端 CROUCH_SQUASH → 顶点 AIR_STRETCH → 腾空末端 LAND_SQUASH 前一瞬回落
  // 用两段线性 + smoothstep 混合保持连续：u∈[0,0.5] 从蹲到拉伸；u∈[0.5,1] 从拉伸回到落地初值
  let sy: number
  if (u < 0.5) {
    sy = CROUCH_SQUASH + (AIR_STRETCH - CROUCH_SQUASH) * smoothstep(u / 0.5)
  } else {
    sy = AIR_STRETCH + (LAND_SQUASH - AIR_STRETCH) * smoothstep((u - 0.5) / 0.5)
  }
  return { fraction: clamped, travel, hopCells, liftScaleY: sy, liftScaleX: 1 / sy }
}

/**
 * 整条路径在 `elapsedMs` 时刻的姿态。
 *
 * @param elapsedMs 从动画开始到现在的毫秒数（负数按 0）
 * @param stepCount 路径格数（> 0）
 * @param stepMs    每拍时长（毫秒，≤ 0 时按 {@link DEFAULT_STEP_MS}）
 */
export function movePose(elapsedMs: number, stepCount: number, stepMs: number = DEFAULT_STEP_MS): MovePose {
  const beatsTotal = Math.max(0, stepCount)
  if (beatsTotal === 0) {
    return { beats: 0, fraction: 0, travel: 0, hopCells: 0, liftScaleY: 1, liftScaleX: 1 }
  }
  const raw = stepMs > 0 ? stepMs : DEFAULT_STEP_MS
  const beats = Math.max(0, elapsedMs) / raw
  if (beats >= beatsTotal) {
    // 终帧：精确落在最后一个格心、保持原样（不残留上跳 / 缩放）
    return { beats: beatsTotal, fraction: 1, travel: 1, hopCells: 0, liftScaleY: 1, liftScaleX: 1 }
  }
  const beatIndex = Math.floor(beats)
  const fraction = beats - beatIndex
  return { beats, ...poseWithinBeat(fraction) }
}

/** 姿态对应的「当前处在第几拍」（越界夹到合法范围；仅在动画未结束时调用）。 */
export function beatIndexAt(beats: number, stepCount: number): number {
  if (stepCount <= 0) {
    return 0
  }
  return Math.min(stepCount - 1, Math.max(0, Math.floor(beats)))
}

/**
 * 路径水平位置插值：`from` → `to`，权重 = `travel`。
 * 返回一个纯数值对，渲染器自己换算（3D 用世界坐标、2D 用逻辑画布坐标）。
 */
export function lerpPoint(
  fromX: number,
  fromY: number,
  toX: number,
  toY: number,
  travel: number
): { x: number; y: number } {
  const k = Math.min(1, Math.max(0, travel))
  return { x: fromX + (toX - fromX) * k, y: fromY + (toY - fromY) * k }
}

/**
 * 把姿态格式化成画布上的只读标尺 `data-move-pose`：
 * `fraction,travel,hopCells,liftScaleY`（各保留 4 位小数）。动画结束时画布移除该属性。
 *
 * - `fraction`：拍内进度 [0,1)；与 `travel` 对照可验证「缓入缓出」（匀速时两者相等）；
 * - `travel`：拍内沿路径前进的比例；
 * - `hopCells`：上跳高度（格）；
 * - `liftScaleY`：竖向缩放（< 1 压扁、> 1 拉伸）。
 *
 * 它与 `data-animating` 同一用途：姿态画在 WebGL / canvas 内部，DOM 上读不到；
 * 真浏览器判据据此证明「缓动、上跳、压扁」真的在跑，而不是只凭 `data-animating=1`。
 */
export function formatMovePose(pose: MovePose): string {
  return `${pose.fraction.toFixed(4)},${pose.travel.toFixed(4)},${pose.hopCells.toFixed(4)},${pose.liftScaleY.toFixed(4)}`
}
