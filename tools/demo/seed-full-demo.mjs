#!/usr/bin/env node
/**
 * 批次 149 / Demo 全流程测试数据（D167 之后的演示库扩充）。
 *
 * 目的：在**演示库**里造一套「多章节 / 多地图 / 多角色（含固定物建筑，分布在不同地图）/
 * 多建筑 / 多技能 / 多天赋 / 多物品 / 多增减益」的全流程数据，供人肉眼验收与演示使用。
 *
 * 三条纪律：
 * 1. **全部走真实接口**，不直插库：造出来的东西一定满足服务端校验，界面一定能打开。
 * 2. **可重跑**：所有对象按名称查重（已存在就复用），重复执行不会造第二份。
 * 3. **失败要响**：必需的部分失败即抛错退出（退出码 1）；可选部分（立绘、世界观等）失败只告警。
 *
 * 用法（演示后端已起在 8080）：
 *   node tools/demo/seed-full-demo.mjs
 * 前置：tools/demo/portraits/*.png（由 gen-portraits.ps1 生成；缺图则跳过立绘绑定）。
 */
import { readFileSync, existsSync } from 'node:fs'
import { join, dirname } from 'node:path'
import { fileURLToPath } from 'node:url'

const BASE = process.env.DEMO_BASE || 'http://127.0.0.1:8080'
const SHOP = { loginName: 'demo_shop', password: 'Demo12345' }
const PLAYERS = [
  { loginName: 'demo_player', password: 'Demo12345' },
  { loginName: 'demo_player2', password: 'Demo12345' }
]
const PREFIX = '全流程·'
const here = dirname(fileURLToPath(import.meta.url))
const portraitDir = join(here, 'portraits')

// ---------------------------------------------------------------- HTTP 基础

let SHOP_TOKEN = ''
const tokens = new Map()
const stats = { created: 0, reused: 0, skipped: [] }

function fail(where, detail) {
  throw new Error(where + '：' + detail)
}

async function raw(method, path, body, token, extraHeaders) {
  const headers = { ...(extraHeaders || {}) }
  if (token) headers.Authorization = 'Bearer ' + token
  let payload = body
  if (body !== undefined && !(body instanceof FormData)) {
    headers['Content-Type'] = 'application/json'
    payload = JSON.stringify(body)
  }
  const resp = await fetch(BASE + path, { method, headers, body: payload })
  const text = await resp.text()
  let json = null
  try {
    json = text ? JSON.parse(text) : null
  } catch {
    fail(method + ' ' + path, '响应不是 JSON：' + text.slice(0, 200))
  }
  return { status: resp.status, json }
}

async function ok(method, path, body, token) {
  const r = await raw(method, path, body, token)
  if (!r.json || r.json.code !== 0) {
    fail(method + ' ' + path, 'status=' + r.status + ' ' + JSON.stringify(r.json).slice(0, 400))
  }
  return r.json.data
}

const get = (p, t) => ok('GET', p, undefined, t || SHOP_TOKEN)

/**
 * 在一张图上找一个「可通行、没被建筑占、没被角色占」的格。
 * 硬编码坐标会在重跑时撞 40009（不可通行）/ 40909（被占），所以每次按实际数据挑。
 */
const mapCellCache = new Map()
async function freeSpot(mapId, taken) {
  if (!mapCellCache.has(mapId)) mapCellCache.set(mapId, await get('/api/maps/' + mapId + '/cells'))
  const cells = mapCellCache.get(mapId)
  const occupied = new Set()
  for (const c of await get('/api/maps/' + mapId + '/characters')) occupied.add(c.rowNo + ':' + c.colNo)
  for (const b of await get('/api/maps/' + mapId + '/buildings')) {
    for (const c of b.cells || []) occupied.add(c.rowNo + ':' + c.colNo)
  }
  for (const cell of cells) {
    if (cell.passable !== 1) continue
    const key = cell.rowNo + ':' + cell.colNo
    if (occupied.has(key) || taken.has(key)) continue
    taken.add(key)
    return { rowNo: cell.rowNo, colNo: cell.colNo }
  }
  throw new Error('地图 ' + mapId + ' 上没有空格可放')
}

/**
 * 按规则把「属性权重」摊成合法的五项属性：
 * 每项 ≥ 种族基础值，且 Σ(属性 − 种族值) ≤ 额度 10 + 5 × max(0, 等级 − 1)（契约 §90.1）。
 * 不做这一步会撞 40010（AI 随手写的数值经常超额度 / 低于种族值）。
 */
function buildAttrs(base, level, weights) {
  const keys = ['strength', 'constitution', 'spirit', 'agility', 'charm']
  const quota = 10 + 5 * Math.max(0, (level || 1) - 1)
  const attrs = {}
  for (const k of keys) attrs[k] = Number(base?.[k] ?? 0)
  const totalWeight = keys.reduce((s, k) => s + Math.max(0, Number(weights?.[k] ?? 0)), 0) || 1
  let assigned = 0
  for (const k of keys) {
    const want = Math.floor(quota * (Math.max(0, Number(weights?.[k] ?? 0)) / totalWeight))
    attrs[k] += want
    assigned += want
  }
  const order = [...keys].sort((a, b) => Math.max(0, Number(weights?.[b] ?? 0)) - Math.max(0, Number(weights?.[a] ?? 0)))
  let left = quota - assigned
  let idx = 0
  while (left > 0) {
    attrs[order[idx % order.length]] += 1
    idx++
    left--
  }
  return attrs
}
const post = (p, b, t) => ok('POST', p, b, t || SHOP_TOKEN)
const put = (p, b, t) => ok('PUT', p, b, t || SHOP_TOKEN)

async function login(account) {
  const data = await ok('POST', '/api/auth/login', account, '')
  return data.token
}

// ---------------------------------------------------------------- 查重工具

function byName(list, key, name) {
  return (list || []).find((x) => x[key] === name) || null
}

async function reuseOrCreate(label, listPath, listKey, name, createPath, payload) {
  const list = await get(listPath)
  const hit = byName(list, listKey, name)
  if (hit) {
    stats.reused++
    return hit
  }
  const created = await post(createPath, payload)
  stats.created++
  return created
}

// ---------------------------------------------------------------- 立绘

async function uploadPortraits() {
  const mapping = {
    'port-harbormaster.png': '港务官',
    'port-miner.png': '矿工头',
    'port-swamppriest.png': '沼泽祭司',
    'port-lighthouse.png': '灯塔守夜人',
    'port-bandleader.png': '盗贼首领',
    'port-wanderer.png': '流浪法师'
  }
  const urls = {}
  for (const [file, role] of Object.entries(mapping)) {
    const abs = join(portraitDir, file)
    if (!existsSync(abs)) {
      stats.skipped.push('立绘缺失：' + file + '（先跑 tools/demo/gen-portraits.ps1）')
      continue
    }
    const form = new FormData()
    const buf = readFileSync(abs)
    form.append('file', new Blob([buf], { type: 'image/png' }), file)
    const data = await ok('POST', '/api/assets/images', form, SHOP_TOKEN)
    urls[role] = data.url
  }
  return urls
}

// ---------------------------------------------------------------- 定义层数据

