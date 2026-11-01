/**
 * flyfish_prd 批次 63 —— 「默认封面 / 默认立绘」验收用的测试数据脚本。
 *
 * 走**真实 HTTP 接口**，不直连数据库、不改产品代码。
 *
 * 前置：
 *   1. 后端已起：`.\start.ps1 -Demo -Reset`（Demo 只提供基础分类定义与 admin 账号）
 *   2. 前端可选（本脚本不需要）
 *
 * 用法：
 *   node tools/demo/seed-portrait-demo.mjs
 *   BASE=http://127.0.0.1:9090 node tools/demo/seed-portrait-demo.mjs   # 换端口
 *
 * 幂等口径（按名字 / 登录名查，已存在就复用，不重复建）：
 *   - 账号：登录失败才建；建失败（已存在）则直接登录
 *   - 世界观 / 剧本 / 章节 / 地图 / 种族 / 职业 / 物品 / 天赋 / 技能 / 战役：按名查，已存在复用
 *   - 角色卡：按「卡主 + 类别 + 名」查，已存在复用
 *   - 场次：该战役已有场次就整块跳过（要重建请 `.\start.ps1 -Reset`）
 *
 * 产出（= 用户可以点的验收数据）：
 *   - 1 个店家组 + 1 个店家 + 2 个玩家
 *   - 1 个世界观（默认封面）+ 1 个剧本（默认封面）+ 3 章（全部发布后发布剧本）+ 书架
 *   - 每章一张地图（第一章 8×8、第二章 8×8、第三章 6×6）
 *   - 1 个战役，2 个玩家入团
 *   - 3 张角色卡（1 NPC + 2 玩家），**全部等级 5**，种族 / 性别 / 职业 / 属性 / 物品 / 天赋 / 技能各不相同
 *   - 第 1 场已结束，进度章节 = **第一章**（= 战役推进到第一章末尾）
 *   - **第二章地图已建好**，NPC 与两个玩家都可以进入（脚本不预放置位置，由用户手点）
 *
 * 结尾打印核对表并做断言；不达标退出码非 0。
 */
const base = (process.env.BASE ?? 'http://127.0.0.1:8080').replace(/\/$/, '')
const TAG = '立绘验收'
const SHOP_GROUP = TAG + '组'
const SHOP_LOGIN = 'pd_shop'
const PLAYER_A_LOGIN = 'pd_player_a'
const PLAYER_B_LOGIN = 'pd_player_b'
const PASSWORD = 'Accept1234'

const WORLDVIEW_TITLE = TAG + '·世界观'
const SCENARIO_NAME = TAG + '·三章剧本'
const SHELF_NAME = TAG + '·书架'
const CAMPAIGN_NAME = TAG + '·战役'
const CHAPTERS = [
  { no: 1, name: TAG + '·第一章·渡口', content: '众人在雾里上了岸，码头空无一人。', rows: 8, cols: 8 },
  { no: 2, name: TAG + '·第二章·钟楼', content: '钟声从镇子中央传来，一下，又一下。', rows: 8, cols: 8 },
  { no: 3, name: TAG + '·第三章·地窖', content: '地窖的门被从里面锁上了。', rows: 6, cols: 6 },
]
const RACES = [
  { name: '人类', desc: '适应力最强的种族，什么都学得会。' },
  { name: '精灵', desc: '长寿而敏感，天生与魔法亲近。' },
  { name: '矮人', desc: '生于石下，手艺与酒量都硬。' },
]
const PROFESSIONS = [
  { name: '战士', desc: '正面接战、以力破巧。' },
  { name: '法师', desc: '以知识为刃，操纵元素。' },
  { name: '盗贼', desc: '开锁、潜行、翻墙，样样精通。' },
]

/**
 * 三张角色卡。**种族 / 性别 / 职业 / 属性 / 物品 / 天赋 / 技能五项各不相同**——
 * 这正是用户第 6 条要的「NPC 和玩家有各不相同的物品、天赋、技能、装备、属性」。
 * 等级统一 5（用户口径「NPC 和玩家等级默认为 5」）。
 *
 * 属性必须满足 §25.2 第 5 条：Σ(属性 − 种族值) == 10，而种族值本期全空（按 0 读），
 * 所以五项之和必须**恰好等于 10**。
 *
 * `kind` 决定走哪个端点：NPC 走 `/api/npc-characters`（店家建），玩家卡走 `/api/characters`（玩家本人建）。
 */
