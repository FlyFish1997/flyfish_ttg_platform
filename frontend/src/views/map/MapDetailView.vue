<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { buildingApi, chapterApi, mapApi, placementApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import type { BuildingView, CellUpsert, MapBuildingDetailView, MapCellView, MapView } from '../../api/types'

/**
 * 地图详情（契约 §6 / §7）：地图属性 + 格子批量编辑 + 建筑落位（落位 / 摧毁 / 撤下）。
 *
 * 这一页把几条冻结口径直接做进交互里：
 * - **尺寸不可改**：只读展示（后端 `PUT /api/maps/{id}` 的入参里根本没有尺寸字段）；
 * - **格子表必须分页**：上限 200×200 = 40000 行，一次渲染会卡死，所以用 `el-pagination` 切片；
 * - **只提交改动过的格子**：`PUT /cells` 的语义是 `null`/不传 = 不改，所以这里按格 diff，
 *   连"改成原值又改回来"都不会提交；
 * - **落位只传建筑 + 左上角坐标**，格子由服务端物化；落位列表每项自带 `cells`；
 * - **摧毁**：`destructible=0` 的建筑按钮直接禁用并说明原因（后端会给 40906）；
 *   摧毁后格子的 `cellType` 变 `RUINS`（字典 MAP_CELL_TYPE → 「废墟」）；
 * - **撤下**：状态变 `REMOVED`，格子数据仍在。
 *
 * 本批是**表单式**：图形化网格编辑器属批次 3，不在这里做。
 */
const props = defineProps<{ mapId: string }>()

const router = useRouter()

const map = ref<MapView | null>(null)
const chapterLabel = ref('')
const placements = ref<MapBuildingDetailView[]>([])
const myBuildings = ref<BuildingView[]>([])

const loading = ref(false)
const errorText = ref('')
const savingMeta = ref(false)
const savingCells = ref(false)
const acting = ref(false)
const placing = ref(false)

const meta = reactive({ mapName: '', mapType: '', effectDesc: '' })

const mapTypeItems = computed(() => dict.items('MAP_TYPE'))
const cellTypeItems = computed(() => dict.items('MAP_CELL_TYPE'))

/** `passable` / `isEntrance` 是 0/1 开关列，**不是字典枚举**（schema 里没有对应 dict_type），
 *  所以这里的两个中文选项是标签而不是码值映射。 */
const passableOptions = [
  { label: '可通行', value: 1 },
  { label: '不可通行', value: 0 }
]

// ---------- 格子：分页 + 逐格 diff ----------

interface CellRow {
  rowNo: number
  colNo: number
  cellType: string
  passable: number | undefined
  moveCost: number | undefined
  effectDesc: string
}

const rows = ref<CellRow[]>([])
/** 服务端原值，用来判"这一格改过没有"。 */
const originByKey = new Map<string, MapCellView>()
const edits = ref<Map<string, CellUpsert>>(new Map())

const page = ref(1)
const pageSize = ref(50)
const pagedRows = computed(() => rows.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value))
const editCount = computed(() => edits.value.size)

function keyOf(rowNo: number, colNo: number): string {
  return `${rowNo}:${colNo}`
}

function setRows(list: MapCellView[]): void {
  originByKey.clear()
  const next: CellRow[] = []
  for (const c of list) {
    originByKey.set(keyOf(c.rowNo, c.colNo), c)
    next.push({
      rowNo: c.rowNo,
      colNo: c.colNo,
      cellType: c.cellType ?? '',
      passable: c.passable ?? undefined,
      moveCost: c.moveCost ?? undefined,
      effectDesc: c.effectDesc ?? ''
    })
  }
  rows.value = next
  edits.value = new Map()
  page.value = 1
}

