#!/usr/bin/env node
/**
 * 真浏览器冒烟：用 **playwright-core 驱动本机已安装的 Edge/Chrome**（**不下载浏览器**）。
 *
 * 为什么必须有它：批次 2/3 的验收标准是「真浏览器里点完一条完整链路」，
 * 而 HTTP 级断言**证明不了** Vue 挂载、路由守卫、Element Plus 渲染、控制台异常这些事。
 * 之前项目里也记着一条历史缺口（D3：只验过服务端返回的 CORS 头，没在真浏览器里验过）。
 *
 * 跑之前需要两个东西在跑：
 *   1) 后端（带演示数据）：`.\start.ps1 -Demo`（或 `mvn spring-boot:run` + APP_DEMO_ENABLED=true）
 *   2) 前端服务：`pnpm.cmd run dev`（5173）或 `pnpm.cmd run build && pnpm.cmd run preview`（5173）
 *
 * 用法：
 *   node frontend/e2e/smoke.mjs
 * 环境变量：
 *   E2E_BASE（默认 http://127.0.0.1:5173）、E2E_USER / E2E_PASSWORD（默认演示店家 demo_shop/Demo12345）
 *   E2E_BROWSER（指定浏览器可执行文件）、E2E_OUT（截图目录，默认 .probe/e2e-shots）
 *
 * 退出码：0 = 全过；1 = 有失败（并打印每条失败的原因）。截图逐页留在 E2E_OUT。
 */
import { chromium } from 'playwright-core'
import { existsSync, mkdirSync } from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const here = path.dirname(fileURLToPath(import.meta.url))
const BASE = process.env.E2E_BASE ?? 'http://127.0.0.1:5173'
const USER = process.env.E2E_USER ?? 'demo_shop'
const PASSWORD = process.env.E2E_PASSWORD ?? 'Demo12345'
const OUT = process.env.E2E_OUT ?? path.resolve(here, '../../.probe/e2e-shots')

const browserCandidates = [
  process.env.E2E_BROWSER,
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Google/Chrome/Application/chrome.exe'
].filter(Boolean)

const results = []
let failures = 0

async function check(name, fn) {
  try {
    await fn()
    results.push({ name, ok: true, detail: '' })
    console.log(`PASS  ${name}`)
  } catch (e) {
    failures += 1
    const detail = e instanceof Error ? e.message : String(e)
    results.push({ name, ok: false, detail })
    console.error(`FAIL  ${name} :: ${detail}`)
  }
}

function must(condition, message) {
  if (!condition) {
    throw new Error(message)
  }
}

const executablePath = browserCandidates.find((p) => existsSync(p))
if (!executablePath) {
  console.error('找不到 Edge/Chrome 可执行文件。用 E2E_BROWSER=<路径> 指定。候选：')
  for (const c of browserCandidates) console.error(`  - ${c}`)
  process.exit(1)
}

mkdirSync(OUT, { recursive: true })
console.log(`浏览器：${executablePath}`)
console.log(`前端：  ${BASE}`)
console.log(`账号：  ${USER}`)
console.log(`截图：  ${OUT}\n`)

const browser = await chromium.launch({ executablePath, headless: true })
const context = await browser.newContext({ viewport: { width: 1440, height: 900 } })
const page = await context.newPage()

/** 未捕获的 JS 异常 = 真缺陷（Vue 警告与控制台 error 只记不判，避免误报）。 */
const pageErrors = []
page.on('pageerror', (e) => pageErrors.push(e.message))
const consoleErrors = []
page.on('console', (m) => {
  if (m.type() === 'error') consoleErrors.push(m.text())
})

await check('登录页渲染出表单（Vue 已挂载）', async () => {
  await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
  await page.waitForSelector('input', { timeout: 15000 })
  must((await page.locator('input').count()) >= 2, '登录页应有至少两个输入框（账号 / 密码）')
  must((await page.title()).includes('flyfish'), `页面标题应含 flyfish，实际：${await page.title()}`)
  await page.screenshot({ path: path.join(OUT, '01-login.png') })
})

await check('错误密码被拒：留在登录页且给出提示', async () => {
  await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
  const inputs = page.locator('input')
  await inputs.nth(0).fill(USER)
  await inputs.nth(1).fill('definitely-wrong-1')
  await page.getByRole('button', { name: '登录' }).click()
  await page.waitForTimeout(1200)
  must(page.url().includes('/login'), `密码错不该跳走，实际 URL：${page.url()}`)
  const alert = await page.locator('.el-alert').count()
  must(alert >= 1, '应显示错误提示（el-alert）')
  await page.screenshot({ path: path.join(OUT, '02-login-failed.png') })
})

