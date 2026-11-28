<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { dict } from '../../stores/dict'
import { DEFAULT_PASSABLE, entranceIssuesOf, shortReason } from './shapeRules'
import type { ShapeIssue } from './shapeRules'
import type { CellSpec } from '../../api/types'

/**
 * 建筑形状编辑器（**点格子式**）。
 *
 * `v-model` 直接绑 `CellSpec[]`（局部坐标从 0 起）——「没有被点亮的格子」= 不在数组里，
 * 不是「类型为空」。口径与后端 `BuildingService.assertShapeValid` 对齐：
 * 形状非空、坐标非负不重复、**至少一个出入口**（否则 40002）。
 *
 * （契约 §13.1）再加三条出入口规则，**本地实时报警**（规则在 `./shapeRules`，
 * 与提交前的本地校验同一个函数）：每个出入口格
 * 1. **自己必须可通行**（显式 `passable=0` → 40008：门口就是你要踏上去的那一格，进不去）；
 * 2. 形状内至少有一个 `passable=1` 的 4 邻格（否则 40006：进门后进不了楼里）；
 * 3. 至少有一个 4 邻位置不在形状内（否则 40007：门口被自己的格子包住）。
 * **只读模式不报警**（详情页只展示形状）。
 *
 * 网格尺寸只决定「画布范围」：默认 4×4、输入上限 12×12；
 * 但已有形状的包围盒更大时（例如坐标表填出来的 20×20），网格会自动长大到装得下——
 * 只读展示更不能因为上限把已有格子藏起来。缩小网格不会删格子。
 */

type ShapeMode = 'paint' | 'entrance' | 'erase'

interface GridCell {
  key: string
  rowNo: number
  colNo: number
  painted: boolean
  entrance: boolean
  impassable: boolean
  /** 这个出入口格不满足 §13.1 的某条规则（网格上要标出来）。 */
  bad: boolean
  style: Record<string, string>
  title: string
}

/**
 * 与后端 `BuildingService` 的缺省格同口径；`passable` 的缺省值来自 `./shapeRules`（与校验共用）。
 *
 * 批次 134 / D158：字典 `MAP_CELL_TYPE` 改成 8 码值后，缺省格 = **GRASS**（FLOOR 与 WALL 已废止）。
 */
const DEFAULT_CELL_TYPE = 'GRASS'
const DEFAULT_MOVE_COST = 1
/** 字典没给 colorValue 时的兜底（刻意不用任何字典色值）。 */
const FALLBACK_COLOR = '#e8eaed'
/** 展示上限：防止脏数据（坐标极大）把 DOM 撑爆。 */
const MAX_DISPLAY_DIM = 64

const props = withDefaults(
  defineProps<{
    modelValue: CellSpec[]
    readonly?: boolean
    maxSize?: number
  }>(),
  { readonly: false, maxSize: 12 }
)

const emit = defineEmits<{ (e: 'update:modelValue', value: CellSpec[]): void }>()

const mode = ref<ShapeMode>('paint')
const brush = reactive({
  cellType: DEFAULT_CELL_TYPE,
  passable: DEFAULT_PASSABLE as number,
  moveCost: DEFAULT_MOVE_COST as number
})
const gridRows = ref(4)
const gridCols = ref(4)
const dragging = ref(false)
const hovered = ref('')

/** 内部形状：key "r:c" → CellSpec（props 变化时重建，编辑后整体 emit 新数组）。 */
const shape = ref<Map<string, CellSpec>>(new Map())

const cellTypeItems = computed(() => dict.items('MAP_CELL_TYPE'))
const passableOptions = [
  { label: '可通行', value: 1 },
  { label: '不可通行', value: 0 }
]

function keyOf(rowNo: number, colNo: number): string {
  return `${rowNo}:${colNo}`
}

