<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ApiError } from '../../../api/client'
import { campaignApi, shelfApi } from '../../../api/endpoints'
import type { CampaignView } from '../../../api/types'
import { dict } from '../../../stores/dict'
import { auth } from '../../../stores/auth'

/**
 * 战役管理（店家侧，§14.3）。
 *
 * 两条口径在这一页上落地：
 * 1. **战役的剧本只能从本店家的书架上挑**（应用层校验第 2 条）——候选不是「我创作的剧本」，
 *    而是**我书架上 `SHELVED` 的剧本**；`shelvable()` 只保证"能上架"，不等价于"在书架上"。
 * 2. **拉人只能店家拉**（用户口径）：本页与详情页都**不提供任何玩家自助报名入口**，
 *    成员只能由店家在详情页加。
 *
 * 候选是用现成接口拼的（`shelfApi.listMine()` + `shelfApi.get(bookshelfId)`，按书架数 N+1 次），
 * 没有新增接口；将来若加 `GET /api/campaigns/shelf-scenarios`，改 `loadScenarioOptions` 一处即可。
 */
const router = useRouter()

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

/**
 * `GET /api/campaigns/mine` **只返回未结束的战役**（§14.6 裁定：筹备中 / 进行中）；
 * 已完结 / 已取消一律走 `/history`——所以这里的筛选项只有这两个，前端不再自己筛历史。
 */
const STATUS_CODES = ['PREPARING', 'ONGOING'] as const

interface ScenarioOption {
  scenarioId: string
  scenarioName: string
  bookshelfName: string
}

const isShop = computed(() => auth.isShop.value)

const rows = ref<CampaignView[]>([])
const loading = ref(false)
const acting = ref(false)
const errorText = ref('')
const statusFilter = ref('')

const scenarioOptions = ref<ScenarioOption[]>([])
const optionsLoading = ref(false)

const createVisible = ref(false)
const createForm = reactive<{
  campaignName: string
  scenarioId: string
  summary: string
  playerLimit?: number
  startDate: string
  endDate: string
}>({
  campaignName: '',
  scenarioId: '',
  summary: '',
  startDate: '',
  endDate: ''
})

const filteredRows = computed(() =>
  statusFilter.value ? rows.value.filter((r) => r.status === statusFilter.value) : rows.value
)

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '参数不合法（战役名 ≤ 200 字，简介 ≤ 1000 字）'
    case 40300:
      return '需要店家（或管理员）账号才能管理战役'
    case 40302:
      return '只能管理自己的战役'
    case 40401:
      return '所选剧本不存在'
    case 40411:
      return '战役不存在，或不是你的战役'
    case 40902:
      return '当前状态不允许这个操作（战役：筹备中 → 进行中 → 已完结 / 已取消）'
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

function fmtDate(v: string | null | undefined): string {
  return v ? String(v).slice(0, 10) : '—'
}

function fmtDateTime(v: string | null | undefined): string {
  return v ? new Date(v).toLocaleString() : '—'
}

function dateRangeText(start: string | null | undefined, end: string | null | undefined): string {
  if (!start && !end) {
    return '—'
  }
  return `${fmtDate(start)} ~ ${fmtDate(end)}`
}

function statusLabel(status: string | null | undefined): string {
  return dict.label('CAMPAIGN_STATUS', status)
}

