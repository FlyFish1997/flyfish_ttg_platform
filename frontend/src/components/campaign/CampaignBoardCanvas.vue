<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { dict } from '../../stores/dict'
import { cellImages } from '../../stores/cellImages'
import type {
  BoardCanvasBuilding,
  BoardCanvasCell,
  BoardCanvasToken,
  BoardCanvasVision,
  BoardContextTarget
} from './boardTypes'
import type { PathStep } from '../../views/campaign/boardLogic'
import { wrapSpeechBubbleText } from './speechBubbleText'
import { decodeVision } from './visionFog'
import { movePose, beatIndexAt, lerpPoint, formatMovePose, DEFAULT_STEP_MS } from './moveMotion'
import {
  FX_DASH_FRACTION,
  FX_SHAKE_CELLS,
  FX_TEXT_RISE_CELLS,
  type ActionFxPlan,
  type ActionFxSample,
  type FxCell
} from './actionFx'
import {
  advanceHover,
  displayHover,
  floatOffsetCells,
  formatTokenFx,
  labelScaleOf,
  needsAmbientFrame,
  neutralTokenFx,
  retargetHover,
  ringBreath,
  tokenPhaseOf,
  FLOAT_AMPLITUDE_CELLS,
  RING_OPACITY_MAX,
  type TokenFx
} from './tokenFx'

/**
 * 战役桌面的 **2.5D 等距 canvas**（`docs/接口契约.md` **§54.10**）。
 *
 * ## 为什么自己算投影、不引 three.js
 *
 * 用户口径（§54.1 第 6 条）是「地图 = 最新进度章节的地图；**2.5D 等距 canvas**（不引 three.js）」。
 * （批次 85 / D107 起「默认展示哪张图」改为**跟随当前回合行动者**、找不到回退当前进度章节；
 * 本组件的渲染口径不变——它只画调用方给的行列 / 格子 / 棋子，不选图。）
 * 等距投影本身只是一次线性变换，**没有相机、没有光照、没有动画**（§54.12 明确「真 3D 模型 / 动画 /
 * 相机」本批不做）——引一个 3D 库会为这点变换多背一份依赖与一套构建配置，收益为负。
 * 于是这里只用 canvas 2D 手画：菱形地面 + 抬高方块建筑 + 圆形棋子，全部换算成同一套等距坐标。
 *
 * 投影公式（**位移与命中测试共用同一份**，两处各算一套必然「看得见点不准」）：
 *
 * ```
 * 中心X = originX + (col - row) * halfW      // 向右下 / 左下各偏半格
 * 中心Y = (col + row) * halfH + halfH        // 每往前一格 +halfH
 * ```
 *
 * - 逻辑画布尺寸：`宽 = (rowCount + colCount) * halfW`、`高 = (rowCount + colCount) * halfH`
 *   （等距图的包围盒就是把两条边叠起来）；
 * - 反算（点击）：`u = (x - originX) / halfW = col - row`、`v = (y - halfH) / halfH = col + row`
 *   → `col = (u+v)/2`、`row = (v-u)/2`，取整后**再用菱形包含判定复核**（取整在边界上会错一格）。
 *
 * ## 尺寸纪律（沿用 `MapCanvasEditor` / `PositionMapCanvas` 的三层口径）
 *
 * 1. **逻辑坐标**放 `halfW/halfH`；2. **CSS 尺寸** = 逻辑尺寸 × `layoutScale`
 *    （`layoutScale = min(1, 8192/逻辑宽, 8192/逻辑高)`，单边硬上限 `MAX_CSS = 8192`）；
 * 3. **后备存储** = CSS × `backingRatio`（dpr 与像素预算双重夹取，200×200 也不打爆内存）。
 * 绘制与命中都用逻辑坐标，所以「逻辑 → 后备像素」只需一次 `setTransform`。
 *
 * ## 200×200 = 4 万格怎么不卡
 *
 * - **按可视区裁剪**：每帧只画与滚动窗口相交的菱形（外扩一格），4 万格图实际画的通常不到两千格；
 * - 同色格**批处理**（一次 `beginPath` 攒多段菱形再一次 `fill`），减少 `fillStyle` 切换；
 * - 重绘只走 `requestAnimationFrame`（`scheduleDraw`），鼠标移动 / 滚动不触发重排。
 *
 * ## 本组件是**纯展示 + 上报点击**
 *
 * 不发任何请求、不改数据：点格子 → `cell-click(rowNo, colNo)`，点棋子 → `token-click(ccId)`。
 * 「这一格能不能去」「去了发什么请求」全在页面 `CampaignWorkbenchView` 里（可达格由页面算好传进来）。
 */

/** 一格地形 / 一栋落位 / 一枚棋子的形状见 `boardTypes.ts`（`<script setup>` 不能导出类型）。 */

const props = withDefaults(
  defineProps<{
    rowCount: number
    colCount: number
    cells: BoardCanvasCell[]
    buildings?: BoardCanvasBuilding[]
    tokens?: BoardCanvasToken[]
    /** 可达格（页面按体力 + `moveCost` 算好；**这里只负责高亮**，不算规则）。 */
    reachable?: Array<{ rowNo: number; colNo: number }>
    /**
     * **作用范围**格（批次 82 / 契约 §79）：物品 / 技能释放时以释放点为中心、
     * 切比雪夫距离 ≤ 作用距离的格（**橙色**高亮）。这里只负责画，不算规则。
     */
    effectCells?: Array<{ rowNo: number; colNo: number }>
    /**
     * `reachable` 那一层的图例文字（批次 82 / 契约 §79.2）：
     * 移动模式 =「可达格」，物品 / 技能模式 =「可释放格」（同一绿色，语义随模式变）。
     */
    reachableLabel?: string
    /**
     * **本次移动的路径**（契约 §59.1 第 4 条）：页面用 `findPath` 算好后传进来。
     * 第一项是起点、最后一项是目标；这里只负责高亮 + 动画（不算规则、不发请求）。
     */
    path?: PathStep[]
    /** 需要高亮的**目标角色**（选物品 / 技能 / 对话目标时传邻格角色）。 */
    targetCharacterIds?: string[]
    /** 批次 168 第 3 条：名字常驻显示的角色集合；其余角色默认不画名字。 */
    nameVisibleIds?: string[]
    /** 请求进行中：暂时禁点（防连点重复发行动）。 */
    busy?: boolean
    /**
     * 当前渲染的是**第几章**的地图（契约 §64.2）。
     *
     * 只用于在画布上公布 `data-chapter-no`（冒烟断言"切章真的切了"用的只读标尺）；
     * 渲染逻辑不读它——换章时整份 `/board` 数据都会变。
     */
    chapterNo?: number | null
    /**
     * **视野块**（批次 148 / 契约 §140.3）：玩家视角给「当前可见 / 已探索」两张按行位掩码表；
     * 主持人 `enabled = false` → 不画迷雾。`null` / 不传（老后端）同样按「没有迷雾」降级。
     */
    vision?: BoardCanvasVision | null
  }>(),
  {
    buildings: () => [],
    tokens: () => [],
    reachable: () => [],
    effectCells: () => [],
    reachableLabel: '可达格',
    path: () => [],
    targetCharacterIds: () => [],
    nameVisibleIds: () => [],
    busy: false,
    chapterNo: null,
    vision: null
  }
)

const emit = defineEmits<{
  /** 点了某一格（绝对坐标）。调用方决定是移动、选目标还是什么都不做。 */
  cellClick: [rowNo: number, colNo: number]
  /** 点了某个棋子（`campaignCharacterId`）。 */
  tokenClick: [campaignCharacterId: string]
  /** 右键：命中棋子 / 格子（/ D80「查看详情」）。 */
  contextMenu: [target: BoardContextTarget]
}>()

// ---------- 常量 ----------

/** 字典没给色值时的兜底（刻意不用任何枚举色，免得和字典色混淆）。 */
const FALLBACK_COLOR = '#e9edf2'
/** 批次 134 / D158：字典 `MAP_CELL_TYPE` 改成 8 码值后，默认格 = GRASS（草地）。 */
const DEFAULT_CELL_TYPE = 'GRASS'
const DEFAULT_PASSABLE = 1
const DEFAULT_MOVE_COST = 1
/** canvas 单边硬上限（与 `MapCanvasEditor.CANVAS_MAX_CSS` 同值，两处别分叉）。 */
const MAX_CSS = 8192
/** 后备存储像素预算（200×200 的等距图最坏约 8M，留一倍余量）。 */
const MAX_BACKING_PIXELS = 16_777_216
/** 画布底色（等距图之外的空白；界面 chrome，不是枚举色）。 */
const CANVAS_BG = '#f4f6fa'
/** 菱形描边 / 不可通行叉 / 可达格 / 当前行动者光环（都是标记色）。 */
const GRID_COLOR = 'rgba(15, 23, 42, 0.16)'
const BLOCKED_COLOR = 'rgba(30, 41, 59, 0.55)'
const REACHABLE_FILL = 'rgba(34, 197, 94, 0.34)'
const REACHABLE_STROKE = 'rgba(22, 163, 74, 0.95)'
/** 作用范围（批次 82 / 契约 §79）：橙色——与「可释放格」的绿分开，一眼能分清「能放在哪」与「打到哪里」。 */
const EFFECT_FILL = 'rgba(249, 115, 22, 0.36)'
const EFFECT_STROKE = 'rgba(234, 88, 12, 0.95)'
/** 本次移动路径：与可达格不同色——「能走」是绿、当前这条「要走」是蓝。 */
const PATH_FILL = 'rgba(37, 99, 235, 0.42)'
const PATH_STROKE = 'rgba(29, 78, 216, 0.98)'
const CURRENT_RING = '#f59e0b'
const TARGET_RING = '#7c3aed'
const TOKEN_NPC = '#334155'
/** 固定物建筑（D164，契约 §134）：场景物件用石灰色，与人物（NPC / 玩家）一眼分开。 */
const TOKEN_BUILDING = '#78716c'
const TOKEN_PLAYER = '#2563eb'
const TOKEN_MINE = '#0ea5e9'
const TOKEN_BUSY = '#dc2626'
/** 名字底的描边色（canvas 没有 text-shadow，用描边做出白晕效果）。 */
const LABEL_HALO = 'rgba(255, 255, 255, 0.92)'
/**
 * 建筑出入口的显著标记（批次 121 / 用户反馈第 2 条）：亮青菱形 + 琥珀色光环 + 「入口」文字。
 *
 * 与 3D 画布同一套配色（3D 那边是亮青发光菱形 + 琥珀光环 + 悬浮「入口」sprite），
 * 三处颜色一起改，别只改一边。
 */
const ENTRANCE_FILL = '#22d3ee'
const ENTRANCE_STROKE = '#0e7490'
const ENTRANCE_RING_FILL = 'rgba(245, 158, 11, 0.3)'
const ENTRANCE_RING_STROKE = 'rgba(180, 83, 9, 0.95)'
const ENTRANCE_TEXT = '#0f172a'
/**
 * 头顶对话气泡（批次 147 / 契约 §139）：白底圆角矩形 + 小尾巴 + 深色文字。
 *
 * 颜色刻意与 3D 渲染器的 sprite 同一套观感（3D 那边是 canvas 贴图画的白底圆角 + 尾巴），
 * 两个渲染器要一起改，别只改一边。
 */
const BUBBLE_FILL = 'rgba(255, 255, 255, 0.96)'
const BUBBLE_STROKE = 'rgba(15, 23, 42, 0.55)'
const BUBBLE_TEXT = '#0f172a'
/**
 * 迷雾配色（批次 148 / 契约 §140.5 的三态；**批次 160 / D176 把「黑块」换成「雾」**，
 * 口径见契约 §150 / 业务规则 §91）。
 *
 * 用户 2026-12-09 原话：「将地图格用黑色遮着……不美观，也不符合『迷雾』的概念。」
 * 于是**信息量一点不变**，只把「黑块」换成「雾」：
 * - 未探索 = **不透明雾灰蓝**（仍然什么都不画：地形 / 建筑 / 角色 / 增减益都不透）；
 * - 已探索 = **半透明雾**（地形与建筑轮廓从雾里透出来，但明显隔着一层雾）；
 * - 可见 = 不画任何东西。
 *
 * 雾的质感靠**一张平铺的雾贴图**（{@link fogMistPattern}）：雾色底 + 柔和雾团 + 厚度差，
 * 与 3D 那边生成的雾贴图是同一套画法（两处色值一起改）。
 *
 * 为什么不是「每格画几个圆」：首版就是那么做的，结果每格的圆各自为政，
 * 缩到看全图时整片雾变成一片**圆点**（实测截图就是这样），完全不像雾。
 * 平铺贴图没有「格」的概念，雾团自然连成一片，缩小时也只是变淡而不是变成点。
 */
