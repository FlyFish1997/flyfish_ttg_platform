<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ApiError } from '../../api/client'
import { chapterApi, scenarioApi, shareApi } from '../../api/endpoints'
import type { ChapterSummary, ScenarioView, ShareView } from '../../api/types'
import { dict } from '../../stores/dict'

/**
 * 剧本详情：剧本信息 + 章节列表 + 章节正文 + 状态流转 + 分享授权。
 *
 * 两条契约要点（都在页面上显式体现）：
 * 1. **章节列表不带正文**，只有 `contentLength`——所以列表里显示「约 N 字」，
 *    要改正文必须先 `chapterApi.get(chapterId)` 把正文取回来；
 * 2. **分享授权**只有剧本作者能管（别人会拿到 40302）：拿不到就只显示一句说明，
 *    不让整个页面跟着报错。
 */
const props = defineProps<{ scenarioId: string }>()
const router = useRouter()

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

const scenario = ref<ScenarioView | null>(null)
const chapters = ref<ChapterSummary[]>([])
const shares = ref<ShareView[]>([])
const loading = ref(false)
const acting = ref(false)
const errorText = ref('')
/** 分享区单独一个错误位：非作者进到这个页面时，只有分享区该报错。 */
const shareError = ref('')

const createVisible = ref(false)
const createForm = reactive({ chapterNo: 1, chapterName: '', chapterContent: '' })

const chapterVisible = ref(false)
const chapterForm = reactive({ chapterId: '', chapterName: '', chapterContent: '' })

const shareToUserId = ref('')

const contentLength = computed(() => chapterForm.chapterContent.length)
const contentTooLong = computed(() => contentLength.value > 20000)

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '字段不合法（章节名称 ≤ 200 字，正文 ≤ 20000 字）'
    case 40300:
      return '需要店家（或管理员）账号才能创建 / 修改内容'
    case 40302:
      return '只能修改自己创建的内容'
    case 40401:
      return '剧本不存在'
    case 40402:
      return '章节不存在（草稿章节对非作者不可见）'
    case 40406:
      return '接收方账号不存在'
    case 40901:
      return '该剧本下已存在这个章节序号，换一个序号再试'
    case 40902:
      return '当前状态不允许这个操作：剧本 草稿 ←→ 已发布 ←→ 已归档；章节 草稿 ←→ 已发布'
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

