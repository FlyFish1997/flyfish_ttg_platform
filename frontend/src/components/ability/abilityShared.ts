import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import type { AbilityEffectsView, DictItemView, ItemView } from '../../api/types'

/**
 * 技能 / 天赋模块的共用小工具（契约 **§36.3 / §36.4 / §52.2 / §68**）。
 *
 * 为什么要抽出来：这三页（`/skills`、`/talents`、`/ability-shop`）读的是同一套定义、
 * 同一套字典与同一批错误码。错误提示、效果行校验、状态标签这些口径**一旦分叉就会互相打脸**
 * （典型例子：「等级上限取类型字典项 `num_value`」在三个页面各写一遍，改口径时必漏一处）。
 *
 * 这里只放**纯函数**，不放状态：页面各自持有自己的 `ref` / `reactive`（列表、弹窗、表单互不共享）。
 */

export type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

/** 数值列的「无值」显示：`null` 是「不适用 / 未填」，不要显示 0。 */
export function numText(v: number | null | undefined): string {
  return v === null || v === undefined ? '—' : String(v)
}

/** 时间戳展示（列表 / 表格里用）。后端给 `null` 时显示「—」。 */
export function fmtTime(v: string | null | undefined): string {
  return v ? new Date(v).toLocaleString() : '—'
}

/** 状态码 → 中文。**中文来自字典 `ENABLE_STATUS`**（约定 6）；字典没加载时退回码值原文。 */
export function statusCodeLabel(code: string): string {
  return dict.label('ENABLE_STATUS', code)
}

/** `ENABLED` / `DISABLED` → 标签色（与 `BaseDataView` / `ItemListView` 同一套）。 */
export function statusTagOf(code: string | null | undefined): TagType {
  switch (code) {
    case 'ENABLED':
      return 'success'
    case 'DISABLED':
      return 'warning'
    default:
      return 'info'
  }
}

/**
 * 必然先手（契约 **§52.2**）归一成 0 / 1。
 *
 * 后端按 0/1 整数返回；这里同时容忍 `true` / `null` / 缺字段，避免「已开」被显示成关。
 * 天赋与技能两条定义的「必然先手」语义一致（§52.3 第 1 / 2 路），所以两个页面共用。
 */
export function firstStrikeOf(v: number | boolean | null | undefined): number {
  return v === true || v === 1 ? 1 : 0
}

/**
 * **复活效果**（契约 **§75.2 / §75.3**）归一成 0 / 1。
 *
 * 与 {@link firstStrikeOf} 同一条理由：后端读侧把 `NULL`（历史行 / 未填）归一成 `0`，
 * 这里再容忍 `true` / `null` / 缺字段，避免「已开」被显示成关。
 */
export function reviveEffectOf(v: number | boolean | null | undefined): number {
  return v === true || v === 1 ? 1 : 0
}

// ---------- 错误文案（与 ItemListView / ShopPriceView 同一套写法：后端 message 已是人话，前端只补「这一码该怎么办」）----------

/**
 * 错误码 → 「这一码该怎么办」的补充说明（契约 **§68.8** 的四个新码也在这里）。
 *
 * 覆盖三个页面全部会碰到的码；返回空串 = 不改写后端 message。
 * 这里写成**页面无关**的文案：同一个码在定义页和商城页含义一致（例如 `40422` 既是「不存在」也是
 * 「不在你的可见范围内」——§68.4 沿用「不可见即 404」口径，所以文案里两个都要提）。
 */
export function abilityHintOf(code: number): string {
  switch (code) {
    case 40000:
      return (
        '参数不合法：请对照契约 §36.4 / §68.6 检查字段——名称必填、等级 ≥ 1 且不超过类型字典项的 num_value、' +
        '效果属性取字典 CHAR_ATTR 且同一属性不能重复、消耗点数量 0~999 与类型一致、单价 1~999999、' +
        '货币物品必须启用且 is_currency = 1'
      )
    case 40300:
      return '需要店家 / 管理员账号（玩家不能维护技能 / 天赋定义）'
    case 40302:
      return '只能维护自己创建的技能 / 天赋：别人建的要找管理员改；本批之前创建的历史定义（creatorId 为空）只有管理员能维护（§68.3）'
    case 40308:
      return '这个技能 / 天赋只能授予给同组玩家（组闸按卡主的组判定，§68.5）'
    case 40406:
      return '角色卡不可见（不存在或不属于你），刷新后再选'
    case 40415:
      return '物品不存在（可能刚被停用）：换一个货币物品再试'
    case 40422:
      return '天赋不存在，或不在你的可见范围内（§68.4），刷新列表再试'
    case 40423:
      return '技能不存在，或不在你的可见范围内（§68.4），刷新列表再试'
    case 40430:
      return '待授予记录不存在（或不属于本人），刷新清单再试'
    case 40431:
      return '价格行不存在（或不属于这个技能 / 天赋），刷新定价弹窗再试'
    case 40927:
      return '仓库里的货币不够：先攒够货币，或换一种计价货币'
    case 40934:
      return '这张卡已经拥有这个技能 / 天赋了，换一张卡或换一项'
    case 40954:
      return '这条待授予记录已经用掉了，刷新清单再试'
    default:
      return ''
  }
}

