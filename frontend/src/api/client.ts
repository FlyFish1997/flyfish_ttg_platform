import { AUTH_EXPIRED_CODE } from './apiCodes'
import { clearToken, getToken } from './token'

/**
 * 统一响应包装（后端 `ApiResponse`）：**所有**接口都是 `{ code, message, data }`，
 * 包括错误——所以前端只有一条判断路径。
 *
 * 注意后端**不把 HTTP 状态码一律改成 200**：401/403/409 该是什么还是什么，
 * 所以这里两处都要看（非 2xx，或 2xx 但 code != 0）。
 */
export interface ApiEnvelope<T> {
  code: number
  message: string
  data: T
}

/** 业务错误。`code` 就是后端错误码（如 40302、40904），界面按它分支比看文案可靠。 */
export class ApiError extends Error {
  readonly code: number

  constructor(code: number, message: string) {
    super(message)
    this.name = 'ApiError'
    this.code = code
  }
}

/** 开发期走 Vite 代理（同源，`BASE` 为空）；要指向别的后端就在 .env 里给 VITE_API_BASE。 */
const BASE: string = import.meta.env.VITE_API_BASE ?? ''

/**
 * `noAuth = true` = **公开端点，不带 `Authorization`**（契约 §20.2 / D17）。
 *
 * 为什么需要它：后端安全过滤器在匹配 `permitAll` **之前**先处理 `Authorization` 头，
 * 任何非法令牌一律先回 `401/40100`。所以 `POST /api/auth/login` 若带上 localStorage 里
 * 残留的陈旧令牌，**密码正确也登不进去**（批次 11 复验报告 L1，确定性 3/3）。
 * 默认 `false`：需认证的端点照旧带令牌，行为一个字不变。
 */
async function request<T>(method: string, path: string, body?: unknown, noAuth = false): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json' }
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json'
  }
  if (!noAuth) {
    const token = getToken()
    if (token) {
      headers.Authorization = `Bearer ${token}`
    }
  }

  const resp = await fetch(`${BASE}${path}`, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body)
  })

  const text = await resp.text()
  let payload: ApiEnvelope<T> | null = null
  if (text) {
    try {
      payload = JSON.parse(text) as ApiEnvelope<T>
    } catch {
      payload = null
    }
  }

  if (resp.status === 401) {
    // ⚠️ **按业务码判，不按 HTTP 状态码判**（契约 §23.1 / 待办 D22）：
    // `401` 下现在有**两个**含义——`40100` 是"登录失效"（该清令牌），
    // `40103` 是"原密码不正确"（改密时的**表单错误**，服务端令牌其实仍然有效）。
    // 修前这里只看 `resp.status === 401` 就清令牌，于是用户把当前密码打错一次就被踢下线。
    const code = payload?.code
    if (code === AUTH_EXPIRED_CODE) {
      // 令牌失效就地清掉，让路由守卫把人送回登录页；**不在这里跳转**（会打乱调用方的错误处理）
      clearToken()
    }
    throw new ApiError(code ?? AUTH_EXPIRED_CODE, payload?.message ?? '未登录或登录已失效')
  }

  if (!resp.ok || (payload !== null && payload.code !== 0)) {
    throw new ApiError(payload?.code ?? resp.status, payload?.message ?? `请求失败（HTTP ${resp.status}）`)
  }

  return (payload?.data ?? null) as T
}

export const http = {
  /**
   * `noAuth`（可选）= **公开端点，不带 `Authorization`**（与 `post` / `put` 同一含义）。
   *
   * 为什么 GET 也需要它（批次 22 · §29.3）：`GET /api/shop-groups` 是**匿名**端点（注册页用），
   * 而注册页可能在「localStorage 里还有陈旧令牌」时被打开——带上陈旧令牌会让安全过滤器先回
   * `401/40100`（§20.2 / D17 同一个坑），下拉就永远空着。默认 `false`：既有调用一字不变。
   */
  get: <T>(path: string, noAuth = false) => request<T>('GET', path, undefined, noAuth),
  post: <T>(path: string, body?: unknown, noAuth?: boolean) => request<T>('POST', path, body ?? {}, noAuth),
  put: <T>(path: string, body?: unknown, noAuth?: boolean) => request<T>('PUT', path, body ?? {}, noAuth)
}
