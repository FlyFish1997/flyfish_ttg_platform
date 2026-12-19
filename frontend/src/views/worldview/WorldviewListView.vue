<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ApiError } from '../../api/client'
import { worldviewApi, assetDefaults } from '../../api/endpoints'
import type { WorldviewShareView, WorldviewView } from '../../api/types'
import { dict } from '../../stores/dict'
import { auth } from '../../stores/auth'
import { aiCenterConfig } from '../../stores/aiCenterConfig'
import CopyableIdText from '../../components/common/CopyableIdText.vue'
import ImageUploadField from '../../components/common/ImageUploadField.vue'

/**
 * 世界观管理（契约 §42.3 / §42.6）。
 *
 * 两条口径直接体现在页面上：
 * 1. **两个页签**：「我创建的」= `GET /api/worldviews`（含停用）；「授权给我的」= `GET /api/worldviews/shared`
 *    （后端只回**有效授权**：`status = ACTIVE` 且授权人仍是当前创建者）。被授权者只读，写操作一概 40302。
 * 2. **正文按纯文本展示**（`white-space: pre-wrap`，保留换行），**不渲染 Markdown / HTML**（§42.1「不做」）。
 *    正文允许多长由后端 40000 拦；这里只做字数提示。
 *
 * 世界观**不物理删除**（约定 2），所以本页没有「删除」，只有启停 / 授权 / 撤回 / 转让。
 * 剧本侧的挂载 / 发布快照 / 冻结不在这里——见剧本创建表单与剧本详情页的世界观区。
 */
type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

const activeTab = ref<'mine' | 'shared'>('mine')
const router = useRouter()

const mineRows = ref<WorldviewView[]>([])
const sharedRows = ref<WorldviewView[]>([])
const loading = ref(false)
const acting = ref(false)
/** 正在同步到 AI 中心的世界观 ID；空串 = 当前没有同步进行中。 */
const syncingId = ref('')
const errorText = ref('')

// ---- 新建 ----
const createVisible = ref(false)
/** `cover` = **自定义**封面（空串 = 用默认封面），与 `WorldviewView.coverUrl`（生效值）不是一回事。 */
const createForm = reactive({ title: '', content: '', cover: '' })
const createError = ref('')

// ---- 编辑 ----
const editVisible = ref(false)
const editId = ref('')
const editForm = reactive({ title: '', content: '', cover: '' })
/** 被编辑的那一行：用来判断封面到底有没有改过（只改过才提交 `coverUrl`）。 */
const editRow = ref<WorldviewView | null>(null)
const editError = ref('')

/**
 * 从视图取**自定义**封面（契约 §3.2）：`coverIsDefault = true` → 空串。
 *
 * 回填不能直接用 `coverUrl`（生效值）：那会把服务端补的默认封面当成用户填的值，
 * 保存一次就固化下来，以后换默认图历史世界观不跟着变。
 */
function customCoverOf(row: WorldviewView): string {
  return row.coverIsDefault ? '' : (row.coverUrl ?? '')
}

// ---- 授权 / 撤回 ----
const shareVisible = ref(false)
const shareWorldviewId = ref('')
const shareWorldviewTitle = ref('')
const shareToUserId = ref('')
const shares = ref<WorldviewShareView[]>([])
const shareLoading = ref(false)
const shareError = ref('')

// ---- 转让 ----
const transferVisible = ref(false)
const transferId = ref('')
const transferTitle = ref('')
const transferToUserId = ref('')
const transferError = ref('')

// ---- 查看正文 ----
const viewVisible = ref(false)
const viewRow = ref<WorldviewView | null>(null)

const createContentTooLong = computed(() => createForm.content.length > 20000)
const editContentTooLong = computed(() => editForm.content.length > 20000)