/** 统一的错误文案：后端 `message`（已是人话）+ 错误码 + 本码该怎么办。 */
export function abilityErrText(e: unknown): string {
  if (e instanceof ApiError) {
    const hint = abilityHintOf(e.code)
    return `${e.message}（错误码 ${e.code}）${hint ? '，' + hint : ''}`
  }
  return e instanceof Error ? e.message : '操作失败，请稍后再试'
}

// ---------- 效果行（`T_ATTR_VALUE`，owner_type = TALENT / SKILL）----------

export interface EffectFormRow {
  attrCode: string
  numValue: number | undefined
}

/** 类型字典项的等级上限（`num_value`，契约 §36.2；`null` = 不限）。 */
export function levelCapOf(items: DictItemView[], code: string): number | null {
  const cap = items.find((i) => i.itemCode === code)?.numValue
  return cap === null || cap === undefined ? null : Number(cap)
}

/** 类型下拉文案：**显示该类型等级上限**（§36.5 明确要求）。 */
export function typeOptionLabel(items: DictItemView[], code: string): string {
  const label = items.find((i) => i.itemCode === code)?.itemLabel ?? code
  const cap = levelCapOf(items, code)
  return cap === null ? `${label}（不限等级）` : `${label}（等级上限 ${cap}）`
}

/** 效果行校验（镜像 §36.4：属性必须是 CHAR_ATTR 启用码值、数值必填、同一属性不能重复）。 */
export function validateEffects(rows: EffectFormRow[]): string {
  const seen = new Set<string>()
  for (const [index, row] of rows.entries()) {
    if (!row.attrCode) {
      return `第 ${index + 1} 条效果没选属性（取字典 CHAR_ATTR）`
    }
    if (seen.has(row.attrCode)) {
      return `属性「${dict.label('CHAR_ATTR', row.attrCode) || row.attrCode}」出现了两次：同一属性只能配一条效果`
    }
    seen.add(row.attrCode)
    if (row.numValue === undefined || row.numValue === null || !Number.isFinite(row.numValue)) {
      return `第 ${index + 1} 条效果的数值必填（整数，可负）`
    }
    if (!Number.isInteger(row.numValue)) {
      return `第 ${index + 1} 条效果的数值必须是整数`
    }
  }
  return ''
}

/** 效果行 → 请求体（空行已经被校验挡下，这里才把数值转 Number）。 */
export function effectsPayload(rows: EffectFormRow[]): AbilityEffectsView[] {
  return rows.map((row) => ({ attrCode: row.attrCode, numValue: Number(row.numValue) }))
}

/** 列表里的效果文案：有数值行就列出「属性 ±N」，否则退回效果说明。 */
export function effectsLabelOf(effects: AbilityEffectsView[] | undefined, effectDesc: string | null): string {
  if (!effects || effects.length === 0) {
    return effectDesc || '—'
  }
  return effects
    .map((e) => `${dict.label('CHAR_ATTR', e.attrCode) || e.attrCode} ${e.numValue >= 0 ? '+' : ''}${e.numValue}`)
    .join('、')
}

// ---------- 货币物品（定价 / 商城的计价候选）----------

/**
 * 是不是货币物品（契约 **§32.2 / §68.6**）：`is_currency = 1`。
 *
 * 后端在 `isCurrency` 缺失时允许按 `itemType = CURRENCY` 兜底（与 `ShopPriceView` 同一写法）——
 * 只对**读侧的旧响应**兜底，不改变「货币 ⇔ itemType = CURRENCY」的定义口径。
 */
export function isCurrencyItem(it: { isCurrency?: number | null; itemType?: string | null }): boolean {
  if (it.isCurrency !== undefined && it.isCurrency !== null) {
    return it.isCurrency === 1
  }
  return it.itemType === 'CURRENCY'
}

/** 从物品定义里筛出**可作计价货币**的启用项（`GET /api/items` 默认只返回启用项）。 */
export function currencyItemsOf(items: ItemView[]): ItemView[] {
  return items.filter(isCurrencyItem)
}