const FOG_HIDDEN_FILL = '#93a7b8'
/** 未探索格的雾边（略亮于底色：相邻两格之间看得出雾的层次，但不会读成网格）。 */
const FOG_HIDDEN_EDGE = 'rgba(232, 240, 247, 0.5)'
/** 已探索：半透明雾（保留地形与建筑轮廓，但整体「隔着雾」）。 */
const FOG_EXPLORED_FILL = 'rgba(122, 146, 168, 0.46)'
/** 雾贴图边长（像素）：平铺时一个瓦片覆盖若干格，纹理尺度与 3D 贴图一致。 */
const FOG_TEXTURE_SIZE = 256
/**
 * 雾贴图**一个瓦片覆盖多少逻辑像素**（不是格）：取 220 与格宽无关，
 * 于是放大缩小只改「雾的密度」，不会突然出现一格一格的花纹。
 */
const FOG_TILE_LOGICAL = 220
/**
 * 雾纹理的不透明度：纹理只是「厚度感」，不能盖掉底色（未探索要盖住地形、已探索要透出轮廓）。
 * 未探索与已探索用**同一张**纹理，差别由调用方的底色承担（不透明雾色 vs 半透明雾色）。
 */
const FOG_MIST_TEXTURE_ALPHA = 0.85
/** 画雾边的最小半宽：菱形只有十几像素时那圈亮边会糊成一片，干脆不画。 */
const MIN_FOG_EDGE_HALF_W = 6
/**
 * 未探索格里那层**极淡地形轮廓**的不透明度（批次 161 / 契约 §151 R2）。
 *
 * 取值理由：能看出「这块不是空的」，又读不出地形类型与建筑；
 * 再高就会变成「透出地图」，那是信息量变化，不是视觉优化。
 */
const FOG_GHOST_ALPHA = 0.34
/**
 * 幽灵地形色向雾色靠拢的比例（0 = 用地形原色，1 = 完全变成雾色）。
 *
 * **为什么必须靠拢**：首版直接叠地形原色，未探索区整片是草地 → 整片雾被染成绿色，
 * 读起来是「绿色雾」而不是「雾里的地形」。靠拢之后仍保留地形之间的明暗 / 色相差，
 * 但整体色相留在雾的冷灰蓝里，才既「像雾」又「透得出轮廓」。
 */
const FOG_GHOST_DESATURATE = 0.72
/**
 * 迷雾视觉风格的**可验证标尺值**（批次 160 / D176；契约 §150.3）。
 *
 * 公布到 data-fog-style：冒烟据此区分「这是雾」与「这是黑块」——批次 148 交付的是 black，
 * 本批起恒为 mist。改风格时这里和 3D 的 FOG_STYLE 一起改（两处必须相同）。
 */
const FOG_STYLE = 'mist'
/**
 * 气泡文本折行由共享模块 {@link wrapSpeechBubbleText} 提供（2D / 3D 两个渲染器同一规则）。
 * 用户 2026-12-03 追加要求：**不截断**，显示全文；长句按每行字数上限折行，气泡高度随行数增长。
 */
/**
 * 批次 134 / D158：菱形地面贴类型图片的**性能闸**。
 *
 * 菱形贴图必须「clip 成菱形 + drawImage」，而 clip 是**逐格**的状态操作
 * （一个 clip 只能管一次绘制，没法像纯色那样一次 `beginPath` 攒一片再 `fill`），
 * 所以它比纯色路径贵不少。两道闸把它限制在「看得清」的档位：
 * - 半宽 < {@link MIN_IMAGE_HALF_W}：菱形只有十几个像素，贴图的纹理完全是噪点，纯色更清楚；
 * - 可见格数 > {@link MAX_IMAGE_CELLS}：一屏塞满小菱形时逐格 clip 会明显拖慢滚动重绘。
 *
 * 权衡（写在这里免得以后有人「优化」掉）：纯色批填充是 O(切换次数)，
 * 贴图是 O(可见格数)，所以**只在放大到能看清纹理时才付这笔钱**；
 * 缩小看全图时退回纯色，信息量一点不少（图例仍说明「地面按地形」）。
 */
const MIN_IMAGE_HALF_W = 10
const MAX_IMAGE_CELLS = 6000

// ---------- 状态 ----------

const canvasRef = ref<HTMLCanvasElement | null>(null)
const viewportRef = ref<HTMLDivElement | null>(null)
const canvasError = ref('')
const layoutScale = ref(1)
/** 用户缩放（1 = 自动适配；按钮改它）。 */
const zoom = ref(1)
const viewW = ref(0)
const viewH = ref(0)

const rows = computed(() => Math.max(0, Math.floor(props.rowCount ?? 0)))
const cols = computed(() => Math.max(0, Math.floor(props.colCount ?? 0)))
const hasGrid = computed(() => rows.value > 0 && cols.value > 0)

/** 等距图的「总格数」（两条边相加：逻辑宽 = 总格数 × halfW）。 */
const totalSpan = computed(() => rows.value + cols.value)

/** 单边不超过 `MAX_CSS` 允许的最大 halfW（逻辑宽 = 总格数 × halfW）。 */
const halfWLimit = computed(() => {
  const span = totalSpan.value
  if (span <= 0) {
    return 4
  }
  return Math.max(4, Math.floor(MAX_CSS / span))
})

/** 自动适配：按容器宽度铺满一半多，再夹 [5, 28]。 */
const autoHalfW = computed(() => {
  const span = totalSpan.value
  if (span <= 0) {
    return 12
  }
  const available = viewW.value > 0 ? viewW.value : 960
  const byContainer = Math.floor((available * 0.92) / span)
  return Math.max(5, Math.min(28, Math.min(byContainer, halfWLimit.value)))
})

/** 实际 halfW：自动值 × 用户缩放，再夹画布上限。 */
const halfW = computed(() => {
  const scaled = Math.round(autoHalfW.value * zoom.value)
  return Math.max(4, Math.min(halfWLimit.value, Math.min(48, scaled)))
})

const halfH = computed(() => Math.max(2, Math.round(halfW.value / 2)))

/** 逻辑尺寸（等距包围盒 + 左右各留 halfW 的内边距，避免切边）。 */
const logicalWidth = computed(() => Math.max(1, totalSpan.value * halfW.value + halfW.value * 2))
const logicalHeight = computed(() => Math.max(1, totalSpan.value * halfH.value + halfH.value * 2))

/** 原点偏移：让 (0,0) 的菱形左右对称地落在画布里。 */
const originX = computed(() => (rows.value - 1) * halfW.value + halfW.value * 2)
const originY = computed(() => halfH.value * 2)

/** 建筑抬高的高度（与 halfH 成比例：图越小抬得越矮，免得盖住邻格）。 */
const elevation = computed(() => Math.max(4, Math.round(halfH.value * 1.5)))

const reachableKeys = computed(() => {
  const set = new Set<string>()
  for (const cell of props.reachable ?? []) {
    set.add(`${cell.rowNo}:${cell.colNo}`)
  }
  return set
})

/** 作用范围格（批次 82 / 契约 §79）：橙色高亮的集合，画在绿色那一层之上。 */
const effectKeys = computed(() => {
  const set = new Set<string>()
  for (const cell of props.effectCells ?? []) {
    set.add(`${cell.rowNo}:${cell.colNo}`)
  }
  return set
})

/** 本次移动路径由页面算好传入（`props.path`，含起点）；绘制时逐格高亮 + 连成折线。 */

const targetSet = computed(() => new Set(props.targetCharacterIds ?? []))

/**
 * 迷雾分类结果（批次 148 / 契约 §140.5）。
 *
 * **唯一实现**在 `visionFog.ts`：2D / 3D 两个渲染器共用同一份 `stateAt(row, col)`，
 * 避免两边折出不同的格数（`data-fog-*` 判据会先红）。
 */
const fogGrid = computed(() => decodeVision(props.vision, rows.value, cols.value))

/**
 * 所有气泡折行后的**总行数**，公布到 `data-speech-bubble-lines`（批次 147 追加）。
 *
 * 为什么值得公布：气泡画在 canvas 里，DOM 上读不到文本；而「不许截断」这条口径的证据恰好是
 * 「文本被折行而不是被砍掉」——总行数 = Σ ceil(字数 / 每行上限)，被截断时恒为 1。
 * 与既有的 `data-token-count` / `data-cell-centers` 同一个纪律：渲染几何的只读标尺。
 */
const speechBubbleLineCount = computed(() =>
  (props.tokens ?? []).reduce((sum, token) => {
    const bubbleText = (token.speechBubbleText ?? '').trim()
    return bubbleText === '' ? sum : sum + wrapSpeechBubbleText(bubbleText).length
  }, 0)
)

/**
 * 生效建筑里的**入口格数量**（批次 121；与 3D 同一口径）。
 *
 * 只用于图例显隐 + 画布上的 `data-entrance-count` 只读标尺（冒烟据此断言 2D 真画了入口），
 * 不参与任何业务判定：进出建筑仍由后端 40909 / 40910 / 40911 判。
 */
const entranceCount = computed(() => {
  let count = 0
  for (const building of props.buildings ?? []) {
    for (const cell of building.cells ?? []) {
      if (cell.isEntrance === 1) {
        count += 1
      }
    }
  }
  return count
})

/** 地形索引（4 万格也要每帧 O(1) 查；缺格按后端 `MapDefaults` 兜底）。 */
const terrainByKey = computed(() => {
  const map = new Map<string, BoardCanvasCell>()
  for (const cell of props.cells ?? []) {
    map.set(`${cell.rowNo}:${cell.colNo}`, cell)
  }
  return map
})

/**
 * 落位索引：**格子 → (落位, 是否代表格)**。
 *
 * 代表格 = 该落位里 (row, col) 字典序最小的一格：建筑名只画一次，
 * 否则一栋 3×3 的建筑会把同一个名字画 9 遍（互相叠成一团糊）。
 */
const buildingIndex = computed(() => {
  const map = new Map<string, { building: BoardCanvasBuilding; representative: boolean }>()
  for (const building of props.buildings ?? []) {
    const cells = building.cells ?? []
    let rep: { rowNo: number; colNo: number } | null = null
    for (const cell of cells) {
      if (!rep || cell.rowNo < rep.rowNo || (cell.rowNo === rep.rowNo && cell.colNo < rep.colNo)) {
        rep = { rowNo: cell.rowNo, colNo: cell.colNo }
      }
    }
    for (const cell of cells) {
      map.set(`${cell.rowNo}:${cell.colNo}`, {
        building,
        representative: !!rep && rep.rowNo === cell.rowNo && rep.colNo === cell.colNo
      })
    }
  }
  return map
})

const ariaLabel = computed(() => {
  if (!hasGrid.value) {
    return '战役桌面地图画布（没有地图数据）'
  }
  const tokenCount = (props.tokens ?? []).length
  const reachCount = reachableKeys.value.size
  const effectCount = effectKeys.value.size
  return (
    `2.5D 等距战役地图：${rows.value} 行 × ${cols.value} 列；` +
    `${tokenCount} 枚角色棋子${reachCount > 0 ? `，${reachCount} 个${props.reachableLabel}` : ''}` +
    `${effectCount > 0 ? `，${effectCount} 个作用范围格` : ''}；` +
    '点格子选择目标格，点棋子选择角色'
  )
})

// ---------- 投影（位移与命中测试共用） ----------

function centerOf(rowNo: number, colNo: number): { x: number; y: number } {
  return {
    x: originX.value + (colNo - rowNo) * halfW.value,
    y: originY.value + (colNo + rowNo) * halfH.value + halfH.value
  }
}

/** 菱形四顶点（上 / 右 / 下 / 左）。 */
function diamondPath(ctx: CanvasRenderingContext2D, cx: number, cy: number): void {
  const hw = halfW.value
  const hh = halfH.value
  ctx.moveTo(cx, cy - hh)
  ctx.lineTo(cx + hw, cy)
  ctx.lineTo(cx, cy + hh)
  ctx.lineTo(cx - hw, cy)
  ctx.closePath()
}

/** 雾贴图的缓存（模块级）：一张 256×256 的 canvas，整页共用，不随重绘重建。 */
let fogMistTile: HTMLCanvasElement | null = null
let fogMistPattern: CanvasPattern | null = null

/**
 * 生成雾贴图（批次 160 / D176；契约 §150.2）。
 *
 * 画法与 3D 的 `makeFogMistTexture` **同一套**：雾色铺底 → 几团白色径向渐变（雾团）→
 * 两团更暗的径向渐变（厚度差）。位置是**写死的**（不用随机数）：同一张图每次生成都一样，
 * 观感稳定、可复现，也便于两处对照。
 *
 * 只生成一次并缓存：`createPattern` 的结果可以直接复用，重绘时不必重新画 256×256。
 */
