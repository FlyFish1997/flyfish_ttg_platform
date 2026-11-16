<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ApiError } from '../../api/client'
import { itemApi } from '../../api/endpoints'
import type { CharacterItemView, ItemView } from '../../api/types'
import { dict } from '../../stores/dict'

/**
 * **物品只读详情抽屉**（/ 用户需求：背包与装备页的物品都能点开看详情）。
 *
 * （批次 101 / 契约 §93.3）从 `components/campaign/` 移到 `components/item/`：
 * 它不再只是战役桌面的东西——**NPC / 玩家角色卡详情的装备区也用它**。
 * 组件本身对 `characterItem` 的语义没变（「持有行」可以来自卡面板，也可以来自桌面），
 * `board-item-*` 这批 testid **保持不变**（既有验证记录按它们取证）。
 *
 * 数据 = 两端拼起来：
 * 1. **物品定义**：`GET /api/items/{itemId}`（登录即可读；含 `attackRange` / `useRange` /
 *    `weaponDamage` / `healAmount` / `handHoldMode` / `effects` 等完整字段）；
 * 2. **持有行**：调用方传进来的 `CharacterItemView`（数量 / 装备槽 / 持有状态 + 批次 101 起带 `iconUrl`）——
 *    这些是「这个人身上的这件」的信息，定义里没有。
 *
 * 口径：
 * - **只读**：本抽屉不发任何写请求，装备 / 卸下 / 使用仍在既有入口（§26.3 / §39.3）；
 * - **不适用就是「—」**：部位只对防具、容量只对背包、治疗量只对消耗品、武器伤害 / 手持方式
 *   只对武器有意义（§26.2 / §39.2 / §44.2 / §49.2），其余显示「—」而不是 0；
 * - ⚠️ **但 `useRange = 0` 不是「不适用」**（契约 **§77.2**，批次 80 / 待办 D101）：
 *   使用距离 0~99、空 = 1，**0 = 只可以作用于自身**，所以这里必须显示 `0` 而不是「—」。
 * - 枚举中文一律走字典（`ITEM_TYPE` / `ARMOR_PART` / `HAND_HOLD_MODE` / `CHAR_ATTR` /
 *   `EQUIP_SLOT` / `HOLD_STATUS`），字典未加载时退回码值原文。
 * - 图标（批次 101）：定义读到了用 `ItemView.iconUrl`，读不到时退回**持有行**的 `iconUrl`
 *   （批次 101 起后端在持有行上直接给生效值），所以图标区永不为空。
 *
 * 两个面板（背包 / 装备）与角色卡详情的装备区共用本组件，避免同一套字段在三处各写一遍（三个真源）。
 */
const props = defineProps<{
  /** 抽屉开关（`v-model`）。 */
  modelValue: boolean
  /** 要展示的**持有行**（背包的一行 / 装备槽里的一件）；`null` = 没有内容。 */
  characterItem?: CharacterItemView | null
}>()

const emit = defineEmits<{ 'update:modelValue': [value: boolean] }>()

const visible = computed<boolean>({
  get: () => props.modelValue,
  set: (value) => emit('update:modelValue', value)
})

/** 物品定义（`GET /api/items/{itemId}` 的回包）；读不到时为 `null`（只显示持有行里有的字段）。 */
const definition = ref<ItemView | null>(null)
const loading = ref(false)
const errorText = ref('')

/** 无值一律「—」。⚠️ 判空只认 `null` / `undefined` / `''`：**数字 `0` 是真实值**，显示 `0`。 */
function nz(value: number | string | null | undefined): string {
  return value === null || value === undefined || value === '' ? '—' : String(value)
}

/** 码值 → 字典中文；空码值 → `fallback`（默认「—」）。 */
function dictLabel(dictType: string, code: string | null | undefined, fallback = '—'): string {
  if (!code) {
    return fallback
  }
  return dict.label(dictType, code) || code
}

/** 属性码 → 中文（字典 `CHAR_ATTR`）。 */
function attrLabelOf(attrCode: string): string {
  return dict.label('CHAR_ATTR', attrCode) || attrCode
}

/** 带符号整数：`+3` / `-1` / `0`。 */
function signedOf(value: number): string {
  return value > 0 ? `+${value}` : String(value)
}

