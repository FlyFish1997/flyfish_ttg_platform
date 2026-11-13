<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { characterApi, warehouseApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import type { CharacterItemsView, PlayerCharacterView, WarehouseView } from '../../api/types'

/**
 * 「取出到卡」弹窗（`docs/接口契约.md` **§31.4 / §31.8**）。
 *
 * 一条链路两个入口，所以两个方向都可能是**固定**的：
 * - 玩家在**「我的仓库」页**点某一行「取出到卡」→ `warehouseItemId` 固定，弹窗里选**自己的角色卡** + 数量；
 * - 玩家在**玩家卡物品面板**点「从仓库取出」→ `characterId` 固定，弹窗里选**仓库里的物品** + 数量。
 *
 * 口径（全部照后端，前端只做「点不出必然失败的操作」这一层）：
 * 1. 仓库行必须属于本人且持有中（`40420`）；角色卡必须是本人（`40406` / `40302`）；
 * 2. `quantity` ∈ 1..仓库行数量（`40000`）；**不可堆叠物品只能是 1**；
 * 3. 其余校验沿用加物品：物品启用、散放需已装备背包（`40013`）、散放体积 ≤ 背包容量（`40014`）；
 * 4. 事务是「**扣源 + 加目标**」——成功后仓库与卡都要重新读（真实值只有服务端有）。
 *
 * 组件不自己跳转、不自己 toast 错误：错的那一步显示后端 `message` + 错误码（`errText`）。
 */

const props = defineProps<{
  modelValue: boolean
  /** 固定的仓库行（「我的仓库」页从某一行发起取货）：传了就不再让人选仓库行。 */
  warehouseItemId?: string
  /** 固定的角色卡（玩家卡物品面板发起取货）：传了就不再让人选卡。 */
  characterId?: string
  /** 固定卡的名字，只用于标题 / 摘要展示。 */
  characterName?: string
  /**
   * 战役上下文（批次 99 第二部分 / D122 / 契约 §91.9）：卡在未结束战役里 `ACTIVE` 时，
   * 只有带上匹配的 `campaignId` 才放行（从战役桌面的「物品 / 装备」进入）；
   * 从「我的仓库」页取货（战役外）不传 → 目标卡被锁时后端回 `40960`。
   */
  campaignId?: string
}>()

const emit = defineEmits<{
  'update:modelValue': [boolean]
  /** 取货成功：把后端返回的 `CharacterItemsView` 交给调用方（面板据此刷新、并说明卡已变）。 */
  taken: [CharacterItemsView]
}>()

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

/** 物品类型标签的颜色（仓库行全是中性信息，固定 primary；留常量免得模板里写 TS 断言）。 */
const itemTypeTag: TagType = 'primary'

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

// ---------- 错误文案 ----------

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '数量不合法（1..仓库行数量；不可堆叠物品只能填 1）'
    case 40013:
      return '卡上还没有已装备的背包，只能先取背包类物品（其余物品必须等背包装备后再取）'
    case 40014:
      return '卡上散放体积会超过背包容量（按 体积 × 数量 计算）'
    case 40302:
      return '这张卡不是你自己的，不能往里取物品'
    case 40406:
      return '角色卡不可见（不存在或不属于你）'
    case 40415:
      return '物品不存在（可能已被停用）'
    case 40420:
      return '仓库物品记录不存在，或不属于你（刷新后重试）'
    case 40960:
      return '目标角色卡在战役中：物品只能在**战役桌面**里取到卡上（战役页签「物品 / 装备」），或等战役结束'
    default:
      return ''
  }
}

function errText(e: unknown): string {
  if (e instanceof ApiError) {
    const hint = hintOf(e.code)
    return `${e.message}（错误码 ${e.code}）${hint ? '，' + hint : ''}`
  }
  return e instanceof Error ? e.message : '操作失败，请稍后再试'
}

// ---------- 读 ----------

const loading = ref(false)
const loadError = ref('')
const submitError = ref('')

const warehouse = ref<WarehouseView | null>(null)
const cards = ref<PlayerCharacterView[]>([])

const form = reactive<{ warehouseItemId: string; characterId: string; quantity: number }>({
  warehouseItemId: '',
  characterId: '',
  quantity: 1
})

