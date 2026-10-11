import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import { auth } from '../stores/auth'

declare module 'vue-router' {
  interface RouteMeta {
    /** 不需要登录（登录 / 注册）。 */
    public?: boolean
    /** 只有管理员能进（如「建店家账号」）。 */
    adminOnly?: boolean
  }
}

/**
 * 路由表。**布局是父路由**（`AppLayout`），页面都是它的子路由——
 * 这样导航栏只写一次，登录/注册页则在布局之外（不显示侧边菜单）。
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
      { path: '', redirect: '/scenarios' },

      { path: 'scenarios', name: 'scenarios', component: () => import('../views/content/ScenarioListView.vue') },
      {
        path: 'scenarios/:scenarioId',
        name: 'scenario-detail',
        component: () => import('../views/content/ScenarioDetailView.vue'),
        props: true
      },
      {
        path: 'chapters',
        name: 'chapters',
        component: () => import('../views/content/StandaloneChapterView.vue')
      },

      { path: 'bookshelves', name: 'bookshelves', component: () => import('../views/shelf/BookshelfListView.vue') },
      {
        path: 'bookshelves/:bookshelfId',
        name: 'bookshelf-detail',
        component: () => import('../views/shelf/BookshelfDetailView.vue'),
        props: true
      },
      { path: 'shares', name: 'shares', component: () => import('../views/shelf/ShareInboxView.vue') },

      {
        path: 'npc-characters',
        name: 'npc-list',
        component: () => import('../views/character/NpcListView.vue')
      },
      {
        path: 'npc-characters/:characterId',
        name: 'npc-detail',
        component: () => import('../views/character/NpcDetailView.vue'),
        props: true
      },

      { path: 'maps', name: 'maps', component: () => import('../views/map/MapListView.vue') },
      {
        path: 'maps/:mapId',
        name: 'map-detail',
        component: () => import('../views/map/MapDetailView.vue'),
        props: true
      },

      { path: 'buildings', name: 'buildings', component: () => import('../views/building/BuildingListView.vue') },
      {
        path: 'buildings/:buildingId',
        name: 'building-detail',
        component: () => import('../views/building/BuildingDetailView.vue'),
        props: true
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
 * 守卫：**未登录先去登录页**（带回跳地址）；管理员页面再挡一道。
 * 令牌是 localStorage 里的字符串，所以这里只看有没有——**真正的权限由后端判**，
 * 前端守卫只是省一次必然失败的请求，不是安全边界。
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
  if (to.meta.adminOnly && !auth.isAdmin.value) {
    return { path: '/scenarios' }
  }
  return true
})
