/**
 * `tokenPick.ts` 的纯函数断言（Node 内置测试运行器，零依赖）。
 *
 * 运行：`node --test --test-isolation=none frontend/src/components/campaign/tokenPick.test.mjs`
 */
import test from 'node:test'
import assert from 'node:assert/strict'
import { PICK_PASS_THROUGH, firstTokenHit } from './tokenPick.ts'

/** 造一个最小的「棋子组 + 子网格」树。 */
function makeTokenTree(id) {
  const group = { userData: { campaignCharacterId: id }, parent: null }
  const portrait = { userData: {}, parent: group }
  const baseDisc = { userData: { campaignCharacterId: id }, parent: group }
  const label = { userData: { [PICK_PASS_THROUGH]: true }, parent: group }
  const bubble = { userData: { [PICK_PASS_THROUGH]: true }, parent: group }
  return { group, portrait, baseDisc, label, bubble }
}

test('立绘平面与底座：沿父链找到棋子 ID（两条都是能点中的本体）', () => {
  const { portrait, baseDisc, group } = makeTokenTree('cc-1')
  assert.equal(firstTokenHit([{ object: portrait }]), 'cc-1')
  assert.equal(firstTokenHit([{ object: baseDisc }]), 'cc-1')
  // 直接命中组（理论上不会，但结构上支持）
  assert.equal(firstTokenHit([{ object: group }]), 'cc-1')
})

test('名字 Sprite 与气泡 Sprite：带 pickPassThrough 标记，排在命中列表最前面也跳过', () => {
  const { portrait, label, bubble } = makeTokenTree('cc-1')
  // 名字最近（悬浮放大后伸到邻格上方）：跳过名字 → 没有别的命中 → null（交给格子）
  assert.equal(firstTokenHit([{ object: label }]), null)
  assert.equal(firstTokenHit([{ object: bubble }]), null)
  // 名字在前、本体在后：取后面的本体
  assert.equal(firstTokenHit([{ object: label }, { object: portrait }]), 'cc-1')
  // 邻格的射线先碰到甲的放大名字，再碰到乙的立绘：跳过名字 → 返回乙
  const a = makeTokenTree('cc-a')
  const b = makeTokenTree('cc-b')
  assert.equal(firstTokenHit([{ object: a.label }, { object: b.portrait }]), 'cc-b')
})

test('命中列表里全是展示物 / 无关对象：返回 null（不误判成任何棋子）', () => {
  const { label, bubble } = makeTokenTree('cc-1')
  const scenery = { userData: { rowNo: 3, colNo: 4 }, parent: null }
  assert.equal(firstTokenHit([{ object: label }, { object: bubble }, { object: scenery }]), null)
  assert.equal(firstTokenHit([]), null)
})

test('标记必须严格为 true：false / 缺省的对象照常参与（本体没有被误伤）', () => {
  const group = { userData: { campaignCharacterId: 'cc-9' }, parent: null }
  const marked = { userData: { [PICK_PASS_THROUGH]: true }, parent: group }
  const notMarked = { userData: { [PICK_PASS_THROUGH]: false }, parent: group }
  const missing = { userData: {}, parent: group }
  assert.equal(firstTokenHit([{ object: notMarked }]), 'cc-9')
  assert.equal(firstTokenHit([{ object: missing }]), 'cc-9')
  assert.equal(firstTokenHit([{ object: marked }, { object: missing }]), 'cc-9')
})

test('命中顺序决定结果：多枚棋子本体都在列表里 → 取最近的那枚', () => {
  const a = makeTokenTree('cc-a')
  const b = makeTokenTree('cc-b')
  assert.equal(firstTokenHit([{ object: a.portrait }, { object: b.portrait }]), 'cc-a')
  assert.equal(firstTokenHit([{ object: b.portrait }, { object: a.portrait }]), 'cc-b')
})
