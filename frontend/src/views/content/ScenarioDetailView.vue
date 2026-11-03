<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ApiError } from '../../api/client'
import { chapterApi, scenarioApi, shareApi, worldviewApi, assetDefaults } from '../../api/endpoints'
import type {
  ChapterSummary,
  ForbiddenEntryView,
  ForbiddenType,
  ForbiddenView,
  ScenarioView,
  ScenarioWorldviewView,
  ShareView,
  WorldviewView
} from '../../api/types'
import { dict } from '../../stores/dict'
import { auth } from '../../stores/auth'
import CopyableIdText from '../../components/common/CopyableIdText.vue'
import ImageUploadField from '../../components/common/ImageUploadField.vue'

/**
 * 剧本详情：剧本信息 + 章节列表 + 章节正文 + 状态流转 + 分享授权。
 *
 * 两条契约要点（都在页面上显式体现）：
 * 1. **章节列表不带正文**，只有 `contentLength`——所以列表里显示「约 N 字」，
 *    要改正文必须先 `chapterApi.get(chapterId)` 把正文取回来；
 * 2. **分享授权**只有剧本作者能管（别人会拿到 40302）：拿不到就只显示一句说明，
 *    不让整个页面跟着报错。
 *
 * 批次 21 补两处（后端零改动）：
 * - **D39（§28.5）**：剧本详情也显示完整 32 位剧本ID（点击复制）；
 * - **D38（§28.3）**：章节区新增「挂载独立章节」入口——用 `GET /api/chapters/mine` 列出自己名下
 *   **未挂载**的独立章节，选一章 + 填序号（默认当前最大序号 + 1）→ `POST /api/chapters/{id}/attach`。
 *   同序号冲突是 `40901`，**就地提示「序号已被占用」**；挂载后**不重排**（只刷新章节列表）。
 *
 * 批次 27（契约 §34.2 / D43-①）：**剧本发布要求它下面所有章节都已发布**，否则后端返回 `40930`。
 * 前端不替后端判定（发布前的章节状态可能是旧快照），只把 `40930` 翻译成「先把所有章节发布」的人话。
 *
 * 批次 35（契约 §42.3 / §42.6，D31）：新增**世界观区**。
 * - `GET /api/scenarios/{id}/worldview` 的 `source` 口径（§42.4.4）：**有快照 → `SNAPSHOT`**（与剧本状态无关，
 *   回退草稿也仍是快照 + 「已冻结」）；无快照且已挂 → `LIVE`（实时）；未挂 → `NONE`；
 * - 草稿（且无快照）→「挂载 / 换挂 / 解挂」+ 实时正文；`SNAPSHOT` → 快照正文 + 「已冻结」，不给改挂操作；
 * - 写操作 `40940`（已冻结）/ `40306`（未授权）/ `40939`（已停用）都**就地**提示（不走全局报错横幅）。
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

// ---- 挂载独立章节（批次 21 · §28.3 / D38）----
const attachVisible = ref(false)
/** 候选 = `GET /api/chapters/mine` 里自己名下**未挂载**的独立章节。 */
const attachChapters = ref<ChapterSummary[]>([])
const attachLoading = ref(false)
const attachSubmitting = ref(false)
const attachChapterId = ref('')
const attachChapterNo = ref<number | undefined>(1)
/** 就地错误位：40901 等的提示都落在这里（不发全局 ElMessage，避免刷屏）。 */
const attachError = ref('')

const chapterVisible = ref(false)
const chapterForm = reactive({ chapterId: '', chapterName: '', chapterContent: '' })

const shareToUserId = ref('')

// ---- 世界观（批次 35 · §42.3 / §42.6 / D31）----
const wvView = ref<ScenarioWorldviewView | null>(null)
/** 世界观区单独的错误位：`40940` / `40306` / `40939` 都落这里（不刷全局横幅）。 */
const wvError = ref('')
/** 可挂载候选 = `GET /api/worldviews/attachable`（仅自己创建 ∪ 有效授权，且启用）。 */
const wvAttachables = ref<WorldviewView[]>([])
/** 换挂下拉的当前选择（null = 未选；解挂走独立按钮，不靠清空下拉）。 */
const wvPick = ref<string | null>(null)

// ---- 禁用清单（批次 70 · 契约 §69 / 业务规则 §27）----

/**
 * 三份禁用清单（`GET /api/scenarios/{id}/forbidden`）。
 *
 * 为什么三份分开存而不是 `entries[]` + `type`：段落是**固定三段**（标题写死），
 * 后端按类型分好直接给，前端再自己分组一次等于把结构信息丢掉再拼回来。
 */
const forbiddenView = ref<ForbiddenView | null>(null)
/** 禁用清单区**自己的**错误位：`40302` / `40000` / `40310` 都落这里（不刷整页横幅，§69.4 布局纪律）。 */
const forbiddenError = ref('')
/** 只读说明位：读接口对非创建者回 `40302`，那时没有可展示的清单，用一句话说清而不是报错。 */
const forbiddenReadonlyNote = ref('')
const forbiddenSaving = ref(false)
/**
 * 「添加」弹窗：`visible` 与 `type` 分开两个量。
 *
 * 为什么不拿 `type` 直接当 `v-model`（`null` = 关）：`el-dialog` 的 `modelValue` 是
 * **布尔**——把字符串塞进去在 `vue-tsc` 就是类型错误，而且「关着」与「还没选类型」
 * 会被搅成同一个状态，关闭动画期间的 `closed` 回调也会分不清该不该清候选。
 */
