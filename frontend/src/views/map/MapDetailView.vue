<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  buffApi,
  buildingApi,
  chapterApi,
  cellTypeStaminaApi,
  mapApi,
  mapCellBuffApi,
  npcApi,
  placementApi,
  positionApi
} from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import MapCanvasEditor from '../../components/map/MapCanvasEditor.vue'
import MapCanvasEditor3D from '../../components/map/MapCanvasEditor3D.vue'
import {
  buffErrText,
  categoryLabelOf,
  roundsTextOf,
  statusCodeLabel,
  statusTagOf
} from '../buff/buffShared'
import type {
  BuffView,
  BuildingView,
  CellUpsert,
  MapBuildingDetailView,
  MapCellBuffView,
  MapCellView,
  MapCharacterView,
  MapView,
  NpcCharacterView
} from '../../api/types'

/**
 * 地图详情（契约 §6 / §7）：**图形化 canvas 编辑器**是主编辑面，
 * 原来的分页表格降级成「表格视图（只读核对）」——编辑只有一个入口，避免两套状态各说各话。
 *
 * 冻结口径继续成立：
 * - **尺寸不可改**（`PUT /api/maps/{id}` 的入参里没有尺寸字段）；
 * - **只提交改动过的格子**：待保存集合由画布按格 diff 给出（`null`/不传 = 这一项不改），
 *   保存时原样交给 `mapApi.upsertCells`，不会退化成「提交全部」；
 * - **落位只传建筑 + 左上角坐标**，格子由服务端物化；落位列表每项自带 `cells`；
 * - **摧毁**后物化格子降级为 `RUINS`（字典 MAP_CELL_TYPE）；**撤下**后状态 `REMOVED`、格子数据仍在。
 */

interface PlaceShape {
  buildingId: string
  label: string
  cells: Array<{ rowNo: number; colNo: number }>
}

interface TableRow {
  rowNo: number
  colNo: number
  cellType: string
  passable: number | null
  moveCost: number | null
  effectDesc: string
  pending: boolean
  /** 被生效落位（完好 / 已摧毁）占用：普通编辑一律不许写（后端 40908），只能逐格变废墟 / 恢复原状。 */
  occupied: boolean
}

const props = defineProps<{ mapId: string }>()

const router = useRouter()

const map = ref<MapView | null>(null)
const chapterLabel = ref('')
const cells = ref<MapCellView[]>([])
const placements = ref<MapBuildingDetailView[]>([])
const myBuildings = ref<BuildingView[]>([])

const loading = ref(false)
/** 删除地图请求进行中（按钮 loading + 防重复点击）。 */
const deleting = ref(false)
const errorText = ref('')
const savingMeta = ref(false)
const savingCells = ref(false)
const acting = ref(false)
const placing = ref(false)
const loadingShape = ref(false)
/** 整栋复原请求进行中：按钮 loading + 防重复点击。 */
const restoringAll = ref(false)

const meta = reactive({ mapName: '', mapType: '', effectDesc: '' })
const metaOpen = ref<string[]>([])

/** 主编辑面：canvas（默认）/ 表格（只读核对，分页）。 */
const view = ref<'canvas' | 'table'>('canvas')

/** 画布给出的「与原始值不同」的格子集合。 */
const pendingCells = ref<Map<string, CellUpsert>>(new Map())
const pendingCount = computed(() => pendingCells.value.size)
const rowCountSafe = computed(() => map.value?.rowCount ?? 0)
const colCountSafe = computed(() => map.value?.colCount ?? 0)

// ---------- （契约 §62.1 第 4 条）：格类型 → 体力消耗 映射（编辑器自动带入 move_cost） ----------

/** 地图编辑器不再手工填「消耗」：进入编辑时读一次基础数据，落笔按类型自动带入。 */
const cellTypeCosts = ref<Record<string, number>>({})
/** 基础数据读不到时的说明（不阻断编辑，按 1 兜底）。 */
const cellTypeCostsNote = ref('')

/** 读「基础数据维护 → 格类型体力」（此后起店家也可读）。失败只提示，不阻断地图编辑。 */
async function loadCellTypeCosts(): Promise<void> {
  try {
    const list = (await cellTypeStaminaApi.list()) ?? []
    const next: Record<string, number> = {}
    for (const row of list) {
      next[row.cellType] = row.staminaCost
    }
    cellTypeCosts.value = next
    cellTypeCostsNote.value = ''
  } catch (e) {
    cellTypeCosts.value = {}
    cellTypeCostsNote.value =
      e instanceof ApiError
        ? `读不到「格类型体力」基础数据（${e.message}）：落笔消耗按 1 兜底，不影响编辑`
        : '读不到「格类型体力」基础数据：落笔消耗按 1 兜底，不影响编辑'
    ElMessage.warning(cellTypeCostsNote.value)
  }
}

/**
 * 主编辑面（批次 158）：**默认 3D 立体编辑器**（与战役桌面同一套 three.js 观感），
 * 只有浏览器拿不到 WebGL2 时才降级回原来的 2D 平面画布。
 *
 * 两套组件的 props / emits / defineExpose 完全相同（这是契约），所以页面只按 `use3d` 切换标签，
 * 其余动线（待保存 diff、放建筑、放 NPC、落位操作）一行都不分支。
 */
const canvasRef = ref<InstanceType<typeof MapCanvasEditor> | InstanceType<typeof MapCanvasEditor3D> | null>(null)

/** WebGL2 可用性（只在浏览器里探测一次；探测失败按不可用处理 → 走 2D 降级）。 */
const use3d = ref<boolean>((() => {
  try {
    if (typeof document === 'undefined') {
      return false
    }
    return !!document.createElement('canvas').getContext('webgl2')
  } catch {
    return false
  }
})())
const selectedPlacementId = ref('')
const placeShape = ref<PlaceShape | null>(null)
const placeBuildingId = ref('')

/**
 * 「被建筑占用的格子」= 生效落位（完好 ∪ 已摧毁）的物化格（§12.3）。
 * 与后端 `MapService.occupiedCoords` 同一口径：**已撤下（REMOVED）不算占用**。
 * 普通格子编辑（画布笔刷 / 表格按字段改）一律不许写这些格子 → 后端会整批 40908。
 */
const occupiedKeys = computed(() => {
  const s = new Set<string>()
  for (const p of placements.value) {
    if (p.status !== 'INTACT' && p.status !== 'DESTROYED') {
      continue
    }
    for (const c of p.cells ?? []) {
      s.add(`${c.rowNo}:${c.colNo}`)
    }
  }
  return s
})

function isOccupiedCell(rowNo: number, colNo: number): boolean {
  return occupiedKeys.value.has(`${rowNo}:${colNo}`)
}

const page = ref(1)
const pageSize = ref(50)

// ---------- （契约 §70.6 / §70.10）：格子增减益挂靠 ----------
//
// 这是**模板层**（`T_MAP_CELL_BUFF`）：这里挂的增减益只在地图编辑里存在，
// 战役里的实例行由 `MapCellBuffManager#materializeChapter` 在该章开放时物化（§70.8）。
// 所以**改这里不影响已建战役的副本**（§28 R8 只向前生效）——界面上的提示按这条写。
//
// 判序（§70.6）：地图归属（`40407`）→ 格子属于该图（`40407`）→ 增减益存在（`40432`）→
// 增减益启用（`40000`）→ **组闸（`40311`）** → `durationRounds` 1..99（`40000`）。
// 组闸是「增减益创建者的组 vs 地图归属方的组」，前端**不预判**（组名可能都看不到），
// 只把 `40311` 的文案说清楚（`buffShared.buffHintOf`）。

/** 当前要挂增减益的格子（行 / 列，0 起，与画布 / 表格同一套坐标）。 */
const buffCell = reactive({ rowNo: 0, colNo: 0 })
/** 该图**全部**格挂靠行（一个请求拿全图，前端按 mapCellId 过滤出这一格）。 */
const cellBuffs = ref<MapCellBuffView[]>([])
const cellBuffsLoading = ref(false)
/** 可挂的增减益候选（`GET /api/buffs` 默认只返回**启用**项——停用的不能新挂靠，§70.4 第 6 条）。 */
const buffOptions = ref<BuffView[]>([])
const cellBuffDialogVisible = ref(false)
const cellBuffError = ref('')
const cellBuffSaving = ref(false)
/** 新增挂靠的表单：选增减益 + 可选持续回合（空 = 取定义默认值）。 */
const cellBuffForm = reactive<{ buffId: string; durationRounds: number | undefined }>({
  buffId: '',
  durationRounds: undefined
})

