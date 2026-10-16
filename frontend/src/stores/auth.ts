import { computed, reactive } from 'vue'
import { authApi } from '../api/endpoints'
import { clearToken, getToken, setToken } from '../api/token'
import type { UserProfile } from '../api/types'

/**
 * 登录态。**没有引入 Pinia**：本批只有一个全局状态（谁登录了），
 * 用 `reactive` + 模块单例就够；少一个依赖就少一处要跟着升级的东西。
 *
 * `ready` 的用途：刷新页面时令牌在 localStorage 里、但 `user` 还没拉回来，
 * 路由守卫要等 `refreshMe()` 落地再做「是不是管理员」这类判断，否则会闪一下。
 */
const state = reactive<{ token: string | null; user: UserProfile | null; ready: boolean }>({
  token: getToken(),
  user: null,
  ready: false
})

const isLoggedIn = computed(() => state.token !== null && state.token !== '')
const isAdmin = computed(() => state.user?.userType === 'ADMIN')
/** 「店家」包含管理员——这是跨表决策 24，前端也别在别处写 `=== 'SHOP'`。 */
const isShop = computed(() => state.user?.userType === 'SHOP' || state.user?.userType === 'ADMIN')

async function login(loginName: string, password: string): Promise<void> {
  // 治「陈旧令牌 + 登录竞态」的另一半（契约 §20.2 / D17）：
  // 提交**之前**无条件清掉旧令牌，让 localStorage 与 `state` 同步地回到未登录态。
  // 另一半在 `api/endpoints.ts`：登录接口本身也不带 `Authorization`（`noAuth`）。
  // 只清 localStorage 不清 `state.token` 会留下「界面以为已登录、实际没有令牌」的不一致。
  clearToken()
  state.token = null
  const token = await authApi.login(loginName, password)
  setToken(token.token)
  state.token = token.token
  await refreshMe()
}

/** 注册**只产生玩家账号**（Q-48）。注册成功后就地登录，省得再让用户输一遍。 */
async function register(loginName: string, password: string, nickname?: string): Promise<void> {
  await authApi.register(loginName, password, nickname)
  await login(loginName, password)
}

async function refreshMe(): Promise<void> {
  if (!state.token) {
    state.user = null
    state.ready = true
    return
  }
  try {
    state.user = await authApi.me()
  } catch {
    // 令牌失效（401 已由 client 清掉 localStorage）→ 回到未登录态
    clearToken()
    state.token = null
    state.user = null
  } finally {
    state.ready = true
  }
}

function logout(): void {
  clearToken()
  state.token = null
  state.user = null
  state.ready = false
}

export const auth = { state, isLoggedIn, isAdmin, isShop, login, register, refreshMe, logout }
