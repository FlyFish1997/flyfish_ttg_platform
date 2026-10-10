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

async function request<T>(method: string, path: string, body?: unknown): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json' }
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json'
  }
  const token = getToken()
  if (token) {
    headers.Authorization = `Bearer ${token}`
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
    // 令牌失效就地清掉，让路由守卫把人送回登录页；**不在这里跳转**（会打乱调用方的错误处理）
    clearToken()
    throw new ApiError(payload?.code ?? 40100, payload?.message ?? '未登录或登录已失效')
  }

  if (!resp.ok || (payload !== null && payload.code !== 0)) {
    throw new ApiError(payload?.code ?? resp.status, payload?.message ?? `请求失败（HTTP ${resp.status}）`)
  }

  return (payload?.data ?? null) as T
}

export const http = {
  get: <T>(path: string) => request<T>('GET', path),
  post: <T>(path: string, body?: unknown) => request<T>('POST', path, body ?? {}),
  put: <T>(path: string, body?: unknown) => request<T>('PUT', path, body ?? {})
}
