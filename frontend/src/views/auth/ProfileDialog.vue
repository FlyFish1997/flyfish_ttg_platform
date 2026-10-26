<script setup lang="ts">
import { nextTick, reactive, ref, watch } from 'vue'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { AUTH_EXPIRED_CODE } from '../../api/apiCodes'
import { ApiError } from '../../api/client'
import { authApi } from '../../api/endpoints'
import { auth } from '../../stores/auth'

/**
 * 个人资料（批次 41，契约 **§48.3** / 待办 D68）：端点 `PUT /api/users/me`。
 *
 * 三条必须由界面体现的口径：
 * 1. **昵称必填、不可清空**（§48.2）：前端只做「必填 + 长度上限」这两条**纯界面**规则，
 *    「全空格 → `40000`」留给后端判——在前端拦它等于把后端判据挪到界面，两处会漂移，
 *    那个错误码也就永远不可达（与 `ChangePasswordDialog` 同一条纪律）；
 * 2. **头像地址 / 简介留空 = 清空**（后端落 `NULL`）：界面如实说明，不回传"空串等于没改"；
 * 3. **保存成功后刷新 auth store 的用户对象**：顶部身份栏昵称**立即变化、无需重新登录**——
 *    改资料**不是安全事件**（后端 `token_version` 不动，与改密 / 禁用相反）。
 *
 * 失败提示沿用 `hintOf(40000)` 那套写法：`message` 带字段名原样带上，再补一句"该怎么办"。
 */
const props = defineProps<{ modelValue: boolean }>()
const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void
  /** 保存成功（已落库、auth store 已刷新）。 */
  (e: 'saved'): void
}>()

/**
 * 三个上限与后端一致（§48.2；后端按 **trim 后**的长度判）：`maxlength` 只是输入上限，
 * 表单规则是提前提示，**最终以后端 `40000` 为准**（不在前端把长度判成硬闸）。
 */
const NICKNAME_MAX = 100
const AVATAR_URL_MAX = 500
const INTRO_MAX = 1000

const formRef = ref<FormInstance>()
const form = reactive({ nickname: '', avatarUrl: '', intro: '' })
const loading = ref(false)
const errorText = ref('')

const rules: FormRules = {
  nickname: [
    { required: true, message: '请填写昵称', trigger: 'blur' },
    { max: NICKNAME_MAX, message: `昵称最多 ${NICKNAME_MAX} 个字`, trigger: 'blur' }
  ],
  avatarUrl: [{ max: AVATAR_URL_MAX, message: `头像地址最多 ${AVATAR_URL_MAX} 个字`, trigger: 'blur' }],
  intro: [{ max: INTRO_MAX, message: `个人简介最多 ${INTRO_MAX} 个字`, trigger: 'blur' }]
}

/** 按后端 `code` 说人话（`40000` 的 `message` 带字段名，原样带上，见 {@link errText}）。 */
function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '昵称不能清空（1~100 字），头像地址 ≤ 500 字、个人简介 ≤ 1000 字'
    case AUTH_EXPIRED_CODE:
      return '登录已失效，请重新登录'
    default:
      return ''
  }
}

function errText(e: unknown): string {
  if (e instanceof ApiError) {
    const hint = hintOf(e.code)
    return `${e.message}（错误码 ${e.code}）${hint ? '，' + hint : ''}`
  }
  return e instanceof Error ? e.message : '保存失败，请稍后再试'
}

/** `v-model` 的写回（模板里写内联箭头函数会带上 TS 注解，交给编译器不如放这里稳）。 */
function onVisibleChange(value: boolean): void {
  emit('update:modelValue', value)
}

/**
 * 每次打开都按**当前登录用户**回填（`auth.state.user` 就是 `GET /api/users/me` 的投影），
 * 并清掉上一次的报错——否则改错了再打开，还留着上一轮的红色提示。
 */
watch(
  () => props.modelValue,
  (open) => {
    if (!open) {
      return
    }
    const user = auth.state.user
    form.nickname = user?.nickname ?? ''
    form.avatarUrl = user?.avatarUrl ?? ''
    form.intro = user?.intro ?? ''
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
    // 三个字段都传：昵称必填；头像 / 简介传空串就是「清空」（后端落 NULL，§48.2）。
    const updated = await authApi.updateMe({
      nickname: form.nickname,
      avatarUrl: form.avatarUrl,
      intro: form.intro
    })
    // 刷新 auth store 的用户对象：顶部身份栏昵称靠它即时变化（§48.3）。
    // 用 store 现成的 `refreshMe()`，不从组件里越界改 `auth.state`——`state` 只该被 store 自己写。
    await auth.refreshMe()
    ElMessage.success(`资料已更新（${updated.nickname ?? form.nickname}）`)
    emit('update:modelValue', false)
    emit('saved')
  } catch (e) {
    errorText.value = errText(e)
    // 令牌本身失效（40100）时后端什么都没改，但本地也没法继续用了——与改密弹窗同一条处理。
    if (e instanceof ApiError && e.code === AUTH_EXPIRED_CODE) {
      auth.clearSession()
      emit('update:modelValue', false)
    }
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <el-dialog
    :model-value="props.modelValue"
    title="个人资料"
    width="520px"
    :close-on-click-modal="false"
    @update:model-value="onVisibleChange"
  >
    <el-form ref="formRef" :model="form" :rules="rules" label-width="96px" @submit.prevent="onSubmit">
      <el-form-item label="昵称" prop="nickname">
        <el-input
          v-model="form.nickname"
          :maxlength="NICKNAME_MAX"
          show-word-limit
          placeholder="必填，≤ 100 字"
          data-testid="profile-nickname"
        />
      </el-form-item>
      <el-form-item label="头像地址" prop="avatarUrl">
        <el-input
          v-model="form.avatarUrl"
          :maxlength="AVATAR_URL_MAX"
          show-word-limit
          placeholder="选填，图片 URL（≤ 500 字）；留空 = 清除头像"
          data-testid="profile-avatar-url"
        />
      </el-form-item>
      <el-form-item label="个人简介" prop="intro">
        <el-input
          v-model="form.intro"
          type="textarea"
          :rows="4"
          :maxlength="INTRO_MAX"
          show-word-limit
          placeholder="选填，≤ 1000 字；留空 = 清除简介"
          data-testid="profile-intro"
        />
      </el-form-item>

      <el-text size="small" type="info">
        昵称不能清空；头像地址 / 个人简介留空即清除。修改资料不会让你重新登录。
      </el-text>

      <el-alert
        v-if="errorText"
        :title="errorText"
        type="error"
        :closable="false"
        class="alert"
        data-testid="profile-error"
      />
    </el-form>

    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :loading="loading" data-testid="profile-save" @click="onSubmit">
        保存
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.alert {
  margin-top: 12px;
}
</style>
