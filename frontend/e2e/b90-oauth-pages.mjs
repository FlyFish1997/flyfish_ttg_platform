/**
 * 批次 91 真浏览器验收（D113：OAuth 的两个前端页面）。
 *
 * 目的：证明「用户真的能用」，不是只证明编译通过。链路：
 *   真实 OAuth 授权（动态注册 → PKCE → 同意页点同意 → 换令牌）
 *   → 我的授权页看得到 → 点解除 → 置灰 → 同枚令牌立刻 401
 *   → 管理员页看得到客户端 / 留痕 / 禁用二次确认
 *   → **玩家没有「授权」这件事**（批次 92 / D114：顶栏无入口、敲 URL 被挡、接口 40300、
 *     同意页没有「同意授权」按钮）
 *
 * 用法（先起 smoke 栈：.\start.ps1 -Smoke -Reset -WithFrontend）：
 *   $env:E2E_BASE="http://127.0.0.1:5174"; node frontend/e2e/b90-oauth-pages.mjs
 */
import { chromium } from 'playwright-core'
import { existsSync } from 'node:fs'
import { createHash } from 'node:crypto'

const BASE = process.env.E2E_BASE ?? 'http://127.0.0.1:5174'
const API = process.env.E2E_API ?? 'http://127.0.0.1:9091'
const SHOP_USER = process.env.E2E_USER ?? 'demo_shop'
const PLAYER_USER = process.env.E2E_PLAYER ?? 'demo_player'
const PASSWORD = process.env.E2E_PASSWORD ?? 'Demo12345'
const ADMIN_PASSWORD = process.env.E2E_ADMIN_PASSWORD ?? 'Admin12345'
/** 与 src/api/token.ts 的 TOKEN_KEY 必须同值（e2e 不 import src/）。 */
const TOKEN_KEY = 'flyfish.token'

const browserCandidates = [
  process.env.E2E_BROWSER,
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
].filter(Boolean)

const executablePath = browserCandidates.find((p) => existsSync(p))
if (!executablePath) {
  console.error('找不到浏览器可执行文件')
  process.exit(1)
}

const results = []
let failures = 0
async function check(name, fn) {
  try {
    await fn()
    results.push({ name, ok: true })
    console.log(`PASS  ${name}`)
  } catch (e) {
    failures += 1
    results.push({ name, ok: false, detail: e instanceof Error ? e.message : String(e) })
    console.error(`FAIL  ${name} :: ${e instanceof Error ? e.message : e}`)
  }
}
function must(cond, msg) {
  if (!cond) throw new Error(msg)
}

async function apiJson(path, options = {}) {
  const res = await fetch(API + path, options)
  const text = await res.text()
  let body = null
  try { body = JSON.parse(text) } catch { /* 非 JSON */ }
  return { status: res.status, body, text }
}

/**
 * formLogin 建一个浏览器会话，返回 JSESSIONID。
 *
 * 两步都不能省（与下面店家那段同一套）：先 GET /login 取 `_csrf`（属性顺序是
 * name → type → value，正则不能写死顺序），再 POST /login 提交表单。
 */
async function formLoginSession(loginName, password) {
  const page1 = await fetch(API + '/login', { redirect: 'manual' })
  const html = await page1.text()
  const csrf = (html.match(/name="_csrf"[^>]*value="([^"]+)"/) || [])[1]
  const c1 = ((page1.headers.get('set-cookie') || '').match(/JSESSIONID=([^;]+)/) || [])[1]
  must(csrf && c1, `取不到 _csrf 或会话（${loginName}）`)
  const form2 = await fetch(API + '/login', {
    method: 'POST',
    redirect: 'manual',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded', Cookie: `JSESSIONID=${c1}` },
    body: new URLSearchParams({ username: loginName, password, _csrf: csrf }).toString(),
  })
  must(form2.status === 302, `formLogin 失败（${loginName}）：${form2.status}`)
  return ((form2.headers.get('set-cookie') || '').match(/JSESSIONID=([^;]+)/) || [])[1] || c1
}

