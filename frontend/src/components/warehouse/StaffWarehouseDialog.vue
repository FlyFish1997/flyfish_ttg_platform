<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { itemApi, warehouseApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import type { ItemView, WarehouseSummaryView } from '../../api/types'

/**
 * 店家 / 管理员 · 玩家仓库操作弹窗（`docs/接口契约.md` **§31.3 / §31.4 / §31.8**，批次 24 · D34）。
 *
 * 两个入口共用一个组件（只传 `userId` + `who`）：
 * - 管理员：「账号管理」每行（`AdminShopView.vue`）——**管理员不受组限制**；
 * - 店家：「战役成员」每行（`CampaignDetailView.vue`）——后端限**本组**玩家（跨组 `40925`、组停用 `40902`）。
 *
 * 只做契约 §31.4 的三件事，前端不自己造口径：
 * 1. 读摘要 `GET /api/warehouse/{userId}`（`{userId, capacity, usedVolume}`，**不含明细**）；
 * 2. 调容量 `PUT .../capacity`：整数 `0 ≤ capacity ≤ 999`（否则 `40000`）、**低于已占** `40926`；
 * 3. 发放 `POST .../items`：`{itemId, quantity}`，不可堆叠 `quantity` 必须为 1、体积超容量 `40017`。
 *
 * 响应都是摘要，所以每次成功后直接拿响应当新摘要（不重读一次）。
 * 错误一律显示后端 `message` + 错误码 + 这一码该怎么办。
 */

const props = defineProps<{
  modelValue: boolean
  /** 目标玩家 `user_id`（后端只允许对 PLAYER 操作：不存在 `40400`、不是玩家 `40000`）。 */
  userId: string
  /** 目标玩家的展示名（昵称 / 登录名），只用于标题与确认文案。 */
  who?: string
}>()

const emit = defineEmits<{ 'update:modelValue': [boolean] }>()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

// ---------- 错误文案 ----------

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '参数不合法：容量必须是 0~999 的整数；数量 ≥ 1；不可堆叠物品数量只能为 1；目标是玩家账号'
    case 40017:
      return '发放后仓库体积会超过容量（先调大容量，或别再发）'
    case 40300:
      return '需要店家 / 管理员账号'
    case 40400:
      return '目标玩家不存在（可能刚被处理过），刷新列表再试'
    case 40415:
      return '物品不存在（可能刚被停用），刷新物品后重试'
    case 40902:
      return '调用方或目标玩家所在分组已停用，不能再发放 / 调容量'
    case 40925:
      return '跨组操作被拒：店家只能操作本组玩家（管理员不受组限制）'
    case 40926:
      return '新容量低于当前已占体积（先把物品取走 / 移出，或把容量调到不低于已占）'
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

// ---------- 状态 ----------

const loading = ref(false)
const loadError = ref('')
const summary = ref<WarehouseSummaryView | null>(null)
const enabledItems = ref<ItemView[]>([])

const capacityInput = ref<number>(100)
const capacityError = ref('')
const capacitySubmitting = ref(false)

const grantForm = reactive<{ itemId: string; quantity: number }>({ itemId: '', quantity: 1 })
const grantError = ref('')
const grantSubmitting = ref(false)

const remaining = computed(() => {
  const s = summary.value
  if (!s) {
    return null
  }
  return Math.max(0, s.capacity - s.usedVolume)
})

const selectedGrantItem = computed(() => enabledItems.value.find((it) => it.itemId === grantForm.itemId) ?? null)

/** 不可堆叠物品只能发 1 件（后端 >1 → 40000）。 */
const grantMaxQuantity = computed(() => (selectedGrantItem.value && selectedGrantItem.value.stackable !== 1 ? 1 : 999))

function itemLabel(item: ItemView): string {
  const type = dict.label('ITEM_TYPE', item.itemType) || item.itemType
  const vol = item.volume === null || item.volume === undefined ? '—' : item.volume
  return `${item.itemName}（${type}，单件体积 ${vol}）`
}

function onGrantItemChange(): void {
  grantForm.quantity = Math.min(Math.max(1, Number(grantForm.quantity) || 1), grantMaxQuantity.value)
}

async function load(): Promise<void> {
  loading.value = true
  loadError.value = ''
  try {
    await dict.load()
    summary.value = await warehouseApi.summary(props.userId)
    capacityInput.value = summary.value.capacity
    enabledItems.value = (await itemApi.list()) ?? []
    grantForm.itemId = enabledItems.value[0]?.itemId ?? ''
    grantForm.quantity = 1
  } catch (e) {
    summary.value = null
    enabledItems.value = []
    loadError.value = errText(e)
  } finally {
    loading.value = false
  }
}

watch(
  () => props.modelValue,
  (open) => {
    if (open) {
      capacityError.value = ''
      grantError.value = ''
      void load()
    }
  }
)

// ---------- 调容量 ----------

async function submitCapacity(): Promise<void> {
  capacityError.value = ''
  const capacity = Number(capacityInput.value)
  if (!Number.isInteger(capacity) || capacity < 0 || capacity > 999) {
    capacityError.value = '容量必须是 0~999 的整数（后端同样会拒 40000）'
    return
  }
  capacitySubmitting.value = true
  try {
    summary.value = await warehouseApi.adjustCapacity(props.userId, capacity)
    capacityInput.value = summary.value.capacity
    ElMessage.success(`容量已调整为 ${summary.value.capacity}（已写操作日志）`)
  } catch (e) {
    // 40926 低于已占 / 40000 越界 / 40925 跨组 / 40902 组停用
    capacityError.value = errText(e)
  } finally {
    capacitySubmitting.value = false
  }
}

// ---------- 发放 ----------

async function submitGrant(): Promise<void> {
  grantError.value = ''
  const item = selectedGrantItem.value
  if (!item) {
    grantError.value = '请先选择要发放的物品（只列启用项）'
    return
  }
  const quantity = Number(grantForm.quantity)
  if (!Number.isInteger(quantity) || quantity < 1 || quantity > grantMaxQuantity.value) {
    grantError.value = `数量必须是 1~${grantMaxQuantity.value} 的整数（不可堆叠物品只能发 1 件）`
    return
  }
  grantSubmitting.value = true
  try {
    summary.value = await warehouseApi.grant(props.userId, { itemId: item.itemId, quantity })
    ElMessage.success(`已发放「${item.itemName}」×${quantity} 到玩家仓库`)
  } catch (e) {
    // 40017 体积超容量 / 40415 物品不存在 / 40000 数量非法 / 40925 跨组 / 40902 组停用
    grantError.value = errText(e)
  } finally {
    grantSubmitting.value = false
  }
}
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="`仓库：${who || props.userId}`"
    width="640px"
    data-testid="staff-warehouse-dialog"
  >
    <el-alert v-if="loadError" :title="loadError" type="error" :closable="false" class="alert" />

    <el-skeleton v-if="loading" :rows="4" animated />

    <template v-else-if="summary">
      <el-descriptions :column="3" border data-testid="staff-warehouse-summary">
        <el-descriptions-item label="容量">
          <b data-testid="staff-warehouse-capacity">{{ numText(summary.capacity) }}</b>
        </el-descriptions-item>
        <el-descriptions-item label="已占体积">
          <b data-testid="staff-warehouse-used">{{ numText(summary.usedVolume) }}</b>
        </el-descriptions-item>
        <el-descriptions-item label="剩余容量">
          <b data-testid="staff-warehouse-remaining">{{ numText(remaining) }}</b>
        </el-descriptions-item>
      </el-descriptions>
      <el-text size="small" type="info" class="note" data-testid="staff-warehouse-target-id">
        目标玩家 user_id：{{ summary.userId }}（后端只允许对玩家账号操作）
      </el-text>

      <!-- 调容量 -->
      <el-divider content-position="left">调整容量</el-divider>
      <div class="row">
        <el-input-number
          v-model="capacityInput"
          :min="0"
          :max="999"
          :step="1"
          :precision="0"
          data-testid="staff-warehouse-capacity-input"
        />
        <el-button
          type="primary"
          :loading="capacitySubmitting"
          data-testid="staff-warehouse-capacity-submit"
          @click="submitCapacity"
        >
          保存容量
        </el-button>
        <el-text size="small" type="info" class="tip">0~999 的整数；不得低于已占体积（否则 40926）</el-text>
      </div>
      <el-alert
        v-if="capacityError"
        :title="capacityError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="staff-warehouse-capacity-error"
      />

      <!-- 发放 -->
      <el-divider content-position="left">发放物品到仓库</el-divider>
      <el-form label-width="72px" class="form">
        <el-form-item label="物品" required>
          <el-select
            v-model="grantForm.itemId"
            filterable
            placeholder="选择物品（只列启用项）"
            class="w-full"
            data-testid="staff-warehouse-grant-item-select"
            @change="onGrantItemChange"
          >
            <el-option v-for="it in enabledItems" :key="it.itemId" :label="itemLabel(it)" :value="it.itemId" />
          </el-select>
        </el-form-item>
        <el-form-item label="数量" required>
          <el-input-number
            v-model="grantForm.quantity"
            :min="1"
            :max="grantMaxQuantity"
            :step="1"
            :precision="0"
            data-testid="staff-warehouse-grant-qty"
          />
          <el-text size="small" type="info" class="qty-tip">
            不可堆叠物品只能发 1 件；发放后体积超容量会回 40017
          </el-text>
        </el-form-item>
      </el-form>
      <el-button type="primary" :loading="grantSubmitting" data-testid="staff-warehouse-grant-submit" @click="submitGrant">
        发放
      </el-button>
      <el-alert
        v-if="grantError"
        :title="grantError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="staff-warehouse-grant-error"
      />

      <el-text size="small" type="info" class="note">
        已占体积 = Σ(物品体积 × 数量)，只算持有中的行；发放与搬运**不写操作日志**，只有容量调整写
        （`WAREHOUSE_CAPACITY_ADJUST`）。跨组发放 / 调容量会被后端拒 40925（管理员不受组限制）。
      </el-text>
    </template>

    <template #footer>
      <el-button :loading="loading" data-testid="staff-warehouse-refresh" @click="load">刷新</el-button>
      <el-button @click="visible = false">关闭</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.alert {
  margin: 8px 0;
}
.note {
  display: block;
  margin-top: 8px;
}
.row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.tip {
  margin-left: 4px;
}
.form {
  margin-top: 8px;
}
.w-full {
  width: 100%;
}
.qty-tip {
  margin-left: 8px;
}
</style>