function ensureFogMistPattern(ctx: CanvasRenderingContext2D): CanvasPattern | null {
  if (fogMistPattern) {
    return fogMistPattern
  }
  if (!fogMistTile) {
    const size = FOG_TEXTURE_SIZE
    const canvas = document.createElement('canvas')
    canvas.width = size
    canvas.height = size
    const tile = canvas.getContext('2d')
    if (!tile) {
      return null
    }
    tile.fillStyle = FOG_HIDDEN_FILL
    tile.fillRect(0, 0, size, size)
    const lights: Array<[number, number, number, string]> = [
      [0.3, 0.28, 0.46, 'rgba(255, 255, 255, 0.5)'],
      [0.72, 0.36, 0.4, 'rgba(255, 255, 255, 0.38)'],
      [0.46, 0.74, 0.44, 'rgba(240, 248, 255, 0.34)'],
      [0.86, 0.82, 0.3, 'rgba(255, 255, 255, 0.26)']
    ]
    for (const [cx, cy, radius, color] of lights) {
      const gradient = tile.createRadialGradient(cx * size, cy * size, 0, cx * size, cy * size, radius * size)
      gradient.addColorStop(0, color)
      gradient.addColorStop(1, 'rgba(255, 255, 255, 0)')
      tile.fillStyle = gradient
      tile.fillRect(0, 0, size, size)
    }
    for (const [cx, cy, radius] of [[0.18, 0.72, 0.42], [0.62, 0.12, 0.36]] as Array<[number, number, number]>) {
      const gradient = tile.createRadialGradient(cx * size, cy * size, 0, cx * size, cy * size, radius * size)
      gradient.addColorStop(0, 'rgba(74, 94, 116, 0.26)')
      gradient.addColorStop(1, 'rgba(74, 94, 116, 0)')
      tile.fillStyle = gradient
      tile.fillRect(0, 0, size, size)
    }
    fogMistTile = canvas
  }
  fogMistPattern = ctx.createPattern(fogMistTile, 'repeat')
  return fogMistPattern
}

/**
 * 在一片雾格上铺「雾」（批次 160 / D176；契约 §150.2 / 业务规则 §91 R2）。
 *
 * 两条纪律：
 * ① **只画在雾格里**：先用整片雾格做一次 clip（所有菱形一次 union，不是逐格 clip——
 *    逐格 clip 在 6000 格时是明显卡顿），雾贴图再怎么铺也不会漏到旁边的可见格上；
 *    漏了这条，可见地形上会蒙一层白。
 * ② **贴图按逻辑坐标平铺**（不是每格一张）：于是雾团跨格连成一片，缩小时只是变淡，
 *    不会退化成「一格一个圆点」（首版就是这么退化的，实测截图可见）。
 *
 * `fillStyle` 由调用方给底色；这里只负责在底色之上叠雾纹理。
 */
function drawFogMist(ctx: CanvasRenderingContext2D, cells: Array<[number, number]>): void {
  if (cells.length === 0) {
    return
  }
  const pattern = ensureFogMistPattern(ctx)
  if (!pattern) {
    return
  }
  // 贴图按「逻辑像素」缩放：一个瓦片覆盖 FOG_TILE_LOGICAL，与格宽解耦
  const k = FOG_TILE_LOGICAL / FOG_TEXTURE_SIZE
  pattern.setTransform(new DOMMatrix([k, 0, 0, k, 0, 0]))
  ctx.save()
  ctx.beginPath()
  for (const [x, y] of cells) {
    diamondPath(ctx, x, y)
  }
  ctx.clip()
  ctx.globalAlpha = FOG_MIST_TEXTURE_ALPHA
  ctx.fillStyle = pattern
  ctx.fillRect(0, 0, logicalWidth.value, logicalHeight.value)
  ctx.restore()
}

/** 点是否在某个格子的菱形内（点击复核用）。 */
function insideDiamond(x: number, y: number, cx: number, cy: number, pad = 0): boolean {
  const hw = halfW.value + pad
  const hh = halfH.value + pad
  if (hw <= 0 || hh <= 0) {
    return false
  }
  return Math.abs(x - cx) / hw + Math.abs(y - cy) / hh <= 1
}

// ---------- 配色 ----------

/**
 * 把地形色向雾色靠拢（批次 161 / 契约 §151 R2）。
 *
 * 不做这一步的后果是实测过的：未探索区整片草地 → 整片雾被染绿，看起来像「绿色雾」。
 * 靠拢后地形之间的差异仍在（那是轮廓的来源），但整体色相留在雾的冷灰蓝里。
 */
function ghostTint(color: string): string {
  const from = parseHex(color)
  const to = parseHex(FOG_HIDDEN_FILL)
  if (!from || !to) {
    return FOG_HIDDEN_FILL
  }
  const k = FOG_GHOST_DESATURATE
  const mix = (a: number, b: number): number => Math.round(a * (1 - k) + b * k)
  return `rgb(${mix(from[0], to[0])}, ${mix(from[1], to[1])}, ${mix(from[2], to[2])})`
}

/** 解析 `#rrggbb`；解析不了返回 null（调用方走兜底色）。 */
function parseHex(color: string): [number, number, number] | null {
  const m = /^#?([0-9a-f]{6})$/i.exec(color.trim())
  if (!m) {
    return null
  }
  const n = Number.parseInt(m[1], 16)
  return [(n >> 16) & 0xff, (n >> 8) & 0xff, n & 0xff]
}

function cellColor(cellType: string): string {
  return dict.color('MAP_CELL_TYPE', cellType) ?? FALLBACK_COLOR
}

function buildingColor(status: string): string {
  return dict.color('MAP_BUILDING_STATUS', status) ?? '#64748b'
}

/** 棋子色：参战即用「不可战斗」红；我方高亮；NPC / 玩家两种基色（§54.10）。 */
function tokenColor(token: BoardCanvasToken): string {
  if (token.combatStatus === 'UNFIGHTABLE') {
    return TOKEN_BUSY
  }
  // （D164，契约 §134）：固定物建筑是场景物件，单独一色（不是人物）。
  if (token.characterKind === 'FIXED_BUILDING') {
    return TOKEN_BUILDING
  }
  if (token.characterKind === 'PLAYER') {
    return token.isMine ? TOKEN_MINE : TOKEN_PLAYER
  }
  return TOKEN_NPC
}

// ---------- 尺寸 / 后备存储 ----------

function backingRatioOf(cssW: number, cssH: number): number {
  const dpr = window.devicePixelRatio || 1
  const byArea = Math.sqrt(MAX_BACKING_PIXELS / Math.max(1, cssW * cssH))
  return Math.max(1, Math.min(dpr, byArea))
}

// ---------- 第二层动效：常驻「活着」+ 悬浮过渡 ----------

/** 最近一帧的时间戳（performance.now 口径）。 */
let frameNow = 0
/** 每个棋子的第二层动效状态（`campaignCharacterId` → 悬浮过渡 / 呼吸相位）。 */
const tokenFx = new Map<string, TokenFx>()
let hoveredTokenId: string | null = null
/** 2D 常驻动效是否在排帧（避免每帧重复排）。 */
let ambientRafId = 0

/**
 * 让 `tokenFx` 与当前棋子集合对齐：新增的棋子建中性状态（相位按 ID 确定性散开，
 * 只有当前行动者 `ambient = true`），不在集合里的删掉；`isCurrent` 变化的同步 `ambient`。
 * 悬浮态在重建 / 换章后归零（新棋子从 ×1 起步）。
 */
function syncTokenFx(): void {
  const present = new Set<string>()
  for (const token of props.tokens ?? []) {
    present.add(token.campaignCharacterId)
    const ambient = !!token.isCurrent
    const fx = tokenFx.get(token.campaignCharacterId)
    if (!fx) {
      tokenFx.set(token.campaignCharacterId, neutralTokenFx(tokenPhaseOf(token.campaignCharacterId), ambient))
    } else if (fx.ambient !== ambient) {
      tokenFx.set(token.campaignCharacterId, { ...fx, ambient })
    }
  }
  for (const id of [...tokenFx.keys()]) {
    if (!present.has(id)) {
      tokenFx.delete(id)
    }
  }
  if (hoveredTokenId && !present.has(hoveredTokenId)) {
    hoveredTokenId = null
  }
}

/** 当前行动者 / 被指着棋子的动效值（像素换算在 2D 侧做）。 */
function fxOf(token: BoardCanvasToken): TokenFx | null {
  return tokenFx.get(token.campaignCharacterId) ?? null
}

/** 当前行动者的轻浮动抬高量（像素）：0.015 格 × 一格在屏幕上的竖向投影（≈ 2×halfH）。 */
function floatPxOf(token: BoardCanvasToken): number {
  if (moveAnimation) {
    return 0
  }
  const fx = fxOf(token)
  if (!fx) {
    return 0
  }
  // 竖直方向的一格在等距投影里是 2×halfH；浮动 0.015 格 × halfW×2 与 3D 的 0.015 世界单位同量级
  const cells = floatOffsetCells(frameNow, fx.phase, fx.ambient)
  return cells / FLOAT_AMPLITUDE_CELLS * (halfW.value * 2)
}

/** 悬浮名字缩放（1 ~ 2）；名字区按它乘在字号上。 */
function labelScaleFor(token: BoardCanvasToken): number {
  const fx = fxOf(token)
  return fx ? labelScaleOf(fx) : 1
}

/** 当前行动者光环的呼吸（半径倍数 / 不透明度）；非当前行动者返回原静态值。 */
function ringBreathOf(token: BoardCanvasToken): { radiusScale: number; opacity: number } {
  const fx = fxOf(token)
  if (!token.isCurrent || !fx) {
    return { radiusScale: 1, opacity: 1 }
  }
  return ringBreath(frameNow, fx.phase)
}

/**
 * 2D 第二层动效的一帧：推进所有悬浮过渡，写只读标尺；仍需要动效时重画并再排一帧。
 * 没有常驻动效（无当前行动者）且无悬浮过渡在途时自动停（与按需重绘同纪律）。
 */
function ambientTick(): void {
  ambientRafId = 0
  frameNow = nowMs()
  for (const [id, fx] of tokenFx) {
    const next = advanceHover(fx, frameNow)
    if (next !== fx) {
      tokenFx.set(id, next)
    }
  }
  const hoverId = hoveredTokenId && tokenFx.has(hoveredTokenId) ? hoveredTokenId : null
  const actorId = (props.tokens ?? []).find((t) => t.isCurrent)?.campaignCharacterId ?? null
  const actorFx = actorId ? tokenFx.get(actorId) : null
  const breath = actorFx ? ringBreath(frameNow, actorFx.phase) : { radiusScale: 1, opacity: 0.55 }
  // 移动动画期间不叠加轻浮动（与 3D 同口径）：floatCells 公布 0，立绘由 floatPxOf 同样归 0
  const floatCells = actorFx && !moveAnimation ? floatOffsetCells(frameNow, actorFx.phase, actorFx.ambient) : 0
  const fxText = formatTokenFx({
    hoveredId: hoverId,
    hover: displayHover(tokenFx.entries(), hoverId),
    ringRadiusScale: breath.radiusScale,
    ringOpacity: breath.opacity,
    floatCells
  })
  const cv = canvasRef.value
  if (cv && cv.dataset.tokenFx !== fxText) {
    cv.dataset.tokenFx = fxText
  }
  draw()
  if (needsAmbientFrame(tokenFx.values())) {
    ambientRafId = requestAnimationFrame(ambientTick)
  }
}

/** 启动 2D 常驻动效循环（已在跑则不重复排）。 */
function ensureAmbientLoop(): void {
  if (ambientRafId !== 0) {
    return
  }
  if (!needsAmbientFrame(tokenFx.values())) {
    return
  }
  ambientRafId = requestAnimationFrame(ambientTick)
}

/** 鼠标在画布上移动：命中的棋子 → 悬浮目标（名字放大过渡 120ms）。 */
function onCanvasMouseMove(ev: MouseEvent): void {
  if (props.busy) {
    return
  }
  const point = logicalPoint(ev)
  if (!point) {
    return
  }
  const token = tokenAt(point.x, point.y)
  setHoveredToken(token ? token.campaignCharacterId : null)
}

function onCanvasMouseLeave(): void {
  setHoveredToken(null)
}

/** 悬浮目标改变：只改过渡目标；同目标反复命中不重置起点。 */
function setHoveredToken(id: string | null): void {
  frameNow = nowMs()
  syncTokenFx()
  if (id !== hoveredTokenId) {
    hoveredTokenId = id
  }
  for (const [tid, fx] of tokenFx) {
    const next = retargetHover(fx, tid === id, frameNow)
    if (next !== fx) {
      tokenFx.set(tid, next)
    }
  }
  ensureAmbientLoop()
  scheduleDraw()
}

// ---------- 绘制 ----------

let rafId = 0

function scheduleDraw(): void {
  if (rafId !== 0) {
    return
  }
  rafId = requestAnimationFrame(() => {
    rafId = 0
    draw()
  })
}

