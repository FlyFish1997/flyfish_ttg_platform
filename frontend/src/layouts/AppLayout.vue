<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { auth } from '../stores/auth'
import { dict } from '../stores/dict'
import { aiCenterConfig } from '../stores/aiCenterConfig'
import ChangePasswordDialog from '../views/auth/ChangePasswordDialog.vue'
import ProfileDialog from '../views/auth/ProfileDialog.vue'

/** 菜单可见性口径（`docs/接口契约.md` §14.1 权限矩阵 + §14.6 裁定）。 */
type MenuAudience =
  /** `SHOP_OR_ADMIN`：管理员算店家（跨表决策 24）。 */
  | 'shop'
  /** 仅 `ADMIN`。 */
  | 'admin'
  /** 仅 `PLAYER`。 */
  | 'player'
  /** 任何已登录用户（本布局只在登录后渲染）。 */
  | 'login'

interface MenuItem {
  /** 菜单项的 index 就是它的路径**前缀**：`/maps` 同时高亮 `/maps/{id}`。 */
  index: string
  label: string
  audience: MenuAudience
}

/** 菜单分组：侧栏按组渲染，组标题来自 `title`（窄屏横排时退回平铺，见模板）。 */
interface MenuGroup {
  title: string
  items: MenuItem[]
}

/**
 * 菜单表（用户 2026-11-21 拍板：**按用途归成六组**）。
 *
 * 口径没动，仍以 §14.1 权限矩阵 + §14.6 裁定为准：§14.1 把剧本/章节/NPC/地图/建筑/书架/分享
 * **全部收紧为 `SHOP_OR_ADMIN`**，玩家名下只剩自己的几项；§14.6 裁定「我的角色卡」用 `login`
 * ——玩家卡「玩家与店家都能建」（task-26），只给玩家看会让店家找不到自己建的卡；而
 * 「我的战役 / 历史对局」仍是 `player`（店家不会是成员）。
 *
 * 分组**只改显示**：某组在当前角色下一条都不剩时，整组标题也不渲染（见 {@link menuGroups}）。
 */
