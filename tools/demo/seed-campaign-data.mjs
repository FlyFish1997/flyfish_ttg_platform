/**
 * 验收用「战役管理完整测试数据」造数脚本（走真实 HTTP 接口，不改产品代码）。
 *
 * 前置：
 *   1. 后端已起：`.\start.ps1 -Demo -Reset -WithFrontend`（-Demo 只提供种族 / 职业 / 物品等基础定义与 admin 账号）
 *   2. 前端已起：http://127.0.0.1:5173（-WithFrontend 自带）
 *
 * 用法：
 *   node tools/demo/seed-campaign-data.mjs
 *   BASE=http://127.0.0.1:9090 node tools/demo/seed-campaign-data.mjs   # 换端口
 *
 * 幂等口径：
 *   - 账号 / 分组：已存在则登录复用，不重复建。
 *   - 剧本 / 世界观 / 书架 / 地图 / 建筑 / 角色卡 / 战役：按**名称**查找，已存在则复用。
 *   - 场次 / 出勤 / 战斗 / 行动：若该战役已存在且已有场次，**整段跳过**（要重建先 `.\start.ps1 -Reset`）。
 *
 * 产出（等价于界面上可点的数据）：
 *   - 2 个店家（同组）、3 个玩家；1 个世界观；2 个剧本（1 已发布 / 1 草稿）；1 个书架 + 跨店共享上架
 *   - 2 张地图、2 个建筑模板、1 个已摧毁落位
 *   - 5 张 NPC 卡（1 张停用）、4 张玩家卡
 *   - 6 个战役：筹备中 / 进行中·桌面 / 进行中·AI 托管 / 已完结 / 已取消 / B 店共享
 *   - 场次（计划中 / 已结束 / 已取消）、出勤四态、战役角色卡（在用 + 已停用）
 *   - 2 场战斗：1 场进行中（参战者 + 先手 + 行动流水 + 增益 + 进回合）、1 场已结束（结算经验）
 *   - AI 托管配置（开启 + 自动轮转 5 秒；AI 中心未接，不会自动产生决策）
 *   - 批次 54-B：两套「物品 / 天赋 / 技能」定义 + 12 张卡配齐（验收 10 张 + 演示 2 张）：
 *     每张卡 ≥4 件物品（含 LEFT_HAND / HEAD / BODY / LEG 四个已装备槽 + 1 个背包槽）、
 *     ≥2 个天赋、≥1 个已装配技能；末尾用只读 HTTP 重读并打印计数，不达标 → 退出码非 0。
 */
const base = (process.env.BASE ?? 'http://127.0.0.1:8080').replace(/\/$/, '')
const TAG = '验收'
const PASSWORD = 'Accept1234'
// 演示侧账号 / 卡名与后端 `DemoDataSeeder` 同源（只读常量；演示账号登录失败只记录、不中断）。
const DEMO_PASSWORD = 'Demo12345'
const DEMO_NPC_CARD_NAME = '演示·守塔人'
const DEMO_PLAYER_CARD_NAME = '演示·调查员'
// 验收口径：每张卡这 4 个槽必须占到（背包槽也装，但不计入这 4 个）。
const REQUIRED_SLOTS = ['LEFT_HAND', 'HEAD', 'BODY', 'LEG']

let stepNo = 0
function log(msg) {
  console.log(msg)
}
function step(name) {
  stepNo += 1
  log(`\n[${String(stepNo).padStart(2, '0')}] ${name}`)
}
async function call(method, path, body, token) {
  const res = await fetch(base + path, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    body: body === undefined || body === null ? undefined : JSON.stringify(body),
  })
  let json = null
  try {
    json = await res.json()
  } catch {
    /* 非 JSON */
  }
  return { status: res.status, json }
}
function must(r, label) {
  if (r.status !== 200 || r.json?.code !== 0) {
    throw new Error(`${label} 失败：HTTP ${r.status} / ${JSON.stringify(r.json)}`)
  }
  return r.json.data
}
async function login(loginName, password) {
  const r = await call('POST', '/api/auth/login', { loginName, password })
  if (r.status !== 200 || r.json?.code !== 0) {
    return null
  }
  return { token: r.json.data.token, userId: r.json.data.userId, userType: r.json.data.userType, nickname: r.json.data.nickname }
}
async function mustLogin(loginName, password, label) {
  const s = await login(loginName, password)
  if (!s) throw new Error(`${label}：登录失败（${loginName}）`)
  return s
}

// ---------- 账号 / 分组 ----------

async function ensureGroup(adminToken, groupName) {
  const list = must(await call('GET', `/api/admin/shop-groups?keyword=${encodeURIComponent(groupName)}`, null, adminToken), `查分组 ${groupName}`)
  const hit = (list ?? []).find((g) => g.groupName === groupName)
  if (hit) return hit
  return must(await call('POST', '/api/admin/shop-groups', { groupName }, adminToken), `建分组 ${groupName}`)
}

async function ensureShop(adminToken, loginName, nickname, groupId) {
  const existed = await login(loginName, PASSWORD)
  let userId = existed?.userId
  if (!userId) {
    const created = must(
      await call('POST', '/api/admin/shops', { loginName, password: PASSWORD, nickname, groupId }, adminToken),
      `建店家 ${loginName}`
    )
    userId = created.userId
  }
  const session = await mustLogin(loginName, PASSWORD, `店家 ${loginName}`)
  return { ...session, userId }
}

async function ensurePlayer(adminToken, loginName, nickname, groupId) {
  const existed = await login(loginName, PASSWORD)
  if (existed) return existed
  const r = await call('POST', '/api/auth/register', { loginName, password: PASSWORD, nickname, groupId })
  if (r.status === 400 && r.json?.code === 40001) {
    return mustLogin(loginName, PASSWORD, `玩家 ${loginName}`)
  }
  must(r, `注册玩家 ${loginName}`)
  return mustLogin(loginName, PASSWORD, `玩家 ${loginName}`)
}

async function assignGroup(adminToken, userId, groupId) {
  must(await call('POST', `/api/admin/users/${userId}/group`, { groupId }, adminToken), `把 ${userId} 分组`)
}

// ---------- 通用「按名称复用」查询 ----------

async function firstByName(fn, key, name) {
  const list = await fn()
  return (list ?? []).find((x) => x[key] === name) ?? null
}

// ---------- 内容 / 地图 / 建筑 ----------

async function ensureChapter(shopToken, scenarioId, chapterNo, chapterName, content, publish) {
  const list = must(await call('GET', `/api/scenarios/${scenarioId}/chapters`, null, shopToken), `查章节 ${chapterName}`)
  let ch = (list ?? []).find((c) => Number(c.chapterNo) === chapterNo)
  if (!ch) {
    ch = must(
      await call('POST', `/api/scenarios/${scenarioId}/chapters`, { chapterNo, chapterName, chapterContent: content }, shopToken),
      `建章节 ${chapterName}`
    )
  }
  if (publish && ch.status !== 'PUBLISHED') {
    const published = await call('POST', `/api/chapters/${ch.chapterId}/publish`, null, shopToken)
    if (published.status !== 200 || published.json?.code !== 0) {
      throw new Error(`发布章节 ${chapterName} 失败：${published.status}/${JSON.stringify(published.json)}`)
    }
    ch = published.json.data
  }
  return ch
}

async function ensureScenario(shopToken, name, summary, worldviewId) {
  const hit = await firstByName(async () => must(await call('GET', '/api/scenarios/mine', null, shopToken), '读我的剧本'), 'scenarioName', name)
  if (hit) return hit
  return must(await call('POST', '/api/scenarios', { scenarioName: name, scenarioSummary: summary, worldviewId }, shopToken), `建剧本 ${name}`)
}

async function ensureBookshelf(shopToken, name) {
  const hit = await firstByName(async () => must(await call('GET', '/api/bookshelves/mine', null, shopToken), '读书架'), 'bookshelfName', name)
  if (hit) return hit
  return must(await call('POST', '/api/bookshelves', { bookshelfName: name }, shopToken), `建书架 ${name}`)
}

async function shelve(shopToken, bookshelfId, scenarioId) {
  const r = await call('POST', `/api/bookshelves/${bookshelfId}/scenarios`, { scenarioId }, shopToken)
  if (r.status === 200 && r.json?.code === 0) return r.json.data
  // 已上架（幂等）：再读一次详情确认存在
  const detail = await call('GET', `/api/bookshelves/${bookshelfId}`, null, shopToken)
  const rows = detail.json?.data?.scenarios ?? detail.json?.data?.items ?? []
  const hit = (rows ?? []).find((x) => x.scenarioId === scenarioId)
  if (hit) return hit
  throw new Error(`上架剧本失败：${r.status}/${JSON.stringify(r.json)}`)
}

async function ensureMap(shopToken, chapterId, name, rowCount, colCount, mapType) {
  const hit = await firstByName(async () => must(await call('GET', '/api/maps/mine', null, shopToken), '读我的地图'), 'mapName', name)
  if (hit) return hit
  return must(await call('POST', '/api/maps', { chapterId, mapName: name, rowCount, colCount, mapType }, shopToken), `建地图 ${name}`)
}

async function ensureBuilding(shopToken, name, desc, cells) {
  const hit = await firstByName(async () => must(await call('GET', '/api/buildings/mine', null, shopToken), '读我的建筑'), 'buildingName', name)
  if (hit) return hit
  return must(await call('POST', '/api/buildings', { buildingName: name, buildingDesc: desc, destructible: 1, cells }, shopToken), `建建筑 ${name}`)
}

async function placements(shopToken, mapId) {
  return must(await call('GET', `/api/maps/${mapId}/buildings`, null, shopToken), `读落位 ${mapId}`)
}

