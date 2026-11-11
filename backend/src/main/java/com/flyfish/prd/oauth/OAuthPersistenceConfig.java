package com.flyfish.prd.oauth;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 把自定的 4 张台账表接给 Spring Authorization Server（批次 90 / D112，契约 §87）。
 *
 * ## 分工：哪些状态用官方实现、哪些用我们的表
 *
 * SAS 需要三种「存储」能力，本批按职责切分，不搞一刀切：
 *
 * | SAS 需要的 | 本批实现在哪 | 为什么 |
 * |---|---|---|
 * | {@code RegisteredClientRepository} | **本类**，读写 {@code T_OAUTH_CLIENT} | 客户端台账是领域模型：`status` 要能级联解除（R4）、`registered_by` 要能排查来源；官方表装不下这两列 |
 * | {@code OAuth2AuthorizationService} | **官方 {@link JdbcOAuth2AuthorizationService}**，读写 {@code oauth2_authorization} | 它存**协议状态**（待决授权、authorization code、PKCE 的 `code_challenge`、令牌原文、九组 metadata），逐字由官方序列化；手写必踩 Jackson3 的坑 |
 * | {@code OAuth2AuthorizationConsentService} | **官方 {@link JdbcOAuth2AuthorizationConsentService}**，读写 {@code oauth2_authorization_consent} | 只存「这个主体对这个客户端同意过哪些 scope」，是 SAS 自己的去重记忆 |
 *
 * ## ⚠️ 同一事实不存两处的边界（本批最要紧的一条）
 *
 * 危险在于「令牌是否有效」可能同时存在于官方表与 {@code T_OAUTH_TOKEN}。本批划的线
 * 是**单向、无歧义**的：
 *
 * - **官方表 = 协议状态**，随 SAS 自身生命周期走（SAS 调 {@code save/remove}，我们不干预）；
 * - **{@code T_OAUTH_AUTHORIZATION} / {@code T_OAUTH_TOKEN} = 唯一判定源**：
 *   「这条授权是否还生效」「这枚令牌是否还有效」**只**看它们。
 *
 * ⇒ 解除授权时我们只打判定源里的 {@code status}；官方表里那几行可能还留着令牌原文，
 * 但**没有任何代码**会拿官方表判有效。R1 / R2 都落在判定源上：
 * R1 靠 {@code OAuthAuthorizationService} 在授权码/刷新校验前的拦截，
 * R2 靠资源侧查 {@code T_OAUTH_TOKEN}。这条边界必须守住，否则会出现两套真相。
 *
 * ## 为什么官方表名是小写 {@code oauth2_authorization} 而不是 {@code T_OAUTH2_*}
 *
 * 实测（javap 逐方法看字节码）：{@code JdbcOAuth2AuthorizationService} 的表名
 * **硬编码在 SQL 字符串常量里**（`INSERT INTO oauth2_authorization (...)` / `UPDATE ...` /
 * `DELETE FROM ...` / `SELECT ...`），且列类型靠
 * `DatabaseMetaData.getColumns(null, null, "oauth2_authorization", ...)` 按名查；
 * 它**没有 setTableName、构造器也没有表名参数**。改成项目命名会让所有 SQL 报「表不存在」。
 * 所以这 2 张表沿官方原名、逐列同构，只在类型上做 H2 适配：`blob → varchar(4000)`
 * （实测：官方实现按列的 `DATA_TYPE` 分支，varchar 走 `getString`，完整通）。
 * 已登记进 {@code tools/schema/designs/}，照样走 generate 链路与表设计总览。
 */
@Configuration
public class OAuthPersistenceConfig {

    /**
     * 客户端台账 → SAS 的 {@code RegisteredClient}（客户端信息的**唯一**来源）。
     *
     * ## 关键口径
     *
     * 1. **禁用即查不到**：{@code status != ENABLED} 返回 {@code null}。这是 R4 的第一道闸
     *    ——客户端被禁用后，授权与换令牌都会因「找不到客户端」而失败，不必在 SAS 内部再插判断。
     * 2. **强制 PKCE**：{@code requireProofKey(true)} 写死在转换里，**不是**逐客户端配置
     *    （MCP 规范 MUST #8）。本系统只服务 MCP 客户端，没有「有的客户端可以不 PKCE」这种情形。
     * 3. **只放授权码 + 刷新令牌**：client_credentials 是明确不做的（kickoff §8 末行）。
     * 4. **只支持 public client**：MCP 客户端按 OAuth 2.1 用 PKCE，本来就不该有密钥。
     */
    @Bean
    RegisteredClientRepository registeredClientRepository(OAuthClientRepository clients,
                                                         OAuthProperties properties) {
        return new OAuthClientBackedRepository(clients, properties);
    }