function ensureGridFits(): void {
  let maxRow = -1
  let maxCol = -1
  for (const cell of shape.value.values()) {
    if (cell.rowNo > maxRow) {
      maxRow = cell.rowNo
    }
    if (cell.colNo > maxCol) {
      maxCol = cell.colNo
    }
  }
  const wantRows = Math.min(MAX_DISPLAY_DIM, Math.max(4, maxRow + 1))
  const wantCols = Math.min(MAX_DISPLAY_DIM, Math.max(4, maxCol + 1))
  if (gridRows.value < wantRows) {
    gridRows.value = wantRows
  }
  if (gridCols.value < wantCols) {
    gridCols.value = wantCols
  }
}

function syncFromProps(list: CellSpec[] | null | undefined): void {
  const m = new Map<string, CellSpec>()
  for (const cell of list ?? []) {
    if (!cell) {
      continue
    }
    m.set(keyOf(cell.rowNo, cell.colNo), { ...cell })
  }
  shape.value = m
  ensureGridFits()
}

watch(
  () => props.modelValue,
  (list) => syncFromProps(list),
  { immediate: true, deep: true }
)

const cellCount = computed(() => shape.value.size)
const entranceCount = computed(() => {
  let n = 0
  for (const cell of shape.value.values()) {
    if (cell.isEntrance === 1) {
      n += 1
    }
  }
  return n
})
const bboxRows = computed(() => {
  let max = -1
  for (const cell of shape.value.values()) {
    if (cell.rowNo > max) {
      max = cell.rowNo
    }
  }
  return max + 1
})
const bboxCols = computed(() => {
  let max = -1
  for (const cell of shape.value.values()) {
    if (cell.colNo > max) {
      max = cell.colNo
    }
  }
  return max + 1
})
const clipped = computed(
  () => bboxRows.value > gridRows.value || bboxCols.value > gridCols.value
)

/**
 * 出入口的 §13.1 本地校验结果（**实时**：`shape` 一变就重算；只读模式恒为空）。
 * 规则与提交前的本地校验共用 `entranceIssuesOf`，不两处各写一份。
 */
const entranceIssues = computed<ShapeIssue[]>(() => {
  if (props.readonly) {
    return []
  }
  return entranceIssuesOf(Array.from(shape.value.values()))
})

/** key "r:c" → 这一格的问题列表（网格标红 + tooltip 用）。 */
const entranceIssueMap = computed(() => {
  const m = new Map<string, ShapeIssue[]>()
  for (const issue of entranceIssues.value) {
    const key = keyOf(issue.rowNo, issue.colNo)
    const list = m.get(key)
    if (list) {
      list.push(issue)
    } else {
      m.set(key, [issue])
    }
  }
  return m
})

function visualOf(rowNo: number, colNo: number): GridCell {
  const key = keyOf(rowNo, colNo)
  const cell = shape.value.get(key)
  const problems = entranceIssueMap.value.get(key) ?? []
  if (!cell) {
    return {
      key,
      rowNo,
      colNo,
      painted: false,
      entrance: false,
      impassable: false,
      bad: false,
      style: {},
      title: `(${rowNo}, ${colNo}) 空格`
    }
  }
  const parts = [
    `(${rowNo}, ${colNo})`,
    dict.label('MAP_CELL_TYPE', cell.cellType),
    cell.passable === 0 ? '不可通行' : '可通行',
    `消耗 ${cell.moveCost ?? DEFAULT_MOVE_COST}`
  ]
  if (cell.isEntrance === 1) {
    parts.push('出入口')
  }
  if (cell.effectDesc) {
    parts.push(cell.effectDesc)
  }
  if (problems.length > 0) {
    // tooltip 里就说清「哪一格、哪一条不满足」，不用用户去对照下面的清单
    parts.push('⚠ ' + problems.map((p) => shortReason(p.kind)).join('；'))
  }
  return {
    key,
    rowNo,
    colNo,
    painted: true,
    entrance: cell.isEntrance === 1,
    impassable: cell.passable === 0,
    bad: problems.length > 0,
    style: { backgroundColor: dict.color('MAP_CELL_TYPE', cell.cellType) ?? FALLBACK_COLOR },
    title: parts.join(' · ')
  }
}

