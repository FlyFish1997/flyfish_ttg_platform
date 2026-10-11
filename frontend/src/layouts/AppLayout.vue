<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { auth } from '../stores/auth'
import { dict } from '../stores/dict'

interface MenuItem {
  /** 菜单项的 index 就是它的路径**前缀**：`/maps` 同时高亮 `/maps/{id}`。 */
  index: string
  label: string
  /** 只有店家（含管理员）才用得上的功能——依据 `docs/接口契约.md` §2 各接口的权限列。 */
  shopOnly?: boolean
  /** 只有管理员（`hasRole('ADMIN')`）。 */
  adminOnly?: boolean
}

/**
 * 菜单表的角色口径来自契约的权限列：`/api/bookshelves/mine` 与 `/api/shares/mine` 要「店家 / 管理员」，
 * `/api/scenarios/mine`、`/api/chapters/mine`、`/api/npc-characters`、`/api/maps/mine`、
 * `/api/buildings/mine` 只要「登录用户」——所以后者对玩家也显示（藏起来反而让人找不到能看的页面）。
 */
const MENUS: MenuItem[] = [
  { index: '/scenarios', label: '剧本' },
  { index: '/chapters', label: '独立章节' },
  { index: '/bookshelves', label: '书架', shopOnly: true },
  { index: '/shares', label: '别人分享给我的', shopOnly: true },
  { index: '/npc-characters', label: 'NPC 角色卡' },
  { index: '/maps', label: '地图' },
  { index: '/buildings', label: '建筑' },
  // 路径保持 `/admin/shops`（同一路由另有别名 `/admin/users`，见 router）；
  // 页面本身已从「建店家」扩成「账号管理」= 列表 + 启停 + 建店家，所以文案跟着换。
  { index: '/admin/shops', label: '账号管理', adminOnly: true }
]

const route = useRoute()
const router = useRouter()

const menus = computed(() =>
  MENUS.filter((m) => {
    if (m.adminOnly) {
      return auth.isAdmin.value
    }
    if (m.shopOnly) {
      // 「管理员是特殊的店家」（跨表决策 24）：一律用 isShop，别在别处写 `=== 'SHOP'`
      return auth.isShop.value
    }
    return true
  })
)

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
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', syncNarrow)
})

const layoutDirection = computed<'horizontal' | 'vertical'>(() => (narrow.value ? 'vertical' : 'horizontal'))
const asideWidth = computed(() => (narrow.value ? '100%' : '216px'))
const menuMode = computed<'horizontal' | 'vertical'>(() => (narrow.value ? 'horizontal' : 'vertical'))

// 名字与角色文案在脚本里算好：模板里少一层 `user.xxx` 的收窄，类型上更稳
const displayName = computed(
  () => auth.state.user?.nickname ?? auth.state.user?.loginName ?? '未登录'
)
const userTypeLabel = computed(() => dict.label('USER_TYPE', auth.state.user?.userType))

function onLogout(): void {
  auth.logout()
  void router.push('/login')
}
</script>

<template>
  <el-container class="layout" :direction="layoutDirection">
    <el-aside :width="asideWidth" class="aside">
      <div class="brand">flyfish_prd</div>
      <el-menu :default-active="activeMenu" :mode="menuMode" router class="menu">
        <el-menu-item v-for="m in menus" :key="m.index" :index="m.index">{{ m.label }}</el-menu-item>
      </el-menu>
    </el-aside>

    <!--
      ⚠️ 内层容器**必须始终 vertical**：它装的是 `el-header` + `el-main`。
      2026-10-11 用户验收时发现：这里原来绑了 `layoutDirection`，宽屏（非窄屏）时它是 **horizontal**，
      于是 header 被摆成「侧栏与内容之间的一列」，身份与退出按钮垂直居中地漂在页面左侧中部——
      看起来像是跑到了左下角。外层容器才需要按窄屏切 horizontal/vertical。
    -->
    <el-container direction="vertical">
      <el-header class="header">
        <span class="who">
          <span class="name">{{ displayName }}</span>
          <!-- 枚举中文一律走字典（约定 6）；USER_TYPE = PLAYER 玩家 / SHOP 店家 / ADMIN 管理员 -->
          <el-tag v-if="auth.state.user" size="small" type="info">{{ userTypeLabel }}</el-tag>
        </span>
        <!-- 未登录态不给退出按钮：登录 / 注册页在布局之外，这里出现未登录只可能是令牌刚失效 -->
        <el-button v-if="auth.isLoggedIn.value" link type="primary" @click="onLogout">退出登录</el-button>
      </el-header>

      <el-main class="main">
        <router-view />
      </el-main>
    </el-container>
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
</style>
