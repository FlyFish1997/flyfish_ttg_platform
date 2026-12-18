/**
 * `actionFx.ts` 的纯函数断言（D184 / 契约 §162；Node 内置测试运行器，零依赖）。
 *
 * 运行：`node --test --test-isolation=none frontend/src/components/campaign/actionFx.test.mjs`
 */
import test from 'node:test'
import assert from 'node:assert/strict'
import {
  ACTION_FX_KINDS,
  FX_DASH_FRACTION,
  FX_FLOAT_MS,
  FX_IMPACT_MS,
  FX_SHAKE_CELLS,
  FX_TOTAL_CAP_MS,
  FX_TRAVEL_MS,
  applyReducedMotion,
  displayDamageValue,
  formatActionFxMarker,
  fxColorOf,
  fxKindLabel,
  parseActionFxMarker,
  planActionFx,
  positionsOfCharacters,
  sampleActionFx
} from './actionFx.ts'

const positions = {
  actor: { rowNo: 1, colNo: 1 },
  near: { rowNo: 1, colNo: 2 },
  mid: { rowNo: 1, colNo: 3 },
  far: { rowNo: 1, colNo: 5 }
}

const areaSkill = { rangeType: 'AREA', useRange: 3, effectRange: 1, damageValue: 10 }

function areaReceipt(n) {
  const results = []
  for (let i = 0; i < n; i += 1) {
    results.push({
      targetCampaignCharacterId: `t${i}`,
      isHit: 1,
      hitValue: 5,
      hitRoll: 12,
      critical: false,
      damageValue: 4 + i,
      healValue: null,
      healthBefore: 30,
      healthAfter: 26 - i
    })
  }
  return {
    actionType: 'SKILL_DAMAGE',
    actorCampaignCharacterId: 'actor',
    skillId: 's1',
    hitRolls: [],
    targetResults: results
  }
}

