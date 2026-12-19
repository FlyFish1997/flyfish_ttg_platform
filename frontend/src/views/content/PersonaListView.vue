<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ApiError } from '../../api/client'
import { personaApi, worldviewApi } from '../../api/endpoints'
import type { PersonaView, WorldviewView } from '../../api/types'
import { dict } from '../../stores/dict'
import { auth } from '../../stores/auth'
import { aiCenterConfig } from '../../stores/aiCenterConfig'
import CopyableIdText from '../../components/common/CopyableIdText.vue'

/**
 * 内容创作 · 人格（本地人格配置的完整 CRUD / 搜索 / 启停 / 软删除）。
 *
 * - 列表只显示当前账号自己创建、未删除的人格；管理员在人格模块不跨用户管理；
 * - 「删除」是软删除（后端置 DELETED 留痕），确认后列表与详情都不再可见；
 * - 与角色卡的「AI 人格绑定」是两回事：那里仍填外部 AI 中心人格 ID，互不覆盖。
 */
type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

interface PersonaForm {
  personaName: string
  worldviewId: string
  title: string
  description: string
  systemPrompt: string
  tags: string
}

function emptyForm(): PersonaForm {
  return { personaName: '', worldviewId: '', title: '', description: '', systemPrompt: '', tags: '' }
}

const router = useRouter()
const rows = ref<PersonaView[]>([])
/** 当前用户可见的 PRD 世界观（自己创建的 ∪ 有效授权给我的），用于表单下拉与判断所属世界观是否已同步。 */
const worldviewOptions = ref<WorldviewView[]>([])
const loading = ref(false)
const acting = ref(false)
/** 正在同步到 AI 中心的人格 ID；空串 = 当前没有同步进行中。 */
const syncingId = ref('')
const errorText = ref('')
const keyword = ref('')
const statusFilter = ref('')

const createVisible = ref(false)
const createForm = reactive<PersonaForm>(emptyForm())
const createError = ref('')

const editVisible = ref(false)
const editId = ref('')
const editForm = reactive<PersonaForm>(emptyForm())
const editError = ref('')

const viewVisible = ref(false)
const viewRow = ref<PersonaView | null>(null)

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '字段不合法：人格名称必填且 ≤ 200 字；身份 ≤ 200 字；简介 ≤ 4000 字；提示词 ≤ 20000 字；标签 ≤ 1000 字'
    case 40300:
      return '需要店家（或管理员）账号才能使用人格功能'
    case 40302:
      return '只有人格的创建者本人可以查看、编辑、启停或删除'
    case 40425:
      return '所属世界观不存在或当前账号不可见；只能挂靠自己的或有效授权给自己的世界观'
    case 40435:
      return '人格不存在或已被删除，请刷新列表'
    default:
      return ''
  }
}

