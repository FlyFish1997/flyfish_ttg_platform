<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { itemApi, skillPriceApi, talentPriceApi } from '../../api/endpoints'
import { dict } from '../../stores/dict'
import { abilityErrText, currencyItemsOf, fmtTime, numText, statusCodeLabel, statusTagOf } from './abilityShared'
import type { AbilityPriceView, ItemView } from '../../api/types'

/**
 * 「定价」弹窗（契约 **§68.6**）：技能定义页与天赋定义页**共用**这一个组件。
 *
 * 为什么是一个弹窗而不是展开行：价格行的操作有三步（加价 / 改价 / 上下架）且带一张子表，
 * 展开行会把定义列表（本来就有 9 列）挤得没法读；与「价格表」页的 `PriceEditDialog` 同一形态。
 *
 * 口径（照抄 §68.6，别在页面里另解释）：
 * 1. **定价权 = 定义写权**：店家只能给自己创建的技能 / 天赋定价（否则 `40302`）、管理员不限——
 *    所以入口按钮由**调用方**按 `isAdmin || creatorId === 我的 userId` 决定显不显示（本弹窗不再判一遍）；
 * 2. `PUT .../prices/{currencyItemId}` 是 **upsert**：加价与改价是同一个动作，并顺带置 `ENABLED`；
 * 3. **不物理删除**：下架 = `status = DISABLED`（行留在列表里，可再上架）。
 *    价格行不存在（上架 / 下架的 `currencyItemId` 已经不是这一行的）→ `40431`；
 * 4. `price` 1..999999（`40000`）；货币物品必须存在、启用、`is_currency = 1`（`40415` / `40000`）。
 *
 * 两个定义的价格 API 逐项同形（只有路径前缀不同），所以这里按 `abilityKind` 选一个，
 * 页面侧不用各自再写一遍弹窗。
 */
const props = defineProps<{
  modelValue: boolean
  /** `skill` = 技能定价（`/api/skills/{id}/prices`）；`talent` = 天赋定价（`/api/talents/{id}/prices`）。 */
  abilityKind: 'skill' | 'talent'
  /** 被定价的定义 id。 */
  abilityId: string
  /** 定义名称（只用于标题 / 提示文案）。 */
  abilityName: string
}>()

