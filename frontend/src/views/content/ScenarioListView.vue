<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ApiError } from '../../api/client'
import { scenarioApi, worldviewApi } from '../../api/endpoints'
import type { ScenarioView, WorldviewView } from '../../api/types'
import { dict } from '../../stores/dict'
import CopyableIdText from '../../components/common/CopyableIdText.vue'

/**
 * 我的剧本。
 *
 * 状态机是**冻结口径**（Q-52）：`草稿 ←→ 已发布 ←→ 已归档`，
 * 「草稿 ↔ 已归档」之间没有直达通道——所以按钮按当前状态给，不发注定 40902 的请求。
 * 转让只有「已发布」的内容能做（Q-51/Q-54），本页仍把按钮给出来、让后端拒绝后显示人话，
 * 避免前端把后端口径抄一遍后两边走偏。
 *
 * 批次 21（§28.5 / D39）：列表新增「剧本ID」列，显示完整 32 位 `scenarioId`（点击复制）。
 *
 * 批次 35（契约 §42.3 / §42.6，D31）：新建表单加**可选「世界观」下拉**（`GET /api/worldviews/attachable`），
 * 默认不挂；提交走 `POST /api/scenarios` 的可选 `worldviewId`。挂载失败（40306 未授权 / 40939 已停用）
 * **就地**提示在弹窗里，不关弹窗、不刷屏。
 */
const router = useRouter()

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

const rows = ref<ScenarioView[]>([])
const loading = ref(false)
const acting = ref(false)
const errorText = ref('')

const createVisible = ref(false)
const createForm = reactive<{ scenarioName: string; scenarioSummary: string; worldviewId: string | null }>({
  scenarioName: '',
  scenarioSummary: '',
  worldviewId: null
})
/** 新建弹窗里的就地错误位（世界观挂载失败 40306 / 40939 落这里，不关弹窗）。 */
const createError = ref('')
/** 可选世界观候选 = `GET /api/worldviews/attachable`（自己创建 ∪ 被有效授权，仅启用）。 */
const worldviewOptions = ref<WorldviewView[]>([])
const worldviewLoading = ref(false)

const editVisible = ref(false)
const editId = ref('')
const editForm = reactive({ scenarioName: '', scenarioSummary: '' })

const transferVisible = ref(false)
const transferId = ref('')
const transferName = ref('')
const transferToUserId = ref('')

/** 后端 message 已经是人话，这里只补「这一码该怎么办」。 */
function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '字段不合法（名称 ≤ 200 字，简介 ≤ 1000 字）'
    case 40300:
      return '需要店家（或管理员）账号才能创建 / 修改剧本'
    case 40302:
      return '只能操作自己创建的剧本'
    case 40306:
      return '这个世界观没有授权给你（既非创建者，也没有有效授权），不能挂载'
    case 40401:
      return '剧本不存在（可能已被删除）'
    case 40406:
      return '接收方账号不存在'
    case 40425:
      return '世界观不存在，或它没有授权给你'
    case 40902:
      return '当前状态不允许这个操作：草稿 ←→ 已发布 ←→ 已归档，且只有「已发布」的剧本能转让'
    case 40939:
      return '世界观已停用，不能新挂载（已挂剧本仍可照常发布）'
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

/** 页面级报错：同时给横幅与轻提示，行内操作失败时不会漏看。 */
function fail(e: unknown): void {
  errorText.value = errText(e)
  ElMessage.error(errorText.value)
}

function fmt(v: string | null | undefined): string {
  return v ? new Date(v).toLocaleString() : '—'
}

function statusLabel(status: string | null | undefined): string {
  return dict.label('SCENARIO_STATUS', status)
}

