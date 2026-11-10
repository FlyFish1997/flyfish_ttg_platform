<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { oauthAdminApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { auth } from '../../stores/auth'
import { dict } from '../../stores/dict'
import { fmtTime } from '../../components/ability/abilityShared'
import CopyableIdText from '../../components/common/CopyableIdText.vue'
import type { AdminClientView, ConsentLogView } from '../../api/types'

/**
 * 管理员 · OAuth 客户端管控（`docs/接口契约.md` **§87**，D112 后端 / D113 本页）。
 *
 * 两个页签：
 * 1. **客户端列表**（`GET /api/admin/oauth/clients`）：谁登记过客户端、名下有多少授权 / 多少令牌、
 *    「禁用 / 启用」——禁用是 R4 的落点：**级联解除该客户端全部用户的授权 + 吊销全部令牌**；
 * 2. **留痕记录**（`GET /api/admin/oauth/consent-logs`）：同意与解除的审计流水，按时间倒序。
 *
 * 口径照抄后端（`OAuthAdminController` 的类注释写得比这里细，改动前先读它）：
 * 1. **权限一律 `ADMIN`**（`@PreAuthorize("hasRole('ADMIN')")`，不是 `SHOP_OR_ADMIN`）：
 *    店家看得见 / 能禁用第三方客户端是不该有的能力。路由 `meta.adminOnly` 先挡一道，
 *    页面里再兜一道（非管理员不白跑一次必然 `40300` 的请求）；
 * 2. **禁用 ≠ 可逆**：`enable` 只把客户端行改回 `ENABLED`，**不恢复已解除的授权**
 *    （用户在禁用期间被级联解除的那些必须重新走授权流程，kickoff §4.4）。所以二次确认文案必须说清
 *    「该客户端的用户需要重新授权」，不能让它看起来像一次开关。
 * 3. **没有「单个令牌吊销」这个动作**：本批粒度是授权（一个授权 = 一个用户 × 一个客户端）。
 *    要让某人不能用某客户端 → 让那个用户重新授权（禁用再启用，或用户自己在「我的授权」里解除）。
 *
 * 分页：**本批不做**（两个列表后端都没有分页参数）。客户端数量级是「个位数到几十」，
 * 留痕虽会持续增长，但本批数据量小、且浏览器侧一页能拉几百行。将来后端加分页时，
 * 两个页签各自补 `el-pagination`；**留痕那个关键字过滤届时也要改成服务端筛**（见下面 `logRows` 的注释）。
 *
 * 路由：`/admin/oauth-clients`（`meta.adminOnly`）；侧栏菜单项「OAuth 客户端」（`audience: 'admin'`）。
 */

const isAdmin = computed(() => auth.isAdmin.value)

// ---------- 字典文案（真源是后端字典，本地表只做「字典没加载 / 加载失败」时的兜底）----------

/**
 * 客户端状态兜底表（字典 `OAUTH_CLIENT_STATUS`）：`ENABLED` 启用 / `DISABLED` 禁用。
 *
 * ⚠️ **兜底不是真源**：真源是 `T_DICT_ITEM`，取值一律 `dict.label(...) || fallback`（约定 6）。
 * 它只在字典接口还没返回 / 失败时顶上，避免界面显示裸的 `ENABLED`。别把口径搬到这里维护。
 */
const CLIENT_STATUS_FALLBACK: Record<string, string> = {
  ENABLED: '启用',
  DISABLED: '禁用'
}

/** 登记来源兜底表（字典 `OAUTH_CLIENT_SOURCE`）：动态注册 / 管理员手工登记。 */
const SOURCE_FALLBACK: Record<string, string> = {
  DYNAMIC: '动态注册',
  MANUAL: '管理员手工登记'
}

/**
 * 留痕动作兜底表（字典 `OAUTH_CONSENT_ACTION`，`schema.sql` 已种子化这四个码值）。
 *
 * 任务书里给的中文与字典里的略有差别（字典：用户解除授权 / 管理员强制解除 / 客户端被禁用），
 * 这里按**任务书要求的口径**写兜底，但正常走字典——所以页面上看到的是字典文案。
 */
const ACTION_FALLBACK: Record<string, string> = {
  GRANT: '同意授权',
  USER_REVOKE: '用户解除',
  ADMIN_REVOKE: '管理员强制解除',
  CLIENT_DISABLED: '客户端被禁用'
}

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

function clientStatusLabel(code: string | null | undefined): string {
  if (!code) {
    return '—'
  }
  return dict.label('OAUTH_CLIENT_STATUS', code) || CLIENT_STATUS_FALLBACK[code] || code
}

function sourceLabel(code: string | null | undefined): string {
  if (!code) {
    return '—'
  }
  return dict.label('OAUTH_CLIENT_SOURCE', code) || SOURCE_FALLBACK[code] || code
}

function actionLabel(code: string | null | undefined): string {
  if (!code) {
    return '—'
  }
  return dict.label('OAUTH_CONSENT_ACTION', code) || ACTION_FALLBACK[code] || code
}

/** 客户端状态标签色：启用 = 绿、禁用 = 警告（禁用是「曾经出事才关掉」的状态，值得显眼）。 */
function clientStatusTag(code: string | null | undefined): TagType {
  switch (code) {
    case 'ENABLED':
      return 'success'
    case 'DISABLED':
      return 'warning'
    default:
      return 'info'
  }
}

/** 留痕动作标签色：同意 = 绿；用户解除 = 警告；管理员强制解除 / 客户端被禁用 = 红 / 灰。 */
function actionTagOf(code: string | null | undefined): TagType {
  switch (code) {
    case 'GRANT':
      return 'success'
    case 'USER_REVOKE':
      return 'warning'
    case 'ADMIN_REVOKE':
      return 'danger'
    case 'CLIENT_DISABLED':
      return 'info'
    default:
      return 'info'
  }
}

/** 操作人角色 → 中文：走字典 `USER_TYPE`（PLAYER 玩家 / SHOP 店家 / ADMIN 管理员），没加载时退回码值。 */
function roleLabel(code: string | null | undefined): string {
  if (!code) {
    return '—'
  }
  return dict.label('USER_TYPE', code) || code
}

// ---------- 错误文案（与 AdminShopView / AdminGroupView 同一套写法）----------

function hintOf(code: number): string {
  switch (code) {
    case 40300:
      return '需要管理员账号（店家 / 玩家调用会返回 40300）'
    case 40400:
      return 'OAuth 客户端不存在（可能刚被别的管理员处理过），刷新列表再试'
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

// ---------- 页签 ----------

const activeTab = ref<'clients' | 'logs'>('clients')

// ---------- 页签一：客户端列表 ----------

const clients = ref<AdminClientView[]>([])
const clientsLoading = ref(false)
const clientsError = ref('')
/** 正在启 / 停的那一个（防连点）：存 `clientId`（启停端点的路径参数就是它）。 */
const actingClientId = ref('')

const clientViews = computed(() =>
  clients.value.map((c) => ({
    ...c,
    clientNameLabel: c.clientName || c.clientId,
    statusLabel: clientStatusLabel(c.status),
    statusTag: clientStatusTag(c.status),
    sourceLabel: sourceLabel(c.registeredBy),
    isEnabled: c.status === 'ENABLED'
  }))
)

async function loadClients(): Promise<void> {
  if (!isAdmin.value) {
    // 非管理员不白跑一次必然 40300 的请求（路由守卫本来就会先拦下）
    clients.value = []
    return
  }
  clientsLoading.value = true
  clientsError.value = ''
  try {
    clients.value = (await oauthAdminApi.clients()) ?? []
  } catch (e) {
    clients.value = []
    clientsError.value = errText(e)
  } finally {
    clientsLoading.value = false
  }
}

/**
 * 禁用 / 启用客户端。
 *
 * **禁用**是危险动作（R4：级联解除该客户端**全部用户**的授权 + 吊销全部令牌），
 * 所以二次确认把三个后果逐个说出来，不写「确定吗」这种没有信息量的问法。
 * **启用**不恢复任何授权，只是一行状态改回 `ENABLED`——它同样要说清「用户需要重新授权」，
 * 否则管理员会以为点了启用就恢复原状。
 */
async function toggleClient(row: AdminClientView, enable: boolean): Promise<void> {
  const who = row.clientName || row.clientId
  if (!enable) {
    // 任务书要求的后果文案**保持整句连续**（便于人工 / 冒烟按原话核对），统计信息追加在后面。
    const scope =
      row.activeAuthorizationCount > 0
        ? `当前该客户端名下：生效中授权 ${row.activeAuthorizationCount} 条、活跃令牌 ${row.activeTokenCount} 枚。`
        : '当前该客户端名下没有生效中的授权。'
    try {
      await ElMessageBox.confirm(
        '将解除该客户端名下全部用户的授权，并吊销全部令牌。该客户端的用户需要重新授权。' +
          `确定禁用吗？${scope}`,
        `禁用客户端「${who}」`,
        { type: 'warning', confirmButtonText: '确认禁用', cancelButtonText: '取消' }
      )
    } catch {
      return // 用户取消：ElMessageBox 用 reject 表示取消，不是错误
    }
  } else {
    try {
      await ElMessageBox.confirm(
        '启用只恢复客户端本身（重新可以发起授权 / 换令牌），不会恢复已解除的授权——' +
          '那些授权在禁用期间已作废，用户需要重新走一次授权流程。确定启用吗？',
        `启用客户端「${who}」`,
        { type: 'info', confirmButtonText: '确认启用', cancelButtonText: '取消' }
      )
    } catch {
      return
    }
  }

  actingClientId.value = row.clientId
  clientsError.value = ''
  try {
    if (enable) {
      await oauthAdminApi.enableClient(row.clientId)
      ElMessage.success(`已启用「${who}」；被解除的授权不会恢复，用户需要重新授权`)
    } else {
      const updated = await oauthAdminApi.disableClient(row.clientId)
      // 回执是禁用**之后**的客户端视图：`activeTokenCount` 正常应为 0（级联吊销已生效），
      // 把它报出来等于让管理员当场看到「禁用真的打掉了令牌」，而不是只看到一句「已禁用」。
      ElMessage.success(
        `已禁用「${who}」：名下授权已全部解除、令牌已全部吊销` +
          `（禁用后活跃令牌 ${updated.activeTokenCount} 枚）`
      )
    }
    await loadClients()
  } catch (e) {
    clientsError.value = errText(e)
    ElMessage.error(clientsError.value)
  } finally {
    actingClientId.value = ''
  }
}

// ---------- 页签二：留痕记录 ----------

const logs = ref<ConsentLogView[]>([])
const logsLoading = ref(false)
const logsError = ref('')
const logFilter = reactive<{ actionType: string; keyword: string }>({ actionType: '', keyword: '' })

/**
 * 关键字过滤 = **前端按客户端名 / clientId 包含匹配**。
 *
 * ⚠️ 为什么不是服务端筛：后端 `GET /api/admin/oauth/consent-logs` 只接受 `clientId` / `operatorId` /
 * `actionType` 三个参数，**没有「按客户端名」这个参数**（`OAuthAdminController#consentLogs` 的签名就是全部）。
 * 而客户端名是留痕里的**快照字段**，管理员手上通常只有名字、没有那一串 `client_id`，
 * 所以按名字搜由页面做（`clientId` 顺带一起匹配，输入 client_id 也能搜到）。
 *
 * ⚠️ **边界**：这只过滤**当前已加载的这一页数据**。本批后端不分页、一次返回全部留痕，
 * 所以现在等价于「全量过滤」；**将来后端加分页后它会变成「只筛当前页」**——那时必须改成服务端筛，
 * 不要以为这里已经覆盖了全量。
 */
const logRows = computed(() => {
  const kw = logFilter.keyword.trim().toLowerCase()
  const rows = logs.value.map((r) => ({
    ...r,
    actionLabel: actionLabel(r.actionType),
    actionTag: actionTagOf(r.actionType),
    roleLabel: roleLabel(r.operatorRole),
    clientNameLabel: r.clientName || r.clientId || '—'
  }))
  if (!kw) {
    return rows
  }
  return rows.filter(
    (r) =>
      (r.clientName ?? '').toLowerCase().includes(kw) || (r.clientId ?? '').toLowerCase().includes(kw)
  )
})

/**
 * 留痕筛选下拉：四个码值（任务书列全了）。文案走字典、兜底表兜住没加载的情况。
 * 顺序固定为「同意 → 用户解除 → 管理员解除 → 客户端被禁用」，与审计阅读顺序一致。
 */
const ACTION_CODES = ['GRANT', 'USER_REVOKE', 'ADMIN_REVOKE', 'CLIENT_DISABLED'] as const
const actionOptions = computed(() =>
  ACTION_CODES.map((code) => ({ value: code as string, label: actionLabel(code) }))
)

/** 留痕列表：**动作类型走服务端筛**（后端支持），关键字在前端过滤（后端不支持，理由见 `logRows`）。 */
async function loadLogs(): Promise<void> {
  if (!isAdmin.value) {
    logs.value = []
    return
  }
  logsLoading.value = true
  logsError.value = ''
  try {
    logs.value =
      (await oauthAdminApi.consentLogs({ actionType: logFilter.actionType || undefined })) ?? []
  } catch (e) {
    logs.value = []
    logsError.value = errText(e)
  } finally {
    logsLoading.value = false
  }
}

/** 查询（动作下拉变了就重拉服务端；关键字只在本地过滤，所以同样调这个函数即可）。 */
function queryLogs(): void {
  void loadLogs()
}

function resetLogFilter(): void {
  logFilter.actionType = ''
  logFilter.keyword = ''
  void loadLogs()
}

/** 切页签时再拉一次留痕（**不依赖它做首次加载**：`onMounted` 已经拉过，见下）。 */
function onTabChange(name: string | number): void {
  if (name === 'logs' && !logsLoading.value) {
    void loadLogs()
  }
}

/**
 * 进页面就**两个列表都拉**（与 `AdminShopView` 的「列表 + 分组」同一做法）。
 *
 * 为什么不在切页签时才懒加载：懒加载会让「留痕」页签首次点开时出现一瞬间的空表（像没有数据），
 * 而且一旦 `el-tabs` 的事件名在 Element Plus 升级后变化，懒加载会**静默失效**——
 * 那时用户看到的是「留痕记录永远为空」，比多打一个请求糟糕得多。两个接口都是本批小数据量。
 */
onMounted(() => {
  void dict.load()
  void loadClients()
  void loadLogs()
})
</script>

<template>
  <div class="wrap">
    <el-alert
      v-if="!isAdmin"
      class="block"
      type="warning"
      :closable="false"
      title="只有管理员能进入「OAuth 客户端」（非管理员调用会返回 40300）"
    />

    <el-card v-if="isAdmin" class="block">
      <template #header>
        <div class="card-header">
          <span class="title" data-testid="oauth-clients-title">OAuth 客户端管控</span>
          <el-text size="small" type="info">
            第三方 MCP 客户端通过 OAuth 授权访问你的数据；禁用会级联解除该客户端全部用户的授权
          </el-text>
        </div>
      </template>

      <el-tabs v-model="activeTab" data-testid="oauth-clients-tabs" @tab-change="onTabChange">
        <!-- ================= 页签一：客户端列表 ================= -->
        <el-tab-pane name="clients">
          <template #label>
            <span data-testid="oauth-clients-tab-clients">客户端列表</span>
          </template>

          <div class="toolbar">
            <el-button :loading="clientsLoading" data-testid="oauth-clients-refresh" @click="loadClients">
              刷新
            </el-button>
            <el-text size="small" type="info">
              共 {{ clientViews.length }} 个客户端；建得最晚的在前
            </el-text>
          </div>

          <el-alert v-if="clientsError" :title="clientsError" type="error" :closable="false" class="alert" />

          <el-table
            v-loading="clientsLoading"
            :data="clientViews"
            border
            data-testid="oauth-clients-table"
          >
            <el-table-column label="客户端名" min-width="200">
              <template #default="{ row }">
                <span data-testid="oauth-clients-row-name">{{ row.clientNameLabel }}</span>
              </template>
            </el-table-column>
            <!-- client_id：`el-tooltip` 显示全文（列宽放不下 36 位），点击即复制 -->
            <el-table-column label="client_id" min-width="260">
              <template #default="{ row }">
                <el-tooltip :content="row.clientId" placement="top">
                  <span>
                    <CopyableIdText :value="row.clientId" testid="oauth-clients-client-id" name="client_id" />
                  </span>
                </el-tooltip>
              </template>
            </el-table-column>
            <el-table-column label="登记来源" width="150">
              <template #default="{ row }">
                <span data-testid="oauth-clients-source">{{ row.sourceLabel }}</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="100">
              <template #default="{ row }">
                <el-tag :type="row.statusTag" data-testid="oauth-clients-status">{{ row.statusLabel }}</el-tag>
              </template>
            </el-table-column>
            <!-- 授权数：总数 / 生效中两个数并排（「一共被授权过几次」与「现在还有几条能用」是两件事） -->
            <el-table-column label="授权数" width="130">
              <template #default="{ row }">
                <span data-testid="oauth-clients-auth-count">
                  {{ row.activeAuthorizationCount }} / {{ row.authorizationCount }}
                </span>
              </template>
            </el-table-column>
            <el-table-column label="活跃令牌" width="110">
              <template #default="{ row }">
                <span data-testid="oauth-clients-token-count">{{ row.activeTokenCount }}</span>
              </template>
            </el-table-column>
            <el-table-column label="注册时间" width="180">
              <template #default="{ row }">{{ fmtTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="120" fixed="right">
              <template #default="{ row }">
                <el-button
                  v-if="row.isEnabled"
                  link
                  type="danger"
                  :loading="actingClientId === row.clientId"
                  data-testid="oauth-clients-toggle"
                  @click="toggleClient(row, false)"
                >
                  禁用
                </el-button>
                <el-button
                  v-else
                  link
                  type="success"
                  :loading="actingClientId === row.clientId"
                  data-testid="oauth-clients-toggle"
                  @click="toggleClient(row, true)"
                >
                  启用
                </el-button>
              </template>
            </el-table-column>

            <template #empty>
              <el-empty
                :description="
                  clientsError
                    ? '加载失败，点上面的「刷新」重试'
                    : '还没有任何客户端。第三方 MCP 客户端会通过 /oauth2/register 动态注册（DYNAMIC）'
                "
              />
            </template>
          </el-table>

          <el-text size="small" type="info" class="note">
            授权数 = 生效中 / 全部（含已解除，即「一共被授权过几次」）；活跃令牌只按令牌行状态统计。
            禁用会级联解除该客户端名下全部用户的授权并吊销全部令牌，且启用不会恢复那些授权。
          </el-text>
        </el-tab-pane>

        <!-- ================= 页签二：留痕记录 ================= -->
        <el-tab-pane name="logs">
          <template #label>
            <span data-testid="oauth-clients-tab-logs">留痕记录</span>
          </template>

          <div class="toolbar">
            <el-select
              v-model="logFilter.actionType"
              class="action-select"
              placeholder="全部动作"
              data-testid="oauth-logs-action-select"
              @change="queryLogs"
            >
              <el-option label="全部动作" value="" />
              <el-option v-for="o in actionOptions" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-input
              v-model="logFilter.keyword"
              class="keyword"
              placeholder="按客户端名 / client_id 过滤（前端过滤当前已加载的数据）"
              clearable
              data-testid="oauth-logs-keyword"
              @keyup.enter="queryLogs"
              @clear="queryLogs"
            />
            <el-button type="primary" :loading="logsLoading" data-testid="oauth-logs-query" @click="queryLogs">
              查询
            </el-button>
            <el-button data-testid="oauth-logs-reset" @click="resetLogFilter">重置</el-button>
          </div>

          <el-alert v-if="logsError" :title="logsError" type="error" :closable="false" class="alert" />

          <el-table v-loading="logsLoading" :data="logRows" border data-testid="oauth-logs-table">
            <el-table-column label="动作" width="140">
              <template #default="{ row }">
                <el-tag :type="row.actionTag" data-testid="oauth-logs-action">{{ row.actionLabel }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="客户端" min-width="200">
              <template #default="{ row }">
                <div class="name-cell">
                  <span data-testid="oauth-logs-client-name">{{ row.clientNameLabel }}</span>
                  <CopyableIdText :value="row.clientId" testid="oauth-logs-client-id" name="client_id" />
                </div>
              </template>
            </el-table-column>
            <!-- 操作人是 user_id（32 位），不是昵称：留痕里存的就是这个快照，直接显示它才可核对 -->
            <el-table-column label="操作人" min-width="240">
              <template #default="{ row }">
                <CopyableIdText :value="row.operatorId" testid="oauth-logs-operator-id" name="操作人 ID" />
              </template>
            </el-table-column>
            <el-table-column label="操作人角色" width="120">
              <template #default="{ row }">
                <span data-testid="oauth-logs-role">{{ row.roleLabel }}</span>
              </template>
            </el-table-column>
            <el-table-column label="连带吊销令牌" width="130">
              <template #default="{ row }">
                <span data-testid="oauth-logs-revoked-tokens">{{ row.revokedTokenCount }}</span>
              </template>
            </el-table-column>
            <el-table-column label="来源 IP" width="150">
              <template #default="{ row }">{{ row.clientIp || '—' }}</template>
            </el-table-column>
            <el-table-column label="时间" width="180">
              <template #default="{ row }">{{ fmtTime(row.createdAt) }}</template>
            </el-table-column>

            <template #empty>
              <el-empty
                :description="
                  logsError
                    ? '加载失败，点上面的「查询」重试'
                    : logFilter.keyword
                      ? '没有匹配的留痕（关键字只过滤当前已加载的数据）'
                      : '还没有留痕记录'
                "
              />
            </template>
          </el-table>

          <el-text size="small" type="info" class="note">
            按时间倒序；客户端名与操作人角色是动作发生时的快照（不随后来的改名 / 改角色变化）。
            动作类型按服务端筛；关键字（客户端名 / client_id）只能在前端过滤当前已加载的数据——
            后端留痕接口不接受「按客户端名」参数，将来加分页时这里必须改成服务端筛。
          </el-text>
        </el-tab-pane>
      </el-tabs>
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
.toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.action-select {
  width: 180px;
}
.keyword {
  width: 320px;
}
.alert {
  margin-bottom: 12px;
}
.note {
  display: block;
  margin-top: 8px;
}
.name-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
</style>
