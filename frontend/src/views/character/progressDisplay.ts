import type { NpcCharacterView } from '../../api/types'

/**
 * 等级 / 经验进度 / 属性上限的**展示格式化**（· 契约 §45.3 / §45.4）。
 *
 * 为什么单独抽一个模块：同一套口径要出现在 **NPC 详情页**、玩家「我的角色卡」详情、
 * **结束战斗回执**（`ExpAwardView`）与**经验补发回执**（`ExpAdjustView`）四个地方。
 * 四处各抄一遍「等级 N → M（+K 级）」迟早会有一处改漏；这里只有一份实现，页面只负责摆放。
 *
 * 三条必须照契约的文字口径：
 * 1. **空值一律显示 `0`**（批次 95 / §88.2 / 业务规则 §40 R4：角色数值列读出 NULL 一律按 0，
 *    展示与逻辑同一口径）；「未初始化」与「显式 0」不再区分。
 *    批次 96 / 契约 §89 起，心灵点上限 `maxMindPoint` 也不再是「没有上限」的事实性 null，
 *    而是公式值 `max(0, 等级) % 10`（0..9）——同样按 0 兜底显示，不再显示「—」。
 * 2. 属性上限 = `level × 10`，是**五项共用**一个值（§45.3 ①；等级空按 0 → 上限 0）；
 * 3. 无职业时**不显示职业行**（调用方先用 `hasProfession` 判），职业轨字段的「无职业」语义由
 *    结构区分（`professionId` 为空），不靠 `null` 显示成「—」。
 */

/**
 * 可空数值的统一显示：`null` / `undefined` → `'0'`（批次 95 / §88.2 第 1 条）。
 *
 * 为什么不再显示「—」：后端读口已把角色数值列的 NULL 按 0 返回，前端再兜一层 0，
 * 让「建卡没填数值」的卡在 NPC 详情 / 我的角色卡 / 回执里都显示 `0`，而不是让人误以为「没读到」。
 */
export function numText(value: number | null | undefined): string {
  return value === null || value === undefined ? '0' : String(value)
}

/** 是否显示职业轨：只有 `professionId` 非空才显示（契约 §45.4「无职业不显示职业行」）。 */
export function hasProfession(character: Pick<NpcCharacterView, 'professionId'> | null | undefined): boolean {
  return !!character?.professionId
}

/**
 * 角色轨经验进度：「当前经验 / 到下一级还需 X」（X = `expToNextLevel` = `100 × level`）。
 * 等级为 `null`（按 0 读）时后端给 0 → 显示「0 / 到下一级还需 0」。
 */
export function expProgressText(character: NpcCharacterView | null | undefined): string {
  return `${numText(character?.exp)} / 到下一级还需 ${numText(character?.expToNextLevel)}`
}

/**
 * 职业轨经验进度：无职业 → 空串（调用方据此不渲染职业行）；
 * 有职业但曲线表空 / 表外 → 后端按 §88.2 给 0（不再给 `null`）→ 显示 0。
 */
export function professionExpProgressText(character: NpcCharacterView | null | undefined): string {
  if (!hasProfession(character)) {
    return ''
  }
  return `${numText(character?.professionExp)} / 到下一级还需 ${numText(character?.professionExpToNextLevel)}`
}

/** 属性「当前值 / 上限」：上限是 `attrCap`（五项共用）；空值按 §88.2 显示 0。 */
export function attrWithCap(value: number | null | undefined, attrCap: number | null | undefined): string {
  return `${numText(value)} / ${numText(attrCap)}`
}

/**
 * 心灵点「当前 / 上限」（批次 96 / 契约 §89.3 / 业务规则 §41 R3）。
 *
 * 上限 `maxMindPoint` = `max(0, 等级) % 10`（推导值，新后端恒给 0..9；**0 就是 0**）。
 * 老后端 / 字段未落地（`null` / `undefined`）时**降级成旧的「只显示当前值」**——
 * 既不再显示「—」，也不凭空造一个 `0 / 0` 的上限出来。
 */
export function mindPointText(
  current: number | null | undefined,
  max: number | null | undefined
): string {
  if (max === null || max === undefined) {
    return numText(current)
  }
  return `${numText(current)} / ${numText(max)}`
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