/** 单格改动 → 与它的服务端原值比较，只把**真正变化的字段**放进提交集合。 */
function onCellChange(row: CellRow): void {
  const origin = originByKey.get(keyOf(row.rowNo, row.colNo))
  if (!origin) {
    return
  }
  // 后端：显式空串 cellType → 40000（"清空类型"本期没有口径）→ 还原成原值
  if (row.cellType === '') {
    row.cellType = origin.cellType ?? ''
  }
  // el-input-number 被清空时给的是 null（`valueOnClear` 缺省），而"不传 = 不改"，
  // 所以这里把它归回原值，避免出现"界面空了但服务端没变"的错觉
  if (row.moveCost == null) {
    row.moveCost = origin.moveCost ?? undefined
  }

  const patch: CellUpsert = { rowNo: row.rowNo, colNo: row.colNo }
  let dirty = false
  if (row.cellType !== (origin.cellType ?? '')) {
    patch.cellType = row.cellType
    dirty = true
  }
  if (row.passable !== (origin.passable ?? undefined)) {
    patch.passable = row.passable
    dirty = true
  }
  if (row.moveCost !== (origin.moveCost ?? undefined)) {
    patch.moveCost = row.moveCost
    dirty = true
  }
  if (row.effectDesc !== (origin.effectDesc ?? '')) {
    patch.effectDesc = row.effectDesc
    dirty = true
  }

  const next = new Map(edits.value)
  if (dirty) {
    next.set(keyOf(row.rowNo, row.colNo), patch)
  } else {
    next.delete(keyOf(row.rowNo, row.colNo))
  }
  edits.value = next
}

function onSizeChange(): void {
  page.value = 1
}

// ---------- 加载 ----------

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    const [m, cellList, ps, bs] = await Promise.all([
      mapApi.get(props.mapId),
      mapApi.cells(props.mapId),
      placementApi.list(props.mapId),
      buildingApi.listMine()
    ])
    map.value = m
    meta.mapName = m.mapName
    meta.mapType = m.mapType
    meta.effectDesc = m.effectDesc ?? ''
    setRows(cellList)
    placements.value = ps
    myBuildings.value = bs
    void loadChapterLabel(m.chapterId)
  } catch (e) {
    // 地图不存在或不是我的 → 40407（契约 §6：地图本期只对归属方可见）
    errorText.value = e instanceof ApiError ? e.message : '加载地图失败，请稍后再试'
  } finally {
    loading.value = false
  }
}

async function loadChapterLabel(chapterId: string): Promise<void> {
  try {
    const ch = await chapterApi.get(chapterId)
    chapterLabel.value = ch.chapterNo === null ? ch.chapterName : `第 ${ch.chapterNo} 章 ${ch.chapterName}`
  } catch {
    chapterLabel.value = chapterId
  }
}

async function loadCells(): Promise<void> {
  try {
    setRows(await mapApi.cells(props.mapId))
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? e.message : '重新加载格子失败')
  }
}

async function loadPlacements(): Promise<void> {
  try {
    // 摧毁 / 撤下之后必须重新拉列表：destroy/remove 的出参是落位行本身（没有 cells），
    // 而格子变成 RUINS 之后要**从落位列表的 cells 里看到**（契约 §7.1）
    placements.value = await placementApi.list(props.mapId)
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? e.message : '重新加载落位失败')
  }
}

// ---------- 地图属性 ----------

async function saveMeta(): Promise<void> {
  const m = map.value
  if (!m) {
    return
  }
  const name = meta.mapName.trim()
  if (!name) {
    ElMessage.warning('地图名不能为空')
    return
  }
  const patch: { mapName?: string; mapType?: string; effectDesc?: string } = {}
  if (name !== m.mapName) {
    patch.mapName = name
  }
  if (meta.mapType !== m.mapType) {
    patch.mapType = meta.mapType
  }
  const effect = meta.effectDesc.trim()
  if (effect !== (m.effectDesc ?? '')) {
    patch.effectDesc = effect
  }
  if (Object.keys(patch).length === 0) {
    ElMessage.info('没有需要保存的改动')
    return
  }

  savingMeta.value = true
  try {
    map.value = await mapApi.update(props.mapId, patch)
    ElMessage.success('地图属性已保存（尺寸不在入参里，改不了）')
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? e.message : '保存失败，请稍后再试')
  } finally {
    savingMeta.value = false
  }
}

