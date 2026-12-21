#!/usr/bin/env node
/**
 * INT-01 三端真实链路联调：PRD（9091/5174 后端）↔ 实际 aicenter（18002）↔ 本机 OpenAI 兼容上游桩。
 * 前置：PRD -Smoke 后端已启动；aicenter jar 已在 18002 启动（决策超时设 1500ms）。
 * 用法：node frontend/e2e/int01-real-chain.mjs
 */
import http from 'node:http'

const PRD = process.env.E2E_BASE ?? 'http://127.0.0.1:5174'
const AIC = process.env.AICENTER_BASE ?? 'http://127.0.0.1:18002'
const ADMIN = 'admin', ADMIN_PWD = 'Admin12345'
const AIC_ADMIN = 'admin', AIC_PWD = 'admin123'
const SHOP = 'demo_shop', SHOP_PWD = 'Demo12345'
let failures = 0
function must(c, m) { if (!c) throw new Error(m) }

async function req(method, base, path, body, token) {
  const headers = { Accept: 'application/json' }
  if (body !== undefined && body !== null) headers['Content-Type'] = 'application/json'
  if (token) headers.Authorization = `Bearer ${token}`
  const r = await fetch(base + path, { method, headers, body: body == null ? undefined : JSON.stringify(body) })
  const j = await r.json().catch(() => null)
  if (!r.ok || !j || j.code !== 0) throw new Error(`${method} ${base}${path} -> HTTP ${r.status} ${JSON.stringify(j)}`)
  return j.data
}

const seen = []
const upstream = http.createServer((rq, rs) => {
  const chunks = []
  rq.on('data', c => chunks.push(c))
  rq.on('end', () => {
    const raw = Buffer.concat(chunks).toString('utf8')
    let b = {}; try { b = JSON.parse(raw) } catch {}
    seen.push({ path: rq.url, body: b })
    const send = (status, obj) => { const bytes = Buffer.from(JSON.stringify(obj)); rs.writeHead(status, {'Content-Type':'application/json; charset=utf-8'}); rs.end(bytes) }
    if (rq.method !== 'POST' || rq.url !== '/v1/chat/completions') return send(404, { error: 'not found' })
    const decision = Array.isArray(b.tools) && b.tools.length > 0
    if (!decision) {
      return send(200, { id: 'chatcmpl-int01', model: b.model ?? 'int01-model', choices: [{ index: 0, message: { role: 'assistant', content: '连接成功' }, finish_reason: 'stop' }] })
    }
    const idx = seen.filter(x => Array.isArray(x.body.tools) && x.body.tools.length > 0).length - 1
    const reply = (message, finish) => send(200, { id: `chatcmpl-int01-${idx}`, model: b.model ?? 'int01-model', choices: [{ index: 0, message, finish_reason: finish }] })
    if (idx === 0) {
      return reply({ role: 'assistant', content: null, tool_calls: [{ id: 'call_int01_1', type: 'function', function: { name: 'dialogue', arguments: JSON.stringify({ sayText: '真实链路问候' }) } }] }, 'tool_calls')
    }
    if (idx === 1) {
      return reply({ role: 'assistant', content: null, tool_calls: [{ id: 'call_int01_2', type: 'function', function: { name: 'end_turn', arguments: '{}' } }] }, 'tool_calls')
    }
    // 第三次模型调用：故意超过 aicenter 决策超时（1500ms），验证 PRD 收到模型超时后降级。
    setTimeout(() => {
      try { reply({ role: 'assistant', content: '迟到的模型回复' }, 'stop') } catch {}
    }, 2500)
  })
})
await new Promise((res, rej) => { upstream.once('error', rej); upstream.listen(0, '127.0.0.1', res) })
const upstreamPort = upstream.address().port

async function step(name, fn) {
  try { const msg = await fn(); console.log(`PASS  ${name}${msg ? ' :: ' + msg : ''}`) }
  catch (e) { failures++; console.error(`FAIL  ${name} :: ${e.message}`) }
}