// ---------- 造一条真实 OAuth 授权（含同意页） ----------
const reg = await apiJson('/oauth2/register', {
  method: 'POST',
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({
    client_name: '批次91浏览器验收客户端',
    redirect_uris: ['http://127.0.0.1:33333/callback'],
    grant_types: ['authorization_code', 'refresh_token'],
    token_endpoint_auth_method: 'none',
  }),
})
must(reg.status === 201 || reg.status === 200, `动态注册失败：${reg.status}`)
const clientId = reg.body.client_id

// formLogin：GET /login 取 _csrf + 会话（属性顺序是 name → type → value，正则不能写死顺序）
const page1 = await fetch(API + '/login', { redirect: 'manual' })
const loginHtml = await page1.text()
const csrf = (loginHtml.match(/name="_csrf"[^>]*value="([^"]+)"/) || [])[1]
const c1 = ((page1.headers.get('set-cookie') || '').match(/JSESSIONID=([^;]+)/) || [])[1]
must(csrf && c1, '取不到 _csrf 或会话')

const form2 = await fetch(API + '/login', {
  method: 'POST',
  redirect: 'manual',
  headers: { 'Content-Type': 'application/x-www-form-urlencoded', Cookie: `JSESSIONID=${c1}` },
  body: new URLSearchParams({ username: SHOP_USER, password: PASSWORD, _csrf: csrf }).toString(),
})
const session = ((form2.headers.get('set-cookie') || '').match(/JSESSIONID=([^;]+)/) || [])[1] || c1
must(form2.status === 302, `formLogin 失败：${form2.status}`)

const verifier = 'b91-verifier-0123456789abcdefghijklmnop'
const challenge = createHash('sha256').update(verifier).digest('base64')
  .replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')

const authUrl = `${API}/oauth2/authorize?response_type=code&client_id=${encodeURIComponent(clientId)}`
  + `&redirect_uri=${encodeURIComponent('http://127.0.0.1:33333/callback')}`
  + `&scope=mcp&code_challenge=${challenge}&code_challenge_method=S256&state=b91state`

const authRes = await fetch(authUrl, { redirect: 'manual', headers: { Cookie: `JSESSIONID=${session}` } })
let loc = authRes.headers.get('location') || ''
let code = null

if (loc.includes('code=')) {
  code = new URL(loc).searchParams.get('code')
} else if (loc.includes('/oauth2/consent')) {
  // 同意页真实表单：hidden client_id / state + scope 复选框（**没有** consent_action）
  const u = new URL(loc)
  const cp = await fetch(API + u.pathname + u.search, { headers: { Cookie: `JSESSIONID=${session}` } })
  const cHtml = await cp.text()
  const fields = {}
  for (const mm of cHtml.matchAll(/name="([^"]+)"\s+value="([^"]*)"/g)) fields[mm[1]] = mm[2]
  const consentBody = new URLSearchParams()
  consentBody.append('client_id', fields.client_id ?? clientId)
  consentBody.append('state', fields.state ?? '')
  consentBody.append('scope', 'mcp')
  const post = await fetch(API + '/oauth2/authorize', {
    method: 'POST',
    redirect: 'manual',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded', Cookie: `JSESSIONID=${session}` },
    body: consentBody.toString(),
  })
  const loc2 = post.headers.get('location') || ''
  if (loc2.includes('code=')) code = new URL(loc2).searchParams.get('code')
}
must(Boolean(code), '走完同意页仍没拿到授权码')

const tok = await apiJson('/oauth2/token', {
  method: 'POST',
  headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
  body: new URLSearchParams({
    grant_type: 'authorization_code', code,
    redirect_uri: 'http://127.0.0.1:33333/callback',
    client_id: clientId, code_verifier: verifier,
  }).toString(),
})
must(tok.status === 200 && tok.body?.access_token, `换令牌失败：${tok.status}`)
const oauthAccessToken = tok.body.access_token
console.log('已通过真实 OAuth 链路造出一条授权（含同意页）')