await check('正确登录后进入主界面（侧边栏可见）', async () => {
  await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
  const inputs = page.locator('input')
  await inputs.nth(0).fill(USER)
  await inputs.nth(1).fill(PASSWORD)
  await page.getByRole('button', { name: '登录' }).click()
  await page.waitForURL((u) => !u.pathname.startsWith('/login'), { timeout: 15000 })
  await page.waitForSelector('.el-menu', { timeout: 15000 })
  await page.screenshot({ path: path.join(OUT, '03-after-login.png') })
})

await check('刷新页面后仍保持登录（token 持久化）', async () => {
  await page.reload({ waitUntil: 'domcontentloaded' })
  await page.waitForSelector('.el-menu', { timeout: 15000 })
  must(!page.url().includes('/login'), '刷新后不该被踢回登录页')
})

/**
 * 回归判据（2026-10-11 用户验收时发现）：**身份与退出按钮必须在右上角**。
 * 原实现把内层 `el-container` 也绑成了窄屏方向，宽屏下 `el-header` 变成「侧栏与内容之间的一列」，
 * 身份与退出按钮垂直居中地漂在页面左侧中部（看起来像跑到了左下角）。
 * 只断言"页面能渲染、无异常"照不到这类问题——所以要量**几何位置**。
 */
await check('顶部身份栏在右上角（不是侧边中部）', async () => {
  const header = await page.locator('.el-header').boundingBox()
  must(header, '找不到 .el-header')
  must(header.y <= 12, `身份栏应贴顶，实际 y=${header.y}`)
  must(header.height <= 100, `身份栏应只有一行高，实际 height=${header.height}`)

  const sidebar = await page.locator('.el-aside').boundingBox()
  if (sidebar) {
    must(
      header.x >= sidebar.x + sidebar.width - 2,
      `身份栏应在侧栏右侧，实际 header.x=${header.x}、侧栏右缘=${sidebar.x + sidebar.width}`
    )
  }

  const logout = await page.getByRole('button', { name: '退出登录' }).boundingBox()
  must(logout, '找不到「退出登录」按钮')
  must(logout.y <= 100, `退出登录按钮应在页面顶部，实际 y=${logout.y}`)
  must(logout.x > page.viewportSize().width / 2, `退出登录按钮应在右半屏，实际 x=${logout.x}`)
  await page.screenshot({ path: path.join(OUT, '04-header-position.png') })
})

const authedRoutes = [
  ['/scenarios', '剧本'],
  ['/chapters', '独立章节'],
  ['/bookshelves', '书架'],
  ['/shares', '别人分享给我的'],
  ['/npc-characters', 'NPC'],
  ['/maps', '地图'],
  ['/buildings', '建筑']
]

for (const [route, label] of authedRoutes) {
  await check(`页面可打开且无未捕获异常：${label}（${route}）`, async () => {
    const before = pageErrors.length
    await page.goto(`${BASE}${route}`, { waitUntil: 'domcontentloaded' })
    await page.waitForSelector('.el-main', { timeout: 15000 })
    await page.waitForTimeout(600)
    const fresh = pageErrors.slice(before)
    must(fresh.length === 0, `该页抛了未捕获异常：${fresh.join(' | ')}`)
    await page.screenshot({ path: path.join(OUT, `page${route.replace(/\//g, '-')}.png`) })
  })
}

