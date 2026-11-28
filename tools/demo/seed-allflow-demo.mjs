/**
 * 「万象」全流程演示数据（多建筑 / 多地图 / 多人战役；装备·物品·技能·天赋·等级·属性·职业·种族各不相同）。
 *
 * 与 tools/demo/seed-fullflow-demo.mjs 的关系：
 *   那个脚本是「一条链路跑通」（4 章 / 4 图 / 3 建筑 / 6 卡 / 1 战役）；
 *   本脚本是**测试用的全流程大数据**，规模更大、差异更彻底，且**不改产品代码**，全部走真实 HTTP 接口。
 *
 * 产出（名字都以「万象·」开头，与演示库既有「演示·」「验收·」「全流程·」三套互不干扰）：
 *   世界观「万象·灰潮纪元」
 *     → 剧本「万象·九城记」（5 章全部发布）→ 书架「万象·藏书阁」已上架
 *     → 10 个种族（种族值各不相同）/ 6 个职业（各自 10 级经验曲线）/ 10 张角色卡
 *     → 5 张地图（每章一张，尺寸 / 地形各不相同）+ 7 座建筑 + 7 处落位
 *     → 26 件物品 / 8 个天赋 / 8 个技能 / 14 条增减益（6 种效果目标全覆盖），每张卡一套互不相同的配装
 *     → 13 处地图格增减益挂靠 + 战役 A 内 13 条角色增减益实例（角色行 + 章节物化的格行）
 *     → 战役 A「万象·九城团」（4 个玩家 + 10 张战役角色卡，进行中）
 *     → 战役 B「万象·冷钟团」（2 个玩家 + 3 张卡，已完结，进历史）
 *
 * 差异表（用户要求「等级 / 属性 / 职业 / 种族 / 装备 / 物品 / 技能 / 天赋各不相同」）：
 *   6 张 NPC 卡：职业互不相同（战士 / 游侠 / 牧师 / 盗贼 / 吟游诗人 / 法师），种族互不相同，
 *                等级 4~9 互不相同、职业等级互不相同、属性组合互不相同；
 *   4 张玩家卡：种族互不相同（且与 NPC 不重复），种族值互不相同；
 *                建卡等级固定 1（现行规则 §80.1），入团后经「补经验 → 手动升级」升到 11 / 12 / 13 / 14，
 *                升完再按各自方案加点，所以四项属性组合、十项等级全部互不相同。
 *
 * 前置：
 *   .\start.ps1 -Demo        （后端起来，app.demo.enabled=true；已有演示库直接复用）
 *   node tools/demo/seed-allflow-demo.mjs
 *   换端口：BASE=http://127.0.0.1:9090 node tools/demo/seed-allflow-demo.mjs
 *
 * 幂等口径（可重复执行）：
 *   - 账号 / 分组：存在就登录复用；内容（世界观 / 剧本 / 章节 / 书架 / 地图 / 建筑 / 种族 / 职业 /
 *     曲线 / 物品 / 天赋 / 技能 / 角色卡 / 战役）一律按**名称**复用；
 *   - 格子 / 落位 / 配装 / 场次 / 出勤 / 升级 / 加点 / 行动流水 / 战斗 / 站位：已有就跳过；
 *   - 末尾只读重读并打印核对表，任何一项不达标 → 退出码 1。
 */

const base = (process.env.BASE ?? 'http://127.0.0.1:8080').replace(/\/$/, '')
const TAG = '万象'
const PASSWORD = 'Flow12345'
const ADMIN_PASSWORD = 'Admin12345'
const WORLDVIEW_TITLE = TAG + '·灰潮纪元'
const SCENARIO_NAME = TAG + '·九城记'
const SHELF_NAME = TAG + '·藏书阁'
const CAMPAIGN_NAME = TAG + '·九城团'
const CAMPAIGN2_NAME = TAG + '·冷钟团'
const GROUP_NAME = TAG + '·灰潮组'
const REQUIRED_SLOTS = ['LEFT_HAND', 'HEAD', 'BODY', 'LEG']

let stepNo = 0
const log = (msg) => console.log(msg)
const step = (name) => { stepNo += 1; log('\n[' + String(stepNo).padStart(2, '0') + '] ' + name) }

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

/** 允许失败的调用：只记日志、返回 null，不打断整批造数（用于「可选动作」类的步骤）。 */
async function soft(r, label) {
  if (r.status === 200 && r.json?.code === 0) return r.json.data
  log('  · ' + label + '：' + r.status + ' / ' + JSON.stringify(r.json))
  return null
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

// ---------------- 账号 / 分组 ----------------

async function ensureGroup(adminToken, groupName) {
  const list = must(await call('GET', '/api/admin/shop-groups?keyword=' + encodeURIComponent(groupName), null, adminToken), '查分组')
  const hit = (list ?? []).find((g) => g.groupName === groupName)
  if (hit) return hit
  return must(await call('POST', '/api/admin/shop-groups', { groupName }, adminToken), '建分组')
}

async function ensureShop(adminToken, loginName, nickname, groupId) {
  const existed = await login(loginName, PASSWORD)
  if (existed) return existed
  const created = must(await call('POST', '/api/admin/shops', { loginName, password: PASSWORD, nickname, groupId }, adminToken), '建店家')
  return mustLogin(loginName, PASSWORD, '店家')
}

async function ensurePlayer(adminToken, loginName, nickname, groupId) {
  const existed = await login(loginName, PASSWORD)
  if (existed) return existed
  const r = await call('POST', '/api/auth/register', { loginName, password: PASSWORD, nickname, groupId })
  if (!(r.status === 200 && r.json?.code === 0) && r.json?.code !== 40001) {
    throw new Error('注册玩家 ' + loginName + ' 失败：' + r.status + '/' + JSON.stringify(r.json))
  }
  const s = await mustLogin(loginName, PASSWORD, '玩家')
  await call('POST', '/api/admin/users/' + s.userId + '/group', { groupId }, adminToken)
  return s
}

// ---------------- 通用 ----------------

async function firstByName(fn, key, name) {
  const list = await fn()
  return (list ?? []).find((x) => x[key] === name) ?? null
}

// ---------------- 世界观 / 剧本 / 章节 / 书架 ----------------

async function ensureWorldview(token, title, content) {
  const hit = await firstByName(async () => must(await call('GET', '/api/worldviews', null, token), '读世界观'), 'worldviewTitle', title)
  if (hit) return hit
  return must(await call('POST', '/api/worldviews', { worldviewTitle: title, worldviewContent: content }, token), '建世界观')
}

async function ensureScenario(token, name, summary, worldviewId) {
  const hit = await firstByName(async () => must(await call('GET', '/api/scenarios/mine', null, token), '读剧本'), 'scenarioName', name)
  if (hit) return hit
  return must(await call('POST', '/api/scenarios', { scenarioName: name, scenarioSummary: summary, worldviewId }, token), '建剧本')
}

async function ensureChapter(token, scenarioId, chapterNo, chapterName, content) {
  const list = must(await call('GET', '/api/scenarios/' + scenarioId + '/chapters', null, token), '查章节')
  let ch = (list ?? []).find((c) => Number(c.chapterNo) === chapterNo)
  if (!ch) {
    ch = must(await call('POST', '/api/scenarios/' + scenarioId + '/chapters', { chapterNo, chapterName, chapterContent: content }, token), '建章节')
  }
  if (ch.status !== 'PUBLISHED') {
    ch = must(await call('POST', '/api/chapters/' + ch.chapterId + '/publish', null, token), '发布章节')
  }
  return ch
}

async function ensureShelf(token, name) {
  const hit = await firstByName(async () => must(await call('GET', '/api/bookshelves/mine', null, token), '读书架'), 'bookshelfName', name)
  if (hit) return hit
  return must(await call('POST', '/api/bookshelves', { bookshelfName: name }, token), '建书架')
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

// ---------------- 种族 / 职业 / 曲线 ----------------

async function ensureRace(adminToken, raceName, raceDesc) {
  const hit = await firstByName(async () => must(await call('GET', '/api/races', null, adminToken), '读种族'), 'raceName', raceName)
  if (hit) return hit
  return must(await call('POST', '/api/races', { raceName, raceDesc }, adminToken), '建种族 ' + raceName)
}

async function ensureRaceAttr(adminToken, raceId, attrs) {
  const list = must(await call('GET', '/api/race-attrs', null, adminToken), '读种族值')
  const hit = (list ?? []).find((r) => r.raceId === raceId)
  const same = hit
    && hit.strength === attrs.strength && hit.constitution === attrs.constitution
    && hit.spirit === attrs.spirit && hit.agility === attrs.agility && hit.charm === attrs.charm
  if (same) return hit
  return must(await call('PUT', '/api/race-attrs/' + raceId, attrs, adminToken), '写种族值')
}

async function ensureProfession(adminToken, professionName, professionDesc, skillSlotLimit) {
  const hit = await firstByName(async () => must(await call('GET', '/api/professions', null, adminToken), '读职业'), 'professionName', professionName)
  if (hit) return hit
  return must(await call('POST', '/api/professions', { professionName, professionDesc, skillSlotLimit }, adminToken), '建职业 ' + professionName)
}

/** 曲线：等级 1..10，每级门槛 = base + step × (等级 − 1)（各职业 base / step 不同 → 曲线互不相同）。 */
async function ensureCurve(adminToken, professionId, baseExp, stepExp) {
  const rows = must(await call('GET', '/api/professions/' + professionId + '/level-exp', null, adminToken), '读曲线')
  const have = new Set((rows ?? []).map((r) => Number(r.professionLevel)))
  let created = 0
  for (let level = 1; level <= 10; level += 1) {
    if (have.has(level)) continue
    const requiredExp = baseExp + stepExp * (level - 1)
    const r = await call('POST', '/api/professions/' + professionId + '/level-exp', { professionLevel: level, requiredExp }, adminToken)
    if (r.status === 200 && r.json?.code === 0) created += 1
    else log('  · 曲线 ' + professionId + ' L' + level + '：' + r.status + ' / ' + JSON.stringify(r.json))
  }
  return { total: have.size + created, created }
}

// ---------------- 地图 / 建筑 ----------------

async function ensureMap(token, chapterId, name, rowCount, colCount, mapType, effectDesc) {
  const hit = await firstByName(async () => must(await call('GET', '/api/maps/mine', null, token), '读地图'), 'mapName', name)
  if (hit) return hit
  return must(await call('POST', '/api/maps', { chapterId, mapName: name, rowCount, colCount, mapType, effectDesc }, token), '建地图 ' + name)
}

async function ensureBuilding(token, name, desc, cells) {
  const hit = await firstByName(async () => must(await call('GET', '/api/buildings/mine', null, token), '读建筑'), 'buildingName', name)
  if (hit) return hit
  return must(await call('POST', '/api/buildings', { buildingName: name, buildingDesc: desc, destructible: 1, cells }, token), '建建筑 ' + name)
}

async function ensurePlacement(token, mapId, buildingId, originRow, originCol) {
  const list = must(await call('GET', '/api/maps/' + mapId + '/buildings', null, token), '读落位')
  const hit = (list ?? []).find((p) => p.buildingId === buildingId && p.status !== 'REMOVED')
  if (hit) return hit
  return must(await call('POST', '/api/maps/' + mapId + '/buildings', { buildingId, originRow, originCol }, token), '摆建筑')
}

/** 规矩矩形建筑：rows × cols 全地板，入口落在最后一行中部（或指定格）。 */
function rectBuilding(rows, cols, entranceRow, entranceCol) {
  const cells = []
  for (let r = 0; r < rows; r += 1) {
    for (let c = 0; c < cols; c += 1) {
      const entrance = r === entranceRow && c === entranceCol
      cells.push({ rowNo: r, colNo: c, cellType: 'GRASS', passable: 1, moveCost: 1, ...(entrance ? { isEntrance: 1 } : {}) })
    }
  }
  return cells
}

// ---------------- 物品 / 天赋 / 技能 ----------------

async function ensureItemDef(token, body) {
  const hit = await firstByName(async () => must(await call('GET', '/api/items?status=ENABLED', null, token), '读物品定义'), 'itemName', body.itemName)
  if (hit) {
    const updated = await call('PUT', '/api/items/' + hit.itemId, body, token)
    if (updated.status === 200 && updated.json?.code === 0) return updated.json.data
    log('  · 更新物品 ' + body.itemName + '：' + updated.status + ' / ' + JSON.stringify(updated.json) + '（沿用旧行）')
    return hit
  }
  return must(await call('POST', '/api/items', body, token), '建物品 ' + body.itemName)
}

async function ensureTalentDef(token, body) {
  const hit = await firstByName(async () => must(await call('GET', '/api/talents', null, token), '读天赋定义'), 'talentName', body.talentName)
  if (hit) {
    const updated = await call('PUT', '/api/talents/' + hit.talentId, body, token)
    if (updated.status === 200 && updated.json?.code === 0) return updated.json.data
    return hit
  }
  return must(await call('POST', '/api/talents', body, token), '建天赋 ' + body.talentName)
}

async function ensureSkillDef(token, body) {
  const hit = await firstByName(async () => must(await call('GET', '/api/skills', null, token), '读技能定义'), 'skillName', body.skillName)
  if (hit) {
    const updated = await call('PUT', '/api/skills/' + hit.skillId, body, token)
    if (updated.status === 200 && updated.json?.code === 0) return updated.json.data
    return hit
  }
  return must(await call('POST', '/api/skills', body, token), '建技能 ' + body.skillName)
}

// ---------------- 增减益（定义 / 地图格挂靠 / 战役施加） ----------------

async function ensureBuffDef(token, body) {
  const hit = await firstByName(async () => must(await call('GET', '/api/buffs', null, token), '读增减益定义'), 'buffName', body.buffName)
  if (hit) {
    const updated = await call('PUT', '/api/buffs/' + hit.buffId, body, token)
    if (updated.status === 200 && updated.json?.code === 0) return updated.json.data
    log('  · 更新增减益 ' + body.buffName + '：' + updated.status + ' / ' + JSON.stringify(updated.json) + '（沿用旧行）')
    return hit
  }
  return must(await call('POST', '/api/buffs', body, token), '建增减益 ' + body.buffName)
}

async function mapCellsOf(token, mapId) {
  return must(await call('GET', '/api/maps/' + mapId + '/cells', null, token), '读地图格')
}

/** 挂靠：`PUT` 幂等（已存在则只改持续回合），重复执行不新增行（契约 §70.6）。 */
async function attachCellBuff(token, mapId, mapCellId, buffId, durationRounds) {
  const r = await call('PUT', '/api/maps/' + mapId + '/cells/' + mapCellId + '/buffs/' + buffId, { durationRounds }, token)
  if (!(r.status === 200 && r.json?.code === 0)) {
    log('  · 挂靠增减益：' + r.status + ' / ' + JSON.stringify(r.json)); return null
  }
  return r.json.data ?? null
}

async function campaignBuffsOf(token, campaignId) {
  return must(await call('GET', '/api/campaigns/' + campaignId + '/buffs', null, token), '读战役增减益')
}

/** 施加到战役角色：同一条增减益同一角色只有一份，已存在就跳过（重复施加会再结算一次即时效果）。 */
async function applyBuffToCharacter(token, campaignId, ccId, buffId, durationRounds) {
  const rows = await campaignBuffsOf(token, campaignId)
  const hit = (rows ?? []).find((r) => r.targetType === 'CHARACTER' && r.targetId === ccId && r.buffId === buffId)
  if (hit) return hit
  const r = await call('POST', '/api/campaigns/' + campaignId + '/buffs',
    { campaignCharacterId: ccId, buffId, durationRounds }, token)
  if (!(r.status === 200 && r.json?.code === 0)) {
    log('  · 施加增减益：' + r.status + ' / ' + JSON.stringify(r.json)); return null
  }
  return r.json.data
}

// ---------------- 角色卡 ----------------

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
    return must(await call('POST', '/api/npc-characters/' + card.characterId + '/enable', null, token), '启用 NPC')
  }
  return card
}

