<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { tradeApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import CopyableIdText from '../../components/common/CopyableIdText.vue'
import TradeRequestDialog from '../../components/trade/TradeRequestDialog.vue'
import type { TradeRequestView, TradeView } from '../../api/types'

/**
 * 玩家 · 交易（`docs/接口契约.md` **§32.4 / §32.5 / §32.8**，批次 25 · D41）。
 *
 * 一页三块，全部只读「待确认 / 记录」+ 一个「发起」入口：
 * 1. **收到的待确认**（`GET /api/trade/requests?direction=incoming`）：可确认 / 拒绝；
 * 2. **我发出的待确认**（`direction=outgoing`，只读：本批**无主动取消、无超时**，只能等对方处理）；
 * 3. **我的交易记录**（`GET /api/trades`）：本人参与的所有交易（购买 / 出售 / P2P，含明细，倒序最多 200 条）。
 *
 * 口径（照后端，别在前端另算）：
 * - `direction` **相对发起人**（`OUT` = 发起人给出、`IN` = 发起人收到），页面展示时注明；
 * - P2P：发起时不预扣、确认时才在同一事务里双方各扣各加（发起软校验、确认硬校验）；
 * - 状态机只允许 `PENDING → COMPLETED / REJECTED` 一次；确认 / 拒绝都只有对方能做（`40302`）；
 * - 失败按后端 `message` + 错误码展示（40929 自己 / 40925 跨组 / 40928 数量不足 / 40017 容量 / 40902 状态机）。
 */

const loading = ref(false)
const errorText = ref('')

const incoming = ref<TradeRequestView[]>([])
const outgoing = ref<TradeRequestView[]>([])
const records = ref<TradeView[]>([])

const acting = ref('')

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '明细不合法（两侧都空 / 同侧同一物品重复 / 数量非法 / 未定价）'
    case 40017:
      return '接收后体积会超过某一方仓库容量'
    case 40300:
      return '只有玩家能交易'
    case 40302:
      return '只有交易的对方能确认 / 拒绝'
    case 40400:
      return '对方账号不存在（或不是玩家）'
    case 40902:
      return '状态不允许（已确认 / 已拒绝 / 已完结的交易不能再处理）'
    case 40925:
      return '跨组交易被拒：只能和同组玩家交易'
    case 40928:
      return '交易物品数量不足（仓库持有量不够）'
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

// ---------- 展示口径 ----------

function typeLabel(trade: { tradeType?: string | null }): string {
  return trade.tradeType ? dict.label('TRADE_TYPE', trade.tradeType) || trade.tradeType : '—'
}

function statusLabel(trade: { status?: string | null }): string {
  return trade.status ? dict.label('TRADE_STATUS', trade.status) || trade.status : '—'
}

function statusTag(status: string | null | undefined): 'primary' | 'success' | 'warning' | 'info' | 'danger' {
  switch (status) {
    case 'COMPLETED':
      return 'success'
    case 'REJECTED':
      return 'info'
    case 'PENDING':
      return 'warning'
    default:
      return 'info'
  }
}

/** 明细文本：方向**相对发起人**（`OUT` = 发起人给出、`IN` = 发起人收到）。 */
function detailsText(trade: TradeView): string {
  const details = trade.details ?? []
  if (details.length === 0) {
    return '（无明细）'
  }
  return details
    .map((d) => {
      const dir = d.direction === 'OUT' ? '发起人给出' : '发起人收到'
      return `${dir} ${d.itemName ?? d.itemId}×${d.quantity}`
    })
    .join('；')
}

/**
 * 「对方」= 相对当前调用方：**incoming 时对方是发起人，outgoing 时对方是接收方**
 * （与后端 `initiatorNickname` / `counterpartyNickname` 两个字段的口径一致）。
 */
function peerIdOf(trade: TradeRequestView, direction: 'incoming' | 'outgoing'): string {
  if (direction === 'incoming') {
    return trade.initiatorUserId ?? ''
  }
  return trade.counterpartyUserId ?? ''
}

function peerNameOf(trade: TradeRequestView, direction: 'incoming' | 'outgoing'): string {
  if (direction === 'incoming') {
    return trade.initiatorNickname || trade.initiatorUserId || '—'
  }
  return trade.counterpartyNickname || trade.counterpartyUserId || '—'
}

function recordPeerText(trade: TradeView): string {
  if (trade.tradeType === 'BUY' || trade.tradeType === 'SELL') {
    return '系统'
  }
  return `${trade.initiatorUserId.slice(0, 8)}… ⇄ ${(trade.counterpartyUserId ?? '').slice(0, 8)}…`
}

function fmt(v: string | null | undefined): string {
  return v ? new Date(v).toLocaleString() : '—'
}

const hasAny = computed(
  () => incoming.value.length > 0 || outgoing.value.length > 0 || records.value.length > 0
)

// ---------- 读 ----------

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    await dict.load()
    const [incomingList, outgoingList, recordList] = await Promise.all([
      tradeApi.requests('incoming'),
      tradeApi.requests('outgoing'),
      tradeApi.records()
    ])
    incoming.value = incomingList ?? []
    outgoing.value = outgoingList ?? []
    records.value = recordList ?? []
  } catch (e) {
    incoming.value = []
    outgoing.value = []
    records.value = []
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

// ---------- 确认 / 拒绝 ----------

async function confirmTrade(row: TradeRequestView): Promise<void> {
  try {
    await ElMessageBox.confirm(
      `确认这笔交易吗？确认后双方仓库在同一事务里各扣各加，交易立即完成（没有撤销 / 退款）。\n${detailsText(row)}`,
      '确认交易',
      { type: 'warning', confirmButtonText: '确认交易', cancelButtonText: '取消' }
    )
  } catch {
    return // 用户取消
  }
  acting.value = row.tradeId
  errorText.value = ''
  try {
    await tradeApi.confirm(row.tradeId)
    ElMessage.success('交易已确认（COMPLETED），双方仓库已按明细转移')
    await load()
  } catch (e) {
    // 40902 状态变了 / 40928 数量不足 / 40017 容量不足 / 40302 不是对方
    errorText.value = errText(e)
  } finally {
    acting.value = ''
  }
}

async function rejectTrade(row: TradeRequestView): Promise<void> {
  try {
    await ElMessageBox.confirm(`拒绝这笔交易吗？拒绝后不转移任何物品（状态 REJECTED，不可再改）。`, '拒绝交易', {
      type: 'warning',
      confirmButtonText: '确认拒绝',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  acting.value = row.tradeId
  errorText.value = ''
  try {
    await tradeApi.reject(row.tradeId)
    ElMessage.success('交易已拒绝（REJECTED），没有物品转移')
    await load()
  } catch (e) {
    errorText.value = errText(e)
  } finally {
    acting.value = ''
  }
}

// ---------- 发起 ----------

const createVisible = ref(false)

function onCreate(_trade: TradeView): void {
  void _trade
  void load()
}

onMounted(() => {
  void load()
})
</script>

<template>
  <div class="page" data-testid="trade-page">
    <el-card>
      <template #header>
        <div class="head">
          <span class="title">交易</span>
          <div class="actions">
            <el-button :loading="loading" data-testid="trade-refresh" @click="load">刷新</el-button>
            <el-button type="primary" data-testid="trade-create-button" @click="createVisible = true">
              发起交易
            </el-button>
          </div>
        </div>
      </template>

      <el-alert
        v-if="errorText"
        :title="errorText"
        type="error"
        :closable="false"
        class="alert"
        data-testid="trade-error"
      />

      <el-text size="small" type="info" class="note">
        只与**同组玩家**交易、不能和自己交易；本批**没有主动取消 / 超时**——发起的请求只能等对方确认或拒绝，
        记录只增不改（无退款 / 撤销）。「明细方向」一律**相对发起人**：发起人给出 / 发起人收到。
      </el-text>
    </el-card>

    <!-- 收到的待确认 -->
    <el-card>
      <template #header>
        <span class="sub-title">收到的待确认（incoming，我可以确认 / 拒绝）</span>
      </template>
      <el-table :data="incoming" border class="table" data-testid="trade-incoming-table">
        <el-table-column label="对方（发起人）" min-width="220">
          <template #default="{ row }">
            <div class="name-cell">
              <span data-testid="trade-incoming-peer-name">{{ peerNameOf(row, 'incoming') }}</span>
              <CopyableIdText
                v-if="peerIdOf(row, 'incoming')"
                :value="peerIdOf(row, 'incoming')"
                testid="trade-incoming-peer-id"
                name="对方用户ID"
              />
            </div>
          </template>
        </el-table-column>
        <el-table-column label="交易内容" min-width="260">
          <template #default="{ row }">
            <span data-testid="trade-incoming-details">{{ detailsText(row) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="发起时间" width="180">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="160" fixed="right">
          <template #default="{ row }">
            <el-button
              link
              type="primary"
              :loading="acting === row.tradeId"
              data-testid="trade-confirm"
              @click="confirmTrade(row)"
            >
              确认
            </el-button>
            <el-button
              link
              type="danger"
              :loading="acting === row.tradeId"
              data-testid="trade-reject"
              @click="rejectTrade(row)"
            >
              拒绝
            </el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="没有待我确认的交易" />
        </template>
      </el-table>
    </el-card>

    <!-- 我发出的待确认 -->
    <el-card>
      <template #header>
        <span class="sub-title">我发出的待确认（outgoing，等对方处理；本批不能主动取消）</span>
      </template>
      <el-table :data="outgoing" border class="table" data-testid="trade-outgoing-table">
        <el-table-column label="对方（接收方）" min-width="220">
          <template #default="{ row }">
            <div class="name-cell">
              <span>{{ peerNameOf(row, 'outgoing') }}</span>
              <CopyableIdText
                v-if="peerIdOf(row, 'outgoing')"
                :value="peerIdOf(row, 'outgoing')"
                testid="trade-outgoing-peer-id"
                name="对方用户ID"
              />
            </div>
          </template>
        </el-table-column>
        <el-table-column label="交易内容" min-width="260">
          <template #default="{ row }">{{ detailsText(row) }}</template>
        </el-table-column>
        <el-table-column label="发起时间" width="180">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <template #empty>
          <el-empty description="没有我发出、还在等对方处理的交易" />
        </template>
      </el-table>
    </el-card>

    <!-- 交易记录 -->
    <el-card>
      <template #header>
        <span class="sub-title">我的交易记录（购买 / 出售 / 玩家间，含明细，倒序）</span>
      </template>
      <el-table v-loading="loading" :data="records" border class="table" data-testid="trade-records-table">
        <el-table-column label="类型" width="110">
          <template #default="{ row }">
            <span data-testid="trade-record-type">{{ typeLabel(row) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="120">
          <template #default="{ row }">
            <el-tag :type="statusTag(row.status)" data-testid="trade-record-status">{{ statusLabel(row) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="双方" min-width="200">
          <template #default="{ row }">
            <span data-testid="trade-record-peer">{{ recordPeerText(row) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="明细（相对发起人）" min-width="300">
          <template #default="{ row }">
            <span data-testid="trade-record-details">{{ detailsText(row) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="时间" width="180">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <template #empty>
          <el-empty description="还没有交易记录" />
        </template>
      </el-table>
      <el-text v-if="!loading && !hasAny" size="small" type="info" class="note">
        这里只显示**本人参与**的交易（购买 / 出售 / 玩家间）；查看待确认请在它上面的两块表里看。
      </el-text>
    </el-card>

    <TradeRequestDialog v-model="createVisible" @created="onCreate" />
  </div>
</template>

<style scoped>
.page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.title {
  font-weight: 600;
}
.sub-title {
  font-weight: 600;
}
.actions {
  display: flex;
  align-items: center;
  gap: 8px;
}
.alert {
  margin-bottom: 12px;
}
.note {
  display: block;
  margin-top: 8px;
}
.table {
  width: 100%;
}
.name-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
</style>