const MENU_GROUPS: MenuGroup[] = [
  // —— 第 1 组：内容创作。剧本 / 章节 / 世界观 / NPC 角色卡 / 书架 / 地图 / 建筑 / 别人分享的剧本 ——
  {
    title: '内容创作',
    items: [
      { index: '/scenarios', label: '剧本', audience: 'shop' },
      { index: '/chapters', label: '独立章节', audience: 'shop' },
      // 世界观管理（契约 §42.6）：店家自建的纯文本世界观；剧本可挂载，首次发布后冻结。
      { index: '/worldviews', label: '世界观', audience: 'shop' },
      // 人格：内容创作里的本地 AI 人格配置（仅店家含管理员；列表只看自己的）。
      { index: '/personas', label: '人格', audience: 'shop' },
      { index: '/bookshelves', label: '书架', audience: 'shop' },
      // 用户 2026-12-19：NPC 角色卡从「角色与仓库」移到「内容创作」。
      { index: '/npc-characters', label: 'NPC 角色卡', audience: 'shop' },
      { index: '/maps', label: '地图', audience: 'shop' },
      { index: '/buildings', label: '建筑', audience: 'shop' },
      { index: '/shares', label: '别人分享给我的', audience: 'shop' }
    ]
  },
  // —— 第 2 组：角色与仓库。玩家 / 店家的卡，加上玩家自己的仓库 ——
  {
    title: '角色与仓库',
    items: [
      { index: '/my-characters', label: '我的角色卡', audience: 'login' },
      // 我的仓库（契约 §31.8）：**仅玩家**——每玩家一个仓库，店家 / 管理员没有自己的，
      // 他们看玩家的仓库走「玩家仓库」「战役成员」行上的「仓库」弹窗。
      { index: '/my-warehouse', label: '我的仓库', audience: 'player' }
    ]
  },
  // —— 第 3 组：战役。店家管战役 / 历史战役，玩家进自己的战役 / 历史对局 ——
  {
    title: '战役',
    items: [
      { index: '/campaigns', label: '战役管理', audience: 'shop' },
      { index: '/campaigns/history', label: '历史战役', audience: 'shop' },
      { index: '/my-campaigns', label: '我的战役', audience: 'player' },
      { index: '/my-campaigns/history', label: '历史对局', audience: 'player' }
    ]
  },
  // —— 第 4 组：定义与价格。物品 / 技能 / 天赋 / 增减益四类定义 + 价格表 ——
  // 四类定义的归属口径一致（§53.3 / §68.3 / §70.3）：店家只能维护自己创建的，管理员不限；
  // 玩家敲 URL 会被 `shopOnly` 守卫挡回玩家首页。
  {
    title: '定义与价格',
    items: [
      // 物品定义（契约 §53.5）：**下放给店家**——写权限按创建者归属（历史物品 `creatorId = null`
      // 只有管理员能动）。
      { index: '/items', label: '物品定义', audience: 'shop' },
      // 技能 / 天赋定义（契约 §68.1 / §68.9）：从「基础数据维护」页提级成两个独立页。
      { index: '/skills', label: '技能', audience: 'shop' },
      { index: '/talents', label: '天赋', audience: 'shop' },
      // 增减益定义（契约 §70.3 / §70.10）。
      { index: '/buffs', label: '增减益', audience: 'shop' },
      // 价格表（契约 §32.8）：店家维护自己的价格；管理员进同一页可切换 SHOP 账号。
      { index: '/shop-prices', label: '价格表', audience: 'shop' }
    ]
  },
  // —— 第 5 组：运营管理。店家的玩家仓库名单 / 业务规则书 + 管理员的后台四项 ——
  {
    title: '运营管理',
    items: [
      // 玩家仓库（契约 §53.4 / §53.5）：店家侧「本组全部玩家」名单，行上「仓库」弹窗复用
      // `StaffWarehouseDialog`（调容量 / 发放）。与「战役详情 → 成员行 → 仓库」两个入口并存。
      { index: '/player-warehouses', label: '玩家仓库', audience: 'shop' },
      // 业务规则书查询（用户 2026-12-18）：只读查阅现行规则手册；用户 2026-12-19 起归入运营管理。
      { index: '/rule-book', label: '业务规则书', audience: 'shop' },
      // 账号管理（路径保持 `/admin/shops`，同一路由另有别名 `/admin/users`，见 router）：
      // 用户 2026-11-21 的分组清单里没点名它，但它是既有入口（**不能丢**），归到本组——
      // 与「店家分组」同属账号 / 组织维护。
      { index: '/admin/shops', label: '账号管理', audience: 'admin' },
      // 店家分组（契约 §29.3 / §29.7）：管理员专属 CRUD；账号管理里「改组」是它的唯一消费方。
      { index: '/admin/groups', label: '店家分组', audience: 'admin' },
      // 基础数据维护（契约 §35.4）：管理员专属；字典码值 / 种族 / 职业 / 职业曲线 / 格类型体力
      // **五个页签**（§50 、§59 各加一个页签；天赋 / 技能已提级成 `/skills`、`/talents`，§68.9）。
      { index: '/admin/base-data', label: '基础数据维护', audience: 'admin' },
      // AI 中心配置：页面 / PUT 仅管理员；配置为平台级单行连接，所有管理员与店家同步共用。
      { index: '/admin/ai-center-config', label: 'AI中心配置', audience: 'admin' },
      // OAuth 客户端管控（契约 §87 / D112 后端 + D113 本页）：管理员专属。
      // **为什么必须在菜单里**：本页 4 个端点全是 hasRole('ADMIN')，而「界面做完了但用户到不了」
      // 正是批次 90 栽过的坑（D113 的由来）——只留 URL 可访问等于同样的错再犯一次。
      { index: '/admin/oauth-clients', label: 'OAuth 客户端', audience: 'admin' }
    ]
  },
  // —— 第 6 组：商城与交易。玩家买东西的三条入口（§32.8 / §68.7）——
  // 店家 / 管理员没有仓库、也不参与买卖，所以本组三项都是 `player`。
  {
    title: '商城与交易',
    items: [
      { index: '/shop', label: '商店', audience: 'player' },
      { index: '/trades', label: '交易', audience: 'player' },
      // 技能天赋商城（契约 §68.7 / §68.9）：玩家用货币买技能 / 天赋 → 进「我已拥有」→ 自己授予到卡
      // （批次 106 / §98.2 起由「我的待授予」改名：一份凭据可以授予多张卡）。
      { index: '/ability-shop', label: '技能天赋商城', audience: 'player' }
    ]
  }
]

const route = useRoute()
const router = useRouter()

