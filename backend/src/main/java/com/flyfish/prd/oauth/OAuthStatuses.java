package com.flyfish.prd.oauth;

/**
 * OAuth 相关的状态码值常量。
 *
 * 与字典 {@code OAUTH_CLIENT_STATUS} / {@code OAUTH_CLIENT_SOURCE} /
 * {@code OAUTH_AUTHORIZATION_STATUS} / {@code OAUTH_TOKEN_TYPE} /
 * {@code OAUTH_TOKEN_STATUS} / {@code OAUTH_CONSENT_ACTION} 的码值一一对应——
 * **这里是编译期常量，不是第二份真源**：真源仍是 {@code tools/schema/seeds/dict.json}
 * （批次 90 / D112，契约 §87），这里只是代码里引用它时的名字。
 *
 * 为什么不写成枚举再 {@code @Enumerated}：本仓全库的状态列都是 {@code varchar(64)} 存码值、
 * 实体里一律 {@code String}（见 {@code UserStatuses} / {@code ContentStatuses} / {@code MapStatuses}
 * 等既有写法）。改成枚举会让这四张表的映射与其余表不一致，且历史 / 脏数据（字典里没有的码值）
 * 会让 Hibernate 在读行时直接抛异常，而我们希望「读得出来、判得明白」。
 */
public final class OAuthStatuses {

    // ---------- T_OAUTH_CLIENT.status（字典 OAUTH_CLIENT_STATUS）----------

    /** 启用：可发起授权、可换令牌。 */
    public static final String CLIENT_ENABLED = "ENABLED";

    /**
     * 禁用：不能再发起授权，且名下**全部未过期令牌立即失效**。
     *
     * 这是「解除某个客户端的全部授权」的落点（契约 §87 / kickoff §5 的 R4）。
     */
    public static final String CLIENT_DISABLED = "DISABLED";

    // ---------- T_OAUTH_CLIENT.registered_by（字典 OAUTH_CLIENT_SOURCE）----------

    /** 第三方自己调 {@code POST /oauth2/register} 动态注册得到（RFC 7591）。 */
    public static final String SOURCE_DYNAMIC = "DYNAMIC";

    /** 管理员在管理页手工建。 */
    public static final String SOURCE_MANUAL = "MANUAL";

    // ---------- T_OAUTH_AUTHORIZATION.status（字典 OAUTH_AUTHORIZATION_STATUS）----------

    /** 生效中：该授权下的令牌可用。 */
    public static final String AUTHORIZATION_ACTIVE = "ACTIVE";

    /**
     * 已解除：用户自己解除、管理员强制解除、或客户端被禁用时级联置为这个值。
     *
     * 解除后该授权下全部令牌失效且**不能再刷新**（kickoff §5 的 R1 / R2）。
     */
    public static final String AUTHORIZATION_REVOKED = "REVOKED";

    // ---------- T_OAUTH_TOKEN.token_type（字典 OAUTH_TOKEN_TYPE）----------

    /** 访问令牌（默认 15 分钟，见 {@code app.oauth.access-token-minutes}）。 */
    public static final String TOKEN_TYPE_ACCESS = "ACCESS";

    /** 刷新令牌（默认 30 天，见 {@code app.oauth.refresh-token-days}）；只能换令牌，不能调工具。 */
    public static final String TOKEN_TYPE_REFRESH = "REFRESH";

    // ---------- T_OAUTH_TOKEN.status（字典 OAUTH_TOKEN_STATUS）----------

    /** 有效。 */
    public static final String TOKEN_ACTIVE = "ACTIVE";

    /**
     * 已失效：到期、解除授权、客户端禁用、刷新轮换四种原因**统一**置这个值
     * （具体原因看 {@code revoked_at} 与所属授权 / 客户端的状态，不在这列区分）。
     */
    public static final String TOKEN_REVOKED = "REVOKED";

    // ---------- T_OAUTH_CONSENT_LOG.action_type（字典 OAUTH_CONSENT_ACTION）----------

    /** 用户在同意页点了同意（{@code revoked_token_count} 为 0）。 */
    public static final String ACTION_GRANT = "GRANT";

    /** 用户自己在「我的授权」页解除。 */
    public static final String ACTION_USER_REVOKE = "USER_REVOKE";

    /** 管理员强制解除某一条授权。 */
    public static final String ACTION_ADMIN_REVOKE = "ADMIN_REVOKE";

    /**
     * 管理员禁用客户端时**级联解除**该客户端名下全部授权。
     *
     * 与 {@link #ACTION_ADMIN_REVOKE} 分开：前者是「我解除某一个人的这一条」，
     * 后者是「这个客户端整体不可用了」——审计时两者的处置完全不同。
     */
    public static final String ACTION_CLIENT_DISABLED = "CLIENT_DISABLED";

    private OAuthStatuses() {
    }
}
