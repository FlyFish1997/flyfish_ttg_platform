<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ApiError } from '../../../api/client'
import { aiApi, battleApi, campaignApi, campaignCharacterApi } from '../../../api/endpoints'
import type {
  AiConfigView,
  AiDecisionDetailView,
  AiDecisionView,
  BattleView,
  CampaignCharacterView,
  CampaignView
} from '../../../api/types'
import { dict } from '../../../stores/dict'
import { auth } from '../../../stores/auth'
import CopyableIdText from '../../../components/common/CopyableIdText.vue'

/**
 * 待审队列（店家 / 管理员，契约 **§46.8**，批次 39 · D28）。
 *
 * 口径（全部来自契约 §46 与业务规则 §18，页面只照做）：
 * 1. **默认全审**：决策一律先落「待审」，主持人处置后才执行；列表默认只筛 `PENDING_REVIEW`；
 * 2. **60 秒倒计时是惰性判定**：后端进入待审时写 `reviewDeadlineAt = now + 60 秒`，没有后台任务——
 *    到点后「读队列 / 读详情 / 任何改战役状态的写」才会把它置「超时暂停」，所以本页的倒计时
 *    只是把 `reviewDeadlineAt` 显示出来；到 0 后点「刷新」才会看到 `SUSPENDED`；
 * 3. **待审窗口 = 整场暂停**（业务规则 §18.1）：只要还有一条 `PENDING_REVIEW`，该战役后续行动
 *    一律 `40942`——所以处置完一条要立刻刷新列表；
 * 4. **打回最多 3 次**：`attemptNo = 3` 时再打回 `40944`，只能代打（`override`）；
 * 5. **回滚是逻辑回滚**：只改状态、撤回叙事展示、写审计，**不反算**数值 / 位置 / 物品（§18.2 第 5 条）；
 * 6. 异议是**玩家**的动作（本页只显示）：`objectionBy` 非空即已有异议，同一决策只允许一条（`40946`）。
 *
 * 页面判据（冒烟第 73/74 条）：详情抽屉必须同时显示**请求原文 / 回执原文 / 理由 / 台词 / 倒计时**，
 * 并提供通过 / 打回 / 代打 / 恢复 / 回滚入口。
 *
 * 批次 45（契约 §51.6）追加：调度器失败自动暂停托管后，本页顶部出现「托管已被系统自动暂停」横幅
 * （错误码 / 时间 / 简述）与「重新开启托管」按钮；横幅判据是 `aiEnabled = 0` 且 `lastAutoPause != null`
 * （冒烟第 78 条）。
 */
const route = useRoute()
const router = useRouter()

const campaignId = computed(() => String(route.params.campaignId ?? ''))
const isShop = computed(() => auth.isShop.value)

const campaign = ref<CampaignView | null>(null)
const decisions = ref<AiDecisionView[]>([])
const campaignCharacters = ref<CampaignCharacterView[]>([])
const battles = ref<BattleView[]>([])

const loading = ref(false)
const acting = ref(false)
const errorText = ref('')

// ---------- 过滤（状态 / NPC / 战斗）----------
/** 默认「待审」：列表页是**待审队列**，不是全量历史（全量可以切状态筛）。 */
const statusFilter = ref('PENDING_REVIEW')
const npcFilter = ref('')
const battleFilter = ref('')

const statusItems = computed(() => dict.items('AI_DECISION_STATUS'))
const actionItems = computed(() => dict.items('AI_ACTION_TYPE'))

// ---------- 详情抽屉 ----------
const detailVisible = ref(false)
const detail = ref<AiDecisionDetailView | null>(null)
const detailLoading = ref(false)
const rejectFeedback = ref('')
/** 第二次点「打回」才提交：避免把反馈写错就发出去（契约 §46.3：打回会立刻重试一次）。 */
const rejectConfirming = ref(false)

/** 倒计时每秒重算用：`reviewDeadlineAt` 是服务端本地时间字符串。 */
const now = ref(Date.now())
let ticker: ReturnType<typeof setInterval> | null = null
const decision = computed(() => detail.value?.decision ?? null)
const remainingSeconds = computed(() => {
  const deadline = decision.value?.reviewDeadlineAt
  if (!deadline || decision.value?.status !== 'PENDING_REVIEW') {
    return null
  }
  const at = new Date(deadline).getTime()
  if (!Number.isFinite(at)) {
    return null
  }
  // 口径是 60 秒：客户端时钟微差 / 序列化精度可能算出 60.0x 秒，`ceil` 会短暂显示 61。
  // 显示层夹到 60（判定仍在服务端，这里只是展示，不能反过来改判定）。
  return Math.min(60, Math.max(0, Math.ceil((at - now.value) / 1000)))
})