function statusTag(status: string): TagType {
  if (status === 'PUBLISHED') {
    return 'success'
  }
  if (status === 'ARCHIVED') {
    return 'warning'
  }
  return 'info'
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    rows.value = (await scenarioApi.listMine()) ?? []
  } catch (e) {
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

/** 直接执行一个写操作：统一 loading / 报错（弹确认框的走 confirmThen）。 */
async function run(fn: () => Promise<void>): Promise<void> {
  acting.value = true
  errorText.value = ''
  try {
    await fn()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

async function confirmThen(message: string, fn: () => Promise<void>): Promise<void> {
  try {
    await ElMessageBox.confirm(message, '请确认', {
      type: 'warning',
      confirmButtonText: '确定',
      cancelButtonText: '取消'
    })
  } catch {
    return // 用户取消：什么都不做，不算错误
  }
  await run(fn)
}

function openDetail(row: ScenarioView): void {
  void router.push({ name: 'scenario-detail', params: { scenarioId: row.scenarioId } })
}

function openEdit(row: ScenarioView): void {
  editId.value = row.scenarioId
  editForm.scenarioName = row.scenarioName
  editForm.scenarioSummary = row.scenarioSummary ?? ''
  editVisible.value = true
}

function openTransfer(row: ScenarioView): void {
  transferId.value = row.scenarioId
  transferName.value = row.scenarioName
  transferToUserId.value = ''
  transferVisible.value = true
}

/**
 * 打开「新建剧本」：每次都重拉世界观候选（`attachable` 只回启用的，停用后不会再出现在下拉里）。
 * 候选加载失败不阻断建剧本——世界观是可选项，失败只提示、仍可「不挂」创建。
 */
async function openCreate(): Promise<void> {
  createForm.scenarioName = ''
  createForm.scenarioSummary = ''
  createForm.worldviewId = null
  createError.value = ''
  createVisible.value = true
  worldviewLoading.value = true
  try {
    worldviewOptions.value = (await worldviewApi.attachable()) ?? []
  } catch (e) {
    worldviewOptions.value = []
    createError.value = `世界观候选加载失败（仍可建不挂世界观的剧本）：${errText(e)}`
  } finally {
    worldviewLoading.value = false
  }
}

async function doCreate(): Promise<void> {
  const name = createForm.scenarioName.trim()
  if (!name) {
    createError.value = '请填写剧本名称'
    return
  }
  acting.value = true
  createError.value = ''
  try {
    // 批次 35（§42.3）：`worldviewId` 可选；`null` = 不挂。挂载规则与剧本侧同（40306 / 40939）。
    await scenarioApi.create(name, createForm.scenarioSummary.trim(), createForm.worldviewId || null)
    ElMessage.success('剧本已创建（初始为草稿）')
    createVisible.value = false
    createForm.scenarioName = ''
    createForm.scenarioSummary = ''
    createForm.worldviewId = null
    await load()
  } catch (e) {
    // 世界观挂载失败就地提示（弹窗不关，候选可重新选择 / 可改为不挂）；
    // 其它错误仍走页面横幅，行为与既有入口一致。
    if (e instanceof ApiError && (e.code === 40306 || e.code === 40939 || e.code === 40425)) {
      createError.value = errText(e)
    } else {
      fail(e)
    }
  } finally {
    acting.value = false
  }
}

async function doEdit(): Promise<void> {
  const name = editForm.scenarioName.trim()
  if (!name) {
    ElMessage.warning('请填写剧本名称')
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    await scenarioApi.update(editId.value, {
      scenarioName: name,
      scenarioSummary: editForm.scenarioSummary.trim()
    })
    ElMessage.success('已保存')
    editVisible.value = false
    await load()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

async function doTransfer(): Promise<void> {
  const to = transferToUserId.value.trim()
  if (!to) {
    ElMessage.warning('请填写接收方的用户ID')
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    await scenarioApi.transfer(transferId.value, to)
    ElMessage.success('已转让：剧本与它的章节一并归对方所有（即刻生效）')
    transferVisible.value = false
    await load()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

/** 发布是「建设性」动作，不加确认框（可随时撤回）。 */
function doPublish(row: ScenarioView): void {
  void run(async () => {
    await scenarioApi.publish(row.scenarioId)
    ElMessage.success('已发布')
    await load()
  })
}

function doUnpublish(row: ScenarioView): void {
  void confirmThen(`确定把「${row.scenarioName}」撤回成草稿吗？撤回后别人就看不到它了。`, async () => {
    await scenarioApi.unpublish(row.scenarioId)
    ElMessage.success('已撤回成草稿')
    await load()
  })
}

function doArchive(row: ScenarioView): void {
  void confirmThen(`确定归档「${row.scenarioName}」吗？归档不是删除，之后还能「恢复」回已发布。`, async () => {
    await scenarioApi.archive(row.scenarioId)
    ElMessage.success('已归档')
    await load()
  })
}

function doUnarchive(row: ScenarioView): void {
  void run(async () => {
    await scenarioApi.unarchive(row.scenarioId)
    ElMessage.success('已恢复为已发布')
    await load()
  })
}

onMounted(() => {
  void dict.load()
  void load()
})
</script>

<template>
  <el-card>
    <template #header>
      <div class="card-header">
        <span>我的剧本</span>
        <el-button type="primary" data-testid="scenario-create-btn" @click="openCreate">新建剧本</el-button>
      </div>
    </template>

    <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

    <el-table v-loading="loading" :data="rows" border>
      <el-table-column label="名称" min-width="200">
        <template #default="{ row }">
          <el-link type="primary" @click="openDetail(row)">{{ row.scenarioName }}</el-link>
        </template>
      </el-table-column>
      <!-- D39（§28.5）：完整 32 位剧本ID + 点击复制；判据取响应里的 scenarioId。 -->
      <el-table-column label="剧本ID" min-width="290">
        <template #default="{ row }">
          <CopyableIdText :value="row.scenarioId" testid="scenario-id-cell" name="剧本ID" />
        </template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          <el-tag :type="statusTag(row.status)">{{ statusLabel(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="创建时间" width="180">
        <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="更新时间" width="180">
        <template #default="{ row }">{{ fmt(row.updatedAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="300" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openDetail(row)">详情</el-button>
          <el-button link type="primary" @click="openEdit(row)">改名</el-button>
          <el-button v-if="row.status === 'DRAFT'" link type="success" @click="doPublish(row)">发布</el-button>
          <el-button v-if="row.status === 'PUBLISHED'" link type="warning" @click="doUnpublish(row)">撤回</el-button>
          <el-button v-if="row.status === 'PUBLISHED'" link @click="doArchive(row)">归档</el-button>
          <el-button v-if="row.status === 'ARCHIVED'" link type="success" @click="doUnarchive(row)">恢复</el-button>
          <el-button v-if="row.status === 'PUBLISHED'" link type="danger" @click="openTransfer(row)">转让</el-button>
        </template>
      </el-table-column>
      <template #empty>
        <el-empty description="还没有剧本。点右上角「新建剧本」开始。" />
      </template>
    </el-table>

    <!-- 新建 -->
    <el-dialog v-model="createVisible" title="新建剧本" width="620px">
      <el-form label-width="90px">
        <el-form-item label="剧本名称">
          <el-input v-model="createForm.scenarioName" placeholder="必填，≤ 200 字" data-testid="scenario-create-name" />
        </el-form-item>
        <el-form-item label="简介">
          <el-input
            v-model="createForm.scenarioSummary"
            type="textarea"
            :rows="3"
            placeholder="可选，≤ 1000 字"
            data-testid="scenario-create-summary"
          />
        </el-form-item>
        <!-- 批次 35（§42.3 / §42.6）：可选挂载一个世界观，默认不挂 -->
        <el-form-item label="世界观">
          <el-select
            v-model="createForm.worldviewId"
            clearable
            filterable
            :loading="worldviewLoading"
            class="grow"
            placeholder="可选：不挂世界观（默认）"
            data-testid="scenario-create-wv-select"
          >
            <el-option
              v-for="w in worldviewOptions"
              :key="w.worldviewId"
              :label="w.worldviewTitle"
              :value="w.worldviewId"
            />
          </el-select>
          <el-text size="small" type="info" class="inline-hint">
            只列「启用 + 自己创建 / 被有效授权」的世界观；创建后仍可在详情页换挂 / 解挂（发布后冻结）
          </el-text>
        </el-form-item>
      </el-form>
      <el-alert
        v-if="createError"
        data-testid="scenario-create-error"
        :title="createError"
        type="warning"
        :closable="false"
        class="alert"
      />
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" data-testid="scenario-create-submit" @click="doCreate">创建</el-button>
      </template>
    </el-dialog>

    <!-- 改名 -->
    <el-dialog v-model="editVisible" title="修改剧本" width="560px">
      <el-form label-width="90px">
        <el-form-item label="剧本名称">
          <el-input v-model="editForm.scenarioName" placeholder="必填，≤ 200 字" />
        </el-form-item>
        <el-form-item label="简介">
          <el-input
            v-model="editForm.scenarioSummary"
            type="textarea"
            :rows="3"
            placeholder="可选，≤ 1000 字"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" @click="doEdit">保存</el-button>
      </template>
    </el-dialog>

    <!-- 转让 -->
    <el-dialog v-model="transferVisible" title="转让剧本" width="560px">
      <el-alert
        type="warning"
        :closable="false"
        title="转让即刻生效，不需要对方接受；它的章节一并跟随；只有「已发布」的剧本能转让。"
        class="alert"
      />
      <el-form label-width="120px">
        <el-form-item label="剧本">
          <el-text>{{ transferName }}</el-text>
        </el-form-item>
        <el-form-item label="接收方用户ID">
          <el-input v-model="transferToUserId" placeholder="必须是店家账号的用户ID" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="transferVisible = false">取消</el-button>
        <el-button type="danger" :loading="acting" @click="doTransfer">确认转让</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<style scoped>
.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.alert {
  margin-bottom: 12px;
}
.grow {
  flex: 1;
}
.inline-hint {
  margin-left: 12px;
}
</style>
