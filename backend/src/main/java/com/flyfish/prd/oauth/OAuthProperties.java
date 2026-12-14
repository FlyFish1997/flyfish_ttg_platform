package com.flyfish.prd.oauth;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * OAuth 2.1 授权服务器的配置项（批次 90 / D112，契约 §87）。
 *
 * 四个配置项，全部走 {@code app.oauth.*}：
 * <ul>
 *   <li>{@code issuer}：授权服务器的 issuer（RFC 8414 的 {@code issuer}，也是 JWT 的 {@code iss}）；</li>
 *   <li>{@code resource-identifier}：MCP 资源标识，签发的 access token **必须**把它放进 {@code aud}
 *       （MCP 规范 2025-06-18 MUST #6）；</li>
 *   <li>{@code access-token-minutes}：access token 有效期，默认 15；</li>
 *   <li>{@code refresh-token-days}：refresh token 有效期，默认 30。</li>
 * </ul>
 *
 * ## 为什么 issuer / resource-identifier 的取值要在启动时校验
 *
 * 这两个值是 **JWT 里的字面量**，写错了的表现是「令牌能签出来、但没人认」——
 * 客户端按 {@code aud} 拒收、或者发现元数据里的地址打不通，而服务端日志一切正常。
 * 那种问题最难查，所以坏值必须在启动时就炸（与 {@code JwtConfig} 对密钥长度的做法同源）。
 *
 * 校验两件事：
 * 1. 都必须是**绝对 http(s) URL**（相对路径拼不出客户端的请求地址）；
 * 2. {@code resource-identifier} **不能等于** {@code issuer}——MCP 规范要求
 *    「令牌是专门签给这个资源服务器的」，两者相同就意味着「任何一个本系统签的令牌都算数」，
 *    那 audience 校验就白做了。
 */
@Component
@ConfigurationProperties(prefix = "app.oauth")
public class OAuthProperties {

    /** 授权服务器标识（RFC 8414 {@code issuer}，也是 JWT 的 {@code iss}）。默认本机。 */
    private String issuer = "http://localhost:8001";

    /** MCP 资源标识，进 access token 的 {@code aud}。默认 {@code <issuer>/mcp}。 */
    private String resourceIdentifier = "http://localhost:8001/mcp";

    /** access token 有效期（分钟）。默认 15 —— 短期 access + 长期 refresh 是用户拍板的口径。 */
    private long accessTokenMinutes = 15L;

    /** refresh token 有效期（天）。默认 30。 */
    private long refreshTokenDays = 30L;

    @PostConstruct
    void validate() {
        requireAbsoluteUrl("app.oauth.issuer", issuer);
        requireAbsoluteUrl("app.oauth.resource-identifier", resourceIdentifier);
        if (trimTrailingSlash(issuer).equalsIgnoreCase(trimTrailingSlash(resourceIdentifier))) {
            throw new IllegalStateException(
                    "app.oauth.resource-identifier 不能等于 app.oauth.issuer："
                            + "MCP 规范要求令牌是**专门签给资源服务器**的，两者相同等于 audience 校验失效"
                            + "（当前两者都是 " + issuer + "）");
        }
        if (accessTokenMinutes <= 0) {
            throw new IllegalStateException(
                    "app.oauth.access-token-minutes 必须为正（当前 " + accessTokenMinutes + "）");
        }
        if (refreshTokenDays <= 0) {
            throw new IllegalStateException(
                    "app.oauth.refresh-token-days 必须为正（当前 " + refreshTokenDays + "）");
        }
        // 长期 refresh 比短期 access 更久是这套口径的前提：反过来的配置一定是写错了（把两个值填反）
        if (refreshTokenDays * 24 * 60 <= accessTokenMinutes) {
            throw new IllegalStateException(
                    "app.oauth.refresh-token-days 必须明显大于 access-token-minutes（当前 "
                            + refreshTokenDays + " 天 vs " + accessTokenMinutes + " 分钟，看起来把两个值填反了）");
        }
    }

