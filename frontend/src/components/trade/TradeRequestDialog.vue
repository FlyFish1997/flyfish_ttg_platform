<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { itemApi, playerApi, tradeApi, warehouseApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import type { ItemView, PlayerBriefView, TradeView, WarehouseItemView } from '../../api/types'

/**
 * 发起玩家间交易（P2P）弹窗（`docs/接口契约.md` **§32.4 / §32.5 / §32.8**，批次 25 · D41）。
 *
 * 一次交易 = 一个对方 + 两组物品行：
 * - **我给（give）**：从**我的仓库**里选（这里拿得到真实持有量，选完能提示上限）；
 * - **我收（receive）**：对方要给我的物品——前端读不到对方仓库，所以候选是**启用的物品定义**
 *   （后端在发起 / 确认时按对方仓库做硬校验，前端不猜对方有什么）。
 *
 * 口径（全部照后端，发起是**软校验**、确认时还会再硬校验一次）：
 * 1. `give` / `receive` **可一侧为空（纯赠予）**，两侧都空 → `40000`；
 * 2. 对方必须是 PLAYER（不存在 / 非玩家 `40400` / `40000`）、**不能是自己**（`40929`）、**限同组**（`40925`）；
 * 3. 明细合法：同侧同一物品只出现一次、`quantity ≥ 1`、物品启用（`40415` / `40000`）；
 * 4. 发起人仓库持有 `give` 数量不足 → `40928`；对方接收后体积超其仓库容量 → `40017`；
 * 5. **发起时不预扣任何物品**，等对方确认。
 */

const props = defineProps<{ modelValue: boolean }>()

const emit = defineEmits<{
  'update:modelValue': [boolean]
  /** 发起成功（状态 PENDING）：页面据此刷新 outgoing 列表。 */
  created: [TradeView]
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '明细不合法（两侧都空 / 同侧同一物品重复 / 数量非法 / 物品未启用）或对方不是玩家'
    case 40017:
      return '对方接收这些物品后会超过对方仓库容量（商品体积 × 数量）'
    case 40300:
      return '只有玩家能发起交易'
    case 40400:
      return '对方账号不存在（或不是玩家）'
    case 40415:
      return '物品不存在（可能刚被停用）'
    case 40925:
      return '跨组交易被拒：只能和同组玩家交易'
    case 40928:
      return '我的仓库里 give 的物品数量不足'
    case 40929:
      return '不能和自己交易'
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

// ---------- 玩家选择（远程搜索：GET /api/players?keyword=，keyword ≥ 2 字、最多 20 条）----------

const peerOptions = ref<PlayerBriefView[]>([])
const peerSearching = ref(false)
const peerError = ref('')

const peerUserId = ref('')

const selectedPeer = computed(() => peerOptions.value.find((p) => p.userId === peerUserId.value) ?? null)

async function searchPeers(keyword: string): Promise<void> {
  peerError.value = ''
  const word = (keyword ?? '').trim()
  if (word.length < 2) {
    peerOptions.value = []
    return
  }
  peerSearching.value = true
  try {
    peerOptions.value = (await playerApi.search(word)) ?? []
  } catch (e) {
    peerOptions.value = []
    peerError.value = errText(e)
  } finally {
    peerSearching.value = false
  }
}

function peerLabel(p: PlayerBriefView): string {
  return `${p.nickname ?? p.loginName}（${p.loginName}）`
}

// ---------- 两组物品行 ----------

interface RowForm {
  itemId: string
  quantity: number
}

const giveRows = reactive<RowForm[]>([])
const receiveRows = reactive<RowForm[]>([])

/** 我的仓库行（give 的候选 + 持有上限提示）。 */
const myWarehouseRows = ref<WarehouseItemView[]>([])
/** 启用物品定义（receive 的候选：前端读不到对方仓库，只能按定义选）。 */
const enabledItems = ref<ItemView[]>([])
const loadingRefs = ref(false)
const refsError = ref('')

/** 是否货币物品：优先读后端 `isCurrency` 列，拿不到回退 `itemType = CURRENCY`（校验 47 保证两者一致）。 */
function isCurrencyOf(it: { isCurrency?: number | null; itemType?: string | null }): boolean {
  if (it.isCurrency !== undefined && it.isCurrency !== null) {
    return it.isCurrency === 1
  }
  return it.itemType === 'CURRENCY'
}

function itemTypeLabel(it: { itemType?: string | null }): string {
  return it.itemType ? dict.label('ITEM_TYPE', it.itemType) || it.itemType : '—'
}

/** give 行的持有上限（按 itemId 汇总仓库行数量）。 */
function heldQuantity(itemId: string): number {
  return myWarehouseRows.value
    .filter((r) => r.itemId === itemId)
    .reduce((sum, r) => sum + (r.quantity ?? 0), 0)
}

function giveMaxQuantity(itemId: string): number {
  return Math.max(1, heldQuantity(itemId))
}

function addGiveRow(): void {
  giveRows.push({ itemId: '', quantity: 1 })
}

function addReceiveRow(): void {
  receiveRows.push({ itemId: '', quantity: 1 })
}

function removeGiveRow(index: number): void {
  giveRows.splice(index, 1)
}

function removeReceiveRow(index: number): void {
  receiveRows.splice(index, 1)
}

function onGiveItemChange(row: RowForm): void {
  row.quantity = Math.min(Math.max(1, Number(row.quantity) || 1), giveMaxQuantity(row.itemId))
}

const submitting = ref(false)
const errorText = ref('')

async function loadRefs(): Promise<void> {
  loadingRefs.value = true
  refsError.value = ''
  try {
    await dict.load()
    const [warehouse, items] = await Promise.all([warehouseApi.mine(), itemApi.list()])
    myWarehouseRows.value = warehouse?.items ?? []
    enabledItems.value = items ?? []
  } catch (e) {
    myWarehouseRows.value = []
    enabledItems.value = []
    refsError.value = errText(e)
  } finally {
    loadingRefs.value = false
  }
}

watch(
  () => props.modelValue,
  (open) => {
    if (!open) {
      return
    }
    errorText.value = ''
    peerError.value = ''
    peerUserId.value = ''
    peerOptions.value = []
    giveRows.splice(0, giveRows.length)
    receiveRows.splice(0, receiveRows.length)
    void loadRefs()
  }
)

function validate(): string {
  if (!peerUserId.value) {
    return '请先选择交易对方（同组玩家，输入至少 2 个字搜索）'
  }
  if (giveRows.length === 0 && receiveRows.length === 0) {
    return '交易至少要有一行物品（我给的或我收的）；纯赠予可以只留一侧'
  }
  const checkRows = (rows: RowForm[], side: string): string => {
    const seen = new Set<string>()
    for (const [index, row] of rows.entries()) {
      if (!row.itemId) {
        return `${side} 第 ${index + 1} 行没选物品`
      }
      if (seen.has(row.itemId)) {
        return `${side} 同一物品只能出现一次（第 ${index + 1} 行重复）`
      }
      seen.add(row.itemId)
      const quantity = Number(row.quantity)
      if (!Number.isInteger(quantity) || quantity < 1) {
        return `${side} 第 ${index + 1} 行数量必须是 ≥ 1 的整数`
      }
      if (side === '我给' && quantity > heldQuantity(row.itemId)) {
        return `「我给」第 ${index + 1} 行数量超过仓库持有数量（持有 ${heldQuantity(row.itemId)}）`
      }
    }
    return ''
  }
  return checkRows(giveRows, '我给') || checkRows(receiveRows, '我收')
}

async function submit(): Promise<void> {
  errorText.value = ''
  const invalid = validate()
  if (invalid !== '') {
    errorText.value = invalid
    return
  }
  submitting.value = true
  try {
    const trade = await tradeApi.createRequest({
      counterpartyUserId: peerUserId.value,
      give: giveRows.map((r) => ({ itemId: r.itemId, quantity: Number(r.quantity) })),
      receive: receiveRows.map((r) => ({ itemId: r.itemId, quantity: Number(r.quantity) }))
    })
    ElMessage.success('交易请求已发出（PENDING），等对方确认')
    visible.value = false
    emit('created', trade)
  } catch (e) {
    // 40929 自己 / 40925 跨组 / 40928 我持有的不够 / 40017 对方容量 / 40000 明细非法
    errorText.value = errText(e)
  } finally {
    submitting.value = false
  }
}

/** 物品类型标签颜色（只是展示；不同侧的默认色不同，便于区分）。 */
function sideTag(side: 'give' | 'receive'): TagType {
  return side === 'give' ? 'warning' : 'success'
}
</script>

<template>
  <el-dialog
    v-model="visible"
    title="发起玩家间交易"
    width="760px"
    top="6vh"
    data-testid="trade-request-dialog"
  >
    <el-alert
      v-if="refsError"
      :title="refsError"
      type="error"
      :closable="false"
      class="alert"
      data-testid="trade-request-refs-error"
    />

    <el-form label-width="96px">
      <el-form-item label="交易对方" required>
        <el-select
          v-model="peerUserId"
          filterable
          remote
          clearable
          reserve-keyword
          class="w-full"
          placeholder="输入至少 2 个字搜索同组玩家（登录名 / 昵称）"
          :remote-method="searchPeers"
          :loading="peerSearching"
          data-testid="trade-peer-select"
        >
          <el-option v-for="p in peerOptions" :key="p.userId" :label="peerLabel(p)" :value="p.userId" />
        </el-select>
        <el-text v-if="peerError" size="small" type="danger" class="peer-error">{{ peerError }}</el-text>
        <el-text v-else-if="selectedPeer" size="small" type="info" class="peer-tip">
          对方 user_id：{{ selectedPeer.userId }}
        </el-text>
        <el-text v-else size="small" type="info" class="peer-tip">
          只能与同组玩家交易；不能与自己交易（后端 40925 / 40929）
        </el-text>
      </el-form-item>
    </el-form>

    <!-- 我方给（从我的仓库选） -->
    <el-divider content-position="left">
      <el-tag :type="sideTag('give')" size="small">我给</el-tag>
      <span class="divider-tip">从我的仓库里选（发起时不预扣，确认时才转移）</span>
    </el-divider>
    <div v-for="(row, index) in giveRows" :key="`give-${index}`" class="item-row">
      <el-select
        v-model="row.itemId"
        filterable
        placeholder="选择我仓库里的物品"
        class="item-select"
        data-testid="trade-give-item-select"
        @change="onGiveItemChange(row)"
      >
        <el-option
          v-for="r in myWarehouseRows"
          :key="r.warehouseItemId"
          :label="`${r.itemName ?? '—'}（${itemTypeLabel(r)}，持有 ${heldQuantity(r.itemId)}）`"
          :value="r.itemId"
        />
      </el-select>
      <el-input-number
        v-model="row.quantity"
        :min="1"
        :max="giveMaxQuantity(row.itemId)"
        :step="1"
        :precision="0"
        class="item-qty"
        data-testid="trade-give-qty"
      />
      <el-button link type="danger" data-testid="trade-give-remove" @click="removeGiveRow(index)">删除</el-button>
    </div>
    <el-button size="small" data-testid="trade-give-add" @click="addGiveRow">添加「我给」的物品</el-button>

    <!-- 我方收（对方给我；前端只能按物品定义选） -->
    <el-divider content-position="left">
      <el-tag :type="sideTag('receive')" size="small">我收</el-tag>
      <span class="divider-tip">对方要给我的物品（后端按对方仓库硬校验）</span>
    </el-divider>
    <div v-for="(row, index) in receiveRows" :key="`receive-${index}`" class="item-row">
      <el-select
        v-model="row.itemId"
        filterable
        placeholder="选择我收的物品"
        class="item-select"
        data-testid="trade-receive-item-select"
      >
        <el-option
          v-for="it in enabledItems"
          :key="it.itemId"
          :label="`${it.itemName}（${itemTypeLabel(it)}${isCurrencyOf(it) ? '，货币' : ''}）`"
          :value="it.itemId"
        />
      </el-select>
      <el-input-number
        v-model="row.quantity"
        :min="1"
        :max="9999"
        :step="1"
        :precision="0"
        class="item-qty"
        data-testid="trade-receive-qty"
      />
      <el-button link type="danger" data-testid="trade-receive-remove" @click="removeReceiveRow(index)">删除</el-button>
    </div>
    <el-button size="small" data-testid="trade-receive-add" @click="addReceiveRow">添加「我收」的物品</el-button>

    <el-text size="small" type="info" class="note">
      纯赠予：只填一侧即可。两侧都空、同侧同一物品重复、数量 &lt; 1 都会被后端拒（40000）。
      发起后**不预扣**任何物品；对方确认时才在同一事务里双方各扣各加（发起时软校验、确认时硬校验）。
    </el-text>

    <el-alert
      v-if="errorText"
      :title="errorText"
      type="error"
      :closable="false"
      class="alert"
      data-testid="trade-request-error"
    />

    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button
        type="primary"
        :loading="submitting || loadingRefs"
        data-testid="trade-request-submit"
        @click="submit"
      >
        发起交易
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.alert {
  margin-bottom: 12px;
}
.w-full {
  width: 100%;
}
.peer-tip,
.peer-error {
  display: block;
  margin-top: 4px;
}
.divider-tip {
  margin-left: 8px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.item-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}
.item-select {
  width: 360px;
}
.item-qty {
  width: 120px;
}
.note {
  display: block;
  margin-top: 12px;
}
</style>
