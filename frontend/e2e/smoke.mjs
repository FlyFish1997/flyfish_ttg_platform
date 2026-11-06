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
import { startAiCenterStub } from './ai-center-stub.mjs'

const here = path.dirname(fileURLToPath(import.meta.url))
const BASE = process.env.E2E_BASE ?? 'http://127.0.0.1:5173'
const USER = process.env.E2E_USER ?? 'demo_shop'
const PASSWORD = process.env.E2E_PASSWORD ?? 'Demo12345'
/** 玩家侧流程（权限分离与带卡进团）用的账号，与店家分开。 */
const PLAYER_USER = process.env.E2E_PLAYER_USER ?? 'demo_player'
const PLAYER_USER_PASSWORD = process.env.E2E_PLAYER_PASSWORD ?? 'Demo12345'
const OUT = process.env.E2E_OUT ?? path.resolve(here, '../../.probe/e2e-shots')

/**
 * 后端"未登录或登录已失效"的业务码（契约 §8）。
 * ⚠️ **与 `src/api/apiCodes.ts` 的 `AUTH_EXPIRED_CODE` 必须同值**（e2e 脚本不 import `src/`，
 * 避免依赖 `vite dev` 的模块路径，所以这里留一份；改一处就要改两处）。
 */
const AUTH_EXPIRED_CODE = 40100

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

/**
 * （契约 §46.8 / D28）：**stub AI 中心**必须与后端同时就绪。
 *
 * 后端启动参数（Lead 统一起，见任务约定）：
 *   APP_AI_CENTER_ENABLED=true
 *   APP_AI_CENTER_BASE_URL=http://127.0.0.1:18991   ← 与 E2E_AI_CENTER_PORT 同值
 *   APP_AI_CENTER_SECRET=b39smoke（任意值，stub 只检查请求头是否存在）
 *
 * 端口默认 **18991**（不用 0：后端在启动时绑定 base-url，需要确定值）。
 * 这里在浏览器启动前就起 stub：端口被占时立刻失败，不会白跑前面 72 条。
 */
const aiCenterPort = Number(process.env.E2E_AI_CENTER_PORT ?? 18991)
const aiStub = await startAiCenterStub({ port: aiCenterPort })
console.log(`stub AI 中心：${aiStub.url}（端口 ${aiStub.port}，日志 ${aiStub.logPath}）`)
console.log(`后端应带：APP_AI_CENTER_ENABLED=true APP_AI_CENTER_BASE_URL=${aiStub.url}\n`)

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

/**
 * 记录运行期出现的 401。**只有业务码 `40100` 会**触发 `frontend/src/api/client.ts` 的 `clearToken()`
 * （/ D22 之后按业务码判，不再按 HTTP 状态码判——`40103` 那类同样走 401，但只抛错、不清令牌），
 * 那时主 context 会掉登录，后面所有判据会连着红一片。
 * 以前这类间歇红只能靠猜；现在失败时至少能看到是**哪个请求**返回的 401。
 */
const auth401 = []
page.on('response', (r) => {
  if (r.status() === 401) auth401.push(`${r.request().method()} ${new URL(r.url()).pathname}`)
})

/**
 * 需要**店家会话**的判据先过这一关：令牌没了、或已被服务端拒（非 200）就重新登录。
 *
 * 为什么必须有它（2026-10-15 实测）：整轮冒烟要跑几十条判据、好几分钟；期间一旦令牌失效，
 * 批次 11 返工期的 6 次运行里有 3 次出现「先红在既有判据上、再连累后面的判据」的间歇红，
 * 而失败点全是「reload 后等不到 `.el-menu`」——即页面已被踢回 `/login`。
 * 它**只恢复会话，不改变任何判据的断言语义**（断言仍是原来那些）。
 */
async function ensureShopSession(target = page) {
  const status = await target.evaluate(async () => {
    const token = localStorage.getItem('flyfish.token')
    if (!token) {
      return 0
    }
    const resp = await fetch('/api/users/me', {
      headers: { Authorization: `Bearer ${token}` },
      cache: 'no-store'
    })
    return resp.status
  })
  if (status === 200) {
    return
  }
  await target.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
  const inputs = target.locator('input')
  await inputs.nth(0).fill(USER)
  await inputs.nth(1).fill(PASSWORD)
  await target.getByRole('button', { name: '登录' }).click()
  await target.waitForURL((u) => !u.pathname.startsWith('/login'), { timeout: 15000 })
}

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
    await ensureShopSession()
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
 *
 * ⚠️ 这一条跑完，主 context 是**未登录**状态（它故意把令牌写成垃圾值）。
 * 所以紧接着要**重新登录店家**：此前，这条判据后面没有别的主 context 判据，
 * 缺这一步不会被打红；三条店家判据加在后面，漏了就会全部假红
 * （2026-10-14 实测：6 条新判据全红，根因就在这一处）。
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

/** 把主 context 重新登成演示店家（给后面所有店家判据用；见上一条的提醒）。 */
await check('恢复主 context 的店家登录态（后续店家判据的前置）', async () => {
  await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
  const inputs = page.locator('input')
  await inputs.nth(0).fill(USER)
  await inputs.nth(1).fill(PASSWORD)
  await page.getByRole('button', { name: '登录' }).click()
  await page.waitForURL((u) => !u.pathname.startsWith('/login'), { timeout: 15000 })
  await page.waitForSelector('.el-menu', { timeout: 15000 })
  const left = await page.evaluate(() => localStorage.getItem('flyfish.token'))
  must(left !== null && left !== '', '重新登录后令牌应回到 localStorage')
})

/**
 * 回归判据（用户验收要求）：**权限分离**——玩家只能看到/进入自己的三项，
 * 且**直接敲店家专属 URL 会被挡回**（"只把菜单藏起来"不算数）。
 *
 * 两条设计要点：
 * 1. 用**另一个 browser context** 跑玩家流程，不动主流程（演示店家）的登录态；
 * 2. 断言**菜单条数 + 三个菜单名都在 + 被挡回后的落点**，而不是"菜单里没有某个字"——
 *    后者碰上改文案就假绿（本项目已经吃过"看着绿其实没验到"的亏）。
 */
await check('权限分离：玩家只有七项菜单（含「技能天赋商城」，契约 §68.9），且敲店家 URL 被挡回（批次 6）', async () => {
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
      menuTexts.length === 7,
      `玩家菜单应恰好 7 项（我的角色卡 / 我的战役 / 历史对局 / 我的仓库 / 商店 / 交易 / 技能天赋商城，契约 §68.9），` +
        `实际 ${menuTexts.length} 项：${joined}`
    )
    for (const expected of ['我的角色卡', '我的战役', '历史对局', '我的仓库', '商店', '交易', '技能天赋商城']) {
      must(joined.includes(expected), `玩家菜单缺「${expected}」，实际：${joined}`)
    }

    // 敲店家专属 URL：必须被**挡回**玩家首页（不是只隐藏菜单）
    await playerPage.goto(`${BASE}/scenarios`, { waitUntil: 'domcontentloaded' })
    await playerPage.waitForFunction(() => !location.pathname.startsWith('/scenarios'), null, { timeout: 15000 })
    const landed = new URL(playerPage.url()).pathname
    must(landed === '/my-characters', `玩家访问 /scenarios 应落到 /my-characters，实际：${landed}`)

    // 新增的店家专属页同样必须被守卫挡回（契约 §42.6：`/worldviews` 是 shopOnly）
    await playerPage.goto(`${BASE}/worldviews`, { waitUntil: 'domcontentloaded' })
    await playerPage.waitForFunction(() => location.pathname !== '/worldviews', null, { timeout: 15000 })
    must(
      new URL(playerPage.url()).pathname === '/my-characters',
      `玩家访问 /worldviews 应落到 /my-characters，实际：${new URL(playerPage.url()).pathname}`
    )

    await playerPage.screenshot({ path: path.join(OUT, '05-player-home.png') })
    must(playerErrors.length === 0, `玩家页面不该有未捕获异常：${playerErrors.join(' | ')}`)
  } finally {
    await playerContext.close()
  }
})

/**
 * =====================================================================================
 * （契约 §18 战役角色卡 / §16 战斗）：店家侧两个新页 + 玩家侧「带卡进团」
 *
 * 纪律与前面各条一致：
 * - **每轮用 `Date.now()` 命名新建对象**：演示库会累积，判据只看本轮创建的那几条；
 * - **一条判据一个 `check()`**，每条都断言 `pageerror` 增量为 0；
 * - 负判据（没有地图时「建战斗」禁用、玩家的卡在店家页没有启停按钮、玩家敲店家 URL 被挡回）
 *   与正判据同等对待，不打折。
 * =====================================================================================
 */

const RUN = Date.now()
const CAMPAIGN_NAME = `批次11冒烟战役-${RUN}`
const NPC_NAME = `批次11冒烟NPC-${RUN}`
/**
 * 判据 3 用**另外两张互不同名**的 NPC 卡。
 *
 * 为什么必须分开命名：判据 3 也要往判据 1/2 那个战役里放一张卡，而判据 2 已经往同一个战役里
 * 放过一张 `NPC_NAME`；同名的第二张卡会让"按卡名找表格行"分不清是哪一张（实测：旧行本来就
 * 在列表里，`.first()` 找到的是旧行，判据拿到的是**别人的状态**，等于没验）。
 */
const NPC_NAME_3 = `批次11冒烟NPC3-${RUN}`
const NPC_NAME_4 = `批次11冒烟NPC4-${RUN}`
const PLAYER_CARD_NAME = `批次11冒烟玩家卡-${RUN}`
const PLAYER_CARD2_NAME = `批次11冒烟玩家卡2-${RUN}`
const MAP_NAME = `批次11冒烟地图-${RUN}`
/** 「没有地图」这条负判据要用一个**全新的剧本**：演示剧本的章节只能有一张图，重跑时就没了。 */
const FRESH_SCENARIO_NAME = `批次11冒烟剧本-${RUN}`
const FRESH_CHAPTER_NAME = `批次11冒烟章节-${RUN}`
const NO_MAP_CAMPAIGN_NAME = `批次11无图冒烟战役-${RUN}`

let e2eCampaignId = ''
let e2eNpcCharacterId = ''

/** 等一个包含某段文字的表行出现（别拿刚渲染一半的列表做断言）。 */
async function waitForRowText(target, text, timeout = 15000) {
  await target
    .locator('.el-table__row')
    .filter({ hasText: text })
    .first()
    .waitFor({ state: 'visible', timeout })
}

/** 在 Element Plus 的输入框（含 `el-input-number` 内部的 `input`）里整体替换成新值。 */
async function typeInto(locator, value) {
  await locator.click()
  await locator.press(process.platform === 'darwin' ? 'Meta+a' : 'Control+a')
  await locator.pressSequentially(String(value), { delay: 10 })
}

/**
 * 打开「技能定义」独立页（接口契约 §68.9：技能 / 天赋已从「基础数据维护」页提级为独立路由）。
 *
 * 为什么抽成一个函数：本文件有 8 处判据要进这两个页面（新建 / 编辑 / 启停 / 定价 / 图标），
 * 每处各抄一遍 `goto + 等标题` 会在路由或标题文案变动时要改 8 个地方。
 */
async function openSkillPage(target) {
  await target.goto(`${BASE}/skills`, { waitUntil: 'domcontentloaded' })
  await target.locator('[data-testid="skill-list-title"]').waitFor({ state: 'visible', timeout: 15000 })
  await target.locator('[data-testid="skill-table"]').waitFor({ state: 'visible', timeout: 15000 })
}

/** 打开「天赋定义」独立页（与 {@link openSkillPage} 同一条理由）。 */
async function openTalentPage(target) {
  await target.goto(`${BASE}/talents`, { waitUntil: 'domcontentloaded' })
  await target.locator('[data-testid="talent-list-title"]').waitFor({ state: 'visible', timeout: 15000 })
  await target.locator('[data-testid="talent-table"]').waitFor({ state: 'visible', timeout: 15000 })
}

/**
 * 从战役列表点进「迷雾灯塔」那条战役的详情页（这条演示数据是 seeder 保证存在的）。
 *
 * ⚠️ **别用它做前置**：演示数据里**只有剧本**，一场战役都没有
 * （`DemoDataSeeder` 不建战役），而战役页只列「我参加的 / 我开的」战役。
 * 判据因此**自己在界面里新建战役**（见 `createCampaign`）。
 */
async function openDemoCampaignDetail() {
  await page.goto(`${BASE}/campaigns`, { waitUntil: 'domcontentloaded' })
  await page.waitForSelector('.el-table__row', { timeout: 15000 })
  const row = page.locator('.el-table__row').filter({ hasText: '迷雾灯塔' }).first()
  await row.waitFor({ state: 'visible', timeout: 15000 })
  await row.locator('button', { hasText: '详情' }).first().click()
  await page.waitForURL(/\/campaigns\/[^/]+$/, { timeout: 15000 })
  await page.waitForSelector('[data-testid="enter-campaign-characters"]', { timeout: 15000 })
  return new URL(page.url()).pathname.split('/')[2]
}

/**
 * 在界面里新建一个战役（剧本挑演示数据里那个已发布的「迷雾灯塔」——它已在 demo_shop 的书架上），
 * 停在它的**战役详情页**，返回它的 `campaignId`。
 */
async function createCampaign(campaignName) {
  await page.goto(`${BASE}/campaigns`, { waitUntil: 'domcontentloaded' })
  await page.waitForSelector('.el-card', { timeout: 15000 })
  await page.getByRole('button', { name: '新建战役' }).click()
  const dialog = page.locator('.el-dialog').filter({ hasText: '新建战役' }).first()
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  await dialog.getByPlaceholder('必填，≤ 200 字').fill(campaignName)
  await dialog.locator('.el-select').first().click()
  const option = page.locator('.el-select-dropdown__item').filter({ hasText: '迷雾灯塔' }).first()
  await option.waitFor({ state: 'visible', timeout: 15000 })
  await option.click()
  await dialog.locator('.el-select').first().press('Escape')
  await dialog.getByRole('button', { name: '创建' }).click()
  await waitForRowText(page, campaignName)
  const row = page.locator('.el-table__row').filter({ hasText: campaignName }).first()
  await row.locator('button', { hasText: '详情' }).first().click()
  await page.waitForURL(/\/campaigns\/[^/]+$/, { timeout: 15000 })
  await page.waitForSelector('[data-testid="enter-campaign-characters"]', { timeout: 15000 })
  return new URL(page.url()).pathname.split('/')[2]
}

/**
 * 打开某个页内 `el-select` 并选一项（`root` = page 或某个容器，`selectTestId` = 选择器的 data-testid）。
 * 打开后**只在那个 select 自己的下拉里**找（见 `pickDropdownItemByText` 的说明）。
 */
async function pickOptionByText(root, selectTestId, text) {
  await root.locator(`[data-testid="${selectTestId}"]`).click()
  await pickDropdownItemByText(root, text)
  await root.locator(`[data-testid="${selectTestId}"]`).press('Escape')
}

/**
 * 从 `el-select` 的下拉里按 option 的**文案**选一项。
 *
 * `dropdownLocator`（可选）：调用方已经绑定好的「这次点开的那个 select **自己的**下拉」，
 * 由 `openSelectOwnDropdown` 返回。批 20 P1 修法的入口——不传时仍按原来的「当前可见下拉」取，
 * 既有直接调用点（/ 11 / 19 里没传的）行为一字不变。
 *
 * 两个实测得来的写法（2026-10-14）：
 * 1. 不按 `value` 选：Element Plus 渲染出来的 `<li class="el-select-dropdown__item">`
 *    **不带 `value` 属性**（只有 id / class / role），`[value="..."]` 恒为空 → 必然超时；
 * 2. 按**卡名**做包含匹配即可：本轮新建的对象名里带 `Date.now()`，天然唯一，
 *    所以不必（也不该）把页面上的后缀文案抄进判据——抄了就会因为"
 *    店家页是「卡名（角色状态）」、战斗页是「卡名（角色类别）」"而假红。
 */
async function pickDropdownItemByText(pageRef, textPart, dropdownLocator) {
  const dropdown = dropdownLocator ?? pageRef.locator('.el-select-dropdown:visible').first()
  await dropdown.waitFor({ state: 'visible', timeout: 15000 })
  const option = dropdown.getByRole('option', { name: textPart }).first()
  await option.waitFor({ state: 'visible', timeout: 15000 }).catch(async () => {
    const all = await dropdown.getByRole('option').allInnerTexts()
    throw new Error(`下拉里没有「${textPart}」，实际选项：${JSON.stringify(all)}`)
  })
  // 选项已经**解析到元素**之后仍可能点不下去：Element Plus 的下拉在展开动画里会重排，
  // 实测出现过 `is-hovering` 状态下 click 一直等不到可点击（30s 超时）。先正常点，
  // 超时再用 `force`（元素确实存在且可见，这里只是绕开可点击性判定，不是放宽判据）。
  try {
    await option.click({ timeout: 5000 })
  } catch {
    await option.click({ force: true })
  }
}

/**
 * 读 `el-descriptions` 里某个标签同一行的值格。
 * 用在「回合号」上：`rounds/next` 之后要断言它**真的 +1**，不是"页面没崩"就算过。
 */
async function descriptionsValue(pageRef, label) {
  return pageRef.evaluate((labelText) => {
    const rows = Array.from(document.querySelectorAll('.el-descriptions__body tbody tr'))
    for (const tr of rows) {
      const cells = Array.from(tr.children)
      for (let i = 0; i < cells.length - 1; i += 1) {
        if ((cells[i].textContent ?? '').trim() === labelText) {
          return (cells[i + 1].textContent ?? '').trim()
        }
      }
    }
    return null
  }, label)
}

/** 打开「我的战役」里某条战役的「我的角色卡（本战役）」对话框。 */
async function openMyCardsDialog(pageRef, campaignName) {
  await pageRef.goto(`${BASE}/my-campaigns`, { waitUntil: 'domcontentloaded' })
  const row = pageRef.locator('.el-table__row').filter({ hasText: campaignName }).first()
  await row.waitFor({ state: 'visible', timeout: 15000 })
  await row.locator('[data-testid="my-cards-button"]').click()
  const dialog = pageRef.locator('.el-dialog').filter({ hasText: '我的角色卡（本战役）' }).first()
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  return dialog
}
/** 在对话框里放一张卡，等这一行出现。 */
async function addCardInDialog(pageRef, dialog, characterName) {
  const select = dialog.locator('[data-testid="my-cards-add-select"]')
  await select.click()
  await pickDropdownItemByText(pageRef, characterName)
  await select.press('Escape')
  await dialog.locator('[data-testid="my-cards-add-button"]').click()
  await waitForRowText(dialog, characterName)
}

/**
 * 一次直连接口的探针（令牌从 localStorage 取，与页面同源同代理）。
 *
 * `cache: 'no-store'`：GET 一律不走浏览器缓存。实测（2026-10-15，Chromium）本机后端给
 * `/api/**` 发的就是 `Cache-Control: no-cache, no-store, max-age=0, must-revalidate`，
 * 所以这行不是当前假红的成因，只是**别让探针的读值依赖缓存策略**这道保险；对
 * POST / PUT 无副作用，对其它判据是向后兼容的（它们要的都是"刚读到的服务端真值"）。
 */
async function rawApiProbe(pageRef, path, method, body) {
  return pageRef.evaluate(
    async (req) => {
      const token = localStorage.getItem('flyfish.token')
      const resp = await fetch(req.path, {
        method: req.method,
        cache: 'no-store',
        headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
        body: req.body === null ? undefined : JSON.stringify(req.body)
      })
      return { status: resp.status, body: await resp.json() }
    },
    { path, method, body: body ?? null }
  )
}

/**
 * （契约 §58）：动作**唯一入口**在战役层——`POST/GET /api/battles/{id}/actions` 已删除。
 *
 * 为了让既有探针继续表达「对**这一场**战斗发动作」，这里在探针层做一次改写：
 * 按 `battleId` 反查 `campaignId` → 打到 `/api/campaigns/{campaignId}/actions`，
 * 并在 POST body 里带上 `battleId`（战役里可能同时有多场进行中战斗，不能只认最新那场）。
 * 反查优先用当前 page（它通常能读战斗）；读不到时退回主 page（负控用例里当前 page 可能无权）。
 */
async function apiProbe(pageRef, path, method, body) {
  const match = /^\/api\/battles\/([^/]+)\/actions$/.exec(String(path))
  if (!match) {
    return rawApiProbe(pageRef, path, method, body)
  }
  const battleId = match[1]
  let detail = await rawApiProbe(pageRef, `/api/battles/${battleId}`, 'GET', null)
  if (detail.status !== 200 || !detail.body?.data?.campaignId) {
    detail = await rawApiProbe(page, `/api/battles/${battleId}`, 'GET', null)
  }
  const campaignId = detail.body?.data?.campaignId
  must(!!campaignId, `动作探针反查 campaignId 失败（battleId=${battleId}）：${detail.status}/${JSON.stringify(detail.body)}`)
  const finalBody = method === 'POST' ? { ...(body ?? {}), battleId } : null
  return rawApiProbe(pageRef, `/api/campaigns/${campaignId}/actions`, method, finalBody)
}

/**
 * （§57.7）：战斗台独立页已删，六个主持动作并入战役桌面「主持」区。
 * 本辅助进 `/campaigns/:id`（战役桌面）→ 打开「主持」页签 → 等主持面板出现。
 */
async function b52OpenHostPanel(campaignId) {
  await page.goto(`${BASE}/campaigns/${campaignId}`, { waitUntil: 'domcontentloaded' })
  await page.locator('[data-testid="campaign-workbench"]').waitFor({ state: 'visible', timeout: 20000 })
  await page.getByRole('tab', { name: '主持' }).click()
  await page.locator('[data-testid="board-host-panel"]').waitFor({ state: 'visible', timeout: 15000 })
}

// ---- 判据 1：两个新入口 + 两页可打开 ----
await check('批次11：战役详情有「战役角色卡」入口且角色卡页能打开，战役桌面主持区（board-host-*）可见且无异常', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  // 演示数据里只有剧本、没有战役（战役页只列「我开的 / 我参加的」），所以这一轮自己建一个
  e2eCampaignId = await createCampaign(CAMPAIGN_NAME)
  must(!!e2eCampaignId, `没从战役详情页 URL 拿到 campaignId：${page.url()}`)

  const entryChars = page.locator('[data-testid="enter-campaign-characters"]')
  must((await entryChars.innerText()).includes('战役角色卡'), '入口按钮文案应是「战役角色卡」')
  must(
    (await page.locator('[data-testid="enter-campaign-battles"]').count()) === 0,
    '战役详情不该再有「战斗」独立入口按钮（战斗台已删，§57.7 第 5 点）'
  )

  await entryChars.click()
  await page.waitForURL(/\/campaigns\/[^/]+\/characters$/, { timeout: 15000 })
  await page.waitForSelector('[data-testid="cc-page-title"]', { timeout: 15000 })
  must(
    (await page.locator('[data-testid="cc-page-title"]').innerText()).includes('战役角色卡'),
    '角色卡页应渲染出标题'
  )
  await page.screenshot({ path: path.join(OUT, '11-campaign-characters-page.png') })

  // 战役桌面 → 打开「主持」页签 → 主持区可见（§57.7 第 2 点）
  await b52OpenHostPanel(e2eCampaignId)
  must(
    await page.locator('[data-testid="board-host-create"]').isVisible(),
    '桌面主持区应有「建战斗」入口（board-host-create）'
  )

  const fresh = pageErrors.slice(before)
  must(fresh.length === 0, `两个新页抛了未捕获异常：${fresh.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '11-campaign-host-panel.png') })
})

/**
 * 给「建卡」弹窗补上**此后起必填**的种族与性别两项（契约 §63.4）。
 *
 * 为什么要抽成辅助：冒烟里有 4 处走界面建卡（`createAndEnableNpc` / 数值建卡 /
 * `b47CreateNpcViaUi` / 玩家建卡），此后**每一处都必须先选这两项**，
 * 否则点「创建」会被表单校验拦下、弹窗不关，红的是"没建出来"而不是被测口径。
 *
 * 种族优先用**演示种族「人类」**（`DemoDataSeeder` §27.5 按名幂等，名字稳定）；
 * 取不到时退回下拉里的**第一个**可选项——本辅助的职责是"让表单能提交"，
 * 不承担"验证某个特定种族"的判据（那由批次 20 / 21 的专条覆盖）。
 *
 * `data-testid`：`npc-race-select` / `npc-gender-select`（店家侧）、
 * `my-card-race-select` / `my-card-gender-select`（玩家侧）。
 */
async function fillNpcRequiredPickers(pageRef, dialog, label) {
  const raceSelect = dialog.locator('[data-testid="npc-race-select"]')
  if (await raceSelect.isVisible().catch(() => false)) {
    // ⚠️ 必须选一个**种族值全空**的种族（`DemoDataSeeder` 的「人类 / 精灵 / 矮人」就是，它刻意不写
    // `T_RACE_ATTR`）。理由：批次 17 / 21 / 47 等数值判据按「Σ(属性 − 种族值) = 10」算点数，
    // 选到别的、带种族值的种族会让它们全部报「自由分配点必须正好 10 点」。
    // 也不能直接取「下拉里的第一个」：跑过多轮之后下拉里堆满各轮自建的种族，顺序不可控。
    await pickFirstOrNamedOption(pageRef, raceSelect, await zeroAttrRaceName(pageRef), label)
  } else {
    // 列表接口失败时表单会降级成手填 ID 输入框（口径）——那就填一个已知可用的 ID
    const raceIdInput = dialog.locator('[data-testid="npc-race-id"] input')
    if (await raceIdInput.isVisible().catch(() => false)) {
      await typeInto(raceIdInput, await demoRaceIdOrDefault(pageRef))
    }
  }
  const genderSelect = dialog.locator('[data-testid="npc-gender-select"]')
  if (await genderSelect.isVisible().catch(() => false)) {
    await pickFirstOrNamedOption(pageRef, genderSelect, '男', label)
  }
}

/**
 * 挑一个**种族值全空**的种族名，供建卡表单选种族用。
 *
 * 为什么不写死「人类」：判据不该依赖演示数据的具体名字（演示库关了就没有）。但**也不能随便挑**：
 * 建卡表单的属性区会把种族值当**下限**，带种族值的种族会让「合计分配 = 10」的判据全体失真
 * （就是这么红的：随机选到一个带种族值的种族 → 已分配 7 点）。
 * 所以按「先找演示种族、再找任意一个五项都为 null/0 的」两级回落。
 */
async function zeroAttrRaceName(pageRef) {
  const attrsProbe = await apiProbe(pageRef, '/api/race-attrs', 'GET')
  const rows = attrsProbe.body?.data ?? []
  const zero = (v) => v === null || v === undefined || v === 0
  const blank = rows.find(
    (r) => zero(r.strength) && zero(r.constitution) && zero(r.spirit) && zero(r.agility) && zero(r.charm)
  )
  const demoNamed = blank && ['人类', '精灵', '矮人'].includes(blank.raceName)
  const chosen = demoNamed ? blank.raceName : blank?.raceName
  must(!!chosen, '找不到任何一个「种族值全空」的种族：建卡的「合计分配 10 点」判据无法成立')
  return chosen
}

/**
 * 在下拉里优先选 `preferredText`（传 `null` = 就选第一个），读的是**被点的这个 select 自己的**下拉。
 *
 * ⚠️ 第一个参数必须是 **Page 对象**（`page` / `playerPage` 之类），不能是 `Locator`：
 * `openSelectOwnDropdown` 里用了 `target.waitForFunction(...)`，那是 Page/Frame 上的 API，
 * 传 Locator 会静默走到超时（本项目踩过：于是「新建 NPC」弹窗一直关不掉）。
 * Element Plus 的下拉是 teleport 到 `body` 的，用 Page 作用域找它才是对的。
 */
async function pickFirstOrNamedOption(target, selectLocator, preferredText, label) {
  const ownDropdown = await openSelectOwnDropdown(target, selectLocator)
  await ownDropdown.waitFor({ state: 'visible', timeout: 15000 })
  const options = ownDropdown.getByRole('option')
  const texts = (await options.allInnerTexts()).map((t) => t.trim()).filter((t) => t !== '')
  must(texts.length > 0, `${label ?? '下拉'} 里一个可选项都没有（先确认定义接口有数据）`)
  const chosen = preferredText && texts.includes(preferredText) ? preferredText : texts[0]
  /**
   * ⚠️ 必须按**文本完全相等**点，不能用 `getByRole('option', { name })`：
   * Playwright 的 `name` 默认是**子串**匹配（`exact: false`）。此后出现过真实事故：
   * 想选 `冒烟种族-<RUN>`，却命中了 `批次39冒烟种族-<RUN>`（前者是后者的子串），
   * 那个种族的种族值合计 3 → 建卡时「已分配 7 点 · 必须正好 10 点」直接报错。
   */
  const count = await options.count()
  for (let i = 0; i < count; i++) {
    if ((await options.nth(i).innerText()).trim() === chosen) {
      try {
        await options.nth(i).click({ timeout: 5000 })
      } catch {
        await options.nth(i).click({ force: true })
      }
      await selectLocator.press('Escape')
      return
    }
  }
  throw new Error(`下拉里没有与「${chosen}」**完全相等**的选项，实际：${JSON.stringify(texts.slice(0, 20))}`)
}

/**
 * 演示种族「人类」的 `raceId`（必填项要它）；取不到时退回列表第一个。
 *
 * 每次调用都读一次接口而不是缓存：只有少数几处用它，读一次比维护缓存简单，
 * 也不会出现"缓存了上一轮的 id、库被 -Reset 后失效"这种脏读。
 *
 * ⚠️ 刻意**不用模块级 `let` 缓存**：本文件是顶层 `await` 顺序执行的，第一个 `await check()`
 * 在本行之前的代码处就跑起来了，而 `let` 在那时还在 TDZ，一读就 `ReferenceError`。
 * 真需要缓存时用 `var`（提升后是 `undefined`，不会进 TDZ），不要用 `let` / `const`。
 */
async function demoRaceIdOrDefault(pageRef) {
  const racesProbe = await apiProbe(pageRef, '/api/races', 'GET')
  const races = racesProbe.body?.data ?? []
  const demo = races.find((r) => r.raceName === '人类')
  const picked = demo ?? races[0]
  must(!!picked, `种族列表为空：演示库应至少有「人类 / 精灵 / 矮人」三条（§27.5）`)
  return picked.raceId
}

/**
 * **接口层建卡**要补的两个必填项（契约 §63.4）。
 *
 * 冒烟里有一批判据是「绕过界面、直接打 `POST /api/{npc-}characters`」的（为了跳过 UI 开销）。
 * 契约把那两个字段改成必填之后，这些请求必须带上它们，否则会变成「因为缺字段而 40000」——
 * 而它们原本要证明的往往是**别的事**（数值校验、能力授予、战斗……）。
 *
 * 返回 `{ raceId, gender }`，调用处 spread 进请求体即可。
 * `gender` 固定 `M`：这批判据没有一条关心性别，取值只要求"合法"。
 */
async function cardRequiredFields(pageRef) {
  return { raceId: await demoRaceIdOrDefault(pageRef), gender: 'M' }
}


/** 玩家的「我的角色」建卡弹窗：同样补种族与性别两项（契约 §63.4 对玩家卡同规则）。 */
async function fillPlayerCardRequiredPickers(target, dialog, label) {
  const raceSelect = dialog.locator('[data-testid="my-card-race-select"]')
  if (await raceSelect.isVisible().catch(() => false)) {
    await pickFirstOrNamedOption(target, raceSelect, '人类', label)
  } else {
    const raceIdInput = dialog.locator('[data-testid="my-card-race-id"] input')
    if (await raceIdInput.isVisible().catch(() => false)) {
      await typeInto(raceIdInput, await demoRaceIdOrDefault(target))
    }
  }
  const genderSelect = dialog.locator('[data-testid="my-card-gender-select"]')
  if (await genderSelect.isVisible().catch(() => false)) {
    await pickFirstOrNamedOption(target, genderSelect, '男', label)
  }
}

/**
 * 在界面里建一张 NPC 卡并**启用**（新建出来是「草稿」，草稿卡加进战役会被拒 `40902`）。
 * `characterId` 从详情页 URL 取——走界面，不直插库。
 *
 * （契约 §63.4）：建卡时**种族与性别已是必填**（缺失 / 空白 → `400/40000`），
 * 所以这里必须先选这两项，否则点「创建」会被表单拦下、弹窗不关（判据会红在"没建出来"）。
 * 选什么不重要——本判据要证明的是"界面能建出 NPC 并启用"，不是"种族选对了"。
 */
async function createAndEnableNpc(npcName) {
  await page.goto(`${BASE}/npc-characters`, { waitUntil: 'domcontentloaded' })
  await page.getByRole('button', { name: '新建 NPC' }).click()
  const npcDialog = page.locator('.el-dialog').filter({ hasText: '新建 NPC 角色卡' }).first()
  await npcDialog.waitFor({ state: 'visible', timeout: 15000 })
  await npcDialog.getByPlaceholder('角色名（必填）').fill(npcName)
  await fillNpcRequiredPickers(page, npcDialog, npcName)
  await npcDialog.getByRole('button', { name: '创建' }).click()
  const npcRow = page.locator('.el-table__row').filter({ hasText: npcName }).first()
  await npcRow.waitFor({ state: 'visible', timeout: 15000 })
  await npcRow.locator('button', { hasText: npcName }).first().click()
  await page.waitForURL(/\/npc-characters\/[^/]+$/, { timeout: 15000 })
  const characterId = new URL(page.url()).pathname.split('/')[2]
  must(!!characterId, `没从详情页 URL 拿到 characterId：${page.url()}`)
  await page.getByRole('button', { name: '启用' }).click()
  await page.getByRole('button', { name: '停用' }).waitFor({ state: 'visible', timeout: 15000 })
  return characterId
}

/**
 * 在战役角色卡页把一张卡放进来（下拉里按卡名选；卡名带时间戳，本轮唯一）。
 *
 * **断言按 `characterId` 做——不按卡名、也不按列表长度**（2026-10-15 返工点）：
 *
 * 1. **不按长度**：点击「放进这个战役」只是发出一次 POST；紧跟其后的 GET 会**跑在 POST 前面**
 *    （实测：POST 与 GET 各约 10ms，GET 稳定读到写入之前的列表），于是"长度 +1"是个看时序的断言；
 * 2. **不按卡名等行**：同一轮里可能有多张同名卡，旧行本来就在列表里，`waitFor` 会立刻通过，
 *    证明不了"这次点击真的把它加进去了"；
 * 3. 于是：先记下调用前该战役的 `characterId` 集合 → 点击 → **轮询**接口（`apiProbe` 已禁用缓存）
 *    直到这个 `characterId` **由无到有**；超时才红，并把两侧的 id 列表打出来。
 */
async function placeCampaignCharacter(campaignId, characterId, characterName) {
  must(!!characterId, `placeCampaignCharacter 需要 characterId（卡名不是标识：同名卡分不清是哪一张）`)
  const listPath = `/api/campaigns/${campaignId}/characters`
  /** 读该战役当前的 `characterId` 集合（`apiProbe` 带 `cache: 'no-store'`，读的是服务端真值）。 */
  const placedIds = async () =>
    ((await apiProbe(page, listPath, 'GET')).body.data ?? []).map((r) => r.characterId)

  await page.goto(`${BASE}/campaigns/${campaignId}/characters`, { waitUntil: 'domcontentloaded' })
  const ccSelect = page.locator('[data-testid="cc-add-select"]')
  await ccSelect.waitFor({ state: 'visible', timeout: 15000 })

  const beforeIds = await placedIds()
  must(
    !beforeIds.includes(characterId),
    `这张卡（${characterId}）在点击之前就已经在战役 ${campaignId} 里了，那样验不到"放进去"这一步：` +
      `${JSON.stringify(beforeIds)}`
  )

  await ccSelect.click()
  await pickDropdownItemByText(page, characterName)
  await ccSelect.press('Escape')
  await page.locator('[data-testid="cc-add-button"]').click()

  // 点击之后落库 + 刷新都在**点击之后**发生，所以这里轮询到它真的出现为止（不是"点完立刻读一次"）。
  const deadline = Date.now() + 15000
  let afterIds = beforeIds
  for (;;) {
    afterIds = await placedIds()
    if (afterIds.includes(characterId)) break
    if (Date.now() > deadline) {
      throw new Error(
        `放卡没有落到战役 ${campaignId}（characterId=${characterId}，卡名=${characterName}，URL=${page.url()}；` +
          `放之前 ${JSON.stringify(beforeIds)}，放之后 ${JSON.stringify(afterIds)}）`
      )
    }
    await page.waitForTimeout(200)
  }

  // 接口已经确认落库；界面上这一行也必须真的渲染出来（界面侧的覆盖照旧保留，不放宽）。
  const row = page.locator('.el-table__row').filter({ hasText: characterName }).first()
  await row.waitFor({ state: 'visible', timeout: 15000 })
  return row
}

// ---- 判据 2：战役角色卡（店家侧）放卡 / 停用 / 启用 / 重复加 ----
await check('批次11：店家建 NPC 卡并放卡，停用→启用可来回，玩家的卡不给启停按钮', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  // ① 界面建一张 NPC 卡并启用，然后放进判据 1 建好的那个战役
  e2eNpcCharacterId = await createAndEnableNpc(NPC_NAME)
  const ccRow = await placeCampaignCharacter(e2eCampaignId, e2eNpcCharacterId, NPC_NAME)
  must(
    (await ccRow.locator('[data-testid="cc-status"]').first().innerText()).trim() === '在用',
    'NPC 卡进战役后状态应是「在用」（字典 CAMPAIGN_CHARACTER_STATUS.ACTIVE）'
  )

  // ③ 停用 → 「已停用」
  await ccRow.locator('[data-testid="cc-deactivate"]').click()
  await page.locator('.el-message-box').getByRole('button', { name: '确定' }).click()
  await page
    .locator('.el-table__row')
    .filter({ hasText: NPC_NAME })
    .first()
    .locator('[data-testid="cc-status"]')
    .filter({ hasText: '已停用' })
    .waitFor({ state: 'visible', timeout: 15000 })

  // ④ 再启用 → 回到「在用」
  await page.locator('.el-table__row').filter({ hasText: NPC_NAME }).first().locator('[data-testid="cc-activate"]').click()
  await page.locator('.el-message-box').getByRole('button', { name: '确定' }).click()
  await page
    .locator('.el-table__row')
    .filter({ hasText: NPC_NAME })
    .first()
    .locator('[data-testid="cc-status"]')
    .filter({ hasText: '在用' })
    .waitFor({ state: 'visible', timeout: 15000 })

  // ⑤ 重复加同一张卡：界面上它已从下拉里消失（不给自己必然失败的选项），
  //    真实路径由**接口**重复加验证 → 必须回 40920（后端 §18.3 R5），且 HTTP 是 409
  const ccSelectAgain = page.locator('[data-testid="cc-add-select"]')
  await ccSelectAgain.click()
  await page.waitForTimeout(400)
  const stillListed = await page
    .locator('.el-select-dropdown:visible')
    .first()
    .getByRole('option', { name: NPC_NAME })
    .count()
  must(stillListed === 0, '已在该战役的卡不该再出现在放卡下拉里（免得摆一个必然被拒的选项）')
  await ccSelectAgain.press('Escape')

  // 因为下拉已经把它排除了，界面上**点不出**这条重复加；所以这里用真实端点再打一次，
  // 断言后端确实回 40920（`§18.5`），并断言前端把这个码翻译成了可读中文
  // （`CampaignCharactersView.hintOf(40920)` 的文案在那里，页面按 code 分支渲染）。
  const dup = await apiProbe(page, `/api/campaigns/${e2eCampaignId}/characters`, 'POST', {
    characterId: e2eNpcCharacterId
  })
  must(dup.body.code === 40920, `重复加同一张卡应回 40920，实际 ${dup.body.code}：${dup.body.message}`)
  must(dup.status === 409, `重复加应回 HTTP 409，实际 ${dup.status}`)

  const fresh = pageErrors.slice(before)
  must(fresh.length === 0, `角色卡页抛了未捕获异常：${fresh.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '12-campaign-characters.png') })
})

// ---- 判据 3：战斗生命周期（含「没有地图」的负判据） ----
await check('批次11：无地图时建战斗禁用 → 建图 → 建战斗 → 加参战者 → 先手 → 移动 → 下一回合 → 结束', async () => {
  await ensureShopSession()
  const before = pageErrors.length
  const battleCampaignId = e2eCampaignId
  must(!!battleCampaignId, '判据 1 应该已经建好一个战役（campaignId 为空说明上一条没跑到）')

  // ① 拉 demo_player 进团（判据 4 的「带卡进团」要用到这个成员身份），
  //    并给这个战役放一张「在用」的 NPC 卡（判据 2 那张卡放的是判据 1 的战役，不是这个）
  // （§54.10）：拉人弹窗在**管理页**（`/campaigns/{id}/manage`），`/campaigns/{id}` 已是战役桌面
  await page.goto(`${BASE}/campaigns/${battleCampaignId}/manage`, { waitUntil: 'domcontentloaded' })
  await page.waitForSelector('[data-testid="enter-campaign-characters"]', { timeout: 15000 })
  await page.getByRole('button', { name: '拉人进战役' }).click()
  const addDialog = page.locator('.el-dialog').filter({ hasText: '拉人进战役' }).first()
  await addDialog.waitFor({ state: 'visible', timeout: 15000 })
  // 这是 `el-select`：placeholder 是 DOM 文案（`<span class="el-select__placeholder">`）而**不是**
  // `input[placeholder]`，所以 `getByPlaceholder()` 一个也匹配不到（实测）；直接打它的搜索输入框。
  await addDialog.locator('input.el-select__input').fill(PLAYER_USER)
  // ⚠️ 选项文本实测是 `${昵称} · ${登录名}${用户ID}`——**登录名与 userId 直接相连、没有分隔符**
  // （`textContent` 实测：`演示玩家 · demo_player0eb281dc24b541878c5cb44a2d3afc19`）。
  // 三个陷阱叠在一起：
  //   ① `hasText: 'demo_player'` 会连 `demo_player2` 一起命中（登录名是前缀扩展）；
  //   ② 列表按 `created_at DESC` 排 → `.first()` 正好点到 `demo_player2`；
  //   ③ `$` / `(\s|$)` 锚定都不行（后面还粘着 userId，实测命中 0 个）。
  // 所以锚「`· demo_player` + **恰好 32 位十六进制 userId** + 结尾」：
  // `demo_player2` 那项在 `demo_player` 之后还剩 33 个字符（`2` + 32 hex），过不了 `{32}$`。
  const playerOption = page
    .locator('.el-select-dropdown__item')
    .filter({ hasText: new RegExp(`·\\s*${PLAYER_USER}[0-9a-f]{32}$`) })
    .first()
  await playerOption.waitFor({ state: 'visible', timeout: 15000 })
  await playerOption.click()
  await addDialog.getByRole('button', { name: '拉入' }).click()
  await waitForRowText(page, PLAYER_USER)
  // 判据 2 已经往这个战役里放过一张 `NPC_NAME`，这里换一张**别的名字**的卡：
  // 同名卡会让"按卡名找行"分不清是哪一张（判据会读到别人那一行）。
  const battleCampaignNpcId = await createAndEnableNpc(NPC_NAME_3)
  const battleCardRow = await placeCampaignCharacter(battleCampaignId, battleCampaignNpcId, NPC_NAME_3)
  must(
    (await battleCardRow.locator('[data-testid="cc-status"]').first().innerText()).trim() === '在用',
    '参战用的 NPC 卡在这个战役里必须是「在用」（否则加参战者会被拒 40400）'
  )
  const placedCheck = await apiProbe(page, `/api/campaigns/${battleCampaignId}/characters`, 'GET')
  must(
    (placedCheck.body.data ?? []).some((r) => r.characterId === battleCampaignNpcId && r.status === 'ACTIVE'),
    `放卡没有落到这个战役里：实际 ${JSON.stringify(
      (placedCheck.body.data ?? []).map((r) => `${r.characterName}/${r.characterId}/${r.status}`)
    )}`
  )

  /**
   * ② 「没有地图」这条负判据要用一个**全新的剧本**。
   *
   * 为什么不能直接用演示剧本：**一个章节只能有一张图**（`uq_t_map_chapter` → 重复建 `40904`），
   * 而演示剧本的章节是固定的、演示库会累积——第一轮以后那一章就永远有图了，"没有地图"这条
   * 负判据再也跑不到（实测：第二轮开始就在这一步假红）。所以这一轮**自己造一个剧本**：
   * 建剧本 → 建章节 → 发布章节 → 发布剧本 → 上架 → 建战役，全部走真实端点（界面用的就是这些端点）。
   * 新建的章节天然没有地图，于是「禁用 + 说明文案」这一段每轮都是真的在验。
   *
   * （契约 §34.2）：`POST /api/scenarios/{id}/publish` **要求该剧本下所有章节都已发布**
   * （否则 `40930`），所以这里必须先 `POST /api/chapters/{id}/publish` 再发布剧本。
   */
  const freshScenario = await apiProbe(page, '/api/scenarios', 'POST', {
    scenarioName: FRESH_SCENARIO_NAME,
    scenarioSummary: '批次 11 冒烟自动创建：用来验证「剧本下还没有地图」这条负判据'
  })
  must(freshScenario.body.code === 0, `建剧本失败：${JSON.stringify(freshScenario.body)}`)
  const freshScenarioId = freshScenario.body.data.scenarioId
  const freshChapter = await apiProbe(page, `/api/scenarios/${freshScenarioId}/chapters`, 'POST', {
    chapterNo: 1,
    chapterName: FRESH_CHAPTER_NAME,
    chapterContent: '批次 11 冒烟自动创建'
  })
  must(freshChapter.body.code === 0, `建章节失败：${JSON.stringify(freshChapter.body)}`)
  const freshChapterId = freshChapter.body.data.chapterId
  const freshChapterPublished = await apiProbe(page, `/api/chapters/${freshChapterId}/publish`, 'POST')
  must(
    freshChapterPublished.status === 200 && freshChapterPublished.body?.code === 0,
    `发布章节失败（§34.2：剧本发布要求章节先发布）：${freshChapterPublished.status}/${JSON.stringify(
      freshChapterPublished.body
    )}`
  )
  const freshScenarioPublished = await apiProbe(page, `/api/scenarios/${freshScenarioId}/publish`, 'POST')
  must(
    freshScenarioPublished.status === 200 && freshScenarioPublished.body?.code === 0,
    `发布剧本失败（章节已全部发布后仍被拒）：${freshScenarioPublished.status}/${JSON.stringify(
      freshScenarioPublished.body
    )}`
  )
  const shelves = await apiProbe(page, '/api/bookshelves/mine', 'GET')
  must(shelves.body.code === 0 && (shelves.body.data ?? []).length > 0, '店家应该至少有一个书架')
  const shelve = await apiProbe(page, `/api/bookshelves/${shelves.body.data[0].bookshelfId}/scenarios`, 'POST', {
    scenarioId: freshScenarioId
  })
  must(shelve.body.code === 0, `上架剧本失败：${JSON.stringify(shelve.body)}`)
  const noMapCampaign = await apiProbe(page, '/api/campaigns', 'POST', {
    campaignName: NO_MAP_CAMPAIGN_NAME,
    scenarioId: freshScenarioId
  })
  must(noMapCampaign.body.code === 0, `建战役失败：${JSON.stringify(noMapCampaign.body)}`)
  const noMapCampaignId = noMapCampaign.body.data.campaignId

  // ③ 进那个「剧本下还没有地图」的战役桌面主持区 → 「建战斗」必须禁用，并写明原因
  await b52OpenHostPanel(noMapCampaignId)
  const btCreate = page.locator('[data-testid="board-host-create"]')
  await btCreate.waitFor({ state: 'visible', timeout: 15000 })
  await page.waitForSelector('[data-testid="board-host-create-reason"]', { timeout: 15000 })
  must(await btCreate.isDisabled(), '没有地图时「建战斗」必须是禁用状态')
  // 地图列表是异步读回来的：先等 loading 文案过去，再断言"没有地图"这句原因（否则会读到 loading 态）
  await page.waitForFunction(
    () => {
      const el = document.querySelector('[data-testid="board-host-create-reason"]')
      const text = el?.textContent ?? ''
      return text.includes('还没有地图') || text.includes('都已经被别的战斗用了')
    },
    null,
    { timeout: 15000 }
  )
  const reason = (await page.locator('[data-testid="board-host-create-reason"]').innerText()).trim()
  must(reason.includes('还没有地图'), `没有地图时要说清原因，实际提示：${reason}`)
  must(
    await page.locator('[data-testid="board-host-skill-damage"]').isDisabled(),
    '「技能伤害（待技能模块）」按钮必须是禁用的（技能模块未建）'
  )
  await page.screenshot({ path: path.join(OUT, '13-battles-no-map.png') })

  // ④ 去地图页给这个新剧本的章节建一张图（一个章节只能有一张，但这一章是本轮新建的，必然为空）
  await page.goto(`${BASE}/maps`, { waitUntil: 'domcontentloaded' })
  await page.getByRole('button', { name: '建图' }).click()
  const mapDialog = page.locator('.el-dialog').filter({ hasText: '建图' }).first()
  await mapDialog.waitFor({ state: 'visible', timeout: 15000 })
  await mapDialog.locator('.el-select').first().click()
  const chapterOption = page.locator('.el-select-dropdown__item').filter({ hasText: FRESH_CHAPTER_NAME }).first()
  await chapterOption.waitFor({ state: 'visible', timeout: 15000 })
  await chapterOption.click()
  await mapDialog.locator('.el-select').first().press('Escape')
  // ⚠️ **不能写 `.locator('input').first()`**：`el-select` 的 DOM 里也有一个 `input`，
  //   `.first()` 会选到「章节」那个下拉的输入框，地图名就永远填不上（实测：提交时报「地图名必填」）。
  await mapDialog.getByPlaceholder('地图名').fill(MAP_NAME)
  await mapDialog.getByRole('button', { name: /建图（生成/ }).click()
  await page.waitForURL(/\/maps\/[^/]+$/, { timeout: 15000 }).catch(async () => {
    const alerts = (await page.locator('.el-message, .el-alert').allInnerTexts()).join(' | ')
    throw new Error(`建图后没有跳到地图详情页：${page.url()}；页面提示：${alerts}`)
  })

  // ⑤ 回主持区：地图下拉不再为空 → 建战斗
  await b52OpenHostPanel(noMapCampaignId)
  await btCreate.waitFor({ state: 'visible', timeout: 15000 })
  await page.waitForFunction(
    () => {
      const btn = document.querySelector('[data-testid="board-host-create"]')
      return btn !== null && !btn.hasAttribute('disabled')
    },
    null,
    { timeout: 15000 }
  )
  await page.locator('[data-testid="board-host-map-select"]').click()
  await pickDropdownItemByText(page, MAP_NAME)
  await page.locator('[data-testid="board-host-map-select"]').press('Escape')
  await btCreate.click()

  // ⑤ 加参战者。参战者只接受**本战役里「在用」**的卡（否则 40400）。
  //    用刚建的那张 NPC 卡（**它有自己的名字**：判据 3 前面那张 `NPC_NAME_3` 是另一张卡，
  //    若同名，这里的下拉与参战者行都会分不清是哪一张）。
  //    它的位置由第 ⑦ 步在 MOVE 之前设置（位置是模块）。
  const battleCardCharacterId = await createAndEnableNpc(NPC_NAME_4)
  await placeCampaignCharacter(noMapCampaignId, battleCardCharacterId, NPC_NAME_4)
  await b52OpenHostPanel(noMapCampaignId)
  await page.locator('[data-testid="board-host-table"] .el-table__row').first().waitFor({ state: 'visible', timeout: 15000 })
  await page.locator('[data-testid="board-host-table"] .el-table__row').first().locator('button').first().click()
  const participantSelect = page.locator('[data-testid="board-host-participant-select"]')
  await participantSelect.waitFor({ state: 'visible', timeout: 15000 })
  await participantSelect.click()
  await pickDropdownItemByText(page, NPC_NAME_4)
  await participantSelect.press('Escape')
  await page.locator('[data-testid="board-host-add-participant"]').click()
  await waitForRowText(page.locator('[data-testid="board-host-participants"]'), NPC_NAME_4).catch(async () => {
    const flash = (await page.locator('.el-message').allInnerTexts()).join(' | ')
    const cards = await apiProbe(page, `/api/campaigns/${noMapCampaignId}/characters`, 'GET')
    throw new Error(
      `参战者没加上：页面提示=${flash}；本战役角色卡=${JSON.stringify(
        (cards.body.data ?? []).map((r) => `${r.characterName}/${r.status}`)
      )}`
    )
  })

  // ⑥ 结算先手：断言拿到 1..n 的序号（结算前是「—」，不是 0）
  await page.locator('[data-testid="board-host-initiative"]').click()
  await page.waitForFunction(
    () => {
      const cells = Array.from(document.querySelectorAll('[data-testid="board-host-initiative-cell"]'))
      return cells.length > 0 && cells.every((c) => /^\d+$/.test((c.textContent ?? '').trim()))
    },
    null,
    { timeout: 15000 }
  )
  const orders = await page.locator('[data-testid="board-host-initiative-cell"]').allInnerTexts()
  const numbers = orders.map((t) => Number(t.trim())).sort((a, b) => a - b)
  must(
    numbers.length >= 1 && numbers[0] === 1 && numbers.every((n, i) => n === i + 1),
    `先手序号应是 1..n 的连续整数，实际：${orders.join(',')}`
  )

  // ⑦ 移动：选行动者 + 填目标格 → 断言出现行动结果
  //
  // 前置：**行动者必须先在这张图上有「在图中」的位置记录**，否则 `MOVE` 直接 `40000`
  // （实测文案：「行动者在这张战斗地图上没有「在图中」的位置记录，无法结算移动」）。
  // 位置是**模块**（§12.4 / §15），本批不重做它的界面——所以这里用它的真实端点把角色
  // 放到左上角，再用**战斗页的界面**发这次移动（判据要验的是后者）。
  const battleListForMap = await apiProbe(page, `/api/campaigns/${noMapCampaignId}/battles`, 'GET')
  must(
    (battleListForMap.body.data ?? []).length > 0,
    `建战斗后列表里应有这场战斗：${JSON.stringify(battleListForMap.body)}`
  )
  const battleMapId = battleListForMap.body.data[0].mapId
  const placePosition = await apiProbe(page, `/api/characters/${battleCardCharacterId}/position`, 'PUT', {
    mapId: battleMapId,
    rowNo: 0,
    colNo: 0
  })
  must(
    placePosition.body.code === 0,
    `给行动者放位置失败（MOVE 的前置）：${JSON.stringify(placePosition.body)}`
  )
  const actorSelect = page.locator('[data-testid="board-host-actor-select"]')
  await actorSelect.click()
  await pickDropdownItemByText(page, NPC_NAME_4)
  await actorSelect.press('Escape')
  // （§59）：移动体力按**路径逐格累加**，旧夹具从 (0,0) 走到 (1,2) 要 3 点、
  // 超过这张 NPC 卡的体力（1~2 点）→ 40915。这里改成**相邻一格**，判据仍验「战斗页移动产出行动结果」。
  await typeInto(page.locator('[data-testid="board-host-to-row"] input'), 0)
  await typeInto(page.locator('[data-testid="board-host-to-col"] input'), 1)
  await page.locator('[data-testid="board-host-move-button"]').click()
  const resultPanel = page.locator('[data-testid="board-host-action-result"]')
  await resultPanel
    .locator('.el-descriptions__body')
    .waitFor({ state: 'visible', timeout: 15000 })
    .catch(async () => {
      const flash = (await page.locator('.el-message').allInnerTexts()).join(' | ')
      throw new Error(`移动没有产出行动结果；页面提示=${flash}`)
    })
  const resultText = await resultPanel.innerText()
  must(resultText.includes('移动'), `行动结果里应显示行动类型「移动」（字典 BATTLE_ACTION_TYPE.MOVE），实际：${resultText}`)
  must(resultText.includes('行动ID'), '行动结果里应有行动ID')

  // ⑧ 下一回合：回合号 +1
  const roundBefore = Number(await descriptionsValue(page, '回合号'))
  must(Number.isInteger(roundBefore), `读不到移动前的回合号，实际：${String(roundBefore)}`)
  await page.locator('[data-testid="board-host-next-round"]').click()
  await page.waitForFunction(
    (before2) => {
      const rows = Array.from(document.querySelectorAll('.el-descriptions__body tbody tr'))
      for (const tr of rows) {
        const cells = Array.from(tr.children)
        for (let i = 0; i < cells.length - 1; i += 1) {
          if ((cells[i].textContent ?? '').trim() === '回合号') {
            return Number((cells[i + 1].textContent ?? '').trim()) === before2 + 1
          }
        }
      }
      return false
    },
    roundBefore,
    { timeout: 15000 }
  )

  // ⑨ 结束战斗：二次确认 → 状态变「已结束」，写操作全部禁用
  await page.locator('[data-testid="board-host-finish"]').click()
  await page.locator('.el-message-box').getByRole('button', { name: '确定' }).click()
  await page
    .locator('[data-testid="board-host-detail"]')
    .locator('.el-tag')
    .filter({ hasText: '已结束' })
    .first()
    .waitFor({ state: 'visible', timeout: 15000 })
  must(await page.locator('[data-testid="board-host-move-button"]').isDisabled(), '战斗结束后「移动」必须禁用')
  must(await page.locator('[data-testid="board-host-next-round"]').isDisabled(), '战斗结束后「下一回合」必须禁用')
  must(await page.locator('[data-testid="board-host-finish"]').isDisabled(), '战斗结束后「结束战斗」必须禁用')

  const fresh = pageErrors.slice(before)
  must(fresh.length === 0, `战斗页抛了未捕获异常：${fresh.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '13-battles-lifecycle.png') })
})

// ---- 判据 4：玩家带卡进团（新开 browser context，照「权限分离」那条的写法） ----
await check('批次11：玩家带自己的玩家卡进团，第二张降级为已停用，启用被拒 40921', async () => {
  await ensureShopSession()
  const playerContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const playerPage = await playerContext.newPage()
  const playerErrors = []
  playerPage.on('pageerror', (e) => playerErrors.push(e.message))
  try {
    await playerPage.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
    const inputs = playerPage.locator('input')
    await inputs.nth(0).fill(PLAYER_USER)
    await inputs.nth(1).fill(PLAYER_USER_PASSWORD)
    await playerPage.getByRole('button', { name: '登录' }).click()
    await playerPage.waitForURL((u) => !u.pathname.startsWith('/login'), { timeout: 15000 })
    await playerPage.waitForSelector('.el-menu', { timeout: 15000 })

    // ① 这一轮**自己建两张**已启用的玩家卡（演示库会累积：不建新的，`activeCards` 里可能是
    //    上一轮留下的卡，那样"第二张降级"这条判据就不成立——它依赖"先有在用、再加第二张"）
    const created = []
    for (const name of [PLAYER_CARD_NAME, PLAYER_CARD2_NAME]) {
      const made = await apiProbe(playerPage, '/api/characters', 'POST', {
        characterName: name,
        ...(await cardRequiredFields(playerPage))
      })
      must(made.body.code === 0, `建玩家卡失败：${JSON.stringify(made.body)}`)
      const enabled = await apiProbe(playerPage, `/api/characters/${made.body.data.characterId}/enable`, 'POST')
      must(enabled.body.code === 0, `启用玩家卡失败：${JSON.stringify(enabled.body)}`)
      created.push({ characterId: made.body.data.characterId, characterName: name })
    }

    // ② 「我的战役」→ 带卡进团
    const dialog = await openMyCardsDialog(playerPage, CAMPAIGN_NAME)

    // 先把这个战役里**已有的**我的卡全部停用（重跑时上一轮会留下在用卡，否则第一张就不是「在用」）
    const existingMine = await apiProbe(playerPage, `/api/campaigns/${e2eCampaignId}/characters/mine`, 'GET')
    for (const row of existingMine.body.data ?? []) {
      if (row.status === 'ACTIVE') {
        const off = await apiProbe(
          playerPage,
          `/api/campaigns/${e2eCampaignId}/characters/${row.campaignCharacterId}/deactivate`,
          'POST'
        )
        must(off.body.code === 0, `停用历史卡失败：${JSON.stringify(off.body)}`)
      }
    }

    const firstCard = created[0]
    await addCardInDialog(playerPage, dialog, firstCard.characterName)
    let firstRow = dialog.locator('.el-table__row').filter({ hasText: firstCard.characterName }).first()
    must(
      (await firstRow.locator('[data-testid="my-cards-status"]').first().innerText()).trim() === '在用',
      '第一张玩家卡放进战役后应是「在用」'
    )

    // ③ 再放第二张 → 服务端降级为「已停用」（校验 19），界面要看得出来
    const secondCard = created[1]
    await addCardInDialog(playerPage, dialog, secondCard.characterName)
    const secondRow = dialog.locator('.el-table__row').filter({ hasText: secondCard.characterName }).first()
    must(
      (await secondRow.locator('[data-testid="my-cards-status"]').first().innerText()).trim() === '已停用',
      '同战役已有在用卡时，第二张玩家卡应被降级为「已停用」（校验 19）'
    )
    const hint = (await dialog.locator('[data-testid="my-cards-added-hint"]').innerText()).trim()
    must(hint.includes('已停用'), `降级必须给得出原因，实际提示：${hint}`)

    // ④ 点第二张的「启用」→ 后端 40921 → 界面给可读中文
    await secondRow.locator('[data-testid="my-cards-activate"]').click()
    await playerPage.locator('.el-message-box').getByRole('button', { name: '确定' }).click()
    const errBox = dialog.locator('[data-testid="my-cards-error"]')
    await errBox.waitFor({ state: 'visible', timeout: 15000 })
    const errText = (await errBox.innerText()).trim()
    must(errText.includes('40921'), `应显示 40921 的可读提示，实际：${errText}`)
    must(errText.includes('已有一张在用的卡'), `40921 的提示要说人话，实际：${errText}`)

    await playerPage.screenshot({ path: path.join(OUT, '14-player-cards.png') })
    must(playerErrors.length === 0, `玩家页不该有未捕获异常：${playerErrors.join(' | ')}`)
  } finally {
    await playerContext.close()
  }
})

// ---- 判据 5：权限——玩家敲店家专属 URL 与已删路由都被挡回 ----
await check('批次11：玩家敲 /campaigns/{id}/characters 被挡回 /my-characters；敲 /battles 命中 catch-all 落到 / 再分流到 /my-characters', async () => {
  await ensureShopSession()
  const playerContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const playerPage = await playerContext.newPage()
  const playerErrors = []
  playerPage.on('pageerror', (e) => playerErrors.push(e.message))
  try {
    await playerPage.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
    const inputs = playerPage.locator('input')
    await inputs.nth(0).fill(PLAYER_USER)
    await inputs.nth(1).fill(PLAYER_USER_PASSWORD)
    await playerPage.getByRole('button', { name: '登录' }).click()
    await playerPage.waitForURL((u) => !u.pathname.startsWith('/login'), { timeout: 15000 })
    await playerPage.waitForSelector('.el-menu', { timeout: 15000 })

    // ① 店家专属路由（战役角色卡）仍被守卫挡回玩家首页
    await playerPage.goto(`${BASE}/campaigns/${e2eCampaignId}/characters`, { waitUntil: 'domcontentloaded' })
    await playerPage.waitForFunction(
      () => location.pathname === '/my-characters' || !/\/campaigns\/[^/]+\/characters$/.test(location.pathname),
      null,
      { timeout: 15000 }
    )
    const landedChars = new URL(playerPage.url()).pathname
    must(
      landedChars === '/my-characters',
      `玩家访问 /campaigns/{id}/characters 应被挡回 /my-characters，实际：${landedChars}`
    )

    // ② 已删路由 /battles：不再是有效路由 → catch-all → `/` → 玩家分流 /my-characters（§57.7 第 5 点）
    await playerPage.goto(`${BASE}/campaigns/${e2eCampaignId}/battles`, { waitUntil: 'domcontentloaded' })
    await playerPage.waitForFunction(
      () => location.pathname === '/my-characters' || !/\/campaigns\/[^/]+\/battles$/.test(location.pathname),
      null,
      { timeout: 15000 }
    )
    const landedBattles = new URL(playerPage.url()).pathname
    must(
      landedBattles === '/my-characters',
      `玩家访问 /campaigns/{id}/battles 应命中 catch-all → / → 分流 /my-characters，实际：${landedBattles}`
    )
    must(
      landedBattles !== `/campaigns/${e2eCampaignId}/battles`,
      '落点不能是战斗台 URL（该路由已删）'
    )

    must(playerErrors.length === 0, `玩家页不该有未捕获异常：${playerErrors.join(' | ')}`)
  } finally {
    await playerContext.close()
  }
})

// ---- 判据 6：深链接与刷新 ----
await check('批次11：店家直接 goto 角色卡路由并 reload 渲染；/battles 不再是有效路由、命中 catch-all 落到 /（店家 → /scenarios）', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  await page.goto(`${BASE}/campaigns/${e2eCampaignId}/characters`, { waitUntil: 'domcontentloaded' })
  await page.reload({ waitUntil: 'domcontentloaded' })
  // 刷新后令牌还在、但 `auth.state.user` 还没拉回来：页面会先渲染"非店家"那一支，
  // `refreshMe()` 落地后才换成店家内容。所以这里**先等身份确认**（`.el-menu` 出现），
  // 再断言页面元素——否则会读到一个还没换过来的空态（实测偶发假红）。
  await page.waitForSelector('.el-menu', { timeout: 15000 })
  await page.waitForSelector('[data-testid="cc-page-title"]', { timeout: 15000 })
  const title = await page.locator('[data-testid="cc-page-title"]').innerText()
  must(title.includes('战役角色卡'), `刷新后角色卡页应仍渲染标题，实际：${title}`)
  must(!page.url().includes('/login'), '刷新后不该被踢回登录页')

  // 已删路由 /battles → catch-all → `/` → 店家分流 /scenarios（§57.7 第 5 点）
  await page.goto(`${BASE}/campaigns/${e2eCampaignId}/battles`, { waitUntil: 'domcontentloaded' })
  await page.waitForSelector('.el-menu', { timeout: 15000 })
  await page.waitForFunction(
    () => location.pathname === '/scenarios' || !/\/campaigns\/[^/]+\/battles$/.test(location.pathname),
    null,
    { timeout: 15000 }
  )
  const landed = new URL(page.url()).pathname
  must(
    landed !== `/campaigns/${e2eCampaignId}/battles`,
    `/campaigns/{id}/battles 不再是有效路由，命中 catch-all 落到 /，实际：${landed}`
  )
  must(landed === '/scenarios', `店家访问已删 /battles 路由应落到 /scenarios，实际：${landed}`)

  const fresh = pageErrors.slice(before)
  must(fresh.length === 0, `刷新路由时抛了未捕获异常：${fresh.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '15-deeplink-reload.png') })
})

// ---- 判据 7：移动表单的坐标基准必须是 0 起（D1 的直接指纹） ----
/**
 * 本条**只打「界面坐标基准 vs 后端 0 起」这一个缺陷**：不落位置、不发移动、不要求目标格可达，
 * 所以不受「位置接口本批没有界面」「格子可通行 / 体力点够不够」这些前置影响。
 *
 * 为什么要在**新开一场战斗**上验：判据 3 的最后一步把它的战斗「结束」了（那条判据要的正是
 * 「结束后写操作全禁用」），结束后的坐标输入框是 `disabled`，**「往终点行输入 0」这个行为断言做不了**。
 * 于是本条在同一张地图上再开一场（`POST /api/campaigns/{id}/battles` 只要求地图属于该战役的剧本，
 * 服务端不限制同一张图只能有一场），并**从接口读地图真值**来比对 `max`——不依赖演示库累积的数据。
 */
await check('批次11：移动表单坐标基准 0 起（min=0、填 0 不被夹成 1、文案写 0..）', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  const mine = await apiProbe(page, '/api/campaigns/mine', 'GET')
  const campaignRow = (mine.body.data ?? []).find((c) => c.campaignName === NO_MAP_CAMPAIGN_NAME)
  must(
    !!campaignRow,
    `判据 3 应该已经建好「${NO_MAP_CAMPAIGN_NAME}」这个战役（它没跑到 / 跑挂了，本条无法在它上面成立）`
  )
  const battleCampaignId = campaignRow.campaignId
  const existing = await apiProbe(page, `/api/campaigns/${battleCampaignId}/battles`, 'GET')
  const existingBattles = existing.body.data ?? []
  must(existingBattles.length > 0, `这个战役里应该有判据 3 建的那场战斗：${JSON.stringify(existing.body)}`)
  const mapId = existingBattles[0].mapId

  // 判据 3 那场是「已结束」，这里再开一场**未结束**的（同一张地图、无参战者、不发移动）
  const opened = await apiProbe(page, `/api/campaigns/${battleCampaignId}/battles`, 'POST', { mapId })
  must(opened.body.code === 0, `在同一张地图上再开一场战斗失败：${JSON.stringify(opened.body)}`)

  await b52OpenHostPanel(battleCampaignId)
  await page.waitForSelector('[data-testid="board-host-table"]', { timeout: 15000 })
  // 同一张地图在列表里有两行（mapId 分不开），用状态文案把「进行中」那一行挑出来
  const ongoingRow = page.locator('[data-testid="board-host-table"] .el-table__row').filter({ hasText: '进行中' }).first()
  await ongoingRow.waitFor({ state: 'visible', timeout: 15000 })
  await ongoingRow.locator('button').first().click()

  const toRow = page.locator('[data-testid="board-host-to-row"] input')
  const toCol = page.locator('[data-testid="board-host-to-col"] input')
  await toRow.waitFor({ state: 'visible', timeout: 15000 })

  // ① 两个数字框的 `min` 必须是 "0"（后端地图坐标 0 起；写成 1 → 第 0 行 / 第 0 列永远走不到）
  const rowMin = await toRow.getAttribute('min')
  const colMin = await toCol.getAttribute('min')
  must(rowMin === '0' && colMin === '0', `终点行/列的 min 应为 "0"（后端坐标 0 起），实际 "${rowMin}"/"${colMin}"`)

  // ①b 能拿到行列数时 `:max` 必须是 行列数 − 1（拿不到才算「不给上界」；这里从接口读真值比对）
  const mapInfo = await apiProbe(page, `/api/maps/${mapId}`, 'GET')
  must(mapInfo.body.code === 0, `读地图失败：${JSON.stringify(mapInfo.body)}`)
  const rowCount = mapInfo.body.data.rowCount
  const colCount = mapInfo.body.data.colCount
  const rowMax = await toRow.getAttribute('max')
  const colMax = await toCol.getAttribute('max')
  must(
    rowMax === String(rowCount - 1) && colMax === String(colCount - 1),
    `终点行/列的 max 应为 行数−1 / 列数−1 = "${rowCount - 1}"/"${colCount - 1}"，实际 "${rowMax}"/"${colMax}"`
  )

  // ② 行为指纹：往「终点行」填 0，它必须**仍是 0**
  //    （缺陷版 `:min="1"` 会在 change/blur 时把它夹成 "1" → 第 0 行永远输入不了）
  await typeInto(toRow, 0)
  await toRow.blur()
  await page.waitForTimeout(300)
  const readBack = await toRow.inputValue()
  must(
    readBack === '0',
    `终点行填 0 后应仍是 "0"（缺陷版会被 min=1 夹成 "1"），实际 "${readBack}"`
  )

  // ③ 移动表单旁必须给出 0 起口径的文案（含 "0.."）
  const note = (await page.locator('[data-testid="board-host-coord-base-note"]').innerText()).trim()
  must(note.includes('0..'), `移动表单旁应写明 0 起坐标（文案要含 "0.."），实际：${note}`)

  const fresh = pageErrors.slice(before)
  must(fresh.length === 0, `战斗页抛了未捕获异常：${fresh.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '16-move-coordinate-base.png') })
})

// ---- 判据 8：陈旧令牌仍在 localStorage 时，密码正确必须能登进去 ----
/**
 * 缺陷（D17，批次 11 复验者发现，契约 §20.2）：`frontend/src/api/client.ts` 的 `request`
 * **无条件**给每个请求加 `Authorization`——包括 `POST /api/auth/login`；后端安全过滤器
 * 在匹配 `permitAll` **之前**先处理 `Authorization`，非法令牌一律先回 `401/40100`。
 * 于是「旧令牌还在、`refreshMe()` 的 401 还没回来就提交登录」→ 密码正确也提示「未登录或登录已失效」。
 *
 * 为什么这条判据不是「看时序的投机断言」：`/login` 是 `meta.public` 路由，守卫在
 * `to.meta.public` 处**直接放行**、不会调 `refreshMe()`；应用启动时也没有别的地方拉 `/api/users/me`
 * （`refreshMe()` 只有路由守卫与 `auth.login()` 两处调用方）。所以只要令牌是**预置**进去的，
 * 「提交那一刻它仍在 localStorage」是确定的，不是概率——修前必红。
 *
 * 用**独立 browser context**：这条判据故意往 localStorage 写垃圾令牌，主 context 的登录态不能被动到。
 */
await check('批次12：localStorage 残留陈旧令牌时，密码正确仍能登进去（D17）', async () => {
  const staleContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const stalePage = await staleContext.newPage()
  const staleErrors = []
  stalePage.on('pageerror', (e) => staleErrors.push(e.message))
  try {
    // 每个文档加载前预置陈旧令牌（贴近「上次没退干净」的真实场景；不用导航后再 setItem 这种时序写法）
    await staleContext.addInitScript(() => {
      localStorage.setItem('flyfish.token', 'garbage.token.value')
    })
    await stalePage.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
    const tokenAtLoad = await stalePage.evaluate(() => localStorage.getItem('flyfish.token'))
    must(
      tokenAtLoad === 'garbage.token.value',
      `前置不成立：/login 上陈旧令牌应仍在 localStorage，实际 ${String(tokenAtLoad)}`
    )

    const inputs = stalePage.locator('input')
    await inputs.nth(0).fill(USER)
    await inputs.nth(1).fill(PASSWORD)
    await stalePage.getByRole('button', { name: '登录' }).click()

    await stalePage
      .waitForURL((u) => !u.pathname.startsWith('/login'), { timeout: 15000 })
      .catch(async () => {
        const alerts = (await stalePage.locator('.el-alert').allInnerTexts()).join(' | ')
        throw new Error(
          `陈旧令牌下正确密码登录应成功（离开 /login），实际停在 ${new URL(stalePage.url()).pathname}；` +
            `页面提示：${alerts}（根因：POST /api/auth/login 带上了 localStorage 里的陈旧 Authorization）`
        )
      })
    await stalePage.waitForSelector('.el-menu', { timeout: 15000 })
    const saved = await stalePage.evaluate(() => localStorage.getItem('flyfish.token'))
    must(
      !!saved && saved !== 'garbage.token.value',
      `登录成功后 localStorage 里应是新令牌，实际 ${String(saved)}`
    )
    must(staleErrors.length === 0, `这条判据的页面不该有未捕获异常：${staleErrors.join(' | ')}`)
    await stalePage.screenshot({ path: path.join(OUT, '17-stale-token-login.png') })
  } finally {
    await staleContext.close()
  }
})

/**
 * 回归判据（待办 D19）：**被 abort 的 `GET /api/users/me` 不得把令牌清掉**。
 *
 * 原实现（`stores/auth.ts` 的 `refreshMe()`）对**任何**异常都 `clearToken()`：`page.reload()`
 * 打断在飞的 `GET /api/users/me` 会得到 `net::ERR_ABORTED`，于是令牌被清、守卫把人送回 `/login`——
 * **全程没有任何 401**。验证者用「延迟 500ms + 在飞时 reload」确定性复现过这个症状，
 * 并把它登记为 D19（当轮 6 次冒烟里有 1 次就是被它弄红的）。
 *
 * 为什么这样写判据：
 * 1. **令牌从当前 context 里读**（不预置垃圾值）——这样「修好后令牌仍在」与「页面停在目标页」
 *    两个事实才自洽；垃圾令牌会让"令牌还在"变成假绿。
 * 2. `route` 里**先开会话探针再延迟响应**：不依赖固定 sleep 去猜"请求是否已在飞"。
 * 3. 断言用**令牌是否还在**为主（确定性），页面落点是辅助证据。
 *
 * 用**独立 browser context**：这条判据要求「一开始是登录态」，不能假定主 context 此刻的状态。
 */
await check('批次13：被 abort 的 /api/users/me 不得清掉令牌、不得把人踢回登录页（D19）', async () => {
  const abortContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const abortPage = await abortContext.newPage()
  const abortErrors = []
  abortPage.on('pageerror', (e) => abortErrors.push(e.message))
  try {
    // 前置①：先把本 context 登成店家（此时令牌是真的）
    await abortPage.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
    const loginInputs = abortPage.locator('input')
    await loginInputs.nth(0).fill(USER)
    await loginInputs.nth(1).fill(PASSWORD)
    await abortPage.getByRole('button', { name: '登录' }).click()
    await abortPage.waitForSelector('.el-menu', { timeout: 15000 })
    const tokenBefore = await abortPage.evaluate(() => localStorage.getItem('flyfish.token'))
    must(!!tokenBefore, '前置不成立：登录后应有令牌')

    // 前置②：延迟 `GET /api/users/me` —— 让它在"在飞"的状态下被打断
    let routeCalls = 0
    await abortContext.route('**/api/users/me', async (route) => {
      routeCalls += 1
      await new Promise((r) => setTimeout(r, 1500))
      await route.continue().catch(() => {})
    })

    // 触发：进入受保护页面（守卫会调 refreshMe），随后在请求在飞时 reload
    const navigation = abortPage.goto(`${BASE}/scenarios`, { waitUntil: 'domcontentloaded' }).catch(() => {})
    await abortPage.waitForTimeout(300)
    await abortPage.reload({ waitUntil: 'domcontentloaded' }).catch(() => {})
    await navigation
    await abortPage.waitForTimeout(1500)

    const tokenAfter = await abortPage.evaluate(() => localStorage.getItem('flyfish.token'))
    const landed = new URL(abortPage.url()).pathname
    must(
      routeCalls > 0,
      '前置不成立：`/api/users/me` 的拦截未被触发（refreshMe 没发起请求）'
    )
    must(
      tokenAfter === tokenBefore,
      `被 abort 的 /api/users/me 不得清令牌（D19）：实际令牌变成 ${String(tokenAfter)}，落点 ${landed}` +
        `（拦截触发 ${routeCalls} 次）；修前行为=令牌被清→守卫送 /login`
    )
    must(
      !landed.startsWith('/login'),
      `令牌仍在时不该被送回登录页：实际落点 ${landed}`
    )
    must(abortErrors.length === 0, `这条判据的页面不该有未捕获异常：${abortErrors.join(' | ')}`)
    await abortPage.screenshot({ path: path.join(OUT, '18-aborted-refresh.png') })
  } finally {
    await abortContext.close()
  }
})

/**
 * =====================================================================================
 * （契约 §22.1 / D8）：改密的**版本闸**必须真的生效，且演示账号必须被复原
 *
 * 这一条故意放在**最后**：它会 `token_version + 1`，把**所有设备**（含主 context 此刻手里的
 * 令牌）一起踢下线——放中间会让后面所有店家判据成片假红。既有 26 条的语义一个字没改。
 *
 * 它验四件事（一件都不少）：
 * 1. 界面上改密成功 → 提示「密码已修改，请重新登录」+ 回 `/login`（当前令牌也失效）；
 * 2. **旧令牌是服务端吊销的**：直接拿改密前的令牌打 `GET /api/users/me` → `401/40100`
 *    （只看"本地被清了"证明不了版本闸，因为本地清态在客户端也能发生）；
 * 3. 旧密码不能再登录（`40101`）、**新密码能登录**；
 * 4. **把密码改回原值**，并再登录一次确认——不复原的话，下一次运行第 3 条判据就会红。
 *
 * 用**独立 browser context**：这条判据要求「一开始是演示账号的登录态」，不假定主 context 的状态。
 * =====================================================================================
 */
/** 临时密码：9~13 位、含字母与数字、无特殊字符（Q-49 的密码策略）。 */
const TEMP_PASSWORD = process.env.E2E_TEMP_PASSWORD ?? 'Demo123456'

/**
 * **兜底复原**演示账号密码（`finally` 里调）。
 *
 * 为什么必须有它：这条判据中途任何一步失败都会让 demo_shop 停在临时密码上，而演示账号的密码
 * 是**后续所有冒烟运行的入口**——不复原就是把一次红变成"以后每次都红"。
 *
 * 直接打接口而不是走界面：此时页面可能已经不在登录态、也不该再依赖界面能否渲染。
 * 先试原密码（说明没改成功或已经复原），再试临时密码（真改了，就改回来）。
 */
async function restoreDemoPassword(target) {
  return target.evaluate(
    async ({ user, original, temporary }) => {
      const post = async (path, body, token) => {
        const headers = { 'Content-Type': 'application/json' }
        if (token) {
          headers.Authorization = `Bearer ${token}`
        }
        const resp = await fetch(path, {
          method: 'POST',
          headers,
          cache: 'no-store',
          body: JSON.stringify(body)
        })
        return { status: resp.status, body: await resp.json().catch(() => null) }
      }

      for (const candidate of [original, temporary]) {
        const login = await post('/api/auth/login', { loginName: user, password: candidate })
        if (login.body?.code !== 0 || !login.body?.data?.token) {
          continue
        }
        if (candidate === original) {
          return { ok: true, via: 'original' }
        }
        const back = await post(
          '/api/users/me/password',
          { oldPassword: candidate, newPassword: original },
          login.body.data.token
        )
        return { ok: back.body?.code === 0, via: 'temporary', detail: back.body }
      }
      return { ok: false, via: 'none', detail: '原密码与临时密码都登不进去' }
    },
    { user: USER, original: PASSWORD, temporary: TEMP_PASSWORD }
  )
}

await check('批次14：改密后旧令牌立刻失效、新密码可登录，并把演示账号改回原密码（D8）', async () => {
  const pwContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const pwPage = await pwContext.newPage()
  const pwErrors = []
  pwPage.on('pageerror', (e) => pwErrors.push(e.message))
  try {
    // ① 前置：用演示账号的**原密码**登录
    await pwPage.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
    const loginInputs = pwPage.locator('input')
    await loginInputs.nth(0).fill(USER)
    await loginInputs.nth(1).fill(PASSWORD)
    await pwPage.getByRole('button', { name: '登录' }).click()
    await pwPage.waitForURL((u) => !u.pathname.startsWith('/login'), { timeout: 15000 })
    await pwPage.waitForSelector('.el-menu', { timeout: 15000 })
    const oldToken = await pwPage.evaluate(() => localStorage.getItem('flyfish.token'))
    must(!!oldToken, '前置不成立：改密前 localStorage 里应有令牌')

    // ② 走界面改密：入口在布局右上角，弹窗标题「修改密码」
    await pwPage.getByRole('button', { name: '修改密码' }).click()
    const dialog = pwPage.locator('.el-dialog').filter({ hasText: '修改密码' }).first()
    await dialog.waitFor({ state: 'visible', timeout: 15000 })
    await dialog.getByPlaceholder('当前密码').fill(PASSWORD)
    // `exact`：不加它会连「再输一遍新密码」一起匹配到（两个占位符互为子串）
    await dialog.getByPlaceholder('新密码', { exact: true }).fill(TEMP_PASSWORD)
    await dialog.getByPlaceholder('再输一遍新密码').fill(TEMP_PASSWORD)
    await dialog.getByRole('button', { name: '确认修改' }).click()

    // ③ 成功 = 提示「密码已修改，请重新登录」+ 回 /login，且本地令牌被清（当前令牌也失效）
    await pwPage
      .locator('.el-message')
      .filter({ hasText: '密码已修改，请重新登录' })
      .first()
      .waitFor({ state: 'visible', timeout: 15000 })
      .catch(async () => {
        const alerts = (await pwPage.locator('.el-alert').allInnerTexts()).join(' | ')
        throw new Error(`改密成功后应提示「密码已修改，请重新登录」，实际页面提示：${alerts || '（无）'}`)
      })
    await pwPage.waitForURL((u) => u.pathname.startsWith('/login'), { timeout: 15000 })
    const tokenAfterChange = await pwPage.evaluate(() => localStorage.getItem('flyfish.token'))
    must(tokenAfterChange === null, `改密成功后本地令牌应被清掉，实际 ${String(tokenAfterChange)}`)

    // ④ **旧令牌是服务端吊销的**：拿改密前的令牌直接打需认证端点 → 401 / 40100
    //    （版本闸 +1；"本地被清了"证明不了这件事，本地清态在客户端也能发生）
    const oldTokenProbe = await pwPage.evaluate(async (token) => {
      const resp = await fetch('/api/users/me', {
        headers: { Authorization: `Bearer ${token}` },
        cache: 'no-store'
      })
      return { status: resp.status, body: await resp.json().catch(() => null) }
    }, oldToken)
    must(
      oldTokenProbe.status === 401,
      `改密后旧令牌应被服务端拒（HTTP 401），实际 ${oldTokenProbe.status}：${JSON.stringify(oldTokenProbe.body)}`
    )
    must(
      oldTokenProbe.body?.code === AUTH_EXPIRED_CODE,
      `改密后旧令牌应回 40100，实际：${JSON.stringify(oldTokenProbe.body)}`
    )

    // ⑤ 旧密码不能再登录（40101）
    const oldPasswordLogin = await pwPage.evaluate(
      async (req) => {
        const resp = await fetch('/api/auth/login', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          cache: 'no-store',
          body: JSON.stringify(req)
        })
        return { status: resp.status, body: await resp.json().catch(() => null) }
      },
      { loginName: USER, password: PASSWORD }
    )
    must(
      oldPasswordLogin.body?.code === 40101,
      `改密后旧密码不该还能登录（应回 40101），实际：${JSON.stringify(oldPasswordLogin.body)}`
    )

    // ⑥ 把旧令牌写回 localStorage（模拟「另一台设备上还留着旧令牌」）→ 下一次受保护导航必须落 /login
    await pwPage.evaluate((token) => localStorage.setItem('flyfish.token', token), oldToken)
    await pwPage.goto(`${BASE}/scenarios`, { waitUntil: 'domcontentloaded' })
    await pwPage.waitForURL((u) => u.pathname.startsWith('/login'), { timeout: 15000 })
    const tokenAfterKick = await pwPage.evaluate(() => localStorage.getItem('flyfish.token'))
    must(tokenAfterKick === null, `服务端拒绝旧令牌后应清掉本地令牌，实际 ${String(tokenAfterKick)}`)

    // ⑦ 用**新密码**重新登录成功
    await pwPage.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
    const newLoginInputs = pwPage.locator('input')
    await newLoginInputs.nth(0).fill(USER)
    await newLoginInputs.nth(1).fill(TEMP_PASSWORD)
    await pwPage.getByRole('button', { name: '登录' }).click()
    await pwPage.waitForURL((u) => !u.pathname.startsWith('/login'), { timeout: 15000 })
    await pwPage.waitForSelector('.el-menu', { timeout: 15000 })

    // ⑧ **必须把演示账号改回原密码**：否则下一次运行的旧密码登录（第 3 条判据起）全红
    await pwPage.getByRole('button', { name: '修改密码' }).click()
    const restoreDialog = pwPage.locator('.el-dialog').filter({ hasText: '修改密码' }).first()
    await restoreDialog.waitFor({ state: 'visible', timeout: 15000 })
    await restoreDialog.getByPlaceholder('当前密码').fill(TEMP_PASSWORD)
    await restoreDialog.getByPlaceholder('新密码', { exact: true }).fill(PASSWORD)
    await restoreDialog.getByPlaceholder('再输一遍新密码').fill(PASSWORD)
    await restoreDialog.getByRole('button', { name: '确认修改' }).click()
    await pwPage.waitForURL((u) => u.pathname.startsWith('/login'), { timeout: 15000 })

    // ⑨ 复原判据：**原密码又能登录**（这一步才真正证明演示账号没被改坏）
    await pwPage.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
    const backInputs = pwPage.locator('input')
    await backInputs.nth(0).fill(USER)
    await backInputs.nth(1).fill(PASSWORD)
    await pwPage.getByRole('button', { name: '登录' }).click()
    await pwPage.waitForURL((u) => !u.pathname.startsWith('/login'), { timeout: 15000 }).catch(async () => {
      const alerts = (await pwPage.locator('.el-alert').allInnerTexts()).join(' | ')
      throw new Error(`改回原密码后旧密码应能登录，实际停在 ${new URL(pwPage.url()).pathname}；页面提示：${alerts}`)
    })
    await pwPage.waitForSelector('.el-menu', { timeout: 15000 })

    must(pwErrors.length === 0, `改密流程不该有未捕获异常：${pwErrors.join(' | ')}`)
    await pwPage.screenshot({ path: path.join(OUT, '19-change-password.png') })
  } finally {
    // 兜底复原：中途失败也必须把演示账号弄回原密码，否则下一次冒烟从第 3 条起全红
    const fix = await restoreDemoPassword(pwPage).catch((e) => ({ ok: false, via: 'error', detail: String(e) }))
    if (!fix.ok) {
      console.error(
        `WARN  演示账号密码复原未确认（${JSON.stringify(fix)}）——请手工把 ${USER} 的密码改回 ${PASSWORD}`
      )
    }
    await pwContext.close()
  }
})

/**
 * 回归判据（待办 D22）：**改密时填错「当前密码」不得把登录态清掉**。
 *
 * 根因：`api/client.ts` 原先写 `if (resp.status === 401) { clearToken() }` —— **按 HTTP 状态码判**。
 * 而新增的 `40103`（原密码不正确，契约 §22.1）**故意也用 HTTP 401**（它属于"未通过认证"这一类）。
 * 于是用户把当前密码打错一次：弹窗提示是对的，但**本地令牌已被清** → 下一次导航被守卫送回 `/login`；
 * 而服务端那个令牌其实仍然有效（契约 §23.1）。
 *
 * 判据分三步，缺一不可：① 表单给出「原密码不正确」；② 弹窗还开着（没被当成登录失效而关掉）；
 * ③ **localStorage 的令牌仍在**，且**下一次受保护导航不被踢回 `/login`**（这条才是用户真正看到的事）。
 *
 * 用独立 context、用**原密码登录**、**不真改密码**（错误分支不会改），所以不碰演示账号的口径。
 */
await check('批次15：改密时填错当前密码不得清掉登录态、不得被踢回登录页（D22）', async () => {
  const wrongOldContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const wrongOldPage = await wrongOldContext.newPage()
  const wrongOldErrors = []
  wrongOldPage.on('pageerror', (e) => wrongOldErrors.push(e.message))
  try {
    // ① 前置：用原密码登录（不改密码，所以不留后遗症）
    await wrongOldPage.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
    const inputs = wrongOldPage.locator('input')
    await inputs.nth(0).fill(USER)
    await inputs.nth(1).fill(PASSWORD)
    await wrongOldPage.getByRole('button', { name: '登录' }).click()
    await wrongOldPage.waitForSelector('.el-menu', { timeout: 15000 })
    const tokenBefore = await wrongOldPage.evaluate(() => localStorage.getItem('flyfish.token'))
    must(!!tokenBefore, '前置不成立：登录后应有令牌')

    // ② 打开改密弹窗，把「当前密码」写错（新密码合法，这样卡点只可能是 40103）
    await wrongOldPage.getByRole('button', { name: '修改密码' }).click()
    const dialog = wrongOldPage.locator('.el-dialog')
    await dialog.waitFor({ state: 'visible', timeout: 10000 })
    const dialogInputs = dialog.locator('input')
    await dialogInputs.nth(0).fill('definitelyWrong1')
    await dialogInputs.nth(1).fill(TEMP_PASSWORD)
    await dialogInputs.nth(2).fill(TEMP_PASSWORD)
    await dialog.getByRole('button', { name: '确认修改' }).click()

    // ③ 表单必须报「原密码不正确」，且弹窗不能被关掉
    await wrongOldPage
      .locator('.el-alert')
      .filter({ hasText: '原密码不正确' })
      .first()
      .waitFor({ state: 'visible', timeout: 10000 })
      .catch(async () => {
        const alerts = (await wrongOldPage.locator('.el-alert').allInnerTexts()).join(' | ')
        throw new Error(`填错当前密码应提示「原密码不正确」，实际提示：${alerts || '（无）'}`)
      })
    must(
      await dialog.isVisible(),
      '填错当前密码只是表单错误，弹窗不该被关掉（关掉说明被当成了登录失效）'
    )

    // ④ 令牌必须还在，且下一次受保护导航不被踢回 /login（修前：令牌被清 → 守卫送 /login）
    const tokenAfter = await wrongOldPage.evaluate(() => localStorage.getItem('flyfish.token'))
    must(
      tokenAfter === tokenBefore,
      `填错当前密码不得清令牌（D22）：实际变成 ${String(tokenAfter)}（服务端令牌其实仍然有效）`
    )
    await wrongOldPage.goto(`${BASE}/scenarios`, { waitUntil: 'domcontentloaded' })
    await wrongOldPage.waitForSelector('.el-menu', { timeout: 15000 }).catch(() => {})
    const landed = new URL(wrongOldPage.url()).pathname
    must(
      !landed.startsWith('/login'),
      `令牌仍在时不该被送回登录页：实际落点 ${landed}`
    )

    // ⑤ 收尾：关掉弹窗（不留状态；本判据未改任何密码）
    await dialog.locator('.el-dialog__headerbtn').click().catch(() => {})

    must(wrongOldErrors.length === 0, `这条判据的页面不该有未捕获异常：${wrongOldErrors.join(' | ')}`)
    await wrongOldPage.screenshot({ path: path.join(OUT, '20-wrong-old-password.png') })
  } finally {
    await wrongOldContext.close()
  }
})

/**
 * 回归判据（待办 D23）：**服务端吊销令牌后，`client.ts` 必须清掉 localStorage 的令牌**。
 *
 * 为什么需要它（验证者的发现）：把 `client.ts` 的 401 分支改成"**永不清令牌**"，
 * 冒烟**仍然全绿** —— 因为既有两条 401 判据都不经过 `client.ts`：
 * 第 14 条的令牌是 `stores/auth.ts` 的 `refreshMe()` 清的；第 25 条走 `noAuth` 登录。
 * 也就是说「`401` + `40100` 必须清 localStorage 令牌」这条性质**没有交付判据盯住**。
 *
 * 判据怎么造（关键在"**同一文档里**打一次受保护接口"）：
 * 1. 独立 context 登录，记下令牌；
 * 2. 点侧边菜单「**战役管理**」做一次**真正的 SPA 导航**（`el-menu` 是 `router` 模式），并放两个
 *    "无整页重载"守卫；
 * 3. **导航之后**用服务端出口吊销令牌：`POST /api/auth/logout` —— **不**走前端代码，避免本地被清而掩盖事实。
 *    （顺序反了不影响判据正确性，但报错会落在下一步的等待超时上、看不到"整页重载"这个真因）
 * 4. **在同一文档里，让应用的 `http` 客户端**（动态 import `src/api/client.ts`）打一次受保护接口
 *    （带那个已失效的令牌）→ 服务端回 `401/40100` → 这一步才能命中 `client.ts` 的 401 分支。
 *    ⚠️ 用原生 `fetch` 会绕过 `client.ts`，断言永远假绿（本判据第一版就踩过这个坑）。
 * 5. 断言：① 导航**真的发生了**（URL 变成 `/campaigns`）；② 没有整页重载（两条守卫）；③ 令牌**已被清**；④ 落点 `/login`。
 *
 * ⚠️ **"无整页重载"怎么证明（本判据第二版的坑，批次 16 验证者实测纠正）**：
 * 我第一版用 `sessionStorage` 放标记，**错了** —— `sessionStorage` 是**会话级、跨文档保留**，
 * `page.goto` 整页重载后标记仍在，等于什么也没挡。改用两条真正有效的守卫：
 * - **`window.__spaMark`**：SPA 导航后仍在；一旦整页重载，`window` 换新对象 → 变成 `null`。
 * - **Playwright 侧 `page.on('load')` 计数**：SPA 导航 0 次，整页重载 +1。
 * 这两条合起来才有牙：若有人把第 3 步改成 `page.goto`，二者必有一条红。
 *
 * 把 `client.ts` 改回"永不清令牌"时，第 4 步的令牌仍在 → ① 红。**这就是批次 15 缺的那颗牙。**
 */
await check('批次16：服务端吊销令牌后，同一文档里打一次受保护接口必须让 client.ts 清掉令牌（D23）', async () => {
  const revokeContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const revokePage = await revokeContext.newPage()
  const revokeErrors = []
  revokePage.on('pageerror', (e) => revokeErrors.push(e.message))
  try {
    // ① 登录，记下令牌
    await revokePage.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
    const inputs = revokePage.locator('input')
    await inputs.nth(0).fill(USER)
    await inputs.nth(1).fill(PASSWORD)
    await revokePage.getByRole('button', { name: '登录' }).click()
    await revokePage.waitForSelector('.el-menu', { timeout: 15000 })
    const revoked = await revokePage.evaluate(() => localStorage.getItem('flyfish.token'))
    must(!!revoked, '前置不成立：登录后应有令牌')

    // ② 先做一次**真正的 SPA 导航**（点侧边菜单「战役管理」；`el-menu` 是 `router` 模式），
    //    并放两个"无整页重载"守卫。
    //    ⚠️ 必须点**与当前页不同**的菜单：登录后已落在 `/scenarios`，点同一个「剧本」会被
    //    Vue Router 当重复导航短路（`history` 调用 0 次、pathname 不变）—— 那样"SPA 导航"名不副实，
    //    守卫也就没东西可守（验证者 v2 实测指出）。
    //    ⚠️ 顺序：先导航、后吊销。顺序反了不影响判据正确性，但报错会落在下一步 `waitForSelector`
    //    超时上、看不到"整页重载"这个真因（诊断质量更差）。
    //    `window` 属性跨 SPA 导航保留、整页重载后消失；`load` 事件只在整页加载时触发。
    let loadCount = 0
    revokePage.on('load', () => {
      loadCount += 1
    })
    const loadsBeforeNav = loadCount
    await revokePage.evaluate(() => {
      window.__spaMark = '1'
    })
    await revokePage.getByRole('menuitem', { name: '战役管理' }).click()
    await revokePage.waitForURL((u) => u.pathname.startsWith('/campaigns'), { timeout: 15000 })
    await revokePage.waitForSelector('.el-menu', { timeout: 15000 })
    await revokePage.waitForTimeout(500)

    // ③ 立刻验"这次导航是**真的 SPA 导航**"（两件事都要成立）：
    //    (a) 导航真的发生了（URL 变了）——否则守卫无事可守；
    //    (b) 没有整页重载（两个守卫都成立）。
    const landedAfterNav = new URL(revokePage.url()).pathname
    must(
      landedAfterNav.startsWith('/campaigns'),
      `第 ② 步必须是真正的导航（点「战役管理」后 URL 应变成 /campaigns）：实际 ${landedAfterNav}`
    )
    const spaMark = await revokePage.evaluate(() => window.__spaMark ?? null)
    must(
      spaMark === '1',
      '第 ② 步必须是 SPA 导航：`window.__spaMark` 消失了，说明发生了整页重载（整页重载会换掉 window 对象）'
    )
    must(
      loadCount === loadsBeforeNav,
      `第 ② 步必须是 SPA 导航：整页重载计数从 ${loadsBeforeNav} 变成 ${loadCount}`
    )

    // ④ 用服务端出口吊销令牌（不走前端代码）
    const revokedByServer = await revokePage.evaluate(async (token) => {
      const resp = await fetch('/api/auth/logout', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
        cache: 'no-store',
        body: '{}'
      })
      return resp.status
    }, revoked)
    must(revokedByServer === 200, `前置不成立：服务端吊销应成功，实际 HTTP ${revokedByServer}`)

    // ⑤ 同一文档里，让**应用的 `http` 客户端**发一次受保护请求（带已失效的令牌）
    //    → 服务端回 401/40100 → 只有这时才真正经过 `client.ts` 的 401 分支。
    //    为什么必须用应用的客户端：原生 `fetch` 不走 `client.ts`，那样断言永远是假绿
    //    （本判据第一版就踩了这个坑）。模块用页面地址动态 import——`vite dev` 直接服务源码。
    const probe = await revokePage.evaluate(async (token) => {
      const mod = await import(/* @vite-ignore */ `${location.origin}/src/api/client.ts`)
      try {
        await mod.http.get('/api/users/me')
        return { threw: false }
      } catch (e) {
        return { threw: true, code: e?.code, name: e?.name }
      }
    }, revoked)
    must(
      probe.threw && probe.code === AUTH_EXPIRED_CODE,
      `前置不成立：应用客户端带已失效令牌请求应抛 ApiError(40100)，实际 ${JSON.stringify(probe)}`
    )

    // ⑥ 剩下两条断言：令牌被清 + 落回登录页
    const afterRevoke = await revokePage.evaluate(() => localStorage.getItem('flyfish.token'))
    must(
      afterRevoke === null,
      `服务端吊销后，client.ts 必须清掉 localStorage 令牌（D23）：实际仍是 ${String(afterRevoke)}` +
        '（修前症状：令牌留着，界面看起来"还登录着"，直到下一次请求才被拒）'
    )
    await revokePage.goto(`${BASE}/scenarios`, { waitUntil: 'domcontentloaded' })
    await revokePage.waitForURL((u) => u.pathname.startsWith('/login'), { timeout: 15000 }).catch(() => {})
    const landed = new URL(revokePage.url()).pathname
    must(landed.startsWith('/login'), `令牌已失效时应被送回登录页：实际落点 ${landed}`)

    must(revokeErrors.length === 0, `这条判据的页面不该有未捕获异常：${revokeErrors.join(' | ')}`)
    await revokePage.screenshot({ path: path.join(OUT, '21-revoked-token-spa.png') })
  } finally {
    await revokeContext.close()
  }
})

// ---- 判据 30：批次 17 角色数值字段（建卡表单 + 详情 + 服务端兜底）----
await check('批次17：NPC 建卡数值——合计≠10 被拦、合法数值建卡后详情显示等级与三类上限（§25）', async () => {
  await ensureShopSession()
  const numericNpcName = `批次17冒烟NPC-${RUN}`

  // ① 界面上先填一组**非法**分配（合计 11 点），提交必须被前端拦下（§25.2 第 5 条的镜像）
  await page.goto(`${BASE}/npc-characters`, { waitUntil: 'domcontentloaded' })
  await page.getByRole('button', { name: '新建 NPC' }).click()
  const numDialog = page.locator('.el-dialog').filter({ hasText: '新建 NPC 角色卡' }).first()
  await numDialog.waitFor({ state: 'visible', timeout: 15000 })
  await numDialog.getByPlaceholder('角色名（必填）').fill(numericNpcName)
  // （契约 §63.4）：种族 / 性别已必填，先选好再看数值校验——否则红的是「缺必填」而不是「合计≠10」
  await fillNpcRequiredPickers(page, numDialog, numericNpcName)
  const numInput = (testId) => numDialog.locator(`[data-testid="${testId}"] input`)
  await typeInto(numInput('npc-level-input'), '3')
  for (const key of ['strength', 'constitution', 'spirit', 'agility', 'charm']) {
    await typeInto(numInput(`npc-attr-${key}`), '2')
  }
  await typeInto(numInput('npc-attr-charm'), '3') // 合计 11 点

  // 拦截必须发生在「请求发出之前」——`npc-precheck-error` 是 computed 常驻红字，
  // 单看「红字可见」证明不了没发请求（独立验证者 I3 指出：去掉 submit 拦截后红字照样在、30/30 照样绿）。
  let numericCreatePosts = 0
  const countCreatePost = (request) => {
    if (request.method() === 'POST' && request.url().includes('/api/npc-characters')) numericCreatePosts += 1
  }
  page.on('request', countCreatePost)
  const postsBeforeInvalid = numericCreatePosts

  await numDialog.locator('[data-testid="npc-create-submit"]').click()
  const precheck = numDialog.locator('[data-testid="npc-precheck-error"]')
  await precheck.waitFor({ state: 'visible', timeout: 8000 }).catch(() => {})
  must(
    await precheck.isVisible(),
    '属性自由分配合计 11 点（≠10）必须被前端在提交前拦下（§25.2 第 5 条）——现在看不到拦截提示'
  )
  const precheckText = (await precheck.innerText()).trim()
  must(
    /40010|10 点|剩余/.test(precheckText),
    `拦截文案必须说清「合计 10 点 / 40010」：实际「${precheckText}」`
  )
  must(await numDialog.isVisible(), '被拦下时建卡弹窗必须还在（不能把非法请求发出去）')
  must(
    numericCreatePosts === postsBeforeInvalid,
    `非法分配被拦下时**不得发出建卡请求**：点击前 ${postsBeforeInvalid} 次、点击后 ${numericCreatePosts} 次`
  )

  // ② 服务端兜底：直接打接口提交同样的非法分配，必须 400 + 40010（不靠前端拦）
  // （契约 §63.4）：种族 / 性别已必填，所以这里补上合法值——
  // 本条要证明的是「服务端自己拦下合计 11 点（40010）」，不是「缺字段（40000）」。
  const serverReject = await apiProbe(page, '/api/npc-characters', 'POST', {
    characterName: `${numericNpcName}-非法`,
    ...(await cardRequiredFields(page)),
    level: 3,
    strength: 2,
    constitution: 2,
    spirit: 2,
    agility: 2,
    charm: 3
  })
  must(
    serverReject.status === 400 && serverReject.body?.code === 40010,
    `服务端必须自己拦下合计 11 点：期望 400/40010，实际 ${serverReject.status}/${serverReject.body?.code}`
  )
  // ②的请求确实发出去了 → 计数器自证「它真的在数」（否则 ① 的「0 次」可能是监听没生效）
  must(
    numericCreatePosts === postsBeforeInvalid + 1,
    `直打接口那次必须被计数到（自证计数器没静默失效）：期望 +1，实际 ${postsBeforeInvalid} → ${numericCreatePosts}`
  )

  // ③ 改回合法分配（合计 10 点）并提交
  await typeInto(numInput('npc-attr-charm'), '2')
  await numDialog.locator('[data-testid="npc-create-submit"]').click()
  await numDialog.waitFor({ state: 'hidden', timeout: 15000 })
  must(
    numericCreatePosts === postsBeforeInvalid + 2,
    `合法提交必须真的发出一次建卡请求：期望 +2（直打接口 +1、本次 +1），实际 ${postsBeforeInvalid} → ${numericCreatePosts}`
  )
  page.off('request', countCreatePost)

  // ④ 进详情页核对数值：等级 3；生命 = 体质 2；精神 = 精神属性 2；体力 = 3×2 + 敏捷 2 = 8；
  //    三类当前值都初始化为上限（§25.3）
  await waitForRowText(page, numericNpcName)
  const numericRow = page.locator('.el-table__row').filter({ hasText: numericNpcName }).first()
  await numericRow.locator('button', { hasText: numericNpcName }).first().click()
  await page.waitForURL(/\/npc-characters\/[^/]+$/, { timeout: 15000 })
  await page.waitForSelector('[data-testid="npc-level"]', { timeout: 15000 })
  const shownLevel = (await page.locator('[data-testid="npc-level"]').innerText()).trim()
  must(shownLevel === '3', `详情页等级应为 3：实际「${shownLevel}」`)
  const shownHealth = (await page.locator('[data-testid="npc-health"]').innerText()).trim()
  const shownSpirit = (await page.locator('[data-testid="npc-spirit"]').innerText()).trim()
  const shownStamina = (await page.locator('[data-testid="npc-stamina"]').innerText()).trim()
  must(shownHealth === '2 / 2', `生命（当前 / 上限）应为 2 / 2（= 体质值）：实际「${shownHealth}」`)
  must(shownSpirit === '2 / 2', `精神点（当前 / 上限）应为 2 / 2（= 精神属性）：实际「${shownSpirit}」`)
  must(shownStamina === '8 / 8', `体力（当前 / 上限）应为 8 / 8（= 等级×2 + 敏捷）：实际「${shownStamina}」`)

  // ⑤ 接口数值与页面一致（页面不得自己算出一份）
  const numericId = new URL(page.url()).pathname.split('/')[2]
  const numericDetail = await apiProbe(page, `/api/npc-characters/${numericId}`, 'GET')
  const serverCard = numericDetail.body?.data ?? {}
  must(
    numericDetail.status === 200 &&
      serverCard.level === 3 &&
      serverCard.maxHealthPoint === 2 &&
      serverCard.healthPoint === 2 &&
      serverCard.maxSpiritPoint === 2 &&
      serverCard.spiritPoint === 2 &&
      serverCard.maxStaminaPoint === 8 &&
      serverCard.staminaPoint === 8,
    `接口数值与页面应一致（等级 3 / 生命 2 / 精神 2 / 体力 8）：实际 ${JSON.stringify({
      status: numericDetail.status,
      level: serverCard.level,
      maxHealthPoint: serverCard.maxHealthPoint,
      healthPoint: serverCard.healthPoint,
      maxSpiritPoint: serverCard.maxSpiritPoint,
      spiritPoint: serverCard.spiritPoint,
      maxStaminaPoint: serverCard.maxStaminaPoint,
      staminaPoint: serverCard.staminaPoint
    })}`
  )
})

// =====================================================================================
// （契约 §26 / 业务规则契约 §5.4）：物品定义 + NPC 物品面板（第 31 条）
// （契约 §53.3 / §53.5 / §53.7）：物品定义**下放给店家**并加创建者归属——第 ② 步判据整条改写。
//
// 这一条要验的链路，每一步都对应契约条文，**不是"页面没崩"就算过**：
//   1. 管理员登录 → 菜单里有「物品定义」→ 界面建 4 件物品（武器 / 防具 / 背包 / 消耗品）；
//      顺带验前端表单校验镜像 §26.2（防具不选部位必须被拦下）；
//   2. 切回店家 → 菜单里**有**「物品定义」、能进页；管理员建的物品行**没有**编辑 / 启停按钮
//      （显示「无权维护」）；店家**新建一件自己的物品**成功且行上有编辑按钮；玩家敲 `/items`
//      仍被守卫挡回玩家首页（§53.7 第 31 条新判据）；
//   3. 店家建 NPC → 物品面板：**无背包时散放非背包物品 → 40013**（界面显示后端错误码文案）；
//   4. 加背包（背包类豁免）→ 装备背包 → 汇总「背包容量」变成 10；
//   5. 加武器 ×2 + 防具；装备武器 → 左手武器；
//   6. 第二个武器再装左槽 → **40923**（弹窗里显示）；防具设成 HEAD，槽位下拉**只给头部防具**，
//      绕过界面直打 `equip LEFT_HAND` → **40011**（后端最终防线，界面上根本点不出这个选项）；
//   7. 加消耗品 3 件（体积 4×3=12 > 剩余容量）→ **40014**；改 1 件成功；
//   8. **移除已装备的武器 → 槽位空出**：接口里那行不再出现在「持有中」列表、左手槽没有 HELD 行占着，
//      界面上第二个武器能装进左槽（证明槽位真的腾出来，不是只把行藏了）；
//   9. 汇总「已用体积」与公式一致（最后 = 防具 1 + 消耗品 4 = 5）。
//
// 用**独立 browser context** 登管理员：主 context 是店家（整轮判据都靠它），
// 在它上面登管理员会把后面所有店家判据连累红一片（与既有同一条理由）。
// 第 ② 步验「玩家仍被挡」也开**独立 context**（同一个理由：不能污染主 context 的店家会话）。
// =====================================================================================

/** 管理员账号（`AdminBootstrap` 的预设账号；可用环境变量覆盖）。 */
const E2E_ADMIN_USER = process.env.E2E_ADMIN_USER ?? 'admin'
const E2E_ADMIN_PASSWORD = process.env.E2E_ADMIN_PASSWORD ?? 'Admin12345'

/**
 * 本轮 4 件物品。名字带 `RUN` 后缀（与本文件其它判据同一惯例）：
 * 保证不与历史 / 演示数据撞名，**每次运行都真的走一遍"界面新建"**
 * （否则第二次运行只会复用、建物品路径就没验到）。
 * 建之前仍先按名查一次列表，命中就复用（契约 §26.6 提醒演示数据里也可能有物品，避免造重）。
 */
const B18_ITEMS = {
  weapon: {
    name: `批次18冒烟武器-${RUN}`,
    typeLabel: '武器',
    volume: 2,
    stackable: false,
    effectAttrLabel: '力量',
    effectValue: 2
  },
  armor: {
    name: `批次18冒烟防具-${RUN}`,
    typeLabel: '防具',
    armorPartLabel: '头部',
    volume: 1,
    stackable: false
  },
  backpack: {
    name: `批次18冒烟背包-${RUN}`,
    typeLabel: '背包',
    volume: 1,
    capacity: 10,
    stackable: false
  },
  consumable: {
    name: `批次18冒烟消耗品-${RUN}`,
    typeLabel: '消耗品',
    volume: 4,
    stackable: true
  }
}

/** 和上面背包的 `capacity` 必须同值：后面 40014 的算术全靠它。 */
const B18_BACKPACK_CAPACITY = 10

/**
 * （契约 §53.3 / §53.5 / §53.7 第 31 条）：**店家自己**在「物品定义」页新建的那一件。
 *
 * 名字带 `RUN` 后缀（与 `B18_ITEMS` 同一惯例）：每轮都真的走一遍「店家界面新建」，不会复用旧行。
 * 选「材料」类型：表单无部位 / 容量必填项，最省事，也不参与后面 NPC 物品链路的算术。
 * 第 80 条用它验「店家改自己的 200 / 管理员改店家的 200」。
 */
const B48_SHOP_ITEM = {
  name: `批次48冒烟店家物品-${RUN}`,
  typeLabel: '材料',
  volume: 1,
  stackable: false
}

/**
 * 第 80 条 / 第 82 条复用的固定演示名（契约 §53.6）：**不要改名**（演示种子按名幂等）。
 */
const B48_DEMO_CAMPAIGN_NAME = '迷雾灯塔·在途团'

/** 在 `target`（page）里登一个账号，停在主界面。 */
async function loginOn(target, loginName, password) {
  await target.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
  const inputs = target.locator('input')
  await inputs.nth(0).fill(loginName)
  await inputs.nth(1).fill(password)
  await target.getByRole('button', { name: '登录' }).click()
  await target.waitForSelector('.el-menu', { timeout: 15000 })
}

/**
 * 等「当前没有任何可见的 `el-select` 下拉」这个条件成立（最多等 `timeout` 毫秒，超时**不抛**）。
 *
 * 为什么必须有它（独立验证的 P1，见 `docs/批次文档/批次20-验证报告.md` §5）：
 * Element Plus 关闭旧下拉有约 200ms 的 **leave 过渡**；过渡期内旧下拉仍然有**非零高度的盒子**
 * （实测高度从 110px 收缩到 0），Playwright 的 `:visible` 会把它算成可见，而 DOM 顺序上旧下拉在**前**。
 * 于是「点开新下拉后取第一个可见下拉」会拿到上一个 select 的选项。
 * 打开下一个下拉前先把这个条件等成立，后面「恰好一个可见下拉」的降级判据才有确定性。
 */
async function waitForNoVisibleDropdown(target, timeout = 3000) {
  await target
    .waitForFunction(
      () => {
        const isVisible = (el) => {
          const rect = el.getBoundingClientRect()
          return rect.width > 0 && rect.height > 0
        }
        return !Array.from(document.querySelectorAll('.el-select-dropdown')).some(isVisible)
      },
      null,
      { timeout }
    )
    .catch(() => {})
}

/**
 * 点开 `selectLocator` 这个 `el-select`，返回**它自己的**下拉（`.el-select-dropdown` 定位器）。
 *
 * 根因与修法（P1）：旧实现用 `.el-select-dropdown:visible`.first **按位置猜**「第几个
 * 可见下拉」，在上一个下拉的 leave 过渡期里会猜错。这里改成**按 ARIA 绑定认人**：
 * Element Plus 给每个 select 的 combobox 输入框渲染 `aria-controls=<contentId>`，而下拉内部那个
 * 滚动容器（`role="listbox"`）的 id 就是同一个 contentId（每个 option 的 id 是 `${contentId}-索引`），
 * 所以 `#contentId` 最近的 `.el-select-dropdown` 祖先必然属于**被点的这个** select。
 * 这样不管页面上同时有几个可见/收缩中的下拉，读到的都只是这个 select 自己的选项。
 *
 * 降级：万一这个 DOM 版本没有 aria 绑定，就退回「打开前已确认 0 个可见下拉 → 打开后恰好 1 个」，
 * 仍然是等**条件成立**，不是固定 sleep。
 */
async function openSelectOwnDropdown(target, selectLocator) {
  // ① 先把上一个下拉的 leave 过渡等完（否则降级判据「恰好 1 个可见」会被旧下拉污染）。
  await waitForNoVisibleDropdown(target)
  await selectLocator.click()

  // ② 从被点的这个 select 自己的 combobox 输入框读 `aria-controls`，拿到它自己下拉的 contentId。
  //    只认「能解析回 .el-select-dropdown 的那个 id」：避免误拿这个 select 里别的组件的 aria 关联
  //    （拿不到就返回 null，走下面的降级分支，不会带着一个解不开的 id 干等）。
  const contentId = await selectLocator.evaluate((el) => {
    const root = el.closest('.el-select') ?? el
    const nodes = [root, ...Array.from(root.querySelectorAll('[aria-controls]'))]
    const ids = nodes.map((node) => node.getAttribute('aria-controls')).filter(Boolean)
    for (const id of ids) {
      const content = document.getElementById(id)
      if (content && content.closest('.el-select-dropdown')) {
        return id
      }
    }
    return null
  })

  if (contentId) {
    const ownDropdown = target
      .locator('.el-select-dropdown')
      .filter({ has: target.locator(`[id="${contentId}"]`) })
      .first()
    // 等「这个下拉真的打开」这个条件成立：用几何盒判可见（`getBoundingClientRect` 非零），
    // 不靠 DOM 里有没有元素——关闭中的下拉元素一直留在 DOM 里，只是高度在收缩。
    await target.waitForFunction(
      (id) => {
        const content = document.getElementById(id)
        const dropdown = content ? content.closest('.el-select-dropdown') : null
        if (!dropdown) {
          return false
        }
        const rect = dropdown.getBoundingClientRect()
        return rect.width > 0 && rect.height > 0
      },
      contentId,
      { timeout: 15000 }
    )
    return ownDropdown
  }

  // ③ 降级：没有 aria 绑定可用时，只认「恰好一个可见下拉」（打开前已把旧下拉等干净了）。
  await target.waitForFunction(
    () => {
      const visible = Array.from(document.querySelectorAll('.el-select-dropdown')).filter((el) => {
        const rect = el.getBoundingClientRect()
        return rect.width > 0 && rect.height > 0
      })
      return visible.length === 1
    },
    null,
    { timeout: 15000 }
  )
  return target.locator('.el-select-dropdown:visible').first()
}

/**
 * 点开一个 `el-select`（用 `selectLocator` 定位）并按 option 的**可见文案**选一项。
 * 不按 `value` 选：Element Plus 的 `<li>` 不带 `value` 属性（见 `pickDropdownItemByText` 的说明）。
 * 下拉用 `openSelectOwnDropdown` **绑到这个 select 自己**，不按「第几个可见下拉」猜（P1）。
 * 末尾那次 `Escape` 与既有 `createCampaign` 的写法一致：收掉下拉，不会关掉外层弹窗。
 */
async function pickSelectByText(target, selectLocator, optionText) {
  const ownDropdown = await openSelectOwnDropdown(target, selectLocator)
  await pickDropdownItemByText(target, optionText, ownDropdown)
  await selectLocator.press('Escape')
}

/**
 * 打开下拉、读全部 option 文案、再收起来（用于断言「槽位下拉按类型过滤」）。
 * 与 `pickSelectByText` 同一条纪律：读的是**被点的这个 select 自己的**下拉（P1）。
 */
async function selectOptionTexts(target, selectLocator) {
  const ownDropdown = await openSelectOwnDropdown(target, selectLocator)
  await ownDropdown.waitFor({ state: 'visible', timeout: 15000 })
  const texts = await ownDropdown.getByRole('option').allInnerTexts()
  await selectLocator.press('Escape')
  return texts.map((t) => t.trim()).filter((t) => t !== '')
}

/**
 * 在管理员物品页用界面**新建**一件物品（契约 §26.2 的字段都走一遍）。
 *
 * `spec.expectArmorPartBlocked`：创的是防具时，先在**不选部位**的情况下点提交，
 * 断言前端把它拦下且弹窗还在（镜像 §26.2「防具必须有部位」）。
 */
async function createItemViaUi(adminPage, spec) {
  await adminPage.locator('[data-testid="item-create-button"]').click()
  const dialog = adminPage.locator('.el-dialog').filter({ hasText: '新建物品' }).first()
  await dialog.waitFor({ state: 'visible', timeout: 15000 })

  await dialog.locator('[data-testid="item-name-input"]').fill(spec.name)
  await pickSelectByText(adminPage, dialog.locator('[data-testid="item-type-select"]'), spec.typeLabel)

  if (spec.expectArmorPartBlocked) {
    await dialog.locator('[data-testid="item-submit"]').click()
    const formError = dialog.locator('[data-testid="item-form-error"]')
    await formError.waitFor({ state: 'visible', timeout: 8000 }).catch(() => {})
    must(
      await formError.isVisible(),
      '防具没选部位时前端必须拦下提交（镜像契约 §26.2「armorPart 仅防具必填」）——现在看不到拦截提示'
    )
    const blockedText = (await formError.innerText()).trim()
    must(blockedText.includes('部位'), `拦截文案应提到「部位」：实际「${blockedText}」`)
    must(await dialog.isVisible(), '被前端拦下时建物品弹窗必须还在（说明请求没发出去）')
  }

  if (spec.armorPartLabel) {
    await pickSelectByText(adminPage, dialog.locator('[data-testid="item-armor-part-select"]'), spec.armorPartLabel)
  }

  await typeInto(dialog.locator('[data-testid="item-volume-input"] input'), String(spec.volume))
  if (spec.capacity !== undefined) {
    await typeInto(dialog.locator('[data-testid="item-capacity-input"] input'), String(spec.capacity))
  }
  if (spec.stackable) {
    await dialog.locator('[data-testid="item-stackable-switch"]').click()
  }
  if (spec.effectAttrLabel) {
    await dialog.locator('[data-testid="item-effect-add"]').click()
    await pickSelectByText(adminPage, dialog.locator('[data-testid="item-effect-attr"]').first(), spec.effectAttrLabel)
    await typeInto(dialog.locator('[data-testid="item-effect-value"] input').first(), String(spec.effectValue))
  }

  await dialog.locator('[data-testid="item-submit"]').click()
  await dialog.waitFor({ state: 'hidden', timeout: 15000 })
  await waitForRowText(adminPage, spec.name)
}

/**
 * 角色物品列表的读法（形状与后端 `ItemDtos.CharacterItemsView` 一致：
 * `{ backpackCapacity, looseVolume, items }`；行内**摊平**物品定义字段，不是嵌套 `item` 对象）。
 * `backpackCapacity` 在没有装备背包时是 `null`（不是 0）；持有列表**只含 HELD 行**。
 */
function charItemsOf(probeBody) {
  const data = probeBody?.data ?? {}
  return {
    rows: data.items ?? [],
    backpackCapacity: data.backpackCapacity ?? null,
    looseVolume: data.looseVolume ?? 0
  }
}

// ---- 判据 31：批次 18 物品与装备 + 批次 48 物品定义下放店家（§26 / §53）----
await check('批次18+48：管理员建物品 → 店家可进物品页 / 可新建自己的物品 / 他人的行无按钮 / 玩家仍被挡 → NPC 背包 40013 / 40011 / 40923 / 40014 / 移除清槽（§26 / §53）', async () => {
  const shopPageErrorsBefore = pageErrors.length

  // ---------- ① 管理员：菜单入口 + 界面建 4 件物品 ----------
  const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const adminPage = await adminContext.newPage()
  const adminErrors = []
  adminPage.on('pageerror', (e) => adminErrors.push(e.message))
  let b18ItemIds = {}
  try {
    await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)

    const menuText = await adminPage.locator('.el-menu').innerText()
    must(menuText.includes('物品定义'), `管理员菜单里应有「物品定义」入口：实际菜单 ${JSON.stringify(menuText)}`)
    must(menuText.includes('账号管理'), '管理员菜单里仍应有「账号管理」（既有入口不能丢）')

    // 从菜单进物品页（顺带验路由能通、菜单高亮得起来）
    await adminPage.getByRole('menuitem', { name: '物品定义' }).click()
    await adminPage.waitForURL(/\/items$/, { timeout: 15000 })
    await adminPage.locator('[data-testid="item-create-button"]').waitFor({ state: 'visible', timeout: 15000 })

    // 已有同名物品就复用（RUN 后缀保证本轮唯一，所以正常情况下总是走新建分支）
    const existing = await apiProbe(adminPage, '/api/items', 'GET')
    const existingNames = new Set(((existing.body?.data ?? []) || []).map((it) => it.itemName))

    for (const [key, spec] of Object.entries(B18_ITEMS)) {
      if (existingNames.has(spec.name)) {
        continue
      }
      await createItemViaUi(adminPage, { ...spec, expectArmorPartBlocked: key === 'armor' })
    }

    // 4 行都在列表里（默认只列启用项）
    for (const spec of Object.values(B18_ITEMS)) {
      await waitForRowText(adminPage, spec.name)
    }

    // 接口回读定义，核对「前端表单 → 契约字段」的映射（尤其两个"仅某类型"的字段必须为 null）
    const listAfterCreate = await apiProbe(adminPage, '/api/items', 'GET')
    const itemByName = new Map(((listAfterCreate.body?.data ?? []) || []).map((it) => [it.itemName, it]))
    for (const spec of Object.values(B18_ITEMS)) {
      must(itemByName.has(spec.name), `建完后 ${spec.name} 应出现在 GET /api/items 里（默认只返回启用项）`)
    }
    b18ItemIds = {
      weapon: itemByName.get(B18_ITEMS.weapon.name).itemId,
      armor: itemByName.get(B18_ITEMS.armor.name).itemId,
      backpack: itemByName.get(B18_ITEMS.backpack.name).itemId,
      consumable: itemByName.get(B18_ITEMS.consumable.name).itemId
    }

    const weaponDetail = await apiProbe(adminPage, `/api/items/${b18ItemIds.weapon}`, 'GET')
    const weaponData = weaponDetail.body?.data ?? {}
    must(weaponDetail.status === 200, `GET 物品详情应 200：实际 ${weaponDetail.status}`)
    must(weaponData.itemType === 'WEAPON', `武器 itemType 应为 WEAPON：实际 ${weaponData.itemType}`)
    must(
      weaponData.armorPart === null,
      `武器 armorPart 必须为 null（§26.2：其它类型必须为空）：实际 ${JSON.stringify(weaponData.armorPart)}`
    )
    must(
      weaponData.capacity === null,
      `武器 capacity 必须为 null（§26.2）：实际 ${JSON.stringify(weaponData.capacity)}`
    )
    must(weaponData.volume === 2, `武器 volume 应为 2：实际 ${weaponData.volume}`)
    must(Array.isArray(weaponData.effects), '武器详情响应必须带 effects 数组（§26.2）')
    must(
      weaponData.effects.some((e) => e.attrCode === 'STRENGTH' && e.numValue === 2),
      `武器的数值效果应写进 effects（CHAR_ATTR.STRENGTH = 2）：实际 ${JSON.stringify(weaponData.effects)}`
    )

    const armorDetail = await apiProbe(adminPage, `/api/items/${b18ItemIds.armor}`, 'GET')
    must(
      armorDetail.body?.data?.itemType === 'ARMOR' && armorDetail.body?.data?.armorPart === 'HEAD',
      `防具应为 ARMOR / armorPart=HEAD：实际 ${JSON.stringify({
        t: armorDetail.body?.data?.itemType,
        p: armorDetail.body?.data?.armorPart
      })}`
    )
    const backpackDetail = await apiProbe(adminPage, `/api/items/${b18ItemIds.backpack}`, 'GET')
    must(
      backpackDetail.body?.data?.itemType === 'BACKPACK' &&
        backpackDetail.body?.data?.capacity === B18_BACKPACK_CAPACITY,
      `背包应为 BACKPACK / capacity=${B18_BACKPACK_CAPACITY}：实际 ${JSON.stringify({
        t: backpackDetail.body?.data?.itemType,
        c: backpackDetail.body?.data?.capacity
      })}`
    )
    const consumableDetail = await apiProbe(adminPage, `/api/items/${b18ItemIds.consumable}`, 'GET')
    must(
      consumableDetail.body?.data?.itemType === 'CONSUMABLE' && consumableDetail.body?.data?.stackable === 1,
      `消耗品应为 CONSUMABLE / stackable=1：实际 ${JSON.stringify({
        t: consumableDetail.body?.data?.itemType,
        s: consumableDetail.body?.data?.stackable
      })}`
    )

    // ---------- ② 编辑：弹窗预填（含 effects）→ 保存 → 接口回读 ----------
    const editWeaponRow = adminPage
      .locator('[data-testid="item-table"] .el-table__row')
      .filter({ hasText: B18_ITEMS.weapon.name })
      .first()
    await editWeaponRow.locator('[data-testid="item-edit"]').click()
    const editDialog = adminPage.locator('.el-dialog').filter({ hasText: '编辑物品' }).first()
    await editDialog.waitFor({ state: 'visible', timeout: 15000 })
    must(
      (await editDialog.locator('[data-testid="item-name-input"]').inputValue()) === B18_ITEMS.weapon.name,
      '编辑弹窗应预填物品名'
    )
    await editDialog.locator('[data-testid="item-effect-attr"]').first().waitFor({ state: 'visible', timeout: 15000 })
    must(
      (await editDialog.innerText()).includes('力量'),
      '编辑弹窗应把已有 effects 的属性文案预填出来（属性取字典 CHAR_ATTR）'
    )
    must(
      (await editDialog.locator('[data-testid="item-effect-value"] input').first().inputValue()) === '2',
      '编辑弹窗应预填效果数值 2'
    )
    const EDITED_DESC = `批次18冒烟描述-${RUN}`
    await editDialog.locator('[data-testid="item-desc-input"]').fill(EDITED_DESC)
    await editDialog.locator('[data-testid="item-submit"]').click()
    await editDialog.waitFor({ state: 'hidden', timeout: 15000 })
    const weaponAfterEdit = await apiProbe(adminPage, `/api/items/${b18ItemIds.weapon}`, 'GET')
    must(
      weaponAfterEdit.body?.data?.itemDesc === EDITED_DESC,
      `编辑保存后 itemDesc 应为「${EDITED_DESC}」：实际 ${JSON.stringify(weaponAfterEdit.body?.data?.itemDesc)}`
    )

    // ---------- ③ 启停：停用 → 默认列表里消失 → 切「看停用」能看到 → 再启用 ----------
    const disableConsumableRow = adminPage
      .locator('[data-testid="item-table"] .el-table__row')
      .filter({ hasText: B18_ITEMS.consumable.name })
      .first()
    await disableConsumableRow.locator('[data-testid="item-disable"]').click()
    await adminPage.locator('.el-message-box').getByRole('button', { name: '确认停用' }).click()
    await adminPage.waitForFunction(
      (name) =>
        !Array.from(document.querySelectorAll('[data-testid="item-table"] .el-table__row')).some((r) =>
          (r.textContent ?? '').includes(name)
        ),
      B18_ITEMS.consumable.name,
      { timeout: 15000 }
    )

    await pickSelectByText(adminPage, adminPage.locator('[data-testid="item-filter-status"]'), '看停用')
    await waitForRowText(adminPage, B18_ITEMS.consumable.name)
    const disabledConsumableRow = adminPage
      .locator('[data-testid="item-table"] .el-table__row')
      .filter({ hasText: B18_ITEMS.consumable.name })
      .first()
    must(
      ((await disabledConsumableRow.locator('[data-testid="item-status"]').innerText()) ?? '').trim() === '停用',
      '「看停用」筛选下消耗品状态应显示「停用」'
    )

    await disabledConsumableRow.locator('[data-testid="item-enable"]').click()
    await adminPage.locator('.el-message-box').getByRole('button', { name: '确认启用' }).click()
    await adminPage.waitForFunction(
      (name) =>
        !Array.from(document.querySelectorAll('[data-testid="item-table"] .el-table__row')).some((r) =>
          (r.textContent ?? '').includes(name)
        ),
      B18_ITEMS.consumable.name,
      { timeout: 15000 }
    )
    // 切回「只看启用（默认）」：消耗品又出现，状态是启用
    await pickSelectByText(adminPage, adminPage.locator('[data-testid="item-filter-status"]'), '只看启用（默认）')
    await waitForRowText(adminPage, B18_ITEMS.consumable.name)
    const enabledConsumableRow = adminPage
      .locator('[data-testid="item-table"] .el-table__row')
      .filter({ hasText: B18_ITEMS.consumable.name })
      .first()
    must(
      ((await enabledConsumableRow.locator('[data-testid="item-status"]').innerText()) ?? '').trim() === '启用',
      '启用后状态应显示「启用」'
    )

    await adminPage.screenshot({ path: path.join(OUT, '31-items-admin.png') })
    must(adminErrors.length === 0, `物品定义页不该有未捕获异常：${adminErrors.join(' | ')}`)
  } finally {
    await adminContext.close()
  }

  // ---------- ④ 店家：可进物品页、可新建自己的物品；他人的行无维护按钮；玩家仍被挡回（§53.7）----------
  // 批次 48 把原判据「店家敲 /items 被 adminOnly 挡回、菜单里没有物品定义」**整条作废**：
  // 物品定义下放给店家（`/items` 路由改 `shopOnly`、菜单 audience 改 `shop`），写权限按创建者归属收窄。
  await ensureShopSession()
  const shopMenuText = await page.locator('.el-menu').innerText()
  must(
    shopMenuText.includes('物品定义'),
    `店家菜单里应有「物品定义」（批次 48 下放给店家，§53.5）：实际 ${JSON.stringify(shopMenuText)}`
  )
  await page.getByRole('menuitem', { name: '物品定义' }).click()
  await page.waitForURL(/\/items$/, { timeout: 15000 })
  await page.locator('[data-testid="item-table"]').waitFor({ state: 'visible', timeout: 15000 })
  await page.locator('[data-testid="item-create-button"]').waitFor({ state: 'visible', timeout: 15000 })

  // ① 管理员建的物品：店家看得到，但行上**没有**编辑 / 停用 / 启用（归属 = 管理员，§53.5）→ 显示「无权维护」
  await waitForRowText(page, B18_ITEMS.weapon.name)
  const adminItemRow = page
    .locator('[data-testid="item-table"] .el-table__row')
    .filter({ hasText: B18_ITEMS.weapon.name })
    .first()
  must(
    (await adminItemRow.locator('[data-testid="item-no-permission"]').count()) === 1,
    `管理员建的物品行在店家页应显示「无权维护」（批次 48 · §53.5）：行文本 ${JSON.stringify(
      (await adminItemRow.innerText()).replace(/\s+/g, ' ')
    )}`
  )
  must(
    (await adminItemRow.locator('button').count()) === 0,
    `管理员建的物品行对店家不该有任何操作按钮：实际 ${JSON.stringify(
      await adminItemRow.locator('button').allInnerTexts()
    )}`
  )

  // ② 店家新建自己的物品 → 行上有「编辑」「停用」（归属 = 自己）
  await createItemViaUi(page, B48_SHOP_ITEM)
  await waitForRowText(page, B48_SHOP_ITEM.name)
  const shopOwnRow = page
    .locator('[data-testid="item-table"] .el-table__row')
    .filter({ hasText: B48_SHOP_ITEM.name })
    .first()
  must(
    (await shopOwnRow.locator('[data-testid="item-edit"]').count()) === 1,
    '店家自己建的物品行应有「编辑」按钮（`creatorId === 当前userId`，§53.5）'
  )
  must(
    (await shopOwnRow.locator('[data-testid="item-disable"]').count()) === 1,
    '店家自己建的物品行（启用状态）应有「停用」按钮'
  )

  // ③ 归属真值在接口里：店家新建的 `creatorId` = 店家自己的 `userId`（§53.2，服务端按令牌填）
  const shopMeProbe = await apiProbe(page, '/api/users/me', 'GET')
  const shopUserId = shopMeProbe.body?.data?.userId
  must(!!shopUserId, `应能读到店家自己的 userId：${shopMeProbe.status}/${JSON.stringify(shopMeProbe.body)}`)
  const shopItemsProbe = await apiProbe(page, '/api/items', 'GET')
  const shopMadeItem = (shopItemsProbe.body?.data ?? []).find((it) => it.itemName === B48_SHOP_ITEM.name)
  must(!!shopMadeItem?.itemId, `店家新建的物品应出现在 GET /api/items 里：${B48_SHOP_ITEM.name}`)
  must(
    shopMadeItem.creatorId === shopUserId,
    `店家新建的物品 creatorId 应 = 店家 userId（§53.3）：实际 ${JSON.stringify(
      shopMadeItem.creatorId
    )}，期望 ${shopUserId}`
  )

  // ④ 玩家敲 /items 仍被守卫挡回玩家首页（只放开到店家；用独立 context，不污染主 context 的店家会话）
  const b48PlayerContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const b48PlayerPage = await b48PlayerContext.newPage()
  try {
    await loginOn(b48PlayerPage, PLAYER_USER, PLAYER_USER_PASSWORD)
    const playerMenuText = await b48PlayerPage.locator('.el-menu').innerText()
    must(
      !playerMenuText.includes('物品定义'),
      `玩家菜单里不该有「物品定义」（店家 / 管理员专属，§53.5）：实际 ${JSON.stringify(playerMenuText)}`
    )
    await b48PlayerPage.goto(`${BASE}/items`, { waitUntil: 'domcontentloaded' })
    await b48PlayerPage.waitForFunction(() => location.pathname === '/my-characters', null, { timeout: 15000 })
    must(
      new URL(b48PlayerPage.url()).pathname === '/my-characters',
      `玩家敲 /items 应被路由守卫挡回玩家首页 /my-characters：实际 ${b48PlayerPage.url()}`
    )
  } finally {
    await b48PlayerContext.close()
  }

  // 回到店家物品页（上面玩家 context 是独立的，主 page 仍停在 /items；这里只截图留证）
  await page.screenshot({ path: path.join(OUT, '31-items-shop.png') })

  // ---------- ⑤ 店家建 NPC 卡（带物品面板）----------
  const npcName = `批次18冒烟NPC-${RUN}`
  const npcCharacterId = await createAndEnableNpc(npcName)
  await page.locator('[data-testid="npc-items-panel"]').waitFor({ state: 'visible', timeout: 15000 })
  await page.waitForSelector('[data-testid="npc-items-summary"]', { timeout: 15000 })
  const npcItemsPath = `/api/characters/${npcCharacterId}/items`
  const readNpcItems = async () => charItemsOf((await apiProbe(page, npcItemsPath, 'GET')).body)

  const npcRows = () => page.locator('.npc-items-row')
  const npcRowsNamed = (name) => npcRows().filter({ hasText: name })
  const npcCapacityText = async () => ((await page.locator('[data-testid="npc-items-capacity"]').innerText()) ?? '').trim()
  const npcUsedText = async () => ((await page.locator('[data-testid="npc-items-used"]').innerText()) ?? '').trim()

  const pickNpcItem = async (itemName) => {
    await pickSelectByText(page, page.locator('[data-testid="npc-items-add-select"]'), itemName)
  }
  const clickAdd = async () => {
    await page.locator('[data-testid="npc-items-add-button"]').click()
  }
  const addNpcItem = async (itemName, quantity = 1) => {
    await pickNpcItem(itemName)
    if (quantity !== 1) {
      await typeInto(page.locator('[data-testid="npc-items-qty"] input'), String(quantity))
    }
    const before = await npcRows().count()
    await clickAdd()
    // 成功 = 行数变多（失败时行数不变、错误条出现，由调用方自己断言）
    await page
      .waitForFunction((n) => document.querySelectorAll('.npc-items-row').length > n, before, { timeout: 15000 })
      .catch(async () => {
        const err = await page
          .locator('[data-testid="npc-items-error"]')
          .innerText()
          .catch(() => '（没有错误条）')
        throw new Error(`加物品「${itemName}」没有新增行；面板错误：${err}`)
      })
  }
  const openEquipDialog = async (rowLocator) => {
    await rowLocator.locator('[data-testid="npc-items-equip"]').click()
    const dialog = page.locator('.el-dialog').filter({ hasText: '装备「' }).first()
    await dialog.waitFor({ state: 'visible', timeout: 15000 })
    return dialog
  }

  // 初始：没有背包 → 容量 0（接口给 null，面板按 0 显示）
  must((await npcCapacityText()) === '0', `新 NPC 没有背包，汇总「背包容量」应为 0：实际「${await npcCapacityText()}」`)

  // ---------- ⑥ 无背包散放非背包物品 → 40013（界面显示后端错误码文案）----------
  await pickNpcItem(B18_ITEMS.weapon.name)
  await clickAdd()
  const noPackErr = page.locator('[data-testid="npc-items-error"]')
  await noPackErr.waitFor({ state: 'visible', timeout: 15000 })
  const noPackErrText = (await noPackErr.innerText()).trim()
  must(/40013/.test(noPackErrText), `未装备背包就散放武器必须被后端拒 40013，界面要显示出来：实际「${noPackErrText}」`)
  must(/背包/.test(noPackErrText), `40013 的界面文案应说清「背包」：实际「${noPackErrText}」`)
  must((await npcRows().count()) === 0, '40013 被拒后不该留下任何持有行')

  // ---------- ⑦ 加背包（背包类豁免）→ 装备背包 → 容量变 10 ----------
  await addNpcItem(B18_ITEMS.backpack.name)
  must((await npcCapacityText()) === '0', '背包只是散放、还没装备时，可用容量应仍是 0（接口那个值是 null）')
  const backpackRow = npcRowsNamed(B18_ITEMS.backpack.name).first()
  must(
    ((await backpackRow.locator('[data-testid="npc-items-slot"]').innerText()) ?? '').trim() === '散放',
    '新加的背包应处于「散放」状态（新加的行一律散放）'
  )
  const backpackEquipDialog = await openEquipDialog(backpackRow)
  // 槽位下拉按物品类型过滤：背包只能装背包槽（唯一一项）
  const backpackSlotOptions = await selectOptionTexts(
    page,
    backpackEquipDialog.locator('[data-testid="npc-items-slot-select"]')
  )
  must(
    backpackSlotOptions.length === 1 && backpackSlotOptions[0] === '背包',
    `背包的装备槽下拉只应有「背包」一项：实际 ${JSON.stringify(backpackSlotOptions)}`
  )
  await pickSelectByText(page, backpackEquipDialog.locator('[data-testid="npc-items-slot-select"]'), '背包')
  await backpackEquipDialog.locator('[data-testid="npc-items-equip-submit"]').click()
  await backpackEquipDialog.waitFor({ state: 'hidden', timeout: 15000 })
  await page.waitForFunction(
    (expected) => document.querySelector('[data-testid="npc-items-capacity"]')?.textContent?.trim() === expected,
    String(B18_BACKPACK_CAPACITY),
    { timeout: 15000 }
  )
  must((await npcCapacityText()) === String(B18_BACKPACK_CAPACITY), `装备背包后汇总容量应为 ${B18_BACKPACK_CAPACITY}`)
  must((await npcUsedText()) === '0', '装备背包后散放体积应为 0（背包自己不算散放）')

  // ---------- ⑧ 加武器 ×2 + 防具 → 装备第一把武器到左手 ----------
  await addNpcItem(B18_ITEMS.weapon.name)
  await addNpcItem(B18_ITEMS.weapon.name)
  await addNpcItem(B18_ITEMS.armor.name)
  must((await npcRows().count()) === 4, `此时应有 4 行（背包/武器×2/防具）：实际 ${await npcRows().count()}`)
  must((await npcUsedText()) === '5', `散放体积应为 2+2+1=5：实际「${await npcUsedText()}」`)

  const firstWeaponRow = npcRowsNamed(B18_ITEMS.weapon.name)
    .filter({ has: page.locator('[data-testid="npc-items-equip"]') })
    .first()
  const weaponEquipDialog = await openEquipDialog(firstWeaponRow)
  const weaponSlotOptions = await selectOptionTexts(
    page,
    weaponEquipDialog.locator('[data-testid="npc-items-slot-select"]')
  )
  must(
    JSON.stringify(weaponSlotOptions) === JSON.stringify(['左手武器', '右手武器']),
    `武器的装备槽下拉应只有左右手两项：实际 ${JSON.stringify(weaponSlotOptions)}`
  )
  await pickSelectByText(page, weaponEquipDialog.locator('[data-testid="npc-items-slot-select"]'), '左手武器')
  await weaponEquipDialog.locator('[data-testid="npc-items-equip-submit"]').click()
  await weaponEquipDialog.waitFor({ state: 'hidden', timeout: 15000 })
  await npcRows()
    .filter({ hasText: B18_ITEMS.weapon.name })
    .filter({ has: page.locator('[data-testid="npc-items-unequip"]') })
    .first()
    .waitFor({ state: 'visible', timeout: 15000 })
  must((await npcUsedText()) === '3', `装备一件武器后散放体积应为 1+2=3：实际「${await npcUsedText()}」`)

  // ---------- ⑨ 同槽重复 → 40923（第二把武器再装左手；弹窗里显示后端文案）----------
  const secondWeaponRow = npcRowsNamed(B18_ITEMS.weapon.name)
    .filter({ has: page.locator('[data-testid="npc-items-equip"]') })
    .first()
  const dupDialog = await openEquipDialog(secondWeaponRow)
  await pickSelectByText(page, dupDialog.locator('[data-testid="npc-items-slot-select"]'), '左手武器')
  await dupDialog.locator('[data-testid="npc-items-equip-submit"]').click()
  const dupError = dupDialog.locator('[data-testid="npc-items-equip-error"]')
  await dupError.waitFor({ state: 'visible', timeout: 15000 })
  const dupErrorText = (await dupError.innerText()).trim()
  must(/40923/.test(dupErrorText), `同槽重复必须被后端拒 40923，弹窗里要显示出来：实际「${dupErrorText}」`)
  must(/槽/.test(dupErrorText), `40923 的界面文案应说清「装备槽」：实际「${dupErrorText}」`)
  await dupDialog.getByRole('button', { name: '取消' }).click()
  await dupDialog.waitFor({ state: 'hidden', timeout: 15000 })

  // ---------- ⑩ 槽位不匹配 40011：界面点不出（下拉只给匹配项），直打接口验后端最终防线 ----------
  const armorRow = npcRowsNamed(B18_ITEMS.armor.name).first()
  const armorDialog = await openEquipDialog(armorRow)
  const armorSlotOptions = await selectOptionTexts(page, armorDialog.locator('[data-testid="npc-items-slot-select"]'))
  must(
    JSON.stringify(armorSlotOptions) === JSON.stringify(['头部防具']),
    `部位=头部的防具，装备槽下拉只应有「头部防具」：实际 ${JSON.stringify(armorSlotOptions)}`
  )
  await armorDialog.getByRole('button', { name: '取消' }).click()
  await armorDialog.waitFor({ state: 'hidden', timeout: 15000 })

  const itemsBeforeProbe = await readNpcItems()
  const armorStored = itemsBeforeProbe.rows.find((r) => r.itemId === b18ItemIds.armor)
  must(!!armorStored && !!armorStored.characterItemId, '接口里应能读到防具这一行（为了拿到 characterItemId 直打装备）')
  const wrongSlot = await apiProbe(page, `${npcItemsPath}/${armorStored.characterItemId}/equip`, 'POST', {
    equipSlot: 'LEFT_HAND'
  })
  must(
    wrongSlot.status === 400 && wrongSlot.body?.code === 40011,
    `防具装左手槽必须被后端拒 400/40011：实际 ${wrongSlot.status}/${wrongSlot.body?.code}（${wrongSlot.body?.message}）`
  )

  // ---------- ⑪ 超容量 → 40014（消耗品 3 件 × 体积 4 = 12 > 剩余容量 7）----------
  await pickNpcItem(B18_ITEMS.consumable.name)
  await typeInto(page.locator('[data-testid="npc-items-qty"] input'), '3')
  await clickAdd()
  const overErr = page.locator('[data-testid="npc-items-error"]')
  await overErr.waitFor({ state: 'visible', timeout: 15000 })
  const overErrText = (await overErr.innerText()).trim()
  must(/40014/.test(overErrText), `散放体积超过背包容量必须被拒 40014，界面要显示出来：实际「${overErrText}」`)
  must(/容量/.test(overErrText), `40014 的界面文案应说清「容量」：实际「${overErrText}」`)

  // 改 1 件就能放下（剩余容量 10-3=7 ≥ 4），再验一次成功路径
  await typeInto(page.locator('[data-testid="npc-items-qty"] input'), '1')
  await clickAdd()
  await npcRowsNamed(B18_ITEMS.consumable.name).first().waitFor({ state: 'visible', timeout: 15000 })
  must((await npcUsedText()) === '7', `加 1 件消耗品后散放体积应为 3+4=7：实际「${await npcUsedText()}」`)

  // ---------- ⑫ 移除已装备的武器 → 槽位空出 ----------
  const equippedWeaponRow = npcRowsNamed(B18_ITEMS.weapon.name)
    .filter({ has: page.locator('[data-testid="npc-items-unequip"]') })
    .first()
  const beforeRemove = await readNpcItems()
  const equippedWeaponStored = beforeRemove.rows.find(
    (r) => r.itemName === B18_ITEMS.weapon.name && r.equipSlot === 'LEFT_HAND'
  )
  must(!!equippedWeaponStored, '接口里应有一行「左手武器」的武器（前置不成立）')
  await equippedWeaponRow.locator('[data-testid="npc-items-remove"]').click()
  await page.locator('.el-message-box').getByRole('button', { name: '确认移除' }).click()
  // 接口断言里**只看得到「持有中」的行**（GET 的持有列表按 `status = HELD` 过滤），
  // 所以「已移除」观察不到状态值，只能观察两件行为事实：
  //   ① 这一行不再出现在持有列表里；② 左手槽没有「持有中」的行占着 —— 即槽位真的腾出来了。
  const removedId = equippedWeaponStored.characterItemId
  const deadline = Date.now() + 15000
  let afterRemove = await readNpcItems()
  for (;;) {
    const stillHeld = afterRemove.rows.some((r) => r.characterItemId === removedId)
    const leftHandTaken = afterRemove.rows.some((r) => r.equipSlot === 'LEFT_HAND' && r.status === 'HELD')
    if (!stillHeld && !leftHandTaken) {
      break
    }
    if (Date.now() > deadline) {
      throw new Error(
        `移除已装备武器后：该行应不在持有列表里且左手槽应空出；实际 ${JSON.stringify(
          afterRemove.rows.map((r) => ({ id: r.characterItemId, n: r.itemName, s: r.status, e: r.equipSlot }))
        )}`
      )
    }
    await page.waitForTimeout(200)
    afterRemove = await readNpcItems()
  }
  must(
    !afterRemove.rows.some((r) => r.equipSlot === 'LEFT_HAND' && r.status === 'HELD'),
    `移除后左手槽必须空出来（不能还有 HELD 行占着）：实际 ${JSON.stringify(
      afterRemove.rows.map((r) => ({ n: r.itemName, s: r.status, e: r.equipSlot }))
    )}`
  )
  // 移除的是**装备中的**武器：它本来就不算散放，所以散放体积不变（武器 2 + 防具 1 + 消耗品 4 = 7）
  must((await npcUsedText()) === '7', `移除装备后散放体积仍应为 2+1+4=7：实际「${await npcUsedText()}」`)

  // 界面侧：剩下的那把武器能装进左槽 → 证明槽位真的腾出来了（不是只把行藏起来）
  const remainingWeaponRow = npcRowsNamed(B18_ITEMS.weapon.name)
    .filter({ has: page.locator('[data-testid="npc-items-equip"]') })
    .first()
  const reuseDialog = await openEquipDialog(remainingWeaponRow)
  await pickSelectByText(page, reuseDialog.locator('[data-testid="npc-items-slot-select"]'), '左手武器')
  await reuseDialog.locator('[data-testid="npc-items-equip-submit"]').click()
  await reuseDialog.waitFor({ state: 'hidden', timeout: 15000 })
  await npcRows()
    .filter({ hasText: B18_ITEMS.weapon.name })
    .filter({ has: page.locator('[data-testid="npc-items-unequip"]') })
    .first()
    .waitFor({ state: 'visible', timeout: 15000 })
  const finalItems = await readNpcItems()
  must(
    finalItems.rows.some(
      (r) => r.equipSlot === 'LEFT_HAND' && r.status === 'HELD' && r.itemName === B18_ITEMS.weapon.name
    ),
    '移除清槽后，第二把武器应能装上左手槽（证明槽位空出）'
  )
  must(
    finalItems.backpackCapacity === B18_BACKPACK_CAPACITY,
    `汇总背包容量应为 ${B18_BACKPACK_CAPACITY}：实际 ${finalItems.backpackCapacity}`
  )
  must(finalItems.looseVolume === 5, `汇总散放体积应为 5（防具 1 + 消耗品 4）：实际 ${finalItems.looseVolume}`)
  must((await npcCapacityText()) === String(B18_BACKPACK_CAPACITY), '界面汇总容量应与接口一致')
  must((await npcUsedText()) === '5', '界面汇总已用体积应与接口一致')

  await page.screenshot({ path: path.join(OUT, '31-npc-items.png') })
  const shopErrors = pageErrors.slice(shopPageErrorsBefore)
  must(shopErrors.length === 0, `物品面板这条链路不该有未捕获异常：${shopErrors.join(' | ')}`)
})

// =====================================================================================
// （契约 §31.4 / §31.5 / §31.8）：仓库引入后的**玩家卡物品链路**（第 32 条改造）
//
// 为什么必须改造：批次 19 那条走的是「玩家卡按 itemId 直接加物品」；此后起
// `POST /api/characters/{id}/items` 对**玩家卡**一律 `40000`（§31.5：玩家卡物品只能从
// 本人仓库取出），旧流程必红。新流程逐条对应契约 §31.8 的原文：
//   发放背包 / 武器 → 玩家在 `/my-warehouse` 看到 → 取出到卡并装备 →
//   移除已装备物品**回仓库**且槽位空出 → 重开面板仍正确。
//
// 玩家账号在本条**现注册**（`b24RegisterPlayer`）：仓库是「每玩家一个」，用演示账号会吃到
// 历史运行留下的容量 / 物品，判据就不确定了。发放走店家令牌直调
// `POST /api/warehouse/{userId}/items`——发放**弹窗**本身由第 43 条验（同一批接口），
// 本条聚焦玩家侧界面链路（仓库页 + 取出弹窗 + 玩家卡物品面板）。
// =====================================================================================

/** 演示道具名（`DemoDataSeeder` §26.6 按名幂等，名字稳定：背包容量 20 / 武器体积 2 / 药水可堆叠）。 */
const B24_DEMO_BACKPACK = '演示·行囊'
const B24_DEMO_WEAPON = '演示·铁剑'
const B24_DEMO_CONSUMABLE = '演示·治疗药水'
/** 演示组（注册必填 `groupId`，§29.3）；演示店家 `demo_shop` 与注册玩家同组，组闸才过得去。 */
const B24_DEMO_GROUP = '演示店家组'
const B24_PLAYER_PASSWORD = 'Demo12345'
/** 三条判据各用**自己的**新玩家：互不继承仓库状态（容量 / 物品），失败时也不互相污染。 */
const B24_T32_LOGIN = `b24t32player${RUN}`
const B24_T42_LOGIN = `b24t42player${RUN}`
const B24_T43_LOGIN = `b24t43player${RUN}`

/**
 * 注册一个**全新的 PLAYER**（匿名端点，§29.3 的注册必须选启用组）并返回 `UserProfile`。
 * `pageRef` 还没到过本服务时先打开 `/login`，否则页面里的相对路径 fetch 解不出来。
 */
async function b24RegisterPlayer(pageRef, loginName, nickname) {
  if (!/^https?:/.test(pageRef.url())) {
    await pageRef.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
  }
  const groups = await anonymousRequest(pageRef, '/api/shop-groups', 'GET')
  must(groups.body?.code === 0, `匿名读店家组失败：${groups.status}/${JSON.stringify(groups.body)}`)
  const demoGroup = (groups.body.data ?? []).find((g) => g.groupName === B24_DEMO_GROUP)
  must(
    !!demoGroup?.groupId,
    `注册需要启用组「${B24_DEMO_GROUP}」（DemoDataSeeder 幂等建，§29.6）：实际 ${JSON.stringify(
      (groups.body.data ?? []).map((g) => g.groupName)
    )}`
  )
  const reg = await anonymousRequest(pageRef, '/api/auth/register', 'POST', {
    loginName,
    password: B24_PLAYER_PASSWORD,
    groupId: demoGroup.groupId,
    nickname
  })
  must(
    reg.body?.code === 0 && !!reg.body?.data?.userId,
    `注册玩家「${loginName}」失败：${reg.status}/${JSON.stringify(reg.body)}`
  )
  return reg.body.data
}

/** 本人仓库接口读值（形状 §31.4：`{warehouseId, userId, capacity, usedVolume, items[]}`）。 */
function b24WarehouseOf(probeBody) {
  const d = probeBody?.data ?? {}
  return { capacity: d.capacity ?? null, usedVolume: d.usedVolume ?? 0, rows: d.items ?? [] }
}

/** 在仓库行数组里按 `itemId` 找一行（找不到返回 `undefined`）。 */
function b24RowOf(rows, itemId) {
  return rows.find((r) => r.itemId === itemId)
}

/** 店家发放（第 43 条验的是**弹窗**；这里直调同一接口，§31.4 `POST /api/warehouse/{userId}/items`）。 */
async function b24ShopGrant(pageRef, userId, itemId, quantity = 1) {
  const resp = await apiProbe(pageRef, `/api/warehouse/${userId}/items`, 'POST', { itemId, quantity })
  must(
    resp.status === 200 && resp.body?.code === 0,
    `店家发放物品失败（§31.4）：${resp.status}/${JSON.stringify(resp.body)}`
  )
  return resp.body.data
}

/** 打开「我的角色卡」里某张卡的物品弹窗（沿用 `player-items-*` 锚点）。 */
async function b24OpenPlayerItems(playerPage, cardName) {
  await playerPage.goto(`${BASE}/my-characters`, { waitUntil: 'domcontentloaded' })
  await playerPage.waitForSelector('.el-table__row', { timeout: 15000 })
  const cardRow = playerPage.locator('.el-table__row').filter({ hasText: cardName }).first()
  await cardRow.waitFor({ state: 'visible', timeout: 15000 })
  await cardRow.locator('[data-testid="my-card-items-button"]').click()
  const itemsDialog = playerPage.locator('[data-testid="player-items-dialog"]')
  await itemsDialog.waitFor({ state: 'visible', timeout: 15000 })
  const panel = playerPage.locator('[data-testid="player-items-panel"]')
  await panel.waitFor({ state: 'visible', timeout: 15000 })
  await panel.locator('[data-testid="npc-items-summary"]').waitFor({ state: 'visible', timeout: 15000 })
  return { cardRow, itemsDialog, panel }
}

/** 物品面板里点「装备」并按槽位文案选槽（槽位下拉绑到自己的下拉，批次 20 P1 的写法）。 */
async function b24EquipViaUi(playerPage, rowLocator, slotText) {
  await rowLocator.locator('[data-testid="npc-items-equip"]').click()
  const slotSelect = playerPage.locator('[data-testid="npc-items-slot-select"]:visible')
  await slotSelect.waitFor({ state: 'visible', timeout: 15000 })
  // 内层「装备」弹窗是外层物品弹窗的 DOM 后代：按「槽位下拉最近的 div.el-dialog 祖先」精确取内层
  const equipDialog = slotSelect.locator(
    "xpath=ancestor::div[contains(concat(' ', normalize-space(@class), ' '), ' el-dialog ')][1]"
  )
  await slotSelect.click()
  await pickDropdownItemByText(playerPage, slotText)
  await equipDialog.locator('[data-testid="npc-items-equip-submit"]').click()
  await equipDialog.waitFor({ state: 'hidden', timeout: 15000 })
}

/** 仓库页上按物品名取**表格行**（只在 `my-warehouse` 页内用；按钮与物品名在同一行的不同单元格）。 */
function b24WarehouseRow(playerPage, name) {
  return playerPage.locator('.el-table__row').filter({ hasText: name }).first()
}

/** 等仓库页的某个数字到预期值（页面是异步刷新：等条件成立，不用固定 sleep）。 */
async function b24WaitWarehouseNumber(playerPage, testid, expected) {
  await playerPage.waitForFunction(
    ([id, want]) => document.querySelector(`[data-testid="${id}"]`)?.textContent?.trim() === want,
    [testid, String(expected)],
    { timeout: 15000 }
  )
}

/** 物品面板里按行文本取一行。 */
function b24PanelRow(panel, name) {
  return panel.locator('.npc-items-row').filter({ hasText: name }).first()
}

/**
 * 等「取出到卡」弹窗里的**固定物品**行可见，并返回它的 locator。
 *
 * 为什么必须等：弹窗打开时先渲染 `el-skeleton`（`v-if="loading"`），仓库摘要与固定物品行在
 * `v-else-if="warehouse"` 分支里——**弹窗可见 ≠ 内容已渲染**（实测约 160ms 后才出现，
 * 见第 42 条 P1-1：`count()` 不会自动等待，会读到 0）。所以断言前先等元素可见，
 * 失败信息里带上期望的物品名与「先 skeleton 后内容」的原因。
 */
async function b24WaitTakeDialogFixedItem(takeDialog, expectedName) {
  const fixed = takeDialog.locator('[data-testid="warehouse-take-item-fixed"]')
  try {
    await fixed.waitFor({ state: 'visible', timeout: 15000 })
  } catch {
    throw new Error(
      `取货弹窗里应出现固定的物品「${expectedName}」：弹窗先渲染 skeleton、加载完仓库摘要后才出内容，` +
        '15s 内没等到该元素可见（`count()` 不会自动等待，不能在弹窗 visible 后立刻数）'
    )
  }
  return fixed
}

await check(
  '批次24（改造第 32 条）：仓库发放 → 玩家仓库可见 → 取出到卡并装备 → 移除已装备物品回仓库且槽位空出 → 重开面板仍正确（§31.4/§31.5/§31.8）',
  async () => {
    const playerContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const playerPage = await playerContext.newPage()
    const playerErrors = []
    playerPage.on('pageerror', (e) => playerErrors.push(e.message))
    try {
      // ---------- ① 新玩家 + 本轮新卡 ----------
      const reg = await b24RegisterPlayer(playerPage, B24_T32_LOGIN, `批次24冒烟玩家A-${RUN}`)
      const b24PlayerId = reg.userId
      await loginOn(playerPage, B24_T32_LOGIN, B24_PLAYER_PASSWORD)

      const cardName = `批次24冒烟玩家卡A-${RUN}`
      const made = await apiProbe(playerPage, '/api/characters', 'POST', {
        characterName: cardName,
        ...(await cardRequiredFields(playerPage))
      })
      must(made.body?.code === 0, `建玩家卡失败：${JSON.stringify(made.body)}`)
      const b24CharacterId = made.body.data.characterId

      // ---------- ② 物品定义（体积 / 容量从接口读，不抄 seeder 里的数）----------
      const itemsProbe = await apiProbe(playerPage, '/api/items', 'GET')
      must(itemsProbe.body?.code === 0, `玩家读物品列表失败（§26.2：登录用户可读）：${JSON.stringify(itemsProbe.body)}`)
      const enabledItems = itemsProbe.body.data ?? []
      const backpackDef = enabledItems.find((it) => it.itemName === B24_DEMO_BACKPACK)
      const weaponDef = enabledItems.find((it) => it.itemName === B24_DEMO_WEAPON)
      must(
        !!backpackDef && !!weaponDef,
        `演示物品应存在（§26.6 DemoDataSeeder）：需要「${B24_DEMO_BACKPACK}」「${B24_DEMO_WEAPON}」，` +
          `实际 ${JSON.stringify(enabledItems.map((it) => it.itemName))}`
      )
      must(
        backpackDef.itemType === 'BACKPACK' && weaponDef.itemType === 'WEAPON',
        `演示物品类型不符：背包 ${backpackDef.itemType} / 武器 ${weaponDef.itemType}`
      )
      must(
        typeof backpackDef.capacity === 'number',
        `演示背包必须有 capacity（§26.2 BACKPACK 必填）：实际 ${JSON.stringify(backpackDef.capacity)}`
      )

      // ---------- ③ 店家发放背包 + 武器（摘要 usedVolume 必须 = 体积之和）----------
      await ensureShopSession()
      await b24ShopGrant(page, b24PlayerId, backpackDef.itemId, 1)
      const granted = await b24ShopGrant(page, b24PlayerId, weaponDef.itemId, 1)
      const expectedUsed = (backpackDef.volume ?? 0) + (weaponDef.volume ?? 0)
      must(
        granted.usedVolume === expectedUsed,
        `发放后摘要 usedVolume 应 = 体积之和 ${expectedUsed}：实际 ${JSON.stringify(granted.usedVolume)}`
      )

      // ---------- ④ 玩家进 /my-warehouse：菜单入口 + 容量 / 已占 / 明细 ----------
      await playerPage.goto(`${BASE}/my-warehouse`, { waitUntil: 'domcontentloaded' })
      await playerPage
        .locator('[data-testid="my-warehouse-page"]')
        .waitFor({ state: 'visible', timeout: 15000 })
      const menuEntry = playerPage.locator('.el-menu-item').filter({ hasText: '我的仓库' })
      await menuEntry.first().waitFor({ state: 'visible', timeout: 15000 })
      must((await menuEntry.count()) > 0, '玩家左侧菜单应有「我的仓库」入口（§31.8）')

      await b24WaitWarehouseNumber(playerPage, 'my-warehouse-capacity', 100)
      must(
        ((await playerPage.locator('[data-testid="my-warehouse-capacity"]').innerText()) ?? '').trim() === '100',
        '新玩家仓库容量应懒建为 100（§31.2）'
      )
      await b24WaitWarehouseNumber(playerPage, 'my-warehouse-used', expectedUsed)
      await playerPage.waitForFunction(
        () => document.querySelectorAll('[data-testid="my-warehouse-row-name"]').length === 2,
        null,
        { timeout: 15000 }
      )
      must(
        (await playerPage.locator('[data-testid="my-warehouse-row-name"]').count()) === 2,
        `发放 2 件后仓库应有 2 行：实际 ${await playerPage.locator('[data-testid="my-warehouse-row-name"]').count()}`
      )
      must(
        ((await b24WarehouseRow(playerPage, B24_DEMO_BACKPACK).innerText()) ?? '').includes(B24_DEMO_BACKPACK),
        `仓库页应有「${B24_DEMO_BACKPACK}」行`
      )
      must(
        ((await b24WarehouseRow(playerPage, B24_DEMO_WEAPON).innerText()) ?? '').includes(B24_DEMO_WEAPON),
        `仓库页应有「${B24_DEMO_WEAPON}」行`
      )

      // ---------- ⑤ 取出背包到卡（行按钮 → 弹窗物品固定 → 选卡）----------
      await b24WarehouseRow(playerPage, B24_DEMO_BACKPACK)
        .locator('[data-testid="my-warehouse-row-take"]')
        .click()
      const takeDialog = playerPage.locator('[data-testid="warehouse-take-dialog"]')
      await takeDialog.waitFor({ state: 'visible', timeout: 15000 })
      const fixedBackpack = await b24WaitTakeDialogFixedItem(takeDialog, B24_DEMO_BACKPACK)
      must(
        ((await fixedBackpack.innerText()) ?? '').includes(B24_DEMO_BACKPACK),
        '从仓库行发起取货时，弹窗里的物品应是固定的那一行'
      )
      await pickSelectByText(playerPage, takeDialog.locator('[data-testid="warehouse-take-card-select"]'), cardName)
      await takeDialog.locator('[data-testid="warehouse-take-submit"]').click()
      await takeDialog.waitFor({ state: 'hidden', timeout: 15000 })

      // 仓库扣量（只剩武器）+ 接口真值
      await playerPage.waitForFunction(
        () => document.querySelectorAll('[data-testid="my-warehouse-row-name"]').length === 1,
        null,
        { timeout: 15000 }
      )
      let wh = b24WarehouseOf((await apiProbe(playerPage, '/api/warehouse', 'GET')).body)
      must(wh.capacity === 100, `新玩家仓库容量应仍是 100：实际 ${JSON.stringify(wh.capacity)}`)
      must(
        wh.usedVolume === (weaponDef.volume ?? 0),
        `取出背包后仓库已占体积应只剩武器体积 ${weaponDef.volume}：实际 ${JSON.stringify(wh.usedVolume)}`
      )
      must(
        !b24RowOf(wh.rows, backpackDef.itemId),
        `取货必须扣源：仓库不该再有背包行，实际 ${JSON.stringify(wh.rows.map((r) => r.itemName))}`
      )

      // ---------- ⑥ 卡上装背包（物品面板 UI）：容量汇总变成背包 capacity ----------
      let opened = await b24OpenPlayerItems(playerPage, cardName)
      let panel = opened.panel
      let itemsDialog = opened.itemsDialog
      let panelRows = panel.locator('.npc-items-row')
      await panelRows.first().waitFor({ state: 'visible', timeout: 15000 })
      must(
        (await panelRows.count()) === 1,
        `取出背包后卡上应有 1 行（背包）：实际 ${await panelRows.count()} 行`
      )
      must(
        ((await panelRows.first().locator('[data-testid="npc-items-slot"]').innerText()) ?? '').trim() === '散放',
        '取到卡上的物品应是散放状态（§31.4：取货后仍散放，装备另外操作）'
      )
      await b24EquipViaUi(playerPage, b24PanelRow(panel, B24_DEMO_BACKPACK), '背包')
      const expectedCapacity = String(backpackDef.capacity)
      await playerPage.waitForFunction(
        (want) => document.querySelector('[data-testid="npc-items-capacity"]')?.textContent?.trim() === want,
        expectedCapacity,
        { timeout: 15000 }
      )
      must(
        ((await panel.locator('[data-testid="npc-items-capacity"]').innerText()) ?? '').trim() ===
          expectedCapacity,
        `装备背包后面板容量应为 ${expectedCapacity}：实际「${(
          await panel.locator('[data-testid="npc-items-capacity"]').innerText()
        ).trim()}」`
      )

      // ---------- ⑦ 回仓库页取武器（此时背包已装备 → 散放校验 40013 不会挡）----------
      await playerPage.goto(`${BASE}/my-warehouse`, { waitUntil: 'domcontentloaded' })
      await playerPage
        .locator('[data-testid="my-warehouse-page"]')
        .waitFor({ state: 'visible', timeout: 15000 })
      await b24WaitWarehouseNumber(playerPage, 'my-warehouse-used', weaponDef.volume)
      await b24WarehouseRow(playerPage, B24_DEMO_WEAPON)
        .locator('[data-testid="my-warehouse-row-take"]')
        .click()
      await takeDialog.waitFor({ state: 'visible', timeout: 15000 })
      const fixedWeapon = await b24WaitTakeDialogFixedItem(takeDialog, B24_DEMO_WEAPON)
      must(
        ((await fixedWeapon.innerText()) ?? '').includes(B24_DEMO_WEAPON),
        '取武器时弹窗里的物品应是固定的武器行'
      )
      await pickSelectByText(playerPage, takeDialog.locator('[data-testid="warehouse-take-card-select"]'), cardName)
      await takeDialog.locator('[data-testid="warehouse-take-submit"]').click()
      await takeDialog.waitFor({ state: 'hidden', timeout: 15000 })
      await playerPage.waitForFunction(
        () => document.querySelectorAll('[data-testid="my-warehouse-row-name"]').length === 0,
        null,
        { timeout: 15000 }
      )
      await b24WaitWarehouseNumber(playerPage, 'my-warehouse-used', 0)
      wh = b24WarehouseOf((await apiProbe(playerPage, '/api/warehouse', 'GET')).body)
      must(wh.rows.length === 0, `两件都取出后仓库应为空：实际 ${JSON.stringify(wh.rows.map((r) => r.itemName))}`)
      must(wh.usedVolume === 0, `仓库已占体积应回 0：实际 ${JSON.stringify(wh.usedVolume)}`)
      const cardAfterTake = charItemsOf(
        (await apiProbe(playerPage, `/api/characters/${b24CharacterId}/items`, 'GET')).body
      )
      must(
        cardAfterTake.rows.length === 2,
        `取出两件后卡上应有 2 个持有行：实际 ${JSON.stringify(cardAfterTake.rows.map((r) => r.itemName))}`
      )

      // ---------- ⑧ 重开面板 → 把武器装到左手 → 移除（玩家卡 = 回仓库，槽位同时清空）----------
      opened = await b24OpenPlayerItems(playerPage, cardName)
      panel = opened.panel
      itemsDialog = opened.itemsDialog
      panelRows = panel.locator('.npc-items-row')
      await panelRows.first().waitFor({ state: 'visible', timeout: 15000 })
      must((await panelRows.count()) === 2, `重开面板后应有 2 行（背包 + 武器）：实际 ${await panelRows.count()} 行`)
      await b24EquipViaUi(playerPage, b24PanelRow(panel, B24_DEMO_WEAPON), '左手武器')
      await playerPage.waitForFunction(
        (name) =>
          Array.from(document.querySelectorAll('.npc-items-row')).some(
            (r) => (r.textContent ?? '').includes(name) && (r.textContent ?? '').includes('左手武器')
          ),
        B24_DEMO_WEAPON,
        { timeout: 15000 }
      )
      let cardView = charItemsOf(
        (await apiProbe(playerPage, `/api/characters/${b24CharacterId}/items`, 'GET')).body
      )
      const equippedWeapon = cardView.rows.find(
        (r) => r.itemId === weaponDef.itemId && r.status === 'HELD' && r.equipSlot === 'LEFT_HAND'
      )
      must(
        !!equippedWeapon?.characterItemId,
        `接口里应有武器的 HELD / LEFT_HAND 行：实际 ${JSON.stringify(cardView.rows)}`
      )

      await b24PanelRow(panel, B24_DEMO_WEAPON).locator('[data-testid="npc-items-remove"]').click()
      await playerPage.locator('.el-message-box').getByRole('button', { name: '确认移除' }).click()
      await playerPage.waitForFunction(
        (name) =>
          !Array.from(document.querySelectorAll('.npc-items-row')).some((r) => (r.textContent ?? '').includes(name)),
        B24_DEMO_WEAPON,
        { timeout: 15000 }
      )
      must((await panelRows.count()) === 1, `移除武器后卡上应只剩背包 1 行：实际 ${await panelRows.count()} 行`)
      cardView = charItemsOf((await apiProbe(playerPage, `/api/characters/${b24CharacterId}/items`, 'GET')).body)
      must(
        !cardView.rows.some((r) => r.characterItemId === equippedWeapon.characterItemId),
        `移除后该行不该再出现在持有列表里：实际 ${JSON.stringify(cardView.rows.map((r) => r.characterItemId))}`
      )
      must(
        !cardView.rows.some((r) => r.equipSlot === 'LEFT_HAND' && r.status === 'HELD'),
        `移除已装备武器后左手槽必须空出（§31.5 移除 = 清槽）：实际 ${JSON.stringify(
          cardView.rows.map((r) => ({ s: r.status, e: r.equipSlot }))
        )}`
      )

      // 回仓库真值：武器回到玩家仓库（不是丢弃，§31.5）
      wh = b24WarehouseOf((await apiProbe(playerPage, '/api/warehouse', 'GET')).body)
      const returnedWeapon = b24RowOf(wh.rows, weaponDef.itemId)
      must(
        !!returnedWeapon,
        `玩家卡移除的物品必须回到玩家仓库（§31.5）：实际 ${JSON.stringify(wh.rows.map((r) => r.itemName))}`
      )
      must(
        returnedWeapon.quantity === 1,
        `回仓库的武器数量应为 1：实际 ${JSON.stringify(returnedWeapon.quantity)}`
      )
      must(
        wh.usedVolume === (weaponDef.volume ?? 0),
        `移除回仓库后已占体积应 = 武器体积 ${weaponDef.volume}：实际 ${JSON.stringify(wh.usedVolume)}`
      )

      // ---------- ⑨ 关掉再打开 → 面板重新挂载并重新拉取（只剩背包 1 行，不是缓存的 2 行）----------
      await itemsDialog.locator('.el-dialog__headerbtn').first().click()
      await itemsDialog.waitFor({ state: 'hidden', timeout: 15000 })
      opened = await b24OpenPlayerItems(playerPage, cardName)
      panel = opened.panel
      await playerPage.waitForFunction(() => document.querySelectorAll('.npc-items-row').length === 1, null, {
        timeout: 15000
      })
      const reopenedRows = panel.locator('.npc-items-row')
      must(
        (await reopenedRows.count()) === 1,
        `重开弹窗后面板必须重新加载（只剩背包 1 行）：实际 ${await reopenedRows.count()} 行`
      )
      must(
        ((await reopenedRows.first().innerText()) ?? '').includes(B24_DEMO_BACKPACK),
        `重开后面板里那 1 行应是背包：实际「${(await reopenedRows.first().innerText()).trim()}」`
      )

      // ---------- ⑩ 回仓库页：武器行重新出现（移除 = 回仓库，不是丢弃）----------
      await playerPage.goto(`${BASE}/my-warehouse`, { waitUntil: 'domcontentloaded' })
      await playerPage
        .locator('[data-testid="my-warehouse-page"]')
        .waitFor({ state: 'visible', timeout: 15000 })
      await playerPage.waitForFunction(
        () => document.querySelectorAll('[data-testid="my-warehouse-row-name"]').length === 1,
        null,
        { timeout: 15000 }
      )
      must(
        ((await b24WarehouseRow(playerPage, B24_DEMO_WEAPON).innerText()) ?? '').includes(B24_DEMO_WEAPON),
        '移除回仓库后 /my-warehouse 应重新出现武器行（§31.5：移除 = 回仓库）'
      )

      await playerPage.screenshot({ path: path.join(OUT, '32-player-warehouse.png') })
      must(
        playerErrors.length === 0,
        `玩家仓库 / 玩家卡物品这条链路不该有未捕获异常：${playerErrors.join(' | ')}`
      )
    } finally {
      await playerContext.close()
    }
  }
)

// =====================================================================================
// （契约 §27）：种族 / 职业定义下拉（第 33 条）
//
// 契约 §27.6 原文：「NPC 建卡表单、玩家卡建卡表单：`raceId` / `professionId` 由**手填文本框**
// 改成**启用项下拉**（可清空）；列表 / 详情展示种族、职业的**名称**（拿不到名称时回退显示 ID）」。
// 本条验的是这条口径在**真浏览器**里的可观察事实，不是"页面没崩"：
//   1. 店家登录 → 新建 NPC 弹窗里，种族 / 职业下拉**出现演示定义**（§27.5：人类 / 战士）；
//   2. 下拉**显示名称、值是 ID**：选中后建卡成功，列表与详情页显示名称，且接口里写进去的
//      `raceId` / `professionId` 正是 `GET /api/races` / `/api/professions` 里对应定义的 ID
//      （证明提交的是 ID 而不是名称，也不是空）；
//   3. 引用校验不变（§27.7）：直打 `POST /api/npc-characters` 带**不存在的** `raceId` /
//      `professionId` → 仍 `40400`（种族 / 职业不存在是本批新增的 40417 / 40418 **查询**码，
//      建卡引用校验用的仍是既有的 40400，两者不能混）。
//
// 演示定义**按名找**，不把 seeder 里的 32 位 ID 抄进判据（ID 由服务端生成）。
// "下拉有没有真的出现演示项"必须查下拉选项文案；接口只读得到数据、证明不了界面渲染了它。
// =====================================================================================

const B20_NPC_NAME = `批次20冒烟NPC-${RUN}`
/** `DemoDataSeeder` 的演示定义名（§27.5：按名幂等，所以名字是稳定的）。 */
const B20_DEMO_RACE = '人类'
const B20_DEMO_PROFESSION = '战士'

await check('批次20：NPC 建卡种族/职业下拉出现演示定义、选中建卡后列表与详情显示名称、不存在 ID 仍 40400（§27）', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  // ---------- ① 下拉的数据源：演示定义在接口里存在（读登录即可，§27.1）----------
  const racesProbe = await apiProbe(page, '/api/races', 'GET')
  must(
    racesProbe.status === 200 && racesProbe.body?.code === 0,
    `店家读种族列表应成功（§27.1：登录即可）：实际 ${racesProbe.status}/${racesProbe.body?.code}`
  )
  const demoRace = (racesProbe.body.data ?? []).find((r) => r.raceName === B20_DEMO_RACE)
  must(
    !!demoRace && !!demoRace.raceId,
    `演示种族「${B20_DEMO_RACE}」应存在（§27.5 DemoDataSeeder）：实际 ${JSON.stringify(
      (racesProbe.body.data ?? []).map((r) => r.raceName)
    )}`
  )
  const professionsProbe = await apiProbe(page, '/api/professions', 'GET')
  must(
    professionsProbe.status === 200 && professionsProbe.body?.code === 0,
    `店家读职业列表应成功（§27.1）：实际 ${professionsProbe.status}/${professionsProbe.body?.code}`
  )
  const demoProfession = (professionsProbe.body.data ?? []).find((p) => p.professionName === B20_DEMO_PROFESSION)
  must(
    !!demoProfession && !!demoProfession.professionId,
    `演示职业「${B20_DEMO_PROFESSION}」应存在（§27.5）：实际 ${JSON.stringify(
      (professionsProbe.body.data ?? []).map((p) => p.professionName)
    )}`
  )

  // ---------- ② 新建 NPC 弹窗：两个下拉里各出现演示项（查的是**界面渲染出来的选项文案**）----------
  // 下拉的数据是页面挂载后**异步拉**的（`GET /api/races` / `/api/professions`）：先等这两个请求
  // 真的完成再开弹窗，否则会拿到空选项（那时红的是时序，不是口径）。监听器要在 goto 之前装。
  const raceListLoaded = page.waitForResponse(
    (r) => r.request().method() === 'GET' && new URL(r.url()).pathname === '/api/races',
    { timeout: 15000 }
  )
  const professionListLoaded = page.waitForResponse(
    (r) => r.request().method() === 'GET' && new URL(r.url()).pathname === '/api/professions',
    { timeout: 15000 }
  )
  await page.goto(`${BASE}/npc-characters`, { waitUntil: 'domcontentloaded' })
  const [raceListResp, professionListResp] = await Promise.all([raceListLoaded, professionListLoaded])
  must(
    raceListResp.ok() && professionListResp.ok(),
    `列表页拉种族 / 职业定义应成功：实际 HTTP ${raceListResp.status()} / ${professionListResp.status()}`
  )

  await page.getByRole('button', { name: '新建 NPC' }).click()
  const b20Dialog = page.locator('.el-dialog').filter({ hasText: '新建 NPC 角色卡' }).first()
  await b20Dialog.waitFor({ state: 'visible', timeout: 15000 })
  await b20Dialog.getByPlaceholder('角色名（必填）').fill(B20_NPC_NAME)

  const raceSelect = b20Dialog.locator('[data-testid="npc-race-select"]')
  const professionSelect = b20Dialog.locator('[data-testid="npc-profession-select"]')
  // 契约 §27.6 允许「加载失败时降级为手填」——但降级时本条要验的下拉就不在了，所以这里
  // 要给出**明确的失败原因**（不是一句 waitFor 超时）。
  await raceSelect.waitFor({ state: 'visible', timeout: 5000 }).catch(() => {})
  must(
    await raceSelect.isVisible().catch(() => false),
    '建卡表单里没有种族下拉（降级成手填 ID 了）：本判据要验「启用项下拉」，先确认 GET /api/races 在前端可用'
  )
  const raceOptions = await selectOptionTexts(page, raceSelect)
  must(
    raceOptions.includes(B20_DEMO_RACE),
    `种族下拉应出现演示种族「${B20_DEMO_RACE}」（§27.6 启用项下拉）：实际选项 ${JSON.stringify(raceOptions)}`
  )

  await professionSelect.waitFor({ state: 'visible', timeout: 5000 }).catch(() => {})
  must(
    await professionSelect.isVisible().catch(() => false),
    '建卡表单里没有职业下拉（降级成手填 ID 了）：先确认 GET /api/professions 在前端可用'
  )
  const professionOptions = await selectOptionTexts(page, professionSelect)
  must(
    professionOptions.includes(B20_DEMO_PROFESSION),
    `职业下拉应出现演示职业「${B20_DEMO_PROFESSION}」（§27.6）：实际选项 ${JSON.stringify(professionOptions)}`
  )

  // ---------- ③ 按名称选中两项：下拉上显示的是**名称** ----------
  await pickSelectByText(page, raceSelect, B20_DEMO_RACE)
  await pickSelectByText(page, professionSelect, B20_DEMO_PROFESSION)
  must(
    (await raceSelect.innerText()).includes(B20_DEMO_RACE),
    `选中后种族下拉应显示名称「${B20_DEMO_RACE}」：实际「${(await raceSelect.innerText()).trim()}」`
  )
  must(
    (await professionSelect.innerText()).includes(B20_DEMO_PROFESSION),
    `选中后职业下拉应显示名称「${B20_DEMO_PROFESSION}」：实际「${(await professionSelect.innerText()).trim()}」`
  )

  // （契约 §63.4）：性别也是必填了。本条验的是「种族 / 职业下拉」，性别随便选一个合法值即可。
  const b20GenderSelect = b20Dialog.locator('[data-testid="npc-gender-select"]')
  if (await b20GenderSelect.isVisible().catch(() => false)) {
    await pickFirstOrNamedOption(page, b20GenderSelect, '男', B20_NPC_NAME)
  }

  // ---------- ④ 提交建卡：列表列显示名称（不是 32 位 ID）----------
  await b20Dialog.locator('[data-testid="npc-create-submit"]').click()
  await b20Dialog.waitFor({ state: 'hidden', timeout: 15000 })
  await waitForRowText(page, B20_NPC_NAME)
  const b20Row = page.locator('.el-table__row').filter({ hasText: B20_NPC_NAME }).first()
  const b20RowText = (await b20Row.innerText()).trim()
  must(
    b20RowText.includes(B20_DEMO_RACE) && b20RowText.includes(B20_DEMO_PROFESSION),
    `列表应展示种族 / 职业的**名称**（§27.6）：实际行文本「${b20RowText}」`
  )

  // ---------- ⑤ 详情页显示名称；接口里的 ID 正是演示定义的 ID（证明提交的是 ID，不是名称）----------
  await b20Row.locator('button', { hasText: B20_NPC_NAME }).first().click()
  await page.waitForURL(/\/npc-characters\/[^/]+$/, { timeout: 15000 })
  const b20CharacterId = new URL(page.url()).pathname.split('/')[2]
  must(!!b20CharacterId, `没从详情页 URL 拿到 characterId：${page.url()}`)

  const raceNameCell = page.locator('[data-testid="npc-race-name"]')
  const professionNameCell = page.locator('[data-testid="npc-profession-name"]')
  await raceNameCell.waitFor({ state: 'visible', timeout: 15000 })
  // 名称由**另一个请求**（`GET /api/races`）填进来：轮询到出现名称为止，不拿「元素在」当断言。
  await page.waitForFunction(
    ([race, profession]) => {
      const r = document.querySelector('[data-testid="npc-race-name"]')?.textContent ?? ''
      const p = document.querySelector('[data-testid="npc-profession-name"]')?.textContent ?? ''
      return r.includes(race) && p.includes(profession)
    },
    [B20_DEMO_RACE, B20_DEMO_PROFESSION],
    { timeout: 15000 }
  )
  const shownRaceName = (await raceNameCell.innerText()).trim()
  const shownProfessionName = (await professionNameCell.innerText()).trim()
  must(shownRaceName.includes(B20_DEMO_RACE), `详情页种族应显示名称「${B20_DEMO_RACE}」：实际「${shownRaceName}」`)
  must(
    shownProfessionName.includes(B20_DEMO_PROFESSION),
    `详情页职业应显示名称「${B20_DEMO_PROFESSION}」：实际「${shownProfessionName}」`
  )

  const createdDetail = await apiProbe(page, `/api/npc-characters/${b20CharacterId}`, 'GET')
  const createdCard = createdDetail.body?.data ?? {}
  must(
    createdDetail.status === 200 &&
      createdCard.raceId === demoRace.raceId &&
      createdCard.professionId === demoProfession.professionId,
    `建卡写进去的必须是下拉选中项的 **ID**：期望 raceId=${demoRace.raceId} / professionId=${
      demoProfession.professionId
    }，实际 raceId=${createdCard.raceId} / professionId=${createdCard.professionId}`
  )

  // ---------- ⑥ 引用校验不变（§27.7）：不存在的 raceId / professionId 仍 40400 ----------
  // 注意不是本批新增的 40417 / 40418（那两个是**查定义**的码，见 §27.4）。
  //
  // （契约 §63.4）：`raceId` / `gender` 改必填后**判别顺序是「必填 → 引用校验」**，
  // 所以这两条负控必须**补齐另一个必填项**、只留被测那一个非法——否则红的会是
  // 「缺字段 40000」而不是本条要证明的「坏引用 40400」，判据就悄悄换了被测对象。
  const badRaceRef = await apiProbe(page, '/api/npc-characters', 'POST', {
    characterName: `${B20_NPC_NAME}-坏种族`,
    gender: 'M',
    raceId: `NO-SUCH-RACE-${RUN}`
  })
  must(
    badRaceRef.status === 404 && badRaceRef.body?.code === 40400,
    `建 NPC 带不存在的 raceId 必须仍 40400（§27.7 / 应用层校验第 8 条）：实际 ${badRaceRef.status}/${badRaceRef.body?.code}`
  )
  const badProfessionRef = await apiProbe(page, '/api/npc-characters', 'POST', {
    characterName: `${B20_NPC_NAME}-坏职业`,
    gender: 'M',
    raceId: await demoRaceIdOrDefault(page),
    professionId: `NO-SUCH-PROFESSION-${RUN}`
  })
  must(
    badProfessionRef.status === 404 && badProfessionRef.body?.code === 40400,
    `建 NPC 带不存在的 professionId 必须仍 40400（§27.7）：实际 ${badProfessionRef.status}/${badProfessionRef.body?.code}`
  )

  await page.screenshot({ path: path.join(OUT, '33-race-profession-dropdown.png') })
  const fresh = pageErrors.slice(before)
  must(fresh.length === 0, `种族 / 职业下拉这条链路不该有未捕获异常：${fresh.join(' | ')}`)
})

// =====================================================================================
// （契约 §28）：D35 玩家卡数值 / D38 剧本内挂载独立章节 / D36 user_id 展示 / D39 剧本ID
// （第 34–37 条）
//
// 四条判据都取「真实页面文本 / 接口返回」，不用 stub：
//   34（D35）：玩家建卡填等级 + 五项属性 → 详情显示数值；剩余为 0 时输入框加不上去（前端拦住）；
//             直打 `POST /api/characters` 的非法数值 → `40000`（只给部分属性）/ `40010`（Σ≠10）；
//   35（D38）：剧本详情页「挂载独立章节」→ 成功（序号 = 最大+1）；同序号再挂第二个 → `40901`
//             就地提示「序号已被占用」，弹窗不关、章节不重排；
//   36（D36）：账号管理、战役成员页的 `user_id` = 响应里的 `userId`（32 位），不是昵称 / 登录名；
//   37（D39）：剧本列表「剧本ID」列 = 响应里的 `scenarioId`（完整 32 位）。
//
// 演示数据里没有独立章节、也没有战役：本轮用**接口造前置**（建剧本 / 建独立章节 / 建战役 / 拉人），
// 界面只负责验本批新增的入口与展示；名字都带 `RUN`，重跑不会互相干扰。
// =====================================================================================

const B21_ATTR_KEYS = ['strength', 'constitution', 'spirit', 'agility', 'charm']
const B21_ATTR_LABELS = {
  strength: '力量',
  constitution: '体质',
  spirit: '精神',
  agility: '敏捷',
  charm: '魅力'
}
/** 五项属性的自由分配点：刻意用 `[4,2,2,1,1]`（和 10），断言里能一眼看出每项分配了多少。 */
const B21_ATTR_DELTAS = { strength: 4, constitution: 2, spirit: 2, agility: 1, charm: 1 }
const B21_PLAYER_CARD_NAME = `批次21冒烟玩家卡-${RUN}`
const B21_SCENARIO_NAME = `批次21冒烟剧本-${RUN}`
const B21_CHAPTER_A = `批次21独立章节A-${RUN}`
const B21_CHAPTER_B = `批次21独立章节B-${RUN}`
const B21_CAMPAIGN_NAME = `批次21冒烟战役-${RUN}`
/** 32 位主键（后端 `UserService.newId()` 生成的无连字符 UUID）。 */
const HEX32 = /^[0-9a-f]{32}$/i

// ---------- 第 34 条（D35）：玩家卡建卡带数值 ----------
await check('批次21：玩家建卡填等级+五项属性成功、超点被前端拦住、接口非法数值 40000/40010（§28.2 / D35）', async () => {
  const playerContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const playerPage = await playerContext.newPage()
  const playerErrors = []
  playerPage.on('pageerror', (e) => playerErrors.push(e.message))
  try {
    await loginOn(playerPage, PLAYER_USER, PLAYER_USER_PASSWORD)

    // ---------- ① 种族与种族值都从接口读：不把 seeder 里的 ID / 数值抄进判据 ----------
    const racesProbe = await apiProbe(playerPage, '/api/races', 'GET')
    must(
      racesProbe.status === 200 && racesProbe.body?.code === 0,
      `玩家读种族列表应成功（§27.1：登录即可）：实际 ${racesProbe.status}/${racesProbe.body?.code}`
    )
    const b21Race = (racesProbe.body.data ?? []).find((r) => r.raceName === B20_DEMO_RACE)
    must(
      !!b21Race?.raceId,
      `演示种族「${B20_DEMO_RACE}」应存在（§27.5）：实际 ${JSON.stringify(
        (racesProbe.body.data ?? []).map((r) => r.raceName)
      )}`
    )
    const raceAttrProbe = await apiProbe(playerPage, '/api/race-attrs', 'GET')
    must(
      raceAttrProbe.status === 200 && raceAttrProbe.body?.code === 0,
      `玩家读种族值应成功（§25.5：登录即可）：实际 ${raceAttrProbe.status}/${raceAttrProbe.body?.code}`
    )
    const b21RaceAttr = (raceAttrProbe.body.data ?? []).find((r) => r.raceId === b21Race.raceId) ?? null
    // 无行 / NULL 一律按 0（§25.1 的读法）；别把"还没配"当成"读不到"。
    const raceValueOf = (key) => {
      const v = b21RaceAttr?.[key]
      return typeof v === 'number' && Number.isFinite(v) ? v : 0
    }
    const expectedAttrs = {}
    for (const key of B21_ATTR_KEYS) {
      expectedAttrs[key] = raceValueOf(key) + B21_ATTR_DELTAS[key]
    }
    const expectedAssigned = B21_ATTR_KEYS.reduce((sum, key) => sum + B21_ATTR_DELTAS[key], 0)
    must(expectedAssigned === 10, `本判据的五项分配点必须正好 10（实际 ${expectedAssigned}）`)

    // ---------- ② 建卡表单：种族下拉 + 等级 + 五项属性 ----------
    const racesLoaded = playerPage.waitForResponse(
      (r) => r.request().method() === 'GET' && new URL(r.url()).pathname === '/api/races',
      { timeout: 15000 }
    )
    await playerPage.goto(`${BASE}/my-characters`, { waitUntil: 'domcontentloaded' })
    await racesLoaded
    await playerPage.getByRole('button', { name: '新建角色卡' }).click()
    const dialog = playerPage.locator('.el-dialog').filter({ hasText: '新建角色卡' }).first()
    await dialog.waitFor({ state: 'visible', timeout: 15000 })
    await dialog.getByPlaceholder('必填').fill(B21_PLAYER_CARD_NAME)

    const raceSelect = dialog.locator('[data-testid="my-card-race-select"]')
    await raceSelect.waitFor({ state: 'visible', timeout: 5000 }).catch(() => {})
    must(
      await raceSelect.isVisible().catch(() => false),
      '玩家建卡表单里没有种族下拉（降级成手填 ID 了）：先确认 GET /api/races 在前端可用'
    )
    await pickSelectByText(playerPage, raceSelect, B20_DEMO_RACE)

    // （契约 §63.4）：性别也是必填了（玩家卡与 NPC 卡同规则），不选会被表单拦下
    const genderSelect = dialog.locator('[data-testid="my-card-gender-select"]')
    if (await genderSelect.isVisible().catch(() => false)) {
      await pickFirstOrNamedOption(playerPage, genderSelect, '男', B21_PLAYER_CARD_NAME)
    }

    await typeInto(playerPage.locator('[data-testid="my-card-level-input"] input'), '3')
    for (const key of B21_ATTR_KEYS) {
      await typeInto(
        playerPage.locator(`[data-testid="my-card-attr-${key}"] input`),
        String(expectedAttrs[key])
      )
    }

    // ---------- ③ 点数汇总：「已分配 10 / 剩余 0」----------
    const pointsSummary = playerPage.locator('[data-testid="my-card-points-summary"]')
    await pointsSummary.waitFor({ state: 'visible', timeout: 15000 })
    const summaryText = (await pointsSummary.innerText()).trim()
    must(
      /已分配\s*10\s*点/.test(summaryText),
      `点数汇总应显示「已分配 10 点」：实际「${summaryText}」`
    )
    must(/剩余\s*0\s*点/.test(summaryText), `点数汇总应显示「剩余 0 点」：实际「${summaryText}」`)

    // ---------- ④ 超点被前端拦住：剩余为 0 时再加不上去 ----------
    const strengthInput = playerPage.locator('[data-testid="my-card-attr-strength"] input')
    const beforeIncrease = await strengthInput.inputValue()
    await strengthInput.click()
    await strengthInput.press('ArrowUp')
    const afterIncrease = await strengthInput.inputValue()
    must(
      afterIncrease === beforeIncrease,
      `剩余为 0 时力量不该再加得上去：按 ↑ 前 ${beforeIncrease}、之后 ${afterIncrease}`
    )
    must(
      /剩余\s*0\s*点/.test((await pointsSummary.innerText()).trim()),
      '尝试超点后「剩余」仍应为 0（不能变成负数）'
    )

    // ---------- ⑤ 提交 → 列表 → 详情只读数值 ----------
    await dialog.locator('[data-testid="my-card-create-submit"]').click()
    await dialog.waitFor({ state: 'hidden', timeout: 15000 })
    await waitForRowText(playerPage, B21_PLAYER_CARD_NAME)
    const cardRow = playerPage.locator('.el-table__row').filter({ hasText: B21_PLAYER_CARD_NAME }).first()
    await cardRow.locator('button', { hasText: '详情' }).first().click()
    const detailLevel = playerPage.locator('[data-testid="my-card-detail-level"]')
    await detailLevel.waitFor({ state: 'visible', timeout: 15000 })
    must(
      (await detailLevel.innerText()).trim() === '3',
      `详情等级应为 3：实际「${(await detailLevel.innerText()).trim()}」`
    )
    for (const key of B21_ATTR_KEYS) {
      const shown = (
        await playerPage.locator(`[data-testid="my-card-detail-${key}"]`).innerText()
      ).trim()
      must(
        shown === String(expectedAttrs[key]),
        `详情「${B21_ATTR_LABELS[key]}」应为 ${expectedAttrs[key]}：实际「${shown}」`
      )
    }
    // 上限由服务端按 §25.3 推导：生命上限 = 体质、精神上限 = 精神、体力上限 = 等级×2 + 敏捷
    const derivedExpect = {
      'my-card-detail-max-health': String(expectedAttrs.constitution),
      'my-card-detail-max-spirit': String(expectedAttrs.spirit),
      'my-card-detail-max-stamina': String(3 * 2 + expectedAttrs.agility)
    }
    for (const [testid, expected] of Object.entries(derivedExpect)) {
      const shown = (await playerPage.locator(`[data-testid="${testid}"]`).innerText()).trim()
      must(shown === expected, `详情 ${testid} 应为 ${expected}（§25.3 推导）：实际「${shown}」`)
    }

    // ---------- ⑥ 接口回读：数值真的写进了响应（不是界面自己算的）----------
    const mineProbe = await apiProbe(playerPage, '/api/characters/mine', 'GET')
    must(mineProbe.body?.code === 0, `玩家读自己的角色卡应成功：${JSON.stringify(mineProbe.body)}`)
    const createdCard = (mineProbe.body.data ?? []).find((c) => c.characterName === B21_PLAYER_CARD_NAME)
    must(!!createdCard, `刚创建的玩家卡应出现在 /api/characters/mine：${B21_PLAYER_CARD_NAME}`)
    must(
      createdCard.level === 3,
      `响应里的 level 应为 3：实际 ${JSON.stringify(createdCard.level)}`
    )
    for (const key of B21_ATTR_KEYS) {
      must(
        createdCard[key] === expectedAttrs[key],
        `响应里的 ${key} 应为 ${expectedAttrs[key]}：实际 ${JSON.stringify(createdCard[key])}`
      )
    }
    must(
      createdCard.maxHealthPoint === expectedAttrs.constitution &&
        createdCard.maxSpiritPoint === expectedAttrs.spirit &&
        createdCard.maxStaminaPoint === 3 * 2 + expectedAttrs.agility,
      '响应里的三项上限应由服务端推导（§25.3）：实际 ' +
        JSON.stringify({
          maxHealthPoint: createdCard.maxHealthPoint,
          maxSpiritPoint: createdCard.maxSpiritPoint,
          maxStaminaPoint: createdCard.maxStaminaPoint
        })
    )

    // ---------- ⑦ 接口非法数值：40000（只给部分属性）/ 40010（Σ ≠ 10）----------
    // （契约 §63.4）：`raceId` / `gender` 必填，所以两条负控都先补齐这两项——
    // 它们要证明的是**数值校验**（§28.2 第 2 / 5 条），不是「缺字段」。
    const partialProbe = await apiProbe(playerPage, '/api/characters', 'POST', {
      characterName: `${B21_PLAYER_CARD_NAME}-缺属性`,
      ...(await cardRequiredFields(playerPage)),
      strength: expectedAttrs.strength
    })
    must(
      partialProbe.status === 400 && partialProbe.body?.code === 40000,
      `只给一部分属性必须被拒 40000（§28.2 第 2 条）：实际 ${partialProbe.status}/${partialProbe.body?.code}`
    )
    const overSumBody = {
      characterName: `${B21_PLAYER_CARD_NAME}-超点`,
      ...(await cardRequiredFields(playerPage))
    }
    for (const key of B21_ATTR_KEYS) {
      overSumBody[key] = raceValueOf(key) + 3 // 五项都 ≥ 种族值、合计分配 15 点 ≠ 10
    }
    const overSumProbe = await apiProbe(playerPage, '/api/characters', 'POST', overSumBody)
    must(
      overSumProbe.status === 400 && overSumProbe.body?.code === 40010,
      `合计分配点 ≠ 10 必须被拒 40010（§28.2 第 5 条）：实际 ${overSumProbe.status}/${overSumProbe.body?.code}`
    )

    await playerPage.screenshot({ path: path.join(OUT, '34-player-card-numeric.png') })
  } finally {
    await playerContext.close()
  }
  must(playerErrors.length === 0, `玩家卡数值这条链路不该有未捕获异常：${playerErrors.join(' | ')}`)
})

// ---------- 第 35 条（D38）：剧本内挂载独立章节 ----------
let b21ScenarioId = ''
await check('批次21：剧本详情挂载独立章节成功、同序号再挂被 40901 就地拦下且不重排（§28.3 / D38）', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  // ---------- ① 前置：一个全新剧本（0 章）+ 两个独立章节（接口造，界面只验入口）----------
  const createdScenario = await apiProbe(page, '/api/scenarios', 'POST', {
    scenarioName: B21_SCENARIO_NAME,
    scenarioSummary: '批次21冒烟：挂载独立章节入口'
  })
  must(
    createdScenario.status === 200 && createdScenario.body?.code === 0,
    `建前置剧本失败：${createdScenario.status}/${JSON.stringify(createdScenario.body)}`
  )
  b21ScenarioId = createdScenario.body.data.scenarioId
  must(HEX32.test(b21ScenarioId), `剧本ID 应是 32 位主键：实际「${b21ScenarioId}」`)
  for (const chapterName of [B21_CHAPTER_A, B21_CHAPTER_B]) {
    const created = await apiProbe(page, '/api/chapters', 'POST', { chapterName })
    must(
      created.status === 200 && created.body?.code === 0,
      `建独立章节「${chapterName}」失败：${created.status}/${JSON.stringify(created.body)}`
    )
  }

  // ---------- ② 详情页：D39 剧本ID 也显示；章节表初始为空 ----------
  await page.goto(`${BASE}/scenarios/${b21ScenarioId}`, { waitUntil: 'domcontentloaded' })
  const detailId = page.locator('[data-testid="scenario-detail-id"]')
  await detailId.waitFor({ state: 'visible', timeout: 15000 })
  must(
    (await detailId.innerText()).trim() === b21ScenarioId,
    `D39：详情页剧本ID 应等于响应里的 scenarioId「${b21ScenarioId}」，实际「${(await detailId.innerText()).trim()}」`
  )
  const chaptersTable = page.locator('[data-testid="scenario-chapters-table"]')
  await chaptersTable.waitFor({ state: 'visible', timeout: 15000 })
  must(
    (await chaptersTable.locator('.el-table__row').count()) === 0,
    `新剧本不该有章节：实际 ${await chaptersTable.locator('.el-table__row').count()} 行`
  )

  // ---------- ③ 第一次挂载：默认序号 = 最大 + 1 = 1 ----------
  const mineLoaded = page.waitForResponse(
    (r) => r.request().method() === 'GET' && new URL(r.url()).pathname === '/api/chapters/mine',
    { timeout: 15000 }
  )
  await page.locator('[data-testid="scenario-attach-btn"]').click()
  const mineResp = await mineLoaded
  must(mineResp.ok(), `打开挂载弹窗应拉取 /api/chapters/mine：实际 HTTP ${mineResp.status()}`)
  let attachDialog = page.locator('.el-dialog').filter({ hasText: '挂载独立章节' }).first()
  await attachDialog.waitFor({ state: 'visible', timeout: 15000 })
  await pickSelectByText(
    page,
    attachDialog.locator('[data-testid="scenario-attach-chapter-select"]'),
    B21_CHAPTER_A
  )
  const noInput = attachDialog.locator('[data-testid="scenario-attach-no-input"] input')
  must(
    (await noInput.inputValue()) === '1',
    `挂载序号默认应为「当前最大序号 + 1」= 1：实际「${await noInput.inputValue()}」`
  )
  await attachDialog.locator('[data-testid="scenario-attach-submit"]').click()
  await attachDialog.waitFor({ state: 'hidden', timeout: 15000 })
  await waitForRowText(page, B21_CHAPTER_A)
  const chapterARow = chaptersTable.locator('.el-table__row').filter({ hasText: B21_CHAPTER_A }).first()
  must(
    (await chapterARow.locator('td').first().innerText()).trim() === '1',
    `挂载后章节序号应为 1：实际「${(await chapterARow.locator('td').first().innerText()).trim()}」`
  )

  // ---------- ④ 第二次挂载：故意用同一序号 → 40901 就地提示，不重排 ----------
  const mineLoaded2 = page.waitForResponse(
    (r) => r.request().method() === 'GET' && new URL(r.url()).pathname === '/api/chapters/mine',
    { timeout: 15000 }
  )
  await page.locator('[data-testid="scenario-attach-btn"]').click()
  const mineResp2 = await mineLoaded2
  must(mineResp2.ok(), `再次打开挂载弹窗应拉取 /api/chapters/mine：实际 HTTP ${mineResp2.status()}`)
  attachDialog = page.locator('.el-dialog').filter({ hasText: '挂载独立章节' }).first()
  await attachDialog.waitFor({ state: 'visible', timeout: 15000 })
  await pickSelectByText(
    page,
    attachDialog.locator('[data-testid="scenario-attach-chapter-select"]'),
    B21_CHAPTER_B
  )
  await typeInto(attachDialog.locator('[data-testid="scenario-attach-no-input"] input'), '1')
  await attachDialog.locator('[data-testid="scenario-attach-submit"]').click()
  const attachError = attachDialog.locator('[data-testid="scenario-attach-error"]')
  await attachError.waitFor({ state: 'visible', timeout: 15000 })
  const attachErrorText = (await attachError.innerText()).trim()
  must(
    /40901/.test(attachErrorText),
    `同序号冲突应显示后端码 40901：实际「${attachErrorText}」`
  )
  must(
    /序号已被占用/.test(attachErrorText),
    `40901 应就地提示「序号已被占用」：实际「${attachErrorText}」`
  )
  must(
    await attachDialog.isVisible(),
    '40901 是「就地提示」：弹窗不该被关掉'
  )
  must(
    (await chaptersTable.locator('.el-table__row').count()) === 1,
    `挂载失败不该改动章节列表（不重排 / 不新增）：实际 ${await chaptersTable.locator('.el-table__row').count()} 行`
  )
  must(
    !(await chaptersTable.innerText()).includes(B21_CHAPTER_B),
    '40901 之后第二个章节不该出现在章节表里'
  )
  await attachDialog.getByRole('button', { name: '取消' }).click()

  await page.screenshot({ path: path.join(OUT, '35-scenario-attach-chapter.png') })
  const fresh = pageErrors.slice(before)
  must(fresh.length === 0, `挂载独立章节这条链路不该有未捕获异常：${fresh.join(' | ')}`)
})

// ---------- 第 36 条（D36）：账号管理 / 战役成员显示 32 位 user_id ----------
await check('批次21：账号管理与战役成员页显示响应里的 32 位 user_id（§28.4 / D36）', async () => {
  // ---------- ① 管理员「账号管理」：店家行昵称下方就是响应里的 userId ----------
  const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const adminPage = await adminContext.newPage()
  const adminErrors = []
  adminPage.on('pageerror', (e) => adminErrors.push(e.message))
  try {
    await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
    const usersProbe = await apiProbe(adminPage, '/api/admin/users?keyword=demo_shop', 'GET')
    must(
      usersProbe.status === 200 && usersProbe.body?.code === 0,
      `管理员读账号列表应成功：实际 ${usersProbe.status}/${usersProbe.body?.code}`
    )
    const demoShopUser = (usersProbe.body.data ?? []).find((u) => u.loginName === 'demo_shop')
    must(
      !!demoShopUser?.userId,
      `演示店家 demo_shop 应在账号列表里：实际 ${JSON.stringify(
        (usersProbe.body.data ?? []).map((u) => u.loginName)
      )}`
    )
    await adminPage.goto(`${BASE}/admin/shops`, { waitUntil: 'domcontentloaded' })
    await waitForRowText(adminPage, 'demo_shop')
    const shopRow = adminPage.locator('.el-table__row').filter({ hasText: 'demo_shop' }).first()
    const shopIdCell = shopRow.locator('[data-testid="admin-shop-user-id"]')
    await shopIdCell.waitFor({ state: 'visible', timeout: 15000 })
    const shownShopId = (await shopIdCell.innerText()).trim()
    must(
      shownShopId === demoShopUser.userId,
      `账号管理里展示的必须是响应里的 userId「${demoShopUser.userId}」：实际「${shownShopId}」`
    )
    must(HEX32.test(shownShopId), `账号管理里的 user_id 应是完整 32 位：实际「${shownShopId}」`)
  } finally {
    await adminContext.close()
  }
  must(adminErrors.length === 0, `账号管理页不该有未捕获异常：${adminErrors.join(' | ')}`)

  // ---------- ② 战役成员页：成员行昵称下方就是响应里的 userId ----------
  await ensureShopSession()
  const before = pageErrors.length
  const scenariosProbe = await apiProbe(page, '/api/scenarios/mine', 'GET')
  const demoTabScenario = (scenariosProbe.body?.data ?? []).find((s) => s.scenarioName === '迷雾灯塔')
  must(
    !!demoTabScenario?.scenarioId,
    `演示剧本「迷雾灯塔」应存在（DemoDataSeeder）：实际 ${JSON.stringify(
      (scenariosProbe.body?.data ?? []).map((s) => s.scenarioName)
    )}`
  )
  const createdCampaign = await apiProbe(page, '/api/campaigns', 'POST', {
    campaignName: B21_CAMPAIGN_NAME,
    scenarioId: demoTabScenario.scenarioId
  })
  must(
    createdCampaign.status === 200 && createdCampaign.body?.code === 0,
    `建前置战役失败：${createdCampaign.status}/${JSON.stringify(createdCampaign.body)}`
  )
  const b21CampaignId = createdCampaign.body.data.campaignId
  const playersProbe = await apiProbe(
    page,
    `/api/players?keyword=${encodeURIComponent('演示')}`,
    'GET'
  )
  must(
    playersProbe.status === 200 && playersProbe.body?.code === 0,
    `店家搜玩家应成功（§14.5）：实际 ${playersProbe.status}/${playersProbe.body?.code}`
  )
  const demoPlayer = (playersProbe.body.data ?? []).find((p) => p.loginName === PLAYER_USER)
  must(
    !!demoPlayer?.userId,
    `演示玩家 ${PLAYER_USER} 应能被搜到：实际 ${JSON.stringify(
      (playersProbe.body.data ?? []).map((p) => p.loginName)
    )}`
  )
  const addedMember = await apiProbe(page, `/api/campaigns/${b21CampaignId}/members`, 'POST', {
    userId: demoPlayer.userId
  })
  must(
    addedMember.status === 200 && addedMember.body?.code === 0,
    `把演示玩家拉进战役失败：${addedMember.status}/${JSON.stringify(addedMember.body)}`
  )

  // （§54.10）：成员表在**管理页**
  await page.goto(`${BASE}/campaigns/${b21CampaignId}/manage`, { waitUntil: 'domcontentloaded' })
  await page.waitForSelector('[data-testid="campaign-member-user-id"]', { timeout: 15000 })
  const memberRow = page.locator('.el-table__row').filter({ hasText: '演示玩家' }).first()
  await memberRow.waitFor({ state: 'visible', timeout: 15000 })
  const shownMemberId = (
    await memberRow.locator('[data-testid="campaign-member-user-id"]').innerText()
  ).trim()
  must(
    shownMemberId === demoPlayer.userId,
    `战役成员页展示的必须是响应里的 userId「${demoPlayer.userId}」：实际「${shownMemberId}」`
  )
  must(HEX32.test(shownMemberId), `战役成员页的 user_id 应是完整 32 位：实际「${shownMemberId}」`)

  await page.screenshot({ path: path.join(OUT, '36-user-id.png') })
  const fresh = pageErrors.slice(before)
  must(fresh.length === 0, `user_id 展示这条链路不该有未捕获异常：${fresh.join(' | ')}`)
})

// ---------- 第 37 条（D39）：剧本列表显示完整 32 位剧本 ID ----------
await check('批次21：剧本列表「剧本ID」列显示响应里的完整 32 位 scenarioId（§28.5 / D39）', async () => {
  await ensureShopSession()
  const before = pageErrors.length
  const listProbe = await apiProbe(page, '/api/scenarios/mine', 'GET')
  must(
    listProbe.status === 200 && listProbe.body?.code === 0,
    `店家读剧本列表应成功：实际 ${listProbe.status}/${listProbe.body?.code}`
  )
  const demoScenario = (listProbe.body.data ?? []).find((s) => s.scenarioName === '迷雾灯塔')
  must(!!demoScenario?.scenarioId, '演示剧本「迷雾灯塔」应存在（DemoDataSeeder）')

  await page.goto(`${BASE}/scenarios`, { waitUntil: 'domcontentloaded' })
  await waitForRowText(page, '迷雾灯塔')
  const scenarioRow = page.locator('.el-table__row').filter({ hasText: '迷雾灯塔' }).first()
  const idCell = scenarioRow.locator('[data-testid="scenario-id-cell"]')
  await idCell.waitFor({ state: 'visible', timeout: 15000 })
  const shownId = (await idCell.innerText()).trim()
  must(
    shownId === demoScenario.scenarioId,
    `列表单元格必须是响应里的 scenarioId「${demoScenario.scenarioId}」：实际「${shownId}」`
  )
  must(HEX32.test(shownId), `列表里的剧本ID 应是完整 32 位：实际「${shownId}」`)
  const titleText = (await idCell.getAttribute('title')) ?? ''
  must(
    titleText.includes('点击复制'),
    `剧本ID 应可点击复制（title 带「点击复制」）：实际 title「${titleText}」`
  )
  await idCell.click() // 剪贴板不可用时组件静默降级；这里只验"点了不出未捕获异常"
  await page.screenshot({ path: path.join(OUT, '37-scenario-id.png') })
  const fresh = pageErrors.slice(before)
  must(fresh.length === 0, `剧本ID 这条链路不该有未捕获异常：${fresh.join(' | ')}`)
})

// =====================================================================================
// （契约 §29.3 / §29.7）：D40 店家分组（第 38–39 条）
//
// 两条判据都取「真实页面文本 / 接口返回」，不用 stub：
//   38：注册页出现**演示组**（匿名 `GET /api/shop-groups` 的数据）→ **不选组提交被拦**
//       （页面表单校验提示 + 匿名直打缺 `groupId` → `40000`）→ 选组注册成功并自动登录；
//   39：管理员在「店家分组」页建两个组 → 账号管理用组 A 建店家 → 改组到组 B →
//       停用组 B（分组页显示「停用」）→ 建店下拉不再出现 B → 重新启用后回来。
//
// 演示组「演示店家组」由 `DemoDataSeeder` 按名幂等建（§29.6）；组 A / B 名字带 `RUN`，重跑不冲突。
// 注册 / 组下拉是**匿名**端点，这里用不带 `Authorization` 的 `anonymousRequest`，避免陈旧令牌干扰。
// =====================================================================================

const B22_DEMO_GROUP = '演示店家组'
const B22_REG_LOGIN = `b22reg${RUN}`
const B22_REG_PASSWORD = 'Demo12345'
const B22_GROUP_A = `批次22冒烟组A-${RUN}`
const B22_GROUP_B = `批次22冒烟组B-${RUN}`
const B22_SHOP_LOGIN = `b22shop${RUN}`

/**
 * 匿名请求（**不带 `Authorization`**）：注册 / 匿名组下拉这类公开端点用。
 * 与 `apiProbe` 的区别只在「不取 localStorage 令牌」——注册页在未登录 / 陈旧令牌场景下都必须能调。
 *
 * 用**绝对 URL**（`BASE + path`）：本函数可能在 `page.goto()` 之前就被调用（那时页面还是 about:blank，
 * 相对路径 fetch 解不出来）。
 */
async function anonymousRequest(pageRef, path, method = 'GET', body = null) {
  const url = path.startsWith('http') ? path : `${BASE}${path}`
  return pageRef.evaluate(
    async (req) => {
      const resp = await fetch(req.url, {
        method: req.method,
        cache: 'no-store',
        headers: { 'Content-Type': 'application/json' },
        body: req.body === null ? undefined : JSON.stringify(req.body)
      })
      return { status: resp.status, body: await resp.json() }
    },
    { url, method, body }
  )
}

// ---------- 第 38 条（D40）：注册页组必选 ----------
await check('批次22：注册页组下拉出现演示组、不选组被拦、选组注册成功并登录（§29.7 / D40-38）', async () => {
  const registerContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const registerPage = await registerContext.newPage()
  const registerErrors = []
  registerPage.on('pageerror', (e) => registerErrors.push(e.message))
  try {
    // ---------- ① 注册页（未登录）打开即**匿名**拉组列表：判据取这次真实响应 ----------
    // 不把演示组 ID 抄进脚本；同时断言这个请求**没带 Authorization**（§29.3：该端点匿名）。
    const groupsLoaded = registerPage.waitForResponse(
      (r) => r.request().method() === 'GET' && new URL(r.url()).pathname === '/api/shop-groups',
      { timeout: 15000 }
    )
    await registerPage.goto(`${BASE}/register`, { waitUntil: 'domcontentloaded' })
    const groupsResp = await groupsLoaded
    must(groupsResp.ok(), `注册页应拉取匿名组列表：实际 HTTP ${groupsResp.status()}`)
    must(
      !groupsResp.request().headers()['authorization'],
      '注册页的组列表请求必须是匿名的（不能带 Authorization 头）'
    )
    const groupsPayload = await groupsResp.json()
    must(
      groupsPayload?.code === 0,
      `匿名读店家组应成功（§29.3：注册页用）：实际 code=${groupsPayload?.code}`
    )
    const demoGroup = (groupsPayload.data ?? []).find((g) => g.groupName === B22_DEMO_GROUP)
    must(
      !!demoGroup?.groupId,
      `演示组「${B22_DEMO_GROUP}」应存在（§29.6 DemoDataSeeder）：实际 ${JSON.stringify(
        (groupsPayload.data ?? []).map((g) => g.groupName)
      )}`
    )
    must(HEX32.test(demoGroup.groupId), `组ID 应是 32 位主键：实际「${demoGroup.groupId}」`)

    // ---------- ② 注册页：组下拉里出现演示组（查的是界面渲染出来的选项文案）----------
    const groupSelect = registerPage.locator('[data-testid="register-group-select"]')
    await groupSelect.waitFor({ state: 'visible', timeout: 15000 })
    const groupOptions = await selectOptionTexts(registerPage, groupSelect)
    must(
      groupOptions.includes(B22_DEMO_GROUP),
      `注册页组下拉应出现演示组「${B22_DEMO_GROUP}」：实际选项 ${JSON.stringify(groupOptions)}`
    )

    // ---------- ③ 不选组提交：被表单校验拦住（可读提示），且留在注册页 ----------
    // 用 data-testid 定位：`getByPlaceholder('登录账号')` 是**模糊匹配**，会连昵称框的
    // 「选填，留空则用登录账号」一起命中（strict mode violation，批次 22 冒烟第 38 条实测）。
    await registerPage.locator('[data-testid="register-login-name"]').fill(B22_REG_LOGIN)
    await registerPage.locator('[data-testid="register-password"]').fill(B22_REG_PASSWORD)
    await registerPage.locator('[data-testid="register-submit"]').click()
    await registerPage
      .locator('.el-form-item__error')
      .filter({ hasText: '请选择所属店家组' })
      .first()
      .waitFor({ state: 'visible', timeout: 5000 })
    must(
      registerPage.url().includes('/register'),
      `未选组不该注册成功（应留在注册页）：实际 URL ${registerPage.url()}`
    )
    // 接口兜底：匿名直打缺 groupId → 40000（后端仍是唯一防线）
    const missingGroupProbe = await anonymousRequest(registerPage, '/api/auth/register', 'POST', {
      loginName: `${B22_REG_LOGIN}x`,
      password: B22_REG_PASSWORD
    })
    must(
      missingGroupProbe.status === 400 && missingGroupProbe.body?.code === 40000,
      `注册缺 groupId 必须被拒 40000（§29.3）：实际 ${missingGroupProbe.status}/${missingGroupProbe.body?.code}`
    )

    // ---------- ④ 选组后注册成功并自动登录 ----------
    await pickSelectByText(registerPage, groupSelect, B22_DEMO_GROUP)
    await registerPage.locator('[data-testid="register-submit"]').click()
    await registerPage.waitForURL((u) => !u.pathname.startsWith('/register'), { timeout: 15000 })
    await registerPage.waitForSelector('.el-menu', { timeout: 15000 })
    must(
      !registerPage.url().includes('/login'),
      `注册成功应自动登录，不该落到登录页：实际 URL ${registerPage.url()}`
    )
    const meProbe = await apiProbe(registerPage, '/api/users/me', 'GET')
    must(
      meProbe.status === 200 && meProbe.body?.code === 0 && meProbe.body?.data?.loginName === B22_REG_LOGIN,
      `注册后应能用自己的令牌读到本人资料（证明登录成功）：实际 ${meProbe.status}/${JSON.stringify(
        meProbe.body?.data?.loginName
      )}`
    )

    await registerPage.screenshot({ path: path.join(OUT, '38-register-group.png') })
    const fresh = registerErrors.slice()
    must(fresh.length === 0, `注册组下拉这条链路不该有未捕获异常：${fresh.join(' | ')}`)
  } finally {
    await registerContext.close()
  }
})

// ---------- 第 39 条（D40）：分组页建组 + 账号管理选组建店 + 改组 / 停用生效 ----------
await check('批次22：分组页建组、账号管理用组建店家、改组与停用生效（§29.3 / §29.7 / D40-39）', async () => {
  const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const adminPage = await adminContext.newPage()
  const adminErrors = []
  adminPage.on('pageerror', (e) => adminErrors.push(e.message))
  try {
    await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
    // 菜单里有「店家分组」入口（新增，admin 专属）
    const adminMenuText = await adminPage.locator('.el-menu').innerText()
    must(adminMenuText.includes('店家分组'), `管理员菜单应有「店家分组」：实际「${adminMenuText}」`)

    // ---------- ① 分组页：建两个组（界面上建，不是直打接口）----------
    const groupsLoaded = adminPage.waitForResponse(
      (r) => r.request().method() === 'GET' && new URL(r.url()).pathname === '/api/admin/shop-groups',
      { timeout: 15000 }
    )
    await adminPage.goto(`${BASE}/admin/groups`, { waitUntil: 'domcontentloaded' })
    const groupsResp = await groupsLoaded
    must(groupsResp.ok(), `分组页应拉取管理员组列表：实际 HTTP ${groupsResp.status()}`)
    await adminPage.locator('[data-testid="admin-group-create"]').waitFor({ state: 'visible', timeout: 15000 })

    const createGroupViaUi = async (groupName) => {
      await adminPage.locator('[data-testid="admin-group-create"]').click()
      const dialog = adminPage.locator('.el-dialog').filter({ hasText: '新建分组' }).first()
      await dialog.waitFor({ state: 'visible', timeout: 15000 })
      await dialog.locator('[data-testid="admin-group-name-input"]').fill(groupName)
      await dialog.locator('[data-testid="admin-group-create-submit"]').click()
      await dialog.waitFor({ state: 'hidden', timeout: 15000 })
      await waitForRowText(adminPage, groupName)
    }
    /**
     * 读某个 `el-select` 的全部选项文案，**等到非空**再返回：
     * 组列表是页面挂载后异步拉的，响应到了不等于 Vue 已经渲染出选项——读空数组会把
     * 「停用组不出现」这类负判据变成假通过（选项还没渲染）。
     */
    const readGroupOptions = async (selectLocator) => {
      let options = []
      for (let i = 0; i < 25; i += 1) {
        options = await selectOptionTexts(adminPage, selectLocator)
        if (options.length > 0) {
          return options
        }
        await adminPage.waitForTimeout(100)
      }
      return options
    }
    await createGroupViaUi(B22_GROUP_A)
    await createGroupViaUi(B22_GROUP_B)
    const groupARow = adminPage.locator('.el-table__row').filter({ hasText: B22_GROUP_A }).first()
    must(
      (await groupARow.locator('[data-testid="admin-group-status"]').innerText()).trim() === '启用',
      `新建组应是「启用」状态（ENABLE_STATUS）：实际「${(
        await groupARow.locator('[data-testid="admin-group-status"]').innerText()
      ).trim()}」`
    )

    // ---------- ② 账号管理：用组 A 建一个店家（组必选下拉）----------
    const groupsForShopLoaded = adminPage.waitForResponse(
      (r) => r.request().method() === 'GET' && new URL(r.url()).pathname === '/api/admin/shop-groups',
      { timeout: 15000 }
    )
    await adminPage.goto(`${BASE}/admin/shops`, { waitUntil: 'domcontentloaded' })
    await groupsForShopLoaded
    await adminPage.getByPlaceholder('登录账号（≤64，全局唯一）').fill(B22_SHOP_LOGIN)
    await adminPage.getByPlaceholder('密码').fill(B22_REG_PASSWORD)
    await adminPage.getByPlaceholder('选填，留空则用登录账号').fill('批次22冒烟店家')
    const shopGroupSelect = adminPage.locator('[data-testid="admin-shop-group-select"]')
    await shopGroupSelect.waitFor({ state: 'visible', timeout: 15000 })
    const shopGroupOptions = await readGroupOptions(shopGroupSelect)
    must(
      shopGroupOptions.includes(B22_GROUP_A),
      `建店家的组下拉应出现刚建的组「${B22_GROUP_A}」：实际 ${JSON.stringify(shopGroupOptions)}`
    )
    await pickSelectByText(adminPage, shopGroupSelect, B22_GROUP_A)
    await adminPage.locator('[data-testid="admin-shop-create-submit"]').click()
    await waitForRowText(adminPage, B22_SHOP_LOGIN)
    const shopRow = adminPage.locator('.el-table__row').filter({ hasText: B22_SHOP_LOGIN }).first()
    await shopRow.locator('[data-testid="admin-shop-group-name"]').waitFor({ state: 'visible', timeout: 15000 })
    must(
      (await shopRow.locator('[data-testid="admin-shop-group-name"]').innerText()).trim() === B22_GROUP_A,
      `新建店家行应显示组 A「${B22_GROUP_A}」：实际「${(
        await shopRow.locator('[data-testid="admin-shop-group-name"]').innerText()
      ).trim()}」`
    )

    // ---------- ③ 改组：把店家从组 A 改到组 B（行内「改组」弹窗）----------
    await shopRow.locator('[data-testid="admin-shop-regroup"]').click()
    const regroupDialog = adminPage.locator('.el-dialog').filter({ hasText: '改组' }).first()
    await regroupDialog.waitFor({ state: 'visible', timeout: 15000 })
    await pickSelectByText(
      adminPage,
      regroupDialog.locator('[data-testid="admin-shop-regroup-select"]'),
      B22_GROUP_B
    )
    await regroupDialog.locator('[data-testid="admin-shop-regroup-submit"]').click()
    await regroupDialog.waitFor({ state: 'hidden', timeout: 15000 })
    await adminPage.waitForFunction(
      ({ login, group }) => {
        const rows = Array.from(document.querySelectorAll('.el-table__row'))
        const row = rows.find((r) => (r.textContent ?? '').includes(login))
        const cell = row?.querySelector('[data-testid="admin-shop-group-name"]')
        return (cell?.textContent ?? '').trim() === group
      },
      { login: B22_SHOP_LOGIN, group: B22_GROUP_B },
      { timeout: 15000 }
    )

    // ---------- ④ 分组页停用组 B：状态变「停用」，但仍在列表里 ----------
    const groupsAfterRegroup = adminPage.waitForResponse(
      (r) => r.request().method() === 'GET' && new URL(r.url()).pathname === '/api/admin/shop-groups',
      { timeout: 15000 }
    )
    await adminPage.goto(`${BASE}/admin/groups`, { waitUntil: 'domcontentloaded' })
    await groupsAfterRegroup
    const groupBRow = adminPage.locator('.el-table__row').filter({ hasText: B22_GROUP_B }).first()
    await groupBRow.waitFor({ state: 'visible', timeout: 15000 })
    await groupBRow.locator('[data-testid="admin-group-toggle"]').click()
    await adminPage.locator('.el-message-box').getByRole('button', { name: '确认停用' }).click()
    await adminPage.waitForFunction(
      (groupName) => {
        const rows = Array.from(document.querySelectorAll('.el-table__row'))
        const row = rows.find((r) => (r.textContent ?? '').includes(groupName))
        const status = row?.querySelector('[data-testid="admin-group-status"]')
        return (status?.textContent ?? '').trim() === '停用'
      },
      B22_GROUP_B,
      { timeout: 15000 }
    )

    // ---------- ⑤ 停用的组不再出现在建店下拉；启用中的组 A 仍在 ----------
    const groupsForShopAfterDisable = adminPage.waitForResponse(
      (r) => r.request().method() === 'GET' && new URL(r.url()).pathname === '/api/admin/shop-groups',
      { timeout: 15000 }
    )
    await adminPage.goto(`${BASE}/admin/shops`, { waitUntil: 'domcontentloaded' })
    await groupsForShopAfterDisable
    const shopGroupSelectAfterDisable = adminPage.locator('[data-testid="admin-shop-group-select"]')
    await shopGroupSelectAfterDisable.waitFor({ state: 'visible', timeout: 15000 })
    const optionsAfterDisable = await readGroupOptions(shopGroupSelectAfterDisable)
    must(
      !optionsAfterDisable.includes(B22_GROUP_B),
      `停用组不该再出现在建店下拉（§29.3 组停用 → 不可选）：实际 ${JSON.stringify(optionsAfterDisable)}`
    )
    must(
      optionsAfterDisable.includes(B22_GROUP_A),
      `启用中的组 A 应仍在建店下拉里：实际 ${JSON.stringify(optionsAfterDisable)}`
    )

    // ---------- ⑥ 重新启用组 B：又回到建店下拉 ----------
    const groupsBeforeEnable = adminPage.waitForResponse(
      (r) => r.request().method() === 'GET' && new URL(r.url()).pathname === '/api/admin/shop-groups',
      { timeout: 15000 }
    )
    await adminPage.goto(`${BASE}/admin/groups`, { waitUntil: 'domcontentloaded' })
    await groupsBeforeEnable
    const groupBRowAgain = adminPage.locator('.el-table__row').filter({ hasText: B22_GROUP_B }).first()
    await groupBRowAgain.waitFor({ state: 'visible', timeout: 15000 })
    await groupBRowAgain.locator('[data-testid="admin-group-toggle"]').click()
    await adminPage.waitForFunction(
      (groupName) => {
        const rows = Array.from(document.querySelectorAll('.el-table__row'))
        const row = rows.find((r) => (r.textContent ?? '').includes(groupName))
        const status = row?.querySelector('[data-testid="admin-group-status"]')
        return (status?.textContent ?? '').trim() === '启用'
      },
      B22_GROUP_B,
      { timeout: 15000 }
    )
    const groupsForShopAfterEnable = adminPage.waitForResponse(
      (r) => r.request().method() === 'GET' && new URL(r.url()).pathname === '/api/admin/shop-groups',
      { timeout: 15000 }
    )
    await adminPage.goto(`${BASE}/admin/shops`, { waitUntil: 'domcontentloaded' })
    await groupsForShopAfterEnable
    const shopGroupSelectAfterEnable = adminPage.locator('[data-testid="admin-shop-group-select"]')
    await shopGroupSelectAfterEnable.waitFor({ state: 'visible', timeout: 15000 })
    const optionsAfterEnable = await readGroupOptions(shopGroupSelectAfterEnable)
    must(
      optionsAfterEnable.includes(B22_GROUP_B),
      `重新启用后组 B 应回到建店下拉：实际 ${JSON.stringify(optionsAfterEnable)}`
    )

    await adminPage.screenshot({ path: path.join(OUT, '39-admin-groups.png') })
    const fresh = adminErrors.slice()
    must(fresh.length === 0, `店家分组这条链路不该有未捕获异常：${fresh.join(' | ')}`)
  } finally {
    await adminContext.close()
  }
})

// =====================================================================================
// （契约 §30.6）：D32 出入口 ▲ 与落位状态解耦（第 40 条）+ D33 整栋复原（第 41 条）
//
// 两条判据都要求「真跑」：
//   40（D32）：整栋摧毁后，出入口格**自己是 RUINS** 仍画出入口 ▲。判据用真实浏览器 canvas 取色：
//      白色填充（三角形 #ffffff）与深色描边（#1f2d3d）在同一格区域各命中足够像素；
//      再把落位「撤下」→ 同一区域白色像素几乎归零、地面绿回来——证明「画 / 不画」真被区分，
//      而不是只断言「画面上有点亮」。
//   41（D33）：建图 → 摆建筑 → 整栋摧毁 → 点「整体复原」→ 状态回「完好」、所有格非 RUINS
//      （接口返回值 + 落位列表接口 + 画面状态标签三处对齐）；再对完好落位调一次 → 40902。
//
// 取色阈值怎么来的（契约 §30.7 ② 要求实现者先在真实浏览器实测）：
//   - 画布配色来自字典种子（tools/schema/seeds/dict.json）：FLOOR=#67C23A（绿）、RUINS=#909399（灰），
//     没有任何「亮到接近白」的格色；落位边框 rgba(60,66,75,0.95)、废墟斜纹 rgba(0,0,0,0.45)
//     都只把底色压暗，压不到白色那一档；
//   - ▲ 的实现（MapCanvasEditor 落位覆盖层第 4 步）= #ffffff 填充 + #1f2d3d 描边、线宽
//     max(2, round(size/24))：所以「白」判据取 R/G/B 全 ≥ 245（纯白填充），「深色」判据取
//     R ≤ 50 / G ≤ 60 / B ≤ 70（#1f2d3d = 31/45/61；最接近的干扰色是边框压在 RUINS 上 ≈ 64/70/79、
//     斜纹压在 RUINS 上 ≈ 79/81/84，都进不了这一档）；
//   - 4×4 地图在 1440×900 浏览器里是 128px/格（自动适配的上限），三角形白填面积约 1500px、
//     描边纯色像素约 700px，所以阈值取「白 ≥ 50 且深 ≥ 50」仍有一个数量级余量（实测数字见
//     第 40 条打印的 [第40条取色]）；
//   - 撤下后判据要求「白 ≤ 5 且地面绿 ≥ 1000」：绿（#67C23A = 103/194/58，容差 R 90–120 /
//     G 180–210 / B 40–80）至少 1000px 证明画布在这一格**确实重画了**，不是整块空白。
// =====================================================================================

const B23_MAP_ROWS = 4
const B23_MAP_COLS = 4
const B23_SCENARIO_PREFIX = `批次23冒烟剧本-${RUN}`
const B23_CHAPTER_PREFIX = `批次23冒烟章节-${RUN}`
const B23_BUILDING_NAME = `批次23冒烟建筑-${RUN}`
/**
 * 2×2 的建筑形状，左上角那格是出入口（isEntrance=1）：画布上 ▲ 只看这一格。
 *
 * ⚠️ `cellType` **每格必填**（此后起用户要求「格子不许无类型」；后端 `BuildingService`
 * 对空白/缺失整批回 `40000`「格子的 cellType 必填」——批次 23 冒烟首跑就是漏了它而红）。
 * `passable` / `moveCost` 后端有默认值（1 / 1），这里显式写出来让请求体自解释。
 */
const B23_BUILDING_CELLS = [
  { rowNo: 0, colNo: 0, cellType: 'FLOOR', passable: 1, moveCost: 1, isEntrance: 1 },
  { rowNo: 0, colNo: 1, cellType: 'FLOOR', passable: 1, moveCost: 1 },
  { rowNo: 1, colNo: 0, cellType: 'FLOOR', passable: 1, moveCost: 1 },
  { rowNo: 1, colNo: 1, cellType: 'FLOOR', passable: 1, moveCost: 1 }
]
/** 取色阈值（推导见本节开头注释；4×4 图在 1440 宽下每格 128px）。 */
const B23_WHITE_MIN = 50
const B23_DARK_MIN = 50
const B23_WHITE_ABSENT_MAX = 5
const B23_FLOOR_MIN = 1000

let b23BuildingId = ''

/** 建筑模板（2×2、左上角出入口）：两条判据共用；建一次，重试不重复建。 */
async function b23EnsureBuilding() {
  if (b23BuildingId) {
    return b23BuildingId
  }
  const created = await apiProbe(page, '/api/buildings', 'POST', {
    buildingName: B23_BUILDING_NAME,
    buildingDesc: '批次 23 冒烟：D32 / D33 前置（2×2，左上角出入口）',
    destructible: 1,
    cells: B23_BUILDING_CELLS
  })
  must(
    created.status === 200 && created.body?.code === 0,
    `批次23 建前置建筑失败：${created.status}/${JSON.stringify(created.body)}`
  )
  b23BuildingId = created.body.data.buildingId
  must(HEX32.test(b23BuildingId), `建筑ID 应是 32 位主键：实际「${b23BuildingId}」`)
  return b23BuildingId
}

/** 批次 23 前置地图：新剧本 → 新章节 → 新地图（4×4）。每轮新建，避开 uq_t_map_chapter。 */
async function b23CreateMap(label) {
  const scenario = await apiProbe(page, '/api/scenarios', 'POST', {
    scenarioName: `${B23_SCENARIO_PREFIX}-${label}`,
    scenarioSummary: '批次 23 冒烟：D32 / D33 前置'
  })
  must(
    scenario.status === 200 && scenario.body?.code === 0,
    `批次23 建前置剧本失败：${scenario.status}/${JSON.stringify(scenario.body)}`
  )
  const chapter = await apiProbe(page, `/api/scenarios/${scenario.body.data.scenarioId}/chapters`, 'POST', {
    chapterNo: 1,
    chapterName: `${B23_CHAPTER_PREFIX}-${label}`
  })
  must(
    chapter.status === 200 && chapter.body?.code === 0,
    `批次23 建前置章节失败：${chapter.status}/${JSON.stringify(chapter.body)}`
  )
  const createdMap = await apiProbe(page, '/api/maps', 'POST', {
    chapterId: chapter.body.data.chapterId,
    mapName: `批次23冒烟地图-${label}-${RUN}`,
    rowCount: B23_MAP_ROWS,
    colCount: B23_MAP_COLS,
    mapType: 'OUTDOOR'
  })
  must(
    createdMap.status === 200 && createdMap.body?.code === 0,
    `批次23 建前置地图失败：${createdMap.status}/${JSON.stringify(createdMap.body)}`
  )
  return createdMap.body.data.mapId
}

/** 新地图 + 摆一个 2×2 建筑（左上角 = 出入口），返回画布取色要用的入口格坐标。 */
async function b23PrepareMapWithPlacement(label) {
  const buildingId = await b23EnsureBuilding()
  const mapId = await b23CreateMap(label)
  const placed = await apiProbe(page, `/api/maps/${mapId}/buildings`, 'POST', {
    buildingId,
    originRow: 0,
    originCol: 0
  })
  must(
    placed.status === 200 && placed.body?.code === 0,
    `批次23 摆建筑失败：${placed.status}/${JSON.stringify(placed.body)}`
  )
  const placement = placed.body.data
  const entrance = (placement.cells ?? []).find((c) => c.isEntrance === 1)
  must(!!entrance, `刚摆上的建筑里应有一个出入口格（isEntrance=1）：${JSON.stringify(placement.cells)}`)
  must(
    entrance.cellType !== 'RUINS',
    `刚摆上的出入口格不该已经是废墟：${JSON.stringify(entrance.cellType)}`
  )
  return {
    mapId,
    buildingId,
    mapBuildingId: placement.mapBuildingId,
    entrance: { rowNo: entrance.rowNo, colNo: entrance.colNo }
  }
}

/**
 * 读「某一格」在 canvas 里的像素统计（真实浏览器取色，不是截图比对）。
 *
 * 换算：canvas 内部像素宽 = CSS 宽 × 设备倍率，所以「每格像素」= canvas.width / 列数，
 * 与格子大小滑杆 / devicePixelRatio 都无关。
 */
async function b23SampleCell(target, cell, rowCount, colCount) {
  return target.evaluate(
    ({ rowNo, colNo, rows, cols }) => {
      const canvas = document.querySelector('.viewport canvas')
      const fail = { found: false, white: 0, dark: 0, floor: 0 }
      if (!canvas) {
        return fail
      }
      const ctx = canvas.getContext('2d')
      if (!ctx) {
        return fail
      }
      const cellW = canvas.width / cols
      const cellH = canvas.height / rows
      const x0 = Math.max(0, Math.round(colNo * cellW))
      const y0 = Math.max(0, Math.round(rowNo * cellH))
      const w = Math.max(1, Math.min(canvas.width - x0, Math.round(cellW)))
      const h = Math.max(1, Math.min(canvas.height - y0, Math.round(cellH)))
      const img = ctx.getImageData(x0, y0, w, h).data
      let white = 0
      let dark = 0
      let floor = 0
      for (let i = 0; i < img.length; i += 4) {
        const r = img[i]
        const g = img[i + 1]
        const b = img[i + 2]
        // 白填：▲ 的 #ffffff 填充
        if (r >= 245 && g >= 245 && b >= 245) white += 1
        // 深色描边：#1f2d3d（31/45/61）；边框压暗 / 斜纹压暗都到不了这么深
        if (r <= 50 && g <= 60 && b <= 70) dark += 1
        // 地面绿 #67C23A（103/194/58）：用来证明「画布在这一格确实重画过」
        if (r >= 90 && r <= 120 && g >= 180 && g <= 210 && b >= 40 && b <= 80) floor += 1
      }
      return { found: true, white, dark, floor, cellPx: Math.round(cellW), canvasWidth: canvas.width }
    },
    { rowNo: cell.rowNo, colNo: cell.colNo, rows: rowCount, cols: colCount }
  )
}

/**
 * 轮询取色直到满足条件：画布重绘走 requestAnimationFrame，接口返回 ≠ 像素已经变了。
 * 失败时把最后一次取色结果带进报错，红的时候能一眼看出是「没画」还是「颜色不对」。
 */
async function b23WaitCell(target, cell, rowCount, colCount, predicate, message, timeout = 15000) {
  const deadline = Date.now() + timeout
  let last = null
  while (Date.now() < deadline) {
    last = await b23SampleCell(target, cell, rowCount, colCount)
    if (last.found && predicate(last)) {
      return last
    }
    await target.waitForTimeout(100)
  }
  throw new Error(`${message}（最后一次取色：${JSON.stringify(last)}）`)
}

/** 等落位列表里某栋的状态标签变成期望值（读真实页面 DOM，不读接口）。 */
async function b23WaitRowStatus(target, buildingName, expected, timeout = 15000) {
  await target.waitForFunction(
    ({ name, want }) => {
      const rows = Array.from(document.querySelectorAll('.el-table__row'))
      const row = rows.find((r) => (r.textContent ?? '').includes(name))
      const tag = row?.querySelector('[data-testid="map-row-status"]')
      return (tag?.textContent ?? '').trim() === want
    },
    { name: buildingName, want: expected },
    { timeout }
  )
}

// ---------- 第 40 条（D32）：出入口 ▲ 与落位状态解耦 ----------
await check(
  '批次23：整栋摧毁后出入口格（自身 RUINS）仍画 ▲（白填 + 深色描边取色命中），撤下后同区域白填归零（§30.6 / D32-40）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length
    const { mapId, mapBuildingId, entrance } = await b23PrepareMapWithPlacement('a')

    await page.goto(`${BASE}/maps/${mapId}`, { waitUntil: 'domcontentloaded' })
    await page.waitForSelector('.viewport canvas', { timeout: 15000 })
    await waitForRowText(page, B23_BUILDING_NAME)
    await b23WaitRowStatus(page, B23_BUILDING_NAME, '完好')
    const row = page.locator('.el-table__row').filter({ hasText: B23_BUILDING_NAME }).first()

    // ① 完好时出入口本来就画 ▲：同一套取色器先证明「找的格子对、画布已绘制」（否则后面取到全黑也像通过）
    const intactSample = await b23WaitCell(
      page,
      entrance,
      B23_MAP_ROWS,
      B23_MAP_COLS,
      (s) => s.white >= B23_WHITE_MIN && s.dark >= B23_DARK_MIN,
      '完好落位的出入口格就该画出 ▲（白填 + 深色描边）'
    )

    // ② 整栋摧毁（界面操作，走真实二次确认）
    await row.getByRole('button', { name: '摧毁' }).click()
    await page.locator('.el-message-box').getByRole('button', { name: '确定' }).click()
    await b23WaitRowStatus(page, B23_BUILDING_NAME, '已摧毁')

    // ③ 前置事实必须成立：出入口那一格**自己是 RUINS**、isEntrance 仍是 1（不然这条判据测不到 D32）
    const afterDestroy = await apiProbe(page, `/api/maps/${mapId}/buildings`, 'GET')
    const destroyed = (afterDestroy.body?.data ?? []).find((p) => p.mapBuildingId === mapBuildingId)
    must(
      !!destroyed && destroyed.status === 'DESTROYED',
      `整栋摧毁后落位状态应是 DESTROYED：实际 ${JSON.stringify(destroyed?.status)}`
    )
    const destroyedEntrance = (destroyed.cells ?? []).find(
      (c) => c.rowNo === entrance.rowNo && c.colNo === entrance.colNo
    )
    must(
      !!destroyedEntrance && destroyedEntrance.isEntrance === 1 && destroyedEntrance.cellType === 'RUINS',
      `出入口格摧毁后自身必须仍是 isEntrance=1 且 cellType=RUINS（D32 的问题就在这里）：${JSON.stringify(
        destroyedEntrance
      )}`
    )

    // ④ 取色：白填与深色描边都要命中足够像素（阈值推导见本节开头）
    const ruinedSample = await b23WaitCell(
      page,
      entrance,
      B23_MAP_ROWS,
      B23_MAP_COLS,
      (s) => s.white >= B23_WHITE_MIN && s.dark >= B23_DARK_MIN,
      '整栋摧毁后出入口格（自身 RUINS）仍应画出 ▲（白填 + 深色描边）'
    )
    await page.screenshot({ path: path.join(OUT, '40-d32-entrance-ruins.png') })

    // ⑤ 撤下该落位：同一区域不再有 ▲ 的白填，且地面绿回来（证明画布真重画了这一格）
    await row.getByRole('button', { name: '撤下' }).click()
    await page.locator('.el-message-box').getByRole('button', { name: '确定' }).click()
    const removedSample = await b23WaitCell(
      page,
      entrance,
      B23_MAP_ROWS,
      B23_MAP_COLS,
      (s) => s.white <= B23_WHITE_ABSENT_MAX && s.floor >= B23_FLOOR_MIN,
      '撤下后同一格不该再有 ▲ 的白填（且地面色回来）'
    )
    const afterRemove = await apiProbe(page, `/api/maps/${mapId}/buildings`, 'GET')
    const removed = (afterRemove.body?.data ?? []).find((p) => p.mapBuildingId === mapBuildingId)
    must(
      !!removed && removed.status === 'REMOVED',
      `撤下后落位状态应是 REMOVED：实际 ${JSON.stringify(removed?.status)}`
    )

    console.log(
      `      [第40条取色] 完好=${JSON.stringify(intactSample)} 摧毁=${JSON.stringify(
        ruinedSample
      )} 撤下后=${JSON.stringify(removedSample)}`
    )
    const fresh = pageErrors.slice(before)
    must(fresh.length === 0, `D32 出入口判据这条链路不该有未捕获异常：${fresh.join(' | ')}`)
  }
)

// ---------- 第 41 条（D33）：整栋复原 ----------
await check(
  '批次23：整栋摧毁后点「整体复原」→ 状态回完好、所有格非 RUINS，再对完好落位调 → 40902（§30.6 / D33-41）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length
    const { mapId, buildingId, mapBuildingId } = await b23PrepareMapWithPlacement('b')

    await page.goto(`${BASE}/maps/${mapId}`, { waitUntil: 'domcontentloaded' })
    await page.waitForSelector('.viewport canvas', { timeout: 15000 })
    await waitForRowText(page, B23_BUILDING_NAME)
    await b23WaitRowStatus(page, B23_BUILDING_NAME, '完好')
    const row = page.locator('.el-table__row').filter({ hasText: B23_BUILDING_NAME }).first()

    // ① 建图 → 摆建筑（前置已由接口完成）→ 完好落位**不给**「整体复原」动作
    must(
      (await row.locator('[data-testid="map-row-restore-all"]').count()) === 0,
      '完好落位不该出现「整体复原」动作（INTACT 不是可复原状态）'
    )
    await row.getByRole('button', { name: '摧毁' }).click()
    await page.locator('.el-message-box').getByRole('button', { name: '确定' }).click()
    await b23WaitRowStatus(page, B23_BUILDING_NAME, '已摧毁')

    // 摧毁后所有物化格都是 RUINS（复原前的事实，复原成功才有意义）
    const destroyedList = await apiProbe(page, `/api/maps/${mapId}/buildings`, 'GET')
    const destroyedRow = (destroyedList.body?.data ?? []).find((p) => p.mapBuildingId === mapBuildingId)
    must(
      !!destroyedRow && (destroyedRow.cells ?? []).every((c) => c.cellType === 'RUINS'),
      `整栋摧毁后所有物化格都应是 RUINS：实际 ${JSON.stringify(
        (destroyedRow?.cells ?? []).map((c) => c.cellType)
      )}`
    )

    // ② 点「整体复原」（界面按钮 + 二次确认），并抓住那次真实响应
    const restoreBtn = row.locator('[data-testid="map-row-restore-all"]')
    await restoreBtn.waitFor({ state: 'visible', timeout: 15000 })
    const restoreResponse = page.waitForResponse(
      (r) =>
        r.request().method() === 'POST' &&
        new URL(r.url()).pathname === `/api/maps/${mapId}/buildings/${mapBuildingId}/restore`,
      { timeout: 15000 }
    )
    await restoreBtn.click()
    await page.locator('.el-message-box').getByRole('button', { name: '确定' }).click()
    const restoredResp = await restoreResponse
    must(restoredResp.ok(), `整栋复原应成功：实际 HTTP ${restoredResp.status()}`)
    const restoredBody = await restoredResp.json()
    must(restoredBody?.code === 0, `整栋复原响应 code 应为 0：实际 ${JSON.stringify(restoredBody)}`)
    const restored = restoredBody.data ?? {}
    must(
      restored.status === 'INTACT',
      `整栋复原后响应里的 status 应为 INTACT：实际 ${JSON.stringify(restored.status)}`
    )
    must(
      (restored.cells ?? []).length > 0 && restored.cells.every((c) => c.cellType !== 'RUINS'),
      `整栋复原后响应里的物化格应全部非 RUINS：实际 ${JSON.stringify(
        (restored.cells ?? []).map((c) => c.cellType)
      )}`
    )

    // ③ 画面：落位列表的状态标签回到「完好」；完好落位不再留着「整体复原」动作
    await b23WaitRowStatus(page, B23_BUILDING_NAME, '完好')
    must(
      (await row.locator('[data-testid="map-row-restore-all"]').count()) === 0,
      '复原成功后（已是完好）不该还留着「整体复原」动作'
    )

    // ④ 接口抽样：落位列表里的状态与物化格；五项必须与建筑模板同局部坐标逐字一致
    const listedProbe = await apiProbe(page, `/api/maps/${mapId}/buildings`, 'GET')
    const listed = (listedProbe.body?.data ?? []).find((p) => p.mapBuildingId === mapBuildingId)
    must(!!listed && listed.status === 'INTACT', `落位列表里状态应回 INTACT：实际 ${JSON.stringify(listed?.status)}`)
    must(
      (listed.cells ?? []).every((c) => c.cellType !== 'RUINS'),
      `落位列表里所有物化格都应非 RUINS：实际 ${JSON.stringify((listed.cells ?? []).map((c) => c.cellType))}`
    )
    const templateProbe = await apiProbe(page, `/api/buildings/${buildingId}`, 'GET')
    const templateByLocal = new Map(
      (templateProbe.body?.data?.cells ?? []).map((c) => [`${c.rowNo}:${c.colNo}`, c])
    )
    for (const c of listed.cells ?? []) {
      const localKey = `${c.rowNo - listed.originRow}:${c.colNo - listed.originCol}`
      const t = templateByLocal.get(localKey)
      must(!!t, `复原后的格子 ${localKey} 在建筑模板里应有同局部坐标的格子`)
      must(
        c.cellType === t.cellType &&
          c.passable === t.passable &&
          c.moveCost === t.moveCost &&
          (c.effectDesc ?? null) === (t.effectDesc ?? null) &&
          c.isEntrance === t.isEntrance,
        `复原必须按模板同局部坐标抄回五项：格子 ${localKey} 期望 ${JSON.stringify({
          cellType: t.cellType,
          passable: t.passable,
          moveCost: t.moveCost,
          effectDesc: t.effectDesc,
          isEntrance: t.isEntrance
        })}，实际 ${JSON.stringify({
          cellType: c.cellType,
          passable: c.passable,
          moveCost: c.moveCost,
          effectDesc: c.effectDesc,
          isEntrance: c.isEntrance
        })}`
      )
    }

    // ⑤ 对「完好」落位再调一次 → 40902（契约 §30.3 判定顺序第 4 条）
    const againProbe = await apiProbe(page, `/api/maps/${mapId}/buildings/${mapBuildingId}/restore`, 'POST')
    must(
      againProbe.status === 409 && againProbe.body?.code === 40902,
      `对完好落位再整体复原必须 409/40902：实际 ${againProbe.status}/${againProbe.body?.code}`
    )

    await page.screenshot({ path: path.join(OUT, '41-d33-restore-all.png') })
    const fresh = pageErrors.slice(before)
    must(fresh.length === 0, `D33 整体复原这条链路不该有未捕获异常：${fresh.join(' | ')}`)
  }
)

// =====================================================================================
// （契约 §31.4 / §31.5 / §31.8）：玩家仓库接口口径（第 42 条）
//
// 判据对应契约原文，一条不省：
//   ① 新玩家仓库**初始容量 100**（懒建，§31.2）；② 发放后 `usedVolume = Σ(volume × quantity)`、
//   可堆叠物品合并单行；③ 取出到卡 = **扣源 + 加目标**；④ 玩家卡移除 = **回仓库**（可堆叠合并）；
//   ⑤ 直接 `POST /api/characters/{id}/items` → **40000**（§31.5：玩家卡物品只能从仓库取出）；
//   ⑥ 界面：`/my-warehouse` 显示容量 / 已占 / 明细；玩家卡面板**有**「从仓库取出」、**没有**「加物品」。
//
// 用新注册的玩家（不是 demo_player）：容量初始值与「仓库为空」才可判定；重复运行不吃历史数据。
// =====================================================================================
await check(
  '批次24：玩家仓库初始容量 100、发放后 usedVolume = Σ(体积×数量)、取出扣仓库加卡、移除回仓库、玩家卡直接加物品被拒 40000（§31.4/§31.5/§31.8）',
  async () => {
    await ensureShopSession()
    const playerContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const playerPage = await playerContext.newPage()
    const playerErrors = []
    playerPage.on('pageerror', (e) => playerErrors.push(e.message))
    try {
      // ---------- ① 新玩家 + 本轮新卡 ----------
      const reg = await b24RegisterPlayer(playerPage, B24_T42_LOGIN, `批次24冒烟玩家B-${RUN}`)
      const b24PlayerId = reg.userId
      await loginOn(playerPage, B24_T42_LOGIN, B24_PLAYER_PASSWORD)
      const cardName = `批次24冒烟玩家卡B-${RUN}`
      const made = await apiProbe(playerPage, '/api/characters', 'POST', {
        characterName: cardName,
        ...(await cardRequiredFields(playerPage))
      })
      must(made.body?.code === 0, `建玩家卡失败：${JSON.stringify(made.body)}`)
      const characterId = made.body.data.characterId

      const enabledItems = (await apiProbe(playerPage, '/api/items', 'GET')).body.data ?? []
      const backpackDef = enabledItems.find((it) => it.itemName === B24_DEMO_BACKPACK)
      const consumableDef = enabledItems.find((it) => it.itemName === B24_DEMO_CONSUMABLE)
      must(
        !!backpackDef && !!consumableDef,
        `演示物品应存在（§26.6 DemoDataSeeder）：需要「${B24_DEMO_BACKPACK}」「${B24_DEMO_CONSUMABLE}」，` +
          `实际 ${JSON.stringify(enabledItems.map((it) => it.itemName))}`
      )
      must(
        consumableDef.stackable === 1,
        `「${B24_DEMO_CONSUMABLE}」应可堆叠（§26.6）：实际 stackable=${JSON.stringify(consumableDef.stackable)}`
      )

      // ---------- ② 初始：懒建容量 100、已占 0、无明细 ----------
      let wh = b24WarehouseOf((await apiProbe(playerPage, '/api/warehouse', 'GET')).body)
      must(
        wh.capacity === 100,
        `新玩家仓库容量应为 100（§31.2 懒建、默认 100）：实际 ${JSON.stringify(wh.capacity)}`
      )
      must(
        wh.usedVolume === 0 && wh.rows.length === 0,
        `新玩家仓库应为空且已占 0：实际 usedVolume=${JSON.stringify(wh.usedVolume)}、` +
          `rows=${JSON.stringify(wh.rows.map((r) => r.itemName))}`
      )

      // ---------- ③ 发放背包 ×1 + 可堆叠药水 ×2 → usedVolume = Σ(体积×数量)，药水合并单行 ----------
      await ensureShopSession()
      await b24ShopGrant(page, b24PlayerId, backpackDef.itemId, 1)
      await b24ShopGrant(page, b24PlayerId, consumableDef.itemId, 2)
      const expectedUsed = (backpackDef.volume ?? 0) + (consumableDef.volume ?? 0) * 2
      wh = b24WarehouseOf((await apiProbe(playerPage, '/api/warehouse', 'GET')).body)
      must(
        wh.usedVolume === expectedUsed,
        `发放后 usedVolume 应 = Σ(体积×数量) = ${expectedUsed}：实际 ${JSON.stringify(wh.usedVolume)}`
      )
      must(
        wh.rows.length === 2,
        `发放 2 种物品后仓库应有 2 行：实际 ${JSON.stringify(wh.rows.map((r) => r.itemName))}`
      )
      const consumableRow = b24RowOf(wh.rows, consumableDef.itemId)
      must(
        consumableRow?.quantity === 2,
        `可堆叠物品应合并单行、数量累加为 2：实际 ${JSON.stringify(consumableRow?.quantity)}`
      )

      // ---------- ④ 取出背包到卡：仓库扣量 + 卡加行（扣源 + 加目标，§31.7 校验 44）----------
      const backpackRow = b24RowOf(wh.rows, backpackDef.itemId)
      must(!!backpackRow?.warehouseItemId, `仓库里应有背包行：${JSON.stringify(wh.rows)}`)
      const takeResp = await apiProbe(
        playerPage,
        `/api/warehouse/items/${backpackRow.warehouseItemId}/to-character`,
        'POST',
        { characterId, quantity: 1 }
      )
      must(
        takeResp.status === 200 && takeResp.body?.code === 0,
        `取货到卡失败（§31.4）：${takeResp.status}/${JSON.stringify(takeResp.body)}`
      )
      const takenView = charItemsOf(takeResp.body)
      const takenBackpack = takenView.rows.find((r) => r.itemId === backpackDef.itemId)
      must(
        !!takenBackpack?.characterItemId && takenBackpack.quantity === 1 && takenBackpack.status === 'HELD',
        `取货响应里卡上应有背包的 HELD 行：实际 ${JSON.stringify(takenView.rows)}`
      )
      wh = b24WarehouseOf((await apiProbe(playerPage, '/api/warehouse', 'GET')).body)
      must(
        !b24RowOf(wh.rows, backpackDef.itemId),
        `取货必须扣源：仓库不该再有背包行，实际 ${JSON.stringify(wh.rows.map((r) => r.itemName))}`
      )
      must(
        wh.usedVolume === (consumableDef.volume ?? 0) * 2,
        `扣源后已占体积应只剩药水 ${(consumableDef.volume ?? 0) * 2}：实际 ${JSON.stringify(wh.usedVolume)}`
      )

      // ---------- ⑤ 玩家卡移除 = 回仓库（可堆叠合并；不是丢弃）----------
      const removeResp = await apiProbe(
        playerPage,
        `/api/characters/${characterId}/items/${takenBackpack.characterItemId}/remove`,
        'POST'
      )
      must(
        removeResp.status === 200 && removeResp.body?.code === 0,
        `玩家卡移除失败（§31.5）：${removeResp.status}/${JSON.stringify(removeResp.body)}`
      )
      wh = b24WarehouseOf((await apiProbe(playerPage, '/api/warehouse', 'GET')).body)
      const returnedBackpack = b24RowOf(wh.rows, backpackDef.itemId)
      must(
        !!returnedBackpack,
        `玩家卡移除的物品应回仓库（§31.5）：实际 ${JSON.stringify(wh.rows.map((r) => r.itemName))}`
      )
      must(
        wh.usedVolume === expectedUsed,
        `移除回仓库后已占体积应回到 ${expectedUsed}：实际 ${JSON.stringify(wh.usedVolume)}`
      )
      const cardNow = charItemsOf(
        (await apiProbe(playerPage, `/api/characters/${characterId}/items`, 'GET')).body
      )
      must(
        !cardNow.rows.some((r) => r.characterItemId === takenBackpack.characterItemId),
        `移除后卡上不该再有该行：实际 ${JSON.stringify(cardNow.rows.map((r) => r.characterItemId))}`
      )

      // ---------- ⑥ 直接调「角色物品加物品」→ 40000，message 指明只能从仓库取出（§31.5）----------
      const directAdd = await apiProbe(playerPage, `/api/characters/${characterId}/items`, 'POST', {
        itemId: consumableDef.itemId,
        quantity: 1
      })
      must(
        directAdd.status === 400 && directAdd.body?.code === 40000,
        `玩家卡直接加物品必须 400/40000（§31.5）：实际 ${directAdd.status}/${JSON.stringify(directAdd.body)}`
      )
      must(
        String(directAdd.body?.message ?? '').includes('仓库'),
        `40000 的 message 应指明「玩家卡物品只能从仓库取出」：实际「${directAdd.body?.message}」`
      )

      // ---------- ⑦ 界面：/my-warehouse 数字与明细；玩家卡面板有「从仓库取出」、没有「加物品」----------
      await playerPage.goto(`${BASE}/my-warehouse`, { waitUntil: 'domcontentloaded' })
      await playerPage
        .locator('[data-testid="my-warehouse-page"]')
        .waitFor({ state: 'visible', timeout: 15000 })
      await b24WaitWarehouseNumber(playerPage, 'my-warehouse-capacity', 100)
      await b24WaitWarehouseNumber(playerPage, 'my-warehouse-used', expectedUsed)
      await playerPage.waitForFunction(
        () => document.querySelectorAll('[data-testid="my-warehouse-row-name"]').length === 2,
        null,
        { timeout: 15000 }
      )

      const opened = await b24OpenPlayerItems(playerPage, cardName)
      await opened.panel
        .locator('[data-testid="player-items-from-warehouse"]')
        .waitFor({ state: 'visible', timeout: 15000 })
      must(
        (await opened.panel.locator('[data-testid="npc-items-add-select"]').count()) === 0,
        '玩家卡面板不该再有「加物品」下拉（§31.5：玩家卡直接加物品被后端拒绝 40000）'
      )

      // 面板里的「从仓库取出」入口也要走通：卡固定、选仓库物品（背包类豁免散放校验）→ 取出成功
      await opened.panel.locator('[data-testid="player-items-from-warehouse"]').click()
      const takeDialog = playerPage.locator('[data-testid="warehouse-take-dialog"]')
      await takeDialog.waitFor({ state: 'visible', timeout: 15000 })
      // ⚠️ 弹窗可见时内部还是 skeleton；先等「固定卡」行可见再断言，不能立刻 `count()`
      // （P1-1：`count()` 不自动等待，实测内容晚约 160ms 才渲染）。
      const fixedCard = takeDialog.locator('[data-testid="warehouse-take-card-fixed"]')
      try {
        await fixedCard.waitFor({ state: 'visible', timeout: 15000 })
      } catch {
        throw new Error(
          '从玩家卡面板打开取货弹窗后，「固定的角色卡」应在 15s 内可见：' +
            '弹窗先渲染 skeleton、加载完仓库摘要与卡名后才出内容（`count()` 不会自动等待，不能在弹窗 visible 后立刻数）'
        )
      }
      must(
        (await fixedCard.count()) === 1,
        '从玩家卡面板打开取货弹窗时，角色卡应是固定的（不让再选别的卡）'
      )
      must(
        (await takeDialog.locator('[data-testid="warehouse-take-card-select"]').count()) === 0,
        '角色卡固定时不该再出现「选卡」下拉（只能取到打开面板的那张卡）'
      )
      await pickSelectByText(
        playerPage,
        takeDialog.locator('[data-testid="warehouse-take-item-select"]'),
        B24_DEMO_BACKPACK
      )
      await takeDialog.locator('[data-testid="warehouse-take-submit"]').click()
      await takeDialog.waitFor({ state: 'hidden', timeout: 15000 })
      await playerPage.waitForFunction(
        (name) =>
          Array.from(document.querySelectorAll('.npc-items-row')).some((r) => (r.textContent ?? '').includes(name)),
        B24_DEMO_BACKPACK,
        { timeout: 15000 }
      )
      wh = b24WarehouseOf((await apiProbe(playerPage, '/api/warehouse', 'GET')).body)
      must(
        !b24RowOf(wh.rows, backpackDef.itemId),
        `从面板取货也必须扣源：仓库不该再有背包行，实际 ${JSON.stringify(wh.rows.map((r) => r.itemName))}`
      )
      must(
        wh.usedVolume === (consumableDef.volume ?? 0) * 2,
        `从面板取走背包后已占体积应只剩药水 ${(consumableDef.volume ?? 0) * 2}：实际 ${JSON.stringify(
          wh.usedVolume
        )}`
      )

      await opened.itemsDialog.locator('.el-dialog__headerbtn').first().click()
      await opened.itemsDialog.waitFor({ state: 'hidden', timeout: 15000 })

      await playerPage.screenshot({ path: path.join(OUT, '42-warehouse-rules.png') })
      must(playerErrors.length === 0, `玩家仓库接口口径这条链路不该有未捕获异常：${playerErrors.join(' | ')}`)
    } finally {
      await playerContext.close()
    }
  }
)

// =====================================================================================
// （契约 §31.3 / §31.4 / §31.8）：店家仓库操作弹窗（第 43 条）
//
// 判据对应契约原文：
//   ① 战役成员行有「仓库」按钮 → 弹窗显示目标玩家**容量 / 已占**（`GET /api/warehouse/{userId}`）；
//   ② 调容量边界：**0 成功**（空仓库）、**999 成功**；**低于已占 → 40926**；**超范围 → 40000**；
//   ③ 发放：容量 0 时发武器 → **40017**；调到 999 后发放成功 → 玩家在 `/my-warehouse` **可见**。
//
// 跨组 40925 由后端测试覆盖（§31.8 原文：冒烟不构造两个组）。**管理员入口**（账号管理页玩家行）
// 也在本条验一次：与店家侧共用同一个 `StaffWarehouseDialog`（只传 userId），管理员不受组限制。
// =====================================================================================
await check(
  '批次24：店家在战役成员行调本组玩家容量（0/999 边界、低于已占 40926、超范围 40000）并发放后玩家仓库可见（§31.3/§31.4/§31.8）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length
    const targetNickname = `批次24冒烟玩家C-${RUN}`

    // ---------- ① 新玩家 + 店家拉进本轮战役（成员行才有「仓库」按钮）----------
    const reg = await b24RegisterPlayer(page, B24_T43_LOGIN, targetNickname)
    const targetUserId = reg.userId
    const addMember = await apiProbe(page, `/api/campaigns/${e2eCampaignId}/members`, 'POST', {
      userId: targetUserId
    })
    must(
      addMember.status === 200 && addMember.body?.code === 0,
      `店家拉人失败（同组应通过组闸）：${addMember.status}/${JSON.stringify(addMember.body)}`
    )

    // ---------- ② 战役详情 → 成员 tab → 该玩家行「仓库」按钮 → 弹窗摘要 ----------
    // （§54.10）：成员行在**管理页**
    await page.goto(`${BASE}/campaigns/${e2eCampaignId}/manage`, { waitUntil: 'domcontentloaded' })
    await page.waitForSelector('.el-table__row', { timeout: 15000 })
    const memberRow = page.locator('.el-table__row').filter({ hasText: targetNickname }).first()
    await memberRow.waitFor({ state: 'visible', timeout: 15000 })
    await memberRow.locator('[data-testid="campaign-member-warehouse"]').click()
    const dialog = page.locator('[data-testid="staff-warehouse-dialog"]')
    await dialog.waitFor({ state: 'visible', timeout: 15000 })
    await dialog.locator('[data-testid="staff-warehouse-summary"]').waitFor({ state: 'visible', timeout: 15000 })

    const capText = async () =>
      ((await dialog.locator('[data-testid="staff-warehouse-capacity"]').innerText()) ?? '').trim()
    const usedText = async () =>
      ((await dialog.locator('[data-testid="staff-warehouse-used"]').innerText()) ?? '').trim()

    must((await capText()) === '100', `新玩家仓库容量应是 100：实际「${await capText()}」`)
    must((await usedText()) === '0', `新玩家仓库已占应为 0：实际「${await usedText()}」`)

    const waitDialogNumber = async (testid, expected) => {
      await page.waitForFunction(
        ([id, want]) => document.querySelector(`[data-testid="${id}"]`)?.textContent?.trim() === want,
        [testid, String(expected)],
        { timeout: 15000 }
      )
    }
    const setCapacity = async (value) => {
      const input = dialog.locator('[data-testid="staff-warehouse-capacity-input"] input')
      await typeInto(input, String(value))
      // 先让输入框失焦提交值（el-input-number 的 change 提交在 blur 上），再点保存：
      // 否则可能拿旧值发请求，判据变成假红。
      await input.press('Tab')
      await dialog.locator('[data-testid="staff-warehouse-capacity-submit"]').click()
    }

    // ---------- ③ 容量 0 边界（空仓库）→ 成功 ----------
    await setCapacity(0)
    await waitDialogNumber('staff-warehouse-capacity', 0)
    must((await capText()) === '0', `容量调到 0 应成功（0 是合法边界）：实际「${await capText()}」`)

    // ---------- ④ 容量 0 时发放武器 → 40017（发放后体积超容量）----------
    const shopItems = (await apiProbe(page, '/api/items', 'GET')).body.data ?? []
    const weaponDef = shopItems.find((it) => it.itemName === B24_DEMO_WEAPON)
    must(
      !!weaponDef && weaponDef.itemType === 'WEAPON',
      `店家应能读到演示武器「${B24_DEMO_WEAPON}」（§26.2 读登录即可）：实际 ${JSON.stringify(
        shopItems.map((it) => it.itemName)
      )}`
    )
    await pickSelectByText(
      page,
      dialog.locator('[data-testid="staff-warehouse-grant-item-select"]'),
      B24_DEMO_WEAPON
    )
    await dialog.locator('[data-testid="staff-warehouse-grant-submit"]').click()
    const grantErr = dialog.locator('[data-testid="staff-warehouse-grant-error"]')
    await grantErr.waitFor({ state: 'visible', timeout: 15000 })
    must(
      ((await grantErr.innerText()) ?? '').includes('40017'),
      `容量 0 时发放武器必须 40017（§31.6）：实际「${(await grantErr.innerText()).trim()}」`
    )

    // ---------- ⑤ 容量 999 边界 → 成功；再发放成功，摘要已占 = 武器体积 ----------
    await setCapacity(999)
    await waitDialogNumber('staff-warehouse-capacity', 999)
    must((await capText()) === '999', `容量调到 999 应成功（999 是合法边界）：实际「${await capText()}」`)
    await dialog.locator('[data-testid="staff-warehouse-grant-submit"]').click()
    await waitDialogNumber('staff-warehouse-used', weaponDef.volume)
    must(
      (await usedText()) === String(weaponDef.volume),
      `发放武器后已占体积应 = ${weaponDef.volume}：实际「${await usedText()}」`
    )

    // ---------- ⑥ 低于已占 → 40926（被拒的调整不改变容量）----------
    await setCapacity(0)
    const capErr = dialog.locator('[data-testid="staff-warehouse-capacity-error"]')
    await capErr.waitFor({ state: 'visible', timeout: 15000 })
    must(
      ((await capErr.innerText()) ?? '').includes('40926'),
      `容量低于已占必须 40926（§31.6）：实际「${(await capErr.innerText()).trim()}」`
    )
    must((await capText()) === '999', `被拒的容量调整不该改变容量（仍是 999）：实际「${await capText()}」`)

    // ---------- ⑦ 恢复到 100（合法且高于已占）----------
    await setCapacity(100)
    await waitDialogNumber('staff-warehouse-capacity', 100)
    must((await capText()) === '100', `容量应能恢复为 100：实际「${await capText()}」`)

    // ---------- ⑧ 超范围 40000（界面输入框卡在 0~999，直接打接口验后端防线）----------
    for (const bad of [1000, -1]) {
      const probe = await apiProbe(page, `/api/warehouse/${targetUserId}/capacity`, 'PUT', { capacity: bad })
      must(
        probe.status === 400 && probe.body?.code === 40000,
        `容量 ${bad} 必须 400/40000（§31.4：0~999）：实际 ${probe.status}/${JSON.stringify(probe.body)}`
      )
    }

    // 关闭弹窗（避免遮住成员表；'关闭' 是弹窗 footer 的主按钮）
    await dialog.locator('.el-dialog__footer').getByRole('button', { name: '关闭' }).click()
    await dialog.waitFor({ state: 'hidden', timeout: 15000 })

    // ---------- ⑨ 管理员入口（同一组件、不受组限制）：账号管理玩家行也有「仓库」按钮 ----------
    const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const adminPage = await adminContext.newPage()
    const adminErrors = []
    adminPage.on('pageerror', (e) => adminErrors.push(e.message))
    try {
      await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      await adminPage.goto(`${BASE}/admin/shops`, { waitUntil: 'domcontentloaded' })
      // 按**本轮新玩家的登录名**定位行：账号管理列表含历史账号，名字带 RUN 才唯一
      const playerRow = adminPage.locator('.el-table__row').filter({ hasText: B24_T43_LOGIN }).first()
      await playerRow.waitFor({ state: 'visible', timeout: 15000 })
      await playerRow.locator('[data-testid="admin-shop-warehouse"]').click()
      const adminDialog = adminPage.locator('[data-testid="staff-warehouse-dialog"]')
      await adminDialog.waitFor({ state: 'visible', timeout: 15000 })
      await adminDialog
        .locator('[data-testid="staff-warehouse-summary"]')
        .waitFor({ state: 'visible', timeout: 15000 })
      must(
        ((await adminDialog.locator('[data-testid="staff-warehouse-capacity"]').innerText()) ?? '').trim() === '100',
        '管理员「账号管理」玩家行的仓库弹窗应显示目标玩家容量（100）'
      )
      must(
        ((await adminDialog.locator('[data-testid="staff-warehouse-used"]').innerText()) ?? '').trim() ===
          String(weaponDef.volume),
        `管理员仓库弹窗已占体积应 = 武器体积 ${weaponDef.volume}`
      )
      must(adminErrors.length === 0, `管理员仓库弹窗不该有未捕获异常：${adminErrors.join(' | ')}`)
    } finally {
      await adminContext.close()
    }

    // ---------- ⑩ 玩家登录 → /my-warehouse 看到发放的物品（§31.8「发放后玩家仓库可见」）----------
    const playerContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const playerPage = await playerContext.newPage()
    const playerErrors = []
    playerPage.on('pageerror', (e) => playerErrors.push(e.message))
    try {
      await loginOn(playerPage, B24_T43_LOGIN, B24_PLAYER_PASSWORD)
      await playerPage.goto(`${BASE}/my-warehouse`, { waitUntil: 'domcontentloaded' })
      await playerPage
        .locator('[data-testid="my-warehouse-page"]')
        .waitFor({ state: 'visible', timeout: 15000 })
      await b24WaitWarehouseNumber(playerPage, 'my-warehouse-capacity', 100)
      await b24WaitWarehouseNumber(playerPage, 'my-warehouse-used', weaponDef.volume)
      must(
        ((await b24WarehouseRow(playerPage, B24_DEMO_WEAPON).innerText()) ?? '').includes(B24_DEMO_WEAPON),
        `店家发放后玩家仓库页应能看到「${B24_DEMO_WEAPON}」行`
      )
      await playerPage.screenshot({ path: path.join(OUT, '43-warehouse-staff.png') })
      must(playerErrors.length === 0, `玩家仓库页不该有未捕获异常：${playerErrors.join(' | ')}`)
    } finally {
      await playerContext.close()
    }

    const fresh = pageErrors.slice(before)
    must(fresh.length === 0, `店家仓库弹窗这条链路不该有未捕获异常：${fresh.join(' | ')}`)
  }
)

// =====================================================================================
// （契约 §32）：货币 / 价格表 / 购买 / 出售 / 玩家间交易（第 44–46 条）
//
// 三条判据都走**真实浏览器链路**（界面点击 + 接口探针交叉验证），每条都自证「真跑了」：
//   44：管理员建**货币物品 + 商品 + 未定价物品** → 店家在「价格表」页界面定价 →
//       玩家商店看到**本组最低价** → 界面购买 → 仓库货币减少 / 商品入仓 / 体积对 / 记录对；
//   45：玩家在「我的仓库」行内**出售** → 回收价 = floor(最低价 / 2)、货币入仓、物品扣减 →
//       未定价物品的负控（商店不出现 / 直调 buy 40000 / 仓库出售弹窗提示未定价且提交禁用 / 直调 sell 40000）；
//   46：P2P：A 界面发起**纯赠予** → B 界面确认 → 双方仓库转移；B 界面**拒绝**另一笔 → REJECTED 不转移；
//       A 与自己交易 → 40929。
//
// 依赖（都是本批次内自建的，不吃历史数据）：
// - 物品由**管理员在「物品定义」页用界面**建（第 44 条验新增的货币入口：类型选「货币」后
//   体积自动 0 且锁定、可堆叠自动 1 且锁定，提交 `isCurrency = 1`；商品 / 未定价物品复用
//   `createItemViaUi` 建 MATERIAL）；第 46 条的交换物仍用管理员令牌直调建（它不验物品 UI）；
// - 玩家账号**现注册**（`b24RegisterPlayer`，沿用 helper），货币 / 物品由店家发放进仓库
//   （`b24ShopGrant`，发放接口）；
// - 价格由**店家 UI**在 `/shop-prices` 设定（第 44 条同时验价格表页），管理员价格表的「切换店家」
//   下拉也在第 44 条验一次。
// =====================================================================================

/** 本批名称都带 `RUN`：每次运行真的重新建物品 / 账号，不撞历史数据。 */
const B25_CURRENCY_NAME = `批次25冒烟货币-${RUN}`
const B25_GOODS_NAME = `批次25冒烟商品-${RUN}`
const B25_UNPRICED_NAME = `批次25冒烟未定价-${RUN}`
const B25_TRADE_ITEM_NAME = `批次25冒烟交换物-${RUN}`
const B25_P1_LOGIN = `b25buyer${RUN}`
const B25_A_LOGIN = `b25p2pa${RUN}`
const B25_B_LOGIN = `b25p2pb${RUN}`

/** 44 / 45 共享的本批对象 id（46 自己建交换物，尽量少依赖前一条的中间状态）。 */
const B25 = { currencyId: '', goodsId: '', unpricedId: '', shopId: '', p1Id: '', aId: '', bId: '' }

/** 管理员建物品（`POST /api/items`，§26.2 + §32.2 的货币约束）。 */
async function b25CreateItem(adminPage, body) {
  const probe = await apiProbe(adminPage, '/api/items', 'POST', body)
  must(
    probe.status === 200 && probe.body?.code === 0,
    `管理员建物品「${body.itemName}」失败：${probe.status}/${JSON.stringify(probe.body)}`
  )
  return probe.body.data
}

/** 非货币物品的通用请求体（MATERIAL、体积 / 可堆叠可指定；货币见第 44 条内联 body）。 */
function b25MaterialBody(itemName, volume, stackable) {
  return {
    itemName,
    itemType: 'MATERIAL',
    isCurrency: 0,
    armorPart: null,
    volume,
    capacity: null,
    itemDesc: null,
    effectDesc: null,
    stackable,
    effects: []
  }
}

/** 打开「我的仓库」并等页面可见（仓库数据异步加载，后续断言各自等目标元素）。 */
async function b25OpenWarehouse(playerPage) {
  await playerPage.goto(`${BASE}/my-warehouse`, { waitUntil: 'domcontentloaded' })
  await playerPage.locator('[data-testid="my-warehouse-page"]').waitFor({ state: 'visible', timeout: 15000 })
}

/** 仓库页上某物品行的数量文本（行定位用行文本里的物品名）。 */
async function b25WarehouseQtyText(playerPage, itemName) {
  const row = playerPage.locator('.el-table__row').filter({ hasText: itemName }).first()
  await row.waitFor({ state: 'visible', timeout: 15000 })
  return ((await row.locator('[data-testid="my-warehouse-row-qty"]').innerText()) ?? '').trim()
}

/** 等仓库页上某物品行的数量到期望值（页面异步刷新：等条件，不用固定 sleep）。 */
async function b25WaitWarehouseQty(playerPage, itemName, expected) {
  await playerPage.waitForFunction(
    ([name, want]) =>
      Array.from(document.querySelectorAll('.el-table__row')).some(
        (r) =>
          (r.textContent ?? '').includes(name) &&
          (r.querySelector('[data-testid="my-warehouse-row-qty"]')?.textContent ?? '').trim() === want
      ),
    [itemName, String(expected)],
    { timeout: 15000 }
  )
}

/**
 * 远程搜索型 `el-select`（选玩家）：点开 → 在它自己的输入框里敲关键字 → 等自己的下拉 → 按文案选。
 *
 * 为什么不能用 `pickSelectByText`：那是给**普通**下拉的，不会触发 `remote-method`；选人接口
 * `GET /api/players?keyword=` 要求关键字 **≥ 2 字**才有结果。
 */
async function b25PickRemotePlayer(target, selectLocator, keyword, optionText) {
  await waitForNoVisibleDropdown(target)
  await selectLocator.click()
  const input = selectLocator.locator('input').first()
  await input.fill(keyword)
  const dropdown = target.locator('.el-select-dropdown:visible').first()
  await dropdown.waitFor({ state: 'visible', timeout: 15000 })
  const option = dropdown.getByRole('option', { name: optionText }).first()
  await option.waitFor({ state: 'visible', timeout: 15000 }).catch(async () => {
    const all = await dropdown
      .getByRole('option')
      .allInnerTexts()
      .catch(() => [])
    throw new Error(`远程搜索「${keyword}」后没有「${optionText}」选项：实际 ${JSON.stringify(all)}`)
  })
  try {
    await option.click({ timeout: 5000 })
  } catch {
    await option.click({ force: true })
  }
  await selectLocator.press('Escape')
}

// ---------- 第 44 条：管理员界面建货币/商品 → 店家定价 → 玩家商店购买 ----------
await check(
  '批次25：管理员在物品定义页用界面建货币物品（选类型=货币 → 体积/堆叠自动锁定）与商品、店家在价格表定价 → 玩家商店看到本组最低价 → 购买后仓库货币减少、商品入仓、数量与体积对（§32.2/§32.4/§32.5/§32.8）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 管理员：**在物品定义页用界面**建货币物品（新增的 isCurrency 入口）----------
    const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const adminPage = await adminContext.newPage()
    const adminErrors = []
    adminPage.on('pageerror', (e) => adminErrors.push(e.message))
    try {
      await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      await adminPage.goto(`${BASE}/items`, { waitUntil: 'domcontentloaded' })
      await adminPage.locator('[data-testid="item-create-button"]').waitFor({ state: 'visible', timeout: 15000 })
      await adminPage.locator('[data-testid="item-create-button"]').click()
      const itemDialog = adminPage.locator('.el-dialog').filter({ hasText: '新建物品' }).first()
      await itemDialog.waitFor({ state: 'visible', timeout: 15000 })
      await itemDialog.locator('[data-testid="item-name-input"]').fill(B25_CURRENCY_NAME)
      await pickSelectByText(adminPage, itemDialog.locator('[data-testid="item-type-select"]'), '货币')

      // 选「货币」后：体积被禁用且值 0、可堆叠被禁用且为开（校验 47 的前端镜像）
      const volumeInput = itemDialog.locator('[data-testid="item-volume-input"] input')
      await adminPage.waitForFunction(
        () => document.querySelector('[data-testid="item-volume-input"] input')?.value?.trim() === '0',
        null,
        { timeout: 15000 }
      )
      must(await volumeInput.isDisabled(), '货币物品的体积输入必须被锁定（固定 0）')
      must(
        ((await volumeInput.inputValue()) ?? '').trim() === '0',
        `货币物品的体积应自动为 0：实际「${((await volumeInput.inputValue()) ?? '').trim()}」`
      )
      const stackSwitchInput = itemDialog.locator('[data-testid="item-stackable-switch"] input')
      must(await stackSwitchInput.isDisabled(), '货币物品的可堆叠开关必须被锁定')
      must(await stackSwitchInput.isChecked(), '货币物品的可堆叠应自动为「开」')
      must(
        await itemDialog.locator('[data-testid="item-volume-locked-tip"]').isVisible(),
        '货币物品应显示「体积固定 0（已锁定）」说明'
      )
      must(
        await itemDialog.locator('[data-testid="item-stackable-locked-tip"]').isVisible(),
        '货币物品应显示「必须可堆叠（已锁定）」说明'
      )
      await itemDialog.locator('[data-testid="item-submit"]').click()
      await itemDialog.waitFor({ state: 'hidden', timeout: 15000 })
      await waitForRowText(adminPage, B25_CURRENCY_NAME)
      const currencyRow = adminPage.locator('.el-table__row').filter({ hasText: B25_CURRENCY_NAME }).first()
      await currencyRow.waitFor({ state: 'visible', timeout: 15000 })
      must(
        (await currencyRow.locator('[data-testid="item-currency-tag"]').count()) === 1,
        '货币物品在列表里应有「货币」标签（§32.2）'
      )
      const currencyDefProbe = await apiProbe(adminPage, '/api/items', 'GET')
      must(
        currencyDefProbe.body?.code === 0,
        `管理员读物品列表失败：${JSON.stringify(currencyDefProbe.body)}`
      )
      const currencyDef = (currencyDefProbe.body.data ?? []).find((it) => it.itemName === B25_CURRENCY_NAME)
      must(
        !!currencyDef?.itemId,
        `货币物品应已创建：实际 ${JSON.stringify((currencyDefProbe.body.data ?? []).map((it) => it.itemName))}`
      )
      must(
        currencyDef.itemType === 'CURRENCY' && currencyDef.isCurrency === 1,
        `接口确认货币物品（§32.2 校验 47）：itemType=${currencyDef.itemType} isCurrency=${currencyDef.isCurrency}`
      )
      must(currencyDef.volume === 0, `货币物品体积应为 0：实际 ${currencyDef.volume}`)
      must(currencyDef.stackable === 1, `货币物品应可堆叠：实际 ${currencyDef.stackable}`)
      B25.currencyId = currencyDef.itemId

      // 商品 / 未定价物品也用界面建（复用 createItemViaUi，MATERIAL 类型）
      await createItemViaUi(adminPage, { name: B25_GOODS_NAME, typeLabel: '材料', volume: 1, stackable: true })
      await createItemViaUi(adminPage, { name: B25_UNPRICED_NAME, typeLabel: '材料', volume: 1, stackable: false })
      const defsProbe = await apiProbe(adminPage, '/api/items', 'GET')
      const createdDefs = defsProbe.body?.data ?? []
      const goodsDef = createdDefs.find((it) => it.itemName === B25_GOODS_NAME)
      must(
        !!goodsDef?.itemId,
        `商品应已创建：实际 ${JSON.stringify(createdDefs.map((it) => it.itemName))}`
      )
      B25.goodsId = goodsDef.itemId
      must(
        goodsDef.itemType === 'MATERIAL' && goodsDef.volume === 1 && goodsDef.isCurrency === 0,
        `商品应是 MATERIAL、体积 1、isCurrency 0：实际 ${JSON.stringify({
          t: goodsDef.itemType,
          v: goodsDef.volume,
          c: goodsDef.isCurrency
        })}`
      )
      const unpricedDef = createdDefs.find((it) => it.itemName === B25_UNPRICED_NAME)
      must(
        !!unpricedDef?.itemId,
        `未定价物品应已创建：实际 ${JSON.stringify(createdDefs.map((it) => it.itemName))}`
      )
      B25.unpricedId = unpricedDef.itemId

      // 管理员价格表页（§32.8）：能进、能看到「选择店家」下拉且列出 SHOP 账号（管理员可代任意店家）
      // 先等「店家列表」这个请求回来再开下拉：否则下拉可能还停在「暂无数据」，选项读出来是空数组。
      const adminShopsLoaded = adminPage.waitForResponse(
        (r) => r.request().method() === 'GET' && new URL(r.url()).pathname === '/api/admin/users',
        { timeout: 15000 }
      )
      await adminPage.goto(`${BASE}/shop-prices`, { waitUntil: 'domcontentloaded' })
      await adminPage.locator('[data-testid="shop-price-page"]').waitFor({ state: 'visible', timeout: 15000 })
      const adminShopsResp = await adminShopsLoaded.catch(() => null)
      must(
        !!adminShopsResp && adminShopsResp.ok(),
        `管理员价格表应拉取「店家列表」(/api/admin/users?userType=SHOP)：实际 ${
          adminShopsResp ? adminShopsResp.status() : '15s 内没等到该请求'
        }`
      )
      const adminShopSelect = adminPage.locator('[data-testid="shop-price-shop-select"]')
      await adminShopSelect.waitFor({ state: 'visible', timeout: 15000 })
      const adminShopOptions = await selectOptionTexts(adminPage, adminShopSelect)
      must(
        adminShopOptions.some((t) => t.includes(USER)),
        `管理员价格表应能切换店家（下拉里应有演示店家 ${USER}）：实际 ${JSON.stringify(adminShopOptions)}`
      )
      await pickSelectByText(adminPage, adminShopSelect, USER)
      must(adminErrors.length === 0, `管理员价格表页不该有未捕获异常：${adminErrors.join(' | ')}`)
    } finally {
      await adminContext.close()
    }

    // ---------- ② 店家：在价格表页给（商品 × 货币）定价 100 ----------
    const me = await apiProbe(page, '/api/users/me', 'GET')
    must(me.status === 200 && me.body?.code === 0, `店家读本人资料失败：${me.status}/${JSON.stringify(me.body)}`)
    B25.shopId = me.body.data.userId
    await page.goto(`${BASE}/shop-prices`, { waitUntil: 'domcontentloaded' })
    await page.locator('[data-testid="shop-price-page"]').waitFor({ state: 'visible', timeout: 15000 })
    // 店家：等「归属店家（自己）」这个只读锚点出现，说明页面已拿到自己的 shopId（避免挂载竞态）
    await page.locator('[data-testid="shop-price-shop-fixed"]').waitFor({ state: 'visible', timeout: 15000 })
    const priceMenu = page.locator('.el-menu-item').filter({ hasText: '价格表' })
    await priceMenu.first().waitFor({ state: 'visible', timeout: 15000 })
    must((await priceMenu.count()) > 0, '店家菜单应有「价格表」入口（§32.8）')

    await page.locator('[data-testid="shop-price-add-button"]').click()
    const editDialog = page.locator('[data-testid="price-edit-dialog"]')
    await editDialog.waitFor({ state: 'visible', timeout: 15000 })
    await pickSelectByText(page, editDialog.locator('[data-testid="price-edit-item-select"]'), B25_GOODS_NAME)
    await pickSelectByText(page, editDialog.locator('[data-testid="price-edit-currency-select"]'), B25_CURRENCY_NAME)
    await typeInto(editDialog.locator('[data-testid="price-edit-price"] input'), '100')
    await editDialog.locator('[data-testid="price-edit-submit"]').click()
    await editDialog.waitFor({ state: 'hidden', timeout: 15000 })
    await page.waitForFunction(
      (name) =>
        Array.from(document.querySelectorAll('[data-testid="shop-price-row-item"]')).some((e) =>
          (e.textContent ?? '').includes(name)
        ),
      B25_GOODS_NAME,
      { timeout: 15000 }
    )
    const priceRow = page.locator('.el-table__row').filter({ hasText: B25_GOODS_NAME }).first()
    must(
      ((await priceRow.locator('[data-testid="shop-price-row-currency"]').innerText()) ?? '').trim() ===
        B25_CURRENCY_NAME,
      '价格表行应显示计价货币名'
    )
    must(
      ((await priceRow.locator('[data-testid="shop-price-row-price"]').innerText()) ?? '').trim() === '100',
      `价格表行单价应为 100：实际「${(await priceRow.locator('[data-testid="shop-price-row-price"]').innerText()).trim()}」`
    )
    const priceApi = await apiProbe(page, `/api/shop/${B25.shopId}/prices`, 'GET')
    must(
      priceApi.status === 200 && priceApi.body?.code === 0 && Array.isArray(priceApi.body.data),
      `店家读价格行失败：${priceApi.status}/${JSON.stringify(priceApi.body)}`
    )
    const priced = priceApi.body.data.find(
      (r) => r.itemId === B25.goodsId && r.currencyItemId === B25.currencyId
    )
    must(!!priced && priced.price === 100, `接口里应有 (商品, 货币, 100) 这条价格行：实际 ${JSON.stringify(priced)}`)

    // ---------- ③ 新玩家 + 店家发放货币 1000 ----------
    const playerContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const playerPage = await playerContext.newPage()
    const playerErrors = []
    playerPage.on('pageerror', (e) => playerErrors.push(e.message))
    try {
      const reg = await b24RegisterPlayer(playerPage, B25_P1_LOGIN, `批次25冒烟玩家1-${RUN}`)
      B25.p1Id = reg.userId
      await loginOn(playerPage, B25_P1_LOGIN, B24_PLAYER_PASSWORD)
      await ensureShopSession()
      const granted = await b24ShopGrant(page, B25.p1Id, B25.currencyId, 1000)
      must(
        granted.usedVolume === 0,
        `货币体积 0、不占容量：发放 1000 货币后 usedVolume 应为 0，实际 ${JSON.stringify(granted.usedVolume)}`
      )

      // ---------- ④ 玩家商店：菜单入口 + 本组最低价 + 未定价不出现 ----------
      await playerPage.goto(`${BASE}/shop`, { waitUntil: 'domcontentloaded' })
      await playerPage.locator('[data-testid="shop-page"]').waitFor({ state: 'visible', timeout: 15000 })
      for (const label of ['商店', '交易']) {
        const entry = playerPage.locator('.el-menu-item').filter({ hasText: label })
        await entry.first().waitFor({ state: 'visible', timeout: 15000 })
        must((await entry.count()) > 0, `玩家菜单应有「${label}」入口（§32.8）`)
      }
      await playerPage.waitForFunction(
        (name) =>
          Array.from(document.querySelectorAll('[data-testid="shop-row-name"]')).some((e) =>
            (e.textContent ?? '').includes(name)
          ),
        B25_GOODS_NAME,
        { timeout: 15000 }
      )
      const shopRow = playerPage.locator('.el-table__row').filter({ hasText: B25_GOODS_NAME }).first()
      const shownPrice = ((await shopRow.locator('[data-testid="shop-row-price"]').innerText()) ?? '').trim()
      must(
        shownPrice.includes(B25_CURRENCY_NAME) && shownPrice.includes('100'),
        `商店应显示「货币 最低价」= ${B25_CURRENCY_NAME} 100：实际「${shownPrice}」`
      )
      must(
        (await playerPage.locator('[data-testid="shop-row-name"]').filter({ hasText: B25_UNPRICED_NAME }).count()) === 0,
        '未定价物品不该出现在商店列表（§32.4「无价不出现」）'
      )

      // ---------- ⑤ 购买 2 件：弹窗显示单价 / 合计，提交后仓库真值对 ----------
      await shopRow.locator('[data-testid="shop-buy-button"]').click()
      const buyDialog = playerPage.locator('[data-testid="buy-dialog"]')
      await buyDialog.waitFor({ state: 'visible', timeout: 15000 })
      await buyDialog.locator('[data-testid="buy-item-name"]').waitFor({ state: 'visible', timeout: 15000 })
      must(
        ((await buyDialog.locator('[data-testid="buy-item-name"]').innerText()) ?? '').trim() === B25_GOODS_NAME,
        '购买弹窗里应是点的那件商品'
      )
      must(
        ((await buyDialog.locator('[data-testid="buy-total"]').innerText()) ?? '').trim() === '100',
        '购买弹窗默认 1 件时合计应 = 单价 100'
      )
      await typeInto(buyDialog.locator('[data-testid="buy-qty"] input'), '2')
      await playerPage.waitForFunction(
        () => document.querySelector('[data-testid="buy-total"]')?.textContent?.trim() === '200',
        null,
        { timeout: 15000 }
      )
      await buyDialog.locator('[data-testid="buy-submit"]').click()
      await buyDialog.waitFor({ state: 'hidden', timeout: 15000 })

      // 接口真值：货币 1000-200=800；商品 2；usedVolume = 商品体积 1 × 2
      const wh = b24WarehouseOf((await apiProbe(playerPage, '/api/warehouse', 'GET')).body)
      const currencyRow = b24RowOf(wh.rows, B25.currencyId)
      must(
        currencyRow?.quantity === 800,
        `购买后仓库货币数量应 1000-200=800：实际 ${JSON.stringify(currencyRow?.quantity)}`
      )
      const goodsRow = b24RowOf(wh.rows, B25.goodsId)
      must(goodsRow?.quantity === 2, `购买后商品应入仓 2 件：实际 ${JSON.stringify(goodsRow?.quantity)}`)
      must(
        wh.usedVolume === 2,
        `购买后已占体积应 = 商品体积 1 × 2 = 2（货币体积 0）：实际 ${JSON.stringify(wh.usedVolume)}`
      )

      // 界面真值：/my-warehouse 两行数量
      await b25OpenWarehouse(playerPage)
      await b24WaitWarehouseNumber(playerPage, 'my-warehouse-used', 2)
      await b25WaitWarehouseQty(playerPage, B25_CURRENCY_NAME, 800)
      await b25WaitWarehouseQty(playerPage, B25_GOODS_NAME, 2)

      // ---------- ⑥ 交易记录：BUY / COMPLETED，明细 OUT 货币 200、IN 商品 2 ----------
      const recordsProbe = await apiProbe(playerPage, '/api/trades', 'GET')
      must(
        recordsProbe.status === 200 && recordsProbe.body?.code === 0,
        `玩家读交易记录失败：${recordsProbe.status}/${JSON.stringify(recordsProbe.body)}`
      )
      const buyTrade = (recordsProbe.body.data ?? []).find(
        (t) =>
          t.tradeType === 'BUY' &&
          (t.details ?? []).some((d) => d.itemId === B25.goodsId && d.direction === 'IN' && d.quantity === 2)
      )
      must(!!buyTrade, `交易记录里应有 BUY 且 IN 商品×2 的那条：实际 ${JSON.stringify(recordsProbe.body.data)}`)
      must(buyTrade.status === 'COMPLETED', `购买交易状态应为 COMPLETED：实际 ${JSON.stringify(buyTrade.status)}`)
      const outDetail = (buyTrade.details ?? []).find((d) => d.direction === 'OUT')
      must(
        !!outDetail && outDetail.itemId === B25.currencyId && outDetail.quantity === 200,
        `购买明细 OUT 应是货币 ×200（单价 100 × 2）：实际 ${JSON.stringify(outDetail)}`
      )

      // 交易页界面：记录表里有这笔（明细文本带商品名）
      await playerPage.goto(`${BASE}/trades`, { waitUntil: 'domcontentloaded' })
      await playerPage.locator('[data-testid="trade-page"]').waitFor({ state: 'visible', timeout: 15000 })
      await playerPage.waitForFunction(
        (name) =>
          Array.from(document.querySelectorAll('[data-testid="trade-record-details"]')).some((e) =>
            (e.textContent ?? '').includes(name)
          ),
        B25_GOODS_NAME,
        { timeout: 15000 }
      )

      await playerPage.screenshot({ path: path.join(OUT, '44-shop-buy.png') })
      must(playerErrors.length === 0, `玩家商店 / 购买这条链路不该有未捕获异常：${playerErrors.join(' | ')}`)
    } finally {
      await playerContext.close()
    }

    const fresh = pageErrors.slice(before)
    must(fresh.length === 0, `店家价格表这条链路不该有未捕获异常：${fresh.join(' | ')}`)
  }
)

// ---------- 第 45 条：出售（回收价 50%）与未定价负控 ----------
await check(
  '批次25：玩家出售 → 回收价 = floor(最低价 / 2)、货币入仓、物品扣减；未定价物品不能买卖（负控 40000）（§32.4/§32.5/§32.8）',
  async () => {
    const playerContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const playerPage = await playerContext.newPage()
    const playerErrors = []
    playerPage.on('pageerror', (e) => playerErrors.push(e.message))
    try {
      await ensureShopSession()
      await loginOn(playerPage, B25_P1_LOGIN, B24_PLAYER_PASSWORD)
      must(
        !!B25.currencyId && !!B25.goodsId && !!B25.p1Id,
        '第 45 条依赖第 44 条建的货币/商品/玩家与价格（若 44 红，本条会连带红）'
      )

      // ---------- ① 我的仓库 → 商品行「出售」：回收价 = floor(100 / 2) = 50 ----------
      await b25OpenWarehouse(playerPage)
      const goodsRow = playerPage.locator('.el-table__row').filter({ hasText: B25_GOODS_NAME }).first()
      await goodsRow.waitFor({ state: 'visible', timeout: 15000 })
      await goodsRow.locator('[data-testid="my-warehouse-row-sell"]').click()
      const sellDialog = playerPage.locator('[data-testid="sell-dialog"]')
      await sellDialog.waitFor({ state: 'visible', timeout: 15000 })
      // 弹窗内容在异步拉价后才有（先 skeleton）：等「物品名」可见再断言
      await sellDialog.locator('[data-testid="sell-item-name"]').waitFor({ state: 'visible', timeout: 15000 })
      must(
        ((await sellDialog.locator('[data-testid="sell-unit-recovery"]').innerText()) ?? '').trim() === '50',
        `回收单价应 = floor(本组最低价 100 / 2) = 50：实际「${(
          await sellDialog.locator('[data-testid="sell-unit-recovery"]').innerText()
        ).trim()}」`
      )
      must(
        ((await sellDialog.locator('[data-testid="sell-total"]').innerText()) ?? '').trim() === '50',
        '出售 1 件时合计回收价应 = 50'
      )
      await sellDialog.locator('[data-testid="sell-submit"]').click()
      await sellDialog.waitFor({ state: 'hidden', timeout: 15000 })

      // 接口真值：商品 2-1=1；货币 800+50=850；usedVolume = 1
      const wh = b24WarehouseOf((await apiProbe(playerPage, '/api/warehouse', 'GET')).body)
      must(
        b24RowOf(wh.rows, B25.goodsId)?.quantity === 1,
        `出售后商品数量应 2-1=1：实际 ${JSON.stringify(b24RowOf(wh.rows, B25.goodsId)?.quantity)}`
      )
      must(
        b24RowOf(wh.rows, B25.currencyId)?.quantity === 850,
        `出售后货币应 800+50=850：实际 ${JSON.stringify(b24RowOf(wh.rows, B25.currencyId)?.quantity)}`
      )
      must(wh.usedVolume === 1, `出售后已占体积应 = 1：实际 ${JSON.stringify(wh.usedVolume)}`)
      await b25WaitWarehouseQty(playerPage, B25_CURRENCY_NAME, 850)
      await b25WaitWarehouseQty(playerPage, B25_GOODS_NAME, 1)

      // 记录：SELL / COMPLETED，明细 OUT 商品×1、IN 货币×50
      const recordsProbe = await apiProbe(playerPage, '/api/trades', 'GET')
      const sellTrade = (recordsProbe.body.data ?? []).find(
        (t) =>
          t.tradeType === 'SELL' &&
          (t.details ?? []).some((d) => d.itemId === B25.goodsId && d.direction === 'OUT' && d.quantity === 1)
      )
      must(!!sellTrade, `交易记录里应有 SELL 且 OUT 商品×1 的那条：实际 ${JSON.stringify(recordsProbe.body.data)}`)
      must(sellTrade.status === 'COMPLETED', `出售交易状态应为 COMPLETED：实际 ${JSON.stringify(sellTrade.status)}`)
      const inDetail = (sellTrade.details ?? []).find((d) => d.direction === 'IN')
      must(
        !!inDetail && inDetail.itemId === B25.currencyId && inDetail.quantity === 50,
        `出售明细 IN 应是货币 ×50（floor(100/2) × 1）：实际 ${JSON.stringify(inDetail)}`
      )

      // ---------- ② 未定价负控 ----------
      // 店家先把「未定价物品」发 1 件进玩家仓库（后面验仓库出售弹窗的未定价提示）
      await ensureShopSession()
      await b24ShopGrant(page, B25.p1Id, B25.unpricedId, 1)

      // ②-1 玩家商店列表不含未定价物品（§32.4「无价不出现」）
      const shopPrices = await apiProbe(playerPage, '/api/shop/prices', 'GET')
      must(
        shopPrices.status === 200 && shopPrices.body?.code === 0,
        `玩家读商店价失败：${shopPrices.status}/${JSON.stringify(shopPrices.body)}`
      )
      must(
        !(shopPrices.body.data ?? []).some((it) => it.itemId === B25.unpricedId),
        `未定价物品不该出现在 GET /api/shop/prices：实际 ${JSON.stringify(
          (shopPrices.body.data ?? []).map((it) => it.itemName)
        )}`
      )

      // ②-2 直调购买未定价物品 → 400/40000（后端最终防线）
      const buyProbe = await apiProbe(playerPage, '/api/trade/buy', 'POST', {
        itemId: B25.unpricedId,
        quantity: 1,
        currencyItemId: B25.currencyId
      })
      must(
        buyProbe.status === 400 && buyProbe.body?.code === 40000,
        `购买未定价物品必须 400/40000（§32.5 判序①）：实际 ${buyProbe.status}/${JSON.stringify(buyProbe.body)}`
      )

      // ②-3 仓库「出售」未定价物品：弹窗提示「未定价」且提交禁用（不发出必然 40000 的请求）
      await b25OpenWarehouse(playerPage)
      const unpricedRow = playerPage.locator('.el-table__row').filter({ hasText: B25_UNPRICED_NAME }).first()
      await unpricedRow.waitFor({ state: 'visible', timeout: 15000 })
      await unpricedRow.locator('[data-testid="my-warehouse-row-sell"]').click()
      const sellDialog2 = playerPage.locator('[data-testid="sell-dialog"]')
      await sellDialog2.waitFor({ state: 'visible', timeout: 15000 })
      await sellDialog2.locator('[data-testid="sell-unpriced"]').waitFor({ state: 'visible', timeout: 15000 })
      must(
        await sellDialog2.locator('[data-testid="sell-submit"]').isDisabled(),
        '未定价物品的出售提交必须禁用（不允许发出必然 40000 的请求）'
      )

      // ②-4 直调出售未定价物品 → 400/40000（后端最终防线）
      const sellProbe = await apiProbe(playerPage, '/api/trade/sell', 'POST', {
        itemId: B25.unpricedId,
        quantity: 1,
        currencyItemId: B25.currencyId
      })
      must(
        sellProbe.status === 400 && sellProbe.body?.code === 40000,
        `出售未定价物品必须 400/40000（§32.5 出售判序①）：实际 ${sellProbe.status}/${JSON.stringify(sellProbe.body)}`
      )
      await sellDialog2.locator('.el-dialog__footer').getByRole('button', { name: '取消' }).click()
      await sellDialog2.waitFor({ state: 'hidden', timeout: 15000 })

      await playerPage.screenshot({ path: path.join(OUT, '45-sell.png') })
      must(playerErrors.length === 0, `出售 / 未定价负控这条链路不该有未捕获异常：${playerErrors.join(' | ')}`)
    } finally {
      await playerContext.close()
    }
  }
)

// ---------- 第 46 条：玩家间交易（P2P）----------
await check(
  '批次25：P2P 发起（纯赠予）→ 对方确认后双方仓库转移；拒绝另一笔 → REJECTED 不转移；自己交易 → 40929（§32.4/§32.5/§32.8）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 管理员建交换物；两个同组新玩家各发不同数量 ----------
    const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const adminPage = await adminContext.newPage()
    try {
      await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      const tradeItem = await b25CreateItem(adminPage, b25MaterialBody(B25_TRADE_ITEM_NAME, 1, 1))
      must(!!tradeItem?.itemId, `建交换物失败：${JSON.stringify(tradeItem)}`)
      const tradeItemId = tradeItem.itemId

      // 两个玩家（同一演示组 → 组闸应通过）
      const paContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
      const pa = await paContext.newPage()
      const paErrors = []
      pa.on('pageerror', (e) => paErrors.push(e.message))
      const pbContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
      const pb = await pbContext.newPage()
      const pbErrors = []
      pb.on('pageerror', (e) => pbErrors.push(e.message))
      try {
        const regA = await b24RegisterPlayer(pa, B25_A_LOGIN, `批次25冒烟交易A-${RUN}`)
        B25.aId = regA.userId
        const regB = await b24RegisterPlayer(pb, B25_B_LOGIN, `批次25冒烟交易B-${RUN}`)
        B25.bId = regB.userId
        await loginOn(pa, B25_A_LOGIN, B24_PLAYER_PASSWORD)
        await loginOn(pb, B25_B_LOGIN, B24_PLAYER_PASSWORD)

        // 店家发放：A 3 件、B 2 件（同组，走发放接口）
        await ensureShopSession()
        await b24ShopGrant(page, B25.aId, tradeItemId, 3)
        await b24ShopGrant(page, B25.bId, tradeItemId, 2)

        // ---------- ② A 用界面发起**纯赠予**：give 交换物×2，receive 空 ----------
        await pa.goto(`${BASE}/trades`, { waitUntil: 'domcontentloaded' })
        await pa.locator('[data-testid="trade-page"]').waitFor({ state: 'visible', timeout: 15000 })
        await pa.locator('[data-testid="trade-create-button"]').click()
        const reqDialog = pa.locator('[data-testid="trade-request-dialog"]')
        await reqDialog.waitFor({ state: 'visible', timeout: 15000 })
        await b25PickRemotePlayer(
          pa,
          reqDialog.locator('[data-testid="trade-peer-select"]'),
          B25_B_LOGIN,
          `批次25冒烟交易B-${RUN}`
        )
        await reqDialog.locator('[data-testid="trade-give-add"]').click()
        await pickSelectByText(
          pa,
          reqDialog.locator('[data-testid="trade-give-item-select"]').first(),
          B25_TRADE_ITEM_NAME
        )
        await typeInto(reqDialog.locator('[data-testid="trade-give-qty"] input').first(), '2')
        await reqDialog.locator('[data-testid="trade-request-submit"]').click()
        await reqDialog.waitFor({ state: 'hidden', timeout: 15000 })

        // 发起后：A 的 outgoing 列表里有 PENDING（纯赠予 = receive 0 行）
        const outgoingProbe = await apiProbe(pa, '/api/trade/requests?direction=outgoing', 'GET')
        must(
          outgoingProbe.status === 200 && outgoingProbe.body?.code === 0,
          `A 读 outgoing 失败：${outgoingProbe.status}/${JSON.stringify(outgoingProbe.body)}`
        )
        const outgoing = outgoingProbe.body.data ?? []
        const giftRequest = outgoing.find(
          (t) =>
            t.status === 'PENDING' &&
            t.counterpartyUserId === B25.bId &&
            (t.details ?? []).some((d) => d.direction === 'OUT' && d.itemId === tradeItemId && d.quantity === 2)
        )
        must(!!giftRequest, `纯赠予请求应出现在 outgoing：实际 ${JSON.stringify(outgoing)}`)
        must(
          (giftRequest.details ?? []).filter((d) => d.direction === 'IN').length === 0,
          `纯赠予的 receive 侧应为 0 行：实际 ${JSON.stringify(giftRequest.details)}`
        )

        // ---------- ③ B 在界面确认 → 双方仓库转移 ----------
        await pb.goto(`${BASE}/trades`, { waitUntil: 'domcontentloaded' })
        await pb.locator('[data-testid="trade-page"]').waitFor({ state: 'visible', timeout: 15000 })
        await pb.waitForFunction(
          (peerId) =>
            Array.from(document.querySelectorAll('[data-testid="trade-incoming-peer-id"]')).some((e) =>
              (e.textContent ?? '').includes(peerId)
            ),
          B25.aId,
          { timeout: 15000 }
        )
        const incomingRow = pb.locator('.el-table__row').filter({ hasText: B25.aId }).first()
        await incomingRow.locator('[data-testid="trade-confirm"]').click()
        await pb.locator('.el-message-box').getByRole('button', { name: '确认交易' }).click()
        await pb.waitForFunction(
          (peerId) =>
            !Array.from(document.querySelectorAll('[data-testid="trade-incoming-peer-id"]')).some((e) =>
              (e.textContent ?? '').includes(peerId)
            ),
          B25.aId,
          { timeout: 15000 }
        )

        // 双方仓库真值：A 3-2=1；B 2+2=4
        const whA = b24WarehouseOf((await apiProbe(pa, '/api/warehouse', 'GET')).body)
        const whB = b24WarehouseOf((await apiProbe(pb, '/api/warehouse', 'GET')).body)
        must(
          b24RowOf(whA.rows, tradeItemId)?.quantity === 1,
          `确认后 A 的交换物应 3-2=1：实际 ${JSON.stringify(b24RowOf(whA.rows, tradeItemId)?.quantity)}`
        )
        must(
          b24RowOf(whB.rows, tradeItemId)?.quantity === 4,
          `确认后 B 的交换物应 2+2=4：实际 ${JSON.stringify(b24RowOf(whB.rows, tradeItemId)?.quantity)}`
        )
        const aRecords = await apiProbe(pa, '/api/trades', 'GET')
        const completedGift = (aRecords.body.data ?? []).find(
          (t) =>
            t.tradeType === 'P2P' &&
            t.status === 'COMPLETED' &&
            (t.details ?? []).some((d) => d.direction === 'OUT' && d.quantity === 2)
        )
        must(!!completedGift, `A 的记录里应有已完成的纯赠予交易：实际 ${JSON.stringify(aRecords.body.data)}`)

        // ---------- ④ 第二笔（A 收 B 的 1 件）→ B 界面拒绝 → REJECTED 不转移 ----------
        await pa.goto(`${BASE}/trades`, { waitUntil: 'domcontentloaded' })
        await pa.locator('[data-testid="trade-page"]').waitFor({ state: 'visible', timeout: 15000 })
        await pa.locator('[data-testid="trade-create-button"]').click()
        await reqDialog.waitFor({ state: 'visible', timeout: 15000 })
        await b25PickRemotePlayer(
          pa,
          reqDialog.locator('[data-testid="trade-peer-select"]'),
          B25_B_LOGIN,
          `批次25冒烟交易B-${RUN}`
        )
        await reqDialog.locator('[data-testid="trade-receive-add"]').click()
        await pickSelectByText(
          pa,
          reqDialog.locator('[data-testid="trade-receive-item-select"]').first(),
          B25_TRADE_ITEM_NAME
        )
        await typeInto(reqDialog.locator('[data-testid="trade-receive-qty"] input').first(), '1')
        await reqDialog.locator('[data-testid="trade-request-submit"]').click()
        await reqDialog.waitFor({ state: 'hidden', timeout: 15000 })

        await pb.goto(`${BASE}/trades`, { waitUntil: 'domcontentloaded' })
        await pb.locator('[data-testid="trade-page"]').waitFor({ state: 'visible', timeout: 15000 })
        await pb.waitForFunction(
          (peerId) =>
            Array.from(document.querySelectorAll('[data-testid="trade-incoming-peer-id"]')).some((e) =>
              (e.textContent ?? '').includes(peerId)
            ),
          B25.aId,
          { timeout: 15000 }
        )
        const incomingRow2 = pb.locator('.el-table__row').filter({ hasText: B25.aId }).first()
        await incomingRow2.locator('[data-testid="trade-reject"]').click()
        await pb.locator('.el-message-box').getByRole('button', { name: '确认拒绝' }).click()
        await pb.waitForFunction(
          (peerId) =>
            !Array.from(document.querySelectorAll('[data-testid="trade-incoming-peer-id"]')).some((e) =>
              (e.textContent ?? '').includes(peerId)
            ),
          B25.aId,
          { timeout: 15000 }
        )

        // 拒绝不转移：A 仍 1、B 仍 4；A 记录里出现 REJECTED
        const whA2 = b24WarehouseOf((await apiProbe(pa, '/api/warehouse', 'GET')).body)
        const whB2 = b24WarehouseOf((await apiProbe(pb, '/api/warehouse', 'GET')).body)
        must(
          b24RowOf(whA2.rows, tradeItemId)?.quantity === 1,
          `拒绝后 A 的交换物应不变（1）：实际 ${JSON.stringify(b24RowOf(whA2.rows, tradeItemId)?.quantity)}`
        )
        must(
          b24RowOf(whB2.rows, tradeItemId)?.quantity === 4,
          `拒绝后 B 的交换物应不变（4）：实际 ${JSON.stringify(b24RowOf(whB2.rows, tradeItemId)?.quantity)}`
        )
        const aRecords2 = await apiProbe(pa, '/api/trades', 'GET')
        const rejectedTrade = (aRecords2.body.data ?? []).find(
          (t) =>
            t.tradeType === 'P2P' &&
            t.status === 'REJECTED' &&
            (t.details ?? []).some((d) => d.direction === 'IN' && d.quantity === 1)
        )
        must(
          !!rejectedTrade,
          `A 的记录里应有被拒绝（REJECTED、IN 交换物×1）的交易：实际 ${JSON.stringify(aRecords2.body.data)}`
        )

        // ---------- ⑤ A 与自己交易 → 409/40929 ----------
        const selfProbe = await apiProbe(pa, '/api/trade/requests', 'POST', {
          counterpartyUserId: B25.aId,
          give: [{ itemId: tradeItemId, quantity: 1 }],
          receive: []
        })
        must(
          selfProbe.status === 409 && selfProbe.body?.code === 40929,
          `不能与自己交易，必须 409/40929（§32.6）：实际 ${selfProbe.status}/${JSON.stringify(selfProbe.body)}`
        )

        must(paErrors.length === 0, `A 的交易链路不该有未捕获异常：${paErrors.join(' | ')}`)
        must(pbErrors.length === 0, `B 的交易链路不该有未捕获异常：${pbErrors.join(' | ')}`)
        await pb.screenshot({ path: path.join(OUT, '46-p2p.png') })
      } finally {
        await paContext.close()
        await pbContext.close()
      }
    } finally {
      await adminContext.close()
    }

    const fresh = pageErrors.slice(before)
    must(fresh.length === 0, `店家侧（发放）这条链路不该有未捕获异常：${fresh.join(' | ')}`)
  }
)

// =====================================================================================
// （契约 §33）：D16 位置界面 —— 站位面板（放位 / 移动 / 离场）+ 第 47 / 48 条
//
// 背景（D16 原始缺口）：此后起战斗「移动」要求**行动者在这张战斗地图上已有「在图中」的位置
// 记录**（否则 `40000`）；但当时**没有放位的界面**，只能靠接口手工放。本批把「放位」变成可点界面：
//   47（店家侧）：店家进 NPC 详情 → 站位 → 选自己的图 → 点格放位 → 移到相邻可通行格（体力可见地减少）
//                 → 战斗页建战斗 + 加该 NPC 为参战者 → 战斗「移动」成功（**D16 缺口打通**）→ 离场；
//   48（玩家侧）：玩家进「我的角色卡」→ 站位 → 地图下拉**只含自己在团战役的图**（构造一张不在团的图，
//                 断言它不出现）→ 放位 → 移动 → 离场；接口层断言位置状态与坐标。
//
// 依赖（都在本批次内自建，不吃历史数据）：
// - 新剧本 / 章节 / 发布 / 上架 / 战役 / 地图 全部走真实端点（界面用的就是这些端点）；
// - 站位面板数据来自新增的**两个只读端点**（`position/maps`、`position/maps/{mapId}`），
//   写操作仍是批次 7 / 8 冻结的 `PUT .../position` 与 `POST .../leave`（一行未改）；
// - 判据遵守「先等元素可见再断言」与「失败信息带实测值」。
// =====================================================================================

const B26_SCENARIO_NAME = `批次26冒烟剧本-${RUN}`
const B26_CHAPTER_NAME = `批次26冒烟章节-${RUN}`
const B26_MAP_NAME = `批次26冒烟地图-${RUN}`
const B26_CAMPAIGN_NAME = `批次26冒烟战役-${RUN}`
const B26_NPC_NAME = `批次26冒烟NPC-${RUN}`

const B26_P_SCENARIO_NAME = `批次26冒烟玩家剧本-${RUN}`
const B26_P_CHAPTER_NAME = `批次26冒烟玩家章节-${RUN}`
const B26_P_MAP_NAME = `批次26冒烟玩家地图-${RUN}`
const B26_P_CAMPAIGN_NAME = `批次26冒烟玩家战役-${RUN}`
const B26_P_CARD_NAME = `批次26冒烟玩家卡-${RUN}`
const B26_OUT_SCENARIO_NAME = `批次26冒烟圈外剧本-${RUN}`
const B26_OUT_CHAPTER_NAME = `批次26冒烟圈外章节-${RUN}`
const B26_OUT_MAP_NAME = `批次26冒烟圈外地图-${RUN}`

/**
 * 造一套「剧本 → 章节 → 发布章节 → 发布剧本 → 上架 →（可选）战役 → 地图」，返回各 id。
 *
 * 全走真实端点（界面也是这些端点）：`POST /api/scenarios`、`.../chapters`、`/api/chapters/{id}/publish`、
 * `.../publish`、`POST /api/bookshelves/{id}/scenarios`、`POST /api/campaigns`、`POST /api/maps`。
 * **（契约 §34.2）起剧本发布要求所有章节先发布**，所以这里必须先发章节、再发剧本。
 * `campaignName` 省略 = 不建战役（用来造「玩家不在团」的图）。
 */
async function b26CreateScenarioCampaignMap(opts) {
  const sc = await apiProbe(page, '/api/scenarios', 'POST', {
    scenarioName: opts.scenarioName,
    scenarioSummary: '批次 26 冒烟自动创建：D16 位置界面判据'
  })
  must(
    sc.status === 200 && sc.body?.code === 0,
    `建剧本「${opts.scenarioName}」失败：${sc.status}/${JSON.stringify(sc.body)}`
  )
  const scenarioId = sc.body.data.scenarioId

  const ch = await apiProbe(page, `/api/scenarios/${scenarioId}/chapters`, 'POST', {
    chapterNo: 1,
    chapterName: opts.chapterName,
    chapterContent: '批次 26 冒烟自动创建'
  })
  must(
    ch.status === 200 && ch.body?.code === 0,
    `建章节「${opts.chapterName}」失败：${ch.status}/${JSON.stringify(ch.body)}`
  )
  const chapterId = ch.body.data.chapterId

  // （§34.2）：章节必须先发布，否则剧本发布会被 40930 拒。
  const chapterPub = await apiProbe(page, `/api/chapters/${chapterId}/publish`, 'POST')
  must(
    chapterPub.status === 200 && chapterPub.body?.code === 0,
    `发布章节「${opts.chapterName}」失败（§34.2：剧本发布要求章节先发布）：${chapterPub.status}/${JSON.stringify(
      chapterPub.body
    )}`
  )

  const pub = await apiProbe(page, `/api/scenarios/${scenarioId}/publish`, 'POST')
  must(
    pub.status === 200 && pub.body?.code === 0,
    `发布剧本失败（章节已全部发布后仍被拒）：${pub.status}/${JSON.stringify(pub.body)}`
  )

  // 上架：剧本要先在书架上，战役才能被玩家看到（与既有判据同一条链路）
  const shelves = await apiProbe(page, '/api/bookshelves/mine', 'GET')
  must(
    shelves.body?.code === 0 && (shelves.body.data ?? []).length > 0,
    `店家应该至少有一个书架：${JSON.stringify(shelves.body)}`
  )
  const shelve = await apiProbe(page, `/api/bookshelves/${shelves.body.data[0].bookshelfId}/scenarios`, 'POST', {
    scenarioId
  })
  must(shelve.body?.code === 0, `上架剧本失败：${JSON.stringify(shelve.body)}`)

  let campaignId = null
  if (opts.campaignName) {
    const cp = await apiProbe(page, '/api/campaigns', 'POST', {
      campaignName: opts.campaignName,
      scenarioId
    })
    must(
      cp.status === 200 && cp.body?.code === 0,
      `建战役「${opts.campaignName}」失败：${cp.status}/${JSON.stringify(cp.body)}`
    )
    campaignId = cp.body.data.campaignId
  }

  const mv = await apiProbe(page, '/api/maps', 'POST', {
    chapterId,
    mapName: opts.mapName,
    rowCount: opts.rowCount ?? 3,
    colCount: opts.colCount ?? 4,
    mapType: 'OUTDOOR'
  })
  must(
    mv.status === 200 && mv.body?.code === 0,
    `建图「${opts.mapName}」失败：${mv.status}/${JSON.stringify(mv.body)}`
  )

  return { scenarioId, chapterId, campaignId, mapId: mv.body.data.mapId }
}

/** 打开某个角色的「站位」弹窗并选中指定地图（等 `position-current-map` 文案变成它再往下走）。 */
async function b26OpenPositionOnMap(target, openButtonLocator, mapName) {
  await openButtonLocator.click()
  const dialog = target.locator('[data-testid="position-dialog"]')
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  const mapSelect = dialog.locator('[data-testid="position-map-select"]')
  await mapSelect.waitFor({ state: 'visible', timeout: 15000 })
  await pickSelectByText(target, mapSelect, mapName)
  // 选图后是**异步重载**：等「当前地图」文案真的变成目标图，再等画布渲染（避免读到上一张图的画面）
  await target.waitForFunction(
    (name) => document.querySelector('[data-testid="position-current-map"]')?.textContent?.trim() === name,
    mapName,
    { timeout: 15000 }
  )
  await dialog.locator('[data-testid="position-canvas"]').waitFor({ state: 'visible', timeout: 15000 })
  return dialog
}

/**
 * 等弹窗里画布格子数 = 行 × 列（/ D63：画布是 canvas，**不再数 button**）。
 *
 * 读的是 canvas 上暴露的 `data-row-count / data-col-count`（同时确认几何属性与像素尺寸可用），
 * 顺带断言「canvas 每边 ≤ 4096 px」「2D context 存在」——这三条都是 D63 的硬要求。
 */
async function b26WaitCellCount(target, expected) {
  await target.waitForFunction(
    (want) => {
      const canvas = document.querySelector('[data-testid="position-canvas"]')
      if (!canvas) {
        return false
      }
      const rows = Number(canvas.dataset.rowCount)
      const cols = Number(canvas.dataset.colCount)
      const cellSize = Number(canvas.dataset.cellSize)
      const gap = Number(canvas.dataset.gap)
      const pad = Number(canvas.dataset.pad)
      const scale = Number(canvas.dataset.scale)
      const has2d = canvas.getContext('2d') !== null
      const geometryOk =
        Number.isFinite(cellSize) &&
        cellSize > 0 &&
        Number.isFinite(gap) &&
        gap >= 0 &&
        Number.isFinite(pad) &&
        pad >= 0 &&
        Number.isFinite(scale) &&
        scale > 0 &&
        scale <= 1
      const pixelOk =
        canvas.width > 0 &&
        canvas.height > 0 &&
        canvas.width <= 4096 &&
        canvas.height <= 4096
      return rows > 0 && cols > 0 && rows * cols === want && geometryOk && pixelOk && has2d
    },
    expected,
    { timeout: 15000 }
  )
}

/**
 * 点画布上的某一格（绝对坐标）。
 *
 * 换算公式（与 `PositionMapCanvas` 的绘制公式同一条）：
 * - 逻辑左缘 = `pad + col * (cellSize + gap)`，逻辑中心 = 左缘 + `cellSize / 2`；
 * - 画布 CSS 坐标 = 逻辑坐标 × `data-scale`（≤ 200 的图 scale 恒为 1）；
 * - `locator.click({ position })` 的 position 以 canvas 盒子左上角为原点 —— canvas 不设 border/padding。
 */
async function b26ClickCell(target, rowNo, colNo) {
  const canvas = target.locator('[data-testid="position-canvas"]')
  await canvas.waitFor({ state: 'visible', timeout: 15000 })
  const geom = await canvas.evaluate((el) => ({
    cellSize: Number(el.dataset.cellSize),
    gap: Number(el.dataset.gap),
    pad: Number(el.dataset.pad),
    scale: Number(el.dataset.scale),
    rows: Number(el.dataset.rowCount),
    cols: Number(el.dataset.colCount)
  }))
  must(
    Number.isFinite(geom.cellSize) &&
      geom.cellSize > 0 &&
      Number.isFinite(geom.gap) &&
      Number.isFinite(geom.pad) &&
      Number.isFinite(geom.scale) &&
      geom.scale > 0,
    `站位画布缺少可用的几何 data-*：${JSON.stringify(geom)}`
  )
  must(
    rowNo >= 0 && rowNo < geom.rows && colNo >= 0 && colNo < geom.cols,
    `要点的格 (${rowNo}, ${colNo}) 超出一张 ${geom.rows}×${geom.cols} 的图`
  )
  const x = (geom.pad + colNo * (geom.cellSize + geom.gap) + geom.cellSize / 2) * geom.scale
  const y = (geom.pad + rowNo * (geom.cellSize + geom.gap) + geom.cellSize / 2) * geom.scale
  await canvas.click({ position: { x, y } })
}

/** 批次 37 / D63：读画布 DOM 规模（canvas 内 button 数 / 根 wrap 元素节点数 / 像素尺寸）。 */
async function b26CanvasDomStats(target) {
  return target.evaluate(() => {
    const canvas = document.querySelector('[data-testid="position-canvas"]')
    const wrap = document.querySelector('[data-testid="position-canvas-wrap"]')
    return {
      canvasFound: !!canvas,
      has2d: canvas ? canvas.getContext('2d') !== null : false,
      buttonsInCanvas: canvas ? canvas.querySelectorAll('button').length : -1,
      /** 含根 wrap 自身的元素节点数（`querySelectorAll('*')` 不含自身，所以 +1）。 */
      wrapElements: wrap ? wrap.querySelectorAll('*').length + 1 : -1,
      width: canvas ? canvas.width : 0,
      height: canvas ? canvas.height : 0,
      dataScale: canvas ? Number(canvas.dataset.scale) : NaN
    }
  })
}

/**
 * 取某一格**中心**的像素（`getImageData`）。
 *
 * 画布绘制用的是逻辑坐标 + `ctx.setTransform(scale*backingRatio)`；`getImageData` 读的是后备像素，
 * 所以换算 = `逻辑坐标 × canvas.width / 逻辑宽`（同理 height）。这样不依赖 data-scale / dpr 的取值。
 */
async function b26CanvasPixel(target, rowNo, colNo) {
  return target.evaluate(
    ({ row, col }) => {
      const canvas = document.querySelector('[data-testid="position-canvas"]')
      if (!canvas) {
        return null
      }
      const ctx = canvas.getContext('2d')
      if (!ctx) {
        return null
      }
      const cellSize = Number(canvas.dataset.cellSize)
      const gap = Number(canvas.dataset.gap)
      const pad = Number(canvas.dataset.pad)
      const rows = Number(canvas.dataset.rowCount)
      const cols = Number(canvas.dataset.colCount)
      const logicalW = pad * 2 + cols * cellSize + (cols - 1) * gap
      const logicalH = pad * 2 + rows * cellSize + (rows - 1) * gap
      const logicalX = pad + col * (cellSize + gap) + cellSize / 2
      const logicalY = pad + row * (cellSize + gap) + cellSize / 2
      const px = Math.min(canvas.width - 1, Math.max(0, Math.floor((logicalX * canvas.width) / logicalW)))
      const py = Math.min(canvas.height - 1, Math.max(0, Math.floor((logicalY * canvas.height) / logicalH)))
      const data = ctx.getImageData(px, py, 1, 1).data
      return { r: data[0], g: data[1], b: data[2], a: data[3], px, py }
    },
    { row: rowNo, col: colNo }
  )
}

/** 等「当前坐标」显示成期望值。 */
async function b26WaitCoord(target, expected) {
  await target.waitForFunction(
    (want) => document.querySelector('[data-testid="position-coord"]')?.textContent?.trim() === want,
    expected,
    { timeout: 15000 }
  )
}

/** 等「位置状态」文案变成期望值（字典 POSITION_STATUS：在图上 / 已离场）。 */
async function b26WaitStatusText(target, expected) {
  await target.waitForFunction(
    (want) => document.querySelector('[data-testid="position-status"]')?.textContent?.trim() === want,
    expected,
    { timeout: 15000 }
  )
}

/** 读「体力 当前 / 上限」里的当前值（不是数字时返回 NaN，调用方据此给可读失败信息）。 */
async function b26StaminaOf(target) {
  const text = ((await target.locator('[data-testid="position-stamina"]').innerText()) ?? '').trim()
  const m = /^(\d+)\s*\/\s*(\d+)$/.exec(text)
  return m ? { current: Number(m[1]), cap: Number(m[2]), text } : { current: NaN, cap: NaN, text }
}

// ---------- 第 47 条：店家给 NPC 站位 → 战斗 MOVE → 离场（D16 原始缺口） ----------
await check(
  '批次26：店家在 NPC 详情用「站位」放位 → 移到相邻格（体力减少）→ 战斗页对同一角色发「移动」成功（D16 缺口打通）→ 离场（§33.2/§33.4/§33.5）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 造一套全新的 剧本 / 章节 / 战役 / 地图（3×4，全默认可通行）----------
    const fresh = await b26CreateScenarioCampaignMap({
      scenarioName: B26_SCENARIO_NAME,
      chapterName: B26_CHAPTER_NAME,
      campaignName: B26_CAMPAIGN_NAME,
      mapName: B26_MAP_NAME,
      rowCount: 3,
      colCount: 4
    })
    must(!!fresh.campaignId && !!fresh.mapId, `新战役 / 新地图应已建好：${JSON.stringify(fresh)}`)

    // ---------- ② 建 NPC 卡并启用，放进这个战役（战斗加参战者要求「在用」）----------
    const characterId = await createAndEnableNpc(B26_NPC_NAME)
    await placeCampaignCharacter(fresh.campaignId, characterId, B26_NPC_NAME)

    // ---------- ③ NPC 详情 → 「站位」→ 选自己的图 → 点格放位 ----------
    await page.goto(`${BASE}/npc-characters/${characterId}`, { waitUntil: 'domcontentloaded' })
    const positionButton = page.locator('[data-testid="npc-detail-position"]')
    await positionButton.waitFor({ state: 'visible', timeout: 15000 })
    const dialog = await b26OpenPositionOnMap(page, positionButton, B26_MAP_NAME)
    await b26WaitCellCount(page, 12)
    must(
      ((await dialog.locator('[data-testid="position-coord"]').innerText()) ?? '').trim() === '未放位',
      `新角色在这张图上应显示「未放位」：实际「${(await dialog.locator('[data-testid="position-coord"]').innerText()).trim()}」`
    )

    // 放位前没有位置行，面板体力显示「—」；放位（进入格子）后服务端把「未初始化 = 满值」落库并扣 1，
    // 所以断言的是「当前 = 上限 − 1」，而不是拿放位前的「—」去比。
    await b26ClickCell(page, 0, 0)
    await b26WaitCoord(page, '(0, 0)')
    await b26WaitStatusText(page, '在图上')
    const staminaAfterPlace = await b26StaminaOf(page)
    must(
      Number.isFinite(staminaAfterPlace.current) && Number.isFinite(staminaAfterPlace.cap),
      `放位后应显示体力「当前 / 上限」：实际「${staminaAfterPlace.text}」`
    )
    must(
      staminaAfterPlace.current === staminaAfterPlace.cap - 1,
      `放位（进入格子）应从满值扣 1 点体力：实际「${staminaAfterPlace.text}」（未初始化 = 满值，进入格子消耗 1）`
    )

    // ---------- ③.5 D63 回归：canvas 渲染（DOM 与图大小无关）+ 像素可区分 ----------
    // 背景（D48）：旧实现一格一个 <button>，200×200 图约 4 万 DOM 节点（探针实测 40,008 节点）。
    // 这里断言的是「渲染方式已换 canvas」的三条硬指标，规模本身由验证者探针验 200×200。
    const d63Stats = await b26CanvasDomStats(page)
    must(
      d63Stats.canvasFound && d63Stats.has2d,
      'D63：站位画布必须是 <canvas> 且能取到 2D context（冒烟要用 getImageData 做像素断言）'
    )
    must(
      d63Stats.buttonsInCanvas === 0,
      `D63：画布内不得再有逐格 <button>（DOM 必须与图大小无关）：实际 ${d63Stats.buttonsInCanvas} 个`
    )
    must(
      d63Stats.wrapElements > 0 && d63Stats.wrapElements <= 15,
      `D63：画布根 wrap 内元素节点应 ≤ 15（canvas + 图例，固定数量）：实际 ${d63Stats.wrapElements} 个`
    )
    must(
      d63Stats.width > 0 &&
        d63Stats.height > 0 &&
        d63Stats.width <= 4096 &&
        d63Stats.height <= 4096,
      `D63：canvas 每边像素必须 ≤ 4096（大图按 data-scale 缩小）：实际 ${d63Stats.width}×${d63Stats.height}`
    )
    // 当前站位 (0,0) 中心 = 红色实心 ◆；普通格 (1,1) 中心 = 地形底色（字典 FLOOR 色）。
    // 两者像素必须明显不同——证明「标记画在 canvas 里」而不是只靠 DOM 覆盖层。
    const currentPixel = await b26CanvasPixel(page, 0, 0)
    const plainPixel = await b26CanvasPixel(page, 1, 1)
    must(
      currentPixel !== null && plainPixel !== null && currentPixel.a === 255 && plainPixel.a === 255,
      `D63：应能从画布取到不透明像素：当前=${JSON.stringify(currentPixel)} 普通=${JSON.stringify(plainPixel)}`
    )
    const pixelDelta =
      Math.abs(currentPixel.r - plainPixel.r) +
      Math.abs(currentPixel.g - plainPixel.g) +
      Math.abs(currentPixel.b - plainPixel.b)
    must(
      pixelDelta > 30,
      `D63：当前站位格中心像素应与普通格可区分（红色 ◆ vs 地形底色）：当前=${JSON.stringify(
        currentPixel
      )} 普通=${JSON.stringify(plainPixel)} 差值=${pixelDelta}`
    )

    // ---------- ④ 移到相邻可通行格 (0,1)：坐标变化 + 体力再减 1 ----------
    await b26ClickCell(page, 0, 1)
    await b26WaitCoord(page, '(0, 1)')
    const staminaAfterMove = await b26StaminaOf(page)
    must(
      staminaAfterMove.current === staminaAfterPlace.current - 1,
      `移动到相邻格应再扣 1 点体力：放位后「${staminaAfterPlace.text}」、移动后「${staminaAfterMove.text}」`
    )
    // 接口层真值：位置行 = ON_MAP / (0,1)
    const positionProbe = await apiProbe(page, `/api/characters/${characterId}/position?mapId=${fresh.mapId}`, 'GET')
    must(
      positionProbe.status === 200 && positionProbe.body?.code === 0,
      `读位置失败：${positionProbe.status}/${JSON.stringify(positionProbe.body)}`
    )
    must(
      positionProbe.body.data.status === 'ON_MAP' &&
        positionProbe.body.data.rowNo === 0 &&
        positionProbe.body.data.colNo === 1,
      `接口里位置应是 ON_MAP / (0,1)：实际 ${JSON.stringify({
        status: positionProbe.body.data.status,
        row: positionProbe.body.data.rowNo,
        col: positionProbe.body.data.colNo
      })}`
    )
    await dialog.locator('[data-testid="position-close"]').click()
    await dialog.waitFor({ state: 'hidden', timeout: 15000 })

    // ---------- ⑤ 桌面主持区：建战斗 → 加该 NPC → 发一次「移动」（D16 原缺口：以前没有位置记录会失败）----------
    await b52OpenHostPanel(fresh.campaignId)
    const btCreate = page.locator('[data-testid="board-host-create"]')
    await btCreate.waitFor({ state: 'visible', timeout: 15000 })
    await page.waitForFunction(
      () => {
        const btn = document.querySelector('[data-testid="board-host-create"]')
        return btn !== null && !btn.hasAttribute('disabled')
      },
      null,
      { timeout: 15000 }
    )
    await page.locator('[data-testid="board-host-map-select"]').click()
    await pickDropdownItemByText(page, B26_MAP_NAME)
    await page.locator('[data-testid="board-host-map-select"]').press('Escape')
    await btCreate.click()
    await page.locator('[data-testid="board-host-table"] .el-table__row').first().waitFor({ state: 'visible', timeout: 15000 })
    await page.locator('[data-testid="board-host-table"] .el-table__row').first().locator('button').first().click()

    const participantSelect = page.locator('[data-testid="board-host-participant-select"]')
    await participantSelect.waitFor({ state: 'visible', timeout: 15000 })
    await participantSelect.click()
    await pickDropdownItemByText(page, B26_NPC_NAME)
    await participantSelect.press('Escape')
    await page.locator('[data-testid="board-host-add-participant"]').click()
    await waitForRowText(page.locator('[data-testid="board-host-participants"]'), B26_NPC_NAME)

    // 先手结算（与既有判据同一路径，避免行动顺序没结算时的边缘行为）
    await page.locator('[data-testid="board-host-initiative"]').click()
    await page.waitForFunction(
      () => {
        const cells = Array.from(document.querySelectorAll('[data-testid="board-host-initiative-cell"]'))
        return cells.length > 0 && cells.every((c) => /^\d+$/.test((c.textContent ?? '').trim()))
      },
      null,
      { timeout: 15000 }
    )

    // 移动：行动者 = 刚才放好位的 NPC，目标格 (1,1)（默认全图可通行）
    const actorSelect = page.locator('[data-testid="board-host-actor-select"]')
    await actorSelect.click()
    await pickDropdownItemByText(page, B26_NPC_NAME)
    await actorSelect.press('Escape')
    await typeInto(page.locator('[data-testid="board-host-to-row"] input'), 1)
    await typeInto(page.locator('[data-testid="board-host-to-col"] input'), 1)
    await page.locator('[data-testid="board-host-move-button"]').click()
    const resultPanel = page.locator('[data-testid="board-host-action-result"]')
    await resultPanel
      .locator('.el-descriptions__body')
      .waitFor({ state: 'visible', timeout: 15000 })
      .catch(async () => {
        const flash = (await page.locator('.el-message').allInnerTexts()).join(' | ')
        throw new Error(
          `战斗「移动」没有产出行动结果（D16 缺口是否真的打通？）：页面提示=${flash}；` +
            `位置接口=${JSON.stringify(positionProbe.body.data)}`
        )
      })
    const resultText = await resultPanel.innerText()
    must(resultText.includes('移动'), `行动结果里应显示行动类型「移动」，实际：${resultText}`)
    must(resultText.includes('行动ID'), '行动结果里应有行动ID')

    // ---------- ⑥ 离场：回 NPC 详情 → 站位 → 同一张图 → 「离场」 → 状态变已离场 ----------
    await page.goto(`${BASE}/npc-characters/${characterId}`, { waitUntil: 'domcontentloaded' })
    await positionButton.waitFor({ state: 'visible', timeout: 15000 })
    const leaveDialog = await b26OpenPositionOnMap(page, positionButton, B26_MAP_NAME)
    await b26WaitCellCount(page, 12)
    // 战斗「移动」会**把位置写回 T_CHARACTER_POSITION**（BattleService 的 `update ... set row_no/col_no`），
    // 所以战斗里移到 (1,1) 之后，面板上读到的当前坐标应是 (1,1)——不是放位阶段留下的 (0,1)。
    await b26WaitCoord(page, '(1, 1)')
    await leaveDialog.locator('[data-testid="position-leave"]').click()
    await page.locator('.el-message-box').getByRole('button', { name: '确认离场' }).click()
    await b26WaitStatusText(page, '已离场')
    const afterLeave = await apiProbe(page, `/api/characters/${characterId}/position?mapId=${fresh.mapId}`, 'GET')
    must(
      afterLeave.body?.code === 0 && afterLeave.body?.data?.status === 'OFF_MAP',
      `离场后接口里位置状态应是 OFF_MAP：实际 ${JSON.stringify(afterLeave.body?.data)}`
    )
    must(
      await leaveDialog.locator('[data-testid="position-leave"]').isDisabled(),
      '已经离场后「离场」按钮应为禁用（没有可离的位置）'
    )

    await page.screenshot({ path: path.join(OUT, '47-position-npc.png') })
    const freshErrors = pageErrors.slice(before)
    must(freshErrors.length === 0, `店家站位 / 战斗移动这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
  }
)

// ---------- 第 48 条：玩家给自己的卡站位（地图下拉只含在团战役的图） ----------
await check(
  '批次26：玩家在「我的角色卡」用「站位」放位 / 移动 / 离场；地图下拉只含自己在团战役的图（§33.2/§33.4/§33.5）',
  async () => {
    await ensureShopSession()
    const shopErrorsBefore = pageErrors.length

    // ---------- ① 店家侧准备：两套剧本各一张图；只有第一套有「玩家在团」的战役 ----------
    const inCampaign = await b26CreateScenarioCampaignMap({
      scenarioName: B26_P_SCENARIO_NAME,
      chapterName: B26_P_CHAPTER_NAME,
      campaignName: B26_P_CAMPAIGN_NAME,
      mapName: B26_P_MAP_NAME,
      rowCount: 3,
      colCount: 4
    })
    must(!!inCampaign.campaignId, `玩家在团战役应已建好：${JSON.stringify(inCampaign)}`)

    // 圈外：另一套剧本 + 地图，**没有玩家在团的战役**（玩家地图下拉不该出现它）
    await b26CreateScenarioCampaignMap({
      scenarioName: B26_OUT_SCENARIO_NAME,
      chapterName: B26_OUT_CHAPTER_NAME,
      campaignName: null,
      mapName: B26_OUT_MAP_NAME,
      rowCount: 2,
      colCount: 2
    })

    // 把 demo_player 拉进第一套战役（组闸：demo_player 与 demo_shop 同组）
    const playerSearch = await apiProbe(
      page,
      `/api/players?keyword=${encodeURIComponent(PLAYER_USER)}`,
      'GET'
    )
    must(
      playerSearch.status === 200 && playerSearch.body?.code === 0,
      `店家搜玩家失败：${playerSearch.status}/${JSON.stringify(playerSearch.body)}`
    )
    const demoPlayer = (playerSearch.body.data ?? []).find((p) => p.loginName === PLAYER_USER)
    must(!!demoPlayer?.userId, `应能搜到演示玩家 ${PLAYER_USER}：${JSON.stringify(playerSearch.body.data)}`)
    const addMember = await apiProbe(page, `/api/campaigns/${inCampaign.campaignId}/members`, 'POST', {
      userId: demoPlayer.userId
    })
    must(
      addMember.status === 200 && addMember.body?.code === 0,
      `把演示玩家拉进战役失败：${addMember.status}/${JSON.stringify(addMember.body)}`
    )

    // ---------- ② 玩家侧：登录 → 新建自己的卡 → 我的角色卡 → 「站位」 ----------
    const playerContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const playerPage = await playerContext.newPage()
    const playerErrors = []
    playerPage.on('pageerror', (e) => playerErrors.push(e.message))
    try {
      await loginOn(playerPage, PLAYER_USER, PLAYER_USER_PASSWORD)
      const madeCard = await apiProbe(playerPage, '/api/characters', 'POST', {
        characterName: B26_P_CARD_NAME,
        ...(await cardRequiredFields(playerPage))
      })
      must(
        madeCard.status === 200 && madeCard.body?.code === 0,
        `玩家建卡失败：${madeCard.status}/${JSON.stringify(madeCard.body)}`
      )
      const playerCharacterId = madeCard.body.data.characterId

      await playerPage.goto(`${BASE}/my-characters`, { waitUntil: 'domcontentloaded' })
      const cardRow = playerPage.locator('.el-table__row').filter({ hasText: B26_P_CARD_NAME }).first()
      await cardRow.waitFor({ state: 'visible', timeout: 15000 })
      const positionButton = cardRow.locator('[data-testid="my-card-position"]')
      await positionButton.waitFor({ state: 'visible', timeout: 15000 })

      await positionButton.click()
      const dialog = playerPage.locator('[data-testid="position-dialog"]')
      await dialog.waitFor({ state: 'visible', timeout: 15000 })
      const mapSelect = dialog.locator('[data-testid="position-map-select"]')
      await mapSelect.waitFor({ state: 'visible', timeout: 15000 })
      const mapOptions = await selectOptionTexts(playerPage, mapSelect)
      must(
        mapOptions.some((t) => t.includes(B26_P_MAP_NAME)),
        `玩家地图下拉应含「在团战役」的图「${B26_P_MAP_NAME}」：实际 ${JSON.stringify(mapOptions)}`
      )
      must(
        mapOptions.some((t) => t.includes(B26_P_CAMPAIGN_NAME)),
        `玩家地图下拉应显示战役上下文「${B26_P_CAMPAIGN_NAME}」（§33.2：玩家视角带 campaignName）：实际 ${JSON.stringify(
          mapOptions
        )}`
      )
      must(
        !mapOptions.some((t) => t.includes(B26_OUT_MAP_NAME)),
        `不在团战役的图「${B26_OUT_MAP_NAME}」不该出现在玩家下拉里：实际 ${JSON.stringify(mapOptions)}`
      )

      await pickSelectByText(playerPage, mapSelect, B26_P_MAP_NAME)
      await playerPage.waitForFunction(
        (name) => document.querySelector('[data-testid="position-current-map"]')?.textContent?.trim() === name,
        B26_P_MAP_NAME,
        { timeout: 15000 }
      )
      await dialog.locator('[data-testid="position-canvas"]').waitFor({ state: 'visible', timeout: 15000 })
      await b26WaitCellCount(playerPage, 12)
      must(
        ((await dialog.locator('[data-testid="position-map-source"]').innerText()) ?? '').includes(
          B26_P_CAMPAIGN_NAME
        ),
        `地图来源应显示在团战役「${B26_P_CAMPAIGN_NAME}」：实际「${(
          await dialog.locator('[data-testid="position-map-source"]').innerText()
        ).trim()}」`
      )

      // ---------- ③ 放位 (0,0) → 移动 (0,2)（全默认可通行）----------
      // 放位前没有位置行、体力显示「—」；放位后「未初始化 = 满值」落库并扣 1 → 当前 = 上限 − 1。
      await b26ClickCell(playerPage, 0, 0)
      await b26WaitCoord(playerPage, '(0, 0)')
      await b26WaitStatusText(playerPage, '在图上')
      const staminaAfterPlace = await b26StaminaOf(playerPage)
      must(
        Number.isFinite(staminaAfterPlace.current) && Number.isFinite(staminaAfterPlace.cap),
        `玩家放位后应显示体力「当前 / 上限」：实际「${staminaAfterPlace.text}」`
      )
      must(
        staminaAfterPlace.current === staminaAfterPlace.cap - 1,
        `玩家放位应从满值扣 1 点体力：实际「${staminaAfterPlace.text}」`
      )
      await b26ClickCell(playerPage, 0, 2)
      await b26WaitCoord(playerPage, '(0, 2)')
      let positionProbe = await apiProbe(
        playerPage,
        `/api/characters/${playerCharacterId}/position?mapId=${inCampaign.mapId}`,
        'GET'
      )
      must(
        positionProbe.body?.code === 0 &&
          positionProbe.body?.data?.status === 'ON_MAP' &&
          positionProbe.body?.data?.rowNo === 0 &&
          positionProbe.body?.data?.colNo === 2,
        `接口里玩家卡位置应是 ON_MAP / (0,2)：实际 ${JSON.stringify(positionProbe.body?.data)}`
      )

      // ---------- ④ 离场 → 状态 OFF_MAP（行保留）----------
      await dialog.locator('[data-testid="position-leave"]').click()
      await playerPage.locator('.el-message-box').getByRole('button', { name: '确认离场' }).click()
      await b26WaitStatusText(playerPage, '已离场')
      positionProbe = await apiProbe(
        playerPage,
        `/api/characters/${playerCharacterId}/position?mapId=${inCampaign.mapId}`,
        'GET'
      )
      must(
        positionProbe.body?.code === 0 && positionProbe.body?.data?.status === 'OFF_MAP',
        `玩家离场后接口里位置状态应是 OFF_MAP：实际 ${JSON.stringify(positionProbe.body?.data)}`
      )

      await playerPage.screenshot({ path: path.join(OUT, '48-position-player.png') })
      must(playerErrors.length === 0, `玩家站位这条链路不该有未捕获异常：${playerErrors.join(' | ')}`)
    } finally {
      await playerContext.close()
    }

    const shopErrors = pageErrors.slice(shopErrorsBefore)
    must(shopErrors.length === 0, `店家侧准备这条链路不该有未捕获异常：${shopErrors.join(' | ')}`)
  }
)

// =====================================================================================
// （契约 §34）：D43 内容与开团收口 —— 站位之后的三条判据（第 49 / 50 / 51 条）
//
// 背景：新增两条业务闸（接口形状不变、接口数 134 不变）：
//   ① `POST /api/scenarios/{id}/publish`（与 `unarchive`）要求该剧本下**所有章节已发布**，否则 `40930`；
//   ② `POST /api/campaigns` 要求剧本在本店**启用书架**上且条目 `SHELVED`，所有命中书架都停用 → `40931`；
//      没有 `SHELVED` 条目仍是 `40405`；已在进行的战役不受影响；
//   ③ 撤回分享时同一事务把接收方所有书架上该剧本的 `SHELVED` 条目改成 `UNSHELVED`。
//
// 判据（每条自建前置、不吃历史数据；失败信息带实测值；先等元素可见再断言）：
//   49（剧本发布前置）：界面建剧本 + 两章 → 只发布一章 → 点「发布」剧本被拒（提示含「章节」与 40930）
//                        → 发布另一章 → 发布成功；
//   50（停用书架不能开新团）：新书架 + 上架新剧本 → 停用该书架 → 新建战役下拉**不含**该剧本
//                        （但含演示剧本，证明下拉确实读到了）→ 直调 `POST /api/campaigns` = 409/40931
//                        → 重新启用后下拉又出现（反证过滤依据是书架状态）；
//   51（撤回分享自动下架）：店家 A 分享给店家 B → B 建书架并上架 → A 撤回 → B 的书架详情该条目显示
//                        「下架」，接口层同时断言 status=UNSHELVED。
// =====================================================================================

const B27_PUBLISH_SCENARIO_NAME = `批次27冒烟发布前置剧本-${RUN}`
const B27_PUBLISH_CHAPTER_A = `批次27冒烟发布前置章节A-${RUN}`
const B27_PUBLISH_CHAPTER_B = `批次27冒烟发布前置章节B-${RUN}`

const B27_DISABLED_SCENARIO_NAME = `批次27冒烟停用书架剧本-${RUN}`
const B27_DISABLED_CHAPTER_NAME = `批次27冒烟停用书架章节-${RUN}`
const B27_DISABLED_SHELF_NAME = `批次27冒烟停用书架-${RUN}`
const B27_DISABLED_CAMPAIGN_NAME = `批次27冒烟停用书架战役-${RUN}`

const B27_SHARE_SCENARIO_NAME = `批次27冒烟分享剧本-${RUN}`
const B27_SHARE_CHAPTER_NAME = `批次27冒烟分享章节-${RUN}`
const B27_SHARE_SHELF_NAME = `批次27冒烟分享书架-${RUN}`
const B27_SHOP_B_LOGIN = `b27shopb${RUN}`
const B27_SHOP_B_PASSWORD = 'Demo12345'
/** 注册 / 建店家用的启用组（`DemoDataSeeder` 幂等建，§29.6）。 */
const B27_DEMO_GROUP = '演示店家组'

/**
 * 读一个 `el-select` 的全部选项文案，**等到满足 `want`（或超时）再返回**。
 *
 * 为什么必须轮询：候选是页面挂载 / 打开弹窗后异步拉的，响应到了不等于 Vue 已经渲染出选项——
 * 读空数组会把「停用书架上的剧本不出现」这类**负判据**变成假通过（选项还没渲染）。
 * 传入 `want` 时只认「已渲染出目标项」的那一次读值，避免读到旧快照。
 */
async function b27ReadSelectOptions(target, selectLocator, want = () => true, timeoutMs = 8000) {
  const deadline = Date.now() + timeoutMs
  let texts = []
  while (Date.now() < deadline) {
    texts = await selectOptionTexts(target, selectLocator)
    if (texts.length > 0 && want(texts)) {
      return texts
    }
    await target.waitForTimeout(120)
  }
  return texts
}

/** 某一行（按行内文字找）某个 `data-testid` 单元格的文案；等它变成 `expected`、返回 trim 后的值。 */
async function b27WaitRowCellText(pageRef, rowLocator, expected, timeout = 15000) {
  let actual = ''
  const deadline = Date.now() + timeout
  while (Date.now() < deadline) {
    actual = ((await rowLocator.innerText().catch(() => '')) ?? '').trim()
    if (actual === expected) {
      return actual
    }
    await pageRef.waitForTimeout(120)
  }
  return actual
}

// ---------- 第 49 条（D43-①）：剧本发布前置（全部章节必须先发布）----------
await check('批次27：剧本发布前置——两章只发布一章时发布剧本被拒（40930，提示含「章节」），两章都发布后成功（§34.2 / §34.4 / D43-①）', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  // ---------- ① 界面建剧本：列表页「新建剧本」→ 详情页 ----------
  await page.goto(`${BASE}/scenarios`, { waitUntil: 'domcontentloaded' })
  await page.getByRole('button', { name: '新建剧本' }).click()
  const createDialog = page.locator('.el-dialog').filter({ hasText: '新建剧本' }).first()
  await createDialog.waitFor({ state: 'visible', timeout: 15000 })
  await createDialog.getByPlaceholder('必填，≤ 200 字').fill(B27_PUBLISH_SCENARIO_NAME)
  await createDialog.getByRole('button', { name: '创建' }).click()
  await createDialog.waitFor({ state: 'hidden', timeout: 15000 })

  const scenarioRow = page.locator('.el-table__row').filter({ hasText: B27_PUBLISH_SCENARIO_NAME }).first()
  await scenarioRow.waitFor({ state: 'visible', timeout: 15000 })
  await scenarioRow.locator('a').first().click()
  await page.waitForURL(/\/scenarios\/[^/]+$/, { timeout: 15000 })
  const scenarioId = new URL(page.url()).pathname.split('/')[2]
  must(HEX32.test(scenarioId), `剧本详情 URL 里应是 32 位剧本ID：实际「${scenarioId}」`)
  await page.locator('[data-testid="scenario-chapters-table"]').waitFor({ state: 'visible', timeout: 15000 })

  // ---------- ② 界面建两章（序号默认 = 当前最大 + 1）----------
  const createChapterViaUi = async (chapterName) => {
    await page.getByRole('button', { name: '新增章节' }).click()
    const dialog = page.locator('.el-dialog').filter({ hasText: '新增章节' }).first()
    await dialog.waitFor({ state: 'visible', timeout: 15000 })
    await dialog.getByPlaceholder('必填，≤ 200 字').fill(chapterName)
    await dialog.getByRole('button', { name: '新增' }).click()
    await dialog.waitFor({ state: 'hidden', timeout: 15000 })
    await waitForRowText(page, chapterName)
  }
  await createChapterViaUi(B27_PUBLISH_CHAPTER_A)
  await createChapterViaUi(B27_PUBLISH_CHAPTER_B)

  const chaptersProbe = await apiProbe(page, `/api/scenarios/${scenarioId}/chapters`, 'GET')
  must(
    chaptersProbe.status === 200 && chaptersProbe.body?.code === 0,
    `读章节列表失败：${chaptersProbe.status}/${JSON.stringify(chaptersProbe.body)}`
  )
  const chapters = chaptersProbe.body.data ?? []
  must(
    chapters.length === 2,
    `界面建两章后接口应返回 2 章：实际 ${chapters.length} 章 ${JSON.stringify(
      chapters.map((c) => c.chapterName)
    )}`
  )
  const chapterA = chapters.find((c) => c.chapterName === B27_PUBLISH_CHAPTER_A)
  const chapterB = chapters.find((c) => c.chapterName === B27_PUBLISH_CHAPTER_B)
  must(!!chapterA?.chapterId, `章节表里找不到「${B27_PUBLISH_CHAPTER_A}」：${JSON.stringify(chapters)}`)
  must(!!chapterB?.chapterId, `章节表里找不到「${B27_PUBLISH_CHAPTER_B}」：${JSON.stringify(chapters)}`)
  must(
    chapterA.status === 'DRAFT' && chapterB.status === 'DRAFT',
    `新建章节都应先是草稿：实际 ${JSON.stringify(chapters.map((c) => `${c.chapterName}/${c.status}`))}`
  )

  // ---------- ③ 只发布第一章：另一章仍是草稿 ----------
  const chapterStatusesOf = async () => {
    const probe = await apiProbe(page, `/api/scenarios/${scenarioId}/chapters`, 'GET')
    return (probe.body?.data ?? []).map((c) => `${c.chapterName}/${c.status}`)
  }
  await page.locator(`[data-testid="chapter-publish-${chapterA.chapterId}"]`).click()
  await page
    .locator(`[data-testid="chapter-publish-${chapterA.chapterId}"]`)
    .waitFor({ state: 'detached', timeout: 15000 })
    .catch(async () => {
      throw new Error(`发布第一章后界面没刷新（「发布」按钮还在）：接口章节状态 ${JSON.stringify(await chapterStatusesOf())}`)
    })
  const afterChapterA = await chapterStatusesOf()
  must(
    afterChapterA.some((s) => s === `${B27_PUBLISH_CHAPTER_A}/PUBLISHED`),
    `发布第一章后接口应是 PUBLISHED：实际 ${JSON.stringify(afterChapterA)}`
  )
  await page.waitForFunction(
    (chapterName) => {
      const rows = Array.from(document.querySelectorAll('.el-table__row'))
      const row = rows.find((r) => (r.textContent ?? '').includes(chapterName))
      return (row?.textContent ?? '').includes('已发布')
    },
    B27_PUBLISH_CHAPTER_A,
    { timeout: 15000 }
  )
  await waitForRowText(page, B27_PUBLISH_CHAPTER_B)
  must(
    !(await page.locator('.el-table__row').filter({ hasText: B27_PUBLISH_CHAPTER_B }).first().innerText()).includes(
      '已发布'
    ),
    '只发布第一章时，第二章应仍是草稿（否则 40930 这条判据不成立）'
  )

  // ---------- ④ 点「发布」剧本：被拒 40930，提示含「章节」，剧本仍是草稿 ----------
  await page.locator('[data-testid="scenario-publish-btn"]').click()
  const scenarioError = page.locator('[data-testid="scenario-error"]')
  await scenarioError.waitFor({ state: 'visible', timeout: 15000 })
  const rejectText = (await scenarioError.innerText()).trim()
  must(/40930/.test(rejectText), `发布前置失败应显示后端码 40930：实际「${rejectText}」`)
  must(
    rejectText.includes('章节'),
    `40930 的提示应说明「章节」未全部发布：实际「${rejectText}」`
  )
  const afterReject = await apiProbe(page, `/api/scenarios/${scenarioId}`, 'GET')
  must(
    afterReject.status === 200 &&
      afterReject.body?.code === 0 &&
      afterReject.body?.data?.status === 'DRAFT',
    `被 40930 拒后剧本必须仍是草稿（后端闸生效、没有半发布）：实际 ${JSON.stringify(
      afterReject.body?.data?.status
    )}`
  )
  must(
    await page.locator('[data-testid="scenario-publish-btn"]').isVisible(),
    '被拒后「发布」按钮应还在（剧本仍是草稿，不能出现已发布态）'
  )

  // ---------- ⑤ 发布第二章后再发布剧本：成功 ----------
  await page.locator(`[data-testid="chapter-publish-${chapterB.chapterId}"]`).click()
  await page
    .locator(`[data-testid="chapter-publish-${chapterB.chapterId}"]`)
    .waitFor({ state: 'detached', timeout: 15000 })
    .catch(async () => {
      throw new Error(`发布第二章后界面没刷新（「发布」按钮还在）：接口章节状态 ${JSON.stringify(await chapterStatusesOf())}`)
    })
  await page.locator('[data-testid="scenario-publish-btn"]').click()
  await page
    .locator('[data-testid="scenario-publish-btn"]')
    .waitFor({ state: 'detached', timeout: 15000 })
    .catch(async () => {
      const probe = await apiProbe(page, `/api/scenarios/${scenarioId}`, 'GET')
      throw new Error(
        `两章都发布后发布剧本应成功（「发布」按钮应消失）：接口剧本状态 ${JSON.stringify(
          probe.body?.data?.status
        )}、章节状态 ${JSON.stringify(await chapterStatusesOf())}`
      )
    })
  const publishedProbe = await apiProbe(page, `/api/scenarios/${scenarioId}`, 'GET')
  must(
    publishedProbe.status === 200 &&
      publishedProbe.body?.code === 0 &&
      publishedProbe.body?.data?.status === 'PUBLISHED',
    `两章都发布后剧本应变成「已发布」：实际 ${JSON.stringify(publishedProbe.body?.data?.status)}`
  )

  await page.screenshot({ path: path.join(OUT, '49-scenario-publish-gate.png') })
  const fresh = pageErrors.slice(before)
  must(fresh.length === 0, `剧本发布前置这条链路不该有未捕获异常：${fresh.join(' | ')}`)
})

// ---------- 第 50 条（D43-③）：停用书架不能开新团 ----------
await check('批次27：停用书架不能开新团——新建战役下拉不含该书架剧本，直调 POST /api/campaigns 返回 409/40931（§34.2 / §34.4 / D43-③）', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  // ---------- ① 前置（接口造）：新剧本 → 章 → 发布章节 → 发布剧本 → 新书架 → 上架 → 停用 ----------
  const sc = await apiProbe(page, '/api/scenarios', 'POST', {
    scenarioName: B27_DISABLED_SCENARIO_NAME,
    scenarioSummary: '批次 27 冒烟：停用书架不能开新团'
  })
  must(
    sc.status === 200 && sc.body?.code === 0,
    `建剧本「${B27_DISABLED_SCENARIO_NAME}」失败：${sc.status}/${JSON.stringify(sc.body)}`
  )
  const scenarioId = sc.body.data.scenarioId
  const ch = await apiProbe(page, `/api/scenarios/${scenarioId}/chapters`, 'POST', {
    chapterNo: 1,
    chapterName: B27_DISABLED_CHAPTER_NAME,
    chapterContent: '批次 27 冒烟：停用书架不能开新团'
  })
  must(
    ch.status === 200 && ch.body?.code === 0,
    `建章节失败：${ch.status}/${JSON.stringify(ch.body)}`
  )
  const chPub = await apiProbe(page, `/api/chapters/${ch.body.data.chapterId}/publish`, 'POST')
  must(
    chPub.status === 200 && chPub.body?.code === 0,
    `发布章节失败（§34.2：剧本发布要求章节先发布）：${chPub.status}/${JSON.stringify(chPub.body)}`
  )
  const scenarioPub = await apiProbe(page, `/api/scenarios/${scenarioId}/publish`, 'POST')
  must(
    scenarioPub.status === 200 && scenarioPub.body?.code === 0,
    `发布剧本失败：${scenarioPub.status}/${JSON.stringify(scenarioPub.body)}`
  )

  const shelf = await apiProbe(page, '/api/bookshelves', 'POST', { bookshelfName: B27_DISABLED_SHELF_NAME })
  must(
    shelf.status === 200 && shelf.body?.code === 0,
    `建书架「${B27_DISABLED_SHELF_NAME}」失败：${shelf.status}/${JSON.stringify(shelf.body)}`
  )
  const bookshelfId = shelf.body.data.bookshelfId
  const shelve = await apiProbe(page, `/api/bookshelves/${bookshelfId}/scenarios`, 'POST', { scenarioId })
  must(
    shelve.status === 200 && shelve.body?.code === 0,
    `新剧本上架到新书架失败：${shelve.status}/${JSON.stringify(shelve.body)}`
  )
  const disabled = await apiProbe(page, `/api/bookshelves/${bookshelfId}/disable`, 'POST')
  must(
    disabled.status === 200 && disabled.body?.code === 0 && disabled.body?.data?.status === 'DISABLED',
    `停用书架失败：${disabled.status}/${JSON.stringify(disabled.body)}`
  )

  // ---------- ② 界面新建战役：下拉不含停用书架上的剧本，但含演示剧本（证明确实读到了候选）----------
  await page.goto(`${BASE}/campaigns`, { waitUntil: 'domcontentloaded' })
  await page.getByRole('button', { name: '新建战役' }).click()
  const dialog = page.locator('.el-dialog').filter({ hasText: '新建战役' }).first()
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  const scenarioSelect = dialog.locator('[data-testid="campaign-scenario-select"]')
  await scenarioSelect.waitFor({ state: 'visible', timeout: 15000 })
  const optionsWhileDisabled = await b27ReadSelectOptions(
    page,
    scenarioSelect,
    (texts) => texts.some((t) => t.includes('迷雾灯塔'))
  )
  must(
    optionsWhileDisabled.some((t) => t.includes('迷雾灯塔')),
    `新建战役下拉应含启用书架上的演示剧本「迷雾灯塔」（证明候选读到了）：实际 ${JSON.stringify(
      optionsWhileDisabled
    )}`
  )
  must(
    !optionsWhileDisabled.some((t) => t.includes(B27_DISABLED_SCENARIO_NAME)),
    `停用书架上的剧本「${B27_DISABLED_SCENARIO_NAME}」不该出现在新建战役下拉：实际 ${JSON.stringify(
      optionsWhileDisabled
    )}`
  )
  await page.screenshot({ path: path.join(OUT, '50-campaign-dropdown-disabled-shelf.png') })

  // ---------- ③ 直调接口：即使绕过下拉，后端也必须拒 409/40931 ----------
  const rejected = await apiProbe(page, '/api/campaigns', 'POST', {
    campaignName: B27_DISABLED_CAMPAIGN_NAME,
    scenarioId
  })
  must(
    rejected.status === 409 && rejected.body?.code === 40931,
    `停用书架上的剧本不能开新团：应 409/40931（§34.3），实际 ${rejected.status}/${JSON.stringify(
      rejected.body
    )}`
  )

  // ---------- ④ 反证：重新启用书架后，下拉又能看到该剧本（过滤依据是书架状态）----------
  await dialog.getByRole('button', { name: '取消' }).click()
  await dialog.waitFor({ state: 'hidden', timeout: 15000 })
  const enabled = await apiProbe(page, `/api/bookshelves/${bookshelfId}/enable`, 'POST')
  must(
    enabled.status === 200 && enabled.body?.code === 0 && enabled.body?.data?.status === 'ENABLED',
    `重新启用书架失败：${enabled.status}/${JSON.stringify(enabled.body)}`
  )
  await page.getByRole('button', { name: '新建战役' }).click()
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  await scenarioSelect.waitFor({ state: 'visible', timeout: 15000 })
  const optionsAfterEnable = await b27ReadSelectOptions(
    page,
    scenarioSelect,
    (texts) => texts.some((t) => t.includes(B27_DISABLED_SCENARIO_NAME))
  )
  must(
    optionsAfterEnable.some((t) => t.includes(B27_DISABLED_SCENARIO_NAME)),
    `重新启用书架后该剧本应回到新建战役下拉（说明过滤依据是书架状态，不是剧本缺失）：实际 ${JSON.stringify(
      optionsAfterEnable
    )}`
  )
  await dialog.getByRole('button', { name: '取消' }).click()
  await dialog.waitFor({ state: 'hidden', timeout: 15000 })

  const fresh = pageErrors.slice(before)
  must(fresh.length === 0, `停用书架这条链路不该有未捕获异常：${fresh.join(' | ')}`)
})

// ---------- 第 51 条（D43-④）：撤回分享后接收方书架条目自动下架 ----------
await check('批次27：撤回分享后接收方书架条目自动下架——书架详情显示「下架」，接口 status=UNSHELVED（§34.2 / §34.4 / D43-④）', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const adminPage = await adminContext.newPage()
  const adminErrors = []
  adminPage.on('pageerror', (e) => adminErrors.push(e.message))
  const shopBContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const shopBPage = await shopBContext.newPage()
  const shopBErrors = []
  shopBPage.on('pageerror', (e) => shopBErrors.push(e.message))

  try {
    // ---------- ① 前置：A（主 context）建剧本并发布（章节先发布）；管理员建店家 B ----------
    const sc = await apiProbe(page, '/api/scenarios', 'POST', {
      scenarioName: B27_SHARE_SCENARIO_NAME,
      scenarioSummary: '批次 27 冒烟：撤回分享自动下架'
    })
    must(
      sc.status === 200 && sc.body?.code === 0,
      `建剧本「${B27_SHARE_SCENARIO_NAME}」失败：${sc.status}/${JSON.stringify(sc.body)}`
    )
    const scenarioId = sc.body.data.scenarioId
    const ch = await apiProbe(page, `/api/scenarios/${scenarioId}/chapters`, 'POST', {
      chapterNo: 1,
      chapterName: B27_SHARE_CHAPTER_NAME,
      chapterContent: '批次 27 冒烟：撤回分享自动下架'
    })
    must(
      ch.status === 200 && ch.body?.code === 0,
      `建章节失败：${ch.status}/${JSON.stringify(ch.body)}`
    )
    const chPub = await apiProbe(page, `/api/chapters/${ch.body.data.chapterId}/publish`, 'POST')
    must(
      chPub.status === 200 && chPub.body?.code === 0,
      `发布章节失败（§34.2：剧本发布要求章节先发布）：${chPub.status}/${JSON.stringify(chPub.body)}`
    )
    const scenarioPub = await apiProbe(page, `/api/scenarios/${scenarioId}/publish`, 'POST')
    must(
      scenarioPub.status === 200 && scenarioPub.body?.code === 0,
      `发布剧本失败：${scenarioPub.status}/${JSON.stringify(scenarioPub.body)}`
    )

    await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
    const groups = await anonymousRequest(adminPage, '/api/shop-groups')
    must(
      groups.body?.code === 0,
      `匿名读店家组失败：${groups.status}/${JSON.stringify(groups.body)}`
    )
    const demoGroup = (groups.body.data ?? []).find((g) => g.groupName === B27_DEMO_GROUP)
    must(
      !!demoGroup?.groupId,
      `建店家需要启用组「${B27_DEMO_GROUP}」（§29.6 DemoDataSeeder）：实际 ${JSON.stringify(
        (groups.body.data ?? []).map((g) => g.groupName)
      )}`
    )
    const shopB = await apiProbe(adminPage, '/api/admin/shops', 'POST', {
      loginName: B27_SHOP_B_LOGIN,
      password: B27_SHOP_B_PASSWORD,
      nickname: `批次27冒烟店家B-${RUN}`,
      groupId: demoGroup.groupId
    })
    must(
      shopB.status === 200 && shopB.body?.code === 0 && !!shopB.body?.data?.userId,
      `管理员建店家 B「${B27_SHOP_B_LOGIN}」失败：${shopB.status}/${JSON.stringify(shopB.body)}`
    )
    const shopBUserId = shopB.body.data.userId

    // ---------- ② A 分享给 B；B 建书架并上架 ----------
    const share = await apiProbe(page, `/api/scenarios/${scenarioId}/shares`, 'POST', {
      toUserId: shopBUserId
    })
    must(
      share.status === 200 && share.body?.code === 0 && !!share.body?.data?.shareId,
      `分享剧本给店家 B 失败：${share.status}/${JSON.stringify(share.body)}`
    )
    const shareId = share.body.data.shareId

    await loginOn(shopBPage, B27_SHOP_B_LOGIN, B27_SHOP_B_PASSWORD)
    const shelf = await apiProbe(shopBPage, '/api/bookshelves', 'POST', {
      bookshelfName: B27_SHARE_SHELF_NAME
    })
    must(
      shelf.status === 200 && shelf.body?.code === 0,
      `店家 B 建书架「${B27_SHARE_SHELF_NAME}」失败：${shelf.status}/${JSON.stringify(shelf.body)}`
    )
    const bookshelfId = shelf.body.data.bookshelfId
    const shelve = await apiProbe(shopBPage, `/api/bookshelves/${bookshelfId}/scenarios`, 'POST', {
      scenarioId
    })
    must(
      shelve.status === 200 && shelve.body?.code === 0,
      `店家 B 上架剧本失败：${shelve.status}/${JSON.stringify(shelve.body)}`
    )
    // 前置反证：撤回前这条目必须是「上架」（否则「自动下架」无从谈起）
    const beforeRevoke = await apiProbe(shopBPage, `/api/bookshelves/${bookshelfId}`, 'GET')
    const beforeRevokeRow = (beforeRevoke.body?.data?.items ?? []).find((i) => i.scenarioId === scenarioId)
    must(
      beforeRevokeRow?.status === 'SHELVED',
      `撤回前 B 的书架上该剧本应是 SHELVED：实际 ${JSON.stringify(
        (beforeRevoke.body?.data?.items ?? []).map((i) => `${i.scenarioName}/${i.status}`)
      )}`
    )

    // ---------- ③ A 撤回分享：同一事务把 B 书架条目改成 UNSHELVED ----------
    const revoke = await apiProbe(page, `/api/scenarios/${scenarioId}/shares/${shareId}/revoke`, 'POST')
    must(
      revoke.status === 200 && revoke.body?.code === 0,
      `撤回分享失败：${revoke.status}/${JSON.stringify(revoke.body)}`
    )
    must(
      revoke.body?.data?.status === 'REVOKED',
      `撤回后分享状态应是 REVOKED：实际 ${JSON.stringify(revoke.body?.data?.status)}`
    )
    const afterRevoke = await apiProbe(shopBPage, `/api/bookshelves/${bookshelfId}`, 'GET')
    const afterRevokeRow = (afterRevoke.body?.data?.items ?? []).find((i) => i.scenarioId === scenarioId)
    must(
      afterRevokeRow?.status === 'UNSHELVED',
      `撤回分享应在同一事务里把接收方书架条目改成 UNSHELVED（§34.2）：实际 ${JSON.stringify(
        afterRevokeRow?.status
      )}`
    )

    // ---------- ④ B 的书架详情：该条目显示「下架」，且给出「重新上架」入口 ----------
    await shopBPage.goto(`${BASE}/bookshelves/${bookshelfId}`, { waitUntil: 'domcontentloaded' })
    const itemsTable = shopBPage.locator('[data-testid="shelf-items-table"]')
    await itemsTable.waitFor({ state: 'visible', timeout: 15000 })
    const itemRow = itemsTable.locator('.el-table__row').filter({ hasText: B27_SHARE_SCENARIO_NAME }).first()
    await itemRow.waitFor({ state: 'visible', timeout: 15000 })
    const statusText = await b27WaitRowCellText(
      shopBPage,
      itemRow.locator('[data-testid="shelf-item-status"]'),
      '下架'
    )
    must(statusText === '下架', `B 的书架详情该条目应显示「下架」（字典 SHELF_SCENARIO_STATUS/UNSHELVED）：实际「${statusText}」`)
    must(
      await itemRow.locator('button', { hasText: '重新上架' }).isVisible(),
      '自动下架后该条目行应出现「重新上架」入口（说明行仍保留、只是状态变了）'
    )
    await shopBPage.screenshot({ path: path.join(OUT, '51-revoke-share-auto-delist.png') })

    must(shopBErrors.length === 0, `店家 B 的书架详情不该有未捕获异常：${shopBErrors.join(' | ')}`)
  } finally {
    await shopBContext.close()
    await adminContext.close()
  }

  must(adminErrors.length === 0, `管理员建店家 B 这条链路不该有未捕获异常：${adminErrors.join(' | ')}`)
  const fresh = pageErrors.slice(before)
  must(fresh.length === 0, `店家 A 的分享 / 撤回链路不该有未捕获异常：${fresh.join(' | ')}`)
})

// =====================================================================================
// （契约 §35）：D30 基础数据维护页（第 52–53 条）
//
// 两套端点、三个页签：字典码值（§35.2 新增的 5 个写接口，管理列表**全量含停用**）+ 种族 / 职业
// （§27.2 已冻结的 12 个端点，本批只补前端管理入口、**后端零改动**）。
//
// 判据纪律（与既有 51 条一致）：
//   - 先等目标真的可见 / 选项真的渲染出来再断言，**不拿空列表当结论**（负判据必须同时证明
//     「列表非空」且「目标不在」——否则「下拉还没加载」会被当成「停用生效」）；
//   - 失败信息带**实测值**（行文本 / 下拉选项 / 接口 code）；
//   - 页面状态用**真浏览器点出来**，接口探针只做「同一事实的第二个证据」（尤其 409/40932）；
//   - 「停用 → 下拉消失」必须**整页重载**后再读：下拉数据是页面挂载时异步拉的（§27.6 / 约定 6），
//     拿旧 DOM 断言等于用上一次的缓存证明这次生效；
//   - 名字带 `RUN`：每次运行都真的走一遍「界面新建」，重跑不撞名；码值仍满足 ^[A-Z][A-Z0-9_]{0,63}$。
// =====================================================================================

const B28_DICT_TYPE = 'ITEM_TYPE'
const B28_DICT_CODE = `SMOKE_ITEM_TYPE_${RUN}`
const B28_DICT_LABEL = `冒烟物品类型-${RUN}`
const B28_DICT_LABEL_EDITED = `冒烟物品类型改-${RUN}`
const B28_DICT_COLOR = '#123456'
const B28_DICT_COLOR_EDITED = '#654321'
const B28_DICT_COLOR_RGB = 'rgb(18, 52, 86)'
const B28_DICT_COLOR_EDITED_RGB = 'rgb(101, 67, 33)'
const B28_RACE_NAME = `冒烟种族-${RUN}`
const B28_PROFESSION_NAME = `冒烟职业-${RUN}`

/** 进「基础数据维护」页 → 切到字典页签 → 选中 ITEM_TYPE 并等表格真的有行。 */
async function b28OpenDictTab(target) {
  await target.goto(`${BASE}/admin/base-data`, { waitUntil: 'domcontentloaded' })
  await target.locator('[data-testid="base-data-tab-dict"]').click()
  const typeSelect = target.locator('[data-testid="dict-type-select"]')
  await typeSelect.waitFor({ state: 'visible', timeout: 15000 })
  await pickSelectByText(target, typeSelect, B28_DICT_TYPE)
  await target.locator('[data-testid="dict-table"]').waitFor({ state: 'visible', timeout: 15000 })
  // 表格数据是异步拉的：先等**至少一行**渲染出来，不拿空表当结论
  await target.waitForFunction(
    () => document.querySelectorAll('[data-testid="dict-table"] .el-table__row').length > 0,
    null,
    { timeout: 15000 }
  )
  return typeSelect
}

/** 字典页签里按 code 定位那一行（code 带 RUN，全局唯一；行内文字含 code）。 */
function b28DictRow(target, code) {
  return target.locator('[data-testid="dict-table"] .el-table__row').filter({ hasText: code }).first()
}

/**
 * 打开 NPC 建卡弹窗，读指定几个建卡下拉的**全部选项文案**（读完取消弹窗）。
 * 每次调用都**整页重载**：下拉数据是页面挂载时异步拉的，停用 / 启用后必须重新拉才证明生效。
 */
async function b28NpcDefOptions(target, testIds) {
  await target.goto(`${BASE}/npc-characters`, { waitUntil: 'domcontentloaded' })
  await target.getByRole('button', { name: '新建 NPC' }).click()
  const dialog = target.locator('.el-dialog').filter({ hasText: '新建 NPC 角色卡' }).first()
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  const options = {}
  for (const testId of testIds) {
    const select = dialog.locator(`[data-testid="${testId}"]`)
    // 加载失败时建卡表单会降级成手填 ID（§27.6）——那本判据要验的下拉就不在了，给明确的失败原因
    await select.waitFor({ state: 'visible', timeout: 5000 }).catch(() => {})
    must(
      await select.isVisible().catch(() => false),
      `NPC 建卡弹窗里没有 [data-testid="${testId}"]（降级成手填 ID 了）：先确认 GET /api/races / GET /api/professions 在前端可用`
    )
    options[testId] = await b27ReadSelectOptions(target, select, (texts) => texts.length > 0)
  }
  await dialog.getByRole('button', { name: '取消' }).click()
  await dialog.waitFor({ state: 'hidden', timeout: 15000 })
  return options
}

// ---------- 第 52 条（§35.5）：字典码值维护 ----------
await check(
  '批次28：管理员「基础数据维护→字典」新建码值 → 物品定义类型下拉出现 → 编辑 → 停用消失 → 再启用恢复；重复 code 409/40932（§35.2 / §35.4 / §35.5）',
  async () => {
    const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const adminPage = await adminContext.newPage()
    const adminErrors = []
    adminPage.on('pageerror', (e) => adminErrors.push(e.message))
    try {
      // ---------- ① 管理员菜单有「基础数据维护」，点进去是可用的管理页（§35.4 第一条）----------
      await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      const menuItem = adminPage.locator('.el-menu-item').filter({ hasText: '基础数据维护' }).first()
      await menuItem.waitFor({ state: 'visible', timeout: 15000 })
      await menuItem.click()
      await adminPage.waitForURL(/\/admin\/base-data$/, { timeout: 15000 })
      await adminPage.locator('[data-testid="base-data-title"]').waitFor({ state: 'visible', timeout: 15000 })

      // ---------- ② 字典页签：类型下拉来自 GET /api/admin/dicts 的 groups；选 ITEM_TYPE 后表里有行 ----------
      const dictTypeSelect = await b28OpenDictTab(adminPage)
      must(
        (await dictTypeSelect.innerText()).includes(B28_DICT_TYPE),
        `字典类型下拉选中后应显示「${B28_DICT_TYPE}」：实际「${(await dictTypeSelect.innerText()).trim()}」`
      )

      // ---------- ③ 新建码值（类型由当前选中类型带入；§35.2 新建恒 status = 1）----------
      await adminPage.locator('[data-testid="dict-create-button"]').click()
      const createDialog = adminPage.locator('.el-dialog').filter({ hasText: '新建码值' }).first()
      await createDialog.waitFor({ state: 'visible', timeout: 15000 })
      const createTypeValue = await createDialog.locator('[data-testid="dict-form-type"]').inputValue()
      must(
        createTypeValue === B28_DICT_TYPE,
        `新建弹窗的类型应由当前选中类型带入：期望「${B28_DICT_TYPE}」，实际「${createTypeValue}」`
      )
      await createDialog.locator('[data-testid="dict-form-code"]').fill(B28_DICT_CODE)
      await createDialog.locator('[data-testid="dict-form-label"]').fill(B28_DICT_LABEL)
      await typeInto(createDialog.locator('[data-testid="dict-form-sort"] input'), '90')
      await createDialog.locator('[data-testid="dict-form-color"]').fill(B28_DICT_COLOR)
      await createDialog.locator('[data-testid="dict-submit"]').click()
      await createDialog.waitFor({ state: 'hidden', timeout: 15000 })
      await waitForRowText(adminPage, B28_DICT_CODE)

      let dictRow = b28DictRow(adminPage, B28_DICT_CODE)
      const createdStatus = await b27WaitRowCellText(
        adminPage,
        dictRow.locator('[data-testid="dict-row-status"]'),
        '启用'
      )
      must(createdStatus === '启用', `新建码值应立刻是「启用」（§35.2 新建恒 status = 1）：实际「${createdStatus}」`)
      const createdSort = (await dictRow.locator('[data-testid="dict-row-sort"]').innerText()).trim()
      must(createdSort === '90', `新建后排序应显示 90：实际「${createdSort}」`)
      const createdColor = (await dictRow.locator('[data-testid="dict-row-color"]').innerText()).trim()
      must(createdColor.includes(B28_DICT_COLOR), `新建后颜色列应显示 #123456：实际「${createdColor}」`)
      const createdSwatch = await dictRow
        .locator('[data-testid="dict-row-swatch"]')
        .evaluate((el) => getComputedStyle(el).backgroundColor)
      must(
        createdSwatch === B28_DICT_COLOR_RGB,
        `颜色色块应真的渲染成 #123456（${B28_DICT_COLOR_RGB}）：实际 ${createdSwatch}`
      )

      // ---------- ④ 物品定义页：类型下拉**出现**它（查界面渲染出来的选项，不是接口有就算）----------
      await adminPage.goto(`${BASE}/items`, { waitUntil: 'domcontentloaded' })
      const itemTypeSelect = adminPage.locator('[data-testid="item-filter-type"]')
      await itemTypeSelect.waitFor({ state: 'visible', timeout: 15000 })
      const optionsAfterCreate = await b27ReadSelectOptions(adminPage, itemTypeSelect, (texts) =>
        texts.some((t) => t.includes(B28_DICT_LABEL))
      )
      must(
        optionsAfterCreate.some((t) => t.includes(B28_DICT_LABEL)),
        `新建码值后物品定义页类型下拉应出现「${B28_DICT_LABEL}」：实际 ${JSON.stringify(optionsAfterCreate)}`
      )

      // ---------- ⑤ 编辑：名称 / 排序 / 颜色都能改；**代码列只读**（§35.2 PUT 不收 itemCode）----------
      await b28OpenDictTab(adminPage)
      await waitForRowText(adminPage, B28_DICT_CODE)
      dictRow = b28DictRow(adminPage, B28_DICT_CODE)
      await dictRow.locator('[data-testid="dict-edit"]').click()
      const editDialog = adminPage.locator('.el-dialog').filter({ hasText: '编辑码值' }).first()
      await editDialog.waitFor({ state: 'visible', timeout: 15000 })
      const editCodeInput = editDialog.locator('[data-testid="dict-form-code"]')
      must(await editCodeInput.isDisabled(), '编辑码值时「代码」必须只读（disabled）：PUT 不收 itemCode（§35.2）')
      const editCodeValue = await editCodeInput.inputValue()
      must(
        editCodeValue === B28_DICT_CODE,
        `编辑弹窗的代码应是「${B28_DICT_CODE}」：实际「${editCodeValue}」`
      )
      await editDialog.locator('[data-testid="dict-form-label"]').fill(B28_DICT_LABEL_EDITED)
      await typeInto(editDialog.locator('[data-testid="dict-form-sort"] input'), '91')
      await editDialog.locator('[data-testid="dict-form-color"]').fill(B28_DICT_COLOR_EDITED)
      await editDialog.locator('[data-testid="dict-submit"]').click()
      await editDialog.waitFor({ state: 'hidden', timeout: 15000 })
      await waitForRowText(adminPage, B28_DICT_LABEL_EDITED)
      dictRow = b28DictRow(adminPage, B28_DICT_CODE)
      const editedLabel = (await dictRow.locator('[data-testid="dict-row-label"]').innerText()).trim()
      must(
        editedLabel === B28_DICT_LABEL_EDITED,
        `编辑后名称应显示新值「${B28_DICT_LABEL_EDITED}」：实际「${editedLabel}」`
      )
      const editedSort = (await dictRow.locator('[data-testid="dict-row-sort"]').innerText()).trim()
      must(editedSort === '91', `编辑后排序应显示 91：实际「${editedSort}」`)
      const editedSwatch = await dictRow
        .locator('[data-testid="dict-row-swatch"]')
        .evaluate((el) => getComputedStyle(el).backgroundColor)
      must(
        editedSwatch === B28_DICT_COLOR_EDITED_RGB,
        `编辑后色块应是 #654321（${B28_DICT_COLOR_EDITED_RGB}）：实际 ${editedSwatch}`
      )

      // ---------- ⑥ 停用：维护页状态变「停用」、行仍在；物品定义页类型下拉**消失**（§35.2 公开读只出启用项）----------
      dictRow = b28DictRow(adminPage, B28_DICT_CODE)
      await dictRow.locator('[data-testid="dict-disable"]').click()
      await adminPage.locator('.el-message-box').getByRole('button', { name: '确认停用' }).click()
      const disabledStatus = await b27WaitRowCellText(
        adminPage,
        dictRow.locator('[data-testid="dict-row-status"]'),
        '停用'
      )
      must(
        disabledStatus === '停用',
        `停用后维护页（GET /api/admin/dicts 全量含停用）该行状态应是「停用」：实际「${disabledStatus}」`
      )
      must(await dictRow.isVisible(), '停用只是改状态：码值行应仍在维护页列表里（公开读消失 ≠ 管理列表消失）')

      await adminPage.goto(`${BASE}/items`, { waitUntil: 'domcontentloaded' })
      await itemTypeSelect.waitFor({ state: 'visible', timeout: 15000 })
      const optionsWhileDisabled = await b27ReadSelectOptions(
        adminPage,
        itemTypeSelect,
        (texts) => texts.length > 0 && !texts.some((t) => t.includes(B28_DICT_LABEL_EDITED))
      )
      must(
        optionsWhileDisabled.length > 0 &&
          !optionsWhileDisabled.some((t) => t.includes(B28_DICT_LABEL_EDITED)),
        `停用后物品定义页类型下拉里不该再有「${B28_DICT_LABEL_EDITED}」（公开读只出启用项，§35.2）：实际 ${JSON.stringify(
          optionsWhileDisabled
        )}`
      )

      // ---------- ⑦ 再启用：下拉恢复（停用 → 启用立刻恢复，§35.2）----------
      await b28OpenDictTab(adminPage)
      await waitForRowText(adminPage, B28_DICT_CODE)
      dictRow = b28DictRow(adminPage, B28_DICT_CODE)
      await dictRow.locator('[data-testid="dict-enable"]').click()
      await adminPage.locator('.el-message-box').getByRole('button', { name: '确认启用' }).click()
      const reEnabledStatus = await b27WaitRowCellText(
        adminPage,
        dictRow.locator('[data-testid="dict-row-status"]'),
        '启用'
      )
      must(reEnabledStatus === '启用', `再启用后维护页状态应是「启用」：实际「${reEnabledStatus}」`)

      await adminPage.goto(`${BASE}/items`, { waitUntil: 'domcontentloaded' })
      await itemTypeSelect.waitFor({ state: 'visible', timeout: 15000 })
      const optionsAfterEnable = await b27ReadSelectOptions(adminPage, itemTypeSelect, (texts) =>
        texts.some((t) => t.includes(B28_DICT_LABEL_EDITED))
      )
      must(
        optionsAfterEnable.some((t) => t.includes(B28_DICT_LABEL_EDITED)),
        `再启用后物品定义页类型下拉应恢复「${B28_DICT_LABEL_EDITED}」：实际 ${JSON.stringify(optionsAfterEnable)}`
      )

      // ---------- ⑧ 负控：重复 itemCode → HTTP 409 / code 40932（§35.3）----------
      await b28OpenDictTab(adminPage)
      await adminPage.locator('[data-testid="dict-create-button"]').click()
      const dupDialog = adminPage.locator('.el-dialog').filter({ hasText: '新建码值' }).first()
      await dupDialog.waitFor({ state: 'visible', timeout: 15000 })
      await dupDialog.locator('[data-testid="dict-form-code"]').fill(B28_DICT_CODE)
      await dupDialog.locator('[data-testid="dict-form-label"]').fill('重复码值负控')
      await dupDialog.locator('[data-testid="dict-submit"]').click()
      const dupError = dupDialog.locator('[data-testid="dict-form-error"]')
      await dupError.waitFor({ state: 'visible', timeout: 15000 }).catch(() => {})
      must(await dupError.isVisible(), '重复 itemCode 新建必须失败并就地提示（后端 409/40932），不能静默成功')
      const dupErrorText = (await dupError.innerText()).trim()
      must(dupErrorText.includes('40932'), `重复 itemCode 的提示应带错误码 40932（§35.3）：实际「${dupErrorText}」`)
      must(
        dupErrorText.includes('已存在') || dupErrorText.includes('码值'),
        `重复 itemCode 的提示应说明「该字典类型下已存在这个码值」：实际「${dupErrorText}」`
      )
      must(await dupDialog.isVisible(), '被后端拒绝时新建弹窗必须还在（证明是服务端拒绝，不是前端关窗假装成功）')
      await dupDialog.getByRole('button', { name: '取消' }).click()
      await dupDialog.waitFor({ state: 'hidden', timeout: 15000 })

      // 接口层第二个证据：同一个 code 直调应 409 / 40932（不是前端自己编的码）
      const dupProbe = await apiProbe(adminPage, `/api/dicts/${B28_DICT_TYPE}`, 'POST', {
        itemCode: B28_DICT_CODE,
        itemLabel: '重复码值负控（直调）'
      })
      must(
        dupProbe.status === 409 && dupProbe.body?.code === 40932,
        `重复 itemCode 直调 POST /api/dicts/${B28_DICT_TYPE} 应 409/40932（§35.3）：实际 ${
          dupProbe.status
        }/${JSON.stringify(dupProbe.body)}`
      )

      await adminPage.screenshot({ path: path.join(OUT, '52-base-data-dict.png') })
      must(adminErrors.length === 0, `「基础数据维护 → 字典」这条链路不该有未捕获异常：${adminErrors.join(' | ')}`)
    } finally {
      await adminContext.close()
    }
  }
)

// ---------- 第 53 条（§35.5）：种族 / 职业维护 ----------
await check(
  '批次28：管理员「基础数据维护→种族」新建 → NPC 建卡种族下拉出现 → 停用消失 → 再启用恢复；职业页签同样出现 / 停用消失（§35.4 / §35.5）',
  async () => {
    const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const adminPage = await adminContext.newPage()
    const adminErrors = []
    adminPage.on('pageerror', (e) => adminErrors.push(e.message))
    try {
      await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)

      // ---------- ① 种族页签：新建「冒烟种族」----------
      await adminPage.goto(`${BASE}/admin/base-data`, { waitUntil: 'domcontentloaded' })
      await adminPage.locator('[data-testid="base-data-tab-race"]').click()
      await adminPage.locator('[data-testid="race-table"]').waitFor({ state: 'visible', timeout: 15000 })
      await adminPage.locator('[data-testid="race-create-button"]').click()
      const raceDialog = adminPage.locator('.el-dialog').filter({ hasText: '新建种族' }).first()
      await raceDialog.waitFor({ state: 'visible', timeout: 15000 })
      await raceDialog.locator('[data-testid="race-form-name"]').fill(B28_RACE_NAME)
      await raceDialog.locator('[data-testid="race-form-desc"]').fill('批次28冒烟：种族下拉出现 / 停用消失')
      await raceDialog.locator('[data-testid="race-submit"]').click()
      await raceDialog.waitFor({ state: 'hidden', timeout: 15000 })
      await waitForRowText(adminPage, B28_RACE_NAME)
      let raceRow = adminPage
        .locator('[data-testid="race-table"] .el-table__row')
        .filter({ hasText: B28_RACE_NAME })
        .first()
      const raceStatus = await b27WaitRowCellText(adminPage, raceRow.locator('[data-testid="race-row-status"]'), '启用')
      must(raceStatus === '启用', `新建种族应立刻是「启用」：实际「${raceStatus}」`)

      // ---------- ② NPC 建卡弹窗：种族下拉出现它（界面渲染出来的选项文案）----------
      let npcOptions = await b28NpcDefOptions(adminPage, ['npc-race-select', 'npc-profession-select'])
      must(
        npcOptions['npc-race-select'].includes(B28_RACE_NAME),
        `NPC 建卡种族下拉应出现「${B28_RACE_NAME}」：实际 ${JSON.stringify(npcOptions['npc-race-select'])}`
      )

      // ---------- ③ 维护页停用：行仍在（启用 ∪ ?status=DISABLED），NPC 建卡下拉消失 ----------
      await adminPage.goto(`${BASE}/admin/base-data`, { waitUntil: 'domcontentloaded' })
      await adminPage.locator('[data-testid="base-data-tab-race"]').click()
      await waitForRowText(adminPage, B28_RACE_NAME)
      raceRow = adminPage
        .locator('[data-testid="race-table"] .el-table__row')
        .filter({ hasText: B28_RACE_NAME })
        .first()
      await raceRow.locator('[data-testid="race-disable"]').click()
      await adminPage.locator('.el-message-box').getByRole('button', { name: '确认停用' }).click()
      const disabledRaceStatus = await b27WaitRowCellText(
        adminPage,
        raceRow.locator('[data-testid="race-row-status"]'),
        '停用'
      )
      must(disabledRaceStatus === '停用', `停用后维护页该行状态应是「停用」：实际「${disabledRaceStatus}」`)
      must(
        await raceRow.isVisible(),
        '停用只是改状态：种族行应仍在维护页（管理员列表 = 启用 ∪ ?status=DISABLED，§35.4）'
      )

      npcOptions = await b28NpcDefOptions(adminPage, ['npc-race-select'])
      must(
        npcOptions['npc-race-select'].length > 0 && !npcOptions['npc-race-select'].includes(B28_RACE_NAME),
        `停用后 NPC 建卡种族下拉里不该再有「${B28_RACE_NAME}」（公开读只出启用项，§27.1）：实际 ${JSON.stringify(
          npcOptions['npc-race-select']
        )}`
      )

      // ---------- ④ 再启用：维护页状态回到「启用」、NPC 下拉恢复 ----------
      await adminPage.goto(`${BASE}/admin/base-data`, { waitUntil: 'domcontentloaded' })
      await adminPage.locator('[data-testid="base-data-tab-race"]').click()
      await waitForRowText(adminPage, B28_RACE_NAME)
      raceRow = adminPage
        .locator('[data-testid="race-table"] .el-table__row')
        .filter({ hasText: B28_RACE_NAME })
        .first()
      await raceRow.locator('[data-testid="race-enable"]').click()
      await adminPage.locator('.el-message-box').getByRole('button', { name: '确认启用' }).click()
      const reEnabledRaceStatus = await b27WaitRowCellText(
        adminPage,
        raceRow.locator('[data-testid="race-row-status"]'),
        '启用'
      )
      must(reEnabledRaceStatus === '启用', `再启用后维护页状态应是「启用」：实际「${reEnabledRaceStatus}」`)
      npcOptions = await b28NpcDefOptions(adminPage, ['npc-race-select'])
      must(
        npcOptions['npc-race-select'].includes(B28_RACE_NAME),
        `再启用后 NPC 建卡种族下拉应恢复「${B28_RACE_NAME}」：实际 ${JSON.stringify(
          npcOptions['npc-race-select']
        )}`
      )

      // ---------- ⑤ 职业页签：新建「冒烟职业」→ NPC 建卡职业下拉出现 → 停用消失 ----------
      await adminPage.goto(`${BASE}/admin/base-data`, { waitUntil: 'domcontentloaded' })
      await adminPage.locator('[data-testid="base-data-tab-profession"]').click()
      await adminPage.locator('[data-testid="profession-table"]').waitFor({ state: 'visible', timeout: 15000 })
      await adminPage.locator('[data-testid="profession-create-button"]').click()
      const professionDialog = adminPage.locator('.el-dialog').filter({ hasText: '新建职业' }).first()
      await professionDialog.waitFor({ state: 'visible', timeout: 15000 })
      await professionDialog.locator('[data-testid="profession-form-name"]').fill(B28_PROFESSION_NAME)
      await professionDialog.locator('[data-testid="profession-form-desc"]').fill('批次28冒烟：职业下拉出现 / 停用消失')
      await professionDialog.locator('[data-testid="profession-submit"]').click()
      await professionDialog.waitFor({ state: 'hidden', timeout: 15000 })
      await waitForRowText(adminPage, B28_PROFESSION_NAME)
      let professionRow = adminPage
        .locator('[data-testid="profession-table"] .el-table__row')
        .filter({ hasText: B28_PROFESSION_NAME })
        .first()
      const professionStatus = await b27WaitRowCellText(
        adminPage,
        professionRow.locator('[data-testid="profession-row-status"]'),
        '启用'
      )
      must(professionStatus === '启用', `新建职业应立刻是「启用」：实际「${professionStatus}」`)

      npcOptions = await b28NpcDefOptions(adminPage, ['npc-profession-select'])
      must(
        npcOptions['npc-profession-select'].includes(B28_PROFESSION_NAME),
        `NPC 建卡职业下拉应出现「${B28_PROFESSION_NAME}」：实际 ${JSON.stringify(
          npcOptions['npc-profession-select']
        )}`
      )

      await adminPage.goto(`${BASE}/admin/base-data`, { waitUntil: 'domcontentloaded' })
      await adminPage.locator('[data-testid="base-data-tab-profession"]').click()
      await waitForRowText(adminPage, B28_PROFESSION_NAME)
      professionRow = adminPage
        .locator('[data-testid="profession-table"] .el-table__row')
        .filter({ hasText: B28_PROFESSION_NAME })
        .first()
      await professionRow.locator('[data-testid="profession-disable"]').click()
      await adminPage.locator('.el-message-box').getByRole('button', { name: '确认停用' }).click()
      const disabledProfessionStatus = await b27WaitRowCellText(
        adminPage,
        professionRow.locator('[data-testid="profession-row-status"]'),
        '停用'
      )
      must(
        disabledProfessionStatus === '停用',
        `停用后维护页该行状态应是「停用」：实际「${disabledProfessionStatus}」`
      )

      npcOptions = await b28NpcDefOptions(adminPage, ['npc-profession-select'])
      must(
        npcOptions['npc-profession-select'].length > 0 &&
          !npcOptions['npc-profession-select'].includes(B28_PROFESSION_NAME),
        `停用后 NPC 建卡职业下拉里不该再有「${B28_PROFESSION_NAME}」：实际 ${JSON.stringify(
          npcOptions['npc-profession-select']
        )}`
      )

      await adminPage.screenshot({ path: path.join(OUT, '53-base-data-race-profession.png') })
      must(adminErrors.length === 0, `「基础数据维护 → 种族 / 职业」这条链路不该有未捕获异常：${adminErrors.join(' | ')}`)
    } finally {
      await adminContext.close()
    }
  }
)

// =====================================================================================
// （契约 §36 · D44-a）：天赋 / 技能定义 + 种族自带能力 + 职业技能装配上限（第 54 条）
//
// 覆盖范围（§36.5）：天赋页签新建（类型「通用」num_value=5、等级 2、效果「力量 +1」）→ 类型 / 等级 / 效果回显；
// 技能页签新建（类型「主动」、等级 1、消耗「职业点」2）→ 列表回显；种族页签给**演示种族**挂该天赋 + 技能 →
// 保存后**重开弹窗**回显（回显走 GET，不靠回包）；职业页签把新建职业的 skillSlotLimit 从 3 改成 2 →
// 列表 / 表单回显 2。
//
// 判据纪律（与既有 53 条一致）：
//   - 先等可见 / 选项真的渲染再断言；回显类判据都**整页重载或重开弹窗后再读**；
//   - 隐藏字段用接口探针补证（页面表格只显示部分列，效果 / 消耗等字段的"真值"由 GET 回包给证据）；
//   - 失败信息带**实测值**（行文本 / 下拉选项 / 接口字段）；
//   - 名字都带 `RUN`：每次运行都真的走一遍「界面新建」，重跑不撞名。
// =====================================================================================

const B29_TALENT_NAME = `冒烟天赋-${RUN}`
const B29_TALENT_DESC = '批次29冒烟：天赋定义（类型通用、等级 2、效果 力量 +1）'
const B29_SKILL_NAME = `冒烟技能-${RUN}`
const B29_PROFESSION_NAME = `冒烟职业能力-${RUN}`
const B29_DEMO_RACE = '人类'
const B29_TALENT_TYPE_LABEL = '通用'
const B29_SKILL_TYPE_LABEL = '主动'
const B29_POINT_TYPE_LABEL = '职业点'
const B29_ATTR_LABEL = '力量'

/** ：按名称在某个表格里定位那一行（名称带 RUN，全局唯一）。 */
function b29Row(target, tableTestId, name) {
  return target.locator(`[data-testid="${tableTestId}"] .el-table__row`).filter({ hasText: name }).first()
}

/**
 * ：「先填后启用」字段的时序护栏——**轮询到元素真的是 enabled 再操作**。
 *
 * 为什么不直接 `waitFor({ state: 'visible' })`：`skill-form-cost-amount` 在「未选消耗点类型」时
 * disabled，选了类型后才开放填写（契约 §36.4）。可见 ≠ 可填；这里等 `isEnabled()` 为 true，
 * 超时抛出的信息带**最后实测值**，而不是让 Playwright 30s 后抛一句 "element is not enabled"。
 */
async function b29WaitEnabled(target, locator, label, timeout = 15000) {
  const deadline = Date.now() + timeout
  let last = 'unknown'
  while (Date.now() < deadline) {
    last = await locator.isEnabled().catch(() => 'unknown')
    if (last === true) {
      return
    }
    await target.waitForTimeout(100)
  }
  throw new Error(`${label}：等了 ${timeout}ms 仍不是 enabled（最后实测 isEnabled=${JSON.stringify(last)}）`)
}

// ---------- 第 54 条（§36.5）：天赋 / 技能定义 + 种族自带能力 + 职业技能装配上限 ----------
await check(
  '批次29：基础数据维护→天赋/技能新建与回显、种族自带能力保存后重开回显、职业 skillSlotLimit 改 2 列表/表单回显（§36.3 / §36.5 / D44-a）',
  async () => {
    const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const adminPage = await adminContext.newPage()
    const adminErrors = []
    adminPage.on('pageerror', (e) => adminErrors.push(e.message))
    try {
      await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      await adminPage.goto(`${BASE}/admin/base-data`, { waitUntil: 'domcontentloaded' })
      await adminPage.locator('[data-testid="base-data-title"]').waitFor({ state: 'visible', timeout: 15000 })

      // ---------- ① 天赋页：新建（类型「通用」/ 等级 2 / 效果「力量 +1」）----------
      // 接口契约 §68.9：天赋已从「基础数据维护」页提级为独立路由 `/talents`
      await openTalentPage(adminPage)
      await adminPage.locator('[data-testid="talent-create-button"]').click()
      const talentDialog = adminPage.locator('.el-dialog').filter({ hasText: '新建天赋' }).first()
      await talentDialog.waitFor({ state: 'visible', timeout: 15000 })
      await talentDialog.locator('[data-testid="talent-form-name"]').fill(B29_TALENT_NAME)
      await talentDialog.locator('[data-testid="talent-form-desc"]').fill(B29_TALENT_DESC)

      // 类型下拉文案必须**显示该类型等级上限**（§36.5）：GENERAL 的 num_value = 5
      const talentTypeSelect = talentDialog.locator('[data-testid="talent-form-type"]')
      const talentTypeOptions = await b27ReadSelectOptions(adminPage, talentTypeSelect, (texts) =>
        texts.some((t) => t.includes(B29_TALENT_TYPE_LABEL))
      )
      must(
        talentTypeOptions.some((t) => t.includes(B29_TALENT_TYPE_LABEL) && t.includes('等级上限 5')),
        `天赋类型下拉应显示等级上限（TALENT_TYPE/GENERAL 的 num_value = 5）：实际 ${JSON.stringify(talentTypeOptions)}`
      )
      await pickSelectByText(adminPage, talentTypeSelect, B29_TALENT_TYPE_LABEL)
      must(
        (await talentTypeSelect.innerText()).includes(B29_TALENT_TYPE_LABEL),
        `天赋类型应选中「${B29_TALENT_TYPE_LABEL}」：实际「${(await talentTypeSelect.innerText()).trim()}」`
      )
      const talentLevelHint = (await talentDialog.locator('[data-testid="talent-form-level-hint"]').innerText()).trim()
      must(
        talentLevelHint.includes('5'),
        `等级上限提示应取类型字典项 num_value（5）：实际「${talentLevelHint}」`
      )
      await typeInto(talentDialog.locator('[data-testid="talent-form-level"] input'), '2')

      // 效果行编辑器：加一行「力量 +1」
      await talentDialog.locator('[data-testid="talent-effect-add"]').click()
      await pickSelectByText(adminPage, talentDialog.locator('[data-testid="talent-effect-attr"]').first(), B29_ATTR_LABEL)
      await typeInto(talentDialog.locator('[data-testid="talent-effect-value"] input').first(), '1')
      await talentDialog.locator('[data-testid="talent-submit"]').click()
      await talentDialog.waitFor({ state: 'hidden', timeout: 15000 })
      await waitForRowText(adminPage, B29_TALENT_NAME)

      const talentRow = b29Row(adminPage, 'talent-table', B29_TALENT_NAME)
      const talentTypeCell = ((await talentRow.locator('[data-testid="talent-row-type"]').innerText()) ?? '').trim()
      const talentLevelCell = ((await talentRow.locator('[data-testid="talent-row-level"]').innerText()) ?? '').trim()
      const talentStatusCell = await b27WaitRowCellText(
        adminPage,
        talentRow.locator('[data-testid="talent-row-status"]'),
        '启用'
      )
      const talentEffectCell = ((await talentRow.locator('[data-testid="talent-row-effect"]').innerText()) ?? '').trim()
      must(talentTypeCell === B29_TALENT_TYPE_LABEL, `天赋列表类型列应显示字典中文「通用」：实际「${talentTypeCell}」`)
      must(talentLevelCell === '2', `天赋列表等级列应显示 2：实际「${talentLevelCell}」`)
      must(talentStatusCell === '启用', `新建天赋应立刻是「启用」：实际「${talentStatusCell}」`)
      must(
        talentEffectCell.includes(B29_ATTR_LABEL) && talentEffectCell.includes('+1'),
        `天赋列表效果列应回显「力量 +1」：实际「${talentEffectCell}」`
      )

      // 接口层第二证据：GET /api/talents 里 type / level / effects 都是真值（不是前端自己编的展示）
      const talentListProbe = await apiProbe(adminPage, '/api/talents', 'GET')
      const talentProbe = (talentListProbe.body?.data ?? []).find((t) => t.talentName === B29_TALENT_NAME)
      must(
        !!talentProbe?.talentId,
        `GET /api/talents 应含新建天赋「${B29_TALENT_NAME}」：实际 ${JSON.stringify(
          (talentListProbe.body?.data ?? []).map((t) => t.talentName)
        )}`
      )
      must(
        talentProbe.talentType === 'GENERAL' && talentProbe.talentLevel === 2,
        `天赋落库应是 type=GENERAL / level=2：实际 ${JSON.stringify({
          talentType: talentProbe.talentType,
          talentLevel: talentProbe.talentLevel
        })}`
      )
      must(
        (talentProbe.effects ?? []).some((e) => e.attrCode === 'STRENGTH' && e.numValue === 1),
        `天赋效果应落库一条 STRENGTH +1（T_ATTR_VALUE，owner_type = TALENT）：实际 ${JSON.stringify(
          talentProbe.effects
        )}`
      )

      // ---------- ② 技能页：新建（类型「主动」/ 等级 1 / 消耗「职业点」2）----------
      // 接口契约 §68.9：技能已提级为独立路由 `/skills`
      await openSkillPage(adminPage)
      await adminPage.locator('[data-testid="skill-create-button"]').click()
      const skillDialog = adminPage.locator('.el-dialog').filter({ hasText: '新建技能' }).first()
      await skillDialog.waitFor({ state: 'visible', timeout: 15000 })
      await skillDialog.locator('[data-testid="skill-form-name"]').fill(B29_SKILL_NAME)

      const skillTypeSelect = skillDialog.locator('[data-testid="skill-form-type"]')
      const skillTypeOptions = await b27ReadSelectOptions(adminPage, skillTypeSelect, (texts) =>
        texts.some((t) => t.includes(B29_SKILL_TYPE_LABEL))
      )
      must(
        skillTypeOptions.some((t) => t.includes(B29_SKILL_TYPE_LABEL) && t.includes('等级上限 5')),
        `技能类型下拉应显示等级上限（SKILL_TYPE/ACTIVE 的 num_value = 5）：实际 ${JSON.stringify(skillTypeOptions)}`
      )
      await pickSelectByText(adminPage, skillTypeSelect, B29_SKILL_TYPE_LABEL)
      await typeInto(skillDialog.locator('[data-testid="skill-form-level"] input'), '1')
      // 消耗两个字段有先后依赖（契约 §36.4）：**先选消耗点类型，再填数量**——数量输入在类型为空时 disabled。
      await pickSelectByText(adminPage, skillDialog.locator('[data-testid="skill-form-cost-type"]'), B29_POINT_TYPE_LABEL)
      const costAmountInput = skillDialog.locator('[data-testid="skill-form-cost-amount"] input')
      await costAmountInput.waitFor({ state: 'visible', timeout: 15000 })
      await b29WaitEnabled(adminPage, costAmountInput, '消耗数量输入（选了「职业点」后应变为可填，契约 §36.4）')
      await typeInto(costAmountInput, '2')
      await skillDialog.locator('[data-testid="skill-submit"]').click()
      await skillDialog.waitFor({ state: 'hidden', timeout: 15000 })
      await waitForRowText(adminPage, B29_SKILL_NAME)

      const skillRow = b29Row(adminPage, 'skill-table', B29_SKILL_NAME)
      const skillTypeCell = ((await skillRow.locator('[data-testid="skill-row-type"]').innerText()) ?? '').trim()
      const skillLevelCell = ((await skillRow.locator('[data-testid="skill-row-level"]').innerText()) ?? '').trim()
      const skillCostCell = ((await skillRow.locator('[data-testid="skill-row-cost"]').innerText()) ?? '').trim()
      must(skillTypeCell === B29_SKILL_TYPE_LABEL, `技能列表类型列应显示字典中文「主动」：实际「${skillTypeCell}」`)
      must(skillLevelCell === '1', `技能列表等级列应显示 1：实际「${skillLevelCell}」`)
      must(
        skillCostCell.includes(B29_POINT_TYPE_LABEL) && skillCostCell.includes('2'),
        `技能列表消耗列应回显「职业点 2」（字典 POINT_TYPE）：实际「${skillCostCell}」`
      )

      const skillListProbe = await apiProbe(adminPage, '/api/skills', 'GET')
      const skillProbe = (skillListProbe.body?.data ?? []).find((s) => s.skillName === B29_SKILL_NAME)
      must(
        !!skillProbe?.skillId,
        `GET /api/skills 应含新建技能「${B29_SKILL_NAME}」：实际 ${JSON.stringify(
          (skillListProbe.body?.data ?? []).map((s) => s.skillName)
        )}`
      )
      must(
        skillProbe.skillType === 'ACTIVE' &&
          skillProbe.skillLevel === 1 &&
          skillProbe.costPointType === 'PROFESSION' &&
          skillProbe.costAmount === 2,
        `技能落库应是 type=ACTIVE / level=1 / cost=PROFESSION×2：实际 ${JSON.stringify({
          skillType: skillProbe.skillType,
          skillLevel: skillProbe.skillLevel,
          costPointType: skillProbe.costPointType,
          costAmount: skillProbe.costAmount
        })}`
      )

      // ---------- ③ 种族页签：给演示种族挂「该天赋 + 该技能」，保存后重开弹窗回显 ----------
      const racesProbe = await apiProbe(adminPage, '/api/races', 'GET')
      const demoRace = (racesProbe.body?.data ?? []).find((r) => r.raceName === B29_DEMO_RACE)
      must(
        !!demoRace?.raceId,
        `演示种族「${B29_DEMO_RACE}」应存在（批次 20 DemoDataSeeder）：实际 ${JSON.stringify(
          (racesProbe.body?.data ?? []).map((r) => r.raceName)
        )}`
      )

      // 种族 / 职业仍在「基础数据维护」页（接口契约 §68.9：只把天赋 / 技能两个页签提级出去），
      // 所以这里必须先回到该页，再点「种族」页签。
      await adminPage.goto(`${BASE}/admin/base-data`, { waitUntil: 'domcontentloaded' })
      await adminPage.locator('[data-testid="base-data-title"]').waitFor({ state: 'visible', timeout: 15000 })
      await adminPage.locator('[data-testid="base-data-tab-race"]').click()
      await waitForRowText(adminPage, B29_DEMO_RACE)
      const demoRaceRow = adminPage
        .locator('[data-testid="race-table"] .el-table__row')
        .filter({ hasText: B29_DEMO_RACE })
        .first()
      await demoRaceRow.locator('[data-testid="race-abilities-button"]').click()
      const raceAbilitiesDialog = adminPage.locator('.el-dialog').filter({ hasText: '种族自带能力' }).first()
      await raceAbilitiesDialog.waitFor({ state: 'visible', timeout: 15000 })
      await raceAbilitiesDialog
        .locator('[data-testid="race-abilities-dialog"]')
        .waitFor({ state: 'visible', timeout: 15000 })
      // 等弹窗把「启用天赋」选项拉回来（否则多选框可能还没渲染出目标项）
      await b27ReadSelectOptions(
        adminPage,
        raceAbilitiesDialog.locator('[data-testid="race-abilities-talent-select"]'),
        (texts) => texts.some((t) => t.includes(B29_TALENT_NAME))
      )
      await pickSelectByText(
        adminPage,
        raceAbilitiesDialog.locator('[data-testid="race-abilities-talent-select"]'),
        B29_TALENT_NAME
      )
      await pickSelectByText(
        adminPage,
        raceAbilitiesDialog.locator('[data-testid="race-abilities-skill-select"]'),
        B29_SKILL_NAME
      )
      await raceAbilitiesDialog.locator('[data-testid="race-abilities-submit"]').click()
      await raceAbilitiesDialog.waitFor({ state: 'hidden', timeout: 15000 })

      // 接口证据：「整体替换」写入后 GET 能读到两条清单项（§36.3）
      const raceAbilitiesProbe = await apiProbe(adminPage, `/api/races/${demoRace.raceId}/abilities`, 'GET')
      const savedTalentIds = (raceAbilitiesProbe.body?.data?.talents ?? []).map((t) => t.talentId)
      const savedSkillIds = (raceAbilitiesProbe.body?.data?.skills ?? []).map((s) => s.skillId)
      must(
        savedTalentIds.includes(talentProbe.talentId),
        `保存后 GET /api/races/{raceId}/abilities 的 talents 应含该天赋：期望 ${talentProbe.talentId}，实际 ${JSON.stringify(
          savedTalentIds
        )}`
      )
      must(
        savedSkillIds.includes(skillProbe.skillId),
        `保存后 GET /api/races/{raceId}/abilities 的 skills 应含该技能：期望 ${skillProbe.skillId}，实际 ${JSON.stringify(
          savedSkillIds
        )}`
      )

      // 重开弹窗：回显走 GET（不是拿保存前的 DOM 当证据）
      await demoRaceRow.locator('[data-testid="race-abilities-button"]').click()
      await raceAbilitiesDialog.waitFor({ state: 'visible', timeout: 15000 })
      await raceAbilitiesDialog
        .locator('[data-testid="race-abilities-dialog"]')
        .waitFor({ state: 'visible', timeout: 15000 })
      // 先等回显出现（不等就立刻读会把"GET 还没回来"读成空）；等不到也让下面的 must 带实测值报红
      await adminPage
        .waitForFunction(
          ([selector, talentName, skillName]) => {
            const root = document.querySelector(selector)
            if (!root) {
              return false
            }
            const text = root.textContent ?? ''
            return text.includes(talentName) && text.includes(skillName)
          },
          ['[data-testid="race-abilities-dialog"]', B29_TALENT_NAME, B29_SKILL_NAME],
          { timeout: 15000 }
        )
        .catch(() => {})
      const echoedTalentText = (
        await raceAbilitiesDialog.locator('[data-testid="race-abilities-talent-select"]').innerText()
      ).trim()
      const echoedSkillText = (
        await raceAbilitiesDialog.locator('[data-testid="race-abilities-skill-select"]').innerText()
      ).trim()
      must(
        echoedTalentText.includes(B29_TALENT_NAME),
        `重开弹窗应回显已挂天赋「${B29_TALENT_NAME}」（回显 GET /abilities）：实际「${echoedTalentText}」`
      )
      must(
        echoedSkillText.includes(B29_SKILL_NAME),
        `重开弹窗应回显已挂技能「${B29_SKILL_NAME}」（回显 GET /abilities）：实际「${echoedSkillText}」`
      )
      await raceAbilitiesDialog.locator('[data-testid="race-abilities-cancel"]').click()
      await raceAbilitiesDialog.waitFor({ state: 'hidden', timeout: 15000 })

      // ---------- ④ 职业页签：新建（默认技能上限 3）→ 改成 2 → 列表 / 表单回显 2 ----------
      await adminPage.locator('[data-testid="base-data-tab-profession"]').click()
      await adminPage.locator('[data-testid="profession-table"]').waitFor({ state: 'visible', timeout: 15000 })
      await adminPage.locator('[data-testid="profession-create-button"]').click()
      const professionDialog = adminPage.locator('.el-dialog').filter({ hasText: '新建职业' }).first()
      await professionDialog.waitFor({ state: 'visible', timeout: 15000 })
      await professionDialog.locator('[data-testid="profession-form-name"]').fill(B29_PROFESSION_NAME)
      const defaultSlotLimit = await professionDialog
        .locator('[data-testid="profession-slot-limit"] input')
        .inputValue()
      must(
        defaultSlotLimit === '3',
        `新建职业的技能上限默认应是 3（契约 §36.3「缺省 = 3」）：实际「${defaultSlotLimit}」`
      )
      await professionDialog.locator('[data-testid="profession-submit"]').click()
      await professionDialog.waitFor({ state: 'hidden', timeout: 15000 })
      await waitForRowText(adminPage, B29_PROFESSION_NAME)

      let b29ProfessionRow = b29Row(adminPage, 'profession-table', B29_PROFESSION_NAME)
      const initialSlotCell = await b27WaitRowCellText(
        adminPage,
        b29ProfessionRow.locator('[data-testid="profession-row-slot-limit"]'),
        '3'
      )
      must(initialSlotCell === '3', `新建职业的列表技能上限应为 3：实际「${initialSlotCell}」`)

      await b29ProfessionRow.locator('[data-testid="profession-edit"]').click()
      const editProfessionDialog = adminPage.locator('.el-dialog').filter({ hasText: '编辑职业' }).first()
      await editProfessionDialog.waitFor({ state: 'visible', timeout: 15000 })
      const slotLimitInput = editProfessionDialog.locator('[data-testid="profession-slot-limit"] input')
      const editSlotBefore = await slotLimitInput.inputValue()
      must(editSlotBefore === '3', `编辑弹窗应回显技能上限 3：实际「${editSlotBefore}」`)
      await typeInto(slotLimitInput, '2')
      await editProfessionDialog.locator('[data-testid="profession-submit"]').click()
      await editProfessionDialog.waitFor({ state: 'hidden', timeout: 15000 })

      b29ProfessionRow = b29Row(adminPage, 'profession-table', B29_PROFESSION_NAME)
      const updatedSlotCell = await b27WaitRowCellText(
        adminPage,
        b29ProfessionRow.locator('[data-testid="profession-row-slot-limit"]'),
        '2'
      )
      must(updatedSlotCell === '2', `保存后职业列表的技能上限应回显 2：实际「${updatedSlotCell}」`)

      await b29ProfessionRow.locator('[data-testid="profession-edit"]').click()
      const reopenProfessionDialog = adminPage.locator('.el-dialog').filter({ hasText: '编辑职业' }).first()
      await reopenProfessionDialog.waitFor({ state: 'visible', timeout: 15000 })
      const editSlotAfter = await reopenProfessionDialog
        .locator('[data-testid="profession-slot-limit"] input')
        .inputValue()
      must(editSlotAfter === '2', `重开编辑弹窗应回显技能上限 2（GET /api/professions）：实际「${editSlotAfter}」`)
      await reopenProfessionDialog.getByRole('button', { name: '取消' }).click()
      await reopenProfessionDialog.waitFor({ state: 'hidden', timeout: 15000 })

      // 职业侧「自带能力」入口也接上（本批冒烟只对种族验完整保存链路；这里验能打开且 GET 不报错）
      await b29ProfessionRow.locator('[data-testid="profession-abilities-button"]').click()
      const professionAbilitiesDialog = adminPage.locator('.el-dialog').filter({ hasText: '职业自带能力' }).first()
      await professionAbilitiesDialog.waitFor({ state: 'visible', timeout: 15000 })
      await professionAbilitiesDialog
        .locator('[data-testid="profession-abilities-dialog"]')
        .waitFor({ state: 'visible', timeout: 15000 })
      await adminPage
        .waitForFunction(
          (selector) => {
            const root = document.querySelector(selector)
            return !!root && !root.querySelector('.el-loading-mask')
          },
          '[data-testid="profession-abilities-dialog"]',
          { timeout: 15000 }
        )
        .catch(() => {})
      must(
        !(await professionAbilitiesDialog
          .locator('[data-testid="profession-abilities-error"]')
          .isVisible()
          .catch(() => false)),
        '职业「自带能力」弹窗加载失败（GET /api/professions/{id}/abilities 应成功，§36.3）'
      )
      await professionAbilitiesDialog.locator('[data-testid="profession-abilities-cancel"]').click()
      await professionAbilitiesDialog.waitFor({ state: 'hidden', timeout: 15000 })

      await adminPage.screenshot({ path: path.join(OUT, '54-base-data-talent-skill.png') })
      must(
        adminErrors.length === 0,
        `「基础数据维护 → 天赋 / 技能 / 自带能力」这条链路不该有未捕获异常：${adminErrors.join(' | ')}`
      )
    } finally {
      await adminContext.close()
    }
  }
)

// =====================================================================================
// **默认技能图标**。
//
// 验的是「图标真的画出来了」而不是「接口返回了字段」——接口形状（`iconUrl` 生效值永不为 null、
// `iconIsDefault`）由后端测试钉死；这里只补真浏览器才能证明的三件事：
//   ① 新建技能弹窗里的图标控件**恒在**，且预览 `src` 指向默认技能图标（= 「不传也能有图」）；
//   ② 不传图标保存后，列表该行的图标 `src` 与弹窗预览**一致**（读侧解析出的生效值）+ 挂「默认」角标；
//   ③ 弹窗预览与列表图标**真的能加载**（`<img src>` 走的真实同源路径，不是只看字符串）。
//
// ⚠️ 与既有封面判据同一取向：**不点「上传图片」**（那要走文件选择器，本批不做裁剪 / 缩放，
//    契约 §5），只验「默认图标兜底 + 列表展示生效值」这条本批真正新增的链路。
// =====================================================================================

const B67_SKILL_NAME = `冒烟技能图标-${RUN}`
const B67_SKILL_TYPE_LABEL = '主动'
const B67_DEFAULT_ICON = '/api/assets/defaults/skill-icon.png'

await check('批次67：基础数据维护→技能新建时图标控件预览 = 默认技能图标 → 保存后列表该行图标与该预览一致（契约 §2）', async () => {
  const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const adminPage = await adminContext.newPage()
  const adminErrors = []
  adminPage.on('pageerror', (e) => adminErrors.push(e.message))
  try {
    await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
    // 接口契约 §68.9：技能已提级为独立路由 `/skills`
    await openSkillPage(adminPage)
    await adminPage.locator('[data-testid="skill-create-button"]').click()
    const skillDialog = adminPage.locator('.el-dialog').filter({ hasText: '新建技能' }).first()
    await skillDialog.waitFor({ state: 'visible', timeout: 15000 })

    // ---------- ① 图标控件恒在，且**没传图时预览就是默认技能图标** ----------
    // 这一条是契约 §2 第 5 条「必须上传图标或使用默认图标由前端控件保证」的唯一可见证据：
    // 表单里恒有一个 1:1 的图标控件，`customValue` 为空 → 预览 `defaultUrl`。
    const iconPreview = skillDialog.locator('[data-testid="image-upload-preview"]')
    await iconPreview.waitFor({ state: 'visible', timeout: 15000 })
    const previewSrc = await iconPreview.getAttribute('src')
    must(
      previewSrc === B67_DEFAULT_ICON,
      `新建技能弹窗里图标控件没传图时预览应指向默认技能图标（${B67_DEFAULT_ICON}）：实际 ${JSON.stringify(previewSrc)}`
    )
    must(
      (await iconPreview.getAttribute('data-is-default')) === '1',
      '没传图时图标控件应标记为「默认图」（`data-is-default="1"`）——否则用户分不清"我传了"与"用的默认图"'
    )
    // 「1:1」是技能图标的规格（512×512 透明底，契约 §1）：控件必须按 portrait 渲染
    const thumbRatio = await iconPreview.evaluate((el) => {
      const box = el.parentElement?.getBoundingClientRect()
      return box ? box.width / box.height : null
    })
    must(
      thumbRatio !== null && Math.abs(thumbRatio - 1) < 0.05,
      `技能图标是 1:1（512×512），控件缩略区应接近正方形：实际宽高比 ${JSON.stringify(thumbRatio)}`
    )
    // 预览图**真的能加载**（只看 src 字符串不算「画出来了」）
    const previewLoads = await adminPage.evaluate(
      (url) =>
        new Promise((resolve) => {
          const image = new Image()
          image.onload = () => resolve({ ok: true, w: image.naturalWidth, h: image.naturalHeight })
          image.onerror = () => resolve({ ok: false })
          image.src = url
          setTimeout(() => resolve({ ok: false, timeout: true }), 8000)
        }),
      previewSrc
    )
    must(
      previewLoads.ok && previewLoads.w > 0 && previewLoads.w === previewLoads.h,
      `默认技能图标应能加载且是正方形（512×512）：实际 ${JSON.stringify(previewLoads)}`
    )

    // ---------- ② 不传图标直接保存 → 后端按「用默认图标」落库，列表显示生效值 ----------
    await skillDialog.locator('[data-testid="skill-form-name"]').fill(B67_SKILL_NAME)
    await pickSelectByText(
      adminPage,
      skillDialog.locator('[data-testid="skill-form-type"]'),
      B67_SKILL_TYPE_LABEL
    )
    await skillDialog.locator('[data-testid="skill-form-level"] input').waitFor({ state: 'visible', timeout: 15000 })
    await typeInto(skillDialog.locator('[data-testid="skill-form-level"] input'), '1')
    await skillDialog.locator('[data-testid="skill-submit"]').click()
    await skillDialog.waitFor({ state: 'hidden', timeout: 15000 })
    await waitForRowText(adminPage, B67_SKILL_NAME)

    const iconRow = b29Row(adminPage, 'skill-table', B67_SKILL_NAME)
    const rowIcon = iconRow.locator('[data-testid="skill-icon-cell"]')
    await rowIcon.waitFor({ state: 'visible', timeout: 15000 })
    const rowIconSrc = await rowIcon.getAttribute('src')
    must(
      rowIconSrc === previewSrc,
      `列表该行图标应与弹窗预览一致（都是默认技能图标 ${B67_DEFAULT_ICON}）：` +
        `预热预览 ${JSON.stringify(previewSrc)} / 列表实际 ${JSON.stringify(rowIconSrc)}`
    )
    // 没传过图标的行必须挂「默认」角标（不然用户看不出这是兜底图还是自己传的）
    must(
      await iconRow.locator('[data-testid="skill-icon-default-badge"]').isVisible().catch(() => false),
      '没传过图标的技能，列表行应显示「默认」角标（`skill-icon-default-badge`）'
    )
    // 列表图标真的能加载
    const rowLoads = await adminPage.evaluate(
      (url) =>
        new Promise((resolve) => {
          const image = new Image()
          image.onload = () => resolve({ ok: true, w: image.naturalWidth, h: image.naturalHeight })
          image.onerror = () => resolve({ ok: false })
          image.src = url
          setTimeout(() => resolve({ ok: false, timeout: true }), 8000)
        }),
      rowIconSrc
    )
    must(rowLoads.ok && rowLoads.w > 0, `列表图标加载失败（src=${rowIconSrc}）：${JSON.stringify(rowLoads)}`)

    // ---------- ③ 接口第二证据：iconUrl 是生效值、iconIsDefault = true ----------
    const iconListProbe = await apiProbe(adminPage, '/api/skills', 'GET')
    const iconProbe = (iconListProbe.body?.data ?? []).find((s) => s.skillName === B67_SKILL_NAME)
    must(
      !!iconProbe?.skillId,
      `GET /api/skills 应含新建技能「${B67_SKILL_NAME}」：实际 ${JSON.stringify(
        (iconListProbe.body?.data ?? []).map((s) => s.skillName)
      )}`
    )
    must(
      iconProbe.iconUrl === B67_DEFAULT_ICON && iconProbe.iconIsDefault === true,
      `不传图标时 iconUrl 应是生效值（默认技能图标）且 iconIsDefault = true（契约 §2 第 2 / 3 条）：` +
        `实际 ${JSON.stringify({ iconUrl: iconProbe.iconUrl, iconIsDefault: iconProbe.iconIsDefault })}`
    )

    // ---------- ④ 编辑回显：默认图不能把默认地址固化进表单 ----------
    // 这是教训（`customCoverOf`）：回填若直接用生效值，用户"点开编辑再保存"就把默认图
    // 固化成自定义值，以后换默认图历史数据不跟着变。这里断言：重新打开编辑弹窗，预览仍是默认图
    // 且标记为 default（不是被当成自定义值）。
    await iconRow.locator('[data-testid="skill-edit"]').click()
    const editDialog = adminPage.locator('.el-dialog').filter({ hasText: '编辑技能' }).first()
    await editDialog.waitFor({ state: 'visible', timeout: 15000 })
    const editPreview = editDialog.locator('[data-testid="image-upload-preview"]')
    await editPreview.waitFor({ state: 'visible', timeout: 15000 })
    must(
      (await editPreview.getAttribute('src')) === B67_DEFAULT_ICON,
      `编辑回显时预览仍应是默认技能图标：实际 ${JSON.stringify(await editPreview.getAttribute('src'))}`
    )
    must(
      (await editPreview.getAttribute('data-is-default')) === '1',
      '编辑回显时默认图不能被固化成"自定义值"（`data-is-default` 应为 "1"，契约 §2 第 1 条）'
    )
    await editDialog.locator('[data-testid="skill-form-name"]').waitFor({ state: 'visible', timeout: 15000 })
    // 用弹窗里的「取消」关掉（不按 Escape：焦点在输入框里，Esc 由谁先吃掉没有保证）
    await editDialog.getByRole('button', { name: '取消' }).click()
    await editDialog.waitFor({ state: 'hidden', timeout: 15000 })

    await adminPage.screenshot({ path: path.join(OUT, '101-b67-skill-icon.png') })
    must(
      adminErrors.length === 0,
      `「基础数据维护 → 技能图标」这条链路不该有未捕获异常：${adminErrors.join(' | ')}`
    )
  } finally {
    await adminContext.close()
  }
})

// =====================================================================================
// 默认素材通用规则 §25：**默认天赋图标 / 默认物品图标**（R1 / R3 / R4 / R5）。
//
// 验的是「图标真的画出来了、物品图标真的按类型挑对了」，而不是「接口返回了字段」——
// 接口形状（`iconUrl` 生效值是默认图、`iconIsDefault`、按类型选图）由后端测试钉死；
// 这里只补真浏览器才能证明的四件事：
//   ① 新建弹窗的图标控件**恒在**，没传图时预览指向对应的默认图（=「不传也能有图」）；
//   ② 保存后列表该行图标 `src` 与弹窗预览**一致**（读侧解析出的生效值）+ 挂「默认」角标；
//   ③ 默认图**真的能加载**（同源真实路径，不是只看字符串）；
//   ④ 物品图标**随类型换图**；用户已选的自定义图切类型时**不被清掉**（只有空串才跟随类型）。
//
// ⚠️ 与技能图标判据同一取向：**不点「上传图片」**（那要走文件选择器；§25 R6 也不做裁剪 / 缩放）。
//    自定义图「切类型不清图」用接口建一条带自定义 `iconUrl` 的物品来验——R6「图片不处理、不清理、
//    不鉴权」意味着 `iconUrl` 就是一段自由地址，不需要真的上传一张文件。
// =====================================================================================

const TALENT_ICON_NAME = `冒烟天赋图标-${RUN}`
const TALENT_ICON_TYPE_LABEL = '通用'
const TALENT_ICON_DEFAULT = '/api/assets/defaults/talent-icon.png'
const ITEM_ICON_NAME = `冒烟物品图标-${RUN}`
const ITEM_ICON_CUSTOM_NAME = `冒烟物品自定义图标-${RUN}`
const ITEM_ICON_CUSTOM_URL = '/api/assets/uploads/0123456789abcdef0123456789abcdef'
const ITEM_ICON_GENERIC = '/api/assets/defaults/item-icon.png'
const ITEM_ICON_WEAPON = '/api/assets/defaults/item-weapon-icon.png'
const ITEM_ICON_ARMOR = '/api/assets/defaults/item-armor-icon.png'

/** 轮询到 `<img>` 的 `src` 变成期望值：DOM 渲染与 props 更新之间的空窗不当作证据。 */
async function waitImgSrc(target, locator, expected, label, timeout = 15000) {
  const deadline = Date.now() + timeout
  let last = 'unknown'
  while (Date.now() < deadline) {
    last = await locator.getAttribute('src').catch(() => 'unknown')
    if (last === expected) {
      return last
    }
    await target.waitForTimeout(120)
  }
  throw new Error(
    `${label}：等了 ${timeout}ms src 仍未变成 ${JSON.stringify(expected)}（最后实测 ${JSON.stringify(last)}）`
  )
}

/** 用页面自己的 `Image()` 真加载一次 URL（证明图能画出来，不是只有个字符串）。 */
async function imageLoadsOn(pageRef, url) {
  return pageRef.evaluate(
    (u) =>
      new Promise((resolve) => {
        const image = new Image()
        image.onload = () => resolve({ ok: true, w: image.naturalWidth, h: image.naturalHeight })
        image.onerror = () => resolve({ ok: false })
        image.src = u
        setTimeout(() => resolve({ ok: false, timeout: true }), 8000)
      }),
    url
  )
}

// ---------- 天赋图标（102）----------
await check('默认素材 §25：基础数据维护→天赋新建时图标控件预览 = 默认天赋图标 → 保存后列表该行图标一致 + 编辑回显仍是默认', async () => {
  const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const adminPage = await adminContext.newPage()
  const adminErrors = []
  adminPage.on('pageerror', (e) => adminErrors.push(e.message))
  try {
    await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
    // 接口契约 §68.9：天赋已提级为独立路由 `/talents`
    await openTalentPage(adminPage)
    await adminPage.locator('[data-testid="talent-create-button"]').click()
    const talentDialog = adminPage.locator('.el-dialog').filter({ hasText: '新建天赋' }).first()
    await talentDialog.waitFor({ state: 'visible', timeout: 15000 })

    // ---------- ① 图标控件恒在，且没传图时预览就是默认天赋图标 ----------
    // §25 R5「上传或默认二选一」的唯一可见证据：表单里恒有一个 1:1 图标控件，
    // `customValue` 为空 → 预览 `defaultUrl`。
    const iconPreview = talentDialog.locator('[data-testid="image-upload-preview"]')
    await iconPreview.waitFor({ state: 'visible', timeout: 15000 })
    const previewSrc = await iconPreview.getAttribute('src')
    must(
      previewSrc === TALENT_ICON_DEFAULT,
      `新建天赋弹窗里图标控件没传图时预览应指向默认天赋图标（${TALENT_ICON_DEFAULT}）：实际 ${JSON.stringify(previewSrc)}`
    )
    must(
      (await iconPreview.getAttribute('data-is-default')) === '1',
      '没传图时图标控件应标记为「默认图」（`data-is-default="1"`）——否则用户分不清"我传了"与"用的默认图"'
    )
    // 天赋图标是 1:1（512×512 透明底，§25 R2）：控件必须按 portrait 渲染
    const previewRatio = await iconPreview.evaluate((el) => {
      const box = el.parentElement?.getBoundingClientRect()
      return box ? box.width / box.height : null
    })
    must(
      previewRatio !== null && Math.abs(previewRatio - 1) < 0.05,
      `天赋图标是 1:1（512×512），控件缩略区应接近正方形：实际宽高比 ${JSON.stringify(previewRatio)}`
    )
    // 预览图**真的能加载**（只看 src 字符串不算「画出来了」）
    const previewLoads = await imageLoadsOn(adminPage, previewSrc)
    must(
      previewLoads.ok && previewLoads.w > 0 && previewLoads.w === previewLoads.h,
      `默认天赋图标应能加载且是正方形（512×512）：实际 ${JSON.stringify(previewLoads)}`
    )

    // ---------- ② 不传图标直接保存 → 列表显示生效值 + 「默认」角标 ----------
    await talentDialog.locator('[data-testid="talent-form-name"]').fill(TALENT_ICON_NAME)
    await pickSelectByText(
      adminPage,
      talentDialog.locator('[data-testid="talent-form-type"]'),
      TALENT_ICON_TYPE_LABEL
    )
    await talentDialog.locator('[data-testid="talent-submit"]').click()
    await talentDialog.waitFor({ state: 'hidden', timeout: 15000 })
    await waitForRowText(adminPage, TALENT_ICON_NAME)

    const iconRow = b29Row(adminPage, 'talent-table', TALENT_ICON_NAME)
    const rowIcon = iconRow.locator('[data-testid="talent-icon-cell"]')
    await rowIcon.waitFor({ state: 'visible', timeout: 15000 })
    const rowIconSrc = await waitImgSrc(adminPage, rowIcon, previewSrc, '天赋列表该行图标')
    must(
      rowIconSrc === previewSrc,
      `列表该行图标应与弹窗预览一致（都是默认天赋图标 ${TALENT_ICON_DEFAULT}）：` +
        `弹窗预览 ${JSON.stringify(previewSrc)} / 列表实际 ${JSON.stringify(rowIconSrc)}`
    )
    // 没传过图标的行必须挂「默认」角标（不然用户看不出这是兜底图还是自己传的）
    must(
      await iconRow.locator('[data-testid="talent-icon-default-badge"]').isVisible().catch(() => false),
      '没传过图标的天赋，列表行应显示「默认」角标（`talent-icon-default-badge`）'
    )
    const rowLoads = await imageLoadsOn(adminPage, rowIconSrc)
    must(rowLoads.ok && rowLoads.w > 0, `列表图标加载失败（src=${rowIconSrc}）：${JSON.stringify(rowLoads)}`)

    // ---------- ③ 接口第二证据：iconUrl 是生效值、iconIsDefault = true ----------
    const iconListProbe = await apiProbe(adminPage, '/api/talents', 'GET')
    const iconProbe = (iconListProbe.body?.data ?? []).find((t) => t.talentName === TALENT_ICON_NAME)
    must(
      !!iconProbe?.talentId,
      `GET /api/talents 应含新建天赋「${TALENT_ICON_NAME}」：实际 ${JSON.stringify(
        (iconListProbe.body?.data ?? []).map((t) => t.talentName)
      )}`
    )
    must(
      iconProbe.iconUrl === TALENT_ICON_DEFAULT && iconProbe.iconIsDefault === true,
      `不传图标时 iconUrl 应是生效值（默认天赋图标）且 iconIsDefault = true（§25 R3 / R4）：` +
        `实际 ${JSON.stringify({ iconUrl: iconProbe.iconUrl, iconIsDefault: iconProbe.iconIsDefault })}`
    )

    // ---------- ④ 编辑回显：默认图不能被固化进表单 ----------
    // 回填若直接用生效值，用户"点开编辑再保存"就把默认图固化成自定义值，以后换默认图历史数据不跟着变。
    await iconRow.locator('[data-testid="talent-edit"]').click()
    const editDialog = adminPage.locator('.el-dialog').filter({ hasText: '编辑天赋' }).first()
    await editDialog.waitFor({ state: 'visible', timeout: 15000 })
    const editPreview = editDialog.locator('[data-testid="image-upload-preview"]')
    await editPreview.waitFor({ state: 'visible', timeout: 15000 })
    await waitImgSrc(adminPage, editPreview, TALENT_ICON_DEFAULT, '编辑天赋弹窗的图标预览')
    must(
      (await editPreview.getAttribute('data-is-default')) === '1',
      '编辑回显时默认图不能被固化成"自定义值"（`data-is-default` 应为 "1"，§25 R3）'
    )
    await editDialog.locator('[data-testid="talent-form-name"]').waitFor({ state: 'visible', timeout: 15000 })
    // 用弹窗里的「取消」关掉（不按 Escape：焦点在输入框里，Esc 由谁先吃掉没有保证）
    await editDialog.getByRole('button', { name: '取消' }).click()
    await editDialog.waitFor({ state: 'hidden', timeout: 15000 })

    await adminPage.screenshot({ path: path.join(OUT, '102-default-talent-icon.png') })
    must(
      adminErrors.length === 0,
      `「基础数据维护 → 天赋图标」这条链路不该有未捕获异常：${adminErrors.join(' | ')}`
    )
  } finally {
    await adminContext.close()
  }
})

// ---------- 物品图标（103）----------
await check('默认素材 §25：物品定义页新建物品时默认图标随「类型」变化（武器 → 防具）→ 保存后列表该行图标 = 防具默认图；自定义图切类型不被清掉', async () => {
  const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const adminPage = await adminContext.newPage()
  const adminErrors = []
  adminPage.on('pageerror', (e) => adminErrors.push(e.message))
  try {
    await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
    await adminPage.goto(`${BASE}/items`, { waitUntil: 'domcontentloaded' })
    await adminPage.locator('[data-testid="item-create-button"]').waitFor({ state: 'visible', timeout: 15000 })
    await adminPage.locator('[data-testid="item-create-button"]').click()
    const dialog = adminPage.locator('.el-dialog').filter({ hasText: '新建物品' }).first()
    await dialog.waitFor({ state: 'visible', timeout: 15000 })

    await dialog.locator('[data-testid="item-name-input"]').fill(ITEM_ICON_NAME)
    const iconPreview = dialog.locator('[data-testid="image-upload-preview"]')
    await iconPreview.waitFor({ state: 'visible', timeout: 15000 })

    // ---------- ① 还没选类型：走通用兜底图（`OTHER` / 空 / 未知码值同一张） ----------
    const defaultSrc = await iconPreview.getAttribute('src')
    must(
      defaultSrc === ITEM_ICON_GENERIC,
      `没选类型时物品图标控件应显示通用兜底图（${ITEM_ICON_GENERIC}）：实际 ${JSON.stringify(defaultSrc)}`
    )
    // 1:1（512×512 透明底，§25 R2）
    const previewRatio = await iconPreview.evaluate((el) => {
      const box = el.parentElement?.getBoundingClientRect()
      return box ? box.width / box.height : null
    })
    must(
      previewRatio !== null && Math.abs(previewRatio - 1) < 0.05,
      `物品图标是 1:1（512×512），控件缩略区应接近正方形：实际宽高比 ${JSON.stringify(previewRatio)}`
    )

    // ---------- ② 选「武器」→ 预览 = 武器默认图；改「防具」→ 预览跟随变防具默认图 ----------
    await pickSelectByText(adminPage, dialog.locator('[data-testid="item-type-select"]'), '武器')
    const weaponSrc = await waitImgSrc(adminPage, iconPreview, ITEM_ICON_WEAPON, '选「武器」后物品图标控件预览')
    must(
      weaponSrc === ITEM_ICON_WEAPON,
      `类型选「武器」后预览应是武器默认图（${ITEM_ICON_WEAPON}）：实际 ${JSON.stringify(weaponSrc)}`
    )
    const weaponLoads = await imageLoadsOn(adminPage, weaponSrc)
    must(
      weaponLoads.ok && weaponLoads.w > 0 && weaponLoads.w === weaponLoads.h,
      `武器默认图标应能加载且是正方形（512×512）：实际 ${JSON.stringify(weaponLoads)}`
    )

    await pickSelectByText(adminPage, dialog.locator('[data-testid="item-type-select"]'), '防具')
    const armorSrc = await waitImgSrc(adminPage, iconPreview, ITEM_ICON_ARMOR, '改成「防具」后物品图标控件预览')
    must(
      armorSrc === ITEM_ICON_ARMOR,
      `类型改成「防具」后预览应跟随变成防具默认图（${ITEM_ICON_ARMOR}）——` +
        `默认图是按 itemType 挑的，不跟物品名走：实际 ${JSON.stringify(armorSrc)}`
    )

    // ---------- ③ 保存（防具必须选部位、体积必填）→ 列表该行图标 = 防具默认图 ----------
    await pickSelectByText(adminPage, dialog.locator('[data-testid="item-armor-part-select"]'), '头部')
    await typeInto(dialog.locator('[data-testid="item-volume-input"] input'), '0')
    await dialog.locator('[data-testid="item-submit"]').click()
    await dialog.waitFor({ state: 'hidden', timeout: 15000 })
    await waitForRowText(adminPage, ITEM_ICON_NAME)

    const itemRow = adminPage
      .locator('[data-testid="item-table"] .el-table__row')
      .filter({ hasText: ITEM_ICON_NAME })
      .first()
    const rowIcon = itemRow.locator('[data-testid="item-icon-cell"]')
    await rowIcon.waitFor({ state: 'visible', timeout: 15000 })
    const rowSrc = await waitImgSrc(adminPage, rowIcon, ITEM_ICON_ARMOR, '物品列表该行图标')
    must(
      rowSrc === ITEM_ICON_ARMOR,
      `列表该行图标应是防具默认图（${ITEM_ICON_ARMOR}，§25 R4 的生效值）：实际 ${JSON.stringify(rowSrc)}`
    )
    must(
      await itemRow.locator('[data-testid="item-icon-default-badge"]').isVisible().catch(() => false),
      '没传过图标的物品，列表行应显示「默认」角标（`item-icon-default-badge`）'
    )
    const rowLoads = await imageLoadsOn(adminPage, rowSrc)
    must(rowLoads.ok && rowLoads.w > 0, `列表图标加载失败（src=${rowSrc}）：${JSON.stringify(rowLoads)}`)

    // ---------- ④ 接口第二证据：按类型选图（不是按 id / 不是按名字） ----------
    const listProbe = await apiProbe(adminPage, '/api/items', 'GET')
    const itemProbe = (listProbe.body?.data ?? []).find((it) => it.itemName === ITEM_ICON_NAME)
    must(
      !!itemProbe?.itemId,
      `GET /api/items 应含新建物品「${ITEM_ICON_NAME}」：实际 ${JSON.stringify(
        (listProbe.body?.data ?? []).map((it) => it.itemName)
      )}`
    )
    must(
      itemProbe.itemType === 'ARMOR' &&
        itemProbe.iconUrl === ITEM_ICON_ARMOR &&
        itemProbe.iconIsDefault === true,
      `不传图标时视图应给「按 itemType 挑的生效值」+ iconIsDefault = true（§25 R3 / R4）：` +
        `实际 ${JSON.stringify({
          itemType: itemProbe.itemType,
          iconUrl: itemProbe.iconUrl,
          iconIsDefault: itemProbe.iconIsDefault
        })}`
    )

    // ---------- ⑤ 编辑回显仍是默认（不把默认图地址固化进表单） ----------
    await itemRow.locator('[data-testid="item-edit"]').click()
    const itemEditDialog = adminPage.locator('.el-dialog').filter({ hasText: '编辑物品' }).first()
    await itemEditDialog.waitFor({ state: 'visible', timeout: 15000 })
    const editPreview = itemEditDialog.locator('[data-testid="image-upload-preview"]')
    await editPreview.waitFor({ state: 'visible', timeout: 15000 })
    await waitImgSrc(adminPage, editPreview, ITEM_ICON_ARMOR, '编辑物品弹窗的图标预览')
    must(
      (await editPreview.getAttribute('data-is-default')) === '1',
      '编辑回显时默认图不能被固化成"自定义值"（`data-is-default` 应为 "1"，§25 R3）'
    )
    await itemEditDialog.getByRole('button', { name: '取消' }).click()
    await itemEditDialog.waitFor({ state: 'hidden', timeout: 15000 })

    // ---------- ⑥ 关键细节：**用户已选的自定义图，切类型不得被清掉** ----------
    // 用接口建一条带自定义 `iconUrl` 的物品（§25 R6：图片不处理、不清理、不鉴权，地址只是一段字符串），
    // 再在编辑弹窗里切类型：预览必须还是那张自定义图，不能被类型默认图顶掉。
    const customItemProbe = await apiProbe(adminPage, '/api/items', 'POST', {
      itemName: ITEM_ICON_CUSTOM_NAME,
      itemType: 'MATERIAL',
      isCurrency: 0,
      armorPart: null,
      volume: 0,
      capacity: null,
      itemDesc: null,
      effectDesc: null,
      stackable: 0,
      effects: [],
      iconUrl: ITEM_ICON_CUSTOM_URL
    })
    must(
      customItemProbe.status === 200 && customItemProbe.body?.code === 0,
      `建带自定义图标的物品失败：${customItemProbe.status}/${JSON.stringify(customItemProbe.body)}`
    )

    await adminPage.goto(`${BASE}/items`, { waitUntil: 'domcontentloaded' })
    await waitForRowText(adminPage, ITEM_ICON_CUSTOM_NAME)
    const customRow = adminPage
      .locator('[data-testid="item-table"] .el-table__row')
      .filter({ hasText: ITEM_ICON_CUSTOM_NAME })
      .first()
    await customRow.locator('[data-testid="item-edit"]').click()
    const customEditDialog = adminPage.locator('.el-dialog').filter({ hasText: '编辑物品' }).first()
    await customEditDialog.waitFor({ state: 'visible', timeout: 15000 })
    const customPreview = customEditDialog.locator('[data-testid="image-upload-preview"]')
    await customPreview.waitFor({ state: 'visible', timeout: 15000 })
    await waitImgSrc(adminPage, customPreview, ITEM_ICON_CUSTOM_URL, '自定义图物品的编辑弹窗预览')
    must(
      (await customPreview.getAttribute('data-is-default')) === '0',
      '有自定义图标的物品，编辑回显不能把自定义图当成默认图（`data-is-default` 应为 "0"）'
    )
    // 材料 → 防具：切类型只该重算「默认图预览」，不该动 `form.iconUrl`（自定义图必须保留）
    await pickSelectByText(
      adminPage,
      customEditDialog.locator('[data-testid="item-type-select"]'),
      '防具'
    )
    const afterTypeSrc = await waitImgSrc(
      adminPage,
      customPreview,
      ITEM_ICON_CUSTOM_URL,
      '切类型后的自定义图预览（自定义图必须保留）'
    )
    must(
      afterTypeSrc === ITEM_ICON_CUSTOM_URL,
      `已选自定义图时切换物品类型**不得**清掉自定义图（只有空串才跟随类型变）：` +
        `实际 ${JSON.stringify(afterTypeSrc)}`
    )
    await customEditDialog.getByRole('button', { name: '取消' }).click()
    await customEditDialog.waitFor({ state: 'hidden', timeout: 15000 })

    await adminPage.screenshot({ path: path.join(OUT, '103-default-item-icon.png') })
    must(
      adminErrors.length === 0,
      `「物品定义 → 物品图标」这条链路不该有未捕获异常：${adminErrors.join(' | ')}`
    )
  } finally {
    await adminContext.close()
  }
})

// =====================================================================================
// （契约 §37 · D44-b）：角色卡天赋 / 技能面板 + 刷新同步（第 55–56 条）
//
// 覆盖范围（§37.6）：
//   55（店家 NPC 侧）：管理员经 API 给演示种族设自带能力（PUT /api/races/{id}/abilities）并把演示职业
//      skillSlotLimit 设 1 → 店家打开 NPC 面板「刷新」→ 自带天赋 / 技能出现；手动授予另一条天赋 →
//      出现；装配技能 → 已装配；再装配第二条 → 40933（界面按钮禁用 + 提示，服务端直调 409/40933）；
//      拆下 → 已拆下；禁用天赋 → 失效。
//   56（玩家侧）：「我的角色卡」面板授予技能 → 装配 → 拆下；负控：店家调该玩家卡的 abilities 端点 → 403/40302。
//
// 判据纪律（与既有 54 条一致）：先等可见 / 状态真的变了再断言；失败信息带实测值；
// 「刷新才出现」这条用直调 GET 的空清单做前置证据，避免把"没刷新也有"误判成同步成功。
// 名字都带 `RUN`：每次运行都真的走一遍界面流程，重跑不撞名（定义 / NPC / 玩家卡各一批）。
// =====================================================================================

const B30_NPC_NAME = `批次30冒烟NPC-${RUN}`
const B30_TALENT_SELF = `批次30自带天赋-${RUN}`
const B30_TALENT_MANUAL = `批次30手动天赋-${RUN}`
const B30_SKILL_SELF = `批次30自带技能-${RUN}`
const B30_SKILL_MANUAL = `批次30手动技能-${RUN}`
const B30_RACE_NAME = '人类'
const B30_PROFESSION_NAME = '战士'
const B30_PLAYER_CARD = `批次30冒烟玩家卡-${RUN}`
const B30_PLAYER_SKILL = `批次30玩家技能-${RUN}`

/** ：管理员经 API 建一条**启用**天赋定义，返回 talentId（定义接口已冻结）。 */
async function b30CreateTalent(adminPage, name, typeCode = 'GENERAL', level = 1) {
  const resp = await apiProbe(adminPage, '/api/talents', 'POST', {
    talentName: name,
    talentDesc: '批次30冒烟',
    talentType: typeCode,
    talentLevel: level,
    effectDesc: null,
    effects: []
  })
  must(
    resp.status === 200 && resp.body?.code === 0 && !!resp.body?.data?.talentId,
    `管理员建天赋「${name}」失败（批次29 定义端点）：${resp.status}/${JSON.stringify(resp.body)}`
  )
  return resp.body.data.talentId
}

/** ：管理员经 API 建一条**启用**技能定义（无消耗点），返回 skillId。 */
async function b30CreateSkill(adminPage, name, typeCode = 'ACTIVE', level = 1) {
  const resp = await apiProbe(adminPage, '/api/skills', 'POST', {
    skillName: name,
    skillDesc: '批次30冒烟',
    skillType: typeCode,
    skillLevel: level,
    effectDesc: null,
    costDesc: null,
    costPointType: null,
    costAmount: 0,
    effects: []
  })
  must(
    resp.status === 200 && resp.body?.code === 0 && !!resp.body?.data?.skillId,
    `管理员建技能「${name}」失败（批次29 定义端点）：${resp.status}/${JSON.stringify(resp.body)}`
  )
  return resp.body.data.skillId
}

/** ：在某个面板表格里按名称定位那一行（名称带 RUN，全局唯一）。 */
function b30Row(panel, tableTestId, name) {
  return panel.locator(`[data-testid="${tableTestId}"] .el-table__row`).filter({ hasText: name }).first()
}

// ---------- 第 55 条（§37.6）：店家 NPC 侧 —— 自带同步 / 手动授予 / 装配上限 40933 / 拆下 / 禁用 ----------
await check(
  '批次30：店家 NPC 面板「刷新」同步种族自带 → 手动授予天赋 → 装配技能 → 第二条超上限 40933 → 拆下 → 禁用天赋失效（§37.3 / §37.4 / §37.6 / D44-b）',
  async () => {
    const before = pageErrors.length
    const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const adminPage = await adminContext.newPage()
    const adminErrors = []
    adminPage.on('pageerror', (e) => adminErrors.push(e.message))
    /** 演示职业的原始装配上限：判据跑完要还原，避免污染后续批次（§36.3 缺省 3）。 */
    let warrior = null
    try {
      // ---------- ① 管理员准备：2 条天赋 + 2 条技能定义；演示种族自带 = 自带的 1 天赋 + 1 技能；演示职业上限 = 1 ----------
      await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      const talentSelfId = await b30CreateTalent(adminPage, B30_TALENT_SELF)
      await b30CreateTalent(adminPage, B30_TALENT_MANUAL)
      const skillSelfId = await b30CreateSkill(adminPage, B30_SKILL_SELF)
      await b30CreateSkill(adminPage, B30_SKILL_MANUAL)

      const racesProbe = await apiProbe(adminPage, '/api/races', 'GET')
      const demoRace = (racesProbe.body?.data ?? []).find((r) => r.raceName === B30_RACE_NAME)
      must(
        !!demoRace?.raceId,
        `演示种族「${B30_RACE_NAME}」应存在（批次 20 DemoDataSeeder）：实际 ${JSON.stringify(
          (racesProbe.body?.data ?? []).map((r) => r.raceName)
        )}`
      )
      const raceAbilitiesPut = await apiProbe(adminPage, `/api/races/${demoRace.raceId}/abilities`, 'PUT', {
        talentIds: [talentSelfId],
        skillIds: [skillSelfId]
      })
      must(
        raceAbilitiesPut.status === 200 && raceAbilitiesPut.body?.code === 0,
        `管理员给演示种族设置自带能力失败（批次29 §36.3 端点）：${raceAbilitiesPut.status}/${JSON.stringify(
          raceAbilitiesPut.body
        )}`
      )

      const professionsProbe = await apiProbe(adminPage, '/api/professions', 'GET')
      warrior = (professionsProbe.body?.data ?? []).find((p) => p.professionName === B30_PROFESSION_NAME)
      must(
        !!warrior?.professionId,
        `演示职业「${B30_PROFESSION_NAME}」应存在（批次 20 DemoDataSeeder）：实际 ${JSON.stringify(
          (professionsProbe.body?.data ?? []).map((p) => p.professionName)
        )}`
      )
      const slotLimitPut = await apiProbe(adminPage, `/api/professions/${warrior.professionId}`, 'PUT', {
        professionName: warrior.professionName,
        professionDesc: warrior.professionDesc ?? null,
        skillSlotLimit: 1
      })
      must(
        slotLimitPut.status === 200 && slotLimitPut.body?.code === 0 && slotLimitPut.body?.data?.skillSlotLimit === 1,
        `把演示职业 skillSlotLimit 设为 1 失败（§36.3 端点）：${slotLimitPut.status}/${JSON.stringify(
          slotLimitPut.body
        )}`
      )

      // ---------- ② 店家造一张带「人类 / 战士」的 NPC 卡（用卡主身份走面板端点的 owner 判）----------
      await ensureShopSession()
      const npcCreate = await apiProbe(page, '/api/npc-characters', 'POST', {
        characterName: B30_NPC_NAME,
        // （契约 §63.4）：`gender` 也是必填了，本条只关心能力授予，取值合法即可
        gender: 'M',
        raceId: demoRace.raceId,
        professionId: warrior.professionId
      })
      must(
        npcCreate.status === 200 && npcCreate.body?.code === 0 && !!npcCreate.body?.data?.characterId,
        `店家建 NPC「${B30_NPC_NAME}」失败：${npcCreate.status}/${JSON.stringify(npcCreate.body)}`
      )
      const npcId = npcCreate.body.data.characterId

      // 前置：没刷新前能力清单应是空的（证明后面的行是「刷新同步」带出来的，不是建卡自带）
      const beforeRefresh = await apiProbe(page, `/api/characters/${npcId}/abilities`, 'GET')
      must(
        beforeRefresh.status === 200 &&
          beforeRefresh.body?.code === 0 &&
          (beforeRefresh.body?.data?.talents ?? []).length === 0 &&
          (beforeRefresh.body?.data?.skills ?? []).length === 0,
        `新建 NPC 未刷新前的天赋 / 技能清单应为空（§37.4 只做手动刷新）：实际 ${beforeRefresh.status}/${JSON.stringify(
          beforeRefresh.body?.data
        )}`
      )

      // ---------- ③ 打开 NPC 详情 →「天赋 / 技能」面板 → 刷新 ----------
      await page.goto(`${BASE}/npc-characters/${npcId}`, { waitUntil: 'domcontentloaded' })
      await page.locator('[data-testid="npc-race-name"]').waitFor({ state: 'visible', timeout: 15000 })
      await page.locator('[data-testid="npc-detail-abilities"]').click()
      const npcAbilitiesDialog = page.locator('.el-dialog').filter({ hasText: '天赋 / 技能' }).first()
      await npcAbilitiesDialog.waitFor({ state: 'visible', timeout: 15000 })
      const panel = npcAbilitiesDialog.locator('[data-testid="ability-panel"]')
      await panel.waitFor({ state: 'visible', timeout: 15000 })
      // 面板挂载后先异步拉 GET abilities：等顶部计数变成 0 / 1 再继续（别拿 data 还没回来的默认值断言）
      const slotBefore = await b27WaitRowCellText(
        page,
        panel.locator('[data-testid="skill-slot-text"]'),
        '0 / 1'
      )
      must(
        slotBefore === '0 / 1',
        `面板顶部应显示「装配数 / 上限」= 0 / 1（职业 skillSlotLimit=1）：实际「${slotBefore}」`
      )

      await panel.locator('[data-testid="ability-refresh"]').click()
      await waitForRowText(panel, B30_TALENT_SELF)
      await waitForRowText(panel, B30_SKILL_SELF)

      // 自带天赋：类型 / 等级 / 状态 / 来源
      const selfTalentRow = b30Row(panel, 'talent-table', B30_TALENT_SELF)
      const selfTalentType = (await selfTalentRow.locator('[data-testid="talent-row-type"]').innerText()).trim()
      const selfTalentLevel = (await selfTalentRow.locator('[data-testid="talent-row-level"]').innerText()).trim()
      const selfTalentStatus = await b27WaitRowCellText(
        page,
        selfTalentRow.locator('[data-testid="talent-row-status"]'),
        '生效'
      )
      const selfTalentSource = (await selfTalentRow.locator('[data-testid="talent-row-source"]').innerText()).trim()
      must(selfTalentType === '通用', `自带天赋类型应显示字典中文「通用」：实际「${selfTalentType}」`)
      must(selfTalentLevel === '1', `自带天赋等级应显示 1：实际「${selfTalentLevel}」`)
      must(selfTalentStatus === '生效', `刷新后自带天赋状态应是「生效」：实际「${selfTalentStatus}」`)
      must(selfTalentSource === '种族自带', `自带天赋来源应是「种族自带」（字典 ABILITY_SOURCE）：实际「${selfTalentSource}」`)

      const selfSkillRow = b30Row(panel, 'skill-table', B30_SKILL_SELF)
      const selfSkillStatus = await b27WaitRowCellText(
        page,
        selfSkillRow.locator('[data-testid="skill-row-status"]'),
        '已拆下'
      )
      const selfSkillSource = (await selfSkillRow.locator('[data-testid="skill-row-source"]').innerText()).trim()
      const selfSkillCost = (await selfSkillRow.locator('[data-testid="skill-row-cost"]').innerText()).trim()
      must(selfSkillStatus === '已拆下', `同步进来的自带技能状态应是「已拆下」（§37.4 不自动装配）：实际「${selfSkillStatus}」`)
      must(selfSkillSource === '种族自带', `自带技能来源应是「种族自带」：实际「${selfSkillSource}」`)
      must(selfSkillCost === '不消耗', `无消耗点技能消耗列应显示「不消耗」：实际「${selfSkillCost}」`)

      // ---------- ④ 手动授予第二条天赋 / 技能 ----------
      // 授予下拉的候选是面板挂载后异步拉的：先等到目标定义出现在选项里，再选（否则会读到空下拉）
      await b27ReadSelectOptions(
        page,
        panel.locator('[data-testid="talent-grant-select"]'),
        (texts) => texts.some((t) => t.includes(B30_TALENT_MANUAL))
      )
      await pickSelectByText(page, panel.locator('[data-testid="talent-grant-select"]'), B30_TALENT_MANUAL)
      await panel.locator('[data-testid="talent-grant-button"]').click()
      await waitForRowText(panel, B30_TALENT_MANUAL)
      const manualTalentRow = b30Row(panel, 'talent-table', B30_TALENT_MANUAL)
      const manualTalentSource = (await manualTalentRow.locator('[data-testid="talent-row-source"]').innerText()).trim()
      must(
        manualTalentSource === '手动授予',
        `手动授予的天赋来源应是「手动授予」：实际「${manualTalentSource}」`
      )

      await b27ReadSelectOptions(
        page,
        panel.locator('[data-testid="skill-grant-select"]'),
        (texts) => texts.some((t) => t.includes(B30_SKILL_MANUAL))
      )
      await pickSelectByText(page, panel.locator('[data-testid="skill-grant-select"]'), B30_SKILL_MANUAL)
      await panel.locator('[data-testid="skill-grant-button"]').click()
      await waitForRowText(panel, B30_SKILL_MANUAL)
      const manualSkillRow = b30Row(panel, 'skill-table', B30_SKILL_MANUAL)
      const manualSkillStatus = await b27WaitRowCellText(
        page,
        manualSkillRow.locator('[data-testid="skill-row-status"]'),
        '已拆下'
      )
      must(manualSkillStatus === '已拆下', `手动授予的技能默认应是「已拆下」：实际「${manualSkillStatus}」`)

      // ---------- ⑤ 装配第一条 → 1/1；再装配第二条：按钮禁用 + 提示 40933，直调服务端 409/40933 ----------
      await selfSkillRow.locator('[data-testid="skill-equip"]').click()
      const equippedStatus = await b27WaitRowCellText(
        page,
        selfSkillRow.locator('[data-testid="skill-row-status"]'),
        '已装配'
      )
      must(equippedStatus === '已装配', `装配后自带技能状态应是「已装配」：实际「${equippedStatus}」`)
      const slotAfterEquip = (await panel.locator('[data-testid="skill-slot-text"]').innerText()).trim()
      must(slotAfterEquip === '1 / 1', `装配后顶部计数应是 1 / 1：实际「${slotAfterEquip}」`)

      must(
        await manualSkillRow.locator('[data-testid="skill-equip"]').isDisabled(),
        '到达职业上限（1 / 1）后，第二条技能的「装配」按钮应被禁用（§37.6）'
      )
      const fullHint = (await panel.locator('[data-testid="ability-slot-full-hint"]').innerText()).trim()
      must(
        fullHint.includes('40933'),
        `装配数已达上限时应提示「再装配会被服务端拒绝 40933」：实际提示「${fullHint}」`
      )

      const abilitiesView = await apiProbe(page, `/api/characters/${npcId}/abilities`, 'GET')
      const manualSkill = (abilitiesView.body?.data?.skills ?? []).find((s) => s.skillName === B30_SKILL_MANUAL)
      must(
        !!manualSkill?.characterSkillId,
        `GET /api/characters/{id}/abilities 应能读到手动授予的技能行：实际 ${JSON.stringify(
          (abilitiesView.body?.data?.skills ?? []).map((s) => s.skillName)
        )}`
      )
      const overLimitProbe = await apiProbe(
        page,
        `/api/characters/${npcId}/skills/${manualSkill.characterSkillId}/equip`,
        'POST'
      )
      must(
        overLimitProbe.status === 409 && overLimitProbe.body?.code === 40933,
        `超过职业装配上限再装配应 409/40933（§37.5）：实际 ${overLimitProbe.status}/${JSON.stringify(
          overLimitProbe.body
        )}`
      )

      // ---------- ⑥ 拆下 → 已拆下；禁用天赋 → 失效 ----------
      await selfSkillRow.locator('[data-testid="skill-unequip"]').click()
      const unequippedStatus = await b27WaitRowCellText(
        page,
        selfSkillRow.locator('[data-testid="skill-row-status"]'),
        '已拆下'
      )
      must(unequippedStatus === '已拆下', `拆下后技能状态应是「已拆下」：实际「${unequippedStatus}」`)
      const slotAfterUnequip = (await panel.locator('[data-testid="skill-slot-text"]').innerText()).trim()
      must(slotAfterUnequip === '0 / 1', `拆下后顶部计数应回到 0 / 1：实际「${slotAfterUnequip}」`)

      await manualTalentRow.locator('[data-testid="talent-disable"]').click()
      const disabledTalentStatus = await b27WaitRowCellText(
        page,
        manualTalentRow.locator('[data-testid="talent-row-status"]'),
        '失效'
      )
      must(
        disabledTalentStatus === '失效',
        `禁用后天赋状态应是「失效」（字典 TALENT_HOLD_STATUS）：实际「${disabledTalentStatus}」`
      )

      await page.screenshot({ path: path.join(OUT, '55-character-abilities-npc.png') })
      const fresh = pageErrors.slice(before)
      must(fresh.length === 0, `店家 NPC 天赋 / 技能这条链路不该有未捕获异常：${fresh.join(' | ')}`)
      must(adminErrors.length === 0, `管理员准备数据这条链路不该有未捕获异常：${adminErrors.join(' | ')}`)
    } finally {
      // 还原演示职业的装配上限（避免污染后续批次 / 重跑；§36.3 缺省 3）
      if (warrior?.professionId) {
        await apiProbe(adminPage, `/api/professions/${warrior.professionId}`, 'PUT', {
          professionName: warrior.professionName,
          professionDesc: warrior.professionDesc ?? null,
          skillSlotLimit: warrior.skillSlotLimit ?? 3
        }).catch(() => {})
      }
      await adminContext.close()
    }
  }
)

// ---------- 第 56 条（§37.6）：玩家侧 —— 授予技能 / 装配 / 拆下 + 店家越权 403/40302 ----------
await check(
  '批次30 + 69：玩家「我的角色卡」面板不再提供「授予技能」（改引导去商城，直调 403/40309）；店家调该玩家卡能力端点 403/40302（§37.3 / §37.6 / 业务规则 §26 R8）',
  async () => {
    const before = pageErrors.length
    const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const adminPage = await adminContext.newPage()
    const adminErrors = []
    adminPage.on('pageerror', (e) => adminErrors.push(e.message))
    const playerContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const playerPage = await playerContext.newPage()
    const playerErrors = []
    playerPage.on('pageerror', (e) => playerErrors.push(e.message))
    try {
      // ---------- ① 管理员建一条技能定义；玩家建一张自己的卡 ----------
      await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      const playerSkillId = await b30CreateSkill(adminPage, B30_PLAYER_SKILL)
      must(!!playerSkillId, '管理员建玩家侧技能定义失败')

      await loginOn(playerPage, PLAYER_USER, PLAYER_USER_PASSWORD)
      const cardCreate = await apiProbe(playerPage, '/api/characters', 'POST', {
        characterName: B30_PLAYER_CARD,
        ...(await cardRequiredFields(playerPage))
      })
      must(
        cardCreate.status === 200 && cardCreate.body?.code === 0 && !!cardCreate.body?.data?.characterId,
        `玩家建角色卡「${B30_PLAYER_CARD}」失败：${cardCreate.status}/${JSON.stringify(cardCreate.body)}`
      )
      const playerCardId = cardCreate.body.data.characterId

      // ---------- ② 「我的角色卡」行内入口 → 面板：**没有**授予控件，只有商城引导 ----------
      // 业务规则 §26 R8：玩家卡的能力必须先在商城购买，再从「我的待授予」授予。
      // 面板上不渲染授予控件（渲染出来就是必然 40309 的死按钮）。
      await playerPage.goto(`${BASE}/my-characters`, { waitUntil: 'domcontentloaded' })
      const playerCardRow = playerPage.locator('.el-table__row').filter({ hasText: B30_PLAYER_CARD }).first()
      await playerCardRow.waitFor({ state: 'visible', timeout: 15000 })
      await playerCardRow.locator('[data-testid="my-card-abilities"]').click()
      const playerAbilitiesDialog = playerPage.locator('.el-dialog').filter({ hasText: '天赋 / 技能' }).first()
      await playerAbilitiesDialog.waitFor({ state: 'visible', timeout: 15000 })
      const playerPanel = playerAbilitiesDialog.locator('[data-testid="ability-panel"]')
      await playerPanel.waitFor({ state: 'visible', timeout: 15000 })

      must(
        (await playerPanel.locator('[data-testid="skill-grant-select"]').count()) === 0,
        '玩家卡面板不应出现「授予技能」下拉（业务规则 §26 R8：玩家卡只能从商城购买后授予）'
      )
      must(
        (await playerPanel.locator('[data-testid="talent-grant-select"]').count()) === 0,
        '玩家卡面板不应出现「授予天赋」下拉（同上）'
      )
      must(
        await playerPanel.locator('[data-testid="ability-grant-via-shop-hint"]').isVisible(),
        '玩家卡面板应显示「去技能天赋商城购买后授予」的引导文案'
      )

      // 直调端点也必须被拒：403 / 40309（没有获得渠道就不能落行）
      const playerSelfGrant = await apiProbe(playerPage, `/api/characters/${playerCardId}/skills`, 'POST', {
        skillId: playerSkillId
      })
      must(
        playerSelfGrant.status === 403 && playerSelfGrant.body?.code === 40309,
        `玩家直接给自己卡授予未购买技能应被拒 403/40309：实际 ${playerSelfGrant.status}/${JSON.stringify(
          playerSelfGrant.body
        )}`
      )

      // ---------- ③ 负控：店家（非卡主）调该玩家卡的 abilities 端点 → 403 / 40302 ----------
      await ensureShopSession()
      const deniedGet = await apiProbe(page, `/api/characters/${playerCardId}/abilities`, 'GET')
      must(
        deniedGet.status === 403 && deniedGet.body?.code === 40302,
        `店家读玩家卡的天赋 / 技能应被拒 403/40302（§37.3「8 个端点全部卡主」）：实际 ${deniedGet.status}/${JSON.stringify(
          deniedGet.body
        )}`
      )
      const deniedGrant = await apiProbe(page, `/api/characters/${playerCardId}/skills`, 'POST', {
        skillId: playerSkillId
      })
      must(
        deniedGrant.status === 403 && deniedGrant.body?.code === 40302,
        `店家给玩家卡授予技能应被拒 403/40302（非卡主写）：实际 ${deniedGrant.status}/${JSON.stringify(
          deniedGrant.body
        )}`
      )

      await playerPage.screenshot({ path: path.join(OUT, '56-character-abilities-player.png') })
      must(playerErrors.length === 0, `玩家天赋 / 技能这条链路不该有未捕获异常：${playerErrors.join(' | ')}`)
      must(adminErrors.length === 0, `管理员准备技能定义这条链路不该有未捕获异常：${adminErrors.join(' | ')}`)
      const fresh = pageErrors.slice(before)
      must(fresh.length === 0, `店家越权负控这条链路不该有未捕获异常：${fresh.join(' | ')}`)
    } finally {
      await playerContext.close()
      await adminContext.close()
    }
  }
)

// =====================================================================================
// （契约 §38 · D42 战斗扩展）：增益 / 中途进出 / 胜负结果 / 恢复可战斗 / 经验结算（第 57–58 条）
//
// 覆盖范围（§38.8）：
//   57（店家全链路）：界面新建战斗 → 加 NPC 与玩家卡 → 界面施加一条增益（列表出现、剩余回合正确）→
//     先让主 NPC 移动一次（制造"本场已有行动记录"）→ 中途加入者本回合行动 → 界面见 40936 →
//     「中途退出」该参战者（状态变已退出、退出回合有值）→ 对其再行动 / 挂增益 → 界面见 40935 →
//     「恢复可战斗」一名真的不可战斗的角色（生命 ≤ 0 → 恢复后生命置 1）→ 「结束战斗」选「平」→
//     详情结果 = 平、显示 endedAt、经验提示「已结算经验 2 人，共 20 点」（玩家卡 +10）→「经验补发」+5。
//   58（玩家侧负控）：玩家调四个店家写端点 → 403 / 40300；玩家**能读**战斗详情（含 result=平）与增益列表；
//     「我的角色卡」可见经验 +10（与第 57 条同一场战斗、同一张卡）。
//
// 前置数据全部本轮自建（剧本 / 章节 / 战役 / 地图 / 角色卡 / 玩家卡），名字带 `RUN`，重跑不撞名。
// §38.3 的一条硬口径决定了顺序：**同一张地图不能被界面重复选**（前端把"已被别的战斗用过的图"过滤掉），
// 所以「主战斗」必须先用界面建（那时地图还没被用），把角色打残的「准备战斗」放在后面用真实端点建
// （后端并不禁同一张图开两场；它只要求图属于该战役的剧本）。
// =====================================================================================

const B31_SCENARIO_NAME = `批次31冒烟剧本-${RUN}`
const B31_CHAPTER_NAME = `批次31冒烟章节-${RUN}`
const B31_MAP_NAME = `批次31冒烟地图-${RUN}`
const B31_CAMPAIGN_NAME = `批次31冒烟战役-${RUN}`
const B31_NPC_MAIN = `批次31冒烟NPC主-${RUN}`
const B31_NPC_ATTACKER = `批次31冒烟NPC攻-${RUN}`
const B31_NPC_VICTIM = `批次31冒烟NPC伤-${RUN}`
const B31_PLAYER_CARD = `批次31冒烟玩家卡-${RUN}`
const B31_SKILL_NAME = `批次31冒烟技能-${RUN}`

/** 第 57 / 58 条之间共享的本轮对象（同一场战斗、同一张玩家卡）。 */
const b31 = {
  campaignId: '',
  mapId: '',
  battleId: '',
  skillId: '',
  playerCardId: '',
  playerCampaignCharacterId: '',
  /** 主 NPC 在战役里的行 ID（第 57 条施加的那条增益挂在它身上）。 */
  mainCampaignCharacterId: '',
  /** 玩家卡在主战斗里的 `participant_id`（第 58 条「玩家调店家退出端点」要用真 ID，不用 campaignCharacterId 冒充）。 */
  playerParticipantId: '',
  victimCampaignCharacterId: '',
  /** 玩家卡在这场比赛结束后应有的经验（平局、等级差 0 → 10）。 */
  playerCardExp: 10
}

/** 直调接口并断言 `code = 0`，返回 `data`（**只用于造前置数据**；判据本身走真界面点击）。 */
async function b31Ok(pageRef, path, method, body, label) {
  const resp = await apiProbe(pageRef, path, method, body)
  must(
    resp.status === 200 && resp.body?.code === 0,
    `${label}失败：${resp.status}/${JSON.stringify(resp.body)}`
  )
  return resp.body.data
}

/** 建一张 NPC 卡（可带数值，五项同给同省）并启用，返回 `characterId`。 */
async function b31CreateNpc(name, numbers) {
  const created = await b31Ok(
    page,
    '/api/npc-characters',
    'POST',
    // （契约 §63.4）：`raceId` / `gender` 已必填；`...(numbers)` 在后，数值键不冲突
    { characterName: name, ...(await cardRequiredFields(page)), ...(numbers ?? {}) },
    `建 NPC「${name}」`
  )
  await b31Ok(page, `/api/npc-characters/${created.characterId}/enable`, 'POST', undefined, `启用 NPC「${name}」`)
  return created.characterId
}

/** 把一张卡放进战役，返回本战役那一行的 `campaignCharacterId`（战斗端点收的就是它）。 */
async function b31PlaceCard(pageRef, campaignId, characterId, label) {
  const row = await b31Ok(
    pageRef,
    `/api/campaigns/${campaignId}/characters`,
    'POST',
    { characterId },
    `${label} 放进战役`
  )
  return row.campaignCharacterId
}

// ---------- 第 57 条（§38.8 店家全链路） ----------
await check(
  '批次31：店家全链路 —— 建战斗/加参战者/增益面板/中途加入者 40936/中途退出/已退出者 40935/恢复可战斗/结束选「平」+经验结算+经验补发（§38.3 / §38.4 / §38.6 / §38.7 / §38.8 / D42）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 管理员准备一条**启用**的技能定义（增益来源 SKILL 必须是真实存在且启用的定义） ----------
    const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const adminPage = await adminContext.newPage()
    try {
      await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      b31.skillId = await b30CreateSkill(adminPage, B31_SKILL_NAME)
    } finally {
      await adminContext.close()
    }
    must(!!b31.skillId, '管理员建增益来源技能定义失败（§38.3：sourceType=SKILL 时 sourceId 必须是真实启用的技能）')

    // ---------- ② 本轮自建 剧本 / 章节 / 战役 / 地图（3×4，全默认可通行） ----------
    const fresh = await b26CreateScenarioCampaignMap({
      scenarioName: B31_SCENARIO_NAME,
      chapterName: B31_CHAPTER_NAME,
      campaignName: B31_CAMPAIGN_NAME,
      mapName: B31_MAP_NAME,
      rowCount: 3,
      colCount: 4
    })
    must(!!fresh.campaignId && !!fresh.mapId, `本轮战役 / 地图应已建好：${JSON.stringify(fresh)}`)
    b31.campaignId = fresh.campaignId
    b31.mapId = fresh.mapId

    // ---------- ③ 四张 NPC 卡（数值都是合法分配：无种族时种族值按 0、Σ(属性) = 10 点） ----------
    // 主 NPC：无等级 / 无属性（exp 从 0 起算，平局结算 +10；等级 NULL 按 1 读）
    const npcMainId = await b31CreateNpc(B31_NPC_MAIN, null)
    // 攻方：敏捷 1 + 力量 8 + 魅力 0 → 命中值 = 10 + 1 + 8 = 19；伤害 = 8 + 0 − 1 − 0 = 7
    const npcAttackerId = await b31CreateNpc(B31_NPC_ATTACKER, {
      strength: 8,
      constitution: 1,
      spirit: 0,
      agility: 1,
      charm: 0
    })
    // 受伤者：体质 1 → 生命上限 = 1（§25.3：生命上限 = 体质）；力量 9 只是把 10 点分配完
    const npcVictimId = await b31CreateNpc(B31_NPC_VICTIM, {
      strength: 9,
      constitution: 1,
      spirit: 0,
      agility: 0,
      charm: 0
    })
    const ccMain = await b31PlaceCard(page, b31.campaignId, npcMainId, '主 NPC')
    b31.mainCampaignCharacterId = ccMain
    const ccAttacker = await b31PlaceCard(page, b31.campaignId, npcAttackerId, '攻方 NPC')
    b31.victimCampaignCharacterId = await b31PlaceCard(page, b31.campaignId, npcVictimId, '受伤 NPC')

    // ---------- ④ 玩家侧：玩家建卡 → 店家拉人进战役 → 玩家把自己的卡放进战役 ----------
    const playerContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const playerPage = await playerContext.newPage()
    const playerErrors = []
    playerPage.on('pageerror', (e) => playerErrors.push(e.message))
    try {
      await loginOn(playerPage, PLAYER_USER, PLAYER_USER_PASSWORD)
      const me = await b31Ok(playerPage, '/api/users/me', 'GET', undefined, '读玩家账号')
      await b31Ok(page, `/api/campaigns/${b31.campaignId}/members`, 'POST', { userId: me.userId }, '把玩家拉进战役')
      const playerCard = await b31Ok(
        playerPage,
        '/api/characters',
        'POST',
        { characterName: B31_PLAYER_CARD, ...(await cardRequiredFields(playerPage)) },
        `玩家建卡「${B31_PLAYER_CARD}」`
      )
      await b31Ok(
        playerPage,
        `/api/characters/${playerCard.characterId}/enable`,
        'POST',
        undefined,
        '玩家启用自己的卡'
      )
      b31.playerCardId = playerCard.characterId
      b31.playerCampaignCharacterId = await b31PlaceCard(
        playerPage,
        b31.campaignId,
        b31.playerCardId,
        '玩家把自己的卡'
      )

      // ---------- ⑤ 桌面主持区建主战斗（此时这张地图还没被任何战斗用过，所以下拉里能选到它） ----------
      await b52OpenHostPanel(b31.campaignId)
      const btCreate = page.locator('[data-testid="board-host-create"]')
      await btCreate.waitFor({ state: 'visible', timeout: 15000 })
      await page.waitForFunction(
        () => {
          const btn = document.querySelector('[data-testid="board-host-create"]')
          return btn !== null && !btn.hasAttribute('disabled')
        },
        null,
        { timeout: 15000 }
      )
      await page.locator('[data-testid="board-host-map-select"]').click()
      await pickDropdownItemByText(page, B31_MAP_NAME)
      await page.locator('[data-testid="board-host-map-select"]').press('Escape')
      await btCreate.click()
      await page.locator('[data-testid="board-host-table"] .el-table__row').first().waitFor({ state: 'visible', timeout: 15000 })
      await page.locator('[data-testid="board-host-table"] .el-table__row').first().locator('button').first().click()

      const battleList = await b31Ok(page, `/api/campaigns/${b31.campaignId}/battles`, 'GET', undefined, '读战斗列表')
      must(
        (battleList ?? []).length === 1,
        `新建主战斗后列表应恰好 1 场（准备战斗还没建）：实际 ${JSON.stringify((battleList ?? []).map((b) => b.battleId))}`
      )
      b31.battleId = battleList[0].battleId
      await page.waitForFunction(
        (id) => document.querySelector('[data-testid="board-host-detail"]')?.textContent?.includes(id),
        b31.battleId,
        { timeout: 15000 }
      )

      // ---------- ⑥ 界面加参战者：主 NPC + 玩家卡（都是本战役「在用」的卡） ----------
      const participantSelect = page.locator('[data-testid="board-host-participant-select"]')
      await participantSelect.waitFor({ state: 'visible', timeout: 15000 })
      for (const name of [B31_NPC_MAIN, B31_PLAYER_CARD]) {
        await participantSelect.click()
        await pickDropdownItemByText(page, name)
        await participantSelect.press('Escape')
        await page.locator('[data-testid="board-host-add-participant"]').click()
        await waitForRowText(page.locator('[data-testid="board-host-participants"]'), name)
      }

      // 初始名单的两位：参战状态「在战」、加入回合 0（§38.3：无行动且第 1 回合 → join_round = 0）
      const mainParticipantRow = page
        .locator('[data-testid="board-host-participants"] .el-table__row')
        .filter({ hasText: B31_NPC_MAIN })
        .first()
      const mainStatus = await b27WaitRowCellText(
        page,
        mainParticipantRow.locator('[data-testid="board-host-participant-status"]'),
        '在战'
      )
      must(mainStatus === '在战', `初始参战者状态应是「在战」（字典 BATTLE_PARTICIPANT_STATUS）：实际「${mainStatus}」`)
      const mainJoinRound = await b27WaitRowCellText(
        page,
        mainParticipantRow.locator('[data-testid="board-host-join-round"]'),
        '0'
      )
      must(mainJoinRound === '0', `初始参战者的加入回合应是 0（§38.3）：实际「${mainJoinRound}」`)
      const playerParticipantRow = page
        .locator('[data-testid="board-host-participants"] .el-table__row')
        .filter({ hasText: B31_PLAYER_CARD })
        .first()
      await playerParticipantRow.waitFor({ state: 'visible', timeout: 15000 })
      // 接口真值：拿到玩家卡在本场的 participantId（第 58 条负控的 URL 要用它，不能拿 campaignCharacterId 冒充）
      const rosterProbe = await b31Ok(page, `/api/battles/${b31.battleId}`, 'GET', undefined, '读主战斗详情')
      const playerRosterRow = (rosterProbe.participants ?? []).find(
        (p) => p.campaignCharacterId === b31.playerCampaignCharacterId
      )
      must(
        !!playerRosterRow?.participantId,
        `主战斗参战名单里应能读到玩家卡的 participantId：${JSON.stringify(rosterProbe.participants)}`
      )
      b31.playerParticipantId = playerRosterRow.participantId

      // ---------- ⑦ 增益面板：界面施加一条（目标 / 属性 / 修正值 / 来源 / 剩余回合） → 列表出现 ----------
      const buffCard = page.locator('[data-testid="board-host-buff-card"]')
      await buffCard.waitFor({ state: 'visible', timeout: 15000 })
      const buffTargetSelect = buffCard.locator('[data-testid="board-host-buff-form-target"]')
      await b27ReadSelectOptions(page, buffTargetSelect, (texts) => texts.some((t) => t.includes(B31_NPC_MAIN)))
      await pickSelectByText(page, buffTargetSelect, B31_NPC_MAIN)
      const buffAttrSelect = buffCard.locator('[data-testid="board-host-buff-form-attr"]')
      await b27ReadSelectOptions(page, buffAttrSelect, (texts) => texts.some((t) => t.includes('力量')))
      await pickSelectByText(page, buffAttrSelect, '力量')
      await typeInto(buffCard.locator('[data-testid="board-host-buff-form-modifier"] input'), '2')
      const buffSourceSelect = buffCard.locator('[data-testid="board-host-buff-form-source-type"]')
      await b27ReadSelectOptions(page, buffSourceSelect, (texts) => texts.some((t) => t.includes('技能')))
      await pickSelectByText(page, buffSourceSelect, '技能')
      await buffCard.locator('[data-testid="board-host-buff-form-source-id"]').fill(b31.skillId)
      await typeInto(buffCard.locator('[data-testid="board-host-buff-form-rounds"] input'), '3')
      await buffCard.locator('[data-testid="board-host-apply-buff"]').click()

      const buffRow = buffCard
        .locator('[data-testid="board-host-buffs"] .el-table__row')
        .filter({ hasText: B31_NPC_MAIN })
        .first()
      await buffRow.waitFor({ state: 'visible', timeout: 15000 })
      const buffAttr = (await buffRow.locator('[data-testid="board-host-buff-attr"]').innerText()).trim()
      const buffModifier = (await buffRow.locator('[data-testid="board-host-buff-modifier"]').innerText()).trim()
      const buffSource = (await buffRow.locator('[data-testid="board-host-buff-source"]').innerText()).trim()
      const buffRounds = (await buffRow.locator('[data-testid="board-host-buff-rounds"]').innerText()).trim()
      must(buffAttr === '力量', `增益列表的属性列应显示字典中文「力量」：实际「${buffAttr}」`)
      must(buffModifier === '+2', `增益列表的修正值列应显示「+2」：实际「${buffModifier}」`)
      must(
        buffSource.includes('技能') && buffSource.includes(b31.skillId),
        `增益列表的来源列应是「技能 · 技能ID」：实际「${buffSource}」`
      )
      must(buffRounds === '3', `增益列表的剩余回合列应是 3（首次施加当回合不递减）：实际「${buffRounds}」`)

      // ---------- ⑧ 先给主 NPC 放位并移动一次：制造"本场已有行动记录"（中途加入的判据要用） ----------
      await b31Ok(
        page,
        `/api/characters/${npcMainId}/position`,
        'PUT',
        { mapId: b31.mapId, rowNo: 0, colNo: 0 },
        '给主 NPC 放位（移动的前置）'
      )
      const actorSelect = page.locator('[data-testid="board-host-actor-select"]')
      await pickSelectByText(page, actorSelect, B31_NPC_MAIN)
      await typeInto(page.locator('[data-testid="board-host-to-row"] input'), '0')
      await typeInto(page.locator('[data-testid="board-host-to-col"] input'), '1')
      await page.locator('[data-testid="board-host-move-button"]').click()
      await page
        .locator('[data-testid="board-host-action-result"]')
        .locator('.el-descriptions__body')
        .waitFor({ state: 'visible', timeout: 15000 })
        .catch(async () => {
          const flash = (await page.locator('.el-message').allInnerTexts()).join(' | ')
          throw new Error(`主 NPC 移动没有产出行动结果；页面提示=${flash}`)
        })

      // ---------- ⑨ 中途加入者：此时已有行动记录 → join_round = 当前回合（1）；本回合行动 → 40936 ----------
      await participantSelect.click()
      await pickDropdownItemByText(page, B31_NPC_ATTACKER)
      await participantSelect.press('Escape')
      await page.locator('[data-testid="board-host-add-participant"]').click()
      const joinedRow = page
        .locator('[data-testid="board-host-participants"] .el-table__row')
        .filter({ hasText: B31_NPC_ATTACKER })
        .first()
      await joinedRow.waitFor({ state: 'visible', timeout: 15000 })
      const joinedRound = await b27WaitRowCellText(page, joinedRow.locator('[data-testid="board-host-join-round"]'), '1')
      must(
        joinedRound === '1',
        `中途加入者的加入回合应是当前回合 1（§38.3：BATTLE_PARTICIPANT_NOT_YET_ACTABLE 的前置）：实际「${joinedRound}」`
      )

      await b31Ok(
        page,
        `/api/characters/${npcAttackerId}/position`,
        'PUT',
        { mapId: b31.mapId, rowNo: 2, colNo: 0 },
        '给中途加入者放位'
      )
      const errorAlert = page.locator('[data-testid="board-host-error"]')
      await pickSelectByText(page, actorSelect, B31_NPC_ATTACKER)
      await typeInto(page.locator('[data-testid="board-host-to-row"] input'), '2')
      await typeInto(page.locator('[data-testid="board-host-to-col"] input'), '1')
      // 负判据同时钉两处：**真实 HTTP 响应**（409 / 40936）+ 界面上**看得见的错误条**。
      // 只读错误条会有"上一轮的字还在"的竞态，所以先把响应等出来再断言文本。
      const notActableRespPromise = page.waitForResponse(
        (r) => r.request().method() === 'POST' && /\/api\/(campaigns|battles)\/[^/]+\/actions$/.test(new URL(r.url()).pathname)
      )
      await page.locator('[data-testid="board-host-move-button"]').click()
      const notActableResp = await notActableRespPromise
      const notActableBody = await notActableResp.json()
      must(
        notActableResp.status() === 409 && notActableBody.code === 40936,
        `中途加入者在本回合发起行动应回 HTTP 409 / 40936（§38.3）：实际 ${notActableResp.status()}/${JSON.stringify(
          notActableBody
        )}`
      )
      await page.waitForFunction(
        () => document.querySelector('[data-testid="board-host-error"]')?.textContent?.includes('40936'),
        null,
        { timeout: 15000 }
      )
      const notYetActableText = (await errorAlert.innerText()).trim()
      must(
        notYetActableText.includes('40936'),
        `中途加入者在本回合发起行动应显示 40936（§38.3）：实际「${notYetActableText}」`
      )
      must(
        notYetActableText.includes('下一回合'),
        `40936 的提示应说清「要到下一回合才能行动」：实际「${notYetActableText}」`
      )

      // ---------- ⑩ 中途退出（二次确认） → 状态变「已退出」、退出回合 = 1 ----------
      const leaveRespPromise = page.waitForResponse(
        (r) => r.url().includes('/participants/') && r.url().endsWith('/leave') && r.request().method() === 'POST'
      )
      await joinedRow.locator('[data-testid="board-host-leave"]').click()
      await page.locator('.el-message-box').getByRole('button', { name: '确定退出' }).click()
      const leaveResp = await leaveRespPromise
      const leaveBody = await leaveResp.json()
      must(
        leaveResp.status() === 200 && leaveBody.code === 0 && leaveBody.data?.participantStatus === 'LEFT',
        `中途退出应成功并返回 participantStatus=LEFT（§38.3）：实际 ${leaveResp.status()}/${JSON.stringify(leaveBody)}`
      )
      const leftStatus = await b27WaitRowCellText(
        page,
        joinedRow.locator('[data-testid="board-host-participant-status"]'),
        '已退出'
      )
      must(leftStatus === '已退出', `中途退出后参战状态应是「已退出」（字典 BATTLE_PARTICIPANT_STATUS）：实际「${leftStatus}」`)
      const leftRound = await b27WaitRowCellText(page, joinedRow.locator('[data-testid="board-host-left-round"]'), '1')
      must(leftRound === '1', `中途退出应写退出回合 = 当前回合 1（§38.3）：实际「${leftRound}」`)
      await joinedRow.locator('[data-testid="board-host-leave-none"]').waitFor({ state: 'visible', timeout: 15000 })

      // ---------- ⑪ 对已退出者再行动 / 挂增益 → 均 40935（同样钉响应码 + 可见错误条） ----------
      const leftActRespPromise = page.waitForResponse(
        (r) => r.request().method() === 'POST' && /\/api\/(campaigns|battles)\/[^/]+\/actions$/.test(new URL(r.url()).pathname)
      )
      await page.locator('[data-testid="board-host-move-button"]').click()
      const leftActResp = await leftActRespPromise
      const leftActBody = await leftActResp.json()
      must(
        leftActResp.status() === 409 && leftActBody.code === 40935,
        `已退出者再发起行动应回 HTTP 409 / 40935（§38.3）：实际 ${leftActResp.status()}/${JSON.stringify(leftActBody)}`
      )
      await page.waitForFunction(
        () => document.querySelector('[data-testid="board-host-error"]')?.textContent?.includes('40935'),
        null,
        { timeout: 15000 }
      )
      const leftActText = (await errorAlert.innerText()).trim()
      must(leftActText.includes('40935'), `已退出者再发起行动应显示 40935（§38.3）：实际「${leftActText}」`)

      await pickSelectByText(page, buffTargetSelect, B31_NPC_ATTACKER)
      await b27ReadSelectOptions(page, buffAttrSelect, (texts) => texts.some((t) => t.includes('力量')))
      await pickSelectByText(page, buffAttrSelect, '力量')
      await typeInto(buffCard.locator('[data-testid="board-host-buff-form-modifier"] input'), '1')
      await b27ReadSelectOptions(page, buffSourceSelect, (texts) => texts.some((t) => t.includes('技能')))
      await pickSelectByText(page, buffSourceSelect, '技能')
      await buffCard.locator('[data-testid="board-host-buff-form-source-id"]').fill(b31.skillId)
      await typeInto(buffCard.locator('[data-testid="board-host-buff-form-rounds"] input'), '1')
      const leftBuffRespPromise = page.waitForResponse(
        (r) => r.url().includes(`/api/battles/${b31.battleId}/buffs`) && r.request().method() === 'POST'
      )
      await buffCard.locator('[data-testid="board-host-apply-buff"]').click()
      const leftBuffResp = await leftBuffRespPromise
      const leftBuffBody = await leftBuffResp.json()
      must(
        leftBuffResp.status() === 409 && leftBuffBody.code === 40935,
        `给已退出者挂增益应回 HTTP 409 / 40935（§38.3「目标已退出」）：实际 ${leftBuffResp.status()}/${JSON.stringify(
          leftBuffBody
        )}`
      )
      await page.waitForFunction(
        () => document.querySelector('[data-testid="board-host-error"]')?.textContent?.includes('40935'),
        null,
        { timeout: 15000 }
      )
      const leftBuffText = (await errorAlert.innerText()).trim()
      must(leftBuffText.includes('40935'), `给已退出者挂增益应显示 40935（§38.3「目标已退出」）：实际「${leftBuffText}」`)
      const buffRowsAfterFail = await buffCard.locator('[data-testid="board-host-buffs"] .el-table__row').count()
      must(buffRowsAfterFail === 1, `被 40935 拒绝的增益不应落库：列表应仍是 1 行，实际 ${buffRowsAfterFail} 行`)

      // ---------- ⑫ 准备一场 NPC 对 NPC 的战斗，把受伤 NPC 打到生命 ≤ 0（得到真正的「不可战斗」） ----------
      // 为什么另开一场：技能施放端点本批不做（§38.1 → D53），而「不可战斗」只能由战斗伤害写；
      // 这场两边都是 NPC（玩家方 0 个在战者）→ §38.6 的自动胜负判定**不会触发**，主战斗不受影响。
      // 用真实端点建在**同一张图**上：后端只要求图属于该战役的剧本（前端"一图一战"只是候选下拉的过滤）。
      const prepBattle = await b31Ok(
        page,
        `/api/campaigns/${b31.campaignId}/battles`,
        'POST',
        { mapId: b31.mapId },
        '建准备战斗（打残受伤 NPC）'
      )
      await b31Ok(
        page,
        `/api/battles/${prepBattle.battleId}/participants`,
        'POST',
        { campaignCharacterId: ccAttacker },
        '准备战斗加攻方'
      )
      await b31Ok(
        page,
        `/api/battles/${prepBattle.battleId}/participants`,
        'POST',
        { campaignCharacterId: b31.victimCampaignCharacterId },
        '准备战斗加受伤者'
      )
      // 技能施放的前置：给攻方授予 + 装配该技能（既有角色卡能力端点）
      await b31Ok(
        page,
        `/api/characters/${npcAttackerId}/skills`,
        'POST',
        { skillId: b31.skillId },
        '给攻方授予技能'
      )
      const attackerAbilities = await b31Ok(
        page,
        `/api/characters/${npcAttackerId}/abilities`,
        'GET',
        undefined,
        '读攻方天赋 / 技能面板'
      )
      const attackerSkillRow = (attackerAbilities.skills ?? []).find((s) => s.skillId === b31.skillId)
      must(!!attackerSkillRow?.characterSkillId, `攻方的能力清单里应能读到刚授予的技能：${JSON.stringify(attackerAbilities.skills)}`)
      await b31Ok(
        page,
        `/api/characters/${npcAttackerId}/skills/${attackerSkillRow.characterSkillId}/equip`,
        'POST',
        undefined,
        '装配攻方的技能'
      )
      // 命中值 = 10 + 敏捷 1 + 力量 8 = 19 → 1d20 只有 20 会未命中；重试上限 5 次（全未命中概率 1e-7）
      let strike = null
      for (let attempt = 0; attempt < 5; attempt += 1) {
        strike = await b31Ok(
          page,
          `/api/battles/${prepBattle.battleId}/actions`,
          'POST',
          {
            actionType: 'SKILL_DAMAGE',
            actorCampaignCharacterId: ccAttacker,
            targetCampaignCharacterId: b31.victimCampaignCharacterId,
            skillId: b31.skillId
          },
          '准备战斗里的技能伤害'
        )
        if (strike.isHit === 1 && strike.healthAfter <= 0) {
          break
        }
      }
      must(
        strike && strike.isHit === 1 && Number(strike.damageValue) > 0 && strike.healthAfter <= 0,
        `受伤 NPC 应被打到生命 ≤ 0（才能得到「不可战斗」）：实际 ${JSON.stringify(strike)}`
      )
      const charsAfterStrike = await b31Ok(
        page,
        `/api/campaigns/${b31.campaignId}/characters`,
        'GET',
        undefined,
        '读战役角色卡（打残后）'
      )
      const struckVictim = charsAfterStrike.find((r) => r.campaignCharacterId === b31.victimCampaignCharacterId)
      must(
        struckVictim?.combatStatus === 'UNFIGHTABLE',
        `被打到生命 ≤ 0 后战役角色卡的战斗状态应是 UNFIGHTABLE：实际 ${JSON.stringify(struckVictim)}`
      )
      await b31Ok(
        page,
        `/api/battles/${prepBattle.battleId}/finish`,
        'POST',
        { result: 'ABORTED' },
        '结束准备战斗（中止不结算经验）'
      )
      const victimHealthBefore = await b32Npc(npcVictimId)
      // （D95 镜像）「生命 ≤ 0」看战役副本：/board 的 healthPoint 才是战役内生效值；
      // 实际卡 `T_CHARACTER` 不再承载战役内扣血（契约 §72.4）。
      const victimMirrorBefore = await b75BoardRow(b31.campaignId, b31.victimCampaignCharacterId)
      must(
        Number(victimMirrorBefore.healthPoint) <= 0,
        `恢复可战斗之前，受伤 NPC 的战役内生命值应 ≤ 0：实际 ${victimMirrorBefore.healthPoint}`
      )
      void victimHealthBefore

      // ---------- ⑬ 店家界面「恢复可战斗」（入口在战役角色卡页；只对不可战斗的行出现） ----------
      await page.goto(`${BASE}/campaigns/${b31.campaignId}/characters`, { waitUntil: 'domcontentloaded' })
      const victimRow = page.locator('.el-table__row').filter({ hasText: B31_NPC_VICTIM }).first()
      await victimRow.waitFor({ state: 'visible', timeout: 15000 })
      const combatBefore = await b27WaitRowCellText(
        page,
        victimRow.locator('[data-testid="cc-combat-status"]'),
        '不可战斗'
      )
      must(combatBefore === '不可战斗', `打残后界面战斗状态应显示「不可战斗」（字典 CAMPAIGN_COMBAT_STATUS）：实际「${combatBefore}」`)
      await victimRow.locator('[data-testid="cc-restore-combat"]').click()
      const combatAfter = await b27WaitRowCellText(
        page,
        victimRow.locator('[data-testid="cc-combat-status"]'),
        '可战斗'
      )
      must(combatAfter === '可战斗', `恢复可战斗后界面战斗状态应显示「可战斗」：实际「${combatAfter}」`)
      const restoreHint = (await page.locator('[data-testid="cc-restore-hint"]').innerText()).trim()
      must(
        restoreHint.includes('恢复为可战斗') && restoreHint.includes('BATTLE_COMBAT_RESTORE'),
        `恢复可战斗应给出可见回执（含 §38.3 的操作日志名）：实际「${restoreHint}」`
      )
      const victimMirrorAfter = await b75BoardRow(b31.campaignId, b31.victimCampaignCharacterId)
      must(
        victimMirrorAfter.healthPoint === 1,
        `恢复可战斗应把 ≤ 0 的战役内生命值置 1（§38.3 / 契约 §72.4）：实际 ${victimMirrorAfter.healthPoint}`
      )

      // ---------- ⑭ 回桌面主持区，界面「结束战斗」→ 选「平」→ 结果中文 + endedAt + 经验提示 ----------
      await b52OpenHostPanel(b31.campaignId)
      // 准备战斗（已结束）比主战斗更晚创建 → 列表按 createdAt 倒序时它排第一；这里按状态「进行中」找主战斗
      const ongoingBattleRow = page
        .locator('[data-testid="board-host-table"] .el-table__row')
        .filter({ hasText: '进行中' })
        .first()
      await ongoingBattleRow.waitFor({ state: 'visible', timeout: 15000 })
      await ongoingBattleRow.locator('button').first().click()
      await page.waitForFunction(
        (id) => document.querySelector('[data-testid="board-host-detail"]')?.textContent?.includes(id),
        b31.battleId,
        { timeout: 15000 }
      )
      await page.locator('[data-testid="board-host-finish"]').click()
      const finishBox = page.locator('.el-message-box')
      await finishBox.waitFor({ state: 'visible', timeout: 15000 })
      // 默认必须是「中止」（契约 §38.3：缺省 / 为空 → ABORTED）
      const defaultChecked = await finishBox
        .locator('input.el-radio__original:checked')
        .first()
        .getAttribute('value')
      must(
        defaultChecked === 'ABORTED',
        `「结束战斗」对话框的默认结果必须是「中止」（§38.3）：实际选中 ${defaultChecked}`
      )
      await finishBox.locator('[data-testid="board-host-finish-DRAW"]').click()
      const pickedChecked = await finishBox.locator('input.el-radio__original:checked').first().getAttribute('value')
      must(pickedChecked === 'DRAW', `点了「平」之后选中的结果应是 DRAW：实际 ${pickedChecked}`)
      await finishBox.getByRole('button', { name: '确定' }).click()

      const resultText = await b27WaitRowCellText(page, page.locator('[data-testid="board-host-result"]'), '平')
      must(resultText === '平', `结束后详情的结果应显示中文「平」（字典 BATTLE_RESULT.DRAW）：实际「${resultText}」`)
      const endedAtText = (await page.locator('[data-testid="board-host-ended-at"]').innerText()).trim()
      must(
        endedAtText !== '' && endedAtText !== '—',
        `结束后详情应显示 endedAt（不是「—」）：实际「${endedAtText}」`
      )
      const expHint = page.locator('[data-testid="board-host-exp-hint"]')
      await expHint.waitFor({ state: 'visible', timeout: 15000 })
      const expHintText = (await expHint.innerText()).replace(/\s+/g, ' ').trim()
      must(
        expHintText.includes('已结算经验 2 人，共 20 点'),
        `结束后应显示「已结算经验 N 人，共 M 点」（平局：主 NPC + 玩家卡各 +10，共 20 点）：实际「${expHintText}」`
      )
      must(
        expHintText.includes(B31_PLAYER_CARD) && expHintText.includes('+10'),
        `经验提示里应能看到玩家卡 +10（§38.7）：实际「${expHintText}」`
      )
      // 结束后所有写操作必须禁用（§38.8：结束后详情只读）
      must(await page.locator('[data-testid="board-host-move-button"]').isDisabled(), '结束后「移动」必须禁用')
      must(await page.locator('[data-testid="board-host-next-round"]').isDisabled(), '结束后「下一回合」必须禁用')
      must(await page.locator('[data-testid="board-host-finish"]').isDisabled(), '结束后「结束战斗」必须禁用')
      must(await page.locator('[data-testid="board-host-apply-buff"]').isDisabled(), '结束后「施加增益」必须禁用')

      // ---------- ⑮ 经验补发（数量 + 原因）：主 NPC 已从结算拿到 10，再补 5 → 现在经验 15 ----------
      await page.goto(`${BASE}/campaigns/${b31.campaignId}/characters`, { waitUntil: 'domcontentloaded' })
      const mainCardRow = page.locator('.el-table__row').filter({ hasText: B31_NPC_MAIN }).first()
      await mainCardRow.waitFor({ state: 'visible', timeout: 15000 })
      await mainCardRow.locator('[data-testid="cc-exp-adjust"]').click()
      // 按标题文案定位弹窗（与既有判据一致：`data-testid` 挂在 `el-dialog` 上时不一定落到可见 DOM，
      // 所以弹窗一律用 `.el-dialog` + 标题文案找；弹窗里面的控件再用 `data-testid`）
      const expDialog = page.locator('.el-dialog').filter({ hasText: '经验补发' }).first()
      await expDialog.waitFor({ state: 'visible', timeout: 15000 })
      await typeInto(expDialog.locator('[data-testid="cc-exp-amount"] input'), '5')
      await expDialog.locator('[data-testid="cc-exp-reason"]').fill('批次31冒烟补发')
      await expDialog.locator('[data-testid="cc-exp-submit"]').click()
      await expDialog.waitFor({ state: 'hidden', timeout: 15000 })
      const expAdjustHint = page.locator('[data-testid="cc-exp-hint"]')
      await expAdjustHint.waitFor({ state: 'visible', timeout: 15000 })
      const expAdjustText = (await expAdjustHint.innerText()).replace(/\s+/g, ' ').trim()
      must(
        expAdjustText.includes('+5') && expAdjustText.includes('现在经验 15'),
        `经验补发后应显示「+5」与「现在经验 15」（结算 10 + 补发 5）：实际「${expAdjustText}」`
      )

      // ---------- ⑯ 玩家卡经验（同一场战斗）：接口真值，界面断言在第 58 条 ----------
      const playerCardAfter = await b31Ok(
        playerPage,
        `/api/characters/${b31.playerCardId}`,
        'GET',
        undefined,
        '玩家读自己的卡（结算后）'
      )
      must(
        playerCardAfter.exp === 10,
        `平局结算后玩家卡经验应是 10（§38.7：10 × 1.0 + 等级差 0）：实际 ${playerCardAfter.exp}`
      )

      const buffsProbe = await b31Ok(
        page,
        `/api/battles/${b31.battleId}/buffs`,
        'GET',
        undefined,
        '读主战斗增益列表'
      )
      must((buffsProbe ?? []).length === 1, `主战斗应有且仅有 1 条增益（被 40935 拒绝的那条不应落库）：实际 ${buffsProbe.length}`)

      await page.screenshot({ path: path.join(OUT, '57-battle-buffs-result-exp.png') })
      must(playerErrors.length === 0, `玩家准备数据这条链路不该有未捕获异常：${playerErrors.join(' | ')}`)
      const freshErrors = pageErrors.slice(before)
      must(freshErrors.length === 0, `店家战斗扩展这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
    } finally {
      await playerContext.close()
    }
  }
)

// ---------- 第 58 条（§38.8 玩家侧负控） ----------
await check(
  '批次31：玩家侧负控 —— 四个店家写端点 403/40300；玩家可读战斗详情（result=平）与增益列表；「我的角色卡」可见经验 +10（§38.3 / §38.8 / D42）',
  async () => {
    const before = pageErrors.length
    must(!!b31.battleId, '第 57 条应先建好主战斗（battleId 为空说明上一条没跑到）')
    must(!!b31.playerCardId, '第 57 条应先建好玩家卡（与第 58 条必须是同一张卡）')

    const playerContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const playerPage = await playerContext.newPage()
    const playerErrors = []
    playerPage.on('pageerror', (e) => playerErrors.push(e.message))
    try {
      await loginOn(playerPage, PLAYER_USER, PLAYER_USER_PASSWORD)

      // ---------- ① 玩家调店家写端点：一律 403 / 40300（Controller 的 Roles.SHOP_OR_ADMIN 先挡） ----------
      const deniedBuff = await apiProbe(playerPage, `/api/battles/${b31.battleId}/buffs`, 'POST', {
        targetCampaignCharacterId: b31.playerCampaignCharacterId,
        attrCode: 'STRENGTH',
        modifierValue: 1,
        sourceType: 'SKILL',
        sourceId: b31.skillId,
        remainingRounds: 1
      })
      must(
        deniedBuff.status === 403 && deniedBuff.body?.code === 40300,
        `玩家施加增益应被拒 403/40300（§38.3）：实际 ${deniedBuff.status}/${JSON.stringify(deniedBuff.body)}`
      )
      const deniedLeave = await apiProbe(
        playerPage,
        `/api/battles/${b31.battleId}/participants/${b31.playerParticipantId}/leave`,
        'POST'
      )
      must(
        deniedLeave.status === 403 && deniedLeave.body?.code === 40300,
        `玩家让参战者中途退出应被拒 403/40300（§38.3）：实际 ${deniedLeave.status}/${JSON.stringify(deniedLeave.body)}`
      )
      const deniedRestore = await apiProbe(
        playerPage,
        `/api/campaigns/${b31.campaignId}/characters/${b31.victimCampaignCharacterId}/restore-combat`,
        'POST'
      )
      must(
        deniedRestore.status === 403 && deniedRestore.body?.code === 40300,
        `玩家恢复可战斗应被拒 403/40300（§38.3）：实际 ${deniedRestore.status}/${JSON.stringify(deniedRestore.body)}`
      )
      const deniedFinish = await apiProbe(playerPage, `/api/battles/${b31.battleId}/finish`, 'POST', { result: 'DRAW' })
      must(
        deniedFinish.status === 403 && deniedFinish.body?.code === 40300,
        `玩家结束战斗应被拒 403/40300（§38.3）：实际 ${deniedFinish.status}/${JSON.stringify(deniedFinish.body)}`
      )

      // ---------- ② 玩家可读战斗详情（含 result）与增益列表（读端点只要求登录 + 战役可见性） ----------
      const detailRead = await apiProbe(playerPage, `/api/battles/${b31.battleId}`, 'GET')
      must(
        detailRead.status === 200 && detailRead.body?.code === 0,
        `玩家读战斗详情应成功（同战役在团成员可见）：${detailRead.status}/${JSON.stringify(detailRead.body)}`
      )
      must(
        detailRead.body.data.status === 'FINISHED' && detailRead.body.data.result === 'DRAW',
        `玩家读到的战斗应是 FINISHED / result=DRAW（第 57 条结束选「平」）：实际 ${JSON.stringify({
          status: detailRead.body.data.status,
          result: detailRead.body.data.result
        })}`
      )
      const buffsRead = await apiProbe(playerPage, `/api/battles/${b31.battleId}/buffs`, 'GET')
      must(
        buffsRead.status === 200 && buffsRead.body?.code === 0 && (buffsRead.body.data ?? []).length >= 1,
        `玩家读增益列表应成功且至少 1 条（§38.3「战斗可见者」可读）：${buffsRead.status}/${JSON.stringify(buffsRead.body)}`
      )
      const playerVisibleBuff =
        (buffsRead.body.data ?? []).find((b) => b.campaignCharacterId === b31.mainCampaignCharacterId) ??
        buffsRead.body.data[0]
      must(
        playerVisibleBuff.attrCode === 'STRENGTH' &&
          playerVisibleBuff.modifierValue === 2 &&
          playerVisibleBuff.remainingRounds === 3,
        `玩家读到的增益应回显第 57 条施加的那条（力量 +2、剩余 3 回合）：实际 ${JSON.stringify(playerVisibleBuff)}`
      )

      // ---------- ③ 「我的角色卡」可见经验 +10（与第 57 条同一场战斗、同一张卡） ----------
      await playerPage.goto(`${BASE}/my-characters`, { waitUntil: 'domcontentloaded' })
      const cardRow = playerPage.locator('.el-table__row').filter({ hasText: B31_PLAYER_CARD }).first()
      await cardRow.waitFor({ state: 'visible', timeout: 15000 })
      const expCell = await b27WaitRowCellText(
        playerPage,
        cardRow.locator('[data-testid="my-card-exp"]'),
        String(b31.playerCardExp)
      )
      must(
        expCell === String(b31.playerCardExp),
        `「我的角色卡」的经验列应显示 ${b31.playerCardExp}（§38.7 平局结算 +10）：实际「${expCell}」`
      )
      // 详情抽屉里也要能看到同一条经验（列表与详情两个读口子）
      await cardRow.locator('button', { hasText: '详情' }).first().click()
      const detailDrawer = playerPage.locator('.el-drawer').filter({ hasText: '角色卡详情' }).first()
      await detailDrawer.waitFor({ state: 'visible', timeout: 15000 })
      const detailExp = await b27WaitRowCellText(
        playerPage,
        detailDrawer.locator('[data-testid="my-card-detail-exp"]'),
        String(b31.playerCardExp)
      )
      must(
        detailExp === String(b31.playerCardExp),
        `角色卡详情里的经验也应显示 ${b31.playerCardExp}：实际「${detailExp}」`
      )

      await playerPage.screenshot({ path: path.join(OUT, '58-player-battle-negative.png') })
      must(playerErrors.length === 0, `玩家侧战斗负控这条链路不该有未捕获异常：${playerErrors.join(' | ')}`)
      const freshErrors = pageErrors.slice(before)
      must(freshErrors.length === 0, `玩家侧负控这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
    } finally {
      await playerContext.close()
    }
  }
)

// =====================================================================================
// （契约 §39 · D53 物品使用 / 技能施放）：战斗内行动 + 战斗外使用施放 + 负控（第 59–60 条）
//
// 覆盖范围（§39.7）：
//   59（战斗内）：管理员**经界面**建消耗品（治疗量 10）与技能（效果「力量 +1」、增益 2 回合、
//     消耗 2 职业点）→ 店家给 NPC 卡发物品、装配技能 → 建战斗（攻 / 受两名 NPC）→
//     把受方打到 HP ≤ 0（不可战斗）→ 攻方**使用物品**救受方（HP 0 → 10、状态回「可战斗」、
//     行动记录含「使用物品」并显示物品名）→ 攻方**施放技能**（目标受方）→ 增益列表出现该技能
//     2 回合的「力量 +1」、攻方职业点 −2、行动记录含「施放技能」。
//   60（战斗外 + 负控）：同一张受方 NPC **战斗外**再使用一次消耗品（HP 10 → 20、数量 −1）→
//     战斗外施放技能（职业点再 −2、提示无战斗效果）→ 负控：玩家调该战斗 actions 端点 → 403/40300；
//     使用非消耗品 → 40018；点数不足 → 40937（先把点数扣光，再在战斗页点「施放技能」看可见错误条）。
//
// 判据纪律与既有 58 条一致：真浏览器点击 + 接口真值双证据；失败信息带实测值；
// 名字都带 `RUN`，重跑不撞名。
//
// ⚠️ §39.7 的「HP 0 → 10 / 10 → 20」要求**生命上限 ≥ 20**，而建卡规则是「生命上限 = 体质」且
// 自由分配点固定 10 点（契约 §25.2 / §25.3）——所以这里**管理员自建两个种族**（前置数据构造，
// 不改任何校验口径）：攻方种族力量族值 50（建卡后力量 60 → 伤害 = 60 + 0 − 受方体质 20 − 0 = 40），
// 受方种族体质族值 10（建卡后体质 20 → 生命上限 20）。两个种族名都带 `RUN`，不污染演示种族。
// =====================================================================================

const B32_SCENARIO_NAME = `批次32冒烟剧本-${RUN}`
const B32_CHAPTER_NAME = `批次32冒烟章节-${RUN}`
const B32_MAP_NAME = `批次32冒烟地图-${RUN}`
const B32_CAMPAIGN_NAME = `批次32冒烟战役-${RUN}`
const B32_RACE_ATTACKER = `批次32攻种族-${RUN}`
const B32_RACE_VICTIM = `批次32受种族-${RUN}`
const B32_NPC_ATTACKER = `批次32冒烟攻方-${RUN}`
const B32_NPC_VICTIM = `批次32冒烟受方-${RUN}`
const B32_ITEM_NAME = `批次32治疗药-${RUN}`
const B32_MATERIAL_NAME = `批次32材料-${RUN}`
const B32_BACKPACK_NAME = `批次32背包-${RUN}`
const B32_SKILL_NAME = `批次32增益技-${RUN}`

/** 第 59 / 60 条共享的本轮对象（同一场战斗、同一批卡 / 定义）。 */
const b32 = {
  campaignId: '',
  mapId: '',
  battleId: '',
  attackerId: '',
  victimId: '',
  ccAttacker: '',
  ccVictim: '',
  itemId: '',
  skillId: '',
  /** 本轮自建的两个种族（攻方力量族值 50 / 受方体质族值 10）。 */
  raceAttackerId: '',
  raceVictimId: '',
  /** 攻方的角色技能行 ID（战斗外施放端点收 `characterSkillId`）。 */
  attackerSkillRowId: '',
  backpackDefId: '',
  materialDefId: '',
  attackerMaterialRowId: ''
}

/** ：管理员建一个种族并整体替换五项族值（`PUT /api/race-attrs/{raceId}`）。 */
async function b32CreateRace(adminPage, raceName, attrs) {
  const race = await b31Ok(
    adminPage,
    '/api/races',
    'POST',
    { raceName, raceDesc: '批次32冒烟前置数据（用于把生命上限做到 20）' },
    `建种族「${raceName}」`
  )
  const put = await apiProbe(adminPage, `/api/race-attrs/${race.raceId}`, 'PUT', attrs)
  must(
    put.status === 200 && put.body?.code === 0,
    `设置种族「${raceName}」五项族值失败（§25.5 端点）：${put.status}/${JSON.stringify(put.body)}`
  )
  return race.raceId
}

/** ：管理员经 API 建一条物品定义，返回 `itemId`。 */
async function b32CreateItem(adminPage, body) {
  const item = await b31Ok(adminPage, '/api/items', 'POST', body, `建物品「${body.itemName}」`)
  return item.itemId
}

/** ：店家建一张带种族的 NPC 卡并启用，返回 `characterId`。 */
async function b32CreateNpc(name, raceId, numbers) {
  const created = await b31Ok(
    page,
    '/api/npc-characters',
    'POST',
    // （契约 §63.4）：`gender` 也必填了；调用方给的 `raceId` 在后，覆盖默认值
    { characterName: name, ...(await cardRequiredFields(page)), raceId, ...numbers },
    `建 NPC「${name}」`
  )
  await b31Ok(page, `/api/npc-characters/${created.characterId}/enable`, 'POST', undefined, `启用 NPC「${name}」`)
  return created.characterId
}

/**
 * ：给一张 NPC 卡装备一个背包（没有背包时加散放物品会被拒 `40013`），
 * 之后才能发消耗品 / 材料。
 */
async function b32EquipBackpack(characterId, backpackDefId) {
  const row = await b31Ok(
    page,
    `/api/characters/${characterId}/items`,
    'POST',
    { itemId: backpackDefId, quantity: 1 },
    '给 NPC 卡加背包'
  )
  await b31Ok(
    page,
    `/api/characters/${characterId}/items/${row.characterItemId}/equip`,
    'POST',
    { equipSlot: 'BACKPACK' },
    '装备背包'
  )
}

/** ：给角色卡发物品，返回新行（可堆叠物品合并到同一行）。 */
async function b32AddItem(characterId, itemId, quantity) {
  return b31Ok(
    page,
    `/api/characters/${characterId}/items`,
    'POST',
    { itemId, quantity },
    `给「${characterId}」发物品「${itemId}」×${quantity}`
  )
}

/** ：读角色卡持有物品行（只含 HELD）。 */
async function b32ItemsOf(characterId) {
  const view = await b31Ok(page, `/api/characters/${characterId}/items`, 'GET', undefined, '读角色持有物品')
  return view?.items ?? []
}

/** ：读 NPC 卡（拿 `healthPoint` / `professionPoint` 等真值）。 */
async function b32Npc(npcId) {
  return b31Ok(page, `/api/npc-characters/${npcId}`, 'GET', undefined, '读 NPC 卡')
}

/** ：读某张卡在本战役里的行（拿 `combatStatus` 真值）。 */
async function b32CampaignCharacter(campaignId, campaignCharacterId) {
  const rows = await b31Ok(page, `/api/campaigns/${campaignId}/characters`, 'GET', undefined, '读战役角色卡')
  return (rows ?? []).find((r) => r.campaignCharacterId === campaignCharacterId) ?? null
}

/**
 * （D95 镜像）战役内 NPC 的**生效数值**从 `/board` 读（镜像副本），不再从实际角色卡读——
 * 镜像建成后 `T_CHARACTER` 不再承载战役内的扣血 / 体力 / 经验变化（契约 §72.4）。
 */
async function b75BoardRow(campaignId, campaignCharacterId) {
  const board = await b31Ok(page, `/api/campaigns/${campaignId}/board`, 'GET', undefined, '读战役桌面')
  const row = (board?.characters ?? []).find((c) => c.campaignCharacterId === campaignCharacterId)
  must(!!row, `/board 应含角色行 ${campaignCharacterId}：${JSON.stringify(board?.characters)}`)
  return row
}

/** ：给角色卡授予并装配一个技能，返回角色技能行 ID（战斗外施放端点收它）。 */
async function b32EquipSkill(characterId, skillId) {
  await b31Ok(page, `/api/characters/${characterId}/skills`, 'POST', { skillId }, '授予技能')
  const abilities = await b31Ok(page, `/api/characters/${characterId}/abilities`, 'GET', undefined, '读能力清单')
  const row = (abilities?.skills ?? []).find((s) => s.skillId === skillId)
  must(!!row?.characterSkillId, `能力清单里应能看到刚授予的技能：${JSON.stringify(abilities?.skills)}`)
  await b31Ok(
    page,
    `/api/characters/${characterId}/skills/${row.characterSkillId}/equip`,
    'POST',
    undefined,
    '装配技能'
  )
  return row.characterSkillId
}

/**
 * ：管理员**经界面**新建消耗品（走一遍「治疗量」字段，§39.2 / §39.7）。
 *
 * 同时验前端镜像校验：没选类型时治疗量输入禁用；选「消耗品」后变可填。
 * 断言三层：列表「治疗量」列回显 / 重开编辑回显 / `GET /api/items` 的 `healAmount` 真值。
 */
async function b32CreateConsumableViaUi(adminPage, itemName, healAmount, reviveEffect = 0) {
  await adminPage.goto(`${BASE}/items`, { waitUntil: 'domcontentloaded' })
  await adminPage.locator('[data-testid="item-create-button"]').waitFor({ state: 'visible', timeout: 15000 })
  await adminPage.locator('[data-testid="item-create-button"]').click()
  const dialog = adminPage.locator('.el-dialog').filter({ hasText: '新建物品' }).first()
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  await dialog.locator('[data-testid="item-name-input"]').fill(itemName)

  // 没选类型（或非消耗品）时治疗量必须禁用（契约 §39.2「仅消耗品可 > 0」的前端镜像）
  const healInput = dialog.locator('[data-testid="item-heal-amount-input"] input')
  await healInput.waitFor({ state: 'visible', timeout: 15000 })
  must(await healInput.isDisabled(), '没选类型时「治疗量」输入必须是禁用状态（只有消耗品可填）')

  await pickSelectByText(adminPage, dialog.locator('[data-testid="item-type-select"]'), '消耗品')
  await b29WaitEnabled(adminPage, healInput, '消耗品类型下的「治疗量」输入（选了消耗品后应变为可填）')
  await typeInto(healInput, String(healAmount))
  // 可堆叠（数量要能 −1 且行仍是 HELD，便于第 60 条断言数量）
  await dialog.locator('[data-testid="item-stackable-switch"]').click()
  // 契约 §75.2 / 业务规则 §32 R4：生命值归 0 的目标只可被「拥有复活效果」的物品加血，
  // 所以「用物品把 0 血的人救回来」这类判据的物品必须开这一开关（缺省关 = 只能给活人治疗）。
  if (reviveEffect === 1) {
    await dialog.locator('[data-testid="item-form-revive-effect"]').click()
  }
  await dialog.locator('[data-testid="item-submit"]').click()
  await dialog.waitFor({ state: 'hidden', timeout: 15000 })
  await waitForRowText(adminPage, itemName)

  const row = adminPage.locator('[data-testid="item-table"] .el-table__row').filter({ hasText: itemName }).first()
  const healCell = ((await row.locator('[data-testid="item-heal-amount"]').innerText()) ?? '').trim()
  must(
    healCell === String(healAmount),
    `物品列表的「治疗量」列应回显 ${healAmount}（§39.2 / §39.7）：实际「${healCell}」`
  )

  // 重开编辑：表单要回显治疗量（回显走 GET，不是拿提交前的 DOM 当证据）
  await row.locator('[data-testid="item-edit"]').click()
  const editDialog = adminPage.locator('.el-dialog').filter({ hasText: '编辑物品' }).first()
  await editDialog.waitFor({ state: 'visible', timeout: 15000 })
  const echoedHeal = await editDialog.locator('[data-testid="item-heal-amount-input"] input').inputValue()
  must(
    echoedHeal === String(healAmount),
    `重开编辑弹窗应回显治疗量 ${healAmount}（GET /api/items/{id}）：实际「${echoedHeal}」`
  )
  await editDialog.getByRole('button', { name: '取消' }).click()
  await editDialog.waitFor({ state: 'hidden', timeout: 15000 })

  const listProbe = await apiProbe(adminPage, '/api/items', 'GET')
  const def = (listProbe.body?.data ?? []).find((it) => it.itemName === itemName)
  must(
    !!def?.itemId &&
      def.itemType === 'CONSUMABLE' &&
      def.healAmount === healAmount &&
      def.stackable === 1 &&
      // 契约 §75.2：复活效果随界面开关落库（缺省 0；本条判据救人要求 1）
      (def.reviveEffect ?? 0) === reviveEffect,
    `消耗品落库应是 type=CONSUMABLE / healAmount=${healAmount} / stackable=1 / reviveEffect=${reviveEffect}：实际 ${JSON.stringify(def)}`
  )
  return def.itemId
}

/**
 * ：管理员**经界面**新建技能（走一遍「增益回合」字段 + 效果行，§39.2 / §39.7）。
 *
 * 目标技能：类型「主动」/ 等级 1 / 消耗「职业点」2 / 增益 2 回合 / 效果「力量 +1」。
 * 断言：列表「增益回合」列回显 / 重开编辑回显 / `GET /api/skills` 的 `buffDurationRounds` 真值。
 */
async function b32CreateSkillViaUi(adminPage, skillName, buffRounds, costAmount) {
  // 接口契约 §68.9：技能已提级为独立路由 `/skills`
  await openSkillPage(adminPage)
  await adminPage.locator('[data-testid="skill-create-button"]').click()
  const dialog = adminPage.locator('.el-dialog').filter({ hasText: '新建技能' }).first()
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  await dialog.locator('[data-testid="skill-form-name"]').fill(skillName)
  await pickSelectByText(adminPage, dialog.locator('[data-testid="skill-form-type"]'), '主动')
  await typeInto(dialog.locator('[data-testid="skill-form-level"] input'), '1')
  // 消耗点类型与数量有先后依赖（§36.4）：先选类型，数量输入才可填
  await pickSelectByText(adminPage, dialog.locator('[data-testid="skill-form-cost-type"]'), '职业点')
  const costInput = dialog.locator('[data-testid="skill-form-cost-amount"] input')
  await b29WaitEnabled(adminPage, costInput, '消耗数量输入（选了「职业点」后应可填）')
  await typeInto(costInput, String(costAmount))
  // （§39.2）：增益持续回合 0~99
  await typeInto(dialog.locator('[data-testid="skill-form-buff-rounds"] input'), String(buffRounds))
  // 可施放效果行：力量 +1
  await dialog.locator('[data-testid="skill-effect-add"]').click()
  await pickSelectByText(adminPage, dialog.locator('[data-testid="skill-effect-attr"]').first(), '力量')
  await typeInto(dialog.locator('[data-testid="skill-effect-value"] input').first(), '1')
  await dialog.locator('[data-testid="skill-submit"]').click()
  await dialog.waitFor({ state: 'hidden', timeout: 15000 })
  await waitForRowText(adminPage, skillName)

  const row = b29Row(adminPage, 'skill-table', skillName)
  const roundsCell = ((await row.locator('[data-testid="skill-row-buff-rounds"]').innerText()) ?? '').trim()
  must(
    roundsCell === String(buffRounds),
    `技能列表的「增益回合」列应回显 ${buffRounds}（§39.2 / §39.7）：实际「${roundsCell}」`
  )

  // 重开编辑：回显走 GET
  await row.locator('[data-testid="skill-edit"]').click()
  const editDialog = adminPage.locator('.el-dialog').filter({ hasText: '编辑技能' }).first()
  await editDialog.waitFor({ state: 'visible', timeout: 15000 })
  const echoedRounds = await editDialog.locator('[data-testid="skill-form-buff-rounds"] input').inputValue()
  must(
    echoedRounds === String(buffRounds),
    `重开编辑弹窗应回显增益回合 ${buffRounds}（GET /api/skills/{id}）：实际「${echoedRounds}」`
  )
  await editDialog.getByRole('button', { name: '取消' }).click()
  await editDialog.waitFor({ state: 'hidden', timeout: 15000 })

  const listProbe = await apiProbe(adminPage, '/api/skills', 'GET')
  const def = (listProbe.body?.data ?? []).find((s) => s.skillName === skillName)
  must(
    !!def?.skillId &&
      def.skillType === 'ACTIVE' &&
      def.costPointType === 'PROFESSION' &&
      def.costAmount === costAmount &&
      def.buffDurationRounds === buffRounds &&
      (def.effects ?? []).some((e) => e.attrCode === 'STRENGTH' && e.numValue === 1),
    `技能落库应是 ACTIVE / PROFESSION×${costAmount} / buffDurationRounds=${buffRounds} / 效果 STRENGTH+1：实际 ${JSON.stringify(
      def
    )}`
  )
  return def.skillId
}

/** ：进战役桌面 → 打开主持区 → 选中本轮唯一那场战斗（等详情真的回显 battleId）。 */
async function b32OpenBattlePage() {
  await b52OpenHostPanel(b32.campaignId)
  await page.locator('[data-testid="board-host-table"] .el-table__row').first().waitFor({ state: 'visible', timeout: 15000 })
  await page.locator('[data-testid="board-host-table"] .el-table__row').first().locator('button').first().click()
  await page.waitForFunction(
    (id) => document.querySelector('[data-testid="board-host-detail"]')?.textContent?.includes(id),
    b32.battleId,
    { timeout: 15000 }
  )
}

/** ：等「本次行动结果」里某个 `el-descriptions` 标签变成期望值（异步行 / 重读会晚一拍）。 */
async function b32WaitDescription(label, expected, timeout = 15000) {
  const deadline = Date.now() + timeout
  let actual = ''
  while (Date.now() < deadline) {
    actual = (await descriptionsValue(page, label)) ?? ''
    if (actual === expected) {
      return actual
    }
    await page.waitForTimeout(120)
  }
  return actual
}

/** ：等页面里某个 `el-select`（按 data-testid）从 disabled 变成可操作（异步候选列表读回来才算数）。 */
async function b32WaitSelectEnabled(testId, label, timeout = 15000) {
  const deadline = Date.now() + timeout
  while (Date.now() < deadline) {
    const disabled = await page.evaluate(
      (id) => document.querySelector(`[data-testid="${id}"]`)?.classList.contains('is-disabled') ?? true,
      testId
    )
    if (disabled === false) {
      return
    }
    await page.waitForTimeout(100)
  }
  throw new Error(`${label}：等了 ${timeout}ms 仍不是可操作状态（候选列表没读回来？）`)
}

// ---------- 第 59 条（§39.7 战斗内：使用物品救人 + 施放技能挂增益） ----------
await check(
  '批次32：管理员界面建消耗品（治疗量 10、复活效果开——0 血只能被复活效果物品加血，业务规则 §32 R4）/技能（力量+1、2 回合、职业点 2）→ 发物品+装配 → 战斗页使用物品救人（HP 0→10、回可战斗）+ 施放技能（增益 2 回合、职业点 −2、行动记录）（§39.2 / §39.4 / §39.5 / §39.7 / D53）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 管理员：界面建消耗品与技能（治疗量 / 增益回合表单）+ API 建两个种族与非消耗品 ----------
    const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const adminPage = await adminContext.newPage()
    const adminErrors = []
    adminPage.on('pageerror', (e) => adminErrors.push(e.message))
    try {
      await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      // 契约 §75.2 / 业务规则 §32 R4：本条的判据是「用物品把生命 ≤ 0 的受方救回来」，
      // 所以这张消耗品必须带复活效果（reviveEffect = 1）；普通消耗品给 0 血目标加血会被拦住。
      b32.itemId = await b32CreateConsumableViaUi(adminPage, B32_ITEM_NAME, 10, 1)
      b32.skillId = await b32CreateSkillViaUi(adminPage, B32_SKILL_NAME, 2, 2)
      b32.backpackDefId = await b32CreateItem(adminPage, {
        itemName: B32_BACKPACK_NAME,
        itemType: 'BACKPACK',
        armorPart: null,
        volume: 0,
        capacity: 20,
        itemDesc: null,
        effectDesc: null,
        healAmount: 0,
        stackable: 0,
        isCurrency: 0,
        effects: []
      })
      b32.materialDefId = await b32CreateItem(adminPage, {
        itemName: B32_MATERIAL_NAME,
        itemType: 'MATERIAL',
        armorPart: null,
        volume: 0,
        capacity: null,
        itemDesc: null,
        effectDesc: null,
        healAmount: 0,
        stackable: 1,
        isCurrency: 0,
        effects: []
      })
      // 两个种族：攻方力量族值 50、受方体质族值 10（见本段开头的说明）
      b32.raceAttackerId = await b32CreateRace(adminPage, B32_RACE_ATTACKER, {
        strength: 50,
        constitution: 10,
        spirit: 0,
        agility: 0,
        charm: 0
      })
      b32.raceVictimId = await b32CreateRace(adminPage, B32_RACE_VICTIM, {
        strength: 0,
        constitution: 10,
        spirit: 0,
        agility: 0,
        charm: 0
      })
    } finally {
      await adminContext.close()
    }
    must(!!b32.itemId && !!b32.skillId, '管理员准备消耗品 / 技能定义失败（§39.7 第 59 条的前置）')

    // ---------- ② 本轮自建 剧本 / 章节 / 战役 / 地图（3×4，全默认可通行） ----------
    const fresh = await b26CreateScenarioCampaignMap({
      scenarioName: B32_SCENARIO_NAME,
      chapterName: B32_CHAPTER_NAME,
      campaignName: B32_CAMPAIGN_NAME,
      mapName: B32_MAP_NAME,
      rowCount: 3,
      colCount: 4
    })
    must(!!fresh.campaignId && !!fresh.mapId, `本轮战役 / 地图应已建好：${JSON.stringify(fresh)}`)
    b32.campaignId = fresh.campaignId
    b32.mapId = fresh.mapId

    // ---------- ③ 两张 NPC：攻方力量 60（种族 50 + 分配 10）、受方体质 20（种族 10 + 分配 10） ----------
    b32.attackerId = await b32CreateNpc(B32_NPC_ATTACKER, b32.raceAttackerId, {
      strength: 60,
      constitution: 10,
      spirit: 0,
      agility: 0,
      charm: 0
    })
    b32.victimId = await b32CreateNpc(B32_NPC_VICTIM, b32.raceVictimId, {
      strength: 0,
      constitution: 20,
      spirit: 0,
      agility: 0,
      charm: 0
    })
    const victimCard = await b32Npc(b32.victimId)
    must(
      victimCard.maxHealthPoint === 20 && victimCard.healthPoint === 20,
      `受方 NPC 的生命上限 / 当前生命应为 20（§39.7 的 0→10→20 需要上限 ≥ 20）：实际 ${JSON.stringify({
        maxHealthPoint: victimCard.maxHealthPoint,
        healthPoint: victimCard.healthPoint
      })}`
    )

    // ---------- ④ 放卡 + 发物品（攻方 1 件、受方 2 件）+ 非消耗品 + 装配技能 ----------
    b32.ccAttacker = await b31PlaceCard(page, b32.campaignId, b32.attackerId, '攻方 NPC')
    b32.ccVictim = await b31PlaceCard(page, b32.campaignId, b32.victimId, '受方 NPC')

    await b32EquipBackpack(b32.attackerId, b32.backpackDefId)
    await b32EquipBackpack(b32.victimId, b32.backpackDefId)
    await b32AddItem(b32.attackerId, b32.itemId, 1)
    await b32AddItem(b32.victimId, b32.itemId, 2)
    const materialRow = await b32AddItem(b32.attackerId, b32.materialDefId, 1)
    b32.attackerMaterialRowId = materialRow.characterItemId
    b32.attackerSkillRowId = await b32EquipSkill(b32.attackerId, b32.skillId)
    must(!!b32.attackerSkillRowId, '攻方技能装配失败（技能施放的前置）')

    // ---------- ⑤ 建战斗（同一张地图，先用界面建主战斗的话更贴近真人操作；这里用端点造同一条数据） ----------
    const battle = await b31Ok(
      page,
      `/api/campaigns/${b32.campaignId}/battles`,
      'POST',
      { mapId: b32.mapId },
      '建战斗'
    )
    b32.battleId = battle.battleId
    await b31Ok(page, `/api/battles/${b32.battleId}/participants`, 'POST', { campaignCharacterId: b32.ccAttacker }, '加攻方参战')
    await b31Ok(page, `/api/battles/${b32.battleId}/participants`, 'POST', { campaignCharacterId: b32.ccVictim }, '加受方参战')

    // ---------- ⑥ 先把受方打到 HP ≤ 0（技能伤害；重试上限 5 次，命中值 = 10+60 = 70，几乎必中） ----------
    let strike = null
    for (let attempt = 0; attempt < 5; attempt += 1) {
      strike = await b31Ok(
        page,
        `/api/battles/${b32.battleId}/actions`,
        'POST',
        {
          actionType: 'SKILL_DAMAGE',
          actorCampaignCharacterId: b32.ccAttacker,
          targetCampaignCharacterId: b32.ccVictim,
          skillId: b32.skillId
        },
        '把受方打到生命 ≤ 0'
      )
      if (strike.isHit === 1 && strike.healthAfter !== null && strike.healthAfter <= 0) {
        break
      }
    }
    must(
      strike && strike.isHit === 1 && Number(strike.healthAfter) <= 0,
      `受方应被打到生命 ≤ 0（才能得到「不可战斗」）：实际 ${JSON.stringify(strike)}`
    )
    const victimStruck = await b32CampaignCharacter(b32.campaignId, b32.ccVictim)
    must(
      victimStruck?.combatStatus === 'UNFIGHTABLE',
      `受方被打到生命 ≤ 0 后战役角色卡的战斗状态应是 UNFIGHTABLE：实际 ${JSON.stringify(victimStruck)}`
    )

    // ---------- ⑦ 下一回合：回满职业点（新卡职业点为 NULL，施放技能前必须先有 10 点） ----------
    await b31Ok(page, `/api/battles/${b32.battleId}/rounds/next`, 'POST', undefined, '进入下一回合（回满职业点）')
    // （D95 镜像）职业点回满写的是战役副本 → 从 /board 读生效值
    const attackerMirror = await b75BoardRow(b32.campaignId, b32.ccAttacker)
    must(
      attackerMirror.professionPoint === 10,
      `回满后攻方战役内职业点应是 10（等级 1 × 10，§3.5 / 契约 §72.4）：实际 ${attackerMirror.professionPoint}`
    )

    // ---------- ⑧ 战斗页：使用物品（攻方 → 受方），断言响应 + 可见回执 + 行动记录 + 接口真值 ----------
    await b32OpenBattlePage()
    const itemActorSelect = page.locator('[data-testid="board-host-item-actor"]')
    await pickSelectByText(page, itemActorSelect, B32_NPC_ATTACKER)
    await b32WaitSelectEnabled('board-host-item-select', '使用物品的物品下拉（行动者持有物品读回来后才可用）')
    const itemSelect = page.locator('[data-testid="board-host-item-select"]')
    await b27ReadSelectOptions(page, itemSelect, (texts) => texts.some((t) => t.includes(B32_ITEM_NAME)))
    await pickSelectByText(page, itemSelect, B32_ITEM_NAME)
    await pickSelectByText(page, page.locator('[data-testid="board-host-item-target"]'), B32_NPC_VICTIM)
    const healTipLocator = page.locator('[data-testid="board-host-item-heal"]')
    await healTipLocator.waitFor({ state: 'visible', timeout: 15000 })
    const healTip = (await healTipLocator.innerText()).replace(/\s+/g, ' ').trim()
    must(
      healTip.includes('治疗量') && healTip.includes('10'),
      `「使用物品」表单应显示治疗量 10（§39.7）：实际「${healTip}」`
    )

    const itemUseRespPromise = page.waitForResponse(
      (r) => r.request().method() === 'POST' && /\/api\/(campaigns|battles)\/[^/]+\/actions$/.test(new URL(r.url()).pathname)
    )
    await page.locator('[data-testid="board-host-item-use"]').click()
    const itemUseResp = await itemUseRespPromise
    const itemUseBody = await itemUseResp.json()
    must(
      itemUseResp.status() === 200 && itemUseBody?.code === 0 && itemUseBody?.data?.actionType === 'ITEM_USE',
      `战斗内使用物品应成功且返回 actionType=ITEM_USE（§39.3）：实际 ${itemUseResp.status()}/${JSON.stringify(
        itemUseBody
      )}`
    )
    must(
      itemUseBody.data.itemId === b32.itemId,
      `行动结果应回显物品 ID（BattleActionView.itemId，§39.3）：实际 ${JSON.stringify(itemUseBody.data.itemId)}`
    )
    must(
      Number(itemUseBody.data.healthBefore) <= 0 && Number(itemUseBody.data.healthAfter) === 10,
      `受方治疗前后生命值应是「≤ 0 → 10」（§39.4 / §39.7）：实际 ${JSON.stringify({
        healthBefore: itemUseBody.data.healthBefore,
        healthAfter: itemUseBody.data.healthAfter
      })}`
    )
    const itemHint = page.locator('[data-testid="board-host-item-hint"]')
    await itemHint.waitFor({ state: 'visible', timeout: 15000 })
    const itemHintText = (await itemHint.innerText()).replace(/\s+/g, ' ').trim()
    must(
      itemHintText.includes('已使用') && itemHintText.includes('→ 10') && itemHintText.includes('消耗 1 件'),
      `战斗内使用物品应有可见回执（治疗结果 + 消耗 1 件，§39.7）：实际「${itemHintText}」`
    )
    const actionTypeAfterItem = await b32WaitDescription('行动类型', '使用物品')
    must(
      actionTypeAfterItem === '使用物品',
      `行动记录的类型应显示字典中文「使用物品」（§39.7）：实际「${actionTypeAfterItem}」`
    )
    const itemNameAfterItem = await b32WaitDescription('物品名', B32_ITEM_NAME)
    must(
      itemNameAfterItem === B32_ITEM_NAME,
      `行动记录应显示 itemId 对应的物品名「${B32_ITEM_NAME}」（§39.7）：实际「${itemNameAfterItem}」`
    )
    const healthAfterShown = await b32WaitDescription('生命值(后)', '10')
    must(healthAfterShown === '10', `行动记录的生命值(后) 应显示 10（§39.3）：实际「${healthAfterShown}」`)

    // （D95 镜像）战斗内治疗落**战役副本**：副本 10、实际卡保持战斗前满值 20（未被战役改动）
    const victimMirrorAfterItem = await b75BoardRow(b32.campaignId, b32.ccVictim)
    must(
      victimMirrorAfterItem.healthPoint === 10,
      `战斗内治疗后受方**战役副本**生命值应是 10（§39.4 第 4 条 / 契约 §72.4）：实际 ${victimMirrorAfterItem.healthPoint}`
    )
    const victimActualAfterItem = await b32Npc(b32.victimId)
    must(
      victimActualAfterItem.healthPoint === 20,
      `实际卡不得被战斗内治疗改动（契约 §72.9 第 4 条）：实际 ${victimActualAfterItem.healthPoint}`
    )
    const victimCcAfterItem = await b32CampaignCharacter(b32.campaignId, b32.ccVictim)
    must(
      victimCcAfterItem?.combatStatus === 'FIGHTABLE',
      `治疗后（生命 > 0）受方在本战役应恢复 FIGHTABLE（§39.4 第 5 条）：实际 ${JSON.stringify(victimCcAfterItem)}`
    )
    const attackerItemsAfterUse = await b32ItemsOf(b32.attackerId)
    must(
      !attackerItemsAfterUse.some((row) => row.itemId === b32.itemId),
      `攻方那 1 件消耗品用完后应不再是 HELD（§39.4 第 3 条）：实际 ${JSON.stringify(
        attackerItemsAfterUse.map((r) => `${r.itemId}/${r.quantity}/${r.status}`)
      )}`
    )

    // ---------- ⑨ 战斗页：施放技能（攻方 → 受方），断言响应 + 增益列表 + 职业点 −2 + 行动记录 ----------
    const castActorSelect = page.locator('[data-testid="board-host-cast-actor"]')
    await pickSelectByText(page, castActorSelect, B32_NPC_ATTACKER)
    await b32WaitSelectEnabled('board-host-cast-skill', '施放技能的技能下拉（行动者技能清单读回来后才可用）')
    const castSkillSelect = page.locator('[data-testid="board-host-cast-skill"]')
    await b27ReadSelectOptions(page, castSkillSelect, (texts) => texts.some((t) => t.includes(B32_SKILL_NAME)))
    await pickSelectByText(page, castSkillSelect, B32_SKILL_NAME)
    await pickSelectByText(page, page.locator('[data-testid="board-host-cast-target"]'), B32_NPC_VICTIM)
    const castCostTip = page.locator('[data-testid="board-host-cast-cost"]')
    await castCostTip.waitFor({ state: 'visible', timeout: 15000 })
    const castCostText = (await castCostTip.innerText()).replace(/\s+/g, ' ').trim()
    must(
      castCostText.includes('职业点 2') && castCostText.includes('2 回合'),
      `「施放技能」表单应显示点数消耗与持续回合（职业点 2 / 2 回合，§39.7）：实际「${castCostText}」`
    )

    const castRespPromise = page.waitForResponse(
      (r) => r.request().method() === 'POST' && /\/api\/(campaigns|battles)\/[^/]+\/actions$/.test(new URL(r.url()).pathname)
    )
    await page.locator('[data-testid="board-host-cast-button"]').click()
    const castResp = await castRespPromise
    const castBody = await castResp.json()
    must(
      castResp.status() === 200 && castBody?.code === 0 && castBody?.data?.actionType === 'SKILL_CAST',
      `战斗内施放技能应成功且返回 actionType=SKILL_CAST（§39.3）：实际 ${castResp.status()}/${JSON.stringify(
        castBody
      )}`
    )
    must(
      castBody.data.skillId === b32.skillId && castBody.data.healthBefore === null && castBody.data.healthAfter === null,
      `SKILL_CAST 的行动结果应带 skillId、生命值字段留 null（§39.3）：实际 ${JSON.stringify(castBody.data)}`
    )
    const castHint = page.locator('[data-testid="board-host-cast-hint"]')
    await castHint.waitFor({ state: 'visible', timeout: 15000 })
    const castHintText = (await castHint.innerText()).replace(/\s+/g, ' ').trim()
    must(
      castHintText.includes('已施放') && castHintText.includes('2 回合'),
      `战斗内施放技能应有可见回执（含增益持续 2 回合）：实际「${castHintText}」`
    )
    // 增益列表：目标受方 / 属性力量 / 修正 +1 / 剩余 2 回合 / 来源技能 · skillId
    const buffRow = page
      .locator('[data-testid="board-host-buffs"] .el-table__row')
      .filter({ hasText: B32_NPC_VICTIM })
      .first()
    await buffRow.waitFor({ state: 'visible', timeout: 15000 })
    const buffAttr = ((await buffRow.locator('[data-testid="board-host-buff-attr"]').innerText()) ?? '').trim()
    const buffModifier = ((await buffRow.locator('[data-testid="board-host-buff-modifier"]').innerText()) ?? '').trim()
    const buffRounds = ((await buffRow.locator('[data-testid="board-host-buff-rounds"]').innerText()) ?? '').trim()
    const buffSource = ((await buffRow.locator('[data-testid="board-host-buff-source"]').innerText()) ?? '').trim()
    must(buffAttr === '力量', `施放技能后增益列表的属性应是字典中文「力量」：实际「${buffAttr}」`)
    must(buffModifier === '+1', `增益列表的修正值应是「+1」（技能效果「力量 +1」）：实际「${buffModifier}」`)
    must(buffRounds === '2', `增益列表的剩余回合应是 2（技能定义 buff_duration_rounds = 2）：实际「${buffRounds}」`)
    must(
      buffSource.includes('技能') && buffSource.includes(b32.skillId),
      `增益列表的来源应是「技能 · skillId」：实际「${buffSource}」`
    )
    const actionTypeAfterCast = await b32WaitDescription('行动类型', '施放技能')
    must(
      actionTypeAfterCast === '施放技能',
      `行动记录的类型应显示字典中文「施放技能」（§39.7）：实际「${actionTypeAfterCast}」`
    )
    const skillIdShown = await b32WaitDescription('技能ID', b32.skillId)
    must(skillIdShown === b32.skillId, `行动记录应显示技能 ID（§39.3）：实际「${skillIdShown}」`)

    // （D95 镜像）扣点落战役副本：从 /board 读生效值
    const attackerMirrorAfterCast = await b75BoardRow(b32.campaignId, b32.ccAttacker)
    must(
      attackerMirrorAfterCast.professionPoint === 8,
      `战斗内施放（消耗 2 职业点）后攻方**战役副本**职业点应是 8（10 − 2，§39.5 第 2 条 / 契约 §72.4）：实际 ${
        attackerMirrorAfterCast.professionPoint
      }`
    )

    await page.screenshot({ path: path.join(OUT, '59-battle-item-use-skill-cast.png') })
    must(adminErrors.length === 0, `管理员建消耗品 / 技能这条链路不该有未捕获异常：${adminErrors.join(' | ')}`)
    const freshErrors = pageErrors.slice(before)
    must(freshErrors.length === 0, `战斗内使用物品 / 施放技能这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
  }
)

// ---------- 第 60 条（§39.7 战斗外使用 / 施放 + 负控） ----------
await check(
  '批次32：战斗外使用物品（HP 10→20、数量 −1）+ 战斗外施放技能（职业点再 −2、提示无战斗效果）+ 负控（玩家 403/40300、非消耗品 40018、点数不足 40937）（§39.4 / §39.5 / §39.7）',
  async () => {
    must(!!b32.battleId, '第 59 条应先建好战斗（battleId 为空说明上一条没跑到）')
    must(!!b32.victimId && !!b32.attackerId, '第 59 条应先建好攻 / 受两张 NPC 卡')
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 战斗外使用物品（受方 NPC 详情页物品面板「使用」，目标 = 本人） ----------
    await page.goto(`${BASE}/npc-characters/${b32.victimId}`, { waitUntil: 'domcontentloaded' })
    const itemsPanel = page.locator('[data-testid="npc-items-panel"]')
    await itemsPanel.waitFor({ state: 'visible', timeout: 15000 })
    const consumableRow = itemsPanel
      .locator('.npc-items-row')
      .filter({ hasText: B32_ITEM_NAME })
      .first()
    await consumableRow.waitFor({ state: 'visible', timeout: 15000 })
    const qtyBeforeUse = ((await consumableRow.locator('[data-testid="npc-items-qty-cell"]').innerText()) ?? '').trim()
    must(qtyBeforeUse === '2', `战斗外使用前受方应持有 2 件消耗品：实际「${qtyBeforeUse}」`)
    const useButton = consumableRow.locator('[data-testid="npc-items-use"]')
    await useButton.waitFor({ state: 'visible', timeout: 15000 })

    const outsideUseRespPromise = page.waitForResponse(
      (r) =>
        r.url().includes(`/api/characters/${b32.victimId}/items/`) &&
        r.url().endsWith('/use') &&
        r.request().method() === 'POST'
    )
    await useButton.click()
    const outsideUseResp = await outsideUseRespPromise
    const outsideUseBody = await outsideUseResp.json()
    must(
      outsideUseResp.status() === 200 && outsideUseBody?.code === 0,
      `战斗外使用物品应成功（§39.3-B）：${outsideUseResp.status()}/${JSON.stringify(outsideUseBody)}`
    )
    must(
      outsideUseBody.data.itemName === B32_ITEM_NAME &&
        outsideUseBody.data.healAmount === 10 &&
        // （D95 镜像）角色卡侧使用物品走**实际卡**：实际卡在战斗里未被改动（仍是满值 20），
        // 治疗被封顶成不变（20 → 20）——这正是「战役内变化不回写实际」的另一面。
        outsideUseBody.data.healthBefore === 20 &&
        outsideUseBody.data.healthAfter === 20 &&
        outsideUseBody.data.quantityLeft === 1 &&
        outsideUseBody.data.characterItemStatus === 'HELD' &&
        outsideUseBody.data.combatStatus === 'FIGHTABLE',
      `ItemUseView 应回显 healAmount 10 / 实际卡生命 20→20（封顶）/ 剩余 1 件 / HELD / FIGHTABLE（§39.3 / §39.4 / 契约 §72.9）：实际 ${JSON.stringify(
        outsideUseBody.data
      )}`
    )
    const outsideUseHint = page.locator('[data-testid="npc-items-use-hint"]')
    await outsideUseHint.waitFor({ state: 'visible', timeout: 15000 })
    const outsideUseHintText = (await outsideUseHint.innerText()).replace(/\s+/g, ' ').trim()
    must(
      outsideUseHintText.includes('生命 20 → 20') && outsideUseHintText.includes('剩余 1 件'),
      `使用成功后的可见回执应是「生命 20 → 20，剩余 1 件」（§39.7 / 契约 §72.9）：实际「${outsideUseHintText}」`
    )
    const qtyAfterUse = await b27WaitRowCellText(
      page,
      consumableRow.locator('[data-testid="npc-items-qty-cell"]'),
      '1'
    )
    must(qtyAfterUse === '1', `使用后面板上的数量应变成 1（数量 −1）：实际「${qtyAfterUse}」`)
    const victimAfterOutsideUse = await b32Npc(b32.victimId)
    must(
      victimAfterOutsideUse.healthPoint === 20,
      `角色卡侧使用后受方**实际卡**生命值应保持 20（封顶不变，契约 §72.9）：实际 ${victimAfterOutsideUse.healthPoint}`
    )
    // 战役副本仍是战斗内治疗后的 10，不受角色卡侧使用影响（双向隔离）
    const victimMirrorAfterOutside = await b75BoardRow(b32.campaignId, b32.ccVictim)
    must(
      victimMirrorAfterOutside.healthPoint === 10,
      `角色卡侧使用物品不得改战役副本（契约 §72.9 第 3 条）：实际 ${victimMirrorAfterOutside.healthPoint}`
    )

    // ---------- ② 战斗外施放技能（攻方 NPC 详情页「天赋 / 技能」面板「施放」，确认框说明只扣点） ----------
    // ⚠️ ① 的「使用物品」是在**受方 NPC** 详情页做的，技能只授予 / 装配在**攻方 NPC** 身上：
    // 这里必须先导航到攻方卡的详情页，否则打开的是受方的能力面板，`skill-table` 里没有该技能。
    // 页面锚点用 `npc-race-name`（详情 GET 回来后才渲染，与既有判据同一写法）。
    await page.goto(`${BASE}/npc-characters/${b32.attackerId}`, { waitUntil: 'domcontentloaded' })
    await page.locator('[data-testid="npc-race-name"]').waitFor({ state: 'visible', timeout: 15000 })
    await page.locator('[data-testid="npc-detail-abilities"]').click()
    const abilitiesDialog = page.locator('.el-dialog').filter({ hasText: '天赋 / 技能' }).first()
    await abilitiesDialog.waitFor({ state: 'visible', timeout: 15000 })
    const abilityPanel = abilitiesDialog.locator('[data-testid="ability-panel"]')
    await abilityPanel.waitFor({ state: 'visible', timeout: 15000 })
    const skillRow = b30Row(abilityPanel, 'skill-table', B32_SKILL_NAME)
    await skillRow.waitFor({ state: 'visible', timeout: 15000 })
    const roundsCell = ((await skillRow.locator('[data-testid="skill-row-rounds"]').innerText()) ?? '').trim()
    must(
      roundsCell === '2 回合',
      `技能行的增益回合应显示「2 回合」（CharacterSkillView.buffDurationRounds）：实际「${roundsCell}」`
    )

    const outsideCastRespPromise = page.waitForResponse(
      (r) =>
        r.url().includes(`/api/characters/${b32.attackerId}/skills/`) &&
        r.url().endsWith('/cast') &&
        r.request().method() === 'POST'
    )
    await skillRow.locator('[data-testid="skill-cast"]').click()
    const confirmBox = page.locator('.el-message-box')
    await confirmBox.waitFor({ state: 'visible', timeout: 15000 })
    const confirmText = (await confirmBox.innerText()).replace(/\s+/g, ' ').trim()
    must(
      confirmText.includes('战斗外施放只扣点') && confirmText.includes('不产生战斗效果'),
      `战斗外施放的确认框应提示「只扣点、不产生战斗效果」（§39.7）：实际「${confirmText}」`
    )
    await confirmBox.getByRole('button', { name: '确定施放' }).click()
    const outsideCastResp = await outsideCastRespPromise
    const outsideCastBody = await outsideCastResp.json()
    // （D95 镜像口径）「回满 / 扣点」都只作用于**战役副本**（§72.4）；角色卡侧施放走实际卡的点数池，
    // 而实际卡的 profession_point 建卡时为 NULL → 可施放点数 = 0 → 这里必然是 40937。
    // 这不是产品缺口，而是「战役内回满不回写实际」的另一面：两池互不影响（§72.9 第 4 条）。
    must(
      outsideCastResp.status() === 409 && outsideCastBody?.code === 40937,
      `战斗外施放（角色卡侧）在 D95 下应因实际卡点数池为空而 40937（契约 §72.4 / §72.9）：${
        outsideCastResp.status()
      }/${JSON.stringify(outsideCastBody)}`
    )
    // 战役副本的点数仍是战斗内扣完的 8（不被角色卡侧成功 / 失败影响）
    const attackerMirrorAfterOutsideCast = await b75BoardRow(b32.campaignId, b32.ccAttacker)
    must(
      attackerMirrorAfterOutsideCast.professionPoint === 8,
      `角色卡侧施放失败不得改战役副本点数（契约 §72.9 第 3 条）：实际 ${
        attackerMirrorAfterOutsideCast.professionPoint
      }`
    )

    // ---------- ③ 负控 A：玩家账号调该战斗 actions 端点 → 403 / 40300 ----------
    const playerContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const playerPage = await playerContext.newPage()
    const playerErrors = []
    playerPage.on('pageerror', (e) => playerErrors.push(e.message))
    try {
      await loginOn(playerPage, PLAYER_USER, PLAYER_USER_PASSWORD)
      const deniedActions = await apiProbe(playerPage, `/api/battles/${b32.battleId}/actions`, 'POST', {
        actionType: 'MOVE',
        actorCampaignCharacterId: b32.ccAttacker,
        toRowNo: 0,
        toColNo: 0
      })
      must(
        // （契约 §58）：动作端点已改到战役层，可见性 = **战役可见性**——
        // 玩家既不是该战役成员、这张卡也不是他的，所以是「不承认战役存在」→ 404 / 40411
        // （不再是角色守卫的 40300，也不是旧战斗读口的 40412）。
        deniedActions.status === 404 && deniedActions.body?.code === 40411,
        `玩家调别人战役的 actions 端点应被拒 404/40411（战役不可见即 404，§58；` +
          `不再是 40300）：实际 ${deniedActions.status}/${JSON.stringify(
            deniedActions.body
          )}`
      )
    } finally {
      await playerContext.close()
    }
    must(playerErrors.length === 0, `玩家负控这条链路不该有未捕获异常：${playerErrors.join(' | ')}`)

    // ---------- ④ 负控 B：用非消耗品 → 40018 ----------
    const nonConsumable = await apiProbe(page, `/api/battles/${b32.battleId}/actions`, 'POST', {
      actionType: 'ITEM_USE',
      actorCampaignCharacterId: b32.ccAttacker,
      targetCampaignCharacterId: b32.ccVictim,
      characterItemId: b32.attackerMaterialRowId
    })
    must(
      nonConsumable.status === 400 && nonConsumable.body?.code === 40018,
      `用非消耗品应回 400/40018（§39.4 第 1 条）：实际 ${nonConsumable.status}/${JSON.stringify(nonConsumable.body)}`
    )
    const materialStillHeld = (await b32ItemsOf(b32.attackerId)).some(
      (row) => row.characterItemId === b32.attackerMaterialRowId && row.status === 'HELD'
    )
    must(materialStillHeld, '被 40018 拒绝的使用不应消耗物品（材料行应仍是 HELD）')

    // ---------- ⑤ 负控 C：把**战役副本**点数扣光 → 战斗页「施放技能」→ 40937（响应 + 可见错误条） ----------
    // （D95 镜像口径）点数池在战役副本里：用战役内施放端点连扣 4 次把 8 → 0
    // （角色卡侧池不参与——那是另一份（空）池，见上面 ③ 的 40937）。
    for (let i = 0; i < 4; i += 1) {
      const drain = await apiProbe(
        page,
        `/api/campaigns/${b32.campaignId}/characters/${b32.ccAttacker}/skills/${b32.attackerSkillRowId}/cast`,
        'POST',
        { targetCampaignCharacterId: b32.ccVictim }
      )
      must(
        drain.status === 200 && drain.body?.code === 0,
        `扣光战役副本点数时第 ${i + 1} 次战役内施放应成功（8 → 0）：${drain.status}/${JSON.stringify(drain.body)}`
      )
    }
    const attackerDrained = await b75BoardRow(b32.campaignId, b32.ccAttacker)
    must(
      attackerDrained.professionPoint === 0,
      `扣光后攻方**战役副本**职业点应是 0：实际 ${attackerDrained.professionPoint}`
    )

    await b32OpenBattlePage()
    await pickSelectByText(page, page.locator('[data-testid="board-host-cast-actor"]'), B32_NPC_ATTACKER)
    await b32WaitSelectEnabled('board-host-cast-skill', '点数不足负控的技能下拉（行动者技能清单读回来后才可用）')
    const noPointSkillSelect = page.locator('[data-testid="board-host-cast-skill"]')
    await b27ReadSelectOptions(page, noPointSkillSelect, (texts) => texts.some((t) => t.includes(B32_SKILL_NAME)))
    await pickSelectByText(page, noPointSkillSelect, B32_SKILL_NAME)
    await pickSelectByText(page, page.locator('[data-testid="board-host-cast-target"]'), B32_NPC_VICTIM)
    const noPointRespPromise = page.waitForResponse(
      (r) => r.request().method() === 'POST' && /\/api\/(campaigns|battles)\/[^/]+\/actions$/.test(new URL(r.url()).pathname)
    )
    await page.locator('[data-testid="board-host-cast-button"]').click()
    const noPointResp = await noPointRespPromise
    const noPointBody = await noPointResp.json()
    must(
      noPointResp.status() === 409 && noPointBody?.code === 40937,
      `点数不足时战斗内施放应回 409/40937（§39.5 第 2 条）：实际 ${noPointResp.status()}/${JSON.stringify(noPointBody)}`
    )
    await page.waitForFunction(
      () => document.querySelector('[data-testid="board-host-error"]')?.textContent?.includes('40937'),
      null,
      { timeout: 15000 }
    )
    const noPointErrorText = (await page.locator('[data-testid="board-host-error"]').innerText()).replace(/\s+/g, ' ').trim()
    must(
      noPointErrorText.includes('40937') && noPointErrorText.includes('点数不足'),
      `点数不足应在战斗页显示 40937 + 专门提示（§39.7）：实际「${noPointErrorText}」`
    )

    await page.screenshot({ path: path.join(OUT, '60-item-use-skill-cast-outside-negative.png') })
    const freshErrors = pageErrors.slice(before)
    must(freshErrors.length === 0, `战斗外使用 / 施放 + 负控这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
  }
)

// =====================================================================================
// 角色卡有效属性（`docs/接口契约.md` §40.3 / §40.4 / §40.6）
// 覆盖范围（§40.6，冒烟 60 → 62；**既有 60 条一个字都没改**，下面是追加的第 61、62 条）：
//
//   61（店家 NPC 侧）：管理员建天赋「力量 +2」→ 界面授予 → 详情**有效力量 = 基础 + 2** 且
//     「属性来源」明细含该天赋（类别 = 天赋 / 力量 / +2）→ 建**被动**技能「敏捷 +1」→ 授予 → 装配 →
//     有效敏捷 +1；被动行显示「被动 · 装配即生效」且**没有「施放」按钮**；直调战斗外施放接口 → 40938；
//     建**主动**技能「精神 +3」→ 授予 → 装配 → 有效精神**不变**（主动技能装配不并入，§40.4 第 3/7 条）；
//     禁用天赋 → 有效力量**回到基础**（失效行下一次查询立即不再计入，§40.4 第 8 条）。
//
//   62（战斗内 + 玩家侧）：战斗内对**攻方自己**施放主动技能（增益「力量 +3」、持续 1 回合）→
//     同攻击者 / 同目标 / 同种子的 SKILL_DAMAGE 的 `hitValue` 比施放前**高 3**；
//     `rounds/next` 后增益到期（剩余 0「已失效」）→ 再攻击 `hitValue` **回到施放前**；
//     玩家侧：`GET /api/characters/{自己的卡}/effective-attrs` 200 且 `effective = base + modifiers`；
//     负控：**他店店家**调该端点 → 40302（§40.3 的 CharacterUseAccess 权限）。
//
// 依赖的接口（全部来自契约 §40.3，后端已实现）：
//   GET  /api/characters/{characterId}/effective-attrs   → EffectiveAttrsView
//   POST /api/talents、POST /api/skills（管理员建定义，沿用契约已冻结端点，仅造前置数据）
//   POST /api/characters/{id}/talents|skills、.../skills/{characterSkillId}/equip（界面点，不直调）
//   POST /api/battles/{battleId}/actions（SKILL_DAMAGE 数值断言；战斗页「技能伤害」按钮本批仍留位不可点）
// 说明：判据纪律与既有 62 条一致——**真浏览器点击 + 接口真值双证据**；名字都带 `RUN`，重跑不撞名。
// 战斗内数值判据的构造：两张 NPC 同阵营 → 不会触发胜负自动判定（§38.6：分方按 CHARACTER_KIND，
// 双方在战者都 ≥ 1 才判），所以受方生命值变化不影响后续行动；`hitValue` 公式（§3.5 / §40.4 第 6 条）
// = 10 + 攻方敏捷 + 力量 + 魅力 − 目标敏捷 + 格子修正，施放增益「力量 +3」后恰好 +3。
// =====================================================================================

const B33_TALENT_STRENGTH = `批次33力量天赋-${RUN}`
const B33_SKILL_PASSIVE = `批次33被动敏捷技-${RUN}`
const B33_SKILL_ACTIVE = `批次33主动精神技-${RUN}`
const B33_NPC_NAME = `批次33冒烟NPC-${RUN}`

const B33_BATTLE_SKILL = `批次33战斗力量技-${RUN}`
const B33_BATTLE_RACE = `批次33战斗受方种族-${RUN}`
const B33_BATTLE_NPC_ATTACKER = `批次33战斗攻方-${RUN}`
const B33_BATTLE_NPC_TARGET = `批次33战斗受方-${RUN}`
const B33_BATTLE_SCENARIO_NAME = `批次33冒烟剧本-${RUN}`
const B33_BATTLE_CHAPTER_NAME = `批次33冒烟章节-${RUN}`
const B33_BATTLE_CAMPAIGN_NAME = `批次33冒烟战役-${RUN}`
const B33_BATTLE_MAP_NAME = `批次33冒烟地图-${RUN}`

/** 玩家侧「自己的卡」：现建一张（数值都不给 → base 全 0，便于断言 effective = base + modifiers）。 */
const B33_PLAYER_CARD = `批次33冒烟玩家卡-${RUN}`

/** 负控用的「他店店家」账号（管理员现建；登录名带 RUN，重跑不撞名）。 */
const B33_OTHER_SHOP_LOGIN = `b33other${RUN}`
const B33_OTHER_SHOP_PASSWORD = 'B33Other12345'

/** 第 61 / 62 条共享的本轮对象。 */
const b33 = {
  /** 第 61 条的 NPC 卡（也是第 62 条负控的目标卡）。 */
  npcId: '',
  talentId: '',
  passiveSkillId: '',
  activeSkillId: '',
  /** 被动技能的**角色技能行 ID**（直调施放接口收它）。 */
  passiveCharacterSkillId: '',
  /** 第 62 条：战斗技能定义 / 战役 / 地图 / 战斗 / 参战者行 ID。 */
  battleSkillId: '',
  battleRaceId: '',
  campaignId: '',
  mapId: '',
  battleId: '',
  ccAttacker: '',
  ccTarget: ''
}

/** ：管理员经 API 建一条天赋定义（可带效果行，效果写 T_ATTR_VALUE），返回 talentId。 */
async function b33CreateTalent(adminPage, name, effects) {
  const resp = await apiProbe(adminPage, '/api/talents', 'POST', {
    talentName: name,
    talentDesc: '批次33冒烟前置数据',
    talentType: 'GENERAL',
    talentLevel: 1,
    effectDesc: '批次33冒烟效果',
    effects
  })
  must(
    resp.status === 200 && resp.body?.code === 0 && !!resp.body?.data?.talentId,
    `管理员建天赋「${name}」失败（批次29 §36.3 端点）：${resp.status}/${JSON.stringify(resp.body)}`
  )
  return resp.body.data.talentId
}

/** ：管理员经 API 建一条技能定义（可带类型 / 效果行 / 增益回合），返回 skillId。 */
async function b33CreateSkill(adminPage, name, typeCode, effects, opts = {}) {
  const { buffRounds = 0, costPointType = null, costAmount = 0 } = opts
  const resp = await apiProbe(adminPage, '/api/skills', 'POST', {
    skillName: name,
    skillDesc: '批次33冒烟前置数据',
    skillType: typeCode,
    skillLevel: 1,
    effectDesc: '批次33冒烟效果',
    costDesc: null,
    costPointType,
    costAmount,
    buffDurationRounds: buffRounds,
    effects
  })
  must(
    resp.status === 200 && resp.body?.code === 0 && !!resp.body?.data?.skillId,
    `管理员建技能「${name}」（${typeCode}）失败（批次29 / §39.2 端点）：${resp.status}/${JSON.stringify(
      resp.body
    )}`
  )
  return resp.body.data.skillId
}

/** ：读「有效属性」区里某个 `data-testid` 的可见文案（等它变成期望值）。 */
async function b33WaitEffectiveText(pageRef, testId, expected, timeout = 15000) {
  const locator = pageRef
    .locator(`[data-testid="effective-attrs"] [data-testid="${testId}"]`)
    .first()
  return b27WaitRowCellText(pageRef, locator, expected, timeout)
}

/** ：「属性来源」明细里按来源名定位那一行。 */
function b33ModifierRow(sourceName) {
  return page
    .locator('[data-testid="effective-modifier-table"] .el-table__row')
    .filter({ hasText: sourceName })
    .first()
}

/** ：进战役桌面 → 打开主持区 → 选中本轮唯一那场战斗（等详情真的回显 battleId）。 */
async function b33OpenBattlePage() {
  await b52OpenHostPanel(b33.campaignId)
  await page.locator('[data-testid="board-host-table"] .el-table__row').first().waitFor({ state: 'visible', timeout: 15000 })
  await page.locator('[data-testid="board-host-table"] .el-table__row').first().locator('button').first().click()
  await page.waitForFunction(
    (id) => document.querySelector('[data-testid="board-host-detail"]')?.textContent?.includes(id),
    b33.battleId,
    { timeout: 15000 }
  )
}

/** ：同攻击者 / 同目标 / 同种子的 SKILL_DAMAGE（返回 `hitValue` 真值，用于数值断言）。 */
async function b33SkillDamage(label) {
  return b31Ok(
    page,
    `/api/battles/${b33.battleId}/actions`,
    'POST',
    {
      actionType: 'SKILL_DAMAGE',
      actorCampaignCharacterId: b33.ccAttacker,
      targetCampaignCharacterId: b33.ccTarget,
      skillId: b33.battleSkillId
    },
    label
  )
}

// ---------- 第 61 条（§40.6 店家 NPC 侧：有效属性展示 + 被动不施放 + 主动不并入 + 禁用回退） ----------
await check(
  '批次33：天赋「力量+2」授予 → 详情有效力量=基础+2 且来源明细含该天赋 → 被动技能「敏捷+1」装配 → 有效敏捷+1（无施放按钮、直调 40938）→ 主动技能「精神+3」装配 → 有效精神不变 → 禁用天赋 → 有效力量回基础（§40.3 / §40.4 / §40.6 / D54）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 管理员：建三条定义（天赋 力量+2 / 被动 敏捷+1 / 主动 精神+3） ----------
    const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const adminPage = await adminContext.newPage()
    const adminErrors = []
    adminPage.on('pageerror', (e) => adminErrors.push(e.message))
    try {
      await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      b33.talentId = await b33CreateTalent(adminPage, B33_TALENT_STRENGTH, [
        { attrCode: 'STRENGTH', numValue: 2 }
      ])
      b33.passiveSkillId = await b33CreateSkill(adminPage, B33_SKILL_PASSIVE, 'PASSIVE', [
        { attrCode: 'AGILITY', numValue: 1 }
      ])
      b33.activeSkillId = await b33CreateSkill(adminPage, B33_SKILL_ACTIVE, 'ACTIVE', [
        { attrCode: 'SPIRIT', numValue: 3 }
      ])
    } finally {
      await adminContext.close()
    }
    must(
      !!b33.talentId && !!b33.passiveSkillId && !!b33.activeSkillId,
      '管理员准备天赋 / 被动技能 / 主动技能定义失败（第 61 条的前置）'
    )

    // ---------- ② 店家建 NPC 卡并启用：力量 4 / 体质 2 / 精神 2 / 敏捷 2 / 魅力 0（Σ = 10） ----------
    b33.npcId = await b31CreateNpc(B33_NPC_NAME, {
      strength: 4,
      constitution: 2,
      spirit: 2,
      agility: 2,
      charm: 0
    })
    must(!!b33.npcId, '店家建 NPC 卡失败（第 61 条的前置）')

    // ---------- ③ 详情页：初始有效属性 = 基础、无额外加成 ----------
    await page.goto(`${BASE}/npc-characters/${b33.npcId}`, { waitUntil: 'domcontentloaded' })
    await page.locator('[data-testid="npc-race-name"]').waitFor({ state: 'visible', timeout: 15000 })
    await page.locator('[data-testid="effective-attrs"]').waitFor({ state: 'visible', timeout: 15000 })
    const initialEffective = await b33WaitEffectiveText(page, 'effective-attr-strength', '4')
    must(
      initialEffective === '4',
      `没有任何加成的卡「有效力量」应等于基础 4（§40.4 第 1 条）：实际「${initialEffective}」`
    )
    const initialBase = (
      (await page.locator('[data-testid="effective-attr-base-strength"]').first().innerText()) ?? ''
    ).trim()
    must(initialBase === '4', `基础力量应显示 4：实际「${initialBase}」`)
    const emptyHint = page.locator('[data-testid="effective-modifier-empty"]')
    await emptyHint.waitFor({ state: 'visible', timeout: 15000 })
    must(
      (await emptyHint.innerText()).includes('无额外加成'),
      '没有常驻来源时「属性来源」应显示「无额外加成」（§40.6）'
    )

    const initialView = await b31Ok(
      page,
      `/api/characters/${b33.npcId}/effective-attrs`,
      'GET',
      undefined,
      '读有效属性（初始）'
    )
    must(
      initialView?.characterId === b33.npcId &&
        initialView?.base?.strength === 4 &&
        initialView?.effective?.strength === 4 &&
        (initialView?.modifiers ?? []).length === 0,
      `EffectiveAttrsView 初始应是 {characterId, base.strength 4, modifiers [], effective.strength 4}（§40.3）：实际 ${JSON.stringify(
        initialView
      )}`
    )

    // ---------- ④ 界面授予天赋「力量 +2」→ 有效力量 = 基础 + 2，明细含该天赋 ----------
    await page.locator('[data-testid="npc-detail-abilities"]').click()
    const abilitiesDialog = page.locator('.el-dialog').filter({ hasText: '天赋 / 技能' }).first()
    await abilitiesDialog.waitFor({ state: 'visible', timeout: 15000 })
    const panel = abilitiesDialog.locator('[data-testid="ability-panel"]')
    await panel.waitFor({ state: 'visible', timeout: 15000 })
    // 授予下拉的候选是面板挂载后异步拉的：等目标定义出现在选项里再选（否则会读到空下拉）
    await b27ReadSelectOptions(
      page,
      panel.locator('[data-testid="talent-grant-select"]'),
      (texts) => texts.some((t) => t.includes(B33_TALENT_STRENGTH))
    )
    await pickSelectByText(page, panel.locator('[data-testid="talent-grant-select"]'), B33_TALENT_STRENGTH)
    await panel.locator('[data-testid="talent-grant-button"]').click()
    await waitForRowText(panel, B33_TALENT_STRENGTH)
    const talentRow = b30Row(panel, 'talent-table', B33_TALENT_STRENGTH)
    const talentStatus = await b27WaitRowCellText(
      page,
      talentRow.locator('[data-testid="talent-row-status"]'),
      '生效'
    )
    must(talentStatus === '生效', `授予后天赋状态应是「生效」（TALENT_HOLD_STATUS）：实际「${talentStatus}」`)
    await abilitiesDialog.locator('.el-dialog__headerbtn').first().click()
    await abilitiesDialog.waitFor({ state: 'hidden', timeout: 15000 })

    const afterTalentEffective = await b33WaitEffectiveText(page, 'effective-attr-strength', '6')
    must(
      afterTalentEffective === '6',
      `授予「力量 +2」后有效力量应是 基础 4 + 2 = 6（§40.4 第 2 条）：实际「${afterTalentEffective}」`
    )
    const afterTalentBonus = (
      (await page.locator('[data-testid="effective-attr-bonus-strength"]').first().innerText()) ?? ''
    ).trim()
    must(afterTalentBonus === '+2', `「力量」行的加成应显示「+2」：实际「${afterTalentBonus}」`)

    const talentModifierRow = b33ModifierRow(B33_TALENT_STRENGTH)
    await talentModifierRow.waitFor({ state: 'visible', timeout: 15000 })
    const talentModifierType = (
      (await talentModifierRow.locator('[data-testid="effective-modifier-type"]').innerText()) ?? ''
    ).trim()
    const talentModifierAttr = (
      (await talentModifierRow.locator('[data-testid="effective-modifier-attr"]').innerText()) ?? ''
    ).trim()
    const talentModifierValue = (
      (await talentModifierRow.locator('[data-testid="effective-modifier-value"]').innerText()) ?? ''
    ).trim()
    must(
      talentModifierType === '天赋',
      `「属性来源」里该行的类别应是「天赋」（sourceType = TALENT）：实际「${talentModifierType}」`
    )
    must(
      talentModifierAttr === '力量' && talentModifierValue === '+2',
      `「属性来源」应显示「力量 +2」（来源名 · 属性名 +N）：实际「${talentModifierAttr} ${talentModifierValue}」`
    )

    const viewAfterTalent = await b31Ok(
      page,
      `/api/characters/${b33.npcId}/effective-attrs`,
      'GET',
      undefined,
      '读有效属性（授予天赋后）'
    )
    const talentModifier = (viewAfterTalent?.modifiers ?? []).find((m) => m.sourceType === 'TALENT')
    must(
      viewAfterTalent?.base?.strength === 4 &&
        viewAfterTalent?.effective?.strength === 6 &&
        talentModifier?.sourceName === B33_TALENT_STRENGTH &&
        talentModifier?.attrCode === 'STRENGTH' &&
        talentModifier?.value === 2,
      `授予天赋后端点应回 {base.strength 4, effective.strength 6, modifiers 含 TALENT/STRENGTH/+2}（§40.3）：实际 ${JSON.stringify(
        viewAfterTalent
      )}`
    )

    // ---------- ⑤ 被动技能「敏捷 +1」：授予 → 装配 → 有效敏捷 +1；行内「被动 · 装配即生效」且无施放按钮 ----------
    await page.locator('[data-testid="npc-detail-abilities"]').click()
    const passiveDialog = page.locator('.el-dialog').filter({ hasText: '天赋 / 技能' }).first()
    await passiveDialog.waitFor({ state: 'visible', timeout: 15000 })
    const passivePanel = passiveDialog.locator('[data-testid="ability-panel"]')
    await passivePanel.waitFor({ state: 'visible', timeout: 15000 })
    await b27ReadSelectOptions(
      page,
      passivePanel.locator('[data-testid="skill-grant-select"]'),
      (texts) => texts.some((t) => t.includes(B33_SKILL_PASSIVE))
    )
    await pickSelectByText(page, passivePanel.locator('[data-testid="skill-grant-select"]'), B33_SKILL_PASSIVE)
    await passivePanel.locator('[data-testid="skill-grant-button"]').click()
    await waitForRowText(passivePanel, B33_SKILL_PASSIVE)
    const passiveRow = b30Row(passivePanel, 'skill-table', B33_SKILL_PASSIVE)
    const passiveGrantedStatus = await b27WaitRowCellText(
      page,
      passiveRow.locator('[data-testid="skill-row-status"]'),
      '已拆下'
    )
    must(
      passiveGrantedStatus === '已拆下',
      `被动技能授予后默认应是「已拆下」：实际「${passiveGrantedStatus}」`
    )
    await passiveRow.locator('[data-testid="skill-equip"]').click()
    const passiveEquippedStatus = await b27WaitRowCellText(
      page,
      passiveRow.locator('[data-testid="skill-row-status"]'),
      '已装配'
    )
    must(passiveEquippedStatus === '已装配', `装配后被动技能状态应是「已装配」：实际「${passiveEquippedStatus}」`)

    // 行内标签「被动 · 装配即生效」；**不渲染「施放」按钮**（§40.6）
    const passiveNote = passiveRow.locator('[data-testid="skill-passive-note"]')
    await passiveNote.waitFor({ state: 'visible', timeout: 15000 })
    const passiveNoteText = ((await passiveNote.innerText()) ?? '').trim()
    must(
      passiveNoteText === '被动 · 装配即生效',
      `被动技能行应显示「被动 · 装配即生效」（§40.6）：实际「${passiveNoteText}」`
    )
    must(
      (await passiveRow.locator('[data-testid="skill-cast"]').count()) === 0,
      '被动技能行**不得**渲染「施放」按钮（§40.4 第 7 条：被动技能不得施放）'
    )

    // 直调战斗外施放接口 → 409 / 40938（UI 没按钮，服务端仍是最终防线）
    const abilitiesAfterPassive = await b31Ok(
      page,
      `/api/characters/${b33.npcId}/abilities`,
      'GET',
      undefined,
      '读能力清单（取被动技能行 ID）'
    )
    const passiveSkillRow = (abilitiesAfterPassive?.skills ?? []).find((s) => s.skillId === b33.passiveSkillId)
    must(
      !!passiveSkillRow?.characterSkillId,
      `能力清单里应能读到刚授予的被动技能行：实际 ${JSON.stringify(abilitiesAfterPassive?.skills)}`
    )
    b33.passiveCharacterSkillId = passiveSkillRow.characterSkillId
    const passiveCastProbe = await apiProbe(
      page,
      `/api/characters/${b33.npcId}/skills/${b33.passiveCharacterSkillId}/cast`,
      'POST'
    )
    must(
      passiveCastProbe.status === 409 && passiveCastProbe.body?.code === 40938,
      `直调施放接口施放被动技能应回 409/40938（§40.4 第 7 条 SKILL_NOT_CASTABLE）：实际 ${passiveCastProbe.status}/${JSON.stringify(
        passiveCastProbe.body
      )}`
    )

    await passiveDialog.locator('.el-dialog__headerbtn').first().click()
    await passiveDialog.waitFor({ state: 'hidden', timeout: 15000 })
    // 手动「刷新」路径也要能更新（§40.6：装配 / 拆下后刷新即更新）
    await page.locator('[data-testid="effective-attrs-refresh"]').click()
    const afterPassiveEffective = await b33WaitEffectiveText(page, 'effective-attr-agility', '3')
    must(
      afterPassiveEffective === '3',
      `装配被动「敏捷 +1」后有效敏捷应是 基础 2 + 1 = 3（§40.4 第 3 条）：实际「${afterPassiveEffective}」`
    )
    const passiveModifierRow = b33ModifierRow(B33_SKILL_PASSIVE)
    await passiveModifierRow.waitFor({ state: 'visible', timeout: 15000 })
    const passiveModifierType = (
      (await passiveModifierRow.locator('[data-testid="effective-modifier-type"]').innerText()) ?? ''
    ).trim()
    const passiveModifierAttr = (
      (await passiveModifierRow.locator('[data-testid="effective-modifier-attr"]').innerText()) ?? ''
    ).trim()
    const passiveModifierValue = (
      (await passiveModifierRow.locator('[data-testid="effective-modifier-value"]').innerText()) ?? ''
    ).trim()
    must(
      passiveModifierType === '技能' && passiveModifierAttr === '敏捷' && passiveModifierValue === '+1',
      `「属性来源」应显示该被动技能「技能 / 敏捷 +1」：实际「${passiveModifierType} / ${passiveModifierAttr} ${passiveModifierValue}」`
    )

    // ---------- ⑥ 主动技能「精神 +3」：授予 → 装配 → 有效精神**不变**；主动行仍保留「施放」 ----------
    await page.locator('[data-testid="npc-detail-abilities"]').click()
    const activeDialog = page.locator('.el-dialog').filter({ hasText: '天赋 / 技能' }).first()
    await activeDialog.waitFor({ state: 'visible', timeout: 15000 })
    const activePanel = activeDialog.locator('[data-testid="ability-panel"]')
    await activePanel.waitFor({ state: 'visible', timeout: 15000 })
    await b27ReadSelectOptions(
      page,
      activePanel.locator('[data-testid="skill-grant-select"]'),
      (texts) => texts.some((t) => t.includes(B33_SKILL_ACTIVE))
    )
    await pickSelectByText(page, activePanel.locator('[data-testid="skill-grant-select"]'), B33_SKILL_ACTIVE)
    await activePanel.locator('[data-testid="skill-grant-button"]').click()
    await waitForRowText(activePanel, B33_SKILL_ACTIVE)
    const activeRow = b30Row(activePanel, 'skill-table', B33_SKILL_ACTIVE)
    await b27WaitRowCellText(page, activeRow.locator('[data-testid="skill-row-status"]'), '已拆下')
    await activeRow.locator('[data-testid="skill-equip"]').click()
    const activeEquippedStatus = await b27WaitRowCellText(
      page,
      activeRow.locator('[data-testid="skill-row-status"]'),
      '已装配'
    )
    must(activeEquippedStatus === '已装配', `主动技能装配后状态应是「已装配」：实际「${activeEquippedStatus}」`)
    // 正向对照：主动技能行**保留**「施放」（能力仍在，不能被被动分支误伤）
    must(
      await activeRow.locator('[data-testid="skill-cast"]').isVisible(),
      '主动技能行应保留「施放」按钮（§40.6：主动技能行保留「施放」）'
    )
    await activeDialog.locator('.el-dialog__headerbtn').first().click()
    await activeDialog.waitFor({ state: 'hidden', timeout: 15000 })

    const afterActiveEffective = await b33WaitEffectiveText(page, 'effective-attr-spirit', '2')
    must(
      afterActiveEffective === '2',
      `主动技能装配后有效精神必须**不变**（基础 2；主动技能不并入常驻有效属性，§40.4 第 3/7 条）：实际「${afterActiveEffective}」`
    )
    const afterActiveView = await b31Ok(
      page,
      `/api/characters/${b33.npcId}/effective-attrs`,
      'GET',
      undefined,
      '读有效属性（装配主动技能后）'
    )
    must(
      (afterActiveView?.modifiers ?? []).every((m) => m.sourceType !== 'SKILL' || m.sourceId !== b33.activeSkillId),
      `主动技能（${B33_SKILL_ACTIVE}）不得出现在有效属性来源明细里（§40.4 第 3 条）：实际 ${JSON.stringify(
        afterActiveView?.modifiers
      )}`
    )

    // ---------- ⑦ 禁用天赋 → 有效力量回到基础（失效行下一次查询立即不再计入） ----------
    await page.locator('[data-testid="npc-detail-abilities"]').click()
    const disableDialog = page.locator('.el-dialog').filter({ hasText: '天赋 / 技能' }).first()
    await disableDialog.waitFor({ state: 'visible', timeout: 15000 })
    const disablePanel = disableDialog.locator('[data-testid="ability-panel"]')
    await disablePanel.waitFor({ state: 'visible', timeout: 15000 })
    const talentRowAgain = b30Row(disablePanel, 'talent-table', B33_TALENT_STRENGTH)
    await talentRowAgain.waitFor({ state: 'visible', timeout: 15000 })
    await talentRowAgain.locator('[data-testid="talent-disable"]').click()
    const disabledStatus = await b27WaitRowCellText(
      page,
      talentRowAgain.locator('[data-testid="talent-row-status"]'),
      '失效'
    )
    must(disabledStatus === '失效', `禁用后天赋状态应是「失效」：实际「${disabledStatus}」`)
    await disableDialog.locator('.el-dialog__headerbtn').first().click()
    await disableDialog.waitFor({ state: 'hidden', timeout: 15000 })

    const backToBase = await b33WaitEffectiveText(page, 'effective-attr-strength', '4')
    must(
      backToBase === '4',
      `禁用天赋后有效力量应回到基础 4（§40.4 第 8 条：失效行下一次查询立即不再计入）：实际「${backToBase}」`
    )
    must(
      (await b33ModifierRow(B33_TALENT_STRENGTH).count()) === 0,
      '禁用天赋后「属性来源」里不应再有这个天赋的行（失效行不再计入）'
    )
    const backView = await b31Ok(
      page,
      `/api/characters/${b33.npcId}/effective-attrs`,
      'GET',
      undefined,
      '读有效属性（禁用天赋后）'
    )
    must(
      backView?.base?.strength === 4 &&
        backView?.effective?.strength === 4 &&
        (backView?.modifiers ?? []).every((m) => m.sourceType !== 'TALENT'),
      `禁用天赋后端点应回 base.strength 4 / effective.strength 4 且无 TALENT 明细（§40.4 第 8 条）：实际 ${JSON.stringify(
        backView
      )}`
    )
    // 被动技能仍装配 → 敏捷加成还在（证明「禁用天赋」没有误伤技能来源）
    const agilityStillBuffed = await b33WaitEffectiveText(page, 'effective-attr-agility', '3')
    must(
      agilityStillBuffed === '3',
      `禁用天赋不应影响已装配被动技能的加成（有效敏捷仍应是 3）：实际「${agilityStillBuffed}」`
    )

    await page.screenshot({ path: path.join(OUT, '61-effective-attrs-npc.png') })
    must(adminErrors.length === 0, `管理员建天赋 / 技能定义这条链路不该有未捕获异常：${adminErrors.join(' | ')}`)
    const freshErrors = pageErrors.slice(before)
    must(freshErrors.length === 0, `有效属性展示这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
  }
)

// ---------- 第 62 条（§40.6 战斗内增益进命中值 + 玩家侧端点 / 负控） ----------
await check(
  '批次33：战斗内施放「力量+3、1回合」→ SKILL_DAMAGE 的 hitValue 比施放前高 3；rounds/next 后增益到期 → hitValue 回到施放前；玩家侧 effective-attrs 200 且 effective=base+modifiers、他店店家 40302（§40.3 / §40.4 第 6 条 / §40.6 / D54）',
  async () => {
    must(!!b33.npcId, '第 61 条应先建好 NPC 卡（本条的负控要用一张真实角色卡）')
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 管理员：建「力量 +3 / 增益 1 回合」主动技能 + 受方种族（体质族值 10 → 生命上限 20） ----------
    const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const adminPage = await adminContext.newPage()
    const adminErrors = []
    adminPage.on('pageerror', (e) => adminErrors.push(e.message))
    try {
      await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      b33.battleSkillId = await b33CreateSkill(
        adminPage,
        B33_BATTLE_SKILL,
        'ACTIVE',
        [{ attrCode: 'STRENGTH', numValue: 3 }],
        { buffRounds: 1 }
      )
      b33.battleRaceId = await b32CreateRace(adminPage, B33_BATTLE_RACE, {
        strength: 0,
        constitution: 10,
        spirit: 0,
        agility: 0,
        charm: 0
      })
    } finally {
      await adminContext.close()
    }
    must(!!b33.battleSkillId && !!b33.battleRaceId, '管理员准备战斗技能 / 受方种族失败（第 62 条的前置）')

    // ---------- ② 本轮剧本 / 章节 / 战役 / 地图（3×4，全默认可通行） ----------
    const fresh = await b26CreateScenarioCampaignMap({
      scenarioName: B33_BATTLE_SCENARIO_NAME,
      chapterName: B33_BATTLE_CHAPTER_NAME,
      campaignName: B33_BATTLE_CAMPAIGN_NAME,
      mapName: B33_BATTLE_MAP_NAME,
      rowCount: 3,
      colCount: 4
    })
    must(!!fresh.campaignId && !!fresh.mapId, `本轮战役 / 地图应已建好：${JSON.stringify(fresh)}`)
    b33.campaignId = fresh.campaignId
    b33.mapId = fresh.mapId

    // ---------- ③ 两张 NPC（同阵营 = 不会触发胜负自动判定，§38.6） + 装配技能 ----------
    // 攻方：力量 5 / 体质 3 / 精神 1 / 敏捷 0 / 魅力 1 → 命中值 = 10 + 0 + 5 + 1 = 16（格子修正 0）
    const attackerId = await b31CreateNpc(B33_BATTLE_NPC_ATTACKER, {
      strength: 5,
      constitution: 3,
      spirit: 1,
      agility: 0,
      charm: 1
    })
    // 受方：种族体质 10 + 分配 10 = 体质 20 → 生命上限 20（三次攻击打不死，血量不是本条判据）
    const targetId = await b32CreateNpc(B33_BATTLE_NPC_TARGET, b33.battleRaceId, {
      strength: 0,
      constitution: 20,
      spirit: 0,
      agility: 0,
      charm: 0
    })
    b33.ccAttacker = await b31PlaceCard(page, b33.campaignId, attackerId, '战斗攻方 NPC')
    b33.ccTarget = await b31PlaceCard(page, b33.campaignId, targetId, '战斗受方 NPC')
    await b32EquipSkill(attackerId, b33.battleSkillId)

    const battle = await b31Ok(
      page,
      `/api/campaigns/${b33.campaignId}/battles`,
      'POST',
      { mapId: b33.mapId },
      '建战斗'
    )
    b33.battleId = battle.battleId
    await b31Ok(page, `/api/battles/${b33.battleId}/participants`, 'POST', { campaignCharacterId: b33.ccAttacker }, '加攻方参战')
    await b31Ok(page, `/api/battles/${b33.battleId}/participants`, 'POST', { campaignCharacterId: b33.ccTarget }, '加受方参战')
    must(!!b33.battleId && !!b33.ccAttacker && !!b33.ccTarget, '战斗 / 参战者准备失败（第 62 条的前置）')

    // ---------- ④ 施放前：先打一次 SKILL_DAMAGE，拿 hitValue 基线 ----------
    const baseline = await b33SkillDamage('施放前的 SKILL_DAMAGE')
    must(
      typeof baseline?.hitValue === 'number',
      `施放前的 SKILL_DAMAGE 应返回整型 hitValue（§40.3 战斗公式）：实际 ${JSON.stringify(baseline)}`
    )
    const baselineHitValue = baseline.hitValue
    must(
      baselineHitValue === 16,
      `攻方（敏捷 0 / 力量 5 / 魅力 1）的命中值应是 10 + 0 + 5 + 1 = 16（§3.5；格子修正按 0）：实际 ${baselineHitValue}`
    )

    // ---------- ⑤ 战斗页：对**攻方自己**施放主动技能（增益「力量 +3」、持续 1 回合） ----------
    await b33OpenBattlePage()
    await pickSelectByText(page, page.locator('[data-testid="board-host-cast-actor"]'), B33_BATTLE_NPC_ATTACKER)
    await b32WaitSelectEnabled('board-host-cast-skill', '施放技能的技能下拉（行动者已装配技能读回来后才可用）')
    const castSkillSelect = page.locator('[data-testid="board-host-cast-skill"]')
    await b27ReadSelectOptions(page, castSkillSelect, (texts) => texts.some((t) => t.includes(B33_BATTLE_SKILL)))
    await pickSelectByText(page, castSkillSelect, B33_BATTLE_SKILL)
    await pickSelectByText(page, page.locator('[data-testid="board-host-cast-target"]'), B33_BATTLE_NPC_ATTACKER)
    const castCostTip = page.locator('[data-testid="board-host-cast-cost"]')
    await castCostTip.waitFor({ state: 'visible', timeout: 15000 })
    const castCostText = (await castCostTip.innerText()).replace(/\s+/g, ' ').trim()
    must(
      castCostText.includes('1 回合'),
      `「施放技能」表单应显示增益持续 1 回合（§40.6）：实际「${castCostText}」`
    )
    const castRespPromise = page.waitForResponse(
      (r) => r.request().method() === 'POST' && /\/api\/(campaigns|battles)\/[^/]+\/actions$/.test(new URL(r.url()).pathname)
    )
    await page.locator('[data-testid="board-host-cast-button"]').click()
    const castResp = await castRespPromise
    const castBody = await castResp.json()
    must(
      castResp.status() === 200 && castBody?.code === 0 && castBody?.data?.actionType === 'SKILL_CAST',
      `战斗内施放主动技能应成功且返回 actionType=SKILL_CAST（§39.5）：实际 ${castResp.status()}/${JSON.stringify(
        castBody
      )}`
    )

    // 增益列表（可见文本）：目标 = 攻方自己 / 属性力量 / 修正 +3 / 剩余 1 回合 / 来源技能 · skillId
    const buffRow = page
      .locator('[data-testid="board-host-buffs"] .el-table__row')
      .filter({ hasText: B33_BATTLE_NPC_ATTACKER })
      .first()
    await buffRow.waitFor({ state: 'visible', timeout: 15000 })
    const buffAttr = ((await buffRow.locator('[data-testid="board-host-buff-attr"]').innerText()) ?? '').trim()
    const buffModifier = ((await buffRow.locator('[data-testid="board-host-buff-modifier"]').innerText()) ?? '').trim()
    const buffRounds = ((await buffRow.locator('[data-testid="board-host-buff-rounds"]').innerText()) ?? '').trim()
    const buffSource = ((await buffRow.locator('[data-testid="board-host-buff-source"]').innerText()) ?? '').trim()
    must(buffAttr === '力量', `增益列表的属性应是字典中文「力量」：实际「${buffAttr}」`)
    must(buffModifier === '+3', `增益列表的修正值应是「+3」：实际「${buffModifier}」`)
    must(buffRounds === '1', `增益列表的剩余回合应是 1：实际「${buffRounds}」`)
    must(
      buffSource.includes('技能') && buffSource.includes(b33.battleSkillId),
      `增益列表的来源应是「技能 · skillId」：实际「${buffSource}」`
    )

    // ---------- ⑥ 施放后：同一攻击者 / 目标 / 种子的 SKILL_DAMAGE，hitValue 应比施放前高 3 ----------
    const buffed = await b33SkillDamage('施放增益后的 SKILL_DAMAGE')
    must(
      buffed?.hitValue === baselineHitValue + 3,
      `施放「力量 +3」后 hitValue 应比施放前高 3（${baselineHitValue} → ${baselineHitValue + 3}，§40.4 第 6 条）：实际 ${buffed?.hitValue}`
    )

    // ---------- ⑦ 界面「下一回合」→ 增益 remaining_rounds 1 → 0（到期），可见文案「0（已失效）」 ----------
    const nextRoundRespPromise = page.waitForResponse(
      (r) => r.url().includes(`/api/battles/${b33.battleId}/rounds/next`) && r.request().method() === 'POST'
    )
    await page.locator('[data-testid="board-host-next-round"]').click()
    const nextRoundResp = await nextRoundRespPromise
    const nextRoundBody = await nextRoundResp.json()
    must(
      nextRoundResp.status() === 200 && nextRoundBody?.code === 0,
      `「下一回合」应成功（§38.4）：实际 ${nextRoundResp.status()}/${JSON.stringify(nextRoundBody)}`
    )
    const expiredRoundsText = await b27WaitRowCellText(
      page,
      buffRow.locator('[data-testid="board-host-buff-rounds"]'),
      '0（已失效）'
    )
    must(
      expiredRoundsText === '0（已失效）',
      `下一回合后增益应到期（剩余 0「已失效」，§40.4 第 6 条）：实际「${expiredRoundsText}」`
    )
    const buffsProbe = await b31Ok(
      page,
      `/api/battles/${b33.battleId}/buffs`,
      'GET',
      undefined,
      '读增益列表'
    )
    const expiredBuff = (buffsProbe ?? []).find((b) => b.sourceId === b33.battleSkillId)
    must(
      expiredBuff?.remainingRounds === 0,
      `增益行应保留但 remainingRounds = 0（行保留不删，§38.4 第 3 条）：实际 ${JSON.stringify(buffsProbe)}`
    )

    // ---------- ⑧ 到期后再攻击：hitValue 回到施放前 ----------
    const expired = await b33SkillDamage('增益到期后的 SKILL_DAMAGE')
    must(
      expired?.hitValue === baselineHitValue,
      `增益到期后 hitValue 应回到施放前（${baselineHitValue}，§40.4 第 6 条「到期立即不再参与」）：实际 ${expired?.hitValue}`
    )

    // ---------- ⑨ 玩家侧：自己的卡 GET effective-attrs 200，且 effective = base + modifiers ----------
    const playerContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const playerPage = await playerContext.newPage()
    const playerErrors = []
    playerPage.on('pageerror', (e) => playerErrors.push(e.message))
    try {
      await loginOn(playerPage, PLAYER_USER, PLAYER_USER_PASSWORD)
      const playerCard = await b31Ok(
        playerPage,
        '/api/characters',
        'POST',
        { characterName: B33_PLAYER_CARD, ...(await cardRequiredFields(playerPage)) },
        '玩家建自己的角色卡'
      )
      must(!!playerCard?.characterId, `玩家建卡失败（玩家侧 effective-attrs 的前置）：${JSON.stringify(playerCard)}`)

      const ownProbe = await apiProbe(
        playerPage,
        `/api/characters/${playerCard.characterId}/effective-attrs`,
        'GET'
      )
      must(
        ownProbe.status === 200 && ownProbe.body?.code === 0,
        `玩家读自己卡的 effective-attrs 应 200 / code 0（§40.3）：实际 ${ownProbe.status}/${JSON.stringify(ownProbe.body)}`
      )
      const ownView = ownProbe.body.data
      must(
        ownView?.characterId === playerCard.characterId,
        `EffectiveAttrsView.characterId 应是自己的卡（§40.3）：实际 ${JSON.stringify(ownView?.characterId)}`
      )
      // effective = base + Σ modifiers（逐属性；attribute 键 ↔ CHAR_ATTR 码值）
      const attrPairs = [
        ['strength', 'STRENGTH'],
        ['constitution', 'CONSTITUTION'],
        ['spirit', 'SPIRIT'],
        ['agility', 'AGILITY'],
        ['charm', 'CHARM']
      ]
      for (const [field, code] of attrPairs) {
        const baseValue = ownView?.base?.[field]
        const effectiveValue = ownView?.effective?.[field]
        const modifierSum = (ownView?.modifiers ?? [])
          .filter((m) => m.attrCode === code)
          .reduce((sum, m) => sum + (m.value ?? 0), 0)
        must(
          typeof baseValue === 'number' && typeof effectiveValue === 'number',
          `EffectiveAttrsView 的 base / effective.${field} 应是数字（§40.3）：实际 ${JSON.stringify({
            baseValue,
            effectiveValue
          })}`
        )
        must(
          effectiveValue === baseValue + modifierSum,
          `effective.${field} 应等于 base.${field} + Σmodifiers（${baseValue} + ${modifierSum}）：实际 ${effectiveValue}（§40.3）`
        )
      }

      // ---------- ⑩ 负控：他店店家调该端点 → 40302 ----------
      const adminContext2 = await browser.newContext({ viewport: { width: 1440, height: 900 } })
      const adminPage2 = await adminContext2.newPage()
      try {
        await loginOn(adminPage2, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
        // 建店需要**启用**组；匿名端点只返回启用组（§29.3），这里取第一组
        const groupsProbe = await anonymousRequest(adminPage2, '/api/shop-groups', 'GET')
        const group = (groupsProbe.body?.data ?? [])[0]
        must(
          !!group?.groupId,
          `注册 / 建店需要一个启用组（DemoDataSeeder 幂等建，§29.6）：实际 ${JSON.stringify(groupsProbe.body)}`
        )
        const otherShopProbe = await apiProbe(adminPage2, '/api/admin/shops', 'POST', {
          loginName: B33_OTHER_SHOP_LOGIN,
          password: B33_OTHER_SHOP_PASSWORD,
          groupId: group.groupId,
          nickname: `批次33他店-${RUN}`
        })
        must(
          (otherShopProbe.status === 200 || otherShopProbe.status === 201) && otherShopProbe.body?.code === 0,
          `管理员建「他店店家」账号失败（负控前置，§29.3）：${otherShopProbe.status}/${JSON.stringify(
            otherShopProbe.body
          )}`
        )
      } finally {
        await adminContext2.close()
      }

      const otherShopContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
      const otherShopPage = await otherShopContext.newPage()
      const otherShopErrors = []
      otherShopPage.on('pageerror', (e) => otherShopErrors.push(e.message))
      try {
        await loginOn(otherShopPage, B33_OTHER_SHOP_LOGIN, B33_OTHER_SHOP_PASSWORD)
        const deniedProbe = await apiProbe(
          otherShopPage,
          `/api/characters/${b33.npcId}/effective-attrs`,
          'GET'
        )
        must(
          deniedProbe.status === 403 && deniedProbe.body?.code === 40302,
          `他店店家读别人 NPC 卡的有效属性应被拒 403/40302（§40.3 复用 CharacterUseAccess）：实际 ${deniedProbe.status}/${JSON.stringify(
            deniedProbe.body
          )}`
        )
        must(
          otherShopErrors.length === 0,
          `他店店家负控链路不该有未捕获异常：${otherShopErrors.join(' | ')}`
        )
      } finally {
        await otherShopContext.close()
      }

      must(playerErrors.length === 0, `玩家侧 effective-attrs 链路不该有未捕获异常：${playerErrors.join(' | ')}`)
    } finally {
      await playerContext.close()
    }

    await page.screenshot({ path: path.join(OUT, '62-effective-attrs-battle-player.png') })
    must(adminErrors.length === 0, `管理员准备战斗技能这条链路不该有未捕获异常：${adminErrors.join(' | ')}`)
    const freshErrors = pageErrors.slice(before)
    must(freshErrors.length === 0, `战斗内有效属性 / 玩家侧端点这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
  }
)

// =====================================================================================
// 跨战斗角色状态 + 战斗外指名目标（`docs/接口契约.md` §41.3 / §41.4 / §41.6）
// 覆盖范围（§41.6，冒烟 62 → 64；**既有 62 条一个字都没改**，下面是追加的第 63、64 条）：
//
//   63（战役内给别的卡上状态 + 回合递减）：管理员建**主动**技能（效果「力量 +3」、持续 2 回合、消耗 0）→
//     店家在**战役角色卡页**对**玩家卡**施放（施放者 = 店家的 NPC 卡，目标在面板里选玩家卡）→
//     玩家卡 `effective-attrs` 力量 +3 且「属性来源」含「状态 · 剩余 2 回合」；
//     进战斗（该玩家卡参战）打「下一回合」→ 剩余 1 → 再下一回合 → 状态从明细消失、力量回基础。
//
//   64（战斗外使用物品给队友 + 负控）：店家给玩家卡使用消耗品（治疗 10）→ 玩家卡 HP 上升、
//     消耗来自**施放者（NPC）卡**；负控：① 他店店家调战役内施放 → 403/40302；
//     ② 跨战役目标 → 404/40414；③ 被动技能施放 → 409/40938。
//
// 依赖的接口（契约 §41.3，后端已实现）：
//   POST /api/campaigns/{cid}/characters/{casterCcId}/skills/{characterSkillId}/cast  body {targetCampaignCharacterId}
//   POST /api/campaigns/{cid}/characters/{casterCcId}/items/{characterItemId}/use       body {targetCampaignCharacterId}
//   GET  /api/characters/{id}/effective-attrs（modifiers 新 sourceType = STATE + remainingRounds）
//   POST /api/battles/{battleId}/rounds/next（同事务递减参战角色的 T_CHARACTER_STATE）
//   既有端点（仅造前置数据）：POST /api/talents|skills、POST /api/npc-characters、POST /api/characters、
//   POST /api/campaigns/{cid}/characters|members、POST /api/battles/{id}/participants
// 判据纪律与既有 64 条一致：**真浏览器点击 + 接口真值双证据**；名字都带 `RUN`，重跑不撞名。
// =====================================================================================

const B34_RACE_NAME = `批次34冒烟种族-${RUN}`
const B34_SKILL_NAME = `批次34力量状态技-${RUN}`
const B34_PASSIVE_NAME = `批次34被动技-${RUN}`
const B34_ITEM_NAME = `批次34治疗药-${RUN}`
const B34_BACKPACK_NAME = `批次34背包-${RUN}`
const B34_NPC_NAME = `批次34冒烟NPC施放者-${RUN}`
const B34_NPC2_NAME = `批次34冒烟NPC他战役-${RUN}`
const B34_PLAYER_CARD = `批次34冒烟玩家卡-${RUN}`

const B34_SCENARIO_NAME = `批次34冒烟剧本-${RUN}`
const B34_CHAPTER_NAME = `批次34冒烟章节-${RUN}`
const B34_CAMPAIGN_NAME = `批次34冒烟战役-${RUN}`
const B34_MAP_NAME = `批次34冒烟地图-${RUN}`
const B34_SECOND_CAMPAIGN_NAME = `批次34冒烟第二战役-${RUN}`
const B34_OTHER_SHOP_LOGIN = `b34other${RUN}`
const B34_OTHER_SHOP_PASSWORD = 'B34Other12345'

/**
 * 第 63 / 64 条共享的本轮对象（同一战役 / 同一场战斗 / 同一张玩家卡）。
 *
 * 数值构造（都满足建卡规则「五项同给、Σ(属性 − 种族值) = 10」）：
 * - 种族：力量族值 50、体质族值 5；NPC 力量 60 / 体质 5（生命 5）；玩家卡 力量 55 / 体质 10（生命 10）；
 * - 玩家卡用玩家账号自己建，所以施放后卡的**基础力量 55**，加状态 3 → 58，到期回 55。
 */
const b34 = {
  raceId: '',
  skillId: '',
  passiveSkillId: '',
  itemId: '',
  backpackDefId: '',
  scenarioId: '',
  campaignId: '',
  mapId: '',
  battleId: '',
  npcId: '',
  ccNpc: '',
  /** NPC 主动技能的角色技能行 ID（战役内施放端点收它）。 */
  npcSkillRowId: '',
  /** NPC 被动技能的角色技能行 ID（负控 ③：施放 → 40938）。 */
  npcPassiveRowId: '',
  /** NPC 持有消耗品的行 ID（断言「消耗来自施放者卡」）。 */
  npcItemRowId: '',
  playerUserId: '',
  playerCardId: '',
  ccPlayer: '',
  secondCampaignId: '',
  ccSecond: ''
}

/** ：进战役桌面 → 打开主持区 → 选中本轮唯一那场战斗（等详情回显 battleId）。 */
async function b34OpenBattlePage() {
  await b52OpenHostPanel(b34.campaignId)
  await page.locator('[data-testid="board-host-table"] .el-table__row').first().waitFor({ state: 'visible', timeout: 15000 })
  await page.locator('[data-testid="board-host-table"] .el-table__row').first().locator('button').first().click()
  await page.waitForFunction(
    (id) => document.querySelector('[data-testid="board-host-detail"]')?.textContent?.includes(id),
    b34.battleId,
    { timeout: 15000 }
  )
}

/** ：等「属性来源」里某来源行的「（剩余 N 回合）」变成期望值（刷新是异步的）。 */
async function b34WaitModifierRounds(pageRef, sourceName, expected, timeout = 15000) {
  let actual = ''
  const deadline = Date.now() + timeout
  while (Date.now() < deadline) {
    const row = pageRef
      .locator('[data-testid="effective-modifier-table"] .el-table__row')
      .filter({ hasText: sourceName })
      .first()
    actual = ((await row.locator('[data-testid="effective-modifier-rounds"]').innerText().catch(() => '')) ?? '').trim()
    if (actual === expected) {
      return actual
    }
    await pageRef.waitForTimeout(120)
  }
  return actual
}

// ---------- 第 63 条（§41.6 战役内给别的卡上状态 + 战役回合递减） ----------
await check(
  '批次34：管理员建「力量+3/2回合」主动技能 → 战役角色卡页对玩家卡施放（目标=玩家卡）→ 玩家卡有效力量+3 且明细含「状态 · 剩余 2 回合」→ 战斗 rounds/next 后剩余 1 → 再 next 后状态消失、力量回基础（§41.3 / §41.4 / §41.6 / D56）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 管理员：种族（力量族值 50 / 体质族值 5）+ 主动技能（力量+3、2 回合、消耗 0）
    //              + 被动技能（负控用）+ 治疗消耗品（第 64 条）+ 背包 ----------
    const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const adminPage = await adminContext.newPage()
    const adminErrors = []
    adminPage.on('pageerror', (e) => adminErrors.push(e.message))
    try {
      await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      b34.raceId = await b32CreateRace(adminPage, B34_RACE_NAME, {
        strength: 50,
        constitution: 5,
        spirit: 0,
        agility: 0,
        charm: 0
      })
      b34.skillId = await b33CreateSkill(
        adminPage,
        B34_SKILL_NAME,
        'ACTIVE',
        [{ attrCode: 'STRENGTH', numValue: 3 }],
        { buffRounds: 2 }
      )
      b34.passiveSkillId = await b33CreateSkill(
        adminPage,
        B34_PASSIVE_NAME,
        'PASSIVE',
        [{ attrCode: 'AGILITY', numValue: 1 }]
      )
      b34.itemId = await b32CreateItem(adminPage, {
        itemName: B34_ITEM_NAME,
        itemType: 'CONSUMABLE',
        armorPart: null,
        volume: 0,
        capacity: null,
        itemDesc: null,
        effectDesc: null,
        healAmount: 10,
        stackable: 0,
        isCurrency: 0,
        effects: []
      })
      b34.backpackDefId = await b32CreateItem(adminPage, {
        itemName: B34_BACKPACK_NAME,
        itemType: 'BACKPACK',
        armorPart: null,
        volume: 0,
        capacity: 20,
        itemDesc: null,
        effectDesc: null,
        healAmount: 0,
        stackable: 0,
        isCurrency: 0,
        effects: []
      })
    } finally {
      await adminContext.close()
    }
    must(
      !!b34.raceId && !!b34.skillId && !!b34.passiveSkillId && !!b34.itemId && !!b34.backpackDefId,
      '管理员准备种族 / 技能 / 物品定义失败（第 63 条的前置）'
    )

    // ---------- ② 店家：本轮剧本 / 章节 / 战役 / 地图 ----------
    const fresh = await b26CreateScenarioCampaignMap({
      scenarioName: B34_SCENARIO_NAME,
      chapterName: B34_CHAPTER_NAME,
      campaignName: B34_CAMPAIGN_NAME,
      mapName: B34_MAP_NAME,
      rowCount: 3,
      colCount: 4
    })
    must(!!fresh.campaignId && !!fresh.mapId && !!fresh.scenarioId, `本轮战役 / 地图应已建好：${JSON.stringify(fresh)}`)
    b34.scenarioId = fresh.scenarioId
    b34.campaignId = fresh.campaignId
    b34.mapId = fresh.mapId

    // ---------- ③ 店家的 NPC 施放者卡：力量 60 / 体质 5（种族 50/5 + 分配 10/0）→ 配主动 + 被动技能，持治疗药 ----------
    b34.npcId = await b32CreateNpc(B34_NPC_NAME, b34.raceId, {
      strength: 60,
      constitution: 5,
      spirit: 0,
      agility: 0,
      charm: 0
    })
    b34.ccNpc = await b31PlaceCard(page, b34.campaignId, b34.npcId, '施放者 NPC')
    b34.npcSkillRowId = await b32EquipSkill(b34.npcId, b34.skillId)
    b34.npcPassiveRowId = await b32EquipSkill(b34.npcId, b34.passiveSkillId)
    await b32EquipBackpack(b34.npcId, b34.backpackDefId)
    const itemRow = await b32AddItem(b34.npcId, b34.itemId, 1)
    b34.npcItemRowId = itemRow.characterItemId
    must(
      !!b34.ccNpc && !!b34.npcSkillRowId && !!b34.npcPassiveRowId && !!b34.npcItemRowId,
      '施放者 NPC 的放卡 / 装配 / 物品准备失败（第 63、64 条的前置）'
    )

    // ---------- ④ 玩家卡：玩家自己建（带种族与数值）+ 启用；店家拉人进团；玩家放卡进战役 ----------
    const playerContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const playerPage = await playerContext.newPage()
    const playerErrors = []
    playerPage.on('pageerror', (e) => playerErrors.push(e.message))
    try {
      await loginOn(playerPage, PLAYER_USER, PLAYER_USER_PASSWORD)
      const me = await b31Ok(playerPage, '/api/users/me', 'GET', undefined, '读玩家账号')
      b34.playerUserId = me?.userId ?? ''
      must(!!b34.playerUserId, `读玩家 userId 失败（放卡 / 拉人前置）：${JSON.stringify(me)}`)

      const card = await b31Ok(
        playerPage,
        '/api/characters',
        'POST',
        {
          characterName: B34_PLAYER_CARD,
          // （契约 §63.4）：补必填的 gender（raceId 由本条显式指定）
          gender: 'M',
          raceId: b34.raceId,
          strength: 55,
          constitution: 10,
          spirit: 0,
          agility: 0,
          charm: 0
        },
        '玩家建带数值的角色卡'
      )
      b34.playerCardId = card.characterId
      await b31Ok(playerPage, `/api/characters/${b34.playerCardId}/enable`, 'POST', undefined, '启用玩家卡')

      await b31Ok(
        page,
        `/api/campaigns/${b34.campaignId}/members`,
        'POST',
        { userId: b34.playerUserId },
        '店家拉玩家进团'
      )
      const placed = await b31Ok(
        playerPage,
        `/api/campaigns/${b34.campaignId}/characters`,
        'POST',
        { characterId: b34.playerCardId },
        '玩家把卡放进战役'
      )
      b34.ccPlayer = placed.campaignCharacterId
      must(
        !!b34.playerCardId && !!b34.ccPlayer && placed.status === 'ACTIVE',
        `玩家卡放进战役后应是「在用」：${JSON.stringify(placed)}`
      )

      // ---------- ⑤ 建战斗 + 双方参战（第 63 条的回合递减要求玩家卡在本战斗参战名单里） ----------
      const battle = await b31Ok(
        page,
        `/api/campaigns/${b34.campaignId}/battles`,
        'POST',
        { mapId: b34.mapId },
        '建战斗'
      )
      b34.battleId = battle.battleId
      await b31Ok(page, `/api/battles/${b34.battleId}/participants`, 'POST', { campaignCharacterId: b34.ccNpc }, '加 NPC 参战')
      await b31Ok(
        page,
        `/api/battles/${b34.battleId}/participants`,
        'POST',
        { campaignCharacterId: b34.ccPlayer },
        '加玩家卡参战'
      )
      must(!!b34.battleId, '战斗准备失败（第 63 条前置）')

      // ---------- ⑥ 战役角色卡页：NPC 行「战斗外施放」→ 目标选玩家卡 → 施放（可见确认框 + 响应） ----------
      await page.goto(`${BASE}/campaigns/${b34.campaignId}/characters`, { waitUntil: 'domcontentloaded' })
      await page.locator('[data-testid="cc-table"]').waitFor({ state: 'visible', timeout: 15000 })
      const npcRow = page
        .locator('[data-testid="cc-table"] .el-table__row')
        .filter({ hasText: B34_NPC_NAME })
        .first()
      await npcRow.waitFor({ state: 'visible', timeout: 15000 })
      await npcRow.locator('[data-testid="cc-abilities"]').click()
      const abilitiesDialog = page.locator('[data-testid="cc-abilities-dialog"]')
      await abilitiesDialog.waitFor({ state: 'visible', timeout: 15000 })
      const panel = abilitiesDialog.locator('[data-testid="ability-panel"]')
      await panel.waitFor({ state: 'visible', timeout: 15000 })

      // 目标候选 = 本战役在用卡（固定战役）：等玩家卡出现再选
      const castTargetSelect = panel.locator('[data-testid="ability-cast-target"]')
      await b27ReadSelectOptions(page, castTargetSelect, (texts) =>
        texts.some((t) => t.includes(B34_PLAYER_CARD))
      )
      await pickSelectByText(page, castTargetSelect, B34_PLAYER_CARD)
      const skillRow = b30Row(panel, 'skill-table', B34_SKILL_NAME)
      await skillRow.waitFor({ state: 'visible', timeout: 15000 })

      const castRespPromise = page.waitForResponse(
        (r) =>
          r.url().includes(`/api/campaigns/${b34.campaignId}/characters/${b34.ccNpc}/skills/`) &&
          r.url().endsWith('/cast') &&
          r.request().method() === 'POST'
      )
      await skillRow.locator('[data-testid="skill-cast"]').click()
      const confirmBox = page.locator('.el-message-box')
      await confirmBox.waitFor({ state: 'visible', timeout: 15000 })
      const confirmText = (await confirmBox.innerText()).replace(/\s+/g, ' ').trim()
      must(
        confirmText.includes('会生成角色状态') &&
          confirmText.includes('战斗外施放只扣点') &&
          confirmText.includes('不产生战斗效果'),
        `施放确认框应保留「只扣点、不产生战斗效果」并补一句「会生成角色状态」（§41.6）：实际「${confirmText}」`
      )
      await confirmBox.getByRole('button', { name: '确定施放' }).click()
      const castResp = await castRespPromise
      const castBody = await castResp.json()
      must(
        castResp.status() === 200 && castBody?.code === 0,
        `战役内施放应成功（§41.3）：${castResp.status()}/${JSON.stringify(castBody)}`
      )
      const castState = (castBody?.data?.states ?? [])[0]
      must(
        castBody?.data?.characterId === b34.npcId &&
          castBody?.data?.characterSkillId === b34.npcSkillRowId &&
          (castBody?.data?.states ?? []).length === 1 &&
          castState?.characterId === b34.playerCardId &&
          castState?.attrCode === 'STRENGTH' &&
          castState?.modifierValue === 3 &&
          castState?.remainingRounds === 2 &&
          castState?.status === 'ACTIVE',
        `SkillCastView 应是「施放者 = NPC / 状态挂在玩家卡上（力量 +3、剩余 2 回合、ACTIVE）」（§41.3）：实际 ${JSON.stringify(
          castBody?.data
        )}`
      )
      const castHint = panel.locator('[data-testid="ability-cast-hint"]')
      await castHint.waitFor({ state: 'visible', timeout: 15000 })
      const castHintText = (await castHint.innerText()).replace(/\s+/g, ' ').trim()
      must(
        castHintText.includes('力量 +3') &&
          castHintText.includes('剩余 2 回合') &&
          castHintText.includes(B34_PLAYER_CARD),
        `施放成功的可见回执应报目标 + 生成的角色状态（力量 +3 / 剩余 2 回合）：实际「${castHintText}」`
      )
      await abilitiesDialog.locator('.el-dialog__headerbtn').first().click()
      await abilitiesDialog.waitFor({ state: 'hidden', timeout: 15000 })

      // ---------- ⑦ 玩家侧：详情抽屉「有效属性」力量 55 → 58，来源明细含「状态 · 剩余 2 回合」 ----------
      await playerPage.goto(`${BASE}/my-characters`, { waitUntil: 'domcontentloaded' })
      const playerCardRow = playerPage
        .locator('.el-table__row')
        .filter({ hasText: B34_PLAYER_CARD })
        .first()
      await playerCardRow.waitFor({ state: 'visible', timeout: 15000 })
      await playerCardRow.getByRole('button', { name: '详情' }).click()
      const detailDrawer = playerPage.locator('.el-drawer').first()
      await detailDrawer.waitFor({ state: 'visible', timeout: 15000 })
      await detailDrawer.locator('[data-testid="my-card-effective-attrs"]').waitFor({ state: 'visible', timeout: 15000 })
      const strengthAfterCast = await b33WaitEffectiveText(playerPage, 'effective-attr-strength', '58')
      must(
        strengthAfterCast === '58',
        `战外施放后玩家卡有效力量应是 基础 55 + 3 = 58（§41.4 第 2 条）：实际「${strengthAfterCast}」`
      )
      const stateRow = detailDrawer
        .locator('[data-testid="effective-modifier-table"] .el-table__row')
        .filter({ hasText: B34_SKILL_NAME })
        .first()
      await stateRow.waitFor({ state: 'visible', timeout: 15000 })
      const stateType = ((await stateRow.locator('[data-testid="effective-modifier-type"]').innerText()) ?? '').trim()
      const stateAttr = ((await stateRow.locator('[data-testid="effective-modifier-attr"]').innerText()) ?? '').trim()
      const stateValue = ((await stateRow.locator('[data-testid="effective-modifier-value"]').innerText()) ?? '').trim()
      const stateRounds = ((await stateRow.locator('[data-testid="effective-modifier-rounds"]').innerText()) ?? '').trim()
      must(stateType === '状态', `「属性来源」的类别应显示「状态」（sourceType = STATE，§41.6）：实际「${stateType}」`)
      must(
        stateAttr === '力量' && stateValue === '+3',
        `「属性来源」应显示「力量 +3」：实际「${stateAttr} ${stateValue}」`
      )
      must(
        stateRounds === '（剩余 2 回合）',
        `状态来源应显示「（剩余 2 回合）」（§41.6）：实际「${stateRounds}」`
      )

      const viewAfterCast = await b31Ok(
        playerPage,
        `/api/characters/${b34.playerCardId}/effective-attrs`,
        'GET',
        undefined,
        '玩家读自己卡的有效属性'
      )
      const stateModifier = (viewAfterCast?.modifiers ?? []).find((m) => m.sourceType === 'STATE')
      must(
        viewAfterCast?.base?.strength === 55 &&
          viewAfterCast?.effective?.strength === 58 &&
          stateModifier?.remainingRounds === 2 &&
          stateModifier?.attrCode === 'STRENGTH' &&
          stateModifier?.value === 3,
        `effective-attrs 应回 base.strength 55 / effective.strength 58 / STATE(STRENGTH,+3,剩余 2)（§41.3）：实际 ${JSON.stringify(
          viewAfterCast
        )}`
      )

      // ---------- ⑧ 进战斗 → round/next：角色状态递减到 1（明细可见「剩余 1 回合」） ----------
      await b34OpenBattlePage()
      const next1Promise = page.waitForResponse(
        (r) => r.url().includes(`/api/battles/${b34.battleId}/rounds/next`) && r.request().method() === 'POST'
      )
      await page.locator('[data-testid="board-host-next-round"]').click()
      const next1 = await next1Promise
      const next1Body = await next1.json()
      must(
        next1.status() === 200 && next1Body?.code === 0,
        `「下一回合」应成功（§41.4 第 3 条）：${next1.status()}/${JSON.stringify(next1Body)}`
      )
      await playerPage.locator('[data-testid="effective-attrs-refresh"]').click()
      const roundsAfter1 = await b34WaitModifierRounds(playerPage, B34_SKILL_NAME, '（剩余 1 回合）')
      must(
        roundsAfter1 === '（剩余 1 回合）',
        `第一次 rounds/next 后角色状态剩余回合应从 2 → 1（§41.4 第 3 条）：实际「${roundsAfter1}」`
      )
      must(
        (await b33WaitEffectiveText(playerPage, 'effective-attr-strength', '58')) === '58',
        '剩余 1 回合时状态仍生效：玩家卡有效力量应仍是 58'
      )

      // ---------- ⑨ 再 round/next → 状态到期；明细消失、有效力量回基础 55 ----------
      const next2Promise = page.waitForResponse(
        (r) => r.url().includes(`/api/battles/${b34.battleId}/rounds/next`) && r.request().method() === 'POST'
      )
      await page.locator('[data-testid="board-host-next-round"]').click()
      const next2 = await next2Promise
      must(
        next2.status() === 200 && (await next2.json())?.code === 0,
        `第二次「下一回合」应成功（§41.4 第 3 条）`
      )
      await playerPage.locator('[data-testid="effective-attrs-refresh"]').click()
      const strengthAfterExpire = await b33WaitEffectiveText(playerPage, 'effective-attr-strength', '55')
      must(
        strengthAfterExpire === '55',
        `角色状态到期后有效力量应回到基础 55（§41.4 第 2 条「0 回合 / EXPIRED 不计」）：实际「${strengthAfterExpire}」`
      )
      const emptySource = playerPage.locator('[data-testid="effective-modifier-empty"]')
      await emptySource.waitFor({ state: 'visible', timeout: 15000 })
      must(
        (await emptySource.innerText()).includes('无额外加成'),
        '状态到期后「属性来源」应显示「无额外加成」（这条玩家卡没有其它常驻来源，§41.4 第 7 条）'
      )
      must(
        (await detailDrawer
          .locator('[data-testid="effective-modifier-table"] .el-table__row')
          .filter({ hasText: B34_SKILL_NAME })
          .count()) === 0,
        '状态到期后「属性来源」里不应再出现该技能的行（EXPIRED 状态不返回，§41.3）'
      )
      const viewAfterExpire = await b31Ok(
        playerPage,
        `/api/characters/${b34.playerCardId}/effective-attrs`,
        'GET',
        undefined,
        '玩家再读有效属性（状态到期后）'
      )
      must(
        viewAfterExpire?.effective?.strength === 55 &&
          (viewAfterExpire?.modifiers ?? []).every((m) => m.sourceType !== 'STATE'),
        `状态到期后 effective-attrs 不应再有 STATE 明细、effective.strength 回 55（§41.3）：实际 ${JSON.stringify(
          viewAfterExpire
        )}`
      )

      await playerPage.screenshot({ path: path.join(OUT, '63-character-state-player-detail.png') })
      must(playerErrors.length === 0, `玩家卡详情这条链路不该有未捕获异常：${playerErrors.join(' | ')}`)
    } finally {
      await playerContext.close()
    }

    await page.screenshot({ path: path.join(OUT, '63-character-state-campaign-cast.png') })
    must(adminErrors.length === 0, `管理员准备技能 / 物品这条链路不该有未捕获异常：${adminErrors.join(' | ')}`)
    const freshErrors = pageErrors.slice(before)
    must(freshErrors.length === 0, `战役内施放 + 角色状态展示这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
  }
)

// ---------- 第 64 条（§41.6 战斗外给队友用物品 + 负控） ----------
await check(
  '批次34：战役角色卡页用消耗品治疗玩家卡（HP 上升、消耗来自施放者卡）+ 负控：他店店家调战役内施放 403/40302、跨战役目标 404/40414、被动技能 409/40938（§41.3 / §41.4 / §41.6 / D56）',
  async () => {
    must(
      !!b34.campaignId && !!b34.battleId && !!b34.npcId && !!b34.playerCardId && !!b34.ccNpc && !!b34.ccPlayer,
      '第 63 条应先建好战役 / 战斗 / 施放者 NPC / 玩家卡（本条依赖它们）'
    )
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 前置：先把玩家卡打到生命 ≤ 0，才看得到「治疗让 HP 上升」（满血治疗会被封顶成不变） ----------
    // SKILL_DAMAGE 的伤害 = 攻方力量 + 精神 − 目标体质 − 魅力 = 60 + 0 − 10 − 0 = 50 > 玩家卡生命 10
    const strike = await b31Ok(
      page,
      `/api/battles/${b34.battleId}/actions`,
      'POST',
      {
        actionType: 'SKILL_DAMAGE',
        actorCampaignCharacterId: b34.ccNpc,
        targetCampaignCharacterId: b34.ccPlayer,
        skillId: b34.skillId
      },
      '把玩家卡打到生命 ≤ 0'
    )
    must(
      strike?.isHit === 1 && Number(strike?.healthAfter) <= 0,
      `玩家卡应被打到生命 ≤ 0（治疗前 HP 必须低于上限）：实际 ${JSON.stringify(strike)}`
    )

    // ---------- ② 战役角色卡页：NPC 行「战斗外使用」→ 目标选玩家卡 → 使用消耗品 ----------
    await page.goto(`${BASE}/campaigns/${b34.campaignId}/characters`, { waitUntil: 'domcontentloaded' })
    await page.locator('[data-testid="cc-table"]').waitFor({ state: 'visible', timeout: 15000 })
    const npcRow = page
      .locator('[data-testid="cc-table"] .el-table__row')
      .filter({ hasText: B34_NPC_NAME })
      .first()
    await npcRow.waitFor({ state: 'visible', timeout: 15000 })
    await npcRow.locator('[data-testid="cc-items"]').click()
    const itemsDialog = page.locator('[data-testid="cc-items-dialog"]')
    await itemsDialog.waitFor({ state: 'visible', timeout: 15000 })
    const panel = itemsDialog.locator('[data-testid="npc-items-panel"]')
    await panel.waitFor({ state: 'visible', timeout: 15000 })
    await panel.locator('[data-testid="npc-items-summary"]').waitFor({ state: 'visible', timeout: 15000 })

    const useTargetSelect = panel.locator('[data-testid="npc-items-use-target"]')
    await b27ReadSelectOptions(page, useTargetSelect, (texts) =>
      texts.some((t) => t.includes(B34_PLAYER_CARD))
    )
    await pickSelectByText(page, useTargetSelect, B34_PLAYER_CARD)
    const consumableRow = panel.locator('.npc-items-row').filter({ hasText: B34_ITEM_NAME }).first()
    await consumableRow.waitFor({ state: 'visible', timeout: 15000 })

    const useRespPromise = page.waitForResponse(
      (r) =>
        r.url().includes(`/api/campaigns/${b34.campaignId}/characters/${b34.ccNpc}/items/`) &&
        r.url().endsWith('/use') &&
        r.request().method() === 'POST'
    )
    await consumableRow.locator('[data-testid="npc-items-use"]').click()
    const useResp = await useRespPromise
    const useBody = await useResp.json()
    must(
      useResp.status() === 200 && useBody?.code === 0,
      `战役内使用消耗品应成功（§41.3 第 4 行）：${useResp.status()}/${JSON.stringify(useBody)}`
    )
    must(
      useBody?.data?.characterItemId === b34.npcItemRowId &&
        useBody?.data?.characterId === b34.playerCardId &&
        useBody?.data?.itemName === B34_ITEM_NAME &&
        // 治疗前 HP 由前置步骤（打到 ≤0）决定；这里只钉「治疗结果 = 10」与「消耗 / 可战斗」，
        // 避免把前置步骤的实现细节重复断言成判据。
        Number(useBody?.data?.healthBefore) <= 10 &&
        useBody?.data?.healthAfter === 10 &&
        useBody?.data?.quantityLeft === 0 &&
        useBody?.data?.combatStatus === 'FIGHTABLE',
      `ItemUseView 应是「消耗施放者那件物品 / 治疗目标玩家卡：生命 → 10 / 剩余 0 件 / 可战斗」（§41.3 / §41.4 第 6 条）：实际 ${JSON.stringify(
        useBody?.data
      )}`
    )
    const useHint = panel.locator('[data-testid="npc-items-use-hint"]')
    await useHint.waitFor({ state: 'visible', timeout: 15000 })
    const useHintText = (await useHint.innerText()).replace(/\s+/g, ' ').trim()
    must(
      useHintText.includes('→ 10') && useHintText.includes('剩余 0 件') && useHintText.includes(B34_PLAYER_CARD),
      `使用成功的可见回执应显示治疗结果、剩余件数与目标卡名：实际「${useHintText}」`
    )

    // 消耗来自**施放者卡**：NPC 那件消耗品不再是 HELD
    const npcItems = await b31Ok(
      page,
      `/api/characters/${b34.npcId}/items`,
      'GET',
      undefined,
      '读施放者卡的物品'
    )
    must(
      !(npcItems?.items ?? []).some((row) => row.itemId === b34.itemId && row.status === 'HELD'),
      `消耗应来自施放者卡：NPC 的治疗药不应再是 HELD（§41.4 第 6 条 + §41.3 权限细则）：实际 ${JSON.stringify(
        npcItems?.items
      )}`
    )

    // 玩家卡 HP 真的变了 + 本战役那行恢复可战斗
    const playerContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const playerPage = await playerContext.newPage()
    const playerErrors = []
    playerPage.on('pageerror', (e) => playerErrors.push(e.message))
    try {
      await loginOn(playerPage, PLAYER_USER, PLAYER_USER_PASSWORD)
      const playerCard = await b31Ok(
        playerPage,
        `/api/characters/${b34.playerCardId}`,
        'GET',
        undefined,
        '玩家读自己的卡（拿生命值）'
      )
      must(
        playerCard?.healthPoint === 10,
        `战役内治疗后玩家卡生命值应是 10（治疗量 10、上限 10）：实际 ${playerCard?.healthPoint}`
      )
      must(playerErrors.length === 0, `玩家读卡链路不该有未捕获异常：${playerErrors.join(' | ')}`)
    } finally {
      await playerContext.close()
    }
    const ccRows = await b31Ok(
      page,
      `/api/campaigns/${b34.campaignId}/characters`,
      'GET',
      undefined,
      '读战役角色卡（拿玩家卡战斗状态）'
    )
    const playerCcRow = (ccRows ?? []).find((row) => row.campaignCharacterId === b34.ccPlayer)
    must(
      playerCcRow?.combatStatus === 'FIGHTABLE',
      `治疗后玩家卡在本战役应恢复「可战斗」（§41.4 第 6 条 / §41.3）：实际 ${JSON.stringify(playerCcRow)}`
    )

    // ---------- ③ 负控 ①：他店店家调战役内施放端点 → 403 / 40302 ----------
    const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const adminPage = await adminContext.newPage()
    try {
      await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      // 建店需要**启用**组：匿名端点只返回启用组（§29.3），取第一组
      const groupsProbe = await anonymousRequest(adminPage, '/api/shop-groups', 'GET')
      const group = (groupsProbe.body?.data ?? [])[0]
      must(!!group?.groupId, `建「他店店家」需要一个启用组：${JSON.stringify(groupsProbe.body)}`)
      const otherShopProbe = await apiProbe(adminPage, '/api/admin/shops', 'POST', {
        loginName: B34_OTHER_SHOP_LOGIN,
        password: B34_OTHER_SHOP_PASSWORD,
        groupId: group.groupId,
        nickname: `批次34他店-${RUN}`
      })
      must(
        (otherShopProbe.status === 200 || otherShopProbe.status === 201) && otherShopProbe.body?.code === 0,
        `管理员建「他店店家」账号失败（负控前置）：${otherShopProbe.status}/${JSON.stringify(otherShopProbe.body)}`
      )
    } finally {
      await adminContext.close()
    }
    const otherShopContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const otherShopPage = await otherShopContext.newPage()
    const otherShopErrors = []
    otherShopPage.on('pageerror', (e) => otherShopErrors.push(e.message))
    try {
      await loginOn(otherShopPage, B34_OTHER_SHOP_LOGIN, B34_OTHER_SHOP_PASSWORD)
      const denied = await apiProbe(
        otherShopPage,
        `/api/campaigns/${b34.campaignId}/characters/${b34.ccNpc}/skills/${b34.npcSkillRowId}/cast`,
        'POST',
        { targetCampaignCharacterId: b34.ccPlayer }
      )
      must(
        denied.status === 403 && denied.body?.code === 40302,
        `他店店家调战役内施放端点应被拒 403/40302（§41.3 / §41.6 负控①）：实际 ${denied.status}/${JSON.stringify(
          denied.body
        )}`
      )
      must(otherShopErrors.length === 0, `他店店家负控链路不该有未捕获异常：${otherShopErrors.join(' | ')}`)
    } finally {
      await otherShopContext.close()
    }

    // ---------- ④ 负控 ②：跨战役目标 → 404 / 40414 ----------
    // 现建第二个战役 + 另一张 NPC 卡（目标在该战役里是在用，但不是本战役的卡）
    const secondCampaign = await b31Ok(
      page,
      '/api/campaigns',
      'POST',
      { campaignName: B34_SECOND_CAMPAIGN_NAME, scenarioId: b34.scenarioId },
      '建第二战役（跨战役目标前置）'
    )
    b34.secondCampaignId = secondCampaign.campaignId
    const npc2 = await b31CreateNpc(B34_NPC2_NAME, {
      strength: 5,
      constitution: 3,
      spirit: 1,
      agility: 1,
      charm: 0
    })
    b34.ccSecond = await b31PlaceCard(page, b34.secondCampaignId, npc2, '第二战役 NPC')
    const crossTarget = await apiProbe(
      page,
      `/api/campaigns/${b34.campaignId}/characters/${b34.ccNpc}/skills/${b34.npcSkillRowId}/cast`,
      'POST',
      { targetCampaignCharacterId: b34.ccSecond }
    )
    must(
      crossTarget.status === 404 && crossTarget.body?.code === 40414,
      `跨战役目标应被拒 404/40414（§41.3 / §41.6 负控②）：实际 ${crossTarget.status}/${JSON.stringify(
        crossTarget.body
      )}`
    )

    // ---------- ⑤ 负控 ③：被动技能施放 → 409 / 40938 ----------
    const passiveCast = await apiProbe(
      page,
      `/api/campaigns/${b34.campaignId}/characters/${b34.ccNpc}/skills/${b34.npcPassiveRowId}/cast`,
      'POST',
      { targetCampaignCharacterId: b34.ccPlayer }
    )
    must(
      passiveCast.status === 409 && passiveCast.body?.code === 40938,
      `被动技能施放应被拒 409/40938（§41.4 第 7 条 / §41.6 负控③）：实际 ${passiveCast.status}/${JSON.stringify(
        passiveCast.body
      )}`
    )

    await page.screenshot({ path: path.join(OUT, '64-campaign-item-use-negative.png') })
    const freshErrors = pageErrors.slice(before)
    must(freshErrors.length === 0, `战役内使用物品 + 负控这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
  }
)

// =====================================================================================
// 契约 §42.3 / §42.4 / §42.5 / §42.6：第 65 / 66 条
//
// 65（建 → 挂 → 发布 → 快照 → 回退草稿仍锁）：
//   管理员建「同组店家」→ 该店家建世界观（标题 + 正文）→ 新建剧本并挂载 →
//   详情 LIVE + 实时正文 → 发布 → SNAPSHOT +「已冻结」且正文 = 快照原文 →
//   改世界观正文 → 剧本详情仍显示快照原文 → 回退草稿 → GET 仍 SNAPSHOT / 已冻结，
//   换挂 / 解挂 → 409/40940（§42.4.4 实现期修订：**有快照 → SNAPSHOT**，与剧本状态无关）。
//
// 66（授权 + 停用 + 转让 + 负控）：
//   A 授权同组店家 B → B 的 attachable /「授权给我的」都出现该世界观 → B 挂载成功 →
//   A 停用 → B 新挂（创建表单**就地**提示）409/40939、已挂剧本照常发布成功 →
//   A 转让给 B → 详情创建者变 B；负控：未授权 / 别组店家挂载 → 403/40306；
//   A 转让后非创建者编辑 / 启停 / 授权 → 403/40302。
//
// 错误码按实现期修订：**40306**（`WORLDVIEW_NOT_AUTHORIZED`，原 40304 已被建筑复制授权占用）。
// 判据纪律与既有 64 条一致：**真浏览器点击 + 接口真值双证据**；名字都带 `RUN`，重跑不撞名。
// =====================================================================================

const B35_GROUP_SAME = `批次35同组-${RUN}`
const B35_GROUP_OTHER = `批次35别组-${RUN}`
const B35_CREATOR_LOGIN = `b35creator${RUN}`
/** 密码规则（项目校验）：9 ~ 13 位、同时含英文字母和数字、不得含特殊字符。 */
const B35_CREATOR_PASSWORD = 'B35Creator12'
const B35_SHARED_LOGIN = `b35shared${RUN}`
const B35_SHARED_PASSWORD = 'B35Shared123'
const B35_OTHER_LOGIN = `b35other${RUN}`
const B35_OTHER_PASSWORD = 'B35Other123'

const B35_WORLDVIEW_TITLE = `批次35世界观-${RUN}`
/** 正文带换行 + Markdown 记号：用来证明「按纯文本展示、不渲染」且快照逐字保存。 */
const B35_WORLDVIEW_CONTENT = `批次35世界观正文第一行-${RUN}\n第二行：正文允许 Markdown 语法（**不是标题**），但前端按纯文本展示`
const B35_WORLDVIEW_CONTENT_EDITED = `批次35世界观正文【已改】-${RUN}\n改后的第二行：实时内容变了，剧本快照不应跟着变`
const B35_WORLDVIEW_TITLE_2 = `批次35副世界观-${RUN}`

const B35_SCENARIO = `批次35冒烟A剧本-${RUN}`
const B35_CHAPTER = `批次35冒烟A章节-${RUN}`
const B35_B_SCENARIO = `批次35冒烟B剧本-${RUN}`
const B35_B_CHAPTER = `批次35冒烟B章节-${RUN}`
const B35_B_SCENARIO_2 = `批次35冒烟B新挂剧本-${RUN}`
const B35_OTHER_SCENARIO = `批次35冒烟别组剧本-${RUN}`

/** 第 65 / 66 条共享的本轮对象（A = 创建者，B = 被授权 / 受让的同组店家，C = 别组店家）。 */
const b35 = {
  sameGroupId: '',
  otherGroupId: '',
  creatorUserId: '',
  sharedUserId: '',
  otherUserId: '',
  worldviewId: '',
  /** 第二个世界观：第 65 条「换挂」负控用（已冻结时换到它也应 40940，不能混成 40939）。 */
  worldviewId2: '',
  scenarioId: '',
  bScenarioId: ''
}

/** ：新建一个独立 browser context + page（收集未捕获异常）。 */
async function b35NewSession(label) {
  const sessionContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const sessionPage = await sessionContext.newPage()
  const errors = []
  sessionPage.on('pageerror', (e) => errors.push(`${label}: ${e.message}`))
  return { context: sessionContext, page: sessionPage, errors }
}

/** 管理员造前置：建分组。 */
async function b35CreateGroup(adminPage, groupName) {
  const resp = await apiProbe(adminPage, '/api/admin/shop-groups', 'POST', { groupName })
  must(
    (resp.status === 200 || resp.status === 201) && resp.body?.code === 0 && !!resp.body?.data?.groupId,
    `建分组「${groupName}」失败：${resp.status}/${JSON.stringify(resp.body)}`
  )
  return resp.body.data
}

/** 管理员造前置：建店家（必须给启用分组，§29.3），返回 AdminUserView。 */
async function b35CreateShop(adminPage, loginName, password, groupId, nickname) {
  const resp = await apiProbe(adminPage, '/api/admin/shops', 'POST', { loginName, password, groupId, nickname })
  must(
    (resp.status === 200 || resp.status === 201) && resp.body?.code === 0 && !!resp.body?.data?.userId,
    `建店家「${loginName}」失败：${resp.status}/${JSON.stringify(resp.body)}`
  )
  return resp.body.data
}

/** 轮询接口直到 `want(data)` 为真；超时把最后一次响应打进失败信息。 */
async function b35WaitApi(pageRef, path, want, label, timeout = 20000) {
  let last = null
  const deadline = Date.now() + timeout
  while (Date.now() < deadline) {
    last = await apiProbe(pageRef, path, 'GET')
    if (last.status === 200 && last.body?.code === 0 && want(last.body.data)) {
      return last.body.data
    }
    await pageRef.waitForTimeout(150)
  }
  must(false, `${label}（轮询超时）：${last?.status}/${JSON.stringify(last?.body)}`)
}

/** 等一个 locator 的 innerText 满足条件（字符串 = 包含），返回最后读到的文本。 */
async function b35WaitText(pageRef, locator, want, label, timeout = 15000) {
  let text = ''
  const deadline = Date.now() + timeout
  while (Date.now() < deadline) {
    text = ((await locator.innerText().catch(() => '')) ?? '').trim()
    if (typeof want === 'string' ? text.includes(want) : want(text)) {
      return text
    }
    await pageRef.waitForTimeout(120)
  }
  must(false, `${label}（超时）：实际「${text}」`)
}

/** 打开 /worldviews 并等「我创建的」表格。 */
async function b35OpenWorldviews(pageRef) {
  await pageRef.goto(`${BASE}/worldviews`, { waitUntil: 'domcontentloaded' })
  await pageRef.locator('[data-testid="wv-mine-table"]').waitFor({ state: 'visible', timeout: 15000 })
}

/** 在「我创建的」表里按标题定位那一行。 */
async function b35MineRow(pageRef, title) {
  const row = pageRef.locator('[data-testid="wv-mine-table"] .el-table__row').filter({ hasText: title }).first()
  await row.waitFor({ state: 'visible', timeout: 15000 })
  return row
}

/** 界面：新建世界观（标题 + 正文纯文本域）。 */
async function b35CreateWorldviewViaUi(pageRef, title, content) {
  await b35OpenWorldviews(pageRef)
  await pageRef.locator('[data-testid="wv-create-btn"]').click()
  const dialog = pageRef.locator('.el-dialog').filter({ hasText: '新建世界观' }).first()
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  await dialog.locator('[data-testid="wv-create-title"]').fill(title)
  await dialog.locator('[data-testid="wv-create-content"]').fill(content)
  await dialog.locator('[data-testid="wv-create-submit"]').click()
  await dialog.waitFor({ state: 'hidden', timeout: 15000 })
  await b35MineRow(pageRef, title)
}

/** 界面：编辑世界观正文。 */
async function b35EditWorldviewViaUi(pageRef, title, content) {
  await b35OpenWorldviews(pageRef)
  const row = await b35MineRow(pageRef, title)
  await row.locator('[data-testid="wv-edit"]').click()
  const dialog = pageRef.locator('.el-dialog').filter({ hasText: '编辑世界观' }).first()
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  await dialog.locator('[data-testid="wv-edit-content"]').fill(content)
  await dialog.locator('[data-testid="wv-edit-submit"]').click()
  await dialog.waitFor({ state: 'hidden', timeout: 15000 })
}

/** 界面：停用 / 启用（走确认框）。 */
async function b35ToggleWorldviewViaUi(pageRef, title) {
  await b35OpenWorldviews(pageRef)
  const row = await b35MineRow(pageRef, title)
  await row.locator('[data-testid="wv-toggle"]').click()
  await pageRef.locator('.el-message-box').getByRole('button', { name: '确定' }).click()
}

/** 界面：授权给目标店家，并在授权记录里等那一行出现。 */
async function b35ShareWorldviewViaUi(pageRef, title, toUserId) {
  await b35OpenWorldviews(pageRef)
  const row = await b35MineRow(pageRef, title)
  await row.locator('[data-testid="wv-share"]').click()
  const dialog = pageRef.locator('.el-dialog').filter({ hasText: '授权世界观' }).first()
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  await dialog.locator('[data-testid="wv-share-to"]').fill(toUserId)
  await dialog.locator('[data-testid="wv-share-submit"]').click()
  const shareRow = dialog.locator('[data-testid="wv-share-table"] .el-table__row').filter({ hasText: toUserId }).first()
  await shareRow.waitFor({ state: 'visible', timeout: 15000 })
  // 只点**页脚**的「关闭」：Element Plus 的中文 locale 下，标题栏 X 的 aria-label 也是「关闭」
  await dialog.locator('.el-dialog__footer').getByRole('button', { name: '关闭' }).click()
  await dialog.waitFor({ state: 'hidden', timeout: 15000 })
}

/** 界面：转让给目标店家（二次确认）。 */
async function b35TransferWorldviewViaUi(pageRef, title, toUserId) {
  await b35OpenWorldviews(pageRef)
  const row = await b35MineRow(pageRef, title)
  await row.locator('[data-testid="wv-transfer"]').click()
  const dialog = pageRef.locator('.el-dialog').filter({ hasText: '转让世界观' }).first()
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  await dialog.locator('[data-testid="wv-transfer-to"]').fill(toUserId)
  await dialog.locator('[data-testid="wv-transfer-submit"]').click()
  await pageRef.locator('.el-message-box').getByRole('button', { name: '确认转让' }).click()
  await dialog.waitFor({ state: 'hidden', timeout: 15000 })
}

/** 直调接口造前置：建剧本（可选 worldviewId），返回 scenarioId。 */
async function b35CreateScenario(pageRef, scenarioName, worldviewId) {
  const sc = await b31Ok(
    pageRef,
    '/api/scenarios',
    'POST',
    { scenarioName, ...(worldviewId ? { worldviewId } : {}) },
    `建剧本「${scenarioName}」`
  )
  return sc.scenarioId
}

/** 直调接口造前置：建一章并发布（剧本发布要求章节先发布，§34.2），返回 chapterId。 */
async function b35CreatePublishedChapter(pageRef, scenarioId, chapterName) {
  const ch = await b31Ok(
    pageRef,
    `/api/scenarios/${scenarioId}/chapters`,
    'POST',
    { chapterNo: 1, chapterName, chapterContent: '批次35冒烟章节正文' },
    `建章节「${chapterName}」`
  )
  await b31Ok(pageRef, `/api/chapters/${ch.chapterId}/publish`, 'POST', undefined, `发布章节「${chapterName}」`)
  return ch.chapterId
}

/** 打开剧本详情并等世界观区就绪。 */
async function b35OpenScenarioDetail(pageRef, scenarioId) {
  await pageRef.goto(`${BASE}/scenarios/${scenarioId}`, { waitUntil: 'domcontentloaded' })
  await pageRef.locator('[data-testid="scenario-worldview"]').waitFor({ state: 'visible', timeout: 15000 })
  await pageRef.locator('[data-testid="scenario-wv-source"]').waitFor({ state: 'visible', timeout: 15000 })
}

// ---------- 第 65 条（§42.6 建 → 挂 → 发布 → 快照 → 回退草稿仍锁） ----------
await check(
  '批次35：管理员建同组店家 → 店家建世界观 → 新建剧本挂载（详情 LIVE + 实时正文）→ 发布 → SNAPSHOT/「已冻结」且正文=快照原文 → 改世界观正文 → 剧本仍显示快照原文 → 回退草稿仍 SNAPSHOT；换挂/解挂 409/40940（§42.3 / §42.4.3 / §42.4.4 / §42.6 / D31）',
  async () => {
    const before = pageErrors.length

    // ---------- ① 管理员：建「同组」分组 + 店家 A ----------
    const adminSession = await b35NewSession('管理员')
    try {
      await loginOn(adminSession.page, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      const group = await b35CreateGroup(adminSession.page, B35_GROUP_SAME)
      b35.sameGroupId = group.groupId
      const shopA = await b35CreateShop(
        adminSession.page,
        B35_CREATOR_LOGIN,
        B35_CREATOR_PASSWORD,
        group.groupId,
        `批次35店家A-${RUN}`
      )
      b35.creatorUserId = shopA.userId
      must(
        shopA.userType === 'SHOP' && shopA.groupId === group.groupId,
        `店家 A 应是 SHOP 且归入同组：${JSON.stringify(shopA)}`
      )
    } finally {
      await adminSession.context.close()
    }
    must(
      adminSession.errors.length === 0,
      `管理员建组 / 建店这条链路不该有未捕获异常：${adminSession.errors.join(' | ')}`
    )

    const sessionA = await b35NewSession('店家A')
    try {
      await loginOn(sessionA.page, B35_CREATOR_LOGIN, B35_CREATOR_PASSWORD)
      // 菜单入口（§42.6）：店家侧应有「世界观」，点进去落在 /worldviews
      const wvMenu = sessionA.page.locator('.el-menu-item').filter({ hasText: '世界观' }).first()
      await wvMenu.waitFor({ state: 'visible', timeout: 15000 })
      await wvMenu.click()
      await sessionA.page.waitForURL((u) => u.pathname === '/worldviews', { timeout: 15000 })

      // ---------- ② 界面建世界观（标题 + 正文纯文本；正文带换行与 Markdown 记号） ----------
      await b35CreateWorldviewViaUi(sessionA.page, B35_WORLDVIEW_TITLE, B35_WORLDVIEW_CONTENT)
      const mine = await b35WaitApi(
        sessionA.page,
        '/api/worldviews',
        (rows) => (rows ?? []).some((r) => r.worldviewTitle === B35_WORLDVIEW_TITLE),
        '界面建世界观后「我创建的」列表应出现它'
      )
      const created = (mine ?? []).find((r) => r.worldviewTitle === B35_WORLDVIEW_TITLE)
      b35.worldviewId = created.worldviewId
      must(
        created.creatorId === b35.creatorUserId &&
          created.status === 'ENABLED' &&
          created.worldviewContent === B35_WORLDVIEW_CONTENT,
        `世界观应是 creatorId=A / ENABLED / 正文逐字原样（含换行）：${JSON.stringify(created)}`
      )

      // 第二个世界观（65 的「换挂」负控用；界面建已由上面覆盖，这里走接口造前置）
      const second = await b31Ok(
        sessionA.page,
        '/api/worldviews',
        'POST',
        { worldviewTitle: B35_WORLDVIEW_TITLE_2, worldviewContent: '第二个世界观的正文' },
        '建第二个世界观'
      )
      b35.worldviewId2 = second.worldviewId

      // ---------- ③ 界面建剧本：创建表单可选「世界观」→ 详情显示 LIVE + 实时正文 ----------
      await sessionA.page.goto(`${BASE}/scenarios`, { waitUntil: 'domcontentloaded' })
      await sessionA.page.locator('[data-testid="scenario-create-btn"]').click()
      const createDialog = sessionA.page.locator('.el-dialog').filter({ hasText: '新建剧本' }).first()
      await createDialog.waitFor({ state: 'visible', timeout: 15000 })
      await createDialog.locator('[data-testid="scenario-create-name"]').fill(B35_SCENARIO)
      const wvSelect = createDialog.locator('[data-testid="scenario-create-wv-select"]')
      const createOptions = await b27ReadSelectOptions(sessionA.page, wvSelect, (texts) =>
        texts.some((t) => t.includes(B35_WORLDVIEW_TITLE))
      )
      must(
        createOptions.some((t) => t.includes(B35_WORLDVIEW_TITLE)),
        `剧本创建表单的世界观下拉应出现「${B35_WORLDVIEW_TITLE}」（attachable）：实际 ${JSON.stringify(createOptions)}`
      )
      await pickSelectByText(sessionA.page, wvSelect, B35_WORLDVIEW_TITLE)
      await createDialog.locator('[data-testid="scenario-create-submit"]').click()
      await createDialog.waitFor({ state: 'hidden', timeout: 15000 })

      const mineScenarios = await b35WaitApi(
        sessionA.page,
        '/api/scenarios/mine',
        (rows) => (rows ?? []).some((r) => r.scenarioName === B35_SCENARIO),
        '界面建剧本后「我的剧本」应出现它'
      )
      const scRow = (mineScenarios ?? []).find((r) => r.scenarioName === B35_SCENARIO)
      b35.scenarioId = scRow.scenarioId
      must(
        scRow.worldviewId === b35.worldviewId,
        `创建时挂载的世界观应写入 ScenarioView.worldviewId：${JSON.stringify(scRow)}`
      )

      await b35OpenScenarioDetail(sessionA.page, b35.scenarioId)
      const liveSource = await b35WaitText(
        sessionA.page,
        sessionA.page.locator('[data-testid="scenario-wv-source"]'),
        'LIVE',
        '草稿且无快照时 source 应为 LIVE'
      )
      must(liveSource.includes('LIVE'), `草稿世界观的 source 应显示 LIVE：实际「${liveSource}」`)
      const liveContent = ((await sessionA.page.locator('[data-testid="scenario-wv-content"]').innerText()) ?? '').trim()
      must(
        liveContent === B35_WORLDVIEW_CONTENT.trim(),
        `草稿详情应显示世界观实时正文（含换行原样）：实际「${liveContent}」`
      )
      must(
        (await sessionA.page.locator('[data-testid="scenario-wv-frozen"]').count()) === 0,
        '草稿且无快照时不应出现「已冻结」标识'
      )
      const viewLive = await b31Ok(
        sessionA.page,
        `/api/scenarios/${b35.scenarioId}/worldview`,
        'GET',
        undefined,
        '读草稿剧本的世界观视图'
      )
      must(
        viewLive.source === 'LIVE' && viewLive.worldviewId === b35.worldviewId,
        `草稿 worldview 视图应是 LIVE + 该世界观：${JSON.stringify(viewLive)}`
      )

      // ---------- ④ 发布（首次发布生成快照）→ 详情 SNAPSHOT +「已冻结」+ 正文 = 快照原文 ----------
      await b35CreatePublishedChapter(sessionA.page, b35.scenarioId, B35_CHAPTER)
      await b35OpenScenarioDetail(sessionA.page, b35.scenarioId)
      const publishRespPromise = sessionA.page.waitForResponse(
        (r) => r.url().includes(`/api/scenarios/${b35.scenarioId}/publish`) && r.request().method() === 'POST'
      )
      await sessionA.page.locator('[data-testid="scenario-publish-btn"]').click()
      const publishResp = await publishRespPromise
      must(
        publishResp.status() === 200 && (await publishResp.json())?.code === 0,
        `剧本发布应成功（章节已发布）：${publishResp.status()}`
      )
      await sessionA.page.locator('[data-testid="scenario-wv-frozen"]').waitFor({ state: 'visible', timeout: 15000 })
      const frozenSource = ((await sessionA.page.locator('[data-testid="scenario-wv-source"]').innerText()) ?? '').trim()
      must(frozenSource.includes('SNAPSHOT'), `发布后 source 应显示 SNAPSHOT：实际「${frozenSource}」`)
      const frozenContent = ((await sessionA.page.locator('[data-testid="scenario-wv-content"]').innerText()) ?? '').trim()
      must(
        frozenContent === B35_WORLDVIEW_CONTENT.trim(),
        `发布后详情应显示快照原文：实际「${frozenContent}」`
      )
      const viewSnapshot = await b31Ok(
        sessionA.page,
        `/api/scenarios/${b35.scenarioId}/worldview`,
        'GET',
        undefined,
        '读已发布剧本的世界观视图'
      )
      must(
        viewSnapshot.source === 'SNAPSHOT' &&
          viewSnapshot.worldviewContent === B35_WORLDVIEW_CONTENT &&
          viewSnapshot.worldviewId === b35.worldviewId &&
          viewSnapshot.creatorId === b35.creatorUserId &&
          !!viewSnapshot.versionTime,
        `发布后 worldview 视图应是 SNAPSHOT + 快照原文 + 版本时间：${JSON.stringify(viewSnapshot)}`
      )
      must(
        (await sessionA.page.locator('[data-testid="scenario-wv-unmount"]').count()) === 0,
        '已冻结后不应再提供「解挂」按钮（§42.6）'
      )

      // ---------- ⑤ 改世界观正文：实时内容已变，剧本详情仍显示快照原文 ----------
      await b35EditWorldviewViaUi(sessionA.page, B35_WORLDVIEW_TITLE, B35_WORLDVIEW_CONTENT_EDITED)
      const editedWv = await b31Ok(
        sessionA.page,
        `/api/worldviews/${b35.worldviewId}`,
        'GET',
        undefined,
        '读改过正文的世界观'
      )
      must(
        editedWv.worldviewContent === B35_WORLDVIEW_CONTENT_EDITED,
        `世界观实时正文应已改：${JSON.stringify(editedWv)}`
      )

      await b35OpenScenarioDetail(sessionA.page, b35.scenarioId)
      await sessionA.page.locator('[data-testid="scenario-wv-frozen"]').waitFor({ state: 'visible', timeout: 15000 })
      const stillSnapshot = ((await sessionA.page.locator('[data-testid="scenario-wv-content"]').innerText()) ?? '').trim()
      must(
        stillSnapshot === B35_WORLDVIEW_CONTENT.trim(),
        `改世界观正文后剧本详情仍应显示快照原文（不是新正文）：实际「${stillSnapshot}」`
      )
      const viewAfterEdit = await b31Ok(
        sessionA.page,
        `/api/scenarios/${b35.scenarioId}/worldview`,
        'GET',
        undefined,
        '读改正文后的剧本世界观视图'
      )
      must(
        viewAfterEdit.source === 'SNAPSHOT' && viewAfterEdit.worldviewContent === B35_WORLDVIEW_CONTENT,
        `快照不应被正文编辑覆盖：${JSON.stringify(viewAfterEdit)}`
      )

      // ---------- ⑥ 回退草稿：GET 仍 SNAPSHOT / 已冻结（冻结看快照存在，与剧本状态无关） ----------
      const unpublishRespPromise = sessionA.page.waitForResponse(
        (r) => r.url().includes(`/api/scenarios/${b35.scenarioId}/unpublish`) && r.request().method() === 'POST'
      )
      await sessionA.page.locator('[data-testid="scenario-unpublish-btn"]').click()
      await sessionA.page.locator('.el-message-box').getByRole('button', { name: '确定' }).click()
      const unpublishResp = await unpublishRespPromise
      must(
        unpublishResp.status() === 200 && (await unpublishResp.json())?.code === 0,
        `剧本回退草稿应成功：${unpublishResp.status()}`
      )
      const backedToDraft = await b35WaitApi(
        sessionA.page,
        `/api/scenarios/${b35.scenarioId}`,
        (s) => s?.status === 'DRAFT',
        '剧本应已回退成草稿'
      )
      must(backedToDraft.status === 'DRAFT', `剧本状态应是 DRAFT：${JSON.stringify(backedToDraft)}`)

      await b35OpenScenarioDetail(sessionA.page, b35.scenarioId)
      await sessionA.page.locator('[data-testid="scenario-wv-frozen"]').waitFor({ state: 'visible', timeout: 15000 })
      const draftSnapshotSource = ((await sessionA.page.locator('[data-testid="scenario-wv-source"]').innerText()) ?? '').trim()
      must(
        draftSnapshotSource.includes('SNAPSHOT'),
        `回退草稿后 source 仍应是 SNAPSHOT（§42.4.4 实现期修订）：实际「${draftSnapshotSource}」`
      )
      const draftSnapshotContent = ((await sessionA.page.locator('[data-testid="scenario-wv-content"]').innerText()) ?? '').trim()
      must(
        draftSnapshotContent === B35_WORLDVIEW_CONTENT.trim(),
        `回退草稿后仍应显示快照原文：实际「${draftSnapshotContent}」`
      )
      must(
        (await sessionA.page.locator('[data-testid="scenario-wv-unmount"]').count()) === 0,
        '回退草稿后（有快照）仍不应出现「解挂」按钮'
      )
      const viewDraft = await b31Ok(
        sessionA.page,
        `/api/scenarios/${b35.scenarioId}/worldview`,
        'GET',
        undefined,
        '读回退草稿后剧本的世界观视图'
      )
      must(
        viewDraft.source === 'SNAPSHOT' && viewDraft.worldviewContent === B35_WORLDVIEW_CONTENT,
        `回退草稿后 GET 仍应是 SNAPSHOT + 快照原文：${JSON.stringify(viewDraft)}`
      )

      // ---------- ⑦ 换挂 / 解挂 → 409/40940（界面已不提供按钮，走接口验业务码） ----------
      const unmountResp = await apiProbe(sessionA.page, `/api/scenarios/${b35.scenarioId}/worldview`, 'PUT', {
        worldviewId: null
      })
      must(
        unmountResp.status === 409 && unmountResp.body?.code === 40940,
        `已冻结剧本解挂应 409/40940：${unmountResp.status}/${JSON.stringify(unmountResp.body)}`
      )
      const remountResp = await apiProbe(sessionA.page, `/api/scenarios/${b35.scenarioId}/worldview`, 'PUT', {
        worldviewId: b35.worldviewId2
      })
      must(
        remountResp.status === 409 && remountResp.body?.code === 40940,
        `已冻结剧本换挂应 409/40940（不能与 40939 混淆）：${remountResp.status}/${JSON.stringify(remountResp.body)}`
      )

      await sessionA.page.screenshot({ path: path.join(OUT, '65-worldview-snapshot-frozen.png') })
      must(
        sessionA.errors.length === 0,
        `店家 A 世界观 / 剧本快照链路不该有未捕获异常：${sessionA.errors.join(' | ')}`
      )
    } finally {
      await sessionA.context.close()
    }

    const freshErrors = pageErrors.slice(before)
    must(freshErrors.length === 0, `第 65 条这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
  }
)

// ---------- 第 66 条（§42.6 授权 + 停用 + 转让 + 负控） ----------
await check(
  '批次35：A 授权同组店家 B（B 的 attachable /「授权给我的」出现）→ B 挂载成功 → A 停用 → B 新挂就地提示 409/40939、已挂剧本照常发布 → A 转让给 B（创建者变 B）→ 负控：未授权 / 别组挂载 403/40306、非创建者写 403/40302（§42.3 / §42.4 / §42.5 / §42.6 / D31）',
  async () => {
    must(
      !!b35.worldviewId && !!b35.creatorUserId && !!b35.sameGroupId,
      '第 65 条应先建好世界观 / 同组店家 A（本条依赖它们）'
    )
    const before = pageErrors.length

    // ---------- ① 管理员：同组店家 B + 别组（另一个分组）店家 C ----------
    const adminSession = await b35NewSession('管理员')
    try {
      await loginOn(adminSession.page, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      const shopB = await b35CreateShop(
        adminSession.page,
        B35_SHARED_LOGIN,
        B35_SHARED_PASSWORD,
        b35.sameGroupId,
        `批次35店家B-${RUN}`
      )
      b35.sharedUserId = shopB.userId
      const otherGroup = await b35CreateGroup(adminSession.page, B35_GROUP_OTHER)
      b35.otherGroupId = otherGroup.groupId
      const shopC = await b35CreateShop(
        adminSession.page,
        B35_OTHER_LOGIN,
        B35_OTHER_PASSWORD,
        otherGroup.groupId,
        `批次35别组店家-${RUN}`
      )
      b35.otherUserId = shopC.userId
      must(
        shopB.groupId === b35.sameGroupId &&
          shopC.groupId === otherGroup.groupId &&
          shopB.userId !== shopC.userId,
        `B 应与 A 同组、C 应在别组：${JSON.stringify({ shopB, shopC })}`
      )
    } finally {
      await adminSession.context.close()
    }
    must(
      adminSession.errors.length === 0,
      `管理员建 B / 别组店家这条链路不该有未捕获异常：${adminSession.errors.join(' | ')}`
    )

    const sessionA = await b35NewSession('店家A')
    const sessionB = await b35NewSession('店家B')
    const sessionC = await b35NewSession('店家C')
    try {
      await loginOn(sessionA.page, B35_CREATOR_LOGIN, B35_CREATOR_PASSWORD)
      await loginOn(sessionB.page, B35_SHARED_LOGIN, B35_SHARED_PASSWORD)
      await loginOn(sessionC.page, B35_OTHER_LOGIN, B35_OTHER_PASSWORD)

      // ---------- ② 负控 ①：未授权的同组店家 B / 别组店家 C 挂载 → 403/40306（此刻世界观仍启用） ----------
      b35.bScenarioId = await b35CreateScenario(sessionB.page, B35_B_SCENARIO)
      const bNotShared = await apiProbe(sessionB.page, `/api/scenarios/${b35.bScenarioId}/worldview`, 'PUT', {
        worldviewId: b35.worldviewId
      })
      must(
        bNotShared.status === 403 && bNotShared.body?.code === 40306,
        `未授权的同组店家 B 挂载应 403/40306（不是 40304）：${bNotShared.status}/${JSON.stringify(bNotShared.body)}`
      )
      const cScenarioId = await b35CreateScenario(sessionC.page, B35_OTHER_SCENARIO)
      const cMount = await apiProbe(sessionC.page, `/api/scenarios/${cScenarioId}/worldview`, 'PUT', {
        worldviewId: b35.worldviewId
      })
      must(
        cMount.status === 403 && cMount.body?.code === 40306,
        `别组店家挂载应 403/40306：${cMount.status}/${JSON.stringify(cMount.body)}`
      )

      // ---------- ③ A 界面授权 B；B 的 attachable 与「授权给我的」页签都出现该世界观 ----------
      await b35ShareWorldviewViaUi(sessionA.page, B35_WORLDVIEW_TITLE, b35.sharedUserId)
      const shares = await b31Ok(
        sessionA.page,
        `/api/worldviews/${b35.worldviewId}/shares`,
        'GET',
        undefined,
        '读世界观授权记录'
      )
      must(
        (shares ?? []).some((s) => s.toUserId === b35.sharedUserId && s.status === 'ACTIVE'),
        `授权记录应有 ACTIVE 的 B：${JSON.stringify(shares)}`
      )

      const attachable = await b31Ok(
        sessionB.page,
        '/api/worldviews/attachable',
        'GET',
        undefined,
        '读 B 的可挂载候选'
      )
      must(
        (attachable ?? []).some(
          (w) => w.worldviewId === b35.worldviewId && w.worldviewTitle === B35_WORLDVIEW_TITLE
        ),
        `B 的 attachable 应出现被授权的世界观：${JSON.stringify(attachable)}`
      )

      await sessionB.page.goto(`${BASE}/worldviews`, { waitUntil: 'domcontentloaded' })
      await sessionB.page.locator('[data-testid="wv-tab-shared"]').click()
      const sharedRow = sessionB.page
        .locator('[data-testid="wv-shared-table"] .el-table__row')
        .filter({ hasText: B35_WORLDVIEW_TITLE })
        .first()
      await sharedRow.waitFor({ state: 'visible', timeout: 15000 })
      must(
        ((await sharedRow.locator('[data-testid="wv-row-creator"]').innerText()) ?? '').trim() ===
          b35.creatorUserId,
        '「授权给我的」页签应显示创建者 = A 的 userId'
      )

      // ---------- ④ B 在自己的剧本里挂载（真实界面：详情页世界观下拉 → 挂载） ----------
      await b35OpenScenarioDetail(sessionB.page, b35.bScenarioId)
      await sessionB.page.locator('[data-testid="scenario-wv-none"]').waitFor({ state: 'visible', timeout: 15000 })
      const bWvSelect = sessionB.page.locator('[data-testid="scenario-wv-select"]')
      const bOptions = await b27ReadSelectOptions(sessionB.page, bWvSelect, (texts) =>
        texts.some((t) => t.includes(B35_WORLDVIEW_TITLE))
      )
      must(
        bOptions.some((t) => t.includes(B35_WORLDVIEW_TITLE)),
        `B 的剧本详情「换挂」下拉应出现被授权的世界观：${JSON.stringify(bOptions)}`
      )
      await pickSelectByText(sessionB.page, bWvSelect, B35_WORLDVIEW_TITLE)
      const bMountRespPromise = sessionB.page.waitForResponse(
        (r) => r.url().includes(`/api/scenarios/${b35.bScenarioId}/worldview`) && r.request().method() === 'PUT'
      )
      await sessionB.page.locator('[data-testid="scenario-wv-mount"]').click()
      const bMountResp = await bMountRespPromise
      must(
        bMountResp.status() === 200 && (await bMountResp.json())?.code === 0,
        `B 挂载世界观应成功：${bMountResp.status()}`
      )
      const bLiveSource = await b35WaitText(
        sessionB.page,
        sessionB.page.locator('[data-testid="scenario-wv-source"]'),
        'LIVE',
        'B 挂载后 source 应为 LIVE'
      )
      must(bLiveSource.includes('LIVE'), `B 挂载后应显示 LIVE：实际「${bLiveSource}」`)
      const bScenario = await b31Ok(
        sessionB.page,
        `/api/scenarios/${b35.bScenarioId}`,
        'GET',
        undefined,
        '读 B 的剧本（确认 worldviewId）'
      )
      must(
        bScenario.worldviewId === b35.worldviewId,
        `B 的剧本应挂上该世界观：${JSON.stringify(bScenario)}`
      )
      const bLiveContent = ((await sessionB.page.locator('[data-testid="scenario-wv-content"]').innerText()) ?? '').trim()
      must(
        bLiveContent === B35_WORLDVIEW_CONTENT_EDITED.trim(),
        `B 草稿详情应显示世界观的实时正文（65 改过的新正文）：实际「${bLiveContent}」`
      )

      // ---------- ⑤ B 先打开「新建剧本」并等候选（停用后再提交，验创建表单就地提示 40939） ----------
      await sessionB.page.goto(`${BASE}/scenarios`, { waitUntil: 'domcontentloaded' })
      await sessionB.page.locator('[data-testid="scenario-create-btn"]').click()
      const bCreateDialog = sessionB.page.locator('.el-dialog').filter({ hasText: '新建剧本' }).first()
      await bCreateDialog.waitFor({ state: 'visible', timeout: 15000 })
      await bCreateDialog.locator('[data-testid="scenario-create-name"]').fill(B35_B_SCENARIO_2)
      const bCreateSelect = bCreateDialog.locator('[data-testid="scenario-create-wv-select"]')
      const bCreateOptions = await b27ReadSelectOptions(sessionB.page, bCreateSelect, (texts) =>
        texts.some((t) => t.includes(B35_WORLDVIEW_TITLE))
      )
      must(
        bCreateOptions.some((t) => t.includes(B35_WORLDVIEW_TITLE)),
        `停用前 B 的创建表单候选应含该世界观：${JSON.stringify(bCreateOptions)}`
      )

      // ---------- ⑥ A 界面停用；B 再挂 → 就地 40939，接口真值 409/40939 ----------
      await b35ToggleWorldviewViaUi(sessionA.page, B35_WORLDVIEW_TITLE)
      const disabled = await b35WaitApi(
        sessionA.page,
        `/api/worldviews/${b35.worldviewId}`,
        (w) => w?.status === 'DISABLED',
        'A 停用后世界观状态应为 DISABLED'
      )
      must(disabled.status === 'DISABLED', `停用后世界观应是 DISABLED：${JSON.stringify(disabled)}`)

      await pickSelectByText(sessionB.page, bCreateSelect, B35_WORLDVIEW_TITLE)
      await bCreateDialog.locator('[data-testid="scenario-create-submit"]').click()
      const inlineErr = bCreateDialog.locator('[data-testid="scenario-create-error"]')
      await inlineErr.waitFor({ state: 'visible', timeout: 15000 })
      const inlineErrText = ((await inlineErr.innerText()) ?? '').trim()
      must(
        inlineErrText.includes('40939') && inlineErrText.includes('停用'),
        `已停用世界观挂载失败应就地提示 40939（并带人话）：实际「${inlineErrText}」`
      )
      must(await bCreateDialog.isVisible(), '挂载失败时「新建剧本」弹窗必须还在（就地提示，不关弹窗）')
      await bCreateDialog.getByRole('button', { name: '取消' }).click()
      await bCreateDialog.waitFor({ state: 'hidden', timeout: 15000 })

      const bNewScenarioId = await b35CreateScenario(sessionB.page, B35_B_SCENARIO_2)
      const bDisabledMount = await apiProbe(sessionB.page, `/api/scenarios/${bNewScenarioId}/worldview`, 'PUT', {
        worldviewId: b35.worldviewId
      })
      must(
        bDisabledMount.status === 409 && bDisabledMount.body?.code === 40939,
        `停用后 B 新挂应 409/40939（不能混成 40940）：${bDisabledMount.status}/${JSON.stringify(bDisabledMount.body)}`
      )

      // ---------- ⑦ 已挂剧本照常发布成功（停用不阻断发布 / 快照）：快照正文 = 发布时的实时正文 ----------
      await b35CreatePublishedChapter(sessionB.page, b35.bScenarioId, B35_B_CHAPTER)
      await b35OpenScenarioDetail(sessionB.page, b35.bScenarioId)
      const bPublishRespPromise = sessionB.page.waitForResponse(
        (r) => r.url().includes(`/api/scenarios/${b35.bScenarioId}/publish`) && r.request().method() === 'POST'
      )
      await sessionB.page.locator('[data-testid="scenario-publish-btn"]').click()
      const bPublishResp = await bPublishRespPromise
      must(
        bPublishResp.status() === 200 && (await bPublishResp.json())?.code === 0,
        `停用世界观后已挂剧本应能照常发布：${bPublishResp.status()}`
      )
      await sessionB.page.locator('[data-testid="scenario-wv-frozen"]').waitFor({ state: 'visible', timeout: 15000 })
      const bFrozenContent = ((await sessionB.page.locator('[data-testid="scenario-wv-content"]').innerText()) ?? '').trim()
      must(
        bFrozenContent === B35_WORLDVIEW_CONTENT_EDITED.trim(),
        `B 发布后的快照正文应 = 发布时的实时正文：实际「${bFrozenContent}」`
      )
      const bView = await b31Ok(
        sessionB.page,
        `/api/scenarios/${b35.bScenarioId}/worldview`,
        'GET',
        undefined,
        '读 B 已发布剧本的世界观视图'
      )
      must(
        bView.source === 'SNAPSHOT' && bView.worldviewContent === B35_WORLDVIEW_CONTENT_EDITED,
        `B 发布后应是 SNAPSHOT + 发布时正文：${JSON.stringify(bView)}`
      )

      // ---------- ⑧ A 转让给 B → 详情创建者变 B ----------
      await b35TransferWorldviewViaUi(sessionA.page, B35_WORLDVIEW_TITLE, b35.sharedUserId)
      const afterTransfer = await b31Ok(
        sessionB.page,
        `/api/worldviews/${b35.worldviewId}`,
        'GET',
        undefined,
        'B 读转让后的世界观'
      )
      must(
        afterTransfer.creatorId === b35.sharedUserId,
        `转让后创建者应是 B：${JSON.stringify(afterTransfer)}`
      )

      await b35OpenWorldviews(sessionB.page)
      const bMineRow = await b35MineRow(sessionB.page, B35_WORLDVIEW_TITLE)
      const bCreatorCell = ((await bMineRow.locator('[data-testid="wv-row-creator"]').innerText()) ?? '').trim()
      must(
        bCreatorCell === b35.sharedUserId,
        `B 的「我创建的」里创建者列应显示 B 的 userId：实际「${bCreatorCell}」`
      )
      await b35OpenWorldviews(sessionA.page)
      must(
        (await sessionA.page
          .locator('[data-testid="wv-mine-table"] .el-table__row')
          .filter({ hasText: B35_WORLDVIEW_TITLE })
          .count()) === 0,
        '转让后 A 的「我创建的」不应再出现该世界观'
      )

      // ---------- ⑨ 负控 ②：A 已非创建者 → 编辑 / 启停 / 授权都是 403/40302 ----------
      const editDenied = await apiProbe(sessionA.page, `/api/worldviews/${b35.worldviewId}`, 'PUT', {
        worldviewContent: '非创建者改正文'
      })
      must(
        editDenied.status === 403 && editDenied.body?.code === 40302,
        `非创建者编辑世界观应 403/40302：${editDenied.status}/${JSON.stringify(editDenied.body)}`
      )
      const enableDenied = await apiProbe(sessionA.page, `/api/worldviews/${b35.worldviewId}/enable`, 'POST')
      must(
        enableDenied.status === 403 && enableDenied.body?.code === 40302,
        `非创建者启停世界观应 403/40302：${enableDenied.status}/${JSON.stringify(enableDenied.body)}`
      )
      const shareDenied = await apiProbe(sessionA.page, `/api/worldviews/${b35.worldviewId}/shares`, 'POST', {
        toUserId: b35.sharedUserId
      })
      must(
        shareDenied.status === 403 && shareDenied.body?.code === 40302,
        `非创建者授权世界观应 403/40302：${shareDenied.status}/${JSON.stringify(shareDenied.body)}`
      )

      await sessionB.page.screenshot({ path: path.join(OUT, '66-worldview-share-disable-transfer.png') })
      must(
        sessionA.errors.length === 0,
        `店家 A 授权 / 停用 / 转让链路不该有未捕获异常：${sessionA.errors.join(' | ')}`
      )
      must(
        sessionB.errors.length === 0,
        `店家 B 挂载 / 发布 / 受让链路不该有未捕获异常：${sessionB.errors.join(' | ')}`
      )
      must(sessionC.errors.length === 0, `别组店家负控链路不该有未捕获异常：${sessionC.errors.join(' | ')}`)
    } finally {
      await sessionA.context.close()
      await sessionB.context.close()
      await sessionC.context.close()
    }

    const freshErrors = pageErrors.slice(before)
    must(freshErrors.length === 0, `第 66 条这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
  }
)

// =====================================================================================
// 契约 §43.3 / §43.4 / §43.5 / §43.6：第 67 / 68 条
//
// 67（卡主自复制）：店家建 NPC（带数值 + 背包 / 消耗品 + 天赋 / 技能）→ 详情点「复制我的 NPC」→
//   副本名 = 原名 +「（副本）」、数值 / 持有物品 / 天赋 / 技能与源卡一致、源卡不变、副本可正常打开；
//   负控：玩家角色卡调复制 → 400/40000（§43.1「玩家卡不可复制」）。
//
// 68（同组授权 → 一次性消费 → 再授权）：卡主授权同组店家 B → B 的「可复制的 NPC」出现该卡 →
//   B 复制成功 → 授权变 USED（usedAt 落库）、B 列表不再出现、再调复制 → 403/40307 →
//   卡主**再次授权** B（复用同一行、清 usedAt）→ B 可再复制一次；
//   负控：未授权 / 别组店家复制 → 403/40307；授权给别组 / 玩家 → 400/40000。
//
// 复用既有的通用 helper（独立 session / 管理员建组建店 / 接口轮询）与既有/33 的定义 helper；
// 卡主 = 主 context 的演示店家（demo_shop），写操作都走真界面点击。名字都带 `RUN`，重跑不撞名。
// =====================================================================================

const B36_RACE_NAME = `批次36冒烟种族-${RUN}`
const B36_BACKPACK_NAME = `批次36冒烟背包-${RUN}`
const B36_ITEM_NAME = `批次36冒烟治疗药-${RUN}`
const B36_TALENT_NAME = `批次36冒烟天赋-${RUN}`
const B36_SKILL_NAME = `批次36冒烟技能-${RUN}`
const B36_NPC_NAME = `批次36冒烟NPC-${RUN}`
const B36_PLAYER_CARD = `批次36冒烟玩家卡-${RUN}`
const B36_GROUP_OTHER = `批次36别组-${RUN}`
const B36_SHARED_LOGIN = `b36shared${RUN}`
/** 密码规则（项目校验）：9 ~ 13 位、同时含英文字母和数字、不得含特殊字符。 */
const B36_SHARED_PASSWORD = 'B36Shared123'
const B36_OTHER_LOGIN = `b36other${RUN}`
const B36_OTHER_PASSWORD = 'B36Other123'

/** 契约 §43.4.4「全部数值列照抄」的 17 个数值字段（副本必须逐一相等）。 */
const B36_NUMBER_KEYS = [
  'level',
  'professionLevel',
  'exp',
  'professionExp',
  'strength',
  'constitution',
  'spirit',
  'agility',
  'charm',
  'healthPoint',
  'maxHealthPoint',
  'spiritPoint',
  'maxSpiritPoint',
  'staminaPoint',
  'maxStaminaPoint',
  'mindPoint',
  'professionPoint'
]

/** 第 67 / 68 条共享的本轮对象。 */
const b36 = {
  /** 卡主（demo_shop）的 userId / 所在 groupId。 */
  ownerUserId: '',
  ownerGroupId: '',
  raceId: '',
  backpackDefId: '',
  itemDefId: '',
  talentId: '',
  skillId: '',
  /** 源 NPC 与自复制出来的副本。 */
  npcId: '',
  copyId: '',
  /** 67 的负控：店家自建的玩家角色卡（`character_kind = PLAYER`）。 */
  playerCardId: '',
  /** 68 的同组店家 B / 别组店家 D / 玩家账号（授权负控）。 */
  sharedUserId: '',
  otherUserId: '',
  playerUserId: ''
}

/** ：持有物品行的对比签名（item_id / quantity / equip_slot / status；§43.4.4）。 */
function b36ItemsSignature(rows) {
  return (rows ?? [])
    .map((r) => `${r.itemId}|${r.quantity}|${r.equipSlot ?? ''}|${r.status}`)
    .sort()
    .join(';')
}

/** ：天赋 / 技能行的对比签名（按 id / status / sourceType 原样照抄；§43.4.4）。 */
function b36AbilitiesSignature(view, kind) {
  const key = kind === 'talents' ? 'talentId' : 'skillId'
  return ((view?.[kind]) ?? [])
    .map((r) => `${r[key]}|${r.status}|${r.sourceType}`)
    .sort()
    .join(';')
}

// ---------- 第 67 条（§43.6 卡主自复制） ----------
await check(
  '批次36：店家建 NPC（带数值 + 背包/消耗品 + 天赋/技能）→ 详情「复制我的 NPC」→ 副本名带「（副本）」、数值/物品/天赋技能与源卡一致、源卡不变、副本可打开；负控：玩家角色卡调复制 400/40000（§43.3 / §43.4.4 / §43.5 / §43.6 / D61）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 管理员：种族 + 物品定义 + 天赋 / 技能定义（工具性前置，判据本身在界面） ----------
    const adminSession = await b35NewSession('管理员')
    try {
      await loginOn(adminSession.page, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      b36.raceId = await b32CreateRace(adminSession.page, B36_RACE_NAME, {
        strength: 50,
        constitution: 5,
        spirit: 0,
        agility: 0,
        charm: 0
      })
      b36.backpackDefId = await b32CreateItem(adminSession.page, {
        itemName: B36_BACKPACK_NAME,
        itemType: 'BACKPACK',
        armorPart: null,
        volume: 0,
        capacity: 20,
        itemDesc: null,
        effectDesc: null,
        healAmount: 0,
        stackable: 0,
        isCurrency: 0,
        effects: []
      })
      b36.itemDefId = await b32CreateItem(adminSession.page, {
        itemName: B36_ITEM_NAME,
        itemType: 'CONSUMABLE',
        armorPart: null,
        volume: 0,
        capacity: null,
        itemDesc: null,
        effectDesc: null,
        healAmount: 10,
        stackable: 1,
        isCurrency: 0,
        effects: []
      })
      b36.talentId = await b33CreateTalent(adminSession.page, B36_TALENT_NAME, [
        { attrCode: 'STRENGTH', numValue: 2 }
      ])
      b36.skillId = await b33CreateSkill(adminSession.page, B36_SKILL_NAME, 'ACTIVE', [
        { attrCode: 'AGILITY', numValue: 1 }
      ], { buffRounds: 2 })
    } finally {
      await adminSession.context.close()
    }
    must(
      adminSession.errors.length === 0,
      `管理员准备种族 / 物品 / 天赋 / 技能定义这条链路不该有未捕获异常：${adminSession.errors.join(' | ')}`
    )
    must(
      !!b36.raceId && !!b36.backpackDefId && !!b36.itemDefId && !!b36.talentId && !!b36.skillId,
      `管理员前置定义没备齐：${JSON.stringify({
        raceId: b36.raceId,
        backpackDefId: b36.backpackDefId,
        itemDefId: b36.itemDefId,
        talentId: b36.talentId,
        skillId: b36.skillId
      })}`
    )

    // ---------- ② 店家（主 context）：建带数值的 NPC + 背包 / 消耗品 + 天赋 / 技能 ----------
    const me = await b31Ok(page, '/api/users/me', 'GET', undefined, '读卡主自己的账号')
    b36.ownerUserId = me.userId
    b36.npcId = await b32CreateNpc(B36_NPC_NAME, b36.raceId, {
      level: 3,
      strength: 60,
      constitution: 5,
      spirit: 0,
      agility: 0,
      charm: 0
    })
    await b32EquipBackpack(b36.npcId, b36.backpackDefId)
    await b32AddItem(b36.npcId, b36.itemDefId, 2)
    await b31Ok(
      page,
      `/api/characters/${b36.npcId}/talents`,
      'POST',
      { talentId: b36.talentId },
      '给 NPC 授予天赋'
    )
    await b32EquipSkill(b36.npcId, b36.skillId)

    const sourceBefore = await b32Npc(b36.npcId)
    const sourceItemsBefore = await b32ItemsOf(b36.npcId)
    const sourceAbilitiesBefore = await b31Ok(
      page,
      `/api/characters/${b36.npcId}/abilities`,
      'GET',
      undefined,
      '读源卡的天赋 / 技能'
    )
    must(
      sourceBefore.characterKind === 'NPC' &&
        sourceBefore.userId === b36.ownerUserId &&
        sourceBefore.status === 'ACTIVE' &&
        sourceBefore.level === 3 &&
        sourceBefore.strength === 60,
      `源 NPC 应是「NPC / 卡主自己 / 启用 / 数值照填」：${JSON.stringify(sourceBefore)}`
    )
    must(
      sourceItemsBefore.length === 2 &&
        sourceItemsBefore.every((r) => r.status === 'HELD') &&
        sourceItemsBefore.some((r) => r.itemId === b36.backpackDefId && r.equipSlot === 'BACKPACK') &&
        sourceItemsBefore.some((r) => r.itemId === b36.itemDefId && r.quantity === 2),
      `源卡持有物品应是「装备中的背包 + 数量 2 的消耗品」两行 HELD：${JSON.stringify(sourceItemsBefore)}`
    )
    must(
      (sourceAbilitiesBefore.talents ?? []).some((t) => t.talentId === b36.talentId) &&
        (sourceAbilitiesBefore.skills ?? []).some((s) => s.skillId === b36.skillId && s.status === 'EQUIPPED'),
      `源卡应有刚授予的天赋与已装配技能：${JSON.stringify({
        talents: sourceAbilitiesBefore.talents,
        skills: sourceAbilitiesBefore.skills
      })}`
    )

    // ---------- ③ 界面：详情页「复制我的 NPC」→ 副本名带「（副本）」 ----------
    await page.goto(`${BASE}/npc-characters/${b36.npcId}`, { waitUntil: 'domcontentloaded' })
    await page.locator('[data-testid="npc-share-card"]').waitFor({ state: 'visible', timeout: 15000 })
    const copyRespPromise = page.waitForResponse(
      (r) => r.url().endsWith(`/api/npc-characters/${b36.npcId}/copy`) && r.request().method() === 'POST'
    )
    await page.locator('[data-testid="npc-copy-self"]').click()
    const copyResp = await copyRespPromise
    const copyBody = await copyResp.json()
    must(
      copyResp.status() === 200 && copyBody?.code === 0,
      `卡主自复制应成功（§43.4.3）：${copyResp.status()}/${JSON.stringify(copyBody)}`
    )
    const copied = copyBody?.data ?? {}
    b36.copyId = copied.characterId
    must(
      !!b36.copyId &&
        b36.copyId !== b36.npcId &&
        copied.characterName === `${B36_NPC_NAME}（副本）` &&
        copied.userId === b36.ownerUserId &&
        copied.characterKind === 'NPC' &&
        copied.status === 'ACTIVE',
      `副本应是「原名 +（副本）」/ 卡主 = 自己 / NPC / 启用（§43.4.4）：${JSON.stringify(copied)}`
    )

    // ---------- ④ 副本：17 个数值字段逐一照抄 + 身份字段一致 ----------
    const copyDetail = await b31Ok(page, `/api/npc-characters/${b36.copyId}`, 'GET', undefined, '读副本详情')
    for (const key of B36_NUMBER_KEYS) {
      must(
        copyDetail[key] === sourceBefore[key],
        `副本的 ${key} 应与源卡一致（§43.4.4 全部数值照抄）：源=${JSON.stringify(sourceBefore[key])} 副本=${JSON.stringify(
          copyDetail[key]
        )}`
      )
    }
    must(
      copyDetail.raceId === sourceBefore.raceId &&
        copyDetail.gender === sourceBefore.gender &&
        copyDetail.professionId === sourceBefore.professionId,
      `副本身份字段（种族 / 性别 / 职业）应与源卡一致：${JSON.stringify(copyDetail)}`
    )

    // ---------- ⑤ 物品：HELD 行照抄（新行 id）、REMOVED 行不复制 ----------
    const copyItems = await b32ItemsOf(b36.copyId)
    must(
      b36ItemsSignature(copyItems) === b36ItemsSignature(sourceItemsBefore),
      `副本持有物品应与源卡一致（item_id / quantity / equip_slot / status）：源=${b36ItemsSignature(
        sourceItemsBefore
      )} 副本=${b36ItemsSignature(copyItems)}`
    )
    must(
      copyItems.every((r) => !sourceItemsBefore.some((s) => s.characterItemId === r.characterItemId)),
      '副本的物品行必须是新行（行 id 不复用源卡）'
    )

    // ---------- ⑥ 天赋 / 技能：全部行照抄（status / sourceType 原样） ----------
    const copyAbilities = await b31Ok(
      page,
      `/api/characters/${b36.copyId}/abilities`,
      'GET',
      undefined,
      '读副本的天赋 / 技能'
    )
    must(
      b36AbilitiesSignature(copyAbilities, 'talents') === b36AbilitiesSignature(sourceAbilitiesBefore, 'talents'),
      `副本天赋行应与源卡一致：源=${b36AbilitiesSignature(sourceAbilitiesBefore, 'talents')} 副本=${b36AbilitiesSignature(
        copyAbilities,
        'talents'
      )}`
    )
    must(
      b36AbilitiesSignature(copyAbilities, 'skills') === b36AbilitiesSignature(sourceAbilitiesBefore, 'skills'),
      `副本技能行应与源卡一致：源=${b36AbilitiesSignature(sourceAbilitiesBefore, 'skills')} 副本=${b36AbilitiesSignature(
        copyAbilities,
        'skills'
      )}`
    )
    must(
      (copyAbilities.skills ?? []).some((s) => s.skillId === b36.skillId && s.status === 'EQUIPPED'),
      `副本的技能应保持「已装配」：${JSON.stringify(copyAbilities.skills)}`
    )

    // ---------- ⑦ 源卡不变（复制只读源卡） ----------
    const sourceAfter = await b32Npc(b36.npcId)
    for (const key of B36_NUMBER_KEYS) {
      must(
        sourceAfter[key] === sourceBefore[key],
        `自复制不应改动源卡的 ${key}：前=${JSON.stringify(sourceBefore[key])} 后=${JSON.stringify(sourceAfter[key])}`
      )
    }
    must(
      sourceAfter.characterName === B36_NPC_NAME && sourceAfter.status === 'ACTIVE',
      `自复制不应改动源卡身份 / 状态：${JSON.stringify(sourceAfter)}`
    )
    const sourceItemsAfter = await b32ItemsOf(b36.npcId)
    must(
      b36ItemsSignature(sourceItemsAfter) === b36ItemsSignature(sourceItemsBefore),
      '自复制不应改动源卡的持有物品'
    )
    const sourceAbilitiesAfter = await b31Ok(
      page,
      `/api/characters/${b36.npcId}/abilities`,
      'GET',
      undefined,
      '再读源卡天赋 / 技能（复制后）'
    )
    must(
      b36AbilitiesSignature(sourceAbilitiesAfter, 'talents') ===
        b36AbilitiesSignature(sourceAbilitiesBefore, 'talents') &&
        b36AbilitiesSignature(sourceAbilitiesAfter, 'skills') ===
          b36AbilitiesSignature(sourceAbilitiesBefore, 'skills'),
      '自复制不应改动源卡的天赋 / 技能行'
    )

    // ---------- ⑧ 副本可正常打开（真浏览器）：详情区渲染 + 角色名回显副本名 ----------
    await page.goto(`${BASE}/npc-characters/${b36.copyId}`, { waitUntil: 'domcontentloaded' })
    await page.locator('[data-testid="npc-numbers"]').waitFor({ state: 'visible', timeout: 15000 })
    await page.locator('[data-testid="npc-copy-self"]').waitFor({ state: 'visible', timeout: 15000 })
    const copyNameInUi = await page.locator('[data-testid="npc-detail-name"]').inputValue()
    must(
      copyNameInUi === `${B36_NPC_NAME}（副本）`,
      `副本详情应能打开并回显副本名：实际「${copyNameInUi}」`
    )

    // ---------- ⑨ 负控：玩家角色卡不可复制 → 400/40000 ----------
    const playerCard = await b31Ok(
      page,
      '/api/characters',
      'POST',
      { characterName: B36_PLAYER_CARD, ...(await cardRequiredFields(page)) },
      '店家建一张玩家角色卡（负控）'
    )
    b36.playerCardId = playerCard.characterId
    must(
      playerCard.characterKind === 'PLAYER',
      `负控前置应是玩家角色卡（PLAYER）：${JSON.stringify(playerCard)}`
    )
    const playerCopy = await apiProbe(page, `/api/npc-characters/${b36.playerCardId}/copy`, 'POST')
    must(
      playerCopy.status === 400 && playerCopy.body?.code === 40000,
      `玩家角色卡调复制应 400/40000（§43.1「玩家卡不可复制」）：${playerCopy.status}/${JSON.stringify(playerCopy.body)}`
    )

    await page.screenshot({ path: path.join(OUT, '67-npc-copy-self.png') })
    const freshErrors = pageErrors.slice(before)
    must(freshErrors.length === 0, `NPC 自复制这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
  }
)

// ---------- 第 68 条（§43.6 同组授权 → 一次性消费 → 再授权） ----------
await check(
  '批次36：卡主授权同组店家 B → B「可复制的 NPC」出现 → B 复制成功（授权变已使用、列表消失、再复制 403/40307）→ 卡主再次授权 B 可再复制；负控：未授权/别组复制 403/40307、授权给别组/玩家 400/40000（§43.3 / §43.4 / §43.5 / §43.6 / D61）',
  async () => {
    must(!!b36.npcId && !!b36.ownerUserId, '第 67 条应先建好源 NPC（本条依赖它）')
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 管理员：同组店家 B + 别组店家 D；顺带取玩家账号 ID（授权负控） ----------
    const me = await b31Ok(page, '/api/users/me', 'GET', undefined, '读卡主账号（拿 groupId）')
    b36.ownerGroupId = me.groupId
    const adminSession = await b35NewSession('管理员')
    try {
      await loginOn(adminSession.page, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      if (!b36.ownerGroupId) {
        // 兼容老演示库：演示店家可能没有分组 → 现建一个同组并把卡主归入
        const fallbackGroup = await b35CreateGroup(adminSession.page, `批次36同组-${RUN}`)
        b36.ownerGroupId = fallbackGroup.groupId
        const assigned = await apiProbe(
          adminSession.page,
          `/api/admin/users/${b36.ownerUserId}/group`,
          'POST',
          { groupId: b36.ownerGroupId }
        )
        must(
          assigned.status === 200 && assigned.body?.code === 0,
          `把卡主归入新组失败（老库兜底）：${assigned.status}/${JSON.stringify(assigned.body)}`
        )
      }
      const shopB = await b35CreateShop(
        adminSession.page,
        B36_SHARED_LOGIN,
        B36_SHARED_PASSWORD,
        b36.ownerGroupId,
        `批次36店家B-${RUN}`
      )
      b36.sharedUserId = shopB.userId
      const otherGroup = await b35CreateGroup(adminSession.page, B36_GROUP_OTHER)
      const shopD = await b35CreateShop(
        adminSession.page,
        B36_OTHER_LOGIN,
        B36_OTHER_PASSWORD,
        otherGroup.groupId,
        `批次36别组店家-${RUN}`
      )
      b36.otherUserId = shopD.userId
      must(
        shopB.groupId === b36.ownerGroupId &&
          shopD.groupId === otherGroup.groupId &&
          shopB.userId !== shopD.userId,
        `B 应与卡主同组、D 应在别组：${JSON.stringify({ shopB, shopD, ownerGroupId: b36.ownerGroupId })}`
      )
      const playersProbe = await apiProbe(
        adminSession.page,
        `/api/admin/users?userType=PLAYER&keyword=${encodeURIComponent(PLAYER_USER)}`,
        'GET'
      )
      const playerUser = (playersProbe.body?.data ?? []).find((u) => u.loginName === PLAYER_USER)
      must(
        !!playerUser?.userId,
        `管理员账号列表应能找到玩家「${PLAYER_USER}」（授权负控的目标）：${playersProbe.status}/${JSON.stringify(
          playersProbe.body
        )}`
      )
      b36.playerUserId = playerUser.userId
    } finally {
      await adminSession.context.close()
    }
    must(
      adminSession.errors.length === 0,
      `管理员建 B / D 这条链路不该有未捕获异常：${adminSession.errors.join(' | ')}`
    )

    const sessionB = await b35NewSession('店家B')
    const sessionD = await b35NewSession('店家D')
    try {
      await loginOn(sessionB.page, B36_SHARED_LOGIN, B36_SHARED_PASSWORD)
      await loginOn(sessionD.page, B36_OTHER_LOGIN, B36_OTHER_PASSWORD)

      // ---------- ② 负控：未授权的同组 B / 别组 D 复制 → 403/40307；B 的可复制列表不含它 ----------
      const bCopyUnauthorized = await apiProbe(sessionB.page, `/api/npc-characters/${b36.npcId}/copy`, 'POST')
      must(
        bCopyUnauthorized.status === 403 && bCopyUnauthorized.body?.code === 40307,
        `未授权的同组店家 B 复制应 403/40307：${bCopyUnauthorized.status}/${JSON.stringify(bCopyUnauthorized.body)}`
      )
      const dCopyUnauthorized = await apiProbe(sessionD.page, `/api/npc-characters/${b36.npcId}/copy`, 'POST')
      must(
        dCopyUnauthorized.status === 403 && dCopyUnauthorized.body?.code === 40307,
        `别组店家 D 复制应 403/40307：${dCopyUnauthorized.status}/${JSON.stringify(dCopyUnauthorized.body)}`
      )
      const bCopyableBefore = await b31Ok(
        sessionB.page,
        '/api/copyable-npc-characters',
        'GET',
        undefined,
        '读 B 的可复制列表（授权前）'
      )
      must(
        !(bCopyableBefore ?? []).some((r) => r.characterId === b36.npcId),
        `授权前 B 的可复制列表不应出现该 NPC：${JSON.stringify(bCopyableBefore)}`
      )

      // ---------- ③ 卡主界面授权 B：授权记录 ACTIVE / usedAt 空；B 的列表出现它 ----------
      await page.goto(`${BASE}/npc-characters/${b36.npcId}`, { waitUntil: 'domcontentloaded' })
      await page.locator('[data-testid="npc-share-card"]').waitFor({ state: 'visible', timeout: 15000 })
      await page.locator('[data-testid="npc-share-to"]').fill(b36.sharedUserId)
      await page.locator('[data-testid="npc-share-submit"]').click()
      const shareRow = page
        .locator('[data-testid="npc-share-table"] .el-table__row')
        .filter({ hasText: b36.sharedUserId })
        .first()
      await shareRow.waitFor({ state: 'visible', timeout: 15000 })
      const sharesActive = await b35WaitApi(
        page,
        `/api/npc-characters/${b36.npcId}/shares`,
        (rows) =>
          (rows ?? []).some(
            (s) => s.toUserId === b36.sharedUserId && s.status === 'ACTIVE' && s.usedAt === null
          ),
        '界面授权后授权记录应是 ACTIVE 且 usedAt 为空'
      )
      must(
        Array.isArray(sharesActive),
        `授权列表应是数组：${JSON.stringify(sharesActive)}`
      )

      const bCopyableAfterShare = await b31Ok(
        sessionB.page,
        '/api/copyable-npc-characters',
        'GET',
        undefined,
        '读 B 的可复制列表（授权后）'
      )
      const copyableRowView = (bCopyableAfterShare ?? []).find((r) => r.characterId === b36.npcId)
      must(
        !!copyableRowView &&
          copyableRowView.characterName === B36_NPC_NAME &&
          copyableRowView.ownerId === b36.ownerUserId &&
          !!copyableRowView.shareId,
        `授权后 B 的可复制列表应出现该 NPC（含卡主 / 授权ID）：${JSON.stringify(bCopyableAfterShare)}`
      )

      // ---------- ④ B 界面：NPC 列表 →「可复制的 NPC」→ 行内「复制」→ 该行消失 ----------
      const openCopyableDialog = async () => {
        await sessionB.page.goto(`${BASE}/npc-characters`, { waitUntil: 'domcontentloaded' })
        await sessionB.page.locator('[data-testid="npc-copyable-btn"]').click()
        const dialog = sessionB.page.locator('.el-dialog').filter({ hasText: '可复制的 NPC' }).first()
        await dialog.waitFor({ state: 'visible', timeout: 15000 })
        return dialog
      }
      const waitCopyableRowGone = async (dialog) => {
        await sessionB.page.waitForFunction(
          ({ sel, name }) =>
            !Array.from(document.querySelectorAll(sel)).some((r) => (r.textContent ?? '').includes(name)),
          { sel: '[data-testid="npc-copyable-table"] .el-table__row', name: B36_NPC_NAME },
          { timeout: 15000 }
        )
        must(await dialog.isVisible(), '复制后「可复制的 NPC」弹窗应保持打开（只是该行消失）')
      }

      const dialog = await openCopyableDialog()
      const copyableRow = dialog
        .locator('[data-testid="npc-copyable-table"] .el-table__row')
        .filter({ hasText: B36_NPC_NAME })
        .first()
      await copyableRow.waitFor({ state: 'visible', timeout: 15000 })
      must(
        ((await copyableRow.locator('[data-testid="npc-copyable-owner"]').innerText()) ?? '').trim() ===
          b36.ownerUserId,
        '「可复制的 NPC」行应显示卡主 = 源卡卡主'
      )
      const bCopyRespPromise = sessionB.page.waitForResponse(
        (r) => r.url().endsWith(`/api/npc-characters/${b36.npcId}/copy`) && r.request().method() === 'POST'
      )
      await copyableRow.locator('[data-testid="npc-copyable-copy"]').click()
      const bCopyResp = await bCopyRespPromise
      const bCopyBody = await bCopyResp.json()
      must(
        bCopyResp.status() === 200 && bCopyBody?.code === 0,
        `B 复制应成功（§43.4.3）：${bCopyResp.status()}/${JSON.stringify(bCopyBody)}`
      )
      const bCopyId = bCopyBody?.data?.characterId
      must(
        !!bCopyId &&
          bCopyBody.data.characterName === `${B36_NPC_NAME}（副本）` &&
          bCopyBody.data.userId === b36.sharedUserId &&
          bCopyBody.data.characterKind === 'NPC',
        `B 的副本应归 B 且名字带「（副本）」：${JSON.stringify(bCopyBody?.data)}`
      )
      // 副本内容同样是全卡复制：抽查数值 / 物品 / 天赋与源卡一致
      const bCopyDetail = await b31Ok(sessionB.page, `/api/npc-characters/${bCopyId}`, 'GET', undefined, '读 B 的副本')
      must(
        bCopyDetail.level === 3 && bCopyDetail.strength === 60 && bCopyDetail.raceId === b36.raceId,
        `B 的副本数值应照抄源卡：${JSON.stringify(bCopyDetail)}`
      )
      const bCopyItems = await b31Ok(
        sessionB.page,
        `/api/characters/${bCopyId}/items`,
        'GET',
        undefined,
        '读 B 副本的持有物品'
      )
      must(
        (bCopyItems?.items ?? []).some((r) => r.itemId === b36.itemDefId && r.quantity === 2) &&
          (bCopyItems?.items ?? []).some((r) => r.itemId === b36.backpackDefId && r.equipSlot === 'BACKPACK'),
        `B 的副本应带上背包与消耗品：${JSON.stringify(bCopyItems?.items)}`
      )
      await waitCopyableRowGone(dialog)

      // 授权一次性消费：B 列表不再返回、再复制 403/40307；卡主授权列表变 USED + usedAt 落库
      const bCopyableAfterUsed = await b31Ok(
        sessionB.page,
        '/api/copyable-npc-characters',
        'GET',
        undefined,
        '读 B 的可复制列表（复制后）'
      )
      must(
        !(bCopyableAfterUsed ?? []).some((r) => r.characterId === b36.npcId),
        `复制后 B 的可复制列表不应再出现该 NPC（§43.4.5）：${JSON.stringify(bCopyableAfterUsed)}`
      )
      const bCopyAgain = await apiProbe(sessionB.page, `/api/npc-characters/${b36.npcId}/copy`, 'POST')
      must(
        bCopyAgain.status === 403 && bCopyAgain.body?.code === 40307,
        `授权用掉后 B 再复制应 403/40307：${bCopyAgain.status}/${JSON.stringify(bCopyAgain.body)}`
      )
      const sharesUsed = await b31Ok(
        page,
        `/api/npc-characters/${b36.npcId}/shares`,
        'GET',
        undefined,
        '读卡主的授权列表（B 复制后）'
      )
      const usedShare = (sharesUsed ?? []).find((s) => s.toUserId === b36.sharedUserId)
      must(
        usedShare?.status === 'USED' && !!usedShare?.usedAt,
        `B 复制后授权应置 USED 且 usedAt 非空（§43.4.5）：${JSON.stringify(usedShare)}`
      )
      // 界面上也能看到「已使用 / 已使用时间」（刷新授权列表后读真实渲染）
      await page.locator('[data-testid="npc-shares-refresh"]').click()
      const statusCell = page
        .locator('[data-testid="npc-share-table"] .el-table__row')
        .filter({ hasText: b36.sharedUserId })
        .first()
        .locator('[data-testid="npc-share-row-status"]')
      await b35WaitText(page, statusCell, '已使用', '复制成功后授权状态应显示「已使用」')
      const usedAtText = (
        (await page
          .locator('[data-testid="npc-share-table"] .el-table__row')
          .filter({ hasText: b36.sharedUserId })
          .first()
          .locator('[data-testid="npc-share-row-usedat"]')
          .innerText()) ?? ''
      ).trim()
      must(usedAtText !== '—', `「已使用时间」应有值（usedAt 落库）：实际「${usedAtText}」`)

      // ---------- ⑤ 卡主再次授权 B（复用同一行、清 usedAt）→ B 可再复制一次 ----------
      await page.locator('[data-testid="npc-share-to"]').fill(b36.sharedUserId)
      await page.locator('[data-testid="npc-share-submit"]').click()
      const sharesActiveAgain = await b35WaitApi(
        page,
        `/api/npc-characters/${b36.npcId}/shares`,
        (rows) =>
          (rows ?? []).some(
            (s) => s.toUserId === b36.sharedUserId && s.status === 'ACTIVE' && s.usedAt === null
          ),
        '再次授权后授权应复用同一行并回到 ACTIVE / usedAt 清空'
      )
      must(
        (sharesActiveAgain ?? []).filter((s) => s.toUserId === b36.sharedUserId).length === 1,
        `同一「卡 + 店家」应只有一行授权（§43.4.5）：${JSON.stringify(sharesActiveAgain)}`
      )

      const dialog2 = await openCopyableDialog()
      await dialog2.locator('[data-testid="npc-copyable-refresh"]').click()
      const copyableRow2 = dialog2
        .locator('[data-testid="npc-copyable-table"] .el-table__row')
        .filter({ hasText: B36_NPC_NAME })
        .first()
      await copyableRow2.waitFor({ state: 'visible', timeout: 15000 })
      const bCopyResp2Promise = sessionB.page.waitForResponse(
        (r) => r.url().endsWith(`/api/npc-characters/${b36.npcId}/copy`) && r.request().method() === 'POST'
      )
      await copyableRow2.locator('[data-testid="npc-copyable-copy"]').click()
      const bCopyResp2 = await bCopyResp2Promise
      must(
        bCopyResp2.status() === 200 && (await bCopyResp2.json())?.code === 0,
        `再次授权后 B 应能再复制一次：${bCopyResp2.status()}`
      )
      await waitCopyableRowGone(dialog2)
      const bOwnNpcs = await b31Ok(sessionB.page, '/api/npc-characters', 'GET', undefined, '读 B 的 NPC 列表')
      must(
        (bOwnNpcs ?? []).filter((r) => r.characterName === `${B36_NPC_NAME}（副本）`).length === 2,
        `B 应有两张同名「（副本）」的 NPC（两次授权各复制一次）：${JSON.stringify(
          (bOwnNpcs ?? []).map((r) => r.characterName)
        )}`
      )

      // ---------- ⑥ 负控：授权给别组 / 玩家 → 400/40000；别组 D 复制 → 403/40307 ----------
      const shareOtherGroup = await apiProbe(page, `/api/npc-characters/${b36.npcId}/shares`, 'POST', {
        toUserId: b36.otherUserId
      })
      must(
        shareOtherGroup.status === 400 && shareOtherGroup.body?.code === 40000,
        `授权给别组店家应 400/40000（§43.4.1）：${shareOtherGroup.status}/${JSON.stringify(shareOtherGroup.body)}`
      )
      const sharePlayer = await apiProbe(page, `/api/npc-characters/${b36.npcId}/shares`, 'POST', {
        toUserId: b36.playerUserId
      })
      must(
        sharePlayer.status === 400 && sharePlayer.body?.code === 40000,
        `授权给玩家应 400/40000（§43.4.1）：${sharePlayer.status}/${JSON.stringify(sharePlayer.body)}`
      )
      const dCopyAfter = await apiProbe(sessionD.page, `/api/npc-characters/${b36.npcId}/copy`, 'POST')
      must(
        dCopyAfter.status === 403 && dCopyAfter.body?.code === 40307,
        `别组店家 D 复制应始终 403/40307：${dCopyAfter.status}/${JSON.stringify(dCopyAfter.body)}`
      )

      await sessionB.page.screenshot({ path: path.join(OUT, '68-npc-copyable-once.png') })
      must(
        sessionB.errors.length === 0,
        `店家 B 复制 / 列表链路不该有未捕获异常：${sessionB.errors.join(' | ')}`
      )
      must(sessionD.errors.length === 0, `别组店家 D 负控链路不该有未捕获异常：${sessionD.errors.join(' | ')}`)
    } finally {
      await sessionB.context.close()
      await sessionD.context.close()
    }

    const freshErrors = pageErrors.slice(before)
    must(freshErrors.length === 0, `NPC 一次性授权 / 再授权这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
  }
)

// =====================================================================================
// 契约 §44.3 / §44.4 / §44.6：第 69 / 70 条
//
// 69（武器伤害主路径）：管理员**界面**建武器（`weapon_damage = 7`，走一遍新字段的显示 / 回显）→
//   给攻方 NPC 装备到右手 → 固定 `randomSeed` 建战斗（§16.3 的测试注入字段）→ **战斗页**发 `WEAPON_DAMAGE` →
//   断言命中值 / 伤害值**都等于按 §44.3 公式手算的值**、目标生命按差额减少、行动记录 `itemId` 是该武器；
//   负控：`characterItemId` 换成消耗品 / 未装备武器 → `400` / `40000`（且不扣血）。
//
// 70（空手与自动判定扩展）：不传 `characterItemId` 发 `WEAPON_DAMAGE` → 成功、伤害 =「武器修正 0」的手算值；
//   把 NPC 方唯一在战者打到生命 0 → 本战役 `UNFIGHTABLE`、且**自动判定触发**（`FINISHED` / `result = PLAYER_WIN`；
//   §44.3 第 6 步把 §38.6 的触发条件从「只 `SKILL_DAMAGE`」扩为「两种伤害行动」）。
//
// 造数纪律沿用批次 31/32/36：前置走既有端点（管理员定义 / 建卡 / 发物品 / 建战斗），
// **被判的界面行为走真浏览器点击**（物品定义表单、战斗页「武器伤害」面板）。
// =====================================================================================

const B37_WEAPON_NAME = `批次37冒烟武器-${RUN}`
/** 武器修正（§44.3 伤害公式里的 weapon_damage）。 */
const B37_WEAPON_DAMAGE = 7
const B37_CONSUMABLE_NAME = `批次37冒烟药水-${RUN}`
const B37_BACKPACK_NAME = `批次37冒烟背包-${RUN}`
const B37_RACE_NAME = `批次37冒烟种族-${RUN}`
const B37_ATTACKER_NAME = `批次37冒烟攻方-${RUN}`
const B37_VICTIM_NAME = `批次37冒烟受方-${RUN}`
const B37_SCENARIO_NAME = `批次37冒烟剧本-${RUN}`
const B37_CHAPTER_NAME = `批次37冒烟章节-${RUN}`
const B37_CAMPAIGN_NAME = `批次37冒烟战役-${RUN}`
const B37_MAP_NAME = `批次37冒烟地图-${RUN}`
/** 第 70 条：空手目标 NPC / 玩家卡 / 另一条剧本链路（第 69 条的战斗必须保持在战，不共用战役）。 */
const B37_BARE_TARGET_NAME = `批次37冒烟空手目标-${RUN}`
const B37_PLAYER_CARD = `批次37冒烟玩家卡-${RUN}`
/**
 * 第 70 条的**专用同组玩家**（不用 demo_player）。
 *
 * 原因：第 68 条会走「建同组」兜底，把 demo_shop 移进 `批次36同组-<RUN>`——它读的
 * `GET /api/users/me` 响应里**没有 `groupId`**（§29.3 明确该视图不变），于是 `if (!ownerGroupId)`
 * 恒成立，演示店家每轮都会被挪进一个新组。此后 demo_player 与 demo_shop 不同组，
 * 「店家拉人进战役」会被 D40 的组闸以 **40925** 拒（正确行为）。所以本条自己注册一个
 * **组 = demo_shop 当前组**的专用玩家；登录名带 RUN，重跑不撞名，也不依赖「库是干净的」。
 */
const B37_PLAYER_LOGIN = `b37bare${RUN}`
/** 密码规则（项目校验）：9 ~ 13 位、同时含英文字母和数字、不得含特殊字符。 */
const B37_PLAYER_PASSWORD = 'B37Bare123'
const B37_70_SCENARIO_NAME = `批次37冒烟剧本B-${RUN}`
const B37_70_CHAPTER_NAME = `批次37冒烟章节B-${RUN}`
const B37_70_CAMPAIGN_NAME = `批次37冒烟战役B-${RUN}`
const B37_70_MAP_NAME = `批次37冒烟地图B-${RUN}`
/** 固定种子（§16.3：同种子 → 同串骰值）。本条的命中不靠猜骰子：命中值按公式做到 ≥ 20，1d20 恒命中。 */
const B37_SEED = 370037

/** 第 69 条共享的本轮对象。 */
const b37 = {
  raceId: '',
  weaponDefId: '',
  consumableDefId: '',
  backpackDefId: '',
  campaignId: '',
  mapId: '',
  battleId: '',
  attackerId: '',
  victimId: '',
  ccAttacker: '',
  ccVictim: '',
  /** 攻方身上三行持有物品：已装右手的武器 / 用作负控的消耗品 / 未装备的第二把武器。 */
  equippedWeaponRowId: '',
  consumableRowId: '',
  unequippedWeaponRowId: ''
}

/** 第 70 条共享的本轮对象。 */
const b37Bare = {
  campaignId: '',
  mapId: '',
  chapterId: '',
  battleId: '',
  npcId: '',
  ccNpc: '',
  playerUserId: '',
  playerCardId: '',
  ccPlayer: '',
  /** 玩家会话（第 ④ 步在战役桌面上发 WEAPON_DAMAGE，用完再关）。 */
  playerSession: null
}

/**
 * ：管理员**经界面**新建一件武器，走「武器伤害」字段（契约 §44.4 / §44.6）。
 *
 * 断言三层，与 `b32CreateConsumableViaUi` 同构：
 * 1. 没选类型时该字段**不显示**（契约「仅武器类型显示」）；
 * 2. 列表「武器伤害」列回显 / 重开编辑回显（回显走 `GET /api/items/{id}`，不拿提交前的 DOM 当证据）；
 * 3. `GET /api/items` 的 `weaponDamage` 真值 = 提交值。
 */
async function b37CreateWeaponViaUi(adminPage, itemName, weaponDamage) {
  await adminPage.goto(`${BASE}/items`, { waitUntil: 'domcontentloaded' })
  await adminPage.locator('[data-testid="item-create-button"]').waitFor({ state: 'visible', timeout: 15000 })
  await adminPage.locator('[data-testid="item-create-button"]').click()
  const dialog = adminPage.locator('.el-dialog').filter({ hasText: '新建物品' }).first()
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  await dialog.locator('[data-testid="item-name-input"]').fill(itemName)

  // 契约 §44.6「仅武器类型显示」：没选类型时该字段根本不该出现在表单里
  must(
    (await dialog.locator('[data-testid="item-weapon-damage-input"]').count()) === 0,
    '没选类型时「武器伤害」输入不应显示（只有武器可填，契约 §44.4 / §44.6）'
  )

  await pickSelectByText(adminPage, dialog.locator('[data-testid="item-type-select"]'), '武器')
  const damageInput = dialog.locator('[data-testid="item-weapon-damage-input"] input')
  await damageInput.waitFor({ state: 'visible', timeout: 15000 })
  await b29WaitEnabled(adminPage, damageInput, '选了「武器」后的「武器伤害」输入（应可填）')
  await typeInto(damageInput, String(weaponDamage))
  await typeInto(dialog.locator('[data-testid="item-volume-input"] input'), '0')
  await dialog.locator('[data-testid="item-submit"]').click()
  await dialog.waitFor({ state: 'hidden', timeout: 15000 })
  await waitForRowText(adminPage, itemName)

  const row = adminPage.locator('[data-testid="item-table"] .el-table__row').filter({ hasText: itemName }).first()
  // 列表与详情都是异步回读的：轮询到目标值，不拿「刚渲染一半」的单元格当证据
  let damageCell = ''
  const cellDeadline = Date.now() + 15000
  while (Date.now() < cellDeadline) {
    damageCell = ((await row.locator('[data-testid="item-weapon-damage"]').innerText().catch(() => '')) ?? '').trim()
    if (damageCell === String(weaponDamage)) {
      break
    }
    await adminPage.waitForTimeout(120)
  }
  must(
    damageCell === String(weaponDamage),
    `物品列表的「武器伤害」列应回显 ${weaponDamage}（§44.6）：实际「${damageCell}」`
  )

  await row.locator('[data-testid="item-edit"]').click()
  const editDialog = adminPage.locator('.el-dialog').filter({ hasText: '编辑物品' }).first()
  await editDialog.waitFor({ state: 'visible', timeout: 15000 })
  let echoed = ''
  const echoDeadline = Date.now() + 15000
  while (Date.now() < echoDeadline) {
    echoed = await editDialog.locator('[data-testid="item-weapon-damage-input"] input').inputValue().catch(() => '')
    if (echoed === String(weaponDamage)) {
      break
    }
    await adminPage.waitForTimeout(120)
  }
  must(
    echoed === String(weaponDamage),
    `重开编辑弹窗应回显武器伤害 ${weaponDamage}（GET /api/items/{id}，§44.4）：实际「${echoed}」`
  )
  await editDialog.getByRole('button', { name: '取消' }).click()
  await editDialog.waitFor({ state: 'hidden', timeout: 15000 })

  const listProbe = await apiProbe(adminPage, '/api/items', 'GET')
  const def = (listProbe.body?.data ?? []).find((it) => it.itemName === itemName)
  must(
    !!def?.itemId && def.itemType === 'WEAPON' && def.weaponDamage === weaponDamage,
    `武器落库应是 type=WEAPON / weaponDamage=${weaponDamage}（§44.4）：实际 ${JSON.stringify(def)}`
  )
  return def.itemId
}

/** ：给角色卡发一件物品并装到指定装备槽（`RIGHT_HAND` 等），返回 `characterItemId`。 */
async function b37EquipToSlot(characterId, itemId, equipSlot) {
  const row = await b32AddItem(characterId, itemId, 1)
  await b31Ok(
    page,
    `/api/characters/${characterId}/items/${row.characterItemId}/equip`,
    'POST',
    { equipSlot },
    `把物品装到 ${equipSlot}`
  )
  return row.characterItemId
}

/** ：进战役桌面 → 打开主持区 → 选中指定战斗（等详情真的回显 battleId，不按「第一场」猜）。 */
async function b37OpenBattlePage(campaignId, battleId) {
  await b52OpenHostPanel(campaignId)
  await page
    .locator('[data-testid="board-host-table"] .el-table__row')
    .first()
    .waitFor({ state: 'visible', timeout: 15000 })
  await page.locator('[data-testid="board-host-table"] .el-table__row').first().locator('button').first().click()
  await page.waitForFunction(
    (id) => document.querySelector('[data-testid="board-host-detail"]')?.textContent?.includes(id),
    battleId,
    { timeout: 15000 }
  )
}

// ---------- 第 69 条（§44.3 / §44.4 / §44.6 武器伤害主路径 + 负控） ----------
await check(
  '批次37：界面建武器(weapon_damage=7)+装备右手 → 固定种子战斗页发 WEAPON_DAMAGE → 命中值 21 / 伤害值 8 与 §44.3 手算逐值相等、目标生命 10→2、行动记录 itemId=武器；负控：消耗品/未装备武器 400/40000（§44.3 / §44.4 / §44.6 / D64）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 管理员：界面建武器（7）+ 消耗品（负控 & 非武器 0 的落库）+ 背包；种族（力量 1 / 体质 1） ----------
    const adminSession = await b35NewSession('管理员')
    try {
      await loginOn(adminSession.page, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      b37.weaponDefId = await b37CreateWeaponViaUi(adminSession.page, B37_WEAPON_NAME, B37_WEAPON_DAMAGE)
      // 消耗品：既做负控（characterItemId 传消耗品 → 400/40000），也顺带验证「非武器提交 weaponDamage = 0」
      b37.consumableDefId = await b32CreateConsumableViaUi(adminSession.page, B37_CONSUMABLE_NAME, 10)
      const itemProbe = await apiProbe(adminSession.page, '/api/items', 'GET')
      const consumableDef = (itemProbe.body?.data ?? []).find((it) => it.itemId === b37.consumableDefId)
      must(
        consumableDef && (consumableDef.weaponDamage ?? 0) === 0,
        `非武器（消耗品）落库的 weaponDamage 必须是 0（§44.4：仅武器可 > 0）：实际 ${JSON.stringify(consumableDef)}`
      )
      b37.backpackDefId = await b32CreateItem(adminSession.page, {
        itemName: B37_BACKPACK_NAME,
        itemType: 'BACKPACK',
        armorPart: null,
        volume: 0,
        capacity: 20,
        itemDesc: null,
        effectDesc: null,
        healAmount: 0,
        weaponDamage: 0,
        stackable: 0,
        isCurrency: 0,
        effects: []
      })
      b37.raceId = await b32CreateRace(adminSession.page, B37_RACE_NAME, {
        strength: 1,
        constitution: 1,
        spirit: 0,
        agility: 0,
        charm: 0
      })
    } finally {
      await adminSession.context.close()
    }
    must(
      !!b37.weaponDefId && !!b37.consumableDefId && !!b37.backpackDefId && !!b37.raceId,
      '管理员前置（武器 / 消耗品 / 背包 / 种族）应全部建好'
    )
    must(adminSession.errors.length === 0, `管理员建武器 / 消耗品链路不该有未捕获异常：${adminSession.errors.join(' | ')}`)

    // ---------- ② 本轮剧本 / 章节 / 战役 / 地图 + 攻方、受方 NPC ----------
    const fresh = await b26CreateScenarioCampaignMap({
      scenarioName: B37_SCENARIO_NAME,
      chapterName: B37_CHAPTER_NAME,
      campaignName: B37_CAMPAIGN_NAME,
      mapName: B37_MAP_NAME,
      rowCount: 3,
      colCount: 4
    })
    must(!!fresh.campaignId && !!fresh.mapId, `本轮战役 / 地图应已建好：${JSON.stringify(fresh)}`)
    b37.campaignId = fresh.campaignId
    b37.mapId = fresh.mapId

    // 攻方：种族（力量 1 / 体质 1）+ 自由 10 点全给力量 → 力量 11 / 体质 1。
    //   命中值 = 10 + 敏捷 0 + 力量 11 + 魅力 0 − 目标敏捷 0 = **21** → 1d20（1~20）恒命中（不靠种子猜）。
    //   伤害 = 天赋 0 + 武器 7 + 精神 0 + 力量 11 − 目标体质 10 − 目标力量 0 − 减伤 0 + 格 0 − 格 0 = **8**。
    b37.attackerId = await b32CreateNpc(B37_ATTACKER_NAME, b37.raceId, {
      strength: 11,
      constitution: 1,
      spirit: 0,
      agility: 0,
      charm: 0
    })
    // 受方：无种族，自由 10 点全给体质 → 体质 10 → 生命上限 = 体质 = 10（§25.3）；挨一击 8 剩 2，不触发自动判定。
    b37.victimId = await b31CreateNpc(B37_VICTIM_NAME, {
      strength: 0,
      constitution: 10,
      spirit: 0,
      agility: 0,
      charm: 0
    })
    const victimCardBefore = await b32Npc(b37.victimId)
    must(
      victimCardBefore.healthPoint === 10 && victimCardBefore.maxHealthPoint === 10,
      `受方生命上限 / 当前生命应为 10（§25.3：生命上限 = 体质）：实际 ${JSON.stringify({
        healthPoint: victimCardBefore.healthPoint,
        maxHealthPoint: victimCardBefore.maxHealthPoint
      })}`
    )

    b37.ccAttacker = await b31PlaceCard(page, b37.campaignId, b37.attackerId, '攻方 NPC')
    b37.ccVictim = await b31PlaceCard(page, b37.campaignId, b37.victimId, '受方 NPC')

    // ---------- ③ 攻方：背包 + 武器（右手）+ 消耗品 + 第二把未装备武器（负控） ----------
    await b32EquipBackpack(b37.attackerId, b37.backpackDefId)
    b37.equippedWeaponRowId = await b37EquipToSlot(b37.attackerId, b37.weaponDefId, 'RIGHT_HAND')
    b37.consumableRowId = (await b32AddItem(b37.attackerId, b37.consumableDefId, 1)).characterItemId
    // 同一件武器定义再发一把、**不装备**：契约 §44.3 第 1 步要求 equip_slot ∈ {LEFT_HAND, RIGHT_HAND} → 40000
    b37.unequippedWeaponRowId = (await b32AddItem(b37.attackerId, b37.weaponDefId, 1)).characterItemId
    const attackerItemsBefore = await b32ItemsOf(b37.attackerId)
    must(
      attackerItemsBefore.some(
        (r) =>
          r.characterItemId === b37.equippedWeaponRowId && r.equipSlot === 'RIGHT_HAND' && r.status === 'HELD'
      ),
      `武器应已装备在右手且 HELD（§44.3 第 1 步）：实际 ${JSON.stringify(
        attackerItemsBefore.map((r) => `${r.characterItemId}/${r.equipSlot}/${r.status}`)
      )}`
    )
    must(
      attackerItemsBefore.some(
        (r) => r.characterItemId === b37.unequippedWeaponRowId && !r.equipSlot && r.status === 'HELD'
      ),
      `用作负控的第二把武器应是「HELD 且未装备」：实际 ${JSON.stringify(
        attackerItemsBefore.map((r) => `${r.characterItemId}/${r.equipSlot ?? ''}/${r.status}`)
      )}`
    )

    // ---------- ④ 固定种子建战斗（§16.3 的测试注入字段 randomSeed）+ 加参战者 ----------
    const battle = await b31Ok(
      page,
      `/api/campaigns/${b37.campaignId}/battles`,
      'POST',
      { mapId: b37.mapId, randomSeed: B37_SEED },
      '按固定 randomSeed 建战斗'
    )
    b37.battleId = battle.battleId
    must(
      battle.randomSeed === B37_SEED,
      `建战斗响应应回显落库的 randomSeed=${B37_SEED}（§16.3）：实际 ${JSON.stringify(battle.randomSeed)}`
    )
    await b31Ok(page, `/api/battles/${b37.battleId}/participants`, 'POST', { campaignCharacterId: b37.ccAttacker }, '加攻方参战')
    await b31Ok(page, `/api/battles/${b37.battleId}/participants`, 'POST', { campaignCharacterId: b37.ccVictim }, '加受方参战')

    // ---------- ⑤ 战斗页发 WEAPON_DAMAGE（真界面；断言接口响应 + 可见回执 + 行动结果面板） ----------
    await b37OpenBattlePage(b37.campaignId, b37.battleId)
    await pickSelectByText(page, page.locator('[data-testid="board-host-weapon-actor"]'), B37_ATTACKER_NAME)
    await b32WaitSelectEnabled('board-host-weapon-select', '武器伤害的武器下拉（行动者装备读回来后才可用）')
    const weaponSelect = page.locator('[data-testid="board-host-weapon-select"]')
    const weaponOptions = await b27ReadSelectOptions(page, weaponSelect, (texts) =>
      texts.some((t) => t.includes(B37_WEAPON_NAME))
    )
    must(
      weaponOptions.some((t) => t.includes('空手')),
      `武器下拉必须含「空手」选项（契约 §44.6）：实际 ${JSON.stringify(weaponOptions)}`
    )
    must(
      weaponOptions.some((t) => t.includes(B37_WEAPON_NAME) && t.includes(String(B37_WEAPON_DAMAGE))),
      `武器下拉只列行动者**已装备**的武器并显示武器伤害 ${B37_WEAPON_DAMAGE}（§44.6）：实际 ${JSON.stringify(
        weaponOptions
      )}`
    )
    must(
      weaponOptions.length === 2,
      `武器下拉应只有「空手」+ 1 把已装备武器（攻方身上第二把同定义武器**未装备**，不得出现；§44.3 第 1 步）：实际 ${JSON.stringify(
        weaponOptions
      )}`
    )
    await pickSelectByText(page, weaponSelect, B37_WEAPON_NAME)
    // 选中后 Vue 才渲染出「武器修正 N」：等待文案真的出现，不读渲染一半的 DOM
    const weaponTip = await b35WaitText(
      page,
      page.locator('[data-testid="board-host-weapon-damage-tip"]'),
      String(B37_WEAPON_DAMAGE),
      `选中武器后的「武器伤害」提示（应含 ${B37_WEAPON_DAMAGE}）`
    )
    must(
      weaponTip.includes(String(B37_WEAPON_DAMAGE)),
      `选中武器后应显示武器伤害 ${B37_WEAPON_DAMAGE}（§44.6）：实际「${weaponTip}」`
    )
    await pickSelectByText(page, page.locator('[data-testid="board-host-weapon-target"]'), B37_VICTIM_NAME)

    const actionRespPromise = page.waitForResponse(
      (r) =>
        r.request().method() === 'POST' &&
        /\/api\/(campaigns|battles)\/[^/]+\/actions$/.test(new URL(r.url()).pathname)
    )
    await page.locator('[data-testid="board-host-weapon-damage"]').click()
    const actionResp = await actionRespPromise
    const actionBody = await actionResp.json()
    must(
      actionResp.status() === 200 && actionBody?.code === 0 && actionBody?.data?.actionType === 'WEAPON_DAMAGE',
      `战斗页武器伤害应成功且返回 actionType=WEAPON_DAMAGE（§44.3）：实际 ${actionResp.status()}/${JSON.stringify(
        actionBody
      )}`
    )
    const action = actionBody.data
    // 命中值 / 掷值：命中值按 §44.3 公式手算，掷值从响应读（固定种子，且 21 ≥ 1d20 上界 → 必中）
    must(action.hitValue === 21, `命中值按 §44.3 公式手算应为 21（10 + 力量 11）：实际 ${action.hitValue}`)
    must(
      Number.isInteger(action.hitRoll) && action.hitRoll >= 1 && action.hitRoll <= 20,
      `掷值应是 1d20（1~20）：实际 ${JSON.stringify(action.hitRoll)}`
    )
    must(
      action.isHit === 1 && action.hitRoll <= action.hitValue,
      `命中值 21 ≥ 任一 1d20 → 必中（§44.3 第 2 步）：实际 hitRoll=${action.hitRoll} / hitValue=${action.hitValue} / isHit=${action.isHit}`
    )
    // 伤害值：手算 = 武器 7 + 力量 11 − 目标体质 10 = 8（天赋 / 精神 / 目标力量 / 减伤 / 格子全 0）
    must(
      action.damageValue === 8,
      `伤害值按 §44.3 公式手算应为 8（武器 7 + 力量 11 − 目标体质 10）：实际 ${action.damageValue}`
    )
    must(
      action.healthBefore === 10 && action.healthAfter === 2,
      `目标生命应是 10 → 2（差额 = 伤害值，§44.3 第 4 步）：实际 ${JSON.stringify({
        healthBefore: action.healthBefore,
        healthAfter: action.healthAfter
      })}`
    )
    must(
      action.itemId === b37.weaponDefId,
      `行动记录的 itemId 应是该武器定义 ID（§44.3 第 4 步）：实际 ${JSON.stringify(action.itemId)}`
    )
    // 可见回执（§44.6：结果区显示命中 / 伤害 / 目标剩余生命）
    const weaponHint = await b35WaitText(
      page,
      page.locator('[data-testid="board-host-weapon-hint"]'),
      '命中',
      '武器伤害的可见回执'
    )
    must(
      weaponHint.includes('命中') && weaponHint.includes('8') && weaponHint.includes('10') && weaponHint.includes('2'),
      `武器伤害可见回执应含命中 / 伤害 8 / 目标生命 10→2（§44.6）：实际「${weaponHint}」`
    )
    // 行动结果面板（BattleActionView 原样展示）
    must((await b32WaitDescription('行动类型', '武器伤害')) === '武器伤害', '行动结果「行动类型」应显示字典中文「武器伤害」')
    must((await b32WaitDescription('物品ID', b37.weaponDefId)) === b37.weaponDefId, '行动结果「物品ID」应是武器定义 ID')
    must((await b32WaitDescription('物品名', B37_WEAPON_NAME)) === B37_WEAPON_NAME, '行动结果「物品名」应显示武器名')
    must((await b32WaitDescription('伤害值', '8')) === '8', '行动结果「伤害值」应显示 8')
    must((await b32WaitDescription('生命值(后)', '2')) === '2', '行动结果「生命值(后)」应显示 2')
    // 目标真值：生命差额 = 伤害值（（D95 镜像）读战役副本 /board，不读实际卡）
    const victimAfter = await b75BoardRow(b37.campaignId, b37.ccVictim)
    must(
      victimAfter.healthPoint === 2,
      `目标战役内 healthPoint 应因 8 点伤害从 10 减到 2（§44.3 第 4 步 / 契约 §72.4）：实际 ${victimAfter.healthPoint}`
    )

    // ---------- ⑥ 负控：characterItemId = 消耗品 / 未装备武器 → 400 / 40000，且不扣血 ----------
    const weaponActionProbe = (characterItemId) =>
      apiProbe(page, `/api/battles/${b37.battleId}/actions`, 'POST', {
        actionType: 'WEAPON_DAMAGE',
        actorCampaignCharacterId: b37.ccAttacker,
        targetCampaignCharacterId: b37.ccVictim,
        ...(characterItemId ? { characterItemId } : {})
      })
    const consumableNeg = await weaponActionProbe(b37.consumableRowId)
    must(
      consumableNeg.status === 400 && consumableNeg.body?.code === 40000,
      `武器伤害传消耗品应 400/40000（§44.3 第 1 步「item_type = WEAPON」/ §44.5）：${consumableNeg.status}/${JSON.stringify(
        consumableNeg.body
      )}`
    )
    const unequippedNeg = await weaponActionProbe(b37.unequippedWeaponRowId)
    must(
      unequippedNeg.status === 400 && unequippedNeg.body?.code === 40000,
      `武器伤害传未装备武器应 400/40000（§44.3 第 1 步「equip_slot ∈ {LEFT_HAND, RIGHT_HAND}」/ §44.5）：${
        unequippedNeg.status
      }/${JSON.stringify(unequippedNeg.body)}`
    )
    const victimAfterNeg = await b75BoardRow(b37.campaignId, b37.ccVictim)
    must(
      victimAfterNeg.healthPoint === 2,
      `被拒的武器伤害不得扣血（§44.3 第 1 步：校验不过不结算）：实际 healthPoint=${victimAfterNeg.healthPoint}`
    )

    await page.screenshot({ path: path.join(OUT, '69-weapon-damage.png') })
    const freshErrors = pageErrors.slice(before)
    must(freshErrors.length === 0, `武器伤害主路径 / 负控这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
  }
)

// ---------- 第 70 条（§44.1 决策 3 / §44.3 第 6 步 空手与自动判定扩展） ----------
await check(
  '批次37：空手 WEAPON_DAMAGE 成功且伤害 =「武器修正 0」手算值(10) → 目标生命 1→≤0 → 本战役 UNFIGHTABLE + 自动判定触发(战斗 FINISHED / result=PLAYER_WIN)（§44.1 / §44.3 第 6 步 / §38.6 / §44.6）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length
    must(!!b37.raceId, '第 69 条应先建好种族（本条复用：力量 1 / 体质 1）——b37.raceId 为空说明上一条没跑到')

    // ---------- ① 本轮剧本 / 章节 / 战役 / 地图；NPC 方唯一在战者（生命 1） ----------
    const fresh = await b26CreateScenarioCampaignMap({
      scenarioName: B37_70_SCENARIO_NAME,
      chapterName: B37_70_CHAPTER_NAME,
      campaignName: B37_70_CAMPAIGN_NAME,
      mapName: B37_70_MAP_NAME,
      rowCount: 3,
      colCount: 4
    })
    must(!!fresh.campaignId && !!fresh.mapId, `第 70 条战役 / 地图应已建好：${JSON.stringify(fresh)}`)
    b37Bare.campaignId = fresh.campaignId
    b37Bare.mapId = fresh.mapId
    b37Bare.chapterId = fresh.chapterId

    // ---------- ②′ 让这张图成为战役桌面的「最新进度章节」的地图（§54.5 / §54.10）----------
    //
    // 桌面的地图 = **已结束场次里 session_no 最大、且写了进度章节**的那一场的章节 → 它的图。
    // 战斗台不需要这一环（它直接列战役的所有图），战役桌面需要——这是两者的口径差。
    const session = await b31Ok(
      page,
      `/api/campaigns/${b37Bare.campaignId}/sessions`,
      'POST',
      { plannedStartAt: null, plannedEndAt: null },
      '排一场（给战役桌面一个「进度章节」的落点）'
    )
    await b31Ok(page, `/api/sessions/${session.sessionId}/start`, 'POST', undefined, '开始这场')
    await b31Ok(
      page,
      `/api/sessions/${session.sessionId}/finish`,
      'POST',
      { progressChapterId: b37Bare.chapterId, summary: '批次 37 第 70 条夹具：把这一章推进为进度章节' },
      '结束这场并写进度章节（桌面据此取图）'
    )

    // 空手目标 NPC：无种族，自由 10 点 = 体质 1 + 魅力 9（魅力不参与武器伤害公式，敏捷 0 不降低命中）
    b37Bare.npcId = await b31CreateNpc(B37_BARE_TARGET_NAME, {
      strength: 0,
      constitution: 1,
      spirit: 0,
      agility: 0,
      charm: 9
    })
    const npcBefore = await b32Npc(b37Bare.npcId)
    must(
      npcBefore.healthPoint === 1 && npcBefore.maxHealthPoint === 1,
      `空手目标的生命上限 / 当前生命应为 1（§25.3：生命上限 = 体质 = 1）：实际 ${JSON.stringify({
        healthPoint: npcBefore.healthPoint,
        maxHealthPoint: npcBefore.maxHealthPoint
      })}`
    )
    b37Bare.ccNpc = await b31PlaceCard(page, b37Bare.campaignId, b37Bare.npcId, '空手目标 NPC')

    // ---------- ② 专用同组玩家 + 玩家卡（PLAYER 方，自动判定的「另一方」） ----------
    // 组闸（D40 / 40925）：店家只能把**本组**玩家拉进战役。demo_shop 在批次 36 第 68 条之后会被挪组，
    // demo_player 不再与它同组 → 不能复用。这里从**管理员账号列表**读 demo_shop 当前 groupId，
    // 再**匿名注册**一个该组的专用玩家（不新建脏组、不改既有演示账号，重跑安全）。
    const adminSession = await b35NewSession('管理员')
    let shopGroupId = ''
    try {
      await loginOn(adminSession.page, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      const shopList = await apiProbe(
        adminSession.page,
        `/api/admin/users?userType=SHOP&keyword=${encodeURIComponent(USER)}`,
        'GET'
      )
      const shopRow = (shopList.body?.data ?? []).find((u) => u.loginName === USER)
      must(
        !!shopRow?.userId,
        `管理员账号列表应能找到演示店家 ${USER}：${shopList.status}/${JSON.stringify(shopList.body)}`
      )
      shopGroupId = shopRow.groupId ?? ''
      // **重复跑的前置**：把演示店家还原到演示玩家的组。
      // seed 里两个演示账号同组（`DemoDataSeeder.assignDemoUsersToGroup`），但第 68 条每轮都会走
      // 「建同组」兜底把 demo_shop 挪进 `批次36同组-<RUN>`（它读的 `/api/users/me` 不带 groupId，
      // 兜底恒成立）；之后下一轮开头的既有判据 4（往战役里加 demo_player）就会被 D40 组闸挡住。
      // 这里在**本条夹具**里把演示数据恢复到 seed 的不变式——不改产品、不动后端，只是让整轮可重复跑。
      const demoPlayerList = await apiProbe(
        adminSession.page,
        `/api/admin/users?userType=PLAYER&keyword=${encodeURIComponent(PLAYER_USER)}`,
        'GET'
      )
      const demoPlayerRow = (demoPlayerList.body?.data ?? []).find((u) => u.loginName === PLAYER_USER)
      must(
        !!demoPlayerRow?.userId,
        `管理员账号列表应能找到演示玩家 ${PLAYER_USER}：${demoPlayerList.status}/${JSON.stringify(demoPlayerList.body)}`
      )
      const demoPlayerGroupId = demoPlayerRow.groupId ?? ''
      if (demoPlayerGroupId && shopGroupId !== demoPlayerGroupId) {
        const restored = await apiProbe(adminSession.page, `/api/admin/users/${shopRow.userId}/group`, 'POST', {
          groupId: demoPlayerGroupId
        })
        must(
          restored.status === 200 && restored.body?.code === 0,
          `把演示店家还原到演示玩家组失败（重复跑的前置）：${restored.status}/${JSON.stringify(restored.body)}`
        )
        shopGroupId = demoPlayerGroupId
      }
      if (!shopGroupId) {
        // 兼容老库 / 第 68 条没跑到：演示店家没有组 → 归入「演示店家组」（按名幂等，不新建脏组）
        const groupsResp = await anonymousRequest(adminSession.page, '/api/shop-groups', 'GET')
        const demoGroup = (groupsResp.body?.data ?? []).find((g) => g.groupName === '演示店家组')
        must(
          !!demoGroup?.groupId,
          `注册需要启用组「演示店家组」（§29.6）：实际 ${JSON.stringify(
            (groupsResp.body?.data ?? []).map((g) => g.groupName)
          )}`
        )
        const assigned = await apiProbe(adminSession.page, `/api/admin/users/${shopRow.userId}/group`, 'POST', {
          groupId: demoGroup.groupId
        })
        must(
          assigned.status === 200 && assigned.body?.code === 0,
          `把演示店家归入「演示店家组」失败：${assigned.status}/${JSON.stringify(assigned.body)}`
        )
        shopGroupId = demoGroup.groupId
      }
      // 注册专用玩家（匿名端点；组 = demo_shop 当前组，§29.3 注册必须选启用组）
      const reg = await anonymousRequest(adminSession.page, '/api/auth/register', 'POST', {
        loginName: B37_PLAYER_LOGIN,
        password: B37_PLAYER_PASSWORD,
        groupId: shopGroupId,
        nickname: `批次37冒烟空手玩家-${RUN}`
      })
      must(
        reg.status === 200 && reg.body?.code === 0 && !!reg.body?.data?.userId,
        `注册同组玩家「${B37_PLAYER_LOGIN}」失败（40925 组闸的夹具前置）：${reg.status}/${JSON.stringify(reg.body)}`
      )
      b37Bare.playerUserId = reg.body.data.userId
    } finally {
      await adminSession.context.close()
    }
    must(
      !!shopGroupId && !!b37Bare.playerUserId,
      `第 70 条应已拿到 demo_shop 当前组并注册同组玩家：${JSON.stringify({ shopGroupId, playerUserId: b37Bare.playerUserId })}`
    )
    must(adminSession.errors.length === 0, `读 demo_shop 分组 / 注册同组玩家链路不该有未捕获异常：${adminSession.errors.join(' | ')}`)

    // 玩家卡：种族（力量 1 / 体质 1）+ 自由 10 点全给力量 → 力量 11。
    //   空手伤害 = 天赋 0 + 武器修正 0 + 精神 0 + 力量 11 − 目标体质 1 − 目标力量 0 = **10**（> 目标生命 1）
    //   命中值 = 10 + 敏捷 0 + 力量 11 + 魅力 0 − 目标敏捷 0 = **21**（1d20 恒命中）
    // ⚠️ ：玩家会话**不立刻关**——桌面上的攻击要用它（下面第 ④ 步在
    //   `/my-campaigns/{id}` 上由玩家本人发 WEAPON_DAMAGE）。用完再关。
    const playerSession = await b35NewSession('玩家')
    b37Bare.playerSession = playerSession
    try {
      await loginOn(playerSession.page, B37_PLAYER_LOGIN, B37_PLAYER_PASSWORD)
      const card = await b31Ok(
        playerSession.page,
        '/api/characters',
        'POST',
        {
          characterName: B37_PLAYER_CARD,
          // （契约 §63.4）：补必填的 gender（raceId 由本条显式指定）
          gender: 'M',
          raceId: b37.raceId,
          strength: 11,
          constitution: 1,
          spirit: 0,
          agility: 0,
          charm: 0
        },
        `玩家建卡「${B37_PLAYER_CARD}」`
      )
      b37Bare.playerCardId = card.characterId
      await b31Ok(playerSession.page, `/api/characters/${b37Bare.playerCardId}/enable`, 'POST', undefined, '玩家启用自己的卡')
      // 店家拉人进战役（此时同组，40925 不该再出现）
      await b31Ok(
        page,
        `/api/campaigns/${b37Bare.campaignId}/members`,
        'POST',
        { userId: b37Bare.playerUserId },
        '把同组玩家拉进战役'
      )
      b37Bare.ccPlayer = await b31PlaceCard(playerSession.page, b37Bare.campaignId, b37Bare.playerCardId, '玩家把自己的卡')
      must(playerSession.errors.length === 0, `玩家建卡 / 放卡链路不该有未捕获异常：${playerSession.errors.join(' | ')}`)
    } catch (e) {
      await playerSession.context.close()
      b37Bare.playerSession = null
      throw e
    }
    must(!!b37Bare.ccPlayer && !!b37Bare.ccNpc, '第 70 条的两名参战者（玩家卡 / 空手目标 NPC）应已放进战役')

    // ---------- ③ 固定种子建战斗 + 加两名参战者 ----------
    const battle = await b31Ok(
      page,
      `/api/campaigns/${b37Bare.campaignId}/battles`,
      'POST',
      { mapId: b37Bare.mapId, randomSeed: B37_SEED + 1 },
      '按固定 randomSeed 建战斗'
    )
    b37Bare.battleId = battle.battleId
    await b31Ok(page, `/api/battles/${b37Bare.battleId}/participants`, 'POST', { campaignCharacterId: b37Bare.ccPlayer }, '加玩家卡参战')
    await b31Ok(page, `/api/battles/${b37Bare.battleId}/participants`, 'POST', { campaignCharacterId: b37Bare.ccNpc }, '加 NPC 参战')

    // ---------- ④ 战役桌面（玩家模式）：显式选「空手」发 WEAPON_DAMAGE ----------
    //
    // ⚠️ **（§55.4）改了执行主体**：店家不能替玩家打牌（原判据在战斗台上用店家身份
    //   操作玩家卡 → 40302）。批次 51 给战役桌面加了「攻击」模式，玩家自己在这里发这条动作。
    //   战斗台是**店家专属页**，玩家进不去 —— 所以玩家唯一的攻击入口就是这张桌面。
    const playerPage = b37Bare.playerSession.page
    await playerPage.goto(`${BASE}/my-campaigns/${b37Bare.campaignId}`, { waitUntil: 'domcontentloaded' })
    await playerPage.locator('[data-testid="campaign-workbench"]').waitFor({ state: 'visible', timeout: 20000 })

    // 回合条：玩家卡的回合 → 面板可用（§54.3 严格回合；这条判据要求玩家轮到自己）
    await playerPage.locator('[data-testid="board-attack-button"]').waitFor({ state: 'visible', timeout: 15000 })
    must(
      await playerPage.locator('[data-testid="board-attack-button"]').isEnabled(),
      '玩家轮到自己时「攻击」按钮应可用（§54.8 / §55.4：玩家操作自己的卡）'
    )
    await playerPage.locator('[data-testid="board-attack-button"]').click()
    await playerPage.locator('[data-testid="board-attack-panel"]').waitFor({ state: 'visible', timeout: 15000 })

    // 武器下拉：玩家卡**没有装备任何武器** → 只有「空手」（§44.3 第 1 步）
    const weaponSelect = playerPage.locator('[data-testid="board-attack-weapon"]')
    const weaponOptions = await b27ReadSelectOptions(playerPage, weaponSelect, (texts) =>
      texts.some((t) => t.includes('空手'))
    )
    must(
      weaponOptions.some((t) => t.includes('空手')),
      `没有装备武器的行动者，武器下拉应至少有「空手」选项（§44.6）：实际 ${JSON.stringify(weaponOptions)}`
    )
    must(
      !weaponOptions.some((t) => t.includes(B37_WEAPON_NAME)),
      `玩家卡没有装备任何武器，下拉不应出现武器行（§44.3 第 1 步）：实际 ${JSON.stringify(weaponOptions)}`
    )
    // 显式点选「空手」：证明这条路径在界面上真的点得到，不是"留空恰好也能发"
    await pickSelectByText(playerPage, weaponSelect, '空手')
    await pickSelectByText(playerPage, playerPage.locator('[data-testid="board-attack-target"]'), B37_BARE_TARGET_NAME)

    const actionRespPromise = playerPage.waitForResponse(
      (r) =>
        r.request().method() === 'POST' &&
        /\/api\/campaigns\/[^/]+\/actions$/.test(new URL(r.url()).pathname)
    )
    await playerPage.locator('[data-testid="board-attack-confirm"]').click()
    const actionResp = await actionRespPromise
    const actionBody = await actionResp.json()
    must(
      actionResp.status() === 200 && actionBody?.code === 0 && actionBody?.data?.actionType === 'WEAPON_DAMAGE',
      `空手 WEAPON_DAMAGE 应成功（§44.1 决策 3「允许空手」）：实际 ${actionResp.status()}/${JSON.stringify(actionBody)}`
    )
    const action = actionBody.data
    must(
      action.itemId === null,
      `空手行动记录的 itemId 必须留空（§44.3 第 4 步）：实际 ${JSON.stringify(action.itemId)}`
    )
    must(action.hitValue === 21, `空手命中值按 §44.3 公式手算应为 21：实际 ${action.hitValue}`)
    must(
      action.isHit === 1,
      `命中值 21 ≥ 任一 1d20 → 必中：实际 hitRoll=${action.hitRoll} / hitValue=${action.hitValue} / isHit=${action.isHit}`
    )
    must(
      action.damageValue === 10,
      `空手伤害按 §44.3 公式手算应为 10（武器修正 0 + 力量 11 − 目标体质 1）：实际 ${action.damageValue}`
    )
    must(
      action.healthBefore === 1 && action.healthAfter <= 0 && action.healthAfter === 1 - action.damageValue,
      `目标生命应被打到 ≤ 0（1 − 伤害 10）：实际 ${JSON.stringify({
        healthBefore: action.healthBefore,
        healthAfter: action.healthAfter
      })}`
    )
    // 目标在本战役进入 UNFIGHTABLE（§44.3 第 5 步，与技能伤害同口径）
    const npcCcAfter = await b32CampaignCharacter(b37Bare.campaignId, b37Bare.ccNpc)
    must(
      npcCcAfter?.combatStatus === 'UNFIGHTABLE',
      `目标被打到生命 ≤ 0 后，本战役该角色应是 UNFIGHTABLE（§44.3 第 5 步）：实际 ${JSON.stringify(npcCcAfter)}`
    )
    // NPC 方唯一在战者全灭 → 自动判定：战斗 FINISHED、result = PLAYER_WIN（§44.3 第 6 步 / §38.6）
    const battleDetail = await b31Ok(page, `/api/battles/${b37Bare.battleId}`, 'GET', undefined, '读战斗详情')
    must(
      battleDetail.status === 'FINISHED' && battleDetail.result === 'PLAYER_WIN',
      `自动判定应把战斗置 FINISHED / result=PLAYER_WIN（§44.3 第 6 步：触发条件扩到 WEAPON_DAMAGE）：实际 ${JSON.stringify(
        { status: battleDetail.status, result: battleDetail.result }
      )}`
    )
    // 页面：自动判定后战斗不再是 ONGOING → 聚合的 `battle` 变 null（§54.5 只取 ONGOING）。
    // （§57.7 第 4 点）：回合条改读**战役层** `board.roundNo`——无进行中战斗时照样显示
    // 「第 N 回合」（先手未结算时写明原因）；旧的「探索模式」文案已随契约 §57 作废。
    await playerPage.reload({ waitUntil: 'domcontentloaded' })
    await playerPage.locator('[data-testid="campaign-workbench"]').waitFor({ state: 'visible', timeout: 20000 })
    const roundText = await b35WaitText(
      playerPage,
      playerPage.locator('[data-testid="board-round-text"]'),
      (t) => /第 \d+ 回合/.test(t),
      '自动判定后战役桌面的回合条（战役层回合号）'
    )
    must(
      /第 \d+ 回合/.test(roundText) && /轮到|未结算|行动顺序未排|已全部行动/.test(roundText),
      `无进行中战斗时回合条也应显示战役层「第 N 回合 · 轮到谁 / 行动顺序未排」（§57.7 第 4 点）：实际「${roundText}」`
    )

    await playerPage.screenshot({ path: path.join(OUT, '70-weapon-damage-barehand-autofinish.png') })
    const freshErrors = pageErrors.slice(before)
    must(freshErrors.length === 0, `空手武器伤害 / 自动判定这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
    must(
      !b37Bare.playerSession || b37Bare.playerSession.errors.length === 0,
      `玩家在战役桌面上发 WEAPON_DAMAGE 这条链路不该有未捕获异常：${(b37Bare.playerSession?.errors ?? []).join(' | ')}`
    )
    if (b37Bare.playerSession) {
      await b37Bare.playerSession.context.close()
      b37Bare.playerSession = null
    }
  }
)

// =====================================================================================
// 契约 §45.3 / §45.4 / §45.6：第 71 / 72 条
//
// 71（手动补发 → 连升 + 上限重算）：管理员建种族（力量 1 / 体质 1 / 精神 0 / 敏捷 1 / 魅力 0）+
//   建一个**无曲线临时职业** `SMOKE_PROF_NOCURVE_<RUN>` → 店家建 NPC（等级 1、该职业、力量 1 /
//   体质 5 / 精神 1 / 敏捷 6 / 魅力 0，自由点正好 10）→ 在**战役角色卡页**手动补 **300** 经验 →
//   断言角色轨连升 2 级、上限重算（当前值不变）、`attrCap = 30`；职业轨无启用曲线行 →
//   **不升级但经验照加**；详情页 / 回执文案都断言。
//
//   ⚠️ 为什么不用演示职业：（契约 §50.5）给演示职业（战士 / 法师 / 盗贼）各配了 6 级曲线，
//   「演示职业无曲线」不再成立。§45.5 边界③（无曲线不升级）仍然要验，只能换一个**没有曲线行的自建职业**。
//
// 72（战斗结算触发升级 + 前端回执 + 负控）：NPC 先垫 90 经验（等级 1）→ 固定种子建战斗 → 结束战斗选
//   「NPC 方胜」→ 结算 +15（等级差 0）→ exp 105 → **等级 1 → 2（+1 级）**；回执逐项断言 `levelsGained` / 文案。
//   负控：**无职业**的玩家卡补 100 经验 → 只升角色轨、职业字段仍为 `null`（回执无职业行）→
//   玩家「我的角色卡」详情显示等级 / 经验进度 / 属性「值 / 上限」；补 0 / 负数 → `400` / `40000`。
//
// 造数纪律：前置走既有端点（管理员 / 建卡 / 建战斗），**被判的界面行为走真浏览器点击**
// （经验补发弹窗、结束战斗选结果、NPC 详情与「我的角色卡」详情）。
// =====================================================================================

const B38_RACE_NAME = `批次38冒烟种族-${RUN}`
const B38_NPC_NAME = `批次38冒烟升级NPC-${RUN}`
const B38_SCENARIO_NAME = `批次38冒烟剧本-${RUN}`
const B38_CHAPTER_NAME = `批次38冒烟章节-${RUN}`
const B38_CAMPAIGN_NAME = `批次38冒烟战役-${RUN}`
const B38_MAP_NAME = `批次38冒烟地图-${RUN}`
const B38_NPC2_NAME = `批次38冒烟结算NPC-${RUN}`
const B38_PLAYER_CARD = `批次38冒烟玩家卡-${RUN}`
const B38_72_SCENARIO_NAME = `批次38冒烟剧本B-${RUN}`
const B38_72_CHAPTER_NAME = `批次38冒烟章节B-${RUN}`
const B38_72_CAMPAIGN_NAME = `批次38冒烟战役B-${RUN}`
const B38_72_MAP_NAME = `批次38冒烟地图B-${RUN}`
/**
 * 第 71 条用的**无曲线临时职业名**（按 `SMOKE_*_<RUN>` 惯例；临时数据不清理，与 `SMOKE_ITEM_TYPE_<RUN>` 同一处理）。
 *
 * 演示职业自此后起有 6 级曲线（契约 §50.5），不能再用来验「无曲线 → 职业轨不升级」（§45.5 边界③）。
 */
const B38_NOCURVE_PROFESSION_NAME = `SMOKE_PROF_NOCURVE_${RUN}`
/** 固定种子（§16.3）：本条只用来满足「固定种子建战斗」，胜负是手动选的，不依赖骰值。 */
const B38_SEED = 380038
/**
 * 两条判据共用的「已知数值」：种族值（力量 1 / 体质 1 / 精神 0 / 敏捷 1 / 魅力 0）
 * + 自由 10 点分配（力量 1 / 体质 5 / 精神 1 / 敏捷 6 / 魅力 0）→ Σ(属性 − 种族值) = 10，合法。
 *
 * 由这些已知值推导的手算预期：
 * - 建卡（等级 1）：生命上限 = 体质 5、精神上限 = 精神 1、体力上限 = 1×2 + 敏捷 6 = **8**（当前值同为 8）；
 * - 补 300 经验 → 升到等级 **3**（累计门槛 100 + 200 = 300），`expToNextLevel = 100×3 = 300`、`attrCap = 3×10 = 30`；
 * - 升到 3 级后体力上限 = 3×2 + 6 = **12**，当前体力**不变仍 8**（§45.2 升级副作用）。
 */
const B38_RACE_ATTRS = { strength: 1, constitution: 1, spirit: 0, agility: 1, charm: 0 }
const B38_NPC_NUMBERS = { strength: 1, constitution: 5, spirit: 1, agility: 6, charm: 0 }

/** 第 71 / 72 条共享的本轮对象。 */
const b38 = {
  raceId: '',
  professionId: '',
  // 71
  campaignId: '',
  mapId: '',
  npcId: '',
  ccNpc: '',
  // 72
  campaign2Id: '',
  map2Id: '',
  battleId: '',
  npc2Id: '',
  ccNpc2: '',
  playerCardId: '',
  ccPlayer: '',
  playerUserId: ''
}

/**
 * 批次 38 / 44：第 71 条前置——管理员建一个**没有任何曲线行**的临时职业，返回 `professionId`。
 *
 * 为什么不用演示职业：（契约 §50.5）给演示职业（战士 / 法师 / 盗贼）各配了 6 级曲线
 * （`required_exp = 100 × 等级`），`GET /api/professions` 读到的演示职业已不再是「无曲线」；
 * 而 §45.5 边界③ 要验的正是「曲线表无启用行 → 职业轨不升级」。
 *
 * 新建职业默认启用、曲线表为空（§50.5 末行：管理员自建职业的曲线保持空，不录就不升级）——
 * 正好是本条要的前置。失败信息带实测状态码 / 响应体，便于区分「权限 / 字段 / 环境」三类原因。
 */
async function b38CreateNoCurveProfession(pageRef, professionName) {
  const resp = await apiProbe(pageRef, '/api/professions', 'POST', { professionName })
  must(
    (resp.status === 200 || resp.status === 201) && resp.body?.code === 0 && !!resp.body?.data?.professionId,
    `建无曲线临时职业「${professionName}」失败：${resp.status}/${JSON.stringify(resp.body)}`
  )
  return resp.body.data.professionId
}

/** ：建一张带种族 / 职业 / 等级 / 数值的 NPC 并启用，返回 `characterId`。 */
async function b38CreateNpc(name, body) {
  // （契约 §63.4）：`raceId` / `gender` 已必填；调用方给的 `body` 在后，可覆盖默认值
  const created = await b31Ok(
    page,
    '/api/npc-characters',
    'POST',
    { characterName: name, ...(await cardRequiredFields(page)), ...body },
    `建 NPC「${name}」`
  )
  await b31Ok(page, `/api/npc-characters/${created.characterId}/enable`, 'POST', undefined, `启用 NPC「${name}」`)
  return created.characterId
}

/** ：API 层手动补发经验（返回 `ExpAdjustView`；用于垫前置经验，判据本身走界面）。 */
async function b38AdjustExp(campaignId, campaignCharacterId, amount, reason) {
  return b31Ok(
    page,
    `/api/campaigns/${campaignId}/characters/${campaignCharacterId}/exp`,
    'POST',
    { amount, ...(reason ? { reason } : {}) },
    `补发经验 ${amount}`
  )
}

/** ：打开本战役角色卡页，并按角色名点开该行的「经验补发」弹窗。 */
async function b38OpenExpDialog(campaignId, rowName) {
  await page.goto(`${BASE}/campaigns/${campaignId}/characters`, { waitUntil: 'domcontentloaded' })
  const row = page.locator('.el-table__row').filter({ hasText: rowName }).first()
  await row.waitFor({ state: 'visible', timeout: 15000 })
  await row.locator('[data-testid="cc-exp-adjust"]').click()
  const dialog = page.locator('.el-dialog').filter({ hasText: '经验补发' }).first()
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  return dialog
}

/**
 * （§45.6 / §45.4）：经验补发输入框必须是**正整数**语义（`:min="1"`）。
 * Element Plus 的 `el-input-number` 把 `min` 写在内部 input 的 `aria-valuemin` 上（不是 `min` 属性），
 * 所以断言读 `aria-valuemin`；等它挂载完再读。
 */
async function b38AssertExpAmountPositiveOnly(dialog) {
  const input = dialog.locator('[data-testid="cc-exp-amount"] input')
  await input.waitFor({ state: 'visible', timeout: 15000 })
  let minAttr = ''
  const deadline = Date.now() + 15000
  while (Date.now() < deadline) {
    minAttr = (await input.getAttribute('aria-valuemin')) ?? ''
    if (minAttr === '1') {
      return
    }
    await page.waitForTimeout(100)
  }
  throw new Error(`经验补发输入框的 aria-valuemin 应为「1」（批次 38 · §45.6：只加不减）：实际 ${JSON.stringify(minAttr)}`)
}

/** ：在已打开的经验补发弹窗里填数量并提交，返回接口响应的 `data`（`ExpAdjustView`）。 */
async function b38SubmitExpDialog(dialog, amount, reason) {
  const input = dialog.locator('[data-testid="cc-exp-amount"] input')
  await typeInto(input, String(amount))
  if (reason) {
    await dialog.locator('[data-testid="cc-exp-reason"]').fill(reason)
  }
  const respPromise = page.waitForResponse(
    (r) => r.request().method() === 'POST' && /\/characters\/[^/]+\/exp$/.test(new URL(r.url()).pathname)
  )
  await dialog.locator('[data-testid="cc-exp-submit"]').click()
  const resp = await respPromise
  await dialog.waitFor({ state: 'hidden', timeout: 15000 })
  const body = await resp.json()
  must(
    resp.status() === 200 && body?.code === 0,
    `经验补发接口应成功：${resp.status()}/${JSON.stringify(body)}`
  )
  return body.data
}

// ---------- 第 71 条（§45.2 / §45.3 / §45.4 / §45.5 边界③ / §45.6 手动补发 → 连升 + 上限重算） ----------
await check(
  '批次38：手动补发 300 经验 → 角色轨连升（level 3 / exp 300 / levelsGained 2 / attrCap 30）+ 上限重算（体力上限 3×2+敏捷=12、当前体力不变 8）+ 职业轨（无曲线临时职业）不升级但 professionExp=300 + NPC 详情与回执文案（§45.2 / §45.3 / §45.4 / §45.5 边界③ / §45.6 / D65 / D66）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 管理员：种族（已知族值）+ 无曲线临时职业 ----------
    const adminSession = await b35NewSession('管理员')
    try {
      await loginOn(adminSession.page, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      b38.raceId = await b32CreateRace(adminSession.page, B38_RACE_NAME, B38_RACE_ATTRS)
      b38.professionId = await b38CreateNoCurveProfession(adminSession.page, B38_NOCURVE_PROFESSION_NAME)
    } finally {
      await adminSession.context.close()
    }
    must(
      adminSession.errors.length === 0,
      `管理员建种族 / 建无曲线临时职业链路不该有未捕获异常：${adminSession.errors.join(' | ')}`
    )
    must(!!b38.raceId && !!b38.professionId, '第 71 条前置（种族 / 无曲线临时职业）应已就绪')

    // ---------- ② 本轮剧本 / 章节 / 战役 / 地图 ----------
    const fresh = await b26CreateScenarioCampaignMap({
      scenarioName: B38_SCENARIO_NAME,
      chapterName: B38_CHAPTER_NAME,
      campaignName: B38_CAMPAIGN_NAME,
      mapName: B38_MAP_NAME,
      rowCount: 3,
      colCount: 4
    })
    must(!!fresh.campaignId && !!fresh.mapId, `第 71 条战役 / 地图应已建好：${JSON.stringify(fresh)}`)
    b38.campaignId = fresh.campaignId
    b38.mapId = fresh.mapId

    // ---------- ③ 建 NPC（等级 1 + 无曲线临时职业 + 已知数值）并放卡 ----------
    b38.npcId = await b38CreateNpc(B38_NPC_NAME, {
      raceId: b38.raceId,
      professionId: b38.professionId,
      level: 1,
      ...B38_NPC_NUMBERS
    })
    const cardBefore = await b32Npc(b38.npcId)
    must(
      cardBefore.level === 1 &&
        cardBefore.exp === null &&
        cardBefore.maxHealthPoint === 5 &&
        cardBefore.healthPoint === 5 &&
        cardBefore.maxSpiritPoint === 1 &&
        cardBefore.maxStaminaPoint === 8 &&
        cardBefore.staminaPoint === 8 &&
        cardBefore.attrCap === 10 &&
        cardBefore.expToNextLevel === 100,
      `NPC 初始值应为 等级 1 / 生命上限 5 / 精神上限 1 / 体力 8（当前 8）/ attrCap 10 / 到下一级还需 100：实际 ${JSON.stringify({
        level: cardBefore.level,
        exp: cardBefore.exp,
        maxHealthPoint: cardBefore.maxHealthPoint,
        healthPoint: cardBefore.healthPoint,
        maxSpiritPoint: cardBefore.maxSpiritPoint,
        maxStaminaPoint: cardBefore.maxStaminaPoint,
        staminaPoint: cardBefore.staminaPoint,
        attrCap: cardBefore.attrCap,
        expToNextLevel: cardBefore.expToNextLevel
      })}`
    )
    must(
      cardBefore.professionId === b38.professionId &&
        cardBefore.professionLevel === null &&
        cardBefore.professionExp === null &&
        cardBefore.professionExpToNextLevel === null,
      `无曲线临时职业（本次新建、未录任何曲线行）：职业等级 / 职业经验 / 职业下一级所需初始都应是 null：实际 ${JSON.stringify({
        professionId: cardBefore.professionId,
        professionLevel: cardBefore.professionLevel,
        professionExp: cardBefore.professionExp,
        professionExpToNextLevel: cardBefore.professionExpToNextLevel
      })}`
    )
    b38.ccNpc = await b31PlaceCard(page, b38.campaignId, b38.npcId, '升级 NPC')

    // ---------- ④ 战役角色卡页：经验补发 300（正整数输入 + 回执升级文案） ----------
    const expDialog = await b38OpenExpDialog(b38.campaignId, B38_NPC_NAME)
    await b38AssertExpAmountPositiveOnly(expDialog)
    const adjusted = await b38SubmitExpDialog(expDialog, 300, '批次38冒烟补300')
    must(
      adjusted.expAwarded === 300 && adjusted.expNow === 300,
      `补发 300 后经验回执应是 +300 / 现在 300（§45.6：expNow = expBefore + amount）：实际 ${JSON.stringify({
        expAwarded: adjusted.expAwarded,
        expNow: adjusted.expNow
      })}`
    )
    must(
      adjusted.levelAfter === 3 && adjusted.levelsGained === 2,
      `300 经验应连升 2 级到等级 3（门槛 100 + 200 = 300，§45.2 连升）：实际 ${JSON.stringify({
        levelAfter: adjusted.levelAfter,
        levelsGained: adjusted.levelsGained
      })}`
    )
    must(
      (adjusted.professionLevelsGained ?? 0) === 0,
      `职业轨在曲线表无启用行时不得升级（§45.5 边界 ③）：实际 professionLevelsGained=${JSON.stringify(
        adjusted.professionLevelsGained
      )} / professionLevelAfter=${JSON.stringify(adjusted.professionLevelAfter)}`
    )
    const expHintText = await b35WaitText(
      page,
      page.locator('[data-testid="cc-exp-hint"]'),
      '等级 1 → 3（+2 级）',
      '经验补发回执（应显示升级结果）'
    )
    must(
      expHintText.includes('等级 1 → 3（+2 级）'),
      `经验补发回执应显示「等级 1 → 3（+2 级）」（§45.4）：实际「${expHintText}」`
    )
    must(expHintText.includes('已补发经验') && expHintText.includes('现在经验 300'), `回执应保留补发量与现在经验：实际「${expHintText}」`)

    // ---------- ⑤ 接口真值：连升 + 上限重算 + 当前值不变（（D95 镜像）读战役副本 /board） ----------
    const mirrorAfter = await b75BoardRow(b38.campaignId, b38.ccNpc)
    must(
      mirrorAfter.level === 3 && mirrorAfter.exp === 300,
      `补 300 后战役副本等级应 3、经验应 300（§45.2 累计门槛 / 契约 §72.4）：实际 ${JSON.stringify({ level: mirrorAfter.level, exp: mirrorAfter.exp })}`
    )
    must(
      mirrorAfter.maxStaminaPoint === 12 && mirrorAfter.staminaPoint === 8,
      `升级后体力上限应重算为 3×2 + 敏捷 6 = 12，当前体力**不变仍 8**（§45.2）：实际 ${JSON.stringify({
        maxStaminaPoint: mirrorAfter.maxStaminaPoint,
        staminaPoint: mirrorAfter.staminaPoint
      })}`
    )
    must(
      mirrorAfter.maxHealthPoint === 5 && mirrorAfter.maxSpiritPoint === 1,
      `生命 / 精神上限 = 体质 / 精神，升级不改变它们（§45.2）：实际 ${JSON.stringify({
        maxHealthPoint: mirrorAfter.maxHealthPoint,
        maxSpiritPoint: mirrorAfter.maxSpiritPoint
      })}`
    )
    // （D95 镜像）实际卡不被战役内成长改动：等级仍是建卡时的 1、经验仍为空
    const actualCardAfter = await b32Npc(b38.npcId)
    must(
      actualCardAfter.level === 1 && actualCardAfter.exp === null,
      `实际卡不得被战役内经验改动（契约 §72.9 第 4 条）：实际 ${JSON.stringify({ level: actualCardAfter.level, exp: actualCardAfter.exp })}`
    )

    // ---------- ⑥ NPC 详情页（实际卡）：战役内的升级**不**反映在实际卡详情上（契约 §72.9） ----------
    await page.goto(`${BASE}/npc-characters/${b38.npcId}`, { waitUntil: 'domcontentloaded' })
    await page.locator('[data-testid="npc-numbers"]').waitFor({ state: 'visible', timeout: 15000 })
    const shownLevel = (await page.locator('[data-testid="npc-level"]').innerText()).trim()
    must(shownLevel === '1', `NPC 详情（实际卡）等级应仍是 1，不随战役内升级变化（§72.9）：实际「${shownLevel}」`)
    // NPC 详情的经验进度 / 属性上限 / 职业进度读的都是**实际卡**：战役内的成长不改它（§72.9）
    const expProgress = (await page.locator('[data-testid="npc-exp-progress"]').innerText()).replace(/\s+/g, ' ').trim()
    must(
      !expProgress.includes('300'),
      `NPC 详情（实际卡）不应出现战役内的 300 经验（§72.9）：实际「${expProgress}」`
    )
    const attrCapText = (await page.locator('[data-testid="npc-attr-cap"]').innerText()).trim()
    must(attrCapText === '10', `NPC 详情属性上限按实际卡等级 1 显示 10（§72.9）：实际「${attrCapText}」`)
    must(
      (await page.locator('[data-testid="npc-profession-level"]').count()) === 1,
      '有职业时 NPC 详情应显示职业等级行（§45.4）'
    )

    await page.screenshot({ path: path.join(OUT, '71-levelup-manual-exp.png') })
    const freshErrors = pageErrors.slice(before)
    must(freshErrors.length === 0, `手动补发升级这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
  }
)

// ---------- 第 72 条（§45.3 / §45.4 / §45.6 战斗结算升级回执 + 无职业负控 + 0/负数拒绝） ----------
await check(
  '批次38：固定种子战斗结算触发升级回执（NPC 胜 +15：exp 90→105、等级 1→2、levelsGained 1，回执文案）→ 无职业玩家卡补 100（只升角色轨、职业字段 null、玩家页显示等级/进度/上限且无职业行）→ 补 0 / 负数 400/40000（§45.2 / §45.3 / §45.4 / §45.6）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length
    must(!!b38.raceId, '第 71 条应先建好种族（本条复用：力量 1 / 体质 1 / 精神 0 / 敏捷 1 / 魅力 0）')

    // ---------- ① 本轮剧本 / 战役 / 地图 + 无职业 NPC；先垫 90 经验（等级仍 1） ----------
    const fresh = await b26CreateScenarioCampaignMap({
      scenarioName: B38_72_SCENARIO_NAME,
      chapterName: B38_72_CHAPTER_NAME,
      campaignName: B38_72_CAMPAIGN_NAME,
      mapName: B38_72_MAP_NAME,
      rowCount: 3,
      colCount: 4
    })
    must(!!fresh.campaignId && !!fresh.mapId, `第 72 条战役 / 地图应已建好：${JSON.stringify(fresh)}`)
    b38.campaign2Id = fresh.campaignId
    b38.map2Id = fresh.mapId

    b38.npc2Id = await b38CreateNpc(B38_NPC2_NAME, { raceId: b38.raceId, level: 1, ...B38_NPC_NUMBERS })
    b38.ccNpc2 = await b31PlaceCard(page, b38.campaign2Id, b38.npc2Id, '结算 NPC')
    const preExp = await b38AdjustExp(b38.campaign2Id, b38.ccNpc2, 90, '批次38战前垫经验')
    must(
      preExp.expAwarded === 90 && preExp.expNow === 90 && preExp.levelAfter === 1 && preExp.levelsGained === 0,
      `垫 90 经验后应是 exp 90 / 等级仍 1（100 才升 2 级）：实际 ${JSON.stringify({
        expAwarded: preExp.expAwarded,
        expNow: preExp.expNow,
        levelAfter: preExp.levelAfter,
        levelsGained: preExp.levelsGained
      })}`
    )

    // ---------- ② 玩家卡（PLAYER，**无职业**；数值与 NPC 相同 → 等级 1 / 体力上限 8 / attrCap 10） ----------
    // 组闸（D40）：第 70 条已把 demo_shop 还原到 demo_player 所在组，这里可直接拉人。
    const playerSession = await b35NewSession('玩家')
    try {
      await loginOn(playerSession.page, PLAYER_USER, PLAYER_USER_PASSWORD)
      const me = await b31Ok(playerSession.page, '/api/users/me', 'GET', undefined, '读玩家账号')
      b38.playerUserId = me.userId
      const card = await b31Ok(
        playerSession.page,
        '/api/characters',
        'POST',
        // （契约 §63.4）：`gender` 已必填，与本条显式给的 `raceId` 一起凑成必填两项
        { characterName: B38_PLAYER_CARD, gender: 'M', raceId: b38.raceId, level: 1, ...B38_NPC_NUMBERS },
        `玩家建卡「${B38_PLAYER_CARD}」`
      )
      b38.playerCardId = card.characterId
      must(
        card.professionId === null &&
          card.professionLevel === null &&
          card.professionExp === null &&
          card.level === 1 &&
          card.exp === null &&
          card.attrCap === 10 &&
          card.expToNextLevel === 100 &&
          card.maxStaminaPoint === 8,
        `无职业玩家卡初始值应为 等级 1 / 职业字段 null / attrCap 10 / 到下一级还需 100 / 体力上限 8：实际 ${JSON.stringify({
          professionId: card.professionId,
          professionLevel: card.professionLevel,
          professionExp: card.professionExp,
          level: card.level,
          exp: card.exp,
          attrCap: card.attrCap,
          expToNextLevel: card.expToNextLevel,
          maxStaminaPoint: card.maxStaminaPoint
        })}`
      )
      await b31Ok(playerSession.page, `/api/characters/${b38.playerCardId}/enable`, 'POST', undefined, '玩家启用自己的卡')
      await b31Ok(
        page,
        `/api/campaigns/${b38.campaign2Id}/members`,
        'POST',
        { userId: b38.playerUserId },
        '把玩家拉进战役'
      )
      b38.ccPlayer = await b31PlaceCard(playerSession.page, b38.campaign2Id, b38.playerCardId, '玩家把自己的卡')
      must(playerSession.errors.length === 0, `玩家建卡 / 放卡链路不该有未捕获异常：${playerSession.errors.join(' | ')}`)
    } finally {
      await playerSession.context.close()
    }
    must(!!b38.ccPlayer && !!b38.ccNpc2, '第 72 条的两名参战者应已放进战役')

    // ---------- ③ 固定种子建战斗 + 加参战者 ----------
    const battle = await b31Ok(
      page,
      `/api/campaigns/${b38.campaign2Id}/battles`,
      'POST',
      { mapId: b38.map2Id, randomSeed: B38_SEED },
      '按固定 randomSeed 建战斗'
    )
    b38.battleId = battle.battleId
    must(battle.randomSeed === B38_SEED, `建战斗应回显 randomSeed=${B38_SEED}（§16.3）：实际 ${JSON.stringify(battle.randomSeed)}`)
    await b31Ok(page, `/api/battles/${b38.battleId}/participants`, 'POST', { campaignCharacterId: b38.ccNpc2 }, '加 NPC 参战')
    await b31Ok(page, `/api/battles/${b38.battleId}/participants`, 'POST', { campaignCharacterId: b38.ccPlayer }, '加玩家卡参战')

    // ---------- ④ 战斗页「结束战斗」选 NPC 方胜 → 捕获结算响应（升级字段） ----------
    await b37OpenBattlePage(b38.campaign2Id, b38.battleId)
    const finishRespPromise = page.waitForResponse(
      (r) => r.url().includes(`/api/battles/${b38.battleId}/finish`) && r.request().method() === 'POST'
    )
    await page.locator('[data-testid="board-host-finish"]').click()
    const finishBox = page.locator('.el-message-box')
    await finishBox.waitFor({ state: 'visible', timeout: 15000 })
    await finishBox.locator('[data-testid="board-host-finish-NPC_WIN"]').click()
    await finishBox.getByRole('button', { name: '确定' }).click()
    const finishResp = await finishRespPromise
    const finishBody = await finishResp.json()
    must(
      finishResp.status() === 200 && finishBody?.code === 0 && finishBody?.data?.result === 'NPC_WIN',
      `结束战斗（NPC 方胜）应成功：${finishResp.status()}/${JSON.stringify(finishBody)}`
    )
    const awards = finishBody.data.expAwards ?? []
    must(awards.length === 2, `结算应给两名在战参战者各一条经验明细（§38.7）：实际 ${JSON.stringify(awards)}`)
    const npcAward = awards.find((a) => a.campaignCharacterId === b38.ccNpc2)
    // 等级差修正：双方结算前等级都是 1 → 修正 0；NPC 胜方基数 15 → 90 + 15 = 105 → 等级 2（门槛 100）
    must(
      npcAward &&
        npcAward.expAwarded === 15 &&
        npcAward.expNow === 105 &&
        npcAward.levelAfter === 2 &&
        npcAward.levelsGained === 1,
      `NPC 结算应是 +15 / 现在 105 / 等级 1 → 2（levelsGained 1，§45.2 / §45.3 ②）：实际 ${JSON.stringify(npcAward)}`
    )
    must(
      npcAward.professionLevelAfter === null && npcAward.professionLevelsGained === null,
      `无职业 NPC 的职业轨字段应为 null（§45.3 ②）：实际 ${JSON.stringify({
        professionLevelAfter: npcAward.professionLevelAfter,
        professionLevelsGained: npcAward.professionLevelsGained
      })}`
    )
    const playerAward = awards.find((a) => a.campaignCharacterId === b38.ccPlayer)
    must(
      playerAward &&
        playerAward.expAwarded === 5 &&
        playerAward.expNow === 5 &&
        playerAward.levelAfter === 1 &&
        playerAward.levelsGained === 0 &&
        playerAward.professionLevelAfter === null &&
        playerAward.professionLevelsGained === null,
      `玩家（负方基数 5、等级差 0、5 < 100 不升级）应 +5 / 仍等级 1 / 职业字段 null：实际 ${JSON.stringify(playerAward)}`
    )
    const expHintText = await b35WaitText(
      page,
      page.locator('[data-testid="board-host-exp-hint"]'),
      '等级 1 → 2（+1 级）',
      '结束战斗回执（应显示升级结果）'
    )
    must(
      expHintText.includes('已结算经验 2 人，共 20 点'),
      `结束战斗回执应保留「已结算经验 2 人，共 20 点」（15 + 5，§38.7）：实际「${expHintText}」`
    )
    must(
      expHintText.includes('等级 1 → 2（+1 级）'),
      `结束战斗回执应显示升级文案「等级 1 → 2（+1 级）」（§45.4）：实际「${expHintText}」`
    )

    // ---------- ⑤ 无职业玩家卡补 100 经验（界面）：只升角色轨，职业字段仍为 null ----------
    const playerExpDialog = await b38OpenExpDialog(b38.campaign2Id, B38_PLAYER_CARD)
    await b38AssertExpAmountPositiveOnly(playerExpDialog)
    const playerAdjusted = await b38SubmitExpDialog(playerExpDialog, 100, '批次38冒烟无职业补100')
    must(
      playerAdjusted.expAwarded === 100 &&
        playerAdjusted.expNow === 105 &&
        playerAdjusted.levelAfter === 2 &&
        playerAdjusted.levelsGained === 1,
      `无职业玩家卡补 100 后应是 5 + 100 = 105 → 等级 2（levelsGained 1）：实际 ${JSON.stringify({
        expAwarded: playerAdjusted.expAwarded,
        expNow: playerAdjusted.expNow,
        levelAfter: playerAdjusted.levelAfter,
        levelsGained: playerAdjusted.levelsGained
      })}`
    )
    must(
      playerAdjusted.professionLevelAfter === null && playerAdjusted.professionLevelsGained === null,
      `无职业卡补经验只升角色轨，职业字段仍为 null（§45.2 / §45.4）：实际 ${JSON.stringify({
        professionLevelAfter: playerAdjusted.professionLevelAfter,
        professionLevelsGained: playerAdjusted.professionLevelsGained
      })}`
    )
    const playerExpHint = await b35WaitText(
      page,
      page.locator('[data-testid="cc-exp-hint"]'),
      '等级 1 → 2（+1 级）',
      '无职业卡补发回执'
    )
    must(
      playerExpHint.includes('等级 1 → 2（+1 级）') && !playerExpHint.includes('职业等级'),
      `无职业卡回执应只显示角色轨升级、不出现职业行（§45.4）：实际「${playerExpHint}」`
    )

    // ---------- ⑥ 负控：补 0 / 补负数 → 400 / 40000（§45.6 只加不减） ----------
    const expPath = `/api/campaigns/${b38.campaign2Id}/characters/${b38.ccPlayer}/exp`
    const zeroProbe = await apiProbe(page, expPath, 'POST', { amount: 0 })
    must(
      zeroProbe.status === 400 && zeroProbe.body?.code === 40000,
      `补 0 经验应 400/40000（§45.6：amount 必须大于 0）：${zeroProbe.status}/${JSON.stringify(zeroProbe.body)}`
    )
    const negativeProbe = await apiProbe(page, expPath, 'POST', { amount: -5 })
    must(
      negativeProbe.status === 400 && negativeProbe.body?.code === 40000,
      `补负数应 400/40000（§45.6 修订「可为负」旧口径）：${negativeProbe.status}/${JSON.stringify(negativeProbe.body)}`
    )

    // ---------- ⑦ 玩家「我的角色卡」详情：等级 / 经验进度 / 属性「值 / 上限」；无职业不显示职业行 ----------
    // ⚠️ `/my-characters` 是**玩家页**：主 `page` 是 demo_shop 店家会话，拿它打开只会被路由守卫送回店家首页，
    // 表格里永远等不到这张玩家卡。所以这里**新开一个玩家 context**（用玩家令牌登录）再进页面；
    // 列表是异步拉的，先挂 `GET /api/characters/mine` 的响应等待，避免读「先渲染空表」的快照。
    const playerPageSession = await b35NewSession('玩家-我的角色卡')
    try {
      await loginOn(playerPageSession.page, PLAYER_USER, PLAYER_USER_PASSWORD)
      const cardsLoaded = playerPageSession.page.waitForResponse(
        (r) => r.request().method() === 'GET' && new URL(r.url()).pathname === '/api/characters/mine'
      )
      await playerPageSession.page.goto(`${BASE}/my-characters`, { waitUntil: 'domcontentloaded' })
      await cardsLoaded
      const playerCardRow = playerPageSession.page.locator('.el-table__row').filter({ hasText: B38_PLAYER_CARD }).first()
      await playerCardRow.waitFor({ state: 'visible', timeout: 15000 })
      await playerCardRow.locator('button', { hasText: '详情' }).first().click()
      const drawer = playerPageSession.page.locator('.el-drawer').filter({ hasText: '角色卡详情' }).first()
      await drawer.waitFor({ state: 'visible', timeout: 15000 })
      const drawerLevel = (await drawer.locator('[data-testid="my-card-detail-level"]').innerText()).trim()
      must(drawerLevel === '2', `「我的角色卡」详情等级应显示 2：实际「${drawerLevel}」`)
      const drawerExp = (await drawer.locator('[data-testid="my-card-detail-exp"]').innerText()).trim()
      must(drawerExp === '105', `「我的角色卡」详情经验应显示 105（负数 / 0 被拒后未变化）：实际「${drawerExp}」`)
      const drawerText = (await drawer.innerText()).replace(/\s+/g, ' ')
      must(
        drawerText.includes('到下一级还需 200'),
        `「我的角色卡」详情应显示「到下一级还需 200」（2 级 = 100×2，§45.3 ① / §45.4）：实际「${drawerText}」`
      )
      const drawerAttrCap = (await drawer.locator('[data-testid="my-card-detail-attr-cap"]').innerText()).trim()
      must(drawerAttrCap === '20', `「我的角色卡」详情属性上限应显示 20（2×10，§45.3 ①）：实际「${drawerAttrCap}」`)
      const drawerStrength = (await drawer.locator('[data-testid="my-card-detail-strength"]').innerText()).trim()
      must(drawerStrength === '1', `「我的角色卡」详情力量值应显示 1：实际「${drawerStrength}」`)
      must(drawerText.includes('/ 上限 20'), `属性行应显示「值 / 上限 20」（§45.4）：实际「${drawerText}」`)
      const drawerMaxStamina = (await drawer.locator('[data-testid="my-card-detail-max-stamina"]').innerText()).trim()
      must(
        drawerMaxStamina === '10',
        `升级到 2 级后体力上限应重算为 2×2 + 敏捷 6 = 10（§45.2）：实际「${drawerMaxStamina}」`
      )
      must(
        (await drawer.locator('[data-testid="my-card-detail-profession-level"]').count()) === 0 &&
          (await drawer.locator('[data-testid="my-card-detail-profession-exp"]').count()) === 0,
        '无职业时「我的角色卡」详情**不得**显示职业等级 / 职业经验行（§45.4）'
      )
      await playerPageSession.page.screenshot({ path: path.join(OUT, '72-levelup-battle-and-player.png') })
      must(
        playerPageSession.errors.length === 0,
        `玩家「我的角色卡」详情这条链路不该有未捕获异常：${playerPageSession.errors.join(' | ')}`
      )
    } finally {
      await playerPageSession.context.close()
    }

    const freshErrors = pageErrors.slice(before)
    must(freshErrors.length === 0, `战斗结算升级回执 / 无职业负控这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
  }
)

// =====================================================================================
// 契约 §46.8；口径正本业务规则 §18：第 73 / 74 条
//
// **stub AI 中心**在脚本启动时已起（端口 `E2E_AI_CENTER_PORT`，默认 **18991**）；后端必须带
// `APP_AI_CENTER_ENABLED=true` + `APP_AI_CENTER_BASE_URL=http://127.0.0.1:18991` 启动
// （地址在 Spring 启动时绑定，所以端口必须是确定值、两边一致）。
//
// 73（正路径）：店家在 NPC 详情绑定人格 → 战役详情「AI 托管」开关打开 → 发起一次决策（stub 按协议回 SAY）
//   → 待审队列看到台词与理由 + 三段式详情 + 60 秒倒计时 → 打回一次（带反馈，attemptNo 1→2）
//   → 通过（执行、写叙事消息）→ 玩家侧叙事可见 → 玩家提异议 → 店家回滚 → 玩家侧变不可见。
// 74（负控）：托管未开启时发起决策 → 40941；存在待审决策时任何战斗行动 → 40942（顺序不跳位）；
//   第 3 次尝试再打回 → 40944（只能代打）。
//
// 造数纪律：前置（种族 / 剧本 / 战役 / 地图 / NPC / 发起决策）走既有端点；**被判的界面行为**
// （人格绑定、托管开关、待审队列 / 详情抽屉 / 打回 / 通过 / 回滚、玩家叙事面板 / 异议）走真浏览器点击。
// =====================================================================================

const B39_RACE_NAME = `批次39冒烟种族-${RUN}`
const B39_NPC_NAME = `批次39冒烟AI的NPC-${RUN}`
const B39_SCENARIO_NAME = `批次39冒烟剧本-${RUN}`
const B39_CHAPTER_NAME = `批次39冒烟章节-${RUN}`
const B39_CAMPAIGN_NAME = `批次39冒烟战役-${RUN}`
const B39_MAP_NAME = `批次39冒烟地图-${RUN}`
const B39_SCENARIO2_NAME = `批次39冒烟剧本B-${RUN}`
const B39_CHAPTER2_NAME = `批次39冒烟章节B-${RUN}`
const B39_CAMPAIGN2_NAME = `批次39冒烟战役B-${RUN}`
const B39_MAP2_NAME = `批次39冒烟地图B-${RUN}`
/** 人格 ID（外部 AI 中心维护，项目只存字符串）。 */
const B39_PERSONA = `persona-b39-${RUN}`
/** 种族值（力量 1 / 体质 1 / 精神 0 / 敏捷 1 / 魅力 0）。 */
const B39_RACE_ATTRS = { strength: 1, constitution: 1, spirit: 0, agility: 1, charm: 0 }
/** 自由 10 点分配（力量 1 / 体质 5 / 精神 1 / 敏捷 6 / 魅力 0；Σ(属性 − 种族值) = 10，合法）。 */
const B39_NPC_NUMBERS = { strength: 1, constitution: 5, spirit: 1, agility: 6, charm: 0 }
const B39_REJECT_FEEDBACK = `批次39冒烟打回原因-${RUN}`
const B39_ROLLBACK_REASON = `批次39冒烟回滚原因-${RUN}`
const B39_OBJECTION_REASON = `批次39冒烟异议原因-${RUN}`

/** 第 73 / 74 条共享的本轮对象。 */
const b39 = {
  raceId: '',
  campaignId: '',
  mapId: '',
  npcId: '',
  /** NPC 在本战役的那一行（战斗端点收 `campaignCharacterId`）。 */
  ccNpc: '',
  /** 当前正在处置的决策（打回后换成新一次尝试）。 */
  decisionId: '',
  requestId: '',
  dialogueText: '',
  battleId: ''
}

/** 等本战役的决策列表响应（GET `/ai/decisions`，不含 `/{decisionId}`）。 */
async function b39WaitDecisionList(campaignId) {
  return page.waitForResponse(
    (r) =>
      r.request().method() === 'GET' &&
      new URL(r.url()).pathname === `/api/campaigns/${campaignId}/ai/decisions`,
    { timeout: 20000 }
  )
}

/** 待审队列表格里按文本定位一行（台词 / 「第 N 次」都能匹配）。 */
function b39ReviewRow(matchText) {
  return page
    .locator('[data-testid="ai-review-table"] .el-table__row')
    .filter({ hasText: matchText })
    .first()
}

/** 在待审队列里点开某行详情，返回抽屉 locator。 */
async function b39OpenReviewDrawer(matchText) {
  const row = b39ReviewRow(matchText)
  await row.waitFor({ state: 'visible', timeout: 20000 })
  await row.locator('[data-testid="ai-review-open"]').click()
  const drawer = page.locator('[data-testid="ai-review-drawer"]')
  await drawer.waitFor({ state: 'visible', timeout: 20000 })
  return drawer
}

/**
 * 第 73 条要一名**本战役在团玩家**来看叙事 / 提异议。
 *
 * 按 Lead 口径：**不依赖演示玩家现有的组关系**（整轮前面的判据会挪组），而是用店家当前分组的
 * `groupId`（`/api/users/me`；没有就取匿名组列表里的「演示店家组」）**匿名注册一个专用玩家**，
 * 再由店主拉进战役。这样与 `demo_player` 的组状态完全解耦、可重复跑。
 */
async function b39EnsurePlayerMember(campaignId) {
  const shopMe = await b31Ok(page, '/api/users/me', 'GET', undefined, '读店家账号（取分组）')
  let groupId = shopMe.groupId ?? ''
  if (!groupId) {
    const groups = await anonymousRequest(page, '/api/shop-groups', 'GET')
    must(
      groups.status === 200 && groups.body?.code === 0,
      `读匿名组列表失败（注册专用玩家的前置）：${groups.status}/${JSON.stringify(groups.body)}`
    )
    const demoGroup = (groups.body.data ?? []).find((g) => g.groupName === '演示店家组')
    must(
      !!demoGroup?.groupId,
      `演示店家没有分组，且匿名组列表里没有启用组「演示店家组」（§29.6）：实际 ${JSON.stringify(
        (groups.body.data ?? []).map((g) => g.groupName)
      )}`
    )
    groupId = demoGroup.groupId
  }
  const loginName = `b39player${RUN}`
  const password = 'Demo12345'
  const reg = await anonymousRequest(page, '/api/auth/register', 'POST', {
    loginName,
    password,
    groupId,
    nickname: `批次39冒烟玩家-${RUN}`
  })
  must(
    reg.status === 200 && reg.body?.code === 0 && !!reg.body?.data?.userId,
    `匿名注册本组专用玩家「${loginName}」失败（§29.3）：${reg.status}/${JSON.stringify(reg.body)}`
  )
  const playerSession = await b35NewSession('玩家-叙事专用')
  try {
    await loginOn(playerSession.page, loginName, password)
    await b31Ok(
      page,
      `/api/campaigns/${campaignId}/members`,
      'POST',
      { userId: reg.body.data.userId },
      '把专用玩家拉进战役'
    )
  } catch (e) {
    await playerSession.context.close()
    throw e
  }
  return { session: playerSession, userId: reg.body.data.userId, loginName }
}

/** 打开玩家侧「我的战役」并点开指定战役的详情抽屉（叙事消息面板在抽屉底部）。 */
async function b39OpenPlayerNarrativeDrawer(playerPage, campaignName) {
  const joinedLoaded = playerPage.waitForResponse(
    (r) => r.request().method() === 'GET' && new URL(r.url()).pathname === '/api/campaigns/joined',
    { timeout: 20000 }
  )
  await playerPage.goto(`${BASE}/my-campaigns`, { waitUntil: 'domcontentloaded' })
  await joinedLoaded
  const row = playerPage.locator('.el-table__row').filter({ hasText: campaignName }).first()
  await row.waitFor({ state: 'visible', timeout: 20000 })
  await row.getByRole('button', { name: '详情' }).first().click()
  const drawer = playerPage.locator('.el-drawer').filter({ hasText: '叙事消息' }).first()
  await drawer.waitFor({ state: 'visible', timeout: 20000 })
  return drawer
}

// ---------- 第 73 条（§46.8 正路径：托管 → 绑定人格 → 待审 → 打回 → 通过 → 玩家可见 → 异议 → 回滚 → 不可见） ----------
await check(
  '批次39：绑定人格 + 开启托管 → stub AI 中心发起决策 → 待审队列看到台词/理由/请求回执原文/60秒倒计时 → 打回一次(attemptNo 1→2) → 通过执行 → 玩家叙事可见 → 玩家提异议 → 店家逻辑回滚 → 玩家侧不可见（§46.4 / §46.8 / §18）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 管理员：建种族（NPC 数值用已知族值 + 自由 10 点） ----------
    const adminSession = await b35NewSession('管理员')
    try {
      await loginOn(adminSession.page, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      b39.raceId = await b32CreateRace(adminSession.page, B39_RACE_NAME, B39_RACE_ATTRS)
    } finally {
      await adminSession.context.close()
    }
    must(adminSession.errors.length === 0, `管理员建种族链路不该有未捕获异常：${adminSession.errors.join(' | ')}`)
    must(!!b39.raceId, '第 73 条前置：种族应已建好')

    // ---------- ② 本轮剧本 / 章节 / 战役 / 地图 + NPC（店家自己的卡）并放进战役 ----------
    const fresh = await b26CreateScenarioCampaignMap({
      scenarioName: B39_SCENARIO_NAME,
      chapterName: B39_CHAPTER_NAME,
      campaignName: B39_CAMPAIGN_NAME,
      mapName: B39_MAP_NAME,
      rowCount: 3,
      colCount: 4
    })
    must(!!fresh.campaignId && !!fresh.mapId, `第 73 条战役 / 地图应已建好：${JSON.stringify(fresh)}`)
    b39.campaignId = fresh.campaignId
    b39.mapId = fresh.mapId

    b39.npcId = await b31CreateNpc(B39_NPC_NAME, { raceId: b39.raceId, ...B39_NPC_NUMBERS })
    b39.ccNpc = await b31PlaceCard(page, b39.campaignId, b39.npcId, 'AI 托管的 NPC')

    // ---------- ③ NPC 详情页：界面绑定人格（GET/PUT persona 只有店家 / 管理员能调） ----------
    await page.goto(`${BASE}/npc-characters/${b39.npcId}`, { waitUntil: 'domcontentloaded' })
    await page.locator('[data-testid="npc-persona-card"]').waitFor({ state: 'visible', timeout: 20000 })
    // ⚠️ Element Plus `el-input` 把 `$attrs` 落到**原生 input** 上（不是根 div）：
    // 所以 `[data-testid="npc-persona-input"]` 本身就是那个 input，不能再套一层 ` input`。
    await page.locator('[data-testid="npc-persona-input"]').fill(B39_PERSONA)
    const personaRespPromise = page.waitForResponse(
      (r) => r.request().method() === 'PUT' && new URL(r.url()).pathname === `/api/characters/${b39.npcId}/persona`
    )
    await page.locator('[data-testid="npc-persona-save"]').click()
    const personaResp = await personaRespPromise
    const personaBody = await personaResp.json()
    must(
      personaResp.status() === 200 && personaBody?.code === 0 && personaBody?.data?.personaId === B39_PERSONA,
      `绑定人格接口应成功且回显 personaId（§46.4 第 13 行）：${personaResp.status()}/${JSON.stringify(personaBody)}`
    )
    const personaHint = await b35WaitText(
      page,
      page.locator('[data-testid="npc-persona-hint"]'),
      B39_PERSONA,
      '人格绑定成功回执'
    )
    must(personaHint.includes(B39_PERSONA), `人格绑定回执应含人格 ID：实际「${personaHint}」`)
    const personaApi = await b31Ok(page, `/api/characters/${b39.npcId}/persona`, 'GET', undefined, '读回人格绑定')
    must(
      personaApi.personaId === B39_PERSONA,
      `GET persona 应返回绑定值 ${B39_PERSONA}：实际 ${JSON.stringify(personaApi)}`
    )

    // ---------- ④ 战役详情「AI 托管」配置弹窗：开关打开 + 6 个内容类别都渲染出来，保存即整体替换 ----------
    // （§54.10）：「AI 托管」与「待审队列」入口在**管理页**
    await page.goto(`${BASE}/campaigns/${b39.campaignId}/manage`, { waitUntil: 'domcontentloaded' })
    await page.locator('[data-testid="campaign-ai-config"]').waitFor({ state: 'visible', timeout: 20000 })
    await page.locator('[data-testid="campaign-ai-config"]').click()
    const configDialog = page.locator('[data-testid="ai-config-dialog"]')
    await configDialog.waitFor({ state: 'visible', timeout: 20000 })
    // 字典是异步拉的（页面刚 goto 过）：等 6 个内容类别复选项都渲染出来再断言。
    // 只数 `label.el-checkbox`：`el-switch` 内部也有一个 `input[type=checkbox]`（role=switch），不能用它计数。
    let checkboxCount = 0
    for (let i = 0; i < 50; i += 1) {
      checkboxCount = await configDialog.locator('label.el-checkbox').count()
      if (checkboxCount === 6) {
        break
      }
      await page.waitForTimeout(200)
    }
    must(
      checkboxCount === 6,
      `AI 托管弹窗应渲染 6 个内容类别复选项（字典 AI_ACTION_TYPE，§46.8）：实际 ${checkboxCount}`
    )
    const configDialogText = (await configDialog.innerText()).replace(/\s+/g, ' ')
    for (const label of ['台词', '叙述', '移动', '攻击', '使用物品', '结束行动']) {
      must(configDialogText.includes(label), `AI 托管弹窗应含内容类别「${label}」：实际「${configDialogText}」`)
    }
    const enabledSwitch = configDialog.locator('[data-testid="ai-config-enabled"]')
    if (!(await enabledSwitch.evaluate((el) => el.classList.contains('is-checked')))) {
      await enabledSwitch.click()
    }
    const saveConfigPromise = page.waitForResponse(
      (r) => r.request().method() === 'PUT' && new URL(r.url()).pathname === `/api/campaigns/${b39.campaignId}/ai/config`
    )
    await configDialog.locator('[data-testid="ai-config-save"]').click()
    const saveConfigResp = await saveConfigPromise
    const saveConfigBody = await saveConfigResp.json()
    must(
      saveConfigResp.status() === 200 && saveConfigBody?.code === 0 && saveConfigBody?.data?.aiEnabled === true,
      `保存托管配置应回 aiEnabled=true（§46.4 第 2 行）：${saveConfigResp.status()}/${JSON.stringify(saveConfigBody)}`
    )
    must(
      Array.isArray(saveConfigBody.data.rules) && saveConfigBody.data.rules.length === 0,
      `本次没勾任何审核规则 → 保存后 rules 应为空数组（整体替换，§46.4 第 2 行）：实际 ${JSON.stringify(
        saveConfigBody.data.rules
      )}`
    )
    must(
      saveConfigBody.data.aiCenterEnabled === true,
      '后端配置项 app.ai-center 应已启用（APP_AI_CENTER_ENABLED=true + BASE_URL 指向 stub）；否则 50200/40941。这是环境前置，不是页面缺陷'
    )
    const configHint = await b35WaitText(
      page,
      page.locator('[data-testid="ai-config-hint"]'),
      '已保存',
      '托管配置保存回执'
    )
    must(configHint.includes('已保存'), `托管配置保存回执应出现：实际「${configHint}」`)
    await configDialog.locator('.el-dialog__footer').getByRole('button', { name: '关闭' }).click()
    await configDialog.waitFor({ state: 'hidden', timeout: 20000 })

    // ---------- ⑤ 待审队列页：入口可点开 ----------
    const initialList = b39WaitDecisionList(b39.campaignId)
    await page.locator('[data-testid="campaign-ai-review"]').click()
    await page.waitForURL(new RegExp(`/campaigns/${b39.campaignId}/ai-review$`), { timeout: 20000 })
    await page.locator('[data-testid="ai-review-page"]').waitFor({ state: 'visible', timeout: 20000 })
    await initialList

    // ---------- ⑥ 发起一次决策（stub 回 SAY）→ 待审队列看到台词与理由 ----------
    const trigger = await apiProbe(page, `/api/campaigns/${b39.campaignId}/ai/decisions`, 'POST', {
      characterId: b39.npcId
    })
    must(
      trigger.status === 200 && trigger.body?.code === 0,
      `发起 AI 决策应成功（stub AI 中心已按协议回包）：${trigger.status}/${JSON.stringify(trigger.body)}`
    )
    const triggered = trigger.body.data
    must(
      triggered?.decision?.status === 'PENDING_REVIEW' &&
        triggered.decision.actionType === 'SAY' &&
        triggered.decision.attemptNo === 1,
      `默认全审：回执 SAY 应落 PENDING_REVIEW / attemptNo 1（§46.3 / §46.7）：实际 ${JSON.stringify(triggered?.decision)}`
    )
    b39.decisionId = triggered.decision.decisionId
    b39.requestId = triggered.decision.requestId
    b39.dialogueText = triggered.decision.dialogueText
    must(
      typeof b39.dialogueText === 'string' && b39.dialogueText.includes('批次39冒烟AI台词'),
      `stub 回执的台词应落进决策：实际 ${JSON.stringify(b39.dialogueText)}`
    )
    // stub 侧真值：后端按协议发了 requestId / attemptNo，stub 又原样回显（后端校验不一致会 50202，就发不出决策）
    const stubCall = aiStub.requests.filter((r) => r.requestId === b39.requestId).at(-1)
    must(
      stubCall && stubCall.attemptNo === 1,
      `stub AI 中心应收到 requestId=${b39.requestId} / attemptNo=1：实际 ${JSON.stringify(
        aiStub.requests.map((r) => ({ requestId: r.requestId, attemptNo: r.attemptNo }))
      )}`
    )
    must(
      stubCall.secret !== '' && stubCall.protocol === '1.0',
      `stub 应收到 X-AI-Center-Secret 请求头与 X-AI-Center-Protocol=1.0（协议 §2）：实际 ${JSON.stringify({
        secret: stubCall.secret ? 'present' : 'MISSING',
        protocol: stubCall.protocol
      })}`
    )

    const listAfterTrigger = b39WaitDecisionList(b39.campaignId)
    await page.locator('[data-testid="ai-review-refresh"]').click()
    await listAfterTrigger
    const pendingRow = b39ReviewRow(b39.dialogueText)
    await pendingRow.waitFor({ state: 'visible', timeout: 20000 })
    must(
      ((await pendingRow.innerText()) ?? '').includes('待审'),
      `待审队列行应显示字典中文「待审」：实际「${await pendingRow.innerText()}」`
    )

    const drawer = await b39OpenReviewDrawer(b39.dialogueText)
    const dialogueText = (await drawer.locator('[data-testid="ai-review-dialogue"]').innerText()).trim()
    must(dialogueText === b39.dialogueText, `详情抽屉「台词 / 叙述」应是 stub 回执原文：实际「${dialogueText}」`)
    const reasonText = (await drawer.locator('[data-testid="ai-review-reason"]').innerText()).trim()
    must(reasonText.length > 0 && reasonText !== '—', `详情抽屉应显示 AI 理由：实际「${reasonText}」`)
    const countdown = (await drawer.locator('[data-testid="ai-review-countdown"]').innerText()).replace(/\s+/g, ' ')
    const countdownMatch = /剩余\s*(\d+)\s*秒/.exec(countdown)
    must(countdownMatch, `详情抽屉应显示 60 秒倒计时：实际「${countdown}」`)
    const remaining = Number(countdownMatch[1])
    must(remaining > 0 && remaining <= 60, `倒计时应在 1..60 秒内（进入待审时 now + 60 秒）：实际 ${remaining}`)
    // 三段式详情：请求原文 / 回执原文都必须是可解析 JSON，且 requestId / attemptNo 与决策一致
    const requestRaw = await drawer.locator('[data-testid="ai-review-request"]').innerText()
    const requestPayload = JSON.parse(requestRaw)
    must(
      requestPayload.protocolVersion === '1.0' &&
        requestPayload.requestId === b39.requestId &&
        requestPayload.attemptNo === 1 &&
        !!requestPayload.authoritySnapshot &&
        Array.isArray(requestPayload.legalActions),
      `请求原文应是按协议组装的 JSON（protocolVersion / requestId / attemptNo / 感知快照 / 合法动作）：实际 ${requestRaw.slice(
        0,
        300
      )}`
    )
    const responseRaw = await drawer.locator('[data-testid="ai-review-response"]').innerText()
    const responsePayload = JSON.parse(responseRaw)
    must(
      responsePayload.requestId === b39.requestId &&
        responsePayload.attemptNo === 1 &&
        responsePayload.actionType === 'SAY' &&
        typeof responsePayload.dialogueText === 'string',
      `回执原文应是 stub 的 JSON（requestId / attemptNo 与请求一致）：实际 ${responseRaw.slice(0, 300)}`
    )
    must(
      (await drawer.locator('[data-testid="ai-review-legal-actions"]').innerText()).includes('台词'),
      '详情抽屉应列出本回合合法动作（字典中文）'
    )

    // ---------- ⑦ 打回一次（带反馈）→ 新一次尝试 attemptNo 2 仍是待审 ----------
    await drawer.locator('[data-testid="ai-review-reject"]').click()
    // `el-input type="textarea"` 同 `el-input`：testid 落在原生 textarea 上
    const feedbackBox = drawer.locator('[data-testid="ai-review-reject-feedback"]')
    await feedbackBox.waitFor({ state: 'visible', timeout: 20000 })
    await feedbackBox.fill(B39_REJECT_FEEDBACK)
    const rejectRespPromise = page.waitForResponse(
      (r) =>
        r.request().method() === 'POST' &&
        new URL(r.url()).pathname === `/api/campaigns/${b39.campaignId}/ai/decisions/${b39.decisionId}/reject`
    )
    await drawer.locator('[data-testid="ai-review-reject"]').click()
    const rejectResp = await rejectRespPromise
    const rejectBody = await rejectResp.json()
    must(
      rejectResp.status() === 200 && rejectBody?.code === 0,
      `打回应成功：${rejectResp.status()}/${JSON.stringify(rejectBody)}`
    )
    const retry = rejectBody.data
    must(
      retry.attemptNo === 2 && retry.requestId === b39.requestId && retry.status === 'PENDING_REVIEW',
      `打回应带反馈重试：requestId 不变、attemptNo 1→2、状态仍待审（§46.3）：实际 ${JSON.stringify({
        attemptNo: retry.attemptNo,
        requestId: retry.requestId,
        status: retry.status,
        feedback: retry.feedback
      })}`
    )
    must(
      (retry.feedback ?? '').includes(B39_REJECT_FEEDBACK),
      `重试行的 feedback 应带打回原因：实际 ${JSON.stringify(retry.feedback)}`
    )
    const retryStubCall = aiStub.requests.filter((r) => r.requestId === b39.requestId).at(-1)
    must(
      retryStubCall && retryStubCall.attemptNo === 2 && (retryStubCall.feedback ?? '').includes(B39_REJECT_FEEDBACK),
      `stub 应收到 attemptNo=2 且带 feedback 的重试请求：实际 ${JSON.stringify({
        attemptNo: retryStubCall?.attemptNo,
        feedback: retryStubCall?.feedback
      })}`
    )
    b39.decisionId = retry.decisionId
    // 重试行是 stub 按 attemptNo=2 回的新台词（台词里带尝试次数）——后续断言用它的真值
    b39.dialogueText = retry.dialogueText

    // ---------- ⑧ 通过新的第 2 次尝试 → 执行（SAY 写叙事消息） ----------
    const retryRow = b39ReviewRow('第 2 次')
    await retryRow.waitFor({ state: 'visible', timeout: 20000 })
    const retryDrawer = await b39OpenReviewDrawer('第 2 次')
    must(
      (await retryDrawer.locator('[data-testid="ai-review-feedback"]').innerText()).includes(B39_REJECT_FEEDBACK),
      '第 2 次尝试的详情应显示上一轮打回反馈（审核轨迹）'
    )
    const approveRespPromise = page.waitForResponse(
      (r) =>
        r.request().method() === 'POST' &&
        new URL(r.url()).pathname === `/api/campaigns/${b39.campaignId}/ai/decisions/${b39.decisionId}/approve`
    )
    await retryDrawer.locator('[data-testid="ai-review-approve"]').click()
    const approveResp = await approveRespPromise
    const approveBody = await approveResp.json()
    must(
      approveResp.status() === 200 && approveBody?.code === 0 && approveBody?.data?.status === 'EXECUTED',
      `通过应执行成功（SAY → 写叙事消息）：${approveResp.status()}/${JSON.stringify(approveBody)}`
    )
    must(
      !!approveBody.data.executionRef,
      `执行成功应写 execution_ref（§46.4 执行语义）：实际 ${JSON.stringify(approveBody.data.executionRef)}`
    )
    const executedText = await b35WaitText(
      page,
      retryDrawer.locator('[data-testid="ai-review-status"]'),
      '已执行',
      '详情抽屉「状态」'
    )
    must(executedText.includes('已执行'), `详情状态应显示「已执行」：实际「${executedText}」`)
    // 关掉抽屉：下面要切状态过滤 / 重新点列表行，抽屉遮罩会挡住操作
    await retryDrawer.locator('.el-drawer__close-btn').click()
    await retryDrawer.waitFor({ state: 'hidden', timeout: 20000 })

    // 叙事消息（店家视图也能读；玩家只读 VISIBLE）
    const narrativeAsShop = await b31Ok(
      page,
      `/api/campaigns/${b39.campaignId}/ai/narrative`,
      'GET',
      undefined,
      '店家读叙事消息'
    )
    const shopMessage = (narrativeAsShop ?? []).find((m) => m.decisionId === b39.decisionId)
    must(
      shopMessage && shopMessage.status === 'VISIBLE' && shopMessage.content === b39.dialogueText,
      `通过后应写一条 VISIBLE 叙事消息，内容 = 台词（§46.4 第 12 行）：实际 ${JSON.stringify(narrativeAsShop)}`
    )

    // ---------- ⑨ 玩家侧：拉人进战役 → 叙事消息可见 → 提异议 ----------
    const player = await b39EnsurePlayerMember(b39.campaignId)
    try {
      const narrativeAsPlayer = await b31Ok(
        player.session.page,
        `/api/campaigns/${b39.campaignId}/ai/narrative`,
        'GET',
        undefined,
        '玩家读叙事消息'
      )
      must(
        (narrativeAsPlayer ?? []).some((m) => m.decisionId === b39.decisionId && m.content === b39.dialogueText),
        `玩家侧只读 VISIBLE 叙事消息：应能看到刚通过的台词（§46.8 / §18.3）：实际 ${JSON.stringify(narrativeAsPlayer)}`
      )

      let playerDrawer = await b39OpenPlayerNarrativeDrawer(player.session.page, B39_CAMPAIGN_NAME)
      const narrativePanelText = (await playerDrawer.locator('[data-testid="narrative-panel"]').innerText()).trim()
      must(narrativePanelText.includes('叙事消息'), `玩家战役详情应有「叙事消息」面板：实际「${narrativePanelText}」`)
      const contentText = (await playerDrawer.locator('[data-testid="narrative-content"]').first().innerText()).trim()
      must(contentText === b39.dialogueText, `玩家叙事面板应显示已批准台词：实际「${contentText}」`)

      const objectionRespPromise = player.session.page.waitForResponse(
        (r) =>
          r.request().method() === 'POST' &&
          new URL(r.url()).pathname === `/api/campaigns/${b39.campaignId}/ai/decisions/${b39.decisionId}/objection`
      )
      await playerDrawer.locator('[data-testid="narrative-objection"]').first().click()
      const objectionBox = player.session.page.locator('.el-message-box')
      await objectionBox.waitFor({ state: 'visible', timeout: 20000 })
      await objectionBox.locator('textarea').fill(B39_OBJECTION_REASON)
      await objectionBox.getByRole('button', { name: '提交异议' }).click()
      const objectionResp = await objectionRespPromise
      const objectionBody = await objectionResp.json()
      must(
        objectionResp.status() === 200 &&
          objectionBody?.code === 0 &&
          objectionBody?.data?.objectionBy === player.userId &&
          (objectionBody.data.objectionReason ?? '').includes(B39_OBJECTION_REASON),
        `玩家提异议应成功并记在该决策上（§46.4 第 10 行 / §18.3 第 4 条）：${objectionResp.status()}/${JSON.stringify(
          objectionBody
        )}`
      )
      await b35WaitText(
        player.session.page,
        player.session.page.locator('[data-testid="narrative-objection-state"]'),
        '已提异议',
        '玩家侧「已提异议」标记'
      )
      // 重复提异议 → 40946（同一决策只允许一条）
      const duplicate = await apiProbe(
        player.session.page,
        `/api/campaigns/${b39.campaignId}/ai/decisions/${b39.decisionId}/objection`,
        'POST',
        { reason: '重复异议' }
      )
      must(
        duplicate.status === 409 && duplicate.body?.code === 40946,
        `重复提异议应 409/40946（§46.6）：${duplicate.status}/${JSON.stringify(duplicate.body)}`
      )
      await playerDrawer.locator('.el-drawer__close-btn').click()
      await player.session.page.waitForTimeout(200)

      // ---------- ⑩ 店家侧：逻辑回滚（EXECUTED → ROLLED_BACK），叙事撤回 ----------
      const execList = b39WaitDecisionList(b39.campaignId)
      await pickSelectByText(page, page.locator('[data-testid="ai-review-status-filter"]'), '已执行')
      await execList
      const executedRow = b39ReviewRow(b39.dialogueText)
      await executedRow.waitFor({ state: 'visible', timeout: 20000 })
      const executedDrawer = await b39OpenReviewDrawer(b39.dialogueText)
      must(
        (await executedDrawer.locator('[data-testid="ai-review-objection"]').innerText()).includes(
          B39_OBJECTION_REASON
        ),
        '店家详情应能看到玩家异议（审核轨迹 / 异议字段）'
      )
      const rollbackRespPromise = page.waitForResponse(
        (r) =>
          r.request().method() === 'POST' &&
          new URL(r.url()).pathname === `/api/campaigns/${b39.campaignId}/ai/decisions/${b39.decisionId}/rollback`
      )
      await executedDrawer.locator('[data-testid="ai-review-rollback"]').click()
      const rollbackBox = page.locator('.el-message-box')
      await rollbackBox.waitFor({ state: 'visible', timeout: 20000 })
      await rollbackBox.locator('textarea').fill(B39_ROLLBACK_REASON)
      await rollbackBox.getByRole('button', { name: '确认回滚' }).click()
      const rollbackResp = await rollbackRespPromise
      const rollbackBody = await rollbackResp.json()
      must(
        rollbackResp.status() === 200 &&
          rollbackBody?.code === 0 &&
          rollbackBody?.data?.status === 'ROLLED_BACK' &&
          !!rollbackBody.data.rolledBackAt,
        `逻辑回滚应成功（EXECUTED → ROLLED_BACK 并落 rolledBackAt，§18.2 第 5 条）：${rollbackResp.status()}/${JSON.stringify(
          rollbackBody
        )}`
      )
      const rolledBackTag = await b35WaitText(
        page,
        executedDrawer.locator('[data-testid="ai-review-status"]'),
        '已回滚',
        '回滚后详情状态'
      )
      must(rolledBackTag.includes('已回滚'), `回滚后详情状态应显示「已回滚」：实际「${rolledBackTag}」`)

      // ---------- ⑪ 玩家侧：叙事消息变不可见（接口 + 界面两侧） ----------
      const narrativeAfterRollback = await b31Ok(
        player.session.page,
        `/api/campaigns/${b39.campaignId}/ai/narrative`,
        'GET',
        undefined,
        '回滚后玩家读叙事消息'
      )
      must(
        !(narrativeAfterRollback ?? []).some(
          (m) => m.decisionId === b39.decisionId && (m.content ?? '').includes(b39.dialogueText)
        ),
        `回滚后玩家侧接口不应再返回这条叙事（§46.8）：实际 ${JSON.stringify(narrativeAfterRollback)}`
      )
      playerDrawer = await b39OpenPlayerNarrativeDrawer(player.session.page, B39_CAMPAIGN_NAME)
      await playerDrawer.locator('[data-testid="narrative-empty"]').waitFor({ state: 'visible', timeout: 20000 })
      const contentsAfterRollback = await playerDrawer.locator('[data-testid="narrative-content"]').allInnerTexts()
      must(
        !contentsAfterRollback.join(' | ').includes(b39.dialogueText),
        `回滚后玩家侧界面不应再出现该台词：实际 ${JSON.stringify(contentsAfterRollback)}`
      )
      await player.session.page.screenshot({ path: path.join(OUT, '73-ai-narrative-rolled-back.png') })
      must(
        player.session.errors.length === 0,
        `玩家侧叙事 / 异议链路不该有未捕获异常：${player.session.errors.join(' | ')}`
      )
    } finally {
      await player.session.context.close()
    }

    await page.screenshot({ path: path.join(OUT, '73-ai-review-and-narrative.png') })
    const freshErrors = pageErrors.slice(before)
    must(freshErrors.length === 0, `AI 托管 / 待审队列这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
  }
)

// ---------- 第 74 条（§46.8 负控：40941 / 40942 / 40944） ----------
await check(
  '批次39负控：托管未开启时发起决策 40941；存在待审决策时战斗行动 40942（顺序不跳位，前位未完成）；第 3 次尝试再打回 40944（打回次数耗尽只能代打）（§46.3 / §46.6 / §18.1）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length
    must(!!b39.campaignId && !!b39.npcId && !!b39.ccNpc, '第 73 条应先建好 AI 战役 / NPC / 放卡（本条复用）')

    // ---------- ① 托管未开启 → 40941 ----------
    const freshOff = await b26CreateScenarioCampaignMap({
      scenarioName: B39_SCENARIO2_NAME,
      chapterName: B39_CHAPTER2_NAME,
      campaignName: B39_CAMPAIGN2_NAME,
      mapName: B39_MAP2_NAME,
      rowCount: 3,
      colCount: 4
    })
    must(!!freshOff.campaignId, `第 74 条「未托管」战役应已建好：${JSON.stringify(freshOff)}`)
    const disabled = await apiProbe(page, `/api/campaigns/${freshOff.campaignId}/ai/decisions`, 'POST', {
      characterId: b39.npcId
    })
    must(
      disabled.status === 409 && disabled.body?.code === 40941,
      `托管未开启时发起决策应 409/40941（§46.6）：${disabled.status}/${JSON.stringify(disabled.body)}`
    )

    // ---------- ② 存在待审决策时，任何战斗行动 → 40942（整场暂停，顺序不跳位） ----------
    const battle = await b31Ok(
      page,
      `/api/campaigns/${b39.campaignId}/battles`,
      'POST',
      { mapId: b39.mapId },
      '建一场战斗（用于 40942 负控）'
    )
    b39.battleId = battle.battleId
    await b31Ok(
      page,
      `/api/battles/${b39.battleId}/participants`,
      'POST',
      { campaignCharacterId: b39.ccNpc },
      '加 AI NPC 参战'
    )
    const pending = await b31Ok(
      page,
      `/api/campaigns/${b39.campaignId}/ai/decisions`,
      'POST',
      { characterId: b39.npcId },
      '发起待审决策（用于 40942 负控）'
    )
    must(
      pending?.decision?.status === 'PENDING_REVIEW',
      `负控前置：应有一条 PENDING_REVIEW 决策：实际 ${JSON.stringify(pending?.decision?.status)}`
    )
    const blockedAction = await apiProbe(page, `/api/battles/${b39.battleId}/actions`, 'POST', {
      actionType: 'MOVE',
      actorCampaignCharacterId: b39.ccNpc,
      toRowNo: 0,
      toColNo: 0
    })
    must(
      blockedAction.status === 409 && blockedAction.body?.code === 40942,
      `存在待审决策时战斗行动应 409/40942（业务规则 §18.1：前位未完成，后位不能行动）：${blockedAction.status}/${JSON.stringify(
        blockedAction.body
      )}`
    )
    // 清理：通过掉这条待审，解除整场暂停（否则后续 40944 负控会先撞 40942）
    const cleared = await b31Ok(
      page,
      `/api/campaigns/${b39.campaignId}/ai/decisions/${pending.decision.decisionId}/approve`,
      'POST',
      undefined,
      '通过待审决策以解除 40942'
    )
    must(
      cleared.status === 'EXECUTED',
      `清理用决策应执行成功：实际 ${JSON.stringify(cleared.status)}`
    )
    const actionAfterClear = await apiProbe(page, `/api/battles/${b39.battleId}/actions`, 'POST', {
      actionType: 'MOVE',
      actorCampaignCharacterId: b39.ccNpc,
      toRowNo: 0,
      toColNo: 0
    })
    must(
      actionAfterClear.body?.code !== 40942,
      `待审清空后战斗行动不应再报 40942（窗口解除）：${actionAfterClear.status}/${JSON.stringify(actionAfterClear.body)}`
    )

    // ---------- ③ 打回 3 次后（第 3 次尝试）再打回 → 40944 ----------
    let current = await b31Ok(
      page,
      `/api/campaigns/${b39.campaignId}/ai/decisions`,
      'POST',
      { characterId: b39.npcId },
      '发起决策（用于 40944 负控）'
    )
    // ⚠️ trigger 的响应是 `DecisionDetailView`：顶层**没有** `requestId`，只有 `decision` /
    // `requestPayload` / `responsePayload` / `legalActions`——requestId 要取 `current.decision.requestId`。
    const retryRequestId = current.decision.requestId
    must(
      current?.decision?.attemptNo === 1 && current.decision.status === 'PENDING_REVIEW',
      `40944 前置：第一次尝试应待审：实际 ${JSON.stringify(current?.decision)}`
    )
    for (let attempt = 1; attempt <= 2; attempt += 1) {
      const rejected = await b31Ok(
        page,
        `/api/campaigns/${b39.campaignId}/ai/decisions/${current.decision.decisionId}/reject`,
        'POST',
        { feedback: `批次39冒烟第 ${attempt} 次打回-${RUN}` },
        `第 ${attempt} 次打回`
      )
      must(
        rejected.attemptNo === attempt + 1 && rejected.status === 'PENDING_REVIEW',
        `第 ${attempt} 次打回应生成第 ${attempt + 1} 次尝试（requestId 不变，§46.3）：实际 ${JSON.stringify({
          attemptNo: rejected.attemptNo,
          requestId: rejected.requestId,
          status: rejected.status
        })}`
      )
      must(rejected.requestId === retryRequestId, `打回重试的 requestId 必须不变：实际 ${rejected.requestId}`)
      current = { decision: rejected, requestId: retryRequestId }
    }
    const exhausted = await apiProbe(
      page,
      `/api/campaigns/${b39.campaignId}/ai/decisions/${current.decision.decisionId}/reject`,
      'POST',
      { feedback: '批次39冒烟最后一次打回' }
    )
    must(
      exhausted.status === 409 && exhausted.body?.code === 40944,
      `第 3 次尝试再打回应 409/40944（打回次数耗尽，只能代打，§46.3 / §46.6）：${exhausted.status}/${JSON.stringify(
        exhausted.body
      )}`
    )
    // 清理：attemptNo=3 已不允许再打回（等于「第 4 次尝试」被 40944 拒绝），只能代打；
    // 这里走 `override` 并断言 EXECUTED（§46.3 代打：状态直接 OVERRIDDEN → EXECUTED）。
    const overridden = await b31Ok(
      page,
      `/api/campaigns/${b39.campaignId}/ai/decisions/${current.decision.decisionId}/override`,
      'POST',
      {
        actionType: 'SAY',
        params: {},
        dialogueText: `批次39冒烟代打台词-${RUN}`,
        reason: '批次39冒烟：打回次数耗尽，主持人代打'
      },
      '代打第 3 次尝试（40944 后只能代打）'
    )
    must(
      overridden.status === 'EXECUTED' && overridden.actionType === 'SAY',
      `代打应直接执行成功（OVERRIDDEN → EXECUTED，§46.3）：实际 ${JSON.stringify({
        status: overridden.status,
        actionType: overridden.actionType,
        executionRef: overridden.executionRef
      })}`
    )
    must(
      (overridden.dialogueText ?? '').includes('批次39冒烟代打台词'),
      `代打应保留主持人给的台词：实际 ${JSON.stringify(overridden.dialogueText)}`
    )
    // stub 侧真值：同一条 requestId 恰好收到 attemptNo 1 / 2 / 3 三次请求
    const attemptNos = aiStub.requests
      .filter((r) => r.requestId === retryRequestId)
      .map((r) => r.attemptNo)
    must(
      attemptNos.join(',') === '1,2,3',
      `stub 应收到同一条 requestId 的 attemptNo 1/2/3（§46.3 打回重试 / AI中心协议 §7）：实际 ${JSON.stringify(
        attemptNos
      )}`
    )

    await page.screenshot({ path: path.join(OUT, '74-ai-negative-controls.png') })
    const freshErrors = pageErrors.slice(before)
    must(freshErrors.length === 0, `AI 托管负控这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
  }
)

// =====================================================================================
// 契约 §48：第 75 条
//
// 75（正路径 + 负控 + 还原）：店家登录 → 打开「个人资料」（入口在「修改密码」与「退出登录」之间）
//   → 弹窗回显当前资料 → 改昵称 / 头像 / 简介 → 保存 → **顶部身份栏昵称立即变**（不用重新登录）
//   → 刷新页面后仍生效（`GET /api/users/me` 读到新值）→ 负控：昵称填全空格 → `400/40000` 且资料不变
//   → 结束前**把三个字段还原成演示数据原值**（原值在本条开头从 `GET /api/users/me` 读出来，不硬编码）。
//
// 造数纪律：资料修改**就是本条要验的东西**，所以三个字段的输入、保存、负控都走真浏览器；
// 只有「取原值 / 还原 / 读服务端真值」走 `apiProbe`（与其它条目同一条纪律：判界面行为走浏览器，
// 断言服务端真值走接口）。负控两侧都验：界面显示后端 `40000` 的提示 + 直调同样回 `400/40000`。
// =====================================================================================

const B41_NICKNAME = `批次41冒烟昵称-${RUN}`
const B41_AVATAR_URL = `https://example.com/b41-avatar-${RUN}.png`
const B41_INTRO = `批次41冒烟个人简介-${RUN}`

await check(
  '批次41：店家在「个人资料」弹窗改昵称/头像/简介 → 顶部昵称立即变 → 刷新后仍生效 → 负控昵称全空格 400/40000 且资料不变 → 结束前还原演示原值（§48.2 / §48.3 / §48.4）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length

    /** 「个人资料」弹窗（`el-dialog` 的标题就是「个人资料」）。 */
    const dialog = () => page.locator('.el-dialog').filter({ hasText: '个人资料' }).first()
    const headerNickname = () => page.locator('[data-testid="header-nickname"]')

    // 原值**先读再还原**（§48.4 明文要求，不硬编码演示数据）：本条结束时按它恢复三个字段。
    const meBefore = await apiProbe(page, '/api/users/me', 'GET')
    must(
      meBefore.status === 200 && meBefore.body?.code === 0,
      `读本人资料（取原值）失败：${meBefore.status}/${JSON.stringify(meBefore.body)}`
    )
    const original = meBefore.body.data
    must(
      original?.loginName === USER,
      `前置不成立：当前登录账号应是演示店家 ${USER}：实际 ${JSON.stringify(original?.loginName)}`
    )
    // 昵称不可清空（§48.2）→ 它本来就必须是非空值，否则「还原昵称」这条要求无从谈起
    must(
      !!original.nickname,
      `前置不成立：演示店家的昵称应非空（§48.4 要求还原三个字段）：实际 ${JSON.stringify(original.nickname)}`
    )

    const openProfileDialog = async () => {
      await page.locator('.el-header').getByRole('button', { name: '个人资料' }).click()
      await dialog().waitFor({ state: 'visible', timeout: 15000 })
    }

    try {
      // ---------- ① 入口位置：「个人资料」在「修改密码」与「退出登录」之间 ----------
      await page.goto(`${BASE}/scenarios`, { waitUntil: 'domcontentloaded' })
      await page.waitForSelector('[data-testid="header-nickname"]', { timeout: 15000 })
      // 等 auth store 把 user 拉回来（否则弹窗回填是空的，回显断言会"红在别处"）
      await b35WaitText(page, headerNickname(), original.nickname, '顶部身份栏昵称（本条开始时 = 原值）')

      const headerButton = (name) => page.locator('.el-header').getByRole('button', { name })
      const pwdBox = await headerButton('修改密码').boundingBox()
      const profileBox = await headerButton('个人资料').boundingBox()
      const logoutBox = await headerButton('退出登录').boundingBox()
      must(
        !!pwdBox && !!profileBox && !!logoutBox,
        '顶部身份栏应有「修改密码」「个人资料」「退出登录」三个按钮（§48.3）'
      )
      must(
        pwdBox.x < profileBox.x && profileBox.x < logoutBox.x,
        `「个人资料」应位于「修改密码」与「退出登录」之间（§48.3）：实际 x=${pwdBox.x} / ${profileBox.x} / ${logoutBox.x}`
      )

      // ---------- ② 弹窗回显当前资料（来自 auth store = GET /api/users/me 的投影）----------
      await openProfileDialog()
      const nickInput = dialog().locator('[data-testid="profile-nickname"]')
      await nickInput.waitFor({ state: 'visible', timeout: 15000 })
      const shownNickname = (await nickInput.inputValue()).trim()
      must(
        shownNickname === original.nickname,
        `弹窗昵称应回显当前值「${original.nickname}」：实际「${shownNickname}」`
      )
      const shownAvatar = await dialog().locator('[data-testid="profile-avatar-url"]').inputValue()
      must(
        shownAvatar === (original.avatarUrl ?? ''),
        `弹窗头像地址应回显当前值（null 显示为空）：期望「${original.avatarUrl ?? ''}」实际「${shownAvatar}」`
      )
      const shownIntro = await dialog().locator('[data-testid="profile-intro"]').inputValue()
      must(
        shownIntro === (original.intro ?? ''),
        `弹窗简介应回显当前值（null 显示为空）：实际「${shownIntro}」`
      )

      // ---------- ③ 改三个字段 → 保存（走界面，断言接口响应）----------
      await nickInput.fill(B41_NICKNAME)
      await dialog().locator('[data-testid="profile-avatar-url"]').fill(B41_AVATAR_URL)
      await dialog().locator('[data-testid="profile-intro"]').fill(B41_INTRO)
      const saveRespPromise = page.waitForResponse(
        (r) => r.request().method() === 'PUT' && new URL(r.url()).pathname === '/api/users/me'
      )
      await dialog().locator('[data-testid="profile-save"]').click()
      const saveResp = await saveRespPromise
      const saveBody = await saveResp.json()
      must(
        saveResp.status() === 200 && saveBody?.code === 0,
        `保存资料应成功（§48.2）：${saveResp.status()}/${JSON.stringify(saveBody)}`
      )
      must(
        saveBody.data?.nickname === B41_NICKNAME &&
          saveBody.data?.avatarUrl === B41_AVATAR_URL &&
          saveBody.data?.intro === B41_INTRO,
        `PUT /api/users/me 应返回更新后的 UserProfile（三字段都是新值）：${JSON.stringify(saveBody.data)}`
      )
      must(
        Object.keys(saveBody.data ?? {}).length === 11,
        `PUT 响应形状应与 GET /api/users/me 一致（11 字段，§48.2）：实际 ${JSON.stringify(
          Object.keys(saveBody.data ?? {})
        )}`
      )
      await dialog().waitFor({ state: 'hidden', timeout: 15000 })

      // ---------- ④ 顶部身份栏昵称**立即**变（不刷新、不重新登录）----------
      const headerAfterSave = await b35WaitText(
        page,
        headerNickname(),
        B41_NICKNAME,
        '保存后顶部身份栏昵称应立即变化（§48.3）'
      )
      must(headerAfterSave === B41_NICKNAME, `顶部昵称应切到新值：实际「${headerAfterSave}」`)
      // 「不用重新登录」的另一半：改资料不动 token_version，本地令牌当然还在
      must(
        (await page.evaluate(() => localStorage.getItem('flyfish.token'))) !== null,
        '改资料不得清掉本地令牌（不失效、不重新登录，§48.2）'
      )
      await page.screenshot({ path: path.join(OUT, '75-profile-saved.png') })

      // ---------- ⑤ 刷新页面后仍生效（GET /api/users/me 读到新值）----------
      await page.reload({ waitUntil: 'domcontentloaded' })
      await page.waitForSelector('.el-menu', { timeout: 15000 })
      await b35WaitText(page, headerNickname(), B41_NICKNAME, '刷新页面后顶部昵称应仍为新值（§48.4）')
      const afterReload = await apiProbe(page, '/api/users/me', 'GET')
      must(
        afterReload.status === 200 &&
          afterReload.body?.data?.nickname === B41_NICKNAME &&
          afterReload.body?.data?.avatarUrl === B41_AVATAR_URL &&
          afterReload.body?.data?.intro === B41_INTRO,
        `刷新后 GET /api/users/me 应读到三个新值（§48.4）：${JSON.stringify(afterReload.body?.data)}`
      )

      // ---------- ⑥ 负控：昵称填全空格 → 400/40000，且资料一个字都不变 ----------
      await openProfileDialog()
      const negNick = dialog().locator('[data-testid="profile-nickname"]')
      await negNick.waitFor({ state: 'visible', timeout: 15000 })
      await negNick.fill('   ')
      const negRespPromise = page.waitForResponse(
        (r) => r.request().method() === 'PUT' && new URL(r.url()).pathname === '/api/users/me'
      )
      await dialog().locator('[data-testid="profile-save"]').click()
      const negResp = await negRespPromise
      const negBody = await negResp.json()
      must(
        negResp.status() === 400 && negBody?.code === 40000,
        `昵称全空格应被后端拒为 400/40000（§48.2）：${negResp.status()}/${JSON.stringify(negBody)}`
      )
      const negError = dialog().locator('[data-testid="profile-error"]')
      await negError.waitFor({ state: 'visible', timeout: 15000 })
      const negErrorText = ((await negError.innerText()) ?? '').trim()
      must(
        negErrorText.includes('40000'),
        `弹窗应显示后端 40000 的失败提示（hintOf 同款写法，§48.3）：实际「${negErrorText}」`
      )
      must(await dialog().isVisible(), '被拒后弹窗应保持打开（不能假装保存成功）')

      const afterNegative = await apiProbe(page, '/api/users/me', 'GET')
      must(
        afterNegative.body?.data?.nickname === B41_NICKNAME &&
          afterNegative.body?.data?.avatarUrl === B41_AVATAR_URL &&
          afterNegative.body?.data?.intro === B41_INTRO,
        `被拒的保存不得改动任何字段（§48.4）：${JSON.stringify(afterNegative.body?.data)}`
      )
      // 第二条腿：绕过界面直调，服务端同样 400/40000
      const negativeProbe = await apiProbe(page, '/api/users/me', 'PUT', { nickname: '   ' })
      must(
        negativeProbe.status === 400 && negativeProbe.body?.code === 40000,
        `直调 PUT 昵称全空格也应 400/40000：${negativeProbe.status}/${JSON.stringify(negativeProbe.body)}`
      )
      await page.screenshot({ path: path.join(OUT, '75-profile-negative.png') })
      await dialog().getByRole('button', { name: '取消' }).click()
      await dialog().waitFor({ state: 'hidden', timeout: 15000 })
    } finally {
      // ---------- ⑦ 结束前把三个字段还原成演示数据原值（原值来自本条开头的 GET /api/users/me）----------
      const restored = await apiProbe(page, '/api/users/me', 'PUT', {
        nickname: original.nickname,
        // 原值是 null 的项用空串还原（空串 = 清空 → 落 NULL，§48.2）；这里不硬编码演示数据
        avatarUrl: original.avatarUrl ?? '',
        intro: original.intro ?? ''
      })
      must(
        restored.status === 200 && restored.body?.code === 0,
        `还原演示数据原值失败（§48.4）：${restored.status}/${JSON.stringify(restored.body)}`
      )
      const back = await apiProbe(page, '/api/users/me', 'GET')
      must(
        back.body?.data?.nickname === original.nickname &&
          (back.body?.data?.avatarUrl ?? null) === (original.avatarUrl ?? null) &&
          (back.body?.data?.intro ?? null) === (original.intro ?? null),
        `三个字段必须还原成演示数据原值（§48.4）：期望 ${JSON.stringify({
          nickname: original.nickname,
          avatarUrl: original.avatarUrl ?? null,
          intro: original.intro ?? null
        })}，实际 ${JSON.stringify(back.body?.data)}`
      )
      // 顶部身份栏也回到原值：重新加载让页面按服务端真值渲染（顺带验还原对界面也生效）
      await page.reload({ waitUntil: 'domcontentloaded' })
      await page.waitForSelector('[data-testid="header-nickname"]', { timeout: 15000 })
      await b35WaitText(page, headerNickname(), original.nickname, '还原后顶部身份栏昵称')
    }

    const freshErrors = pageErrors.slice(before)
    must(freshErrors.length === 0, `个人资料这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
  }
)

// =====================================================================================
// 契约 §49 / 业务规则 §19.1：第 76 条
//
// 76（正路径 + 负控 + 清理）：管理员**经界面**建「双手武器」（手持方式下拉只对武器渲染、
//   默认「单手」、选「双手」）→ 发给店家 NPC 卡 → 装右手 200 → 再拿一件「单手武器」装左手
//   → **409/40923**（双手武器占两槽）→ 卸下双手武器（只清该行槽 / 两槽即都空）
//   → 左手装成功 200 → 结束前清理（卡上行移除 + 物品定义停用；物品定义没有删除端点）。
//
// 断言分层与其它条目同一条纪律：**界面行为（下拉的出现时机 / 默认值 / 回显）走真浏览器**；
// 「落库真值 / 两槽判定 / 40923 的业务码」走 `apiProbe`（不拿提交前的 DOM 当服务端真值）。
// =====================================================================================

const B43_TWO_HAND_NAME = `批次43双手武器-${RUN}`
const B43_ONE_HAND_NAME = `批次43单手武器-${RUN}`
const B43_BACKPACK_NAME = `批次43背包-${RUN}`
const B43_NPC_NAME = `批次43NPC-${RUN}`

/**
 * ：管理员**经界面**新建一件双手武器，走「手持方式」字段（契约 §49.2）。
 *
 * 断言四层：
 * 1. 没选类型时「手持方式」整块**不渲染**（契约「仅武器显示」，与武器伤害同一个 `v-if` 写法）；
 * 2. 选「武器」后出现，且**默认「单手」**（武器缺省归一成 `ONE_HAND`，前端不区分 null）；
 * 3. 提交后列表「手持方式」列回显「双手」；重开编辑弹窗也回显「双手」（回显走 `GET /api/items/{id}`）；
 * 4. `GET /api/items` 的 `handHoldMode` 真值 = `TWO_HAND`。
 */
async function b43CreateTwoHandedWeaponViaUi(adminPage, itemName) {
  await adminPage.goto(`${BASE}/items`, { waitUntil: 'domcontentloaded' })
  await adminPage.locator('[data-testid="item-create-button"]').waitFor({ state: 'visible', timeout: 15000 })
  await adminPage.locator('[data-testid="item-create-button"]').click()
  const dialog = adminPage.locator('.el-dialog').filter({ hasText: '新建物品' }).first()
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  await dialog.locator('[data-testid="item-name-input"]').fill(itemName)

  // 契约 §49.2「仅武器显示」：没选类型时手持方式下拉根本不该出现在表单里
  must(
    (await dialog.locator('[data-testid="item-hand-hold-mode-select"]').count()) === 0,
    '没选类型时「手持方式」下拉不应显示（只有武器可填，契约 §49.2）'
  )

  await pickSelectByText(adminPage, dialog.locator('[data-testid="item-type-select"]'), '武器')
  const modeSelect = dialog.locator('[data-testid="item-hand-hold-mode-select"]')
  await modeSelect.waitFor({ state: 'visible', timeout: 15000 })
  // 字典是异步加载的：轮询到「单手」再断言，不拿刚渲染一半的文案当证据
  let defaultMode = ''
  const modeDeadline = Date.now() + 15000
  while (Date.now() < modeDeadline) {
    defaultMode = ((await modeSelect.innerText().catch(() => '')) ?? '').trim()
    if (defaultMode.includes('单手')) break
    await adminPage.waitForTimeout(120)
  }
  must(
    defaultMode.includes('单手'),
    `「手持方式」默认应是「单手」（武器缺省归一成 ONE_HAND，§49.2）：实际「${defaultMode}」`
  )
  await pickSelectByText(adminPage, modeSelect, '双手')

  await typeInto(dialog.locator('[data-testid="item-volume-input"] input'), '0')
  await dialog.locator('[data-testid="item-submit"]').click()
  await dialog.waitFor({ state: 'hidden', timeout: 15000 })
  await waitForRowText(adminPage, itemName)

  // 列表列回显（异步回读：轮询到目标值，不拿刚渲染一半的单元格当证据）
  const row = adminPage.locator('[data-testid="item-table"] .el-table__row').filter({ hasText: itemName }).first()
  let modeCell = ''
  const cellDeadline = Date.now() + 15000
  while (Date.now() < cellDeadline) {
    modeCell = ((await row.locator('[data-testid="item-hand-hold-mode"]').innerText().catch(() => '')) ?? '').trim()
    if (modeCell === '双手') break
    await adminPage.waitForTimeout(120)
  }
  must(modeCell === '双手', `物品列表的「手持方式」列应回显「双手」（§49.2）：实际「${modeCell}」`)

  // 重开编辑回显（走 GET /api/items/{id}，不拿提交前的 DOM 当证据）
  await row.locator('[data-testid="item-edit"]').click()
  const editDialog = adminPage.locator('.el-dialog').filter({ hasText: '编辑物品' }).first()
  await editDialog.waitFor({ state: 'visible', timeout: 15000 })
  let echoed = ''
  const echoDeadline = Date.now() + 15000
  while (Date.now() < echoDeadline) {
    echoed = ((await editDialog.locator('[data-testid="item-hand-hold-mode-select"]').innerText().catch(() => '')) ?? '').trim()
    if (echoed.includes('双手')) break
    await adminPage.waitForTimeout(120)
  }
  must(echoed.includes('双手'), `重开编辑弹窗应回显「双手」（GET /api/items/{id}，§49.2）：实际「${echoed}」`)
  await editDialog.getByRole('button', { name: '取消' }).click()
  await editDialog.waitFor({ state: 'hidden', timeout: 15000 })

  const listProbe = await apiProbe(adminPage, '/api/items', 'GET')
  const def = (listProbe.body?.data ?? []).find((it) => it.itemName === itemName)
  must(
    !!def?.itemId && def.itemType === 'WEAPON' && def.handHoldMode === 'TWO_HAND',
    `双手武器落库应是 type=WEAPON / handHoldMode=TWO_HAND（§49.2）：实际 ${JSON.stringify(def)}`
  )
  return def.itemId
}

await check(
  '批次43：界面建双手武器（手持方式默认单手→选双手、列表/编辑回显）→ 发 NPC 卡装右手 200 → 单手武器装左手 409/40923 → 卸下双手武器 → 左手装成功 200 → 清理（§49.2 / §49.3 / §49.6 / Q-26）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length

    const adminSession = await b35NewSession('管理员')
    let twoHandedDefId = ''
    let oneHandedDefId = ''
    let backpackDefId = ''
    let npcId = ''
    const handRowIds = []

    try {
      // ---------- ① 管理员：界面建双手武器（手持方式走一遍表单）----------
      await loginOn(adminSession.page, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      twoHandedDefId = await b43CreateTwoHandedWeaponViaUi(adminSession.page, B43_TWO_HAND_NAME)

      // ---------- ② 单手武器 / 背包走接口造前置；顺带验非武器视图 null ----------
      // （本条要验的界面行为是「手持方式」下拉，已在 ① 走完；造前置不重复点界面）
      oneHandedDefId = await b32CreateItem(adminSession.page, {
        itemName: B43_ONE_HAND_NAME,
        itemType: 'WEAPON',
        armorPart: null,
        volume: 0,
        capacity: null,
        itemDesc: null,
        effectDesc: null,
        healAmount: 0,
        weaponDamage: 0,
        handHoldMode: 'ONE_HAND',
        stackable: 0,
        isCurrency: 0,
        effects: []
      })
      backpackDefId = await b32CreateItem(adminSession.page, {
        itemName: B43_BACKPACK_NAME,
        itemType: 'BACKPACK',
        armorPart: null,
        volume: 0,
        capacity: 50,
        itemDesc: null,
        effectDesc: null,
        healAmount: 0,
        weaponDamage: 0,
        handHoldMode: null,
        stackable: 0,
        isCurrency: 0,
        effects: []
      })
      const defsProbe = await apiProbe(adminSession.page, '/api/items', 'GET')
      const defs = defsProbe.body?.data ?? []
      const twoHandDef = defs.find((it) => it.itemId === twoHandedDefId)
      const oneHandDef = defs.find((it) => it.itemId === oneHandedDefId)
      const backpackDef = defs.find((it) => it.itemId === backpackDefId)
      must(
        twoHandDef?.handHoldMode === 'TWO_HAND',
        `双手武器定义的手持方式应是 TWO_HAND（§49.2）：${JSON.stringify(twoHandDef)}`
      )
      must(
        oneHandDef?.handHoldMode === 'ONE_HAND',
        `单手武器定义的手持方式应是 ONE_HAND（§49.2）：${JSON.stringify(oneHandDef)}`
      )
      must(
        backpackDef?.handHoldMode === null,
        `非武器（背包）视图的 handHoldMode 必须是 null（§49.2「非武器恒 NULL」）：${JSON.stringify(backpackDef)}`
      )

      // ---------- ③ 店家：建 NPC 卡 + 装备背包（散放非背包物品的既有前置）----------
      npcId = await b31CreateNpc(B43_NPC_NAME)
      const backpackRow = await b32AddItem(npcId, backpackDefId, 1)
      handRowIds.push(backpackRow.characterItemId)
      await b31Ok(
        page,
        `/api/characters/${npcId}/items/${backpackRow.characterItemId}/equip`,
        'POST',
        { equipSlot: 'BACKPACK' },
        '给 NPC 装背包（散放武器的既有前置）'
      )

      // ---------- ④ 双手武器装右手 → 200 ----------
      const twoHandRow = await b32AddItem(npcId, twoHandedDefId, 1)
      handRowIds.push(twoHandRow.characterItemId)
      const rightEquip = await apiProbe(
        page,
        `/api/characters/${npcId}/items/${twoHandRow.characterItemId}/equip`,
        'POST',
        { equipSlot: 'RIGHT_HAND' }
      )
      must(
        rightEquip.status === 200 && rightEquip.body?.code === 0 && rightEquip.body?.data?.equipSlot === 'RIGHT_HAND',
        `双手武器装右手应成功 200（§49.3 第 1 条）：${rightEquip.status}/${JSON.stringify(rightEquip.body)}`
      )

      // ---------- ⑤ 单手武器装左手 → 409/40923（两槽被双手武器占着）----------
      const oneHandRow = await b32AddItem(npcId, oneHandedDefId, 1)
      handRowIds.push(oneHandRow.characterItemId)
      const leftDenied = await apiProbe(
        page,
        `/api/characters/${npcId}/items/${oneHandRow.characterItemId}/equip`,
        'POST',
        { equipSlot: 'LEFT_HAND' }
      )
      must(
        leftDenied.status === 409 && leftDenied.body?.code === 40923,
        `双手武器已占两槽时，另一手再装武器应 409/40923（§49.3 第 1 条 / 校验 65）：${leftDenied.status}/${JSON.stringify(
          leftDenied.body
        )}`
      )

      // 被拒后卡上真值不变：双手武器还在右手、单手武器仍散放
      const rowsAfterDenied = await b32ItemsOf(npcId)
      const rowOf = (rowId) => rowsAfterDenied.find((r) => r.characterItemId === rowId) ?? {}
      must(
        rowOf(twoHandRow.characterItemId).equipSlot === 'RIGHT_HAND',
        `被拒的装备不得改动双手武器的槽位：${JSON.stringify(rowsAfterDenied)}`
      )
      must(
        rowOf(oneHandRow.characterItemId).equipSlot === null,
        `被拒的单手武器应仍是散放：${JSON.stringify(rowsAfterDenied)}`
      )
      await page.screenshot({ path: path.join(OUT, '76-hand-hold-two-handed.png') })

      // ---------- ⑥ 卸下双手武器 → 只清该行槽位（两槽即都空）----------
      const unequipped = await apiProbe(
        page,
        `/api/characters/${npcId}/items/${twoHandRow.characterItemId}/unequip`,
        'POST'
      )
      must(
        unequipped.status === 200 && unequipped.body?.code === 0 && unequipped.body?.data?.equipSlot == null,
        `卸下双手武器应成功且只清槽（§49.3 第 3 条）：${unequipped.status}/${JSON.stringify(unequipped.body)}`
      )

      // ---------- ⑦ 左手再装同一把单手武器 → 200（两槽复原）----------
      const leftEquip = await apiProbe(
        page,
        `/api/characters/${npcId}/items/${oneHandRow.characterItemId}/equip`,
        'POST',
        { equipSlot: 'LEFT_HAND' }
      )
      must(
        leftEquip.status === 200 && leftEquip.body?.code === 0 && leftEquip.body?.data?.equipSlot === 'LEFT_HAND',
        `卸下双手武器后左手应能装武器 200（§49.3 第 3 条）：${leftEquip.status}/${JSON.stringify(leftEquip.body)}`
      )
      const rowsAfterFreed = await b32ItemsOf(npcId)
      must(
        (rowsAfterFreed.find((r) => r.characterItemId === twoHandRow.characterItemId) ?? {}).equipSlot == null &&
          (rowsAfterFreed.find((r) => r.characterItemId === oneHandRow.characterItemId) ?? {}).equipSlot === 'LEFT_HAND',
        `卸下后两槽应都空 / 单手武器在左手（§49.3 第 3 条）：${JSON.stringify(rowsAfterFreed)}`
      )
      await page.screenshot({ path: path.join(OUT, '76-hand-hold-freed.png') })
    } finally {
      // ---------- ⑧ 清理：卡上行移除（NPC 卡 = 丢弃语义）+ 物品定义停用（没有删除端点）----------
      try {
        if (npcId) {
          // 顺序要紧：先删非背包行（散放 / 已装备的武器），最后删背包——
          // 「移除已装备的背包时卡上还有散放物品」会按既有规则 40016。
          for (const rowId of [...handRowIds].reverse()) {
            const removed = await apiProbe(page, `/api/characters/${npcId}/items/${rowId}/remove`, 'POST')
            must(
              removed.status === 200 && removed.body?.code === 0,
              `清理卡上物品行 ${rowId} 失败：${removed.status}/${JSON.stringify(removed.body)}`
            )
          }
        }
        for (const defId of [twoHandedDefId, oneHandedDefId, backpackDefId].filter(Boolean)) {
          const disabled = await apiProbe(adminSession.page, `/api/items/${defId}/disable`, 'POST')
          must(
            disabled.status === 200 && disabled.body?.code === 0,
            `停用物品定义 ${defId} 失败（清理用；§49.6 新列要求旧库重建，演示库按 RUN 后缀隔离）：${disabled.status}/${JSON.stringify(
              disabled.body
            )}`
          )
        }
      } finally {
        await adminSession.context.close()
      }
    }

    must(adminSession.errors.length === 0, `管理员建双手武器链路不该有未捕获异常：${adminSession.errors.join(' | ')}`)
    const freshErrors = pageErrors.slice(before)
    must(freshErrors.length === 0, `手持方式这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
  }
)

// =====================================================================================
// （契约 §50）：第 77 条
//
// 77（正路径 + 负控）：管理员 →「基础数据维护」→「职业曲线」页签 → 选演示职业「战士」→
//   断言 6 行且第 1 行 requiredExp = 100 → **界面**新建临时职业 `SMOKE_PROF_<RUN>` → 给它加 2 行
//   （等级 1 = 100 / 等级 2 = 200）→ 改第 2 行为 300 → 停用第 2 行（维护列表状态变「停用」、
//   `GET .../level-exp` 默认列表不再返回它）→ 启用回来（默认列表恢复）。
//   负控沿用既有判据：非管理员菜单里没有「基础数据维护」，直接敲 /admin/base-data 被守卫挡回。
//
// 断言分层与既有条目同一条纪律：**界面行为（下拉 / 弹窗 / 行内操作）走真浏览器**；
// 「落库真值 / 默认列表隐藏」走 `apiProbe`（不拿提交前的 DOM 当服务端真值）。
// 临时职业 / 曲线行**按惯例不清理**（契约 §50 没有删除端点，与 `SMOKE_ITEM_TYPE_<RUN>` 同一处理，§50.7）。
// =====================================================================================

const B44_DEMO_PROFESSION = '战士'
const B44_TEMP_PROFESSION_NAME = `SMOKE_PROF_${RUN}`

/** 打开「基础数据维护 → 职业曲线」页签，返回职业下拉（数据是异步拉的，等表格 / 下拉可见即可）。 */
async function b44OpenCurveTab(target) {
  await target.goto(`${BASE}/admin/base-data`, { waitUntil: 'domcontentloaded' })
  await target.locator('[data-testid="base-data-title"]').waitFor({ state: 'visible', timeout: 15000 })
  await target.locator('[data-testid="base-data-tab-curve"]').click()
  const select = target.locator('[data-testid="curve-profession-select"]')
  await select.waitFor({ state: 'visible', timeout: 15000 })
  await target.locator('[data-testid="curve-table"]').waitFor({ state: 'visible', timeout: 15000 })
  return select
}

/** 曲线表格里按「等级」列精确定位一行（整行文字会同时含经验值，不能拿行文字认等级）。 */
function b44CurveRow(target, level) {
  return target
    .locator('[data-testid="curve-table"] .el-table__row')
    .filter({ has: target.locator('[data-testid="curve-row-level"]', { hasText: new RegExp(`^${level}$`) }) })
    .first()
}

/** 等曲线表格的行数变成 `expected`（数据是异步回读的，不拿空表当结论）。 */
async function b44WaitCurveRowCount(target, expected, label) {
  const deadline = Date.now() + 15000
  let actual = -1
  while (Date.now() < deadline) {
    actual = await target.locator('[data-testid="curve-table"] .el-table__row').count()
    if (actual === expected) {
      return actual
    }
    await target.waitForTimeout(120)
  }
  throw new Error(`${label}：曲线行数应为 ${expected}，实际 ${actual}`)
}

/** 在「职业曲线」页签里经界面新增一行（等级 + 所需经验）。 */
async function b44CreateCurveRow(target, level, requiredExp) {
  await target.locator('[data-testid="curve-create-button"]').click()
  const dialog = target.locator('.el-dialog').filter({ hasText: '新增曲线行' }).first()
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  await typeInto(dialog.locator('[data-testid="curve-form-level"] input'), String(level))
  await typeInto(dialog.locator('[data-testid="curve-form-required-exp"] input'), String(requiredExp))
  await dialog.locator('[data-testid="curve-submit"]').click()
  await dialog.waitFor({ state: 'hidden', timeout: 15000 })
}

/** 在「职业曲线」页签里经界面改某一行的所需经验（等级只读，PUT 只收 requiredExp，§50.3）。 */
async function b44EditCurveRow(target, level, requiredExp) {
  await b44CurveRow(target, level).locator('[data-testid="curve-edit"]').click()
  const dialog = target.locator('.el-dialog').filter({ hasText: '编辑曲线行' }).first()
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  must(
    (await dialog.locator('[data-testid="curve-level-readonly-tip"]').count()) > 0,
    '编辑曲线行时等级应只读（PUT 只收 requiredExp，§50.3）'
  )
  must(
    await dialog.locator('[data-testid="curve-form-level"] input').isDisabled(),
    '编辑曲线行时等级输入框必须禁用（PUT 只收 requiredExp，§50.3）'
  )
  await typeInto(dialog.locator('[data-testid="curve-form-required-exp"] input'), String(requiredExp))
  await dialog.locator('[data-testid="curve-submit"]').click()
  await dialog.waitFor({ state: 'hidden', timeout: 15000 })
}

await check(
  '批次44：管理员「基础数据维护→职业曲线」战士 6 行（第 1 行 100）→ 临时职业新增 2 行 → 改第 2 行 300 → 停用后默认列表隐藏 → 再启用；重复等级 409/40947；非管理员无入口（§50.2 / §50.3 / §50.4 / §50.6 / §50.7）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 负控（沿用既有判据）：非管理员菜单没有「基础数据维护」，直接敲 URL 被守卫挡回 ----------
    const shopMenuText = await page.locator('.el-menu').innerText()
    must(
      !shopMenuText.includes('基础数据维护'),
      `店家菜单里不该有「基础数据维护」（管理员专属）：实际 ${JSON.stringify(shopMenuText)}`
    )
    await page.goto(`${BASE}/admin/base-data`, { waitUntil: 'domcontentloaded' })
    await page.waitForURL((u) => !u.pathname.startsWith('/admin'), { timeout: 15000 })
    must(
      !new URL(page.url()).pathname.startsWith('/admin'),
      `店家敲 /admin/base-data 应被路由守卫挡回（不能停在管理员页）：实际 ${page.url()}`
    )

    const adminSession = await b35NewSession('管理员')
    try {
      await loginOn(adminSession.page, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      const adminPage = adminSession.page

      // ---------- ② 管理员菜单有「基础数据维护」→ 职业曲线页签 ----------
      const menuItem = adminPage.locator('.el-menu-item').filter({ hasText: '基础数据维护' }).first()
      await menuItem.waitFor({ state: 'visible', timeout: 15000 })
      await menuItem.click()
      await adminPage.waitForURL(/\/admin\/base-data$/, { timeout: 15000 })
      const professionSelect = await b44OpenCurveTab(adminPage)

      // ---------- ③ 选演示职业「战士」：6 行、按等级升序、第 1 行所需经验 100（§50.5 种子）----------
      await pickSelectByText(adminPage, professionSelect, B44_DEMO_PROFESSION)
      // 下拉回显是异步更新的：轮询到目标文案再断言（不拿刚点完的旧 DOM 当证据）
      let selectedDemoText = ''
      const demoLabelDeadline = Date.now() + 10000
      while (Date.now() < demoLabelDeadline) {
        selectedDemoText = ((await professionSelect.innerText().catch(() => '')) ?? '').trim()
        if (selectedDemoText.includes(B44_DEMO_PROFESSION)) {
          break
        }
        await adminPage.waitForTimeout(120)
      }
      must(
        selectedDemoText.includes(B44_DEMO_PROFESSION),
        `职业下拉选中后应显示「${B44_DEMO_PROFESSION}」：实际「${selectedDemoText}」`
      )
      await b44WaitCurveRowCount(adminPage, 6, `演示职业「${B44_DEMO_PROFESSION}」的曲线行数`)
      const firstLevel = (
        (await b44CurveRow(adminPage, 1).locator('[data-testid="curve-row-level"]').innerText()) ?? ''
      ).trim()
      must(firstLevel === '1', `曲线第 1 行的等级应是 1（按 professionLevel 升序）：实际「${firstLevel}」`)
      const firstExp = (
        (await b44CurveRow(adminPage, 1).locator('[data-testid="curve-row-required-exp"]').innerText()) ?? ''
      ).trim()
      must(
        firstExp === '100',
        `演示种子要求「战士」第 1 行 requiredExp = 100（100 × 等级，§50.5）：实际「${firstExp}」`
      )

      // 接口真值（不只 UI 行数）：种子按 §50.5 落库——**恰好 6 行**、requiredExp 依次 100..600、status 全 ENABLED
      const demoProfessionsProbe = await apiProbe(adminPage, '/api/professions', 'GET')
      const demoProfession = (demoProfessionsProbe.body?.data ?? []).find(
        (p) => p.professionName === B44_DEMO_PROFESSION
      )
      must(
        !!demoProfession?.professionId,
        `演示职业「${B44_DEMO_PROFESSION}」应能从 GET /api/professions 读到：实际 ${JSON.stringify(
          demoProfessionsProbe.body
        )}`
      )
      const demoCurveProbe = await apiProbe(
        adminPage,
        `/api/professions/${demoProfession.professionId}/level-exp`,
        'GET'
      )
      const demoCurveRows = demoCurveProbe.body?.data ?? []
      must(
        demoCurveRows.length === 6,
        `演示种子应为「${B44_DEMO_PROFESSION}」落**恰好 6 行**曲线（§50.5）：实际 ${demoCurveRows.length} 行 / ${JSON.stringify(
          demoCurveRows
        )}`
      )
      must(
        demoCurveRows.every((r, i) => r.professionLevel === i + 1 && r.requiredExp === (i + 1) * 100),
        `演示曲线应是等级 1..6、requiredExp 依次 100/200/300/400/500/600（§50.5 ` +
          `required_exp = 100 × 等级）：实际 ${JSON.stringify(demoCurveRows)}`
      )
      must(
        demoCurveRows.every((r) => r.status === 'ENABLED'),
        `演示曲线种子应全部启用（§50.5 status = 启用）：实际 ${JSON.stringify(demoCurveRows.map((r) => r.status))}`
      )

      // ---------- ④ 界面新建临时职业 SMOKE_PROF_<RUN>（职业页签；按惯例不清理）----------
      await adminPage.locator('[data-testid="base-data-tab-profession"]').click()
      await adminPage.locator('[data-testid="profession-table"]').waitFor({ state: 'visible', timeout: 15000 })
      await adminPage.locator('[data-testid="profession-create-button"]').click()
      const professionDialog = adminPage.locator('.el-dialog').filter({ hasText: '新建职业' }).first()
      await professionDialog.waitFor({ state: 'visible', timeout: 15000 })
      await professionDialog.locator('[data-testid="profession-form-name"]').fill(B44_TEMP_PROFESSION_NAME)
      await professionDialog.locator('[data-testid="profession-submit"]').click()
      await professionDialog.waitFor({ state: 'hidden', timeout: 15000 })
      await waitForRowText(adminPage, B44_TEMP_PROFESSION_NAME)

      // 拿临时职业的 professionId（曲线端点要用；也用于停用后的接口探针）
      const professionsProbe = await apiProbe(adminPage, '/api/professions', 'GET')
      const tempProfession = (professionsProbe.body?.data ?? []).find(
        (p) => p.professionName === B44_TEMP_PROFESSION_NAME
      )
      must(
        !!tempProfession?.professionId,
        `新建的临时职业「${B44_TEMP_PROFESSION_NAME}」应能从 GET /api/professions 读到：实际 ${JSON.stringify(
          professionsProbe.body
        )}`
      )
      const tempProfessionId = tempProfession.professionId
      const curvePath = `/api/professions/${tempProfessionId}/level-exp`

      // ---------- ⑤ 曲线页签选临时职业：空曲线提示（§50.6 原文）----------
      await b44OpenCurveTab(adminPage)
      await pickSelectByText(adminPage, professionSelect, B44_TEMP_PROFESSION_NAME)
      const emptyTip = adminPage.locator('[data-testid="curve-empty-tip"]')
      await emptyTip.waitFor({ state: 'visible', timeout: 15000 })
      const emptyText = ((await emptyTip.innerText()) ?? '').trim()
      must(
        emptyText.includes('该职业还没有曲线，职业轨不会升级'),
        `没有曲线的职业应提示「该职业还没有曲线，职业轨不会升级」（§50.6）：实际「${emptyText}」`
      )

      // ---------- ⑥ 加 2 行：等级 1 = 100 / 等级 2 = 200（§50.7「加 2 行」）----------
      await b44CreateCurveRow(adminPage, 1, 100)
      await b44WaitCurveRowCount(adminPage, 1, '临时职业新增第 1 行后的曲线行数')
      await b44CreateCurveRow(adminPage, 2, 200)
      await b44WaitCurveRowCount(adminPage, 2, '临时职业新增第 2 行后的曲线行数')
      const row1Exp = (
        (await b44CurveRow(adminPage, 1).locator('[data-testid="curve-row-required-exp"]').innerText()) ?? ''
      ).trim()
      must(row1Exp === '100', `第 1 行所需经验应回显 100：实际「${row1Exp}」`)
      const row2Exp = (
        (await b44CurveRow(adminPage, 2).locator('[data-testid="curve-row-required-exp"]').innerText()) ?? ''
      ).trim()
      must(row2Exp === '200', `第 2 行所需经验应回显 200：实际「${row2Exp}」`)
      const createdRows = (await apiProbe(adminPage, curvePath, 'GET')).body?.data ?? []
      must(
        createdRows.find((r) => r.professionLevel === 1)?.requiredExp === 100 &&
          createdRows.find((r) => r.professionLevel === 2)?.requiredExp === 200,
        `两条曲线行落库真值应是 等级 1=100 / 等级 2=200（§50.2）：实际 ${JSON.stringify(createdRows)}`
      )

      // ---------- ⑦ 负控：同等级再建一行 → 就地提示 40947（§50.4）----------
      await adminPage.locator('[data-testid="curve-create-button"]').click()
      const dupDialog = adminPage.locator('.el-dialog').filter({ hasText: '新增曲线行' }).first()
      await dupDialog.waitFor({ state: 'visible', timeout: 15000 })
      await typeInto(dupDialog.locator('[data-testid="curve-form-level"] input'), '1')
      await typeInto(dupDialog.locator('[data-testid="curve-form-required-exp"] input'), '999')
      await dupDialog.locator('[data-testid="curve-submit"]').click()
      const dupError = dupDialog.locator('[data-testid="curve-form-error"]')
      await dupError.waitFor({ state: 'visible', timeout: 15000 }).catch(() => {})
      must(await dupError.isVisible(), '同等级重复新建必须就地提示（后端 409/40947），不能静默成功')
      const dupErrorText = ((await dupError.innerText()) ?? '').trim()
      must(dupErrorText.includes('40947'), `重复等级的提示应带错误码 40947（§50.4）：实际「${dupErrorText}」`)
      must(await dupDialog.isVisible(), '被后端拒绝时弹窗必须还在（证明是服务端拒绝，不是前端关窗假装成功）')
      await dupDialog.getByRole('button', { name: '取消' }).click()
      await dupDialog.waitFor({ state: 'hidden', timeout: 15000 })

      // ---------- ⑧ 改第 2 行为 300（PUT 只收 requiredExp）----------
      await b44EditCurveRow(adminPage, 2, 300)
      const row2Edited = await b27WaitRowCellText(
        adminPage,
        b44CurveRow(adminPage, 2).locator('[data-testid="curve-row-required-exp"]'),
        '300'
      )
      must(row2Edited === '300', `编辑后第 2 行所需经验应回显 300：实际「${row2Edited}」`)
      const afterEdit = (await apiProbe(adminPage, curvePath, 'GET')).body?.data ?? []
      must(
        afterEdit.find((r) => r.professionLevel === 2)?.requiredExp === 300,
        `PUT 后第 2 行落库真值应是 300（§50.2）：实际 ${JSON.stringify(afterEdit)}`
      )

      // ---------- ⑨ 停用第 2 行：维护列表状态变「停用」；默认列表不再返回它（§50.2）----------
      await b44CurveRow(adminPage, 2).locator('[data-testid="curve-disable"]').click()
      await adminPage.locator('.el-message-box').getByRole('button', { name: '确认停用' }).click()
      const disabledStatus = await b27WaitRowCellText(
        adminPage,
        b44CurveRow(adminPage, 2).locator('[data-testid="curve-row-status"]'),
        '停用'
      )
      must(disabledStatus === '停用', `停用后维护页该行状态应是「停用」：实际「${disabledStatus}」`)
      must(
        await b44CurveRow(adminPage, 2).isVisible(),
        '停用只是改状态：曲线行应仍在维护页列表里（默认列表消失 ≠ 管理列表消失）'
      )
      const defaultListProbe = await apiProbe(adminPage, curvePath, 'GET')
      must(
        !(defaultListProbe.body?.data ?? []).some((r) => r.professionLevel === 2),
        `停用后 GET /level-exp 默认列表不该再返回第 2 行（§50.2）：实际 ${JSON.stringify(defaultListProbe.body)}`
      )
      const disabledListProbe = await apiProbe(adminPage, `${curvePath}?status=DISABLED`, 'GET')
      const disabledRow = (disabledListProbe.body?.data ?? []).find((r) => r.professionLevel === 2)
      must(
        disabledRow?.status === 'DISABLED',
        `停用后管理员带 status=DISABLED 应能看到第 2 行且状态 DISABLED（§50.2）：实际 ${JSON.stringify(
          disabledListProbe.body
        )}`
      )
      await adminPage.screenshot({ path: path.join(OUT, '77-profession-curve.png') })

      // ---------- ⑩ 启用回来：默认列表恢复（幂等端点）----------
      await b44CurveRow(adminPage, 2).locator('[data-testid="curve-enable"]').click()
      await adminPage.locator('.el-message-box').getByRole('button', { name: '确认启用' }).click()
      const enabledStatus = await b27WaitRowCellText(
        adminPage,
        b44CurveRow(adminPage, 2).locator('[data-testid="curve-row-status"]'),
        '启用'
      )
      must(enabledStatus === '启用', `再启用后维护页该行状态应是「启用」：实际「${enabledStatus}」`)
      const reEnabledProbe = await apiProbe(adminPage, curvePath, 'GET')
      const reEnabledRow = (reEnabledProbe.body?.data ?? []).find((r) => r.professionLevel === 2)
      must(
        reEnabledRow?.status === 'ENABLED' && reEnabledRow?.requiredExp === 300,
        `再启用后默认列表应恢复第 2 行（状态 ENABLED、经验 300，§50.2 / §50.7）：实际 ${JSON.stringify(
          reEnabledProbe.body
        )}`
      )

      must(adminSession.errors.length === 0, `职业曲线这条链路不该有未捕获异常：${adminSession.errors.join(' | ')}`)
      const freshErrors = pageErrors.slice(before)
      must(freshErrors.length === 0, `店家的负控 / 曲线链路不该有未捕获异常：${freshErrors.join(' | ')}`)
    } finally {
      await adminSession.context.close()
    }
  }
)

// =====================================================================================
// （契约 §51）：第 78 条
//
// 78（正路径 + 失败暂停 + 恢复）：店家 → 新建战役（放进一张**已绑定人格**的 NPC 卡）→
//   战役详情「AI 托管」弹窗里开启托管 + 开启自动轮转（间隔 **1** 秒）并保存（PUT 整体替换）→
//   **不点任何发起按钮**，轮询 ≤15 秒等待审队列出现一条新决策（`decisionId` + `PENDING_REVIEW`，
//   且 stub 侧新增请求的 `requestId` 与它一致 = 调度器发起，不是人工触发）→
//   让 stub 进入「失败一次」模式（`POST /__control/fail-next`）→ 通过掉当前待审以解除闸门 →
//   等下一 tick（≤15 秒）→ 断言 `GET config.aiEnabled = false` 且 `lastAutoPause.errorCode ∈
//   {50200,50201,50202}`、队列页出现「托管已被系统自动暂停」横幅（错误码 / 时间 / 简述）与
//   「重新开启托管」按钮 → 点按钮恢复（保留自动轮转两字段）→ 再用弹窗关闭自动轮转（避免残留轮转）。
//
// 造数纪律：轮转开关 / 间隔 / 保存都走**真界面**；「服务端真值」走 `apiProbe`（不拿提交前的 DOM 当证据）；
// stub 的失败模式只能走控制端点（AI 中心协议本身没有失败开关，§51.7 原文就要求用 stub 控制端点）。
// =====================================================================================

const B45_SCENARIO_NAME = `批次45冒烟剧本-${RUN}`
const B45_CHAPTER_NAME = `批次45冒烟章节-${RUN}`
const B45_CAMPAIGN_NAME = `批次45冒烟战役-${RUN}`
const B45_MAP_NAME = `批次45冒烟地图-${RUN}`

/** 调 stub 的批次 45 控制端点（`fail-next` / `reset`）：不属于 AI 中心协议，只给冒烟用。 */
async function b45StubControl(action) {
  const url = `${aiStub.url}/__control/${action}`
  const resp = await fetch(url, { method: 'POST' })
  const body = await resp.json()
  must(
    resp.status === 200 && body?.code === 'OK',
    `stub 控制端点 /__control/${action} 应成功：${resp.status}/${JSON.stringify(body)}`
  )
  return body
}

/** 轮询 `GET /ai/config` 直到 `predicate(data)` 为真或超时（默认 ≤15 秒），返回命中的 data。 */
async function b45WaitConfig(campaignId, predicate, label, timeout = 15000) {
  const path = `/api/campaigns/${campaignId}/ai/config`
  const deadline = Date.now() + timeout
  let last = null
  while (Date.now() < deadline) {
    const probe = await apiProbe(page, path, 'GET')
    last = probe.body?.data ?? null
    if (last && predicate(last)) {
      return last
    }
    await page.waitForTimeout(300)
  }
  throw new Error(`${label}：${timeout}ms 内未等到（最后读到 ${JSON.stringify(last)}）`)
}

/** 轮询本战役决策列表，直到出现满足 `predicate` 的一条（调度器是后台任务，冒烟只能等）。 */
async function b45WaitDecision(campaignId, predicate, label, timeout = 15000) {
  const path = `/api/campaigns/${campaignId}/ai/decisions`
  const deadline = Date.now() + timeout
  let last = []
  while (Date.now() < deadline) {
    const probe = await apiProbe(page, path, 'GET')
    last = probe.body?.data ?? []
    const hit = last.find(predicate)
    if (hit) {
      return hit
    }
    await page.waitForTimeout(300)
  }
  throw new Error(`${label}：${timeout}ms 内未等到（最后读到 ${JSON.stringify(last)}）`)
}

await check(
  '批次45：AI 托管「自动轮转」开启（间隔 1 秒）→ 不点发起按钮也出现新待审决策 → stub 失败一次后自动暂停托管 → 队列横幅（错误码/时间/简述）+ 重新开启 → 收尾关闭轮转（§51.2 / §51.5 / §51.6 / §51.7）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length
    try {
      must(!!b39.npcId, '第 78 条前置：第 73 条应已建好并绑定人格的 NPC（本条复用它的卡与人格）')

      // ---------- ① 新战役：不碰第 73/74 条那场「有未结束战斗」的战役（有战斗时调度器走战斗内分支）----------
      const fresh = await b26CreateScenarioCampaignMap({
        scenarioName: B45_SCENARIO_NAME,
        chapterName: B45_CHAPTER_NAME,
        campaignName: B45_CAMPAIGN_NAME,
        mapName: B45_MAP_NAME,
        rowCount: 3,
        colCount: 4
      })
      must(!!fresh.campaignId, `第 78 条战役 / 地图应已建好：${JSON.stringify(fresh)}`)
      const campaignId = fresh.campaignId
      await b31PlaceCard(page, campaignId, b39.npcId, '第 78 条自动轮转 NPC')
      const configPath = `/api/campaigns/${campaignId}/ai/config`
      const decisionsPath = `/api/campaigns/${campaignId}/ai/decisions`

      const baseline = await apiProbe(page, decisionsPath, 'GET')
      must(
        baseline.body?.code === 0 && (baseline.body.data ?? []).length === 0,
        `新战役在开启轮转前不应有决策（调度器效果必须可归因）：${baseline.status}/${JSON.stringify(baseline.body)}`
      )
      const stubCallsBefore = aiStub.requests.length

      // ---------- ② 界面：AI 托管弹窗 → 开托管 + 开自动轮转（间隔 1 秒）→ 保存（整体替换）----------
      // （§54.10）：「AI 托管」入口在**管理页**
      await page.goto(`${BASE}/campaigns/${campaignId}/manage`, { waitUntil: 'domcontentloaded' })
      await page.locator('[data-testid="campaign-ai-config"]').waitFor({ state: 'visible', timeout: 20000 })
      await page.locator('[data-testid="campaign-ai-config"]').click()
      const configDialog = page.locator('[data-testid="ai-config-dialog"]')
      await configDialog.waitFor({ state: 'visible', timeout: 20000 })
      const intervalInput = configDialog.locator('[data-testid="ai-config-auto-rotation-interval"] input')
      await intervalInput.waitFor({ state: 'visible', timeout: 20000 })
      const enabledSwitch = configDialog.locator('[data-testid="ai-config-enabled"]')
      if (!(await enabledSwitch.evaluate((el) => el.classList.contains('is-checked')))) {
        await enabledSwitch.click()
      }
      const rotationSwitch = configDialog.locator('[data-testid="ai-config-auto-rotation"]')
      if (!(await rotationSwitch.evaluate((el) => el.classList.contains('is-checked')))) {
        await rotationSwitch.click()
      }
      must(
        await rotationSwitch.evaluate((el) => el.classList.contains('is-checked')),
        '「自动轮转」开关点开后应是选中态'
      )
      await typeInto(intervalInput, '1')
      await intervalInput.press('Tab')
      const intervalText = (await intervalInput.inputValue()).trim()
      must(
        intervalText === '1',
        `轮转间隔输入框应回显 1 秒（1..60，缺省 3，§51.6）：实际「${intervalText}」`
      )
      const savePromise = page.waitForResponse(
        (r) => r.request().method() === 'PUT' && new URL(r.url()).pathname === configPath
      )
      await configDialog.locator('[data-testid="ai-config-save"]').click()
      const saveResp = await savePromise
      const saveBody = await saveResp.json()
      must(
        saveResp.status() === 200 && saveBody?.code === 0,
        `保存托管配置应成功：${saveResp.status()}/${JSON.stringify(saveBody)}`
      )
      const savedConfig = saveBody.data
      must(savedConfig?.aiEnabled === true, `保存后应回 aiEnabled=true：实际 ${JSON.stringify(savedConfig)}`)
      must(
        savedConfig?.autoRotationEnabled === true && savedConfig?.autoRotationIntervalSeconds === 1,
        `保存后应回「自动轮转开启 + 间隔 1」（§51.5 两字段，PUT 整体替换）：实际 ${JSON.stringify(savedConfig)}`
      )
      const configHint = await b35WaitText(
        page,
        page.locator('[data-testid="ai-config-hint"]'),
        '自动轮转',
        '自动轮转保存回执'
      )
      must(configHint.includes('自动轮转已开启'), `保存回执应说明自动轮转已开启：实际「${configHint}」`)
      await configDialog.locator('.el-dialog__footer').getByRole('button', { name: '关闭' }).click()
      await configDialog.waitFor({ state: 'hidden', timeout: 20000 })

      // ---------- ③ 不点发起按钮：等调度器自己发起（≤15 秒）----------
      const autoDecision = await b45WaitDecision(
        campaignId,
        (d) => d?.status === 'PENDING_REVIEW' && typeof d.decisionId === 'string' && d.decisionId.length > 0,
        '开启自动轮转后应出现新的待审决策（不点任何发起按钮）'
      )
      must(
        typeof autoDecision.requestId === 'string' && autoDecision.requestId.length > 0,
        `自动发起的新决策应带 requestId（stub 侧可按它归因）：实际 ${JSON.stringify(autoDecision)}`
      )
      // stub 侧真值：轮转开启后 stub 收到新调用，且新决策的 requestId 就来自那次调用
      const newCalls = aiStub.requests.slice(stubCallsBefore)
      must(
        newCalls.length >= 1,
        `开启自动轮转后 stub 应收到新的决策请求（调度器发起）：实际新增 ${newCalls.length} 次`
      )
      must(
        newCalls.some((r) => r.requestId === autoDecision.requestId),
        `新决策的 requestId 应出现在 stub 新增调用里（归因到调度器，非人工触发）：stub=${JSON.stringify(
          newCalls.map((r) => r.requestId)
        )} / decision=${autoDecision.requestId}`
      )

      // 界面侧：待审队列默认筛「待审」，应能看到这条新决策（不拿接口列表代替界面）
      await page.goto(`${BASE}/campaigns/${campaignId}/ai-review`, { waitUntil: 'domcontentloaded' })
      await page.locator('[data-testid="ai-review-page"]').waitFor({ state: 'visible', timeout: 20000 })
      await page.locator('[data-testid="ai-review-table"]').waitFor({ state: 'visible', timeout: 20000 })
      const autoRow = page
        .locator('[data-testid="ai-review-table"] .el-table__row')
        .filter({ hasText: B39_NPC_NAME })
        .first()
      await autoRow.waitFor({ state: 'visible', timeout: 20000 })
      must(
        ((await autoRow.innerText()) ?? '').includes('待审'),
        `待审队列应显示调度器新发起的决策（状态「待审」）：实际「${await autoRow.innerText()}」`
      )

      // ---------- ④ 失败路径：stub 失败一次 → 下一 tick 自动暂停托管 ----------
      // 先挂「失败一次」：此刻还有待审决策，调度器会按 §51.2 闸门跳过，所以它不会被提前消费。
      const failNext = await b45StubControl('fail-next')
      must(failNext.failNext === 1, `stub 的 fail-next 应排队 1 次：实际 ${JSON.stringify(failNext)}`)
      // 通过掉这条待审 → 解除待审窗口，让下一 tick 真正发起（否则调度器永远跳过，失败模式消费不到）
      const cleared = await b31Ok(
        page,
        `${decisionsPath}/${autoDecision.decisionId}/approve`,
        'POST',
        undefined,
        '通过自动轮转产生的待审决策（解除待审窗口）'
      )
      must(cleared.status === 'EXECUTED', `待审决策应通过并执行（SAY 叙事）：实际 ${JSON.stringify(cleared.status)}`)

      const pausedConfig = await b45WaitConfig(
        campaignId,
        (c) => c.aiEnabled === false && c.lastAutoPause !== null,
        '失败一次后托管应被自动暂停（aiEnabled=false + lastAutoPause 非空）'
      )
      const pause = pausedConfig.lastAutoPause
      must(
        [50200, 50201, 50202].includes(pause.errorCode),
        `lastAutoPause.errorCode 应是 50200/50201/50202 之一（§51.3 失败策略）：实际 ${JSON.stringify(pause)}`
      )
      must(
        typeof pause.at === 'string' && pause.at.length > 0 && !Number.isNaN(new Date(pause.at).getTime()),
        `lastAutoPause.at 应是可解析的时间：实际 ${JSON.stringify(pause.at)}`
      )
      must(
        typeof pause.detail === 'string' && pause.detail.length > 0,
        `lastAutoPause.detail 应是非空简述（§51.5：错误码单独在 errorCode 字段）：实际 ${JSON.stringify(pause.detail)}`
      )
      must(
        pausedConfig.autoRotationEnabled === true,
        `失败暂停只关 aiEnabled、不改自动轮转开关（§51.3 恢复仍可保留轮转）：实际 ${JSON.stringify(pausedConfig)}`
      )
      // stub 侧真值：失败那次请求确实打到 stub（否则 502xx 无从谈起）
      const failedCalls = aiStub.requests.filter((r) => r.failed === true)
      must(
        failedCalls.length >= 1,
        `stub 应记录到「失败一次」那次决策请求（failed=true）：实际 ${JSON.stringify(
          aiStub.requests.map((r) => ({ requestId: r.requestId, failed: r.failed === true }))
        )}`
      )

      // ---------- ⑤ 队列页横幅：错误码 / 时间 / 简述 + 「重新开启托管」----------
      await page.goto(`${BASE}/campaigns/${campaignId}/ai-review`, { waitUntil: 'domcontentloaded' })
      await page.locator('[data-testid="ai-review-page"]').waitFor({ state: 'visible', timeout: 20000 })
      const banner = page.locator('[data-testid="ai-review-auto-paused"]')
      await banner.waitFor({ state: 'visible', timeout: 20000 })
      const bannerText = ((await banner.innerText()) ?? '').replace(/\s+/g, ' ')
      must(
        bannerText.includes('托管已被系统自动暂停'),
        `横幅标题应是「托管已被系统自动暂停」（§51.6）：实际「${bannerText}」`
      )
      must(bannerText.includes(String(pause.errorCode)), `横幅应显示错误码 ${pause.errorCode}：实际「${bannerText}」`)
      must(
        ((await page.locator('[data-testid="ai-review-auto-pause-at"]').innerText()) ?? '').trim() !== '—',
        '横幅应显示暂停时间（不是空占位）'
      )
      const pauseDetailText = ((await page.locator('[data-testid="ai-review-auto-pause-detail"]').innerText()) ?? '').trim()
      must(
        pauseDetailText.length > 0 && pauseDetailText !== '（无简述）',
        `横幅应显示系统写入的简述：实际「${pauseDetailText}」`
      )
      must(
        (await page.locator('[data-testid="ai-review-disabled"]').count()) === 0,
        '「已被系统自动暂停」横幅应替代普通「未开启托管」提示（不应同时出现两条）'
      )
      const reopenButton = page.locator('[data-testid="ai-review-reopen-hosting"]')
      must(await reopenButton.isVisible(), '暂停横幅应提供「重新开启托管」按钮')
      await page.screenshot({ path: path.join(OUT, '78-auto-paused-banner.png') })

      // ---------- ⑥ 重新开启托管（横幅按钮）→ 保留自动轮转；再关掉自动轮转收尾 ----------
      const reopenPromise = page.waitForResponse(
        (r) => r.request().method() === 'PUT' && new URL(r.url()).pathname === configPath
      )
      await reopenButton.click()
      const reopenResp = await reopenPromise
      const reopenBody = await reopenResp.json()
      must(
        reopenResp.status() === 200 && reopenBody?.code === 0 && reopenBody?.data?.aiEnabled === true,
        `「重新开启托管」应走 PUT config 并回 aiEnabled=true（§51.6）：${reopenResp.status()}/${JSON.stringify(
          reopenBody
        )}`
      )
      must(
        reopenBody.data.autoRotationEnabled === true && reopenBody.data.autoRotationIntervalSeconds === 1,
        `重新开启时必须保留自动轮转两字段（PUT 整体替换）：实际 ${JSON.stringify(reopenBody.data)}`
      )
      await banner.waitFor({ state: 'hidden', timeout: 20000 })

      // 收尾：关掉自动轮转（经弹窗保存），避免残留轮转影响后续条目 / 重复运行（§51.7 末条）
      // （§54.10）：「AI 托管」入口在**管理页**
      await page.goto(`${BASE}/campaigns/${campaignId}/manage`, { waitUntil: 'domcontentloaded' })
      await page.locator('[data-testid="campaign-ai-config"]').waitFor({ state: 'visible', timeout: 20000 })
      await page.locator('[data-testid="campaign-ai-config"]').click()
      const closeDialog = page.locator('[data-testid="ai-config-dialog"]')
      await closeDialog.waitFor({ state: 'visible', timeout: 20000 })
      const rotationSwitch2 = closeDialog.locator('[data-testid="ai-config-auto-rotation"]')
      await rotationSwitch2.waitFor({ state: 'visible', timeout: 20000 })
      if (await rotationSwitch2.evaluate((el) => el.classList.contains('is-checked'))) {
        await rotationSwitch2.click()
      }
      const offPromise = page.waitForResponse(
        (r) => r.request().method() === 'PUT' && new URL(r.url()).pathname === configPath
      )
      await closeDialog.locator('[data-testid="ai-config-save"]').click()
      const offResp = await offPromise
      const offBody = await offResp.json()
      must(
        offResp.status() === 200 && offBody?.code === 0,
        `关闭自动轮转的保存应成功：${offResp.status()}/${JSON.stringify(offBody)}`
      )
      must(
        offBody.data.aiEnabled === true && offBody.data.autoRotationEnabled === false,
        `收尾应「托管保持开启、自动轮转关闭」（§51.7 末条）：实际 ${JSON.stringify(offBody.data)}`
      )
      await closeDialog.locator('.el-dialog__footer').getByRole('button', { name: '关闭' }).click()
      await closeDialog.waitFor({ state: 'hidden', timeout: 20000 })

      const freshErrors = pageErrors.slice(before)
      must(freshErrors.length === 0, `自动轮转这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
      await page.screenshot({ path: path.join(OUT, '78-auto-rotation.png') })
    } finally {
      // 「失败一次」是 stub 的进程内状态：本条结束清零，避免残留影响后续条目 / 重复运行
      await b45StubControl('reset').catch(() => {})
    }
  }
)

// =====================================================================================
// （契约 §52）：第 79 条
//
// 79（必然先手：定义表单开关 + 天赋路径 + 逐项比较回退 + 增益路径）：
//   管理员在「基础数据维护 → 天赋 / 技能」与「物品定义」三处表单各开一次「必然先手」并断言落库真值
//   （§52.5 / §52.6）→ 店家界面建两张 NPC（低敏捷 1 / 高敏捷 4，数值走建卡弹窗）→ 给低敏捷者授予
//   带必然先手的天赋 → 同场战斗 → 结算先手 → 断言低敏捷者 `initiativeOrder = 1`（天赋路径，§52.3 第 1 路）
//   → 在天赋页签把该天赋**禁用** → 重算先手 → 断言回到逐项比较（高敏捷者在前）
//   → 战斗页「施加增益」勾上必然先手：回执 / 列表「先手」标记 / 重算后低敏捷者再次 #1（§52.3 第 4 路）。
//
// DEFENSE 不进冒烟：地图 / 格子属性**没有写接口**（明确不做项，§52.9），该半边由后端测试用 JDBC 造
// 格属性覆盖（§52.7 末条）。临时数据（天赋 / 技能 / 物品 / NPC / 战役）按惯例不清理。
// =====================================================================================

const B47_TALENT_NAME = `批次47必然先手天赋-${RUN}`
const B47_SKILL_NAME = `批次47必然先手技能-${RUN}`
const B47_ITEM_NAME = `批次47必然先手物品-${RUN}`
const B47_LOW_NAME = `批次47低敏捷NPC-${RUN}`
const B47_HIGH_NAME = `批次47高敏捷NPC-${RUN}`
const B47_SCENARIO_NAME = `批次47冒烟剧本-${RUN}`
const B47_CHAPTER_NAME = `批次47冒烟章节-${RUN}`
const B47_CAMPAIGN_NAME = `批次47冒烟战役-${RUN}`
const B47_MAP_NAME = `批次47冒烟地图-${RUN}`

/** 第 79 条共享的本轮对象（id 都从接口回包 / URL 读，不硬编码）。 */
const b47 = {
  talentId: '',
  skillId: '',
  itemId: '',
  campaignId: '',
  mapId: '',
  npcLowId: '',
  npcHighId: '',
  ccLow: '',
  ccHigh: '',
  battleId: ''
}

/** 必然先手（§52.2）归一：后端按 0/1 返回；`true` / `null` / 缺字段都按「声明 / 不声明」处理。 */
function b47FirstStrikeOn(value) {
  return value === true || value === 1
}

/** 轮询一个 `el-switch` 的选中态（回显要等异步数据回填；`is-checked` 是 Element Plus 的稳定类名）。 */
async function b47WaitSwitch(target, locator, expected, label, timeout = 15000) {
  const deadline = Date.now() + timeout
  let last = null
  while (Date.now() < deadline) {
    last = await locator.evaluate((el) => el.classList.contains('is-checked')).catch(() => null)
    if (last === expected) {
      return
    }
    await target.waitForTimeout(100)
  }
  throw new Error(`${label}：「必然先手」开关选中态应为 ${expected}，等 ${timeout}ms 后实测 ${JSON.stringify(last)}`)
}

/**
 * 店家**界面**新建一张 NPC（等级 + 五项属性走建卡弹窗）并启用，返回 `characterId`。
 *
 * 数值口径（§25.2）：没选种族时种族值按 0，五项必须**正好 10 点**——本条的
 * 「低敏捷 1」= 2/2/2/1/3、「高敏捷 4」= 2/2/2/4/0，两边只差敏捷，逐项比较的结论可归因。
 */
async function b47CreateNpcViaUi(name, numbers) {
  await page.goto(`${BASE}/npc-characters`, { waitUntil: 'domcontentloaded' })
  await page.getByRole('button', { name: '新建 NPC' }).click()
  const dialog = page.locator('.el-dialog').filter({ hasText: '新建 NPC 角色卡' }).first()
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  await dialog.getByPlaceholder('角色名（必填）').fill(name)
  // （契约 §63.4）：种族 / 性别已必填——不选就点「创建」会被表单拦下、弹窗不关
  await fillNpcRequiredPickers(page, dialog, name)
  // 种族值 / 定义是异步拉的（`v-loading` 会在属性区盖一层遮罩，遮罩在时会挡住输入框的点击）：
  // 先等遮罩消失，再填数值，避免把「loading 未结束」当成「输入框填不进去」。
  await dialog.locator('.el-loading-mask').waitFor({ state: 'hidden', timeout: 15000 }).catch(() => {})
  await typeInto(dialog.locator('[data-testid="npc-level-input"] input'), '1')
  for (const key of ['strength', 'constitution', 'spirit', 'agility', 'charm']) {
    await typeInto(dialog.locator(`[data-testid="npc-attr-${key}"] input`), String(numbers[key]))
  }
  await dialog.locator('[data-testid="npc-create-submit"]').click()
  await dialog.waitFor({ state: 'hidden', timeout: 15000 }).catch(async () => {
    const formText = await dialog.locator('[data-testid="npc-precheck-error"]').innerText().catch(() => '')
    const flash = (await page.locator('.el-message').allInnerTexts()).join(' | ')
    throw new Error(`界面建 NPC「${name}」没提交成功：表单提示=${JSON.stringify(formText)}；页面提示=${JSON.stringify(flash)}`)
  })
  await waitForRowText(page, name)
  const row = page.locator('.el-table__row').filter({ hasText: name }).first()
  await row.locator('button', { hasText: name }).first().click()
  await page.waitForURL(/\/npc-characters\/[^/]+$/, { timeout: 15000 })
  const characterId = new URL(page.url()).pathname.split('/')[2]
  must(!!characterId, `没从 NPC 详情页 URL 拿到 characterId：${page.url()}`)
  await page.getByRole('button', { name: '启用' }).click()
  await page.getByRole('button', { name: '停用' }).waitFor({ state: 'visible', timeout: 15000 })
  return characterId
}

/**
 * 战斗页：点「结算先手」，返回 `POST /api/battles/{id}/initiative` 响应里的参战者列表（服务端真值）。
 *
 * 为什么返回响应而不是只读 DOM：本条第 ⑦ / ⑧ 步会**重复重算**，DOM 上的序号已经是数字，
 * 只看「所有单元格都是数字」会在重算落库前就通过（读到上一轮的旧顺序）。这里先等接口回包再读 DOM。
 */
async function b47SettleInitiative() {
  const respPromise = page.waitForResponse(
    (r) => r.request().method() === 'POST' && new URL(r.url()).pathname === `/api/battles/${b47.battleId}/initiative`
  )
  await page.locator('[data-testid="board-host-initiative"]').click()
  const resp = await respPromise
  const body = await resp.json()
  must(
    resp.status() === 200 && body?.code === 0,
    `结算先手应成功：${resp.status()}/${JSON.stringify(body)}`
  )
  return body.data ?? []
}

/** 从结算响应里按角色名读 `initiativeOrder`（服务端真值；名字本轮唯一）。 */
function b47OrderOf(participants, name) {
  const row = (participants ?? []).find((p) => (p.characterName ?? '') === name)
  must(!!row, `结算响应的参战者里应含「${name}」：实际 ${JSON.stringify(
    (participants ?? []).map((p) => ({ characterName: p.characterName, initiativeOrder: p.initiativeOrder }))
  )}`)
  return row.initiativeOrder
}

/** 主持区参战者表里等某个角色的先手序号变成期望值（DOM 侧第二证据，等异步重载完成）。 */
async function b47WaitInitiativeCell(name, expected, timeout = 15000) {
  const cell = page
    .locator('[data-testid="board-host-participants"] .el-table__row')
    .filter({ hasText: name })
    .first()
    .locator('[data-testid="board-host-initiative-cell"]')
  await cell.waitFor({ state: 'visible', timeout })
  const deadline = Date.now() + timeout
  let last = ''
  while (Date.now() < deadline) {
    last = ((await cell.innerText().catch(() => '')) ?? '').trim()
    if (last === String(expected)) {
      return last
    }
    await page.waitForTimeout(100)
  }
  throw new Error(`参战者表里「${name}」的先手序号应为 ${expected}，等 ${timeout}ms 后实际「${last}」`)
}

await check(
  '批次47：物品 / 天赋 / 技能三处定义表单开「必然先手」落库 → 低敏捷 NPC（带必然先手天赋）先手 #1 → 天赋停用后高敏捷者在前 → 战斗页施加带先手的增益（回执 + 列表「先手」标记 + 重算生效）（§52.2 / §52.3 / §52.5 / §52.6 / §52.7）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length
    const adminSession = await b35NewSession('管理员')
    try {
      await loginOn(adminSession.page, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      const adminPage = adminSession.page

      // ---------- ① 天赋：界面新建 + 「必然先手」开 → 落库 / 编辑回显 ----------
      // 接口契约 §68.9：天赋已提级为独立路由 `/talents`
      await openTalentPage(adminPage)
      await adminPage.locator('[data-testid="talent-create-button"]').click()
      const talentDialog = adminPage.locator('.el-dialog').filter({ hasText: '新建天赋' }).first()
      await talentDialog.waitFor({ state: 'visible', timeout: 15000 })
      await talentDialog.locator('[data-testid="talent-form-name"]').fill(B47_TALENT_NAME)
      await pickSelectByText(adminPage, talentDialog.locator('[data-testid="talent-form-type"]'), '通用')
      const talentSwitch = talentDialog.locator('[data-testid="talent-form-first-strike"]')
      await talentSwitch.waitFor({ state: 'visible', timeout: 15000 })
      await b47WaitSwitch(adminPage, talentSwitch, false, '新建天赋时「必然先手」缺省必须是关（§52.2 默认 0）')
      await talentSwitch.click()
      await talentDialog.locator('[data-testid="talent-submit"]').click()
      await talentDialog.waitFor({ state: 'hidden', timeout: 15000 })
      await waitForRowText(adminPage, B47_TALENT_NAME)

      const talentList = (await apiProbe(adminPage, '/api/talents', 'GET')).body?.data ?? []
      const talentView = talentList.find((t) => t.talentName === B47_TALENT_NAME)
      must(!!talentView?.talentId, `GET /api/talents 应含新建天赋「${B47_TALENT_NAME}」：实际 ${JSON.stringify(talentList.map((t) => t.talentName))}`)
      b47.talentId = talentView.talentId
      must(
        b47FirstStrikeOn(talentView.firstStrike),
        `天赋落库 firstStrike 应为 1（§52.5 视图字段）：实际 ${JSON.stringify(talentView.firstStrike)}`
      )
      await b29Row(adminPage, 'talent-table', B47_TALENT_NAME).locator('[data-testid="talent-edit"]').click()
      const talentEditDialog = adminPage.locator('.el-dialog').filter({ hasText: '编辑天赋' }).first()
      await talentEditDialog.waitFor({ state: 'visible', timeout: 15000 })
      const talentSwitchEdit = talentEditDialog.locator('[data-testid="talent-form-first-strike"]')
      await talentSwitchEdit.waitFor({ state: 'visible', timeout: 15000 })
      await b47WaitSwitch(adminPage, talentSwitchEdit, true, '编辑天赋时「必然先手」必须回显为开')
      await talentEditDialog.getByRole('button', { name: '取消' }).click()
      await talentEditDialog.waitFor({ state: 'hidden', timeout: 15000 })

      // ---------- ② 技能：界面新建 + 「必然先手」开 → 落库 / 编辑回显 ----------
      // 接口契约 §68.9：技能已提级为独立路由 `/skills`
      await openSkillPage(adminPage)
      await adminPage.locator('[data-testid="skill-create-button"]').click()
      const skillDialog = adminPage.locator('.el-dialog').filter({ hasText: '新建技能' }).first()
      await skillDialog.waitFor({ state: 'visible', timeout: 15000 })
      await skillDialog.locator('[data-testid="skill-form-name"]').fill(B47_SKILL_NAME)
      await pickSelectByText(adminPage, skillDialog.locator('[data-testid="skill-form-type"]'), '主动')
      const skillSwitch = skillDialog.locator('[data-testid="skill-form-first-strike"]')
      await skillSwitch.waitFor({ state: 'visible', timeout: 15000 })
      await b47WaitSwitch(adminPage, skillSwitch, false, '新建技能时「必然先手」缺省必须是关')
      await skillSwitch.click()
      await skillDialog.locator('[data-testid="skill-submit"]').click()
      await skillDialog.waitFor({ state: 'hidden', timeout: 15000 })
      await waitForRowText(adminPage, B47_SKILL_NAME)

      const skillList = (await apiProbe(adminPage, '/api/skills', 'GET')).body?.data ?? []
      const skillView = skillList.find((s) => s.skillName === B47_SKILL_NAME)
      must(!!skillView?.skillId, `GET /api/skills 应含新建技能「${B47_SKILL_NAME}」：实际 ${JSON.stringify(skillList.map((s) => s.skillName))}`)
      b47.skillId = skillView.skillId
      must(
        b47FirstStrikeOn(skillView.firstStrike),
        `技能落库 firstStrike 应为 1（§52.5 视图字段）：实际 ${JSON.stringify(skillView.firstStrike)}`
      )
      await b29Row(adminPage, 'skill-table', B47_SKILL_NAME).locator('[data-testid="skill-edit"]').click()
      const skillEditDialog = adminPage.locator('.el-dialog').filter({ hasText: '编辑技能' }).first()
      await skillEditDialog.waitFor({ state: 'visible', timeout: 15000 })
      const skillSwitchEdit = skillEditDialog.locator('[data-testid="skill-form-first-strike"]')
      await skillSwitchEdit.waitFor({ state: 'visible', timeout: 15000 })
      await b47WaitSwitch(adminPage, skillSwitchEdit, true, '编辑技能时「必然先手」必须回显为开')
      await skillEditDialog.getByRole('button', { name: '取消' }).click()
      await skillEditDialog.waitFor({ state: 'hidden', timeout: 15000 })

      // ---------- ③ 物品定义：界面新建 + 「必然先手」开 → 落库 / 编辑回显 ----------
      await adminPage.goto(`${BASE}/items`, { waitUntil: 'domcontentloaded' })
      await adminPage.locator('[data-testid="item-create-button"]').waitFor({ state: 'visible', timeout: 15000 })
      await adminPage.locator('[data-testid="item-create-button"]').click()
      const itemDialog = adminPage.locator('.el-dialog').filter({ hasText: '新建物品' }).first()
      await itemDialog.waitFor({ state: 'visible', timeout: 15000 })
      await itemDialog.locator('[data-testid="item-name-input"]').fill(B47_ITEM_NAME)
      await pickSelectByText(adminPage, itemDialog.locator('[data-testid="item-type-select"]'), '其他')
      const itemSwitch = itemDialog.locator('[data-testid="item-first-strike-switch"]')
      await itemSwitch.waitFor({ state: 'visible', timeout: 15000 })
      await b47WaitSwitch(adminPage, itemSwitch, false, '新建物品时「必然先手」缺省必须是关')
      await itemSwitch.click()
      await itemDialog.locator('[data-testid="item-submit"]').click()
      await itemDialog.waitFor({ state: 'hidden', timeout: 15000 })
      await waitForRowText(adminPage, B47_ITEM_NAME)

      const itemList = (await apiProbe(adminPage, '/api/items', 'GET')).body?.data ?? []
      const itemView = itemList.find((it) => it.itemName === B47_ITEM_NAME)
      must(!!itemView?.itemId, `GET /api/items 应含新建物品「${B47_ITEM_NAME}」：实际 ${JSON.stringify(itemList.map((it) => it.itemName))}`)
      b47.itemId = itemView.itemId
      must(
        b47FirstStrikeOn(itemView.firstStrike),
        `物品落库 firstStrike 应为 1（§52.5 视图字段）：实际 ${JSON.stringify(itemView.firstStrike)}`
      )
      await adminPage.locator('.el-table__row').filter({ hasText: B47_ITEM_NAME }).first().locator('[data-testid="item-edit"]').click()
      const itemEditDialog = adminPage.locator('.el-dialog').filter({ hasText: '编辑物品' }).first()
      await itemEditDialog.waitFor({ state: 'visible', timeout: 15000 })
      const itemSwitchEdit = itemEditDialog.locator('[data-testid="item-first-strike-switch"]')
      await itemSwitchEdit.waitFor({ state: 'visible', timeout: 15000 })
      await b47WaitSwitch(adminPage, itemSwitchEdit, true, '编辑物品时「必然先手」必须回显为开')
      await itemEditDialog.getByRole('button', { name: '取消' }).click()
      await itemEditDialog.waitFor({ state: 'hidden', timeout: 15000 })

      // ---------- ④ 店家界面建两张 NPC（低敏捷 1 / 高敏捷 4，数值走建卡弹窗）----------
      b47.npcLowId = await b47CreateNpcViaUi(B47_LOW_NAME, {
        strength: 2,
        constitution: 2,
        spirit: 2,
        agility: 1,
        charm: 3
      })
      b47.npcHighId = await b47CreateNpcViaUi(B47_HIGH_NAME, {
        strength: 2,
        constitution: 2,
        spirit: 2,
        agility: 4,
        charm: 0
      })
      const lowCard = await b31Ok(page, `/api/npc-characters/${b47.npcLowId}`, 'GET', undefined, '读低敏捷 NPC')
      const highCard = await b31Ok(page, `/api/npc-characters/${b47.npcHighId}`, 'GET', undefined, '读高敏捷 NPC')
      must(
        lowCard.agility === 1 && lowCard.status === 'ACTIVE' && highCard.agility === 4 && highCard.status === 'ACTIVE',
        `两张 NPC 的敏捷应是 1 / 4 且已启用（两卡只差敏捷，逐项比较结论可归因）：实际 ${JSON.stringify({
          lowAgility: lowCard.agility,
          lowStatus: lowCard.status,
          highAgility: highCard.agility,
          highStatus: highCard.status
        })}`
      )

      // ---------- ⑤ 造战役 / 战斗：低敏捷者授予带必然先手的天赋，两人同场 ----------
      const fresh = await b26CreateScenarioCampaignMap({
        scenarioName: B47_SCENARIO_NAME,
        chapterName: B47_CHAPTER_NAME,
        campaignName: B47_CAMPAIGN_NAME,
        mapName: B47_MAP_NAME,
        rowCount: 3,
        colCount: 4
      })
      must(!!fresh.campaignId && !!fresh.mapId, `第 79 条战役 / 地图应已建好：${JSON.stringify(fresh)}`)
      b47.campaignId = fresh.campaignId
      b47.mapId = fresh.mapId
      b47.ccLow = await b31PlaceCard(page, b47.campaignId, b47.npcLowId, '低敏捷 NPC')
      b47.ccHigh = await b31PlaceCard(page, b47.campaignId, b47.npcHighId, '高敏捷 NPC')
      await b31Ok(
        page,
        `/api/characters/${b47.npcLowId}/talents`,
        'POST',
        { talentId: b47.talentId },
        '给低敏捷 NPC 授予必然先手天赋'
      )
      const battle = await b31Ok(
        page,
        `/api/campaigns/${b47.campaignId}/battles`,
        'POST',
        { mapId: b47.mapId },
        '建这场必然先手战斗'
      )
      b47.battleId = battle.battleId
      await b31Ok(page, `/api/battles/${b47.battleId}/participants`, 'POST', { campaignCharacterId: b47.ccLow }, '加低敏捷参战')
      await b31Ok(page, `/api/battles/${b47.battleId}/participants`, 'POST', { campaignCharacterId: b47.ccHigh }, '加高敏捷参战')

      // ---------- ⑥ 第一次结算先手：天赋的必然先手生效（低敏捷 1 也必须 #1）----------
      await b37OpenBattlePage(b47.campaignId, b47.battleId)
      const settledWithTalent = await b47SettleInitiative()
      const lowOrderWithTalent = b47OrderOf(settledWithTalent, B47_LOW_NAME)
      const highOrderWithTalent = b47OrderOf(settledWithTalent, B47_HIGH_NAME)
      must(
        lowOrderWithTalent === 1,
        `天赋带必然先手时，低敏捷 NPC（敏捷 1）应先手 #1（§52.3 第 1 路）：实际 #${lowOrderWithTalent}；高敏捷 #${highOrderWithTalent}`
      )
      must(highOrderWithTalent === 2, `同一批参战者的先手序号应是 1..2：实际 低 #${lowOrderWithTalent} / 高 #${highOrderWithTalent}`)
      await b47WaitInitiativeCell(B47_LOW_NAME, 1)
      await b47WaitInitiativeCell(B47_HIGH_NAME, 2)
      await page.screenshot({ path: path.join(OUT, '79-first-strike-talent.png') })

      // ---------- ⑦ 天赋页禁用该天赋 → 重算先手 → 回到逐项比较（高敏捷 4 > 低敏捷 1）----------
      await openTalentPage(adminPage)
      const talentRow = b29Row(adminPage, 'talent-table', B47_TALENT_NAME)
      await talentRow.waitFor({ state: 'visible', timeout: 15000 })
      await talentRow.locator('[data-testid="talent-disable"]').click()
      await adminPage.locator('.el-message-box').getByRole('button', { name: '确认停用' }).click()
      const disabledRowStatus = await b27WaitRowCellText(adminPage, talentRow.locator('[data-testid="talent-row-status"]'), '停用')
      must(disabledRowStatus === '停用', `天赋应被停用（界面回显「停用」）：实际「${disabledRowStatus}」`)
      const disabledTalents = (await apiProbe(adminPage, '/api/talents?status=DISABLED', 'GET')).body?.data ?? []
      must(
        disabledTalents.some((t) => t.talentId === b47.talentId && b47FirstStrikeOn(t.firstStrike)),
        `停用后的天赋应在管理员 status=DISABLED 列表里、且 firstStrike 仍为 1：实际 ${JSON.stringify(
          disabledTalents.map((t) => ({ talentId: t.talentId, firstStrike: t.firstStrike }))
        )}`
      )

      await b37OpenBattlePage(b47.campaignId, b47.battleId)
      const settledNoTalent = await b47SettleInitiative()
      const highOrderNoTalent = b47OrderOf(settledNoTalent, B47_HIGH_NAME)
      const lowOrderNoTalent = b47OrderOf(settledNoTalent, B47_LOW_NAME)
      must(
        highOrderNoTalent === 1 && lowOrderNoTalent === 2,
        `天赋停用后应回到逐项比较（高敏捷 4 > 低敏捷 1）：实际 高 #${highOrderNoTalent} / 低 #${lowOrderNoTalent}`
      )
      await b47WaitInitiativeCell(B47_HIGH_NAME, 1)
      await b47WaitInitiativeCell(B47_LOW_NAME, 2)
      await page.screenshot({ path: path.join(OUT, '79-first-strike-compare.png') })

      // ---------- ⑧ 战斗页「施加增益」：勾必然先手 → 回执 / 列表「先手」标记 / 重算后生效 ----------
      const applyBuffPromise = page.waitForResponse(
        (r) => r.request().method() === 'POST' && new URL(r.url()).pathname === `/api/battles/${b47.battleId}/buffs`
      )
      await pickSelectByText(page, page.locator('[data-testid="board-host-buff-form-target"]'), new RegExp(B47_LOW_NAME))
      await pickSelectByText(page, page.locator('[data-testid="board-host-buff-form-attr"]'), '力量')
      await typeInto(page.locator('[data-testid="board-host-buff-form-modifier"] input'), '1')
      await pickSelectByText(page, page.locator('[data-testid="board-host-buff-form-source-type"]'), '技能')
      await page.locator('[data-testid="board-host-buff-form-source-id"]').fill(b47.skillId)
      await typeInto(page.locator('[data-testid="board-host-buff-form-rounds"] input'), '2')
      const buffSwitch = page.locator('[data-testid="board-host-buff-form-first-strike"]')
      await buffSwitch.waitFor({ state: 'visible', timeout: 15000 })
      await b47WaitSwitch(page, buffSwitch, false, '施加增益时「必然先手」缺省必须是关')
      await buffSwitch.click()
      await page.locator('[data-testid="board-host-apply-buff"]').click()
      const applyBuffResp = await applyBuffPromise
      const applyBuffBody = await applyBuffResp.json()
      must(
        applyBuffResp.status() === 200 && applyBuffBody?.code === 0,
        `施加增益应成功：${applyBuffResp.status()}/${JSON.stringify(applyBuffBody)}`
      )
      must(
        b47FirstStrikeOn(applyBuffBody.data.firstStrike),
        `施加增益回执 firstStrike 应为 1（§52.5）：实际 ${JSON.stringify(applyBuffBody.data)}`
      )
      const buffRow = page.locator('[data-testid="board-host-buffs"] .el-table__row').filter({ hasText: b47.skillId }).first()
      await buffRow.waitFor({ state: 'visible', timeout: 15000 })
      // 列表由接口回包后重渲染：`isVisible()` 立即读会抢跑（首次跑实测误报），改为 waitFor 轮询，
      // 再以「行文本含先手」作行为层断言（testid 只是定位手段）。
      await buffRow
        .locator('[data-testid="board-host-buff-first-strike"]')
        .first()
        .waitFor({ state: 'visible', timeout: 15000 })
      must(
        (await buffRow.innerText()).includes('先手'),
        '增益列表应展示「先手」标记（§52.6）；本行实际文本：' + JSON.stringify(await buffRow.innerText())
      )
      const buffsProbe = (await apiProbe(page, `/api/battles/${b47.battleId}/buffs`, 'GET')).body?.data ?? []
      must(
        buffsProbe.some((b) => b.sourceId === b47.skillId && b47FirstStrikeOn(b.firstStrike)),
        `GET /api/battles/{id}/buffs 的该行 firstStrike 应为 1：实际 ${JSON.stringify(
          buffsProbe.map((b) => ({ sourceId: b.sourceId, firstStrike: b.firstStrike }))
        )}`
      )
      // 重算：带必然先手的增益让低敏捷者再次 #1（§52.3 第 4 路 / §52.10：只在先手重算时生效）
      const settledWithBuff = await b47SettleInitiative()
      const lowOrderWithBuff = b47OrderOf(settledWithBuff, B47_LOW_NAME)
      must(
        lowOrderWithBuff === 1,
        `施加带必然先手的增益并重算后，低敏捷 NPC 应再次 #1（§52.3 第 4 路）：实际 #${lowOrderWithBuff}`
      )
      await b47WaitInitiativeCell(B47_LOW_NAME, 1)
      await page.screenshot({ path: path.join(OUT, '79-first-strike-buff.png') })

      must(adminSession.errors.length === 0, `管理员侧这条链路不该有未捕获异常：${adminSession.errors.join(' | ')}`)
      const freshErrors = pageErrors.slice(before)
      must(freshErrors.length === 0, `必然先手这条链路不该有未捕获异常：${freshErrors.join(' | ')}`)
    } finally {
      await adminSession.context.close()
    }
  }
)

// =====================================================================================
// （契约 §53.3 / §53.7 第 80 条）：物品定义的**创建者归属**写权限
//
// 三条判据都读**接口真值**，不是"按钮藏了就算过"：
//   ① 店家改**自己创建的**物品 → 200，落库生效，且 `creatorId` 不被改写；
//   ② 店家改 / 停用 / 启用**管理员创建的**物品 → `40302`（§53.3 判序 40415 → 归属 → 字段校验，
//      所以空请求体也必须先撞到 `40302`，不会先报参数错）；三次被拒都不得改动数据；
//   ③ 管理员改店家的物品 → 200（管理员可维护全部），`creatorId` 仍是店家（§53.10：归属只决定谁能改）。
// =====================================================================================
await check('批次48：物品归属——店家改自己的 200 / 改或启停管理员的 40302 / 管理员改店家的 200（§53.3）', async () => {
  await ensureShopSession()
  const shopErrBefore = pageErrors.length

  // ---------- 前置：第 31 条本轮建的两件物品（名字带 RUN，本轮唯一）----------
  const probeAll = await apiProbe(page, '/api/items', 'GET')
  must(
    probeAll.status === 200 && probeAll.body?.code === 0,
    `读物品列表失败：${probeAll.status}/${JSON.stringify(probeAll.body)}`
  )
  const allItems = probeAll.body?.data ?? []
  const adminMadeItem = allItems.find((it) => it.itemName === B18_ITEMS.weapon.name)
  const shopMadeItem = allItems.find((it) => it.itemName === B48_SHOP_ITEM.name)
  must(!!adminMadeItem?.itemId, `前置：管理员建的物品「${B18_ITEMS.weapon.name}」应存在（第 31 条）`)
  must(!!shopMadeItem?.itemId, `前置：店家建的物品「${B48_SHOP_ITEM.name}」应存在（第 31 条）`)
  const b48MeProbe = await apiProbe(page, '/api/users/me', 'GET')
  const b48ShopUserId = b48MeProbe.body?.data?.userId
  must(!!b48ShopUserId, `前置：读不到店家自己的 userId：${b48MeProbe.status}/${JSON.stringify(b48MeProbe.body)}`)
  must(
    adminMadeItem.creatorId !== null && adminMadeItem.creatorId !== b48ShopUserId,
    `前置：管理员建的物品 creatorId 应是管理员（§53.2）：实际 ${JSON.stringify(adminMadeItem.creatorId)}`
  )
  must(
    shopMadeItem.creatorId === b48ShopUserId,
    `前置：店家建的物品 creatorId 应是店家：实际 ${JSON.stringify(shopMadeItem.creatorId)}`
  )

  // ---------- ① 店家改自己创建的物品：界面编辑 → PUT 200 ----------
  await page.goto(`${BASE}/items`, { waitUntil: 'domcontentloaded' })
  await page.locator('[data-testid="item-table"]').waitFor({ state: 'visible', timeout: 15000 })
  const ownRow = page
    .locator('[data-testid="item-table"] .el-table__row')
    .filter({ hasText: B48_SHOP_ITEM.name })
    .first()
  await ownRow.waitFor({ state: 'visible', timeout: 15000 })
  const b48OwnGet = page.waitForResponse(
    (r) => r.request().method() === 'GET' && new URL(r.url()).pathname === `/api/items/${shopMadeItem.itemId}`
  )
  await ownRow.locator('[data-testid="item-edit"]').click()
  const ownEditDialog = page.locator('.el-dialog').filter({ hasText: '编辑物品' }).first()
  await ownEditDialog.waitFor({ state: 'visible', timeout: 15000 })
  // 等 `openEdit` 的详情 GET 回来再填：它是"先回填行值、再用详情覆盖"的两段式，抢跑会把新值盖掉。
  // `waitForResponse` 在**响应头**到达时就返回，页内 fetch 解析 body + Vue 回填还在后面几毫秒，
  // 所以再让出一小段（本文件既有用例同样在"页面刚就绪"处用 waitForTimeout 让出渲染）。
  await b48OwnGet
  await page.waitForTimeout(300)
  const B48_SHOP_DESC = `批次48店家自改描述-${RUN}`
  await ownEditDialog.locator('[data-testid="item-desc-input"]').fill(B48_SHOP_DESC)
  const b48OwnPut = page.waitForResponse(
    (r) => r.request().method() === 'PUT' && new URL(r.url()).pathname === `/api/items/${shopMadeItem.itemId}`
  )
  await ownEditDialog.locator('[data-testid="item-submit"]').click()
  const ownPutResp = await b48OwnPut
  const ownPutBody = await ownPutResp.json()
  must(
    ownPutResp.status() === 200 && ownPutBody?.code === 0,
    `店家改自己创建的物品应 200（§53.3）：实际 ${ownPutResp.status()}/${JSON.stringify(ownPutBody)}`
  )
  await ownEditDialog.waitFor({ state: 'hidden', timeout: 15000 })
  const shopItemAfterOwnEdit = await apiProbe(page, `/api/items/${shopMadeItem.itemId}`, 'GET')
  must(
    shopItemAfterOwnEdit.body?.data?.itemDesc === B48_SHOP_DESC,
    `店家改自己的物品应落库（itemDesc）：实际 ${JSON.stringify(shopItemAfterOwnEdit.body?.data?.itemDesc)}`
  )
  must(
    shopItemAfterOwnEdit.body?.data?.creatorId === b48ShopUserId,
    `编辑不改 creatorId（归属只决定谁能改，§53.10）：实际 ${JSON.stringify(shopItemAfterOwnEdit.body?.data?.creatorId)}`
  )

  // ---------- ② 店家改 / 停用 / 启用管理员创建的物品：直打接口 → 40302 ----------
  const deniedEdit = await apiProbe(page, `/api/items/${adminMadeItem.itemId}`, 'PUT', {})
  must(
    deniedEdit.status === 403 && deniedEdit.body?.code === 40302,
    `店家改管理员创建的物品必须 403/40302（判序在字段校验之前，空 body 也应先撞归属，§53.3）：实际 ${deniedEdit.status}/${JSON.stringify(deniedEdit.body)}`
  )
  const deniedDisable = await apiProbe(page, `/api/items/${adminMadeItem.itemId}/disable`, 'POST')
  must(
    deniedDisable.status === 403 && deniedDisable.body?.code === 40302,
    `店家停用管理员创建的物品必须 403/40302：实际 ${deniedDisable.status}/${JSON.stringify(deniedDisable.body)}`
  )
  const deniedEnable = await apiProbe(page, `/api/items/${adminMadeItem.itemId}/enable`, 'POST')
  must(
    deniedEnable.status === 403 && deniedEnable.body?.code === 40302,
    `店家启用管理员创建的物品必须 403/40302：实际 ${deniedEnable.status}/${JSON.stringify(deniedEnable.body)}`
  )
  // 被拒的写操作不得改动数据：管理员那件物品仍叫原名、仍启用（第 31 条建完就是启用态）
  const adminItemStill = await apiProbe(page, `/api/items/${adminMadeItem.itemId}`, 'GET')
  must(
    adminItemStill.body?.data?.itemName === B18_ITEMS.weapon.name && adminItemStill.body?.data?.status === 'ENABLED',
    `被 40302 拒掉的写操作不该改动管理员物品：实际 ${JSON.stringify(adminItemStill.body?.data)}`
  )

  // ---------- ③ 管理员改店家的物品：独立 context → 界面编辑 → PUT 200 ----------
  const b48AdminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const b48AdminPage = await b48AdminContext.newPage()
  const b48AdminErrors = []
  b48AdminPage.on('pageerror', (e) => b48AdminErrors.push(e.message))
  const B48_ADMIN_DESC = `批次48管理员改店家物品-${RUN}`
  try {
    await loginOn(b48AdminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
    await b48AdminPage.goto(`${BASE}/items`, { waitUntil: 'domcontentloaded' })
    await b48AdminPage.locator('[data-testid="item-table"]').waitFor({ state: 'visible', timeout: 15000 })
    const shopItemRowForAdmin = b48AdminPage
      .locator('[data-testid="item-table"] .el-table__row')
      .filter({ hasText: B48_SHOP_ITEM.name })
      .first()
    await shopItemRowForAdmin.waitFor({ state: 'visible', timeout: 15000 })
    must(
      (await shopItemRowForAdmin.locator('[data-testid="item-edit"]').count()) === 1,
      '管理员应能维护店家创建的物品（行上要有「编辑」按钮，§53.3）：实际没有'
    )
    const b48AdminGet = b48AdminPage.waitForResponse(
      (r) => r.request().method() === 'GET' && new URL(r.url()).pathname === `/api/items/${shopMadeItem.itemId}`
    )
    await shopItemRowForAdmin.locator('[data-testid="item-edit"]').click()
    const adminEditDialog = b48AdminPage.locator('.el-dialog').filter({ hasText: '编辑物品' }).first()
    await adminEditDialog.waitFor({ state: 'visible', timeout: 15000 })
    await b48AdminGet
    await b48AdminPage.waitForTimeout(300)
    await adminEditDialog.locator('[data-testid="item-desc-input"]').fill(B48_ADMIN_DESC)
    const b48AdminPut = b48AdminPage.waitForResponse(
      (r) => r.request().method() === 'PUT' && new URL(r.url()).pathname === `/api/items/${shopMadeItem.itemId}`
    )
    await adminEditDialog.locator('[data-testid="item-submit"]').click()
    const adminPutResp = await b48AdminPut
    const adminPutBody = await adminPutResp.json()
    must(
      adminPutResp.status() === 200 && adminPutBody?.code === 0,
      `管理员改店家创建的物品应 200（§53.3）：实际 ${adminPutResp.status()}/${JSON.stringify(adminPutBody)}`
    )
    await adminEditDialog.waitFor({ state: 'hidden', timeout: 15000 })
    must(b48AdminErrors.length === 0, `管理员物品页不该有未捕获异常：${b48AdminErrors.join(' | ')}`)
  } finally {
    await b48AdminContext.close()
  }
  const shopItemAfterAdminEdit = await apiProbe(page, `/api/items/${shopMadeItem.itemId}`, 'GET')
  must(
    shopItemAfterAdminEdit.body?.data?.itemDesc === B48_ADMIN_DESC,
    `管理员改店家的物品应落库（itemDesc）：实际 ${JSON.stringify(shopItemAfterAdminEdit.body?.data?.itemDesc)}`
  )
  must(
    shopItemAfterAdminEdit.body?.data?.creatorId === b48ShopUserId,
    `管理员代改也不该把 creatorId 改成管理员（§53.2 / §53.10）：实际 ${JSON.stringify(
      shopItemAfterAdminEdit.body?.data?.creatorId
    )}`
  )

  await page.screenshot({ path: path.join(OUT, '80-item-ownership.png') })
  const shopErrs = pageErrors.slice(shopErrBefore)
  must(shopErrs.length === 0, `物品归属这条链路不该有未捕获异常：${shopErrs.join(' | ')}`)
})

// =====================================================================================
// （契约 §53.4 / §53.5 / §53.7 第 81 条）：店家侧「玩家仓库」页
//
// 判据：① 菜单有入口、能进页；② 名单含同组演示玩家 `demo_player`（接口真值：形状恰好 3 字段、
// 只读、不返回店家 / 管理员）；③ 客户端搜索按昵称 / 登录名过滤（不发请求：过滤后行数就地变化）；
// ④ 行上「仓库」打开 `StaffWarehouseDialog` → 读到容量 → 调容量后读数变化 → 还原原值。
// =====================================================================================
await check('批次48：店家「玩家仓库」页列出本组玩家 → 打开仓库弹窗 → 调容量读数变化 → 还原（§53.4 / §53.5）', async () => {
  await ensureShopSession()
  const errBefore = pageErrors.length

  const shopMenuText = await page.locator('.el-menu').innerText()
  must(
    shopMenuText.includes('玩家仓库'),
    `店家菜单里应有「玩家仓库」入口（§53.5）：实际 ${JSON.stringify(shopMenuText)}`
  )
  await page.getByRole('menuitem', { name: '玩家仓库' }).click()
  await page.waitForURL(/\/player-warehouses$/, { timeout: 15000 })
  await page.locator('[data-testid="shop-player-warehouse-page"]').waitFor({ state: 'visible', timeout: 15000 })
  const b48WarehouseTable = page.locator('[data-testid="shop-warehouse-table"]')
  await b48WarehouseTable.waitFor({ state: 'visible', timeout: 15000 })

  // 接口真值：本组名单（形状 / 只读口径都在这里验，界面只是它的渲染）
  const b48PlayersProbe = await apiProbe(page, '/api/shop/players', 'GET')
  must(
    b48PlayersProbe.status === 200 && b48PlayersProbe.body?.code === 0,
    `GET /api/shop/players 应 200/0：实际 ${b48PlayersProbe.status}/${JSON.stringify(b48PlayersProbe.body)}`
  )
  const b48Players = b48PlayersProbe.body?.data ?? []
  const b48DemoPlayer = b48Players.find((p) => p.loginName === PLAYER_USER)
  must(
    !!b48DemoPlayer?.userId,
    `本组名单应含演示玩家 ${PLAYER_USER}（§53.4 同组口径）：实际 ${JSON.stringify(b48Players.map((p) => p.loginName))}`
  )
  must(
    b48Players.every((p) => {
      const keys = Object.keys(p)
      // 恰好 3 字段（userId / loginName / nickname）：多一个（手机号 / 状态 / 组名）都不行；
      // `nickname` 允许被序列化省略（值为 null 时），但 `userId` / `loginName` 必须在。
      return (
        keys.every((k) => k === 'userId' || k === 'loginName' || k === 'nickname') &&
        keys.includes('userId') &&
        keys.includes('loginName')
      )
    }),
    `名单项形状必须恰好 3 字段（userId / loginName / nickname，不返回手机号 / 状态 / 组名）：实际 ${JSON.stringify(
      b48Players[0]
    )}`
  )
  must(
    !b48Players.some((p) => p.loginName === E2E_ADMIN_USER),
    `名单不该含管理员（只返回 PLAYER 账号）：实际 ${JSON.stringify(b48Players.map((p) => p.loginName))}`
  )

  // 客户端过滤：按登录名过滤到 demo_player 一行（这一行同时也是后面「仓库」按钮的定位范围）
  // `el-input` 的 `data-testid` 落在**它内部的 `<input>`** 上（Element Plus 把 $attrs 绑给 input），
  // 与既有 `item-name-input` 同一写法：直接对 testid 元素 fill，不再套 ` input`。
  const b48Search = page.locator('[data-testid="shop-warehouse-search"]')
  const b48Rows = () => b48WarehouseTable.locator('.el-table__row')
  // 先等名单渲染出行（否则「过滤后 0 行」的判据会被"本来就没渲染"误判成通过）
  await page.waitForFunction(
    () => document.querySelectorAll('[data-testid="shop-warehouse-table"] .el-table__row').length > 0,
    null,
    { timeout: 15000 }
  )
  const b48RowsBefore = await b48Rows().count()
  await b48Search.fill(PLAYER_USER)
  // ⚠️ 页面的搜索是 `nickname.includes(kw) || loginName.includes(kw)`（子串匹配）。
  // 此后多了 `demo_player2`，它会一起被 `demo_player` 命中 → 「过滤后恰好 1 行」这个
  // 断言不再成立（2 行）。改成按**登录名列精确等于**锚定：既不再依赖行数，也仍然证明「搜到了这个人」。
  await page.waitForFunction(
    (login) => {
      const cells = Array.from(
        document.querySelectorAll(
          '[data-testid="shop-warehouse-table"] [data-testid="shop-warehouse-row-login"]'
        )
      )
      return cells.some((c) => (c.textContent ?? '').trim() === login)
    },
    PLAYER_USER,
    { timeout: 15000 }
  )
  const b48DemoPlayerRow = b48Rows()
    .filter({
      has: page.locator('[data-testid="shop-warehouse-row-login"]', {
        hasText: new RegExp(`^${PLAYER_USER}$`)
      })
    })
    .first()
  must(
    (await b48DemoPlayerRow.locator('[data-testid="shop-warehouse-row-open"]').count()) === 1,
    `演示玩家 ${PLAYER_USER} 行上应有「仓库」按钮（§53.5）`
  )

  // 「仓库」弹窗：读容量 → 调容量（±1）→ 还原，三步都断言读数真的变了
  await b48DemoPlayerRow.locator('[data-testid="shop-warehouse-row-open"]').click()
  const b48WarehouseDialog = page.locator('[data-testid="staff-warehouse-dialog"]')
  await b48WarehouseDialog.waitFor({ state: 'visible', timeout: 15000 })
  const b48CapText = b48WarehouseDialog.locator('[data-testid="staff-warehouse-capacity"]')
  await b48CapText.waitFor({ state: 'visible', timeout: 15000 })
  const b48CapNow = async () => ((await b48CapText.innerText()) ?? '').trim()
  const b48Original = Number(await b48CapNow())
  must(
    Number.isInteger(b48Original) && b48Original >= 0 && b48Original <= 999,
    `弹窗读到的容量应是 0~999 的整数：实际「${await b48CapNow()}」`
  )
  // ±1 方向要避开 0~999 的边界；还原值就是刚读到的原值
  const b48Target = b48Original < 999 ? b48Original + 1 : b48Original - 1

  const b48AdjustTo = async (value) => {
    const capInput = b48WarehouseDialog.locator('[data-testid="staff-warehouse-capacity-input"] input')
    await typeInto(capInput, String(value))
    // 与第 43 条同一条理由：`el-input-number` 的 change 提交在 blur 上，先失焦再点保存，
    // 否则可能拿**旧值**发请求，判据就变成假红（这条链路点的是"保存容量"，不是"输入框回显"）。
    await capInput.press('Tab')
    const putPromise = page.waitForResponse(
      (r) =>
        r.request().method() === 'PUT' &&
        new URL(r.url()).pathname === `/api/warehouse/${b48DemoPlayer.userId}/capacity`
    )
    await b48WarehouseDialog.locator('[data-testid="staff-warehouse-capacity-submit"]').click()
    const resp = await putPromise
    must(
      resp.status() === 200,
      `调容量到 ${value} 应 200（§31.3）：实际 ${resp.status()}/${JSON.stringify(await resp.json())}`
    )
    await page.waitForFunction(
      (expected) =>
        (document.querySelector('[data-testid="staff-warehouse-capacity"]')?.textContent ?? '').trim() === expected,
      String(value),
      { timeout: 15000 }
    )
    must(
      (await b48CapNow()) === String(value),
      `调容量后弹窗读数应变成 ${value}：实际「${await b48CapNow()}」`
    )
  }

  await b48AdjustTo(b48Target)
  must(
    (await b48CapNow()) === String(b48Target),
    `调容量后读数应变化（${b48Original} → ${b48Target}）：实际「${await b48CapNow()}」`
  )
  // 还原原值（冒烟要可重复运行：不把演示玩家的容量改走）
  await b48AdjustTo(b48Original)
  must(
    (await b48CapNow()) === String(b48Original),
    `容量应还原成原值 ${b48Original}：实际「${await b48CapNow()}」`
  )
  // `name: '关闭'` 必须 `exact: true`：`el-dialog` 右上角 X 的 aria-label 是「关闭此对话框」，
  // 不加 exact 时 getByRole 会同时命中 X 与页脚「关闭」→ strict mode violation（Lead 实测第 81 条红）。
  await b48WarehouseDialog.getByRole('button', { name: '关闭', exact: true }).click()
  await b48WarehouseDialog.waitFor({ state: 'hidden', timeout: 15000 })

  // 反向过滤：不存在的关键字 → 0 行（证明过滤真的在跑，不是只有正向那一次碰巧只剩一行）
  await b48Search.fill(`批次48无此玩家-${RUN}`)
  await page.waitForFunction(
    () => document.querySelectorAll('[data-testid="shop-warehouse-table"] .el-table__row').length === 0,
    null,
    { timeout: 15000 }
  )
  // 清空 → 行数恢复
  await b48Search.fill('')
  await page.waitForFunction(
    (n) => document.querySelectorAll('[data-testid="shop-warehouse-table"] .el-table__row').length === n,
    b48RowsBefore,
    { timeout: 15000 }
  )

  await page.screenshot({ path: path.join(OUT, '81-shop-player-warehouse.png') })
  const errs = pageErrors.slice(errBefore)
  must(errs.length === 0, `玩家仓库页这条链路不该有未捕获异常：${errs.join(' | ')}`)
})

// =====================================================================================
// （契约 §53.6 / §53.7 第 82 条）：演示库「在途战役」
//
// 判据：① `demo_shop` 的战役列表里有「迷雾灯塔·在途团」且状态「进行中」；
// ② 进详情 → 「场次」页签里既有已结束、也有已开始未结束（界面用「进行中」标签区分，§14.4）；
// ③ 战斗页有 1 场「进行中」战斗（接口真值 + 界面行文本各验一次）。
//
// 演示种子由 `DemoDataSeeder` 保证（幂等键 = 战役名，§53.6）；本条的失败信息要能直接区分
// 「种子没建」与「界面没显示」：先读接口真值，再对界面断言。
// =====================================================================================
await check('批次48：演示在途战役「迷雾灯塔·在途团」进行中 → 场次有已开始 → 战斗 1 场进行中（§53.6）', async () => {
  await ensureShopSession()
  const errBefore = pageErrors.length

  // ---------- ① 战役列表：行在、状态「进行中」 ----------
  await page.goto(`${BASE}/campaigns`, { waitUntil: 'domcontentloaded' })
  const b48CampaignRow = page.locator('.el-table__row').filter({ hasText: B48_DEMO_CAMPAIGN_NAME }).first()
  await b48CampaignRow.waitFor({ state: 'visible', timeout: 15000 })
  const b48CampaignRowText = (await b48CampaignRow.innerText()).replace(/\s+/g, ' ')
  must(
    b48CampaignRowText.includes('进行中'),
    `演示战役「${B48_DEMO_CAMPAIGN_NAME}」状态应为「进行中」（CAMPAIGN_STATUS.ONGOING）：实际行文本 ${JSON.stringify(
      b48CampaignRowText
    )}`
  )

  // （§54.10）：状态 / 场次页签在**管理页**；`/campaigns/{id}` 已是战役桌面
  await b48CampaignRow.locator('[data-testid="campaign-manage-button"]').first().click()
  await page.waitForURL(/\/campaigns\/[^/]+\/manage$/, { timeout: 15000 })
  const b48CampaignId = new URL(page.url()).pathname.split('/')[2]
  must(!!b48CampaignId, `没从管理页 URL 拿到 campaignId：${page.url()}`)
  await page.waitForSelector('.el-descriptions', { timeout: 15000 })

  // 接口真值：状态 ONGOING（演示种子 §53.6 第 1 行）
  const b48CampaignProbe = await apiProbe(page, `/api/campaigns/${b48CampaignId}`, 'GET')
  must(
    b48CampaignProbe.body?.data?.status === 'ONGOING',
    `演示战役接口状态应为 ONGOING：实际 ${JSON.stringify(b48CampaignProbe.body?.data?.status)}`
  )
  // 详情页的 `el-descriptions` 是 `v-if="campaign"`：等它渲染出来再读「状态」那一行
  await page.locator('.el-descriptions').first().waitFor({ state: 'visible', timeout: 15000 })
  const b48ShownStatus = (await descriptionsValue(page, '状态')) ?? ''
  must(
    b48ShownStatus === '进行中',
    `战役详情「状态」应显示「进行中」：实际「${b48ShownStatus}」`
  )

  // ---------- ② 场次页签：1 场已结束 + 1 场已开始未结束 + 1 场计划中 ----------
  const b48SessionsProbe = await apiProbe(page, `/api/campaigns/${b48CampaignId}/sessions`, 'GET')
  must(
    b48SessionsProbe.status === 200 && b48SessionsProbe.body?.code === 0,
    `读场次失败：${b48SessionsProbe.status}/${JSON.stringify(b48SessionsProbe.body)}`
  )
  const b48Sessions = b48SessionsProbe.body?.data ?? []
  const b48Finished = b48Sessions.filter((s) => s.status === 'FINISHED')
  const b48StartedOpen = b48Sessions.filter((s) => s.status === 'PLANNED' && s.actualStartAt && !s.actualEndAt)
  const b48Planned = b48Sessions.filter((s) => s.status === 'PLANNED' && !s.actualStartAt)
  must(
    b48Sessions.length === 3 && b48Finished.length === 1 && b48StartedOpen.length === 1 && b48Planned.length === 1,
    `演示战役应有 3 场（1 已结束 / 1 已开始未结束 / 1 计划中，§53.6）：实际 ${JSON.stringify(
      b48Sessions.map((s) => ({ no: s.sessionNo, status: s.status, start: s.actualStartAt, end: s.actualEndAt }))
    )}`
  )
  await page.getByRole('tab', { name: '场次' }).click()
  const b48SessionRows = page.locator('[role="tabpanel"]:visible .el-table__row')
  await b48SessionRows.first().waitFor({ state: 'visible', timeout: 15000 })
  const b48SessionTexts = (await b48SessionRows.allInnerTexts()).map((t) => t.replace(/\s+/g, ' '))
  must(
    b48SessionTexts.some((t) => t.includes('已结束')),
    `「场次」页签应有 1 行状态「已结束」：实际 ${JSON.stringify(b48SessionTexts)}`
  )
  must(
    b48SessionTexts.some((t) => t.includes('进行中')),
    `「场次」页签应有已开始场次（状态仍是「计划中」+「进行中」标签，§14.4）：实际 ${JSON.stringify(b48SessionTexts)}`
  )

  // ---------- ③ 桌面主持区：1 场「进行中」战斗 ----------
  await b52OpenHostPanel(b48CampaignId)
  const b48BattleTable = page.locator('[data-testid="board-host-table"]')
  await b48BattleTable.waitFor({ state: 'visible', timeout: 15000 })
  const b48BattleRows = b48BattleTable.locator('.el-table__row')
  await b48BattleRows.first().waitFor({ state: 'visible', timeout: 15000 })
  const b48BattleTexts = (await b48BattleRows.allInnerTexts()).map((t) => t.replace(/\s+/g, ' '))
  must(
    b48BattleTexts.some((t) => t.includes('进行中')),
    `战斗列表应有 1 行状态「进行中」（BATTLE_STATUS.ONGOING，§53.6）：实际 ${JSON.stringify(b48BattleTexts)}`
  )
  const b48BattlesProbe = await apiProbe(page, `/api/campaigns/${b48CampaignId}/battles`, 'GET')
  const b48OngoingBattles = (b48BattlesProbe.body?.data ?? []).filter((b) => b.status === 'ONGOING')
  must(
    b48BattlesProbe.status === 200 && b48OngoingBattles.length === 1,
    `演示战役应恰好 1 场 ONGOING 战斗（§53.6）：实际 ${JSON.stringify(
      (b48BattlesProbe.body?.data ?? []).map((b) => b.status)
    )}`
  )

  await page.screenshot({ path: path.join(OUT, '82-demo-ongoing-campaign.png') })
  const errs = pageErrors.slice(errBefore)
  must(errs.length === 0, `演示在途战役这条链路不该有未捕获异常：${errs.join(' | ')}`)
})

// =====================================================================================
// （契约 §54）：第 83 / 84 / 85 条
//
// 83（战役桌面渲染）：/campaigns/{id} 就是战役桌面 —— 2.5D 等距 canvas 画出来、行列数与
//   /board 接口一致、棋子数 = 接口里「有位置的角色」数、图例在、无未捕获异常。
// 84（回合条）：顶部条给出「第 N 回合 · 轮到谁」，与 /board 的 battle.roundNo /
//   currentActorParticipantId 一致；行动流水 GET /battles/{id}/actions 可读（每项带 sayText）。
// 85（可达格 + 对话/行动记录）：点「移动」→ 可达格数与画布一致、体力读得到时必须 > 0；
//   点「对话」发一次 SAY → 底部行动记录出现这句台词（§54.6）。
//
// ⚠️ 三条都跑在**演示在途战役**上（幂等键 §53.6）：它自带 1 场进行中战斗 + 2 张有位置的卡
//   （demo-board 补位）。**不新建战役 / 战斗**——第 82 条断言该战役恰好 1 场 ONGOING 战斗，
//   在这里再造一场会让它变红（同一条链路两个真源就一定会互相拆台）。
// =====================================================================================

/** 读战役桌面聚合（服务端真值；三条判据共用）。 */
async function b49Board(campaignId) {
  const resp = await apiProbe(page, `/api/campaigns/${campaignId}/board`, 'GET')
  must(
    resp.status === 200 && resp.body?.code === 0,
    `读战役桌面聚合失败（GET /api/campaigns/{id}/board，§54.5）：${resp.status}/${JSON.stringify(resp.body)}`
  )
  return resp.body.data
}

/** 从战役列表点「详情」进演示战役的**桌面**（`/campaigns/{id}`），返回 campaignId。 */
async function b49OpenDemoBoard() {
  await page.goto(`${BASE}/campaigns`, { waitUntil: 'domcontentloaded' })
  const row = page.locator('.el-table__row').filter({ hasText: B48_DEMO_CAMPAIGN_NAME }).first()
  await row.waitFor({ state: 'visible', timeout: 15000 })
  await row.locator('button', { hasText: '详情' }).first().click()
  await page.waitForURL(/\/campaigns\/[^/]+$/, { timeout: 15000 })
  await page.locator('[data-testid="campaign-workbench"]').waitFor({ state: 'visible', timeout: 20000 })
  return new URL(page.url()).pathname.split('/')[2]
}

/**
 * 画布暴露的几何 / 计数（`data-*`，批次 49 给冒烟用的只读标尺）。
 *
 * `painted` 是「真的画了东西」的证据：**按画布自己公布的等距投影参数**算出 (0,0) 格菱形中心，
 * 取那一点的后备像素——既要不透明、也不能还是画布底色。
 *
 * 为什么不用「画布正中间那一像素」：那一点落在哪个菱形上取决于图的行列比（200×200 与 6×8
 * 完全落在不同位置），按公式取格心才是确定的（`screenX = originX + (col - row) * halfW`）。
 *
 * ⚠️ **此后起是渲染器无关的**：默认渲染器是 3D（`[data-testid="campaign-board-3d"]`），
 * 无 WebGL2 才回退 2D（`[data-testid="campaign-board-canvas"]`）。两个渲染器都公布同一组
 * `data-row-count` / `data-col-count` / `data-token-count` / `data-reachable-count`，
 * 所以这里**先找 3D、找不到再找 2D**，调用方不需要知道当前用的是哪个。
 * `painted` 只对 2D 有意义（它读的是 2D 画布的后备像素；3D 的 WebGL 画布读不到 `getImageData`）。
 */
async function b49CanvasStats(target) {
  return target.evaluate(() => {
    const three = document.querySelector('[data-testid="campaign-board-3d"]')
    const two = document.querySelector('[data-testid="campaign-board-canvas"]')
    const canvas = three || two
    if (!canvas) {
      return null
    }
    const is3d = canvas === three
    const halfW = Number(canvas.dataset.halfW)
    const halfH = Number(canvas.dataset.halfH)
    const originX = Number(canvas.dataset.originX)
    const originY = Number(canvas.dataset.originY)
    const logicalW = Number(canvas.dataset.logicalWidth)
    const logicalH = Number(canvas.dataset.logicalHeight)
    const ctx = canvas.getContext('2d')
    let painted = false
    let sampled = null
    if (!is3d && ctx && canvas.width > 0 && canvas.height > 0 && logicalW > 0 && logicalH > 0) {
      // 逻辑坐标（与组件 centerOf 同一公式）→ 后备像素
      const centerX = originX + (0 - 0) * halfW
      const centerY = originY + (0 + 0) * halfH + halfH
      const px = Math.min(canvas.width - 1, Math.max(0, Math.round((centerX * canvas.width) / logicalW)))
      const py = Math.min(canvas.height - 1, Math.max(0, Math.round((centerY * canvas.height) / logicalH)))
      const data = ctx.getImageData(px, py, 1, 1).data
      // 画布底色是 #f4f6fa（组件里的 CANVAS_BG）；地面 / 高亮 / 描边都不该是它
      painted = data[3] > 0 && !(data[0] === 244 && data[1] === 246 && data[2] === 250)
      sampled = { px, py, rgba: [data[0], data[1], data[2], data[3]] }
    }
    return {
      renderer: is3d ? '3d' : '2d',
      rows: Number(canvas.dataset.rowCount),
      cols: Number(canvas.dataset.colCount),
      halfW,
      halfH,
      tokens: Number(canvas.dataset.tokenCount),
      reachable: Number(canvas.dataset.reachableCount),
      scale: Number(canvas.dataset.scale),
      width: canvas.width,
      height: canvas.height,
      sampled,
      painted
    }
  })
}

// ---------- 第 83 条（§54.10：战役桌面 = 2.5D 等距 canvas + 全部角色棋子） ----------
// ---------- 第 86 条（§55.2 / §55.3：一回合多动作 + 结束回合才换人） ----------
await check('批次50：一回合可做多个动作，「结束回合」才把回合交给下一位（§55.2 / §55.3）', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  const campaignId = await b49OpenDemoBoard()
  const boardView = await b49Board(campaignId)
  must(
    !!boardView.battle?.battleId,
    `演示战役应有进行中的战斗（§53.6）：实际 ${JSON.stringify(boardView.battle)}`
  )
  const battleId = boardView.battle.battleId
  const currentActor = boardView.battle.currentActorParticipantId
  must(
    !!currentActor,
    `当前行动者应可算出来（§54.3 / §55.2）：实际 ${JSON.stringify(boardView.battle)}`
  )
  const actorCc = (boardView.battle.participants ?? []).find((p) => p.participantId === currentActor)
  must(!!actorCc, `当前行动者应在参战名单里：${JSON.stringify(boardView.battle.participants)}`)

  // ⚠️ **当前行动者可能是玩家的卡**（§55.4）：
  //   演示战斗是「店家的 NPC 卡 + 玩家的卡」两张（§53.6），而这条判据会**结束回合**——
  //   回合交到玩家卡后**跨冒烟轮次残留**（演示库不重置），下一轮再跑这条时当前行动者
  //   就是玩家的卡。店家直接操作它 → 40302（§55.4）。
  //   所以：当前行动者是玩家卡时**显式代打**（hosting: true，§55.5）。
  //   这顺带把「代打在多动作场景下同样生效」也验了（每一步都带同一个标记）。
  const actorChar = (boardView.characters ?? []).find(
    (c) => c.campaignCharacterId === actorCc.campaignCharacterId
  )
  const actorIsPlayerCard = (actorChar?.characterKind ?? actorCc.characterKind ?? '') === 'PLAYER'
  const hosting = actorIsPlayerCard ? { hosting: true } : {}

  // ① 同一个角色连做两次动作都该成功（回合号不变）
  const sayPath = `/api/battles/${battleId}/actions`
  const first = await apiProbe(page, sayPath, 'POST', {
    actionType: 'SAY',
    actorCampaignCharacterId: actorCc.campaignCharacterId,
    sayText: `批次50冒烟第一句-${RUN}`,
    ...hosting
  })
  must(
    first.status === 200 && first.body?.code === 0,
    `同一角色一回合的第一个动作应成功：${first.status}/${JSON.stringify(first.body)}`
  )
  const second = await apiProbe(page, sayPath, 'POST', {
    actionType: 'SAY',
    actorCampaignCharacterId: actorCc.campaignCharacterId,
    sayText: `批次50冒烟第二句-${RUN}`,
    ...hosting
  })
  must(
    second.status === 200 && second.body?.code === 0,
    `同一角色一回合的第二个动作也应成功（§55.2）：${second.status}/${JSON.stringify(second.body)}`
  )

  // ② 回合号没变（动作不推进回合）
  const afterTwo = await b49Board(campaignId)
  must(
    Number(afterTwo.battle.roundNo) === Number(boardView.battle.roundNo),
    `两个动作后回合号不应变（§55.2）：之前 ${boardView.battle.roundNo}，之后 ${afterTwo.battle.roundNo}`
  )
  must(
    afterTwo.battle.currentActorParticipantId === currentActor,
    `没点「结束回合」时当前行动者不该变：之前 ${currentActor}，之后 ${afterTwo.battle.currentActorParticipantId}`
  )

  // ③ 「结束回合」之后才轮到下一位
  const endTurn = await apiProbe(page, sayPath, 'POST', {
    actionType: 'END_TURN',
    actorCampaignCharacterId: actorCc.campaignCharacterId,
    ...hosting
  })
  must(
    endTurn.status === 200 && endTurn.body?.code === 0,
    `结束回合应成功：${endTurn.status}/${JSON.stringify(endTurn.body)}`
  )
  const afterEnd = await b49Board(campaignId)
  must(
    afterEnd.battle.currentActorParticipantId !== currentActor,
    `结束回合后应轮到下一位：还是 ${afterEnd.battle.currentActorParticipantId}`
  )

  // ④ 界面上有「结束回合」按钮与本回合计数
  await page.reload({ waitUntil: 'domcontentloaded' })
  await page.locator('[data-testid="campaign-workbench"]').waitFor({ state: 'visible', timeout: 20000 })
  // 批次 61 夹具修：`reload` 后只等 `campaign-workbench` 到可见就立刻 `count` 有竞态——
  // 容器先渲染、board 数据后到，行动面板里的按钮还没挂上，偶发「找不到结束回合」。
  // 改成先等按钮真正可见（超时才是真缺陷），再断言存在；文案与判据语义不变。
  await page
    .locator('[data-testid="board-end-turn"]')
    .waitFor({ state: 'visible', timeout: 20000 })
    .catch(() => undefined)
  must(
    await page.locator('[data-testid="board-end-turn"]').count() > 0,
    '行动面板应有「结束回合」按钮（[data-testid="board-end-turn"]）'
  )
  await page
    .locator('[data-testid="board-turn-info"]')
    .waitFor({ state: 'visible', timeout: 10000 })
    .catch(() => undefined)
  must(
    await page.locator('[data-testid="board-turn-info"]').count() > 0,
    '行动面板应显示回合号与本回合行动次数（[data-testid="board-turn-info"]）'
  )

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `多动作 / 结束回合这条链路不该有未捕获异常：${errs.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '86-multi-action-end-turn.png') })
})

// ---------- 第 87 条（§55.4 / §55.5：店家不能操作玩家卡，代打要显式 + 留痕） ----------
await check('批次50：店家不能直接操作玩家的卡（40302），代打必须显式声明并留审计（§55.4 / §55.5）', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  const campaignId = await b49OpenDemoBoard()
  const boardView = await b49Board(campaignId)
  must(
    !!boardView.battle?.battleId,
    `演示战役应有进行中的战斗：${JSON.stringify(boardView.battle)}`
  )
  const battleId = boardView.battle.battleId
  const participants = boardView.battle.participants ?? []
  const currentActor = boardView.battle.currentActorParticipantId
  const actor = participants.find((p) => p.participantId === currentActor)
  const playerCard = participants.find((p) => p.characterKind === 'PLAYER')
  must(!!actor && !!playerCard, `演示战斗应有当前行动者与一张玩家卡：${JSON.stringify(participants)}`)

  // ---------- ⓪ 夹具：把回合推到**玩家的卡**上（§55.2 结束回合 / §55.4 店家操作自己的 NPC 卡）----------
  //
  // 下面 ①②③ 三条都只有在「当前行动者 = 玩家的卡」时才走得到：否则后端先判 40948
  // （还没轮到它），`40302` 与「代打放行」都测不到。演示库不重置，回合停在哪取决于上一轮冒烟，
  // 所以这里**显式推**：店家对自己的 NPC 卡发「结束回合」是合法动作（§55.4 第 2 条），
  // 推到玩家卡为止。最多推 participants.length + 1 次，防止夹具自身死循环。
  const actionPath = `/api/battles/${battleId}/actions`
  let guard = 0
  let current = currentActor
  while (current !== playerCard.participantId && guard++ < participants.length + 1) {
    const currentRow = participants.find((p) => p.participantId === current)
    must(
      !!currentRow,
      `推回合时当前行动者应在参战名单里：${JSON.stringify({ current, participants })}`
    )
    must(currentRow.characterKind !== 'PLAYER',
      '推回合的夹具只对店家的 NPC 卡发「结束回合」（玩家的卡要显式代打，§55.4）：' +
        `现在当前行动者是玩家卡 ${currentRow.characterName ?? currentRow.campaignCharacterId}`)
    const pushed = await apiProbe(page, actionPath, 'POST', {
      actionType: 'END_TURN',
      actorCampaignCharacterId: currentRow.campaignCharacterId
    })
    must(
      pushed.status === 200 && pushed.body?.code === 0,
      `店家对自己 NPC 卡发「结束回合」应成功（§55.4）：${pushed.status}/${JSON.stringify(pushed.body)}`
    )
    const after = await b49Board(campaignId)
    current = after.battle?.currentActorParticipantId ?? null
    must(!!current, `结束回合后应仍有当前行动者（§55.2）：${JSON.stringify(after.battle)}`)
  }
  must(
    current === playerCard.participantId,
    `夹具应把回合推到玩家的卡上（${playerCard.campaignCharacterId}）：实际当前 ${current}`
  )

  // ① 店家直接操作**玩家的卡** → 40302（§55.4 收紧）
  const direct = await apiProbe(page, `/api/battles/${battleId}/actions`, 'POST', {
    actionType: 'SAY',
    actorCampaignCharacterId: playerCard.campaignCharacterId,
    sayText: '店家不该能直接操作玩家卡'
  })
  must(
    direct.status === 403 && direct.body?.code === 40302,
    `店家直接操作玩家卡应被拒 403/40302（§55.4）：实际 ${direct.status}/${JSON.stringify(direct.body)}`
  )

  // ② 显式代打（hosting: true）→ 放行
  const hosted = await apiProbe(page, `/api/battles/${battleId}/actions`, 'POST', {
    actionType: 'SAY',
    actorCampaignCharacterId: playerCard.campaignCharacterId,
    sayText: `批次50代打台词-${RUN}`,
    hosting: true
  })
  must(
    hosted.status === 200 && hosted.body?.code === 0,
    `显式代打应放行（§55.5）：${hosted.status}/${JSON.stringify(hosted.body)}`
  )

  // ③ 代打写了审计日志（用接口读不到，只能靠「代打后行为流水里多一条」间接验）
  const actions = await apiProbe(page, `/api/campaigns/${campaignId}/actions`, 'GET')
  must(
    actions.status === 200 && Array.isArray(actions.body?.data),
    `行动流水应可读：${actions.status}/${JSON.stringify(actions.body)}`
  )
  const said = actions.body.data.filter((a) => a.actionType === 'SAY')
  must(
    said.some((a) => (a.sayText ?? '').includes(`批次50代打台词-${RUN}`)),
    `代打的台词应出现在行动流水里：${JSON.stringify(said.map((a) => a.sayText))}`
  )

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `代打这条链路不该有未捕获异常：${errs.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '87-hosting-permission.png') })
})

await check('批次51：战役桌面 3D 渲染——/campaigns/{id} 出 3D canvas（无 WebGL2 时回退 2D），行列/棋子数与 /board 一致（§54.5 / §56.2）', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  const b49CampaignId = await b49OpenDemoBoard()
  const boardView = await b49Board(b49CampaignId)

  // ① 顶部条：战役名来自聚合响应（不是前端猜的）
  const shownName = (await page.locator('[data-testid="board-campaign-name"]').innerText()).trim()
  must(shownName.includes(B48_DEMO_CAMPAIGN_NAME), `桌面顶部应显示战役名「${B48_DEMO_CAMPAIGN_NAME}」：实际「${shownName}」`)

  // ② 地图：这一章必须有图，否则桌面走的是「这一节还没有地图」空态（§54.10 末条）
  must(
    !!boardView.mapId && Number(boardView.rowCount) > 0 && Number(boardView.colCount) > 0,
    `演示战役的最新进度章节应有地图（§54.5）：实际 mapId=${JSON.stringify(boardView.mapId)}、` +
      `rowCount=${boardView.rowCount}、colCount=${boardView.colCount}`
  )

  // ③ 渲染器：（§56.2）默认 3D；本机没有 WebGL2 时组件自动回退 2D。两条分支都要过。
  const threeCanvas = page.locator('[data-testid="campaign-board-3d"]')
  const twoCanvas = page.locator('[data-testid="campaign-board-canvas"]')
  await threeCanvas.or(twoCanvas).first().waitFor({ state: 'visible', timeout: 20000 })
  const used3d = await threeCanvas.isVisible().catch(() => false)
  const fallbackShown = await page.locator('[data-testid="board-3d-fallback"]').isVisible().catch(() => false)
  must(
    used3d !== fallbackShown,
    `3D 与「已回退 2D」提示不该同时出现：3D 可见=${used3d}，回退提示=${fallbackShown}`
  )

  // ④ 棋子：**接口里「有位置的角色」全部画出来**（用户口径：NPC 与玩家角色都在图上）
  const positioned = (boardView.characters ?? []).filter((c) => c.rowNo !== null && c.colNo !== null)
  must(
    positioned.length >= 2,
    `演示战役应有 ≥ 2 张已放位的角色卡（批次 49 demo-board 补位）：实际 ${JSON.stringify(
      (boardView.characters ?? []).map((c) => ({ name: c.characterName, row: c.rowNo, col: c.colNo }))
    )}`
  )

  if (used3d) {
    const box = await threeCanvas.boundingBox()
    must(!!box && box.width > 50 && box.height > 50, `3D 画布应有非零尺寸：实际 ${JSON.stringify(box)}`)
    const attrs = await threeCanvas.evaluate((el) => ({
      rowCount: el.getAttribute('data-row-count'),
      colCount: el.getAttribute('data-col-count'),
      tokenCount: el.getAttribute('data-token-count')
    }))
    must(
      Number(attrs.rowCount) === Number(boardView.rowCount) &&
        Number(attrs.colCount) === Number(boardView.colCount),
      `3D 画布行列应与 /board 一致：接口 ${boardView.rowCount}×${boardView.colCount}，画布 ${attrs.rowCount}×${attrs.colCount}`
    )
    must(
      Number(attrs.tokenCount) === positioned.length,
      `3D 画布棋子数应等于「有位置的角色」数：接口 ${positioned.length} 张，画布 ${attrs.tokenCount} 枚`
    )
  } else {
    const stats = await b49CanvasStats(page)
    must(!!stats, '找不到 2D 回退画布（[data-testid="campaign-board-canvas"]）')
    must(stats.renderer === '2d', `回退分支应读到 2D 画布：实际 ${stats.renderer}`)
    must(
      stats.rows === Number(boardView.rowCount) && stats.cols === Number(boardView.colCount),
      `2D 回退画布行列应与 /board 一致：接口 ${boardView.rowCount}×${boardView.colCount}，画布 ${stats.rows}×${stats.cols}`
    )
    must(
      stats.halfW >= 4 && stats.width > 0 && stats.height > 0,
      `2D 回退画布应有有效尺寸：实际 ${JSON.stringify(stats)}`
    )
    must(
      stats.painted,
      `2D 回退地图没有真的画出来：(0,0) 格菱形中心仍是画布底色（采样 ${JSON.stringify(stats.sampled)})`
    )
    must(
      stats.tokens === positioned.length,
      `2D 回退画布棋子数应等于「有位置的角色」数：接口 ${positioned.length} 张，画布 ${stats.tokens} 枚`
    )
  }

  // ⑤ 图例在（画布是 canvas，逐格可读性靠图例说明）
  must(
    await page.locator('[data-testid="campaign-board-legend"]').isVisible(),
    '战役桌面应有图例（[data-testid="campaign-board-legend"]）'
  )

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `战役桌面渲染不该有未捕获异常：${errs.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '83-campaign-board.png') })
})

// ---------- 第 84 条（§54.3 / §54.4：回合条 + 行动流水读口） ----------
await check('批次49：回合条给出「第 N 回合 · 轮到谁」且与 /board 一致，行动流水 GET /campaigns/{id}/actions 可读（§54.3 / §54.4 / §57.6）', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  const b49CampaignId = await b49OpenDemoBoard()
  const boardView = await b49Board(b49CampaignId)
  must(!!boardView.battle, `演示战役应有 1 场进行中战斗（§53.6 演示种子）；${B48_DEMO_CAMPAIGN_NAME} 现在没有进行中战斗`)

  // ① 回合条：第 N 回合（§57.6：回合真源在战役层，读 board.roundNo，不能是占位「—」）
  const boardRoundNo = boardView.roundNo ?? boardView.battle.roundNo
  const roundText = (await page.locator('[data-testid="board-round-text"]').innerText()).replace(/\s+/g, ' ').trim()
  must(
    roundText.includes(`第 ${boardRoundNo} 回合`),
    `回合条应显示「第 ${boardRoundNo} 回合」：实际「${roundText}」`
  )

  // ② 轮到谁（§57.6：`currentActorCampaignCharacterId`；战斗内视图字段保留作兼容）
  const campaignActorId = boardView.currentActorCampaignCharacterId ?? null
  const actorId = campaignActorId ?? boardView.battle.currentActorParticipantId
  if (actorId) {
    const actor = campaignActorId
      ? (boardView.battle.participants ?? []).find((p) => p.campaignCharacterId === campaignActorId)
      : (boardView.battle.participants ?? []).find((p) => p.participantId === actorId)
    must(
      !!actor,
      `当前行动者 ${actorId} 应在参战者列表里（§54.5）：实际 ${JSON.stringify(
        (boardView.battle.participants ?? []).map((p) => p.participantId)
      )}`
    )
    const actorName = actor.characterName ?? actor.campaignCharacterId
    must(roundText.includes('轮到'), `有当前行动者时回合条应写「轮到：…」：实际「${roundText}」`)
    must(roundText.includes(actorName), `回合条里的行动者应是「${actorName}」：实际「${roundText}」`)
    const actorTag = (await page.locator('[data-testid="board-current-actor"]').innerText()).replace(/\s+/g, ' ')
    must(actorTag.includes(actorName), `「当前行动者」标签应是「${actorName}」：实际「${actorTag}」`)
    // 面板顶部也要指出操作的是谁（否则多角色战役里容易点错人）
    const panelActor = (await page.locator('[data-testid="board-panel-actor"]').innerText()).trim()
    must(panelActor.includes(actorName), `行动面板应显示当前行动者「${actorName}」：实际「${panelActor}」`)
  } else {
    // 先手未结算 / 全员已行动：界面必须明说原因，不能空着
    must(
      /未结算|已全部行动|未轮到/.test(roundText),
      `没有当前行动者时回合条要说明原因（先手未结算 / 已全部行动）：实际「${roundText}」`
    )
  }

  // ③ 行动流水读口（§57.4：已从 `/battles/{id}/actions` 迁到战役层）：可见者能读、形状是数组、每项带 sayText
  const actionsPath = `/api/campaigns/${b49CampaignId}/actions`
  const actionsResp = await apiProbe(page, actionsPath, 'GET')
  must(
    actionsResp.status === 200 && actionsResp.body?.code === 0,
    `读行动流水失败（${actionsPath}）：${actionsResp.status}/${JSON.stringify(actionsResp.body)}`
  )
  const actions = actionsResp.body.data ?? []
  must(Array.isArray(actions), `行动流水应是数组（BattleActionView[]）：实际 ${JSON.stringify(actions)}`)
  for (const a of actions) {
    must(
      Object.prototype.hasOwnProperty.call(a, 'sayText'),
      `每条行动都应带 sayText 字段（§54.6：非 SAY 为 null）：实际 ${JSON.stringify(a)}`
    )
  }
  // 页面底部行动记录条数与接口一致（同一真源）
  const countText = (await page.locator('[data-testid="board-action-count"]').innerText()).trim()
  must(
    countText.startsWith(String(actions.length)),
    `行动记录条数应与接口一致（${actions.length} 条）：实际「${countText}」`
  )

  // ④ 「轮到我」强提示（交付期，Lead 要求）：**店家侧恒不亮**——
  //    店家任何时候都能替本战役的 NPC 行动，恒亮就等于不亮；这个提示只对玩家有意义。
  const shopMyTurn = await page.locator('[data-testid="board-turn-bar"]').getAttribute('data-my-turn')
  must(
    shopMyTurn === '0',
    `店家视角 data-my-turn 必须是 0（「轮到你了」只对玩家亮）：实际 ${JSON.stringify(shopMyTurn)}`
  )
  must(
    (await page.locator('[data-testid="board-my-turn"]').count()) === 0,
    '店家视角不该出现「轮到你了，请行动」标签'
  )

  // ⑤ 玩家侧：新开 context（与「权限分离」那条同写法）→ /my-campaigns → 「战役桌面」
  const myTurnSession = await b35NewSession('玩家桌面')
  try {
    await loginOn(myTurnSession.page, PLAYER_USER, PLAYER_USER_PASSWORD)
    const meProbe = await apiProbe(myTurnSession.page, '/api/users/me', 'GET')
    const myUserId = meProbe.body?.data?.userId ?? ''
    must(!!myUserId, `读不到玩家账号的 userId：${JSON.stringify(meProbe.body)}`)

    await myTurnSession.page.goto(`${BASE}/my-campaigns`, { waitUntil: 'domcontentloaded' })
    const myRow = myTurnSession.page
      .locator('.el-table__row')
      .filter({ hasText: B48_DEMO_CAMPAIGN_NAME })
      .first()
    await myRow.waitFor({ state: 'visible', timeout: 20000 })
    await myRow.locator('[data-testid="my-campaign-board"]').click()
    await myTurnSession.page.waitForURL(/\/my-campaigns\/[^/]+$/, { timeout: 20000 })
    await myTurnSession.page
      .locator('[data-testid="campaign-workbench"]')
      .waitFor({ state: 'visible', timeout: 20000 })

    // 玩家视角的 /board（同一战役）——用玩家会话读，别用店家那份缓存
    const playerBoardResp = await apiProbe(
      myTurnSession.page,
      `/api/campaigns/${b49CampaignId}/board`,
      'GET'
    )
    must(
      playerBoardResp.status === 200 && playerBoardResp.body?.code === 0,
      `玩家应能读战役桌面聚合（§54.4：在团玩家可见）：${playerBoardResp.status}/${JSON.stringify(
        playerBoardResp.body
      )}`
    )
    const playerBoard = playerBoardResp.body.data
    const playerActorId = playerBoard.battle?.currentActorParticipantId ?? null
    const playerActor = (playerBoard.battle?.participants ?? []).find(
      (p) => p.participantId === playerActorId
    )
    const expectMyTurn = !!playerActor && playerActor.ownerUserId === myUserId

    const playerMyTurn = await myTurnSession.page
      .locator('[data-testid="board-turn-bar"]')
      .getAttribute('data-my-turn')
    must(
      playerMyTurn === (expectMyTurn ? '1' : '0'),
      `玩家视角 data-my-turn 应等于「当前行动者是不是我的卡」（期望 ${expectMyTurn ? '1' : '0'}）：` +
        `实际 ${JSON.stringify(playerMyTurn)}；当前行动者=${JSON.stringify(playerActor)}`
    )

    if (expectMyTurn) {
      // 顶部条变绿（类名是稳定证据，颜色本身靠 CSS 变量，不写死色值断言）
      const barClass = (await myTurnSession.page.locator('[data-testid="board-turn-bar"]').getAttribute('class')) ?? ''
      must(
        barClass.includes('is-my-turn'),
        `轮到我时顶部回合条应带 is-my-turn（变绿）：实际 class=${JSON.stringify(barClass)}`
      )
      // 三处可见证据：回合条标签 / 面板标题标签 / 面板 success 提示
      await myTurnSession.page
        .locator('[data-testid="board-my-turn"]')
        .waitFor({ state: 'visible', timeout: 15000 })
      const myTurnText = (
        await myTurnSession.page.locator('[data-testid="board-my-turn"]').innerText()
      ).trim()
      must(myTurnText.includes('轮到你了'), `回合条标签应写「轮到你了」：实际「${myTurnText}」`)
      await myTurnSession.page
        .locator('[data-testid="board-panel-my-turn"]')
        .waitFor({ state: 'visible', timeout: 15000 })
      await myTurnSession.page
        .locator('[data-testid="board-my-turn-alert"]')
        .waitFor({ state: 'visible', timeout: 15000 })
      // 轮到我 = 行动面板可用（这一条把"提示"和"真能点"绑在一起，避免只亮不让点）
      must(
        await myTurnSession.page.locator('[data-testid="board-move-button"]').isEnabled(),
        '轮到我时「移动」按钮必须可用（提示亮着却点不了就是假提示）'
      )
    } else {
      // 不是我的回合：提示不能亮，且面板要说明「还没轮到你」
      must(
        (await myTurnSession.page.locator('[data-testid="board-my-turn"]').count()) === 0,
        `没轮到我时不该出现「轮到你了」标签（当前行动者=${JSON.stringify(playerActor)}）`
      )
      await myTurnSession.page
        .locator('[data-testid="board-panel-blocked"]')
        .waitFor({ state: 'visible', timeout: 15000 })
    }

    const playerErrs = myTurnSession.errors
    must(playerErrs.length === 0, `玩家桌面这条链路不该有未捕获异常：${playerErrs.join(' | ')}`)
    await myTurnSession.page.screenshot({ path: path.join(OUT, '84b-player-my-turn.png') })
  } finally {
    await myTurnSession.context.close()
  }

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `回合条 / 行动流水这条链路不该有未捕获异常：${errs.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '84-board-turn-bar.png') })
})

// ---------- 第 85 条（§54.7 可达格 + §54.6 SAY 落进行动记录） ----------
await check('批次49：点「移动」高亮可达格（按体力与地形消耗）→ 点「对话」发 SAY → 行动记录出现这句台词（§54.6 / §54.7 / §54.10）', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  const b49CampaignId = await b49OpenDemoBoard()
  const boardView = await b49Board(b49CampaignId)
  must(!!boardView.battle, `演示战役应有 1 场进行中战斗（§53.6）；实际 ${JSON.stringify(boardView.battle)}`)

  const actorId = boardView.battle.currentActorParticipantId
  must(
    !!actorId,
    '这条判据需要在「有当前行动者」时跑（§54.3 严格回合）；现在 currentActorParticipantId 为空——' +
      '说明先手未结算或本回合已全员行动（先手由演示种子结算，§53.6）'
  )
  const participant = (boardView.battle.participants ?? []).find((p) => p.participantId === actorId)
  const actorChar = (boardView.characters ?? []).find(
    (c) => c.campaignCharacterId === participant.campaignCharacterId
  )
  must(!!actorChar, `当前行动者应能对上战役角色卡（§54.5）：${JSON.stringify(participant)}`)

  // ---------- ⓪ 店家能不能直接操作当前行动者？（§55.4）----------
  //
  // 演示战斗有两张卡：店家的 NPC 卡 + 玩家的卡（§53.6）。第 86 条跑完把回合交给了
  // 下一位，所以这条判据跑的时候**当前行动者可能是玩家的卡**——
  // 而 §55.4 之后店家**不能直接**操作玩家的卡（40302），必须走**显式代打**（§55.5）。
  // 两条分支都跑：NPC 卡直接行动；玩家卡先点「代打（会记日志）」再行动。
  const actorKind = actorChar.characterKind ?? participant.characterKind ?? ''
  const isPlayerCard = actorKind === 'PLAYER'
  if (isPlayerCard) {
    const hostButton = page.locator('[data-testid="board-host-button"]')
    await hostButton.waitFor({ state: 'visible', timeout: 15000 })
    await hostButton.click()
    // 代打已开启 → 面板解锁（面板的可用性把「代打已声明」算进去，§55.5）
    await page
      .waitForFunction(
        () => {
          const btn = document.querySelector('[data-testid="board-move-button"]')
          return btn !== null && !btn.disabled
        },
        null,
        { timeout: 10000 }
      )
      .catch(() => undefined)
  }

  // ---------- ① 点「移动」→ 可达格 ----------
  // 体力来源（交付期，Lead 已批准）：**/board 优先**——它的 characters[] 与
  // battle.participants[] 都带 staminaPoint，所以**店家视角也能算可达格**（哪怕当前行动者是
  // 玩家卡；位置接口只给卡主，以前那条路径下店家永远没有高亮）。
  // 兜底仍是 GET /characters/{id}/position（只有卡主能读）。
  const boardStamina =
    participant.staminaPoint !== undefined ? participant.staminaPoint : actorChar.staminaPoint
  const posPath = `/api/characters/${actorChar.characterId}/position?mapId=${encodeURIComponent(boardView.mapId)}`
  const posResp = await apiProbe(page, posPath, 'GET')
  const posStaminaReadable = posResp.status === 200 && posResp.body?.code === 0
  const posStamina = posStaminaReadable ? posResp.body.data?.staminaPoint : null
  // 页面口径与实现一致：board 有值就用 board，否则用位置接口
  const stamina = typeof boardStamina === 'number' ? boardStamina : typeof posStamina === 'number' ? posStamina : null
  must(
    stamina !== null,
    '桌面聚合应在 characters[] / battle.participants[] 里带 staminaPoint（批次 49 追加字段）：' +
      `board=${JSON.stringify(boardStamina)}、position=${JSON.stringify(posStamina)}——` +
      '两处都没有，可达格就永远算不出来，这是接口缺字段而不是页面缺陷'
  )

  const moveButton = page.locator('[data-testid="board-move-button"]')
  await moveButton.waitFor({ state: 'visible', timeout: 15000 })
  must(
    await moveButton.isEnabled(),
    isPlayerCard
      ? '店家走「代打（会记日志）」后「移动」按钮应可用（§55.5）：实际禁用'
      : '当前行动者是店家自己的 NPC 卡，「移动」按钮应可用（§55.4）：实际禁用'
  )
  await moveButton.click()
  await page.locator('[data-testid="board-move-panel"]').waitFor({ state: 'visible', timeout: 15000 })

  // 面板进入**确定态**再读计数（否则会把「还没算出来」当成 0）。
  // 本轮起体力由 board 直接给，所以这里等的目标数字是确定的；等不到不算红——
  // 后面「面板数字 = 体力真值」与「可达格数 = 画布数」两条断言会给出真正可读的原因。
  await page
    .waitForFunction(
      (want) => {
        const shown = (document.querySelector('[data-testid="board-stamina"]')?.textContent ?? '').trim()
        return shown === want
      },
      String(stamina),
      { timeout: 8000 }
    )
    .catch(() => undefined)

  const panelReachable = Number(((await page.locator('[data-testid="board-reachable-count"]').innerText()) ?? '').trim())
  // ⚠️ ：默认渲染器是 **3D**（`[data-testid="campaign-board-3d"]`），无 WebGL2 才回退 2D。
  //   b49CanvasStats 已改成渲染器无关（先找 3D 再找 2D），两个渲染器公布同一组 `data-*`。
  const canvasStats = await b49CanvasStats(page)
  must(!!canvasStats, '找不到战役桌面画布（3D 或 2D 都应该有）')
  must(
    panelReachable === canvasStats.reachable,
    `面板上的可达格数应与画布 data-reachable-count 一致：面板 ${panelReachable}，画布 ${canvasStats.reachable}`
  )

  // 面板显示的数字必须是体力真值（同一真源）。
  const staminaText = ((await page.locator('[data-testid="board-stamina"]').innerText()) ?? '').trim()
  must(
    staminaText === String(stamina),
    `面板显示的剩余体力应等于桌面聚合的 staminaPoint（${stamina}）：实际「${staminaText}」`
  )
  // ⭐ 加强判据（Lead 追加）：**店家视角、当前行动者是玩家卡时也必须算得出可达格**。
  // 这正是「体力改由 /board 供给」要换来的东西——以前位置接口只给卡主，店家侧恒为空。
  const actorKindLabel = actorChar.characterKind ?? participant.characterKind ?? ''
  if (actorKindLabel === 'PLAYER' && stamina > 0) {
    must(
      panelReachable > 0,
      `店家视角、当前行动者是玩家卡（${actorChar.characterName ?? actorChar.characterId}）时，` +
        `可达格必须 > 0（体力 ${stamina}，board 供给体力）：实际 ${panelReachable}` +
        '——为 0 说明仍在用位置接口（只有卡主能读）算体力，而不是 board 里的 staminaPoint'
    )
  }
  if (stamina > 0) {
    // 演示地图是 6×8 的默认地面（全可通行、消耗 1）：有体力就一定有可达格
    must(
      panelReachable > 0,
      `剩余体力 ${stamina} 时可达格必须 > 0（§54.7：前端按 move_cost 与剩余体力 BFS）：实际 ${panelReachable}`
    )
  } else {
    // 体力 0：一格都走不了（契约没有"免费移动"），可达集必须为空
    must(panelReachable === 0, `剩余体力 0 时可达格必须为 0：实际 ${panelReachable}`)
  }

  // ---------- ② 点「对话」→ 发一次 SAY（§54.6：trim 1~500、算一次行动、战斗内公开） ----------
  const sayLine = `批次49冒烟台词-${RUN}`
  await page.locator('[data-testid="board-say-button"]').click()
  await page.locator('[data-testid="board-say-panel"]').waitFor({ state: 'visible', timeout: 15000 })
  // Element Plus 的 `el-input type="textarea"` 把 `data-testid` 直接落在**内部 textarea** 上
  // （不是外层 div），所以这里不能写成 `[data-testid=...] textarea`——那样会永远等不到元素。
  // 用 testid 元素自身即 textarea；失败信息里给出实际标签便于以后定位。
  const sayBox = page.locator('[data-testid="board-say-text"]')
  await sayBox.waitFor({ state: 'visible', timeout: 15000 })
  must(
    (await sayBox.evaluate((el) => el.tagName)).toLowerCase() === 'textarea',
    '对话输入框应是 textarea（el-input type="textarea" 把 testid 落在内部 textarea 上）'
  )
  await sayBox.fill(sayLine)

  const sayPath = `/api/campaigns/${b49CampaignId}/actions`
  const sayRespPromise = page.waitForResponse(
    (r) => r.request().method() === 'POST' && new URL(r.url()).pathname === sayPath
  )
  await page.locator('[data-testid="board-say-confirm"]').click()
  const sayResp = await sayRespPromise
  const sayBody = await sayResp.json()
  must(
    sayResp.status() === 200 && sayBody?.code === 0,
    `对话行动应成功（actionType=SAY，§54.6）：${sayResp.status()}/${JSON.stringify(sayBody)}`
  )
  must(
    sayBody.data?.actionType === 'SAY' && sayBody.data?.sayText === sayLine,
    `SAY 回执应带回 actionType=SAY 与这句台词：实际 ${JSON.stringify(sayBody.data)}`
  )

  // ---------- ③ 行动记录里出现这句台词（GET /actions 渲染，§54.10 底部） ----------
  await page
    .locator('[data-testid="board-action-say"]')
    .filter({ hasText: sayLine })
    .first()
    .waitFor({ state: 'visible', timeout: 20000 })
    .catch(async () => {
      const rows = (await page.locator('[data-testid="board-action-row"]').allInnerTexts())
        .map((t) => t.replace(/\s+/g, ' '))
        .join(' | ')
      const probe = await apiProbe(page, sayPath, 'GET')
      throw new Error(
        `行动记录里应出现刚发出的台词「${sayLine}」：页面行=${rows}；接口=${JSON.stringify(probe.body?.data)}`
      )
    })
  // 接口侧第二证据：最新的 SAY 行确实带着这段文本（落库，不是只在内存里显示）
  const afterProbe = await apiProbe(page, sayPath, 'GET')
  const sayRows = (afterProbe.body?.data ?? []).filter((a) => a.actionType === 'SAY')
  must(
    sayRows.some((a) => a.sayText === sayLine),
    `GET /actions 应含刚写的 SAY 行（sayText 落库，§54.6）：实际 ${JSON.stringify(sayRows.map((a) => a.sayText))}`
  )

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `可达格 / 对话这条链路不该有未捕获异常：${errs.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '85-board-say-reachable.png') })
})

// =====================================================================================
// 第 88 条（返工 / §56.3 布局 + §54.13 先手未结算标记 + §55.5 代打提示一致）
//
// 为什么单独一条：独立验证把「行动记录不在桌面右方」判成**阻断级 P1** ——
// `.log-card` 原本写在 `.board-grid` 的 `</div>` **之后**，而 `.board-grid .log-card`
// 是**后代选择器**（元素不在容器里就永远匹配不到），于是行动记录实际是「整行宽 + 贴页面底部」。
// 这类缺陷**类型检查 / 构建 / 后端测试全绿**，只有真实浏览器**量几何**才发现 → 必须常驻冒烟。
// =====================================================================================
await check('批次51：布局（行动记录在桌面右方小窗 / 四面板在下方横跨整行）+ 先手未结算标记 + 代打提示一致（§56.3 / §54.13 / §55.5）', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  // ---------- ① 演示战役桌面：量几何 ----------
  const campaignId = await b49OpenDemoBoard()
  // 用 2D 渲染器：布局与渲染器无关，2D 挂载时机更确定（3D 是异步挂上去的）
  await page.goto(`${BASE}/campaigns/${campaignId}?renderer=2d`, { waitUntil: 'domcontentloaded' })
  await page.locator('[data-testid="campaign-workbench"]').waitFor({ state: 'visible', timeout: 25000 })
  await page.locator('.board-grid').waitFor({ state: 'visible', timeout: 25000 })
  await page.waitForTimeout(800)

  const geo = await page.evaluate(() => {
    const grid = document.querySelector('.board-grid')
    const canvasCard = grid?.querySelector(':scope > .canvas-card')
    const logCard = grid?.querySelector(':scope > .log-card')
    const panelCard = grid?.querySelector(':scope > .panel-card')
    const box = (el) => {
      if (!el) return null
      const r = el.getBoundingClientRect()
      const cs = getComputedStyle(el)
      return {
        x: Math.round(r.x), y: Math.round(r.y), w: Math.round(r.width), h: Math.round(r.height),
        right: Math.round(r.right), bottom: Math.round(r.bottom),
        gridColumn: cs.gridColumn, gridRow: cs.gridRow
      }
    }
    return {
      childCount: grid ? grid.children.length : 0,
      childClasses: Array.from(grid?.children ?? []).map((c) => c.className),
      canvas: box(canvasCard), log: box(logCard), panel: box(panelCard)
    }
  })

  must(
    geo.childCount === 3,
    `.board-grid 应恰有 3 个直接子元素（画布 / 行动记录 / 面板）：实际 ${geo.childCount} —— ${JSON.stringify(geo.childClasses)}` +
      '（行动记录必须在容器内，否则 `.board-grid .log-card` 这条后代选择器永远匹配不到 → P1 回归）'
  )
  must(!!geo.log, '行动记录（.log-card）必须在 .board-grid **内部**：实际在容器外（P1 回归）')
  must(!!geo.panel, '面板（.panel-card）必须在 .board-grid 内部')
  if (geo.log && geo.canvas) {
    must(
      geo.log.x >= geo.canvas.right - 5,
      `行动记录应在画布**右方**：log.x=${geo.log.x} 应 >= canvas.right=${geo.canvas.right}（§56.3 布局图）`
    )
    must(
      Math.abs(geo.log.y - geo.canvas.y) <= 40,
      `行动记录应与画布**顶对齐**（同一行）：log.y=${geo.log.y} vs canvas.y=${geo.canvas.y}`
    )
    must(geo.log.w <= 400, `行动记录应是**小窗**而非整行宽：log.w=${geo.log.w} 应 <= 400`)
  }
  if (geo.panel && geo.canvas) {
    must(
      geo.panel.y >= geo.canvas.bottom - 5,
      `四面板应在画布**下方**：panel.y=${geo.panel.y} 应 >= canvas.bottom=${geo.canvas.bottom}`
    )
    must(
      geo.panel.w > geo.canvas.w,
      `四面板应**横跨整行**（比画布宽）：panel.w=${geo.panel.w} vs canvas.w=${geo.canvas.w}`
    )
  }
  await page.screenshot({ path: path.join(OUT, '88-layout-right-log.png') })

  // ---------- ② 先手未结算标记：现造一场「不结算先手」的战斗 ----------
  const vRun = `B51S-${RUN}`
  const vSc = await apiProbe(page, '/api/scenarios', 'POST', { scenarioName: `批次51冒烟剧本-${vRun}`, scenarioSummary: '先手未结算标记' })
  must(vSc.status === 200 && vSc.body?.code === 0, `建剧本失败：${vSc.status}/${JSON.stringify(vSc.body)}`)
  const vScenarioId = vSc.body.data.scenarioId
  const vCh = await apiProbe(page, `/api/scenarios/${vScenarioId}/chapters`, 'POST', {
    chapterNo: 1, chapterName: `批次51冒烟章节-${vRun}`, chapterContent: '先手未结算标记'
  })
  must(vCh.status === 200 && vCh.body?.code === 0, `建章节失败：${vCh.status}`)
  const vChapterId = vCh.body.data.chapterId
  await apiProbe(page, `/api/chapters/${vChapterId}/publish`, 'POST')
  await apiProbe(page, `/api/scenarios/${vScenarioId}/publish`, 'POST')
  const vShelves = await apiProbe(page, '/api/bookshelves/mine', 'GET')
  await apiProbe(page, `/api/bookshelves/${vShelves.body.data[0].bookshelfId}/scenarios`, 'POST', { scenarioId: vScenarioId })
  const vCp = await apiProbe(page, '/api/campaigns', 'POST', { campaignName: `批次51冒烟战役-${vRun}`, scenarioId: vScenarioId })
  must(vCp.status === 200 && vCp.body?.code === 0, `建战役失败：${vCp.status}/${JSON.stringify(vCp.body)}`)
  const vCampaignId = vCp.body.data.campaignId
  const vMv = await apiProbe(page, '/api/maps', 'POST', {
    chapterId: vChapterId, mapName: `批次51冒烟地图-${vRun}`, rowCount: 3, colCount: 4, mapType: 'OUTDOOR'
  })
  must(vMv.status === 200 && vMv.body?.code === 0, `建图失败：${vMv.status}`)
  const vMapId = vMv.body.data.mapId
  // 桌面地图来自「最新进度章节」→ 排一场并结束它
  const vSess = await apiProbe(page, `/api/campaigns/${vCampaignId}/sessions`, 'POST', { plannedStartAt: null, plannedEndAt: null })
  await apiProbe(page, `/api/sessions/${vSess.body.data.sessionId}/start`, 'POST')
  await apiProbe(page, `/api/sessions/${vSess.body.data.sessionId}/finish`, 'POST', { progressChapterId: vChapterId, summary: '先手未结算标记' })
  // 两张店家自己的 NPC 卡 + 一场战斗，**刻意不调 /initiative**
  const vNpcA = await apiProbe(page, '/api/npc-characters', 'POST', {
    characterName: `批次51冒烟甲-${vRun}`,
    ...(await cardRequiredFields(page)),
    strength: 2, constitution: 2, spirit: 2, agility: 2, charm: 2
  })
  const vNpcAId = vNpcA.body.data.characterId
  await apiProbe(page, `/api/npc-characters/${vNpcAId}/enable`, 'POST')
  const vNpcB = await apiProbe(page, '/api/npc-characters', 'POST', {
    characterName: `批次51冒烟乙-${vRun}`,
    ...(await cardRequiredFields(page)),
    strength: 2, constitution: 2, spirit: 2, agility: 2, charm: 2
  })
  const vNpcBId = vNpcB.body.data.characterId
  await apiProbe(page, `/api/npc-characters/${vNpcBId}/enable`, 'POST')
  const vCcA = await apiProbe(page, `/api/campaigns/${vCampaignId}/characters`, 'POST', { characterId: vNpcAId })
  const vCcB = await apiProbe(page, `/api/campaigns/${vCampaignId}/characters`, 'POST', { characterId: vNpcBId })
  must(vCcA.status === 200 && vCcB.status === 200, `两张卡放进战役失败：${vCcA.status}/${vCcB.status}`)
  const vBt = await apiProbe(page, `/api/campaigns/${vCampaignId}/battles`, 'POST', { mapId: vMapId, randomSeed: 51 })
  must(vBt.status === 200 && vBt.body?.code === 0, `建战斗失败：${vBt.status}/${JSON.stringify(vBt.body)}`)
  const vBattleId = vBt.body.data.battleId
  await apiProbe(page, `/api/battles/${vBattleId}/participants`, 'POST', { campaignCharacterId: vCcA.body.data.campaignCharacterId })
  await apiProbe(page, `/api/battles/${vBattleId}/participants`, 'POST', { campaignCharacterId: vCcB.body.data.campaignCharacterId })

  const vBoard = await b49Board(vCampaignId)
  const vAnyInitiative = (vBoard.battle?.participants ?? []).some((p) => p.initiativeOrder !== null)
  must(!vAnyInitiative, '夹具应成立：这场战斗没有任何参战者有先手值（先手未结算）')

  await page.goto(`${BASE}/campaigns/${vCampaignId}?renderer=2d`, { waitUntil: 'domcontentloaded' })
  await page.locator('[data-testid="campaign-workbench"]').waitFor({ state: 'visible', timeout: 25000 })
  // 等回合条文案真的带上「先手未结算」（桌面是异步装配的，不等会抢跑）
  await page
    .waitForFunction(
      () => (document.querySelector('[data-testid="board-round-text"]')?.textContent ?? '').includes('先手未结算'),
      null,
      { timeout: 20000 }
    )
    .catch(() => undefined)
  const vRoundText = ((await page.locator('[data-testid="board-round-text"]').innerText()) ?? '').trim()
  must(vRoundText.includes('先手未结算'), `先手未结算时回合条文案应带「先手未结算」：实际「${vRoundText}」`)
  must(
    (await page.locator('[data-testid="board-initiative-note"]').count()) === 1,
    '先手未结算时回合条上应有独立标记（[data-testid="board-initiative-note"]）——面板回落成「轮到某张卡」后，只有这条能表达「先手未结算」（验证者 P2-1）'
  )
  must(
    await page.locator('[data-testid="board-move-button"]').isEnabled(),
    '先手未结算时面板应**可用**（后端此时不强制顺序，§54.13 / §56.5 修订 4）'
  )

  // ---------- ③ 代打已开启时不再显示「不能操作」提示条（P3-2） ----------
  await b49OpenDemoBoard()
  const hostBtn = page.locator('[data-testid="board-host-button"]')
  if (await hostBtn.isVisible().catch(() => false)) {
    must(
      await page.locator('[data-testid="board-panel-blocked"]').isVisible().catch(() => false),
      '代打开启**前**应显示「主持人不能直接替玩家操作」的提示条（§55.4）'
    )
    await hostBtn.click()
    await page.waitForTimeout(400)
    must(
      !(await page.locator('[data-testid="board-panel-blocked"]').isVisible().catch(() => false)),
      '代打开启**后**该提示条应消失（否则文案与按钮状态自相矛盾，验证者 P3-2）'
    )
    must(
      await page.locator('[data-testid="board-move-button"]').isEnabled(),
      '代打开启后面板应可用（§55.5）'
    )
  } else {
    // 当前行动者是店家自己的 NPC 卡（没有代打入口）→ 该分支不可达，不算失败
    console.log('  （提示）演示战役当前行动者是店家自己的 NPC 卡，代打分支本轮不可达')
  }

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `布局 / 先手未结算 / 代打提示这条链路不该有未捕获异常：${errs.join(' | ')}`)
})

// =====================================================================================
// （契约 §63）：默认封面 / 默认立绘 / 立绘 3D / 种族性别必填
//
// 这一组判据的取向与前面几批不同：**验的是「默认图真的画出来了」而不是「接口返回了字段」**。
// 接口字段已由后端 `AssetAndCoverFlowTest` / `DefaultPortraitFlowTest` 钉死；这里只补
// 只有真浏览器才能证明的两件事：① `<img>` 的 `src` 真的指向一张能 200 的图；
// ② 3D 画布上真的建出了立绘平面（`data-portrait-count`）。
// =====================================================================================

/**
 * 断言一个 `<img>` 的 `src` 指向的图片**真的能取到**（浏览器侧发出请求，走的是真实同源路径）。
 *
 * 为什么不用 `apiProbe` 单独打一次：`<img src>` 与接口请求在**权限、代理、缓存**上不完全等价
 * （前者不带 `Authorization`，走的正是本批新增的两条匿名读口）。这里直接用页面里的
 * `new Image()` 加载同一个 URL，成功/失败与用户看到的完全一致。
 */
async function assertImageLoads(pageRef, imgLocator, label) {
  await imgLocator.first().waitFor({ state: 'visible', timeout: 15000 })
  // `data-testid` 可能挂在 `el-image` 的**根 div** 上而不是 `<img>` 上（Element Plus 的 `el-image`
  // 会再包一层占位 / 加载失败插槽），所以两种形态都要认——只按 `<img>` 取会拿到 null src。
  const isImgItself = await imgLocator.first().evaluate((el) => el.tagName === 'IMG')
  const img = isImgItself ? imgLocator.first() : imgLocator.first().locator('img').first()
  await img.waitFor({ state: 'attached', timeout: 15000 })
  const src = await img.getAttribute('src')
  must(!!src, `${label} 的 <img> 应有 src：实际 ${JSON.stringify(src)}`)
  const ok = await pageRef.evaluate(
    (url) =>
      new Promise((resolve) => {
        const image = new Image()
        image.onload = () => resolve({ ok: true, w: image.naturalWidth, h: image.naturalHeight })
        image.onerror = () => resolve({ ok: false })
        image.src = url
        setTimeout(() => resolve({ ok: false, timeout: true }), 8000)
      }),
    src
  )
  must(ok.ok, `${label} 的图片加载失败（src=${src}）：${JSON.stringify(ok)}`)
  must(ok.w > 0 && ok.h > 0, `${label} 的图片尺寸应非零：${JSON.stringify(ok)}`)
  return src
}

await check('批次63：剧本列表与详情展示封面（默认封面有「默认」标识，且图真的能加载）；世界观同理（§63.4）', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  // ---------- ① 剧本列表：每行都有封面缩略图，默认封面带标记 ----------
  await page.goto(`${BASE}/scenarios`, { waitUntil: 'domcontentloaded' })
  await page.locator('[data-testid="scenario-row-cover"]').first().waitFor({ state: 'visible', timeout: 20000 })
  const listCovers = page.locator('[data-testid="scenario-row-cover"]')
  must(
    (await listCovers.count()) > 0,
    '剧本列表里至少要有一行的封面（`scenario-row-cover`）——演示库有「迷雾灯塔」'
  )
  const listCoverSrc = await assertImageLoads(page, listCovers, '剧本列表封面')
  must(
    listCoverSrc.startsWith('/api/assets/defaults/'),
    `没传过封面的剧本应显示**默认封面**（/api/assets/defaults/…）：实际 ${listCoverSrc}`
  )

  // ---------- ② 剧本详情：大图 + 「默认封面」标签 ----------
  const firstScenarioLink = page.locator('.el-table__row').first().locator('button, a').first()
  await firstScenarioLink.click()
  await page.waitForURL(/\/scenarios\/[^/]+$/, { timeout: 15000 })
  const detailCover = page.locator('[data-testid="scenario-detail-cover"]')
  await detailCover.waitFor({ state: 'visible', timeout: 15000 })
  const detailSrc = await assertImageLoads(page, detailCover, '剧本详情封面')
  must(
    detailSrc.startsWith('/api/assets/defaults/scenario-cover.png'),
    `剧本详情应展示默认剧本封面：实际 ${detailSrc}`
  )
  // 「默认封面」标签：只有用默认图时才出现——它是「我传了」与「我没传」的唯一可见区分。
  // 用 `waitFor` 而不是 `isVisible()` 单次取值：详情页数据是异步拉的，标签与封面同一批渲染，
  // 但断言紧跟在图片检查之后，单次取值仍可能撞上"数据还没到"的空窗。
  const defaultTag = page.locator('[data-testid="scenario-detail-cover-default"]')
  await defaultTag.waitFor({ state: 'visible', timeout: 10000 }).catch(() => {})
  must(
    await defaultTag.isVisible().catch(() => false),
    '未自定义封面的剧本，详情页应显示「默认封面」标识（`scenario-detail-cover-default`）；' +
      `当前 URL=${page.url()}，详情封面 src=${detailSrc}`
  )

  // ---------- ③ 世界观列表：我创建的 / 授权给我的 两处都有缩略图 ----------
  // 演示数据里**没有**世界观（`DemoDataSeeder` 只造剧本 / 章节 / 书架），所以这里先自查一遍：
  // 没有就自己建一个（带本轮 RUN 后缀，幂等不冲突）。否则「列表里有行」这个前置在空库上不成立，
  // 红的是夹具不是产品。
  const wvProbe = await apiProbe(page, '/api/worldviews', 'GET')
  must(
    wvProbe.status === 200 && wvProbe.body?.code === 0,
    `店家读世界观列表应成功：实际 ${wvProbe.status}/${JSON.stringify(wvProbe.body)}`
  )
  if ((wvProbe.body?.data ?? []).length === 0) {
    const created = await apiProbe(page, '/api/worldviews', 'POST', {
      worldviewTitle: `批次63冒烟世界观-${RUN}`,
      worldviewContent: '冒烟用：只为验证封面展示。'
    })
    must(
      created.status === 200 && created.body?.code === 0,
      `自建世界观应成功（封面展示判据的前置）：实际 ${created.status}/${JSON.stringify(created.body)}`
    )
    // 建完立刻验一次接口口径：没传 coverUrl → 生效值是默认世界观封面、且标记为默认
    must(
      created.body.data.coverUrl === '/api/assets/defaults/worldview-cover.png' &&
        created.body.data.coverIsDefault === true,
      `新建世界观（不传 coverUrl）的 coverUrl 应为默认世界观封面且 coverIsDefault=true：` +
        `实际 ${JSON.stringify({ coverUrl: created.body.data.coverUrl, isDefault: created.body.data.coverIsDefault })}`
    )
  }

  await page.goto(`${BASE}/worldviews`, { waitUntil: 'domcontentloaded' })
  const wvCover = page.locator('[data-testid="wv-row-cover"]').first()
  await wvCover.waitFor({ state: 'visible', timeout: 20000 })
  const wvSrc = await assertImageLoads(page, wvCover, '世界观列表封面')
  must(
    wvSrc.startsWith('/api/assets/defaults/worldview-cover.png'),
    `没传过封面的世界观应显示**默认世界观封面**（不是剧本那张）：实际 ${wvSrc}`
  )

  // ---------- ④ 世界观查看弹窗：大图 ----------
  // 用 `wv-view`（标题链接）而不是「行里第一个 button」：那一列的第一个按钮是「编辑」，
  // 点它会开编辑弹窗、里面没有 `wv-view-cover`（本条要验的是**查看**弹窗的封面）。
  await page.locator('[data-testid="wv-view"]').first().click()
  const wvViewCover = page.locator('[data-testid="wv-view-cover"]')
  await wvViewCover.waitFor({ state: 'visible', timeout: 15000 })
  await assertImageLoads(page, wvViewCover, '世界观查看弹窗封面')

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `封面这条链路不该有未捕获异常：${errs.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '89-b63-covers.png') })
})

await check('批次63：角色列表与详情展示立绘（默认立绘按种族×性别解析）；建卡时种族/性别必填（§63.4）', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  // ---------- ① 列表行有立绘缩略图，且指向默认立绘（演示 NPC 卡没传过立绘） ----------
  await page.goto(`${BASE}/npc-characters`, { waitUntil: 'domcontentloaded' })
  const rowPortrait = page.locator('[data-testid="npc-row-portrait"]').first()
  await rowPortrait.waitFor({ state: 'visible', timeout: 20000 })
  const portraitSrc = await assertImageLoads(page, rowPortrait, 'NPC 列表立绘')
  must(
    portraitSrc.startsWith('/api/assets/defaults/portrait-'),
    `立绘应指向内置默认立绘（/api/assets/defaults/portrait-*.png）：实际 ${portraitSrc}`
  )

  // ---------- ② 详情页大图 + 「默认立绘」标签 ----------
  await page.locator('.el-table__row').first().locator('button').first().click()
  await page.waitForURL(/\/npc-characters\/[^/]+$/, { timeout: 15000 })
  const detailPortrait = page.locator('[data-testid="npc-detail-portrait"]')
  await detailPortrait.waitFor({ state: 'visible', timeout: 15000 })
  const detailPortraitSrc = await assertImageLoads(page, detailPortrait, 'NPC 详情立绘')
  must(
    detailPortraitSrc.startsWith('/api/assets/defaults/portrait-'),
    `NPC 详情立绘应是默认立绘：实际 ${detailPortraitSrc}`
  )
  must(
    await page.locator('[data-testid="npc-detail-portrait-default"]').isVisible().catch(() => false),
    '未自定义立绘的角色，详情应显示「默认立绘」标识（`npc-detail-portrait-default`）'
  )

  // ---------- ③ 建卡表单：种族 / 性别不选 → 点创建必须被拦（表单校验，不发请求） ----------
  await page.goto(`${BASE}/npc-characters`, { waitUntil: 'domcontentloaded' })
  await page.getByRole('button', { name: '新建 NPC' }).click()
  const dialog = page.locator('.el-dialog').filter({ hasText: '新建 NPC 角色卡' }).first()
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  const b63Name = `B63必填校验-${RUN}`
  await dialog.getByPlaceholder('角色名（必填）').fill(b63Name)

  // 只填名字、不选种族与性别 → 创建必须被拦下（弹窗不关、且不产生建卡请求）
  let createPosts = 0
  const countCreate = (request) => {
    if (request.method() === 'POST' && request.url().includes('/api/npc-characters')) createPosts += 1
  }
  page.on('request', countCreate)
  const postsBefore = createPosts
  await dialog.locator('[data-testid="npc-create-submit"]').click()
  await page.waitForTimeout(600)
  must(
    createPosts === postsBefore,
    '种族 / 性别未选时点「创建」**不得**发出建卡请求（契约 §63.4 要求前端也拦一道）：' +
      `实际新增了 ${createPosts - postsBefore} 次`
  )
  must(
    await dialog.isVisible().catch(() => false),
    '校验未通过时弹窗应保持打开（关掉会让用户以为建成功了）'
  )
  page.off('request', countCreate)
  await dialog.locator('.el-dialog__headerbtn').click().catch(() => {})

  // ---------- ④ 「我的角色」列表也有立绘 ----------
  await page.goto(`${BASE}/my-characters`, { waitUntil: 'domcontentloaded' })
  await page.locator('[data-testid="my-card-row-portrait"]').first().waitFor({ state: 'visible', timeout: 20000 })
  await assertImageLoads(page, page.locator('[data-testid="my-card-row-portrait"]'), '玩家角色列表立绘')

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `立绘这条链路不该有未捕获异常：${errs.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '90-b63-portraits.png') })
})

await check('批次63：战役桌面 3D 用立绘展示角色——每个棋子都建出立绘平面（§63.5 / 契约 §6.3）', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  // 用演示在途战役（它已有 NPC + 玩家角色在图上）
  const mine = await apiProbe(page, '/api/campaigns/mine', 'GET')
  const demoNames = ['迷雾灯塔·在途团', '演示·迷雾灯塔·在途团']
  const target =
    (mine.body?.data ?? []).find((c) => demoNames.includes(c.campaignName)) ?? (mine.body?.data ?? [])[0]
  must(!!target, `应至少有一个进行中战役（演示库有「迷雾灯塔·在途团」）：${JSON.stringify(mine.body)}`)

  const boardProbe = await apiProbe(page, `/api/campaigns/${target.campaignId}/board`, 'GET')
  const boardRows = boardProbe.body?.data?.characters ?? []
  must(boardRows.length > 0, '演示战役桌面上应至少有一个角色（§54.5）')
  // 接口口径：每个角色都带生效立绘（后端 `DefaultPortraitFlowTest` 已钉死字段，这里只做前置校验）
  for (const c of boardRows) {
    must(
      typeof c.portraitUrl === 'string' && c.portraitUrl.length > 0,
      `/board` + ` 的角色「${c.characterName}」应带非空 portraitUrl：实际 ${JSON.stringify(c.portraitUrl)}`
    )
  }

  await page.goto(`${BASE}/campaigns/${target.campaignId}`, { waitUntil: 'domcontentloaded' })
  await page.locator('[data-testid="campaign-workbench"]').waitFor({ state: 'visible', timeout: 25000 })

  // 3D 画布可能因无 WebGL2 回退 2D。**先把两种渲染器都等出来**再分支——
  // 直接 `isVisible()` 单次取值会撞上 board 接口还没回来的空窗，于是这条判据会"因为没等到画布"
  // 而静默跳过（那就成了空转判据，白写）。
  const canvas3d = page.locator('[data-testid="campaign-board-3d"]')
  const canvas2d = page.locator('[data-testid="campaign-board-canvas"]')
  await canvas3d.or(canvas2d).first().waitFor({ state: 'visible', timeout: 25000 })
  const has3d = await canvas3d.isVisible().catch(() => false)
  must(
    has3d,
    '本机（RTX 5060 + Edge）**应当**走 3D 渲染器：`campaign-board-3d` 不可见说明 WebGL2 没起来，' +
      '3D 立绘判据无法成立。若确认是无 GPU 环境，请显式设环境变量跳过，而不是让这条判据空转'
  )
  // `data-portrait-count` 是画布暴露的可判读据：>0 才说明真的为棋子建了贴图平面（只建棋子不建立绘会是 0）
  await page.waitForFunction(
    () => Number(document.querySelector('[data-testid="campaign-board-3d"]')?.getAttribute('data-portrait-count') ?? 0) > 0,
    null,
    { timeout: 25000 }
  )
  const portraitCount = Number(
    (await canvas3d.getAttribute('data-portrait-count')) ?? 0
  )
  must(
    portraitCount > 0,
    `3D 画布上的立绘平面数应 > 0（说明棋子真的贴了立绘）：实际 ${portraitCount}`
  )
  must(
    portraitCount <= boardRows.length,
    `立绘平面数不应超过棋子数（多出来的是泄漏）：立绘 ${portraitCount} vs 棋子 ${boardRows.length}`
  )

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `3D 立绘这条链路不该有未捕获异常：${errs.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '91-b63-3d-portraits.png') })
})

// =====================================================================================
// 批次 63 返工（用户 2026-11-01 手测反馈）：演示库自带一份「验收数据」，形状必须钉死
//
// 用户原话两条：「测试数据要**一个 NPC 两个玩家**，各有不相同的物品 / 天赋 / 技能 /
// 装备 / 属性，**等级 5**」；「剧本**三个章节**，战役**进入第一章末尾**，**可以进入第二章地图**」。
// 这批判据守的就是这两条——数据是 `DemoDataSeeder` 造的（`-Demo` 就有），不是靠手点。
// =====================================================================================
await check('批次63返工：演示库自带验收数据 —— 1 NPC + 2 玩家 / 都是 5 级 / 物品天赋技能属性各不相同 / 三章剧本 / 进度在第一章末尾 / 第二章地图已建（§63）', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  const ACC_CAMPAIGN = '验收·三章战役'
  const ACC_SCENARIO = '验收·三章剧本'
  const ACC_CH2 = '验收·第二章·钟楼'
  const ACC_MAP2 = '验收·第二章地图'

  const campaigns = await apiProbe(page, '/api/campaigns/mine', 'GET')
  const acc = (campaigns.body?.data ?? []).find((c) => c.campaignName === ACC_CAMPAIGN)
  must(!!acc, `演示库应自带「${ACC_CAMPAIGN}」（DemoDataSeeder 造的验收数据）：现有 ${JSON.stringify(
    (campaigns.body?.data ?? []).map((c) => c.campaignName)
  )}`)

  // ---------- ① 三个章节 + 第二章地图存在（「可以进入第二章地图」的地基）----------
  const scenarios = await apiProbe(page, '/api/scenarios/mine', 'GET')
  const scenario = (scenarios.body?.data ?? []).find((s) => s.scenarioName === ACC_SCENARIO)
  must(!!scenario, `演示库应自带剧本「${ACC_SCENARIO}」`)
  const chapters = await apiProbe(page, `/api/scenarios/${scenario.scenarioId}/chapters`, 'GET')
  const chapterRows = chapters.body?.data ?? []
  must(
    chapterRows.length === 3,
    `「${ACC_SCENARIO}」应有**恰好 3 章**：实际 ${chapterRows.length}（${JSON.stringify(chapterRows.map((c) => c.chapterName))}）`
  )
  must(
    chapterRows.every((c) => c.status === 'PUBLISHED'),
    `三章都应已发布（否则剧本发不出去）：实际 ${JSON.stringify(chapterRows.map((c) => c.status))}`
  )
  const maps = await apiProbe(page, '/api/maps/mine', 'GET')
  const mapRows = maps.body?.data ?? []
  must(
    mapRows.some((m) => m.mapName === ACC_MAP2),
    `第二章地图「${ACC_MAP2}」必须已建好（用户口径「可以进入第二章地图」）：现有 ${JSON.stringify(
      mapRows.map((m) => m.mapName)
    )}`
  )

  // ---------- ② 桌面：进度在第一章末尾、三张卡都在图上 ----------
  const board = await apiProbe(page, `/api/campaigns/${acc.campaignId}/board`, 'GET')
  const boardData = board.body?.data ?? {}
  must(
    boardData.progressChapterName === '验收·第一章·渡口',
    `战役进度应在**第一章末尾**（最新已结束场次的进度章节 = 第一章）：实际 ${JSON.stringify(
      boardData.progressChapterName
    )}`
  )
  const chars = boardData.characters ?? []
  must(chars.length === 3, `战役里应有**恰好 3 个角色**（1 NPC + 2 玩家）：实际 ${chars.length}`)
  must(
    chars.filter((c) => c.characterKind === 'NPC').length === 1 &&
      chars.filter((c) => c.characterKind === 'PLAYER').length === 2,
    `应是 **1 个 NPC + 2 个玩家**：实际 ${JSON.stringify(chars.map((c) => `${c.characterName}/${c.characterKind}`))}`
  )
  must(
    chars.every((c) => c.level === 5),
    `三张卡都应是**等级 5**：实际 ${JSON.stringify(chars.map((c) => `${c.characterName}=Lv${c.level}`))}`
  )
  must(
    chars.every((c) => typeof c.portraitUrl === 'string' && c.portraitUrl.length > 0),
    '三张卡都应带立绘（验收数据的一条硬要求）'
  )

  // ---------- ③ 三人的「物品 / 装备 / 天赋 / 技能」两两不同 ----------
  // 注：五项属性**不在 `/board` 的 CharacterView 里**（它只带等级 / 生命 / 精神 / 资源等），
  // 所以属性的「三人两两不同 + 合计 10」由后端 `DemoAcceptanceSeedTest` 直接读库断言；
  // 这里验的是界面能看到的另外三样：物品 / 天赋 / 技能清单互不相同。
  //
  // ⚠️ 玩家卡的 `GET /characters/{id}/items` **只有卡主本人能读**（店家读自己的 NPC 可以，
  // 读玩家的卡拿不到东西）。所以玩家卡要各自登录读自己的卡——两条一次性 context。
  async function itemsAsOwner(loginName, characterId) {
    const ownerCtx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const ownerPage = await ownerCtx.newPage()
    try {
      await loginOn(ownerPage, loginName, PLAYER_USER_PASSWORD)
      const held = await apiProbe(ownerPage, `/api/characters/${characterId}/items`, 'GET')
      return held.body?.data?.items ?? []
    } finally {
      await ownerCtx.close()
    }
  }

  const shapes = []
  for (const c of chars) {
    const itemRows =
      c.characterKind === 'NPC'
        ? ((await apiProbe(page, `/api/characters/${c.characterId}/items`, 'GET')).body?.data?.items ?? [])
        : await itemsAsOwner(
            c.characterName === '验收·抄书人' ? PLAYER_USER : `${PLAYER_USER}2`,
            c.characterId
          )
    const equipped = itemRows.filter((r) => !!r.equipSlot)
    const talents = c.talents ?? []
    const skills = (c.skills ?? []).filter((s) => s.status === 'EQUIPPED')
    must(
      itemRows.length > 0 && equipped.length > 0,
      `「${c.characterName}」应有物品且已装备（验收数据要求各不相同的一套）：物品 ${itemRows.length} / 已装备 ${equipped.length}`
    )
    must(talents.length > 0, `「${c.characterName}」应有天赋：实际 ${talents.length}`)
    must(skills.length > 0, `「${c.characterName}」应有已装配技能：实际 ${skills.length}`)
    shapes.push({
      name: c.characterName,
      items: itemRows.map((r) => r.itemName).sort().join('|'),
      talents: [...talents.map((t) => t.talentName)].sort().join('|'),
      skills: [...skills.map((s) => s.skillName)].sort().join('|')
    })
  }
  must(
    new Set(shapes.map((s) => s.items)).size === 3,
    `三人的**物品清单**应两两不同：${JSON.stringify(shapes.map((s) => s.items))}`
  )
  must(
    new Set(shapes.map((s) => s.talents)).size === 3,
    `三人的**天赋清单**应两两不同：${JSON.stringify(shapes.map((s) => s.talents))}`
  )
  must(
    new Set(shapes.map((s) => s.skills)).size === 3,
    `三人的**技能清单**应两两不同：${JSON.stringify(shapes.map((s) => s.skills))}`
  )

  // ---------- ④ 两个玩家都在团 ----------
  // `CampaignMemberView` 没有 `userType`（只有 loginName / nickname / status），所以按**登录名**认人：
  // 店家不是成员，成员表里只该有 demo_player 与 demo_player2 两个人。
  const members = await apiProbe(page, `/api/campaigns/${acc.campaignId}/members`, 'GET')
  const memberRows = members.body?.data ?? []
  const memberLogins = memberRows.map((m) => m.loginName).sort()
  must(
    memberRows.length === 2 && memberLogins[0] === PLAYER_USER && memberLogins[1] === `${PLAYER_USER}2`,
    `战役里应恰好有**两个玩家成员**（${PLAYER_USER} 与 ${PLAYER_USER}2）：实际 ${JSON.stringify(memberLogins)}`
  )

  // ---------- ⑤ 界面上真的能看到（不是只有接口有） ----------
  await page.goto(`${BASE}/campaigns/${acc.campaignId}`, { waitUntil: 'domcontentloaded' })
  await page.locator('[data-testid="campaign-workbench"]').waitFor({ state: 'visible', timeout: 25000 })
  await page.waitForFunction(() => {
    const el = document.querySelector('[data-testid="campaign-board-3d"]')
    return el && Number(el.getAttribute('data-token-count') ?? 0) === 3
  }, null, { timeout: 25000 })
  must(
    (await page.locator('[data-testid="board-progress-chapter"]').innerText()).includes('第一章'),
    '桌面顶部应显示进度章节 = 第一章'
  )

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `验收数据这条链路不该有未捕获异常：${errs.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '92-b63-acceptance-data.png') })
})

// =====================================================================================
// 批次 64（用户 2026-11-01 第 2 条 / 第 4 条）：桌面章节切换 + 刷新 + 主持人推进章节
//
// ⚠️ **这三条的先后顺序是判据的一部分，别调换**：
//   - 第 93 条（章节切换器）/ 第 94 条（刷新按钮）**只读**，跑多少遍都不改数据；
//   - 第 95 条（推进章节）**会改冒烟库数据**（把「验收·三章战役」的进度章往前推一章），
//     所以它**必须排最后**；前面所有依赖"进度还在第 1 章"的判据（尤其第 92 条）必须在它之前跑完。
//   - 冒烟统一用 `.\start.ps1 -Smoke -Reset -WithFrontend`：每轮从第 1 章开始。若没 -Reset
//     （上一轮已推到最后一章），第 95 条改为验「按钮禁用 + 给原因」并打提示，不会假红。
//
// 数据依据：`DemoDataSeeder` 的验收数据集（剧本 3 章 / 一章一张图 / 进度在第一章末尾），
// 桌面默认展示 = 当前进度章节 → 首轮是第 1 章。
// =====================================================================================

/** 「验收·三章战役」的 campaignId（返工造的演示数据）。 */
async function b64AcceptanceCampaignId() {
  const campaigns = await apiProbe(page, '/api/campaigns/mine', 'GET')
  const acc = (campaigns.body?.data ?? []).find((c) => c.campaignName === '验收·三章战役')
  must(
    !!acc,
    `演示库应自带「验收·三章战役」：现有 ${JSON.stringify(
      (campaigns.body?.data ?? []).map((c) => c.campaignName)
    )}`
  )
  return acc.campaignId
}

/** 读桌面聚合（可带章节号）；读不到直接抛，别让后面的断言拿 undefined 假通过。 */
async function b64Board(campaignId, chapterNo) {
  const path =
    `/api/campaigns/${campaignId}/board` + (chapterNo === undefined ? '' : `?chapterNo=${chapterNo}`)
  const resp = await apiProbe(page, path, 'GET')
  must(
    resp.status === 200 && resp.body?.code === 0,
    `读桌面聚合失败（${path}）：${resp.status}/${JSON.stringify(resp.body)}`
  )
  return resp.body.data
}

/**
 * 读画布公布的 `data-chapter-no`：**3D / 2D 两个渲染器的 canvas 都带它**（加的只读标尺）；
 * 没有画布时（该章无图的空态分支）回落到桌面根节点上的同名属性。
 */
async function b64ChapterNoFromDom() {
  return page.evaluate(() => {
    const canvas = document.querySelector(
      '[data-testid="campaign-board-3d"], [data-testid="campaign-board-canvas"]'
    )
    const el = canvas ?? document.querySelector('[data-testid="campaign-workbench"]')
    return el ? el.getAttribute('data-chapter-no') : null
  })
}

/** 等 `data-chapter-no` 变成 `want`（切章 / 推进章节后都用它；比"等 500ms 再看一眼"可靠）。 */
async function b64WaitChapterNo(want, timeout = 20000) {
  await page.waitForFunction(
    (expected) => {
      const canvas = document.querySelector(
        '[data-testid="campaign-board-3d"], [data-testid="campaign-board-canvas"]'
      )
      const el = canvas ?? document.querySelector('[data-testid="campaign-workbench"]')
      return !!el && el.getAttribute('data-chapter-no') === String(expected)
    },
    want,
    { timeout }
  )
}

/** 从章节下拉的 option 文案里取「第 N 章」的 N（读不出返回 null；用于断言不出现未来章节）。 */
function b64ChapterNoOfText(text) {
  const matched = /第\s*(\d+)\s*章/.exec(String(text))
  return matched ? Number(matched[1]) : null
}

await check('批次64：桌面章节下拉只列 1..当前进度章节，切到第 1 章后画布 data-chapter-no = 1（§64.2）', async () => {
  await ensureShopSession()
  const before = pageErrors.length
  const campaignId = await b64AcceptanceCampaignId()

  // ---------- ① 接口真值：chapterNo + chapters[]（清单由后端给，前端不许自己算范围）----------
  const board = await b64Board(campaignId)
  must(
    typeof board.chapterNo === 'number' && board.chapterNo >= 1,
    `桌面应带 chapterNo（= 当前进度章节序号）：实际 ${JSON.stringify(board.chapterNo)}`
  )
  const chapterRows = board.chapters ?? []
  must(chapterRows.length >= 1, `可切换章节清单至少 1 项：实际 ${chapterRows.length}`)
  must(
    chapterRows.length === board.chapterNo,
    `章节清单应恰好是第 1~${board.chapterNo} 章（选项数 = 当前进度章序号）：实际 ${JSON.stringify(
      chapterRows.map((c) => c.chapterNo)
    )}`
  )
  must(
    chapterRows.every((c) => c.chapterNo <= board.chapterNo),
    `清单里不得出现当前进度之后的章节（第 X 章以后不能切）：${JSON.stringify(
      chapterRows.map((c) => c.chapterNo)
    )}`
  )

  // ---------- ② 界面：打开桌面 → 读下拉选项 ----------
  await page.goto(`${BASE}/campaigns/${campaignId}`, { waitUntil: 'domcontentloaded' })
  await page.locator('[data-testid="campaign-workbench"]').waitFor({ state: 'visible', timeout: 25000 })
  const select = page.locator('[data-testid="board-chapter-select"]')
  await select.waitFor({ state: 'visible', timeout: 20000 })
  const optionTexts = await selectOptionTexts(page, select)
  must(
    optionTexts.length === board.chapterNo,
    `下拉选项数应 = 当前进度章序号 ${board.chapterNo}：实际 ${JSON.stringify(optionTexts)}`
  )
  must(
    optionTexts.every((t) => {
      const n = b64ChapterNoOfText(t)
      return n === null || n <= board.chapterNo
    }),
    `下拉不得出现第 ${board.chapterNo} 章之后的章节：${JSON.stringify(optionTexts)}`
  )
  must(
    optionTexts[0]?.includes('第 1 章'),
    `第一个选项应是第 1 章：实际 ${JSON.stringify(optionTexts)}`
  )

  // ---------- ③ 切到第 1 章 → 画布 data-chapter-no = 1 ----------
  await pickSelectByText(page, select, '第 1 章')
  await b64WaitChapterNo(1)
  must(
    (await b64ChapterNoFromDom()) === '1',
    `切到第 1 章后画布 data-chapter-no 应为 1：实际 ${await b64ChapterNoFromDom()}`
  )
  // 第 1 章有图（验收数据一章一张）→ 不该落到「这一章还没有地图」空态
  must(
    (await page.locator('[data-testid="board-chapter-empty"]').count()) === 0,
    '第 1 章有地图，不该显示「这一章还没有地图」空态'
  )
  // 地图名真的跟着章走了（不只是属性对了）：画布卡片标题 = 第一章地图名
  const canvasCardText = await page.locator('[data-testid="board-canvas-card"]').innerText()
  must(
    canvasCardText.includes('验收·第一章地图'),
    `画布应展示第 1 章的地图名「验收·第一章地图」：实际「${canvasCardText.slice(0, 120)}」`
  )

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `章节切换链路不该有未捕获异常：${errs.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '93-b64-board-chapter-switch.png') })
})

await check('批次64：桌面「刷新」带当前 chapterNo 重新拉 /board（不是整页 reload），画布内容不丢（§64.4）', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  // 承接第 93 条：此时仍在「验收·三章战役」桌面、看的是第 1 章
  const select = page.locator('[data-testid="board-chapter-select"]')
  await select.waitFor({ state: 'visible', timeout: 20000 })
  must(
    (await b64ChapterNoFromDom()) === '1',
    `第 94 条接在第 93 条后面：此时应看第 1 章，实际 ${await b64ChapterNoFromDom()}`
  )

  // 点「刷新」→ 必须**真的发一次** GET /board，且**带着当前章节号**（这正是契约 §64.4 的口径）
  const waitBoard = page.waitForResponse(
    (resp) => {
      if (resp.request().method() !== 'GET') {
        return false
      }
      const url = new URL(resp.url())
      return /\/api\/campaigns\/[^/]+\/board$/.test(url.pathname) && url.searchParams.get('chapterNo') === '1'
    },
    { timeout: 20000 }
  )
  await page.locator('[data-testid="board-refresh"]').click()
  const resp = await waitBoard
  must(resp.status() === 200, `刷新应重新拉 /board 且成功：HTTP ${resp.status()}`)
  // 刷新**不得丢掉当前章节选择**（这正是"不整页 reload"的判据）
  must(
    (await b64ChapterNoFromDom()) === '1',
    `刷新后仍应停在第 1 章：实际 ${await b64ChapterNoFromDom()}`
  )

  // 画布内容不丢：棋子数仍 > 0（第 1 章地图上落着 3 张验收卡）
  await page.waitForFunction(
    () => {
      const canvas = document.querySelector(
        '[data-testid="campaign-board-3d"], [data-testid="campaign-board-canvas"]'
      )
      return !!canvas && Number(canvas.getAttribute('data-token-count') ?? 0) > 0
    },
    null,
    { timeout: 20000 }
  )
  const stats = await b49CanvasStats(page)
  must(stats && stats.tokens > 0, `刷新后画布棋子不该丢：${JSON.stringify(stats)}`)

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `刷新链路不该有未捕获异常：${errs.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '94-b64-board-refresh.png') })
})

await check('批次64：主持人「推进章节」不结束场次把进度推到下一章，桌面默认展示新章（§64.3）——本条会改冒烟库数据，排最后', async () => {
  await ensureShopSession()
  const before = pageErrors.length
  const campaignId = await b64AcceptanceCampaignId()

  // ---------- ① 接口真值：当前进度章 + 本剧本章节列表（候选 = 当前进度之后的章）----------
  const board = await b64Board(campaignId)
  const currentNo = board.chapterNo
  must(
    typeof currentNo === 'number' && currentNo >= 1,
    `桌面应带 chapterNo（= 当前进度章节序号）：实际 ${JSON.stringify(currentNo)}`
  )
  const scenarios = await apiProbe(page, '/api/scenarios/mine', 'GET')
  const scenario = (scenarios.body?.data ?? []).find((s) => s.scenarioName === '验收·三章剧本')
  must(!!scenario, `演示库应自带剧本「验收·三章剧本」`)
  // 契约 ②.5（Lead 2026-11-01 追加）：`CampaignView.currentChapterNo` 必须与 `/board` 的 `chapterNo` 同源同值。
  // 管理页「推进章节」的候选就按它筛（字段缺失时前端有过渡兜底，但那是过渡，不该在正式判据里用到）。
  const mineResp = await apiProbe(page, '/api/campaigns/mine', 'GET')
  const accRow = (mineResp.body?.data ?? []).find((c) => c.campaignId === campaignId)
  must(!!accRow, `「验收·三章战役」应在 /campaigns/mine 里`)
  must(
    accRow.currentChapterNo === currentNo,
    `CampaignView.currentChapterNo（契约 ②.5）应与 /board 的 chapterNo 一致：` +
      `campaign=${JSON.stringify(accRow.currentChapterNo)} / board=${JSON.stringify(currentNo)}`
  )
  const chapterResp = await apiProbe(page, `/api/scenarios/${scenario.scenarioId}/chapters`, 'GET')
  const allChapters = chapterResp.body?.data ?? []
  const candidates = allChapters
    .filter((c) => (c.chapterNo ?? 0) > currentNo)
    .slice()
    .sort((a, b) => (a.chapterNo ?? 0) - (b.chapterNo ?? 0))

  await page.goto(`${BASE}/campaigns/${campaignId}/manage`, { waitUntil: 'domcontentloaded' })
  const advanceBtn = page.locator('[data-testid="campaign-advance-chapter"]')
  await advanceBtn.waitFor({ state: 'visible', timeout: 20000 })

  if (candidates.length === 0) {
    // 冒烟库没 -Reset（上一轮已把进度推到最后一章）：没有可推进的章节 → 按钮必须**禁用并给原因**。
    // 这条在「已是最后一章」时同样成立（页面读 `CampaignView.currentChapterNo` 判候选，契约 ②.5）。
    await page
      .locator('[data-testid="campaign-advance-chapter-blocked"]')
      .waitFor({ state: 'visible', timeout: 20000 })
    must(
      await advanceBtn.isDisabled(),
      `当前已是最后一章（第 ${currentNo} 章），没有可推进的章节，「推进章节」应禁用`
    )
    must(
      board.chapters.length === currentNo,
      `已是最后一章时章节清单仍应是 1~${currentNo}：实际 ${JSON.stringify(board.chapters.map((c) => c.chapterNo))}`
    )
    console.log(
      `（提示）冒烟库已推到最后一章（第 ${currentNo} 章）：第 95 条验的是「按钮禁用 + 给原因」，` +
        '要完整验推进正路请用 .\\start.ps1 -Smoke -Reset -WithFrontend'
    )
    return
  }

  const nextNo = candidates[0].chapterNo
  await page.waitForFunction(
    () => {
      const btn = document.querySelector('[data-testid="campaign-advance-chapter"]')
      return !!btn && !btn.disabled
    },
    null,
    { timeout: 20000 }
  )
  must(!(await advanceBtn.isDisabled()), `还有第 ${nextNo} 章可推进，「推进章节」不该禁用`)

  // ---------- ② 弹窗：候选只列当前进度之后 → 选下一章 → 确认 ----------
  await advanceBtn.click()
  const dialog = page.locator('[data-testid="campaign-advance-dialog"]')
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  must(
    (await dialog.locator('[data-testid="campaign-advance-current"]').innerText()).includes(`第 ${currentNo} 章`),
    `弹窗应显示当前进度 = 第 ${currentNo} 章`
  )
  const advanceSelect = dialog.locator('[data-testid="campaign-advance-select"]')
  const optionTexts = await selectOptionTexts(page, advanceSelect)
  must(
    optionTexts.length === candidates.length,
    `候选章节应只剩当前进度之后的 ${candidates.length} 章：实际 ${JSON.stringify(optionTexts)}`
  )
  must(
    optionTexts[0]?.includes(`第 ${nextNo} 章`),
    `第一条候选应是第 ${nextNo} 章：实际 ${JSON.stringify(optionTexts)}`
  )
  must(
    optionTexts.every((t) => {
      const n = b64ChapterNoOfText(t)
      return n === null || n > currentNo
    }),
    `候选里不该出现当前进度章或更早的章：实际 ${JSON.stringify(optionTexts)}`
  )

  const waitPut = page.waitForResponse(
    (resp) => resp.request().method() === 'PUT' && resp.url().includes(`/api/campaigns/${campaignId}/current-chapter`),
    { timeout: 20000 }
  )
  await pickSelectByText(page, advanceSelect, `第 ${nextNo} 章`)
  await dialog.locator('[data-testid="campaign-advance-submit"]').click()
  const putResp = await waitPut
  must(putResp.status() === 200, `推进章节应成功：HTTP ${putResp.status()}`)
  const putBody = await putResp.json()
  must(
    putBody?.data?.currentChapterNo === nextNo,
    `推进回执应是第 ${nextNo} 章：${JSON.stringify(putBody)}`
  )
  await dialog.waitFor({ state: 'hidden', timeout: 15000 })

  // ---------- ③ 桌面「立刻」跟着变：下拉多出一项、默认展示新章地图 ----------
  await page.goto(`${BASE}/campaigns/${campaignId}`, { waitUntil: 'domcontentloaded' })
  await page.locator('[data-testid="campaign-workbench"]').waitFor({ state: 'visible', timeout: 25000 })
  const boardSelect = page.locator('[data-testid="board-chapter-select"]')
  await boardSelect.waitFor({ state: 'visible', timeout: 20000 })
  await b64WaitChapterNo(nextNo)
  must(
    (await b64ChapterNoFromDom()) === String(nextNo),
    `推进后桌面 data-chapter-no 应为 ${nextNo}：实际 ${await b64ChapterNoFromDom()}`
  )
  const afterOptionTexts = await selectOptionTexts(page, boardSelect)
  must(
    afterOptionTexts.length === nextNo,
    `推进后章节下拉应有 ${nextNo} 项（第 1~${nextNo} 章）：实际 ${JSON.stringify(afterOptionTexts)}`
  )
  must(
    afterOptionTexts.some((t) => t.includes(`第 ${nextNo} 章`)),
    `推进后下拉应出现第 ${nextNo} 章：实际 ${JSON.stringify(afterOptionTexts)}`
  )
  const afterBoard = await b64Board(campaignId)
  must(
    afterBoard.chapterNo === nextNo,
    `推进后默认展示的章节应是第 ${nextNo} 章：实际 ${afterBoard.chapterNo}`
  )

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `推进章节链路不该有未捕获异常：${errs.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '95-b64-advance-chapter.png') })
})

// =====================================================================================
// 批次 65（正本：`docs/业务规则契约.md` §18.1 / `docs/接口契约.md` §57.7 第 3 条 /
// `.probe/BATCH65-CONTRACT.md` §4.2）：**回合是战役层的统一概念，不区分战斗回合与非战斗回合**。
//
// 数据依据：`验收·三章战役`（`DemoDataSeeder`）——**没有进行中的战斗、`turn_order` 全空**
// （= 先手未结算）、1 张店家 NPC + 2 张玩家卡。这正是旧实现翻车的现场：
// 移动按钮亮着却报「当前不能行动」，物品 / 技能 / 攻击 / 对话 / 结束回合全灰，换章落位被拦。
//
// ⚠️ **顺序**（与既有三条同一纪律）：前三条**只读**（最多把「移动 / 对话」模式点开，
//   不发任何写请求），第 4 条（换章落位）**会改冒烟库数据**（把店家 NPC 搬到第 2 章并结束它
//   本回合），所以它**必须排最后**；跑完请用 `.\start.ps1 -Smoke -Reset -WithFrontend` 重建。
// =====================================================================================

/** 验收战役里**属于店家**的那张 NPC 卡（`DemoDataSeeder`：恰好 1 个 NPC，卡主 = `demo_shop`）。 */
function b65ShopNpcCard(board) {
  return (board.characters ?? []).find((c) => c.characterKind === 'NPC' && c.status === 'ACTIVE') ?? null
}

/**
 * 在「第 1 章 ~ 当前进度章」里找**店家 NPC 已放位**的那一章（= 桌面能给出移动起点的那一章）。
 *
 * 为什么不用固定第 1 章：上一轮没 `-Reset` 时，第 4 条判据会把 NPC 换到第 2 章——按它**实际站的那章**
 * 去找，才不会把「冒烟库没重建」误报成「面板坏了」。找不到返回 `null`（调用方给明确红）。
 */
async function b65ShopNpcChapter(campaignId, progressNo) {
  for (let no = 1; no <= progressNo; no += 1) {
    const chapterBoard = await b64Board(campaignId, no)
    const npc = b65ShopNpcCard(chapterBoard)
    if (npc && npc.rowNo !== null && npc.colNo !== null) {
      return { chapterNo: no, npc, board: chapterBoard }
    }
  }
  return null
}

/** 打开验收战役桌面并**切到指定章**（等待 `data-chapter-no` 变成目标，不靠固定 sleep）。 */
async function b65OpenBoardAtChapter(campaignId, chapterNo) {
  await page.goto(`${BASE}/campaigns/${campaignId}`, { waitUntil: 'domcontentloaded' })
  await page.locator('[data-testid="campaign-workbench"]').waitFor({ state: 'visible', timeout: 25000 })
  const select = page.locator('[data-testid="board-chapter-select"]')
  await select.waitFor({ state: 'visible', timeout: 20000 })
  if ((await b64ChapterNoFromDom()) !== String(chapterNo)) {
    await pickSelectByText(page, select, `第 ${chapterNo} 章`)
    await b64WaitChapterNo(chapterNo)
  }
  return select
}

await check('批次65：无战斗、先手未结算时「移动」按钮可点 → 点进移动模式（board-move-panel 可见），不再弹「当前不能行动」（契约 §1.2 / §1.3 / §4.2 第 1 条）', async () => {
  await ensureShopSession()
  const before = pageErrors.length
  const campaignId = await b64AcceptanceCampaignId()
  const progressBoard = await b64Board(campaignId)
  const progressNo = progressBoard.chapterNo
  must(
    typeof progressNo === 'number' && progressNo >= 1,
    `验收战役桌面应带 chapterNo（当前进度章）：实际 ${JSON.stringify(progressNo)}`
  )

  // ---------- ① 数据前置（就是这条判据要守的现场，不是"环境假设"）----------
  const target = await b65ShopNpcChapter(campaignId, progressNo)
  must(
    !!target,
    `验收数据里店家 NPC 应在第 1~${progressNo} 章之一的图上有位置（DemoDataSeeder 造的数据）；` +
      '找不到说明冒烟库不干净——请用 .\\start.ps1 -Smoke -Reset -WithFrontend 重建'
  )
  const { chapterNo: viewChapterNo, npc, board: chapterBoard } = target
  must(
    !chapterBoard.battle,
    `验收数据应**没有进行中的战斗**：实际 ${JSON.stringify(chapterBoard.battle)}`
  )
  must(
    chapterBoard.currentActorCampaignCharacterId === null,
    '验收数据应是 `turn_order` 全空（先手未结算）→ 战役层没有当前行动者；' +
      `实际 currentActorCampaignCharacterId=${JSON.stringify(chapterBoard.currentActorCampaignCharacterId)}` +
      '（若不是 null，说明冒烟库已被上一轮改过，请 -Smoke -Reset 重建）'
  )
  must(
    (chapterBoard.characters ?? []).every((c) => c.turnOrder === null || c.turnOrder === undefined),
    `验收数据应所有角色 turnOrder 为空（先手未结算）：实际 ${JSON.stringify(
      (chapterBoard.characters ?? []).map((c) => `${c.characterName}=${c.turnOrder}`)
    )}`
  )
  const meResp = await apiProbe(page, '/api/users/me', 'GET')
  const me = meResp.body?.data ?? {}
  must(
    !!npc.ownerUserId && npc.ownerUserId === me.userId,
    `验收数据的那张 NPC 卡应属于店家账号（店家才能操作它）：npc.ownerUserId=${JSON.stringify(
      npc.ownerUserId
    )} / me.userId=${JSON.stringify(me.userId)}`
  )

  // ---------- ② 打开桌面（切到 NPC 站的那一章）→ 移动按钮可点 ----------
  await b65OpenBoardAtChapter(campaignId, viewChapterNo)
  // 旧口径在「无战斗」时要求 exploreActor 才开面板；这里断的就是**面板有行动者就能点**（§1.2）。
  must(
    (await page.locator('[data-testid="board-panel-blocked"]').count()) === 0,
    '无战斗 / 先手未结算时不该出现「面板不可用」的 info 条（panelBlockedReason 应为空串，契约 §1.2）'
  )
  const moveButton = page.locator('[data-testid="board-move-button"]')
  await moveButton.waitFor({ state: 'visible', timeout: 20000 })
  must(
    await moveButton.isEnabled(),
    '无战斗 / 先手未结算时「移动」按钮必须可点（panelEnabled 不再要求 exploreActor，契约 §1.2）'
  )

  // ---------- ③ 点「移动」→ 进入移动模式，且不弹旧口径的「当前不能行动」 ----------
  await moveButton.click()
  await page.locator('[data-testid="board-move-panel"]').waitFor({ state: 'visible', timeout: 15000 })
  const toasts = (await page.locator('.el-message').allInnerTexts()).map((t) => t.replace(/\s+/g, ' ').trim())
  must(
    toasts.every((t) => !t.includes('当前不能行动')),
    `点「移动」不该报「当前不能行动」（旧口径把 move 也拿 actorOperable 拦了）：实际 toast=${JSON.stringify(toasts)}`
  )
  // 只读纪律：只进入模式，**没有**点格子 → 不该出现二次确认条，也没有发任何移动写请求
  must(
    (await page.locator('[data-testid="board-path-confirm"]').count()) === 0,
    '只点「移动」不该出现「确认移动」条（那是点了目标格之后才有的），本条判据不写数据'
  )
  // 移动的行动者必须 = 面板行动者（契约 §1.3）：面板头部的卡名与体力条的数字都得是**这张 NPC** 的。
  // 若移动者仍由 `exploreActor` 决定，这里会显示「图上站着的另一张卡」的名字 / 体力。
  const panelActorName = ((await page.locator('[data-testid="board-panel-actor"]').innerText().catch(() => '')) ?? '')
    .replace(/\s+/g, ' ')
    .trim()
  must(
    panelActorName === (npc.characterName ?? npc.campaignCharacterId),
    `面板头部应显示面板行动者「${npc.characterName ?? npc.campaignCharacterId}」：实际「${panelActorName}」`
  )
  if (typeof npc.staminaPoint === 'number') {
    await page
      .waitForFunction(
        (want) => (document.querySelector('[data-testid="board-stamina"]')?.textContent ?? '').trim() === want,
        String(npc.staminaPoint),
        { timeout: 15000 }
      )
      .catch(() => undefined)
    const staminaText = ((await page.locator('[data-testid="board-stamina"]').innerText()) ?? '').trim()
    must(
      staminaText === String(npc.staminaPoint),
      `移动模式的体力应显示面板行动者「${npc.characterName}」的体力（${npc.staminaPoint}）：实际「${staminaText}」` +
        '——数字不符说明移动者不是面板行动者（契约 §1.3 的「会把 B 挪走」就是这条）'
    )
  }
  const errs = pageErrors.slice(before)
  must(errs.length === 0, `移动模式这条链路不该有未捕获异常：${errs.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '96-b65-move-mode.png') })
})

await check('批次65：无战斗时「结束回合」「对话」（以及物品 / 技能）按钮按条件可用，不再全灰（契约 §1.2 / §4.2 第 2 条）', async () => {
  await ensureShopSession()
  const before = pageErrors.length
  const campaignId = await b64AcceptanceCampaignId()
  const progressNo = (await b64Board(campaignId)).chapterNo
  const target = await b65ShopNpcChapter(campaignId, progressNo)
  must(!!target, '验收数据里应能找到已放位的店家 NPC（冒烟库不干净时请 -Smoke -Reset 重建）')
  await b65OpenBoardAtChapter(campaignId, target.chapterNo)

  const endTurn = page.locator('[data-testid="board-end-turn"]')
  await endTurn.waitFor({ state: 'visible', timeout: 20000 })
  must(
    !(await endTurn.isDisabled()),
    '无战斗 / 先手未结算时「结束回合」必须未禁用（canEndTurn 改看 panelActor，契约 §1.2）' +
      '——若上一轮没 -Reset，回合可能已被改过，请用 -Smoke -Reset 重建'
  )
  const sayButton = page.locator('[data-testid="board-say-button"]')
  await sayButton.waitFor({ state: 'visible', timeout: 15000 })
  must(
    !(await sayButton.isDisabled()),
    '无战斗 / 先手未结算时「对话」必须未禁用（canSay = actorOperable，动作不区分战斗回合，契约 §1.2）'
  )
  // 物品 / 技能与「对话」同一判据（actorOperable）；攻击还要看目标距离，条件不满足时允许灰，所以不断言它
  for (const [testid, label] of [
    ['board-item-button', '使用物品'],
    ['board-skill-button', '使用技能']
  ]) {
    const button = page.locator(`[data-testid="${testid}"]`)
    await button.waitFor({ state: 'visible', timeout: 15000 })
    must(!(await button.isDisabled()), `无战斗 / 先手未结算时「${label}」必须未禁用（actorOperable，契约 §1.2）`)
  }

  // 面板绑的应是**可操作的那张卡**（店家自己的 NPC），不是空 / 别人的卡（§1.2 panelCharacter）
  const panelActorText = ((await page.locator('[data-testid="board-panel-actor"]').innerText().catch(() => '')) ?? '')
    .replace(/\s+/g, ' ')
    .trim()
  must(
    panelActorText === (target.npc.characterName ?? target.npc.campaignCharacterId),
    `面板头部应显示面板行动者「${target.npc.characterName ?? target.npc.campaignCharacterId}」：实际「${panelActorText}」`
  )
  const turnInfo = ((await page.locator('[data-testid="board-turn-info"]').innerText()) ?? '').trim()
  must(turnInfo.includes('本回合已行动'), `面板应显示「本回合已行动 N 次」：实际「${turnInfo}」`)

  // 只读地验证「对话」模式真的能进（不发 SAY：不发请求、不写库）
  await sayButton.click()
  await page.locator('[data-testid="board-say-panel"]').waitFor({ state: 'visible', timeout: 15000 })
  await sayButton.click()
  await page.locator('[data-testid="board-say-panel"]').waitFor({ state: 'hidden', timeout: 15000 })

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `按钮可用性这条链路不该有未捕获异常：${errs.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '97-b65-panel-buttons.png') })
})

await check('批次65：无战斗面板说明陈述实际行为，无「探索站位模式」「无战斗时桌面只读」等自造词（契约 §1.5 / §4.2 第 4 条）', async () => {
  await ensureShopSession()
  const before = pageErrors.length
  const campaignId = await b64AcceptanceCampaignId()
  const dataBoard = await b64Board(campaignId)
  const progressNo = dataBoard.chapterNo
  const target = await b65ShopNpcChapter(campaignId, progressNo)
  must(!!target, '验收数据里应能找到已放位的店家 NPC（冒烟库不干净时请 -Smoke -Reset 重建）')
  await b65OpenBoardAtChapter(campaignId, target.chapterNo)

  const hint = page.locator('[data-testid="board-panel-explore-hint"]')
  await hint.waitFor({ state: 'visible', timeout: 20000 })
  const hintText = ((await hint.innerText()) ?? '').replace(/\s+/g, ' ').trim()
  // §1.5：陈述实际行为——没有进行中的战斗、点格可移动、绿色是可达格
  must(
    hintText.includes('没有进行中的战斗'),
    `无战斗面板说明应陈述「没有进行中的战斗」这一实际状态：实际「${hintText}」`
  )
  must(
    hintText.includes('绿色是可达格'),
    `无战斗面板说明应说明可达格高亮（绿色是可达格）：实际「${hintText}」`
  )
  // 行动顺序未排（turn_order 全空）时还要点名这条状态（§1.5 的例子）——按接口读数判，不靠固定数据。
  // （契约 §2.3）：无战斗分支把「先手未结算」改成「行动顺序未排」（「先手」是战斗词，
  // 没战斗可结算时该说「行动顺序」），所以这里跟着改；同时**反向断言**不再出现的战斗词。
  const unresolved =
    dataBoard.currentActorCampaignCharacterId === null &&
    (dataBoard.characters ?? []).every((c) => c.turnOrder === null || c.turnOrder === undefined)
  if (unresolved) {
    must(
      hintText.includes('行动顺序未排'),
      `行动顺序未排（turn_order 全空）时面板说明应点名「行动顺序未排」（批次 66 / 契约 §2.3）：实际「${hintText}」`
    )
    must(
      !hintText.includes('先手未结算'),
      `无战斗的面板说明不该再用战斗词「先手未结算」（批次 66 / 契约 §2.3）：实际「${hintText}」`
    )
  }

  // 全站可见文案不得出现自造词（2026-11-01 用户明确否掉的两条）
  const workbenchText = ((await page.locator('[data-testid="campaign-workbench"]').innerText()) ?? '')
    .replace(/\s+/g, ' ')
    .trim()
  for (const banned of ['探索站位模式', '无战斗时桌面只读', '当前不能行动']) {
    must(
      !workbenchText.includes(banned),
      `桌面可见文案里不该出现「${banned}」（自造状态名 / 旧口径兜底文案，契约 §1.5）`
    )
  }

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `文案这条链路不该有未捕获异常：${errs.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '98-b65-copy.png') })
})

await check('批次65：无战斗、先手未结算时「换章落位」可点 → 弹窗确认 200 → 角色只落在第 2 章图上（契约 §1.4 / §4.2 第 3 条）——本条会改冒烟库数据，排最后', async () => {
  await ensureShopSession()
  const before = pageErrors.length
  const campaignId = await b64AcceptanceCampaignId()
  const progressNo = (await b64Board(campaignId)).chapterNo
  // 本条接在「推进章节」后面：进度章必须 ≥ 2（换到第 2 章才不越界）
  must(
    typeof progressNo === 'number' && progressNo >= 2,
    `本条接在第 95 条「推进章节」后面：进度章应 ≥ 第 2 章；实际第 ${JSON.stringify(progressNo)} 章` +
      '——若冒烟库没 -Reset 重跑，请用 .\\start.ps1 -Smoke -Reset -WithFrontend'
  )
  const target = await b65ShopNpcChapter(campaignId, progressNo)
  must(!!target, '验收数据里应能找到已放位的店家 NPC（冒烟库不干净时请 -Smoke -Reset 重建）')
  const npc = target.npc

  // ---------- ① 选第 2 章图上一个「能落」的格：可通行 + 不在建筑里 + 没有别人 ----------
  const ch2Board = await b64Board(campaignId, 2)
  must(!!ch2Board.mapId, `第 2 章应有地图（验收数据：第二章地图已建）：实际 mapId=${JSON.stringify(ch2Board.mapId)}`)
  const buildingKeys = new Set(
    (ch2Board.buildings ?? []).flatMap((b) => (b.cells ?? []).map((c) => `${c.rowNo},${c.colNo}`))
  )
  const otherKeys = new Set(
    (ch2Board.characters ?? [])
      .filter(
        (c) =>
          c.campaignCharacterId !== npc.campaignCharacterId && c.rowNo !== null && c.colNo !== null
      )
      .map((c) => `${c.rowNo},${c.colNo}`)
  )
  const npcOnCh2 = (ch2Board.characters ?? []).find((c) => c.campaignCharacterId === npc.campaignCharacterId) ?? null
  const dest = (ch2Board.cells ?? []).find(
    (cell) =>
      cell.passable === 1 &&
      !buildingKeys.has(`${cell.rowNo},${cell.colNo}`) &&
      !otherKeys.has(`${cell.rowNo},${cell.colNo}`) &&
      // 同一章换位时别选自己脚下（那不是"换章落位"要验的东西）
      !(npcOnCh2 && npcOnCh2.rowNo === cell.rowNo && npcOnCh2.colNo === cell.colNo)
  )
  must(
    !!dest,
    `第 2 章图上应有一个可通行、不在建筑里、且没有别人的空格（后端前置：目标格可通行 / 不被建筑占位 / 没人）：` +
      `cells=${(ch2Board.cells ?? []).length} / buildings=${buildingKeys.size} / occupied=${otherKeys.size}`
  )

  // ---------- ② 桌面：换章落位按钮可点（旧口径在这里回「当前没有可行动的角色」并禁用）----------
  await b65OpenBoardAtChapter(campaignId, target.chapterNo)
  const transferButton = page.locator('[data-testid="board-transfer-chapter"]')
  await transferButton.waitFor({ state: 'visible', timeout: 20000 })
  must(
    !(await transferButton.isDisabled()),
    '无战斗 / 先手未结算时「换章落位」必须可点（transferBlockedReason 只看非店家 / 桌面没加载，契约 §1.4）' +
      '——禁用说明仍在按 campaignActor 拦'
  )
  must(
    (await page.locator('[data-testid="board-transfer-chapter-blocked"]').count()) === 0,
    '「换章落位」旁边不该再显示「当前没有可行动的角色」这类原因（契约 §1.4 删掉了这条）'
  )

  // ---------- ③ 弹窗：角色 = 面板行动者 → 选第 2 章 → 填目标格 → 确认 ----------
  await transferButton.click()
  const dialog = page.locator('[data-testid="board-transfer-dialog"]')
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  const actorText = ((await dialog.locator('[data-testid="board-transfer-actor"]').innerText()) ?? '')
    .replace(/\s+/g, ' ')
    .trim()
  must(
    actorText === (npc.characterName ?? npc.campaignCharacterId),
    `弹窗里的角色应是面板行动者「${npc.characterName ?? npc.campaignCharacterId}」：实际「${actorText}」`
  )
  const transferSelect = dialog.locator('[data-testid="board-transfer-chapter-select"]')
  const optionTexts = await selectOptionTexts(page, transferSelect)
  must(
    optionTexts.some((t) => t.includes('第 2 章')),
    `换章落位的章节下拉应列出第 2 章：实际 ${JSON.stringify(optionTexts)}`
  )
  await pickSelectByText(page, transferSelect, '第 2 章')
  // el-input-number 的 testid 落在根 div 上，真正的输入框是它内部的 input（0 起的行列，与「站位」同口径）
  const rowInput = dialog.locator('[data-testid="board-transfer-row"] input')
  const colInput = dialog.locator('[data-testid="board-transfer-col"] input')
  await rowInput.fill(String(dest.rowNo))
  await rowInput.press('Tab')
  await colInput.fill(String(dest.colNo))
  await colInput.press('Tab')
  must(
    (await rowInput.inputValue()) === String(dest.rowNo) && (await colInput.inputValue()) === String(dest.colNo),
    `行列输入框应被填成 (${dest.rowNo}, ${dest.colNo})：实际 (${await rowInput.inputValue()}, ${await colInput.inputValue()})`
  )

  const transferPath = `/api/campaigns/${campaignId}/actions/transfer-chapter`
  const waitTransfer = page.waitForResponse(
    (r) => r.request().method() === 'POST' && new URL(r.url()).pathname === transferPath,
    { timeout: 25000 }
  )
  await dialog.locator('[data-testid="board-transfer-submit"]').click()
  const transferResp = await waitTransfer
  const transferBody = await transferResp.json()
  must(
    transferResp.status() === 200 && transferBody?.code === 0,
    `换章落位应成功（200 / code 0）：${transferResp.status()} / ${JSON.stringify(transferBody)}` +
      '——40902 = 后端仍在旧口径（还没结算行动顺序，契约 §2 要删这条分支）；' +
      '40948 = 还没轮到 / 40950 = 本回合已行动 / 40952 = 该章还没推进到 / 40000 = 目标格不可用 / 40913 = 该格有人'
  )
  must(
    transferBody.data?.chapterNo === 2 &&
      transferBody.data?.rowNo === dest.rowNo &&
      transferBody.data?.colNo === dest.colNo,
    `回执应是第 2 章 (${dest.rowNo}, ${dest.colNo})：实际 ${JSON.stringify(transferBody.data)}`
  )
  await dialog.waitFor({ state: 'hidden', timeout: 15000 })

  // ---------- ④ 真值复核：角色只落在第 2 章图上（第 1 章图上没有 = 全局唯一） ----------
  const chapters = (await b64Board(campaignId)).chapters ?? []
  const mappedChapters = chapters.filter((c) => c.hasMap)
  must(
    mappedChapters.length >= 2,
    `验收战役应有至少两章已建图（第 1、2 章）：实际 ${JSON.stringify(chapters.map((c) => `${c.chapterNo}:${c.hasMap}`))}`
  )
  for (const chapter of mappedChapters) {
    const chapterBoard = await b64Board(campaignId, chapter.chapterNo)
    const row = (chapterBoard.characters ?? []).find((c) => c.campaignCharacterId === npc.campaignCharacterId)
    must(!!row, `第 ${chapter.chapterNo} 章桌面聚合里应含这张角色卡：${JSON.stringify(chapterBoard.characters)}`)
    if (chapter.chapterNo === 2) {
      must(
        row.rowNo === dest.rowNo && row.colNo === dest.colNo,
        `换章后该角色应在第 2 章图的 (${dest.rowNo}, ${dest.colNo})：实际 (${row.rowNo}, ${row.colNo})`
      )
    } else {
      must(
        row.rowNo === null && row.colNo === null,
        `角色在 N 章图上就不该在别的章图上：第 ${chapter.chapterNo} 章仍有位置 (${row.rowNo}, ${row.colNo})`
      )
    }
  }
  must(
    (ch2Board.characters ?? []).some((c) => c.campaignCharacterId === npc.campaignCharacterId),
    '第 2 章桌面聚合里应有这张角色卡（换章前后 characters[] 都含本战役全部在用卡）'
  )

  // ---------- ⑤ 战役层流水：写一条 `TRANSFER_CHAPTER` + 一条 `END_TURN`（契约 §2 / §64.4）----------
  const actionRows = (
    await apiProbe(page, `/api/campaigns/${campaignId}/actions`, 'GET')
  ).body?.data ?? []
  must(
    actionRows.some(
      (a) => a.actionType === 'TRANSFER_CHAPTER' && a.actorCampaignCharacterId === npc.campaignCharacterId
    ),
    `行动流水里应有换章记录（TRANSFER_CHAPTER）：实际 ${JSON.stringify(
      actionRows.slice(-5).map((a) => `${a.actionType}/${a.actorCampaignCharacterId}`)
    )}`
  )
  must(
    actionRows.some((a) => a.actionType === 'END_TURN' && a.actorCampaignCharacterId === npc.campaignCharacterId),
    '行动流水里应有该角色的 END_TURN（换章会结束它本回合，契约 §64.4）'
  )

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `换章落位这条链路不该有未捕获异常：${errs.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '99-b65-transfer-chapter.png') })
})

// =====================================================================================
// 契约 §18.1 #4 / 待办 D85：
// 主持人「结算行动顺序」——**不建战斗**也能把战役层 `turn_order` 排出来。
//
// 为什么它是本批的收口判据：`验收·三章战役`**没有战斗**、`turn_order` 全空（先手未结算）；
// 旧实现唯一写 `turn_order` 的路径是「建战斗 → 结算先手」，所以这张桌面永远停在「行动顺序未排」。
// 本批加主持人入口：点一下 → 回合条变「轮到：X」→ `/board` 的当前行动者与全场 `turnOrder` 都落地。
//
// ⚠️ 本条**会改冒烟库数据**（写 `turn_order`），所以**必须排最后**（在换章落位之后）；
//    跑完请用 `.\start.ps1 -Smoke -Reset -WithFrontend` 重建冒烟库。
// =====================================================================================

await check('批次66：主持人「结算行动顺序」→ 回合条从「行动顺序未排」变「轮到：」，/board 当前行动者非空且全场 turnOrder 非空（契约 §2.2 / §2.3 / §2.4）——本条会改冒烟库数据，排最后', async () => {
  await ensureShopSession()
  const before = pageErrors.length
  const campaignId = await b64AcceptanceCampaignId()

  // ---------- ① 数据前置：验收战役无战斗 + 从未结算过行动顺序（turn_order 全空）----------
  const boardBefore = await b64Board(campaignId)
  must(
    !boardBefore.battle,
    `验收数据应**没有进行中的战斗**（本条断的是无战斗分支）：实际 ${JSON.stringify(boardBefore.battle)}`
  )
  const charsBefore = boardBefore.characters ?? []
  must(charsBefore.length > 0, '验收战役应有在用的角色卡（后端前置：没有在用角色卡 → 40902）')
  must(
    charsBefore.every((c) => c.turnOrder === null || c.turnOrder === undefined),
    '本条的前置是 `turn_order` **全空**（从未结算过行动顺序）：实际 ' +
      JSON.stringify(charsBefore.map((c) => `${c.characterName}=${c.turnOrder}`)) +
      '——若冒烟库没 -Reset 重跑，请用 .\\start.ps1 -Smoke -Reset -WithFrontend'
  )
  must(
    boardBefore.currentActorCampaignCharacterId === null,
    '`turn_order` 全空时战役层当前行动者应为 null：实际 ' +
      JSON.stringify(boardBefore.currentActorCampaignCharacterId)
  )

  // ---------- ② 打开桌面：回合条应写「行动顺序未排（点「结算行动顺序」）」 ----------
  await page.goto(`${BASE}/campaigns/${campaignId}`, { waitUntil: 'domcontentloaded' })
  await page.locator('[data-testid="campaign-workbench"]').waitFor({ state: 'visible', timeout: 25000 })
  const roundTextBefore = await b35WaitText(
    page,
    page.locator('[data-testid="board-round-text"]'),
    (t) => t.includes('行动顺序未排'),
    '无战斗且 turn_order 全空时回合条应写「行动顺序未排」（契约 §2.3）'
  )
  must(
    roundTextBefore.includes('结算行动顺序'),
    `回合条应提示去点「结算行动顺序」：实际「${roundTextBefore}」`
  )
  must(!roundTextBefore.includes('轮到：'), `还没结算时回合条不该写「轮到：」：实际「${roundTextBefore}」`)

  // ---------- ③ 主持区入口：按钮可点 + 说明条写「可用」口径（不是不可用原因）----------
  const settleButton = page.locator('[data-testid="board-settle-initiative"]')
  await settleButton.waitFor({ state: 'visible', timeout: 20000 })
  must(
    await settleButton.isEnabled(),
    '无战斗 / 有在用角色卡时「结算行动顺序」必须可点（settleInitiativeBlockedReason 只看店家 / 桌面 / ONGOING / 角色卡，契约 §2.2）'
  )
  const noteText = (
    (await page.locator('[data-testid="board-settle-initiative-note"]').innerText().catch(() => '')) ?? ''
  )
    .replace(/\s+/g, ' ')
    .trim()
  must(
    noteText.includes('重新排全场行动顺序') && noteText.includes('可重复点'),
    `可用时说明条应写「按敏捷 → 力量 → 体质 → 魅力 → 精神重新排全场行动顺序；可重复点」：实际「${noteText}」`
  )

  // ---------- ④ 点按钮 → `POST /campaigns/{id}/initiative` 200 ----------
  const initiativePath = `/api/campaigns/${campaignId}/initiative`
  const waitSettle = page.waitForResponse(
    (r) => r.request().method() === 'POST' && new URL(r.url()).pathname === initiativePath,
    { timeout: 25000 }
  )
  await settleButton.click()
  const settleResp = await waitSettle
  const settleBody = await settleResp.json()
  must(
    settleResp.status() === 200 && settleBody?.code === 0,
    `结算行动顺序应成功（200 / code 0）：${settleResp.status()} / ${JSON.stringify(settleBody)}` +
      '——40902 = 战役非 ONGOING / 没有在用角色卡；40942 = 待审窗口；40302 = 不是本战役店家；40411 = 战役不可见'
  )
  const settled = settleBody.data ?? {}
  must(
    Array.isArray(settled.order) && settled.order.length === charsBefore.length,
    `响应 order 应覆盖全场在用角色卡（${charsBefore.length} 张）：实际 ${JSON.stringify(settled.order)}`
  )
  const settledOrders = settled.order.map((e) => e.turnOrder).sort((a, b) => a - b)
  must(
    settledOrders.every((v, i) => v === i + 1),
    `响应 order 的 turnOrder 应是 1..${settled.order.length} 且不重复：实际 ${JSON.stringify(settledOrders)}`
  )

  // 成功 toast（契约 §2.2）：「已结算行动顺序：轮到 X」——桌面是异步装配的，轮询一小会儿再读
  let settleToastText = ''
  for (let i = 0; i < 50 && !settleToastText; i += 1) {
    const messages = (await page.locator('.el-message').allInnerTexts().catch(() => [])) ?? []
    settleToastText =
      messages.map((t) => t.replace(/\s+/g, ' ').trim()).find((t) => t.includes('已结算行动顺序')) ?? ''
    if (!settleToastText) {
      await page.waitForTimeout(100)
    }
  }
  must(
    /已结算行动顺序：轮到\s*\S/.test(settleToastText),
    `成功后应有 toast「已结算行动顺序：轮到 X」（契约 §2.2）：实际「${settleToastText}」`
  )

  // ---------- ⑤ 界面真值：回合条变「轮到：X」 ----------
  const roundTextAfter = await b35WaitText(
    page,
    page.locator('[data-testid="board-round-text"]'),
    (t) => t.includes('轮到：'),
    '结算成功后回合条应写「轮到：X」（契约 §2.3）'
  )
  must(
    !roundTextAfter.includes('行动顺序未排'),
    `结算成功后回合条不该再写「行动顺序未排」：实际「${roundTextAfter}」`
  )

  // ---------- ⑥ 接口真值：/board 与响应同源 ----------
  const boardAfter = await b64Board(campaignId)
  must(
    !!boardAfter.currentActorCampaignCharacterId,
    '结算后 `/board`.currentActorCampaignCharacterId 应非空（契约 §2.4）：实际 ' +
      JSON.stringify(boardAfter.currentActorCampaignCharacterId) +
      '——本条接在批次 65「换章落位」之后，那张 NPC 已 END_TURN，结算后当前行动者应是别的卡；' +
      '若为 null 说明本回合所有角色都已行动（冒烟库不干净时请 -Smoke -Reset 重建）'
  )
  must(
    boardAfter.currentActorCampaignCharacterId === settled.currentActorCampaignCharacterId,
    '响应与 /board 的当前行动者应同源同值：响应 ' +
      JSON.stringify(settled.currentActorCampaignCharacterId) +
      ' / board ' +
      JSON.stringify(boardAfter.currentActorCampaignCharacterId)
  )
  const charsAfter = boardAfter.characters ?? []
  must(charsAfter.length > 0, '结算后 /board.characters 不应为空')
  must(
    charsAfter.every((c) => typeof c.turnOrder === 'number'),
    '结算后所有角色都应带 turnOrder（1..n）：实际 ' +
      JSON.stringify(charsAfter.map((c) => `${c.characterName}=${c.turnOrder}`))
  )
  const ordersAfter = charsAfter.map((c) => c.turnOrder).sort((a, b) => a - b)
  must(
    ordersAfter.every((v, i) => v === i + 1),
    `结算后 turn_order 应恰好是 1..${charsAfter.length}：实际 ${JSON.stringify(ordersAfter)}`
  )
  // 回合条里的 X 必须是**当前行动者的名字**（不是 id / 占位）
  const currentActorRow =
    charsAfter.find((c) => c.campaignCharacterId === boardAfter.currentActorCampaignCharacterId) ?? null
  if (currentActorRow?.characterName) {
    must(
      roundTextAfter.includes(currentActorRow.characterName),
      `回合条「轮到：X」的 X 应是当前行动者「${currentActorRow.characterName}」：实际「${roundTextAfter}」`
    )
  }

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `结算行动顺序这条链路不该有未捕获异常：${errs.join(' | ')}`)
  await page.screenshot({ path: path.join(OUT, '100-b66-settle-initiative.png') })
})

// ---------- 契约 §68 / 业务规则 §26：技能 / 天赋提级 + 归属 + 行内定价 + 商城 ----------

const B69_SKILL_NAME = `冒烟69技能-${RUN}`
const B69_CURRENCY_NAME = `冒烟69货币-${RUN}`
const B69 = { skillId: '', skillCreatorId: '', currencyId: '' }

await check(
  '批次69：店家菜单有「技能」「天赋」且能进独立页；自建行有「编辑 / 定价」、无权维护的行没有；行内定价保存后价格行落库（契约 §68.9 / §68.3 / §68.6）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 菜单两项（接口契约 §68.9：店家侧新增「技能」「天赋」）----------
    const menuTexts = (await page.locator('.el-menu-item').allInnerTexts()).map((t) =>
      t.replace(/\s+/g, '').trim()
    )
    must(menuTexts.includes('技能'), `店家菜单应有「技能」：实际 ${JSON.stringify(menuTexts)}`)
    must(menuTexts.includes('天赋'), `店家菜单应有「天赋」：实际 ${JSON.stringify(menuTexts)}`)

    // ---------- ② 天赋独立页能打开（提级后仍是原先那套表格与按钮）----------
    await openTalentPage(page)
    must(
      (await page.locator('[data-testid="talent-create-button"]').count()) === 1,
      '天赋独立页应有「新建天赋」按钮（§68.9：页签原样搬走，不是重做）'
    )

    // ---------- ③ 技能独立页：界面新建一个自己的技能 ----------
    await openSkillPage(page)
    await page.locator('[data-testid="skill-create-button"]').click()
    const skillDialog = page.locator('.el-dialog').filter({ hasText: '新建技能' }).first()
    await skillDialog.waitFor({ state: 'visible', timeout: 15000 })
    await skillDialog.locator('[data-testid="skill-form-name"]').fill(B69_SKILL_NAME)
    await pickSelectByText(page, skillDialog.locator('[data-testid="skill-form-type"]'), '主动')
    await typeInto(skillDialog.locator('[data-testid="skill-form-level"] input'), '1')
    await skillDialog.locator('[data-testid="skill-submit"]').click()
    await skillDialog.waitFor({ state: 'hidden', timeout: 15000 })
    await waitForRowText(page, B69_SKILL_NAME)

    // ④ 接口真值：新建即归属调用者（§68.3 服务端按令牌填，请求体里没有这一项）
    const skillProbe = await apiProbe(page, '/api/skills', 'GET')
    must(
      skillProbe.status === 200 && skillProbe.body?.code === 0,
      `店家读技能列表失败：${skillProbe.status}/${JSON.stringify(skillProbe.body)}`
    )
    const skills = skillProbe.body.data ?? []
    const mine = skills.find((s) => s.skillName === B69_SKILL_NAME)
    must(
      !!mine?.skillId,
      `新建的技能应出现在列表里：实际 ${JSON.stringify(skills.map((s) => s.skillName))}`
    )
    must(!!mine.creatorId, `店家新建的技能 creatorId 应为调用者，不能为空（§68.3）：实际 ${JSON.stringify(mine.creatorId)}`)
    B69.skillId = mine.skillId
    B69.skillCreatorId = mine.creatorId

    // ---------- ⑤ 行内权限：自己的行有「编辑 / 定价」，不是自己的行没有 ----------
    const mineRow = b29Row(page, 'skill-table', B69_SKILL_NAME)
    must(
      (await mineRow.locator('[data-testid="skill-edit"]').count()) === 1,
      '自己创建的定义行应有「编辑」（§68.3 店家只能维护自己创建的）'
    )
    must((await mineRow.locator('[data-testid="skill-price"]').count()) === 1, '自己创建的定义行应有「定价」')
    const foreign = skills.find((s) => s.creatorId !== B69.skillCreatorId)
    must(
      !!foreign?.skillName,
      '冒烟库应存在至少一条不是本店家创建的定义（历史 / 管理员内容），用来验「无权维护」这一半'
    )
    const foreignRow = b29Row(page, 'skill-table', foreign.skillName)
    must(
      (await foreignRow.locator('[data-testid="skill-edit"]').count()) === 0,
      `无权维护的行不该出现「编辑」：${foreign.skillName}`
    )
    must(
      (await foreignRow.locator('[data-testid="skill-price"]').count()) === 0,
      `无权维护的行不该出现「定价」（定价权 = 定义写权，§68.6）：${foreign.skillName}`
    )

    // ---------- ⑥ 行内定价：管理员建货币物品 → 店家给自建技能定价 ----------
    const adminContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const adminPage = await adminContext.newPage()
    try {
      await loginOn(adminPage, E2E_ADMIN_USER, E2E_ADMIN_PASSWORD)
      const currency = await b25CreateItem(adminPage, {
        itemName: B69_CURRENCY_NAME,
        itemType: 'CURRENCY',
        isCurrency: 1,
        armorPart: null,
        volume: 0,
        capacity: null,
        itemDesc: null,
        effectDesc: null,
        stackable: 1,
        effects: []
      })
      B69.currencyId = currency.itemId
    } finally {
      await adminContext.close()
    }

    await mineRow.locator('[data-testid="skill-price"]').click()
    const priceDialog = page.locator('[data-testid="skill-price-dialog"]')
    await priceDialog.waitFor({ state: 'visible', timeout: 15000 })
    await pickSelectByText(page, priceDialog.locator('[data-testid="skill-price-currency-select"]'), B69_CURRENCY_NAME)
    await typeInto(priceDialog.locator('[data-testid="skill-price-price-input"] input'), '120')
    await priceDialog.locator('[data-testid="skill-price-save"]').click()
    // 价格行落库 + 弹窗表格回显（§68.6：upsert 后置 ENABLED）
    await priceDialog
      .locator(`[data-testid="skill-price-row-price"]`)
      .filter({ hasText: '120' })
      .first()
      .waitFor({ state: 'visible', timeout: 15000 })
    const priceRow = priceDialog
      .locator('.el-table__row')
      .filter({ hasText: B69_CURRENCY_NAME })
      .first()
    must(
      (await priceRow.locator('[data-testid="skill-price-row-status"]').innerText()).includes('启用'),
      '定价成功后价格行应是启用状态（§68.6）'
    )
    const priceProbe = await apiProbe(page, `/api/skills/${B69.skillId}/prices`, 'GET')
    must(
      priceProbe.status === 200 && (priceProbe.body?.data ?? []).some((r) => r.price === 120),
      `GET /api/skills/{id}/prices 应含刚定的 120：${priceProbe.status}/${JSON.stringify(priceProbe.body)}`
    )
    await priceDialog.locator('.el-dialog__headerbtn').click().catch(() => {})
    await priceDialog.waitFor({ state: 'hidden', timeout: 10000 }).catch(() => {})

    const errs = pageErrors.slice(before)
    must(errs.length === 0, `本条链路不该有未捕获异常：${errs.join(' | ')}`)
    await page.screenshot({ path: path.join(OUT, '104-b69-def-pages-price.png') })
  }
)

await check(
  '批次69：玩家在「技能天赋商城」看到本组已定价的技能 → 购买扣仓库货币 → 待授予出现 → 授予到自己的卡（契约 §68.7 / 业务规则 §26 R6）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 前置：本组玩家账号 + 给玩家的仓库发本批货币 ----------
    const playerUserId = await b69DemoPlayerUserId()
    await b31Ok(
      page,
      `/api/warehouse/${playerUserId}/items`,
      'POST',
      { itemId: B69.currencyId, quantity: 500 },
      '给 demo_player 发放本批货币'
    )

    // ---------- ② 玩家登录 → 商城页：本组已定价的技能应出现 ----------
    const playerContext = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const playerPage = await playerContext.newPage()
    const playerErrors = []
    playerPage.on('pageerror', (e) => playerErrors.push(e.message))
    try {
      await loginOn(playerPage, PLAYER_USER, PLAYER_USER_PASSWORD)
      await playerPage.goto(`${BASE}/ability-shop`, { waitUntil: 'domcontentloaded' })
      await playerPage.locator('[data-testid="ability-shop-title"]').waitFor({ state: 'visible', timeout: 20000 })
      const card = playerPage.locator(`[data-testid="ability-shop-skill-card-${B69.skillId}"]`)
      await card.waitFor({ state: 'visible', timeout: 20000 })

      // ③ 购买：选货币 → 提交
      await playerPage.locator(`[data-testid="ability-shop-buy-${B69.skillId}"]`).click()
      const buyDialog = playerPage.locator('[data-testid="ability-shop-buy-dialog"]')
      await buyDialog.waitFor({ state: 'visible', timeout: 15000 })
      await pickSelectByText(playerPage, buyDialog.locator('[data-testid="ability-shop-buy-currency"]'), B69_CURRENCY_NAME)
      await buyDialog.locator('[data-testid="ability-shop-buy-submit"]').click()
      await buyDialog.waitFor({ state: 'hidden', timeout: 20000 })

      // ④ 待授予清单出现这一条（PENDING）
      const grantsProbe = await apiProbe(playerPage, '/api/ability-grants', 'GET')
      must(
        grantsProbe.status === 200 && grantsProbe.body?.code === 0,
        `玩家读待授予清单失败：${grantsProbe.status}/${JSON.stringify(grantsProbe.body)}`
      )
      const grant = (grantsProbe.body.data ?? []).find(
        (g) => g.abilityId === B69.skillId && g.status === 'PENDING'
      )
      must(!!grant?.grantId, `购买后应生成一条 PENDING 待授予记录：实际 ${JSON.stringify(grantsProbe.body.data)}`)

      // 仓库货币确实被扣（§68.7 判序 ④/⑤）：500 - 120 = 380
      const warehouse = await apiProbe(playerPage, '/api/warehouse', 'GET')
      const currencyRow = (warehouse.body?.data?.items ?? []).find((it) => it.itemId === B69.currencyId)
      must(
        Number(currencyRow?.quantity) === 380,
        `购买应扣掉 120 货币（500 → 380）：实际 ${JSON.stringify(currencyRow)}`
      )

      // ⑤ 授予到自己的卡
      const cardsProbe = await apiProbe(playerPage, '/api/characters/mine', 'GET')
      const myCard = (cardsProbe.body?.data ?? [])[0]
      must(!!myCard?.characterId, `demo_player 名下有玩家卡（授予目标）：实际 ${JSON.stringify(cardsProbe.body)}`)
      await playerPage
        .locator(`[data-testid="ability-grant-to-card-${grant.grantId}"]`)
        .click()
      const grantDialog = playerPage.locator('[data-testid="ability-grant-dialog"]')
      await grantDialog.waitFor({ state: 'visible', timeout: 15000 })
      await pickSelectByText(playerPage, grantDialog.locator('[data-testid="ability-grant-card-select"]'), myCard.characterName)
      await grantDialog.locator('[data-testid="ability-grant-submit"]').click()
      await grantDialog.waitFor({ state: 'hidden', timeout: 20000 })

      // ⑥ 结果：凭据 GRANTED + 卡上真出现该技能
      const afterProbe = await apiProbe(playerPage, '/api/ability-grants', 'GET')
      const used = (afterProbe.body?.data ?? []).find((g) => g.grantId === grant.grantId)
      must(
        used?.status === 'GRANTED' && used?.grantedCharacterId === myCard.characterId,
        `授予后凭据应 GRANTED 且带 grantedCharacterId：实际 ${JSON.stringify(used)}`
      )
      const abilities = await apiProbe(playerPage, `/api/characters/${myCard.characterId}/abilities`, 'GET')
      must(
        (abilities.body?.data?.skills ?? []).some((s) => s.skillId === B69.skillId),
        `授予后角色卡能力面板应出现该技能：实际 ${JSON.stringify(abilities.body?.data?.skills)}`
      )

      const errs = playerErrors.slice(0)
      must(errs.length === 0, `商城购买 / 授予链路不该有未捕获异常：${errs.join(' | ')}`)
      await playerPage.screenshot({ path: path.join(OUT, '105-b69-ability-shop-grant.png') })
    } finally {
      await playerContext.close()
    }

    const errs = pageErrors.slice(before)
    must(errs.length === 0, `本条链路不该有未捕获异常：${errs.join(' | ')}`)
  }
)

/** ：取 demo_player 的 userId（店家会话走「本组玩家」名单，避免依赖演示库角色的 id）。 */
async function b69DemoPlayerUserId() {
  const probe = await apiProbe(page, '/api/shop/players', 'GET')
  must(
    probe.status === 200 && probe.body?.code === 0,
    `店家读本组玩家名单失败：${probe.status}/${JSON.stringify(probe.body)}`
  )
  const player = (probe.body.data ?? []).find((p) => p.loginName === PLAYER_USER)
  must(!!player?.userId, `本组玩家名单应含 ${PLAYER_USER}：实际 ${JSON.stringify(probe.body.data)}`)
  return player.userId
}

// ---------- 契约 §69 / 业务规则 §27：剧本禁用清单 + 拉卡拦截 ----------
//
// 三条判据**排在文件最末**：它们会改冒烟库数据（新建定义、给演示玩家卡挂生效行、
// 在剧本详情页写入清单），按本文件既有纪律「会改数据的判据排最后」（与既有/ 65 / 66 同理）。

const B70_SKILL_NAME = `冒烟70技能-${RUN}`
const B70_TALENT_NAME = `冒烟70天赋-${RUN}`
const B70_ITEM_NAME = `冒烟70物品-${RUN}`
const B70_SCENARIO_NAME = `冒烟70剧本-${RUN}`
const B70_CHAPTER_NAME = `冒烟70章节-${RUN}`
const B70_CAMPAIGN_NAME = `冒烟70战役-${RUN}`
/** 演示库自带的验收玩家卡（`DemoDataSeeder`，§63）：它身上那套载荷是**真在生效**的。 */
const B70_ACCEPTANCE_CARD = '验收·抄书人'
const B70 = {
  scenarioId: '',
  campaignId: '',
  playerUserId: '',
  /** 第 107 条被拦的卡（与 108 条是同一张）。 */
  playerCardId: '',
  /** 第 106 条新加进清单的三条定义（店家自己建的，天然满足第 82 条）。 */
  skillId: '',
  talentId: '',
  itemId: '',
  /** 第 107 条要加进清单的三条**验收卡上真在生效**的定义。 */
  cardSkill: { id: '', name: '' },
  cardTalent: { id: '', name: '' },
  cardItem: { id: '', name: '' }
}

/**
 * ：在剧本详情页的禁用清单区，把某一段的某条定义**经界面**加进清单。
 *
 * 走的是真实链路：点「添加」→ 等弹窗 → 下拉里按**名字**选 → 点「加进清单」→
 * 等那一行的名字出现在本段表格里。不直调 PUT——第 106 / 108 条要证明的正是
 * 「界面上能加 / 能移出」，直调接口会让这两条失去意义。
 */
async function b70AddForbiddenViaUi(type, defName) {
  await page.locator(`[data-testid="scenario-forbidden-add-${type}"]`).click()
  const dialog = page.locator('.el-dialog').filter({ hasText: '加进禁用清单' }).first()
  await dialog.waitFor({ state: 'visible', timeout: 15000 })
  // 候选是异步拉的：等这个 select 真的列出目标名字再选（否则会选到空列表上）
  const select = dialog.locator('[data-testid="scenario-forbidden-add-select"]')
  await pickSelectByText(page, select, defName)
  await dialog.locator('[data-testid="scenario-forbidden-add-submit"]').click()
  await dialog.waitFor({ state: 'hidden', timeout: 20000 })
  // 保存后是**重读**（PUT 回包形状不猜）：等这一行真的渲染出来
  await page
    .locator(`[data-testid="scenario-forbidden-table-${type}"] .el-table__row`)
    .filter({ hasText: defName })
    .first()
    .waitFor({ state: 'visible', timeout: 20000 })
}

/** ：读取某一段表格里的行文本（每行一段字符串，供断言名字 / 角标）。 */
async function b70ForbiddenRowTexts(type) {
  return (
    await page.locator(`[data-testid="scenario-forbidden-table-${type}"] .el-table__row`).allInnerTexts()
  ).map((t) => t.replace(/\s+/g, ' ').trim())
}

/**
 * ：取演示玩家**验收角色卡**身上真在生效的那套「技能 / 天赋 / 物品」。
 *
 * 为什么用演示库里已有的验收卡，而不是给新卡现挂内容：
 *
 * 1. **玩家卡的能力不能由店家直接授予**——`CharacterAbilityService#grantTalentByCardOwner`
 *    / `grantSkillByCardOwner` 对玩家卡一律 `40309`（业务规则 §26 R8：玩家卡的能力只能
 *    「商城购买 → 我的待授予 → 授予」拿到）。想在冒烟里给新卡现挂，就得先建货币物品、
 *    定价、发货币到仓库、购买、再授予——那串前置比本判据要证明的东西复杂一个数量级，
 *    而且任何一步的口径变动都会让本条变红在别的原因上。
 * 2. `DemoDataSeeder` 的验收数据**已经**给 `demo_player` 的「验收·抄书人」配了一整套
 *    真正生效的载荷（技能 `EQUIPPED` / 天赋 `EFFECTIVE` / 物品 `HELD`，§63），
 *    而那套定义要么 `creator_id` 为空、要么归演示店家，**都落在第 82 条的候选范围内**——
 *    正好能合法地加进本剧本的禁用清单。
 *
 * 三类各取一条，返回 `{ characterId, characterName, skill, talent, item }`（都带 id 与名字）。
 */
async function b70AcceptanceCardLoadout() {
  const playerSession = await b35NewSession('批次70取验收卡载荷')
  try {
    await loginOn(playerSession.page, PLAYER_USER, PLAYER_USER_PASSWORD)
    const cards = await apiProbe(playerSession.page, '/api/characters/mine', 'GET')
    must(
      cards.status === 200 && cards.body?.code === 0,
      `演示玩家读自己的卡失败：${cards.status}/${JSON.stringify(cards.body)}`
    )
    const card = (cards.body.data ?? []).find((c) => c.characterName === B70_ACCEPTANCE_CARD)
    must(
      !!card?.characterId,
      `演示库应自带验收玩家卡「${B70_ACCEPTANCE_CARD}」（§63 返回演示数据）：现有 ${JSON.stringify(
        (cards.body.data ?? []).map((c) => c.characterName)
      )}`
    )
    must(card.status === 'ACTIVE', `验收玩家卡应是「已启用」：实际 ${card.status}`)

    // 三类**生效**行各取一条（§69.5.2 的三种生效条件）
    const abilities = await apiProbe(playerSession.page, `/api/characters/${card.characterId}/abilities`, 'GET')
    must(
      abilities.status === 200 && abilities.body?.code === 0,
      `读验收卡能力面板失败：${abilities.status}/${JSON.stringify(abilities.body)}`
    )
    const skill = (abilities.body.data?.skills ?? []).find((s) => s.status === 'EQUIPPED')
    const talent = (abilities.body.data?.talents ?? []).find((t) => t.status === 'EFFECTIVE')
    must(
      !!skill?.skillId,
      `验收卡应有**已装配**技能（EQUIPPED 才算生效，§69.5.2）：实际 ${JSON.stringify(abilities.body.data?.skills)}`
    )
    must(
      !!talent?.talentId,
      `验收卡应有**生效中**天赋（EFFECTIVE 才算生效）：实际 ${JSON.stringify(abilities.body.data?.talents)}`
    )

    const held = await apiProbe(playerSession.page, `/api/characters/${card.characterId}/items`, 'GET')
    must(
      held.status === 200 && held.body?.code === 0,
      `读验收卡持有物品失败：${held.status}/${JSON.stringify(held.body)}`
    )
    const item = (held.body.data?.items ?? []).find((r) => r.status === 'HELD')
    must(
      !!item?.itemId,
      `验收卡应有**持有中**物品（HELD 才算生效）：实际 ${JSON.stringify(held.body.data?.items)}`
    )

    return {
      characterId: card.characterId,
      characterName: card.characterName,
      skill: { id: skill.skillId, name: skill.skillName },
      talent: { id: talent.talentId, name: talent.talentName },
      item: { id: item.itemId, name: item.itemName }
    }
  } finally {
    await playerSession.context.close()
  }
}

/** ：把演示玩家拉进战役（拉卡要求「在团成员」，§18.3 R3 校验 18 的类别分流）。 */
async function b70AddCampaignMember(campaignId) {
  const playerUserId = await b69DemoPlayerUserId()
  B70.playerUserId = playerUserId
  await b31Ok(
    page,
    `/api/campaigns/${campaignId}/members`,
    'POST',
    { userId: playerUserId },
    '把演示玩家拉进批次70战役'
  )
}

await check(
  '批次70：剧本详情「禁用清单」区三段各加 1 条（技能 / 天赋 / 物品）→ 名字与候选一致，刷新后仍在（§69.3 / §69.7.3-106）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 本轮自建剧本（默认封面）+ 已发布章节 + 战役：不碰演示剧本，
    //    避免整份清单被本判据改写后影响别的判据 ----------
    const fresh = await b26CreateScenarioCampaignMap({
      scenarioName: B70_SCENARIO_NAME,
      chapterName: B70_CHAPTER_NAME,
      campaignName: B70_CAMPAIGN_NAME,
      mapName: `冒烟70地图-${RUN}`,
      rowCount: 3,
      colCount: 3
    })
    must(!!fresh.scenarioId && !!fresh.campaignId, `批次70剧本 / 战役应已建好：${JSON.stringify(fresh)}`)
    B70.scenarioId = fresh.scenarioId
    B70.campaignId = fresh.campaignId

    // ---------- ② 店家自己建三条定义（**自己建的**天然满足第 82 条候选范围） ----------
    //    技能 / 天赋走独立页的「新建」；物品同理（§68.9 / §26.2 的既有表单）
    await openSkillPage(page)
    await page.locator('[data-testid="skill-create-button"]').click()
    const skillDialog = page.locator('.el-dialog').filter({ hasText: '新建技能' }).first()
    await skillDialog.waitFor({ state: 'visible', timeout: 15000 })
    await skillDialog.locator('[data-testid="skill-form-name"]').fill(B70_SKILL_NAME)
    await pickSelectByText(page, skillDialog.locator('[data-testid="skill-form-type"]'), '主动')
    await typeInto(skillDialog.locator('[data-testid="skill-form-level"] input'), '1')
    await skillDialog.locator('[data-testid="skill-submit"]').click()
    await skillDialog.waitFor({ state: 'hidden', timeout: 15000 })
    await waitForRowText(page, B70_SKILL_NAME)

    await openTalentPage(page)
    await page.locator('[data-testid="talent-create-button"]').click()
    const talentDialog = page.locator('.el-dialog').filter({ hasText: '新建天赋' }).first()
    await talentDialog.waitFor({ state: 'visible', timeout: 15000 })
    await talentDialog.locator('[data-testid="talent-form-name"]').fill(B70_TALENT_NAME)
    await pickSelectByText(page, talentDialog.locator('[data-testid="talent-form-type"]'), '通用')
    await talentDialog.locator('[data-testid="talent-submit"]').click()
    await talentDialog.waitFor({ state: 'hidden', timeout: 15000 })
    await waitForRowText(page, B70_TALENT_NAME)

    await page.goto(`${BASE}/items`, { waitUntil: 'domcontentloaded' })
    await page.locator('[data-testid="item-create-button"]').waitFor({ state: 'visible', timeout: 15000 })
    await page.locator('[data-testid="item-create-button"]').click()
    const itemDialog = page.locator('.el-dialog').filter({ hasText: '新建物品' }).first()
    await itemDialog.waitFor({ state: 'visible', timeout: 15000 })
    await itemDialog.locator('[data-testid="item-name-input"]').fill(B70_ITEM_NAME)
    // 类型取最简单的「材料」（体积 0）：这条判据只关心「定义能不能被加进清单」，
    // 不关心它的战斗语义——用最少的必填字段建出来就行。
    await pickSelectByText(page, itemDialog.locator('[data-testid="item-type-select"]'), '材料')
    await typeInto(itemDialog.locator('[data-testid="item-volume-input"] input'), '0')
    await itemDialog.locator('[data-testid="item-submit"]').click()
    await itemDialog.waitFor({ state: 'hidden', timeout: 15000 })
    await waitForRowText(page, B70_ITEM_NAME)

    // 接口回读三个 id（建卡 / 挂生效行要用）
    const skills = (await apiProbe(page, '/api/skills', 'GET')).body?.data ?? []
    const talents = (await apiProbe(page, '/api/talents', 'GET')).body?.data ?? []
    const items = (await apiProbe(page, '/api/items', 'GET')).body?.data ?? []
    B70.skillId = (skills.find((s) => s.skillName === B70_SKILL_NAME) ?? {}).skillId ?? ''
    B70.talentId = (talents.find((t) => t.talentName === B70_TALENT_NAME) ?? {}).talentId ?? ''
    B70.itemId = (items.find((it) => it.itemName === B70_ITEM_NAME) ?? {}).itemId ?? ''
    must(!!B70.skillId, `GET /api/skills 应含刚建的技能：${JSON.stringify(skills.map((s) => s.skillName))}`)
    must(!!B70.talentId, `GET /api/talents 应含刚建的天赋：${JSON.stringify(talents.map((t) => t.talentName))}`)
    must(!!B70.itemId, `GET /api/items 应含刚建的物品：${JSON.stringify(items.map((it) => it.itemName))}`)

    // ---------- ③ 剧本详情：禁用清单区就位（位置在世界观区之后、章节区之前） ----------
    await page.goto(`${BASE}/scenarios/${B70.scenarioId}`, { waitUntil: 'domcontentloaded' })
    await page.locator('[data-testid="scenario-forbidden"]').waitFor({ state: 'visible', timeout: 20000 })
    const sectionText = (await page.locator('[data-testid="scenario-forbidden"]').innerText()).replace(/\s+/g, ' ')
    for (const title of ['不可使用的技能', '不可使用的天赋', '不可携带的物品（含装备）']) {
      must(sectionText.includes(title), `禁用清单区应有三段固定标题「${title}」：实际「${sectionText}」`)
    }
    // 三段都是空表（新剧本，清单还没写）
    for (const type of ['SKILL', 'TALENT', 'ITEM']) {
      must(
        (await page.locator(`[data-testid="scenario-forbidden-table-${type}"] .el-table__row`).count()) === 0,
        `新剧本的「${type}」段应还没有行`
      )
    }
    // 作者视角要给每一段的「添加」按钮（只读判定 = creatorId 等于当前用户）
    for (const type of ['SKILL', 'TALENT', 'ITEM']) {
      must(
        (await page.locator(`[data-testid="scenario-forbidden-add-${type}"]`).count()) === 1,
        `剧本作者应看到「${type}」段的「添加」按钮（§69.7.1 只读判定）`
      )
    }

    // ---------- ④ 三段各加 1 条（界面操作） ----------
    await b70AddForbiddenViaUi('SKILL', B70_SKILL_NAME)
    await b70AddForbiddenViaUi('TALENT', B70_TALENT_NAME)
    await b70AddForbiddenViaUi('ITEM', B70_ITEM_NAME)

    // 每段恰好 1 行，且名字就是刚加进去的那条（与候选一致）
    const expectations = [
      ['SKILL', B70_SKILL_NAME],
      ['TALENT', B70_TALENT_NAME],
      ['ITEM', B70_ITEM_NAME]
    ]
    for (const [type, name] of expectations) {
      const rows = await b70ForbiddenRowTexts(type)
      must(rows.length === 1, `「${type}」段应有恰好 1 行：实际 ${JSON.stringify(rows)}`)
      must(rows[0].includes(name), `「${type}」段那一行应是「${name}」：实际「${rows[0]}」`)
    }

    // ---------- ⑤ 接口真值：三段 id 都落库了（读回来按 targetId 集合比） ----------
    const forbiddenRead = await apiProbe(page, `/api/scenarios/${B70.scenarioId}/forbidden`, 'GET')
    must(
      forbiddenRead.status === 200 && forbiddenRead.body?.code === 0,
      `GET /api/scenarios/{id}/forbidden 失败：${forbiddenRead.status}/${JSON.stringify(forbiddenRead.body)}`
    )
    const fv = forbiddenRead.body.data
    must(
      (fv.skills ?? []).some((r) => r.targetId === B70.skillId && r.targetName === B70_SKILL_NAME),
      `技能清单应含「${B70_SKILL_NAME}」：实际 ${JSON.stringify(fv.skills)}`
    )
    must(
      (fv.talents ?? []).some((r) => r.targetId === B70.talentId && r.targetName === B70_TALENT_NAME),
      `天赋清单应含「${B70_TALENT_NAME}」：实际 ${JSON.stringify(fv.talents)}`
    )
    must(
      (fv.items ?? []).some((r) => r.targetId === B70.itemId && r.targetName === B70_ITEM_NAME),
      `物品清单应含「${B70_ITEM_NAME}」：实际 ${JSON.stringify(fv.items)}`
    )

    // ---------- ⑥ 刷新页面后仍在（读回持久化，不是内存态） ----------
    await page.reload({ waitUntil: 'domcontentloaded' })
    await page.locator('[data-testid="scenario-forbidden"]').waitFor({ state: 'visible', timeout: 20000 })
    for (const [type, name] of expectations) {
      // 卡片在 `scenario` 赋值后立刻可见，而禁用清单是**后续**一次独立请求（`loadForbidden`，
      // 见 ScenarioDetailView.vue 的 loadScenario）；不等这一行渲染出来就数行会数到 0 ——
      // 那是判据自己在抢跑，不是数据没落库（同一份数据在 ⑤ 已用接口读回）。
      await page
        .locator(`[data-testid="scenario-forbidden-table-${type}"] .el-table__row`)
        .filter({ hasText: name })
        .first()
        .waitFor({ state: 'visible', timeout: 20000 })
      const rows = await b70ForbiddenRowTexts(type)
      must(rows.length === 1 && rows[0].includes(name), `刷新后「${type}」段仍应有「${name}」：实际 ${JSON.stringify(rows)}`)
    }

    const errs = pageErrors.slice(before)
    must(errs.length === 0, `禁用清单读写这条链路不该有未捕获异常：${errs.join(' | ')}`)
    await page.screenshot({ path: path.join(OUT, '106-b70-forbidden-list.png') })
  }
)

await check(
  '批次70：拉卡被禁用清单拦下——提示里同时含「技能」「天赋」「物品」三个词与对应名字，且该卡没进战役列表（§69.5 / §69.7.3-107）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 前置：把演示玩家拉进战役 + 取来验收卡上真在生效的三类定义 ----------
    await b70AddCampaignMember(B70.campaignId)
    const loadout = await b70AcceptanceCardLoadout()
    B70.playerCardId = loadout.characterId
    B70.cardSkill = loadout.skill
    B70.cardTalent = loadout.talent
    B70.cardItem = loadout.item

    // ---------- ② 剧本详情：把这三条**真的**加进本剧本清单（界面操作，仍是整体替换 PUT） ----------
    //    验收卡那三条定义都能合法进清单：`creator_id` 为空或归演示店家，落在第 82 条候选范围内。
    await page.goto(`${BASE}/scenarios/${B70.scenarioId}`, { waitUntil: 'domcontentloaded' })
    await page.locator('[data-testid="scenario-forbidden"]').waitFor({ state: 'visible', timeout: 20000 })
    await b70AddForbiddenViaUi('SKILL', B70.cardSkill.name)
    await b70AddForbiddenViaUi('TALENT', B70.cardTalent.name)
    await b70AddForbiddenViaUi('ITEM', B70.cardItem.name)

    // ---------- ③ 玩家在「我的战役」里带这张验收卡进团 → 后端 40955 ----------
    const playerSession = await b35NewSession('批次70拦卡玩家')
    try {
      await loginOn(playerSession.page, PLAYER_USER, PLAYER_USER_PASSWORD)
      const dialog = await openMyCardsDialog(playerSession.page, B70_CAMPAIGN_NAME)
      const select = dialog.locator('[data-testid="my-cards-add-select"]')
      await select.click()
      await pickDropdownItemByText(playerSession.page, loadout.characterName)
      await select.press('Escape')
      await dialog.locator('[data-testid="my-cards-add-button"]').click()

      // 错误位出现（后端 message 原样展示：§69.5.2 的格式带卡名 + 三个类别词 + 名字）
      const errBox = dialog.locator('[data-testid="my-cards-error"]')
      await errBox.waitFor({ state: 'visible', timeout: 20000 })
      const errText = (await errBox.innerText()).replace(/\s+/g, ' ').trim()
      must(errText.includes('40955'), `提示里应带错误码 40955：实际「${errText}」`)
      // ⚠️ 这三条是 §69.5.2 的**逐字**要求：三类命中项都要列，不能只报第一条
      for (const word of ['技能', '天赋', '物品']) {
        must(errText.includes(word), `提示里应出现类别词「${word}」（三类都要列，§69.5.2）：实际「${errText}」`)
      }
      for (const name of [B70.cardSkill.name, B70.cardTalent.name, B70.cardItem.name]) {
        must(errText.includes(name), `提示里应出现被禁定义的**名字**「${name}」：实际「${errText}」`)
      }
      must(
        errText.includes(loadout.characterName),
        `提示里应出现卡名「${loadout.characterName}」：实际「${errText}」`
      )

      // ④ 该卡**没有**出现在战役角色卡列表里（拦下了，不是"进来了但标记成停用"）
      const mine = await apiProbe(playerSession.page, `/api/campaigns/${B70.campaignId}/characters/mine`, 'GET')
      must(
        mine.status === 200 && mine.body?.code === 0,
        `玩家读本战役自己的卡失败：${mine.status}/${JSON.stringify(mine.body)}`
      )
      must(
        !(mine.body.data ?? []).some((r) => r.characterId === B70.playerCardId),
        `被拦的卡不该出现在战役角色卡列表里：实际 ${JSON.stringify(mine.body.data)}`
      )
      // 弹窗表格里也不该有它
      must(
        (await dialog.locator('.el-table__row').filter({ hasText: loadout.characterName }).count()) === 0,
        '被拦的卡不该出现在弹窗的「我的角色卡（本战役）」表里'
      )

      const errs = playerSession.errors.slice(0)
      must(errs.length === 0, `拦卡链路不该有未捕获异常：${errs.join(' | ')}`)
      await playerSession.page.screenshot({ path: path.join(OUT, '107-b70-card-blocked.png') })
    } finally {
      await playerSession.context.close()
    }

    const errs = pageErrors.slice(before)
    must(errs.length === 0, `本条链路不该有未捕获异常：${errs.join(' | ')}`)
  }
)

await check(
  '批次70：在剧本详情把三条移出清单 → 再拉同一张卡成功（列表里出现）（§69.3.3 不回溯 / §69.7.3-108）',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length

    // ---------- ① 剧本详情：三条逐个「移出」（界面操作，整体替换 PUT） ----------
    await page.goto(`${BASE}/scenarios/${B70.scenarioId}`, { waitUntil: 'domcontentloaded' })
    await page.locator('[data-testid="scenario-forbidden"]').waitFor({ state: 'visible', timeout: 20000 })
    const expectations = [
      ['SKILL', B70.cardSkill.name],
      ['TALENT', B70.cardTalent.name],
      ['ITEM', B70.cardItem.name]
    ]
    for (const [type, name] of expectations) {
      const row = page
        .locator(`[data-testid="scenario-forbidden-table-${type}"] .el-table__row`)
        .filter({ hasText: name })
        .first()
      await row.waitFor({ state: 'visible', timeout: 15000 })
      await row.locator(`[data-testid="scenario-forbidden-remove-${type}"]`).click()
      // 移出后这一行要消失（等条件成立，不用固定 sleep）
      await page
        .locator(`[data-testid="scenario-forbidden-table-${type}"] .el-table__row`)
        .filter({ hasText: name })
        .first()
        .waitFor({ state: 'hidden', timeout: 20000 })
    }

    // 接口真值：这三条都从清单里消失了（整体替换语义：另两份也是按「当前清单 − 这一条」提交的，
    // 所以第 106 条加进去的那三条必须**原样还在**——这是整体替换最容易写错的地方）
    const afterRemove = await apiProbe(page, `/api/scenarios/${B70.scenarioId}/forbidden`, 'GET')
    must(
      afterRemove.status === 200 && afterRemove.body?.code === 0,
      `移出后读清单失败：${afterRemove.status}/${JSON.stringify(afterRemove.body)}`
    )
    const rest = afterRemove.body.data
    const pairs = [
      ['skills', B70.cardSkill.id, B70.skillId],
      ['talents', B70.cardTalent.id, B70.talentId],
      ['items', B70.cardItem.id, B70.itemId]
    ]
    for (const [key, removedId, keptId] of pairs) {
      const ids = (rest[key] ?? []).map((r) => r.targetId)
      must(!ids.includes(removedId), `移出后「${key}」不该还有 ${removedId}：实际 ${JSON.stringify(ids)}`)
      must(
        ids.includes(keptId),
        `移出一条不能连带清掉同段的其它条目（整体替换必须带全量）：「${key}」应仍有 ${keptId}，实际 ${JSON.stringify(ids)}`
      )
    }

    // ---------- ② 玩家再拉同一张卡 → 这次成功，并出现在战役角色卡列表里 ----------
    const playerSession = await b35NewSession('批次70放行玩家')
    try {
      await loginOn(playerSession.page, PLAYER_USER, PLAYER_USER_PASSWORD)
      const dialog = await openMyCardsDialog(playerSession.page, B70_CAMPAIGN_NAME)
      const select = dialog.locator('[data-testid="my-cards-add-select"]')
      await select.click()
      await pickDropdownItemByText(playerSession.page, B70_ACCEPTANCE_CARD)
      await select.press('Escape')
      await dialog.locator('[data-testid="my-cards-add-button"]').click()
      await waitForRowText(dialog, B70_ACCEPTANCE_CARD)

      const mine = await apiProbe(playerSession.page, `/api/campaigns/${B70.campaignId}/characters/mine`, 'GET')
      const row = (mine.body?.data ?? []).find((r) => r.characterId === B70.playerCardId)
      must(
        !!row,
        `移出清单后再拉同一张卡应成功（列表里出现）：实际 ${JSON.stringify(mine.body?.data)}`
      )
      // 顺带确认没有残留的旧错误位（上一次的 40955 不该还挂在那里）
      must(
        !(await dialog.locator('[data-testid="my-cards-error"]').isVisible().catch(() => false)),
        '拉卡成功后不该还留着上一次的错误提示'
      )

      const errs = playerSession.errors.slice(0)
      must(errs.length === 0, `放行链路不该有未捕获异常：${errs.join(' | ')}`)
      await playerSession.page.screenshot({ path: path.join(OUT, '108-b70-card-allowed.png') })
    } finally {
      await playerSession.context.close()
    }

    const errs = pageErrors.slice(before)
    must(errs.length === 0, `本条链路不该有未捕获异常：${errs.join(' | ')}`)
  }
)

// ==================== 「增减益模块」：定义 CRUD / 地图格挂靠 / 战役施加与回合递减 ====================
// 三条判据都复用主 page（文件开头已登录为店家 demo_shop），不新建 session。
// 名字带 Date.now() 后缀，保证非干净库连跑也不撞名；每条末尾自清理（停用 / 取消挂靠 / 移除实例行）。

/**
 * 本批专用：用接口直接建一个**启用态**增减益定义（110 / 111 的夹具）。
 * 走 `POST /api/buffs` 而不是再点一遍 UI——UI 建定义是 109 的判据，这里只造前置依赖，省时间。
 */
async function b71CreateEnabledBuff(buffName, effects, durationRounds = 2) {
  const resp = await apiProbe(page, '/api/buffs', 'POST', {
    buffName,
    buffDesc: null,
    buffCategory: 'DEBUFF',
    durationRounds,
    effectDesc: null,
    effects
  })
  must(
    resp.status === 200 && resp.body?.code === 0 && resp.body?.data?.buffId,
    `建启用态增减益「${buffName}」应成功：${resp.status}/${JSON.stringify(resp.body)}`
  )
  return resp.body.data.buffId
}

/** 本批专用：把定义停用（自清理，定义层没有删除端点，只能停用到 DISABLED 列表）。 */
async function b71DisableBuff(buffId) {
  const resp = await apiProbe(page, `/api/buffs/${buffId}/disable`, 'POST')
  must(
    resp.status === 200 && resp.body?.code === 0,
    `停用增减益 ${buffId} 应成功：${resp.status}/${JSON.stringify(resp.body)}`
  )
}

/**
 * 本批专用：填一个 `el-input-number`（testid 落在根 div，真正输入框是内部 `input`）。
 * 值提交在 blur 上，填完必须 `Tab` 失焦再点保存，否则表单拿到的是旧值（文件里批次 24 /
 * 48 的既有纪律，见 `setCapacity` / `board-transfer-*`）。
 */
async function b71Num(root, testid, value) {
  const input = root.locator(`[data-testid="${testid}"] input`)
  await typeInto(input, String(value))
  await input.press('Tab')
}

// ---------- 判据 109：增减益定义 CRUD（UI 为主）----------
await check('批次71-109：增减益定义新建（两条效果行：生命值 + 五项属性）/ PUT 改数值 / 停用落到 DISABLED 列表（§70.3 / §70.4 / §70.10）', async () => {
  const before = pageErrors.length
  const suffix = Date.now().toString().slice(-6)
  const buffName = `B71增益_${suffix}`
  let createdBuffId = ''

  try {
    await page.goto(`${BASE}/buffs`, { waitUntil: 'domcontentloaded' })
    await page.locator('[data-testid="buff-page"]').waitFor({ state: 'visible', timeout: 20000 })

    // ① 弹窗：名称 / 类别（增益）/ 默认持续回合
    await page.locator('[data-testid="buff-new"]').click()
    // `el-input` 的 data-testid 落在**原生 input** 上（既有 `.fill()` 写法见 item-name-input），
    // 不是根 div；只有 el-input-number 才需要 `[data-testid=...] input`。
    await page.locator('[data-testid="buff-name"]').fill(buffName)
    await pickSelectByText(page, page.locator('[data-testid="buff-category"]'), '增益')
    await b71Num(page, 'buff-duration', 2)

    // ② 效果行编辑器：默认已有第 0 行；点「添加一条」出第 1 行。
    //    第 0 行 = 生命值（非 ATTR，不带 attrCode）；第 1 行必须**先**选「五项属性」目标，
    //    `buff-effect-attr-1` 才会渲染出来（BuffListView.vue 的 isAttrRow 门控），再选属性码 + 数值。
    await page.locator('[data-testid="buff-effect-add"]').click()
    await pickSelectByText(page, page.locator('[data-testid="buff-effect-target-0"]'), '生命值')
    await b71Num(page, 'buff-effect-value-0', 5)
    await pickSelectByText(page, page.locator('[data-testid="buff-effect-target-1"]'), '五项属性')
    await pickSelectByText(page, page.locator('[data-testid="buff-effect-attr-1"]'), '力量')
    await b71Num(page, 'buff-effect-value-1', 3)

    const waitSave = page.waitForResponse(
      (r) => r.request().method() === 'POST' && new URL(r.url()).pathname === '/api/buffs'
    )
    await page.locator('[data-testid="buff-save"]').click()
    const saveResp = await waitSave
    const saveBody = await saveResp.json()
    must(
      saveResp.status() === 200 && saveBody?.code === 0,
      `界面新建增减益应成功：${saveResp.status()}/${JSON.stringify(saveBody)}`
    )

    // ③ UI 列表里出现这一行（含名字）
    const row = page.locator('[data-testid="buff-row"]').filter({ hasText: buffName }).first()
    await row.waitFor({ state: 'visible', timeout: 15000 })
    must((await row.innerText()).includes(buffName), `列表行应含「${buffName}」`)

    // ④ 接口真值：从 GET /api/buffs 里按名字找回刚建的定义
    const listed = await apiProbe(page, '/api/buffs', 'GET')
    must(listed.body?.code === 0, `读 /api/buffs 应成功：${JSON.stringify(listed.body)}`)
    const created = (listed.body?.data ?? []).find((b) => b.buffName === buffName)
    must(!!created, `GET /api/buffs 应含刚建的「${buffName}」`)
    createdBuffId = created.buffId
    const hpBefore = (created.effects ?? []).find((e) => e.effectTarget === 'HEALTH_POINT')
    const attrBefore = (created.effects ?? []).find((e) => e.effectTarget === 'ATTR')
    must(hpBefore?.effectValue === 5, `生命值效果初始应为 5：${JSON.stringify(created.effects)}`)
    must(attrBefore?.attrCode === 'STRENGTH' && attrBefore?.effectValue === 3,
      `五项属性效果应为 力量 +3：${JSON.stringify(created.effects)}`)

    // ⑤ PUT 整体替换：把 HEALTH_POINT 的 effectValue 改成 7（其余字段照原样回传）
    const putBody = {
      buffName,
      buffDesc: created.buffDesc ?? null,
      buffCategory: created.buffCategory,
      durationRounds: created.durationRounds,
      effectDesc: created.effectDesc ?? null,
      effects: (created.effects ?? []).map((e) => ({
        effectTarget: e.effectTarget,
        attrCode: e.attrCode ?? null,
        effectValue: e.effectTarget === 'HEALTH_POINT' ? 7 : e.effectValue
      }))
    }
    const updated = await apiProbe(page, `/api/buffs/${createdBuffId}`, 'PUT', putBody)
    must(
      updated.status === 200 && updated.body?.code === 0,
      `PUT 改效果数值应成功：${updated.status}/${JSON.stringify(updated.body)}`
    )
    const detail = await apiProbe(page, `/api/buffs/${createdBuffId}`, 'GET')
    const hpAfter = (detail.body?.data?.effects ?? []).find((e) => e.effectTarget === 'HEALTH_POINT')
    must(
      hpAfter?.effectValue === 7,
      `GET /api/buffs/{id} 的 effects 里生命值应已被改成 7：实际 ${JSON.stringify(detail.body?.data?.effects)}`
    )

    await page.screenshot({ path: path.join(OUT, '109-b71-buff-definition-crud.png') })
  } finally {
    // 自清理：定义层没有删除端点，停用到 DISABLED（复跑不累积）
    if (createdBuffId) {
      await b71DisableBuff(createdBuffId).catch(() => {})
    }
  }

  // ⑥ 停用语义：默认列表不再出现、?status=DISABLED 里出现（用 finally 之后单独的接口读，避免清理时序影响）
  const disabledId = createdBuffId
  must(!!disabledId, '本条应先建好定义才能验停用语义')
  const enabledList = await apiProbe(page, '/api/buffs', 'GET')
  must(
    !(enabledList.body?.data ?? []).some((b) => b.buffId === disabledId),
    `停用后默认 GET /api/buffs 里不该再有 ${disabledId}`
  )
  const disabledList = await apiProbe(page, '/api/buffs?status=DISABLED', 'GET')
  must(
    (disabledList.body?.data ?? []).some((b) => b.buffId === disabledId),
    `停用后 GET /api/buffs?status=DISABLED 里应有 ${disabledId}：实际 ${JSON.stringify(disabledList.body)}`
  )

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `本条链路不该有未捕获异常：${errs.join(' | ')}`)
})

// ---------- 判据 110：地图格挂靠（UI + 接口真值，upsert 幂等 + 刷新）----------
await check('批次71-110：地图格挂靠增减益（UI 挂上去）/ 连续两次 PUT upsert 只有 1 行且刷新为 3 回合 / 取消挂靠列表空（§70.6）', async () => {
  const before = pageErrors.length
  const suffix = Date.now().toString().slice(-6)
  const buffName = `B71挂靠_${suffix}`
  // 109 把定义停用了 → 挂靠会 40000；本条自己建一个启用态定义
  const buffId = await b71CreateEnabledBuff(buffName, [{ effectTarget: 'MIND_POINT', attrCode: null, effectValue: 1 }])

  // 地图 + 目标格（照既有判据的取法：GET /api/maps/mine → GET /api/maps/{mapId}/cells）。
  // ⚠️ `openCellBuffDialog` 不重置 `buffCell`，弹窗默认操作 **(0,0)** 格；`cellRows[0]` 未必是 (0,0)
  //（格子列表按 row_no,col_no 升序，通常恰是，但别赌）——所以按坐标找 (0,0) 那一格的 mapCellId。
  const maps = await apiProbe(page, '/api/maps/mine', 'GET')
  const mapRows = maps.body?.data ?? []
  must(mapRows.length > 0, `店家名下应至少有一张地图：${JSON.stringify(maps.body)}`)
  const mapId = mapRows[0].mapId
  const cells = await apiProbe(page, `/api/maps/${mapId}/cells`, 'GET')
  const cellRows = cells.body?.data ?? []
  const targetCell = cellRows.find((c) => c.rowNo === 0 && c.colNo === 0) ?? cellRows[0]
  must(!!targetCell?.mapCellId, `地图 ${mapId} 应至少有一格：${JSON.stringify(cells.body)}`)
  const mapCellId = targetCell.mapCellId

  try {
    // ① UI：打开地图页 → 点开格子增减益弹窗 → 选定义 / 填 2 回合 → 保存
    await page.goto(`${BASE}/maps/${mapId}`, { waitUntil: 'domcontentloaded' })
    await page.locator('[data-testid="cell-buff-open"]').waitFor({ state: 'visible', timeout: 20000 })
    await page.locator('[data-testid="cell-buff-open"]').click()
    await page.locator('[data-testid="cell-buff-dialog"]').waitFor({ state: 'visible', timeout: 15000 })
    // 显式把弹窗目标格设成 (0,0)，UI 挂靠的 cellId 才与我们要断言的 mapCellId 一致
    await b71Num(page, 'cell-buff-cell-row', 0)
    await b71Num(page, 'cell-buff-cell-col', 0)
    await pickSelectByText(page, page.locator('[data-testid="cell-buff-select"]'), buffName)
    await b71Num(page, 'cell-buff-duration', 2)

    const waitAttach = page.waitForResponse(
      (r) => r.request().method() === 'PUT' &&
        new URL(r.url()).pathname.endsWith(`/buffs/${buffId}`)
    )
    await page.locator('[data-testid="cell-buff-save"]').click()
    const attachResp = await waitAttach
    const attachBody = await attachResp.json()
    must(
      attachResp.status() === 200 && attachBody?.code === 0,
      `界面挂靠应成功：${attachResp.status()}/${JSON.stringify(attachBody)}`
    )

    // ② 接口真值：同一格同一 buff 连续 PUT 两次 {durationRounds:3} → 仍只有 1 行、且被刷新成 3
    const upsertPath = `/api/maps/${mapId}/cells/${mapCellId}/buffs/${buffId}`
    const put1 = await apiProbe(page, upsertPath, 'PUT', { durationRounds: 3 })
    must(put1.status === 200 && put1.body?.code === 0,
      `第一次 upsert 应成功：${put1.status}/${JSON.stringify(put1.body)}`)
    const put2 = await apiProbe(page, upsertPath, 'PUT', { durationRounds: 3 })
    must(put2.status === 200 && put2.body?.code === 0,
      `第二次 upsert（幂等）应成功：${put2.status}/${JSON.stringify(put2.body)}`)
    const cellBuffs = await apiProbe(page, `/api/maps/${mapId}/cell-buffs`, 'GET')
    const rowsForCell = (cellBuffs.body?.data ?? []).filter(
      (r) => r.mapCellId === mapCellId && r.buffId === buffId
    )
    must(
      rowsForCell.length === 1,
      `同一格同一定义应只有 1 行（upsert 幂等）：实际 ${rowsForCell.length} 行 ${JSON.stringify(rowsForCell)}`
    )
    must(
      rowsForCell[0].durationRounds === 3,
      `重复 PUT 应把持续回合刷新成 3：实际 ${JSON.stringify(rowsForCell[0])}`
    )

    // ③ 取消挂靠 → 该格该定义列表空
    const removed = await apiProbe(page, `${upsertPath}/remove`, 'POST')
    must(removed.status === 200 && removed.body?.code === 0,
      `取消挂靠应成功：${removed.status}/${JSON.stringify(removed.body)}`)
    const afterRemove = await apiProbe(page, `/api/maps/${mapId}/cell-buffs`, 'GET')
    must(
      !(afterRemove.body?.data ?? []).some((r) => r.mapCellId === mapCellId && r.buffId === buffId),
      `取消挂靠后列表里不该再有这一行：${JSON.stringify(afterRemove.body?.data)}`
    )

    await page.screenshot({ path: path.join(OUT, '110-b71-map-cell-buff.png') })
  } finally {
    // 自清理：无论中途哪步失败，都取消挂靠 + 停用定义（不累积模板行 / 定义）
    await apiProbe(page, `/api/maps/${mapId}/cells/${mapCellId}/buffs/${buffId}/remove`, 'POST').catch(() => {})
    await b71DisableBuff(buffId).catch(() => {})
  }

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `本条链路不该有未捕获异常：${errs.join(' | ')}`)
})

// ---------- 判据 111：战役施加与回合递减（UI + 接口真值）----------
await check('批次71-111：战役桌面施加 HEALTH_POINT 负值增减益 / 两次战役回合推进后剩余 2→1→物理删除（§70.7 / §70.8 / §28 R6）', async () => {
  const before = pageErrors.length
  const suffix = Date.now().toString().slice(-6)
  const buffName = `B71施加_${suffix}`
  // 新建一个启用态、生命值 -1 的即时结算定义（施加那一刻直接扣角色卡当前生命，到期不回滚）
  const buffId = await b71CreateEnabledBuff(buffName, [{ effectTarget: 'HEALTH_POINT', attrCode: null, effectValue: -1 }])

  // 自建一套干净的战役夹具（照 b26 / b31 / b32 的既有写法），而不是复用 `/api/campaigns/mine`
  // 里的历史战役：历史战役可能挂着 PENDING_REVIEW 的 AI 决策，`rounds/next` 会被 40942 闸门挡；
  // 而且即时扣血会污染共享演示卡。自建 = 无 AI 待审 + 专用 NPC 卡 + 已知进行中战斗。
  const fresh = await b26CreateScenarioCampaignMap({
    scenarioName: `B71剧本_${suffix}`,
    chapterName: `B71章节_${suffix}`,
    campaignName: `B71战役_${suffix}`,
    mapName: `B71地图_${suffix}`,
    rowCount: 3,
    colCount: 4
  })
  must(!!fresh.campaignId && !!fresh.mapId, `本轮战役 / 地图应已建好：${JSON.stringify(fresh)}`)
  const campaignId = fresh.campaignId

  // 专用 NPC（五项属性各 2，合计 10；建卡时当前生命初始化为体质上限），放进战役 → ACTIVE 行
  const npcId = await b31CreateNpc(`B71受术NPC_${suffix}`, {
    strength: 2, constitution: 2, spirit: 2, agility: 2, charm: 2
  })
  const ccId = await b31PlaceCard(page, campaignId, npcId, 'B71 受术 NPC')

  // 从 /board 读角色名（施加弹窗下拉的 option 文案就是它），顺便记下施加前的生命值
  const board = await apiProbe(page, `/api/campaigns/${campaignId}/board`, 'GET')
  const ccRows = (board.body?.data?.characters ?? []).filter((c) => !c.status || c.status === 'ACTIVE')
  const cc = ccRows.find((c) => c.campaignCharacterId === ccId)
  must(!!cc, `战役 ${campaignId} 的 /board 应含刚放进去的在用角色 ${ccId}`)
  const ccName = cc.characterName ?? ccId
  const hpBefore = cc.healthPoint

  // 回合推进入口：`POST /api/battles/{battleId}/rounds/next`（后端 `advanceCampaignRound` 的一步到位
  // 入口，`CampaignBuffFlowTest#advanceRoundOk` 同款；战斗只是引入口，递减不依赖参战者）。
  // 注意这里**不能**用 `/api/battles/{id}/actions`（会被 apiProbe 改写到战役层）。
  const opened = await apiProbe(page, `/api/campaigns/${campaignId}/battles`, 'POST', { mapId: fresh.mapId })
  must(opened.body?.code === 0 && opened.body?.data?.battleId,
    `建一场进行中战斗用于推回合失败：${JSON.stringify(opened.body)}`)
  const battleId = opened.body.data.battleId

  const buffListPath = `/api/campaigns/${campaignId}/buffs?targetType=CHARACTER`
  let trowId = ''
  try {
    // ① 真 UI 交互：打开战役桌面 → 点开增减益面板 → 选角色 / 选定义 / 填 2 回合 → 施加
    await page.goto(`${BASE}/campaigns/${campaignId}`, { waitUntil: 'domcontentloaded' })
    await page.locator('[data-testid="campaign-workbench"]').waitFor({ state: 'visible', timeout: 20000 })
    await page.locator('[data-testid="campaign-buff-open"]').click()
    await page.locator('[data-testid="campaign-buff-dialog"]').waitFor({ state: 'visible', timeout: 15000 })
    await pickSelectByText(page, page.locator('[data-testid="campaign-buff-apply-target"]'), ccName)
    await pickSelectByText(page, page.locator('[data-testid="campaign-buff-apply-select"]'), buffName)
    await b71Num(page, 'campaign-buff-apply-duration', 2)

    const waitApply = page.waitForResponse(
      (r) => r.request().method() === 'POST' && new URL(r.url()).pathname === `/api/campaigns/${campaignId}/buffs`
    )
    await page.locator('[data-testid="campaign-buff-apply-save"]').click()
    const applyResp = await waitApply
    const applyBody = await applyResp.json()
    must(
      applyResp.status() === 200 && applyBody?.code === 0,
      `界面施加应成功：${applyResp.status()}/${JSON.stringify(applyBody)}`
    )

    // ② 接口真值：该角色该定义只有 1 行，remainingRounds === 2
    const applied = await apiProbe(page, buffListPath, 'GET')
    const trows0 = (applied.body?.data ?? []).filter((r) => r.targetId === ccId && r.buffId === buffId)
    must(trows0.length === 1, `施加后该角色该定义应只有 1 行：实际 ${JSON.stringify(trows0)}`)
    trowId = trows0[0].campaignBuffId
    must(trows0[0].remainingRounds === 2,
      `施加时填 2 回合 → remainingRounds 应为 2：实际 ${JSON.stringify(trows0[0])}`)

    // ②' 即时结算真值：HEALTH_POINT -1 应在施加那一刻写进角色卡（/board 读，不靠 UI）
    if (Number.isFinite(hpBefore)) {
      const boardAfter = await apiProbe(page, `/api/campaigns/${campaignId}/board`, 'GET')
      const ccAfter = (boardAfter.body?.data?.characters ?? []).find((c) => c.campaignCharacterId === ccId)
      must(
        ccAfter?.healthPoint === hpBefore - 1,
        `即时结算类（生命值 -1）应在施加时把角色卡当前生命从 ${hpBefore} 扣到 ${hpBefore - 1}：实际 ${JSON.stringify(ccAfter?.healthPoint)}`
      )
    }

    // ③ 推进一次战役回合 → 剩余 2−1 = 1
    const advance1 = await apiProbe(page, `/api/battles/${battleId}/rounds/next`, 'POST')
    must(advance1.status === 200 && advance1.body?.code === 0,
      `第一次「下一回合」应成功：${advance1.status}/${JSON.stringify(advance1.body)}`)
    const after1 = await apiProbe(page, buffListPath, 'GET')
    const trows1 = (after1.body?.data ?? []).filter((r) => r.targetId === ccId && r.buffId === buffId)
    must(trows1.length === 1 && trows1[0].remainingRounds === 1,
      `推进一回合后应剩 1 回合：实际 ${JSON.stringify(trows1)}`)

    // ④ 再推进一次 → 归零即物理删除，该行消失
    const advance2 = await apiProbe(page, `/api/battles/${battleId}/rounds/next`, 'POST')
    must(advance2.status === 200 && advance2.body?.code === 0,
      `第二次「下一回合」应成功：${advance2.status}/${JSON.stringify(advance2.body)}`)
    const after2 = await apiProbe(page, buffListPath, 'GET')
    const trows2 = (after2.body?.data ?? []).filter((r) => r.targetId === ccId && r.buffId === buffId)
    must(trows2.length === 0,
      `再推进一回合后归零的行应被物理删除（§28 R6）：实际 ${JSON.stringify(trows2)}`)

    await page.screenshot({ path: path.join(OUT, '111-b71-campaign-buff-tick.png') })
  } finally {
    // 自清理：移除可能残留的实例行 + 停用定义（战役 / 剧本 / 图 / 卡与其它批次同口径，无删除端点）
    if (trowId) {
      await apiProbe(page, `/api/campaigns/${campaignId}/buffs/${trowId}/remove`, 'POST').catch(() => {})
    }
    await b71DisableBuff(buffId).catch(() => {})
  }

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `本条链路不该有未捕获异常：${errs.join(' | ')}`)
})

// ---------- 判据 112（批次 74 / D94）：地图编辑里放 / 移 NPC（UI 全链路）----------
await check('批次74-112：地图编辑「放 NPC」——下拉选 NPC 自动切工具 / 点画布放位 / 再点邻格移动 / 离场 / ◆ 标记随放位出现且随离场消失（§71.1）', async () => {
  const before = pageErrors.length
  const suffix = Date.now().toString().slice(-6)

  // 夹具：一张 3×4 的图 + 一张专用 NPC（复用既有取法；用图编辑动线，不需要战役）
  const fresh = await b26CreateScenarioCampaignMap({
    scenarioName: `B74剧本_${suffix}`,
    chapterName: `B74章节_${suffix}`,
    mapName: `B74地图_${suffix}`,
    rowCount: 3,
    colCount: 4
  })
  must(!!fresh.mapId, `本轮地图应已建好：${JSON.stringify(fresh)}`)
  const npcId = await b31CreateNpc(`B74站位NPC_${suffix}`, {
    strength: 2, constitution: 2, spirit: 2, agility: 2, charm: 2
  })
  const npcName = `B74站位NPC_${suffix}`

  // ① 真界面：打开地图详情 → NPC 下拉出现该卡 → 选中后自动切「放 NPC」工具
  await page.goto(`${BASE}/maps/${fresh.mapId}`, { waitUntil: 'domcontentloaded' })
  await page.locator('[data-testid="map-npc-select"]').waitFor({ state: 'visible', timeout: 20000 })
  await pickSelectByText(page, page.locator('[data-testid="map-npc-select"]'), npcName)
  await page.locator('[data-testid="map-npc-tool-hint"]').waitFor({ state: 'visible', timeout: 15000 })
  await page
    .locator('.el-radio-group .el-radio-button')
    .filter({ hasText: '放 NPC' })
    .locator('input[type="radio"]')
    .waitFor({ state: 'visible', timeout: 15000 })
    .catch(() => {})
  // 工具选中态用 checked 属性判（radio input）
  const npcToolChecked = await page
    .locator('.el-radio-group .el-radio-button')
    .filter({ hasText: '放 NPC' })
    .locator('input[type="radio"]')
    .isChecked()
  must(npcToolChecked, '选中 NPC 后「放 NPC」工具应自动成为当前工具')

  // ② 点画布 (0,0) 放位：等 PUT .../position 返回 200 → ◆ 标记出现（/characters 读回 1 行）
  const editorCanvas = page.locator('[data-testid="map-editor-canvas"]')
  await editorCanvas.waitFor({ state: 'visible', timeout: 15000 })
  /** 点画布某一格格心：编辑器画布的格宽是自动适配的（不可写死像素），从 CSS 实际尺寸反算。 */
  async function clickEditorCell(rowNo, colNo) {
    const geom = await editorCanvas.evaluate((el) => ({ w: el.clientWidth, h: el.clientHeight }))
    const cols = 4
    const rows = 3
    await editorCanvas.click({
      position: {
        x: ((colNo + 0.5) / cols) * geom.w,
        y: ((rowNo + 0.5) / rows) * geom.h
      }
    })
  }
  const waitPlace1 = page.waitForResponse(
    (r) => r.request().method() === 'PUT' && new URL(r.url()).pathname === `/api/characters/${npcId}/position`
  )
  await clickEditorCell(0, 0)
  const place1 = await waitPlace1
  const place1Body = await place1.json()
  must(
    place1.status() === 200 && place1Body?.code === 0 && place1Body?.data?.status === 'ON_MAP',
    `点画布 (0,0) 放位应成功：${place1.status()}/${JSON.stringify(place1Body)}`
  )
  await page.waitForFunction(
    (name) => document.querySelector('[data-testid="map-npc-onmap"]')?.textContent?.includes('(0, 0)'),
    undefined,
    { timeout: 15000 }
  )
  const marks1 = await apiProbe(page, `/api/maps/${fresh.mapId}/characters`, 'GET')
  must(
    marks1.body?.code === 0 && (marks1.body.data ?? []).length === 1 &&
      marks1.body.data[0].characterId === npcId && marks1.body.data[0].rowNo === 0,
    `放位后 /characters 应返回 1 行 ON_MAP 在 (0,0)：${JSON.stringify(marks1.body)}`
  )

  // ③ 再点邻格 (1,0) = 移动（同一端点；体力被扣，状态仍 ON_MAP）
  const waitPlace2 = page.waitForResponse(
    (r) => r.request().method() === 'PUT' && new URL(r.url()).pathname === `/api/characters/${npcId}/position`
  )
  await clickEditorCell(1, 0)
  const place2 = await waitPlace2
  const place2Body = await place2.json()
  must(
    place2.status() === 200 && place2Body?.code === 0 &&
      place2Body?.data?.rowNo === 1 && place2Body?.data?.status === 'ON_MAP',
    `再点 (1,0) 应移动成功：${place2.status()}/${JSON.stringify(place2Body)}`
  )
  const marks2 = await apiProbe(page, `/api/maps/${fresh.mapId}/characters`, 'GET')
  must(
    (marks2.body?.data ?? []).length === 1 && marks2.body.data[0].rowNo === 1,
    `移动后 /characters 仍 1 行且坐标变 (1,0)：${JSON.stringify(marks2.body)}`
  )

  // ④ 工具栏「离场」→ 二次确认 → OFF_MAP、标记消失
  await page.locator('[data-testid="map-npc-leave"]').click()
  const leaveBox = page.locator('.el-message-box').filter({ hasText: '离场' })
  await leaveBox.waitFor({ state: 'visible', timeout: 15000 })
  await leaveBox.locator('.el-button--primary').click()
  await page.waitForFunction(
    (name) => document.querySelector('[data-testid="map-npc-onmap"]')?.textContent?.includes('未在图上'),
    undefined,
    { timeout: 15000 }
  )
  const marks3 = await apiProbe(page, `/api/maps/${fresh.mapId}/characters`, 'GET')
  must(
    marks3.body?.code === 0 && (marks3.body.data ?? []).length === 0,
    `离场后 /characters 应为空：${JSON.stringify(marks3.body)}`
  )

  await page.screenshot({ path: path.join(OUT, '112-b74-map-editor-npc.png') })

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `本条链路不该有未捕获异常：${errs.join(' | ')}`)
})

// ---------- 判据 113（批次 75 / D95）：战役镜像（拉卡即复制，NPC 侧双轨）----------
await check('批次75-113：战役镜像——拉卡即复制 NPC 副本（改实际卡名/数值不进战役）/ 增减益即时扣血只落副本 / NPC 跨图站位不再 40953、无副本 NPC 仍 40953（§72.3 / §72.4 / §72.5）', async () => {
  const before = pageErrors.length
  const suffix = Date.now().toString().slice(-6)

  // 夹具：两章剧本 + 第 1 章地图 + 战役（b26 helper 会发布章节与剧本、上架、建战役）
  const fresh = await b26CreateScenarioCampaignMap({
    scenarioName: `B75剧本_${suffix}`,
    chapterName: `B75章节_${suffix}`,
    campaignName: `B75战役_${suffix}`,
    mapName: `B75地图_${suffix}`,
    rowCount: 3,
    colCount: 4
  })
  must(!!fresh.campaignId && !!fresh.mapId && !!fresh.chapterId,
    `本轮战役 / 地图应已建好：${JSON.stringify(fresh)}`)

  // ② 第 2 章 + 第 2 张图（跨图站位判据用：剧本已发布，新章节单独发布即可）
  const ch2 = await apiProbe(page, `/api/scenarios/${fresh.scenarioId}/chapters`, 'POST', {
    chapterNo: 2, chapterName: `B75第二章_${suffix}`, chapterContent: '第二章正文'
  })
  must(ch2.status === 200 && ch2.body?.code === 0,
    `建第 2 章应成功：${ch2.status}/${JSON.stringify(ch2.body)}`)
  const chapter2Id = ch2.body.data.chapterId
  const ch2Pub = await apiProbe(page, `/api/chapters/${chapter2Id}/publish`, 'POST')
  must(ch2Pub.status === 200 && ch2Pub.body?.code === 0,
    `发布第 2 章应成功：${ch2Pub.status}/${JSON.stringify(ch2Pub.body)}`)
  const map2 = await apiProbe(page, '/api/maps', 'POST', {
    chapterId: chapter2Id, mapName: `B75地图2_${suffix}`, rowCount: 3, colCount: 4, mapType: 'OUTDOOR'
  })
  must(map2.status === 200 && map2.body?.code === 0,
    `建第 2 张图应成功：${map2.status}/${JSON.stringify(map2.body)}`)
  const map2Id = map2.body.data.mapId

  // ③ 建 NPC 并拉卡进战役 → 镜像建立
  const npcName = `B75镜像NPC_${suffix}`
  const npcId = await b31CreateNpc(npcName, {
    strength: 2, constitution: 2, spirit: 2, agility: 2, charm: 2
  })
  const addRow = await apiProbe(page, `/api/campaigns/${fresh.campaignId}/characters`, 'POST', {
    characterId: npcId
  })
  must(addRow.status === 200 && addRow.body?.code === 0,
    `拉 NPC 进战役应成功：${addRow.status}/${JSON.stringify(addRow.body)}`)
  const ccId = addRow.body.data.campaignCharacterId

  /** 从 /board 取本战役该角色行（数值与名字的真值出口）。 */
  async function boardRowOf() {
    const board = await apiProbe(page, `/api/campaigns/${fresh.campaignId}/board`, 'GET')
    must(board.status === 200 && board.body?.code === 0,
      `/board 应可读：${board.status}/${JSON.stringify(board.body)}`)
    const rows = (board.body?.data?.characters ?? []).filter((c) => c.campaignCharacterId === ccId)
    must(rows.length === 1, `/board 应含本战役角色行 ${ccId}：${JSON.stringify(board.body?.data?.characters)}`)
    return rows[0]
  }
  const hpMirror = (await boardRowOf()).healthPoint
  must(typeof hpMirror === 'number', `镜像行应有 healthPoint：实际 ${JSON.stringify(hpMirror)}`)

  // ④ 改实际卡（名字 + 数值列）→ /board 仍是副本值（镜像后实际变化不进战役）
  const rename = await apiProbe(page, `/api/npc-characters/${npcId}`, 'PUT', {
    characterName: `${npcName}_改名后`
  })
  must(rename.status === 200 && rename.body?.code === 0,
    `改实际 NPC 卡名应成功：${rename.status}/${JSON.stringify(rename.body)}`)
  const afterRename = await boardRowOf()
  must(afterRename.characterName === npcName,
    `改实际卡名后 /board 应仍显示副本旧名「${npcName}」：实际「${afterRename.characterName}」`)
  must(afterRename.healthPoint === hpMirror,
    `改实际卡后 /board 生命值应不变（副本 ${hpMirror}）：实际 ${afterRename.healthPoint}`)

  // ⑤ 增减益即时结算 HEALTH_POINT −2：只落副本，实际卡不变
  const buffId = await b71CreateEnabledBuff(`B75扣血_${suffix}`, [
    { effectTarget: 'HEALTH_POINT', attrCode: null, effectValue: -2 }
  ])
  try {
    const applyBuff = await apiProbe(page, `/api/campaigns/${fresh.campaignId}/buffs`, 'POST', {
      campaignCharacterId: ccId, buffId, durationRounds: 2
    })
    must(applyBuff.status === 200 && applyBuff.body?.code === 0,
      `施加即时扣血增减益应成功：${applyBuff.status}/${JSON.stringify(applyBuff.body)}`)
    const afterBuff = await boardRowOf()
    must(afterBuff.healthPoint === hpMirror - 2,
      `战役内扣血应只改副本：期望 ${hpMirror - 2}，实际 ${afterBuff.healthPoint}`)
    const actualCard = await apiProbe(page, `/api/npc-characters/${npcId}`, 'GET')
    must(actualCard.status === 200 && actualCard.body?.code === 0,
      `读实际 NPC 卡应成功：${actualCard.status}/${JSON.stringify(actualCard.body)}`)
    must(actualCard.body.data.healthPoint === hpMirror,
      `实际卡生命值不得被战役结算改写：实际 ${actualCard.body.data.healthPoint}（镜像时的值 ${hpMirror}）`)
  } finally {
    await b71DisableBuff(buffId).catch(() => {})
  }

  // ⑥ 站位双轨：
  //   a) 该 NPC 已站在第 1 章图上 → 再放第 2 章图**不再 40953**（有副本，跨图豁免）
  const placeHere = await apiProbe(page, `/api/characters/${npcId}/position`, 'PUT', {
    mapId: fresh.mapId, rowNo: 0, colNo: 0
  })
  must(placeHere.status === 200 && placeHere.body?.code === 0,
    `NPC 首次落位应成功：${placeHere.status}/${JSON.stringify(placeHere.body)}`)
  const placeOtherMap = await apiProbe(page, `/api/characters/${npcId}/position`, 'PUT', {
    mapId: map2Id, rowNo: 1, colNo: 1
  })
  must(placeOtherMap.status === 200 && placeOtherMap.body?.code === 0,
    `有副本的 NPC 跨图放位不得再报 40953：${placeOtherMap.status}/${JSON.stringify(placeOtherMap.body)}`)

  //   b) 负控：另一张**没拉进任何战役**的 NPC（无副本）跨图仍 40953 —— 豁免只对有副本的卡生效
  const plainNpcId = await b31CreateNpc(`B75无副本NPC_${suffix}`, {
    strength: 2, constitution: 2, spirit: 2, agility: 2, charm: 2
  })
  const plainHere = await apiProbe(page, `/api/characters/${plainNpcId}/position`, 'PUT', {
    mapId: fresh.mapId, rowNo: 0, colNo: 2
  })
  must(plainHere.status === 200 && plainHere.body?.code === 0,
    `无副本 NPC 首次落位应成功：${plainHere.status}/${JSON.stringify(plainHere.body)}`)
  const plainCross = await apiProbe(page, `/api/characters/${plainNpcId}/position`, 'PUT', {
    mapId: map2Id, rowNo: 0, colNo: 0
  })
  must(plainCross.status === 409 && plainCross.body?.code === 40953,
    `无副本 NPC 跨图放位仍应 40953：${plainCross.status}/${JSON.stringify(plainCross.body)}`)

  await page.screenshot({ path: path.join(OUT, '113-b75-campaign-mirror.png') })

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `本条链路不该有未捕获异常：${errs.join(' | ')}`)
})

// =====================================================================================
// 批次 76 / D96：地图格详情补全（114）+ 移动被挡提示（115）
//
// 背景：右键格子看详情（D80）已有骨架，但「效果说明」恒为 `—`；移动被挡时只笼统说「没有可通行的路径」。
// 本批只补**前端展示与提示**：`/board` 末尾追加稀疏顶层数组 `cellBuffs`（接口数不变），
// 前端把「该格角色 / 该格增减益」显示出来，并在被别的角色挡住时点名是谁。
// =====================================================================================

/**
 * 批次 76：2D 画布公布的等距投影参数（与 `CampaignBoardCanvas.vue` 的 `centerOf` 逐字同一条公式）。
 *
 * 先等画布读到目标行列 / 棋子数（board 数据到达），再读参数；读不到可用参数就直接报出实际值。
 */
async function b76Canvas2d(expectRows, expectCols, expectTokens) {
  const canvas = page.locator('[data-testid="campaign-board-canvas"]')
  await canvas.waitFor({ state: 'visible', timeout: 25000 })
  await page
    .waitForFunction(
      ([rows, cols, tokens]) => {
        const el = document.querySelector('[data-testid="campaign-board-canvas"]')
        return (
          !!el &&
          Number(el.dataset.rowCount) === rows &&
          Number(el.dataset.colCount) === cols &&
          Number(el.dataset.tokenCount) === tokens
        )
      },
      [expectRows, expectCols, expectTokens],
      { timeout: 25000 }
    )
    .catch(() => undefined)
  const geo = await canvas.evaluate((el) => ({
    rowCount: Number(el.dataset.rowCount),
    colCount: Number(el.dataset.colCount),
    halfW: Number(el.dataset.halfW),
    halfH: Number(el.dataset.halfH),
    originX: Number(el.dataset.originX),
    originY: Number(el.dataset.originY),
    scale: Number(el.dataset.scale),
    reachableCount: Number(el.dataset.reachableCount),
    tokenCount: Number(el.dataset.tokenCount)
  }))
  must(
    geo.rowCount === expectRows && geo.colCount === expectCols,
    `画布应读到 ${expectRows} 行 × ${expectCols} 列（/board 的 rowCount/colCount）：实际 ${geo.rowCount} × ${geo.colCount}`
  )
  must(
    geo.tokenCount === expectTokens,
    `画布上的棋字数应为 ${expectTokens}（/board 里位置非空的角色）：实际 ${geo.tokenCount}`
  )
  must(
    Number.isFinite(geo.originX) &&
      Number.isFinite(geo.originY) &&
      Number.isFinite(geo.halfW) &&
      geo.halfW > 0 &&
      Number.isFinite(geo.halfH) &&
      geo.halfH > 0 &&
      Number.isFinite(geo.scale) &&
      geo.scale > 0,
    `2D 画布应公布等距投影参数（data-origin-x / origin-y / half-w / half-h / scale）：实际 ${JSON.stringify(geo)}`
  )
  return { canvas, ...geo }
}

/**
 * 批次 76：格心 → 画布 CSS 坐标（`locator.click({ position })` 以画布盒子左上角为原点）。
 *
 * 逻辑坐标与组件 `centerOf` 相同：`x = originX + (col - row) * halfW`、
 * `y = originY + (col + row) * halfH + halfH`；CSS 坐标 = 逻辑坐标 × `data-scale`。
 *
 * `offsetHalfH` 以 halfH 为单位：`0.9` = 点在**菱形下部**（避开棋子命中区，右键命中的才是格子）；
 * `-(0.2 + 0.9 * 半径 / halfH)` = 点在**棋子中心**（`tokenAt` 的判定点）。
 */
function b76CellPoint(geo, rowNo, colNo, offsetHalfH = 0) {
  return {
    x: (geo.originX + (colNo - rowNo) * geo.halfW) * geo.scale,
    y:
      (geo.originY + (colNo + rowNo) * geo.halfH + geo.halfH + offsetHalfH * geo.halfH) * geo.scale
  }
}

/** 棋子命中点（`CampaignBoardCanvas#tokenAt`：格心上移 `0.2*halfH + 0.9*半径`，半径 `max(4, round(halfW/2))`）。 */
function b76TokenPoint(geo, rowNo, colNo) {
  const radius = Math.max(4, Math.round(geo.halfW * 0.5))
  const offsetHalfH = -(Math.round(geo.halfH * 0.2) + radius * 0.9) / geo.halfH
  return b76CellPoint(geo, rowNo, colNo, offsetHalfH)
}

/** 等某个 toast 出现（ElMessage 3 秒后自动消失，必须在它消失前断言）。 */
async function b76WaitToast(needle) {
  await page.waitForFunction(
    (want) => Array.from(document.querySelectorAll('.el-message')).some((el) => (el.textContent ?? '').includes(want)),
    needle,
    { timeout: 10000 }
  )
}

/** 当前页面上的全部 toast 文本（空白折叠，便于 `includes` 断言）。 */
async function b76Toasts() {
  return (await page.locator('.el-message').allInnerTexts().catch(() => [])).map((t) =>
    String(t).replace(/\s+/g, ' ').trim()
  )
}

/**
 * 批次 76 / 契约 §4.2 第 115 条：**在浏览器里**按 `boardLogic.ts` 同一口径算两套可达集，并找绕行格。
 *
 * 口径（与 `reachableCells` / `findPath` 逐字一致，别在这里另加规则）：
 * - 邻居 = **8 邻**（四正 + 四斜）；进入一格的代价 = **目标格自己的 `moveCost`**（缺省 1）；
 * - `passable !== 1` 不可进入；`blocked`（别的角色所在格）不可进入；
 * - 可达 = 累计消耗 ≤ 剩余体力（原地不计入集合）；
 * - 「只能绕行」的格 = blocked 版可达，且**不 blocked 版的最短路径会穿过某个被占格**——
 *   说明角色确实把「本来最近的那条路」堵住了，只能绕。
 */
async function b76ReachablePlan(payload) {
  return page.evaluate((p) => {
    const { rowCount, colCount, cells, blockedKeys, start, stamina } = p
    const keyOf = (r, c) => `${r}:${c}`
    const byKey = new Map((cells ?? []).map((c) => [keyOf(c.rowNo, c.colNo), c]))
    const passableOf = (cell) =>
      cell && cell.passable !== null && cell.passable !== undefined ? cell.passable : 1
    const moveCostOf = (cell) =>
      Math.max(0, cell && cell.moveCost !== null && cell.moveCost !== undefined ? cell.moveCost : 1)
    const neighbours = (r, c) => [
      [r - 1, c],
      [r + 1, c],
      [r, c - 1],
      [r, c + 1],
      [r - 1, c - 1],
      [r - 1, c + 1],
      [r + 1, c - 1],
      [r + 1, c + 1]
    ]

    // 与 `reachableCells` 同口径：8 邻 + 「进入格 moveCost」 + 可再入队松弛（0 权边也收敛到最小）
    function reachableCost(blockedSet) {
      const cost = new Map([[keyOf(start.rowNo, start.colNo), 0]])
      const queue = [[start.rowNo, start.colNo]]
      let head = 0
      while (head < queue.length) {
        const [r, c] = queue[head]
        head += 1
        const base = cost.get(keyOf(r, c)) ?? 0
        for (const [nr, nc] of neighbours(r, c)) {
          if (nr < 0 || nc < 0 || nr >= rowCount || nc >= colCount) continue
          const key = keyOf(nr, nc)
          if (blockedSet.has(key)) continue
          const cell = byKey.get(key)
          if (passableOf(cell) !== 1) continue
          const next = base + moveCostOf(cell)
          if (next > stamina) continue
          const known = cost.get(key)
          if (known !== undefined && known <= next) continue
          cost.set(key, next)
          queue.push([nr, nc])
        }
      }
      cost.delete(keyOf(start.rowNo, start.colNo))
      return cost
    }

    // 与 `findPath` 同口径：8 邻 Dijkstra（非负权），返回不含起点的最短路径与累计消耗
    function shortestPath(blockedSet, targetRow, targetCol) {
      const startKey = keyOf(start.rowNo, start.colNo)
      const targetKey = keyOf(targetRow, targetCol)
      const targetCell = byKey.get(targetKey)
      if (blockedSet.has(targetKey) || passableOf(targetCell) !== 1) return null
      const dist = new Map([[startKey, 0]])
      const prev = new Map()
      const visited = new Set()
      for (;;) {
        let currentKey = null
        let currentCost = Infinity
        for (const [key, cost] of dist) {
          if (visited.has(key) || cost >= currentCost) continue
          currentKey = key
          currentCost = cost
        }
        if (currentKey === null) return null
        if (currentKey === targetKey) break
        visited.add(currentKey)
        const [r, c] = currentKey.split(':').map(Number)
        for (const [nr, nc] of neighbours(r, c)) {
          if (nr < 0 || nc < 0 || nr >= rowCount || nc >= colCount) continue
          const key = keyOf(nr, nc)
          if (blockedSet.has(key)) continue
          const cell = byKey.get(key)
          if (passableOf(cell) !== 1) continue
          const next = currentCost + moveCostOf(cell)
          const known = dist.get(key)
          if (known !== undefined && known <= next) continue
          dist.set(key, next)
          prev.set(key, currentKey)
        }
      }
      const path = []
      let cursor = targetKey
      while (cursor !== startKey) {
        const parent = prev.get(cursor)
        if (parent === undefined) return null
        const [r, c] = cursor.split(':').map(Number)
        path.push({ rowNo: r, colNo: c })
        cursor = parent
      }
      path.reverse()
      return { path, cost: dist.get(targetKey) }
    }

    const blocked = new Set(blockedKeys ?? [])
    const blockedReach = reachableCost(blocked)
    const freeReach = reachableCost(new Set())
    let detour = null
    for (const [key, blockedCost] of blockedReach) {
      const [rowNo, colNo] = key.split(':').map(Number)
      const free = shortestPath(new Set(), rowNo, colNo)
      if (!free) continue
      const crossesCharacter = free.path.some((step) => blocked.has(keyOf(step.rowNo, step.colNo)))
      if (!crossesCharacter) continue
      const better =
        detour === null ||
        blockedCost < detour.blockedCost ||
        (blockedCost === detour.blockedCost &&
          (rowNo < detour.rowNo || (rowNo === detour.rowNo && colNo < detour.colNo)))
      if (better) {
        detour = {
          rowNo,
          colNo,
          blockedCost,
          freeCost: free.cost,
          freePathLength: free.path.length
        }
      }
    }
    return { blockedCount: blockedReach.size, freeCount: freeReach.size, detour }
  }, payload)
}

// ---------- 判据 114（批次 76 / D96）：地图格详情补全（真实数据）----------
await check('批次76-114：/board.cellBuffs 恰 1 行（名称/类别/剩余 3 回合/生命值 -2）且 cells[0] 仍 5 键 / 右键格子抽屉 7 行含「该格角色 + 该格增减益」「效果说明」行已删（§73 / §2 / §4.2）', async () => {
  await ensureShopSession()
  const before = pageErrors.length
  const suffix = Date.now().toString().slice(-6)
  const buffName = `B76格增减益_${suffix}`
  const npcName = `B76格子NPC_${suffix}`
  let mapId = ''
  let mapCellId = ''
  let buffId = ''

  try {
    // ---------- ① 夹具：剧本 / 章节 / 发布 / 上架 + 3×3 图（campaignName: null = 只建到图）----------
    const fresh = await b26CreateScenarioCampaignMap({
      scenarioName: `B76剧本_${suffix}`,
      chapterName: `B76章节_${suffix}`,
      campaignName: null,
      mapName: `B76地图_${suffix}`,
      rowCount: 3,
      colCount: 3
    })
    must(
      !!fresh.scenarioId && !!fresh.chapterId && !!fresh.mapId,
      `本轮剧本 / 章节 / 地图应已建好：${JSON.stringify(fresh)}`
    )
    must(
      fresh.campaignId === null,
      `campaignName=null 时 helper 只建到图、不建战役（本批要「先挂模板再建战役」触发 materialize）：实际 campaignId=${JSON.stringify(fresh.campaignId)}`
    )
    mapId = fresh.mapId

    // ---------- ② 增减益定义（生命值 -2，默认持续 3）→ 挂到 (1,1)（持续 3）----------
    buffId = await b71CreateEnabledBuff(
      buffName,
      [{ effectTarget: 'HEALTH_POINT', attrCode: null, effectValue: -2 }],
      3
    )
    const cellList = await apiProbe(page, `/api/maps/${mapId}/cells`, 'GET')
    must(
      cellList.status === 200 && cellList.body?.code === 0,
      `读 3×3 图的地图格应成功：${cellList.status}/${JSON.stringify(cellList.body)}`
    )
    const cellRow = (cellList.body?.data ?? []).find((c) => c.rowNo === 1 && c.colNo === 1)
    must(
      !!cellRow?.mapCellId,
      `3×3 图应含 (1,1) 这一格：实际 ${JSON.stringify((cellList.body?.data ?? []).map((c) => [c.rowNo, c.colNo]))}`
    )
    mapCellId = cellRow.mapCellId
    const attach = await apiProbe(page, `/api/maps/${mapId}/cells/${mapCellId}/buffs/${buffId}`, 'PUT', {
      durationRounds: 3
    })
    must(
      attach.status === 200 && attach.body?.code === 0,
      `把增减益挂到 (1,1) 应成功：${attach.status}/${JSON.stringify(attach.body)}`
    )

    // ---------- ③ 建战役 B（物化第 1 章）→ /board 真值 ----------
    const created = await apiProbe(page, '/api/campaigns', 'POST', {
      campaignName: `B76战役_${suffix}`,
      scenarioId: fresh.scenarioId
    })
    must(
      created.status === 200 && created.body?.code === 0,
      `建战役应成功（触发本章 materialize）：${created.status}/${JSON.stringify(created.body)}`
    )
    const campaignId = created.body.data.campaignId
    const boardResp = await apiProbe(page, `/api/campaigns/${campaignId}/board`, 'GET')
    must(
      boardResp.status === 200 && boardResp.body?.code === 0,
      `/board 应可读：${boardResp.status}/${JSON.stringify(boardResp.body)}`
    )
    const boardView = boardResp.body.data
    must(
      Array.isArray(boardView.cellBuffs),
      `/board 应带稀疏顶层数组 cellBuffs（没有实例行也必须是 []，不能是 null）：实际 ${JSON.stringify(boardView.cellBuffs)}`
    )
    must(
      boardView.cellBuffs.length === 1,
      `/board.cellBuffs 应恰 1 行（本轮只在 (1,1) 挂了一条模板）：实际 ${JSON.stringify(boardView.cellBuffs)}`
    )
    const cellBuff = boardView.cellBuffs[0]
    must(
      cellBuff.rowNo === 1 && cellBuff.colNo === 1,
      `格增减益坐标应为 (1,1)：实际 ${JSON.stringify(cellBuff)}`
    )
    must(
      cellBuff.buffId === buffId && cellBuff.buffName === buffName && cellBuff.buffCategory === 'DEBUFF',
      `格增减益行应带回定义 id / 名称 / 类别：实际 ${JSON.stringify(cellBuff)}`
    )
    must(
      cellBuff.remainingRounds === 3,
      `格增减益剩余回合应为 3（物化自模板 durationRounds=3）：实际 ${JSON.stringify(cellBuff.remainingRounds)}`
    )
    must(
      Array.isArray(cellBuff.effects) &&
        cellBuff.effects.length === 1 &&
        cellBuff.effects[0].effectTarget === 'HEALTH_POINT' &&
        cellBuff.effects[0].effectValue === -2,
      `格增减益效果应按定义展开为 HEALTH_POINT -2：实际 ${JSON.stringify(cellBuff.effects)}`
    )
    const firstCellKeys = Object.keys((boardView.cells ?? [])[0] ?? {})
    must(
      firstCellKeys.length === 5,
      `cells[0] 的键数必须仍是 5（体积纪律：不把说明塞进 cells）：实际 ${JSON.stringify(firstCellKeys)}`
    )

    // ---------- ④ NPC 拉进战役并放到 (1,1)（抽屉「该格角色」的数据来源）----------
    const npcId = await b31CreateNpc(npcName, {
      strength: 2,
      constitution: 2,
      spirit: 2,
      agility: 2,
      charm: 2
    })
    const added = await apiProbe(page, `/api/campaigns/${campaignId}/characters`, 'POST', {
      characterId: npcId
    })
    must(
      added.status === 200 && added.body?.code === 0,
      `把 NPC 拉进战役应成功：${added.status}/${JSON.stringify(added.body)}`
    )
    const placed = await apiProbe(page, `/api/characters/${npcId}/position`, 'PUT', {
      mapId,
      rowNo: 1,
      colNo: 1
    })
    must(
      placed.status === 200 && placed.body?.code === 0,
      `把 NPC 放到 (1,1) 应成功（同格有格增减益不影响站位）：${placed.status}/${JSON.stringify(placed.body)}`
    )

    // ---------- ⑤ 真浏览器：右键 (1,1) 菱形下部（避开棋子命中区）→ 「查看详情（格子）」→ 抽屉 ----------
    await page.goto(`${BASE}/campaigns/${campaignId}?renderer=2d`, { waitUntil: 'domcontentloaded' })
    await page.locator('[data-testid="campaign-workbench"]').waitFor({ state: 'visible', timeout: 25000 })
    const geo = await b76Canvas2d(3, 3, 1)
    await geo.canvas.click({ position: b76CellPoint(geo, 1, 1, 0.9), button: 'right' })
    const menuItem = page.locator('[data-testid="board-context-menu-item"]')
    await menuItem.waitFor({ state: 'visible', timeout: 15000 })
    const menuText = (await menuItem.innerText()).replace(/\s+/g, ' ').trim()
    must(
      menuText.includes('格子'),
      `右键 (1,1) 的菱形下部命中的应是「格子」（不是棋子，棋子命中区在格心上方）：实际菜单「${menuText}」`
    )
    await menuItem.click()
    await page.locator('[data-testid="board-detail-drawer"]').waitFor({ state: 'visible', timeout: 15000 })

    const charactersCell = page.locator('[data-testid="board-detail-cell-characters"]')
    await charactersCell.waitFor({ state: 'visible', timeout: 15000 })
    const charactersText = (await charactersCell.innerText()).replace(/\s+/g, ' ').trim()
    must(
      charactersText.includes(npcName),
      `「该格角色」应含放在 (1,1) 的 NPC 名「${npcName}」：实际「${charactersText}」`
    )
    must(
      charactersText.includes('NPC'),
      `「该格角色」应带字典 CHARACTER_KIND 的中文类别「NPC」：实际「${charactersText}」`
    )

    const buffsCell = page.locator('[data-testid="board-detail-cell-buffs"]')
    await buffsCell.waitFor({ state: 'visible', timeout: 15000 })
    // 字典是异步加载的：效果摘要里的「生命值」来自 `BUFF_EFFECT_TARGET` 的中文，
    // 字典没到位时会先渲染成码值。等它变成中文再断言（不是放宽判据，只是别把加载竞态当缺陷）。
    await page
      .waitForFunction(
        () => {
          const el = document.querySelector('[data-testid="board-detail-cell-buffs"]')
          return !!el && (el.textContent ?? '').includes('生命值')
        },
        undefined,
        { timeout: 15000 }
      )
      .catch(() => undefined)
    const buffsText = (await buffsCell.innerText()).replace(/\s+/g, ' ').trim()
    must(
      buffsText.includes(buffName),
      `「该格增减益」应含增减益名「${buffName}」：实际「${buffsText}」`
    )
    must(
      buffsText.includes('生命值') && buffsText.includes('-2'),
      `「该格增减益」的效果摘要应含「生命值 -2」（复用 buffShared.effectsSummaryOf 的口径）：实际「${buffsText}」`
    )
    must(
      buffsText.includes('剩 3 回合'),
      `「该格增减益」应带剩余回合「剩 3 回合」：实际「${buffsText}」`
    )
    must(
      (await page.locator('[data-testid="board-detail-effect"]').count()) === 0,
      '「效果说明」行已删：board-detail-effect 不应再存在于任何详情抽屉里'
    )
    const labels = (
      await page.locator('[data-testid="board-detail-drawer"] .el-descriptions__label').allInnerTexts()
    ).map((t) => String(t).replace(/\s+/g, ' ').trim())
    const wantLabels = ['行列', '地形', '可否通行', '移动消耗', '该格角色', '该格增减益', '是否在建筑内']
    must(
      labels.length === 7 && wantLabels.every((want, i) => labels[i] === want),
      `格子详情应固定 7 行且顺序为 ${JSON.stringify(wantLabels)}：实际 ${JSON.stringify(labels)}`
    )
    await page.screenshot({ path: path.join(OUT, '114-b76-cell-detail.png') })
  } finally {
    // 自清理：取消挂靠 + 停用定义（战役没有删除端点，实例行随战役留着——本条用独立剧本，不污染他条）
    if (mapId && mapCellId && buffId) {
      await apiProbe(page, `/api/maps/${mapId}/cells/${mapCellId}/buffs/${buffId}/remove`, 'POST').catch(() => {})
    }
    if (buffId) {
      await b71DisableBuff(buffId).catch(() => {})
    }
  }

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `本条链路不该有未捕获异常：${errs.join(' | ')}`)
})

// ---------- 判据 115（批次 76 / D96）：移动路径避让（占位角色真的从可达集里被剔除）----------
// 自包含夹具（Lead 要求，2026-11-06）：**不用演示战役**——「迷雾灯塔·在途团」的战斗状态 / 当前行动者 /
// 站位会被前面 113 条判据改过，把本条判据的成败挂在别人身上迟早假红。这里自建 4×4 图 + 战役 + 两张 NPC，
// 且**没有进行中的战斗**（`turn_order` 全空 → 战役层 currentActorCampaignCharacterId 为 null），
// 走契约 §1.2 的「面板行动者」回落路径（批次 65 已证明这种场景移动可用）：
//   - mover = `/board.characters[]` 里第一张「我能操作 + 在用 + 已放位」的卡（页面 `campaignFallbackActor`）；
//   - barrier = 另一张；mover 放 (0,0)、barrier 放 (0,1)（挡在 mover 右邻格，绕行格才存在）。
await check('批次76-115：移动模式下画布可达格数 = blocked 版且 < 不 blocked 版 / 点别的角色所在格提示「不能作为移动目标」且无确认条 / 点只能绕行的格出现确认条、取消不发写请求（§3 / §4.2）', async () => {
  await ensureShopSession()
  const before = pageErrors.length
  const suffix = Date.now().toString().slice(-6)

  // ---------- ① 自建夹具：剧本 / 章节 / 发布 / 上架 / 战役 + 4×4 图（无战斗）----------
  const fresh = await b26CreateScenarioCampaignMap({
    scenarioName: `B76移动剧本_${suffix}`,
    chapterName: `B76移动章节_${suffix}`,
    campaignName: `B76移动战役_${suffix}`,
    mapName: `B76移动地图_${suffix}`,
    rowCount: 4,
    colCount: 4
  })
  must(!!fresh.campaignId && !!fresh.mapId, `本轮战役 / 4×4 图应已建好：${JSON.stringify(fresh)}`)
  const campaignId = fresh.campaignId
  const mapId = fresh.mapId

  const moverName = `B76行动者_${suffix}`
  const barrierName = `B76挡路者_${suffix}`
  const npcNumbers = { strength: 2, constitution: 2, spirit: 2, agility: 2, charm: 2 }
  // ⚠️ 先建 mover 卡、先拉进战役：`/board.characters[]` 按 `cc.created_at` 升序，
  // 页面 `exploreActor` 取这个顺序里的第一张 → mover 必须排在 barrier 前面。
  const moverNpcId = await b31CreateNpc(moverName, npcNumbers)
  const barrierNpcId = await b31CreateNpc(barrierName, npcNumbers)
  const addMover = await apiProbe(page, `/api/campaigns/${campaignId}/characters`, 'POST', {
    characterId: moverNpcId
  })
  must(
    addMover.status === 200 && addMover.body?.code === 0,
    `把行动者 NPC「${moverName}」拉进战役应成功：${addMover.status}/${JSON.stringify(addMover.body)}`
  )
  const addBarrier = await apiProbe(page, `/api/campaigns/${campaignId}/characters`, 'POST', {
    characterId: barrierNpcId
  })
  must(
    addBarrier.status === 200 && addBarrier.body?.code === 0,
    `把挡路 NPC「${barrierName}」拉进战役应成功：${addBarrier.status}/${JSON.stringify(addBarrier.body)}`
  )
  const placeMover = await apiProbe(page, `/api/characters/${moverNpcId}/position`, 'PUT', {
    mapId,
    rowNo: 0,
    colNo: 0
  })
  must(
    placeMover.status === 200 && placeMover.body?.code === 0,
    `把行动者放到 (0,0) 应成功：${placeMover.status}/${JSON.stringify(placeMover.body)}`
  )
  const placeBarrier = await apiProbe(page, `/api/characters/${barrierNpcId}/position`, 'PUT', {
    mapId,
    rowNo: 0,
    colNo: 1
  })
  must(
    placeBarrier.status === 200 && placeBarrier.body?.code === 0,
    `把挡路者放到 (0,1) 应成功：${placeBarrier.status}/${JSON.stringify(placeBarrier.body)}`
  )

  // ---------- ② /board 真值：无战斗 + 行动者 / 挡路者 / 体力 ----------
  const boardView = await b64Board(campaignId)
  must(
    boardView.battle === null,
    `自建战役应**没有**进行中的战斗（本条走 §1.2 的「面板行动者」路径）：实际 ${JSON.stringify(boardView.battle)}`
  )
  const meResp = await apiProbe(page, '/api/users/me', 'GET')
  const myUserId = meResp.body?.data?.userId ?? ''
  must(!!myUserId, `读当前账号 userId 失败：${meResp.status}/${JSON.stringify(meResp.body)}`)
  // 页面 `campaignFallbackActor → exploreActor` 的判据：我能操作（ownerUserId === 我）+ 在用 + 已放位，
  // 按 `/board.characters[]` 顺序取第一张。
  const positioned = (boardView.characters ?? []).filter(
    (c) => c.ownerUserId === myUserId && c.status === 'ACTIVE' && c.rowNo !== null && c.colNo !== null
  )
  must(
    positioned.length === 2,
    `图上应恰有 2 张「我能操作 + 在用 + 已放位」的卡：实际 ${JSON.stringify(
      (boardView.characters ?? []).map((c) => ({
        name: c.characterName,
        owner: c.ownerUserId,
        status: c.status,
        row: c.rowNo,
        col: c.colNo
      }))
    )}`
  )
  const mover = positioned[0]
  const barrier = positioned[1]
  must(
    mover.characterName === moverName && mover.rowNo === 0 && mover.colNo === 0,
    `面板行动者应是**先放位**的「${moverName}」在 (0,0)（= /board.characters[] 顺序第一张，页面 exploreActor）：` +
      `实际 ${JSON.stringify({ name: mover.characterName, row: mover.rowNo, col: mover.colNo })}`
  )
  must(
    barrier.characterName === barrierName && barrier.rowNo === 0 && barrier.colNo === 1,
    `挡路角色应是「${barrierName}」在 (0,1)：实际 ${JSON.stringify({
      name: barrier.characterName,
      row: barrier.rowNo,
      col: barrier.colNo
    })}`
  )
  // 体力口径与页面 `refreshStamina` 相同：board 的 characters[].staminaPoint 优先，没有才读位置接口
  let stamina = typeof mover.staminaPoint === 'number' ? mover.staminaPoint : null
  if (stamina === null) {
    const posResp = await apiProbe(
      page,
      `/api/characters/${mover.characterId}/position?mapId=${encodeURIComponent(mapId)}`,
      'GET'
    )
    stamina =
      posResp.status === 200 &&
      posResp.body?.code === 0 &&
      typeof posResp.body.data?.staminaPoint === 'number'
        ? posResp.body.data.staminaPoint
        : null
  }
  must(
    typeof stamina === 'number' && stamina > 0,
    '面板行动者应读到剩余体力（可达格 BFS 的唯一输入）：' +
      `board.characters[].staminaPoint=${JSON.stringify(mover.staminaPoint)}、兜底后=${JSON.stringify(stamina)}`
  )

  const tokens = [mover, barrier].map((c) => ({
    campaignCharacterId: c.campaignCharacterId,
    characterName: c.characterName,
    rowNo: c.rowNo,
    colNo: c.colNo
  }))

  // ---------- ③ 浏览器里按 boardLogic 同口径算两套可达集 ----------
  const plan = await b76ReachablePlan({
    rowCount: Number(boardView.rowCount),
    colCount: Number(boardView.colCount),
    cells: (boardView.cells ?? []).map((c) => ({
      rowNo: c.rowNo,
      colNo: c.colNo,
      passable: c.passable,
      moveCost: c.moveCost
    })),
    blockedKeys: tokens.map((t) => `${t.rowNo}:${t.colNo}`),
    start: { rowNo: mover.rowNo, colNo: mover.colNo },
    stamina
  })
  must(
    plan.blockedCount > 0,
    `面板行动者（${mover.characterName}，体力 ${stamina}）在 4×4 图上应有可达格：实际 ${plan.blockedCount}`
  )
  must(
    plan.blockedCount < plan.freeCount,
    '把挡路角色所在格当 blocked 后可达格数必须变小（占位角色真的被剔除）：' +
      `blocked=${plan.blockedCount}、不 blocked=${plan.freeCount}`
  )
  must(
    !!plan.detour,
    '4×4 图上应存在「只能绕行到达」的格（不 blocked 的最短路径穿过挡路格）：' +
      `blocked 可达 ${plan.blockedCount} 格 / 不 blocked ${plan.freeCount} 格`
  )

  // ---------- ④ 桌面（2D 画布）：无战斗 → 面板行动者存在即「移动」可用 ----------
  await page.goto(`${BASE}/campaigns/${campaignId}?renderer=2d`, { waitUntil: 'domcontentloaded' })
  await page.locator('[data-testid="campaign-workbench"]').waitFor({ state: 'visible', timeout: 25000 })
  const moveButton = page.locator('[data-testid="board-move-button"]')
  await moveButton.waitFor({ state: 'visible', timeout: 20000 })
  const panelActorText = ((await page.locator('[data-testid="board-panel-actor"]').innerText().catch(() => '')) ?? '')
    .replace(/\s+/g, ' ')
    .trim()
  must(
    panelActorText.includes(moverName),
    `行动面板的行动者应是「${moverName}」（页面 exploreActor 选顺序第一张）：实际「${panelActorText}」`
  )
  const panelBlocked = ((await page.locator('[data-testid="board-panel-blocked"]').innerText().catch(() => '')) ?? '')
    .replace(/\s+/g, ' ')
    .trim()
  must(
    await moveButton.isEnabled(),
    `无战斗且面板行动者存在时「移动」按钮必须可点（§1.2 / 批次 65）：实际禁用；面板提示=${JSON.stringify(panelBlocked)}`
  )
  await moveButton.click()
  await page.locator('[data-testid="board-move-panel"]').waitFor({ state: 'visible', timeout: 15000 })

  const tokenCount = tokens.length
  await page
    .waitForFunction(
      (want) => {
        const el = document.querySelector('[data-testid="campaign-board-canvas"]')
        return !!el && Number(el.dataset.reachableCount) === want
      },
      plan.blockedCount,
      { timeout: 20000 }
    )
    .catch(() => undefined)
  const geo = await b76Canvas2d(Number(boardView.rowCount), Number(boardView.colCount), tokenCount)
  must(
    geo.reachableCount === plan.blockedCount,
    `画布 data-reachable-count 应等于「blocked 版可达格数」${plan.blockedCount}：实际 ${geo.reachableCount}` +
      `（不 blocked 版是 ${plan.freeCount}；两者不等才证明挡路角色所在格从可达集里被剔除了）`
  )

  // 从此刻起盯写请求：被挡 / 取消这两条路径都**不得**下发任何移动写请求（契约 §3 第 5 条）。
  // 无战斗时移动写口是 `PUT /api/characters/{id}/position`（不是 `/actions`），两条都盯。
  const writeRequests = []
  const trackWrite = (req) => {
    try {
      const u = new URL(req.url())
      if (req.method() === 'POST' && u.pathname.endsWith('/actions')) {
        writeRequests.push(`POST ${u.pathname}`)
      } else if (req.method() === 'PUT' && /^\/api\/characters\/[^/]+\/position$/.test(u.pathname)) {
        writeRequests.push(`PUT ${u.pathname}`)
      }
    } catch {
      // 非 http(s) / 非法 URL：与写请求无关
    }
  }
  page.on('request', trackWrite)

  try {
    // ---------- ⑤ 点「挡路角色所在格」→ 明确提示「不能作为移动目标」，且没有确认条 ----------
    // 点在菱形中心下方 0.9*halfH（避开棋子命中区）：左键命中的是**格子**，走 prepareMove 的分支 ①。
    await geo.canvas.click({ position: b76CellPoint(geo, barrier.rowNo, barrier.colNo, 0.9) })
    await b76WaitToast('不能作为移动目标')
    const warningToasts = await b76Toasts()
    must(
      warningToasts.some(
        (t) => t.includes('不能作为移动目标') && t.includes(barrier.characterName ?? barrier.campaignCharacterId)
      ),
      `点挡路角色所在格应提示「有「名字」站着，不能作为移动目标」：实际 toast=${JSON.stringify(warningToasts)}`
    )
    must(
      (await page.locator('[data-testid="board-path-confirm-bar"]').count()) === 0,
      '被别的角色占住时不出现「确认移动」条（连路径都不该算出来）'
    )

    // ---------- ⑥ 点「只能绕行到达」的格 → 出现确认条（预览含「格」）→ 取消（不发写请求） ----------
    await geo.canvas.click({ position: b76CellPoint(geo, plan.detour.rowNo, plan.detour.colNo) })
    await page.locator('[data-testid="board-path-confirm-bar"]').waitFor({ state: 'visible', timeout: 15000 })
    const previewText = (await page.locator('[data-testid="board-path-preview"]').innerText())
      .replace(/\s+/g, ' ')
      .trim()
    must(
      previewText.includes('格'),
      `绕行格的确认条预览应含「N 格」（本次移动格数）：实际「${previewText}」（候选格 ${JSON.stringify(plan.detour)}）`
    )
    await page.locator('[data-testid="board-path-cancel"]').click()
    await page
      .waitForFunction(() => document.querySelectorAll('[data-testid="board-path-confirm-bar"]').length === 0, undefined, {
        timeout: 10000
      })
      .catch(() => undefined)
    must(
      (await page.locator('[data-testid="board-path-confirm-bar"]').count()) === 0,
      '点「取消」后确认条应消失（不发任何写请求）'
    )
    must(
      writeRequests.length === 0,
      `「被挡住 / 取消」两条路径都不该下发移动写请求：实际 ${JSON.stringify(writeRequests)}`
    )

    // ---------- ⑦ 移动模式下点「自己」的棋子：沿用「行动者已经站在 (r, c) 这一格」（§3 第 3 条）----------
    await geo.canvas.click({ position: b76TokenPoint(geo, mover.rowNo, mover.colNo) })
    const selfText = `行动者已经站在 (${mover.rowNo}, ${mover.colNo}) 这一格`
    await b76WaitToast(selfText).catch(() => undefined)
    const selfToasts = await b76Toasts()
    must(
      selfToasts.some((t) => t.includes(selfText)),
      `移动模式下点自己的棋子应提示「${selfText}」：实际 toast=${JSON.stringify(selfToasts)}`
    )
  } finally {
    page.off('request', trackWrite)
  }

  await page.screenshot({ path: path.join(OUT, '115-b76-move-blocked.png') })

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `本条链路不该有未捕获异常：${errs.join(' | ')}`)
})

// =====================================================================================
// 批次 77 / D97：移动管理器（前端侧：桌面移动统一走战役层 MOVE + pathCells + triggeredBuffs）
//
// 用户原话：角色移动时把途经的地图格按顺序传给「移动管理器」，管理器判断途经格上是否有增减益，
// 有则把增减益挂到角色身上。契约拍板：所有角色触发、无豁免；桌面移动**统一**走
// `POST /campaigns/{id}/actions`（MOVE，带 `pathCells`），批次 65 局部 §1.6 的
// 「无战斗走 `PUT /characters/{id}/position`」例外**废止**。
// =====================================================================================

// ---------- 判据 116（批次 77 / D97）：移动途经格触发增减益（真实数据 + 真浏览器确认条）----------
await check('批次77-116：桌面无战斗移动统一走战役层 MOVE（battleId=null）/ pathCells 以回执为准 staminaCost=1 / 途经格增减益挂到角色（剩 3 回合、HP -2、格实例不消耗）/ toast「触发增减益」（§2 / §4 / §5.2）', async () => {
  await ensureShopSession()
  const before = pageErrors.length
  const suffix = Date.now().toString().slice(-6)
  const buffName = `B77移动触发_${suffix}`
  const npcName = `B77移动NPC_${suffix}`
  let mapId = ''
  let mapCellId = ''
  let buffId = ''

  try {
    // ---------- ① 夹具：剧本 / 章节 / 发布 / 上架 + 4×4 图（campaignName: null = 只建到图）----------
    const fresh = await b26CreateScenarioCampaignMap({
      scenarioName: `B77剧本_${suffix}`,
      chapterName: `B77章节_${suffix}`,
      campaignName: null,
      mapName: `B77地图_${suffix}`,
      rowCount: 4,
      colCount: 4
    })
    must(
      !!fresh.scenarioId && !!fresh.mapId,
      `本轮剧本 / 章节 / 4×4 图应已建好：${JSON.stringify(fresh)}`
    )
    must(
      fresh.campaignId === null,
      `campaignName=null 时 helper 只建到图（本批要「先挂模板、再建战役」触发 materialize）：实际 ${JSON.stringify(fresh.campaignId)}`
    )
    mapId = fresh.mapId

    // ---------- ② 增减益定义（生命值 -2、默认持续 3）→ 挂到 (0,1)（持续 3）----------
    buffId = await b71CreateEnabledBuff(
      buffName,
      [{ effectTarget: 'HEALTH_POINT', attrCode: null, effectValue: -2 }],
      3
    )
    const cellList = await apiProbe(page, `/api/maps/${mapId}/cells`, 'GET')
    must(
      cellList.status === 200 && cellList.body?.code === 0,
      `读 4×4 图的地图格应成功：${cellList.status}/${JSON.stringify(cellList.body)}`
    )
    const cellRow = (cellList.body?.data ?? []).find((c) => c.rowNo === 0 && c.colNo === 1)
    must(
      !!cellRow?.mapCellId,
      `4×4 图应含 (0,1) 这一格：实际 ${JSON.stringify(
        (cellList.body?.data ?? []).filter((c) => c.rowNo === 0).map((c) => [c.rowNo, c.colNo])
      )}`
    )
    mapCellId = cellRow.mapCellId
    const attach = await apiProbe(page, `/api/maps/${mapId}/cells/${mapCellId}/buffs/${buffId}`, 'PUT', {
      durationRounds: 3
    })
    must(
      attach.status === 200 && attach.body?.code === 0,
      `把格增减益挂到 (0,1) 应成功：${attach.status}/${JSON.stringify(attach.body)}`
    )

    // ---------- ③ 建战役（物化本章格实例）→ NPC 拉进战役、放 (0,0)（无战斗）----------
    const created = await apiProbe(page, '/api/campaigns', 'POST', {
      campaignName: `B77战役_${suffix}`,
      scenarioId: fresh.scenarioId
    })
    must(
      created.status === 200 && created.body?.code === 0,
      `建战役应成功（触发本章 materialize）：${created.status}/${JSON.stringify(created.body)}`
    )
    const campaignId = created.body.data.campaignId
    // 体质 4 → 生命上限 4（扣 2 后仍 > 0）；敏捷 2 → 体力上限 2×1+2 = 4（够走 1 格）
    const npcId = await b31CreateNpc(npcName, {
      strength: 2,
      constitution: 4,
      spirit: 2,
      agility: 2,
      charm: 0
    })
    const added = await apiProbe(page, `/api/campaigns/${campaignId}/characters`, 'POST', {
      characterId: npcId
    })
    must(
      added.status === 200 && added.body?.code === 0,
      `把 NPC 拉进战役应成功：${added.status}/${JSON.stringify(added.body)}`
    )
    const ccId = added.body.data.campaignCharacterId
    const placed = await apiProbe(page, `/api/characters/${npcId}/position`, 'PUT', {
      mapId,
      rowNo: 0,
      colNo: 0
    })
    must(
      placed.status === 200 && placed.body?.code === 0,
      `把 NPC 放到 (0,0) 应成功：${placed.status}/${JSON.stringify(placed.body)}`
    )

    // ---------- ④ 移动前真值：无战斗 / 格实例已物化 / HP 与体力 ----------
    const boardBefore = await b64Board(campaignId)
    must(
      boardBefore.battle === null,
      `自建战役应没有进行中的战斗（桌面移动不再依赖战斗上下文）：实际 ${JSON.stringify(boardBefore.battle)}`
    )
    must(
      Array.isArray(boardBefore.cellBuffs) && boardBefore.cellBuffs.length === 1,
      `/board.cellBuffs 应恰 1 行（模板挂在 (0,1) 之后才建战役 → 物化）：实际 ${JSON.stringify(boardBefore.cellBuffs)}`
    )
    must(
      boardBefore.cellBuffs[0].rowNo === 0 &&
        boardBefore.cellBuffs[0].colNo === 1 &&
        boardBefore.cellBuffs[0].remainingRounds === 3,
      `物化出来的格实例应是 (0,1)、剩 3 回合：实际 ${JSON.stringify(boardBefore.cellBuffs[0])}`
    )
    const beforeRow = (boardBefore.characters ?? []).find((c) => c.campaignCharacterId === ccId)
    must(!!beforeRow, `/board 应含刚拉进来的 NPC（${ccId}）：实际 ${JSON.stringify(boardBefore.characters)}`)
    must(
      beforeRow.rowNo === 0 && beforeRow.colNo === 0,
      `移动前 NPC 应在 (0,0)：实际 ${JSON.stringify({ row: beforeRow.rowNo, col: beforeRow.colNo })}`
    )
    must(
      typeof beforeRow.healthPoint === 'number' && beforeRow.healthPoint >= 3,
      `NPC 生命值应 ≥ 3（本条要验「-2 之后仍是正数」，避免触发 0 血不可战斗）：实际 ${JSON.stringify(beforeRow.healthPoint)}`
    )
    must(
      typeof beforeRow.staminaPoint === 'number' && beforeRow.staminaPoint >= 1,
      `NPC 剩余体力应 ≥ 1：实际 ${JSON.stringify(beforeRow.staminaPoint)}`
    )
    const hpBefore = beforeRow.healthPoint
    const staminaBefore = beforeRow.staminaPoint

    // ---------- ⑤ 真浏览器：2D 移动模式 → 点 (0,1) → 确认条 → 确认（观察真实请求）----------
    await page.goto(`${BASE}/campaigns/${campaignId}?renderer=2d`, { waitUntil: 'domcontentloaded' })
    await page.locator('[data-testid="campaign-workbench"]').waitFor({ state: 'visible', timeout: 25000 })
    const moveButton = page.locator('[data-testid="board-move-button"]')
    await moveButton.waitFor({ state: 'visible', timeout: 20000 })
    const panelBlockedText = ((await page.locator('[data-testid="board-panel-blocked"]').innerText().catch(() => '')) ??
      '')
      .replace(/\s+/g, ' ')
      .trim()
    must(
      await moveButton.isEnabled(),
      `无战斗且面板行动者存在时「移动」按钮应可点：实际禁用；面板提示=${JSON.stringify(panelBlockedText)}`
    )
    await moveButton.click()
    await page.locator('[data-testid="board-move-panel"]').waitFor({ state: 'visible', timeout: 15000 })
    const geo = await b76Canvas2d(4, 4, 1)
    await geo.canvas.click({ position: b76CellPoint(geo, 0, 1) })
    await page.locator('[data-testid="board-path-confirm-bar"]').waitFor({ state: 'visible', timeout: 15000 })
    const actionPath = `/api/campaigns/${campaignId}/actions`
    const waitMove = page.waitForResponse(
      (r) => r.request().method() === 'POST' && new URL(r.url()).pathname === actionPath,
      { timeout: 25000 }
    )
    await page.locator('[data-testid="board-path-confirm"]').click()
    const moveResp = await waitMove
    const moveBody = await moveResp.json()
    must(
      moveResp.status() === 200 && moveBody?.code === 0,
      `确认移动应成功（无战斗也走战役层 MOVE）：${moveResp.status()}/${JSON.stringify(moveBody)}`
    )
    const action = moveBody.data
    must(action.actionType === 'MOVE', `回执 actionType 应为 MOVE：实际 ${JSON.stringify(action.actionType)}`)
    must(
      action.battleId === null,
      `无战斗时 MOVE 回执 battleId 应为 null（统一走战役层，不依赖战斗上下文）：实际 ${JSON.stringify(action.battleId)}`
    )
    must(
      action.toRowNo === 0 && action.toColNo === 1,
      `回执终点应是 (0,1)：实际 ${JSON.stringify({ row: action.toRowNo, col: action.toColNo })}`
    )
    must(
      action.staminaCost === 1,
      `staminaCost 应是上送路径（含目标格）的 moveCost 之和 = 1：实际 ${JSON.stringify(action.staminaCost)}`
    )
    must(
      Array.isArray(action.triggeredBuffs),
      `MOVE 回执应带 triggeredBuffs（无触发时也是空数组，不是缺字段）：实际 ${JSON.stringify(action.triggeredBuffs)}`
    )
    must(
      action.triggeredBuffs.length === 1,
      `本次移动应只触发 (0,1) 那一条格增减益：实际 ${JSON.stringify(action.triggeredBuffs)}`
    )
    must(
      action.triggeredBuffs[0].buffId === buffId &&
        action.triggeredBuffs[0].buffName === buffName &&
        action.triggeredBuffs[0].remainingRounds === 3,
      `triggeredBuffs 应带回 buffId / buffName / 剩 3 回合（取自格实例）：实际 ${JSON.stringify(action.triggeredBuffs[0])}`
    )

    // ---------- ⑥ toast 与持久化真值（角色实例 / 行动记录 / HP / 格实例不消耗）----------
    await b76WaitToast('触发增减益').catch(() => undefined)
    const toasts = await b76Toasts()
    must(
      toasts.some((t) => t.includes('触发增减益') && t.includes(buffName)),
      `成功提示应追加「途经格触发增减益：${buffName}（剩 3 回合）」：实际 toast=${JSON.stringify(toasts)}`
    )

    const charBuffs = await apiProbe(page, `/api/campaigns/${campaignId}/buffs?targetType=CHARACTER`, 'GET')
    // ⚠️ `GET /campaigns/{id}/buffs` 的出参是 **CampaignBuffView（12 项）**，**没有 `campaignCharacterId`**：
    // 角色实例的「角色」在 `targetId`（`targetType = CHARACTER` 时指向 campaignCharacterId），
    // 所以要按 `targetType === 'CHARACTER' && targetId === ccId` 收窄（与既有冒烟第 111 条同一写法）。
    const appliedBuffs = (charBuffs.body?.data ?? []).filter(
      (b) => b.targetType === 'CHARACTER' && b.targetId === ccId
    )
    must(
      appliedBuffs.length === 1,
      `移动触发后该角色应恰有 1 条增减益实例：实际 ${JSON.stringify(appliedBuffs)}`
    )
    must(
      appliedBuffs[0].buffId === buffId && appliedBuffs[0].remainingRounds === 3,
      `角色实例应是该定义、剩 3 回合（取自格实例 remainingRounds）：实际 ${JSON.stringify(appliedBuffs[0])}`
    )

    const actionsResp = await apiProbe(page, actionPath, 'GET')
    const moveRows = (actionsResp.body?.data ?? []).filter((a) => a.actionType === 'MOVE')
    must(
      moveRows.length === 1,
      `战役层行动流水应恰有 1 条 MOVE：实际 ${JSON.stringify((actionsResp.body?.data ?? []).map((a) => a.actionType))}`
    )
    const lastMove = moveRows[0]
    must(
      lastMove.battleId === null,
      `MOVE 行动记录 battleId 应为 null（证明既没走战斗、也没走位置写口）：实际 ${JSON.stringify(lastMove.battleId)}`
    )
    must(
      lastMove.toRowNo === 0 && lastMove.toColNo === 1 && lastMove.staminaCost === 1,
      `MOVE 行动记录应是到 (0,1)、消耗 1：实际 ${JSON.stringify(lastMove)}`
    )

    const boardAfter = await b64Board(campaignId)
    const afterRow = (boardAfter.characters ?? []).find((c) => c.campaignCharacterId === ccId)
    must(!!afterRow, `/board 移动后应仍含该 NPC：实际 ${JSON.stringify(boardAfter.characters)}`)
    must(
      afterRow.rowNo === 0 && afterRow.colNo === 1,
      `移动后 NPC 应在 (0,1)：实际 ${JSON.stringify({ row: afterRow.rowNo, col: afterRow.colNo })}`
    )
    must(
      afterRow.healthPoint === hpBefore - 2,
      `即时结算 HEALTH_POINT -2 应落战役副本：期望 ${hpBefore - 2}、实际 ${JSON.stringify(afterRow.healthPoint)}`
    )
    must(
      afterRow.staminaPoint === staminaBefore - 1,
      `移动应扣 1 点体力（按 pathCells 之和）：期望 ${staminaBefore - 1}、实际 ${JSON.stringify(afterRow.staminaPoint)}`
    )
    must(
      Array.isArray(boardAfter.cellBuffs) && boardAfter.cellBuffs.length === 1,
      `格实例**不消耗**：移动后 /board.cellBuffs 仍应 1 行：实际 ${JSON.stringify(boardAfter.cellBuffs)}`
    )
    must(
      boardAfter.cellBuffs[0].remainingRounds === 3,
      `格实例剩余回合不应被消耗：实际 ${JSON.stringify(boardAfter.cellBuffs[0].remainingRounds)}`
    )

    await page.screenshot({ path: path.join(OUT, '116-b77-move-trigger-buff.png') })
  } finally {
    // 自清理：取消格模板 + 停用定义（战役无删除端点，实例行随战役留着——本条用独立剧本，不污染他条）
    if (mapId && mapCellId && buffId) {
      await apiProbe(page, `/api/maps/${mapId}/cells/${mapCellId}/buffs/${buffId}/remove`, 'POST').catch(() => {})
    }
    if (buffId) {
      await b71DisableBuff(buffId).catch(() => {})
    }
  }

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `本条链路不该有未捕获异常：${errs.join(' | ')}`)
})

// ---------- 判据 117（批次 77 / D97）：pathCells 负控（原子回滚）+ 路径权威（接口层）----------
await check('批次77-117：pathCells 负控（首格不相邻 / 终点不符 / 重复格 → 400/40000，中途被别的角色占 → 409/40913）全部原子回滚；合法更长绕行 → 200 且 staminaCost = 路径各格 moveCost 之和（不是最短路径代价）（§3 / §5.2 第 ② 条）', async () => {
  await ensureShopSession()
  const before = pageErrors.length
  const suffix = Date.now().toString().slice(-6)

  // ---------- ① 自建世界：4×4 图 + 战役 + 行动者 NPC 放 (0,0)（无战斗）----------
  const fresh = await b26CreateScenarioCampaignMap({
    scenarioName: `B77路径剧本_${suffix}`,
    chapterName: `B77路径章节_${suffix}`,
    campaignName: null,
    mapName: `B77路径地图_${suffix}`,
    rowCount: 4,
    colCount: 4
  })
  must(!!fresh.scenarioId && !!fresh.mapId, `本轮 4×4 世界应已建好：${JSON.stringify(fresh)}`)
  const mapId = fresh.mapId
  const created = await apiProbe(page, '/api/campaigns', 'POST', {
    campaignName: `B77路径战役_${suffix}`,
    scenarioId: fresh.scenarioId
  })
  must(
    created.status === 200 && created.body?.code === 0,
    `建战役应成功：${created.status}/${JSON.stringify(created.body)}`
  )
  const campaignId = created.body.data.campaignId
  // 体质 4 / 敏捷 2：生命上限 4、体力上限 4（本条的合法绕行要花 3 点，必须够）
  const npcNumbers = { strength: 2, constitution: 4, spirit: 2, agility: 2, charm: 0 }
  const moverName = `B77路径行动者_${suffix}`
  const moverNpcId = await b31CreateNpc(moverName, npcNumbers)
  const addMover = await apiProbe(page, `/api/campaigns/${campaignId}/characters`, 'POST', {
    characterId: moverNpcId
  })
  must(
    addMover.status === 200 && addMover.body?.code === 0,
    `把行动者 NPC 拉进战役应成功：${addMover.status}/${JSON.stringify(addMover.body)}`
  )
  const moverCcId = addMover.body.data.campaignCharacterId
  const placeMover = await apiProbe(page, `/api/characters/${moverNpcId}/position`, 'PUT', {
    mapId,
    rowNo: 0,
    colNo: 0
  })
  must(
    placeMover.status === 200 && placeMover.body?.code === 0,
    `把行动者放到 (0,0) 应成功：${placeMover.status}/${JSON.stringify(placeMover.body)}`
  )

  const actionPath = `/api/campaigns/${campaignId}/actions`

  /** 行动者状态快照：位置 / 体力 / 生命 / 行动记录条数 / 角色增减益条数（负控必须全不变）。 */
  async function b77Snapshot(label) {
    const board = await b64Board(campaignId)
    const row = (board.characters ?? []).find((c) => c.campaignCharacterId === moverCcId)
    must(!!row, `${label}：/board 应含行动者 ${moverCcId}：实际 ${JSON.stringify(board.characters)}`)
    const actions = await apiProbe(page, actionPath, 'GET')
    must(
      actions.status === 200 && actions.body?.code === 0,
      `${label}：读行动流水失败：${actions.status}/${JSON.stringify(actions.body)}`
    )
    const buffs = await apiProbe(page, `/api/campaigns/${campaignId}/buffs?targetType=CHARACTER`, 'GET')
    must(
      buffs.status === 200 && buffs.body?.code === 0,
      `${label}：读角色增减益失败：${buffs.status}/${JSON.stringify(buffs.body)}`
    )
    return {
      rowNo: row.rowNo,
      colNo: row.colNo,
      staminaPoint: row.staminaPoint,
      healthPoint: row.healthPoint,
      actionCount: (actions.body?.data ?? []).length,
      // 同 116：`CampaignBuffView` 没有 campaignCharacterId——角色实例按 targetType/targetId 收窄。
      charBuffCount: (buffs.body?.data ?? []).filter(
        (b) => b.targetType === 'CHARACTER' && b.targetId === moverCcId
      ).length
    }
  }

  /** 发一次 MOVE（接口层；不带 battleId，走无战斗的战役层分支）。 */
  async function b77Move(body) {
    return apiProbe(page, actionPath, 'POST', {
      actionType: 'MOVE',
      actorCampaignCharacterId: moverCcId,
      ...body
    })
  }

  // ---------- ② 负控三连（非相邻 / 终点不符 / 重复格 → 400/40000），每条都断言状态全不变 ----------
  const negatives = [
    {
      label: '首格与行动者当前位置不相邻',
      body: { toRowNo: 1, toColNo: 2, pathCells: [{ rowNo: 1, colNo: 2 }] }
    },
    {
      label: '最后一格与 toRowNo/toColNo 不符',
      body: { toRowNo: 1, toColNo: 2, pathCells: [{ rowNo: 0, colNo: 1 }] }
    },
    {
      label: '路径里重复同一格（禁止绕圈刷触发）',
      body: {
        toRowNo: 0,
        toColNo: 1,
        pathCells: [
          { rowNo: 0, colNo: 1 },
          { rowNo: 0, colNo: 2 },
          { rowNo: 0, colNo: 1 }
        ]
      }
    }
  ]
  for (const negative of negatives) {
    const snapBefore = await b77Snapshot(`「${negative.label}」执行前`)
    const resp = await b77Move(negative.body)
    must(
      resp.status === 400 && resp.body?.code === 40000,
      `「${negative.label}」应 400/40000：实际 ${resp.status}/${JSON.stringify(resp.body)}`
    )
    const snapAfter = await b77Snapshot(`「${negative.label}」执行后`)
    must(
      JSON.stringify(snapAfter) === JSON.stringify(snapBefore),
      `「${negative.label}」失败后位置 / 体力 / 生命 / 行动记录数 / 增减益数必须全不变：` +
        `之前 ${JSON.stringify(snapBefore)}、之后 ${JSON.stringify(snapAfter)}`
    )
  }

  // ---------- ③ 中途格被另一个角色占用 → 409/40913（先把第二张 NPC 放到 (1,1)）----------
  const blockerName = `B77路径挡路者_${suffix}`
  const blockerNpcId = await b31CreateNpc(blockerName, npcNumbers)
  const addBlocker = await apiProbe(page, `/api/campaigns/${campaignId}/characters`, 'POST', {
    characterId: blockerNpcId
  })
  must(
    addBlocker.status === 200 && addBlocker.body?.code === 0,
    `把挡路 NPC 拉进战役应成功：${addBlocker.status}/${JSON.stringify(addBlocker.body)}`
  )
  const placeBlocker = await apiProbe(page, `/api/characters/${blockerNpcId}/position`, 'PUT', {
    mapId,
    rowNo: 1,
    colNo: 1
  })
  must(
    placeBlocker.status === 200 && placeBlocker.body?.code === 0,
    `把挡路 NPC 放到 (1,1) 应成功：${placeBlocker.status}/${JSON.stringify(placeBlocker.body)}`
  )
  // 终点 (2,1) 本身空着；被占的是**途经**的 (1,1)（要验的就是「途经格被占」而不是终点被占）
  const occupiedSnapBefore = await b77Snapshot('「中途格被别的角色占用」执行前')
  const occupiedResp = await b77Move({
    toRowNo: 2,
    toColNo: 1,
    pathCells: [
      { rowNo: 0, colNo: 1 },
      { rowNo: 1, colNo: 1 },
      { rowNo: 2, colNo: 1 }
    ]
  })
  must(
    occupiedResp.status === 409 && occupiedResp.body?.code === 40913,
    `中途格被别的角色占用应 409/40913：实际 ${occupiedResp.status}/${JSON.stringify(occupiedResp.body)}`
  )
  const occupiedSnapAfter = await b77Snapshot('「中途格被别的角色占用」执行后')
  must(
    JSON.stringify(occupiedSnapAfter) === JSON.stringify(occupiedSnapBefore),
    '中途格被占失败后位置 / 体力 / 生命 / 行动记录数 / 增减益数必须全不变：' +
      `之前 ${JSON.stringify(occupiedSnapBefore)}、之后 ${JSON.stringify(occupiedSnapAfter)}`
  )

  // ---------- ④ 路径权威：合法更长绕行 (0,0) → (0,1) → (1,2) → (2,2)，消耗 3（最短是 2）----------
  const detourSnapBefore = await b77Snapshot('「合法更长绕行」执行前')
  const detourResp = await b77Move({
    toRowNo: 2,
    toColNo: 2,
    pathCells: [
      { rowNo: 0, colNo: 1 },
      { rowNo: 1, colNo: 2 },
      { rowNo: 2, colNo: 2 }
    ]
  })
  must(
    detourResp.status === 200 && detourResp.body?.code === 0,
    `合法更长绕行应成功（路径权威：允许比最短路径更长、但逐条合法的绕行）：${detourResp.status}/${JSON.stringify(
      detourResp.body
    )}`
  )
  const detourAction = detourResp.body.data
  must(detourAction.actionType === 'MOVE', `回执 actionType 应为 MOVE：实际 ${JSON.stringify(detourAction.actionType)}`)
  must(
    detourAction.toRowNo === 2 && detourAction.toColNo === 2,
    `回执终点应为 (2,2)：实际 ${JSON.stringify({ row: detourAction.toRowNo, col: detourAction.toColNo })}`
  )
  must(
    detourAction.staminaCost === 3,
    'staminaCost 应是上送路径「进入每格 moveCost」之和 = 1+1+1 = 3；' +
      `若回 2 说明后端重算了最短路径、没以 pathCells 为准：实际 ${JSON.stringify(detourAction.staminaCost)}`
  )
  must(
    detourAction.triggeredBuffs === null ||
      (Array.isArray(detourAction.triggeredBuffs) && detourAction.triggeredBuffs.length === 0),
    `本世界没有挂格增减益，MOVE 的 triggeredBuffs 应是空数组：实际 ${JSON.stringify(detourAction.triggeredBuffs)}`
  )
  const detourSnapAfter = await b77Snapshot('「合法更长绕行」执行后')
  must(
    detourSnapAfter.rowNo === 2 && detourSnapAfter.colNo === 2,
    `绕行后行动者应在 (2,2)：实际 ${JSON.stringify({ row: detourSnapAfter.rowNo, col: detourSnapAfter.colNo })}`
  )
  must(
    detourSnapAfter.staminaPoint === detourSnapBefore.staminaPoint - 3,
    '绕行应扣 3 点体力（路径和，不是最短路径的 2）：' +
      `之前 ${JSON.stringify(detourSnapBefore.staminaPoint)}、之后 ${JSON.stringify(detourSnapAfter.staminaPoint)}`
  )
  must(
    detourSnapAfter.actionCount === detourSnapBefore.actionCount + 1,
    `成功移动应只新增 1 条行动记录：之前 ${detourSnapBefore.actionCount}、之后 ${detourSnapAfter.actionCount}`
  )
  must(
    detourSnapAfter.charBuffCount === detourSnapBefore.charBuffCount,
    `本世界没有格增减益，成功移动不应新增角色增减益：之前 ${detourSnapBefore.charBuffCount}、之后 ${detourSnapAfter.charBuffCount}`
  )

  // 行动流水里落的就是这条绕行（总消耗 3、battleId=null；三条负控都没有留下记录）
  const actionsAfter = await apiProbe(page, actionPath, 'GET')
  const moveRows = (actionsAfter.body?.data ?? []).filter((a) => a.actionType === 'MOVE')
  must(
    moveRows.length === 1,
    `本世界应恰有 1 条 MOVE 记录（负控全部原子回滚、不留记录）：实际 ${JSON.stringify(moveRows)}`
  )
  must(
    moveRows[0].toRowNo === 2 && moveRows[0].toColNo === 2 && moveRows[0].staminaCost === 3 &&
      moveRows[0].battleId === null,
    `MOVE 记录应是到 (2,2)、消耗 3、battleId=null：实际 ${JSON.stringify(moveRows[0])}`
  )

  await page.screenshot({ path: path.join(OUT, '117-b77-path-validation.png') })

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `本条链路不该有未捕获异常：${errs.join(' | ')}`)
})

// =====================================================================================
// 判据 118（契约 §75.2 / §75.3）：技能 / 物品「复活效果」开关的界面保存与回读
//
// 三层断言：① 新建表单缺省关 → 勾选后保存；② 列表标签（`skill-revive-tag` / `item-revive-tag`）；
// ③ `GET /api/skills|items` 的视图真值 `reviveEffect === 1` + 重开编辑回显为开。
// 表单控件与「必然先手」同形（`el-switch` + 0/1），所以这条同时守住「PUT 是整体替换、漏字段会关掉开关」。
// =====================================================================================

const B75_SKILL_NAME = `B75复活技能-${RUN}`
const B75_ITEM_NAME = `B75复活物品-${RUN}`

/** 轮询一个 `el-switch` 的选中态（回显要等异步数据回填；`is-checked` 是 Element Plus 的稳定类名）。 */
async function b75WaitSwitch(target, locator, expected, label, timeout = 15000) {
  const deadline = Date.now() + timeout
  let last = null
  while (Date.now() < deadline) {
    last = await locator.evaluate((el) => el.classList.contains('is-checked')).catch(() => null)
    if (last === expected) {
      return
    }
    await target.waitForTimeout(100)
  }
  throw new Error(`${label}：开关选中态应为 ${expected}，等 ${timeout}ms 后实测 ${JSON.stringify(last)}`)
}

/** 复活效果（契约 §75.3）归一：后端视图把 `NULL` 归一成 0；`true` / `1` 都算「有」。 */
function b75ReviveOn(value) {
  return value === true || value === 1
}

await check('118（契约 §75.2 / §75.3）：技能 / 物品「复活效果」开关保存与回读——缺省关 / 勾选落库 / 列表标签 / 编辑回显', async () => {
  await ensureShopSession()
  const before = pageErrors.length

  // ---------- ① 技能定义：新建时缺省关 → 勾选 → 保存 → 列表标签 / 接口真值 / 重开回显 ----------
  await openSkillPage(page)
  await page.locator('[data-testid="skill-create-button"]').click()
  const skillDialog = page.locator('.el-dialog').filter({ hasText: '新建技能' }).first()
  await skillDialog.waitFor({ state: 'visible', timeout: 15000 })
  await skillDialog.locator('[data-testid="skill-form-name"]').fill(B75_SKILL_NAME)
  await pickSelectByText(page, skillDialog.locator('[data-testid="skill-form-type"]'), '主动')
  const skillSwitch = skillDialog.locator('[data-testid="skill-form-revive-effect"]')
  await skillSwitch.waitFor({ state: 'visible', timeout: 15000 })
  await b75WaitSwitch(page, skillSwitch, false, '新建技能时「复活效果」缺省必须是关（契约 §75.3：缺省 0）')
  await skillSwitch.click()
  await b75WaitSwitch(page, skillSwitch, true, '点了「复活效果」之后开关应变成开')
  await skillDialog.locator('[data-testid="skill-submit"]').click()
  await skillDialog.waitFor({ state: 'hidden', timeout: 15000 })
  await waitForRowText(page, B75_SKILL_NAME)
  await b29Row(page, 'skill-table', B75_SKILL_NAME)
    .locator('[data-testid="skill-revive-tag"]')
    .waitFor({ state: 'visible', timeout: 15000 })

  const skillList = (await apiProbe(page, '/api/skills', 'GET')).body?.data ?? []
  const skillView = skillList.find((s) => s.skillName === B75_SKILL_NAME)
  must(
    !!skillView?.skillId,
    `GET /api/skills 应含新建技能「${B75_SKILL_NAME}」：实际 ${JSON.stringify(skillList.map((s) => s.skillName))}`
  )
  must(
    b75ReviveOn(skillView.reviveEffect),
    `技能落库 reviveEffect 应为 1（契约 §75.3 视图字段）：实际 ${JSON.stringify(skillView.reviveEffect)}`
  )

  await b29Row(page, 'skill-table', B75_SKILL_NAME).locator('[data-testid="skill-edit"]').click()
  const skillEditDialog = page.locator('.el-dialog').filter({ hasText: '编辑技能' }).first()
  await skillEditDialog.waitFor({ state: 'visible', timeout: 15000 })
  await b75WaitSwitch(
    page,
    skillEditDialog.locator('[data-testid="skill-form-revive-effect"]'),
    true,
    '编辑技能时「复活效果」必须回显为开'
  )
  await skillEditDialog.getByRole('button', { name: '取消' }).click()
  await skillEditDialog.waitFor({ state: 'hidden', timeout: 15000 })

  // ---------- ② 物品定义：同上（列表里还多一个「复活」标签） ----------
  await page.goto(`${BASE}/items`, { waitUntil: 'domcontentloaded' })
  await page.locator('[data-testid="item-create-button"]').waitFor({ state: 'visible', timeout: 15000 })
  await page.locator('[data-testid="item-create-button"]').click()
  const itemDialog = page.locator('.el-dialog').filter({ hasText: '新建物品' }).first()
  await itemDialog.waitFor({ state: 'visible', timeout: 15000 })
  await itemDialog.locator('[data-testid="item-name-input"]').fill(B75_ITEM_NAME)
  await pickSelectByText(page, itemDialog.locator('[data-testid="item-type-select"]'), '其他')
  const itemSwitch = itemDialog.locator('[data-testid="item-form-revive-effect"]')
  await itemSwitch.waitFor({ state: 'visible', timeout: 15000 })
  await b75WaitSwitch(page, itemSwitch, false, '新建物品时「复活效果」缺省必须是关（契约 §75.3：缺省 0）')
  await itemSwitch.click()
  await b75WaitSwitch(page, itemSwitch, true, '点了「复活效果」之后开关应变成开')
  await itemDialog.locator('[data-testid="item-submit"]').click()
  await itemDialog.waitFor({ state: 'hidden', timeout: 15000 })
  await waitForRowText(page, B75_ITEM_NAME)
  const itemRow = page.locator('.el-table__row').filter({ hasText: B75_ITEM_NAME }).first()
  await itemRow.locator('[data-testid="item-revive-tag"]').waitFor({ state: 'visible', timeout: 15000 })

  const itemList = (await apiProbe(page, '/api/items', 'GET')).body?.data ?? []
  const itemView = itemList.find((it) => it.itemName === B75_ITEM_NAME)
  must(
    !!itemView?.itemId,
    `GET /api/items 应含新建物品「${B75_ITEM_NAME}」：实际 ${JSON.stringify(itemList.map((it) => it.itemName))}`
  )
  must(
    b75ReviveOn(itemView.reviveEffect),
    `物品落库 reviveEffect 应为 1（契约 §75.3 视图字段）：实际 ${JSON.stringify(itemView.reviveEffect)}`
  )

  await itemRow.locator('[data-testid="item-edit"]').click()
  const itemEditDialog = page.locator('.el-dialog').filter({ hasText: '编辑物品' }).first()
  await itemEditDialog.waitFor({ state: 'visible', timeout: 15000 })
  await b75WaitSwitch(
    page,
    itemEditDialog.locator('[data-testid="item-form-revive-effect"]'),
    true,
    '编辑物品时「复活效果」必须回显为开'
  )
  await itemEditDialog.getByRole('button', { name: '取消' }).click()
  await itemEditDialog.waitFor({ state: 'hidden', timeout: 15000 })

  await page.screenshot({ path: path.join(OUT, '118-b75-revive-effect.png') })

  const errs = pageErrors.slice(before)
  must(errs.length === 0, `本条链路不该有未捕获异常：${errs.join(' | ')}`)
})

// =====================================================================================
// 判据 119（契约 §75.3 / §75.4，业务规则 §32 R3 / R4）：生命值归 0 → 鬼魂立绘 + 只可结束回合
//
// 自包含夹具（不复用演示战役，免得被历史数据 / AI 待审污染）：
//   剧本 → 章节 → 战役 → 3×4 图 → 两张店家 NPC（先鬼魂、后治疗者；`/board.characters` 按创建时间排，
//   无战斗时面板回落到「第一张我可操作且在图的卡」= 鬼魂）→ 生命值 -999 的即时结算增减益打到 0。
//
// 断言层次：
//   API  —— `/board.characters[]` 的 `ghost` / `portraitUrl` / `portraitIsDefault` / `healthPoint`；
//          鬼魂态发 `SAY` → `409 / 40916`（后端闸门，前端禁用之外的第二层证据）；
//   DOM  —— 3D 画布 `data-portrait-count > 0`（立绘平面真的建了）、面板行动者是鬼魂、五按钮 disabled、
//          「结束回合」可点 + 提示条文案 + 花名册「鬼魂」标签；
//   回归 —— 点「结束回合」200 → 治疗 NPC 用 `reviveEffect = 1` 的物品给鬼魂加血 → `ghost = false`。
// =====================================================================================

const b75 = { ghostId: '', healerId: '', ccGhost: '', ccHealer: '', campaignId: '', mapId: '' }

/** 建一件启用物品定义（夹具用；成功即断言回包的 `reviveEffect` 与请求一致）。 */
async function b75CreateItem(body) {
  const resp = await apiProbe(page, '/api/items', 'POST', {
    armorPart: null,
    capacity: null,
    itemDesc: null,
    effectDesc: null,
    weaponDamage: 0,
    handHoldMode: null,
    stackable: 0,
    isCurrency: 0,
    firstStrike: 0,
    reviveEffect: 0,
    attackRange: null,
    useRange: null,
    iconUrl: '',
    effects: [],
    ...body
  })
  must(
    resp.status === 200 && resp.body?.code === 0 && resp.body?.data?.itemId,
    `建物品「${body.itemName}」应成功：${resp.status}/${JSON.stringify(resp.body)}`
  )
  must(
    resp.body.data.reviveEffect === (body.reviveEffect ?? 0),
    `建物品「${body.itemName}」回包 reviveEffect 应与请求一致：实际 ${JSON.stringify(resp.body.data.reviveEffect)}`
  )
  return resp.body.data.itemId
}

/** 把一件物品加进角色卡持有行（`quantity = 1`），返回这次的 `characterItemId`。 */
async function b75AddItemToCharacter(characterId, itemId, label) {
  await b31Ok(
    page,
    `/api/characters/${characterId}/items`,
    'POST',
    { itemId, quantity: 1 },
    `${label} 加物品`
  )
  const items = await b31Ok(
    page,
    `/api/characters/${characterId}/items`,
    'GET',
    undefined,
    `${label} 读物品列表`
  )
  const row = (items.items ?? []).find((r) => r.itemId === itemId && r.status === 'HELD')
  must(
    !!row?.characterItemId,
    `${label} 的持有行里应能读到刚加的物品 ${itemId}：实际 ${JSON.stringify(items.items)}`
  )
  return row.characterItemId
}

await check(
  '119（契约 §75.3 / §75.4，业务规则 §32 R3 / R4）：生命值归 0 → /board ghost + 鬼魂立绘 + 3D 立绘平面；鬼魂态五按钮禁用 / 只能结束回合；复活效果物品加血后 ghost=false',
  async () => {
    await ensureShopSession()
    const before = pageErrors.length
    const suffix = Date.now().toString().slice(-6)
    const buffName = `B75归零_${suffix}`
    const ghostName = `B75鬼魂NPC_${suffix}`
    const healerName = `B75治疗NPC_${suffix}`
    let buffId = ''
    try {
      // ---------- ① 夹具：剧本 / 章节 / 发布 / 上架 / 战役 / 3×4 图（全走真实端点） ----------
      const fresh = await b26CreateScenarioCampaignMap({
        scenarioName: `B75剧本_${suffix}`,
        chapterName: `B75章节_${suffix}`,
        campaignName: `B75战役_${suffix}`,
        mapName: `B75地图_${suffix}`,
        rowCount: 3,
        colCount: 4
      })
      must(!!fresh.campaignId && !!fresh.mapId, `本轮战役 / 地图应已建好：${JSON.stringify(fresh)}`)
      const campaignId = fresh.campaignId
      const mapId = fresh.mapId
      b75.campaignId = campaignId
      b75.mapId = mapId

      // ---------- ② 两张店家 NPC（体质 2 → 生命上限 2，§25.3）+ 相邻放位（0,0）/（0,1） ----------
      // 先建先放的鬼魂排 `/board.characters` 第一位——无战斗且未排行动顺序时，面板行动者回落到它。
      b75.ghostId = await b31CreateNpc(ghostName, {
        strength: 2,
        constitution: 2,
        spirit: 2,
        agility: 2,
        charm: 2
      })
      b75.healerId = await b31CreateNpc(healerName, {
        strength: 2,
        constitution: 2,
        spirit: 2,
        agility: 2,
        charm: 2
      })
      b75.ccGhost = await b31PlaceCard(page, campaignId, b75.ghostId, '鬼魂 NPC')
      b75.ccHealer = await b31PlaceCard(page, campaignId, b75.healerId, '治疗 NPC')
      await b31Ok(
        page,
        `/api/characters/${b75.ghostId}/position`,
        'PUT',
        { mapId, rowNo: 0, colNo: 0 },
        '鬼魂 NPC 放到 (0,0)'
      )
      await b31Ok(
        page,
        `/api/characters/${b75.healerId}/position`,
        'PUT',
        { mapId, rowNo: 0, colNo: 1 },
        '治疗 NPC 放到 (0,1)'
      )

      // ---------- ③ 生命值 -999 的即时结算增减益：施加后生效生命从 2 封顶到 0（契约 §70.7 同口径） ----------
      buffId = await b71CreateEnabledBuff(
        buffName,
        [{ effectTarget: 'HEALTH_POINT', attrCode: null, effectValue: -999 }],
        2
      )
      const applied = await apiProbe(page, `/api/campaigns/${campaignId}/buffs`, 'POST', {
        campaignCharacterId: b75.ccGhost,
        buffId
      })
      must(
        applied.status === 200 && applied.body?.code === 0,
        `施加生命值 -999 的增减益应成功：${applied.status}/${JSON.stringify(applied.body)}`
      )

      // ---------- ④ API 真值：ghost / 鬼魂立绘 / portraitIsDefault / healthPoint ----------
      const boardAfter = await b64Board(campaignId)
      const ghostRow = (boardAfter.characters ?? []).find((c) => c.campaignCharacterId === b75.ccGhost)
      must(
        !!ghostRow,
        `/board 应含鬼魂 NPC（${b75.ccGhost}）：实际 ${JSON.stringify(
          (boardAfter.characters ?? []).map((c) => c.campaignCharacterId)
        )}`
      )
      must(
        ghostRow.healthPoint === 0,
        `被 -999 打到 0 血后 healthPoint 应封顶为 0（不出现负值）：实际 ${JSON.stringify(ghostRow.healthPoint)}`
      )
      must(
        ghostRow.ghost === true,
        `生命值 0 的角色 /board.ghost 应为 true（契约 §75.3）：实际 ${JSON.stringify(ghostRow.ghost)}`
      )
      must(
        String(ghostRow.portraitUrl ?? '').endsWith('/portrait-ghost.png'),
        `ghost = true 时 portraitUrl 应换成鬼魂立绘：实际 ${JSON.stringify(ghostRow.portraitUrl)}`
      )
      must(
        ghostRow.portraitIsDefault === false,
        `鬼魂立绘不是「默认立绘」（契约 §75.3：portraitIsDefault = false）：实际 ${JSON.stringify(
          ghostRow.portraitIsDefault
        )}`
      )
      const healerRowAfter = (boardAfter.characters ?? []).find((c) => c.campaignCharacterId === b75.ccHealer)
      must(
        healerRowAfter && healerRowAfter.ghost === false,
        `治疗 NPC 生命值 > 0，ghost 应为 false（鬼魂态只看自己那张卡）：实际 ${JSON.stringify(
          healerRowAfter?.ghost
        )}`
      )

      // 契约 §75.4 第 2 条负控：鬼魂态发 END_TURN 之外的动作一律 409 / 40916
      const sayByGhost = await apiProbe(page, `/api/campaigns/${campaignId}/actions`, 'POST', {
        actionType: 'SAY',
        actorCampaignCharacterId: b75.ccGhost,
        sayText: '鬼魂还能说话吗'
      })
      must(
        sayByGhost.status === 409 && sayByGhost.body?.code === 40916,
        `鬼魂态发 SAY 应被拒 409/40916：实际 ${sayByGhost.status}/${JSON.stringify(sayByGhost.body)}`
      )

      // ---------- ⑤ 真浏览器：3D 桌面换鬼魂立绘 + 鬼魂态只可结束回合 ----------
      await page.goto(`${BASE}/campaigns/${campaignId}`, { waitUntil: 'domcontentloaded' })
      await page.locator('[data-testid="campaign-workbench"]').waitFor({ state: 'visible', timeout: 25000 })

      // 3D 画布可能因无 WebGL2 回退 2D：先两种都等，再按本条要求断言 3D（与 3D 立绘判据同一纪律）
      const canvas3d = page.locator('[data-testid="campaign-board-3d"]')
      const canvas2d = page.locator('[data-testid="campaign-board-canvas"]')
      await canvas3d.or(canvas2d).first().waitFor({ state: 'visible', timeout: 25000 })
      must(
        await canvas3d.isVisible().catch(() => false),
        '本机应走 3D 渲染器：campaign-board-3d 不可见说明 WebGL2 没起来，鬼魂立绘判据无法成立'
      )
      // `data-portrait-count` 是画布暴露的可判读据：鬼魂立绘也是立绘，> 0 才说明真的建了贴图平面
      await page.waitForFunction(
        () =>
          Number(
            document.querySelector('[data-testid="campaign-board-3d"]')?.getAttribute('data-portrait-count') ?? 0
          ) > 0,
        null,
        { timeout: 25000 }
      )
      const portraitCount = Number((await canvas3d.getAttribute('data-portrait-count')) ?? 0)
      must(portraitCount > 0, `3D 画布上的立绘平面数应 > 0（鬼魂立绘也是立绘）：实际 ${portraitCount}`)

      // 面板行动者 = 鬼魂：无战斗、未排行动顺序时回落到第一张我可操作且在图的卡（本条先建的就是鬼魂）
      const panelActorText = ((await page.locator('[data-testid="board-panel-actor"]').innerText()) ?? '').trim()
      must(
        panelActorText === ghostName,
        `无战斗时面板行动者应回落到鬼魂 NPC（「${ghostName}」）：实际「${panelActorText}」`
      )

      // 提示条常驻 + 文案（`data-testid="board-ghost-only-end-turn"`）
      const ghostHint = page.locator('[data-testid="board-ghost-only-end-turn"]')
      await ghostHint.waitFor({ state: 'visible', timeout: 20000 })
      must(
        ((await ghostHint.innerText()) ?? '').includes('本回合只能结束回合'),
        `鬼魂态提示条应写清「本回合只能结束回合」：实际「${await ghostHint.innerText()}」`
      )

      // 五个动作按钮全部禁用，只有「结束回合」可用
      for (const testid of [
        'board-move-button',
        'board-item-button',
        'board-skill-button',
        'board-attack-button',
        'board-say-button'
      ]) {
        must(
          await page.locator(`[data-testid="${testid}"]`).isDisabled(),
          `鬼魂态「${testid}」应禁用（契约 §75.4 第 2 条）`
        )
      }
      const endTurnButton = page.locator('[data-testid="board-end-turn"]')
      must(await endTurnButton.isEnabled(), '鬼魂态「结束回合」必须可点（END_TURN 放行）')

      // 花名册 / 状态面板的「鬼魂」标签：花名册那一个随每行渲染，状态面板在「状态」页签里，
      // 两处共用同一 testid（契约不区分位置）。这里按花名册精确定位，避免和页签里的那个抢 first()。
      const rosterGhostBadge = page.locator(
        '[data-testid="board-roster"] [data-testid="board-ghost-badge"]'
      )
      await rosterGhostBadge.first().waitFor({ state: 'attached', timeout: 20000 })
      must(
        (await rosterGhostBadge.count()) === 1,
        `花名册里应恰有 1 个「鬼魂」标签（本条只有鬼魂 NPC 处于鬼魂态）：实际 ${await rosterGhostBadge.count()}`
      )
      must(
        ((await rosterGhostBadge.first().innerText()) ?? '').trim() === '鬼魂',
        `花名册「鬼魂」标签文案应为「鬼魂」：实际「${await rosterGhostBadge.first().innerText()}」`
      )

      // 点「结束回合」→ 200 / code 0（END_TURN 是鬼魂态唯一放行的动作）
      const endTurnWait = page.waitForResponse(
        (r) =>
          r.request().method() === 'POST' &&
          new URL(r.url()).pathname === `/api/campaigns/${campaignId}/actions`
      )
      await endTurnButton.click()
      const endTurnResp = await endTurnWait
      const endTurnBody = await endTurnResp.json()
      must(
        endTurnResp.status() === 200 && endTurnBody?.code === 0 && endTurnBody?.data?.actionType === 'END_TURN',
        `鬼魂态点「结束回合」应 200 / code 0 / actionType = END_TURN：实际 ${endTurnResp.status()}/${JSON.stringify(
          endTurnBody
        )}`
      )
      await page.waitForTimeout(500)

      // ---------- ⑥ 复活回归（API 级）：reviveEffect = 1 的物品给鬼魂加血 → ghost = false ----------
      // 治疗 NPC 先得有背包（散放消耗品要占容量），再由它给鬼魂使用复活物品（鬼魂自己不能动作）。
      const backpackId = await b75CreateItem({
        itemName: `B75背包_${suffix}`,
        itemType: 'BACKPACK',
        volume: 0,
        capacity: 10
      })
      const reviveItemId = await b75CreateItem({
        itemName: `B75复活药_${suffix}`,
        itemType: 'CONSUMABLE',
        volume: 1,
        capacity: null,
        healAmount: 5,
        reviveEffect: 1,
        useRange: 2
      })
      const backpackRowId = await b75AddItemToCharacter(b75.healerId, backpackId, '治疗 NPC')
      await b31Ok(
        page,
        `/api/characters/${b75.healerId}/items/${backpackRowId}/equip`,
        'POST',
        { equipSlot: 'BACKPACK' },
        '治疗 NPC 装备背包'
      )
      const reviveRowId = await b75AddItemToCharacter(b75.healerId, reviveItemId, '治疗 NPC')
      const revived = await apiProbe(page, `/api/campaigns/${campaignId}/actions`, 'POST', {
        actionType: 'ITEM_USE',
        actorCampaignCharacterId: b75.ccHealer,
        characterItemId: reviveRowId,
        targetCampaignCharacterId: b75.ccGhost
      })
      must(
        revived.status === 200 && revived.body?.code === 0,
        `治疗 NPC 用带复活效果的物品给鬼魂加血应成功：${revived.status}/${JSON.stringify(revived.body)}`
      )
      must(
        revived.body?.data?.healthBefore === 0 && revived.body?.data?.healthAfter > 0,
        `复活回执应是生命 0 → 正数：实际 ${JSON.stringify({
          healthBefore: revived.body?.data?.healthBefore,
          healthAfter: revived.body?.data?.healthAfter
        })}`
      )
      const boardRevived = await b64Board(campaignId)
      const revivedRow = (boardRevived.characters ?? []).find((c) => c.campaignCharacterId === b75.ccGhost)
      must(
        typeof revivedRow?.healthPoint === 'number' && revivedRow.healthPoint > 0,
        `复活后生命值应 > 0：实际 ${JSON.stringify(revivedRow?.healthPoint)}`
      )
      must(
        revivedRow?.ghost === false,
        `复活后 ghost 应为 false（业务规则 §32 R5：生命值 > 0 立即恢复）：实际 ${JSON.stringify(revivedRow?.ghost)}`
      )
      must(
        !String(revivedRow?.portraitUrl ?? '').endsWith('/portrait-ghost.png'),
        `复活后 portraitUrl 应回原立绘：实际 ${JSON.stringify(revivedRow?.portraitUrl)}`
      )

      await page.screenshot({ path: path.join(OUT, '119-b75-ghost.png') })
    } finally {
      // 自清理：停用本条的增减益定义（定义层没有删除端点；战役 / 剧本 / 图 / 卡与其它判据同口径，无删除端点）
      if (buffId) {
        await b71DisableBuff(buffId).catch(() => {})
      }
    }

    const errs = pageErrors.slice(before)
    must(errs.length === 0, `本条链路不该有未捕获异常：${errs.join(' | ')}`)
  }
)

await aiStub.close()

await browser.close()

console.log('\n—— 真浏览器冒烟汇总 ——')
for (const r of results) {
  console.log(`${r.ok ? 'PASS' : 'FAIL'}  ${r.name}${r.ok ? '' : `  :: ${r.detail}`}`)
}
if (consoleErrors.length > 0) {
  console.log(`\n（提示）控制台 error 共 ${consoleErrors.length} 条，未计入判据：`)
  for (const c of consoleErrors.slice(0, 10)) console.log(`  - ${c}`)
}
if (auth401.length > 0) {
  console.log(`\n（诊断）本轮出现 ${auth401.length} 次 401（只有业务码 40100 会清令牌、导致主 context 掉登录）：`)
  for (const a of auth401.slice(0, 10)) console.log(`  - ${a}`)
}
console.log(`\n共 ${results.length} 条，失败 ${failures} 条；截图在 ${OUT}`)
process.exit(failures === 0 ? 0 : 1)