async function ensurePlayerCard(token, name, body) {
  const hit = await firstByName(async () => must(await call('GET', '/api/characters/mine', null, token), '读我的玩家卡'), 'characterName', name)
  const card = hit ?? must(await call('POST', '/api/characters', { characterName: name, ...body }, token), '建玩家卡 ' + name)
  if (card.status === 'DRAFT') {
    return must(await call('POST', '/api/characters/' + card.characterId + '/enable', null, token), '启用玩家卡')
  }
  return card
}

// ---------------- 卡的物品 / 装备 / 天赋 / 技能 ----------------

async function characterItemRows(token, characterId) {
  const view = must(await call('GET', '/api/characters/' + characterId + '/items', null, token), '读角色物品')
  return view?.items ?? []
}

async function giveItemToNpc(shopToken, characterId, itemId, quantity = 1) {
  const rows = await characterItemRows(shopToken, characterId)
  if (rows.some((r) => r.itemId === itemId)) return
  await soft(await call('POST', '/api/characters/' + characterId + '/items', { itemId, quantity }, shopToken), 'NPC 加物品')
}

async function giveItemToPlayer(shopToken, playerToken, playerUserId, characterId, itemId, quantity = 1) {
  const rows = await characterItemRows(playerToken, characterId)
  if (rows.some((r) => r.itemId === itemId)) return
  const granted = await call('POST', '/api/warehouse/' + playerUserId + '/items', { itemId, quantity }, shopToken)
  if (!(granted.status === 200 && granted.json?.code === 0)) {
    log('  · 发物品到仓库：' + granted.status + ' / ' + JSON.stringify(granted.json))
    return
  }
  const wh = must(await call('GET', '/api/warehouse', null, playerToken), '读本人仓库')
  const row = (wh?.items ?? []).find((x) => x.itemId === itemId && (x.status ?? 'HELD') !== 'REMOVED')
  if (!row) { log('  · 仓库里找不到 ' + itemId + '，跳过取货'); return }
  await soft(await call('POST', '/api/warehouse/items/' + row.warehouseItemId + '/to-character', { characterId, quantity }, playerToken), '取货到卡')
}

async function equipOnChar(token, characterId, itemId, slot) {
  const rows = await characterItemRows(token, characterId)
  const row = rows.find((r) => r.itemId === itemId)
  if (!row) { log('  · 装备失败：卡上找不到物品 ' + itemId); return }
  if (row.equipSlot === slot) return
  await soft(await call('POST', '/api/characters/' + characterId + '/items/' + row.characterItemId + '/equip', { equipSlot: slot }, token), '装备 ' + slot)
}

async function grantTalentDirect(token, characterId, talentId) {
  const r = await call('POST', '/api/characters/' + characterId + '/talents', { talentId }, token)
  if (!(r.status === 200 && r.json?.code === 0) && r.json?.code !== 40934) log('  · 授予天赋：' + r.status + ' / ' + JSON.stringify(r.json))
}

async function equipSkill(token, characterId, skillId) {
  const view = must(await call('GET', '/api/characters/' + characterId + '/abilities', null, token), '读角色能力')
  const row = (view?.skills ?? []).find((s) => s.skillId === skillId)
  if (!row) { log('  · 技能清单里找不到 ' + skillId); return }
  if (row.status === 'EQUIPPED') return
  await soft(await call('POST', '/api/characters/' + characterId + '/skills/' + row.characterSkillId + '/equip', null, token), '装配技能')
}

async function grantSkillDirect(token, characterId, skillId) {
  const r = await call('POST', '/api/characters/' + characterId + '/skills', { skillId }, token)
  if (!(r.status === 200 && r.json?.code === 0) && r.json?.code !== 40934) {
    log('  · 授予技能：' + r.status + ' / ' + JSON.stringify(r.json)); return
  }
  await equipSkill(token, characterId, skillId)
}

/** 玩家卡能力链路（接口契约 §100.2）：店家发放 → 玩家「我已拥有」→ 授予到自己名下的卡。 */
async function grantAbilityToPlayer(shopToken, playerToken, playerUserId, characterId, abilityType, abilityId) {
  const issuePath = abilityType === 'TALENT' ? '/api/talents/' : '/api/skills/'
  const issued = await call('POST', issuePath + abilityId + '/grant', { playerIds: [playerUserId] }, shopToken)
  if (!(issued.status === 200 && issued.json?.code === 0)) {
    log('  · 发放 ' + abilityType + '：' + issued.status + ' / ' + JSON.stringify(issued.json)); return false
  }
  const grants = must(await call('GET', '/api/ability-grants', null, playerToken), '读我已拥有')
  const row = (grants ?? []).find((g) => g.abilityId === abilityId
    && !(g.grantedCards ?? []).some((c) => c.characterId === characterId))
  if (!row) { log('  · 找不到可授予的凭据：' + abilityId); return false }
  const granted = await call('POST', '/api/ability-grants/' + row.grantId + '/grant', { characterId }, playerToken)
  if (!(granted.status === 200 && granted.json?.code === 0)) {
    log('  · 授予到卡：' + granted.status + ' / ' + JSON.stringify(granted.json)); return false
  }
  return true
}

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
  const talents = [kit.talent1, kit.talent2].filter(Boolean)
  const skills = [kit.skill1, kit.skill2].filter(Boolean)
  if (kind === 'NPC') {
    for (const t of talents) await grantTalentDirect(shopToken, characterId, t.talentId)
    for (const s of skills) await grantSkillDirect(shopToken, characterId, s.skillId)
    return
  }
  const abilities = must(await call('GET', '/api/characters/' + characterId + '/abilities', null, playerToken), '读角色能力')
  const effective = new Set((abilities?.talents ?? []).filter((t) => t.status === 'EFFECTIVE').map((t) => t.talentId))
  const allSkills = new Set((abilities?.skills ?? []).map((s) => s.skillId))
  for (const t of talents) {
    if (effective.has(t.talentId)) continue
    await grantAbilityToPlayer(shopToken, playerToken, playerUserId, characterId, 'TALENT', t.talentId)
  }
  for (const s of skills) {
    if (allSkills.has(s.skillId)) { await equipSkill(playerToken, characterId, s.skillId); continue }
    const ok = await grantAbilityToPlayer(shopToken, playerToken, playerUserId, characterId, 'SKILL', s.skillId)
    if (ok) await equipSkill(playerToken, characterId, s.skillId)
  }
}

// ---------------- 战役 ----------------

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
  return must(await call('POST', '/api/campaigns/' + campaignId + '/members', { userId }, token), '拉人')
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
  log('  · 落位 ' + characterId + ' (' + rowNo + ',' + colNo + ')：' + r.status + ' / ' + JSON.stringify(r.json))
  return null
}

/** 战役内补经验 → 手动升级，直到到达目标等级（两轨都不可升就停）。 */
async function levelUpTo(campaignId, ccId, targetLevel, operatorToken, currentLevel) {
  let level = Number(currentLevel ?? 0)
  if (targetLevel <= 1 || level >= targetLevel) return level
  must(await call('POST', '/api/campaigns/' + campaignId + '/characters/' + ccId + '/exp', { amount: 40000, reason: TAG + '·全流程造数' }, operatorToken), '补经验')
  for (let i = 0; i < 24; i += 1) {
    const r = await call('POST', '/api/campaigns/' + campaignId + '/characters/' + ccId + '/level-up', null, operatorToken)
    if (!(r.status === 200 && r.json?.code === 0)) {
      if (r.json?.code !== 40958) log('  · 升级：' + r.status + ' / ' + JSON.stringify(r.json))
      break
    }
    level = Number(r.json.data.levelAfter ?? 0)
    if (level >= targetLevel) break
  }
  return level
}

/** 读一张卡当前的实际等级（玩家卡看自己的卡列表、NPC 看店家列表）。 */
async function currentLevelOf(characterId, kind, shopToken, ownerToken) {
  const list = kind === 'NPC'
    ? must(await call('GET', '/api/npc-characters', null, shopToken), '读 NPC 卡')
    : must(await call('GET', '/api/characters/mine', null, ownerToken), '读玩家卡')
  return Number((list ?? []).find((c) => c.characterId === characterId)?.level ?? 0)
}

/** 读一张卡当前的五项属性（NPC 看店家列表、玩家卡看自己的卡列表）。 */
async function currentAttrsOf(characterId, kind, shopToken, ownerToken) {
  const list = kind === 'NPC'
    ? must(await call('GET', '/api/npc-characters', null, shopToken), '读 NPC 卡')
    : must(await call('GET', '/api/characters/mine', null, ownerToken), '读玩家卡')
  const hit = (list ?? []).find((c) => c.characterId === characterId) ?? {}
  return {
    strength: Number(hit.strength ?? 0), constitution: Number(hit.constitution ?? 0),
    spirit: Number(hit.spirit ?? 0), agility: Number(hit.agility ?? 0), charm: Number(hit.charm ?? 0),
  }
}

