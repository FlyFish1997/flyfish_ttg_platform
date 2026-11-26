import { ApiError } from '../../api/client'

/**
 * 升级 / 属性点加点的**共用规则**（契约 **§81** 战役内 / **§98.1** 战役外，业务规则 **§37**）。
 *
 * 为什么要单独一个模块：同一套「五项属性顺序 / 单项可加最大值 / 增量合法性与合计 / 错误码文案 /
 * 一组 testid」要出现在**两个页面**——
 * 1. 战役桌面「状态」页（{@link ../campaign/CampaignStatePanel.vue}，端点带 `campaignId`，契约 §81）；
 * 2. 「我的角色卡」详情页（{@link ../../views/character/MyCharacterDetailView.vue}，端点
 *    `POST /api/characters/{id}/level-up|attributes`，契约 **§98.1**）。
 *
 * 两处各抄一遍「上限 = 等级 × 10、单项最多 min(剩余点, 上限 − 当前)」迟早会有一处改漏
 * （§98.3 明确要求「加点 UI 与文案与战役桌面状态页共用同一个组件，禁止两份规则」）。
 * 这里只放**纯函数与常量**，不放状态：两处各自持有自己的输入 ref。
 *
 * 口径（照抄契约，别在页面里另解释）：
 * - 五项固定顺序 = 契约 §3.5（力量 / 体质 / 精神 / 敏捷 / 魅力），`code` 用于 testid；
 * - 单项上限 = `min(未分配点, 属性上限 − 当前值)`；属性上限 = `等级 × 10`（五项共用）；
 * - 增量只收 **≥ 1 的整数**，全空 / 0 / 负数 / 非整数 → 后端 `40000`（前端先禁用按钮）；
 * - 只增不减：没有减点 / 洗点 / 重置。
 */

/** 五项基础属性的键（与 `AttributeDeltas` 同名字段）。 */
export type GrowthAttrKey = 'strength' | 'constitution' | 'spirit' | 'agility' | 'charm'

/** 固定显示顺序 = 契约 §3.5；`code` 用于 testid（大写，与既有 `board-growth-attr-<CODE>` 对齐）。 */
export const GROWTH_ATTRS: Array<{ code: string; key: GrowthAttrKey; label: string }> = [
  { code: 'STRENGTH', key: 'strength', label: '力量' },
  { code: 'CONSTITUTION', key: 'constitution', label: '体质' },
  { code: 'SPIRIT', key: 'spirit', label: '精神' },
  { code: 'AGILITY', key: 'agility', label: '敏捷' },
  { code: 'CHARM', key: 'charm', label: '魅力' }
]

/** 五项基础属性的一组当前值（`null` / `undefined` = 这一项没读到）。 */
export type GrowthAttrValues = Partial<Record<GrowthAttrKey, number | null | undefined>>

/** 区块形态：`campaign` = 战役桌面状态页（§81）；`player` = 玩家卡详情页（§98.1）。 */
export type GrowthScope = 'campaign' | 'player'

/**
 * 一组 data-testid。
 *
 * 两套名字都是**既有冒烟脚本已经依赖的**（`board-*` 见 smoke 第 128 条、`my-card-*` 见 §98.3），
 * 所以抽组件时不能统一改名，只能按形态各给一套。
 */
export interface GrowthTestids {
  root: string
  attrPoint: string
  attrCap: string
  /** 单项「当前 / 上限」文案。 */
  value: (code: string) => string
  /** 单项加点输入（`el-input-number`）。 */
  input: (key: GrowthAttrKey) => string
  levelUp: string
  submit: string
  error: string
  note: string
  locked: string
}

/** 取该形态的 testid 集合。 */
export function growthTestids(kind: GrowthScope): GrowthTestids {
  if (kind === 'campaign') {
    return {
      root: 'board-growth',
      attrPoint: 'board-growth-attr-point',
      attrCap: 'board-growth-attr-cap',
      value: (code: string) => `board-growth-attr-${code}`,
      input: (key: GrowthAttrKey) => `board-growth-input-${key.toUpperCase()}`,
      levelUp: 'board-level-up',
      submit: 'board-attr-submit',
      error: 'board-growth-error',
      note: 'board-growth-note',
      locked: 'board-growth-locked'
    }
  }
  return {
    root: 'my-card-progress-block',
    attrPoint: 'my-card-attr-point',
    attrCap: 'my-card-attr-cap',
    value: (code: string) => `my-card-attr-value-${code}`,
    input: (key: GrowthAttrKey) => `my-card-attr-${key}`,
    levelUp: 'my-card-level-up',
    submit: 'my-card-attr-submit',
    error: 'my-card-progress-error',
    note: 'my-card-progress-note',
    locked: 'my-card-progress-locked'
  }
}