function syncErrText(e: unknown): string {
  if (e instanceof ApiError && e.code === 40000
      && (e.message.includes('AI 中心') || e.message.includes('世界观'))) {
    return `${e.message}（错误码 ${e.code}）`
  }
  return errText(e)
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

function statusLabel(status: string | null | undefined): string {
  return dict.label('PERSONA_STATUS', status)
}

function statusTag(status: string | null | undefined): TagType {
  return status === 'ENABLED' ? 'success' : 'info'
}

function isEnabled(row: PersonaView): boolean {
  return row.status === 'ENABLED'
}

function tagsOf(row: PersonaView): string[] {
  return (row.tags ?? '')
    .split(',')
    .map((t) => t.trim())
    .filter((t) => t.length > 0)
}

function validateForm(form: PersonaForm): string {
  const name = form.personaName.trim()
  if (!name) {
    return '请填写人格名称'
  }
  if (!form.worldviewId.trim()) {
    return '请选择所属世界观'
  }
  if (name.length > 200) {
    return '人格名称最长 200 字'
  }
  if (form.title.length > 200) {
    return '身份 / 定位最长 200 字'
  }
  if (form.description.length > 4000) {
    return '人格简介最长 4000 字'
  }
  if (form.systemPrompt.length > 20000) {
    return '系统提示词最长 20000 字'
  }
  if (form.tags.length > 1000) {
    return '标签最长 1000 字'
  }
  return ''
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  if (auth.isShop.value) {
    void aiCenterConfig.refresh()
  }
  try {
    const [personas, mine, shared] = await Promise.all([personaApi.list({
      keyword: keyword.value.trim(),
      status: statusFilter.value
    }), worldviewApi.listMine(), worldviewApi.listShared()])
    rows.value = personas ?? []
    const byId = new Map<string, WorldviewView>()
    for (const w of [...(mine ?? []), ...(shared ?? [])]) {
      byId.set(w.worldviewId, w)
    }
    worldviewOptions.value = [...byId.values()]
  } catch (e) {
    rows.value = []
    worldviewOptions.value = []
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

function doSearch(): void {
  void load()
}

function resetSearch(): void {
  keyword.value = ''
  statusFilter.value = ''
  void load()
}

function openCreate(): void {
  Object.assign(createForm, emptyForm())
  createForm.worldviewId = worldviewOptions.value.length === 1 ? worldviewOptions.value[0].worldviewId : ''
  createError.value = ''
  createVisible.value = true
}

async function doCreate(): Promise<void> {
  createError.value = validateForm(createForm)
  if (createError.value) {
    return
  }
  acting.value = true
  try {
    await personaApi.create({
      personaName: createForm.personaName.trim(),
      worldviewId: createForm.worldviewId.trim(),
      title: createForm.title,
      description: createForm.description,
      systemPrompt: createForm.systemPrompt,
      tags: createForm.tags
    })
    ElMessage.success('人格已创建（初始为启用）')
    createVisible.value = false
    Object.assign(createForm, emptyForm())
    await load()
  } catch (e) {
    createError.value = errText(e)
  } finally {
    acting.value = false
  }
}

function openEdit(row: PersonaView): void {
  editId.value = row.personaId
  editForm.personaName = row.personaName
  editForm.worldviewId = row.worldviewId
  editForm.title = row.title ?? ''
  editForm.description = row.description ?? ''
  editForm.systemPrompt = row.systemPrompt ?? ''
  editForm.tags = row.tags ?? ''
  editError.value = ''
  editVisible.value = true
}

async function doEdit(): Promise<void> {
  editError.value = validateForm(editForm)
  if (editError.value) {
    return
  }
  acting.value = true
  try {
    await personaApi.update(editId.value, {
      personaName: editForm.personaName.trim(),
      worldviewId: editForm.worldviewId.trim(),
      title: editForm.title,
      description: editForm.description,
      systemPrompt: editForm.systemPrompt,
      tags: editForm.tags
    })
    ElMessage.success('人格已保存')
    editVisible.value = false
    await load()
  } catch (e) {
    editError.value = errText(e)
  } finally {
    acting.value = false
  }
}

async function toggle(row: PersonaView): Promise<void> {
  const enabled = isEnabled(row)
  if (enabled) {
    try {
      await ElMessageBox.confirm(`确定停用「${row.personaName}」吗？停用后仍可编辑，也可以随时重新启用。`, '停用人格', {
        type: 'warning',
        confirmButtonText: '停用',
        cancelButtonText: '取消'
      })
    } catch {
      return
    }
  }
  acting.value = true
  errorText.value = ''
  try {
    if (enabled) {
      await personaApi.disable(row.personaId)
      ElMessage.success('已停用')
    } else {
      await personaApi.enable(row.personaId)
      ElMessage.success('已启用')
    }
    await load()
  } catch (e) {
    errorText.value = errText(e)
    ElMessage.error(errorText.value)
  } finally {
    acting.value = false
  }
}

async function remove(row: PersonaView): Promise<void> {
  try {
    await ElMessageBox.confirm(
      `确定删除人格「${row.personaName}」吗？删除后它不再出现在你的列表里，详情、编辑与启停也不可再用（留痕不物理删行）。`,
      '删除人格',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    await personaApi.remove(row.personaId)
    ElMessage.success('人格已删除')
    if (viewRow.value?.personaId === row.personaId) {
      viewVisible.value = false
    }
    await load()
  } catch (e) {
    errorText.value = errText(e)
    ElMessage.error(errorText.value)
  } finally {
    acting.value = false
  }
}

function openView(row: PersonaView): void {
  viewRow.value = row
  viewVisible.value = true
}

function worldviewOf(row: PersonaView): WorldviewView | undefined {
  return worldviewOptions.value.find((w) => w.worldviewId === row.worldviewId)
}

function isRowWorldviewSynced(row: PersonaView): boolean {
  const worldview = worldviewOf(row)
  return !!(worldview && worldview.aiCenterWorldviewId)
}

function canSyncRow(row: PersonaView): boolean {
  return auth.isShop.value && aiCenterConfig.state.view.configured && isRowWorldviewSynced(row)
    && !acting.value && (syncingId.value === '' || syncingId.value === row.personaId)
}

function syncDisabledHint(row: PersonaView): string {
  if (!auth.isShop.value) {
    return ''
  }
  if (aiCenterConfig.state.loading) {
    return '正在读取平台 AI 中心配置…'
  }
  if (!aiCenterConfig.state.view.configured) {
    return '平台尚未配置 AI 中心连接：请联系任一管理员在「运营管理 → AI中心配置」完成平台级配置'
  }
  if (!worldviewOf(row)) {
    return '所属世界观尚未加载或不可见，请刷新后重试'
  }
  if (!isRowWorldviewSynced(row)) {
    return '所属世界观尚未同步到 AI 中心：请先到「世界观」页同步该世界观，再回来同步人格'
  }
  return '同步到平台级 AI 中心连接：首次创建；已有 AI 中心人格 ID 时按该 ID 更新'
}

function applySyncedView(updated: PersonaView): void {
  const index = rows.value.findIndex((r) => r.personaId === updated.personaId)
  if (index >= 0) {
    rows.value[index] = updated
  }
  if (viewRow.value?.personaId === updated.personaId) {
    viewRow.value = updated
  }
}

async function syncToAiCenter(row: PersonaView): Promise<void> {
  if (!canSyncRow(row)) {
    return
  }
  syncingId.value = row.personaId
  errorText.value = ''
  try {
    const updated = await personaApi.syncAiCenter(row.personaId)
    applySyncedView(updated)
    ElMessage.success(updated.aiCenterPersonaId
      ? `已同步到 AI 中心（人格 ID：${updated.aiCenterPersonaId}）`
      : '已同步到 AI 中心')
  } catch (e) {
    errorText.value = syncErrText(e)
    ElMessage.error(errorText.value)
  } finally {
    syncingId.value = ''
  }
}

function goAiCenterConfig(): void {
  void router.push('/admin/ai-center-config')
}

function goWorldviews(): void {
  void router.push('/worldviews')
}

onMounted(() => {
  void dict.load()
  void load()
})
</script>

<template>
  <el-card data-testid="persona-page">
    <template #header>
      <div class="card-header">
        <span>人格</span>
        <div class="actions">
          <el-button :loading="loading" data-testid="persona-refresh" @click="load">刷新</el-button>
          <el-button type="primary" data-testid="persona-create-btn" @click="openCreate">新建人格</el-button>
        </div>
      </div>
    </template>

    <el-alert
      type="info"
      :closable="false"
      class="alert"
      title="人格是内容创作里的本地 AI 人格配置（必须挂靠一个当前账号可见的 PRD 世界观，含名称、身份、简介、系统提示词、标签）。列表只显示你自己创建的人格，只有创建者本人可查看、编辑、启停、删除；平台 AI 中心连接配置齐全且所属世界观已同步后，创建者本人可把自己的世界观 / 人格同步到 AI 中心（管理员也可同步任意世界观 / 人格）。角色卡上的「AI 人格绑定」仍填外部 AI 中心人格 ID，两者互不影响。"
    />
    <el-alert v-if="auth.isShop.value" type="info" :closable="false" class="alert" data-testid="persona-ai-config-tip">
      <template #title>
        <span v-if="aiCenterConfig.state.loading">正在读取平台 AI 中心配置…</span>
        <span v-else-if="!aiCenterConfig.state.view.configured">
          <template v-if="auth.isAdmin.value">
            平台尚未配置 AI 中心连接：请先到
            <el-link type="primary" data-testid="persona-go-ai-config" @click="goAiCenterConfig">运营管理 → AI中心配置</el-link>
            完成平台级配置（所有管理员与店家共用）。
          </template>
          <template v-else>
            平台尚未配置 AI 中心连接：请联系任一管理员在「运营管理 → AI中心配置」完成平台级配置；配置后返回本页即可同步。
          </template>
        </span>
        <span v-else>
          平台已配置 AI 中心连接，所有管理员与店家同步共用；「同步到 AI 中心」要求人格所属世界观已先同步：请到
          <el-link type="primary" data-testid="persona-go-worldviews" @click="goWorldviews">内容创作 → 世界观</el-link>
          完成世界观同步，再回到本页同步人格；已同步过的人格会按已保存的 AI 中心人格 ID 更新。
        </span>
      </template>
    </el-alert>
    <el-alert v-if="errorText" data-testid="persona-error" :title="errorText" type="error" :closable="false" class="alert" />

    <form class="search-form" role="search" aria-label="搜索人格" @submit.prevent="doSearch">
      <el-input
        v-model="keyword"
        name="keyword"
        clearable
        maxlength="200"
        autocapitalize="none"
        spellcheck="false"
        placeholder="搜索名称 / 身份 / 标签 / 简介 / 提示词（空格分隔多词为 AND）"
        data-testid="persona-search-keyword"
      />
      <el-select v-model="statusFilter" name="status" placeholder="全部状态" clearable class="status-select" data-testid="persona-search-status">
        <el-option label="全部状态" value="" />
        <el-option label="启用" value="ENABLED" />
        <el-option label="停用" value="DISABLED" />
      </el-select>
      <el-button type="primary" native-type="submit" :loading="loading" data-testid="persona-search-submit">查询</el-button>
      <el-button native-type="button" @click="resetSearch">重置</el-button>
    </form>

    <el-table v-loading="loading || acting" :data="rows" border data-testid="persona-table">
      <el-table-column label="人格名称" min-width="180">
        <template #default="{ row }">
          <el-link type="primary" data-testid="persona-name-link" @click="openView(row)">{{ row.personaName }}</el-link>
        </template>
      </el-table-column>
      <el-table-column label="人格ID" min-width="290">
        <template #default="{ row }">
          <CopyableIdText :value="row.personaId" testid="persona-row-id" name="人格ID" />
        </template>
      </el-table-column>
      <el-table-column label="身份 / 定位" min-width="140">
        <template #default="{ row }">{{ row.title || '—' }}</template>
      </el-table-column>
      <el-table-column label="标签" min-width="180">
        <template #default="{ row }">
          <template v-if="tagsOf(row).length">
            <el-tag v-for="tag in tagsOf(row)" :key="tag" size="small" effect="plain" class="tag-item">{{ tag }}</el-tag>
          </template>
          <span v-else>—</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="96">
        <template #default="{ row }">
          <el-tag size="small" :type="statusTag(row.status)" data-testid="persona-row-status">
            {{ statusLabel(row.status) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="所属世界观" min-width="180">
        <template #default="{ row }">
          <span data-testid="persona-row-worldview">{{ row.worldviewName || '—' }}</span>
        </template>
      </el-table-column>
      <el-table-column label="AI 中心同步" width="270">
        <template #default="{ row }">
          <el-tag
            size="small"
            :type="row.aiCenterPersonaId ? 'success' : 'info'"
            data-testid="persona-row-ai-status"
          >
            {{ row.aiCenterPersonaId ? '已同步' : '未同步' }}
          </el-tag>
          <div v-if="row.aiCenterPersonaId" class="ai-persona-id-row">
            <CopyableIdText :value="row.aiCenterPersonaId" testid="persona-row-ai-id" name="AI 中心人格ID" />
          </div>
        </template>
      </el-table-column>
      <el-table-column label="简介" min-width="220" show-overflow-tooltip>
        <template #default="{ row }">{{ row.description || '—' }}</template>
      </el-table-column>
      <el-table-column label="更新时间" width="180">
        <template #default="{ row }">{{ fmt(row.updatedAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" :width="auth.isShop.value ? 430 : 250" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" data-testid="persona-view" @click="openView(row)">查看</el-button>
          <el-button link type="primary" data-testid="persona-edit" @click="openEdit(row)">编辑</el-button>
          <el-button
            link
            :type="isEnabled(row) ? 'warning' : 'success'"
            data-testid="persona-toggle"
            @click="toggle(row)"
          >
            {{ isEnabled(row) ? '停用' : '启用' }}
          </el-button>
          <el-button
            v-if="auth.isShop.value"
            link
            type="success"
            data-testid="persona-sync-ai"
            :loading="syncingId === row.personaId"
            :disabled="!canSyncRow(row)"
            :title="syncDisabledHint(row)"
            @click="syncToAiCenter(row)"
          >
            同步到 AI 中心
          </el-button>
          <el-button link type="danger" data-testid="persona-delete" @click="remove(row)">删除</el-button>
        </template>
      </el-table-column>
      <template #empty>
        <el-empty description="还没有符合条件的人格。点右上角「新建人格」创建第一份人格配置。" />
      </template>
    </el-table>

    <!-- 新建 -->
    <el-dialog v-model="createVisible" title="新建人格" width="760px">
      <el-form label-width="110px">
        <el-form-item label="人格名称" required>
          <el-input v-model="createForm.personaName" maxlength="200" show-word-limit placeholder="必填，≤ 200 字" data-testid="persona-create-name" />
        </el-form-item>
        <el-form-item label="所属世界观" required>
          <el-select
            v-model="createForm.worldviewId"
            filterable
            placeholder="请选择所属世界观"
            class="worldview-select"
            data-testid="persona-create-worldview"
          >
            <el-option
              v-for="w in worldviewOptions"
              :key="w.worldviewId"
              :label="w.worldviewTitle + (w.status === 'DISABLED' ? '（已停用）' : '')"
              :value="w.worldviewId"
            />
          </el-select>
          <el-text v-if="!worldviewOptions.length" size="small" type="warning">
            还没有可用世界观，请先到「内容创作 → 世界观」新建或获取授权。
          </el-text>
          <el-text v-else size="small" type="info">只列出当前账号可见的世界观（自己创建的或别人有效授权给你的）。</el-text>
        </el-form-item>
        <el-form-item label="身份 / 定位">
          <el-input v-model="createForm.title" maxlength="200" show-word-limit placeholder="可选，如「守门人」「冷静的向导」" data-testid="persona-create-title" />
        </el-form-item>
        <el-form-item label="标签">
          <el-input v-model="createForm.tags" maxlength="1000" placeholder="可选，英文或中文逗号分隔，例：守门人,冷静" data-testid="persona-create-tags" />
        </el-form-item>
        <el-form-item label="人格简介">
          <el-input
            v-model="createForm.description"
            type="textarea"
            :rows="3"
            maxlength="4000"
            show-word-limit
            placeholder="可选，≤ 4000 字：这个人格是谁、如何说话与行事"
            data-testid="persona-create-description"
          />
        </el-form-item>
        <el-form-item label="系统提示词">
          <el-input
            v-model="createForm.systemPrompt"
            type="textarea"
            :rows="10"
            maxlength="20000"
            show-word-limit
            placeholder="可选，≤ 20000 字：给 AI 的角色设定与行为约束"
            data-testid="persona-create-prompt"
          />
        </el-form-item>
      </el-form>
      <el-alert v-if="createError" data-testid="persona-create-error" :title="createError" type="warning" :closable="false" class="alert" />
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" data-testid="persona-create-submit" @click="doCreate">创建</el-button>
      </template>
    </el-dialog>

    <!-- 编辑 -->
    <el-dialog v-model="editVisible" title="编辑人格" width="760px">
      <el-form label-width="110px">
        <el-form-item label="人格名称" required>
          <el-input v-model="editForm.personaName" maxlength="200" show-word-limit placeholder="必填，≤ 200 字" data-testid="persona-edit-name" />
        </el-form-item>
        <el-form-item label="所属世界观" required>
          <el-select
            v-model="editForm.worldviewId"
            filterable
            placeholder="请选择所属世界观"
            class="worldview-select"
            data-testid="persona-edit-worldview"
          >
            <el-option
              v-for="w in worldviewOptions"
              :key="w.worldviewId"
              :label="w.worldviewTitle + (w.status === 'DISABLED' ? '（已停用）' : '')"
              :value="w.worldviewId"
            />
          </el-select>
          <el-text size="small" type="info">只能改挂到当前账号可见的世界观；已保存的 AI 中心人格 ID 不会因改挂而清除。</el-text>
        </el-form-item>
        <el-form-item label="身份 / 定位">
          <el-input v-model="editForm.title" maxlength="200" show-word-limit placeholder="可选，留空即清空" data-testid="persona-edit-title" />
        </el-form-item>
        <el-form-item label="标签">
          <el-input v-model="editForm.tags" maxlength="1000" placeholder="英文或中文逗号分隔；留空即清空" data-testid="persona-edit-tags" />
        </el-form-item>
        <el-form-item label="人格简介">
          <el-input
            v-model="editForm.description"
            type="textarea"
            :rows="3"
            maxlength="4000"
            show-word-limit
            placeholder="留空即清空"
            data-testid="persona-edit-description"
          />
        </el-form-item>
        <el-form-item label="系统提示词">
          <el-input
            v-model="editForm.systemPrompt"
            type="textarea"
            :rows="10"
            maxlength="20000"
            show-word-limit
            placeholder="留空即清空"
            data-testid="persona-edit-prompt"
          />
        </el-form-item>
      </el-form>
      <el-alert v-if="editError" data-testid="persona-edit-error" :title="editError" type="warning" :closable="false" class="alert" />
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" data-testid="persona-edit-submit" @click="doEdit">保存</el-button>
      </template>
    </el-dialog>

    <!-- 查看 -->
    <el-dialog v-model="viewVisible" title="人格详情" width="780px">
      <template v-if="viewRow">
        <el-descriptions :column="2" border>
          <el-descriptions-item label="人格名称">{{ viewRow.personaName }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag size="small" :type="statusTag(viewRow.status)">{{ statusLabel(viewRow.status) }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="身份 / 定位">{{ viewRow.title || '—' }}</el-descriptions-item>
          <el-descriptions-item label="标签">
            <template v-if="tagsOf(viewRow).length">
              <el-tag v-for="tag in tagsOf(viewRow)" :key="tag" size="small" effect="plain" class="tag-item">{{ tag }}</el-tag>
            </template>
            <span v-else>—</span>
          </el-descriptions-item>
          <el-descriptions-item label="所属世界观" :span="2">
            <span data-testid="persona-view-worldview">{{ viewRow.worldviewName || '—' }}</span>
            <span v-if="viewRow.worldviewId" class="worldview-id">（ID：{{ viewRow.worldviewId }}）</span>
          </el-descriptions-item>
          <el-descriptions-item label="AI 中心同步" :span="2">
            <el-tag
              size="small"
              :type="viewRow.aiCenterPersonaId ? 'success' : 'info'"
              data-testid="persona-view-ai-status"
            >
              {{ viewRow.aiCenterPersonaId ? '已同步' : '未同步' }}
            </el-tag>
            <span v-if="viewRow.aiCenterPersonaId" class="ai-persona-id">
              <CopyableIdText :value="viewRow.aiCenterPersonaId" name="AI 中心人格ID" />
            </span>
          </el-descriptions-item>
          <el-descriptions-item label="人格ID" :span="2">
            <CopyableIdText :value="viewRow.personaId" name="人格ID" />
          </el-descriptions-item>
          <el-descriptions-item label="创建者ID" :span="2">
            <CopyableIdText :value="viewRow.creatorId" name="创建者ID" />
          </el-descriptions-item>
          <el-descriptions-item label="创建时间">{{ fmt(viewRow.createdAt) }}</el-descriptions-item>
          <el-descriptions-item label="更新时间">{{ fmt(viewRow.updatedAt) }}</el-descriptions-item>
        </el-descriptions>
        <h4 class="section-title">人格简介</h4>
        <div class="text-block" data-testid="persona-view-description">{{ viewRow.description || '（未填写）' }}</div>
        <h4 class="section-title">系统提示词</h4>
        <pre class="prompt-block" data-testid="persona-view-prompt">{{ viewRow.systemPrompt || '（未填写）' }}</pre>
      </template>
      <template #footer>
        <el-button @click="viewVisible = false">关闭</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<style scoped>
.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.actions {
  display: inline-flex;
  gap: 8px;
}
.alert {
  margin-bottom: 12px;
}
.search-form {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}
.search-form > :first-child {
  flex: 1 1 360px;
  min-width: 240px;
}
.status-select {
  width: 140px;
}
.worldview-select {
  width: 100%;
  max-width: 460px;
}
.ai-persona-id-row {
  margin-top: 4px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  word-break: break-all;
}
.ai-persona-id {
  margin-left: 10px;
}
.worldview-id {
  margin-left: 6px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  word-break: break-all;
}
.tag-item {
  margin-right: 4px;
  margin-bottom: 2px;
}
.section-title {
  margin: 16px 0 6px;
  font-size: 14px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}
.text-block,
.prompt-block {
  margin: 0;
  padding: 12px;
  max-height: 320px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  background: var(--el-fill-color-light);
  border: 1px solid var(--el-border-color-light);
  border-radius: 4px;
  font-size: 13px;
  line-height: 1.7;
  color: var(--el-text-color-regular);
}
.prompt-block {
  font-family: ui-monospace, SFMono-Regular, Consolas, 'Liberation Mono', monospace;
}
</style>