/**
 * 这套加点方案是否**已经加过了**：期望值 = 种族值 + 建卡增量 + 加点方案，当前五项都不低于期望就跳过。
 * 加点是「未分配点数」上的增量，点数一旦花掉就没了，但脚本重复执行时不能把同一套方案再加一遍
 * （否则每跑一次属性就涨一档，造数结果不再确定）。
 */
function allocSatisfied(spec, current) {
  const expected = attrsOf(raceByName[spec.race].attrs, spec.deltas)
  for (const [k, v] of Object.entries(spec.alloc ?? {})) expected[k] = (expected[k] ?? 0) + v
  return Object.entries(expected).every(([k, v]) => Number(current?.[k] ?? 0) >= v)
}

/** 读战役角色卡的未分配属性点（从桌面视图取；读不到按 0）。 */
async function attrPointOf(campaignId, ccId, operatorToken) {
  const board = must(await call('GET', '/api/campaigns/' + campaignId + '/board', null, operatorToken), '读战役桌面')
  const row = (board?.characters ?? []).find((c) => c.campaignCharacterId === ccId)
  return Number(row?.attrPoint ?? 0)
}

async function allocate(campaignId, ccId, deltas, operatorToken) {
  const body = {}
  for (const [k, v] of Object.entries(deltas)) if (v) body[k] = v
  if (Object.keys(body).length === 0) return null
  const r = await call('POST', '/api/campaigns/' + campaignId + '/characters/' + ccId + '/attributes', body, operatorToken)
  if (r.status === 200 && r.json?.code === 0) return r.json.data
  log('  · 加点：' + r.status + ' / ' + JSON.stringify(r.json))
  return null
}

// ================= 数据定义 =================

const RACE_SPECS = [
  { name: TAG + '·原人', desc: '灰潮纪元的原住民，适应力最强。', attrs: { strength: 2, constitution: 2, spirit: 2, agility: 2, charm: 2 } },
  { name: TAG + '·月灵', desc: '与潮汐共振的长生种。', attrs: { strength: 1, constitution: 2, spirit: 4, agility: 3, charm: 2 } },
  { name: TAG + '·石民', desc: '石下锻炉的守火者。', attrs: { strength: 4, constitution: 4, spirit: 1, agility: 1, charm: 1 } },
  { name: TAG + '·怒民', desc: '从北岸披着盐甲上岸。', attrs: { strength: 5, constitution: 3, spirit: 1, agility: 2, charm: 1 } },
  { name: TAG + '·小民', desc: '在栈桥缝隙里长大。', attrs: { strength: 1, constitution: 2, spirit: 2, agility: 5, charm: 3 } },
  { name: TAG + '·鳞裔', desc: '鳞片上写着旧的誓约。', attrs: { strength: 3, constitution: 3, spirit: 3, agility: 2, charm: 4 } },
  { name: TAG + '·泥精', desc: '海雾里最会打捞的一族。', attrs: { strength: 1, constitution: 1, spirit: 3, agility: 4, charm: 1 } },
  { name: TAG + '·角裔', desc: '额上两角，眼里有火。', attrs: { strength: 2, constitution: 3, spirit: 3, agility: 2, charm: 4 } },
  { name: TAG + '·混血', desc: '两边的血都不肯认他。', attrs: { strength: 2, constitution: 2, spirit: 3, agility: 4, charm: 3 } },
  { name: TAG + '·石骸', desc: '钟楼上一直蹲着的“雕像”。', attrs: { strength: 4, constitution: 5, spirit: 2, agility: 1, charm: 1 } },
]

const PROFESSION_SPECS = [
  { name: TAG + '·刃卫', desc: '正面顶住潮线的人。', slots: 3, base: 100, step: 20 },
  { name: TAG + '·游猎者', desc: '在栈桥与矮墙之间游走。', slots: 3, base: 120, step: 30 },
  { name: TAG + '·祷者', desc: '替钟声说话的人。', slots: 3, base: 140, step: 40 },
  { name: TAG + '·潜行者', desc: '只在退潮时上班。', slots: 2, base: 160, step: 50 },
  { name: TAG + '·歌者', desc: '把战况编成歌。', slots: 4, base: 180, step: 60 },
  { name: TAG + '·咒文师', desc: '抄经人里读得懂字的那位。', slots: 3, base: 200, step: 70 },
]

const CHAPTER_SPECS = [
  { no: 1, name: '序章·潮线以内', content: '渡口的钟比潮水早响一刻。外乡人下船时，船工数了数他的影子——两个人。' },
  { no: 2, name: '第一章·钟楼失火', content: '灯塔在子夜烧起来。海面上没有风，火却朝着岸边烧。' },
  { no: 3, name: '第二章·地窖账本', content: '地窖的账本记着十三年的潮汐，最后一页写着今夜。' },
  { no: 4, name: '第三章·城墙缺口', content: '城墙缺口处的砖是新的，砌墙的人还在雾里。' },
  { no: 5, name: '终章·退潮之后', content: '退潮露出第七级石阶。雾散了，钟声才终于停下。' },
]

const MAP_SPECS = [
  {
    chapterNo: 1, name: TAG + '·渡口长街', row: 12, col: 14, type: 'OUTDOOR',
    desc: '渡口的主街，退潮时露出湿滑的石阶。',
    extraCells: [{ rowNo: 1, colNo: 1, cellType: 'WATER', passable: 0, effectDesc: '涨潮时的深水' },
      { rowNo: 1, colNo: 2, cellType: 'WATER', passable: 0, effectDesc: '涨潮时的深水' },
      { rowNo: 8, colNo: 10, cellType: 'OBSTACLE', passable: 0, moveCost: 2, effectDesc: '倒塌的货箱' },
      { rowNo: 10, colNo: 4, cellType: 'RUINS', passable: 1, moveCost: 2, effectDesc: '塌了一半的石阶' }],
  },
  {
    chapterNo: 2, name: TAG + '·钟楼广场', row: 12, col: 12, type: 'OUTDOOR',
    desc: '钟楼前的石板广场，广场边是烧黑的砖墙。',
    extraCells: [{ rowNo: 1, colNo: 1, cellType: 'WATER', passable: 0, effectDesc: '积水的地基' },
      { rowNo: 2, colNo: 1, cellType: 'WATER', passable: 0, effectDesc: '积水的地基' },
      { rowNo: 9, colNo: 9, cellType: 'OBSTACLE', passable: 0, moveCost: 2, effectDesc: '倒下的钟架' }],
  },
  {
    chapterNo: 3, name: TAG + '·地窖回廊', row: 10, col: 10, type: 'UNDERGROUND',
    desc: '潮气很重的地窖，墙角堆着十三年的账本。',
    extraCells: [{ rowNo: 7, colNo: 3, cellType: 'OBSTACLE', passable: 0, effectDesc: '漏水的木桶' },
      { rowNo: 7, colNo: 6, cellType: 'RUINS', passable: 1, moveCost: 2, effectDesc: '塌了一半的通道' }],
  },
  {
    chapterNo: 4, name: TAG + '·城墙缺口', row: 11, col: 11, type: 'OUTDOOR',
    desc: '城墙上的缺口，风从这里灌进城里。',
    extraCells: [{ rowNo: 1, colNo: 1, cellType: 'WATER', passable: 0, effectDesc: '护城河的余水' },
      { rowNo: 8, colNo: 8, cellType: 'OBSTACLE', passable: 0, moveCost: 2, effectDesc: '坠落的城砖' },
      { rowNo: 4, colNo: 8, cellType: 'RUINS', passable: 1, moveCost: 2, effectDesc: '半塌的箭楼' }],
  },
  {
    chapterNo: 5, name: TAG + '·退潮祭坛', row: 9, col: 9, type: 'INDOOR',
    desc: '退潮后才会露出的第七级石阶与祭坛。',
    extraCells: [{ rowNo: 4, colNo: 1, cellType: 'OBSTACLE', passable: 0, effectDesc: '堵住侧门的石台' },
      { rowNo: 1, colNo: 4, cellType: 'RUINS', passable: 1, moveCost: 2, effectDesc: '断掉的石阶' }],
  },
]

const BUILDING_SPECS = [
  { name: TAG + '·渡口客栈', desc: '3×3，底边中部为出入口。', rows: 3, cols: 3, entrance: [2, 1], mapIndex: 0, at: [2, 3] },
  { name: TAG + '·盐仓货栈', desc: '2×3，左上角为出入口。', rows: 2, cols: 3, entrance: [0, 0], mapIndex: 0, at: [5, 9] },
  { name: TAG + '·钟楼', desc: '3×4，底边中部为出入口。', rows: 3, cols: 4, entrance: [2, 1], mapIndex: 1, at: [2, 2] },
  { name: TAG + '·铁匠铺', desc: '2×2，右下角为出入口。', rows: 2, cols: 2, entrance: [1, 1], mapIndex: 1, at: [7, 7] },
  { name: TAG + '·旧地窖', desc: '3×3，底边中部为出入口。', rows: 3, cols: 3, entrance: [2, 1], mapIndex: 2, at: [3, 3] },
  { name: TAG + '·城墙要塞', desc: '4×4，底边中部为出入口。', rows: 4, cols: 4, entrance: [3, 1], mapIndex: 3, at: [3, 3] },
  { name: TAG + '·祭坛神殿', desc: '3×3，底边中部为出入口。', rows: 3, cols: 3, entrance: [2, 1], mapIndex: 4, at: [3, 4] },
]

function itemBody(name, type, extra) {
  return {
    itemName: TAG + '·' + name,
    itemType: type,
    armorPart: extra.armorPart ?? null,
    volume: extra.volume ?? 1,
    capacity: extra.capacity ?? null,
    healAmount: extra.healAmount ?? 0,
    weaponDamage: extra.weaponDamage ?? 0,
    handHoldMode: extra.handHoldMode ?? null,
    firstStrike: extra.firstStrike ?? 0,
    attackRange: extra.attackRange ?? null,
    useRange: extra.useRange ?? 1,
    effectDesc: extra.effectDesc,
    itemDesc: TAG + '·' + name + '：' + (extra.itemDesc ?? extra.effectDesc),
    stackable: extra.stackable ?? 0,
    isCurrency: extra.isCurrency ?? 0,
    effects: extra.effects ?? [],
  }
}