async function ensurePlacement(shopToken, mapId, buildingId, row, col) {
  const list = await placements(shopToken, mapId)
  const hit = (list ?? []).find((p) => p.buildingId === buildingId && p.status !== 'REMOVED')
  if (hit) return hit
  return must(await call('POST', `/api/maps/${mapId}/buildings`, { buildingId, originRow: row, originCol: col }, shopToken), '摆建筑')
}

// ---------- 角色卡 ----------

async function raceAttrValue(shopToken, raceId) {
  const list = must(await call('GET', '/api/race-attrs', null, shopToken), '读种族数值')
  return (list ?? []).find((r) => r.raceId === raceId) ?? null
}

function attrsFor(race, add = { STRENGTH: 2, CONSTITUTION: 2, SPIRIT: 2, AGILITY: 2, CHARM: 2 }) {
  return {
    strength: (race?.strength ?? 0) + (add.STRENGTH ?? 0),
    constitution: (race?.constitution ?? 0) + (add.CONSTITUTION ?? 0),
    spirit: (race?.spirit ?? 0) + (add.SPIRIT ?? 0),
    agility: (race?.agility ?? 0) + (add.AGILITY ?? 0),
    charm: (race?.charm ?? 0) + (add.CHARM ?? 0),
  }
}

/**
 * 让验收卡的**体力上限恰好 = 10**（D79 第 4 条；批次 56 起上限公式 = `等级×2 + 有效敏捷`）。
 *
 * 验收套每张卡的常驻敏捷修正固定为 **+3**（天赋·灵巧 +1、天赋·身法 +1、被动技能·轻身 +1），
 * 所以「等级×2 + 基础敏捷 + 3 = 10」→ 按种族基础敏捷挑一组 (等级, 基础敏捷)，再把剩余的
 * 可分配点数（建卡校验要求 Σ(属性 − 种族值) = 10）摊到力量 / 体质 / 精神 / 魅力上。
 */
function tenStamina(race, residentBonus = 3) {
  const base = {
    strength: race?.strength ?? 0,
    constitution: race?.constitution ?? 0,
    spirit: race?.spirit ?? 0,
    agility: race?.agility ?? 0,
    charm: race?.charm ?? 0,
  }
  for (let level = 1; level <= 5; level += 1) {
    const agility = 10 - level * 2 - residentBonus
    const used = agility - base.agility
    if (agility < base.agility || used > 10) continue
    const rest = 10 - Math.max(0, used)
    const keys = ['strength', 'constitution', 'spirit', 'charm']
    const add = { strength: 0, constitution: 0, spirit: 0, charm: 0 }
    for (let i = 0; i < rest; i += 1) {
      add[keys[i % keys.length]] += 1
    }
    return {
      level,
      strength: base.strength + add.strength,
      constitution: base.constitution + add.constitution,
      spirit: base.spirit + add.spirit,
      agility,
      charm: base.charm + add.charm,
    }
  }
  throw new Error(`体力上限 10 与种族基础敏捷不适配：${JSON.stringify(base)}`)
}

async function ensureNpc(shopToken, name, body) {
  const hit = await firstByName(async () => must(await call('GET', '/api/npc-characters', null, shopToken), '读我的 NPC'), 'characterName', name)
  if (hit) return await activateIfDraft(hit, shopToken, `/api/npc-characters/${hit.characterId}/enable`)
  const created = must(await call('POST', '/api/npc-characters', { characterName: name, ...body }, shopToken), `建 NPC ${name}`)
  return await activateIfDraft(created, shopToken, `/api/npc-characters/${created.characterId}/enable`)
}

async function ensurePlayerCard(playerToken, name, body) {
  const hit = await firstByName(async () => must(await call('GET', '/api/characters/mine', null, playerToken), '读我的玩家卡'), 'characterName', name)
  if (hit) return await activateIfDraft(hit, playerToken, `/api/characters/${hit.characterId}/enable`)
  const created = must(await call('POST', '/api/characters', { characterName: name, ...body }, playerToken), `建玩家卡 ${name}`)
  return await activateIfDraft(created, playerToken, `/api/characters/${created.characterId}/enable`)
}

/** 新建的角色卡是 DRAFT（草稿），放进战役前必须先启用。 */
async function activateIfDraft(card, token, enablePath) {
  if (card.status !== 'DRAFT') return card
  return must(await call('POST', enablePath, null, token), `启用角色卡 ${card.characterName}`)
}

// ---------- 装备 / 物品 / 天赋 / 技能 ----------

async function ensureItemDef(shopToken, body) {
  const hit = await firstByName(async () => must(await call('GET', '/api/items?status=ENABLED', null, shopToken), '读物品定义'), 'itemName', body.itemName)
  if (hit) {
    // 已存在：整体替换一次，让新增字段（attack_range / use_range 等）落到历史定义上（幂等）。
    const updated = await call('PUT', `/api/items/${hit.itemId}`, body, shopToken)
    if (updated.status === 200 && updated.json?.code === 0) return updated.json.data
    log(`  更新物品定义 ${body.itemName}：${updated.status}/${JSON.stringify(updated.json)}（沿用旧行）`)
    return hit
  }
  return must(await call('POST', '/api/items', body, shopToken), `建物品定义 ${body.itemName}`)
}

async function ensureTalentDef(shopToken, body) {
  const hit = await firstByName(async () => must(await call('GET', '/api/talents', null, shopToken), '读天赋定义'), 'talentName', body.talentName)
  if (hit) {
    const updated = await call('PUT', `/api/talents/${hit.talentId}`, body, shopToken)
    if (updated.status === 200 && updated.json?.code === 0) return updated.json.data
    return hit
  }
  return must(await call('POST', '/api/talents', body, shopToken), `建天赋定义 ${body.talentName}`)
}

async function ensureSkillDef(shopToken, body) {
  const hit = await firstByName(async () => must(await call('GET', '/api/skills', null, shopToken), '读技能定义'), 'skillName', body.skillName)
  if (hit) {
    const updated = await call('PUT', `/api/skills/${hit.skillId}`, body, shopToken)
    if (updated.status === 200 && updated.json?.code === 0) return updated.json.data
    return hit
  }
  return must(await call('POST', '/api/skills', body, shopToken), `建技能定义 ${body.skillName}`)
}

async function characterItemRows(token, characterId) {
  const view = must(await call('GET', `/api/characters/${characterId}/items`, null, token), '读角色物品')
  return view?.items ?? []
}

/** NPC 卡：直接从物品定义加（玩家卡走仓库，见下）。 */
async function giveItemToNpc(shopToken, characterId, itemId, quantity = 1) {
  const rows = await characterItemRows(shopToken, characterId)
  if (rows.some((r) => r.itemId === itemId)) return
  const r = await call('POST', `/api/characters/${characterId}/items`, { itemId, quantity }, shopToken)
  if (!(r.status === 200 && r.json?.code === 0)) log(`  加物品 ${itemId}：${r.status}/${JSON.stringify(r.json)}`)
}

/** 玩家卡：店家发放到本人仓库 → 本人取货到卡（校验 44/45 要求走这条路）。 */
async function giveItemToPlayer(shopToken, playerToken, playerUserId, characterId, itemId, quantity = 1) {
  const rows = await characterItemRows(playerToken, characterId)
  if (rows.some((r) => r.itemId === itemId)) return
  const granted = await call('POST', `/api/warehouse/${playerUserId}/items`, { itemId, quantity }, shopToken)
  if (!(granted.status === 200 && granted.json?.code === 0)) {
    log(`  发物品到仓库 ${itemId}：${granted.status}/${JSON.stringify(granted.json)}`)
    return
  }
  const wh = must(await call('GET', '/api/warehouse', null, playerToken), '读本人仓库')
  const row = (wh?.items ?? []).find((x) => x.itemId === itemId && (x.status ?? 'HELD') !== 'REMOVED')
  if (!row) {
    log(`  仓库里找不到 ${itemId}，跳过取货`)
    return
  }
  const moved = await call('POST', `/api/warehouse/items/${row.warehouseItemId}/to-character`, { characterId, quantity }, playerToken)
  if (!(moved.status === 200 && moved.json?.code === 0)) log(`  取货到卡 ${itemId}：${moved.status}/${JSON.stringify(moved.json)}`)
}

async function equipOnChar(token, characterId, itemId, slot) {
  const rows = await characterItemRows(token, characterId)
  const row = rows.find((r) => r.itemId === itemId)
  if (!row) {
    log(`  装备失败：卡上找不到物品 ${itemId}`)
    return
  }
  if (row.equipSlot === slot) return
  const r = await call('POST', `/api/characters/${characterId}/items/${row.characterItemId}/equip`, { equipSlot: slot }, token)
  if (!(r.status === 200 && r.json?.code === 0)) log(`  装备 ${itemId} → ${slot}：${r.status}/${JSON.stringify(r.json)}`)
}

async function grantTalentToChar(token, characterId, talentId) {
  const r = await call('POST', `/api/characters/${characterId}/talents`, { talentId }, token)
  if (!(r.status === 200 && r.json?.code === 0) && r.json?.code !== 40934) {
    log(`  授予天赋：${r.status}/${JSON.stringify(r.json)}`)
  }
}

async function grantAndEquipSkill(token, characterId, skillId) {
  const granted = await call('POST', `/api/characters/${characterId}/skills`, { skillId }, token)
  if (!(granted.status === 200 && granted.json?.code === 0) && granted.json?.code !== 40934) {
    log(`  授予技能：${granted.status}/${JSON.stringify(granted.json)}`)
    return
  }
  const view = must(await call('GET', `/api/characters/${characterId}/abilities`, null, token), '读角色能力')
  const row = (view?.skills ?? []).find((s) => s.skillId === skillId)
  if (!row) {
    log(`  技能清单里找不到 ${skillId}`)
    return
  }
  if (row.status === 'EQUIPPED') return
  const r = await call('POST', `/api/characters/${characterId}/skills/${row.characterSkillId}/equip`, null, token)
  if (!(r.status === 200 && r.json?.code === 0)) log(`  装配技能：${r.status}/${JSON.stringify(r.json)}`)
}