const canApprove = computed(() => decision.value?.status === 'PENDING_REVIEW')
/** 打回只有在 `attemptNo < 3` 时才有意义（=3 再打回必是 40944）。 */
const canReject = computed(
  () => decision.value?.status === 'PENDING_REVIEW' && (decision.value?.attemptNo ?? 0) < 3
)
const canOverride = computed(
  () =>
    decision.value !== null &&
    ['PENDING_REVIEW', 'REJECTED', 'SUSPENDED'].includes(decision.value.status)
)
const canResume = computed(() => decision.value?.status === 'SUSPENDED')
const canRollback = computed(() => decision.value?.status === 'EXECUTED')

// ---------- 发起决策（主持人显式触发；没有自动轮转）----------
const triggerVisible = ref(false)
const triggerForm = reactive<{ characterId: string; battleId: string; roundNo?: number }>({
  characterId: '',
  battleId: '',
  roundNo: undefined
})
const triggerError = ref('')

/** 只有本战役里、店家名下的 NPC 卡能发起决策；人格未绑定时后端 `40000`。 */
const npcOptions = computed(() => campaignCharacters.value.filter((c) => c.characterKind === 'NPC'))
const battleOptions = computed(() => battles.value.filter((b) => b.status === 'ONGOING'))

// ---------- 代打 ----------
const overrideVisible = ref(false)
const overrideForm = reactive<{ actionType: string; paramsText: string; dialogueText: string; reason: string }>({
  actionType: '',
  paramsText: '{}',
  dialogueText: '',
  reason: ''
})
const overrideError = ref('')

/** 新的 AI 错误码（契约 §46.6）：通用码也给一句「这一码该怎么办」。 */
function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '参数不合法或前置不满足：发起决策的必须是本战役店家名下的 NPC 卡，且**已绑定人格**；代打也要求动作类型 / 参数合法'
    case 40300:
      return '需要店家（或管理员）账号才能操作 AI 托管与待审队列'
    case 40302:
      return '只能操作自己开的战役下的 AI 托管'
    case 40411:
      return '战役不存在，或你不是它的店家 / 管理员'
    case 40428:
      return 'AI 决策不存在，或不属于这个战役'
    case 40941:
      return '该战役未开启 AI 托管（或后端配置项 app.ai-center 未启用）——先在「AI 托管」弹窗里打开'
    case 40942:
      return '还有待审决策：前位行动未完成，整场暂停（业务规则 §18.1）——先把待审的几条处置完'
    case 40943:
      return '决策当前状态不允许这个操作（例如已回滚 / 尚未执行）'
    case 40944:
      return '打回次数已达上限（3 次），只能「代打」'
    case 40945:
      return '决策已超时暂停，需要先「恢复」再处置'
    case 40946:
      return '该决策已有异议（同一决策只允许一条）'
    case 50200:
      return 'AI 中心不可用（连接失败）——检查 app.ai-center 的地址与 stub 是否在跑'
    case 50201:
      return 'AI 中心决策超时（5 秒）'
    case 50202:
      return 'AI 回执不合协议（非 2xx / 不可解析 / 缺字段 / 动作越界），本次尝试已置 FAILED，可打回或代打'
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

function statusLabel(status: string | null | undefined): string {
  return status ? dict.label('AI_DECISION_STATUS', status) : '—'
}

function actionLabel(actionType: string | null | undefined): string {
  return actionType ? dict.label('AI_ACTION_TYPE', actionType) : '—'
}

function statusTagType(status: string | null | undefined): 'primary' | 'success' | 'warning' | 'info' | 'danger' {
  switch (status) {
    case 'PENDING_REVIEW':
      return 'warning'
    case 'APPROVED':
      return 'primary'
    case 'EXECUTED':
      return 'success'
    case 'REJECTED':
    case 'FAILED':
    case 'SUSPENDED':
      return 'danger'
    default:
      return 'info'
  }
}

/** 读列表：状态 / NPC / 战斗三个过滤直接交给后端（`status` 缺省 = 全部）。 */
async function loadList(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    decisions.value = await aiApi.decisions(campaignId.value, {
      status: statusFilter.value || undefined,
      characterId: npcFilter.value || undefined,
      battleId: battleFilter.value || undefined
    })
  } catch (e) {
    decisions.value = []
    fail(e)
  } finally {
    loading.value = false
  }
}