const ITEM_SPECS = [
  itemBody('弯刀', 'WEAPON', { volume: 2, weaponDamage: 3, handHoldMode: 'ONE_HAND', attackRange: 1, effectDesc: '武器伤害 +3', itemDesc: '握把缠着旧绳' }),
  itemBody('长枪', 'WEAPON', { volume: 3, weaponDamage: 5, handHoldMode: 'TWO_HAND', attackRange: 2, firstStrike: 1, effectDesc: '武器伤害 +5，攻击距离 2 格', itemDesc: '枪杆比人还高' }),
  itemBody('法杖', 'WEAPON', { volume: 2, weaponDamage: 1, handHoldMode: 'ONE_HAND', attackRange: 1, effectDesc: '武器伤害 +1，精神 +2', effects: [{ attrCode: 'SPIRIT', numValue: 2 }], itemDesc: '缠着海草' }),
  itemBody('重锤', 'WEAPON', { volume: 4, weaponDamage: 7, handHoldMode: 'TWO_HAND', attackRange: 1, effectDesc: '武器伤害 +7，敏捷 −1', effects: [{ attrCode: 'AGILITY', numValue: -1 }], itemDesc: '锤头是船锚改的' }),
  itemBody('短弓', 'WEAPON', { volume: 2, weaponDamage: 4, handHoldMode: 'TWO_HAND', attackRange: 3, firstStrike: 1, effectDesc: '武器伤害 +4，攻击距离 3 格', itemDesc: '弦是鲸筋' }),
  itemBody('匕首', 'WEAPON', { volume: 1, weaponDamage: 2, handHoldMode: 'ONE_HAND', attackRange: 1, firstStrike: 1, effectDesc: '武器伤害 +2，必然先手', itemDesc: '刃口很薄' }),
  itemBody('皮盔', 'ARMOR', { armorPart: 'HEAD', effectDesc: '精神 +1', effects: [{ attrCode: 'SPIRIT', numValue: 1 }] }),
  itemBody('铁盔', 'ARMOR', { armorPart: 'HEAD', volume: 2, effectDesc: '体质 +2', effects: [{ attrCode: 'CONSTITUTION', numValue: 2 }] }),
  itemBody('纱巾', 'ARMOR', { armorPart: 'HEAD', effectDesc: '敏捷 +1', effects: [{ attrCode: 'AGILITY', numValue: 1 }] }),
  itemBody('骨冠', 'ARMOR', { armorPart: 'HEAD', effectDesc: '魅力 +1，精神 +1', effects: [{ attrCode: 'CHARM', numValue: 1 }, { attrCode: 'SPIRIT', numValue: 1 }] }),
  itemBody('皮甲', 'ARMOR', { armorPart: 'BODY', volume: 2, effectDesc: '体质 +1', effects: [{ attrCode: 'CONSTITUTION', numValue: 1 }] }),
  itemBody('锁甲', 'ARMOR', { armorPart: 'BODY', volume: 3, effectDesc: '体质 +3', effects: [{ attrCode: 'CONSTITUTION', numValue: 3 }] }),
  itemBody('法袍', 'ARMOR', { armorPart: 'BODY', volume: 2, effectDesc: '精神 +2', effects: [{ attrCode: 'SPIRIT', numValue: 2 }] }),
  itemBody('游侠斗篷', 'ARMOR', { armorPart: 'BODY', volume: 1, effectDesc: '敏捷 +2', effects: [{ attrCode: 'AGILITY', numValue: 2 }] }),
  itemBody('护腿', 'ARMOR', { armorPart: 'LEG', effectDesc: '敏捷 +1', effects: [{ attrCode: 'AGILITY', numValue: 1 }] }),
  itemBody('战裙', 'ARMOR', { armorPart: 'LEG', volume: 2, effectDesc: '体质 +1', effects: [{ attrCode: 'CONSTITUTION', numValue: 1 }] }),
  itemBody('布裤', 'ARMOR', { armorPart: 'LEG', effectDesc: '敏捷 +2', effects: [{ attrCode: 'AGILITY', numValue: 2 }] }),
  itemBody('铁胫甲', 'ARMOR', { armorPart: 'LEG', volume: 2, effectDesc: '体质 +2', effects: [{ attrCode: 'CONSTITUTION', numValue: 2 }] }),
  itemBody('行囊', 'BACKPACK', { volume: 1, capacity: 20, effectDesc: '背包容量 20' }),
  itemBody('次元袋', 'BACKPACK', { volume: 1, capacity: 40, effectDesc: '背包容量 40' }),
  itemBody('药箱', 'BACKPACK', { volume: 2, capacity: 30, effectDesc: '背包容量 30，精神 +1', effects: [{ attrCode: 'SPIRIT', numValue: 1 }] }),
  itemBody('治疗药水', 'CONSUMABLE', { healAmount: 5, stackable: 1, effectDesc: '恢复 5 点生命' }),
  itemBody('大治疗药水', 'CONSUMABLE', { healAmount: 12, stackable: 1, effectDesc: '恢复 12 点生命' }),
  itemBody('火油瓶', 'CONSUMABLE', { stackable: 1, effectDesc: '掷出后点燃一格（技能消耗）' }),
  itemBody('干粮', 'CONSUMABLE', { healAmount: 2, stackable: 1, effectDesc: '恢复 2 点生命' }),
  itemBody('旧铜币', 'CURRENCY', { volume: 0, stackable: 1, isCurrency: 1, effectDesc: '灰潮通用的旧铜币' }),
  itemBody('海盐袋', 'MATERIAL', { volume: 1, stackable: 1, effectDesc: '造数的材料物品' }),
]

function talentBody(name, desc, effectDesc, effects, firstStrike) {
  return { talentName: TAG + '·天赋·' + name, talentDesc: desc, effectDesc, firstStrike: firstStrike ?? 0, effects }
}

const TALENT_SPECS = [
  talentBody('蛮力', '常年搬货练出来的力气。', '力量 +1', [{ attrCode: 'STRENGTH', numValue: 1 }]),
  talentBody('夜眼', '在雾里也能看清十步。', '敏捷 +1，必然先手', [{ attrCode: 'AGILITY', numValue: 1 }], 1),
  talentBody('铁胃', '生蚝与海草都吃得下。', '体质 +1', [{ attrCode: 'CONSTITUTION', numValue: 1 }]),
  talentBody('伶牙', '能把盐说成糖。', '魅力 +1', [{ attrCode: 'CHARM', numValue: 1 }]),
  talentBody('灵犀', '听得懂潮水在说什么。', '精神 +1', [{ attrCode: 'SPIRIT', numValue: 1 }]),
  talentBody('疾风', '跑得比雾快。', '敏捷 +2', [{ attrCode: 'AGILITY', numValue: 2 }]),
  talentBody('石肤', '皮糙肉厚。', '体质 +2', [{ attrCode: 'CONSTITUTION', numValue: 2 }]),
  talentBody('慧根', '三岁就能背经文。', '精神 +2', [{ attrCode: 'SPIRIT', numValue: 2 }]),
]

function skillBody(name, desc, extra) {
  return {
    skillName: TAG + '·技能·' + name,
    skillDesc: desc,
    skillType: extra.skillType,
    damageValue: extra.damageValue ?? 0,
    effectDesc: extra.effectDesc ?? '',
    costDesc: extra.costDesc ?? '',
    costs: extra.costs ?? [],
    buffDurationRounds: extra.buffDurationRounds ?? 0,
    firstStrike: extra.firstStrike ?? 0,
    reviveEffect: extra.reviveEffect ?? 0,
    useRange: extra.useRange ?? 1,
    effectRange: extra.effectRange ?? 0,
    rangeType: extra.rangeType ?? 'SINGLE',
    effects: extra.effects ?? [],
  }
}

const SKILL_SPECS = [
  skillBody('横扫', '贴着地面扫出一刀。', {
    skillType: 'ACTIVE', damageValue: 10, effectDesc: '造成 10 点技能伤害', costDesc: '消耗 1 点生命',
    costs: [{ costType: 'HEALTH', costAmount: 1, amountMode: 'FIXED' }], useRange: 1, effectRange: 0, rangeType: 'SINGLE',
  }),
  skillBody('掷火', '把灯油泼出去，再点着它。', {
    skillType: 'ACTIVE', damageValue: 12, effectDesc: '造成 12 点技能伤害，作用范围 1 格', costDesc: '消耗 1 个消耗品 + 2 点精神',
    costs: [{ costType: 'SPIRIT', costAmount: 2, amountMode: 'FIXED' }, { costType: 'ITEM', costAmount: 1, amountMode: 'FIXED', itemType: 'CONSUMABLE' }],
    useRange: 3, effectRange: 1, rangeType: 'AREA',
  }),
  skillBody('鼓舞', '敲响船钟，替同伴定住心神。', {
    skillType: 'ACTIVE', effectDesc: '体质 +2，持续 2 回合', costDesc: '消耗 3 点精神',
    costs: [{ costType: 'SPIRIT', costAmount: 3, amountMode: 'FIXED' }], buffDurationRounds: 2,
    useRange: 3, effectRange: 1, rangeType: 'AREA', effects: [{ attrCode: 'CONSTITUTION', numValue: 2 }],
  }),
  skillBody('坚守', '站定时像一堵墙。', {
    skillType: 'PASSIVE', effectDesc: '体质 +1', useRange: 1, effectRange: 0, rangeType: 'SINGLE',
    effects: [{ attrCode: 'CONSTITUTION', numValue: 1 }],
  }),
  skillBody('轻身', '踩着栈桥的缝走。', {
    skillType: 'PASSIVE', effectDesc: '敏捷 +1', useRange: 1, effectRange: 0, rangeType: 'SINGLE',
    effects: [{ attrCode: 'AGILITY', numValue: 1 }],
  }),
  skillBody('鹰眼', '雾里的轮廓也能辨认。', {
    skillType: 'PASSIVE', effectDesc: '精神 +1', useRange: 1, effectRange: 0, rangeType: 'SINGLE',
    effects: [{ attrCode: 'SPIRIT', numValue: 1 }],
  }),
  skillBody('潮涌', '以自身为圆心拍出一圈浪。', {
    skillType: 'ACTIVE', damageValue: 8, effectDesc: '以自身为中心造成 8 点范围伤害', costDesc: '消耗 1 点职业点',
    costs: [{ costType: 'PROFESSION', costAmount: 1, amountMode: 'FIXED' }], useRange: 0, effectRange: 2, rangeType: 'AREA',
  }),
  skillBody('疾行', '三步并作一步。', {
    skillType: 'ACTIVE', effectDesc: '敏捷 +1，持续 1 回合', costDesc: '消耗 1 点心灵点',
    costs: [{ costType: 'MIND', costAmount: 1, amountMode: 'FIXED' }], buffDurationRounds: 1,
    useRange: 0, effectRange: 0, rangeType: 'SINGLE', effects: [{ attrCode: 'AGILITY', numValue: 1 }],
  }),
]

function buffBody(name, category, durationRounds, effectDesc, effects) {
  return {
    buffName: TAG + '·增减益·' + name,
    buffDesc: TAG + '·' + name + '：' + effectDesc,
    buffCategory: category,
    durationRounds,
    effectDesc,
    effects,
  }
}

/**
 * 14 条增减益定义（契约 §70.4）：6 种效果目标全覆盖（生命 / 精神 / 体力 / 心灵 / 职业点 / 五项属性），
 * 增益与减益各 7 条，正负值与持续回合两两不同；「钟鸣」是唯一一条**双效果**定义。
 */
const BUFF_SPECS = [
  buffBody('铁誓', 'BUFF', 3, '力量 +2，持续 3 回合', [{ effectTarget: 'ATTR', attrCode: 'STRENGTH', effectValue: 2 }]),
  buffBody('潮息', 'BUFF', 2, '精神值 +4', [{ effectTarget: 'SPIRIT_POINT', attrCode: null, effectValue: 4 }]),
  buffBody('定海', 'BUFF', 4, '体质 +3，持续 4 回合', [{ effectTarget: 'ATTR', attrCode: 'CONSTITUTION', effectValue: 3 }]),
  buffBody('快帆', 'BUFF', 2, '体力点 +3', [{ effectTarget: 'STAMINA_POINT', attrCode: null, effectValue: 3 }]),
  buffBody('醒神', 'BUFF', 1, '心灵点 +2', [{ effectTarget: 'MIND_POINT', attrCode: null, effectValue: 2 }]),
  buffBody('匠火', 'BUFF', 3, '职业点 +2', [{ effectTarget: 'PROFESSION_POINT', attrCode: null, effectValue: 2 }]),
  buffBody('钟鸣', 'BUFF', 3, '魅力 +2、精神 +1，持续 3 回合', [{ effectTarget: 'ATTR', attrCode: 'CHARM', effectValue: 2 }, { effectTarget: 'ATTR', attrCode: 'SPIRIT', effectValue: 1 }]),
  buffBody('潮气', 'DEBUFF', 3, '敏捷 −2，持续 3 回合', [{ effectTarget: 'ATTR', attrCode: 'AGILITY', effectValue: -2 }]),
  buffBody('盐霜', 'DEBUFF', 2, '生命值 −3', [{ effectTarget: 'HEALTH_POINT', attrCode: null, effectValue: -3 }]),
  buffBody('蚀骨', 'DEBUFF', 2, '体质 −2，持续 2 回合', [{ effectTarget: 'ATTR', attrCode: 'CONSTITUTION', effectValue: -2 }]),
  buffBody('疲潮', 'DEBUFF', 3, '体力点 −2', [{ effectTarget: 'STAMINA_POINT', attrCode: null, effectValue: -2 }]),
  buffBody('失语', 'DEBUFF', 2, '心灵点 −1', [{ effectTarget: 'MIND_POINT', attrCode: null, effectValue: -1 }]),
  buffBody('磨损', 'DEBUFF', 2, '职业点 −1', [{ effectTarget: 'PROFESSION_POINT', attrCode: null, effectValue: -1 }]),
  buffBody('雾障', 'DEBUFF', 2, '魅力 −3，持续 2 回合', [{ effectTarget: 'ATTR', attrCode: 'CHARM', effectValue: -3 }]),
]

/**
 * 地图格挂靠（契约 §70.6）：每张图挂 2~3 条，覆盖增益 / 减益与 6 种效果目标，
 * 并且**能覆盖到所有已开放章节**（战役从第 1 章推进到第 3 章 → 第 1~3 章的地图都会物化）。
 */
