import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

/**
 * 开发期用 **Vite 代理**把 /api 转给后端（127.0.0.1:8080）：
 * 浏览器看到的是同源请求，**根本不触发 CORS**——比配白名单更省事，也让前端不必知道后端地址。
 *
 * 生产形态（待做，见 docs/待办事项.md 的 D2/D3）另说：要么同源部署（前端产物交给后端静态目录），
 * 要么沿用后端已配的 CORS 白名单。**浏览器端真实跨域行为至今没在真浏览器里验过**（D3）。
 */
export default defineConfig({
  plugins: [vue()],
  server: {
    // 显式绑 IPv4：Vite 默认绑 `localhost`，在本机实测会只落到 IPv6（::1），
    // 于是 `http://127.0.0.1:5173` 拒连——冒烟脚本与 verifier 都用 IPv4 地址，必须钉死。
    host: '127.0.0.1',
    port: 5173,
    proxy: {
      '/api': {
        target: 'http://127.0.0.1:8080',
        changeOrigin: true
      }
    }
  },
  // `preview` 服务于**构建产物**（dist）。它**不继承** server.proxy——
  // 少这一份，preview 模式下 /api 会打在 5173 上拿 404，登录直接失败（实测踩过）。
  preview: {
    host: '127.0.0.1',
    port: 5173,
    proxy: {
      '/api': {
        target: 'http://127.0.0.1:8080',
        changeOrigin: true
      }
    }
  },
  build: {
    // 全量引入 Element Plus 会让主包偏大（实测 gzip 约 275 kB）。
    // 按需引入（unplugin-vue-components）是明确的优化项，本批先不引入新依赖换风险。
    chunkSizeWarningLimit: 1500
  }
})