const CARDS = [
  {
    key: 'npc',
    keyName: 'NPC',
    kind: 'NPC',
    name: TAG + '·守夜人',
    race: '精灵',
    gender: 'M',
    profession: '战士',
    background: '守夜人，在钟楼守了三十年。',
    // Σ = 4 + 2 + 1 + 2 + 1 = 10
    attrs: { strength: 4, constitution: 2, spirit: 1, agility: 2, charm: 1 },
    items: [
      { name: TAG + '·长柄战斧', type: 'WEAPON', volume: 3, weaponDamage: 6, handHoldMode: 'TWO_HAND', attackRange: 1, useRange: 1, desc: '守夜人的旧斧。' },
      { name: TAG + '·铜制头盔', type: 'ARMOR', armorPart: 'HEAD', volume: 2, desc: '一顶普通的铜盔。' },
      { name: TAG + '·铁鳞胸甲', type: 'ARMOR', armorPart: 'BODY', volume: 3, desc: '鳞片编成的胸甲。' },
      { name: TAG + '·粗布绑腿', type: 'ARMOR', armorPart: 'LEG', volume: 1, desc: '磨旧了的绑腿。' },
      { name: TAG + '·行囊', type: 'BACKPACK', volume: 1, capacity: 20, desc: '能装下不少东西。' },
    ],
    equip: [TAG + '·长柄战斧', TAG + '·铜制头盔', TAG + '·铁鳞胸甲', TAG + '·粗布绑腿'],
    talents: [TAG + '·夜眼', TAG + '·守誓'],
    skills: [TAG + '·盾墙', TAG + '·挑衅'],
  },
  {
    key: 'playerA',
    keyName: '玩家A',
    kind: 'PLAYER',
    login: PLAYER_A_LOGIN,
    name: TAG + '·抄书人',
    race: '人类',
    gender: 'M',
    profession: '法师',
    background: '从学院逃出来的抄书人。',
    // Σ = 1 + 2 + 4 + 2 + 1 = 10
    attrs: { strength: 1, constitution: 2, spirit: 4, agility: 2, charm: 1 },
    items: [
      { name: TAG + '·燧发短铳', type: 'WEAPON', volume: 2, weaponDamage: 4, handHoldMode: 'ONE_HAND', attackRange: 3, useRange: 1, desc: '学院里偷出来的。' },
      { name: TAG + '·布制尖帽', type: 'ARMOR', armorPart: 'HEAD', volume: 1, desc: '尖顶的布帽。' },
      { name: TAG + '·学者长袍', type: 'ARMOR', armorPart: 'BODY', volume: 2, desc: '印满批注的长袍。' },
      { name: TAG + '·皮护腿', type: 'ARMOR', armorPart: 'LEG', volume: 1, desc: '硬皮护腿。' },
      { name: TAG + '·书包', type: 'BACKPACK', volume: 1, capacity: 15, desc: '装书的包。' },
    ],
    equip: [TAG + '·燧发短铳', TAG + '·布制尖帽', TAG + '·学者长袍', TAG + '·皮护腿'],
    talents: [TAG + '·过目不忘'],
    skills: [TAG + '·火花箭', TAG + '·霜缚', TAG + '·疾风步'],
  },
  {
    key: 'playerB',
    keyName: '玩家B',
    kind: 'PLAYER',
    login: PLAYER_B_LOGIN,
    name: TAG + '·撬锁匠',
    race: '矮人',
    gender: 'F',
    profession: '盗贼',
    background: '开锁快过说话。',
    // Σ = 2 + 3 + 1 + 4 + 0 = 10（charm 0 是允许的：只要求非负）
    attrs: { strength: 2, constitution: 3, spirit: 1, agility: 4, charm: 0 },
    items: [
      { name: TAG + '·细刃匕首', type: 'WEAPON', volume: 1, weaponDamage: 3, handHoldMode: 'ONE_HAND', attackRange: 1, useRange: 1, desc: '细长、没有护手。' },
      { name: TAG + '·皮兜帽', type: 'ARMOR', armorPart: 'HEAD', volume: 1, desc: '遮住脸的皮帽。' },
      { name: TAG + '·暗色皮甲', type: 'ARMOR', armorPart: 'BODY', volume: 2, desc: '不反光的皮甲。' },
      { name: TAG + '·软底靴', type: 'ARMOR', armorPart: 'LEG', volume: 1, desc: '走路没有声音。' },
      { name: TAG + '·窃贼工具包', type: 'BACKPACK', volume: 1, capacity: 12, desc: '钩子、撬棍、细线。' },
      { name: TAG + '·伤药', type: 'CONSUMABLE', volume: 1, stackable: 1, healAmount: 8, desc: '苦得很。' },
    ],
    equip: [TAG + '·细刃匕首', TAG + '·皮兜帽', TAG + '·暗色皮甲', TAG + '·软底靴'],
    talents: [TAG + '·轻手轻脚', TAG + '·顺手牵羊'],
    skills: [TAG + '·背刺'],
  },
]

const TALENTS = [
  { name: TAG + '·夜眼', desc: '黑暗中也能看清。', type: 'GENERAL', level: 1, effect: '视野不受黑暗影响' },
  { name: TAG + '·守誓', desc: '发过的誓不会忘。', type: 'GENERAL', level: 2, effect: '意志判定 +1' },
  { name: TAG + '·过目不忘', desc: '读过的书都能背。', type: 'GENERAL', level: 1, effect: '知识判定 +2' },
  { name: TAG + '·轻手轻脚', desc: '走路几乎没有声音。', type: 'GENERAL', level: 1, effect: '潜行判定 +2' },
  { name: TAG + '·顺手牵羊', desc: '手比眼快。', type: 'GENERAL', level: 3, effect: '盗窃判定 +3' },
]
const SKILLS = [
  { name: TAG + '·盾墙', desc: '举起盾牌挡住一线。', type: 'ACTIVE', level: 1, pointType: 'PROFESSION', cost: 2, effect: '本回合防御 +2' },
  { name: TAG + '·挑衅', desc: '把敌人的注意力引过来。', type: 'ACTIVE', level: 2, pointType: 'PROFESSION', cost: 3, effect: '目标本回合只能攻击你' },
  { name: TAG + '·火花箭', desc: '指尖弹出一颗火星。', type: 'ACTIVE', level: 1, pointType: 'MIND', cost: 4, effect: '造成火焰伤害' },
  { name: TAG + '·霜缚', desc: '把脚下的水汽冻成冰。', type: 'ACTIVE', level: 2, pointType: 'MIND', cost: 5, effect: '目标减速' },
  { name: TAG + '·疾风步', desc: '一步跨出很远。', type: 'ACTIVE', level: 1, pointType: 'MIND', cost: 3, effect: '移动不消耗体力' },
  { name: TAG + '·背刺', desc: '从背后捅进去。', type: 'ACTIVE', level: 3, pointType: 'MIND', cost: 4, effect: '伤害翻倍' },
]