    /**
     * 协议状态存储：**官方 JDBC 实现**，读写 {@code oauth2_authorization}。
     *
     * 它读行时要用 {@code registered_client_id} 反查客户端再 {@code withRegisteredClient(...)}
     * 重建 {@code OAuth2Authorization}。这条链路决定了 {@code registeredClientId} 必须是
     * 我们自己的 {@code client_pk}——见 {@link #toRegisteredClient}。
     */
    @Bean
    OAuth2AuthorizationService authorizationService(JdbcTemplate jdbcTemplate,
                                                   RegisteredClientRepository registeredClientRepository) {
        return new JdbcOAuth2AuthorizationService(jdbcTemplate, registeredClientRepository);
    }

    /**
     * 同意记忆：**官方 JDBC 实现**，读写 {@code oauth2_authorization_consent}。
     *
     * 它只回答「这个主体对这个客户端同意过哪些 scope」，让用户不必每次授权都重新勾选。
     * ⚠️ 它**不是**「授权是否生效」的判定源——那个只看 {@code T_OAUTH_AUTHORIZATION}。
     */
    @Bean
    OAuth2AuthorizationConsentService authorizationConsentService(
            JdbcTemplate jdbcTemplate, RegisteredClientRepository registeredClientRepository) {
        return new JdbcOAuth2AuthorizationConsentService(jdbcTemplate, registeredClientRepository);
    }

    // ---------- 实体 → RegisteredClient 的转换（唯一落点）----------

    /** 授权码本身的寿命：SAS 默认 5 分钟，这里显式写死，不跟默认值走（口径要可查）。 */
    private static final java.time.Duration AUTHORIZATION_CODE_TTL = java.time.Duration.ofMinutes(5);

    /**
     * 台账行 → SAS 的 {@code RegisteredClient}。
     *
     * ⚠️ **`withId(client_pk)` 而不是 `withId(client_id)`**：SAS 把
     * {@code registeredClientId} 存进 {@code oauth2_authorization.registered_client_id}，
     * 反查时调 {@code findById}。用 {@code client_id} 会让「内部主键不暴露给第三方」
     * 这条设计失效。{@code client_id} 由 {@code clientId(...)} 单独给。
     */
    static RegisteredClient toRegisteredClient(OAuthClientEntity entity, OAuthProperties properties) {
        RegisteredClient.Builder builder = RegisteredClient.withId(entity.getClientPk())
                .clientId(entity.getClientId())
                .clientName(displayName(entity))
                .clientIdIssuedAt(toInstant(entity.getCreatedAt()))
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE);

        for (AuthorizationGrantType grantType : resolveGrantTypes(entity)) {
            builder.authorizationGrantType(grantType);
        }
        for (String redirectUri : parseJsonArray(entity.getRedirectUris())) {
            builder.redirectUri(redirectUri);
        }
        for (String scope : splitScopes(entity.getScopes())) {
            builder.scope(scope);
        }

        builder.clientSettings(ClientSettings.builder()
                // MCP 规范 MUST #8：客户端必须用 PKCE。写死 true，不做成逐客户端开关。
                .requireProofKey(true)
                // 要同意页：用户必须看到「这个客户端要什么权限」并明确同意，否则
                // 「我的授权」列表与解除授权都没有数据来源（R3 / R5 依赖真的存在一条授权行）。
                .requireAuthorizationConsent(true)
                .build());

