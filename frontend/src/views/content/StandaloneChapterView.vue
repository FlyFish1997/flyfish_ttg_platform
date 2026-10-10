<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ApiError } from '../../api/client'
import { chapterApi, scenarioApi } from '../../api/endpoints'
import type { ChapterSummary, ScenarioView } from '../../api/types'
import { dict } from '../../stores/dict'

/**
 * 独立章节（Q-55 / Q-56）：**章节可以先于剧本存在**，之后再挂到某个剧本上。
 *
 * 这个列表接口只返回「我创建的、还没被任何剧本使用」的章节
 * （`GET /api/chapters/mine`），所以**已挂载的章节不会出现在这里**——
 * 它们属于剧本，要在剧本详情里管。摘除因此提供了一个按章节 ID 的入口（下方单独一块）。
 */
type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

const rows = ref<ChapterSummary[]>([])
const scenarios = ref<ScenarioView[]>([])
const loading = ref(false)
const acting = ref(false)
const errorText = ref('')

const createVisible = ref(false)
const createForm = reactive({ chapterName: '', chapterContent: '' })

const editVisible = ref(false)
const editForm = reactive({ chapterId: '', chapterName: '', chapterContent: '' })
const editContentLength = computed(() => editForm.chapterContent.length)
const editTooLong = computed(() => editContentLength.value > 20000)

const attachVisible = ref(false)
const attachChapter = ref<ChapterSummary | null>(null)
const attachForm = reactive({ scenarioId: '', chapterNo: 1 })

const transferVisible = ref(false)
const transferChapter = ref<ChapterSummary | null>(null)
const transferToUserId = ref('')

const detachChapterId = ref('')

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '字段不合法（名称 ≤ 200 字，正文 ≤ 20000 字）；已构成剧本的章节不能单独转让'
    case 40300:
      return '需要店家（或管理员）账号才能创建 / 修改章节'
    case 40302:
      return '只能操作自己拥有 / 自己创建的章节'
    case 40401:
      return '目标剧本不存在，或不是你的剧本'
    case 40402:
      return '章节不存在'
    case 40406:
      return '接收方账号不存在'
    case 40901:
      return '该剧本下已存在这个章节序号，换一个序号再试'
    case 40902:
      return '当前状态不允许这个操作：章节 草稿 ←→ 已发布；且只有已发布的独立章节能转让'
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

function fail(e: unknown): void {
  errorText.value = errText(e)
  ElMessage.error(errorText.value)
}

function fmt(v: string | null | undefined): string {
  return v ? new Date(v).toLocaleString() : '—'
}

function scenarioOptionLabel(s: ScenarioView): string {
  return `${s.scenarioName}（${dict.label('SCENARIO_STATUS', s.status)}）`
}