let stepNo = 0
function step(name) {
  stepNo += 1
  console.log(`\n[${String(stepNo).padStart(2, '0')}] ${name}`)
}
function log(msg) {
  console.log('   ' + msg)
}

async function call(method, path, body, token) {
  const res = await fetch(base + path, {
    method,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
    },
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
async function tryCall(method, path, body, token) {
  try {
    return await call(method, path, body, token)
  } catch (err) {
    return { status: -1, json: { code: -1, message: String(err) } }
  }
}

async function login(loginName, password) {
  const r = await call('POST', '/api/auth/login', { loginName, password })
  if (r.status !== 200 || r.json?.code !== 0) return null
  return {
    token: r.json.data.token,
    userId: r.json.data.userId,
    userType: r.json.data.userType,
    nickname: r.json.data.nickname,
  }
}
async function register(loginName, nickname, password) {
  const r = await call('POST', '/api/auth/register',
    { loginName, password, nickname, groupId: groupId ?? undefined })
  if (r.status === 200 && r.json?.code === 0) return r.json.data
  return null
}

let groupId = null

async function main() {
  console.log(`目标后端：${base}`)
  console.log(`产出标签：${TAG}`)

  // ---------- 1. 管理员 ----------
  step('登录管理员')
  const admin = await login('admin', process.env.ADMIN_PASSWORD ?? 'Admin12345')
  if (!admin) throw new Error('管理员登录失败（默认 admin / Admin12345；改过密码请设 ADMIN_PASSWORD）')
  log(`管理员 ${admin.nickname}`)

  // ---------- 2. 店家组 ----------
  step('确保店家组存在')
  const groups = must(await call('GET', '/api/shop-groups', null, null), '读公开分组')
  const existingGroup = groups.find((g) => g.groupName === SHOP_GROUP)
  if (existingGroup) {
    groupId = existingGroup.groupId
    log(`复用分组 ${SHOP_GROUP}`)
  } else {
    groupId = must(await call('POST', '/api/admin/shop-groups', { groupName: SHOP_GROUP }, admin.token), '建分组').groupId
    log(`新建分组 ${SHOP_GROUP}`)
  }

  // ---------- 3. 账号 ----------
  step('确保三个账号存在（店家 + 2 玩家）')
  async function ensureUser(loginName, userType, nickname) {
    let session = await login(loginName, PASSWORD)
    if (session) {
      log(`复用账号 ${loginName}`)
      return session
    }
    // 两条建号通道是**分开的**（Q-48 口径）：
    //   玩家 → 公开注册 `POST /api/auth/register`（可带 groupId 直接进组）
    //   店家 → 管理员建号 `POST /api/admin/shops`（店家不能自行注册）
    const r =
      userType === 'PLAYER'
        ? await tryCall('POST', '/api/auth/register', { loginName, password: PASSWORD, nickname, groupId })
        : await tryCall('POST', '/api/admin/shops',
            { loginName, password: PASSWORD, nickname, phone: null, groupId }, admin.token)
    if (r.status === 200 && r.json?.code === 0) {
      session = await login(loginName, PASSWORD)
      if (!session) throw new Error(`建号成功但登录失败：${loginName}`)
      log(`新建并登录 ${loginName}`)
      return session
    }
    // 已存在（或别的原因失败）时再试一次登录：脚本要幂等，重跑不能炸
    session = await login(loginName, PASSWORD)
    if (session) {
      log(`复用账号 ${loginName}（建号被拒，已存在）`)
      return session
    }
    throw new Error(`建号失败 ${loginName}：HTTP ${r.status} / ${JSON.stringify(r.json)}`)
  }

  const shop = await ensureUser(SHOP_LOGIN, 'SHOP', TAG + '店家')
  const playerA = await ensureUser(PLAYER_A_LOGIN, 'PLAYER', TAG + '玩家A')
  const playerB = await ensureUser(PLAYER_B_LOGIN, 'PLAYER', TAG + '玩家B')

  // 三个账号必须同组（拉人要求同组，应用层校验第 43 条）
  for (const [who, session] of [['店家', shop], ['玩家A', playerA], ['玩家B', playerB]]) {
    const me = must(await call('GET', '/api/users/me', null, session.token), `读 ${who} 资料`)
    if (me.groupId !== groupId) {
      must(await call('POST', `/api/admin/users/${session.userId}/group`, { groupId }, admin.token),
        `把 ${who} 改组`)
      log(`${who} 已改组到 ${SHOP_GROUP}`)
    }
  }

  // ---------- 4. 种族 / 职业 ----------
  step('确保种族与职业定义存在')
  async function ensureRace(name, desc) {
    const rows = must(await call('GET', '/api/races?status=ENABLED', null, admin.token), '读种族')
    const hit = rows.find((r) => r.raceName === name)
    if (hit) {
      log(`复用种族 ${name}`)
      return hit.raceId
    }
    const created = must(await call('POST', '/api/races',
      { raceName: name, raceDesc: desc }, admin.token), `建种族 ${name}`)
    log(`新建种族 ${name}`)
    return created.raceId
  }
  async function ensureProfession(name, desc) {
    const rows = must(await call('GET', '/api/professions?status=ENABLED', null, admin.token), '读职业')
    const hit = rows.find((p) => p.professionName === name)
    if (hit) {
      log(`复用职业 ${name}`)
      return hit.professionId
    }
    const created = must(await call('POST', '/api/professions',
      { professionName: name, professionDesc: desc }, admin.token), `建职业 ${name}`)
    log(`新建职业 ${name}`)
    return created.professionId
  }
  const raceIds = {}
  for (const r of RACES) raceIds[r.name] = await ensureRace(r.name, r.desc)
  const professionIds = {}
  for (const p of PROFESSIONS) professionIds[p.name] = await ensureProfession(p.name, p.desc)

  // ---------- 5. 世界观 ----------
  step('确保世界观存在（用默认封面）')
  let worldviewId = null
  {
    const mine = must(await call('GET', '/api/worldviews', null, shop.token), '读我的世界观')
    const hit = mine.find((w) => w.worldviewTitle === WORLDVIEW_TITLE)
    if (hit) {
      worldviewId = hit.worldviewId
      log(`复用世界观（coverIsDefault=${hit.coverIsDefault}）`)
    } else {
      const created = must(await call('POST', '/api/worldviews',
        { worldviewTitle: WORLDVIEW_TITLE, worldviewContent: '雾、钟声、还有一座不该亮的灯塔。\n**这里允许 Markdown，但只按纯文本展示。**' },
        shop.token), '建世界观')
      worldviewId = created.worldviewId
      log(`新建世界观（coverIsDefault=${created.coverIsDefault}）`)
    }
  }

  // ---------- 6. 剧本 + 3 章 ----------
  step('确保剧本存在（3 章，全部发布后发布剧本）')
  let scenarioId = null
  let chapterIds = []
  {
    const mine = must(await call('GET', '/api/scenarios/mine', null, shop.token), '读我的剧本')
    const hit = mine.find((s) => s.scenarioName === SCENARIO_NAME)
    if (hit) {
      scenarioId = hit.scenarioId
      log(`复用剧本（coverIsDefault=${hit.coverIsDefault}）`)
    } else {
      const created = must(await call('POST', '/api/scenarios',
        { scenarioName: SCENARIO_NAME, scenarioSummary: '三个人、一座灯塔、三章故事。', worldviewId },
        shop.token), '建剧本')
      scenarioId = created.scenarioId
      log(`新建剧本（coverIsDefault=${created.coverIsDefault}）`)
    }
    const chapters = must(await call('GET', `/api/scenarios/${scenarioId}/chapters`, null, shop.token), '读章节')
    for (const spec of CHAPTERS) {
      const found = chapters.find((c) => c.chapterNo === spec.no)
      if (found) {
        chapterIds.push(found.chapterId)
        log(`复用章节 ${found.chapterName}（${found.status}）`)
      } else {
        const created = must(await call('POST', `/api/scenarios/${scenarioId}/chapters`,
          { chapterNo: spec.no, chapterName: spec.name, chapterContent: spec.content }, shop.token),
          `建章节 ${spec.no}`)
        chapterIds.push(created.chapterId)
        log(`新建章节 ${created.chapterName}`)
      }
    }
    // 逐章发布再发布剧本（剧本发布的前置是所有章已发布）
    for (const chapterId of chapterIds) {
      const detail = must(await call('GET', `/api/chapters/${chapterId}`, null, shop.token), '读章节详情')
      if (detail.status !== 'PUBLISHED') {
        must(await call('POST', `/api/chapters/${chapterId}/publish`, {}, shop.token), '发布章节')
      }
    }
    const scenarioNow = must(await call('GET', `/api/scenarios/${scenarioId}`, null, shop.token), '读剧本')
    if (scenarioNow.status !== 'PUBLISHED') {
      must(await call('POST', `/api/scenarios/${scenarioId}/publish`, {}, shop.token), '发布剧本')
      log('剧本已发布')
    } else {
      log('剧本已是已发布状态')
    }
  }

  // ---------- 7. 书架 ----------
  step('确保书架存在并上架（开团前置）')
  {
    const shelves = must(await call('GET', '/api/bookshelves/mine', null, shop.token), '读书架')
    let shelf = shelves.find((s) => s.bookshelfName === SHELF_NAME)
    if (!shelf) {
      shelf = must(await call('POST', '/api/bookshelves', { bookshelfName: SHELF_NAME }, shop.token), '建书架')
      log('新建书架')
    } else {
      log('复用书架')
    }
    const detail = must(await call('GET', `/api/bookshelves/${shelf.bookshelfId}`, null, shop.token), '读书架详情')
    const shelved = (detail.scenarios ?? []).some((s) => s.scenarioId === scenarioId)
    if (!shelved) {
      must(await call('POST', `/api/bookshelves/${shelf.bookshelfId}/scenarios`,
        { scenarioId }, shop.token), '上架剧本')
      log('已上架')
    } else {
      log('剧本已在该书架上')
    }
  }

  // ---------- 8. 三张地图 ----------
  step('确保三章各有一张地图（第二章地图 = 用户验收「可进入第二章」的落点）')
  const mapIds = []
  for (let i = 0; i < CHAPTERS.length; i++) {
    const spec = CHAPTERS[i]
    const chapterId = chapterIds[i]
    const maps = must(await call('GET', '/api/maps/mine', null, shop.token), '读地图')
    const hit = maps.find((m) => m.chapterId === chapterId)
    if (hit) {
      mapIds.push(hit.mapId)
      log(`复用地图 ${hit.mapName}（${hit.rowCount}×${hit.colCount}）`)
      continue
    }
    const created = must(await call('POST', '/api/maps', {
      chapterId,
      mapName: TAG + '·第' + spec.no + '章图',
      rowCount: spec.rows,
      colCount: spec.cols,
      mapType: 'OUTDOOR',
      effectDesc: '验收用地图。',
    }, shop.token), `建地图 第${spec.no}章`)
    mapIds.push(created.mapId)
    log(`新建地图 ${created.mapName}（${created.rowCount}×${created.colCount}）`)

    // 铺一片空地 + 一圈墙，让桌面看起来像张图（不是全空气）
    const cells = []
    for (let r = 0; r < spec.rows; r++) {
      for (let c = 0; c < spec.cols; c++) {
        const edge = r === 0 || c === 0 || r === spec.rows - 1 || c === spec.cols - 1
        cells.push({
          rowNo: r,
          colNo: c,
          cellType: edge ? 'WALL' : 'FLOOR',
          passable: edge ? 0 : 1,
          moveCost: 1,
        })
      }
    }
    must(await call('PUT', `/api/maps/${created.mapId}/cells`, { cells }, shop.token), '写地图格')
    log(`  铺了 ${cells.length} 格（外圈墙 / 内部地板）`)
  }

  // ---------- 9. 物品 / 天赋 / 技能定义 ----------
  step('确保物品 / 天赋 / 技能定义存在')
  const itemIds = {}
  {
    const existing = must(await call('GET', '/api/items', null, shop.token), '读物品定义')
    for (const card of CARDS) {
      for (const it of card.items) {
        if (itemIds[it.name]) continue
        const hit = existing.find((x) => x.itemName === it.name)
        if (hit) {
          itemIds[it.name] = hit.itemId
          continue
        }
        const created = must(await call('POST', '/api/items', {
          itemName: it.name,
          itemType: it.type,
          armorPart: it.armorPart ?? null,
          volume: it.volume,
          capacity: it.capacity ?? null,
          itemDesc: it.desc,
          effectDesc: null,
          healAmount: it.healAmount ?? null,
          weaponDamage: it.weaponDamage ?? null,
          handHoldMode: it.handHoldMode ?? null,
          stackable: it.stackable ?? 0,
          isCurrency: 0,
          firstStrike: 0,
          attackRange: it.attackRange ?? null,
          useRange: it.useRange ?? null,
          effects: [],
        }, shop.token), `建物品 ${it.name}`)
        itemIds[it.name] = created.itemId
      }
    }
    log(`物品定义共 ${Object.keys(itemIds).length} 条`)
  }
  const talentIds = {}
  {
    const existing = must(await call('GET', '/api/talents', null, admin.token), '读天赋定义')
    for (const t of TALENTS) {
      const hit = existing.find((x) => x.talentName === t.name)
      if (hit) {
        talentIds[t.name] = hit.talentId
        continue
      }
      const created = must(await call('POST', '/api/talents', {
        talentName: t.name,
        talentDesc: t.desc,
        talentType: t.type,
        talentLevel: t.level,
        effectDesc: t.effect,
        firstStrike: 0,
        effects: [],
      }, admin.token), `建天赋 ${t.name}`)
      talentIds[t.name] = created.talentId
    }
    log(`天赋定义共 ${Object.keys(talentIds).length} 条`)
  }
  const skillIds = {}
  {
    const existing = must(await call('GET', '/api/skills', null, admin.token), '读技能定义')
    for (const s of SKILLS) {
      const hit = existing.find((x) => x.skillName === s.name)
      if (hit) {
        skillIds[s.name] = hit.skillId
        continue
      }
      const created = must(await call('POST', '/api/skills', {
        skillName: s.name,
        skillDesc: s.desc,
        skillType: s.type,
        skillLevel: s.level,
        effectDesc: s.effect,
        costDesc: null,
        costPointType: s.pointType,
        costAmount: s.cost,
        buffDurationRounds: null,
        firstStrike: 0,
        useRange: 1,
        effects: [],
      }, admin.token), `建技能 ${s.name}`)
      skillIds[s.name] = created.skillId
    }
    log(`技能定义共 ${Object.keys(skillIds).length} 条`)
  }

  // ---------- 10. 三张角色卡 ----------
  step('确保三张角色卡存在（等级 5，种族/性别/职业/属性各不相同）')
  const cardIds = {}
  const cardOwners = { npc: shop, playerA: playerA, playerB: playerB }
  for (const card of CARDS) {
    const owner = cardOwners[card.key]
    const listPath = card.kind === 'NPC' ? '/api/npc-characters' : '/api/characters/mine'
    const mine = must(await call('GET', listPath, null, owner.token), `读 ${card.keyName} 的卡`)
    const hit = mine.find((c) => c.characterName === card.name)
    if (hit) {
      cardIds[card.key] = hit.characterId
      log(`复用角色卡 ${hit.characterName}（Lv${hit.level}，portraitIsDefault=${hit.portraitIsDefault}）`)
      // 复用分支不保证数值对；下面统一做核对
      continue
    }
    const path = card.kind === 'NPC' ? '/api/npc-characters' : '/api/characters'
    const created = must(await call('POST', path, {
      characterName: card.name,
      gender: card.gender,
      raceId: raceIds[card.race],
      professionId: professionIds[card.profession],
      portraitUrl: null,          // 不给 = 用默认立绘（本批核心口径）
      background: card.background,
      level: 5,
      strength: card.attrs.strength,
      constitution: card.attrs.constitution,
      spirit: card.attrs.spirit,
      agility: card.attrs.agility,
      charm: card.attrs.charm,
    }, owner.token), `建角色卡 ${card.name}`)
    cardIds[card.key] = created.characterId
    log(`新建角色卡 ${created.characterName}（Lv${created.level}，portraitIsDefault=${created.portraitIsDefault}）`)
    must(await call('POST', `${path}/${created.characterId}/enable`, {}, owner.token), `启用 ${card.name}`)
  }

  // ---------- 11. 物品 / 装备 / 天赋 / 技能 ----------
  step('给三张卡配齐物品 / 装备 / 天赋 / 技能')
  for (const card of CARDS) {
    const owner = cardOwners[card.key]
    const characterId = cardIds[card.key]
    const isPlayerCard = card.kind === 'PLAYER'
    const held = must(await call('GET', `/api/characters/${characterId}/items`, null, owner.token), '读持有')
    const byName = new Map((held.items ?? []).map((it) => [it.itemName, it]))

    /**
     * 把一个物品定义发到这张卡上，返回它在这张卡上的持有行。
     *
     * **NPC 卡与玩家卡走的是两条不同的通道**（§26.3 / §31.5「玩家卡物品只能从仓库取出」）：
     * - NPC 卡：店家直接 `POST /api/characters/{id}/items`；
     * - 玩家卡：店家先 `POST /api/warehouse/{playerUserId}/items` 发到玩家仓库，
     *   再由**玩家本人** `POST /api/warehouse/items/{warehouseItemId}/to-character` 取到卡上。
     * 直接在玩家卡上 POST 会被 `40000 玩家卡物品只能从仓库取出` 拒掉。
     */
    async function obtainItem(item, quantity) {
      if (!isPlayerCard) {
        return must(await call('POST', `/api/characters/${characterId}/items`,
          { itemId: itemIds[item.name], quantity }, owner.token), `加物品 ${item.name}`)
      }
      // ① 店家发到玩家仓库。`GET /api/warehouse/{userId}` 对店家只返回**摘要**（没有 items，隐私口径），
      //    所以这里不做「先查再发」——直接发，重复发只是仓库里多几件，不影响本脚本要证明的事。
      const shop = cardOwners.npc
      must(await call('POST', `/api/warehouse/${owner.userId}/items`,
        { itemId: itemIds[item.name], quantity }, shop.token), `发到玩家仓库 ${item.name}`)
      // ② 玩家读**自己的**仓库明细拿到 warehouseItemId（这条只有玩家本人能读）
      const myWarehouse = must(await call('GET', '/api/warehouse', null, owner.token), '读我的仓库')
      const wRow = (myWarehouse.items ?? []).find((x) => x.itemName === item.name)
      if (!wRow) throw new Error(`玩家仓库里拿不到「${item.name}」这一行`)
      // ③ 玩家本人从仓库取到卡上
      const view = must(await call('POST', `/api/warehouse/items/${wRow.warehouseItemId}/to-character`,
        { characterId, quantity }, owner.token), `从仓库取到卡上 ${item.name}`)
      const row = (view.items ?? []).find((x) => x.itemName === item.name)
      if (!row) throw new Error(`从仓库取到卡上之后，持有列表里没有「${item.name}」`)
      return row
    }

    /**
     * **背包必须最先装上**：应用层校验第 11 / 13 条要求「未装备背包时不能散放非背包类物品」（`40013`），
     * 所以顺序不能是「先把 6 件全塞进去再统一装备」——那会在第一件武器上就撞 `40013`。
     * 这里把「加背包 → 装背包 → 加其余 → 装其余」写成一个固定序列。
     */
    const backpack = card.items.find((x) => x.type === 'BACKPACK')
    if (backpack && !byName.has(backpack.name)) {
      byName.set(backpack.name, await obtainItem(backpack, 1))
    }
    if (backpack) {
      const row = byName.get(backpack.name)
      if (row && !row.equipSlot) {
        must(await call('POST', `/api/characters/${characterId}/items/${row.characterItemId}/equip`,
          { equipSlot: 'BACKPACK' }, owner.token), `装备背包 ${backpack.name}`)
      }
    }

    // 其余物品（背包除外）：先全部拿到卡上，再逐件装备
    for (const it of card.items) {
      if (it.type === 'BACKPACK') continue
      if (byName.has(it.name)) continue
      byName.set(it.name, await obtainItem(it, it.stackable ? 3 : 1))
    }
    for (const name of card.equip) {
      const row = byName.get(name)
      if (!row || row.equipSlot) continue
      // 槽位由**物品类型**决定：武器 → 手部；防具 → 它自己的 `armorPart`（头 / 上身 / 下身）；
      // 背包 → 背包槽。用 `type` 直接当槽位是错的（`ARMOR` 不是合法槽位，会报 `equipSlot 必填`）。
      const def = card.items.find((x) => x.name === name)
      const slot =
        def.type === 'WEAPON' ? 'LEFT_HAND'
          : def.type === 'ARMOR' ? def.armorPart
            : def.type === 'BACKPACK' ? 'BACKPACK'
              : null
      if (!slot) {
        throw new Error(`物品「${name}」的装备槽推导不出来（type=${def.type} / armorPart=${def.armorPart}）`)
      }
      must(await call('POST', `/api/characters/${characterId}/items/${row.characterItemId}/equip`,
        { equipSlot: slot }, owner.token), `装备 ${name}`)
    }

    const abilities = must(await call('GET', `/api/characters/${characterId}/abilities`, null, owner.token), '读能力')
    const haveTalents = new Set((abilities.talents ?? []).map((t) => t.talentId))
    const haveSkills = new Set((abilities.skills ?? []).map((s) => s.skillId))
    for (const t of card.talents) {
      if (haveTalents.has(talentIds[t])) continue
      must(await call('POST', `/api/characters/${characterId}/talents`, { talentId: talentIds[t] }, owner.token),
        `授天赋 ${t}`)
    }
    for (const s of card.skills) {
      if (haveSkills.has(skillIds[s])) continue
      const granted = must(await call('POST', `/api/characters/${characterId}/skills`,
        { skillId: skillIds[s] }, owner.token), `授技能 ${s}`)
      must(await call('POST', `/api/characters/${characterId}/skills/${granted.characterSkillId}/equip`,
        {}, owner.token), `装配技能 ${s}`)
    }
    log(`${card.keyName}：物品 ${card.items.length} / 装备 ${card.equip.length} / 天赋 ${card.talents.length} / 技能 ${card.skills.length}`)
  }

  // ---------- 12. 战役 ----------
  step('确保战役存在并拉两个玩家入团')
  let campaignId = null
  {
    const mine = must(await call('GET', '/api/campaigns/mine', null, shop.token), '读我的战役')
    const hit = mine.find((c) => c.campaignName === CAMPAIGN_NAME)
    if (hit) {
      campaignId = hit.campaignId
      log(`复用战役（${hit.status}）`)
    } else {
      const created = must(await call('POST', '/api/campaigns', {
        campaignName: CAMPAIGN_NAME,
        scenarioId,
        summary: '验收用战役：三章剧本、1 NPC + 2 玩家，推进到第一章末尾。',
        playerLimit: 4,
        startDate: null,
        endDate: null,
      }, shop.token), '建战役')
      campaignId = created.campaignId
      log('新建战役')
    }
    const members = must(await call('GET', `/api/campaigns/${campaignId}/members`, null, shop.token), '读成员')
    for (const p of [playerA, playerB]) {
      const present = (members.members ?? members ?? []).some?.((m) => m.userId === p.userId)
      if (present) {
        log(`玩家 ${p.nickname} 已在团`)
        continue
      }
      must(await call('POST', `/api/campaigns/${campaignId}/members`, { userId: p.userId }, shop.token),
        `拉人 ${p.nickname}`)
      log(`已拉入 ${p.nickname}`)
    }
  }

  // ---------- 13. 战役角色卡 ----------
  step('把三张卡放进战役（NPC 由店家放，玩家卡由玩家本人放）')
  const campaignCharacterIds = {}
  {
    const rows = must(await call('GET', `/api/campaigns/${campaignId}/characters`, null, shop.token), '读战役角色卡')
    const byCharacterId = new Map((rows ?? []).map((r) => [r.characterId, r]))
    for (const card of CARDS) {
      const owner = cardOwners[card.key]
      const characterId = cardIds[card.key]
      const existing = byCharacterId.get(characterId)
      if (existing) {
        campaignCharacterIds[card.key] = existing.campaignCharacterId
        if (existing.status !== 'ACTIVE') {
          must(await call('POST',
            `/api/campaigns/${campaignId}/characters/${existing.campaignCharacterId}/activate`,
            {}, owner.token), `激活 ${card.name}`)
        }
        log(`复用战役角色卡 ${card.keyName}（${existing.status}）`)
        continue
      }
      const created = must(await call('POST', `/api/campaigns/${campaignId}/characters`,
        { characterId }, owner.token), `加入 ${card.name}`)
      campaignCharacterIds[card.key] = created.campaignCharacterId
      if (created.status !== 'ACTIVE') {
        must(await call('POST',
          `/api/campaigns/${campaignId}/characters/${created.campaignCharacterId}/activate`,
          {}, owner.token), `激活 ${card.name}`)
      }
      log(`已加入战役 ${card.keyName}`)
    }
  }

  // ---------- 14. 场次：推进到第一章末尾 ----------
  step('场次：第 1 场结束并写入进度章节 = 第一章')
  {
    const sessions = must(await call('GET', `/api/campaigns/${campaignId}/sessions`, null, shop.token), '读场次')
    if ((sessions ?? []).length > 0) {
      log(`该战役已有 ${sessions.length} 场场次，整块跳过（要重建请 start.ps1 -Reset）`)
    } else {
      const now = Date.now()
      const created = must(await call('POST', `/api/campaigns/${campaignId}/sessions`, {
        plannedStartAt: new Date(now - 7 * 86400000).toISOString().slice(0, 19),
        plannedEndAt: new Date(now - 7 * 86400000 + 3 * 3600000).toISOString().slice(0, 19),
      }, shop.token), '建场次')
      must(await call('POST', `/api/sessions/${created.sessionId}/start`, {}, shop.token), '开始场次')
      must(await call('POST', `/api/sessions/${created.sessionId}/finish`, {
        progressChapterId: chapterIds[0],
        summary: '第一场：众人上了岸，看见了灯塔。',
      }, shop.token), '结束场次（写进度）')
      log('第 1 场已结束，进度章节 = 第一章')
      must(await call('PUT', `/api/sessions/${created.sessionId}/attendance`, {
        records: [
          { userId: playerA.userId, status: 'PRESENT' },
          { userId: playerB.userId, status: 'PRESENT' },
        ],
      }, shop.token), '记出勤')
      log('出勤已记（两个玩家均 PRESENT）')
    }
  }

  // ---------- 15. 核对 ----------
  step('核对（断言，不达标退出码非 0）')
  const problems = []
  const table = []

  const board = must(await call('GET', `/api/campaigns/${campaignId}/board`, null, shop.token), '读桌面')
  if (board.progressChapterId !== chapterIds[0]) {
    problems.push(`进度章节应为第一章，实际 ${board.progressChapterId}`)
  }
  if (board.mapId !== mapIds[0]) {
    problems.push(`桌面地图应为第一章地图，实际 ${board.mapId}`)
  }

  // 第二章地图存在且属于第二章
  {
    const maps = must(await call('GET', '/api/maps/mine', null, shop.token), '读地图')
    const second = maps.find((m) => m.chapterId === chapterIds[1])
    if (!second) problems.push('第二章地图不存在')
    else table.push(['第二章地图', `${second.mapName}（${second.rowCount}×${second.colCount}）`, second.mapId])
  }

  const boardCharacters = new Map((board.characters ?? []).map((c) => [c.characterId, c]))
  for (const card of CARDS) {
    const owner = cardOwners[card.key]
    const characterId = cardIds[card.key]
    const path = card.kind === 'NPC' ? '/api/npc-characters' : '/api/characters'
    const detail = must(await call('GET', `${path}/${characterId}`, null, owner.token), `读 ${card.keyName} 详情`)

    if (detail.level !== 5) problems.push(`${card.keyName} 等级应为 5，实际 ${detail.level}`)
    if (!detail.raceId) problems.push(`${card.keyName} 缺 raceId`)
    if (!detail.gender) problems.push(`${card.keyName} 缺 gender`)
    if (!detail.portraitUrl) problems.push(`${card.keyName} 的 portraitUrl 为空（应为默认立绘地址）`)
    if (!String(detail.portraitUrl).startsWith('/api/assets/defaults/')) {
      problems.push(`${card.keyName} 的立绘不是默认立绘：${detail.portraitUrl}`)
    }
    if (detail.portraitIsDefault !== true) {
      problems.push(`${card.keyName} 的 portraitIsDefault 应为 true，实际 ${detail.portraitIsDefault}`)
    }

    const held = must(await call('GET', `/api/characters/${characterId}/items`, null, owner.token), '读持有')
    const equipped = (held.items ?? []).filter((x) => x.equipSlot)
    if ((held.items ?? []).length !== card.items.length) {
      problems.push(`${card.keyName} 物品数应为 ${card.items.length}，实际 ${(held.items ?? []).length}`)
    }
    // 期望的「已装备数」= `card.equip`（武器 + 三件防具）**再加背包那一件**：
    // `card.equip` 里刻意不列背包（它不属于"战斗装备"），但脚本确实把背包装到了背包槽上。
    const expectedEquipped = card.equip.length + (card.items.some((x) => x.type === 'BACKPACK') ? 1 : 0)
    if (equipped.length !== expectedEquipped) {
      problems.push(`${card.keyName} 已装备数应为 ${expectedEquipped}，实际 ${equipped.length}`)
    }

    const ab = must(await call('GET', `/api/characters/${characterId}/abilities`, null, owner.token), '读能力')
    if ((ab.talents ?? []).length !== card.talents.length) {
      problems.push(`${card.keyName} 天赋数应为 ${card.talents.length}，实际 ${(ab.talents ?? []).length}`)
    }
    const equippedSkills = (ab.skills ?? []).filter((s) => s.status === 'EQUIPPED')
    if (equippedSkills.length !== card.skills.length) {
      problems.push(`${card.keyName} 已装配技能数应为 ${card.skills.length}，实际 ${equippedSkills.length}`)
    }

    const boardRow = boardCharacters.get(characterId)
    if (!boardRow) problems.push(`桌面上没有 ${card.keyName}`)
    else if (!boardRow.portraitUrl) problems.push(`桌面上 ${card.keyName} 缺 portraitUrl`)

    table.push([
      card.keyName,
      `${detail.characterName} / Lv${detail.level} / ${card.race} / ${card.gender} / ${card.profession}`,
      detail.characterId,
    ])
    table.push([
      '  属性',
      `力${detail.strength} 体${detail.constitution} 精${detail.spirit} 敏${detail.agility} 魅${detail.charm}`,
      `Σ=${detail.strength + detail.constitution + detail.spirit + detail.agility + detail.charm}`,
    ])
    table.push(['  物品 / 装备', `${(held.items ?? []).length} / ${equipped.length}`, equipped.map((x) => x.itemName).join('、')])
    table.push(['  天赋 / 技能', `${(ab.talents ?? []).length} / ${equippedSkills.length}`, equippedSkills.map((x) => x.skillName).join('、')])
    table.push(['  立绘', detail.portraitIsDefault ? '默认立绘' : '自定义立绘', detail.portraitUrl])
  }

  // 三张卡的属性组合必须两两不同（用户要「各不相同的属性」）
  {
    const signatures = CARDS.map((c) => JSON.stringify(c.attrs))
    if (new Set(signatures).size !== signatures.length) problems.push('三张卡的属性组合有重复')
  }

  console.log('\n—— 产出核对表 ——')
  console.log(`${'项目'.padEnd(16)}${'内容'.padEnd(56)}标识`)
  for (const [a, b, c] of table) {
    console.log(`${String(a).padEnd(16)}${String(b ?? '').padEnd(56)}${c ?? ''}`)
  }
  console.log(`\n进度章节：${board.progressChapterName}（${board.progressChapterId}）`)
  console.log(`桌面地图：${board.mapName}（${board.mapId}）`)
  console.log(`战役：${CAMPAIGN_NAME}（${campaignId}）`)
  console.log(`剧本：${SCENARIO_NAME}（${scenarioId}）`)
  console.log(`世界观：${WORLDVIEW_TITLE}（${worldviewId}）`)
  for (const c of CHAPTERS) {
    const id = chapterIds[c.no - 1]
    console.log(`  第${c.no}章：${c.name}（${id}）地图 ${mapIds[c.no - 1]}`)
  }
  console.log('\n登录信息：')
  console.log(`  店家   ${SHOP_LOGIN} / ${PASSWORD}`)
  console.log(`  玩家A  ${PLAYER_A_LOGIN} / ${PASSWORD}`)
  console.log(`  玩家B  ${PLAYER_B_LOGIN} / ${PASSWORD}`)

  if (problems.length > 0) {
    console.log(`\n❌ 核对未通过，共 ${problems.length} 项：`)
    for (const p of problems) console.log('  - ' + p)
    process.exit(1)
  }
  console.log('\n✅ 全部核对通过')
}

main().catch((err) => {
  console.error('\n❌ 脚本失败：' + (err?.stack ?? err))
  process.exit(1)
})