await check('非管理员访问 /admin/shops 被路由守卫挡回', async () => {
  await page.goto(`${BASE}/admin/shops`, { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(800)
  // demo_shop 是店家（非管理员）→ 守卫应把它送回 /scenarios
  must(!page.url().includes('/admin/shops'), `店家不该停在管理员页，实际 URL：${page.url()}`)
})

await check('退出登录回到登录页', async () => {
  await page.goto(`${BASE}/scenarios`, { waitUntil: 'domcontentloaded' })
  await page.waitForSelector('.el-menu', { timeout: 15000 })
  await page.getByRole('button', { name: '退出登录' }).click()
  await page.waitForURL((u) => u.pathname.startsWith('/login'), { timeout: 10000 })
})

/**
 * 回归判据（2026-10-11 独立验证者发现）：**失效令牌首次导航必须被送回登录页**。
 * 原实现里路由守卫先判"有没有令牌"、再 `refreshMe()`，而 `refreshMe` 是在 401 之后才清令牌的——
 * 少一次重判就会放行到受保护页面，要第二次导航才回登录页。
 */
await check('失效令牌首次导航被送回登录页（且令牌被清掉）', async () => {
  await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
  await page.evaluate(() => localStorage.setItem('flyfish.token', 'garbage.token.value'))
  await page.goto(`${BASE}/scenarios`, { waitUntil: 'domcontentloaded' })
  await page.waitForURL((u) => u.pathname.startsWith('/login'), { timeout: 10000 })
  const left = await page.evaluate(() => localStorage.getItem('flyfish.token'))
  must(left === null, `失效令牌应被清掉，实际还在：${String(left)}`)
  await page.screenshot({ path: path.join(OUT, '99-stale-token.png') })
})

/**
 * 回归判据（批次 6，用户验收要求）：**权限分离**——玩家只能看到/进入自己的三项，
 * 且**直接敲店家专属 URL 会被挡回**（"只把菜单藏起来"不算数）。
 *
 * 两条设计要点：
 * 1. 用**另一个 browser context** 跑玩家流程，不动主流程（演示店家）的登录态；
 * 2. 断言**菜单条数 + 三个菜单名都在 + 被挡回后的落点**，而不是"菜单里没有某个字"——
 *    后者碰上改文案就假绿（本项目已经吃过"看着绿其实没验到"的亏）。
 */
await check('权限分离：玩家只有三项菜单，且敲店家 URL 被挡回（批次 6）', async () => {
  const playerContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const playerPage = await playerContext.newPage()
  const playerErrors = []
  playerPage.on('pageerror', (e) => playerErrors.push(e.message))
  try {
    const playerUser = process.env.E2E_PLAYER_USER ?? 'demo_player'
    const playerPassword = process.env.E2E_PLAYER_PASSWORD ?? 'Demo12345'

    await playerPage.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
    const inputs = playerPage.locator('input')
    await inputs.nth(0).fill(playerUser)
    await inputs.nth(1).fill(playerPassword)
    await playerPage.getByRole('button', { name: '登录' }).click()
    await playerPage.waitForURL((u) => !u.pathname.startsWith('/login'), { timeout: 15000 })
    await playerPage.waitForSelector('.el-menu', { timeout: 15000 })

    const menuTexts = await playerPage.locator('.el-menu > .el-menu-item').allInnerTexts()
    const joined = menuTexts.map((t) => t.trim()).join(' | ')
    must(
      menuTexts.length === 3,
      `玩家菜单应恰好 3 项（我的角色卡 / 我的战役 / 历史对局），实际 ${menuTexts.length} 项：${joined}`
    )
    for (const expected of ['我的角色卡', '我的战役', '历史对局']) {
      must(joined.includes(expected), `玩家菜单缺「${expected}」，实际：${joined}`)
    }

    // 敲店家专属 URL：必须被**挡回**玩家首页（不是只隐藏菜单）
    await playerPage.goto(`${BASE}/scenarios`, { waitUntil: 'domcontentloaded' })
    await playerPage.waitForFunction(() => !location.pathname.startsWith('/scenarios'), null, { timeout: 15000 })
    const landed = new URL(playerPage.url()).pathname
    must(landed === '/my-characters', `玩家访问 /scenarios 应落到 /my-characters，实际：${landed}`)

    await playerPage.screenshot({ path: path.join(OUT, '05-player-home.png') })
    must(playerErrors.length === 0, `玩家页面不该有未捕获异常：${playerErrors.join(' | ')}`)
  } finally {
    await playerContext.close()
  }
})

await browser.close()

console.log('\n—— 真浏览器冒烟汇总 ——')
for (const r of results) {
  console.log(`${r.ok ? 'PASS' : 'FAIL'}  ${r.name}${r.ok ? '' : `  :: ${r.detail}`}`)
}
if (consoleErrors.length > 0) {
  console.log(`\n（提示）控制台 error 共 ${consoleErrors.length} 条，未计入判据：`)
  for (const c of consoleErrors.slice(0, 10)) console.log(`  - ${c}`)
}
console.log(`\n共 ${results.length} 条，失败 ${failures} 条；截图在 ${OUT}`)
process.exit(failures === 0 ? 0 : 1)