/** 必然先手：`1` / `true` = 是，`0` / `false` = 否，缺失 = 「—」。 */
function firstStrikeLabel(value: number | boolean | null | undefined): string {
  if (value === 1 || value === true) {
    return '是'
  }
  if (value === 0 || value === false) {
    return '否'
  }
  return '—'
}

/** 名称：定义优先，读不到时退回持有行里的名字。 */
const itemName = computed(
  () => definition.value?.itemName ?? props.characterItem?.itemName ?? '—'
)

/**
 * 图标（批次 101 / 契约 §93.3）：定义读到了用 `ItemView.iconUrl`，读不到时退回持有行的 `iconUrl`
 * （后端在持有行上给的就是同一份生效值，见 §93.2）；两者都没有才为空（此时不渲染 `<img>`）。
 */
const iconUrl = computed<string>(
  () => definition.value?.iconUrl ?? props.characterItem?.iconUrl ?? ''
)

/** 图标是不是默认图：与 {@link iconUrl} 同一优先级（定义优先，回退持有行）。 */
const iconIsDefault = computed<boolean>(
  () => definition.value?.iconIsDefault ?? props.characterItem?.iconIsDefault ?? false
)

/** 类型：字典 `ITEM_TYPE`（定义读不到时用持有行里的类型兜底）。 */
const itemTypeLabel = computed(() =>
  dictLabel('ITEM_TYPE', definition.value?.itemType ?? props.characterItem?.itemType)
)

/** 部位：字典 `ARMOR_PART`；非防具（或未读到定义）显示「—」。 */
const armorPartLabel = computed(() => dictLabel('ARMOR_PART', definition.value?.armorPart))

/** 容量：只有背包有值（§26.2「不适用就是 null」）。 */
const capacityLabel = computed(() => nz(definition.value?.capacity))

/** 可堆叠：`1` 可堆叠 / `0` 不可堆叠。 */
const stackableLabel = computed(() => {
  const value = definition.value?.stackable
  if (value === null || value === undefined) {
    return '—'
  }
  return value === 1 ? '可堆叠' : '不可堆叠'
})

/** 治疗量：只有消耗品可 > 0；0 / 空 = 不治疗，显示「—」。 */
const healLabel = computed(() => {
  const value = definition.value?.healAmount
  return value !== null && value !== undefined && value > 0 ? String(value) : '—'
})

/** 武器伤害：只有武器可 > 0；0 / 空 = 无加成，显示「—」。 */
const damageLabel = computed(() => {
  const value = definition.value?.weaponDamage
  return value !== null && value !== undefined && value > 0 ? String(value) : '—'
})

/** 手持方式：字典 `HAND_HOLD_MODE`（仅武器有值）。 */
const handLabel = computed(() => dictLabel('HAND_HOLD_MODE', definition.value?.handHoldMode))

/** 装备槽：字典 `EQUIP_SLOT`；空槽 = 散放（§5.1 第 4 条：状态与槽位是两个维度）。 */
const slotLabel = computed(() =>
  props.characterItem?.equipSlot ? dictLabel('EQUIP_SLOT', props.characterItem.equipSlot) : '散放'
)

/** 持有状态：字典 `HOLD_STATUS`。 */
const holdStatusLabel = computed(() => dictLabel('HOLD_STATUS', props.characterItem?.status))

/** 效果明细（定义上的 `effects`，逐条「属性 + 数值」）。 */
const effects = computed(() => definition.value?.effects ?? [])

/** 打开（或换了一件）时读定义：只读、失败只在抽屉里提示，不把面板弄挂。 */
async function loadDefinition(itemId: string): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    definition.value = await itemApi.get(itemId)
  } catch (e) {
    definition.value = null
    errorText.value =
      e instanceof ApiError ? `${e.message}（${e.code}）` : '读取物品定义失败（只影响详情，不影响面板）'
  } finally {
    loading.value = false
  }
}

watch(
  () => [props.modelValue, props.characterItem?.characterItemId ?? '', props.characterItem?.itemId ?? ''] as const,
  ([open, , itemId]) => {
    if (!open) {
      return
    }
    if (!itemId) {
      definition.value = null
      errorText.value = ''
      return
    }
    void loadDefinition(itemId)
  },
  { immediate: false }
)
</script>