function statusTag(status: string): TagType {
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

function scenarioOptionLabel(opt: ScenarioOption): string {
  return `${opt.scenarioName}（书架：${opt.bookshelfName}）`
}

function openDetail(row: CampaignView): void {
  void router.push(`/campaigns/${row.campaignId}`)
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    rows.value = (await campaignApi.listMine()) ?? []
  } catch (e) {
    rows.value = []
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

/**
 * 本店家书架上的剧本 = 各书架条目里「上架」的那些（按 scenarioId 去重）。
 * **不是** `shelvable()`：那个回答的是"我能不能上架"，包含"别人分享给我的、我还没上架的"。
 */
async function loadScenarioOptions(): Promise<void> {
  optionsLoading.value = true
  try {
    const shelves = (await shelfApi.listMine()) ?? []
    const details = await Promise.all(shelves.map((s) => shelfApi.get(s.bookshelfId)))
    const merged = new Map<string, ScenarioOption>()
    shelves.forEach((shelf, i) => {
      const detail = details[i]
      if (!detail) {
        return
      }
      for (const item of detail.items ?? []) {
        if (item.status !== 'SHELVED' || merged.has(item.scenarioId)) {
          continue
        }
        merged.set(item.scenarioId, {
          scenarioId: item.scenarioId,
          scenarioName: item.scenarioName ?? item.scenarioId,
          bookshelfName: shelf.bookshelfName
        })
      }
    })
    scenarioOptions.value = [...merged.values()]
  } catch (e) {
    scenarioOptions.value = []
    fail(e)
  } finally {
    optionsLoading.value = false
  }
}

function openCreate(): void {
  createForm.campaignName = ''
  createForm.scenarioId = scenarioOptions.value[0]?.scenarioId ?? ''
  createForm.summary = ''
  createForm.playerLimit = undefined
  createForm.startDate = ''
  createForm.endDate = ''
  createVisible.value = true
  void loadScenarioOptions()
}

async function doCreate(): Promise<void> {
  const name = createForm.campaignName.trim()
  if (!name) {
    ElMessage.warning('请填写战役名称')
    return
  }
  if (!createForm.scenarioId) {
    ElMessage.warning('请选择本店家书架上的剧本')
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    await campaignApi.create({
      campaignName: name,
      scenarioId: createForm.scenarioId,
      summary: createForm.summary.trim() || undefined,
      playerLimit: createForm.playerLimit ?? undefined,
      startDate: createForm.startDate || undefined,
      endDate: createForm.endDate || undefined
    })
    ElMessage.success('战役已创建（初始为「筹备中」）')
    createVisible.value = false
    await load()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

onMounted(() => {
  void dict.load()
  if (!isShop.value) {
    return
  }
  void load()
  void loadScenarioOptions()
})
</script>

<template>
  <el-card>
    <template #header>
      <div class="card-header">
        <span>战役管理</span>
        <div class="actions">
          <el-button @click="router.push('/campaigns/history')">历史战役</el-button>
          <el-button type="primary" :disabled="!isShop" @click="openCreate">新建战役</el-button>
        </div>
      </div>
    </template>

    <!-- 非店家（守卫没挡住时）也不发请求，只说明一句 -->
    <el-empty
      v-if="!isShop"
      description="这是店家侧的战役管理页。玩家请在「我的战役」里查看自己参加的战役。"
    />

    <template v-else>
      <el-alert
        type="info"
        :closable="false"
        title="本页只列未结束的战役（筹备中 / 进行中），已完结与已取消在「历史战役」里。战役要用的剧本只能从本店家的书架里挑（已上架的剧本）。拉人由店家在战役详情页操作，玩家没有自助报名入口。"
        class="alert"
      />
      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

      <div class="filter-row">
        <el-text size="small" type="info">按状态筛选</el-text>
        <el-select v-model="statusFilter" placeholder="全部" class="filter" clearable>
          <el-option label="全部" value="" />
          <el-option
            v-for="code in STATUS_CODES"
            :key="code"
            :label="dict.label('CAMPAIGN_STATUS', code)"
            :value="code"
          />
        </el-select>
        <el-button :loading="loading" @click="load">刷新</el-button>
      </div>

      <el-table v-loading="loading" :data="filteredRows" border>
        <el-table-column label="战役名称" min-width="200">
          <template #default="{ row }">
            <el-link type="primary" @click="openDetail(row)">{{ row.campaignName }}</el-link>
          </template>
        </el-table-column>
        <el-table-column label="所用剧本" min-width="180">
          <template #default="{ row }">{{ row.scenarioName ?? row.scenarioId }}</template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag :type="statusTag(row.status)">{{ statusLabel(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="成员数" width="90">
          <template #default="{ row }">{{ row.memberCount ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="场次数" width="90">
          <template #default="{ row }">{{ row.sessionCount ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="起止日期" width="210">
          <template #default="{ row }">{{ dateRangeText(row.startDate, row.endDate) }}</template>
        </el-table-column>
        <el-table-column label="下一场" width="180">
          <template #default="{ row }">{{ fmtDateTime(row.nextSessionAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="100" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row)">详情</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="还没有战役。点右上角「新建战役」开始（剧本要先在书架里上架）。" />
        </template>
      </el-table>
    </template>

    <!-- 新建战役 -->
    <el-dialog v-model="createVisible" title="新建战役" width="640px">
      <el-alert
        type="info"
        :closable="false"
        title="剧本只能从本店家书架里挑；书架上的剧本本身已是「已发布」。"
        class="alert"
      />
      <el-form label-width="100px">
        <el-form-item label="战役名称">
          <el-input v-model="createForm.campaignName" placeholder="必填，≤ 200 字" />
        </el-form-item>
        <el-form-item label="所用剧本">
          <el-select
            v-model="createForm.scenarioId"
            :loading="optionsLoading"
            placeholder="选择本店家书架上的剧本"
            class="grow"
          >
            <el-option
              v-for="opt in scenarioOptions"
              :key="opt.scenarioId"
              :label="scenarioOptionLabel(opt)"
              :value="opt.scenarioId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="计划人数">
          <el-input-number v-model="createForm.playerLimit" :min="1" :max="999" />
          <el-text size="small" type="info" class="inline-hint">可留空</el-text>
        </el-form-item>
        <el-form-item label="开团日期">
          <el-date-picker
            v-model="createForm.startDate"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="可选"
          />
        </el-form-item>
        <el-form-item label="结团日期">
          <el-date-picker
            v-model="createForm.endDate"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="可选（结束战役时后端也会写）"
          />
        </el-form-item>
        <el-form-item label="战役简介">
          <el-input
            v-model="createForm.summary"
            type="textarea"
            :rows="3"
            placeholder="可选，≤ 1000 字"
          />
        </el-form-item>
      </el-form>

      <el-empty
        v-if="!optionsLoading && scenarioOptions.length === 0"
        description="你的书架上还没有「已上架」的剧本：先去书架把剧本上架，再回来建战役。"
      >
        <el-button type="primary" @click="router.push('/bookshelves')">去书架</el-button>
      </el-empty>

      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="acting"
          :disabled="scenarioOptions.length === 0"
          @click="doCreate"
        >
          创建
        </el-button>
      </template>
    </el-dialog>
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
.filter-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}
.filter {
  width: 180px;
}
.grow {
  flex: 1;
}
.inline-hint {
  margin-left: 12px;
}
</style>
