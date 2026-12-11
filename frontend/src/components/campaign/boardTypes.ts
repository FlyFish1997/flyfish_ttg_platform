/**
 * 战役桌面画布的**纯数据类型**（`components/campaign/CampaignBoardCanvas.vue` 用）。
 *
 * 为什么单独一个 `.ts`：`<script setup>` **不允许 ES 模块导出**（`export interface` 会直接编译失败），
 * 而页面、冒烟包装与画布之间要共享这几个形状——放在组件外面是唯一合法位置。
 *
 * 这三型都是 `CampaignBoardView`（契约 §54.5）里对应块的**投影**，字段刻意更少：
 * 画布只画「能不能走 / 是不是建筑 / 谁站在哪」，多带的字段页面自己留着用，不进画布。
 */

/** 一格地形（`CampaignBoardView.cells` 的一项）。 */
export interface BoardCanvasCell {
  rowNo: number
  colNo: number
  cellType: string | null
  passable: number | null
  moveCost: number | null
}

/** 一栋落位（`CampaignBoardView.buildings` 的一项；`REMOVED` 后端不返回）。 */
export interface BoardCanvasBuilding {
  mapBuildingId: string
  buildingName: string | null
  status: string
  // 建筑格带着自己的**地图格类型**（批次 149 用户反馈：建筑格要显示地形，不能统一灰）
  // 批次 154 / 契约 §145.2：物化格的 passable / moveCost 是「这一格能不能走 / 走一格多少」的真值
  // （`PositionService#cellTraitsAt` 同一口径）；桌面寻路要用它们覆盖地形。
  cells: Array<{
    rowNo: number
    colNo: number
    isEntrance: number | null
    cellType?: string | null
    passable?: number | null
    moveCost?: number | null
  }>
}

/** 一枚棋子：**位置必须非空**——没放位的角色不在图上画（页面前置过滤）。 */
export interface BoardCanvasToken {
  campaignCharacterId: string
  characterId: string
  characterName: string | null
  characterKind: string | null
  ownerUserId: string | null
  combatStatus: string | null
  /**
   * 立绘地址（契约 §6.3）。
   *
   * `string | null` 而不是 `string`：这一型是**画布投影**，2D 渲染器根本不用它，
   * 页面在字段缺失时也不该被迫编一个地址出来。3D 渲染器遇到 `null` / 空串就只画胶囊体
   * （静默降级，不抛异常）。
   */
  portraitUrl: string | null
  rowNo: number
  colNo: number
  /** 当前行动者（画光环 + 名字加粗 + 名字变琥珀色）。 */
  isCurrent: boolean
  /** 调用者名下的卡（实心亮色；否则略透明）。 */
  isMine: boolean
  /**
   * 头顶气泡里的那句话（批次 147 / 契约 §139）；`null` / `undefined` = 不画气泡。
   *
   * 为什么**可选**：这一型是画布投影，2D 渲染器与 3D 渲染器都不该被一个展示字段逼着改签名，
   * 页面在字段缺失（老后端）时也不必编一段文本出来。折行（**不截断**）在渲染器里做，
   * 文本本身由页面从 `/board` 原样透传（派生值，前端不维护本地气泡状态）。
   */
  speechBubbleText?: string | null
}

/**
 * 右键（`contextmenu`）命中结果（/ 待办 D80：查看详情）。
 *
 * 两个渲染器（3D / 2D）**都发同一种载荷**，页面据此弹菜单：
 * - `campaignCharacterId` 非空 = 命中了**棋子**（角色详情优先于格子 / 建筑）；
 * - 否则用 `rowNo` / `colNo` 反查格子与（可能的）建筑；两者都为空 = 没命中任何东西。
 *
 * `clientX` / `clientY` 是**视口坐标**（`position: fixed` 的菜单直接用它定位）。
 */
export interface BoardContextTarget {
  clientX: number
  clientY: number
  rowNo: number | null
  colNo: number | null
  /** 命中的棋子（`campaignCharacterId`）；没命中棋子为 `null`。 */
  campaignCharacterId: string | null
}

/**
 * 迷雾三态（批次 148 / 契约 §140.5；业务规则 §84 R4）：
 * `2` = 当前可见（全画）／`1` = 已探索（只画地形与建筑轮廓、压暗）／`0` = 未探索（全黑）。
 *
 * 为什么用数字而不是字符串字面量：2D / 3D 两个渲染器都要在**绘制循环里**逐格比较，
 * 数字比较比字符串比较快，也不给 `<script setup>` 带来联合类型的窄化负担。
 */
export type BoardFogState = 0 | 1 | 2

/** `/board` 顶层 `vision` 块里的一行位掩码：`mask` 第 `c` 个字符对应 `colNo = c`，`'1'` = 命中。 */
export interface BoardCanvasVisionRow {
  rowNo: number
  mask: string
}

/**
 * 战役桌面的视野块（批次 148 / 契约 §140.3）。
 *
 * 形状刻意是**按行位掩码**而不是坐标数组：200×200 的图探索记忆最多 4 万格，
 * 坐标数组会把响应打爆（§54.5 / §73.1 的体积纪律）。
 *
 * `enabled = false`（主持人视角）时**没有迷雾**，两个数组都不参与判定。
 */
export interface BoardCanvasVision {
  enabled: boolean
  visionRange: number
  visibleRows: BoardCanvasVisionRow[]
  exploredRows: BoardCanvasVisionRow[]
  sharedCampaignCharacterIds: string[]
  /**
   * 是不是店家的「雾预览」（批次 161 / 契约 §151）。
   *
   * 主持人打开预览时后端按**玩家口径**算掩码，前端据此显示「预览」角标——
   * 让店家一眼知道「这不是我自己看到的画面」。玩家视角恒为 false。
   */
  fogPreview?: boolean
}

/**
 * `/board.actorVision`：**行动者阵营视野**（批次 163 / 契约 §153）。
 *
 * 与 {@link BoardCanvasVision} 分开两块：那个是「看的人能看见什么」（画迷雾），
 * 这个是「动的这个角色能感知什么」（桌面预过滤）。`enabled = false` = 没有掩码 → 不预过滤。
 */
export interface BoardCanvasActorVision {
  actorCampaignCharacterId: string | null
  enabled: boolean
  faction: string | null
  visionRange: number
  visibleRows: BoardCanvasVisionRow[]
  exploredRows: BoardCanvasVisionRow[]
  /** 逐目标可见性（已排除目标自己）；前端只认它判「能不能交互」。 */
  targets: BoardCanvasTargetVisibility[]
}

/** `/board.actorVision.targets[]` 的一项。 */
export interface BoardCanvasTargetVisibility {
  campaignCharacterId: string
  visible: boolean
}

/**
 * 「点位选择器」的**预览角色**（批次 164 / 用户 2026-12-11 第 1 条）。
 *
 * 用户原话：「新角色落位时，点击具体位置，应将角色立绘显示在具体位置上，便于店家观察。」
 * 所以选择器要知道**现在选中的是谁**，才能在点中的那一格上画出它的立绘。
 *
 * 为什么是 `Pick<BoardCanvasToken, …>` 而不是新造一型：预览要画的东西**就是棋子本身**
 * （立绘 + 名字 + 类别底色），多造一型只会逼两个渲染器各写一份投影。
 * 调用方直接把 `/board.characters[]` 的一项传进来即可（结构上满足）。
 */
export type BoardCanvasPreviewCharacter = Pick<
  BoardCanvasToken,
  'campaignCharacterId' | 'characterName' | 'characterKind' | 'portraitUrl'
>
