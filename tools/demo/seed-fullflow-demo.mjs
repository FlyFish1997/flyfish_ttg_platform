/**
 * 「全流程演示数据」造数脚本（走真实 HTTP 接口，不改产品代码）。
 *
 * 故事线（一个从世界观到战斗的完整闭环）：
 *   世界观「全流程·雾港纪元」
 *     → 剧本「全流程·雾港三夜」（4 章全部发布）
 *     → 书架「全流程·雾港书架」上架
 *     → 每章一张地图（4 张）+ 3 个建筑模板 + 3 处落位
 *     → 3 张 NPC 卡 + 3 张玩家卡（种族 / 性别 / 职业 / 属性各不相同）
 *     → 物品 10 件 / 天赋 4 个 / 技能 6 个，6 张卡各配一套（武器 + 三件防具 + 背包 + 消耗品 + 2 天赋 + 2 技能）
 *     → 战役「全流程·雾港三夜团」（2 个玩家 + 4 张卡）
 *     → 2 场次（1 场已结束带进度章节 / 1 场计划中）+ 出勤 + 推进到第二章
 *     → 行动顺序结算 + 8 条行动流水（SAY / END_TURN × 4 人，回合推到第 2 回合）
 *     → 1 场进行中战斗（4 名参战者 + 先手）+ 4 张卡落在第二章地图上
 *
 * 前置：
 *   .\start.ps1 -Demo -Reset
 *   后端起来后执行：node tools/demo/seed-fullflow-demo.mjs
 *   换端口：BASE=http://127.0.0.1:9090 node tools/demo/seed-fullflow-demo.mjs
 *
 * 幂等口径（可重复执行）：
 *   - 账号 / 分组：存在就登录复用；
 *   - 世界观 / 剧本 / 章节 / 书架 / 地图 / 建筑 / 物品 / 天赋 / 技能 / 角色卡 / 战役：按**名称**复用；
 *   - 场次 / 出勤 / 推进章节 / 行动顺序 / 行动流水 / 战斗 / 站位：按「是否已有」跳过；
 *   - 末尾只读重读并打印核对表，任何一项不达标 → 退出码 1。
 */

const base = (process.env.BASE ?? 'http://127.0.0.1:8080').replace(/\/$/, '')
const TAG = '全流程'
const PASSWORD = 'Flow12345'
const ADMIN_PASSWORD = 'Admin12345'
const SCENARIO_NAME = TAG + '·雾港三夜'
const WORLDVIEW_TITLE = TAG + '·雾港纪元'
const SHELF_NAME = TAG + '·雾港书架'
const CAMPAIGN_NAME = TAG + '·雾港三夜团'
const REQUIRED_SLOTS = ['LEFT_HAND', 'HEAD', 'BODY', 'LEG']

let stepNo = 0
function log(msg) { console.log(msg) }
function step(name) { stepNo += 1; log('\n[' + String(stepNo).padStart(2, '0') + '] ' + name) }

async function call(method, path, body, token) {
  const res = await fetch(base + path, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: 'Bearer ' + token } : {}) },
    body: body === undefined || body === null ? undefined : JSON.stringify(body),
  })
  let json = null
  try { json = await res.json() } catch { /* 非 JSON */ }
  return { status: res.status, json }
}

function must(r, label) {
  if (r.status !== 200 || r.json?.code !== 0) {
    throw new Error(label + ' 失败：HTTP ' + r.status + ' / ' + JSON.stringify(r.json))
  }
  return r.json.data
}

async function login(loginName, password) {
  const r = await call('POST', '/api/auth/login', { loginName, password })
  if (r.status !== 200 || r.json?.code !== 0) return null
  return { token: r.json.data.token, userId: r.json.data.userId, userType: r.json.data.userType, nickname: r.json.data.nickname }
}

async function mustLogin(loginName, password, label) {
  const s = await login(loginName, password)
  if (!s) throw new Error(label + '：登录失败（' + loginName + '）')
  return s
}

// ---------- 账号 / 分组 ----------

async function ensureGroup(adminToken, groupName) {
  const list = must(await call('GET', '/api/admin/shop-groups?keyword=' + encodeURIComponent(groupName), null, adminToken), '查分组 ' + groupName)
  const hit = (list ?? []).find((g) => g.groupName === groupName)
  if (hit) return hit
  return must(await call('POST', '/api/admin/shop-groups', { groupName }, adminToken), '建分组 ' + groupName)
}

async function ensureShop(adminToken, loginName, nickname, groupId) {
  const existed = await login(loginName, PASSWORD)
  let userId = existed?.userId
  if (!userId) {
    const created = must(await call('POST', '/api/admin/shops', { loginName, password: PASSWORD, nickname, groupId }, adminToken), '建店家 ' + loginName)
    userId = created.userId
  }
  const session = await mustLogin(loginName, PASSWORD, '店家 ' + loginName)
  return { ...session, userId }
}

async function ensurePlayer(adminToken, loginName, nickname, groupId) {
  const existed = await login(loginName, PASSWORD)
  if (existed) return existed
  const r = await call('POST', '/api/auth/register', { loginName, password: PASSWORD, nickname, groupId })
  if (!(r.status === 200 && r.json?.code === 0)) {
    // 40001 = 登录名已存在（并发 / 历史），直接登录
    if (!(r.json?.code === 40001)) throw new Error('注册玩家 ' + loginName + ' 失败：' + r.status + '/' + JSON.stringify(r.json))
  }
  return mustLogin(loginName, PASSWORD, '玩家 ' + loginName)
}

async function assignGroup(adminToken, userId, groupId) {
  must(await call('POST', '/api/admin/users/' + userId + '/group', { groupId }, adminToken), '改组 ' + userId)
}

// ---------- 通用查询 ----------

async function firstByName(fn, key, name) {
  const list = await fn()
  return (list ?? []).find((x) => x[key] === name) ?? null
}

// ---------- 世界观 / 剧本 / 章节 / 书架 ----------

async function ensureWorldview(token, title, content) {
  const hit = await firstByName(async () => must(await call('GET', '/api/worldviews', null, token), '读世界观'), 'worldviewTitle', title)
  if (hit) return hit
  return must(await call('POST', '/api/worldviews', { worldviewTitle: title, worldviewContent: content }, token), '建世界观 ' + title)
}

async function ensureScenario(token, name, summary, worldviewId) {
  const hit = await firstByName(async () => must(await call('GET', '/api/scenarios/mine', null, token), '读我的剧本'), 'scenarioName', name)
  if (hit) return hit
  return must(await call('POST', '/api/scenarios', { scenarioName: name, scenarioSummary: summary, worldviewId }, token), '建剧本 ' + name)
}

async function ensureChapter(token, scenarioId, chapterNo, chapterName, content) {
  const list = must(await call('GET', '/api/scenarios/' + scenarioId + '/chapters', null, token), '查章节 ' + chapterName)
  let ch = (list ?? []).find((c) => Number(c.chapterNo) === chapterNo)
  if (!ch) {
    ch = must(await call('POST', '/api/scenarios/' + scenarioId + '/chapters', { chapterNo, chapterName, chapterContent: content }, token), '建章节 ' + chapterName)
  }
  if (ch.status !== 'PUBLISHED') {
    ch = must(await call('POST', '/api/chapters/' + ch.chapterId + '/publish', null, token), '发布章节 ' + chapterName)
  }
  return ch
}

async function ensureShelf(token, name) {
  const hit = await firstByName(async () => must(await call('GET', '/api/bookshelves/mine', null, token), '读书架'), 'bookshelfName', name)
  if (hit) return hit
  return must(await call('POST', '/api/bookshelves', { bookshelfName: name }, token), '建书架 ' + name)
}