const gridCells = computed<GridCell[]>(() => {
  const out: GridCell[] = []
  for (let r = 0; r < gridRows.value; r++) {
    for (let c = 0; c < gridCols.value; c++) {
      out.push(visualOf(r, c))
    }
  }
  return out
})

/** 单格边长（px）：用户验收里 26px 偏小、点起来费劲 → 调到 34px（12×12 上限也放得下）。 */
const CELL_PX = 34

const gridStyle = computed<Record<string, string>>(() => ({
  gridTemplateColumns: `repeat(${gridCols.value}, ${CELL_PX}px)`,
  gridTemplateRows: `repeat(${gridRows.value}, ${CELL_PX}px)`
}))

const hoveredCell = computed(() => (hovered.value ? (shape.value.get(hovered.value) ?? null) : null))

/** 提交给后端的形状：按行列排序，保证同样的形状每次产出同样的数组（便于比较/复现）。 */
function emitShape(): void {
  const list = Array.from(shape.value.values()).sort((a, b) => a.rowNo - b.rowNo || a.colNo - b.colNo)
  emit(
    'update:modelValue',
    list.map((cell) => ({
      rowNo: cell.rowNo,
      colNo: cell.colNo,
      cellType: cell.cellType ?? DEFAULT_CELL_TYPE,
      passable: cell.passable ?? DEFAULT_PASSABLE,
      moveCost: cell.moveCost ?? DEFAULT_MOVE_COST,
      effectDesc: cell.effectDesc ?? null,
      isEntrance: cell.isEntrance ?? 0
    }))
  )
}

function applyCell(rowNo: number, colNo: number): void {
  if (props.readonly) {
    return
  }
  const key = keyOf(rowNo, colNo)
  const next = new Map(shape.value)
  if (mode.value === 'erase') {
    next.delete(key)
  } else {
    const prev = next.get(key)
    next.set(key, {
      rowNo,
      colNo,
      cellType: brush.cellType,
      passable: brush.passable,
      moveCost: brush.moveCost,
      // 标出入口模式 = 画格子 + 打上出入口；画笔重画已有格子时保留它的出入口标记
      isEntrance: mode.value === 'entrance' ? 1 : prev?.isEntrance === 1 ? 1 : 0,
      effectDesc: prev?.effectDesc ?? null
    })
  }
  shape.value = next
  emitShape()
}

/**
 * 按下时的指针位置（不需要响应式，只是给 onCellEnter 判「指针到底动没动」）。
 *
 * 缺陷修复（task-10 reopen）：原来只看 `dragging` 就画下一格，于是
 * 「没有出入口」报警消失导致网格上移时，指针底下换成另一格 → 触发 mouseenter →
 * 被当成拖动，一次单击画了 2 格（实测 (0,2) 之外又多出 (2,2)）。
 */
let pressX = 0
let pressY = 0

function onCellDown(rowNo: number, colNo: number, ev: MouseEvent): void {
  if (props.readonly || ev.button !== 0) {
    return
  }
  dragging.value = true
  pressX = ev.clientX
  pressY = ev.clientY
  applyCell(rowNo, colNo)
}

/**
 * 只有「真的按住左键拖过」才画下一格，两道闸：
 * 1) `ev.buttons === 1`：没按住左键的 mouseenter（纯悬停）不画；
 * 2) **指针相对按下点移动过 ≥1px**：布局变化引发的 mouseenter 带的是**没动过的**指针坐标，
 *    这一闸把它挡掉——它不依赖「网格位置不变」这种易碎前提。
 */
function onCellEnter(rowNo: number, colNo: number, ev: MouseEvent): void {
  hovered.value = keyOf(rowNo, colNo)
  if (!dragging.value || props.readonly) {
    return
  }
  if (ev.buttons !== 1) {
    return
  }
  const dx = ev.clientX - pressX
  const dy = ev.clientY - pressY
  if (dx * dx + dy * dy < 1) {
    return
  }
  applyCell(rowNo, colNo)
}