function draw(): void {
  const canvas = canvasRef.value
  const viewport = viewportRef.value
  if (!canvas || !viewport) {
    return
  }
  if (!hasGrid.value) {
    return
  }

  viewW.value = viewport.clientWidth
  viewH.value = viewport.clientHeight
  if (viewW.value <= 0 || viewH.value <= 0) {
    // 视图被 v-show 隐藏时不画（切回来由 ResizeObserver 重画）
    return
  }

  const logicalW = logicalWidth.value
  const logicalH = logicalHeight.value
  const scale = Math.min(1, MAX_CSS / logicalW, MAX_CSS / logicalH)
  layoutScale.value = scale
  const cssW = logicalW * scale
  const cssH = logicalH * scale
  const ratio = backingRatioOf(cssW, cssH)
  const backingW = Math.max(1, Math.round(cssW * ratio))
  const backingH = Math.max(1, Math.round(cssH * ratio))
  if (canvas.width !== backingW) {
    canvas.width = backingW
  }
  if (canvas.height !== backingH) {
    canvas.height = backingH
  }
  canvas.style.width = `${cssW}px`
  canvas.style.height = `${cssH}px`

  const ctx = canvas.getContext('2d')
  if (!ctx) {
    canvasError.value = '浏览器不支持 canvas 2D，无法绘制战役地图'
    return
  }
  canvasError.value = ''

  // 逻辑坐标 → 后备像素：一次 transform 后全部用逻辑坐标画
  ctx.setTransform(scale * ratio, 0, 0, scale * ratio, 0, 0)
  ctx.clearRect(0, 0, logicalW, logicalH)
  ctx.fillStyle = CANVAS_BG
  ctx.fillRect(0, 0, logicalW, logicalH)

  // 可视窗口（逻辑坐标；外扩一格，滚动时不至于先露白）
  const sl = viewport.scrollLeft / scale
  const st = viewport.scrollTop / scale
  const winX = sl - halfW.value * 2
  const winY = st - halfH.value * 2
  const winR = sl + viewW.value / scale + halfW.value * 2
  const winB = st + viewH.value / scale + halfH.value * 2

  /** 这一格的菱形是否可能出现在窗口内（用外接框判，便宜且不误杀）。 */
  const visible = (cx: number, cy: number, extra: number): boolean =>
    cx + halfW.value + extra >= winX &&
    cx - halfW.value - extra <= winR &&
    cy + halfH.value + extra >= winY &&
    cy - halfH.value - extra <= winB

  // ---- 1) 地面菱形（**图片优先、字典色兜底**；批次 134 / D158）----
  // 按**格类型**分组（图片与颜色都以码值为键）：每组先整片铺字典色（一次 beginPath 攒一片再 fill），
  // 再在性能闸放行时逐格 clip 成菱形 drawImage。顺序保证「图没到 / 无图 / 加载失败」时
  // 下面是真实的地形色——不会出现空白菱形或碎图。
  const typeGroups = new Map<
    string,
    { color: string; cells: Array<[number, number]> }
  >()
  /** 本帧真正画出来的可见格数（贴图的性能闸按它判，见 {@link MAX_IMAGE_CELLS}）。 */
  let visibleCells = 0
  const blocked: Array<[number, number]> = []
  const reachable: Array<[number, number]> = []
  const effectCells: Array<[number, number]> = []
  const costLabels: Array<[number, number, number]> = []
  // （批次 148 / 契约 §140.5）迷雾：本帧的三态分类结果 + 两张待画的蒙层格表。
  const fog = fogGrid.value
  const hiddenCells: Array<[number, number]> = []
  const exploredCells: Array<[number, number]> = []
  // （批次 161 / 契约 §151）未探索格的「幽灵地形」：按格类型分组，画完雾后再极淡地叠一层。
  const ghostGroups = new Map<string, Array<[number, number]>>()
  const terrain = terrainByKey.value
  const reachSet = reachableKeys.value
  const effectSet = effectKeys.value
  const colorCache = new Map<string, string>()

  for (let rowNo = 0; rowNo < rows.value; rowNo += 1) {
    for (let colNo = 0; colNo < cols.value; colNo += 1) {
      const { x, y } = centerOf(rowNo, colNo)
      if (!visible(x, y, elevation.value)) {
        continue
      }
      // （批次 148 / 契约 §140.5）未探索格：地形与一切标记都不画，只记进蒙层表。
      // （批次 161 / D176 追加，契约 §151）但**留一道极淡的地形轮廓**：按格类型记一份
      // 「幽灵格」，画完雾之后再用很低的透明度叠上去——玩家看得出「那边有地形」，
      // 但看不出是什么地形、有没有建筑、有没有人。
      const fogState = fog.stateAt(rowNo, colNo)
      if (fogState === 0) {
        hiddenCells.push([x, y])
        const ghostCell = terrain.get(`${rowNo}:${colNo}`)
        const ghostType = ghostCell?.cellType ?? DEFAULT_CELL_TYPE
        let ghostColor = colorCache.get(ghostType)
        if (ghostColor === undefined) {
          ghostColor = cellColor(ghostType)
          colorCache.set(ghostType, ghostColor)
        }
        const ghostGroup = ghostGroups.get(ghostType)
        if (ghostGroup) {
          ghostGroup.push([x, y])
        } else {
          ghostGroups.set(ghostType, [[x, y]])
        }
        continue
      }
      const cell = terrain.get(`${rowNo}:${colNo}`)
      const cellType = cell?.cellType ?? DEFAULT_CELL_TYPE
      const passable = cell?.passable ?? DEFAULT_PASSABLE
      const moveCost = cell?.moveCost ?? DEFAULT_MOVE_COST
      let color = colorCache.get(cellType)
      if (color === undefined) {
        color = cellColor(cellType)
        colorCache.set(cellType, color)
      }
      visibleCells += 1
      const group = typeGroups.get(cellType)
      if (group) {
        group.cells.push([x, y])
      } else {
        typeGroups.set(cellType, { color, cells: [[x, y]] })
      }
      if (fogState === 2) {
        // 只有**当前可见**的格才画通行叉 / 高亮 / 消耗数字（已探索格只留地形轮廓）。
        if (passable !== 1) {
          blocked.push([x, y])
        }
        if (reachSet.has(`${rowNo}:${colNo}`)) {
          reachable.push([x, y])
        }
        if (effectSet.has(`${rowNo}:${colNo}`)) {
          effectCells.push([x, y])
        }
        if (moveCost > 1 && halfW.value >= 12) {
          costLabels.push([x, y, moveCost])
        }
      } else {
        exploredCells.push([x, y])
      }
    }
  }

  /**
   * 贴图放行条件（两道闸的推导见 {@link MIN_IMAGE_HALF_W} / {@link MAX_IMAGE_CELLS}）。
   * 在收集循环之后判，因为要等可见格数出来。
   */
  const useTypeImages = halfW.value >= MIN_IMAGE_HALF_W && visibleCells <= MAX_IMAGE_CELLS
  const hw = halfW.value
  const hh = halfH.value

  for (const [cellType, group] of typeGroups) {
    // ① 字典色底：永远先铺满（图片只是叠在它上面的一层）
    ctx.fillStyle = group.color
    ctx.beginPath()
    for (const [x, y] of group.cells) {
      diamondPath(ctx, x, y)
    }
    ctx.fill()

    // ② 该类型有图且放行 → 逐格 clip 成菱形再 drawImage（菱形外不溢出到邻格）
    if (!useTypeImages) {
      continue
    }
    const image = cellImages.imageFor(cellType)
    if (!image) {
      continue
    }
    for (const [x, y] of group.cells) {
      ctx.save()
      ctx.beginPath()
      diamondPath(ctx, x, y)
      ctx.clip()
      // 图片按菱形的**外接框**（2hw × 2hh）铺满，clip 只保留菱形内部
      ctx.drawImage(image, x - hw, y - hh, hw * 2, hh * 2)
      ctx.restore()
    }
  }

  // ---- 1b) 未探索格：**雾**（批次 160 / D176；契约 §150 / 业务规则 §91 R1）----
  // 与批次 148 的信息量完全一致（这一格的地形 / 建筑 / 角色 / 增减益都不画），只是把
  // 「纯黑块」换成「有厚度的雾」：先铺雾色底，再逐格叠几团错位的亮雾点。
  if (hiddenCells.length > 0) {
    ctx.fillStyle = FOG_HIDDEN_FILL
    ctx.beginPath()
    for (const [x, y] of hiddenCells) {
      diamondPath(ctx, x, y)
    }
    ctx.fill()
    // 雾边：只描不填，让相邻两格之间有一点层次（否则整片未探索区是一块死板的色板）
    if (halfW.value >= MIN_FOG_EDGE_HALF_W) {
      ctx.strokeStyle = FOG_HIDDEN_EDGE
      ctx.lineWidth = 1
      ctx.beginPath()
      for (const [x, y] of hiddenCells) {
        diamondPath(ctx, x, y)
      }
      ctx.stroke()
    }
    drawFogMist(ctx, hiddenCells)
    // （批次 161 / 契约 §151 R2）极淡地形轮廓：只看得出「那边不是空的」，看不出具体内容。
    // 画在雾**之上**（雾本身仍然不透明），所以信息量只是「一点点地形暗示」，不是「透出地图」。
    ctx.save()
    ctx.globalAlpha = FOG_GHOST_ALPHA
    for (const [ghostType, cellsOfType] of ghostGroups) {
      ctx.fillStyle = ghostTint(cellColor(ghostType))
      ctx.beginPath()
      for (const [x, y] of cellsOfType) {
        diamondPath(ctx, x, y)
      }
      ctx.fill()
    }
    ctx.restore()
  }

  // ---- 2) 菱形描边（网格）：halfW 太小就省掉（会糊成一片） ----
  if (halfW.value >= 6) {
    ctx.strokeStyle = GRID_COLOR
    ctx.lineWidth = 1
    ctx.beginPath()
    for (const group of typeGroups.values()) {
      for (const [x, y] of group.cells) {
        diamondPath(ctx, x, y)
      }
    }
    ctx.stroke()
  }

  // ---- 3) 不可通行叉 ----
  if (blocked.length > 0) {
    ctx.strokeStyle = BLOCKED_COLOR
    ctx.lineWidth = Math.max(1, Math.round(halfW.value / 9))
    ctx.beginPath()
    for (const [x, y] of blocked) {
      const dx = halfW.value * 0.5
      const dy = halfH.value * 0.5
      ctx.moveTo(x - dx, y - dy)
      ctx.lineTo(x + dx, y + dy)
      ctx.moveTo(x + dx, y - dy)
      ctx.lineTo(x - dx, y + dy)
    }
    ctx.stroke()
  }

  // ---- 4) 可达格高亮（画在地面上、棋子下） ----
  if (reachable.length > 0) {
    ctx.fillStyle = REACHABLE_FILL
    ctx.beginPath()
    for (const [x, y] of reachable) {
      diamondPath(ctx, x, y)
    }
    ctx.fill()
    ctx.strokeStyle = REACHABLE_STROKE
    ctx.lineWidth = Math.max(1.5, Math.round(halfW.value / 7))
    ctx.beginPath()
    for (const [x, y] of reachable) {
      diamondPath(ctx, x, y)
    }
    ctx.stroke()
  }

  // ---- 4c) 作用范围高亮（批次 82 / 契约 §79）：橙色，画在可释放格之上 ----
  if (effectCells.length > 0) {
    ctx.fillStyle = EFFECT_FILL
    ctx.beginPath()
    for (const [x, y] of effectCells) {
      diamondPath(ctx, x, y)
    }
    ctx.fill()
    ctx.strokeStyle = EFFECT_STROKE
    ctx.lineWidth = Math.max(1.5, Math.round(halfW.value / 7))
    ctx.beginPath()
    for (const [x, y] of effectCells) {
      diamondPath(ctx, x, y)
    }
    ctx.stroke()
  }

  // ---- 4b) 本次移动路径高亮（§59.1 第 4 条）：整条路径连成一条折线 + 逐格菱形 ----
  // （批次 148）路径只画当前可见的格：超距 / 未探索的格不该透出「要走这里」。
  const pathCellList = (props.path ?? []).filter((cell) => fog.isVisible(cell.rowNo, cell.colNo))
  if (pathCellList.length > 0) {
    const pathPoints = pathCellList.map((cell) => centerOf(cell.rowNo, cell.colNo))
    // 折线：先整条描粗底，再画逐格高亮（与 3D 的蓝色格色呼应）
    if (pathPoints.length >= 2) {
      ctx.strokeStyle = PATH_STROKE
      ctx.lineWidth = Math.max(2, Math.round(halfW.value / 5))
      ctx.lineCap = 'round'
      ctx.lineJoin = 'round'
      ctx.beginPath()
      ctx.moveTo(pathPoints[0].x, pathPoints[0].y)
      for (let i = 1; i < pathPoints.length; i += 1) {
        ctx.lineTo(pathPoints[i].x, pathPoints[i].y)
      }
      ctx.stroke()
      ctx.lineCap = 'butt'
      ctx.lineJoin = 'miter'
    }
    ctx.fillStyle = PATH_FILL
    ctx.beginPath()
    for (const point of pathPoints) {
      diamondPath(ctx, point.x, point.y)
    }
    ctx.fill()
    ctx.strokeStyle = PATH_STROKE
    ctx.lineWidth = Math.max(1.5, Math.round(halfW.value / 6))
    ctx.beginPath()
    for (const point of pathPoints) {
      diamondPath(ctx, point.x, point.y)
    }
    ctx.stroke()
  }

  // ---- 5) 移动消耗数字（halfW 够大才画，免得糊住格心） ----
  if (costLabels.length > 0) {
    ctx.fillStyle = 'rgba(15, 23, 42, 0.62)'
    ctx.font = `${Math.max(9, Math.min(12, Math.round(halfW.value / 1.6)))}px sans-serif`
    ctx.textAlign = 'center'
    ctx.textBaseline = 'middle'
    for (const [x, y, cost] of costLabels) {
      ctx.fillText(String(cost), x, y + halfH.value * 0.35)
    }
  }

  // ---- 6) 建筑：抬高的方块（顶面菱形 + 左右侧壁） ----
  // 画家算法：按屏幕 y 升序画，靠前的格子后画、自然盖住靠后的
  const blocks: Array<{
    x: number
    y: number
    rowNo: number
    colNo: number
    building: BoardCanvasBuilding
    name: boolean
    entrance: boolean
    cellType: string | null
  }> = []
  for (const [key, entry] of buildingIndex.value) {
    const parts = key.split(':')
    const rowNo = Number(parts[0])
    const colNo = Number(parts[1])
    const { x, y } = centerOf(rowNo, colNo)
    if (!visible(x, y, elevation.value)) {
      continue
    }
    const cell = (entry.building.cells ?? []).find((c) => c.rowNo === rowNo && c.colNo === colNo)
    blocks.push({
      x,
      y,
      rowNo,
      colNo,
      building: entry.building,
      // 建筑名只在代表格上写一次（否则一栋 3×3 会把同一个名字画 9 遍）
      name: entry.representative,
      entrance: cell?.isEntrance === 1,
      // 2026-12-05 用户反馈：建筑格要显示它自己的**地图格类型**，不能全画成一种灰
      cellType: cell?.cellType ?? null
    })
  }
  blocks.sort((a, b) => a.y - b.y)
  for (const item of blocks) {
    // （批次 148 / 契约 §140.5）未探索格上的建筑不画；已探索格照画轮廓（随后被蒙层压暗）。
    if (fog.stateAt(item.rowNo, item.colNo) === 0) {
      continue
    }
    drawBuildingBlock(ctx, item.x, item.y, item.building, item.name, item.cellType)
    if (item.entrance) {
      drawEntranceMark(ctx, item.x, item.y - elevation.value)
    }
  }

  // ---- 6b) 已探索格：**薄雾**（批次 160 / D176；契约 §150 / 业务规则 §91 R1）----
  // 保留地形与建筑轮廓（不画角色与增减益这一条不变），把原来的「52% 黑压暗」换成半透明雾：
  // 轮廓仍在，但一眼看得出「这是记忆里的、隔着雾」。
  if (exploredCells.length > 0) {
    ctx.fillStyle = FOG_EXPLORED_FILL
    ctx.beginPath()
    for (const [x, y] of exploredCells) {
      diamondPath(ctx, x, y)
    }
    ctx.fill()
    drawFogMist(ctx, exploredCells)
  }

  // ---- 7) 棋子（按 y 升序，靠前的后画） ----
  // 批次 123：站在建筑格上的棋子按建筑顶面高度上移，别让方块把它压住（与 3D 同一口径）。
  // （批次 148 / 契约 §140.5）棋子与气泡**只在当前可见格上画**：已探索格不显示「记忆里的位置」。
  const tokens = [...(props.tokens ?? [])]
    .filter((token) => fog.isVisible(token.rowNo, token.colNo))
    .sort((a, b) => a.rowNo + a.colNo - (b.rowNo + b.colNo))
  for (const token of tokens) {
    // 移动动画中的棋子按插值坐标与姿态画（；其余棋子仍在自己的格心）
    const { x, y } = tokenCenterForDraw(token)
    if (!visible(x, y, elevation.value)) {
      continue
    }
    const lift = tokenElevationForDraw(token)
    // D184：动作反馈的前冲 / 受击抖动只偏移绘制坐标，不改棋子真值与命中
    const fxOff = tokenActionFxOffset(token)
    drawToken(ctx, token, x + fxOff.dx, y - lift + fxOff.dy, tokenMotionForDraw(token))
  }

  // ---- 8) 头顶对话气泡（批次 147 / 契约 §139）：单独一轮、按 y 排序，画在所有棋子之后 ----
  drawSpeechBubbles(ctx, tokens, visible)

  // ---- 9) D184 动作反馈表演（飘字 / 光弹 / 扩散环；只读页面层给出的采样结果） ----
  drawActionFx(ctx, visible)

  // 第二层：写只读标尺 `data-token-fx`（悬浮 / 光环呼吸 / 轻浮动）；渲染只在这里统一写一次
  publishTokenFx()

  ctx.setTransform(1, 0, 0, 1, 0, 0)
}