/**
 * 给一张卡配齐「装备 + 背包里的消耗品 + 天赋 + 技能」。
 * 顺序有讲究：背包必须先装上，散放物品才过得了「背包前置」校验（应用层校验第 10 条）。
 */
async function dressUp(cfg) {
  const { characterId, kind, token, shopToken, playerToken, playerUserId, kit } = cfg
  const give = kind === 'NPC' ? (itemId, qty) => giveItemToNpc(shopToken, characterId, itemId, qty)
    : (itemId, qty) => giveItemToPlayer(shopToken, playerToken, playerUserId, characterId, itemId, qty)
  await give(kit.backpack.itemId, 1)
  await equipOnChar(token, characterId, kit.backpack.itemId, 'BACKPACK')
  await give(kit.weapon.itemId, 1)
  await equipOnChar(token, characterId, kit.weapon.itemId, 'LEFT_HAND')
  await give(kit.body.itemId, 1)
  await equipOnChar(token, characterId, kit.body.itemId, 'BODY')
  await give(kit.head.itemId, 1)
  await equipOnChar(token, characterId, kit.head.itemId, 'HEAD')
  await give(kit.leg.itemId, 1)
  await equipOnChar(token, characterId, kit.leg.itemId, 'LEG')
  await give(kit.potion.itemId, 2)
  await grantTalentToChar(token, characterId, kit.talent1.talentId)
  await grantTalentToChar(token, characterId, kit.talent2.talentId)
  await grantAndEquipSkill(token, characterId, kit.skillActive.skillId)
  await grantAndEquipSkill(token, characterId, kit.skillPassive.skillId)
}

/**
 * 建 / 复用一整套「物品 6 + 天赋 2 + 技能 2」定义（按名字幂等）。
 *
 * 传入的 `namePrefix` 决定这一套的名字（验收侧 `验收·`、演示侧 `演示·`）。
 * 权限口径（与后端控制器一致，别混用）：
 *   - **物品**：店家可建（`POST /api/items` 是 `SHOP_OR_ADMIN`，§53.3 创建者 = 调用者），
 *     所以验收套由店 A 建、演示套由 demo_shop 建；
 *   - **天赋 / 技能**：维护端点 `@PreAuthorize("hasRole('ADMIN')")`，店家调用 → `40300`，
 *     因此这两类定义统一用管理员令牌建（admin）。
 *
 * 演示侧的四件物品（铁剑 / 皮甲 / 行囊 / 治疗药水）后端 `DemoDataSeeder` 早就建过，
 * `ensureItemDef` 按名命中直接复用，只补「皮盔 / 护腿 / 天赋 / 技能」这些缺的。
 */
async function ensureKitDefinitions(shopToken, namePrefix, adminToken) {
  // 物品：铁剑（WEAPON 单手 + 武器伤害）/ 皮甲·皮盔·护腿（ARMOR 三部位）/ 行囊（BACKPACK）/ 治疗药水（CONSUMABLE）
  const weapon = await ensureItemDef(shopToken, {
    itemName: `${namePrefix}铁剑`,
    itemType: 'WEAPON',
    armorPart: null,
    volume: 2,
    capacity: null,
    healAmount: 0,
    weaponDamage: 3,
    handHoldMode: 'ONE_HAND',
    firstStrike: 0,
    attackRange: 2,
    useRange: 1,
    itemDesc: `${namePrefix}铁剑：单手武器。`,
    effectDesc: '武器伤害 +3',
    stackable: 0,
    effects: [],
    isCurrency: 0,
  })
  const body = await ensureItemDef(shopToken, {
    itemName: `${namePrefix}皮甲`,
    itemType: 'ARMOR',
    armorPart: 'BODY',
    volume: 2,
    capacity: null,
    healAmount: 0,
    weaponDamage: 0,
    handHoldMode: null,
    firstStrike: 0,
    attackRange: null,
    useRange: 1,
    itemDesc: `${namePrefix}皮甲：上身防具。`,
    effectDesc: null,
    stackable: 0,
    effects: [],
    isCurrency: 0,
  })
  const head = await ensureItemDef(shopToken, {
    itemName: `${namePrefix}皮盔`,
    itemType: 'ARMOR',
    armorPart: 'HEAD',
    volume: 1,
    capacity: null,
    healAmount: 0,
    weaponDamage: 0,
    handHoldMode: null,
    firstStrike: 0,
    attackRange: null,
    useRange: 1,
    itemDesc: `${namePrefix}皮盔：头部防具。`,
    effectDesc: null,
    stackable: 0,
    effects: [],
    isCurrency: 0,
  })
  const leg = await ensureItemDef(shopToken, {
    itemName: `${namePrefix}护腿`,
    itemType: 'ARMOR',
    armorPart: 'LEG',
    volume: 1,
    capacity: null,
    healAmount: 0,
    weaponDamage: 0,
    handHoldMode: null,
    firstStrike: 0,
    attackRange: null,
    useRange: 1,
    itemDesc: `${namePrefix}护腿：下身防具。`,
    effectDesc: null,
    stackable: 0,
    effects: [],
    isCurrency: 0,
  })
  const backpack = await ensureItemDef(shopToken, {
    itemName: `${namePrefix}行囊`,
    itemType: 'BACKPACK',
    armorPart: null,
    volume: 1,
    capacity: 20,
    healAmount: 0,
    weaponDamage: 0,
    handHoldMode: null,
    firstStrike: 0,
    attackRange: null,
    useRange: 1,
    itemDesc: `${namePrefix}行囊：背包容量 20。`,
    effectDesc: '背包容量 20',
    stackable: 0,
    effects: [],
    isCurrency: 0,
  })
  const potion = await ensureItemDef(shopToken, {
    itemName: `${namePrefix}治疗药水`,
    itemType: 'CONSUMABLE',
    armorPart: null,
    volume: 1,
    capacity: null,
    healAmount: 5,
    weaponDamage: 0,
    handHoldMode: null,
    firstStrike: 0,
    attackRange: null,
    useRange: 1,
    itemDesc: `${namePrefix}治疗药水：恢复 5 点生命。`,
    effectDesc: '恢复 5 点生命',
    stackable: 1,
    effects: [],
    isCurrency: 0,
  })

  // 天赋：GENERAL，各一条 AGILITY +1（本批只存不算）。天赋维护是管理员专属 → 用 adminToken。
  const talent1 = await ensureTalentDef(adminToken, {
    talentName: `${namePrefix}天赋·灵巧`,
    talentDesc: `${namePrefix}天赋：身手更利落。`,
    talentType: 'GENERAL',
    talentLevel: 1,
    effectDesc: '敏捷 +1',
    effects: [{ attrCode: 'AGILITY', numValue: 1 }],
    firstStrike: 0,
  })
  const talent2 = await ensureTalentDef(adminToken, {
    talentName: `${namePrefix}天赋·身法`,
    talentDesc: `${namePrefix}天赋：步法更稳。`,
    talentType: 'GENERAL',
    talentLevel: 1,
    effectDesc: '敏捷 +1',
    effects: [{ attrCode: 'AGILITY', numValue: 1 }],
    firstStrike: 0,
  })

  // 技能：ACTIVE（增益 2 回合 + 体质 +2）/ PASSIVE（敏捷 +1）。技能维护同样是管理员专属。
  const skillActive = await ensureSkillDef(adminToken, {
    skillName: `${namePrefix}技能·铁壁`,
    skillDesc: `${namePrefix}技能：运劲护体。`,
    skillType: 'ACTIVE',
    skillLevel: 1,
    effectDesc: '体质 +2，持续 2 回合',
    costPointType: null,
    costAmount: 0,
    buffDurationRounds: 2,
    firstStrike: 0,
    useRange: 3,
    effects: [{ attrCode: 'CONSTITUTION', numValue: 2 }],
  })
  const skillPassive = await ensureSkillDef(adminToken, {
    skillName: `${namePrefix}技能·轻身`,
    skillDesc: `${namePrefix}技能：习惯成自然。`,
    skillType: 'PASSIVE',
    skillLevel: 1,
    effectDesc: '敏捷 +1',
    costPointType: null,
    costAmount: 0,
    buffDurationRounds: 0,
    firstStrike: 0,
    useRange: 1,
    effects: [{ attrCode: 'AGILITY', numValue: 1 }],
  })

  return { weapon, body, head, leg, backpack, potion, talent1, talent2, skillActive, skillPassive }
}

/** 只读读回一张卡的物品 / 天赋 / 技能计数（末尾核对用，不写库）。 */
async function readCardCounts(token, characterId) {
  const itemsView = must(await call('GET', `/api/characters/${characterId}/items`, null, token), '读角色物品')
  const abilityView = must(await call('GET', `/api/characters/${characterId}/abilities`, null, token), '读角色能力')
  const items = itemsView?.items ?? []
  const talents = abilityView?.talents ?? []
  const skills = abilityView?.skills ?? []
  return {
    items,
    slots: items.map((i) => i.equipSlot).filter(Boolean),
    talents,
    skills,
    equippedSkills: skills.filter((s) => s.status === 'EQUIPPED'),
  }
}