/**
 * 玩家判定。`stores/auth` 只导出 `isShop` / `isAdmin`（`src/stores/**` 是冻结契约，我不越界加 `isPlayer`）：
 * `USER_TYPE` 只有 PLAYER / SHOP / ADMIN 三个码值，所以「**已登录** 且 不是店家(含管理员)」**等价于** PLAYER。
 */
const isPlayer = computed(() => auth.state.user !== null && !auth.isShop.value)

/** 单项可见性（§14.1 + §14.6 口径）。 */
function isVisible(m: MenuItem): boolean {
  if (m.audience === 'admin') {
    return auth.isAdmin.value
  }
  if (m.audience === 'shop') {
    // 「管理员是特殊的店家」（跨表决策 24）：一律用 isShop，别在别处写 `=== 'SHOP'`
    return auth.isShop.value
  }
  if (m.audience === 'player') {
    return isPlayer.value
  }
  // 'login'：本布局只在登录后渲染，进来就是已登录
  return true
}

/**
 * 分组后的菜单（宽屏侧栏渲染它）。
 *
 * 先过滤再丢空组：**空组连标题一起不渲染**——否则玩家会看到「运营管理」这种一个字都不属于他的标题。
 */
const menuGroups = computed(() =>
  MENU_GROUPS.map((g) => ({ title: g.title, items: g.items.filter(isVisible) })).filter(
    (g) => g.items.length > 0
  )
)

/** 平铺版：窄屏（横排）退回平铺，高亮计算（{@link activeMenu}）也用它。 */
const menus = computed(() => menuGroups.value.flatMap((g) => g.items))

/**
 * 高亮 = **最长前缀匹配**。只取 path 第一段会漏掉 `/admin/shops` 这种两级路径（永远不高亮），
 * 也会把 `/bookshelves/{id}` 之外的同名兄弟路径搞混。
 */
const activeMenu = computed(() => {
  const path = route.path
  const hit = menus.value
    .filter((m) => path === m.index || path.startsWith(`${m.index}/`))
    .sort((a, b) => b.index.length - a.index.length)[0]
  return hit?.index ?? path
})

/** 窄屏：改成竖排（侧栏在上、内容在下），否则 216px 侧栏会把内容挤得没法用。 */
const narrow = ref(false)
function syncNarrow(): void {
  narrow.value = window.innerWidth < 768
}

onMounted(() => {
  syncNarrow()
  window.addEventListener('resize', syncNarrow)
  // 字典是全站共用的枚举文案（约定 6：不写死在代码里），进主布局时拉一次
  void dict.load()
  // 平台级 AI 中心配置状态跨页共享（店家 / 管理员均可读四项非敏感视图）；进入主布局回源一次，其他身份清空缓存。
  if (auth.isShop.value) {
    void aiCenterConfig.refresh()
  } else {
    aiCenterConfig.reset()
  }
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', syncNarrow)
})

/**
 * 全屏桌面（用户 2026-12-12 第 1 条）：「战术桌面」类页面要求**全屏展示**，
 * 所以路由可以标 `meta.fullScreen`；命中时本布局隐藏左侧菜单与顶部身份栏，
 * 由页面自己画「收起桌面」按钮退回列表页（不改路由守卫、不改权限口径）。
 *
 * 为什么做成布局级开关而不是「页面自己 position: fixed 盖住」：
 * 盖住的做法会让底下的菜单仍然占位、滚动条打架，且浏览器前进 / 后退时状态不一致。
 */
const fullScreen = computed(() => route.meta.fullScreen === true)
const layoutDirection = computed<'horizontal' | 'vertical'>(() => (narrow.value ? 'vertical' : 'horizontal'))
const asideWidth = computed(() => (narrow.value ? '100%' : '216px'))
const menuMode = computed<'horizontal' | 'vertical'>(() => (narrow.value ? 'horizontal' : 'vertical'))

// 名字与角色文案在脚本里算好：模板里少一层 `user.xxx` 的收窄，类型上更稳
const displayName = computed(
  () => auth.state.user?.nickname ?? auth.state.user?.loginName ?? '未登录'
)
const userTypeLabel = computed(() => dict.label('USER_TYPE', auth.state.user?.userType))