async function shelve(token, shelfId, scenarioId) {
  const r = await call('POST', '/api/bookshelves/' + shelfId + '/scenarios', { scenarioId }, token)
  if (r.status === 200 && r.json?.code === 0) return r.json.data
  const detail = await call('GET', '/api/bookshelves/' + shelfId, null, token)
  const rows = detail.json?.data?.scenarios ?? detail.json?.data?.items ?? []
  const hit = (rows ?? []).find((x) => x.scenarioId === scenarioId)
  if (hit) return hit
  throw new Error('上架剧本失败：' + r.status + '/' + JSON.stringify(r.json))
}

// ---------- 地图 / 建筑 ----------

async function ensureMap(token, chapterId, name, rowCount, colCount, mapType, effectDesc) {
  const hit = await firstByName(async () => must(await call('GET', '/api/maps/mine', null, token), '读我的地图'), 'mapName', name)
  if (hit) return hit
  return must(await call('POST', '/api/maps', { chapterId, mapName: name, rowCount, colCount, mapType, effectDesc }, token), '建地图 ' + name)
}

async function ensureBuilding(token, name, desc, cells) {
  const hit = await firstByName(async () => must(await call('GET', '/api/buildings/mine', null, token), '读我的建筑'), 'buildingName', name)
  if (hit) return hit
  return must(await call('POST', '/api/buildings', { buildingName: name, buildingDesc: desc, destructible: 1, cells }, token), '建建筑 ' + name)
}

async function ensurePlacement(token, mapId, buildingId, originRow, originCol) {
  const list = must(await call('GET', '/api/maps/' + mapId + '/buildings', null, token), '读落位 ' + mapId)
  const hit = (list ?? []).find((p) => p.buildingId === buildingId && p.status !== 'REMOVED')
  if (hit) return hit
  return must(await call('POST', '/api/maps/' + mapId + '/buildings', { buildingId, originRow, originCol }, token), '摆建筑')
}

// ---------- 物品 / 天赋 / 技能定义 ----------

async function ensureItemDef(token, body) {
  const hit = await firstByName(async () => must(await call('GET', '/api/items?status=ENABLED', null, token), '读物品定义'), 'itemName', body.itemName)
  if (hit) {
    const updated = await call('PUT', '/api/items/' + hit.itemId, body, token)
    if (updated.status === 200 && updated.json?.code === 0) return updated.json.data
    log('  更新物品定义 ' + body.itemName + '：' + updated.status + '/' + JSON.stringify(updated.json) + '（沿用旧行）')
    return hit
  }
  return must(await call('POST', '/api/items', body, token), '建物品定义 ' + body.itemName)
}

async function ensureTalentDef(token, body) {
  const hit = await firstByName(async () => must(await call('GET', '/api/talents', null, token), '读天赋定义'), 'talentName', body.talentName)
  if (hit) {
    const updated = await call('PUT', '/api/talents/' + hit.talentId, body, token)
    if (updated.status === 200 && updated.json?.code === 0) return updated.json.data
    return hit
  }
  return must(await call('POST', '/api/talents', body, token), '建天赋定义 ' + body.talentName)
}

async function ensureSkillDef(token, body) {
  const hit = await firstByName(async () => must(await call('GET', '/api/skills', null, token), '读技能定义'), 'skillName', body.skillName)
  if (hit) {
    const updated = await call('PUT', '/api/skills/' + hit.skillId, body, token)
    if (updated.status === 200 && updated.json?.code === 0) return updated.json.data
    return hit
  }
  return must(await call('POST', '/api/skills', body, token), '建技能定义 ' + body.skillName)
}

// ---------- 角色卡 ----------

async function raceAttrsOf(token, raceId) {
  const list = must(await call('GET', '/api/race-attrs', null, token), '读种族数值')
  return (list ?? []).find((r) => r.raceId === raceId) ?? null
}

function attrsOf(race, add) {
  return {
    strength: (race?.strength ?? 0) + (add.strength ?? 0),
    constitution: (race?.constitution ?? 0) + (add.constitution ?? 0),
    spirit: (race?.spirit ?? 0) + (add.spirit ?? 0),
    agility: (race?.agility ?? 0) + (add.agility ?? 0),
    charm: (race?.charm ?? 0) + (add.charm ?? 0),
  }
}

async function ensureNpc(token, name, body) {
  const hit = await firstByName(async () => must(await call('GET', '/api/npc-characters', null, token), '读我的 NPC'), 'characterName', name)
  const card = hit ?? must(await call('POST', '/api/npc-characters', { characterName: name, ...body }, token), '建 NPC ' + name)
  if (card.status === 'DRAFT') {
    return must(await call('POST', '/api/npc-characters/' + card.characterId + '/enable', null, token), '启用 NPC ' + name)
  }
  return card
}

async function ensurePlayerCard(token, name, body) {
  const hit = await firstByName(async () => must(await call('GET', '/api/characters/mine', null, token), '读我的玩家卡'), 'characterName', name)
  const card = hit ?? must(await call('POST', '/api/characters', { characterName: name, ...body }, token), '建玩家卡 ' + name)
  if (card.status === 'DRAFT') {
    return must(await call('POST', '/api/characters/' + card.characterId + '/enable', null, token), '启用玩家卡 ' + name)
  }
  return card
}

// ---------- 卡的物品 / 装备 / 天赋 / 技能 ----------

async function characterItemRows(token, characterId) {
  const view = must(await call('GET', '/api/characters/' + characterId + '/items', null, token), '读角色物品')
  return view?.items ?? []
}

async function giveItemToNpc(shopToken, characterId, itemId, quantity = 1) {
  const rows = await characterItemRows(shopToken, characterId)
  if (rows.some((r) => r.itemId === itemId)) return
  const r = await call('POST', '/api/characters/' + characterId + '/items', { itemId, quantity }, shopToken)
  if (!(r.status === 200 && r.json?.code === 0)) log('  加物品 ' + itemId + '：' + r.status + '/' + JSON.stringify(r.json))
}

async function giveItemToPlayer(shopToken, playerToken, playerUserId, characterId, itemId, quantity = 1) {
  const rows = await characterItemRows(playerToken, characterId)
  if (rows.some((r) => r.itemId === itemId)) return
  const granted = await call('POST', '/api/warehouse/' + playerUserId + '/items', { itemId, quantity }, shopToken)
  if (!(granted.status === 200 && granted.json?.code === 0)) {
    log('  发物品到仓库 ' + itemId + '：' + granted.status + '/' + JSON.stringify(granted.json))
    return
  }
  const wh = must(await call('GET', '/api/warehouse', null, playerToken), '读本人仓库')
  const row = (wh?.items ?? []).find((x) => x.itemId === itemId && (x.status ?? 'HELD') !== 'REMOVED')
  if (!row) { log('  仓库里找不到 ' + itemId + '，跳过取货'); return }
  const moved = await call('POST', '/api/warehouse/items/' + row.warehouseItemId + '/to-character', { characterId, quantity }, playerToken)
  if (!(moved.status === 200 && moved.json?.code === 0)) log('  取货到卡 ' + itemId + '：' + moved.status + '/' + JSON.stringify(moved.json))
}

async function equipOnChar(token, characterId, itemId, slot) {
  const rows = await characterItemRows(token, characterId)
  const row = rows.find((r) => r.itemId === itemId)
  if (!row) { log('  装备失败：卡上找不到物品 ' + itemId); return }
  if (row.equipSlot === slot) return
  const r = await call('POST', '/api/characters/' + characterId + '/items/' + row.characterItemId + '/equip', { equipSlot: slot }, token)
  if (!(r.status === 200 && r.json?.code === 0)) log('  装备 ' + itemId + ' → ' + slot + '：' + r.status + '/' + JSON.stringify(r.json))
}

