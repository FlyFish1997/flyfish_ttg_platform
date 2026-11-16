/**
 * 六个装备槽的**唯一定义**（契约 §5.1 第 3 条 / §26.3 校验第 9 条；批次 101 / 契约 §93.4）。
 *
 * 为什么单列一个文件：槽位集合与「哪件物品能上哪些槽」这两条规则，此前**三处各写一遍**
 * （`CharacterItemsPanel.allowedSlotCodes`、`CampaignEquipPanel.SLOTS` + 兜底文案、
 * 以及批次 101 新增的 NPC 详情装备区）。三份并列就是三个真源：改一处其余两处照旧跑，
 * 现象是「某个槽上的物品在某个页面不显示」——批次 54 就在 `CampaignEquipPanel` 上栽过一次
 * （槽位码写成 `UPPER_BODY` / `LOWER_BODY`，与字典 `HEAD` / `BODY` / `LEG` 不符）。
 *
 * 口径：
 * - **码值真源是字典 `EQUIP_SLOT`**（`tools/schema/seeds/dict.json`），这里只列集合与顺序；
 * - 中文名走字典，取不到时用 {@link EQUIP_SLOT_FALLBACK}（与种子逐字一致，只用于首帧）；
 * - 「能上哪些槽」= {@link allowedSlotCodes}：可堆叠物品一律不能上槽（`40015`，Q-29），
 *   武器只上手部、防具只上对应部位、背包只上背包槽，其余类型不可上槽。
 *   前端这份过滤只是**让用户点不出必然 `40011` 的操作**，服务端校验仍是最终防线。
 */
import { dict } from '../../stores/dict'

/** 六个槽位（顺序即界面从左到右的顺序）。 */
export const EQUIP_SLOTS = ['LEFT_HAND', 'RIGHT_HAND', 'HEAD', 'BODY', 'LEG', 'BACKPACK'] as const

export type EquipSlotCode = (typeof EQUIP_SLOTS)[number]

/** 字典未加载时的兜底中文（与字典种子逐字一致；只用于首帧，不替代字典）。 */
export const EQUIP_SLOT_FALLBACK: Record<string, string> = {
  LEFT_HAND: '左手武器',
  RIGHT_HAND: '右手武器',
  HEAD: '头部防具',
  BODY: '上身防具',
  LEG: '下身防具',
  BACKPACK: '背包'
}

/**
 * 槽位中文名：字典 `EQUIP_SLOT` 优先，取不到用兜底文案，再取不到退回码值本身。
 * `null` / 空串 = **散放**（不在任何槽上，§5.1 第 4 条：状态与槽位是两个维度）。
 */
export function equipSlotLabel(slot: string | null | undefined): string {
  if (!slot) {
    return '散放'
  }
  return dict.label('EQUIP_SLOT', slot) || EQUIP_SLOT_FALLBACK[slot] || slot
}

/** 判断「能上哪些槽」只需要这三个字段（`CharacterItemView` 的子集）。 */
export interface SlotFilterInput {
  stackable: number | null
  itemType: string | null
  armorPart: string | null
}

/**
 * 这件物品**能**上哪些槽（校验 9 + Q-29）。
 *
 * 空数组 = **没有可选的槽**，但「装备」按钮仍然渲染：点下去由调用方拦截并提示
 * （可堆叠 `40015` / 类型部位不匹配 `40011`），不发请求。
 */
export function allowedSlotCodes(row: SlotFilterInput): string[] {
  if (row.stackable === 1) {
    return [] // 可堆叠物品不得上槽（40015）
  }
  switch (row.itemType) {
    case 'WEAPON':
      return ['LEFT_HAND', 'RIGHT_HAND']
    case 'ARMOR':
      switch (row.armorPart) {
        case 'HEAD':
          return ['HEAD']
        case 'BODY':
          return ['BODY']
        case 'LEG':
          return ['LEG']
        default:
          return []
      }
    case 'BACKPACK':
      return ['BACKPACK']
    default:
      return [] // 消耗品 / 材料 / 其他：不可上槽
  }
}