/** 末尾核对用的定宽计数表（列：卡名 / 物品 / 已装备槽 / 天赋 / 装配技能 / 判定）。 */
function countTable(rows) {
  const header = ['卡名', '物品', '已装备槽', '天赋', '技能(装配/总)', '判定']
  const body = rows.map((r) => [
    r.characterName,
    String(r.itemCount),
    r.slots.length > 0 ? r.slots.join(',') : '(无)',
    String(r.talentCount),
    `${r.equippedSkillCount}/${r.skillCount}`,
    r.ok ? 'PASS' : 'FAIL',
  ])
  const widths = header.map((h, i) => Math.max(h.length, ...body.map((row) => row[i].length)))
  const line = (cells) => cells.map((cell, i) => cell.padEnd(widths[i])).join(' | ')
  log(line(header))
  log(widths.map((w) => '-'.repeat(w)).join('-+-'))
  for (const row of body) log(line(row))
}

// ---------- 战役 / 成员 / 场次 / 出勤 ----------

async function findCampaign(shopToken, name) {
  const mine = must(await call('GET', '/api/campaigns/mine', null, shopToken), '读我的战役')
  const a = (mine ?? []).find((c) => c.campaignName === name)
  if (a) return a
  const hist = must(await call('GET', '/api/campaigns/history', null, shopToken), '读历史战役')
  return (hist ?? []).find((c) => c.campaignName === name) ?? null
}

async function ensureCampaign(shopToken, name, scenarioId, extra = {}) {
  const hit = await findCampaign(shopToken, name)
  if (hit) return hit
  return must(await call('POST', '/api/campaigns', { campaignName: name, scenarioId, ...extra }, shopToken), `建战役 ${name}`)
}

async function ensureMember(shopToken, campaignId, userId, nickname) {
  const list = must(await call('GET', `/api/campaigns/${campaignId}/members`, null, shopToken), '读战役成员')
  const hit = (list ?? []).find((m) => m.userId === userId && m.status !== 'REMOVED')
  if (hit) return hit
  return must(await call('POST', `/api/campaigns/${campaignId}/members`, { userId }, shopToken), `拉人 ${nickname ?? userId}`)
}

async function sessionCount(shopToken, campaignId) {
  const list = must(await call('GET', `/api/campaigns/${campaignId}/sessions`, null, shopToken), '读场次')
  return list ?? []
}

async function createSession(shopToken, campaignId, plannedStartAt, plannedEndAt) {
  return must(
    await call('POST', `/api/campaigns/${campaignId}/sessions`, { plannedStartAt: plannedStartAt ?? null, plannedEndAt: plannedEndAt ?? null }, shopToken),
    '排场次'
  )
}
async function startSession(shopToken, sessionId) {
  return must(await call('POST', `/api/sessions/${sessionId}/start`, null, shopToken), '开始场次')
}
async function finishSession(shopToken, sessionId, progressChapterId, summary) {
  return must(await call('POST', `/api/sessions/${sessionId}/finish`, { progressChapterId, summary }, shopToken), '结束场次')
}
async function cancelSession(shopToken, sessionId) {
  return must(await call('POST', `/api/sessions/${sessionId}/cancel`, null, shopToken), '取消场次')
}
async function saveAttendance(shopToken, sessionId, records) {
  return must(await call('PUT', `/api/sessions/${sessionId}/attendance`, { records }, shopToken), '记出勤')
}

// ---------- 战役角色卡 / 战斗 ----------

async function ensureCampaignCharacter(shopToken, campaignId, characterId) {
  const list = must(await call('GET', `/api/campaigns/${campaignId}/characters`, null, shopToken), '读战役角色卡')
  const hit = (list ?? []).find((c) => c.characterId === characterId)
  if (hit) return hit
  return must(await call('POST', `/api/campaigns/${campaignId}/characters`, { characterId }, shopToken), '把卡放进战役')
}

async function campaignCharacters(shopToken, campaignId) {
  return must(await call('GET', `/api/campaigns/${campaignId}/characters`, null, shopToken), '读战役角色卡')
}

async function memberRow(shopToken, campaignId, userId) {
  const list = must(await call('GET', `/api/campaigns/${campaignId}/members`, null, shopToken), '读战役成员')
  return (list ?? []).find((m) => m.userId === userId) ?? null
}

async function actionsOf(shopToken, campaignId) {
  return must(await call('GET', `/api/campaigns/${campaignId}/actions`, null, shopToken), '读行动流水')
}

async function buffsOf(shopToken, battleId) {
  return must(await call('GET', `/api/battles/${battleId}/buffs`, null, shopToken), '读战斗增益')
}

/** 放置角色到地图格子（幂等：已有同一格位置就跳过；失败只记录、不中断造数）。 */
async function placePosition(token, characterId, mapId, rowNo, colNo) {
  const r = await call('PUT', `/api/characters/${characterId}/position`, { mapId, rowNo, colNo }, token)
  if (r.status === 200 && r.json?.code === 0) return r.json.data
  log(`  角色 ${characterId} 放置 (${rowNo},${colNo})：${r.status}/${JSON.stringify(r.json)}`)
  return null
}

async function ensureBattle(shopToken, campaignId, mapId) {
  const list = must(await call('GET', `/api/campaigns/${campaignId}/battles`, null, shopToken), '读战役战斗')
  const hit = (list ?? [])[0]
  if (hit) return hit
  return must(await call('POST', `/api/campaigns/${campaignId}/battles`, { mapId }, shopToken), '建战斗')
}

async function ensureParticipant(shopToken, battleId, campaignCharacterId) {
  const detail = must(await call('GET', `/api/battles/${battleId}`, null, shopToken), '读战斗详情')
  const hit = (detail?.participants ?? []).find((p) => p.campaignCharacterId === campaignCharacterId)
  if (hit) return hit
  return must(await call('POST', `/api/battles/${battleId}/participants`, { campaignCharacterId }, shopToken), '加参战者')
}

async function board(shopToken, campaignId) {
  return must(await call('GET', `/api/campaigns/${campaignId}/board`, null, shopToken), '读战役桌面')
}

async function currentActor(shopToken, campaignId) {
  const b = await board(shopToken, campaignId)
  return b?.currentActorCampaignCharacterId ?? null
}

async function act(shopToken, campaignId, body) {
  return must(await call('POST', `/api/campaigns/${campaignId}/actions`, body, shopToken), `战役动作 ${body.actionType}`)
}

// ================= 主流程 =================

const summary = { accounts: {}, ids: {}, counts: {} }

step('登录管理员 / 建分组 / 建账号')
const admin = await mustLogin('admin', 'Admin12345', '管理员')
log(`admin = ${admin.userId}`)

const group = await ensureGroup(admin.token, `${TAG}·第一组`)
log(`分组 = ${group.groupId} ${group.groupName}`)

const shopA = await ensureShop(admin.token, 'accept_shop_a', `${TAG}·青石镇店家`, group.groupId)
const shopB = await ensureShop(admin.token, 'accept_shop_b', `${TAG}·白帆港店家`, group.groupId)
const p1 = await ensurePlayer(admin.token, 'accept_p1', `${TAG}玩家一`, group.groupId)
const p2 = await ensurePlayer(admin.token, 'accept_p2', `${TAG}玩家二`, group.groupId)
const p3 = await ensurePlayer(admin.token, 'accept_p3', `${TAG}玩家三`, group.groupId)
for (const u of [shopA, shopB, p1, p2, p3]) {
  await assignGroup(admin.token, u.userId, group.groupId)
}
summary.accounts = {
  '店家 A（青石镇）': { loginName: 'accept_shop_a', password: PASSWORD, nickname: `${TAG}·青石镇店家` },
  '店家 B（白帆港）': { loginName: 'accept_shop_b', password: PASSWORD, nickname: `${TAG}·白帆港店家` },
  '玩家一': { loginName: 'accept_p1', password: PASSWORD },
  '玩家二': { loginName: 'accept_p2', password: PASSWORD },
  '玩家三': { loginName: 'accept_p3', password: PASSWORD },
  '管理员': { loginName: 'admin', password: 'Admin12345' },
}
log(`shopA=${shopA.userId} shopB=${shopB.userId}`)
log(`p1=${p1.userId} p2=${p2.userId} p3=${p3.userId}`)

step('基础定义：世界观 / 剧本 / 章节 / 上架 / 跨店共享')
const wvHit = await firstByName(async () => must(await call('GET', '/api/worldviews', null, shopA.token), '读世界观'), 'worldviewTitle', `${TAG}·灰潮纪元`)
const worldview = wvHit ?? must(
  await call('POST', '/api/worldviews', { worldviewTitle: `${TAG}·灰潮纪元`, worldviewContent: '海雾终年不散，灯塔与钟楼是仅存的坐标。' }, shopA.token),
  '建世界观'
)
log(`世界观 = ${worldview.worldviewId} ${worldview.worldviewTitle}`)

const scenario1 = await ensureScenario(shopA.token, `${TAG}·青石镇秘闻`, '验收数据集：三章已发布的完整剧本（含世界观快照）', worldview.worldviewId)
const ch1 = await ensureChapter(shopA.token, scenario1.scenarioId, 1, '第一章·雾中来客', '钟楼下的脚印通向旧码头。', true)
const ch2 = await ensureChapter(shopA.token, scenario1.scenarioId, 2, '第二章·灯塔失火', '灯塔熄了，海面传来钟声。', true)
const ch3 = await ensureChapter(shopA.token, scenario1.scenarioId, 3, '第三章·灰潮之底', '真相沉在退潮后的石阶下。', true)
if (scenario1.status !== 'PUBLISHED') {
  must(await call('POST', `/api/scenarios/${scenario1.scenarioId}/publish`, null, shopA.token), '发布剧本')
  log('剧本已发布（首次发布会写世界观快照）')
}

const scenarioDraft = await ensureScenario(shopA.token, `${TAG}·草稿剧本`, '验收数据集：未发布的草稿（1 章）', null)
if (scenarioDraft.status === 'DRAFT') {
  await ensureChapter(shopA.token, scenarioDraft.scenarioId, 1, '序章·未定稿', '草稿正文。', false)
}