/** NPC 卡：卡主（店家）直接授予，不经过凭据（§68.5 末段）。 */
async function grantTalentDirect(token, characterId, talentId) {
  const r = await call('POST', '/api/characters/' + characterId + '/talents', { talentId }, token)
  if (!(r.status === 200 && r.json?.code === 0) && r.json?.code !== 40934) log('  授予天赋：' + r.status + '/' + JSON.stringify(r.json))
}

async function equipSkill(token, characterId, skillId) {
  const view = must(await call('GET', '/api/characters/' + characterId + '/abilities', null, token), '读角色能力')
  const row = (view?.skills ?? []).find((s) => s.skillId === skillId)
  if (!row) { log('  技能清单里找不到 ' + skillId); return }
  if (row.status === 'EQUIPPED') return
  const r = await call('POST', '/api/characters/' + characterId + '/skills/' + row.characterSkillId + '/equip', null, token)
  if (!(r.status === 200 && r.json?.code === 0)) log('  装配技能：' + r.status + '/' + JSON.stringify(r.json))
}

/** NPC 卡：直接授予技能并装配。 */
async function grantSkillDirect(token, characterId, skillId) {
  const r = await call('POST', '/api/characters/' + characterId + '/skills', { skillId }, token)
  if (!(r.status === 200 && r.json?.code === 0) && r.json?.code !== 40934) {
    log('  授予技能：' + r.status + '/' + JSON.stringify(r.json)); return
  }
  await equipSkill(token, characterId, skillId)
}

/**
 * 玩家卡的能力链路（接口契约 §100.2 / §98.2）：
 *   店家发放给玩家 → 玩家的「我已拥有」多一条凭据 → 玩家把凭据授予自己名下的卡。
 * 直接调 `POST /api/characters/{id}/talents` 会 40309（玩家卡必须走这条链路）。
 */
async function grantAbilityToPlayer(shopToken, playerToken, playerUserId, characterId, abilityType, abilityId) {
  const issuePath = abilityType === 'TALENT' ? '/api/talents/' : '/api/skills/'
  const issued = await call('POST', issuePath + abilityId + '/grant', { playerIds: [playerUserId] }, shopToken)
  if (!(issued.status === 200 && issued.json?.code === 0)) {
    log('  发放 ' + abilityType + ' ' + abilityId + '：' + issued.status + '/' + JSON.stringify(issued.json)); return false
  }
  const grants = must(await call('GET', '/api/ability-grants', null, playerToken), '读我已拥有')
  const row = (grants ?? []).find((g) => g.abilityId === abilityId
    && !(g.grantedCards ?? []).some((c) => c.characterId === characterId))
  if (!row) { log('  找不到可授予的凭据：' + abilityId); return false }
  const granted = await call('POST', '/api/ability-grants/' + row.grantId + '/grant', { characterId }, playerToken)
  if (!(granted.status === 200 && granted.json?.code === 0)) {
    log('  授予到卡 ' + abilityId + '：' + granted.status + '/' + JSON.stringify(granted.json)); return false
  }
  return true
}

/** 给一张卡配齐「背包 → 武器 → 三件防具 → 消耗品 → 2 天赋 → 2 技能」。 */
async function dressUp(cfg) {
  const { characterId, kind, token, shopToken, playerToken, playerUserId, kit } = cfg
  const give = kind === 'NPC'
    ? (itemId, qty) => giveItemToNpc(shopToken, characterId, itemId, qty)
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
  if (kind === 'NPC') {
    await grantTalentDirect(shopToken, characterId, kit.talent1.talentId)
    await grantTalentDirect(shopToken, characterId, kit.talent2.talentId)
    await grantSkillDirect(shopToken, characterId, kit.skillActive.skillId)
    await grantSkillDirect(shopToken, characterId, kit.skillPassive.skillId)
    return
  }
  // 幂等守卫：卡上已有的能力不再走「发放 → 授予」（重复发放会被跳过，重复授予会 40934 / 40960）。
  const abilities = must(await call('GET', '/api/characters/' + characterId + '/abilities', null, playerToken), '读角色能力')
  const effectiveTalents = new Set((abilities?.talents ?? []).filter((t) => t.status === 'EFFECTIVE').map((t) => t.talentId))
  const allSkillIds = new Set((abilities?.skills ?? []).map((s) => s.skillId))
  for (const talentId of [kit.talent1.talentId, kit.talent2.talentId]) {
    if (effectiveTalents.has(talentId)) continue
    await grantAbilityToPlayer(shopToken, playerToken, playerUserId, characterId, 'TALENT', talentId)
  }
  for (const skillId of [kit.skillActive.skillId, kit.skillPassive.skillId]) {
    if (allSkillIds.has(skillId)) { await equipSkill(playerToken, characterId, skillId); continue }
    const ok = await grantAbilityToPlayer(shopToken, playerToken, playerUserId, characterId, 'SKILL', skillId)
    if (ok) await equipSkill(playerToken, characterId, skillId)
  }
}

// ---------- 战役 ----------

async function findCampaign(token, name) {
  const mine = must(await call('GET', '/api/campaigns/mine', null, token), '读我的战役')
  const a = (mine ?? []).find((c) => c.campaignName === name)
  if (a) return a
  const hist = must(await call('GET', '/api/campaigns/history', null, token), '读历史战役')
  return (hist ?? []).find((c) => c.campaignName === name) ?? null
}

async function ensureCampaign(token, name, scenarioId, extra) {
  const hit = await findCampaign(token, name)
  if (hit) return hit
  return must(await call('POST', '/api/campaigns', { campaignName: name, scenarioId, ...extra }, token), '建战役 ' + name)
}

async function ensureMember(token, campaignId, userId) {
  const list = must(await call('GET', '/api/campaigns/' + campaignId + '/members', null, token), '读战役成员')
  const hit = (list ?? []).find((m) => m.userId === userId && m.status !== 'REMOVED')
  if (hit) return hit
  return must(await call('POST', '/api/campaigns/' + campaignId + '/members', { userId }, token), '拉人 ' + userId)
}

async function campaignCharacters(token, campaignId) {
  return must(await call('GET', '/api/campaigns/' + campaignId + '/characters', null, token), '读战役角色卡')
}

async function ensureCampaignCharacter(token, campaignId, characterId) {
  const list = await campaignCharacters(token, campaignId)
  const hit = (list ?? []).find((c) => c.characterId === characterId)
  if (hit) return hit
  return must(await call('POST', '/api/campaigns/' + campaignId + '/characters', { characterId }, token), '把卡放进战役')
}

async function sessionsOf(token, campaignId) {
  return must(await call('GET', '/api/campaigns/' + campaignId + '/sessions', null, token), '读场次')
}

async function placePosition(token, characterId, mapId, rowNo, colNo) {
  const r = await call('PUT', '/api/characters/' + characterId + '/position', { mapId, rowNo, colNo }, token)
  if (r.status === 200 && r.json?.code === 0) return r.json.data
  log('  角色 ' + characterId + ' 落位 (' + rowNo + ',' + colNo + ')：' + r.status + '/' + JSON.stringify(r.json))
  return null
}

// ================= 主流程 =================

const summary = { accounts: {}, ids: {}, counts: {} }