const rows = computed(() => warehouse.value?.items ?? [])

const selectedItem = computed(
  () => rows.value.find((r) => r.warehouseItemId === form.warehouseItemId) ?? null
)

/** 传了固定卡就只显示卡名；否则列「我自己的角色卡」让用户选。 */
const cardFixed = computed(() => !!props.characterId)
const itemFixed = computed(() => !!props.warehouseItemId)

const effectiveCharacterId = computed(() => props.characterId || form.characterId)
const effectiveCharacterName = computed(() => {
  if (props.characterId) {
    return props.characterName ?? cards.value.find((c) => c.characterId === props.characterId)?.characterName ?? ''
  }
  return cards.value.find((c) => c.characterId === form.characterId)?.characterName ?? ''
})

/** 数量上限：可堆叠 = 仓库行数量；不可堆叠恒为 1（后端对 >1 回 40000）。 */
const maxQuantity = computed(() => {
  const item = selectedItem.value
  if (!item) {
    return 1
  }
  return item.stackable === 1 ? item.quantity : 1
})

function itemLabel(item: { itemName: string | null; itemType: string | null; quantity: number }): string {
  const type = item.itemType ? dict.label('ITEM_TYPE', item.itemType) || item.itemType : '未知类型'
  return `${item.itemName ?? '—'}（${type}，数量 ${item.quantity}）`
}

function typeLabel(item: { itemType: string | null }): string {
  return item.itemType ? dict.label('ITEM_TYPE', item.itemType) || item.itemType : '—'
}

function armorPartLabel(item: { armorPart: string | null }): string {
  return item.armorPart ? dict.label('ARMOR_PART', item.armorPart) || item.armorPart : '—'
}

function numText(v: number | null | undefined): string {
  return v === null || v === undefined ? '—' : String(v)
}

function onItemChange(): void {
  form.quantity = Math.min(Math.max(1, Number(form.quantity) || 1), maxQuantity.value)
}

async function load(): Promise<void> {
  loading.value = true
  loadError.value = ''
  try {
    await dict.load()
    warehouse.value = await warehouseApi.mine()
    cards.value = props.characterId ? [] : ((await characterApi.listMine()) ?? [])
    form.warehouseItemId = props.warehouseItemId ?? rows.value[0]?.warehouseItemId ?? ''
    form.characterId = props.characterId ?? cards.value[0]?.characterId ?? ''
    form.quantity = 1
  } catch (e) {
    warehouse.value = null
    cards.value = []
    loadError.value = errText(e)
  } finally {
    loading.value = false
  }
}

watch(
  () => props.modelValue,
  (open) => {
    if (open) {
      submitError.value = ''
      void load()
    }
  }
)

// ---------- 提交 ----------

const submitting = ref(false)

