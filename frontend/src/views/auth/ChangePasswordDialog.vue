<script setup lang="ts">
import { nextTick, reactive, ref, watch } from 'vue'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { AUTH_EXPIRED_CODE } from '../../api/apiCodes'
import { ApiError } from '../../api/client'
import { auth } from '../../stores/auth'

/**
 * 修改密码（契约 **§22.1 / D8**）：端点 `POST /api/users/me/password`（体 `{oldPassword,newPassword}`），
 * 走 `auth.changePassword()`——**不带用户 ID**，服务端从令牌取 `sub`（「改别人的密码」形式上不存在）。
 *
 * 三条必须由界面体现的口径：
 * 1. **成功 = 当前令牌也失效**（后端 `token_version + 1`）：`auth.changePassword()` 成功后立刻清本地，
 *    这里提示「密码已修改，请重新登录」并让宿主把路由送回 `/login`——**不假装还能继续用**；
 * 2. **错误按后端 `code` 分支**（`40103` 原密码不正确 / `40922` 新旧相同 / `40000` 强度不过且带字段名），
 *    所以**不在前端拦强度、也不在前端拦「新旧相同」**：拦了这两条就等于把后端的判据挪到界面上，
 *    既和后端口径可能漂移，又让这两个码在界面上永远不可达；
 * 3. 只留一条纯界面规则：**两次输入的新密码要一致**（后端拿不到「第二次输入」，这不是后端判据的重复）。
 */
const props = defineProps<{ modelValue: boolean }>()
const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void
  /** 改密成功（或令牌已失效）→ 宿主应把人送回 `/login`。 */
  (e: 'changed'): void
}>()

/** 与注册页同一句话（Q-49）；**只是提前告知**，唯一防线是后端 `@ValidPassword`。 */
const PASSWORD_HINT = '9~13 位，必须同时包含英文字母和数字，不得含特殊字符'

const formRef = ref<FormInstance>()
const form = reactive({ oldPassword: '', newPassword: '', confirmPassword: '' })
const loading = ref(false)
const errorText = ref('')

const rules: FormRules = {
  oldPassword: [{ required: true, message: '请填写当前密码', trigger: 'blur' }],
  newPassword: [{ required: true, message: '请填写新密码', trigger: 'blur' }],
  confirmPassword: [
    { required: true, message: '请再输一遍新密码', trigger: 'blur' },
    {
      validator: (_rule: unknown, value: unknown, callback: (error?: string | Error) => void) => {
        if (typeof value === 'string' && value !== '' && value !== form.newPassword) {
          callback(new Error('两次输入的新密码不一致'))
          return
        }
        callback()
      },
      trigger: 'blur'
    }
  ]
}

/** 按后端 `code` 说人话；`40000` 的 `message` 带字段名，原样带上（否则用户不知道改哪一项）。 */
function messageOf(e: unknown): string {
  if (!(e instanceof ApiError)) {
    return '修改失败，请稍后再试'
  }
  if (e.code === 40103) {
    return `原密码不正确：${e.message}`
  }
  if (e.code === 40922) {
    return `新密码不能与原密码相同：${e.message}`
  }
  if (e.code === 40000) {
    return `新密码不符合强度要求（${e.message}）`
  }
  if (e.code === AUTH_EXPIRED_CODE) {
    return '登录已失效，请重新登录'
  }
  return e.message
}

/** `v-model` 的写回（模板里写内联箭头函数会带上 TS 注解，交给编译器不如放这里稳）。 */
function onVisibleChange(value: boolean): void {
  emit('update:modelValue', value)
}

/** 每次打开都把上一次的输入与报错清干净（否则关掉再开还留着上次的密码）。 */
watch(
  () => props.modelValue,
  (open) => {
    if (!open) {
      return
    }
    form.oldPassword = ''
    form.newPassword = ''
    form.confirmPassword = ''
    errorText.value = ''
    void nextTick(() => formRef.value?.clearValidate())
  }
)

async function onSubmit(): Promise<void> {
  errorText.value = ''
  if (!formRef.value) {
    return
  }
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) {
    return
  }

  loading.value = true
  try {
    // 成功即版本闸 +1：`changePassword()` 内部已清本地登录态
    await auth.changePassword(form.oldPassword, form.newPassword)
    ElMessage.success('密码已修改，请重新登录')
    emit('update:modelValue', false)
    emit('changed')
  } catch (e) {
    errorText.value = messageOf(e)
    // 令牌本身失效（40100）时后端没改过密码，但本地也没法继续用了——统一走「重新登录」这一条路。
    if (e instanceof ApiError && e.code === AUTH_EXPIRED_CODE) {
      auth.clearSession()
      emit('update:modelValue', false)
      emit('changed')
    }
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <el-dialog
    :model-value="props.modelValue"
    title="修改密码"
    width="460px"
    :close-on-click-modal="false"
    @update:model-value="onVisibleChange"
  >
    <el-form ref="formRef" :model="form" :rules="rules" label-width="96px" @submit.prevent="onSubmit">
      <el-form-item label="当前密码" prop="oldPassword">
        <el-input
          v-model="form.oldPassword"
          type="password"
          show-password
          placeholder="当前密码"
          autocomplete="current-password"
        />
      </el-form-item>
      <el-form-item label="新密码" prop="newPassword">
        <el-input
          v-model="form.newPassword"
          type="password"
          show-password
          placeholder="新密码"
          autocomplete="new-password"
        />
      </el-form-item>
      <el-form-item label="确认新密码" prop="confirmPassword">
        <el-input
          v-model="form.confirmPassword"
          type="password"
          show-password
          placeholder="再输一遍新密码"
          autocomplete="new-password"
          @keyup.enter="onSubmit"
        />
      </el-form-item>

      <el-text size="small" type="info">密码策略：{{ PASSWORD_HINT }}（最终以后端校验为准）。</el-text>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

      <el-text size="small" type="warning" class="warn">
        ⚠️ 修改成功后所有设备（含当前这个会话）都需要用新密码重新登录。
      </el-text>
    </el-form>

    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :loading="loading" @click="onSubmit">确认修改</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.alert {
  margin-top: 12px;
}
.warn {
  display: block;
  margin-top: 8px;
}
</style>