/**
 * 登出（契约 §22.1 / D8）：**先调 `POST /api/auth/logout`、再清本地**——
 * 只清本地的话服务端那个令牌仍然有效（无状态 JWT 的固有缺口，本批补的就是这个触发点）。
 * `auth.logout()` 无论成功还是 401 都会清本地，所以这里只管接着把人送回登录页。
 */
async function onLogout(): Promise<void> {
  await auth.logout()
  void router.push('/login')
}

/** 「修改密码」弹窗（契约 §22.1 / D8）。 */
const showChangePassword = ref(false)

/**
 * 「个人资料」弹窗（契约 §48.3）。
 *
 * 入口放在「修改密码」与「退出登录」之间：前两个都改"我这个账号"，最后一个是离开。
 * 保存成功后弹窗自己刷新 auth store 的用户对象，所以这里**不需要**做任何收尾——
 * 顶部身份栏的昵称会自动重新渲染（{@link displayName} 读的就是 `auth.state.user`）。
 */
const showProfile = ref(false)

/**
 * 改密成功 = 后端 `token_version + 1` = **全部设备（含当前会话）的令牌都失效**，
 * `auth.changePassword()` 已经把本地登出态清干净，这里只负责把人送回 `/login`。
 */
function onPasswordChanged(): void {
  void router.push('/login')
}

/**
 * 「我的授权」入口（契约 §87 / D112 后端 + D113 本页）：**跳路由**，不做弹窗——
 * 它是一张列表页（生效中 + 已解除的行、每行一个「解除授权」），弹窗装不下表格也放不下二次确认。
 *
 * 用 `router.push` 而不是 `window.location`：同页布局（侧栏 / 顶栏）保留，回退可用浏览器后退。
 */
function goMyAuthorizations(): void {
  void router.push('/my-authorizations')
}
</script>