step('登录管理员 / 建分组 / 建账号')
const admin = await mustLogin('admin', ADMIN_PASSWORD, '管理员')
const group = await ensureGroup(admin.token, TAG + '·雾港组')
log('分组 = ' + group.groupId + ' ' + group.groupName)
const shop = await ensureShop(admin.token, 'flow_shop', TAG + '·雾港店家', group.groupId)
const p1 = await ensurePlayer(admin.token, 'flow_p1', TAG + '·玩家一', group.groupId)
const p2 = await ensurePlayer(admin.token, 'flow_p2', TAG + '·玩家二', group.groupId)
const p3 = await ensurePlayer(admin.token, 'flow_p3', TAG + '·玩家三', group.groupId)
for (const u of [shop, p1, p2, p3]) await assignGroup(admin.token, u.userId, group.groupId)
summary.accounts = {
  '店家': { loginName: 'flow_shop', password: PASSWORD },
  '玩家一': { loginName: 'flow_p1', password: PASSWORD },
  '玩家二': { loginName: 'flow_p2', password: PASSWORD },
  '玩家三（不在团里）': { loginName: 'flow_p3', password: PASSWORD },
  '管理员': { loginName: 'admin', password: ADMIN_PASSWORD },
}
log('账号就绪：flow_shop / flow_p1 / flow_p2 / flow_p3（密码 ' + PASSWORD + '）')

step('世界观 / 四章剧本 / 书架')
const worldview = await ensureWorldview(shop.token, WORLDVIEW_TITLE, '雾港终年不散的海雾里，灯塔与钟声是仅存的坐标。退潮之后，旧石阶会露出第七级。')
const scenario = await ensureScenario(shop.token, SCENARIO_NAME, '全流程演示：四章从渡口到灯塔的完整剧本（章节全部已发布）。', worldview.worldviewId)
const chapterSpecs = [
  { no: 1, name: '序章·雾中来客', content: '渡口的钟比潮水早响一刻。外乡人下船时，船工数了数他的影子——两个人。' },
  { no: 2, name: '第一章·灯塔失火', content: '灯塔在子夜烧起来。海面上没有风，火却朝着岸边烧。守夜人说，那不是火，是有人点着了名字。' },
  { no: 3, name: '第二章·地窖里的账本', content: '旧地窖的账本记着十三年的潮汐。最后一页写着今夜，墨迹还没干。' },
  { no: 4, name: '终章·退潮之后', content: '退潮露出第七级石阶。雾散了，钟声才终于停下。' },
]
const chapters = []
for (const spec of chapterSpecs) {
  chapters.push(await ensureChapter(shop.token, scenario.scenarioId, spec.no, spec.name, spec.content))
}
if (scenario.status !== 'PUBLISHED') {
  must(await call('POST', '/api/scenarios/' + scenario.scenarioId + '/publish', null, shop.token), '发布剧本')
  log('剧本已发布（发布会写世界观快照）')
}
const shelf = await ensureShelf(shop.token, SHELF_NAME)
await shelve(shop.token, shelf.bookshelfId, scenario.scenarioId)
log('剧本 = ' + scenario.scenarioId + ' ' + scenario.scenarioName + '（4 章，全部已发布）')
log('书架 = ' + shelf.bookshelfId + ' ' + shelf.bookshelfName + '（已上架）')

step('地图 4 张 / 建筑 3 个 / 落位 3 处')
const mapSpecs = [
  { chapterNo: 1, name: TAG + '·渡口栈桥', row: 10, col: 12, type: 'OUTDOOR', desc: '渡口的木栈桥，退潮时露出湿滑的石阶。' },
  { chapterNo: 2, name: TAG + '·灯塔后巷', row: 10, col: 10, type: 'OUTDOOR', desc: '灯塔背后的小巷，两侧是烧黑的砖墙。' },
  { chapterNo: 3, name: TAG + '·旧地窖', row: 8, col: 8, type: 'UNDERGROUND', desc: '潮气很重的地窖，墙角堆着十三年的账本。' },
  { chapterNo: 4, name: TAG + '·退潮石阶', row: 9, col: 9, type: 'OTHER', desc: '退潮后才会露出的第七级石阶。' },
]
const maps = []
for (const spec of mapSpecs) {
  const chapter = chapters.find((c) => Number(c.chapterNo) === spec.chapterNo)
  maps.push(await ensureMap(shop.token, chapter.chapterId, spec.name, spec.row, spec.col, spec.type, spec.desc))
}
// 格子：两张室外图加边界墙 + 水域；室内图加四壁。
for (let i = 0; i < maps.length; i += 1) {
  const m = maps[i]
  const cells = []
  const rowCount = mapSpecs[i].row
  const colCount = mapSpecs[i].col
  for (let r = 0; r < rowCount; r += 1) {
    for (let c = 0; c < colCount; c += 1) {
      const edge = r === 0 || c === 0 || r === rowCount - 1 || c === colCount - 1
      if (edge) cells.push({ rowNo: r, colNo: c, cellType: 'OBSTACLE', passable: 0 })
    }
  }
  if (mapSpecs[i].type === 'OUTDOOR') {
    cells.push({ rowNo: 1, colNo: 1, cellType: 'WATER', passable: 0, effectDesc: '涨潮时的深水' })
    cells.push({ rowNo: 1, colNo: 2, cellType: 'WATER', passable: 0, effectDesc: '涨潮时的深水' })
    cells.push({ rowNo: rowCount - 3, colNo: colCount - 3, cellType: 'OBSTACLE', passable: 0, moveCost: 2, effectDesc: '倒塌的货箱' })
  } else {
    cells.push({ rowNo: Math.floor(rowCount / 2), colNo: Math.floor(colCount / 2), cellType: 'OBSTACLE', passable: 0, effectDesc: '漏水的木桶' })
    cells.push({ rowNo: rowCount - 3, colNo: colCount - 3, cellType: 'RUINS', passable: 1, moveCost: 2, effectDesc: '塌了一半的石阶' })
  }
  const r = await call('PUT', '/api/maps/' + m.mapId + '/cells', { cells }, shop.token)
  if (!(r.status === 200 && r.json?.code === 0)) log('  地图格写入 ' + m.mapName + '：' + r.status + '/' + JSON.stringify(r.json))
}
const buildings = []
buildings.push(await ensureBuilding(shop.token, TAG + '·渡口客栈', '3×3，底边中部为出入口。', [
  { rowNo: 0, colNo: 0, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 0, colNo: 1, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 0, colNo: 2, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 1, colNo: 0, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 1, colNo: 1, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 1, colNo: 2, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 2, colNo: 0, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 2, colNo: 1, cellType: 'GRASS', passable: 1, moveCost: 1, isEntrance: 1 },
  { rowNo: 2, colNo: 2, cellType: 'GRASS', passable: 1, moveCost: 1 },
]))
buildings.push(await ensureBuilding(shop.token, TAG + '·灯塔钟楼', '3×3，底边中部为出入口。', [
  { rowNo: 0, colNo: 0, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 0, colNo: 1, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 0, colNo: 2, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 1, colNo: 0, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 1, colNo: 1, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 1, colNo: 2, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 2, colNo: 0, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 2, colNo: 1, cellType: 'GRASS', passable: 1, moveCost: 1, isEntrance: 1 },
  { rowNo: 2, colNo: 2, cellType: 'GRASS', passable: 1, moveCost: 1 },
]))
buildings.push(await ensureBuilding(shop.token, TAG + '·码头货栈', '2×3，左上角为出入口。', [
  { rowNo: 0, colNo: 0, cellType: 'GRASS', passable: 1, moveCost: 1, isEntrance: 1 },
  { rowNo: 0, colNo: 1, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 0, colNo: 2, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 1, colNo: 0, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 1, colNo: 1, cellType: 'GRASS', passable: 1, moveCost: 1 },
  { rowNo: 1, colNo: 2, cellType: 'GRASS', passable: 1, moveCost: 1 },
]))
const pl1 = await ensurePlacement(shop.token, maps[0].mapId, buildings[0].buildingId, 2, 3)
const pl2 = await ensurePlacement(shop.token, maps[1].mapId, buildings[1].buildingId, 2, 3)
const pl3 = await ensurePlacement(shop.token, maps[2].mapId, buildings[2].buildingId, 2, 2)
log('地图：' + maps.map((m) => m.mapName).join(' / '))
log('建筑：' + buildings.map((b) => b.buildingName).join(' / '))
log('落位：' + [pl1, pl2, pl3].map((p) => p.mapBuildingId).join(' / '))