/**
 * 把当前第二层动效状态写进 canvas.dataset.tokenFx（只读标尺）。
 * 格式见 `tokenFx.ts#formatTokenFx`：`hoveredId,hover,ringRadiusScale,ringOpacity,floatCells`。
 */
function publishTokenFx(): void {
  const cv = canvasRef.value
  if (!cv) {
    return
  }
  const actor = (props.tokens ?? []).find((t) => t.isCurrent)
  const actorFx = actor ? tokenFx.get(actor.campaignCharacterId) : undefined
  const breath = actorFx ? ringBreath(frameNow, actorFx.phase) : { radiusScale: 1, opacity: RING_OPACITY_MAX }
  // 移动动画期间不叠加轻浮动（与 3D 同口径）
  const floatCells = actorFx && !moveAnimation ? floatOffsetCells(frameNow, actorFx.phase, actorFx.ambient) : 0
  const hovered = hoveredTokenId ? tokenFx.get(hoveredTokenId) : undefined
  const fxText = formatTokenFx({
    hoveredId: hovered ? hoveredTokenId : null,
    hover: displayHover(tokenFx.entries(), hovered ? hoveredTokenId : null),
    ringRadiusScale: breath.radiusScale,
    ringOpacity: breath.opacity,
    floatCells
  })
  if (cv.dataset.tokenFx !== fxText) {
    cv.dataset.tokenFx = fxText
  }
}

/** 一栋建筑的一格：顶面（抬高）+ 左右两块侧壁（做出体积感）。`name` = 这一格要不要写建筑名。 */
function drawBuildingBlock(
  ctx: CanvasRenderingContext2D,
  cx: number,
  cy: number,
  building: BoardCanvasBuilding,
  name: boolean,
  cellType: string | null
): void {
  const hw = halfW.value
  const hh = halfH.value
  const lift = elevation.value
  const destroyed = building.status === 'DESTROYED'
  // 建筑格按自己的地形类型取色；没有类型（历史数据）才回落到「建筑状态色」
  const base = destroyed
    ? buildingColor(building.status)
    : cellType
      ? cellColor(cellType)
      : buildingColor(building.status)
  const topY = cy - lift

  // 左 / 右侧壁（用底色压暗，模拟侧面）
  ctx.fillStyle = destroyed ? 'rgba(71, 85, 105, 0.55)' : 'rgba(51, 65, 85, 0.42)'
  ctx.beginPath()
  ctx.moveTo(cx - hw, topY)
  ctx.lineTo(cx, topY + hh)
  ctx.lineTo(cx, cy + hh)
  ctx.lineTo(cx - hw, cy)
  ctx.closePath()
  ctx.fill()
  ctx.beginPath()
  ctx.moveTo(cx + hw, topY)
  ctx.lineTo(cx, topY + hh)
  ctx.lineTo(cx, cy + hh)
  ctx.lineTo(cx + hw, cy)
  ctx.closePath()
  ctx.fill()

  // 顶面
  ctx.fillStyle = base
  ctx.globalAlpha = destroyed ? 0.55 : 0.92
  ctx.beginPath()
  ctx.moveTo(cx, topY - hh)
  ctx.lineTo(cx + hw, topY)
  ctx.lineTo(cx, topY + hh)
  ctx.lineTo(cx - hw, topY)
  ctx.closePath()
  ctx.fill()
  ctx.globalAlpha = 1
  ctx.strokeStyle = destroyed ? 'rgba(71, 85, 105, 0.9)' : 'rgba(15, 23, 42, 0.7)'
  ctx.lineWidth = Math.max(1, Math.round(hw / 12))
  if (destroyed) {
    ctx.setLineDash([Math.max(3, hw / 3), Math.max(2, hw / 4)])
  }
  ctx.stroke()
  ctx.setLineDash([])

  // 建筑名：只在**代表格**上写一次（`name` 由 `buildingIndex` 算好），且 halfW 够大才写
  if (name && halfW.value >= 16 && building.buildingName) {
    ctx.font = `${Math.max(9, Math.min(12, Math.round(hw / 1.8)))}px sans-serif`
    ctx.textAlign = 'center'
    ctx.textBaseline = 'middle'
    const label = building.buildingName
    ctx.lineWidth = 3
    ctx.strokeStyle = LABEL_HALO
    ctx.strokeText(label, cx, topY)
    ctx.fillStyle = 'rgba(15, 23, 42, 0.92)'
    ctx.fillText(label, cx, topY)
  }
}

/**
 * 出入口显著标记（批次 121 / 用户反馈第 2 条）：**琥珀色光环 + 亮青菱形 + 「入口」文字**。
 *
 * 旧实现只是一个白色小三角——在浅色地形上几乎看不见（用户实测「看不出哪里能进门」）。
 * 新版三层：① 半透明琥珀光环先把整格圈出来（远处可辨）；② 亮青菱形做实心标记
 * （与地面 / 建筑 / 可达格 / 路径四套色都不撞）；③ 每格够大（halfW ≥ 22px）才写「入口」，
 * 小图不糊。画在建筑**抬高后的顶面**上（调用方传 `cy = 格心 y - elevation`），不改变判定。
 */
function drawEntranceMark(ctx: CanvasRenderingContext2D, cx: number, cy: number): void {
  const r = Math.max(4, Math.round(halfW.value * 0.34))
  // ① 琥珀光环：菱形外扩 1.35r（先把整格圈出来）
  ctx.beginPath()
  ctx.moveTo(cx, cy - r * 1.35)
  ctx.lineTo(cx + r * 1.35, cy)
  ctx.lineTo(cx, cy + r * 1.35)
  ctx.lineTo(cx - r * 1.35, cy)
  ctx.closePath()
  ctx.fillStyle = ENTRANCE_RING_FILL
  ctx.fill()
  ctx.strokeStyle = ENTRANCE_RING_STROKE
  ctx.lineWidth = Math.max(1, Math.round(r / 6))
  ctx.stroke()
  // ② 亮青菱形
  ctx.beginPath()
  ctx.moveTo(cx, cy - r)
  ctx.lineTo(cx + r, cy)
  ctx.lineTo(cx, cy + r)
  ctx.lineTo(cx - r, cy)
  ctx.closePath()
  ctx.fillStyle = ENTRANCE_FILL
  ctx.fill()
  ctx.strokeStyle = ENTRANCE_STROKE
  ctx.lineWidth = Math.max(1, Math.round(r / 5))
  ctx.stroke()
  // ③ 「入口」文字：缩放到可读时才写（白描边保证在任何地形色上都清楚）
  if (halfW.value >= 22) {
    const fontSize = Math.max(9, Math.min(12, Math.round(halfW.value / 1.7)))
    ctx.font = `600 ${fontSize}px sans-serif`
    ctx.textAlign = 'center'
    ctx.textBaseline = 'top'
    const textY = cy + r + Math.max(2, Math.round(r * 0.15))
    ctx.lineWidth = 3
    ctx.strokeStyle = LABEL_HALO
    ctx.strokeText('入口', cx, textY)
    ctx.fillStyle = ENTRANCE_TEXT
    ctx.fillText('入口', cx, textY)
  }
}

/**
 * 一枚棋子的移动姿态（第一层动效：上跳 + 起落屈伸）。不在动画中 → 返回中性姿态。
 *
 * `hopPx` 把共享时间轴里的「格」换算成屏幕像素：2D 没有透视，一格在水平方向的投影像素
 * ≈ `2 × halfW`，所以竖向抬高也按这个比例（与 3D 里「0.12 格世界单位」同一量级）。
 */
interface TokenMotion {
  hopPx: number
  scaleX: number
  scaleY: number
}

const NEUTRAL_MOTION: TokenMotion = { hopPx: 0, scaleX: 1, scaleY: 1 }

function tokenMotionForDraw(token: BoardCanvasToken): TokenMotion {
  const anim = moveAnimation
  if (!anim || anim.campaignCharacterId !== token.campaignCharacterId) {
    return NEUTRAL_MOTION
  }
  const total = anim.path.length
  if (total === 0) {
    return NEUTRAL_MOTION
  }
  const pose = movePose(nowMs() - anim.startedAt, total, moveMsPerCell)
  return {
    hopPx: pose.hopCells * halfW.value * 2,
    scaleX: pose.liftScaleX,
    scaleY: pose.liftScaleY
  }
}

