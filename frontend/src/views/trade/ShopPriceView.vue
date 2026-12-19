<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { adminApi, itemApi, shopApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { auth } from '../../stores/auth'
import { dict } from '../../stores/dict'
import PriceEditDialog from '../../components/trade/PriceEditDialog.vue'
import CopyableIdText from '../../components/common/CopyableIdText.vue'
import ListPagination from '../../components/common/ListPagination.vue'
import { useClientPagination } from '../../composables/useClientPagination'
import type { ItemView, ShopPriceRowView, UserProfile } from '../../api/types'

/**
 * 店家 / 管理员 · 价格表（`docs/接口契约.md` **§32.3 / §32.4 / §32.8**）。
 *
 * 口径（照后端，前端不自己造）：
 * 1. **店家**只能维护**自己**的价（`shopId` = 登录账号的 `user_id`）；改别人的店 → `40302`；
 * 2. **管理员**可维护**任意 SHOP 账号**的价——所以页面上给他一个「选择店家」下拉
 *    （数据 = `GET /api/admin/users?userType=SHOP`，只列 SHOP；目标非 SHOP 后端回 `40000`）；
 * 3. 价格行按 `(shop_id, item_id, currency_item_id)` **唯一**；`PUT` 是 **upsert**，改价即覆盖、**无删除**；
 * 4. 前端只做同一套的「点不出必然失败」：单价整数 1~999999、物品启用、货币必须 `is_currency = 1`。
 *
 * 路由：`/shop-prices`，`meta.shopOnly`（SHOP 与 ADMIN 都能进；玩家敲 URL 会被挡回自己首页）。
 * 菜单：店家侧「价格表」。
 */

const isAdmin = computed(() => auth.isAdmin.value)

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '参数不合法：单价 1~999999；物品必须启用；货币必须是货币物品；目标必须是 SHOP 账号'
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

function fmt(v: string | null | undefined): string {
  return v ? new Date(v).toLocaleString() : '—'
}

function isCurrencyOf(it: { isCurrency?: number | null; itemType?: string | null }): boolean {
  if (it.isCurrency !== undefined && it.isCurrency !== null) {
    return it.isCurrency === 1
  }
  return it.itemType === 'CURRENCY'
}

// ---------- 店家上下文（管理员可切换）----------

const shops = ref<UserProfile[]>([])
const shopsLoading = ref(false)
const shopsError = ref('')
const shopId = ref('')

async function loadShops(): Promise<void> {
  shopsError.value = ''
  if (!isAdmin.value) {
    // 店家：固定自己（shopId = 自己的 user_id；后端按令牌判「是不是自己的店」）
    shopId.value = auth.state.user?.userId ?? ''
    return
  }
  shopsLoading.value = true
  try {
    shops.value = (await adminApi.listUsers({ userType: 'SHOP' })) ?? []
    if (!shopId.value || !shops.value.some((s) => s.userId === shopId.value)) {
      shopId.value = shops.value[0]?.userId ?? ''
    }
  } catch (e) {
    shops.value = []
    shopId.value = ''
    shopsError.value = errText(e)
  } finally {
    shopsLoading.value = false
  }
}

// ---------- 价格行 ----------

const rows = ref<ShopPriceRowView[]>([])
const loading = ref(false)
const errorText = ref('')
const { currentPage, pageSize, total, pagedRows, resetPage } = useClientPagination(rows)

async function loadPrices(): Promise<void> {
  if (!shopId.value) {
    rows.value = []
    return
  }
  loading.value = true
  errorText.value = ''
  try {
    await dict.load()
    rows.value = (await shopApi.pricesOf(shopId.value)) ?? []
  } catch (e) {
    rows.value = []
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

watch(shopId, () => {
  resetPage()
  void loadPrices()
})

// ---------- 可选物品 / 货币 ----------

const items = ref<ItemView[]>([])
const itemsError = ref('')

const currencies = computed(() => items.value.filter(isCurrencyOf))

async function loadItems(): Promise<void> {
  itemsError.value = ''
  try {
    // GET /api/items 默认只返回启用项：正好是「可定价」的候选
    items.value = (await itemApi.list()) ?? []
  } catch (e) {
    items.value = []
    itemsError.value = errText(e)
  }
}

// ---------- 编辑 ----------

const editVisible = ref(false)
const editing = ref<ShopPriceRowView | null>(null)

async function openCreate(): Promise<void> {
  if (!shopId.value && !isAdmin.value) {
    // 店家：shopId 恒等于自己的 user_id（挂载时可能还没同步到，这里兜底一次）
    shopId.value = auth.state.user?.userId ?? ''
  }
  if (!shopId.value) {
    ElMessage.warning(isAdmin.value ? '请先在上方选择一个 SHOP 账号' : '没拿到当前店家账号，刷新后再试')
    return
  }
  // 物品 / 货币候选是页面挂载时异步拉的；用户点得快时可能还没回来——这里补一次再判，
  // 避免「明明有物品却被提示没有」的竞态。
  if (items.value.length === 0) {
    await loadItems()
  }
  if (items.value.length === 0) {
    ElMessage.warning(itemsError.value || '没有启用中的物品可定价：先让管理员建物品')
    return
  }
  if (currencies.value.length === 0) {
    ElMessage.warning('没有货币物品可作计价货币：先让管理员建物品并置 isCurrency = 1')
    return
  }
  editing.value = null
  editVisible.value = true
}

function openEdit(row: ShopPriceRowView): void {
  editing.value = row
  editVisible.value = true
}

function onSaved(_row: ShopPriceRowView): void {
  void _row
  void loadPrices()
}

onMounted(async () => {
  await dict.load()
  await loadShops()
  await loadItems()
  if (shopId.value) {
    await loadPrices()
  } else {
    rows.value = []
  }
})
</script>

<template>
  <div class="page" data-testid="shop-price-page">
    <el-card>
      <template #header>
        <div class="head">
          <span class="title">价格表</span>
          <div class="actions">
            <el-button :loading="shopsLoading" data-testid="shop-price-refresh" @click="loadPrices">刷新价格</el-button>
            <el-button type="primary" data-testid="shop-price-add-button" @click="openCreate">新增 / 改价</el-button>
          </div>
        </div>
      </template>

      <el-alert
        v-if="shopsError || itemsError"
        :title="shopsError || itemsError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="shop-price-context-error"
      />

      <!-- 管理员：切换店家（只列 SHOP 账号）；店家：固定自己 -->
      <el-form label-width="96px" class="shop-row">
        <el-form-item label="归属店家">
          <template v-if="isAdmin">
            <el-select
              v-model="shopId"
              filterable
              :loading="shopsLoading"
              placeholder="选择一个 SHOP 账号"
              class="shop-select"
              data-testid="shop-price-shop-select"
            >
              <el-option
                v-for="s in shops"
                :key="s.userId"
                :label="`${s.nickname ?? s.loginName}（${s.loginName}）`"
                :value="s.userId"
              />
            </el-select>
            <el-text size="small" type="info" class="tip">
              管理员可维护任意 SHOP 账号的价格（目标非 SHOP 后端回 40000）
            </el-text>
          </template>
          <template v-else>
            <el-text data-testid="shop-price-shop-fixed">
              {{ auth.state.user?.nickname ?? auth.state.user?.loginName }}（自己）
            </el-text>
            <CopyableIdText
              v-if="shopId"
              :value="shopId"
              testid="shop-price-shop-id"
              name="店家ID"
              class="tip"
            />
          </template>
        </el-form-item>
      </el-form>

      <el-alert
        v-if="errorText"
        :title="errorText"
        type="error"
        :closable="false"
        class="alert"
        data-testid="shop-price-error"
      />

      <el-alert
        v-if="isAdmin && !shopsLoading && shops.length === 0"
        type="warning"
        :closable="false"
        title="系统里还没有店家（SHOP）账号：先由管理员在「账号管理」建一个"
        class="alert"
      />

      <el-text size="small" type="info" class="note">
        价格行按 (店家, 物品, 货币物品) **唯一**；`PUT` 是 upsert——改价即覆盖，**没有删除、没有历史版本**。
        买家按**本组最低价**成交；出售回收价 = floor(最低价 × 50%)。物品 / 货币必须启用，货币必须 `isCurrency = 1`。
      </el-text>

      <el-table v-loading="loading" :data="pagedRows" border class="table" data-testid="shop-price-table">
        <el-table-column label="物品" min-width="180">
          <template #default="{ row }">
            <span data-testid="shop-price-row-item">{{ row.itemName ?? row.itemId }}</span>
          </template>
        </el-table-column>
        <el-table-column label="计价货币" min-width="150">
          <template #default="{ row }">
            <span data-testid="shop-price-row-currency">{{ row.currencyName ?? row.currencyItemId }}</span>
          </template>
        </el-table-column>
        <el-table-column label="单价" width="140">
          <template #default="{ row }">
            <span data-testid="shop-price-row-price">{{ row.price }}</span>
          </template>
        </el-table-column>
        <el-table-column label="更新时间" width="190">
          <template #default="{ row }">{{ fmt(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="110" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" data-testid="shop-price-edit" @click="openEdit(row)">改价</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="还没有价格行：点右上角「新增 / 改价」给物品 × 货币定价" />
        </template>
      </el-table>

      <ListPagination
        v-model:current-page="currentPage"
        v-model:page-size="pageSize"
        :total="total"
        testid="shop-price-pagination"
        @size-change="resetPage"
      />

      <el-text v-if="!loading && rows.length > 0" size="small" type="info" class="note">
        共 {{ rows.length }} 条价格行。价格改动立即对玩家商店生效（同一 (物品, 货币) 由多个店家定价时取最低）。
      </el-text>
    </el-card>

    <PriceEditDialog
      v-model="editVisible"
      :shop-id="shopId"
      :items="items"
      :currencies="currencies"
      :editing="editing"
      @saved="onSaved"
    />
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
.shop-row {
  margin-bottom: 8px;
}
.shop-select {
  width: 320px;
}
.tip {
  margin-left: 10px;
}
.table {
  width: 100%;
}
</style>
