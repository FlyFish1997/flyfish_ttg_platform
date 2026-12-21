<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { campaignApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import type {
  CampaignSessionView,
  CampaignView,
  CampaignWorldviewView,
  JoinedCampaignView
} from '../../api/types'

/**
 * 玩家侧「战役详情」抽屉（Lead 裁定：**不新增路由**，从 `/my-campaigns` 与
 * `/my-campaigns/history` 点行打开）。
 *
 * 数据来源是**两个不同的视图**，别混：
 * - `row`（`JoinedCampaignView`，父页面的列表行）：**玩家侧**视图，**只有它有 `shopName`（店家名）**；
 * - `campaignApi.get()`（`CampaignView`）：**店家视角**视图，补 `playerLimit` / `summary` 这类详情，
 *   **它没有 `shopName`**（店家看自己的战役，没必要带自己的名字）——所以店家名必须取自 `row`。
 *   ⚠️ 别为了这里方便去给 `CampaignView` 加 `shopName`：那会为一个 UI 便利扩契约面。
 *
 * 可见性口径（§14.6 裁定）：场次列表 `GET /api/campaigns/{id}/sessions` 对**店家或该战役成员**可见，
 * 所以玩家能调；而**全量出勤 `GET /sessions/{id}/attendance` 是店家专属**——本抽屉里没有它。
 *
 * 另外两处刻意不做：
 * 1. **每场"我的出勤"不接 UI**——那要按场次逐个调 `attendance/me`（N+1），收益不值（Lead 已裁定）；
 *    用户要的"我在历史对局里的出勤"在 `/my-campaigns/history` 的聚合计数里已经有了；
 * 2. 抽屉里**没有任何写操作**：玩家侧只读。
 */
const props = defineProps<{
  visible: boolean
  /** 父页面点开的那一行；`campaignId` 也由它带出，避免"id 与 row 指向不同战役"这类不一致。 */
  row: JoinedCampaignView | null
}>()
const emit = defineEmits<{ 'update:visible': [value: boolean] }>()

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'
interface SessionRow extends CampaignSessionView {
  statusText: string
  statusType: TagType
  statusStyle: Record<string, string>
}

const campaign = ref<CampaignView | null>(null)
const sessions = ref<CampaignSessionView[]>([])
/** 世界观（剧本发布快照，只读；批次 159 / 契约 §149.5）：`null` = 该剧本发布时没有冻结世界观。 */
const worldview = ref<CampaignWorldviewView | null>(null)
const worldviewError = ref('')
const loading = ref(false)
const errorText = ref('')

const campaignId = computed(() => props.row?.campaignId ?? '')

function hintOf(code: number): string {
  switch (code) {
    case 40411:
      return '战役不存在，或你不在其中'
    case 40300:
      return '这个接口对账号类型有要求'
    case 40943:
      return '这条决策当前状态不允许提异议（只有已执行的决策可以提）'
    case 40946:
      return '这条决策已经有异议了（同一决策只允许一条）'
    default:
      return ''
  }
}

function errText(e: unknown): string {
  if (e instanceof ApiError) {
    const hint = hintOf(e.code)
    return `${e.message}（错误码 ${e.code}）${hint ? '，' + hint : ''}`
  }
  return e instanceof Error ? e.message : '加载失败，请稍后再试'
}

function fmt(t: string | null): string {
  return t ? t.replace('T', ' ').slice(0, 19) : '—'
}

/** 字典色值 → 标签内联样式；字典没给颜色就用 Element Plus 默认样式。 */
function tagStyle(code: string | null): Record<string, string> {
  const color = dict.color('SESSION_STATUS', code)
  return color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
}

/**
 * §14.6：字典 `SESSION_STATUS` **没有「进行中」**——开始后状态仍是「计划中」，
 * 靠「实际开始时间非空 + 实际结束时间为空」表示进行中，**界面自己加这个标签**（不往字典塞新码值）。
 */
function isRunning(s: CampaignSessionView): boolean {
  return s.status === 'PLANNED' && s.actualStartAt !== null && s.actualEndAt === null
}

const infoRows = computed<{ label: string; value: string }[]>(() => {
  const r = props.row
  const c = campaign.value
  if (!r && !c) {
    return []
  }
  return [
    { label: '战役名', value: r?.campaignName ?? c?.campaignName ?? '—' },
    { label: '状态', value: dict.label('CAMPAIGN_STATUS', r?.status ?? c?.status) },
    { label: '剧本', value: r?.scenarioName ?? c?.scenarioName ?? '—' },
    // 店家名只有玩家侧列表视图（`JoinedCampaignView`）才有，`CampaignView` 里根本没这个字段
    { label: '店家', value: r?.shopName ?? '—' },
    { label: '成员数', value: `${r?.memberCount ?? c?.memberCount ?? '—'}` },
    { label: '场次数', value: `${r?.sessionCount ?? c?.sessionCount ?? '—'}` },
    { label: '人数上限', value: !c || c.playerLimit === null ? '—' : String(c.playerLimit) },
    { label: '起止日期', value: `${r?.startDate ?? c?.startDate ?? '—'} ~ ${r?.endDate ?? c?.endDate ?? '—'}` },
    { label: '下一场', value: fmt(r?.nextSessionAt ?? c?.nextSessionAt ?? null) },
    { label: '简介', value: c?.summary ?? '—' }
  ]
})

const sessionViews = computed<SessionRow[]>(() =>
  sessions.value.map((s) =>
    isRunning(s)
      ? { ...s, statusText: '进行中', statusType: 'warning', statusStyle: {} }
      : { ...s, statusText: dict.label('SESSION_STATUS', s.status), statusType: 'info', statusStyle: tagStyle(s.status) }
  )
)

async function load(id: string): Promise<void> {
  loading.value = true
  errorText.value = ''
  campaign.value = null
  sessions.value = []
  worldview.value = null
  worldviewError.value = ''
  // 三个请求互不依赖：一个失败不该把另一个的结果也丢掉
  const [info, list, worldviewRead] = await Promise.allSettled([
    campaignApi.get(id),
    campaignApi.sessions(id),
    campaignApi.worldview(id)
  ] as const)
  if (info.status === 'fulfilled') {
    campaign.value = info.value
  } else {
    errorText.value = errText(info.reason)
  }
  if (list.status === 'fulfilled') {
    sessions.value = list.value ?? []
  } else if (!errorText.value) {
    errorText.value = errText(list.reason)
  }
  if (worldviewRead.status === 'fulfilled') {
    worldview.value = worldviewRead.value
  } else {
    // 世界观读不到只影响这一块（契约 §149.5：没有快照回 null，不报错），不把整页打成错误
    worldviewError.value = errText(worldviewRead.reason)
  }
  loading.value = false
}

// 打开时（或换了一条战役）才去拉数据，避免抽屉没开就发请求
watch(
  () => [props.visible, campaignId.value] as const,
  ([visible, id]) => {
    if (visible && id) {
      void load(id)
    }
  }
)
</script>

<template>
  <el-drawer
    :model-value="visible"
    title="战役详情（只读）"
    size="620px"
    @update:model-value="emit('update:visible', $event)"
  >
    <el-skeleton v-if="loading" :rows="6" animated />
    <template v-else>
      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

      <el-descriptions v-if="infoRows.length > 0" :column="1" border class="meta">
        <el-descriptions-item v-for="d in infoRows" :key="d.label" :label="d.label">{{ d.value }}</el-descriptions-item>
      </el-descriptions>
      <el-empty v-else-if="!errorText" description="没有读到战役信息" />

      <el-divider />

      <!-- 批次 159（契约 §149.5）：只读「世界观（剧本发布快照）」，与店家侧详情同一个接口。 -->
      <div class="sub-title" data-testid="campaign-worldview">世界观（剧本发布快照）</div>
      <template v-if="worldview">
        <div class="worldview-title" data-testid="campaign-worldview-title">{{ worldview.title || '（无标题）' }}</div>
        <el-text v-if="worldview.snapshotAt" size="small" type="info" class="note">
          快照时间：{{ fmt(worldview.snapshotAt) }}
        </el-text>
        <div class="worldview-content" data-testid="campaign-worldview-content">{{ worldview.content || '（正文为空）' }}</div>
      </template>
      <el-empty v-else description="本剧本发布时没有冻结世界观" data-testid="campaign-worldview-empty" />
      <el-text
        v-if="worldviewError"
        size="small"
        type="warning"
        class="note"
        data-testid="campaign-worldview-error"
      >
        {{ worldviewError }}
      </el-text>

      <el-divider />

      <div class="sub-title">场次（{{ sessionViews.length }}）</div>
      <el-table :data="sessionViews" border size="small">
        <el-table-column prop="sessionNo" label="场次" width="80" />
        <el-table-column label="计划时间" min-width="170">
          <template #default="{ row }">{{ fmt(row.plannedStartAt) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag size="small" :type="row.statusType" :style="row.statusStyle">{{ row.statusText }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="进度章节" min-width="150">
          <template #default="{ row }">{{ row.progressChapterName ?? '—' }}</template>
        </el-table-column>
        <template #empty>
          <el-empty description="这场战役还没有排场次" />
        </template>
      </el-table>

      <el-text size="small" type="info" class="note">
        只读：场次与出勤由店家记录。玩家侧不显示全量出勤（那是店家的接口）；整场战役里「我的出勤」汇总在「历史对局」页。
      </el-text>

      <el-divider />

    </template>
  </el-drawer>
</template>

<style scoped>
.alert {
  margin-bottom: 12px;
}
.meta {
  margin-bottom: 8px;
}
.sub-title {
  font-weight: 600;
  margin-bottom: 8px;
}
.note {
  display: block;
  margin-top: 8px;
}
.narrative-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.narrative-item {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  padding: 8px 10px;
}
.narrative-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 6px;
}
.narrative-who {
  font-weight: 600;
}
.narrative-content {
  white-space: pre-wrap;
  word-break: break-word;
  line-height: 1.6;
}
/* 批次 159（契约 §149.5）：只读世界观块 */
.worldview-title {
  font-weight: 600;
  margin-bottom: 4px;
}
.worldview-content {
  white-space: pre-wrap;
  word-break: break-word;
  line-height: 1.7;
}
.inline-tag {
  margin-left: 0;
}
</style>