step('物品 10 / 天赋 4 / 技能 6 定义')
const defs = {}
defs.sword = await ensureItemDef(shop.token, { itemName: TAG + '·弯刀', itemType: 'WEAPON', armorPart: null, volume: 2, capacity: null, healAmount: 0, weaponDamage: 3, handHoldMode: 'ONE_HAND', firstStrike: 0, attackRange: 1, useRange: 1, effectDesc: '武器伤害 +3', itemDesc: TAG + '·弯刀：单手近战武器。', stackable: 0, isCurrency: 0, effects: [] })
defs.spear = await ensureItemDef(shop.token, { itemName: TAG + '·短矛', itemType: 'WEAPON', armorPart: null, volume: 2, capacity: null, healAmount: 0, weaponDamage: 2, handHoldMode: 'ONE_HAND', firstStrike: 1, attackRange: 2, useRange: 1, effectDesc: '武器伤害 +2，攻击距离 2 格', itemDesc: TAG + '·短矛：可及两格的单手长兵。', stackable: 0, isCurrency: 0, effects: [] })
defs.staff = await ensureItemDef(shop.token, { itemName: TAG + '·木杖', itemType: 'WEAPON', armorPart: null, volume: 2, capacity: null, healAmount: 0, weaponDamage: 1, handHoldMode: 'ONE_HAND', firstStrike: 0, attackRange: 1, useRange: 1, effectDesc: '武器伤害 +1，施法时更稳', itemDesc: TAG + '·木杖：缠着海草的法杖。', stackable: 0, isCurrency: 0, effects: [{ attrCode: 'SPIRIT', numValue: 1 }] })
defs.body = await ensureItemDef(shop.token, { itemName: TAG + '·皮甲', itemType: 'ARMOR', armorPart: 'BODY', volume: 2, capacity: null, healAmount: 0, weaponDamage: 0, handHoldMode: null, firstStrike: 0, attackRange: null, useRange: 1, effectDesc: '体质 +1', itemDesc: TAG + '·皮甲：上身防具。', stackable: 0, isCurrency: 0, effects: [{ attrCode: 'CONSTITUTION', numValue: 1 }] })
defs.head = await ensureItemDef(shop.token, { itemName: TAG + '·皮盔', itemType: 'ARMOR', armorPart: 'HEAD', volume: 1, capacity: null, healAmount: 0, weaponDamage: 0, handHoldMode: null, firstStrike: 0, attackRange: null, useRange: 1, effectDesc: '精神 +1', itemDesc: TAG + '·皮盔：头部防具。', stackable: 0, isCurrency: 0, effects: [{ attrCode: 'SPIRIT', numValue: 1 }] })
defs.leg = await ensureItemDef(shop.token, { itemName: TAG + '·护腿', itemType: 'ARMOR', armorPart: 'LEG', volume: 1, capacity: null, healAmount: 0, weaponDamage: 0, handHoldMode: null, firstStrike: 0, attackRange: null, useRange: 1, effectDesc: '敏捷 +1', itemDesc: TAG + '·护腿：下身防具。', stackable: 0, isCurrency: 0, effects: [{ attrCode: 'AGILITY', numValue: 1 }] })
defs.backpack = await ensureItemDef(shop.token, { itemName: TAG + '·行囊', itemType: 'BACKPACK', armorPart: null, volume: 1, capacity: 20, healAmount: 0, weaponDamage: 0, handHoldMode: null, firstStrike: 0, attackRange: null, useRange: 1, effectDesc: '背包容量 20', itemDesc: TAG + '·行囊：能装下二十格行李。', stackable: 0, isCurrency: 0, effects: [] })
defs.potion = await ensureItemDef(shop.token, { itemName: TAG + '·治疗药水', itemType: 'CONSUMABLE', armorPart: null, volume: 1, capacity: null, healAmount: 5, weaponDamage: 0, handHoldMode: null, firstStrike: 0, attackRange: null, useRange: 1, effectDesc: '恢复 5 点生命', itemDesc: TAG + '·治疗药水：海藻与盐熬的苦药。', stackable: 1, isCurrency: 0, effects: [] })
defs.oil = await ensureItemDef(shop.token, { itemName: TAG + '·火油瓶', itemType: 'CONSUMABLE', armorPart: null, volume: 1, capacity: null, healAmount: 0, weaponDamage: 0, handHoldMode: null, firstStrike: 0, attackRange: null, useRange: 1, effectDesc: '掷出后点燃一格（技能「掷火」的消耗）', itemDesc: TAG + '·火油瓶：封着灯油的陶瓶。', stackable: 1, isCurrency: 0, effects: [] })
defs.coin = await ensureItemDef(shop.token, { itemName: TAG + '·旧铜币', itemType: 'CURRENCY', armorPart: null, volume: 0, capacity: null, healAmount: 0, weaponDamage: 0, handHoldMode: null, firstStrike: 0, attackRange: null, useRange: 1, effectDesc: '雾港通用的旧铜币', itemDesc: TAG + '·旧铜币：边缘磨平的钱币。', stackable: 1, isCurrency: 1, effects: [] })

defs.talentStr = await ensureTalentDef(admin.token, { talentName: TAG + '·天赋·蛮力', talentDesc: '常年搬货练出来的力气。', effectDesc: '力量 +1', firstStrike: 0, effects: [{ attrCode: 'STRENGTH', numValue: 1 }] })
defs.talentAgi = await ensureTalentDef(admin.token, { talentName: TAG + '·天赋·夜眼', talentDesc: '在雾里也能看清十步。', effectDesc: '敏捷 +1', firstStrike: 1, effects: [{ attrCode: 'AGILITY', numValue: 1 }] })
defs.talentCon = await ensureTalentDef(admin.token, { talentName: TAG + '·天赋·铁胃', talentDesc: '生蚝与海草都吃得下。', effectDesc: '体质 +1', firstStrike: 0, effects: [{ attrCode: 'CONSTITUTION', numValue: 1 }] })
defs.talentCha = await ensureTalentDef(admin.token, { talentName: TAG + '·天赋·伶牙', talentDesc: '能把盐说成糖。', effectDesc: '魅力 +1', firstStrike: 0, effects: [{ attrCode: 'CHARM', numValue: 1 }] })