// ---------- 格子批量保存 ----------

async function saveCells(): Promise<void> {
  const payload = Array.from(edits.value.values())
  if (payload.length === 0) {
    ElMessage.info('没有改动过的格子')
    return
  }
  savingCells.value = true
  try {
    const res = await mapApi.upsertCells(props.mapId, payload)
    ElMessage.success(`已提交 ${payload.length} 个改动过的格子（服务端处理 ${res.updated} 格）`)
    await loadCells()
  } catch (e) {
    // 坐标越界 → 40003；passable 非 0/1 或 moveCost 为负 → 40000
    ElMessage.error(e instanceof ApiError ? e.message : '保存格子失败，请稍后再试')
  } finally {
    savingCells.value = false
  }
}

// ---------- 落位 ----------

const placeForm = reactive<{ buildingId: string; originRow: number | undefined; originCol: number | undefined }>({
  buildingId: '',
  originRow: 0,
  originCol: 0
})
const placeDialogVisible = ref(false)

const buildingById = computed(() => {
  const m = new Map<string, BuildingView>()
  for (const b of myBuildings.value) {
    m.set(b.buildingId, b)
  }
  return m
})

function buildingLabel(buildingId: string): string {
  const b = buildingById.value.get(buildingId)
  if (!b) {
    // 建筑可能已被转让给别人（转让不影响已落位，Q-65），那时我看不到它的元信息 → 显示ID而不是编个名字
    return `${buildingId}（已不在我名下，看不到名称）`
  }
  return b.buildingName
}

function openPlace(): void {
  placeForm.buildingId = ''
  placeForm.originRow = 0
  placeForm.originCol = 0
  placeDialogVisible.value = true
}

async function submitPlace(): Promise<void> {
  if (!placeForm.buildingId) {
    ElMessage.warning('请选择要落位的建筑')
    return
  }
  const originRow = placeForm.originRow
  const originCol = placeForm.originCol
  if (originRow === undefined || originCol === undefined) {
    ElMessage.warning('请填写左上角坐标')
    return
  }
  placing.value = true
  try {
    const created = await placementApi.place(props.mapId, {
      buildingId: placeForm.buildingId,
      originRow,
      originCol
    })
    ElMessage.success(`落位成功，服务端已物化 ${created.cells.length} 个格子`)
    placeDialogVisible.value = false
    await loadPlacements()
  } catch (e) {
    // 越界 → 40004；与完好落位重叠 → 40905；建筑不是我的 → 40302；建筑已停用 → 40902
    ElMessage.error(e instanceof ApiError ? e.message : '落位失败，请稍后再试')
  } finally {
    placing.value = false
  }
}

/** 摧毁被挡住的原因；空串 = 可以摧毁。`destructible=0` 是契约 §7.2 的 40906。 */
function destroyBlockedReason(p: MapBuildingDetailView): string {
  if (p.status !== 'INTACT') {
    return '落位当前不是「完好」，已摧毁 / 已撤下的不能再操作（后端 40902）'
  }
  const b = buildingById.value.get(p.buildingId)
  if (b && b.destructible === 0) {
    return '这个建筑不可摧毁（destructible=0），后端会返回 40906'
  }
  return ''
}

function removeBlockedReason(p: MapBuildingDetailView): string {
  if (p.status !== 'INTACT') {
    return '落位当前不是「完好」，已摧毁 / 已撤下的不能再操作（后端 40902）'
  }
  return ''
}