const shelfA = await ensureBookshelf(shopA.token, `${TAG}·招牌书柜`)
await shelve(shopA.token, shelfA.bookshelfId, scenario1.scenarioId)
log(`店 A 书架 = ${shelfA.bookshelfId}（已上架「${scenario1.scenarioName}」）`)

const shareList = must(await call('GET', `/api/scenarios/${scenario1.scenarioId}/shares`, null, shopA.token), '读剧本分享')
if (!(shareList ?? []).some((s) => s.toUserId === shopB.userId && s.status === 'ACTIVE')) {
  must(await call('POST', `/api/scenarios/${scenario1.scenarioId}/shares`, { toUserId: shopB.userId }, shopA.token), '分享剧本给店 B')
}
const shelfB = await ensureBookshelf(shopB.token, `${TAG}·B店书柜`)
await shelve(shopB.token, shelfB.bookshelfId, scenario1.scenarioId)
log(`店 B 书架 = ${shelfB.bookshelfId}（共享剧本已上架）`)

step('地图 / 建筑 / 落位')
const map1 = await ensureMap(shopA.token, ch1.chapterId, `${TAG}·青石镇主街`, 14, 10, 'INDOOR')
const wallCells = []
for (let r = 0; r < 14; r += 1) wallCells.push({ rowNo: r, colNo: 0, cellType: 'OBSTACLE', passable: 0 })
for (let c = 0; c < 10; c += 1) wallCells.push({ rowNo: 13, colNo: c, cellType: 'OBSTACLE', passable: 0 })
wallCells.push({ rowNo: 4, colNo: 4, cellType: 'OBSTACLE', passable: 0, effectDesc: '倒塌的货箱' })
await call('PUT', `/api/maps/${map1.mapId}/cells`, { cells: wallCells }, shopA.token)
const map2 = await ensureMap(shopA.token, ch2.chapterId, `${TAG}·灯塔后巷`, 10, 8, 'OUTDOOR')
log(`地图 = ${map1.mapId} ${map1.mapName} / ${map2.mapId} ${map2.mapName}`)

const towerCells = [
  { rowNo: 0, colNo: 0, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 0, colNo: 1, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 0, colNo: 2, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 1, colNo: 0, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 1, colNo: 1, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 1, colNo: 2, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 2, colNo: 0, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 2, colNo: 1, cellType: 'GRASS', passable: 1, moveCost: 1, isEntrance: 1 },
  { rowNo: 2, colNo: 2, cellType: 'GRASS', passable: 1, moveCost: 1 },
]
const buildingTower = await ensureBuilding(shopA.token, `${TAG}·钟楼`, '3×3，底边中部为出入口', towerCells)
const buildingHut = await ensureBuilding(shopA.token, `${TAG}·渔屋`, '2×2，左上角为出入口', [
  { rowNo: 0, colNo: 0, cellType: 'GRASS', passable: 1, moveCost: 1, isEntrance: 1 },
  { rowNo: 0, colNo: 1, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 1, colNo: 0, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 1, colNo: 1, cellType: 'GRASS', passable: 1, moveCost: 1 },
])
const placedTower = await ensurePlacement(shopA.token, map1.mapId, buildingTower.buildingId, 2, 3)
const placedHut = await ensurePlacement(shopA.token, map2.mapId, buildingHut.buildingId, 3, 2)
if (placedHut.status !== 'DESTROYED') {
  await call('POST', `/api/maps/${map2.mapId}/buildings/${placedHut.mapBuildingId}/destroy`, null, shopA.token)
  log('后巷渔屋已置为「已摧毁」（演示 DESTROYED 落位）')
}
log(`落位 = 主街钟楼 ${placedTower.mapBuildingId} / 后巷渔屋 ${placedHut.mapBuildingId}`)

step('角色卡：NPC 5 张 + 玩家卡 4 张')
const races = must(await call('GET', '/api/races', null, shopA.token), '读种族')
const professions = must(await call('GET', '/api/professions', null, shopA.token), '读职业')
const raceHuman = races.find((r) => r.raceName === '人类') ?? races[0]
const raceDwarf = races.find((r) => r.raceName === '矮人') ?? races[0]
const raceElf = races.find((r) => r.raceName === '精灵') ?? races[0]
const profWarrior = professions.find((p) => p.professionName === '战士') ?? professions[0]
const profRogue = professions.find((p) => p.professionName === '盗贼') ?? professions[0]
const profMage = professions.find((p) => p.professionName === '法师') ?? professions[0]
const tHuman = tenStamina(await raceAttrValue(shopA.token, raceHuman.raceId))
const tDwarf = tenStamina(await raceAttrValue(shopA.token, raceDwarf.raceId))
const tElf = tenStamina(await raceAttrValue(shopA.token, raceElf.raceId))

const npcGuard = await ensureNpc(shopA.token, `${TAG}·守门人`, { gender: 'MALE', raceId: raceHuman.raceId, professionId: profWarrior.professionId, background: '守着钟楼三十年。', ...tHuman })
const npcVeteran = await ensureNpc(shopA.token, `${TAG}·老兵`, { gender: 'MALE', raceId: raceDwarf.raceId, professionId: profWarrior.professionId, background: '退役的守备队队长。', ...tDwarf })
const npcMerchant = await ensureNpc(shopA.token, `${TAG}·商人`, { gender: 'FEMALE', raceId: raceHuman.raceId, professionId: profRogue.professionId, background: '什么都卖，也什么都问。', ...tHuman })
const npcSpy = await ensureNpc(shopA.token, `${TAG}·密探`, { gender: 'FEMALE', raceId: raceElf.raceId, professionId: profMage.professionId, background: '情报贩子（演示停用态）。', ...tElf })
const npcNight = await ensureNpc(shopA.token, `${TAG}·AI守夜人`, { gender: 'MALE', raceId: raceHuman.raceId, professionId: profWarrior.professionId, background: '由 AI 托管人格驱动的 NPC。', ...tHuman })
if (npcSpy.status !== 'DISABLED') {
  await call('POST', `/api/npc-characters/${npcSpy.characterId}/disable`, null, shopA.token)
  log('密探已置为「已停用」（演示停用 NPC）')
}

const p1a = await ensurePlayerCard(p1.token, `${TAG}·游侠·甲`, { gender: 'MALE', raceId: raceHuman.raceId, professionId: profRogue.professionId, ...tHuman })
const p1b = await ensurePlayerCard(p1.token, `${TAG}·游侠·乙`, { gender: 'FEMALE', raceId: raceElf.raceId, professionId: profMage.professionId, ...tElf })
const p2a = await ensurePlayerCard(p2.token, `${TAG}·法师·丙`, { gender: 'MALE', raceId: raceHuman.raceId, professionId: profMage.professionId, ...tHuman })
const p2b = await ensurePlayerCard(p2.token, `${TAG}·法师·戊`, { gender: 'FEMALE', raceId: raceElf.raceId, professionId: profMage.professionId, ...tElf })
const p3a = await ensurePlayerCard(p3.token, `${TAG}·盗贼·丁`, { gender: 'FEMALE', raceId: raceDwarf.raceId, professionId: profRogue.professionId, ...tDwarf })
const p1c = await ensurePlayerCard(p1.token, `${TAG}·游侠·己`, { gender: 'MALE', raceId: raceDwarf.raceId, professionId: profWarrior.professionId, ...tDwarf })
summary.ids.characters = {
  npc: { 守门人: npcGuard.characterId, 老兵: npcVeteran.characterId, 商人: npcMerchant.characterId, 密探: npcSpy.characterId, AI守夜人: npcNight.characterId },
  player: { '游侠·甲': p1a.characterId, '游侠·乙': p1b.characterId, '法师·丙': p2a.characterId, '法师·戊': p2b.characterId, '盗贼·丁': p3a.characterId, '游侠·己': p1c.characterId },
}
log(`NPC = ${[npcGuard, npcVeteran, npcMerchant, npcSpy, npcNight].map((n) => n.characterName).join(' / ')}`)
log(`玩家卡 = ${[p1a, p1b, p2a, p2b, p3a, p1c].map((n) => n.characterName).join(' / ')}`)

step('装备 / 物品 / 天赋 / 技能：验收 10 张卡 + 演示 2 张卡')
// ---------- 验收侧：定义（店 A 建）+ 配齐 10 张在用卡 ----------
const acceptKit = await ensureKitDefinitions(shopA.token, `${TAG}·`, admin.token)
log('验收定义：物品 6 件（铁剑 / 皮甲 / 皮盔 / 护腿 / 行囊 / 治疗药水）+ 天赋 2 个 + 技能 2 个（按名复用；物品店 A 建、天赋/技能管理员建）')

const acceptCards = [
  { characterName: npcGuard.characterName, characterId: npcGuard.characterId, kind: 'NPC', token: shopA.token },
  { characterName: npcVeteran.characterName, characterId: npcVeteran.characterId, kind: 'NPC', token: shopA.token },
  { characterName: npcMerchant.characterName, characterId: npcMerchant.characterId, kind: 'NPC', token: shopA.token },
  { characterName: npcNight.characterName, characterId: npcNight.characterId, kind: 'NPC', token: shopA.token },
  { characterName: p1a.characterName, characterId: p1a.characterId, kind: 'PLAYER', token: p1.token, playerToken: p1.token, playerUserId: p1.userId },
  { characterName: p1b.characterName, characterId: p1b.characterId, kind: 'PLAYER', token: p1.token, playerToken: p1.token, playerUserId: p1.userId },
  { characterName: p1c.characterName, characterId: p1c.characterId, kind: 'PLAYER', token: p1.token, playerToken: p1.token, playerUserId: p1.userId },
  { characterName: p2a.characterName, characterId: p2a.characterId, kind: 'PLAYER', token: p2.token, playerToken: p2.token, playerUserId: p2.userId },
  { characterName: p2b.characterName, characterId: p2b.characterId, kind: 'PLAYER', token: p2.token, playerToken: p2.token, playerUserId: p2.userId },
  { characterName: p3a.characterName, characterId: p3a.characterId, kind: 'PLAYER', token: p3.token, playerToken: p3.token, playerUserId: p3.userId },
]
for (const card of acceptCards) {
  await dressUp({
    characterId: card.characterId,
    kind: card.kind,
    token: card.token,
    shopToken: shopA.token,
    playerToken: card.playerToken,
    playerUserId: card.playerUserId,
    kit: acceptKit,
  })
}
log(`验收卡已配齐：${acceptCards.length} 张（4 NPC + 6 玩家卡；密探已停用 → 跳过）`)

