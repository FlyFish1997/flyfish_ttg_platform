/**
 * 五项属性的**有效值展示形态**（2026-11-13 用户拍板；契约 §40.3 / §45.3 的展示层，不产生新口径）。
 *
 * 用户口径：五维「直接展示有效值，按【基础值+加成值】的格式」，即 `4（3+1）`
 * （有效值在前，括号内是 基础 + 加成）；加成可为负（显示 `2（3-1）`），为 0 时显示 `3（3+0）`。
 *
 * 三个来源纪律：
 * 1. 数值**全部取后端** `GET /api/characters/{id}/effective-attrs`（`base` / `effective`），
 *    前端不做求和——两处算就是两个真源（与 `CharacterEffectiveAttrs` 注释同一条纪律）；
 * 2. 还没拉到（首帧 / 请求失败）时退回卡面基础值、加成按 0，显示 `3（3+0）`，
 *    不显示空、也不假装有加成；
 * 3. `effective-attrs` 是**角色卡层面**的口径：不含本场战斗临时增益、角色状态已并入
 *    （契约 §40.4 第 6 条 / §41.4 第 2 条）。
 */
import type { EffectiveAttrsView } from '../../api/types'

/** 五项属性的字段名（与 `T_CHARACTER` 列名 / `EffectiveAttrsView.base` 的键一致）。 */
export type AttrKey = 'strength' | 'constitution' | 'spirit' | 'agility' | 'charm'

/**
 * 有效值展示文案：`4（3+1）`。
 *
 * @param view        后端有效属性视图（未拉到传 `null`）
 * @param key         属性字段名
 * @param baseFallback 卡面基础值（`view` 为空时用它兜底，NULL 按 0）
 */
export function effectiveAttrText(
  view: EffectiveAttrsView | null,
  key: AttrKey,
  baseFallback: number | null | undefined
): string {
  const base = view?.base?.[key] ?? baseFallback ?? 0
  const effective = view?.effective?.[key] ?? base
  const bonus = effective - base
  return `${effective}（${base}${bonus < 0 ? '-' : '+'}${Math.abs(bonus)}）`
}