async function submit(): Promise<void> {
  submitError.value = ''
  const item = selectedItem.value
  if (!item) {
    submitError.value = '请先选择要取出的仓库物品'
    return
  }
  if (!effectiveCharacterId.value) {
    submitError.value = '请先选择要取到的角色卡（只能选自己的卡）'
    return
  }
  const quantity = Number(form.quantity)
  if (!Number.isInteger(quantity) || quantity < 1 || quantity > maxQuantity.value) {
    submitError.value = `数量必须是 1~${maxQuantity.value} 的整数（不可堆叠物品只能填 1）`
    return
  }
  submitting.value = true
  try {
    const view = await warehouseApi.toCharacter(
      item.warehouseItemId,
      {
        characterId: effectiveCharacterId.value,
        quantity
      },
      props.campaignId
    )
    ElMessage.success(`已从仓库取出「${item.itemName ?? '物品'}」×${quantity} 到「${effectiveCharacterName.value || '角色卡'}」`)
    visible.value = false
    emit('taken', view)
  } catch (e) {
    // 40000 / 40013 / 40014 / 40406 / 40302 / 40420 —— 弹窗不关，把后端文案与错误码显示出来
    submitError.value = errText(e)
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="itemFixed ? '取出到卡' : '从仓库取出'"
    width="620px"
    data-testid="warehouse-take-dialog"
  >
    <el-alert v-if="loadError" :title="loadError" type="error" :closable="false" class="alert" />

    <el-skeleton v-if="loading" :rows="4" animated />

    <template v-else-if="warehouse">
      <el-text size="small" type="info" class="summary" data-testid="warehouse-take-summary">
        仓库容量 <b>{{ numText(warehouse.capacity) }}</b> / 已占体积 <b>{{ numText(warehouse.usedVolume) }}</b>
      </el-text>

      <el-form label-width="96px" class="form">
        <el-form-item label="仓库物品" required>
          <!-- 从某一行发起时物品固定，只展示不可改 -->
          <el-text v-if="itemFixed && selectedItem" data-testid="warehouse-take-item-fixed">
            {{ itemLabel({ itemName: selectedItem.itemName, itemType: selectedItem.itemType, quantity: selectedItem.quantity }) }}
          </el-text>
          <el-select
            v-else
            v-model="form.warehouseItemId"
            filterable
            placeholder="选择仓库里的物品"
            class="w-full"
            data-testid="warehouse-take-item-select"
            @change="onItemChange"
          >
            <el-option v-for="r in rows" :key="r.warehouseItemId" :label="itemLabel(r)" :value="r.warehouseItemId" />
          </el-select>
        </el-form-item>

        <el-form-item label="取到角色卡" required>
          <el-text v-if="cardFixed" data-testid="warehouse-take-card-fixed">
            {{ effectiveCharacterName || props.characterId }}
          </el-text>
          <el-select
            v-else
            v-model="form.characterId"
            filterable
            placeholder="选择自己的角色卡"
            class="w-full"
            data-testid="warehouse-take-card-select"
          >
            <el-option v-for="c in cards" :key="c.characterId" :label="c.characterName || c.characterId" :value="c.characterId" />
          </el-select>
        </el-form-item>

        <el-form-item label="数量" required>
          <el-input-number
            v-model="form.quantity"
            :min="1"
            :max="maxQuantity"
            :step="1"
            :precision="0"
            data-testid="warehouse-take-qty"
          />
          <el-text size="small" type="info" class="qty-tip">
            最多 {{ maxQuantity }}（不可堆叠物品只能取 1）
          </el-text>
        </el-form-item>
      </el-form>

      <el-table :data="rows" border size="small" max-height="220" data-testid="warehouse-take-table">
        <el-table-column label="名称" min-width="150">
          <template #default="{ row }">
            <span data-testid="warehouse-take-row-name">{{ row.itemName ?? '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="类型" width="100">
          <template #default="{ row }">
            <el-tag size="small" :type="itemTypeTag" data-testid="warehouse-take-row-type">{{
              typeLabel(row)
            }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="部位" width="90">
          <template #default="{ row }">{{ armorPartLabel(row) }}</template>
        </el-table-column>
        <el-table-column label="数量" width="80">
          <template #default="{ row }">
            <span data-testid="warehouse-take-row-qty">{{ row.quantity }}</span>
          </template>
        </el-table-column>
        <el-table-column label="单件体积" width="100">
          <template #default="{ row }">{{ numText(row.volume) }}</template>
        </el-table-column>
        <template #empty>
          <el-empty description="仓库里还没有可取的物品（等店家 / 管理员发放）" />
        </template>
      </el-table>

      <el-text size="small" type="info" class="note">
        取货 = 仓库扣数量 + 角色卡加行（扣源 + 加目标，不许凭空增减）。取到卡上后仍是**散放**状态，
        需要装备请到物品面板操作；卡上没有已装备的背包时只能先取背包类物品（否则 40013）。
      </el-text>
    </template>

    <el-alert
      v-if="submitError"
      :title="submitError"
      type="error"
      :closable="false"
      class="alert"
      data-testid="warehouse-take-error"
    />

    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button
        type="primary"
        :loading="submitting"
        :disabled="loading || !!loadError || !warehouse"
        data-testid="warehouse-take-submit"
        @click="submit"
      >
        确认取出
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.alert {
  margin-bottom: 12px;
}
.form {
  margin-top: 12px;
}
.summary {
  margin-bottom: 4px;
}
.w-full {
  width: 100%;
}
.qty-tip {
  margin-left: 8px;
}
.note {
  display: block;
  margin-top: 8px;
}
</style>
