<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { adminApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { auth } from '../../stores/auth'
import { dict } from '../../stores/dict'
import CopyableIdText from '../../components/common/CopyableIdText.vue'
import type { UserProfile } from '../../api/types'

/**
 * 管理员 · 账号管理（`docs/接口契约.md` §12.1）。
 *
 * 这页做三件事：**建店家账号**（Q-48，原来这页只有这一件）、**查看 / 筛选店家与玩家**、
 * **对店家启用 / 禁用**。四条口径照抄后端，别在前端抄成另一个版本：
 * 1. 列表**不含管理员**（管理员之间互不管，避免一条误操作把系统锁死）；按 id 查管理员也当 `40400`；
 * 2. **玩家只读**：行上不给启用 / 禁用按钮；硬调接口 → `40305`；
 * 3. **禁用 = 踢下线**：后端同时 `token_version + 1`，他手里已签发的令牌**立刻失效**（不是"下次登录生效"）；
 * 4. 非管理员调用 → `40300`（路由 `meta.adminOnly` 先挡一道，页面里再兜一道）。
 * 5. **32 位 `user_id` 展示（批次 21 · §28.4 / D36）**：昵称下方灰色小字显示响应里的 `userId`、
 *    点击可复制；**不拿登录名 / 昵称替代**。
 *
 * 路由仍是 `/admin/shops`（另有别名 `/admin/users`）——`router/index.ts` 里写了为什么不能只留新路径。
 */
const PASSWORD_RE = /^(?=.*[A-Za-z])(?=.*\d)[A-Za-z\d]{9,13}$/
const PASSWORD_HINT = '9~13 位，必须同时包含英文字母和数字，不得含特殊字符'

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'
/** 类型筛选的取值：`''` = 全部（不传 `userType`）。**没有 ADMIN**——契约 §12.1 只允许 SHOP / PLAYER。 */
type TypeFilter = '' | 'SHOP' | 'PLAYER'

const isAdmin = computed(() => auth.isAdmin.value)

// ---------- 错误文案（照 ScenarioListView：后端的 message 已是人话，前端只补「这一码该怎么办」）----------

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '参数不合法：类型只能是 SHOP / PLAYER；密码要 9~13 位且字母+数字'
    case 40001:
      return '登录账号已被占用，换一个'
    case 40300:
      return '需要管理员账号'
    case 40305:
      return '玩家账号只能查看，不能启用 / 禁用'
    case 40400:
      return '账号不存在（管理员账号不在管理范围内，也按不存在处理）'
    default:
      return ''
  }
}

function errText(e: unknown): string {
  if (e instanceof ApiError) {
    const hint = hintOf(e.code)
    return `${e.message}（错误码 ${e.code}）${hint ? '，' + hint : ''}`
  }
  return e instanceof Error ? e.message : '操作失败，请稍后再试'
}

function fmt(v: string | null | undefined): string {
  return v ? new Date(v).toLocaleString() : '—'
}

function statusTagOf(status: string | null): TagType {
  switch (status) {
    case 'ACTIVE':
      return 'success'
    case 'DISABLED':
      return 'warning'
    case 'CLOSED':
      return 'info'
    default:
      // 未知码值（字典没加载 / 后端将来加新状态）→ 中性色；文案由 dict.label 退化成码值原文
      return 'info'
  }
}

// ---------- 列表与筛选 ----------

const rows = ref<UserProfile[]>([])
const loading = ref(false)
const listError = ref('')
const filter = reactive<{ userType: TypeFilter; keyword: string }>({ userType: '', keyword: '' })
/** 正在启用 / 禁用的那一行（防连点）。 */
const actingId = ref('')

/** 筛选下拉只给 SHOP / PLAYER；中文一律走字典（约定 6：枚举文案不写死）。 */
const typeOptions = computed(() =>
  (['SHOP', 'PLAYER'] as Exclude<TypeFilter, ''>[]).map((code) => ({
    value: code,
    label: dict.label('USER_TYPE', code)
  }))
)

/** 表格行的展示字段在脚本里算好：模板里不必层层判空，也不硬编码中文。 */
const rowViews = computed(() =>
  rows.value.map((u) => ({
    ...u,
    userTypeLabel: dict.label('USER_TYPE', u.userType),
    statusLabel: dict.label('USER_STATUS', u.status),
    statusTag: statusTagOf(u.status),
    /** 只有店家能启停；**玩家行连按钮都不给**（管理员对玩家只读）。 */
    canToggle: u.userType === 'SHOP',
    isActive: u.status === 'ACTIVE'
  }))
)

async function load(): Promise<void> {
  if (!isAdmin.value) {
    // 非管理员不白跑一次必然 40300 的请求（路由守卫本来就会先拦下）
    rows.value = []
    return
  }
  loading.value = true
  listError.value = ''
  try {
    rows.value =
      (await adminApi.listUsers({ userType: filter.userType || undefined, keyword: filter.keyword })) ?? []
  } catch (e) {
    rows.value = []
    listError.value = errText(e)
  } finally {
    loading.value = false
  }
}