const BUFF_DEFS = [
  {
    buffName: PREFIX + '烈焰灼烧', buffCategory: 'DEBUFF', durationRounds: 3,
    buffDesc: '目标被火油点着：持续掉血并消耗体力。',
    effectDesc: '每回合 −6 生命、−2 体力',
    affectBuilding: 0,
    effects: [
      { effectTarget: 'HEALTH_POINT', attrCode: null, effectValue: -6 },
      { effectTarget: 'STAMINA_POINT', attrCode: null, effectValue: -2 }
    ]
  },
  {
    buffName: PREFIX + '铁壁', buffCategory: 'BUFF', durationRounds: 2,
    buffDesc: '架盾防守：短期内体质大幅提升，对固定物建筑也有效。',
    effectDesc: '体质 +3（建筑也能获得）', affectBuilding: 1,
    effects: [{ effectTarget: 'ATTR', attrCode: 'CONSTITUTION', effectValue: 3 }]
  },
  {
    buffName: PREFIX + '迅捷', buffCategory: 'BUFF', durationRounds: 2,
    buffDesc: '身法变快，先手与移动都更从容。', effectDesc: '敏捷 +2', affectBuilding: 0,
    effects: [{ effectTarget: 'ATTR', attrCode: 'AGILITY', effectValue: 2 }]
  },
  {
    buffName: PREFIX + '心灵澄明', buffCategory: 'BUFF', durationRounds: 4,
    buffDesc: '冥想后的清明：精神与心灵点缓慢回复。', effectDesc: '精神值 +5、心灵点 +2',
    affectBuilding: 0,
    effects: [
      { effectTarget: 'SPIRIT_POINT', attrCode: null, effectValue: 5 },
      { effectTarget: 'MIND_POINT', attrCode: null, effectValue: 2 }
    ]
  },
  {
    buffName: PREFIX + '虚弱', buffCategory: 'DEBUFF', durationRounds: 3,
    buffDesc: '中了虚弱诅咒：力量下降、职业点被抽走。', effectDesc: '力量 −2、职业点 −1',
    affectBuilding: 0,
    effects: [
      { effectTarget: 'ATTR', attrCode: 'STRENGTH', effectValue: -2 },
      { effectTarget: 'PROFESSION_POINT', attrCode: null, effectValue: -1 }
    ]
  },
  {
    buffName: PREFIX + '建筑加固', buffCategory: 'BUFF', durationRounds: 5,
    buffDesc: '木石被临时加固：固定物建筑更难被打穿。', effectDesc: '体质 +5（建筑也能获得）',
    affectBuilding: 1,
    effects: [{ effectTarget: 'ATTR', attrCode: 'CONSTITUTION', effectValue: 5 }]
  }
]

const TALENT_DEFS = [
  { talentName: PREFIX + '天生神力', talentDesc: '力量天生出众。', effectDesc: '力量 +3',
    firstStrike: 0, effects: [{ attrCode: 'STRENGTH', numValue: 3 }] },
  { talentName: PREFIX + '皮糙肉厚', talentDesc: '耐打。', effectDesc: '体质 +3',
    firstStrike: 0, effects: [{ attrCode: 'CONSTITUTION', numValue: 3 }] },
  { talentName: PREFIX + '心如止水', talentDesc: '精神稳固。', effectDesc: '精神 +2',
    firstStrike: 0, effects: [{ attrCode: 'SPIRIT', numValue: 2 }] },
  { talentName: PREFIX + '疾风步法', talentDesc: '步伐轻快、抢先出手。', effectDesc: '敏捷 +2、必然先手',
    firstStrike: 1, effects: [{ attrCode: 'AGILITY', numValue: 2 }] },
  { talentName: PREFIX + '长袖善舞', talentDesc: '擅长交际。', effectDesc: '魅力 +3',
    firstStrike: 0, effects: [{ attrCode: 'CHARM', numValue: 3 }] },
  { talentName: PREFIX + '文武兼修', talentDesc: '五维均衡发展。', effectDesc: '力量/精神/魅力各 +1',
    firstStrike: 0, effects: [
      { attrCode: 'STRENGTH', numValue: 1 },
      { attrCode: 'SPIRIT', numValue: 1 },
      { attrCode: 'CHARM', numValue: 1 }
    ] }
]

const ITEM_DEFS = [
  { itemName: PREFIX + '灰港铁剑', itemType: 'WEAPON', volume: 2, itemDesc: '港卫队制式单手剑。',
    weaponDamage: 6, handHoldMode: 'ONE_HAND', stackable: 0, attackRange: 1, useRange: 0, effectRange: 0,
    effects: [{ attrCode: 'STRENGTH', numValue: 1 }] },
  { itemName: PREFIX + '矿工长镐', itemType: 'WEAPON', volume: 3, itemDesc: '矿道里抡得开的双手镐，攻击距离 2。',
    weaponDamage: 9, handHoldMode: 'TWO_HAND', stackable: 0, attackRange: 2, useRange: 0, effectRange: 0,
    effects: [] },
  { itemName: PREFIX + '守夜长枪', itemType: 'WEAPON', volume: 4, itemDesc: '灯塔守夜人的长枪，必然先手。',
    weaponDamage: 7, handHoldMode: 'TWO_HAND', stackable: 0, firstStrike: 1, attackRange: 2,
    useRange: 0, effectRange: 0, effects: [] },
  { itemName: PREFIX + '沼泽短刃', itemType: 'WEAPON', volume: 1, itemDesc: '涂了麻药的短刃。',
    weaponDamage: 3, handHoldMode: 'ONE_HAND', stackable: 0, attackRange: 1, useRange: 0, effectRange: 0,
    effects: [{ attrCode: 'AGILITY', numValue: 1 }],
    // 武器只能挂「持有时生效」的增减益行（timing = HOLD）；「使用时」只允许消耗品
    buffs: [{ buffId: '@虚弱', durationRounds: 99, targetType: 'SELF', timingType: 'HOLD' }] },
  { itemName: PREFIX + '皮甲', itemType: 'ARMOR', armorPart: 'BODY', volume: 3, itemDesc: '熟牛皮胸甲。',
    stackable: 0, effects: [{ attrCode: 'CONSTITUTION', numValue: 1 }] },
  { itemName: PREFIX + '铁盔', itemType: 'ARMOR', armorPart: 'HEAD', volume: 2, itemDesc: '有凹痕的铁盔。',
    stackable: 0, effects: [{ attrCode: 'CONSTITUTION', numValue: 1 }] },
  { itemName: PREFIX + '旅行护腿', itemType: 'ARMOR', armorPart: 'LEG', volume: 2, itemDesc: '防水护腿。',
    stackable: 0, effects: [{ attrCode: 'AGILITY', numValue: 1 }] },
  { itemName: PREFIX + '大行囊', itemType: 'BACKPACK', volume: 1, capacity: 12, itemDesc: '能装很多。',
    stackable: 0, effects: [] },
  { itemName: PREFIX + '治疗药水', itemType: 'CONSUMABLE', volume: 1, itemDesc: '回复生命。',
    healAmount: 12, stackable: 1, useRange: 0, effectRange: 0, effects: [] },
  { itemName: PREFIX + '群体绷带', itemType: 'CONSUMABLE', volume: 1, itemDesc: '范围治疗，作用距离 1。',
    healAmount: 5, stackable: 1, useRange: 1, effectRange: 1, effects: [] },
  { itemName: PREFIX + '还魂香', itemType: 'CONSUMABLE', volume: 1, itemDesc: '唯一能救回 0 血角色的东西。',
    healAmount: 1, reviveEffect: 1, stackable: 1, useRange: 0, effectRange: 0, effects: [] },
  { itemName: PREFIX + '铁壁卷轴', itemType: 'CONSUMABLE', volume: 1, itemDesc: '使用后获得铁壁 2 回合。',
    stackable: 1, useRange: 1, effectRange: 0, effects: [],
    buffs: [{ buffId: '@铁壁', durationRounds: 2, targetType: 'USE_TARGET', timingType: 'USE' }] },
  { itemName: PREFIX + '秘银锭', itemType: 'MATERIAL', volume: 1, itemDesc: '打造材料。', stackable: 1, effects: [] },
  { itemName: PREFIX + '金币', itemType: 'CURRENCY', volume: 0, itemDesc: '通用货币。', stackable: 1,
    isCurrency: 1, effects: [] }
]