// ---------- 演示侧：demo_shop / demo_player（登录失败只记录、不中断） ----------
let demoShop = null
let demoPlayer = null
let demoNpcCard = null
let demoPlayerCard = null
demoShop = await login('demo_shop', DEMO_PASSWORD)
demoPlayer = await login('demo_player', DEMO_PASSWORD)
if (!demoShop || !demoPlayer) {
  log(`演示账号登录失败（demo_shop=${demoShop ? 'OK' : 'FAIL'} / demo_player=${demoPlayer ? 'OK' : 'FAIL'}），跳过演示卡造数（不中断）`)
} else {
  demoNpcCard = await firstByName(
    async () => must(await call('GET', '/api/npc-characters', null, demoShop.token), '读演示 NPC 卡'),
    'characterName',
    DEMO_NPC_CARD_NAME
  )
  demoPlayerCard = await firstByName(
    async () => must(await call('GET', '/api/characters/mine', null, demoPlayer.token), '读演示玩家卡'),
    'characterName',
    DEMO_PLAYER_CARD_NAME
  )
  if (!demoNpcCard || !demoPlayerCard) {
    log(`演示卡缺失（${DEMO_NPC_CARD_NAME}=${demoNpcCard ? 'OK' : '缺'} / ${DEMO_PLAYER_CARD_NAME}=${demoPlayerCard ? 'OK' : '缺'}），跳过演示卡造数`)
  } else {
    const demoKit = await ensureKitDefinitions(demoShop.token, '演示·', admin.token)
    await dressUp({ characterId: demoNpcCard.characterId, kind: 'NPC', token: demoShop.token, shopToken: demoShop.token, kit: demoKit })
    await dressUp({
      characterId: demoPlayerCard.characterId,
      kind: 'PLAYER',
      token: demoPlayer.token,
      shopToken: demoShop.token,
      playerToken: demoPlayer.token,
      playerUserId: demoPlayer.userId,
      kit: demoKit,
    })
    log(`演示卡已配齐：${DEMO_NPC_CARD_NAME}（NPC）+ ${DEMO_PLAYER_CARD_NAME}（玩家卡）`)
  }
}

step('战役一：筹备中（拉人 / 退团 / 计划场次 / 角色卡）')
const c1 = await ensureCampaign(shopA.token, `${TAG}·筹备中战役`, scenario1.scenarioId, {
  summary: '验收数据集：筹备中状态（成员、计划场次、角色卡都已就位）',
  playerLimit: 4,
  startDate: '2026-11-05',
  endDate: '2026-12-20',
})
await ensureMember(shopA.token, c1.campaignId, p1.userId, '玩家一')
await ensureMember(shopA.token, c1.campaignId, p2.userId, '玩家二')
const p3row = await memberRow(shopA.token, c1.campaignId, p3.userId)
if (!p3row) {
  await ensureMember(shopA.token, c1.campaignId, p3.userId, '玩家三')
}
const p3row2 = await memberRow(shopA.token, c1.campaignId, p3.userId)
if (p3row2 && p3row2.status !== 'REMOVED') {
  await call('POST', `/api/campaigns/${c1.campaignId}/members/${p3row2.memberId}/remove`, null, shopA.token)
  log('玩家三已演示「移出战役」（记录保留、状态已退团）')
}
if ((await sessionCount(shopA.token, c1.campaignId)).length === 0) {
  await createSession(shopA.token, c1.campaignId, '2026-11-08T19:00:00', '2026-11-08T22:00:00')
  log('筹备中战役：已排 1 场「计划中」场次')
}
await ensureCampaignCharacter(shopA.token, c1.campaignId, npcVeteran.characterId)
await ensureCampaignCharacter(p1.token, c1.campaignId, p1a.characterId)
log('筹备中战役：角色卡 = 老兵（NPC）+ 游侠·甲（玩家一）')
summary.ids.campaigns = { 筹备中: c1.campaignId }

step('战役二：进行中·桌面（场次 / 出勤四态 / 战斗 / 行动 / 增益 / 回合）')
const c2 = await ensureCampaign(shopA.token, `${TAG}·进行中·桌面战役`, scenario1.scenarioId, {
  summary: '验收数据集：桌面主战场（进行中场次 + 出勤 + 进行中战斗）',
  playerLimit: 5,
  startDate: '2026-10-20',
})
const c2Sessions = await sessionCount(shopA.token, c2.campaignId)
if (c2Sessions.length === 0) {
  await ensureMember(shopA.token, c2.campaignId, p1.userId, '玩家一')
  await ensureMember(shopA.token, c2.campaignId, p2.userId, '玩家二')
  await ensureMember(shopA.token, c2.campaignId, p3.userId, '玩家三')
  const s1 = await createSession(shopA.token, c2.campaignId, '2026-10-22T19:00:00', '2026-10-22T22:00:00')
  await startSession(shopA.token, s1.sessionId)
  await finishSession(shopA.token, s1.sessionId, ch1.chapterId, '第一场：雾中来客，队伍在钟楼下集合。')
  await saveAttendance(shopA.token, s1.sessionId, [
    { userId: p1.userId, status: 'PRESENT' },
    { userId: p2.userId, status: 'LATE' },
    { userId: p3.userId, status: 'ABSENT' },
  ])
  const s2 = await createSession(shopA.token, c2.campaignId, '2026-10-25T19:00:00', '2026-10-25T22:00:00')
  await startSession(shopA.token, s2.sessionId)
  await finishSession(shopA.token, s2.sessionId, ch2.chapterId, '第二场：灯塔失火，渔屋被摧毁。')
  await saveAttendance(shopA.token, s2.sessionId, [
    { userId: p1.userId, status: 'PRESENT' },
    { userId: p2.userId, status: 'PRESENT' },
    { userId: p3.userId, status: 'LEAVE' },
  ])
  await createSession(shopA.token, c2.campaignId, '2026-11-01T19:00:00', '2026-11-01T22:00:00')
  const s4 = await createSession(shopA.token, c2.campaignId, '2026-10-28T19:00:00', '2026-10-28T22:00:00')
  await cancelSession(shopA.token, s4.sessionId)
  log('场次：2 场已结束（带进度章节）+ 1 场计划中 + 1 场已取消')
} else {
  log('场次已存在，跳过场次 / 出勤造数')
}

await ensureMember(shopA.token, c2.campaignId, p1.userId, '玩家一')
await ensureMember(shopA.token, c2.campaignId, p2.userId, '玩家二')
await ensureMember(shopA.token, c2.campaignId, p3.userId, '玩家三')
const ccGuard = await ensureCampaignCharacter(shopA.token, c2.campaignId, npcGuard.characterId)
const ccMerchant = await ensureCampaignCharacter(shopA.token, c2.campaignId, npcMerchant.characterId)
const ccP1c = await ensureCampaignCharacter(p1.token, c2.campaignId, p1c.characterId)
const ccP2 = await ensureCampaignCharacter(p2.token, c2.campaignId, p2a.characterId)
const ccP3 = await ensureCampaignCharacter(p3.token, c2.campaignId, p3a.characterId)
if (ccMerchant.status !== 'INACTIVE') {
  await call('POST', `/api/campaigns/${c2.campaignId}/characters/${ccMerchant.campaignCharacterId}/deactivate`, null, shopA.token)
  log('商人这张卡已演示「已停用」')
}

const battle = await ensureBattle(shopA.token, c2.campaignId, map2.mapId)
const partG = await ensureParticipant(shopA.token, battle.battleId, ccGuard.campaignCharacterId)
const partP1 = await ensureParticipant(shopA.token, battle.battleId, ccP1c.campaignCharacterId)
const partP2 = await ensureParticipant(shopA.token, battle.battleId, ccP2.campaignCharacterId)
const partP3 = await ensureParticipant(shopA.token, battle.battleId, ccP3.campaignCharacterId)
const initiative = await call('POST', `/api/battles/${battle.battleId}/initiative`, null, shopA.token)
if (initiative.status !== 200 || initiative.json?.code !== 0) log(`  先手结算：${initiative.status}/${JSON.stringify(initiative.json)}`)

if ((await buffsOf(shopA.token, battle.battleId)).length === 0) {
  const itemList = must(await call('GET', '/api/items?status=ENABLED', null, shopA.token), '读物品定义')
  const ironSword = (itemList ?? []).find((i) => i.itemName === '演示·铁剑') ?? (itemList ?? [])[0]
  const buff = await call('POST', `/api/battles/${battle.battleId}/buffs`, {
    targetCampaignCharacterId: partG.campaignCharacterId,
    attrCode: 'STRENGTH',
    modifierValue: 2,
    sourceType: 'ITEM',
    sourceId: ironSword.itemId,
    remainingRounds: 3,
    firstStrike: 0,
  }, shopA.token)
  if (buff.status === 200 && buff.json?.code === 0) log(`增益已施加：守门人 力量 +2 / 3 回合（来源 ${ironSword.itemName}）`)
  else log(`  增益施加：${buff.status}/${JSON.stringify(buff.json)}`)
}

