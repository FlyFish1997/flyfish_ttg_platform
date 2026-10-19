<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { shopApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import BuyDialog from '../../components/trade/BuyDialog.vue'
import type { ShopItemView, TradeView } from '../../api/types'

/**
 * 玩家 · 商店（`docs/接口契约.md` **§32.4 / §32.5 / §32.8**，批次 25 · D41）。
 *
 * 一页两件事：列出**本组可买**的物品与各货币**最低价**、点「购买」打开购买弹窗。
 *
 * 口径（照后端，前端只显示 + 做「点不出必然失败的操作」这一层）：
 * 1. 列表 = `GET /api/shop/prices`：**只含启用物品 / 启用货币、无价不出现**——所以「未定价」
 *    在这页的表现是「这件物品不在列表里」，不是显示 0 元；
 * 2. 同一 `(物品, 货币)` 取**本组最低价**（本组内状态正常的店家、组启用的店家）——后端已算好，
 *    前端不再比价；
 * 3. 购买**只动仓库**：付款从本人仓库扣货币、商品进本人仓库（角色卡不参与）；
 * 4. 菜单入口：玩家左侧「商店」；非玩家调用 `GET /api/shop/prices` 会 `40300`（路由 `playerOnly` 先挡一道）。
 */

const loading = ref(false)
const errorText = ref('')
const rows = ref<ShopItemView[]>([])

function hintOf(code: number): string {
  switch (code) {
    case 40300:
      return '只有玩家能逛商店 / 买卖（店家没有仓库）'
    case 40100:
      return '登录已失效，请重新登录'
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

function typeLabel(row: ShopItemView): string {
  return row.itemType ? dict.label('ITEM_TYPE', row.itemType) || row.itemType : '—'
}

/** 「金币 100 / 银币 90」这种一行文本：多个货币价都摆出来，买的时候再选。 */
function priceText(row: ShopItemView): string {
  const prices = row.prices ?? []
  if (prices.length === 0) {
    return '—'
  }
  return prices.map((p) => `${p.currencyName ?? p.currencyItemId} ${p.unitPrice}`).join(' / ')
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    await dict.load()
    rows.value = (await shopApi.prices()) ?? []
  } catch (e) {
    rows.value = []
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

// ---------- 购买 ----------

const buyVisible = ref(false)
const buyTarget = ref<ShopItemView | null>(null)

function openBuy(row: ShopItemView): void {
  if (!row.prices || row.prices.length === 0) {
    // 理论上不会出现（无价不出现），防御一下：不让打开一个必然失败的弹窗
    ElMessage.warning('这件物品没有可用价格（未定价），暂时不能购买')
    return
  }
  buyTarget.value = row
  buyVisible.value = true
}

function onBought(_trade: TradeView): void {
  void _trade
  // 购买成功改变了本人仓库（扣货币 / 入商品），商店价不变；仍重读一次，保持与服务端同源
  void load()
}

onMounted(() => {
  void load()
})
</script>

<template>
  <div class="page" data-testid="shop-page">
    <el-card v-loading="loading">
      <template #header>
        <div class="head">
          <span class="title">商店</span>
          <div class="actions">
            <el-button :loading="loading" data-testid="shop-refresh" @click="load">刷新</el-button>
          </div>
        </div>
      </template>

      <el-alert
        v-if="errorText"
        :title="errorText"
        type="error"
        :closable="false"
        class="alert"
        data-testid="shop-error"
      />

      <el-text size="small" type="info" class="note">
        只列**本组可买**（本组店家已定价）的物品；价格是**本组最低价**，同一物品可能有多条货币价。
        购买**只动仓库**：付款从我的仓库扣货币、商品进我的仓库。未定价的物品不会出现在这里。
      </el-text>

      <el-table v-loading="loading" :data="rows" border class="table" data-testid="shop-table">
        <el-table-column label="物品" min-width="180">
          <template #default="{ row }">
            <span data-testid="shop-row-name">{{ row.itemName ?? '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="类型" width="110">
          <template #default="{ row }">
            <span data-testid="shop-row-type">{{ typeLabel(row) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="体积（每件）" width="120">
          <template #default="{ row }">{{ numText(row.volume) }}</template>
        </el-table-column>
        <el-table-column label="可堆叠" width="110">
          <template #default="{ row }">{{ row.stackable === 1 ? '可堆叠' : '不可堆叠' }}</template>
        </el-table-column>
        <el-table-column label="货币最低价" min-width="220">
          <template #default="{ row }">
            <span data-testid="shop-row-price">{{ priceText(row) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="120" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" data-testid="shop-buy-button" @click="openBuy(row)">购买</el-button>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty description="本组还没有可买的物品（等店家在「价格表」定价）" />
        </template>
      </el-table>
    </el-card>

    <BuyDialog v-model="buyVisible" :item="buyTarget" @bought="onBought" />
  </div>
</template>

<style scoped>
.page {
  display: flex;
  flex-direction: column;
  gap: 12px;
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
  margin-bottom: 12px;
}
.table {
  width: 100%;
}
</style>
