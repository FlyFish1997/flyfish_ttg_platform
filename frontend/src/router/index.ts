import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import { auth } from '../stores/auth'

declare module 'vue-router' {
  interface RouteMeta {
    /** 不需要登录（登录 / 注册）。 */
    public?: boolean
    /** 只有管理员能进（如「账号管理」）。 */
    adminOnly?: boolean
    /** 店家专属：只有 `SHOP_OR_ADMIN` 能进（§14.1 权限矩阵）。玩家敲 URL 会被挡回玩家首页。 */
    shopOnly?: boolean
    /**
     * 仅玩家：与 `shopOnly` 互斥（§31.1）。仓库是「**每玩家一个**」，店家 / 管理员
     * 没有自己的仓库（他们看玩家的仓库走管理员 / 战役成员页的弹窗）。玩家敲 URL 才该进。
     */
    playerOnly?: boolean
    /**
     * 全屏桌面（用户 2026-12-12 第 1 条）：命中时 `AppLayout` 不渲染左侧菜单与顶部身份栏，
     * 由页面自己画「收起桌面」按钮离开。只影响布局外观，不参与任何权限判定。
     */
    fullScreen?: boolean
  }
}

/** 首页按角色分流（§14.1）：店家 / 管理员 → 剧本；玩家 → 我的角色卡。 */
const SHOP_HOME = '/scenarios'
const PLAYER_HOME = '/my-characters'

/**
 * 玩家判定。`stores/auth` 只导出 `isShop` / `isAdmin`（`src/stores/**` 是冻结契约，不越界加 `isPlayer`）：
 * `USER_TYPE` 只有 PLAYER / SHOP / ADMIN 三个码值，所以「**已登录** 且 不是店家(含管理员)」**等价于** PLAYER。
 */
function isPlayer(): boolean {
  return auth.state.user !== null && !auth.isShop.value
}

function homeOf(): string {
  return isPlayer() ? PLAYER_HOME : SHOP_HOME
}

/**
 * 路由表。**布局是父路由**（`AppLayout`），页面都是它的子路由——
 * 这样导航栏只写一次，登录/注册页则在布局之外（不显示侧边菜单）。
 *
 * 角色口径（§14.1）：店家侧模块标 `shopOnly`，管理员页面标 `adminOnly`，
 * 玩家侧（我的角色卡 / 我的战役 / 历史对局）**不标**——§14.2/§14.3 把它们定为「归属方 / 登录即可」，
 * 且玩家卡「玩家与店家都能建」（task-26），所以不给它们加互斥标记（店家手敲 URL 也能进，只是菜单不显示）。
 */