defs.skillSlash = await ensureSkillDef(admin.token, { skillName: TAG + '·技能·横扫', skillDesc: '贴着地面扫出一刀。', skillType: 'ACTIVE', damageValue: 10, effectDesc: '造成 10 点技能伤害', costDesc: '消耗 1 点生命', costs: [{ costType: 'HEALTH', costAmount: 1, amountMode: 'FIXED' }], buffDurationRounds: 0, firstStrike: 0, reviveEffect: 0, useRange: 1, effectRange: 0, rangeType: 'SINGLE', effects: [] })
defs.skillFire = await ensureSkillDef(admin.token, { skillName: TAG + '·技能·掷火', skillDesc: '把灯油泼出去，再点着它。', skillType: 'ACTIVE', damageValue: 10, effectDesc: '造成 10 点技能伤害，作用范围 1 格', costDesc: '消耗 1 个消耗品 + 2 点精神', costs: [{ costType: 'SPIRIT', costAmount: 2, amountMode: 'FIXED' }, { costType: 'ITEM', costAmount: 1, amountMode: 'FIXED', itemType: 'CONSUMABLE' }], buffDurationRounds: 0, firstStrike: 0, reviveEffect: 0, useRange: 3, effectRange: 1, rangeType: 'AREA', effects: [] })
defs.skillCheer = await ensureSkillDef(admin.token, { skillName: TAG + '·技能·鼓舞', skillDesc: '敲响船钟，替同伴定住心神。', skillType: 'ACTIVE', effectDesc: '体质 +2，持续 2 回合', costDesc: '消耗 3 点精神', costs: [{ costType: 'SPIRIT', costAmount: 3, amountMode: 'FIXED' }], buffDurationRounds: 2, firstStrike: 0, reviveEffect: 0, useRange: 3, effectRange: 1, rangeType: 'AREA', effects: [{ attrCode: 'CONSTITUTION', numValue: 2 }] })
defs.skillGuard = await ensureSkillDef(admin.token, { skillName: TAG + '·技能·坚守', skillDesc: '站定时像一堵墙。', skillType: 'PASSIVE', effectDesc: '体质 +1', costs: [], buffDurationRounds: 0, firstStrike: 0, reviveEffect: 0, useRange: 1, effectRange: 0, rangeType: 'SINGLE', effects: [{ attrCode: 'CONSTITUTION', numValue: 1 }] })
defs.skillLight = await ensureSkillDef(admin.token, { skillName: TAG + '·技能·轻身', skillDesc: '踩着栈桥的缝走。', skillType: 'PASSIVE', effectDesc: '敏捷 +1', costs: [], buffDurationRounds: 0, firstStrike: 0, reviveEffect: 0, useRange: 1, effectRange: 0, rangeType: 'SINGLE', effects: [{ attrCode: 'AGILITY', numValue: 1 }] })
defs.skillEye = await ensureSkillDef(admin.token, { skillName: TAG + '·技能·鹰眼', skillDesc: '雾里的轮廓也能辨认。', skillType: 'PASSIVE', effectDesc: '精神 +1', costs: [], buffDurationRounds: 0, firstStrike: 0, reviveEffect: 0, useRange: 1, effectRange: 0, rangeType: 'SINGLE', effects: [{ attrCode: 'SPIRIT', numValue: 1 }] })
log('物品：弯刀 / 短矛 / 木杖 / 皮甲 / 皮盔 / 护腿 / 行囊 / 治疗药水 / 火油瓶 / 旧铜币')
log('天赋：蛮力 / 夜眼 / 铁胃 / 伶牙；技能：横扫 / 掷火 / 鼓舞 / 坚守 / 轻身 / 鹰眼')

step('角色卡：3 NPC + 3 玩家卡')
const races = must(await call('GET', '/api/races', null, shop.token), '读种族')
const professions = must(await call('GET', '/api/professions', null, shop.token), '读职业')
const raceHuman = races.find((r) => r.raceName === '人类') ?? races[0]
const raceElf = races.find((r) => r.raceName === '精灵') ?? races[0]
const raceDwarf = races.find((r) => r.raceName === '矮人') ?? races[0]
const profWarrior = professions.find((p) => p.professionName === '战士') ?? professions[0]
const profRogue = professions.find((p) => p.professionName === '盗贼') ?? professions[0]
const profMage = professions.find((p) => p.professionName === '法师') ?? professions[0]
const aHuman = await raceAttrsOf(shop.token, raceHuman.raceId)
const aElf = await raceAttrsOf(shop.token, raceElf.raceId)
const aDwarf = await raceAttrsOf(shop.token, raceDwarf.raceId)

const npcKeeper = await ensureNpc(shop.token, TAG + '·守夜人·老周', { gender: 'MALE', raceId: raceHuman.raceId, professionId: profWarrior.professionId, background: '守了三十年灯塔，烧起来那晚他不在塔上。', level: 3, ...attrsOf(aHuman, { strength: 4, constitution: 4, spirit: 2, charm: 2 }) })
const npcInn = await ensureNpc(shop.token, TAG + '·客栈掌柜·白姨', { gender: 'FEMALE', raceId: raceHuman.raceId, professionId: profRogue.professionId, background: '渡口所有消息都要经过她那张柜台。', level: 3, ...attrsOf(aHuman, { strength: 2, constitution: 3, spirit: 2, agility: 2, charm: 3 }) })
const npcSpy = await ensureNpc(shop.token, TAG + '·密探·灰羽', { gender: 'FEMALE', raceId: raceElf.raceId, professionId: profMage.professionId, background: '自称是来收账的，账本却比谁都干净。', level: 3, ...attrsOf(aElf, { strength: 1, constitution: 3, spirit: 5, agility: 1, charm: 2 }) })

const pcFerry = await ensurePlayerCard(p1.token, TAG + '·渡口船工', { gender: 'MALE', raceId: raceHuman.raceId, background: '在雾港撑了十年船，认得每一处暗礁。', ...attrsOf(aHuman, { strength: 4, constitution: 3, spirit: 1, charm: 2 }) })
const pcScribe = await ensurePlayerCard(p2.token, TAG + '·抄经人', { gender: 'FEMALE', raceId: raceElf.raceId, background: '替钟楼抄了三年经文，字比人稳。', ...attrsOf(aElf, { constitution: 2, spirit: 5, charm: 3 }) })
const pcBoy = await ensurePlayerCard(p3.token, TAG + '·拾荒少年', { gender: 'MALE', raceId: raceDwarf.raceId, background: '在退潮的石阶上捡到过一枚旧铜币。', ...attrsOf(aDwarf, { strength: 2, constitution: 2, agility: 4, charm: 2 }) })
log('NPC：老周（人类/战士/Lv3）· 白姨（人类/盗贼/Lv3）· 灰羽（精灵/法师/Lv3）')
log('玩家卡：船工（p1）· 抄经人（p2）· 拾荒少年（p3，未入团）')