/**
 * 单项可加的最大值 = `min(未分配点, 上限 − 当前值)`（契约 §81.6 冻结的输入口径，§98.1 沿用）。
 *
 * 正常路径不该触发上限 / 点数错误——后端仍会兜底校验（上限 → `40000`、点数 → `40959`）。
 * 上限缺失（老后端 / 字段未落地）时只按未分配点卡。
 */
export function maxAttrDelta(
  current: number | null | undefined,
  attrPoint: number | null | undefined,
  attrCap: number | null | undefined
): number {
  const point = attrPoint ?? 0
  const capLeft =
    attrCap === null || attrCap === undefined
      ? Number.MAX_SAFE_INTEGER
      : Math.max(0, attrCap - (current ?? 0))
  return Math.max(0, Math.min(point, capLeft))
}

/**
 * 五项基础属性是否都已初始化（未初始化不能加点：后端 `40000`）。
 *
 * 批次 95 / 契约 §88.2 起读侧把 NULL 按 0 返回，所以这里只看「读到的是不是数字」：
 * 数字 0 也算已初始化（「未初始化」只留在库里，界面不再区分）。
 */
export function attrsReadyOf(values: GrowthAttrValues | null | undefined): boolean {
  if (!values) {
    return false
  }
  return GROWTH_ATTRS.every((row) => {
    const value = values[row.key]
    return value !== null && value !== undefined
  })
}

/** 增量合计（只算 ≥ 1 的整数项）。 */
export function deltaTotalOf(inputs: GrowthAttrValues | null | undefined): number {
  if (!inputs) {
    return 0
  }
  return GROWTH_ATTRS.reduce((sum, row) => {
    const value = inputs[row.key]
    return sum + (typeof value === 'number' && Number.isInteger(value) && value > 0 ? value : 0)
  }, 0)
}

/**
 * 「这张卡在战役中，所以两个动作都不能做」的**唯一一句话**（契约 §91.9 战役锁 / §98.1 判序 3）。
 *
 * 两处都用它，避免同一个原因出现两种说法：
 * 1. 区块里禁用时的提示（`locked` 时的可见文案 + 按钮 title）；
 * 2. 后端兜底返回 `40960` 时的错误文案（见 {@link growthErrText}）。
 *
 * `hint` 是调用方额外补的一句（可选，例如战役页说明本战役的卡状态），会挂在括号里。
 */
export function growthLockedText(hint?: string): string {
  const base = '这张卡在战役中：升级与加点禁用，请到战役桌面「状态」页调整'
  return hint ? `${base}（${hint}）` : base
}

/**
 * 升级 / 加点的错误文案（契约 §81 / §98.1，**两处同一套码**）：
 * - `40960` 战役中（只能去战役桌面调整）；
 * - `40958` 经验不足（两轨都不可升）/ `40959` 未分配属性点不足，按码给中文；
 * - `40000`（增量非法 / 数值未初始化 / **加后超过上限**）**直接用后端 message**——
 *   上限没有独立错误码，文案由后端点名「属性超过上限（等级 × 10）」，前端不写死。
 */
export function growthErrText(e: unknown, lockHint?: string): string {
  if (e instanceof ApiError) {
    if (e.code === 40960) {
      // 与区块里的禁用提示**同一句话**（见 {@link growthLockedText}）：同一个原因只能有一种说法。
      return `${growthLockedText(lockHint)}（40960）`
    }
    if (e.code === 40958) {
      return '经验不足，没有可升级的等级（40958）'
    }
    if (e.code === 40964) {
      // （批次 126 / 契约 §119）成长归卡主：店家查看玩家卡时不能升级 / 加点。
      // 文案直接用后端 message —— 线上口径只有一处。
      return '这是玩家的角色卡：升级与加点只能由卡主本人操作，店家只能查看（40964）'
    }

    if (e.code === 40959) {
      return '未分配属性点不足，请减少加点数量（40959）'
    }
    return e.message
  }
  return '操作失败，请稍后重试'
}
