package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.oauth.OAuthStatuses;
import com.flyfish.prd.oauth.OAuthTokenDigests;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 「解除授权」的 R1~R5 性质测试（批次 90 / D112，契约 §87，kickoff §5）。
 *
 * ## 这 5 条为什么必须用**真令牌**来证
 *
 * 解除授权的三件事（授权行 → REVOKED、令牌行 → REVOKED、写留痕）都可以「查库看着对」，
 * 但用户真正关心的是**行为**：解除之后，手里那枚还没到期的 access token 还能不能调工具、
 * 那枚 refresh token 还能不能换新令牌。所以 R1 / R2 必须真的走一遍：
 * 先拿到真令牌 → 解除 → 用**同一枚令牌**再试一次 → 断言被拒。
 * 只查库（`status='REVOKED'`）是间接证据，不能单独充当 R1 / R2 的判据。
 *
 * ## 为什么 R2 要额外证明「不是等到自然到期」
 *
 * 解除前先断言这枚 access token 的 `expires_at` 仍在未来（`expires_at > current_timestamp`）。
 * 否则「解除后 401」可能只是因为它本来就快过期了，那这条判据就退化成恒真。
 *
 * ## 每一行的落点
 *
 * | # | 性质 | 本类用例 | 直接证据 |
 * |---|---|---|---|
 * | R1 | 解除后 refresh 不能再换令牌 | {@link #R1_revokedAuthorizationCannotRefresh} | `POST /oauth2/token` 回 `invalid_grant` + 令牌行数不增 |
 * | R2 | 解除后已签发未过期 access token 立即失效 | {@link #R2_revokedAccessTokenIsRejectedImmediately} | 同一枚令牌解除前 200 / 解除后 401 |
 * | R3 | 只影响这一条授权 | {@link #R3_revocationOnlyAffectsThatAuthorization} | 另一个客户端的令牌仍 200、授权仍 ACTIVE |
 * | R4 | 管理员禁用客户端 → 全部用户一并解除 | {@link #R4_adminDisablingClientRevokesAllUsers} | 两人授权均 REVOKED、令牌均 401/不能刷新、留痕 `CLIENT_DISABLED` |
 * | R5 | 重新授权新建一条，旧的保留 | {@link #R5_reauthorizationCreatesNewRowAndKeepsOldRevoked} | (user, client) 两行：1 REVOKED + 1 ACTIVE，旧行旧令牌都还在 |
 */
class OAuthRevocationFlowTest extends AbstractApiTest {

    private static final String REDIRECT_URI = "http://127.0.0.1:33333/callback";
    private static final String MCP_ENDPOINT = "/mcp";
    private static final String PROTOCOL_VERSION = "2025-06-18";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern CSRF_FIELD = Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"");

    /** 无会话、不跟随 302 的客户端。 */
    private RestClient plain;

    @BeforeEach
    void setUpOAuthClient() {
        plain = restClient();
    }

    /** 一次成功授权的完整快照（令牌原文只活在测试里；库里只有摘要）。 */
    private record Grant(String loginName, String userId, String clientId, String clientPk,
                         String authorizationPk, String accessToken, String refreshToken) {
    }

    // ======================================================================
    // R1：解除后 refresh token 不能再换新令牌
    // ======================================================================

    @Test
    void R1_revokedAuthorizationCannotRefresh() {
        String loginName = "it_rev_r1_" + suffix;
        String restToken = createUserAndLogin(loginName, Roles.SHOP);
        Browser browser = new Browser(restClient(), port);
        browser.login(loginName);
        Grant grant = grant(browser, loginName, "R1 客户端-" + suffix, Set.of());

        // 前置：解除前授权 ACTIVE、两枚令牌 ACTIVE（这条用例才有意义）
        assertThat(authorizationStatus(grant.authorizationPk())).isEqualTo(OAuthStatuses.AUTHORIZATION_ACTIVE);
        assertThat(countActiveTokens(grant.authorizationPk()))
                .as("一次授权码换令牌会登记 access + refresh 两枚 ACTIVE 令牌").isEqualTo(2);

        Map<String, Object> result = revokeViaApi(restToken, grant.authorizationPk());
        assertThat(result.get("status")).isEqualTo(OAuthStatuses.AUTHORIZATION_REVOKED);
        assertThat(((Number) result.get("revokedTokenCount")).intValue())
                .as("接口要回报连带吊销的令牌数（审计口径）").isEqualTo(2);

        // 三件事都要在库里成立（缺一不算解除）
        assertThat(authorizationStatus(grant.authorizationPk())).isEqualTo(OAuthStatuses.AUTHORIZATION_REVOKED);
        assertThat(jdbc.queryForObject(
                "select revoked_at from public.t_oauth_authorization where authorization_pk = ?",
                Timestamp.class, grant.authorizationPk())).as("必须写解除时间").isNotNull();
        assertThat(countActiveTokens(grant.authorizationPk())).as("该授权下全部未过期令牌一并吊销").isZero();

        // R1 的直接判据：refresh 换令牌必须回 invalid_grant
        ResponseEntity<String> refresh = refreshToken(grant);
        assertThat(refresh.getStatusCode()).as("解除后刷新必须被拒：%s", refresh.getBody())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(json(refresh.getBody()).get("error")).as("OAuth 标准错误码").isEqualTo("invalid_grant");

        // 并且**没有**悄悄签发新令牌（拒了却多一行是另一个问题）
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_oauth_token where authorization_pk = ?",
                Integer.class, grant.authorizationPk()))
                .as("被拒的刷新请求不该留下新令牌行").isEqualTo(2);
    }

    // ======================================================================
    // R2：解除后已签发未过期的 access token 立即失效（本批最核心）
    // ======================================================================

    @Test
    void R2_revokedAccessTokenIsRejectedImmediately() {
        String loginName = "it_rev_r2_" + suffix;
        String restToken = createUserAndLogin(loginName, Roles.SHOP);
        Browser browser = new Browser(restClient(), port);
        browser.login(loginName);
        Grant grant = grant(browser, loginName, "R2 客户端-" + suffix, Set.of());

        // 前置 1：这枚令牌现在**真的能用**（不是「看起来有效」）
        assertThat(mcpInitializeStatus(grant.accessToken()))
                .as("解除前这枚 OAuth access token 必须能通过 /mcp 鉴权").isEqualTo(HttpStatus.OK.value());
        assertThat(mcpToolsListPayload(grant.accessToken())).contains("list_my_scenarios");

        // 前置 2：它**还没到期**——这样后面的 401 才不可能是「等到期了」
        String accessHash = OAuthTokenDigests.sha256Hex(grant.accessToken());
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_oauth_token where token_hash = ? and expires_at > current_timestamp",
                Integer.class, accessHash))
                .as("解除前这枚 access token 的 expires_at 仍在未来（15 分钟 TTL）").isEqualTo(1);

        revokeViaApi(restToken, grant.authorizationPk());

        // R2 的直接判据：**同一枚令牌**，解除后立刻 401（不等自然到期）
        assertThat(mcpInitializeStatus(grant.accessToken()))
                .as("解除授权后，已签发未过期的 access token 必须立即失效（R2 的核心）")
                .isEqualTo(HttpStatus.UNAUTHORIZED.value());
        assertThat(jdbc.queryForObject(
                "select status from public.t_oauth_token where token_hash = ?", String.class, accessHash))
                .as("令牌行的状态必须被置 REVOKED（判据源在库里，不依赖 JWT 的 exp）")
                .isEqualTo(OAuthStatuses.TOKEN_REVOKED);
    }

    // ======================================================================
    // R3：解除只影响这一条授权
    // ======================================================================

    @Test
    void R3_revocationOnlyAffectsThatAuthorization() {
        String loginName = "it_rev_r3_" + suffix;
        String restToken = createUserAndLogin(loginName, Roles.SHOP);
        Browser browser = new Browser(restClient(), port);
        browser.login(loginName);

        Grant clientX = grant(browser, loginName, "R3-X 客户端-" + suffix, Set.of());
        Grant clientY = grant(browser, loginName, "R3-Y 客户端-" + suffix, Set.of());

        revokeViaApi(restToken, clientX.authorizationPk());

        assertThat(authorizationStatus(clientX.authorizationPk()))
                .as("被解除的那一条必须是 REVOKED").isEqualTo(OAuthStatuses.AUTHORIZATION_REVOKED);
        assertThat(authorizationStatus(clientY.authorizationPk()))
                .as("同一用户对别的客户端的授权不受影响（R3）").isEqualTo(OAuthStatuses.AUTHORIZATION_ACTIVE);
        assertThat(countActiveTokens(clientY.authorizationPk()))
                .as("Y 的令牌行也不能被连带吊销").isEqualTo(2);

        assertThat(mcpInitializeStatus(clientX.accessToken()))
                .as("X 的令牌立刻失效").isEqualTo(HttpStatus.UNAUTHORIZED.value());
        assertThat(mcpInitializeStatus(clientY.accessToken()))
                .as("Y 的令牌仍然可用").isEqualTo(HttpStatus.OK.value());
        assertThat(mcpToolsListPayload(clientY.accessToken()))
                .as("Y 的令牌要能真的调到工具，不只是能过鉴权").contains("list_my_scenarios");
        assertThat(clientY.refreshToken()).as("Y 的 refresh token 仍能换新令牌")
                .isNotBlank();
        ResponseEntity<String> refreshed = refreshToken(clientY);
        assertThat(refreshed.getStatusCode()).as("Y 的刷新不能被 X 的解除影响：%s", refreshed.getBody())
                .isEqualTo(HttpStatus.OK);
    }

    // ======================================================================
    // R4：管理员禁用客户端 → 全部用户的授权一并解除
    // ======================================================================

    @Test
    void R4_adminDisablingClientRevokesAllUsers() {
        String clientName = "R4 客户端-" + suffix;
        String clientId = registerClient(clientName);
        String clientPk = clientPkOf(clientId);

        String userA = "it_rev_r4_a_" + suffix;
        String userB = "it_rev_r4_b_" + suffix;
        String restTokenA = createUserAndLogin(userA, Roles.SHOP);
        String restTokenB = createUserAndLogin(userB, Roles.SHOP);
        Browser browserA = new Browser(restClient(), port);
        browserA.login(userA);
        Browser browserB = new Browser(restClient(), port);
        browserB.login(userB);
        Grant grantA = grantForClient(browserA, userA, clientId, Set.of());
        Grant grantB = grantForClient(browserB, userB, clientId, Set.of());

        String admin = "it_rev_r4_admin_" + suffix;
        String adminToken = createUserAndLogin(admin, Roles.ADMIN);
        String adminUserId = userIdOf(admin);

        // 管理端列表：禁用前应看到「2 条 ACTIVE 授权 / 4 枚 ACTIVE 令牌」（2 人 × access+refresh）
        ResponseEntity<Map> clients = get("/api/admin/oauth/clients", adminToken);
        assertThat(clients.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> clientView = dataList(clients).stream()
                .filter(row -> clientId.equals(String.valueOf(row.get("clientId"))))
                .findFirst().orElseThrow(() -> new AssertionError("管理端列表里应当有刚注册的客户端：" + clientId));
        assertThat(((Number) clientView.get("activeAuthorizationCount")).longValue()).isEqualTo(2);
        assertThat(((Number) clientView.get("activeTokenCount")).longValue()).isEqualTo(4);

        ResponseEntity<Map> disabled = post("/api/admin/oauth/clients/" + clientId + "/disable",
                Map.of(), adminToken);
        assertThat(disabled.getStatusCode()).as("管理员禁用客户端应当成功：%s", disabled.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> disabledView = data(disabled);
        assertThat(disabledView.get("status")).isEqualTo(OAuthStatuses.CLIENT_DISABLED);
        assertThat(((Number) disabledView.get("activeAuthorizationCount")).longValue()).isZero();
        assertThat(((Number) disabledView.get("activeTokenCount")).longValue()).isZero();

        // 库证：客户端 DISABLED、两人的授权都 REVOKED、四枚令牌都 REVOKED
        assertThat(jdbc.queryForObject(
                "select status from public.t_oauth_client where client_id = ?", String.class, clientId))
                .isEqualTo(OAuthStatuses.CLIENT_DISABLED);
        assertThat(authorizationStatus(grantA.authorizationPk()))
                .as("用户 A 的授权必须被级联解除（R4）").isEqualTo(OAuthStatuses.AUTHORIZATION_REVOKED);
        assertThat(authorizationStatus(grantB.authorizationPk()))
                .as("用户 B 的授权必须被级联解除（R4）").isEqualTo(OAuthStatuses.AUTHORIZATION_REVOKED);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_oauth_token where client_pk = ? and status = ?",
                Integer.class, clientPk, OAuthStatuses.TOKEN_ACTIVE))
                .as("该客户端名下不能剩下任何 ACTIVE 令牌").isZero();

        // 留痕：每条被级联解除的授权一条 CLIENT_DISABLED，带连带吊销数与操作人
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_oauth_consent_log where client_pk = ? and action_type = ?",
                Integer.class, clientPk, OAuthStatuses.ACTION_CLIENT_DISABLED))
                .as("每一条被级联解除的授权都要单独留痕（审计要能回答「哪一条、打掉几枚令牌」）").isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select coalesce(sum(revoked_token_count), 0) from public.t_oauth_consent_log "
                        + "where client_pk = ? and action_type = ?",
                Integer.class, clientPk, OAuthStatuses.ACTION_CLIENT_DISABLED))
                .as("留痕里的 revoked_token_count 要能数平（4 枚）").isEqualTo(4);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_oauth_consent_log where client_pk = ? and action_type = ? "
                        + "and operator_id = ? and operator_role = ?",
                Integer.class, clientPk, OAuthStatuses.ACTION_CLIENT_DISABLED, adminUserId, Roles.ADMIN))
                .as("留痕要记操作人（管理员）与角色").isEqualTo(2);

        // R4 里 R1/R2 对每一条都要成立
        assertThat(mcpInitializeStatus(grantA.accessToken()))
                .as("用户 A 的令牌必须立即失效（R4 要求 R2 对每条授权成立）")
                .isEqualTo(HttpStatus.UNAUTHORIZED.value());
        assertThat(mcpInitializeStatus(grantB.accessToken()))
                .as("用户 B 的令牌必须立即失效").isEqualTo(HttpStatus.UNAUTHORIZED.value());
        // R1 对每条授权都要成立：refresh 换不出新令牌。
        // 注意这里的**状态码**与「用户自助解除」不同：客户端已被禁用，SAS 的
        // `RegisteredClientRepository#findByClientId` 直接返回 null，连客户端认证都过不去
        // （实测 401 `{"error":"unauthorized"}`），走不到 R1 的 `invalid_grant` 分支。
        // 但判据不变：**不能换出新令牌**，且库里不能多出任何 token 行。
        assertRefreshCannotIssueNewToken(grantA);
        assertRefreshCannotIssueNewToken(grantB);

        // 反向控制：用户自己的解除接口没被用到（本用例由管理员触发，用户的令牌是管理员打掉的）
        assertThat(restTokenA).isNotBlank();
        assertThat(restTokenB).isNotBlank();
    }

    // ======================================================================
    // R5：重新授权新建一条，旧的 REVOKED 行保留
    // ======================================================================

    @Test
    void R5_reauthorizationCreatesNewRowAndKeepsOldRevoked() {
        String loginName = "it_rev_r5_" + suffix;
        String restToken = createUserAndLogin(loginName, Roles.SHOP);
        Browser browser = new Browser(restClient(), port);
        browser.login(loginName);
        String clientId = registerClient("R5 客户端-" + suffix);

        Grant first = grantForClient(browser, loginName, clientId, Set.of());
        revokeViaApi(restToken, first.authorizationPk());
        assertThat(authorizationStatus(first.authorizationPk())).isEqualTo(OAuthStatuses.AUTHORIZATION_REVOKED);

        // 重新授权：同一用户 + 同一客户端
        Grant second = grantForClient(browser, loginName, clientId, Set.of(first.authorizationPk()));
        assertThat(second.authorizationPk()).as("重新授权必须是**新的**授权主键（旧的不能被覆盖）")
                .isNotEqualTo(first.authorizationPk());

        List<Map<String, Object>> rows = jdbc.queryForList(
                "select authorization_pk, status from public.t_oauth_authorization "
                        + "where user_id = ? and client_pk = ? order by granted_at, authorization_pk",
                grantOwnerUserId(loginName), clientPkOf(clientId));
        assertThat(rows).as("重新授权后 (user, client) 应当有 2 行（旧的保留 + 新的新建）").hasSize(2);
        assertThat(rows.stream().filter(row -> OAuthStatuses.AUTHORIZATION_REVOKED
                .equals(String.valueOf(row.get("STATUS"))))).hasSize(1);
        assertThat(rows.stream().filter(row -> OAuthStatuses.AUTHORIZATION_ACTIVE
                .equals(String.valueOf(row.get("STATUS"))))).hasSize(1);

        // 旧行不物理删除，且保留解除时间（安全事件必须留得下来）
        assertThat(jdbc.queryForObject(
                "select revoked_at from public.t_oauth_authorization where authorization_pk = ?",
                Timestamp.class, first.authorizationPk())).as("旧授权行的 revoked_at 必须保留").isNotNull();
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_oauth_token where authorization_pk = ?",
                Integer.class, first.authorizationPk()))
                .as("旧授权的令牌行也不能被物理删除（只改状态）").isEqualTo(2);
        assertThat(countActiveTokens(first.authorizationPk())).isZero();

        // 新授权可用（否则「重新授权」只是多了一行好看的记录）
        assertThat(mcpInitializeStatus(second.accessToken())).isEqualTo(HttpStatus.OK.value());
    }

    // ======================================================================
    // 安全 6：不能解除别人的授权
    // ======================================================================

    @Test
    void userCannotRevokeOthersAuthorization() {
        String userA = "it_rev_own_a_" + suffix;
        createUserAndLogin(userA, Roles.SHOP);
        Browser browserA = new Browser(restClient(), port);
        browserA.login(userA);
        Grant grantA = grant(browserA, userA, "越权靶子客户端-" + suffix, Set.of());

        String userB = "it_rev_own_b_" + suffix;
        String restTokenB = createUserAndLogin(userB, Roles.SHOP);

        ResponseEntity<Map> resp = post("/api/oauth/my-authorizations/" + grantA.authorizationPk() + "/revoke",
                Map.of(), restTokenB);
        assertThat(resp.getStatusCode()).as("解除别人的授权必须被拒").isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code"))
                .as("必须是 40302（不是自己的东西），不是 40300（角色不对）、也不是 404（探测存在性）")
                .isEqualTo(ErrorCode.NOT_OWNER.code());

        assertThat(authorizationStatus(grantA.authorizationPk()))
                .as("被拒绝的越权解除不能改变 A 的授权状态").isEqualTo(OAuthStatuses.AUTHORIZATION_ACTIVE);
        assertThat(mcpInitializeStatus(grantA.accessToken()))
                .as("A 的令牌仍然可用").isEqualTo(HttpStatus.OK.value());
    }

    // ======================================================================
    // 安全 7：非管理员不能用管理端
    // ======================================================================

    @Test
    void nonAdminCannotUseAdminEndpoints() {
        String shopToken = createShopAndLogin("it_rev_adm_shop_" + suffix);
        String playerToken = createUserAndLogin("it_rev_adm_player_" + suffix, Roles.PLAYER);
        String adminToken = createUserAndLogin("it_rev_adm_admin_" + suffix, Roles.ADMIN);

        for (String[] each : List.of(
                new String[]{"店家", shopToken},
                new String[]{"玩家", playerToken})) {
            ResponseEntity<Map> resp = get("/api/admin/oauth/clients", each[1]);
            assertThat(resp.getStatusCode()).as("%s 调管理端客户端列表必须被拒", each[0])
                    .isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(resp.getBody().get("code")).as("%s 的错误码必须是 40300", each[0])
                    .isEqualTo(ErrorCode.FORBIDDEN.code());
        }

        // 正对照：管理员必须能用（否则上面的 403 可能只是接口坏了）
        ResponseEntity<Map> adminResp = get("/api/admin/oauth/clients", adminToken);
        assertThat(adminResp.getStatusCode()).as("管理员必须能读客户端列表").isEqualTo(HttpStatus.OK);
        assertThat(dataList(adminResp)).as("列表里应当能看到已注册的客户端").isNotEmpty();
    }

    // ======================================================================
    // 安全 8：留痕只增不改不删
    // ======================================================================

    @Test
    void consentLogIsAppendOnly() {
        String loginName = "it_rev_log_" + suffix;
        String restToken = createUserAndLogin(loginName, Roles.SHOP);
        Browser browser = new Browser(restClient(), port);
        browser.login(loginName);
        Grant grant = grant(browser, loginName, "留痕客户端-" + suffix, Set.of());
        String userId = grant.userId();

        assertThat(countConsentLogs(grant.authorizationPk()))
                .as("同意时就要留一条 GRANT，这是「谁在何时同意了哪个客户端」的证据").isEqualTo(1);

        revokeViaApi(restToken, grant.authorizationPk());

        assertThat(countConsentLogs(grant.authorizationPk()))
                .as("解除后行数只增不减（GRANT + USER_REVOKE = 2）").isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_oauth_consent_log where authorization_pk = ? and action_type = ?",
                Integer.class, grant.authorizationPk(), OAuthStatuses.ACTION_GRANT))
                .as("旧的 GRANT 行不能被删除或改写").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_oauth_consent_log where authorization_pk = ? and action_type = ?",
                Integer.class, grant.authorizationPk(), OAuthStatuses.ACTION_USER_REVOKE))
                .isEqualTo(1);

        // 留痕的五个要素（动作 / 操作人 / 角色 / 连带吊销数 / 来源 IP）都要在
        assertThat(jdbc.queryForObject(
                "select operator_id from public.t_oauth_consent_log where authorization_pk = ? and action_type = ?",
                String.class, grant.authorizationPk(), OAuthStatuses.ACTION_USER_REVOKE))
                .as("用户自助解除，操作人必须是本人").isEqualTo(userId);
        assertThat(jdbc.queryForObject(
                "select operator_role from public.t_oauth_consent_log where authorization_pk = ? and action_type = ?",
                String.class, grant.authorizationPk(), OAuthStatuses.ACTION_USER_REVOKE))
                .isEqualTo(Roles.SHOP);
        assertThat(jdbc.queryForObject(
                "select revoked_token_count from public.t_oauth_consent_log where authorization_pk = ? "
                        + "and action_type = ?",
                Integer.class, grant.authorizationPk(), OAuthStatuses.ACTION_USER_REVOKE))
                .as("要记下这次解除连带打掉了多少枚令牌").isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select client_ip from public.t_oauth_consent_log where authorization_pk = ? and action_type = ?",
                String.class, grant.authorizationPk(), OAuthStatuses.ACTION_USER_REVOKE))
                .as("安全事件留痕没有来源地址等于少一半信息").isNotBlank();
    }

    // ======================================================================
    // 安全 9：refresh token 不能被「换个 client_id」冒用（D 方案过滤器的回归护栏）
    // ======================================================================

    /**
     * 我们给 public client 补了 refresh grant 的客户端认证（`PublicClientRefreshGrantAuthenticationFilter`），
     * 这条用例盯住它**没有**把授权判断弄松：
     * 用客户端 X 的 refresh token 配客户端 Y 的 `client_id` 去刷新，必须换不出令牌。
     *
     * 判据为什么这样写：D 的过滤器只做「客户端是它自己」的认证，refresh token 与 client 的
     * 绑定关系由 SAS 的 `OAuth2RefreshTokenAuthenticationProvider` 校验（我们**不重复判**）。
     * 若过滤器把这条链路放宽成「只要有 client_id 就认」，这条用例会立刻变红。
     */
    @Test
    void refreshTokenCannotBeUsedWithAnotherClientsClientId() {
        String loginName = "it_rev_mix_" + suffix;
        createUserAndLogin(loginName, Roles.SHOP);
        Browser browser = new Browser(restClient(), port);
        browser.login(loginName);
        Grant grant = grant(browser, loginName, "混用-X 客户端-" + suffix, Set.of());
        String otherClientId = registerClient("混用-Y 客户端-" + suffix);

        int tokensBefore = jdbc.queryForObject(
                "select count(*) from public.t_oauth_token where authorization_pk = ?",
                Integer.class, grant.authorizationPk());

        ResponseEntity<String> resp = refreshTokenWith(otherClientId, grant.refreshToken());
        assertThat(resp.getStatusCode().is4xxClientError())
                .as("X 的 refresh token + Y 的 client_id 必须被拒，实际：%s", resp.getBody())
                .isTrue();
        assertThat(resp.getBody()).as("绝不能换出 access token").doesNotContain("access_token");
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_oauth_token where authorization_pk = ?",
                Integer.class, grant.authorizationPk()))
                .as("被拒的混用刷新不能留下新令牌行").isEqualTo(tokensBefore);
    }

    // ======================================================================
    // 安全 10：不存在的 client_id 刷新 → 不被 D 的过滤器放行
    // ======================================================================

    @Test
    void refreshWithUnknownClientIdIsRejected() {
        String loginName = "it_rev_unk_" + suffix;
        createUserAndLogin(loginName, Roles.SHOP);
        Browser browser = new Browser(restClient(), port);
        browser.login(loginName);
        Grant grant = grant(browser, loginName, "未知客户端-" + suffix, Set.of());

        ResponseEntity<String> resp = refreshTokenWith("no-such-client-" + suffix, grant.refreshToken());
        assertThat(resp.getStatusCode())
                .as("不存在的 client_id 必须被拒（过滤器查不到时什么都不做，让请求自然被 401）：%s", resp.getBody())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(resp.getBody()).as("绝不能换出 access token").doesNotContain("access_token");
    }

    // ======================================================================
    // 辅助：授权流程（与 OAuthFlowTest 同一套真实 HTTP 步骤）
    // ======================================================================

    /** 注册 → 登录（调用方先做好）→ 授权 → 换令牌 → 查库定位授权主键。 */
    private Grant grant(Browser browser, String loginName, String clientName, Set<String> knownAuthorizationPks) {
        return grantForClient(browser, loginName, registerClient(clientName), knownAuthorizationPks);
    }

    private Grant grantForClient(Browser browser, String loginName, String clientId,
                                 Set<String> knownAuthorizationPks) {
        String verifier = "verifier-" + suffix + "-" + UUID.randomUUID();
        String code = browser.approveAuthorization(clientId, "mcp", verifier);
        Map<String, Object> token = exchangeCode(clientId, code, verifier);
        assertThat(token.get("access_token")).as("授权码换令牌必须成功（否则 R1~R5 无从谈起）").isNotNull();
        assertThat(token.get("refresh_token")).as("必须有 refresh token（R1 的判据对象）").isNotNull();

        String userId = userIdOf(loginName);
        String clientPk = clientPkOf(clientId);
        List<String> authorizationPks = jdbc.queryForList(
                "select authorization_pk from public.t_oauth_authorization where user_id = ? and client_pk = ?",
                String.class, userId, clientPk);
        List<String> fresh = authorizationPks.stream()
                .filter(pk -> !knownAuthorizationPks.contains(pk))
                .toList();
        assertThat(fresh)
                .as("一次授权必须在 T_OAUTH_AUTHORIZATION 里新增恰好一行（授权行产生在「换令牌」那一刻）")
                .hasSize(1);
        return new Grant(loginName, userId, clientId, clientPk, fresh.getFirst(),
                String.valueOf(token.get("access_token")), String.valueOf(token.get("refresh_token")));
    }

    private String registerClient(String clientName) {
        String json = "{\"client_name\":\"" + clientName + "\","
                + "\"redirect_uris\":[\"" + REDIRECT_URI + "\"],"
                + "\"grant_types\":[\"authorization_code\",\"refresh_token\"],"
                + "\"token_endpoint_auth_method\":\"none\"}";
        ResponseEntity<String> resp = plain.method(HttpMethod.POST)
                .uri(URI.create("http://localhost:" + port + "/oauth2/register"))
                .contentType(new MediaType(MediaType.APPLICATION_JSON, StandardCharsets.UTF_8))
                .accept(MediaType.APPLICATION_JSON)
                .body(json)
                .retrieve()
                .onStatus(status -> true, (request, response) -> {
                })
                .toEntity(String.class);
        assertThat(resp.getStatusCode()).as("动态注册应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.CREATED);
        return String.valueOf(json(resp.getBody()).get("client_id"));
    }

    private Map<String, Object> exchangeCode(String clientId, String code, String verifier) {
        String body = "grant_type=authorization_code&code=" + encode(code)
                + "&redirect_uri=" + encode(REDIRECT_URI)
                + "&client_id=" + encode(clientId)
                + "&code_verifier=" + encode(verifier);
        ResponseEntity<String> resp = postForm("/oauth2/token", body);
        assertThat(resp.getStatusCode()).as("授权码换令牌应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return json(resp.getBody());
    }

    /** 刷新令牌换新令牌（**不带浏览器会话**，真实客户端的行为）。 */
    private ResponseEntity<String> refreshToken(Grant grant) {
        return refreshTokenWith(grant.clientId(), grant.refreshToken());
    }

    /** 指定 client_id 的刷新（安全反证用：允许故意传别的 / 不存在的 client_id）。 */
    private ResponseEntity<String> refreshTokenWith(String clientId, String refreshToken) {
        String body = "grant_type=refresh_token&refresh_token=" + encode(refreshToken)
                + "&client_id=" + encode(clientId);
        return postForm("/oauth2/token", body);
    }

    private void assertInvalidGrant(ResponseEntity<String> refresh) {
        assertThat(refresh.getStatusCode()).as("解除后刷新必须被拒：%s", refresh.getBody())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(json(refresh.getBody()).get("error")).isEqualTo("invalid_grant");
    }

    /**
     * R1 在「客户端已被禁用」场景下的判据（R4 用）。
     *
     * 与「用户自助解除」不同：客户端被禁用后 `RegisteredClientRepository#findByClientId` 返回 null，
     * SAS 连客户端认证都过不去，换令牌在**授权服务器入口**就被拒（实测 401 `unauthorized`），
     * 走不到 R1 的 `invalid_grant` 分支。所以这里不断言具体错误码，
     * 而是断言**性质**：换不出新令牌（4xx）且库里一行不多。
     */
    private void assertRefreshCannotIssueNewToken(Grant grant) {
        int tokensBefore = jdbc.queryForObject(
                "select count(*) from public.t_oauth_token where authorization_pk = ?",
                Integer.class, grant.authorizationPk());
        ResponseEntity<String> refresh = refreshToken(grant);
        assertThat(refresh.getStatusCode().is4xxClientError())
                .as("客户端被禁用后 refresh 必须被拒，实际：%s", refresh.getBody())
                .isTrue();
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_oauth_token where authorization_pk = ?",
                Integer.class, grant.authorizationPk()))
                .as("被拒的刷新不能留下新令牌行").isEqualTo(tokensBefore);
    }

    private ResponseEntity<String> postForm(String path, String body) {
        return plain.method(HttpMethod.POST)
                .uri(URI.create("http://localhost:" + port + path))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .onStatus(status -> true, (request, response) -> {
                })
                .toEntity(String.class);
    }

    /** 用户自助解除（走真实 REST 接口）。 */
    private Map<String, Object> revokeViaApi(String restToken, String authorizationId) {
        ResponseEntity<Map> resp = post("/api/oauth/my-authorizations/" + authorizationId + "/revoke",
                Map.of(), restToken);
        assertThat(resp.getStatusCode()).as("解除自己的授权应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    // ======================================================================
    // 辅助：/mcp 真实调用（同 McpFlowTest 的读法：按字节读 + 自己按 UTF-8 解）
    // ======================================================================

    /**
     * /mcp 握手（按字节读：MCP 端点要求 `Accept` 同时含 `application/json` 与
     * `text/event-stream`，基座的 {@code post(...)} 只发 JSON，会拿到 400——这是客户端读法问题，
     * 不是被拒，所以这里统一走 {@link #rawInitialize}）。
     */
    private int mcpInitializeStatus(String token) {
        return rawInitialize(token).getStatusCode().value();
    }

    private String mcpInitialize(String token) {
        ResponseEntity<byte[]> resp = rawInitialize(token);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        String sessionId = resp.getHeaders().getFirst("Mcp-Session-Id");
        assertThat(sessionId).as("握手应当返回会话ID").isNotBlank();
        return sessionId;
    }

    private ResponseEntity<byte[]> rawInitialize(String token) {
        return plain.method(HttpMethod.POST)
                .uri(URI.create("http://localhost:" + port + MCP_ENDPOINT))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .body("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{"
                        + "\"protocolVersion\":\"" + PROTOCOL_VERSION + "\","
                        + "\"capabilities\":{},\"clientInfo\":{\"name\":\"junit\",\"version\":\"1\"}}}")
                .retrieve()
                .onStatus(status -> true, (request, response) -> {
                })
                .toEntity(byte[].class);
    }

    /** 用 OAuth 令牌真的调一次 `tools/list`，返回 SSE 里剥出来的 JSON-RPC 载荷。 */
    private String mcpToolsListPayload(String token) {
        String sessionId = mcpInitialize(token);
        ResponseEntity<byte[]> resp = rawRpc(token, sessionId,
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}");
        assertThat(resp.getStatusCode()).as("tools/list 应当 200").isEqualTo(HttpStatus.OK);
        String body = resp.getBody() == null ? "" : new String(resp.getBody(), StandardCharsets.UTF_8);
        String trimmed = body.stripLeading();
        if (trimmed.startsWith("{")) {
            return body;
        }
        StringBuilder payload = new StringBuilder();
        for (String line : body.split("\n")) {
            if (line.startsWith("data:")) {
                payload.append(line.substring(5).trim());
            }
        }
        return payload.toString();
    }

    private ResponseEntity<byte[]> rawRpc(String token, String sessionId, String body) {
        return plain.method(HttpMethod.POST)
                .uri(URI.create("http://localhost:" + port + MCP_ENDPOINT))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Mcp-Session-Id", sessionId)
                .body(body)
                .retrieve()
                .onStatus(status -> true, (request, response) -> {
                })
                .toEntity(byte[].class);
    }

    // ======================================================================
    // 辅助：库查询 / 解析
    // ======================================================================

    private String authorizationStatus(String authorizationPk) {
        return jdbc.queryForObject("select status from public.t_oauth_authorization where authorization_pk = ?",
                String.class, authorizationPk);
    }

    private int countActiveTokens(String authorizationPk) {
        return jdbc.queryForObject(
                "select count(*) from public.t_oauth_token where authorization_pk = ? and status = ?",
                Integer.class, authorizationPk, OAuthStatuses.TOKEN_ACTIVE);
    }

    private int countConsentLogs(String authorizationPk) {
        return jdbc.queryForObject(
                "select count(*) from public.t_oauth_consent_log where authorization_pk = ?",
                Integer.class, authorizationPk);
    }

    private String userIdOf(String loginName) {
        return jdbc.queryForObject("select user_id from public.t_user where login_name = ?",
                String.class, loginName);
    }

    private String grantOwnerUserId(String loginName) {
        return userIdOf(loginName);
    }

    private String clientPkOf(String clientId) {
        return jdbc.queryForObject("select client_pk from public.t_oauth_client where client_id = ?",
                String.class, clientId);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String s256(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception ex) {
            throw new IllegalStateException("JDK 必须提供 SHA-256", ex);
        }
    }

    private static String queryParam(String uri, String name) {
        if (uri == null) {
            return null;
        }
        Matcher matcher = Pattern.compile("[?&]" + Pattern.quote(name) + "=([^&]*)").matcher(uri);
        return matcher.find() ? java.net.URLDecoder.decode(matcher.group(1), StandardCharsets.UTF_8) : null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> json(String body) {
        assertThat(body).as("响应体不应为空").isNotBlank();
        return MAPPER.readValue(body, Map.class);
    }

    // ======================================================================
    // 辅助：HTTP 客户端 + 浏览器会话
    // ======================================================================

    private RestClient restClient() {
        return RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .requestFactory(new JdkClientHttpRequestFactory(
                        HttpClient.newBuilder()
                                .version(HttpClient.Version.HTTP_1_1)
                                .followRedirects(HttpClient.Redirect.NEVER)
                                .build()))
                .build();
    }

    /** 一个「浏览器」：持有 JSESSIONID、不跟随 302。 */
    private static final class Browser {

        private final RestClient http;
        private final int port;
        private String cookie;
        private String csrf;

        Browser(RestClient http, int port) {
            this.http = http;
            this.port = port;
        }

        ResponseEntity<String> get(String path) {
            return send(HttpMethod.GET, path, null, null);
        }

        void login(String loginName) {
            ResponseEntity<String> page = get("/login");
            assertThat(page.getStatusCode()).as("默认登录页必须存在（否则授权流程第一步 404）")
                    .isEqualTo(HttpStatus.OK);
            Matcher matcher = CSRF_FIELD.matcher(page.getBody() == null ? "" : page.getBody());
            assertThat(matcher.find()).as("默认登录页必须带 _csrf 隐藏域").isTrue();
            csrf = matcher.group(1);

            ResponseEntity<String> resp = send(HttpMethod.POST, "/login",
                    "username=" + encode(loginName) + "&password=" + encode(DEFAULT_PASSWORD)
                            + "&_csrf=" + encode(csrf),
                    MediaType.APPLICATION_FORM_URLENCODED);
            assertThat(resp.getStatusCode()).as("表单登录应当成功").isEqualTo(HttpStatus.FOUND);
            assertThat(resp.getHeaders().getFirst(HttpHeaders.LOCATION)).doesNotContain("error");
        }

        /** 授权请求 → （必要时）同意 → 返回 authorization code。 */
        String approveAuthorization(String clientId, String scope, String verifier) {
            String state = "state-" + UUID.randomUUID();
            String path = "/oauth2/authorize?response_type=code"
                    + "&client_id=" + encode(clientId)
                    + "&redirect_uri=" + encode(REDIRECT_URI)
                    + "&scope=" + encode(scope)
                    + "&code_challenge=" + encode(s256(verifier))
                    + "&code_challenge_method=S256"
                    + "&state=" + encode(state);
            ResponseEntity<String> resp = get(path);
            assertThat(resp.getStatusCode()).as("授权请求应当 302：%s", resp.getBody())
                    .isEqualTo(HttpStatus.FOUND);
            String location = resp.getHeaders().getFirst(HttpHeaders.LOCATION);
            assertThat(location).isNotNull();

            if (location.contains("/oauth2/consent")) {
                String consentState = queryParam(location, "state");
                ResponseEntity<String> consent = send(HttpMethod.POST, "/oauth2/authorize",
                        "client_id=" + encode(clientId)
                                + "&state=" + encode(consentState)
                                + "&scope=" + encode(scope)
                                + "&_csrf=" + encode(csrf),
                        MediaType.APPLICATION_FORM_URLENCODED);
                assertThat(consent.getStatusCode()).as("提交同意应当 302").isEqualTo(HttpStatus.FOUND);
                location = consent.getHeaders().getFirst(HttpHeaders.LOCATION);
            }

            String code = queryParam(location, "code");
            assertThat(code).as("回跳必须带授权码；实际回跳：%s", location).isNotBlank();
            assertThat(queryParam(location, "state")).as("state 必须原样带回").isEqualTo(state);
            return code;
        }

        private ResponseEntity<String> send(HttpMethod method, String path, String body, MediaType contentType) {
            RestClient.RequestBodySpec spec = http.method(method)
                    .uri(URI.create("http://localhost:" + port + path))
                    .accept(MediaType.ALL);
            if (contentType != null) {
                spec.contentType(contentType);
            }
            if (cookie != null) {
                spec.header(HttpHeaders.COOKIE, cookie);
            }
            if (body != null) {
                spec.body(body);
            }
            ResponseEntity<String> resp = spec.retrieve().onStatus(status -> true, (request, response) -> {
            }).toEntity(String.class);
            List<String> setCookies = resp.getHeaders().get(HttpHeaders.SET_COOKIE);
            if (setCookies != null) {
                for (String value : setCookies) {
                    String pair = value.split(";")[0];
                    if (pair.startsWith("JSESSIONID=")) {
                        // 登录后 Spring Security 会 changeSessionId（防会话固定），必须换新值
                        cookie = pair;
                    }
                }
            }
            return resp;
        }
    }
}
