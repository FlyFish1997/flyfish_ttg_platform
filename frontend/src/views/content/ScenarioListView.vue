<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ApiError } from '../../api/client'
import { scenarioApi, worldviewApi, assetDefaults } from '../../api/endpoints'
import type { ScenarioView, WorldviewView } from '../../api/types'
import { dict } from '../../stores/dict'
import CopyableIdText from '../../components/common/CopyableIdText.vue'
import ImageUploadField from '../../components/common/ImageUploadField.vue'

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
/**
 * 新建表单（批次 63 · 契约 §2.2 追加 `coverUrl`）。
 *
 * `coverUrl` 是**自定义**封面（空串 = 用默认封面），与 `ScenarioView.coverUrl`（生效值）不同：
 * 后者永远是"能直接画"的地址，前者才是"用户填了什么"。两者混用会导致
 * 「保存一次就把默认封面固化成自定义封面」，以后换默认图历史剧本不跟着变。
 */
const createForm = reactive<{
  scenarioName: string
  scenarioSummary: string
  worldviewId: string | null
  coverUrl: string
}>({
  scenarioName: '',
  scenarioSummary: '',
  worldviewId: null,
  coverUrl: ''
})
/** 新建弹窗里的就地错误位（世界观挂载失败 40306 / 40939 落这里，不关弹窗）。 */
const createError = ref('')
/** 可选世界观候选 = `GET /api/worldviews/attachable`（自己创建 ∪ 被有效授权，仅启用）。 */
const worldviewOptions = ref<WorldviewView[]>([])
const worldviewLoading = ref(false)

const editVisible = ref(false)
const editId = ref('')
/** 编辑表单（批次 63）：同样只维护**自定义**封面（空串 = 用默认）。 */
const editForm = reactive({ scenarioName: '', scenarioSummary: '', coverUrl: '' })
/** 被编辑的那一行（回填时区分"本来就没自定义封面"与"用户刚点了使用默认图"）。 */
const editRow = ref<ScenarioView | null>(null)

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
  editRow.value = row
  editForm.scenarioName = row.scenarioName
  editForm.scenarioSummary = row.scenarioSummary ?? ''
  // 批次 63（§2.2）：回填**自定义**封面——`coverIsDefault` 为真说明没有自定义值
  editForm.coverUrl = customCoverOf(row)
  editVisible.value = true
}

/**
 * 从视图取**自定义**封面（批次 63 / §2.2）：`coverIsDefault = true` → 空串。
 *
 * 这是表单回填的唯一读法。生效值（`row.coverUrl`）不能直接塞回表单：
 * 那等于把服务端补的默认图当成用户填的值，保存一次就固化下来。
 */
function customCoverOf(row: ScenarioView): string {
  return row.coverIsDefault ? '' : (row.coverUrl ?? '')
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
  createForm.coverUrl = ''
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
    // 批次 63（§2.2）：`coverUrl` 可选；空串 → 用默认封面（服务端读侧补地址）。
    await scenarioApi.create(
      name,
      createForm.scenarioSummary.trim(),
      createForm.worldviewId || null,
      createForm.coverUrl.trim() || null
    )
    ElMessage.success('剧本已创建（初始为草稿）')
    createVisible.value = false
    createForm.scenarioName = ''
    createForm.scenarioSummary = ''
    createForm.worldviewId = null
    createForm.coverUrl = ''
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
    /**
     * 批次 63（§2.2）：`coverUrl` 只在**真的改过**时才提交。
     *
     * - 没动过 → 不传这个字段（`undefined` = 不改，其它字段的行为一个字不变）；
     * - 用户点了「使用默认图」→ 传**空串**（清空自定义封面、回到默认图）；
     * - 上传了新图 → 传新地址。
     *
     * ⚠️ 不能无条件传 `null`：后端 `UpdateScenarioRequest.coverUrl` 的 `null` 是「不改」，
     * 传了就永远清不掉封面；也不能无条件传空串：那会把没动过的自定义封面**静默清掉**。
     */
    const coverUrl = editForm.coverUrl.trim()
    const before = editRow.value ? customCoverOf(editRow.value) : ''
    await scenarioApi.update(editId.value, {
      scenarioName: name,
      scenarioSummary: editForm.scenarioSummary.trim(),
      ...(coverUrl === before ? {} : { coverUrl })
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
      <!--
        批次 63（契约 §6.2）：列表每行加封面缩略图。
        `coverUrl` 是生效值（后端补好默认封面），直接画；`coverIsDefault` 为真时挂「默认」小角标。
        `el-image` + `preview-src-list` 支持点开看原图（封面是 3:2，列表里 64×43 只够认个色）。
      -->
      <el-table-column label="封面" width="96">
        <template #default="{ row }">
          <div class="cover-cell">
            <el-image
              :src="row.coverUrl"
              :preview-src-list="[row.coverUrl]"
              :preview-teleported="true"
              fit="cover"
              class="cover-thumb"
              data-testid="scenario-row-cover"
            />
            <el-tag v-if="row.coverIsDefault" size="small" type="info" effect="plain" class="cover-badge">
              默认
            </el-tag>
          </div>
        </template>
      </el-table-column>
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
        <!-- 批次 63（契约 §6.1 / §6.2）：新建表单加封面控件；不传 = 用默认封面 -->
        <el-form-item label="封面">
          <ImageUploadField
            v-model:custom-value="createForm.coverUrl"
            :default-url="assetDefaults.scenarioCover"
            label="剧本封面"
            aspect="cover"
            :disabled="acting"
            scope="scenario-create-cover"
          />
        </el-form-item>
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
        <!-- 批次 63（契约 §6.2）：编辑时可换封面。默认图给这张剧本当前生效的那张 -->
        <el-form-item label="封面">
          <ImageUploadField
            v-model:custom-value="editForm.coverUrl"
            :default-url="editRow?.coverUrl ?? assetDefaults.scenarioCover"
            label="剧本封面"
            aspect="cover"
            :disabled="acting"
            scope="scenario-edit-cover"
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
/* 封面缩略图（批次 63）：3:2（与 768×512 默认封面同比例）+ 「默认」角标 */
.cover-cell {
  position: relative;
  width: 64px;
  height: 43px;
}
.cover-thumb {
  width: 64px;
  height: 43px;
  border-radius: 3px;
  background: var(--el-fill-color-light);
}
.cover-badge {
  position: absolute;
  left: 0;
  bottom: 0;
  transform: scale(0.66);
  transform-origin: left bottom;
}
</style>
