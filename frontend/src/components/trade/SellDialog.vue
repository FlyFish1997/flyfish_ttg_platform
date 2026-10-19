<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { shopApi, tradeApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import type { ShopPriceEntryView, TradeView, WarehouseItemView } from '../../api/types'

/**
 * 出售弹窗（`docs/接口契约.md` **§32.4 / §32.5 / §32.8**，批次 25 · D41）。
 *
 * 「我的仓库」每行「出售」打开：选货币 + 数量，回收价 = **`floor(本组最低单价 / 2)`**，
 * 调 `POST /api/trade/sell`——物品从本人仓库扣减、货币入本人仓库（货币体积 0、不占容量）。
 *
 * 口径（照后端判序）：
 * 1. **本组无价 → 不能卖**（`40000`）：本组价格的来源是 `GET /api/shop/prices`，所以弹窗打开时
 *    现拉一次，按 `itemId` 过滤；没有就是「该物品未定价」，按钮禁用；
 * 2. 回收单价算出来为 **0** 也拒绝（`40000`）——不产生 0 货币的交易记录（业务规则 §15 第 3 条）；
 * 3. 仓库持有数量不足 → `40928`；
 * 4. 失败一律显示后端 `message` + 错误码。
 */

const props = defineProps<{
  modelValue: boolean
  /** 要卖的仓库行（`null` = 还没选）。`quantity` 是这条仓库行的持有数量。 */
  row: WarehouseItemView | null
}>()

const emit = defineEmits<{
  'update:modelValue': [boolean]
  /** 出售成功：把交易响应交给调用方（仓库页据此重读真值）。 */
  sold: [TradeView]
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '该物品在本组未定价，或回收价为 0 / 数量非法（未定价不能卖）'
    case 40300:
      return '只有玩家能买卖'
    case 40415:
      return '物品不存在（可能刚被停用）'
    case 40928:
      return '仓库里的该物品数量不足（出售数量不能超过持有数量）'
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

function numText(v: number | null | undefined): string {
  return v === null || v === undefined ? '—' : String(v)
}

const loading = ref(false)
const loadError = ref('')
const priceOptions = ref<ShopPriceEntryView[]>([])

const form = reactive<{ currencyItemId: string; quantity: number }>({ currencyItemId: '', quantity: 1 })
const submitting = ref(false)
const errorText = ref('')

const selectedPrice = computed(
  () => priceOptions.value.find((p) => p.currencyItemId === form.currencyItemId) ?? null
)

/** 回收单价 = floor(最低价 / 2)（契约 §32.5 出售判序第 5 条）。 */
const unitRecovery = computed(() => {
  const unit = selectedPrice.value?.unitPrice
  return unit === null || unit === undefined ? null : Math.floor(unit / 2)
})

const totalRecovery = computed(() =>
  unitRecovery.value === null ? null : unitRecovery.value * Number(form.quantity || 0)
)

/** 持有上限：仓库行数量；不可堆叠物品这一行本来就只有 1。 */
const maxQuantity = computed(() => (props.row ? Math.max(1, props.row.quantity) : 1))

const unpriced = computed(() => !loading.value && !loadError.value && priceOptions.value.length === 0)

const blockedReason = computed(() => {
  if (unpriced.value) {
    return '该物品在本组没有价格：未定价不能卖（后端会回 40000）'
  }
  if (unitRecovery.value === 0) {
    return '回收价算出来是 0（floor(最低价 / 2) = 0）：不能卖（后端会回 40000）'
  }
  return ''
})

async function loadPrices(): Promise<void> {
  loading.value = true
  loadError.value = ''
  priceOptions.value = []
  try {
    await dict.load()
    const all = (await shopApi.prices()) ?? []
    priceOptions.value = props.row ? all.find((it) => it.itemId === props.row?.itemId)?.prices ?? [] : []
    form.currencyItemId = priceOptions.value[0]?.currencyItemId ?? ''
    form.quantity = 1
  } catch (e) {
    loadError.value = errText(e)
  } finally {
    loading.value = false
  }
}

watch(
  () => props.modelValue,
  (open) => {
    if (open) {
      errorText.value = ''
      void loadPrices()
    }
  }
)

async function submit(): Promise<void> {
  errorText.value = ''
  const row = props.row
  if (!row) {
    errorText.value = '请先选择要出售的仓库物品'
    return
  }
  if (!form.currencyItemId) {
    errorText.value = '请选择收取货币'
    return
  }
  const quantity = Number(form.quantity)
  if (!Number.isInteger(quantity) || quantity < 1 || quantity > maxQuantity.value) {
    errorText.value = `数量必须是 1~${maxQuantity.value} 的整数`
    return
  }
  if (blockedReason.value !== '') {
    errorText.value = blockedReason.value
    return
  }
  submitting.value = true
  try {
    const trade = await tradeApi.sell({
      itemId: row.itemId,
      quantity,
      currencyItemId: form.currencyItemId
    })
    ElMessage.success(
      `已出售「${row.itemName ?? '物品'}」×${quantity}，获得 ${selectedPrice.value?.currencyName ?? '货币'} ${numText(
        totalRecovery.value
      )}`
    )
    visible.value = false
    emit('sold', trade)
  } catch (e) {
    errorText.value = errText(e)
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <el-dialog v-model="visible" :title="`出售：${row?.itemName ?? '物品'}`" width="560px" data-testid="sell-dialog">
    <el-skeleton v-if="loading" :rows="3" animated />

    <template v-else>
      <el-descriptions :column="3" border class="desc" data-testid="sell-item-desc">
        <el-descriptions-item label="物品">
          <b data-testid="sell-item-name">{{ row?.itemName ?? '—' }}</b>
        </el-descriptions-item>
        <el-descriptions-item label="持有数量">{{ numText(row?.quantity) }}</el-descriptions-item>
        <el-descriptions-item label="单件体积">{{ numText(row?.volume) }}</el-descriptions-item>
      </el-descriptions>

      <el-alert
        v-if="loadError"
        :title="loadError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="sell-load-error"
      />

      <el-alert
        v-if="unpriced"
        type="warning"
        :closable="false"
        title="该物品在本组没有价格：未定价不能卖（后端会回 40000）"
        class="alert"
        data-testid="sell-unpriced"
      />

      <el-alert
        v-else-if="unitRecovery === 0"
        type="warning"
        :closable="false"
        title="回收价算出来是 0（floor(最低价 / 2) = 0）：不能卖（后端会回 40000）"
        class="alert"
        data-testid="sell-zero"
      />

      <el-form v-if="!unpriced" label-width="96px" class="form">
        <el-form-item label="收取货币" required>
          <el-select
            v-model="form.currencyItemId"
            filterable
            placeholder="选择收取货币（只列本组有价货币）"
            class="w-full"
            data-testid="sell-currency-select"
          >
            <el-option
              v-for="p in priceOptions"
              :key="p.currencyItemId"
              :label="`${p.currencyName ?? p.currencyItemId}（最低价 ${p.unitPrice}）`"
              :value="p.currencyItemId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="出售数量" required>
          <el-input-number
            v-model="form.quantity"
            :min="1"
            :max="maxQuantity"
            :step="1"
            :precision="0"
            data-testid="sell-qty"
          />
        </el-form-item>
        <el-form-item label="回收价">
          <el-text size="small" type="info">
            每件 <b data-testid="sell-unit-recovery">{{ numText(unitRecovery) }}</b>
            / 合计 <b data-testid="sell-total">{{ numText(totalRecovery) }}</b>
          </el-text>
        </el-form-item>
      </el-form>

      <el-text size="small" type="info" class="note">
        回收价 = **floor(本组最低价 × 50%)**；物品从**我的仓库**扣减、货币进**我的仓库**（货币体积 0、不占容量）。
      </el-text>
    </template>

    <el-alert
      v-if="errorText"
      :title="errorText"
      type="error"
      :closable="false"
      class="alert"
      data-testid="sell-error"
    />

    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button
        type="primary"
        :loading="submitting"
        :disabled="loading || !!loadError || unpriced || blockedReason !== ''"
        data-testid="sell-submit"
        @click="submit"
      >
        确认出售
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.alert {
  margin-bottom: 12px;
}
.desc {
  margin-bottom: 12px;
}
.form {
  margin-top: 8px;
}
.w-full {
  width: 100%;
}
.note {
  display: block;
  margin-top: 8px;
}
</style>
