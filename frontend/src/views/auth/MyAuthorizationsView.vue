<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { oauthMyApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import { fmtTime } from '../../components/ability/abilityShared'
import CopyableIdText from '../../components/common/CopyableIdText.vue'
import type { MyAuthorizationView } from '../../api/types'

/**
 * 我的授权（`docs/接口契约.md` **§87**，D112 后端 / D113 本页；`docs/待办事项.md` D113）。
 *
 * 这一页回答用户的一句话：「**我同意过哪些第三方客户端，怎么把它们踢掉**」。
 * 背景：批次 89 的 MCP 令牌只能改密一起打掉——无法只撤销某一个客户端，本页补的就是这个能力。
 *
 * 四条口径**照抄后端**，别在页面上另解释（改动前先看 `OAuthMyController` / `OAuthDtos`）：
 * 1. **列表含已解除的行**：解除过的行**不消失**，而是变「已解除」+ 按钮置灰——后端 R5 明文
 *    「旧的 REVOKED 行保留，不覆盖、不物理删」。所以空态只在**从未授权过**时出现；
 * 2. **解除 = 同事务三件事**：授权行置 `REVOKED` + 该授权下未过期令牌全部置 `REVOKED` + 写留痕。
 *    效果是「该客户端**正在用的**令牌立刻失效」，不等自然过期（R2）——二次确认文案必须说清这一点；
 * 3. **解除单条用 `authorizationId`**（授权主键），**不是 `clientId`**：后者是第三方可见的客户端标识，
 *    同一个客户端被重新授权后会有**多条**授权（R5），拿 `clientId` 去解除既解不干净也会 `40302`；
 * 4. **身份只由令牌决定**：端点是 `/api/oauth/my-authorizations/**`（无 userId 参数），
 *    所以「解除别人的授权」在形式上不存在；真出错也只有 `40302`（不提供「这个 id 存不存在」的探测通道）。
 *
 * 分页：**本批不做**。`listMyAuthorizations` 一次返回该用户的全部授权行、后端不分页；
 * 一个用户对多个客户端的授权量级是「个位数到几十条」，加一页 50 条的分页反而会让人以为
 * 「还有没解除的授权藏在第二页」。将来后端加分页时，这里同步加 `el-pagination`（与留痕页同理由）。
 *
 * ## 谁能进来：**只有店家（含管理员）**
 *
 * 批次 92 / D114 修正：MCP 的每个工具第一行都是 `assertShopRole()`（`McpTools` / `McpCreateTools`），
 * 玩家拿到的令牌调不出任何工具 → **玩家没有「授权」这件事**。所以三处同一口径，缺一不算：
 * 后端 `OAuthMyController` 类级 `@PreAuthorize(SHOP_OR_ADMIN)`、路由 `meta.shopOnly`、
 * `AppLayout` 顶栏入口 `v-if="... && auth.isShop"`。
 *
 * 入口：个人菜单「我的授权」（`AppLayout` 的 `el-header`，在「修改密码」与「个人资料」之间），
 * 路由 `/my-authorizations`（`shopOnly`：玩家敲 URL 被守卫挡回玩家首页）。
 */

/**
 * 状态码 → 中文的**本地兜底表**（契约 §87.3：字典 `OAUTH_AUTHORIZATION_STATUS`）。
 *
 * ⚠️ **兜底不是真源**：真源是后端字典 `T_DICT_ITEM`（`ACTIVE` → 生效中、`REVOKED` → 已解除），
 * 所以这里只放同样的文案，用 `dict.label(...) || fallback` 的写法**优先走字典**（约定 6：
 * 枚举文案不写死在界面里）。它存在的唯一理由：字典接口失败 / 还没加载完时，
 * 页面显示「生效中 / 已解除」而不是裸的 `ACTIVE` / `REVOKED`。**不要在这里新增别的码值口径**。
 */
const STATUS_FALLBACK: Record<string, string> = {
  ACTIVE: '生效中',
  REVOKED: '已解除'
}

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

/** 状态文案：字典优先、本地表兜底、再兜码值原文（三者都拿不到才显示码值，比空白强）。 */
function statusLabel(code: string | null | undefined): string {
  if (!code) {
    return '—'
  }
  return dict.label('OAUTH_AUTHORIZATION_STATUS', code) || STATUS_FALLBACK[code] || code
}

/** 状态颜色：生效中 = 绿（能用）、已解除 = 灰（不能用）；未知码值走中性色。 */
function statusTagOf(code: string | null | undefined): TagType {
  switch (code) {
    case 'ACTIVE':
      return 'success'
    case 'REVOKED':
      return 'info'
    default:
      return 'info'
  }
}

/**
 * 错误码 → 「这一码该怎么办」（与 `AdminShopView` / `ItemListView` 同一套写法：
 * 后端 `message` 已是人话，前端只补「这一码意味着什么」）。返回空串 = 不改写后端 message。
 */
function hintOf(code: number): string {
  switch (code) {
    case 40100:
      return '登录已失效，请重新登录'
    case 40300:
      return '这个动作不属于当前账号'
    case 40302:
      return '这条授权不存在，或不属于你：只能解除自己的授权。刷新列表再试'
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

// ---------- 列表 ----------

const rows = ref<MyAuthorizationView[]>([])
const loading = ref(false)
const listError = ref('')
/** 正在解除的那一条（防连点）：存 `authorizationId`。 */
const actingId = ref('')
/** 「全部解除」进行中。 */
const revokingAll = ref(false)

/**
 * 行视图：模板里少层层判空，也把「能不能点」算在一处。
 *
 * `canRevoke` = 只对 `ACTIVE` 行可点——已解除的行按钮**禁用而不是隐藏**：
 * 隐藏会让用户以为「那一行本来就没有按钮」，禁用 + 状态标签才说明「解除过了」。
 */
const rowViews = computed(() =>
  rows.value.map((r) => ({
    ...r,
    clientNameLabel: r.clientName || r.clientId || '—',
    statusLabel: statusLabel(r.status),
    statusTag: statusTagOf(r.status),
    isActive: r.status === 'ACTIVE',
    canRevoke: r.status === 'ACTIVE',
    /** 权限范围：后端已把空格分隔的库内值拆成数组；空数组 = 没申请任何 scope，显示「—」。 */
    scopes: r.scopes ?? []
  }))
)

/** 生效中的行数（「全部解除」只解除这些；按钮是否出现 / 确认文案里的条数都读它）。 */
const activeRows = computed(() => rowViews.value.filter((r) => r.isActive))

/** 这些生效中的行**一共**还挂着几枚可用令牌（用来把「会立刻失效几枚令牌」说具体）。 */
const activeTokenTotal = computed(() =>
  activeRows.value.reduce((sum, r) => sum + (r.activeTokenCount ?? 0), 0)
)

async function load(): Promise<void> {
  loading.value = true
  listError.value = ''
  try {
    await dict.load()
    rows.value = (await oauthMyApi.myAuthorizations()) ?? []
  } catch (e) {
    rows.value = []
    listError.value = errText(e)
  } finally {
    loading.value = false
  }
}

// ---------- 解除单条 ----------

/**
 * 解除一条授权。
 *
 * 二次确认的文案是**用户拍板过后果描述**（`docs/待办事项.md` D113）：
 * 「解除后该客户端将无法再访问你的数据，正在使用的令牌会立即失效」——
 * 后半句是 R2 的用户可感知形态（不是「下次登录生效」，而是**当场**），必须留下。
 */
async function revokeOne(row: MyAuthorizationView): Promise<void> {
  try {
    await ElMessageBox.confirm(
      '解除后该客户端将无法再访问你的数据，正在使用的令牌会立即失效。确定解除吗？',
      `解除「${row.clientName || row.clientId || '这个客户端'}」的授权`,
      { type: 'warning', confirmButtonText: '确认解除', cancelButtonText: '取消' }
    )
  } catch {
    return // 用户取消：ElMessageBox 用 reject 表示取消，不是错误
  }

  actingId.value = row.authorizationId
  listError.value = ''
  try {
    const result = await oauthMyApi.revoke(row.authorizationId)
    // 后端回执带「连带吊销的令牌数」（幂等路径为 0），把它说出来——否则用户不知道到底生效没有
    ElMessage.success(
      result.revokedTokenCount > 0
        ? `已解除授权，连带吊销 ${result.revokedTokenCount} 枚正在使用的令牌`
        : '已解除授权（该授权当前没有可用的令牌）'
    )
    await load()
  } catch (e) {
    listError.value = errText(e)
    ElMessage.error(listError.value)
  } finally {
    actingId.value = ''
  }
}

// ---------- 全部解除 ----------

/**
 * 解除我的**全部生效中**授权（`POST /api/oauth/my-authorizations/revoke-all`）。
 *
 * 确认文案里**显示将解除几条**：这个动作一次能踢掉多个客户端，不说清条数就点下去是危险的。
 * 后端对每条授权**分别留痕**（不是合成一条「批量」记录），所以审计里仍能看出每一条。
 */
async function revokeAll(): Promise<void> {
  const count = activeRows.value.length
  if (count === 0) {
    return
  }
  const tokenNote = activeTokenTotal.value > 0 ? `，将连带吊销 ${activeTokenTotal.value} 枚正在使用的令牌` : ''
  try {
    await ElMessageBox.confirm(
      `将解除 ${count} 条生效中的授权${tokenNote}。解除后这些客户端将无法再访问你的数据，` +
        '正在使用的令牌会立即失效。确定全部解除吗？',
      '全部解除授权',
      { type: 'warning', confirmButtonText: `确认解除 ${count} 条`, cancelButtonText: '取消' }
    )
  } catch {
    return
  }

  revokingAll.value = true
  listError.value = ''
  try {
    const result = await oauthMyApi.revokeAll()
    ElMessage.success(
      `已解除 ${result.revokedAuthorizationCount} 条授权，连带吊销 ${result.revokedTokenCount} 枚令牌`
    )
    await load()
  } catch (e) {
    listError.value = errText(e)
    ElMessage.error(listError.value)
  } finally {
    revokingAll.value = false
  }
}

onMounted(() => {
  void load()
})
</script>

<template>
  <div class="wrap">
    <el-card class="block">
      <template #header>
        <div class="card-header">
          <span class="title" data-testid="my-auth-title">我的授权</span>
          <div class="filters">
            <el-button
              v-if="activeRows.length > 0"
              type="danger"
              plain
              :loading="revokingAll"
              data-testid="my-auth-revoke-all"
              @click="revokeAll"
            >
              全部解除（{{ activeRows.length }} 条）
            </el-button>
            <el-button :loading="loading" data-testid="my-auth-refresh" @click="load">刷新</el-button>
          </div>
        </div>
      </template>

      <!-- 说明文案照抄 D113：「这里是你同意过的第三方客户端。解除后它们将无法再访问你的数据。」 -->
      <el-text size="small" type="info" class="note">
        这里是你同意过的第三方客户端。解除后它们将无法再访问你的数据。
      </el-text>

      <el-alert v-if="listError" :title="listError" type="error" :closable="false" class="alert" />

      <el-table
        v-loading="loading"
        :data="rowViews"
        border
        class="table"
        data-testid="my-auth-table"
      >
        <el-table-column label="客户端" min-width="200">
          <template #default="{ row }">
            <div class="name-cell">
              <span data-testid="my-auth-row-name">{{ row.clientNameLabel }}</span>
              <!-- clientId 是第三方可见的标识：排查问题时要用它去对照客户端那边的配置 -->
              <CopyableIdText :value="row.clientId" testid="my-auth-client-id" name="客户端标识" />
            </div>
          </template>
        </el-table-column>
        <el-table-column label="权限范围" min-width="140">
          <template #default="{ row }">
            <template v-if="row.scopes.length > 0">
              <el-tag v-for="s in row.scopes" :key="s" size="small" type="info" class="scope-tag">
                {{ s }}
              </el-tag>
            </template>
            <span v-else>—</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag :type="row.statusTag" data-testid="my-auth-status">{{ row.statusLabel }}</el-tag>
          </template>
        </el-table-column>
        <!-- 可用令牌数：判据与 /mcp 鉴权完全相同，所以它说明「解除这一条会打掉几枚还能用的令牌」 -->
        <el-table-column label="可用令牌" width="100">
          <template #default="{ row }">
            <span data-testid="my-auth-token-count">{{ row.activeTokenCount }}</span>
          </template>
        </el-table-column>
        <el-table-column label="授权时间" width="180">
          <template #default="{ row }">{{ fmtTime(row.grantedAt) }}</template>
        </el-table-column>
        <el-table-column label="最近使用" width="180">
          <template #default="{ row }">
            <!-- 从未用过是 null（不是空串）：显示「从未使用」比「—」更能说明这个客户端一直没用过 -->
            <span v-if="row.lastUsedAt">{{ fmtTime(row.lastUsedAt) }}</span>
            <el-text v-else size="small" type="info">从未使用</el-text>
          </template>
        </el-table-column>
        <el-table-column label="解除时间" width="180">
          <template #default="{ row }">{{ fmtTime(row.revokedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="130" fixed="right">
          <template #default="{ row }">
            <el-button
              link
              type="danger"
              :disabled="!row.canRevoke"
              :loading="actingId === row.authorizationId"
              data-testid="my-auth-revoke"
              @click="revokeOne(row)"
            >
              解除授权
            </el-button>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty
            :description="
              listError
                ? '加载失败，点上面的「刷新」重试'
                : '你还没有授权任何客户端。用 MCP 客户端连接时会引导你授权。'
            "
          />
        </template>
      </el-table>

      <el-text size="small" type="info" class="foot-note">
        解除立刻生效：该客户端手里未过期的令牌当场作废（不等它自然过期），
        它需要重新走一次授权流程才能再访问你的数据。已解除的记录会保留在列表里，方便你核对。
      </el-text>
    </el-card>
  </div>
</template>

<style scoped>
.wrap {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.block {
  width: 100%;
}
.title {
  font-weight: 600;
}
.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.filters {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.note {
  display: block;
  margin-bottom: 12px;
}
.foot-note {
  display: block;
  margin-top: 8px;
}
.alert {
  margin-bottom: 12px;
}
.table {
  margin-top: 4px;
}
.name-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.scope-tag {
  margin: 0 4px 2px 0;
}
</style>