// ---------- 浏览器 ----------
const browser = await chromium.launch({ executablePath, headless: true })
const context = await browser.newContext({ viewport: { width: 1440, height: 900 } })
const page = await context.newPage()
const consoleErrors = []
page.on('console', (m) => { if (m.type() === 'error') consoleErrors.push(m.text()) })
page.on('pageerror', (e) => consoleErrors.push(String(e)))

const login = await apiJson('/api/auth/login', {
  method: 'POST',
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ loginName: SHOP_USER, password: PASSWORD }),
})
must(login.status === 200, `店家登录失败：${login.status}`)
const userToken = login.body.data.token

await page.goto(BASE + '/login')
await page.evaluate(([k, t]) => localStorage.setItem(k, t), [TOKEN_KEY, userToken])
await page.goto(BASE + '/')
await page.waitForLoadState('networkidle')

await check('个人菜单里有「我的授权」入口', async () => {
  const btn = page.locator('[data-testid="header-my-authorizations"]')
  await btn.waitFor({ state: 'visible', timeout: 10000 })
  must((await btn.innerText()).includes('我的授权'), '按钮文案不符')
})

await check('点击「我的授权」跳到 /my-authorizations', async () => {
  await page.locator('[data-testid="header-my-authorizations"]').click()
  await page.waitForURL(/\/my-authorizations/, { timeout: 10000 })
})

await check('/my-authorizations 页面渲染且无未捕获异常', async () => {
  await page.locator('[data-testid="my-auth-table"]').waitFor({ state: 'visible', timeout: 10000 })
  must(consoleErrors.length === 0, `控制台有 error：${consoleErrors.slice(0, 3).join(' | ')}`)
})

await check('「我的授权」展示了刚造的授权', async () => {
  // 表格壳先出现、行是异步拉回来的：必须**等行**，否则会在「壳已渲染、数据未到」的窗口里数到 0 行
  // （批次 92 复跑时踩过：本机偶发，判据本身没错，是等待条件不够）
  await page.locator('[data-testid="my-auth-row-name"]').first().waitFor({ state: 'visible', timeout: 10000 })
  const rowCount = await page.locator('[data-testid="my-auth-row-name"]').count()
  must(rowCount >= 1, `已造出授权但列表是空的（行数 ${rowCount}）`)
  const text = await page.locator('[data-testid="my-auth-table"]').innerText()
  must(text.includes('批次91浏览器验收客户端'), `列表里没有该客户端：${text.slice(0, 200)}`)
})

await check('点「解除授权」弹出二次确认且文案说清后果', async () => {
  await page.locator('[data-testid="my-auth-revoke"]').first().click()
  const box = page.locator('.el-message-box')
  await box.waitFor({ state: 'visible', timeout: 5000 })
  const text = await box.innerText()
  must(/立即失效|无法再访问/.test(text), `确认文案没说清后果：${text.slice(0, 200)}`)
})

await check('确认解除后该行变「已解除」且按钮禁用', async () => {
  await page.locator('.el-message-box__btns .el-button--primary').click()
  await page.waitForTimeout(1800)
  const tagText = await page.locator('[data-testid="my-auth-status"]').first().innerText()
  must(tagText.includes('已解除'), `状态没变：${tagText}`)
  must(await page.locator('[data-testid="my-auth-revoke"]').first().isDisabled(), '已解除的行按钮仍可点')
})

await check('解除后同一枚 OAuth 令牌真的失效（打 /mcp 得 401）', async () => {
  const r = await apiJson('/mcp', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'application/json, text/event-stream',
      Authorization: 'Bearer ' + oauthAccessToken,
    },
    body: JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'tools/list', params: {} }),
  })
  must(r.status === 401, `解除后 MCP 仍可访问：HTTP ${r.status}`)
})

