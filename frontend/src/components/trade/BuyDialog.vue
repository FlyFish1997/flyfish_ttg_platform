<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { tradeApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import type { ShopItemView, TradeView } from '../../api/types'

/**
 * 购买弹窗（`docs/接口契约.md` **§32.4 / §32.5 / §32.8**，批次 25 · D41）。
 *
 * 玩家商店里点「购买」打开：选**货币** + 数量，总价 = 本组最低单价 × 数量，调 `POST /api/trade/buy`。
 *
 * 口径（照后端判序，前端只做「点不出必然失败的操作」这一层）：
 * 1. **只动仓库**：付款从本人仓库扣货币、商品进本人仓库；角色卡不参与；
 * 2. 货币不足 → **`40927`**；入库体积超仓库剩余容量 → **`40017`**；未定价 / 数量非法 → `40000`；
 * 3. 价格是**本组最低价**（响应里 `prices[]` 每个货币一项），前端不再自己比价；
 * 4. 失败一律显示后端 `message` + 错误码（`errText`）。
 */

const props = defineProps<{
  modelValue: boolean
  /** 要买的物品（商店列表的一行；`null` = 还没选，弹窗不提交）。 */
  item: ShopItemView | null
}>()

const emit = defineEmits<{
  'update:modelValue': [boolean]
  /** 购买成功：把交易响应交给调用方（页面据此刷新商店 / 仓库的真值）。 */
  bought: [TradeView]
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

const form = reactive<{ currencyItemId: string; quantity: number }>({ currencyItemId: '', quantity: 1 })
const submitting = ref(false)
const errorText = ref('')

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '未定价 / 数量非法 / 明细不合法（本组至少要有一个该物品对该货币的价）'
    case 40017:
      return '入库体积会超过仓库剩余容量（商品体积 × 数量），先调大容量或取走些物品'
    case 40300:
      return '只有玩家能买卖'
    case 40415:
      return '物品不存在（可能刚被停用）'
    case 40927:
      return '仓库里的货币数量不足（付款 = 单价 × 数量；货币不占容量，等店家 / 管理员发放）'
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

const priceOptions = computed(() => props.item?.prices ?? [])

const selectedPrice = computed(
  () => priceOptions.value.find((p) => p.currencyItemId === form.currencyItemId) ?? null
)

const unitPrice = computed(() => selectedPrice.value?.unitPrice ?? null)

const totalPrice = computed(() => (unitPrice.value === null ? null : unitPrice.value * form.quantity))

const maxQuantity = computed(() => (priceOptions.value.length > 0 ? 9999 : 0))

watch(
  () => props.modelValue,
  (open) => {
    if (!open) {
      return
    }
    errorText.value = ''
    form.currencyItemId = priceOptions.value[0]?.currencyItemId ?? ''
    form.quantity = 1
    void dict.load()
  }
)

async function submit(): Promise<void> {
  errorText.value = ''
  const item = props.item
  if (!item) {
    errorText.value = '请先选择要购买的物品'
    return
  }
  if (!form.currencyItemId) {
    errorText.value = '请选择支付货币'
    return
  }
  const quantity = Number(form.quantity)
  if (!Number.isInteger(quantity) || quantity < 1) {
    errorText.value = '数量必须是 ≥ 1 的整数'
    return
  }
  submitting.value = true
  try {
    const trade = await tradeApi.buy({
      itemId: item.itemId,
      quantity,
      currencyItemId: form.currencyItemId
    })
    const currencyName = selectedPrice.value?.currencyName ?? form.currencyItemId
    ElMessage.success(
      `已购买「${item.itemName ?? '物品'}」×${quantity}，支付 ${currencyName} ${numText(totalPrice.value)}`
    )
    visible.value = false
    emit('bought', trade)
  } catch (e) {
    // 40927 货币不足 / 40017 容量不足 / 40000 未定价或数量非法 / 40415 物品没了 —— 弹窗不关
    errorText.value = errText(e)
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <el-dialog v-model="visible" :title="`购买：${item?.itemName ?? '物品'}`" width="560px" data-testid="buy-dialog">
    <el-alert v-if="!item" type="info" :closable="false" title="请先在商店列表里选一件物品" class="alert" />

    <template v-else>
      <el-descriptions :column="3" border class="desc" data-testid="buy-item-desc">
        <el-descriptions-item label="物品">
          <b data-testid="buy-item-name">{{ item.itemName ?? '—' }}</b>
        </el-descriptions-item>
        <el-descriptions-item label="类型">
          {{ item.itemType ? dict.label('ITEM_TYPE', item.itemType) || item.itemType : '—' }}
        </el-descriptions-item>
        <el-descriptions-item label="单件体积">{{ numText(item.volume) }}</el-descriptions-item>
      </el-descriptions>

      <el-form label-width="96px" class="form">
        <el-form-item label="支付货币" required>
          <el-select
            v-model="form.currencyItemId"
            filterable
            placeholder="选择支付货币（只列本组有价货币）"
            class="w-full"
            data-testid="buy-currency-select"
          >
            <el-option
              v-for="p in priceOptions"
              :key="p.currencyItemId"
              :label="`${p.currencyName ?? p.currencyItemId}（单价 ${p.unitPrice}）`"
              :value="p.currencyItemId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="数量" required>
          <el-input-number
            v-model="form.quantity"
            :min="1"
            :max="maxQuantity"
            :step="1"
            :precision="0"
            data-testid="buy-qty"
          />
          <el-text size="small" type="info" class="qty-tip">
            单价 <b data-testid="buy-unit-price">{{ numText(unitPrice) }}</b>
            / 合计 <b data-testid="buy-total">{{ numText(totalPrice) }}</b>
          </el-text>
        </el-form-item>
      </el-form>

      <el-text size="small" type="info" class="note">
        购买按**本组店家最低价**成交；付款从**我的仓库**扣货币、商品进**我的仓库**，角色卡不参与。
        货币不足会回 40927，仓库体积不够会回 40017。
      </el-text>
    </template>

    <el-alert
      v-if="errorText"
      :title="errorText"
      type="error"
      :closable="false"
      class="alert"
      data-testid="buy-error"
    />

    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button
        type="primary"
        :loading="submitting"
        :disabled="!item"
        data-testid="buy-submit"
        @click="submit"
      >
        确认购买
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
.qty-tip {
  margin-left: 10px;
}
.note {
  display: block;
  margin-top: 8px;
}
</style>