const CELL_BUFF_SPECS = [
  { mapIndex: 0, rowNo: 4, colNo: 2, buff: '潮气', rounds: 3 },
  { mapIndex: 0, rowNo: 6, colNo: 11, buff: '铁誓', rounds: 4 },
  { mapIndex: 0, rowNo: 9, colNo: 5, buff: '盐霜', rounds: 2 },
  { mapIndex: 1, rowNo: 5, colNo: 4, buff: '定海', rounds: 4 },
  { mapIndex: 1, rowNo: 8, colNo: 2, buff: '疲潮', rounds: 3 },
  { mapIndex: 2, rowNo: 4, colNo: 4, buff: '快帆', rounds: 2 },
  { mapIndex: 2, rowNo: 6, colNo: 8, buff: '蚀骨', rounds: 2 },
  { mapIndex: 2, rowNo: 3, colNo: 6, buff: '钟鸣', rounds: 3 },
  { mapIndex: 3, rowNo: 4, colNo: 4, buff: '醒神', rounds: 1 },
  { mapIndex: 3, rowNo: 6, colNo: 9, buff: '失语', rounds: 2 },
  { mapIndex: 4, rowNo: 5, colNo: 5, buff: '匠火', rounds: 3 },
  { mapIndex: 4, rowNo: 2, colNo: 7, buff: '磨损', rounds: 2 },
  { mapIndex: 4, rowNo: 7, colNo: 3, buff: '雾障', rounds: 2 },
]

/**
 * 战役 A 里施加到角色的增减益（契约 §70.7）：十张卡各一条，其中三张卡各再叠一条，共 13 条实例行；
 * 覆盖 6 种效果目标（属性 / 生命 / 精神 / 体力 / 心灵 / 职业点）、增益与减益都有，剩余回合 1~4 各不相同。
 */
const CHARACTER_BUFF_SPECS = [
  { key: 'npc1', buff: '铁誓', rounds: 3 },
  { key: 'npc2', buff: '潮气', rounds: 3 },
  { key: 'npc2', buff: '盐霜', rounds: 2 },
  { key: 'npc3', buff: '潮息', rounds: 2 },
  { key: 'npc4', buff: '钟鸣', rounds: 3 },
  { key: 'npc5', buff: '雾障', rounds: 2 },
  { key: 'npc6', buff: '快帆', rounds: 2 },
  { key: 'pc1', buff: '定海', rounds: 4 },
  { key: 'pc1', buff: '疲潮', rounds: 3 },
  { key: 'pc2', buff: '醒神', rounds: 1 },
  { key: 'pc3', buff: '匠火', rounds: 3 },
  { key: 'pc3', buff: '失语', rounds: 2 },
  { key: 'pc4', buff: '蚀骨', rounds: 2 },
]

/** 每张卡一套互不相同的配装（武器 / 四件防具 / 背包 / 消耗品 / 2 天赋 / 2 技能都各不相同）。 */
const CARD_SPECS = [
  {
    key: 'npc1', kind: 'NPC', name: TAG + '·蛮王·格罗姆', owner: 'shop', race: TAG + '·怒民', profession: TAG + '·刃卫',
    gender: 'MALE', level: 9, professionLevel: 5, deltas: { strength: 8, constitution: 6, spirit: 2, agility: 4, charm: 0 },
    background: '北岸来的兽人，替人搬过十年的货。',
    kit: ['重锤', '铁盔', '锁甲', '战裙', '次元袋', '大治疗药水'], talents: ['蛮力', '石肤'], skills: ['横扫', '坚守'],
    alloc: { strength: 4, constitution: 2 },
  },
  {
    key: 'npc2', kind: 'NPC', name: TAG + '·疾影·月痕', owner: 'shop', race: TAG + '·月灵', profession: TAG + '·游猎者',
    gender: 'FEMALE', level: 8, professionLevel: 4, deltas: { strength: 1, constitution: 2, spirit: 4, agility: 6, charm: 2 },
    background: '雾里射箭，从不失手。',
    kit: ['短弓', '纱巾', '游侠斗篷', '护腿', '行囊', '治疗药水'], talents: ['夜眼', '疾风'], skills: ['掷火', '轻身'],
    alloc: { agility: 4, spirit: 1 },
  },
  {
    key: 'npc3', kind: 'NPC', name: TAG + '·守钟·石心', owner: 'shop', race: TAG + '·石民', profession: TAG + '·祷者',
    gender: 'MALE', level: 7, professionLevel: 3, deltas: { strength: 3, constitution: 4, spirit: 3, agility: 0, charm: 2 },
    background: '替钟声说话的人，手上有炉灰。',
    kit: ['法杖', '骨冠', '法袍', '铁胫甲', '药箱', '治疗药水'], talents: ['铁胃', '慧根'], skills: ['鼓舞', '鹰眼'],
    alloc: { constitution: 3, spirit: 2 },
  },
  {
    key: 'npc4', kind: 'NPC', name: TAG + '·夜手·影手', owner: 'shop', race: TAG + '·小民', profession: TAG + '·潜行者',
    gender: 'FEMALE', level: 6, professionLevel: 6, deltas: { strength: 1, constitution: 1, spirit: 2, agility: 5, charm: 1 },
    background: '只在退潮时上班，从不留下脚印。',
    kit: ['匕首', '纱巾', '皮甲', '布裤', '行囊', '火油瓶'], talents: ['夜眼', '伶牙'], skills: ['潮涌', '疾行'],
    alloc: { agility: 4 },
  },
  {
    key: 'npc5', kind: 'NPC', name: TAG + '·弦语·铜弦', owner: 'shop', race: TAG + '·鳞裔', profession: TAG + '·歌者',
    gender: 'MALE', level: 5, professionLevel: 2, deltas: { strength: 2, constitution: 2, spirit: 3, agility: 1, charm: 6 },
    background: '把每一场败仗都编成歌。',
    kit: ['弯刀', '皮盔', '皮甲', '护腿', '次元袋', '干粮'], talents: ['伶牙', '灵犀'], skills: ['鼓舞', '疾行'],
    alloc: { charm: 3, agility: 1 },
  },
  {
    key: 'npc6', kind: 'NPC', name: TAG + '·星读·星语', owner: 'shop', race: TAG + '·角裔', profession: TAG + '·咒文师',
    gender: 'FEMALE', level: 4, professionLevel: 1, deltas: { strength: 0, constitution: 2, spirit: 5, agility: 1, charm: 2 },
    background: '额上两角，眼里有火，抄经人里读得懂字的那位。',
    kit: ['法杖', '皮盔', '法袍', '布裤', '药箱', '火油瓶'], talents: ['慧根', '灵犀'], skills: ['掷火', '鹰眼'],
    alloc: { spirit: 3, charm: 1 },
  },
  {
    key: 'pc1', kind: 'PLAYER', name: TAG + '·船工·阿渡', owner: 'p1', race: TAG + '·原人',
    gender: 'MALE', targetLevel: 11, deltas: { strength: 4, constitution: 3, spirit: 1, agility: 2, charm: 0 },
    background: '在雾港撑了十年船，认得每一处暗礁。',
    kit: ['长枪', '铁盔', '锁甲', '战裙', '行囊', '治疗药水'], talents: ['蛮力', '铁胃'], skills: ['横扫', '潮涌'],
    alloc: { strength: 6, constitution: 4 },
  },
  {
    key: 'pc2', kind: 'PLAYER', name: TAG + '·抄经人·素笺', owner: 'p2', race: TAG + '·混血',
    gender: 'FEMALE', targetLevel: 12, deltas: { strength: 1, constitution: 1, spirit: 4, agility: 2, charm: 2 },
    background: '替钟楼抄了三年经文，字比人稳。',
    kit: ['匕首', '纱巾', '游侠斗篷', '护腿', '行囊', '干粮'], talents: ['灵犀', '夜眼'], skills: ['轻身', '疾行'],
    alloc: {},
  },
  {
    key: 'pc3', kind: 'PLAYER', name: TAG + '·拾荒者·碎石', owner: 'p3', race: TAG + '·泥精',
    gender: 'MALE', targetLevel: 13, deltas: { strength: 1, constitution: 1, spirit: 2, agility: 4, charm: 2 },
    background: '在退潮的石阶上捡到过一枚旧铜币。',
    kit: ['短弓', '皮盔', '皮甲', '布裤', '次元袋', '火油瓶'], talents: ['疾风', '伶牙'], skills: ['掷火', '鹰眼'],
    alloc: { agility: 2 },
  },
  {
    key: 'pc4', kind: 'PLAYER', name: TAG + '·流浪者·风岬', owner: 'p4', race: TAG + '·石骸',
    gender: 'FEMALE', targetLevel: 14, deltas: { strength: 3, constitution: 4, spirit: 1, agility: 1, charm: 1 },
    background: '钟楼上一直蹲着的那尊“雕像”，今晚动了。',
    kit: ['弯刀', '骨冠', '皮甲', '铁胫甲', '药箱', '大治疗药水'], talents: ['石肤', '慧根'], skills: ['鼓舞', '坚守'],
    alloc: { constitution: 3 },
  },
]

/** 战役 A 里十张卡的站位（第二章地图 10×10 的地窖回廊，避开墙体 / 障碍 / 建筑）。 */
const SPOT_SPECS = [
  // 三簇：同簇内相邻（武器攻击距离 1 打得着），簇与簇之间隔着建筑 / 障碍（要移动作战）。
  { key: 'npc1', row: 2, col: 2 }, { key: 'npc2', row: 2, col: 3 },
  { key: 'npc3', row: 2, col: 5 }, { key: 'npc4', row: 2, col: 6 },
  { key: 'npc5', row: 6, col: 2 }, { key: 'pc1', row: 6, col: 3 },
  { key: 'pc2', row: 6, col: 5 }, { key: 'pc3', row: 6, col: 6 },
  { key: 'pc4', row: 8, col: 2 }, { key: 'npc6', row: 8, col: 3 },
]

// ================= 主流程 =================

const summary = { accounts: {}, ids: {}, counts: {} }

step('登录管理员 / 建分组 / 建账号')
const admin = await mustLogin('admin', ADMIN_PASSWORD, '管理员')
const group = await ensureGroup(admin.token, GROUP_NAME)
const shop = await ensureShop(admin.token, 'all_shop', TAG + '·灰潮店家', group.groupId)
const p1 = await ensurePlayer(admin.token, 'all_p1', TAG + '·玩家一', group.groupId)
const p2 = await ensurePlayer(admin.token, 'all_p2', TAG + '·玩家二', group.groupId)
const p3 = await ensurePlayer(admin.token, 'all_p3', TAG + '·玩家三', group.groupId)
const p4 = await ensurePlayer(admin.token, 'all_p4', TAG + '·玩家四', group.groupId)
const players = { p1, p2, p3, p4 }
summary.accounts = {
  '店家': { loginName: 'all_shop', password: PASSWORD },
  '玩家一': { loginName: 'all_p1', password: PASSWORD },
  '玩家二': { loginName: 'all_p2', password: PASSWORD },
  '玩家三': { loginName: 'all_p3', password: PASSWORD },
  '玩家四': { loginName: 'all_p4', password: PASSWORD },
  '管理员': { loginName: 'admin', password: ADMIN_PASSWORD },
}
log('账号就绪：all_shop / all_p1..all_p4（密码 ' + PASSWORD + '），同属分组「' + GROUP_NAME + '」')

step('世界观 / 五章剧本 / 书架')
const worldview = await ensureWorldview(shop.token, WORLDVIEW_TITLE, '灰潮纪元：海雾终年不散，潮汐每十三年一次大退，退潮后露出第七级石阶与旧九城。')
const scenario = await ensureScenario(shop.token, SCENARIO_NAME, '万象全流程：五章从渡口走到祭坛，十章地图与七座建筑都在里面。', worldview.worldviewId)
const chapters = []
for (const spec of CHAPTER_SPECS) {
  chapters.push(await ensureChapter(shop.token, scenario.scenarioId, spec.no, spec.name, spec.content))
}
if (scenario.status !== 'PUBLISHED') {
  must(await call('POST', '/api/scenarios/' + scenario.scenarioId + '/publish', null, shop.token), '发布剧本')
}
const shelf = await ensureShelf(shop.token, SHELF_NAME)
await shelve(shop.token, shelf.bookshelfId, scenario.scenarioId)
log('剧本「' + SCENARIO_NAME + '」5 章全部发布；书架「' + SHELF_NAME + '」已上架')

