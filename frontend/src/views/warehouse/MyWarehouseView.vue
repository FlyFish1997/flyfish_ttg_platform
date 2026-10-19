<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { warehouseApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import TakeToCharacterDialog from '../../components/warehouse/TakeToCharacterDialog.vue'
import SellDialog from '../../components/trade/SellDialog.vue'
import type { TradeView, WarehouseItemView, WarehouseView } from '../../api/types'

/**
 * 我的仓库（`docs/接口契约.md` **§31.4 / §31.5 / §31.8**，批次 24 · D34）。
 *
 * 口径（照后端，前端只显示 + 做「点不出必然失败的操作」这一层）：
 * 1. **每玩家一个仓库，多张卡共享**；容量默认 100，店家 / 管理员可调 0~999（不得低于已占）；
 * 2. 已占体积 = `Σ(volume × quantity)`，**由后端算**（`usedVolume`）——前端不再算第二份给汇总；
 *    表格里的「小计体积」只是逐行展示用的 `volume × quantity`，与汇总同源同公式；
 * 3. 物品只能「**取出到卡**」：仓库行扣数量 + 角色卡加行（扣源 + 加目标）；取到卡上后仍是散放，
 *    装备要去玩家卡物品面板操作；
 * 4. 玩家卡的「加物品」入口**本批起被后端拒绝**（`40000`），所以本页就是玩家获得卡上物品的正路；
 * 5. **出售**（批次 25 · §32.8 / D41）：每行「出售」→ 弹窗显示回收价（= `floor(本组最低价 × 50%)`），
 *    调用 `POST /api/trade/sell`——物品从仓库扣减、货币进仓库（货币体积 0、不占容量）；
 *    未定价的物品在本组没有价格，弹窗里直接说明「未定价不能卖」（后端回 `40000`）。
 *
 * 入口：左侧菜单「我的仓库」（`audience: 'player'`），路由 `/my-warehouse` 带 `playerOnly`。
 */

const loading = ref(false)
const errorText = ref('')
const data = ref<WarehouseView | null>(null)

function numText(v: number | null | undefined): string {
  return v === null || v === undefined ? '—' : String(v)
}

function hintOf(code: number): string {
  switch (code) {
    case 40300:
      return '需要玩家账号：仓库是「每玩家一个」，店家 / 管理员没有自己的仓库'
    case 40100:
      return '登录已失效，请重新登录'
    case 40400:
      return '仓库不可见（目标不存在）'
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

function typeLabel(row: WarehouseItemView): string {
  return row.itemType ? dict.label('ITEM_TYPE', row.itemType) || row.itemType : '—'
}

function armorPartLabel(row: WarehouseItemView): string {
  return row.armorPart ? dict.label('ARMOR_PART', row.armorPart) || row.armorPart : '—'
}

/** 逐行小计体积 = 单件体积 × 数量（与后端 `usedVolume` 同一公式；只是展示）。 */
function subtotalVolume(row: WarehouseItemView): number {
  return (row.volume ?? 0) * (row.quantity ?? 0)
}

const rows = computed(() => data.value?.items ?? [])
const capacity = computed(() => data.value?.capacity ?? 0)
const usedVolume = computed(() => data.value?.usedVolume ?? 0)
const remaining = computed(() => Math.max(0, capacity.value - usedVolume.value))

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    await dict.load()
    data.value = await warehouseApi.mine()
  } catch (e) {
    data.value = null
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

// ---------- 取出到卡 ----------

const takeVisible = ref(false)
const takeTarget = ref<WarehouseItemView | null>(null)

function openTake(row: WarehouseItemView): void {
  takeTarget.value = row
  takeVisible.value = true
}

function onTaken(): void {
  // 注意：后端返回的是**角色卡**的新视图；仓库这边必须重读（扣源这一半的真值只在仓库接口里）
  ElMessage.success('已取出到卡；卡上物品是散放状态，装备请到「我的角色卡 → 物品」里操作')
  void load()
}

// ---------- 出售（批次 25 · §32.8：物品 → 货币，只动仓库）----------

const sellVisible = ref(false)
const sellTarget = ref<WarehouseItemView | null>(null)

function openSell(row: WarehouseItemView): void {
  sellTarget.value = row
  sellVisible.value = true
}

function onSold(_trade: TradeView): void {
  void _trade
  ElMessage.success('已出售：物品已从仓库扣减、货币已进仓库')
  void load()
}

onMounted(() => {
  void load()
})
</script>

<template>
  <div class="page" data-testid="my-warehouse-page">
    <el-card v-loading="loading">
      <template #header>
        <div class="head">
          <span class="title">我的仓库</span>
          <div class="actions">
            <el-button :loading="loading" data-testid="my-warehouse-refresh" @click="load">刷新</el-button>
          </div>
        </div>
      </template>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" data-testid="my-warehouse-error" />

      <el-descriptions :column="3" border class="summary">
        <el-descriptions-item label="容量">
          <b data-testid="my-warehouse-capacity">{{ numText(capacity) }}</b>
        </el-descriptions-item>
        <el-descriptions-item label="已占体积">
          <b data-testid="my-warehouse-used">{{ numText(usedVolume) }}</b>
        </el-descriptions-item>
        <el-descriptions-item label="剩余容量">
          <b data-testid="my-warehouse-remaining">{{ numText(remaining) }}</b>
        </el-descriptions-item>
      </el-descriptions>

      <el-text size="small" type="info" class="note">
        仓库是**每个玩家一个、多张角色卡共享**。物品由店家 / 管理员发放；要放到角色卡上必须点「取出到卡」——
        玩家卡不能直接加物品（后端会拒 40000）。已占体积 = Σ(物品体积 × 数量)。
      </el-text>

      <el-table v-loading="loading" :data="rows" border class="table" data-testid="my-warehouse-table">
        <el-table-column label="名称" min-width="170">
          <template #default="{ row }">
            <span data-testid="my-warehouse-row-name">{{ row.itemName ?? '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="类型" width="110">
          <template #default="{ row }">
            <span data-testid="my-warehouse-row-type">{{ typeLabel(row) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="部位" width="100">
          <template #default="{ row }">
            <span data-testid="my-warehouse-row-armor-part">{{ armorPartLabel(row) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="数量" width="80">
          <template #default="{ row }">
            <span data-testid="my-warehouse-row-qty">{{ numText(row.quantity) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="单件体积" width="110">
          <template #default="{ row }">{{ numText(row.volume) }}</template>
        </el-table-column>
        <el-table-column label="小计体积" width="110">
          <template #default="{ row }">
            <span data-testid="my-warehouse-row-subtotal">{{ subtotalVolume(row) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="200" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" data-testid="my-warehouse-row-take" @click="openTake(row)">取出到卡</el-button>
            <!-- 批次 25（§32.8 / D41）：出售 = 物品 → 货币，回收价 = floor(本组最低价 × 50%) -->
            <el-button link type="success" data-testid="my-warehouse-row-sell" @click="openSell(row)">出售</el-button>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty description="仓库里还没有物品（等店家 / 管理员发放）" />
        </template>
      </el-table>
    </el-card>

    <!-- 「取出到卡」：从某一行发起 → 物品固定，选自己的角色卡 + 数量 -->
    <TakeToCharacterDialog
      v-model="takeVisible"
      :warehouse-item-id="takeTarget?.warehouseItemId"
      @taken="onTaken"
    />

    <!-- 「出售」：从某一行发起 → 显示回收价（floor(最低价 / 2)），选货币 + 数量 -->
    <SellDialog v-model="sellVisible" :row="sellTarget" @sold="onSold" />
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
.summary {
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