async function destroyPlacement(p: MapBuildingDetailView): Promise<void> {
  try {
    await ElMessageBox.confirm(
      `确认摧毁落位 ${p.mapBuildingId}？整栋会变成「已摧毁」，它物化出来的格子 cellType 全部改写为「废墟」，` +
        '通行性 / 消耗 / 说明三列不动。',
      '摧毁建筑',
      { type: 'warning' }
    )
  } catch {
    return
  }
  acting.value = true
  try {
    await placementApi.destroy(props.mapId, p.mapBuildingId)
    ElMessage.success('已摧毁，格子已降级为「废墟」（RUINS）')
    await loadPlacements()
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? e.message : '摧毁失败，请稍后再试')
  } finally {
    acting.value = false
  }
}

async function removePlacement(p: MapBuildingDetailView): Promise<void> {
  try {
    await ElMessageBox.confirm(
      `确认撤下落位 ${p.mapBuildingId}？状态会变成「已撤下」——让位给地图底色，` +
        '但物化出来的格子数据仍然保留（列表里还能看到）。',
      '撤下建筑',
      { type: 'warning' }
    )
  } catch {
    return
  }
  acting.value = true
  try {
    await placementApi.remove(props.mapId, p.mapBuildingId)
    ElMessage.success('已撤下（REMOVED），格子数据仍在')
    await loadPlacements()
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? e.message : '撤下失败，请稍后再试')
  } finally {
    acting.value = false
  }
}

// ---------- 小工具 ----------

function fmt(t: string | null): string {
  return t ? t.replace('T', ' ').slice(0, 19) : '—'
}

function dictTagStyle(dictType: string, code: string | null | undefined): Record<string, string> {
  const color = dict.color(dictType, code)
  return color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
}

function fmtPassable(v: number | null): string {
  if (v === null) {
    return '—'
  }
  return v === 1 ? '可通行' : '不可通行'
}

onMounted(load)
</script>

