/**
 * `moveMotion.ts` 的纯数学断言（Node 内置测试运行器，零依赖）。
 *
 * 运行：`node --test frontend/src/components/campaign/moveMotion.test.mjs`
 * （Node 24 原生剥类型可直接 import `.ts`；模块内没有枚举 / 命名空间等不可剥语法。）
 */
import test from 'node:test'
import assert from 'node:assert/strict'
import {
  AIR_STRETCH,
  ANTICIPATION_SHARE,
  CROUCH_SQUASH,
  DEFAULT_STEP_MS,
  HOP_HEIGHT_CELLS,
  LAND_SQUASH,
  beatIndexAt,
  formatMovePose,
  lerpPoint,
  movePose,
  poseWithinBeat
} from './moveMotion.ts'

test('默认时长 150ms/格；到终点那一刻精确回到中性姿态', () => {
  assert.equal(DEFAULT_STEP_MS, 150)
  const end = movePose(3 * 150, 3, 150)
  assert.equal(end.beats, 3)
  assert.equal(end.travel, 1)
  assert.equal(end.hopCells, 0)
  assert.equal(end.liftScaleY, 1)
  assert.equal(end.liftScaleX, 1)
  // 提前一点点：还在最后一拍的落地回弹里，不是终点姿态
  const almost = movePose(3 * 150 - 1, 3, 150)
  assert.ok(almost.beats < 3)
  assert.equal(almost.travel, 1)
  assert.equal(almost.hopCells, 0)
})

test('解析式：每格时长可由调用方指定（< 0 时退回默认）', () => {
  const a = movePose(0.5 * DEFAULT_STEP_MS, 2, DEFAULT_STEP_MS)
  const b = movePose(0.5 * 80, 2, 80)
  assert.deepEqual(a, b)
  const fallback = movePose(0.5 * DEFAULT_STEP_MS, 2, 0)
  assert.deepEqual(a, fallback)
})

test('0 步与负时间：返回中性姿态', () => {
  const zero = movePose(500, 0, 150)
  assert.deepEqual(zero, { beats: 0, fraction: 0, travel: 0, hopCells: 0, liftScaleY: 1, liftScaleX: 1 })
  const neg = movePose(-999, 2, 150)
  assert.equal(neg.beats, 0)
  assert.equal(neg.hopCells, 0)
  assert.equal(neg.travel, 0)
  assert.equal(neg.liftScaleY, 1)
})

test('一拍三段：蓄力原地压扁 → 腾空上跳 → 落地压扁回弹', () => {
  // 蓄力段：水平不动、不上跳、压到 < 1，最深 = CROUCH_SQUASH
  for (const f of [0, 0.05, ANTICIPATION_SHARE - 0.001]) {
    const p = poseWithinBeat(f)
    assert.equal(p.travel, 0)
    assert.equal(p.hopCells, 0)
    assert.ok(p.liftScaleY <= 1 && p.liftScaleY >= CROUCH_SQUASH - 1e-9, `蓄力段 sy=${p.liftScaleY}`)
  }
  // 腾空段：上跳 > 0，顶点在腾空段正中，峰值 = HOP_HEIGHT_CELLS，缩放峰 = AIR_STRETCH
  const mid = ANTICIPATION_SHARE + (1 - ANTICIPATION_SHARE - 0.24) / 2
  const peak = poseWithinBeat(mid)
  assert.ok(Math.abs(peak.hopCells - HOP_HEIGHT_CELLS) < 1e-9, `顶点应等于 ${HOP_HEIGHT_CELLS}：${peak.hopCells}`)
  assert.ok(Math.abs(peak.liftScaleY - AIR_STRETCH) < 1e-9)
  assert.ok(poseWithinBeat(ANTICIPATION_SHARE + 0.01).hopCells > 0)
  assert.ok(poseWithinBeat(0.7).hopCells > 0)
  // 落地段：水平已在终点、上跳复位、压扁后回弹（从 LAND_SQUASH 起向 1 回升）
  for (const f of [0.77, 0.88, 0.99]) {
    const p = poseWithinBeat(f)
    assert.equal(p.travel, 1)
    assert.equal(p.hopCells, 0)
    assert.ok(p.liftScaleY >= LAND_SQUASH - 1e-9 && p.liftScaleY < 1)
  }
})

test('水平缓入缓出：腾空段早段慢于线性、晚段快于线性（不是匀速滑行）', () => {
  const early = poseWithinBeat(0.25)
  // 拍内 25% 的原始线性进度是 0.25，缓动后必须落后
  assert.ok(early.travel < 0.25, `早段应慢于线性：travel=${early.travel}`)
  const late = poseWithinBeat(0.70)
  // 按拍内原始时间 0.70 线性应为 0.70；缓入缓出在终点前应已超过
  assert.ok(late.travel > 0.70, `晚段应超过线性：travel=${late.travel}`)
  const beforeEnd = poseWithinBeat(0.759)
  assert.ok(beforeEnd.travel > 0.999, `腾空将结束时应几乎到格心：travel=${beforeEnd.travel}`)
})

