import { reactive } from 'vue'
import { ApiError } from '../api/client'
import { aiCenterConfigApi } from '../api/endpoints'
import type { AiCenterConfigView } from '../api/types'
import { auth } from './auth'

/**
 * 平台级 AI 中心连接状态（全局单例，跨页面共享）。
 *
 * 只缓存**后端返回的四项视图**（baseUrl / aiCenterUserId / hasAuthToken / configured），
 * 绝不保存鉴权 Token 明文或密文。全平台共用同一行平台配置：任一管理员在「AI中心配置」保存后，
 * 所有管理员与店家（SHOP_OR_ADMIN）进入世界观页 / 人格页时都会 `refresh()` 回源拿到同一份可用状态。
 */
const EMPTY: AiCenterConfigView = {
  baseUrl: '',
  aiCenterUserId: '',
  hasAuthToken: false,
  configured: false
}

const state = reactive<{
  view: AiCenterConfigView
  loaded: boolean
  loading: boolean
  error: string
}>({
  view: { ...EMPTY },
  loaded: false,
  loading: false,
  error: ''
})

function reset(): void {
  state.view = { ...EMPTY }
  state.loaded = false
  state.loading = false
  state.error = ''
}

function apply(view: AiCenterConfigView): void {
  state.view = {
    baseUrl: view.baseUrl ?? '',
    aiCenterUserId: view.aiCenterUserId ?? '',
    hasAuthToken: view.hasAuthToken === true,
    configured: view.configured === true
  }
  state.loaded = true
  state.error = ''
}

/** 回源读取平台级配置视图；只有店家 / 管理员可读，其它身份直接清空，不发请求。 */
async function refresh(): Promise<AiCenterConfigView> {
  if (!auth.isShop.value) {
    reset()
    return state.view
  }
  if (state.loading) {
    return state.view
  }
  state.loading = true
  state.error = ''
  try {
    apply(await aiCenterConfigApi.get())
  } catch (e) {
    state.error = e instanceof ApiError ? e.message : e instanceof Error ? e.message : '读取平台 AI 中心配置失败'
    state.loaded = false
  } finally {
    state.loading = false
  }
  return state.view
}

export const aiCenterConfig = { state, refresh, apply, reset }