step('六张卡配齐物品 / 装备 / 天赋 / 技能')
const kitA = { backpack: defs.backpack, weapon: defs.sword, body: defs.body, head: defs.head, leg: defs.leg, potion: defs.potion }
const kitB = { backpack: defs.backpack, weapon: defs.spear, body: defs.body, head: defs.head, leg: defs.leg, potion: defs.oil }
const kitC = { backpack: defs.backpack, weapon: defs.staff, body: defs.body, head: defs.head, leg: defs.leg, potion: defs.potion }
const loadouts = [
  { card: npcKeeper, kind: 'NPC', token: shop.token, kit: { ...kitA, talent1: defs.talentStr, talent2: defs.talentCon, skillActive: defs.skillSlash, skillPassive: defs.skillGuard } },
  { card: npcInn, kind: 'NPC', token: shop.token, kit: { ...kitB, talent1: defs.talentCha, talent2: defs.talentAgi, skillActive: defs.skillFire, skillPassive: defs.skillLight } },
  { card: npcSpy, kind: 'NPC', token: shop.token, kit: { ...kitC, talent1: defs.talentAgi, talent2: defs.talentCon, skillActive: defs.skillCheer, skillPassive: defs.skillEye } },
  { card: pcFerry, kind: 'PLAYER', token: p1.token, playerToken: p1.token, playerUserId: p1.userId, kit: { ...kitA, talent1: defs.talentStr, talent2: defs.talentAgi, skillActive: defs.skillSlash, skillPassive: defs.skillLight } },
  { card: pcScribe, kind: 'PLAYER', token: p2.token, playerToken: p2.token, playerUserId: p2.userId, kit: { ...kitC, talent1: defs.talentCha, talent2: defs.talentCon, skillActive: defs.skillCheer, skillPassive: defs.skillEye } },
  { card: pcBoy, kind: 'PLAYER', token: p3.token, playerToken: p3.token, playerUserId: p3.userId, kit: { ...kitB, talent1: defs.talentAgi, talent2: defs.talentCha, skillActive: defs.skillFire, skillPassive: defs.skillGuard } },
]
for (const l of loadouts) {
  await dressUp({ characterId: l.card.characterId, kind: l.kind, token: l.token, shopToken: shop.token, adminToken: admin.token, playerToken: l.playerToken, playerUserId: l.playerUserId, kit: l.kit })
}
log('六张卡已配齐：每张 6 件物品（4 个装备槽 + 背包 + 消耗品）/ 2 天赋 / 2 技能')

step('战役：2 个玩家 + 4 张战役角色卡')
const campaign = await ensureCampaign(shop.token, CAMPAIGN_NAME, scenario.scenarioId, {
  summary: '全流程演示：两个玩家在雾港第一夜集合，推进到第二章地图，回合与战斗都在进行中。',
  playerLimit: 4,
  startDate: '2026-11-10',
})
await ensureMember(shop.token, campaign.campaignId, p1.userId)
await ensureMember(shop.token, campaign.campaignId, p2.userId)
const ccKeeper = await ensureCampaignCharacter(shop.token, campaign.campaignId, npcKeeper.characterId)
const ccInn = await ensureCampaignCharacter(shop.token, campaign.campaignId, npcInn.characterId)
const ccFerry = await ensureCampaignCharacter(p1.token, campaign.campaignId, pcFerry.characterId)
const ccScribe = await ensureCampaignCharacter(p2.token, campaign.campaignId, pcScribe.characterId)
log('战役 = ' + campaign.campaignId + ' ' + campaign.campaignName + '（成员 2 人，战役角色卡 4 张）')

step('场次 2 场 / 出勤 / 推进到第二章')
let sessionList = await sessionsOf(shop.token, campaign.campaignId)
if (sessionList.length === 0) {
  const s1 = must(await call('POST', '/api/campaigns/' + campaign.campaignId + '/sessions', { plannedStartAt: '2026-11-14T19:00:00', plannedEndAt: '2026-11-14T22:00:00' }, shop.token), '排第一场')
  must(await call('POST', '/api/sessions/' + s1.sessionId + '/start', null, shop.token), '开始第一场')
  must(await call('POST', '/api/sessions/' + s1.sessionId + '/finish', { progressChapterId: chapters[0].chapterId, summary: '第一夜：渡口集合，灯塔失火，队伍决定连夜去后巷。' }, shop.token), '结束第一场')
  must(await call('PUT', '/api/sessions/' + s1.sessionId + '/attendance', { records: [{ userId: p1.userId, status: 'PRESENT' }, { userId: p2.userId, status: 'LATE' }] }, shop.token), '记第一场出勤')
  const s2 = must(await call('POST', '/api/campaigns/' + campaign.campaignId + '/sessions', { plannedStartAt: '2026-11-22T19:00:00', plannedEndAt: '2026-11-22T22:00:00' }, shop.token), '排第二场')
  log('场次：第一场已结束（进度 = 序章·雾中来客，出勤 1 到 / 1 迟到），第二场计划中 ' + s2.sessionId)
  sessionList = await sessionsOf(shop.token, campaign.campaignId)
} else {
  log('场次已存在，跳过场次 / 出勤造数')
}
const chapterNow = must(await call('GET', '/api/campaigns/' + campaign.campaignId, null, shop.token), '读战役')
if (Number(chapterNow.currentChapterNo ?? 1) < 2) {
  must(await call('PUT', '/api/campaigns/' + campaign.campaignId + '/current-chapter', { chapterNo: 2 }, shop.token), '推进到第二章')
  log('战役进度已推进到第 2 章（第一章·灯塔失火）')
} else {
  log('战役进度已在第 ' + chapterNow.currentChapterNo + ' 章')
}

step('进行中战斗：4 名参战者 + 先手')
let battleList = must(await call('GET', '/api/campaigns/' + campaign.campaignId + '/battles', null, shop.token), '读战役战斗')
let battle = (battleList ?? [])[0] ?? null
if (!battle) {
  battle = must(await call('POST', '/api/campaigns/' + campaign.campaignId + '/battles', { mapId: maps[1].mapId }, shop.token), '建战斗')
  for (const cc of [ccKeeper, ccInn, ccFerry, ccScribe]) {
    const r = await call('POST', '/api/battles/' + battle.battleId + '/participants', { campaignCharacterId: cc.campaignCharacterId }, shop.token)
    if (!(r.status === 200 && r.json?.code === 0)) log('  加参战者：' + r.status + '/' + JSON.stringify(r.json))
  }
  const ini = await call('POST', '/api/battles/' + battle.battleId + '/initiative', null, shop.token)
  if (ini.status === 200 && ini.json?.code === 0) log('战斗先手已结算（4 名参战者）')
  else log('  战斗先手：' + ini.status + '/' + JSON.stringify(ini.json))
} else {
  log('战斗已存在，跳过')
}

step('行动顺序结算 + 4 回合行动流水')
const existingActions = must(await call('GET', '/api/campaigns/' + campaign.campaignId + '/actions', null, shop.token), '读行动流水')
if ((existingActions ?? []).length === 0) {
  const settle = await call('POST', '/api/campaigns/' + campaign.campaignId + '/initiative', null, shop.token)
  if (settle.status === 200 && settle.json?.code === 0) log('战役行动顺序已结算（turn_order = 1..4）')
  else log('  结算行动顺序：' + settle.status + '/' + JSON.stringify(settle.json))
  const campChars = await campaignCharacters(shop.token, campaign.campaignId)
  const kindOf = new Map((campChars ?? []).map((c) => [c.campaignCharacterId, c.characterKind]))
  const participantIds = new Set([ccKeeper, ccInn, ccFerry, ccScribe].map((c) => c.campaignCharacterId))
  const lines = ['钟楼的门开着，先别进去。', '灯油味还在，火是刚点的。', '地窖的账本我要带走。', '天快亮了，退潮在即。']
  for (let i = 0; i < lines.length; i += 1) {
    const boardNow = must(await call('GET', '/api/campaigns/' + campaign.campaignId + '/board', null, shop.token), '读战役桌面')
    const actor = boardNow?.currentActorCampaignCharacterId ?? null
    if (!actor || !participantIds.has(actor)) { log('  当前行动者不在参战者里，停止造行动流水'); break }
    const hosting = kindOf.get(actor) === 'PLAYER' ? true : undefined
    const sayR = await call('POST', '/api/campaigns/' + campaign.campaignId + '/actions', { actionType: 'SAY', actorCampaignCharacterId: actor, sayText: lines[i], hosting }, shop.token)
    if (!(sayR.status === 200 && sayR.json?.code === 0)) { log('  SAY：' + sayR.status + '/' + JSON.stringify(sayR.json)); break }
    const endR = await call('POST', '/api/campaigns/' + campaign.campaignId + '/actions', { actionType: 'END_TURN', actorCampaignCharacterId: actor, hosting }, shop.token)
    if (!(endR.status === 200 && endR.json?.code === 0)) { log('  END_TURN：' + endR.status + '/' + JSON.stringify(endR.json)); break }
  }
  log('行动流水：' + (await call('GET', '/api/campaigns/' + campaign.campaignId + '/actions', null, shop.token)).json.data.length + ' 条')
} else {
  log('行动流水已存在（' + existingActions.length + ' 条），跳过')
}