function resetFilter(): void {
  filter.userType = ''
  filter.keyword = ''
  void load()
}

// ---------- 详情（只读抽屉）----------

const detailVisible = ref(false)
const detail = ref<UserProfile | null>(null)
const detailLoading = ref(false)
const detailError = ref('')

/** 详情同样在脚本里摊平成「标签 / 值」，模板里就不碰可空字段。 */
const detailRows = computed<{ label: string; value: string }[]>(() => {
  const u = detail.value
  if (!u) {
    return []
  }
  return [
    { label: '登录名', value: u.loginName },
    { label: '昵称', value: u.nickname ?? '—' },
    { label: '类型', value: dict.label('USER_TYPE', u.userType) },
    { label: '状态', value: dict.label('USER_STATUS', u.status) },
    { label: '手机号', value: u.phone ?? '—' },
    { label: '性别', value: dict.label('GENDER', u.gender) || '—' },
    { label: '简介', value: u.intro ?? '—' },
    { label: '头像地址', value: u.avatarUrl ?? '—' },
    { label: '最后登录', value: fmt(u.lastLoginAt) },
    { label: '创建时间', value: fmt(u.createdAt) },
    { label: '用户ID', value: u.userId }
  ]
})

async function openDetail(row: UserProfile): Promise<void> {
  detailVisible.value = true
  detail.value = null
  detailError.value = ''
  detailLoading.value = true
  try {
    // 不拿列表行直接当详情：详情按 id 现查（也顺带验了 40400——账号已被删、或目标是管理员）
    detail.value = await adminApi.getUser(row.userId)
  } catch (e) {
    detailError.value = errText(e)
  } finally {
    detailLoading.value = false
  }
}

// ---------- 启用 / 禁用（只对店家）----------

async function toggleStatus(row: UserProfile, enable: boolean): Promise<void> {
  const who = `${row.nickname ?? row.loginName}（${row.loginName}）`
  const question = enable
    ? `确定启用「${who}」吗？启用后他可以重新登录。`
    : `确定禁用「${who}」吗？禁用后他立刻无法登录，并且他手里已签发的登录令牌会立即失效（被踢下线）——他正在进行的操作会马上报「未登录」。`
  try {
    await ElMessageBox.confirm(question, enable ? '启用店家账号' : '禁用店家账号', {
      type: enable ? 'info' : 'warning',
      confirmButtonText: enable ? '确认启用' : '确认禁用',
      cancelButtonText: '取消'
    })
  } catch {
    return // 用户取消：ElMessageBox 用 reject 表示取消，不是错误
  }

  actingId.value = row.userId
  listError.value = ''
  try {
    if (enable) {
      await adminApi.enableUser(row.userId)
      ElMessage.success(`已启用「${who}」`)
    } else {
      await adminApi.disableUser(row.userId)
      ElMessage.success(`已禁用「${who}」，他手里的登录令牌已失效（被踢下线）`)
    }
    await load()
  } catch (e) {
    // 40305 = 玩家只读（正常路径点不到，防并发 / 手工调用）；40300 = 不是管理员；40400 = 账号没了
    listError.value = errText(e)
    ElMessage.error(listError.value)
  } finally {
    actingId.value = ''
  }
}

// ---------- 建店家账号（Q-48：店家不能自行注册）----------

const formRef = ref<FormInstance>()
const form = reactive({ loginName: '', password: '', nickname: '', phone: '' })
const creating = ref(false)
const createError = ref('')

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
  createError.value = ''
  if (!formRef.value) {
    return
  }
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) {
    return
  }

  creating.value = true
  try {
    const profile = await adminApi.createShop({
      loginName: form.loginName.trim(),
      password: form.password,
      nickname: form.nickname.trim() || undefined,
      phone: form.phone.trim() || undefined
    })
    form.password = ''
    ElMessage.success(`店家账号「${profile.loginName}」创建成功`)
    // 建完把筛选切到「店家」并清掉关键字，保证刚建的这条**一定出现在列表里**：
    // 用户当前若筛的是「玩家」，不切就会看不到新账号，以为没建成。
    filter.userType = 'SHOP'
    filter.keyword = ''
    await load()
  } catch (e) {
    // 40001 = 登录账号已被占用；40000 = 参数不合法（含密码不合策略）
    createError.value = errText(e)
  } finally {
    creating.value = false
  }
}

onMounted(() => {
  void dict.load()
  void load()
})
</script>

