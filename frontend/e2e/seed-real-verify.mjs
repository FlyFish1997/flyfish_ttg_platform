#!/usr/bin/env node
/**
 * 实机验证数据种子（只新增数据，不删除旧数据，不触发真实模型调用）。
 * 前置：PRD 开发后端 8001 / 前端 9090 已启动；实际 aicenter 后端 8002 已启动。
 * 用法：node frontend/e2e/seed-real-verify.mjs
 * 环境变量：PRD_BASE（默认 http://127.0.0.1:8001）、AICENTER_BASE（默认 http://127.0.0.1:8002）。
 * 说明：aicenter 管理员账号/密码取脚本内默认 admin/admin123；PRD 店家/管理员取演示账号。
 */
const PRD = (process.env.PRD_BASE ?? 'http://127.0.0.1:8001').replace(/\/+$/, '')
const AIC = (process.env.AICENTER_BASE ?? 'http://127.0.0.1:8002').replace(/\/+$/, '')
const ADMIN = 'admin', ADMIN_PWD = 'Admin12345'
const AIC_ADMIN = process.env.AICENTER_ADMIN_USER ?? 'admin'
const AIC_PWD = process.env.AICENTER_ADMIN_PASSWORD ?? 'admin123'
const SHOP = 'demo_shop', SHOP_PWD = 'Demo12345'

async function req(method, base, path, body, token) {
  const headers = { Accept: 'application/json' }
  if (body !== undefined && body !== null) headers['Content-Type'] = 'application/json'
  if (token) headers.Authorization = `Bearer ${token}`
  const r = await fetch(base + path, { method, headers, body: body == null ? undefined : JSON.stringify(body) })
  const j = await r.json().catch(() => null)
  if (!r.ok || !j || j.code !== 0) throw new Error(`${method} ${base}${path} -> HTTP ${r.status} ${JSON.stringify(j)}`)
  return j.data
}

const aicLogin = await req('POST', AIC, '/api/auth/login', { username: AIC_ADMIN, password: AIC_PWD })
const aicToken = aicLogin.token
const aicApiToken = (await req('POST', AIC, '/api/auth/tokens', { name: `PRD实机验证-${Date.now().toString(36)}` }, aicToken)).token
const prdAdminToken = (await req('POST', PRD, '/api/auth/login', { loginName: ADMIN, password: ADMIN_PWD })).token
const shopToken = (await req('POST', PRD, '/api/auth/login', { loginName: SHOP, password: SHOP_PWD })).token

// 平台级连接：指向实际 aicenter；userId 必须是 aicenter 当前管理员 userId（世界观同步维度校验要求）。
await req('PUT', PRD, '/api/admin/ai-center-config', {
  baseUrl: AIC, aiCenterUserId: aicLogin.userId, authToken: aicApiToken
}, prdAdminToken)

const stamp = new Date()
const tag = `${stamp.getFullYear()}${String(stamp.getMonth() + 1).padStart(2, '0')}${String(stamp.getDate()).padStart(2, '0')}-${String(stamp.getHours()).padStart(2, '0')}${String(stamp.getMinutes()).padStart(2, '0')}${String(stamp.getSeconds()).padStart(2, '0')}`

const worldviewName = `实机验证·世界观-${tag}`
const worldviewId = (await req('POST', PRD, '/api/worldviews', { worldviewTitle: worldviewName, worldviewContent: '用于实机验证 AI 托管的本地世界观。' }, shopToken)).worldviewId
const worldviewSynced = await req('POST', PRD, `/api/worldviews/${worldviewId}/sync-ai-center`, undefined, shopToken)
if (!worldviewSynced.aiCenterWorldviewId) throw new Error('世界观同步未返回 aiCenterWorldviewId')

const personaName = `实机验证·守灯人-${tag}`
const personaDesc = '你是守灯人。你谨慎、友善，喜欢用简短的话提醒同伴注意灯光和道路。轮到行动时，优先与同伴对话，然后结束回合。'
const personaId = (await req('POST', PRD, '/api/personas', { personaName, worldviewId, description: personaDesc }, shopToken)).personaId
const personaSynced = await req('POST', PRD, `/api/personas/${personaId}/sync-ai-center`, undefined, shopToken)
if (!personaSynced.aiCenterPersonaId) throw new Error('人格同步未返回 aiCenterPersonaId')

const races = await req('GET', PRD, '/api/races', undefined, shopToken)
if (!races?.length) throw new Error('没有可用种族')
const raceId = races[races.length - 1].raceId
const npcName = `实机验证·守灯人-${tag}`
const npcId = (await req('POST', PRD, '/api/npc-characters', {
  characterName: npcName, gender: 'M', raceId, level: 10,
  strength: 10, constitution: 10, spirit: 10, agility: 10, charm: 10,
  background: '实机验证用 NPC；绑定本地已同步人格。'
}, shopToken)).characterId
await req('POST', PRD, `/api/npc-characters/${npcId}/enable`, undefined, shopToken)
await req('PUT', PRD, `/api/characters/${npcId}/persona`, { personaId }, shopToken)

