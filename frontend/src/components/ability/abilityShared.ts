import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import type {
  AbilityEffectsView,
  DictItemView,
  ItemBuffView,
  ItemView,
  SaveItemBuffItem,
  SaveSkillBuffItem,
  SkillBuffView
} from '../../api/types'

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

// ---------- 技能消耗明细（契约 §39.6）----------

/** 一条消耗行的展示来源：视图行（带物品名）与表单行（只有 itemId）都能传。 */
export interface SkillCostLike {
  costType: string
  costAmount: number
  /** 数量口径（字典 `SKILL_COST_MODE`，契约 §107）：`FIXED` / `PERCENT`；空按 `FIXED` 读。 */
  amountMode?: string | null
  itemId?: string | null
  itemName?: string | null
  itemType?: string | null
  sortNo?: number
}

/**
 * 一条技能消耗的中文文案（契约 **§39.6 / §107**，全站同一口径）：
 *
 * - 资源（固定数量）：`职业点 2` / `生命值 5`（中文取字典 `SKILL_COST_TYPE`）；
 * - 资源（按上限比例，只有生命值 / 精神值）：`生命值 10%（按上限）`——`costAmount` 此时是百分比；
 * - 物品：`物品 2 件（治疗药水）`（具体物品）/ `物品 2 件（消耗品）`（物品类型，中文取字典 `ITEM_TYPE`）。
 *   物品行恒为固定数量，`amountMode` 不影响文案。
 *
 * 判据只看 `amountMode === 'PERCENT'`（缺省 / 空 = `FIXED`，与后端同一口径）。
 */
export function skillCostRowLabel(cost: SkillCostLike): string {
  const typeLabel = dict.label('SKILL_COST_TYPE', cost.costType) || cost.costType
  if (cost.costType !== 'ITEM') {
    return cost.amountMode === 'PERCENT'
      ? `${typeLabel} ${cost.costAmount}%（按上限）`
      : `${typeLabel} ${cost.costAmount}`
  }
  const target = cost.itemId
    ? cost.itemName ?? cost.itemId
    : cost.itemType
      ? dict.label('ITEM_TYPE', cost.itemType) || cost.itemType
      : ''
  return `${typeLabel} ${cost.costAmount} 件${target ? `（${target}）` : ''}`
}

/**
 * 技能的消耗明细文案（多行用「、」连接，与列表 / 详情 / 战斗面板同一口径）：
 * 无消耗 = `不消耗`（不是空串）。读侧后端已按 `sortNo` 升序，这里再按 `sortNo` 兜一层。
 */
