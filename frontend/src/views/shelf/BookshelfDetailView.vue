<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ApiError } from '../../api/client'
import { shelfApi } from '../../api/endpoints'
import type { BookshelfView, ShelfItemView, ShelvableScenarioView } from '../../api/types'
import { dict } from '../../stores/dict'

/**
 * 书架详情：条目（上架 / 下架）+ 上架候选。
 *
 * **上架的两道闸**（后端 `BookshelfService.shelve`，前端只做提示、不替后端判定）：
 * - 应用层校验第 15 条：剧本必须**已发布** → 否则 `40903`；
 * - 应用层校验第 3 条：必须是**自己创作的 ∪ 别人分享给我的** → 否则 `40303`。
 *
 * 候选列表来自 `GET /api/shelvable-scenarios`，它**只含已发布的**剧本，
 * 所以「未发布被拒」这件事通常要靠下面两个入口验证：
 * 1. 候选列表是**快照**——列表加载后剧本被撤回，再点「上架」就会被 40903 拒；
 * 2. 条目区对已下架的条目「重新上架」，若剧本在这期间被撤回了，同样被 40903 拒；
 * 3. 想直接指定剧本时用「按剧本 ID 上架」入口。
 *
 * 批次 27（契约 §34.2 / D43-③）：**停用书架不能开新团**（进行中战役不受影响，上架关系不变）。
 * 本页在停用状态给一条横幅，并在「停用 / 启用」按钮旁标一句；本体行为仍只改书架状态、不动条目。
 */
const props = defineProps<{ bookshelfId: string }>()
const router = useRouter()

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

const shelf = ref<BookshelfView | null>(null)
const items = ref<ShelfItemView[]>([])
const candidates = ref<ShelvableScenarioView[]>([])
const loading = ref(false)
const candidateLoading = ref(false)
const acting = ref(false)
const errorText = ref('')

const renameVisible = ref(false)
const renameName = ref('')

const manualScenarioId = ref('')

const shelvedIds = computed(
  () => new Set(items.value.filter((i) => i.status === 'SHELVED').map((i) => i.scenarioId))
)

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '参数不合法（书架名称 ≤ 200 字，剧本ID 不能为空）'
    case 40300:
      return '需要店家（或管理员）账号才能管理书架'
    case 40302:
      return '只能操作自己的书架'
    case 40303:
      return '这个剧本不是你创作的、也没人分享给你，不能上架（能上架的 = 自己创作的 ∪ 别人分享给你的）'
    case 40401:
      return '剧本不存在'
    case 40403:
      return '书架不存在'
    case 40405:
      return '这个剧本不在该书架上（可能已被下架）'
    case 40903:
      return '只有「已发布」的剧本能上架——请先到剧本详情点「发布」，再回来上架'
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

function shelfStatusTag(status: string): TagType {
  return status === 'ENABLED' ? 'success' : 'info'
}

function itemStatusTag(status: string): TagType {
  return status === 'SHELVED' ? 'success' : 'info'
}

/** `source` 不是字典码值，是后端 `ShelvableScenarioView` 里的字面量：OWN / SHARED。 */
function sourceLabel(source: ShelvableScenarioView['source']): string {
  return source === 'SHARED' ? '别人分享给我的' : '我创作的'
}

function sourceTag(source: ShelvableScenarioView['source']): TagType {
  return source === 'SHARED' ? 'warning' : 'success'
}