const SKILL_DEFS = [
  { skillName: PREFIX + '火花箭', skillType: 'ACTIVE', damageValue: 6, skillDesc: '射出一枚火花，单体伤害。',
    effectDesc: '造成 6 点伤害', costDesc: '精神值 3', useRange: 4, effectRange: 0, rangeType: 'SINGLE',
    costs: [{ costType: 'SPIRIT', costAmount: 3, amountMode: 'FIXED' }], effects: [],
    buffs: [{ buffId: '@烈焰灼烧', durationRounds: 3, targetType: 'CAST_TARGET' }] },
  { skillName: PREFIX + '烈焰新星', skillType: 'ACTIVE', damageValue: 4, skillDesc: '以自身为中心爆开火焰。',
    effectDesc: '范围 1 内各 4 点伤害', costDesc: '精神值 5、体力点 3',
    useRange: 0, effectRange: 1, rangeType: 'AREA',
    costs: [
      { costType: 'SPIRIT', costAmount: 5, amountMode: 'FIXED' },
      { costType: 'STAMINA', costAmount: 3, amountMode: 'FIXED' }
    ], effects: [{ attrCode: 'SPIRIT', numValue: 1 }],
    buffs: [{ buffId: '@烈焰灼烧', durationRounds: 3, targetType: 'CAST_TARGET' }] },
  { skillName: PREFIX + '铁壁术', skillType: 'ACTIVE', skillDesc: '给自己套上一层铁壁。',
    effectDesc: '获得铁壁 2 回合', costDesc: '职业点 1', useRange: 0, effectRange: 0, rangeType: 'SINGLE',
    costs: [{ costType: 'PROFESSION', costAmount: 1, amountMode: 'FIXED' }], effects: [],
    buffs: [{ buffId: '@铁壁', durationRounds: 2, targetType: 'SELF' }] },
  { skillName: PREFIX + '群体净化', skillType: 'ACTIVE', skillDesc: '给周围同伴恢复精神。',
    effectDesc: '范围 1 内恢复精神 5', costDesc: '心灵点 1', useRange: 2, effectRange: 1, rangeType: 'AREA',
    costs: [{ costType: 'MIND', costAmount: 1, amountMode: 'FIXED' }],
    effects: [{ attrCode: 'SPIRIT', numValue: 1 }],
    buffs: [{ buffId: '@心灵澄明', durationRounds: 4, targetType: 'CAST_TARGET' }] },
  { skillName: PREFIX + '献祭斩', skillType: 'ACTIVE', damageValue: 10, skillDesc: '以血换力的一击。',
    effectDesc: '造成 10 点伤害，自己掉 10% 生命', costDesc: '生命值 10%（比例）',
    useRange: 1, effectRange: 0, rangeType: 'SINGLE',
    costs: [{ costType: 'HEALTH', costAmount: 10, amountMode: 'PERCENT' }], effects: [],
    buffs: [{ buffId: '@虚弱', durationRounds: 3, targetType: 'CAST_TARGET' }] },
  { skillName: PREFIX + '急救包扎', skillType: 'ACTIVE', skillDesc: '消耗一份绷带救治目标。',
    effectDesc: '恢复少量生命', costDesc: '体力点 2 + 物品：群体绷带 ×1', useRange: 1, effectRange: 0,
    rangeType: 'SINGLE',
    // 规则：有物品消耗时必须同时有至少一条其它类型消耗，所以这里再挂 2 点体力
    costs: [
      { costType: 'STAMINA', costAmount: 2, amountMode: 'FIXED' },
      { costType: 'ITEM', costAmount: 1, amountMode: 'FIXED', itemType: 'CONSUMABLE' }
    ],
    effects: [] },
  { skillName: PREFIX + '火油陷阱', skillType: 'ACTIVE', damageValue: 2, skillDesc: '泼洒火油并点燃，冷却 1 回合。',
    effectDesc: '作用范围 2 内各 2 点伤害', costDesc: '精神值 4', useRange: 3, effectRange: 2,
    rangeType: 'AREA', cooldownRounds: 1,
    costs: [{ costType: 'SPIRIT', costAmount: 4, amountMode: 'FIXED' }], effects: [],
    buffs: [{ buffId: '@烈焰灼烧', durationRounds: 3, targetType: 'CAST_TARGET' }] },
  { skillName: PREFIX + '石肤', skillType: 'PASSIVE', skillDesc: '被动：体质提升。',
    effectDesc: '体质 +2（无限回合）', costDesc: '无', useRange: 0, effectRange: 0,
    rangeType: 'SINGLE', costs: [], effects: [{ attrCode: 'CONSTITUTION', numValue: 2 }],
    buffs: [{ buffId: '@建筑加固', durationRounds: -1, targetType: 'SELF' }] }
]

// 角色（8 个 NPC；分布在 8 张图）
const NPC_DEFS = [
  { name: '港务官·严铎', portrait: '港务官', race: 0, profession: 0, gender: 'M', level: 6,
    attrs: { strength: 6, constitution: 7, spirit: 3, agility: 4, charm: 7 },
    background: '灰港的港务官，掌握所有船只的进出记录。他知道那晚谁不该出现在码头上。' },
  { name: '矿工头·石须', portrait: '矿工头', race: 2, profession: 0, gender: 'M', level: 7,
    attrs: { strength: 9, constitution: 9, spirit: 2, agility: 3, charm: 3 },
    background: '矮人矿工头，带过三支队伍。旧矿道塌方那天，他亲手把最后一个人推了出来。' },
  { name: '沼泽祭司·苔娅', portrait: '沼泽祭司', race: 1, profession: 1, gender: 'F',
    level: 8, attrs: { strength: 2, constitution: 5, spirit: 10, agility: 4, charm: 6 },
    background: '沼泽祭坛的祭司，能听见水下的低语。她说祭坛最近在「饿」。' },
  { name: '灯塔守夜人·柯温', portrait: '灯塔守夜人', race: 0, profession: 2, gender: 'M',
    level: 5, attrs: { strength: 5, constitution: 6, spirit: 4, agility: 7, charm: 4 },
    background: '灯塔的守夜人，记得每一艘经过的船。他坚称那晚灯是亮的。' },
  { name: '盗贼首领·绯羽', portrait: '盗贼首领', race: 1, profession: 2, gender: 'F',
    level: 9, attrs: { strength: 5, constitution: 5, spirit: 5, agility: 10, charm: 8 },
    background: '灰港地下势力的头目。她不承认自己偷了东西，只承认「暂时保管」。' },
  { name: '流浪法师·墨维', portrait: '流浪法师', race: 0, profession: 1, gender: 'U',
    level: 6, attrs: { strength: 2, constitution: 4, spirit: 9, agility: 5, charm: 5 },
    background: '在港城讨生活的流浪法师，靠替人占卜换一顿饭。他的法术时灵时不灵。' },
  { name: '码头帮工·小六', portrait: null, race: 0, profession: 2, gender: 'M', level: 3,
    attrs: { strength: 6, constitution: 6, spirit: 2, agility: 5, charm: 2 },
    background: '码头上最能跑的小工。他看见有人半夜往水里丢了一个箱子。' },
  { name: '巡夜卫兵·铁皮', portrait: null, race: 2, profession: 0, gender: 'M', level: 4,
    attrs: { strength: 8, constitution: 8, spirit: 2, agility: 3, charm: 3 },
    background: '值夜班的卫兵，盔甲上刻着自己的名字。他打了整晚的瞌睡。' }
]