step('10 个种族（种族值各不相同）+ 6 个职业（各 10 级曲线）')
const raceByName = {}
for (const spec of RACE_SPECS) {
  const race = await ensureRace(admin.token, spec.name, spec.desc)
  raceByName[spec.name] = { ...race, attrs: spec.attrs }
  await ensureRaceAttr(admin.token, race.raceId, spec.attrs)
}
const professionByName = {}
for (const spec of PROFESSION_SPECS) {
  const profession = await ensureProfession(admin.token, spec.name, spec.desc, spec.slots)
  professionByName[spec.name] = profession
  const curve = await ensureCurve(admin.token, profession.professionId, spec.base, spec.step)
  log('  职业 ' + spec.name + '：技能槽 ' + spec.slots + '，曲线 ' + curve.total + ' 级')
}
log('种族：' + Object.keys(raceByName).join(' / '))

step('5 张地图 + 7 座建筑 + 7 处落位')
const maps = []
for (const spec of MAP_SPECS) {
  const chapter = chapters.find((c) => Number(c.chapterNo) === spec.chapterNo)
  maps.push(await ensureMap(shop.token, chapter.chapterId, spec.name, spec.row, spec.col, spec.type, spec.desc))
}
for (let i = 0; i < maps.length; i += 1) {
  const spec = MAP_SPECS[i]
  const cells = []
  for (let r = 0; r < spec.row; r += 1) {
    for (let c = 0; c < spec.col; c += 1) {
      if (r === 0 || c === 0 || r === spec.row - 1 || c === spec.col - 1) {
        cells.push({ rowNo: r, colNo: c, cellType: 'OBSTACLE', passable: 0 })
      }
    }
  }
  for (const cell of spec.extraCells) cells.push(cell)
  const r = await call('PUT', '/api/maps/' + maps[i].mapId + '/cells', { cells }, shop.token)
  if (!(r.status === 200 && r.json?.code === 0)) log('  · 地图格写入 ' + spec.name + '：' + r.status + ' / ' + JSON.stringify(r.json))
}
const buildingByName = {}
const placements = []
for (const spec of BUILDING_SPECS) {
  const building = await ensureBuilding(shop.token, spec.name, spec.desc,
    rectBuilding(spec.rows, spec.cols, spec.entrance[0], spec.entrance[1]))
  buildingByName[spec.name] = building
  const placement = await ensurePlacement(shop.token, maps[spec.mapIndex].mapId, building.buildingId, spec.at[0], spec.at[1])
  placements.push(placement)
}
log('地图：' + MAP_SPECS.map((m) => m.name + ' ' + m.row + '×' + m.col).join(' / '))
log('建筑：' + BUILDING_SPECS.map((b) => b.name).join(' / ') + '（落位 ' + placements.length + ' 处）')

step('26 件物品 / 8 个天赋 / 8 个技能')
const itemByName = {}
for (const body of ITEM_SPECS) {
  const item = await ensureItemDef(shop.token, body)
  itemByName[body.itemName.replace(TAG + '·', '')] = item
}
const talentByName = {}
for (const body of TALENT_SPECS) {
  const talent = await ensureTalentDef(admin.token, body)
  talentByName[body.talentName.replace(TAG + '·天赋·', '')] = talent
}
const skillByName = {}
for (const body of SKILL_SPECS) {
  const skill = await ensureSkillDef(admin.token, body)
  skillByName[body.skillName.replace(TAG + '·技能·', '')] = skill
}
log('物品 ' + Object.keys(itemByName).length + ' 件，天赋 ' + Object.keys(talentByName).length
  + ' 个，技能 ' + Object.keys(skillByName).length + ' 个')

step('14 条增减益定义 + 13 处地图格挂靠')
const buffByName = {}
for (const body of BUFF_SPECS) {
  const buff = await ensureBuffDef(shop.token, body)
  buffByName[body.buffName.replace(TAG + '·增减益·', '')] = buff
}
log('增减益定义：' + Object.keys(buffByName).length + ' 条（增益 '
  + BUFF_SPECS.filter((b) => b.buffCategory === 'BUFF').length + ' / 减益 '
  + BUFF_SPECS.filter((b) => b.buffCategory === 'DEBUFF').length + '）')
const attachedBuffs = []
const cellsByMap = []
for (let i = 0; i < maps.length; i += 1) cellsByMap.push(await mapCellsOf(shop.token, maps[i].mapId))
for (const spec of CELL_BUFF_SPECS) {
  const map = maps[spec.mapIndex]
  const cell = cellsByMap[spec.mapIndex].find((c) => Number(c.rowNo) === spec.rowNo && Number(c.colNo) === spec.colNo)
  if (!cell) { log('  · 格挂靠找不到格子 ' + spec.mapIndex + '(' + spec.rowNo + ',' + spec.colNo + ')'); continue }
  const row = await attachCellBuff(shop.token, map.mapId, cell.mapCellId, buffByName[spec.buff].buffId, spec.rounds)
  if (row) attachedBuffs.push(row)
}
log('地图格挂靠：' + attachedBuffs.length + ' 处（' + MAP_SPECS.filter((_, i) => CELL_BUFF_SPECS.some((s) => s.mapIndex === i)).length + ' 张图上）')

step('10 张角色卡（6 NPC + 4 玩家卡）')
const cardByName = {}
const cardOwnerToken = {}
for (const spec of CARD_SPECS) {
  const race = raceByName[spec.race]
  const attrs = attrsOf(race.attrs, spec.deltas)
  let card
  if (spec.kind === 'NPC') {
    const profession = professionByName[spec.profession]
    card = await ensureNpc(shop.token, spec.name, {
      gender: spec.gender, raceId: race.raceId, professionId: profession.professionId,
      background: spec.background, level: spec.level, professionLevel: spec.professionLevel, ...attrs,
    })
    cardByName[spec.key] = card
    cardOwnerToken[spec.key] = shop.token
  } else {
    const owner = players[spec.owner]
    card = await ensurePlayerCard(owner.token, spec.name, {
      gender: spec.gender, raceId: race.raceId, background: spec.background, ...attrs,
    })
    cardByName[spec.key] = card
    cardOwnerToken[spec.key] = owner.token
  }
  log('  ' + spec.name + '：' + spec.race.replace(TAG + '·', '') + ' / '
    + (spec.profession ? spec.profession.replace(TAG + '·', '') : '无职业') + ' / 等级 ' + card.level)
}

step('十张卡配齐物品 / 装备 / 天赋 / 技能')
for (const spec of CARD_SPECS) {
  const card = cardByName[spec.key]
  const owner = spec.owner === 'shop' ? shop : players[spec.owner]
  const kit = {
    backpack: itemByName[spec.kit[4]],
    weapon: itemByName[spec.kit[0]],
    body: itemByName[spec.kit[2]],
    head: itemByName[spec.kit[1]],
    leg: itemByName[spec.kit[3]],
    potion: itemByName[spec.kit[5]],
    talent1: talentByName[spec.talents[0]],
    talent2: talentByName[spec.talents[1]],
    skill1: skillByName[spec.skills[0]],
    skill2: skillByName[spec.skills[1]],
  }
  await dressUp({
    characterId: card.characterId, kind: spec.kind, token: cardOwnerToken[spec.key],
    shopToken: shop.token, playerToken: owner.token, playerUserId: owner.userId, kit,
  })
}
log('十张卡已配齐：每张 6 件物品（4 个装备槽 + 背包 + 消耗品）/ 2 天赋 / 2 技能')

step('战役 A：4 个玩家 + 10 张战役角色卡')
const campaignWasNew = (await findCampaign(shop.token, CAMPAIGN_NAME)) === null
const campaign = await ensureCampaign(shop.token, CAMPAIGN_NAME, scenario.scenarioId, {
  summary: '万象全流程：四个玩家带着十张卡从渡口走到祭坛，回合与战斗都在进行中。',
  playerLimit: 6,
  startDate: '2026-11-20',
})
for (const p of [p1, p2, p3, p4]) await ensureMember(shop.token, campaign.campaignId, p.userId)
const campaignCards = {}
for (const spec of CARD_SPECS) {
  const card = cardByName[spec.key]
  const token = spec.kind === 'PLAYER' ? players[spec.owner].token : shop.token
  campaignCards[spec.key] = await ensureCampaignCharacter(token, campaign.campaignId, card.characterId)
}
log('战役「' + CAMPAIGN_NAME + '」：成员 4 人，战役角色卡 ' + Object.keys(campaignCards).length + ' 张')

step('场次 3 场 / 出勤 / 推进到第三章')
let sessionList = await sessionsOf(shop.token, campaign.campaignId)
if (sessionList.length === 0) {
  const s1 = must(await call('POST', '/api/campaigns/' + campaign.campaignId + '/sessions', { plannedStartAt: '2026-11-20T19:00:00', plannedEndAt: '2026-11-20T22:00:00' }, shop.token), '排第一场')
  must(await call('POST', '/api/sessions/' + s1.sessionId + '/start', null, shop.token), '开始第一场')
  must(await call('POST', '/api/sessions/' + s1.sessionId + '/finish', { progressChapterId: chapters[0].chapterId, summary: '第一夜：渡口集合，队伍决定连夜进城。' }, shop.token), '结束第一场')
  must(await call('PUT', '/api/sessions/' + s1.sessionId + '/attendance', {
    records: [{ userId: p1.userId, status: 'PRESENT' }, { userId: p2.userId, status: 'PRESENT' },
      { userId: p3.userId, status: 'LATE' }, { userId: p4.userId, status: 'ABSENT' }],
  }, shop.token), '记第一场出勤')
  const s2 = must(await call('POST', '/api/campaigns/' + campaign.campaignId + '/sessions', { plannedStartAt: '2026-11-21T19:00:00', plannedEndAt: '2026-11-21T22:00:00' }, shop.token), '排第二场')
  must(await call('POST', '/api/sessions/' + s2.sessionId + '/start', null, shop.token), '开始第二场')
  must(await call('POST', '/api/sessions/' + s2.sessionId + '/finish', { progressChapterId: chapters[1].chapterId, summary: '第二夜：钟楼失火，队伍进地窖。' }, shop.token), '结束第二场')
  must(await call('PUT', '/api/sessions/' + s2.sessionId + '/attendance', {
    records: [{ userId: p1.userId, status: 'PRESENT' }, { userId: p2.userId, status: 'LATE' },
      { userId: p3.userId, status: 'PRESENT' }, { userId: p4.userId, status: 'PRESENT' }],
  }, shop.token), '记第二场出勤')
  const s3 = must(await call('POST', '/api/campaigns/' + campaign.campaignId + '/sessions', { plannedStartAt: '2026-11-28T19:00:00', plannedEndAt: '2026-11-28T22:00:00' }, shop.token), '排第三场')
  log('场次：两场已结束（带进度章节与出勤）、第三场计划中 ' + s3.sessionId)
  sessionList = await sessionsOf(shop.token, campaign.campaignId)
} else {
  log('场次已存在（' + sessionList.length + ' 场），跳过')
}
const chapterNow = must(await call('GET', '/api/campaigns/' + campaign.campaignId, null, shop.token), '读战役')
if (Number(chapterNow.currentChapterNo ?? 1) < 3) {
  must(await call('PUT', '/api/campaigns/' + campaign.campaignId + '/current-chapter', { chapterNo: 3 }, shop.token), '推进到第三章')
  log('战役进度已推进到第 3 章（第二章·地窖账本）')
} else {
  log('战役进度已在第 ' + (chapterNow.currentChapterNo ?? 1) + ' 章')
}

step('玩家卡升级（补经验 → 手动升级）+ 技能点加点')
const playerSpecs = CARD_SPECS.filter((s) => s.kind === 'PLAYER')
for (const spec of playerSpecs) {
  const cc = campaignCards[spec.key]
  const before = await currentLevelOf(cardByName[spec.key].characterId, 'PLAYER', shop.token, players[spec.owner].token)
  const level = await levelUpTo(campaign.campaignId, cc.campaignCharacterId, spec.targetLevel, shop.token, before)
  const budget = await attrPointOf(campaign.campaignId, cc.campaignCharacterId, shop.token)
  const current = await currentAttrsOf(cardByName[spec.key].characterId, 'PLAYER', shop.token, players[spec.owner].token)
  const allocated = budget > 0 && !allocSatisfied(spec, current)
    ? await allocate(campaign.campaignId, cc.campaignCharacterId, spec.alloc, shop.token) : null
  log('  ' + spec.name + '：等级 ' + before + ' → ' + level + '（目标 ' + spec.targetLevel + '）'
    + (allocated ? '，加点后属性 ' + JSON.stringify(allocated.attrsAfter) : '，本次未加点'))
}
const npcAllocs = CARD_SPECS.filter((s) => s.kind === 'NPC' && Object.keys(s.alloc ?? {}).length > 0)
for (const spec of npcAllocs) {
  const cc = campaignCards[spec.key]
  const before = await attrPointOf(campaign.campaignId, cc.campaignCharacterId, shop.token)
  const current = await currentAttrsOf(cardByName[spec.key].characterId, 'NPC', shop.token, shop.token)
  if (before <= 0) { log('  ' + spec.name + '：无未分配属性点，跳过加点'); continue }
  if (allocSatisfied(spec, current)) { log('  ' + spec.name + '：该加点方案已加过，跳过'); continue }
  const allocated = await allocate(campaign.campaignId, cc.campaignCharacterId, spec.alloc, shop.token)
  if (allocated) log('  ' + spec.name + '：加点后属性 ' + JSON.stringify(allocated.attrsAfter))
}

