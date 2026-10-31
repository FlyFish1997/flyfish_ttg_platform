<script setup lang="ts">
import { computed, defineAsyncComponent, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ApiError } from '../../api/client'
import {
  campaignApi,
  campaignCharacterApi,
  characterAbilityApi,
  characterItemApi,
  positionApi
} from '../../api/endpoints'
import type {
  CampaignActionView,
  CampaignBoardCharacterView,
  CampaignBoardParticipantView,
  CampaignBoardView,
  CampaignCharacterView,
  CharacterItemView,
  CharacterSkillView
} from '../../api/types'
import { dict } from '../../stores/dict'
import { auth } from '../../stores/auth'
import CampaignBoardCanvas from '../../components/campaign/CampaignBoardCanvas.vue'
// 批次 52（§57.7）：战斗台独立页已删，主持动作搬进桌面的「主持」区。
import CampaignBattleHostPanel from '../../components/campaign/CampaignBattleHostPanel.vue'
// 批次 51（契约 §56.3）：当前行动者的背包 / 状态 / 装备三块（桌面下方）。
import CampaignBagPanel from '../../components/campaign/CampaignBagPanel.vue'
import CampaignStatePanel from '../../components/campaign/CampaignStatePanel.vue'
import CampaignEquipPanel from '../../components/campaign/CampaignEquipPanel.vue'
// 3D 渲染层（three.js 在组件内动态 import，不进主包）；2D 版本保留作回退。
const CampaignBoard3D = defineAsyncComponent(() => import('../../components/campaign/CampaignBoard3D.vue'))
import type { BoardCanvasBuilding, BoardCanvasCell, BoardCanvasToken } from '../../components/campaign/boardTypes'
import PositionDialog from '../../components/position/PositionDialog.vue'
import { cellKey, isAdjacent, reachableCells } from './boardLogic'

/**
 * **战役桌面**（`docs/接口契约.md` §54.10 / 方案 `docs/战役管理重做方案.md` §4，批次 49）。
 *
 * 同一个组件承载两条路由（§54.10）：
 * - `/campaigns/:id` → **店家模式**（可操作本战役全部 NPC，管理区入口指向 `/campaigns/:id/manage`）；
 * - `/my-campaigns/:id` → **玩家模式**（只操作自己的卡；管理区入口不出现）。
 *
 * ## 数据来源只有一条链
 *
 * `GET /api/campaigns/{id}/board`（§54.5）**一次拿齐**：最新进度章节的地图 + 格子 + 落位 +
 * 全部角色位置与状态 + 进行中战斗（含 `currentActorParticipantId`）。派生字段服务端拼好了，
 * 所以这里**不 join 任何别的列表接口**——否则「谁先行动」会有两个真源。
 *
 * 只有两处例外，都是"board 里没有、又必须知道"的：
 * 1. **剩余体力**（可达格 BFS 要用）：board 不带体力（§54.5 字段表里没有），走
 *    `GET /api/characters/{id}/position?mapId=`（`PositionView.staminaPoint`）。读不到
 *    （不是卡主 `40406` / 没位置 `40410`）就**不算可达格**，只提示——不猜一个体力值。
 * 2. **物品 / 技能候选**：`GET /api/characters/{id}/items` 与 `.../abilities`（面板打开时才读）。
 *
 * ## 严格回合（§54.3）与「面板是否可用」
 *
 * - 战斗中当前行动者 = board 的 `currentActorParticipantId`；**它是 `null` 时说明先手未结算**，
 *   界面提示「先手未结算」并把面板禁用（后端此时不强制顺序，但界面不替它猜顺序）；
 * - 店家：当前行动者是任何参战者都能操作（§54.8 后端 `SHOP_OR_ADMIN` 放行）；
 * - 玩家：只有当前行动者**是自己的卡**时面板可用，否则提示「还没轮到你」（`40948`）。
 *
 * ## 玩家模式为什么仍然画全部棋子
 *
 * §54.10 的「只显示自己的角色」口径落在**可操作集合**上。地图上不画别人的棋子会直接违背用户
 * 2026-10-28 的原话「无论是 NPC 还是玩家的角色都应该在地图上」；而战斗内的行动、对话本来就
 * 是公开可见的（§54.6 / §54.8）。所以：**画布画全部**，但「我的角色 / 行动者 / 物品 / 技能 /
 * 只读的对手」这些**操作面**只给自己的卡，管理区入口不出现。
 *
 * ## 移动的两条出口（§54.7）
 *
 * - **战斗中**：`POST /api/battles/{id}/actions`（`MOVE`，`40948` / `40915` 由后端判）；
 * - **无战斗（探索站位）**：`PUT /api/characters/{id}/position`（`positionApi.place`，卡主才能动）。
 *
 * 可达格由前端 BFS（`boardLogic.reachableCells`）算，**只是高亮**：后端不新增可达性复核
 * （§54.13 末条），所以点一个没高亮的格子也不会被前端硬拦——真判定仍在后端。
 */

const route = useRoute()
const router = useRouter()

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'
/** 右侧面板的四种行动模式（§54.1 第 4 条：移动 / 物品 / 技能 / 对话）。 */
/**
 * 行动面板的模式（批次 51 加 `attack`）。
 *
 * `attack` = **武器伤害**（`WEAPON_DAMAGE`）：批次 50（§55.4）把「店家不能替玩家操作玩家卡」
 * 收紧之后，玩家在界面上发起攻击的**唯一入口**就是战役桌面——战斗台是店家专属页，玩家进不去。
 */
type PanelMode = 'none' | 'move' | 'item' | 'skill' | 'say' | 'attack'

/** 路由参数名两条路由都用 `campaignId`。 */
const campaignId = computed(() => String(route.params.campaignId ?? ''))
/**
 * 玩家模式判定：**按路由名**，不按「当前账号是不是玩家」——
 * 店家也可能从「我的战役」进（§14.6 裁定：玩家侧页面登录即可进），那时仍该是玩家模式。
 */
const isPlayerMode = computed(() => route.name === 'my-campaign-board')
const myUserId = computed(() => auth.state.user?.userId ?? '')
const shopMode = computed(() => !isPlayerMode.value)

// ---------- 只读聚合 ----------

const loading = ref(false)
const errorText = ref('')
const board = ref<CampaignBoardView | null>(null)

/** 行动流水（`GET /battles/{id}/actions`，§54.4；无战斗时为空）。 */
const actions = ref<CampaignActionView[]>([])
const actionsLoading = ref(false)
const actionsError = ref('')

/** 当前行动者的剩余体力（可达格 BFS 用）；`null` = 读不到 / 没有位置。 */
const actorStamina = ref<number | null>(null)
const staminaNote = ref('')

// ---------- 行动面板 ----------

const mode = ref<PanelMode>('none')
const acting = ref(false)
const panelError = ref('')
const panelHint = ref('')

// ---------- 批次 50 / 51：渲染器、面板页签、结束回合、代打 ----------

/** 3D 渲染开关（批次 51 / §56.2）：默认 3D；`?renderer=2d` 或 WebGL 不可用 → 回退 2D。 */
const use3d = ref(route.query.renderer !== '2d')
const board3dRef = ref<unknown>(null)
/** 下方四面板的页签（批次 51 / §56.3：行动 / 背包 / 状态 / 装备）。 */
const panelTab = ref<'action' | 'bag' | 'state' | 'equip' | 'battle'>('action')

/**
 * 3D 组件报告 WebGL 不可用 → 自动切回 2D（不打断用户操作，只降级；批次 51 / §56.2）。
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
/** 代打开关（批次 50 / §55.5）：点「代打」后本回合请求带 `hosting: true`，成功后复位。 */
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
const selectedSkillId = ref('')
const selectedTargetId = ref('')
const sayText = ref('')

/** 站位弹窗（无战斗时的「站位」入口，复用批次 26 的 `PositionDialog`）。 */
const positionVisible = ref(false)
const positionTarget = ref<CampaignBoardCharacterView | null>(null)

/** 玩家侧「我的卡」列表（店家模式下不用）。 */
const myCards = ref<CampaignCharacterView[] | null>(null)

