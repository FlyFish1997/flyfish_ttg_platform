#!/usr/bin/env node
/**
 * 视野闸门演示数据（批次 162 / 契约 §152 / 业务规则 §92 / D177）。
 *
 * 目的：造一套**肉眼可验收**的数据，把本批三条口径各自摆成一个能当场操作的局面：
 *
 *   ① 看不见的对象不能交互  —— 同一张图上放「看得见的」与「看不见的」两组目标
 *   ② 范围溢出允许          —— 一个范围技能，效果圈扫到视野外的目标，照常掉血
 *   ③ 不能走进未探索区域    —— 同一张图上摆出「视野内」「薄雾（已探索）」「全雾（未探索）」三片区域
 *
 * 三条纪律（与 tools/demo/seed-full-demo.mjs 同一套）：
 *   1. **全部走真实接口**，不直插库；
 *   2. **可重跑**：所有对象按名称查重，重跑只补缺；
 *   3. **失败要响**：必需部分失败即抛错、退出码 1。
 *
 * 前置：演示后端已起（默认 http://127.0.0.1:8080，可用 DEMO_BASE 覆盖），
 *       演示账号 demo_shop / demo_player（密码 Demo12345）。
 *
 * 用法：node tools/demo/seed-vision-demo.mjs
 */
import { existsSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const BASE = process.env.DEMO_BASE || 'http://127.0.0.1:8080'
const SHOP = { loginName: 'demo_shop', password: 'Demo12345' }
const PLAYER = { loginName: 'demo_player', password: 'Demo12345' }
const PREFIX = '视野演示·'

let SHOP_TOKEN = ''
let PLAYER_TOKEN = ''

const stats = { created: 0, reused: 0, skipped: [] }

function fail(where, detail) {
  throw new Error(where + '：' + detail)
}

async function raw(method, path, body, token) {
  const headers = {}
  if (token) headers.Authorization = 'Bearer ' + token
  let payload = body
  if (body !== undefined && body !== null) {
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
const post = (p, b, t) => ok('POST', p, b, t || SHOP_TOKEN)
const put = (p, b, t) => ok('PUT', p, b, t || SHOP_TOKEN)

async function login(account) {
  return (await ok('POST', '/api/auth/login', account, '')).token
}

function byName(list, key, name) {
  return (list || []).find((x) => x[key] === name) || null
}

async function reuseOrCreate(listPath, listKey, name, createPath, payload) {
  const hit = byName(await get(listPath), listKey, name)
  if (hit) {
    stats.reused++
    return hit
  }
  stats.created++
  return post(createPath, payload)
}

/** 五项属性摊成合法值：每项 ≥ 种族基础，Σ 增量 ≤ 额度（契约 §90.1）。 */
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

async function main() {
  SHOP_TOKEN = await login(SHOP)
  PLAYER_TOKEN = await login(PLAYER)

  const races = await get('/api/races')
  const professions = await get('/api/professions')
  const raceAttrList = await get('/api/race-attrs')
  if (!races?.length || !professions?.length) fail('基础数据', '种族 / 职业为空，演示库未初始化')
  const raceAttrById = new Map((raceAttrList || []).map((x) => [x.raceId, x]))
  const human = races.find((r) => r.raceName === '人类') ?? races[0]
  const warrior = professions.find((p) => p.professionName === '战士') ?? professions[0]

  // ---------------- 1. 剧本 / 章节 / 地图 ----------------
  console.log('== 1/6 剧本 / 章节 / 地图 ==')
  const scenarioName = PREFIX + '视野验证剧本'
  let scenario = byName(await get('/api/scenarios/mine'), 'scenarioName', scenarioName)
  if (!scenario) {
    scenario = await post('/api/scenarios', {
      scenarioName,
      scenarioSummary: '专用于验收「看不见就不能交互 / 范围溢出允许 / 不能走进未探索区域」三条口径。'
    })
    stats.created++
  } else {
    stats.reused++
  }
  const scenarioId = scenario.scenarioId

  const chapterName = PREFIX + '第一章·视野试验场'
  let chapter = byName(await get('/api/scenarios/' + scenarioId + '/chapters'), 'chapterName', chapterName)
  if (!chapter) {
    chapter = await post('/api/scenarios/' + scenarioId + '/chapters', {
      chapterNo: 1,
      chapterName,
      chapterContent: '一片开阔的试验场，用来验证视野闸门。'
    })
    stats.created++
  } else {
    stats.reused++
  }
  try { await post('/api/chapters/' + chapter.chapterId + '/publish', undefined) } catch { /* 已发布 */ }
  try { await post('/api/scenarios/' + scenarioId + '/publish', undefined) } catch { /* 已发布 */ }

  // 地图必须 20×20：视野距离 5，要同时摆出「视野内 / 薄雾 / 全雾」三片区域
  const mapName = PREFIX + '视野试验场（20×20）'
  let map = byName(await get('/api/maps/mine'), 'mapName', mapName)
  if (!map) {
    map = await post('/api/maps', {
      chapterId: chapter.chapterId,
      mapName,
      rowCount: 20,
      colCount: 20,
      mapType: 'OUTDOOR',
      effectDesc: '全图草地，便于观察视野边界。'
    })
    stats.created++
    // 全图铺草地（可通行、耗 1）
    const cells = []
    for (let r = 0; r < 20; r++) {
      for (let c = 0; c < 20; c++) {
        cells.push({ rowNo: r, colNo: c, cellType: 'GRASS', passable: 1, moveCost: 1 })
      }
    }
    await put('/api/maps/' + map.mapId + '/cells', { cells })
  } else {
    stats.reused++
  }
  const mapId = map.mapId

  // ---------------- 2. 建筑（用来验证「入口格已知 → 楼内可进」） ----------------
  console.log('== 2/6 建筑 ==')
  const buildingName = PREFIX + '试验小屋（2×2，入口在左上）'
  const building = await reuseOrCreate('/api/buildings/mine', 'buildingName', buildingName,
    '/api/buildings', {
      buildingName,
      buildingDesc: '用于验证：站在门外看不见楼内，但经入口可以走进去。',
      destructible: 1,
      cells: [
        { rowNo: 0, colNo: 0, cellType: 'STONE', passable: 1, moveCost: 1, isEntrance: 1 },
        { rowNo: 0, colNo: 1, cellType: 'WOOD', passable: 1, moveCost: 1 },
        { rowNo: 1, colNo: 0, cellType: 'WOOD', passable: 1, moveCost: 1 },
        { rowNo: 1, colNo: 1, cellType: 'STONE', passable: 1, moveCost: 1 }
      ]
    })
  try {
    await post('/api/maps/' + mapId + '/buildings', {
      buildingId: building.buildingId,
      originRow: 14,
      originCol: 14
    })
  } catch (e) {
    if (!/已|冲突|overlap|重复|占用/.test(String(e.message))) throw e
  }

  // ---------------- 3. 技能（范围技能用来验证「溢出允许」） ----------------
  console.log('== 3/6 技能 ==')
  const areaSkillName = PREFIX + '视野外也能扫到（范围 3）'
  const areaSkill = await reuseOrCreate('/api/skills?scope=mine', 'skillName', areaSkillName,
    '/api/skills', {
      skillName: areaSkillName,
      skillType: 'ACTIVE',
      skillDesc: '以释放点为中心、半径 3 的范围伤害；用来验证「瞄准点在视野内、溢出目标照常结算」。',
      effectDesc: '范围 3 内各 5 点伤害',
      costDesc: '精神值 2',
      damageValue: 5,
      useRange: 5,
      effectRange: 3,
      rangeType: 'AREA',
      costs: [{ costType: 'SPIRIT', costAmount: 2, amountMode: 'FIXED' }],
      effects: []
    })

  // 武器：攻击距离 9 —— **必须比「远处目标」的 8 格更远**，
  // 否则距离闸（40949）会先拦下，演示不出「距离够但看不见」（40972）。
  console.log('== 3.5/6 武器 ==')
  const bowName = PREFIX + '长弓（攻击距离 9）'
  const bow = await reuseOrCreate('/api/items?scope=mine', 'itemName', bowName,
    '/api/items', {
      itemName: bowName,
      itemType: 'WEAPON',
      volume: 2,
      itemDesc: '攻击距离 9，用来演示「距离够、但看不见」时被视野闸拦下。',
      weaponDamage: 3,
      handHoldMode: 'TWO_HAND',
      stackable: 0,
      attackRange: 9,
      useRange: 0,
      effectRange: 0,
      effects: []
    })

  // ---------------- 4. 角色卡 ----------------
  console.log('== 4/6 角色卡 ==')
  async function ensureNpc(name, attrs, extra) {
    const payload = {
      characterName: name,
      characterKind: 'NPC',
      gender: 'M',
      raceId: human.raceId,
      professionId: warrior.professionId,
      level: 5,
      ...attrs,
      ...extra
    }
    const view = await reuseOrCreate('/api/npc-characters', 'characterName', name, '/api/npc-characters', payload)
    try { await post('/api/npc-characters/' + view.characterId + '/enable', undefined) } catch { /* 已启用 */ }
    return view.characterId
  }

  const baseAttrs = raceAttrById.get(human.raceId)
  const npcObserver = await ensureNpc(PREFIX + '观察者（站在左上角）',
    buildAttrs(baseAttrs, 5, { strength: 2, constitution: 3, spirit: 3, agility: 2, charm: 2 }))
  const npcNear = await ensureNpc(PREFIX + '近处目标（视野内，4 格）',
    buildAttrs(baseAttrs, 5, { strength: 3, constitution: 3, spirit: 2, agility: 2, charm: 2 }))
  const npcFar = await ensureNpc(PREFIX + '远处目标（视野外，8 格）',
    buildAttrs(baseAttrs, 5, { strength: 3, constitution: 3, spirit: 2, agility: 2, charm: 2 }))
  const npcAlly = await ensureNpc(PREFIX + '同伴（与观察者相邻，扩展视野）',
    buildAttrs(baseAttrs, 5, { strength: 2, constitution: 3, spirit: 3, agility: 2, charm: 2 }))

  // 玩家卡：验证「玩家阵营用玩家卡视野」
  const playerCardName = PREFIX + '玩家角色（阵营视野验证）'
  const mine = await get('/api/characters?scope=mine', PLAYER_TOKEN).catch(() => [])
  let playerCard = byName(Array.isArray(mine) ? mine : [], 'characterName', playerCardName)
  if (!playerCard) {
    playerCard = await post('/api/characters', {
      characterName: playerCardName,
      gender: 'F',
      raceId: human.raceId,
      level: 1,
      ...buildAttrs(baseAttrs, 1, { strength: 2, constitution: 3, spirit: 3, agility: 1, charm: 1 })
    }, PLAYER_TOKEN)
    stats.created++
  } else {
    stats.reused++
  }
  try { await post('/api/characters/' + playerCard.characterId + '/enable', undefined, PLAYER_TOKEN) } catch { /* 已启用 */ }

  // 背包：**必须先装背包**，否则散放武器会被 40013「未装备背包」拦下
  const packName = PREFIX + '行囊（容量 12）'
  const pack = await reuseOrCreate('/api/items?scope=mine', 'itemName', packName,
    '/api/items', {
      itemName: packName,
      itemType: 'BACKPACK',
      volume: 1,
      capacity: 12,
      itemDesc: '装长弓用。',
      stackable: 0,
      effects: []
    })

  // 长弓发给观察者（重跑幂等：已有同名物品就跳过）
  try {
    const held = ((await get('/api/characters/' + npcObserver + '/items')).items || []).map((x) => x.itemName)
    if (!held.includes(packName)) {
      const added = await post('/api/characters/' + npcObserver + '/items', { itemId: pack.itemId, quantity: 1 })
      await post('/api/characters/' + npcObserver + '/items/' + added.characterItemId + '/equip',
        { equipSlot: 'BACKPACK' })
      console.log('   行囊已装到观察者（容量 12）')
    }
    if (!held.includes(bowName)) {
      const added = await post('/api/characters/' + npcObserver + '/items', { itemId: bow.itemId, quantity: 1 })
      await post('/api/characters/' + npcObserver + '/items/' + added.characterItemId + '/equip',
        { equipSlot: 'RIGHT_HAND' })
      console.log('   长弓已装到观察者右手（攻击距离 9）')
    } else {
      console.log('   观察者已持长弓，跳过')
    }
  } catch (e) {
    stats.skipped.push('长弓发放：' + e.message.slice(0, 120))
  }

  // 技能授予**必须在加入战役之前**：NPC 加入战役时才建立镜像副本（D95），
  // 之后再授予的能力不进战役 → 战役内施放会「技能未装配」（40000）。
  try {
    await post('/api/characters/' + npcObserver + '/skills', { skillId: areaSkill.skillId })
    console.log('   范围技能已授予观察者')
  } catch (e) {
    if (!/已|40934|冲突/.test(String(e.message))) stats.skipped.push('授予技能：' + e.message.slice(0, 120))
  }

  // ---------------- 5. 战役 ----------------
  console.log('== 5/6 战役 / 成员 / 落位 ==')
  const shelfName = PREFIX + '书架'
  let shelf = byName(await get('/api/bookshelves/mine'), 'bookshelfName', shelfName)
  if (!shelf) {
    shelf = await post('/api/bookshelves', { bookshelfName: shelfName })
    stats.created++
  } else {
    stats.reused++
  }
  try {
    await post('/api/bookshelves/' + shelf.bookshelfId + '/scenarios', { scenarioId })
  } catch (e) {
    if (!/已|冲突|上架/.test(String(e.message))) stats.skipped.push('剧本上架：' + e.message.slice(0, 100))
  }

  const campaignName = PREFIX + '视野验收战役'
  let campaign = byName(await get('/api/campaigns/mine'), 'campaignName', campaignName)
  if (!campaign) {
    campaign = await post('/api/campaigns', {
      campaignName,
      scenarioId,
      summary: '验收用：左上角观察者视野 5，8 格外有目标打不到；范围技能可以扫到它。'
    })
    stats.created++
  } else {
    stats.reused++
  }
  const campaignId = campaign.campaignId

  // 玩家拉进战役
  const me = await get('/api/users/me', PLAYER_TOKEN)
  try {
    await post('/api/campaigns/' + campaignId + '/members', { userId: me.userId })
  } catch (e) {
    if (!/已|冲突|重复/.test(String(e.message))) stats.skipped.push('拉玩家：' + e.message.slice(0, 100))
  }

  // 卡进战役
  async function ensureCampaignCharacter(characterId, token) {
    const list = await get('/api/campaigns/' + campaignId + '/characters')
    const hit = (list || []).find((c) => c.characterId === characterId)
    if (hit) {
      stats.reused++
      return hit.campaignCharacterId
    }
    stats.created++
    return (await post('/api/campaigns/' + campaignId + '/characters', { characterId }, token || SHOP_TOKEN))
      .campaignCharacterId
  }
  const ccObserver = await ensureCampaignCharacter(npcObserver)
  const ccNear = await ensureCampaignCharacter(npcNear)
  const ccFar = await ensureCampaignCharacter(npcFar)
  const ccAlly = await ensureCampaignCharacter(npcAlly)
  const ccPlayer = await ensureCampaignCharacter(playerCard.characterId, PLAYER_TOKEN)

  // 落位：走「新角色落位」（不扣体力、只收首次）
  // ⚠️ 坐标不是随手写的，**每一格都要满足下面这条**：
  //   「除远处目标自己以外，没有任何一个 NPC 的视野（切比雪夫 5）覆盖到远处目标」。
  // 首版把近处目标放在 (0,4)，它到 (0,8) 距离 4 ≤ 5 —— 于是它替观察者「看见」了远处目标，
  // NPC 阵营共享视野 → 攻击直接成功，演示不出 40972。这是**造数缺陷**，不是产品缺陷。
  const spots = [
    { cc: ccObserver, rowNo: 0, colNo: 0, note: '观察者：左上角，视野 5 → 覆盖 (0,0)~(5,5)' },
    { cc: ccNear, rowNo: 5, colNo: 0, note: '近处目标：距观察者 5 格（视野内，可打）；它到远处目标 8 格 > 5，看不见远处目标' },
    { cc: ccFar, rowNo: 0, colNo: 8, note: '远处目标：距观察者 8 格（视野外，不可打）' },
    { cc: ccAlly, rowNo: 10, colNo: 10, note: '陪衬 NPC：远离双方，不参与本组视野' },
    { cc: ccPlayer, rowNo: 12, colNo: 12, note: '玩家角色：距远处目标超过 5 格' }
  ]
  for (const s of spots) {
    try {
      await post('/api/campaigns/' + campaignId + '/actions/place-character', {
        campaignCharacterId: s.cc,
        chapterNo: 1,
        rowNo: s.rowNo,
        colNo: s.colNo
      })
      console.log('   落位 ' + s.note)
    } catch (e) {
      stats.skipped.push('落位 ' + s.note + '：' + e.message.slice(0, 100))
    }
  }

  // ---------------- 6. 探索记忆：造出「薄雾」区 ----------------
  console.log('== 6/6 探索记忆（薄雾区） ==')
  // 薄雾 = 已探索但当前不可见。做法：让玩家角色先走到 (8,8) 附近读一次桌面（写入探索记忆），
  // 再把角色挪回 (10,10)——记忆留下，视野移开，中间那片就是薄雾。
  // 这里不直接写库：explore 只收「本次可见」，所以用真实的「走过去 → 读桌面」两步。
  console.log('   说明：薄雾区由「玩家角色走到过、但现在看不见」自然形成。')
  console.log('   操作路径：用 demo_player 打开战役桌面 → 把玩家角色移到 (8,8) → 刷新 → 再移回 (10,10)。')

  // ---------------- 汇总 ----------------
  const board = await get('/api/campaigns/' + campaignId + '/board')
  console.log('')
  console.log('== 造数完成 ==')
  console.log('剧本   ：' + scenarioName + '（' + scenarioId + '）')
  console.log('地图   ：' + mapName + '（' + mapId + '，20×20）')
  console.log('建筑   ：' + buildingName + ' 落在 (14,14)~(15,15)，入口 (14,14)')
  console.log('技能   ：' + areaSkillName + '（use_range 5 / effect_range 3 / 伤害 5）')
  console.log('战役   ：' + campaignName + '（' + campaignId + '）')
  console.log('当前地图上的角色：' + (board.characters || []).length + ' 个')
  console.log('新建 ' + stats.created + ' 项 / 复用 ' + stats.reused + ' 项')
  if (stats.skipped.length > 0) {
    console.log('跳过 ' + stats.skipped.length + ' 项：')
    for (const s of stats.skipped) console.log('  - ' + s)
  }
  console.log('')
  console.log('== 验收操作路径 ==')
  console.log('1. 看不见不能打：以「观察者」为当前行动者（它已装「' + bowName + '」）')
  console.log('   → 对「远处目标」(0,8) 点攻击：距离 8 ≤ 9 放行，但看不见 → 应报 40972「目标不在视野中」')
  console.log('   对照：对「近处目标」(5,0) 点攻击：距离 5 ≤ 9 且看得见 → 应成功')
  console.log('2. 范围溢出允许：对「观察者」用技能「' + areaSkillName + '」，释放点选 (0,5)（视野内）')
  console.log('   → 效果圈覆盖 (0,8) 的远处目标 → 动作应成功，且远处目标掉血')
  console.log('3. 不能走进未探索区域：把观察者移到 (0,0)，尝试移动到 (0,15)（全雾）→ 应报 40973')
  console.log('4. 建筑例外：观察者走到 (13,14) 门外 → 经入口 (14,14) 走进 (15,15) → 应成功')
}

await main().catch((e) => {
  console.error('造数失败：' + e.message)
  process.exit(1)
})