async function loadScenario(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    scenario.value = await scenarioApi.get(props.scenarioId)
    await loadChapters()
    await loadShares()
  } catch (e) {
    scenario.value = null
    chapters.value = []
    shares.value = []
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

async function loadChapters(): Promise<void> {
  try {
    chapters.value = (await scenarioApi.listChapters(props.scenarioId)) ?? []
  } catch (e) {
    fail(e)
  }
}

async function loadShares(): Promise<void> {
  shareError.value = ''
  try {
    shares.value = (await shareApi.list(props.scenarioId)) ?? []
  } catch (e) {
    shares.value = []
    if (e instanceof ApiError && e.code === 40302) {
      shareError.value = '只有剧本作者能查看 / 管理分享授权（40302）；你看到的是别人发布的剧本。'
    } else {
      shareError.value = errText(e)
    }
  }
}

function openCreateChapter(): void {
  // 默认给「最大序号 + 1」，只是省手；序号冲突最终由后端 40901 拦
  const maxNo = chapters.value.reduce((max, c) => Math.max(max, c.chapterNo ?? 0), 0)
  createForm.chapterNo = maxNo + 1
  createForm.chapterName = ''
  createForm.chapterContent = ''
  createVisible.value = true
}

async function doCreateChapter(): Promise<void> {
  const name = createForm.chapterName.trim()
  if (!name) {
    ElMessage.warning('请填写章节名称')
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    await scenarioApi.createChapter(props.scenarioId, {
      chapterNo: createForm.chapterNo,
      chapterName: name,
      chapterContent: createForm.chapterContent
    })
    ElMessage.success('章节已新增（初始为草稿）')
    createVisible.value = false
    await loadChapters()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

/** 列表里没有正文，所以先把详情取回来再打开编辑器。 */
async function openChapter(row: ChapterSummary): Promise<void> {
  acting.value = true
  errorText.value = ''
  try {
    const detail = await chapterApi.get(row.chapterId)
    chapterForm.chapterId = detail.chapterId
    chapterForm.chapterName = detail.chapterName
    chapterForm.chapterContent = detail.chapterContent ?? ''
    chapterVisible.value = true
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

async function saveChapter(): Promise<void> {
  const name = chapterForm.chapterName.trim()
  if (!name) {
    ElMessage.warning('请填写章节名称')
    return
  }
  if (contentTooLong.value) {
    ElMessage.warning('正文超过 20000 字，后端会拒绝保存，请先删减')
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    await chapterApi.update(chapterForm.chapterId, {
      chapterName: name,
      chapterContent: chapterForm.chapterContent
    })
    ElMessage.success('章节已保存')
    chapterVisible.value = false
    await loadChapters()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

/** 发布是「建设性」动作，不加确认框（可随时撤回）。 */
function doPublishChapter(row: ChapterSummary): void {
  void run(async () => {
    await chapterApi.publish(row.chapterId)
    ElMessage.success('章节已发布')
    await loadChapters()
  })
}

function doUnpublishChapter(row: ChapterSummary): void {
  void confirmThen(`确定把章节「${row.chapterName}」撤回成草稿吗？`, async () => {
    await chapterApi.unpublish(row.chapterId)
    ElMessage.success('章节已撤回成草稿')
    await loadChapters()
  })
}

/**
 * 摘除（Q-56）：把这一章变回**独立章节**。
 *
 * 放在这里是有原因的：`GET /api/chapters/mine` 只返回「还没被任何剧本使用」的章节，
 * 所以**已挂载的章节在「独立章节」页里根本不会出现**——要摘除，只能从这里（能看到它的地方）或按章节 ID 摘。
 */
function doDetachChapter(row: ChapterSummary): void {
  void confirmThen(`确定把「${row.chapterName}」从剧本里摘除吗？摘除后它变回独立章节（归属人不变）。`, async () => {
    await chapterApi.detach(row.chapterId)
    ElMessage.success('已摘除：它现在是独立章节，可在「独立章节」页看到')
    await loadChapters()
  })
}

function doPublish(): void {
  void run(async () => {
    scenario.value = await scenarioApi.publish(props.scenarioId)
    ElMessage.success('剧本已发布（现在可以上架了）')
  })
}

function doUnpublish(): void {
  void confirmThen('确定把剧本撤回成草稿吗？撤回后别人就看不到它了，而且它不能再上架。', async () => {
    scenario.value = await scenarioApi.unpublish(props.scenarioId)
    ElMessage.success('已撤回成草稿')
  })
}

function doArchive(): void {
  void confirmThen('确定归档这个剧本吗？归档不是删除，之后还能「恢复」回已发布。', async () => {
    scenario.value = await scenarioApi.archive(props.scenarioId)
    ElMessage.success('已归档')
  })
}

function doUnarchive(): void {
  void run(async () => {
    scenario.value = await scenarioApi.unarchive(props.scenarioId)
    ElMessage.success('已恢复为已发布')
  })
}

async function doShare(): Promise<void> {
  const to = shareToUserId.value.trim()
  if (!to) {
    ElMessage.warning('请填写接收方的用户ID')
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    await shareApi.create(props.scenarioId, to)
    ElMessage.success('已分享：对方即可上架这个剧本（仍要求剧本「已发布」）')
    shareToUserId.value = ''
    await loadShares()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

function doRevoke(share: ShareView): void {
  void confirmThen(`确定撤回分享给 ${share.toUserId} 的授权吗？撤回后对方就上架不了了。`, async () => {
    await shareApi.revoke(props.scenarioId, share.shareId)
    ElMessage.success('已撤回分享')
    await loadShares()
  })
}

// watch 而不是 onMounted：在详情页之间跳转时组件会被复用，只有路由参数变
watch(
  () => props.scenarioId,
  () => {
    void dict.load()
    void loadScenario()
  },
  { immediate: true }
)
</script>

<template>
  <div class="page">
    <el-card class="section">
      <template #header>
        <div class="card-header">
          <span>剧本详情</span>
          <div class="actions">
            <el-button @click="router.push('/scenarios')">返回列表</el-button>
            <el-button v-if="scenario?.status === 'DRAFT'" type="success" :loading="acting" @click="doPublish">
              发布
            </el-button>
            <el-button
              v-if="scenario?.status === 'PUBLISHED'"
              type="warning"
              :loading="acting"
              @click="doUnpublish"
            >
              撤回
            </el-button>
            <el-button v-if="scenario?.status === 'PUBLISHED'" :loading="acting" @click="doArchive">归档</el-button>
            <el-button
              v-if="scenario?.status === 'ARCHIVED'"
              type="success"
              :loading="acting"
              @click="doUnarchive"
            >
              恢复
            </el-button>
          </div>
        </div>
      </template>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

      <el-descriptions v-if="scenario" v-loading="loading" :column="2" border>
        <el-descriptions-item label="剧本名称">{{ scenario?.scenarioName }}</el-descriptions-item>
        <el-descriptions-item label="状态">
          <el-tag :type="statusTag(scenario?.status ?? '')">{{ statusLabel(scenario?.status) }}</el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="简介">{{ scenario?.scenarioSummary || '—' }}</el-descriptions-item>
        <el-descriptions-item label="创建者ID">{{ scenario?.creatorId }}</el-descriptions-item>
        <el-descriptions-item label="创建时间">{{ fmt(scenario?.createdAt) }}</el-descriptions-item>
        <el-descriptions-item label="更新时间">{{ fmt(scenario?.updatedAt) }}</el-descriptions-item>
      </el-descriptions>
      <el-empty
        v-else-if="!loading"
        description="剧本不存在，或者你没有权限查看（未发布的剧本只有作者能看到）。"
      />
    </el-card>

    <el-card v-if="scenario" class="section">
      <template #header>
        <div class="card-header">
          <span>章节（{{ chapters.length }}）</span>
          <el-button type="primary" @click="openCreateChapter">新增章节</el-button>
        </div>
      </template>

      <el-text size="small" type="info">
        章节列表接口不含正文，只给字数（contentLength）；点「编辑正文」才会去取这一章的正文。「摘除」会把这一章变回独立章节。
      </el-text>

      <el-table v-loading="loading" :data="chapters" border class="table">
        <el-table-column label="序号" width="80">
          <template #default="{ row }">{{ row.chapterNo ?? '—' }}</template>
        </el-table-column>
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
        <el-table-column label="操作" width="240" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openChapter(row)">编辑正文</el-button>
            <el-button v-if="row.status === 'DRAFT'" link type="success" @click="doPublishChapter(row)">
              发布
            </el-button>
            <el-button v-if="row.status === 'PUBLISHED'" link type="warning" @click="doUnpublishChapter(row)">
              撤回
            </el-button>
            <el-button link type="danger" @click="doDetachChapter(row)">摘除</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="还没有章节。点右上角「新增章节」开始。" />
        </template>
      </el-table>
    </el-card>

    <el-card v-if="scenario" class="section">
      <template #header>分享授权（把剧本授权给别的店家上架）</template>

      <el-alert v-if="shareError" :title="shareError" type="info" :closable="false" />
      <template v-else>
        <el-alert
          type="info"
          :closable="false"
          title="分享即刻生效、不需要对方接受；接收方必须是店家账号。对方上架时剧本仍须是「已发布」。"
          class="alert"
        />
        <div class="share-row">
          <el-input v-model="shareToUserId" placeholder="接收方店家用户ID" class="grow" />
          <el-button type="primary" :loading="acting" @click="doShare">分享</el-button>
          <el-button @click="loadShares">刷新</el-button>
        </div>

        <el-table :data="shares" border class="table">
          <el-table-column label="接收方用户ID" min-width="180" prop="toUserId" />
          <el-table-column label="状态" width="110">
            <template #default="{ row }">
              <el-tag :type="row.status === 'ACTIVE' ? 'success' : 'info'">
                {{ dict.label('SHARE_STATUS', row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="创建时间" width="180">
            <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column label="分享ID" min-width="200" prop="shareId" />
          <el-table-column label="操作" width="100" fixed="right">
            <template #default="{ row }">
              <el-button v-if="row.status === 'ACTIVE'" link type="danger" @click="doRevoke(row)">撤回</el-button>
            </template>
          </el-table-column>
          <template #empty>
            <el-empty description="还没有分享给任何店家。" />
          </template>
        </el-table>
      </template>
    </el-card>

    <!-- 新增章节 -->
    <el-dialog v-model="createVisible" title="新增章节" width="640px">
      <el-form label-width="90px">
        <el-form-item label="章节序号">
          <el-input-number v-model="createForm.chapterNo" :min="1" :step="1" />
          <el-text size="small" type="info" class="inline-hint">同一剧本内唯一，冲突会返回 40901</el-text>
        </el-form-item>
        <el-form-item label="章节名称">
          <el-input v-model="createForm.chapterName" placeholder="必填，≤ 200 字" />
        </el-form-item>
        <el-form-item label="正文">
          <el-input
            v-model="createForm.chapterContent"
            type="textarea"
            :rows="10"
            placeholder="可选，≤ 20000 字（超长会被后端拒绝，不会静默截断）"
          />
          <el-text size="small" type="info">当前 {{ createForm.chapterContent.length }} 字</el-text>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" @click="doCreateChapter">新增</el-button>
      </template>
    </el-dialog>

    <!-- 编辑正文 -->
    <el-dialog v-model="chapterVisible" title="编辑章节" width="720px">
      <el-form label-width="90px">
        <el-form-item label="章节名称">
          <el-input v-model="chapterForm.chapterName" placeholder="必填，≤ 200 字" />
        </el-form-item>
        <el-form-item label="正文">
          <el-input v-model="chapterForm.chapterContent" type="textarea" :rows="14" />
          <el-text size="small" :type="contentTooLong ? 'danger' : 'info'">
            当前 {{ contentLength }} 字 / 上限 20000 字
          </el-text>
        </el-form-item>
      </el-form>
      <el-alert
        v-if="contentTooLong"
        type="warning"
        :closable="false"
        title="正文超过 20000 字，后端会拒绝保存；已禁用保存按钮，请先删减。"
        class="alert"
      />
      <template #footer>
        <el-button @click="chapterVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" :disabled="contentTooLong" @click="saveChapter">保存</el-button>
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
.table {
  width: 100%;
}
.share-row {
  display: flex;
  gap: 8px;
  margin-top: 8px;
}
.grow {
  flex: 1;
}
.inline-hint {
  margin-left: 12px;
}
</style>
