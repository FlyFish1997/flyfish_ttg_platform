/**
 * 战役桌面画布的**纯数据类型**（`components/campaign/CampaignBoardCanvas.vue` 用，批次 49）。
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
  rowNo: number
  colNo: number
  /** 当前行动者（画光环 + 名字加粗 + 名字变琥珀色）。 */
  isCurrent: boolean
  /** 调用者名下的卡（实心亮色；否则略透明）。 */
  isMine: boolean
}