const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'login',
    component: () => import('../views/auth/LoginView.vue'),
    meta: { public: true }
  },
  {
    path: '/register',
    name: 'register',
    component: () => import('../views/auth/RegisterView.vue'),
    meta: { public: true }
  },
  {
    path: '/',
    component: () => import('../layouts/AppLayout.vue'),
    children: [
      {
        path: '',
        /**
         * 首页按角色分流。**不能写成静态 `redirect: '/scenarios'`**：玩家会被多挡一跳。
         * 硬刷新时 `auth.state.user` 还是 `null` → 这里先给 `SHOP_HOME`；等守卫 `refreshMe()` 拿到角色后，
         * 若发现是玩家，下面 `shopOnly` 那道检查会把他送到 `PLAYER_HOME`——最终落点仍然正确。
         */
        redirect: () => homeOf()
      },

      // —— 店家侧（§14.1 全部收紧为 `SHOP_OR_ADMIN`）——
      {
        path: 'scenarios',
        name: 'scenarios',
        component: () => import('../views/content/ScenarioListView.vue'),
        meta: { shopOnly: true }
      },
      {
        path: 'scenarios/:scenarioId',
        name: 'scenario-detail',
        component: () => import('../views/content/ScenarioDetailView.vue'),
        props: true,
        meta: { shopOnly: true }
      },
      {
        path: 'chapters',
        name: 'chapters',
        component: () => import('../views/content/StandaloneChapterView.vue'),
        meta: { shopOnly: true }
      },
      // 业务规则书查询（用户 2026-12-18）：内置《业务规则书》只读查阅——先展示章节目录，点章节看正文，支持模糊查询。
      // 与内容创作其余条目同权限：仅店家（含管理员），玩家敲 URL 被守卫挡回玩家首页。
      {
        path: 'rule-book',
        name: 'rule-book',
        component: () => import('../views/rulebook/RuleBookView.vue'),
        meta: { shopOnly: true }
      },

      // 世界观管理（契约 §42.3 / §42.6）：店家自建、逐个授权同组店家；
      // 剧本创建 / 详情页负责挂载与快照展示。玩家敲 URL 被守卫挡回自己首页。
      {
        path: 'worldviews',
        name: 'worldviews',
        component: () => import('../views/worldview/WorldviewListView.vue'),
        meta: { shopOnly: true }
      },
      // 内容创作 · 人格：本地人格配置的完整 CRUD（仅店家含管理员；列表只看自己的）。
      {
        path: 'personas',
        name: 'personas',
        component: () => import('../views/content/PersonaListView.vue'),
        meta: { shopOnly: true }
      },

      {
        path: 'bookshelves',
        name: 'bookshelves',
        component: () => import('../views/shelf/BookshelfListView.vue'),
        meta: { shopOnly: true }
      },
      {
        path: 'bookshelves/:bookshelfId',
        name: 'bookshelf-detail',
        component: () => import('../views/shelf/BookshelfDetailView.vue'),
        props: true,
        meta: { shopOnly: true }
      },
      {
        path: 'shares',
        name: 'shares',
        component: () => import('../views/shelf/ShareInboxView.vue'),
        meta: { shopOnly: true }
      },

      {
        path: 'npc-characters',
        name: 'npc-list',
        component: () => import('../views/character/NpcListView.vue'),
        meta: { shopOnly: true }
      },
      {
        path: 'npc-characters/:characterId',
        name: 'npc-detail',
        component: () => import('../views/character/NpcDetailView.vue'),
        props: true,
        meta: { shopOnly: true }
      },

      {
        path: 'maps',
        name: 'maps',
        component: () => import('../views/map/MapListView.vue'),
        meta: { shopOnly: true }
      },
      {
        path: 'maps/:mapId',
        name: 'map-detail',
        component: () => import('../views/map/MapDetailView.vue'),
        props: true,
        meta: { shopOnly: true }
      },

      {
        path: 'buildings',
        name: 'buildings',
        component: () => import('../views/building/BuildingListView.vue'),
        meta: { shopOnly: true }
      },
      {
        path: 'buildings/:buildingId',
        name: 'building-detail',
        component: () => import('../views/building/BuildingDetailView.vue'),
        props: true,
        meta: { shopOnly: true }
      },

      // —— 店家侧 · 战役管理（页面文件归 fe-content / task-30，路由条目由本文件统一持有）——
      {
        path: 'campaigns',
        name: 'campaign-list',
        component: () => import('../views/campaign/shop/CampaignListView.vue'),
        meta: { shopOnly: true }
      },
      // 静态段写在参数段前面：`/campaigns/history` 不该落进 `:campaignId`
      {
        path: 'campaigns/history',
        name: 'campaign-history',
        component: () => import('../views/campaign/shop/CampaignHistoryView.vue'),
        meta: { shopOnly: true }
      },
      /**
       * 战役桌面（契约 **§54.10**）：`/campaigns/:id` 从「详情」改成**桌面**——
       * 当前回合行动者所在地图（批次 85 起默认；找不到回退当前进度章节）+ 全部角色 +
       * 回合条 + 行动面板 + 行动记录。
       *
       * 原详情（成员 / 场次 / 出勤 / 结束取消）**原样**迁到 `:campaignId/manage`（下面那条），
       * 一处代码都没删——只是换了地址，并把「桌面」插在前面成为详情页的默认落点。
       */
      {
        path: 'campaigns/:campaignId',
        name: 'campaign-board',
        component: () => import('../views/campaign/CampaignWorkbenchView.vue'),
        props: true,
        meta: { shopOnly: true }
      },
      /**
       * **新版战役桌面**（用户 2026-12-12）：与老桌面 `campaigns/:campaignId` **并列**存在，
       * 各自独立入口（老版入口一个都没删）。用户口径第 7 条：新版不覆盖老版，
       * 待用户对比满意后再考虑下线老版。
       */
      {
        path: 'campaigns/:campaignId/desktop',
        name: 'campaign-board-v2',
        component: () => import('../views/campaign/CampaignWorkbenchView.vue'),
        props: true,
        meta: { shopOnly: true, fullScreen: true }
      },
      {
        path: 'campaigns/:campaignId/manage',
        name: 'campaign-manage',
        component: () => import('../views/campaign/shop/CampaignDetailView.vue'),
        props: true,
        meta: { shopOnly: true }
      },
      // 战役角色卡（契约 §18）：店家放自己名下的 NPC 卡 + 启停
      {
        path: 'campaigns/:campaignId/characters',
        name: 'campaign-characters',
        component: () => import('../views/campaign/shop/CampaignCharactersView.vue'),
        props: true,
        meta: { shopOnly: true }
      },
      // AI 待审队列（契约 §46.8）：托管配置 / 决策详情 / 通过 / 打回 / 代打 / 恢复 / 回滚；
      // 异议是玩家动作，本页只显示。**店家 / 管理员专属**（玩家敲 URL 被守卫挡回自己首页）。
      {
        path: 'campaigns/:campaignId/ai-review',
        name: 'campaign-ai-review',
        component: () => import('../views/campaign/shop/CampaignAiReviewView.vue'),
        props: true,
        meta: { shopOnly: true }
      },

      // 价格表（契约 §32.8）：店家维护自己的价格、管理员可切换 SHOP 账号。
      // `shopOnly` = SHOP_OR_ADMIN（管理员算店家），玩家敲 URL 被挡回自己首页。
      {
        path: 'shop-prices',
        name: 'shop-prices',
        component: () => import('../views/trade/ShopPriceView.vue'),
        meta: { shopOnly: true }
      },

      // —— 玩家侧（§14.2 / §14.3 玩家侧）：登录即可，无角色互斥标记 ——
      {
        path: 'my-characters',
        name: 'my-characters',
        component: () => import('../views/character/MyCharacterListView.vue')
      },
      /**
       * 玩家角色卡详情（批次 104 / 契约 §96）：与 NPC 详情同款版式（立绘 / 描述列表 / 六上限 /
       * 已装备 / 有效属性 / 编辑角色信息 / 启停 / 转让）。列表点角色名或操作列进入。
       * 静态段 my-characters 必须排在它前面，否则不被参数段吞掉的风险与 campaigns 同理。
       */
      {
        path: 'my-characters/:characterId',
        name: 'my-character-detail',
        component: () => import('../views/character/MyCharacterDetailView.vue'),
        props: true
      },
      {
        path: 'my-campaigns',
        name: 'my-campaigns',
        component: () => import('../views/campaign/MyCampaignView.vue')
      },
      {
        path: 'my-campaigns/history',
        name: 'my-campaign-history',
        component: () => import('../views/campaign/MyCampaignHistoryView.vue')
      },
      /**
       * **玩家侧的战役桌面**（契约 **§54.10**）：同一个 `CampaignWorkbenchView`，
       * 由页面按**路由名**切换成玩家模式——右侧行动面板只在自己的角色轮到行动时可用，
       * 管理区（成员 / 场次 / 托管）入口不出现。
       *
       * 静态段 `my-campaigns/history` 必须排在它前面（上面那条），否则 `/my-campaigns/history`
       * 会落进 `:campaignId`。
       */
      {
        path: 'my-campaigns/:campaignId',
        name: 'my-campaign-board',
        component: () => import('../views/campaign/CampaignWorkbenchView.vue'),
        props: true
      },
      /**
       * **玩家侧新版战役桌面**（用户 2026-12-12 第 7 条）：与 `my-campaigns/:campaignId` 并列。
       * 静态段 `my-campaigns/history` 已排在前面，不会被参数段吞掉。
       */
      {
        path: 'my-campaigns/:campaignId/desktop',
        name: 'my-campaign-board-v2',
        component: () => import('../views/campaign/CampaignWorkbenchView.vue'),
        props: true,
        meta: { fullScreen: true }
      },
      // 我的仓库（契约 §31.8）：玩家仓库存放「店家 / 管理员发放」的物品，
      // 玩家把物品「取出到卡」。**每玩家一个仓库**，店家 / 管理员没有，所以 `playerOnly`。
      {
        path: 'my-warehouse',
        name: 'my-warehouse',
        component: () => import('../views/warehouse/MyWarehouseView.vue'),
        meta: { playerOnly: true }
      },
      // 商店（契约 §32.8）：玩家浏览本组可买物品 / 购买；购买**只动仓库**。
      // 店家 / 管理员没有仓库、也不参与买卖，所以 `playerOnly`。
      {
        path: 'shop',
        name: 'shop',
        component: () => import('../views/trade/ShopView.vue'),
        meta: { playerOnly: true }
      },
      /**
       * 技能天赋商城（契约 **§68.7 / §68.9**）：玩家用货币买技能 / 天赋，买到的进「我已拥有」
       * 再由玩家自己授予到自己的卡。4 个端点全是 `hasRole('PLAYER')`，店家 / 管理员调回 `40300`，
       * 所以这里 `playerOnly`（与 `/shop` 同一理由：店家没有仓库、不参与买卖）。
       */
      {
        path: 'ability-shop',
        name: 'ability-shop',
        component: () => import('../views/ability/AbilityShopView.vue'),
        meta: { playerOnly: true }
      },
      // 交易（契约 §32.8）：玩家间 P2P 发起 / 待确认 / 记录；非玩家调用交易端点回 40300。
      {
        path: 'trades',
        name: 'trades',
        component: () => import('../views/trade/TradeView.vue'),
        meta: { playerOnly: true }
      },

      {
        path: 'admin/shops',
        /**
         * 这一页已经扩成「账号管理」，`/admin/users` 是更贴切的名字，但**不能把旧路径换掉**：
         * `frontend/e2e/smoke.mjs` 的「非管理员访问 /admin/shops 被路由守卫挡回」正是走旧路径，
         * 换成新路径后那次访问会落到兜底重定向——断言照样通过，但守卫其实没被验到（空转通过）。
         * 所以：保留旧路径为规范路径 + `alias` 双通；菜单指向 `/admin/shops`（高亮才对得上）。
         */
        alias: '/admin/users',
        name: 'admin-shops',
        component: () => import('../views/admin/AdminShopView.vue'),
        meta: { adminOnly: true }
      },

      // 物品定义（契约 §26.2 / §26.5 ；**§53.3 / §53.5 下放给店家**）：
      // 4 个写端点 `SHOP_OR_ADMIN`，但店家只能改 / 启停**自己创建的**物品（`creatorId = 当前用户 userId`，
      // 否则 `40302`）；`creatorId = null` 的历史物品只有管理员能维护。读列表仍是登录即可（默认只返回启用项）。
      // 所以这里是 `shopOnly`（店家 / 管理员可进）；**玩家敲 URL 会被守卫挡回玩家首页**。
      {
        path: 'items',
        name: 'items',
        component: () => import('../views/item/ItemListView.vue'),
        meta: { shopOnly: true }
      },

      /**
       * 天赋定义（契约 **§36.3 / §68.3 / §68.9**）：从「基础数据维护」页第四页签**提级**成独立页。
       *
       * 为什么独立：`/admin/base-data` 是 `adminOnly`（店家进不去），而 §68.1 要求店家能维护技能 / 天赋。
       * 权限与物品定义同形（§68.3）：读 = 登录即可但**按组过滤**（§68.4）；写 = `SHOP_OR_ADMIN` 且
       * 店家只能改自己创建的（`40302`）。所以这里是 `shopOnly`——玩家敲 URL 被守卫挡回玩家首页。
       */
      {
        path: 'talents',
        name: 'talents',
        component: () => import('../views/talent/TalentListView.vue'),
        meta: { shopOnly: true }
      },

      // 技能定义（契约 §36.3 / §68.3 / §68.9）：与天赋页同一口径、同一套端点形态（`/api/skills`）。
      {
        path: 'skills',
        name: 'skills',
        component: () => import('../views/skill/SkillListView.vue'),
        meta: { shopOnly: true }
      },

      /**
       * 增减益定义（契约 **§70.3 / §70.5 / §70.10**）。
       *
       * 权限与物品 / 技能 / 天赋定义**逐行同构**（§70.3 照 §68.3 / §68.4）：读 = 登录即可但按组过滤
       * （范围外与不存在都 `40432`）；写 = `SHOP_OR_ADMIN` 且店家只能改自己创建的（`40302`），
       * `creatorId` 为空的历史定义只有管理员能动。所以这里是 `shopOnly`——
       * 玩家敲 URL 会被守卫挡回玩家首页。
       */
      {
        path: 'buffs',
        name: 'buffs',
        component: () => import('../views/buff/BuffListView.vue'),
        meta: { shopOnly: true }
      },

      // 玩家仓库（契约 §53.4 / §53.5）：店家侧「本组全部玩家」名单 + 行上「仓库」弹窗
      // （复用 `StaffWarehouseDialog`：读摘要 / 调容量 / 发放，组闸在后端：跨组 40925、组停用 40902）。
      // 菜单只在店家出现；玩家敲 URL 被守卫挡回自己首页。**保留**「战役详情 → 成员行 → 仓库」入口。
      {
        path: 'player-warehouses',
        name: 'player-warehouses',
        component: () => import('../views/warehouse/ShopPlayerWarehouseView.vue'),
        meta: { shopOnly: true }
      },

      // 店家分组（契约 §29.3 / §29.7）：管理员专属 CRUD；
      // 注册页 / 建店家的「组必选」下拉分别走匿名 `/api/shop-groups` 与管理员 `/api/admin/shop-groups`。
      {
        path: 'admin/groups',
        name: 'admin-groups',
        component: () => import('../views/admin/AdminGroupView.vue'),
        meta: { adminOnly: true }
      },

      // 基础数据维护（契约 §35.4）：管理员专属；**五个页签** = 字典码值 / 种族 / 职业 /
      // 职业曲线 / 格类型体力（§50 、§59 各加一个）。
      // 天赋 / 技能两个页签已**搬出**成独立页 `/talents`、`/skills`（§68.9），本页不再承载它们。
      {
        path: 'admin/base-data',
        name: 'admin-base-data',
        component: () => import('../views/admin/BaseDataView.vue'),
        meta: { adminOnly: true }
      },

      /**
       * **我的授权**（契约 **§87** / D112 后端 + D113 本页 + D114 收紧角色）：店家（含管理员）
       * 自助查看「我同意过哪些第三方客户端」并解除授权。
       *
       * **`shopOnly`**（批次 92 / D114 修正，原来不标角色 meta）：
       * MCP 的每个工具第一行都是 `assertShopRole()`（`McpTools` / `McpCreateTools`），
       * 玩家拿到的令牌调不出任何工具 → 玩家没有「授权」这件事。后端
       * `/api/oauth/my-authorizations/**` 也同步收紧为 `SHOP_OR_ADMIN`（玩家 → `40300`）。
       * 三处必须同一口径：后端 `@PreAuthorize`、本路由 `shopOnly`、`AppLayout` 的入口 `v-if`。
       * （前端守卫不是安全边界，只是省一次必然 40300 的请求——真正的闸门在后端。）
       *
       * 入口在个人菜单（`AppLayout` 的 `el-header`，「修改密码」与「个人资料」之间）——
       * 与「修改密码」并列是用户 2026-11-10 拍板的：两个都是「我这个账号」的事。
       */
      {
        path: 'my-authorizations',
        name: 'my-authorizations',
        component: () => import('../views/auth/MyAuthorizationsView.vue'),
        meta: { shopOnly: true }
      },

      /**
       * 管理员 · OAuth 客户端管控（契约 **§87** / D112 后端 + D113 本页）。
       *
       * `adminOnly` 不是 `shopOnly`：后端 4 个端点一律 `hasRole('ADMIN')`（`OAuthAdminController`
       * 类注释写了为什么不用 `SHOP_OR_ADMIN`——店家能禁用第三方客户端是不该有的能力）。
       * 所以店家 / 玩家敲 URL 会被守卫挡回自己首页，菜单项也只给 `audience: 'admin'`。
       */
      {
        path: 'admin/oauth-clients',
        name: 'admin-oauth-clients',
        component: () => import('../views/admin/OAuthClientsView.vue'),
        meta: { adminOnly: true }
      },
      // 运营管理 · AI中心配置（页面 / PUT 仅管理员；平台级单行连接，所有管理员与店家共用；Token 永不回显）。
      {
        path: 'admin/ai-center-config',
        name: 'admin-ai-center-config',
        component: () => import('../views/admin/AiCenterConfigView.vue'),
        meta: { adminOnly: true }
      }
    ]
  },

  // 兜底：认不出的路径回首页（首页自己会按登录态再分流）
  { path: '/:pathMatch(.*)*', redirect: '/' }
]

