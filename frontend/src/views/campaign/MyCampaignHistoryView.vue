<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { campaignApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import type { AttendanceSummary, JoinedCampaignView } from '../../api/types'
import MyCampaignDetailDrawer from './MyCampaignDetailDrawer.vue'

/**
 * 历史对局（`docs/接口契约.md` §14.3 玩家侧，`GET /api/campaigns/joined/history`）。
 *
 * - 只返回**我参加过的**、状态为「已完结 / 已取消」的战役，外加**我在其中的出勤概况**
 *   （`myAttendance`，契约 §14.4：该字段**只有这个接口有值**，进行中的列表里是 `null`）；
 * - 出勤由店家按场次记录，**玩家侧只读**——本页没有任何写操作、也没有"拉人 / 加成员"入口；
 * - 剧本同样「名字可见、内容不可见」（§14.1 澄清），本页不调任何 `/api/scenarios/**`。
 *
 * ⚠️ 交接点：`campaignApi` / `JoinedCampaignView` / `AttendanceSummary` 由 Lead 串行加进
 * `src/api/**`（冻结契约，我不动）。
 */
const rows = ref<JoinedCampaignView[]>([])
const loading = ref(false)
const errorText = ref('')

// 战役详情抽屉（Lead 裁定：**不新增路由**，点行或点「详情」打开；抽屉里只读）
const detailVisible = ref(false)
const detailRow = ref<JoinedCampaignView | null>(null)

function openDetail(row: JoinedCampaignView): void {
  detailRow.value = row
  detailVisible.value = true
}

function hintOf(code: number): string {
  switch (code) {
    case 40300:
      return '这个接口对账号类型有要求'
    case 40411:
      return '战役不存在，或你不在其中'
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
function statusStyle(code: string | null): Record<string, string> {
  const color = dict.color('CAMPAIGN_STATUS', code)
  return color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
}

/** 出勤概况 → 一句中文；文案一律走字典 `ATTENDANCE_STATUS`，不硬编码四态的中文。 */
function attendanceText(a: AttendanceSummary | null): string {
  if (!a) {
    return '未记录'
  }
  const items: [string, number][] = [
    ['PRESENT', a.present],
    ['LATE', a.late],
    ['ABSENT', a.absent],
    ['LEAVE', a.leave]
  ]
  return items.map(([code, n]) => `${dict.label('ATTENDANCE_STATUS', code)} ${n}`).join(' · ')
}

/** 展示字段在脚本里算好：模板里不必层层判空，也不硬编码中文。 */
const rowViews = computed(() =>
  rows.value.map((c) => ({
    ...c,
    statusLabel: dict.label('CAMPAIGN_STATUS', c.status),
    statusStyle: statusStyle(c.status),
    attendanceText: attendanceText(c.myAttendance),
    endDateText: fmt(c.endDate)
  }))
)

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    rows.value = (await campaignApi.joinedHistory()) ?? []
  } catch (e) {
    rows.value = []
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  void dict.load()
  void load()
})
</script>

<template>
  <div class="page">
    <el-card>
      <template #header>
        <div class="head">
          <span>历史对局</span>
          <el-button :loading="loading" @click="load">刷新</el-button>
        </div>
      </template>

      <el-text size="small" type="info" class="hint">
        我参加过的已完结 / 已取消战役，以及我在其中的出勤。「我的出勤」由店家按场次记录，这里只读。
      </el-text>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

      <el-table v-loading="loading" :data="rowViews" border @row-click="openDetail">
        <el-table-column prop="campaignName" label="战役名" min-width="180" />
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag size="small" :style="row.statusStyle">{{ row.statusLabel }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="剧本" min-width="150">
          <template #default="{ row }">{{ row.scenarioName ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="店家" min-width="130">
          <template #default="{ row }">{{ row.shopName ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="场次数" width="90">
          <template #default="{ row }">{{ row.sessionCount }}</template>
        </el-table-column>
        <el-table-column label="结团日期" width="180">
          <template #default="{ row }">{{ row.endDateText }}</template>
        </el-table-column>
        <el-table-column label="我的出勤" min-width="260">
          <template #default="{ row }">{{ row.attendanceText }}</template>
        </el-table-column>
        <el-table-column label="操作" width="90" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row)">详情</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="还没有历史对局。参加过的战役完结或被取消后会出现在这里。" />
        </template>
      </el-table>

      <el-text size="small" type="info" class="note">
        剧本只显示名字：玩家看不到剧本内容（契约 §14.1 澄清）。进行中的战役在「我的战役」里看。点行可看战役详情与场次。
      </el-text>
    </el-card>

    <MyCampaignDetailDrawer :visible="detailVisible" :row="detailRow" @update:visible="detailVisible = $event" />
  </div>
</template>

<style scoped>
.page {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.hint {
  display: block;
  margin-bottom: 12px;
}
.alert {
  margin-bottom: 12px;
}
.note {
  display: block;
  margin-top: 8px;
}
</style>
