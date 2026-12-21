#!/usr/bin/env node
/**
 * 第五步真浏览器冒烟：AI 托管角色开关、不可指定原因、连续动作、降级关闭原因、只读调用记录、人格下拉。
 * 前置：后端（-Smoke，9091 / 5174）与前端已启动；本脚本自带 v2 aicenter 协议桩（默认端口 18992）。
 * 用法：node frontend/e2e/ai-hosting-smoke.mjs
 * 环境变量：E2E_BASE（默认 http://127.0.0.1:5174）、E2E_V2_STUB_PORT（默认 18992）、E2E_OUT。
 */
import http from 'node:http'
import { mkdirSync, existsSync } from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { chromium } from 'playwright-core'

const here = path.dirname(fileURLToPath(import.meta.url))
const BASE = process.env.E2E_BASE ?? 'http://127.0.0.1:5174'
const STUB_PORT = Number(process.env.E2E_V2_STUB_PORT ?? 18992)
const OUT = process.env.E2E_OUT ?? path.resolve(here, '../../.probe/ai-hosting-smoke-shots')
mkdirSync(OUT, { recursive: true })

const ADMIN_USER = process.env.E2E_ADMIN_USER ?? 'admin'
const ADMIN_PASSWORD = process.env.E2E_ADMIN_PASSWORD ?? 'Admin12345'
const SHOP_USER = process.env.E2E_USER ?? 'demo_shop'
const SHOP_PASSWORD = process.env.E2E_PASSWORD ?? 'Demo12345'

function must(cond, msg) {
  if (!cond) throw new Error(msg)
}

async function request(method, urlPath, body, token, base = BASE) {
  const headers = {}
  if (body !== undefined && body !== null) headers['Content-Type'] = 'application/json'
  if (token) headers.Authorization = `Bearer ${token}`
  const resp = await fetch(base + urlPath, {
    method,
    headers,
    body: body === undefined || body === null ? undefined : JSON.stringify(body)
  })
  const json = await resp.json().catch(() => null)
  if (!resp.ok || !json || json.code !== 0) {
    throw new Error(`${method} ${urlPath} 失败：HTTP ${resp.status} ${JSON.stringify(json)}`)
  }
  return json.data
}

const api = (method, urlPath, body, token) => request(method, urlPath, body, token, BASE)

// ---------------- v2 aicenter 协议桩（同步 + 决策） ----------------
const stubState = { requests: [], syncCounter: 0, decisionCounter: 0 }
const stub = http.createServer((req, res) => {
  const chunks = []
  req.on('data', (c) => chunks.push(c))
  req.on('end', () => {
    let body = {}
    try { body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}') } catch { body = {} }
    const send = (status, obj) => {
      const bytes = Buffer.from(JSON.stringify(obj), 'utf8')
      res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8' })
      res.end(bytes)
    }
    if (req.method === 'POST' && req.url === '/api/integration/worldviews/sync') {
      return send(200, { code: 0, message: 'OK', data: { worldviewId: `awv-smoke-${++stubState.syncCounter}`, created: true } })
    }
    if (req.method === 'POST' && req.url === '/api/integration/personas/sync') {
      return send(200, { code: 0, message: 'OK', data: { personaId: `aip-smoke-${++stubState.syncCounter}`, created: true } })
    }
    if (req.method === 'POST' && req.url === '/v2/decisions') {
      stubState.requests.push(body)
      const idx = stubState.decisionCounter++
      if (idx === 0) {
        return send(200, { code: 0, message: 'OK', data: { protocolVersion: '2.0', requestId: body.requestId, toolName: 'dialogue', arguments: { sayText: 'AI 冒烟问候' } } })
      }
      if (idx === 1) {
        return send(200, { code: 0, message: 'OK', data: { protocolVersion: '2.0', requestId: body.requestId, toolName: 'end_turn', arguments: {} } })
      }
      return send(200, { code: 50200, message: '模型调用失败（冒烟）', data: null })
    }
    send(404, { code: 404, message: 'not found' })
  })
})
await new Promise((resolve, reject) => {
  stub.once('error', reject)
  stub.listen(STUB_PORT, '127.0.0.1', resolve)
})
const stubUrl = `http://127.0.0.1:${STUB_PORT}`

const browserPath = [
  process.env.E2E_BROWSER,
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Google/Chrome/Application/chrome.exe'
].filter(Boolean).find((p) => existsSync(p))