/**
 * 动画中的棋子当前「脚下抬高量」（像素）：从起点格的建筑抬高量线性过渡到终点格的。
 * 站在建筑格上时整组抬到顶面（与 3D 版 `tokenBaseY` 同口径），经过建筑格的格子也不穿模。
 */
function tokenElevationForDraw(token: BoardCanvasToken): number {
  const anim = moveAnimation
  if (!anim || anim.campaignCharacterId !== token.campaignCharacterId || anim.path.length === 0) {
    return buildingIndex.value.has(token.rowNo + ':' + token.colNo) ? elevation.value : 0
  }
  const pose = movePose(nowMs() - anim.startedAt, anim.path.length, moveMsPerCell)
  const index = beatIndexAt(pose.beats, anim.path.length)
  const step = anim.path[index]
  const prevRow = index === 0 ? anim.fromRow : anim.path[index - 1].rowNo
  const prevCol = index === 0 ? anim.fromCol : anim.path[index - 1].colNo
  const fromLift = buildingIndex.value.has(prevRow + ':' + prevCol) ? elevation.value : 0
  const toLift = buildingIndex.value.has(step.rowNo + ':' + step.colNo) ? elevation.value : 0
  return fromLift + (toLift - fromLift) * pose.travel
}

/**
 * 一枚棋子：地面影 + 圆形棋子 + 名字（当前行动者加光环，目标角色加紫色环）。
 *
 * `motion` 是第一层移动动效的姿态：`hopPx` 让棋子与名字整体上移，`scaleX/Y` 以棋子
 * 底边中点为轴做压扁 / 回弹（地面影不跟着缩放，这样「离地」才看得出来）。
 */
function drawToken(
  ctx: CanvasRenderingContext2D,
  token: BoardCanvasToken,
  cx: number,
  cy: number,
  motion: TokenMotion = NEUTRAL_MOTION
): void {
  const hw = halfW.value
  const hh = halfH.value
  const radius = Math.max(4, Math.round(hw * 0.5))
  // 批次 168 第 3 条：名字只给常驻集合（当前行动者 / 顺序选中）画；其余棋子默认不显示名字
  // 第二层：被指着（悬浮过渡中）的棋子也显示名字，并按过渡进度放大到 ×2。
  const fx = fxOf(token)
  const hoverAmount = fx ? fx.hover : 0
  const showName = props.nameVisibleIds.includes(token.campaignCharacterId) || hoverAmount > 0
  const baseY = cy - Math.round(hh * 0.2)
  // 第二层：只给当前行动者加一点轻浮动（0 ~ 0.015 格），影子不动
  const floatPx = floatPxOf(token)
  const tokenY = baseY - radius * 0.9 - motion.hopPx - floatPx

  // 地面影
  ctx.fillStyle = 'rgba(15, 23, 42, 0.18)'
  ctx.beginPath()
  ctx.ellipse(cx, baseY, radius * 1.05, Math.max(2, radius * 0.5), 0, 0, Math.PI * 2)
  ctx.fill()

  // 当前行动者光环（第二层：呼吸——半径与不透明度随时间起伏）
  if (token.isCurrent) {
    const breath = ringBreathOf(token)
    ctx.save()
    // 与 3D 同一口径：不透明度直接取呼吸值（0.30 ↔ 0.55），不是归一化后的倍数
    ctx.globalAlpha = breath.opacity
    ctx.strokeStyle = CURRENT_RING
    ctx.lineWidth = Math.max(2, Math.round(radius / 3))
    ctx.beginPath()
    ctx.ellipse(
      cx,
      baseY,
      radius * 1.35 * breath.radiusScale,
      Math.max(3, radius * 0.65 * breath.radiusScale),
      0,
      0,
      Math.PI * 2
    )
    ctx.stroke()
    ctx.restore()
  }
  // 目标角色环（选物品 / 技能 / 对话目标时）
  if (targetSet.value.has(token.campaignCharacterId)) {
    ctx.strokeStyle = TARGET_RING
    ctx.lineWidth = Math.max(2, Math.round(radius / 3))
    ctx.setLineDash([4, 3])
    ctx.beginPath()
    ctx.ellipse(cx, baseY, radius * 1.2, Math.max(3, radius * 0.58), 0, 0, Math.PI * 2)
    ctx.stroke()
    ctx.setLineDash([])
  }

  // 棋子本体（玩家角色方形、NPC 圆形：不只靠颜色区分）
  // 屈伸以「棋子底边中点」为轴：压扁时底边贴地、上沿下沉，不会浮在半空。
  const footY = tokenY + radius
  ctx.save()
  ctx.translate(cx, footY)
  ctx.scale(motion.scaleX, motion.scaleY)
  ctx.translate(-cx, -footY)
  ctx.fillStyle = tokenColor(token)
  ctx.globalAlpha = token.isMine || token.isCurrent ? 1 : 0.82
  ctx.beginPath()
  if (token.characterKind === 'PLAYER') {
    const half = radius * 0.92
    ctx.rect(cx - half, tokenY - half, half * 2, half * 2)
  } else {
    ctx.arc(cx, tokenY, radius, 0, Math.PI * 2)
  }
  ctx.fill()
  ctx.globalAlpha = 1
  ctx.strokeStyle = token.isCurrent ? '#b45309' : 'rgba(15, 23, 42, 0.75)'
  ctx.lineWidth = Math.max(1, Math.round(radius / 5))
  ctx.stroke()
  ctx.restore()

  // 名字：halfW 太小就不画（4 万格的小图标下名字只会糊成一片）；批次 168 第 3 条：仅常驻集合显示
  if (showName && halfW.value >= 8) {
    const name = token.characterName ?? token.characterId
    // 第二层：悬浮名字按 120ms 过渡进度放大（×1 → ×2）；常驻显示的名字也随被指着而放大
    const baseFont = Math.max(9, Math.min(13, Math.round(hw * 1.05)))
    const fontSize = Math.round(baseFont * labelScaleFor(token))
    ctx.font = `${token.isCurrent ? '600 ' : ''}${fontSize}px sans-serif`
    ctx.textAlign = 'center'
    ctx.textBaseline = 'top'
    // 名字跟着棋子上跳 / 轻浮动，但不随棋子压扁变形
    const labelY = tokenY + radius + 2
    ctx.lineWidth = 3
    ctx.strokeStyle = LABEL_HALO
    ctx.strokeText(name, cx, labelY)
    ctx.fillStyle = token.isCurrent ? '#b45309' : 'rgba(15, 23, 42, 0.92)'
    ctx.fillText(name, cx, labelY)
  }
}


/**
 * 头顶对话气泡（批次 147 / 契约 §139）。
 *
 * 为什么**单独一轮循环**画在棋子之后：气泡必然压在名字与棋子上方，混在棋子循环里会被
 * 后面画的棋子盖掉一半；而气泡之间也要按 y 排序（靠前的后画），所以它自己排序。
 *
 * 文本来自 `token.speechBubbleText`——**派生值**（本回合最后一条行动是 `SAY` 才有），
 * 前端不维护本地状态：行动成功后页面 `loadBoard()`，这里自然就没有了。
 */
function drawSpeechBubbles(
  ctx: CanvasRenderingContext2D,
  list: BoardCanvasToken[],
  inside: (cx: number, cy: number, extra: number) => boolean
): void {
  // halfW 太小就不画（与名字同一个阈值：这种缩放下一个气泡能盖住十几格）
  if (halfW.value < 8) {
    return
  }
  // 画家算法：按格心的屏幕 y 升序，靠前的后画
  const items = list
    .map((token) => ({ token, pos: tokenCenterForDraw(token) }))
    .filter((item) => (item.token.speechBubbleText ?? '').trim() !== '')
    .sort((a, b) => a.pos.y - b.pos.y)

  for (const { token, pos } of items) {
    const raw = (token.speechBubbleText ?? '').trim()
    if (raw === '') {
      continue
    }
    // 名字跟着棋子走：气泡挂在名字上方，第二层的轻浮动也随棋子上移
    const x = pos.x
    const y = pos.y - tokenElevationForDraw(token) - tokenMotionForDraw(token).hopPx - floatPxOf(token)
    // 可视判据由调用方传进来：visible 是绘制函数里的局部闭包（绑定本帧的可视窗口），
    // 这里没有它的作用域，自己重算一份必然与地面 / 棋子对不上。
    if (!inside(x, y, elevation.value)) {
      continue
    }
    // 全文折行（不截断）：规则在共享模块里，2D / 3D 折出同样的行数。
    const lines = wrapSpeechBubbleText(raw)

    const fontSize = Math.max(10, Math.min(13, Math.round(halfW.value * 1.05)))
    ctx.font = `600 ${fontSize}px sans-serif`
    const lineHeight = Math.round(fontSize * 1.35)
    const textWidth = Math.max(...lines.map((line) => ctx.measureText(line).width))
    const padX = Math.max(6, Math.round(fontSize * 0.5))
    const padY = Math.max(4, Math.round(fontSize * 0.35))
    const boxW = textWidth + padX * 2
    const boxH = lines.length * lineHeight + padY * 2
    // 气泡挂在名字上方：名字在 tokenY + radius + 2 起画，气泡再往上留一个文字行
    const radius = Math.max(4, Math.round(halfW.value * 0.5))
    const baseY = y - Math.round(halfH.value * 0.2)
    const tokenY = baseY - radius * 0.9
    const tailH = Math.max(4, Math.round(fontSize * 0.4))
    const boxLeft = x - boxW / 2
    const boxBottom = tokenY - radius - tailH - 2
    const boxTop = boxBottom - boxH
    const r = Math.min(boxH / 2, Math.max(3, Math.round(fontSize * 0.35)))

    // 圆角矩形（不依赖 ctx.roundRect：老浏览器没有）
    ctx.beginPath()
    ctx.moveTo(boxLeft + r, boxTop)
    ctx.lineTo(boxLeft + boxW - r, boxTop)
    ctx.quadraticCurveTo(boxLeft + boxW, boxTop, boxLeft + boxW, boxTop + r)
    ctx.lineTo(boxLeft + boxW, boxBottom - r)
    ctx.quadraticCurveTo(boxLeft + boxW, boxBottom, boxLeft + boxW - r, boxBottom)
    ctx.lineTo(boxLeft + r, boxBottom)
    ctx.quadraticCurveTo(boxLeft, boxBottom, boxLeft, boxBottom - r)
    ctx.lineTo(boxLeft, boxTop + r)
    ctx.quadraticCurveTo(boxLeft, boxTop, boxLeft + r, boxTop)
    ctx.closePath()
    ctx.fillStyle = BUBBLE_FILL
    ctx.fill()
    ctx.strokeStyle = BUBBLE_STROKE
    ctx.lineWidth = Math.max(1, Math.round(fontSize / 10))
    ctx.stroke()

    // 小尾巴：从气泡底边指向棋子（三角形，同样先填后描）
    ctx.beginPath()
    ctx.moveTo(x - tailH, boxBottom)
    ctx.lineTo(x + tailH, boxBottom)
    ctx.lineTo(x, boxBottom + tailH)
    ctx.closePath()
    ctx.fillStyle = BUBBLE_FILL
    ctx.fill()
    ctx.strokeStyle = BUBBLE_STROKE
    ctx.stroke()

    // 文本（气泡内逐行居中；lineHeight 与 boxH 同一口径，行数多了也不会溢出圆角）
    ctx.textAlign = 'center'
    ctx.textBaseline = 'middle'
    ctx.fillStyle = BUBBLE_TEXT
    lines.forEach((line, index) => {
      ctx.fillText(line, x, boxTop + padY + lineHeight * index + lineHeight / 2)
    })
  }
}

// ---------- 移动动画（契约 §59.1 第 4 条）----------

/** 每格约 150ms（用户口径 120~180ms/格；与 3D 版共用 `DEFAULT_STEP_MS`）。 */
const MOVE_MS_PER_CELL = DEFAULT_STEP_MS

interface MoveAnimation {
  campaignCharacterId: string
  /** 起点格（棋子当前所在格）。 */
  fromRow: number
  fromCol: number
  /** 目标路径（不含起点；最后一项 = 终点）。 */
  path: PathStep[]
  startedAt: number
  /** 动画已播完但页面还没 `loadBoard()`：继续按终点画，避免棋子闪回旧位置。 */
  done: boolean
  resolve: () => void
}

let moveAnimation: MoveAnimation | null = null
let moveMsPerCell = MOVE_MS_PER_CELL
let animRafId = 0
/** 是否正在播移动动画（模板上的 `data-animating`：验证脚本 / 冒烟据此判「动画真的在跑」）。 */
const animating = ref(false)

/**
 * 当前帧的移动姿态（模板上的 `data-move-pose`：`fraction,travel,hopCells,liftScaleY`）；
 * 不在动画中为 `null`（属性消失）。与 3D 版同一格式，给真浏览器判据一条可判读据。
 */
const movePoseText = ref<string | null>(null)

function nowMs(): number {
  return typeof performance !== 'undefined' ? performance.now() : Date.now()
}

