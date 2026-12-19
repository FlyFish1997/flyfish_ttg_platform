<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { ApiError } from '../../api/client'
import { aiCenterConfigApi } from '../../api/endpoints'
import { aiCenterConfig } from '../../stores/aiCenterConfig'

/**
 * 运营管理 · AI中心配置（仅 ADMIN 可保存；全平台固定单行，所有管理员与店家同步共用）。
 *
 * Token 安全口径：
 * - 输入框 type=password、**没有眼睛按钮**，也不放进 localStorage / 全局 store；
 * - 后端只返回 hasAuthToken / configured，已保存的 Token 永不回显；
 * - 留空保存 = 保留旧 Token；保存结束、离开页面（组件卸载 / pagehide）即把输入框内存清空。
 * 平台级连接：任一管理员保存后，所有管理员与店家（SHOP_OR_ADMIN）回源 GET 同一份四项非敏感视图。
 */
const loading = ref(false)
const saving = ref(false)
const errorText = ref('')
const form = reactive({
  baseUrl: '',
  aiCenterUserId: '',
  authToken: ''
})

const view = computed(() => aiCenterConfig.state.view)
const configuredLabel = computed(() => (view.value.configured ? '平台已配置' : '平台未设置'))
const tokenLabel = computed(() => (view.value.hasAuthToken ? '已配置' : '未设置'))

function errText(e: unknown): string {
  if (e instanceof ApiError) {
    return `${e.message}（错误码 ${e.code}）`
  }
  return e instanceof Error ? e.message : '操作失败，请稍后再试'
}

function clearSecret(): void {
  form.authToken = ''
}

function fillFromView(): void {
  form.baseUrl = view.value.baseUrl ?? ''
  form.aiCenterUserId = view.value.aiCenterUserId ?? ''
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  clearSecret()
  try {
    await aiCenterConfig.refresh()
    if (aiCenterConfig.state.error) {
      errorText.value = aiCenterConfig.state.error
    }
    fillFromView()
  } finally {
    loading.value = false
  }
}

function validate(): string {
  const baseUrl = form.baseUrl.trim()
  if (baseUrl) {
    try {
      const url = new URL(baseUrl)
      if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password || url.search || url.hash) {
        return 'AI 中心地址必须是 http:// 或 https:// 开头的根地址，不能带账号信息、查询串或片段'
      }
    } catch {
      return 'AI 中心地址不是合法 URL（示例：http://127.0.0.1:8080）'
    }
  }
  if (form.aiCenterUserId.trim().includes('/')) {
    return 'AI 中心用户 ID 不能包含斜杠 /'
  }
  return ''
}

async function doSave(): Promise<void> {
  if (saving.value) {
    return
  }
  errorText.value = validate()
  if (errorText.value) {
    return
  }
  saving.value = true
  const payload = {
    baseUrl: form.baseUrl.trim(),
    aiCenterUserId: form.aiCenterUserId.trim(),
    authToken: form.authToken.trim()
  }
  // 请求一发出就从响应式输入框清掉明文；请求对象只存在于本函数栈上
  clearSecret()
  try {
    const saved = await aiCenterConfigApi.update(payload)
    aiCenterConfig.apply(saved)
    fillFromView()
    ElMessage.success(saved.configured
      ? '已保存：平台级 AI 中心连接完整，所有管理员与店家可共用同步'
      : '已保存：平台配置尚不完整，请补齐三项后使用同步')
  } catch (e) {
    errorText.value = errText(e)
    ElMessage.error(errorText.value)
  } finally {
    clearSecret()
    saving.value = false
  }
}

function onPageHide(): void {
  clearSecret()
}

onMounted(() => {
  window.addEventListener('pagehide', onPageHide)
  void load()
})

onBeforeUnmount(() => {
  window.removeEventListener('pagehide', onPageHide)
  clearSecret()
})
</script>

<template>
  <el-card data-testid="ai-center-config-page">
    <template #header>
      <div class="card-header">
        <span class="header-title">
          AI中心配置
          <el-tag size="small" type="info" effect="plain">平台级连接</el-tag>
        </span>
        <el-tag :type="view.configured ? 'success' : 'info'" data-testid="ai-config-status">
          {{ configuredLabel }}
        </el-tag>
      </div>
    </template>

    <el-alert
      type="info"
      :closable="false"
      class="alert"
      title="平台级 AI 中心连接：全平台固定单行共用，任一管理员保存后所有管理员与店家同步都使用这一套配置（不再按管理员隔离）。鉴权 Token 由后端 AES-256-GCM 加密落库，接口与页面只显示「平台已配置 / 平台未设置」，永不回显明文或片段；保存或离开本页后输入框内存即清空。"
    />
    <el-alert v-if="errorText" data-testid="ai-config-error" :title="errorText" type="error" :closable="false" class="alert" />

    <el-form label-width="150px" class="config-form" @submit.prevent="doSave">
      <el-form-item label="AI 中心地址">
        <el-input
          v-model="form.baseUrl"
          name="baseUrl"
          autocomplete="url"
          spellcheck="false"
          maxlength="500"
          show-word-limit
          placeholder="例如 http://127.0.0.1:8080（末尾斜杠会被去掉）"
          data-testid="ai-config-base-url"
        />
        <el-text size="small" type="info">平台共用的 http / https 根地址，可留空；三项（地址、用户 ID、Token）齐全才算「平台已配置」。</el-text>
      </el-form-item>
      <el-form-item label="AI 中心用户 ID">
        <el-input
          v-model="form.aiCenterUserId"
          name="aiCenterUserId"
          autocomplete="off"
          autocapitalize="none"
          spellcheck="false"
          maxlength="128"
          placeholder="平台在 AI 中心的用户 ID"
          data-testid="ai-config-user-id"
        />
        <el-text size="small" type="info">平台共用的同步维度第一段；创建者是管理员 →「用户ID/用户ID」，创建者是店家 →「用户ID/店家用户ID」。</el-text>
      </el-form-item>
      <el-form-item label="鉴权 Token">
        <el-input
          v-model="form.authToken"
          type="password"
          name="authToken"
          autocomplete="new-password"
          maxlength="2048"
          :placeholder="view.hasAuthToken ? '已配置（留空表示保留已保存的 Token）' : '尚未设置，请输入 AI 中心鉴权 Token'"
          data-testid="ai-config-token"
        />
        <el-text size="small" type="info" data-testid="ai-config-token-status">
          Token 状态：{{ tokenLabel }}。留空保存会保留旧 Token；页面不会回显已保存内容。
        </el-text>
      </el-form-item>
      <el-form-item>
        <div class="actions">
          <el-button type="primary" native-type="submit" :loading="saving" data-testid="ai-config-save">保存</el-button>
          <el-button :loading="loading" :disabled="saving" data-testid="ai-config-refresh" @click="load">刷新</el-button>
        </div>
      </el-form-item>
    </el-form>
  </el-card>
</template>

<style scoped>
.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.header-title {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}
.alert {
  margin-bottom: 12px;
}
.config-form {
  max-width: 780px;
}
.actions {
  display: inline-flex;
  gap: 8px;
}
</style>
