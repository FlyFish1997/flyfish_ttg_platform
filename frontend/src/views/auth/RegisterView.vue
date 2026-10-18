<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { auth } from '../../stores/auth'
import { ApiError } from '../../api/client'
import { shopGroupApi } from '../../api/endpoints'
import type { ShopGroupBriefView } from '../../api/types'

/**
 * 注册。**只产生玩家账号**（Q-48）——店家账号只能由管理员在「建店家账号」页创建。
 * 密码策略 Q-49：9~13 位、必须同时含英文字母和数字、不得含特殊字符。
 * 后端 `ValidPassword` 才是唯一防线，这里的规则只是**提前告知**，不改后端口径。
 *
 * 批次 22（契约 §29.3 / §29.7 · D40）：**店家组必选**。
 * 组下拉走**匿名** `GET /api/shop-groups?keyword=`（只出启用组、可搜索）；未选组时表单校验拦住提交，
 * 提交时请求体带 `groupId`。组归属之后只能由管理员改（玩家不能自行改组）。
 */
const PASSWORD_RE = /^(?=.*[A-Za-z])(?=.*\d)[A-Za-z\d]{9,13}$/
const PASSWORD_HINT = '9~13 位，必须同时包含英文字母和数字，不得含特殊字符'

const router = useRouter()

const formRef = ref<FormInstance>()
const form = reactive({ loginName: '', password: '', groupId: '', nickname: '' })
const loading = ref(false)
const errorText = ref('')

// ---- 店家组下拉（批次 22 · D40）：匿名接口，可搜索 ----
const groupOptions = ref<ShopGroupBriefView[]>([])
const groupLoading = ref(false)
const groupError = ref('')

/**
 * 拉启用中的店家组。`keyword` 由远程搜索传入（空 = 不带参数，接口最多回 50 条）。
 * 加载失败**不挡注册**：后端仍是唯一防线，用户可以先重试；这里只把原因显示出来。
 */
async function loadGroups(keyword = ''): Promise<void> {
  groupLoading.value = true
  groupError.value = ''
  try {
    groupOptions.value = (await shopGroupApi.list(keyword.trim() || undefined)) ?? []
  } catch (e) {
    groupOptions.value = []
    groupError.value = e instanceof ApiError ? e.message : '读取店家组失败，请稍后重试'
  } finally {
    groupLoading.value = false
  }
}

const rules: FormRules = {
  loginName: [
    { required: true, message: '请填写登录账号', trigger: 'blur' },
    { max: 64, message: '登录账号最长 64 个字符', trigger: 'blur' }
  ],
  password: [
    { required: true, message: '请填写密码', trigger: 'blur' },
    {
      validator: (_rule: unknown, value: unknown, callback: (error?: string | Error) => void) => {
        if (typeof value === 'string' && value !== '' && !PASSWORD_RE.test(value)) {
          callback(new Error(PASSWORD_HINT))
          return
        }
        callback()
      },
      trigger: 'blur'
    }
  ],
  // 批次 22（§29.7）：组**必填**——注册时没有组归属，后端会 40000，前端提前拦住并给可读提示。
  groupId: [{ required: true, message: '请选择所属店家组（必填）', trigger: 'change' }],
  nickname: [{ max: 100, message: '昵称最长 100 个字符', trigger: 'blur' }]
}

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
    // auth.register = 调 /api/auth/register 后再就地登录（store 里已封装，页面不手拼 URL）
    await auth.register(
      form.loginName.trim(),
      form.password,
      form.groupId,
      form.nickname.trim() || undefined
    )
    ElMessage.success('注册成功，已自动登录')
    await router.push('/scenarios')
  } catch (e) {
    // 409 / 40001「登录账号已被占用」、400 / 40000「参数不合法」、40419 / 40902「组不可用」都照后端 message 显示
    errorText.value = e instanceof ApiError ? e.message : '注册失败，请稍后再试'
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  void loadGroups()
})
</script>

<template>
  <div class="page">
    <el-card class="card">
      <template #header>
        <div class="title">flyfish_prd · 注册玩家账号</div>
      </template>

      <el-form ref="formRef" :model="form" :rules="rules" label-width="80px" @submit.prevent="onSubmit">
        <el-form-item label="登录账号" prop="loginName">
          <el-input
            v-model="form.loginName"
            maxlength="64"
            placeholder="登录账号"
            autocomplete="username"
            data-testid="register-login-name"
          />
        </el-form-item>
        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            maxlength="13"
            placeholder="密码"
            autocomplete="new-password"
            data-testid="register-password"
            @keyup.enter="onSubmit"
          />
        </el-form-item>
        <!-- 批次 22（§29.7 / D40）：可搜索的组下拉，数据来自匿名 GET /api/shop-groups（只出启用组） -->
        <el-form-item label="店家组" prop="groupId">
          <el-select
            v-model="form.groupId"
            filterable
            remote
            reserve-keyword
            clearable
            class="w-full"
            placeholder="搜索并选择所属店家组（必填）"
            :remote-method="loadGroups"
            :loading="groupLoading"
            data-testid="register-group-select"
          >
            <el-option
              v-for="g in groupOptions"
              :key="g.groupId"
              :label="g.groupName"
              :value="g.groupId"
            />
          </el-select>
        </el-form-item>
        <el-text v-if="groupError" size="small" type="danger" class="group-error" data-testid="register-group-error">
          {{ groupError }}
        </el-text>
        <el-form-item label="昵称" prop="nickname">
          <el-input
            v-model="form.nickname"
            maxlength="100"
            placeholder="选填，留空则用登录账号"
            data-testid="register-nickname"
          />
        </el-form-item>

        <el-text size="small" type="info">密码策略：{{ PASSWORD_HINT }}（最终以后端校验为准）。</el-text>

        <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

        <el-form-item>
          <el-button type="primary" :loading="loading" native-type="submit" data-testid="register-submit">
            注册并登录
          </el-button>
          <el-button link type="primary" @click="router.push('/login')">已有账号？去登录</el-button>
        </el-form-item>
      </el-form>

      <el-text size="small" type="info">
        注册只产生「玩家」账号——店家账号不能自行注册，由管理员创建（Q-48）。
        店家组决定拉人与选人的可见范围，注册后只能由管理员调整。
      </el-text>
    </el-card>
  </div>
</template>

<style scoped>
.page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 16px;
  box-sizing: border-box;
  background: var(--el-fill-color-light);
}
.card {
  width: 460px;
  max-width: 100%;
}
.title {
  font-weight: 600;
}
.alert {
  margin-bottom: 12px;
}
.w-full {
  width: 100%;
}
.group-error {
  display: block;
  margin: -8px 0 10px 80px;
}
</style>
