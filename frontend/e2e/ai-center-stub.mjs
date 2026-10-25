/**
 * stub AI 中心（批次 39 · D28，契约 §46.8；协议正本 `docs/AI中心协议.md` v1.0）。
 *
 * 为什么要有它：项目侧是**客户端**（出站一次同步 `POST {base-url}/v1/decisions`），
 * 真模型联调是演示项、不进自动化判据；冒烟只需要一个「按协议回包」的假服务端，
 * 而且必须把**请求里的 `requestId` / `attemptNo` 原样回显**——后端会校验这两个字段，
 * 不一致就按非法回执（`50202`）处理，那样第 73 条根本走不到待审队列。
 *
 * 用法（被 `smoke.mjs` import 并启动，不单独跑）：
 * ```js
 * import { startAiCenterStub } from './ai-center-stub.mjs'
 * const stub = await startAiCenterStub()
 * console.log(stub.url)          // http://127.0.0.1:18991
 * ...
 * await stub.close()
 * ```
 *
 * 端口：`E2E_AI_CENTER_PORT`（默认 **18991**）。**不退化为 0 端口**：后端在启动时
 * 绑定 `APP_AI_CENTER_BASE_URL`，端口必须是确定值，否则两边对不上。端口与每次请求 /
 * 回包都追加到 `.probe/b39fe/ai-center-stub.log`（可用 `E2E_AI_STUB_LOG` 覆盖）。
 *
 * 回包策略（固定、可断言）：
 * - `actionType = 'SAY'`（后端 `legalActions` 永远含 `SAY` / `NARRATE` / `END_TURN`，合法）；
 * - `requestId` / `attemptNo` 用请求里的值（这是本协议最容易被写错的一条）；
 * - `dialogueText` 带一个固定前缀 + 请求摘要，`reason` 固定一句话；其余字段按协议给齐。
 */
import http from 'node:http'
import { appendFileSync, mkdirSync } from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

/** 协议版本（`docs/AI中心协议.md` §2 / §3：固定 "1.0"）。 */
export const PROTOCOL_VERSION = '1.0'

/** 回包里的固定台词前缀（冒烟按它断言玩家侧叙事内容）。 */
export const DEFAULT_DIALOGUE_PREFIX = '批次39冒烟AI台词'

/** 固定理由（给主持人看，也进审计）。 */
export const DEFAULT_REASON = 'stub AI 中心：守门人按岗位规矩先喝止陌生人（批次 39 冒烟固定回执）'

const here = path.dirname(fileURLToPath(import.meta.url))

function resolveLogPath() {
  if (process.env.E2E_AI_STUB_LOG) {
    return process.env.E2E_AI_STUB_LOG
  }
  return path.resolve(here, '../../.probe/b39fe/ai-center-stub.log')
}

function resolvePort() {
  const raw = process.env.E2E_AI_CENTER_PORT
  const port = Number(raw ?? 18991)
  if (!Number.isInteger(port) || port < 0 || port > 65535) {
    throw new Error(`E2E_AI_CENTER_PORT 不是合法端口：${JSON.stringify(raw)}`)
  }
  return port
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = []
    req.on('data', (chunk) => chunks.push(chunk))
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')))
    req.on('error', reject)
  })
}

function sendJson(res, status, body) {
  const text = JSON.stringify(body)
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(text)
  })
  res.end(text)
}

/**
 * 启动 stub。返回 `{ port, url, requests, close }`。
 *
 * `requests` 里每一行是 `{ method, path, requestId, attemptNo, secret, protocol, actionType, response }`，
 * 冒烟用它断言「后端确实按协议发了什么、stub 回了什么」（不只看项目侧接口的响应）。
 */
export async function startAiCenterStub(options = {}) {
  const port = options.port ?? resolvePort()
  const dialoguePrefix = options.dialoguePrefix ?? DEFAULT_DIALOGUE_PREFIX
  const reason = options.reason ?? DEFAULT_REASON
  const logPath = options.logPath ?? resolveLogPath()
  mkdirSync(path.dirname(logPath), { recursive: true })
  const requests = []

  const log = (line) => {
    try {
      appendFileSync(logPath, `${new Date().toISOString()} ${line}\n`, 'utf8')
    } catch {
      // 日志写不进去不影响冒烟（.probe 可能被清理）
    }
  }

  const server = http.createServer((req, res) => {
    void (async () => {
      const pathname = new URL(req.url ?? '/', 'http://127.0.0.1').pathname
      if (req.method !== 'POST' || pathname !== '/v1/decisions') {
        log(`IGNORE ${req.method} ${pathname}`)
        sendJson(res, 404, { code: 'NOT_FOUND', message: `stub AI 中心只实现 POST /v1/decisions，收到 ${req.method} ${pathname}` })
        return
      }
      const raw = await readBody(req)
      let payload = null
      try {
        payload = JSON.parse(raw)
      } catch {
        log(`BAD_JSON ${raw.slice(0, 200)}`)
        sendJson(res, 400, { code: 'BAD_REQUEST', message: '请求体不是 JSON' })
        return
      }
      const requestId = payload?.requestId
      const attemptNo = payload?.attemptNo
      const legalActions = Array.isArray(payload?.legalActions) ? payload.legalActions : []
      const legalTypes = legalActions.map((a) => a?.actionType).filter(Boolean)
      const actionType = legalTypes.includes('SAY') ? 'SAY' : legalTypes[0] ?? 'END_TURN'
      // 协议 §6：回执必须原样回显 requestId / attemptNo；actionType 必须是 legalActions 里的一项。
      const response = {
        protocolVersion: PROTOCOL_VERSION,
        requestId,
        attemptNo,
        actionType,
        params: {},
        dialogueText: `${dialoguePrefix}：第 ${attemptNo} 次尝试先开口（NPC ${payload?.npc?.characterName ?? '?'}）`,
        reason,
        confidence: 0.82,
        selfView: { source: 'e2e-stub', feedback: payload?.feedback ?? null }
      }
      const entry = {
        method: req.method,
        path: pathname,
        requestId,
        attemptNo,
        feedback: payload?.feedback ?? null,
        secret: req.headers['x-ai-center-secret'] ?? '',
        protocol: req.headers['x-ai-center-protocol'] ?? '',
        actionType,
        response
      }
      requests.push(entry)
      log(
        `DECISION requestId=${requestId} attemptNo=${attemptNo} secret=${entry.secret ? 'present' : 'MISSING'} protocol=${entry.protocol} → ${actionType}`
      )
      sendJson(res, 200, response)
    })().catch((e) => {
      log(`ERROR ${e instanceof Error ? e.message : String(e)}`)
      try {
        sendJson(res, 500, { code: 'INTERNAL', message: 'stub AI 中心内部错误' })
      } catch {
        // 连接已断开
      }
    })
  })

  await new Promise((resolve, reject) => {
    server.once('error', reject)
    server.listen(port, '127.0.0.1', () => {
      server.off('error', reject)
      resolve()
    })
  })

  const address = server.address()
  if (address === null || typeof address === 'string') {
    throw new Error('stub AI 中心没有拿到监听端口')
  }
  const url = `http://127.0.0.1:${address.port}`
  log(`LISTEN ${url} (protocol ${PROTOCOL_VERSION})`)

  return {
    port: address.port,
    url,
    requests,
    logPath,
    async close() {
      log(`CLOSE ${url}`)
      await new Promise((resolve) => server.close(() => resolve()))
    }
  }
}
