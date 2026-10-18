import { computed, reactive } from 'vue'
import { AUTH_EXPIRED_CODE } from '../api/apiCodes'
import { ApiError } from '../api/client'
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

/**
 * 注册**只产生玩家账号**（Q-48）。注册成功后就地登录，省得再让用户输一遍。
 *
 * 批次 22（契约 §29.3 / D40）：`groupId` **必填**（注册页选中的启用分组），
 * 由页面传进来；store 只负责把它原样带进请求，不在前端猜默认组。
 */
async function register(
  loginName: string,
  password: string,
  groupId: string,
  nickname?: string
): Promise<void> {
  await authApi.register(loginName, password, groupId, nickname)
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
  } catch (e) {
    // 只有**服务端明确拒绝令牌**（401 / 40100）才是"登录失效"。
    // `client.ts` 已在 401 那一层清掉 localStorage，这里把内存态对齐。
    if (e instanceof ApiError && e.code === AUTH_EXPIRED_CODE) {
      clearToken()
      state.token = null
      state.user = null
    } else {
      // 被 abort（`page.reload()` / 导航打断）、断网、`5xx` 等**都不是令牌失效**：
      // 清令牌是破坏性动作，会把**可恢复的失败**升级成掉登录——批次 12 那 1/6 次偶发红就是这么来的
      // （待办 D19）。令牌保留、`user` 留空：守卫按"有没有令牌"放行，页面自己的请求失败会自己报错。
      state.user = null
    }
  } finally {
    state.ready = true
  }
}

/**
 * **纯本地清态**（不调任何接口）：把 localStorage 与内存态一起回到未登录。
 *
 * 这就是改动前 `logout()` 的那三行——单独抽出来保留，供**不需要（或不能）调接口**的路径复用
 * （如 401 之后的对齐、改密成功后的强制下线），也保证「登出流程」与「本地清态」两件事
 * 各自可以单独理解、单独测试。
 */
function clearSession(): void {
  clearToken()
  state.token = null
  state.user = null
  state.ready = false
}

/**
 * 登出（契约 §22.1 / D8）：**先调接口、再清本地**。
 *
 * `POST /api/auth/logout` 让服务端把 `token_version + 1`——**手里这个令牌当场失效**。
 * 契约明确：令牌已失效时该端点仍回 `401/40100`，且「前端据此也当登出成功处理」，
 * 所以这里**无论成功还是失败都继续清本地**：网络层失败更不能把人留在「看起来已登录」的状态。
 * 换句话说，前端不需要为登出做专门的成功判断。
 */
async function logout(): Promise<void> {
  try {
    await authApi.logout()
  } catch {
    // 有意吞掉：401（幂等）/ 网络失败都不该阻断「清本地 + 回登录页」。
  } finally {
    clearSession()
  }
}

/**
 * 改自己的密码（契约 §22.1 / D8；端点与错误码见 `api/endpoints.ts`）。
 *
 * ⚠️ **成功后立刻清本地**：后端 `token_version + 1`，**全部设备**（含发起改密的这个会话）
 * 的下一次请求都会 `40100`。留着本地令牌只会让界面显示「已登录」而实际处处 401，
 * 所以这里直接回到未登录态——调用方接着提示「密码已修改，请重新登录」并送 `/login`。
 *
 * 失败（`40103` / `40922` / `40000`）原样抛出 `ApiError`，由表单按 `code` 分支显示。
 */
async function changePassword(oldPassword: string, newPassword: string): Promise<void> {
  await authApi.changePassword(oldPassword, newPassword)
  clearSession()
}

export const auth = {
  state,
  isLoggedIn,
  isAdmin,
  isShop,
  login,
  register,
  refreshMe,
  logout,
  changePassword,
  clearSession
}
