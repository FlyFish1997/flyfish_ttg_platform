import { reactive } from 'vue'
import { dictApi } from '../api/endpoints'
import type { DictGroupView, DictItemView } from '../api/types'

/**
 * 字典缓存。**一次拿齐、全站复用**：所有枚举的中文叫法都来自后端 `T_DICT_ITEM`
 * （约定 6：枚举值走字典，不写死在代码里——前端也一样，别在页面里硬编码中文）。
 *
 * 用途：`dict.label('SCENARIO_STATUS', 'PUBLISHED')` → `已发布`；
 * `dict.items('EQUIP_SLOT')` → 下拉框的选项。
 */
const state = reactive<{ groups: DictGroupView[]; loaded: boolean; error: string | null }>({
  groups: [],
  loaded: false,
  error: null
})

async function load(force = false): Promise<void> {
  if (state.loaded && !force) {
    return
  }
  try {
    state.groups = await dictApi.all()
    state.loaded = true
    state.error = null
  } catch (e) {
    // 字典拿不到不该让整页崩：页面会退化成显示码值原文
    state.error = e instanceof Error ? e.message : '字典加载失败'
  }
}

function items(dictType: string): DictItemView[] {
  return state.groups.find((g) => g.dictType === dictType)?.items ?? []
}

/** 码值 → 中文；查不到就把码值原样返回（比显示空白强）。 */
function label(dictType: string, code: string | null | undefined): string {
  if (code === null || code === undefined || code === '') {
    return ''
  }
  return items(dictType).find((i) => i.itemCode === code)?.itemLabel ?? code
}

/** 码值 → 颜色（字典里存的是 `#RRGGBB`），没有就返回 undefined（让组件用默认样式）。 */
function color(dictType: string, code: string | null | undefined): string | undefined {
  if (!code) {
    return undefined
  }
  return items(dictType).find((i) => i.itemCode === code)?.colorValue ?? undefined
}

export const dict = { state, load, items, label, color }