/** 按行列找到这一格的 `mapCellId`（挂靠端点要的是格子 ID，不是坐标）。 */
const buffCellView = computed<MapCellView | null>(
  () => cells.value.find((c) => c.rowNo === buffCell.rowNo && c.colNo === buffCell.colNo) ?? null
)

/** 当前格已有的挂靠行（按 `rowNo, colNo, createdAt` 升序由后端给，这里只过滤）。 */
const buffCellRows = computed(() => {
  const id = buffCellView.value?.mapCellId
  if (!id) {
    return []
  }
  return cellBuffs.value.filter((r) => r.mapCellId === id)
})

/** 当前格的坐标文案（**1 起**展示，与战役桌面 `targetLabel` 同口径「第 X 行第 Y 列」）。 */
const buffCellLabel = computed(() => `第 ${buffCell.rowNo + 1} 行第 ${buffCell.colNo + 1} 列`)

/** 读全图挂靠 + 可挂增减益候选（进页面读一次；挂靠增删后重读）。 */
async function loadCellBuffs(): Promise<void> {
  cellBuffsLoading.value = true
  try {
    const [rows, buffs] = await Promise.all([mapCellBuffApi.list(props.mapId), buffApi.list()])
    cellBuffs.value = rows ?? []
    buffOptions.value = buffs ?? []
  } catch (e) {
    cellBuffs.value = []
    buffOptions.value = []
    // 读不到不阻断地图编辑：只在挂靠区提示（地图主体照常可用）
    ElMessage.warning(e instanceof ApiError ? `读不到格子增减益：${e.message}` : '读不到格子增减益')
  } finally {
    cellBuffsLoading.value = false
  }
}

/** 表格里点一行 = 选中这一格（改用「增减益」入口时的目标格）。 */
function selectBuffCell(rowNo: number, colNo: number): void {
  buffCell.rowNo = rowNo
  buffCell.colNo = colNo
}

/** 打开格子增减益弹窗（先刷新一次真值，避免列表过期）。 */
async function openCellBuffDialog(): Promise<void> {
  cellBuffError.value = ''
  cellBuffForm.buffId = ''
  cellBuffForm.durationRounds = undefined
  cellBuffDialogVisible.value = true
  await loadCellBuffs()
}

/** 在当前格添加 / 刷新一条挂靠（`PUT` 幂等：已存在则只改持续回合）。 */
async function addCellBuff(): Promise<void> {
  cellBuffError.value = ''
  const cellId = buffCellView.value?.mapCellId
  if (!cellId) {
    cellBuffError.value = `(${buffCell.rowNo}, ${buffCell.colNo}) 不是这张图的格子：换一个行列再试`
    return
  }
  if (!cellBuffForm.buffId) {
    cellBuffError.value = '请先选要挂的增减益'
    return
  }
  const rounds = cellBuffForm.durationRounds
  if (rounds !== undefined && rounds !== null) {
    if (!Number.isInteger(rounds) || rounds < 1 || rounds > 99) {
      cellBuffError.value = `持续回合必须是 1~99 的整数（空 = 用增减益定义的默认值）：实际 ${JSON.stringify(rounds)}`
      return
    }
  }
  cellBuffSaving.value = true
  try {
    await mapCellBuffApi.upsert(props.mapId, cellId, cellBuffForm.buffId, rounds ?? undefined)
    ElMessage.success(
      `已挂到${buffCellLabel.value}（模板改动只对**之后**新建的战役、以及之后才开放的章节生效，§28 R8）`
    )
    cellBuffForm.buffId = ''
    cellBuffForm.durationRounds = undefined
    await loadCellBuffs()
  } catch (e) {
    cellBuffError.value = buffErrText(e)
  } finally {
    cellBuffSaving.value = false
  }
}

/** 取消挂靠（物理删除模板行；后端对不存在的行幂等成功，所以不做二次确认）。 */
async function removeCellBuff(row: MapCellBuffView): Promise<void> {
  cellBuffError.value = ''
  // 用**行自带的** `mapCellId`，不用当前目标格：列表是按目标格过滤出来的，
  // 但「删哪一行」只能由那一行自己决定（用户可能刚改过目标格坐标）。
  const cellId = row.mapCellId
  if (!cellId) {
    cellBuffError.value = '这一行没有格子 ID，刷新后再试'
    return
  }
  try {
    await mapCellBuffApi.remove(props.mapId, cellId, row.buffId)
    ElMessage.success(`已取消挂靠「${row.buffName ?? row.buffId}」`)
    await loadCellBuffs()
  } catch (e) {
    cellBuffError.value = buffErrText(e)
  }
}

const mapTypeItems = computed(() => dict.items('MAP_TYPE'))
const cellTypeItems = computed(() => dict.items('MAP_CELL_TYPE'))

/** `passable` 是 0/1 开关列，**不是字典枚举**（schema 里没有对应 dict_type）。 */
const passableOptions = [
  { label: '可通行', value: 1 },
  { label: '不可通行', value: 0 }
]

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
    cells.value = cellList
    pendingCells.value = new Map()
    placements.value = ps
    myBuildings.value = bs
    page.value = 1
    void loadChapterLabel(m.chapterId)
    // （批次 74 / D94）图上角色标记（读不到不阻断地图编辑）
    void loadMapCharacters()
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
    cells.value = await mapApi.cells(props.mapId)
    pendingCells.value = new Map()
    page.value = 1
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? e.message : '重新加载格子失败')
  }
}

async function loadPlacements(): Promise<void> {
  try {
    // 摧毁 / 撤下之后必须重新拉列表：destroy/remove 的出参是落位行本身（没有 cells），
    // 而格子变成 RUINS 之后要**从落位列表的 cells 里看到**（契约 §7.1）
    placements.value = await placementApi.list(props.mapId)
    syncSelectionVisibility()
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? e.message : '重新加载落位失败')
  }
}

/** 刷新会丢掉未保存的改动，所以有待保存时先确认。 */
async function refreshAll(): Promise<void> {
  if (pendingCount.value > 0) {
    try {
      await ElMessageBox.confirm(
        `还有 ${pendingCount.value} 个格子的改动没有保存，刷新会丢弃它们。继续？`,
        '放弃未保存的改动',
        { type: 'warning' }
      )
    } catch {
      return
    }
  }
  await load()
  // ：编辑器要用「格类型体力」自动带入消耗（基础数据另读，失败不阻断地图编辑）
  await loadCellTypeCosts()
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

// ---------- 格子：画布给的待保存集合 ----------

function onPending(next: Map<string, CellUpsert>): void {
  pendingCells.value = next
}

async function saveCells(): Promise<void> {
  // 只提交画布 diff 出来的格子（这就是「只提交改动过的格子」的落点）
  const payload = Array.from(pendingCells.value.values())
  if (payload.length === 0) {
    ElMessage.info('没有改动过的格子')
    return
  }
  // 兜一道：被建筑占用的格子提交上去会让**整批** 40908（后端一格都不写），
  // 所以先把它们剔除，只提交其余；剔除的数量明确告诉用户（不是静默丢改动）。
  const blocked = payload.filter((c) => isOccupiedCell(c.rowNo, c.colNo))
  const submittable = payload.filter((c) => !isOccupiedCell(c.rowNo, c.colNo))
  if (submittable.length === 0) {
    ElMessage.warning(
      `待保存的 ${blocked.length} 个格子都被建筑占用：普通保存改不了它们，只能逐格「变成废墟」或「恢复原状」（后端 40908）`
    )
    return
  }
  if (blocked.length > 0) {
    ElMessage.warning(
      `有 ${blocked.length} 个被建筑占用的格子已从这一批里剔除（只能逐格「变成废墟」或「恢复原状」），其余 ${submittable.length} 格照常提交`
    )
  }
  savingCells.value = true
  try {
    const res = await mapApi.upsertCells(props.mapId, submittable)
    ElMessage.success(`已提交 ${submittable.length} 个改动过的格子（服务端处理 ${res.updated} 格）`)
    pendingCells.value = new Map()
    canvasRef.value?.clearPending()
    await loadCells()
  } catch (e) {
    if (e instanceof ApiError && e.code === 40908) {
      // 竞态兜底：落位是在我这边算完之后才出现的（例如刚摆放成功、落位列表还没刷新）
      ElMessage.error(
        '这一批里有格子被建筑占用：普通保存一格都写不进去，请用画布上那一格的「变成废墟 / 恢复原状」逐格处理（后端 40908）'
      )
    } else {
      // 坐标越界 → 40003；passable 非 0/1 或 moveCost 为负 → 40000
      ElMessage.error(e instanceof ApiError ? e.message : '保存格子失败，请稍后再试')
    }
  } finally {
    savingCells.value = false
  }
}

function revertPending(): void {
  canvasRef.value?.clearPending()
  pendingCells.value = new Map()
}

/** 表格视图（只读核对）= 服务端原值 + 画布上还没保存的改动；被建筑占用的行不可编辑。 */
const tableRows = computed<TableRow[]>(() => {
  const diff = pendingCells.value
  const occupied = occupiedKeys.value
  return cells.value.map((c) => {
    const patch = diff.get(`${c.rowNo}:${c.colNo}`)
    return {
      rowNo: c.rowNo,
      colNo: c.colNo,
      cellType: patch?.cellType ?? c.cellType ?? '',
      passable: patch?.passable ?? c.passable ?? null,
      moveCost: patch?.moveCost ?? c.moveCost ?? null,
      effectDesc: patch?.effectDesc ?? c.effectDesc ?? '',
      pending: patch !== undefined,
      occupied: occupied.has(`${c.rowNo}:${c.colNo}`)
    }
  })
})

const pagedRows = computed(() =>
  tableRows.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value)
)

