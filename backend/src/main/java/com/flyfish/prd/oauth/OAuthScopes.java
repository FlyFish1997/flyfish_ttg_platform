package com.flyfish.prd.oauth;

/**
 * OAuth 的 scope 常量（批次 90 / D112，契约 §87）。
 *
 * 本系统目前**只有** {@code mcp} 一个 scope：一个令牌要么能调 MCP 工具，要么不能。
 * 刻意不做「按工具分 scope」（如 {@code mcp:read} / {@code mcp:write}）：
 * 权限的实际判据是**调用者的角色**（店家 / 管理员 / 玩家），不是 scope——
 * 已有 {@code McpTools#assertShopRole()} 在做这件事，再引入一套 scope 分级就是两份真源。
 *
 * 真源在 {@code tools/schema/seeds/dict.json} 之外的配置里：客户端台账的
 * {@code T_OAUTH_CLIENT.scopes} 列存「这个客户端可申请的 scope」。
 */
public final class OAuthScopes {

    /** 唯一的 scope：可以调用 MCP 工具。 */
    public static final String MCP = "mcp";

    private OAuthScopes() {
    }
}