export const router = createRouter({
  history: createWebHistory(),
  routes
})

/**
 * 守卫：**未登录先去登录页**（带回跳地址）；角色不对再挡一道。
 * 令牌是 localStorage 里的字符串，所以这里只看有没有——**真正的权限由后端判**
 * （§14.1 的读收紧落在 `@PreAuthorize(SHOP_OR_ADMIN)`），前端守卫只是省一次必然 40300 的请求，
 * **不是安全边界**。
 */
router.beforeEach(async (to) => {
  if (to.meta.public) {
    return true
  }
  if (!auth.isLoggedIn.value) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  if (!auth.state.ready) {
    await auth.refreshMe()
  }
  // ⚠️ `refreshMe()` 可能**刚把失效令牌清掉**（后端 401 → client.ts 清 localStorage）。
  // 这里必须**重判一次**：2026-10-11 独立验证者实测发现，少这一次重判，
  // 拿着垃圾令牌**首次**导航会被放行到受保护页面（停在 /scenarios 显示一句 40100），要第二次导航才回登录页。
  if (!auth.isLoggedIn.value) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  // 玩家敲店家专属 URL → 挡回他自己的首页（**不只是隐藏菜单**）。
  if (to.meta.shopOnly && isPlayer()) {
    return { path: PLAYER_HOME }
  }
  // 店家 / 管理员敲玩家专属 URL（如 `/my-warehouse`）→ 挡回自己的首页：仓库是「每玩家一个」，
  // 他们没有自己的仓库（§31.1 / §31.3：非 PLAYER 调仓库端点回 40300）。
  if (to.meta.playerOnly && !isPlayer()) {
    return { path: homeOf() }
  }
  if (to.meta.adminOnly && !auth.isAdmin.value) {
    // 店家 → 它的首页（`/scenarios`）；玩家 → 玩家首页
    return { path: homeOf() }
  }
  return true
})