        builder.tokenSettings(TokenSettings.builder()
                .authorizationCodeTimeToLive(AUTHORIZATION_CODE_TTL)
                .accessTokenTimeToLive(properties.accessTokenTtl())
                .refreshTokenTimeToLive(properties.refreshTokenTtl())
                // 不轮换：见 toRegisteredClient 的类注释里「30 天滑动」那一段。
                // 选它的核心理由是「解除授权必须可靠」——R1 的判据不依赖客户端手里是哪一枚 refresh。
                .reuseRefreshTokens(true)
                .build());
        return builder.build();
    }

    // ---------- 小工具 ----------

    /** 显示名：{@code client_name} 为空时退回 {@code client_id}（设计源字段说明的口径）。 */
    private static String displayName(OAuthClientEntity entity) {
        String name = entity.getClientName();
        return (name == null || name.isBlank()) ? entity.getClientId() : name;
    }

    private static Instant toInstant(LocalDateTime value) {
        return value == null ? null : value.atZone(ZoneId.systemDefault()).toInstant();
    }

    /**
     * 允许的授权类型。台账里读不出有效值时退回「授权码 + 刷新令牌」——
     * 那是本系统唯一支持的两种，退回到它比「没有任何授权类型」更有用
     * （后者会让客户端在授权端点直接被拒，且原因不明显）。
     */
    private static List<AuthorizationGrantType> resolveGrantTypes(OAuthClientEntity entity) {
        List<AuthorizationGrantType> resolved = new ArrayList<>();
        for (String value : parseJsonArray(entity.getGrantTypes())) {
            if ("authorization_code".equals(value)) {
                resolved.add(AuthorizationGrantType.AUTHORIZATION_CODE);
            } else if ("refresh_token".equals(value)) {
                resolved.add(AuthorizationGrantType.REFRESH_TOKEN);
            }
            // 其它类型（client_credentials / device_code …）**刻意忽略**：
            // 本批明确不做（kickoff §8），台账里有脏值也不该让它生效
        }
        if (resolved.isEmpty()) {
            resolved.add(AuthorizationGrantType.AUTHORIZATION_CODE);
            resolved.add(AuthorizationGrantType.REFRESH_TOKEN);
        }
        return resolved;
    }

    /** 台账里存 JSON 数组文本；解析失败按空数组读（脏值不放大成异常）。 */
    static List<String> parseJsonArray(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        String trimmed = json.trim();
        if (trimmed.length() < 2 || !trimmed.startsWith("[") || !trimmed.endsWith("]")) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        for (String part : trimmed.substring(1, trimmed.length() - 1).split(",")) {
            String value = part.trim();
            if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                values.add(value.substring(1, value.length() - 1));
            }
        }
        return values;
    }

    /** scope 是空格分隔；顺便去重、去空。 */
    private static Set<String> splitScopes(String scopes) {
        if (scopes == null || scopes.isBlank()) {
            return Set.of();
        }
        return new LinkedHashSet<>(Arrays.stream(scopes.trim().split("\\s+"))
                .filter(s -> !s.isBlank())
                .toList());
    }

    /** 写回台账的 JSON 数组文本（{@code ["a","b"]}）；空集合写 {@code []}。 */
    static String toJsonArray(List<String> values) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(values.get(i).replace("\"", "\\\"")).append('"');
        }
        return sb.append(']').toString();
    }

    /** 台账里允许的授权类型 → JSON 数组文本（写入时用）。 */
    static String grantTypesToJson(RegisteredClient registeredClient) {
        List<String> values = new ArrayList<>();
        for (AuthorizationGrantType type : registeredClient.getAuthorizationGrantTypes()) {
            values.add(type.getValue());
        }
        return toJsonArray(values);
    }

    /** 主键生成：varchar(32)，UUID 去横杠（与 {@code UserService#newId} 同一形态）。 */
    static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * {@link RegisteredClientRepository} 的实现：**唯一**的客户端来源是 {@code T_OAUTH_CLIENT}。
     *
     * 写成独立内部类而不是匿名类，因为它有 3 个方法 + 依赖，匿名类会挤成一坨、
     * 且 {@code @Transactional} 在匿名类上不易看清。
     *
     * ⚠️ **不能声明成 `final`**：它的 `save/findById/findByClientId` 带 `@Transactional`，
     * Spring 要给它生成 CGLIB 代理；`final` 类无法被继承，启动即失败并报
     * `Could not generate CGLIB subclass of class ... OAuthClientBackedRepository`
     * （2026-11-09 实测踩过）。方法也不能加 `final`，理由相同。
     */
    static class OAuthClientBackedRepository implements RegisteredClientRepository {

        private final OAuthClientRepository clients;
        private final OAuthProperties properties;

        OAuthClientBackedRepository(OAuthClientRepository clients, OAuthProperties properties) {
            this.clients = clients;
            this.properties = properties;
        }

        /**
         * 兜底写入。
         *
         * 动态注册（`POST /oauth2/register`）走 SAS 官方的
         * `OAuth2ClientRegistrationAuthenticationProvider`，它最终就是调本方法——
         * 所以这里**必须**能区分「这次是不是动态注册」，否则 `registered_by` 永远记成 MANUAL，
         * 「这个客户端是怎么进来的」这个排查信息就没了。
         * 判定靠 {@link OAuthDynamicRegistrationContext}（过滤器打的线程标记），
         * 它在 `save` 的入参里根本看不出来。
         *
         * ## 动态注册的客户端为什么 scope 一律是 `mcp`（批次 90 缺陷 ④ 的修正版）
         *
         * ### 1. 不给 scope 就是死路
         *
         * 本系统授权端点在「客户端没有该 scope」时会以 `invalid_scope` 拒掉 `scope=mcp` 的授权请求；
         * 即使授权请求不带 scope，同意页的可勾选项是空集 —— 提交空集等于用户拒绝，
         * 换码得到 `access_denied`。两条路都拿不到令牌：**MCP 的主路径（第三方自己注册 →
         * 浏览器授权 → 换令牌）直接无效**。这不是「可选增强」，是流程成立的必要条件。
         *
         * ### 2. 为什么由服务端**一律覆盖**成 `mcp`（而不是「为空才补」）
         *
         * 批次 94（外部缺陷报告 D1）起，DCR 允许请求带 `scope`：SAS 的「必须为空」校验器已被
         * 替换（见 `OAuthServerConfig` 的 DCR 段），否则官方 MCP SDK（DCR 时必带 scope）注册不进来。
         * 但**客户端自报的 scope 不可信**：它可能写 `bogus`，也可能写别的服务的 scope。
         * 本系统只有一个 scope，所以落库时一律覆盖为 `mcp`，不采信请求值——
         * 否则会出现「注册 201 成功，但授权端点 invalid_scope」，比注册失败更难查。
         *
         * 本系统**只有 `mcp` 一个 scope**（契约 §87；`OAuthScopes` 只有这一个常量，字典里也没有
         * 其它 scope）。它表达的就是「调用 MCP 工具」这件事本身，与动态注册客户端的用途完全一致，
         * 不存在「给了它不该有的权限」——权限的实际判据是**调用者角色**（`McpTools#assertShopRole`），
         * 不是 scope。并且给的是「可申请范围」而不是「已授予」：
         * **用户仍然必须在同意页明确点同意**（`requireAuthorizationConsent(true)`），
         * 仍然会写 `GRANT` 留痕；这不是静默授权。
         *
         * ### 3. 边界：只覆盖 DYNAMIC，不替管理员做决定
         *
         * 只对 `registered_by = DYNAMIC` 的客户端覆盖。
         * 管理员手工登记（`MANUAL`）时 scope 必须由管理员自己填：手工登记是「我知道我要什么」，
         * 替他填一个默认值会让「这个客户端能申请什么」变成代码猜的，而不是人定的。
         */
        @Override
        @Transactional
        public void save(RegisteredClient registeredClient) {
            OAuthClientEntity entity = clients.findByClientId(registeredClient.getClientId())
                    .orElseGet(() -> {
                        OAuthClientEntity created = new OAuthClientEntity();
                        created.setClientPk(newId());
                        created.setClientId(registeredClient.getClientId());
                        created.setRegisteredBy(OAuthDynamicRegistrationContext.isDynamicRegistration()
                                ? OAuthStatuses.SOURCE_DYNAMIC
                                : OAuthStatuses.SOURCE_MANUAL);
                        created.setCreatedAt(LocalDateTime.now());
                        return created;
                    });
            entity.setClientName(registeredClient.getClientName());
            entity.setRedirectUris(toJsonArray(new ArrayList<>(registeredClient.getRedirectUris())));
            entity.setGrantTypes(grantTypesToJson(registeredClient));
            String scopes = String.join(" ", registeredClient.getScopes());
            if (OAuthStatuses.SOURCE_DYNAMIC.equals(entity.getRegisteredBy())) {
                // 动态注册的客户端**一律只给 mcp**：本系统唯一 scope（OAuthScopes 只有这一个常量）。
                // 不采信客户端自报的 scope：SAS 的 scope 校验器已被替换掉（见 OAuthServerConfig 的
                // DCR 段，外部缺陷报告 D1），客户端传 `bogus` 也会进 RegisteredClient；原样落库会让
                // 授权端点以 invalid_scope 拒绝，等于「注册成功但永远授权不了」。
                // 理由详见方法注释「动态注册的客户端为什么 scope 一律是 mcp」。
                scopes = OAuthScopes.MCP;
            }
            entity.setScopes(scopes.isBlank() ? null : scopes);
            if (entity.getStatus() == null) {
                entity.setStatus(OAuthStatuses.CLIENT_ENABLED);
            }
            entity.setUpdatedAt(LocalDateTime.now());
            clients.save(entity);
        }

        /** SAS 传的是我们自己的 {@code client_pk}（见 {@link #toRegisteredClient}）。 */
        @Override
        @Transactional(readOnly = true)
        public RegisteredClient findById(String id) {
            return clients.findById(id)
                    .filter(OAuthClientEntity::isEnabled)
                    .map(entity -> toRegisteredClient(entity, properties))
                    .orElse(null);
        }

        @Override
        @Transactional(readOnly = true)
        public RegisteredClient findByClientId(String clientId) {
            return clients.findByClientId(clientId)
                    .filter(OAuthClientEntity::isEnabled)
                    .map(entity -> toRegisteredClient(entity, properties))
                    .orElse(null);
        }
    }
}