<template>
  <div class="page">
    <el-card>
      <template #header>
        <div class="head">
          <span>
            地图详情
            <el-text v-if="map" size="small" type="info">
              {{ map?.mapId }} · 章节：{{ chapterLabel || map?.chapterId }}
            </el-text>
          </span>
          <div>
            <el-button @click="router.push('/maps')">返回列表</el-button>
            <el-button :loading="loading" @click="load">刷新全部</el-button>
          </div>
        </div>
      </template>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />
      <el-empty v-else-if="!map && !loading" description="没有读到地图（不存在，或这张图不是你的 → 40407）" />

      <template v-else-if="map">
        <el-form label-width="96px" class="meta-form">
          <el-form-item label="地图名">
            <el-input v-model="meta.mapName" maxlength="200" show-word-limit class="w360" />
          </el-form-item>
          <el-form-item label="地图类型">
            <el-select v-model="meta.mapType" class="w240">
              <el-option
                v-for="item in mapTypeItems"
                :key="item.itemCode"
                :label="item.itemLabel"
                :value="item.itemCode"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="尺寸(只读)">
            <el-input :model-value="`${map?.rowCount} × ${map?.colCount}`" disabled class="w180" />
            <el-text size="small" type="info" class="tip">
              尺寸不可改（后端改地图的入参里没有尺寸字段）——要改尺寸就另建一张图
            </el-text>
          </el-form-item>
          <el-form-item label="效果说明">
            <el-input v-model="meta.effectDesc" type="textarea" :rows="2" class="w520" />
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="savingMeta" @click="saveMeta">保存地图属性</el-button>
            <el-tag size="small" class="tip" :style="dictTagStyle('ENABLE_STATUS', map?.status)">
              状态：{{ dict.label('ENABLE_STATUS', map?.status) }}
            </el-tag>
          </el-form-item>
        </el-form>
      </template>
    </el-card>

    <el-card v-if="map">
      <template #header>
        <div class="head">
          <span>
            地图格子（本批表单式；图形化网格编辑器属批次 3）
            <el-text size="small" type="info">
              共 {{ rows.length }} 格 · 改动 {{ editCount }} 格
            </el-text>
          </span>
          <div>
            <el-button :disabled="editCount === 0" :loading="savingCells" type="primary" @click="saveCells">
              保存改动（{{ editCount }} 格）
            </el-button>
            <el-button :disabled="editCount === 0" @click="loadCells">撤销改动</el-button>
          </div>
        </div>
      </template>

      <el-alert
        type="info"
        :closable="false"
        class="alert"
        title="只提交改动过的格子：PUT /cells 的口径是「null / 不传 = 这一项不改」。表格分页显示，不会一次渲染几万行。"
      />

      <el-table :data="pagedRows" border size="small">
        <el-table-column prop="rowNo" label="行" width="70" />
        <el-table-column prop="colNo" label="列" width="70" />
        <el-table-column label="格子类型" width="160">
          <template #default="{ row, $index }">
            <el-select v-model="row.cellType" size="small" @change="onCellChange(pagedRows[$index])">
              <el-option
                v-for="item in cellTypeItems"
                :key="item.itemCode"
                :label="item.itemLabel"
                :value="item.itemCode"
              />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column label="可通行" width="130">
          <template #default="{ row, $index }">
            <el-select v-model="row.passable" size="small" @change="onCellChange(pagedRows[$index])">
              <el-option v-for="opt in passableOptions" :key="opt.value" :label="opt.label" :value="opt.value" />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column label="移动消耗" width="130">
          <template #default="{ row, $index }">
            <el-input-number
              v-model="row.moveCost"
              size="small"
              :min="0"
              :controls="false"
              class="w100"
              @change="onCellChange(pagedRows[$index])"
            />
          </template>
        </el-table-column>
        <el-table-column label="格子说明" min-width="220">
          <template #default="{ row, $index }">
            <el-input
              v-model="row.effectDesc"
              size="small"
              placeholder="可留空"
              @change="onCellChange(pagedRows[$index])"
            />
          </template>
        </el-table-column>

        <template #empty>
          <el-empty description="这张图没有格子（建图时应当一次性生成 n×m 个）" />
        </template>
      </el-table>

      <el-pagination
        v-model:current-page="page"
        v-model:page-size="pageSize"
        :total="rows.length"
        :page-sizes="[20, 50, 100, 200]"
        layout="total, sizes, prev, pager, next, jumper"
        class="pager"
        @size-change="onSizeChange"
      />
    </el-card>

    <el-card v-if="map">
      <template #header>
        <div class="head">
          <span>建筑落位（格子由服务端物化，列表每项自带 cells）</span>
          <el-button type="primary" @click="openPlace">落位一个建筑</el-button>
        </div>
      </template>

      <el-alert
        type="info"
        :closable="false"
        class="alert"
        title="落位只传「建筑 + 左上角坐标」；越界 40004、与完好落位重叠 40905、建筑已停用 40902。摧毁后格子的 cellType 变 RUINS（字典显示为「废墟」）；撤下后状态变 REMOVED，格子数据仍在。"
      />

      <el-table v-loading="acting" :data="placements" border>
        <el-table-column type="expand">
          <template #default="{ row }">
            <div class="sub">
              <el-text size="small" type="info">
                物化格子（绝对坐标，{{ row.cells.length }} 格）——摧毁后这里能看到 RUINS
              </el-text>
              <el-table :data="row.cells" size="small" border>
                <el-table-column prop="rowNo" label="行" width="60" />
                <el-table-column prop="colNo" label="列" width="60" />
                <el-table-column label="cellType" width="120">
                  <template #default="scope">
                    <el-tag size="small" :style="dictTagStyle('MAP_CELL_TYPE', scope.row.cellType)">
                      {{ dict.label('MAP_CELL_TYPE', scope.row.cellType) }}
                    </el-tag>
                    <span class="code">{{ scope.row.cellType || '—' }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="可通行" width="100">
                  <template #default="scope">{{ fmtPassable(scope.row.passable) }}</template>
                </el-table-column>
                <el-table-column label="消耗" width="80">
                  <template #default="scope">{{ scope.row.moveCost ?? '—' }}</template>
                </el-table-column>
                <el-table-column label="出入口" width="90">
                  <template #default="scope">{{ scope.row.isEntrance === 1 ? '是' : '否' }}</template>
                </el-table-column>
                <el-table-column label="说明" min-width="180">
                  <template #default="scope">{{ scope.row.effectDesc || '—' }}</template>
                </el-table-column>
                <template #empty>
                  <el-empty description="这个落位没有物化格子" :image-size="50" />
                </template>
              </el-table>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="建筑" min-width="220">
          <template #default="{ row }">{{ buildingLabel(row.buildingId) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag size="small" :style="dictTagStyle('MAP_BUILDING_STATUS', row.status)">
              {{ dict.label('MAP_BUILDING_STATUS', row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="左上角(行,列)" width="130">
          <template #default="{ row }">({{ row.originRow }}, {{ row.originCol }})</template>
        </el-table-column>
        <el-table-column label="物化格数" width="100">
          <template #default="{ row }">{{ row.cells.length }}</template>
        </el-table-column>
        <el-table-column label="可摧毁" width="100">
          <template #default="{ row }">
            <el-tag v-if="buildingById.get(row.buildingId)?.destructible === 0" size="small" type="danger">
              不可摧毁
            </el-tag>
            <span v-else>—</span>
          </template>
        </el-table-column>
        <el-table-column label="落位时间" width="170">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="180" fixed="right">
          <template #default="{ $index }">
            <el-tooltip
              :disabled="!destroyBlockedReason(placements[$index])"
              :content="destroyBlockedReason(placements[$index])"
            >
              <span>
                <el-button
                  size="small"
                  type="danger"
                  :disabled="destroyBlockedReason(placements[$index]) !== ''"
                  @click="destroyPlacement(placements[$index])"
                >
                  摧毁
                </el-button>
              </span>
            </el-tooltip>
            <el-tooltip
              :disabled="!removeBlockedReason(placements[$index])"
              :content="removeBlockedReason(placements[$index])"
            >
              <span>
                <el-button
                  size="small"
                  :disabled="removeBlockedReason(placements[$index]) !== ''"
                  @click="removePlacement(placements[$index])"
                >
                  撤下
                </el-button>
              </span>
            </el-tooltip>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty description="这张图上还没有落位建筑" />
        </template>
      </el-table>
    </el-card>

    <el-dialog v-model="placeDialogVisible" title="落位一个建筑" width="560px">
      <el-form label-width="130px">
        <el-form-item label="建筑" required>
          <el-select v-model="placeForm.buildingId" filterable placeholder="选我名下的建筑" class="w360">
            <el-option
              v-for="b in myBuildings"
              :key="b.buildingId"
              :label="`${b.buildingName}（${dict.label('ENABLE_STATUS', b.status)}）`"
              :value="b.buildingId"
              :disabled="b.status !== 'ENABLED'"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="左上角 行" required>
          <el-input-number v-model="placeForm.originRow" :min="0" />
        </el-form-item>
        <el-form-item label="左上角 列" required>
          <el-input-number v-model="placeForm.originCol" :min="0" />
        </el-form-item>
      </el-form>

      <el-alert
        type="info"
        :closable="false"
        title="只传建筑与左上角坐标——格子（含出入口、绝对坐标）全部由服务端从建筑模板物化；此后与模板脱钩。形状放不下会越界（40004），压到完好的落位会重叠（40905）。"
      />

      <template #footer>
        <el-button @click="placeDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="placing" @click="submitPlace">落位</el-button>
      </template>
    </el-dialog>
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
.meta-form {
  max-width: 900px;
}
.pager {
  margin-top: 12px;
  justify-content: flex-end;
}
.sub {
  padding: 8px 16px;
}
.code {
  margin-left: 6px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.tip {
  margin-left: 12px;
}
.w100 {
  width: 100px;
}
.w180 {
  width: 180px;
}
.w240 {
  width: 240px;
}
.w360 {
  width: 360px;
}
.w520 {
  width: 520px;
}
</style>
