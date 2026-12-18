<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import type {
  BoardCanvasBuilding,
  BoardCanvasCell,
  BoardCanvasToken,
  BoardCanvasVision,
  BoardContextTarget
} from './boardTypes'
import type { PathStep } from '../../views/campaign/boardLogic'
import { dict } from '../../stores/dict'
import { wrapSpeechBubbleText } from './speechBubbleText'
import { cellImages } from '../../stores/cellImages'
import { decodeVision } from './visionFog'
import { firstTokenHit, PICK_PASS_THROUGH } from './tokenPick'
/** 移动动画（第一层）。 */
/** 移动动画（第一层）。 */
import { movePose, beatIndexAt, lerpPoint, formatMovePose, DEFAULT_STEP_MS } from './moveMotion'
import {
  FX_DASH_FRACTION,
  FX_SHAKE_CELLS,
  FX_TEXT_RISE_CELLS,
  type ActionFxPlan,
  type ActionFxSample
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
  type TokenFx
} from './tokenFx'

/**
 * 战役桌面的 **3D 渲染层**（契约 §56.2）。
 *
 * 用户 2026-10-29 手测反馈「等效 2.5D 看起来还是太丑」→ 这一版换成真 3D（three.js）。
 *
 * ## 与 2D 版本（`CampaignBoardCanvas.vue`）的关系
 *
 * **props / emits 逐一相同**，所以页面可以在两套渲染器之间直接替换；2D 版本保留作回退
 * （`?renderer=2d` 或本机没有 WebGL2 时）。两版共享 `boardTypes.ts` 的三个类型，
 * 坐标语义也一致：`rowNo ∈ [0, rowCount)`、`colNo ∈ [0, colCount)`，第 0 行在最远端。
 *
 * ## 批次 134 / D158：地面**按格类型贴图**（图片优先、字典色兜底）
 *
 * 用户口径（D158）：「地图格按类型显示图片」——图片挂**格类型**（字典级、全图共用），
 * 来源 = `GET /api/assets/defaults/cell-types`（`stores/cellImages.ts` 负责拉取 / 缓存 / 预解码）。
 *
 * **分组策略**：地面薄板从「一个 InstancedMesh 全员上色」改成
 * **每个格类型一个 InstancedMesh + 各自一份 `MeshLambertMaterial`**：
 *
 * - 一个类型一个材质是硬要求——`map` 是**材质**属性，同一材质上的所有实例只能共用一张贴图；
 * - 而**实例数不涨**：每个格的 matrix 仍只 set 一次，总实例数还是 `rowCount × colCount`，
 *   draw call 数从 1 变成「1 + 出现的格类型数」（8 类封顶，实际一屏通常 2~4 类）。
 *   绝不逐格建 Mesh（4 万格 = 4 万个 draw call，那条路不能走）；
 * - 被高亮覆盖的格（路径 / 作用范围 / 可达 / 不可通行）**不参与分组**，仍集中在一个
 *   纯色 InstancedMesh 里按原有优先级上色——高亮层的观感与改造前逐像素一致。
 *
 * **纹理缓存与更新路径**（为什么不是每次重建都重新下载）：
 *
 * - 缓存 = `cellTextures`（码值 → `Texture`，**跨场景重建复用**）；
 * - 加载 = `TextureLoader` 异步，**同一码值只发一次**（`pendingCellTextures` 去重）；
 * - 到货后的更新 = `applyCellTexture()` **就地**改现有材质：`material.map = texture`、
 *   `material.color` 改白（让贴图本色透出来）、`material.needsUpdate = true`，再置
 *   `needsRender`。**不重建场景、不重传实例缓冲**——只有 shader / uniform 会重编译一次；
 * - 贴图未到货 / 该码值没图 / 加载失败：材质保持 `map = null` 且 `color` = 该类型字典色，
 *   画面就是改造前的纯色地面（**静态降级，不留白板、不闪**）；
 * - 释放：缓存里的贴图**不由 `disposeObject` 释放**（那是共享的，重建时释放会让新场景拿到
 *   死纹理），统一在 `teardown()` 里释放并清空缓存。
 *
 * ## ：地面**按格类型上色** + 立体感
 *
 * 旧版地面只有「可通行 / 不可通行 / 可达 / 路径」四种固定色，整片灰；2D 渲染器却按字典
 * `MAP_CELL_TYPE` 的 `colorValue` 上色——两边口径不一致。现在 3D 也**复用同一个真源**
 * （`dict.color('MAP_CELL_TYPE', cellType)`），取不到才退回 `COLOR_FLOOR`。
 *
 * 覆盖优先级（从高到低）：**本次路径 > 可达格 > 不可通行 > 格类型色**。
 * （「目标高亮」是棋子的紫环，不占用格子颜色。）
 *
 * 立体感：地面是**薄板**（`BoxGeometry(0.94, 0.08, 0.94)`，格间留 0.06 缝隙），
 * 并在类型色上按 `(row + col) % 2` 做 ±4% 明暗，避免整片死板。**不开阴影**（性能口径不变）。
 *
 * ## 为什么 three 走动态 import
 *
 * 打包体积：three 按需 11 个符号就 +138 KB gzip（D48 §5.1 实测），而当前主包只有 254 KB。
 * 所以这里**不在模块顶层 import**，而是在 `onMounted` 里 `await import('three')`——
 * Vite 会把它单独切一个 chunk，只有真正打开战役桌面时才下载。
 *
 * ## 相机
 *
 * 自己写的最小轨道控制器（拖拽旋转 + 滚轮缩放），**不引 `OrbitControls`**：
 * 那需要从 `three/examples` 再引一个模块，多一份体积与版本耦合，而这里只要两个自由度。
 * 初始是 45° 俯视的等距视角（与 2D 版本的观感衔接）。
 *
 * ## 性能
 *
 * 格子用 `InstancedMesh`（200×200 = 4 万格也只有 1 次 draw call）；角色是少量独立网格；
 * 不投阴影、不做后处理（D48 §4.5 的低配降级口径）。只改**几何尺寸与实例颜色**，
 * 实例数、draw call 数、拾取方式都没变。
 *
 * ## ：棋子立绘（契约 §6.3）
 *
 * **棋子本身就是立绘**：地图上**不再画胶囊体 + 头部模型**，只在格子地面上放一块
 * 面向相机的立绘平面 + 一块很薄的**圆形底座片**（颜色区分类别 / 当前行动者）+ 名字。
 * 要点：
 *
 * - **贴图**：`THREE.TextureLoader` 异步载入 `token.portraitUrl`；**载入失败 / URL 为空一律静默**
 *   （不抛异常、不弹提示、不阻塞——立绘只是好看，缺了它棋子照常可点可走）；
 * - **朝向**：每帧（只在需要重绘时）让平面 `lookAt(camera.position)`，所以旋转 / 缩放后
 *   立绘始终正对镜头，不会变成一条线；
 * - **尺寸**：按贴图真实宽高比定（`image.width / image.height`），拿不到就用 1:1 兜底；
 * - **拾取**：立绘平面与底座片**都可被射线命中**，两者都挂 `userData.campaignCharacterId`，
 *   所以「点到立绘」「点到脚下的底座」都等价于「点到这个棋子」；
 * - **释放**：贴图在 `disposeObject` 里通过 `material.map` 释放（几何 / 材质本来就释放）；
 *   载入是异步的，若组件在回调回来之前就销毁了，用 `disposed` 标记丢弃结果并就地释放那张贴图，
 *   否则切换战役 / 离开页面会漏纹理内存。
 *
 * 2D 兜底（`?renderer=2d`）**一行未改**：立绘只上 3D。
 */