/**
 * 动画中的棋子当前位置：沿路径插值（每格 `moveMsPerCell`）。
 *
 * 水平进度与 3D 共用 `moveMotion.ts` 的 `movePose`：每格蓄力时原地不动，腾空段 smoothstep
 * 缓入缓出，落地时已停在格心。垂直的「上跳 / 压扁」由 `tokenMotionForDraw` 另给，因为那是
 * 像素量，要按 `halfW` 换算。
 *
 * 为什么在 draw 里算而不是缓存坐标：2D 版是按需重绘（滚动 / 缩放都会重画），
 * 坐标一旦缓存就会在重绘后错位；每一帧用「已过时间」反算，重绘多少次都是同一位置。
 */
function tokenCenterForDraw(token: BoardCanvasToken): { x: number; y: number } {
  const anim = moveAnimation
  if (!anim || anim.campaignCharacterId !== token.campaignCharacterId) {
    return centerOf(token.rowNo, token.colNo)
  }
  const total = anim.path.length
  if (total === 0) {
    return centerOf(token.rowNo, token.colNo)
  }
  const pose = movePose(nowMs() - anim.startedAt, total, moveMsPerCell)
  const index = beatIndexAt(pose.beats, total)
  const step = anim.path[index]
  const fromRow = index === 0 ? anim.fromRow : anim.path[index - 1].rowNo
  const fromCol = index === 0 ? anim.fromCol : anim.path[index - 1].colNo
  const from = centerOf(fromRow, fromCol)
  const to = centerOf(step.rowNo, step.colNo)
  return lerpPoint(from.x, from.y, to.x, to.y, pose.travel)
}

/**
 * 播一段移动动画：棋子沿路径逐格移动，Promise 在动画结束时兑现。
 *
 * 与 3D 版同一契约：只做视觉、不发请求；页面在 MOVE 请求成功后调用，动画完再 `loadBoard()`。
 */
function playMovePath(
  campaignCharacterId: string,
  path: PathStep[],
  msPerCell = MOVE_MS_PER_CELL
): Promise<void> {
  const token = (props.tokens ?? []).find((t) => t.campaignCharacterId === campaignCharacterId)
  if (!token || path.length === 0) {
    return Promise.resolve()
  }
  // 上一段还没收尾（防连点）：直接落定
  finishMoveAnimation()
  moveMsPerCell = Math.max(1, msPerCell)
  animating.value = true
  movePoseText.value = formatMovePose(movePose(0, path.length, moveMsPerCell))
  return new Promise<void>((resolve) => {
    moveAnimation = {
      campaignCharacterId,
      fromRow: token.rowNo,
      fromCol: token.colNo,
      path: path.map((step) => ({ rowNo: step.rowNo, colNo: step.colNo })),
      startedAt: nowMs(),
      done: false,
      resolve
    }
    if (animRafId === 0) {
      animRafId = requestAnimationFrame(animTick)
    }
  })
}

/** 把 `elapsed` 时刻的姿态写进画布标尺（动画中才有值）。 */
function publishMovePose(elapsedMs: number): void {
  const anim = moveAnimation
  if (!anim || anim.done) {
    movePoseText.value = null
    return
  }
  movePoseText.value = formatMovePose(movePose(elapsedMs, anim.path.length, moveMsPerCell))
}

/** 动画帧：重画 + 判结束；结束时兑现 Promise 但**保留终帧**（等 props 真值到位再清）。 */
function animTick(): void {
  animRafId = 0
  const anim = moveAnimation
  if (!anim || anim.done) {
    return
  }
  draw()
  const total = anim.path.length
  const elapsed = nowMs() - anim.startedAt
  if (elapsed >= total * Math.max(1, moveMsPerCell)) {
    anim.done = true
    animating.value = false
    movePoseText.value = null
    anim.resolve()
    return
  }
  publishMovePose(elapsed)
  animRafId = requestAnimationFrame(animTick)
}

/** 收尾（卸载 / 重新开始动画时用）：兑现 Promise，不留悬空 await。 */
function finishMoveAnimation(): void {
  if (!moveAnimation) {
    return
  }
  const anim = moveAnimation
  moveAnimation = null
  animating.value = false
  movePoseText.value = null
  anim.resolve()
}

// ---------- D184：动作反馈表演（第三层 2D 渲染；时间轴 / 队列由页面层驱动） ----------

/**
 * 当前帧的动作反馈采样（null = 无表演）。页面层每帧调用 `applyActionFxFrame(sample)` 写入并重画；
 * 表演结束 / 跳过调用 `clearActionFx()` 清空并移除只读标尺 `data-action-fx`。
 * 2D 侧与 3D 画同一套东西：飘字（描边彩色粗字）、光弹（发光圆点）、扩散环（椭圆环）、
 * 前冲 / 受击抖动（`tokenActionFxOffset` 只改绘制坐标，不改棋子真值）。
 */
let actionFxSample: ActionFxSample | null = null

function easeFxOutCubic(t: number): number {
  const c = 1 - Math.min(1, Math.max(0, t))
  return 1 - c * c * c
}

/** 动作反馈给棋子的绘制偏移（逻辑像素；DASH 朝目标前冲、目标受击 / 闪避左右抖）。 */
function tokenActionFxOffset(token: BoardCanvasToken): { dx: number; dy: number } {
  const sample = actionFxSample
  if (!sample || moveAnimation) {
    return { dx: 0, dy: 0 }
  }
  let dx = 0
  let dy = 0
  for (const cs of sample.cues) {
    if (!cs.active) {
      continue
    }
    const cue = cs.cue
    if (cue.actorId === token.campaignCharacterId && cue.motion === 'DASH' && cs.dash01 > 0 && cue.from && cue.to) {
      const a = centerOf(cue.from.rowNo, cue.from.colNo)
      const b = centerOf(cue.to.rowNo, cue.to.colNo)
      dx += (b.x - a.x) * FX_DASH_FRACTION * cs.dash01
      dy += (b.y - a.y) * FX_DASH_FRACTION * cs.dash01
    }
    if (
      cue.shake &&
      cs.shake !== 0 &&
      cue.targetId === token.campaignCharacterId &&
      cue.targetId !== cue.actorId
    ) {
      dx += cs.shake * FX_SHAKE_CELLS * (halfW.value * 2)
    }
  }
  return { dx, dy }
}

/** 动作反馈在 2D 画布上的叠层：飘字 / 光弹 / 扩散环（全部逻辑坐标）。 */
function drawActionFx(ctx: CanvasRenderingContext2D, visible: (cx: number, cy: number, extra: number) => boolean): void {
  const sample = actionFxSample
  if (!sample) {
    return
  }
  const hw = halfW.value
  const hh = halfH.value
  const radius = Math.max(4, Math.round(hw * 0.5))
  /** 棋子视觉中心：格心上移 0.2×halfH + 0.9×半径（与命中中心同一口径）。 */
  const anchorOf = (cell: FxCell): { x: number; y: number } => {
    const c = centerOf(cell.rowNo, cell.colNo)
    return { x: c.x, y: c.y - (Math.round(hh * 0.2) + radius * 0.9) }
  }
  ctx.save()
  for (const cs of sample.cues) {
    if (!cs.active) {
      continue
    }
    const cue = cs.cue
    const from = cue.from
    const to = cue.to ?? cue.from
    if (!to) {
      continue
    }
    const target = anchorOf(to)
    if (!visible(target.x, target.y, radius * 4)) {
      continue
    }
    // 1) BOLT 光弹：从行动者飞向目标
    if (cue.motion === 'BOLT' && cs.bolt01 < 1 && from) {
      const a = anchorOf(from)
      const t = easeFxOutCubic(cs.bolt01)
      const px = a.x + (target.x - a.x) * t
      const py = a.y + (target.y - a.y) * t - Math.sin(Math.PI * cs.bolt01) * hh * 1.6
      ctx.save()
      ctx.globalAlpha = 1
      ctx.fillStyle = cue.color
      ctx.beginPath()
      ctx.arc(px, py, radius * 0.42, 0, Math.PI * 2)
      ctx.fill()
      ctx.globalAlpha = 0.35
      ctx.beginPath()
      ctx.arc(px, py, radius * 0.75, 0, Math.PI * 2)
      ctx.fill()
      ctx.fillStyle = '#ffffff'
      ctx.globalAlpha = 0.95
      ctx.beginPath()
      ctx.arc(px, py, radius * 0.16, 0, Math.PI * 2)
      ctx.fill()
      ctx.restore()
    }
    // 2) 扩散环：椭圆从目标脚下放大并淡出
    if (cue.pulse && cs.pulse01 > 0 && cs.pulse01 < 1) {
      const ringX = target.x
      const ringY = target.y + radius * 0.75
      const rx = radius * (0.65 + cs.pulse01 * 1.3)
      const ry = rx * 0.5
      ctx.save()
      ctx.globalAlpha = Math.max(0, (1 - cs.pulse01) * 0.9)
      ctx.strokeStyle = cue.color
      ctx.lineWidth = Math.max(2, radius * 0.16)
      ctx.beginPath()
      ctx.ellipse(ringX, ringY, rx, ry, 0, 0, Math.PI * 2)
      ctx.stroke()
      ctx.restore()
    }
    // 3) 飘字：描边彩色粗字，弹入 + 上浮 + 末段淡出
    if (cs.textOpacity > 0 && cue.text !== '') {
      const pop = 0.82 + 0.28 * Math.min(1, cs.float01 / 0.14)
      let fontPx = Math.max(14, Math.round(radius * 1.55 * pop))
      ctx.save()
      ctx.globalAlpha = cs.textOpacity
      ctx.textAlign = 'center'
      ctx.textBaseline = 'middle'
      ctx.lineJoin = 'round'
      ctx.font = `900 ${fontPx}px "Microsoft YaHei", "PingFang SC", sans-serif`
      // 长句（对话 / 赠予）按画布宽度收字号，避免横跨整张图
      const measured = ctx.measureText(cue.text).width
      const maxWidth = hw * 5.2
      if (measured > maxWidth && measured > 0) {
        fontPx = Math.max(11, Math.floor((fontPx * maxWidth) / measured))
        ctx.font = `900 ${fontPx}px "Microsoft YaHei", "PingFang SC", sans-serif`
      }
      const tx = target.x
      const ty = target.y - radius * 1.15 - easeFxOutCubic(cs.float01) * FX_TEXT_RISE_CELLS * (hw * 2)
      ctx.lineWidth = Math.max(4, Math.round(fontPx * 0.18))
      ctx.strokeStyle = 'rgba(8, 14, 26, 0.92)'
      ctx.strokeText(cue.text, tx, ty)
      ctx.fillStyle = cue.color
      ctx.fillText(cue.text, tx, ty)
      ctx.restore()
    }
  }
  ctx.restore()
}

/** 页面层每帧调用：写入标尺 + 重画（只读采样结果，不改数据、不发请求）。 */
function applyActionFxFrame(sample: ActionFxSample, _plan?: ActionFxPlan): void {
  actionFxSample = sample
  const cv = canvasRef.value
  if (cv && cv.dataset.actionFx !== sample.marker) {
    cv.dataset.actionFx = sample.marker
  }
  draw()
}

/** 页面层在表演结束 / 跳过 / 卸载时调用：清空采样、删除标尺并重画回无表演状态。 */
function clearActionFx(): void {
  actionFxSample = null
  const cv = canvasRef.value
  if (cv && cv.dataset.actionFx !== undefined) {
    delete cv.dataset.actionFx
  }
  draw()
}

// ---------- 命中测试 ----------

/** 事件坐标 → 逻辑坐标。 */
function logicalPoint(ev: MouseEvent): { x: number; y: number } | null {
  const canvas = canvasRef.value
  if (!canvas) {
    return null
  }
  const scale = layoutScale.value
  if (!(scale > 0)) {
    return null
  }
  const rect = canvas.getBoundingClientRect()
  return {
    x: (ev.clientX - rect.left) / scale,
    y: (ev.clientY - rect.top) / scale
  }
}

/** 逻辑坐标 → 棋子（优先命中棋子：棋子画在格子上，点它不该被当成「点格子」）。 */
function tokenAt(x: number, y: number): BoardCanvasToken | null {
  const radius = Math.max(4, Math.round(halfW.value * 0.5))
  let best: BoardCanvasToken | null = null
  let bestDist = Number.POSITIVE_INFINITY
  for (const token of props.tokens ?? []) {
    const center = centerOf(token.rowNo, token.colNo)
    const tokenY = center.y - Math.round(halfH.value * 0.2) - radius * 0.9
    const dist = Math.hypot(x - center.x, y - tokenY)
    if (dist <= radius * 1.55 && dist < bestDist) {
      best = token
      bestDist = dist
    }
  }
  return best
}

/**
 * 逻辑坐标 → 格子。
 *
 * 先按投影公式反算（`col - row` / `col + row`）得到近似值，再在 3×3 邻域里用**菱形包含判定**
 * 复核——直接四舍五入在菱形边界上会错一格（这是等距网格的固有特性，不是精度问题）。
 */