/** 读过滤下拉的选项（本战役角色卡 / 战斗）：失败只影响下拉，不把整页打成错误。 */
async function loadOptions(): Promise<void> {
  const [chars, battleList] = await Promise.allSettled([
    campaignCharacterApi.list(campaignId.value),
    battleApi.list(campaignId.value)
  ] as const)
  campaignCharacters.value = chars.status === 'fulfilled' ? (chars.value ?? []) : []
  battles.value = battleList.status === 'fulfilled' ? (battleList.value ?? []) : []
}

async function loadAll(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    campaign.value = await campaignApi.get(campaignId.value)
  } catch (e) {
    campaign.value = null
    errorText.value = errText(e)
    loading.value = false
    return
  }
  await Promise.all([loadList(), loadOptions()])
  loading.value = false
}

async function refresh(): Promise<void> {
  // 批次 45：刷新时连托管配置一起重读——「自动暂停」横幅就是靠 config 的 aiEnabled / lastAutoPause 判的
  await Promise.all([loadList(), loadOptions(), loadConfig()])
}

async function openDetail(row: AiDecisionView): Promise<void> {
  detailVisible.value = true
  detailLoading.value = true
  detail.value = null
  rejectConfirming.value = false
  rejectFeedback.value = ''
  errorText.value = ''
  // 倒计时以「打开详情的这一刻」为基准；不刷新的话会拿页面初始化时的旧 `now` 算，秒数会偏大
  now.value = Date.now()
  try {
    detail.value = await aiApi.decision(campaignId.value, row.decisionId)
    now.value = Date.now()
  } catch (e) {
    fail(e)
    detailVisible.value = false
  } finally {
    detailLoading.value = false
  }
}

/** 处置后重读详情 + 列表（状态 / attemptNo 都可能变了；不拿回包当唯一真源）。 */
async function reloadDetailAndList(): Promise<void> {
  if (decision.value) {
    try {
      detail.value = await aiApi.decision(campaignId.value, decision.value.decisionId)
    } catch (e) {
      fail(e)
    }
  }
  await loadList()
}