// 固定物建筑（6 个，分布在不同地图）
const FIXED_BUILDING_DEFS = [
  { name: PREFIX + '木栅栏（港区）', level: 5, attrs: { constitution: 6, strength: 2, spirit: 0, agility: 0, charm: 0 } },
  { name: PREFIX + '石质路障（矿道）', level: 6, attrs: { constitution: 8, strength: 2, spirit: 0, agility: 0, charm: 0 } },
  { name: PREFIX + '祭坛石柱（沼泽）', level: 8, attrs: { constitution: 10, strength: 2, spirit: 0, agility: 0, charm: 0 } },
  { name: PREFIX + '灯塔铁门（灯塔）', level: 7, attrs: { constitution: 9, strength: 2, spirit: 0, agility: 0, charm: 0 } },
  { name: PREFIX + '货箱堆（码头）', level: 4, attrs: { constitution: 5, strength: 2, spirit: 0, agility: 0, charm: 0 } },
  { name: PREFIX + '废弃车厢（矿道）', level: 5, attrs: { constitution: 7, strength: 2, spirit: 0, agility: 0, charm: 0 } }
]

// 建筑（8 个，各放一张图；L 形 / 2×2 / 3×1 等不同形状，格子用不同地形）
const BUILDING_DEFS = [
  { name: PREFIX + '港务所', desc: '灰港的港务办公处，二层石木结构。', mapIndex: 0, origin: [1, 1],
    cells: [
      { rowNo: 0, colNo: 0, cellType: 'STONE', passable: 1, moveCost: 1, isEntrance: 1 },
      { rowNo: 0, colNo: 1, cellType: 'WOOD', passable: 1, moveCost: 1 },
      { rowNo: 1, colNo: 0, cellType: 'WOOD', passable: 1, moveCost: 1 },
      { rowNo: 1, colNo: 1, cellType: 'STONE', passable: 1, moveCost: 1 }
    ] },
  { name: PREFIX + '码头仓库', desc: '堆满货箱的仓库。', mapIndex: 1, origin: [2, 2],
    cells: [
      { rowNo: 0, colNo: 0, cellType: 'WOOD', passable: 1, moveCost: 1, isEntrance: 1 },
      { rowNo: 0, colNo: 1, cellType: 'WOOD', passable: 1, moveCost: 1 },
      { rowNo: 0, colNo: 2, cellType: 'STONE', passable: 1, moveCost: 1 },
      { rowNo: 1, colNo: 2, cellType: 'WOOD', passable: 1, moveCost: 1 }
    ] },
  { name: PREFIX + '矿道升降井', desc: '通往深层的升降井。', mapIndex: 2, origin: [1, 6],
    cells: [
      { rowNo: 0, colNo: 0, cellType: 'STONE', passable: 1, moveCost: 1, isEntrance: 1 },
      { rowNo: 1, colNo: 0, cellType: 'STONE', passable: 1, moveCost: 1 },
      { rowNo: 2, colNo: 0, cellType: 'STONE', passable: 1, moveCost: 1 }
    ] },
  { name: PREFIX + '矿工工棚', desc: '矿工休息的木棚。', mapIndex: 3, origin: [4, 2],
    cells: [
      { rowNo: 0, colNo: 0, cellType: 'WOOD', passable: 1, moveCost: 1, isEntrance: 1 },
      { rowNo: 0, colNo: 1, cellType: 'WOOD', passable: 1, moveCost: 1 },
      { rowNo: 1, colNo: 0, cellType: 'WOOD', passable: 1, moveCost: 1 }
    ] },
  { name: PREFIX + '沼泽祭坛', desc: '半沉在泥水里的石制祭坛。', mapIndex: 4, origin: [2, 4],
    cells: [
      { rowNo: 0, colNo: 0, cellType: 'STONE', passable: 1, moveCost: 1, isEntrance: 1 },
      { rowNo: 0, colNo: 1, cellType: 'STONE', passable: 1, moveCost: 1 },
      { rowNo: 0, colNo: 2, cellType: 'STONE', passable: 1, moveCost: 2 }
    ] },
  { name: PREFIX + '沼泽栈道', desc: '架在泥沼上的木栈道。', mapIndex: 5, origin: [4, 5],
    cells: [
      { rowNo: 0, colNo: 0, cellType: 'WOOD', passable: 1, moveCost: 1, isEntrance: 1 },
      { rowNo: 0, colNo: 1, cellType: 'WOOD', passable: 1, moveCost: 1 },
      { rowNo: 1, colNo: 1, cellType: 'WOOD', passable: 1, moveCost: 1 }
    ] },
  { name: PREFIX + '灯塔基座', desc: '灯塔下方的石砌基座。', mapIndex: 6, origin: [1, 5],
    cells: [
      { rowNo: 0, colNo: 0, cellType: 'STONE', passable: 1, moveCost: 1, isEntrance: 1 },
      { rowNo: 0, colNo: 1, cellType: 'STONE', passable: 1, moveCost: 1 },
      { rowNo: 1, colNo: 0, cellType: 'STONE', passable: 1, moveCost: 1 },
      { rowNo: 1, colNo: 1, cellType: 'STONE', passable: 1, moveCost: 1 }
    ] },
  { name: PREFIX + '守夜哨塔', desc: '广场角落的哨塔。', mapIndex: 7, origin: [2, 1],
    cells: [
      { rowNo: 0, colNo: 0, cellType: 'STONE', passable: 1, moveCost: 1, isEntrance: 1 },
      { rowNo: 1, colNo: 0, cellType: 'STONE', passable: 1, moveCost: 1 },
      { rowNo: 2, colNo: 0, cellType: 'STONE', passable: 1, moveCost: 1 }
    ] }
]

const MAP_CELL_TYPES = ['GRASS', 'SOIL', 'STONE', 'WOOD', 'SWAMP', 'WATER', 'RUINS', 'OBSTACLE', 'SNOW']

// 规则：**一章只能有一张地图**（重复建同章地图 → 40904），所以「多地图」= 多章节。
// 8 章 = 8 张图，建筑 / 固定物建筑 / NPC 分别落在不同的图上。
const CHAPTERS = [
  { chapterNo: 1, chapterName: '灰港上岸', mapName: '码头外滩', mapType: 'OUTDOOR',
    content: '货船靠岸，海雾未散。港务官在清点货物时发现少了一箱。' },
  { chapterNo: 2, chapterName: '仓库清点', mapName: '港口仓库', mapType: 'INDOOR',
    content: '仓库里堆满未登记的货箱，其中一只贴着矿场的封条。' },
  { chapterNo: 3, chapterName: '旧矿道', mapName: '矿道入口', mapType: 'UNDERGROUND',
    content: '线索指向废弃的矿道。矿工头说，那段矿道三年前就封了。' },
  { chapterNo: 4, chapterName: '升降井下', mapName: '矿道深层', mapType: 'UNDERGROUND',
    content: '升降井还能用。井下有新的脚印，尺码和港务官一样。' },
  { chapterNo: 5, chapterName: '沼泽边缘', mapName: '沼泽泥滩', mapType: 'OUTDOOR',
    content: '沼泽深处的祭坛在深夜发出微光。祭司说这是「归还」。' },
  { chapterNo: 6, chapterName: '祭坛深处', mapName: '祭坛石阵', mapType: 'OUTDOOR',
    content: '石阵中央的水面下，沉着那只失踪的箱子。' },
  { chapterNo: 7, chapterName: '灯塔脚下', mapName: '灯塔广场', mapType: 'OUTDOOR',
    content: '所有线索汇到灯塔。守夜人说那晚灯一直亮着。' },
  { chapterNo: 8, chapterName: '灯塔决战', mapName: '灯塔顶层', mapType: 'INDOOR',
    content: '灯室里的航海日志被撕掉了三页。真相只剩一次对质的机会。' }
]