function cellAt(x: number, y: number): { rowNo: number; colNo: number } | null {
  const hw = halfW.value
  const hh = halfH.value
  if (hw <= 0 || hh <= 0) {
    return null
  }
  const u = (x - originX.value) / hw
  const v = (y - originY.value - hh) / hh
  const colF = (u + v) / 2
  const rowF = (v - u) / 2
  const rowGuess = Math.round(rowF)
  const colGuess = Math.round(colF)
  let best: { rowNo: number; colNo: number } | null = null
  let bestDist = Number.POSITIVE_INFINITY
  for (let dr = -1; dr <= 1; dr += 1) {
    for (let dc = -1; dc <= 1; dc += 1) {
      const rowNo = rowGuess + dr
      const colNo = colGuess + dc
      if (rowNo < 0 || colNo < 0 || rowNo >= rows.value || colNo >= cols.value) {
        continue
      }
      const center = centerOf(rowNo, colNo)
      if (!insideDiamond(x, y, center.x, center.y)) {
        continue
      }
      const dist = Math.hypot(x - center.x, y - center.y)
      if (dist < bestDist) {
        best = { rowNo, colNo }
        bestDist = dist
      }
    }
  }
  return best
}

function onClick(ev: MouseEvent): void {
  if (props.busy) {
    return
  }
  const point = logicalPoint(ev)
  if (!point) {
    return
  }
  const token = tokenAt(point.x, point.y)
  if (token) {
    emit('tokenClick', token.campaignCharacterId)
    return
  }
  const cell = cellAt(point.x, point.y)
  if (cell) {
    emit('cellClick', cell.rowNo, cell.colNo)
  }
}

/**
 * 右键（/ 待办 D80「查看详情」）：命中棋子 → 角色；否则命中格子 → 格子 / 建筑。
 *
 * 阻止默认菜单是必须的（否则系统菜单盖住详情菜单）；只上报、不改数据。
 */
function onContextMenu(ev: MouseEvent): void {
  ev.preventDefault()
  const point = logicalPoint(ev)
  const base = { clientX: ev.clientX, clientY: ev.clientY }
  if (!point) {
    emit('contextMenu', { ...base, rowNo: null, colNo: null, campaignCharacterId: null })
    return
  }
  const token = tokenAt(point.x, point.y)
  if (token) {
    emit('contextMenu', {
      ...base,
      rowNo: token.rowNo,
      colNo: token.colNo,
      campaignCharacterId: token.campaignCharacterId
    })
    return
  }
  const cell = cellAt(point.x, point.y)
  emit('contextMenu', {
    ...base,
    rowNo: cell?.rowNo ?? null,
    colNo: cell?.colNo ?? null,
    campaignCharacterId: null
  })
}

// ---------- 生命周期 ----------

let ro: ResizeObserver | null = null

function observeViewport(el: HTMLDivElement | null): void {
  if (!el || ro || typeof ResizeObserver === 'undefined') {
    return
  }
  ro = new ResizeObserver(() => {
    scheduleDraw()
  })
  ro.observe(el)
}

watch(
  () =>
    [
      props.cells,
      props.buildings,
      props.tokens,
      props.reachable,
      props.effectCells,
      props.path,
      props.targetCharacterIds,
      props.vision
    ] as const,
  () => {
    // 真值到位（`tokens` 换了引用）→ 清掉「已播完动画的终帧保留」，让棋子落到新位置
    if (moveAnimation?.done) {
      moveAnimation = null
    }
    // 第二层：棋子集合变了 → 动效状态对齐（新增 / 移除 / 当前行动者变化），常驻循环按需续排
    syncTokenFx()
    if (ambientRafId === 0) {
      ensureAmbientLoop()
    }
    scheduleDraw()
  },
  { deep: true }
)
watch([rows, cols], () => scheduleDraw())
watch(zoom, () => scheduleDraw())
watch(() => props.nameVisibleIds, () => scheduleDraw(), { deep: true })
watch(
  () => dict.state.loaded,
  () => scheduleDraw()
)
/** 批次 134 / D158：格类型图片每张到货都会 +1（晚一帧也还是字典色，不会闪白）。 */
watch(
  () => cellImages.state.revision,
  () => scheduleDraw()
)
watch(
  viewportRef,
  (el) => {
    observeViewport(el)
    scheduleDraw()
  },
  { flush: 'post' }
)

onMounted(() => {
  void dict.load()
  // 批次 134 / D158：格类型地面贴图（进页面拉一次；失败静默降级为字典色）
  void cellImages.load()
  observeViewport(viewportRef.value)
  syncTokenFx()
  scheduleDraw()
  ensureAmbientLoop()
})

onBeforeUnmount(() => {
  finishMoveAnimation()
  if (ambientRafId !== 0) {
    cancelAnimationFrame(ambientRafId)
    ambientRafId = 0
  }
  tokenFx.clear()
  hoveredTokenId = null
  // D184：卸载时清掉动作反馈采样与只读标尺
  actionFxSample = null
  if (canvasRef.value && canvasRef.value.dataset.actionFx !== undefined) {
    delete canvasRef.value.dataset.actionFx
  }
  if (animRafId !== 0) {
    cancelAnimationFrame(animRafId)
    animRafId = 0
  }
  if (ro) {
    ro.disconnect()
    ro = null
  }
  if (rafId !== 0) {
    cancelAnimationFrame(rafId)
    rafId = 0
  }
})

/** 缩放（页面工具栏用；也支持自己调）。 */
function zoomIn(): void {
  zoom.value = Math.min(3, Math.round((zoom.value + 0.25) * 100) / 100)
}

function zoomOut(): void {
  zoom.value = Math.max(0.5, Math.round((zoom.value - 0.25) * 100) / 100)
}

function resetZoom(): void {
  zoom.value = 1
}

defineExpose({
  zoomIn,
  zoomOut,
  resetZoom,
  /**
   * 播一段移动动画（§59.1 第 4 条）：棋子沿路径逐格移动，Promise 在动画结束时兑现。
   * 与 3D 版同一契约（页面在两套渲染器之间可无缝切换）。
   */
  playMovePath,
  /** D184 动作反馈：页面层每帧把 `sampleActionFx` 的采样结果交给 2D 渲染器重画。 */
  applyActionFxFrame,
  /** D184 动作反馈：表演结束 / 跳过 / 卸载时清空采样、移除 `data-action-fx` 并重画。 */
  clearActionFx
})
</script>

<template>
  <div class="board-canvas" ref="viewportRef" data-testid="campaign-board-viewport">
    <div class="board-toolbar">
      <el-text size="small" type="info">
        <template v-if="hasGrid">
          {{ rows }} × {{ cols }} 格 · 每格 {{ halfW * 2 }}px · 等距 2.5D
        </template>
        <template v-else>这张地图还没有网格</template>
      </el-text>
      <div class="zoom">
        <el-button size="small" data-testid="board-zoom-out" @click="zoomOut">缩小</el-button>
        <el-button size="small" data-testid="board-zoom-fit" @click="resetZoom">适配</el-button>
        <el-button size="small" data-testid="board-zoom-in" @click="zoomIn">放大</el-button>
      </div>
    </div>

    <div class="canvas-scroll">
      <canvas
        ref="canvasRef"
        class="canvas"
        :class="{ 'is-busy': busy }"
        data-testid="campaign-board-canvas"
        role="img"
        :aria-label="ariaLabel"
        :data-row-count="rows"
        :data-col-count="cols"
        :data-chapter-no="chapterNo ?? ''"
        :data-half-w="halfW"
        :data-half-h="halfH"
        :data-origin-x="originX"
        :data-origin-y="originY"
        :data-logical-width="logicalWidth"
        :data-logical-height="logicalHeight"
        :data-token-count="(tokens ?? []).length"
        :data-reachable-count="reachableKeys.size"
        :data-effect-count="effectKeys.size"
        :data-path-count="(path ?? []).length"
        :data-target-count="targetSet.size"
        :data-zoom="zoom"
        :data-speech-bubble-lines="speechBubbleLineCount"
        :data-fog-enabled="fogGrid.enabled ? 'true' : 'false'"
        :data-fog-visible-count="fogGrid.visibleCount"
        :data-fog-explored-count="fogGrid.exploredCount"
        :data-fog-hidden-count="fogGrid.hiddenCount"
        :data-fog-style="fogGrid.enabled ? FOG_STYLE : 'none'"
        :data-fog-ghost="fogGrid.enabled ? '1' : '0'"
        :data-fog-preview="props.vision?.fogPreview ? '1' : '0'"
        :data-entrance-count="entranceCount"
        :data-scale="Math.round(layoutScale * 1e6) / 1e6"
        :data-busy="busy ? '1' : '0'"
        :data-animating="animating ? '1' : '0'"
        :data-move-pose="movePoseText ?? undefined"
        @click="onClick"
        @mousemove="onCanvasMouseMove"
        @mouseleave="onCanvasMouseLeave"
        @contextmenu="onContextMenu"
      />
    </div>

    <el-text v-if="canvasError" size="small" type="danger" data-testid="campaign-board-canvas-error">
      {{ canvasError }}
    </el-text>

    <div class="legend" data-testid="campaign-board-legend">
      <span class="legend-item"><i class="swatch swatch-ground" />地面（按地形贴图，缺图用字典色）</span>
      <span class="legend-item"><i class="swatch swatch-blocked" />✕ 不可通行</span>
      <span class="legend-item"><i class="swatch swatch-reachable" />■ {{ reachableLabel }}</span>
      <span v-if="effectKeys.size > 0" class="legend-item" data-testid="campaign-board-legend-effect">
        <i class="swatch swatch-effect" />■ 作用范围
      </span>
      <span class="legend-item"><i class="swatch swatch-path" />■ 本次路径</span>
      <span v-if="entranceCount > 0" class="legend-item" data-testid="campaign-board-legend-entrance">
        <i class="swatch swatch-entrance" />◆ 入口
      </span>
      <span class="legend-item"><i class="swatch swatch-npc" />● NPC</span>
      <span class="legend-item"><i class="swatch swatch-player" />■ 玩家角色</span>
      <span class="legend-item"><i class="swatch swatch-current" />◯ 当前行动者</span>
      <!-- 批次 148（契约 §140.5）：迷雾三态图例；主持人视角（enabled = false）不显示。 -->
      <template v-if="fogGrid.enabled">
        <span class="legend-item" data-testid="campaign-board-legend-fog-visible">
          <i class="swatch swatch-fog-visible" />■ 视野内（{{ fogGrid.visibleCount }} 格）
        </span>
        <span class="legend-item" data-testid="campaign-board-legend-fog-explored">
          <i class="swatch swatch-fog-explored" />■ 已探索、视野外（{{ fogGrid.exploredCount }} 格）
        </span>
        <span class="legend-item" data-testid="campaign-board-legend-fog-hidden">
          <i class="swatch swatch-fog-hidden" />■ 未探索（{{ fogGrid.hiddenCount }} 格）
        </span>
      </template>
    </div>
  </div>
</template>

<style scoped>
.board-canvas {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.board-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.zoom {
  display: inline-flex;
  gap: 4px;
}
.canvas-scroll {
  max-width: 100%;
  max-height: 62vh;
  overflow: auto;
  border: 1px solid var(--el-border-color-light);
  background: var(--el-fill-color-lighter);
}
.canvas {
  display: block;
  cursor: pointer;
  /* 不设 border / padding：点击坐标以它的盒子左上角为原点（与光标反算同一套） */
}
.canvas.is-busy {
  cursor: not-allowed;
  opacity: 0.85;
}
.legend {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
  font-size: 12px;
  color: var(--el-text-color-regular);
}
.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.swatch {
  display: inline-block;
  width: 12px;
  height: 12px;
  border: 1px solid var(--el-border-color-dark);
}
.swatch-ground {
  background: #e9edf2;
}
.swatch-blocked {
  background: #fff;
}
.swatch-reachable {
  background: rgba(34, 197, 94, 0.45);
  border-color: #16a34a;
}
.swatch-effect {
  background: rgba(249, 115, 22, 0.5);
  border-color: #ea580c;
}
.swatch-path {
  background: rgba(37, 99, 235, 0.5);
  border-color: #1d4ed8;
}
.swatch-npc {
  border-radius: 50%;
  background: #334155;
}
.swatch-player {
  background: #2563eb;
}
.swatch-current {
  border-radius: 50%;
  border: 3px solid #f59e0b;
}
.swatch-entrance {
  background: #22d3ee;
  border-color: #b45309;
  transform: rotate(45deg);
}
/* 批次 148（契约 §140.5）：迷雾三态图例，与画布里的蒙层同一套色值。 */
.swatch-fog-visible {
  background: #e9edf2;
}
.swatch-fog-explored {
  background: linear-gradient(135deg, rgba(122, 146, 168, 0.62), rgba(147, 167, 184, 0.34));
}
.swatch-fog-hidden {
  background: linear-gradient(135deg, #93a7b8, #d7e2ec 55%, #93a7b8);
}
</style>