if ((await actionsOf(shopA.token, c2.campaignId)).length === 0) {
  const charRows = await campaignCharacters(shopA.token, c2.campaignId)
  const kindOf = new Map((charRows ?? []).map((c) => [c.campaignCharacterId, c.characterKind]))
  const participantIds = new Set([partG, partP1, partP2, partP3].map((p) => p.campaignCharacterId))
  const lines = ['钟楼的门开着。', '别碰那盏灯。', '退到巷口。']
  for (let i = 0; i < 3; i += 1) {
    const actor = await currentActor(shopA.token, c2.campaignId)
    if (!actor || !participantIds.has(actor)) break
    const hosting = kindOf.get(actor) === 'PLAYER' ? true : undefined
    const say = await call('POST', `/api/campaigns/${c2.campaignId}/actions`, {
      actionType: 'SAY',
      actorCampaignCharacterId: actor,
      battleId: battle.battleId,
      sayText: lines[i],
      hosting,
    }, shopA.token)
    if (say.status !== 200 || say.json?.code !== 0) {
      log(`  SAY 动作：${say.status}/${JSON.stringify(say.json)}`)
      break
    }
    const end = await call('POST', `/api/campaigns/${c2.campaignId}/actions`, {
      actionType: 'END_TURN',
      actorCampaignCharacterId: actor,
      battleId: battle.battleId,
      hosting,
    }, shopA.token)
    if (end.status !== 200 || end.json?.code !== 0) {
      log(`  END_TURN 动作：${end.status}/${JSON.stringify(end.json)}`)
      break
    }
  }
  log(`行动流水：${(await actionsOf(shopA.token, c2.campaignId)).length} 条（SAY + END_TURN）`)
} else {
  log('行动流水已存在，跳过动作造数')
}

const battleDetail = must(await call('GET', `/api/battles/${battle.battleId}`, null, shopA.token), '读战斗详情')
if ((battleDetail?.roundNo ?? 1) <= 1) {
  const nextRound = await call('POST', `/api/battles/${battle.battleId}/rounds/next`, null, shopA.token)
  if (nextRound.status === 200 && nextRound.json?.code === 0) log('战斗已推进一回合（战役回合号同事务抬高）')
  else log(`  进回合：${nextRound.status}/${JSON.stringify(nextRound.json)}`)
}

await placePosition(shopA.token, npcGuard.characterId, map2.mapId, 4, 4)
await placePosition(p1.token, p1c.characterId, map2.mapId, 5, 4)
await placePosition(p2.token, p2a.characterId, map2.mapId, 6, 5)
await placePosition(p3.token, p3a.characterId, map2.mapId, 4, 6)
summary.ids.battleOngoing = battle.battleId
summary.ids.campaignCharacters = { 守门人: ccGuard.campaignCharacterId, 商人: ccMerchant.campaignCharacterId, '游侠·己': ccP1c.campaignCharacterId, '法师·丙': ccP2.campaignCharacterId, '盗贼·丁': ccP3.campaignCharacterId }
summary.ids.campaigns.进行中桌面 = c2.campaignId

step('战役三：进行中·AI 托管（人格绑定 + 托管配置 + 自动轮转）')
const c3 = await ensureCampaign(shopA.token, `${TAG}·AI托管战役`, scenario1.scenarioId, {
  summary: '验收数据集：AI 托管已开启（人格已绑定；AI 中心未接，不会自动产生决策）',
  playerLimit: 3,
})
await ensureMember(shopA.token, c3.campaignId, p1.userId, '玩家一')
if ((await sessionCount(shopA.token, c3.campaignId)).length === 0) {
  await createSession(shopA.token, c3.campaignId, '2026-11-12T19:00:00', '2026-11-12T22:00:00')
}
await ensureCampaignCharacter(shopA.token, c3.campaignId, npcNight.characterId)
await ensureCampaignCharacter(p1.token, c3.campaignId, p1b.characterId)
const bind = await call('PUT', `/api/characters/${npcNight.characterId}/persona`, { personaId: 'persona-accept-nightwatch' }, shopA.token)
if (bind.status === 200 && bind.json?.code === 0) log('AI 守夜人已绑定人格 persona-accept-nightwatch')
else log(`  绑定人格：${bind.status}/${JSON.stringify(bind.json)}`)
const cfg = await call('PUT', `/api/campaigns/${c3.campaignId}/ai/config`, {
  aiEnabled: true,
  autoRotationEnabled: true,
  autoRotationIntervalSeconds: 5,
  note: `${TAG}：AI 托管已开启，自动轮转 5 秒`,
  rules: [],
}, shopA.token)
if (cfg.status === 200 && cfg.json?.code === 0) log('托管配置：aiEnabled=true / 自动轮转 5 秒')
else log(`  托管配置：${cfg.status}/${JSON.stringify(cfg.json)}`)
summary.ids.campaigns.AI托管 = c3.campaignId

step('战役四：已完结（经验补发 / 战斗结算 / 结束战役）')
const c4 = await ensureCampaign(shopA.token, `${TAG}·已完结战役`, scenario1.scenarioId, {
  summary: '验收数据集：已完结（历史战役列表、出勤概况、经验结算）',
  playerLimit: 3,
})
if (c4.status !== 'COMPLETED') {
  await ensureMember(shopA.token, c4.campaignId, p1.userId, '玩家一')
  await ensureMember(shopA.token, c4.campaignId, p2.userId, '玩家二')
  const ccVeteran = await ensureCampaignCharacter(shopA.token, c4.campaignId, npcVeteran.characterId)
  const ccP2b = await ensureCampaignCharacter(p2.token, c4.campaignId, p2b.characterId)
  const p2bDetail = await call('GET', `/api/characters/${p2b.characterId}`, null, p2.token)
  // 经验补发只演示「到账」，**刻意不升级**：升级会改等级 → 体力上限变成 12 而不是要求的 10
  // （批次 56 起上限 = 等级×2 + 有效敏捷；曲线 1→2 需 100 经验，这里补 60）。
  if ((p2bDetail.json?.data?.exp ?? 0) === 0) {
    const exp = await call('POST', `/api/campaigns/${c4.campaignId}/characters/${ccP2b.campaignCharacterId}/exp`, { amount: 60, reason: `${TAG}：经验补发演示` }, shopA.token)
    if (exp.status === 200 && exp.json?.code === 0) log(`经验补发：60（当前等级 ${exp.json.data?.levelAfter ?? '?'}）`)
    else log(`  经验补发：${exp.status}/${JSON.stringify(exp.json)}`)
  }
  const c4Battles = must(await call('GET', `/api/campaigns/${c4.campaignId}/battles`, null, shopA.token), '读已完结战役战斗')
  if ((c4Battles ?? []).length === 0) {
    const battle4 = await call('POST', `/api/campaigns/${c4.campaignId}/battles`, { mapId: map1.mapId }, shopA.token)
    if (battle4.status === 200 && battle4.json?.code === 0) {
      const b4 = battle4.json.data
      await call('POST', `/api/battles/${b4.battleId}/participants`, { campaignCharacterId: ccVeteran.campaignCharacterId }, shopA.token)
      await call('POST', `/api/battles/${b4.battleId}/participants`, { campaignCharacterId: ccP2b.campaignCharacterId }, shopA.token)
      await call('POST', `/api/battles/${b4.battleId}/initiative`, null, shopA.token)
      const fin = await call('POST', `/api/battles/${b4.battleId}/finish`, { result: 'NPC_WIN' }, shopA.token)
      if (fin.status === 200 && fin.json?.code === 0) log(`战斗已结束：NPC_WIN（结算 ${fin.json.data?.expAwards?.length ?? 0} 人经验）`)
      else log(`  结束战斗：${fin.status}/${JSON.stringify(fin.json)}`)
    }
  }
  if ((await sessionCount(shopA.token, c4.campaignId)).length === 0) {
    const s4 = await createSession(shopA.token, c4.campaignId, '2026-10-15T19:00:00', '2026-10-15T22:00:00')
    await startSession(shopA.token, s4.sessionId)
    await finishSession(shopA.token, s4.sessionId, ch3.chapterId, '终场：灰潮之底，战役结束。')
    await saveAttendance(shopA.token, s4.sessionId, [
      { userId: p1.userId, status: 'PRESENT' },
      { userId: p2.userId, status: 'LATE' },
    ])
  }
  const fin = await call('POST', `/api/campaigns/${c4.campaignId}/finish`, null, shopA.token)
  if (fin.status === 200 && fin.json?.code === 0) log('战役状态已置「已完结」')
  else log(`  结束战役：${fin.status}/${JSON.stringify(fin.json)}`)
} else {
  log('已完结战役已存在，跳过明细造数')
}
summary.ids.campaigns.已完结 = c4.campaignId

step('战役五：已取消')
const c5 = await ensureCampaign(shopA.token, `${TAG}·已取消战役`, scenario1.scenarioId, {
  summary: '验收数据集：已取消（历史战役列表可见）',
})
if (c5.status !== 'CANCELLED') {
  await ensureMember(shopA.token, c5.campaignId, p2.userId, '玩家二')
  if ((await sessionCount(shopA.token, c5.campaignId)).length === 0) {
    await createSession(shopA.token, c5.campaignId, '2026-11-20T19:00:00', '2026-11-20T22:00:00')
  }
  const cancel = await call('POST', `/api/campaigns/${c5.campaignId}/cancel`, null, shopA.token)
  if (cancel.status === 200 && cancel.json?.code === 0) log('战役状态已置「已取消」')
  else log(`  取消战役：${cancel.status}/${JSON.stringify(cancel.json)}`)
} else {
  log('已取消战役已存在，跳过明细造数')
}
summary.ids.campaigns.已取消 = c5.campaignId