const props = withDefaults(
  defineProps<{
    rowCount: number
    colCount: number
    cells: BoardCanvasCell[]
    buildings?: BoardCanvasBuilding[]
    tokens?: BoardCanvasToken[]
    /** 可达格（页面按体力 + `moveCost` 算好；这里只负责高亮，不算规则）。 */
    reachable?: Array<{ rowNo: number; colNo: number }>
    /**
     * **作用范围**格（批次 82 / 契约 §79）：物品 / 技能释放时以释放点为中心、
     * 切比雪夫距离 ≤ 作用距离的格（**橙色**）。这里只负责上色，不算规则。
     */
    effectCells?: Array<{ rowNo: number; colNo: number }>
    /**
     * `reachable` 那一层的图例文字（批次 82 / 契约 §79.2）：
     * 移动模式 =「可达格」，物品 / 技能模式 =「可释放格」。
     */
    reachableLabel?: string
    /**
     * **本次移动的路径**（契约 §59.1 第 4 条）：页面用 `findPath` 算好后传进来。
     * 第一项是起点、最后一项是目标；这里只负责高亮（不算规则、不发请求）。
     */
    path?: PathStep[]
    /** 需要高亮的目标角色（选物品 / 技能 / 对话目标时传邻格角色）。 */
    targetCharacterIds?: string[]
    /** 批次 168 第 3 条：名字常驻显示的角色集合；其余默认隐藏，悬浮时才显示。 */
    nameVisibleIds?: string[]
    /** 请求进行中：暂时禁点（防连点重复发行动）。 */
    busy?: boolean
    /**
     * 当前渲染的是**第几章**的地图（契约 §64.2）。
     *
     * 只用于在画布上公布 `data-chapter-no`（冒烟断言"切章真的切了"用的只读标尺），
     * 渲染逻辑**不读它**——换章时整份 `/board` 数据都会变，这里不需要按章做任何特殊处理。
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

// ---------- 容器与状态 ----------

const hostRef = ref<HTMLDivElement | null>(null)
const canvasRef = ref<HTMLCanvasElement | null>(null)
const webglFailed = ref(false)
const errorText = ref('')

/** 缩放档位（滚轮改变；1 = 初始）。 */
const zoom = ref(1)
/** 相机水平旋转角（弧度；拖拽改变）。 */
const yaw = ref(Math.PI / 4)
/** 相机俯仰角（弧度；初始 45°）。 */
const pitch = ref(Math.PI / 4)

/** three 的模块句柄（动态 import 后缓存；卸载时置空）。 */
let THREE: typeof import('three') | null = null
let renderer: import('three').WebGLRenderer | null = null
let scene: import('three').Scene | null = null
let camera: import('three').PerspectiveCamera | null = null
let raycaster: import('three').Raycaster | null = null
let pointer: import('three').Vector2 | null = null
let resizeObserver: ResizeObserver | null = null
let rafId = 0
let needsRender = true

/** 最近一帧的时间戳（performance.now 口径）；每帧更新，供第二层动效的缓动 / 呼吸取「现在」。 */
let frameNow = 0

/**
 * 第二层动效（常驻「活着」+ 悬浮过渡）的逐帧状态。
 *
 * 什么时候排帧（渲染）：有当前行动者（光环呼吸 / 立绘轻浮动是常驻的）或悬浮过渡在途时，
 * `tick()` 每帧把 `needsRender` 置真；两者都没有时循环空转不算不画（保持按需渲染的纪律）。
 */
let currentRing: import('three').Mesh | null = null
let currentRingMaterial: import('three').MeshBasicMaterial | null = null
/** 当前行动者的 `campaignCharacterId`（用于把轻浮动加在它的立绘上；重建时刷新）。 */
let currentActorFxId: string | null = null
let hoveredTokenId: string | null = null
/** 每个棋子的动效状态：`campaignCharacterId` → 悬浮过渡 / 呼吸相位。 */
const tokenFx = new Map<string, TokenFx>()
/** 场景是否已建好（未建好时不接受 hover / 呼吸的排帧请求）。 */
let sceneLive = false

/** 场景里可被拾取的「格子平面」网格（每格一个不可见四边形，点击反算行列）。 */
let cellPickers: import('three').Mesh[] = []
/** 角色网格：`campaignCharacterId` → 网格（点击时反查）。 */
const tokenMeshes = new Map<string, import('three').Object3D>()

/**
 * 当前场景里「是建筑格」的集合（`row:col`）。
 *
 * `rebuildScene` 里填、移动动画里读：棋子站在建筑顶面时落点要抬高（`tokenBaseY`），
 * 逐格移动经过建筑格时同样按目标格的高度走，不能写死一个地面高度。
 */
let buildingCellKeys = new Set<string>()

/** 棋子脚下底座的落点高度：地面上是底座厚度一半，建筑格上再加建筑顶面高度。 */
function tokenBaseY(rowNo: number, colNo: number): number {
  return BASE_DISC_THICKNESS / 2 + (buildingCellKeys.has(rowNo + ':' + colNo) ? BUILDING_TOP_Y : 0)
}

/**
 * 立绘平面：`campaignCharacterId` → 平面网格。
 *
 * 单独一张表（而不是从 `tokenMeshes` 里翻子节点）：每帧要让它们朝向相机，走 Map 是 O(棋子数)，
 * 遍历场景树则要碰 4 万个实例格。
 */
const portraitPlanes = new Map<string, import('three').Mesh>()

/**
 * 批次 134 / D158：格类型贴图的**共享缓存**（码值 → `Texture`）。
 *
 * - **跨场景重建复用**：切战役 / 改尺寸 / 字典到位都会 `rebuildScene()`，
 *   每次都重新下载 8 张 PNG 是不可接受的，所以贴图挂在这里而不是挂在网格上；
 * - **不能在重建时释放**：`disposeObject` 会遍历旧场景并释放材质上的 `map`，
 *   那会把这份共享缓存一起释放掉（新场景拿到死纹理 → 地面变黑）。
 *   所以 `disposeMaterial` 用 `sharedCellTextures` 跳过它们，统一在 `teardown()` 里释放。
 */
const cellTextures = new Map<string, import('three').Texture>()
/** 共享贴图的身份集合（`disposeMaterial` 据此跳过，见上）。 */
const sharedCellTextures = new Set<import('three').Texture>()
/** 在途的贴图请求（同一码值只发一次；重复重建不会重复下载）。 */
const pendingCellTextures = new Set<string>()
/** 当前场景里「格类型 → 地面材质」（`syncCellTextures` 就地贴图用；重建时清空）。 */
const cellMaterials = new Map<string, import('three').MeshLambertMaterial>()
/** 当前场景里「格类型 → 地面 InstancedMesh」（仅调试 / 释放用）。 */
const typeMeshes = new Map<string, import('three').InstancedMesh>()
/**
 * 贴图**代**：`teardown()` 时 +1。
 *
 * 用途与 `buildGeneration` 不同——代数是「这次构建还算不算数」，纹理代是「组件还在不在」：
 * 贴图缓存是跨构建共享的，所以回调回来时不该因为「场景重建过」就丢弃，
 * 但**组件卸载后**必须丢弃并就地释放，否则漏 GPU 纹理。
 */
let cellTextureEpoch = 0

/**
 * 迷雾贴图（批次 160 / D176；契约 §150.2）：**跨场景重建复用**的一张雾贴图。
 *
 * 与格类型贴图同一套生命周期纪律（见 {@link cellTextures}）：重建不释放、卸载才释放，
 * 并登记进 `sharedCellTextures`，免得 `disposeMaterial` 在重建时把它当成立绘贴图释放掉。
 */
let fogMistTexture: import('three').Texture | null = null

/**
 * 每个格心在 canvas CSS 盒子里的坐标（row-major 的 `[x0,y0,x1,y1,…]`）。
 *
 * 只在格数 ≤ `MAX_PUBLISHED_CELL_CENTERS` 时算；模板把它序列化成 `data-cell-centers`。
 * 这是**渲染几何的只读标尺**，不参与点击判定——点击仍走 `Raycaster` 的真实拾取路径。
 */
const cellCenters = ref<number[]>([])

/**
 * 所有气泡折行后的**总行数**，公布到 `data-speech-bubble-lines`（批次 147 追加）。
 * 判据意义同 2D 渲染器：`Σ ceil(字数 / 每行上限)`，被截断时恒为 1（用户要求不截断）。
 */
const speechBubbleLineCount = computed(() =>
  (props.tokens ?? []).reduce((sum, token) => {
    const bubbleText = (token.speechBubbleText ?? '').trim()
    return bubbleText === '' ? sum : sum + wrapSpeechBubbleText(bubbleText).length
  }, 0)
)

/**
 * 场景**构建代数**：每重建一次 +1，组件卸载时也 +1。
 *
 * 为什么用一个代数而不是一个 `disposed` 布尔：贴图是**异步**载入的，回调回来时场景可能已经
 * 重建过（切换战役、字典到位触发重建、改尺寸）——布尔只能表达"销毁了没有"，
 * 表达不了"我这次构建还算不算数"。代数对不上就说明这批平面已经作废：
 * 回调里**就地 `dispose()` 掉那张贴图然后直接返回**，既不挂到已废弃的网格上，也不漏纹理内存。
 */
let buildGeneration = 0

/**
 * 立绘平面的高度（世界单位；1 格 = 1 单位）。
 *
 * 取 0.9：够看清一张脸，又不至于横跨到相邻格把别人的棋子挡住。
 */
const PORTRAIT_HEIGHT = 0.9

/**
 * 立绘平面中心的高度：**立绘直接站在格子地面上**（底边贴地，跨度 0 ~ 0.9）。
 *
 * 返工（用户 2026-11-01 手测反馈「立绘下面不需要这种模型，直接把立绘放在地图上即可」）：
 * 原来立绘悬在胶囊体 + 头部之上（中心 1.25），现在角色模型整个删掉，
 * 立绘改成「站在地上」——所以中心 = 高度的一半，再抬高一个底座片的厚度。
 */
const PORTRAIT_CENTER_Y = PORTRAIT_HEIGHT / 2 + 0.02

/**
 * 底座片厚度（世界单位）。**很薄**：它只是"脚下的一圈颜色"，不是模型。
 *
 * 为什么仍然要有它（而不是纯立绘）：
 * 1. 它是**拾取兜底**——立绘贴图异步载入、失败时平面一直不可见，没有底座就会出现
 *    「这个棋子点不到」；
 * 2. 它是**图例的唯一落点**——图例写着「NPC 红 / 玩家角色 蓝 / 当前行动者 橙」，
 *    这三个颜色现在只能画在底座上（模型没了）。
 */
const BASE_DISC_THICKNESS = 0.04

/** 底座片半径（略小于一格，避免跨格看起来像占了两个格子）。 */
const BASE_DISC_RADIUS = 0.3

/**
 * 名字 Sprite 的高度（调整）。
 *
 * 立绘现在占 0 ~ 0.9，名字抬到 **1.35**（立绘顶上留一点空），否则会插在立绘中间来回闪；
 * 同时与相邻棋子的名字拉开一点竖向距离（相邻两格的名字本来就会在屏幕上挤，抬一点少压脸）。
 */
const LABEL_CENTER_Y = 1.35

/**
 * 头顶对话气泡的高度（批次 147 / 契约 §139）：名字在 {@link LABEL_CENTER_Y}，
 * 气泡再往上抬 0.28 个世界单位（1 格 = 1 单位）——刚好让气泡底边的小尾巴搭在名字上方，
 * 又不至于高到相机拉远时跑出画面。
 */
const SPEECH_BUBBLE_LIFT = 0.28

/**
 * 气泡文本折行由共享模块 `./speechBubbleText` 提供（2D / 3D 同一规则、同一阈值）。
 * 用户 2026-12-03 追加要求：**不截断**，显示全文；长句折行，气泡高度随行数增长。
 */

/**
 * 气泡 sprite 的世界缩放（每像素）：比名字的 {@link LABEL_BASE_SCALE} 小一圈——
 * 气泡带内边距、又要横着排 12 个字，用名字的缩放会直接盖住三四个格子。
 */
const SPEECH_BUBBLE_BASE_SCALE = 0.0035

/** 立绘平面相对棋子的水平偏移：0 = 与棋子同轴（正对相机时不会挡住自己）。 */
const PORTRAIT_OFFSET_X = 0

/** 逻辑尺寸（世界单位）：一格 = 1 × 1。 */
const worldWidth = computed(() => Math.max(1, props.colCount))
const worldDepth = computed(() => Math.max(1, props.rowCount))

/**
 * 生效建筑里的**入口格**（批次 121 / 用户反馈第 2 条：桌面要显著标出入口）。
 *
 * 数据源与后端 MOVE 的建筑入口规则**同一份**（`/board.buildings[].cells[].isEntrance`）。
 * 这里只负责画标记 + 在画布上公布 `data-entrance-count`（只读标尺，不参与任何业务判定）：
 * 前端**不重复判定**进出建筑（后端 40909 / 40910 / 40911），所以漏画/多画只影响可读性。
 */
const entranceCells = computed<Array<{ rowNo: number; colNo: number }>>(() => {
  const list: Array<{ rowNo: number; colNo: number }> = []
  for (const building of props.buildings ?? []) {
    for (const cell of building.cells ?? []) {
      if (cell.isEntrance === 1) {
        list.push({ rowNo: cell.rowNo, colNo: cell.colNo })
      }
    }
  }
  return list
})

/** 入口格数量（模板公布到 `data-entrance-count`；冒烟据此断言 3D 真画了入口）。 */
const entranceCount = computed(() => entranceCells.value.length)

/**
 * 迷雾分类结果（批次 148 / 契约 §140.5）。
 *
 * **唯一实现**在 `visionFog.ts`：2D / 3D 两个渲染器共用同一份 `stateAt(row, col)`，
 * 避免两边折出不同的格数（`data-fog-*` 判据会先红）。
 */
const fogGrid = computed(() => decodeVision(props.vision, props.rowCount, props.colCount))

// ---------- 坐标换算（与 2D 版本一致） ----------

/** 行列 → 世界坐标（格中心；第 0 行在 -Z 远端）。 */
function worldX(colNo: number): number {
  return colNo - (props.colCount - 1) / 2
}
function worldZ(rowNo: number): number {
  return rowNo - (props.rowCount - 1) / 2
}

// ---------- 颜色（界面 chrome，不是字典枚举色） ----------

/** 缺格 / 缺字典色时的地面兜底色（界面 chrome，不是枚举色）。 */
const COLOR_FLOOR = 0xe9edf2
/** 批次 134 / D158：字典 `MAP_CELL_TYPE` 改成 8 码值后，默认格 = GRASS（草地）。 */
const DEFAULT_CELL_TYPE = 'GRASS'
const COLOR_BLOCKED = 0xb9c2cf
const COLOR_REACHABLE = 0x22c55e
/** 作用范围（批次 82 / 契约 §79）：橙色，与「可释放格」的绿分开。 */
const COLOR_EFFECT = 0xf97316
/** 本次移动路径：与可达格用不同色，一眼能分清「能走」与「要走这条」。 */
const COLOR_PATH = 0x2563eb
const COLOR_BUILDING_DESTROYED = 0xcbd5e1

/**
 * 建筑块**顶面**的世界高度（块高 0.5、中心 y = 0.31 -> 顶面 0.56）。
 *
 * 批次 123，2026-11-23 用户口径：「角色在建筑中时，不要让建筑格挡住角色」。
 * 棋子原本一律站在 y = 0（地面），走进建筑格就会被那块 0.5 高的方块埋掉半个身子。
 * 所以站在建筑格上的棋子整组抬到顶面（= 站在建筑上），与入口标记 0.62 同源。
 */
const BUILDING_TOP_Y = 0.56
const COLOR_TOKEN_NPC = 0xef4444
const COLOR_TOKEN_PLAYER = 0x3b82f6
// （D164，契约 §134）固定物建筑：场景物件用石灰色，与人物分开
const COLOR_TOKEN_BUILDING = 0x78716c
const COLOR_TOKEN_CURRENT = 0xf59e0b
const COLOR_BG = 0xf4f6fa
/**
 * 迷雾配色（批次 148 / 契约 §140.5 的三态；**批次 160 / D176 把「黑块」换成「雾」**，
 * 口径见契约 §150 / 业务规则 §91）。与 2D 渲染器同一套色值，两处一起改。
 * - 未探索 = **不透明雾**（薄板盖住这一格，地形仍然什么都看不到）；
 * - 已探索 = **半透明雾**（地形与建筑轮廓从雾里透出来）。
 *
 * 雾的质感来自 {@link makeFogMistTexture} 生成的贴图（径向雾团 + 淡噪理），
 * 再叠一层按格坐标确定的亮度抖动（{@link fogShadeAt}）——同一张贴图不会看出「一格一格的复制感」。
 */
const COLOR_FOG_MIST = 0x93a7b8
/** 迷雾视觉风格的可验证标尺值（契约 §150.3）：与 2D 的 FOG_STYLE 必须相同。 */
const FOG_STYLE = 'mist'
const FOG_EXPLORED_OPACITY = 0.46
/**
 * 未探索格里那层**极淡地形轮廓**的不透明度（批次 161 / 契约 §151 R2）。
 * 与 2D 的 FOG_GHOST_ALPHA 同一个取值：只给「那边不是空的」这一层暗示，不透出具体地形。
 */
const FOG_GHOST_OPACITY = 0.34
/**
 * 幽灵地形色向雾色靠拢的比例（与 2D 的 FOG_GHOST_DESATURATE 同值）。
 *
 * **为什么必须靠拢**：直接用地形原色会把整片未探索区染成绿色（2D 实测过），
 * 读起来是「绿色雾」而不是「雾里的地形」。靠拢后仍保留地形间差异，色相留在雾的冷灰蓝里。
 */
const FOG_GHOST_DESATURATE = 0.72
/**
 * 幽灵地形薄板的高度：必须**高于**雾板（FOG_PLANE_Y = 0.09）。
 *
 * 为什么：未探索格的雾板是**不透明**的（信息量要求），幽灵地形若在它下面会被整块盖掉、
 * 一点都看不见。抬到雾板之上，才符合「极淡地形轮廓浮在雾面上」的观感（与 2D 一致）。
 */
const FOG_GHOST_PLANE_Y = 0.12
/** 雾贴图边长（像素）。256 够软，也不至于每格一张 1K 图拖慢首次重建。 */
const FOG_TEXTURE_SIZE = 256
/** 迷雾薄板的高度：略高于地面顶面（0.04）与拾取平面（0.07），低于建筑顶面（0.56）。 */
const FOG_PLANE_Y = 0.09

// ---------- 建筑入口标记（批次 121 / 用户反馈第 2 条）----------

/** 入口菱形：亮青色（在偏蓝的建筑块上仍然跳出来）。 */
const COLOR_ENTRANCE_DIAMOND = 0x22d3ee
/** 入口光环：琥珀色（与菱形成对比，远处也看得见）。 */
const COLOR_ENTRANCE_RING = 0xf59e0b
/** 菱形边长（世界单位；1 格 = 1 单位，0.44 ≈ 半格，不会被邻格误读成地形）。 */
const ENTRANCE_DIAMOND_SIZE = 0.44
const ENTRANCE_RING_INNER = 0.3
const ENTRANCE_RING_OUTER = 0.4
/** 建筑块顶面在 y ≈ 0.56（块高 0.5、中心 0.31），标记全部再抬高一点，免得被块盖住。 */
const ENTRANCE_MARK_Y = 0.62
const ENTRANCE_RING_Y = 0.6
/** 悬浮「入口」文字的高度（在菱形上方留一段空隙）。 */
const ENTRANCE_LABEL_Y = 1.0
/** 入口标签相对棋子名字 sprite 的放大倍数（名字按侧栏口径调得很小，入口要更大才好读）。 */
const ENTRANCE_LABEL_SCALE = 1.6

// ---------- ：地面几何 / 格类型色 / 明暗 ----------

/**
 * 地面薄板尺寸（世界单位；1 格 = 1 单位）。
 *
 * 比格距略小 → 格与格之间留 0.06 的缝隙，侧面能看到 0.08 的厚度（立体感）；
 * 位置仍在 `y = 0`（盒体中心），所以顶面在 `y = +0.04`、底面在 `y = -0.04`。
 * 拾取平面在 `y = 0.07` 仍是最高的一层（点格 / 右键详情不受影响）。
 */
const CELL_BOX_WIDTH = 0.94
const CELL_BOX_HEIGHT = 0.08
const CELL_BOX_DEPTH = 0.94

/**
 * 公布格心屏幕坐标的**格数上限**（体积纪律，与 `/board.cells[]` 200×200 同源）。
 *
 * 3D 是透视投影，格心像素坐标不能用 2D 的「origin + halfW」线性公式算；
 * 于是把「每个格心在 canvas CSS 盒子里的坐标」直接算出来公布在
 * `data-cell-centers`（row-major 的 `[x0,y0,x1,y1,…]`）。这是**渲染几何的只读标尺**，
 * 与 2D 画布公布 `data-origin-x / half-w / scale` 是同一用途（点格判据据此算点击位置）。
 * 超过这个格数就不公布（大图本来也不需要脚本逐格点）；刷新只在 `renderFrame` 里发生，
 * 相机一变 `needsRender` 就置真，标尺随之重建，不会读到过期投影。
 */
const MAX_PUBLISHED_CELL_CENTERS = 100

/** 棋盘格明暗（±4%）：只作用在「格类型色」上，避免整片同色死板；高亮色保持可辨识的纯色。 */
const CELL_SHADE_EVEN = 1.04
const CELL_SHADE_ODD = 0.96

/**
 * 把 `#rrggbb` 解析成 three 的数值色；解析不了返回 `null`（调用方回退 `COLOR_FLOOR`）。
 *
 * 为什么要自己解析：`dict.color()` 返回的是字典里存的字符串（`#RRGGBB`），而
 * `InstancedMesh.setColorAt` 吃 `THREE.Color`；本仓库的 three shim 只声明了 `setHex(number)`。
 */
function parseHexColor(value: string | undefined | null): number | null {
  if (!value) {
    return null
  }
  const match = /^#?([0-9a-f]{6})$/i.exec(value.trim())
  return match ? Number.parseInt(match[1], 16) : null
}

/** 按格类型取字典色（与 2D 的 `cellColor()` **同一真源**）；取不到用 `COLOR_FLOOR` 兜底。 */
function cellTypeColor(cellType: string | null | undefined): number {
  const fromDict = parseHexColor(dict.color('MAP_CELL_TYPE', cellType ?? DEFAULT_CELL_TYPE))
  return fromDict ?? COLOR_FLOOR
}

/**
 * 把地形色向雾色靠拢（批次 161 / 契约 §151 R2；与 2D 的 ghostTint 同一算法）。
 *
 * 不做这一步的后果是实测过的：整片未探索草地会把雾染成绿色。
 * 靠拢后地形之间的差异仍在（那是轮廓的来源），但整体色相留在雾的冷灰蓝里。
 */
function ghostTint(hex: number): number {
  const k = FOG_GHOST_DESATURATE
  const mix = (from: number, to: number): number => Math.round(from * (1 - k) + to * k)
  const r = mix((hex >> 16) & 0xff, (COLOR_FOG_MIST >> 16) & 0xff)
  const g = mix((hex >> 8) & 0xff, (COLOR_FOG_MIST >> 8) & 0xff)
  const b = mix(hex & 0xff, COLOR_FOG_MIST & 0xff)
  return (r << 16) | (g << 8) | b
}

/** 亮度微调（±4%）：逐通道缩放并夹到 0~255，返回新的数值色。 */
function shadeColor(hex: number, factor: number): number {
  const clamp = (value: number): number => Math.max(0, Math.min(255, Math.round(value)))
  const r = clamp(((hex >> 16) & 0xff) * factor)
  const g = clamp(((hex >> 8) & 0xff) * factor)
  const b = clamp((hex & 0xff) * factor)
  return (r << 16) | (g << 8) | b
}

// ---------- 批次 134 / D158：格类型贴图（加载 / 缓存 / 就地更新） ----------

/**
 * 把一张贴图**就地**贴到某类型的材质上。
 *
 * 三个动作缺一不可：`map` 换成贴图、`color` 改白（最终色 = `color × 实例色 × map`，
 * 底色留着字典色会把贴图整体染色）、`needsUpdate` 置真（three 是惰性的，不置真不重编 shader）。
 * 之后再 `needsRender = true`，让按需渲染的循环画下一帧。
 */
function applyCellTexture(
  material: import('three').MeshLambertMaterial,
  texture: import('three').Texture
): void {
  material.map = texture
  material.color.setHex(0xffffff)
  material.needsUpdate = true
  needsRender = true
}

/**
 * 异步拉一张格类型贴图（**同一码值只拉一次**）。
 *
 * 静默降级的三种情形（都不抛异常、不弹提示）：
 * 1. 地址表里没有这个码值 → 调用方压根不会进来；
 * 2. `TextureLoader` 失败（404 / 网络断 / 图损坏）→ 什么都不做，材质保持字典色；
 * 3. 回调回来时组件已卸载（纹理代对不上）→ 就地 `dispose()` 并丢弃。
 */
function loadCellTexture(cellType: string, url: string): void {
  if (cellTextures.has(cellType) || pendingCellTextures.has(cellType) || !THREE) {
    return
  }
  const THREE_ = THREE
  const loader = new THREE_.TextureLoader()
  const epoch = cellTextureEpoch
  pendingCellTextures.add(cellType)
  loader.load(
    url,
    (texture) => {
      pendingCellTextures.delete(cellType)
      if (epoch !== cellTextureEpoch) {
        // 组件已卸载：缓存已清空，这张贴图没人要了
        texture.dispose()
        return
      }
      // 默认素材是 sRGB PNG：不声明的话贴到地上会整体偏暗
      texture.colorSpace = THREE_.SRGBColorSpace
      texture.needsUpdate = true
      cellTextures.set(cellType, texture)
      sharedCellTextures.add(texture)
      // 场景可能已重建过：给**当前**那一份材质贴（没有就等下次 rebuild 时按缓存贴）
      const material = cellMaterials.get(cellType)
      if (material) {
        applyCellTexture(material, texture)
      }
    },
    undefined,
    () => {
      // 载入失败：静默保持字典色（格类型图片只是好看，缺了地图照常可读可点）
      pendingCellTextures.delete(cellType)
    }
  )
}

/**
 * 让当前场景的地面材质与贴图缓存对齐：有缓存就地贴，没有就发起一次加载。
 *
 * 在 `rebuildScene()` 末尾调用一次；贴图异步到货后**不再重建场景**（见 {@link loadCellTexture}）。
 */
function syncCellTextures(): void {
  const urls = cellImages.state.urls
  for (const [cellType, material] of cellMaterials) {
    const cached = cellTextures.get(cellType)
    if (cached) {
      applyCellTexture(material, cached)
      continue
    }
    const url = urls[cellType]
    if (url) {
      loadCellTexture(cellType, url)
    }
  }
}

/**
 * 生成一张「雾」贴图（批次 160 / D176；契约 §150.2）。
 *
 * 画法（顺序不能反）：① 雾色铺底；② 几团白色径向渐变（雾团）；③ 几团更暗的径向渐变（雾的厚度差）。
 * 不做成完全均匀的色块，否则 3D 上看就是一块灰板；但也不能太花，不然一格一格看得出花纹。
 *
 * 贴图挂在**模块级**缓存上（`fogMistTexture`），重建场景时复用、卸载时释放：
 * 每次重建都新建一张 256×256 的 canvas 贴图是纯浪费（重建很频繁）。
 */
function makeFogMistTexture(THREE_: typeof import('three')): import('three').Texture | null {
  if (typeof document === 'undefined') {
    return null
  }
  const size = FOG_TEXTURE_SIZE
  const canvas = document.createElement('canvas')
  canvas.width = size
  canvas.height = size
  const ctx = canvas.getContext('2d')
  if (!ctx) {
    return null
  }
  ctx.fillStyle = '#93a7b8'
  ctx.fillRect(0, 0, size, size)
  // 雾团：固定的一组位置（不用随机数，保证每次重建同一张图，观感稳定）
  const lights: Array<[number, number, number, string]> = [
    [0.3, 0.28, 0.46, 'rgba(255, 255, 255, 0.5)'],
    [0.72, 0.36, 0.4, 'rgba(255, 255, 255, 0.38)'],
    [0.46, 0.74, 0.44, 'rgba(240, 248, 255, 0.34)'],
    [0.86, 0.82, 0.3, 'rgba(255, 255, 255, 0.26)']
  ]
  for (const [cx, cy, radius, color] of lights) {
    const gradient = ctx.createRadialGradient(cx * size, cy * size, 0, cx * size, cy * size, radius * size)
    gradient.addColorStop(0, color)
    gradient.addColorStop(1, 'rgba(255, 255, 255, 0)')
    ctx.fillStyle = gradient
    ctx.fillRect(0, 0, size, size)
  }
  // 厚度差：两团更暗的雾，让整片雾不至于「越往中间越白」
  const shadows: Array<[number, number, number]> = [
    [0.18, 0.72, 0.42],
    [0.62, 0.12, 0.36]
  ]
  for (const [cx, cy, radius] of shadows) {
    const gradient = ctx.createRadialGradient(cx * size, cy * size, 0, cx * size, cy * size, radius * size)
    gradient.addColorStop(0, 'rgba(74, 94, 116, 0.26)')
    gradient.addColorStop(1, 'rgba(74, 94, 116, 0)')
    ctx.fillStyle = gradient
    ctx.fillRect(0, 0, size, size)
  }
  const texture = new THREE_.CanvasTexture(canvas)
  texture.colorSpace = THREE_.SRGBColorSpace
  texture.needsUpdate = true
  return texture
}

/**
 * 某一格迷雾的亮度抖动（0.94~1.06，按格坐标确定）。
 *
 * 为什么要它：所有格共用一张雾贴图，若每格亮度一样，平铺出来就是规则的重复花纹。
 * 按 (row + col) 的奇偶与行列偏移给一点点差异，相邻格就看不出「复制」。
 */
function fogShadeAt(rowNo: number, colNo: number): number {
  const wobble = ((rowNo * 7 + colNo * 13) % 5) / 5
  return 0.94 + wobble * 0.12
}

// ---------- 场景搭建 ----------

/** 建一张格子地面 + 建筑 + 角色（重建时整场清空，格子数少，代价可接受）。 */
function rebuildScene(): void {
  if (!THREE || !scene) {
    return
  }
  // 清空旧内容
  for (const child of [...scene.children]) {
    scene.remove(child)
    disposeObject(child)
  }
  cellPickers = []
  tokenMeshes.clear()
  portraitPlanes.clear()
  // D184：旧场景的临时表演精灵已随上面 `disposeObject` 释放，这里只清引用（页面层下一帧会重建）。
  fxObjects.clear()
  fxTouchedTokens.clear()
  tokenFx.clear()
  currentRing = null
  currentRingMaterial = null
  currentActorFxId = null
  hoveredTokenId = null
  sceneLive = true
  clearFxDataset()
  portraitPlaneCount.value = 0
  // 批次 134：这两个 Map 指向的是**旧场景**的材质 / 网格（下面 `disposeObject` 会释放它们），
  // 必须先清空，否则「贴图到货」的回调会往已释放的材质上写 map。贴图缓存本身不清（跨场景复用）。
  cellMaterials.clear()
  typeMeshes.clear()
  // 旧一代的贴图回调若还在路上，回来时会发现代数对不上 → 自行释放并丢弃
  buildGeneration += 1
  const generation = buildGeneration

  const THREE_ = THREE

  // （批次 148 / 契约 §140.5）迷雾分类结果：整场重建共用这一份（地面 / 拾取面 / 建筑 / 棋子都读它）。
  const fog = fogGrid.value

  // 光照：一盏环境光 + 一盏方向光（不投阴影）
  scene.add(new THREE_.AmbientLight(0xffffff, 0.85))
  const dir = new THREE_.DirectionalLight(0xffffff, 0.7)
  dir.position.set(6, 12, 8)
  scene.add(dir)

  // 格子：**按格类型分组**的 InstancedMesh（批次 134 / D158：图片优先、字典色兜底）
  //   - 每类型一个 InstancedMesh + 一份 MeshLambertMaterial（`map` 是材质属性，同材质只能共用一张图）；
  //   - 实例数不涨：总实例仍是 rowCount × colCount；draw call = 1 + 出现的格类型数（≤ 8）；
  //   - 被高亮覆盖的格不分组，集中进一个纯色 InstancedMesh，按原有优先级上色（观感不变）。
  const cellGeo = new THREE_.BoxGeometry(CELL_BOX_WIDTH, CELL_BOX_HEIGHT, CELL_BOX_DEPTH)
  const total = props.rowCount * props.colCount
  if (total > 0) {
    const dummy = new THREE_.Object3D()
    const color = new THREE_.Color()
    const reachableSet = new Set(props.reachable.map((c) => `${c.rowNo}:${c.colNo}`))
    const effectSet = new Set((props.effectCells ?? []).map((c) => `${c.rowNo}:${c.colNo}`))
    const pathSet = new Set(props.path.map((c) => `${c.rowNo}:${c.colNo}`))
    const cellMap = new Map<string, BoardCanvasCell>()
    for (const cell of props.cells) {
      cellMap.set(`${cell.rowNo}:${cell.colNo}`, cell)
    }

    /**
     * 高亮层的覆盖色（优先级与改造前**逐条一致**）：本次路径 > 作用范围 > 可达格/可释放格 > 不可通行。
     * 返回 `null` = 这一格没有高亮，按**格类型**画（贴图 / 字典色）。
     *
     * 抽成函数是因为要跑两遍：第一遍数格子定 InstancedMesh 的 count，第二遍才填矩阵与颜色。
     */
    function highlightColorOf(key: string): number | null {
      if (pathSet.has(key)) {
        // 路径优先于可达格（同一格可能两色都命中；用户当前关心的是「要走这条」）
        return COLOR_PATH
      }
      if (effectSet.has(key)) {
        // 批次 82 / 契约 §79：作用范围覆盖绿色那一层（橙色更醒目，且它才是「打到哪里」）
        return COLOR_EFFECT
      }
      if (reachableSet.has(key)) {
        return COLOR_REACHABLE
      }
      // 2026-12-05 用户反馈：不可通行格（如水 / 障碍）不能整格涂成灰——地形本身是信息。
      // 这里不再把 passable !== 1 当成高亮色；改为「照常画地形 + 另加一层半透明蒙层」。
      return null
    }

    // ① 先数一遍：每个格类型各几格、被高亮的共几格、两张迷雾蒙层各几格
    //    （InstancedMesh 的 count 建时就要定死）。
    const typeCounts = new Map<string, number>()
    // （批次 161 / 契约 §151 R2）未探索格的幽灵地形：按格类型计数，单独一层极淡薄板。
    const ghostCounts = new Map<string, number>()
    let highlightCount = 0
    let blockedCount = 0
    let hiddenCount = 0
    let exploredCount = 0
    for (let rowNo = 0; rowNo < props.rowCount; rowNo++) {
      for (let colNo = 0; colNo < props.colCount; colNo++) {
        // （批次 148 / 契约 §140.5）未探索格：地面与高亮都不建，只进黑幕蒙层。
        const fogState = fog.stateAt(rowNo, colNo)
        if (fogState === 0) {
          hiddenCount += 1
          // （批次 161 / 契约 §151 R2）未探索格也要有一份「幽灵地形」：按格类型分组，
          // 画在雾**之下**、用很低的不透明度——只看得出「那边不是空的」。
          const ghostType = cellMap.get(`${rowNo}:${colNo}`)?.cellType ?? DEFAULT_CELL_TYPE
          ghostCounts.set(ghostType, (ghostCounts.get(ghostType) ?? 0) + 1)
          continue
        }
        if (fogState === 1) {
          exploredCount += 1
        }
        const key = `${rowNo}:${colNo}`
        const cell = cellMap.get(key)
        // 已探索格不做高亮（可达格 / 路径 / 作用范围只对当前可见格有意义）。
        if (fogState === 2 && highlightColorOf(key) !== null) {
          highlightCount += 1
          continue
        }
        const cellType = cell?.cellType ?? DEFAULT_CELL_TYPE
        typeCounts.set(cellType, (typeCounts.get(cellType) ?? 0) + 1)
        if ((cell?.passable ?? 1) !== 1) {
          blockedCount += 1
        }
      }
    }

    // ② 每个格类型一个 InstancedMesh：材质底色 = 该类型的**字典色**（贴图到货后再改白 + 贴图）
    const typeCursor = new Map<string, number>()
    /**
     * 棋盘格明暗：**乘在实例色上**（材质底色已承担「字典色 / 贴图」），
     * 所以「纯色兜底」与「贴图」两种状态都带同一点明暗，不会一边死平一边有起伏。
     *
     * 亮格取纯白（`×1`），暗格取 `CELL_SHADE_ODD / CELL_SHADE_EVEN`——
     * 这样两档的**比值**恰好等于改造前 `±4%` 的对比度（≈ 8%），不会因为
     * 「把绝对亮度搬到材质上」而把棋盘格压得几乎看不见。
     */
    const shadeEven = 0xffffff
    const shadeOdd = shadeColor(0xffffff, CELL_SHADE_ODD / CELL_SHADE_EVEN)
    for (const [cellType, count] of typeCounts) {
      const material = new THREE_.MeshLambertMaterial({ color: cellTypeColor(cellType) })
      const mesh = new THREE_.InstancedMesh(cellGeo, material, count)
      mesh.userData.cellType = cellType
      typeCursor.set(cellType, 0)
      cellMaterials.set(cellType, material)
      typeMeshes.set(cellType, mesh)
      scene.add(mesh)
    }

    // ③ 高亮格：一个纯色 InstancedMesh（颜色走实例色，与改造前同一套色值与优先级）
    let highlightMesh: import('three').InstancedMesh | null = null
    if (highlightCount > 0) {
      highlightMesh = new THREE_.InstancedMesh(
        cellGeo,
        new THREE_.MeshLambertMaterial({ color: 0xffffff }),
        highlightCount
      )
      scene.add(highlightMesh)
    }
    let highlightCursor = 0

    // ④ 两张迷雾蒙层（批次 148 / 契约 §140.5 的三态；批次 160 / D176 换成「雾」）：
    //    未探索 = 不透明雾板，已探索 = 半透明雾板。两者都是「一格一个实例」的 InstancedMesh，
    //    4 万格也只有各 1 次 draw call；雾贴图只有一张，跨重建复用（fogMistTexture）。
    if (!fogMistTexture) {
      fogMistTexture = makeFogMistTexture(THREE_)
      if (fogMistTexture) {
        sharedCellTextures.add(fogMistTexture)
      }
    }
    // （批次 161 / 契约 §151 R2）幽灵地形层：每格类型一个极淡薄板，画在雾**之下**。
    // 目的是「那边不是空的」这一层暗示，不是「透出地图」——所以不透明度压得很低。
    const ghostMeshes = new Map<string, import('three').InstancedMesh>()
    const ghostCursor = new Map<string, number>()
    for (const [ghostType, count] of ghostCounts) {
      const mesh = new THREE_.InstancedMesh(
        cellGeo,
        new THREE_.MeshBasicMaterial({
          color: ghostTint(cellTypeColor(ghostType)),
          transparent: true,
          opacity: FOG_GHOST_OPACITY,
          depthWrite: false
        }),
        count
      )
      ghostMeshes.set(ghostType, mesh)
      ghostCursor.set(ghostType, 0)
      scene.add(mesh)
    }

    let hiddenMesh: import('three').InstancedMesh | null = null
    if (hiddenCount > 0) {
      hiddenMesh = new THREE_.InstancedMesh(
        cellGeo,
        new THREE_.MeshBasicMaterial(
          fogMistTexture
            ? { color: 0xffffff, map: fogMistTexture }
            : { color: COLOR_FOG_MIST }
        ),
        hiddenCount
      )
      scene.add(hiddenMesh)
    }
    let exploredMesh: import('three').InstancedMesh | null = null
    if (exploredCount > 0) {
      exploredMesh = new THREE_.InstancedMesh(
        cellGeo,
        new THREE_.MeshBasicMaterial({
          color: fogMistTexture ? 0xffffff : COLOR_FOG_MIST,
          map: fogMistTexture ?? undefined,
          transparent: true,
          opacity: FOG_EXPLORED_OPACITY,
          depthWrite: false
        }),
        exploredCount
      )
      scene.add(exploredMesh)
    }
    // 不可通行蒙层（2026-12-05）：地形照画，这一层只做「走不过去」的视觉标记。
    let blockedMesh: import('three').InstancedMesh | null = null
    if (blockedCount > 0) {
      blockedMesh = new THREE_.InstancedMesh(
        cellGeo,
        new THREE_.MeshBasicMaterial({
          color: COLOR_BLOCKED,
          transparent: true,
          opacity: 0.42,
          depthWrite: false
        }),
        blockedCount
      )
      scene.add(blockedMesh)
    }
    let blockedCursor = 0
    let hiddenCursor = 0
    let exploredCursor = 0

    // ⑤ 填矩阵 / 颜色：每格只 set 一次 matrix（实例数 = 格数，没有额外开销）
    for (let rowNo = 0; rowNo < props.rowCount; rowNo++) {
      for (let colNo = 0; colNo < props.colCount; colNo++) {
        const fogState = fog.stateAt(rowNo, colNo)
        if (fogState === 0) {
          // 幽灵地形：极淡地形色浮在雾板之上（雾板不透明，压下面会完全看不见）
          const ghostType = cellMap.get(`${rowNo}:${colNo}`)?.cellType ?? DEFAULT_CELL_TYPE
          const ghostMesh = ghostMeshes.get(ghostType)
          if (ghostMesh) {
            const ghostIndex = ghostCursor.get(ghostType) ?? 0
            ghostCursor.set(ghostType, ghostIndex + 1)
            dummy.position.set(worldX(colNo), FOG_GHOST_PLANE_Y, worldZ(rowNo))
            dummy.updateMatrix()
            ghostMesh.setMatrixAt(ghostIndex, dummy.matrix)
          }
          if (hiddenMesh) {
            dummy.position.set(worldX(colNo), FOG_PLANE_Y, worldZ(rowNo))
            dummy.updateMatrix()
            hiddenMesh.setMatrixAt(hiddenCursor, dummy.matrix)
            // 每格一点点亮度差：同一张雾贴图平铺时不会读成「复制花纹」（见 fogShadeAt）
            color.setHex(shadeColor(0xffffff, fogShadeAt(rowNo, colNo)))
            hiddenMesh.setColorAt(hiddenCursor, color)
            hiddenCursor += 1
          }
          continue
        }
        dummy.position.set(worldX(colNo), 0, worldZ(rowNo))
        dummy.updateMatrix()
        const key = `${rowNo}:${colNo}`
        const cell = cellMap.get(key)
        const highlight = fogState === 2 ? highlightColorOf(key) : null
        if (highlight !== null) {
          if (highlightMesh) {
            highlightMesh.setMatrixAt(highlightCursor, dummy.matrix)
            color.setHex(highlight)
            highlightMesh.setColorAt(highlightCursor, color)
            highlightCursor += 1
          }
          continue
        }
        const cellType = cell?.cellType ?? DEFAULT_CELL_TYPE
        const mesh = typeMeshes.get(cellType)
        if (!mesh) {
          // 理论上不会发生（typeCounts 与 cellMap 同源）；真发生就跳过这一格，不崩
          continue
        }
        const index = typeCursor.get(cellType) ?? 0
        typeCursor.set(cellType, index + 1)
        mesh.setMatrixAt(index, dummy.matrix)
        color.setHex((rowNo + colNo) % 2 === 0 ? shadeEven : shadeOdd)
        mesh.setColorAt(index, color)
        if (fogState === 2 && (cell?.passable ?? 1) !== 1 && blockedMesh) {
          // 蒙层抬高一点，避免与地面共面闪烁；地形贴图仍可见
          dummy.position.set(worldX(colNo), 0.07, worldZ(rowNo))
          dummy.updateMatrix()
          blockedMesh.setMatrixAt(blockedCursor, dummy.matrix)
          blockedCursor += 1
        }
        if (fogState === 1 && exploredMesh) {
          // 雾层单独一块薄板，位置与地面错开（避免共面闪烁）。
          dummy.position.set(worldX(colNo), FOG_PLANE_Y, worldZ(rowNo))
          dummy.updateMatrix()
          exploredMesh.setMatrixAt(exploredCursor, dummy.matrix)
          color.setHex(shadeColor(0xffffff, fogShadeAt(rowNo, colNo)))
          exploredMesh.setColorAt(exploredCursor, color)
          exploredCursor += 1
        }
      }
    }

    if (blockedMesh) {
      blockedMesh.instanceMatrix.needsUpdate = true
    }
    for (const mesh of typeMeshes.values()) {
      mesh.instanceMatrix.needsUpdate = true
      if (mesh.instanceColor) {
        mesh.instanceColor.needsUpdate = true
      }
    }
    if (highlightMesh) {
      highlightMesh.instanceMatrix.needsUpdate = true
      if (highlightMesh.instanceColor) {
        highlightMesh.instanceColor.needsUpdate = true
      }
    }
    for (const mesh of ghostMeshes.values()) {
      mesh.instanceMatrix.needsUpdate = true
    }
    if (hiddenMesh) {
      hiddenMesh.instanceMatrix.needsUpdate = true
      if (hiddenMesh.instanceColor) {
        hiddenMesh.instanceColor.needsUpdate = true
      }
    }
    if (exploredMesh) {
      exploredMesh.instanceMatrix.needsUpdate = true
      if (exploredMesh.instanceColor) {
        exploredMesh.instanceColor.needsUpdate = true
      }
    }

    // ⑤ 贴图：缓存命中就地贴、没缓存就异步拉（**不重建场景**，见文件头「更新路径」）
    syncCellTextures()
  }

  // 拾取平面：每格一个不可见四边形（点击 → 世界坐标 → 行列）
  const pickGeo = new THREE_.PlaneGeometry(1, 1)
  const pickMat = new THREE_.MeshBasicMaterial({ visible: false })
  for (let rowNo = 0; rowNo < props.rowCount; rowNo++) {
    for (let colNo = 0; colNo < props.colCount; colNo++) {
      // （批次 148）不可见 / 未探索的格**没有拾取面**：点了不触发移动与右键详情。
      if (!fog.isVisible(rowNo, colNo)) {
        continue
      }
      const picker = new THREE_.Mesh(pickGeo, pickMat)
      picker.rotation.x = -Math.PI / 2
      picker.position.set(worldX(colNo), 0.07, worldZ(rowNo))
      picker.userData.rowNo = rowNo
      picker.userData.colNo = colNo
      scene.add(picker)
      cellPickers.push(picker)
    }
  }

  // 建筑格集合（批次 123）：棋子站在这些格上时要抬到建筑顶面，否则会被方块挡住。
  buildingCellKeys = new Set<string>()
  for (const building of props.buildings ?? []) {
    for (const cell of building.cells ?? []) {
      buildingCellKeys.add(cell.rowNo + ':' + cell.colNo)
    }
  }

  // 建筑：按落位格子抬高的方块
  for (const building of props.buildings) {
    for (const cell of building.cells) {
      // （批次 148 / 契约 §140.5）未探索格上的建筑不画；已探索格照画轮廓（被压暗层压暗）。
      if (fog.stateAt(cell.rowNo, cell.colNo) === 0) {
        continue
      }
      // 2026-12-05 用户反馈：建筑格要显示它自己的**地图格类型**（贴图优先、字典色兜底），
      // 不能整栋楼共用一种灰。贴图与地面共用同一份缓存（释放由 sharedCellTextures 管）。
      const cellType = cell.cellType ?? DEFAULT_CELL_TYPE
      const destroyed = building.status === 'DESTROYED'
      const texture = cellTextures.get(cellType)
      const mat = texture
        ? new THREE_.MeshLambertMaterial({
            map: texture,
            color: destroyed ? 0x9aa4b2 : 0xffffff
          })
        : new THREE_.MeshLambertMaterial({
            color: destroyed ? COLOR_BUILDING_DESTROYED : cellTypeColor(cellType)
          })
      const geo = new THREE_.BoxGeometry(0.9, 0.5, 0.9)
      const mesh = new THREE_.Mesh(geo, mat)
      mesh.position.set(worldX(cell.colNo), 0.31, worldZ(cell.rowNo))
      scene.add(mesh)
    }
  }

  // 建筑入口显著标注（批次 121 / 用户反馈第 2 条）：亮青发光菱形 + 琥珀光环 + 悬浮「入口」文字。
  // 画在建筑块顶面之上（顶面 y ≈ 0.56），所以 y 都抬到 0.6 以上，不会被块盖住；
  // 每个入口的几何 / 材质各自释放（在下面循环里创建），重建结束时由 `disposeObject` 统一回收。
  for (const cell of entranceCells.value) {
    // （批次 148 / 契约 §140.5）入口标记与建筑同口径：未探索格不画。
    if (fog.stateAt(cell.rowNo, cell.colNo) === 0) {
      continue
    }
    // 每个入口各自一份几何 / 材质：入口格很少，重建时由 `disposeObject` 逐个释放，不会漏
    const entranceMat = new THREE_.MeshBasicMaterial({
      color: COLOR_ENTRANCE_DIAMOND,
      transparent: true,
      opacity: 0.95,
      side: THREE_.DoubleSide,
      depthWrite: false
    })
    const entranceRingMat = new THREE_.MeshBasicMaterial({
      color: COLOR_ENTRANCE_RING,
      transparent: true,
      opacity: 0.85,
      side: THREE_.DoubleSide,
      depthWrite: false
    })
    const entranceGeo = new THREE_.PlaneGeometry(ENTRANCE_DIAMOND_SIZE, ENTRANCE_DIAMOND_SIZE)
    const entranceRingGeo = new THREE_.RingGeometry(ENTRANCE_RING_INNER, ENTRANCE_RING_OUTER, 20)
    const x = worldX(cell.colNo)
    const z = worldZ(cell.rowNo)
    // 菱形 = 平放的方形转 45°（比画三角形更容易在透视下辨认方向）
    const diamond = new THREE_.Mesh(entranceGeo, entranceMat)
    diamond.position.set(x, ENTRANCE_MARK_Y, z)
    diamond.rotation.set(-Math.PI / 2, 0, Math.PI / 4)
    scene.add(diamond)
    const ring = new THREE_.Mesh(entranceRingGeo, entranceRingMat)
    ring.position.set(x, ENTRANCE_RING_Y, z)
    ring.rotation.set(-Math.PI / 2, 0, 0)
    scene.add(ring)
    // 悬浮「入口」：sprite 永远正对镜头，旋转/缩放后仍然可读
    const label = buildLabelSprite(THREE_, '入口')
    label.position.set(x, ENTRANCE_LABEL_Y, z)
    const baseX = label.userData.baseScaleX
    const baseY = label.userData.baseScaleY
    label.scale.set(
      (typeof baseX === 'number' ? baseX : 0) * ENTRANCE_LABEL_SCALE,
      (typeof baseY === 'number' ? baseY : 0) * ENTRANCE_LABEL_SCALE,
      1
    )
    scene.add(label)
  }

  // 角色：**立绘直接站在地图上** + 脚下薄底座 + 名字（返工）
  //   用户口径（2026-11-01）：「立绘下面不需要这种模型，直接把立绘放在地图上即可」——
  //   所以这里不再画胶囊体与头部，只留一块很薄的底座片（拾取兜底 + 图例颜色落点）。
  for (const token of props.tokens) {
    // （批次 148 / 契约 §140.5）棋子与气泡**只在当前可见格上画**：已探索格不显示「记忆里的位置」。
    if (!fog.isVisible(token.rowNo, token.colNo)) {
      continue
    }
    const group = new THREE_.Group()
    // 略高于地面，避免底座与地面格共面产生 z-fighting；
    // 站在建筑格上的棋子再抬一个建筑顶面的高度（批次 123：别让方块挡住角色）。
    const onBuilding = buildingCellKeys.has(token.rowNo + ':' + token.colNo)
    group.position.set(
      worldX(token.colNo),
      BASE_DISC_THICKNESS / 2 + (onBuilding ? BUILDING_TOP_Y : 0),
      worldZ(token.rowNo)
    )

    // （D164，契约 §134）：固定物建筑是场景物件，用石灰底色，与人物（NPC / 玩家）分开。
    const bodyColor = token.isCurrent
      ? COLOR_TOKEN_CURRENT
      : token.characterKind === 'FIXED_BUILDING'
        ? COLOR_TOKEN_BUILDING
        : token.characterKind === 'NPC'
          ? COLOR_TOKEN_NPC
          : COLOR_TOKEN_PLAYER
    // 脚下底座：扁圆柱（高度 0.04），颜色区分 NPC / 玩家 / 当前行动者
    const baseMat = new THREE_.MeshLambertMaterial({ color: bodyColor })
    const baseDisc = new THREE_.Mesh(
      new THREE_.CylinderGeometry(BASE_DISC_RADIUS, BASE_DISC_RADIUS, BASE_DISC_THICKNESS, 24),
      baseMat
    )
    baseDisc.position.y = 0
    group.add(baseDisc)

    // 当前行动者光环（平放的圆环；放在底座外圈）
    // 第二层动效：光环做呼吸（半径 / 不透明度随正弦缓慢起伏，周期 1.6s）。
    // 单例引用存进 `currentRing` / `currentRingMaterial`，每帧由 `updateTokenFx` 改它；其余光环保持静态。
    if (token.isCurrent) {
      const ringMat = new THREE_.MeshBasicMaterial({
        color: COLOR_TOKEN_CURRENT,
        transparent: true,
        opacity: 0.55
      })
      const ring = new THREE_.Mesh(new THREE_.RingGeometry(0.42, 0.56, 24), ringMat)
      ring.rotation.x = -Math.PI / 2
      // 抬高一点点，避免与地面/底座共面闪烁
      ring.position.y = 0.06
      group.add(ring)
      currentRing = ring
      currentRingMaterial = ringMat
      currentActorFxId = token.campaignCharacterId
    }

    // 第二层动效：每个棋子一份状态（呼吸相位按 ID 确定性散开；只有当前行动者参与常驻动画）。
    tokenFx.set(token.campaignCharacterId, neutralTokenFx(tokenPhaseOf(token.campaignCharacterId), !!token.isCurrent))

    // 目标高亮（虚线感用半透明环）
    if (props.targetCharacterIds.includes(token.campaignCharacterId)) {
      const targetMat = new THREE_.MeshBasicMaterial({
        color: 0x8b5cf6,
        transparent: true,
        opacity: 0.5
      })
      const tRing = new THREE_.Mesh(new THREE_.RingGeometry(0.5, 0.62, 24), targetMat)
      tRing.rotation.x = -Math.PI / 2
      tRing.position.y = 0.07
      group.add(tRing)
    }

    // 名字（Canvas 贴图 → Sprite；不引字体加载器）。2026-12-17：`pickPassThrough` 已由
    // `buildLabelSprite` 打上（展示物不参与射线拾取，见 `tokenPick.ts#firstTokenHit`）。
    const label = buildLabelSprite(THREE_, token.characterName ?? token.characterId)
    label.position.y = LABEL_CENTER_Y
    group.add(label)
    // 悬浮放大用：基础缩放记在 **group** 的 userData，鼠标移上去时按倍数放大。
    // 为什么不直接读回 `label.scale.x`：`three-shim.d.ts` 只声明了 `scale.set(...)`，
    // 没有 x / y 成员（本仓库不装 @types/three），所以基准值在创建时就存下来。
    group.userData.labelSprite = label
    const baseX = label.userData.baseScaleX
    const baseY = label.userData.baseScaleY
    group.userData.labelBaseScaleX = typeof baseX === 'number' ? baseX : 0
    group.userData.labelBaseScaleY = typeof baseY === 'number' ? baseY : 0

    /**
     * 头顶对话气泡（批次 147 / 契约 §139）。
     *
     * 文本是 /board 的**派生值**：本回合该角色最后一条行动是 SAY 才有，所以「说完话又行动」
     * 会自然变空——这里只按 token 上有没有文本决定画不画，**不缓存、不猜**。
     * 挂到 group 上：棋子移动动画会带着气泡一起走；重建场景时 disposeObject 会释放它的贴图。
     */
    const bubbleText = (token.speechBubbleText ?? '').trim()
    if (bubbleText !== '') {
      const bubble = buildSpeechBubbleSprite(THREE_, bubbleText)
      bubble.position.y = LABEL_CENTER_Y + SPEECH_BUBBLE_LIFT
      // 2026-12-17：气泡同样不参与拾取（`buildSpeechBubbleSprite` 已打 `pickPassThrough`）
      group.add(bubble)
    }

    // 点棋子：把 campaignCharacterId 挂到整组（射线命中子网格时向上找）
    group.userData.campaignCharacterId = token.campaignCharacterId
    baseDisc.userData.campaignCharacterId = token.campaignCharacterId

    // （契约 §6.3 + 用户 2026-11-01 返工）：立绘平面**就是棋子本体**，
    // 直接站在地图上（底边贴地）。挂到 group 上，所以棋子移动动画会自动带着它走。
    attachPortraitPlane(THREE_, group, token, generation)

    scene.add(group)
    tokenMeshes.set(token.campaignCharacterId, group)
  }

  // 批次 171：新 Sprite 默认 visible = true，必须在重建后**立刻**按常驻集合收敛一次。
  // 否则会呈现「选中角色后所有名字都显示，直到鼠标移入才纠正」的错误状态。
  // 第二层：重建后悬浮态归零（新 Sprite 一律以 ×1 基础缩放起步；旧 hover 过渡不跨重建保留）。
  applyLabelHover(null)
  fitCamera()
  needsRender = true
}

/**
 * 名字 Sprite 的基础缩放（调小：原先名字压住棋盘，且多名角色互相重叠）。
 * 世界坐标里 1 格 = 1 单位，约 0.005 → 四个汉字 ≈ 1 个格子宽；悬浮时再乘 2（第二层起走 120ms 过渡）。
 */
const LABEL_BASE_SCALE = 0.005

/**
 * 给一个棋子挂立绘平面（契约 §6.3）。
 *
 * 三种「不画」的情形，全部**静默降级为只显示脚下底座片**（返工：模型已删，
 * 底座片成为唯一的兜底外观）：
 * 1. `portraitUrl` 为空 / 全空白（老后端没带这个字段，或角色卡没立绘）；
 * 2. `TextureLoader` 载入失败（404 / 网络断 / 图片损坏）；
 * 3. 组件在载入回调回来之前就重建过场景 / 卸载了（构建代数 `generation` 对不上）。
 *
 * **先建好平面再异步换贴图**：一开始用占位尺寸 1:1 的几何，贴图到位后按真实宽高比重建几何。
 * 这样即便图片永远加载不出来，平面上也没有东西（`map` 为空、`visible = false`），
 * 不会出现一块白板挡住棋子。
 */
function attachPortraitPlane(
  THREE_: typeof import('three'),
  group: import('three').Group,
  token: BoardCanvasToken,
  generation: number
): void {
  const url = (token.portraitUrl ?? '').trim()
  if (!url) {
    return
  }

  // 材质按契约 §6.3 逐字给：transparent + alphaTest 去掉立绘的透明底边缘，
  // depthWrite=false 避免半透明面片之间互相遮挡出黑边；DoubleSide 让背面看也可见。
  // 贴图**不在这里传**：它是异步来的，见下面回调里换材质。
  const material = new THREE_.MeshBasicMaterial({
    transparent: true,
    alphaTest: 0.5,
    depthWrite: false,
    side: THREE_.DoubleSide
  })
  const plane = new THREE_.Mesh(new THREE_.PlaneGeometry(PORTRAIT_HEIGHT, PORTRAIT_HEIGHT), material)
  // 留一份引用：贴图到位后要把这块"无贴图"的初始材质释放掉（`Mesh.material` 声明为
  // `Material | Material[]`，从它身上读不回来单一材质）
  const initialMaterial = material
  plane.position.set(PORTRAIT_OFFSET_X, PORTRAIT_CENTER_Y, 0)
  // 一开始不显示：贴图没到位时它就是一块有尺寸的空白面片
  plane.visible = false
  /**
   * 立绘平面**就是棋子本体**（返工：角色模型已删除）。
   *
   * 所以它必须能被射线命中——把 `campaignCharacterId` 挂上去，三处拾取
   * （`pickAt` / `updateTokenHover` / `onContextMenu`）就能沿父链拿到同一个棋子 ID。
   */
  plane.userData.campaignCharacterId = token.campaignCharacterId
  group.add(plane)
  portraitPlanes.set(token.campaignCharacterId, plane)
  portraitPlaneCount.value = portraitPlanes.size

  const loader = new THREE_.TextureLoader()
  loader.load(
    url,
    (texture) => {
      // 载入回来时场景可能已经重建 / 组件已卸载：就地释放，别把贴图挂到已废弃的网格上
      if (generation !== buildGeneration) {
        texture.dispose()
        return
      }
      // 几何按贴图真实宽高比重建（立绘是 512×512，但用户也可能传 3:4 的图）
      const width = texture.image?.width ?? 0
      const height = texture.image?.height ?? 0
      const ratio = height > 0 ? width / height : 1
      const nextGeo = new THREE_.PlaneGeometry(PORTRAIT_HEIGHT * ratio, PORTRAIT_HEIGHT)
      // 先换几何再丢旧几何：直接 dispose 再赋值会有一帧指向已释放的 buffer
      plane.geometry.dispose()
      plane.geometry = nextGeo
      /**
       * 换**整个材质**而不是给 `material.map` 赋值的理由有两个：
       * 1. three 的 `Material.map` 不是所有材质都有的成员，shim 里也就没有声明它
       *    （本仓库不装 `@types/three`，见 `three-shim.d.ts` 文件头）；
       * 2. 换材质顺带丢掉「无贴图」的那份旧材质，避免它一直挂着一个没有被释放的实例。
       * `Mesh.material` 是 shim 已声明且可写的成员，所以这条路不需要扩 shim。
       */
      const textured = new THREE_.MeshBasicMaterial({
        map: texture,
        transparent: true,
        alphaTest: 0.5,
        depthWrite: false,
        side: THREE_.DoubleSide
      })
      initialMaterial.dispose()
      plane.material = textured
      plane.visible = true
      needsRender = true
    },
    undefined,
    () => {
      // 载入失败：静默保持现状（契约 §6.3「加载失败 / URL 为空 → 静默保持现状，不抛异常」）
      // 平面一直 invisible，所以视觉上就是"只有脚下那块底座片"，棋子照样可点可走。
    }
  )
}

/**
 * 让所有立绘平面朝向相机。
 *
 * 放在每帧的 `tick()` 里、**只在 `needsRender` 为真时**调用：平面朝向只跟相机有关，
 * 相机静止时反复 `lookAt` 纯属浪费（这个渲染层是"按需渲染"的，一帧都不该白算）。
 *
 * 用 `lookAt(camera.position)` 而不是 `quaternion.copy(camera.quaternion)`：
 * `lookAt` 已经在 shim 里（`PerspectiveCamera` 用过），语义也正是"面片正面朝向某点"。
 */
function facePortraitsToCamera(): void {
  if (!camera) {
    return
  }
  const { x, y, z } = camera.position
  for (const plane of portraitPlanes.values()) {
    plane.lookAt(x, y, z)
  }
}

/** 用 canvas 画一段文字做成 Sprite（避免引字体加载器）。 */
function buildLabelSprite(
  THREE_: typeof import('three'),
  text: string
): import('three').Sprite {
  const canvas = document.createElement('canvas')
  const ctx = canvas.getContext('2d')
  const fontSize = 44
  const font = `${fontSize}px "Microsoft YaHei", sans-serif`
  canvas.width = 16
  canvas.height = 16
  if (ctx) {
    ctx.font = font
    const width = Math.ceil(ctx.measureText(text).width) + 28
    canvas.width = width
    canvas.height = fontSize + 24
    const ctx2 = canvas.getContext('2d')
    if (ctx2) {
      ctx2.font = font
      ctx2.fillStyle = 'rgba(15, 23, 42, 0.82)'
      ctx2.strokeStyle = 'rgba(255, 255, 255, 0.95)'
      ctx2.lineWidth = 6
      ctx2.textAlign = 'center'
      ctx2.textBaseline = 'middle'
      ctx2.strokeText(text, canvas.width / 2, canvas.height / 2)
      ctx2.fillText(text, canvas.width / 2, canvas.height / 2)
    }
  }
  const texture = new THREE_.CanvasTexture(canvas)
  texture.needsUpdate = true
  const material = new THREE_.SpriteMaterial({ map: texture, transparent: true })
  const sprite = new THREE_.Sprite(material)
  const baseX = canvas.width * LABEL_BASE_SCALE
  const baseY = canvas.height * LABEL_BASE_SCALE
  sprite.scale.set(baseX, baseY, 1)
  sprite.userData.baseScaleX = baseX
  sprite.userData.baseScaleY = baseY
  // 2026-12-17：名字是展示物，不参与射线拾取（悬浮放大到 ×2 时不得抢邻格的点击；见 tokenPick.ts）
  sprite.userData[PICK_PASS_THROUGH] = true
  return sprite
}

/**
 * 头顶对话气泡的 sprite（批次 147 / 契约 §139）。
 *
 * 为什么复用 canvas 贴图这条路而不是做几何体 + 文字纹理：3D 里没有 font loader，
 * 名字 sprite 已经证明「canvas 画字 → CanvasTexture → Sprite」这一条最省事；
 * 气泡只是换一种画法（白底圆角矩形 + 小尾巴 + 深色字），没必要另起一套。
 *
 * 长句**不截断**，按 {@link SPEECH_BUBBLE_MAX_LINE_CHARS} 折行显示全文（用户 2026-12-03 要求）；
 * 气泡高度随行数增长，宽度由最长一行决定。
 */
function buildSpeechBubbleSprite(
  THREE_: typeof import('three'),
  text: string
): import('three').Sprite {
  // 全文折行（不截断）：规则在共享模块里，2D / 3D 折出同样的行。
  const lines = wrapSpeechBubbleText(text)
  const fontSize = 40
  const lineHeight = Math.round(fontSize * 1.35)
  const font = `600 ${fontSize}px "Microsoft YaHei", sans-serif`
  const padX = 20
  const padY = 12
  const tailH = 16
  const corner = 12

  const canvas = document.createElement('canvas')
  // 先量文字宽度再定画布尺寸：canvas 一旦改宽高就会被清空，所以测量走第一次的 ctx
  const probe = canvas.getContext('2d')
  let textWidth = Math.max(...lines.map((line) => line.length)) * fontSize
  if (probe) {
    probe.font = font
    textWidth = Math.ceil(Math.max(...lines.map((line) => probe.measureText(line).width)))
  }
  const boxW = Math.max(fontSize, textWidth + padX * 2)
  const boxH = lines.length * lineHeight + padY * 2
  canvas.width = Math.ceil(boxW)
  canvas.height = Math.ceil(boxH + tailH)

  const ctx = canvas.getContext('2d')
  if (ctx) {
    // 圆角矩形（不依赖 ctx.roundRect：老浏览器没有）
    ctx.beginPath()
    ctx.moveTo(corner, 0)
    ctx.lineTo(boxW - corner, 0)
    ctx.quadraticCurveTo(boxW, 0, boxW, corner)
    ctx.lineTo(boxW, boxH - corner)
    ctx.quadraticCurveTo(boxW, boxH, boxW - corner, boxH)
    ctx.lineTo(corner, boxH)
    ctx.quadraticCurveTo(0, boxH, 0, boxH - corner)
    ctx.lineTo(0, corner)
    ctx.quadraticCurveTo(0, 0, corner, 0)
    ctx.closePath()
    ctx.fillStyle = 'rgba(255, 255, 255, 0.96)'
    ctx.fill()
    ctx.strokeStyle = 'rgba(15, 23, 42, 0.55)'
    ctx.lineWidth = 4
    ctx.stroke()

    // 小尾巴：从气泡底边中点往下指，指向名字和棋子
    ctx.beginPath()
    ctx.moveTo(boxW / 2 - tailH * 0.6, boxH)
    ctx.lineTo(boxW / 2 + tailH * 0.6, boxH)
    ctx.lineTo(boxW / 2, boxH + tailH)
    ctx.closePath()
    ctx.fillStyle = 'rgba(255, 255, 255, 0.96)'
    ctx.fill()
    ctx.strokeStyle = 'rgba(15, 23, 42, 0.55)'
    ctx.lineWidth = 4
    ctx.stroke()

    ctx.font = font
    ctx.fillStyle = '#0f172a'
    ctx.textAlign = 'center'
    ctx.textBaseline = 'middle'
    lines.forEach((line, index) => {
      ctx.fillText(line, boxW / 2, padY + lineHeight * index + lineHeight / 2)
    })
  }

  const texture = new THREE_.CanvasTexture(canvas)
  texture.needsUpdate = true
  const material = new THREE_.SpriteMaterial({ map: texture, transparent: true })
  const sprite = new THREE_.Sprite(material)
  sprite.scale.set(
    canvas.width * SPEECH_BUBBLE_BASE_SCALE,
    canvas.height * SPEECH_BUBBLE_BASE_SCALE,
    1
  )
  // 2026-12-17：气泡同样是展示物，不参与射线拾取（见 tokenPick.ts）
  sprite.userData[PICK_PASS_THROUGH] = true
  return sprite
}

/** 相机对准整张图（按图大小算距离）。 */
/** 批次 168 第 4 条：视角中心（左键拖曳平移改这两个值；放大后不会锁死在图中心）。 */
let focusX = 0
let focusZ = 0

/**
 * 批次 170：重置视角的**过渡动画**（用户要求「不要一下子回归，要有过渡过程」）。
 *
 * 起点在调用时快照，终点是初始视角；用 easeOutCubic 在 `viewResetDurationMs()` 内插值。
 * 每帧写回 zoom / yaw / pitch / focus，再 fitCamera() —— 复用现有按需渲染，
 * 动画期间每帧都会把 needsRender 置真，因此不需要额外的动画循环。
 *
 * **速率口径**（用户 2026-12-13）：`VIEW_RESET_RATE = 1` 是基准时长 420ms；
 * 速率越大越**快**。当前取 `0.8`（即比基准慢 25%，时长 525ms）。
 */
interface ViewTween {
  fromZoom: number
  fromYaw: number
  fromPitch: number
  fromFocusX: number
  fromFocusZ: number
  startMs: number
  durationMs: number
}
let viewTween: ViewTween | null = null

/** 速率 1 对应的基准时长（毫秒）。 */
const VIEW_RESET_BASE_MS = 420
/** 过渡速率（1 = 基准；0.8 = 慢 25%）。用户口径：以此为标准后续可继续调。 */
const VIEW_RESET_RATE = 0.8

/** 速率换算成时长：速率越大越短；异常值退回基准。 */
function viewResetDurationMs(): number {
  const rate = VIEW_RESET_RATE > 0 ? VIEW_RESET_RATE : 1
  return Math.round(VIEW_RESET_BASE_MS / rate)
}

/** easeOutCubic：起步快、收尾缓，视觉上「稳稳停住」。 */
function easeOutCubic(t: number): number {
  const p = 1 - t
  return 1 - p * p * p
}

function startViewReset(): void {
  viewTween = {
    fromZoom: zoom.value,
    fromYaw: yaw.value,
    fromPitch: pitch.value,
    fromFocusX: focusX,
    fromFocusZ: focusZ,
    startMs: performance.now(),
    durationMs: viewResetDurationMs()
  }
  needsRender = true
}

/** 每帧推进过渡；返回 true 表示本帧视角有变化（调用方据此重算相机）。 */
function advanceViewTween(): boolean {
  if (!viewTween) {
    return false
  }
  const elapsed = performance.now() - viewTween.startMs
  const raw = viewTween.durationMs <= 0 ? 1 : Math.min(1, elapsed / viewTween.durationMs)
  const k = easeOutCubic(raw)
  const targetYaw = Math.PI / 4
  const targetPitch = Math.PI / 4
  zoom.value = viewTween.fromZoom + (1 - viewTween.fromZoom) * k
  yaw.value = viewTween.fromYaw + (targetYaw - viewTween.fromYaw) * k
  pitch.value = viewTween.fromPitch + (targetPitch - viewTween.fromPitch) * k
  focusX = viewTween.fromFocusX + (0 - viewTween.fromFocusX) * k
  focusZ = viewTween.fromFocusZ + (0 - viewTween.fromFocusZ) * k
  if (raw >= 1) {
    viewTween = null
  }
  fitCamera()
  return true
}

function fitCamera(): void {
  if (!camera) {
    return
  }
  const span = Math.max(worldWidth.value, worldDepth.value)
  const distance = span * 1.35 * (1 / zoom.value)
  const cx = focusX
  const cz = focusZ
  camera.position.set(
    cx + distance * Math.cos(pitch.value) * Math.sin(yaw.value),
    distance * Math.sin(pitch.value),
    cz + distance * Math.cos(pitch.value) * Math.cos(yaw.value)
  )
  camera.lookAt(cx, 0, cz)
  needsRender = true
}

/** 释放一个对象树里的几何体与材质（重建场景时防内存泄漏）。 */
function disposeObject(obj: import('three').Object3D): void {
  obj.traverse((child) => {
    const mesh = child as import('three').Mesh
    if (mesh.geometry) {
      mesh.geometry.dispose()
    }
    const material = mesh.material as
      | import('three').Material
      | import('three').Material[]
      | undefined
    if (Array.isArray(material)) {
      for (const m of material) {
        disposeMaterial(m)
      }
    } else if (material) {
      disposeMaterial(material)
    }
  })
}

function disposeMaterial(material: import('three').Material): void {
  const withMap = material as import('three').Material & { map?: import('three').Texture | null }
  // 批次 134：格类型贴图是**跨场景共享**的缓存，重建时不能释放（否则新场景拿到死纹理），
  // 它们的生命周期归 `teardown()` 管。立绘贴图是每颗棋子独有的，照旧就地释放。
  if (withMap.map && !sharedCellTextures.has(withMap.map)) {
    // ：立绘贴图必须自己释放——`material.dispose` **不会**连带释放 `map`。
    // 不释放的后果是「切换战役 / 离开桌面后，浏览器仍持有一整张 512×512 的解码位图」，
    // 多切几次就是可见的内存增长（GPU 侧纹理也要显式 dispose 才回收）。
    withMap.map.dispose()
  }
  material.dispose()
}

// ---------- 渲染循环（按需渲染） ----------

/**
 * 把「格心在 canvas CSS 盒子里落在哪个像素」算出来，公布到 `data-cell-centers`。
 *
 * 3D 是**透视投影**：2D 那套 `originX + (col-row)*halfW` 的线性公式在这里不成立，
 * 所以投影标尺必须按 `Vector3.project(camera)` 逐格算（row-major 的 `[x0,y0,x1,y1,…]`）。
 * 调用时机是 `renderer.render` **之后**——那时相机矩阵已更新，投影才有意义。
 *
 * 这是**只读标尺**：点击判定仍走 `Raycaster` 的真实拾取，本函数不参与任何业务规则。
 * 格数超过 `MAX_PUBLISHED_CELL_CENTERS` 时公布空串（大图不逐格点，避免字符串无限膨胀）。
 */
function publishCellCenters(canvas: HTMLCanvasElement): void {
  if (!THREE || !camera || !renderer || !scene) {
    cellCenters.value = []
    return
  }
  const total = props.rowCount * props.colCount
  if (total <= 0 || total > MAX_PUBLISHED_CELL_CENTERS) {
    cellCenters.value = []
    return
  }
  const rect = canvas.getBoundingClientRect()
  if (rect.width <= 0 || rect.height <= 0) {
    return
  }
  const point = new THREE.Vector3()
  const next: number[] = []
  for (let rowNo = 0; rowNo < props.rowCount; rowNo++) {
    for (let colNo = 0; colNo < props.colCount; colNo++) {
      // 拾取平面在 y = 0.07，格心也投影这一层（与 cellPickers 同一高度）
      point.set(worldX(colNo), 0.07, worldZ(rowNo)).project(camera)
      next.push((point.x + 1) * 0.5 * rect.width, (1 - point.y) * 0.5 * rect.height)
    }
  }
  cellCenters.value = next
}

function renderFrame(): void {
  if (!renderer || !scene || !camera) {
    return
  }
  const canvas = canvasRef.value
  if (!canvas) {
    return
  }
  renderer.render(scene, camera)
  // 相机矩阵在 render 内更新完毕，此刻投影才是当前帧的真值
  publishCellCenters(canvas)
}

function tick(now?: number): void {
  frameNow = typeof now === 'number' ? now : nowMs()
  // 第二层：常驻动效（当前行动者光环呼吸 / 立绘轻浮动）+ 悬浮名字过渡；需要时每帧置 needsRender
  updateTokenFx(frameNow)
  // 移动动画按帧插值；渲染仍是按需（动画期间 updateMoveAnimation 会把 needsRender 置真）
  updateMoveAnimation()
  // 批次 170：重置视角的过渡（每帧插值并重算相机；结束时自动停止）
  advanceViewTween()
  if (needsRender) {
    needsRender = false
    // ：立绘平面朝向相机。放在重绘之前 —— 相机（yaw / pitch / zoom）只在拖拽、滚轮、
    // fitCamera 时变，而每一次都会把 needsRender 置真，所以「只在要重绘时转脸」既够用又不空转。
    facePortraitsToCamera()
    renderFrame()
  }
  rafId = requestAnimationFrame(tick)
}

/** 尺寸变化：重设 drawing buffer 与相机 aspect。 */
function resize(): void {
  const host = hostRef.value
  const canvas = canvasRef.value
  if (!host || !canvas || !renderer || !camera) {
    return
  }
  const width = Math.max(1, host.clientWidth)
  const height = Math.max(1, host.clientHeight)
  renderer.setSize(width, height, false)
  canvas.style.width = `${width}px`
  canvas.style.height = `${height}px`
  camera.aspect = width / height
  camera.updateProjectionMatrix()
  needsRender = true
}

// ---------- 交互 ----------

let dragging = false
let dragMode: 'pan' | 'rotate' = 'pan'
let dragMoved = false
let lastX = 0
let lastY = 0

function onPointerDown(event: PointerEvent): void {
  // 批次 168 第 4 条：左键 = 拖曳平移视角；右键 = 旋转视角（右键松开不触发“查看详情”）
  if (event.button !== 0 && event.button !== 2) {
    return
  }
  dragging = true
  dragMode = event.button === 2 ? 'rotate' : 'pan'
  dragMoved = false
  lastX = event.clientX
  lastY = event.clientY
  canvasRef.value?.setPointerCapture?.(event.pointerId)
}

function onPointerMove(event: PointerEvent): void {
  if (!dragging) {
    updateTokenHover(event)
    return
  }
  const dx = event.clientX - lastX
  const dy = event.clientY - lastY
  if (Math.abs(dx) + Math.abs(dy) > 2) {
    dragMoved = true
  }
  lastX = event.clientX
  lastY = event.clientY
  if (dragMode === 'pan') {
    // 屏幕像素 → 世界坐标：随缩放放大时每像素移动量变小，保证拖曳手感一致
    const span = Math.max(worldWidth.value, worldDepth.value)
    const rate = span / Math.max(1, canvasRef.value?.clientWidth ?? 800) / zoom.value
    focusX -= dx * rate * Math.cos(yaw.value)
    focusZ += dx * rate * Math.sin(yaw.value)
    focusZ -= dy * rate * Math.sin(pitch.value)
  } else {
    yaw.value -= dx * 0.01
    pitch.value = Math.min(Math.PI / 2.2, Math.max(0.18, pitch.value + dy * 0.008))
  }
  fitCamera()
}

/**
 * 从射线命中里取「第一个真正属于棋子的命中」，返回它的 `campaignCharacterId`（抽象）。
 *
 * 为什么单独一个函数：三处拾取（左键 / 悬浮 / 右键）原来是三段复制粘贴的 while 循环，
 * 又要给每处都加同一件事——再复制三遍就是三份会各自走偏的逻辑。
 *
 * 返工（用户 2026-11-01）：角色模型删掉之后，**立绘平面与脚下底座都是棋子本体的一部分**，
 * 它们都挂了 `campaignCharacterId`，所以这里**不再过滤任何命中**，沿父链向上找即可。
 */


/**
 * 鼠标悬浮棋子时把它的名字放大：默认字号调小避免压住棋盘，
 * 指向某个棋子时再放大到 2 倍，既是「悬浮提示」也避免多名角色名字叠在一起。
 */
function updateTokenHover(event: PointerEvent): void {
  const canvas = canvasRef.value
  if (!canvas || !camera || !raycaster || !pointer || !THREE) {
    return
  }
  if (props.busy) {
    return
  }
  const rect = canvas.getBoundingClientRect()
  if (rect.width === 0 || rect.height === 0) {
    return
  }
  pointer.x = ((event.clientX - rect.left) / rect.width) * 2 - 1
  pointer.y = -((event.clientY - rect.top) / rect.height) * 2 + 1
  raycaster.setFromCamera(pointer, camera)

  const hits = raycaster.intersectObjects([...tokenMeshes.values()], true)
  let hoveredId: string | null = null
  const firstHit = firstTokenHit(hits)
  if (firstHit) {
    hoveredId = firstHit
  }

  // 第二层：悬浮目标变化时重定名字放大过渡（120ms）；同目标反复命中不重置
  setHoveredToken(hoveredId)
  canvas.style.cursor = hoveredId ? 'pointer' : 'grab'
}

/** 清掉只读标尺 `data-token-fx`（场景销毁 / 重建期间旧值不再代表现状）。 */
function clearFxDataset(): void {
  const canvas = canvasRef.value
  if (canvas && canvas.dataset.tokenFx !== undefined) {
    delete canvas.dataset.tokenFx
  }
}

/**
 * 把「哪个棋子被鼠标指着」应用到所有名字 Sprite 的**可见性**，并给对应棋子挂上悬浮过渡目标。
 *
 * 缩放不再在这里直接跳变：第二层动效把「×1 ↔ ×2」做成 120ms 过渡（`tokenFx`），
 * 这里只调 `retargetHover` 改目标；实际缩放由 `updateTokenFx` 每帧按缓动写入。
 * 返回本帧是否真的改了可见性（调用方据此决定是否置 `needsRender`）。
 */
function applyLabelHover(hoveredId: string | null): boolean {
  for (const [id, fx] of tokenFx) {
    // 第二层：悬浮放大走 120ms 过渡——只改目标，不在这里直接改缩放
    const next = retargetHover(fx, id === hoveredId, frameNow)
    if (next !== fx) {
      tokenFx.set(id, next)
    }
  }
  return syncLabelVisibility()
}

/**
 * 名字 Sprite 的可见性收敛（返回是否有变化）：
 * 常驻集合（当前行动者 / 顺序选中）、被指着的棋子、以及悬浮过渡尚未归零的棋子才显示。
 * 「过渡尚未归零」保证非当前行动者的名字在悬浮离开时也能看到缩回 ×1 的过程，缩完才隐藏。
 */
function syncLabelVisibility(): boolean {
  let changed = false
  let visibleTotal = 0
  const always = new Set(props.nameVisibleIds)
  for (const [id, group] of tokenMeshes) {
    const label = group.userData.labelSprite as import('three').Sprite | undefined
    if (!label) {
      continue
    }
    const fx = tokenFx.get(id)
    const visible = always.has(id) || id === hoveredTokenId || (fx !== undefined && fx.hover > 0)
    if (label.visible !== visible) {
      label.visible = visible
      changed = true
    }
    if (visible) {
      visibleTotal += 1
    }
  }
  if (visibleLabelCount.value !== visibleTotal) {
    visibleLabelCount.value = visibleTotal
  }
  if (changed) {
    needsRender = true
  }
  return changed
}

/**
 * 悬浮目标改变：`updateTokenHover` 每帧按射线命中的 `hoveredId` 调它。
 * 只有「被指着的棋子」真的换了，才重定过渡目标；同一目标反复来不重置起点。
 */
function setHoveredToken(hoveredId: string | null): void {
  if (frameNow === 0) {
    frameNow = nowMs()
  }
  const changed = hoveredId !== hoveredTokenId
  hoveredTokenId = hoveredId
  // 名字可见性按 hoveredId 收敛（含常驻集合），并给各棋子重定过渡目标（进 / 出都走 120ms）
  applyLabelHover(hoveredId)
  if (changed) {
    needsRender = true
  }
}

/** 鼠标离开画布：把放大的名字复原（过渡 120ms，由 `updateTokenFx` 逐帧推进）。 */
function onPointerLeave(): void {
  setHoveredToken(null)
  const canvas = canvasRef.value
  if (canvas) {
    canvas.style.cursor = ''
  }
}

function onPointerUp(event: PointerEvent): void {
  if (!dragging) {
    return
  }
  const wasPan = dragMode === 'pan'
  dragging = false
  canvasRef.value?.releasePointerCapture?.(event.pointerId)
  // 批次 168 第 4 条：右键（旋转）松开一律不算“查看详情”；左键只有没拖动才算点击
  if (!dragMoved && wasPan && event.button === 0) {
    pickAt(event)
  }
}

function onWheel(event: WheelEvent): void {
  event.preventDefault()
  const factor = event.deltaY > 0 ? 0.92 : 1.08
  zoom.value = Math.min(3, Math.max(0.35, zoom.value * factor))
  fitCamera()
}

/** 射线拾取：先试棋子，再试格子。 */
function pickAt(event: PointerEvent): void {
  const canvas = canvasRef.value
  if (!canvas || !camera || !raycaster || !pointer || !THREE) {
    return
  }
  if (props.busy) {
    return
  }
  const rect = canvas.getBoundingClientRect()
  pointer.x = ((event.clientX - rect.left) / rect.width) * 2 - 1
  pointer.y = -((event.clientY - rect.top) / rect.height) * 2 + 1
  raycaster.setFromCamera(pointer, camera)

  // 1) 棋子优先（命中子网格时向上找 campaignCharacterId；此后起先滤掉立绘平面）
  const tokenTargets = [...tokenMeshes.values()]
  const tokenHits = raycaster.intersectObjects(tokenTargets, true)
  const tokenId = firstTokenHit(tokenHits)
  if (tokenId) {
    emit('tokenClick', tokenId)
    return
  }

  // 2) 格子
  const cellHits = raycaster.intersectObjects(cellPickers, false)
  if (cellHits.length > 0) {
    const hit = cellHits[0].object
    const rowNo = hit.userData.rowNo
    const colNo = hit.userData.colNo
    if (typeof rowNo === 'number' && typeof colNo === 'number') {
      emit('cellClick', rowNo, colNo)
    }
  }
}

/**
 * 右键（/ 待办 D80「查看详情」）：命中棋子 → 角色；否则命中格子 → 格子 / 建筑。
 *
 * 阻止浏览器默认菜单**必须**做（否则详情菜单会被系统菜单盖掉）；载荷里带视口坐标，
 * 页面用 `position: fixed` 的浮层直接定位。只上报、不改数据。
 */
function onContextMenu(event: MouseEvent): void {
  event.preventDefault()
  // 批次 168 第 4 条：右键拖动用于旋转，拖动过就不弹「查看详情」
  if (dragMoved) {
    dragMoved = false
    return
  }
  const canvas = canvasRef.value
  if (!canvas || !camera || !raycaster || !pointer) {
    return
  }
  const rect = canvas.getBoundingClientRect()
  if (rect.width === 0 || rect.height === 0) {
    return
  }
  pointer.x = ((event.clientX - rect.left) / rect.width) * 2 - 1
  pointer.y = -((event.clientY - rect.top) / rect.height) * 2 + 1
  raycaster.setFromCamera(pointer, camera)

  const base = { clientX: event.clientX, clientY: event.clientY }
  // 1) 棋子优先（与左键同一口径；此后起同样先滤掉立绘平面）
  const tokenHits = raycaster.intersectObjects([...tokenMeshes.values()], true)
  const contextTokenId = firstTokenHit(tokenHits)
  if (contextTokenId) {
    const token = props.tokens.find((t) => t.campaignCharacterId === contextTokenId)
    emit('contextMenu', {
      ...base,
      rowNo: token?.rowNo ?? null,
      colNo: token?.colNo ?? null,
      campaignCharacterId: contextTokenId
    })
    return
  }
  // 2) 格子
  const cellHits = raycaster.intersectObjects(cellPickers, false)
  if (cellHits.length > 0) {
    const hit = cellHits[0].object
    const rowNo = hit.userData.rowNo
    const colNo = hit.userData.colNo
    if (typeof rowNo === 'number' && typeof colNo === 'number') {
      emit('contextMenu', { ...base, rowNo, colNo, campaignCharacterId: null })
      return
    }
  }
  emit('contextMenu', { ...base, rowNo: null, colNo: null, campaignCharacterId: null })
}

// ---------- 移动动画（契约 §59.1 第 4 条）----------

/** 每格约 150ms：用户要求「120~180ms/格」，取中值（与 2D 版共用 `DEFAULT_STEP_MS`）。 */
const MOVE_MS_PER_CELL = DEFAULT_STEP_MS

interface MoveAnimation {
  campaignCharacterId: string
  /** 起点格（棋子当前所在格；页面在发请求前传入）。 */
  fromRow: number
  fromCol: number
  /** 目标路径（不含起点；最后一项 = 终点）。 */
  path: PathStep[]
  startedAt: number
  /** 每格时长（毫秒，调用方给的第三参数或默认值）。 */
  msPerCell: number
  resolve: () => void
}

let moveAnimation: MoveAnimation | null = null

/** 是否正在播移动动画（模板上的 `data-animating`：验证脚本 / 冒烟据此判「动画真的在跑」）。 */
const animating = ref(false)

/**
 * 当前帧的移动姿态（模板上的 `data-move-pose`：`fraction,travel,hopCells,liftScaleY`）。
 * 动画中每帧更新、结束时清空（属性随之消失）。只给验证脚本一条可判读据，不参与渲染。
 */
const movePoseText = ref<string | null>(null)

/**
 * 已挂上的立绘平面数量（：模板上的 `data-portrait-count`，给冒烟一条**可判的读据**）。
 *
 * 为什么需要它：贴图的「载入成功」是异步且发生在 three 的纹理加载器内部，DOM 上无从观察；
 * 而"给几个棋子建了立绘平面"是确定的（有 `portraitUrl` 的棋子数），既能证明这条链路真的跑了，
 * 又不受图片请求快慢影响。**它不代表贴图已解码完成**（那一点由"静默降级"兜住）。
 *
 * 用 `ref` 而不是模板里直接读 `portraitPlanes.size`：`Map.size` 的变化不是响应式的，
 * 模板不会因为它更新而重渲染（`rebuildScene` 里改完这里才刷得到）。
 */
const portraitPlaneCount = ref(0)

/**
 * 当前**可见**的名字 Sprite 数量（模板上的 `data-visible-label-count`，给冒烟一条可判读据）。
 *
 * 为什么需要它：名字是否显示是 three 场景内的 Sprite 属性，DOM 上无从观察；
 * 而「选中一个角色后只应显示 选中者 + 当前行动者」是明确口径，
 * 数量是最直接、最不受鼠标状态影响的判据（不需要先把鼠标移进去才能纠正）。
 */
const visibleLabelCount = ref(0)

/**
 * 播一段移动动画：棋子沿路径**逐格**移动（每格 `MOVE_MS_PER_CELL` ms），返回 Promise 在动画结束时兑现。
 *
 * 为什么由页面调用而不是 watch props：动画是**一次动作的副作用**，页面拿到 POST 成功后才播；
 * 动画结束后页面再 `loadBoard()` 用真值重建场景。这里只做视觉，不改任何数据。
 */
function playMovePath(
  campaignCharacterId: string,
  path: PathStep[],
  msPerCell = MOVE_MS_PER_CELL
): Promise<void> {
  const group = tokenMeshes.get(campaignCharacterId)
  const token = props.tokens.find((t) => t.campaignCharacterId === campaignCharacterId)
  if (!group || !token || path.length === 0) {
    return Promise.resolve()
  }
  // 上一段动画还没收尾（正常不会发生；防连点）→ 先落定
  finishMoveAnimation()
  return new Promise<void>((resolve) => {
    moveAnimation = {
      campaignCharacterId,
      fromRow: token.rowNo,
      fromCol: token.colNo,
      path: path.map((step) => ({ rowNo: step.rowNo, colNo: step.colNo })),
      startedAt: nowMs(),
      msPerCell: Math.max(1, msPerCell),
      resolve
    }
    animating.value = true
    needsRender = true
  })
}

function nowMs(): number {
  return typeof performance !== 'undefined' ? performance.now() : Date.now()
}

/**
 * 第二层动效的逐帧推进（由 {@link tick} 每帧调用一次，`now` = rAF 时间戳）：
 *
 * 1. **光环呼吸**（当前行动者）：`ringBreath(now, phase)` 给半径倍数与不透明度，
 *    直接改 `currentRing.scale`（x/z 方向）与 `currentRingMaterial.opacity`；
 * 2. **立绘轻浮动**（只给当前行动者）：`floatOffsetCells` 给抬高量（格，0 ~ 0.015），
 *    加到立绘平面的 `position.y` 上（其余棋子的立绘保持原位；棋子组本身不抬，
 *    所以底座、光环、名字、气泡都不动）；
 * 3. **悬浮名字过渡**：每个棋子的 `tokenFx.hover` 按 120ms easeOutCubic 推进，
 *    名字 Sprite 的缩放 = `base × (1 + hover)`（基础 ×1 → 悬浮 ×2）；
 * 4. 只要存在常驻动效或过渡在途 → `needsRender = true`（按需渲染：都没有就一帧不画）；
 * 5. 把本帧状态写进只读标尺 `data-token-fx`。
 *
 * 移动动画期间（`moveAnimation` 非空）不叠加轻浮动：移动中的棋子组本身就带着上跳 / 屈伸，
 * 再加立绘位移只会让「落点」看起来偏；光环呼吸 / 名字过渡照常。
 */
function updateTokenFx(now: number): void {
  if (!sceneLive) {
    return
  }
  let hoverId: string | null = null
  for (const [id, group] of tokenMeshes) {
    const fx = tokenFx.get(id)
    if (!fx) {
      continue
    }
    const next = advanceHover(fx, now)
    if (next !== fx) {
      tokenFx.set(id, next)
    }
    // 悬浮名字缩放：只在值真的变了时写（避免每帧无谓的矩阵更新）
    const scale = labelScaleOf(next)
    if (group.userData.labelHoverScale !== scale) {
      const label = group.userData.labelSprite as import('three').Sprite | undefined
      const baseX = group.userData.labelBaseScaleX
      const baseY = group.userData.labelBaseScaleY
      if (label && typeof baseX === 'number' && typeof baseY === 'number' && baseX > 0 && baseY > 0) {
        label.scale.set(baseX * scale, baseY * scale, 1)
      }
      group.userData.labelHoverScale = scale
    }
    if (id === hoveredTokenId) {
      hoverId = id
    }
  }

  // 光环呼吸（当前行动者）
  let radiusScale = 1
  let ringOpacity = 0.55
  if (currentRing && currentRingMaterial && currentActorFxId) {
    const actorFx = tokenFx.get(currentActorFxId)
    if (actorFx) {
      const breath = ringBreath(now, actorFx.phase)
      radiusScale = breath.radiusScale
      ringOpacity = breath.opacity
      // 光环是平放的圆环：放大 x/z（y 向的缩放对平放的环不影响视觉半径，但保持同一倍数最简单）
      currentRing.scale.set(breath.radiusScale, breath.radiusScale, breath.radiusScale)
      currentRingMaterial.opacity = breath.opacity
    }
  }

  // 立绘轻浮动（只给当前行动者；移动动画期间不叠加——动画中把立绘放回基准高度）
  let floatCells = 0
  if (currentActorFxId && !moveAnimation) {
    const actorFx = tokenFx.get(currentActorFxId)
    if (actorFx) {
      floatCells = floatOffsetCells(now, actorFx.phase, actorFx.ambient)
    }
  }
  if (currentActorFxId) {
    const plane = portraitPlanes.get(currentActorFxId)
    if (plane) {
      plane.position.y = PORTRAIT_CENTER_Y + floatCells
    }
  }

  if (syncLabelVisibility()) {
    needsRender = true
  }
  // 只读标尺 `data-token-fx`：直接写 canvas.dataset（不走 Vue 响应式——每帧一次 ref 更新会让
  // 整个组件模板每帧重渲染；属性变更后 getAttribute 仍可读，判据照常读取）。
  // 公布的 hover：有被指着的棋子 → 它的 hover；已离开 → 正在复原的棋子里最大的 hover（见 displayHover）。
  const fxText = formatTokenFx({
    hoveredId: hoverId,
    hover: displayHover(tokenFx.entries(), hoverId),
    ringRadiusScale: radiusScale,
    ringOpacity,
    floatCells
  })
  const fxCanvas = canvasRef.value
  if (fxCanvas && fxCanvas.dataset.tokenFx !== fxText) {
    fxCanvas.dataset.tokenFx = fxText
  }

  if (needsAmbientFrame(tokenFx.values())) {
    needsRender = true
  }
}

/**
 * 把动画推进到当前时刻（不渲染；由 {@link tick} 每帧调用）。
 *
 * 姿态来自共享纯函数 `movePose`（`moveMotion.ts`）：每格三段——原地蓄力 → 腾空跨格（水平
 * 缓入缓出 + 向上抛物线）→ 落地压扁回弹。这里只把姿态画到棋子上：
 * - 位置：`x/z` 沿路径插值；`y` = 该格的落点高度 + 上跳高度（经过建筑格不穿模）；
 * - 缩放：棋子组的竖向 / 横向缩放（底座与立绘一起动；名字与气泡因为挂在组上跟着走）；
 * - 水平：棋子不旋转，避免立绘平面被歪着看。
 */
function updateMoveAnimation(): void {
  if (!moveAnimation) {
    return
  }
  const anim = moveAnimation
  const group = tokenMeshes.get(anim.campaignCharacterId)
  if (!group) {
    finishMoveAnimation()
    return
  }
  const elapsed = nowMs() - anim.startedAt
  const pose = movePose(elapsed, anim.path.length, anim.msPerCell)
  if (pose.beats >= anim.path.length) {
    finishMoveAnimation()
    return
  }
  const index = beatIndexAt(pose.beats, anim.path.length)
  const step = anim.path[index]
  const prevRow = index === 0 ? anim.fromRow : anim.path[index - 1].rowNo
  const prevCol = index === 0 ? anim.fromCol : anim.path[index - 1].colNo
  const from = lerpPoint(worldX(prevCol), worldZ(prevRow), worldX(step.colNo), worldZ(step.rowNo), pose.travel)
  const baseY = tokenBaseY(prevRow, prevCol) + (tokenBaseY(step.rowNo, step.colNo) - tokenBaseY(prevRow, prevCol)) * pose.travel
  group.position.set(from.x, baseY + pose.hopCells, from.y)
  group.scale.set(pose.liftScaleX, pose.liftScaleY, pose.liftScaleX)
  movePoseText.value = formatMovePose(pose)
  needsRender = true
}

/** 收尾：棋子落到终点、清掉动画缩放、兑现 Promise。 */
function finishMoveAnimation(): void {
  if (!moveAnimation) {
    return
  }
  const anim = moveAnimation
  moveAnimation = null
  const group = tokenMeshes.get(anim.campaignCharacterId)
  const last = anim.path[anim.path.length - 1]
  if (group && last) {
    group.position.set(worldX(last.colNo), tokenBaseY(last.rowNo, last.colNo), worldZ(last.rowNo))
    group.scale.set(1, 1, 1)
  }
  animating.value = false
  movePoseText.value = null
  needsRender = true
  anim.resolve()
}

// ---------- D184：动作反馈表演（第三层渲染；时间轴 / 队列 / 跳过 / 加速由页面层驱动） ----------

/**
 * 页面层每帧调用 `applyActionFxFrame(sample)`，这里只按**采样结果**画，不自己读时钟、不抢播：
 * - 飘字：`CanvasTexture` → `Sprite`（文本 + 颜色 + 不透明度 + 上浮 + 弹入）；
 * - 光弹：发光圆点 `Sprite` 从行动者沿直线飞到目标（`BOLT`，定义距离 > 1 格）；
 * - 前冲：行动者棋子组朝目标方向位移 `FX_DASH_FRACTION × dash01` 格（`DASH`，≤ 1 格）；
 * - 受击 / 闪避：目标棋子组左右抖动 `shake × FX_SHAKE_CELLS` 格；
 * - 扩散环：环形 `Sprite` 从目标格心放大并淡出（治疗 / 增益 / 复活 / 探索 / 冲击 / 兜底）。
 *
 * 所有临时对象都挂 `pickPassThrough`（不参与射线拾取、不抢点击）。表演结束由页面调 `clearActionFx()`：
 * 复位被位移的棋子、移除全部临时精灵并释放贴图 / 材质、删除只读标尺，回到按需渲染。
 */
interface FxSpriteEntry {
  object: import('three').Sprite
  texture: import('three').Texture
  material: import('three').Material
  signature: string
}

const fxObjects = new Map<string, FxSpriteEntry>()
/** 本帧被动作反馈改过位置的棋子（下一帧 / 收尾时复位到自己的格心）。 */
const fxTouchedTokens = new Set<string>()

function easeFxOutCubic(t: number): number {
  const c = 1 - Math.min(1, Math.max(0, t))
  return 1 - c * c * c
}

function makeFxTextSprite(
  THREE_: typeof import('three'),
  text: string,
  color: string
): { sprite: import('three').Sprite; texture: import('three').Texture; material: import('three').Material } {
  const canvas = document.createElement('canvas')
  const fontSize = 96
  const font = `900 ${fontSize}px "Microsoft YaHei", "PingFang SC", sans-serif`
  const probe = canvas.getContext('2d')
  let textWidth = Math.max(fontSize, text.length * fontSize)
  if (probe) {
    probe.font = font
    textWidth = Math.ceil(probe.measureText(text).width)
  }
  canvas.width = Math.max(32, textWidth + 64)
  canvas.height = fontSize + 56
  const ctx = canvas.getContext('2d')
  if (ctx) {
    ctx.font = font
    ctx.textAlign = 'center'
    ctx.textBaseline = 'middle'
    ctx.lineJoin = 'round'
    ctx.lineWidth = 16
    ctx.strokeStyle = 'rgba(8, 14, 26, 0.92)'
    ctx.strokeText(text, canvas.width / 2, canvas.height / 2 + 4)
    ctx.fillStyle = color
    ctx.fillText(text, canvas.width / 2, canvas.height / 2 + 4)
  }
  const texture = new THREE_.CanvasTexture(canvas)
  texture.needsUpdate = true
  const material = new THREE_.SpriteMaterial({
    map: texture,
    transparent: true,
    depthTest: false,
    depthWrite: false
  })
  const sprite = new THREE_.Sprite(material)
  const baseX = canvas.width * 0.0052
  const baseY = canvas.height * 0.0052
  // three-shim 的 scale 没有 x/y 读取成员，基准缩放存 userData（与名字 Sprite 同一做法）。
  sprite.userData.fxBaseX = baseX
  sprite.userData.fxBaseY = baseY
  sprite.scale.set(baseX, baseY, 1)
  return { sprite, texture, material }
}

function makeFxGlowSprite(
  THREE_: typeof import('three'),
  color: string
): { sprite: import('three').Sprite; texture: import('three').Texture; material: import('three').Material } {
  const canvas = document.createElement('canvas')
  canvas.width = 128
  canvas.height = 128
  const ctx = canvas.getContext('2d')
  if (ctx) {
    const grad = ctx.createRadialGradient(64, 64, 2, 64, 64, 62)
    grad.addColorStop(0, 'rgba(255, 255, 255, 1)')
    grad.addColorStop(0.35, color)
    grad.addColorStop(1, 'rgba(255, 255, 255, 0)')
    ctx.fillStyle = grad
    ctx.beginPath()
    ctx.arc(64, 64, 62, 0, Math.PI * 2)
    ctx.fill()
  }
  const texture = new THREE_.CanvasTexture(canvas)
  texture.needsUpdate = true
  const material = new THREE_.SpriteMaterial({
    map: texture,
    transparent: true,
    depthTest: false,
    depthWrite: false
  })
  const sprite = new THREE_.Sprite(material)
  sprite.scale.set(0.36, 0.36, 1)
  return { sprite, texture, material }
}

function makeFxRingSprite(
  THREE_: typeof import('three'),
  color: string
): { sprite: import('three').Sprite; texture: import('three').Texture; material: import('three').Material } {
  const canvas = document.createElement('canvas')
  canvas.width = 256
  canvas.height = 256
  const ctx = canvas.getContext('2d')
  if (ctx) {
    ctx.strokeStyle = color
    ctx.lineWidth = 22
    ctx.globalAlpha = 0.95
    ctx.beginPath()
    ctx.arc(128, 128, 96, 0, Math.PI * 2)
    ctx.stroke()
    ctx.strokeStyle = 'rgba(255, 255, 255, 0.85)'
    ctx.lineWidth = 7
    ctx.beginPath()
    ctx.arc(128, 128, 96, 0, Math.PI * 2)
    ctx.stroke()
  }
  const texture = new THREE_.CanvasTexture(canvas)
  texture.needsUpdate = true
  const material = new THREE_.SpriteMaterial({
    map: texture,
    transparent: true,
    depthTest: false,
    depthWrite: false
  })
  const sprite = new THREE_.Sprite(material)
  sprite.scale.set(0.5, 0.5, 1)
  return { sprite, texture, material }
}

function removeFxObject(key: string): void {
  const entry = fxObjects.get(key)
  if (!entry) {
    return
  }
  scene?.remove(entry.object)
  entry.texture.dispose()
  entry.material.dispose()
  fxObjects.delete(key)
}

function ensureFxSprite(
  key: string,
  signature: string,
  make: () => { sprite: import('three').Sprite; texture: import('three').Texture; material: import('three').Material }
): FxSpriteEntry {
  const existing = fxObjects.get(key)
  if (existing && existing.signature === signature) {
    return existing
  }
  if (existing) {
    removeFxObject(key)
  }
  const made = make()
  made.sprite.userData[PICK_PASS_THROUGH] = true
  scene?.add(made.sprite)
  const entry: FxSpriteEntry = {
    object: made.sprite,
    texture: made.texture,
    material: made.material,
    signature
  }
  fxObjects.set(key, entry)
  return entry
}

/** 把被动作反馈位移过的棋子复位到自己的格心（下一帧重新计算前 / 收尾时）。 */
function resetFxTokenPositions(): void {
  for (const id of fxTouchedTokens) {
    const group = tokenMeshes.get(id)
    const token = props.tokens.find((t) => t.campaignCharacterId === id)
    if (group && token) {
      group.position.set(worldX(token.colNo), tokenBaseY(token.rowNo, token.colNo), worldZ(token.rowNo))
    }
  }
  fxTouchedTokens.clear()
}

/** 页面层每帧调用：按采样结果画动作反馈（只写临时视觉，不改数据、不发请求）。 */
function applyActionFxFrame(sample: ActionFxSample, _plan?: ActionFxPlan): void {
  if (!THREE || !scene || !sceneLive) {
    return
  }
  const THREE_ = THREE
  const canvas = canvasRef.value
  if (canvas && canvas.dataset.actionFx !== sample.marker) {
    canvas.dataset.actionFx = sample.marker
  }
  resetFxTokenPositions()
  const used = new Set<string>()
  for (const cs of sample.cues) {
    if (!cs.active) {
      continue
    }
    const cue = cs.cue
    const from = cue.from
    const to = cue.to ?? cue.from
    // 1) DASH 前冲：行动者朝目标方向冲出再收回（不改目标数据，仅本帧位移）
    if (cue.motion === 'DASH' && cs.dash01 > 0 && from && to && !(from.rowNo === to.rowNo && from.colNo === to.colNo)) {
      const actorGroup = tokenMeshes.get(cue.actorId)
      const actorToken = props.tokens.find((t) => t.campaignCharacterId === cue.actorId)
      if (actorGroup && actorToken) {
        const dCol = to.colNo - from.colNo
        const dRow = to.rowNo - from.rowNo
        const len = Math.hypot(dCol, dRow) || 1
        const dist = FX_DASH_FRACTION * cs.dash01
        actorGroup.position.set(
          worldX(actorToken.colNo) + (dCol / len) * dist,
          tokenBaseY(actorToken.rowNo, actorToken.colNo),
          worldZ(actorToken.rowNo) + (dRow / len) * dist
        )
        fxTouchedTokens.add(cue.actorId)
      }
    }
    // 2) 受击 / 闪避抖动：目标左右轻震（自己打自己只出飘字，不抖）
    if (cue.shake && cs.shake !== 0 && cue.targetId && cue.targetId !== cue.actorId) {
      const targetGroup = tokenMeshes.get(cue.targetId)
      const targetToken = props.tokens.find((t) => t.campaignCharacterId === cue.targetId)
      if (targetGroup && targetToken) {
        targetGroup.position.set(
          worldX(targetToken.colNo) + cs.shake * FX_SHAKE_CELLS,
          tokenBaseY(targetToken.rowNo, targetToken.colNo),
          worldZ(targetToken.rowNo)
        )
        fxTouchedTokens.add(cue.targetId)
      }
    }
    // 3) BOLT 光弹飞行（到达目标即停，随后由冲击环 / 飘字接管）
    if (cue.motion === 'BOLT' && cs.bolt01 < 1 && from && to) {
      const key = `proj-${cue.index}`
      const entry = ensureFxSprite(key, `glow|${cue.color}`, () => makeFxGlowSprite(THREE_, cue.color))
      used.add(key)
      const t = easeFxOutCubic(cs.bolt01)
      const x = worldX(from.colNo) + (worldX(to.colNo) - worldX(from.colNo)) * t
      const z = worldZ(from.rowNo) + (worldZ(to.rowNo) - worldZ(from.rowNo)) * t
      const baseY =
        tokenBaseY(from.rowNo, from.colNo) +
        (tokenBaseY(to.rowNo, to.colNo) - tokenBaseY(from.rowNo, from.colNo)) * t
      entry.object.visible = true
      entry.object.position.set(x, baseY + 0.72 + Math.sin(Math.PI * cs.bolt01) * 0.18, z)
      const sc = 0.34 + 0.08 * Math.sin(Math.PI * cs.bolt01)
      entry.object.scale.set(sc, sc, 1)
      ;(entry.material as import('three').SpriteMaterial).opacity = 1
    }
    // 4) 扩散环（PULSE 动作的原地环 / 命中时的冲击环）
    if (cue.pulse && cs.pulse01 > 0 && cs.pulse01 < 1 && to) {
      const key = `ring-${cue.index}`
      const entry = ensureFxSprite(key, `ring|${cue.color}`, () => makeFxRingSprite(THREE_, cue.color))
      used.add(key)
      entry.object.visible = true
      entry.object.position.set(worldX(to.colNo), tokenBaseY(to.rowNo, to.colNo) + 0.14, worldZ(to.rowNo))
      const size = 0.4 + cs.pulse01 * 1.15
      entry.object.scale.set(size, size, 1)
      ;(entry.material as import('three').SpriteMaterial).opacity = Math.max(0, (1 - cs.pulse01) * 0.9)
    }
    // 5) 飘字（结果提示：-N / +N / 未命中 / 增益 / 复活 / 短句…）
    if (cs.textOpacity > 0 && cue.text !== '') {
      const anchor = to ?? from
      if (anchor) {
        const key = `text-${cue.index}`
        const entry = ensureFxSprite(key, `text|${cue.color}|${cue.text}`, () =>
          makeFxTextSprite(THREE_, cue.text, cue.color)
        )
        used.add(key)
        entry.object.visible = true
        entry.object.position.set(
          worldX(anchor.colNo),
          tokenBaseY(anchor.rowNo, anchor.colNo) + 1.05 + easeFxOutCubic(cs.float01) * FX_TEXT_RISE_CELLS,
          worldZ(anchor.rowNo)
        )
        const baseX = Number(entry.object.userData.fxBaseX ?? 1)
        const baseY = Number(entry.object.userData.fxBaseY ?? 1)
        const pop = 0.82 + 0.28 * Math.min(1, cs.float01 / 0.14)
        entry.object.scale.set(baseX * pop, baseY * pop, 1)
        ;(entry.material as import('three').SpriteMaterial).opacity = cs.textOpacity
      }
    }
  }
  for (const [key, entry] of fxObjects) {
    if (!used.has(key)) {
      entry.object.visible = false
    }
  }
  needsRender = true
}

/** 页面层在表演结束 / 跳过 / 卸载时调用：清临时精灵、复位棋子、删只读标尺。 */
function clearActionFx(): void {
  resetFxTokenPositions()
  for (const key of [...fxObjects.keys()]) {
    removeFxObject(key)
  }
  const canvas = canvasRef.value
  if (canvas && canvas.dataset.actionFx !== undefined) {
    delete canvas.dataset.actionFx
  }
  needsRender = true
}

// ---------- 生命周期 ----------

async function init(): Promise<void> {
  const canvas = canvasRef.value
  const host = hostRef.value
  if (!canvas || !host) {
    return
  }
  try {
    THREE = await import('three')
  } catch (e) {
    webglFailed.value = true
    errorText.value = `3D 渲染库加载失败：${e instanceof Error ? e.message : String(e)}`
    return
  }
  try {
    renderer = new THREE.WebGLRenderer({ canvas, antialias: true, alpha: false })
  } catch (e) {
    // 没有 WebGL2 / 上下文被禁用 → 让页面回退到 2D
    webglFailed.value = true
    errorText.value = `本机不能创建 WebGL 上下文：${e instanceof Error ? e.message : String(e)}`
    return
  }
  renderer.setPixelRatio(Math.min(2, window.devicePixelRatio || 1))
  renderer.setClearColor(COLOR_BG, 1)

  scene = new THREE.Scene()
  camera = new THREE.PerspectiveCamera(45, 1, 0.1, 500)
  raycaster = new THREE.Raycaster()
  pointer = new THREE.Vector2()

  resize()
  rebuildScene()

  resizeObserver = new ResizeObserver(() => resize())
  resizeObserver.observe(host)
  rafId = requestAnimationFrame(tick)
}

function teardown(): void {
  // 卸载时把未完成的动画兑现掉（否则页面 `await playMovePath(...)` 会永远挂住）
  finishMoveAnimation()
  // D184：动作反馈的临时精灵 / 位移复位 / 只读标尺一并清掉（避免卸载后留着悬空引用）
  clearActionFx()
  sceneLive = false
  currentRing = null
  currentRingMaterial = null
  currentActorFxId = null
  hoveredTokenId = null
  tokenFx.clear()
  clearFxDataset()
  cellCenters.value = []
  // ：作废所有在途的立绘贴图回调（回来时会自行 dispose 掉贴图）
  buildGeneration += 1
  if (rafId) {
    cancelAnimationFrame(rafId)
    rafId = 0
  }
  resizeObserver?.disconnect()
  resizeObserver = null
  if (scene) {
    for (const child of [...scene.children]) {
      disposeObject(child)
    }
    scene.clear()
  }
  renderer?.dispose()
  renderer = null
  scene = null
  camera = null
  raycaster = null
  pointer = null
  cellPickers = []
  tokenMeshes.clear()
  portraitPlanes.clear()
  cellMaterials.clear()
  typeMeshes.clear()
  // 批次 134：格类型贴图缓存归组件所有 → 卸载时就地释放（共享的，重建时不释放）
  cellTextureEpoch += 1
  for (const texture of cellTextures.values()) {
    texture.dispose()
  }
  cellTextures.clear()
  sharedCellTextures.clear()
  pendingCellTextures.clear()
  // 批次 160 / D176：迷雾贴图也归组件所有，卸载时就地释放（重建时复用，见 fogMistTexture）
  fogMistTexture?.dispose()
  fogMistTexture = null
  THREE = null
}

onMounted(() => {
  // 批次 134 / D158：格类型贴图的地址表（与字典同一时机；失败静默降级为字典色）
  void cellImages.load()
  void init()
})

onBeforeUnmount(() => {
  teardown()
})

// 数据变化 → 重建场景（图 / 角色 / 可达格 / 本次路径都可能变）
watch(
  () => [
    props.cells,
    props.buildings,
    props.tokens,
    props.reachable,
    props.effectCells,
    props.path,
    props.targetCharacterIds,
    props.nameVisibleIds,
    props.vision
  ],
  () => {
    rebuildScene()
  },
  { deep: false }
)

// 尺寸变化（容器布局变了）
watch(
  () => [props.rowCount, props.colCount],
  () => {
    rebuildScene()
  }
)

/**
 * ：地面颜色来自字典 `MAP_CELL_TYPE` 的 `colorValue`。
 *
 * 字典是**异步加载**的（页面进来时 `dict.load()`），而场景可能在字典到位前就建好——
 * 那时只能拿 `COLOR_FLOOR` 兜底。所以字典加载状态一变就重建一次场景（代价：几毫秒，
 * 且只在首次进入战役桌面时发生一次）。
 */
watch(
  () => [dict.state.loaded, dict.state.groups.length] as const,
  () => {
    rebuildScene()
  }
)

/**
 * 批次 134 / D158：格类型图片地址表到位 / 每张图下完 `revision` 都会 +1。
 *
 * 这里**不重建场景**（贴图到货只是换一张 map，重建反而把实例缓冲全重传一遍），
 * 只做两件事：① 把已缓存的贴图就地贴到材质上；② 对还没缓存的类型发起加载。
 * 地址表没到位时 `syncCellTextures()` 什么都不做（`urls` 为空），所以这个 watch
 * 天然覆盖「先建场景、后拿到地址」的顺序。
 */
watch(
  () => cellImages.state.revision,
  () => {
    syncCellTextures()
  }
)

defineExpose({
  /** 能不能用 3D（false 时页面该回退到 2D）。 */
  webglFailed,
  /** 缩放档位（冒烟断言用）。 */
  zoom,
  /**
   * 播一段移动动画（§59.1 第 4 条）：棋子沿路径逐格移动，Promise 在动画结束时兑现。
   * 页面在 MOVE 请求成功后调用，动画完再 `loadBoard()` 用真值重建。
   */
  playMovePath,
  /** D184 动作反馈：页面层每帧把 `sampleActionFx` 的采样结果交给渲染器画（只读视觉、不改数据）。 */
  applyActionFxFrame,
  /** D184 动作反馈：表演结束 / 跳过 / 卸载时清临时精灵、复位棋子并移除 `data-action-fx` 标尺。 */
  clearActionFx,
  /**
   * 重置视角：缩放 / 旋转 / 平移**平滑过渡**回最初状态（批次 169 按钮 / 批次 170 加过渡）。
   * 立即返回；动画在渲染循环里逐帧推进。
   */
  resetView: () => {
    startViewReset()
  }
})
</script>

<template>
  <div
    ref="hostRef"
    class="board-3d"
    :data-busy="busy ? '1' : '0'"
    :data-entrance-count="entranceCount"
  >
    <canvas
      ref="canvasRef"
      class="board-canvas"
      data-testid="campaign-board-3d"
      :data-row-count="rowCount"
      :data-col-count="colCount"
      :data-chapter-no="chapterNo ?? ''"
      :data-token-count="tokens.length"
      :data-reachable-count="reachable.length"
      :data-effect-count="(effectCells ?? []).length"
      :data-path-count="path.length"
      :data-animating="animating ? '1' : '0'"
      :data-move-pose="movePoseText ?? undefined"
      :data-portrait-count="portraitPlaneCount"
      :data-visible-label-count="visibleLabelCount"
      :data-entrance-count="entranceCount"
      :data-cell-centers="cellCenters.join(',')"
      :data-speech-bubble-lines="speechBubbleLineCount"
      :data-fog-enabled="fogGrid.enabled ? 'true' : 'false'"
      :data-fog-visible-count="fogGrid.visibleCount"
      :data-fog-explored-count="fogGrid.exploredCount"
      :data-fog-hidden-count="fogGrid.hiddenCount"
      :data-fog-style="fogGrid.enabled ? FOG_STYLE : 'none'"
      :data-fog-ghost="fogGrid.enabled ? '1' : '0'"
      :data-fog-preview="props.vision?.fogPreview ? '1' : '0'"
      :data-zoom="zoom"
      :data-yaw="yaw"
      :data-pitch="pitch"
      :data-focus="focusX + ',' + focusZ"
      @pointerdown="onPointerDown"
      @pointermove="onPointerMove"
      @pointerup="onPointerUp"
      @pointercancel="onPointerUp"
      @pointerleave="onPointerLeave"
      @wheel="onWheel"
      @contextmenu="onContextMenu"
    />
    <div v-if="webglFailed" class="fallback-hint" data-testid="board-3d-fallback">
      3D 不可用（{{ errorText }}），已回退到 2D 平面图。
    </div>
    <div class="legend" data-testid="campaign-board-legend">
      <span class="dot npc" /> NPC
      <span class="dot player" /> 玩家角色
      <span class="dot current" /> 当前行动者
      <span class="dot reachable" /> {{ reachableLabel }}
      <span v-if="(effectCells ?? []).length > 0" class="legend-item" data-testid="campaign-board-legend-effect">
        <span class="dot effect" /> 作用范围
      </span>
      <span class="dot path" /> 本次路径
      <span v-if="entranceCount > 0" class="legend-item" data-testid="campaign-board-legend-entrance">
        <span class="dot entrance" /> 入口
      </span>
      <!-- 批次 148（契约 §140.5）：迷雾三态图例；主持人视角（enabled = false）不显示。 -->
      <template v-if="fogGrid.enabled">
        <span class="legend-item" data-testid="campaign-board-legend-fog-visible">
          <span class="dot fog-visible" /> 视野内（{{ fogGrid.visibleCount }} 格）
        </span>
        <span class="legend-item" data-testid="campaign-board-legend-fog-explored">
          <span class="dot fog-explored" /> 已探索、视野外（{{ fogGrid.exploredCount }} 格）
        </span>
        <span class="legend-item" data-testid="campaign-board-legend-fog-hidden">
          <span class="dot fog-hidden" /> 未探索（{{ fogGrid.hiddenCount }} 格）
        </span>
      </template>
      <span class="hint">地面按地形贴图（缺图用字典色）· 左键拖曳平移 · 右键拖动旋转 · 滚轮缩放 · 点格移动 · 右键看详情</span>
    </div>
  </div>
</template>

<style scoped>
.board-3d {
  position: relative;
  width: 100%;
  height: 100%;
  min-height: 320px;
  background: #f4f6fa;
  border-radius: 8px;
  overflow: hidden;
}
.board-canvas {
  display: block;
  width: 100%;
  height: 100%;
  cursor: grab;
  touch-action: none;
}
.board-canvas:active {
  cursor: grabbing;
}
.board-3d[data-busy='1'] .board-canvas {
  cursor: progress;
}
.fallback-hint {
  position: absolute;
  inset: 40% 10% auto 10%;
  padding: 12px 16px;
  background: rgba(254, 243, 199, 0.96);
  border: 1px solid #f59e0b;
  border-radius: 6px;
  color: #92400e;
  font-size: 13px;
  text-align: center;
}
.legend {
  position: absolute;
  left: 10px;
  bottom: 8px;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 4px 10px;
  background: rgba(255, 255, 255, 0.86);
  border-radius: 999px;
  font-size: 12px;
  color: #334155;
}
.dot {
  display: inline-block;
  width: 10px;
  height: 10px;
  border-radius: 50%;
  margin-right: 2px;
  vertical-align: middle;
}
.dot.npc {
  background: #ef4444;
}
.dot.player {
  background: #3b82f6;
}
.dot.current {
  background: #f59e0b;
}
.dot.reachable {
  background: #22c55e;
}
.dot.effect {
  background: #f97316;
}
.dot.path {
  background: #2563eb;
}
.dot.entrance {
  background: #22d3ee;
  border: 1px solid #b45309;
  border-radius: 2px;
  transform: rotate(45deg);
}
/* 批次 148（契约 §140.5）：迷雾三态图例，与场景里的蒙层同一套色值。 */
.dot.fog-visible {
  background: #e9edf2;
}
.dot.fog-explored {
  background: linear-gradient(135deg, rgba(122, 146, 168, 0.62), rgba(147, 167, 184, 0.34));
}
.dot.fog-hidden {
  background: linear-gradient(135deg, #93a7b8, #d7e2ec 55%, #93a7b8);
}
.hint {
  margin-left: 6px;
  color: #64748b;
}
</style>