    private static void requireAbsoluteUrl(String key, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(key + " 不能为空（必须是绝对 http(s) 地址）");
        }
        String lower = value.trim().toLowerCase();
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            throw new IllegalStateException(key + " 必须是绝对 http(s) 地址（当前 " + value + "）");
        }
    }

    /** 比较两者是否相同时忽略尾部斜杠——`http://h/` 与 `http://h` 是同一个 issuer。 */
    private static String trimTrailingSlash(String value) {
        String v = value == null ? "" : value.trim();
        while (v.endsWith("/")) {
            v = v.substring(0, v.length() - 1);
        }
        return v;
    }

    /** access token 有效期（供 {@code TokenSettings} 用）。 */
    public Duration accessTokenTtl() {
        return Duration.ofMinutes(accessTokenMinutes);
    }

    /** refresh token 有效期（供 {@code TokenSettings} 用）。 */
    public Duration refreshTokenTtl() {
        return Duration.ofDays(refreshTokenDays);
    }

    /**
     * 受保护资源的元数据地址（RFC 9728）——401 响应的 {@code WWW-Authenticate} 头要指向它。
     *
     * ## 地址形状 = RFC 9728 §3.1 的**规范地址**（2026-11-11 修正，外部缺陷报告 D2）
     *
     * 规范要求把 well-known 段**插在 host 与资源路径之间**：本系统 {@code resource} 是
     * {@code <issuer>/mcp}，所以规范地址是
     * {@code <issuer>/.well-known/oauth-protected-resource/mcp}——
     * 而不是「根形式」的 {@code <issuer>/.well-known/oauth-protected-resource}。
     *
     * 官方 MCP SDK 的发现顺序是「先路径感知（按 issuer 的 path 拼），404 才回退根形式」；
     * 若挑战头指根形式而后缀形式内容残缺，走路径感知的客户端会读到一份不完整的 PRM 且不回退。
     * 所以这里拼规范地址，同时保证**后缀形式真的可读**（{@code OAuthServerConfig} 的授权服务器链
     * 已把 {@code /.../**} 纳入匹配，并用同一份 customizer 作答）。
     *
     * 用 **issuer** 拼 host 而不是拿请求的 Host 拼：反代 / 多域名场景下请求 Host 不可信，
     * 而元数据的地址必须与客户端「发现」时用的地址一致。所以它是配置项的函数，不是请求的函数。
     */
    public String protectedResourceMetadataUrl() {
        return trimTrailingSlash(issuer) + OAuthDiscoveryController.PROTECTED_RESOURCE_METADATA_PATH
                + resourcePath();
    }

    /** {@code resource-identifier} 的路径部分（{@code http://host/mcp} → {@code /mcp}；origin → 空串）。 */
    private String resourcePath() {
        try {
            String path = java.net.URI.create(resourceIdentifier.trim()).getRawPath();
            if (path == null || "/".equals(path) || path.isBlank()) {
                return "";
            }
            return trimTrailingSlash(path);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException(
                    "app.oauth.resource-identifier 不是可解析的绝对 URL（当前 " + resourceIdentifier + "）", ex);
        }
    }

    public String getIssuer() {
        return issuer;
    }

    public void setIssuer(String issuer) {
        this.issuer = issuer;
    }

    public String getResourceIdentifier() {
        return resourceIdentifier;
    }

    public void setResourceIdentifier(String resourceIdentifier) {
        this.resourceIdentifier = resourceIdentifier;
    }

    public long getAccessTokenMinutes() {
        return accessTokenMinutes;
    }

    public void setAccessTokenMinutes(long accessTokenMinutes) {
        this.accessTokenMinutes = accessTokenMinutes;
    }

    public long getRefreshTokenDays() {
        return refreshTokenDays;
    }

    public void setRefreshTokenDays(long refreshTokenDays) {
        this.refreshTokenDays = refreshTokenDays;
    }
}