<template>
  <el-container class="layout" :direction="layoutDirection" :class="{ 'is-fullscreen': fullScreen }">
    <!-- 全屏桌面（用户 2026-12-12 第 1 条）：命中 route.meta.fullScreen 时整块侧栏不渲染，
         页面自己画「收起桌面」按钮离开。用 v-if 而不是 CSS 隐藏：隐藏后侧栏仍占位，画布算出来的可用高度会偏小。 -->
    <el-aside v-if="!fullScreen" :width="asideWidth" class="aside">
      <div class="brand">flyfish_ttg_platform</div>
      <!-- `data-testid` 给端到端脚本用：`el-sub-menu` 会再渲染出嵌套的 `.el-menu--inline`，
           冒烟里 `page.locator('.el-menu')` 会命中 6 个元素（strict mode 报错），根菜单必须有稳定选择器。 -->
      <!--
        批次 153（用户 2026-12-07 第 9 条）：`unique-opened` = **同时只展开一个大类**。
        点开第二个大类时 Element Plus 会自动收起上一个；当前页所在的大类由 `default-activate`
        在挂载时展开，仍然只会有它一个。
      -->
      <el-menu
        :default-active="activeMenu"
        :mode="menuMode"
        unique-opened
        router
        class="menu"
        data-testid="app-menu"
      >
        <!--
          窄屏（`.el-menu--horizontal`）**退回平铺**：横排模式只认 `.el-menu > li`，
          分组的 `<li>` 里再套一层 `<ul>` 会被压成两列，反而更难用。
        -->
        <template v-if="narrow">
          <el-menu-item v-for="m in menus" :key="m.index" :index="m.index">{{ m.label }}</el-menu-item>
        </template>
        <!--
          宽屏（竖排）按六组**折叠**渲染（用户 2026-11-21 拍板：分组默认折叠）：
          `el-sub-menu` 的标题就是分组名，默认全部收起；点标题展开 / 收起。

          当前页所在的那一组由 Element Plus 在挂载时自动展开（`initMenu` 会打开
          `default-active` 的父级）——否则高亮项自己藏在收起的组里，用户找不到"我在哪"。
        -->
        <template v-else>
          <el-sub-menu v-for="g in menuGroups" :key="g.title" :index="`group:${g.title}`">
            <template #title>{{ g.title }}</template>
            <el-menu-item v-for="m in g.items" :key="m.index" :index="m.index">{{ m.label }}</el-menu-item>
          </el-sub-menu>
        </template>
      </el-menu>
    </el-aside>

    <!--
      ⚠️ 内层容器**必须始终 vertical**：它装的是 `el-header` + `el-main`。
      2026-10-11 用户验收时发现：这里原来绑了 `layoutDirection`，宽屏（非窄屏）时它是 **horizontal**，
      于是 header 被摆成「侧栏与内容之间的一列」，身份与退出按钮垂直居中地漂在页面左侧中部——
      看起来像是跑到了左下角。外层容器才需要按窄屏切 horizontal/vertical。
    -->
    <el-container direction="vertical">
      <el-header v-if="!fullScreen" class="header">
        <span class="who">
          <span class="name" data-testid="header-nickname">{{ displayName }}</span>
          <!-- 枚举中文一律走字典（约定 6）；USER_TYPE = PLAYER 玩家 / SHOP 店家 / ADMIN 管理员 -->
          <el-tag v-if="auth.state.user" size="small" type="info">{{ userTypeLabel }}</el-tag>
        </span>
        <!--
          「修改密码」「我的授权」「个人资料」都只改 / 只看自己这个账号；「退出登录」是离开，排最后。
          （「我的授权」是用户 2026-11-10 拍板放进这一组的：解除授权同样是「我这个账号」的事，
          排在「修改密码」之后、个人资料之前。）
        -->
        <el-button v-if="auth.isLoggedIn.value" link type="primary" @click="showChangePassword = true">
          修改密码
        </el-button>
        <!--
          我的授权（契约 §87 / D112 后端 + D113 本页）：**跳路由、不是弹窗**——
          它是一张列表页（含已解除的行、每行有「解除授权」动作），塞进弹窗会装不下表格。

          ⚠️ **只给店家（含管理员）看**（批次 92 / D114 修正）：MCP 的每个工具第一行都是
          `assertShopRole()`，玩家拿到的令牌调不出任何工具——给玩家一个「我的授权」入口，
          他授权完会以为系统坏了（用户 2026-11-10 实机截图发现玩家顶栏有它）。
          路由 `/my-authorizations` 同步标 `shopOnly`，玩家敲 URL 会被挡回玩家首页。
        -->
        <el-button
          v-if="auth.isLoggedIn.value && auth.isShop.value"
          link
          type="primary"
          data-testid="header-my-authorizations"
          @click="goMyAuthorizations"
        >
          我的授权
        </el-button>
        <!-- 个人资料（契约 §48.3，批次 41 · D68）：位置就在「修改密码」与「退出登录」之间 -->
        <el-button v-if="auth.isLoggedIn.value" link type="primary" @click="showProfile = true">
          个人资料
        </el-button>
        <el-button v-if="auth.isLoggedIn.value" link type="primary" @click="onLogout">退出登录</el-button>
      </el-header>

      <el-main class="main">
        <router-view />
      </el-main>
    </el-container>

    <!-- 改密与登出是两件事：这里只挂弹窗，成功后由 `onPasswordChanged` 统一送 `/login` -->
    <ChangePasswordDialog v-model="showChangePassword" @changed="onPasswordChanged" />
    <!--
      个人资料（契约 §48.3，批次 41 · D68）：与改密**相反**，它不失效令牌，
      保存成功后弹窗自己刷新 auth store，顶部身份栏昵称就地变化——宿主不用接管任何事。
    -->
    <ProfileDialog v-model="showProfile" />
  </el-container>
</template>

<style scoped>
.layout {
  min-height: 100vh;
}
.aside {
  border-right: 1px solid var(--el-border-color-light);
  background: var(--el-fill-color-blank);
}
.brand {
  padding: 18px 20px;
  font-weight: 600;
  font-size: 16px;
  letter-spacing: 0.4px;
}
.menu {
  border-right: none;
  overflow-x: auto;
}
/* 分组标题（收起的六项）：加粗当"章标题"用，右侧箭头由 Element Plus 画 */
.menu :deep(.el-sub-menu__title) {
  font-weight: 600;
  letter-spacing: 0.3px;
}
.header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  /* 身份与退出放**右上角**（常规位置）：内容右对齐，不再被 space-between 推成一左一右 */
  justify-content: flex-end;
  gap: 12px;
  height: auto;
  min-height: 56px;
  padding: 8px 24px;
  background: var(--el-fill-color-blank);
  border-bottom: 1px solid var(--el-border-color-light);
}
.who {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.main {
  min-width: 0;
}
/* 全屏桌面：内容区留白收紧，画面尽量铺满（页面内部自己再排版）。 */
.layout.is-fullscreen .main {
  padding: 8px 10px;
}
</style>