/** 后端 message 已经是人话，这里只补「这一码该怎么办」（契约 §42.5）。 */
function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '字段或目标不合法：标题必填 ≤ 200 字、正文 ≤ 20000 字；授权 / 转让目标必须是**同组店家**（玩家 / 管理员 / 自己 / 不同组都会被拒）'
    case 40300:
      return '需要店家（或管理员）账号才能管理世界观'
    case 40302:
      return '只有世界观的创建者能编辑 / 启停 / 授权 / 转让；被授权者只能查看正文'
    case 40306:
      return '这个世界观没有授权给你（既非创建者，也没有有效授权）'
    case 40425:
      return '世界观不存在，或它没有授权给你（未授权者看不到它，不泄露存在性）'
    case 40426:
      return '授权记录不存在，或不属于这个世界观（可能已被撤回）'
    case 40939:
      return '世界观已停用，不能新挂载；已挂剧本仍可照常发布 / 读取'
    case 40940:
      return '剧本的世界观已冻结（发布过），不能换挂 / 解挂（回退草稿也不解冻）'
    case 50200:
      return '无法连接 AI 中心：请检查地址、服务是否启动与网络；已保存的 AI 中心世界观 ID 不会被改动'
    case 50201:
      return 'AI 中心响应超时：请稍后重试；已保存的 AI 中心世界观 ID 不会被改动'
    case 50202:
      return 'AI 中心同步失败或回执不合约定：请检查 AI 中心地址、Token 与返回内容；已保存的 AI 中心世界观 ID 不会被改动'
    default:
      return ''
  }
}

