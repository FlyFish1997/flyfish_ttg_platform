<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { campaignApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import type { JoinedCampaignView } from '../../api/types'
import MyCampaignDetailDrawer from './MyCampaignDetailDrawer.vue'

/**
 * 我的战役（`docs/接口契约.md` §14.3 玩家侧，`GET /api/campaigns/joined`）。
 *
 * 口径：
 * - 只返回**我参加的**战役（进行中 / 筹备中）；已经完结或取消的走「历史对局」页；
 * - **玩家不能拉人、也不能自助报名**（用户明确：拉人只能店家拉）——所以本页**没有任何"加成员 / 拉人"入口**，
 *   也没请求过成员写接口，页面底部把那句话写给你看，免得以为功能漏了；
 * - 剧本**只有名字可见**（`scenarioName` 由战役 DTO 带出）、**内容不可见**（§14.1 澄清）——
 *   本页不调任何 `/api/scenarios/**` 接口。
 *
 * ⚠️ 交接点：`campaignApi` / `JoinedCampaignView` 由 Lead 串行加进 `src/api/**`（冻结契约，我不动）。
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

/** 展示字段在脚本里算好：模板里不必层层判空，也不硬编码中文。 */
const rowViews = computed(() =>
  rows.value.map((c) => ({
    ...c,
    statusLabel: dict.label('CAMPAIGN_STATUS', c.status),
    statusStyle: statusStyle(c.status),
    nextSessionText: fmt(c.nextSessionAt),
    dateText: `${c.startDate ?? '—'} ~ ${c.endDate ?? '—'}`
  }))
)

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    rows.value = (await campaignApi.joinedMine()) ?? []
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
          <span>我的战役</span>
          <el-button :loading="loading" @click="load">刷新</el-button>
        </div>
      </template>

      <el-text size="small" type="info" class="hint">
        只显示「我参加的」战役。拉人 / 加成员只能由店家操作——玩家侧没有报名与拉人入口（契约 §14.1）。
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
        <el-table-column label="成员数" width="90">
          <template #default="{ row }">{{ row.memberCount }}</template>
        </el-table-column>
        <el-table-column label="下一场" width="180">
          <template #default="{ row }">{{ row.nextSessionText }}</template>
        </el-table-column>
        <el-table-column label="起止日期" min-width="200">
          <template #default="{ row }">{{ row.dateText }}</template>
        </el-table-column>
        <el-table-column label="操作" width="90" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row)">详情</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="还没有参加任何战役。战役由店家拉人组成，玩家不能自助报名。" />
        </template>
      </el-table>

      <el-text size="small" type="info" class="note">
        剧本只显示名字：玩家看不到剧本内容（契约 §14.1 澄清）。已经完结或取消的战役在「历史对局」里回看。点行可看战役详情与场次。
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