function onGridChange(): void {
  ensureGridFits()
}

function onWindowMouseUp(): void {
  dragging.value = false
}

onMounted(() => {
  void dict.load()
  window.addEventListener('mouseup', onWindowMouseUp)
})

onBeforeUnmount(() => {
  window.removeEventListener('mouseup', onWindowMouseUp)
})
</script>

<template>
  <div class="shape-editor">
    <div class="tools">
      <el-radio-group v-model="mode" size="small" :disabled="readonly">
        <el-radio-button value="paint">画格子</el-radio-button>
        <el-radio-button value="entrance">标出入口</el-radio-button>
        <el-radio-button value="erase">擦除</el-radio-button>
      </el-radio-group>

      <template v-if="!readonly && (mode === 'paint' || mode === 'entrance')">
        <el-select v-model="brush.cellType" size="small" class="w130" placeholder="格子类型">
          <el-option
            v-for="item in cellTypeItems"
            :key="item.itemCode"
            :label="item.itemLabel"
            :value="item.itemCode"
          />
        </el-select>
        <el-select v-model="brush.passable" size="small" class="w110">
          <el-option v-for="opt in passableOptions" :key="opt.value" :label="opt.label" :value="opt.value" />
        </el-select>
        <el-input-number v-model="brush.moveCost" size="small" :min="0" :max="9999" :controls="false" class="w80" />
      </template>
      <el-tag v-if="readonly" size="small" type="warning">只读</el-tag>

      <span class="spacer" />
      <el-text size="small" type="info">网格</el-text>
      <el-input-number
        v-model="gridRows"
        size="small"
        :min="1"
        :max="maxSize"
        :controls="false"
        :disabled="readonly"
        class="w70"
        @change="onGridChange"
      />
      <span class="times">×</span>
      <el-input-number
        v-model="gridCols"
        size="small"
        :min="1"
        :max="maxSize"
        :controls="false"
        :disabled="readonly"
        class="w70"
        @change="onGridChange"
      />
      <el-text size="small" type="info">默认 4×4 · 上限 {{ maxSize }}×{{ maxSize }}</el-text>
    </div>

    <div class="summary">
      <el-tag size="small" type="info">包围盒 {{ bboxRows }} × {{ bboxCols }}</el-tag>
      <el-tag size="small" type="info">格子 {{ cellCount }} 个</el-tag>
      <el-tag size="small" :type="entranceCount > 0 ? 'success' : 'danger'">出入口 {{ entranceCount }} 个</el-tag>
      <el-tag v-if="!readonly && entranceIssues.length > 0" size="small" type="danger">
        出入口规则不满足 {{ entranceIssues.length }} 条
      </el-tag>
      <el-text v-if="hoveredCell" size="small" type="info">
        悬停 ({{ hoveredCell.rowNo }}, {{ hoveredCell.colNo }}) ·
        {{ dict.label('MAP_CELL_TYPE', hoveredCell.cellType) }}
        {{ hoveredCell.isEntrance === 1 ? '· 出入口' : '' }}
      </el-text>
      <el-text v-else size="small" type="info">
        {{ readonly ? '只读：▲ 标出出入口' : '左键点 / 拖动即可画格子；▲ = 出入口' }}
      </el-text>
      <el-text v-if="clipped" size="small" type="warning">
        形状超出可视范围（最多显示 {{ MAX_DISPLAY_DIM }}×{{ MAX_DISPLAY_DIM }}）
      </el-text>
    </div>

    <!-- 固定最小高度的槽位：报警出现 / 消失都不改变网格位置（网格上移会让指针底下换成另一格）。
         onCellEnter 另加了「指针必须真的动过」的闸，这里再把诱因消掉。
         多条出入口问题时给内部滚动，避免把网格一直往下推。 -->
    <div v-if="!readonly" class="alert-slot">
      <el-alert
        v-if="entranceCount === 0"
        type="warning"
        :closable="false"
        class="alert"
        title="形状里还没有出入口：至少一个格子要标 isEntrance=1，否则后端会返回 40002（BUILDING_NEEDS_ENTRANCE）。"
      />
      <template v-else-if="entranceIssues.length > 0">
        <el-alert
          type="error"
          :closable="false"
          class="alert"
          :title="`出入口不满足规则（${entranceIssues.length} 条）：出入口自己必须可通行，4 邻里要有本建筑可通行的格子，并且至少一侧要在建筑边缘——否则后端会返回 40008 / 40006 / 40007（单格形状必然命中 40006：门口旁边要有能站的一格）。`"
        />
        <ul class="issues">
          <li v-for="issue in entranceIssues" :key="`${issue.rowNo}:${issue.colNo}:${issue.kind}`">
            {{ issue.text }}
          </li>
        </ul>
      </template>
    </div>

    <div class="grid-wrap">
      <div class="grid" :style="gridStyle">
        <div
          v-for="cell in gridCells"
          :key="cell.key"
          class="cell"
          :class="{
            painted: cell.painted,
            entrance: cell.entrance,
            impassable: cell.impassable,
            bad: cell.bad,
            readonly
          }"
          :style="cell.style"
          :title="cell.title"
          @mousedown.prevent="onCellDown(cell.rowNo, cell.colNo, $event)"
          @mouseenter="onCellEnter(cell.rowNo, cell.colNo, $event)"
        >
          <span v-if="cell.entrance" class="tri">▲</span>
          <span v-if="cell.bad" class="badge">!</span>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.shape-editor {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.tools {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.spacer {
  flex: 1 1 auto;
}
.times {
  color: var(--el-text-color-secondary);
}
.summary {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.alert {
  margin: 0;
}
.alert-slot {
  /* 单行 el-alert 的实测高度量级：留够，报警出现 / 消失都不推动网格 */
  min-height: 48px;
  /* 多条问题时给内部滚动，别把网格一路往下推 */
  max-height: 150px;
  overflow: auto;
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 6px;
}
.alert-slot .alert {
  width: 100%;
}
.issues {
  margin: 0;
  padding-left: 20px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--el-color-danger);
}
.grid-wrap {
  overflow: auto;
  max-height: 460px;
  padding: 6px;
  border: 1px solid var(--el-border-color);
  background: var(--el-fill-color-blank);
}
.grid {
  display: grid;
  gap: 1px;
  background: var(--el-border-color-light);
  width: fit-content;
}
.cell {
  position: relative;
  width: 34px;
  height: 34px;
  border: 1px dashed var(--el-border-color);
  background: var(--el-bg-color);
  box-sizing: border-box;
  cursor: pointer;
  user-select: none;
}
.cell.painted {
  border-style: solid;
  border-color: rgba(0, 0, 0, 0.18);
}
.cell.impassable {
  background-image: repeating-linear-gradient(
    45deg,
    rgba(0, 0, 0, 0.35) 0 2px,
    transparent 2px 6px
  );
}
.cell.readonly {
  cursor: default;
}
/* 不满足 §13.1 的出入口格：红色内描边 + 角标，和右侧清单一一对应 */
.cell.bad {
  box-shadow: inset 0 0 0 2px var(--el-color-danger);
}
.cell.bad .tri {
  color: var(--el-color-danger);
}
.badge {
  position: absolute;
  top: 0;
  right: 1px;
  font-size: 12px;
  font-weight: 700;
  line-height: 1;
  color: var(--el-color-danger);
}
.tri {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 15px;
  line-height: 1;
  color: #f59e0b;
  text-shadow: 0 0 2px rgba(0, 0, 0, 0.6);
}
.w70 {
  width: 70px;
}
.w80 {
  width: 80px;
}
.w110 {
  width: 110px;
}
.w130 {
  width: 130px;
}
</style>