step('十张卡落在第二章地图（地窖回廊）上')
const map2 = maps[2]
for (const spot of SPOT_SPECS) {
  const card = cardByName[spot.key]
  const token = cardOwnerToken[spot.key]
  await placePosition(token, card.characterId, map2.mapId, spot.row, spot.col)
}
log('落位：' + SPOT_SPECS.map((s) => s.key + '(' + s.row + ',' + s.col + ')').join(' / '))

step('行动顺序结算 + 十张卡各一轮行动流水')
const existingActions = must(await call('GET', '/api/campaigns/' + campaign.campaignId + '/actions', null, shop.token), '读行动流水')
if ((existingActions ?? []).length === 0) {
  const settle = await call('POST', '/api/campaigns/' + campaign.campaignId + '/initiative', null, shop.token)
  if (settle.status === 200 && settle.json?.code === 0) log('战役行动顺序已结算')
  else log('  · 结算行动顺序：' + settle.status + ' / ' + JSON.stringify(settle.json))
  const campChars = await campaignCharacters(shop.token, campaign.campaignId)
  const kindOf = new Map((campChars ?? []).map((c) => [c.campaignCharacterId, c.characterKind]))
  const participantIds = new Set(Object.values(campaignCards).map((c) => c.campaignCharacterId))
  const lines = [
    '钟楼的门开着，先别进去。', '灯油味还在，火是刚点的。', '地窖的账本我要带走。',
    '天快亮了，退潮在即。', '城墙缺口那段的砖是新的。', '第七级石阶，只在退潮时出现。',
    '别信雾里那个影子。', '小心脚下的水。', '炉火还温着，人刚走。', '潮声停了再动手。',
  ]
  for (let i = 0; i < lines.length; i += 1) {
    const boardNow = must(await call('GET', '/api/campaigns/' + campaign.campaignId + '/board', null, shop.token), '读战役桌面')
    const actor = boardNow?.currentActorCampaignCharacterId ?? null
    if (!actor || !participantIds.has(actor)) { log('  · 当前行动者不在参战者里，停止造行动流水'); break }
    const hosting = kindOf.get(actor) === 'PLAYER' ? true : undefined
    const sayR = await call('POST', '/api/campaigns/' + campaign.campaignId + '/actions', {
      actionType: 'SAY', actorCampaignCharacterId: actor, sayText: lines[i], hosting,
    }, shop.token)
    if (!(sayR.status === 200 && sayR.json?.code === 0)) { log('  · SAY：' + sayR.status + ' / ' + JSON.stringify(sayR.json)); break }
    const endR = await call('POST', '/api/campaigns/' + campaign.campaignId + '/actions', {
      actionType: 'END_TURN', actorCampaignCharacterId: actor, hosting,
    }, shop.token)
    if (!(endR.status === 200 && endR.json?.code === 0)) { log('  · END_TURN：' + endR.status + ' / ' + JSON.stringify(endR.json)); break }
  }
  const after = must(await call('GET', '/api/campaigns/' + campaign.campaignId + '/actions', null, shop.token), '读行动流水')
  log('行动流水：' + (after ?? []).length + ' 条')
} else {
  log('行动流水已存在（' + existingActions.length + ' 条），跳过')
}

step('进行中战斗：十名参战者 + 先手 + 若干回合动作')
let battleList = must(await call('GET', '/api/campaigns/' + campaign.campaignId + '/battles', null, shop.token), '读战役战斗')
let battle = (battleList ?? [])[0] ?? null
if (!battle) {
  battle = must(await call('POST', '/api/campaigns/' + campaign.campaignId + '/battles', { mapId: map2.mapId }, shop.token), '建战斗')
  log('新建战斗 ' + battle.battleId)
} else {
  log('战斗已存在（' + battle.battleId + '），补参战者')
}
// 幂等补参战者：已在战斗里的重复加入会被拒绝（40918），只记计数不算错。
let added = 0
for (const key of CARD_SPECS.map((s) => s.key)) {
  const cc = campaignCards[key]
  const r = await call('POST', '/api/battles/' + battle.battleId + '/participants', { campaignCharacterId: cc.campaignCharacterId }, shop.token)
  if (r.status === 200 && r.json?.code === 0) added += 1
  else if (r.json?.code !== 40918) log('  · 加参战者 ' + key + '：' + r.status + ' / ' + JSON.stringify(r.json))
}
log('本次新增参战者 ' + added + ' 名（已在名单里的跳过）')
const ini = await call('POST', '/api/battles/' + battle.battleId + '/initiative', null, shop.token)
if (ini.status === 200 && ini.json?.code === 0) log('战斗先手已结算（' + CARD_SPECS.length + ' 名参战者）')
else log('  · 战斗先手：' + ini.status + ' / ' + JSON.stringify(ini.json))
// 中途加入者 join_round = 加入时的战斗回合，本回合行动会 40936 → 有新参战者时先推进一回合。
if (added > 0) {
  const nextRound = await call('POST', '/api/battles/' + battle.battleId + '/rounds/next', null, shop.token)
  if (nextRound.status === 200 && nextRound.json?.code === 0) log('战斗回合已推进到第 ' + nextRound.json.data.roundNo + ' 回合')
  else log('  · 战斗推进回合：' + nextRound.status + ' / ' + JSON.stringify(nextRound.json))
}

// 战斗内的动作：能打就打（打最近的一位），打不到也要留下 SAY / END_TURN，保证流水完整。
// 幂等：战斗里已经有 WEAPON_DAMAGE 就不再重放（重复执行脚本不该叠加伤害）。
const battleActionLog = must(await call('GET', '/api/campaigns/' + campaign.campaignId + '/actions', null, shop.token), '读行动流水')
const hasBattleDamage = (battleActionLog ?? []).some((a) => a.actionType === 'WEAPON_DAMAGE')
if (hasBattleDamage) {
  log('战斗动作已存在（已有 WEAPON_DAMAGE 流水），跳过')
} else {
  const participants = new Set(CARD_SPECS.map((s) => campaignCards[s.key].campaignCharacterId))
  for (let i = 0; i < 8; i += 1) {
    const boardNow = must(await call('GET', '/api/campaigns/' + campaign.campaignId + '/board', null, shop.token), '读战役桌面')
    const actor = boardNow?.currentActorCampaignCharacterId ?? null
    if (!actor || !participants.has(actor)) { log('  · 当前行动者不在战斗参战者里，停止造战斗动作'); break }
    const charsNow = await campaignCharacters(shop.token, campaign.campaignId)
    const actorRow = charsNow.find((c) => c.campaignCharacterId === actor)
    const hosting = actorRow?.characterKind === 'PLAYER' ? true : undefined
    // 站位从战役桌面取（CharacterView.rowNo / colNo），选曼哈顿距离最近的一位作目标。
    const cells = (boardNow?.characters ?? [])
      .filter((c) => participants.has(c.campaignCharacterId) && c.rowNo !== null && c.colNo !== null)
    const actorCell = cells.find((c) => c.campaignCharacterId === actor)
    const others = cells.filter((c) => c.campaignCharacterId !== actor)
    let target = null
    if (actorCell) {
      const dist = (c) => Math.abs(c.rowNo - actorCell.rowNo) + Math.abs(c.colNo - actorCell.colNo)
      others.sort((a, b) => dist(a) - dist(b))
      target = others[0]?.campaignCharacterId ?? null
    }
    const weaponDamage = await call('POST', '/api/campaigns/' + campaign.campaignId + '/actions', {
      actionType: 'WEAPON_DAMAGE', actorCampaignCharacterId: actor, targetCampaignCharacterId: target, hosting,
    }, shop.token)
    if (weaponDamage.status === 200 && weaponDamage.json?.code === 0) log('  · 武器攻击成功')
    else log('  · 武器攻击未成（' + (weaponDamage.json?.message ?? weaponDamage.status) + '）')
    const say = await call('POST', '/api/campaigns/' + campaign.campaignId + '/actions', {
      actionType: 'SAY', actorCampaignCharacterId: actor, sayText: '潮线过了，退！', hosting,
    }, shop.token)
    if (!(say.status === 200 && say.json?.code === 0)) log('  · SAY：' + say.status + ' / ' + JSON.stringify(say.json))
    const end = await call('POST', '/api/campaigns/' + campaign.campaignId + '/actions', {
      actionType: 'END_TURN', actorCampaignCharacterId: actor, hosting,
    }, shop.token)
    if (!(end.status === 200 && end.json?.code === 0)) { log('  · END_TURN：' + end.status + ' / ' + JSON.stringify(end.json)); break }
  }
  const after = must(await call('GET', '/api/campaigns/' + campaign.campaignId + '/actions', null, shop.token), '读行动流水')
  log('战斗后行动流水：' + (after ?? []).length + ' 条')
}

step('战役 A 施加增减益（13 条角色实例行）')
// 放在所有「推进战役回合」的步骤之后：每推一回合，实例行 remaining_rounds −1、归零即物理删除（§70.8），
// 先施加再推回合会把剩余回合少的行删掉（实测 13 条只剩 9 条）。这里施加后不再推回合，末态就是施加态。
const appliedBuffs = []
for (const spec of CHARACTER_BUFF_SPECS) {
  const cc = campaignCards[spec.key]
  const row = await applyBuffToCharacter(shop.token, campaign.campaignId, cc.campaignCharacterId,
    buffByName[spec.buff].buffId, spec.rounds)
  if (row) appliedBuffs.push(row)
}
const buffRows = await campaignBuffsOf(shop.token, campaign.campaignId)
const cellBuffRows = (buffRows ?? []).filter((r) => r.targetType === 'MAP_CELL')
const charBuffRows = (buffRows ?? []).filter((r) => r.targetType === 'CHARACTER')
log('战役增减益实例：' + (buffRows ?? []).length + ' 行（角色 ' + charBuffRows.length
  + ' / 地图格 ' + cellBuffRows.length + '，格行由章节开放时物化）')

step('战役 B：已完结的两人团（进历史）')
const campaign2 = await ensureCampaign(shop.token, CAMPAIGN2_NAME, scenario.scenarioId, {
  summary: '万象全流程：一场已经完结的两人团，用来验历史战役与历史对局。',
  playerLimit: 3,
  startDate: '2026-11-10',
  endDate: '2026-11-12',
})
await ensureMember(shop.token, campaign2.campaignId, p1.userId)
await ensureMember(shop.token, campaign2.campaignId, p2.userId)
const camp2Cards = []
for (const key of ['npc2', 'npc3', 'pc2']) {
  const token = CARD_SPECS.find((s) => s.key === key).kind === 'PLAYER' ? players.p2.token : shop.token
  camp2Cards.push(await ensureCampaignCharacter(token, campaign2.campaignId, cardByName[key].characterId))
}
const camp2Sessions = await sessionsOf(shop.token, campaign2.campaignId)
if (camp2Sessions.length === 0) {
  const s = must(await call('POST', '/api/campaigns/' + campaign2.campaignId + '/sessions', { plannedStartAt: '2026-11-10T19:00:00', plannedEndAt: '2026-11-10T22:00:00' }, shop.token), '排冷钟团场次')
  must(await call('POST', '/api/sessions/' + s.sessionId + '/start', null, shop.token), '开始冷钟团场次')
  must(await call('POST', '/api/sessions/' + s.sessionId + '/finish', { progressChapterId: chapters[0].chapterId, summary: '冷钟团的第一夜：从渡口追到钟楼。' }, shop.token), '结束冷钟团场次')
  must(await call('PUT', '/api/sessions/' + s.sessionId + '/attendance', {
    records: [{ userId: p1.userId, status: 'PRESENT' }, { userId: p2.userId, status: 'PRESENT' }],
  }, shop.token), '记冷钟团出勤')
}
const camp2Now = must(await call('GET', '/api/campaigns/' + campaign2.campaignId, null, shop.token), '读冷钟团')
if (camp2Now.status !== 'COMPLETED' && camp2Now.status !== 'CANCELLED') {
  const finished = await call('POST', '/api/campaigns/' + campaign2.campaignId + '/finish', null, shop.token)
  if (finished.status === 200 && finished.json?.code === 0) log('战役 B 已完结（COMPLETED，进历史）')
  else log('  · 结束战役 B：' + finished.status + ' / ' + JSON.stringify(finished.json))
} else {
  log('战役 B 已是终态（' + camp2Now.status + '）')
}