test('保体积的互补缩放：liftScaleX × liftScaleY = 1，且竖向从不为 0 或负', () => {
  for (let i = 0; i <= 1000; i++) {
    const p = poseWithinBeat(i / 1000)
    assert.ok(p.liftScaleY > 0.85 && p.liftScaleY < 1.1, `sy 越界：${p.liftScaleY}`)
    assert.ok(Math.abs(p.liftScaleX * p.liftScaleY - 1) < 1e-9)
    assert.ok(p.hopCells >= 0 && p.hopCells <= HOP_HEIGHT_CELLS + 1e-9)
    assert.ok(p.travel >= 0 && p.travel <= 1)
  }
})

test('拍内每个采样时刻都看得见「屈伸」：压扁或拉伸总有其一（不会有一整段都是原样）', () => {
  // 缩放恰为 1 只会出现在腾空中途经过的一瞬；其余时刻要么 < 1 要么 > 1。
  // 抽样统计非 1 的比例，防止把缩放段落改没了仍以为在播动效。
  let nonNeutral = 0
  for (let i = 0; i < 100; i++) {
    if (Math.abs(poseWithinBeat(i / 100).liftScaleY - 1) > 1e-6) nonNeutral++
  }
  assert.ok(nonNeutral >= 95, `绝大多数时刻应有屈伸：非中性 ${nonNeutral}/100`)
})

test('画布标尺：formatMovePose 输出 fraction,travel,hopCells,liftScaleY 四位小数串', () => {
  const p = poseWithinBeat(0.5)
  const parts = formatMovePose(p).split(',')
  assert.equal(parts.length, 4)
  assert.equal(parts[0], p.fraction.toFixed(4))
  assert.equal(parts[1], p.travel.toFixed(4))
  assert.equal(parts[2], p.hopCells.toFixed(4))
  assert.equal(parts[3], p.liftScaleY.toFixed(4))
  // 腾空正中：上跳 > 0
  assert.ok(Number(parts[2]) > 0)
})

test('拍与拍之间连续：相邻采样点的位置、缩放、上跳都不跳变', () => {
  const stepCount = 4
  const dt = 1 // ms；一拍 150ms，含边界 150/300/450
  let prevWorld = null
  let prevPose = null
  for (let elapsed = 0; elapsed <= stepCount * 150; elapsed += dt) {
    const pose = movePose(elapsed, stepCount, 150)
    // 把相对拍内的姿态换算到整条路径的连续坐标
    if (pose.beats < stepCount) {
      const idx = beatIndexAt(pose.beats, stepCount)
      const world = lerpPoint(idx, 0, idx + 1, 0, pose.travel)
      if (prevWorld !== null && prevPose !== null) {
        // 位置每毫秒最多走多少：腾空段最长，smoothstep 最大斜率 1.5 × 96ms 走完 1 格
        assert.ok(Math.abs(world.x - prevWorld) < 0.03, `水平位置跳变 @${elapsed}ms：${prevWorld}→${world.x}`)
        assert.ok(Math.abs(pose.hopCells - prevPose.hopCells) < 0.02, `上跳跳变 @${elapsed}ms`)
        assert.ok(Math.abs(pose.liftScaleY - prevPose.liftScaleY) < 0.02, `缩放跳变 @${elapsed}ms`)
      }
      prevWorld = world.x
      prevPose = { ...pose }
    }
  }
  // 拍边界前后的姿态对齐：上一拍终（t=1）与下一拍始（t=0）都是原样缩放、零上跳
  const endOfBeat = poseWithinBeat(1)
  const startOfNext = poseWithinBeat(0)
  assert.equal(endOfBeat.liftScaleY, 1)
  assert.equal(startOfNext.liftScaleY, 1)
  assert.equal(endOfBeat.hopCells, 0)
  assert.equal(startOfNext.hopCells, 0)
})

test('确定性：同一时刻重复调用结果完全一致（无随机、无时钟）', () => {
  const a = movePose(237.5, 3, 150)
  const b = movePose(237.5, 3, 150)
  assert.deepEqual(a, b)
})

test('beatIndexAt 越界夹到合法范围', () => {
  assert.equal(beatIndexAt(-1, 3), 0)
  assert.equal(beatIndexAt(0, 3), 0)
  assert.equal(beatIndexAt(1.99, 3), 1)
  assert.equal(beatIndexAt(5, 3), 2)
  assert.equal(beatIndexAt(1, 0), 0)
})

test('lerpPoint：权重夹到 [0,1] 且两端精确', () => {
  assert.deepEqual(lerpPoint(-2, 5, 6, -3, 0), { x: -2, y: 5 })
  assert.deepEqual(lerpPoint(-2, 5, 6, -3, 1), { x: 6, y: -3 })
  assert.deepEqual(lerpPoint(-2, 5, 6, -3, 0.5), { x: 2, y: 1 })
  assert.deepEqual(lerpPoint(-2, 5, 6, -3, -1), { x: -2, y: 5 })
  assert.deepEqual(lerpPoint(-2, 5, 6, -3, 2), { x: 6, y: -3 })
})
