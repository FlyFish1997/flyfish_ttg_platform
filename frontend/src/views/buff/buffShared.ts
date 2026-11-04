import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import { fmtTime, numText, statusCodeLabel, statusTagOf } from '../../components/ability/abilityShared'
import type { BuffEffectView } from '../../api/types'

/**
 * 增减益模块的共用小工具（契约 **§70** / 业务规则契约 **§28**）。
 *
 * 为什么单独一个模块：三个消费方（定义页 `/buffs`、地图编辑的格挂靠弹窗、战役桌面的增减益面板）
 * 读的是同一套字典、同一批错误码、同一份「效果行」文案。口径一旦各写一遍就会互相打脸
 * （典型例子：`effectTarget = ATTR` 时显示 `attrCode` 的中文、否则显示目标的中文——写错一处
 * 就会把「五项属性」显示成「力量」）。
 *
 * 这里只放**纯函数**，不放状态。
 */

export { fmtTime, numText, statusCodeLabel, statusTagOf }

/** 目标是不是「五项属性」（契约 §70.2 字典 `BUFF_EFFECT_TARGET` 的 `ATTR`）。 */
export const ATTR_TARGET = 'ATTR'

/**
 * 一条效果行的**中文摘要**，如 `生命值 +5` / `力量 -2`。
 *
 * 口径（§28 R2）：方向由 `effectValue` 的正负表达，**不由类别表达**；`ATTR` 行显示属性名
 * （字典 `CHAR_ATTR`），其它目标显示目标名（字典 `BUFF_EFFECT_TARGET`）。
 */
export function effectLabelOf(effect: BuffEffectView): string {
  const target =
    effect.effectTarget === ATTR_TARGET
      ? dict.label('CHAR_ATTR', effect.attrCode) || effect.attrCode || '五项属性'
      : dict.label('BUFF_EFFECT_TARGET', effect.effectTarget) || effect.effectTarget
  const value = effect.effectValue
  const sign = value >= 0 ? '+' : ''
  return `${target} ${sign}${value}`
}

/** 一组效果行的摘要（列表列用）：有行就逐条列，没有就退回效果说明，再没有就「—」。 */
export function effectsSummaryOf(
  effects: BuffEffectView[] | null | undefined,
  effectDesc: string | null | undefined
): string {
  if (!effects || effects.length === 0) {
    return effectDesc && effectDesc.trim() !== '' ? effectDesc : '—'
  }
  return effects.map(effectLabelOf).join('、')
}

/** 类别中文（字典 `BUFF_CATEGORY`；字典没加载时退回码值原文）。 */
export function categoryLabelOf(code: string | null | undefined): string {
  if (!code) {
    return '—'
  }
  return dict.label('BUFF_CATEGORY', code) || code
}

/**
 * 类别 → 标签色（**纯展示**，§28 R3）：增益绿、减益红。
 *
 * 注意这**不表示效果方向**——一个 `DEBUFF` 完全可能带 `+5` 的精神值（契约 §70.1 第 1 条举例）。
 */
export function categoryTagOf(code: string | null | undefined): 'success' | 'danger' | 'info' {
  if (code === 'BUFF') {
    return 'success'
  }
  if (code === 'DEBUFF') {
    return 'danger'
  }
  return 'info'
}

/** 持续回合的展示：`null` / 非正数一律「—」（不能显示 0 回合，那读起来像「不生效」）。 */
export function roundsTextOf(v: number | null | undefined): string {
  return v === null || v === undefined || v <= 0 ? '—' : String(v)
}

// ---------- 错误文案（与 abilityShared / ItemListView 同一套写法：后端 message 已是人话，
// 前端只补「这一码该怎么办」）----------

/**
 * 错误码 → 「这一码该怎么办」的补充说明（契约 **§70.10** 要求补 `40302` / `40311` / `40432` / `40433`）。
 *
 * 返回空串 = 不改写后端 message。文案写成**模块无关**的：同一个码在定义页、地图挂靠、战役施加三处
 * 含义一致，所以只在提示里点出「哪个环节会撞到它」。
 */
export function buffHintOf(code: number): string {
  switch (code) {
    case 40000:
      return (
        '参数不合法：名称必填（≤ 200）、类别取字典 BUFF_CATEGORY、默认持续回合 1~99、' +
        '效果行至少 1 条且数值非 0、绝对值 ≤ 999、目标取字典 BUFF_EFFECT_TARGET、' +
        'ATTR 行必须选属性（CHAR_ATTR）；停用的增减益不能新施加 / 新挂靠（§70.4）'
      )
    case 40300:
      return '需要店家 / 管理员账号（玩家不能维护增减益定义，也不能施加到角色）'
    case 40302:
      return '只能维护自己创建的增减益：别人建的要找管理员改；历史定义（creatorId 为空）只有管理员能维护（§70.3）'
    case 40311:
      return '这个增减益的创建者与地图归属方不在同一组，不能挂到这张图的格子上（§28 R5 组闸）'
    case 40407:
      return '地图不可见或不是你的图（也检查这个格子是否属于该地图），刷新后再试'
    case 40411:
      return '战役不可见：不存在、已结束，或你不是该战役的店家（§70.7 判序第 1、2 条）'
    case 40414:
      return '角色卡不在本战役的「在用」状态，或不属于该战役：换一张卡再试'
    case 40432:
      return '增减益不存在，或不在你的可见范围内（§70.5），刷新列表再试'
    case 40433:
      return '增减益的挂靠 / 实例行不存在（可能已到期被删除），刷新后再试'
    default:
      return ''
  }
}

/** 统一的错误文案：后端 `message`（已是人话）+ 错误码 + 本码该怎么办。 */
export function buffErrText(e: unknown): string {
  if (e instanceof ApiError) {
    const hint = buffHintOf(e.code)
    return `${e.message}（错误码 ${e.code}）${hint ? '，' + hint : ''}`
  }
  return e instanceof Error ? e.message : '操作失败，请稍后再试'
}
