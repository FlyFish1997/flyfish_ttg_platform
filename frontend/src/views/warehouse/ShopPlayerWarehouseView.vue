<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { shopPlayerApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { auth } from '../../stores/auth'
import CopyableIdText from '../../components/common/CopyableIdText.vue'
import StaffWarehouseDialog from '../../components/warehouse/StaffWarehouseDialog.vue'
import type { PlayerBriefView } from '../../api/types'

/**
 * 店家侧 · 玩家仓库（`docs/接口契约.md` **§53.4 / §53.5**，批次 48）。
 *
 * 为什么有这一页：店家管「本组玩家仓库」的后端能力批次 24 就有（`WarehouseController` 全是
 * `SHOP_OR_ADMIN` + 组闸），但前端**唯一入口**是「战役详情 → 成员行 → 仓库」——不在本战役里的
 * 同组玩家就找不到。本页列出**本组全部玩家**，行上给同一个「仓库」弹窗（复用 `StaffWarehouseDialog`）。
 *
 * 四条口径照抄契约，别在前端另算：
 * 1. 名单只来自 `GET /api/shop/players`（§53.4）：管理员 → 全部 `PLAYER`；店家 → **同组** `PLAYER`；
 *    未分组的店家 → 只有未分组的 `PLAYER`（后端已按此收窄，前端**不做**二次过滤）；
 * 2. 排序由后端定（`created_at` 倒序 + `user_id` 升序）；**不分页、不收关键字**——所以搜索框是
 *    **纯客户端过滤**（按昵称 / 登录名，不发请求，§53.5）；
 * 3. 调容量 / 发放仍走既有 `PUT /api/warehouse/{userId}/capacity` 与 `POST /api/warehouse/{userId}/items`
 *    （组闸不变：跨组 `40925`、组停用 `40902`、不是玩家 `40000`）——全部封在 `StaffWarehouseDialog` 里；
 * 4. 「战役详情 → 成员行 → 仓库」入口**保留**（§53.5 最后一行），本页只是多一个入口，不替换它。
 *
 * 入口：左侧菜单「玩家仓库」（`audience: 'shop'`），路由 `/player-warehouses` 带 `shopOnly`。
 */

const isShop = computed(() => auth.isShop.value)

// ---------- 错误文案（与 AdminShopView / StaffWarehouseDialog 同一套写法：后端 message 已是人话，这里只补「这一码该怎么办」）----------

function hintOf(code: number): string {
  switch (code) {
    case 40300:
      return '需要店家 / 管理员账号（玩家不能看本组玩家名单）'
    case 40902:
      return '调用方或目标玩家所在分组已停用，不能再调容量 / 发放'
    case 40925:
      return '跨组操作被拒：店家只能操作本组玩家（管理员不受组限制）'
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

// ---------- 名单 ----------

const rows = ref<PlayerBriefView[]>([])
const loading = ref(false)
const listError = ref('')

/**
 * 客户端过滤（§53.5）：按**昵称 / 登录名**包含匹配（大小写不敏感、首尾空格忽略）。
 * 刻意不按 `userId` 搜——`userId` 是 32 位主键，粘贴全串的场合直接用行上那个可复制 ID。
 */
const keyword = ref('')

const filteredRows = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (kw === '') {
    return rows.value
  }
  return rows.value.filter((p) => {
    const nickname = (p.nickname ?? '').toLowerCase()
    const loginName = (p.loginName ?? '').toLowerCase()
    return nickname.includes(kw) || loginName.includes(kw)
  })
})

async function load(): Promise<void> {
  if (!isShop.value) {
    // 玩家不白跑一次必然 40300 的请求（路由守卫本来就会先挡下）
    rows.value = []
    return
  }
  loading.value = true
  listError.value = ''
  try {
    rows.value = (await shopPlayerApi.list()) ?? []
  } catch (e) {
    rows.value = []
    listError.value = errText(e)
  } finally {
    loading.value = false
  }
}

// ---------- 仓库弹窗（复用 StaffWarehouseDialog：读摘要 / 调容量 / 发放）----------

const warehouseVisible = ref(false)
const warehouseUserId = ref('')
const warehouseWho = ref('')

function openWarehouse(row: PlayerBriefView): void {
  warehouseUserId.value = row.userId
  warehouseWho.value = row.nickname ? `${row.nickname}（${row.loginName}）` : row.loginName
  warehouseVisible.value = true
}

onMounted(() => {
  void load()
})
</script>

<template>
  <div class="page" data-testid="shop-player-warehouse-page">
    <el-card v-loading="loading">
      <template #header>
        <div class="head">
          <span class="title">玩家仓库（{{ filteredRows.length }} / {{ rows.length }}）</span>
          <div class="actions">
            <el-input
              v-model="keyword"
              class="keyword"
              placeholder="按昵称 / 登录名过滤（本地过滤，不发请求）"
              clearable
              data-testid="shop-warehouse-search"
            />
            <el-button :loading="loading" data-testid="shop-warehouse-refresh" @click="load">刷新</el-button>
          </div>
        </div>
      </template>

      <el-alert
        v-if="listError"
        :title="listError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="shop-warehouse-error"
      />

      <el-text size="small" type="info" class="note">
        只列本组玩家（管理员列全部玩家，§53.4）；名单由后端排序、不分页。行上「仓库」打开与
        「战役详情 → 成员行」同一个弹窗：读容量 / 调容量（0~999，不得低于已占）/ 发放物品。
      </el-text>

      <el-table v-loading="loading" :data="filteredRows" border data-testid="shop-warehouse-table">
        <el-table-column label="昵称" min-width="180">
          <template #default="{ row }">
            <span data-testid="shop-warehouse-row-nickname">{{ row.nickname ?? '（无昵称）' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="登录名" min-width="160">
          <template #default="{ row }">
            <span data-testid="shop-warehouse-row-login">{{ row.loginName }}</span>
          </template>
        </el-table-column>
        <el-table-column label="用户ID" min-width="230">
          <template #default="{ row }">
            <!-- D36（§28.4）：显示 / 复制响应里的 userId（32 位主键），不用昵称顶替 -->
            <CopyableIdText :value="row.userId" testid="shop-warehouse-row-user-id" name="用户ID" />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="120" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" data-testid="shop-warehouse-row-open" @click="openWarehouse(row)">
              仓库
            </el-button>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty
            :description="
              listError
                ? '加载失败，点上面的「刷新」重试'
                : keyword.trim() !== ''
                  ? '没有匹配的玩家（清掉搜索框看全部）'
                  : '本组还没有玩家账号'
            "
          />
        </template>
      </el-table>
    </el-card>

    <!-- 调容量 / 发放：与管理员「账号管理」、店家「战役成员」共用的同一个弹窗（传 userId） -->
    <StaffWarehouseDialog v-model="warehouseVisible" :user-id="warehouseUserId" :who="warehouseWho" />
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
  flex-wrap: wrap;
}
.keyword {
  width: 300px;
}
.alert {
  margin-bottom: 12px;
}
.note {
  display: block;
  margin-bottom: 12px;
}
</style>
