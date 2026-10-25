import type { NpcCharacterView } from '../../api/types'

/**
 * 等级 / 经验进度 / 属性上限的**展示格式化**（批次 38 · 契约 §45.3 / §45.4）。
 *
 * 为什么单独抽一个模块：同一套口径要出现在 **NPC 详情页**、玩家「我的角色卡」详情、
 * **结束战斗回执**（`ExpAwardView`）与**经验补发回执**（`ExpAdjustView`）四个地方。
 * 四处各抄一遍「等级 N → M（+K 级）」迟早会有一处改漏；这里只有一份实现，页面只负责摆放。
 *
 * 三条必须照契约的文字口径：
 * 1. `null` 一律显示「—」，**不要当 0**（§25.4 / §45.3 的派生字段都可空）；
 * 2. 属性上限 = `level × 10`，是**五项共用**一个值（§45.3 ①）；
 * 3. 无职业时**不显示职业行**，职业轨字段为 `null`（§45.3 ② / §45.4）。
 */

/** 可空数值的统一显示：`null` / `undefined` → 「—」（不要当 0）。 */
export function numText(value: number | null | undefined): string {
  return value === null || value === undefined ? '—' : String(value)
}

/** 是否显示职业轨：只有 `professionId` 非空才显示（契约 §45.4「无职业不显示职业行」）。 */
export function hasProfession(character: Pick<NpcCharacterView, 'professionId'> | null | undefined): boolean {
  return !!character?.professionId
}

/**
 * 角色轨经验进度：「当前经验 / 到下一级还需 X」（X = `expToNextLevel` = `100 × level`）。
 * 等级为 `null` 时后端给 `null` → 显示「—」，不猜。
 */
export function expProgressText(character: NpcCharacterView | null | undefined): string {
  return `${numText(character?.exp)} / 到下一级还需 ${numText(character?.expToNextLevel)}`
}

/**
 * 职业轨经验进度：无职业 → 空串（调用方据此不渲染职业行）；
 * 有职业但曲线表空 / 表外 → 后端给 `null` → 显示「—」（契约 §45.5 边界 ③）。
 */
export function professionExpProgressText(character: NpcCharacterView | null | undefined): string {
  if (!hasProfession(character)) {
    return ''
  }
  return `${numText(character?.professionExp)} / 到下一级还需 ${numText(character?.professionExpToNextLevel)}`
}

/** 属性「当前值 / 上限」：上限是 `attrCap`（五项共用）；`attrCap` 为 `null` 时右侧也显示「—」。 */
export function attrWithCap(value: number | null | undefined, attrCap: number | null | undefined): string {
  return `${numText(value)} / ${numText(attrCap)}`
}

/**
 * 升级回执的角色轨文案（契约 §45.4 的例子「等级 1 → 3（+2 级）」）。
 *
 * 回执里只有 `levelAfter` 与 `levelsGained`，`levelBefore = levelAfter − levelsGained`——
 * 不另要后端加字段（那会变成第二个真源）。`levelsGained = 0` 时写明「未升级」而不是「+0 级」。
 */
export function levelUpLabel(levelAfter: number | null | undefined, levelsGained: number | null | undefined): string {
  if (levelAfter === null || levelAfter === undefined) {
    return ''
  }
  const gained = levelsGained ?? 0
  if (gained <= 0) {
    return `等级 ${levelAfter}（未升级）`
  }
  return `等级 ${levelAfter - gained} → ${levelAfter}（+${gained} 级）`
}

/**
 * 升级回执的职业轨文案：**无职业 → 空串**（不显示职业行）。
 * 有职业但本批没有曲线行（`professionLevelsGained = 0/null`）时写「职业等级 X（未升级）」。
 */
export function professionLevelUpLabel(
  professionLevelAfter: number | null | undefined,
  professionLevelsGained: number | null | undefined
): string {
  if (professionLevelAfter === null || professionLevelAfter === undefined) {
    return ''
  }
  const gained = professionLevelsGained ?? 0
  if (gained <= 0) {
    return `职业等级 ${professionLevelAfter}（未升级）`
  }
  return `职业等级 ${professionLevelAfter - gained} → ${professionLevelAfter}（+${gained} 级）`
}
