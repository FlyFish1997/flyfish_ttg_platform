package com.flyfish.prd.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 前后端分离必需：只放行白名单内的前端源（跨域形态，见契约 §17§3.1）。
 *
 * 两条口径都来自配置 / 冻结值，**不硬编码**：
 * 1. 白名单来自 `app.cors.allowed-origins`（环境变量 `APP_CORS_ALLOWED_ORIGINS`），
 *    新增前端域名**只改配置、不改代码**（用户约束 3；清单见 `docs/接口契约.md` §17）。
 * 2. 允许头**只列前端真正会发的两个非安全列表头**——`Authorization`（Bearer 令牌）与
 *    `Content-Type`（JSON body），见 `frontend/src/api/client.ts`。原来的 `"*"` 是
 *    「不用改配置就能跨域」的敞开状态，收紧后前端没有第三个非安全列表头可用。
 *    （`Accept` 是 CORS 安全列表头，浏览器预检**不会**把它列进
 *    `Access-Control-Request-Headers`，所以不能也不会写进白名单。）
 *
 * **不放行凭证**：前端令牌存在 localStorage、走 `Authorization` 头
 * （`frontend/src/api/client.ts` + `frontend/src/api/token.ts`），`fetch` 没有
 * `credentials` 选项 ⇒ 跨域请求本来就不带 cookie，放行凭证没有收益、只有暴露面。
 */
@Configuration
public class WebCorsConfig implements WebMvcConfigurer {

    private final String[] allowedOrigins;

    public WebCorsConfig(
            @Value("${app.cors.allowed-origins:http://localhost:5173,http://127.0.0.1:5173}")
            String[] allowedOrigins) {
        this.allowedOrigins = allowedOrigins;
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
                .allowedOrigins(allowedOrigins)
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("Authorization", "Content-Type")
                .allowCredentials(false)
                // 预检结果缓存 1 小时：改白名单后要等缓存过期，这是刻意的取舍（§3.2）
                .maxAge(3600);
    }
}
