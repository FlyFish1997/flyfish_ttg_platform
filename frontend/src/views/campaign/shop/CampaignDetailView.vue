<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ApiError } from '../../../api/client'
import { campaignApi, aiApi, campaignCharacterApi, playerApi, scenarioApi } from '../../../api/endpoints'
import type {
  AiConfigView,
  CampaignCharacterView,
  CampaignMemberView,
  CampaignSessionView,
  CampaignView,
  CampaignWorldviewView,
  ChapterSummary,
  PlayerBriefView,
  PlayerCardCandidateView,
  SessionAttendanceView
} from '../../../api/types'
import { dict } from '../../../stores/dict'
import { auth } from '../../../stores/auth'
import CopyableIdText from '../../../components/common/CopyableIdText.vue'
import StaffWarehouseDialog from '../../../components/warehouse/StaffWarehouseDialog.vue'

/**
 * 战役详情（店家侧，§14.3 / §14.4 / §14.6）：成员（拉人 / 移出）、场次（排 / 开始 / 结束 / 取消）、
 * 出勤、结束/取消战役。
 *
 * ⚠️ **此后起这一页的地址是 `/campaigns/:id/manage`**（契约 §54.10）：`/campaigns/:id`
 * 改成**战役桌面**（`CampaignWorkbenchView`）。本文件**一行业务逻辑都没删**——成员 / 场次 /
 * 出勤 / 结束取消仍然只在这里做，桌面只是"看地图与行动"的那一面。
 *
 * 口径（都已冻结，页面按此实现）：
 * 1. **拉人只能店家拉**——没有玩家自助报名入口；选人用 `GET /api/players?keyword=`（**只返回玩家**，
 *    关键字 ≥ 2 字、最多 20 条），所以"选到店家/管理员"这件事从入口上就不存在；
 * 2. **「移出成员」是改状态不是删记录**（`status → LEFT`），确认框里明说；
 * 3. **已完结 / 已取消的战役是只读的**：历史页用 `?readonly=1` 打开同一页回看；
 * 4. **场次「开始」后状态仍是「计划中」**（字典 `SESSION_STATUS` 没有"进行中"），
 *    靠 `actualStartAt` 非空 + `actualEndAt` 为空判断"进行中"，界面自己加标签；
 * 5. **结束场次的进度章节与纪都可选**（"本场没推进"要能记）——前端**不做必填拦截**；
 * 6. **出勤行直接来自 `GET /api/sessions/{id}/attendance`**：它列出本战役**在团成员**，
 *    这场还没记的人 `status = null`（前端显示"未记录"）。
 * 7. **32 位 `user_id` 展示（§28.4 / D36）**：成员列表与拉人选人下拉里，昵称下方灰色小字
 *    显示响应里的 `userId`（点击复制）；**不拿登录名 / 昵称替代**。
 * 8. **入口保留**（/ 52）：`enter-campaign-characters` 保留在本页（冒烟判据按它点进角色卡页）；
 *    `enter-campaign-battles` 已随战斗台独立页删除（§57.7），战斗主持动作并入战役桌面「主持」区；
 *    此后起再加一个回桌面的入口（`back-to-campaign-board`）。
 */
const route = useRoute()
const router = useRouter()

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

const campaignId = computed(() => String(route.params.campaignId ?? ''))
const isShop = computed(() => auth.isShop.value)

const campaign = ref<CampaignView | null>(null)
const members = ref<CampaignMemberView[]>([])
const sessions = ref<CampaignSessionView[]>([])
const chapters = ref<ChapterSummary[]>([])
const attendance = ref<SessionAttendanceView[]>([])

/**
 * **世界观（剧本发布快照，只读）**（批次 159 / 契约 §149.5）：
 * `null` = 该剧本发布时没有冻结世界观；读失败只影响这一块（`worldviewError`），不阻断页面其它区块。
 */
const worldview = ref<CampaignWorldviewView | null>(null)
const worldviewLoading = ref(false)
const worldviewError = ref('')

const loading = ref(false)
const acting = ref(false)
const errorText = ref('')
const chapterError = ref('')
const attendanceError = ref('')

/**
 * 当前页签。
 *
 * `?tab=sessions` 可以直接落到「场次」区——战役桌面上的「开始战役」在筹备中时，
 * 原因提示会带一条直达这里的链接（用户 2026-12-12：读完原因要能一步走到下一步），
 * 少点一次「管理 → 场次」两跳。认不出的 tab 值一律退回「成员」（不放行任意字符串）。
 */
const TAB_VALUES = ['members', 'sessions', 'attendance'] as const
type TabValue = (typeof TAB_VALUES)[number]
function initialTab(): TabValue {
  const raw = String(route.query.tab ?? '')
  return (TAB_VALUES as readonly string[]).includes(raw) ? (raw as TabValue) : 'members'
}
const activeTab = ref<TabValue>(initialTab())

const editVisible = ref(false)
const editForm = reactive<{
  campaignName: string
  summary: string
  playerLimit?: number
  startDate: string
  endDate: string
}>({ campaignName: '', summary: '', startDate: '', endDate: '' })

const addVisible = ref(false)
const addUserId = ref('')
const playerOptions = ref<PlayerBriefView[]>([])
const playerSearching = ref(false)
const playerSearchError = ref('')
const selectedPlayer = ref<PlayerBriefView | null>(null)
/**
 * **拉人时可选的玩家角色卡**（批次 157 / 契约 §147）。
 *
 * 用户口径（2026-12-08）：「搜索到玩家后，应展示玩家名下所有可被拉进战役的角色卡，
 * 选中具体角色卡后再将玩家角色卡拉进战役，否则如果玩家名下有多个角色卡就不知道该拉哪个了。」
 */
const cardOptions = ref<PlayerCardCandidateView[]>([])
const cardLoading = ref(false)
const addCardId = ref('')

const createSessionVisible = ref(false)
const sessionForm = reactive<{ plannedStartAt: string; plannedEndAt: string }>({
  plannedStartAt: '',
  plannedEndAt: ''
})

const finishVisible = ref(false)
const finishTarget = ref<CampaignSessionView | null>(null)
const finishForm = reactive<{ progressChapterId: string; summary: string }>({
  progressChapterId: '',
  summary: ''
})

const editSessionVisible = ref(false)
const editSessionTarget = ref<CampaignSessionView | null>(null)
const editSessionForm = reactive<{ plannedStartAt: string; plannedEndAt: string; summary: string }>({
  plannedStartAt: '',
  plannedEndAt: '',
  summary: ''
})

const selectedSessionId = ref('')
const attendanceDraft = ref<Record<string, string>>({})

/** 已完结 / 已取消 = 只读；历史页再用 `?readonly=1` 显式锁一次。 */
const finished = computed(() => {
  const status = campaign.value?.status
  return status === 'COMPLETED' || status === 'CANCELLED'
})
const readonly = computed(() => route.query.readonly === '1' || finished.value)

/**
 * 战役是不是**暂停中**（用户 2026-12-13）。
 *
 * 暂停与进行中互斥：顶部按钮据此显示「暂停战役」或「恢复战役」。
 * 只有进行中能暂停、只有暂停中能恢复——按钮在其它状态下不渲染或禁用，
 * 后端也有同一判据（40902），前端只是不让用户点了才报错。
 */
const paused = computed(() => campaign.value?.status === 'PAUSED')
const canPause = computed(() => campaign.value?.status === 'ONGOING')

const attendanceOptions = computed(() => dict.items('ATTENDANCE_STATUS'))

/** 出勤行：后端已按「本战役在团成员」列好（没记的人 status = null），前端不再自己拼。 */
const attendanceRows = computed(() => attendance.value)

/** 已取消的场次不出现在出勤下拉里（那一场没开）。 */
const selectableSessions = computed(() => sessions.value.filter((s) => s.status !== 'CANCELLED'))

/** 场次里「最新进度章节」的 id：`session_no` 最大、且写了 `progress_chapter_id` 的那一场。 */
const latestProgressChapterId = computed(() => {
  const withProgress = sessions.value
    .filter((s) => s.progressChapterId !== null && s.progressChapterId !== '')
    .slice()
    .sort((a, b) => (b.sessionNo ?? 0) - (a.sessionNo ?? 0))
  return withProgress[0]?.progressChapterId ?? ''
})

// ---------- （契约 §64.3）：主持人「推进章节」 ----------

