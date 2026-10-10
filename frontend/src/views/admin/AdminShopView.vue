<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { adminApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { auth } from '../../stores/auth'
import { dict } from '../../stores/dict'
import type { UserProfile } from '../../api/types'

/**
 * 建店家账号。**只有管理员**能做（`POST /api/admin/shops` 要 `hasRole('ADMIN')`）——
 * 这里是「只有管理员」这个方向，别与「管理员算店家」搞混。
 * 路由 meta.adminOnly 已经挡了一道，页面里再挡一道（防深链接 / 令牌中途失效）。
 *
 * 密码策略 Q-49 与注册一致：9~13 位、字母+数字、无特殊字符；后端才是唯一防线。
 */
const PASSWORD_RE = /^(?=.*[A-Za-z])(?=.*\d)[A-Za-z\d]{9,13}$/
const PASSWORD_HINT = '9~13 位，必须同时包含英文字母和数字，不得含特殊字符'

const isAdmin = computed(() => auth.isAdmin.value)

const formRef = ref<FormInstance>()
const form = reactive({ loginName: '', password: '', nickname: '', phone: '' })
const loading = ref(false)
const errorText = ref('')

/**
 * ⚠️ 接口契约里**没有**「店家列表」接口（只有 `POST /api/admin/shops`），
 * 所以这份「列表」是**本次会话创建结果的本地记录**，不是服务端回读——
 * 刷新页面就空了。契约若补上列表接口，这里换成 `adminApi.listShops()` 即可。
 */
const created = ref<UserProfile[]>([])

const createdRows = computed(() =>
  created.value.map((u) => ({
    ...u,
    userTypeLabel: dict.label('USER_TYPE', u.userType),
    createdAtText: u.createdAt ?? '—'
  }))
)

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
  nickname: [{ max: 100, message: '昵称最长 100 个字符', trigger: 'blur' }],
  // 手机号只限长度（≤32）且可重复：契约没给格式约束，前端别擅自加严
  phone: [{ max: 32, message: '手机号最长 32 个字符', trigger: 'blur' }]
}

async function onCreate(): Promise<void> {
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
    const profile = await adminApi.createShop({
      loginName: form.loginName.trim(),
      password: form.password,
      nickname: form.nickname.trim() || undefined,
      phone: form.phone.trim() || undefined
    })
    // 把服务端返回的账号记进本次会话列表（含 userType=SHOP），并只清密码方便连续建号
    created.value = [profile, ...created.value]
    form.password = ''
    ElMessage.success(`店家账号「${profile.loginName}」创建成功`)
  } catch (e) {
    // 40300 = 非管理员；40001 = 登录账号已被占用；40000 = 参数不合法（含密码不合策略）
    errorText.value = e instanceof ApiError ? e.message : '创建失败，请稍后再试'
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="wrap">
    <el-alert
      v-if="!isAdmin"
      class="block"
      type="warning"
      :closable="false"
      title="这个页面只有管理员能操作（非管理员调用会返回 40300）"
    />

    <el-card class="block">
      <template #header>
        <div class="title">建店家账号（仅管理员）</div>
      </template>

      <el-form ref="formRef" :model="form" :rules="rules" label-width="90px" @submit.prevent="onCreate">
        <el-form-item label="登录账号" prop="loginName">
          <el-input
            v-model="form.loginName"
            maxlength="64"
            placeholder="登录账号（≤64，全局唯一）"
            :disabled="!isAdmin"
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
            :disabled="!isAdmin"
          />
        </el-form-item>
        <el-form-item label="昵称" prop="nickname">
          <el-input v-model="form.nickname" maxlength="100" placeholder="选填，留空则用登录账号" :disabled="!isAdmin" />
        </el-form-item>
        <el-form-item label="手机号" prop="phone">
          <el-input v-model="form.phone" maxlength="32" placeholder="选填；可重复，不是登录凭据" :disabled="!isAdmin" />
        </el-form-item>

        <el-text size="small" type="info">密码策略：{{ PASSWORD_HINT }}（最终以后端校验为准）。</el-text>

        <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

        <el-form-item>
          <el-button type="primary" :loading="loading" :disabled="!isAdmin" native-type="submit">
            创建店家账号
          </el-button>
        </el-form-item>
      </el-form>
    </el-card>

    <el-card>
      <template #header>
        <div class="title">本次会话创建的店家账号（{{ createdRows.length }}）</div>
      </template>

      <el-table :data="createdRows" border>
        <el-table-column prop="loginName" label="登录账号" min-width="150" />
        <el-table-column prop="nickname" label="昵称" min-width="120" />
        <el-table-column prop="phone" label="手机号" min-width="130" />
        <el-table-column prop="userTypeLabel" label="角色" width="100" />
        <el-table-column prop="createdAtText" label="创建时间" min-width="190" />
        <template #empty>
          <el-empty description="还没有创建记录——上面提交成功后，服务端返回的账号会出现在这里" />
        </template>
      </el-table>

      <el-text size="small" type="info">
        接口契约里没有「店家列表」接口（只有 POST /api/admin/shops），所以这里只记录本次会话创建的结果，不是服务端回读；刷新页面会清空。
      </el-text>
    </el-card>
  </div>
</template>

<style scoped>
.wrap {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.block {
  width: 100%;
}
.title {
  font-weight: 600;
}
.alert {
  margin-bottom: 12px;
}
</style>
