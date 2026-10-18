<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { adminApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { auth } from '../../stores/auth'
import { dict } from '../../stores/dict'
import type { ShopGroupView } from '../../api/types'

/**
 * 管理员 · 店家分组（`docs/接口契约.md` §29.3 / §29.7，批次 22 · D40）。
 *
 * 这一页只管**分组本身的 CRUD**（新建 / 改名 / 启用停用），**不管组里有哪些账号**——
 * 账号与管理员的「改组」在「账号管理」页完成（§29.7：账号管理行内「改组」+ 分组页只管 CRUD，
 * 不复制两套）。
 *
 * 四条口径照抄契约，别在页面上再解释一遍：
 * 1. **只有管理员能进**：路由 `meta.adminOnly` 先挡一道，页面里再兜一道（非管理员 → `40300`）；
 * 2. **组只停用、不物理删除**：停用组仍在列表里（含停用）、仍**占名**（同名校验不区分状态），
 *    只是不能再被选作注册 / 建店家的归属组（§29.2 / §29.3）；
 * 3. **启用 / 停用是幂等的**：重复调用仍 200，所以按钮只是「把状态写到目标值」；
 * 4. **组名唯一**：新建 / 改名同名 → `40924`；名称空 / 超长 → `40000`；组不存在 → `40419`。
 */
const isAdmin = computed(() => auth.isAdmin.value)

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '组名必填，且最长 200 个字符'
    case 40300:
      return '需要管理员账号'
    case 40419:
      return '分组不存在（可能刚被别的管理员处理过），刷新列表再试'
    case 40924:
      return '分组名已被占用（停用组也占名），换一个名字'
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
    case 'ENABLED':
      return 'success'
    case 'DISABLED':
      return 'warning'
    default:
      return 'info'
  }
}

// ---------- 列表与筛选 ----------

const rows = ref<ShopGroupView[]>([])
const loading = ref(false)
const listError = ref('')
const filter = reactive<{ keyword: string }>({ keyword: '' })
/** 正在启用 / 停用的那一行（防连点）。 */
const actingId = ref('')