/**
 * **本战役当前进度章节序号**（用户口径里的 X）。
 *
 * **权威来源 = `CampaignView.currentChapterNo`**（契约 **②.5**，追加，后端由
 * `T_CAMPAIGN.current_chapter_no` 直出）。契约没给的老后端 / 字段未落地时按下面两级**过渡兜底**：
 * 1. 本页刚调过 `PUT /current-chapter` → 用响应里的 `currentChapterNo`（比推的更准）；
 * 2. 已加载场次的「最新进度章节」→ 章节号（页面本来就在展示「最新进度」，同源）。
 *
 * 取 `max`：进度**只能往前**（`40951`），所以其中最大的那个一定是真实（或至少不倒退的）进度。
 * 这样「推进完成后不刷新页面再点一次」不会把刚推进的章当成"还能推进"的候选。
 *
 * ⚠️ 兜底只是**过渡**：后端 ②.5 落地后 `campaignCurrentChapterNo` 恒有值，前两级不再参与判断。
 * 不直接读 `/board` 的理由：那个响应带着整张地图的格子（最大 200×200 = 4 万格），
 * 为一个章节号把几百 KB~数 MB 的桌面数据拉进管理页不值。
 */
const currentChapterNo = ref<number | null>(null)

/** 后端给的当前进度章节号（绑定 ②.5；字段缺失时 `null`，交给下面的兜底）。 */
const campaignCurrentChapterNo = computed<number | null>(() => campaign.value?.currentChapterNo ?? null)

/** 场次推出来的进度章节号（读不到章节列表时 `null`）。 */
const latestProgressChapterNo = computed<number | null>(() => {
  const id = latestProgressChapterId.value
  if (!id) {
    return null
  }
  const chapter = chapters.value.find((c) => c.chapterId === id)
  return chapter?.chapterNo ?? null
})

/** 页面认定的当前进度章节号：`max(②.5 字段, 本地推进回执, 场次推导)`；都没有时按开团口径 = 1。 */
const effectiveCurrentChapterNo = computed<number>(() =>
  Math.max(
    campaignCurrentChapterNo.value ?? 0,
    currentChapterNo.value ?? 0,
    latestProgressChapterNo.value ?? 0,
    1
  )
)

/**
 * 「最新进度」那一行的文案。
 *
 * 此后起按**页面认定的当前进度章节**（{@link effectiveCurrentChapterNo}）取章节名：
 * 不结束场次的「推进章节」不会写 `T_SESSION`，只看场次会在推进成功后仍显示旧章（自相矛盾）。
 * 章节列表还没读到时退回旧口径（按场次的进度章节 id 找名字），读不到就显示 —。
 */
const progressTextValue = computed(() => {
  const chapter = chapters.value.find((c) => c.chapterNo === effectiveCurrentChapterNo.value)
  if (chapter) {
    return chapter.chapterName
  }
  const id = latestProgressChapterId.value
  return id ? chapterNameById(id) : '—'
})

/**
 * 可推进的章节 = **本战役剧本章节列表里 `chapterNo > 当前进度章节`** 的那些（按序号升序）。
 *
 * 来源就是页面已有的 `chapters`（`GET /api/scenarios/{id}/chapters`，结束场次也在用它），
 * **不新造接口**；`currentChapterNo` 之后的范围由后端 `40952` 再兜一层。
 */
const advanceableChapters = computed<ChapterSummary[]>(() =>
  chapters.value
    .filter((ch) => (ch.chapterNo ?? 0) > effectiveCurrentChapterNo.value)
    .slice()
    .sort((a, b) => (a.chapterNo ?? 0) - (b.chapterNo ?? 0))
)

/** 按钮不能点的原因（空串 = 能点）；显示在按钮旁边，不做无声禁用。 */
const advanceBlockedReason = computed(() => {
  if (readonly.value) {
    return '战役已完结 / 已取消，不能再推进章节'
  }
  // 契约 §64.3：推进章节要求战役 `ONGOING`。筹备中提前禁用，免得点下去只换回一个 40902。
  const status = campaign.value?.status
  if (status && status !== 'ONGOING') {
    return '战役尚未开始（筹备中）：开团后才能推进章节'
  }
  if (chapters.value.length === 0) {
    return chapterError.value || '还没读到本战役剧本的章节列表'
  }
  if (advanceableChapters.value.length === 0) {
    return '本剧本没有比当前进度更靠后的章节（已经是最后一章），无需推进'
  }
  return ''
})

const advanceVisible = ref(false)
const advanceChapterNo = ref<number | null>(null)
const advanceActing = ref(false)
const advanceError = ref('')

function openAdvance(): void {
  if (advanceBlockedReason.value) {
    ElMessage.warning(advanceBlockedReason.value)
    return
  }
  advanceChapterNo.value = advanceableChapters.value[0]?.chapterNo ?? null
  advanceError.value = ''
  advanceVisible.value = true
}

/**
 * 「推进章节」错误码 → 可读中文（契约 §64.6）。
 *
 * 战役终态按 **2026-11-01 Lead 裁决**用 `40902`（`STATUS_TRANSITION_NOT_ALLOWED`）；
 * `40905` 是 `PLACEMENT_OVERLAPS`（落位与已有建筑重叠），**不写成"战役已完结"**。
 */
function advanceHintOf(code: number): string {
  switch (code) {
    case 40000:
      return '章节号不合法（必填、正整数、且不超过本剧本最后一章）'
    case 40300:
      return '只有店家（或管理员）能推进章节'
    case 40302:
      return '只能推进自己开的战役'
    case 40402:
      return '章节不存在，或不属于本战役所用的剧本'
    case 40411:
      return '战役不存在，或你不是它的店家 / 成员'
    case 40902:
      return '当前状态不允许这个操作（战役可能已结束）'
    case 40905:
      return '落位与已有建筑重叠'
    case 40951:
      return '章节进度只能往前推进，不能回退到更早的章'
    default:
      return ''
  }
}

function advanceErrText(e: unknown): string {
  if (e instanceof ApiError) {
    const hint = advanceHintOf(e.code)
    return `${e.message}（错误码 ${e.code}）${hint ? '，' + hint : ''}`
  }
  return e instanceof Error ? e.message : '推进章节失败，请稍后再试'
}

/**
 * 确认推进：`PUT /api/campaigns/{id}/current-chapter {chapterNo}`。
 *
 * 成功后**刷新本页数据**（成员 / 场次 / 章节重读，`campaign` 也重读）——「最新进度」要跟着变。
 * 不去动「结束场次」那条口径：推进章节是**不结束场次**的独立入口。
 */
async function submitAdvance(): Promise<void> {
  if (advanceChapterNo.value === null) {
    advanceError.value = '请选择要推进到的章节'
    return
  }
  const target = chapters.value.find((c) => c.chapterNo === advanceChapterNo.value)
  advanceActing.value = true
  advanceError.value = ''
  try {
    const result = await campaignApi.putCurrentChapter(campaignId.value, advanceChapterNo.value)
    currentChapterNo.value = result.currentChapterNo
    ElMessage.success(
      `已把战役进度推进到第 ${result.currentChapterNo} 章${target ? `（${target.chapterName}）` : ''}`
    )
    advanceVisible.value = false
    await loadAll()
  } catch (e) {
    advanceError.value = advanceErrText(e)
  } finally {
    advanceActing.value = false
  }
}

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '参数不合法——选人关键字至少 2 个字；拉人目标必须是玩家账号；结束场次的进度章节必须属于本战役所用的剧本'
    case 40300:
      return '需要店家（或管理员）账号才能管理战役'
    case 40302:
      return '只能管理自己的战役'
    case 40400:
      return '用户ID 不存在'
    case 40402:
      return '章节不存在，或不属于本战役所用的剧本'
    case 40411:
      return '战役不存在，或你不是它的店家 / 成员'
    case 40902:
      return '当前状态不允许这个操作（战役：筹备中 → 进行中 → 已完结 / 已取消；场次：计划中 → 已结束 / 已取消）'
    case 40912:
      return '这个玩家已经在战役里了（重复拉人）'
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

function fmtDateTime(v: string | null | undefined): string {
  return v ? new Date(v).toLocaleString() : '—'
}

function fmtDate(v: string | null | undefined): string {
  return v ? String(v).slice(0, 10) : '—'
}

function rangeText(start: string | null | undefined, end: string | null | undefined): string {
  if (!start && !end) {
    return '—'
  }
  return `${fmtDateTime(start)} ~ ${fmtDateTime(end)}`
}

/** 后端回的是本地 timestamp 字符串；喂给 el-date-picker 前把毫秒 / 时区后缀削掉，免得控件解析不出来。 */
function toPickerValue(v: string | null | undefined): string {
  if (!v) {
    return ''
  }
  const matched = /^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})/.exec(v)
  return matched ? matched[1] : v
}

function chapterNameById(chapterId: string | null | undefined): string {
  if (!chapterId) {
    return '—'
  }
  return chapters.value.find((c) => c.chapterId === chapterId)?.chapterName ?? chapterId
}

/** 进度章节优先用后端 join 出来的名字，没有再本地按章节ID找。 */
function sessionProgressText(s: CampaignSessionView): string {
  if (!s.progressChapterId) {
    return '—'
  }
  return s.progressChapterName || chapterNameById(s.progressChapterId)
}