function onSizeChange(): void {
  page.value = 1
}

/**
 * 表格行点击 = **把「增减益目标格」切到这一行**（§70.10）。
 *
 * 为什么不在这里直接打开弹窗：表格行点击在既有交互里用于别的读操作，直接弹窗会抢走点击；
 * 切目标格 + 工具栏上的「增减益」按钮点开，是**一步不多**且不改变现有表格行为的做法。
 */
function onTableRowClick(row: TableRow): void {
  selectBuffCell(row.rowNo, row.colNo)
}

/**
 * 表格视图里的字段改动**交给画布**（`paintCell`）：两处编辑共用一个待保存集合，
 * 所以「只提交改动过的格子」的 diff 口径不会因为从哪个视图改而不同。
 */
function onCellEdit(row: TableRow): void {
  if (row.occupied) {
    // 表格视图不该成为绕过「被占用格」限制的口子（后端整批 40908）
    ElMessage.warning(
      `(${row.rowNo}, ${row.colNo}) 被建筑占用：这里改不了它，请用画布上选中这一格后的「变成废墟 / 恢复原状」（后端 40908）`
    )
    return
  }
  // （§62.1 第 4 条）：**不再提交手工 moveCost**——改类型时由画布组件按
  // 「格类型体力」自动带入（落笔 / 矩形 / 表格改类型同一套口径）。
  canvasRef.value?.paintCell(row.rowNo, row.colNo, {
    cellType: row.cellType || undefined,
    passable: row.passable ?? undefined,
    effectDesc: row.effectDesc
  })
}

watch(cells, () => {
  page.value = 1
})

// ---------- （批次 74 / D94）地图编辑里放 / 移 NPC ----------
//
// 写口是**既有**位置端点（`PUT /api/characters/{id}/position`、`POST .../leave`），
// 判定（同格 40913 / 体力 40915 / 进出建筑 40909-40911 / 通行 40009）全在服务端——
// 这里只补「从地图编辑动线里操作」的入口与画布标记，不复制任何规则。
// 「谁在图上」的读侧是本批新端点 `GET /api/maps/{id}/characters`。

/** 我名下的 NPC（下拉候选；停用卡也能选——后端归属判定说了算，不在这里预判）。 */
const myNpcs = ref<NpcCharacterView[]>([])
/** 「放 NPC」工具当前选中的角色卡。空串 = 还没选（点画布会提示）。 */
const npcCharacterId = ref('')
/** 图上角色标记（画 ◆ 用），放 / 移 / 离场成功后重读。 */
const mapCharacters = ref<MapCharacterView[]>([])

const npcById = computed(() => {
  const m = new Map<string, NpcCharacterView>()
  for (const c of myNpcs.value) {
    m.set(c.characterId, c)
  }
  return m
})

/** 选中 NPC 在这张图上的状态文案（看 `mapCharacters`，不额外发请求）。 */
const npcOnMapText = computed(() => {
  const mark = mapCharacters.value.find((c) => c.characterId === npcCharacterId.value)
  if (!mark || mark.rowNo === null || mark.colNo === null) {
    return '未在图上'
  }
  return `站在 (${mark.rowNo}, ${mark.colNo})`
})

/** 读图上角色标记（放 / 移 / 离场之后都要重读一次）。 */
async function loadMapCharacters(): Promise<void> {
  try {
    mapCharacters.value = (await mapApi.characters(props.mapId)) ?? []
  } catch (e) {
    // 读不到不阻断地图编辑：只提示（主体编辑照常可用）
    ElMessage.warning(e instanceof ApiError ? `读不到图上角色：${e.message}` : '读不到图上角色')
  }
}

/** 读我名下 NPC（进页面读一次）。 */
async function loadMyNpcs(): Promise<void> {
  try {
    myNpcs.value = (await npcApi.listMine()) ?? []
  } catch {
    myNpcs.value = []
  }
}

/** 选中 NPC 后切到「放 NPC」工具（照「选建筑 → 自动切 place 工具」同一条动线）。 */
function onNpcCharacterChange(characterId: string): void {
  if (characterId) {
    canvasRef.value?.setTool('npc')
  }
}

/** 画布「放 NPC」点击 = 放置 / 移动（同一端点，服务端按有没有行判定）。 */
async function onCanvasNpcCell(payload: { rowNo: number; colNo: number }): Promise<void> {
  const characterId = npcCharacterId.value
  if (!characterId) {
    ElMessage.warning('先在上方下拉里选一个我名下的 NPC 或固定物建筑，再点画布放位')
    return
  }
  acting.value = true
  try {
    const card = npcById.value.get(characterId)
    // （D164 追加 / 契约 §137）固定物建筑：**每次放置新建一个实例**——可以反复点同一张模板，
    // 落到不同格子（用户口径「地图编辑时也是同样道理，可以多次放置」）。
    const placed =
      card?.characterKind === 'FIXED_BUILDING'
        ? await mapApi.placeFixedBuilding(props.mapId, {
            characterId,
            rowNo: payload.rowNo,
            colNo: payload.colNo
          })
        : await positionApi.place(characterId, {
            mapId: props.mapId,
            rowNo: payload.rowNo,
            colNo: payload.colNo
          })
    const label = card?.characterName ?? characterId
    // 固定物建筑本来就不走体力；普通 NPC / 玩家卡在地图编辑里放 / 移也不扣体力（批次 158 用户口径：
    // 「地图编辑中放置 NPC 不应扣除 NPC 体力」）。体力仍按只读展示，避免用户以为没生效。
    ElMessage.success(
      card?.characterKind === 'FIXED_BUILDING'
        ? `${label} 已放在 (${placed.rowNo}, ${placed.colNo})（可以继续点其它格子放置更多）`
        : `${label} 已站在 (${placed.rowNo}, ${placed.colNo})（地图编辑期放 / 移不扣体力、不判建筑出入口；当前体力 ${placed.staminaPoint ?? '—'} / ${placed.maxStaminaPoint ?? '—'}）`
    )
    await loadMapCharacters()
  } catch (e) {
    if (e instanceof ApiError) {
      ElMessage.error(`${e.message}（错误码 ${e.code}）${npcPositionHint(e.code)}`)
    } else {
      ElMessage.error('放位失败，请稍后再试')
    }
  } finally {
    acting.value = false
  }
}

/** （批次 74 / D94）错误码 hint：文案口径与 PositionDialog 一致，写在这里免得为它挂全局组件。 */
function npcPositionHint(code: number): string {
  switch (code) {
    case 40009:
      return '，目标格不可通行'
    case 40913:
      return '，这一格已经有别的角色了'
    case 40915:
      return '，体力不足（移动会扣体力）'
    case 40909:
      return '，还没进建筑不能踩建筑格（先走出入口 ▲）'
    case 40910:
      return '，在建筑内不能直接走出去（要走出入口 ▲）'
    case 40911:
      return '，进出建筑必须经过出入口格（▲）'
    case 40953:
      return '，这个角色已站在另一张图上：跨图换位要走主持人的「换章落位」'
    default:
      return ''
  }
}

