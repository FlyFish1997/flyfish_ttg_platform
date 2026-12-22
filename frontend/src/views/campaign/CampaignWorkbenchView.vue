<script setup lang="ts">
import { computed, defineAsyncComponent, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ApiError } from '../../api/client'
import {
  aiApi,
  campaignApi,
  campaignCharacterApi,
  characterAbilityApi,
  characterItemApi,
  itemApi,
  positionApi,
  skillApi
} from '../../api/endpoints'
import type {
  BoardChapterView,
  CampaignActionView,
  CampaignBoardBuildingView,
  CampaignBoardCharacterView,
  CampaignBoardView,
  CampaignCharacterView,
  CampaignDialogueView,
  CampaignSkillCooldownView,
  CharacterItemView,
  CharacterSkillView,
  ItemView,
  SkillCostView,
  SkillView
} from '../../api/types'
import { dict } from '../../stores/dict'
import { auth } from '../../stores/auth'
import CampaignBoardCanvas from '../../components/campaign/CampaignBoardCanvas.vue'
// 批次 153（契约 §144.2 / §144.7）：换章落位与「新角色落位」共用同一个「战役桌面式」点位选择器。
import CampaignPlacePicker from '../../components/campaign/CampaignPlacePicker.vue'
// （契约 §56.3）：当前行动者的背包 / 状态 / 装备三块（桌面下方）。
import CampaignBagPanel from '../../components/campaign/CampaignBagPanel.vue'
import CampaignStatePanel from '../../components/campaign/CampaignStatePanel.vue'
import CampaignEquipPanel from '../../components/campaign/CampaignEquipPanel.vue'
import CampaignBuffPanel from '../../components/campaign/CampaignBuffPanel.vue'
// 批次 127（契约 §120 / 业务规则 §72）：回合条改成「回合数 + 参与排序角色立绘带」。
import CampaignTurnOrderStrip from '../../components/campaign/CampaignTurnOrderStrip.vue'
// 新版桌面（用户 2026-12-12）的三块新骨架：底部总面板页签栏 / 左侧主持人浮板 / 右侧两张短框。
// 三者都是**纯展示**组件：不发请求、不读 store，动作一律回抛给本页处理。
import CampaignActionDock from '../../components/campaign/CampaignActionDock.vue'
import CampaignHostPanel from '../../components/campaign/CampaignHostPanel.vue'
import CampaignLogDock from '../../components/campaign/CampaignLogDock.vue'
// 角色状态表：两版共用同一份列定义（新版放在右侧短框里，老版仍在行动面板下方）。
import CampaignCharacterRoster from '../../components/campaign/CampaignCharacterRoster.vue'
// 2026-12-15：复古 d20 投掷动画（命中判定改版）；骰值来自后端即时回执。
import DiceRollOverlay from '../../components/campaign/DiceRollOverlay.vue'
import type { DiceRollItem } from '../../components/campaign/DiceRollOverlay.vue'
// D184（契约 §162）：动作反馈的选型 / 时间轴纯函数（第三层表演库 + 第四层队列采样）。
import {
  applyReducedMotion,
  displayDamageValue,
  fxKindLabel,
  planActionFx,
  positionsOfCharacters,
  sampleActionFx,
  type ActionFxDefinition,
  type ActionFxPlan,
  type ActionFxReceipt,
  type ActionFxSample
} from '../../components/campaign/actionFx'
// 批次 99 第二部分（D122 / 契约 §91.9）：战役桌面里的两个管理入口——
// 「物品 / 装备」用与「我的角色卡」同一个面板（写接口带 campaignId 上下文），
// 「技能 / 天赋」用同一个天赋/技能面板（同样带上下文）。
import CharacterItemsPanel from '../character/CharacterItemsPanel.vue'
import CharacterAbilitiesPanel from '../../components/character/CharacterAbilitiesPanel.vue'
// 3D 渲染层（three.js 在组件内动态 import，不进主包）；2D 版本保留作回退。
const CampaignBoard3D = defineAsyncComponent(() => import('../../components/campaign/CampaignBoard3D.vue'))
import type {
  BoardCanvasBuilding,
  BoardCanvasCell,
  BoardCanvasToken,
  BoardCanvasActorVision,
  BoardCanvasVision,
  BoardContextTarget
} from '../../components/campaign/boardTypes'
import { cellKey, chebyshev, findPath, reachableCells } from './boardLogic'
import { decodeActorVision, decodeTargetVisibility } from '../../components/campaign/visionFog'
import type { PathStep } from './boardLogic'
// 批次 76 / 契约 §2：「该格增减益」的效果摘要与类别中文复用增减益模块的同一份口径
// （`effectTarget = ATTR` 显示属性名、否则显示目标名——各写一遍必然打脸）。
import { categoryLabelOf, effectsSummaryOf } from '../buff/buffShared'
// 批次 81 / 契约 §78.1：「无限回合」哨兵值 -1（业务规则契约 §35 R8：界面显示「无限」）。
import { PERMANENT_ROUNDS, skillCostRowLabel } from '../../components/ability/abilityShared'

/**
 * **战役桌面**（`docs/接口契约.md` §54.10；原方案文档 `docs/战役管理重做方案.md` 已删除）。
 *
 * 同一个组件承载两条路由（§54.10）：
 * - `/campaigns/:id` → **店家模式**（可操作本战役全部 NPC，管理区入口指向 `/campaigns/:id/manage`）；
 * - `/my-campaigns/:id` → **玩家模式**（只操作自己的卡；管理区入口不出现）。
 *
 * ## 数据来源只有一条链
 *
 * `GET /api/campaigns/{id}/board`（§54.5）**一次拿齐**：当前回合行动者所在地图（批次 85 起默认；
 * 找不到回退当前进度章节，来源看 `mapSource`）+ 格子 + 落位 +
 * 全部角色位置与状态 + 进行中战斗（含 `currentActorParticipantId`）。派生字段服务端拼好了，
 * 所以这里**不 join 任何别的列表接口**——否则「谁先行动」会有两个真源。
 *
 * 只有三处例外，都是"board 里没有、又必须知道"的：
 * 1. **剩余体力 / 体力上限**：`/board` 自 `characters[].staminaPoint` / `battle.participants[].staminaPoint`
 *    起就带上（追加；此后起**上限是推导值** `等级 × 2 + 有效敏捷`，§60.1 第 2 条）。
 *    board 没带（老后端）时才兜底 `GET /api/characters/{id}/position?mapId=`；
 *    两级都读不到就**不算可达格**，只提示——不猜一个体力值。
 * 2. **物品 / 技能候选**：`GET /api/characters/{id}/items` 与 `.../abilities`（面板打开时才读）。
 * 3. **物品 / 技能的距离值**（目标过滤要用）：距离在**定义**上，持有 / 装配列表不带 →
 *    按需读 `GET /api/items/{id}` / `GET /api/skills/{id}` 并缓存（只读、失败按默认 1）。
 *
 * 角色详情（等级 / 职业 / 生命 / 精神 / 点数）**不在**例外里：此后起由 `/board` 的角色聚合
 * 一次给出（§60.1 第 3 条），状态页直接用，**不新增接口**。
 *
 * ## 严格回合（§54.3）与「面板是否可用」
 *
 * - 战斗中当前行动者 = board 的 `currentActorParticipantId`；**它是 `null` 时说明先手未结算**，
 *   界面提示「先手未结算」并把面板禁用（后端此时不强制顺序，但界面不替它猜顺序）；
 * - 店家：当前行动者是任何参战者都能操作（§54.8 后端 `SHOP_OR_ADMIN` 放行）；
 * - 玩家：只有当前行动者**是自己的卡**时面板可用，否则提示「还没轮到你」（`40948`）。
 *
 * ## 无战斗时的面板行动者（/ 业务规则契约 §18.1、接口契约 §57.7 第 3 条）
 *
 * 回合是**战役层**的统一概念，**不区分「战斗回合」与「非战斗回合」**；战斗只是回合内的一种行为场景。
 * **批次 112/113（契约 §103.6 / §105，用户 2026-11-19 两次追加）起**：`turn_order` 全空
 * （行动顺序未排）时**玩家与 NPC 都不能动**——必须先由主持人「开始战役」；开始后只有**当前行动者**
 * 能行动（「按行动规则，非角色回合时角色不可行动」，NPC 侧同样受限）。
 * 旧口径「未结算 = 谁都能动」已废止（原待办 D85 的兜底一并删除）。
 *
 * 实现：面板行动者 `panelActor` = 战役层当前行动者
 * （没有就是 null，**不再回落到任何卡**）。六类动作
 * （移动 / 物品 / 技能 / 攻击 / 对话 / 结束回合）的可用性都按它判。
 * 「状态 / 背包 / 装备」三块的**只读绑定**另有兜底（`inspectCharacter`）：那不是行动，不受回合限制。
 * **批次 77 起**「移动」**统一**走战役层 `POST /api/campaigns/{id}/actions`（`actionType = MOVE`）；
 * 批次 65 局部 §1.6 的「无战斗走 `PUT position`」例外**已废止**。
 *
 * ## 玩家模式为什么仍然画全部棋子
 *
 * §54.10 的「只显示自己的角色」口径落在**可操作集合**上。地图上不画别人的棋子会直接违背用户
 * 2026-10-28 的原话「无论是 NPC 还是玩家的角色都应该在地图上」；而战斗内的行动、对话本来就
 * 是公开可见的（§54.6 / §54.8）。所以：**画布画全部**，但「我的角色 / 行动者 / 物品 / 技能 /
 * 只读的对手」这些**操作面**只给自己的卡，管理区入口不出现。
 *
 * ## 移动的唯一出口（批次 77 / 契约 §58 + 批次 77 §4）
 *
 * **桌面移动一律** `POST /api/campaigns/{id}/actions`（`actionType = MOVE`），战斗只是上下文；
 * 请求体带**途经格** `pathCells`（不含起点、含终点），后端校验后以它为准。
 * `PUT /api/characters/{id}/position` 只保留「站位 / 放位 / 离场 / 地图编辑放移 NPC」，不再承担桌面移动。
 *
 * 可达格由前端 BFS（`boardLogic.reachableCells`）算，**只是高亮**：后端不新增可达性复核
 * （§54.13 末条），所以点一个没高亮的格子也不会被前端硬拦——真判定仍在后端。
 */

const route = useRoute()
const router = useRouter()

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'
/** 右侧面板的四种行动模式（§54.1 第 4 条：移动 / 物品 / 技能 / 对话）。 */
/**
 * 行动面板的模式（加 `attack`）。
 *
 * `attack` = **武器伤害**（`WEAPON_DAMAGE`）：（§55.4）把「店家不能替玩家操作玩家卡」
 * 收紧之后，玩家在界面上发起攻击的**唯一入口**就是战役桌面——战斗台是店家专属页，玩家进不去。
 */
type PanelMode = 'none' | 'move' | 'item' | 'skill' | 'say' | 'attack' | 'give' | 'explore'

/** 路由参数名两条路由都用 `campaignId`。 */
const campaignId = computed(() => String(route.params.campaignId ?? ''))
/**
 * 玩家模式判定：**按路由名**，不按「当前账号是不是玩家」——
 * 店家也可能从「我的战役」进（§14.6 裁定：玩家侧页面登录即可进），那时仍该是玩家模式。
 * 批次 D181：玩家**新版**桌面路由 `my-campaign-board-v2` 也必须判为玩家模式，
 * 否则 shopMode 误真 → 玩家看到店家主持区、且 isV2Desktop 误假（新版布局整个不渲染）。
 */
const isPlayerMode = computed(() => route.name === 'my-campaign-board' || route.name === 'my-campaign-board-v2')
const myUserId = computed(() => auth.state.user?.userId ?? '')
const shopMode = computed(() => !isPlayerMode.value)

// ---------- 只读聚合 ----------

const loading = ref(false)
const errorText = ref('')
const board = ref<CampaignBoardView | null>(null)

/**
 * （批次 121 / 用户反馈第 1 条）行动记录与桌面**同一行等高**。
 *
 * 实现方式：量**画布卡片**的实际高度，给行动记录卡片写内联 `height`。
 * 为什么不用纯 CSS（`align-items: stretch` + `height: 0/min-height: 100%` 或 `contain: size`）：
 * 实测会让 Element Plus 的 `v-loading` 遮罩 / 卡片尺寸进入抖动，点击按钮时遮罩一直拦截指针事件。
 * 这里用 ResizeObserver 跟着画布卡片的高度走，日志卡内容区自己滚动。
 */
const canvasCardRef = ref<{ $el?: HTMLElement } | null>(null)
const logCardHeight = ref<number | null>(null)
const isWideLayout = ref(true)
let canvasResizeObserver: ResizeObserver | null = null

function syncLogCardHeight(): void {
  if (!isWideLayout.value) {
    logCardHeight.value = null
    return
  }
  const el = (canvasCardRef.value as { $el?: HTMLElement } | null)?.$el
  if (!el) {
    logCardHeight.value = null
    return
  }
  const height = Math.round(el.getBoundingClientRect().height)
  logCardHeight.value = height > 0 ? height : null
}

function observeCanvasCard(): void {
  canvasResizeObserver?.disconnect()
  canvasResizeObserver = null
  const el = (canvasCardRef.value as { $el?: HTMLElement } | null)?.$el
  if (el && typeof ResizeObserver !== 'undefined') {
    canvasResizeObserver = new ResizeObserver(() => syncLogCardHeight())
    canvasResizeObserver.observe(el)
  }
  syncLogCardHeight()
}

function onWindowResize(): void {
  isWideLayout.value = window.innerWidth > 1280
  syncLogCardHeight()
}

watch(board, () => void nextTick(observeCanvasCard))

/**
 * **章节选择器的值**（契约 §64.2 / §82，批次 85 D107）。
 *
 * - `AUTO` = **跟随当前行动者**（默认）：`loadBoard` **不传** `chapterNo`，由后端按
 *   「当前回合行动者所在地图（找不到回退当前进度章节）」解析；
 * - 数字 = **手动查看第 N 章**：带 `chapterNo` 重新拉 `/board`，行为与批次 64 逐字一致。
 *
 * 为什么用字符串哨兵而不是把 `null` 塞给 `el-select`：Element Plus 把 `null` 当「空值」，
 * 会显示 placeholder 而不是「跟随行动者」这个选项文案。`null` 语义收敛在
 * {@link selectedChapterNo} 一处（= 不向服务端传参）。
 */
const AUTO_CHAPTER = 'AUTO'
const chapterSelection = ref<number | typeof AUTO_CHAPTER>(AUTO_CHAPTER)

/**
 * **传给 `/board` 的 `chapterNo`**：`null` = 跟随（**不传**章节号）；数字 = 手动查看该章。
 *
 * ⚠️ 批次 85 起**不再把响应 `chapterNo` 写回**这里（旧实现会把「跟随」悄悄固化成「手动第 N 章」）：
 * 响应的 `chapterNo` 是「本次展示的地图所在章节」，跟随模式下它随行动者变，是**结果**不是**选择**。
 * 同理刷新 / 行动后重拉都保持当前模式：`AUTO` 就一直不带参，手动就一直带同一个章号。
 */
const selectedChapterNo = computed<number | null>(() =>
  chapterSelection.value === AUTO_CHAPTER ? null : chapterSelection.value
)

/** 正在展示的地图属于第几章（以**响应**为准；跟随模式下 = 行动者所在地图的章节，可能早于进度章）。 */
const boardChapterNo = computed<number | null>(() => board.value?.chapterNo ?? null)
/** 可切换的章节清单（后端已按 `chapterNo` 升序且只含 1..当前进度章节，前端不再二次过滤）。 */
const boardChapters = computed<BoardChapterView[]>(() => board.value?.chapters ?? [])

/** **当前进度章节**序号（`chapters[]` 里 `isCurrent` 的那项；后端没给清单时 `null`）。 */
const progressChapterNo = computed<number | null>(
  () => boardChapters.value.find((ch) => ch.isCurrent)?.chapterNo ?? null
)

/**
 * 地图来源提示（契约 §82 / 批次 85 §5.3）：**跟着 `mapSource` 说，不按前端选择猜**。
 *
 * - `ACTOR` =「地图跟随当前行动者」（行动者还停在旧章时带章节号——用户拍板「旧章也跟随」）；
 * - `ACTOR_FALLBACK` =「地图回退：当前进度章节」（行动者为空 / 没位置 / 图不可用）；
 * - `CHAPTER` =「手动查看第 N 章」；
 * - 响应没有 `mapSource`（同批后端改动未落地）：只把**手动模式**说清楚，不替服务端编来源。
 */
const mapSourceLabel = computed<string>(() => {
  const source = board.value?.mapSource ?? ''
  const no = boardChapterNo.value
  if (source === 'ACTOR') {
    const isOldChapter = no !== null && progressChapterNo.value !== null && no !== progressChapterNo.value
    return isOldChapter ? `地图跟随当前行动者（第 ${no} 章）` : '地图跟随当前行动者'
  }
  if (source === 'ACTOR_FALLBACK') {
    return '地图回退：当前进度章节'
  }
  if (source === 'CHAPTER') {
    return `手动查看第 ${no ?? '?'} 章`
  }
  return selectedChapterNo.value !== null && no !== null ? `手动查看第 ${no} 章` : ''
})

/** 行动流水（`GET /api/campaigns/{id}/actions`，§57.4）。 */
const actions = ref<CampaignActionView[]>([])
/**
 * **不带筛选**的行动流水快照（批次 146）。
 *
 * 为什么除了 {@link actions} 还要留这一份：行动流水的用途有两类——
 * ① 给人看的列表（要能按回合 / 关键词筛）；
 * ② **规则判定的依据**（{@link weaponUsedThisRound}「本回合这件武器用过没有」、
 *    {@link roundActionCount}「本回合已行动几次」）。
 * 第 ② 类**不能被筛选影响**：用户筛到第 2 回合时，若判定只看到第 2 回合的行，
 * 「这回合是否已用武器」就恒为 false，玩家会点出必然被后端拒（一回合一次）的第二次攻击。
 * 所以只有**筛选生效**时才多拉一次全量（多一次请求），判定一律读这一份。
 */
const actionsAll = ref<CampaignActionView[]>([])
const actionsLoading = ref(false)
const actionsError = ref('')

// ---------- 行动记录筛选（批次 146 / D150 需求 5 / 契约 §138.3）----------
/**
 * 筛选条件走**服务端**（`GET /actions?roundNo=&keyword=`），不在前端过滤。
 *
 * 为什么必须走服务端：`actionRows` 只装本页已拉回来的那一段，前端过滤会把「第 5 回合的记录」
 * 变成「本次返回里的第 5 回合记录」——条数会随刷新时机变化，用户看到的「N 条」就不是真值。
 * `null` / 空串 = 没筛选（不传该参数），与「重置」同一语义。
 */
const actionRoundFilter = ref<number | null>(null)
const actionKeyword = ref('')
/**
 * **已生效**的筛选（点「查询」那一刻的快照）。
 *
 * 为什么不直接读上面的输入框：刷新按钮 / 行动后重拉 `/board` 也会走 `loadActions`，
 * 若读输入框，用户「改了回合但没点查询」时一次后台刷新就会把列表悄悄换掉——
 * 筛选是用户显式动作，只应由「查询 / 重置」改变。
 */
const appliedActionQuery = ref<{ roundNo: number | null; keyword: string }>({ roundNo: null, keyword: '' })

// ---------- 对话查看（批次 146 / D150 需求 4 / 契约 §138.3）----------
const dialogueVisible = ref(false)
const dialogues = ref<CampaignDialogueView[]>([])
const dialogueLoading = ref(false)
const dialogueError = ref('')
const dialogueRoundFilter = ref<number | null>(null)
const dialogueRoleFilter = ref('')
const dialogueKeyword = ref('')
/** 弹窗里「已生效」的筛选（同 {@link appliedActionQuery} 的理由）。 */
const appliedDialogueQuery = ref<{ roundNo: number | null; characterId: string; keyword: string }>({
  roundNo: null,
  characterId: '',
  keyword: ''
})

/** 当前行动者的剩余体力（可达格 BFS 用）；`null` = 读不到 / 没有位置。 */
const actorStamina = ref<number | null>(null)
/**
 * 当前行动者的体力**上限**（契约 §60.1 第 2 条：`/board` 给的是**推导值**
 * `等级 × 2 + 有效敏捷`，不是 `max_stamina_point` 落点列）。与 {@link actorStamina} 同源读取。
 */
const actorMaxStamina = ref<number | null>(null)
const staminaNote = ref('')

// ---------- 暂停 / 恢复战役（用户 2026-12-13）----------
/**
 * 战役是不是**暂停中**。
 *
 * 暂停中 = 所有角色都不能再行动（后端动作链路按 ONGOING 拦，回 40902）。
 * 前端只用它决定：面板顶部提示语、动作按钮是否可点、主持人面板显示「暂停 / 恢复」。
 */
const paused = computed(() => board.value?.status === 'PAUSED')
/** 只有进行中的战役能暂停（与后端 40902 同一判据）。 */
const canPause = computed(() => board.value?.status === 'ONGOING')
/** 暂停 / 恢复请求进行中（防连点）。 */
const pauseActing = ref(false)

// ---------- 行动面板 ----------

const mode = ref<PanelMode>('none')
const acting = ref(false)
const panelError = ref('')
const panelHint = ref('')

// 2026-12-15：骰子动画覆盖层状态。骰值来自后端即时回执，前端不自行掷骰。
const diceVisible = ref(false)
const diceItems = ref<DiceRollItem[]>([])
const diceResolve = ref<(() => void) | null>(null)

/** 播一次骰子动画并等它结束（5 秒；用户可点「跳过」提前结束）。 */
function playDiceAnimation(result: CampaignActionView): Promise<void> {
  const rolls = result.hitRolls ?? (
    result.hitRoll !== null && result.hitRoll !== undefined
      ? [{
          targetCampaignCharacterId: result.targetCampaignCharacterId,
          hitValue: result.hitValue,
          hitRoll: result.hitRoll,
          isHit: result.isHit,
          critical: null
        }]
      : []
  )
  if (rolls.length === 0) {
    return Promise.resolve()
  }
  const names = new Map(
    (board.value?.characters ?? []).map((c) => [c.campaignCharacterId, c.characterName ?? ''])
  )
  diceItems.value = rolls.map((roll) => ({
    number: roll.hitRoll ?? 0,
    target: roll.hitValue ?? 0,
    hit: roll.isHit === 1,
    critical: roll.hitRoll === 20,
    label: roll.targetCampaignCharacterId
      ? (names.get(roll.targetCampaignCharacterId) ?? undefined)
      : undefined
  }))
  return new Promise<void>((resolve) => {
    diceResolve.value = resolve
    diceVisible.value = true
  })
}

function onDiceDone(): void {
  diceVisible.value = false
  const resolve = diceResolve.value
  diceResolve.value = null
  resolve?.()
}

// ---------- 渲染器、面板页签、结束回合、代打 ----------

/** 3D 渲染开关（§56.2）：默认 3D；`?renderer=2d` 或 WebGL 不可用 → 回退 2D。 */
const use3d = ref(route.query.renderer !== '2d')
const board3dRef = ref<unknown>(null)
/** 2D 渲染器句柄（：移动动画也要在两套渲染器上都能播）。 */
const board2dRef = ref<unknown>(null)
/** 下方四面板的页签（§56.3：行动 / 背包 / 状态 / 装备；批次 99 第二部分给玩家加「技能 / 天赋」）。 */
const panelTab = ref<'action' | 'bag' | 'state' | 'equip' | 'abilities'>('action')

// ---------- 新版桌面（用户 2026-12-12）的布局状态 ----------
/**
 * 新版桌面判定：**按路由名**，与 `isPlayerMode` 同一套口径。
 *
 * 为什么用「同一个组件 + 一个开关」而不是复制一份页面：
 * 新版改的是**布局与分组**（全屏、底部总面板、左侧主持人面板、右侧两张短框），
 * 取数、权限、回合与动作判定一条都没变。复制页面等于把 4400 行逻辑维护两份，
 * 用户对比期间改一处就要同步两处，必然跑偏。
 *
 * 用户第 7 条口径：**新版不覆盖老版**，两者各自独立入口、并列展示，
 * 待用户对比满意后再考虑下线老版 —— 所以老版渲染路径必须逐字保留。
 */
const isV2Desktop = computed(() => isPlayerMode.value ? route.name === 'my-campaign-board-v2' : route.name === 'campaign-board-v2')

/** 底部总面板当前页签（与老版 `panelTab` 是两个独立状态：对比时要能各看各的）。 */
const v2DockTab = ref<'action' | 'bag' | 'state' | 'equip' | 'abilities'>('action')
/**
 * 底部条永远是「条」，正文**不再在条里向下撑开**（用户 2026-12-12 第三次给图 9.PNG 指定的样式）：
 * 点具体功能 → **在桌面正面浮出一个悬浮面板**显示该功能的可操作内容。
 *
 * 为什么改口径：条内向下撑开会把地图挤小；图 9.PNG 的底部条只有一行高度，正文走浮层——
 * 地图保持满屏，操作内容也不丢。
 */
const v2DockFloatVisible = ref(false)
/** 批次 168 第 7 条：二级面板可拖动，坐标与主持人面板同口径（父组件持有、视口坐标）。 */
const v2DockFloatX = ref(0)
const v2DockFloatY = ref(0)
/** 批次 168 第 3 条：行动顺序里选中的角色；桌面名字常驻条件之一。 */
const v2SelectedCharacterId = ref<string | null>(null)
/** 桌面名字常驻集合：当前行动者 + 顺序里选中的角色；其余默认隐藏，悬浮时才显示。 */
const v2NameVisibleIds = computed(() => {
  const ids = new Set<string>()
  const cur = board.value?.currentActorCampaignCharacterId
  if (cur) ids.add(cur)
  if (v2SelectedCharacterId.value) ids.add(v2SelectedCharacterId.value)
  return Array.from(ids)
})
/** 悬浮面板的标题（= 当前功能名），用于浮层头部与无障碍标签。 */
const v2DockFloatTitle = computed(() => ({
  action: '行动',
  bag: '背包',
  state: '状态',
  equip: '装备',
  abilities: '技能 / 天赋'
} as const)[v2DockTab.value])
/** 右侧行动记录框是否展开（默认**收起**：新版桌面优先给地图留画面，两条日志各收成一行标题）。 */
const v2ActionLogOpen = ref(false)
/** 右侧对话记录框是否展开。 */
const v2DialogueOpen = ref(false)
/** 右侧「角色状态」短框是否展开（用户第 2 条：它不进底部总面板，单独成一块）。 */
const v2RosterOpen = ref(false)
/**
 * 主持人面板**默认收起**（用户 2026-12-12 第三次口径）。
 * 收起时不是消失，而是就地收成一颗小挂钮（位置 = 上一次拖动 / 展开时的位置）。
 */
const v2HostPanelVisible = ref(false)
/**
 * 主持人面板位置（视口坐标，受控）。顶部条高约 90px，默认落在它下方，避免压住地图格与顺序条。
 *
 * 这份坐标是**面板与挂钮共用的唯一真源**：展开时是面板左上角，收起时是挂钮左上角——
 * 所以「拖动后收起，收起后的挂钮就停在你拖到的位置」，不会跳回默认点。
 */
const v2HostPanelX = ref(16)
const v2HostPanelY = ref(126)

/**
 * **战役内的「物品 / 装备」管理入口**（批次 99 第二部分 / D122 / 契约 §91.9）。
 *
 * 战役桌面原来只读展示背包 / 装备；玩家卡在战役中时，战役外的管理界面被禁用，
 * 所以管理必须在这里做：弹窗里挂与「我的角色卡」同一个 {@link CharacterItemsPanel}，
 * 只是每次写都带 `campaignId` 上下文（服务端据此放行）。
 */
const manageItemsVisible = ref(false)

// ---------- （D164，契约 §134）：放置固定物建筑 ----------
/**
 * 放置模式：店家点「放置固定物建筑」进入，选一张**已引入本战役**的固定物建筑，再点地图格落位。
 *
 * 为什么不复用「移动」模式：固定物建筑不是行动者（没有自己的回合），
 * 它的落位是店家对一个**场景物件**的摆位，与「行动者消耗回合移动」是两件事。
 */
const fixedPlaceMode = ref(false)
/** 本战役里「在用」的固定物建筑行（选中项 → campaignCharacterId）。 */
const fixedPlaceTargets = computed(() =>
  characters.value.filter((c) => c.characterKind === 'FIXED_BUILDING' && c.status === 'ACTIVE')
)
const fixedPlaceId = ref('')
const fixedPlaceBusy = ref(false)
const fixedPlaceHint = ref('')

function toggleFixedPlaceMode(): void {
  fixedPlaceMode.value = !fixedPlaceMode.value
  fixedPlaceHint.value = ''
  if (fixedPlaceMode.value) {
    fixedPlaceId.value = fixedPlaceTargets.value[0]?.campaignCharacterId ?? ''
  }
}

/** 把选中的固定物建筑放到 (rowNo, colNo)：走战役级放置端点（地图必须属于本战役剧本）。 */
async function placeFixedBuildingAt(rowNo: number, colNo: number): Promise<void> {
  const campaignCharacterId = fixedPlaceId.value
  if (!campaignCharacterId) {
    ElMessage.warning('先在「放置固定物建筑」下拉里选一张已引入本战役的固定物建筑卡')
    return
  }
  if (!board.value?.mapId) {
    ElMessage.warning('当前没有地图，没法放置固定物建筑')
    return
  }
  fixedPlaceBusy.value = true
  fixedPlaceHint.value = ''
  try {
    const placed = await campaignCharacterApi.placeFixedBuildingOnMap(
      campaignId.value,
      campaignCharacterId,
      { mapId: board.value.mapId, rowNo, colNo }
    )
    const name =
      fixedPlaceTargets.value.find((c) => c.campaignCharacterId === campaignCharacterId)?.characterName ??
      campaignCharacterId
    fixedPlaceHint.value = `「${name}」已放在 (${placed.rowNo}, ${placed.colNo})。`
    ElMessage.success(fixedPlaceHint.value)
    await loadBoard()
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    fixedPlaceBusy.value = false
  }
}

/**
 * 背包 / 装备两块只读面板的**重挂载键**：管理弹窗里改完物品（装备 / 卸下 / 移除 / 从仓库取出）后
 * `+1`，让两块面板重新挂载并重读——它们没有暴露 reload，这是最小改动（§91.9）。
 */
const panelReloadKey = ref(0)

/** 管理弹窗里改了物品：重读两块只读面板 + 重拉 `/board`（有效属性 / 状态可能跟着变）。 */
function onManagedItemsChanged(): void {
  panelReloadKey.value += 1
  void loadBoard()
}

/**
 * 3D 组件报告 WebGL 不可用 → 自动切回 2D（不打断用户操作，只降级；§56.2）。
 *
 * 组件用 `defineExpose` 把 `webglFailed` 暴露出来；它是 `ref`，模板里读它不会自动追踪，
 * 所以这里用一个浅层的 watch 兜底（组件每次渲染都会重新赋值）。
 */
watch(
  () => (board3dRef.value as { webglFailed?: boolean } | null)?.webglFailed,
  (failed) => {
    if (failed) {
      use3d.value = false
      panelHint.value = '3D 不可用（本机没有 WebGL2），已回退到 2D 平面图。'
    }
  }
)
/** 代打开关（§55.5）：点「代打」后本回合请求带 `hosting: true`，成功后复位。 */
const hostingOnce = ref(false)

/** 物品 / 技能候选（打开对应模式时才读）。 */
const actorItems = ref<CharacterItemView[]>([])
const actorSkills = ref<CharacterSkillView[]>([])
const itemsLoading = ref(false)
const skillsLoading = ref(false)
/** 持有物品读不到时的说明（权限边界，不是错误条）。 */
const itemsNote = ref('')
const selectedItemId = ref('')
/** 攻击选择的武器（`characterItemId`；**留空 = 空手**，§44.1 决策 3）。 */
const selectedWeaponItemId = ref('')
/**
 * 用户是否**亲手选过**武器。
 *
 * 为什么需要这个标记：`selectedWeaponItemId = ''` 同时是「空手」与「还没选」两种语义——
 * 加载后需要「补默认第一件已装备武器」，但不能把用户显式选的「空手」覆盖掉。
 * 所以只有「没亲手选过 + 当前为空」时才补默认；换行动者 / 换战役 / 武器被卸下时一起复位。
 */
const weaponSelectionTouched = ref(false)
/** 选中武器变化：记下「用户亲手选过」（含显式选「空手」）。 */
function onWeaponSelectionChange(): void {
  weaponSelectionTouched.value = true
}
/**
 * 当前 `actorItems` 是按哪张**战役角色卡**加载的。
 *
 * 用途：换人 / 换卡后必须丢掉上一张卡的武器选择——否则会把 A 的武器攻击距离用到 B 身上。
 */
const itemsOwnerCampaignCharacterId = ref('')
/** 持有物品读数的序号：后发起的请求胜出（与 `loadBoard` 的 `boardSeq` 同一套写法，防换人时旧回包覆盖）。 */
let itemsSeq = 0
const selectedSkillId = ref('')
/**
 * 行动者**当前仍在冷却中**的技能（`GET .../characters/{id}/skill-cooldowns`，只含 `remainingRounds >= 1`）。
 *
 * 只用查询结果禁选技能 / 禁确认按钮，**不做本地推算**：真被冷却拦住时后端回 409 / 40965
 * （`SKILL_ON_COOLDOWN`），前端提前拦只是不让用户点出必然失败的按钮。
 */
const skillCooldowns = ref<CampaignSkillCooldownView[]>([])
const skillCooldownsLoading = ref(false)
/** 冷却查询失败时的说明（读不到不挡施放：后端仍会判）。 */
const skillCooldownsNote = ref('')
/** 冷却查询序号：后发起的请求胜出（防换行动者时旧回包覆盖，与 `itemsSeq` 同一套写法）。 */
let skillCooldownsSeq = 0
const selectedTargetId = ref('')
/**
 * 物品 / 技能模式的**释放点**（契约 **§76.5** / 业务规则 **§33 R2**）：
 * - `null` = **跟随目标角色**（不传 `releaseRowNo` / `releaseColNo`，完全兼容旧行为）；
 * - 点画布任意格 → 设为该格（一次性选择：不落库、不写回定义，契约 §76.7）。
 */
const releasePoint = ref<{ rowNo: number; colNo: number } | null>(null)
const sayText = ref('')

/**
 * D183 —— 行动页【赠予物品 / 探索地图】与主持人【发放物品】的本地状态。
 *
 * 三条纪律（与既有 `transfer*` / `place*` 弹窗同构）：
 * 1. 前端只做**防呆和交互**，真正的校验（邻格 / 建筑内外 / 视野 / 一回合一次 / 容量）全在后端；
 * 2. 写操作成功后一律 `loadBoard()` 重拉真值，并在需要时 `panelReloadKey + loadActorItems()` 刷新背包；
 * 3. 错误展示后端 message（含 40013 / 40014 / 40969），前端不自己翻译业务码。
 */
/** 赠予：目标角色（战役角色行 ID）、物品持有行 ID、数量。 */
const giveTargetId = ref('')
const giveItemId = ref('')
const giveQuantity = ref(1)
/** 主持人【发放物品】弹窗状态。 */
const grantItemVisible = ref(false)
const grantItemTarget = ref('')
const grantItemId = ref('')
const grantItemQuantity = ref(1)
const grantItemActing = ref(false)
const grantItemError = ref('')
/**
 * 主持人弹窗里可选的**物品定义**（只列启用项）。
 * 后端 `requireEnabled` 会再校验一次；这里只是给用户一个能选的下拉。
 */
const grantItemDefinitions = ref<ItemView[]>([])

/**
 * **增减益弹窗**（契约 §70.7 / §70.10）。
 *
 * 数据全部由 `CampaignBuffPanel` 自己读 `GET /api/campaigns/{id}/buffs`——`/board` 聚合里
 * **没有**增减益（§70.7 是独立端点），所以这里不抄进桌面聚合，避免同一份数据两个真源。
 * 施加 / 移除只对店家模式开放（面板按 `can-apply` 自己收窄 UI）。
 */
const buffPanelVisible = ref(false)

/**
 * **换章落位**弹窗（契约 §64.4，主持人专用）。
 *
 * 用户原话：「当角色需要从第 N 章地图切换到第 M 章地图站位时……可由主持人手动指定角色在
 * 第 M 章地图的位置，指定完成后该角色回合结束」。所以这个入口是**主持人的搬运**，不是移动：
 * 不扣体力、写一条 `TRANSFER_CHAPTER` + 一条 `END_TURN`，前置也由后端判
 * （`40948` 没轮到 / `40950` 本回合已行动 / `40952` 该章没推进到 / `40000` 目标格不可用 / `40913` 该格有人）。
 */
const transferVisible = ref(false)
/**
 * 在「战役桌面式选择器」里点中的位置（批次 153 / 用户 2026-12-07 第 6 条）。
 *
 * 旧实现是「第几行 / 第几列」两个数字输入框；用户要求改成**战役桌面的立体形式、鼠标点选**。
 * 坐标口径不变：0 起的 `rowNo` / `colNo`（与位置接口、`40003` 文案同一套）。
 */
const transferPick = ref<{ chapterNo: number; rowNo: number; colNo: number } | null>(null)
const transferActing = ref(false)
const transferError = ref('')

/**
 * **新角色落位**弹窗（批次 153 / 契约 §144.2，用户第 7 条）。
 *
 * 只服务「刚加入战役、还没有确切地图位置」的角色（玩家 / NPC / 固定物建筑）；
 * 与换章落位的差别：不结束任何人的回合、不扣体力、参与排序从**下一个回合**开始。
 */
const placeVisible = ref(false)
/** 要落位的战役角色卡（只能从「还没落位」的候选里选）。 */
const placeTargetId = ref('')
const placePick = ref<{ chapterNo: number; rowNo: number; colNo: number } | null>(null)
const placeActing = ref(false)
const placeError = ref('')

/**
 * 还没确定地图位置的在用角色（`mapId === null` = 库里没有任何 `ON_MAP` 行；批次 132 起由 `/board` 带出）。
 *
 * 为什么按 `=== null` 而不是 `!char.mapId`：老后端没有这个字段时是 `undefined`——那不该被误判成「没落位」，
 * 「开始战役」会因此被一个不存在的原因禁用（真拦在服务端，40970）。
 */
const positionlessCharacters = computed(() =>
  characters.value.filter((char) => char.status === 'ACTIVE' && char.mapId === null)
)

/** 「新角色落位」按钮能不能点；`''` = 能点，否则是不能点的原因（显示在按钮旁边）。 */
const placeBlockedReason = computed(() => {
  if (!shopMode.value) {
    return '只有店家 / 管理员能用「新角色落位」'
  }
  if (!board.value) {
    return '桌面还没加载出来'
  }
  if (positionlessCharacters.value.length === 0) {
    return '本战役没有还没确定位置的在场角色'
  }
  return ''
})

/** 点选器回报的格（`rowNo < 0` = 用户点了「清除选择」）。 */
function onTransferPick(payload: { chapterNo: number; rowNo: number; colNo: number }): void {
  transferPick.value = payload.rowNo < 0 ? null : payload
}

function onPlacePick(payload: { chapterNo: number; rowNo: number; colNo: number }): void {
  placePick.value = payload.rowNo < 0 ? null : payload
}

/**
 * 「新角色落位」里**要落位的那张卡**（批次 164 / 用户 2026-12-11 第 1 条）。
 *
 * 用途只有一个：把它交给点位选择器，在**点中的格上画出立绘**，让店家落位前先看一眼。
 * 取的是 `/board.characters[]` 里的一行——它带 `portraitUrl`（契约 §5 的生效立绘，
 * 永不为 null），所以预览画的就是这个角色在桌面上的真实样子。
 *
 * 找不到（下拉被清空 / 该卡刚被别人放上地图）→ `null`，选择器就不画预览。
 */
const placePreviewCharacter = computed<CampaignBoardCharacterView | null>(() => {
  const id = placeTargetId.value
  if (!id) {
    return null
  }
  return characters.value.find((char) => char.campaignCharacterId === id) ?? null
})

/**
 * 换要落位的角色 → **清掉上一个所选位置**（批次 164 / 用户 2026-12-11 第 2 条）。
 *
 * 用户原话：「切换要落位的角色时，应清除之前的所选。」
 *
 * 为什么父层也要清：`placePick` 是**页面状态**（「确认落位」按钮的可用条件就是它），
 * 而选择器的 `picked` 是**组件内部状态**。只清一边会出现两种假象：
 * 只清组件 → 按钮仍可点、提交时用的是上一张卡选的那一格；只清页面 → 图上还亮着绿格。
 * 两边各清自己那份，才是同一条口径的完整实现。
 */
function onPlaceTargetChange(): void {
  placePick.value = null
  placeError.value = ''
}

/** 要换章的角色 = **当前行动者**（批次 113 起不再回落：没有当前行动者就不能换章）。 */
const transferActor = computed<CampaignBoardCharacterView | null>(() => panelActor.value)

/** 「换章落位」按钮能不能点；`''` = 能点，否则是**不能点的原因**（显示在按钮旁边，不做无声禁用）。 */
const transferBlockedReason = computed(() => {
  if (!shopMode.value) {
    return '只有店家 / 管理员能换章落位'
  }
  if (!board.value) {
    return '桌面还没加载出来'
  }
  // 批次 113（契约 §105）：换章作用于**当前行动者**；行动顺序未排时没有当前行动者 → 不能换章。
  if (!panelActor.value) {
    const anyTurnOrder = characters.value.some((c) => c.turnOrder !== null && c.turnOrder !== undefined)
    return anyTurnOrder ? '当前没有可换章的行动者' : '行动顺序未排：先点「开始战役」（换章作用于当前行动者）'
  }
  return ''
})

/** 目标章节下限兜底：一个可选章节都没有时（老后端）也不崩。 */
const transferChapterOptions = computed<BoardChapterView[]>(() => boardChapters.value)

/**
 * **开始战役**（原「结算行动顺序」；契约 §2.2 修订 / §117，主持人专用）。
 *
 * 为什么有这个入口：现行唯一写 `turn_order` 的路径是「建战斗 → 结算先手」，所以没打过仗的战役
 * （验收战役就是）会停在「行动顺序未排」；批次 113 起该状态下**谁都不能行动**（玩家与 NPC 同规则），
 * 所以主持人必须先点这里把顺序排出来（契约 §105）。
 * 这里让主持人**不建战斗**也能排全场顺序。
 *
 * **批次 124（契约 §117）**：按钮改名为「开始战役」，并且**只允许在还没有行动顺序时点**
 * （`turn_order` 全空）。顺序一旦排出，按钮就禁用并说明原因——之后再想调整回合，走「结束回合」，
 * 不再靠反复重算顺序（旧的「可重复点、每次重算覆盖」口径废止）。
 */
const startCampaignActing = ref(false)

/** 全场是否已经有行动顺序（`turn_order` 有任一非空 = 已排）。 */
const anyTurnOrderSettled = computed(() =>
  characters.value.some((c) => c.turnOrder !== null && c.turnOrder !== undefined),
)

/**
 * 「开始战役」按钮能不能点；`''` = 能点，否则是**不能点的原因**
 * （显示在按钮旁边，不做无声禁用；契约 §2.2 的五个原因：非店家 / 桌面未加载 / 战役非 ONGOING /
 * 没有在用角色卡 / **行动顺序已排**）。
 */
const startCampaignBlockedReason = computed(() => {
  if (!shopMode.value) {
    return '只有店家 / 管理员能开始战役'
  }
  const b = board.value
  if (!b) {
    return '桌面还没加载出来，无法开始战役'
  }
  // 用户 2026-12-12：原文案只说「不是进行中」，没告诉你怎么办。现在补成**可操作的下一步**。
  // 战役进入「进行中」的唯一入口 = 管理页排一场并点「开始」（CampaignService#startSession）。
  //
  // ⚠️ 文案要短：面板只有 208px 宽，长句会被挤成六七行、把下面的条目压出可视区（实测过）。
  // 所以这句只说到「为什么」，具体怎么走交给同一行下面的快捷入口（hintLink）。
  if (b.status !== 'ONGOING') {
    return `战役还在「${campaignStatusLabel.value || b.status}」：转「进行中」后才能开始战役`
  }
  // `/board` 的 `characters[]` 只含**在用（ACTIVE）**的卡；空 = 后端会回 `40902`（契约 §1.1 第 5 条）
  if (characters.value.length === 0) {
    return '本战役没有在用的角色卡，无法开始战役'
  }
  // 批次 153 / 契约 §144.3（用户第 3 条）：有没落位的角色时不许开始战役（后端 40970 的同一判据）。
  if (positionlessCharacters.value.length > 0) {
    const names = positionlessCharacters.value
      .slice(0, 5)
      .map((char) => char.characterName ?? char.campaignCharacterId)
      .join('、')
    return `还有 ${positionlessCharacters.value.length} 个角色没有确定地图位置（${names}）：先用「新角色落位」把他们放上地图`
  }
  // 批次 124（契约 §117）：只在**还不存在行动顺序**时可点；已排过就不能再重算。
  if (anyTurnOrderSettled.value) {
    return '行动顺序已排（开始战役只能点一次）：之后的行动轮换请用「结束回合」'
  }
  return ''
})

/** 玩家侧「我的卡」列表（店家模式下不用）。 */
const myCards = ref<CampaignCharacterView[] | null>(null)

/**
 * **背包 / 状态 / 装备三块面板绑哪张卡**（修）。
 *
 * 修前一律绑「当前行动者」：玩家打开桌面时当前行动者常常是别人的 NPC，
 * 于是三块面板拿那张卡去读 → `40406` / `40302`（用户实测截图）。
 *
 * 口径：
 * - **店家 / 管理员**：默认当前行动者（那是他这一回合要主持的对象，读权限由战役店家身份放行）；
 *   2026-11-24 用户反馈起可在面板标题栏「查看角色」亲手切换，**背包 / 状态 / 装备一起切**；
 * - **玩家**：优先绑「当前行动者，且它确实是我的卡」，否则绑我在本战役的第一张在用卡。
 *   玩家永远看不到别人的背包，这既符合权限，也符合「面板是给我用的」这一直觉。
 */
const myActiveOwnCard = computed<CampaignCharacterView | null>(
  () => (myCards.value ?? []).find((card) => card.status === 'ACTIVE') ?? null
)

const panelCharacter = computed<{ id: string | null; name: string | null }>(() => {
  // 契约 §1.2：店家 / 管理员绑**面板行动者**（无战斗、先手未结算时它也非空，
  // 否则背包 / 状态 / 装备三块会在「无战斗」时永远空着）。
  if (!isPlayerMode.value) {
    // 批次 113：行动面板严格按 panelActor 判；但「状态 / 背包 / 装备」是只读绑定，
    // 未结算 / 非本回合时给一个默认卡（inspectCharacter），否则三块整片空白。
    // 2026-11-24 用户反馈：店家在面板标题栏亲手选过「查看角色」后，三块一起跟着切。
    const actor = viewedBoardCharacter.value
    return {
      id: actor?.characterId ?? null,
      name: actor?.characterName ?? null
    }
  }
  // 玩家：优先绑自己的面板行动者，否则绑我在本战役的第一张在用卡（既有玩家口径，修）。
  const actor = panelActor.value
  if (actor && actor.ownerUserId && actor.ownerUserId === myUserId.value) {
    return { id: actor.characterId, name: actor.characterName }
  }
  const own = myActiveOwnCard.value
  return { id: own?.characterId ?? null, name: own?.characterName ?? null }
})

/** 面板标题：玩家模式改成「我的角色卡面板」，避免把别人的当前行动者误认成自己的。 */
const panelTitleText = computed(() => (isPlayerMode.value ? '我的角色卡面板' : '当前行动者面板'))

/**
 * **「升级 / 加点」在本次查看下能不能做**（契约 §119 / 批次 126，用户 2026-11-26 口径）：
 * 成长归卡主——店家在「查看角色」里切到**玩家卡**时只能看，不能替玩家升级 / 加点。
 * NPC 卡与玩家自己看自己的卡都不受影响（保持既有行为）。
 *
 * 返回空串 = 可操作；非空 = **禁用原因**（原样显示在成长区块里，与后端 40964 文案同义）。
 */
const growthLockedReason = computed<string>(() => {
  if (!shopMode.value) {
    return ''
  }
  const card = viewedBoardCharacter.value
  if (!card || card.characterKind !== 'PLAYER') {
    return ''
  }
  return '这是玩家的角色卡：升级与加点只能由卡主本人操作，店家只能查看（40964）'
})

/**
 * **面板绑定那张卡的 `/board` 角色聚合**（契约 §60.1 第 3 条）。
 *
 * 状态页的角色详情（等级 / 职业 / 生命 / 精神 / 点数）全部取这里——**不新增接口**，
 * 也不去 join 角色卡详情接口。对不上时（`panelCharacter.id` 不在 board 里）给 `null`，
 * 状态页各字段显示「—」。
 */
const panelBoardCharacter = computed<CampaignBoardCharacterView | null>(() => {
  // 2026-11-24 用户反馈：店家模式选中的就是 `/board` 的 `characters[]` 行本身
  // （按战役角色行 ID 精确匹配——同名角色卡 / 镜像副本不会串行）；玩家模式仍按 `characterId` 找自己的卡。
  if (!isPlayerMode.value) {
    return viewedBoardCharacter.value
  }
  const id = panelCharacter.value.id
  if (!id) {
    return null
  }
  return characters.value.find((char) => char.characterId === id) ?? null
})

/**
 * 战役内 **NPC 卡**的战役角色行 ID（批次 138 / D161 续，契约 §130.5 展示口径）。
 *
 * 用途：把「当前查看角色」的 `campaignCharacterId` 传给下面的**物品 / 天赋技能 / 状态**三块，
 * 让它们在**战役内 NPC 卡**上读该战役的**镜像副本**（NPC 卡在战役内会变的那份：物品被用掉 /
 * 技能消耗扣数量、角色状态随回合递减），而不是实际卡。
 *
 * 取值来源 = {@link panelBoardCharacter}（店家模式 = 标题栏「查看角色」选中的 `/board` 行；
 * 玩家模式 = 自己那张卡按 `characterId` 匹配到的 `/board` 行），判据是 `characterKind === 'NPC'`。
 * **玩家卡（玩家看自己的卡、店家查看玩家卡）与战役外 → `null`**：面板据此读实际卡（旧行为）。
 */
const viewedNpcCampaignCharacterId = computed<string | null>(() => {
  const card = panelBoardCharacter.value
  if (!card?.campaignCharacterId || card.characterKind !== 'NPC') {
    return null
  }
  return card.campaignCharacterId
})

// ---------- 派生 ----------

/** **战役层回合号**（§57.6）：无论有没有进行中战斗都有值。 */
const boardRoundNo = computed(() => board.value?.roundNo ?? null)
const mapId = computed(() => board.value?.mapId ?? '')
const rowCount = computed(() => board.value?.rowCount ?? 0)
const colCount = computed(() => board.value?.colCount ?? 0)
const hasMap = computed(() => !!mapId.value && rowCount.value > 0 && colCount.value > 0)
const characters = computed(() => board.value?.characters ?? [])

/**
 * **当前这张图上有位置的**角色。
 *
 * `/board` 的 `characters[]` 返回的是「本战役全部在用的卡」，每张卡各自带 `rowNo / colNo`
 * （不在当前图上是 `null`）。用户口径是「角色在 N 章图上就不在 M 章图上」，
 * 所以「图上几个角色」必须按 `rowNo !== null` 数，不能拿 `characters.length` 当图上人数。
 */
const charactersOnMap = computed(() =>
  characters.value.filter((c) => c.rowNo !== null && c.colNo !== null)
)

function mine(char: { ownerUserId: string | null }): boolean {
  return !!char.ownerUserId && char.ownerUserId === myUserId.value
}

/**
 * **战役层当前行动者**（契约 **§57.3 / §57.6**）：`board.currentActorCampaignCharacterId`
 * 对应的角色卡。回合真源是战役层，**无论有没有进行中的战斗**都有当前行动者。
 */
const campaignActor = computed<CampaignBoardCharacterView | null>(() => {
  const id = board.value?.currentActorCampaignCharacterId ?? null
  if (!id) {
    return null
  }
  return characters.value.find((c) => c.campaignCharacterId === id) ?? null
})

/**
 * 回合条上要展示**立绘**的角色 = 参与本次行动排序的全部角色（批次 127 / 契约 §120）。
 *
 * 口径直接复用契约 §118 的读侧判据：`turn_order` 非空 = 参与本轮排序；
 * 站在未解锁章地图上的 NPC / 已停用的卡 `turnOrder` 为空，天然不在这条带子里。
 * 顺序按 `turnOrder` 升序（服务端排好的顺序，前端**不重排**）。
 */
const settledTurnActors = computed<CampaignBoardCharacterView[]>(() => {
  const list = characters.value
    .filter((c) => c.turnOrder !== null && c.turnOrder !== undefined)
    .slice()
    .sort((a, b) => (a.turnOrder as number) - (b.turnOrder as number))
  // 当前行动者**恒在带子里**：正常口径它本来就有顺序号；只有历史脏数据（战斗内行动者
  // 但战役层没排过顺序）才会缺，这时补在最前面，避免「看不见当前该谁动」。
  const actor = campaignActor.value
  if (actor && !list.some((c) => c.campaignCharacterId === actor.campaignCharacterId)) {
    list.unshift(actor)
  }
  return list
})

/** 立绘带为空时的说明（与旧的回合条文案同口径：未排顺序 / 本回合已全部行动 / 先手未结算）。 */
const turnStripHint = computed(() => {
  if (anyTurnOrderSettled.value) {
    return '本回合已全部行动'
  }
  return '行动顺序未排（点「开始战役」）'
})

/** 我能操作**某一战役角色卡**的判据（§55.4 与后端 `requireActionPermission` 逐字对齐）。 */
function canOperateChar(char: CampaignBoardCharacterView | null | undefined): boolean {
  if (!char) {
    return false
  }
  if (!!char.ownerUserId && char.ownerUserId === myUserId.value) {
    return true
  }
  return (
    shopMode.value && char.characterKind === 'NPC' && !!char.ownerUserId && char.ownerUserId === myUserId.value
  )
}

/** 战斗内的行动者：位置以参战者为准（board 的参战者块自带行列）。 */
/**
 * 「状态 / 背包 / 装备」三块**只读绑定**的兜底角色（批次 113）。
 *
 * 这三块不是「行动」：查状态、看背包不消耗回合，也不受「非角色回合不可行动」限制；
 * 只给它们一个默认卡，避免行动顺序未排时整块空白（店家还能在这里手动升级 / 加点，那不是回合动作）。
 * 行动面板本身仍严格按 {@link panelActor} 判（null = 全部禁用）。
 */
const inspectCharacter = computed<CampaignBoardCharacterView | null>(
  () => characters.value.find((char) => char.status === 'ACTIVE') ?? null
)

/**
 * **面板 / 动作的行动者**（契约 §1.1，批次 112 / 113 收严）：面板的所有读点统一看它。
 *
 * = 战役层当前行动者 {@link campaignActor}；**没有就是 null**（行动顺序未排 / 本回合已全部行动）。
 *
 * 用户口径「按行动规则，非角色回合时角色不可行动」——**玩家与 NPC 同一条**：
 * 先由主持人「开始战役」（排行动顺序），再按当前行动者放行。旧实现回落到「我能操作的第一张卡」（谁都能动），已删除。
 */
const panelActor = computed<CampaignBoardCharacterView | null>(() => campaignActor.value)

// ---------- （2026-11-24 用户反馈）：店家「查看角色」 ----------
//
// 用户口径：切换角色的入口放在「当前行动者面板」标题栏（如图），并且切换时
// **背包 / 状态 / 装备三个页签同步切换**。此前下拉只在状态页内部、只影响状态页。
// 这里只切「看哪张卡」，**不改行动者**：行动仍严格按 {@link panelActor} 判。

/** 下拉选中的**战役角色行** ID（空 = 跟随面板绑定卡）。 */
const viewRoleSelection = ref('')

/** 店家是否**亲手**选过角色：选过就保持，不随回合切换跳走（选中的卡失效则回落）。 */
const userPickedViewRole = ref(false)

/** 面板默认绑定的那张卡 = 当前行动者；未结算 / 非本回合时退回第一张在用卡。 */
const boundViewCharacter = computed<CampaignBoardCharacterView | null>(
  () => panelActor.value ?? inspectCharacter.value ?? null
)

/** 三个页签**正在查看**的角色：用户选中的卡优先（失效自动回落），否则绑定卡。 */
const viewedBoardCharacter = computed<CampaignBoardCharacterView | null>(() => {
  const id = viewRoleSelection.value
  if (id) {
    const picked = characters.value.find((c) => c.campaignCharacterId === id)
    if (picked) {
      return picked
    }
  }
  return boundViewCharacter.value
})

/** 店家亲手选角色（`el-select` 只在用户交互时抛 `change`，程序赋值不会触发本函数）。 */
function onViewRolePicked(): void {
  userPickedViewRole.value = true
}

// 默认选择：店家 = 绑定卡（亲手选过就保持；选中的卡被停用 / 移出后回落绑定卡）；玩家 = 自己的卡。
watch(
  () => [
    isPlayerMode.value,
    boundViewCharacter.value?.campaignCharacterId ?? '',
    characters.value.map((c) => c.campaignCharacterId).join(',')
  ] as const,
  () => {
    if (isPlayerMode.value) {
      userPickedViewRole.value = false
      viewRoleSelection.value = ''
      return
    }
    if (!userPickedViewRole.value) {
      viewRoleSelection.value = boundViewCharacter.value?.campaignCharacterId ?? ''
      return
    }
    const ids = characters.value.map((c) => c.campaignCharacterId)
    if (!viewRoleSelection.value || !ids.includes(viewRoleSelection.value)) {
      userPickedViewRole.value = false
      viewRoleSelection.value = boundViewCharacter.value?.campaignCharacterId ?? ''
    }
  },
  { immediate: true }
)

/** 鬼魂态的一句话提示（契约 §75.4 第 2 条）：行动区提示条与「按钮被禁用」的 toast 共用同一句。 */
const GHOST_ONLY_END_TURN_HINT = '生命值归零（鬼魂态）：本回合只能结束回合'

/**
 * **面板行动者是否处于鬼魂态**（契约 **§75.4 第 2 条**，业务规则 **§32 R3**）：生效生命值 ≤ 0。
 *
 * 两层判据：
 * 1. `/board.characters[].ghost`（契约 **§75.3** 的派生值，唯一读口，后端按生效卡面算）；
 * 2. `healthPoint <= 0` 兜底——后端字段落地前 / 旧响应缺字段时，桌面不能因此把「只可结束回合」整块失效。
 *
 * `healthPoint` 为 `null` **不算**鬼魂态（「未初始化」与「真的是 0」必须分得开，业务规则 §32 R1）。
 * 真正的防线在后端：非 `END_TURN` 动作一律 `409 / 40916`。
 */
const ghostActor = computed(() => {
  const actor = panelActor.value
  if (!actor) {
    return false
  }
  if (actor.ghost === true) {
    return true
  }
  return typeof actor.healthPoint === 'number' && actor.healthPoint <= 0
})

/**
 * 移动的**行动者**（契约 §1.3）：有战斗 = 严格回合的当前行动者；
 * 没有进行中的战斗 = **面板行动者** {@link panelActor}（且它得在图上，否则为 `null`）。
 *
 * ⚠️ 不回落：`panelActor` 是谁就只移动它；其它卡（哪怕也在图上）都不参与。
 * `setMode('move')` / `prepareMove` / `confirmPendingMove` / 移动动画都必须用**同一个** `moverCharacter`。
 *
 * 批次 77 起：移动写口**统一**是战役层 `POST /campaigns/{id}/actions`（MOVE），
 * 无战斗时也不再走 `PUT /characters/{id}/position`。
 */
const moverCharacter = computed<CampaignBoardCharacterView | null>(() => {
  // 2026-12-05 用户口径：回合与行动者判定**只看战役层**，不得再按「有无进行中的战斗」分支。
  const actor = panelActor.value
  return actor && actor.rowNo !== null && actor.colNo !== null ? actor : null
})

/** 移动的起点（战斗内以参战者块为准；没有进行中的战斗以**移动者**的角色块位置为准）。 */
const moverPosition = computed<{ rowNo: number | null; colNo: number | null }>(() => ({
  rowNo: moverCharacter.value?.rowNo ?? null,
  colNo: moverCharacter.value?.colNo ?? null
}))

/**
 * 行动面板的**行动者位置**（§57.7 第 3 点）：物品 / 技能 / 攻击 / 对话的距离都从这里算。
 *
 * 契约 §1.2：无战斗时按**面板行动者** {@link panelActor}（先手未结算时它有值）；
 * 有战斗时保持契约 §57.7 的战役层口径不动（战斗内距离判定不在本批范围）。
 */
const panelActorPosition = computed<{ rowNo: number | null; colNo: number | null }>(() => ({
  rowNo: panelActor.value?.rowNo ?? null,
  colNo: panelActor.value?.colNo ?? null
}))

/**
 * 「能不能由我来操作当前行动者」（**§55.4 收紧后的口径**）。
 *
 * 口径是「店家恒可」——于是店家能替玩家角色行动，与业务规则对不上（待办 D76 ②）。
 * 现在的口径与后端 `requireActionPermission` **逐字对齐**：
 *
 * 1. **卡主本人** → 放行（NPC 卡主是店家、玩家卡主是玩家，一条规则覆盖两边）；
 * 2. **店家 / 管理员** → 只在行动者的卡是 **NPC 且卡主就是自己**时放行；
 * 3. **代打**（`hosting: true`，§55.5）→ 店家 / 管理员可操作别人的卡，但必须显式声明并留审计；
 * 4. 其余 → `40302`（前端表现为「面板不可用 + 说明原因」）。
 *
 * ⚠️ 与差别会在**演示战役**上直接显形：当前行动者是玩家卡时，店家视角的面板
 * **不再可用**，只给「代打」入口（§55.5）。这正是本批要修的行为。
 */
/**
 * 面板**不可用**的原因（一句话，显示在面板顶部的 info 条里）。空串 = 可用。
 *
 * 注意这里只放"挡住操作的原因"：没有战斗时的说明走 {@link exploreHint}，
 * 否则「可用」与「被挡住」两种状态会在同一条 info 条里混着显示。
 */
/**
 * 面板不可用的原因（一句话）。**只按战役层当前行动者判**：
 * 2026-12-05 用户再次强调「战役回合不存在战斗与非战斗的差异」，因此这里不再读取
 * `board.battle` 的状态，也不再有「这场战斗已结束只能查看」这类按战斗分支的提示。
 */
const panelBlockedReason = computed(() => {
  // 用户 2026-12-13：暂停中优先说「为什么不能行动」——它盖过「轮到谁」这类解释，
  // 否则暂停时会看到「还没轮到你」，与实际原因（战役被暂停）不符。
  if (paused.value) {
    return '战役已暂停：所有角色都不能再行动。恢复后继续（店家在「暂停战役 / 恢复战役」里操作）。'
  }
  const actor = panelActor.value
  if (!actor) {
    const anyTurnOrder = characters.value.some((c) => c.turnOrder !== null && c.turnOrder !== undefined)
    if (!anyTurnOrder) {
      return '战役还没有开始：请主持人先点「开始战役」；开始后只有当前行动者能行动。'
    }
    return '本回合所有角色都已行动（下一回合自动开始）。'
  }
  if (!canOperatePanelActor.value) {
    const who = actor.characterName ?? actor.campaignCharacterId
    if (hostingOnce.value && canHostForCurrent.value) {
      return ''
    }
    if (shopMode.value && auth.isShop.value && !!actor.ownerUserId && actor.ownerUserId !== myUserId.value) {
      return `当前行动者是玩家的卡（${who}）：主持人不能直接替玩家操作——要代打请点「代打（会记日志）」。`
    }
    return `还没轮到你（当前行动者：${who}）。`
  }
  return ''
})

/**
 * 「没有进行中的战斗」时的一句话说明（契约 §1.5：陈述实际行为，不给状态起名字）。
 *
 * ⚠️ 2026-11-01 用户纠错：原来这里写过「**探索站位模式**：桌面只读展示…」——
 * 那个词和「只读」都是本组件自己造的，没有用户口径依据；而且「只读」是错的
 * （点格子真的会发出移动请求）。
 * 现在只说**会发生什么**：行动顺序未排（`turn_order` 全空）时六类动作都在面板里、但全部禁用
 * （批次 113 / 契约 §105：玩家与 NPC 同一条规则——先由主持人「开始战役」，开始后只认当前行动者）。
 * 批次 124（契约 §117）：按钮已改名为「开始战役」，且只在还没有行动顺序时可点。
 * 批次 77 起移动写口**统一**是战役层 `POST /campaigns/{id}/actions`（MOVE），
 * 不再是「站位」的位置接口（`PUT /characters/{id}/position` 只服务站位 / 放位 / 离场 / 地图编辑）。
 *
 * （契约 §2.3）：无战斗分支把「先手未结算」改成「行动顺序未排」——「先手」是战斗词，
 * 战役层没有战斗可结算时该说「行动顺序」；其余行为不变。
 */
const exploreHint = computed(() => {
  const round = boardRoundNo.value === null ? '—' : String(boardRoundNo.value)
  const anyTurnOrder = characters.value.some((c) => c.turnOrder !== null && c.turnOrder !== undefined)
  const canMove = '点地面格子可移动当前行动者（走战役层「移动」，途经格的增减益会触发），绿色是可达格。'
  if (!campaignActor.value && !anyTurnOrder) {
    return `第 ${round} 回合 · 行动顺序未排：请先点「开始战役」，开始后只有当前行动者能行动（非角色回合时角色不可行动）。${canMove}`
  }
  if (!campaignActor.value) {
    return `第 ${round} 回合 · 本回合已全部行动：等下一回合开始后再行动。${canMove}`
  }
  const who = campaignActor.value.characterName ?? campaignActor.value.campaignCharacterId
  return `第 ${round} 回合 · 轮到：${who}（只有当前行动者能行动）。${canMove}`
})

/**
 * 能否替**当前行动者**代打（§55.5）：只有店家 / 管理员、且这张卡不是自己的。
 *
 * 判据在前端只是为了「不把注定失败的按钮摆出来」——真正的闸门在后端。
 */
const canHostForCurrent = computed(() => {
  // 判据看**战役层当前行动者**（`panelActor`）：有战斗时它就是参战者，无战斗时是战役当前行动者——
  // 用户 2026-11-27 再次强调「不存在战斗、非战斗的区别」。
  const p = panelActor.value
  if (!p || !auth.isShop.value) {
    return false
  }
  return !!p.ownerUserId && p.ownerUserId !== myUserId.value
})

/**
 * 面板行动者是否可操作（**含代打例外**）：有无战斗同一条判据。
 *
 * 真正的闸门在后端（`hosting: true` → 放行 + 写审计）；前端只负责不把注定失败的按钮摆出来。
 */
const canOperatePanelActor = computed(
  () => canOperateChar(panelActor.value) || (hostingOnce.value && canHostForCurrent.value)
)

/**
 * 面板整体是否可用。
 *
 * - **有战斗**：进行中 + 有当前行动者 + 我能操作它（严格回合，§54.3 / §55.4）；
 * - **没有进行中的战斗时**：只要面板有行动者（{@link panelActor}）就可用——不再要求
 *   「我的卡已经放位在这张图上」。回合是战役层的统一概念，**不区分战斗回合与非战斗回合**：
 *   物品 / 技能 / 攻击 / 对话 / 结束回合与移动一样都能用（/ 业务规则契约 §18.1、
 *   接口契约 §57.7 第 3 条）。移动自己的前置（行动者得在图上）由 `setMode('move')` 单独说明。
 *
 * ⚠️ **代打例外**（§55.5）：店家对**玩家的卡**没有直接操作权（§55.4），但**显式声明代打后**
 * 就是合法的。所以「代打已开启」时面板同样可用——否则「代打」入口会变成一个按下去什么也做不了的
 * 死按钮。真正的闸门仍在后端（`hosting: true` → 放行 + 写审计）。
 */
/**
 * **统一「面板行动者可操作」**（§57.7 第 3 点）：一律按**面板行动者** {@link panelActor} 是否可由我操作判
 * （`canOperateChar` 与后端 `requireActionPermission` 逐字对齐；先手未结算时它回落到我的卡，
 * 契约 §1.2）。
 */
const actorOperable = computed(() => {
  // 用户 2026-12-13：暂停中优先——所有角色都不能行动（后端动作链路回 40902）。
  // 放在鬼魂判定之前：暂停是全局的，比「这个角色是不是鬼魂」更外层。
  if (paused.value) {
    return false
  }
  // 契约 §75.4 第 2 条：鬼魂态优先——面板行动者生命值 ≤ 0 时**只可结束回合**，
  // 移动 / 使用物品 / 使用技能 / 攻击 / 对话五个入口一律不可用（后端同样回 409 / 40916）。
  // 2026-12-05：不再按有无战斗分支，统一按战役层行动者判。
  if (ghostActor.value) {
    return false
  }
  return canOperatePanelActor.value
})

/**
 * 武器攻击「每回合最多一次」的提示文案（批次 121 / 用户反馈第 4 条）。
 *
 * 与后端拒绝时的 message 同一口径（后端第二次直接 `400 / 40000`），前端只是**防呆**。
 */
const ATTACK_ONCE_HINT = '本回合已经进行过武器攻击（每回合最多一次）'

/**
 * 对话「每回合最多一次」的提示文案（批次 147 / 契约 §139）。
 *
 * 与后端 40969 / SAY_ONCE_PER_ROUND 的 message 同一口径；前端只是**防呆**，
 * 真正的判定方仍是后端（战斗内 say() 与战役层 campaignSay() 两处都校验）。
 */
const SAY_ONCE_HINT = '本回合已经说过话了（每个角色每回合只能说一次）'

/**
 * 攻击（武器伤害）：三个条件同时成立才可点——面板行动者可操作、攻击距离内有目标
 * （契约 §60.1 第 4 条；空手 = 1 格）、**本回合还没进行过武器攻击**（批次 121）。
 */
const canAttack = computed(
  () => actorOperable.value && attackTargetCandidates.value.length > 0 && !weaponUsedThisRound.value
)

/** 攻击按钮不可用的原因（批次 122 / 用户反馈第 3 条）：作为悬浮提示。 */
const attackDisabledReason = computed(() => {
  if (canAttack.value) {
    return ''
  }
  if (ghostActor.value) {
    return GHOST_ONLY_END_TURN_HINT
  }
  if (!actorOperable.value) {
    return panelBlockedReason.value || '当前不能行动'
  }
  if (weaponUsedThisRound.value) {
    return ATTACK_ONCE_HINT
  }
  if (attackTargetCandidates.value.length === 0) {
    return `攻击距离内没有可选目标（当前攻击距离 ${attackRange.value} 格；空手 1 格）`
  }
  return '当前不能攻击'
})

/**
 * 本回合这个行动者**是否已经说过话**（批次 147 / 契约 §139）。
 *
 * 判据与后端同构（后端 requireSayOncePerRound 与 requireWeaponAttackAvailable 同一写法）：
 * 行动流水里存在「回合号 = 当前战役回合 + 行动者 = 当前行动者 + actionType = SAY」的行。
 *
 * 为什么读 actionsAll 而不是筛选后的 actions：行动记录面板上的回合 / 角色筛选一旦生效，
 * actions 就只剩被筛出来的那几行——拿它判定等于「用户换个筛选就能再开口」。
 * 全量表由 loadActions 一并维护，所以换章 / 换人 / 推进回合后重拉即自动恢复，不需要额外状态。
 */
const saidThisRound = computed(() => {
  const roundNo = boardRoundNo.value
  const actorId = actorCampaignCharacterId.value
  if (roundNo === null || !actorId) {
    return false
  }
  return actionsAll.value.some(
    (row) =>
      row.roundNo === roundNo &&
      row.actorCampaignCharacterId === actorId &&
      row.actionType === 'SAY'
  )
})

/**
 * 对话（SAY）：**不再要求邻格**（修，冒烟第 85 条实测复现）。
 *
 * 后端契约 §54.6 里 `targetCampaignCharacterId` 对 `SAY` 是**可选**的——不给就只是一句独白
 * （战役层 say 分支写明「目标可选：给了才校验」）。旧实现按「邻格有没有人」决定
 * 按钮可用性，等于把一个合法的无目标对话锁掉：演示战役两张卡走开之后「对话」就永久禁用。
 * 现在口径：**能动就能说话**；想对某个人说就选目标（选了才校验邻格）。
 *
 * 批次 147 追加一条：**本回合还没说过话**（契约 §139「一回合只能说一次」，后端 40969）。
 */
const canSay = computed(() => actorOperable.value && !saidThisRound.value)

/**
 * D183 —— 赠予 / 探索「每回合各一次」的前端防呆（与 {@link saidThisRound} 同构）。
 * 读全量行动流水 {@link actionsAll}（筛选不该改变防呆判定）；真正的判定仍在后端（40969）。
 */
function didActionThisRound(actionType: 'GIVE_ITEM' | 'EXPLORE'): boolean {
  const roundNo = boardRoundNo.value
  const actorId = actorCampaignCharacterId.value
  if (roundNo === null || !actorId) {
    return false
  }
  return actionsAll.value.some(
    (row) =>
      row.roundNo === roundNo &&
      row.actorCampaignCharacterId === actorId &&
      row.actionType === actionType
  )
}
const gaveThisRound = computed(() => didActionThisRound('GIVE_ITEM'))
const exploredThisRound = computed(() => didActionThisRound('EXPLORE'))
const GIVE_ONCE_HINT = '本回合已经赠予过物品（每个角色每回合只能赠予一次）'
const EXPLORE_ONCE_HINT = '本回合已经探索过地图（每个角色每回合只能探索一次）'

/** 赠予 / 探索按钮可用性：能动 + 本回合没做过同类动作。 */
const canGive = computed(() => actorOperable.value && !gaveThisRound.value)
const canExplore = computed(() => actorOperable.value && !exploredThisRound.value)

/**
 * 赠予目标候选：本战役在用（ACTIVE）的角色，排除行动者自己与固定物建筑。
 * 前端按「8 邻 + 同建筑 / 都在室外」（与对话候选同一套 interactionAllowed / withinRange）过滤；
 * 真实判定仍在后端（视野 40972 / 邻格 40949 / 建筑内外 / 40967），过滤只是不把注定被拒的目标摆出来。
 */
const giveTargetCandidates = computed<TargetCandidate[]>(() => {
  const selfId = selfCampaignCharacterId.value
  return targetPool.value.filter(
    (char) =>
      char.campaignCharacterId !== selfId &&
      char.characterKind !== 'FIXED_BUILDING' &&
      // D183 补充（用户 2026-12-15）：死亡状态（`/board` 的 ghost，生效生命值 ≤ 0）的角色不可接收赠予
      !char.ghost &&
      withinRange(char, 1) &&
      interactionAllowed(char.rowNo, char.colNo, char.mapId, char.campaignCharacterId)
  )
})

/**
 * 主持人【发放物品】的目标候选：本战役在用角色里**排除死亡状态**（`ghost === true`）的角色。
 * 用户 2026-12-15 口径「不可向死亡状态的角色发放和赠予物品」；死亡与 `/board.characters[].ghost`
 * 同一读口（生效生命值 ≤ 0，空按 0）。后端同样以 `40916` 兜底。
 */
const grantItemTargetCandidates = computed(() => characters.value.filter((c) => c.ghost !== true))

/**
 * 赠予物品候选：行动者**背包里**（散放，`equipSlot` 为空）的「持有中」行。
 * 装备在槽位上的物品不在背包里（用户原话「物品来自背包」），不列出来；后端同样只认散放行。
 */
const giveItemCandidates = computed(() =>
  actorItems.value.filter((row) => row.status === 'HELD' && !row.equipSlot)
)

/**
 * 主持人【发放物品】禁用原因（仿 {@link transferBlockedReason} 写法）：
 * 没有在用角色 / 战役未开始 / 桌面未加载时不给点；物品定义列表为空也拦（后端会 40415）。
 */
const grantItemBlockedReason = computed(() => {
  if (!shopMode.value) {
    return '只有店家 / 管理员能发放物品'
  }
  if (!board.value) {
    return '桌面还没加载出来'
  }
  if (board.value.status !== 'ONGOING') {
    return '战役不在进行中：转「进行中」后才能发放物品'
  }
  if (characters.value.length === 0) {
    return '本战役没有在用的角色卡，无法发放'
  }
  if (grantItemTargetCandidates.value.length === 0) {
    return '本战役没有存活状态的角色，无法发放物品'
  }
  if (grantItemDefinitions.value.length === 0) {
    return '没有启用中的物品定义：先去物品维护页建一个并启用'
  }
  return ''
})

/**
 * 对话按钮不可用的原因（批次 147：悬浮提示，与攻击按钮 attackDisabledReason 同构）。
 *
 * 顺序有讲究：先说「根本不能动」，再说「说过了」——否则轮不到我行动时，
 * 用户看到「本回合已经说过话了」会以为是自己说多了。
 */
const sayDisabledReason = computed(() => {
  if (canSay.value) {
    return ''
  }
  if (ghostActor.value) {
    return GHOST_ONLY_END_TURN_HINT
  }
  if (!actorOperable.value) {
    return panelBlockedReason.value || '当前不能行动'
  }
  if (saidThisRound.value) {
    return SAY_ONCE_HINT
  }
  return '当前不能对话'
})

/** 结束回合（§57.7 第 3 点）：**恒可用**（当前行动者的操作者才可见）——看**面板行动者**能否由我操作。
 *  契约 §1.2：无战斗、先手未结算时面板行动者回落到我的卡，所以这里也不再恒灰。 */
const canEndTurn = computed(() => canOperatePanelActor.value)

/**
 * **「轮到我」**：当前行动者（战役层）是**我的卡**、且我能操作它。
 *
 * 为什么单独一个标记（交付期，Lead 要求）：玩家最容易漏看的是"该我动了"——
 * 顶部条要变绿、面板标题要写「轮到你了」、并给一条 success 提示。纯前端派生，不新增接口。
 *
 * 口径：**店家视角不算「轮到我」**（店家任何时候都能替 NPC 行动，恒亮就等于不亮）；
 * 只在**玩家模式**下、且当前行动者的 `ownerUserId` = 我 时为真。
 */
const isMyTurn = computed(() => {
  const actor = campaignActor.value
  if (!actor || shopMode.value) {
    return false
  }
  return !!actor.ownerUserId && actor.ownerUserId === myUserId.value
})

/*
 * 批次 127（契约 §120）起，回合条不再是一行文案：左边回合数、其后角色立绘带。
 * 旧的一行文案（第 N 回合 · 轮到 X / 未排 / 已全部行动）拆成两处：
 * - 回合数 → 组件里的 `board-round-text`（只读 `board.roundNo`）；
 * - 「轮到谁 / 未排 / 已全部行动 / 先手未结算」 → 立绘带（`board-current-actor` 角标 + `board-turn-hint` 文案）。
 */

/** 画布棋子：**全部角色都画**（用户原话「NPC 与玩家角色都应该在地图上」）。 */
const tokens = computed<BoardCanvasToken[]>(() => {
  const out: BoardCanvasToken[] = []
  for (const char of characters.value) {
    // 位置一律取 /board 的角色块（战役层没有「参战者块」这一层了）
    const rowNo = char.rowNo
    const colNo = char.colNo
    if (rowNo === null || colNo === null) {
      continue
    }
    out.push({
      campaignCharacterId: char.campaignCharacterId,
      characterId: char.characterId,
      characterName: char.characterName,
      characterKind: char.characterKind,
      ownerUserId: char.ownerUserId,
      combatStatus: char.combatStatus,
      // （契约 §5 / §6.3）：立绘地址由 `/board` 的 characters[] 带出来（参战者块也带一份，
      // 但角色块本来就是全量，所以只读它）。缺字段（老后端）时按 null 处理 → 3D 只画胶囊体。
      portraitUrl: char.portraitUrl ?? null,
      // 批次 147 / 契约 §139：头顶气泡文本由 /board 派生（本回合最后一条行动是 SAY 才有），
      // 这里只原样透传——前端不维护本地气泡状态，行动成功后 loadBoard() 一刷新自然就对了。
      speechBubbleText: char.speechBubbleText ?? null,
      rowNo,
      colNo,
      isCurrent: campaignActor.value?.campaignCharacterId === char.campaignCharacterId,
      isMine: mine(char)
    })
  }
  return out
})

/**
 * 画布格子 / 落位：`CampaignBoardView` 的这两块**在结构上就是**画布要的形状
 * （画布只少要几个字段，多带的字段它不看），所以直接透传、不再复制一遍。
 */
const canvasCells = computed<BoardCanvasCell[]>(() => board.value?.cells ?? [])
const canvasBuildings = computed<BoardCanvasBuilding[]>(() => board.value?.buildings ?? [])

/**
 * 画布迷雾块（批次 148 / 契约 §140.3）：原样透传 `/board` 的 `vision`。
 *
 * 字段缺失（老后端）时给 `null`，两个渲染器都按「没有迷雾」降级——**不猜**服务端来源。
 */
const canvasVision = computed<BoardCanvasVision | null>(() => board.value?.vision ?? null)

/**
 * **行动者阵营视野**（批次 163 / 契约 §153）：桌面预过滤的**唯一**读点。
 *
 * 为什么不复用 `canvasVision`：那个是「看的人能看见什么」——主持人视角根本没有掩码
 * （`enabled = false`，他不画迷雾），可他**代打 NPC** 时仍要过 §152 的闸门。
 * `enabled = false`（无行动者 / 老后端）时两个 `is*` 恒返回 `true`，等于不预过滤。
 */
const actorVisionGrid = computed(() =>
  decodeActorVision(
    (board.value?.actorVision as unknown as BoardCanvasActorVision | undefined) ?? null,
    rowCount.value,
    colCount.value
  )
)

/**
 * **逐目标可见性**（批次 163 / 契约 §153.1）：判「能不能交互」只看它。
 *
 * 为什么不用 `actorVisionGrid.isVisible(row, col)`：**目标自己也是观察者**，
 * 并集掩码里必然包含它的格——拿掩码判等于没判（批次 162 的后端闸门正是踩了这个坑）。
 * 所以后端逐目标算好（已排除自己），前端只查表。
 */
const targetVisibility = computed(() =>
  decodeTargetVisibility((board.value?.actorVision as unknown as BoardCanvasActorVision | undefined) ?? null)
)

/**
 * 主持区「视野共享」面板的行（批次 148 / 契约 §140.4；业务规则 §84 R2）：本战役的 NPC 与固定物建筑。
 * 玩家卡不出现在这里（服务端对玩家卡开共享回 `40000`）。
 */
const visionShareRows = computed(() =>
  (board.value?.characters ?? [])
    .filter((char) => char.characterKind === 'NPC' || char.characterKind === 'FIXED_BUILDING')
    .map((char) => ({
      campaignCharacterId: char.campaignCharacterId,
      characterName: char.characterName ?? char.characterId,
      characterKind: char.characterKind,
      shared: Number(char.visionSharedToPlayers ?? 0) === 1,
      visionRange: Number(char.visionRange ?? 5)
    }))
)

/**
 * 主持人面板「行动排序 NPC 指定」的行（用户 2026-12-19）：
 * 只列本战役在用的普通 NPC；与玩家角色同图的 NPC 自动参与，不同图时由主持人在这里指定参与。
 */
const turnDesignationRows = computed(() =>
  (board.value?.characters ?? [])
    .filter((char) => char.characterKind === 'NPC')
    .map((char) => ({
      campaignCharacterId: char.campaignCharacterId,
      characterName: char.characterName ?? char.characterId,
      mapId: char.mapId ?? null,
      designated: Number(char.turnDesignated ?? 0) === 1,
      participating: char.turnOrder !== null && char.turnOrder !== undefined
    }))
)

/** 展开 / 收起「行动排序 NPC 指定」区块（默认展开）。 */
const turnDesignationPanelOpen = ref(true)
const turnDesignationBusy = ref<string | null>(null)

// ---------- AI 托管（决策协议 v2.0）：角色级开关、不可指定原因、降级关闭提示与实时刷新 ----------
const aiHostingPanelOpen = ref(true)
const aiHostingBusy = ref<string | null>(null)
const aiHostingRows = computed(() =>
  (board.value?.characters ?? [])
    .filter((char) => char.status === 'ACTIVE'
      && (char.characterKind === 'NPC' || char.characterKind === 'FIXED_BUILDING'))
    .map((char) => {
      const fixed = char.characterKind === 'FIXED_BUILDING'
      return {
        campaignCharacterId: char.campaignCharacterId,
        characterName: char.characterName ?? char.characterId,
        fixed,
        hosted: Number(char.aiHosted ?? 0) === 1,
        failureReason: char.aiFailureReason ?? null,
        blockedReason: fixed ? '固定物建筑不能指定 AI 托管' : (char.aiHostingBlockedReason ?? null),
        current: board.value?.currentActorCampaignCharacterId === char.campaignCharacterId
      }
    })
)

let aiPollTimer: ReturnType<typeof setInterval> | null = null
let aiPollBusy = false

/** 有任一角色处于 AI 托管时，桌面每 2 秒重读真值，让 AI 动作 / 对话 / 气泡 / 降级关闭实时出现。 */
function syncAiPolling(): void {
  const should = shopMode.value && !!board.value && aiHostingRows.value.some((row) => row.hosted)
  if (should && !aiPollTimer) {
    aiPollTimer = setInterval(() => {
      if (aiPollBusy) return
      aiPollBusy = true
      void (async () => {
        try {
          await loadBoard()
        } finally {
          aiPollBusy = false
        }
      })()
    }, 2000)
  } else if (!should && aiPollTimer) {
    clearInterval(aiPollTimer)
    aiPollTimer = null
  }
}

async function toggleAiHosting(
  row: { campaignCharacterId: string; characterName: string; fixed: boolean },
  enabled: boolean
): Promise<void> {
  const id = campaignId.value
  if (!id || row.fixed) return
  aiHostingBusy.value = row.campaignCharacterId
  try {
    await aiApi.setHosting(id, row.campaignCharacterId, { enabled })
    ElMessage.success(enabled
      ? `已指定「${row.characterName}」由 AI 托管`
      : `已取消「${row.characterName}」的 AI 托管`)
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    aiHostingBusy.value = null
    await loadBoard()
  }
}

function onAiHostingChange(
  row: { campaignCharacterId: string; characterName: string; fixed: boolean },
  value: unknown
): void {
  void toggleAiHosting(row, value === true)
}

/** 指定 / 取消指定某个 NPC 参与行动排序；成功后重拉桌面，行动顺序条随之刷新。 */
async function toggleTurnDesignation(
  row: { campaignCharacterId: string; characterName: string },
  designated: boolean
): Promise<void> {
  const id = campaignId.value
  if (!id) {
    return
  }
  turnDesignationBusy.value = row.campaignCharacterId
  try {
    await campaignCharacterApi.setTurnDesignation(id, row.campaignCharacterId, designated)
    ElMessage.success(
      designated
        ? `已指定「${row.characterName}」参与行动排序`
        : `已取消指定「${row.characterName}」参与行动排序`
    )
    await loadBoard()
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    turnDesignationBusy.value = null
  }
}

function onTurnDesignationChange(
  row: { campaignCharacterId: string; characterName: string },
  value: unknown
): void {
  void toggleTurnDesignation(row, value === true)
}

/**
 * 视野共享面板是否展开（批次 153 / 契约 §144.7，用户第 5 条）。
 *
 * 默认展开：第一次打开桌面就要能看到这个面板的样子；收起只是**视图状态**，不落库、不影响共享开关。
 */
const visionPanelOpen = ref(true)

/**
 * 店家的「雾预览」开关（批次 161 / 契约 §151 R4）。
 *
 * 打开后，后端按**玩家口径**算一遍掩码给店家看——目的是让店家确认「玩家到底看到什么」。
 * 这只是**查看视角**：不落库、不改任何判定、也不影响玩家看到的画面。
 * 玩家侧没有这个开关（他本来就是玩家视角）。
 */
const fogPreviewOn = ref(false)

/** 切换雾预览：只重拉桌面（掩码由服务端算，前端不自己拼）。 */
function onFogPreviewChange(value: unknown): void {
  fogPreviewOn.value = value === true
  void loadBoard()
}

/** 正在切换共享开关的战役角色卡（防连点）。 */
const visionShareBusy = ref<string | null>(null)

/** 开 / 关某个 NPC 的视野共享；成功后重拉桌面（开关真源在服务端）。 */
async function toggleVisionShare(
  row: { campaignCharacterId: string },
  shared: boolean
): Promise<void> {
  const id = campaignId.value
  if (!id) {
    return
  }
  visionShareBusy.value = row.campaignCharacterId
  try {
    await campaignCharacterApi.shareVision(id, row.campaignCharacterId, shared)
    ElMessage.success(shared ? '已把该 NPC 的视野共享给玩家' : '已关闭该 NPC 的视野共享')
    await loadBoard()
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    visionShareBusy.value = null
  }
}

/** `el-switch` 的 `change` 事件值类型是 `string | number | boolean`，这里统一收成布尔。 */
function onVisionShareChange(row: { campaignCharacterId: string }, value: unknown): void {
  void toggleVisionShare(row, value === true)
}

/**
 * 已死亡的固定物建筑所占的格（D162 / 契约 §132）：
 * 这类格子对其它角色**可通行**，也不再算「被别的角色占着」。
 *
 * 判据与后端同一条：类别 FIXED_BUILDING 且 combatStatus = UNFIGHTABLE。
 */
const deadBuildingKeys = computed(() => {
  const set = new Set<string>()
  for (const token of tokens.value) {
    if (token.characterKind === 'FIXED_BUILDING' && token.combatStatus === 'UNFIGHTABLE') {
      set.add(cellKey(token.rowNo, token.colNo))
    }
  }
  return set
})

/** 其它角色占着哪些格子（移动同格互斥 40913，别高亮「点了必然被拒」的格子）。 */
const occupiedKeys = computed(() => {
  const set = new Set<string>()
  for (const token of tokens.value) {
    const key = cellKey(token.rowNo, token.colNo)
    // （D162，契约 §132）：死掉的固定物建筑不再挡路
    if (deadBuildingKeys.value.has(key)) {
      continue
    }
    set.add(key)
  }
  return set
})

/**
 * 生效落位（完好 / 已摧毁）的物化格 → 地形覆盖（批次 154 / 契约 §145.2）。
 *
 * `/board.cells[]` **原样给地图格**（契约 §54.5：物化格是落位那一刻的快照、不与地形合并），
 * 由前端按「生效落位覆盖地形」参与判定。这一层的口径必须与 `PositionService#cellTraitsAt` 一致
 * （物化格是这一格的物理地形，撤下才回落地图格）：否则「建筑盖在不可通行格上」时，
 * 前端 BFS 把入口格判成不可走 → 点上去报「没有可通行的路径」，而后端其实允许进入。
 */
const effectiveBuildingCells = computed(() => {
  const index = new Map<string, { passable: number; moveCost: number }>()
  for (const building of canvasBuildings.value) {
    for (const cell of building.cells ?? []) {
      index.set(cellKey(cell.rowNo, cell.colNo), {
        passable: cell.passable ?? 1,
        moveCost: cell.moveCost ?? 1
      })
    }
  }
  return index
})

/**
 * 传给寻路 / 可达格的格子：**物化格覆盖地形** + **已死亡的固定物建筑所在格按可通行处理**（D162 / 契约 §132）。
 *
 * 为什么在这一层改而不改 boardLogic：passable / moveCost 是「这一格能不能走 / 走一格多少」的战役语义，
 * 只能在桌面的派生层算一次，寻路内核保持纯函数。
 */
const travelCells = computed<BoardCanvasCell[]>(() =>
  canvasCells.value.map((cell) => {
    const building = effectiveBuildingCells.value.get(cellKey(cell.rowNo, cell.colNo))
    const base = building ? { ...cell, passable: building.passable, moveCost: building.moveCost } : cell
    return deadBuildingKeys.value.has(cellKey(cell.rowNo, cell.colNo))
      ? { ...base, passable: 1, moveCost: 0 }
      : base
  })
)

/**
 * 可达格：只有**正在移动模式**、有行动者、位置与体力都拿到时才算。
 *
 * 体力读的是 `GET /characters/{id}/position?mapId=`（`PositionView.staminaPoint`）：
 * 战斗内与战斗外都是**同一条位置行、同一列体力**（§54.7 没给战斗内体力另一套算法），
 * 所以两处共用一个输入——两套口径就是两个真源。
 */
/**
 * 移动时**硬性进不去**的格（批次 163 / 契约 §153 起把「未探索」也并进来）。
 *
 * 两类：
 * 1. 别的角色站着（同格互斥 `40913`）；
 * 2. **未探索格**（`40973`）——用户在 2026-12-10 追加确认「整条路径都要判」，
 *    已探索但当前不可见的可以走。
 *
 * **建筑例外必须在这里复刻**：建筑内外互不可见（§84 R3），纯按视野判会让任何建筑都进不去。
 * 后端口径（§152.2）：路径上先经过的**入口格**已知时，这栋楼的内部格视为已知。
 * 前端可达集是「从起点一步之内的松弛」，所以这里用更保守的等价实现：
 * **入口格可走，且入口所在那一栋的内部格整栋放行**——起点在楼内时也整栋放行。
 * 宁可多高亮（后端会拒）也不要在界面上把合法的进门路抹掉（批次 162 冒烟就是栽在这）。
 */
const moveBlockedKeys = computed<Set<string>>(() => {
  const blocked = new Set(occupiedKeys.value)
  if (!actorVisionGrid.value.enabled) {
    return blocked
  }
  for (let rowNo = 0; rowNo < rowCount.value; rowNo++) {
    for (let colNo = 0; colNo < colCount.value; colNo++) {
      if (!moveCellKnown(rowNo, colNo)) {
        blocked.add(cellKey(rowNo, colNo))
      }
    }
  }
  return blocked
})

/**
 * 这一格对**移动**算不算「已知」（可走）：当前阵营视野 / 探索记忆，**或**建筑例外放行。
 *
 * 可达格、寻路、以及「点了一格先给什么提示」三处共用它——三处各写一套必然出现
 * 「可达格说能走、点了说没路」这种自相矛盾的界面。
 */
function moveCellKnown(rowNo: number, colNo: number): boolean {
  if (actorVisionGrid.value.isTraversable(rowNo, colNo)) {
    return true
  }
  return moveKnownBuildings.value.has(cellKey(rowNo, colNo))
}

/**
 * 建筑例外放行的格（批次 163 / 契约 §153.3；与 §152.2 的例外同一条）。
 *
 * 建筑内外互不可见（§84 R3），纯按视野判会让**任何建筑都进不去**（批次 162 冒烟栽过）。
 * 后端的例外按**路径顺序**判；前端可达集是松弛算法、没有「路径顺序」概念，所以用等价的保守口径：
 * **已知入口所在的那一栋楼，内部格整栋放行**；行动者本身站在楼里时，那一栋也整栋放行。
 */
const moveKnownBuildings = computed<Set<string>>(() => {
  const allowed = new Set<string>()
  const buildingOf = new Map<string, { id: string; entrance: boolean }>()
  for (const building of canvasBuildings.value) {
    for (const cell of building.cells ?? []) {
      buildingOf.set(cellKey(cell.rowNo, cell.colNo), {
        id: building.mapBuildingId,
        entrance: cell.isEntrance === 1
      })
    }
  }
  if (!actorVisionGrid.value.enabled || buildingOf.size === 0) {
    return allowed
  }
  const known = new Set<string>()
  for (const [key, info] of buildingOf) {
    if (!info.entrance) {
      continue
    }
    const parts = key.split(':')
    if (actorVisionGrid.value.isTraversable(Number(parts[0]), Number(parts[1]))) {
      known.add(info.id)
    }
  }
  const actorPos = moverPosition.value
  if (typeof actorPos.rowNo === 'number' && typeof actorPos.colNo === 'number') {
    const here = buildingOf.get(cellKey(actorPos.rowNo, actorPos.colNo))
    if (here) {
      known.add(here.id)
    }
  }
  for (const [key, info] of buildingOf) {
    if (known.has(info.id)) {
      allowed.add(key)
    }
  }
  return allowed
})

const reachable = computed(() => {
  const empty = { keys: new Set<string>(), list: [] as Array<{ rowNo: number; colNo: number; cost: number }> }
  if (mode.value !== 'move') {
    return empty
  }
  const pos = moverPosition.value
  if (pos.rowNo === null || pos.colNo === null) {
    return empty
  }
  const stamina = actorStamina.value
  if (stamina === null) {
    return empty
  }
  return reachableCells({
    rowCount: rowCount.value,
    colCount: colCount.value,
    cells: travelCells.value,
    startRow: pos.rowNo,
    startCol: pos.colNo,
    stamina,
    // 批次 163 / 契约 §153：未探索格也算「进不去」——它们会触发后端 40973，
    // 所以并进同一个 blocked 集（可达格与「点了必然被拒」不再各说一套）。
    blocked: moveBlockedKeys.value,
    // 批次 122：可达集也不能高亮「从入口以外进出建筑」的格
    buildings: canvasBuildings.value
  })
})

// ---------- ：移动路径预览 + 二次确认 + 动画（契约 §59.1 第 4 条）----------

/**
 * 「已选好目标、还没确认」的移动：点目标格**先算路径并高亮**，面板里给确认条；
 * **确认后才发请求**（用户第 4 条：不要点一下就动）。
 */
interface PendingMove {
  /** 起点格（画布路径高亮的第一格）。 */
  fromRowNo: number
  fromColNo: number
  /** 目标格。 */
  rowNo: number
  colNo: number
  /** 沿这条路径累计消耗的体力（与后端 MOVE 的 `stamina_cost` 同口径：进入格累加）。 */
  cost: number
  /** 不含起点的最短路径（`findPath` 的返回值）。 */
  path: PathStep[]
}

const pendingMove = ref<PendingMove | null>(null)

/** 画布要画的整条路径（含起点；渲染器只负责画，不算规则）。 */
const pathCells = computed<PathStep[]>(() => {
  const pending = pendingMove.value
  if (!pending) {
    return []
  }
  return [{ rowNo: pending.fromRowNo, colNo: pending.fromColNo }, ...pending.path]
})

/** 移动格数（不含起点）。 */
const pendingMoveSteps = computed(() => pendingMove.value?.path.length ?? 0)
/** 确认前先算好的「走完这条路径后剩余体力」。 */
const pendingMoveRemain = computed(() => {
  const pending = pendingMove.value
  if (!pending || actorStamina.value === null) {
    return null
  }
  return Math.max(0, actorStamina.value - pending.cost)
})

/** 取消预览：清掉画布高亮与面板确认条（不发任何请求）。 */
function cancelPendingMove(): void {
  pendingMove.value = null
}

// ---------- ：目标候选按距离过滤（契约 §60.1 第 4 条，修用户第 1 条）----------
//
// 口径（与后端逐字对齐，前端只是**先过滤**，最终闸门仍在后端）：
// - 邻格 = 8 邻、距离 = **切比雪夫** `max(|行差|, |列差|)`（§60.1 第 1 条，取代曼哈顿）；
// - 物品 / 技能目标：距离 ≤ 选中定义的 `useRange`（§77.2 起 0~99，空 = 1），**含自己**
//   （施放者本人恒合法，§59.1 第 2 条）；`useRange = 0` 时距离必须为 0 → **只剩施放者本人**；
// - 对话目标：切比雪夫 ≤ 1（8 邻，含四斜；不再只列 4 邻）；
// - 攻击目标：距离 ≤ 选中武器的 `attackRange`（空手 = 1）；
// - **任一方没有位置行 → 不判**（后端「能判才判」），前端同样放行而不是列空。

/** 目标候选的统一形状：只要「谁 / 在哪」，四个入口共用。 */
interface TargetCandidate {
  campaignCharacterId: string
  characterName: string | null
  rowNo: number | null
  colNo: number | null
  /** 该角色当前所在地图（`/board.characters[].mapId`；战斗参战者 / 无位置 → 空）。 */
  mapId?: string | null
  /**
   * 角色类别（D162 / 契约 §132）：固定物建筑**不可被对话**，所以对话候选要把它排除；
   * 战斗参战者块不带这个字段，留空即可。
   */
  characterKind?: string | null
  /** 死亡状态（`/board.characters[].ghost`：生效生命值 ≤ 0，空按 0）——赠予候选中排除。 */
  ghost?: boolean
}

/** 行动者（施放者）的战役角色卡 ID：目标 = 自己时跳过距离判定。
 *  契约 §1.2：无战斗按**面板行动者**（先手未结算时它有值）；有战斗保持战役层口径不动。 */
const selfCampaignCharacterId = computed(() => panelActor.value?.campaignCharacterId ?? '')

/** 本战役全部角色卡（物品 / 技能 / 对话候选来源；是否含自己由各入口决定）。 */
const targetPool = computed<TargetCandidate[]>(() =>
  characters.value.map((char) => ({
    campaignCharacterId: char.campaignCharacterId,
    characterName: char.characterName,
    rowNo: char.rowNo,
    colNo: char.colNo,
    mapId: char.mapId ?? null,
    characterKind: char.characterKind ?? null,
    ghost: char.ghost === true
  }))
)

/** 行动者 → 目标 的切比雪夫距离；任一方没位置 → `null`（判不了，不是 0）。 */
function distanceTo(char: { rowNo: number | null; colNo: number | null }): number | null {
  return chebyshev(panelActorPosition.value, { rowNo: char.rowNo, colNo: char.colNo })
}

/**
 * 候选是否在距离内：`null`（判不了）按放行处理——与后端「任一方没有位置行 → 不判距离」同口径。
 * 目标 = 自己恒放行（距离按 0 算，调用方只会在物品 / 技能入口把自己放进候选池）。
 */
function withinRange(char: { rowNo: number | null; colNo: number | null }, range: number): boolean {
  const distance = distanceTo(char)
  return distance === null || distance <= range
}
/**
 * 行动者脚下那一格所属的**完好建筑**（D149 / 契约 §122）：`INTACT` 的落位格；不在建筑内 → `null`。
 * `entrance` = 站的那一格是否入口格。
 */
const actorBuildingZone = computed<{ mapBuildingId: string; entrance: boolean } | null>(() => {
  const pos = panelActorPosition.value
  const building = buildingAt(pos.rowNo, pos.colNo)
  if (!building || building.status !== 'INTACT') {
    return null
  }
  const cell = (building.cells ?? []).find((c) => c.rowNo === pos.rowNo && c.colNo === pos.colNo)
  return { mapBuildingId: building.mapBuildingId, entrance: cell?.isEntrance === 1 }
})

/**
 * 建筑交互范围（D149）：**行动者不在建筑内 → 恒 true**（既有距离规则不变）。
 *
 * - 建筑内：只允许本建筑的格子；
 * - 入口格：本建筑格 ∪ 切比雪夫 ≤ 1 且不属于任何完好建筑的格子（建筑外邻格）。
 */
/**
 * 能否与某个对象交互（距离之外的**非距离**规则合集，批次 149 / 163）。
 *
 * @param rowNo / colNo              目标所在格（`null` = 目标没有位置行）
 * @param targetMapId                目标当前地图
 * @param targetCampaignCharacterId  目标的战役角色行 id（判视野时要排除它自己）
 */
function interactionAllowed(rowNo: number | null, colNo: number | null,
                            targetMapId?: string | null,
                            targetCampaignCharacterId?: string | null): boolean {
  // 规则 3（2026-11-28）：行动者 / 目标**当前所在地图**不是桌面这张图 → 不可交互
  //（切到别的图只能查看；后端同样回 40949）。
  const actorChar = panelActor.value
  const boardMapId = board.value?.mapId
  if (boardMapId) {
    if (actorChar?.mapId && actorChar.mapId !== boardMapId) {
      return false
    }
    // 目标在别的图：即使它在本图没有坐标，也不允许被选中。
    if (targetMapId && targetMapId !== boardMapId) {
      return false
    }
  }
  // 目标没有位置行 → 判不了不判（与后端同口径；跨图由后端按「别的图有 ON_MAP」判定）。
  if (rowNo === null || colNo === null) {
    return true
  }
  // **视野闸门的桌面预过滤**（批次 163 / 契约 §153；用户 2026-12-10 口径）：
  // 看不见的对象不列进候选。后端仍会 40972 —— 这里只是不把注定被拒的目标摆出来。
  // 目标 = 行动者自己恒放行（后端同样跳过，「对自身使用 / 施放恒合法」）。
  if (!targetVisibility.value.isTargetVisible(targetCampaignCharacterId)) {
    return false
  }
  const zone = actorBuildingZone.value
  const target = buildingAt(rowNo, colNo)
  const targetIsIntactBuilding = !!target && target.status === 'INTACT'
  const targetIsEntrance =
    targetIsIntactBuilding &&
    (target!.cells ?? []).some((c) => c.rowNo === rowNo && c.colNo === colNo && c.isEntrance === 1)
  if (!zone) {
    // 规则 2（2026-11-27）：建筑外的角色不能与建筑内（非入口格）的对象交互；入口格可交互。
    return !targetIsIntactBuilding || targetIsEntrance
  }
  if (targetIsIntactBuilding) {
    return target!.mapBuildingId === zone.mapBuildingId
  }
  const actor = panelActorPosition.value
  if (typeof actor.rowNo !== 'number' || typeof actor.colNo !== 'number') {
    return false
  }
  return zone.entrance && Math.max(Math.abs(actor.rowNo - rowNo), Math.abs(actor.colNo - colNo)) <= 1
}

/** 下拉文案：施放者本人显示为「自己」（用户第 1 条的口径），其他人显示角色名。 */
function targetLabel(char: TargetCandidate): string {
  if (char.campaignCharacterId === selfCampaignCharacterId.value) {
    return '自己'
  }
  return char.characterName ?? char.campaignCharacterId
}

/** 物品候选：行动者持有中（`HELD`）的消耗品。 */
const itemOptions = computed(() => actorItems.value.filter((row) => row.status === 'HELD' && row.itemType === 'CONSUMABLE'))
/** 技能候选：已装配（`EQUIPPED`）的技能。 */
// 行动面板只列**主动**技能：被动技能不能施放（后端也会回 40938），列表里不留可点项。
const skillOptions = computed(() =>
  actorSkills.value.filter((row) => row.status === 'EQUIPPED' && row.skillType !== 'PASSIVE')
)

/**
 * 武器候选：行动者**装备在手上**的武器（契约 §44.3 第 1 步）。
 *
 * 三个硬条件与后端 `requireHeldWeapon` 逐字对齐：`status = HELD`、`itemType = WEAPON`、
 * `equip_slot ∈ {LEFT_HAND, RIGHT_HAND}`。少一个后端都会打 `40000`，所以前端先过滤掉。
 *
 * 同一个物品定义（`itemId`）只留一行：后端装备槽唯一约束保证同一只手只有一件，
 * 但背包里可能散放着同一把武器的第二份 —— 重复列出来只会让用户选到必然报错的那一行。
 */
const weaponOptions = computed(() => {
  const seen = new Set<string>()
  const rows: CharacterItemView[] = []
  for (const row of actorItems.value) {
    if (row.status !== 'HELD' || row.itemType !== 'WEAPON') {
      continue
    }
    if (row.equipSlot !== 'LEFT_HAND' && row.equipSlot !== 'RIGHT_HAND') {
      continue
    }
    if (seen.has(row.itemId)) {
      continue
    }
    seen.add(row.itemId)
    rows.push(row)
  }
  return rows
})

// ---------- ：距离值（来自物品 / 技能定义）+ 四个入口的目标候选 ----------
//
// ⚠️ 距离字段放在**定义**上（`T_ITEM.use_range` / `T_ITEM.attack_range` / `T_SKILL.use_range`），
// 而角色持有列表（`GET /characters/{id}/items`）与技能列表（`.../abilities`）**不带**这些字段。
// 所以这里按需读定义（`GET /api/items/{id}` / `GET /api/skills/{id}`，登录即可读的只读端点）并缓存；
// 读不到就按后端默认值 1 兜底（「空 = 1」），**绝不猜一个更大的距离**（那会列出必然 40949 的目标）。
// 批次 80 / 契约 §77.2 起 `use_range` 放开到 **0~99**（空仍是 1）：`0` 是**合法值**
// （= 只可以作用于自身），只有「读不到 / null」才兜成 1 —— 见 {@link clampUseRange}。

/** 一件物品定义上的距离值（非武器 `attackRange` 也按 1 存，反正不会被读）。 */
interface ItemRange {
  /** 使用距离（§59.1 / §77.2：0~99，空 = 1；**0 = 只可以作用于自身**）。 */
  useRange: number
  /** 攻击距离（§59.1：1~99，空 = 1；**不跟着放开到 0**）。 */
  attackRange: number
  /** 作用距离（契约 §76.2：0~99，空 = 0；0 = 只作用释放点那一格）。 */
  effectRange: number
}

/** 一个技能定义上的两个距离值（§59.1 / §77.2 释放距离、§76.2 作用距离）+ 范围类型 / 伤害。 */
interface SkillRange {
  /** 释放距离（0~99，空 = 1；**0 = 只可以作用于自身**）。 */
  useRange: number
  effectRange: number
  /** 契约 §109：单体 / 范围；读不到按单体兜底（与后端推断口径一致：作用距离 0 → 单体）。 */
  rangeType: 'SINGLE' | 'AREA'
  /** 契约 §107：技能基础伤害（0 = 不产伤害）；> 0 才显示「造成伤害」按钮。 */
  damageValue: number
}

const itemRanges = ref<Record<string, ItemRange>>({})
const itemRangesLoading = ref(false)
const skillRanges = ref<Record<string, SkillRange>>({})
const skillRangesLoading = ref(false)
/**
 * D184：动作反馈选表演要读的定义字段（`healAmount` / `reviveEffect` / `buffDurationRounds` 等）。
 * 与距离缓存同一批 `itemApi.get` / `skillApi.get` 请求顺带存入（普通 Map，不进模板、不增请求）。
 */
const itemFxDefs = new Map<string, ItemView>()
const skillFxDefs = new Map<string, SkillView>()

/**
 * **攻击距离**归一：非数值 / 越界一律按 1（后端「空 = 1、1~99」）。
 *
 * ⚠️ 与 {@link clampUseRange} 拆开是因为下界不同：`attack_range` **没有**跟着放开到 0
 * （空手 = 1，武器也是 1~99），只有 `use_range` 在批次 80（契约 §77.2）放开到 0。
 */
function clampAttackRange(value: number | null | undefined): number {
  if (typeof value !== 'number' || !Number.isFinite(value)) {
    return 1
  }
  return Math.min(99, Math.max(1, Math.floor(value)))
}

/**
 * **使用距离 / 释放距离**归一（契约 **§77.2**，批次 80 / 待办 D101）：下界 **0**。
 *
 * `0` 是**合法且有意义**的值（= 只可以作用于自身），不能像攻击距离那样把它顶到 1；
 * 只有非数值 / 读不到才按 1 兜底（后端「空 = 1」）。
 */
function clampUseRange(value: number | null | undefined): number {
  if (typeof value !== 'number' || !Number.isFinite(value)) {
    return 1
  }
  return Math.min(99, Math.max(0, Math.floor(value)))
}

/**
 * 作用距离归一：非数值 / 越界一律按 0（后端「空 = 0、0~99」）。
 * 与上面两个分开是因为缺省不同：`0` 对作用距离是**合法且有意义**的值（只作用释放点那一格）。
 */
function clampEffectRange(value: number | null | undefined): number {
  if (typeof value !== 'number' || !Number.isFinite(value)) {
    return 0
  }
  return Math.min(99, Math.max(0, Math.floor(value)))
}

/** 补齐这些物品候选行的定义距离（已有的跳过；失败按默认 1 / 1 / 0，不阻断面板）。 */
async function ensureItemRanges(rows: CharacterItemView[]): Promise<void> {
  const itemIds = Array.from(new Set(rows.map((row) => row.itemId).filter(Boolean)))
  const missing = itemIds.filter((itemId) => itemRanges.value[itemId] === undefined)
  if (missing.length === 0) {
    return
  }
  itemRangesLoading.value = true
  const results = await Promise.allSettled(missing.map((itemId) => itemApi.get(itemId)))
  const next: Record<string, ItemRange> = { ...itemRanges.value }
  results.forEach((result, index) => {
    const definition = result.status === 'fulfilled' ? result.value : null
    if (definition) {
      itemFxDefs.set(missing[index], definition)
    }
    next[missing[index]] = {
      // §77.2：使用距离下界 0（0 = 只可以作用于自身），不能用攻击距离那套 1 起步的归一
      useRange: clampUseRange(definition?.useRange),
      // §59.1：攻击距离不跟着放开，仍 1~99
      attackRange: clampAttackRange(definition?.attackRange),
      // §76.2：作用距离空 / 读不到 = 0（不是 1——0 是「只作用释放点那一格」的合法缺省）
      effectRange: clampEffectRange(definition?.effectRange)
    }
  })
  itemRanges.value = next
  itemRangesLoading.value = false
}

/** 补齐这些技能候选行的定义距离（同上：释放距离 + 作用距离）。 */
async function ensureSkillRanges(rows: CharacterSkillView[]): Promise<void> {
  const skillIds = Array.from(new Set(rows.map((row) => row.skillId).filter(Boolean)))
  const missing = skillIds.filter((skillId) => skillRanges.value[skillId] === undefined)
  if (missing.length === 0) {
    return
  }
  skillRangesLoading.value = true
  const results = await Promise.allSettled(missing.map((skillId) => skillApi.get(skillId)))
  const next: Record<string, SkillRange> = { ...skillRanges.value }
  results.forEach((result, index) => {
    const definition = result.status === 'fulfilled' ? result.value : null
    if (definition) {
      skillFxDefs.set(missing[index], definition)
    }
    next[missing[index]] = {
      // §77.2：释放距离下界 0（0 = 只可以作用于自身）
      useRange: clampUseRange(definition?.useRange),
      effectRange: clampEffectRange(definition?.effectRange),
      // §109：显式 AREA 才算范围；缺失按后端推断口径（作用距离 0 → 单体）
      rangeType: definition?.rangeType === 'AREA' ? 'AREA' : 'SINGLE',
      damageValue: Number.isFinite(definition?.damageValue) ? Number(definition?.damageValue) : 0
    }
  })
  skillRanges.value = next
  skillRangesLoading.value = false
}

/** 选中的消耗品（决定「使用距离」）。 */
const selectedItem = computed(
  () => itemOptions.value.find((row) => row.characterItemId === selectedItemId.value) ?? null
)
/** 选中消耗品的**使用距离**（未选 → `null`；定义读不到按 1；**0 原样透出** = 只可以作用于自身）。 */
const itemUseRange = computed<number | null>(() => {
  const item = selectedItem.value
  if (!item) {
    return null
  }
  // `?? 1` 只在 undefined / null 生效：clampUseRange 返回的 0 会原样透出，不会被这里顶回 1
  return itemRanges.value[item.itemId]?.useRange ?? 1
})

/** 选中的技能（决定「释放距离」）。 */
const selectedSkill = computed(
  () => skillOptions.value.find((row) => row.characterSkillId === selectedSkillId.value) ?? null
)
/** 选中技能的定义距离 / 范围类型（未选或定义读不到 → null）。 */
const selectedSkillRange = computed<SkillRange | null>(() => {
  const skill = selectedSkill.value
  return skill ? skillRanges.value[skill.skillId] ?? null : null
})
/** 选中技能是不是范围技能（契约 §109）；单体技能只能用角色作为施放目标。 */
const skillIsArea = computed(() => selectedSkillRange.value?.rangeType === 'AREA')

/** 选中技能的基础伤害（未选 / 定义读不到 → 0）；伤害公式悬浮提示用。 */
const skillBaseDamageValue = computed(() => selectedSkillRange.value?.damageValue ?? 0)

/** 伤害公式悬浮提示的最后一行：本技能基础伤害 / 纯增益技能说明。 */
const skillFormulaBaseText = computed(() =>
  skillBaseDamageValue.value > 0
    ? `本技能基础伤害：${skillBaseDamageValue.value}`
    : '本技能没有基础伤害：这次施放只施加增益，不结算伤害。'
)

/**
 * 选中技能里的**物品消耗行**（契约 §39.6）：资源消耗不用选，物品消耗要多件候选时由行动者指定。
 *
 * 另一类消耗（生命值 / 精神值 / 点数）不需要界面输入——施放时服务端按定义扣，不足回 `40937`。
 */
const selectedSkillItemCosts = computed<SkillCostView[]>(() =>
  (selectedSkill.value?.costs ?? []).filter((cost) => cost.costType === 'ITEM')
)

/** 每条物品消耗行当前选中的持有行（skillCostId → characterItemId）。 */
const skillCostChoices = ref<Record<string, string>>({})

/** 某条物品消耗行的候选：持有中、未装备、数量够、匹配具体物品或物品类型。 */
function skillCostCandidates(cost: SkillCostView): CharacterItemView[] {
  return actorItems.value.filter(
    (row) =>
      row.status === 'HELD' &&
      !row.equipSlot &&
      (row.quantity ?? 0) >= (cost.costAmount ?? 0) &&
      (cost.itemId
        ? row.itemId === cost.itemId
        : cost.itemType
          ? row.itemType === cost.itemType
          : false)
  )
}

/** 选中技能 / 行动者物品变化时重置选择：只有一件候选就自动选中（与后端「一件自动」同口径）。 */
watch(
  [selectedSkillItemCosts, actorItems],
  () => {
    const next: Record<string, string> = {}
    for (const cost of selectedSkillItemCosts.value) {
      const candidates = skillCostCandidates(cost)
      if (candidates.length === 1) {
        next[cost.skillCostId] = candidates[0].characterItemId
      }
    }
    skillCostChoices.value = next
  },
  { immediate: true }
)
/** 选中技能的**释放距离**（未选 → `null`；定义读不到按 1；**0 原样透出** = 只可以作用于自身）。 */
const skillUseRange = computed<number | null>(() => {
  const skill = selectedSkill.value
  if (!skill) {
    return null
  }
  // 同上：`?? 1` 只在 undefined / null 生效，0 必须原样透出
  return skillRanges.value[skill.skillId]?.useRange ?? 1
})

/** 选中物品定义的**作用距离**（契约 §76.2；未选 → `null`；读不到按 0 = 只作用释放点那一格）。 */
const itemEffectRange = computed<number | null>(() => {
  const item = selectedItem.value
  if (!item) {
    return null
  }
  return itemRanges.value[item.itemId]?.effectRange ?? 0
})

/** 选中技能定义的**作用距离**（同上）。 */
const skillEffectRange = computed<number | null>(() => {
  const skill = selectedSkill.value
  if (!skill) {
    return null
  }
  return skillRanges.value[skill.skillId]?.effectRange ?? 0
})

/** 选中的武器（决定「攻击距离」）。 */
const selectedWeapon = computed(
  () => weaponOptions.value.find((row) => row.characterItemId === selectedWeaponItemId.value) ?? null
)
/** **攻击距离** = 选中武器的 `attackRange`；空手（未选武器）= 1 格（契约 §60.1 / §20.1 第 2 条）。 */
const attackRange = computed<number>(() => {
  const weapon = selectedWeapon.value
  if (!weapon) {
    return 1
  }
  return itemRanges.value[weapon.itemId]?.attackRange ?? 1
})

/**
 * 物品「使用」目标：距离 ≤ 选中消耗品 `useRange`，**含自己**（施放者本人恒合法）。
 *
 * `useRange = 0`（契约 **§77.2**，批次 80 / 待办 D101）= **只可以作用于自身**：
 * `withinRange` 是「距离 ≤ range」，range = 0 时只有距离 0 的候选留下 —— 即**行动者本人**
 * （`targetPool` 取自本战役全部角色卡，行动者自己就在里面；{@link distanceTo} 用的是行动者位置，
 * 所以自己的距离恒为 0）。这里**不能**把 0 兜成 1，否则会列出必然 40949 的邻格目标。
 */
const itemTargetCandidates = computed<TargetCandidate[]>(() => {
  if (!selectedItem.value) {
    return [] // 还没选物品就没有「它的使用距离」，先给空列表（面板里有一行说明）
  }
  // `?? 1` 只在 null / undefined 生效：定义读不到才按「空 = 1」，0 必须原样进过滤
  const range = itemUseRange.value ?? 1
  return targetPool.value.filter(
    (char) => withinRange(char, range) && interactionAllowed(char.rowNo, char.colNo, char.mapId, char.campaignCharacterId)
  )
})

/** 技能「施放」目标：距离 ≤ 选中技能 `useRange`，**含自己**（`useRange = 0` 时只剩施放者本人）。 */
const skillTargetCandidates = computed<TargetCandidate[]>(() => {
  if (!selectedSkill.value) {
    return []
  }
  // 同上：`?? 1` 只在 null / undefined 生效，0 原样进过滤
  const range = skillUseRange.value ?? 1
  return targetPool.value.filter(
    (char) => withinRange(char, range) && interactionAllowed(char.rowNo, char.colNo, char.mapId, char.campaignCharacterId)
  )
})

/**
 * 对话（`SAY`）目标：**切比雪夫 ≤ 1**（8 邻，含四斜）。
 *
 * 排除自己：对自己说话没有意义；而且 `SAY` 的目标本来就是**可选**的（不给 = 独白，§54.6），
 * 少列自己不会锁掉任何合法操作。
 */
const sayTargetCandidates = computed<TargetCandidate[]>(() => {
  const selfId = selfCampaignCharacterId.value
  return targetPool.value.filter(
    (char) =>
      char.campaignCharacterId !== selfId &&
      // （D162，契约 §132）：固定物建筑不可被对话 —— 后端 40967，前端不列进候选。
      char.characterKind !== 'FIXED_BUILDING' &&
      withinRange(char, 1) &&
      interactionAllowed(char.rowNo, char.colNo, char.mapId, char.campaignCharacterId)
  )
})

/**
 * 攻击目标的来源池：**本场参战者**（战斗内）或**本战役在用角色卡**（无战斗）。
 *
 * 战斗内位置以**参战者块**为准（那是本场地图上的真值，§54.5），无战斗时用角色块。
 */
const attackPool = computed<TargetCandidate[]>(() => {
  return characters.value
    .filter((c) => c.status === 'ACTIVE')
    .map((c) => ({
      campaignCharacterId: c.campaignCharacterId,
      characterName: c.characterName,
      rowNo: c.rowNo,
      colNo: c.colNo,
      mapId: c.mapId ?? null
    }))
})

/** 攻击目标：距离 ≤ 选中武器 `attackRange`（空手 = 1）；排除自己（伤害类动作不对自己）。 */
const attackTargetCandidates = computed<TargetCandidate[]>(() => {
  const range = attackRange.value
  const selfId = selfCampaignCharacterId.value
  return attackPool.value.filter(
    (char) =>
      char.campaignCharacterId !== selfId &&
      withinRange(char, range) &&
      interactionAllowed(char.rowNo, char.colNo, char.mapId, char.campaignCharacterId)
  )
})

/** 当前模式的目标候选（画布高亮 / 已选目标校验共用，避免两处各列一套）。 */
const targetCandidateList = computed<TargetCandidate[]>(() => {
  if (mode.value === 'item') {
    return itemTargetCandidates.value
  }
  if (mode.value === 'skill') {
    return skillTargetCandidates.value
  }
  if (mode.value === 'say') {
    return sayTargetCandidates.value
  }
  if (mode.value === 'give') {
    return giveTargetCandidates.value
  }
  if (mode.value === 'attack') {
    return attackTargetCandidates.value
  }
  return []
})

/** 目标高亮：选目标模式下圈出全部候选；已选目标时只圈它（画布只认 `campaignCharacterId`）。 */
const targetCharacterIds = computed(() => {
  // 契约 §109 / 批次 118：范围技能**不选目标角色**——不圈候选目标，只让用户在地图上点施放点
  if (mode.value === 'skill' && skillIsArea.value) {
    return []
  }
  if (targetCandidateList.value.length === 0) {
    return []
  }
  const picked = selectedTargetId.value
  if (picked && targetCandidateList.value.some((char) => char.campaignCharacterId === picked)) {
    return [picked]
  }
  return targetCandidateList.value.map((char) => char.campaignCharacterId)
})

/**
 * 画布到底圈哪些角色 = 「选目标」的候选 **∪** 「从行动顺序立绘跳过来」的那个角色。
 *
 * 合并成一个 computed 而不是给两个渲染器各加一个 prop：高亮本来就是同一个渲染层（紫色环），
 * 两个来源合成一个数组不会互相覆盖，也不用改 3D / 2D 两套组件。
 */
const boardTargetCharacterIds = computed<string[]>(() => {
  const ids = new Set(targetCharacterIds.value)
  if (focusedCharacterId.value) {
    ids.add(focusedCharacterId.value)
  }
  return [...ids]
})

// ---------- 释放点 + 作用范围预览（契约 §76.5 / 业务规则 §33）----------
//
// 口径（照抄契约 §76.2 / §76.3，前端只是**预览**，真值以后端为准）：
// - 作用范围 = 以**释放点**为中心、**切比雪夫距离 ≤ 选中定义的 `effectRange`** 的图上格；
//   `effectRange = 0` 时只有释放点那一格（= 旧单目标行为）；
// - 范围命中**全部角色（含施放者、不分敌我）**；主目标不在范围内就不被作用；
// - 释放点与行动者的切比雪夫距离必须 ≤ `useRange`（物品 / 技能各自的释放距离），
//   否则后端 `40949`——前端先拦，不允许提交必然失败的请求。

/** 当前模式是否物品 / 技能（只有这两类前端入口受作用距离影响；技能伤害前端无入口，§76.5 末条）。 */
const effectRangeMode = computed(() => mode.value === 'item' || mode.value === 'skill')

/** 选中定义的**作用距离**（当前模式不是物品 / 技能时 → `null`）。 */
const activeEffectRange = computed<number | null>(() => {
  if (mode.value === 'item') {
    return itemEffectRange.value
  }
  if (mode.value === 'skill') {
    return skillEffectRange.value
  }
  return null
})

/**
 * 当前模式的**释放距离上限**（物品读 `T_ITEM.use_range`、技能读 `T_SKILL.use_range`，
 * §77.2 起 0~99、空 = 1；未选定义 = `null`；**0 是合法值** = 只可以作用于自身）。
 */
const activeUseRange = computed<number | null>(() => {
  if (mode.value === 'item') {
    return itemUseRange.value
  }
  if (mode.value === 'skill') {
    return skillUseRange.value
  }
  return null
})

/** 释放点 → 面板行动者的切比雪夫距离；任一方没位置 → `null`（后端「能判才判」，不判距离）。 */
const releaseDistance = computed<number | null>(() => {
  if (!releasePoint.value) {
    return null
  }
  return chebyshev(panelActorPosition.value, releasePoint.value)
})

/**
 * **释放的有效范围**（批次 82 / 契约 §79.1）：只有这些格能当释放点——
 * 距**面板行动者**切比雪夫距离 ≤ 使用 / 释放距离的图上格（**绿色**高亮，图例「可释放格」）。
 *
 * - 未选物品 / 技能（`activeUseRange === null`）→ 空数组（没定义就没法算）；
 * - `useRange = 0`（契约 §77.2）= 只可以作用于自身 → 只剩行动者自己那一格；
 * - 行动者没有位置（`rowNo/colNo = null`）→ 空数组（后端「能判才判」，前端不瞎画）。
 */
const releaseRangeCells = computed<Array<{ rowNo: number; colNo: number }>>(() => {
  if (!effectRangeMode.value) {
    return []
  }
  const range = activeUseRange.value
  if (range === null) {
    return []
  }
  const actor = panelActorPosition.value
  if (typeof actor.rowNo !== 'number' || typeof actor.colNo !== 'number') {
    return []
  }
  const cells: Array<{ rowNo: number; colNo: number }> = []
  for (const cell of canvasCells.value) {
    if (Math.max(Math.abs(cell.rowNo - actor.rowNo), Math.abs(cell.colNo - actor.colNo)) <= range
        && interactionAllowed(cell.rowNo, cell.colNo)) {
      cells.push({ rowNo: cell.rowNo, colNo: cell.colNo })
    }
  }
  return cells
})

/**
 * 「作用范围」预览中心（批次 82 / 契约 §79.1）：**已选释放点 → 该格；否则 → 已选目标角色所在格；
 * 再否则 → 行动者所在格**。与后端「不传释放点时作用中心 = 目标角色位置」同一口径。
 * 中心不可知 → `null`（画布不画橙色层）。
 */
const effectRangePreviewCenter = computed<{ rowNo: number; colNo: number } | null>(() => {
  if (releasePoint.value) {
    return releasePoint.value
  }
  // 契约 §109 / 批次 118：范围技能没有目标角色——未选释放点时按行动者所在格预览
  // （未选释放点前「施放」是禁用的，预览只负责让用户看清点哪里有效）。
  if (mode.value === 'skill' && skillIsArea.value) {
    const actor = panelActorPosition.value
    if (typeof actor.rowNo === 'number' && typeof actor.colNo === 'number') {
      return { rowNo: actor.rowNo, colNo: actor.colNo }
    }
    return null
  }
  const picked = selectedTargetId.value
  if (picked) {
    const target = targetCandidateList.value.find((char) => char.campaignCharacterId === picked)
    if (target && typeof target.rowNo === 'number' && typeof target.colNo === 'number') {
      return { rowNo: target.rowNo, colNo: target.colNo }
    }
  }
  const actor = panelActorPosition.value
  if (typeof actor.rowNo === 'number' && typeof actor.colNo === 'number') {
    return { rowNo: actor.rowNo, colNo: actor.colNo }
  }
  return null
})

/** 「作用范围」预览中心的文案（面板说明用）。 */
const effectRangeCenterLabel = computed(() => {
  if (releasePoint.value) {
    return `释放点 (${releasePoint.value.rowNo}, ${releasePoint.value.colNo})`
  }
  const picked = selectedTargetId.value
  if (picked) {
    const target = targetCandidateList.value.find((char) => char.campaignCharacterId === picked)
    if (target && typeof target.rowNo === 'number' && typeof target.colNo === 'number') {
      return '目标角色所在格'
    }
  }
  return '行动者所在格'
})

/** 释放点超距（后端 `40949`）：只有**两方都有位置**且距离 > 释放距离时才算。 */
const releaseOutOfRange = computed(() => {
  const range = activeUseRange.value
  const distance = releaseDistance.value
  if (range === null || distance === null) {
    return false
  }
  return distance > range
})

/** 作用范围内的角色（`TargetCandidate` 形状，名字直接用）：**含施放者、不分敌我**（§76.3 第 5 条）。 */
const effectTargets = computed<TargetCandidate[]>(() => {
  const point = releasePoint.value
  const range = activeEffectRange.value
  if (!point || range === null) {
    return []
  }
  // 战斗内分支 = 本场未退出的参战者；战役层分支 = 本战役在用角色卡（与后端同一口径）。
  const pool: TargetCandidate[] = characters.value
    .filter((char) => char.status === 'ACTIVE')
    .map((char) => ({
      campaignCharacterId: char.campaignCharacterId,
      characterName: char.characterName,
      rowNo: char.rowNo,
      colNo: char.colNo
    }))
  return pool
    .filter((char) => {
      const distance = chebyshev(char, point)
      return distance !== null && distance <= range
    })
    .sort((a, b) => {
      // 与后端排序同口径：距释放点升序 → 行 → 列 → 战役角色卡 ID（§76.3 第 6 条）
      const da = chebyshev(a, point) ?? 0
      const db = chebyshev(b, point) ?? 0
      if (da !== db) {
        return da - db
      }
      if ((a.rowNo ?? 0) !== (b.rowNo ?? 0)) {
        return (a.rowNo ?? 0) - (b.rowNo ?? 0)
      }
      if ((a.colNo ?? 0) !== (b.colNo ?? 0)) {
        return (a.colNo ?? 0) - (b.colNo ?? 0)
      }
      return a.campaignCharacterId.localeCompare(b.campaignCharacterId)
    })
})

/** 作用范围角色的一行显示名（施放者本人标出来，免得用户以为漏了自己）。 */
function effectTargetLabel(char: TargetCandidate): string {
  const name = char.characterName ?? char.campaignCharacterId
  return char.campaignCharacterId === selfCampaignCharacterId.value ? `${name}（施放者）` : name
}

/** 作用范围格（画布高亮用）：以**预览中心**为中心、切比雪夫 ≤ 作用距离的**图上已有的格**。 */
const effectRangeCells = computed<Array<{ rowNo: number; colNo: number }>>(() => {
  const point = effectRangePreviewCenter.value
  const range = activeEffectRange.value
  if (!point || range === null) {
    return []
  }
  const cells: Array<{ rowNo: number; colNo: number }> = []
  for (const cell of canvasCells.value) {
    if (Math.max(Math.abs(cell.rowNo - point.rowNo), Math.abs(cell.colNo - point.colNo)) <= range) {
      cells.push({ rowNo: cell.rowNo, colNo: cell.colNo })
    }
  }
  return cells
})

/**
 * 画布「绿色那一层」高亮的**实际入参**（3D / 2D 两套渲染器都吃 `reachable` 这一个能力，行为一致）：
 * - 移动模式 → 既有可达格（一行不改）；
 * - 物品 / 技能模式 → **释放的有效范围**（距行动者 ≤ 使用 / 释放距离的格，图例写「可释放格」）；
 * - 其它模式 → 空。
 */
const boardHighlightCells = computed<Array<{ rowNo: number; colNo: number }>>(() => {
  if (mode.value === 'move') {
    return reachable.value.list
  }
  if (effectRangeMode.value) {
    return releaseRangeCells.value
  }
  return []
})

/** 画布「橙色那一层」高亮（批次 82 / 契约 §79.1）：物品 / 技能模式下的作用范围；移动 / 其它模式为空。 */
const boardEffectCells = computed<Array<{ rowNo: number; colNo: number }>>(() =>
  effectRangeMode.value ? effectRangeCells.value : []
)

/** 绿色那一层的图例文字：移动 =「可达格」，物品 / 技能 =「可释放格」。 */
const boardReachableLabel = computed(() => (effectRangeMode.value ? '可释放格' : '可达格'))

/**
 * 释放点显示文案。
 *
 * - 已选释放点 → 坐标；
 * - **范围技能**未选 → 「未选（点地图格选择施放点）」（它是必填的，不能写「跟随目标角色」）；
 * - 物品 / 单体技能 → 「跟随目标角色」（旧行为；单体技能不渲染这一行）。
 */
const releasePointLabel = computed(() => {
  if (releasePoint.value) {
    return `(${releasePoint.value.rowNo}, ${releasePoint.value.colNo})`
  }
  if (mode.value === 'skill' && skillIsArea.value) {
    return '未选（点地图格选择施放点）'
  }
  return '跟随目标角色'
})

/**
 * 释放点 / 作用范围的面板说明（无定义 / 未选释放点 / 超距各有说法）。
 *
 * `useRange = 0`（契约 **§77.2**，批次 80 / 待办 D101）= **只可以作用于自身**：释放点只能是
 * 行动者自己所在格。文案必须把这个限制说出来——否则用户会以为「0 格 = 没填」。
 */
const releasePointHint = computed(() => {
  // 契约 §109：单体技能不接受地图格释放点（只能选角色），先把这条说在前面
  if (mode.value === 'skill' && selectedSkill.value && !skillIsArea.value) {
    return '单体技能：只能选角色作为施放目标，不能选地图格作为施放点（作用距离恒为 0）。'
  }
  const range = activeEffectRange.value
  const useRange = activeUseRange.value
  // `useRange === 0` 是**合法值**，不能写 `!useRange`（那会把 0 当「没填」）
  const selfOnly = useRange === 0
  // 契约 §109 / 批次 118：范围技能没有目标角色，释放点是**必填**的，文案不能说「跟随目标角色」
  const areaSkill = mode.value === 'skill' && skillIsArea.value
  const pickPointText = areaSkill
    ? '范围技能不选目标角色：在地图上点一格作为施放点'
    : '点画布任意格可另选释放点'
  if (range === null) {
    return (
      '先选中物品 / 技能：绿色 = 可释放格（释放点可选范围，按「使用 / 释放距离」算）；' +
      `橙色 = 作用范围（按「作用距离」算）。${pickPointText}。`
    )
  }
  // 批次 82 / 契约 §79.1：绿色层 = 可释放格；橙色层 = 作用范围（两者同时显示）
  const releaseText = selfOnly
    ? '绿色 = 可释放格（释放距离 0 格：只有行动者自己所在格）'
    : releaseRangeCells.value.length === 0
      ? '绿色 = 可释放格：行动者没有位置行，画不出范围（后端「能判才判」，不判距离）'
      : `绿色 = 可释放格（距行动者 ≤ ${useRange} 格，共 ${releaseRangeCells.value.length} 格）`
  if (!releasePoint.value) {
    const selfOnlyNote = selfOnly
      ? '⚠️ 释放距离 0 格：释放点只能是自己所在格（不传释放点字段时跟随的目标也必须是施放者本人）。'
      : ''
    if (areaSkill) {
      return (
        `${releaseText}；橙色 = 作用范围（未选释放点，暂以${effectRangeCenterLabel.value}为中心、作用距离 ${range} 格预览）；` +
        `${pickPointText}，选好释放点后「施放」按钮才可点。${selfOnlyNote}`
      )
    }
    return (
      `${releaseText}；橙色 = 作用范围（以${effectRangeCenterLabel.value}为中心、作用距离 ${range} 格预览）；` +
      `点画布任意格可另选释放点。${selfOnlyNote}`
    )
  }
  const base = `以释放点 (${releasePoint.value.rowNo}, ${releasePoint.value.colNo}) 为中心、切比雪夫距离 ≤ ${range} 格`
  if (releaseOutOfRange.value) {
    const limitText = selfOnly ? '释放距离 0 格（只可以作用于自身）' : `释放距离 ${useRange} 格`
    return (
      `${base}（橙色）；${releaseText}；但释放点距行动者 ${releaseDistance.value} 格，` +
      `超过${limitText}：换一格再提交（后端会 40949）。`
    )
  }
  return `${base}（橙色）；${releaseText}；范围内命中 ${effectTargets.value.length} 个角色（含施放者、不分敌我）。`
})

/**
 * 释放点超距提示条的标题（两个面板共用，按当前模式换词）。
 *
 * `useRange = 0`（契约 **§77.2**）= 只可以作用于自身：这里必须写成「释放距离 0 格：只能是施放者
 * 所在格」，不能只写「超过释放距离 0 格」——后者读起来像「没填距离」。
 */
const releaseBlockedTitle = computed(() => {
  const useRange = activeUseRange.value
  const rangeWord = mode.value === 'skill' ? '释放距离' : '使用距离'
  const selfWord = mode.value === 'skill' ? '施放者' : '使用者'
  if (useRange === 0) {
    return `释放点距行动者 ${releaseDistance.value} 格，但${rangeWord} 0 格（只可以作用于自身，释放点只能是${selfWord}所在格）：换回自己所在格再提交（后端会 40949）。`
  }
  return `释放点距行动者 ${releaseDistance.value} 格，超过${rangeWord} ${useRange} 格：换一格再提交（后端会 40949）。`
})

/**
 * `useRange = 0` 文案的补充句：**行动者本人没有位置行**时 `distanceTo` 返回 `null`（判不了），
 * {@link withinRange} 按后端「能判才判」放行 —— 这时候选不会只剩自己。
 *
 * 不说明白会让人以为「0 格没生效」；后端在同一情形下**也不判距离**，所以前端列出来并不算错。
 */
function rangeZeroCaveat(): string {
  const pos = panelActorPosition.value
  if (pos.rowNo === null || pos.colNo === null) {
    return '⚠️ 行动者本人没有位置行：按后端「能判才判」不判距离，候选会退回全部角色。'
  }
  return ''
}

/**
 * 物品面板的一行说明（无目标时说明原因，选不到目标不再是一脸空白）。
 *
 * `useRange = 0`（契约 **§77.2**，批次 80 / 待办 D101）= **只可以作用于自身**：文案必须直接说
 * 「0 格 / 只能是自己」，不能沿用「距离 ≤ 0 格的角色」这种读起来像缺省值的说法。
 */
const itemTargetHint = computed(() => {
  if (!selectedItem.value) {
    return '先选一件消耗品：目标按它的「使用距离」过滤（自己恒可选）。'
  }
  // `?? 1` 只在 null / undefined 生效，0 原样参与文案
  const range = itemUseRange.value ?? 1
  if (range === 0) {
    // 运行时字符串里不要写 Markdown 的 `**`（会被原样显示成星号）
    return `使用距离 0 格：目标只能是使用者本人（只可以作用于自身；距离 ≥ 1 的目标后端回 40949）。${rangeZeroCaveat()}作用集合仍按「作用距离」以自己所在格为中心扩散。`
  }
  if (itemTargetCandidates.value.length === 0) {
    return `当前没有在使用距离内的目标（使用距离 ${range} 格）。`
  }
  return `目标候选 = 切比雪夫距离 ≤ ${range} 格的角色（含自己）。`
})

/** 技能面板的一行说明（同上；`useRange = 0` 时只剩施放者本人）。 */
const skillTargetHint = computed(() => {
  if (!selectedSkill.value) {
    return '先选一个已装配技能：目标按它的「释放距离」过滤（自己恒可选）。'
  }
  const range = skillUseRange.value ?? 1
  if (range === 0) {
    return `释放距离 0 格：目标只能是施放者本人（只可以作用于自身；距离 ≥ 1 的释放点 / 目标后端回 40949）。${rangeZeroCaveat()}作用集合仍按「作用距离」以自己所在格为中心扩散。`
  }
  if (skillTargetCandidates.value.length === 0) {
    return `当前没有在释放距离内的目标（释放距离 ${range} 格）。`
  }
  return `目标候选 = 切比雪夫距离 ≤ ${range} 格的角色（含自己）。`
})

/** 物品目标下拉的 placeholder（`useRange = 0` 时要写「只能是使用者本人」，不能写「≤ 0 格」）。 */
const itemTargetPlaceholder = computed(() => {
  if (itemUseRange.value === null) {
    return '选目标角色（先选消耗品）'
  }
  // `=== 0` 是合法值判定，不能写 `!itemUseRange`（那会把 0 当「没填」）
  if (itemUseRange.value === 0) {
    return '选目标角色（使用距离 0 格：只能是使用者本人）'
  }
  return `选目标角色（切比雪夫距离 ≤ ${itemUseRange.value} 格，可对自己）`
})

/** 技能目标下拉的 placeholder（同上）。 */
const skillTargetPlaceholder = computed(() => {
  if (skillUseRange.value === null) {
    return '选目标角色（先选技能）'
  }
  if (skillUseRange.value === 0) {
    return '选目标角色（释放距离 0 格：只能是施放者本人）'
  }
  return `选目标角色（切比雪夫距离 ≤ ${skillUseRange.value} 格，可对自己）`
})

const sayTargetHint = computed(() => {
  if (sayTargetCandidates.value.length === 0) {
    return '附近没有可对话的角色（8 邻内没人）：也可以不选目标，直接说一句独白。'
  }
  return `对话目标 = 切比雪夫距离 ≤ 1 格的 8 邻角色（共 ${sayTargetCandidates.value.length} 个候选，可不选）。`
})

const attackTargetHint = computed(() => {
  const weapon = selectedWeapon.value
  const source = weapon ? `「${weapon.itemName ?? weapon.itemId}」` : '空手'
  if (attackTargetCandidates.value.length === 0) {
    return `当前没有在攻击距离内的目标（${source}攻击距离 ${attackRange.value} 格）。`
  }
  return `攻击目标 = 切比雪夫距离 ≤ ${attackRange.value} 格的其他角色（${source}）。`
})

/**
 * 换了消耗品 / 技能 / 武器（距离变了）或换了行动者 → 已选目标可能已经超出范围：
 * 直接清掉，避免点「使用 / 施放 / 攻击」才被后端打回 `40949`。
 *
 * ⚠️ 这里只清「已经不在候选里」的目标：候选因为定义距离**读回来变大**而变多时不会误清。
 */
watch(
  () => [selectedTargetId.value, targetCandidateList.value.map((char) => char.campaignCharacterId).join(',')],
  () => {
    const picked = selectedTargetId.value
    if (!picked) {
      return
    }
    if (!targetCandidateList.value.some((char) => char.campaignCharacterId === picked)) {
      selectedTargetId.value = ''
    }
  }
)

/**
 * **内部流水类型**的界面文案。
 *
 * 为什么放在前端、不进字典：`TRANSFER_CHAPTER` 是「主持人换章落位」这条链路的**内部流水标记**，
 * 它不是可配置的业务码值（不进 `CAMPAIGN_ACTION_TYPE`、通用动作端点也不接受它），
 * 放进字典反而会让「字典里有 = 能当动作发」这个误解成真。这里只解决**别给用户看英文**。
 */
const INTERNAL_ACTION_LABELS: Record<string, string> = {
  TRANSFER_CHAPTER: '换章落位'
}

/** 行动流水行（名字 / 类型 / 内容都拼好，模板里不再判空）。 */
const actionRows = computed(() =>
  actions.value
    .slice()
    .sort((a, b) => String(a.createdAt ?? '').localeCompare(String(b.createdAt ?? '')))
    .map((action) => ({
      ...action,
      typeLabel:
        dict.label('CAMPAIGN_ACTION_TYPE', action.actionType) ||
        INTERNAL_ACTION_LABELS[action.actionType] ||
        action.actionType,
      actorLabel: campaignCharacterName(action.actorCampaignCharacterId),
      targetLabel: action.targetCampaignCharacterId
        ? campaignCharacterName(action.targetCampaignCharacterId)
        : '—',
      moveLabel:
        action.actionType === 'MOVE' && action.toRowNo !== null && action.toColNo !== null
          ? `(${action.fromRowNo ?? '—'},${action.fromColNo ?? '—'}) → (${action.toRowNo},${action.toColNo})`
          : '',
      detailLabel: detailOf(action),
      timeLabel: fmtTime(action.createdAt)
    }))
)

/**
 * 本回合**已经进行过武器攻击**吗（批次 121 / 用户反馈第 4 条：一回合最多一次）？
 *
 * 判据与后端逐字一致：行动流水里存在
 * `roundNo === 当前战役回合 && actorCampaignCharacterId === 当前行动者 && actionType === 'WEAPON_DAMAGE'`
 * 的一行。数据源是 {@link actionsAll}（**不带筛选**的全量，`loadActions` 一并维护），所以切章 /
 * 换人 / 回合推进后重拉即自动恢复，不需要额外状态；也不会被行动记录的筛选带偏（见那个 ref 的注释）。
 */
const weaponUsedThisRound = computed(() => {
  const roundNo = boardRoundNo.value
  const actorId = actorCampaignCharacterId.value
  if (roundNo === null || !actorId) {
    return false
  }
  return actionsAll.value.some(
    (row) =>
      row.roundNo === roundNo &&
      row.actorCampaignCharacterId === actorId &&
      row.actionType === 'WEAPON_DAMAGE'
  )
})

/**
 * 角色状态表的「位置」文案（批次 154 / 契约 §145.3）。
 *
 * 三种情况必须分开说，不能都写「未放位」：
 * - 没有位置行（`mapId === null`）→ **未放位**（这才是「新角色落位」的候选）；
 * - 站在**当前这张图**上 → `(r, c)`；
 * - 站在**别的章节的图**上 → `第 N 章`（`mapChapterNo`）——之前这种情况也写「未放位」，
 *   于是「角色状态表有未放位角色」与「新角色落位说没有未落位角色」看起来互相矛盾。
 */
function describeCharacterPosition(char: CampaignBoardCharacterView): string {
  if (char.mapId === null) {
    return '未放位'
  }
  if (char.rowNo !== null && char.colNo !== null) {
    return `(${char.rowNo}, ${char.colNo})`
  }
  return typeof char.mapChapterNo === 'number' ? `第 ${char.mapChapterNo} 章` : '别的地图'
}

/** 角色状态行（位置 / 战斗状态 / 是否我的）。 */
const characterRows = computed(() =>
  characters.value.map((char) => {
    return {
      ...char,
      isMine: mine(char),
      kindLabel: dict.label('CHARACTER_KIND', char.characterKind) || '—',
      combatLabel: char.combatStatus ? dict.label('CAMPAIGN_COMBAT_STATUS', char.combatStatus) : '—',
      statusLabel: dict.label('CAMPAIGN_CHARACTER_STATUS', char.status) || char.status,
      coordLabel: describeCharacterPosition(char),
      initiativeLabel: char.turnOrder === null || char.turnOrder === undefined
        ? '—'
        : String(char.turnOrder),
      isCurrent: campaignActor.value?.campaignCharacterId === char.campaignCharacterId
    }
  })
)

/** 玩家模式：只列「我的卡」在状态表里（操作面给自己的卡，见头部说明）。 */
const visibleCharacterRows = computed(() =>
  shopMode.value ? characterRows.value : characterRows.value.filter((row) => row.isMine)
)

const campaignStatusLabel = computed(() => dict.label('CAMPAIGN_STATUS', board.value?.status))
const campaignStatusTag = computed<TagType>(() => {
  const status = board.value?.status ?? ''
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
})

// ---------- 小工具 ----------

/**
 * 战役角色卡 ID → 角色名（§57.4）：行动流水已改到**战役层**，
 * 行动者 / 目标存的是 `campaignCharacterId`，名字从 `board.characters` 取。
 */
function campaignCharacterName(campaignCharacterId: string | null): string {
  if (!campaignCharacterId) {
    return '—'
  }
  const char = characters.value.find((c) => c.campaignCharacterId === campaignCharacterId)
  return char?.characterName ?? campaignCharacterId
}

function fmtTime(value: string | null | undefined): string {
  return value ? new Date(value).toLocaleTimeString() : '—'
}

function nz(value: number | null | undefined): string {
  return value === null || value === undefined ? '—' : String(value)
}

/** 一条行动流水的「细节」列：按类型给最有信息量的那几项。 */
/** 技能 / 物品名（批次 120）：历史读口已批量补名；旧数据 / 即时回执没有名字时退回 id。 */
function definitionNameOf(name: string | null | undefined, id: string | null | undefined, fallback: string): string {
  return name || id || fallback
}

/** 命中 / 骰值 / 最终伤害（2026-12-15 改口径）：「骰值 ≥ 命中值」命中，20 恒大成功。 */
function hitDetailOf(action: CampaignActionView): string {
  const critical = action.hitRoll === 20
  const hitWord = critical ? '大成功' : action.isHit === 1 ? '命中' : action.isHit === 0 ? '未命中' : '—'
  const dice =
    action.hitRoll !== null && action.hitRoll !== undefined
      ? `骰 ${action.hitRoll} ${action.isHit === 1 ? '≥' : '<'} 命中值 ${nz(action.hitValue)}`
      : ''
  if (action.isHit === 1) {
    return `${hitWord}${dice ? `（${dice}）` : ''}：伤害 ${displayDamageValue(action.damageValue)}（生命 ${nz(action.healthBefore)} → ${nz(action.healthAfter)}）`
  }
  if (action.isHit === 0) {
    return `${hitWord}${dice ? `（${dice}）` : ''}：不扣生命`
  }
  return '命中信息缺失（历史行）'
}

function detailOf(action: CampaignActionView): string {
  if (action.actionType === 'SAY') {
    return action.sayText ?? '（空）'
  }
  if (action.actionType === 'MOVE') {
    return action.staminaCost === null ? '' : `消耗体力 ${action.staminaCost}`
  }
  if (action.actionType === 'ITEM_USE') {
    // 批次 120：物品使用也把物品名写进行动记录。
    return `使用「${definitionNameOf(action.itemName, action.itemId, '物品')}」：生命 ${nz(action.healthBefore)} → ${nz(action.healthAfter)}`
  }
  if (action.actionType === 'SKILL_CAST') {
    // 批次 119：SKILL_CAST 已合并伤害——记录最终伤害；批次 120：补技能名与命中值 / 骰值。
    const skill = `技能「${definitionNameOf(action.skillName, action.skillId, '技能')}」`
    if (action.isHit === 1 || action.isHit === 0) {
      return `${skill}：${hitDetailOf(action)}`
    }
    return `${skill}：施放技能（只施加增益）`
  }
  if (action.actionType === 'SKILL_DAMAGE') {
    return `技能「${definitionNameOf(action.skillName, action.skillId, '技能')}」：${hitDetailOf(action)}`
  }
  if (action.actionType === 'WEAPON_DAMAGE') {
    return `武器「${definitionNameOf(action.itemName, action.itemId, '空手')}」：${hitDetailOf(action)}`
  }
  return ''
}

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '参数不合法（坐标 / 对话文本 1~100 字 / 目标必填）'
    // 批次 147 / 契约 §139：每个角色每回合只能说一次（后端 409 / 40969）
    case 40969:
      return SAY_ONCE_HINT
    case 40009:
      return '目标格不可通行'
    case 40300:
      return '需要店家（或管理员）账号'
    case 40406:
      return '角色卡不可见（不是卡主）：读不到它的体力 / 物品 / 技能'
    case 40410:
      return '这张图上还没有该角色的位置记录'
    case 40411:
      return '战役不存在，或你不是它的店家 / 成员'
    case 40414:
      return '目标不在本战役在用角色卡里'
    case 40913:
      return '目标格已经有别的角色了'
    case 40915:
      return '体力点不足，走不进这一格'
    case 40917:
      return '这场战斗已经结束'
    case 40948:
      return '还没轮到这个角色行动（严格回合：按先手顺序轮流，每人每回合 1 次行动）'
    case 40949:
      return '目标超出距离（物品使用距离 / 技能释放距离 / 武器攻击距离；切比雪夫距离口径，可对自己使用）。释放距离 / 使用距离为 0 时只允许自己所在格（只可以作用于自身）'
    // （契约 §64.6）：旧的「站位」写口只允许**同图移动**，跨图换位必须走主持人「换章落位」
    case 40953:
      return '跨章节换位请用主持人的「换章落位」（会消耗该角色本回合）'
    case 40909:
    case 40910:
    case 40911:
      return '进出建筑必须经过出入口，不能凭空穿墙'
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

// ---------- 读 ----------

let boardSeq = 0

/**
 * 读桌面聚合（此后起可指定**看哪一章**）。
 *
 * 参数口径：**默认用 {@link selectedChapterNo}**（刷新 / 行动后重拉 / 换章都走这条）。
 * - 跟随模式（{@link chapterSelection} = `AUTO`）→ `selectedChapterNo` 为 `null`，
 *   **不传 `chapterNo`**：由后端按「当前回合行动者所在地图（找不到回退当前进度章节）」解析，
 *   所以换行动者后重拉就自动换图；这里**绝不把响应 `chapterNo` 写回选择**（否则「跟随」会退化成手动）。
 * - 手动模式 → 一直带用户选的章号，刷新不丢选择（契约 §64.4）。
 */
async function loadBoard(): Promise<void> {
  const id = campaignId.value
  if (!id) {
    return
  }
  const seq = ++boardSeq
  loading.value = true
  try {
    const data = await campaignApi.board(id, selectedChapterNo.value, fogPreviewOn.value)
    if (seq !== boardSeq) {
      return
    }
    board.value = data
    // （批次 148 / 契约 §140.4）玩家视角：把本次可见格写进探索记忆（幂等；失败不阻断桌面）。
    if (!shopMode.value && data.mapId) {
      void campaignApi.exploreVision(id, data.mapId).catch(() => undefined)
    }
    // 批次 85：**不**把 `data.chapterNo` 写回 `chapterSelection`——它是「本次展示的地图所在章节」，
    // 跟随模式下随行动者变；写回会把默认项「跟随行动者」固化成手动第 N 章。
    errorText.value = ''
  } catch (e) {
    if (seq !== boardSeq) {
      return
    }
    board.value = null
    errorText.value = errText(e)
  } finally {
    if (seq === boardSeq) {
      loading.value = false
    }
  }
  // ：board 一到位就预载行动者持有物品——「攻击」按钮的可用性取决于
  // 「已装备武器的 attackRange」，不能等用户先点开物品 / 攻击模式才去读武器。
  // 对话记录与行动记录同源同刷：首屏、换图、行动后重拉以及 AI 托管轮询都走这里。
  // 此前只在 AI 轮询 / 打开大窗时拉对话，导致刷新页面后「行动记录有对话、对话记录仍为 0」。
  await Promise.all([refreshStamina(), loadActions(), loadActorItems(), loadDialogues()])
  // D183：店家模式下预载「启用中的物品定义」，主持人面板【发放物品】的可用性依赖它。
  // 失败不阻断桌面（只在弹窗里提示）；玩家侧不白读。
  if (shopMode.value && board.value) {
    try {
      grantItemDefinitions.value = await itemApi.list({ status: 'ENABLED' })
    } catch {
      grantItemDefinitions.value = []
    }
  }
  syncAiPolling()
}

/**
 * 桌面头部「章节」下拉：选项文案 = `第 N 章 · 章节名`，无图的章补 `（暂无地图）`。
 *
 * 为什么无图的章也要列出来（而不是禁用）：契约 §64.2 明确「无图的章仍可切，只是桌面为空」，
 * 切过去显示「这一章还没有地图」空态**不是错误**——主持人正是要能确认"下一章还没画图"。
 */
function chapterOptionLabel(chapter: BoardChapterView): string {
  return `第 ${chapter.chapterNo} 章 · ${chapter.chapterName}${chapter.hasMap ? '' : '（暂无地图）'}`
}

/** 切章：改选择 → 重新拉 `/board`（画布 / 行动记录 / 体力一起重读；跟随 / 手动两种模式都走这条）。 */
function onChapterChange(): void {
  // 换章 = 换地图：上一章的移动预览（路径 / 可达格 / 确认条）必须清掉，否则会被画到新图上
  resetPanel()
  clearHint()
  void loadBoard()
}

/**
 * 行动流水（契约 §57.4）：读口在战役层
 * `/campaigns/{id}/actions`——**无进行中战斗时也有记录**（回合与行动都归战役层）。
 *
 * 批次 146（契约 §138.3）起带可选 `roundNo` / `keyword`：只读 {@link appliedActionQuery}，
 * 不再接受临时输入（见那个 ref 的注释：后台重拉不能改用户没提交的筛选）。
 */
async function loadActions(): Promise<void> {
  actionsLoading.value = true
  actionsError.value = ''
  const query = appliedActionQuery.value
  const keyword = query.keyword.trim()
  try {
    if (query.roundNo === null && !keyword) {
      // 没有筛选 = 这一次返回就是全量，两个 ref 指向同一份（不重复请求）
      const all = (await campaignApi.actions(campaignId.value)) ?? []
      actions.value = all
      actionsAll.value = all
    } else {
      // 有筛选：列表用筛选结果，判定用全量（见 `actionsAll` 的注释）
      const [filtered, all] = await Promise.all([
        campaignApi.actions(campaignId.value, {
          roundNo: query.roundNo ?? undefined,
          keyword: keyword || undefined
        }),
        campaignApi.actions(campaignId.value)
      ])
      actions.value = filtered ?? []
      actionsAll.value = all ?? []
    }
  } catch (e) {
    actions.value = []
    actionsAll.value = []
    actionsError.value = errText(e)
  } finally {
    actionsLoading.value = false
  }
}

/** 点「查询」：把输入框抄成生效条件再重拉（空值 = 不传，回到全量）。 */
function queryActions(): void {
  appliedActionQuery.value = {
    // el-select 的 `clearable` 清空后回的是 `undefined`（不是 `null`），
    // 这里统一收敛成 `null`，否则「空态文案」的判空会把 undefined 当成「有筛选」。
    roundNo: actionRoundFilter.value ?? null,
    keyword: actionKeyword.value.trim()
  }
  void loadActions()
}

/** 点「重置」：清空输入框与生效条件，再按全量重拉。 */
function resetActionQuery(): void {
  actionRoundFilter.value = null
  actionKeyword.value = ''
  appliedActionQuery.value = { roundNo: null, keyword: '' }
  void loadActions()
}

/**
 * 读对话记录（契约 §138.3）。筛选口径与行动记录一致：只读生效快照，点「查询 / 重置」才变。
 *
 * 出错时**清空列表并保留错误文案**（与行动流水同一纪律）：宁可显示「读不到」也不留上一批残留行，
 * 否则用户会以为「筛选后还是这些」是筛选没生效。
 */
async function loadDialogues(): Promise<void> {
  dialogueLoading.value = true
  dialogueError.value = ''
  const query = appliedDialogueQuery.value
  try {
    dialogues.value =
      (await campaignApi.dialogues(campaignId.value, {
        roundNo: query.roundNo ?? undefined,
        characterId: query.characterId || undefined,
        keyword: query.keyword.trim() || undefined
      })) ?? []
  } catch (e) {
    dialogues.value = []
    dialogueError.value = errText(e)
  } finally {
    dialogueLoading.value = false
  }
}

/** 打开「对话」弹窗：每次打开都按当前生效条件重拉（关闭期间可能又有新对话）。 */
function openDialogueDialog(): void {
  dialogueVisible.value = true
  void loadDialogues()
}

/** 弹窗内「查询」。 */
function queryDialogues(): void {
  appliedDialogueQuery.value = {
    // 同 {@link queryActions}：清空后的 `undefined` 一律收敛成 `null` / 空串。
    roundNo: dialogueRoundFilter.value ?? null,
    characterId: dialogueRoleFilter.value ?? '',
    keyword: dialogueKeyword.value.trim()
  }
  void loadDialogues()
}

/** 弹窗内「重置」。 */
function resetDialogueQuery(): void {
  dialogueRoundFilter.value = null
  dialogueRoleFilter.value = ''
  dialogueKeyword.value = ''
  appliedDialogueQuery.value = { roundNo: null, characterId: '', keyword: '' }
  void loadDialogues()
}

/**
 * 从 `/board` 里取某张卡的体力（**首选来源**，交付期追加、Lead 已批准）。
 *
 * 为什么必须优先读它：`GET /characters/{id}/position` 只给**卡主**（非卡主 `40302` /
 * `40406`），店家替 NPC 行动、或要看到「玩家卡轮到时可走到哪」时就永远没有高亮。
 * 战斗内优先取参战者块（那是本场地图上的真值），否则取角色块。
 *
 * 返回 `undefined` = board 里**没有这个字段**（后端还没落地）→ 调用方走位置接口兜底；
 * 返回 `null` = 字段在但值为空（没有该卡的体力列）→ 同样兜底。
 */
function boardStaminaOf(campaignCharacterId: string): number | null | undefined {
  const char = characters.value.find((c) => c.campaignCharacterId === campaignCharacterId)
  if (char && char.staminaPoint !== undefined) {
    return char.staminaPoint
  }
  return undefined
}

/**
 * 从 `/board` 里取某张卡的体力**上限**（契约 §60.1 第 2 条）。
 *
 * 注意它已经是**推导值**（`等级 × 2 + 有效敏捷`），不是 `T_CHARACTER.max_stamina_point` 落点列；
 * 前端只显示、不再自己算一遍公式（两处算法就是两个真源）。取值优先级与 {@link boardStaminaOf} 相同：
 * 战斗内先取参战者块，否则取角色块。
 */
function boardMaxStaminaOf(campaignCharacterId: string): number | null | undefined {
  const char = characters.value.find((c) => c.campaignCharacterId === campaignCharacterId)
  if (char && char.maxStaminaPoint !== undefined) {
    return char.maxStaminaPoint
  }
  return undefined
}

/**
 * 行动面板头部显示的体力（契约 §60.1 第 4 条：体力数值从最右侧移到面板头部，含 当前 / 上限）。
 *
 * 真值优先级：**当前移动者**（`actorStamina` / `actorMaxStamina`，移动判定用的那一对）→
 * 面板绑定那张卡的 board 值。第二段兜底只为了让"还没放位 / 读不到位置"时头部不至于空着。
 */
const staminaDisplay = computed<{ current: number | null; max: number | null }>(() => {
  // 2026-11-24 用户反馈：店家亲手切到别的卡查看时，头部体力跟着**正在查看的卡**走（否则名字换了、体力还是行动者的）。
  const picked = userPickedViewRole.value ? viewedBoardCharacter.value : null
  if (picked && picked.staminaPoint !== undefined) {
    return { current: picked.staminaPoint ?? null, max: picked.maxStaminaPoint ?? null }
  }
  if (actorStamina.value !== null) {
    return { current: actorStamina.value, max: actorMaxStamina.value }
  }
  const panelChar = panelBoardCharacter.value
  if (panelChar && panelChar.staminaPoint !== undefined) {
    return { current: panelChar.staminaPoint ?? null, max: panelChar.maxStaminaPoint ?? null }
  }
  return { current: null, max: null }
})

/**
 * 读行动者的剩余体力（可达格 BFS 的唯一输入）。
 *
 * 两级来源（顺序不可颠倒）：
 * 1. **`/board` 里自带的 `staminaPoint`**——店家 / 玩家都拿得到，这是正常路径；
 * 2. 兜底 `GET /characters/{id}/position?mapId=`（只有**卡主**能读）；board 没带这个字段时
 *    （老后端 / 字段还没落地）才走这里。
 *
 * 两级都读不到就**不算可达格**并说明一句——绝不拿"默认满体力"去猜（那会高亮一堆走不到的格子）。
 */
async function refreshStamina(): Promise<void> {
  actorStamina.value = null
  actorMaxStamina.value = null
  staminaNote.value = ''
  const char = moverCharacter.value
  if (!char || !mapId.value) {
    return
  }

  // ---- 第一级：board（店家也能读到玩家卡 / NPC 的体力；此后起上限也是推导值）----
  const fromBoard = boardStaminaOf(char.campaignCharacterId)
  if (typeof fromBoard === 'number') {
    actorStamina.value = fromBoard
    const maxFromBoard = boardMaxStaminaOf(char.campaignCharacterId)
    actorMaxStamina.value = typeof maxFromBoard === 'number' ? maxFromBoard : null
    return
  }

  // ---- 第二级：位置接口（仅卡主可见）----
  try {
    const position = await positionApi.get(char.characterId, mapId.value)
    actorStamina.value = position.staminaPoint ?? null
    actorMaxStamina.value = position.maxStaminaPoint ?? null
    if (actorStamina.value === null) {
      staminaNote.value = '这一格没读到体力点数：可达格不显示（仍可直接点格移动，判定在后端）。'
    }
  } catch (e) {
    if (e instanceof ApiError && (e.code === 40406 || e.code === 40410)) {
      staminaNote.value =
        '读不到该角色的剩余体力（位置数据只对卡主可见，且桌面聚合还没带体力字段）：可达格暂不显示；' +
        '点格子仍会发出移动，是否走得由后端判（不可通行 40009 / 同格占用 40913 / 体力不足 40915）。'
    } else {
      staminaNote.value = `读不到剩余体力：${errText(e)}`
    }
  }
}

/**
 * 读行动者的持有物品（「物品」与「攻击」两个模式共用；此后起 board 到手即预载）。
 *
 * ⚠️ **权限边界不是页面故障**（§26.3）：玩家卡的持有物品**只有卡主本人能读**（`40406`）。
 * 店家替玩家卡行动时读不到 → 只在面板里说清「按空手结算」，**不弹页面级错误条**：
 * 否则「空手攻击」这条合法路径在玩家卡上根本点不下去（与战斗台同一条口径）。
 *
 * ## 修（用户实测：移动后「攻击」按钮变灰）
 *
 * 旧实现有两条互相叠加的错：
 * 1. 每次行动后 `resetPanel()` 清掉 `selectedWeaponItemId`；
 * 2. 持有物品只在「进入 item / attack 模式」时才加载。
 * → 移动一次后武器选择没了、也没有候选，`attackRange` 回落成「空手 1 格」，
 * 目标在 2 格内时 `canAttack=false`，按钮灰。
 *
 * 现在的口径：
 * - **同一张卡**的武器选择跨行动保留（`selectedWeaponItemId` 只在换卡 / 武器被卸下时丢）；
 * - 加载后**总是补默认第一件已装备武器**（不再限定 attack 模式）——攻击按钮的距离判定
 *   在"没点任何模式"时也要按当前武器算；
 * - 用户亲手选过「空手」（值 `''`）就不再被默认值覆盖（空手是合法选择）；
 * - 换了行动者 → 先丢弃上一张卡的武器选择，再按新卡补默认。
 */
async function loadActorItems(): Promise<void> {
  // 契约 §1.2：按**面板行动者**取 characterId——先手未结算 / 无战斗时它回落到我的卡，
  // 否则「物品 / 攻击」在无战斗时永远是空候选。
  const char = panelActor.value
  const seq = ++itemsSeq
  selectedItemId.value = ''
  if (!char) {
    actorItems.value = []
    selectedWeaponItemId.value = ''
    weaponSelectionTouched.value = false
    itemsOwnerCampaignCharacterId.value = ''
    itemsNote.value = ''
    return
  }
  itemsLoading.value = true
  try {
    // （批次 140 修复 / D161 契约 §130.5）：**战役内必须读镜像副本**。
    // 之前这里只传 characterId → 读实际卡物品；而使用 / 施放的扣减写的是副本表，
    // 于是「背包显示 3 件、用掉一件后仍显示 3 件」（冒烟 121 / 123 实测）。
    // 传 campaignCharacterId 与后端 `list(characterId, campaignCharacterId)` 的镜像分支对齐。
    const data = await characterItemApi.list(char.characterId, char.campaignCharacterId)
    if (seq !== itemsSeq) {
      return // 换人太快：这次回包已经过期（后发起的请求胜出）
    }
    actorItems.value = data?.items ?? []
    // 换了行动者：上一张卡的武器选择必须失效（不能把 A 的武器攻击距离用到 B 身上）
    if (itemsOwnerCampaignCharacterId.value !== char.campaignCharacterId) {
      selectedWeaponItemId.value = ''
      weaponSelectionTouched.value = false
    }
    itemsOwnerCampaignCharacterId.value = char.campaignCharacterId
    // 选中的武器已不在候选里（被卸下 / 换卡）→ 清掉，让下面的默认补位生效
    if (
      selectedWeaponItemId.value &&
      !weaponOptions.value.some((row) => row.characterItemId === selectedWeaponItemId.value)
    ) {
      selectedWeaponItemId.value = ''
      weaponSelectionTouched.value = false
    }
    // ：目标过滤要用「消耗品的使用距离 / 武器的攻击距离」——持有列表不带这两个字段，
    // 读一次定义补上（只读、只补当前候选；失败按默认 1，不阻断面板）。
    void ensureItemRanges([...itemOptions.value, ...weaponOptions.value])
    // ：**总是**补默认第一件已装备武器（不只 attack 模式）——见本函数头部注释。
    // 选「空手」= select 值 ''，用户显式选过就不覆盖。
    if (!selectedWeaponItemId.value && !weaponSelectionTouched.value && weaponOptions.value.length > 0) {
      selectedWeaponItemId.value = weaponOptions.value[0].characterItemId
    }
  } catch (e) {
    if (seq !== itemsSeq) {
      return
    }
    actorItems.value = []
    // 读不到持有物品 = 不知道武器 → 按空手结算（保留这一明确语义，不猜武器）
    selectedWeaponItemId.value = ''
    weaponSelectionTouched.value = false
    itemsOwnerCampaignCharacterId.value = char.campaignCharacterId
    if (e instanceof ApiError && (e.code === 40406 || e.code === 40302)) {
      itemsNote.value =
        '读不到该行动者身上的装备（玩家卡的持有物品只有卡主本人能读，§26.3）：' +
        '本面板按「空手」结算；要选武器请让卡主自己操作。'
    } else {
      panelError.value = errText(e)
    }
  } finally {
    if (seq === itemsSeq) {
      itemsLoading.value = false
    }
  }
}

/** 读行动者的技能清单（只有「技能」模式需要；：按面板行动者取 characterId）。 */
async function loadActorSkills(): Promise<void> {
  const char = panelActor.value
  selectedSkillId.value = ''
  actorSkills.value = []
  if (!char) {
    return
  }
  skillsLoading.value = true
  // 冷却与技能清单并行读（都是行动者维度的只读请求，互不依赖）
  void loadSkillCooldowns()
  try {
    // （批次 141 / D163，契约 §130.5 / 业务规则 §77 R5）：战役内必须读**技能 / 天赋镜像副本**。
    // 与物品那条同一口径：使用时扣的是副本行（技能消耗 / 冷却按战役副本），读实际卡会两边不一致。
    const data = await characterAbilityApi.get(char.characterId, char.campaignCharacterId)
    actorSkills.value = data?.skills ?? []
    // ：技能释放距离在**定义**上（`T_SKILL.use_range`），已装配列表不带 → 读一次补上
    void ensureSkillRanges(skillOptions.value)
  } catch (e) {
    actorSkills.value = []
    panelError.value = errText(e)
  } finally {
    skillsLoading.value = false
  }
}

/**
 * 读**行动者**的技能冷却（`GET /api/campaigns/{campaignId}/characters/{id}/skill-cooldowns`）。
 *
 * 只按后端查询结果禁选技能 / 禁确认按钮，**不做本地推算**；读失败不挡施放（后端仍会回 40965），
 * 只在面板上给一句说明。与 {@link loadActorSkills} 并行发起，两件都是行动者维度的读。
 */
async function loadSkillCooldowns(): Promise<void> {
  const actorId = actorCampaignCharacterId.value
  const seq = ++skillCooldownsSeq
  skillCooldowns.value = []
  skillCooldownsNote.value = ''
  if (!actorId) {
    return
  }
  skillCooldownsLoading.value = true
  try {
    const data = await campaignCharacterApi.skillCooldowns(campaignId.value, actorId)
    if (seq !== skillCooldownsSeq) {
      return
    }
    skillCooldowns.value = data?.cooldowns ?? []
  } catch (e) {
    if (seq !== skillCooldownsSeq) {
      return
    }
    skillCooldowns.value = []
    skillCooldownsNote.value = `读不到技能冷却（${errText(e)}）：冷却中的技能后端仍会拦（40965）`
  } finally {
    if (seq === skillCooldownsSeq) {
      skillCooldownsLoading.value = false
    }
  }
}

/** 冷却中行按 `skillId` 索引（面板按技能定义 id 查，不遍历数组）。 */
const skillCooldownMap = computed<Map<string, CampaignSkillCooldownView>>(() => {
  const map = new Map<string, CampaignSkillCooldownView>()
  for (const row of skillCooldowns.value) {
    if (row?.skillId) {
      map.set(row.skillId, row)
    }
  }
  return map
})

/** 某技能还需等几个回合（0 = 不在冷却中 / 可施放）。 */
function cooldownRemainingOf(skillId: string): number {
  return skillCooldownMap.value.get(skillId)?.remainingRounds ?? 0
}

/** 技能下拉文案：冷却中的追加「· 冷却中（还需 N 回合）」（对应选项同时 disabled）。 */
function skillOptionLabel(skill: CharacterSkillView): string {
  const base = skill.skillName ?? skill.skillId
  const remaining = cooldownRemainingOf(skill.skillId)
  return remaining > 0 ? `${base} · 冷却中（还需 ${remaining} 回合）` : base
}

/** 面板上的冷却汇总（有冷却行才显示；含「第 N 回合可再施放」）。 */
const skillCooldownSummary = computed(() => {
  if (skillCooldowns.value.length === 0) {
    return ''
  }
  const parts = skillCooldowns.value.map(
    (row) =>
      `${row.skillName || row.skillId}（还需 ${row.remainingRounds} 回合，第 ${row.readyRoundNo} 回合可再施放）`
  )
  return `冷却中：${parts.join('、')}`
})

/** 选中技能仍在冷却中时的禁用原因（按钮禁用 + 文案，不做无声禁用）。 */
const selectedSkillCooldownReason = computed(() => {
  const skill = skillOptions.value.find((row) => row.characterSkillId === selectedSkillId.value)
  if (!skill) {
    return ''
  }
  const row = skillCooldownMap.value.get(skill.skillId)
  if (!row || row.remainingRounds < 1) {
    return ''
  }
  return `该技能冷却中（还需 ${row.remainingRounds} 回合，第 ${row.readyRoundNo} 回合才能再施放）：换一个技能，或推进到该回合。`
})
const selectedSkillOnCooldown = computed(() => selectedSkillCooldownReason.value !== '')

// ---------- 行动 ----------

/**
 * 关掉当前模式并清掉**选择态**。
 *
 * ⚠️ 这里**不清 `panelHint`**：它是"上一次行动的回执"（如「已移动到 (2,4)，消耗体力 1」）。
 * 行动成功后先写 hint 再复位面板，如果复位把 hint 抹掉，用户就看不到任何结果——
 * 只有 `setMode`（用户主动换模式）才清 hint。`panelError` 同理清（错误是"这一次"的）。
 *
 * ⚠️ **：不再清 `selectedWeaponItemId`。** 攻击距离 = 已装备武器的 `attackRange`，
 * 每次行动都清掉武器选择会让距离回落成「空手 1 格」——用户实测「移动后攻击按钮变灰」就是这条。
 * 武器选择改由 {@link loadActorItems} 在「换卡 / 武器被卸下」时清理，其余行动之间保留。
 */
function resetPanel(): void {
  mode.value = 'none'
  selectedItemId.value = ''
  selectedSkillId.value = ''
  selectedTargetId.value = ''
  sayText.value = ''
  // D183：赠予面板的选择态也是一次性的（行动结束清掉，避免下次带着旧目标 / 旧数量）
  giveTargetId.value = ''
  giveItemId.value = ''
  giveQuantity.value = 1
  panelError.value = ''
  // ：换模式 / 行动结束都要把「移动路径预览」一起清掉，否则高亮会留在画布上
  pendingMove.value = null
  // 契约 §76.5：释放点也是一次性选择（不落库）——行动结束 / 换模式都回到「跟随目标角色」
  releasePoint.value = null
}

/** 拉一次新数据前先把上一轮的回执清掉（避免旧回执挂在新数据上）。 */
function clearHint(): void {
  panelHint.value = ''
}

/**
 * 切换行动模式（契约 §1.3：闸门**按模式判**）。
 *
 * - **六类动作统一先过 {@link actorOperable}**——`panelEnabled` 只决定按钮亮不亮，不再拿来放行：
 *   否则「`turn_order` 已结算、当前是别人的卡」时 `panelActor` 非空（按钮亮）但不可操作，
 *   移动会借这个口子真的发出请求（批次 77 起统一走战役层 MOVE，后端仍有回合 / 权限闸门）。
 * - `move` 在可操作之上再要求行动者**在图上**（{@link moverPosition} 有行列），否则先让用户用
 *   「站位」放位；旧实现用 `actorOperable` 拦一切，于是「移动」按钮亮着、点下去却报「当前不能行动」。
 * - `item` / `skill` / `say` / `attack` 同样只要 `actorOperable`（不变）。
 */
function setMode(next: PanelMode): void {
  if (next !== 'none') {
    // 契约 §1.3：六类动作统一要 `actorOperable`（`panelEnabled` 只决定按钮亮不亮）
    if (!actorOperable.value) {
      // 契约 §75.4 第 2 条：鬼魂态给专用提示，别混成「还没轮到你」
      ElMessage.warning(
        ghostActor.value ? GHOST_ONLY_END_TURN_HINT : (panelBlockedReason.value || '当前不能行动')
      )
      return
    }
    if (next === 'move') {
      const pos = moverPosition.value
      if (pos.rowNo === null || pos.colNo === null) {
        ElMessage.warning('这张卡还没放到图上：等主持人安排站位（换章落位）后再移动')
        return
      }
    }
    if (next === 'give' && !canGive.value) {
      ElMessage.warning(gaveThisRound.value ? GIVE_ONCE_HINT : (panelBlockedReason.value || '当前不能赠予'))
      return
    }
  }
  panelError.value = ''
  panelHint.value = ''
  selectedTargetId.value = ''
  // D183：进入赠予面板前重置一次性选择态，并即时刷新行动者背包（Held 行）
  if (next === 'give') {
    giveTargetId.value = ''
    giveItemId.value = ''
    giveQuantity.value = 1
    void loadActorItems()
  }
  // ：换模式 = 放弃当前路径预览（画布高亮必须跟着清）
  pendingMove.value = null
  // 契约 §76.5：释放点是一次性选择，换模式即回到「跟随目标角色」
  releasePoint.value = null
  if (mode.value === next) {
    mode.value = 'none'
    return
  }
  mode.value = next
  if (next === 'move') {
    panelHint.value =
      '绿色的格子是本回合能走到的地方（8 邻 / 允许斜走，按剩余体力与地形消耗算）；点一格先预览路径（蓝色），再在下方确认。'
    void refreshStamina()
  }
  if (next === 'item') {
    // 契约 §76.5 / §79.1：物品模式点画布任意格 = 选释放点；点棋子仍能选目标
    panelHint.value =
      '绿色 = 可释放格（距行动者不超过使用距离，只有这些格能当释放点）；' +
      '橙色 = 作用范围（以释放点为中心，缺省跟随目标角色）；面板会列出范围内的角色（含施放者、不分敌我）。' +
      '点画布任意格可另选释放点，点棋子仍能选目标。'
  }
  if (next === 'skill') {
    // 契约 §109 / 批次 118：范围技能不选目标角色（只点施放点）；单体技能只选目标角色
    panelHint.value =
      '绿色 = 可释放格（距行动者不超过释放距离）；橙色 = 作用范围（以释放点为中心、按「作用距离」算）。' +
      '范围技能不选目标角色：点地图格（或棋子所在格）选施放点；单体技能只能选角色作为施放目标，不能选地图格。'
  }
  if (next === 'item' || next === 'attack') {
    void loadActorItems()
  }
  if (next === 'skill') {
    void loadActorSkills()
  }
  if (next === 'give') {
    panelHint.value =
      '把行动者身上的一件持有物赠给另一位角色（算一次行动，每回合最多一次）。' +
      '只能选 8 邻内的角色；后端还会校验视野、同建筑 / 都在室外与背包容量——不满足时会拒绝。'
  }
}

/** 执行一次战斗内行动：统一 loading / 报错 / 重读（写成功后桌面真值必须重拉）。 */
async function runAction(fn: () => Promise<void>): Promise<void> {
  acting.value = true
  panelError.value = ''
  try {
    await fn()
  } catch (e) {
    panelError.value = errText(e)
    ElMessage.error(panelError.value)
  } finally {
    acting.value = false
  }
}

/**
 * 发一次回合动作（契约 §58）：动作唯一入口在战役层，战斗只作为上下文
 * 请求体字段见 {@link campaignApi.act}（`actorCampaignCharacterId` 等字段名不变）。
 *
 * 批次 77 / 契约 §2：`pathCells` = **途经格**（不含起点、含终点，顺序 = 行走顺序），仅 MOVE 使用；
 * 后端校验后以它为准（允许比最短路径更长的合法绕行），缺省时后端按 8 邻最短路径算（AI / 旧调用方兼容）。
 */
/** 释放点请求字段（契约 §76.2）：选了释放点才带、**必须成对**；「跟随目标角色」时一个都不带。 */
function releasePayload(): { releaseRowNo?: number; releaseColNo?: number } {
  const point = releasePoint.value
  return point ? { releaseRowNo: point.rowNo, releaseColNo: point.colNo } : {}
}

async function submitAction(body: {
  actionType:
    | 'MOVE'
    | 'ITEM_USE'
    | 'SKILL_CAST'
    | 'SKILL_DAMAGE'
    | 'WEAPON_DAMAGE'
    | 'SAY'
    | 'END_TURN'
    | 'GIVE_ITEM'
    | 'EXPLORE'
  actorCampaignCharacterId: string
  toRowNo?: number
  toColNo?: number
  /** 批次 77：MOVE 的途经格（不含起点、含终点）。 */
  pathCells?: Array<{ rowNo: number; colNo: number }>
  targetCampaignCharacterId?: string
  skillId?: string
  characterItemId?: string
  /** D183 / GIVE_ITEM：赠予数量（可堆叠 1..源行数量；不可堆叠固定 1）。 */
  quantity?: number
  /** 契约 §39.6：物品消耗行指定扣哪一件（仅 SKILL_CAST）。 */
  costItems?: { skillCostId: string; characterItemId: string }[]
  sayText?: string
  /** 契约 §76.2：释放点（成对、可空；只对 ITEM_USE / SKILL_CAST / SKILL_DAMAGE 生效）。 */
  releaseRowNo?: number
  releaseColNo?: number
  hosting?: boolean
}): Promise<CampaignActionView> {
  // （§57.4）：动作一律发到**战役层**端点；战斗内动作由服务端按「本战役进行中的战斗」判定，
  return campaignApi.act(campaignId.value, body)
}

/** 本次行动的**行动者 campaignCharacterId**（战斗内 = 当前行动者；无战斗 = 面板行动者 `panelActor`，
 *  契约 §1.2：先手未结算时它回落到我可操作的那张卡，动作才发得出去）。 */
const actorCampaignCharacterId = computed(() => panelActor.value?.campaignCharacterId ?? '')

// 行动者变了（换回合 / 换卡）→ 冷却列表跟着换；不在技能模式时不白读（进技能模式会再读一次）。
watch(actorCampaignCharacterId, () => {
  if (mode.value === 'skill') {
    void loadSkillCooldowns()
  }
})

/**
 * 移动模式点目标格（契约 §59.1 第 4 条）：**先算最短路径 → 画布高亮 → 面板内二次确认**；
 * 确认后才发请求——**批次 77 起一律** `POST /campaigns/{id}/actions`（MOVE），无战斗也走这里。
 *
 * 三条纪律：
 * 1. **体力门槛与可达格同一口径**：体力 ≤ 0 时不能移动（契约没有「免费移动」）；路径消耗 > 剩余体力
 *    时先提示，不发必然 `40915` 的请求；
 * 2. **路径由前端算**（契约 §59.3：后端不下发路径，只结算总消耗）；后端仍是唯一判定方；
 *    批次 77 起前端把这条路径作为 `pathCells` 上送，后端校验后**以它为准**；
 * 3. **点一个没高亮的格子也照算路径**（可达格只是提示，§54.13 末条）——反过来点不到就说明真没路。
 */
function prepareMove(rowNo: number, colNo: number): void {
  const pos = moverPosition.value
  if (pos.rowNo === null || pos.colNo === null) {
    ElMessage.warning('行动者还没有位置记录，没法算移动路径：先把它放到图上（「站位」）。')
    return
  }
  // （契约 §3 第 1 条，批次 76）：目标格站着**别的**角色 → 移动同格互斥（后端 `40913`），
  // 前端先把话说清楚，连路径都不算，更不出现确认条。放在这里（第一个判断）：
  // 无论体力够不够、地形通不通，「这一格有人」都是用户最该先知道的原因。
  const moverCampaignCharacterId = moverCharacter.value?.campaignCharacterId ?? ''
  const occupied = tokens.value.find(
    (token) =>
      token.rowNo === rowNo && token.colNo === colNo && token.campaignCharacterId !== moverCampaignCharacterId
  )
  if (occupied) {
    pendingMove.value = null
    ElMessage.warning(
      `(${rowNo}, ${colNo}) 已经有「${occupied.characterName ?? occupied.campaignCharacterId}」站着，` +
        '不能作为移动目标（同一格只能站一个角色）。'
    )
    return
  }
  if (pos.rowNo === rowNo && pos.colNo === colNo) {
    ElMessage.info(`行动者已经站在 (${rowNo}, ${colNo}) 这一格`)
    return
  }
  // （批次 163 / 契约 §153）**全雾格**先单独说清楚：后端会回 40973，
  // 文案必须与「没有可通行路径 / 被角色挡住」分开，否则用户不知道该先开视野。
  if (actorVisionGrid.value.enabled && !moveCellKnown(rowNo, colNo)) {
    pendingMove.value = null
    ElMessage.warning(`不能走到未探索的区域：(${rowNo}, ${colNo}) 还没见过，先让视野覆盖那里。`)
    return
  }
  const stamina = actorStamina.value
  if (stamina === null) {
    ElMessage.warning('读不到剩余体力，无法预览移动路径；点「刷新」后重试。')
    return
  }
  if (stamina <= 0) {
    ElMessage.warning('剩余体力为 0，不能移动（契约没有「免费移动」）。')
    return
  }
  const found = findPath({
    rowCount: rowCount.value,
    colCount: colCount.value,
    cells: travelCells.value,
    startRow: pos.rowNo,
    startCol: pos.colNo,
    targetRow: rowNo,
    targetCol: colNo,
    // 批次 163 / 契约 §153：未探索格也进 blocked（后端 40973），与可达格同一个入参
    blocked: moveBlockedKeys.value,
    // 批次 122：路径必须从出入口进出建筑（与后端 40909 / 40910 / 40911 同口径）
    buildings: canvasBuildings.value
  })
  if (!found) {
    pendingMove.value = null
    // （契约 §3 第 2 条，批次 76）：被别的角色挡住时**说清是谁挡的**。
    // 判法是「换成空 blocked 集再算一次」：还能算出路径 → 失败只因角色占位（否则就是真没路 / 越界 /
    // 地形不可通行，沿用原文案）。列出无阻挡最短路径上被占的格（最多 3 个，按路径顺序）。
    const free = findPath({
      rowCount: rowCount.value,
      colCount: colCount.value,
      cells: travelCells.value,
      startRow: pos.rowNo,
      startCol: pos.colNo,
      targetRow: rowNo,
      targetCol: colNo,
      blocked: new Set<string>()
    })
    if (free) {
      const blockers: string[] = []
      for (const step of free.path) {
        if (!occupiedKeys.value.has(cellKey(step.rowNo, step.colNo))) {
          continue
        }
        const token = tokens.value.find((t) => t.rowNo === step.rowNo && t.colNo === step.colNo)
        const name = token?.characterName ?? token?.campaignCharacterId ?? '角色'
        blockers.push(`「${name}」（第 ${step.rowNo} 行第 ${step.colNo} 列）`)
        if (blockers.length >= 3) {
          break
        }
      }
      if (blockers.length > 0) {
        ElMessage.warning(
          `路径被其他角色挡住：走不过${blockers.join('、')}；` +
            '这条路线绕不过去，可以先移开障碍角色或换个目标。'
        )
        return
      }
      // 批次 122：忽略建筑能找到直穿路径、但遵守建筑规则找不到 → 说明是「没走入口」。
      ElMessage.warning(
        '没有可通行路径：进出建筑必须经过出入口格（亮青色 ◆ 标记），不能穿墙。'
      )
      return
    }
    ElMessage.warning(
      `从 (${pos.rowNo}, ${pos.colNo}) 到 (${rowNo}, ${colNo}) 没有可通行的路径（不可通行 / 已被占 / 越界）。`
    )
    return
  }
  if (found.cost > stamina) {
    pendingMove.value = null
    ElMessage.warning(`体力不足：这条路径要消耗 ${found.cost} 点，剩余 ${stamina} 点。`)
    return
  }
  pendingMove.value = {
    fromRowNo: pos.rowNo,
    fromColNo: pos.colNo,
    rowNo,
    colNo,
    cost: found.cost,
    path: found.path
  }
}

/**
 * 确认移动（面板内确认条）：请求 → **移动动画**（棋子沿路径逐格移动）→ `loadBoard()` 拉真值。
 *
 * 动画放在 `loadBoard()` **之前**：服务端一写成功、`/board` 就会把棋子画到终点；先刷新再动画会
 * 变成「先瞬移、再倒着走」。所以顺序固定为「请求 → 动画 → 刷新」，动画期间保留路径高亮。
 *
 * **批次 77 / 契约 §4**：桌面移动**统一**走战役层 `POST /campaigns/{id}/actions`（`actionType = MOVE`），
 * 批次 65 局部 §1.6 的
 * 「无战斗走 `PUT /characters/{id}/position`」分支**已删除**——位置端点只服务站位 / 放位 / 离场 /
 * 地图编辑放移 NPC。
 *
 * 请求体把**途经格**作为 `pathCells` 上送（不含起点、含终点），后端校验后以它为准；
 * 回执里的 `triggeredBuffs` 是本次移动途经格触发的增减益（格实例不消耗，可反复触发）。
 */
async function confirmPendingMove(): Promise<void> {
  const pending = pendingMove.value
  if (!pending) {
    return
  }
  // 契约 §1.3：移动者与动画棋子都用 `moverCharacter`（无战斗时 = 面板行动者且在图上的那张），
  // 不再回落 `exploreActor`——否则会挪走图上站着的**另一张**卡。
  const mover = moverCharacter.value
  if (!mover) {
    return
  }
  const tokenId = mover.campaignCharacterId
  const animPath = pathCells.value
  await runAction(async () => {
    const action = await submitAction({
      actionType: 'MOVE',
      actorCampaignCharacterId: mover.campaignCharacterId,
      toRowNo: pending.rowNo,
      toColNo: pending.colNo,
      // `pending.path` 是 findPath 的返回值（不含起点、最后一项 = 目标格），正好是 pathCells 的口径。
      pathCells: pending.path.map((step) => ({ rowNo: step.rowNo, colNo: step.colNo })),
      hosting: hostingOnce.value || undefined
    })
    const toRowNo = action.toRowNo ?? pending.rowNo
    const toColNo = action.toColNo ?? pending.colNo
    let hintText =
      `已移动到 (${toRowNo}, ${toColNo})` +
      (action.staminaCost === null ? '' : `，消耗体力 ${action.staminaCost}`)
    // 契约 §4.2：途经格触发的增减益一并说清（没触发就不加这段）。
    // 批次 81（§78.1 / 业务规则 §35 R8）：无限回合（-1）显示「无限回合」，不能显示成「剩 -1 回合」。
    const triggered = action.triggeredBuffs ?? []
    if (triggered.length > 0) {
      const labels = triggered
        .map((buff) =>
          buff.remainingRounds === PERMANENT_ROUNDS
            ? `${buff.buffName ?? buff.buffId}（无限回合）`
            : `${buff.buffName ?? buff.buffId}（剩 ${nz(buff.remainingRounds)} 回合）`
        )
        .join('、')
      hintText += `；途经格触发增减益：${labels}`
    }
    // 先播动画（3D / 2D 两套渲染器都暴露 playMovePath），播完再拉真值
    await playMoveAnimation(tokenId, animPath)
    await loadBoard()
    pendingMove.value = null
    panelHint.value = hintText
    ElMessage.success(hintText)
    resetPanel()
  })
}

/**
 * 在两套渲染器里挑一个播移动动画（都用 `playMovePath(campaignCharacterId, path, msPerCell)`）。
 * 没有可用的渲染器句柄（还没挂载 / WebGL 失败）就跳过动画——真值刷新不受影响。
 */
async function playMoveAnimation(tokenId: string, cells: PathStep[]): Promise<void> {
  // `cells` 含起点（画高亮用）；动画只走「起点之后」的路径
  const animPath = cells.slice(1)
  if (!tokenId || animPath.length === 0) {
    return
  }
  const handle = activeRendererHandle()
  if (!handle || typeof handle.playMovePath !== 'function') {
    return
  }
  try {
    await handle.playMovePath(tokenId, animPath, 150)
  } catch {
    // 动画是纯视觉：失败不该把「服务端已成功的移动」报成错误
  }
}

interface MovePlayable {
  playMovePath?: (campaignCharacterId: string, path: PathStep[], msPerCell?: number) => Promise<void>
}

/** 渲染器视角重置接口：3D = 缩放 + 旋转 + 平移归位；2D = 缩放归位。 */
interface ViewResettable {
  resetView?: () => void
  resetZoom?: () => void
}

/** 图上「重置视角」按钮：把被拖曳 / 旋转 / 缩放过的地图恢复到最初状态。 */
function resetBoardView(): void {
  const raw = (use3d.value ? board3dRef.value : board2dRef.value) as ViewResettable | null
  if (!raw || typeof raw !== 'object') {
    return
  }
  if (typeof raw.resetView === 'function') {
    raw.resetView()
  } else if (typeof raw.resetZoom === 'function') {
    raw.resetZoom()
  }
}

/** 当前生效的渲染器句柄（默认 3D；回退 / 指定 2D 时用 2D）。 */
function activeRendererHandle(): MovePlayable | null {
  const raw = use3d.value ? board3dRef.value : board2dRef.value
  if (!raw || typeof raw !== 'object') {
    return null
  }
  return raw as MovePlayable
}

// ---------- D184：动作反馈队列编排与节流（页面层统一驱动；骰子之后、loadBoard 之前） ----------

/** 渲染器上的动作反馈接口（3D / 2D 同一契约）。 */
interface ActionFxBoardHandle {
  applyActionFxFrame?: (sample: ActionFxSample, plan?: ActionFxPlan) => void
  clearActionFx?: () => void
}

interface ActionFxJob {
  /** 原始完整计划（未按 reduced-motion 降级）。 */
  plan: ActionFxPlan
  label: string
  resolve: () => void
}

/**
 * 多个演出同时到达时**排队串行播放**：队列与时间轴都在页面层（各渲染器只按采样帧画，不抢播）。
 * 每个 job 播完（或跳过）才启动下一个；整段时长由 `planActionFx` 封顶在 1 秒量级。
 */
const actionFxQueue: ActionFxJob[] = []
/** 当前是否有动作表演在播（决定跳过 / 加速控制条是否显示）。 */
const actionFxActive = ref(false)
/** 播放速度倍率：1 = 原速，2 = 加速（玩家点「加速」切换）。 */
const actionFxSpeed = ref(1)
/** 当前表演的中文名（控制条文案）。 */
const actionFxKindText = ref('')
let actionFxRafId = 0
let actionFxJob: ActionFxJob | null = null
let actionFxPlayPlan: ActionFxPlan | null = null
/** 已消耗的有效时间（毫秒；已乘速度倍率、跳过时直接作废）。 */
let actionFxElapsed = 0
let actionFxLastNow = 0
let actionFxSkipFlag = false
let actionFxReducedQuery: MediaQueryList | null = null
if (typeof window !== 'undefined' && typeof window.matchMedia === 'function') {
  actionFxReducedQuery = window.matchMedia('(prefers-reduced-motion: reduce)')
}

function fxNow(): number {
  return typeof performance !== 'undefined' ? performance.now() : Date.now()
}

/** 当前系统是否开启「减少动态效果」。 */
function prefersReducedMotion(): boolean {
  return !!actionFxReducedQuery?.matches
}

/** 当前生效的渲染器句柄（带动作反馈方法）。 */
function fxBoardHandle(): ActionFxBoardHandle | null {
  return activeRendererHandle() as unknown as ActionFxBoardHandle | null
}

/** 入队一段表演；返回的 Promise 在它播完 / 被跳过 / 被清理时兑现。 */
function enqueueActionFx(plan: ActionFxPlan, label: string): Promise<void> {
  if (!plan || plan.cues.length === 0 || plan.durationMs <= 0) {
    return Promise.resolve()
  }
  return new Promise<void>((resolve) => {
    actionFxQueue.push({ plan, label, resolve })
    pumpActionFxQueue()
  })
}

function pumpActionFxQueue(): void {
  if (actionFxJob) {
    return
  }
  const next = actionFxQueue.shift()
  if (!next) {
    actionFxActive.value = false
    actionFxPlayPlan = null
    return
  }
  actionFxJob = next
  actionFxSpeed.value = 1
  actionFxSkipFlag = false
  // prefers-reduced-motion：当前 job 跳过一切位移动画，只保留结果提示文字
  const reduced = prefersReducedMotion()
  actionFxPlayPlan = reduced ? applyReducedMotion(next.plan) : next.plan
  actionFxElapsed = 0
  actionFxLastNow = fxNow()
  actionFxKindText.value = next.label
  actionFxActive.value = true
  if (actionFxRafId) {
    cancelAnimationFrame(actionFxRafId)
  }
  actionFxRafId = requestAnimationFrame(stepActionFx)
}

function stepActionFx(now: number): void {
  actionFxRafId = 0
  const job = actionFxJob
  const plan = actionFxPlayPlan
  if (!job || !plan) {
    return
  }
  const delta = Math.max(0, now - actionFxLastNow)
  actionFxLastNow = now
  actionFxElapsed += delta * actionFxSpeed.value
  const sample = sampleActionFx(plan, actionFxElapsed)
  if (actionFxSkipFlag || sample.done) {
    finishActionFxJob(true)
    return
  }
  const handle = fxBoardHandle()
  if (handle && typeof handle.applyActionFxFrame === 'function') {
    try {
      handle.applyActionFxFrame(sample, plan)
    } catch {
      // 表演是纯视觉：渲染异常不得影响已成功的行动；直接收尾播下一项
      finishActionFxJob(true)
      return
    }
  }
  actionFxRafId = requestAnimationFrame(stepActionFx)
}

/** 收尾当前 job：清渲染器临时对象与标尺 → 兑现 Promise → 启动队列下一项。 */
function finishActionFxJob(clearRenderer: boolean): void {
  const job = actionFxJob
  if (!job) {
    return
  }
  if (actionFxRafId) {
    cancelAnimationFrame(actionFxRafId)
    actionFxRafId = 0
  }
  if (clearRenderer) {
    const handle = fxBoardHandle()
    if (handle && typeof handle.clearActionFx === 'function') {
      try {
        handle.clearActionFx()
      } catch {
        // 同上：只读视觉清理失败不阻断队列
      }
    }
  }
  actionFxJob = null
  actionFxPlayPlan = null
  job.resolve()
  pumpActionFxQueue()
}

/** 玩家点「跳过」：立即结束当前表演并开始队列里的下一项。 */
function skipActionFx(): void {
  if (!actionFxJob) {
    return
  }
  actionFxSkipFlag = true
  finishActionFxJob(true)
}

/** 玩家点「加速」：在当前表演中切换 1× ↔ 2×。 */
function toggleActionFxSpeed(): void {
  if (!actionFxJob) {
    return
  }
  actionFxSpeed.value = actionFxSpeed.value === 1 ? 2 : 1
  // 已累计的有效时间不变；下一帧按新倍率累计 delta（不重算历史）
}

/** 离开页面 / 切战役时收尾：取消循环、清渲染、兑现所有等待中的 Promise（不留悬空 await）。 */
function clearActionFxQueue(): void {
  if (actionFxRafId) {
    cancelAnimationFrame(actionFxRafId)
    actionFxRafId = 0
  }
  for (const job of actionFxQueue.splice(0)) {
    job.resolve()
  }
  const job = actionFxJob
  actionFxJob = null
  actionFxPlayPlan = null
  if (job) {
    const handle = fxBoardHandle()
    if (handle && typeof handle.clearActionFx === 'function') {
      try {
        handle.clearActionFx()
      } catch {
        // 忽略：只读视觉清理
      }
    }
    job.resolve()
  }
  actionFxActive.value = false
  actionFxKindText.value = ''
}

function fxDefinitionOfSkill(def: SkillView | null | undefined): ActionFxDefinition | null {
  if (!def) {
    return null
  }
  return {
    damageValue: def.damageValue ?? 0,
    effectRange: def.effectRange ?? 0,
    useRange: def.useRange ?? 1,
    reviveEffect: def.reviveEffect ?? 0,
    buffDurationRounds: def.buffDurationRounds ?? 0,
    rangeType: def.rangeType ?? null
  }
}

function fxDefinitionOfItem(def: ItemView | null | undefined): ActionFxDefinition | null {
  if (!def) {
    return null
  }
  return {
    healAmount: def.healAmount ?? 0,
    effectRange: def.effectRange ?? 0,
    attackRange: def.attackRange ?? null,
    useRange: def.useRange ?? null,
    reviveEffect: def.reviveEffect ?? 0,
    buffDurationRounds: null,
    itemType: def.itemType ?? null
  }
}

/** 按即时回执里的 `skillId` / `itemId` 取定义字段（先查缓存，缺失再读一次只读端点；失败返回 null 走默认）。 */
async function resolveFxDefinition(result: CampaignActionView): Promise<ActionFxDefinition | null> {
  if (result.skillId) {
    let def = skillFxDefs.get(result.skillId) ?? null
    if (!def) {
      try {
        const fetched = await skillApi.get(result.skillId)
        if (fetched) {
          def = fetched as SkillView
          skillFxDefs.set(result.skillId, def)
        }
      } catch {
        def = null
      }
    }
    return fxDefinitionOfSkill(def)
  }
  if (result.itemId) {
    let def = itemFxDefs.get(result.itemId) ?? null
    if (!def) {
      try {
        const fetched = await itemApi.get(result.itemId)
        if (fetched) {
          def = fetched as ItemView
          itemFxDefs.set(result.itemId, def)
        }
      } catch {
        def = null
      }
    }
    return fxDefinitionOfItem(def)
  }
  return null
}

/**
 * 播一次动作反馈（第三层选表演 → 入页面队列 → 播完 / 跳过才继续）。
 * 调用时机：即时回执已拿到、骰子动画之后、`loadBoard()` 之前；只读回执与棋盘位置，不改数据、不发请求
 * （定义字段缺失时的只读 GET 除外，失败静默降级）。
 */
async function playActionFxAnimation(result: CampaignActionView): Promise<void> {
  try {
    if (!result || !result.actionType) {
      return
    }
    const definition = await resolveFxDefinition(result)
    const positions = positionsOfCharacters(board.value?.characters ?? [])
    const plan = planActionFx({
      receipt: result as unknown as ActionFxReceipt,
      definition,
      actorId: result.actorCampaignCharacterId,
      positions
    })
    if (plan.cues.length === 0 || plan.durationMs <= 0) {
      return
    }
    await enqueueActionFx(plan, fxKindLabel(plan.cues[0].kind))
  } catch {
    // 表演是纯视觉：任何失败都不得把服务端已成功的行动报成错误
  }
}

/**
 * 画布点格子 → **设为释放点**（物品 / 技能模式；契约 §76.5）。
 *
 * 释放点是一次性选择：不落库、不写回定义（§76.7）。点棋子仍然是选目标（{@link onTokenClick}），
 * 两者互不抢：格子的点击区域是菱形下半部，棋子命中区在格心上方（见两套渲染器的 `tokenAt`）。
 *
 * `useRange = 0`（契约 **§77.2**）= 只可以作用于自身 → 只有「行动者自己所在格」是合法释放点，
 * toast 必须直说这一点（否则「超过释放距离 0 格」读起来像「没填距离」）。
 */
function setReleasePoint(rowNo: number, colNo: number): void {
  releasePoint.value = { rowNo, colNo }
  const range = activeEffectRange.value
  if (range === null) {
    ElMessage.info(`已选释放点 (${rowNo}, ${colNo})：先选中物品 / 技能，再按它的「作用距离」圈出作用范围。`)
    return
  }
  // `activeUseRange === 0` 是**合法值**，不能写 `!activeUseRange`（那会把 0 当「没填」）
  const selfOnly = activeUseRange.value === 0
  if (releaseOutOfRange.value) {
    // 措辞沿用既有的「超过释放距离 N 格」形状（冒烟第 121 / 123 条都按它判），
    // 0 时补一句「只可以作用于自身」，否则读起来像「没填距离」。
    const limitText = selfOnly
      ? '释放距离 0 格（只可以作用于自身）'
      : `释放距离 ${activeUseRange.value} 格`
    ElMessage.warning(
      `释放点 (${rowNo}, ${colNo}) 距行动者 ${releaseDistance.value} 格，超过${limitText}（后端会 40949）：` +
        (selfOnly ? '释放距离 0 格时释放点只能是行动者自己所在格。' : '换一格更近的释放点。')
    )
    return
  }
  const selfOnlyNote = selfOnly ? '释放距离 0 格：释放点只能是自己所在格。' : ''
  ElMessage.success(`释放点已设为 (${rowNo}, ${colNo})；作用范围 = 切比雪夫距离 ≤ ${range} 格的格。${selfOnlyNote}`)
}

/** 清除释放点 → 回到「跟随目标角色」（不传 `releaseRowNo` / `releaseColNo`，旧行为）。 */
function clearReleasePoint(): void {
  releasePoint.value = null
  // 契约 §109 / 批次 118：范围技能没有「跟随目标角色」这一说——清除后必须重新在地图上选点
  ElMessage.info(
    mode.value === 'skill' && skillIsArea.value
      ? '释放点已清除：范围技能需重新在地图上点一格作为施放点'
      : '释放点已清除：回到「跟随目标角色」'
  )
}

/** 画布点格子：移动模式 = 选目标格；物品 / 技能模式 = 选释放点；其它模式给一句指路提示。 */
function onBoardCellClick(rowNo: number, colNo: number): void {
  // （D164，契约 §134）：放置模式优先——它不经过行动者 / 回合判定（固定物建筑不是行动者）。
  if (fixedPlaceMode.value) {
    void placeFixedBuildingAt(rowNo, colNo)
    return
  }
  // 契约 §75.4 第 2 条：鬼魂态连移动都不许（点格子不出预览、不发必然 40916 的请求）
  if (ghostActor.value) {
    ElMessage.warning(GHOST_ONLY_END_TURN_HINT)
    return
  }
  if (!actorOperable.value) {
    ElMessage.warning(panelBlockedReason.value || '当前不能行动')
    return
  }
  if (mode.value === 'move') {
    prepareMove(rowNo, colNo)
    return
  }
  // 契约 §109：单体技能只能选角色作为施放目标，不接受地图格施放点
  if (mode.value === 'skill' && selectedSkill.value && !skillIsArea.value) {
    ElMessage.warning('单体技能只能选角色作为施放目标：请点棋子选目标，不能选地图格作为施放点。')
    return
  }
  // 契约 §76.5：物品 / 技能模式点任意格 = 把该格设为释放点（不再只弹「请点棋子选目标」）
  if (mode.value === 'item' || mode.value === 'skill') {
    setReleasePoint(rowNo, colNo)
    return
  }
  // 不是移动 / 物品 / 技能模式时点格子什么都不做会让人以为点空了 → 明确指路（选目标请点棋子）
  ElMessage.info(
    mode.value === 'none'
      ? '先在右侧点「移动」再点目标格；选物品 / 技能 / 对话的目标请直接点棋子。'
      : '现在是选目标模式：点棋子选目标，或在右侧面板的下拉里选。'
  )
}

/**
 * 点棋子：选目标模式的快捷入口（选中该角色）。
 *
 * （契约 §3 第 3 条，批次 76）**移动模式下点棋子**也要给明确反馈：
 * - 点自己 → 沿用「行动者已经站在 (r, c) 这一格」；
 * - 点别的角色 → 那一格被占（同格互斥 `40913`），文案与 {@link prepareMove} 的目标格被占分支逐字一致。
 * 不新增任何请求：移动仍然只走「点格子 → 预览 → 确认」那一条。
 */
function onTokenClick(campaignCharacterId: string): void {
  // 契约 §109 / 批次 118：范围技能点棋子 = 把该棋子所在格设为施放点（不设目标角色）
  if (mode.value === 'skill' && skillIsArea.value) {
    const token = tokens.value.find((t) => t.campaignCharacterId === campaignCharacterId)
    if (token && typeof token.rowNo === 'number' && typeof token.colNo === 'number') {
      selectedTargetId.value = ''
      setReleasePoint(token.rowNo, token.colNo)
    }
    return
  }
  if (mode.value === 'item' || mode.value === 'skill' || mode.value === 'say' || mode.value === 'attack') {
    selectedTargetId.value = campaignCharacterId
    return
  }
  if (mode.value !== 'move') {
    return
  }
  const token = tokens.value.find((t) => t.campaignCharacterId === campaignCharacterId)
  if (!token) {
    return
  }
  if (token.campaignCharacterId === (moverCharacter.value?.campaignCharacterId ?? '')) {
    ElMessage.info(`行动者已经站在 (${token.rowNo}, ${token.colNo}) 这一格`)
    return
  }
  ElMessage.warning(
    `(${token.rowNo}, ${token.colNo}) 已经有「${token.characterName ?? token.campaignCharacterId}」站着，` +
      '不能作为移动目标（同一格只能站一个角色）。'
  )
}

// ---------- ：右键「查看详情」（待办 D80）----------

/**
 * 右键详情**只读**：数据全部来自已有的 `GET /campaigns/{id}/board` 聚合，**不新增接口**。
 * 命中优先级与 3D / 2D 渲染器的左键一致：棋子 → 建筑所占格 → 普通格子。
 */
type BoardContextKind = 'character' | 'cell' | 'building'

interface BoardContextMenu {
  /** 视口坐标（浮层用 `position: fixed` 直接定位）。 */
  x: number
  y: number
  kind: BoardContextKind
  /** 命中角色时的 `campaignCharacterId`；其它类型为空串。 */
  campaignCharacterId: string
  rowNo: number | null
  colNo: number | null
}

const contextMenu = ref<BoardContextMenu | null>(null)
/** 抽屉展示的目标（右键菜单点「查看详情」后菜单消失、抽屉打开——目标必须另存一份）。 */
const detailTarget = ref<BoardContextMenu | null>(null)
const detailVisible = ref(false)

function contextMenuLabel(kind: BoardContextKind): string {
  if (kind === 'character') {
    return '查看详情（角色）'
  }
  if (kind === 'building') {
    return '查看详情（建筑）'
  }
  return '查看详情（格子）'
}

const contextMenuText = computed(() => (contextMenu.value ? contextMenuLabel(contextMenu.value.kind) : ''))
const detailTitle = computed(() => (detailTarget.value ? contextMenuLabel(detailTarget.value.kind) : '查看详情'))

/** 这一格属于哪一栋落位（`board.buildings` 的 `cells` 覆盖该格；取第一栋）。 */
function buildingAt(rowNo: number | null, colNo: number | null): CampaignBoardBuildingView | null {
  if (rowNo === null || colNo === null) {
    return null
  }
  return (
    canvasBuildings.value.find((building) =>
      (building.cells ?? []).some((cell) => cell.rowNo === rowNo && cell.colNo === colNo)
    ) ?? null
  )
}

/** 画布右键（3D / 2D 两个渲染器发同一种载荷）：算好命中类型 → 弹自定义浮层菜单。 */
function onBoardContextMenu(target: BoardContextTarget): void {
  contextMenu.value = null
  detailVisible.value = false
  if (target.campaignCharacterId) {
    contextMenu.value = {
      x: target.clientX,
      y: target.clientY,
      kind: 'character',
      campaignCharacterId: target.campaignCharacterId,
      rowNo: target.rowNo,
      colNo: target.colNo
    }
    return
  }
  if (target.rowNo === null || target.colNo === null) {
    return
  }
  const building = buildingAt(target.rowNo, target.colNo)
  contextMenu.value = {
    x: target.clientX,
    y: target.clientY,
    kind: building ? 'building' : 'cell',
    campaignCharacterId: '',
    rowNo: target.rowNo,
    colNo: target.colNo
  }
}

/** 菜单里的「查看详情」：记住目标 → 关菜单 → 开抽屉。 */
function openContextDetail(): void {
  if (!contextMenu.value) {
    return
  }
  detailTarget.value = contextMenu.value
  contextMenu.value = null
  detailVisible.value = true
}

/**
 * 回合条右键立绘（批次 127 / 用户第 5 条）：**复用**桌面画布那一个右键菜单模块，
 * 不另造第二个详情实现。行列为空（立绘带上的角色可能没放位），菜单里只有「查看详情（角色）」。
 */
function openTurnRosterContextMenu(payload: {
  campaignCharacterId: string
  clientX: number
  clientY: number
}): void {
  detailVisible.value = false
  contextMenu.value = {
    x: payload.clientX,
    y: payload.clientY,
    kind: 'character',
    campaignCharacterId: payload.campaignCharacterId,
    rowNo: null,
    colNo: null
  }
}

/**
 * 回合条左键立绘（批次 153 / 契约 §144.5，用户 2026-12-07 第 4 条）：**跳到它所在地图并高亮它**。
 *
 * 用户原话：「点击行动顺序中的角色图标时，战役桌面自动跳转到选中角色所在的地图，并高亮选中的角色。」
 * 所以左键不再是「打开详情抽屉」——详情仍可从右键菜单里看（同一模块，批次 127 的口径没丢）。
 *
 * 跳法：`/board` 一次只画一张图，用角色的 `mapChapterNo` 把章节选择器切到那一章并重拉；
 * 高亮走画布的 `targetCharacterIds`（紫色环，与「选目标」同一个渲染实现）。
 */
const focusedCharacterId = ref<string | null>(null)

/** 批次 168 第 3 条：顺序里选中一个角色 → 名字常驻显示（切换后前一个隐藏），并沿用原聚焦逻辑。 */
function onV2TurnSelect(campaignCharacterId: string): void {
  v2SelectedCharacterId.value = campaignCharacterId
  void focusTurnRosterCharacter(campaignCharacterId)
}

async function focusTurnRosterCharacter(campaignCharacterId: string): Promise<void> {
  const char = characters.value.find((row) => row.campaignCharacterId === campaignCharacterId)
  if (!char) {
    return
  }
  if (char.mapId === null || char.mapChapterNo === null || char.mapChapterNo === undefined) {
    ElMessage.warning(`「${char.characterName ?? char.campaignCharacterId}」还没有放上地图：先用「新角色落位」放好`)
    return
  }
  focusedCharacterId.value = campaignCharacterId
  if (char.mapChapterNo !== boardChapterNo.value) {
    // 手动切章 = 跳到它所在的地图（跟随模式下会随行动者变化，这里必须显式指定）
    chapterSelection.value = char.mapChapterNo
    await loadBoard()
  }
  ElMessage.info(
    `已跳到「${char.characterName ?? char.campaignCharacterId}」所在的第 ${char.mapChapterNo} 章地图，并高亮它`
  )
}

/** 点页面其它地方 / 按 Esc 都用它关菜单（不关抽屉——抽屉有自己的关闭按钮）。 */
function closeContextMenu(): void {
  contextMenu.value = null
}

/** 详情行（标签 + 值；没有数据的字段显示「—」，骨架允许后续增删）。 */
interface DetailRow {
  key: string
  label: string
  value: string
}

/** 可空整数 → 显示值（没有值就「—」）。 */
function detailNumberText(value: number | null | undefined): string {
  return value === null || value === undefined ? '—' : String(value)
}

/** 「当前 / 上限」形状的值（两边都没有 → 「—」；只有一边有值时另一边写「—」）。 */
function detailPairText(current: number | null | undefined, max: number | null | undefined): string {
  if (current === null || current === undefined) {
    return max === null || max === undefined ? '—' : `— / ${max}`
  }
  return `${current} / ${max ?? '—'}`
}

function characterDetailRows(campaignCharacterId: string): DetailRow[] {
  const char = characters.value.find((c) => c.campaignCharacterId === campaignCharacterId) ?? null
  const rowNo = char?.rowNo ?? null
  const colNo = char?.colNo ?? null
  const initiative = char?.turnOrder ?? null
  return [
    { key: 'name', label: '名称', value: char?.characterName ?? campaignCharacterId },
    { key: 'kind', label: '类别', value: dict.label('CHARACTER_KIND', char?.characterKind) || '—' },
    // 批次 118（用户 2026-11-22 第 4 条）：右键角色详情补齐等级 / 职业 / 数值 / 介绍；全部来自 `/board`
    { key: 'level', label: '等级', value: detailNumberText(char?.level) },
    { key: 'profession', label: '职业', value: char?.professionName || '—' },
    { key: 'profession-level', label: '职业等级', value: detailNumberText(char?.professionLevel) },
    { key: 'health', label: '生命值', value: detailPairText(char?.healthPoint, char?.maxHealthPoint) },
    { key: 'spirit', label: '精神值', value: detailPairText(char?.spiritPoint, char?.maxSpiritPoint) },
    {
      key: 'position',
      label: '位置',
      value: rowNo === null || colNo === null ? '未放位' : `第 ${rowNo} 行 · 第 ${colNo} 列`
    },
    {
      key: 'combat',
      label: '战斗状态',
      value: dict.label('CAMPAIGN_COMBAT_STATUS', char?.combatStatus) || '—'
    },
    {
      key: 'initiative',
      label: '先手',
      value: initiative === null || initiative === undefined ? '—' : String(initiative)
    },
    // 卡主昵称：（契约 §60.1 第 3 条）`/board` 的角色聚合带 `ownerNickname`；
    // 老后端没有该字段时退回 `ownerUserId`（比显示「—」更有信息量）。
    { key: 'owner', label: '卡主', value: char?.ownerNickname ?? char?.ownerUserId ?? '—' },
    {
      key: 'card-status',
      label: '卡状态',
      value: dict.label('CAMPAIGN_CHARACTER_STATUS', char?.status) || char?.status || '—'
    },
    { key: 'background', label: '角色介绍', value: char?.background || '—' }
  ]
}

/** 这一格站着的角色（画布棋子 `tokens` 就是 `/board` 的 characters 投影，位置非空才在里面）。 */
function charactersAtCell(rowNo: number, colNo: number): BoardCanvasToken[] {
  return tokens.value.filter((token) => token.rowNo === rowNo && token.colNo === colNo)
}

/**
 * 「该格角色」（契约 §2 第 5 行）：`名称（NPC/玩家）`，多个用 `、`；无 → `无`。
 *
 * 类别中文用字典 `CHARACTER_KIND`；字典没加载时退回码值原文（与 `characterDetailRows` 同一写法）。
 */
/** 类别中文（字典 `CHARACTER_KIND`；没加载时退回码值）——「新角色落位」下拉用。 */
function kindLabelOf(kind: string | null | undefined): string {
  return dict.label('CHARACTER_KIND', kind) || kind || '—'
}

function cellCharactersText(rowNo: number, colNo: number): string {
  const rows = charactersAtCell(rowNo, colNo)
  if (rows.length === 0) {
    return '无'
  }
  return rows
    .map((token) => {
      const name = token.characterName ?? token.campaignCharacterId
      const kind = dict.label('CHARACTER_KIND', token.characterKind) || token.characterKind || '—'
      return `${name}（${kind}）`
    })
    .join('、')
}

/**
 * 「该格增减益」（契约 §2 第 6 行）：每条 `名称（类别中文）：效果摘要`，
 * `remainingRounds > 0` 时追加 ` · 剩 N 回合`；多条用 `；` 连接；无 → `无`。
 *
 * 无限回合（`-1`，业务规则契约 §35 R8 / 契约 §78.1）追加 ` · 无限回合`——
 * 格实例按现口径不会出现 `-1`，但桌面是共用展示口，新口径的哨兵值不能被读成「没有回合」。
 *
 * 数据来自 `/board` 的稀疏顶层数组 `cellBuffs`（契约 §73；老后端没有该字段 → `?? []` 当没有）。
 * 效果摘要 / 类别中文复用 `buffShared` 的同一份实现，不在桌面里另写一套文案。
 */
function cellBuffsText(rowNo: number, colNo: number): string {
  const rows = (board.value?.cellBuffs ?? []).filter(
    (buff) => buff.rowNo === rowNo && buff.colNo === colNo
  )
  if (rows.length === 0) {
    return '无'
  }
  return rows
    .map((buff) => {
      const name = buff.buffName ?? buff.buffId
      const head = `${name}（${categoryLabelOf(buff.buffCategory)}）：${effectsSummaryOf(buff.effects, null)}`
      if (buff.remainingRounds === PERMANENT_ROUNDS) {
        return `${head} · 无限回合`
      }
      return buff.remainingRounds !== null && buff.remainingRounds > 0
        ? `${head} · 剩 ${buff.remainingRounds} 回合`
        : head
    })
    .join('；')
}

function cellDetailRows(rowNo: number | null, colNo: number | null): DetailRow[] {
  if (rowNo === null || colNo === null) {
    return []
  }
  const cell = canvasCells.value.find((c) => c.rowNo === rowNo && c.colNo === colNo) ?? null
  const building = buildingAt(rowNo, colNo)
  const passable = cell?.passable ?? 1
  // 契约 §2：固定 7 行。「效果说明」行已删（恒为 `—`；真实的格效果 = 「该格增减益」），
  // 原 `board-detail-effect` testid 一并移除。
  return [
    { key: 'position', label: '行列', value: `第 ${rowNo} 行 · 第 ${colNo} 列` },
    {
      key: 'cell-type',
      label: '地形',
      value: cell?.cellType ? dict.label('MAP_CELL_TYPE', cell.cellType) || cell.cellType : '—'
    },
    { key: 'passable', label: '可否通行', value: passable === 1 ? '可通行' : '不可通行' },
    {
      key: 'move-cost',
      label: '移动消耗',
      value: cell?.moveCost === null || cell?.moveCost === undefined ? '—' : String(cell.moveCost)
    },
    { key: 'cell-characters', label: '该格角色', value: cellCharactersText(rowNo, colNo) },
    { key: 'cell-buffs', label: '该格增减益', value: cellBuffsText(rowNo, colNo) },
    {
      key: 'in-building',
      label: '是否在建筑内',
      value: building ? `是（${building.buildingName ?? building.mapBuildingId}）` : '否'
    }
  ]
}

function buildingDetailRows(rowNo: number | null, colNo: number | null): DetailRow[] {
  const building = buildingAt(rowNo, colNo)
  if (!building) {
    return []
  }
  const cells = building.cells ?? []
  const minRow = cells.reduce((min, c) => Math.min(min, c.rowNo), Number.POSITIVE_INFINITY)
  const maxRow = cells.reduce((max, c) => Math.max(max, c.rowNo), Number.NEGATIVE_INFINITY)
  const minCol = cells.reduce((min, c) => Math.min(min, c.colNo), Number.POSITIVE_INFINITY)
  const maxCol = cells.reduce((max, c) => Math.max(max, c.colNo), Number.NEGATIVE_INFINITY)
  const entrances = cells.filter((c) => c.isEntrance === 1).length
  const range =
    cells.length === 0
      ? '—'
      : `第 ${minRow}..${maxRow} 行 / 第 ${minCol}..${maxCol} 列（${cells.length} 格）`
  return [
    { key: 'name', label: '名称', value: building.buildingName ?? '—' },
    // 桌面聚合只带落位块（名称 / 状态 / 格子），没有说明与可摧毁——不新增接口，先显示「—」
    { key: 'desc', label: '说明', value: '—' },
    { key: 'destructible', label: '可摧毁', value: '—' },
    {
      key: 'status',
      label: '落位状态',
      value: dict.label('MAP_BUILDING_STATUS', building.status) || building.status || '—'
    },
    { key: 'range', label: '占格范围', value: range },
    { key: 'entrance-count', label: '出入口数', value: String(entrances) }
  ]
}

/** 抽屉行：按命中类型分发（角色 / 格子 / 建筑）。 */
const detailRows = computed<DetailRow[]>(() => {
  const target = detailTarget.value
  if (!target) {
    return []
  }
  if (target.kind === 'character') {
    return characterDetailRows(target.campaignCharacterId)
  }
  if (target.kind === 'building') {
    return buildingDetailRows(target.rowNo, target.colNo)
  }
  return cellDetailRows(target.rowNo, target.colNo)
})

/**
 * 角色详情抽屉顶部的立绘（批次 118 / 用户 2026-11-22 第 4 条）。
 *
 * 数据同样来自 `/board` 的 {@link CampaignBoardCharacterView.portraitUrl}（非角色目标 / 读不到 → 空串，不渲染 img）。
 */
const detailPortraitUrl = computed(() => {
  const target = detailTarget.value
  if (!target || target.kind !== 'character') {
    return ''
  }
  return characters.value.find((c) => c.campaignCharacterId === target.campaignCharacterId)?.portraitUrl ?? ''
})

/** 点页面别处关右键菜单（单击事件在菜单项点击后冒泡到 window，此时菜单已经关了，无副作用）。 */
function onWindowClick(): void {
  closeContextMenu()
}

function onWindowKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape') {
    closeContextMenu()
    detailVisible.value = false
  }
}

onMounted(() => {
  window.addEventListener('click', onWindowClick)
  window.addEventListener('keydown', onWindowKeydown)
  isWideLayout.value = window.innerWidth > 1280
  window.addEventListener('resize', onWindowResize)
  void nextTick(observeCanvasCard)
})

onBeforeUnmount(() => {
  if (aiPollTimer) {
    clearInterval(aiPollTimer)
    aiPollTimer = null
  }
  // D184：离开页面时收尾动作反馈队列（清渲染器临时精灵 / 标尺，兑现等待中的 Promise）
  clearActionFxQueue()
  window.removeEventListener('click', onWindowClick)
  window.removeEventListener('keydown', onWindowKeydown)
  window.removeEventListener('resize', onWindowResize)
  canvasResizeObserver?.disconnect()
  canvasResizeObserver = null
})

async function doItemUse(): Promise<void> {
  const actorId = actorCampaignCharacterId.value
  if (!actorId) {
    return
  }
  if (!selectedItemId.value) {
    ElMessage.warning('请选要使用的消耗品（只列行动者身上「持有中」的消耗品）')
    return
  }
  if (!selectedTargetId.value) {
    ElMessage.warning('请选目标角色（自己，或物品使用距离内的角色）')
    return
  }
  // 契约 §76.3 第 4 条 / §77.3：释放点距行动者 > useRange → 后端 40949；前端先拦，不发必然失败的请求。
  // `activeUseRange === 0` 是合法值（只可以作用于自身）：文案必须直说，不能写成「超过使用距离 0 格」了事。
  if (releaseOutOfRange.value) {
    const limitText =
      activeUseRange.value === 0
        ? '使用距离 0 格（只可以作用于自身，释放点只能是行动者自己所在格）'
        : `使用距离 ${activeUseRange.value} 格`
    ElMessage.warning(
      `释放点距行动者 ${releaseDistance.value} 格，超过${limitText}（后端会 40949）：换一格释放点再提交。`
    )
    return
  }
  const item = itemOptions.value.find((row) => row.characterItemId === selectedItemId.value)
  await runAction(async () => {
    const result = await submitAction({
      actionType: 'ITEM_USE',
      actorCampaignCharacterId: actorId,
      targetCampaignCharacterId: selectedTargetId.value,
      characterItemId: selectedItemId.value,
      // 契约 §76.2 / §76.5：选了释放点才带（成对）；「跟随目标角色」一个字段都不带
      ...releasePayload(),
      hosting: hostingOnce.value || undefined
    })
    panelHint.value =
      `已使用「${item?.itemName ?? result.itemId}」：目标生命 ${nz(result.healthBefore)} → ${nz(result.healthAfter)}`
    ElMessage.success(panelHint.value)
    resetPanel()
    // 批次 119：使用物品同样会改持有数量——背包 / 装备面板即时重读，不等手动刷新。
    panelReloadKey.value += 1
    void loadActorItems()
    // D184：物品使用 / 范围治疗的表演（骰子不适用 → 直接播），播完再拉真值
    await playActionFxAnimation(result)
    await loadBoard()
  })
}

async function doSkillCast(): Promise<void> {
  const actorId = actorCampaignCharacterId.value
  if (!actorId) {
    return
  }
  if (!selectedSkillId.value) {
    ElMessage.warning('请选要施放的技能（只列行动者「已装配」的技能）')
    return
  }
  // 冷却（只按后端查询结果拦，不做本地推算）：按钮已禁用，这里再兜一层，避免旧选中值残留
  if (selectedSkillOnCooldown.value) {
    ElMessage.warning(selectedSkillCooldownReason.value)
    return
  }
  // 契约 §109 / 批次 118：范围技能只选释放点（不选目标角色）；单体技能只选目标角色（不带释放点）
  const area = skillIsArea.value
  if (area) {
    if (!releasePoint.value) {
      ElMessage.warning('范围技能必须先在地图上点一格作为施放点（范围技能不选目标角色）')
      return
    }
  } else if (!selectedTargetId.value) {
    ElMessage.warning('请选目标角色（单体技能只能选角色作为施放目标）')
    return
  }
  // 契约 §76.3 第 4 条 / §77.3：释放点距行动者 > useRange → 后端 40949；前端先拦（0 格同上）
  if (releaseOutOfRange.value) {
    const limitText =
      activeUseRange.value === 0
        ? '释放距离 0 格（只可以作用于自身，释放点只能是施放者所在格）'
        : `释放距离 ${activeUseRange.value} 格`
    ElMessage.warning(
      `释放点距行动者 ${releaseDistance.value} 格，超过${limitText}（后端会 40949）：换一格释放点再提交。`
    )
    return
  }
  const skill = skillOptions.value.find((row) => row.characterSkillId === selectedSkillId.value)
  // 契约 §39.6：物品消耗行先在前端定好扣哪一件（多件候选必须选；一件候选已自动选中）
  const costItems: { skillCostId: string; characterItemId: string }[] = []
  for (const cost of selectedSkillItemCosts.value) {
    const candidates = skillCostCandidates(cost)
    if (candidates.length === 0) {
      ElMessage.warning(
        '缺少「' + skillCostRowLabel(cost) + '」：行动者身上没有符合条件的物品（持有中、未装备、数量够）'
      )
      return
    }
    const picked = skillCostChoices.value[cost.skillCostId]
    if (!picked) {
      ElMessage.warning('「' + skillCostRowLabel(cost) + '」有多件可消耗物品，请先指定用哪一件')
      return
    }
    costItems.push({ skillCostId: cost.skillCostId, characterItemId: picked })
  }
  await runAction(async () => {
    const result = await submitAction({
      actionType: 'SKILL_CAST',
      actorCampaignCharacterId: actorId,
      // 范围技能不传目标角色（作用集合 = 释放点 + 作用距离决定）；单体技能必须传
      ...(area ? {} : { targetCampaignCharacterId: selectedTargetId.value }),
      skillId: skill?.skillId ?? '',
      costItems: costItems.length > 0 ? costItems : undefined,
      // 契约 §76.2 / §109：范围技能必须带释放点（成对）；单体技能不带
      ...(area ? releasePayload() : {}),
      hosting: hostingOnce.value || undefined
    })
    // 2026-12-15：技能若带伤害，先播骰子动画（纯增益技能无骰值，直接跳过）。
    await playDiceAnimation(result)
    // D184：骰子之后、loadBoard 之前播动作反馈（伤害 / 未命中 / 治疗 / 复活 / 增益 / 兜底）
    await playActionFxAnimation(result)
    // 批次 118：SKILL_CAST 已是「扣消耗 + 增益 + 伤害」一次动作
    panelHint.value = `已施放「${skill?.skillName ?? skill?.skillId ?? ''}」（一次动作结算：扣消耗 + 增益 + 伤害）`
    ElMessage.success(panelHint.value)
    resetPanel()
    // 批次 119：施放可能消耗物品 / 点数——背包、装备两块的只读面板按既有重挂载键重读，
    // 行动面板的消耗候选 / 武器列表也同步（不能等用户手动点「刷新」）。
    panelReloadKey.value += 1
    void loadActorItems()
    // 施放成功后冷却 / 战役回合可能变化：按后端查询结果重读（不做本地推算）
    void loadSkillCooldowns()
    await loadBoard()
  })
}


/**
 * 攻击（武器伤害；沿用 `WEAPON_DAMAGE` 语义）。
 *
 * 为什么放在**战役桌面**而不是战斗台：（§55.4）收紧后店家不能替玩家打牌，
 * 而战斗台是店家专属页、玩家进不去——玩家发起攻击的唯一入口就是这里。
 *
 * 武器**留空 = 空手**（§44.1 决策 3：允许空手）；目标**不要求邻格**
 * （§54.7 的邻格限制只覆盖 `ITEM_USE` / `SKILL_CAST` / `SAY`，后端 `weaponDamage` 也不校验邻格）。
 */
async function doWeaponDamage(): Promise<void> {
  const actorId = actorCampaignCharacterId.value
  if (!actorId) {
    return
  }
  // 批次 121 / 用户反馈第 4 条：一回合最多一次武器攻击（后端同样拒绝 400 / 40000）
  if (weaponUsedThisRound.value) {
    panelError.value = ATTACK_ONCE_HINT
    ElMessage.warning(ATTACK_ONCE_HINT)
    return
  }
  if (!selectedTargetId.value) {
    ElMessage.warning('请先选目标角色')
    return
  }
  await runAction(async () => {
    const result = await submitAction({
      actionType: 'WEAPON_DAMAGE',
      actorCampaignCharacterId: actorId,
      targetCampaignCharacterId: selectedTargetId.value,
      characterItemId: selectedWeaponItemId.value || undefined,
      hosting: hostingOnce.value || undefined
    })
    await playDiceAnimation(result)
    // D184：骰子之后、loadBoard 之前播动作反馈（单体伤害 / 未命中；近战前冲 vs 远程光弹）
    await playActionFxAnimation(result)
    panelHint.value = `已攻击：命中值 ${nz(result.hitValue)}（骰 ${nz(result.hitRoll)}）、伤害 ${displayDamageValue(result.damageValue)}`
    ElMessage.success(panelHint.value)
    resetPanel()
    await loadBoard()
  })
}

/**
 * 对话（`SAY`，§54.6）：内容 trim 后 1~100；目标可选（给了必须是邻格）。算一次行动。
 *
 * 批次 147 / 契约 §139 把上限从 500 收到 100（**只改这里的门槛与前端输入框**，
 * DB 列宽仍是 500，历史台词照样读得出来）：一句话说清楚才是「对话」，不是发小作文。
 * 「一回合只能说一次」由 {@link saidThisRound} 前置拦，后端 40969 兜底。
 */
async function doSay(): Promise<void> {
  const actorId = actorCampaignCharacterId.value
  if (!actorId) {
    return
  }
  const text = sayText.value.trim()
  if (text.length === 0) {
    ElMessage.warning('请先写一句对话内容')
    return
  }
  if (text.length > 100) {
    ElMessage.warning('对话内容最多 100 字')
    return
  }
  await runAction(async () => {
    const result = await submitAction({
      actionType: 'SAY',
      actorCampaignCharacterId: actorId,
      targetCampaignCharacterId: selectedTargetId.value || undefined,
      sayText: text,
      // 代打（§55.5）：店家对玩家的卡发 SAY 同样要显式声明，否则 40302。
      hosting: hostingOnce.value || undefined
    })
    await playActionFxAnimation(result)
    panelHint.value = '已发出对话（本回合该角色不能再说话；下一次行动后头顶气泡消失）'
    ElMessage.success(panelHint.value)
    resetPanel()
    await loadBoard()
  })
}

// ---------- D183：行动页【赠予物品】/【探索地图】 ----------

/**
 * 赠予物品（GIVE_ITEM，契约 §158）：把行动者身上的一件持有物给 8 邻格内的一位角色。
 * 每回合最多一次（前端 {@link gaveThisRound} 防呆、后端 40969 兜底）。
 * 成功后背包即时刷新（与物品使用同口径：panelReloadKey + 1 + loadActorItems）。
 */
async function doGiveItem(): Promise<void> {
  const actorId = actorCampaignCharacterId.value
  if (!actorId) {
    return
  }
  if (gaveThisRound.value) {
    ElMessage.warning(GIVE_ONCE_HINT)
    return
  }
  if (!giveTargetId.value) {
    ElMessage.warning('请先选赠予对象（8 邻格内、本战役在用的角色）')
    return
  }
  // D183 补充（用户 2026-12-15）：不可向死亡状态的角色赠予物品（后端同样以 40916 兜底）
  if (characters.value.some((c) => c.campaignCharacterId === giveTargetId.value && c.ghost === true)) {
    ElMessage.warning('死亡状态的角色不能接收物品')
    return
  }
  if (!giveItemId.value) {
    ElMessage.warning('请先选要赠出的物品（行动者身上持有中的）')
    return
  }
  if (!Number.isInteger(giveQuantity.value) || giveQuantity.value < 1) {
    ElMessage.warning('赠予数量必须是 ≥ 1 的整数')
    return
  }
  await runAction(async () => {
    const result = await submitAction({
      actionType: 'GIVE_ITEM',
      actorCampaignCharacterId: actorId,
      targetCampaignCharacterId: giveTargetId.value,
      characterItemId: giveItemId.value,
      quantity: giveQuantity.value,
      hosting: hostingOnce.value || undefined
    })
    await playActionFxAnimation(result)
    panelHint.value = '已赠予物品（本回合该角色不能再赠予；后端校验邻格 / 视野 / 建筑内外 / 容量）'
    ElMessage.success(panelHint.value)
    resetPanel()
    panelReloadKey.value += 1
    void loadActorItems()
    await loadBoard()
  })
}

/**
 * 探索地图（EXPLORE，契约 §158）：每回合一次、只写一条行动记录，不改视野。
 * 不做面板，按钮点一下即提交（前端 {@link exploredThisRound} 防呆、后端 40969 兜底）。
 */
async function doExplore(): Promise<void> {
  const actorId = actorCampaignCharacterId.value
  if (!actorId) {
    return
  }
  if (exploredThisRound.value) {
    ElMessage.warning(EXPLORE_ONCE_HINT)
    return
  }
  await runAction(async () => {
    const result = await submitAction({
      actionType: 'EXPLORE',
      actorCampaignCharacterId: actorId,
      hosting: hostingOnce.value || undefined
    })
    await playActionFxAnimation(result)
    panelHint.value = '已记录本回合探索（每回合一次，只写行动记录，不改变视野）'
    ElMessage.success('已记录本回合探索')
    resetPanel()
    await loadBoard()
  })
}

/** 打开主持人【发放物品】弹窗：拉一次启用物品定义填下拉；重置一次性字段。 */
async function openGrantItem(): Promise<void> {
  if (grantItemBlockedReason.value) {
    ElMessage.warning(grantItemBlockedReason.value)
    return
  }
  grantItemTarget.value = grantItemTargetCandidates.value[0]?.campaignCharacterId ?? ''
  grantItemId.value = ''
  grantItemQuantity.value = 1
  grantItemError.value = ''
  grantItemVisible.value = true
  try {
    grantItemDefinitions.value = await itemApi.list({ status: 'ENABLED' })
  } catch (e) {
    grantItemDefinitions.value = []
    grantItemError.value = errText(e)
  }
}

/**
 * 提交主持人【发放物品】：成功后 toast + 关弹窗 + 重读被选角色背包（走镜像副本）+ 重拉桌面。
 * 错误直接用后端 message（40013 / 40014 等），不另翻译。
 */
async function submitGrantItem(): Promise<void> {
  const target = grantItemTarget.value
  if (!target) {
    grantItemError.value = '请选择要发放到的角色'
    return
  }
  if (!grantItemId.value) {
    grantItemError.value = '请选择要发放的物品定义'
    return
  }
  if (!Number.isInteger(grantItemQuantity.value) || grantItemQuantity.value < 1) {
    grantItemError.value = '数量必须是 ≥ 1 的整数'
    return
  }
  const char = characters.value.find((c) => c.campaignCharacterId === target)
  if (char && char.ghost === true) {
    grantItemError.value = '死亡状态的角色不能接收物品'
    return
  }
  grantItemActing.value = true
  grantItemError.value = ''
  try {
    const granted = await campaignApi.grantItem(campaignId.value, {
      campaignCharacterId: target,
      itemId: grantItemId.value,
      quantity: grantItemQuantity.value
    })
    // 发放端点回包就是被选角色发放后的背包视图（双轨读，含镜像副本）——用它核对发放结果，
    // 再按用户口径显式重读一次背包（同一份真值；失败不阻断桌面）。
    const grantedRow = granted?.items?.find((row) => row.itemId === grantItemId.value)
    ElMessage.success(
      `已给 ${char?.characterName ?? target} 发放「${
        grantItemDefinitions.value.find((d) => d.itemId === grantItemId.value)?.itemName ?? grantItemId.value
      }」× ${grantItemQuantity.value}` + (grantedRow ? `（该角色现有 ${grantedRow.quantity ?? 1} 件）` : '')
    )
    grantItemVisible.value = false
    // 真值从服务端回来：重读被选角色背包（走镜像副本）+ 重拉桌面
    if (char) {
      void characterItemApi.list(char.characterId, char.campaignCharacterId).catch(() => undefined)
    }
    panelReloadKey.value += 1
    void loadActorItems()
    await loadBoard()
  } catch (e) {
    grantItemError.value = errText(e)
  } finally {
    grantItemActing.value = false
  }
}

/**
 * 本回合**当前行动者**已执行的动作数（§55.2：不再是「每人 1 次」）。
 *
 * 只数本回合、只数这个人的普通动作；`END_TURN` 不算（它只是交棒）。
 * 同 {@link weaponUsedThisRound}：读 {@link actionsAll}，筛选不该改变「本回合已行动几次」。
 */
const roundActionCount = computed(() => {
  const roundNo = boardRoundNo.value
  const actorKey = panelActor.value?.campaignCharacterId
  if (roundNo === null || !actorKey) {
    return 0
  }
  return actionsAll.value.filter(
    (a) =>
      a.roundNo === roundNo &&
      a.actorCampaignCharacterId === actorKey &&
      a.actionType !== 'END_TURN'
  ).length
})

/**
 * 能否替**当前行动者**代打（§55.5）：见上方 {@link canHostForCurrent}（定义在
 * `panelEnabled` 之前——`panelEnabled` 的「代打例外」分支要用它）。
 */

/** 点「代打」：本回合剩余请求带 `hosting: true`（成功后复位，避免下一次忘了关）。 */
function enableHosting(): void {
  hostingOnce.value = true
  panelHint.value = '本次代打会写审计日志；执行一个动作后自动取消代打。'
}

/**
 * 结束回合（§55.3）：把回合交给下一位。
 *
 * 这是**唯一**能推进「轮到谁」的动作——行动多少次都不会自动换人。
 * 全员都结束回合时后端自动进入下一回合（同事务回满体力 / 职业点、递减增益）。
 */
async function doEndTurn(): Promise<void> {
  const actorId = actorCampaignCharacterId.value
  if (!actorId) {
    return
  }
  await runAction(async () => {
    // （契约 §58）：`END_TURN` 也走战役层动作入口
    await submitAction({
      actionType: 'END_TURN',
      actorCampaignCharacterId: actorId,
      hosting: hostingOnce.value || undefined
    })
    panelHint.value = '已结束本回合'
    ElMessage.success(panelHint.value)
    hostingOnce.value = false
    resetPanel()
    await loadBoard()
  })
}

/**
 * 换章落位错误码 → 可读中文（契约 §64.6）。
 *
 * 只覆盖这个动作自己的码：`40948` / `40950` / `40952` / `40000` / `40913`，以及权限 / 状态两类。
 * `40905` 按它**真实含义**写（`PLACEMENT_OVERLAPS`，落位与已有建筑重叠）——2026-11-01 Lead 裁决：
 * 战役终态走的是 `40902`，不占用 `40905`。
 */
function transferHintOf(code: number): string {
  switch (code) {
    case 40000:
      return '目标格不可用（格子不存在 / 不可通行 / 被建筑占位 / 目标章节还没有地图）'
    case 40300:
      return '只有店家（或管理员）能用换章落位'
    case 40302:
      return '只能主持自己的战役'
    case 40902:
      return '当前状态不允许这个操作（战役可能已结束）'
    case 40905:
      return '落位与已有建筑重叠'
    case 40913:
      return '这一格已经有别的角色了'
    case 40948:
      return '还没轮到这个角色行动（换章落位必须在该角色的回合内）'
    case 40950:
      return '该角色本回合已经执行过行动，不能再换章'
    case 40952:
      return '该章节还没推进到，不能把角色换过去'
    case 40953:
      return '跨章节换位必须用「换章落位」（会消耗该角色本回合）'
    default:
      return ''
  }
}

/** 换章落位失败文案（后端 message + 错误码 + 上面的中文解释）。 */
function transferErrText(e: unknown): string {
  if (e instanceof ApiError) {
    const hint = transferHintOf(e.code)
    return `${e.message}（错误码 ${e.code}）${hint ? '，' + hint : ''}`
  }
  return e instanceof Error ? e.message : '换章落位失败，请稍后再试'
}

/** 打开「换章落位」弹窗：角色固定为**面板行动者**；目标位置在弹窗里的战役桌面上点选。 */
function openTransfer(): void {
  if (transferBlockedReason.value) {
    ElMessage.warning(transferBlockedReason.value)
    return
  }
  transferPick.value = null
  transferError.value = ''
  transferVisible.value = true
}

/** 打开「新角色落位」弹窗：默认选第一个还没落位的角色。 */
function openPlace(): void {
  if (placeBlockedReason.value) {
    ElMessage.warning(placeBlockedReason.value)
    return
  }
  placeTargetId.value = positionlessCharacters.value[0]?.campaignCharacterId ?? ''
  placePick.value = null
  placeError.value = ''
  placeVisible.value = true
}

/**
 * 提交换章落位：`POST /campaigns/{id}/actions/transfer-chapter`。
 *
 * 成功后按用户口径给回执「已把 X 换到第 N 章 (r,c)，该角色本回合结束」，然后重拉
 * `/board`（`loadBoard` 内部会一并重拉行动记录）——真值必须从服务端回来，不在前端拼。
 */
async function submitTransfer(): Promise<void> {
  const actor = transferActor.value
  if (!actor) {
    transferError.value = transferBlockedReason.value || '本战役没有可换章的角色卡'
    return
  }
  const pick = transferPick.value
  if (!pick) {
    transferError.value = '请先在下面的战役桌面上点一格，选择目标位置'
    return
  }
  transferActing.value = true
  transferError.value = ''
  try {
    const result = await campaignApi.transferChapter(campaignId.value, {
      actorCampaignCharacterId: actor.campaignCharacterId,
      chapterNo: pick.chapterNo,
      rowNo: pick.rowNo,
      colNo: pick.colNo
    })
    // 回执文案按用户口径逐字给：「已把 X 换到第 N 章 (r,c)，该角色本回合结束」
    ElMessage.success(
      `已把 ${actor.characterName ?? actor.campaignCharacterId} 换到第 ${result.chapterNo} 章 ` +
        `(${result.rowNo}, ${result.colNo})，该角色本回合结束`
    )
    transferVisible.value = false
    // 真值必须从服务端回来：桌面（含章节清单 / 回合条 / 行动记录）整体重拉
    await loadBoard()
  } catch (e) {
    transferError.value = transferErrText(e)
  } finally {
    transferActing.value = false
  }
}

/**
 * 提交「新角色落位」：`POST /campaigns/{id}/actions/place-character`（契约 §144.2）。
 *
 * 回执按用户口径说清两件事：放在哪、**从第几回合开始参与行动排序**（战役还没开始时由「开始战役」排）。
 */
async function submitPlace(): Promise<void> {
  const target = positionlessCharacters.value.find(
    (char) => char.campaignCharacterId === placeTargetId.value
  )
  if (!target) {
    placeError.value = '请选择要落位的角色'
    return
  }
  const pick = placePick.value
  if (!pick) {
    placeError.value = '请先在下面的战役桌面上点一格，选择落位位置'
    return
  }
  placeActing.value = true
  placeError.value = ''
  try {
    const result = await campaignApi.placeCharacter(campaignId.value, {
      campaignCharacterId: target.campaignCharacterId,
      chapterNo: pick.chapterNo,
      rowNo: pick.rowNo,
      colNo: pick.colNo
    })
    const name = target.characterName ?? target.campaignCharacterId
    const fromRound = result.participatesFromRoundNo
    ElMessage.success(
      `已把 ${name} 放到第 ${result.chapterNo} 章 (${result.rowNo}, ${result.colNo})；` +
        (fromRound === null
          ? '战役还没开始：点「开始战役」时一并排入行动顺序'
          : `从第 ${fromRound} 回合开始参与行动排序`)
    )
    placeVisible.value = false
    await loadBoard()
  } catch (e) {
    placeError.value = errText(e)
  } finally {
    placeActing.value = false
  }
}


/**
 * 开始战役（契约 §2.2 修订 / §117）：`POST /campaigns/{id}/initiative` → 成功回执 → 重拉 `/board`。
 *
 * 批次 124：接口不变（后端零改动），前端只是**改名字 + 收紧可点条件**——只在还没有行动顺序时点得动。
 *
 * 回执里的 X 取**响应** `order` 里当前行动者的名字——那是服务端结算后重算的行动者，
 * 不是前端猜的顺序（排序口径只有服务端一处）。当前行动者为空（本回合全员都已行动）时
 * 不说「轮到 X」，改成明说本回合已结束。
 * 真值必须从服务端回来：桌面（回合条 / 当前行动者 / 行动顺序）整体重拉，不在前端拼。
 */
async function startCampaign(): Promise<void> {
  if (startCampaignActing.value) {
    return
  }
  if (startCampaignBlockedReason.value) {
    ElMessage.warning(startCampaignBlockedReason.value)
    return
  }
  startCampaignActing.value = true
  try {
    const view = await campaignApi.settleInitiative(campaignId.value)
    const current = (view.order ?? []).find(
      (entry) => entry.campaignCharacterId === view.currentActorCampaignCharacterId
    )
    const who = current?.characterName ?? view.currentActorCampaignCharacterId
    ElMessage.success(
      who ? `战役已开始：轮到 ${who}` : '战役已开始：本回合所有角色都已行动'
    )
    await loadBoard()
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    startCampaignActing.value = false
  }
}

// ---------- 玩家侧「我的卡」（决定玩家模式下能操作谁） ----------

/** 玩家模式读一次「我在这个战役里的卡」，用于「没有我的卡」时的提示。 */
async function loadMyCards(): Promise<void> {
  if (!isPlayerMode.value || !campaignId.value) {
    myCards.value = null
    return
  }
  try {
    myCards.value = (await campaignCharacterApi.mine(campaignId.value)) ?? []
  } catch {
    myCards.value = null
  }
}

/** 玩家模式下「我一张在用的卡都没有」的提示语（`null` = 不提示）。 */
const myCardsNote = computed(() => {
  if (!isPlayerMode.value || myCards.value === null) {
    return ''
  }
  if (myCards.value.length === 0) {
    return '你还没有把角色卡放进这个战役：到「我的战役」里用「我的角色卡（本战役）」放一张，才能在这张图上操作。'
  }
  if (!myCards.value.some((card) => card.status === 'ACTIVE')) {
    return '你在这个战役里的卡都是「已停用」：启用之后才能在战斗里操作它。'
  }
  return ''
})

// ---------- 生命周期 ----------

// watch 而不是 onMounted：详情与桌面之间跳转时组件会复用，只有路由参数会变
watch(
  campaignId,
  () => {
    void dict.load()
    clearHint()
    resetPanel()
    // ：换战役 = 换卡，上一场战役的武器选择不能带过来（`resetPanel` 现在已经不清它了）
    selectedWeaponItemId.value = ''
    weaponSelectionTouched.value = false
    itemsOwnerCampaignCharacterId.value = ''
    // ：换战役 = 回到默认的「跟随行动者」，别把上一场战役选过的章号带过来
    chapterSelection.value = AUTO_CHAPTER
    void loadBoard()
    void loadMyCards()
  },
  { immediate: true }
)

// 面板行动者变了（回合推进 / 换人；无战斗时看战役层 `campaignActor` 与回落后的 `panelActor`）→
// 体力重读、模式回退到无、**并按新卡预载持有物品**（：攻击距离要按新卡的武器重新判定，
// 不能残留上一张卡的武器，也不能等到用户点开模式才加载）。
// **回执不清**：换人往往正是上一次行动的结果，抹掉回执等于让人看不见刚做了什么。
watch(
  () => panelActor.value?.campaignCharacterId ?? '',
  () => {
    resetPanel()
    // 提前丢掉上一张卡的武器选择（立即消掉"用别人武器算距离"的窗口期）；
    // 同一张卡保持原选择不动。随后 loadActorItems 会按新卡补默认第一件已装备武器。
    const actorId = panelActor.value?.campaignCharacterId ?? ''
    if (itemsOwnerCampaignCharacterId.value !== actorId) {
      selectedWeaponItemId.value = ''
      weaponSelectionTouched.value = false
    }
    void refreshStamina()
    void loadActorItems()
  }
)

const actionLogEmptyText = computed(() => {
  if (actionsError.value) {
    return actionsError.value
  }
  // 批次 146：筛选后为空 ≠ 没有记录，必须把两种空态分开说
  // （否则用户会以为记录丢了，而其实只是关键词没命中）。
  if (appliedActionQuery.value.roundNo !== null || appliedActionQuery.value.keyword) {
    return '没有符合筛选条件的行动记录：换个回合或关键词再查一次，或点「重置」看全部。'
  }
  return '还没有行动记录：行动与「结束回合」都会记在这里。'
})

/**
 * 回合筛选的候选值（行动记录 / 对话弹窗共用）。
 *
 * 为什么从**已加载的数据**里数而不是新开一个「回合清单」接口：回合号在 `T_CAMPAIGN_ROUND`
 * 之外没有独立读口，而列表本身（不筛选时 = 全量）已经带着全部出现过的回合号；
 * 再加上 `/board` 的当前回合，保证「刚推进到第 N 回合、还没有任何记录」时也能选到它。
 * 升序 = 与列表时间顺序一致，用户从上往下选就是从前到后看。
 */
const roundFilterOptions = computed<number[]>(() => {
  const seen = new Set<number>()
  if (boardRoundNo.value !== null) {
    seen.add(boardRoundNo.value)
  }
  // 用**全量**（`actionsAll`）而不是筛选结果：否则选了一个回合后，下拉里就只剩那一个回合，
  // 用户想换回合还得先「重置」——筛选控件不该自己把自己锁死。
  for (const action of actionsAll.value) {
    if (action.roundNo !== null && action.roundNo !== undefined) {
      seen.add(action.roundNo)
    }
  }
  for (const dialogue of dialogues.value) {
    if (dialogue.roundNo !== null && dialogue.roundNo !== undefined) {
      seen.add(dialogue.roundNo)
    }
  }
  return Array.from(seen).sort((a, b) => a - b)
})

/** 对话行（说话者 / 对象 / 听者名字都拼好，模板里不再判空）。 */
const dialogueRows = computed(() =>
  dialogues.value.map((dialogue) => ({
    ...dialogue,
    speakerLabel: dialogue.speakerName || campaignCharacterName(dialogue.speakerCampaignCharacterId),
    // 用户口径：不指定对话对象 = 自言自语。
    listenerLabel: dialogue.listenerCampaignCharacterId
      ? dialogue.listenerName || campaignCharacterName(dialogue.listenerCampaignCharacterId)
      : '自言自语',
    // `?? []`：契约上这个字段必有，但后端若漏填成 null，这里不该让整页抛异常。
    heardLabel:
      (dialogue.heardCampaignCharacterIds ?? []).length > 0
        ? (dialogue.heardCampaignCharacterIds ?? []).map((id) => campaignCharacterName(id)).join('、')
        : '无人听到',
    roundLabel: dialogue.roundNo === null ? '—' : String(dialogue.roundNo),
    timeLabel: fmtTime(dialogue.createdAt)
  }))
)

/** 对话弹窗的空态文案（同样把「筛选后为空」与「还没有对话」分开）。 */
const dialogueEmptyText = computed(() => {
  if (dialogueError.value) {
    return dialogueError.value
  }
  const query = appliedDialogueQuery.value
  if (query.roundNo !== null || query.characterId || query.keyword) {
    return '没有符合筛选条件的对话：换个回合 / 角色 / 关键词再查一次，或点「重置」看全部。'
  }
  return '本战役还没有对话记录：行动面板点「对话」发出的台词会出现在这里。'
})

// ---------- 新版桌面（用户 2026-12-12）：主持人面板的条目与动作 ----------

/**
 * 主持人面板的条目 = **6.PNG 的四个红圈** + **7.PNG 的两条竖排**，不多不少：
 *
 * - 上方两个红圈：增减益、放置固定物建筑；
 * - 下方大红圈：新角色落位、换章落位、开始战役、视野共享（视野共享在默认插槽里）；
 * - 7.PNG 的竖排：就是「新角色落位 / 换章落位」这两条，与上图同一个口径。
 *
 * ⚠️ **「管理（成员 / 场次）」与「战役角色卡」不进这个面板**：它们在 6.PNG 里**没有被框住**。
 * 二者是**跳转到别的页**的导航项（`/campaigns/:id/manage`、`/campaigns/:id/characters`），
 * 与「在这一屏里推进这一桌」的主持动作不是一类，所以留在顶部条的常规按钮区。
 * （第一版把它们也塞进了面板，属于超出用户圈定范围，已改回。）
 *
 * 为什么仍然逐项给 disabled/hint 而不是直接隐藏：这些动作「为什么点不了」本身就是信息
 * （没开始战役 / 没轮到谁 / 没落位角色），老版的口径是把原因写在按钮旁边，这里照搬。
 */
const v2HostItems = computed(() => {
  const items: {
    key: string
    label: string
    type?: 'default' | 'primary' | 'success' | 'warning' | 'danger'
    disabled?: boolean
    hint?: string
    /** 禁用原因旁的「下一步」出口（只在 disabled 时显示，见 CampaignHostPanel）。 */
    hintLink?: { label: string; action: string }
  }[] = [
    { key: 'buff', label: '增减益（施加 / 移除）', type: 'primary' },
    {
      key: 'grant-item',
      label: '发放物品',
      type: 'primary',
      disabled: !!grantItemBlockedReason.value,
      hint: grantItemBlockedReason.value || '给本战役在用角色发放一件启用物品（叠加 / 容量由后端校验）'
    },
    {
      key: 'place',
      label: '新角色落位',
      type: 'success',
      disabled: !!placeBlockedReason.value,
      hint: placeBlockedReason.value || `把还没有位置的 ${positionlessCharacters.value.length} 个角色放到地图上（不结束回合）`
    },
    {
      key: 'transfer',
      label: '换章落位',
      type: 'warning',
      disabled: !!transferBlockedReason.value,
      hint: transferBlockedReason.value || '把当前行动者换到另一章地图的指定格（会结束该角色本回合；不扣体力）'
    },
    {
      key: 'start',
      label: '开始战役',
      type: 'primary',
      disabled: !!startCampaignBlockedReason.value,
      hint: startCampaignBlockedReason.value || '按敏捷 → 力量 → 体质 → 魅力 → 精神排出全场行动顺序',
      // 用户 2026-12-12：战役不是进行中时，原因里已经点名「排一场并开始」，
      // 这里再给一条直达管理页的出口——读完原因不用自己找路。
      hintLink:
        board.value?.status !== 'ONGOING'
          ? { label: '去排一场并开始', action: 'goto:manage-sessions' }
          : undefined
    },
    {
      key: 'pause',
      // 用户 2026-12-13：暂停 / 恢复是同一个条目的两态（与实体状态机一一对应）。
      label: paused.value ? '恢复战役' : '暂停战役',
      type: paused.value ? 'success' : 'warning',
      disabled: !paused.value && !canPause.value,
      hint: !paused.value && !canPause.value ? '只有进行中的战役能暂停' : undefined
    },
    {
      key: 'fixed-place',
      label: fixedPlaceMode.value ? '退出放置固定物建筑' : '放置固定物建筑',
      type: fixedPlaceMode.value ? 'warning' : 'default'
    }
  ]
  return items
})

/**
 * 新版底部总面板切页签。
 *
 * 只维护 `panelTab` 一个真源：`v2DockTab` 是给页签栏画选中态用的镜像。
 * 为什么不在模板里直接 `v-model="panelTab"`：页签栏是纯展示组件，它的选中态要能和
 * 「点击页签顺带展开面板」（用户第 2 条）分开表达，所以保留这条显式管道。
 */
function onV2DockTab(next: 'action' | 'bag' | 'state' | 'equip' | 'abilities'): void {
  v2DockTab.value = next
  panelTab.value = next
  // 用户第 2 条（图 9.PNG 口径）：点具体功能 → **在桌面正面浮出悬浮面板**显示它的可操作内容。
  // 必须先显示再量尺寸：hidden 元素 offsetWidth 为 0，用兜底值会算到视口外（实测踩到过）
  v2DockFloatVisible.value = true
  void nextTick(() => {
    const box = document.querySelector('.v2-dock-body') as HTMLElement | null
    const w = box?.offsetWidth ?? Math.min(440, window.innerWidth * 0.46)
    const h = box?.offsetHeight ?? window.innerHeight * 0.74
    v2DockFloatX.value = Math.max(0, Math.round((window.innerWidth - w) / 2))
    v2DockFloatY.value = Math.max(0, Math.round((window.innerHeight - h) / 2))
  })
}

/** 批次 168 第 7 条：二级面板拖拽（只有头部是把手，坐标夹在视口内）。 */
let v2DockDragging = false
let v2DockDragOriginX = 0
let v2DockDragOriginY = 0
let v2DockDragPointerX = 0
let v2DockDragPointerY = 0
let v2DockDragWidth = 0
let v2DockDragHeight = 0

function onV2DockDragStart(event: PointerEvent): void {
  const target = event.target as HTMLElement | null
  if (target && target.closest('[data-testid="v2-dock-float-close"]')) return
  if (event.button !== 0) return
  event.preventDefault()
  v2DockDragging = true
  v2DockDragOriginX = v2DockFloatX.value
  v2DockDragOriginY = v2DockFloatY.value
  v2DockDragPointerX = event.clientX
  v2DockDragPointerY = event.clientY
  const box = (event.currentTarget as HTMLElement)?.closest('.v2-dock-body') as HTMLElement | null
  v2DockDragWidth = box?.offsetWidth ?? 0
  v2DockDragHeight = (box?.querySelector('.v2-dock-float-head') as HTMLElement | null)?.offsetHeight ?? 0
  window.addEventListener('pointermove', onV2DockDragMove)
  window.addEventListener('pointerup', onV2DockDragEnd)
  window.addEventListener('pointercancel', onV2DockDragEnd)
}

function onV2DockDragMove(event: PointerEvent): void {
  if (!v2DockDragging) return
  event.preventDefault()
  const maxX = Math.max(0, window.innerWidth - v2DockDragWidth)
  const maxY = Math.max(0, window.innerHeight - v2DockDragHeight)
  v2DockFloatX.value = Math.min(Math.max(v2DockDragOriginX + event.clientX - v2DockDragPointerX, 0), maxX)
  v2DockFloatY.value = Math.min(Math.max(v2DockDragOriginY + event.clientY - v2DockDragPointerY, 0), maxY)
}

function onV2DockDragEnd(): void {
  if (!v2DockDragging) return
  v2DockDragging = false
  window.removeEventListener('pointermove', onV2DockDragMove)
  window.removeEventListener('pointerup', onV2DockDragEnd)
  window.removeEventListener('pointercancel', onV2DockDragEnd)
}

/** 主持人面板里点了哪一项（真正调端点的地方仍在本页，组件只抛 key）。 */
function onV2HostAction(key: string): void {
  // hintLink 的出口：带 `goto:` 前缀的是「跳一步」，与普通条目共用一个入口，避免两套派发。
  if (key === 'goto:manage-sessions') {
    // 管理页的「场次」页签：带上 tab 参数直接落到场次区，少点一次。
    void router.push(`/campaigns/${campaignId.value}/manage?tab=sessions`)
    return
  }
  if (key === 'buff') {
    buffPanelVisible.value = true
    return
  }
  if (key === 'grant-item') {
    openGrantItem()
    return
  }
  if (key === 'place') {
    openPlace()
    return
  }
  if (key === 'transfer') {
    openTransfer()
    return
  }
  if (key === 'start') {
    void startCampaign()
    return
  }
  if (key === 'fixed-place') {
    toggleFixedPlaceMode()
    return
  }
  if (key === 'pause') {
    void toggleCampaignPause()
  }
}

/**
 * 暂停 / 恢复战役（用户 2026-12-13）：暂停后所有角色都不能再行动，恢复后可以继续。
 *
 * 为什么不做二次确认：暂停可随时恢复、不产生不可逆后果（结束 / 取消才要确认）。
 * 真值从服务端回来（`loadBoard` 重拉 `/board`），前端不自己改 `board.status`——
 * 否则一次失败后界面会与后端不一致，玩家看到「已恢复」却动不了。
 */
async function toggleCampaignPause(): Promise<void> {
  if (pauseActing.value) {
    return
  }
  pauseActing.value = true
  try {
    if (paused.value) {
      await campaignApi.resume(campaignId.value)
      ElMessage.success('战役已恢复：角色可以继续行动')
    } else {
      await campaignApi.pause(campaignId.value)
      ElMessage.success('战役已暂停：所有角色都不能再行动')
    }
    await loadBoard()
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    pauseActing.value = false
  }
}

/**
 * 「收起桌面」= 回到战役列表页（用户第 1 条）。
 *
 * 为什么是**跳转**而不是把页面变窄：全屏桌面是靠 `route.meta.fullScreen` 让布局不渲染侧栏，
 * 留在原地址上「退出全屏」会得到一张既没有侧栏、也不在列表页的半成品；
 * 用户口径写的是「回到战役列表页」，那就照字面做，用 `router.push` 保留浏览器后退。
 */
function exitV2Desktop(): void {
  void router.push(isPlayerMode.value ? '/my-campaigns' : '/campaigns')
}
</script>

<template>
  <!--
    根节点也带 `data-chapter-no`（批次 64）：无图分支渲染的是空态卡片、没有画布，
    冒烟需要一个**恒在**的读点；有画布时画布卡片另有同一个属性（口径一致）。
    批次 85（D107）起它 = **本次展示的地图所在章节**（跟随模式 = 行动者地图章节，可能早于进度章；
    回退 = 当前进度章节），不是「用户下拉选的那一章」——选「跟随行动者」时它照样有值。
  -->
  <div
    class="workbench"
    :class="{ 'is-v2': isV2Desktop }"
    data-testid="campaign-workbench"
    :data-chapter-no="boardChapterNo ?? ''"
    v-loading="loading"
  >
    <!--
      ================ 新版桌面 · 顶部条（用户 2026-12-12 第 3、4、1 条）================
      新版把三样东西提到桌面**最上方**：① 行动顺序（立绘带）；② 图 5 圈起来的「章节 / 刷新」
      紧跟其后（用户第 4 条：放在新版行动者顺序位置**的后面**）；③ 右上角「收起桌面」虚框按钮。
      老版的顶部条（下面那张 head-card）在新版里**不渲染**，两版内容一致、只是换了位置。
    -->
    <div v-if="isV2Desktop && board" class="v2-title-line" data-testid="v2-title-line">
      <span class="v2-title" data-testid="v2-campaign-name">{{ board.campaignName }}</span>
      <el-tag :type="campaignStatusTag" size="small" data-testid="v2-campaign-status">{{ campaignStatusLabel || board.status }}</el-tag>
      <el-text v-if="board.progressChapterName" size="small" type="info" data-testid="v2-progress-chapter">进度章节：{{ board.progressChapterName }}</el-text>
      <el-text v-if="hasMap" size="small" type="info" class="v2-map-size" data-testid="v2-map-size">{{ rowCount }} × {{ colCount }}</el-text>
      <span class="v2-title-spacer" />
      <div v-if="boardChapters.length > 0" class="chapter-picker v2-chapter-picker">
        <el-select
          v-model="chapterSelection"
          class="chapter-select"
          placeholder="选择章节"
          data-testid="v2-chapter-select"
          @change="onChapterChange"
        >
          <el-option :key="AUTO_CHAPTER" label="跟随行动者" :value="AUTO_CHAPTER" />
          <el-option
            v-for="ch in boardChapters"
            :key="ch.chapterNo"
            :label="chapterOptionLabel(ch)"
            :value="ch.chapterNo"
          />
        </el-select>
      </div>
      <el-button :loading="loading" data-testid="v2-board-refresh" @click="loadBoard">刷新</el-button>
      <el-button class="v2-exit-button" plain data-testid="v2-exit-desktop" @click="exitV2Desktop">收起桌面</el-button>
    </div>
    <div v-if="isV2Desktop && board" class="v2-top-bar" data-testid="v2-top-bar">
      <!--
        地图格（9.PNG 左上那个「地图」框）：放地图名 + 类型 / 尺寸 + 图上角色数。
        这些信息在老版是画布卡片的头部，新版上移到顶部条，所以下面画布卡片的头部在 v2
        **不再渲染**（否则同一份信息出现两遍）；`data-chapter-no` 仍留在画布卡片上给冒烟读。
      -->
      <!--
        战役名 / 状态 / 进度章：图 9 顶部只有「地图 / 行动者顺序条」，这一组属于**页面身份**，
        不进单行条（进去会把地图格和顺序条挤成两行）。放在条上方的标题行里。
      -->
      <CampaignTurnOrderStrip
        class="v2-turn-strip"
        :actors="settledTurnActors"
        :round-no="boardRoundNo"
        :current-id="board.currentActorCampaignCharacterId ?? null"
        :empty-text="turnStripHint"
        @context-menu="openTurnRosterContextMenu"
        @open-detail="onV2TurnSelect"
      >
        <template #trailing>
          <el-tag v-if="isMyTurn" type="success" effect="dark" size="small" data-testid="v2-my-turn">轮到你了，请行动</el-tag>
          <el-text v-if="mapSourceLabel" size="small" type="info" data-testid="v2-map-source">{{ mapSourceLabel }}</el-text>
        </template>
      </CampaignTurnOrderStrip>
    </div>

    <!--
      暂停中横幅（用户 2026-12-13）：所有角色都不能再行动，店家可随时恢复。
      两版都显示，放在页面级位置（不在某一版的顶部卡里），否则玩家/店家两套布局要各写一份。
    -->
    <el-alert
      v-if="board && paused"
      type="warning"
      :closable="false"
      show-icon
      class="alert"
      data-testid="board-paused-banner"
      title="战役已暂停：所有角色都不能再行动。店家恢复战役后可以继续。"
    />
    <!--
      新版：老版顶部卡里那两条常驻告警（读盘失败 / 「我的卡」提示）不能丢——
      全屏桌面把老版顶栏藏起来了，所以同样的两条在这里重挂，testid 加 v2- 前缀区分。
    -->
    <el-alert v-if="isV2Desktop && errorText" :title="errorText" type="error" :closable="false" class="alert" data-testid="v2-board-error" />
    <el-alert
      v-if="isV2Desktop && myCardsNote"
      :title="myCardsNote"
      type="warning"
      :closable="false"
      class="alert"
      data-testid="v2-board-my-cards-note"
    />

    <!-- ---------------- 顶部条：战役名 / 状态 / 回合 / 轮到谁（老版；新版走上面的 v2-top-bar） ---------------- -->
    <el-card v-if="!isV2Desktop" class="head-card">
      <template #header>
        <div class="head">
          <div class="title-line">
            <span class="title" data-testid="board-campaign-name">{{ board?.campaignName ?? '战役桌面' }}</span>
            <el-tag v-if="board" :type="campaignStatusTag" size="small" data-testid="board-campaign-status">
              {{ campaignStatusLabel || board.status }}
            </el-tag>
            <el-text v-if="board?.progressChapterName" size="small" type="info" data-testid="board-progress-chapter">
              进度章节：{{ board.progressChapterName }}
            </el-text>
            <el-text v-else-if="board" size="small" type="info">（还没有进度章节）</el-text>
          </div>
          <div class="head-actions">
            <!--
              批次 64（契约 §64.2）：章节切换器；批次 85（契约 §82 / D107）加默认项「跟随行动者」。
              选项**只来自响应的 `chapters[]`**（后端已限定 1..当前进度章节），前端不再自己算范围。
              默认项 `AUTO` = 跟随行动者：`loadBoard` **不传** `chapterNo`，换行动者自动换图；
              选具体章节 = 手动查看（与批次 64 行为逐字一致），3D / 2D / 无图三种渲染分支共用同一份数据。
            -->
            <div v-if="board && boardChapters.length > 0" class="chapter-picker">
              <el-text size="small" type="info">章节</el-text>
              <el-select
                v-model="chapterSelection"
                class="chapter-select"
                placeholder="选择章节"
                data-testid="board-chapter-select"
                @change="onChapterChange"
              >
                <el-option :key="AUTO_CHAPTER" label="跟随行动者" :value="AUTO_CHAPTER" />
                <el-option
                  v-for="ch in boardChapters"
                  :key="ch.chapterNo"
                  :label="chapterOptionLabel(ch)"
                  :value="ch.chapterNo"
                />
              </el-select>
            </div>
            <el-button :loading="loading" data-testid="board-refresh" @click="loadBoard">刷新</el-button>
            <!--
              批次 71（契约 §70.7 / §70.10）：战役增减益入口。
              **两种模式都给**：玩家也能看到自己角色身上有什么（读端点对战役可见者开放），
              只是弹窗里的「施加 / 移除」只在店家模式渲染（写端点是 `SHOP_OR_ADMIN`）。
            -->
            <el-button data-testid="campaign-buff-open" @click="buffPanelVisible = true">增减益</el-button>
            <template v-if="shopMode">
              <el-button data-testid="enter-campaign-manage" @click="router.push(`/campaigns/${campaignId}/manage`)">
                管理（成员 / 场次）
              </el-button>
              <el-button
                data-testid="enter-campaign-characters"
                @click="router.push(`/campaigns/${campaignId}/characters`)"
              >
                战役角色卡
              </el-button>
              <!-- （D164，契约 §134）：放置固定物建筑 —— 选一张已引入的卡，再点地图格落位。 -->
              <el-button
                :type="fixedPlaceMode ? 'warning' : 'default'"
                :loading="fixedPlaceBusy"
                data-testid="board-fixed-place-toggle"
                @click="toggleFixedPlaceMode"
              >
                {{ fixedPlaceMode ? '退出放置固定物建筑' : '放置固定物建筑' }}
              </el-button>
              <el-select
                v-if="fixedPlaceMode"
                v-model="fixedPlaceId"
                data-testid="board-fixed-place-select"
                class="fixed-place-select"
                placeholder="选一张已引入本战役的固定物建筑"
              >
                <el-option
                  v-for="c in fixedPlaceTargets"
                  :key="c.campaignCharacterId"
                  :label="c.characterName ?? c.campaignCharacterId"
                  :value="c.campaignCharacterId"
                />
              </el-select>
              <el-text
                v-if="fixedPlaceMode && fixedPlaceTargets.length === 0"
                size="small"
                type="warning"
                data-testid="board-fixed-place-empty"
              >
                本战役还没有在用的固定物建筑：先去「战役角色卡」页从卡池引入一张。
              </el-text>
              <el-text v-if="fixedPlaceMode && fixedPlaceHint" size="small" type="success" data-testid="board-fixed-place-hint">
                {{ fixedPlaceHint }}
              </el-text>
            </template>
            <el-button v-else @click="router.push('/my-campaigns')">返回我的战役</el-button>
          </div>
        </div>
      </template>

      <!--
        回合条（批次 127 / 契约 §120 改造）：左侧回合数，其后是**所有参与行动排序的角色立绘**，
        立绘下面写角色名；玩家卡 / NPC 卡有区分度；当前行动者立绘更大、名称高亮。
        右键立绘沿用桌面画布那**同一个**右键菜单 + 详情抽屉模块（不另造第二份详情）。
        轮到我时整条变绿（§57.7 第 4 点沿用）。
      -->
      <div
        class="turn-bar"
        :class="{ 'is-my-turn': isMyTurn }"
        data-testid="board-turn-bar"
        :data-my-turn="isMyTurn ? '1' : '0'"
      >
        <CampaignTurnOrderStrip
          :actors="settledTurnActors"
          :round-no="boardRoundNo"
          :current-id="board?.currentActorCampaignCharacterId ?? null"
          :empty-text="turnStripHint"
          @context-menu="openTurnRosterContextMenu"
          @open-detail="focusTurnRosterCharacter"
        >
          <template #trailing>
            <!-- 「轮到我」的强提示（玩家模式专用；店家恒可操作，所以不对店家亮） -->
            <el-tag v-if="isMyTurn" type="success" effect="dark" size="small" data-testid="board-my-turn">
              轮到你了，请行动
            </el-tag>
            <!--
              批次 85（契约 §82 / D107）：这张地图是**怎么选出来的**。
              - 默认「跟随当前行动者」；行动者还停在旧章时文案里带章节号（用户拍板「旧章也跟随」）；
              - 行动者为空 / 没有位置 → 「地图回退：当前进度章节」；
              - 章节下拉手动选了具体章 → 「手动查看第 N 章」。
              `data-map-source` 给冒烟直接读三值（不解析中文），`board-map-source` 读文案。
            -->
            <el-text
              v-if="mapSourceLabel"
              size="small"
              type="info"
              data-testid="board-map-source"
              :data-map-source="board?.mapSource ?? ''"
            >
              {{ mapSourceLabel }}
            </el-text>
          </template>
        </CampaignTurnOrderStrip>
      </div>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" data-testid="board-error" />
      <el-alert
        v-if="myCardsNote"
        :title="myCardsNote"
        type="warning"
        :closable="false"
        class="alert"
        data-testid="board-my-cards-note"
      />
    </el-card>

    <!--
      ---------------- 无地图空态（§54.10 / 批次 64 契约 §64.2） ----------------
      「这一章还没有地图」**不是错误**：章节清单里无图的章照样能切过来（主持人要能确认
      "下一章还没画图"），所以这里给空态而**不是**报错条、也不是白屏。
      `data-chapter-no` 与画布同一口径，冒烟在**无图分支**也能断言"切到的是哪一章"。
    -->
    <el-card v-if="board && !hasMap" data-testid="board-no-map" :data-chapter-no="boardChapterNo ?? ''">
      <el-empty description="这一章还没有地图">
        <template #description>
          <div>
            <div data-testid="board-chapter-empty">这一章还没有地图</div>
            <el-text size="small" type="info">
              这一章还没有建地图，所以没有桌面可画。先到「地图」页给这一章建一张图，再回来。
            </el-text>
          </div>
        </template>
        <el-button v-if="shopMode" type="primary" @click="router.push('/maps')">去地图页</el-button>
      </el-empty>
    </el-card>

    <!--
      主持区（批次 52 / 148）：只保留与战斗无关的主持工具——换章落位 / 开始战役 / 视野共享。
      只对店家 / 管理员出现。
      **新版桌面不渲染这张卡**：同样的功能归拢到左侧悬浮的「主持人面板」（用户第 5 条），
      老版渲染路径逐字保留（用户第 7 条：新版不得覆盖老版功能）。
    -->
    <el-card v-if="board && shopMode && !isV2Desktop" class="panel-card" data-testid="board-host-card">
      <!--
        批次 64（契约 §64.4）：主持人「换章落位」入口。
        为什么放在主持区而不是画布下：这是**主持人的搬运**（要消耗该角色本回合），
        与「站位」面板（卡主写口、不消耗回合）是两条不同出口。
      -->
      <div class="host-tools">
        <!--
          批次 153（契约 §144.2 / 用户 2026-12-07 第 7 条）：「新角色落位」——
          只给「刚加入战役、还没有确切地图位置」的角色（玩家 / NPC / 固定物建筑）第一次放上地图。
          与「换章落位」并排：两者都是主持人的搬运，但前者不结束回合、不扣体力。
        -->
        <el-button
          type="success"
          plain
          :disabled="!!placeBlockedReason"
          data-testid="board-place-character"
          @click="openPlace"
        >
          新角色落位
        </el-button>
        <el-text v-if="placeBlockedReason" size="small" type="info" data-testid="board-place-character-blocked">
          {{ placeBlockedReason }}
        </el-text>
        <el-text v-else size="small" type="info" data-testid="board-place-character-note">
          把刚加入战役、还没有位置的 {{ positionlessCharacters.length }} 个角色放到地图上（不结束回合；下一回合起参与行动排序）
        </el-text>
      </div>
      <div class="host-tools">
        <el-button
          type="warning"
          plain
          :disabled="!!transferBlockedReason"
          data-testid="board-transfer-chapter"
          @click="openTransfer"
        >
          换章落位
        </el-button>
        <el-text v-if="transferBlockedReason" size="small" type="info" data-testid="board-transfer-chapter-blocked">
          {{ transferBlockedReason }}
        </el-text>
        <el-text v-else size="small" type="info">
          把当前行动者换到另一章地图的指定格（会结束该角色本回合；不扣体力）
        </el-text>
      </div>
      <!--
        批次 66（契约 §2.2）：主持人「开始战役」入口，就在换章落位旁边。
        为什么需要它：没打过仗的战役（没有战斗可结算先手）永远停在「行动顺序未排」的
        兜底状态（待办 D85）；这个按钮让主持人**不建战斗**也能把全场顺序排出来。
        批次 124（契约 §117）：按钮改名为「开始战役」，并且**只在还没有行动顺序时可点**——
        顺序一旦排出就禁用（之后的行动轮换走「结束回合」），不再「可重复点、每次重算覆盖」。
      -->
      <div class="host-tools">
        <el-button
          type="primary"
          plain
          :loading="startCampaignActing"
          :disabled="!!startCampaignBlockedReason"
          data-testid="board-start-campaign"
          @click="startCampaign"
        >
          开始战役
        </el-button>
        <el-text
          v-if="startCampaignBlockedReason"
          size="small"
          type="info"
          data-testid="board-start-campaign-note"
        >
          {{ startCampaignBlockedReason }}
        </el-text>
        <el-text v-else size="small" type="info" data-testid="board-start-campaign-note">
          按敏捷 → 力量 → 体质 → 魅力 → 精神排出全场行动顺序（战役开始后按行动顺序轮流行动）
        </el-text>
      </div>
      <!--
        批次 153（契约 §144.7 / 用户第 5 条）：视野共享面板要能**展开 / 收起**——
        原来是一张常驻页签，NPC 多时把主持区撑得很长。现在标题行带折叠按钮，内容默认展开。
      -->
      <div class="host-section">
        <div class="host-section-head">
          <el-text strong>视野共享</el-text>
          <!--
            批次 161（契约 §151 R4 / D176 拍板 3B）：店家的「雾预览」开关。
            打开后后端按玩家口径算掩码——让店家自己确认「玩家看到的是什么」。
          -->
          <el-switch
            v-model="fogPreviewOn"
            size="small"
            active-text="雾预览"
            data-testid="board-host-fog-preview"
            @change="onFogPreviewChange"
          />
          <el-tag
            v-if="fogPreviewOn"
            size="small"
            type="warning"
            data-testid="board-host-fog-preview-badge"
          >
            预览玩家视角
          </el-tag>
          <el-button
            link
            type="primary"
            data-testid="board-host-vision-toggle"
            @click="visionPanelOpen = !visionPanelOpen"
          >
            {{ visionPanelOpen ? '收起' : '展开' }}
          </el-button>
        </div>
        <div v-show="visionPanelOpen" data-testid="board-host-vision">
            <el-text size="small" type="info">
              打开后，玩家能看到这个 NPC 视野内的格子；玩家之间默认共享各自全部角色的视野。
            </el-text>
            <el-empty
              v-if="visionShareRows.length === 0"
              description="本战役还没有 NPC 或固定物建筑"
              :image-size="60"
            />
            <div v-for="row in visionShareRows" :key="row.campaignCharacterId" class="host-tools">
              <span>{{ row.characterName }}</span>
              <el-tag size="small" :type="row.characterKind === 'FIXED_BUILDING' ? 'info' : 'warning'">
                {{ row.characterKind === 'FIXED_BUILDING' ? '固定物建筑' : 'NPC' }} · 视野 {{ row.visionRange }}
              </el-tag>
              <el-switch
                :model-value="row.shared"
                :loading="visionShareBusy === row.campaignCharacterId"
                :data-testid="'board-vision-share-' + row.campaignCharacterId"
                @change="onVisionShareChange(row, $event)"
              />
            </div>
        </div>
      </div>
    </el-card>

    <!-- ---------------- 中间画布 + 右侧行动面板 ---------------- -->
    <div v-if="board && hasMap" class="board-grid">
      <!--
        画布卡片带 `data-chapter-no`：批次 64 冒烟用它断言"切章真的切了"（批次 85 起 = 本次展示的地图所在章节）。
        3D / 2D 两个渲染器内部也各自在 `<canvas>` 上公布同一个属性（冒烟选哪个渲染器都能读）。
      -->
      <el-card ref="canvasCardRef" class="canvas-card" data-testid="board-canvas-card" :data-chapter-no="boardChapterNo ?? ''">
        <!-- 新版：地图名 / 尺寸 / 角色数已在顶部条的「地图」格里，这里不再重复一行 -->
        <template v-if="!isV2Desktop" #header>
          <div class="card-head">
            <span>{{ board.mapName ?? '地图' }}</span>
            <el-text size="small" type="info">
              {{ dict.label('MAP_TYPE', board.mapType) || board.mapType || '' }}
              · {{ rowCount }} × {{ colCount }}
              <!--
                批次 64：这里数的是**在当前这张图上**的角色，不是「本战役的角色总数」。
                用户口径「角色在 N 章图上就不在 M 章图上」——若按总数显示，切到第二章会看到
                「3 个角色」却一个棋子都没有，等于用文案否掉了规则。
              -->
              · 图上 {{ charactersOnMap.length }} / 共 {{ characters.length }} 个角色
            </el-text>
          </div>
        </template>

        <!-- 3D 优先；?renderer=2d 或本机没有 WebGL2 → 回退 2D 等距图（批次 51 / §56.2） -->
        <CampaignBoard3D
          v-if="use3d"
          ref="board3dRef"
          :row-count="rowCount"
          :col-count="colCount"
          :chapter-no="boardChapterNo"
          :cells="canvasCells"
          :buildings="canvasBuildings"
          :tokens="tokens"
          :reachable="boardHighlightCells"
          :effect-cells="boardEffectCells"
          :reachable-label="boardReachableLabel"
          :path="pathCells"
          :target-character-ids="boardTargetCharacterIds"
          :name-visible-ids="v2NameVisibleIds"
          :vision="canvasVision"
          :busy="acting"
          @cell-click="onBoardCellClick"
          @token-click="onTokenClick"
          @context-menu="onBoardContextMenu"
        />
        <CampaignBoardCanvas
          v-else
          ref="board2dRef"
          :row-count="rowCount"
          :col-count="colCount"
          :chapter-no="boardChapterNo"
          :cells="canvasCells"
          :buildings="canvasBuildings"
          :tokens="tokens"
          :reachable="boardHighlightCells"
          :effect-cells="boardEffectCells"
          :reachable-label="boardReachableLabel"
          :path="pathCells"
          :target-character-ids="boardTargetCharacterIds"
          :name-visible-ids="v2NameVisibleIds"
          :vision="canvasVision"
          :busy="acting"
          @cell-click="onBoardCellClick"
          @token-click="onTokenClick"
          @context-menu="onBoardContextMenu"
        />

        <!-- D184：动作反馈播放中的控制条——玩家可点「加速」或「跳过」（纯视觉，不影响服务端已结算的结果） -->
        <div v-if="actionFxActive" class="action-fx-bar" data-testid="action-fx-controls">
          <span class="action-fx-label" data-testid="action-fx-label">动作演出：{{ actionFxKindText }}</span>
          <el-button size="small" plain data-testid="action-fx-speed" @click="toggleActionFxSpeed">
            {{ actionFxSpeed === 1 ? '加速 ×2' : '恢复 ×1' }}
          </el-button>
          <el-button size="small" type="primary" plain data-testid="action-fx-skip" @click="skipActionFx">
            跳过
          </el-button>
        </div>

        <!-- 批次 55：右键命中说明（3D / 2D 都支持；数据来自现有 /board 聚合，不新增接口） -->
        <el-text size="small" type="info" class="board-context-hint" data-testid="board-context-hint">
          右键棋子 / 格子 / 建筑格可「查看详情」（只读，数据来自桌面聚合）
        </el-text>

        <!-- 批次 169：重置视角——把拖曳 / 旋转 / 缩放过的地图恢复到最初状态 -->
        <div class="board-view-reset-bar">
          <el-button size="small" plain data-testid="board-view-reset" @click="resetBoardView">重置视角</el-button>
        </div>

        <div class="explore-bar">
          <!-- 批次 111（契约 §103 / 业务规则 §55）：玩家不再有「站位」入口——放位由主持人安排 -->
          <el-text size="small" type="info">
            点地面格子可移动你名下的角色。站位由主持人安排；NPC 的放位在「地图编辑 → 放 NPC」。
          </el-text>
        </div>
      </el-card>

      <!-- 右侧行动面板：按「当前行动者是否属于我」启用 -->
      <!-- ---------------- 底部行动记录（§54.4 GET /actions）——老版右列；新版挪进右侧两张短框 ---------------- -->
      <el-card
        v-if="board && !isV2Desktop"
        v-loading="actionsLoading"
        class="log-card"
        data-testid="board-action-log-card"
        :style="isWideLayout && logCardHeight ? { height: `${logCardHeight}px`, boxSizing: 'border-box' } : undefined"
      >
        <template #header>
          <!--
            批次 146（D150 需求 5 / 契约 §138.3）：行动记录**服务端**筛选。
            为什么输入框与「生效条件」分开：刷新 / 行动后重拉也会调 `loadActions`，
            若它读输入框，「改了但没点查询」的筛选会被一次后台刷新悄悄生效。
          -->
          <div class="card-head">
            <span data-testid="board-action-log-title">行动记录</span>
            <div class="card-head-right">
              <el-text size="small" type="info" data-testid="board-action-count">{{ actionRows.length }} 条</el-text>
              <el-button size="small" data-testid="board-dialogue-open" @click="openDialogueDialog">对话</el-button>
              <el-button size="small" :loading="actionsLoading" data-testid="board-action-refresh" @click="loadActions">
                刷新
              </el-button>
            </div>
          </div>
          <!--
            筛选单独占一行：这张卡在窄栏里只有 320px 宽（`.board-grid` 右列），
            四个控件与「条数 / 对话 / 刷新」挤同一行会把标题压成两三行、把列表挤没。
          -->
          <div class="log-filter" data-testid="board-action-filter">
            <el-select
              v-model="actionRoundFilter"
              size="small"
              clearable
              class="log-filter-round"
              placeholder="全部回合"
              data-testid="board-action-round-filter"
            >
              <!-- 「全部回合」是显式选项（不只是 placeholder）：用户能主动选回全量，
                   与「重置」同一语义。`null` = 不带 `roundNo` 参数。 -->
              <el-option label="全部回合" :value="null" data-testid="board-action-round-all" />
              <el-option v-for="no in roundFilterOptions" :key="no" :label="`第 ${no} 回合`" :value="no" />
            </el-select>
            <el-input
              v-model="actionKeyword"
              size="small"
              clearable
              class="log-filter-keyword"
              placeholder="内容 / 角色模糊查询"
              data-testid="board-action-keyword"
              @keyup.enter="queryActions"
            />
            <el-button size="small" type="primary" :loading="actionsLoading" data-testid="board-action-query" @click="queryActions">
              查询
            </el-button>
            <el-button size="small" :loading="actionsLoading" data-testid="board-action-reset" @click="resetActionQuery">
              重置
            </el-button>
          </div>
        </template>

        <div v-if="actionRows.length > 0" class="log-list" data-testid="board-action-log">
          <div v-for="row in actionRows" :key="row.actionId" class="log-item" data-testid="board-action-row">
            <div class="log-head">
              <el-tag size="small" :style="dict.color('CAMPAIGN_ACTION_TYPE', row.actionType) ? { backgroundColor: dict.color('CAMPAIGN_ACTION_TYPE', row.actionType), borderColor: dict.color('CAMPAIGN_ACTION_TYPE', row.actionType), color: '#fff' } : {}">
                {{ row.typeLabel }}
              </el-tag>
              <span class="log-actor">{{ row.actorLabel }}</span>
              <el-text v-if="row.targetLabel !== '—'" size="small" type="info">→ {{ row.targetLabel }}</el-text>
              <el-text size="small" type="info">第 {{ row.roundNo ?? '—' }} 回合</el-text>
              <el-text size="small" type="info" class="log-time">{{ row.timeLabel }}</el-text>
            </div>
            <div v-if="row.actionType === 'SAY'" class="log-say" data-testid="board-action-say">「{{ row.sayText ?? '' }}」</div>
            <el-text v-else-if="row.detailLabel" size="small" class="log-detail">{{ row.detailLabel }}</el-text>
            <el-text v-if="row.moveLabel" size="small" type="info" class="log-detail">{{ row.moveLabel }}</el-text>
          </div>
        </div>
        <el-empty v-else :description="actionLogEmptyText" data-testid="board-action-log-empty" />
      </el-card>

      <!--
        行动面板（新版桌面改造成「桌面底部总面板」的主体，用户第 2 条）：
        页面卡片外壳保持原样（老版逐字不动），新版另外给根节点挂 `is-v2-dock`，
        由 CSS 把它压到桌面最下方、正文纵向滚动；页签栏在下面换成带图标的 CampaignActionDock。
      -->
      <el-card class="panel-card" :class="{ 'is-my-turn': isMyTurn, 'is-v2-dock': isV2Desktop }">
        <!--
          新版：卡片头整块不渲染（图 9.PNG 的底部只有一条功能条，没有标题栏）。
          「当前行动者 + 体力」移到条上方的一行里（见 `v2-dock-strip-meta`），老版头部逐字不动。
        -->
        <template v-if="!isV2Desktop" #header>
          <div class="card-head">
            <!-- 新版：底部总面板的头部只留「当前行动者 + 体力 + 收起」，标题与「查看角色」移到工具栏行（见下） -->
            <div v-if="!isV2Desktop" class="card-head-left">
              <span data-testid="board-panel-title">
                {{ panelTitleText }}
                <el-tag v-if="isMyTurn" type="success" effect="dark" size="small" class="inline-tag" data-testid="board-panel-my-turn">
                  轮到你了
                </el-tag>
              </span>
              <!--
                2026-11-24 用户反馈：店家切换查看角色的入口从「状态」页内部搬到面板标题栏；
                一次选择同时驱动「背包 / 状态 / 装备」三个页签（此前只影响状态页）。
                玩家模式**没有**这个下拉（固定自己的卡）。
              -->
              <div
                v-if="!isPlayerMode && characters.length > 0"
                class="role-picker"
                data-testid="board-panel-role-picker"
              >
                <span class="role-picker-label">查看角色</span>
                <el-select
                  v-model="viewRoleSelection"
                  size="small"
                  class="role-picker-select"
                  placeholder="选择本战役角色（在用）"
                  data-testid="board-panel-role-select"
                  @change="onViewRolePicked"
                >
                  <el-option
                    v-for="row in characters"
                    :key="row.campaignCharacterId"
                    :label="row.characterName ?? row.characterId"
                    :value="row.campaignCharacterId"
                  />
                </el-select>
              </div>
            </div>
            <div class="card-head-right">
              <!-- 新版：查看角色 / 体力条 / 页签先在底部总面板的工具栏行渲染（这里只留体力数值芯片） -->
              <el-text v-if="panelCharacter.name" size="small" type="info" data-testid="board-panel-actor">{{ panelCharacter.name }}</el-text>
              <!--
                批次 56（契约 §60.1 第 4 条）：体力数值从最右侧移到**行动面板头部**，含「当前 / 上限」。
                `board-stamina` 仍只放**当前值**（既有 e2e / 冒烟按它比对数字，别把这里改成 "x / y"）；
                上限走新 testid `board-stamina-max`，整块另有 `board-stamina-chip` 便于定位。
                窄屏：外层 flex-wrap + 本块 nowrap，数字不会被拆行（用户第 3 条：不能换行错位）。
              -->
              <span class="stamina-chip" data-testid="board-stamina-chip">
                <span class="stamina-chip-label">体力</span>
                <span class="stamina-chip-value" data-testid="board-stamina">{{ staminaDisplay.current === null ? '—' : staminaDisplay.current }}</span>
                <span class="stamina-chip-sep">/</span>
                <span class="stamina-chip-max" data-testid="board-stamina-max">{{ staminaDisplay.max === null ? '—' : staminaDisplay.max }}</span>
              </span>
            </div>
          </div>
        </template>

        <!--
          提示条：新版移进浮窗（图 9 的底部只有一条功能条，常驻提示会把它顶高）；
          老版仍在卡片正文顶部，逐字不动。
        -->
        <!-- 「轮到我」的强提示：玩家最容易漏看的就是这一条，所以单独一条 success 条 -->
        <el-alert
          v-if="isMyTurn && !isV2Desktop"
          title="轮到你了：下方选「移动 / 使用物品 / 使用技能 / 对话」执行行动（本回合可做多个动作），做完点「结束回合」交给下一位。"
          type="success"
          :closable="false"
          show-icon
          class="alert"
          data-testid="board-my-turn-alert"
        />
        <!-- 契约 §75.4 第 2 条：鬼魂态只可结束回合——提示条常驻，别让五个灰按钮无解释 -->
        <el-alert
          v-if="ghostActor && !isV2Desktop"
          :title="GHOST_ONLY_END_TURN_HINT"
          type="warning"
          :closable="false"
          show-icon
          class="alert"
          data-testid="board-ghost-only-end-turn"
        />
        <el-alert
          v-if="panelBlockedReason && !isV2Desktop"
          :title="panelBlockedReason"
          type="info"
          :closable="false"
          class="alert"
          data-testid="board-panel-blocked"
        />
        <el-alert
          v-if="exploreHint && !isV2Desktop"
          :title="exploreHint"
          type="info"
          :closable="false"
          class="alert"
          data-testid="board-panel-explore-hint"
        />
        <el-alert v-if="panelError" :title="panelError" type="error" :closable="false" class="alert" data-testid="board-panel-error" />
        <el-alert v-if="panelHint" :title="panelHint" type="success" :closable="false" class="alert" data-testid="board-panel-hint" />
        <el-alert v-if="staminaNote" :title="staminaNote" type="warning" :closable="false" class="alert" data-testid="board-stamina-note" />

        <!--
          底部「行动者总面板」条（图 9.PNG）：一排带图标的功能，点一个 → **正面浮出**该功能的内容。
          ⚠️ 条必须在浮窗容器**外面**：条是常驻入口，浮窗关掉时它还得能点（第一版把条放进容器里，
          浮窗一关整条跟着消失，点不回去了）。
        -->
        <!-- 新版：条上方一行元信息（当前行动者 / 体力 / 轮到你了），标签沿用老版读点 -->
        <div v-if="isV2Desktop" class="v2-dock-strip-meta" data-testid="v2-dock-strip-meta">
          <span class="v2-dock-strip-actor" data-testid="v2-dock-actor">{{ panelCharacter.name ?? panelTitleText }}</span>
          <span class="stamina-chip" data-testid="v2-dock-stamina-chip">
            <span class="stamina-chip-label">体力</span>
            <span class="stamina-chip-value" data-testid="v2-dock-stamina">{{ staminaDisplay.current === null ? '—' : staminaDisplay.current }}</span>
            <span class="stamina-chip-sep">/</span>
            <span class="stamina-chip-max" data-testid="v2-dock-stamina-max">{{ staminaDisplay.max === null ? '—' : staminaDisplay.max }}</span>
          </span>
          <el-tag v-if="isMyTurn" type="success" effect="dark" size="small" data-testid="v2-dock-my-turn">轮到你了</el-tag>
          <div v-if="!isPlayerMode && characters.length > 0" class="role-picker" data-testid="v2-panel-role-picker">
            <span class="role-picker-label">查看角色</span>
            <el-select
              v-model="viewRoleSelection"
              size="small"
              class="role-picker-select"
              placeholder="选择本战役角色（在用）"
              data-testid="v2-panel-role-select"
              @change="onViewRolePicked"
            >
              <el-option
                v-for="row in characters"
                :key="row.campaignCharacterId"
                :label="row.characterName ?? row.characterId"
                :value="row.campaignCharacterId"
              />
            </el-select>
          </div>
        </div>
        <CampaignActionDock
          v-if="isV2Desktop"
          :tab="v2DockTab"
          :collapsed="true"
          @update:tab="onV2DockTab"
        />
        <!--
          用户 2026-12-17：行动面板打开的子面板「失去焦点不关闭，仅能用关闭按钮关闭」；
          随后追加「行动子面板打开时允许操作地图」。
          浮窗只占它自己的矩形（z-index 26），**不再有全屏遮罩**：浮窗外的地图照常可点 / 悬停 /
          右键 / 拖曳平移 / 旋转 / 滚轮缩放（选中格子、选目标、选释放点都在浮窗开着时完成）；
          浮窗本身仍可用头部拖动让开地图。Esc、点击别处都不会关闭它，唯一出口是头部「关闭」。
        -->
        <div
          class="v2-dock-body"
          :class="{ 'is-floating': isV2Desktop && v2DockFloatVisible }"
          :style="isV2Desktop && v2DockFloatVisible ? { left: v2DockFloatX + 'px', top: v2DockFloatY + 'px' } : undefined"
          :hidden="isV2Desktop && !v2DockFloatVisible"
          data-testid="v2-dock-body"
        >
        <div
          v-if="isV2Desktop"
          class="v2-dock-float-head"
          data-testid="v2-dock-float-head"
          @pointerdown="onV2DockDragStart"
        >
          <span class="v2-dock-float-grip" data-testid="v2-dock-drag" aria-hidden="true">⠿</span>
          <span class="v2-dock-float-title">{{ v2DockFloatTitle }}</span>
          <el-button link type="primary" data-testid="v2-dock-float-close" @click="v2DockFloatVisible = false">关闭</el-button>
        </div>
        <!--
          新版：常驻提示在**浮窗里**说（条上不放提示，否则条会被顶高、地图被压扁）。
          testid 沿用老版那几个（board-my-turn-alert 等）；同一时刻只有一版在渲染，不会重复。
        -->
        <el-alert
          v-if="isV2Desktop && isMyTurn"
          title="轮到你了：在下方选「移动 / 使用物品 / 使用技能 / 对话」执行行动（本回合可做多个动作），做完点「结束回合」交给下一位。"
          type="success"
          :closable="false"
          show-icon
          class="alert"
          data-testid="v2-my-turn-alert"
        />
        <el-alert
          v-if="isV2Desktop && ghostActor"
          :title="GHOST_ONLY_END_TURN_HINT"
          type="warning"
          :closable="false"
          show-icon
          class="alert"
          data-testid="v2-ghost-only-end-turn"
        />
        <el-alert
          v-if="isV2Desktop && panelBlockedReason"
          :title="panelBlockedReason"
          type="info"
          :closable="false"
          class="alert"
          data-testid="v2-panel-blocked"
        />
        <el-alert
          v-if="isV2Desktop && exploreHint"
          :title="exploreHint"
          type="info"
          :closable="false"
          class="alert"
          data-testid="v2-panel-explore-hint"
        />
        <!--
          新版桌面工具栏行：标题 /「轮到你了」。
          批次 168 第 6 条：「查看角色」下拉已移到上方体力行（v2-dock-strip-meta），与体力芯片并列。
        -->
        <div v-if="isV2Desktop" class="v2-dock-toolbar" data-testid="v2-dock-toolbar">
          <span class="v2-dock-title" data-testid="v2-panel-title">{{ panelTitleText }}</span>
          <el-tag v-if="isMyTurn" type="success" effect="dark" size="small" data-testid="v2-panel-my-turn">轮到你了</el-tag>
        </div>
        <!--
          批次 51（§56.3）：下方四页签——行动 / 背包 / 状态 / 装备。
          新版（图 9.PNG）：这段正文整体浮在桌面正面，浮窗关闭时整块不渲染（`v2-dock-body` 上有 hidden）。
        -->
        <el-tabs v-model="panelTab" data-testid="board-panel-tabs">
          <el-tab-pane label="行动" name="action">
        <div class="panel-actions">
          <el-button
            :type="mode === 'move' ? 'primary' : 'default'"
            :disabled="!actorOperable"
            data-testid="board-move-button"
            @click="setMode('move')"
          >
            移动
          </el-button>
          <el-button
            :type="mode === 'item' ? 'primary' : 'default'"
            :disabled="!actorOperable"
            data-testid="board-item-button"
            @click="setMode('item')"
          >
            使用物品
          </el-button>
          <el-button
            :type="mode === 'skill' ? 'primary' : 'default'"
            :disabled="!actorOperable"
            data-testid="board-skill-button"
            @click="setMode('skill')"
          >
            使用技能
          </el-button>
          <el-button
            :type="mode === 'attack' ? 'primary' : 'default'"
            :disabled="!canAttack"
            :title="attackDisabledReason"
            data-testid="board-attack-button"
            @click="setMode('attack')"
          >
            攻击
          </el-button>
          <!-- 批次 147 / 契约 §139：「对话」旁的问号说明入口（el-tooltip + 内联 SVG，不新增依赖）。
               为什么和按钮包在同一个 div 里：.panel-actions 是两列网格，图标若直接当网格项
               会白白占掉一格，把后面的「结束回合」挤到下一行去 -->
          <div class="say-button-row">
            <el-button
              :type="mode === 'say' ? 'primary' : 'default'"
              :disabled="!canSay"
              :title="sayDisabledReason"
              class="say-button"
              data-testid="board-say-button"
              @click="setMode('say')"
            >
              对话
            </el-button>
            <el-tooltip placement="top" effect="dark" :show-after="120">
              <template #content>
                <div class="say-rules-tip" data-testid="board-say-rules-tip">
                  <p class="say-rules-title">对话规则</p>
                  <p>① 每个角色每个战役回合只能说一次；</p>
                  <p>② 内容最多 100 字；</p>
                  <p>③ 只能说给 8 邻格（含斜向）的角色，不选对象 = 自言自语；</p>
                  <p>④ 说话者与听者须同处一个建筑，或都在室外（入口格视为同时在内外）；</p>
                  <p>⑤ 说完后头顶出现对话框，该角色下一次行动后消失。</p>
                </div>
              </template>
              <span
                class="say-rules-icon"
                data-testid="board-say-rules"
                tabindex="0"
                role="img"
                aria-label="对话规则"
              >
                <svg viewBox="0 0 16 16" width="15" height="15" aria-hidden="true" focusable="false">
                  <circle cx="8" cy="8" r="7" fill="none" stroke="currentColor" stroke-width="1.4" />
                  <path
                    d="M6.1 6.1a1.95 1.95 0 1 1 3.1 1.6c-.7.5-.95.8-.95 1.5v.3"
                    fill="none"
                    stroke="currentColor"
                    stroke-width="1.4"
                    stroke-linecap="round"
                  />
                  <circle cx="8" cy="11.7" r="0.8" fill="currentColor" />
                </svg>
              </span>
            </el-tooltip>
          </div>
          <!-- D183（契约 §158）：赠予物品 / 探索地图——每回合各一次，前端防呆、后端 40969 兜底 -->
          <el-button
            :type="mode === 'give' ? 'primary' : 'default'"
            :disabled="!canGive"
            :title="gaveThisRound ? GIVE_ONCE_HINT : ''"
            data-testid="board-give-button"
            @click="setMode('give')"
          >
            赠予物品
          </el-button>
          <el-button
            :disabled="!canExplore"
            :title="exploredThisRound ? EXPLORE_ONCE_HINT : ''"
            data-testid="board-explore-button"
            @click="doExplore"
          >
            探索地图
          </el-button>
          <el-text size="small" type="info" class="explore-rules-hint" data-testid="board-explore-rules">
            探索地图：每回合一次，只写行动记录，不改变视野。
          </el-text>
          <!-- 批次 50（§55.3）：结束回合是**唯一**能推进「轮到谁」的动作；§57.7 第 3 点：无战斗也可用 -->
          <el-button
            type="warning"
            plain
            :disabled="!canEndTurn"
            data-testid="board-end-turn"
            @click="doEndTurn"
          >
            结束回合
          </el-button>
          <!-- 批次 50（§55.5）：代打要显式声明，并留审计日志 -->
          <el-button
            v-if="canHostForCurrent"
            type="danger"
            plain
            data-testid="board-host-button"
            @click="enableHosting"
          >
            代打（会记日志）
          </el-button>
          <el-text size="small" type="info" data-testid="board-turn-info">
            第 {{ boardRoundNo ?? '—' }} 回合 · 本回合已行动 {{ roundActionCount }} 次
          </el-text>
        </div>

        <!-- 移动：显示可达格数量与本次路径（体力数值已在面板头部：`board-stamina`） -->
        <div v-if="mode === 'move'" class="panel-body" data-testid="board-move-panel">
          <el-descriptions :column="2" border size="small">
            <el-descriptions-item label="可达格">
              <span data-testid="board-reachable-count">{{ reachable.list.length }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="本次路径">
              <span data-testid="board-path-steps">{{ pendingMove ? `${pendingMoveSteps} 格` : '—' }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="本次消耗">
              <span data-testid="board-path-cost">{{ pendingMove ? pendingMove.cost : '—' }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="目标格">
              <span data-testid="board-path-target">
                {{ pendingMove ? `(${pendingMove.rowNo}, ${pendingMove.colNo})` : '—' }}
              </span>
            </el-descriptions-item>
          </el-descriptions>

          <!--
            批次 55（用户第 4 条）：**二次确认条**。点目标格只算路径 + 高亮（不下发请求）；
            确认后才发**战役层 MOVE**（批次 77 起统一入口，请求体带 pathCells），
            然后播逐格移动动画、刷新真值。
          -->
          <div v-if="pendingMove" class="path-confirm" data-testid="board-path-confirm-bar">
            <el-text type="primary" class="path-confirm-text" data-testid="board-path-preview">
              本次移动 {{ pendingMoveSteps }} 格 / 消耗 {{ pendingMove.cost }} 点体力 /
              剩余 {{ pendingMoveRemain === null ? '—' : pendingMoveRemain }}
            </el-text>
            <div class="path-confirm-actions">
              <el-button
                type="primary"
                :loading="acting"
                data-testid="board-path-confirm"
                @click="confirmPendingMove"
              >
                确认移动
              </el-button>
              <el-button :disabled="acting" data-testid="board-path-cancel" @click="cancelPendingMove">
                取消
              </el-button>
            </div>
          </div>

          <el-text size="small" type="info" class="note">
            绿色菱形 = 本回合按剩余体力与地形消耗算出的可达格（前端 BFS，**8 邻 / 允许斜走**，批次 56 / §60.1）。
            点一格**先预览路径**（蓝色整条路径 + 下方确认条），确认后才移动并播逐格动画；
            路径消耗按**进入每一格**的 move_cost 累加（斜走不加价；后端 `stamina_cost` 记总消耗，§59.1 第 4 条）。
            进入建筑仍要经过出入口 ▲（后端 40909 / 40910 / 40911）。
          </el-text>
        </div>

        <!-- 物品：只列行动者持有中的消耗品；目标 = 距离 ≤ 该物品使用距离（含自己，§60.1） -->
        <div v-if="mode === 'item'" class="panel-body" data-testid="board-item-panel">
          <el-select
            v-model="selectedItemId"
            :loading="itemsLoading"
            placeholder="选一件消耗品（行动者持有中）"
            class="w-full"
            data-testid="board-item-select"
          >
            <el-option
              v-for="item in itemOptions"
              :key="item.characterItemId"
              :label="`${item.itemName ?? item.itemId} × ${item.quantity ?? 1}`"
              :value="item.characterItemId"
            />
          </el-select>
          <el-select
            v-model="selectedTargetId"
            :loading="itemRangesLoading"
            :placeholder="itemTargetPlaceholder"
            class="w-full"
            data-testid="board-item-target"
          >
            <el-option
              v-for="char in itemTargetCandidates"
              :key="char.campaignCharacterId"
              :label="targetLabel(char)"
              :value="char.campaignCharacterId"
            />
          </el-select>
          <el-text size="small" type="info" data-testid="board-item-target-hint">
            {{ itemTargetHint }}
          </el-text>
          <!-- 契约 §76.5：释放点（缺省跟随目标角色；点画布任意格可另选） -->
          <div class="release-row">
            <el-text size="small" type="primary" data-testid="board-release-point">
              释放点：{{ releasePointLabel }}
            </el-text>
            <el-button
              v-if="releasePoint"
              link
              type="primary"
              size="small"
              data-testid="board-release-clear"
              @click="clearReleasePoint"
            >
              清除（回到跟随目标）
            </el-button>
          </div>
          <el-text size="small" type="info" data-testid="board-effect-range-hint">{{ releasePointHint }}</el-text>
          <el-text
            size="small"
            type="info"
            data-testid="board-effect-targets"
            :data-count="effectTargets.length"
          >
            {{
              effectTargets.length === 0
                ? '作用范围内暂无角色'
                : `将被作用（${effectTargets.length}）：${effectTargets.map(effectTargetLabel).join('、')}`
            }}
          </el-text>
          <el-alert
            v-if="releaseOutOfRange"
            type="warning"
            :closable="false"
            class="alert"
            data-testid="board-release-blocked"
            :title="releaseBlockedTitle"
          />
          <el-button
            type="primary"
            :loading="acting"
            :disabled="!selectedItemId || releaseOutOfRange"
            data-testid="board-item-confirm"
            @click="doItemUse"
          >
            使用（算一次行动）
          </el-button>
          <el-text v-if="!itemsLoading && itemOptions.length === 0" size="small" type="info">
            行动者身上没有「持有中」的消耗品。
          </el-text>
        </div>

        <!-- 攻击（武器伤害）：武器可留空 = 空手（§44.1 决策 3） -->
        <div v-if="mode === 'attack'" class="panel-body" data-testid="board-attack-panel">
          <el-select
            v-model="selectedWeaponItemId"
            :loading="itemsLoading"
            placeholder="选武器（留空 = 空手）"
            class="w-full"
            data-testid="board-attack-weapon"
            @change="onWeaponSelectionChange"
          >
            <el-option label="空手" value="" />
            <el-option
              v-for="item in weaponOptions"
              :key="item.characterItemId"
              :label="item.itemName ?? item.characterItemId"
              :value="item.characterItemId"
            />
          </el-select>
          <el-select
            v-model="selectedTargetId"
            :loading="itemRangesLoading"
            :placeholder="`选目标角色（切比雪夫距离 ≤ ${attackRange} 格）`"
            class="w-full"
            data-testid="board-attack-target"
          >
            <el-option
              v-for="char in attackTargetCandidates"
              :key="char.campaignCharacterId"
              :label="char.characterName ?? char.campaignCharacterId"
              :value="char.campaignCharacterId"
            />
          </el-select>
          <el-text size="small" type="info" data-testid="board-attack-target-hint">
            {{ attackTargetHint }}
          </el-text>
          <el-button
            type="primary"
            :loading="acting"
            :disabled="!selectedTargetId"
            data-testid="board-attack-confirm"
            @click="doWeaponDamage"
          >
            攻击（算一次行动）
          </el-button>
          <el-text v-if="!itemsLoading && weaponOptions.length === 0" size="small" type="info">
            行动者手上没有装备武器（按空手结算，武器修正 0）。
          </el-text>
          <el-text v-if="itemsNote" size="small" type="warning" data-testid="board-attack-items-note">
            {{ itemsNote }}
          </el-text>
        </div>

        <!-- 技能：只列已装配 -->
        <div v-if="mode === 'skill'" class="panel-body" data-testid="board-skill-panel">
          <el-select
            v-model="selectedSkillId"
            :loading="skillsLoading || skillCooldownsLoading"
            placeholder="选一个已装配技能"
            class="w-full"
            data-testid="board-skill-select"
          >
            <el-option
              v-for="skill in skillOptions"
              :key="skill.characterSkillId"
              :label="skillOptionLabel(skill)"
              :value="skill.characterSkillId"
              :disabled="cooldownRemainingOf(skill.skillId) > 0"
            />
          </el-select>
          <!-- 冷却（只按后端查询结果禁选，不做本地推算）：有冷却行时点名「还需 N 回合」 -->
          <el-text v-if="skillCooldownSummary" size="small" type="warning" data-testid="board-skill-cooldown">
            {{ skillCooldownSummary }}
          </el-text>
          <el-text v-if="skillCooldownsNote" size="small" type="info" data-testid="board-skill-cooldown-note">
            {{ skillCooldownsNote }}
          </el-text>
          <el-text
            v-if="selectedSkillOnCooldown"
            size="small"
            type="warning"
            data-testid="board-skill-cooldown-blocked"
          >
            {{ selectedSkillCooldownReason }}
          </el-text>
          <!-- 契约 §39.6：物品消耗行由行动者指定扣哪一件（多件候选必选） -->
          <div
            v-for="cost in selectedSkillItemCosts"
            :key="cost.skillCostId"
            class="cost-row"
            data-testid="board-cast-cost-row"
          >
            <el-text size="small" type="info">{{ skillCostRowLabel(cost) }}</el-text>
            <el-select
              v-model="skillCostChoices[cost.skillCostId]"
              placeholder="选择要消耗的物品"
              class="w-full"
              :data-testid="'board-cast-cost-item-' + cost.skillCostId"
            >
              <el-option
                v-for="candidate in skillCostCandidates(cost)"
                :key="candidate.characterItemId"
                :label="(candidate.itemName ?? candidate.itemId) + ' × ' + (candidate.quantity ?? 1)"
                :value="candidate.characterItemId"
              />
            </el-select>
          </div>
          <!-- 契约 §109 / 批次 118：单体技能才选目标角色；范围技能不渲染目标下拉 -->
          <el-select
            v-if="!skillIsArea"
            v-model="selectedTargetId"
            :loading="skillRangesLoading"
            :placeholder="skillTargetPlaceholder"
            class="w-full"
            data-testid="board-skill-target"
          >
            <el-option
              v-for="char in skillTargetCandidates"
              :key="char.campaignCharacterId"
              :label="targetLabel(char)"
              :value="char.campaignCharacterId"
            />
          </el-select>
          <el-text v-if="!skillIsArea" size="small" type="info" data-testid="board-skill-target-hint">
            {{ skillTargetHint }}
          </el-text>
          <!-- 契约 §109 / 批次 118：范围技能只选释放点（不选目标角色）；单体技能不渲染释放点行 -->
          <div v-if="skillIsArea" class="release-row">
            <el-text size="small" type="primary" data-testid="board-release-point">
              释放点：{{ releasePointLabel }}
            </el-text>
            <el-button
              v-if="releasePoint"
              link
              type="primary"
              size="small"
              data-testid="board-release-clear"
              @click="clearReleasePoint"
            >
              清除（重新选点）
            </el-button>
          </div>
          <el-text size="small" type="info" data-testid="board-effect-range-hint">{{ releasePointHint }}</el-text>
          <el-text
            size="small"
            type="info"
            data-testid="board-effect-targets"
            :data-count="effectTargets.length"
          >
            {{
              effectTargets.length === 0
                ? '作用范围内暂无角色'
                : `将被作用（${effectTargets.length}）：${effectTargets.map(effectTargetLabel).join('、')}`
            }}
          </el-text>
          <el-alert
            v-if="releaseOutOfRange"
            type="warning"
            :closable="false"
            class="alert"
            data-testid="board-release-blocked"
            :title="releaseBlockedTitle"
          />
          <!-- 批次 118：伤害公式提示（小图标 + 悬浮说明） -->
          <div class="skill-formula-row">
            <el-tooltip placement="top" effect="dark" :show-after="120">
              <template #content>
                <div class="skill-formula-tip" data-testid="board-skill-formula-tip">
                  <p class="formula-title">技能伤害公式</p>
                  <p>伤害池 = 技能基础伤害 + 力量 + 精神 + 出手格伤害加成</p>
                  <p>单体：伤害 = 伤害池 − 目标体质 − 目标魅力 − 目标减伤（下限 0）</p>
                  <p>范围：每个目标 = ceil(伤害池 ÷ 作用目标数) − 目标体质 − 目标魅力 − 目标减伤（下限 0）</p>
                  <p>未命中不扣生命；生命 ≤ 0 → 不可战斗，并清空本战役增减益。</p>
                  <p>{{ skillFormulaBaseText }}</p>
                </div>
              </template>
              <span class="skill-formula-icon" data-testid="board-skill-formula-icon" tabindex="0" role="img" aria-label="伤害公式">
                <svg viewBox="0 0 16 16" width="15" height="15" aria-hidden="true" focusable="false">
                  <circle cx="8" cy="8" r="7" fill="none" stroke="currentColor" stroke-width="1.4" />
                  <path
                    d="M6.1 6.1a1.95 1.95 0 1 1 3.1 1.6c-.7.5-.95.8-.95 1.5v.3"
                    fill="none"
                    stroke="currentColor"
                    stroke-width="1.4"
                    stroke-linecap="round"
                  />
                  <circle cx="8" cy="11.7" r="0.8" fill="currentColor" />
                </svg>
              </span>
            </el-tooltip>
            <el-text size="small" type="info">伤害公式</el-text>
          </div>
          <!-- 批次 118：技能只留一个按钮——SKILL_CAST 已合并「扣消耗 + 增益 + 伤害」 -->
          <el-button
            type="primary"
            :loading="acting"
            :disabled="!selectedSkillId || releaseOutOfRange || (skillIsArea && !releasePoint) || selectedSkillOnCooldown"
            data-testid="board-skill-confirm"
            @click="doSkillCast"
          >
            施放（算一次行动）
          </el-button>
          <el-text v-if="!skillsLoading && skillOptions.length === 0" size="small" type="info">
            行动者没有「已装配」的技能。
          </el-text>
        </div>

        <!-- 对话 SAY（§54.6；目标 = 8 邻 / 切比雪夫 ≤ 1，批次 56 / §60.1） -->
        <div v-if="mode === 'say'" class="panel-body" data-testid="board-say-panel">
          <el-select
            v-model="selectedTargetId"
            clearable
            placeholder="对话对象（可选；8 邻内角色，可不选）"
            class="w-full"
            data-testid="board-say-target"
          >
            <el-option
              v-for="char in sayTargetCandidates"
              :key="char.campaignCharacterId"
              :label="char.characterName ?? char.campaignCharacterId"
              :value="char.campaignCharacterId"
            />
          </el-select>
          <el-text size="small" type="info" data-testid="board-say-target-hint">
            {{ sayTargetHint }}
          </el-text>
          <el-input
            v-model="sayText"
            type="textarea"
            :rows="3"
            maxlength="100"
            show-word-limit
            placeholder="说点什么（1~100 字；每回合只能说一次）"
            data-testid="board-say-text"
          />
          <el-button type="primary" :loading="acting" data-testid="board-say-confirm" @click="doSay">
            说出（算一次行动）
          </el-button>
        </div>

        <!-- D183（契约 §158）：赠予物品 GIVE_ITEM——目标 / 物品 / 数量，后端校验邻格 / 视野 / 建筑内外 / 容量 -->
        <div v-if="mode === 'give'" class="panel-body" data-testid="board-give-panel">
          <el-select
            v-model="giveTargetId"
            clearable
            placeholder="赠予对象（8 邻格内、本战役在用的存活角色）"
            class="w-full"
            data-testid="board-give-target"
          >
            <el-option
              v-for="char in giveTargetCandidates"
              :key="char.campaignCharacterId"
              :label="char.characterName ?? char.campaignCharacterId"
              :value="char.campaignCharacterId"
            />
          </el-select>
          <el-select
            v-model="giveItemId"
            clearable
            placeholder="选一件行动者持有中的物品"
            class="w-full"
            data-testid="board-give-item"
          >
            <el-option
              v-for="row in giveItemCandidates"
              :key="row.characterItemId"
              :label="`${row.itemName ?? row.itemId} × ${row.quantity ?? 1}`"
              :value="row.characterItemId"
            />
          </el-select>
          <el-text size="small" type="info">
            后端会校验八邻格、视野与建筑内外（不满足会拒绝）；可堆叠物品数量 1..持有数，不可堆叠只能 1；死亡状态的角色不可赠予。
          </el-text>
          <div class="give-quantity-row">
            <el-text size="small">数量</el-text>
            <el-input-number
              v-model="giveQuantity"
              :min="1"
              :max="99"
              size="small"
              data-testid="board-give-quantity"
            />
          </div>
          <el-button
            type="primary"
            :loading="acting"
            :disabled="!giveTargetId || !giveItemId"
            data-testid="board-give-confirm"
            @click="doGiveItem"
          >
            赠予（算一次行动）
          </el-button>
        </div>

          </el-tab-pane>

          <el-tab-pane label="背包" name="bag">
            <!--
              批次 99 第二部分（D122 / 契约 §91.9）：玩家卡在战役中时，战役外的管理界面被禁用，
              物品 / 装备的调整只能在这里做——一个入口进管理弹窗（与「我的角色卡」同一个面板）。
            -->
            <div v-if="isPlayerMode" class="manage-bar" data-testid="board-manage-bar-items">
              <el-button
                type="primary"
                size="small"
                :disabled="!panelCharacter.id"
                data-testid="board-manage-items"
                @click="manageItemsVisible = true"
              >
                管理物品 / 装备
              </el-button>
              <el-text size="small" type="info">
                战役中只能在战役里调整：加物品（从仓库取出）/ 装备 / 卸下 / 移除
              </el-text>
            </div>
            <CampaignBagPanel
              :key="panelReloadKey"
              :character-id="panelCharacter.id"
              :character-name="panelCharacter.name"
              :campaign-character-id="viewedNpcCampaignCharacterId"
            />
          </el-tab-pane>
          <el-tab-pane label="状态" name="state">
            <!--
              批次 84（契约 §81.6）；2026-11-24 用户反馈修订：状态页不再自带角色下拉——
              看哪张卡由面板标题栏的「查看角色」统一决定（背包 / 状态 / 装备同步）。
              「升级 / 加点」成功后面板 emit `changed`，这里**复用页面已有的** `loadBoard` 重拉 `/board`
              （不新造第二套刷新逻辑）。
            -->
            <CampaignStatePanel
              :character-id="panelCharacter.id"
              :character-name="panelCharacter.name"
              :map-id="board?.mapId ?? null"
              :board-character="panelBoardCharacter"
              :campaign-id="campaignId"
              :campaign-character-id="viewedNpcCampaignCharacterId"
              :growth-locked-reason="growthLockedReason"
              @changed="loadBoard"
            />
          </el-tab-pane>
          <el-tab-pane label="装备" name="equip">
            <div v-if="isPlayerMode" class="manage-bar" data-testid="board-manage-bar-equip">
              <el-button
                type="primary"
                size="small"
                :disabled="!panelCharacter.id"
                data-testid="board-manage-equip"
                @click="manageItemsVisible = true"
              >
                管理物品 / 装备
              </el-button>
              <el-text size="small" type="info">
                与「背包」页签同一个管理弹窗：装备 / 卸下 / 移除都在那里
              </el-text>
            </div>
            <CampaignEquipPanel
              :key="panelReloadKey"
              :character-id="panelCharacter.id"
              :character-name="panelCharacter.name"
              :campaign-character-id="viewedNpcCampaignCharacterId"
            />
          </el-tab-pane>
          <!--
            批次 99 第二部分（D122 / 契约 §91.9）：「技能 / 天赋」页签；2026-11-25 用户反馈起
            **店家模式也有**（此前只在玩家模式渲染）——店家查看自己的 NPC 卡可直接授予 / 解除授予，
            查看玩家卡时面板自动隐藏授予控件、并禁用「解除授予」（§102）。
            与「我的角色卡」共用同一个面板；写接口带 `campaignId` 上下文，服务端才放行。
          -->
          <el-tab-pane label="技能 / 天赋" name="abilities">
            <el-empty
              v-if="!panelCharacter.id"
              :description="isPlayerMode ? '我在本战役里没有在用的角色卡' : '本战役没有可查看的角色卡'"
              data-testid="board-abilities-empty"
            />
            <CharacterAbilitiesPanel
              v-else
              :key="`${panelCharacter.id}-${panelBoardCharacter?.campaignCharacterId ?? ''}`"
              :character-id="panelCharacter.id"
              :character-name="panelCharacter.name ?? undefined"
              :character-kind="panelBoardCharacter?.characterKind ?? (isPlayerMode ? 'PLAYER' : 'NPC')"
              :campaign-id="campaignId"
              :campaign-character-id="viewedNpcCampaignCharacterId"
              @changed="loadBoard"
            />
          </el-tab-pane>
        </el-tabs>

        <!-- 角色状态（抽出成组件：两版共用同一份列定义，各自选 testid 前缀） -->
        <CampaignCharacterRoster
          v-if="!isV2Desktop"
          testid="board-roster"
          :rows="visibleCharacterRows"
        />
        </div>
      </el-card>
    </div>

    <!--
      ================ 新版桌面 · 右侧两张并列短框（用户第 6 条）================
      行动记录与对话记录各自一张卡、各自可展开 / 收起；两张卡里的列表沿用与老版同一套
      行渲染（`actionRows` / `dialogueRows` 同一份计算属性，不另算一遍）。
    -->
    <div v-if="isV2Desktop && board" class="v2-log-float" data-testid="v2-log-area">
      <!--
        角色状态表（用户第 2 条明确「行动者面板**不含**下面角色状态列表」）：
        它不进底部总面板，改成右侧一列里的一张可折叠短卡，与两张日志框并排；
        老的 `board-roster` 读点仍在老版桌面里，两者各自独立。
      -->
      <section class="v2-roster-box" data-testid="v2-roster-box">
        <button
          type="button"
          class="v2-roster-head"
          data-testid="v2-roster-toggle"
          :aria-expanded="v2RosterOpen"
          @click="v2RosterOpen = !v2RosterOpen"
        >
          <span class="v2-roster-name">角色状态</span>
          <span class="v2-roster-count">{{ visibleCharacterRows.length }} 个角色</span>
          <span class="v2-roster-toggle">{{ v2RosterOpen ? '收起' : '展开' }}</span>
        </button>
        <div v-if="v2RosterOpen" class="v2-roster-body" data-testid="v2-roster-body">
          <CampaignCharacterRoster testid="v2-roster" :rows="visibleCharacterRows" />
        </div>
      </section>
      <CampaignLogDock
        :action-count="actionRows.length"
        :dialogue-count="dialogueRows.length"
        :action-open="v2ActionLogOpen"
        :dialogue-open="v2DialogueOpen"
        @update:action-open="v2ActionLogOpen = $event"
        @update:dialogue-open="v2DialogueOpen = $event"
      >
        <template #action>
          <!--
            老版行动记录卡头部的四件套（回合筛选 / 关键词 / 查询 / 重置）在新版是**卡内首行**：
            短框的标题行只放「名称 + 条数 + 开合」，控件塞进标题行会把 288px 宽挤成多行。
            功能与老版逐字一致（同样走服务端筛选，`appliedQuery` 才是生效条件）。
          -->
          <div class="log-filter v2-log-filter" data-testid="v2-action-filter">
            <el-select
              v-model="actionRoundFilter"
              size="small"
              clearable
              class="log-filter-round"
              placeholder="全部回合"
              data-testid="v2-action-round-filter"
            >
              <el-option label="全部回合" :value="null" />
              <el-option v-for="no in roundFilterOptions" :key="no" :label="`第 ${no} 回合`" :value="no" />
            </el-select>
            <el-input
              v-model="actionKeyword"
              size="small"
              clearable
              class="log-filter-keyword"
              placeholder="内容 / 角色模糊查询"
              data-testid="v2-action-keyword"
              @keyup.enter="queryActions"
            />
            <el-button size="small" type="primary" :loading="actionsLoading" data-testid="v2-action-query" @click="queryActions">
              查询
            </el-button>
            <el-button size="small" :loading="actionsLoading" data-testid="v2-action-reset" @click="resetActionQuery">
              重置
            </el-button>
          </div>
          <div v-loading="actionsLoading" class="v2-log-list" data-testid="v2-action-log">
            <div v-for="row in actionRows" :key="row.actionId" class="log-item" data-testid="v2-action-row">
              <div class="log-head">
                <el-tag
                  size="small"
                  :style="dict.color('CAMPAIGN_ACTION_TYPE', row.actionType) ? { backgroundColor: dict.color('CAMPAIGN_ACTION_TYPE', row.actionType), borderColor: dict.color('CAMPAIGN_ACTION_TYPE', row.actionType), color: '#fff' } : {}"
                >
                  {{ row.typeLabel }}
                </el-tag>
                <span class="log-actor">{{ row.actorLabel }}</span>
                <el-text v-if="row.targetLabel !== '—'" size="small" type="info">→ {{ row.targetLabel }}</el-text>
                <el-text size="small" type="info">第 {{ row.roundNo ?? '—' }} 回合</el-text>
                <el-text size="small" type="info" class="log-time">{{ row.timeLabel }}</el-text>
              </div>
              <div v-if="row.actionType === 'SAY'" class="log-say">「{{ row.sayText ?? '' }}」</div>
              <el-text v-else-if="row.detailLabel" size="small" class="log-detail">{{ row.detailLabel }}</el-text>
              <el-text v-if="row.moveLabel" size="small" type="info" class="log-detail">{{ row.moveLabel }}</el-text>
            </div>
            <el-empty v-if="actionRows.length === 0" :description="actionLogEmptyText" data-testid="v2-action-log-empty" />
          </div>
        </template>
        <template #dialogue>
          <!--
            老版对话记录是**弹窗 + 三个筛选项**（回合 / 角色 / 关键词）。新版把它做成右侧短框，
            短框宽度放不下三个下拉，所以：筛选项全部保留但折成两行，另留「展开完整弹窗」入口
            （打开的就是老版同一个 `board-dialogue-dialog`，功能不丢）。
          -->
          <div class="log-filter v2-log-filter" data-testid="v2-dialogue-filter">
            <el-select
              v-model="dialogueRoundFilter"
              size="small"
              clearable
              class="log-filter-round"
              placeholder="全部回合"
              data-testid="v2-dialogue-round-filter"
            >
              <el-option label="全部回合" :value="null" />
              <el-option v-for="no in roundFilterOptions" :key="no" :label="`第 ${no} 回合`" :value="no" />
            </el-select>
            <el-select
              v-model="dialogueRoleFilter"
              size="small"
              clearable
              filterable
              class="dialogue-filter-role"
              placeholder="全部角色"
              data-testid="v2-dialogue-role-filter"
            >
              <el-option
                v-for="char in characters"
                :key="char.campaignCharacterId"
                :label="char.characterName ?? char.characterId"
                :value="char.campaignCharacterId"
              />
            </el-select>
            <el-input
              v-model="dialogueKeyword"
              size="small"
              clearable
              class="log-filter-keyword"
              placeholder="对话内容 / 角色模糊查询"
              data-testid="v2-dialogue-keyword"
              @keyup.enter="queryDialogues"
            />
            <el-button size="small" type="primary" :loading="dialogueLoading" data-testid="v2-dialogue-query" @click="queryDialogues">
              查询
            </el-button>
            <el-button size="small" :loading="dialogueLoading" data-testid="v2-dialogue-reset" @click="resetDialogueQuery">
              重置
            </el-button>
            <!-- 短框放不下完整版式时仍要能回到老版那个弹窗（功能不丢） -->
            <el-button size="small" data-testid="v2-dialogue-open" @click="openDialogueDialog">大窗查看</el-button>
          </div>
          <div class="v2-log-list" data-testid="v2-dialogue-list">
            <div v-for="row in dialogueRows" :key="row.dialogueId" class="log-item" data-testid="v2-dialogue-row">
              <div class="log-head">
                <span class="log-actor">{{ row.speakerLabel }}</span>
                <span class="dialogue-arrow">→</span>
                <el-tag v-if="!row.listenerCampaignCharacterId" size="small" type="info">{{ row.listenerLabel }}</el-tag>
                <span v-else>{{ row.listenerLabel }}</span>
                <el-text size="small" type="info">第 {{ row.roundLabel }} 回合</el-text>
                <el-text size="small" type="info" class="log-time">{{ row.timeLabel }}</el-text>
              </div>
              <div class="log-say">「{{ row.sayText }}」</div>
              <el-text size="small" type="info" class="log-detail">听到：{{ row.heardLabel }}</el-text>
            </div>
            <el-empty v-if="dialogueRows.length === 0" :description="dialogueEmptyText" data-testid="v2-dialogue-empty" />
          </div>
        </template>
      </CampaignLogDock>
    </div>

    <!--
      ================ 新版桌面 · 左侧主持人面板（用户第 5 条）================
      仅店家可见（`shopMode`）——玩家版本整个组件不挂载，连位置状态都不参与渲染。
      收起后留一个「主持人面板」小挂钮，否则收起来就再也点不出来了。
    -->
    <CampaignHostPanel
      v-if="isV2Desktop && shopMode && board"
      :visible="v2HostPanelVisible"
      :x="v2HostPanelX"
      :y="v2HostPanelY"
      :items="v2HostItems"
      @update:visible="v2HostPanelVisible = $event"
      @update:x="v2HostPanelX = $event"
      @update:y="v2HostPanelY = $event"
      @action="onV2HostAction"
      @hint-link="onV2HostAction"
    >
      <!--
        放置固定物建筑**进入模式后**才出现的三件：卡池下拉 / 空态提示 / 成功提示。
        它们必须跟着「放置固定物建筑」这个条目一起搬家——否则新版点了条目、却没有任何卡池可选，
        功能就在新版里被弄丢了（用户第 7 条：新版不得覆盖老版功能）。
      -->
      <div v-if="fixedPlaceMode" class="host-section v2-host-fixed-place" data-testid="v2-host-fixed-place">
        <el-select
          v-model="fixedPlaceId"
          size="small"
          data-testid="v2-fixed-place-select"
          class="fixed-place-select"
          placeholder="选一张已引入本战役的固定物建筑"
        >
          <el-option
            v-for="c in fixedPlaceTargets"
            :key="c.campaignCharacterId"
            :label="c.characterName ?? c.campaignCharacterId"
            :value="c.campaignCharacterId"
          />
        </el-select>
        <el-text
          v-if="fixedPlaceTargets.length === 0"
          size="small"
          type="warning"
          data-testid="v2-fixed-place-empty"
        >
          本战役还没有在用的固定物建筑：先去「战役角色卡」页从卡池引入一张。
        </el-text>
        <el-text
          v-if="fixedPlaceHint"
          size="small"
          type="success"
          data-testid="v2-fixed-place-hint"
        >{{ fixedPlaceHint }}</el-text>
      </div>
      <!-- 行动排序 NPC 指定（用户 2026-12-19）：只对普通 NPC；玩家卡 / 固定物建筑不列 -->
      <div class="host-section v2-host-turn" data-testid="v2-host-turn-section">
        <div class="host-section-head">
          <el-text strong>行动排序 NPC 指定</el-text>
          <el-button
            link
            type="primary"
            data-testid="v2-host-turn-toggle"
            @click="turnDesignationPanelOpen = !turnDesignationPanelOpen"
          >
            {{ turnDesignationPanelOpen ? '收起' : '展开' }}
          </el-button>
        </div>
        <div v-show="turnDesignationPanelOpen" data-testid="v2-host-turn">
          <el-text size="small" type="info">
            与玩家角色在同一张地图上的 NPC 自动参与行动排序；其它地图上的 NPC 需要在这里指定后才参与。
          </el-text>
          <el-empty
            v-if="turnDesignationRows.length === 0"
            description="本战役还没有在用的普通 NPC"
            :image-size="50"
          />
          <div
            v-for="row in turnDesignationRows"
            :key="row.campaignCharacterId"
            class="host-tools turn-designation-row"
            :data-testid="'v2-turn-row-' + row.campaignCharacterId"
          >
            <span class="vision-name">{{ row.characterName }}</span>
            <el-text size="small" type="info">
              {{ row.participating ? '参与中' : row.designated ? '已指定' : '未参与' }}
            </el-text>
            <el-switch
              :model-value="row.designated"
              :loading="turnDesignationBusy === row.campaignCharacterId"
              :data-testid="'v2-turn-designated-' + row.campaignCharacterId"
              @change="onTurnDesignationChange(row, $event)"
            />
          </div>
        </div>
      </div>
      <!-- AI 托管（决策协议 v2.0）：角色级开关 / 不可指定原因 / 降级失败原因 -->
      <div class="host-section v2-host-ai" data-testid="v2-host-ai-section">
        <div class="host-section-head">
          <el-text strong>AI 托管</el-text>
          <el-button link type="primary" data-testid="v2-host-ai-toggle" @click="aiHostingPanelOpen = !aiHostingPanelOpen">
            {{ aiHostingPanelOpen ? '收起' : '展开' }}
          </el-button>
        </div>
        <div v-show="aiHostingPanelOpen" data-testid="v2-host-ai">
          <el-text size="small" type="info">
            AI 只在轮到此角色时连续决策；超时 / 失败 / 非法重试用尽会关闭该角色托管并保留失败原因，不影响其他角色。
          </el-text>
          <el-empty v-if="aiHostingRows.length === 0" description="本战役还没有在用的 NPC" :image-size="50" />
          <div
            v-for="row in aiHostingRows"
            :key="row.campaignCharacterId"
            class="ai-host-row"
            :data-testid="'v2-ai-row-' + row.campaignCharacterId"
          >
            <div class="host-tools turn-designation-row">
              <span class="vision-name">{{ row.characterName }}</span>
              <el-tag v-if="row.current" size="small" type="success">当前行动者</el-tag>
              <el-tag v-if="row.hosted && !row.fixed" size="small" type="primary" :data-testid="'v2-ai-state-' + row.campaignCharacterId">
                {{ row.current ? 'AI 决策中' : 'AI 托管中' }}
              </el-tag>
              <el-switch
                :model-value="row.hosted && !row.fixed"
                :loading="aiHostingBusy === row.campaignCharacterId"
                :disabled="row.fixed || (!row.hosted && !!row.blockedReason)"
                :data-testid="'v2-ai-hosted-' + row.campaignCharacterId"
                @change="onAiHostingChange(row, $event)"
              />
            </div>
            <el-text
              v-if="!row.hosted && row.blockedReason"
              size="small"
              type="warning"
              :data-testid="'v2-ai-blocked-' + row.campaignCharacterId"
            >不可指定：{{ row.blockedReason }}</el-text>
            <el-text
              v-if="!row.hosted && row.failureReason"
              size="small"
              type="danger"
              :data-testid="'v2-ai-failure-' + row.campaignCharacterId"
            >AI 已降级并关闭：{{ row.failureReason }}</el-text>
          </div>
        </div>
      </div>
      <!-- 视野共享（原主持区的一块）：数据与交互都在页面侧，形态与整行按钮不同，走默认插槽 -->
      <div class="host-section v2-host-vision" data-testid="v2-host-vision-section">
        <div class="host-section-head">
          <el-text strong>视野共享</el-text>
          <el-switch
            v-model="fogPreviewOn"
            size="small"
            active-text="雾预览"
            data-testid="v2-host-fog-preview"
            @change="onFogPreviewChange"
          />
          <el-button link type="primary" data-testid="v2-host-vision-toggle" @click="visionPanelOpen = !visionPanelOpen">
            {{ visionPanelOpen ? '收起' : '展开' }}
          </el-button>
        </div>
        <div v-show="visionPanelOpen" data-testid="v2-host-vision">
          <el-text size="small" type="info">打开后，玩家能看到这个 NPC 视野内的格子；玩家之间默认共享各自全部角色的视野。</el-text>
          <el-empty v-if="visionShareRows.length === 0" description="本战役还没有 NPC 或固定物建筑" :image-size="50" />
          <div v-for="row in visionShareRows" :key="row.campaignCharacterId" class="host-tools">
            <span class="vision-name">{{ row.characterName }}</span>
            <el-switch
              :model-value="row.shared"
              :loading="visionShareBusy === row.campaignCharacterId"
              :data-testid="'v2-vision-share-' + row.campaignCharacterId"
              @change="onVisionShareChange(row, $event)"
            />
          </div>
        </div>
      </div>
    </CampaignHostPanel>
    <!--
      主持人面板收起后的挂钮（只在店家 / 新版桌面出现）。
      **位置 = 面板的 x/y**：用户要求「拖动后收起，挂钮停在拖到的位置」，所以这里吃同一份状态，
      不再固定写 left/top（那样收起会跳回左上角，看不出刚才拖过）。
    -->
    <el-button
      v-if="isV2Desktop && shopMode && board && !v2HostPanelVisible"
      class="v2-host-restore"
      plain
      data-testid="v2-host-restore"
      :style="{ left: `${v2HostPanelX}px`, top: `${v2HostPanelY}px` }"
      @click="v2HostPanelVisible = true"
    >
      主持人面板
    </el-button>


    <!--
      批次 71（契约 §70.7 / §70.10）：战役增减益弹窗。
      `characters` 直接用 `/board` 的角色聚合（施加弹窗的角色下拉要在用的卡，§70.7 判序第 3 条），
      实例行由面板自己读端点——**不经过** `/board`（那里没有增减益字段）。
    -->
    <CampaignBuffPanel
      v-model="buffPanelVisible"
      :campaign-id="campaignId"
      :characters="characters"
      :can-apply="shopMode"
      @changed="loadBoard"
    />

    <!--
      D183（契约 §158）：主持人【发放物品】弹窗。
      角色下拉取 board.characters（本战役在用）；物品定义只列启用项；数量 ≥ 1。
      写走 POST /api/campaigns/{id}/actions/grant-item；成功后重读被选角色背包 + 重拉桌面。
    -->
    <el-dialog
      v-model="grantItemVisible"
      title="发放物品（主持人）"
      width="520px"
      data-testid="board-grant-item-dialog"
    >
      <el-alert
        v-if="grantItemError"
        :title="grantItemError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="board-grant-item-error"
      />
      <el-form label-width="90px">
        <el-form-item label="目标角色">
          <el-select
            v-model="grantItemTarget"
            class="w-full"
            placeholder="选本战役在用角色"
            data-testid="board-grant-target"
          >
            <el-option
              v-for="char in grantItemTargetCandidates"
              :key="char.campaignCharacterId"
              :label="char.characterName ?? char.campaignCharacterId"
              :value="char.campaignCharacterId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="物品定义">
          <el-select
            v-model="grantItemId"
            class="w-full"
            filterable
            placeholder="选启用中的物品定义"
            data-testid="board-grant-item"
          >
            <el-option
              v-for="def in grantItemDefinitions"
              :key="def.itemId"
              :label="def.itemName"
              :value="def.itemId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="数量">
          <el-input-number
            v-model="grantItemQuantity"
            :min="1"
            :max="99"
            size="small"
            data-testid="board-grant-quantity"
          />
        </el-form-item>
      </el-form>
      <el-text size="small" type="info">
        直接发放到该角色背包（可堆叠物品自动合并）；容量不足 / 物品未启用会被后端拒绝（40013 / 40014）；死亡状态的角色不可发放。
      </el-text>
      <template #footer>
        <el-button data-testid="board-grant-cancel" @click="grantItemVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="grantItemActing"
          data-testid="board-grant-submit"
          @click="submitGrantItem"
        >
          确认发放
        </el-button>
      </template>
    </el-dialog>

    <!--
      批次 64（契约 §64.4）：「换章落位」弹窗。
      角色固定为**当前行动者**（只读展示，不做选择——用户口径就是"该角色的回合才能换"）；
      坐标口径与位置接口一致：**0 起**的 `rowNo` / `colNo`（见 `40003` 文案），
      这里不另造一套 1 起坐标，否则同一张图会出现两套编号。
    -->
    <el-dialog
      v-model="transferVisible"
      title="换章落位（会结束该角色本回合）"
      width="720px"
      data-testid="board-transfer-dialog"
    >
      <el-alert
        v-if="transferError"
        :title="transferError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="board-transfer-error"
      />
      <el-form label-width="90px">
        <el-form-item label="角色">
          <el-text data-testid="board-transfer-actor">
            {{ transferActor?.characterName ?? '—' }}
          </el-text>
          <el-text size="small" type="info" class="inline-note">待换章的角色（换完本回合结束）</el-text>
        </el-form-item>
      </el-form>
      <!--
        批次 153（契约 §144.7 / 用户 2026-12-07 第 6 条）：位置选择改成**战役桌面的立体形式**，
        由鼠标点选；服务端接口与坐标口径（0 起 rowNo / colNo）逐字不变。
      -->
      <CampaignPlacePicker
        :campaign-id="campaignId"
        :chapters="transferChapterOptions"
        :initial-chapter-no="boardChapterNo"
        data-testid="board-transfer-picker"
        @pick="onTransferPick"
      />
      <el-text size="small" type="info" class="inline-note">
        换章落位是主持人的搬运：不扣体力，但会写一条换章记录并「结束该角色本回合」。
        前置由后端判定（没轮到 / 本回合已行动 / 该章没推进到 / 目标格不可用 / 该格已有人）。
      </el-text>
      <template #footer>
        <el-button data-testid="board-transfer-cancel" @click="transferVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="transferActing"
          :disabled="!transferPick"
          data-testid="board-transfer-submit"
          @click="submitTransfer"
        >
          确认换章
        </el-button>
      </template>
    </el-dialog>

    <!--
      批次 153（契约 §144.2 / 用户 2026-12-07 第 7 条）：「新角色落位」弹窗。
      角色只能从「还没落位」的候选里选；位置同样在战役桌面上点选（与换章落位同一个选择器）。
    -->
    <el-dialog
      v-model="placeVisible"
      title="新角色落位（不结束回合；从下一回合起参与行动排序）"
      width="760px"
      data-testid="board-place-dialog"
    >
      <el-alert
        v-if="placeError"
        :title="placeError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="board-place-error"
      />
      <el-form label-width="90px">
        <el-form-item label="角色">
          <el-select
            v-model="placeTargetId"
            class="place-target-select"
            placeholder="选择要落位的角色"
            data-testid="board-place-target"
            @change="onPlaceTargetChange"
          >
            <el-option
              v-for="char in positionlessCharacters"
              :key="char.campaignCharacterId"
              :label="`${char.characterName ?? char.campaignCharacterId}（${kindLabelOf(char.characterKind)}）`"
              :value="char.campaignCharacterId"
            />
          </el-select>
          <el-text size="small" type="info" class="inline-note">
            只列「还没有地图位置」的在用角色（玩家 / NPC / 固定物建筑）
          </el-text>
        </el-form-item>
      </el-form>
      <CampaignPlacePicker
        :campaign-id="campaignId"
        :chapters="boardChapters"
        :initial-chapter-no="boardChapterNo"
        :preview-character="placePreviewCharacter"
        data-testid="board-place-picker"
        @pick="onPlacePick"
      />
      <el-text size="small" type="info" class="inline-note">
        落位是主持人的安排：不扣体力、不结束任何人的回合；
        这个角色从「放置后的下一个回合」开始参与行动排序（战役还没开始时由「开始战役」一并排入）。
      </el-text>
      <template #footer>
        <el-button data-testid="board-place-cancel" @click="placeVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="placeActing"
          :disabled="!placePick || !placeTargetId"
          data-testid="board-place-submit"
          @click="submitPlace"
        >
          确认落位
        </el-button>
      </template>
    </el-dialog>

    <!--
      批次 55 / 待办 D80：右键菜单（自定义浮层）。
      3D 与 2D 画布发同一种载荷（BoardContextTarget），命中优先级：棋子 → 建筑格 → 普通格子。
    -->
    <div
      v-if="contextMenu"
      class="board-context-menu"
      :style="{ left: `${contextMenu.x}px`, top: `${contextMenu.y}px` }"
      data-testid="board-context-menu"
      @contextmenu.prevent
      @click.stop
    >
      <button
        type="button"
        class="board-context-item"
        data-testid="board-context-menu-item"
        @click="openContextDetail"
      >
        {{ contextMenuText }}
      </button>
    </div>

    <!-- 详情抽屉：只读骨架（无数据的字段显示「—」；数据全部来自已有 /board 聚合） -->
    <el-drawer
      v-model="detailVisible"
      :title="detailTitle"
      size="420px"
      data-testid="board-detail-drawer"
    >
      <div :data-testid="`board-detail-${detailTarget?.kind ?? 'none'}`">
        <!-- 批次 118：角色详情顶部展示立绘（来自 /board 的 portraitUrl） -->
        <img
          v-if="detailPortraitUrl"
          :src="detailPortraitUrl"
          alt="角色立绘"
          class="detail-portrait"
          data-testid="board-detail-character-portrait"
        />
        <el-descriptions :column="1" border size="small">
          <el-descriptions-item v-for="row in detailRows" :key="row.key" :label="row.label">
            <span :data-testid="`board-detail-${row.key}`">{{ row.value }}</span>
          </el-descriptions-item>
        </el-descriptions>
      </div>
      <el-text size="small" type="info" class="note">
        只读详情：数据来自桌面聚合（`GET /campaigns/{id}/board`）；格增减益来自桌面聚合的 `cellBuffs`。
      </el-text>
    </el-drawer>

    <!--
      战役内的「物品 / 装备」管理弹窗（批次 99 第二部分 / D122 / 契约 §91.9）。
      与「我的角色卡」同一个面板；区别只有 `campaign-id`——写接口带上下文，服务端才放行。
      关闭即卸载（`destroy-on-close` + `v-if`），再次打开重新拉取，避免展示陈旧行。
    -->
    <el-dialog
      v-model="manageItemsVisible"
      :title="`物品 / 装备：${panelCharacter.name ?? ''}`"
      width="960px"
      destroy-on-close
      data-testid="board-manage-items-dialog"
    >
      <CharacterItemsPanel
        v-if="manageItemsVisible && panelCharacter.id"
        :character-id="panelCharacter.id"
        :character-name="panelCharacter.name ?? undefined"
        character-kind="PLAYER"
        :campaign-id="campaignId"
        :campaign-character-id="viewedNpcCampaignCharacterId"
        @changed="onManagedItemsChanged"
      />
    </el-dialog>

    <!--
      批次 146（D150 需求 4 / 契约 §138.3、§138.4 第 3 步）：对话查看弹窗。
      默认按发生顺序展示本战役全部对话（服务端已按 created_at 升序，前端不重排）；
      支持按回合 / 角色 / 关键词筛选——**全部走服务端**，理由同行动记录那张卡的注释。
      角色下拉取 `board.characters`：那正是本战役在用的卡，也是对话记录里出现的那些 ID。
    -->
    <el-dialog
      v-model="dialogueVisible"
      title="对话记录"
      width="820px"
      data-testid="board-dialogue-dialog"
    >
      <div class="dialogue-filter">
        <el-select
          v-model="dialogueRoundFilter"
          size="small"
          clearable
          class="log-filter-round"
          placeholder="全部回合"
          data-testid="board-dialogue-round-filter"
        >
          <el-option label="全部回合" :value="null" data-testid="board-dialogue-round-all" />
          <el-option v-for="no in roundFilterOptions" :key="no" :label="`第 ${no} 回合`" :value="no" />
        </el-select>
        <el-select
          v-model="dialogueRoleFilter"
          size="small"
          clearable
          filterable
          class="dialogue-filter-role"
          placeholder="全部角色"
          data-testid="board-dialogue-role-filter"
        >
          <el-option
            v-for="char in characters"
            :key="char.campaignCharacterId"
            :label="char.characterName ?? char.characterId"
            :value="char.campaignCharacterId"
          />
        </el-select>
        <el-input
          v-model="dialogueKeyword"
          size="small"
          clearable
          class="log-filter-keyword"
          placeholder="对话内容 / 角色模糊查询"
          data-testid="board-dialogue-keyword"
          @keyup.enter="queryDialogues"
        />
        <el-button size="small" type="primary" :loading="dialogueLoading" data-testid="board-dialogue-query" @click="queryDialogues">
          查询
        </el-button>
        <el-button size="small" :loading="dialogueLoading" data-testid="board-dialogue-reset" @click="resetDialogueQuery">
          重置
        </el-button>
      </div>

      <div v-loading="dialogueLoading" class="dialogue-list" data-testid="board-dialogue-list">
        <div v-for="row in dialogueRows" :key="row.dialogueId" class="dialogue-item" data-testid="board-dialogue-row">
          <div class="dialogue-head">
            <span class="log-actor" data-testid="board-dialogue-speaker">{{ row.speakerLabel }}</span>
            <span class="dialogue-arrow">→</span>
            <!-- 不指定对象 = 自言自语（用户 2026-12-02 拍板第 ① 条），用标签说出来而不是留空 -->
            <el-tag v-if="!row.listenerCampaignCharacterId" size="small" type="info" data-testid="board-dialogue-monologue">
              {{ row.listenerLabel }}
            </el-tag>
            <span v-else data-testid="board-dialogue-listener">{{ row.listenerLabel }}</span>
            <el-text size="small" type="info">第 {{ row.roundLabel }} 回合</el-text>
            <el-text size="small" type="info" class="log-time">{{ row.timeLabel }}</el-text>
          </div>
          <div class="log-say" data-testid="board-dialogue-say">「{{ row.sayText }}」</div>
          <!--
            听觉结果（契约 §138.2）：听到的人来自服务端判定（8 邻格 + 同建筑 / 都在室外），
            前端只负责把 ID 翻成名字——不在这里重算距离或建筑，否则两处口径会分叉。
          -->
          <el-text size="small" type="info" class="dialogue-heard" data-testid="board-dialogue-heard">
            听到：{{ row.heardLabel }}
          </el-text>
        </div>
        <el-empty
          v-if="dialogueRows.length === 0"
          :description="dialogueEmptyText"
          data-testid="board-dialogue-empty"
        />
      </div>
    </el-dialog>

    <!-- 2026-12-15：复古 d20 投掷动画；骰值来自后端即时回执，播完自动关闭。 -->
    <DiceRollOverlay
      :visible="diceVisible"
      :dice="diceItems"
      @done="onDiceDone"
    />
  </div>
</template>

<style scoped>
.workbench {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.action-fx-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 8px;
  padding: 6px 10px;
  border-radius: 8px;
  background: rgba(37, 99, 235, 0.08);
}
.action-fx-label {
  font-size: 12px;
  font-weight: 600;
  color: #1d4ed8;
  margin-right: auto;
}
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.title-line {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.title {
  font-size: 17px;
  font-weight: 600;
}
.head-actions {
  display: inline-flex;
  gap: 8px;
  flex-wrap: wrap;
  align-items: center;
}
/* 章节切换器（契约 §64.2）：窄屏也不折成两行，下拉跟着文字走 */
.chapter-picker {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.chapter-select {
  width: 220px;
}
/* 「主持」区里的新角色落位 / 换章落位入口（按钮 + 原因说明） */
/* 批次 153：视野共享改成可折叠区块（标题行 + 展开 / 收起） */
.host-section {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 6px;
}
.host-section-head {
  display: flex;
  align-items: center;
  gap: 10px;
}
.place-target-select {
  width: 320px;
}
/* 「主持」区里的换章落位入口（按钮 + 原因说明） */
.host-tools {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}
.transfer-select {
  width: 260px;
}
.inline-note {
  margin-left: 10px;
}
/*
 * 回合条（批次 127 / 契约 §120）：左边回合数、中间参与排序的角色立绘带、右端状态标签。
 * 立绘带自己带 `flex: 1` 与横向滚动，所以这里**不**设 `flex-wrap`、也不写 gap（间隙在带内）。
 */
.turn-bar {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--el-color-warning-light-9);
  border: 1px solid var(--el-color-warning-light-5);
}
/**
 * 「轮到我」：整条变绿 + 左侧一道粗绿边（只有**玩家模式**且当前行动者是我的卡时才亮）。
 *
 * 用 `theme-chalk` 的 success 色阶变量而不是写死色值：主题切换 / 深色模式下自动跟着走。
 */
.turn-bar.is-my-turn {
  background: var(--el-color-success-light-9);
  border-color: var(--el-color-success);
  border-left: 4px solid var(--el-color-success);
}
/* 行动面板同样描一圈绿边，让"该我动了"在右侧也看得出来（不只看顶部） */
.panel-card.is-my-turn {
  border-color: var(--el-color-success);
  box-shadow: 0 0 0 1px var(--el-color-success) inset;
}
.turn-main {
  font-weight: 600;
}
/*
 * 战役桌面的布局（契约 §56.3）：
 *   左列 = 3D 桌面；右列 = 行动记录（小窗）；**下方整行 = 四面板**（行动 / 背包 / 状态 / 装备）。
 *
 * ⚠️ **`.board-grid` 必须只有三个直接子元素**：`canvas-card` / `log-card` / `panel-card`。
 * 首版把 `log-card` 写在了 `.board-grid` 的 `</div>` **之后**，而下面的
 * `.board-grid .log-card` 是**后代选择器**——元素不在容器里，规则永远匹配不到，
 * 于是行动记录实际是「整行宽 + 贴在页面最底部」（用户第 ⑤ 条意见未达成，
 * 独立验证记为 **P1**）。现在三块都在容器内，视觉位置由 `grid-column` / `grid-row` 决定，
 * 与 DOM 顺序无关（DOM 顺序是「画布 → 行动记录 → 面板」，读屏顺序也自然）。
 */
.board-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 320px;
  gap: 14px;
  /*
   * 批次 121 / 用户反馈第 1 条：**行动记录与桌面同一行等高**。
   * 高度由脚本实测画布卡片后写内联 `height`（见 `syncLogCardHeight`）；这里保持 start，
   * 不让纯 CSS 拉伸把 Element Plus 的 loading 遮罩尺寸带进抖动。
   */
  align-items: start;
}
/* 桌面：左上（主区） */
.board-grid .canvas-card {
  grid-column: 1;
  grid-row: 1;
  order: 1;
}
/* 行动记录：右上（小窗，固定高度可滚动） */
.board-grid .log-card {
  grid-column: 2;
  grid-row: 1;
  order: 2;
  /*
   * 高度来自模板内联 style（脚本量画布卡片得到）；本卡只负责「撑满给定高度 + 内容区滚动」。
   * 不写 `height: 0/min-height: 100%`、也不写 `contain: size`：实测这两种纯 CSS 等高写法会让
   * Element Plus 的 v-loading 遮罩尺寸抖动，点击按钮时遮罩一直拦截指针事件（批次 121 冒烟实测）。
   */
  display: flex;
  flex-direction: column;
  overflow: hidden;
  /* 批次 122：内联 height 是画布卡片的 border-box 高度；本卡也按 border-box 算，上下边不额外加 2px。 */
  box-sizing: border-box;
}
.board-grid .log-card :deep(.el-card__body) {
  /*
   * body 撑满卡片剩余高度，并**自己变成纵向 flex 容器**：
   * 列表（.log-list）靠 flex: 1 吃满 body，滚动交给列表内部，body 不再按内容高度收缩。
   * 批次 123：改成 flex 容器之前，列表的 flex: 1 没有生效（父级是 block），
   * 加上列表自带 max-height 320px，于是卡片下半截一直是空白。
   */
  display: flex;
  flex-direction: column;
  flex: 1 1 auto;
  min-height: 0;
  overflow: hidden;
}
/* 行动面板等四面板：下方整行 */
.board-grid .panel-card {
  grid-column: 1 / -1;
  grid-row: 2;
  order: 3;
}
@media (max-width: 1280px) {
  .board-grid {
    grid-template-columns: minmax(0, 1fr);
  }
  .board-grid .canvas-card,
  .board-grid .panel-card {
    grid-column: 1;
  }
  .board-grid .log-card {
    grid-column: 1;
    grid-row: 2;
    /* 窄屏折行成单列：回到「按内容高度 + 封顶 320px」，不参与等高 */
    display: block;
    height: auto !important;
    max-height: 320px;
    overflow-y: auto;
  }
  .board-grid .log-card :deep(.el-card__body) {
    overflow: visible;
  }
  .board-grid .panel-card {
    grid-row: 3;
  }
}
/* （§56.3）：桌面下方三块（背包 / 状态 / 装备）——三列自适应，窄屏折行。 */
.actor-panels {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(280px, 1fr));
  gap: 14px;
  align-items: start;
}
.divider-text {
  font-size: 13px;
  color: var(--el-text-color-secondary);
}
/* 3D 画布容器：给一个确定高度（three 的 canvas 需要显式尺寸）。 */
.canvas-card :deep(.board-3d),
.canvas-card :deep(.board-canvas-wrap) {
  min-height: 420px;
}
.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}
.card-head-left {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
/* 2026-11-24 用户反馈：面板标题栏的「查看角色」——切换后背包 / 状态 / 装备同步（店家模式） */
.role-picker {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.role-picker-label {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.role-picker-select {
  width: 200px;
}
.card-head-right {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}
/*
 * 批次 146（D150 需求 5 / 契约 §138.3）：行动记录卡头部多了一行「回合 / 关键词 / 查询 / 重置」。
 * 行动记录卡只有 320px 宽（`.board-grid` 右列），所以**控件必须各自封顶宽度**：
 * 不给宽度时 Element Plus 的 el-input / el-select 默认撑满，筛选行会被挤成多行、把列表挤下去。
 */
.log-filter {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}
.log-filter-round {
  width: 110px;
}
.log-filter-keyword {
  width: 150px;
  flex: 1 1 120px;
}
/* 对话弹窗的筛选行：与卡片头同一套控件，但弹窗够宽，允许一行排开、窄屏折行。 */
.dialogue-filter {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}
.dialogue-filter-role {
  width: 170px;
}
/* 对话列表：弹窗内固定可滚区域，避免几百条对话把弹窗撑出屏幕。 */
.dialogue-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  max-height: 420px;
  overflow-y: auto;
  min-height: 120px;
}
.dialogue-item {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  padding: 8px 10px;
}
.dialogue-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.dialogue-arrow {
  color: var(--el-text-color-secondary);
}
.dialogue-heard {
  display: block;
  margin-top: 4px;
}
/* 战役内的「物品 / 装备」管理入口（D122 / §91.9）：按钮 + 一句说明，撑满一行 */
.manage-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}
.alert {
  margin-bottom: 10px;
}
.panel-actions {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
  margin-bottom: 10px;
}
.panel-body {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-bottom: 12px;
}
/* 批次 121：「本回合已经进行过武器攻击」提示占整行（.panel-actions 是两列网格） */
.attack-used-hint {
  grid-column: 1 / -1;
}
/* D183：探索规则提示占整行；赠予数量输入行 */
.explore-rules-hint,
.give-quantity-row {
  grid-column: 1 / -1;
}
.give-quantity-row {
  display: flex;
  align-items: center;
  gap: 10px;
}
.w-full {
  width: 100%;
}
/* 批次 118：技能伤害公式提示（小图标 + 悬浮说明） */
.skill-formula-row {
  display: flex;
  align-items: center;
  gap: 6px;
}
.skill-formula-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  border-radius: 50%;
  color: var(--el-color-primary);
  cursor: help;
}
.skill-formula-icon:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
}
.skill-formula-tip p {
  margin: 0 0 4px;
  line-height: 1.5;
}
.skill-formula-tip .formula-title {
  font-weight: 600;
  margin-bottom: 6px;
}
/* 批次 147 / 契约 §139：「对话」按钮 + 旁边的问号图标（悬浮出对话规则）。
   按钮撑满网格单元，图标只占右侧一小条——这样「对话」与其他按钮宽度基本一致 */
.say-button-row {
  display: flex;
  align-items: center;
  gap: 4px;
}
.say-button-row .say-button {
  flex: 1;
}
/* 观感同批次 118 的技能伤害公式图标 */
.say-rules-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  border-radius: 50%;
  color: var(--el-color-primary);
  cursor: help;
  vertical-align: middle;
}
.say-rules-icon:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
}
.say-rules-tip p {
  margin: 0 0 4px;
  line-height: 1.5;
}
.say-rules-tip .say-rules-title {
  font-weight: 600;
  margin-bottom: 6px;
}
/* 物品 / 技能模式的「释放点」一行（契约 §76.5）：左坐标、右清除按钮 */
.release-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}
.note {
  display: block;
}
/* 批次 118：角色详情抽屉顶部的立绘（max-width: 100% 保证窄屏不撑破抽屉） */
.detail-portrait {
  display: block;
  max-width: 100%;
  margin: 0 auto 12px;
  border-radius: 8px;
}
.panel-roster {
  margin-top: 6px;
}
.sub-title {
  font-weight: 600;
  margin-bottom: 6px;
}
.inline-tag {
  margin-left: 6px;
}
/**
 * 行动面板头部的体力块（契约 §60.1 第 4 条）：
 * 数值从最右侧移到头部并带上限；`nowrap` 保证窄屏不会把「当前 / 上限」拆成两行错位。
 */
.stamina-chip {
  display: inline-flex;
  align-items: baseline;
  gap: 4px;
  padding: 1px 8px;
  border-radius: 10px;
  background: var(--el-color-primary-light-9);
  border: 1px solid var(--el-color-primary-light-7);
  font-size: 13px;
  line-height: 20px;
  white-space: nowrap;
}
.stamina-chip-label {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.stamina-chip-value {
  font-weight: 700;
  color: var(--el-color-primary);
}
.stamina-chip-sep,
.stamina-chip-max {
  color: var(--el-text-color-regular);
}
.stamina-chip-max {
  font-variant-numeric: tabular-nums;
}
.explore-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 8px;
}
/*
 * ⚠️ **不要在这里写 max-height**（批次 123 定位到的真凶）。
 *
 * 批次 121 / 122 把**卡片**高度拉成与桌面等高（内联 height + box-sizing），但那两批没动这里：
 * 列表自己还卡着「max-height: 320px」，于是卡片虽是 553px，内容只占 320px，下面 200 多像素
 * 全是空白 —— 用户看到的「行动记录依旧没有占满全部高度、与战役桌面不平齐」就是这个。
 * 实测：卡片 553 / body 490 / 列表 320 / 列表内容 4232。
 *
 * 现在的分工：**卡片给高度、body 负责滚动、列表撑满 body**。窄屏那条规则
 * （`max-width: 1280px` 里）仍按内容高度 + 封顶，所以不受影响。
 */
.log-list {
  display: flex;
  flex-direction: column;
  flex: 1 1 auto;
  min-height: 0;
  gap: 8px;
  /*
   * 批次 123：卡片等高之后，**滚动必须落在列表自己身上**。
   * 删掉 max-height 的同时不能把 overflow 也删掉——那会让超出的记录既看不见也滚不到
   * （用户第二轮反馈：「没有滚动条，导致记录无法完全展示」）。
   * 现在的分工：卡片给高度、body 只裁剪、列表滚动。
   */
  overflow-y: auto;
}
.log-item {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  padding: 6px 10px;
}
.log-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.log-actor {
  font-weight: 600;
}
.log-time {
  margin-left: auto;
}
.log-say {
  margin-top: 4px;
  white-space: pre-wrap;
  word-break: break-word;
  line-height: 1.6;
}
.log-detail {
  display: block;
  margin-top: 4px;
}
/* ：本次移动的确认条（青色描边 + 两列操作，避免用户漏看「还没确认」） */
.path-confirm {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  padding: 8px 10px;
  border: 1px solid var(--el-color-primary);
  border-radius: 6px;
  background: var(--el-color-primary-light-9);
}
.path-confirm-text {
  font-weight: 600;
}
.path-confirm-actions {
  display: inline-flex;
  gap: 8px;
}
/* 右键详情提示（画布下方一行小字） */
.board-view-reset-bar {
  display: flex;
  justify-content: center;
  padding: 2px 0;
}
.board-context-hint {
  display: block;
  margin-top: 6px;
}
/* 右键菜单浮层：`position: fixed` 直接吃 clientX/clientY；z-index 压过 Element Plus 弹层 */
.board-context-menu {
  position: fixed;
  z-index: 3000;
  min-width: 150px;
  padding: 4px;
  border: 1px solid var(--el-border-color);
  border-radius: 6px;
  background: var(--el-bg-color-overlay);
  box-shadow: var(--el-box-shadow-light);
}
.board-context-item {
  display: block;
  width: 100%;
  padding: 6px 12px;
  border: none;
  border-radius: 4px;
  background: transparent;
  color: var(--el-text-color-primary);
  font-size: 13px;
  text-align: left;
  cursor: pointer;
}
.board-context-item:hover {
  background: var(--el-fill-color-light);
}

/* ============================================================================
 * 新版桌面（用户 2026-12-12）
 *
 * 全部规则都挂在 `.workbench.is-v2` 或 `v2-` 前缀下，老版样式一条都不动：
 * 用户第 7 条要求两版并列、可随时对比，任何「顺手改老版」都会让对比失去意义。
 * ========================================================================== */

/*
 * 全屏桌面：整页铺满视口，桌面区自己滚动，不再跟着外层页面拉长。
 * `- 32px` = 外层 el-main 的上下留白（各 8px）+ 一点余量：实测 -16px 时文档高度 976 > 视口 960，
 * 页面会出现一条多余的纵向滚动条。
 */
.workbench.is-v2 {
  height: calc(100vh - 32px);
  gap: 10px;
  overflow: hidden;
}

/* 标题行：战役名 / 状态 / 进度章 + 右上角虚框「收起桌面」（用户第 1 条点名右上角） */
.v2-title-line {
  display: flex;
  align-items: center;
  gap: 10px;
  flex: 0 0 auto;
  flex-wrap: nowrap;
  min-width: 0;
}
.v2-title {
  font-size: 17px;
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  max-width: 420px;
}
.v2-title-spacer {
  flex: 1 1 auto;
}
/* 批次 168 第 2 条：地图尺寸紧跟战役身份 */
.v2-map-size {
  white-space: nowrap;
}

/*
 * 顶部条（图 9.PNG）：左边「地图」格、右边「行动者顺序条」+ 章节 / 刷新 / 管理 / 战役角色卡。
 * 一行高度是硬要求：换行会把地图往下压。
 */
.v2-top-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 12px;
  border-radius: 10px;
  background: var(--el-color-warning-light-9);
  border: 1px solid var(--el-color-warning-light-5);
  flex: 0 0 auto;
  /*
   * 图 9.PNG 的顶部是**一行**：地图格 / 顺序条 / 章节 / 刷新 / 收起桌面并排。
   * 不换行（nowrap）：换行会把地图往下压一整行；窄屏不足时横向滚动即可。
   */
  flex-wrap: nowrap;
  overflow-x: auto;
}
/* 「地图」格：图 9 左上那个方框，只放地图身份信息，不参与操作 */
/* 「地图」格：图 9 左上那个方框。名称一行、类型与尺寸一行——挤一行会把名字截断 */
/* 「地图」格：图 9 左上那个方框。名字与元信息各占一行，且都不许再换行 */
.v2-map-cell {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 4px 10px;
  border-radius: 8px;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);
  flex: 0 0 auto;
  min-width: 180px;
}
.v2-map-body {
  display: inline-flex;
  flex-direction: column;
  gap: 1px;
  min-width: 0;
  white-space: nowrap;
}
.v2-map-name,
.v2-map-meta {
  white-space: nowrap;
}
.v2-map-label {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.v2-map-name {
  font-size: 13px;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.v2-map-meta {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  white-space: nowrap;
}
.v2-top-title {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  flex: 0 0 auto;
  min-width: 0;
}
.v2-top-title .title {
  font-size: 16px;
  font-weight: 600;
  white-space: nowrap;
}
/* 行动顺序带在顶部条里吃满剩余宽度（立绘多时自己横向滚动） */
.v2-turn-strip {
  flex: 1 1 auto;
  min-width: 0;
}
/* 顶部条里的下拉与文字一律不换行：一行高度是图 9 的硬要求 */
.v2-chapter-picker {
  flex: 0 0 auto;
}
.v2-nowrap {
  white-space: nowrap;
  flex: 0 0 auto;
}
.v2-top-bar :deep(.chapter-select) {
  width: 150px;
}
/* 底部条上方的一行元信息：当前行动者 / 体力 / 轮到你了 */
.v2-dock-strip-meta {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 2px 4px;
  flex-wrap: wrap;
}
.v2-dock-strip-actor {
  font-size: 13px;
  font-weight: 600;
  max-width: 260px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
/* 用户第 1 条点名的「虚框按钮」：dashed 边框、透明底，不与「刷新」抢主色 */
.v2-exit-button {
  flex: 0 0 auto;
  border-style: dashed;
}

/*
 * 桌面主区：画布吃满剩余高度、底部总面板压在最下方（用户第 2 条「放在桌面的最下方」）。
 *
 * 新版里 .board-grid 只有两个直接子元素（画布 + 总面板）：老版的行动记录卡在新版不再渲染。
 * 所以**必须显式给两行**——只写 grid-row: 3 会留出一行空行（实测：画布被压到视口外，
 * 总面板翻到折叠线以下，用户看不到）。
 */
/*
 * 新版主区：**一列**（地图占满整宽，图 9.PNG 的地图是整块大图）+ 两行（地图 / 底部条）。
 * 老版那 288px 的第二列在新版不再需要：行动记录与对话记录已浮在右上角，不占网格列。
 */
.workbench.is-v2 .board-grid {
  flex: 1 1 auto;
  min-height: 0;
  grid-template-columns: minmax(0, 1fr);
  grid-template-rows: minmax(320px, 1fr) auto;
  /*
   * 老版是 `align-items: start`（卡片按内容高度、行动记录卡另行写内联高度保持等高）。
   * 新版不需要等高：画布要**被行高夹住**，否则三栏渲染器按内容撑高、溢出到下一行。
   * （实测未设 stretch 时卡片 796px 而行高 572px，卡片压住底部总面板。）
   */
  align-items: stretch;
}
/*
 * 画布卡片必须**被网格行夹住**：3D 渲染器内部按 host.clientHeight 设定 canvas 像素高度，
 * 若卡片自身高度由内容撑开（实测撑到 796px，而网格行只有 572px），
 * 卡片会溢到下一行、压住底部总面板（第一版验收截图就是这个现象）。
 * 所以：卡片 overflow: hidden、body 也 overflow: hidden，把渲染器钳在行高内。
 */
.workbench.is-v2 .board-grid {
  overflow: hidden;
}
.workbench.is-v2 .board-grid .canvas-card {
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.workbench.is-v2 .board-grid .canvas-card :deep(.el-card__body) {
  overflow: hidden;
}
/* 画布自身给一个可压缩的高度：3D / 2D 容器原来固定 420px，全屏下让它跟着剩余空间走 */
.workbench.is-v2 .canvas-card :deep(.el-card__body) {
  display: flex;
  flex-direction: column;
  flex: 1 1 auto;
  min-height: 0;
}
.workbench.is-v2 .canvas-card :deep(.board-3d),
.workbench.is-v2 .canvas-card :deep(.board-canvas-wrap) {
  min-height: 280px;
  flex: 1 1 auto;
}
/*
 * 新版：页签由 CampaignActionDock 画（带图标，图三样式），所以把 el-tabs 自带的页签头藏起来。
 * 为什么保留 el-tabs 本身：五个页签的**正文**还是同一份实现（切 `panelTab` 就换内容），
 * 藏掉的只是重复的那排文字页签（不藏会看到两排页签，实测就是这样）。
 */
.workbench.is-v2 :deep(.el-tabs__header) {
  display: none;
}

/*
 * 底部「行动者总面板」条：整行贴底、**只有一行高度**（图 9.PNG）。
 * 正文不在条里撑开（撑开会把地图挤小），而是浮在桌面正面（见 .v2-dock-body.is-floating）。
 */
.workbench.is-v2 .board-grid .panel-card.is-v2-dock {
  grid-column: 1 / -1;
  grid-row: 2;
  margin: 0;
  overflow: visible;
}
.workbench.is-v2 .board-grid .panel-card.is-v2-dock :deep(.el-card__body) {
  padding: 6px 10px;
}

/*
 * 右上角两张并列短框（图 9.PNG 的位置：紧贴桌面右上侧，在行动者顺序条下方）。
 *
 * 用固定定位而不是塞进网格：网格每多一列就会把画布挤窄，而图 9 的地图要占满整块；
 * 短框本身是「附加信息」，浮在地图之上即可。`max-height + overflow-y` 保证展开后能滚到底。
 */
.v2-log-float {
  position: fixed;
  right: 14px;
  /*
   * 顶部标题行（约 46px）+ 顶部条（约 62px）+ 间距：短框必须整体落在**行动顺序条下方**。
   * 批次 170 用户反馈：原 118px 仍会压住行动顺序条，故下移到 186px。
   */
  top: 186px;
  /* 压过右侧两张短框（23）：短框是常驻的信息面板，浮窗开着时也要能点 */
  z-index: 23;
  width: 300px;
  max-height: calc(100vh - 80px);
  overflow-y: auto;
  display: flex;
  flex-direction: column;
}
/* 新版里两张框的正文各自封顶，避免一张长列表把另一张挤出视口 */
.workbench.is-v2 .v2-log-float :deep(.log-body) {
  max-height: 26vh;
}
.v2-log-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-height: 0;
}
/*
 * 主持人面板收起后的挂钮：**位置由父组件注入**（left/top 复用面板的 x/y），
 * 这里只负责定位方式与外观。不写死 left/top——写死会让「拖到别处再收起」跳回左上角。
 */
.v2-host-restore {
  position: fixed;
  z-index: 25;
  border-style: dashed;
  max-width: 140px;
}

/*
 * 底部条点功能后浮在桌面正面的面板（图 9.PNG 口径）。
 * 2026-12-17：全屏透明遮罩（.v2-dock-backdrop）已删除——它会拦掉浮窗外的一切点击，
 * 让「移动 / 技能」等子面板打开时没法在地图上选格子。浮窗本身不放宽点击范围（只占自己的矩形），
 * 也不拦截事件冒泡到 window。
 */
.v2-dock-body.is-floating {
  position: fixed;
  /* 批次 168：浮窗需盖住右侧日志短框（z-index 23）与恢复挂钮（25） */
  z-index: 26;
  /* 批次 168 第 7 条：left/top 由组件按需注入（父组件持有的拖拽坐标），不再居中写死 */
  left: 50%;
  top: 50%;
  /* 用户 2026-12-19：子面板宽度减半（原 880px / 92vw） */
  width: min(440px, 46vw);
  /* 让 440px 是可见盒子的总宽（含左右 padding 与边框），与旧版按外框比较正好是一半 */
  box-sizing: border-box;
  max-height: 74vh;
  overflow: auto;
  padding: 12px 14px;
  border-radius: 12px;
  background: var(--el-bg-color-overlay);
  border: 1px solid var(--el-border-color-light);
  box-shadow: var(--el-box-shadow);
}
.v2-dock-float-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding-bottom: 8px;
  margin-bottom: 8px;
  border-bottom: 1px solid var(--el-border-color-lighter);
  cursor: grab;
  user-select: none;
  touch-action: none;
}
.v2-dock-float-head:active {
  cursor: grabbing;
}
.v2-dock-float-grip {
  font-size: 16px;
  color: var(--el-text-color-secondary);
  padding: 0 4px;
}
.v2-dock-float-title {
  font-weight: 600;
}
/* 底部总面板的工具栏行：标题 / 轮到你了 / 查看角色 */
.v2-dock-toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding-bottom: 6px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}
.v2-dock-title {
  font-weight: 600;
}
/* 右侧「角色状态」短框：与两张日志框同一列，标题行整行可点 */
.v2-roster-box {
  display: flex;
  flex-direction: column;
  border-radius: 10px;
  overflow: hidden;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.06);
  margin-bottom: 8px;
}
.v2-roster-head {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 7px 10px;
  border: 0;
  background: var(--el-fill-color-light);
  color: inherit;
  font: inherit;
  text-align: left;
  cursor: pointer;
  appearance: none;
}
.v2-roster-name {
  font-weight: 600;
  font-size: 13px;
}
.v2-roster-count {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.v2-roster-toggle {
  margin-left: auto;
  font-size: 12px;
  color: var(--el-color-primary);
}
.v2-roster-body {
  padding: 8px 10px;
  max-height: 40vh;
  overflow-y: auto;
}
/* 新版日志框内的筛选行：288px 宽，控件必须各自封顶并允许折行 */
.workbench.is-v2 .v2-log-filter {
  margin-bottom: 6px;
}
.workbench.is-v2 .v2-log-filter .log-filter-round {
  width: 96px;
  flex: 0 0 auto;
}
.workbench.is-v2 .v2-log-filter .log-filter-keyword {
  width: 100%;
  flex: 1 1 100%;
}
/* 主持人面板里「放置固定物建筑」进入模式后的卡池行 */
.v2-host-fixed-place {
  gap: 6px;
}
.v2-host-fixed-place :deep(.fixed-place-select) {
  width: 100%;
}
/* 主持人面板里的视野共享区块 */
.v2-host-vision {
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px solid var(--el-border-color-lighter);
}
.v2-host-vision .vision-name {
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 110px;
}
/* 主持人面板里的行动排序 NPC 指定区块（用户 2026-12-19） */
.v2-host-turn {
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px solid var(--el-border-color-lighter);
}
.v2-host-turn .vision-name {
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 110px;
}
.v2-host-turn .turn-designation-row {
  margin-bottom: 4px;
  gap: 8px;
}
/* AI 托管区块（决策协议 v2.0） */
.v2-host-ai {
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px solid var(--el-border-color-lighter);
}
.v2-host-ai .vision-name {
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 110px;
}
.ai-host-row {
  display: flex;
  flex-direction: column;
  gap: 2px;
  margin-bottom: 6px;
}
.ai-host-row .turn-designation-row {
  margin-bottom: 0;
  gap: 8px;
}
</style>