const forbiddenDialogVisible = ref(false)
const forbiddenDialogType = ref<ForbiddenType | null>(null)
/**
 * 弹窗**自己的**错误位：候选拉取失败要显示在弹窗里（用户正看着下拉），
 * 而不是显示在被弹窗遮住的卡片上。保存失败则两处都写（见 `submitForbiddenAdd`）。
 */
const forbiddenDialogError = ref('')
const forbiddenCandidates = ref<ForbiddenEntryView[]>([])
const forbiddenCandidatesLoading = ref(false)
/** 弹窗里选中的待加入定义（一次可以加多条：整体替换的 PUT 本来就一次提交全量）。 */
const forbiddenPickIds = ref<string[]>([])

const contentLength = computed(() => chapterForm.chapterContent.length)
const contentTooLong = computed(() => contentLength.value > 20000)

// ---- 封面（批次 63 · 契约 §2.2 / §6.2）----

/**
 * 封面面板是否可编辑：**只有作者**（后端 `40302` 的判据就是"非作者"）。
 *
 * 用什么判"我是作者"：详情响应里有 `creatorId`，当前登录用户来自 auth store。
 * 不拿「有没有报错」猜——那会让只读用户也看到一个注定失败的上传按钮。
 */
const coverEditable = computed(() => {
  const s = scenario.value
  if (!s) {
    return false
  }
  return !!auth.state.user && auth.state.user.userId === s.creatorId
})

/** 自定义封面（空串 = 用默认封面）。与 `scenario.coverUrl`（生效值）**不是**一回事。 */
const coverCustom = ref('')
const coverSaving = ref(false)
/** 封面区单独的错误位（40302 / 40000 都落这里，不刷整页横幅）。 */
const coverError = ref('')

/** 这张剧本**当前**生效的封面（自定义或默认图），控件里当兜底图用。 */
const coverEffective = computed(() => scenario.value?.coverUrl ?? assetDefaults.scenarioCover)

/**
 * 从视图取**自定义**封面（批次 63 / §2.2）：`coverIsDefault = true` → 空串。
 *
 * 回填不能直接用 `coverUrl`：那是生效值（服务端补的默认图），塞进表单再保存一次
 * 就会把默认图固化成自定义封面，以后换默认图历史剧本不跟着变。
 */
function customCoverOf(s: ScenarioView): string {
  return s.coverIsDefault ? '' : (s.coverUrl ?? '')
}

/** 保存封面（`PUT /api/scenarios/{id}` 只带 `coverUrl`：其它字段不动）。 */
async function saveCover(): Promise<void> {
  const s = scenario.value
  if (!s) {
    return
  }
  const next = coverCustom.value.trim()
  if (next === customCoverOf(s)) {
    ElMessage.info('封面没有改动')
    return
  }
  coverSaving.value = true
  coverError.value = ''
  try {
    // 空串 = 清空自定义、回到默认图（后端 §2.2 的 `coverUrl` 语义：`null` 才是「不改」）
    scenario.value = await scenarioApi.update(s.scenarioId, { coverUrl: next })
    coverCustom.value = customCoverOf(scenario.value)
    ElMessage.success(next ? '封面已更新' : '已恢复默认封面')
  } catch (e) {
    coverError.value = errText(e)
  } finally {
    coverSaving.value = false
  }
}