/**
 * **背包 / 状态 / 装备三块面板绑哪张卡**（批次 54 修）。
 *
 * 修前一律绑「当前行动者」：玩家打开桌面时当前行动者常常是别人的 NPC，
 * 于是三块面板拿那张卡去读 → `40406` / `40302`（用户实测截图）。
 *
 * 口径：
 * - **店家 / 管理员**：仍是当前行动者（那是他这一回合要主持的对象，读权限由战役店家身份放行）；
 * - **玩家**：优先绑「当前行动者，且它确实是我的卡」，否则绑我在本战役的第一张在用卡。
 *   玩家永远看不到别人的背包，这既符合权限，也符合「面板是给我用的」这一直觉。
 */
const myActiveOwnCard = computed<CampaignCharacterView | null>(
  () => (myCards.value ?? []).find((card) => card.status === 'ACTIVE') ?? null
)

const panelCharacter = computed<{ id: string | null; name: string | null }>(() => {
  if (!isPlayerMode.value) {
    return {
      id: campaignActor.value?.characterId ?? null,
      name: campaignActor.value?.characterName ?? null
    }
  }
  const actor = campaignActor.value
  if (actor && actor.ownerUserId && actor.ownerUserId === myUserId.value) {
    return { id: actor.characterId, name: actor.characterName }
  }
  const own = myActiveOwnCard.value
  return { id: own?.characterId ?? null, name: own?.characterName ?? null }
})

/** 面板标题：玩家模式改成「我的角色卡面板」，避免把别人的当前行动者误认成自己的。 */
const panelTitleText = computed(() => (isPlayerMode.value ? '我的角色卡面板' : '当前行动者面板'))

// ---------- 派生 ----------

const battle = computed(() => board.value?.battle ?? null)
/** **战役层回合号**（§57.6）：无论有没有进行中战斗都有值。 */
const boardRoundNo = computed(() => board.value?.roundNo ?? null)
const mapId = computed(() => board.value?.mapId ?? '')
const rowCount = computed(() => board.value?.rowCount ?? 0)
const colCount = computed(() => board.value?.colCount ?? 0)
const hasMap = computed(() => !!mapId.value && rowCount.value > 0 && colCount.value > 0)
const characters = computed(() => board.value?.characters ?? [])

function mine(char: { ownerUserId: string | null }): boolean {
  return !!char.ownerUserId && char.ownerUserId === myUserId.value
}

/**
 * 「先手未结算」：本场**没有任何**参战者有先手值（`initiative_order` 全空）。
 *
 * 批次 50（§55.2）之后这条状态有明确语义：后端 `requireCurrentActor` 在这种状态下
 * **直接放行**（谁都能动），因为「还没决定行动顺序」不该成为「一条动作都发不出去」的理由。
 * 桌面的面板必须跟这个口径一致，否则玩家在先手未结算的战斗里就被锁死了。
 */
const initiativeUnresolved = computed(() => {
  const b = battle.value
  if (!b) {
    return false
  }
  return !(b.participants ?? []).some((p) => p.initiativeOrder !== null)
})

/**
 * 战斗内的「行动者」。
 *
 * 正常口径 = `battle.currentActorParticipantId`（回合引擎的唯一实现，§54.3 / §54.7）。
 *
 * **先手未结算的兜底**（§54.13）：`currentActorParticipantId` 为 `null` 有**两种**含义——
 * ①「先手未结算」；②「本回合全员都已 END_TURN」。
 * 第 ① 种情况下后端**直接放行**（谁都能动），所以这里回落到**一张我能操作的卡**
 * （判据与后端 `requireActionPermission` 逐字对齐）：
 * - 玩家模式 → 自己的卡；
 * - 店家模式 → 自己名下的 **NPC** 卡（店家对玩家卡没有操作权，§55.4；
 *   想代打必须走显式「代打」入口 → `hosting: true`，§55.5）。
 * 第 ② 种情况不回落（那确实该等下一回合）。
 */
const currentParticipant = computed<CampaignBoardParticipantView | null>(() => {
  const b = battle.value
  if (!b) {
    return null
  }
  if (b.currentActorParticipantId) {
    return b.participants.find((p) => p.participantId === b.currentActorParticipantId) ?? null
  }
  if (!initiativeUnresolved.value) {
    return null   // 本回合全员已行动：等自动进入下一回合
  }
  const participants = (b.participants ?? []).filter((p) => p.participantStatus !== 'LEFT')
  if (isPlayerMode.value) {
    return participants.find((p) => !!p.ownerUserId && p.ownerUserId === myUserId.value) ?? null
  }
  // 店家：只回落到自己名下的 NPC 卡（玩家卡要显式代打）
  return (
    participants.find(
      (p) => p.characterKind === 'NPC' && !!p.ownerUserId && p.ownerUserId === myUserId.value
    ) ?? null
  )
})

/** 当前行动者对应的**战役角色卡**（拿 `characterId` 去读体力 / 物品 / 技能）。 */
const currentCharacter = computed<CampaignBoardCharacterView | null>(() => {
  const participant = currentParticipant.value
  if (!participant) {
    return null
  }
  return characters.value.find((c) => c.campaignCharacterId === participant.campaignCharacterId) ?? null
})

/**
 * **战役层当前行动者**（契约 **§57.3 / §57.6**，批次 52）：`board.currentActorCampaignCharacterId`
 * 对应的角色卡。回合真源是战役层，**无论有没有进行中的战斗**都有当前行动者。
 */