test('D184 常量口径：表演库 10 种效果类型，各有主色与中文名；整段封顶 1000ms', () => {
  assert.equal(FX_TOTAL_CAP_MS, 1000)
  assert.equal(ACTION_FX_KINDS.length, 10)
  const expected = [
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
  for (const kind of expected) {
    assert.ok(ACTION_FX_KINDS.includes(kind), `缺少效果类型 ${kind}`)
    assert.match(fxColorOf(kind), /^#[0-9a-f]{6}$/i, `${kind} 主色`)
    assert.ok(fxKindLabel(kind).length > 0, `${kind} 中文名`)
  }
  assert.equal(fxKindLabel('NONE'), '无')
})

test('武器伤害命中：≤1 格定义距离走前冲 DASH，文字为 -伤害；攻击距离 >1 走光弹 BOLT', () => {
  const receipt = {
    actionType: 'WEAPON_DAMAGE',
    actorCampaignCharacterId: 'actor',
    targetCampaignCharacterId: 'near',
    itemId: 'w1',
    isHit: 1,
    damageValue: 7,
    healthBefore: 20,
    healthAfter: 13
  }
  const near = planActionFx({
    receipt,
    definition: { attackRange: 1, damageValue: 7, itemType: 'WEAPON' },
    positions
  })
  assert.equal(near.cues.length, 1)
  assert.equal(near.cues[0].kind, 'SINGLE_DAMAGE')
  assert.equal(near.cues[0].motion, 'DASH')
  assert.equal(near.cues[0].text, '-7')
  assert.equal(near.cues[0].color, fxColorOf('SINGLE_DAMAGE'))
  assert.equal(near.cues[0].shake, true)
  assert.deepEqual(near.cues[0].from, positions.actor)
  assert.deepEqual(near.cues[0].to, positions.near)

  const far = planActionFx({
    receipt: { ...receipt, targetCampaignCharacterId: 'far' },
    definition: { attackRange: 3, weaponDamage: 0 },
    positions
  })
  assert.equal(far.cues[0].motion, 'BOLT', '定义攻击距离 >1 必须播光弹飞行')
  assert.equal(far.cues[0].to.rowNo, 1)
  assert.equal(far.cues[0].to.colNo, 5)
})

test('空手 / 缺定义兜底：攻击距离按 1 格 → 前冲；空手伤害 0 仍播单体伤害 -0', () => {
  const plan = planActionFx({
    receipt: {
      actionType: 'WEAPON_DAMAGE',
      actorCampaignCharacterId: 'actor',
      targetCampaignCharacterId: 'near',
      itemId: null,
      isHit: 1,
      damageValue: 0,
      healthBefore: 20,
      healthAfter: 20
    },
    definition: null,
    positions
  })
  assert.equal(plan.cues[0].kind, 'SINGLE_DAMAGE')
  assert.equal(plan.cues[0].motion, 'DASH')
  assert.equal(plan.cues[0].text, '0', '0 伤害飘字显示 0，不显示 -0')
})

test('伤害显示口径：负伤害按 0 显示，0 显示 0，正伤害原值，缺失显示 —', () => {
  assert.equal(displayDamageValue(-30), '0')
  assert.equal(displayDamageValue(-1), '0')
  assert.equal(displayDamageValue(0), '0')
  assert.equal(displayDamageValue(12), '12')
  assert.equal(displayDamageValue(null), '—')
  assert.equal(displayDamageValue(undefined), '—')
  assert.equal(displayDamageValue(Number.NaN), '—')
  // 即使旧记录 / 上游回执里带了负伤害或负的 targetResults，飘字也只显示 0
  const legacy = planActionFx({
    receipt: {
      actionType: 'WEAPON_DAMAGE',
      actorCampaignCharacterId: 'actor',
      targetCampaignCharacterId: 'near',
      targetResults: [
        { targetCampaignCharacterId: 'near', isHit: 1, hitValue: 0, hitRoll: 5, critical: false, damageValue: -30, healthBefore: 337, healthAfter: 337 }
      ]
    },
    definition: { attackRange: 1 },
    positions
  })
  assert.equal(legacy.cues[0].kind, 'SINGLE_DAMAGE')
  assert.equal(legacy.cues[0].text, '0')
})

test('未命中：isHit=0 → MISS 闪避抖动，文字「未命中」，无伤害数字', () => {
  const plan = planActionFx({
    receipt: {
      actionType: 'WEAPON_DAMAGE',
      actorCampaignCharacterId: 'actor',
      targetCampaignCharacterId: 'near',
      targetResults: [
        {
          targetCampaignCharacterId: 'near',
          isHit: 0,
          hitValue: 21,
          hitRoll: 7,
          critical: false,
          damageValue: null,
          healthBefore: null,
          healthAfter: null
        }
      ]
    },
    definition: { attackRange: 2 },
    positions
  })
  assert.equal(plan.cues.length, 1)
  assert.equal(plan.cues[0].kind, 'MISS')
  assert.equal(plan.cues[0].motion, 'BOLT')
  assert.equal(plan.cues[0].text, '未命中')
  assert.equal(plan.cues[0].shake, true, '未命中目标也要闪避受击')
  assert.equal(plan.cues[0].pulse, false)
})

test('范围技能：逐目标各自一条 AREA_DAMAGE，伤害文本各自取自己的 damageValue；>1 格用 useRange 走光弹', () => {
  const receipt = areaReceipt(2)
  receipt.targetResults[0].targetCampaignCharacterId = 'near'
  receipt.targetResults[1].targetCampaignCharacterId = 'far'
  receipt.targetResults[0].damageValue = 8
  receipt.targetResults[1].damageValue = 5
  const plan = planActionFx({ receipt, definition: areaSkill, positions })
  assert.equal(plan.cues.length, 2)
  assert.deepEqual(plan.cues.map((c) => c.kind), ['AREA_DAMAGE', 'AREA_DAMAGE'])
  assert.deepEqual(plan.cues.map((c) => c.text), ['-8', '-5'])
  assert.deepEqual(plan.cues.map((c) => c.targetId), ['near', 'far'])
  assert.deepEqual(plan.cues.map((c) => c.motion), ['BOLT', 'BOLT'])
  assert.ok(plan.cues.every((c) => c.shake && c.pulse), '每个目标各自受击、各自出冲击环')
  assert.notEqual(plan.cues[0].startMs, plan.cues[1].startMs, '多目标轻微错峰')
  assert.ok(plan.durationMs <= FX_TOTAL_CAP_MS, `整段封顶：${plan.durationMs}`)
})

test('范围技能 useRange ≤ 1 → 前冲 DASH；单体技能即使 effectRange>0 且 rangeType=SINGLE 也不按范围', () => {
  const dash = planActionFx({
    receipt: areaReceipt(1),
    definition: { rangeType: 'AREA', useRange: 1, effectRange: 1, damageValue: 10 },
    positions
  })
  assert.equal(dash.cues[0].motion, 'DASH')
  const single = planActionFx({
    receipt: areaReceipt(1),
    definition: { rangeType: 'SINGLE', useRange: 4, effectRange: 0, damageValue: 10 },
    positions
  })
  assert.equal(single.cues[0].kind, 'SINGLE_DAMAGE')
  assert.equal(single.cues[0].motion, 'BOLT')
})

test('多目标（12 个）：全部出段、错峰被压缩，整段仍 ≤ 1000ms 且每段都在封顶内结束', () => {
  const plan = planActionFx({ receipt: areaReceipt(12), definition: areaSkill, positions: {} })
  assert.equal(plan.cues.length, 12)
  assert.ok(plan.durationMs <= FX_TOTAL_CAP_MS, `封顶 1000ms：实际 ${plan.durationMs}`)
  for (const cue of plan.cues) {
    assert.ok(cue.startMs + cue.lifeMs <= FX_TOTAL_CAP_MS, `段 ${cue.index} 超出封顶`)
  }
  // 没坐标时仍出段（渲染器按目标 ID 兜底），不抛错
  assert.equal(plan.cues[5].from, null)
  assert.equal(plan.cues[5].to, null)
})

test('技能施放：纯增益 → BUFF「增益」原地脉冲；带伤害 → 按范围伤害 / 单体伤害；带复活 → REVIVE', () => {
  const buff = planActionFx({
    receipt: {
      actionType: 'SKILL_CAST',
      actorCampaignCharacterId: 'actor',
      skillId: 's2',
      targetResults: [{ targetCampaignCharacterId: 'near' }]
    },
    definition: { damageValue: 0, buffDurationRounds: 2, reviveEffect: 0, rangeType: 'SINGLE', effectRange: 0, useRange: 1 },
    positions
  })
  assert.equal(buff.cues.length, 1)
  assert.equal(buff.cues[0].kind, 'BUFF')
  assert.equal(buff.cues[0].text, '增益')
  assert.equal(buff.cues[0].motion, 'PULSE')
  assert.equal(buff.cues[0].targetId, 'near')

  const dmg = planActionFx({
    receipt: {
      actionType: 'SKILL_CAST',
      actorCampaignCharacterId: 'actor',
      skillId: 's3',
      targetResults: [
        { targetCampaignCharacterId: 'near', isHit: 1, hitValue: 0, hitRoll: 15, critical: false, damageValue: 15, healthBefore: 30, healthAfter: 15 },
        { targetCampaignCharacterId: 'far', isHit: 0, hitValue: 21, hitRoll: 7, critical: false }
      ]
    },
    definition: { damageValue: 10, buffDurationRounds: 0, rangeType: 'AREA', effectRange: 1, useRange: 3 },
    positions
  })
  assert.deepEqual(dmg.cues.map((c) => c.kind), ['AREA_DAMAGE', 'MISS'])
  assert.deepEqual(dmg.cues.map((c) => c.text), ['-15', '未命中'])

  const revive = planActionFx({
    receipt: {
      actionType: 'SKILL_CAST',
      actorCampaignCharacterId: 'actor',
      targetResults: [{ targetCampaignCharacterId: 'near', healthBefore: 0, healthAfter: 20 }]
    },
    definition: { damageValue: 0, reviveEffect: 1, buffDurationRounds: 0, useRange: 2, rangeType: 'SINGLE', effectRange: 0 },
    positions
  })
  assert.equal(revive.cues[0].kind, 'REVIVE')
  assert.equal(revive.cues[0].motion, 'BOLT')
})

test('物品使用：范围治疗逐目标 HEAL「+N」；复活物品对倒地为 REVIVE；对自己使用原地 PULSE', () => {
  const heal = planActionFx({
    receipt: {
      actionType: 'ITEM_USE',
      actorCampaignCharacterId: 'actor',
      itemId: 'i1',
      targetResults: [
        { targetCampaignCharacterId: 'near', healthBefore: 10, healthAfter: 18, healValue: 8 },
        { targetCampaignCharacterId: 'far', healthBefore: 15, healthAfter: 23, healValue: 8 }
      ]
    },
    definition: { healAmount: 8, useRange: 2, effectRange: 1, reviveEffect: 0, buffDurationRounds: 0, itemType: 'CONSUMABLE' },
    positions
  })
  assert.deepEqual(heal.cues.map((c) => c.kind), ['HEAL', 'HEAL'])
  assert.deepEqual(heal.cues.map((c) => c.text), ['+8', '+8'])
  assert.deepEqual(heal.cues.map((c) => c.motion), ['BOLT', 'BOLT'])
  assert.ok(heal.cues.every((c) => c.pulse && !c.shake))

  const revive = planActionFx({
    receipt: {
      actionType: 'ITEM_USE',
      actorCampaignCharacterId: 'actor',
      targetResults: [{ targetCampaignCharacterId: 'near', healthBefore: 0, healthAfter: 6, healValue: 6 }]
    },
    definition: { healAmount: 6, useRange: 1, effectRange: 0, reviveEffect: 1, buffDurationRounds: 0 },
    positions
  })
  assert.equal(revive.cues[0].kind, 'REVIVE')
  assert.equal(revive.cues[0].text, '复活')
  assert.equal(revive.cues[0].motion, 'DASH')

  const self = planActionFx({
    receipt: {
      actionType: 'ITEM_USE',
      actorCampaignCharacterId: 'actor',
      targetResults: [{ targetCampaignCharacterId: 'actor', healthBefore: 5, healthAfter: 13, healValue: 8 }]
    },
    definition: { healAmount: 8, useRange: 3, reviveEffect: 0, buffDurationRounds: 0 },
    positions
  })
  assert.equal(self.cues[0].motion, 'PULSE', '对自己使用不播前冲 / 光弹')

  const buffItem = planActionFx({
    receipt: {
      actionType: 'ITEM_USE',
      actorCampaignCharacterId: 'actor',
      targetResults: [{ targetCampaignCharacterId: 'near', healthBefore: 20, healthAfter: 20, healValue: 0 }]
    },
    definition: { healAmount: 0, useRange: 1, buffDurationRounds: 2 },
    positions
  })
  // 治疗量为 0 且有 buffDurationRounds：按定义字段归为增益
  assert.equal(buffItem.cues[0].kind, 'BUFF')
  assert.equal(buffItem.cues[0].text, '增益')
})

test('对话 / 赠予 / 探索 / 未知新效果 / 无表演行动：选型正确', () => {
  const say = planActionFx({
    receipt: {
      actionType: 'SAY',
      actorCampaignCharacterId: 'actor',
      targetCampaignCharacterId: 'near',
      sayText: '这是一句很长很长很长很长很长很长的测试台词'
    },
    positions
  })
  assert.equal(say.cues[0].kind, 'SAY')
  assert.equal(say.cues[0].targetId, 'near')
  assert.ok(say.cues[0].text.endsWith('…') && say.cues[0].text.length <= 17)

  const selfSay = planActionFx({
    receipt: { actionType: 'SAY', actorCampaignCharacterId: 'actor', targetCampaignCharacterId: null, sayText: '   ' },
    positions
  })
  assert.equal(selfSay.cues[0].kind, 'SAY')
  assert.equal(selfSay.cues[0].text, '…')

  const give = planActionFx({
    receipt: { actionType: 'GIVE_ITEM', actorCampaignCharacterId: 'actor', targetCampaignCharacterId: 'near' },
    definition: { itemType: 'CONSUMABLE' },
    positions
  })
  assert.equal(give.cues[0].kind, 'GIVE_ITEM')
  assert.equal(give.cues[0].motion, 'BOLT')
  assert.equal(give.cues[0].text, '赠予')

  const explore = planActionFx({
    receipt: { actionType: 'EXPLORE', actorCampaignCharacterId: 'actor' },
    positions
  })
  assert.equal(explore.cues[0].kind, 'EXPLORE')
  assert.equal(explore.cues[0].motion, 'PULSE')
  assert.deepEqual(explore.cues[0].to, positions.actor)

  const unknown = planActionFx({
    receipt: { actionType: 'TAUNT', actorCampaignCharacterId: 'actor', targetCampaignCharacterId: 'near' },
    positions
  })
  assert.equal(unknown.cues[0].kind, 'FALLBACK', '认不出的新效果播中性小脉冲兜底')
  assert.equal(unknown.cues[0].motion, 'PULSE')
  assert.equal(unknown.cues[0].pulse, true)
  assert.equal(unknown.cues[0].shake, false)

  assert.deepEqual(planActionFx({ receipt: { actionType: 'MOVE', actorCampaignCharacterId: 'actor' } }), {
    cues: [],
    durationMs: 0,
    reduced: false
  })
  assert.equal(planActionFx({ receipt: { actionType: 'END_TURN', actorCampaignCharacterId: 'actor' } }).cues.length, 0)
})

test('老后端兼容：无 targetResults 时退回顶层字段 / hitRolls[] 选型', () => {
  const top = planActionFx({
    receipt: {
      actionType: 'ITEM_USE',
      actorCampaignCharacterId: 'actor',
      targetCampaignCharacterId: 'near',
      healthBefore: 3,
      healthAfter: 11
    },
    definition: { healAmount: 8, useRange: 1 },
    positions
  })
  assert.equal(top.cues[0].kind, 'HEAL')
  assert.equal(top.cues[0].text, '+8')

  const rolls = planActionFx({
    receipt: {
      actionType: 'WEAPON_DAMAGE',
      actorCampaignCharacterId: 'actor',
      hitRolls: [{ targetCampaignCharacterId: 'far', hitValue: 8, hitRoll: 2, isHit: 0 }]
    },
    definition: { attackRange: 4 },
    positions
  })
  assert.equal(rolls.cues[0].kind, 'MISS')
  assert.equal(rolls.cues[0].motion, 'BOLT')
})

test('采样：DASH 前冲 0→1→0 在位移顶点命中；BOLT 光弹 travel 从 0 到 1；受击抖动 / 飘字透明度按阶段变化', () => {
  const dashPlan = planActionFx({
    receipt: {
      actionType: 'WEAPON_DAMAGE',
      actorCampaignCharacterId: 'actor',
      targetCampaignCharacterId: 'near',
      isHit: 1,
      damageValue: 7
    },
    definition: { attackRange: 1 },
    positions
  })
  const cue = dashPlan.cues[0]
  assert.equal(cue.motion, 'DASH')
  assert.equal(cue.travelMs, FX_TRAVEL_MS)
  assert.equal(cue.impactAtMs, Math.round(FX_TRAVEL_MS / 2))
  const start = sampleActionFx(dashPlan, 0)
  assert.equal(start.active, true)
  assert.equal(start.done, false)
  assert.equal(start.cues[0].dash01, 0)
  const mid = sampleActionFx(dashPlan, cue.impactAtMs)
  assert.ok(Math.abs(mid.cues[0].dash01 - 1) < 1e-9, `前冲顶点应为 1：${mid.cues[0].dash01}`)
  assert.ok(mid.cues[0].impact01 >= 0, '命中时刻已到')
  assert.ok(mid.cues[0].textOpacity >= 0)
  const impactMid = sampleActionFx(dashPlan, cue.impactAtMs + 15)
  assert.ok(Math.abs(impactMid.cues[0].shake) > 0.5, `受击窗口内目标抖动非零：${impactMid.cues[0].shake}`)
  const impactQuarter = sampleActionFx(dashPlan, cue.impactAtMs + FX_IMPACT_MS * 0.25)
  assert.ok(Math.abs(impactQuarter.cues[0].shake) <= 1, '抖动幅度归一在 [-1, 1]')
  const textMid = sampleActionFx(dashPlan, cue.impactAtMs + Math.round(cue.floatMs * 0.4))
  assert.equal(textMid.cues[0].textOpacity, 1, '飘字中段全不透明')
  const textEnd = sampleActionFx(dashPlan, cue.impactAtMs + cue.floatMs)
  assert.equal(textEnd.cues[0].textOpacity, 0, '飘字末段淡出到 0')
  const end = sampleActionFx(dashPlan, dashPlan.durationMs)
  assert.equal(end.done, true)
  assert.equal(end.active, false)
  assert.ok(end.cues.every((c) => !c.active))

  const boltPlan = planActionFx({
    receipt: areaReceipt(1),
    definition: { ...areaSkill, useRange: 4 },
    positions
  })
  const boltCue = boltPlan.cues[0]
  assert.equal(boltCue.motion, 'BOLT')
  const b0 = sampleActionFx(boltPlan, 0)
  const bMid = sampleActionFx(boltPlan, FX_TRAVEL_MS / 2)
  const bEnd = sampleActionFx(boltPlan, FX_TRAVEL_MS)
  assert.equal(b0.cues[0].bolt01, 0)
  assert.ok(bMid.cues[0].bolt01 > 0.4 && bMid.cues[0].bolt01 < 0.6)
  assert.equal(bEnd.cues[0].bolt01, 1)
  assert.equal(bEnd.cues[0].impact01, 0)
  assert.equal(bEnd.cues[0].shake, 0)

  const pulsePlan = planActionFx({
    receipt: { actionType: 'EXPLORE', actorCampaignCharacterId: 'actor' },
    positions
  })
  const pMid = sampleActionFx(pulsePlan, FX_IMPACT_MS / 2)
  assert.ok(pMid.cues[0].pulse01 > 0.4 && pMid.cues[0].pulse01 < 0.6)
  assert.equal(pMid.cues[0].textOpacity, 1)
})

test('减少动态效果：applyReducedMotion 清除一切位移动画，只保留结果提示文字（幂等、不改原计划）', () => {
  const full = planActionFx({ receipt: areaReceipt(3), definition: areaSkill, positions })
  const original = JSON.stringify(full)
  const reduced = applyReducedMotion(full)
  assert.equal(JSON.stringify(full), original, '不修改入参')
  assert.equal(reduced.reduced, true)
  assert.equal(reduced.cues.length, full.cues.length)
  for (let i = 0; i < reduced.cues.length; i += 1) {
    assert.equal(reduced.cues[i].kind, full.cues[i].kind, '效果类型不变')
    assert.equal(reduced.cues[i].text, full.cues[i].text, '结果提示文字保留')
    assert.equal(reduced.cues[i].motion, 'NONE')
    assert.equal(reduced.cues[i].shake, false)
    assert.equal(reduced.cues[i].pulse, false)
    assert.equal(reduced.cues[i].travelMs, 0)
    assert.equal(reduced.cues[i].impactAtMs, 0)
  }
  assert.ok(reduced.durationMs < full.durationMs, `只留结果提示应比完整演出短：${reduced.durationMs} vs ${full.durationMs}`)
  assert.ok(reduced.durationMs <= 600, `只留结果提示应约半秒量级：${reduced.durationMs}`)
  assert.equal(applyReducedMotion(reduced), reduced, '幂等')
  const sample = sampleActionFx(reduced, 120)
  assert.ok(sample.cues.every((c) => c.dash01 === 0 && c.bolt01 === 0 && c.shake === 0 && c.pulse01 === 0))
  assert.equal(sample.cues[0].textOpacity, 1, '结果提示仍然显示')
  const parsed = parseActionFxMarker(sample.marker)
  assert.equal(parsed.reduced, true)
  assert.equal(parsed.motion, 'NONE')
  assert.equal(parsed.kind, 'AREA_DAMAGE')
})

test('只读标尺 data-action-fx：8 段格式、进度三位小数、文本清洗逗号、解析可往返', () => {
  const plan = planActionFx({
    receipt: { actionType: 'SAY', actorCampaignCharacterId: 'actor', targetCampaignCharacterId: 'near', sayText: '你好,世界' },
    positions
  })
  const sample = sampleActionFx(plan, plan.durationMs / 2)
  const parts = sample.marker.split(',')
  assert.equal(parts.length, 8, sample.marker)
  const parsed = parseActionFxMarker(sample.marker)
  assert.equal(parsed.kind, 'SAY')
  assert.equal(parsed.motion, 'PULSE')
  assert.match(parts[2], /^\d\.\d{3}$/)
  assert.equal(parsed.text, '你好 世界', '逗号被清洗为空格，不破坏分段')
  assert.equal(parsed.targetId, 'near')
  assert.equal(parsed.cueIndex, 0)
  assert.equal(parsed.cueCount, 1)
  assert.equal(parsed.reduced, false)
  assert.equal(sample.progress, 0.5)
  assert.equal(
    formatActionFxMarker('MISS', 'DASH', 0.25, 0, 1, '未命中', null, false),
    'MISS,DASH,0.250,0,1,未命中,-,0'
  )
  assert.equal(parseActionFxMarker('bad'), null)
})

test('positionsOfCharacters：只收同时有 rowNo / colNo 的角色；空输入返回空对象', () => {
  const map = positionsOfCharacters([
    { campaignCharacterId: 'a', rowNo: 0, colNo: 2 },
    { campaignCharacterId: 'b', rowNo: null, colNo: 1 },
    { campaignCharacterId: 'c' }
  ])
  assert.deepEqual(map, { a: { rowNo: 0, colNo: 2 } })
  assert.deepEqual(positionsOfCharacters(null), {})
  assert.ok(FX_DASH_FRACTION > 0 && FX_SHAKE_CELLS > 0 && FX_FLOAT_MS > 0)
  const empty = sampleActionFx({ cues: [], durationMs: 0, reduced: false }, 10)
  assert.equal(empty.done, true)
  assert.equal(empty.active, false)
  assert.equal(empty.primaryIndex, -1)
  assert.equal(empty.kind, 'NONE')
})
