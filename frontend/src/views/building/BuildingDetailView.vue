<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { buildingApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { auth } from '../../stores/auth'
import { dict } from '../../stores/dict'
import BuildingShapeEditor from '../../components/building/BuildingShapeEditor.vue'
import type { BuildingDetailView, BuildingShareView, CellSpec } from '../../api/types'

/**
 * 建筑详情（契约 §7）：形状**只读** + 改名/说明/可摧毁 + 启停 + 转让 + 授权某店家复制。
 *
 * 三条口径直接体现在交互里：
 * - **形状不可改**：`PUT /api/buildings/{id}` 的入参里根本没有 `cells`，所以形状只读展示 + 明确说明；
 * - **至少一个出入口**是创建时的约束，这里只把 `isEntrance` 显示出来；
 * - 写操作只有**所有者**能做（不是所有者 → 40302）；被授权者在这里只能看形状，
 *   要「用」就回列表页复制一份（复制须有有效授权，否则 40304）。
 *
 * 批次 4（§12.2）：建筑状态走**新字典 `BUILDING_STATUS`**（启用 / 停用 / 已删除）；
 * 被删除的建筑对所有人不可见，所以本页会拿到 `40408`——提示里点明「也可能已被删除」。
 * 建筑**格子**的 `status` 仍走 `ENABLE_STATUS`（后端 `BuildingStatuses`：两组字典别混用）。
 */
const props = defineProps<{ buildingId: string }>()

const router = useRouter()

const detail = ref<BuildingDetailView | null>(null)
const shares = ref<BuildingShareView[]>([])
const loading = ref(false)
const saving = ref(false)
const acting = ref(false)
const errorText = ref('')
const sharesErrorText = ref('')
const toUserId = ref('')

const form = reactive({ buildingName: '', buildingDesc: '', destructible: 1 })

const destructibleOptions = [
  { label: '可摧毁（1）', value: 1 },
  { label: '不可摧毁（0）', value: 0 }
]

/** 只是界面提示：真正的权限判定在后端（判法总纲：看得见但不许写 → 403）。 */
const isOwner = computed(() => detail.value !== null && detail.value.ownerId === auth.state.user?.userId)

/** 模板里避免对可空 ref 做窄化（插槽 / 事件处理器是回调作用域），所以派生成非空值再用。 */
const cells = computed(() => detail.value?.cells ?? [])
const isEnabled = computed(() => detail.value?.status === 'ENABLED')
const statusAction = computed<'enable' | 'disable'>(() => (isEnabled.value ? 'disable' : 'enable'))
const destructible = computed(() => detail.value?.destructible ?? 1)

const shapeSummary = computed(() => {
  const list = detail.value?.cells ?? []
  if (list.length === 0) {
    return '形状为空'
  }
  let maxRow = 0
  let maxCol = 0
  let entrances = 0
  for (const c of list) {
    maxRow = Math.max(maxRow, c.rowNo)
    maxCol = Math.max(maxCol, c.colNo)
    if (c.isEntrance === 1) {
      entrances += 1
    }
  }
  // 措辞刻意与只读网格里的「格子 N 个 / 出入口 N 个」区分开，避免同一页出现两段一模一样的文案
  return `包围盒 ${maxRow + 1} × ${maxCol + 1}；形状 ${list.length} 格；入口 ${entrances} 处`
})

/** 只读网格编辑器要的形状（CellSpec[]，与 BuildingCellView 同形；网格只读不改数据）。 */
const shapeSpecs = computed<CellSpec[]>(() =>
  cells.value.map((c) => ({
    rowNo: c.rowNo,
    colNo: c.colNo,
    cellType: c.cellType,
    passable: c.passable,
    moveCost: c.moveCost,
    effectDesc: c.effectDesc,
    isEntrance: c.isEntrance
  }))
)

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    const b = await buildingApi.get(props.buildingId)
    detail.value = b
    form.buildingName = b.buildingName
    form.buildingDesc = b.buildingDesc ?? ''
    form.destructible = b.destructible ?? 1
    if (b.ownerId === auth.state.user?.userId) {
      await loadShares()
    } else {
      shares.value = []
      sharesErrorText.value = '你不是这个建筑的所有者：授权列表只有所有者能看（后端 40302）'
    }
  } catch (e) {
    // 建筑不存在、已删除（§12.2：删了之后对所有人不可见）、或对调用方不可见 → 40408
    if (e instanceof ApiError && e.code === 40408) {
      errorText.value = `${e.message}（也可能是这栋建筑已被删除——「已删除」的建筑对所有人不可见）`
    } else {
      errorText.value = e instanceof ApiError ? e.message : '加载建筑失败，请稍后再试'
    }
  } finally {
    loading.value = false
  }
}

