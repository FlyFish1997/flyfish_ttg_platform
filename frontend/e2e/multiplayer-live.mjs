#!/usr/bin/env node
/**
 * 多机多玩家真浏览器验收（2026-12-23 用户需求）：
 *   ① 多个玩家用不同浏览器上下文（等价不同机器 / 不同登录态）打开同一战役桌面时，
 *      一名角色行动后，其他参与者的桌面会收到实时事件并播放同一段动画（本脚本验 MOVE 的逐格动画标尺）。
 *   ② 对话框（头顶气泡）只给能收到对话的角色看：邻近的对话对象可见、说话者可见、没听见的店家不可见；
 *      对话记录查询 / 界面只返回自己名下角色说出或收到的对话。
 *
 * 前置：冒烟环境在跑（start.ps1 -Smoke -Reset -WithFrontend，后端 9091 / 前端 5174）。
 * 用法：node frontend/e2e/multiplayer-live.mjs
 * 环境变量：E2E_BASE（默认 http://127.0.0.1:5174）、E2E_BROWSER（可选浏览器路径）、E2E_OUT（截图目录）。
 */
import { chromium } from 'playwright-core'
import { existsSync, mkdirSync } from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const here = path.dirname(fileURLToPath(import.meta.url))
const BASE = (process.env.E2E_BASE ?? 'http://127.0.0.1:5174').replace(/\/+$/, '')
const OUT = process.env.E2E_OUT ?? path.resolve(here, '../../.probe/e2e-multiplayer')
const PASSWORD = 'Demo12345'

const browserCandidates = [
  process.env.E2E_BROWSER,
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Google/Chrome/Application/chrome.exe'
].filter(Boolean)
const executablePath = browserCandidates.find((candidate) => existsSync(candidate))
if (!executablePath) {
  console.error('找不到浏览器可执行文件：可用 E2E_BROWSER 指定')
  process.exit(1)
}
mkdirSync(OUT, { recursive: true })

let passed = 0
let failed = 0
function must(condition, message) {
  if (!condition) {
    throw new Error(message)
  }
}
async function step(name, fn) {
  try {
    await fn()
    passed += 1
    console.log('PASS  ' + name)
  } catch (e) {
    failed += 1
    console.error('FAIL  ' + name + ' :: ' + (e instanceof Error ? e.message : String(e)))
  }
}

async function api(token, method, requestPath, body) {
  const headers = { Accept: 'application/json' }
  if (body !== undefined && body !== null) {
    headers['Content-Type'] = 'application/json'
  }
  if (token) {
    headers.Authorization = `Bearer ${token}`
  }
  const resp = await fetch(BASE + requestPath, {
    method,
    headers,
    body: body === undefined || body === null ? undefined : JSON.stringify(body)
  })
  const payload = await resp.json().catch(() => null)
  if (!resp.ok || !payload || payload.code !== 0) {
    throw new Error(`${method} ${requestPath} -> HTTP ${resp.status} ${JSON.stringify(payload)}`)
  }
  return payload.data
}
const login = async (loginName) => (await api(null, 'POST', '/api/auth/login', { loginName, password: PASSWORD })).token

function newContext(browser, token) {
  return browser.newContext({ viewport: { width: 1440, height: 900 } }).then(async (context) => {
    await context.addInitScript((value) => {
      try {
        window.localStorage.setItem('flyfish.token', value)
      } catch {
        // 首次 document 尚未就绪时由下一跳写入
      }
    }, token)
    return context
  })
}

function collectErrors(page, label, bucket) {
  page.on('pageerror', (error) => bucket.push(`${label}: ${error.message}`))
}

async function openDesktop(page, url) {
  await page.goto(BASE + url, { waitUntil: 'domcontentloaded' })
  await page.locator('[data-testid="campaign-workbench"]').waitFor({ state: 'visible', timeout: 30000 })
  await page.locator('[data-testid="campaign-board-canvas"]').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(900)
}

async function board(campaignId, token) {
  return api(token, 'GET', `/api/campaigns/${campaignId}/board`)
}
function rowOf(boardView, campaignCharacterId) {
  return (boardView.characters ?? []).find((row) => row.campaignCharacterId === campaignCharacterId)
}
async function bubbleOf(campaignId, token, campaignCharacterId) {
  return rowOf(await board(campaignId, token), campaignCharacterId)?.speechBubbleText ?? null
}

