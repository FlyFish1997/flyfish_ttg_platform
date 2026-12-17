/**
 * `tokenFx.ts` 的纯数学断言（Node 内置测试运行器，零依赖）。
 *
 * 运行：`node --test --test-isolation=none frontend/src/components/campaign/tokenFx.test.mjs`
 */
import test from 'node:test'
import assert from 'node:assert/strict'
import {
  BREATH_PERIOD_MS,
  FLOAT_AMPLITUDE_CELLS,
  FLOAT_PERIOD_MS,
  HOVER_SCALE_FACTOR,
  HOVER_TRANSITION_MS,
  RING_BREATH_RADIUS_GAIN,
  RING_OPACITY_MAX,
  RING_OPACITY_MIN,
  advanceHover,
  breath01,
  displayHover,
  floatOffsetCells,
  formatTokenFx,
  hoverInFlight,
  labelScaleOf,
  needsAmbientFrame,
  neutralTokenFx,
  retargetHover,
  ringBreath,
  tokenPhaseOf
} from './tokenFx.ts'

test('常量口径：周期 / 时长 / 幅度与第二层口径表一致', () => {
  assert.equal(BREATH_PERIOD_MS, 1600)
  assert.equal(FLOAT_PERIOD_MS, 2400)
  assert.equal(HOVER_TRANSITION_MS, 120)
  assert.equal(HOVER_SCALE_FACTOR, 2)
  assert.equal(FLOAT_AMPLITUDE_CELLS, 0.015)
  assert.equal(RING_OPACITY_MAX, 0.55)
  assert.equal(RING_OPACITY_MIN, 0.3)
  assert.equal(RING_BREATH_RADIUS_GAIN, 0.045)
})

test('中性状态：hover 0、缩放 ×1、非常驻', () => {
  const fx = neutralTokenFx(1.2, false)
  assert.equal(fx.hover, 0)
  assert.equal(fx.hoverTarget, 0)
  assert.equal(labelScaleOf(fx), 1)
  assert.equal(fx.ambient, false)
  assert.equal(hoverInFlight(fx), false)
})

test('悬浮过渡：进 120ms easeOutCubic 从 1 到 2；中途单调递增、终点精确 2', () => {
  let fx = neutralTokenFx(0, true)
  fx = retargetHover(fx, true, 1000)
  assert.equal(fx.hoverTarget, 1)
  assert.equal(fx.hoverFrom, 0)
  assert.equal(fx.hoverStartAt, 1000)
  assert.equal(hoverInFlight(fx), true)
  // 0ms：还没动
  assert.equal(advanceHover(fx, 1000).hover, 0)
  // 60ms：easeOutCubic(0.5) = 0.875 → hover 0.875 → 缩放 1.875（缓出：前半程已走 87.5%）
  const mid = advanceHover(fx, 1060)
  assert.ok(Math.abs(mid.hover - 0.875) < 1e-9, `中点 hover=${mid.hover}`)
  assert.ok(Math.abs(labelScaleOf(mid) - 1.875) < 1e-9)
  // 更早的点（30ms = 25%）：easeOutCubic(0.25) = 0.578125
  const quarter = advanceHover(fx, 1030)
  assert.ok(Math.abs(quarter.hover - 0.578125) < 1e-9, `quarter=${quarter.hover}`)
  // 终点：精确 1（缩放 ×2）
  const end = advanceHover(fx, 1120)
  assert.equal(end.hover, 1)
  assert.equal(end.hoverTarget, 1)
  assert.equal(labelScaleOf(end), 2)
  assert.equal(hoverInFlight(end), false)
  // 过冲之后仍停在 1（不过冲）
  assert.equal(advanceHover(fx, 5000).hover, 1)
})