function chapterStatusTag(status: string): TagType {
  return status === 'PUBLISHED' ? 'success' : 'info'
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
    return // 用户取消
  }
  await run(fn)
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    rows.value = (await chapterApi.listMineStandalone()) ?? []
  } catch (e) {
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

/** 挂载要选「自己的剧本」，所以顺带把剧本列表拉回来（失败不影响章节列表）。 */
async function loadScenarios(): Promise<void> {
  try {
    scenarios.value = (await scenarioApi.listMine()) ?? []
  } catch (e) {
    scenarios.value = []
    fail(e)
  }
}

async function doCreate(): Promise<void> {
  const name = createForm.chapterName.trim()
  if (!name) {
    ElMessage.warning('请填写章节名称')
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    await chapterApi.createStandalone({
      chapterName: name,
      chapterContent: createForm.chapterContent
    })
    ElMessage.success('独立章节已创建（初始为草稿，还没有序号——挂载时才需要）')
    createVisible.value = false
    createForm.chapterName = ''
    createForm.chapterContent = ''
    await load()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

async function openEdit(row: ChapterSummary): Promise<void> {
  acting.value = true
  errorText.value = ''
  try {
    const detail = await chapterApi.get(row.chapterId)
    editForm.chapterId = detail.chapterId
    editForm.chapterName = detail.chapterName
    editForm.chapterContent = detail.chapterContent ?? ''
    editVisible.value = true
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

async function doEdit(): Promise<void> {
  const name = editForm.chapterName.trim()
  if (!name) {
    ElMessage.warning('请填写章节名称')
    return
  }
  if (editTooLong.value) {
    ElMessage.warning('正文超过 20000 字，后端会拒绝保存，请先删减')
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    await chapterApi.update(editForm.chapterId, {
      chapterName: name,
      chapterContent: editForm.chapterContent
    })
    ElMessage.success('章节已保存')
    editVisible.value = false
    await load()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

/** 发布是「建设性」动作，不加确认框（可随时撤回）。 */
function doPublish(row: ChapterSummary): void {
  void run(async () => {
    await chapterApi.publish(row.chapterId)
    ElMessage.success('章节已发布（现在可以单独转让了）')
    await load()
  })
}

function doUnpublish(row: ChapterSummary): void {
  void confirmThen(`确定把章节「${row.chapterName}」撤回成草稿吗？`, async () => {
    await chapterApi.unpublish(row.chapterId)
    ElMessage.success('章节已撤回成草稿')
    await load()
  })
}

/** 只是给一个「最大序号 + 1」的默认值省手；真正的唯一性由后端 40901 拦。 */
async function suggestChapterNo(): Promise<void> {
  const scenarioId = attachForm.scenarioId
  if (!scenarioId) {
    return
  }
  try {
    const list = (await scenarioApi.listChapters(scenarioId)) ?? []
    attachForm.chapterNo = list.reduce((max, c) => Math.max(max, c.chapterNo ?? 0), 0) + 1
  } catch {
    // 取不到就保留用户当前输入，不影响挂载本身
  }
}

function openAttach(row: ChapterSummary): void {
  attachChapter.value = row
  attachForm.scenarioId = scenarios.value[0]?.scenarioId ?? ''
  attachForm.chapterNo = 1
  if (!attachForm.scenarioId) {
    ElMessage.warning('你还没有剧本，先去「剧本」页新建一个再挂载')
  }
  attachVisible.value = true
  void suggestChapterNo()
}

async function doAttach(): Promise<void> {
  const target = attachChapter.value
  if (!target) {
    return
  }
  if (!attachForm.scenarioId) {
    ElMessage.warning('请选择要挂载到的剧本')
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    const attached = await chapterApi.attach(target.chapterId, attachForm.scenarioId, attachForm.chapterNo)
    ElMessage.success(
      `已挂载到剧本（序号 ${attached.chapterNo ?? attachForm.chapterNo}）：它现在属于那个剧本，不再出现在本列表`
    )
    attachVisible.value = false
    await load()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

function openTransfer(row: ChapterSummary): void {
  transferChapter.value = row
  transferToUserId.value = ''
  transferVisible.value = true
}

async function doTransfer(): Promise<void> {
  const target = transferChapter.value
  if (!target) {
    return
  }
  const to = transferToUserId.value.trim()
  if (!to) {
    ElMessage.warning('请填写接收方的用户ID')
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    await chapterApi.transfer(target.chapterId, to)
    ElMessage.success('已转让这一章（即刻生效）')
    transferVisible.value = false
    await load()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

function doDetach(): void {
  const chapterId = detachChapterId.value.trim()
  if (!chapterId) {
    ElMessage.warning('请填写要摘除的章节ID')
    return
  }
  void confirmThen('摘除后这一章会变回独立章节、不再属于任何剧本（归属人不变）。确定吗？', async () => {
    const detached = await chapterApi.detach(chapterId)
    ElMessage.success(`已摘除「${detached.chapterName}」，它现在出现在上面的独立章节列表里`)
    detachChapterId.value = ''
    await load()
  })
}

onMounted(() => {
  void dict.load()
  void load()
  void loadScenarios()
})
</script>

<template>
  <div class="page">
    <el-card>
      <template #header>
        <div class="card-header">
          <span>独立章节（{{ rows.length }}）</span>
          <div class="actions">
            <el-button @click="load">刷新</el-button>
            <el-button type="primary" @click="createVisible = true">新建独立章节</el-button>
          </div>
        </div>
      </template>

      <el-alert
        type="info"
        :closable="false"
        title="独立章节可以先于剧本存在（Q-55）：这里只列「我创建的、还没被任何剧本使用」的章节。挂载之后它就属于那个剧本，要到剧本详情里管。"
        class="alert"
      />
      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

      <el-table v-loading="loading" :data="rows" border>
        <el-table-column label="章节名称" min-width="200" prop="chapterName" />
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="chapterStatusTag(row.status)">{{ dict.label('CHAPTER_STATUS', row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="字数" width="120">
          <template #default="{ row }">约 {{ row.contentLength }} 字</template>
        </el-table-column>
        <el-table-column label="更新时间" width="180">
          <template #default="{ row }">{{ fmt(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="章节ID" min-width="200" prop="chapterId" />
        <el-table-column label="操作" width="290" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
            <el-button v-if="row.status === 'DRAFT'" link type="success" @click="doPublish(row)">发布</el-button>
            <el-button v-if="row.status === 'PUBLISHED'" link type="warning" @click="doUnpublish(row)">撤回</el-button>
            <el-button link type="primary" @click="openAttach(row)">挂载到剧本</el-button>
            <el-button link type="danger" @click="openTransfer(row)">转让</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="还没有独立章节。点右上角「新建独立章节」开始。" />
        </template>
      </el-table>
    </el-card>

    <el-card>
      <template #header>摘除已挂载的章节</template>
      <el-text size="small" type="info">
        已挂载的章节不属于上面的列表（它归剧本所有），所以这里按章节 ID 摘除；在剧本详情页也能摘。
      </el-text>
      <div class="detach-row">
        <el-input v-model="detachChapterId" placeholder="已挂载章节的章节ID" class="grow" />
        <el-button type="warning" :loading="acting" @click="doDetach">摘除</el-button>
      </div>
    </el-card>

    <!-- 新建独立章节 -->
    <el-dialog v-model="createVisible" title="新建独立章节" width="640px">
      <el-form label-width="90px">
        <el-form-item label="章节名称">
          <el-input v-model="createForm.chapterName" placeholder="必填，≤ 200 字" />
        </el-form-item>
        <el-form-item label="正文">
          <el-input
            v-model="createForm.chapterContent"
            type="textarea"
            :rows="10"
            placeholder="可选，≤ 20000 字"
          />
          <el-text size="small" type="info">当前 {{ createForm.chapterContent.length }} 字</el-text>
        </el-form-item>
      </el-form>
      <el-text size="small" type="info">独立章节没有序号——序号要等挂到某个剧本上时才有意义。</el-text>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" @click="doCreate">创建</el-button>
      </template>
    </el-dialog>

    <!-- 编辑 -->
    <el-dialog v-model="editVisible" title="编辑独立章节" width="720px">
      <el-form label-width="90px">
        <el-form-item label="章节名称">
          <el-input v-model="editForm.chapterName" placeholder="必填，≤ 200 字" />
        </el-form-item>
        <el-form-item label="正文">
          <el-input v-model="editForm.chapterContent" type="textarea" :rows="14" />
          <el-text size="small" :type="editTooLong ? 'danger' : 'info'">
            当前 {{ editContentLength }} 字 / 上限 20000 字
          </el-text>
        </el-form-item>
      </el-form>
      <el-alert
        v-if="editTooLong"
        type="warning"
        :closable="false"
        title="正文超过 20000 字，后端会拒绝保存；已禁用保存按钮，请先删减。"
        class="alert"
      />
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" :disabled="editTooLong" @click="doEdit">保存</el-button>
      </template>
    </el-dialog>

    <!-- 挂载 -->
    <el-dialog v-model="attachVisible" title="挂载到剧本" width="560px">
      <el-alert
        type="warning"
        :closable="false"
        title="挂载后这一章就属于那个剧本（序号在同一剧本内唯一，冲突返回 40901）。"
        class="alert"
      />
      <el-form label-width="100px">
        <el-form-item label="章节">
          <el-text>{{ attachChapter?.chapterName ?? '—' }}</el-text>
        </el-form-item>
        <el-form-item label="目标剧本">
          <el-select
            v-model="attachForm.scenarioId"
            placeholder="选择自己的剧本"
            class="grow"
            @change="suggestChapterNo"
          >
            <el-option
              v-for="s in scenarios"
              :key="s.scenarioId"
              :label="scenarioOptionLabel(s)"
              :value="s.scenarioId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="章节序号">
          <el-input-number v-model="attachForm.chapterNo" :min="1" :step="1" />
        </el-form-item>
      </el-form>
      <el-empty v-if="scenarios.length === 0" description="你还没有剧本，先去「剧本」页新建一个。" />
      <template #footer>
        <el-button @click="attachVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" @click="doAttach">挂载</el-button>
      </template>
    </el-dialog>

    <!-- 转让 -->
    <el-dialog v-model="transferVisible" title="单独转让独立章节" width="560px">
      <el-alert
        type="warning"
        :closable="false"
        title="只有「已发布」的独立章节能单独转让；已构成剧本的章节不能单独转让，请连剧本一起转让。"
        class="alert"
      />
      <el-form label-width="120px">
        <el-form-item label="章节">
          <el-text>{{ transferChapter?.chapterName ?? '—' }}</el-text>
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
  </div>
</template>

<style scoped>
.page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.actions {
  display: inline-flex;
  gap: 8px;
}
.alert {
  margin-bottom: 12px;
}
.detach-row {
  display: flex;
  gap: 8px;
  margin-top: 8px;
}
.grow {
  flex: 1;
}
</style>
