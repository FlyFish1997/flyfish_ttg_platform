<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { auth } from '../../stores/auth'
import { ApiError } from '../../api/client'

/**
 * 登录。**这是骨架里唯一由 Lead 写全的页面**——因为「能登进去」是其余所有页面的前提，
 * 也是真浏览器冒烟测试的入口；注册 / 管理员建店家归 fe-auth。
 */
const route = useRoute()
const router = useRouter()

const form = reactive({ loginName: '', password: '' })
const loading = ref(false)
const errorText = ref('')

async function onSubmit(): Promise<void> {
  errorText.value = ''
  loading.value = true
  try {
    await auth.login(form.loginName.trim(), form.password)
    ElMessage.success('登录成功')
    // 默认回「首页」而不是写死 `/scenarios`：`/` 由 router 按角色分流
    // （玩家 → 我的角色卡、店家 → 剧本），否则玩家登录要多被守卫挡一跳（权限分离）。
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : '/'
    await router.push(redirect)
  } catch (e) {
    // 后端的「账号不存在」与「密码错误」返回**同一个** code（防账号枚举），照原样显示
    errorText.value = e instanceof ApiError ? e.message : '登录失败，请稍后再试'
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="page">
    <el-card class="card">
      <template #header>
        <div class="title">flyfish_ttg_platform · 登录</div>
      </template>

      <el-form label-width="80px" @submit.prevent="onSubmit">
        <el-form-item label="登录账号">
          <el-input v-model="form.loginName" placeholder="登录账号" autocomplete="username" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            placeholder="密码"
            autocomplete="current-password"
            @keyup.enter="onSubmit"
          />
        </el-form-item>

        <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

        <el-form-item>
          <el-button type="primary" :loading="loading" native-type="submit">登录</el-button>
          <el-button link type="primary" @click="router.push('/register')">没有账号？注册玩家账号</el-button>
        </el-form-item>
      </el-form>

      <el-text size="small" type="info">
        店家账号不能自行注册——由管理员创建（当前已有预设管理员账号，见 docs/部署与启动.md）。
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
  background: var(--el-fill-color-light);
}
.card {
  width: 460px;
}
.title {
  font-weight: 600;
}
.alert {
  margin-bottom: 12px;
}
</style>