async function installSampler(page) {
  await page.evaluate(() => {
    window.__rtSampler = { animating: false, poseCount: 0, poses: [] }
    const tick = () => {
      const el = document.querySelector('[data-testid="campaign-board-canvas"]')
      if (el) {
        if (el.getAttribute('data-animating') === '1') {
          window.__rtSampler.animating = true
        }
        const pose = el.getAttribute('data-move-pose')
        if (pose) {
          window.__rtSampler.poseCount += 1
          if (window.__rtSampler.poses.length < 5) {
            window.__rtSampler.poses.push(pose)
          }
        }
      }
      requestAnimationFrame(tick)
    }
    requestAnimationFrame(tick)
  })
}

const browser = await chromium.launch({ executablePath, headless: true })
const pageErrors = []
let campaignId = null
let mapId = null
let speaker = null
let speakerCampaignCharacterId = null
let listenerCampaignCharacterId = null
const tokens = {}
try {
  // ---------- 1. 造一局独立战役（店家 + 两个真实玩家账号） ----------
  tokens.shop = await login('demo_shop')
  tokens.p1 = await login('demo_player')
  tokens.p2 = await login('demo_player2')
  const shopUser = await api(tokens.shop, 'GET', '/api/users/me')
  const p1User = await api(tokens.p1, 'GET', '/api/users/me')
  const p2User = await api(tokens.p2, 'GET', '/api/users/me')
  const suffix = Date.now().toString().slice(-6)
  const created = await api(tokens.shop, 'POST', '/api/scenarios', {
    scenarioName: `多端实时剧本_${suffix}`, scenarioSummary: '多机多玩家真浏览器验收'
  })
  const scenarioId = created.scenarioId
  const chapter = await api(tokens.shop, 'POST', `/api/scenarios/${scenarioId}/chapters`, {
    chapterNo: 1, chapterName: `多端实时章节_${suffix}`, chapterContent: '验收'
  })
  await api(tokens.shop, 'POST', `/api/chapters/${chapter.chapterId}/publish`)
  await api(tokens.shop, 'POST', `/api/scenarios/${scenarioId}/publish`)
  const shelves = await api(tokens.shop, 'GET', '/api/bookshelves/mine')
  let bookshelfId = shelves?.[0]?.bookshelfId
  if (!bookshelfId) {
    bookshelfId = (await api(tokens.shop, 'POST', '/api/bookshelves', { bookshelfName: `多端实时书架_${suffix}` })).bookshelfId
  }
  await api(tokens.shop, 'POST', `/api/bookshelves/${bookshelfId}/scenarios`, { scenarioId })
  mapId = (await api(tokens.shop, 'POST', '/api/maps', {
    chapterId: chapter.chapterId, mapName: `多端实时地图_${suffix}`, rowCount: 6, colCount: 6, mapType: 'OUTDOOR'
  })).mapId
  campaignId = (await api(tokens.shop, 'POST', '/api/campaigns', {
    campaignName: `多端实时战役_${suffix}`, scenarioId
  })).campaignId
  for (const user of [p1User, p2User]) {
    await api(tokens.shop, 'POST', `/api/campaigns/${campaignId}/members`, { userId: user.userId })
  }
  const races = await api(tokens.shop, 'GET', '/api/races')
  const raceId = races[races.length - 1].raceId
  const newPlayerCard = async (token, name) => {
    const characterId = (await api(token, 'POST', '/api/characters', {
      characterName: name, gender: 'M', raceId,
      strength: 3, constitution: 2, spirit: 2, agility: 2, charm: 1
    })).characterId
    await api(token, 'POST', `/api/characters/${characterId}/enable`)
    return characterId
  }
  const p1Char = await newPlayerCard(tokens.p1, `多端玩家甲_${suffix}`)
  const p2Char = await newPlayerCard(tokens.p2, `多端玩家乙_${suffix}`)
  const p1Cc = (await api(tokens.shop, 'POST', `/api/campaigns/${campaignId}/characters`, { characterId: p1Char })).campaignCharacterId
  const p2Cc = (await api(tokens.shop, 'POST', `/api/campaigns/${campaignId}/characters`, { characterId: p2Char })).campaignCharacterId
  await api(tokens.shop, 'POST', `/api/campaigns/${campaignId}/actions/place-character`, {
    campaignCharacterId: p1Cc, chapterNo: 1, rowNo: 2, colNo: 2
  })
  await api(tokens.shop, 'POST', `/api/campaigns/${campaignId}/actions/place-character`, {
    campaignCharacterId: p2Cc, chapterNo: 1, rowNo: 2, colNo: 3
  })
  speaker = p1Cc
  speakerCampaignCharacterId = p1Cc
  listenerCampaignCharacterId = p2Cc
  console.log(`fixture: campaign=${campaignId} map=${mapId} speaker=${p1Cc} listener=${p2Cc}`)

  // ---------- 2. 三个独立登录态（三个“机器”）打开同一战役桌面 ----------
  const shopContext = await newContext(browser, tokens.shop)
  const p1Context = await newContext(browser, tokens.p1)
  const p2Context = await newContext(browser, tokens.p2)
  const shopPage = await shopContext.newPage()
  const p1Page = await p1Context.newPage()
  const p2Page = await p2Context.newPage()
  collectErrors(shopPage, 'shop', pageErrors)
  collectErrors(p1Page, 'p1', pageErrors)
  collectErrors(p2Page, 'p2', pageErrors)

  await step('三个独立登录态都能进入同一战役桌面（2D 渲染器）', async () => {
    await shopPage.goto(BASE + '/login', { waitUntil: 'domcontentloaded' })
    await openDesktop(shopPage, `/campaigns/${campaignId}/desktop?renderer=2d`)
    await p1Page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' })
    await openDesktop(p1Page, `/my-campaigns/${campaignId}/desktop?renderer=2d`)
    await p2Page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' })
    await openDesktop(p2Page, `/my-campaigns/${campaignId}/desktop?renderer=2d`)
    await p1Page.screenshot({ path: path.join(OUT, '01-p1-desktop.png') })
    await p2Page.screenshot({ path: path.join(OUT, '02-p2-desktop.png') })
    const count = await p2Page.locator('[data-testid="campaign-board-canvas"]').getAttribute('data-token-count')
    must(Number(count) === 2, '玩家乙桌面应画出两名角色，实际 data-token-count=' + count)
  })

  const secret = `私密对白_${Date.now().toString().slice(-5)}`

  await step('玩家甲 SAY：玩家乙的气泡与对话记录出现，店家端不见气泡、对话记录为空', async () => {
    await api(tokens.p1, 'POST', `/api/campaigns/${campaignId}/actions?clientId=e2e-p1`, {
      actionType: 'SAY',
      actorCampaignCharacterId: speakerCampaignCharacterId,
      targetCampaignCharacterId: listenerCampaignCharacterId,
      sayText: secret
    })
    must((await bubbleOf(campaignId, tokens.p2, speaker)) === secret, '玩家乙 /board 应能看到气泡文本')
    must((await bubbleOf(campaignId, tokens.p1, speaker)) === secret, '玩家甲 /board 应能看到自己的气泡文本')
    must((await bubbleOf(campaignId, tokens.shop, speaker)) === null, '店家的名下角色没听见，/board 气泡必须为 null')
    // 玩家乙的页面通过实时事件自动刷新并画出气泡（不手动刷新）
    await p2Page.waitForFunction(
      () => Number(document.querySelector('[data-testid="campaign-board-canvas"]')?.dataset.speechBubbleLines) === 1,
      undefined,
      { timeout: 10000 }
    )
    const shopBubbleLines = Number(await shopPage.locator('[data-testid="campaign-board-canvas"]').getAttribute('data-speech-bubble-lines'))
    must(shopBubbleLines === 0, '店家页面不应画出别人的私密气泡，实际行数=' + shopBubbleLines)
    // 玩家乙打开对话记录：能看到这句
    await p2Page.locator('[data-testid="v2-log-toggle-dialogue"]').click()
    const p2DialogRow = p2Page.locator('[data-testid="v2-dialogue-row"]').filter({ hasText: secret }).first()
    await p2DialogRow.waitFor({ state: 'visible', timeout: 10000 })
    // 店家打开对话记录：空（只有名下角色收到的才可查）
    await shopPage.locator('[data-testid="v2-log-toggle-dialogue"]').click()
    const shopRows = await shopPage.locator('[data-testid="v2-dialogue-row"]').filter({ hasText: secret }).count()
    must(shopRows === 0, '店家对话记录不应包含玩家之间的私密对话，实际行数=' + shopRows)
    const shopEmpty = await shopPage.locator('[data-testid="v2-dialogue-empty"]').count()
    must(shopEmpty >= 1, '店家端对话记录应显示空态')
    await p2Page.screenshot({ path: path.join(OUT, '03-p2-bubble-and-dialogue.png') })
    await shopPage.screenshot({ path: path.join(OUT, '04-shop-no-private-dialogue.png') })
  })

  await step('玩家甲攻击与 MOVE：远端玩家乙与店家两台机器的桌面都播放骰子与逐格移动动画并刷新真值', async () => {
    // 先做一次空手攻击：即时回执带 1 枚命中骰，三台已打开的桌面应同时弹出骰子动画；点「跳过」收尾。
    await api(tokens.p1, 'POST', `/api/campaigns/${campaignId}/actions?clientId=e2e-p1`, {
      actionType: 'WEAPON_DAMAGE',
      actorCampaignCharacterId: speakerCampaignCharacterId,
      targetCampaignCharacterId: listenerCampaignCharacterId
    })
    for (const [label, target] of [['玩家乙', p2Page], ['店家', shopPage]]) {
      const overlay = target.locator('[data-testid="dice-overlay"]')
      await overlay.waitFor({ state: 'visible', timeout: 10000 })
      const slot = await target.locator('[data-testid="die-slot-0"]').count()
      must(slot === 1, label + '的远端骰子动画应显示 1 枚骰子，实际 ' + slot)
      await target.locator('[data-testid="dice-skip"]').click()
      await overlay.waitFor({ state: 'hidden', timeout: 10000 })
    }
    // 玩家甲自己的页面也收到了同一条事件（API 触发，originClientId 不是该页 id；真实 UI 提交会被本端忽略）
    const p1Overlay = p1Page.locator('[data-testid="dice-overlay"]')
    if (await p1Overlay.isVisible().catch(() => false)) {
      await p1Page.locator('[data-testid="dice-skip"]').click().catch(() => undefined)
    }
    await p2Page.waitForTimeout(400)
    await installSampler(p2Page)
    await installSampler(shopPage)
    await api(tokens.p1, 'POST', `/api/campaigns/${campaignId}/actions?clientId=e2e-p1`, {
      actionType: 'MOVE',
      actorCampaignCharacterId: speakerCampaignCharacterId,
      toRowNo: 4,
      toColNo: 4,
      pathCells: [{ rowNo: 3, colNo: 3 }, { rowNo: 4, colNo: 4 }]
    })
    for (const [label, target] of [['玩家乙', p2Page], ['店家', shopPage]]) {
      await target.waitForFunction(
        () => {
          const s = window.__rtSampler
          return !!s && s.animating === true && s.poseCount >= 3
        },
        undefined,
        { timeout: 12000 }
      )
      const sampler = await target.evaluate(() => window.__rtSampler)
      must(sampler.animating, label + '桌面应观察到 data-animating=1')
      must(sampler.poseCount >= 3, label + '桌面应逐帧出现 data-move-pose，实际采样 ' + sampler.poseCount + ' 次')
      must(sampler.poses.some((pose) => pose.split(',').length === 4), label + '的 data-move-pose 应含 4 段标尺：' + JSON.stringify(sampler.poses))
      await target.waitForFunction(
        () => {
          const el = document.querySelector('[data-testid="campaign-board-canvas"]')
          return !!el && el.getAttribute('data-animating') === '0' && !el.hasAttribute('data-move-pose')
        },
        undefined,
        { timeout: 8000 }
      )
    }
    const after = rowOf(await board(campaignId, tokens.p2), speaker)
    must(Number(after.rowNo) === 4 && Number(after.colNo) === 4, '动作完成后真值应落到 (4,4)：' + JSON.stringify(after))
    // 玩家甲行动后气泡消失，远端玩家乙的桌面已刷新到无气泡
    await p2Page.waitForFunction(
      () => Number(document.querySelector('[data-testid="campaign-board-canvas"]')?.dataset.speechBubbleLines) === 0,
      undefined,
      { timeout: 8000 }
    )
    await p2Page.screenshot({ path: path.join(OUT, '05-p2-after-remote-move.png') })
    await shopPage.screenshot({ path: path.join(OUT, '06-shop-after-remote-move.png') })
  })

  await step('浏览器运行期间没有未捕获异常', async () => {
    must(pageErrors.length === 0, '页面未捕获异常：' + pageErrors.join(' | '))
  })
} catch (e) {
  failed += 1
  console.error('FAIL  setup/flow :: ' + (e instanceof Error ? e.stack ?? e.message : String(e)))
} finally {
  await browser.close().catch(() => undefined)
}

console.log(`\n共 ${passed + failed} 条，通过 ${passed} 条，失败 ${failed} 条；截图在 ${OUT}`)
process.exit(failed > 0 ? 1 : 0)