/** 让选中的 NPC 从这张图离场（二次确认；与「站位」面板同一端点）。 */
async function leaveNpc(): Promise<void> {
  const characterId = npcCharacterId.value
  if (!characterId) {
    ElMessage.warning('先在上方下拉里选一个我名下的 NPC')
    return
  }
  const label = npcById.value.get(characterId)?.characterName ?? characterId
  try {
    await ElMessageBox.confirm(
      `确定让「${label}」从这张地图离场吗？离场后状态变为「已离场」，历史行保留；再次放位可以重新站上去。`,
      '离场',
      { type: 'warning', confirmButtonText: '确认离场', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  acting.value = true
  try {
    await positionApi.leave(characterId, props.mapId)
    ElMessage.success(`${label} 已离场（OFF_MAP）`)
    await loadMapCharacters()
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? `${e.message}（错误码 ${e.code}）` : '离场失败，请稍后再试')
  } finally {
    acting.value = false
  }
}

/**
 * 批次 172：画布「撤下 NPC」工具点到一个角色 → 直接离场（与下拉里「离场」按钮同一条端点）。
 *
 * 为什么复用 `positionApi.leave`：撤下 = 位置行置 OFF_MAP，判定与「站位」面板只有后端一份实现，
 * 这里只提供更短的入口（不用先在下拉里找角色）。
 */
async function onCanvasNpcRemove(payload: { characterId: string }): Promise<void> {
  const label = npcById.value.get(payload.characterId)?.characterName ?? payload.characterId
  try {
    await ElMessageBox.confirm(
      `确定把「${label}」从这张地图撤下吗？撤下后状态变为「已离场」，历史行保留；再次放位可以重新站上去。`,
      '撤下 NPC',
      { type: 'warning', confirmButtonText: '确认撤下', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  acting.value = true
  try {
    await positionApi.leave(payload.characterId, props.mapId)
    ElMessage.success(`${label} 已撤下（OFF_MAP）`)
    await loadMapCharacters()
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? `${e.message}（错误码 ${e.code}）` : '撤下失败，请稍后再试')
  } finally {
    acting.value = false
  }
}

// ---------- 摆放建筑 ----------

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

/**
 * 列表里显示建筑名：**优先用落位视图自带的 `buildingName`**（§13.3 新增）。
 *
 * 为什么不能只查 `myBuildings`：落位归地图方、建筑可以被转让——转让之后我按 `buildingId`
 * 就查不到名字了；后端在落位查询里带出来的名字才是权威。查不到才退回旧文案。
 */
function placementBuildingLabel(p: MapBuildingDetailView): string {
  if (p.buildingName) {
    return p.buildingName
  }
  return buildingLabel(p.buildingId)
}

/** 画布上摆放：建筑模板（形状）要先取下来，画布才能画预览包围盒/出入口。 */
async function onPlaceBuildingChange(buildingId: string): Promise<void> {
  placeShape.value = null
  if (!buildingId) {
    return
  }
  loadingShape.value = true
  try {
    const detail = await buildingApi.get(buildingId)
    placeShape.value = {
      buildingId: detail.buildingId,
      label: detail.buildingName,
      cells: (detail.cells ?? []).map((c) => ({ rowNo: c.rowNo, colNo: c.colNo }))
    }
    canvasRef.value?.setTool('place')
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? e.message : '读取建筑形状失败')
  } finally {
    loadingShape.value = false
  }
}

/** 画布点击指定的左上角 → 真正落位（格子由服务端物化）。 */
async function onCanvasPlace(payload: { buildingId: string; originRow: number; originCol: number }): Promise<void> {
  placing.value = true
  try {
    const created = await placementApi.place(props.mapId, payload)
    ElMessage.success(`落位成功，服务端已物化 ${created.cells.length} 个格子`)
    await loadPlacements()
  } catch (e) {
    // 越界 → 40004；与完好落位重叠 → 40905；建筑不是我的 → 40302；建筑已停用 → 40902
    // （前端在画布上已预校验越界/重叠并给出提示，这里兜住其余情况）
    ElMessage.error(e instanceof ApiError ? `${e.message}（错误码 ${e.code}）` : '落位失败，请稍后再试')
  } finally {
    placing.value = false
  }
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
    ElMessage.error(e instanceof ApiError ? `${e.message}（错误码 ${e.code}）` : '落位失败，请稍后再试')
  } finally {
    placing.value = false
  }
}

// ---------- 落位：选中 / 摧毁 / 撤下 ----------

/**
 * 「已撤下」是**状态**、不是删除（约定 2：不物理删除，`T_MAP_BUILDING` 行照旧保留）；
 * 但它已经让位、对地图零影响，所以**默认不进列表、画布也不画覆盖层**：
 * - 列表 / 画布默认只显示 `INTACT`（生效中）+ `DESTROYED`（废墟还在图上、仍占格子，必须能看到）；
 * - `REMOVED` 由「显示已撤下（历史）」开关控制，打开才列出（画布上只给虚线轮廓提示）。
 * 这是**纯 UI 过滤**，数据一行都不动。
 */
const showRemoved = ref(false)

const intactCount = computed(() => placements.value.filter((p) => p.status === 'INTACT').length)
const destroyedCount = computed(() => placements.value.filter((p) => p.status === 'DESTROYED').length)
const removedCount = computed(() => placements.value.filter((p) => p.status === 'REMOVED').length)

const visiblePlacements = computed(() =>
  showRemoved.value ? placements.value : placements.value.filter((p) => p.status !== 'REMOVED')
)

/** 计数文案：让人一眼看出「生效中 / 已摧毁 / 已撤下」各有多少，不会以为数据丢了。 */
const placementSummary = computed(() => {
  const base = `生效中 ${intactCount.value} 个 · 已摧毁 ${destroyedCount.value} 个`
  return removedCount.value > 0
    ? `${base} · 已撤下 ${removedCount.value} 个（默认不显示）`
    : base
})

const selectedPlacement = computed(
  () => placements.value.find((p) => p.mapBuildingId === selectedPlacementId.value) ?? null
)

/** 选中的落位可能因为「撤下 + 默认不显示」离开可见集合 → 清掉选中态，别让操作栏指向看不见的东西。 */
function syncSelectionVisibility(): void {
  const id = selectedPlacementId.value
  if (!id) {
    return
  }
  if (!visiblePlacements.value.some((p) => p.mapBuildingId === id)) {
    selectedPlacementId.value = ''
    canvasRef.value?.select(null)
  }
}

function onShowRemovedChange(): void {
  syncSelectionVisibility()
}

/** 画布只看得到落位，`destructible` 在建筑上 → 禁用原因由这一层算好再传下去。 */
const selectionBlocked = computed(() => {
  const p = selectedPlacement.value
  return {
    destroy: p ? destroyBlockedReason(p) : '未选中落位',
    remove: p ? removeBlockedReason(p) : '未选中落位'
  }
})

function onSelectPlacement(mapBuildingId: string | null): void {
  selectedPlacementId.value = mapBuildingId ?? ''
  // ：在画布上选中落位时，把「增减益目标格」同步到该落位的左上角——
  // 这样「选中格子 → 增减益」这条动线不用再手工抄坐标（画布组件本身本批不改）。
  if (mapBuildingId) {
    const p = placements.value.find((x) => x.mapBuildingId === mapBuildingId)
    if (p) {
      selectBuffCell(p.originRow, p.originCol)
    }
  }
}

/** 表格里点「选中」→ 画布同步高亮（画布组件始终挂载，只是可能被 v-show 隐藏）。 */
function focusPlacement(p: MapBuildingDetailView): void {
  selectedPlacementId.value = p.mapBuildingId
  canvasRef.value?.select(p.mapBuildingId)
}

function rowClassName({ row }: { row: MapBuildingDetailView }): string {
  return row.mapBuildingId === selectedPlacementId.value ? 'row-selected' : ''
}

/** 摧毁被挡住的原因；空串 = 可以摧毁。`destructible=0` 是契约 §7.2 的 40906。 */
function destroyBlockedReason(p: MapBuildingDetailView): string {
  if (p.status === 'DESTROYED') {
    return '这栋已经是「已摧毁」了，不能再摧毁一次（想恢复请逐格「恢复原状」，想让位请用「撤下」）'
  }
  if (p.status === 'REMOVED') {
    return '这栋已经撤下过了（当前状态是「已撤下」），不能再摧毁'
  }
  const b = buildingById.value.get(p.buildingId)
  if (b && b.destructible === 0) {
    return '这个建筑不可摧毁（destructible=0），后端会返回 40906'
  }
  return ''
}

/**
 * 撤下被挡住的原因；空串 = 可以撤下。
 *
 * 口径变化（用户拍板）：**完好（INTACT）与已摧毁（DESTROYED）都能撤下**——
 * 否则"已成废墟的建筑既删不掉（40907）又撤不掉"是死路。只有「已撤下」不能再撤。
 */
function removeBlockedReason(p: MapBuildingDetailView): string {
  if (p.status === 'REMOVED') {
    return '这栋已经撤下过了（当前状态是「已撤下」），不能再撤一次'
  }
  return ''
}

async function destroyPlacement(p: MapBuildingDetailView): Promise<void> {
  const reason = destroyBlockedReason(p)
  if (reason) {
    ElMessage.warning(reason)
    return
  }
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
  const reason = removeBlockedReason(p)
  if (reason) {
    ElMessage.warning(reason)
    return
  }
  try {
    await ElMessageBox.confirm(
      `确认撤下落位 ${p.mapBuildingId}？撤下 = 把这栋从地图上让位，不论它完好还是已成废墟：` +
        '状态变成「已撤下」、露出地图底色；物化出来的格子数据仍然保留，' +
        '撤下后它不再算占用（普通笔刷可以改它覆盖过的格子）。',
      '撤下建筑',
      { type: 'warning' }
    )
  } catch {
    return
  }
  acting.value = true
  try {
    await placementApi.remove(props.mapId, p.mapBuildingId)
    ElMessage.success('已撤下（REMOVED）：这栋让位了，格子数据仍在')
    await loadPlacements()
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? e.message : '撤下失败，请稍后再试')
  } finally {
    acting.value = false
  }
}

/** 画布面板发来的 id → 复用同一条摧毁 / 撤下路径（含二次确认与错误提示）。 */
async function onCanvasDestroy(mapBuildingId: string): Promise<void> {
  const p = placements.value.find((x) => x.mapBuildingId === mapBuildingId)
  if (!p) {
    ElMessage.warning('找不到这个落位，请刷新后再试')
    return
  }
  await destroyPlacement(p)
}

async function onCanvasRemove(mapBuildingId: string): Promise<void> {
  const p = placements.value.find((x) => x.mapBuildingId === mapBuildingId)
  if (!p) {
    ElMessage.warning('找不到这个落位，请刷新后再试')
    return
  }
  await removePlacement(p)
}

// ---------- 整栋复原（ / 契约 §30.3）----------

/**
 * 整栋复原被挡住的原因；空串 = 可以复原。
 * 只允许 `status = DESTROYED` 的落位（后半句是后端 40902 的前端镜像）：
 * `INTACT` 没有可复原的东西，`REMOVED` 已让位、也不能复原。
 */
function restoreAllBlockedReason(p: MapBuildingDetailView): string {
  if (p.status === 'INTACT') {
    return '这栋还是「完好」：只有「已摧毁」的落位需要整体复原（后端对完好落位返回 40902）'
  }
  if (p.status === 'REMOVED') {
    return '这栋已「撤下」：已撤下的落位不能整体复原（后端 40902）'
  }
  return ''
}

/**
 * 整栋复原：一次事务把这栋**全部**物化格按建筑模板同局部坐标抄回五项、状态回 `INTACT`。
 * 成功后刷新落位列表（画布与列表共用同一份真值，画布吃 `placements` 自动重绘）；
 * 失败显示后端 `message`（如 40902 = 状态不允许 / 建筑停用）。
 */
async function restorePlacement(p: MapBuildingDetailView): Promise<void> {
  const reason = restoreAllBlockedReason(p)
  if (reason) {
    ElMessage.warning(reason)
    return
  }
  try {
    await ElMessageBox.confirm(
      `确认整体复原落位 ${p.mapBuildingId}？一次事务把它全部物化格按建筑模板抄回` +
        '（cellType / passable / moveCost / effectDesc / isEntrance），状态回到「完好」。这一步不能撤销。',
      '整体复原',
      { type: 'warning' }
    )
  } catch {
    return
  }
  restoringAll.value = true
  try {
    const updated = await placementApi.restoreAll(props.mapId, p.mapBuildingId)
    ElMessage.success(
      `已整体复原：${(updated.cells ?? []).length} 格按模板抄回，状态「${dict.label(
        'MAP_BUILDING_STATUS',
        updated.status
      )}」`
    )
    await loadPlacements()
  } catch (e) {
    // 40407 地图不可见 / 40409 落位不属于本图 / 40902 落位不是已摧毁 或 建筑已停用
    ElMessage.error(e instanceof ApiError ? `${e.message}（错误码 ${e.code}）` : '整体复原失败，请稍后再试')
  } finally {
    restoringAll.value = false
  }
}

/** 画布选中栏发来的 id → 复用同一条整体复原路径（含二次确认与错误提示）。 */
async function onCanvasRestoreAll(mapBuildingId: string): Promise<void> {
  const p = placements.value.find((x) => x.mapBuildingId === mapBuildingId)
  if (!p) {
    ElMessage.warning('找不到这个落位，请刷新后再试')
    return
  }
  await restorePlacement(p)
}

// ---------- 逐格：变废墟 / 恢复原状（§12.3，被建筑占用的格子只能走这两条） ----------

/** 撤销不掉的操作统一先二次确认；顺带提示会丢弃未保存的地图改动（逐格操作后要重拉真值）。 */
async function confirmCellOp(title: string, message: string): Promise<boolean> {
  const pendingTip =
    pendingCount.value > 0
      ? `\n\n当前还有 ${pendingCount.value} 个未保存的地图格子改动：逐格操作后会重新拉取格子与落位，这些改动会被丢弃。`
      : ''
  try {
    await ElMessageBox.confirm(`${message}${pendingTip}`, title, { type: 'warning' })
    return true
  } catch {
    return false
  }
}

/**
 * 逐格变废墟：`cellType = RUINS`，其余属性不动、**落位状态不变**（§12.3）。
 * 成功后同时重拉格子与落位（画布与表格共用同一份真值）。
 */
async function onCanvasRuin(payload: { mapBuildingId: string; rowNo: number; colNo: number }): Promise<void> {
  const ok = await confirmCellOp(
    '变成废墟',
    `确认把 (${payload.rowNo}, ${payload.colNo}) 这一格变成废墟（RUINS）？这一步会改地图上的建筑格，不能撤销。`
  )
  if (!ok) {
    return
  }
  acting.value = true
  try {
    const updated = await placementApi.ruinCell(props.mapId, payload.mapBuildingId, payload.rowNo, payload.colNo)
    ElMessage.success(
      `已把 (${payload.rowNo}, ${payload.colNo}) 变成废墟（RUINS）；逐格操作不改落位状态，` +
        `当前仍是「${dict.label('MAP_BUILDING_STATUS', updated.status)}」`
    )
    await Promise.all([loadCells(), loadPlacements()])
  } catch (e) {
    // 地图不是我的 → 40407；落位不在本图 → 40409；坐标不属于该落位 → 40003
    ElMessage.error(e instanceof ApiError ? `${e.message}（错误码 ${e.code}）` : '变成废墟失败，请稍后再试')
  } finally {
    acting.value = false
  }
}

/**
 * 逐格恢复原状：从建筑模板同局部坐标抄回（§12.3）。
 * 「已摧毁」的落位**只有全部格子都恢复**才回到「完好」——部分恢复仍是「已摧毁」，
 * 所以这里用响应里的 `cells` 直接算还剩几格废墟，把中间态说清楚。
 */
async function onCanvasRestore(payload: { mapBuildingId: string; rowNo: number; colNo: number }): Promise<void> {
  const ok = await confirmCellOp(
    '恢复原状',
    `确认把 (${payload.rowNo}, ${payload.colNo}) 恢复成建筑模板里的原状？` +
      '（cellType / passable / moveCost / effectDesc / isEntrance 都会按模板抄回）这一步不能撤销。'
  )
  if (!ok) {
    return
  }
  acting.value = true
  try {
    const updated = await placementApi.restoreCell(props.mapId, payload.mapBuildingId, payload.rowNo, payload.colNo)
    const ruinsLeft = (updated.cells ?? []).filter((c) => c.cellType === 'RUINS').length
    if (updated.status === 'DESTROYED' && ruinsLeft > 0) {
      ElMessage.success(
        `已恢复 (${payload.rowNo}, ${payload.colNo})；这栋还有 ${ruinsLeft} 格是废墟，落位状态仍是「已摧毁」` +
          '（全部格子都恢复后才会回到「完好」）'
      )
    } else {
      ElMessage.success(
        `已恢复 (${payload.rowNo}, ${payload.colNo})；落位状态：${dict.label('MAP_BUILDING_STATUS', updated.status)}`
      )
    }
    await Promise.all([loadCells(), loadPlacements()])
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? `${e.message}（错误码 ${e.code}）` : '恢复原状失败，请稍后再试')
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

/**
 * 删除地图（批次 158）：物理删除 + 自动清理级联（用户 2026-12-08 拍板）。
 * 后端一次事务内删掉：格子 / 落位建筑与物化格 / 格增减益挂靠 / 战役探索记忆；图上角色位置行改「离场」。
 * 成功后就地回列表页——那张图已经不存在，留在详情页只会读出一片 40407。
 */
async function deleteMap(): Promise<void> {
  const m = map.value
  if (!m) {
    return
  }
  try {
    await ElMessageBox.confirm(
      `确定删除地图「${m.mapName}」吗？\n\n删除后不可恢复：\n• 这张图的全部格子（${rowCountSafe.value} × ${colCountSafe.value}）会删除；\n• 图上的落位建筑、格增减益挂靠、战役探索记忆会一并删除；\n• 图上的角色会自动离场（位置行保留为历史）。\n\n删除后该章节可以重新建图。`,
      '删除地图',
      { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  deleting.value = true
  try {
    await mapApi.delete(props.mapId)
    ElMessage.success('地图已删除；该章节可以重新建图')
    await router.push('/maps')
  } catch (e) {
    ElMessage.error(
      e instanceof ApiError ? `${e.message}（错误码 ${e.code}）` : '删除地图失败，请稍后再试'
    )
  } finally {
    deleting.value = false
  }
}

onMounted(() => {
  void load()
  // ：进入编辑时读一次「格类型体力」，供画布落笔自动带入 move_cost
  void loadCellTypeCosts()
  // （批次 74 / D94）：我名下 NPC 下拉（读不到不阻断地图编辑）
  void loadMyNpcs()
})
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
            <el-button :loading="loading" @click="refreshAll">刷新全部</el-button>
          <!--
            批次 158：删除地图（用户口径「地图编辑中允许删除地图」；物理删除 + 自动清理级联）。
            这是唯一一个不可恢复的地图动作，所以二次确认里把「会删什么 / 角色会怎样」写清楚。
          -->
          <el-button type="danger" plain :loading="deleting" data-testid="map-delete" @click="deleteMap">
            删除地图
          </el-button>
          </div>
        </div>
      </template>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />
      <el-empty v-else-if="!map && !loading" description="没有读到地图（不存在，或这张图不是你的 → 40407）" />

      <el-collapse v-else-if="map" v-model="metaOpen" class="meta-collapse">
        <el-collapse-item name="meta">
          <template #title>
            <span class="collapse-title">
              地图属性（名称 / 类型 / 效果）
              <el-text size="small" type="info">
                尺寸 {{ rowCountSafe }} × {{ colCountSafe }} 不可改（后端改地图的入参里没有尺寸字段）
              </el-text>
            </span>
          </template>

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
              <el-input :model-value="`${rowCountSafe} × ${colCountSafe}`" disabled class="w180" />
              <el-text size="small" type="info" class="tip">要改尺寸就另建一张图</el-text>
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
        </el-collapse-item>
      </el-collapse>
    </el-card>

    <el-card v-if="map">
      <template #header>
        <div class="head">
          <span>
            图形化格子编辑（{{ use3d ? '3D 立体' : '2D 平面（无 WebGL2 降级）' }}主编辑面）
            <el-text size="small" type="info">
              {{ rowCountSafe }} × {{ colCountSafe }} = {{ rowCountSafe * colCountSafe }} 格
            </el-text>
            <el-tag size="small" :type="use3d ? 'success' : 'info'" data-testid="map-editor-mode">
              {{ use3d ? '3D 立体' : '2D 降级' }}
            </el-tag>
          </span>
          <div class="pending-panel">
            <el-tag :type="pendingCount > 0 ? 'warning' : 'info'" size="small" effect="dark">
              待保存改动 {{ pendingCount }} 格
            </el-tag>
            <el-button
              type="primary"
              size="small"
              :disabled="pendingCount === 0"
              :loading="savingCells"
              data-testid="map-cells-save"
              @click="saveCells"
            >
              保存改动（{{ pendingCount }} 格）
            </el-button>
            <el-button size="small" :disabled="pendingCount === 0" @click="revertPending">撤销改动</el-button>
          </div>
        </div>
      </template>

      <div class="editor-toolbar">
        <el-radio-group v-model="view" size="small">
          <el-radio-button value="canvas">图形画布</el-radio-button>
          <el-radio-button value="table">表格视图（按字段）</el-radio-button>
        </el-radio-group>

        <template v-if="view === 'canvas'">
          <el-select
            v-model="placeBuildingId"
            size="small"
            class="w260"
            clearable
            :loading="loadingShape"
            placeholder="选建筑 → 点画布定左上角"
            @change="onPlaceBuildingChange"
          >
            <el-option
              v-for="b in myBuildings"
              :key="b.buildingId"
              :label="`${b.buildingName}（${dict.label('ENABLE_STATUS', b.status)}）`"
              :value="b.buildingId"
              :disabled="b.status !== 'ENABLED'"
            />
          </el-select>
          <el-text v-if="placeShape" size="small" type="info">
            已载入形状：{{ placeShape.label }}（{{ placeShape.cells.length }} 格）
          </el-text>
          <el-text v-else size="small" type="info">还没有载入建筑形状</el-text>
          <el-button size="small" @click="openPlace">用坐标落位</el-button>

          <!--
            （批次 74 / D94）地图编辑里放 / 移 NPC：写口是既有位置端点，判定全在服务端。
            下拉选 NPC → 自动切「放 NPC」工具 → 点画布放位 / 移动；「离场」给二次确认。
          -->
          <el-select
            v-model="npcCharacterId"
            size="small"
            class="w260"
            clearable
            filterable
            data-testid="map-npc-select"
            placeholder="选 NPC / 固定物建筑 → 点画布放位 / 移动"
            @change="onNpcCharacterChange"
          >
            <!--
              （D164 / 契约 §134）：固定物建筑也在这条动线上——它是场景物件，
              在地图层面直接摆放最自然；候选来自「我的 NPC 列表」，已含这类卡。
            -->
            <el-option
              v-for="c in myNpcs"
              :key="c.characterId"
              :label="`${c.characterName}（${dict.label('ENABLE_STATUS', c.status)}${c.characterKind === 'FIXED_BUILDING' ? ' · 固定物建筑' : ''}）`"
              :value="c.characterId"
            />
          </el-select>
          <el-text v-if="npcCharacterId" size="small" type="info" data-testid="map-npc-onmap">
            {{ npcOnMapText }}
          </el-text>
          <el-button
            v-if="npcCharacterId"
            size="small"
            :loading="acting"
            data-testid="map-npc-leave"
            @click="leaveNpc"
          >
            离场
          </el-button>
        </template>

        <!--
          批次 71（契约 §70.6 / §70.10）：格子增减益入口。
          为什么是「工具栏按钮 + 弹窗里的坐标输入」而不是往画布浮层里塞：画布组件是批次 3 冻结的
          既有资产，本批不改它——所以「选中格子」这条动线由**表格视图点行**与**画布上选中落位**
          自动带入目标格（见 `onTableRowClick` / `onSelectPlacement`），弹窗里也能直接改坐标。
        -->
        <div class="cell-buff-tools">
          <el-button size="small" type="warning" plain data-testid="cell-buff-open" @click="openCellBuffDialog">
            增减益（{{ buffCellLabel }}）
          </el-button>
          <el-text size="small" type="info">
            先在画布选中落位、或到表格视图点一行，目标格会跟着变；弹窗里也能直接填行列
          </el-text>
        </div>

        <el-text size="small" type="info" class="tip">
          只提交改动过的格子：PUT /cells 的口径是「null / 不传 = 这一项不改」。被建筑占用（完好 / 已摧毁）的格子普通编辑改不了，
          只能逐格「变成废墟 / 恢复原状」（后端 40908；已撤下的不算占用）
        </el-text>
        <el-text size="small" type="info" class="tip" data-testid="map-editor-cost-hint">
          消耗不再手工填：落笔 / 矩形填充 / 表格改类型时，按「基础数据维护 → 格类型体力」自动带入 move_cost
          （未加载到映射按 1 兜底）
        </el-text>
        <el-text v-if="cellTypeCostsNote" size="small" type="warning" class="tip" data-testid="map-editor-cost-note">
          {{ cellTypeCostsNote }}
        </el-text>
      </div>

      <!-- 画布始终挂载（v-show）：切到表格视图再切回来不该丢掉待保存集合 -->
      <div v-show="view === 'canvas'">
        <!--
          批次 158：默认 3D 立体编辑器；无 WebGL2 时降级回 2D。两套组件接口完全相同，
          props / 事件 / ref 方法（setTool / select / clearPending / paintCell）都一致。
        -->
        <MapCanvasEditor3D
          v-if="use3d"
          ref="canvasRef"
          :cells="cells"
          :placements="visiblePlacements"
          :row-count="rowCountSafe"
          :col-count="colCountSafe"
          :place-shape="placeShape"
          :selection-blocked="selectionBlocked"
          :restoring-all="restoringAll"
          :cell-type-costs="cellTypeCosts"
          :characters="mapCharacters"
          @update:pending="onPending"
          @place="onCanvasPlace"
          @destroy="onCanvasDestroy"
          @remove="onCanvasRemove"
          @ruin="onCanvasRuin"
          @restore="onCanvasRestore"
          @restore-all="onCanvasRestoreAll"
          @select="onSelectPlacement"
          @npc-cell="onCanvasNpcCell"
          @npc-remove="onCanvasNpcRemove"
        />
        <MapCanvasEditor
          v-else
          ref="canvasRef"
          :cells="cells"
          :placements="visiblePlacements"
          :row-count="rowCountSafe"
          :col-count="colCountSafe"
          :place-shape="placeShape"
          :selection-blocked="selectionBlocked"
          :restoring-all="restoringAll"
          :cell-type-costs="cellTypeCosts"
          :characters="mapCharacters"
          @update:pending="onPending"
          @place="onCanvasPlace"
          @destroy="onCanvasDestroy"
          @remove="onCanvasRemove"
          @ruin="onCanvasRuin"
          @restore="onCanvasRestore"
          @restore-all="onCanvasRestoreAll"
          @select="onSelectPlacement"
          @npc-cell="onCanvasNpcCell"
        />
      </div>

      <div v-if="view === 'table'">
        <el-alert
          type="info"
          :closable="false"
          class="alert"
          title="表格视图与画布共用同一个「待保存改动」集合：这里能按字段微调（包括画布笔刷画不到的「格子说明」），保存与 diff 口径完全一致；大图请用画布。被建筑占用的格子在表格里禁编辑（只能走画布上的「变成废墟 / 恢复原状」，后端会整批 40908）。「消耗」列已改为只读：改「格子类型」时按「基础数据维护 → 格类型体力」自动带入 move_cost。"
        />
        <el-table :data="pagedRows" border size="small" max-height="520" @row-click="onTableRowClick">
          <el-table-column prop="rowNo" label="行" width="70" />
          <el-table-column prop="colNo" label="列" width="70" />
          <el-table-column label="格子类型" width="210">
            <template #default="{ row, $index }">
              <el-select
                v-model="row.cellType"
                size="small"
                :disabled="row.occupied"
                @change="onCellEdit(pagedRows[$index])"
              >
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
              <el-select
                v-model="row.passable"
                size="small"
                :disabled="row.occupied"
                @change="onCellEdit(pagedRows[$index])"
              >
                <el-option v-for="opt in passableOptions" :key="opt.value" :label="opt.label" :value="opt.value" />
              </el-select>
            </template>
          </el-table-column>
          <el-table-column label="消耗" width="120">
            <template #default="{ row }">
              <!--
                批次 61（契约 §62.1 第 4 条）：消耗不再是手工输入 —— 改类型时按「格类型体力」自动带入，
                这里只读展示（与画布格子上画的数字同源：都是 moveCost）。
              -->
              <el-tooltip
                content="消耗由「基础数据维护 → 格类型体力」按类型自动带入（只读）；要改请去基础数据页"
              >
                <span class="move-cost-readonly" data-testid="map-cell-move-cost">{{ row.moveCost ?? '—' }}</span>
              </el-tooltip>
            </template>
          </el-table-column>
          <el-table-column label="说明" min-width="220">
            <template #default="{ row, $index }">
              <el-input
                v-model="row.effectDesc"
                size="small"
                placeholder="可留空"
                :disabled="row.occupied"
                @change="onCellEdit(pagedRows[$index])"
              />
            </template>
          </el-table-column>
          <el-table-column label="改动 / 占用" width="150">
            <template #default="{ row }">
              <el-tooltip
                v-if="row.occupied"
                content="这一格被生效落位（完好 / 已摧毁）占用：普通编辑改不了，只能逐格变废墟 / 恢复原状（后端 40908）"
              >
                <span><el-tag size="small" type="warning">建筑占用</el-tag></span>
              </el-tooltip>
              <el-tag v-else-if="row.pending" size="small" type="danger">待保存</el-tag>
              <span v-else>已保存</span>
            </template>
          </el-table-column>
          <template #empty>
            <el-empty description="这张图没有格子（建图时应当一次性生成 n×m 个）" :image-size="60" />
          </template>
        </el-table>
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="pageSize"
          :total="tableRows.length"
          :page-sizes="[20, 50, 100, 200]"
          layout="total, sizes, prev, pager, next, jumper"
          class="pager"
          @size-change="onSizeChange"
        />
      </div>
    </el-card>

    <el-card v-if="map">
      <template #header>
        <div class="head">
          <span>
            建筑落位
            <el-text size="small" type="info">{{ placementSummary }}</el-text>
          </span>
          <div class="placement-tools">
            <el-switch
              v-model="showRemoved"
              size="small"
              active-text="显示已撤下（历史）"
              @change="onShowRemovedChange"
            />
            <el-button type="primary" @click="openPlace">落位一个建筑</el-button>
          </div>
        </div>
      </template>

      <el-alert
        type="info"
        :closable="false"
        class="alert"
        title="落位只传「建筑 + 左上角坐标」；越界 40004、与完好落位重叠 40905、建筑已停用 40902。摧毁后格子的 cellType 变 RUINS（字典显示为「废墟」）——废墟仍在图上、仍占格子，所以列表照旧显示；「已撤下（REMOVED）」只是状态变化、不是删除：数据一行都没少，只是它已让位、对地图零影响，所以默认不列出、画布也不画覆盖层，需要时用上面的开关查看。撤下对「完好」和「已成废墟」都能用（撤下 = 让位），只有「已撤下」不能重复撤。"
      />

      <el-table v-loading="acting" :data="visiblePlacements" border :row-class-name="rowClassName">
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
        <el-table-column label="建筑" min-width="200">
          <template #default="{ row }">
            <el-tooltip :disabled="!row.buildingDesc" :content="row.buildingDesc ?? ''">
              <span>{{ placementBuildingLabel(row) }}</span>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag size="small" data-testid="map-row-status" :style="dictTagStyle('MAP_BUILDING_STATUS', row.status)">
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
        <el-table-column label="操作" width="380" fixed="right">
          <template #default="{ $index }">
            <el-button link type="primary" @click="focusPlacement(visiblePlacements[$index])">选中</el-button>
            <el-tooltip
              :disabled="!destroyBlockedReason(visiblePlacements[$index])"
              :content="destroyBlockedReason(visiblePlacements[$index])"
            >
              <span>
                <el-button
                  size="small"
                  type="danger"
                  :disabled="destroyBlockedReason(visiblePlacements[$index]) !== ''"
                  @click="destroyPlacement(visiblePlacements[$index])"
                >
                  摧毁
                </el-button>
              </span>
            </el-tooltip>
            <el-tooltip
              :disabled="!removeBlockedReason(visiblePlacements[$index])"
              :content="removeBlockedReason(visiblePlacements[$index])"
            >
              <span>
                <el-button
                  size="small"
                  :disabled="removeBlockedReason(visiblePlacements[$index]) !== ''"
                  @click="removePlacement(visiblePlacements[$index])"
                >
                  撤下
                </el-button>
              </span>
            </el-tooltip>
            <!-- 批次 23 · D33：整栋复原只对「已摧毁」的落位出现（完好 / 已撤下不给这个动作） -->
            <el-tooltip
              v-if="visiblePlacements[$index].status === 'DESTROYED'"
              :disabled="!restoringAll"
              content="正在整体复原，请稍候…"
            >
              <span>
                <el-button
                  size="small"
                  type="success"
                  :loading="restoringAll"
                  :disabled="restoringAll"
                  data-testid="map-row-restore-all"
                  @click="restorePlacement(visiblePlacements[$index])"
                >
                  整体复原
                </el-button>
              </span>
            </el-tooltip>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty
            :description="
              removedCount > 0
                ? `没有生效中的落位（另有 ${removedCount} 个已撤下，打开「显示已撤下（历史）」可见）`
                : '这张图上还没有落位建筑'
            "
          />
        </template>
      </el-table>
    </el-card>

    <el-dialog v-model="placeDialogVisible" title="用坐标落位一个建筑" width="560px">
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
        title="只传建筑与左上角坐标——格子（含出入口、绝对坐标）全部由服务端从建筑模板物化；此后与模板脱钩。形状放不下会越界（40004），压到完好的落位会重叠（40905）。图形化摆放请用「图形画布」里的「摆放建筑」工具。"
      />

      <template #footer>
        <el-button @click="placeDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="placing" @click="submitPlace">落位</el-button>
      </template>
    </el-dialog>

    <!--
      批次 71（契约 §70.6 / §70.10）：格子增减益挂靠弹窗。
      两段 = 「这一格已有的挂靠（可取消）」+「添加一条（增减益下拉 + 持续回合）」。

      口径提示（写在弹窗里，别只在文档里）：这里挂的是**模板**，战役里的实例行由物化产生——
      所以改动**只对之后新建的战役、以及之后才开放的章节**生效（§28 R8）。
    -->
    <el-dialog
      v-model="cellBuffDialogVisible"
      :title="`格子增减益 · ${buffCellLabel}`"
      width="720px"
      data-testid="cell-buff-dialog"
    >
      <el-alert
        v-if="cellBuffError"
        :title="cellBuffError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="cell-buff-error"
      />

      <el-alert
        type="info"
        :closable="false"
        class="alert"
        title="这是地图上的**模板挂靠**：战役里的实例行由「章节开放时物化」产生，所以这里的改动只对之后新建的战役、以及之后才开放的章节生效（§28 R8）。挂靠要过同组闸：增减益创建者与地图归属方不同组会回 40311（§28 R5）。"
      />

      <div class="cell-buff-head">
        <span>该格已有挂靠（{{ buffCellRows.length }}）</span>
        <el-button size="small" :loading="cellBuffsLoading" data-testid="cell-buff-refresh" @click="loadCellBuffs">
          刷新
        </el-button>
      </div>

      <el-table
        v-if="buffCellRows.length > 0"
        :data="buffCellRows"
        border
        size="small"
        data-testid="cell-buff-table"
      >
        <el-table-column label="增减益" min-width="180">
          <template #default="{ row }">
            <span data-testid="cell-buff-row">{{ row.buffName ?? row.buffId }}</span>
          </template>
        </el-table-column>
        <el-table-column label="类别" width="90">
          <template #default="{ row }">{{ categoryLabelOf(row.buffCategory) }}</template>
        </el-table-column>
        <el-table-column label="持续回合" width="100">
          <template #default="{ row }">
            <span data-testid="cell-buff-duration-cell">{{ roundsTextOf(row.durationRounds) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="定义状态" width="100">
          <template #default="{ row }">
            <el-tag size="small" :type="statusTagOf(row.buffStatus)">
              {{ statusCodeLabel(row.buffStatus ?? '') || '—' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="110" fixed="right">
          <template #default="{ row }">
            <el-button link type="danger" data-testid="cell-buff-remove" @click="removeCellBuff(row)">
              取消挂靠
            </el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="这一格还没有挂任何增减益" :image-size="50" />
        </template>
      </el-table>
      <el-empty v-else description="这一格还没有挂任何增减益" :image-size="50" />

      <el-divider content-position="left">添加一条挂靠</el-divider>

      <el-form label-width="110px">
        <el-form-item label="目标格">
          <el-input-number
            v-model="buffCell.rowNo"
            :min="0"
            :max="Math.max(0, rowCountSafe - 1)"
            :step="1"
            :precision="0"
            controls-position="right"
            class="w110"
            data-testid="cell-buff-cell-row"
          />
          <el-input-number
            v-model="buffCell.colNo"
            :min="0"
            :max="Math.max(0, colCountSafe - 1)"
            :step="1"
            :precision="0"
            controls-position="right"
            class="w110"
            data-testid="cell-buff-cell-col"
          />
          <el-text size="small" type="info" class="tip">
            {{ buffCellLabel }}（0 起，与画布 / 表格同一套坐标）；改这里 = 换一格操作
          </el-text>
        </el-form-item>
        <el-form-item label="增减益">
          <el-select
            v-model="cellBuffForm.buffId"
            filterable
            class="w420"
            placeholder="选一个启用中的增减益"
            data-testid="cell-buff-select"
          >
            <el-option
              v-for="b in buffOptions"
              :key="b.buffId"
              :label="`${b.buffName}（${categoryLabelOf(b.buffCategory)} · 默认 ${b.durationRounds} 回合）`"
              :value="b.buffId"
            />
          </el-select>
          <el-text v-if="!buffOptions.length" size="small" type="warning" class="tip">
            没有可选增减益：可能一个都没建，或它们都被停用了（停用的不能新挂靠，§70.4 第 6 条）
          </el-text>
        </el-form-item>
        <el-form-item label="持续回合">
          <el-input-number
            v-model="cellBuffForm.durationRounds"
            :min="1"
            :max="99"
            :step="1"
            :precision="0"
            placeholder="空 = 用定义默认值"
            data-testid="cell-buff-duration"
          />
          <el-text size="small" type="info" class="tip">
            留空 = 取增减益定义上的默认值（§70.6「durationRounds 缺省 → 取 T_BUFF.duration_rounds」）
          </el-text>
        </el-form-item>
      </el-form>

      <el-text size="small" type="info" class="block-note">
        同一格同一增减益只有一份：重复添加 = **刷新持续回合**、不新增行（§28 R4）。
        取消挂靠是**物理删除模板行**，对不存在的挂靠幂等成功（重复点不会报错）。
      </el-text>

      <template #footer>
        <el-button @click="cellBuffDialogVisible = false">关闭</el-button>
        <el-button
          type="primary"
          :loading="cellBuffSaving"
          data-testid="cell-buff-save"
          @click="addCellBuff"
        >
          挂上去
        </el-button>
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
.pending-panel {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.placement-tools {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.editor-toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}
.meta-collapse {
  border-top: none;
}
.collapse-title {
  display: inline-flex;
  align-items: center;
  gap: 10px;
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
.w110 {
  width: 110px;
}
.w420 {
  width: 420px;
}
.cell-buff-tools {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.cell-buff-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
  font-weight: 600;
}
.block-note {
  display: block;
  margin-top: 8px;
}
.w180 {
  width: 180px;
}
/* ：表格「消耗」列改为只读展示（值 = moveCost，由格类型自动带入） */
.move-cost-readonly {
  font-size: 12px;
  color: var(--el-text-color-regular);
}
.w240 {
  width: 240px;
}
.w260 {
  width: 260px;
}
.w360 {
  width: 360px;
}
.w520 {
  width: 520px;
}
:deep(.row-selected) td {
  background: var(--el-color-primary-light-9) !important;
}
</style>
