/**
 * 令牌的存取。**单独一个模块**，为的是打断循环依赖：
 * `client.ts`（要令牌）与 `stores/auth.ts`（要 client）互相引用会成环，这里谁都不依赖。
 *
 * 存 localStorage 是**明确的开发期选择**（刷新不掉登录）；代价是 XSS 可读——
 * 等前端有了真实的安全要求再讨论（HttpOnly Cookie 需要后端改签发改成 Set-Cookie）。
 */
const TOKEN_KEY = 'flyfish.token'

export function getToken(): string | null {
  return localStorage.getItem(TOKEN_KEY)
}

export function setToken(token: string): void {
  localStorage.setItem(TOKEN_KEY, token)
}

export function clearToken(): void {
  localStorage.removeItem(TOKEN_KEY)
}