<template>
  <el-drawer
    v-model="visible"
    title="物品详情"
    size="440px"
    destroy-on-close
    data-testid="board-item-drawer"
  >
    <div v-loading="loading" data-testid="board-item-detail">
      <el-alert v-if="errorText" :title="errorText" type="warning" :closable="false" class="alert" />

      <el-descriptions :column="1" border size="small">
        <!-- 图标（批次 101 / 契约 §93.3）：定义与持有行都是服务端给的**生效值**，这里只画 -->
        <el-descriptions-item label="图标">
          <div class="detail-icon-cell">
            <img
              v-if="iconUrl"
              :src="iconUrl"
              :alt="itemName"
              loading="lazy"
              class="detail-icon"
              data-testid="board-item-icon"
            />
            <span v-else data-testid="board-item-icon-empty">—</span>
            <el-tag
              v-if="iconUrl && iconIsDefault"
              size="small"
              type="info"
              effect="plain"
              data-testid="board-item-icon-default-badge"
            >
              默认
            </el-tag>
          </div>
        </el-descriptions-item>
        <el-descriptions-item label="名称">
          <span data-testid="board-item-name">{{ itemName }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="类型">
          <span data-testid="board-item-type">{{ itemTypeLabel }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="部位">
          <span data-testid="board-item-part">{{ armorPartLabel }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="体积">
          <span data-testid="board-item-volume">{{ nz(definition?.volume) }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="容量">
          <span data-testid="board-item-capacity">{{ capacityLabel }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="可堆叠">
          <span data-testid="board-item-stackable">{{ stackableLabel }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="治疗量">
          <span data-testid="board-item-heal">{{ healLabel }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="武器伤害">
          <span data-testid="board-item-damage">{{ damageLabel }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="手持方式">
          <span data-testid="board-item-hand">{{ handLabel }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="攻击距离">
          <span data-testid="board-item-attack-range">{{ nz(definition?.attackRange) }}</span>
        </el-descriptions-item>
        <!-- 使用距离（契约 §59.1 / §77.2）：0~99，空 = 1；**0 = 只可以作用于自身**，必须显示 0 而不是「—」 -->
        <el-descriptions-item label="使用距离">
          <span data-testid="board-item-use-range">{{ nz(definition?.useRange) }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="必然先手">
          <span data-testid="board-item-first-strike">{{ firstStrikeLabel(definition?.firstStrike) }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="效果说明">
          <span data-testid="board-item-effect">{{ definition?.effectDesc || '—' }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="物品描述">
          <span data-testid="board-item-desc">{{ definition?.itemDesc || '—' }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="效果明细">
          <div class="effect-list" data-testid="board-item-effects">
            <div
              v-for="(effect, index) in effects"
              :key="index"
              class="effect-row"
              data-testid="board-item-effect-row"
            >
              {{ attrLabelOf(effect.attrCode) }} {{ signedOf(effect.numValue) }}
            </div>
            <span v-if="effects.length === 0">—</span>
          </div>
        </el-descriptions-item>
        <el-descriptions-item label="数量">
          <span data-testid="board-item-qty">{{ nz(characterItem?.quantity) }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="装备槽">
          <span data-testid="board-item-slot">{{ slotLabel }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="持有状态">
          <span data-testid="board-item-status">{{ holdStatusLabel }}</span>
        </el-descriptions-item>
      </el-descriptions>

      <el-text size="small" type="info" class="note">
        只读详情：物品定义来自 `GET /api/items/{itemId}`，数量 / 槽位 / 持有状态 / 图标来自角色持有列表；
        装备 / 卸下 / 使用仍在既有入口。
      </el-text>
    </div>
  </el-drawer>
</template>

<style scoped>
.alert {
  margin-bottom: 8px;
}
.effect-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.effect-row {
  font-size: 13px;
}
.detail-icon-cell {
  display: flex;
  align-items: center;
  gap: 8px;
}
.detail-icon {
  width: 48px;
  height: 48px;
  object-fit: contain;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  background: var(--el-fill-color-light);
}
.note {
  display: block;
  margin-top: 10px;
}
</style>
