<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ApiError } from '../../api/client'
import { shareApi } from '../../api/endpoints'
import type { SharedToMeView } from '../../api/types'
import { dict } from '../../stores/dict'

/**
 * 别人分享给我的剧本（`GET /api/shares/mine`）。
 *
 * 后端返回的**已经是「有效」分享**：状态为有效、且分享者仍是剧本的当前作者
 * （剧本转让给别人后，旧作者的分享自动失效——应用层校验第 4 条）。
 * 所以这一页是**只读**的：撤回授权是作者的事。
 */
const router = useRouter()

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

const rows = ref<SharedToMeView[]>([])
const loading = ref(false)
const errorText = ref('')

function hintOf(code: number): string {
  switch (code) {
    case 40300:
      return '需要店家（或管理员）账号才能接收分享并上架'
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

function statusTag(status: string): TagType {
  return status === 'ACTIVE' ? 'success' : 'info'
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    rows.value = (await shareApi.mine()) ?? []
  } catch (e) {
    errorText.value = errText(e)
    ElMessage.error(errorText.value)
  } finally {
    loading.value = false
  }
}

function openScenario(row: SharedToMeView): void {
  void router.push({ name: 'scenario-detail', params: { scenarioId: row.scenarioId } })
}

onMounted(() => {
  void dict.load()
  void load()
})
</script>

<template>
  <el-card>
    <template #header>
      <div class="card-header">
        <span>别人分享给我的剧本（{{ rows.length }}）</span>
        <el-button :loading="loading" @click="load">刷新</el-button>
      </div>
    </template>

    <el-alert
      type="info"
      :closable="false"
      title="这里只显示仍然「有效」的分享（分享者还是剧本作者）。拿到分享只是拿到了上架资格，剧本本身还必须是「已发布」——去「书架」页的书架详情里上架。"
      class="alert"
    />
    <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

    <el-table v-loading="loading" :data="rows" border>
      <el-table-column label="剧本名称" min-width="220">
        <template #default="{ row }">{{ row.scenarioName ?? '（读不到剧本名）' }}</template>
      </el-table-column>
      <el-table-column label="剧本ID" min-width="200" prop="scenarioId" />
      <el-table-column label="分享者用户ID" min-width="180" prop="fromUserId" />
      <el-table-column label="分享状态" width="110">
        <template #default="{ row }">
          <el-tag :type="statusTag(row.status)">{{ dict.label('SHARE_STATUS', row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="分享ID" min-width="200" prop="shareId" />
      <el-table-column label="操作" width="120" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openScenario(row)">查看剧本</el-button>
        </template>
      </el-table-column>
      <template #empty>
        <el-empty description="还没有人分享剧本给你。（作者在剧本详情页里把剧本分享给你的用户ID，就会出现在这里）" />
      </template>
    </el-table>
  </el-card>
</template>

<style scoped>
.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.alert {
  margin-bottom: 12px;
}
</style>