function syncErrText(e: unknown): string {
  if (e instanceof ApiError && e.code === 40000 && e.message.includes('AI 中心')) {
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
  return dict.label('WORLDVIEW_STATUS', status)
}

function statusTag(status: string | null | undefined): TagType {
  return status === 'ENABLED' ? 'success' : 'info'
}

function isEnabled(row: WorldviewView): boolean {
  return row.status === 'ENABLED'
}

async function loadAll(): Promise<void> {
  loading.value = true
  errorText.value = ''
  // 店家 / 管理员每次进入或刷新世界观页都回源平台级配置视图：任一管理员刚配置完，返回本页按钮即可用
  if (auth.isShop.value) {
    void aiCenterConfig.refresh()
  }
  try {
    const [mine, shared] = await Promise.all([worldviewApi.listMine(), worldviewApi.listShared()])
    mineRows.value = mine ?? []
    sharedRows.value = shared ?? []
  } catch (e) {
    mineRows.value = []
    sharedRows.value = []
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

/** 能管理该世界观的人：创建者本人（店家 / 管理员）或管理员（可同步任意世界观）。 */
function canManageWorldview(row: WorldviewView): boolean {
  if (!auth.isShop.value) {
    return false
  }
  const uid = auth.state.user?.userId
  return (!!uid && row.creatorId === uid) || auth.isAdmin.value
}

function canSyncRow(row: WorldviewView): boolean {
  return canManageWorldview(row) && aiCenterConfig.state.view.configured
    && !acting.value && (syncingId.value === '' || syncingId.value === row.worldviewId)
}

function syncDisabledHint(row: WorldviewView): string {
  if (!canManageWorldview(row)) {
    return ''
  }
  if (aiCenterConfig.state.loading) {
    return '正在读取平台 AI 中心配置…'
  }
  if (!aiCenterConfig.state.view.configured) {
    return '平台尚未配置 AI 中心连接：请联系任一管理员在「运营管理 → AI中心配置」完成平台级配置'
  }
  return '同步到平台级 AI 中心连接：首次创建；已保存 AI 中心世界观 ID 时按该 ID 更新'
}

function applySyncedView(updated: WorldviewView): void {
  for (const list of [mineRows.value, sharedRows.value]) {
    const index = list.findIndex((r) => r.worldviewId === updated.worldviewId)
    if (index >= 0) {
      list[index] = updated
    }
  }
  if (viewRow.value?.worldviewId === updated.worldviewId) {
    viewRow.value = updated
  }
}

async function syncToAiCenter(row: WorldviewView): Promise<void> {
  if (!canSyncRow(row)) {
    return
  }
  syncingId.value = row.worldviewId
  errorText.value = ''
  try {
    const updated = await worldviewApi.syncAiCenter(row.worldviewId)
    applySyncedView(updated)
    ElMessage.success(updated.aiCenterWorldviewId
      ? `已同步到 AI 中心（世界观 ID：${updated.aiCenterWorldviewId}）`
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

function fail(e: unknown): void {
  errorText.value = errText(e)
  ElMessage.error(errorText.value)
}

// ---- 新建 ----
function openCreate(): void {
  createForm.title = ''
  createForm.content = ''
  createForm.cover = ''
  createError.value = ''
  createVisible.value = true
}

async function doCreate(): Promise<void> {
  const title = createForm.title.trim()
  if (!title) {
    createError.value = '请填写世界观标题'
    return
  }
  if (createContentTooLong.value) {
    createError.value = '正文超过 20000 字，后端会拒绝保存，请先删减'
    return
  }
  acting.value = true
  createError.value = ''
  try {
    // （§3.2）：`coverUrl` 可选；空串 → 用默认封面（服务端读侧补地址）
    await worldviewApi.create(title, createForm.content, createForm.cover.trim() || null)
    ElMessage.success('世界观已创建（初始为启用）')
    createVisible.value = false
    createForm.title = ''
    createForm.content = ''
    createForm.cover = ''
    await loadAll()
  } catch (e) {
    createError.value = errText(e)
  } finally {
    acting.value = false
  }
}

// ---- 编辑 ----
function openEdit(row: WorldviewView): void {
  editId.value = row.worldviewId
  editRow.value = row
  editForm.title = row.worldviewTitle
  editForm.content = row.worldviewContent ?? ''
  // （§3.2）：回填**自定义**封面（默认封面 → 空串）
  editForm.cover = customCoverOf(row)
  editError.value = ''
  editVisible.value = true
}

async function doEdit(): Promise<void> {
  const title = editForm.title.trim()
  if (!title) {
    editError.value = '请填写世界观标题'
    return
  }
  if (editContentTooLong.value) {
    editError.value = '正文超过 20000 字，后端会拒绝保存，请先删减'
    return
  }
  acting.value = true
  editError.value = ''
  try {
    /**
     * （§3.2）：`coverUrl` 只在**真的改过**时提交。
     *
     * - 没动过 → 不传（`undefined` = 不改；其它字段行为一字不变）；
     * - 点了「使用默认图」→ 传**空串**（清空自定义、回到默认封面）；
     * - 上传了新图 → 传新地址。
     *
     * 不能无条件传 `null`（= 不改，永远清不掉），也不能无条件传空串（会把没动过的封面静默清掉）。
     */
    const cover = editForm.cover.trim()
    const before = editRow.value ? customCoverOf(editRow.value) : ''
    await worldviewApi.update(editId.value, {
      worldviewTitle: title,
      worldviewContent: editForm.content,
      ...(cover === before ? {} : { coverUrl: cover })
    })
    ElMessage.success('已保存（停用的世界观也能编辑；不影响剧本里已冻结的快照）')
    editVisible.value = false
    await loadAll()
  } catch (e) {
    editError.value = errText(e)
  } finally {
    acting.value = false
  }
}

// ---- 启停 ----
function toggle(row: WorldviewView): void {
  const enabled = isEnabled(row)
  const message = enabled
    ? `确定停用「${row.worldviewTitle}」吗？停用后**不能新挂载**，但已挂剧本照常发布 / 读取；随时可以重新启用。`
    : `确定启用「${row.worldviewTitle}」吗？启用后它可以被重新挂载（仍须有效授权 / 自己的剧本）。`
  void confirmThen(message, async () => {
    if (enabled) {
      await worldviewApi.disable(row.worldviewId)
      ElMessage.success('已停用：不能新挂载，已挂剧本不受影响')
    } else {
      await worldviewApi.enable(row.worldviewId)
      ElMessage.success('已启用')
    }
    await loadAll()
  })
}

// ---- 授权 / 撤回 ----
async function openShare(row: WorldviewView): Promise<void> {
  shareWorldviewId.value = row.worldviewId
  shareWorldviewTitle.value = row.worldviewTitle
  shareToUserId.value = ''
  shareError.value = ''
  shares.value = []
  shareVisible.value = true
  await loadShares()
}

async function loadShares(): Promise<void> {
  shareLoading.value = true
  shareError.value = ''
  try {
    shares.value = (await worldviewApi.listShares(shareWorldviewId.value)) ?? []
  } catch (e) {
    shares.value = []
    shareError.value = errText(e)
  } finally {
    shareLoading.value = false
  }
}

async function doShare(): Promise<void> {
  const to = shareToUserId.value.trim()
  if (!to) {
    shareError.value = '请填写接收方的店家用户ID'
    return
  }
  acting.value = true
  shareError.value = ''
  try {
    await worldviewApi.share(shareWorldviewId.value, to)
    ElMessage.success('已授权：对方现在可以在自己的剧本里挂载这个世界观（必须同组；重复授权复用同一条记录）')
    shareToUserId.value = ''
    await loadShares()
  } catch (e) {
    shareError.value = errText(e)
  } finally {
    acting.value = false
  }
}

function doRevoke(share: WorldviewShareView): void {
  void (async () => {
    try {
      await ElMessageBox.confirm(
        `确定撤回对 ${share.toUserId} 的授权吗？撤回后对方就不能再新挂这个世界观了。`,
        '请确认',
        { type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消' }
      )
    } catch {
      return // 用户取消
    }
    acting.value = true
    shareError.value = ''
    try {
      await worldviewApi.revoke(shareWorldviewId.value, share.shareId)
      ElMessage.success('已撤回授权')
      await loadShares()
    } catch (e) {
      // 40426（授权记录不存在 / 不属于这个世界观）等就地显示在授权弹窗里
      shareError.value = errText(e)
      ElMessage.error(shareError.value)
    } finally {
      acting.value = false
    }
  })()
}

// ---- 转让 ----
function openTransfer(row: WorldviewView): void {
  transferId.value = row.worldviewId
  transferTitle.value = row.worldviewTitle
  transferToUserId.value = ''
  transferError.value = ''
  transferVisible.value = true
}

async function doTransfer(): Promise<void> {
  const to = transferToUserId.value.trim()
  if (!to) {
    transferError.value = '请填写接收方的店家用户ID'
    return
  }
  try {
    await ElMessageBox.confirm(
      `确认把「${transferTitle.value}」转让给用户 ${to}？` +
        '转让只换创建者（必须是同组店家），原有授权会一并作废；你之后就不能再改它了。',
      '转让世界观',
      { type: 'warning', confirmButtonText: '确认转让', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  acting.value = true
  transferError.value = ''
  try {
    await worldviewApi.transfer(transferId.value, to)
    ElMessage.success('已转让：对方成为创建者（原有授权作废）')
    transferVisible.value = false
    await loadAll()
  } catch (e) {
    transferError.value = errText(e)
  } finally {
    acting.value = false
  }
}

// ---- 查看正文 ----
function openView(row: WorldviewView): void {
  viewRow.value = row
  viewVisible.value = true
}

onMounted(() => {
  void dict.load()
  void loadAll()
})
</script>

<template>
  <el-card data-testid="worldview-page">
    <template #header>
      <div class="card-header">
        <span>世界观</span>
        <div class="actions">
          <el-button :loading="loading" @click="loadAll">刷新</el-button>
          <el-button type="primary" data-testid="wv-create-btn" @click="openCreate">新建世界观</el-button>
        </div>
      </div>
    </template>

    <el-alert
      type="info"
      :closable="false"
      class="alert"
      title="世界观由店家自建、可被多个剧本共用：创建者逐个授权同组店家；剧本**首次发布**时存一份快照并冻结，之后改世界观正文不再影响已发布剧本（回退草稿也不解冻）。正文按纯文本展示，不渲染 Markdown。"
    />
    <el-alert v-if="errorText" data-testid="wv-error" :title="errorText" type="error" :closable="false" class="alert" />
    <el-alert v-if="auth.isShop.value" type="info" :closable="false" class="alert" data-testid="wv-ai-config-tip">
      <template #title>
        <span v-if="aiCenterConfig.state.loading">正在读取平台 AI 中心配置…</span>
        <span v-else-if="!aiCenterConfig.state.view.configured">
          <template v-if="auth.isAdmin.value">
            平台尚未配置 AI 中心连接：请先到
            <el-link type="primary" data-testid="wv-go-ai-config" @click="goAiCenterConfig">运营管理 → AI中心配置</el-link>
            完成平台级配置（所有管理员与店家共用），完成后返回本页即可同步。
          </template>
          <template v-else>
            平台尚未配置 AI 中心连接：请联系任一管理员在「运营管理 → AI中心配置」完成平台级配置；配置后返回本页即可同步。
          </template>
        </span>
        <span v-else>
          平台已配置 AI 中心连接（{{ aiCenterConfig.state.view.baseUrl }}），所有管理员与店家同步共用；未同步的世界观首次创建，已同步的按已保存的 AI 中心世界观 ID 更新。
        </span>
      </template>
    </el-alert>

    <el-tabs v-model="activeTab" data-testid="wv-tabs">
      <el-tab-pane name="mine">
        <template #label>
          <span data-testid="wv-tab-mine">我创建的</span>
        </template>

        <el-table v-loading="loading" :data="mineRows" border data-testid="wv-mine-table">
          <!-- 批次 63（契约 §6.2）：每一行加封面缩略图；`coverIsDefault` 时挂「默认」角标 -->
          <el-table-column label="封面" width="96">
            <template #default="{ row }">
              <div class="cover-cell">
                <el-image
                  :src="row.coverUrl"
                  :preview-src-list="[row.coverUrl]"
                  :preview-teleported="true"
                  fit="cover"
                  class="cover-thumb"
                  data-testid="wv-row-cover"
                />
                <el-tag v-if="row.coverIsDefault" size="small" type="info" effect="plain" class="cover-badge">
                  默认
                </el-tag>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="标题" min-width="200">
            <template #default="{ row }">
              <el-link type="primary" data-testid="wv-view" @click="openView(row)">{{ row.worldviewTitle }}</el-link>
            </template>
          </el-table-column>
          <el-table-column label="世界观ID" min-width="290">
            <template #default="{ row }">
              <CopyableIdText :value="row.worldviewId" testid="wv-row-id" name="世界观ID" />
            </template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-tag size="small" :type="statusTag(row.status)" data-testid="wv-row-status">
                {{ statusLabel(row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="AI 中心同步" width="270">
            <template #default="{ row }">
              <el-tag size="small" :type="row.aiCenterWorldviewId ? 'success' : 'info'" data-testid="wv-row-ai-status">
                {{ row.aiCenterWorldviewId ? '已同步' : '未同步' }}
              </el-tag>
              <div v-if="row.aiCenterWorldviewId" class="ai-worldview-id">
                <CopyableIdText :value="row.aiCenterWorldviewId" testid="wv-row-ai-id" name="AI 中心世界观ID" />
              </div>
            </template>
          </el-table-column>
          <el-table-column label="创建者ID" min-width="290">
            <template #default="{ row }">
              <CopyableIdText :value="row.creatorId" testid="wv-row-creator" name="创建者ID" />
            </template>
          </el-table-column>
          <el-table-column label="更新时间" width="180">
            <template #default="{ row }">{{ fmt(row.updatedAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" :width="auth.isShop.value ? 440 : 300" fixed="right">
            <template #default="{ row }">
              <el-button link type="primary" data-testid="wv-edit" @click="openEdit(row)">编辑</el-button>
              <el-button
                link
                :type="isEnabled(row) ? 'warning' : 'success'"
                data-testid="wv-toggle"
                @click="toggle(row)"
              >
                {{ isEnabled(row) ? '停用' : '启用' }}
              </el-button>
              <el-button link type="primary" data-testid="wv-share" @click="openShare(row)">授权</el-button>
              <el-button link type="danger" data-testid="wv-transfer" @click="openTransfer(row)">转让</el-button>
              <el-button link type="primary" data-testid="wv-view" @click="openView(row)">查看</el-button>
              <el-button
                v-if="canManageWorldview(row)"
                link
                type="success"
                data-testid="wv-sync-ai"
                :loading="syncingId === row.worldviewId"
                :disabled="!canSyncRow(row)"
                :title="syncDisabledHint(row)"
                @click="syncToAiCenter(row)"
              >
                同步到 AI 中心
              </el-button>
            </template>
          </el-table-column>
          <template #empty>
            <el-empty description="还没有世界观。点右上角「新建世界观」开始（正文按纯文本展示，可保留换行）。" />
          </template>
        </el-table>
      </el-tab-pane>

      <el-tab-pane name="shared">
        <template #label>
          <span data-testid="wv-tab-shared">授权给我的</span>
        </template>

        <el-alert
          type="info"
          :closable="false"
          class="alert"
          title="这里只显示仍然「有效」的授权（授权人仍是当前创建者；转让后旧授权自动失效）。被授权者只能查看并在自己的剧本里挂载，不能编辑 / 启停 / 再授权。"
        />

        <el-table v-loading="loading" :data="sharedRows" border data-testid="wv-shared-table">
          <!-- 批次 63（契约 §6.2）：两个页签都有缩略图（同一个 `WorldviewView`，字段同源） -->
          <el-table-column label="封面" width="96">
            <template #default="{ row }">
              <div class="cover-cell">
                <el-image
                  :src="row.coverUrl"
                  :preview-src-list="[row.coverUrl]"
                  :preview-teleported="true"
                  fit="cover"
                  class="cover-thumb"
                  data-testid="wv-shared-row-cover"
                />
                <el-tag v-if="row.coverIsDefault" size="small" type="info" effect="plain" class="cover-badge">
                  默认
                </el-tag>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="标题" min-width="200">
            <template #default="{ row }">
              <el-link type="primary" data-testid="wv-view" @click="openView(row)">{{ row.worldviewTitle }}</el-link>
            </template>
          </el-table-column>
          <el-table-column label="世界观ID" min-width="290">
            <template #default="{ row }">
              <CopyableIdText :value="row.worldviewId" testid="wv-row-id" name="世界观ID" />
            </template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-tag size="small" :type="statusTag(row.status)" data-testid="wv-row-status">
                {{ statusLabel(row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="AI 中心同步" width="270">
            <template #default="{ row }">
              <el-tag size="small" :type="row.aiCenterWorldviewId ? 'success' : 'info'" data-testid="wv-row-ai-status">
                {{ row.aiCenterWorldviewId ? '已同步' : '未同步' }}
              </el-tag>
              <div v-if="row.aiCenterWorldviewId" class="ai-worldview-id">
                <CopyableIdText :value="row.aiCenterWorldviewId" testid="wv-row-ai-id" name="AI 中心世界观ID" />
              </div>
            </template>
          </el-table-column>
          <el-table-column label="创建者ID" min-width="290">
            <template #default="{ row }">
              <CopyableIdText :value="row.creatorId" testid="wv-row-creator" name="创建者ID" />
            </template>
          </el-table-column>
          <el-table-column label="更新时间" width="180">
            <template #default="{ row }">{{ fmt(row.updatedAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" :width="auth.isAdmin.value ? 290 : 110" fixed="right">
            <template #default="{ row }">
              <el-button link type="primary" data-testid="wv-view" @click="openView(row)">查看正文</el-button>
              <el-button
                v-if="canManageWorldview(row)"
                link
                type="success"
                data-testid="wv-sync-ai"
                :loading="syncingId === row.worldviewId"
                :disabled="!canSyncRow(row)"
                :title="syncDisabledHint(row)"
                @click="syncToAiCenter(row)"
              >
                同步到 AI 中心
              </el-button>
            </template>
          </el-table-column>
          <template #empty>
            <el-empty description="还没有人授权世界观给你（创建者在「世界观」页把世界观授权给你的用户ID即可）。" />
          </template>
        </el-table>
      </el-tab-pane>
    </el-tabs>

    <!-- 新建 -->
    <el-dialog v-model="createVisible" title="新建世界观" width="640px">
      <el-form label-width="90px">
        <!-- 批次 63（契约 §6.1 / §6.2）：新建弹窗加封面控件；不传 = 用默认封面 -->
        <el-form-item label="封面">
          <ImageUploadField
            v-model:custom-value="createForm.cover"
            :default-url="assetDefaults.worldviewCover"
            label="世界观封面"
            aspect="cover"
            :disabled="acting"
            scope="wv-create-cover"
          />
        </el-form-item>
        <el-form-item label="标题" required>
          <el-input v-model="createForm.title" maxlength="200" show-word-limit placeholder="必填，≤ 200 字" data-testid="wv-create-title" />
        </el-form-item>
        <el-form-item label="正文">
          <el-input
            v-model="createForm.content"
            type="textarea"
            :rows="12"
            placeholder="可选，≤ 20000 字；纯文本，可保留换行（不渲染 Markdown / HTML）"
            data-testid="wv-create-content"
          />
          <el-text size="small" :type="createContentTooLong ? 'danger' : 'info'">
            当前 {{ createForm.content.length }} 字 / 上限 20000 字
          </el-text>
        </el-form-item>
      </el-form>
      <el-alert v-if="createError" data-testid="wv-create-error" :title="createError" type="warning" :closable="false" class="alert" />
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="acting"
          :disabled="createContentTooLong"
          data-testid="wv-create-submit"
          @click="doCreate"
        >
          创建
        </el-button>
      </template>
    </el-dialog>

    <!-- 编辑 -->
    <el-dialog v-model="editVisible" title="编辑世界观" width="720px">
      <el-form label-width="90px">
        <el-form-item label="标题" required>
          <el-input v-model="editForm.title" maxlength="200" show-word-limit placeholder="必填，≤ 200 字" data-testid="wv-edit-title" />
        </el-form-item>
        <!-- 批次 63（契约 §6.2）：编辑弹窗可换封面。默认图给这个世界观当前生效的那张 -->
        <el-form-item label="封面">
          <ImageUploadField
            v-model:custom-value="editForm.cover"
            :default-url="editRow?.coverUrl ?? assetDefaults.worldviewCover"
            label="世界观封面"
            aspect="cover"
            :disabled="acting"
            scope="wv-edit-cover"
          />
        </el-form-item>
        <el-form-item label="正文">
          <el-input
            v-model="editForm.content"
            type="textarea"
            :rows="14"
            placeholder="纯文本，可保留换行（不渲染 Markdown / HTML）"
            data-testid="wv-edit-content"
          />
          <el-text size="small" :type="editContentTooLong ? 'danger' : 'info'">
            当前 {{ editForm.content.length }} 字 / 上限 20000 字
          </el-text>
        </el-form-item>
      </el-form>
      <el-alert
        type="info"
        :closable="false"
        class="alert"
        title="改标题 / 正文不会影响已经发布过的剧本：发布时存的是快照，剧本侧继续显示快照原文（§42.4.3）。"
      />
      <el-alert v-if="editError" data-testid="wv-edit-error" :title="editError" type="warning" :closable="false" class="alert" />
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" :disabled="editContentTooLong" data-testid="wv-edit-submit" @click="doEdit">
          保存
        </el-button>
      </template>
    </el-dialog>

    <!-- 授权 / 撤回 -->
    <el-dialog v-model="shareVisible" title="授权世界观" width="720px">
      <el-alert
        type="info"
        :closable="false"
        class="alert"
        title="接收方必须是**同组店家**（玩家 / 管理员 / 自己 / 不同组 → 40000）。重复授权会复用同一条记录并置回有效（幂等）；被授权者只能挂载与查看。"
      />
      <el-form label-width="120px">
        <el-form-item label="世界观">{{ shareWorldviewTitle }}</el-form-item>
        <el-form-item label="接收方店家用户ID">
          <el-input v-model="shareToUserId" placeholder="同组店家账号的用户ID" data-testid="wv-share-to" />
          <el-button type="primary" :loading="acting" class="share-btn" data-testid="wv-share-submit" @click="doShare">
            授权
          </el-button>
        </el-form-item>
      </el-form>

      <el-alert v-if="shareError" data-testid="wv-share-error" :title="shareError" type="warning" :closable="false" class="alert" />

      <div class="share-head">
        <span>授权记录（含已撤回）</span>
        <el-button size="small" :loading="shareLoading" @click="loadShares">刷新</el-button>
      </div>
      <el-table v-loading="shareLoading" :data="shares" border data-testid="wv-share-table">
        <el-table-column label="接收方用户ID" min-width="290">
          <template #default="{ row }">
            <CopyableIdText :value="row.toUserId" testid="wv-share-row-to" name="接收方用户ID" />
          </template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag size="small" :type="row.status === 'ACTIVE' ? 'success' : 'info'" data-testid="wv-share-row-status">
              {{ dict.label('SHARE_STATUS', row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="授权时间" width="180">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="100" fixed="right">
          <template #default="{ row }">
            <el-button
              v-if="row.status === 'ACTIVE'"
              link
              type="danger"
              data-testid="wv-share-revoke"
              @click="doRevoke(row)"
            >
              撤回
            </el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="还没有授权给任何店家。" />
        </template>
      </el-table>
      <template #footer>
        <el-button @click="shareVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <!-- 转让 -->
    <el-dialog v-model="transferVisible" title="转让世界观" width="620px">
      <el-alert
        type="warning"
        :closable="false"
        class="alert"
        title="转让只换创建者，必须转给**同组店家**（管理员 / 玩家 / 不同组 / 自己 → 40000）；原有授权一并作废。转让后你就不再是创建者。"
      />
      <el-form label-width="120px">
        <el-form-item label="世界观">{{ transferTitle }}</el-form-item>
        <el-form-item label="接收方店家用户ID">
          <el-input v-model="transferToUserId" placeholder="同组店家账号的用户ID" data-testid="wv-transfer-to" />
        </el-form-item>
      </el-form>
      <el-alert v-if="transferError" data-testid="wv-transfer-error" :title="transferError" type="warning" :closable="false" class="alert" />
      <template #footer>
        <el-button @click="transferVisible = false">取消</el-button>
        <el-button type="danger" :loading="acting" data-testid="wv-transfer-submit" @click="doTransfer">
          确认转让
        </el-button>
      </template>
    </el-dialog>

    <!-- 查看正文（纯文本：white-space: pre-wrap，不渲染 Markdown / HTML） -->
    <el-dialog v-model="viewVisible" title="世界观正文" width="760px">
      <el-descriptions v-if="viewRow" :column="2" border>
        <!-- 批次 63（契约 §6.2）：查看弹窗也给出封面大图（被授权者只能看，这里是唯一能看到大图的地方） -->
        <el-descriptions-item label="封面" :span="2">
          <div class="cover-head">
            <el-image
              :src="viewRow.coverUrl"
              :preview-src-list="[viewRow.coverUrl]"
              :preview-teleported="true"
              fit="cover"
              class="cover-large"
              data-testid="wv-view-cover"
            />
            <el-tag v-if="viewRow.coverIsDefault" size="small" type="info" effect="plain" data-testid="wv-view-cover-default">
              默认封面
            </el-tag>
          </div>
        </el-descriptions-item>
        <el-descriptions-item label="标题" :span="2">{{ viewRow.worldviewTitle }}</el-descriptions-item>
        <el-descriptions-item label="状态">
          <el-tag size="small" :type="statusTag(viewRow.status)">
            {{ statusLabel(viewRow.status) }}
          </el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="更新时间">{{ fmt(viewRow.updatedAt) }}</el-descriptions-item>
        <el-descriptions-item label="世界观ID" :span="2">
          <CopyableIdText :value="viewRow.worldviewId" name="世界观ID" />
        </el-descriptions-item>
        <el-descriptions-item label="创建者ID" :span="2">
          <CopyableIdText :value="viewRow.creatorId" name="创建者ID" />
        </el-descriptions-item>
        <el-descriptions-item label="AI 中心同步" :span="2">
          <el-tag size="small" :type="viewRow.aiCenterWorldviewId ? 'success' : 'info'" data-testid="wv-view-ai-status">
            {{ viewRow.aiCenterWorldviewId ? '已同步' : '未同步' }}
          </el-tag>
          <span v-if="viewRow.aiCenterWorldviewId" class="ai-view-id">
            <CopyableIdText :value="viewRow.aiCenterWorldviewId" name="AI 中心世界观ID" />
          </span>
        </el-descriptions-item>
      </el-descriptions>
      <el-text size="small" type="info" class="view-hint">正文按纯文本展示（保留换行，不渲染 Markdown / HTML）</el-text>
      <pre class="wv-content" data-testid="wv-view-content">{{ viewRow?.worldviewContent || '（正文为空）' }}</pre>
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
.share-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin: 8px 0;
}
.share-btn {
  margin-left: 8px;
  flex: none;
}
.ai-worldview-id {
  margin-top: 4px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  word-break: break-all;
}
.ai-view-id {
  margin-left: 10px;
}
.view-hint {
  display: block;
  margin: 12px 0 6px;
}
/* 封面：列表缩略图 3:2 + 「默认」角标；查看弹窗 3:2 大图 */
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
.cover-head {
  display: flex;
  align-items: flex-end;
  gap: 10px;
}
.cover-large {
  width: 240px;
  height: 160px;
  border: 1px solid var(--el-border-color-light);
  border-radius: 6px;
  background: var(--el-fill-color-light);
}
.wv-content {
  margin: 0;
  padding: 12px;
  max-height: 420px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  background: var(--el-fill-color-light);
  border: 1px solid var(--el-border-color-light);
  border-radius: 4px;
  font-family: inherit;
  font-size: 13px;
  line-height: 1.7;
  color: var(--el-text-color-regular);
}
</style>