step('战役六：B 店共享剧本开团（跨店）')
const c6 = await ensureCampaign(shopB.token, `${TAG}·B店共享战役`, scenario1.scenarioId, {
  summary: '验收数据集：B 店用共享来的剧本开团（跨店共享链路）',
})
if ((await sessionCount(shopB.token, c6.campaignId)).length === 0) {
  await ensureMember(shopB.token, c6.campaignId, p2.userId, '玩家二')
  await createSession(shopB.token, c6.campaignId, '2026-11-25T19:00:00', '2026-11-25T22:00:00')
}
summary.ids.campaigns.B店共享 = c6.campaignId

step('核对：读回数据（店家 / 玩家视角）')
const shopMine = must(await call('GET', '/api/campaigns/mine', null, shopA.token), '读店 A 进行中战役')
const shopHist = must(await call('GET', '/api/campaigns/history', null, shopA.token), '读店 A 历史战役')
const c2Detail = must(await call('GET', `/api/campaigns/${c2.campaignId}`, null, shopA.token), '读进行中战役')
const c2Board = await call('GET', `/api/campaigns/${c2.campaignId}/board`, null, shopA.token)
const c2Actions = must(await call('GET', `/api/campaigns/${c2.campaignId}/actions`, null, shopA.token), '读行动流水')
const c2Battles = must(await call('GET', `/api/campaigns/${c2.campaignId}/battles`, null, shopA.token), '读战役战斗')
const c4Hist = shopHist.find((c) => c.campaignId === c4.campaignId)
const joined = must(await call('GET', '/api/campaigns/joined', null, p1.token), '读玩家一在途战役')
const joinedHist = must(await call('GET', '/api/campaigns/joined/history', null, p1.token), '读玩家一历史对局')

summary.counts = {
  '店 A 未结束战役': shopMine.length,
  '店 A 历史战役': shopHist.length,
  '进行中战役场次': (await sessionCount(shopA.token, c2.campaignId)).length,
  '进行中战役角色卡': (await campaignCharacters(shopA.token, c2.campaignId)).length,
  '进行中战役战斗': c2Battles.length,
  '行动流水条数': c2Actions.length,
  '玩家一在途战役': joined.length,
  '玩家一历史对局': joinedHist.length,
}
log(JSON.stringify(summary.counts, null, 2))
log(`进行中战役桌面：当前行动者=${c2Board.json?.data?.currentActorCampaignCharacterId ?? '(未结算)'}，回合=${c2Board.json?.data?.roundNo ?? '?'}`)
log(`已完结战役「${c4Hist?.campaignName ?? '?'}」：场次 ${c4Hist?.sessionCount ?? '?'}，出勤概况 ${JSON.stringify(c4Hist?.attendanceSummary ?? null)}`)
log(`玩家一「我的战役」：${joined.map((c) => c.campaignName).join(' / ')}`)
log(`玩家一「历史对局」：${joinedHist.map((c) => c.campaignName).join(' / ')}`)

step('核对：12 张卡的物品 / 装备槽 / 天赋 / 技能（只读重读）')
const verifyEntries = acceptCards.map((c) => ({ scope: '验收', characterName: c.characterName, characterId: c.characterId, token: c.token, kind: c.kind }))
const demoVerified = Boolean(demoShop && demoPlayer && demoNpcCard && demoPlayerCard)
if (demoVerified) {
  verifyEntries.push({ scope: '演示', characterName: demoNpcCard.characterName, characterId: demoNpcCard.characterId, token: demoShop.token, kind: 'NPC' })
  verifyEntries.push({ scope: '演示', characterName: demoPlayerCard.characterName, characterId: demoPlayerCard.characterId, token: demoPlayer.token, kind: 'PLAYER' })
}
const verifyRows = []
for (const entry of verifyEntries) {
  const counts = await readCardCounts(entry.token, entry.characterId)
  const missingSlots = REQUIRED_SLOTS.filter((slot) => !counts.slots.includes(slot))
  const ok =
    counts.items.length >= 4 &&
    counts.slots.length >= 4 &&
    missingSlots.length === 0 &&
    counts.talents.length >= 2 &&
    counts.equippedSkills.length >= 1
  verifyRows.push({
    scope: entry.scope,
    characterName: entry.characterName,
    itemCount: counts.items.length,
    slots: counts.slots,
    missingSlots,
    talentCount: counts.talents.length,
    skillCount: counts.skills.length,
    equippedSkillCount: counts.equippedSkills.length,
    itemDetail: counts.items.map((i) => `${i.itemName ?? i.itemId}${i.equipSlot ? `@${i.equipSlot}` : '(散放)'}`),
    ok,
  })
}
// 批次 55：验收卡的**体力上限必须 = 10**（D79 第 4 条），定义里要有可演示的距离值。
const staminaRows = []
for (const entry of verifyEntries.filter((e) => e.scope === '验收')) {
  const detailPath = entry.kind === 'NPC' ? `/api/npc-characters/${entry.characterId}` : `/api/characters/${entry.characterId}`
  const detail = must(await call('GET', detailPath, null, entry.token), '读角色卡详情（体力上限）')
  staminaRows.push({ name: entry.characterName, max: detail?.maxStaminaPoint ?? null })
}
const badStamina = staminaRows.filter((r) => r.max !== 10)
if (badStamina.length > 0) {
  throw new Error(`验收卡体力上限应为 10（等级 × 2 + 敏捷）：${badStamina.map((r) => `${r.name}=${r.max}`).join('；')}`)
}
log(`\n体力上限核对：${staminaRows.length}/${staminaRows.length} 张验收卡 = 10`)

const itemDefs = must(await call('GET', '/api/items?status=ENABLED', null, shopA.token), '读物品定义')
const swordDef = (itemDefs ?? []).find((i) => i.itemName === `${TAG}·铁剑`)
const skillDefs = must(await call('GET', '/api/skills', null, admin.token), '读技能定义')
const wallDef = (skillDefs ?? []).find((s) => s.skillName === `${TAG}·技能·铁壁`)
if (!swordDef || (swordDef.attackRange ?? 1) <= 1) {
  throw new Error('验收·铁剑应有 attackRange > 1（演示武器攻击距离）')
}
if (!wallDef || (wallDef.useRange ?? 1) <= 1) {
  throw new Error('验收·技能·铁壁应有 useRange > 1（演示技能释放距离）')
}
log(`距离字段核对：${TAG}·铁剑 attackRange=${swordDef.attackRange}，${TAG}·技能·铁壁 useRange=${wallDef.useRange}`)

const acceptRows = verifyRows.filter((r) => r.scope === '验收')
const demoRows = verifyRows.filter((r) => r.scope === '演示')
log(`\n验收侧 ${acceptRows.length} 张卡（4 NPC + 6 玩家卡）：`)
countTable(acceptRows)
if (demoVerified) {
  log(`\n演示侧 ${demoRows.length} 张卡（演示·守塔人 + 演示·调查员）：`)
  countTable(demoRows)
} else {
  log('\n演示侧 2 张卡：已跳过（演示账号 / 演示卡不可用，按口径只记录、不中断）')
}
log('\n每张卡的物品明细：')
for (const r of verifyRows) {
  log(`  ${r.characterName}：${r.itemDetail.length > 0 ? r.itemDetail.join(' / ') : '(无)'}`)
}
const failedRows = verifyRows.filter((r) => !r.ok)
if (failedRows.length > 0 || acceptRows.length !== 10) {
  const detail = failedRows
    .map((r) => `${r.characterName}（物品 ${r.itemCount} / 槽 ${r.slots.length} / 缺槽 ${r.missingSlots.join(',') || '无'} / 天赋 ${r.talentCount} / 装配技能 ${r.equippedSkillCount}）`)
    .join('；')
  throw new Error(`12 张卡核对不通过：${detail || `验收卡只读到 ${acceptRows.length}/10 张`}`)
}
log(
  `\n核对通过：${acceptRows.length} 张验收卡${demoVerified ? ` + ${demoRows.length} 张演示卡 = ${verifyRows.length} 张` : '（演示侧跳过）'}，均满足` +
    `「物品 ≥4 且含 ${REQUIRED_SLOTS.join('/')} 四个已装备槽 + 天赋 ≥2 + 已装配技能 ≥1」`
)

log('\n===== 造数完成 =====')
log(`后端：${base}`)
log(`前端：http://127.0.0.1:5173`)
log(`店家 A：accept_shop_a / ${PASSWORD}`)
log(`店家 B：accept_shop_b / ${PASSWORD}`)
log(`玩家一：accept_p1 / ${PASSWORD}`)
log(`玩家二：accept_p2 / ${PASSWORD}`)
log(`玩家三：accept_p3 / ${PASSWORD}`)
log(`管理员：admin / Admin12345`)
log('\n建议验收路径：')
log('  店家 A：/campaigns（战役管理，4 个未结束 + 2 个历史）→ 进行中战役 /campaigns/{id}（桌面：地图 + 角色 + 战斗 + 行动记录）')
log('  店家 A：/campaigns/{id}/manage（成员 / 场次 / 出勤 / 结束取消）→ /campaigns/{id}/characters（角色卡在用 / 停用）')
log('  店家 A：/campaigns/{id}/ai-review（AI 托管配置：已开启 + 自动轮转 5 秒）')
log('  店家 A：/characters/{id}（角色卡面板：物品 / 装备槽 / 天赋 / 技能；12 张卡均已配齐）')
log('  玩家一：/my-campaigns（在途 + 历史对局 + 我的出勤）')
log('  店家 B：/campaigns（跨店共享剧本开的团）')