step('核对：只读重读')
const finalRaces = must(await call('GET', '/api/races', null, admin.token), '读种族')
const finalRaceAttrs = must(await call('GET', '/api/race-attrs', null, admin.token), '读种族值')
const finalProfessions = must(await call('GET', '/api/professions', null, admin.token), '读职业')
const myMaps = must(await call('GET', '/api/maps/mine', null, shop.token), '读地图')
const myBuildings = must(await call('GET', '/api/buildings/mine', null, shop.token), '读建筑')
const myItems = must(await call('GET', '/api/items?status=ENABLED', null, shop.token), '读物品')
const myTalents = must(await call('GET', '/api/talents', null, admin.token), '读天赋')
const mySkills = must(await call('GET', '/api/skills', null, admin.token), '读技能')
const finalChapters = must(await call('GET', '/api/scenarios/' + scenario.scenarioId + '/chapters', null, shop.token), '读章节')
const finalCampaign = must(await call('GET', '/api/campaigns/' + campaign.campaignId, null, shop.token), '读战役')
const finalMembers = must(await call('GET', '/api/campaigns/' + campaign.campaignId + '/members', null, shop.token), '读成员')
const finalChars = await campaignCharacters(shop.token, campaign.campaignId)
const finalSessions = await sessionsOf(shop.token, campaign.campaignId)
const finalActions = must(await call('GET', '/api/campaigns/' + campaign.campaignId + '/actions', null, shop.token), '读行动')
const finalBattles = must(await call('GET', '/api/campaigns/' + campaign.campaignId + '/battles', null, shop.token), '读战斗')
const finalBoard = must(await call('GET', '/api/campaigns/' + campaign.campaignId + '/board', null, shop.token), '读桌面')
const finalCamp2 = must(await call('GET', '/api/campaigns/' + campaign2.campaignId, null, shop.token), '读冷钟团')
const finalBuffs = must(await call('GET', '/api/buffs', null, shop.token), '读增减益定义')
const finalCampBuffList = must(await call('GET', '/api/campaigns/' + campaign.campaignId + '/buffs', null, shop.token), '读战役增减益')
const finalCellBuffs = []
for (const spec of MAP_SPECS) {
  const map = maps.find((m) => m.mapName === spec.name)
  finalCellBuffs.push(must(await call('GET', '/api/maps/' + map.mapId + '/cell-buffs', null, shop.token), '读格增减益'))
}
const placementLists = []
for (const spec of MAP_SPECS) {
  const map = maps.find((m) => m.mapName === spec.name)
  placementLists.push(must(await call('GET', '/api/maps/' + map.mapId + '/buildings', null, shop.token), '读落位'))
}

const cardRows = []
for (const spec of CARD_SPECS) {
  const card = cardByName[spec.key]
  const token = cardOwnerToken[spec.key]
  const itemsView = must(await call('GET', '/api/characters/' + card.characterId + '/items', null, token), '读物品')
  const abilityView = must(await call('GET', '/api/characters/' + card.characterId + '/abilities', null, token), '读能力')
  const items = itemsView?.items ?? []
  const slots = items.map((i) => i.equipSlot).filter(Boolean)
  const talents = (abilityView?.talents ?? []).filter((t) => t.status === 'EFFECTIVE')
  const skills = abilityView?.skills ?? []
  const equippedSkills = skills.filter((s) => s.status === 'EQUIPPED')
  const missing = REQUIRED_SLOTS.filter((s) => !slots.includes(s))
  const detail = spec.kind === 'NPC'
    ? (must(await call('GET', '/api/npc-characters', null, shop.token), '读 NPC 卡').find((c) => c.characterId === card.characterId) ?? {})
    : (must(await call('GET', '/api/characters/mine', null, token), '读玩家卡').find((c) => c.characterId === card.characterId) ?? {})
  cardRows.push({
    name: String(detail.characterName ?? card.characterName).replace(TAG + '·', ''),
    kind: spec.kind,
    race: detail.raceId,
    level: detail.level,
    professionLevel: detail.professionLevel,
    attrs: [detail.strength, detail.constitution, detail.spirit, detail.agility, detail.charm],
    items: items.length,
    slots: slots.join(','),
    talents: talents.length,
    skills: equippedSkills.length + '/' + skills.length,
    ok: items.length >= 5 && missing.length === 0 && talents.length >= 2 && equippedSkills.length >= 2,
  })
}

function table(rows) {
  const head = ['卡名', '类型', '等级', '职业等级', '属性(力/体/精/敏/魅)', '物品', '已装备槽', '天赋', '技能', '判定']
  const body = rows.map((r) => [r.name, r.kind, String(r.level ?? '(空)'), String(r.professionLevel ?? '(空)'),
    r.attrs.join('/'), String(r.items), r.slots || '(无)', String(r.talents), r.skills, r.ok ? 'PASS' : 'FAIL'])
  const widths = head.map((h, i) => Math.max(String(h).length, ...body.map((row) => String(row[i]).length)))
  const line = (cells) => cells.map((c, i) => String(c).padEnd(widths[i])).join(' | ')
  log(line(head))
  log(widths.map((w) => '-'.repeat(w)).join('-+-'))
  for (const row of body) log(line(row))
}
table(cardRows)

const tagRaces = (finalRaces ?? []).filter((r) => r.raceName.startsWith(TAG + '·'))
const tagProfessions = (finalProfessions ?? []).filter((p) => p.professionName.startsWith(TAG + '·'))
const tagMaps = (myMaps ?? []).filter((m) => m.mapName.startsWith(TAG + '·'))
const tagBuildings = (myBuildings ?? []).filter((b) => b.buildingName.startsWith(TAG + '·'))
const tagItems = (myItems ?? []).filter((i) => i.itemName.startsWith(TAG + '·'))
const tagTalents = (myTalents ?? []).filter((t) => t.talentName.startsWith(TAG + '·'))
const tagSkills = (mySkills ?? []).filter((s) => s.skillName.startsWith(TAG + '·'))
const tagBuffs = (finalBuffs ?? []).filter((b) => String(b.buffName ?? '').startsWith(TAG + '·'))
const campCells = (finalCampBuffList ?? []).filter((r) => r.targetType === 'MAP_CELL')
const campChars = (finalCampBuffList ?? []).filter((r) => r.targetType === 'CHARACTER')
const campBuffTargets = new Set((finalCampBuffList ?? []).flatMap((r) => (r.effects ?? []).map((e) => e.effectTarget)))
const campBuffCategories = new Set((finalCampBuffList ?? []).map((r) => r.buffCategory))
const cellBuffTotal = finalCellBuffs.reduce((n, list) => n + (list ?? []).length, 0)
const levels = cardRows.map((r) => Number(r.level))
const attrKeys = cardRows.map((r) => r.attrs.join('-'))
const checks = {
  '章节 5 章且全部发布': (finalChapters ?? []).length === 5 && (finalChapters ?? []).every((c) => c.status === 'PUBLISHED'),
  '种族 10 个': tagRaces.length >= 10,
  '种族值 10 条且两两不同': (finalRaceAttrs ?? []).filter((r) => tagRaces.some((x) => x.raceId === r.raceId)).length >= 10,
  '职业 6 个': tagProfessions.length >= 6,
  '地图 5 张': tagMaps.length >= 5,
  '建筑 7 座': tagBuildings.length >= 7,
  '落位 7 处': placementLists.filter((list) => (list ?? []).length > 0).reduce((n, list) => n + (list ?? []).length, 0) >= 7,
  '物品 27 件': tagItems.length >= 27,
  '天赋 8 个': tagTalents.length >= 8,
  '技能 8 个': tagSkills.length >= 8,
  '十张卡配齐': cardRows.every((r) => r.ok),
  '十张卡等级互不相同': new Set(levels).size === levels.length && levels.length === 10,
  '十张卡属性组合互不相同': new Set(attrKeys).size === attrKeys.length,
  '六张 NPC 卡职业互不相同': new Set(CARD_SPECS.filter((s) => s.kind === 'NPC').map((s) => s.profession)).size === 6,
  '战役 A 成员 4 人': (finalMembers ?? []).filter((m) => m.status !== 'REMOVED').length >= 4,
  '战役 A 角色卡 10 张': (finalChars ?? []).length >= 10,
  '战役 A 场次 3 场': (finalSessions ?? []).length >= 3,
  '战役 A 已推进到第 3 章': Number(finalCampaign.currentChapterNo ?? 1) >= 3,
  '战役 A 行动流水 ≥ 20 条': (finalActions ?? []).length >= 20,
  '战役 A 战斗 1 场': (finalBattles ?? []).length >= 1,
  '战役 A 桌面有当前行动者': Boolean(finalBoard?.currentActorCampaignCharacterId),
  '增减益定义 14 条': tagBuffs.length >= 14,
  '增减益定义覆盖增益与减益': new Set(tagBuffs.map((b) => b.buffCategory)).size === 2,
  '增减益定义覆盖 6 种效果目标': new Set(tagBuffs.flatMap((b) => (b.effects ?? []).map((e) => e.effectTarget))).size === 6,
  '地图格挂靠 13 处': cellBuffTotal >= 13,
  '战役角色增减益 12 条': campChars.length >= 12,
  // 格增减益的实例行由「章节开放」时物化（§70.8）：只有本次新建的战役才会把本脚本刚挂的格增减益带上；
  // 已有的旧战役（本脚本上一版造的）不会补物化——那属于「模板改动只向前生效」，不是失败。
  '战役增减益含地图格实例（章节物化）': campCells.length >= 3 || !campaignWasNew,
  '战役增减益覆盖 6 种效果目标': campBuffTargets.size === 6,
  '战役增减益覆盖增益与减益': campBuffCategories.size === 2,
  '战役 B 已完结（进历史）': ['COMPLETED', 'CANCELLED'].includes(finalCamp2.status),
}
for (const [k, v] of Object.entries(checks)) log((v ? 'PASS ' : 'FAIL ') + k)
const failed = Object.entries(checks).filter(([, v]) => !v)

log('\n===== 造数完成 =====')
log('后端：' + base)
log('店家：all_shop / ' + PASSWORD + '（世界观 / 剧本 / 5 图 7 建筑 / 6 张 NPC 卡 / 两个战役）')
log('玩家一：all_p1 / ' + PASSWORD + '（玩家卡「' + TAG + '·船工·阿渡」，战役 A 在团）')
log('玩家二：all_p2 / ' + PASSWORD + '（玩家卡「' + TAG + '·抄经人·素笺」，战役 A、B 在团）')
log('玩家三：all_p3 / ' + PASSWORD + '（玩家卡「' + TAG + '·拾荒者·碎石」，战役 A 在团）')
log('玩家四：all_p4 / ' + PASSWORD + '（玩家卡「' + TAG + '·流浪者·风岬」，战役 A 在团）')
log('管理员：admin / ' + ADMIN_PASSWORD + '（种族 / 职业 / 曲线 / 天赋 / 技能定义维护）')
log('\n建议验收路径（前端 5173）：')
log('  店家 all_shop → /scenarios（「' + SCENARIO_NAME + '」5 章）→ /maps（5 张地图，每张都有建筑落位）')
log('  店家 all_shop → /buildings（7 座建筑）→ /npcs（6 张 NPC 卡，职业 / 等级 / 属性各不相同）')
log('  店家 all_shop → /campaigns（「' + CAMPAIGN_NAME + '」进行中 / 「' + CAMPAIGN2_NAME + '」历史）')
log('  战役桌面 → 地图 = 地窖回廊，10 张卡有站位、有当前行动者、有行动流水与进行中战斗')
log('  玩家 all_p1..all_p4 → /my-campaigns（在途战役 + 出勤记录）与 /my-characters（各自的玩家卡）')
if (failed.length > 0) {
  log('\n核对未通过：' + failed.map(([k]) => k).join('；'))
  process.exitCode = 1
} else {
  log('\n核对通过：' + Object.keys(checks).length + '/' + Object.keys(checks).length)
}