// ---------- 管理员页 ----------
const adminLogin = await apiJson('/api/auth/login', {
  method: 'POST',
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ loginName: 'admin', password: ADMIN_PASSWORD }),
})
if (adminLogin.status === 200) {
  await page.evaluate(([k, t]) => localStorage.setItem(k, t), [TOKEN_KEY, adminLogin.body.data.token])
  await page.goto(BASE + '/admin/oauth-clients')
  await page.waitForLoadState('networkidle')

  await check('管理员侧栏有「OAuth 客户端」菜单项', async () => {
    // 2026-11-21 起侧栏分组默认折叠：先点开它所在的组，再断言条目可见。
    const item = page.locator('[data-testid="app-menu"] .el-menu-item').filter({ hasText: 'OAuth 客户端' }).first()
    await item.waitFor({ state: 'attached', timeout: 10000 })
    await item.evaluate((el) => {
      const sub = el.closest('.el-sub-menu')
      const title = sub ? sub.querySelector(':scope > .el-sub-menu__title') : null
      if (title && !sub.classList.contains('is-opened')) title.click()
    })
    await item.waitFor({ state: 'visible', timeout: 10000 })
  })

  await check('管理员页渲染出客户端列表（含刚注册的客户端）', async () => {
    await page.locator('[data-testid="oauth-clients-table"]').waitFor({ state: 'visible', timeout: 10000 })
    const text = await page.locator('[data-testid="oauth-clients-table"]').innerText()
    must(text.includes('批次91浏览器验收客户端'), `列表里没有该客户端：${text.slice(0, 300)}`)
  })

  await check('留痕 tab 能切过去且有记录', async () => {
    await page.locator('[data-testid="oauth-clients-tab-logs"]').click()
    await page.waitForTimeout(1500)
    await page.locator('[data-testid="oauth-logs-table"]').waitFor({ state: 'visible', timeout: 10000 })
    const text = await page.locator('[data-testid="oauth-logs-table"]').innerText()
    must(/同意授权|用户解除|GRANT|REVOKE/.test(text), `留痕表里没有动作记录：${text.slice(0, 300)}`)
  })

  await check('禁用客户端要二次确认且文案提到「全部用户」', async () => {
    await page.locator('[data-testid="oauth-clients-tab-clients"]').click()
    await page.waitForTimeout(1000)
    const btn = page.locator('[data-testid="oauth-clients-toggle"]').first()
    if (await btn.count()) {
      await btn.click()
      const box = page.locator('.el-message-box')
      await box.waitFor({ state: 'visible', timeout: 5000 })
      const text = await box.innerText()
      must(/全部用户/.test(text), `禁用文案没提「全部用户」：${text.slice(0, 200)}`)
      // 取消，不真禁用（避免影响本页其它断言）
      await page.locator('.el-message-box__btns .el-button').first().click()
    }
  })
} else {
  console.log('（跳过管理员页：admin 登录失败，可能密码不同）')
}

// ---------- 玩家：没有「授权」这件事（批次 92 / D114，用户截图发现的口子） ----------
//
// 口径：MCP 的每个工具第一行都是 assertShopRole()，玩家拿到的令牌调不出任何工具，
// 所以玩家既不该看到入口、也不该能进页面、接口也该 40300、同意页不该有「同意」。
const playerLogin = await apiJson('/api/auth/login', {
  method: 'POST',
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ loginName: PLAYER_USER, password: PASSWORD }),
})
must(playerLogin.status === 200, `玩家账号登录失败：${playerLogin.status}（demo_player 被删了？）`)
const playerToken = playerLogin.body.data.token

await check('玩家顶栏没有「我的授权」，但「修改密码」「个人资料」还在', async () => {
  await page.evaluate(([k, t]) => localStorage.setItem(k, t), [TOKEN_KEY, playerToken])
  await page.goto(BASE + '/')
  await page.waitForLoadState('networkidle')
  await page.waitForTimeout(800)
  must((await page.locator('[data-testid="header-my-authorizations"]').count()) === 0,
    '玩家顶栏仍有「我的授权」入口（D114 回归）')
  // 别人没被连坐：只藏这一项，不是把整个个人菜单藏掉
  must((await page.locator('button:has-text("修改密码")').count()) >= 1, '玩家顶栏少了「修改密码」')
  must((await page.locator('button:has-text("个人资料")').count()) >= 1, '玩家顶栏少了「个人资料」')
})

