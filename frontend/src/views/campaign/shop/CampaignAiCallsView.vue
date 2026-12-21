<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ApiError } from '../../../api/client'
import { aiApi, campaignApi } from '../../../api/endpoints'
import type { AiCallView, CampaignView } from '../../../api/types'
import { dict } from '../../../stores/dict'

/**
 * AI 调用记录（决策协议 v2.0；只读）。
 * 每次 HTTP 请求尝试一行：状态取字典 AI_ACTION_CALL_STATUS，失败原因来自调用留痕。
 */
const route = useRoute()
const router = useRouter()
const campaignId = computed(() => String(route.params.campaignId ?? ''))
const campaign = ref<CampaignView | null>(null)
const calls = ref<AiCallView[]>([])
const loading = ref(false)
const errorText = ref('')
let timer: ReturnType<typeof setInterval> | null = null

function errText(e: unknown): string {
  if (e instanceof ApiError) return `${e.message}（错误码 ${e.code}）`
  return e instanceof Error ? e.message : '操作失败，请稍后再试'
}

function fmt(v: string | null | undefined): string {
  return v ? new Date(v).toLocaleString() : '—'
}

function statusLabel(status: string | null | undefined): string {
  return status ? dict.label('AI_ACTION_CALL_STATUS', status) || status : '—'
}

function statusTag(status: string): 'success' | 'danger' | 'warning' | 'info' {
  switch (status) {
    case 'EXECUTED':
      return 'success'
    case 'FAILED':
    case 'REJECTED':
      return 'danger'
    case 'REQUESTING':
      return 'warning'
    default:
      return 'info'
  }
}

function toolLabel(toolName: string | null | undefined): string {
  if (!toolName) return '—'
  return ({
    move: '移动',
    attack: '攻击',
    use_item: '使用物品',
    use_skill: '使用技能',
    dialogue: '对话',
    explore: '探索',
    give_item: '赠予物品',
    end_turn: '结束回合'
  } as Record<string, string>)[toolName] ?? toolName
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    if (!campaign.value) campaign.value = await campaignApi.get(campaignId.value)
    calls.value = (await aiApi.calls(campaignId.value)) ?? []
  } catch (e) {
    errorText.value = errText(e)
    ElMessage.error(errorText.value)
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  void dict.load()
  void load()
  timer = setInterval(() => void load(), 2500)
})

onBeforeUnmount(() => {
  if (timer) clearInterval(timer)
})
</script>

<template>
  <div class="ai-calls-view" data-testid="campaign-ai-calls-page">
    <div class="page-head">
      <el-button data-testid="ai-calls-back" @click="router.push(`/campaigns/${campaignId}/manage`)">返回战役管理</el-button>
      <span class="title">AI 调用记录</span>
      <el-tag v-if="campaign" size="small" type="info">{{ campaign.campaignName }}</el-tag>
      <el-button type="primary" :loading="loading" data-testid="ai-calls-refresh" @click="load">刷新</el-button>
    </div>
    <el-alert
      type="info"
      :closable="false"
      title="只读留痕：每次 AI 决策请求尝试各占一行；旧审核队列已下线，动作由 PRD 实时校验并执行。"
      class="alert"
    />
    <el-alert v-if="errorText" type="error" :title="errorText" :closable="false" data-testid="ai-calls-error" class="alert" />
    <div class="table-wrap">
      <el-table v-loading="loading" :data="calls" row-key="callId" data-testid="ai-calls-table" empty-text="暂无 AI 调用记录">
        <el-table-column label="时间" width="170">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="回合 / 步 / 尝试" width="150">
          <template #default="{ row }">第 {{ row.roundNo ?? '—' }} 回合 · 第 {{ row.stepNo ?? '—' }} 步 · 第 {{ row.attemptNo ?? '—' }} 次</template>
        </el-table-column>
        <el-table-column label="角色" min-width="130">
          <template #default="{ row }">{{ row.campaignCharacterId }}</template>
        </el-table-column>
        <el-table-column label="工具" width="120">
          <template #default="{ row }">{{ toolLabel(row.toolName) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag :type="statusTag(row.status)" size="small" data-testid="ai-call-status">{{ statusLabel(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="结果 / 原因" min-width="280">
          <template #default="{ row }">
            <div v-if="row.rejectReason" class="reason">拒绝：{{ row.rejectReason }}</div>
            <div v-if="row.failureReason" class="reason fail">失败：{{ row.failureReason }}</div>
            <div v-if="row.actionId" class="reason">行动：{{ row.actionId }}</div>
            <span v-if="!row.rejectReason && !row.failureReason && !row.actionId">—</span>
          </template>
        </el-table-column>
        <el-table-column label="耗时" width="100">
          <template #default="{ row }">{{ row.durationMs == null ? '—' : `${row.durationMs} ms` }}</template>
        </el-table-column>
      </el-table>
    </div>
  </div>
</template>

<style scoped>
.ai-calls-view { padding: 16px; }
.page-head { display: flex; align-items: center; gap: 12px; margin-bottom: 12px; }
.title { font-size: 18px; font-weight: 700; }
.alert { margin-bottom: 12px; }
.table-wrap { background: #fff; border-radius: 8px; padding: 8px; }
.reason { word-break: break-all; line-height: 1.5; }
.reason.fail { color: #c45656; }
</style>