const campaignActor = computed<CampaignBoardCharacterView | null>(() => {
  const id = board.value?.currentActorCampaignCharacterId ?? null
  if (!id) {
    return null
  }
  return characters.value.find((c) => c.campaignCharacterId === id) ?? null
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
const currentPosition = computed<{ rowNo: number | null; colNo: number | null }>(() => ({
  rowNo: currentParticipant.value?.rowNo ?? null,
  colNo: currentParticipant.value?.colNo ?? null
}))

/**
 * **探索模式**（无战斗）下「可以动的那个角色」：我名下、在用、且在图上已放位的第一张卡。
 *
 * 为什么限定「已放位」：`PUT .../position` 从"没位置"到"有位置"是**放位**（也合法），
 * 但探索模式的**移动高亮**需要起点；没有起点就算不出可达格。第一张卡放上去之后就自然有起点了。
 */
const exploreActor = computed<CampaignBoardCharacterView | null>(() => {
  const candidates = characters.value.filter(
    (char) => mine(char) && char.status === 'ACTIVE' && char.rowNo !== null && char.colNo !== null
  )
  return candidates[0] ?? null
})

/** 移动的**行动者**（战斗内 = 当前行动者；无战斗 = 我的站位角色，MOVE 仍走探索站位）。 */
const moverCharacter = computed<CampaignBoardCharacterView | null>(() =>
  battle.value ? currentCharacter.value : exploreActor.value
)

/** 移动的起点（战斗内以参战者块为准；探索模式以角色块为准）。 */
const moverPosition = computed<{ rowNo: number | null; colNo: number | null }>(() => {
  if (battle.value) {
    return currentPosition.value
  }
  return { rowNo: exploreActor.value?.rowNo ?? null, colNo: exploreActor.value?.colNo ?? null }
})

/** 行动面板的**行动者位置**（§57.7 第 3 点）：物品 / 技能 / 攻击 / 对话都按战役层当前行动者。 */
const panelActorPosition = computed<{ rowNo: number | null; colNo: number | null }>(() => ({
  rowNo: campaignActor.value?.rowNo ?? null,
  colNo: campaignActor.value?.colNo ?? null
}))

/**
 * 「能不能由我来操作当前行动者」（**批次 50 §55.4 收紧后的口径**）。
 *
 * 批次 49 的口径是「店家恒可」——于是店家能替玩家角色行动，与业务规则对不上（待办 D76 ②）。
 * 现在的口径与后端 `requireActionPermission` **逐字对齐**：
 *
 * 1. **卡主本人** → 放行（NPC 卡主是店家、玩家卡主是玩家，一条规则覆盖两边）；
 * 2. **店家 / 管理员** → 只在行动者的卡是 **NPC 且卡主就是自己**时放行；
 * 3. **代打**（`hosting: true`，§55.5）→ 店家 / 管理员可操作别人的卡，但必须显式声明并留审计；
 * 4. 其余 → `40302`（前端表现为「面板不可用 + 说明原因」）。
 *
 * ⚠️ 与批次 49 的差别会在**演示战役**上直接显形：当前行动者是玩家卡时，店家视角的面板
 * **不再可用**，只给「代打」入口（§55.5）。这正是本批要修的行为。
 */
const canOperateActor = computed(() => {
  const participant = currentParticipant.value
  if (!participant) {
    return false
  }
  // 1. 卡主本人（NPC / 玩家卡同一条）
  if (!!participant.ownerUserId && participant.ownerUserId === myUserId.value) {
    return true
  }
  // 2. 店家 / 管理员：只操作自己名下的 NPC 卡
  return (
    shopMode.value &&
    participant.characterKind === 'NPC' &&
    !!participant.ownerUserId &&
    participant.ownerUserId === myUserId.value
  )
})

/**
 * 面板**不可用**的原因（一句话，显示在面板顶部的 info 条里）。空串 = 可用。
 *
 * 注意这里只放"挡住操作的原因"：探索站位模式的说明走 {@link exploreHint}，
 * 否则「可用」与「被挡住」两种状态会在同一条 info 条里混着显示。
 */
const panelBlockedReason = computed(() => {
  const b = battle.value
  if (!b) {
    // 探索站位：移动走 `PUT .../position`（卡主写口），需要"我的卡已在图上"才有起点
    return exploreActor.value ? '' : '探索站位模式：你在本战役没有「已放位」的角色卡，先把卡放到图上（「站位」）才能移动。'
  }
  if (b.status !== 'ONGOING') {
    return '这场战斗已经结束，桌面只读。'
  }
  if (!currentParticipant.value) {
    if (initiativeUnresolved.value) {
      // 先手未结算 → 后端不强制顺序（§54.13），但**我名下没有可操作的参战卡**才真的动不了
      return shopMode.value
        ? '先手未结算：还没决定行动顺序。你名下没有可操作的 NPC 卡（代打玩家卡请用「代打」入口）。'
        : '先手未结算：还没决定行动顺序。你在这个战役里没有在用的角色卡。'
    }
    return '本回合所有角色都已行动（下一次行动会自动进入下一回合）。'
  }
  if (!canOperateActor.value) {
    const who = currentParticipant.value.characterName ?? currentParticipant.value.campaignCharacterId
    // 代打已开启（§55.5）→ 面板**可用**，不再回「不能操作」（否则提示条与按钮状态自相矛盾，验证者 P3-2）
    if (hostingOnce.value && canHostForCurrent.value) {
      return ''
    }
    // 店家 / 管理员面前，当前行动者是**玩家的卡** → §55.4：不能直接操作，只能走「代打」入口。
    if (shopMode.value && auth.isShop.value) {
      return `当前行动者是玩家的卡（${who}）：主持人不能直接替玩家操作——要代打请点「代打（会记日志）」。`
    }
    return `还没轮到你（当前行动者：${who}）。`
  }
  return ''
})

/** 探索站位模式的一句话说明（**可用**时也给，免得让人以为面板坏了）。 */
const exploreHint = computed(() =>
  battle.value ? '' : '探索站位模式：桌面只读展示，移动走「站位」面板（写接口与批次 8 的判定不变）；绿色可达格按我名下的角色算。'
)

/**
 * 能否替**当前行动者**代打（批次 50 / §55.5）：只有店家 / 管理员、且这张卡不是自己的。
 *
 * 判据在前端只是为了「不把注定失败的按钮摆出来」——真正的闸门在后端。
 */
const canHostForCurrent = computed(() => {
  const p = currentParticipant.value
  if (!p || !auth.isShop.value) {
    return false
  }
  return p.ownerUserId !== myUserId.value
})

/**
 * 面板整体是否可用。
 *
 * - **有战斗**：进行中 + 有当前行动者 + 我能操作它（严格回合，§54.3 / §55.4）；
 * - **无战斗（探索站位）**：只要我名下有在图上、在用的角色卡就能移动（`PUT .../position` 是卡主写口）；
 *   物品 / 技能 / 对话**在探索模式下不给**——它们都是战斗内行动类型（§54.6 的 `SAY` 算一次
 *   战斗行动；战斗外的物品 / 技能有另一组端点，不在本页口径内）。
 *
 * ⚠️ **代打例外**（§55.5）：店家对**玩家的卡**没有直接操作权（§55.4），但**显式声明代打后**
 * 就是合法的。所以「代打已开启」时面板同样可用——否则「代打」入口会变成一个按下去什么也做不了的
 * 死按钮。真正的闸门仍在后端（`hosting: true` → 放行 + 写审计）。
 */
const panelEnabled = computed(() => {
  if (!battle.value) {
    return !!exploreActor.value
  }
  if (battle.value.status !== 'ONGOING' || !currentParticipant.value) {
    return false
  }
  return canOperateActor.value || (hostingOnce.value && canHostForCurrent.value)
})

/**
 * **统一「当前行动者可操作」**（§57.7 第 3 点）：去掉「与 battle 的与运算」——
 * 有战斗按既有严格回合 / 代打判；无战斗按战役层当前行动者 `board.currentActorCampaignCharacterId`
 * 是否可由我操作判（`canOperateChar` 与后端 `requireActionPermission` 逐字对齐）。
 */
const actorOperable = computed(() => {
  if (battle.value) {
    return panelEnabled.value
  }
  return canOperateChar(campaignActor.value)
})

/** 攻击（武器伤害）：看**目标**——本场参战者里除自己外是否还有别人（§57.7 第 3 点）。 */
const canAttack = computed(() => actorOperable.value && attackTargets.value.length > 0)

/**
 * 对话（SAY）：**不再要求邻格**（批次 54 修，冒烟第 85 条实测复现）。
 *
 * 后端契约 §54.6 里 `targetCampaignCharacterId` 对 `SAY` 是**可选**的——不给就只是一句独白
 * （`BattleService` 的 say 分支写明「目标可选：给了才校验」）。旧实现按「邻格有没有人」决定
 * 按钮可用性，等于把一个合法的无目标对话锁掉：演示战役两张卡走开之后「对话」就永久禁用。
 * 现在口径：**能动就能说话**；想对某个人说就选目标（选了才校验邻格）。
 */
const canSay = computed(() => actorOperable.value)

/** 结束回合（§57.7 第 3 点）：**恒可用**（当前行动者的操作者才可见）——看战役层当前行动者能否由我操作。 */
const canEndTurn = computed(() => canOperateChar(campaignActor.value))

/**
 * **「轮到我」**：当前行动者（战役层）是**我的卡**、且我能操作它。
 *
 * 为什么单独一个标记（批次 49 交付期，Lead 要求）：玩家最容易漏看的是"该我动了"——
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

/** 回合条文案（§57.7 第 4 点：读 `board.roundNo`；无进行中战斗时照样显示「第 N 回合 · 轮到：X」）。 */
const roundText = computed(() => {
  const round = boardRoundNo.value === null ? '—' : String(boardRoundNo.value)
  const actor = campaignActor.value
  // 战役层「当前行动者」= board.currentActorCampaignCharacterId；turn_order 全空（未结算）时为 null
  const suffix = initiativeUnresolved.value ? ' · 先手未结算' : ''
  if (actor) {
    return `第 ${round} 回合 · 轮到：${actor.characterName ?? actor.campaignCharacterId}${suffix}`
  }
  const anyTurnOrder = characters.value.some((c) => c.turnOrder !== null && c.turnOrder !== undefined)
  return `第 ${round} 回合 · ${anyTurnOrder ? '本回合已全部行动' : '先手未结算'}`
})

/** 画布棋子：**全部角色都画**（用户原话「NPC 与玩家角色都应该在地图上」）。 */
const tokens = computed<BoardCanvasToken[]>(() => {
  const out: BoardCanvasToken[] = []
  const battleMap = new Map<string, CampaignBoardParticipantView>()
  for (const participant of battle.value?.participants ?? []) {
    battleMap.set(participant.campaignCharacterId, participant)
  }
  for (const char of characters.value) {
    // 位置：战斗中优先用参战者块（它才是本场地图上的真值），否则用角色块的字段
    const participant = battleMap.get(char.campaignCharacterId)
    const rowNo = participant ? participant.rowNo : char.rowNo
    const colNo = participant ? participant.colNo : char.colNo
    if (rowNo === null || colNo === null) {
      continue
    }
    out.push({
      campaignCharacterId: char.campaignCharacterId,
      characterId: char.characterId,
      characterName: char.characterName,
      characterKind: char.characterKind,
      ownerUserId: char.ownerUserId,
      combatStatus: participant?.combatStatus ?? char.combatStatus,
      rowNo,
      colNo,
      isCurrent: !!currentParticipant.value && currentParticipant.value.campaignCharacterId === char.campaignCharacterId,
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

/** 其它角色占着哪些格子（移动同格互斥 `40913`，别高亮"点了必然被拒"的格子）。 */
const occupiedKeys = computed(() => {
  const set = new Set<string>()
  for (const token of tokens.value) {
    set.add(cellKey(token.rowNo, token.colNo))
  }
  return set
})

/**
 * 可达格：只有**正在移动模式**、有行动者、位置与体力都拿到时才算。
 *
 * 体力读的是 `GET /characters/{id}/position?mapId=`（`PositionView.staminaPoint`）：
 * 战斗内与探索都是**同一条位置行、同一列体力**（§54.7 没给战斗内体力另一套算法），
 * 所以两处共用一个输入——两套口径就是两个真源。
 */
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
    cells: canvasCells.value,
    startRow: pos.rowNo,
    startCol: pos.colNo,
    stamina,
    blocked: occupiedKeys.value
  })
})

/** 邻格角色（物品 / 技能 / 对话的目标候选；§54.7 曼哈顿 1，不含对角线）。 */
const adjacentCharacters = computed(() => {
  const pos = panelActorPosition.value
  if (pos.rowNo === null || pos.colNo === null) {
    return []
  }
  const selfId = campaignActor.value?.campaignCharacterId ?? ''
  return characters.value.filter(
    (char) => char.campaignCharacterId !== selfId && isAdjacent(pos, { rowNo: char.rowNo, colNo: char.colNo })
  )
})

/** 目标高亮：选目标模式下把邻格角色圈起来（画布只认 `campaignCharacterId`）。 */
const targetCharacterIds = computed(() => {
  if (mode.value === 'item' || mode.value === 'skill' || mode.value === 'say' || mode.value === 'attack') {
    const picked = selectedTargetId.value
    if (picked) {
      const char = characters.value.find((c) => c.campaignCharacterId === picked)
      return char ? [char.campaignCharacterId] : []
    }
    return adjacentCharacters.value.map((c) => c.campaignCharacterId)
  }
  return []
})

/**
 * 攻击（武器伤害）的目标候选：**本场全部其他参战者**；无战斗时退回**本战役其他在用角色卡**。
 *
 * 为什么不用 `adjacentCharacters`：契约 §44.3 的邻格限制只覆盖 `ITEM_USE` / `SKILL_CAST` / `SAY`
 * （§54.7），`WEAPON_DAMAGE` **没有邻格约束**——后端 `weaponDamage` 也不调 `requireAdjacentTarget`。
 */
const attackTargets = computed(() => {
  const selfId = campaignActor.value?.campaignCharacterId ?? ''
  const b = battle.value
  if (b) {
    return (b.participants ?? []).filter(
      (p) => p.campaignCharacterId !== selfId && p.participantStatus !== 'LEFT'
    )
  }
  return characters.value.filter((c) => c.campaignCharacterId !== selfId && c.status === 'ACTIVE')
})

/** 物品候选：行动者持有中（`HELD`）的消耗品。 */
const itemOptions = computed(() => actorItems.value.filter((row) => row.status === 'HELD' && row.itemType === 'CONSUMABLE'))
/** 技能候选：已装配（`EQUIPPED`）的技能。 */
const skillOptions = computed(() => actorSkills.value.filter((row) => row.status === 'EQUIPPED'))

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

/** 行动流水行（名字 / 类型 / 内容都拼好，模板里不再判空）。 */
const actionRows = computed(() =>
  actions.value
    .slice()
    .sort((a, b) => String(a.createdAt ?? '').localeCompare(String(b.createdAt ?? '')))
    .map((action) => ({
      ...action,
      typeLabel:
        dict.label('CAMPAIGN_ACTION_TYPE', action.actionType) ||
        dict.label('BATTLE_ACTION_TYPE', action.actionType) ||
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

/** 角色状态行（位置 / 战斗状态 / 是否我的）。 */
const characterRows = computed(() =>
  characters.value.map((char) => {
    const participant = (battle.value?.participants ?? []).find(
      (p) => p.campaignCharacterId === char.campaignCharacterId
    )
    return {
      ...char,
      isMine: mine(char),
      kindLabel: dict.label('CHARACTER_KIND', char.characterKind) || '—',
      combatLabel: char.combatStatus ? dict.label('CAMPAIGN_COMBAT_STATUS', char.combatStatus) : '—',
      statusLabel: dict.label('CAMPAIGN_CHARACTER_STATUS', char.status) || char.status,
      coordLabel: char.rowNo === null || char.colNo === null ? '未放位' : `(${char.rowNo}, ${char.colNo})`,
      initiativeLabel: participant?.initiativeOrder === null || participant?.initiativeOrder === undefined
        ? '—'
        : String(participant.initiativeOrder),
      isCurrent: !!currentParticipant.value && currentParticipant.value.campaignCharacterId === char.campaignCharacterId,
      /**
       * 「站位」只对**我名下的卡**开放：`PUT /characters/{id}/position` 要求卡主
       * （`PositionService.requireCardOwned` → 非卡主 `40302`），店家操作玩家的卡也会被拒。
       * 所以这里不按 `shopMode` 放宽——那是服务端的硬边界，不是界面选择。
       */
      canPlace: mine(char)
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
 * 战役角色卡 ID → 角色名（批次 52 / §57.4）：行动流水已改到**战役层**，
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
function detailOf(action: CampaignActionView): string {
  if (action.actionType === 'SAY') {
    return action.sayText ?? '（空）'
  }
  if (action.actionType === 'MOVE') {
    return action.staminaCost === null ? '' : `消耗体力 ${action.staminaCost}`
  }
  if (action.actionType === 'ITEM_USE') {
    return `生命 ${nz(action.healthBefore)} → ${nz(action.healthAfter)}`
  }
  if (action.actionType === 'SKILL_CAST') {
    return '施放技能'
  }
  if (action.actionType === 'WEAPON_DAMAGE' || action.actionType === 'SKILL_DAMAGE') {
    const hit = action.isHit === 1 ? '命中' : action.isHit === 0 ? '未命中' : '—'
    const damage = action.isHit === 1 ? `伤害 ${nz(action.damageValue)}` : '不扣生命'
    return `${hit}：${damage}`
  }
  return ''
}

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '参数不合法（坐标 / 对话文本 1~500 字 / 目标必填）'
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
      return '目标不在邻格（物品 / 技能 / 对话默认只能对邻格角色使用，曼哈顿距离 1，不含对角线）'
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

async function loadBoard(): Promise<void> {
  const id = campaignId.value
  if (!id) {
    return
  }
  const seq = ++boardSeq
  loading.value = true
  try {
    const data = await campaignApi.board(id)
    if (seq !== boardSeq) {
      return
    }
    board.value = data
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
  await Promise.all([refreshStamina(), loadActions()])
}

/**
 * 行动流水（批次 52 / 契约 §57.4）：读口已从 `/battles/{id}/actions` 迁到战役层
 * `/campaigns/{id}/actions`——**无进行中战斗时也有记录**（回合与行动都归战役层）。
 */
async function loadActions(): Promise<void> {
  actionsLoading.value = true
  actionsError.value = ''
  try {
    actions.value = (await campaignApi.actions(campaignId.value)) ?? []
  } catch (e) {
    actions.value = []
    actionsError.value = errText(e)
  } finally {
    actionsLoading.value = false
  }
}

/**
 * 从 `/board` 里取某张卡的体力（**首选来源**，批次 49 交付期追加、Lead 已批准）。
 *
 * 为什么必须优先读它：`GET /characters/{id}/position` 只给**卡主**（非卡主 `40302` /
 * `40406`），店家替 NPC 行动、或要看到「玩家卡轮到时可走到哪」时就永远没有高亮。
 * 战斗内优先取参战者块（那是本场地图上的真值），否则取角色块。
 *
 * 返回 `undefined` = board 里**没有这个字段**（后端还没落地）→ 调用方走位置接口兜底；
 * 返回 `null` = 字段在但值为空（没有该卡的体力列）→ 同样兜底。
 */
function boardStaminaOf(campaignCharacterId: string): number | null | undefined {
  const participant = (battle.value?.participants ?? []).find(
    (p) => p.campaignCharacterId === campaignCharacterId
  )
  if (participant && participant.staminaPoint !== undefined) {
    return participant.staminaPoint
  }
  const char = characters.value.find((c) => c.campaignCharacterId === campaignCharacterId)
  if (char && char.staminaPoint !== undefined) {
    return char.staminaPoint
  }
  return undefined
}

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
  staminaNote.value = ''
  const char = moverCharacter.value
  if (!char || !mapId.value) {
    return
  }

  // ---- 第一级：board（店家也能读到玩家卡 / NPC 的体力）----
  const fromBoard = boardStaminaOf(char.campaignCharacterId)
  if (typeof fromBoard === 'number') {
    actorStamina.value = fromBoard
    return
  }

  // ---- 第二级：位置接口（仅卡主可见）----
  try {
    const position = await positionApi.get(char.characterId, mapId.value)
    actorStamina.value = position.staminaPoint ?? null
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
 * 读行动者的持有物品（「物品」与「攻击」两个模式共用）。
 *
 * ⚠️ **权限边界不是页面故障**（§26.3）：玩家卡的持有物品**只有卡主本人能读**（`40406`）。
 * 店家替玩家卡行动时读不到 → 只在面板里说清「按空手结算」，**不弹页面级错误条**：
 * 否则「空手攻击」这条合法路径在玩家卡上根本点不下去（与战斗台同一条口径）。
 */
async function loadActorItems(): Promise<void> {
  const char = campaignActor.value
  selectedItemId.value = ''
  selectedWeaponItemId.value = ''
  actorItems.value = []
  itemsNote.value = ''
  if (!char) {
    return
  }
  itemsLoading.value = true
  try {
    const data = await characterItemApi.list(char.characterId)
    actorItems.value = data?.items ?? []
  } catch (e) {
    actorItems.value = []
    if (e instanceof ApiError && (e.code === 40406 || e.code === 40302)) {
      itemsNote.value =
        '读不到该行动者身上的装备（玩家卡的持有物品只有卡主本人能读，§26.3）：' +
        '本面板按「空手」结算；要选武器请让卡主自己操作。'
    } else {
      panelError.value = errText(e)
    }
  } finally {
    itemsLoading.value = false
  }
}

/** 读行动者的技能清单（只有「技能」模式需要）。 */
async function loadActorSkills(): Promise<void> {
  const char = campaignActor.value
  selectedSkillId.value = ''
  actorSkills.value = []
  if (!char) {
    return
  }
  skillsLoading.value = true
  try {
    const data = await characterAbilityApi.get(char.characterId)
    actorSkills.value = data?.skills ?? []
  } catch (e) {
    actorSkills.value = []
    panelError.value = errText(e)
  } finally {
    skillsLoading.value = false
  }
}

// ---------- 行动 ----------

/**
 * 关掉当前模式并清掉**选择态**。
 *
 * ⚠️ 这里**不清 `panelHint`**：它是"上一次行动的回执"（如「已移动到 (2,4)，消耗体力 1」）。
 * 行动成功后先写 hint 再复位面板，如果复位把 hint 抹掉，用户就看不到任何结果——
 * 只有 `setMode`（用户主动换模式）才清 hint。`panelError` 同理清（错误是"这一次"的）。
 */
function resetPanel(): void {
  mode.value = 'none'
  selectedItemId.value = ''
  selectedWeaponItemId.value = ''
  selectedSkillId.value = ''
  selectedTargetId.value = ''
  sayText.value = ''
  panelError.value = ''
}

/** 拉一次新数据前先把上一轮的回执清掉（避免旧回执挂在新数据上）。 */
function clearHint(): void {
  panelHint.value = ''
}

function setMode(next: PanelMode): void {
  if (!actorOperable.value && next !== 'none') {
    ElMessage.warning(panelBlockedReason.value || '当前不能行动')
    return
  }
  panelError.value = ''
  panelHint.value = ''
  selectedTargetId.value = ''
  if (mode.value === next) {
    mode.value = 'none'
    return
  }
  mode.value = next
  if (next === 'move') {
    panelHint.value = '绿色的格子是本回合能走到的地方（按剩余体力与地形消耗算）；点一格执行移动。'
    void refreshStamina()
  }
  if (next === 'item' || next === 'attack') {
    void loadActorItems()
  }
  if (next === 'skill') {
    void loadActorSkills()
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
 * 发一次回合动作（批次 53 / 契约 §58）：动作唯一入口在战役层，战斗只作为上下文
 * （有战斗时把 `battleId` 一并带上，由服务端校验它确实是本战役进行中的那一场）。
 * 请求体共用 `BattleActionRequest` 形状（`actorCampaignCharacterId` 等字段名不变）。
 */
async function submitAction(body: {
  actionType: 'MOVE' | 'ITEM_USE' | 'SKILL_CAST' | 'WEAPON_DAMAGE' | 'SAY' | 'END_TURN'
  actorCampaignCharacterId: string
  toRowNo?: number
  toColNo?: number
  targetCampaignCharacterId?: string
  skillId?: string
  characterItemId?: string
  sayText?: string
  hosting?: boolean
}): Promise<CampaignActionView> {
  // 批次 52（§57.4）：动作一律发到**战役层**端点；战斗内动作由服务端按「本战役进行中的战斗」判定，
  // 请求体带 `battleId` 只是给服务端校验（不信任它）。
  return campaignApi.act(campaignId.value, { ...body, battleId: battle.value?.battleId })
}

/** 本次行动的**行动者 campaignCharacterId**（战斗内 = 当前行动者；无战斗 = 战役层当前行动者）。 */
const actorCampaignCharacterId = computed(() => {
  if (battle.value) {
    return currentParticipant.value?.campaignCharacterId ?? ''
  }
  return campaignActor.value?.campaignCharacterId ?? ''
})

/** 战斗内：点了某一格（移动模式下才当作移动目标）。 */
async function onCellClick(rowNo: number, colNo: number): Promise<void> {
  if (mode.value !== 'move') {
    // 不是移动模式时点格子什么都不做会让人以为点空了 → 明确指路（选目标请点棋子）
    ElMessage.info(
      mode.value === 'none'
        ? '先在右侧点「移动」再点目标格；选物品 / 技能 / 对话的目标请直接点棋子。'
        : '现在是选目标模式：点棋子选目标，或在右侧面板的下拉里选。'
    )
    return
  }
  const b = battle.value
  const participant = currentParticipant.value
  if (!b || !participant) {
    return
  }
  const pos = currentPosition.value
  if (pos.rowNo === rowNo && pos.colNo === colNo) {
    ElMessage.info(`行动者已经站在 (${rowNo}, ${colNo}) 这一格`)
    return
  }
  await runAction(async () => {
    const action = await submitAction({
      actionType: 'MOVE',
      actorCampaignCharacterId: participant.campaignCharacterId,
      toRowNo: rowNo,
      toColNo: colNo,
      hosting: hostingOnce.value || undefined
    })
    panelHint.value = `已移动到 (${action.toRowNo}, ${action.toColNo})` +
      (action.staminaCost === null ? '' : `，消耗体力 ${action.staminaCost}`)
    ElMessage.success(panelHint.value)
    resetPanel()
    await loadBoard()
  })
}

/**
 * **探索站位**：点了某一格 → `positionApi.place`（`PUT /characters/{id}/position`）。
 *
 * 三条纪律：
 * 1. **只动我名下的卡**：服务端 `requireCardOwned` 判卡主（非卡主 `40302`），所以这里也只挑我的卡；
 * 2. **不算"行动次数"**：探索阶段没有回合（§54.11「无战斗时不显示回合号」），体力仍按 `move_cost` 扣
 *    （那是批次 8 的规则，本批一个字没改）；
 * 3. **判定全在后端**：画布上的可达格只是提示，点一个没高亮的格子也照发请求（§54.13 末条）。
 */
async function onExploreCellClick(rowNo: number, colNo: number): Promise<void> {
  const char = exploreActor.value
  if (!char) {
    ElMessage.warning('探索模式下你没有「在图上」的角色卡：点「站位」先把它放到地图上。')
    return
  }
  if (char.rowNo === rowNo && char.colNo === colNo) {
    return
  }
  await runAction(async () => {
    const placed = await positionApi.place(char.characterId, { mapId: mapId.value, rowNo, colNo })
    panelHint.value =
      `已把「${char.characterName ?? char.characterId}」移动到 (${placed.rowNo}, ${placed.colNo})；` +
      `体力 ${nz(placed.staminaPoint)} / ${nz(placed.maxStaminaPoint)}`
    ElMessage.success(panelHint.value)
    await loadBoard()
  })
}

/** 画布点格子：战斗内走战斗行动（`MOVE`），无战斗走探索站位（`positionApi.place`）。 */
function onBoardCellClick(rowNo: number, colNo: number): void {
  if (!panelEnabled.value) {
    ElMessage.warning(panelBlockedReason.value || '当前不能行动')
    return
  }
  if (battle.value) {
    void onCellClick(rowNo, colNo)
    return
  }
  void onExploreCellClick(rowNo, colNo)
}

/** 点棋子：选目标模式的快捷入口（选中该角色）。 */
function onTokenClick(campaignCharacterId: string): void {
  if (mode.value === 'item' || mode.value === 'skill' || mode.value === 'say' || mode.value === 'attack') {
    selectedTargetId.value = campaignCharacterId
  }
}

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
    ElMessage.warning('请选目标角色（默认只能对邻格角色使用）')
    return
  }
  const item = itemOptions.value.find((row) => row.characterItemId === selectedItemId.value)
  await runAction(async () => {
    const result = await submitAction({
      actionType: 'ITEM_USE',
      actorCampaignCharacterId: actorId,
      targetCampaignCharacterId: selectedTargetId.value,
      characterItemId: selectedItemId.value,
      hosting: hostingOnce.value || undefined
    })
    panelHint.value =
      `已使用「${item?.itemName ?? result.itemId}」：目标生命 ${nz(result.healthBefore)} → ${nz(result.healthAfter)}`
    ElMessage.success(panelHint.value)
    resetPanel()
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
  if (!selectedTargetId.value) {
    ElMessage.warning('请选目标角色（默认只能对邻格角色使用）')
    return
  }
  const skill = skillOptions.value.find((row) => row.characterSkillId === selectedSkillId.value)
  await runAction(async () => {
    await submitAction({
      actionType: 'SKILL_CAST',
      actorCampaignCharacterId: actorId,
      targetCampaignCharacterId: selectedTargetId.value,
      skillId: skill?.skillId ?? '',
      hosting: hostingOnce.value || undefined
    })
    panelHint.value = `已施放「${skill?.skillName ?? skill?.skillId ?? ''}」（增益型，不产伤害）`
    ElMessage.success(panelHint.value)
    resetPanel()
    await loadBoard()
  })
}

/**
 * 攻击（武器伤害，批次 51；沿用批次 37 的 `WEAPON_DAMAGE` 语义）。
 *
 * 为什么放在**战役桌面**而不是战斗台：批次 50（§55.4）收紧后店家不能替玩家打牌，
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
    panelHint.value = `已攻击：命中 ${nz(result.hitValue)}（骰 ${nz(result.hitRoll)}）、伤害 ${nz(result.damageValue)}`
    ElMessage.success(panelHint.value)
    resetPanel()
    await loadBoard()
  })
}

/** 对话（`SAY`，§54.6）：内容 trim 后 1~500；目标可选（给了必须是邻格）。算一次行动。 */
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
  if (text.length > 500) {
    ElMessage.warning('对话内容最多 500 字')
    return
  }
  await runAction(async () => {
    await submitAction({
      actionType: 'SAY',
      actorCampaignCharacterId: actorId,
      targetCampaignCharacterId: selectedTargetId.value || undefined,
      sayText: text,
      // 代打（§55.5）：店家对玩家的卡发 SAY 同样要显式声明，否则 40302。
      hosting: hostingOnce.value || undefined
    })
    panelHint.value = '已发出对话（一回合可多次行动；说完记得点「结束回合」）'
    ElMessage.success(panelHint.value)
    resetPanel()
    await loadBoard()
  })
}

/**
 * 本回合**当前行动者**已执行的动作数（批次 50 / §55.2：不再是「每人 1 次」）。
 *
 * 只数本回合、只数这个人的普通动作；`END_TURN` 不算（它只是交棒）。
 */
const roundActionCount = computed(() => {
  const roundNo = boardRoundNo.value
  const actorKey = battle.value
    ? currentParticipant.value?.campaignCharacterId
    : campaignActor.value?.campaignCharacterId
  if (roundNo === null || !actorKey) {
    return 0
  }
  return actions.value.filter(
    (a) =>
      a.roundNo === roundNo &&
      a.actorCampaignCharacterId === actorKey &&
      a.actionType !== 'END_TURN'
  ).length
})

/**
 * 能否替**当前行动者**代打（批次 50 / §55.5）：见上方 {@link canHostForCurrent}（定义在
 * `panelEnabled` 之前——`panelEnabled` 的「代打例外」分支要用它）。
 */

/** 点「代打」：本回合剩余请求带 `hosting: true`（成功后复位，避免下一次忘了关）。 */
function enableHosting(): void {
  hostingOnce.value = true
  panelHint.value = '本次代打会写审计日志；执行一个动作后自动取消代打。'
}

/**
 * 结束回合（批次 50 / §55.3）：把回合交给下一位。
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
    // 批次 53（契约 §58）：`END_TURN` 也走战役层动作入口（有战斗时带 battleId）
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

/** 无战斗时的「站位」入口：复用批次 26 的 `PositionDialog`（写接口与判定都不变）。 */
function openPosition(char: CampaignBoardCharacterView): void {
  positionTarget.value = char
  positionVisible.value = true
}

/** 探索模式下默认打开我的第一张卡站位（没有自己的卡就不给开）。 */
function openMyPosition(): void {
  const char = board.value?.characters.find((c) => mine(c)) ?? null
  if (!char) {
    ElMessage.warning('你没有可站位的角色卡（只有卡主能放位 / 移动）。')
    return
  }
  openPosition(char)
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
    void loadBoard()
    void loadMyCards()
  },
  { immediate: true }
)

// 当前行动者变了（回合推进 / 换人）→ 体力与「我的卡」重读；模式回退到无，避免在别人身上点出行动。
// **回执不清**：换人往往正是上一次行动的结果，抹掉回执等于让人看不见刚做了什么。
watch(
  () => currentParticipant.value?.participantId ?? '',
  () => {
    resetPanel()
    void refreshStamina()
  }
)

const actionLogEmptyText = computed(() => {
  if (!battle.value) {
    return '探索模式没有行动流水：行动记录只在战斗里产生。'
  }
  if (actionsError.value) {
    return actionsError.value
  }
  return '这场战斗还没有行动记录。'
})
</script>

<template>
  <div class="workbench" data-testid="campaign-workbench" v-loading="loading">
    <!-- ---------------- 顶部条：战役名 / 状态 / 回合 / 轮到谁 ---------------- -->
    <el-card class="head-card">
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
            <el-button :loading="loading" data-testid="board-refresh" @click="loadBoard">刷新</el-button>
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
            </template>
            <el-button v-else @click="router.push('/my-campaigns')">返回我的战役</el-button>
          </div>
        </div>
      </template>

      <!-- 回合条：第 N 回合 · 轮到谁（§57.7 第 4 点：读 board.roundNo，无战斗也显示；轮到我时整条变绿） -->
      <div
        class="turn-bar"
        :class="{ 'is-my-turn': isMyTurn }"
        data-testid="board-turn-bar"
        :data-my-turn="isMyTurn ? '1' : '0'"
      >
        <span class="turn-main" data-testid="board-round-text">{{ roundText }}</span>
        <!--
          先手未结算的**独立**标记（§54.13 / §56.5 修订 4）。
          为什么不能只靠回合条文案：那时 `currentParticipant` 会回落到一张可操作的卡，
          回合条恒显示「轮到 X」——「先手未结算」这件事就只能靠这条 tag 表达出来
          （验证者 P2-1：首版这句提示永远不显示）。
        -->
        <el-tag v-if="battle && initiativeUnresolved" size="small" type="info" data-testid="board-initiative-note">
          先手未结算（不强制顺序）
        </el-tag>
        <!-- 「轮到我」的强提示（玩家模式专用；店家恒可操作，所以不对店家亮） -->
        <el-tag v-if="isMyTurn" type="success" effect="dark" size="small" data-testid="board-my-turn">
          轮到你了，请行动
        </el-tag>
        <el-tag v-if="battle" size="small" :type="battle.status === 'ONGOING' ? 'success' : 'info'" data-testid="board-battle-status">
          {{ dict.label('BATTLE_STATUS', battle.status) || battle.status }}
        </el-tag>
        <el-tag v-if="campaignActor" size="small" type="warning" data-testid="board-current-actor">
          当前行动者：{{ campaignActor.characterName ?? campaignActor.campaignCharacterId }}
        </el-tag>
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

    <!-- ---------------- 无地图空态（§54.10：mapId = null） ---------------- -->
    <el-card v-if="board && !hasMap" data-testid="board-no-map">
      <el-empty description="这一节还没有地图">
        <template #description>
          <div>
            <div data-testid="board-no-map-text">这一节还没有地图</div>
            <el-text size="small" type="info">
              最新进度章节下还没有地图，所以没有桌面可画。先到「地图」页给这一章建一张图，再回来。
            </el-text>
          </div>
        </template>
        <el-button v-if="shopMode" type="primary" @click="router.push('/maps')">去地图页</el-button>
      </el-empty>
    </el-card>

    <!--
      批次 52（§57.7 第 2 点）：战斗台独立页已删，主持动作（建战斗 / 加参战者 / 结算先手 /
      施加增益 / 中途退出 / 结束战斗）并入桌面「主持」区，testid 前缀 board-host-。
      **这一块不依赖地图**：没有地图时「建战斗」由面板自己禁用并写明原因（判据在 §57.7 之前就有）。
      只对店家 / 管理员出现（战斗写接口店家专属）。
    -->
    <el-card v-if="board && shopMode" class="panel-card" data-testid="board-host-card">
      <el-tabs data-testid="board-host-tabs">
        <el-tab-pane label="主持" name="host">
          <CampaignBattleHostPanel :campaign-id="campaignId" @changed="loadBoard" />
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- ---------------- 中间画布 + 右侧行动面板 ---------------- -->
    <div v-if="board && hasMap" class="board-grid">
      <el-card class="canvas-card">
        <template #header>
          <div class="card-head">
            <span>{{ board.mapName ?? '地图' }}</span>
            <el-text size="small" type="info">
              {{ dict.label('MAP_TYPE', board.mapType) || board.mapType || '' }}
              · {{ rowCount }} × {{ colCount }}
              · {{ characters.length }} 个角色
            </el-text>
          </div>
        </template>

        <!-- 3D 优先；?renderer=2d 或本机没有 WebGL2 → 回退 2D 等距图（批次 51 / §56.2） -->
        <CampaignBoard3D
          v-if="use3d"
          ref="board3dRef"
          :row-count="rowCount"
          :col-count="colCount"
          :cells="canvasCells"
          :buildings="canvasBuildings"
          :tokens="tokens"
          :reachable="reachable.list"
          :target-character-ids="targetCharacterIds"
          :busy="acting"
          @cell-click="onBoardCellClick"
          @token-click="onTokenClick"
        />
        <CampaignBoardCanvas
          v-else
          :row-count="rowCount"
          :col-count="colCount"
          :cells="canvasCells"
          :buildings="canvasBuildings"
          :tokens="tokens"
          :reachable="reachable.list"
          :target-character-ids="targetCharacterIds"
          :busy="acting"
          @cell-click="onBoardCellClick"
          @token-click="onTokenClick"
        />

        <div v-if="!battle" class="explore-bar">
          <el-button type="primary" data-testid="board-open-position" @click="openMyPosition">站位</el-button>
          <el-text size="small" type="info">无战斗时桌面只读；点「站位」打开定位面板放位 / 移动。</el-text>
        </div>
      </el-card>

      <!-- 右侧行动面板：按「当前行动者是否属于我」启用 -->
      <!-- ---------------- 底部行动记录（§54.4 GET /actions） ---------------- -->
      <el-card v-if="board" v-loading="actionsLoading" class="log-card">
        <template #header>
          <div class="card-head">
            <span data-testid="board-action-log-title">行动记录</span>
            <div class="card-head-right">
              <el-text size="small" type="info" data-testid="board-action-count">{{ actionRows.length }} 条</el-text>
              <el-button size="small" :loading="actionsLoading" :disabled="!battle" data-testid="board-action-refresh" @click="loadActions">
                刷新
              </el-button>
            </div>
          </div>
        </template>

        <div v-if="actionRows.length > 0" class="log-list" data-testid="board-action-log">
          <div v-for="row in actionRows" :key="row.actionId" class="log-item" data-testid="board-action-row">
            <div class="log-head">
              <el-tag size="small" :style="dict.color('BATTLE_ACTION_TYPE', row.actionType) ? { backgroundColor: dict.color('BATTLE_ACTION_TYPE', row.actionType), borderColor: dict.color('BATTLE_ACTION_TYPE', row.actionType), color: '#fff' } : {}">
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

      <el-card class="panel-card" :class="{ 'is-my-turn': isMyTurn }">
        <template #header>
          <div class="card-head">
            <span data-testid="board-panel-title">
              {{ panelTitleText }}
              <el-tag v-if="isMyTurn" type="success" effect="dark" size="small" class="inline-tag" data-testid="board-panel-my-turn">
                轮到你了
              </el-tag>
            </span>
            <el-text v-if="panelCharacter.name" size="small" type="info" data-testid="board-panel-actor">{{ panelCharacter.name }}</el-text>
          </div>
        </template>

        <!-- 「轮到我」的强提示：玩家最容易漏看的就是这一条，所以单独一条 success 条 -->
        <el-alert
          v-if="isMyTurn"
          title="轮到你了：下方选「移动 / 使用物品 / 使用技能 / 对话」执行行动（本回合可做多个动作），做完点「结束回合」交给下一位。"
          type="success"
          :closable="false"
          show-icon
          class="alert"
          data-testid="board-my-turn-alert"
        />
        <el-alert
          v-if="panelBlockedReason"
          :title="panelBlockedReason"
          type="info"
          :closable="false"
          class="alert"
          data-testid="board-panel-blocked"
        />
        <el-alert
          v-else-if="exploreHint"
          :title="exploreHint"
          type="info"
          :closable="false"
          class="alert"
          data-testid="board-panel-explore-hint"
        />
        <el-alert v-if="panelError" :title="panelError" type="error" :closable="false" class="alert" data-testid="board-panel-error" />
        <el-alert v-if="panelHint" :title="panelHint" type="success" :closable="false" class="alert" data-testid="board-panel-hint" />
        <el-alert v-if="staminaNote" :title="staminaNote" type="warning" :closable="false" class="alert" data-testid="board-stamina-note" />

        <!-- 批次 51（§56.3）：下方四页签——行动 / 背包 / 状态 / 装备。 -->
        <el-tabs v-model="panelTab" data-testid="board-panel-tabs">
          <el-tab-pane label="行动" name="action">
        <div class="panel-actions">
          <el-button
            :type="mode === 'move' ? 'primary' : 'default'"
            :disabled="!panelEnabled"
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
            data-testid="board-attack-button"
            @click="setMode('attack')"
          >
            攻击
          </el-button>
          <el-button
            :type="mode === 'say' ? 'primary' : 'default'"
            :disabled="!canSay"
            data-testid="board-say-button"
            @click="setMode('say')"
          >
            对话
          </el-button>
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

        <!-- 移动：显示体力与可达格数量 -->
        <div v-if="mode === 'move'" class="panel-body" data-testid="board-move-panel">
          <el-descriptions :column="2" border size="small">
            <el-descriptions-item label="剩余体力">
              <span data-testid="board-stamina">{{ actorStamina === null ? '—' : actorStamina }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="可达格">
              <span data-testid="board-reachable-count">{{ reachable.list.length }}</span>
            </el-descriptions-item>
          </el-descriptions>
          <el-text size="small" type="info" class="note">
            绿色菱形 = 本回合按剩余体力与地形消耗算出的可达格（前端 BFS，4 邻）。点一格执行移动；
            进入建筑仍要经过出入口 ▲（后端 40909 / 40910 / 40911）。
          </el-text>
        </div>

        <!-- 物品：只列行动者持有中的消耗品；目标默认只给邻格角色 -->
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
            placeholder="选目标角色（只能对邻格使用）"
            class="w-full"
            data-testid="board-item-target"
          >
            <el-option
              v-for="char in adjacentCharacters"
              :key="char.campaignCharacterId"
              :label="char.characterName ?? char.characterId"
              :value="char.campaignCharacterId"
            />
          </el-select>
          <el-button type="primary" :loading="acting" :disabled="!selectedItemId" data-testid="board-item-confirm" @click="doItemUse">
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
            placeholder="选目标角色"
            class="w-full"
            data-testid="board-attack-target"
          >
            <el-option
              v-for="p in attackTargets"
              :key="p.campaignCharacterId"
              :label="p.characterName ?? p.campaignCharacterId"
              :value="p.campaignCharacterId"
            />
          </el-select>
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
            :loading="skillsLoading"
            placeholder="选一个已装配技能"
            class="w-full"
            data-testid="board-skill-select"
          >
            <el-option
              v-for="skill in skillOptions"
              :key="skill.characterSkillId"
              :label="skill.skillName ?? skill.skillId"
              :value="skill.characterSkillId"
            />
          </el-select>
          <el-select
            v-model="selectedTargetId"
            placeholder="选目标角色（只能对邻格使用）"
            class="w-full"
            data-testid="board-skill-target"
          >
            <el-option
              v-for="char in adjacentCharacters"
              :key="char.campaignCharacterId"
              :label="char.characterName ?? char.characterId"
              :value="char.campaignCharacterId"
            />
          </el-select>
          <el-button type="primary" :loading="acting" :disabled="!selectedSkillId" data-testid="board-skill-confirm" @click="doSkillCast">
            施放（算一次行动）
          </el-button>
          <el-text v-if="!skillsLoading && skillOptions.length === 0" size="small" type="info">
            行动者没有「已装配」的技能。
          </el-text>
        </div>

        <!-- 对话 SAY（§54.6） -->
        <div v-if="mode === 'say'" class="panel-body" data-testid="board-say-panel">
          <el-select
            v-model="selectedTargetId"
            clearable
            placeholder="对话对象（可选，给了必须是邻格角色）"
            class="w-full"
            data-testid="board-say-target"
          >
            <el-option
              v-for="char in adjacentCharacters"
              :key="char.campaignCharacterId"
              :label="char.characterName ?? char.characterId"
              :value="char.campaignCharacterId"
            />
          </el-select>
          <el-input
            v-model="sayText"
            type="textarea"
            :rows="3"
            maxlength="500"
            show-word-limit
            placeholder="说点什么（1~500 字；算一次行动，本场公开可见）"
            data-testid="board-say-text"
          />
          <el-button type="primary" :loading="acting" data-testid="board-say-confirm" @click="doSay">
            说出（算一次行动）
          </el-button>
        </div>

          </el-tab-pane>

          <el-tab-pane label="背包" name="bag">
            <CampaignBagPanel
              :character-id="panelCharacter.id"
              :character-name="panelCharacter.name"
            />
          </el-tab-pane>
          <el-tab-pane label="状态" name="state">
            <CampaignStatePanel
              :character-id="panelCharacter.id"
              :character-name="panelCharacter.name"
              :map-id="board?.mapId ?? null"
            />
          </el-tab-pane>
          <el-tab-pane label="装备" name="equip">
            <CampaignEquipPanel
              :character-id="panelCharacter.id"
              :character-name="panelCharacter.name"
            />
          </el-tab-pane>
        </el-tabs>

        <!-- 角色状态 -->
        <div class="panel-roster" data-testid="board-roster">
          <div class="sub-title">
            角色状态
            <el-text size="small" type="info">（{{ visibleCharacterRows.length }}）</el-text>
          </div>
          <el-table :data="visibleCharacterRows" size="small" border data-testid="board-roster-table">
            <el-table-column label="角色" min-width="120">
              <template #default="{ row }">
                <span :data-testid="row.isCurrent ? 'board-roster-current' : 'board-roster-name'">
                  {{ row.characterName ?? row.characterId }}
                </span>
                <el-tag v-if="row.isMine" size="small" type="success" class="inline-tag">我的</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="类别" width="80">
              <template #default="{ row }">{{ row.kindLabel }}</template>
            </el-table-column>
            <el-table-column label="位置" width="100">
              <template #default="{ row }">{{ row.coordLabel }}</template>
            </el-table-column>
            <el-table-column label="战斗状态" width="100">
              <template #default="{ row }">{{ row.combatLabel }}</template>
            </el-table-column>
            <el-table-column label="先手" width="70">
              <template #default="{ row }">{{ row.initiativeLabel }}</template>
            </el-table-column>
            <el-table-column label="操作" width="90" fixed="right">
              <template #default="{ row }">
                <el-button
                  v-if="!battle && row.canPlace"
                  link
                  type="primary"
                  data-testid="board-roster-position"
                  @click="openPosition(row)"
                >
                  站位
                </el-button>
                <el-text v-else size="small" type="info">—</el-text>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty description="这个战役还没有角色卡（店家在「战役角色卡」里放卡）" />
            </template>
          </el-table>
        </div>

      </el-card>
    </div>


    <!-- 站位弹窗（批次 26 组件原样复用） -->
    <PositionDialog
      v-model="positionVisible"
      :character-id="positionTarget?.characterId ?? ''"
      :character-name="positionTarget?.characterName ?? ''"
    />
  </div>
</template>

<style scoped>
.workbench {
  display: flex;
  flex-direction: column;
  gap: 14px;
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
}
.turn-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 8px 10px;
  border-radius: 6px;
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
 * 战役桌面的布局（批次 51 / 契约 §56.3）：
 *   左列 = 3D 桌面；右列 = 行动记录（小窗）；**下方整行 = 四面板**（行动 / 背包 / 状态 / 装备）。
 *
 * ⚠️ **`.board-grid` 必须只有三个直接子元素**：`canvas-card` / `log-card` / `panel-card`。
 * 批次 51 首版把 `log-card` 写在了 `.board-grid` 的 `</div>` **之后**，而下面的
 * `.board-grid .log-card` 是**后代选择器**——元素不在容器里，规则永远匹配不到，
 * 于是行动记录实际是「整行宽 + 贴在页面最底部」（用户第 ⑤ 条意见未达成，
 * 独立验证记为 **P1**）。现在三块都在容器内，视觉位置由 `grid-column` / `grid-row` 决定，
 * 与 DOM 顺序无关（DOM 顺序是「画布 → 行动记录 → 面板」，读屏顺序也自然）。
 */
.board-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 320px;
  gap: 14px;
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
  max-height: 640px;
  overflow-y: auto;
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
    max-height: 320px;
  }
  .board-grid .panel-card {
    grid-row: 3;
  }
}
/* 批次 51（§56.3）：桌面下方三块（背包 / 状态 / 装备）——三列自适应，窄屏折行。 */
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
.card-head-right {
  display: inline-flex;
  align-items: center;
  gap: 8px;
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
.w-full {
  width: 100%;
}
.note {
  display: block;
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
.explore-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 8px;
}
.log-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  max-height: 320px;
  overflow: auto;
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
</style>