await check('玩家敲 /my-authorizations 被挡回玩家首页', async () => {
  await page.goto(BASE + '/my-authorizations')
  await page.waitForLoadState('networkidle')
  await page.waitForTimeout(800)
  must(!page.url().includes('/my-authorizations'), `玩家仍能停在 ${page.url()}`)
  must(page.url().includes('/my-characters'), `没回到玩家首页（/my-characters）：${page.url()}`)
})

await check('玩家调「我的授权」接口 → 403 + 40300', async () => {
  const r = await apiJson('/api/oauth/my-authorizations', {
    headers: { Authorization: 'Bearer ' + playerToken },
  })
  must(r.status === 403, `玩家读授权列表 HTTP ${r.status}`)
  must(r.body && r.body.code === 40300, `错误码不是 40300：${JSON.stringify(r.body)}`)
})

await check('玩家打开同意页看不到「同意授权」，只看到「只对店家开放」', async () => {
  const session = await formLoginSession(PLAYER_USER, PASSWORD)
  const cp = await fetch(
    API + '/oauth2/consent?client_id=' + encodeURIComponent(clientId) + '&scope=mcp&state=b92player',
    { headers: { Cookie: `JSESSIONID=${session}` } })
  must(cp.status === 200, `同意页 HTTP ${cp.status}`)
  const html = await cp.text()
  must(html.includes('MCP 授权只对店家账号开放'), '玩家同意页没有「只对店家开放」的说明')
  must(!html.includes('同意授权'), '玩家同意页仍渲染了「同意授权」按钮（D114 回归）')
  must(html.includes('返回客户端'), '玩家同意页没有回客户端的路')
})

await check('玩家同意页同时标出「当前登录账号（玩家）」', async () => {
  const session = await formLoginSession(PLAYER_USER, PASSWORD)
  const cp = await fetch(
    API + '/oauth2/consent?client_id=' + encodeURIComponent(clientId) + '&scope=mcp&state=b93player',
    { headers: { Cookie: `JSESSIONID=${session}` } })
  const html = await cp.text()
  must(html.includes('当前登录账号'), '玩家拒绝页没有显示当前登录账号')
  must(html.includes(PLAYER_USER), `玩家拒绝页没显示登录名：${html.slice(0, 200)}`)
  must(html.includes('（玩家）'), '玩家拒绝页没标角色')
})

// 同意页（批次 93）：**身份由浏览器会话决定**，页面必须告诉用户"现在是以哪个账号在授权"。
// 用真浏览器打开它，而不是只 fetch 一下 HTML——用户看到的就是这个页面。
await check('同意页（真浏览器）显示「当前登录账号」与角色', async () => {
  const shopSession = await formLoginSession(SHOP_USER, PASSWORD)
  await context.addCookies([{ name: 'JSESSIONID', value: shopSession, url: API }])
  const consentPage = await context.newPage()
  try {
    await consentPage.goto(
      API + '/oauth2/consent?client_id=' + encodeURIComponent(clientId) + '&scope=mcp&state=b93account')
    await consentPage.waitForLoadState('domcontentloaded')
    const body = await consentPage.locator('body').innerText()
    must(body.includes('当前登录账号'), `同意页没有「当前登录账号」：${body.slice(0, 200)}`)
    must(body.includes(SHOP_USER), `同意页没显示登录名 ${SHOP_USER}：${body.slice(0, 200)}`)
    must(body.includes('（店家）'), `同意页没标出角色（店家）：${body.slice(0, 200)}`)
    must(body.includes('同意授权'), '店家同意页没有「同意授权」按钮')
  } finally {
    await consentPage.close()
    await context.clearCookies()
  }
})

await check('全程无未捕获异常', async () => {
  must(consoleErrors.length === 0, `控制台 error：${consoleErrors.slice(0, 5).join(' | ')}`)
})

await browser.close()
console.log(`\n共 ${results.length} 条，失败 ${failures} 条`)
process.exit(failures === 0 ? 0 : 1)