async function loadCandidates(): Promise<void> {
  candidateLoading.value = true
  try {
    candidates.value = (await shelfApi.shelvable()) ?? []
  } catch (e) {
    candidates.value = []
    fail(e)
  } finally {
    candidateLoading.value = false
  }
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    const detail = await shelfApi.get(props.bookshelfId)
    shelf.value = detail.bookshelf
    items.value = detail.items ?? []
    renameName.value = detail.bookshelf.bookshelfName
  } catch (e) {
    shelf.value = null
    items.value = []
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
  await loadCandidates()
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

/**
 * 上架：**不加确认框**（下架即可撤销），失败时直接把后端的话显示出来——
 * 尤其 `40903`（剧本没发布）要一眼能看懂。幂等（后端是 upsert）。
 */
function shelve(scenarioId: string, scenarioName: string): void {
  void run(async () => {
    await shelfApi.shelve(props.bookshelfId, scenarioId)
    ElMessage.success(`已上架「${scenarioName}」`)
    await load()
  })
}

function delist(item: ShelfItemView): void {
  const name = item.scenarioName ?? item.scenarioId
  void confirmThen(`确定把「${name}」从本书架下架吗？下架后条目还在（状态变「下架」），可以再上架。`, async () => {
    await shelfApi.delist(props.bookshelfId, item.scenarioId)
    ElMessage.success(`已下架「${name}」`)
    await load()
  })
}

function doManualShelve(): void {
  const scenarioId = manualScenarioId.value.trim()
  if (!scenarioId) {
    ElMessage.warning('请填写要上架的剧本ID')
    return
  }
  shelve(scenarioId, scenarioId)
}

async function doRename(): Promise<void> {
  const name = renameName.value.trim()
  if (!name) {
    ElMessage.warning('请填写书架名称')
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    shelf.value = await shelfApi.update(props.bookshelfId, name)
    ElMessage.success('已保存')
    renameVisible.value = false
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

async function doToggle(): Promise<void> {
  const current = shelf.value
  if (!current) {
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    shelf.value =
      current.status === 'ENABLED'
        ? await shelfApi.disable(props.bookshelfId)
        : await shelfApi.enable(props.bookshelfId)
    ElMessage.success(
      current.status === 'ENABLED'
        ? '已停用：停用后不能开新团（进行中战役不受影响）'
        : '已启用：可以再开新团了'
    )
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

// watch 而不是 onMounted：书架详情之间跳转时组件会复用，只有路由参数会变
watch(
  () => props.bookshelfId,
  () => {
    void dict.load()
    void load()
  },
  { immediate: true }
)

/** 仅用于在模板里消除可选链的重复书写。 */
const shelfName = computed(() => shelf.value?.bookshelfName ?? '书架详情')
</script>

<template>
  <div class="page">
    <el-card>
      <template #header>
        <div class="card-header">
          <span>{{ shelfName }}</span>
          <div class="actions">
            <el-button @click="router.push('/bookshelves')">返回书架列表</el-button>
            <el-button :loading="loading" @click="load">刷新</el-button>
            <el-button @click="renameVisible = true">改名</el-button>
            <el-button
              v-if="shelf?.status === 'ENABLED'"
              type="warning"
              :loading="acting"
              @click="doToggle"
            >
              停用
            </el-button>
            <el-button v-else-if="shelf" type="success" :loading="acting" @click="doToggle">启用</el-button>
            <!-- 批次 27（§34.2 / D43-③）：按钮旁说明「停用挡住什么」。 -->
            <el-text v-if="shelf" size="small" type="info" class="toggle-hint">
              {{ shelf.status === 'ENABLED' ? '停用后不能开新团（进行中战役不受影响）' : '启用后才能再开新团' }}
            </el-text>
          </div>
        </div>
      </template>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

      <el-alert
        v-if="shelf?.status === 'DISABLED'"
        data-testid="shelf-disabled-alert"
        type="warning"
        :closable="false"
        title="本书架已停用：停用后不能开新团（进行中战役不受影响）；上架关系不变，重新启用即可再开新团。"
        class="alert"
      />

      <el-descriptions v-if="shelf" v-loading="loading" :column="2" border>
        <el-descriptions-item label="书架名称">{{ shelf?.bookshelfName }}</el-descriptions-item>
        <el-descriptions-item label="状态">
          <el-tag :type="shelfStatusTag(shelf?.status ?? '')">{{ dict.label('BOOKSHELF_STATUS', shelf?.status) }}</el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="创建时间">{{ fmt(shelf?.createdAt) }}</el-descriptions-item>
        <el-descriptions-item label="更新时间">{{ fmt(shelf?.updatedAt) }}</el-descriptions-item>
      </el-descriptions>
      <el-empty v-else-if="!loading" description="书架不存在，或者它不是你的书架（40302）。" />
    </el-card>

    <el-card v-if="shelf">
      <template #header>
        <div class="card-header">
          <span>书架上的剧本（{{ items.length }}）</span>
          <el-button :loading="candidateLoading" @click="loadCandidates">刷新可上架候选</el-button>
        </div>
      </template>

      <el-table v-loading="loading" :data="items" border data-testid="shelf-items-table">
        <el-table-column label="剧本名称" min-width="200">
          <template #default="{ row }">{{ row.scenarioName ?? '（读不到剧本名）' }}</template>
        </el-table-column>
        <el-table-column label="剧本ID" min-width="200" prop="scenarioId" />
        <el-table-column label="上架状态" width="110">
          <template #default="{ row }">
            <el-tag :type="itemStatusTag(row.status)" data-testid="shelf-item-status">
              {{ dict.label('SHELF_SCENARIO_STATUS', row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="首次上架时间" width="180">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="更新时间" width="180">
          <template #default="{ row }">{{ fmt(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="130" fixed="right">
          <template #default="{ row }">
            <el-button v-if="row.status === 'SHELVED'" link type="warning" @click="delist(row)">下架</el-button>
            <el-button v-else link type="success" @click="shelve(row.scenarioId, row.scenarioName ?? row.scenarioId)">
              重新上架
            </el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="这个书架上还没有剧本。从下面的「可上架剧本」里选一个上架。" />
        </template>
      </el-table>
    </el-card>

    <el-card v-if="shelf">
      <template #header>
        <div class="card-header">
          <span>可上架剧本（{{ candidates.length }}）</span>
          <el-button :loading="candidateLoading" @click="loadCandidates">刷新</el-button>
        </div>
      </template>

      <el-alert
        type="info"
        :closable="false"
        title="能上架的 = 自己创作的 ∪ 别人分享给我的；并且剧本必须是「已发布」——草稿或已归档会被后端拒绝（40903）。"
        class="alert"
      />

      <el-table v-loading="candidateLoading" :data="candidates" border>
        <el-table-column label="剧本名称" min-width="220" prop="scenarioName" />
        <el-table-column label="来源" width="170">
          <template #default="{ row }">
            <el-tag :type="sourceTag(row.source)">{{ sourceLabel(row.source) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="作者ID" min-width="200" prop="creatorId" />
        <el-table-column label="操作" width="140" fixed="right">
          <template #default="{ row }">
            <el-tag v-if="shelvedIds.has(row.scenarioId)" type="success">已在本书架</el-tag>
            <el-button v-else link type="primary" @click="shelve(row.scenarioId, row.scenarioName)">上架</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty
            description="没有可上架的剧本：要么你还没有「已发布」的剧本，要么没人分享给你。（分享给自己的剧本会出现在这里）"
          />
        </template>
      </el-table>

      <div class="manual-row">
        <el-text size="small" type="info" class="manual-hint">
          按剧本 ID 上架（候选列表只含「已发布」的剧本、且是加载时的快照；这里可直接指定）：
        </el-text>
        <el-input v-model="manualScenarioId" placeholder="剧本ID" class="grow" />
        <el-button type="primary" :loading="acting" @click="doManualShelve">上架</el-button>
      </div>
    </el-card>

    <el-dialog v-model="renameVisible" title="书架改名" width="480px">
      <el-form label-width="90px">
        <el-form-item label="书架名称">
          <el-input v-model="renameName" placeholder="必填，≤ 200 字" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="renameVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" @click="doRename">保存</el-button>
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
.toggle-hint {
  align-self: center;
  white-space: nowrap;
}
.manual-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 12px;
}
.manual-hint {
  white-space: nowrap;
}
.grow {
  flex: 1;
}
</style>