const scenarioName = `实机验证·剧本-${tag}`
const scenarioId = (await req('POST', PRD, '/api/scenarios', { scenarioName, scenarioSummary: '实机验证 AI 托管' }, shopToken)).scenarioId
const chapterId = (await req('POST', PRD, `/api/scenarios/${scenarioId}/chapters`, { chapterNo: 1, chapterName: '第一章·灯室', chapterContent: '一间安静的石室，窗外有灯光。' }, shopToken)).chapterId
await req('POST', PRD, `/api/chapters/${chapterId}/publish`, undefined, shopToken)
await req('POST', PRD, `/api/scenarios/${scenarioId}/publish`, undefined, shopToken)
const bookshelfName = `实机验证·书架-${tag}`
const shelfId = (await req('POST', PRD, '/api/bookshelves', { bookshelfName }, shopToken)).bookshelfId
await req('POST', PRD, `/api/bookshelves/${shelfId}/scenarios`, { scenarioId }, shopToken)
const mapName = `实机验证·灯室地图-${tag}`
const mapId = (await req('POST', PRD, '/api/maps', { chapterId, mapName, rowCount: 5, colCount: 5, mapType: 'OUTDOOR' }, shopToken)).mapId

const campaignName = `实机验证·AI托管战役-${tag}`
const campaignId = (await req('POST', PRD, '/api/campaigns', { campaignName, scenarioId }, shopToken)).campaignId
const cc = await req('POST', PRD, `/api/campaigns/${campaignId}/characters`, { characterId: npcId }, shopToken)
const campaignCharacterId = cc.campaignCharacterId
await req('PUT', PRD, `/api/characters/${npcId}/position`, { mapId, rowNo: 2, colNo: 2 }, shopToken)
// 单 NPC 无玩家卡：必须指定参与行动排序，才是当前行动者。
await req('POST', PRD, `/api/campaigns/${campaignId}/characters/${campaignCharacterId}/turn-designation`, { designated: true }, shopToken)
const sessionId = (await req('POST', PRD, `/api/campaigns/${campaignId}/sessions`, {}, shopToken)).sessionId
await req('POST', PRD, `/api/sessions/${sessionId}/start`, undefined, shopToken)
const initiative = await req('POST', PRD, `/api/campaigns/${campaignId}/initiative`, undefined, shopToken)
if (initiative.currentActorCampaignCharacterId !== campaignCharacterId) throw new Error('先手结算后当前行动者不是实机验证 NPC')

// 开启战役开关，但不指定角色托管：留给用户点击桌面开关触发真实模型调用。
await req('PUT', PRD, `/api/campaigns/${campaignId}/ai/config`, { aiEnabled: true }, shopToken)

const board = await req('GET', PRD, `/api/campaigns/${campaignId}/board`, undefined, shopToken)
const bc = board.characters.find((c) => c.campaignCharacterId === campaignCharacterId)
if (!bc || bc.aiHosted !== 0) throw new Error('验证数据状态异常：角色不应预置托管')
if (bc.aiHostingBlockedReason) throw new Error(`验证数据状态异常：角色被判定不可托管：${bc.aiHostingBlockedReason}`)
const providers = await req('GET', AIC, '/api/providers?page=1&pageSize=20', undefined, aicToken)
const calls = await req('GET', PRD, `/api/campaigns/${campaignId}/ai/calls`, undefined, shopToken)
if (calls.length !== 0) throw new Error('验证数据不应包含 AI 调用记录')

const summary = {
  PRD前端: 'http://127.0.0.1:9090', 店家账号: `${SHOP} / ${SHOP_PWD}`,
  aicenter管理台后端: AIC, 管理员账号: `${AIC_ADMIN} / ${AIC_PWD}`,
  aicenter当前模型服务数: providers.total ?? providers.items?.length ?? 0,
  战役名称: campaignName, campaignId,
  NPC名称: npcName, npcId, campaignCharacterId,
  人格名称: personaName, personaId, aiCenterPersonaId: personaSynced.aiCenterPersonaId,
  世界观名称: worldviewName, worldviewId, aiCenterWorldviewId: worldviewSynced.aiCenterWorldviewId,
  当前行动者: initiative.currentActorCampaignCharacterId, 战役AI开关: true, 角色已托管: false,
  AI调用记录数: calls.length,
  提示: '实际 aicenter 模型服务数为 0 时，请先在 aicenter 管理台配置并启用真实模型服务，标记「决策默认」，再回 PRD 桌面打开 AI 托管开关。'
}
console.log(JSON.stringify(summary, null, 2))