let browser
const results = []
let failures = 0
async function check(name, fn) {
  try {
    await fn()
    results.push({ name, ok: true })
    console.log(`PASS  ${name}`)
  } catch (e) {
    failures++
    const detail = e instanceof Error ? e.message : String(e)
    results.push({ name, ok: false, detail })
    console.error(`FAIL  ${name} :: ${detail}`)
  }
}

try {
  must(browserPath, '找不到本机 Edge/Chrome 可执行文件')
  browser = await chromium.launch({ executablePath: browserPath, headless: true })
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const page = await context.newPage()
  const pageErrors = []
  page.on('pageerror', (e) => pageErrors.push(e.message))

  const adminToken = (await api('POST', '/api/auth/login', { loginName: ADMIN_USER, password: ADMIN_PASSWORD })).token
  const shopToken = (await api('POST', '/api/auth/login', { loginName: SHOP_USER, password: SHOP_PASSWORD })).token
  const tag = `ai-smoke-${Date.now().toString(36)}`
  let campaignId = ''
  let actorCc = ''
  let personaName = ''
  let npcId = ''

  await check('前置造数：平台配置、世界观与人格同步、新建单 NPC 战役并结算先手', async () => {
    await api('PUT', '/api/admin/ai-center-config', { baseUrl: stubUrl, aiCenterUserId: 'smoke-admin', authToken: 'smoke-token' }, adminToken)
    const worldviewId = (await api('POST', '/api/worldviews', { worldviewTitle: `冒烟世界观-${tag}`, worldviewContent: 'AI 托管冒烟' }, shopToken)).worldviewId
    await api('POST', `/api/worldviews/${worldviewId}/sync-ai-center`, undefined, shopToken)
    personaName = `冒烟人格-${tag}`
    const personaId = (await api('POST', '/api/personas', { personaName, worldviewId, description: '冒烟人格介绍' }, shopToken)).personaId
    await api('POST', `/api/personas/${personaId}/sync-ai-center`, undefined, shopToken)
    const races = await api('GET', '/api/races', undefined, shopToken)
    const raceId = races[0]?.raceId
    must(raceId, '没有可用种族')
    npcId = (await api('POST', '/api/npc-characters', {
      characterName: `冒烟AI角色-${tag}`, gender: 'M', raceId, level: 3,
      strength: 3, constitution: 3, spirit: 2, agility: 2, charm: 2, background: '冒烟 NPC'
    }, shopToken)).characterId
    await api('POST', `/api/npc-characters/${npcId}/enable`, undefined, shopToken)
    await api('PUT', `/api/characters/${npcId}/persona`, { personaId }, shopToken)

    const scenarioId = (await api('POST', '/api/scenarios', { scenarioName: `冒烟剧本-${tag}`, scenarioSummary: 'AI 托管' }, shopToken)).scenarioId
    const chapterId = (await api('POST', `/api/scenarios/${scenarioId}/chapters`, { chapterNo: 1, chapterName: '第一章', chapterContent: '正文' }, shopToken)).chapterId
    await api('POST', `/api/chapters/${chapterId}/publish`, undefined, shopToken)
    await api('POST', `/api/scenarios/${scenarioId}/publish`, undefined, shopToken)
    const shelfId = (await api('POST', '/api/bookshelves', { bookshelfName: `冒烟书架-${tag}` }, shopToken)).bookshelfId
    await api('POST', `/api/bookshelves/${shelfId}/scenarios`, { scenarioId }, shopToken)
    const mapId = (await api('POST', '/api/maps', { chapterId, mapName: `冒烟地图-${tag}`, rowCount: 5, colCount: 5, mapType: 'OUTDOOR' }, shopToken)).mapId
    campaignId = (await api('POST', '/api/campaigns', { campaignName: `冒烟AI战役-${tag}`, scenarioId }, shopToken)).campaignId
    const cc = await api('POST', `/api/campaigns/${campaignId}/characters`, { characterId: npcId }, shopToken)
    actorCc = cc.campaignCharacterId
    await api('PUT', `/api/characters/${npcId}/position`, { mapId, rowNo: 2, colNo: 2 }, shopToken)
    // 单 NPC 且没有玩家卡：必须由主持人指定参与行动排序，才会成为当前行动者。
    await api('POST', `/api/campaigns/${campaignId}/characters/${actorCc}/turn-designation`, { designated: true }, shopToken)
    const sessionId = (await api('POST', `/api/campaigns/${campaignId}/sessions`, {}, shopToken)).sessionId
    await api('POST', `/api/sessions/${sessionId}/start`, undefined, shopToken)
    const init = await api('POST', `/api/campaigns/${campaignId}/initiative`, undefined, shopToken)
    must(init.currentActorCampaignCharacterId === actorCc, `先手应为冒烟 NPC，实际 ${inline(init)}`)
    await api('PUT', `/api/campaigns/${campaignId}/ai/config`, { aiEnabled: true }, shopToken)
  })

  function inline(obj) { return JSON.stringify(obj) }

  await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
  await page.evaluate((token) => localStorage.setItem('flyfish.token', token), shopToken)

  await check('战役管理 AI 托管配置只保留战役开关，旧自动轮转 / 审核策略已移除', async () => {
    await page.goto(`${BASE}/campaigns/${campaignId}/manage`, { waitUntil: 'domcontentloaded' })
    const btn = page.locator('[data-testid="campaign-ai-config"]')
    await btn.waitFor({ state: 'visible', timeout: 20000 })
    await btn.click()
    const dialog = page.locator('[data-testid="ai-config-dialog"]')
    await dialog.waitFor({ state: 'visible', timeout: 15000 })
    await page.waitForTimeout(400)
    must(await dialog.locator('[data-testid="ai-config-enabled"]').count() === 1, '配置弹窗缺少战役级开关')
    must(await dialog.locator('[data-testid="ai-config-auto-rotation"]').count() === 0, '旧自动轮转开关仍存在')
    must(await dialog.locator('[data-testid="ai-config-note"]').count() === 0, '旧审核备注仍存在')
    await dialog.getByRole('button', { name: '关闭', exact: true }).click()
    must(await page.locator('[data-testid="campaign-ai-calls"]').count() === 1, '缺少 AI 调用记录入口')
    await page.screenshot({ path: path.join(OUT, '01-ai-config.png') })
  })

  await check('NPC 人格绑定为有效本地人格下拉选择', async () => {
    await page.goto(`${BASE}/npc-characters/${npcId}`, { waitUntil: 'domcontentloaded' })
    const select = page.locator('[data-testid="npc-persona-select"]')
    await select.waitFor({ state: 'visible', timeout: 20000 })
    await page.waitForTimeout(500)
    must((await page.locator('[data-testid="npc-persona-current"]').innerText()).includes(personaName), '当前绑定未显示人格名')
    await select.click()
    await page.locator('.el-select-dropdown__item').filter({ hasText: personaName }).first().waitFor({ state: 'visible', timeout: 10000 })
    await page.screenshot({ path: path.join(OUT, '02-persona-select.png') })
  })

  await check('战役桌面指定 AI 托管 → 真实连续动作（对话 / 结束回合）→ 下一次模型失败自动降级并显示关闭原因', async () => {
    await page.goto(`${BASE}/campaigns/${campaignId}/desktop`, { waitUntil: 'domcontentloaded' })
    await page.waitForSelector('[data-testid="v2-host-restore"], [data-testid="v2-host-panel"]', { timeout: 20000 })
    const restore = page.locator('[data-testid="v2-host-restore"]')
    if (await restore.count() && await restore.isVisible()) {
      await restore.waitFor({ state: 'visible', timeout: 15000 })
      await restore.click()
    }
    await page.locator('[data-testid="v2-host-ai-section"]').waitFor({ state: 'visible', timeout: 20000 })
    const row = page.locator(`[data-testid="v2-ai-row-${actorCc}"]`)
    await row.waitFor({ state: 'visible', timeout: 10000 })
    must((await row.innerText()).includes('当前行动者'), 'AI 开关应显示当前行动者为可选目标')
    await row.locator(`[data-testid="v2-ai-hosted-${actorCc}"]`).click()
    const failure = page.locator(`[data-testid="v2-ai-failure-${actorCc}"]`)
    await failure.waitFor({ state: 'visible', timeout: 25000 })
    const failText = await failure.innerText()
    must(failText.includes('AI 已降级并关闭') && failText.includes('模型调用失败（冒烟）'), `降级原因未显示：${failText}`)
    await page.waitForTimeout(250)
    const rowText = await row.innerText()
    must(!rowText.includes('AI 托管中') && !rowText.includes('AI 决策中'), `降级后不应仍显示托管中：${rowText}`)
    const switchChecked = await row.locator('.el-switch').evaluate((el) => el.classList.contains('is-checked'))
    must(!switchChecked, '降级后角色托管开关应回到关闭')
    // 动作与对话实时进入右侧日志
    const dlgToggle = page.locator('[data-testid="v2-log-toggle-dialogue"]')
    if (await dlgToggle.count()) {
      await dlgToggle.click()
      await page.locator('[data-testid="v2-dialogue-list"]').waitFor({ state: 'visible', timeout: 10000 })
      await page.locator('[data-testid="v2-dialogue-list"]').getByText('AI 冒烟问候').first().waitFor({ state: 'visible', timeout: 10000 })
    }
    const actToggle = page.locator('[data-testid="v2-log-toggle-action"]')
    if (await actToggle.count()) {
      await actToggle.click()
      const actionText = await page.locator('[data-testid="v2-action-log"]').innerText()
      must(actionText.includes('对话') || actionText.includes('结束回合'), `行动记录未出现 AI 动作：${actionText.slice(0, 200)}`)
    }
    await page.screenshot({ path: path.join(OUT, '03-desktop-degraded.png'), fullPage: true })
    const actions = await api('GET', `/api/campaigns/${campaignId}/actions`, undefined, shopToken)
    must(actions.some((a) => a.actionType === 'SAY' && a.sayText === 'AI 冒烟问候'), '真实行动记录缺少 AI SAY')
    must(actions.some((a) => a.actionType === 'END_TURN'), '真实行动记录缺少 AI END_TURN')
    const dialogues = await api('GET', `/api/campaigns/${campaignId}/dialogues`, undefined, shopToken)
    must(JSON.stringify(dialogues).includes('AI 冒烟问候'), '对话记录缺少 AI 台词')
    must(stubState.requests.length === 3, `应发出 3 次请求（对话 / 结束回合 / 失败），实际 ${stubState.requests.length}`)
    must(stubState.requests[0].protocolVersion === '2.0' && stubState.requests[0].stepNo === 1 && stubState.requests[0].feedback === null, '首请求字段不符')
    must(stubState.requests[1].stepNo === 2, `第二请求 stepNo 应为 2，实际 ${stubState.requests[1].stepNo}`)
  })

  await check('旧审核队列 / 玩家叙事入口下线；AI 调用记录页只读显示执行与失败原因', async () => {
    const oldResp = await api('GET', `/api/campaigns/${campaignId}/ai/decisions`, undefined, shopToken).catch(() => null)
    // 旧接口应返回非 0；若 request 抛错即符合下线口径
    must(oldResp === null, '旧 /ai/decisions 仍可成功访问')
    await page.goto(`${BASE}/campaigns/${campaignId}/ai-calls`, { waitUntil: 'domcontentloaded' })
    await page.locator('[data-testid="campaign-ai-calls-page"]').waitFor({ state: 'visible', timeout: 20000 })
    await page.locator('[data-testid="ai-calls-table"] .el-table__row').first().waitFor({ state: 'visible', timeout: 15000 })
    await page.locator('[data-testid="campaign-ai-calls-page"]').getByText('模型调用失败（冒烟）').first().waitFor({ state: 'visible', timeout: 15000 })
    const text = await page.locator('[data-testid="campaign-ai-calls-page"]').innerText()
    must(text.includes('对话') && text.includes('结束回合') && text.includes('失败') && text.includes('模型调用失败（冒烟）'), `调用记录页显示不完整：${text.slice(0, 500)}`)
    await page.screenshot({ path: path.join(OUT, '04-ai-calls.png'), fullPage: true })
    await page.goto(`${BASE}/campaigns/${campaignId}/ai-review`, { waitUntil: 'domcontentloaded' })
    await page.waitForTimeout(300)
    must(!new URL(page.url()).pathname.endsWith('/ai-review'), '旧待审页面路由仍存在')
  })

  await check('真浏览器全程无未捕获 JS 异常', async () => {
    must(pageErrors.length === 0, `页面异常：${pageErrors.join(' | ')}`)
  })
} catch (e) {
  failures++
  console.error('SMOKE FATAL', e)
} finally {
  if (browser) await browser.close().catch(() => undefined)
  await new Promise((resolve) => stub.close(resolve))
}
console.log(`\n共 ${results.length + (failures > 0 && results.length === 0 ? 1 : 0)} 条，失败 ${failures} 条；截图在 ${OUT}`)
process.exit(failures === 0 ? 0 : 1)