async function loadShares(): Promise<void> {
  sharesErrorText.value = ''
  try {
    shares.value = await buildingApi.shares(props.buildingId)
  } catch (e) {
    sharesErrorText.value = e instanceof ApiError ? e.message : '加载授权列表失败'
  }
}

async function save(): Promise<void> {
  const b = detail.value
  if (!b) {
    return
  }
  const name = form.buildingName.trim()
  if (!name) {
    ElMessage.warning('建筑名不能为空（后端口径：空名 = 不改名字）')
    return
  }
  const patch: { buildingName?: string; buildingDesc?: string; destructible?: number } = {}
  if (name !== b.buildingName) {
    patch.buildingName = name
  }
  const desc = form.buildingDesc.trim()
  if (desc !== (b.buildingDesc ?? '')) {
    patch.buildingDesc = desc
  }
  if (form.destructible !== (b.destructible ?? 1)) {
    patch.destructible = form.destructible
  }
  if (Object.keys(patch).length === 0) {
    ElMessage.info('没有需要保存的改动')
    return
  }

  saving.value = true
  try {
    await buildingApi.update(props.buildingId, patch)
    ElMessage.success('已保存（形状不在入参里，改不了）')
    await load()
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? e.message : '保存失败，请稍后再试')
  } finally {
    saving.value = false
  }
}

async function setStatus(next: 'enable' | 'disable'): Promise<void> {
  acting.value = true
  try {
    if (next === 'enable') {
      await buildingApi.enable(props.buildingId)
    } else {
      await buildingApi.disable(props.buildingId)
    }
    ElMessage.success(next === 'enable' ? '已启用' : '已停用')
    await load()
  } catch (e) {
    // 停用的建筑不能落位（后端 40902）
    ElMessage.error(e instanceof ApiError ? e.message : '操作失败，请稍后再试')
  } finally {
    acting.value = false
  }
}

async function transfer(): Promise<void> {
  const target = toUserId.value.trim()
  if (!target) {
    ElMessage.warning('请填写接收方用户ID')
    return
  }
  try {
    await ElMessageBox.confirm(
      `确认把「${detail.value?.buildingName ?? ''}」转让给用户 ${target}？` +
        '转让只换所有者，不影响已经物化出来的落位（落位一旦物化就与模板脱钩）；' +
        '原有的复制授权会一并作废。',
      '转让建筑',
      { type: 'warning' }
    )
  } catch {
    return
  }
  acting.value = true
  try {
    await buildingApi.transfer(props.buildingId, target)
    ElMessage.success('已转让，回列表页')
    await router.push('/buildings')
  } catch (e) {
    // 接收方不存在 → 40400；存在但不是店家 → 40000
    ElMessage.error(e instanceof ApiError ? e.message : '转让失败，请稍后再试')
  } finally {
    acting.value = false
  }
}

async function share(): Promise<void> {
  const target = toUserId.value.trim()
  if (!target) {
    ElMessage.warning('请填写要授权复制的店家用户ID')
    return
  }
  acting.value = true
  try {
    await buildingApi.share(props.buildingId, target)
    ElMessage.success('已授权（持久授权，对方可复制一份成他自己的建筑）')
    await loadShares()
  } catch (e) {
    // 授权给自己 → 40000；不是店家 → 40000；接收方不存在 → 40400
    ElMessage.error(e instanceof ApiError ? e.message : '授权失败，请稍后再试')
  } finally {
    acting.value = false
  }
}