export function skillCostText(costs: readonly SkillCostLike[] | null | undefined): string {
  const rows = [...(costs ?? [])].sort((a, b) => (a.sortNo ?? 0) - (b.sortNo ?? 0))
  if (rows.length === 0) {
    return '不消耗'
  }
  return rows.map((row) => skillCostRowLabel(row)).join('、')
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
        '参数不合法：请对照契约 §36.4 / §68.6 / §107 检查字段——名称必填、天赋等级 ≥ 1 且不超过类型字典项的 num_value、' +
        '技能伤害 0~999、效果属性取字典 CHAR_ATTR 且同一属性不能重复、消耗类型取字典 SKILL_COST_TYPE、' +
        '数量口径取字典 SKILL_COST_MODE（FIXED 1~999 / PERCENT 1~100 且只有生命值 · 精神值）、' +
        '主动技能至少一条消耗 · 被动技能不能有消耗、单价 1~999999、货币物品必须启用且 is_currency = 1'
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
      return '凭据记录不存在（或不属于本人），刷新清单再试'
    case 40431:
      return '价格行不存在（或不属于这个技能 / 天赋），刷新定价弹窗再试'
    case 40927:
      return '仓库里的货币不够：先攒够货币，或换一种计价货币'
    case 40934:
      return '这张卡已经拥有这个技能 / 天赋了，换一张卡或换一项'
    // 批次 106 / 契约 §98.2 起 **40954 已不再抛出**（枚举保留、仅为历史兼容）：凭据可反复授予
    // 多张卡，取消「已用掉」语义。这条分支只为「老后端 + 恰好命中」的极端情况留一句人话。
    case 40954:
      return '历史错误码（批次 106 起服务端已不再返回）：刷新清单后重试，仍报错请联系管理员'
    // 批次 109 / 业务规则 §43 R2 / 契约 §91.9 + §101：卡在未结束战役里 ACTIVE 时，战役外不得调整
    // 技能 / 天赋——「授予到卡」也是这条锁的锁项，换一张不在战役中的卡，或等战役结束。
    case 40960:
      return '这张卡在战役中：战役结束前不能授予 / 调整技能、天赋（换一张不在战役中的卡）'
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

// ---------- 增减益行（`T_SKILL_BUFF` / `T_ITEM_BUFF`，契约 §78.2，批次 81）----------
//
// 一个技能 / 物品有零个及以上「增减益行」（业务规则契约 §35 R1）：一行 = 增减益 + 作用回合数 +
// 作用对象（物品再加作用时点）。保存**嵌在既有 POST / PUT** 里（没有独立端点）；`PUT` 整体替换。
// 编辑器是 `AbilityBuffRows.vue`，两页共用；这里放**纯函数**（行构造 / 校验 / 请求体 / 列表文案）。

/** 「作用对象」的自身体码值（字典 `SKILL_BUFF_TARGET` / `ITEM_BUFF_TARGET` 都叫 `SELF`）。 */
export const BUFF_TARGET_SELF = 'SELF'
/** 技能「作用对象 = 被施放对象」（字典 `SKILL_BUFF_TARGET`）。 */
export const BUFF_TARGET_CAST = 'CAST_TARGET'
/** 物品「作用对象 = 被使用对象」（字典 `ITEM_BUFF_TARGET`）。 */
export const BUFF_TARGET_USE = 'USE_TARGET'
/** 物品「作用时点 = 持有」（字典 `ITEM_BUFF_TIMING`）。 */
export const BUFF_TIMING_HOLD = 'HOLD'
/** 物品「作用时点 = 使用」（字典 `ITEM_BUFF_TIMING`）。 */
export const BUFF_TIMING_USE = 'USE'
/** **无限回合**哨兵值（契约 §78.1 / §78.2）：只有「作用对象 = 自身且技能 = 被动」允许。 */
export const PERMANENT_ROUNDS = -1
/** 每个技能 / 物品最多 50 条增减益行（§78.2 校验第 1 条）。 */
export const MAX_BUFF_ROWS = 50

/**
 * 增减益行的**表单行**（两页共用）。
 *
 * `key` 是**稳定行 key**（不是 index）：删行 / 重排时 Vue 复用 DOM 不会把「第 2 行」的值串到
 * 「第 3 行」上；`buffName` 在编辑回显时带出定义名——`buffApi.list()` 只回**启用**项，
 * 已停用定义的旧行要靠它标注「已停用」（保留原值，不禁用下拉）。
 */
export interface BuffFormRow {
  key: string
  buffId: string
  buffName: string
  /** 作用回合数 1~99；`undefined` = 空（提交 `null`，后端取增减益定义的默认值）。 */
  durationRounds: number | undefined
  /** 字典 `SKILL_BUFF_TARGET` / `ITEM_BUFF_TARGET`（`SELF` / `CAST_TARGET` / `USE_TARGET`）。 */
  targetType: string
  /** 字典 `ITEM_BUFF_TIMING`（`HOLD` / `USE`）；技能行不用（`undefined`）。 */
  timingType?: string
}

/** 行 key 的自增序号（只在浏览器里运行；同一表单内唯一即可，不跨页持久化）。 */
let buffRowSeq = 0

/** 新行 key：稳定、与 index 无关。 */
function nextBuffRowKey(): string {
  buffRowSeq += 1
  return `buff-row-${buffRowSeq}`
}

/** 空行（「添加一条增减益」用）：作用对象缺省 `SELF`（§78.2），物品作用时点缺省 `HOLD`。 */
export function blankBuffRow(kind: 'skill' | 'item'): BuffFormRow {
  return {
    key: nextBuffRowKey(),
    buffId: '',
    buffName: '',
    durationRounds: undefined,
    targetType: BUFF_TARGET_SELF,
    timingType: kind === 'item' ? BUFF_TIMING_HOLD : undefined
  }
}

/**
 * 视图行 → 表单行（编辑回显）。
 *
 * `durationRounds = -1`（无限）在表单里不保留成数字：被动技能由编辑器显示「无限」（没有输入框），
 * 提交时再归一为 `-1`；这样用户把技能类型从被动改成主动时，回合数不会带着 `-1` 提交（§78.2 校验第 8 条）。
 */
export function buffRowsOfView(rows: readonly (SkillBuffView | ItemBuffView)[] | null | undefined): BuffFormRow[] {
  return (rows ?? []).map((row) => ({
    key: nextBuffRowKey(),
    buffId: row.buffId,
    buffName: row.buffName ?? '',
    durationRounds: row.durationRounds === PERMANENT_ROUNDS ? undefined : row.durationRounds,
    targetType: row.targetType || BUFF_TARGET_SELF,
    timingType: 'timingType' in row ? row.timingType || BUFF_TIMING_HOLD : undefined
  }))
}

/** 增减益行校验的上下文（页面的当前类型；类型变化直接影响合法组合）。 */
export interface BuffRowRule {
  kind: 'skill' | 'item'
  /** 技能类型 = `PASSIVE`：行只允许 `SELF`，作用回合恒「无限」。 */
  passive?: boolean
  /** 物品类型 = `CONSUMABLE`：只有消耗品能配「作用时点 = 使用」的行。 */
  consumable?: boolean
}

/**
 * 增减益行前端校验（**镜像**契约 §78.2 校验 1 / 2 / 5 / 6 / 7 / 8 / 10；后端仍独立校验）。
 *
 * 只拦「必然被后端拒」的组合，不做定义启停校验（那要每次请求后端，编辑已停用定义时反而要保留原值，
 * 由保存时的 `40000` 兜住）。返回空串 = 通过。
 */
export function validateBuffRows(rows: readonly BuffFormRow[], rule: BuffRowRule): string {
  if (rows.length > MAX_BUFF_ROWS) {
    return `增减益行最多 ${MAX_BUFF_ROWS} 条（当前 ${rows.length} 条；契约 §78.2 校验第 1 条）`
  }
  const seen = new Set<string>()
  for (const [index, row] of rows.entries()) {
    const label = `第 ${index + 1} 条增减益行`
    if (!row.buffId) {
      return `${label}没选增减益（buffId 必填；契约 §78.2 校验第 2 条）`
    }
    const target = row.targetType || BUFF_TARGET_SELF
    const timing = rule.kind === 'item' ? row.timingType || BUFF_TIMING_HOLD : ''
    // 唯一键（两表各自）：技能 (buffId, targetType)；物品 (buffId, targetType, timingType)
    const dedupeKey = [row.buffId, target, timing].join('|')
    if (seen.has(dedupeKey)) {
      return (
        `${label}与前面的行重复：同一增减益 + 同一作用对象` +
        `${rule.kind === 'item' ? ' + 同一作用时点' : ''}只能配一行（契约 §78.2 校验第 2 条）`
      )
    }
    seen.add(dedupeKey)
    if (rule.kind === 'skill') {
      if (target !== BUFF_TARGET_SELF && target !== BUFF_TARGET_CAST) {
        return `${label}的作用对象取值不合法：技能只能是 SELF / CAST_TARGET，实际 ${JSON.stringify(target)}`
      }
      if (rule.passive && target !== BUFF_TARGET_SELF) {
        return `${label}的作用对象不是「自身」：被动技能的行只允许自身（契约 §78.2 校验第 7 条）`
      }
    } else {
      if (target !== BUFF_TARGET_SELF && target !== BUFF_TARGET_USE) {
        return `${label}的作用对象取值不合法：物品只能是 SELF / USE_TARGET，实际 ${JSON.stringify(target)}`
      }
      if (timing !== BUFF_TIMING_HOLD && timing !== BUFF_TIMING_USE) {
        return `${label}的作用时点取值不合法：只能是 HOLD / USE，实际 ${JSON.stringify(timing)}`
      }
      if (!rule.consumable && timing === BUFF_TIMING_USE) {
        return (
          `${label}的作用时点是「使用」，但只有消耗品能配「使用」行` +
          '（契约 §78.2 校验第 10 条；当前物品类型不是消耗品）'
        )
      }
    }
    // 作用回合数：主动技能 / 物品给了就必须 1~99；空（undefined）交给后端取定义默认值。
    // 被动技能恒「无限」，不看输入（§78.2 校验第 7 / 8 条）。
    if (!rule.passive && row.durationRounds !== undefined && row.durationRounds !== null) {
      if (!Number.isInteger(row.durationRounds) || row.durationRounds < 1 || row.durationRounds > 99) {
        return (
          `${label}的作用回合数必须是 1~99 的整数（空 = 取增减益定义的默认值；` +
          `契约 §78.2 校验第 6 条）：实际 ${JSON.stringify(row.durationRounds)}`
        )
      }
    }
  }
  return ''
}

/**
 * 技能增减益行 → 请求体（`SaveSkillBuffItem[]`）。
 *
 * **空数组也要显式带上**（`PUT` 整体替换，漏字段 = 后端按空数组处理、等于清空，必须让调用处一眼可见）。
 * 被动技能：`targetType` 强制 `SELF`、`durationRounds` 发 `-1`（后端同一归一口径，§78.2 校验第 7 条）。
 */
export function skillBuffsPayload(rows: readonly BuffFormRow[], passive: boolean): SaveSkillBuffItem[] {
  return rows.map((row) => ({
    buffId: row.buffId,
    durationRounds: passive
      ? PERMANENT_ROUNDS
      : row.durationRounds === undefined || row.durationRounds === null
        ? null
        : Number(row.durationRounds),
    targetType: passive ? BUFF_TARGET_SELF : row.targetType || BUFF_TARGET_SELF
  }))
}

/**
 * 物品增减益行 → 请求体（`SaveItemBuffItem[]`）。
 *
 * `targetType = USE_TARGET`（被使用对象）时作用时点**只有「使用」**（契约 §78.2 校验第 9 条）：
 * 前端直接发 `USE`（后端也会归一，写两遍是为了让请求体自解释）。
 */
export function itemBuffsPayload(rows: readonly BuffFormRow[]): SaveItemBuffItem[] {
  return rows.map((row) => {
    const targetType = row.targetType || BUFF_TARGET_SELF
    return {
      buffId: row.buffId,
      durationRounds:
        row.durationRounds === undefined || row.durationRounds === null ? null : Number(row.durationRounds),
      targetType,
      timingType: targetType === BUFF_TARGET_USE ? BUFF_TIMING_USE : row.timingType || BUFF_TIMING_HOLD
    }
  })
}

/**
 * 列表列的增减益摘要：`2 条：回血（无限）、中毒`；无行 → `—`。
 *
 * 无限回合（`durationRounds = -1`）在名称后标「无限」——列表里一眼能认出「被动技能自身行」
 * （业务规则契约 §35 R8：界面显示「无限」）。
 */
export function buffsSummaryOf(rows: readonly (SkillBuffView | ItemBuffView)[] | null | undefined): string {
  const list = rows ?? []
  if (list.length === 0) {
    return '—'
  }
  const names = list.map((row) => {
    const name = row.buffName || row.buffId
    return row.durationRounds === PERMANENT_ROUNDS ? `${name}（无限）` : name
  })
  return `${list.length} 条：${names.join('、')}`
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