/** 当前挂载的世界观 ID（以剧本详情为准；`NONE` 时为 null）。 */
const mountedWorldviewId = computed(() => scenario.value?.worldviewId ?? null)
/** `SNAPSHOT` = 已冻结：显示快照正文 + 「已冻结」，不提供换挂 / 解挂（回退草稿也不解冻）。 */
const wvFrozen = computed(() => wvView.value?.source === 'SNAPSHOT')
/** 只有「草稿且未冻结」才有挂载 / 换挂 / 解挂（发布后、以及发布过再回退草稿都没有）。 */
const wvEditable = computed(() => scenario.value?.status === 'DRAFT' && !wvFrozen.value)
const wvSourceText = computed(() => {
  const source = wvView.value?.source
  if (source === 'SNAPSHOT') {
    return 'SNAPSHOT · 快照'
  }
  if (source === 'LIVE') {
    return 'LIVE · 实时'
  }
  return 'NONE · 未挂载'
})

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '字段不合法（章节名称 ≤ 200 字，正文 ≤ 20000 字）'
    case 40300:
      return '需要店家（或管理员）账号才能创建 / 修改内容'
    case 40302:
      return '只能修改自己创建的内容'
    case 40306:
      return '这个世界观没有授权给你（既非创建者，也没有有效授权），不能挂载'
    case 40310:
      return '不能把这个定义加进剧本的禁用清单：只能加同组店家、管理员建立的，或归属为空的历史定义'
    case 40401:
      return '剧本不存在'
    case 40402:
      return '章节不存在（草稿章节对非作者不可见）'
    case 40406:
      return '接收方账号不存在'
    case 40415:
      return '物品定义不存在（可能已被删除），刷新后再试'
    case 40422:
      return '天赋定义不存在（可能已被删除），刷新后再试'
    case 40423:
      return '技能定义不存在（可能已被删除），刷新后再试'
    case 40425:
      return '世界观不存在，或它没有授权给你'
    case 40901:
      return '该剧本下已存在这个章节序号，换一个序号再试'
    case 40902:
      return '当前状态不允许这个操作：剧本 草稿 ←→ 已发布 ←→ 已归档；章节 草稿 ←→ 已发布'
    case 40930:
      return '剧本下的章节必须全部已发布才能发布剧本（请先把所有章节发布）'
    case 40939:
      return '世界观已停用，不能新挂载（已挂剧本仍可照常发布）'
    case 40940:
      return '剧本的世界观已冻结（发布过就不能换挂 / 解挂；回退草稿也不解冻）'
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
    // 批次 63（§2.2）：封面区的表单值从**自定义**值回填（默认封面 → 空串）
    coverCustom.value = customCoverOf(scenario.value)
    coverError.value = ''
    await loadChapters()
    await loadShares()
    await loadWorldview()
    // 批次 70（§69）：禁用清单区独立读 / 独立错误位——它 40302 时不该让整页跟着空
    await loadForbidden()
  } catch (e) {
    scenario.value = null
    chapters.value = []
    shares.value = []
    wvView.value = null
    wvAttachables.value = []
    wvPick.value = null
    wvError.value = ''
    forbiddenView.value = null
    forbiddenError.value = ''
    forbiddenReadonlyNote.value = ''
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

/**
 * 读剧本的世界观区（`GET /api/scenarios/{id}/worldview`，§42.4.4）。
 *
 * `source` 由后端按「**快照是否存在**」判定，与剧本状态机解耦：发布过再回退草稿仍是 `SNAPSHOT`。
 * 因此这里**不用剧本状态猜** source：source = SNAPSHOT 就显示「已冻结」，即使剧本已经是草稿。
 * 只有「草稿且非快照」才需要可挂载候选（换挂下拉）。
 */
async function loadWorldview(): Promise<void> {
  wvError.value = ''
  try {
    wvView.value = await scenarioApi.getWorldview(props.scenarioId)
  } catch (e) {
    wvView.value = null
    wvAttachables.value = []
    wvPick.value = null
    wvError.value = errText(e)
    return
  }
  wvPick.value = wvView.value?.worldviewId ?? null
  if (scenario.value?.status === 'DRAFT' && wvView.value?.source !== 'SNAPSHOT') {
    try {
      wvAttachables.value = (await worldviewApi.attachable()) ?? []
    } catch {
      // 候选拿不到不该让整页报错：世界观区退化成「只能解挂 / 刷新」
      wvAttachables.value = []
    }
  } else {
    wvAttachables.value = []
  }
}

/** 挂载 / 换挂 / 解挂（`null` = 解挂）。失败就地提示：40940 已冻结 / 40306 未授权 / 40939 已停用。 */
async function doSetWorldview(worldviewId: string | null): Promise<void> {
  const before = mountedWorldviewId.value
  acting.value = true
  wvError.value = ''
  try {
    scenario.value = await scenarioApi.setWorldview(props.scenarioId, worldviewId)
    if (worldviewId === null) {
      ElMessage.success('已解挂世界观')
    } else if (before) {
      ElMessage.success('已换挂世界观')
    } else {
      ElMessage.success('已挂载世界观（剧本首次发布时会存快照并冻结）')
    }
    await loadWorldview()
  } catch (e) {
    // 就地提示（含错误码与 hintOf 人话），不整页报错、不关任何东西
    wvError.value = errText(e)
  } finally {
    acting.value = false
  }
}

function doMount(): void {
  if (!wvPick.value) {
    wvError.value = '请先选一个要挂载的世界观'
    return
  }
  void doSetWorldview(wvPick.value)
}

function doUnmount(): void {
  void doSetWorldview(null)
}

// ---------- 禁用清单（批次 70 · 契约 §69 / 业务规则 §27，应用层校验第 82 / 83 条）----------

/**
 * 三段的**固定**定义：`key` 同时是 `forbiddenType` 参数与 `data-testid` 后缀，
 * `title` 是用户可见标题（冒烟按文案断言，改字要同步改 smoke，§69.7.1）。
 *
 * 顺序按用户原话（技能 → 天赋 → 物品），与请求体字段的字母序无关——
 * 界面上先看到「技能」这一列，读起来才跟原话对得上。
 */
const FORBIDDEN_SECTIONS: { key: ForbiddenType; title: string; listKey: 'skills' | 'talents' | 'items' }[] = [
  { key: 'SKILL', title: '不可使用的技能', listKey: 'skills' },
  { key: 'TALENT', title: '不可使用的天赋', listKey: 'talents' },
  { key: 'ITEM', title: '不可携带的物品（含装备）', listKey: 'items' }
]

/** 该段当前清单（后端已按 `created_at` 升序给好，这里原样用，不再排）。 */
function forbiddenRows(listKey: 'skills' | 'talents' | 'items'): ForbiddenEntryView[] {
  return forbiddenView.value?.[listKey] ?? []
}

/**
 * 是否显示「添加 / 移出」：**只有剧本创建者**。
 *
 * 判据与封面区同一条（§69.4 只读判定）：用详情响应的 `creatorId` 比当前登录用户，
 * **不拿「有没有报错」猜**——那会让只读用户看到一个注定失败的可写入口。
 * 注意这是**界面层**的收敛：后端 `40302` 才是最终防线（管理员在这里也不特殊）。
 */
const forbiddenEditable = computed(() => {
  const s = scenario.value
  if (!s) {
    return false
  }
  return !!auth.state.user && auth.state.user.userId === s.creatorId
})

/**
 * 读三份清单（`GET /api/scenarios/{id}/forbidden`）。
 *
 * 失败落**本区**错误位：读接口对非创建者回 `40302`（§69.3 归属判定在服务层），
 * 那不是"页面坏了"，给一句只读说明即可——不让整个详情页跟着变红。
 */
async function loadForbidden(): Promise<void> {
  forbiddenError.value = ''
  forbiddenReadonlyNote.value = ''
  try {
    forbiddenView.value = await scenarioApi.forbidden(props.scenarioId)
  } catch (e) {
    forbiddenView.value = null
    if (e instanceof ApiError && e.code === 40302) {
      forbiddenReadonlyNote.value = '只有剧本作者能查看 / 维护禁用清单（40302）；你看到的是别人的剧本。'
    } else {
      forbiddenError.value = errText(e)
    }
  }
}

/** 打开「添加」弹窗并按类型拉 candidates（已按候选范围过滤，前端不重复实现第 82 条）。 */
async function openForbiddenAdd(type: ForbiddenType): Promise<void> {
  forbiddenDialogType.value = type
  forbiddenDialogVisible.value = true
  forbiddenPickIds.value = []
  forbiddenCandidates.value = []
  forbiddenError.value = ''
  forbiddenDialogError.value = ''
  forbiddenCandidatesLoading.value = true
  try {
    forbiddenCandidates.value = (await scenarioApi.forbiddenCandidates(props.scenarioId, type)) ?? []
    if (forbiddenCandidates.value.length === 0) {
      forbiddenDialogError.value = '没有可加进清单的定义：候选只含同组店家、管理员建立的，以及归属为空的历史定义，且都必须是启用中的。'
    }
  } catch (e) {
    forbiddenCandidates.value = []
    forbiddenDialogError.value = errText(e)
  } finally {
    forbiddenCandidatesLoading.value = false
  }
}

function closeForbiddenAdd(): void {
  forbiddenDialogVisible.value = false
  forbiddenDialogType.value = null
  forbiddenPickIds.value = []
  forbiddenCandidates.value = []
  forbiddenDialogError.value = ''
}

/**
 * 保存三份清单的**唯一实现**（`PUT`，整体替换语义，§69.3.3）。
 *
 * 为什么所有动作（添加 / 移出）都走这里、且都提交**完整三份**：
 * 后端是整体替换——只发变动的那一份，另外两份会被当成「清空」。
 * 保存成功后**重读**而不是用回包当回显：PUT 的响应形状契约未冻结（§69.3.3），
 * 重读的 GET 才是唯一可信的现状（与种族 / 职业自带清单保存后的做法一致）。
 *
 * 失败时两处错误位都写：弹窗里那次是用户在弹窗里点的「加进清单」，
 * 弹窗内不给反馈就等于点了没反应；卡片上那份是关闭弹窗之后唯一的线索。
 */
async function saveForbidden(next: {
  talentIds: string[]
  skillIds: string[]
  itemIds: string[]
}): Promise<boolean> {
  forbiddenSaving.value = true
  forbiddenError.value = ''
  forbiddenDialogError.value = ''
  forbiddenReadonlyNote.value = ''
  try {
    await scenarioApi.saveForbidden(props.scenarioId, next)
    await loadForbidden()
    return true
  } catch (e) {
    // 40310 候选范围不满足 / 40000 参数非法 / 40302 非作者：一律就地提示（不刷整页横幅）
    const text = errText(e)
    forbiddenError.value = text
    forbiddenDialogError.value = text
    return false
  } finally {
    forbiddenSaving.value = false
  }
}

/** 当前三份清单 → 保存用的 id 数组（整体替换的「当前值」）。 */
function currentForbiddenIds(): { talentIds: string[]; skillIds: string[]; itemIds: string[] } {
  return {
    talentIds: forbiddenRows('talents').map((r) => r.targetId),
    skillIds: forbiddenRows('skills').map((r) => r.targetId),
    itemIds: forbiddenRows('items').map((r) => r.targetId)
  }
}

/** 把弹窗选中的定义**并进**对应那一份，一次 PUT 提交（前端不攒增量）。 */
async function submitForbiddenAdd(): Promise<void> {
  const type = forbiddenDialogType.value
  if (!type) {
    return
  }
  if (forbiddenPickIds.value.length === 0) {
    forbiddenDialogError.value = '请先在下拉里选一个要加进清单的定义'
    return
  }
  const current = currentForbiddenIds()
  const next = { ...current }
  if (type === 'SKILL') {
    next.skillIds = [...new Set([...current.skillIds, ...forbiddenPickIds.value])]
  } else if (type === 'TALENT') {
    next.talentIds = [...new Set([...current.talentIds, ...forbiddenPickIds.value])]
  } else {
    next.itemIds = [...new Set([...current.itemIds, ...forbiddenPickIds.value])]
  }
  if (await saveForbidden(next)) {
    ElMessage.success('已加进禁用清单（即时生效于之后拉卡；已在战役里的卡不受影响）')
    closeForbiddenAdd()
  }
}

/**
 * 移出某一条（`PUT` 整体替换：把这条从对应那份里去掉，另两份原样提交）。
 *
 * 只在这里移出——**停用的定义不会自动消失**（§69.3.1 第 3 条：清单是剧本口径，
 * 定义停用只打角标）。保存时也不做状态过滤（§69.3.3：只有 candidates 端点过滤）。
 */
async function removeForbiddenRow(
  listKey: 'skills' | 'talents' | 'items',
  row: ForbiddenEntryView
): Promise<void> {
  const current = currentForbiddenIds()
  const next = { ...current }
  if (listKey === 'skills') {
    next.skillIds = current.skillIds.filter((id) => id !== row.targetId)
  } else if (listKey === 'talents') {
    next.talentIds = current.talentIds.filter((id) => id !== row.targetId)
  } else {
    next.itemIds = current.itemIds.filter((id) => id !== row.targetId)
  }
  if (await saveForbidden(next)) {
    ElMessage.success(`已从禁用清单移出「${row.targetName}」`)
  }
}

/** 定义状态角标：停用 → 「已停用」（清单里保留，不自动移出）。 */
function forbiddenStatusTag(status: string): TagType {
  return status === 'ENABLED' ? 'success' : 'warning'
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

/**
 * 打开「挂载独立章节」弹窗（§28.3 / D38）。
 *
 * 候选数据来自 `GET /api/chapters/mine`——按契约它**只返回自己名下还没被任何剧本使用的章节**；
 * 这里仍按 `scenarioId` 再过滤一遍（响应字段有 `scenarioId`，是"未挂载"的直接判据）。
 * 序号默认 = 当前章节最大序号 + 1，可改；冲突由后端 `40901` 拦（不重排）。
 */
async function openAttach(): Promise<void> {
  const maxNo = chapters.value.reduce((max, c) => Math.max(max, c.chapterNo ?? 0), 0)
  attachChapterNo.value = maxNo + 1
  attachChapterId.value = ''
  attachError.value = ''
  attachVisible.value = true
  attachLoading.value = true
  try {
    const mine = (await chapterApi.listMineStandalone()) ?? []
    attachChapters.value = mine.filter((c) => !c.scenarioId)
    if (attachChapters.value.length === 0) {
      attachError.value = '你名下没有未挂载的独立章节：先到「独立章节」页新建一章，再回来挂载。'
    }
  } catch (e) {
    attachChapters.value = []
    attachError.value = errText(e)
  } finally {
    attachLoading.value = false
  }
}

/**
 * 提交挂载（§28.3 / D38）：成功 → 关弹窗 + 刷新章节列表（**不重排**，列表按后端给的顺序）；
 * `40901` → **就地**提示「序号已被占用」，弹窗不关、序号可改后重试。
 */
async function doAttach(): Promise<void> {
  if (!attachChapterId.value) {
    attachError.value = '请先选一个独立章节'
    return
  }
  const no = attachChapterNo.value
  if (typeof no !== 'number' || !Number.isInteger(no) || no < 1) {
    attachError.value = '章节序号必须是 ≥ 1 的整数'
    return
  }
  attachSubmitting.value = true
  attachError.value = ''
  try {
    await chapterApi.attach(attachChapterId.value, props.scenarioId, no)
    ElMessage.success('已挂载（未重排：其余章节序号保持不变）')
    attachVisible.value = false
    await loadChapters()
  } catch (e) {
    if (e instanceof ApiError && e.code === 40901) {
      attachError.value = `序号已被占用（40901）：本剧本下已有第 ${no} 章，换一个序号再试。`
    } else {
      attachError.value = errText(e)
    }
  } finally {
    attachSubmitting.value = false
  }
}

function doPublish(): void {
  void run(async () => {
    scenario.value = await scenarioApi.publish(props.scenarioId)
    // 首次发布会生成世界观快照 → 世界观区立刻从 LIVE 变 SNAPSHOT（§42.4.3）
    await loadWorldview()
    ElMessage.success('剧本已发布（现在可以上架了）')
  })
}

function doUnpublish(): void {
  void confirmThen('确定把剧本撤回成草稿吗？撤回后别人就看不到它了，而且它不能再上架。世界观快照不会解冻。', async () => {
    scenario.value = await scenarioApi.unpublish(props.scenarioId)
    // 冻结看「快照是否存在」，与剧本状态无关：回退草稿后仍是 SNAPSHOT / 已冻结（§42.4.4）
    await loadWorldview()
    ElMessage.success('已撤回成草稿（世界观快照已冻结，不解冻）')
  })
}

function doArchive(): void {
  void confirmThen('确定归档这个剧本吗？归档不是删除，之后还能「恢复」回已发布。', async () => {
    scenario.value = await scenarioApi.archive(props.scenarioId)
    await loadWorldview()
    ElMessage.success('已归档')
  })
}

function doUnarchive(): void {
  void run(async () => {
    scenario.value = await scenarioApi.unarchive(props.scenarioId)
    await loadWorldview()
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
            <el-button
              v-if="scenario?.status === 'DRAFT'"
              data-testid="scenario-publish-btn"
              type="success"
              :loading="acting"
              @click="doPublish"
            >
              发布
            </el-button>
            <el-button
              v-if="scenario?.status === 'PUBLISHED'"
              type="warning"
              :loading="acting"
              data-testid="scenario-unpublish-btn"
              @click="doUnpublish"
            >
              撤回
            </el-button>
            <el-button
              v-if="scenario?.status === 'PUBLISHED'"
              :loading="acting"
              data-testid="scenario-archive-btn"
              @click="doArchive"
            >
              归档
            </el-button>
            <el-button
              v-if="scenario?.status === 'ARCHIVED'"
              type="success"
              :loading="acting"
              data-testid="scenario-unarchive-btn"
              @click="doUnarchive"
            >
              恢复
            </el-button>
          </div>
        </div>
      </template>

      <el-alert
        v-if="errorText"
        data-testid="scenario-error"
        :title="errorText"
        type="error"
        :closable="false"
        class="alert"
      />

      <el-descriptions v-if="scenario" v-loading="loading" :column="2" border>
        <!--
          批次 63（契约 §2.2 / §6.2）：详情页顶部放大图。
          `coverUrl` 是生效值（后端补好默认封面），直接画；`coverIsDefault` 为真给「默认封面」标签。
          `el-image` + `preview-src-list` 让封面能点开看 768×512 原图。
        -->
        <el-descriptions-item label="封面" :span="2">
          <div class="cover-head" data-testid="scenario-detail-cover-wrap">
            <el-image
              :src="scenario.coverUrl"
              :preview-src-list="[scenario.coverUrl]"
              :preview-teleported="true"
              fit="cover"
              class="cover-large"
              data-testid="scenario-detail-cover"
            />
            <el-tag
              v-if="scenario.coverIsDefault"
              size="small"
              type="info"
              effect="plain"
              data-testid="scenario-detail-cover-default"
            >
              默认封面
            </el-tag>
          </div>
        </el-descriptions-item>
        <el-descriptions-item label="剧本名称">{{ scenario?.scenarioName }}</el-descriptions-item>
        <el-descriptions-item label="状态">
          <el-tag :type="statusTag(scenario?.status ?? '')">{{ statusLabel(scenario?.status) }}</el-tag>
        </el-descriptions-item>
        <!-- D39（§28.5）：详情页也显示完整 32 位剧本ID（点击复制）。 -->
        <el-descriptions-item label="剧本ID" :span="2">
          <CopyableIdText :value="scenario?.scenarioId" testid="scenario-detail-id" name="剧本ID" />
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

    <!--
      封面编辑（批次 63 · 契约 §2.2 / §6.2「编辑时可换」）：只给作者。
      为什么单独一张卡而不是塞进上面的 `el-descriptions`：`descriptions` 是只读展示，
      把上传控件放进去会让"只读区"出现可写入口，视觉上容易误判整页都可编辑。
      保存走的仍是 `PUT /api/scenarios/{id}`（只带 `coverUrl`，其它字段不动）。
    -->
    <el-card v-if="scenario && coverEditable" class="section" data-testid="scenario-cover-card">
      <template #header>
        <div class="card-header">
          <span>剧本封面</span>
          <div class="actions">
            <el-button :loading="coverSaving" data-testid="scenario-cover-save" @click="saveCover">保存封面</el-button>
          </div>
        </div>
      </template>

      <el-alert
        v-if="coverError"
        data-testid="scenario-cover-error"
        :title="coverError"
        type="warning"
        :closable="false"
        class="alert"
      />

      <ImageUploadField
        v-model:custom-value="coverCustom"
        :default-url="coverEffective"
        label="剧本封面"
        aspect="cover"
        :disabled="coverSaving"
        scope="scenario-detail-cover-upload"
      />
      <el-text size="small" type="info" class="hint">
        不传 = 用默认封面；「使用默认图」会把自定义封面清掉（服务端读侧补默认图地址）。
        已发布 / 已归档的剧本同样可以换封面——封面不属于世界观快照，不受冻结影响。
      </el-text>
    </el-card>

    <!-- 世界观（批次 35 · §42.3 / §42.6 / D31）
         草稿且无快照：挂载 / 换挂 / 解挂 + 实时正文；有快照（含已回退草稿）：快照正文 +「已冻结」，不给改挂操作。 -->
    <el-card v-if="scenario" class="section" data-testid="scenario-worldview">
      <template #header>
        <div class="card-header">
          <span>世界观</span>
          <div class="actions">
            <el-tag
              v-if="wvView"
              :type="wvFrozen ? 'warning' : wvView.source === 'LIVE' ? 'success' : 'info'"
              data-testid="scenario-wv-source"
            >
              {{ wvSourceText }}
            </el-tag>
            <el-tag v-if="wvFrozen" type="warning" effect="dark" data-testid="scenario-wv-frozen">已冻结</el-tag>
            <el-button size="small" :loading="acting" @click="loadWorldview">刷新</el-button>
          </div>
        </div>
      </template>

      <el-alert
        v-if="wvError"
        data-testid="scenario-wv-error"
        :title="wvError"
        type="warning"
        :closable="false"
        class="alert"
      />

      <template v-if="wvView">
        <el-empty
          v-if="wvView.source === 'NONE'"
          data-testid="scenario-wv-none"
          :image-size="60"
          description="未挂载世界观（草稿阶段可以挂载一个；发布后不再提供改挂）"
        />
        <template v-else>
          <el-descriptions :column="2" border class="wv-meta">
            <el-descriptions-item label="标题">
              <span data-testid="scenario-wv-title">{{ wvView.worldviewTitle || '—' }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="创建者ID">{{ wvView.creatorId || '—' }}</el-descriptions-item>
            <el-descriptions-item label="版本时间" :span="2">
              {{ wvFrozen ? fmt(wvView.versionTime) : '—（实时内容，剧本发布时才生成快照）' }}
            </el-descriptions-item>
          </el-descriptions>

          <el-alert
            v-if="wvFrozen"
            type="warning"
            :closable="false"
            class="alert"
            title="已冻结：剧本首次发布时存了世界观快照，之后改世界观正文不影响这里；剧本回退草稿也不解冻（§42.4.3 / §42.4.4）。"
          />
          <el-alert
            v-else
            type="success"
            :closable="false"
            class="alert"
            title="实时正文：草稿阶段直接读世界观当前内容（世界观停用 / 转让不影响已挂关系）；剧本首次发布时才会存快照并冻结。"
          />

          <!-- 纯文本：white-space: pre-wrap，保留换行；**不渲染 Markdown / HTML**（§42.1「不做」） -->
          <pre class="wv-content" data-testid="scenario-wv-content">{{ wvView.worldviewContent || '（正文为空）' }}</pre>
        </template>

        <!-- 只在「草稿且无快照」时给改挂操作；快照存在 → 换挂 / 解挂都会被后端 40940 拒 -->
        <div v-if="wvEditable" class="wv-actions">
          <el-select
            v-model="wvPick"
            clearable
            filterable
            placeholder="选一个可挂载的世界观"
            class="wv-select"
            data-testid="scenario-wv-select"
          >
            <el-option
              v-for="w in wvAttachables"
              :key="w.worldviewId"
              :label="w.worldviewTitle"
              :value="w.worldviewId"
            />
          </el-select>
          <el-button
            type="primary"
            :loading="acting"
            :disabled="!wvPick || wvPick === mountedWorldviewId"
            data-testid="scenario-wv-mount"
            @click="doMount"
          >
            {{ mountedWorldviewId ? '换挂' : '挂载' }}
          </el-button>
          <el-button
            type="warning"
            :loading="acting"
            :disabled="!mountedWorldviewId"
            data-testid="scenario-wv-unmount"
            @click="doUnmount"
          >
            解挂
          </el-button>
          <el-text size="small" type="info">
            候选 = 自己创建的 ∪ 被有效授权的（仅启用）；失败会就地提示 40306 / 40939 / 40940
          </el-text>
        </div>
        <el-text v-else-if="!wvFrozen && wvView.source === 'NONE'" size="small" type="info" class="hint">
          已发布 / 已归档的剧本不再提供挂载操作（发布过的剧本世界观区不可改）。
        </el-text>
      </template>
    </el-card>

    <!-- 禁用清单（批次 70 · 契约 §69 / 业务规则 §27，应用层校验第 82 / 83 条）
         位置：世界观区之后、章节区之前（用户原话把三份清单列在剧本内容配置里）。
         只读判定与封面区同一条：`scenario.creatorId === 当前用户` 才给「添加 / 移出」；
         后端 40302 才是最终防线（管理员在这里不特殊）。停用的定义显示「已停用」但**不自动移出**。 -->
    <el-card v-if="scenario" class="section" data-testid="scenario-forbidden">
      <template #header>
        <div class="card-header">
          <span>禁用清单（拉角色卡进战役时按它拦截）</span>
          <div class="actions">
            <el-button size="small" :loading="forbiddenSaving" @click="loadForbidden">刷新</el-button>
          </div>
        </div>
      </template>

      <!-- 独立错误位：40302 / 40000 / 40310 落这里，不刷整页横幅（§69.4 布局纪律） -->
      <el-alert
        v-if="forbiddenError"
        data-testid="scenario-forbidden-error"
        :title="forbiddenError"
        type="warning"
        :closable="false"
        class="alert"
      />
      <el-alert
        v-if="forbiddenReadonlyNote"
        data-testid="scenario-forbidden-readonly"
        :title="forbiddenReadonlyNote"
        type="info"
        :closable="false"
        class="alert"
      />

      <el-text size="small" type="info">
        清单是**剧本口径**：定义停用只在行上打「已停用」角标，不会自动移出本清单。
        保存一律整体替换（PUT 三份 id 数组）；改动只约束**之后**的拉卡，不会把已在战役里的卡踢出去。
      </el-text>

      <section
        v-for="sec in FORBIDDEN_SECTIONS"
        :key="sec.key"
        class="forbidden-section"
        :data-testid="`scenario-forbidden-${sec.key.toLowerCase()}`"
      >
        <div class="card-header forbidden-section-head">
          <span class="forbidden-section-title">{{ sec.title }}</span>
          <div class="actions">
            <el-tag size="small" type="info" data-testid="scenario-forbidden-count">
              {{ forbiddenRows(sec.listKey).length }} 条
            </el-tag>
            <el-button
              v-if="forbiddenEditable"
              size="small"
              type="primary"
              :loading="forbiddenSaving"
              :data-testid="`scenario-forbidden-add-${sec.key}`"
              @click="openForbiddenAdd(sec.key)"
            >
              添加
            </el-button>
          </div>
        </div>

        <el-table
          :data="forbiddenRows(sec.listKey)"
          border
          class="table"
          :data-testid="`scenario-forbidden-table-${sec.key}`"
        >
          <el-table-column label="名称" min-width="200">
            <template #default="{ row }">
              <span :data-testid="`scenario-forbidden-row-${sec.key}`">{{ row.targetName }}</span>
            </template>
          </el-table-column>
          <!-- 创建者ID：候选范围靠「谁建的」判定（§69.2），列出来才能解释某条为什么加得进去 -->
          <el-table-column label="创建者ID" width="180">
            <template #default="{ row }">{{ row.creatorId || '—（历史定义，归属为空）' }}</template>
          </el-table-column>
          <el-table-column label="定义状态" width="130">
            <template #default="{ row }">
              <el-tag
                size="small"
                :type="forbiddenStatusTag(row.definitionStatus)"
                :data-testid="`scenario-forbidden-status-${sec.key}`"
              >
                {{ dict.label('ENABLE_STATUS', row.definitionStatus) || row.definitionStatus }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column v-if="forbiddenEditable" label="操作" width="100" fixed="right">
            <template #default="{ row }">
              <el-button
                link
                type="danger"
                :loading="forbiddenSaving"
                :data-testid="`scenario-forbidden-remove-${sec.key}`"
                @click="removeForbiddenRow(sec.listKey, row)"
              >
                移出
              </el-button>
            </template>
          </el-table-column>
          <template #empty>
            <el-empty
              :image-size="50"
              :description="`还没有加任何${sec.title.replace(/^不可(使用|携带)的/, '')}`"
              :data-testid="`scenario-forbidden-empty-${sec.key}`"
            />
          </template>
        </el-table>
      </section>

      <el-text v-if="!forbiddenEditable" size="small" type="info" class="hint">
        只有剧本作者能改这份清单；你看到的是只读视图。
      </el-text>
    </el-card>

    <el-card v-if="scenario" class="section">
      <template #header>
        <div class="card-header">
          <span>章节（{{ chapters.length }}）</span>
          <div class="actions">
            <el-button
              data-testid="scenario-attach-btn"
              :disabled="!scenario"
              @click="openAttach"
            >
              挂载独立章节
            </el-button>
            <el-button type="primary" @click="openCreateChapter">新增章节</el-button>
          </div>
        </div>
      </template>

      <el-text size="small" type="info">
        章节列表接口不含正文，只给字数（contentLength）；点「编辑正文」才会去取这一章的正文。「摘除」会把这一章变回独立章节。
      </el-text>

      <el-table v-loading="loading" :data="chapters" border class="table" data-testid="scenario-chapters-table">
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
            <el-button
              v-if="row.status === 'DRAFT'"
              link
              type="success"
              :data-testid="`chapter-publish-${row.chapterId}`"
              @click="doPublishChapter(row)"
            >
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

    <!-- 挂载独立章节（批次 21 · §28.3 / D38）：列自己名下未挂载的独立章节，选序号后挂上来（不重排） -->
    <el-dialog v-model="attachVisible" title="挂载独立章节" width="620px">
      <el-alert
        type="info"
        :closable="false"
        title="列表来自「我的独立章节」里**还没被任何剧本使用**的章节。挂载只设置剧本与序号，不改变归属；挂载后不重排其它章节。"
        class="alert"
      />
      <el-form label-width="110px" v-loading="attachLoading">
        <el-form-item label="独立章节">
          <el-select
            v-model="attachChapterId"
            filterable
            clearable
            class="grow"
            placeholder="选一个未挂载的独立章节"
            data-testid="scenario-attach-chapter-select"
          >
            <el-option
              v-for="c in attachChapters"
              :key="c.chapterId"
              :label="c.chapterName"
              :value="c.chapterId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="章节序号">
          <el-input-number
            v-model="attachChapterNo"
            :min="1"
            :step="1"
            :precision="0"
            data-testid="scenario-attach-no-input"
          />
          <el-text size="small" type="info" class="inline-hint">
            默认 = 当前最大序号 + 1，可改；同序号冲突返回 40901
          </el-text>
        </el-form-item>
      </el-form>
      <el-alert
        v-if="attachError"
        :title="attachError"
        type="warning"
        :closable="false"
        class="alert"
        data-testid="scenario-attach-error"
      />
      <template #footer>
        <el-button @click="attachVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="attachSubmitting"
          :disabled="!attachChapterId || attachLoading"
          data-testid="scenario-attach-submit"
          @click="doAttach"
        >
          挂载
        </el-button>
      </template>
    </el-dialog>

    <!-- 禁用清单：添加弹窗（批次 70 · §69.3.2）。下拉数据 = candidates（后端已按第 82 条过滤） -->
    <el-dialog
      v-model="forbiddenDialogVisible"
      title="加进禁用清单"
      width="620px"
      :close-on-click-modal="false"
      @closed="closeForbiddenAdd"
    >
      <el-alert
        type="info"
        :closable="false"
        class="alert"
        title="候选只含「同组店家 / 管理员建立的」以及「归属为空的历史定义」，且都必须是启用中的（§69.2 候选范围）。保存是整体替换，所以另两份清单会原样一起提交。"
      />
      <el-form label-width="110px" v-loading="forbiddenCandidatesLoading">
        <el-form-item label="要禁用的定义">
          <el-select
            v-model="forbiddenPickIds"
            multiple
            filterable
            clearable
            class="grow"
            placeholder="按名称搜索（可多选）"
            data-testid="scenario-forbidden-add-select"
          >
            <el-option
              v-for="c in forbiddenCandidates"
              :key="c.targetId"
              :label="c.targetName"
              :value="c.targetId"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <el-alert
        v-if="forbiddenDialogError"
        :title="forbiddenDialogError"
        type="warning"
        :closable="false"
        class="alert"
        data-testid="scenario-forbidden-add-error"
      />
      <template #footer>
        <el-button @click="forbiddenDialogVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="forbiddenSaving"
          :disabled="forbiddenPickIds.length === 0 || forbiddenCandidatesLoading"
          data-testid="scenario-forbidden-add-submit"
          @click="submitForbiddenAdd"
        >
          加进清单
        </el-button>
      </template>
    </el-dialog>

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
.wv-meta {
  margin-bottom: 12px;
}
.wv-content {
  margin: 0 0 12px;
  padding: 12px;
  max-height: 360px;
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
.wv-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.wv-select {
  width: 320px;
}
/* 禁用清单（批次 70 · §69）：三段之间用间距分开，不靠表格边框凑视觉分组 */
.forbidden-section {
  margin-top: 16px;
}
.forbidden-section-head {
  margin-bottom: 8px;
}
.forbidden-section-title {
  font-weight: 600;
}
.hint {
  display: block;
  margin-top: 8px;
}
/* 封面大图（批次 63）：3:2，与生成的 768×512 默认封面同比例 */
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
</style>
