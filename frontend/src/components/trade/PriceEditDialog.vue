<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { shopApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import type { ItemView, ShopPriceRowView } from '../../api/types'

/**
 * 价格编辑弹窗（`docs/接口契约.md` **§32.3 / §32.4 / §32.8**，批次 25 · D41）。
 *
 * `PUT /api/shop/{shopId}/prices/{itemId}/{currencyItemId}` 是 **upsert**：
 * - 新建：选物品 + 货币 + 单价；
 * - 改价：物品 / 货币固定（组合唯一，校验 48），只改单价——改价即覆盖，**没有历史版本**。
 *
 * 后端校验（前端只做同一套的「点不出必然失败」那一层，最终以后端为准）：
 * 物品存在且启用（`40415` / `40000`）；货币必须 `is_currency = 1`（`40000`）；
 * `price` 整数 1..999999（`40000`）；店家改别人的店 → `40302`；目标店家不是 SHOP → `40000`。
 */

const props = defineProps<{
  modelValue: boolean
  /** 价格归属的店家 `user_id`（店家 = 自己；管理员 = 下拉选中的 SHOP 账号）。 */
  shopId: string
  /** 可定价的物品（启用项；物品定义来自 `GET /api/items`）。 */
  items: ItemView[]
  /** 可作计价货币的物品（`is_currency = 1` 的启用项）。 */
  currencies: ItemView[]
  /** 改价时传入现有价格行；`null` = 新建。 */
  editing: ShopPriceRowView | null
}>()

const emit = defineEmits<{
  'update:modelValue': [boolean]
  /** 保存成功：把后端返回的价格行交给调用方（页面据此重读列表）。 */
  saved: [ShopPriceRowView]
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

const editingExisting = computed(() => props.editing !== null)

const form = reactive<{ itemId: string; currencyItemId: string; price: number }>({
  itemId: '',
  currencyItemId: '',
  price: 1
})

const submitting = ref(false)
const errorText = ref('')

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '参数不合法：单价必须是 1~999999 的整数；物品必须启用；货币必须是货币物品（is_currency = 1）；目标必须是 SHOP 账号'
    case 40300:
      return '需要店家 / 管理员账号'
    case 40302:
      return '店家只能维护自己的价格（管理员可代任意店家）'
    case 40415:
      return '物品不存在（可能刚被停用）'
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

function typeLabel(it: { itemType?: string | null }): string {
  return it.itemType ? dict.label('ITEM_TYPE', it.itemType) || it.itemType : '—'
}

watch(
  () => props.modelValue,
  (open) => {
    if (!open) {
      return
    }
    errorText.value = ''
    void dict.load()
    if (props.editing) {
      form.itemId = props.editing.itemId
      form.currencyItemId = props.editing.currencyItemId
      form.price = props.editing.price
    } else {
      form.itemId = props.items[0]?.itemId ?? ''
      form.currencyItemId = props.currencies[0]?.itemId ?? ''
      form.price = 1
    }
  }
)

async function submit(): Promise<void> {
  errorText.value = ''
  if (!props.shopId) {
    errorText.value = '还没选店家：管理员请先在上方下拉选一个 SHOP 账号'
    return
  }
  if (!editingExisting.value && !form.itemId) {
    errorText.value = '请选择要定价的物品'
    return
  }
  if (!editingExisting.value && !form.currencyItemId) {
    errorText.value = '请选择计价货币（必须是货币物品）'
    return
  }
  const price = Number(form.price)
  if (!Number.isInteger(price) || price < 1 || price > 999999) {
    errorText.value = '单价必须是 1~999999 的整数'
    return
  }
  submitting.value = true
  try {
    const saved = await shopApi.setPrice(props.shopId, form.itemId, form.currencyItemId, price)
    ElMessage.success(`已保存价格：${saved.itemName ?? form.itemId} / ${saved.currencyName ?? form.currencyItemId} = ${price}`)
    visible.value = false
    emit('saved', saved)
  } catch (e) {
    // 40302 非本店 / 40000 参数 / 40415 物品没了 —— 弹窗不关
    errorText.value = errText(e)
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="editingExisting ? '改价' : '新增 / 改价'"
    width="600px"
    data-testid="price-edit-dialog"
  >
    <el-form label-width="96px">
      <el-form-item label="物品" required>
        <!-- 改价时组合固定：说明里带物品名，控件只读 -->
        <el-text v-if="editingExisting" data-testid="price-edit-item-fixed">
          {{ editing?.itemName ?? editing?.itemId }}
        </el-text>
        <el-select
          v-else
          v-model="form.itemId"
          filterable
          placeholder="选择物品（只列启用项）"
          class="w-full"
          data-testid="price-edit-item-select"
        >
          <el-option
            v-for="it in items"
            :key="it.itemId"
            :label="`${it.itemName}（${typeLabel(it)}）`"
            :value="it.itemId"
          />
        </el-select>
      </el-form-item>

      <el-form-item label="计价货币" required>
        <el-text v-if="editingExisting" data-testid="price-edit-currency-fixed">
          {{ editing?.currencyName ?? editing?.currencyItemId }}
        </el-text>
        <el-select
          v-else
          v-model="form.currencyItemId"
          filterable
          placeholder="选择货币物品（is_currency = 1）"
          class="w-full"
          data-testid="price-edit-currency-select"
        >
          <el-option
            v-for="it in currencies"
            :key="it.itemId"
            :label="`${it.itemName}（货币）`"
            :value="it.itemId"
          />
        </el-select>
      </el-form-item>

      <el-form-item label="单价" required>
        <el-input-number
          v-model="form.price"
          :min="1"
          :max="999999"
          :step="1"
          :precision="0"
          data-testid="price-edit-price"
        />
        <el-text size="small" type="info" class="tip">整数 1~999999；同一 (物品, 货币) 改价即覆盖</el-text>
      </el-form-item>
    </el-form>

    <el-text size="small" type="info" class="note">
      价格行按 `(店家的 shop_id, 物品, 货币物品)` **唯一**；买家按本组最低价成交、出售回收价 = floor(最低价 × 50%)。
    </el-text>

    <el-alert
      v-if="errorText"
      :title="errorText"
      type="error"
      :closable="false"
      class="alert"
      data-testid="price-edit-error"
    />

    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" data-testid="price-edit-submit" @click="submit">
        保存价格
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.w-full {
  width: 100%;
}
.tip {
  margin-left: 10px;
}
.note {
  display: block;
  margin-top: 8px;
}
.alert {
  margin-top: 12px;
}
</style>