test('悬浮过渡：出也走 120ms；中途松手再从当前位置回去不跳变', () => {
  let fx = retargetHover(neutralTokenFx(0, true), true, 1000)
  fx = advanceHover(fx, 1060) // 到 0.875
  // 中途（1060）改目标为 0：从 0.875 出发，60ms 后到 0.875 × (1 − 0.875) 的补 → 用同一缓动
  fx = retargetHover(fx, false, 1060)
  assert.equal(fx.hoverFrom, 0.875)
  assert.equal(fx.hoverTarget, 0)
  const backMid = advanceHover(fx, 1120)
  assert.ok(Math.abs(backMid.hover - 0.875 * (1 - 0.875)) < 1e-9, `回程中点=${backMid.hover}`)
  const backEnd = advanceHover(fx, 1180)
  assert.equal(backEnd.hover, 0)
  assert.equal(labelScaleOf(backEnd), 1)
})

test('悬浮过渡：目标未变时不重置起点；同一帧重复调用结果一致', () => {
  let fx = retargetHover(neutralTokenFx(0, true), true, 1000)
  const again = retargetHover(fx, true, 1099)
  assert.equal(again, fx, '同目标应原样返回（不重置起点）')
  const a = advanceHover(fx, 1050)
  const b = advanceHover(fx, 1050)
  assert.deepEqual(a, b)
})

test('光环呼吸：周期 1.6s，半径 ∈ [1, 1.045] 只放大不缩小，不透明度 ∈ [0.30, 0.55]', () => {
  for (const phase of [0, 0.7, 2.9, 5.1]) {
    let minR = Infinity
    let maxR = -Infinity
    let minO = Infinity
    let maxO = -Infinity
    for (let t = 0; t <= BREATH_PERIOD_MS * 2; t += 10) {
      const { radiusScale, opacity } = ringBreath(t, phase)
      assert.ok(radiusScale >= 1 - 1e-12 && radiusScale <= 1 + RING_BREATH_RADIUS_GAIN + 1e-12, `radius=${radiusScale}`)
      assert.ok(opacity >= RING_OPACITY_MIN - 1e-12 && opacity <= RING_OPACITY_MAX + 1e-12, `opacity=${opacity}`)
      minR = Math.min(minR, radiusScale)
      maxR = Math.max(maxR, radiusScale)
      minO = Math.min(minO, opacity)
      maxO = Math.max(maxO, opacity)
    }
    assert.ok(Math.abs(maxR - 1 - RING_BREATH_RADIUS_GAIN) < 1e-3, `两周期内应达到最大半径：${maxR}`)
    assert.ok(Math.abs(minR - 1) < 1e-3, `两周期内应回到最小半径 1：${minR}`)
    assert.ok(Math.abs(maxO - RING_OPACITY_MAX) < 1e-3)
    assert.ok(Math.abs(minO - RING_OPACITY_MIN) < 1e-3)
  }
  // 周期性：t 与 t + period 完全相等
  const a = ringBreath(345, 1.1)
  const b = ringBreath(345 + BREATH_PERIOD_MS, 1.1)
  assert.ok(Math.abs(a.radiusScale - b.radiusScale) < 1e-12 && Math.abs(a.opacity - b.opacity) < 1e-12)
})

test('breath01：取值 [0,1]；相位 0 时 half period 处为峰值 1', () => {
  assert.equal(breath01(0, 1000, 0), 0)
  assert.ok(Math.abs(breath01(500, 1000, 0) - 1) < 1e-12)
  assert.ok(Math.abs(breath01(250, 1000, 0) - 0.5) < 1e-12)
  assert.equal(breath01(123, 0, 0.3), 0.5)
})