function chapterLabel(ch: ChapterSummary): string {
  return `第 ${ch.chapterNo ?? '?'} 章 · ${ch.chapterName}`
}

function sessionOptionLabel(s: CampaignSessionView): string {
  return `第 ${s.sessionNo} 场（${dict.label('SESSION_STATUS', s.status)}）`
}

function playerLabel(p: PlayerBriefView): string {
  return `${p.nickname ?? '（无昵称）'} · ${p.loginName}`
}

function campaignStatusTag(status: string): TagType {
  if (status === 'ONGOING') {
    return 'success'
  }
  if (status === 'COMPLETED') {
    return 'info'
  }
  if (status === 'CANCELLED') {
    return 'danger'
  }
  return 'primary'
}

function sessionStatusTag(status: string): TagType {
  if (status === 'FINISHED') {
    return 'success'
  }
  if (status === 'CANCELLED') {
    return 'danger'
  }
  return 'primary'
}

function memberStatusTag(status: string): TagType {
  return status === 'ACTIVE' ? 'success' : 'info'
}

function attendanceTag(status: string | null): TagType {
  if (status === 'PRESENT') {
    return 'success'
  }
  if (status === 'LATE') {
    return 'warning'
  }
  if (status === 'ABSENT') {
    return 'danger'
  }
  return 'info'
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

async function loadMembers(): Promise<void> {
  try {
    members.value = (await campaignApi.members(campaignId.value)) ?? []
  } catch (e) {
    members.value = []
    fail(e)
  }
}

async function loadSessions(): Promise<void> {
  try {
    sessions.value = (await campaignApi.sessions(campaignId.value)) ?? []
  } catch (e) {
    sessions.value = []
    fail(e)
  }
}

/** 结束场次要选「进度章节」，所以要本战役剧本的章节列表（剧本在书架上，店家读得到）。 */
async function loadChapters(scenarioId: string): Promise<void> {
  chapterError.value = ''
  try {
    chapters.value = (await scenarioApi.listChapters(scenarioId)) ?? []
  } catch (e) {
    chapters.value = []
    chapterError.value = `读不到本战役剧本的章节列表，结束场次时无法选择进度章节：${errText(e)}`
  }
}

/**
 * **世界观（剧本发布快照）**（批次 159 / 契约 §149.5）：只读，数据源是剧本发布时冻结的快照，
 * **不回查实际世界观**（剧本归档 / 改名 / 停用 / 转让都不影响这里的内容）。
 *
 * 与页面其它区块**并行读**、**失败不阻断**：读不到只在世界观卡片里留错误并弹一条警告，
 * 成员 / 场次 / 出勤照常可用。`null` = 该剧本发布时没有冻结世界观（不是 404）。
 */
async function loadWorldview(): Promise<void> {
  worldview.value = null
  worldviewError.value = ''
  worldviewLoading.value = true
  try {
    worldview.value = await campaignApi.worldview(campaignId.value)
  } catch (e) {
    // 只提示不阻断：这一块读不到不影响战役详情其它区块
    worldviewError.value = errText(e)
    ElMessage.warning(`世界观（剧本发布快照）读取失败：${worldviewError.value}`)
  } finally {
    worldviewLoading.value = false
  }
}

async function refreshCampaign(): Promise<void> {
  try {
    campaign.value = await campaignApi.get(campaignId.value)
  } catch (e) {
    errorText.value = errText(e)
  }
}

async function loadAll(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    const detail = await campaignApi.get(campaignId.value)
    campaign.value = detail
    await Promise.all([loadMembers(), loadSessions(), loadChapters(detail.scenarioId), loadWorldview()])
  } catch (e) {
    campaign.value = null
    members.value = []
    sessions.value = []
    worldview.value = null
    worldviewError.value = ''
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

/**
 * 出勤：读这一场（后端列出在团成员，没记的人 status = null）。
 * 读不到时**降级但不挡录入**——用本战役在团成员自己铺一份"未记录"的行。
 */
async function loadAttendance(): Promise<void> {
  attendanceError.value = ''
  attendance.value = []
  const sessionId = selectedSessionId.value
  if (!sessionId) {
    attendanceDraft.value = {}
    return
  }
  try {
    attendance.value = (await campaignApi.attendance(sessionId)) ?? []
  } catch (e) {
    attendance.value = members.value
      .filter((m) => m.status === 'ACTIVE')
      .map((m) => ({
        attendanceId: null,
        sessionId,
        userId: m.userId,
        loginName: m.loginName,
        nickname: m.nickname,
        status: null,
        createdAt: null,
        updatedAt: null
      }))
    attendanceError.value = `本场已记录的出勤读不出来，下面按「未记录」显示（保存仍可用）：${errText(e)}`
  }
  primeAttendanceDraft()
}

function primeAttendanceDraft(): void {
  const draft: Record<string, string> = {}
  for (const row of attendance.value) {
    draft[row.userId] = row.status ?? ''
  }
  attendanceDraft.value = draft
}

function openEdit(): void {
  const c = campaign.value
  if (!c) {
    return
  }
  editForm.campaignName = c.campaignName
  editForm.summary = c.summary ?? ''
  editForm.playerLimit = c.playerLimit ?? undefined
  editForm.startDate = c.startDate ? String(c.startDate).slice(0, 10) : ''
  editForm.endDate = c.endDate ? String(c.endDate).slice(0, 10) : ''
  editVisible.value = true
}

async function doEdit(): Promise<void> {
  const name = editForm.campaignName.trim()
  if (!name) {
    ElMessage.warning('请填写战役名称')
    return
  }
  await run(async () => {
    campaign.value = await campaignApi.update(campaignId.value, {
      campaignName: name,
      summary: editForm.summary.trim(),
      playerLimit: editForm.playerLimit ?? undefined,
      startDate: editForm.startDate || undefined,
      endDate: editForm.endDate || undefined
    })
    ElMessage.success('战役信息已保存')
    editVisible.value = false
  })
}

function openAdd(): void {
  addUserId.value = ''
  selectedPlayer.value = null
  playerOptions.value = []
  playerSearchError.value = ''
  addCardId.value = ''
  cardOptions.value = []
  addVisible.value = true
}

/**
 * 选人：`GET /api/players?keyword=`（登录即可；关键字 ≥ 2 字、最多 20 条；**只返回玩家**）。
 * 因为入口本身就只给玩家，"选到店家/管理员"从根上不会发生。
 */
async function searchPlayers(keyword: string): Promise<void> {
  playerSearchError.value = ''
  const kw = (keyword ?? '').trim()
  if (kw.length < 2) {
    playerOptions.value = []
    playerSearchError.value = '至少输入 2 个字（登录名或昵称）才能搜人'
    return
  }
  playerSearching.value = true
  try {
    playerOptions.value = (await playerApi.search(kw)) ?? []
    if (playerOptions.value.length === 0) {
      playerSearchError.value = '没有匹配的玩家账号（这里只搜玩家，不含店家 / 管理员）'
    }
  } catch (e) {
    playerOptions.value = []
    playerSearchError.value = errText(e)
  } finally {
    playerSearching.value = false
  }
}

function onPlayerPicked(userId: string): void {
  selectedPlayer.value = playerOptions.value.find((p) => p.userId === userId) ?? null
  addCardId.value = ''
  cardOptions.value = []
  if (userId) {
    void loadPlayerCards(userId)
  }
}

/** 搜到玩家后拉他的角色卡候选（只列已启用、且还没在本战役里的玩家卡）。 */
async function loadPlayerCards(userId: string): Promise<void> {
  cardLoading.value = true
  try {
    cardOptions.value = (await campaignCharacterApi.playerCards(campaignId.value, userId)) ?? []
    if (cardOptions.value.length === 0) {
      playerSearchError.value = '这个玩家没有可拉进本战役的角色卡（未启用 / 已在本战役里）'
    }
  } catch (e) {
    cardOptions.value = []
    playerSearchError.value = errText(e)
  } finally {
    cardLoading.value = false
  }
}

/** 角色卡候选的副标题：等级（候选已排除「拉进来会停用」的卡）。 */
function cardOptionNote(card: PlayerCardCandidateView): string {
  return card.level === null || card.level === undefined ? '等级 —' : `等级 ${card.level}`
}

/** 拉人：**只有店家能做**；目标必须是玩家（选人接口只返回玩家账号）。 */
async function doAddMember(): Promise<void> {
  const userId = addUserId.value.trim()
  if (!userId) {
    ElMessage.warning('请先在下面的下拉里选中一个玩家账号')
    return
  }
  const card = cardOptions.value.find((c) => c.characterId === addCardId.value)
  if (!card) {
    ElMessage.warning('请选中一张要拉进战役的角色卡')
    return
  }
  await run(async () => {
    try {
      await campaignApi.addMember(campaignId.value, userId)
    } catch (e) {
      // 已经在团（40912）：不当作失败——本次动作的主目的是把选中的卡拉进来
      if (!(e instanceof ApiError && e.code === 40912)) {
        throw e
      }
    }
    const added = await campaignCharacterApi.add(campaignId.value, card.characterId)
    const who = selectedPlayer.value?.nickname ?? selectedPlayer.value?.loginName ?? userId
    ElMessage.success(
      added.status === 'ACTIVE'
        ? `已把「${who}」和角色卡「${card.characterName ?? card.characterId}」拉进战役`
        : `已把「${who}」和角色卡「${card.characterName ?? card.characterId}」拉进战役（该卡先停用）`
    )
    addVisible.value = false
    addUserId.value = ''
    selectedPlayer.value = null
    addCardId.value = ''
    cardOptions.value = []
    await loadMembers()
    await refreshCampaign()
  })
}

function doRemoveMember(row: CampaignMemberView): void {
  void confirmThen(
    `确定把「${row.nickname ?? row.loginName ?? row.userId}」移出战役吗？移出后他的成员状态变为「已退团」——**记录不会被删除**（改状态不是删记录），他将看不到本战役。`,
    async () => {
      await campaignApi.removeMember(campaignId.value, row.memberId)
      ElMessage.success('已移出（状态改为「已退团」，记录保留）')
      await loadMembers()
      await refreshCampaign()
    }
  )
}

// ---------- 玩家仓库弹窗（· 契约 §31.3 / §31.4 / §31.8，D34）----------

/**
 * 店家的入口在「战役成员」每行：打开共用 `StaffWarehouseDialog`（传成员 `userId`）。
 * **组闸由后端判**（与校验 46 同源）：店家只能操作本组玩家，跨组 `40925`、组停用 `40902`；
 * 管理员侧对应入口在「账号管理」，不受组限制。
 */
const warehouseVisible = ref(false)
const warehouseUserId = ref('')
const warehouseWho = ref('')

function openWarehouse(row: CampaignMemberView): void {
  warehouseUserId.value = row.userId
  warehouseWho.value = `${row.nickname ?? row.loginName ?? row.userId}（${row.loginName ?? row.userId}）`
  warehouseVisible.value = true
}

function openCreateSession(): void {
  sessionForm.plannedStartAt = ''
  sessionForm.plannedEndAt = ''
  createSessionVisible.value = true
}

async function doCreateSession(): Promise<void> {
  await run(async () => {
    await campaignApi.createSession(campaignId.value, {
      plannedStartAt: sessionForm.plannedStartAt || undefined,
      plannedEndAt: sessionForm.plannedEndAt || undefined
    })
    ElMessage.success('已排一场（场次号 = 该战役已有最大 + 1）')
    createSessionVisible.value = false
    await loadSessions()
    await refreshCampaign()
  })
}

function doStartSession(row: CampaignSessionView): void {
  void confirmThen(
    `确定「开始」第 ${row.sessionNo} 场吗？开始后会写入实际开始时间（状态仍是「计划中」），且**没有"撤销开始"**（要终止只能用「取消本场」）。`,
    async () => {
      await campaignApi.startSession(row.sessionId)
      ElMessage.success('本场已开始（已写入实际开始时间）')
      await loadSessions()
    }
  )
}

function openFinish(row: CampaignSessionView): void {
  finishTarget.value = row
  // 进度默认沿用「最近一次有进度的场次」的章节，省一次手选（仍可清空 = 本场没推进）
  finishForm.progressChapterId = row.progressChapterId ?? latestProgressChapterId.value ?? ''
  finishForm.summary = row.summary ?? ''
  finishVisible.value = true
}

/** 改计划时间 / 纪要（`PUT /api/sessions/{id}`）——排错时间不用「取消 + 重排」。 */
function openEditSession(row: CampaignSessionView): void {
  editSessionTarget.value = row
  editSessionForm.plannedStartAt = toPickerValue(row.plannedStartAt)
  editSessionForm.plannedEndAt = toPickerValue(row.plannedEndAt)
  editSessionForm.summary = row.summary ?? ''
  editSessionVisible.value = true
}

async function doEditSession(): Promise<void> {
  const target = editSessionTarget.value
  if (!target) {
    return
  }
  await run(async () => {
    await campaignApi.updateSession(target.sessionId, {
      plannedStartAt: editSessionForm.plannedStartAt || undefined,
      plannedEndAt: editSessionForm.plannedEndAt || undefined,
      summary: editSessionForm.summary.trim() || undefined
    })
    ElMessage.success('场次已更新')
    editSessionVisible.value = false
    await loadSessions()
  })
}

/** 结束场次：进度章节与纪要**都可选**（§14.6），前端不拦。 */
async function doFinishSession(): Promise<void> {
  const target = finishTarget.value
  if (!target) {
    return
  }
  await run(async () => {
    await campaignApi.finishSession(target.sessionId, {
      progressChapterId: finishForm.progressChapterId || undefined,
      summary: finishForm.summary.trim() || undefined
    })
    ElMessage.success('本场已结束（已写入实际结束时间；进度与纪要按填写的保存）')
    finishVisible.value = false
    await loadSessions()
  })
}

function doCancelSession(row: CampaignSessionView): void {
  void confirmThen(
    `确定取消第 ${row.sessionNo} 场吗？取消后本场状态变为「已取消」，**记录保留**，且不会再出现在出勤下拉里。`,
    async () => {
      await campaignApi.cancelSession(row.sessionId)
      ElMessage.success('本场已取消')
      await loadSessions()
    }
  )
}

async function saveAttendance(): Promise<void> {
  const sessionId = selectedSessionId.value
  if (!sessionId) {
    ElMessage.warning('请先选择一场')
    return
  }
  const records = Object.entries(attendanceDraft.value)
    .filter(([, status]) => status !== '')
    .map(([userId, status]) => ({ userId, status }))
  if (records.length === 0) {
    ElMessage.warning('还没有给任何成员选择出勤状态')
    return
  }
  await run(async () => {
    const saved = await campaignApi.saveAttendance(sessionId, records)
    attendance.value = saved ?? attendance.value
    attendanceError.value = ''
    ElMessage.success(`已记录本场出勤（${records.length} 人）`)
    primeAttendanceDraft()
  })
}

function doFinishCampaign(): void {
  const c = campaign.value
  if (!c) {
    return
  }
  void confirmThen(
    `确定结束战役「${c.campaignName}」吗？后果：状态变为「已完结」并写入结团日期；**之后不能再拉人 / 排场次 / 开始场次**；战役会出现在「历史战役」里。已记录的成员、场次、出勤都会保留。`,
    async () => {
      campaign.value = await campaignApi.finish(campaignId.value)
      ElMessage.success('战役已完结（可在「历史战役」里回看）')
    }
  )
}

/**
 * 暂停 / 恢复战役（用户 2026-12-13）：暂停后所有角色都不能再行动，恢复后可以继续。
 *
 * 为什么不做二次确认：暂停可随时恢复，不产生不可逆后果（与结束 / 取消不同）。
 * 那两条要确认是因为「结束」写结团日期、「取消」之后本战役不能再使用。
 */
async function doTogglePause(): Promise<void> {
  const c = campaign.value
  if (!c) {
    return
  }
  // 先记下「点之前」的状态：赋值之后 paused 已经是**新**状态，用它判定会把提示说反。
  const wasPaused = paused.value
  acting.value = true
  try {
    campaign.value = wasPaused
      ? await campaignApi.resume(campaignId.value)
      : await campaignApi.pause(campaignId.value)
    ElMessage.success(wasPaused ? '战役已恢复：角色可以继续行动' : '战役已暂停：所有角色都不能再行动')
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    acting.value = false
  }
}

function doCancelCampaign(): void {
  const c = campaign.value
  if (!c) {
    return
  }
  void confirmThen(
    `确定取消战役「${c.campaignName}」吗？后果：状态变为「已取消」；成员与场次记录都保留（改状态不是删记录）；它也会出现在「历史战役」里，但本战役不能再使用。`,
    async () => {
      campaign.value = await campaignApi.cancel(campaignId.value)
      ElMessage.success('战役已取消')
    }
  )
}

// ---------- AI 托管配置弹窗（契约 §46.8；加自动轮转）----------
//
// 口径（契约 §46.7 / 业务规则 §18.2 / §51.2 / §51.6）：
// 1. **默认全审**：本弹窗里没勾的类别 / NPC 都仍要人审；
// 2. 审核粒度 = 内容类别 + 指定 NPC **叠加**，两者同时命中时**指定 NPC 优先**；
// 3. 保存 = **整体替换**（`rules` 里没有的旧规则被后端删除），所以这里只按当前勾选重建；
// 4. `aiEnabled` 是战役开关；`aiCenterEnabled` 是**后端配置项**（`app.ai-center`）是否就绪，只读展示；
// 5. **自动轮转**（§51.6）也是整体替换的一部分：开关 + 间隔秒数 1..60（缺省 3），
//    关掉 = 不自动发起（主持人仍可手动发起）；开着时由后端调度器按 §51.2 规则发起。
const aiConfigVisible = ref(false)
const aiConfigLoading = ref(false)
const aiConfigSaving = ref(false)
const aiConfigError = ref('')
const aiConfigHint = ref('')
const aiConfig = ref<AiConfigView | null>(null)
const aiConfigForm = reactive<{
  aiEnabled: boolean
  autoRotationEnabled: boolean
  autoRotationIntervalSeconds: number
  note: string
}>({ aiEnabled: false, autoRotationEnabled: false, autoRotationIntervalSeconds: 3, note: '' })
/** 内容类别自动通过（只保存勾上的；未勾 = 仍人审）。元素 = 字典 `AI_ACTION_TYPE` 码值。 */
const aiActionRules = ref<string[]>([])
/** 指定 NPC 自动通过（`characterId` 列表）。 */
const aiNpcRules = ref<string[]>([])
/** 本战役角色卡里的 NPC（规则「指定 NPC」下拉的数据源）。 */
const aiCampaignNpcs = ref<CampaignCharacterView[]>([])
const aiActionItems = computed(() => dict.items('AI_ACTION_TYPE'))

/** 从后端配置视图还原表单（保存成功后也用它回填，保证「显示 = 库里的」）。 */
function fillAiConfigForm(config: AiConfigView): void {
  aiConfigForm.aiEnabled = config.aiEnabled === true
  // 旧库 / 旧后端没有这两字段时按契约缺省值兜底（false / 3）
  aiConfigForm.autoRotationEnabled = config.autoRotationEnabled === true
  const interval = Number(config.autoRotationIntervalSeconds)
  aiConfigForm.autoRotationIntervalSeconds = Number.isFinite(interval) && interval >= 1 && interval <= 60 ? interval : 3
  aiConfigForm.note = config.note ?? ''
  const actionRules: Record<string, boolean> = {}
  const npcRules: string[] = []
  for (const rule of config.rules ?? []) {
    if (rule.scopeType === 'ACTION_TYPE') {
      actionRules[rule.scopeValue] = rule.autoApprove === true
    } else if (rule.scopeType === 'CHARACTER' && rule.autoApprove === true) {
      npcRules.push(rule.scopeValue)
    }
  }
  aiActionRules.value = Object.keys(actionRules).filter((code) => actionRules[code])
  aiNpcRules.value = npcRules
}

async function openAiConfig(): Promise<void> {
  aiConfigVisible.value = true
  aiConfigLoading.value = true
  aiConfigError.value = ''
  aiConfigHint.value = ''
  aiConfig.value = null
  try {
    const [config, chars] = await Promise.all([
      aiApi.config(campaignId.value),
      campaignCharacterApi.list(campaignId.value)
    ])
    aiConfig.value = config
    fillAiConfigForm(config)
    aiCampaignNpcs.value = (chars ?? []).filter((c) => c.characterKind === 'NPC')
  } catch (e) {
    aiConfigError.value = errText(e)
  } finally {
    aiConfigLoading.value = false
  }
}

/** 保存 = 把当前勾选重建成规则数组（内容类别在前、指定 NPC 在后），整体替换。 */
async function saveAiConfig(): Promise<void> {
  aiConfigError.value = ''
  aiConfigHint.value = ''
  const rules: {
    scopeType: string
    scopeValue: string
    autoApprove: boolean
  }[] = []
  for (const item of aiActionItems.value) {
    if (aiActionRules.value.includes(item.itemCode)) {
      rules.push({ scopeType: 'ACTION_TYPE', scopeValue: item.itemCode, autoApprove: true })
    }
  }
  for (const characterId of aiNpcRules.value) {
    rules.push({ scopeType: 'CHARACTER', scopeValue: characterId, autoApprove: true })
  }
  aiConfigSaving.value = true
  try {
    const saved = await aiApi.saveConfig(campaignId.value, {
      aiEnabled: aiConfigForm.aiEnabled,
      // （§51.5）：PUT 是整体替换，这两字段不传就等于关轮转 / 回到缺省 3 秒
      autoRotationEnabled: aiConfigForm.autoRotationEnabled,
      autoRotationIntervalSeconds: aiConfigForm.autoRotationIntervalSeconds,
      note: aiConfigForm.note.trim(),
      rules
    })
    aiConfig.value = saved
    fillAiConfigForm(saved)
    aiConfigHint.value =
      `已保存：托管${saved.aiEnabled ? '已开启' : '已关闭'}，` +
      `自动轮转${saved.autoRotationEnabled ? `已开启（每 ${saved.autoRotationIntervalSeconds} 秒）` : '已关闭'}，` +
      `审核规则 ${saved.rules?.length ?? 0} 条（整体替换）`
    ElMessage.success(aiConfigHint.value)
  } catch (e) {
    aiConfigError.value = errText(e)
  } finally {
    aiConfigSaving.value = false
  }
}

// watch 而不是 onMounted：详情页之间跳转时组件会复用，只有路由参数会变
watch(
  () => campaignId.value,
  () => {
    void dict.load()
    if (!isShop.value) {
      return
    }
    void loadAll()
  },
  { immediate: true }
)
</script>

<template>
  <div v-if="!isShop" class="page">
    <el-card>
      <el-empty description="这是店家侧的战役管理页。玩家请在「我的战役」里查看自己参加的战役。" />
    </el-card>
  </div>

  <div v-else class="page">
    <el-card v-loading="loading">
      <template #header>
        <div class="card-header">
          <span>{{ campaign?.campaignName ?? '战役详情' }}<el-text size="small" type="info" class="title-hint">（管理：成员 / 场次 / 出勤）</el-text></span>
          <div class="actions">
            <el-button data-testid="back-to-campaign-board" @click="router.push(`/campaigns/${campaignId}`)">
              返回战役桌面
            </el-button>
            <el-button @click="router.push('/campaigns')">返回战役列表</el-button>
            <el-button @click="router.push('/campaigns/history')">历史战役</el-button>
            <el-button
              data-testid="enter-campaign-characters"
              @click="router.push(`/campaigns/${campaignId}/characters`)"
            >
              战役角色卡
            </el-button>
            <!-- 批次 52（§57.7）：战斗台独立页已删，战斗主持动作并入战役桌面「主持」区 -->
            <!-- 批次 39（契约 §46.8 / D28）：AI 待审队列 + 托管配置 -->
            <el-button data-testid="campaign-ai-review" @click="router.push(`/campaigns/${campaignId}/ai-review`)">
              待审队列
            </el-button>
            <el-button data-testid="campaign-ai-config" @click="openAiConfig">AI 托管</el-button>
            <!--
              批次 64（契约 §64.3）：主持人**不结束场次**也能推进章节。
              只有店家 / 管理员可见——本页本身已经按 `isShop` 整页挡住玩家（上面那个 `v-if="!isShop"` 分支）。
            -->
            <el-button
              type="primary"
              plain
              :disabled="!!advanceBlockedReason"
              data-testid="campaign-advance-chapter"
              @click="openAdvance"
            >
              推进章节
            </el-button>
            <el-button :disabled="readonly" @click="openEdit">编辑信息</el-button>
            <!--
              暂停 / 恢复（用户 2026-12-13）：一个按钮两种状态。
              暂停后所有角色都不能再行动；恢复后可继续。
            -->
            <el-button
              v-if="!readonly && (canPause || paused)"
              :type="paused ? 'success' : 'primary'"
              :loading="acting"
              data-testid="campaign-pause-toggle"
              @click="doTogglePause"
            >
              {{ paused ? '恢复战役' : '暂停战役' }}
            </el-button>
            <el-button v-if="!readonly" type="warning" :loading="acting" @click="doFinishCampaign">
              结束战役
            </el-button>
            <el-button v-if="!readonly" type="danger" :loading="acting" @click="doCancelCampaign">
              取消战役
            </el-button>
          </div>
        </div>
      </template>

      <el-alert
        v-if="readonly"
        type="info"
        :closable="false"
        title="这是只读回看（已完结 / 已取消的战役）：所有写操作都已隐藏。"
        class="alert"
      />
      <!-- 批次 64（契约 §64.3）：「推进章节」不能点时必须**说清原因**，不做无声禁用 -->
      <el-alert
        v-if="campaign && !loading && advanceBlockedReason"
        :title="`「推进章节」不可用：${advanceBlockedReason}`"
        type="info"
        :closable="false"
        class="alert"
        data-testid="campaign-advance-chapter-blocked"
      />
      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

      <el-descriptions v-if="campaign" :column="3" border>
        <el-descriptions-item label="战役名称">{{ campaign?.campaignName }}</el-descriptions-item>
        <el-descriptions-item label="状态">
          <el-tag :type="campaignStatusTag(campaign?.status ?? '')">
            {{ dict.label('CAMPAIGN_STATUS', campaign?.status) }}
          </el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="所用剧本">
          {{ campaign?.scenarioName ?? campaign?.scenarioId }}
        </el-descriptions-item>
        <el-descriptions-item label="开团日期">{{ fmtDate(campaign?.startDate) }}</el-descriptions-item>
        <el-descriptions-item label="结团日期">{{ fmtDate(campaign?.endDate) }}</el-descriptions-item>
        <el-descriptions-item label="计划人数">{{ campaign?.playerLimit ?? '—' }}</el-descriptions-item>
        <el-descriptions-item label="成员数">
          {{ campaign?.memberCount ?? members.length }}
        </el-descriptions-item>
        <el-descriptions-item label="场次数">
          {{ campaign?.sessionCount ?? sessions.length }}
        </el-descriptions-item>
        <el-descriptions-item label="下一场">{{ fmtDateTime(campaign?.nextSessionAt) }}</el-descriptions-item>
        <el-descriptions-item label="最新进度">{{ progressTextValue }}</el-descriptions-item>
        <el-descriptions-item label="创建时间">{{ fmtDateTime(campaign?.createdAt) }}</el-descriptions-item>
        <el-descriptions-item label="更新时间">{{ fmtDateTime(campaign?.updatedAt) }}</el-descriptions-item>
        <el-descriptions-item label="战役简介" :span="3">{{ campaign?.summary || '—' }}</el-descriptions-item>
        <el-descriptions-item label="战役ID" :span="3">{{ campaign?.campaignId }}</el-descriptions-item>
      </el-descriptions>
      <el-empty v-else-if="!loading" description="战役不存在，或者你不是它的店家 / 成员（40411）。" />
    </el-card>

    <!--
      批次 159（契约 §149.5）：**只读**「世界观（剧本发布快照）」。
      数据源 = 剧本发布时冻结的快照（`T_SCENARIO_WORLDVIEW_SNAPSHOT`），**不回查实际世界观**；
      没有快照 → `data = null` → 空态。只读，没有任何编辑 / 换挂入口（换挂在剧本侧）。
    -->
    <el-card v-if="campaign" v-loading="worldviewLoading" data-testid="campaign-worldview">
      <template #header>
        <span>世界观（剧本发布快照）<el-text size="small" type="info" class="title-hint">（只读）</el-text></span>
      </template>
      <template v-if="worldview">
        <div class="worldview-head">
          <div class="worldview-title" data-testid="campaign-worldview-title">
            {{ worldview.title || '（无标题）' }}
          </div>
          <el-text v-if="worldview.snapshotAt" size="small" type="info">
            快照时间：{{ fmtDateTime(worldview.snapshotAt) }}
          </el-text>
        </div>
        <div class="worldview-content" data-testid="campaign-worldview-content">{{ worldview.content || '（正文为空）' }}</div>
      </template>
      <el-empty
        v-else-if="!worldviewLoading"
        description="本剧本发布时没有冻结世界观"
        data-testid="campaign-worldview-empty"
      />
      <el-text
        v-if="!worldviewLoading && worldviewError"
        size="small"
        type="warning"
        class="worldview-error"
        data-testid="campaign-worldview-error"
      >
        {{ worldviewError }}
      </el-text>
    </el-card>

    <el-card v-if="campaign">
      <el-tabs v-model="activeTab">
        <!-- ---------------- 成员 ---------------- -->
        <el-tab-pane label="成员" name="members">
          <div class="row">
            <el-text size="small" type="info" class="grow">
              拉人**只能店家操作**（没有玩家自助报名入口）；选人接口只返回玩家账号，所以不会选到店家 / 管理员。
            </el-text>
            <el-button :loading="loading" @click="loadMembers">刷新</el-button>
            <el-button type="primary" :disabled="readonly" @click="openAdd">拉人进战役</el-button>
          </div>

          <el-table v-loading="loading" :data="members" border>
            <el-table-column label="昵称" min-width="180">
              <template #default="{ row }">
                <div class="name-cell">
                  <span>{{ row.nickname ?? '（无昵称）' }}</span>
                  <!-- D36（§28.4）：昵称下方灰色小字 user_id（32 位主键），点击复制；取响应里的 userId。 -->
                  <CopyableIdText :value="row.userId" testid="campaign-member-user-id" name="用户ID" />
                </div>
              </template>
            </el-table-column>
            <el-table-column label="登录名" min-width="140">
              <template #default="{ row }">{{ row.loginName ?? '—' }}</template>
            </el-table-column>
            <el-table-column label="用户ID" min-width="200" prop="userId" />
            <el-table-column label="成员状态" width="110">
              <template #default="{ row }">
                <el-tag :type="memberStatusTag(row.status)">
                  {{ dict.label('CAMPAIGN_MEMBER_STATUS', row.status) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="加入时间" width="180">
              <template #default="{ row }">{{ fmtDateTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="170" fixed="right">
              <template #default="{ row }">
                <el-button
                  v-if="row.status === 'ACTIVE'"
                  link
                  type="danger"
                  :disabled="readonly"
                  @click="doRemoveMember(row)"
                >
                  移出
                </el-button>
                <!-- 批次 24（§31.3 / §31.8）：店家对本组玩家的仓库操作（容量 / 已占 / 调容量 / 发放）。
                     组闸由后端判：跨组 40925、组停用 40902。 -->
                <el-button
                  v-if="!readonly"
                  link
                  type="primary"
                  data-testid="campaign-member-warehouse"
                  @click="openWarehouse(row)"
                >
                  仓库
                </el-button>
                <el-text v-if="row.status !== 'ACTIVE'" size="small" type="info">
                  {{ dict.label('CAMPAIGN_MEMBER_STATUS', row.status) }}
                </el-text>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty description="还没有成员。点右上角「拉人进战役」，按登录名 / 昵称搜玩家。" />
            </template>
          </el-table>
        </el-tab-pane>

        <!-- ---------------- 场次 ---------------- -->
        <el-tab-pane label="场次" name="sessions">
          <div class="row">
            <el-text size="small" type="info" class="grow">
              场次号由后端按「该战役已有最大 + 1」生成；「开始」后状态仍是「计划中」，用「已开始」标签区分。
            </el-text>
            <el-button :loading="loading" @click="loadSessions">刷新</el-button>
            <el-button type="primary" :disabled="readonly" @click="openCreateSession">排新场次</el-button>
          </div>

          <el-table v-loading="loading" :data="sessions" border>
            <el-table-column label="场次" width="80">
              <template #default="{ row }">第 {{ row.sessionNo }} 场</template>
            </el-table-column>
            <el-table-column label="计划时间" min-width="220">
              <template #default="{ row }">{{ rangeText(row.plannedStartAt, row.plannedEndAt) }}</template>
            </el-table-column>
            <el-table-column label="实际时间" min-width="220">
              <template #default="{ row }">{{ rangeText(row.actualStartAt, row.actualEndAt) }}</template>
            </el-table-column>
            <el-table-column label="状态" width="150">
              <template #default="{ row }">
                <el-tag :type="sessionStatusTag(row.status)">
                  {{ dict.label('SESSION_STATUS', row.status) }}
                </el-tag>
                <el-tag
                  v-if="row.actualStartAt && !row.actualEndAt && row.status === 'PLANNED'"
                  type="warning"
                  class="inline-tag"
                >
                  进行中
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="进度章节" min-width="160">
              <template #default="{ row }">{{ sessionProgressText(row) }}</template>
            </el-table-column>
            <el-table-column label="本场纪要" min-width="200">
              <template #default="{ row }">
                <el-text v-if="row.summary" size="small">{{ row.summary }}</el-text>
                <el-text v-else size="small" type="info">—</el-text>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="230" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" :disabled="readonly" @click="openEditSession(row)">
                  改计划
                </el-button>
                <el-button
                  v-if="row.status === 'PLANNED' && !row.actualStartAt"
                  link
                  type="primary"
                  :disabled="readonly"
                  @click="doStartSession(row)"
                >
                  开始
                </el-button>
                <el-button
                  v-if="row.status === 'PLANNED'"
                  link
                  type="success"
                  :disabled="readonly"
                  @click="openFinish(row)"
                >
                  结束
                </el-button>
                <el-button
                  v-if="row.status === 'PLANNED'"
                  link
                  type="danger"
                  :disabled="readonly"
                  @click="doCancelSession(row)"
                >
                  取消
                </el-button>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty description="还没有场次。点右上角「排新场次」。" />
            </template>
          </el-table>
        </el-tab-pane>

        <!-- ---------------- 出勤 ---------------- -->
        <el-tab-pane label="出勤" name="attendance">
          <div class="row">
            <el-select
              v-model="selectedSessionId"
              placeholder="先选一场"
              class="filter"
              @change="loadAttendance"
            >
              <el-option
                v-for="s in selectableSessions"
                :key="s.sessionId"
                :label="sessionOptionLabel(s)"
                :value="s.sessionId"
              />
            </el-select>
            <el-button :loading="loading" @click="loadAttendance">刷新</el-button>
            <el-button
              type="primary"
              :loading="acting"
              :disabled="!selectedSessionId || readonly"
              @click="saveAttendance"
            >
              保存本场出勤
            </el-button>
          </div>

          <el-alert
            type="info"
            :closable="false"
            title="只会给「本战役成员」记出勤（校验第 6 条）；列表由后端按在团成员给出，没记的人是「未记录」。只提交已选状态的行。"
            class="alert"
          />
          <el-alert v-if="attendanceError" type="warning" :title="attendanceError" :closable="false" class="alert" />

          <el-empty v-if="!selectedSessionId" description="先选一场，再逐人记出勤（到场 / 迟到 / 缺席 / 请假）。" />
          <el-table v-else v-loading="loading" :data="attendanceRows" border>
            <el-table-column label="玩家" min-width="140">
              <template #default="{ row }">{{ row.nickname ?? '（无昵称）' }}</template>
            </el-table-column>
            <el-table-column label="登录名" min-width="140">
              <template #default="{ row }">{{ row.loginName ?? '—' }}</template>
            </el-table-column>
            <el-table-column label="用户ID" min-width="200" prop="userId" />
            <el-table-column label="已记录" width="120">
              <template #default="{ row }">
                <el-tag v-if="row.status" :type="attendanceTag(row.status)">
                  {{ dict.label('ATTENDANCE_STATUS', row.status) }}
                </el-tag>
                <el-text v-else size="small" type="info">未记录</el-text>
              </template>
            </el-table-column>
            <el-table-column label="本场出勤" width="180">
              <template #default="{ row }">
                <el-select
                  v-model="attendanceDraft[row.userId]"
                  placeholder="未记录"
                  class="status-select"
                  :disabled="readonly"
                >
                  <el-option
                    v-for="opt in attendanceOptions"
                    :key="opt.itemCode"
                    :label="opt.itemLabel"
                    :value="opt.itemCode"
                  />
                </el-select>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty description="这场还没有可记的出勤对象（本战役没有在团成员）。先到「成员」页拉人。" />
            </template>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- ---------------- 编辑战役 ---------------- -->
    <el-dialog v-model="editVisible" title="编辑战役信息" width="640px">
      <el-text size="small" type="info">所用剧本不能改（会让已有场次的进度章节悬空；要换剧本请新建战役）。</el-text>
      <el-form label-width="100px" class="form-top">
        <el-form-item label="战役名称">
          <el-input v-model="editForm.campaignName" placeholder="必填，≤ 200 字" />
        </el-form-item>
        <el-form-item label="计划人数">
          <el-input-number v-model="editForm.playerLimit" :min="1" :max="999" />
        </el-form-item>
        <el-form-item label="开团日期">
          <el-date-picker v-model="editForm.startDate" type="date" value-format="YYYY-MM-DD" placeholder="可选" />
        </el-form-item>
        <el-form-item label="结团日期">
          <el-date-picker v-model="editForm.endDate" type="date" value-format="YYYY-MM-DD" placeholder="可选" />
        </el-form-item>
        <el-form-item label="战役简介">
          <el-input v-model="editForm.summary" type="textarea" :rows="3" placeholder="可选，≤ 1000 字" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" @click="doEdit">保存</el-button>
      </template>
    </el-dialog>

    <!-- ---------------- 拉人 ---------------- -->
    <el-dialog v-model="addVisible" title="拉人进战役" width="620px">
      <el-alert
        type="warning"
        :closable="false"
        title="战役拉人只能由店家发起，玩家没有自助报名入口。选人接口只返回玩家账号（关键字 ≥ 2 字，最多 20 条）；选中玩家后还要选中一张角色卡，拉入时人与卡一起进战役。"
        class="alert"
      />
      <el-form label-width="120px">
        <el-form-item label="搜索玩家">
          <el-select
            v-model="addUserId"
            filterable
            remote
            reserve-keyword
            :remote-method="searchPlayers"
            :loading="playerSearching"
            placeholder="输入登录名或昵称（≥ 2 字）"
            class="grow"
            @change="onPlayerPicked"
          >
            <el-option v-for="p in playerOptions" :key="p.userId" :label="playerLabel(p)" :value="p.userId">
              <div class="option-cell">
                <span>{{ playerLabel(p) }}</span>
                <!-- D36（§28.4）：选人下拉里昵称下方灰色小字 user_id（取响应里的 userId） -->
                <CopyableIdText :value="p.userId" testid="campaign-add-player-user-id" name="用户ID" />
              </div>
            </el-option>
          </el-select>
        </el-form-item>
        <el-form-item v-if="selectedPlayer" label="将拉入">
          <div class="name-cell">
            <el-text>{{ selectedPlayer.nickname ?? '（无昵称）' }} · {{ selectedPlayer.loginName }}</el-text>
            <CopyableIdText :value="selectedPlayer.userId" testid="campaign-add-selected-user-id" name="用户ID" />
          </div>
        </el-form-item>
        <!--
          批次 157（契约 §147 / 用户 2026-12-08）：「拉人」必须**先选具体角色卡**——
          玩家名下可能有多张卡，只拉人不拉卡的话根本无法知道该拉哪一张。
        -->
        <el-form-item v-if="selectedPlayer" label="角色卡" required>
          <div v-loading="cardLoading" class="card-pick" data-testid="campaign-add-card-list">
            <el-radio-group v-model="addCardId" class="card-pick-group">
              <el-radio
                v-for="card in cardOptions"
                :key="card.characterId"
                :value="card.characterId"
                :data-testid="'campaign-add-card-' + card.characterId"
              >
                <span class="name-cell">
                  <el-text>{{ card.characterName ?? card.characterId }}</el-text>
                  <el-text size="small" type="info">{{ cardOptionNote(card) }}</el-text>
                </span>
              </el-radio>
            </el-radio-group>
            <el-empty
              v-if="!cardLoading && cardOptions.length === 0"
              description="这个玩家没有可拉进本战役的角色卡"
              :image-size="50"
            />
          </div>
        </el-form-item>
      </el-form>
      <el-alert
        v-if="playerSearchError"
        type="warning"
        :title="playerSearchError"
        :closable="false"
        class="alert"
      />
      <template #footer>
        <el-button @click="addVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" :disabled="!addUserId || !addCardId" data-testid="campaign-add-submit" @click="doAddMember">
          拉入
        </el-button>
      </template>
    </el-dialog>

    <!-- ---------------- 排新场次 ---------------- -->
    <el-dialog v-model="createSessionVisible" title="排新场次" width="600px">
      <el-alert
        type="info"
        :closable="false"
        title="场次号由后端生成为「该战役已有最大 + 1」，前端不填；计划时间可留空。"
        class="alert"
      />
      <el-form label-width="120px">
        <el-form-item label="计划开始时间">
          <el-date-picker
            v-model="sessionForm.plannedStartAt"
            type="datetime"
            value-format="YYYY-MM-DDTHH:mm:ss"
            placeholder="可选"
          />
        </el-form-item>
        <el-form-item label="计划结束时间">
          <el-date-picker
            v-model="sessionForm.plannedEndAt"
            type="datetime"
            value-format="YYYY-MM-DDTHH:mm:ss"
            placeholder="可选"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createSessionVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" @click="doCreateSession">排场</el-button>
      </template>
    </el-dialog>

    <!-- ---------------- 改场次计划 ---------------- -->
    <el-dialog v-model="editSessionVisible" title="修改场次" width="640px">
      <el-text size="small" type="info">
        只能改计划时间与本场纪要；场次号与状态由后端管（「已结束 / 已取消」的场次改不了计划）。
      </el-text>
      <el-form label-width="120px" class="form-top">
        <el-form-item label="场次">
          <el-text>第 {{ editSessionTarget?.sessionNo }} 场</el-text>
        </el-form-item>
        <el-form-item label="计划开始时间">
          <el-date-picker
            v-model="editSessionForm.plannedStartAt"
            type="datetime"
            value-format="YYYY-MM-DDTHH:mm:ss"
            placeholder="可选"
          />
        </el-form-item>
        <el-form-item label="计划结束时间">
          <el-date-picker
            v-model="editSessionForm.plannedEndAt"
            type="datetime"
            value-format="YYYY-MM-DDTHH:mm:ss"
            placeholder="可选"
          />
        </el-form-item>
        <el-form-item label="本场纪要">
          <el-input v-model="editSessionForm.summary" type="textarea" :rows="4" placeholder="可选（≤ 2000 字）" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editSessionVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" @click="doEditSession">保存</el-button>
      </template>
    </el-dialog>

    <!-- ---------------- 结束场次 ---------------- -->
    <el-dialog v-model="finishVisible" title="结束这一场" width="680px">
      <el-alert
        type="warning"
        :closable="false"
        title="结束后会写入实际结束时间；进度章节与本场纪要**都可留空**（本场没推进就留空）。这一场之后不能再开始 / 取消。"
        class="alert"
      />
      <el-form label-width="100px">
        <el-form-item label="场次">
          <el-text>第 {{ finishTarget?.sessionNo }} 场</el-text>
        </el-form-item>
        <el-form-item label="进度章节">
          <el-select
            v-model="finishForm.progressChapterId"
            placeholder="本场跑到哪一章（可留空）"
            clearable
            class="grow"
          >
            <el-option v-for="ch in chapters" :key="ch.chapterId" :label="chapterLabel(ch)" :value="ch.chapterId" />
          </el-select>
        </el-form-item>
        <el-form-item label="本场纪要">
          <el-input
            v-model="finishForm.summary"
            type="textarea"
            :rows="5"
            placeholder="可选（≤ 2000 字）：这一场发生了什么"
          />
          <el-text size="small" type="info">当前 {{ finishForm.summary.length }} / 2000 字</el-text>
        </el-form-item>
      </el-form>
      <el-alert v-if="chapterError" type="warning" :closable="false" :title="chapterError" class="alert" />
      <template #footer>
        <el-button @click="finishVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" @click="doFinishSession">确认结束本场</el-button>
      </template>
    </el-dialog>

    <!--
      批次 64（契约 §64.3）：「推进章节」弹窗。
      候选 = **当前进度章节之后**的章节（`chapterNo > currentChapterNo`），来源是本战役剧本的
      章节列表（页面已有 `loadChapters`，与「结束场次」的进度章节下拉同源，不新增接口）。
    -->
    <el-dialog
      v-model="advanceVisible"
      title="推进章节（不结束场次）"
      width="560px"
      data-testid="campaign-advance-dialog"
    >
      <el-alert
        v-if="advanceError"
        :title="advanceError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="campaign-advance-error"
      />
      <el-form label-width="110px">
        <el-form-item label="当前进度">
          <el-text data-testid="campaign-advance-current">
            第 {{ effectiveCurrentChapterNo }} 章
          </el-text>
        </el-form-item>
        <el-form-item label="推进到">
          <el-select
            v-model="advanceChapterNo"
            class="grow"
            placeholder="选择要推进到的章节"
            data-testid="campaign-advance-select"
          >
            <el-option
              v-for="ch in advanceableChapters"
              :key="ch.chapterId"
              :label="chapterLabel(ch)"
              :value="ch.chapterNo"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <el-text size="small" type="info">
        推进章节只改「进度到第几章」：不结束场次、不改地图内容。进度「只能往前」（回退会报 40951）；
        推进后战役桌面默认展示新章的地图，桌面上的章节下拉也会多出这一章。
      </el-text>
      <template #footer>
        <el-button data-testid="campaign-advance-cancel" @click="advanceVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="advanceActing"
          data-testid="campaign-advance-submit"
          @click="submitAdvance"
        >
          确认推进
        </el-button>
      </template>
    </el-dialog>

    <!-- AI 托管配置（批次 39 · 契约 §46.8 / D28）：开关 + 审核策略（内容类别 6 项 + 指定 NPC），保存即整体替换 -->
    <el-dialog v-model="aiConfigVisible" title="AI 托管配置" width="720px" data-testid="ai-config-dialog">
      <el-alert
        type="info"
        :closable="false"
        class="alert"
        title="默认全审：没勾的内容类别 / NPC 仍要人审。内容类别与指定 NPC 同时命中时，指定 NPC 优先；保存 = 整体替换（取消勾选即删除该规则）。"
      />
      <el-alert
        v-if="aiConfig && !aiConfig.aiCenterEnabled"
        data-testid="ai-config-center-state"
        type="warning"
        :closable="false"
        class="alert"
        title="后端配置项 app.ai-center 未启用或未填 base-url：即使这里打开托管，发起决策仍会 40941（部署配置，不是战役开关）。"
      />
      <el-alert v-if="aiConfigError" :title="aiConfigError" data-testid="ai-config-error" type="error" :closable="false" class="alert" />
      <el-alert v-if="aiConfigHint" :title="aiConfigHint" data-testid="ai-config-hint" type="success" :closable="false" class="alert" />
      <el-skeleton v-if="aiConfigLoading" :rows="6" animated />
      <el-form v-else label-width="120px">
        <el-form-item label="开启 AI 托管">
          <el-switch v-model="aiConfigForm.aiEnabled" data-testid="ai-config-enabled" />
          <el-text size="small" type="info" class="tip">
            关闭时发起决策一律 40941；打开后回执仍默认落待审（除非下面命中自动通过规则）。
          </el-text>
        </el-form-item>
        <!-- 批次 45（契约 §51.6）：自动轮转开关 + 间隔秒数（1..60，缺省 3）；由后端调度器发起，不是前端轮询 -->
        <el-form-item label="自动轮转">
          <el-switch v-model="aiConfigForm.autoRotationEnabled" data-testid="ai-config-auto-rotation" />
          <el-text size="small" type="info" class="tip">
            开启后由后端定时调度器按「战斗内当前行动者 / 非战斗按 NPC 轮转」自动发起决策（§51.2）；
            关闭 = 只接受手动「发起 AI 决策」。
          </el-text>
        </el-form-item>
        <el-form-item label="轮转间隔（秒）">
          <el-input-number
            v-model="aiConfigForm.autoRotationIntervalSeconds"
            :min="1"
            :max="60"
            :step="1"
            step-strictly
            data-testid="ai-config-auto-rotation-interval"
          />
          <el-text size="small" type="info" class="tip">
            取值 1..60（缺省 3）：距最近一条非战斗决策达到该秒数才轮下一次；失败会自动暂停托管（§51.3）。
          </el-text>
        </el-form-item>
        <el-form-item label="备注">
          <el-input
            v-model="aiConfigForm.note"
            maxlength="200"
            show-word-limit
            placeholder="可选：本战役的托管口径备注"
            data-testid="ai-config-note"
          />
        </el-form-item>
        <el-form-item label="内容类别自动通过">
          <el-checkbox-group v-model="aiActionRules" class="rule-group">
            <el-checkbox
              v-for="item in aiActionItems"
              :key="item.itemCode"
              :value="item.itemCode"
              :data-testid="`ai-config-rule-${item.itemCode}`"
            >
              {{ item.itemLabel }}
            </el-checkbox>
          </el-checkbox-group>
        </el-form-item>
        <el-form-item label="指定 NPC 自动通过">
          <el-select
            v-model="aiNpcRules"
            multiple
            filterable
            collapse-tags
            collapse-tags-tooltip
            placeholder="选本战役里要跳过人审的 NPC（可多选）"
            class="grow"
            data-testid="ai-config-npc-rules"
          >
            <el-option
              v-for="c in aiCampaignNpcs"
              :key="c.characterId"
              :label="c.characterName ?? c.characterId"
              :value="c.characterId"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="aiConfigVisible = false">关闭</el-button>
        <el-button type="primary" :loading="aiConfigSaving" data-testid="ai-config-save" @click="saveAiConfig">
          保存（整体替换）
        </el-button>
      </template>
    </el-dialog>

    <!-- 玩家仓库（批次 24 · 契约 §31.4 / §31.8）：店家对本组玩家调容量 / 发放；跨组后端回 40925 -->
    <StaffWarehouseDialog v-model="warehouseVisible" :user-id="warehouseUserId" :who="warehouseWho" />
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
.title-hint {
  margin-left: 8px;
}
.actions {
  display: inline-flex;
  gap: 8px;
}
.alert {
  margin-bottom: 12px;
}
.row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}
.grow {
  flex: 1;
}
.filter {
  width: 220px;
}
.status-select {
  width: 150px;
}
.inline-tag {
  margin-left: 6px;
}
.form-top {
  margin-top: 12px;
}
/* 批次 157（契约 §147）：拉人弹窗的角色卡单选列表 */
.card-pick {
  display: flex;
  flex-direction: column;
  gap: 6px;
  width: 100%;
}
.card-pick-group {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
}
.name-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.option-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
  line-height: 1.3;
}
/* 批次 159（契约 §149.5）：只读世界观卡片 */
.worldview-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
}
.worldview-title {
  font-weight: 600;
  font-size: 15px;
}
.worldview-content {
  white-space: pre-wrap;
  word-break: break-word;
  line-height: 1.7;
  color: var(--el-text-color-regular);
}
.worldview-error {
  display: block;
  margin-top: 8px;
}
</style>