<template>
  <div class="wrap">
    <el-alert
      v-if="!isAdmin"
      class="block"
      type="warning"
      :closable="false"
      title="只有管理员能进入账号管理（非管理员调用会返回 40300）"
    />

    <!-- 1. 建店家账号（Q-48：店家不能自行注册，只能由管理员创建） -->
    <el-card v-if="isAdmin" class="block">
      <template #header>
        <div class="title">创建店家账号</div>
      </template>

      <el-form ref="formRef" :model="form" :rules="rules" label-width="90px" @submit.prevent="onCreate">
        <el-form-item label="登录账号" prop="loginName">
          <el-input v-model="form.loginName" maxlength="64" placeholder="登录账号（≤64，全局唯一）" />
        </el-form-item>
        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            maxlength="13"
            placeholder="密码"
            autocomplete="new-password"
          />
        </el-form-item>
        <el-form-item label="昵称" prop="nickname">
          <el-input v-model="form.nickname" maxlength="100" placeholder="选填，留空则用登录账号" />
        </el-form-item>
        <el-form-item label="手机号" prop="phone">
          <el-input v-model="form.phone" maxlength="32" placeholder="选填；可重复，不是登录凭据" />
        </el-form-item>

        <el-text size="small" type="info">密码策略：{{ PASSWORD_HINT }}（最终以后端校验为准）。</el-text>

        <el-alert v-if="createError" :title="createError" type="error" :closable="false" class="alert" />

        <el-form-item>
          <el-button type="primary" :loading="creating" native-type="submit">创建店家账号</el-button>
        </el-form-item>
      </el-form>
    </el-card>

    <!-- 2. 账号列表：店家 + 玩家（不含管理员）；只有店家能启停 -->
    <el-card v-if="isAdmin" class="block">
      <template #header>
        <div class="card-header">
          <span class="title">账号列表（{{ rowViews.length }}）</span>
          <div class="filters">
            <el-select v-model="filter.userType" class="type-select" placeholder="全部类型" @change="load">
              <el-option label="全部类型" value="" />
              <el-option v-for="o in typeOptions" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-input
              v-model="filter.keyword"
              class="keyword"
              placeholder="按登录名 / 昵称搜索"
              clearable
              @keyup.enter="load"
              @clear="load"
            />
            <el-button type="primary" :loading="loading" @click="load">查询</el-button>
            <el-button @click="resetFilter">重置</el-button>
          </div>
        </div>
      </template>

      <el-alert v-if="listError" :title="listError" type="error" :closable="false" class="alert" />

      <el-table v-loading="loading" :data="rowViews" border>
        <el-table-column label="登录名" min-width="150">
          <template #default="{ row }">
            <el-link type="primary" @click="openDetail(row)">{{ row.loginName }}</el-link>
          </template>
        </el-table-column>
        <el-table-column label="昵称" min-width="160">
          <template #default="{ row }">
            <div class="name-cell">
              <span>{{ row.nickname ?? '—' }}</span>
              <!-- D36（§28.4）：昵称下方灰色小字 user_id（32 位主键），点击复制；取响应里的 userId。 -->
              <CopyableIdText :value="row.userId" testid="admin-shop-user-id" name="用户ID" />
            </div>
          </template>
        </el-table-column>
        <el-table-column label="类型" width="100">
          <template #default="{ row }">
            <el-tag type="info">{{ row.userTypeLabel }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="row.statusTag">{{ row.statusLabel }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="手机号" min-width="130">
          <template #default="{ row }">{{ row.phone ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="最后登录" width="180">
          <template #default="{ row }">{{ fmt(row.lastLoginAt) }}</template>
        </el-table-column>
        <el-table-column label="创建时间" width="180">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="200" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row)">详情</el-button>
            <template v-if="row.canToggle">
              <el-button
                v-if="!row.isActive"
                link
                type="success"
                :loading="actingId === row.userId"
                @click="toggleStatus(row, true)"
              >
                启用
              </el-button>
              <el-button
                v-else
                link
                type="danger"
                :loading="actingId === row.userId"
                @click="toggleStatus(row, false)"
              >
                禁用
              </el-button>
            </template>
            <!-- 玩家行**不给**启用 / 禁用按钮：管理员对玩家只读（硬调接口会得 40305） -->
            <el-text v-else size="small" type="info">只读</el-text>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty :description="listError ? '加载失败，点上面的「查询」重试' : '没有符合条件的账号'" />
        </template>
      </el-table>

      <el-text size="small" type="info" class="note">
        列表只含店家与玩家、不含管理员（管理员之间互不管）；玩家账号只读，不能启用 / 禁用。禁用店家会让他手里的登录令牌立即失效（被踢下线）。
      </el-text>
    </el-card>

    <!-- 3. 账号详情（只读抽屉） -->
    <el-drawer v-model="detailVisible" title="账号详情（只读）" size="440px">
      <el-alert v-if="detailError" :title="detailError" type="error" :closable="false" class="alert" />
      <el-skeleton v-if="detailLoading" :rows="6" animated />
      <el-descriptions v-else-if="detailRows.length > 0" :column="1" border>
        <el-descriptions-item v-for="d in detailRows" :key="d.label" :label="d.label">
          {{ d.value }}
        </el-descriptions-item>
      </el-descriptions>
      <el-empty v-else-if="!detailError" description="没有取到账号详情" />
    </el-drawer>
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
.name-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.filters {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.type-select {
  width: 140px;
}
.keyword {
  width: 220px;
}
.alert {
  margin-bottom: 12px;
}
.note {
  display: block;
  margin-top: 8px;
}
</style>