async function revoke(item: BuildingShareView): Promise<void> {
  try {
    await ElMessageBox.confirm(`确认撤回对 ${item.toUserId} 的复制授权？`, '撤回授权', { type: 'warning' })
  } catch {
    return
  }
  acting.value = true
  try {
    await buildingApi.revoke(props.buildingId, item.shareId)
    ElMessage.success('已撤回')
    await loadShares()
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? e.message : '撤回失败，请稍后再试')
  } finally {
    acting.value = false
  }
}

function fmt(t: string | null): string {
  return t ? t.replace('T', ' ').slice(0, 19) : '—'
}

function dictTagStyle(dictType: string, code: string | null | undefined): Record<string, string> {
  const color = dict.color(dictType, code)
  return color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
}

onMounted(load)
</script>

<template>
  <div class="page">
    <el-card>
      <template #header>
        <div class="head">
          <span>
            建筑详情
            <el-text v-if="detail" size="small" type="info">{{ detail?.buildingId }}</el-text>
          </span>
          <div>
            <el-button @click="router.push('/buildings')">返回列表</el-button>
            <el-button :loading="loading" @click="load">刷新</el-button>
          </div>
        </div>
      </template>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />
      <el-empty v-else-if="!detail && !loading" description="没有读到建筑（不存在，或对我不可见 → 40408）" />

      <template v-else-if="detail">
        <el-alert
          v-if="!isOwner"
          type="warning"
          :closable="false"
          class="alert"
          title="我不是这个建筑的所有者：形状可以看（授权可见），但改名 / 启停 / 转让 / 授权都会被后端拒（40302）。要使用它，请回列表在「被授权给我复制的建筑」里复制一份。"
        />

        <el-descriptions :column="3" border class="meta">
          <el-descriptions-item label="所有者">{{ detail?.ownerId }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag size="small" :style="dictTagStyle('BUILDING_STATUS', detail?.status)">
              {{ dict.label('BUILDING_STATUS', detail?.status) }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="可摧毁">
            <el-tag size="small" :type="destructible === 0 ? 'danger' : 'success'">
              {{ destructible === 0 ? '不可摧毁（destroy 会返回 40906）' : '可摧毁' }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="创建时间">{{ fmt(detail?.createdAt ?? null) }}</el-descriptions-item>
          <el-descriptions-item label="更新时间">{{ fmt(detail?.updatedAt ?? null) }}</el-descriptions-item>
          <el-descriptions-item label="形状">{{ shapeSummary }}</el-descriptions-item>
        </el-descriptions>

        <el-form label-width="96px" class="form">
          <el-form-item label="建筑名" required>
            <el-input v-model="form.buildingName" maxlength="200" show-word-limit :disabled="!isOwner" class="w360" />
          </el-form-item>
          <el-form-item label="说明">
            <el-input v-model="form.buildingDesc" type="textarea" :rows="2" :disabled="!isOwner" class="w520" />
          </el-form-item>
          <el-form-item label="可摧毁">
            <el-select v-model="form.destructible" :disabled="!isOwner" class="w240">
              <el-option
                v-for="opt in destructibleOptions"
                :key="opt.value"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :disabled="!isOwner" :loading="saving" @click="save">
              保存属性（不含形状）
            </el-button>
            <el-button :disabled="!isOwner" :loading="acting" @click="setStatus(statusAction)">
              {{ isEnabled ? '停用' : '启用' }}
            </el-button>
          </el-form-item>
        </el-form>

        <el-divider />

        <div class="transfer">
          <el-input
            v-model="toUserId"
            :disabled="!isOwner"
            placeholder="对方 userId"
            class="w300"
          />
          <el-button type="warning" :disabled="!isOwner" :loading="acting" @click="transfer">
            转让给这个店家
          </el-button>
          <el-button type="primary" :disabled="!isOwner" :loading="acting" @click="share">
            授权这个店家复制
          </el-button>
          <el-text size="small" type="info">
            转让只换所有者，不影响已落位；授权是持久授权，对方须先「复制成自己的建筑」才能落位
          </el-text>
        </div>
      </template>
    </el-card>

    <el-card v-if="detail">
      <template #header>
        <div class="head">
          <span>形状（只读）<el-text size="small" type="info">{{ shapeSummary }}</el-text></span>
        </div>
      </template>

      <el-alert
        type="warning"
        :closable="false"
        class="alert"
        title="形状不可改：改形状会让已经物化过的落位与模板不一致，而「不一致怎么办」没有口径。要新形状就新建一个建筑。"
      />

      <el-text size="small" type="info" class="hint">
        只读网格：颜色取字典 MAP_CELL_TYPE（colorValue），<b>▲ = 出入口</b>；悬停任一格看坐标与属性。
      </el-text>

      <BuildingShapeEditor :model-value="shapeSpecs" readonly />

      <el-collapse class="detail-collapse">
        <el-collapse-item name="cells">
          <template #title>坐标明细（表格）</template>
          <el-table :data="cells" border>
        <el-table-column prop="rowNo" label="行" width="70" />
        <el-table-column prop="colNo" label="列" width="70" />
        <el-table-column label="格子类型" width="140">
          <template #default="{ row }">
            <el-tag size="small" :style="dictTagStyle('MAP_CELL_TYPE', row.cellType)">
              {{ dict.label('MAP_CELL_TYPE', row.cellType) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="可通行" width="100">
          <template #default="{ row }">{{ row.passable === 1 ? '可通行' : row.passable === 0 ? '不可通行' : '—' }}</template>
        </el-table-column>
        <el-table-column label="消耗" width="80">
          <template #default="{ row }">{{ row.moveCost ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="出入口" width="90">
          <template #default="{ row }">
            <el-tag v-if="row.isEntrance === 1" size="small" type="success">是</el-tag>
            <span v-else>否</span>
          </template>
        </el-table-column>
        <el-table-column label="格子说明" min-width="180">
          <template #default="{ row }">{{ row.effectDesc || '—' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag size="small" :style="dictTagStyle('ENABLE_STATUS', row.status)">
              {{ dict.label('ENABLE_STATUS', row.status) }}
            </el-tag>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty description="这个建筑没有形状格子（创建时就该有，且至少一个出入口）" />
        </template>
          </el-table>
        </el-collapse-item>
      </el-collapse>
    </el-card>

    <el-card v-if="detail && isOwner">
      <template #header>复制授权列表</template>

      <el-alert v-if="sharesErrorText" :title="sharesErrorText" type="error" :closable="false" class="alert" />

      <el-table :data="shares" border>
        <el-table-column prop="shareId" label="授权ID" min-width="200" />
        <el-table-column prop="toUserId" label="被授权店家" min-width="200" />
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag size="small" :style="dictTagStyle('SHARE_STATUS', row.status)">
              {{ dict.label('SHARE_STATUS', row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="授权时间" width="170">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="110" fixed="right">
          <template #default="{ row, $index }">
            <el-button
              link
              type="danger"
              :disabled="row.status !== 'ACTIVE'"
              :loading="acting"
              @click="revoke(shares[$index])"
            >
              撤回
            </el-button>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty description="还没有把复制权授给任何店家" />
        </template>
      </el-table>
    </el-card>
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
  gap: 12px;
  flex-wrap: wrap;
}
.alert {
  margin-bottom: 12px;
}
.hint {
  display: block;
  margin-bottom: 10px;
}
.detail-collapse {
  margin-top: 12px;
  border-top: none;
}
.meta {
  margin-bottom: 16px;
}
.form {
  max-width: 820px;
}
.transfer {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.w240 {
  width: 240px;
}
.w300 {
  width: 300px;
}
.w360 {
  width: 360px;
}
.w520 {
  width: 520px;
}
</style>