const rowViews = computed(() =>
  rows.value.map((g) => ({
    ...g,
    statusLabel: dict.label('ENABLE_STATUS', g.status),
    statusTag: statusTagOf(g.status),
    isEnabled: g.status === 'ENABLED'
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
    rows.value = (await adminApi.listGroups({ keyword: filter.keyword.trim() || undefined })) ?? []
  } catch (e) {
    rows.value = []
    listError.value = errText(e)
  } finally {
    loading.value = false
  }
}

function resetFilter(): void {
  filter.keyword = ''
  void load()
}

// ---------- 新建 ----------

const createVisible = ref(false)
const createFormRef = ref<FormInstance>()
const createForm = reactive({ groupName: '' })
const creating = ref(false)
const createError = ref('')

const createRules: FormRules = {
  groupName: [
    { required: true, message: '请填写分组名称', trigger: 'blur' },
    { max: 200, message: '分组名称最长 200 个字符', trigger: 'blur' }
  ]
}

function openCreate(): void {
  createForm.groupName = ''
  createError.value = ''
  createVisible.value = true
}

async function doCreate(): Promise<void> {
  createError.value = ''
  if (!createFormRef.value) {
    return
  }
  const valid = await createFormRef.value.validate().catch(() => false)
  if (!valid) {
    return
  }
  creating.value = true
  try {
    await adminApi.createGroup(createForm.groupName.trim())
    ElMessage.success('分组已创建（默认启用）')
    createVisible.value = false
    await load()
  } catch (e) {
    createError.value = errText(e)
  } finally {
    creating.value = false
  }
}

// ---------- 改名 ----------

const renameVisible = ref(false)
const renameFormRef = ref<FormInstance>()
const renameForm = reactive({ groupId: '', groupName: '' })
const renaming = ref(false)
const renameError = ref('')

const renameRules: FormRules = {
  groupName: [
    { required: true, message: '请填写分组名称', trigger: 'blur' },
    { max: 200, message: '分组名称最长 200 个字符', trigger: 'blur' }
  ]
}

function openRename(row: ShopGroupView): void {
  renameForm.groupId = row.groupId
  renameForm.groupName = row.groupName
  renameError.value = ''
  renameVisible.value = true
}

async function doRename(): Promise<void> {
  renameError.value = ''
  if (!renameFormRef.value) {
    return
  }
  const valid = await renameFormRef.value.validate().catch(() => false)
  if (!valid) {
    return
  }
  renaming.value = true
  try {
    await adminApi.renameGroup(renameForm.groupId, renameForm.groupName.trim())
    ElMessage.success('分组已改名')
    renameVisible.value = false
    await load()
  } catch (e) {
    renameError.value = errText(e)
  } finally {
    renaming.value = false
  }
}

// ---------- 启用 / 停用（幂等）----------

async function toggleGroup(row: ShopGroupView, enable: boolean): Promise<void> {
  if (!enable) {
    try {
      await ElMessageBox.confirm(
        `确定停用分组「${row.groupName}」吗？停用后它不会再出现在注册页 / 建店家的组下拉里，` +
          '但**仍占名**（同名不能再建）、组里已有账号也不受影响；随时可以重新启用。',
        '停用店家分组',
        { type: 'warning', confirmButtonText: '确认停用', cancelButtonText: '取消' }
      )
    } catch {
      return // 用户取消：ElMessageBox 用 reject 表示取消，不是错误
    }
  }

  actingId.value = row.groupId
  listError.value = ''
  try {
    if (enable) {
      await adminApi.enableGroup(row.groupId)
      ElMessage.success(`已启用分组「${row.groupName}」`)
    } else {
      await adminApi.disableGroup(row.groupId)
      ElMessage.success(`已停用分组「${row.groupName}」（仍占名，可随时重新启用）`)
    }
    await load()
  } catch (e) {
    listError.value = errText(e)
    ElMessage.error(listError.value)
  } finally {
    actingId.value = ''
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
      title="只有管理员能进入「店家分组」（非管理员调用会返回 40300）"
    />

    <el-card v-if="isAdmin" class="block">
      <template #header>
        <div class="card-header">
          <span class="title">店家分组（{{ rowViews.length }}）</span>
          <div class="filters">
            <el-input
              v-model="filter.keyword"
              class="keyword"
              placeholder="按分组名搜索"
              clearable
              @keyup.enter="load"
              @clear="load"
            />
            <el-button type="primary" :loading="loading" @click="load">查询</el-button>
            <el-button @click="resetFilter">重置</el-button>
            <el-button type="primary" data-testid="admin-group-create" @click="openCreate">新建分组</el-button>
          </div>
        </div>
      </template>

      <el-alert v-if="listError" :title="listError" type="error" :closable="false" class="alert" />

      <el-table v-loading="loading" :data="rowViews" border data-testid="admin-group-table">
        <el-table-column label="分组名" min-width="220">
          <template #default="{ row }">
            <span data-testid="admin-group-name">{{ row.groupName }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag :type="row.statusTag" data-testid="admin-group-status">{{ row.statusLabel }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="180">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="更新时间" width="180">
          <template #default="{ row }">{{ fmt(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="190" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" data-testid="admin-group-rename" @click="openRename(row)">
              改名
            </el-button>
            <el-button
              v-if="row.isEnabled"
              link
              type="danger"
              data-testid="admin-group-toggle"
              :loading="actingId === row.groupId"
              @click="toggleGroup(row, false)"
            >
              停用
            </el-button>
            <el-button
              v-else
              link
              type="success"
              data-testid="admin-group-toggle"
              :loading="actingId === row.groupId"
              @click="toggleGroup(row, true)"
            >
              启用
            </el-button>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty :description="listError ? '加载失败，点上面的「查询」重试' : '还没有店家分组，点右上角「新建分组」'" />
        </template>
      </el-table>

      <el-text size="small" type="info" class="note">
        组只**停用**、不物理删除：停用组仍占名，但不会再出现在注册页 / 建店家的组下拉里，组里已有账号也不受影响。
        改组在「账号管理」页做；玩家不能自行改组。
      </el-text>
    </el-card>

    <!-- 新建分组 -->
    <el-dialog v-model="createVisible" title="新建分组" width="520px">
      <el-form ref="createFormRef" :model="createForm" :rules="createRules" label-width="90px" @submit.prevent="doCreate">
        <el-form-item label="分组名" prop="groupName">
          <el-input
            v-model="createForm.groupName"
            maxlength="200"
            show-word-limit
            placeholder="必填，≤ 200 字；同名会返回 40924"
            data-testid="admin-group-name-input"
          />
        </el-form-item>
      </el-form>
      <el-alert v-if="createError" :title="createError" type="error" :closable="false" class="alert" />
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="creating"
          data-testid="admin-group-create-submit"
          @click="doCreate"
        >
          创建
        </el-button>
      </template>
    </el-dialog>

    <!-- 改名 -->
    <el-dialog v-model="renameVisible" title="修改分组名" width="520px">
      <el-form ref="renameFormRef" :model="renameForm" :rules="renameRules" label-width="90px" @submit.prevent="doRename">
        <el-form-item label="分组名" prop="groupName">
          <el-input
            v-model="renameForm.groupName"
            maxlength="200"
            show-word-limit
            placeholder="必填，≤ 200 字；同名会返回 40924"
            data-testid="admin-group-rename-input"
          />
        </el-form-item>
      </el-form>
      <el-alert v-if="renameError" :title="renameError" type="error" :closable="false" class="alert" />
      <template #footer>
        <el-button @click="renameVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="renaming"
          data-testid="admin-group-rename-submit"
          @click="doRename"
        >
          保存
        </el-button>
      </template>
    </el-dialog>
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