step('四张卡落在第二章地图上')
const map2 = maps[1]
const campCharsFinal = await campaignCharacters(shop.token, campaign.campaignId)
const byName = new Map((campCharsFinal ?? []).map((c) => [c.characterName, c]))
const spots = [
  { name: npcKeeper.characterName, token: shop.token, row: 5, col: 2 },
  { name: npcInn.characterName, token: shop.token, row: 6, col: 2 },
  { name: pcFerry.characterName, token: p1.token, row: 5, col: 6 },
  { name: pcScribe.characterName, token: p2.token, row: 6, col: 6 },
]
for (const spot of spots) {
  const cc = byName.get(spot.name)
  if (!cc) { log('  战役里找不到卡 ' + spot.name); continue }
  await placePosition(spot.token, cc.characterId, map2.mapId, spot.row, spot.col)
}
log('落位：老周(5,2) / 白姨(6,2) / 船工(5,6) / 抄经人(6,6)')

step('核对：只读重读')
const myMaps = must(await call('GET', '/api/maps/mine', null, shop.token), '读地图')
const myBuildings = must(await call('GET', '/api/buildings/mine', null, shop.token), '读建筑')
const chapList = must(await call('GET', '/api/scenarios/' + scenario.scenarioId + '/chapters', null, shop.token), '读章节')
const finalCampaign = must(await call('GET', '/api/campaigns/' + campaign.campaignId, null, shop.token), '读战役')
const finalMembers = must(await call('GET', '/api/campaigns/' + campaign.campaignId + '/members', null, shop.token), '读成员')
const finalChars = await campaignCharacters(shop.token, campaign.campaignId)
const finalSessions = await sessionsOf(shop.token, campaign.campaignId)
const finalActions = must(await call('GET', '/api/campaigns/' + campaign.campaignId + '/actions', null, shop.token), '读行动')
const finalBattles = must(await call('GET', '/api/campaigns/' + campaign.campaignId + '/battles', null, shop.token), '读战斗')
const finalBoard = must(await call('GET', '/api/campaigns/' + campaign.campaignId + '/board', null, shop.token), '读桌面')
const placements1 = must(await call('GET', '/api/maps/' + maps[0].mapId + '/buildings', null, shop.token), '读落位1')
const placements2 = must(await call('GET', '/api/maps/' + maps[1].mapId + '/buildings', null, shop.token), '读落位2')
const placements3 = must(await call('GET', '/api/maps/' + maps[2].mapId + '/buildings', null, shop.token), '读落位3')

const cardRows = []
for (const l of loadouts) {
  const itemsView = must(await call('GET', '/api/characters/' + l.card.characterId + '/items', null, l.token), '读物品')
  const abilityView = must(await call('GET', '/api/characters/' + l.card.characterId + '/abilities', null, l.token), '读能力')
  const items = itemsView?.items ?? []
  const slots = items.map((i) => i.equipSlot).filter(Boolean)
  const talents = abilityView?.talents ?? []
  const skills = abilityView?.skills ?? []
  const equippedSkills = skills.filter((s) => s.status === 'EQUIPPED')
  const missing = REQUIRED_SLOTS.filter((s) => !slots.includes(s))
  cardRows.push({
    name: l.card.characterName,
    kind: l.kind,
    items: items.length,
    slots: slots.join(','),
    talents: talents.length,
    skills: equippedSkills.length + '/' + skills.length,
    ok: items.length >= 4 && missing.length === 0 && talents.length >= 2 && equippedSkills.length >= 1,
  })
}

function table(rows) {
  const head = ['卡名', '类型', '物品', '已装备槽', '天赋', '技能(装配/总)', '判定']
  const body = rows.map((r) => [r.name, r.kind, String(r.items), r.slots || '(无)', String(r.talents), r.skills, r.ok ? 'PASS' : 'FAIL'])
  const widths = head.map((h, i) => Math.max(h.length, ...body.map((row) => row[i].length)))
  const line = (cells) => cells.map((c, i) => c.padEnd(widths[i])).join(' | ')
  log(line(head))
  log(widths.map((w) => '-'.repeat(w)).join('-+-'))
  for (const row of body) log(line(row))
}
table(cardRows)

const checks = {
  '章节 4 章且全部发布': (chapList ?? []).length === 4 && (chapList ?? []).every((c) => c.status === 'PUBLISHED'),
  '地图 4 张': (myMaps ?? []).filter((m) => m.mapName.startsWith(TAG + '·')).length >= 4,
  '建筑 3 个': (myBuildings ?? []).filter((b) => b.buildingName.startsWith(TAG + '·')).length >= 3,
  '落位 3 处': [placements1, placements2, placements3].filter((list) => (list ?? []).length > 0).length === 3,
  '六张卡配齐': cardRows.every((r) => r.ok),
  '战役成员 2 人': (finalMembers ?? []).filter((m) => m.status !== 'REMOVED').length >= 2,
  '战役角色卡 4 张': (finalChars ?? []).length >= 4,
  '场次 2 场': (finalSessions ?? []).length >= 2,
  '已推进到第 2 章': Number(finalCampaign.currentChapterNo ?? 1) >= 2,
  '行动流水 ≥ 8 条': (finalActions ?? []).length >= 8,
  '战斗 1 场': (finalBattles ?? []).length >= 1,
  '桌面有当前行动者': Boolean(finalBoard?.currentActorCampaignCharacterId),
  '回合号 ≥ 2': Number(finalBoard?.roundNo ?? 1) >= 2,
}
for (const [k, v] of Object.entries(checks)) log((v ? 'PASS ' : 'FAIL ') + k)
const failed = Object.entries(checks).filter(([, v]) => !v)

log('\n===== 造数完成 =====')
log('后端：' + base)
log('店家：flow_shop / ' + PASSWORD + '（剧本 / 地图 / 建筑 / NPC 卡 / 战役）')
log('玩家一：flow_p1 / ' + PASSWORD + '（玩家卡「渡口船工」）')
log('玩家二：flow_p2 / ' + PASSWORD + '（玩家卡「抄经人」）')
log('玩家三：flow_p3 / ' + PASSWORD + '（玩家卡「拾荒少年」，未入团）')
log('管理员：admin / ' + ADMIN_PASSWORD + '（天赋 / 技能定义维护）')
log('\n建议验收路径（前端 5173）：')
log('  店家 flow_shop → /scenarios（4 章剧本「' + SCENARIO_NAME + '」）→ /maps（4 张地图，含落位建筑）')
log('  店家 flow_shop → /npcs（3 张 NPC 卡）→ /campaigns（「' + CAMPAIGN_NAME + '」进行中）')
log('  战役桌面 → 地图 = 灯塔后巷，4 张卡有站位、有当前行动者、回合 2')
log('  玩家 flow_p1 / flow_p2 → /my-campaigns（在途战役 + 出勤记录）')
if (failed.length > 0) {
  log('\n核对未通过：' + failed.map(([k]) => k).join('；'))
  process.exitCode = 1
} else {
  log('\n核对通过：' + Object.keys(checks).length + '/' + Object.keys(checks).length)
}
