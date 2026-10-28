<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ApiError } from '../../../api/client'
import { campaignApi } from '../../../api/endpoints'
import type { CampaignHistoryView } from '../../../api/types'
import { dict } from '../../../stores/dict'
import { auth } from '../../../stores/auth'

/**
 * 历史战役（店家侧）：**已完结 / 已取消**的战役（`GET /api/campaigns/history`）。
 *
 * 两个口径：
 * 1. `GET /api/campaigns/mine` **只返回未结束的**（§14.6），历史一律走这个接口，**前端不自己筛**；
 * 2. 「回看」复用同一个管理页（`/campaigns/{id}/manage?readonly=1`），写操作在那边按状态自动隐藏。
 *    批次 49（契约 §54.10）：`/campaigns/{id}` 已改成**战役桌面**，所以回看必须显式带上 `/manage`
 *    ——否则会落到桌面（那里没有成员 / 场次 / 出勤）。
 *
 * 出勤概况来自 `attendanceSummary`（**嵌套对象**，与玩家侧 `myAttendance` 同一形状），
 * 由后端按该战役**所有已结束场次**的 `T_SESSION_ATTENDANCE` 计数拼好——前端不自己 join。
 */
const router = useRouter()

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

const isShop = computed(() => auth.isShop.value)

const rows = ref<CampaignHistoryView[]>([])
const loading = ref(false)
const errorText = ref('')

const totalSessions = computed(() => rows.value.reduce((sum, r) => sum + (r.sessionCount ?? 0), 0))

/** 出勤总人次 = 四种状态的计数之和（到场 + 迟到 + 缺席 + 请假）。 */
const totalAttendance = computed(() =>
  rows.value.reduce((sum, r) => {
    const s = r.attendanceSummary
    return sum + (s ? s.present + s.late + s.absent + s.leave : 0)
  }, 0)
)

function hintOf(code: number): string {
  switch (code) {
    case 40300:
      return '需要店家（或管理员）账号才能查看战役历史'
    case 40411:
      return '战役不存在，或不是你的战役'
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

function fmtDate(v: string | null | undefined): string {
  return v ? String(v).slice(0, 10) : '—'
}

function dateRangeText(start: string | null | undefined, end: string | null | undefined): string {
  if (!start && !end) {
    return '—'
  }
  return `${fmtDate(start)} ~ ${fmtDate(end)}`
}

function statusTag(status: string): TagType {
  return status === 'CANCELLED' ? 'danger' : 'info'
}

/**
 * 回看一条已结束的战役。批次 49（契约 §54.10）：`/campaigns/{id}` 已是**战役桌面**，
 * 历史回看要看的是「成员 / 场次 / 出勤」这些**管理数据**，所以落到 `/{id}/manage?readonly=1`
 * （`readonly=1` 与「已完结 / 已取消」两重只读标记都还在，写操作照旧隐藏）。
 */
function openReadonly(row: CampaignHistoryView): void {
  void router.push(`/campaigns/${row.campaignId}/manage?readonly=1`)
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    rows.value = (await campaignApi.history()) ?? []
  } catch (e) {
    rows.value = []
    errorText.value = errText(e)
    ElMessage.error(errorText.value)
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  void dict.load()
  if (!isShop.value) {
    return
  }
  void load()
})
</script>

<template>
  <el-card>
    <template #header>
      <div class="card-header">
        <span>历史战役</span>
        <div class="actions">
          <el-button @click="router.push('/campaigns')">返回战役管理</el-button>
          <el-button :disabled="!isShop" :loading="loading" @click="load">刷新</el-button>
        </div>
      </div>
    </template>

    <el-empty
      v-if="!isShop"
      description="这是店家侧的战役管理页。玩家请在「历史对局」里查看自己参加过的战役。"
    />

    <template v-else>
      <el-alert
        type="info"
        :closable="false"
        title="这里是已完结 / 已取消的战役（只读回看）。出勤概况由后端按所有已结束场次统计，前端不自己拼装。"
        class="alert"
      />
      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

      <div class="stats">
        <el-statistic title="历史战役" :value="rows.length" />
        <el-statistic title="累计场次" :value="totalSessions" />
        <el-statistic title="累计出勤记录（人次）" :value="totalAttendance" />
      </div>

      <el-table v-loading="loading" :data="rows" border>
        <el-table-column label="战役名称" min-width="200">
          <template #default="{ row }">
            <el-link type="primary" @click="openReadonly(row)">{{ row.campaignName }}</el-link>
          </template>
        </el-table-column>
        <el-table-column label="所用剧本" min-width="170">
          <template #default="{ row }">{{ row.scenarioName ?? row.scenarioId }}</template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag :type="statusTag(row.status)">{{ dict.label('CAMPAIGN_STATUS', row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="场次数" width="90">
          <template #default="{ row }">{{ row.sessionCount ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="成员数" width="90">
          <template #default="{ row }">{{ row.memberCount ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="起止日期" width="210">
          <template #default="{ row }">{{ dateRangeText(row.startDate, row.endDate) }}</template>
        </el-table-column>
        <el-table-column label="出勤概况（人次）" min-width="290">
          <template #default="{ row }">
            <template v-if="row.attendanceSummary">
              <el-tag type="success" class="att-tag">到场 {{ row.attendanceSummary.present }}</el-tag>
              <el-tag type="warning" class="att-tag">迟到 {{ row.attendanceSummary.late }}</el-tag>
              <el-tag type="danger" class="att-tag">缺席 {{ row.attendanceSummary.absent }}</el-tag>
              <el-tag type="info" class="att-tag">请假 {{ row.attendanceSummary.leave }}</el-tag>
            </template>
            <el-text v-else size="small" type="info">无出勤记录</el-text>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="120" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openReadonly(row)">只读回看</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="还没有历史战役。战役「结束」或「取消」之后就会出现在这里。" />
        </template>
      </el-table>
    </template>
  </el-card>
</template>

<style scoped>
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
.stats {
  display: flex;
  gap: 48px;
  margin-bottom: 16px;
}
.att-tag {
  margin-right: 6px;
}
</style>