test('轻浮动：只给当前行动者；幅度 ∈ [0, 0.015] 格、周期 2.4s；其余角色恒 0', () => {
  for (const t of [0, 100, 600, 1200, 1800, 2399]) {
    const v = floatOffsetCells(t, 0.4, true)
    assert.ok(v >= 0 && v <= FLOAT_AMPLITUDE_CELLS + 1e-12, `float=${v}`)
    assert.equal(floatOffsetCells(t, 0.4, false), 0)
  }
  // 峰值恰为幅度上限：2.4s 周期内某个时刻达到
  let peak = 0
  for (let t = 0; t <= FLOAT_PERIOD_MS; t += 20) peak = Math.max(peak, floatOffsetCells(t, 0, true))
  assert.ok(Math.abs(peak - FLOAT_AMPLITUDE_CELLS) < 1e-3, `peak=${peak}`)
  // 与光环不同步：同一时刻两者的 b 不同（周期不同）
  const bRing = breath01(700, BREATH_PERIOD_MS, 0)
  const bFloat = breath01(700, FLOAT_PERIOD_MS, 0)
  assert.ok(Math.abs(bRing - bFloat) > 1e-6)
})

test('排帧判据 needsAmbientFrame：有常驻（当前行动者）或有悬浮过渡在途才为真', () => {
  assert.equal(needsAmbientFrame([]), false)
  const still = [neutralTokenFx(0.1, false), neutralTokenFx(2.2, false)]
  assert.equal(needsAmbientFrame(still), false)
  assert.equal(needsAmbientFrame([...still, neutralTokenFx(1, true)]), true)
  let moving = retargetHover(neutralTokenFx(0.3, false), true, 0)
  moving = advanceHover(moving, 50)
  assert.equal(needsAmbientFrame([moving]), true)
  const settled = advanceHover(moving, 500)
  assert.equal(needsAmbientFrame([settled]), false, '过渡走完且无当前行动者 → 应停止逐帧刷新')
})

test('相位确定性：同一 ID 恒同相位、不同 ID 通常不同；范围 [0, 2π)', () => {
  for (const id of ['cc-1', 'abc', '角色甲', 'x'.repeat(64)]) {
    const p = tokenPhaseOf(id)
    assert.ok(p >= 0 && p < Math.PI * 2, `phase=${p}`)
    assert.equal(p, tokenPhaseOf(id))
  }
  assert.notEqual(tokenPhaseOf('cc-1'), tokenPhaseOf('cc-2'))
  // 空串也是合法相位 0
  assert.equal(tokenPhaseOf(''), 0)
})

test('displayHover：有被指着 → 取它的 hover；已离开 → 取正在复原者里最大的 hover；静止为 0', () => {
  const a = neutralTokenFx(0, true)
  let b = advanceHover(retargetHover(neutralTokenFx(0, false), true, 0), 500) // 悬浮已到 1
  const map = new Map([
    ['a', a],
    ['b', b]
  ])
  assert.equal(displayHover(map.entries(), 'b'), 1)
  assert.equal(displayHover(map.entries(), 'a'), 0, '指着未悬浮的棋子时取它的 hover=0，不取别人的')
  assert.equal(displayHover(map.entries(), null), 1, '已离开（null）时公布正在复原者的进度')
  // 回程半途：仍读得到中间值
  b = advanceHover(retargetHover(b, false, 500), 560)
  assert.ok(b.hover > 0 && b.hover < 1)
  assert.equal(displayHover(new Map([['b', b]]).entries(), null), b.hover)
  // 回 0 后公布 0
  b = advanceHover(b, 900)
  assert.equal(displayHover(new Map([['b', b]]).entries(), null), 0)
})

test('只读标尺 formatTokenFx：无悬浮 / 无行动者时对应项为 -，数字三位小数', () => {
  assert.equal(
    formatTokenFx({ hoveredId: null, hover: 0, ringRadiusScale: 1, ringOpacity: 0.55, floatCells: 0 }),
    '-,0.000,1.000,0.550,0.000'
  )
  const line = formatTokenFx({
    hoveredId: 'cc-9',
    hover: 0.875,
    ringRadiusScale: 1.0226,
    ringOpacity: 0.4375,
    floatCells: 0.0123456
  })
  assert.equal(line, 'cc-9,0.875,1.023,0.438,0.012')
  assert.equal(line.split(',').length, 5)
})