const emit = defineEmits<{
  'update:modelValue': [boolean]
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

/** 两个同形 API 的选路：只在**这一处**按 `abilityKind` 分支，页面与模板都不再判。 */
const priceApi = computed(() => (props.abilityKind === 'skill' ? skillPriceApi : talentPriceApi))

const kindLabel = computed(() => (props.abilityKind === 'skill' ? '技能' : '天赋'))
/** 锚点前缀：`skill-price-*` / `talent-price-*`（与 `data-testid` 命名约定一致）。 */
const testPrefix = computed(() => `${props.abilityKind}-price`)

// ---------- 读：价格行 + 可选货币 ----------

const rows = ref<AbilityPriceView[]>([])
const currencies = ref<ItemView[]>([])
/** 价格行读取中（只罩表格 / 下拉，不罩「保存」按钮）。 */
const loading = ref(false)
/** 提交中（只罩「保存定价」按钮）。与 `loading` 分开：保存时表格不该整片变灰、读列表时按钮也不该转。 */
const saving = ref(false)
const listError = ref('')
const submitError = ref('')
/** 正在上架 / 下架的那条价格行（防连点），存 `currencyItemId`。 */
const actingCurrencyId = ref('')

/**
 * 已有价格行的货币 id 集合：只用于给下拉**标注**「已定价」，不用于过滤。
 *
 * 为什么不直接把它们从下拉里去掉：`PUT` 是 **upsert**，「改价」本来就是拿同一个货币再存一次
 * （§68.6：唯一键 `(shop_id, 定义 id, currency_item_id)` 保证再上架复用同一行）。把已定价的货币藏起来，
 * 「改价」按钮就无从下手（它选中的那个货币恰好不在选项里）；所以这里改成**标注覆盖语义**：
 * 用户看得见「这条保存会覆盖已有价格」，就不会误以为在加第二条价。
 */
const pricedCurrencyIds = computed(() => new Set(rows.value.map((r) => r.currencyItemId)))

const form = reactive<{ currencyItemId: string; price: number | undefined }>({
  currencyItemId: '',
  price: undefined
})

async function loadPrices(): Promise<void> {
  if (!props.abilityId) {
    rows.value = []
    return
  }
  loading.value = true
  listError.value = ''
  try {
    rows.value = (await priceApi.value.list(props.abilityId)) ?? []
  } catch (e) {
    rows.value = []
    listError.value = abilityErrText(e)
  } finally {
    loading.value = false
  }
}

/**
 * 可作计价货币的物品 = **启用**（`GET /api/items` 默认只返回启用项）且 `is_currency = 1`。
 *
 * 与「价格表」页同一取法（§32.4 / §68.6 的货币校验同源）：这里不另外做一个货币专用接口。
 * 拿不到时把错误留在 `listError` 上而不是静默空下拉——空下拉会被误读成「系统里没有货币」。
 */
async function loadCurrencies(): Promise<void> {
  try {
    const items = (await itemApi.list()) ?? []
    currencies.value = currencyItemsOf(items)
  } catch (e) {
    currencies.value = []
    if (!listError.value) {
      listError.value = abilityErrText(e)
    }
  }
}

/** 打开弹窗 / 货币列表回来时补一个确定默认值（避免下拉显示空白）。 */
function syncDefaultCurrency(): void {
  if (!currencies.value.some((c) => c.itemId === form.currencyItemId)) {
    form.currencyItemId = currencies.value[0]?.itemId ?? ''
  }
}

/**
 * 货币下拉的文案。**已定过价的货币仍可选中**：保存就是**覆盖**那一条（upsert，§68.6），
 * 所以只在这里标注出来，免得用户以为在加第二条价。
 *
 * 为什么用 `label` 而不是 `<el-option>` 里的 slot：`el-select` 的已选项是拿 `label` 渲染的，
 * 用 slot 的写法选中后会显示成一个空行（且冒烟按文本挑选项时抓不到）。
 */
function currencyOptionLabel(c: ItemView): string {
  return pricedCurrencyIds.value.has(c.itemId)
    ? `${c.itemName}（货币 · 已定价，保存 = 改价）`
    : `${c.itemName}（货币）`
}

watch(
  () => props.modelValue,
  (open) => {
    if (!open) {
      return
    }
    submitError.value = ''
    form.currencyItemId = ''
    form.price = undefined
    void dict.load()
    // 货币与价格行两路并发；两边都可能最后补齐默认选项，所以各自回来后再 sync 一次
    void loadCurrencies().then(syncDefaultCurrency)
    void loadPrices().then(syncDefaultCurrency)
  }
)

// ---------- 写：upsert（加价 / 改价）----------

function pickForEdit(row: AbilityPriceView): void {
  form.currencyItemId = row.currencyItemId
  form.price = row.price
}

async function submitPrice(): Promise<void> {
  submitError.value = ''
  if (!form.currencyItemId) {
    submitError.value = '请选择计价货币（必须是 is_currency = 1 的启用物品）'
    return
  }
  const price = form.price
  if (price === undefined || price === null || !Number.isInteger(price) || price < 1 || price > 999999) {
    submitError.value = '单价必须是 1~999999 的整数'
    return
  }
  saving.value = true
  try {
    const saved = await priceApi.value.upsert(props.abilityId, form.currencyItemId, price)
    ElMessage.success(
      `已定价：${props.abilityName || kindLabel.value} / ${saved.currencyName ?? form.currencyItemId} = ${price}（已上架）`
    )
    form.price = undefined
    await loadPrices()
  } catch (e) {
    // 40302 不是自己建的 / 40000 单价或货币不合法 / 40415 货币物品没了 / 40422 40423 定义没了
    submitError.value = abilityErrText(e)
  } finally {
    saving.value = false
  }
}

// ---------- 写：上架 / 下架（幂等；行不存在 → 40431）----------

async function togglePriceStatus(row: AbilityPriceView): Promise<void> {
  const enable = row.status !== 'ENABLED'
  const currencyLabel = row.currencyName ?? row.currencyItemId
  try {
    await ElMessageBox.confirm(
      enable
        ? `确定上架「${props.abilityName || kindLabel.value}」的 ${currencyLabel} 价格 ${row.price} 吗？上架后玩家商城立刻能看到它。`
        : `确定下架「${props.abilityName || kindLabel.value}」的 ${currencyLabel} 价格 ${row.price} 吗？下架只是 status = DISABLED，价格行保留、随时可以再上架。`,
      enable ? '上架价格' : '下架价格',
      {
        type: enable ? 'info' : 'warning',
        confirmButtonText: enable ? '确认上架' : '确认下架',
        cancelButtonText: '取消'
      }
    )
  } catch {
    return
  }

  actingCurrencyId.value = row.currencyItemId
  submitError.value = ''
  try {
    if (enable) {
      await priceApi.value.enable(props.abilityId, row.currencyItemId)
      ElMessage.success(`已上架 ${currencyLabel} 价格`)
    } else {
      await priceApi.value.disable(props.abilityId, row.currencyItemId)
      ElMessage.success(`已下架 ${currencyLabel} 价格`)
    }
    await loadPrices()
  } catch (e) {
    // 40431 = 价格行不存在（例如另一个标签页刚改过）/ 40302 = 不是自己建的
    submitError.value = abilityErrText(e)
  } finally {
    actingCurrencyId.value = ''
  }
}

/** 行视图：状态文案走字典 `ENABLE_STATUS`（约定 6）；价格 / 货币名缺失时显示「—」。 */
const rowViews = computed(() =>
  rows.value.map((r) => ({
    ...r,
    currencyLabel: r.currencyName ?? r.currencyItemId,
    statusLabel: statusCodeLabel(r.status),
    statusTag: statusTagOf(r.status),
    isEnabled: r.status === 'ENABLED',
    updatedAtLabel: fmtTime(r.updatedAt)
  }))
)
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="`定价：${abilityName || abilityId}`"
    width="680px"
    destroy-on-close
    :data-testid="`${testPrefix}-dialog`"
  >
    <el-alert
      v-if="listError"
      :title="listError"
      type="error"
      :closable="false"
      class="alert"
      :data-testid="`${testPrefix}-error`"
    />

    <el-text size="small" type="info" class="note">
      定价权 = 定义写权（§68.6）：只有定义创建人（或管理员）能定价。
      同一 ({{ kindLabel }}, 货币物品) **唯一**——改价即覆盖，**没有历史版本**；下架 = status = DISABLED，
      价格行**不物理删除**，随时可以再上架。
    </el-text>

    <el-form label-width="96px" class="form">
      <el-form-item label="计价货币" required>
        <el-select
          v-model="form.currencyItemId"
          filterable
          :loading="loading"
          placeholder="选择货币物品（is_currency = 1 的启用物品）"
          class="w-full"
          :data-testid="`${testPrefix}-currency-select`"
        >
          <el-option
            v-for="c in currencies"
            :key="c.itemId"
            :label="currencyOptionLabel(c)"
            :value="c.itemId"
          />
        </el-select>
        <el-text v-if="currencies.length === 0 && !loading" size="small" type="warning" class="tip">
          没有可用的货币物品：先让管理员 / 店家在「物品定义」里建一个 is_currency = 1 的启用物品
        </el-text>
      </el-form-item>

      <el-form-item label="单价" required>
        <el-input-number
          v-model="form.price"
          :min="1"
          :max="999999"
          :step="1"
          :precision="0"
          placeholder="1..999999"
          :data-testid="`${testPrefix}-price-input`"
        />
        <el-button
          type="primary"
          :loading="saving"
          :disabled="!form.currencyItemId"
          class="save-button"
          :data-testid="`${testPrefix}-save`"
          @click="submitPrice"
        >
          保存定价
        </el-button>
      </el-form-item>
    </el-form>

    <el-alert
      v-if="submitError"
      :title="submitError"
      type="error"
      :closable="false"
      class="alert"
      :data-testid="`${testPrefix}-submit-error`"
    />

    <el-table v-loading="loading" :data="rowViews" border size="small" :data-testid="`${testPrefix}-table`">
      <el-table-column label="计价货币" min-width="150">
        <template #default="{ row }">
          <span :data-testid="`${testPrefix}-row-currency`">{{ row.currencyLabel }}</span>
        </template>
      </el-table-column>
      <el-table-column label="单价" width="120">
        <template #default="{ row }">
          <span :data-testid="`${testPrefix}-row-price`">{{ numText(row.price) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag size="small" :type="row.statusTag" :data-testid="`${testPrefix}-row-status`">
            {{ row.statusLabel }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="更新时间" width="180">
        <template #default="{ row }">{{ row.updatedAtLabel }}</template>
      </el-table-column>
      <el-table-column label="操作" width="150" fixed="right">
        <template #default="{ row }">
          <el-button
            link
            type="primary"
            :data-testid="`${testPrefix}-row-edit`"
            @click="pickForEdit(row)"
          >
            改价
          </el-button>
          <el-button
            v-if="row.isEnabled"
            link
            type="danger"
            :loading="actingCurrencyId === row.currencyItemId"
            :data-testid="`${testPrefix}-disable`"
            @click="togglePriceStatus(row)"
          >
            下架
          </el-button>
          <el-button
            v-else
            link
            type="success"
            :loading="actingCurrencyId === row.currencyItemId"
            :data-testid="`${testPrefix}-enable`"
            @click="togglePriceStatus(row)"
          >
            上架
          </el-button>
        </template>
      </el-table-column>

      <template #empty>
        <el-empty description="还没有价格行：选货币 + 填单价后点「保存定价」" />
      </template>
    </el-table>

    <el-text size="small" type="info" class="note">
      商城只显示**启用**的价格行，且同一 ({{ kindLabel }}, 货币) 取**本组最低单价**、**无价不出现**（§68.7）——
      所以一条价都没定的{{ kindLabel }}在玩家商城里根本不会出现。
    </el-text>

    <template #footer>
      <el-button @click="visible = false">关闭</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.alert {
  margin-bottom: 12px;
}
.note {
  display: block;
  margin-bottom: 12px;
}
.form {
  margin-top: 4px;
}
.w-full {
  width: 100%;
}
.tip {
  margin-left: 10px;
}
.save-button {
  margin-left: 12px;
}
</style>