try {
  let aicToken, aicAdminToken, aicAdminUserId, prdAdminToken, shopToken, stubInfo
  await step('实际 aicenter：管理员登录 → 建 OpenAI 兼容模型服务（决策默认）→ 生成平台 API Token', async () => {
    const login = await req('POST', AIC, '/api/auth/login', { username: AIC_ADMIN, password: AIC_PWD })
    aicAdminToken = login.token
    aicAdminUserId = login.userId
    const providers = await req('GET', AIC, '/api/providers?page=1&pageSize=20', undefined, aicAdminToken).catch(() => [])
    const existingDefault = (providers?.items || []).find(p => p.decisionDefault)
    const payload = {
      name: `INT01上游-${Date.now().toString(36)}`, providerType: 'OPENAI_COMPATIBLE',
      baseUrl: `http://127.0.0.1:${upstreamPort}/v1`, apiKey: 'sk-int01', modelName: 'int01-model',
      timeoutMs: 8000, enabled: true, decisionDefault: true, remark: 'INT-01 本机上游桩'
    }
    if (existingDefault) {
      await req('PUT', AIC, `/api/providers/${existingDefault.providerId}`, { ...payload, name: existingDefault.name }, aicAdminToken)
    } else {
      await req('POST', AIC, '/api/providers', payload, aicAdminToken)
    }
    aicToken = (await req('POST', AIC, '/api/auth/tokens', { name: `int01-prd-${Date.now().toString(36)}` }, aicAdminToken)).token
    must(aicToken && aicToken.length > 10, '未取得 aicenter API Token')
    return 'provider + api token 就绪'
  })

  await step('PRD 平台连接指向实际 aicenter；世界观 / 人格同步经真实 aicenter 落库并回写 ID', async () => {
    prdAdminToken = (await req('POST', PRD, '/api/auth/login', { loginName: ADMIN, password: ADMIN_PWD })).token
    shopToken = (await req('POST', PRD, '/api/auth/login', { loginName: SHOP, password: SHOP_PWD })).token
    await req('PUT', PRD, '/api/admin/ai-center-config', { baseUrl: AIC, aiCenterUserId: aicAdminUserId, authToken: aicToken }, prdAdminToken)
    const tag = `int01-${Date.now().toString(36)}`
    const wvId = (await req('POST', PRD, '/api/worldviews', { worldviewTitle: `INT01世界观-${tag}`, worldviewContent: '三端联调世界观' }, shopToken)).worldviewId
    const wvSynced = await req('POST', PRD, `/api/worldviews/${wvId}/sync-ai-center`, undefined, shopToken)
    must(wvSynced.aiCenterWorldviewId, '世界观未回写 AI 中心 ID')
    const personaName = `INT01人格-${tag}`
    const perId = (await req('POST', PRD, '/api/personas', { personaName, worldviewId: wvId, description: 'INT01 人格介绍' }, shopToken)).personaId
    const perSynced = await req('POST', PRD, `/api/personas/${perId}/sync-ai-center`, undefined, shopToken)
    must(perSynced.aiCenterPersonaId, '人格未回写 AI 中心 ID')
    stubInfo = { tag, personaName, personaId: perId, worldviewId: wvId }
    return `worldview=${wvSynced.aiCenterWorldviewId} persona=${perSynced.aiCenterPersonaId}`
  })

  let campaignId, actorCc, npcId
  await step('PRD：新建单 NPC 战役、绑定有效人格、结算先手并开启战役 AI 托管', async () => {
    const tag = stubInfo.tag
    const races = await req('GET', PRD, '/api/races', undefined, shopToken)
    npcId = (await req('POST', PRD, '/api/npc-characters', {
      characterName: `INT01角色-${tag}`, gender: 'M', raceId: races[races.length - 1].raceId, level: 10,
      strength: 10, constitution: 10, spirit: 10, agility: 10, charm: 10, background: 'INT01'
    }, shopToken)).characterId
    await req('POST', PRD, `/api/npc-characters/${npcId}/enable`, undefined, shopToken)
    await req('PUT', PRD, `/api/characters/${npcId}/persona`, { personaId: stubInfo.personaId }, shopToken)
    const scenarioId = (await req('POST', PRD, '/api/scenarios', { scenarioName: `INT01剧本-${tag}`, scenarioSummary: '联调' }, shopToken)).scenarioId
    const chapterId = (await req('POST', PRD, `/api/scenarios/${scenarioId}/chapters`, { chapterNo: 1, chapterName: '第一章', chapterContent: '正文' }, shopToken)).chapterId
    await req('POST', PRD, `/api/chapters/${chapterId}/publish`, undefined, shopToken)
    await req('POST', PRD, `/api/scenarios/${scenarioId}/publish`, undefined, shopToken)
    const shelfId = (await req('POST', PRD, '/api/bookshelves', { bookshelfName: `INT01书架-${tag}` }, shopToken)).bookshelfId
    await req('POST', PRD, `/api/bookshelves/${shelfId}/scenarios`, { scenarioId }, shopToken)
    const mapId = (await req('POST', PRD, '/api/maps', { chapterId, mapName: `INT01地图-${tag}`, rowCount: 5, colCount: 5, mapType: 'OUTDOOR' }, shopToken)).mapId
    campaignId = (await req('POST', PRD, '/api/campaigns', { campaignName: `INT01战役-${tag}`, scenarioId }, shopToken)).campaignId
    actorCc = (await req('POST', PRD, `/api/campaigns/${campaignId}/characters`, { characterId: npcId }, shopToken)).campaignCharacterId
    await req('PUT', PRD, `/api/characters/${npcId}/position`, { mapId, rowNo: 2, colNo: 2 }, shopToken)
    await req('POST', PRD, `/api/campaigns/${campaignId}/characters/${actorCc}/turn-designation`, { designated: true }, shopToken)
    const sid = (await req('POST', PRD, `/api/campaigns/${campaignId}/sessions`, {}, shopToken)).sessionId
    await req('POST', PRD, `/api/sessions/${sid}/start`, undefined, shopToken)
    const init = await req('POST', PRD, `/api/campaigns/${campaignId}/initiative`, undefined, shopToken)
    must(init.currentActorCampaignCharacterId === actorCc, '当前行动者应为 INT01 NPC')
    await req('PUT', PRD, `/api/campaigns/${campaignId}/ai/config`, { aiEnabled: true }, shopToken)
  })

  await step('PRD 指定托管 → 实际 aicenter /v2/decisions 真实调用上游桩：对话 → 结束回合 → 第三次模型超时降级', async () => {
    await req('PUT', PRD, `/api/campaigns/${campaignId}/characters/${actorCc}/ai-hosting`, { enabled: true }, shopToken)
    const deadline = Date.now() + 25000
    let calls = [], actions = []
    while (Date.now() < deadline) {
      calls = await req('GET', PRD, `/api/campaigns/${campaignId}/ai/calls`, undefined, shopToken)
      actions = await req('GET', PRD, `/api/campaigns/${campaignId}/actions`, undefined, shopToken)
      const row = (await req('GET', PRD, `/api/campaigns/${campaignId}/characters`, undefined, shopToken)).find(c => c.campaignCharacterId === actorCc)
      const board = await req('GET', PRD, `/api/campaigns/${campaignId}/board`, undefined, shopToken)
      const bc = board.characters.find(c => c.campaignCharacterId === actorCc)
      if (calls.length >= 3 && bc && bc.aiHosted === 0) break
      await new Promise(r => setTimeout(r, 300))
    }
    const board = await req('GET', PRD, `/api/campaigns/${campaignId}/board`, undefined, shopToken)
    const bc = board.characters.find(c => c.campaignCharacterId === actorCc)
    must(calls.length === 3, `应发起 3 次真实决策请求，实际 ${calls.length}：${JSON.stringify(calls.map(c => [c.toolName, c.status, c.failureReason]))}`)
    must(calls[0].status === 'EXECUTED' && calls[0].toolName === 'dialogue', '第 1 次应为已执行 dialogue')
    must(calls[1].status === 'EXECUTED' && calls[1].toolName === 'end_turn' && calls[1].stepNo === 2, '第 2 次应为已执行 end_turn 且 stepNo=2')
    must(calls[2].status === 'FAILED' && /TIMEOUT|超时|50400|BAD_RESPONSE/.test(calls[2].failureReason || ''), `第 3 次应为模型超时失败：${JSON.stringify(calls.map(c => ({ tool: c.toolName, status: c.status, reason: c.failureReason, step: c.stepNo })))}`)
    must(bc.aiHosted === 0, '降级后角色 ai_hosted 应清除')
    must((bc.aiFailureReason || '').includes('超时') || (bc.aiFailureReason || '').includes('50400'), `board 应显示超时失败原因：${bc.aiFailureReason}`)
    must(actions.some(a => a.actionType === 'SAY' && a.sayText === '真实链路问候'), 'PRD 行动记录缺少真实链路 SAY')
    must(actions.some(a => a.actionType === 'END_TURN'), 'PRD 行动记录缺少真实链路 END_TURN')
    const config = await req('GET', PRD, `/api/campaigns/${campaignId}/ai/config`, undefined, shopToken)
    must(config.aiEnabled === true, '降级不得关闭战役托管开关')
    return `3 次请求：${calls.map(c => `${c.toolName || '-'}/${c.status}`).join(' → ')}；失败=${calls[2].failureReason}`
  })
} finally {
  await new Promise(resolve => upstream.close(resolve))
}
console.log(`\nINT-01 失败 ${failures} 条`)
process.exit(failures === 0 ? 0 : 1)
