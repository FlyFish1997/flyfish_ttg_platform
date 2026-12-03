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
  cells: Array<{ rowNo: number; colNo: number; isEntrance: number | null }>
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