// ---------------------------------------------------------------- 主流程

async function main() {
  SHOP_TOKEN = await login(SHOP)
  for (const p of PLAYERS) tokens.set(p.loginName, await login(p))

  const races = await get('/api/races')
  const professions = await get('/api/professions')
  const raceAttrList = await get('/api/race-attrs')
  const raceAttrById = new Map((raceAttrList || []).map((x) => [x.raceId, x]))
  if (!races.length || !professions.length) fail('基础数据', '种族 / 职业为空，演示库未初始化')
  const raceId = (i) => races[i % races.length].raceId
  const professionId = (i) => professions[i % professions.length].professionId

  console.log('== 1/8 立绘上传 ==')
  const portraits = await uploadPortraits()
  console.log('   立绘 ' + Object.keys(portraits).length + ' 张')

  console.log('== 2/8 增减益定义 ==')
  const buffs = {}
  for (const def of BUFF_DEFS) {
    const { effects, ...rest } = def
    const view = await reuseOrCreate('增减益', '/api/buffs?scope=mine', 'buffName', def.buffName,
      '/api/buffs', { ...rest, effects })
    buffs[def.buffName.replace(PREFIX, '')] = view.buffId
  }

  console.log('== 3/8 天赋定义 ==')
  const talents = []
  for (const def of TALENT_DEFS) {
    const view = await reuseOrCreate('天赋', '/api/talents?scope=mine', 'talentName', def.talentName,
      '/api/talents', def)
    talents.push(view.talentId)
  }

  console.log('== 4/8 物品定义 ==')
  const items = {}
  for (const def of ITEM_DEFS) {
    const payload = { ...def }
    if (Array.isArray(payload.buffs)) {
      payload.buffs = payload.buffs.map((b) => ({ ...b, buffId: buffs[b.buffId.replace('@', '')] }))
    }
    const view = await reuseOrCreate('物品', '/api/items?scope=mine', 'itemName', def.itemName,
      '/api/items', payload)
    items[def.itemName.replace(PREFIX, '')] = view.itemId
  }

  console.log('== 5/8 技能定义 ==')
  const skills = {}
  for (const def of SKILL_DEFS) {
    const payload = { ...def }
    if (Array.isArray(payload.buffs)) {
      payload.buffs = payload.buffs.map((b) => ({ ...b, buffId: buffs[b.buffId.replace('@', '')] }))
    }
    const view = await reuseOrCreate('技能', '/api/skills?scope=mine', 'skillName', def.skillName,
      '/api/skills', payload)
    skills[def.skillName.replace(PREFIX, '')] = view.skillId
  }

  console.log('== 6/8 剧本 / 章节 / 地图 / 建筑 ==')
  const scenarioName = PREFIX + '灰港谜案（八章演示）'
  let scenario = byName(await get('/api/scenarios/mine'), 'scenarioName', scenarioName)
  if (!scenario) {
    scenario = await post('/api/scenarios', {
      scenarioName,
      scenarioSummary: '一套用于全流程演示的四章剧本：多地图、多建筑、多角色、多技能与增减益。'
    })
    stats.created++
  } else {
    stats.reused++
  }
  const scenarioId = scenario.scenarioId

  const chapterIds = []
  for (const ch of CHAPTERS) {
    const existing = byName(await get('/api/scenarios/' + scenarioId + '/chapters'), 'chapterNo', ch.chapterNo)
    let chapter = existing
    if (existing && (existing.chapterName !== ch.chapterName || existing.chapterContent !== ch.content)) {
      // 早期跑批留下的章名不同：按本章定义改名，保证 8 章故事连贯
      chapter = await put('/api/chapters/' + existing.chapterId, {
        chapterName: ch.chapterName, chapterContent: ch.content
      })
    }
    if (!chapter) {
      chapter = await post('/api/scenarios/' + scenarioId + '/chapters', {
        chapterNo: ch.chapterNo, chapterName: ch.chapterName, chapterContent: ch.content
      })
      stats.created++
    }
    chapterIds.push(chapter.chapterId)
    // 章节必须发布，地图才可被战役镜像
    try {
      await post('/api/chapters/' + chapter.chapterId + '/publish', undefined)
    } catch (e) {
      // 已发布再发布会报冲突；忽略
    }
  }

  // 一章一张图：8 章 = 8 张图，格子铺满 9 种地形（2026-12-18 追加雪地 SNOW）
  const mapIds = []
  for (let ci = 0; ci < CHAPTERS.length; ci++) {
    const chapter = CHAPTERS[ci]
    const mapName = PREFIX + '第' + chapter.chapterNo + '章·' + chapter.mapName
    // 一章只能有一张图：同名不在时，先看该章是否已有图（可能是上一次中断留下的），有就复用并改名
    const myMaps = await get('/api/maps/mine')
    let map = byName(myMaps, 'mapName', mapName)
    if (!map) {
      const sameChapter = myMaps.find((m) => m.chapterId === chapterIds[ci])
      if (sameChapter) {
        map = await put('/api/maps/' + sameChapter.mapId, { mapName, mapType: chapter.mapType })
        stats.reused++
      } else {
        map = await post('/api/maps', {
          chapterId: chapterIds[ci],
          mapName,
          rowCount: 12,
          colCount: 10,
          mapType: chapter.mapType,
          effectDesc: '演示用地图：铺满 9 种地形格（含雪地）。'
        })
        stats.created++
      }
    } else {
      stats.reused++
    }
    mapIds.push(map.mapId)
    // 铺格子：9 种类型轮转（含雪地 SNOW）；水/障碍不可通行，沼泽耗 2 点，雪地可通行耗 1 点
    const cells = []
    for (let r = 0; r < 12; r++) {
      for (let c = 0; c < 10; c++) {
        const type = MAP_CELL_TYPES[(r * 10 + c + ci) % MAP_CELL_TYPES.length]
        cells.push({
          rowNo: r, colNo: c, cellType: type,
          passable: type === 'OBSTACLE' || type === 'WATER' ? 0 : 1,
          moveCost: type === 'SWAMP' ? 2 : 1
        })
      }
    }
    try {
      await put('/api/maps/' + map.mapId + '/cells', { cells })
    } catch (e) {
      // 重跑时该格已被建筑落位占用（40908）：格子早已铺好，跳过即可
      if (!/40908|建筑占用/.test(String(e.message))) throw e
    }
  }

  // 建筑：定义 → 落位到指定地图
  for (const def of BUILDING_DEFS) {
    const building = await reuseOrCreate('建筑', '/api/buildings/mine', 'buildingName', def.name,
      '/api/buildings', {
        buildingName: def.name,
        buildingDesc: def.desc,
        destructible: 1,
        cells: def.cells
      })
    // 落位（已落位会冲突 → 忽略）
    try {
      await post('/api/maps/' + mapIds[def.mapIndex] + '/buildings', {
        buildingId: building.buildingId,
        originRow: def.origin[0],
        originCol: def.origin[1]
      })
    } catch (e) {
      if (!/已|冲突|overlap|重复/.test(String(e.message))) throw e
    }
  }

  // 地图格增减益：头两张图各挂两个（验证格 buff 与迷雾）
  try {
    const cellsA = await get('/api/maps/' + mapIds[0] + '/cells')
    const cellsB = await get('/api/maps/' + mapIds[2] + '/cells')
    const pickA = cellsA.find((x) => x.cellType === 'GRASS')
    const pickB = cellsA.filter((x) => x.cellType === 'SWAMP')[0]
    if (pickA) await put('/api/maps/' + mapIds[0] + '/cells/' + pickA.mapCellId + '/buffs/' + buffs['铁壁'], {})
    if (pickB) await put('/api/maps/' + mapIds[0] + '/cells/' + pickB.mapCellId + '/buffs/' + buffs['虚弱'], {})
    const pickC = cellsB.find((x) => x.cellType === 'STONE')
    if (pickC) await put('/api/maps/' + mapIds[2] + '/cells/' + pickC.mapCellId + '/buffs/' + buffs['烈焰灼烧'], {})
  } catch (e) {
    stats.skipped.push('地图格增减益：' + e.message.slice(0, 120))
  }

  // 世界观：挂到剧本上（发布后冻结）
  try {
    const wvName = PREFIX + '灰港世界观'
    let wv = byName(await get('/api/worldviews'), 'worldviewTitle', wvName)
    if (!wv) {
      wv = await post('/api/worldviews', {
        worldviewTitle: wvName,
        worldviewContent: '灰港是一座靠海运活着的城市。雾季长达四个月，灯塔是唯一的坐标。三年前旧矿道塌方后，港城的货物流向就变了。'
      })
    }
    await put('/api/scenarios/' + scenarioId + '/worldview', { worldviewId: wv.worldviewId })
  } catch (e) {
    stats.skipped.push('世界观挂载：' + e.message.slice(0, 120))
  }

  // 剧本发布（战役创建要求已发布）
  try {
    await post('/api/scenarios/' + scenarioId + '/publish', undefined)
  } catch (e) {
    if (!/已发布|状态|冲突/.test(String(e.message))) throw e
  }

  console.log('== 7/8 角色卡（NPC / 固定物建筑 / 玩家卡） ==')
  const npcIds = []
  const npcNames = []
  for (let i = 0; i < NPC_DEFS.length; i++) {
    const def = NPC_DEFS[i]
    const displayName = PREFIX + def.name
    const defRaceId = raceId(def.race)
    const attrs = buildAttrs(raceAttrById.get(defRaceId), def.level, def.attrs)
    const payload = {
      characterName: displayName,
      gender: def.gender,
      raceId: defRaceId,
      professionId: professionId(def.profession),
      background: def.background,
      level: def.level,
      ...attrs,
      characterKind: 'NPC'
    }
    if (def.portrait && portraits[def.portrait]) payload.portraitUrl = portraits[def.portrait]
    const view = await reuseOrCreate('NPC', '/api/npc-characters', 'characterName', displayName,
      '/api/npc-characters', payload)
    try {
      await post('/api/npc-characters/' + view.characterId + '/enable', undefined)
    } catch (e) { /* 已启用 */ }
    // 立绘同步：重启脚本时补上后到的立绘（复用路径也要刷）
    if (def.portrait && portraits[def.portrait]) {
      try {
        await put('/api/npc-characters/' + view.characterId, { portraitUrl: portraits[def.portrait] })
      } catch (e) {
        stats.skipped.push('立绘绑定（' + displayName + '）：' + e.message.slice(0, 100))
      }
    }
    npcIds.push(view.characterId)
    npcNames.push(displayName)
  }

  const fixedIds = []
  // 固定物建筑没有种族；属性同样受额度约束（额度按等级算），权重要"硬"一点
  const fixedBase = { strength: 0, constitution: 0, spirit: 0, agility: 0, charm: 0 }
  for (const def of FIXED_BUILDING_DEFS) {
    const attrs = buildAttrs(fixedBase, def.level, def.attrs)
    const payload = {
      characterName: def.name,
      characterKind: 'FIXED_BUILDING',
      level: def.level,
      ...attrs
    }
    const view = await reuseOrCreate('固定物建筑', '/api/npc-characters', 'characterName', def.name,
      '/api/npc-characters', payload)
    try {
      await post('/api/npc-characters/' + view.characterId + '/enable', undefined)
    } catch (e) { /* 已启用 */ }
    fixedIds.push(view.characterId)
  }

  // 玩家卡：各建一张（玩家本人创建 + 启用）
  const playerCards = []
  for (const p of PLAYERS) {
    const token = tokens.get(p.loginName)
    const cardName = PREFIX + (p.loginName === 'demo_player' ? '调查员·林' : '抄书人·祁')
    const mine = await get('/api/characters?scope=mine', token).catch(() => [])
    let card = byName(Array.isArray(mine) ? mine : [], 'characterName', cardName)
    // 玩家卡建卡必须带**五项属性**：不带 → 数值列全 NULL → 生命值 0 → 战役里是「鬼魂」态。
    // 额度 = 10 + 5 × max(0, 等级 − 1)，等级固定 1 → 10 点，且每项不得低于种族值。
    const playerAttrs = buildAttrs(raceAttrById.get(raceId(0)), 1,
      { strength: 2, constitution: 3, spirit: 3, agility: 1, charm: 1 })
    if (!card) {
      card = await post('/api/characters', {
        characterName: cardName, gender: 'F', raceId: raceId(0), level: 1, ...playerAttrs
      }, token)
      stats.created++
    } else {
      stats.reused++
    }
    try {
      await post('/api/characters/' + card.characterId + '/enable', undefined, token)
    } catch (e) { /* 已启用 */ }
    playerCards.push({ token, characterId: card.characterId, characterName: cardName })
  }

  console.log('== 8/8 战役 / 场次 / 出勤 / 站位 / 共享 ==')

  /** 战役角色去重：同一角色（同名 + 同类别）只保留最早一条 ACTIVE，其余停用。 */
  const dedupeCampaignCharacters = async (campaignId) => {
    const chars = await get('/api/campaigns/' + campaignId + '/characters')
    const groups = new Map()
    for (const c of chars) {
      if (c.status !== 'ACTIVE') continue
      const key = c.characterKind + '|' + c.characterName
      if (!groups.has(key)) groups.set(key, [])
      groups.get(key).push(c)
    }
    for (const list of groups.values()) {
      if (list.length <= 1) continue
      list.sort((a, b) => String(a.createdAt).localeCompare(String(b.createdAt)))
      for (const extra of list.slice(1)) {
        try {
          if (extra.characterKind === 'FIXED_BUILDING') {
            await post('/api/campaigns/' + campaignId + '/characters/' + extra.campaignCharacterId
              + '/fixed-building-remove', undefined)
          } else {
            await post('/api/campaigns/' + campaignId + '/characters/' + extra.campaignCharacterId
              + '/deactivate', undefined)
          }
        } catch (e) {
          stats.skipped.push('战役角色去重：' + e.message.slice(0, 100))
        }
      }
    }
  }

  /** 装备位映射（按物品名）。 */
  const SLOT_BY_ITEM = {
    灰港铁剑: 'RIGHT_HAND', 矿工长镐: 'RIGHT_HAND', 沼泽短刃: 'RIGHT_HAND', 守夜长枪: 'RIGHT_HAND',
    皮甲: 'BODY', 铁盔: 'HEAD', 旅行护腿: 'LEG', 大行囊: 'BACKPACK'
  }

  /** 物品整理：该装备的装上，多余的同名未装备行移除（重跑累积的重复）。 */
  const tidyItems = async (characterId) => {
    const items = (await get('/api/characters/' + characterId + '/items')).items || []
    const groups = new Map()
    for (const it of items) {
      if (!groups.has(it.itemName)) groups.set(it.itemName, [])
      groups.get(it.itemName).push(it)
    }
    for (const [name, list] of groups) {
      const slot = SLOT_BY_ITEM[name.replace(PREFIX, '')]
      let equipped = list.find((x) => x.equipSlot)
      if (slot && !equipped) {
        try {
          await post('/api/characters/' + characterId + '/items/' + list[0].characterItemId + '/equip',
            { equipSlot: slot })
          equipped = list[0]
        } catch (e) {
          stats.skipped.push('补装备（' + name + '）：' + e.message.slice(0, 100))
        }
      }
      const extras = list.filter((x) => !x.equipSlot && (!equipped || x.characterItemId !== equipped.characterItemId))
      for (const extra of extras) {
        try {
          await post('/api/characters/' + characterId + '/items/' + extra.characterItemId + '/remove',
            { confirm: true })
        } catch (e) { /* 已在别处移除 */ }
      }
    }
  }
  // 开团前提：剧本必须在本店书架上（否则 40405）
  try {
    const shelfName = PREFIX + '灰港书架'
    let shelf = byName(await get('/api/bookshelves/mine'), 'bookshelfName', shelfName)
    if (!shelf) {
      shelf = await post('/api/bookshelves', { bookshelfName: shelfName })
    }
    try {
      await post('/api/bookshelves/' + shelf.bookshelfId + '/scenarios', { scenarioId })
    } catch (e) {
      if (!/已|冲突|上架/.test(String(e.message))) throw e
    }
  } catch (e) {
    fail('剧本上架', e.message)
  }
  const campaignName = PREFIX + '灰港谜案·全流程演示团'
  let campaign = byName(await get('/api/campaigns/mine'), 'campaignName', campaignName)
  if (!campaign) {
    campaign = await post('/api/campaigns', { campaignName, scenarioId })
    stats.created++
  } else {
    stats.reused++
  }
  const campaignId = campaign.campaignId

  // 拉两名玩家进战役
  for (const p of PLAYERS) {
    const me = await get('/api/users/me', tokens.get(p.loginName))
    try {
      await post('/api/campaigns/' + campaignId + '/members', { userId: me.userId })
    } catch (e) { /* 已在团 */ }
  }

  // 角色进战役（NPC 由店家放；玩家卡由玩家自己放）
  const npcCampaignCharacterIds = []
  for (const id of npcIds) {
    try {
      const cc = await post('/api/campaigns/' + campaignId + '/characters', { characterId: id })
      npcCampaignCharacterIds.push(cc.campaignCharacterId)
    } catch (e) {
      if (/40920|已/.test(String(e.message))) {
        const list = await get('/api/campaigns/' + campaignId + '/characters')
        const hit = list.find((x) => x.characterId === id)
        if (hit) npcCampaignCharacterIds.push(hit.campaignCharacterId)
      } else {
        throw e
      }
    }
  }
  // 固定物建筑每次「引入」都会新建实例（契约 §137），所以先按名字查重，避免重跑造出多份
  const existingCampaignChars = await get('/api/campaigns/' + campaignId + '/characters')
  const activeByName = (name, kind) => existingCampaignChars.find(
    (c) => c.status === 'ACTIVE' && c.characterKind === kind && c.characterName === name)
  const fixedCampaignCharacterIds = []
  for (let i = 0; i < fixedIds.length; i++) {
    const hit = activeByName(FIXED_BUILDING_DEFS[i].name, 'FIXED_BUILDING')
    if (hit) {
      fixedCampaignCharacterIds.push(hit.campaignCharacterId)
      continue
    }
    const cc = await post('/api/campaigns/' + campaignId + '/characters', { characterId: fixedIds[i] })
    fixedCampaignCharacterIds.push(cc.campaignCharacterId)
  }
  const playerCampaignCharacterIds = []
  for (const pc of playerCards) {
    const hit = activeByName(pc.characterName, 'PLAYER')
    if (hit) {
      playerCampaignCharacterIds.push(hit.campaignCharacterId)
      continue
    }
    // 批次 154：可能已有一行 INACTIVE（曾因退团被 R10 停用 / 上一轮跑出来的）。
    // 直接 POST 会 40920（同战役同卡唯一），所以先查全量行：有就「启用」，没有才「加卡」。
    const allRows = await get('/api/campaigns/' + campaignId + '/characters')
    const existing = allRows.find((x) => x.characterId === pc.characterId)
    if (existing) {
      if (existing.status !== 'ACTIVE') {
        try {
          await post('/api/campaigns/' + campaignId + '/characters/'
            + existing.campaignCharacterId + '/activate', undefined, pc.token)
          stats.created++
        } catch (e) {
          stats.skipped.push('玩家卡启用（' + pc.characterName + '）：' + e.message.slice(0, 100))
        }
      }
      playerCampaignCharacterIds.push(existing.campaignCharacterId)
      continue
    }
    const cc = await post('/api/campaigns/' + campaignId + '/characters',
      { characterId: pc.characterId }, pc.token)
    playerCampaignCharacterIds.push(cc.campaignCharacterId)
  }

  await dedupeCampaignCharacters(campaignId)

  // 场次：三场（一场已结束、一场进行中、一场计划中）+ 出勤
  const sessions = await get('/api/campaigns/' + campaignId + '/sessions')
  const sessionIds = []
  if (sessions.length < 3) {
    for (let i = 0; i < 3; i++) {
      const s = await post('/api/campaigns/' + campaignId + '/sessions', {
        plannedStartAt: null, plannedEndAt: null
      })
      sessionIds.push(s.sessionId)
    }
  } else {
    sessionIds.push(...sessions.map((s) => s.sessionId))
  }
  const userIds = []
  for (const p of PLAYERS) {
    userIds.push((await get('/api/users/me', tokens.get(p.loginName))).userId)
  }
  try {
    await put('/api/sessions/' + sessionIds[0] + '/attendance', {
      records: [
        ...userIds.map((u, i) => ({ userId: u, status: i === 0 ? 'PRESENT' : 'LATE' }))
      ]
    })
    try {
      await post('/api/sessions/' + sessionIds[0] + '/finish', {
        progressChapterId: chapterIds[0],
        summary: '第一章跑完：玩家在码头找到了被丢进水里的空箱。'
      })
    } catch (e) {
      // 重跑时该场次已是 FINISHED（40902）：幂等忽略
      if (!/40902|FINISHED/.test(String(e.message))) throw e
    }
  } catch (e) {
    stats.skipped.push('场次出勤 / 结束：' + e.message.slice(0, 120))
  }
  try {
    await post('/api/sessions/' + sessionIds[1] + '/start', undefined)
    await put('/api/sessions/' + sessionIds[1] + '/attendance', {
      records: userIds.map((u) => ({ userId: u, status: 'PRESENT' }))
    })
  } catch (e) {
    stats.skipped.push('场次开始 / 出勤：' + e.message.slice(0, 120))
  }

  // 战役进度推到第 4 章（这样四章地图都能在桌面下拉里查看）
  try {
    // 进度只增不减（40951）：已经是第 8 章时再推进只会报错，忽略
    await put('/api/campaigns/' + campaignId + '/current-chapter', { chapterNo: CHAPTERS.length })
  } catch (e) {
    if (!/40951|只能往前/.test(String(e.message))) stats.skipped.push('推进章节：' + e.message.slice(0, 120))
  }

  // 角色落位（批次 153 / 契约 §144.1）：**战役里的每个角色都必须有确切地图位置**。
  // 统一走主持人「新角色落位」（POST /actions/place-character）：只收还没上图的角色、
  // 不扣体力（玩家卡建卡时体力常常是 0，旧的 PUT position 会被 40915 拦下）、不结束回合。
  // 一张图一个角色轮着放：先按棋盘式分散，避免全堆在第一张图。
  const takenSpots = new Set()
  const placementBoard = await get('/api/campaigns/' + campaignId + '/board')
  const unplaced = (placementBoard.characters || []).filter((c) => !c.mapId)
  for (let i = 0; i < unplaced.length; i++) {
    const chapterNo = (i % mapIds.length) + 1
    const mapId = mapIds[chapterNo - 1]
    try {
      const spot = await freeSpot(mapId, takenSpots)
      await post('/api/campaigns/' + campaignId + '/actions/place-character', {
        campaignCharacterId: unplaced[i].campaignCharacterId,
        chapterNo,
        rowNo: spot.rowNo,
        colNo: spot.colNo
      })
    } catch (e) {
      stats.skipped.push('角色落位（' + unplaced[i].characterName + '）：' + e.message.slice(0, 100))
    }
  }
  // 落位是**必需部分**：还有角色没位置时，「开始战役」会被 40970 拒，演示库就不完整。
  const afterPlacement = await get('/api/campaigns/' + campaignId + '/board')
  const stillUnplaced = (afterPlacement.characters || []).filter((c) => !c.mapId)
  if (stillUnplaced.length > 0) {
    fail('角色落位', '还有 ' + stillUnplaced.length + ' 个角色没有地图位置：'
      + stillUnplaced.map((c) => c.characterName).join('、'))
  }

  // 天赋 / 技能授予：给每个 NPC 2 天赋 + 2 技能（轮流分配，保证覆盖面）
  const talentIds = Object.values(talents)
  const skillIds = Object.values(skills)
  for (let i = 0; i < npcIds.length; i++) {
    for (let k = 0; k < 2; k++) {
      try {
        await post('/api/characters/' + npcIds[i] + '/talents',
          { talentId: talentIds[(i + k) % talentIds.length] })
      } catch (e) { /* 已授予 */ }
      try {
        await post('/api/characters/' + npcIds[i] + '/skills',
          { skillId: skillIds[(i + k) % skillIds.length] })
      } catch (e) { /* 已授予 */ }
    }
  }
  // 玩家卡也授一个天赋 + 一个技能
  for (let i = 0; i < playerCards.length; i++) {
    try {
      await post('/api/characters/' + playerCards[i].characterId + '/talents',
        { talentId: talentIds[i % talentIds.length] }, playerCards[i].token)
    } catch (e) { /* 已授予 */ }
    try {
      await post('/api/characters/' + playerCards[i].characterId + '/skills',
        { skillId: skillIds[i % skillIds.length] }, playerCards[i].token)
    } catch (e) { /* 已授予 */ }
  }

  // 物品：给前 4 个 NPC 配一套装备并穿上（武器 / 护甲 / 背包 / 消耗品）
  const gearPlan = [
    { weapon: '灰港铁剑', armor: ['皮甲', '铁盔', '旅行护腿'], backpack: '大行囊', consumable: '治疗药水' },
    { weapon: '矿工长镐', armor: ['皮甲'], backpack: '大行囊', consumable: '还魂香' },
    { weapon: '沼泽短刃', armor: ['旅行护腿'], backpack: '大行囊', consumable: '群体绷带' },
    { weapon: '守夜长枪', armor: ['铁盔', '皮甲'], backpack: '大行囊', consumable: '铁壁卷轴' }
  ]
  for (let i = 0; i < gearPlan.length && i < npcIds.length; i++) {
    const plan = gearPlan[i]
    // 重跑幂等：该角色已持有同名物品就跳过（否则重复发会撑爆背包 → 40014）
    const held = new Set(((await get('/api/characters/' + npcIds[i] + '/items')).items || [])
      .map((it) => it.itemName))
    const give = async (itemName, slot) => {
      const itemId = items[itemName]
      if (!itemId) return null
      if (held.has(PREFIX + itemName)) return null
      try {
        const added = await post('/api/characters/' + npcIds[i] + '/items', { itemId, quantity: 1 })
        if (slot) {
          await post('/api/characters/' + npcIds[i] + '/items/' + added.characterItemId + '/equip',
            { equipSlot: slot })
        }
        return added
      } catch (e) {
        stats.skipped.push('物品发放（' + npcNames[i] + '/' + itemName + '）：' + e.message.slice(0, 100))
        return null
      }
    }
    // 顺序铁律：**先装背包**，否则散放物品一律 40013「未装备背包」
    if (plan.backpack) await give(plan.backpack, 'BACKPACK')
    await give(plan.weapon, 'RIGHT_HAND')
    const armorSlots = { 皮甲: 'BODY', 铁盔: 'HEAD', 旅行护腿: 'LEG' }
    for (const a of plan.armor || []) await give(a, armorSlots[a] || null)
    if (plan.consumable) await give(plan.consumable, null)
  }

  // 物品整理：把该装备的装上、清掉重跑累积的重复行
  for (let i = 0; i < gearPlan.length && i < npcIds.length; i++) {
    await tidyItems(npcIds[i])
  }

  // 玩家仓库：各发一批物品
  for (let pi = 0; pi < PLAYERS.length; pi++) {
    const me = await get('/api/users/me', tokens.get(PLAYERS[pi].loginName))
    try {
      // 仓库容量放宽：重跑会叠加库存，40 会撞 40017
      await put('/api/warehouse/' + me.userId + '/capacity', { capacity: 300 })
    } catch (e) { /* 容量已够 */ }
    const grantList = ['治疗药水', '群体绷带', '还魂香', '秘银锭', '金币', '灰港铁剑', '皮甲']
    for (const itemName of grantList) {
      try {
        // 不可堆叠物品只能发 1 件（否则 40000「不可堆叠物品」）
        const stackable = ['治疗药水', '群体绷带', '还魂香', '铁壁卷轴', '秘银锭', '金币'].includes(itemName)
        await post('/api/warehouse/' + me.userId + '/items',
          { itemId: items[itemName], quantity: itemName === '金币' ? 500 : (stackable ? 2 : 1) })
      } catch (e) {
        stats.skipped.push('仓库发放（' + itemName + '）：' + e.message.slice(0, 100))
      }
    }
  }

  // 结算战役行动顺序（让桌面「轮到谁」有值）
  try {
    await post('/api/campaigns/' + campaignId + '/initiative', {})
  } catch (e) {
    stats.skipped.push('结算行动顺序：' + e.message.slice(0, 120))
  }

  // 战役转「进行中」：首次跑是 PREPARING，开团后才有战斗与出勤语义
  try {
    await put('/api/campaigns/' + campaignId, { status: 'ONGOING' })
  } catch (e) {
    stats.skipped.push('战役转进行中：' + e.message.slice(0, 100))
  }

  // 商店价格：三种物品用金币标价（覆盖「店家上架 / 玩家商城」）
  try {
    const me = await get('/api/users/me')
    const prices = [['治疗药水', 30], ['灰港铁剑', 120], ['皮甲', 80]]
    for (const [itemName, price] of prices) {
      const itemId = items[itemName]
      if (!itemId || !items['金币']) continue
      await put('/api/shop/' + me.userId + '/prices/' + itemId + '/' + items['金币'], { price })
    }
  } catch (e) {
    stats.skipped.push('商店标价：' + e.message.slice(0, 120))
  }

  // 2026-12-05 用户裁定：战斗功能整体删除（接口与测试一并删），造数不再建战斗。
  // （战斗造数块已于 2026-12-05 按用户裁定删除：战斗功能整体下线，接口与测试一并删除。）


  console.log('\n完成：新建 ' + stats.created + ' 项，复用 ' + stats.reused + ' 项')
  console.log('剧本：' + scenarioId)
  console.log('战役：' + campaignId)
  console.log('地图：' + mapIds.length + ' 张；建筑：' + BUILDING_DEFS.length + ' 个；NPC：' + npcIds.length
    + '；固定物建筑：' + fixedIds.length + '；技能：' + skillIds.length + '；天赋：' + talentIds.length
    + '；物品：' + Object.keys(items).length + '；增减益：' + Object.keys(buffs).length)
  if (stats.skipped.length) {
    console.log('跳过 / 告警 ' + stats.skipped.length + ' 条：')
    for (const s of stats.skipped) console.log('  - ' + s)
  }
}

main().catch((e) => {
  console.error('SEED-FAILED: ' + e.message)
  process.exit(1)
})