async function doApprove(): Promise<void> {
  if (!decision.value) {
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    const result = await aiApi.approve(campaignId.value, decision.value.decisionId)
    if (result.status === 'EXECUTED') {
      ElMessage.success('已通过并执行')
    } else {
      ElMessage.warning(`已通过，但校验 / 执行未成功：${result.feedback ?? statusLabel(result.status)}`)
    }
    await reloadDetailAndList()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

/** 打回：第一次点只是展开反馈框，第二次才真正提交（打回会立刻重试一次 AI 中心）。 */
async function doReject(): Promise<void> {
  if (!decision.value) {
    return
  }
  if (!rejectConfirming.value) {
    rejectConfirming.value = true
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    const result = await aiApi.reject(campaignId.value, decision.value.decisionId, rejectFeedback.value || undefined)
    ElMessage.success(`已打回，已用第 ${result.attemptNo ?? '?'} 次尝试重新请求 AI 中心`)
    rejectConfirming.value = false
    rejectFeedback.value = ''
    // 打回返回的是**新的**一次尝试（新 decisionId）：关掉详情，让主持人从列表里处置新行。
    detailVisible.value = false
    await loadList()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

async function doResume(): Promise<void> {
  if (!decision.value) {
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    await aiApi.resume(campaignId.value, decision.value.decisionId)
    ElMessage.success('已恢复为待审（倒计时重新计 60 秒）')
    await reloadDetailAndList()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

async function doRollback(): Promise<void> {
  if (!decision.value) {
    return
  }
  let reason = ''
  try {
    const result = await ElMessageBox.prompt(
      '回滚是**逻辑回滚**：只把决策置「已回滚」、撤回叙事展示并写审计；不反算数值、位置与物品。',
      '回滚这条 AI 动作',
      {
        type: 'warning',
        confirmButtonText: '确认回滚',
        cancelButtonText: '取消',
        inputPlaceholder: '回滚原因（可选）',
        inputType: 'textarea'
      }
    )
    reason = String(result.value ?? '')
  } catch {
    return // 取消
  }
  acting.value = true
  errorText.value = ''
  try {
    const result = await aiApi.rollback(campaignId.value, decision.value.decisionId, reason || undefined)
    if (result.status === 'ROLLED_BACK') {
      ElMessage.success('已回滚（叙事消息已撤回，玩家侧不再可见）')
    } else {
      ElMessage.warning(`回滚结果状态：${statusLabel(result.status)}`)
    }
    await reloadDetailAndList()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

function openOverride(): void {
  overrideError.value = ''
  overrideForm.actionType = decision.value?.actionType ?? ''
  overrideForm.paramsText = '{}'
  overrideForm.dialogueText = decision.value?.dialogueText ?? ''
  overrideForm.reason = ''
  overrideVisible.value = true
}

async function submitOverride(): Promise<void> {
  if (!decision.value) {
    return
  }
  overrideError.value = ''
  if (!overrideForm.actionType) {
    overrideError.value = '动作类型必填（只能是 6 类 AI 动作之一）'
    return
  }
  if (!overrideForm.reason.trim()) {
    overrideError.value = '代打必须写理由（会进审计）'
    return
  }
  let params: Record<string, unknown> = {}
  if (overrideForm.paramsText.trim()) {
    try {
      const parsed: unknown = JSON.parse(overrideForm.paramsText)
      if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) {
        overrideError.value = '参数必须是 JSON 对象（例如 {"row":1,"col":2}）'
        return
      }
      params = parsed as Record<string, unknown>
    } catch {
      overrideError.value = '参数不是合法 JSON'
      return
    }
  }
  acting.value = true
  try {
    const result = await aiApi.override(campaignId.value, decision.value.decisionId, {
      actionType: overrideForm.actionType,
      params,
      dialogueText: overrideForm.dialogueText || undefined,
      reason: overrideForm.reason
    })
    overrideVisible.value = false
    if (result.status === 'EXECUTED') {
      ElMessage.success('已代打并执行（同样留痕）')
    } else {
      ElMessage.warning(`代打已提交，状态：${statusLabel(result.status)}`)
    }
    await reloadDetailAndList()
  } catch (e) {
    overrideError.value = errText(e)
  } finally {
    acting.value = false
  }
}

function openTrigger(): void {
  triggerError.value = ''
  triggerForm.characterId = npcOptions.value[0]?.characterId ?? ''
  triggerForm.battleId = ''
  triggerForm.roundNo = undefined
  triggerVisible.value = true
}

async function submitTrigger(): Promise<void> {
  triggerError.value = ''
  if (!triggerForm.characterId) {
    triggerError.value = '请选一张本战役里的 NPC 卡（必须先绑定人格）'
    return
  }
  acting.value = true
  try {
    const detailView = await aiApi.trigger(campaignId.value, {
      characterId: triggerForm.characterId,
      battleId: triggerForm.battleId || undefined,
      roundNo: triggerForm.roundNo
    })
    triggerVisible.value = false
    ElMessage.success('已向 AI 中心发起决策（同步返回），结果见列表 / 详情')
    await loadList()
    await openDetail(detailView.decision)
  } catch (e) {
    triggerError.value = errText(e)
  } finally {
    acting.value = false
  }
}

/** 配置弹窗（本页只读展示托管是否开启，改配置在战役详情页的「AI 托管」弹窗）。 */
const config = ref<AiConfigView | null>(null)

/**
 * 批次 45（契约 §51.3 / §51.6）：失败策略 = **自动暂停该战役托管**（不在本页重试、不自动恢复）。
 *
 * 横幅条件：`aiEnabled = false` **且** `lastAutoPause != null`（后端取最近一条系统写入的暂停日志）。
 * 只有这一种情况显示「已被系统自动暂停」，并把错误码 / 时间 / 简述给主持人看。
 */
const autoPaused = computed(
  // `!= null` 而不是 `!== null`：旧后端没有该字段（undefined）时也按「无暂停记录」处理
  () => config.value !== null && config.value.aiEnabled !== true && config.value.lastAutoPause != null
)
const autoPause = computed(() => config.value?.lastAutoPause ?? null)

/** 横幅错误码的处置提示（三种失败码来自契约 §51.3，口径同 §46.6）。 */
function autoPauseHint(code: number | null | undefined): string {
  switch (code) {
    case 50200:
      return 'AI 中心不可用（连接失败）'
    case 50201:
      return 'AI 中心决策超时'
    case 50202:
      return 'AI 回执不合协议'
    default:
      return ''
  }
}

/**
 * 「重新开启托管」：走既有 `PUT /ai/config`（**整体替换**）。
 *
 * 注意两字段与规则 / 备注都要按当前配置回传——只把 `aiEnabled` 置 1 会把自动轮转与审核策略一起清掉。
 */
async function doReopenHosting(): Promise<void> {
  const current = config.value
  if (!current) {
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    const saved = await aiApi.saveConfig(campaignId.value, {
      aiEnabled: true,
      autoRotationEnabled: current.autoRotationEnabled === true,
      autoRotationIntervalSeconds: current.autoRotationIntervalSeconds ?? 3,
      note: current.note ?? '',
      rules: (current.rules ?? []).map((rule) => ({
        scopeType: rule.scopeType,
        scopeValue: rule.scopeValue,
        autoApprove: rule.autoApprove === true,
        note: rule.note ?? null
      }))
    })
    config.value = saved
    ElMessage.success('已重新开启 AI 托管（自动轮转与审核策略保持原设置）')
    await loadList()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

async function loadConfig(): Promise<void> {
  try {
    config.value = await aiApi.config(campaignId.value)
  } catch {
    config.value = null
  }
}

/**
 * 返回**管理页**（成员 / 场次 / 出勤 / 结束取消）。
 *
 * 批次 49（契约 §54.10）：`/campaigns/{id}` 已是**战役桌面**，「AI 托管」与「待审队列」
 * 的入口都在管理页——所以这里回到管理页才与来路一致（回到桌面会点不到同一个入口）。
 */
function goBack(): void {
  void router.push(`/campaigns/${campaignId.value}/manage`)
}

watch(
  () => campaignId.value,
  () => {
    if (!isShop.value || !campaignId.value) {
      return
    }
    void loadAll()
    void loadConfig()
  },
  { immediate: true }
)

// 倒计时：只在详情抽屉里、且是待审时每秒刷新一次（不轮询后端；到点后要手动刷新才看到 SUSPENDED）
watch(
  () => detailVisible.value,
  (visible) => {
    if (visible && !ticker) {
      ticker = setInterval(() => {
        now.value = Date.now()
      }, 1000)
    }
    if (!visible && ticker) {
      clearInterval(ticker)
      ticker = null
    }
  }
)

onBeforeUnmount(() => {
  if (ticker) {
    clearInterval(ticker)
    ticker = null
  }
})

/** 详情抽屉里「请求 / 回执原文」折行展示用（原样 JSON 字符串，不做二次解析）。 */
function prettyJson(raw: string | null): string {
  if (!raw) {
    return '（空）'
  }
  try {
    return JSON.stringify(JSON.parse(raw), null, 2)
  } catch {
    return raw
  }
}
</script>

<template>
  <div v-if="!isShop" class="page">
    <el-card>
      <el-empty description="这是店家侧的待审队列。玩家请在「我的战役」里查看叙事消息。" />
    </el-card>
  </div>

  <div v-else class="page" data-testid="ai-review-page">
    <el-card v-loading="loading">
      <template #header>
        <div class="card-header">
          <span>AI 待审队列 · {{ campaign?.campaignName ?? campaignId }}</span>
          <div class="actions">
            <el-button data-testid="ai-review-back" @click="goBack">返回战役详情</el-button>
            <el-button data-testid="ai-review-trigger" type="primary" :disabled="!config?.aiEnabled" @click="openTrigger">
              发起 AI 决策
            </el-button>
            <el-button data-testid="ai-review-refresh" :loading="loading" @click="refresh">刷新</el-button>
          </div>
        </div>
      </template>

      <!-- 批次 45（契约 §51.3 / §51.6）：后端调度器失败 → 自动暂停托管 → 顶部横幅 + 重新开启入口 -->
      <el-alert v-if="autoPaused" data-testid="ai-review-auto-paused" type="error" :closable="false" class="alert">
        <template #title>托管已被系统自动暂停</template>
        <div class="auto-pause-line">
          错误码
          <el-tag type="danger" size="small" data-testid="ai-review-auto-pause-code">{{ autoPause?.errorCode }}</el-tag>
          <span data-testid="ai-review-auto-pause-hint">{{ autoPauseHint(autoPause?.errorCode) }}</span>
          · 时间 <span data-testid="ai-review-auto-pause-at">{{ fmtDateTime(autoPause?.at) }}</span>
        </div>
        <div class="auto-pause-line" data-testid="ai-review-auto-pause-detail">{{ autoPause?.detail || '（无简述）' }}</div>
        <div class="auto-pause-line">
          <el-button
            type="primary"
            size="small"
            :loading="acting"
            data-testid="ai-review-reopen-hosting"
            @click="doReopenHosting"
          >
            重新开启托管
          </el-button>
          <el-text size="small" type="info">
            失败后不会自动恢复、不重试队列：主持人重新开启后才能继续（§51.3）。
          </el-text>
        </div>
      </el-alert>
      <el-alert
        v-else-if="config && !config.aiEnabled"
        data-testid="ai-review-disabled"
        type="warning"
        :closable="false"
        class="alert"
        title="该战役未开启 AI 托管（40941）：先在战役详情页的「AI 托管」弹窗里打开开关并保存。"
      />
      <el-alert
        v-else-if="config && !config.aiCenterEnabled"
        data-testid="ai-review-center-off"
        type="warning"
        :closable="false"
        class="alert"
        title="后端配置项 app.ai-center 未启用或未填 base-url：发起决策会 40941（这是部署配置，不是战役开关）。"
      />
      <el-alert v-if="errorText" :title="errorText" data-testid="ai-review-error" type="error" :closable="false" class="alert" />

      <el-text size="small" type="info" class="note">
        默认全审：决策先落「待审」，处置后才执行。待审窗口内整场暂停（40942）；人审 60 秒为惰性超时——
        到点后读取才会置「超时暂停」，没有后台任务。
      </el-text>

      <div class="filters">
        <el-select
          v-model="statusFilter"
          clearable
          placeholder="全部状态"
          class="w200"
          data-testid="ai-review-status-filter"
          @change="loadList"
        >
          <el-option v-for="item in statusItems" :key="item.itemCode" :label="item.itemLabel" :value="item.itemCode" />
        </el-select>
        <el-select
          v-model="npcFilter"
          clearable
          filterable
          placeholder="全部 NPC"
          class="w220"
          data-testid="ai-review-npc-filter"
          @change="loadList"
        >
          <el-option
            v-for="c in campaignCharacters"
            :key="c.characterId"
            :label="c.characterName ?? c.characterId"
            :value="c.characterId"
          />
        </el-select>
        <el-select
          v-model="battleFilter"
          clearable
          placeholder="全部战斗"
          class="w240"
          data-testid="ai-review-battle-filter"
          @change="loadList"
        >
          <el-option
            v-for="b in battles"
            :key="b.battleId"
            :label="`第 ${b.roundNo ?? '—'} 回合 · ${b.status}`"
            :value="b.battleId"
          />
        </el-select>
      </div>

      <el-table v-loading="loading" :data="decisions" border data-testid="ai-review-table">
        <el-table-column label="状态" width="120">
          <template #default="{ row }">
            <el-tag :type="statusTagType(row.status)" data-testid="ai-review-row-status">
              {{ statusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="NPC" min-width="150">
          <template #default="{ row }">{{ row.characterName ?? row.characterId }}</template>
        </el-table-column>
        <el-table-column label="尝试" width="80">
          <template #default="{ row }">第 {{ row.attemptNo ?? '—' }} 次</template>
        </el-table-column>
        <el-table-column label="动作" width="110">
          <template #default="{ row }">{{ actionLabel(row.actionType) }}</template>
        </el-table-column>
        <el-table-column label="台词 / 叙述" min-width="240">
          <template #default="{ row }">{{ row.dialogueText ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="理由" min-width="220">
          <template #default="{ row }">{{ row.reason ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="待审截止" width="180">
          <template #default="{ row }">{{ fmtDateTime(row.reviewDeadlineAt) }}</template>
        </el-table-column>
        <el-table-column label="创建时间" width="180">
          <template #default="{ row }">{{ fmtDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="100" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" data-testid="ai-review-open" @click="openDetail(row)">详情</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="没有符合条件的决策。换一下状态 / NPC / 战斗过滤，或去战役详情页发起一次 AI 决策。" />
        </template>
      </el-table>
    </el-card>

    <!-- 详情抽屉：请求快照 / 回执原文 / 理由 / 台词 / 60 秒倒计时 + 五类处置 -->
    <el-drawer v-model="detailVisible" title="决策详情" size="760px" data-testid="ai-review-drawer">
      <el-skeleton v-if="detailLoading" :rows="8" animated />
      <template v-else-if="decision">
        <el-descriptions :column="2" border class="meta">
          <el-descriptions-item label="状态">
            <el-tag :type="statusTagType(decision.status)" data-testid="ai-review-status">
              {{ statusLabel(decision.status) }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="尝试次数">
            <span data-testid="ai-review-attempt">第 {{ decision.attemptNo ?? '—' }} 次</span>
          </el-descriptions-item>
          <el-descriptions-item label="NPC">
            <span data-testid="ai-review-npc">{{ decision.characterName ?? decision.characterId }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="人格">
            {{ decision.personaId ?? '—' }}
          </el-descriptions-item>
          <el-descriptions-item label="动作类别">
            <span data-testid="ai-review-action">{{ actionLabel(decision.actionType) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="自动通过">
            {{ decision.autoApproved ? '是（命中审核规则）' : '否' }}
          </el-descriptions-item>
          <el-descriptions-item label="战斗 / 回合">
            {{ decision.battleId ?? '（战斗外）' }} / {{ decision.roundNo ?? '—' }}
          </el-descriptions-item>
          <el-descriptions-item label="待审截止">{{ fmtDateTime(decision.reviewDeadlineAt) }}</el-descriptions-item>
          <el-descriptions-item label="决策ID" :span="2">
            <CopyableIdText :value="decision.decisionId" testid="ai-review-decision-id" name="决策ID" />
          </el-descriptions-item>
          <el-descriptions-item label="请求ID" :span="2">{{ decision.requestId }}</el-descriptions-item>
        </el-descriptions>

        <!-- 60 秒倒计时（惰性超时；到 0 后要刷新列表 / 详情才会看到「超时暂停」） -->
        <div class="countdown-block">
          <el-text v-if="remainingSeconds !== null" data-testid="ai-review-countdown" type="warning" class="countdown">
            剩余 {{ remainingSeconds }} 秒（人审超时后置「超时暂停」，不自动推进）
          </el-text>
          <el-text v-else data-testid="ai-review-countdown-state" size="small" type="info">
            当前状态「{{ statusLabel(decision.status) }}」没有待审计时。
          </el-text>
        </div>

        <el-descriptions :column="1" border class="meta">
          <el-descriptions-item label="台词 / 叙述">
            <span data-testid="ai-review-dialogue">{{ decision.dialogueText ?? '—' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="AI 理由">
            <span data-testid="ai-review-reason">{{ decision.reason ?? '—' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="打回反馈">
            <span data-testid="ai-review-feedback">{{ decision.feedback ?? '—' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="执行引用">{{ decision.executionRef ?? '—' }}</el-descriptions-item>
          <el-descriptions-item label="异议（玩家）">
            <div data-testid="ai-review-objection">
              <template v-if="decision.objectionBy">
                {{ decision.objectionBy }} · {{ decision.objectionReason ?? '（未写原因）' }} ·
                {{ fmtDateTime(decision.objectedAt) }}
              </template>
              <template v-else>玩家未提异议</template>
            </div>
          </el-descriptions-item>
          <el-descriptions-item label="回滚">
            <template v-if="decision.rolledBackAt">
              已回滚 · {{ decision.rollbackReason ?? '（未写原因）' }} · {{ fmtDateTime(decision.rolledBackAt) }}
            </template>
            <template v-else>未回滚</template>
          </el-descriptions-item>
        </el-descriptions>

        <div class="sub-title">本回合合法动作（请求体 legalActions）</div>
        <div data-testid="ai-review-legal-actions">
          <el-tag v-for="t in detail?.legalActions ?? []" :key="t" class="inline-tag" size="small">
            {{ actionLabel(t) }}
          </el-tag>
          <el-text v-if="(detail?.legalActions ?? []).length === 0" size="small" type="info">（无）</el-text>
        </div>

        <div class="sub-title">请求原文（发往 AI 中心的 JSON）</div>
        <pre class="payload" data-testid="ai-review-request">{{ prettyJson(detail?.requestPayload ?? null) }}</pre>

        <div class="sub-title">回执原文（AI 中心返回的 JSON）</div>
        <pre class="payload" data-testid="ai-review-response">{{ prettyJson(detail?.responsePayload ?? null) }}</pre>

        <div v-if="rejectConfirming" class="reject-block">
          <el-input
            v-model="rejectFeedback"
            type="textarea"
            :rows="2"
            maxlength="500"
            show-word-limit
            placeholder="打回原因（会带给 AI 中心作为 feedback；也会重试一次）"
            data-testid="ai-review-reject-feedback"
          />
          <el-text size="small" type="info">再点一次「确认打回」提交；当前第 {{ decision.attemptNo ?? '?' }} 次尝试。</el-text>
        </div>

        <div class="actions">
          <el-button
            v-if="canApprove"
            type="success"
            :loading="acting"
            data-testid="ai-review-approve"
            @click="doApprove"
          >
            通过并执行
          </el-button>
          <el-button v-if="canReject" type="danger" :loading="acting" data-testid="ai-review-reject" @click="doReject">
            {{ rejectConfirming ? '确认打回' : '打回（带反馈）' }}
          </el-button>
          <el-text v-if="decision.status === 'PENDING_REVIEW' && !canReject" size="small" type="warning">
            打回次数已达上限（第 3 次尝试），只能代打。
          </el-text>
          <el-button v-if="canOverride" type="warning" data-testid="ai-review-override" @click="openOverride">
            代打
          </el-button>
          <el-button v-if="canResume" type="primary" :loading="acting" data-testid="ai-review-resume" @click="doResume">
            恢复为待审
          </el-button>
          <el-button v-if="canRollback" type="danger" :loading="acting" data-testid="ai-review-rollback" @click="doRollback">
            逻辑回滚
          </el-button>
        </div>
      </template>
      <el-empty v-else description="没有读到决策详情" />
    </el-drawer>

    <!-- 发起决策（主持人显式触发；没有自动轮转调度） -->
    <el-dialog v-model="triggerVisible" title="发起一次 AI 决策" width="560px" data-testid="ai-review-trigger-dialog">
      <el-alert
        type="info"
        :closable="false"
        class="alert"
        title="项目会组装按该 NPC 视角裁剪的感知快照与合法动作清单，同步调用 AI 中心（5 秒超时）；回执一律先落待审，除非命中自动通过规则。"
      />
      <el-alert v-if="triggerError" :title="triggerError" type="error" :closable="false" class="alert" />
      <el-form label-width="96px">
        <el-form-item label="NPC 卡" required>
          <el-select v-model="triggerForm.characterId" filterable placeholder="选本战役里的 NPC" data-testid="ai-review-trigger-npc">
            <el-option
              v-for="c in npcOptions"
              :key="c.characterId"
              :label="`${c.characterName ?? c.characterId}（${c.status}）`"
              :value="c.characterId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="战斗">
          <el-select v-model="triggerForm.battleId" clearable placeholder="战斗外（叙事类）" data-testid="ai-review-trigger-battle">
            <el-option
              v-for="b in battleOptions"
              :key="b.battleId"
              :label="`第 ${b.roundNo ?? '—'} 回合`"
              :value="b.battleId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="回合号">
          <el-input-number v-model="triggerForm.roundNo" :min="1" :max="9999" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="triggerVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" data-testid="ai-review-trigger-submit" @click="submitTrigger">
          发起决策
        </el-button>
      </template>
    </el-dialog>

    <!-- 代打：主持人直接给 6 类动作之一（同样留痕） -->
    <el-dialog v-model="overrideVisible" title="主持人代打" width="620px" data-testid="ai-review-override-dialog">
      <el-alert v-if="overrideError" :title="overrideError" type="error" :closable="false" class="alert" />
      <el-form label-width="96px">
        <el-form-item label="动作类型" required>
          <el-select v-model="overrideForm.actionType" placeholder="选 6 类 AI 动作之一" data-testid="ai-review-override-action">
            <el-option v-for="item in actionItems" :key="item.itemCode" :label="item.itemLabel" :value="item.itemCode" />
          </el-select>
        </el-form-item>
        <el-form-item label="参数 JSON">
          <el-input v-model="overrideForm.paramsText" type="textarea" :rows="3" data-testid="ai-review-override-params" />
        </el-form-item>
        <el-form-item label="台词 / 叙述">
          <el-input v-model="overrideForm.dialogueText" type="textarea" :rows="3" maxlength="4000" show-word-limit data-testid="ai-review-override-dialogue" />
        </el-form-item>
        <el-form-item label="理由" required>
          <el-input v-model="overrideForm.reason" maxlength="500" show-word-limit data-testid="ai-review-override-reason" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="overrideVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" data-testid="ai-review-override-submit" @click="submitOverride">
          代打并执行
        </el-button>
      </template>
    </el-dialog>
  </div>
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
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.alert {
  margin-bottom: 12px;
}
.auto-pause-line {
  margin-top: 4px;
  line-height: 1.7;
  word-break: break-all;
}
.note {
  display: block;
  margin: 4px 0 12px;
}
.filters {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.w200 {
  width: 200px;
}
.w220 {
  width: 220px;
}
.w240 {
  width: 240px;
}
.meta {
  margin-bottom: 12px;
}
.countdown-block {
  margin: 8px 0 12px;
}
.countdown {
  font-weight: 600;
}
.sub-title {
  font-weight: 600;
  margin: 12px 0 6px;
}
.payload {
  max-height: 220px;
  overflow: auto;
  margin: 0;
  padding: 8px;
  background: var(--el-fill-color-light);
  border-radius: 4px;
  font-size: 12px;
  white-space: pre-wrap;
  word-break: break-all;
}
.inline-tag {
  margin: 0 6px 6px 0;
}
.reject-block {
  margin: 12px 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.actions {
  margin-top: 16px;
}
</style>
