package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.oauth.OAuthConsentController;
import com.flyfish.prd.oauth.OAuthDiscoveryController;
import com.flyfish.prd.oauth.OAuthStatuses;
import com.flyfish.prd.oauth.OAuthTokenDigests;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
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
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * OAuth 2.1 授权服务器 + MCP 发现端点 + 动态注册的端到端测试（批次 90 / D112，契约 §87）。
 *
 * ## 为什么必须走**真实 HTTP + 真实会话**，不能只调 service
 *
 * 这一层要验的东西全在过滤器链上：formLogin 的会话、CSRF、`AuthorizationFilter` 与 SAS 端点
 * 过滤器的先后顺序、PKCE 校验、`aud` 自定义、动态注册的匿名可达性。只调 service 或 MockMvc
 * 会把「链上顺序」这个本批最容易出错的部分整段跳过——本批收尾发现的 5 个缺陷（登录页 404、
 * 注册被 401、PRM 被抢答、动态注册无 scope、registered_by 记成 MANUAL）**全部**是链上问题，
 * 一条都测不出来。
 *
 * ## 完整 PKCE 流程（本类最重要的一条，步骤都在 {@link Browser} 里）
 *
 * 1. `POST /oauth2/register` 动态注册 → 拿 `client_id`（匿名，RFC 7591）；
 * 2. `GET /login` → 默认登录页（带 `_csrf`）→ `POST /login` 表单登录拿会话；
 * 3. `GET /oauth2/authorize`（带 `code_challenge`=S256）→ 302 到同意页；
 * 4. `POST /oauth2/authorize`（提交 `client_id`/`state`/`scope`）→ 302 回 `redirect_uri?code=...`；
 * 5. `POST /oauth2/token`（**不带浏览器会话**，真实客户端就是这么换的）→ access/refresh token。
 *
 * ## 断言口径：能查库就查库
 *
 * 授权服务器的内部状态（授权行、令牌摘要、留痕）只能从库里证。所以「拿到令牌」之后
 * 还要证明「库里有一行 ACTIVE 授权 + 两行 ACTIVE 令牌 + 一枚 GRANT 留痕」，
 * 否则「换到了令牌」可能只是一段没落库的 JSON。
 */
class OAuthFlowTest extends AbstractApiTest {

    /** 测试用回调地址：不真的起服务，只要求与注册时**逐字相同**（SAS 做精确匹配）。 */
    private static final String REDIRECT_URI = "http://127.0.0.1:33333/callback";

    private static final String MCP_ENDPOINT = "/mcp";
    private static final String PROTOCOL_VERSION = "2025-06-18";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 默认登录页里的 CSRF 隐藏域（`name="_csrf" ... value="..."`）。 */
    private static final Pattern CSRF_FIELD = Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"");

    @Value("${app.oauth.issuer}")
    private String issuer;

    @Value("${app.oauth.resource-identifier}")
    private String resourceIdentifier;

    @Value("${app.oauth.access-token-minutes}")
    private long accessTokenMinutes;

    @Value("${app.oauth.refresh-token-days}")
    private long refreshTokenDays;

    /** 无会话、不跟随 302 的客户端（读 `Location` 里的 code / error 必须不跟随）。 */
    private RestClient plain;

    @BeforeEach
    void setUpOAuthClient() {
        plain = restClient();
    }

    // ======================================================================
    // 1. RFC 9728 受保护资源元数据（MCP MUST #1 / #2）
    // ======================================================================

    /**
     * 客户端被 401 打回来之后，**在没有任何令牌**的情况下读这一份，才知道该去哪个授权服务器
     * 要令牌、该请求哪个 scope。所以它既必须匿名可读，内容也必须指向本系统。
     *
     * 三个字段各有硬约束（不是「有几个字段就行」）：
     * - `resource` 必须等于 `app.oauth.resource-identifier`：它要与签发的 access token 里的
     *   `aud` 一致，客户端才会把令牌带来；用请求 Host 拼在反代 / 多域名下会直接对不上；
     * - `authorization_servers` 非空（MCP MUST #2）；
     * - `scopes_supported` 含 `mcp`：客户端据此决定授权请求带哪个 scope
     *   （PRM 与 AS 元数据现在都输出它：AS 侧由 `OAuthServerConfig` 的 metadata customizer 补）。
     */
    @Test
    void protectedResourceMetadataIsPublicAndPointsToAuthorizationServer() {
        ResponseEntity<String> resp = plain.method(HttpMethod.GET)
                .uri(OAuthDiscoveryController.PROTECTED_RESOURCE_METADATA_PATH)
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .onStatus(status -> true, (request, response) -> {
                })
                .toEntity(String.class);

        assertThat(resp.getStatusCode()).as("受保护资源元数据必须匿名可读（MCP 引导链第一站）")
                .isEqualTo(HttpStatus.OK);

        Map<String, Object> metadata = json(resp.getBody());
        assertThat(metadata.get("resource"))
                .as("resource 必须等于 app.oauth.resource-identifier（不是请求 Host）")
                .isEqualTo(resourceIdentifier);
        assertThat(stringList(metadata.get("authorization_servers")))
                .as("MCP 2025-06-18 MUST #2：authorization_servers 至少一个，且指向本系统 issuer")
                .isNotEmpty()
                .contains(issuer);
        assertThat(stringList(metadata.get("scopes_supported")))
                .as("客户端据此决定请求哪个 scope；本系统只有 mcp")
                .contains("mcp");
        assertThat(stringList(metadata.get("bearer_methods_supported")))
                .as("只支持 Authorization 头传令牌（不支持 query 传，URL 会进日志 / Referer）")
                .contains("header");
    }

    /**
     * RFC 9728 §3.1 的**规范地址**（带资源路径后缀）必须与根形式返回**逐字段一致**的完整文档。
     *
     * 这是外部缺陷报告 D2（2026-11-11）的回归用例：后缀形式一度落到 api 链、由
     * `OAuth2ProtectedResourceMetadataFilter` 的默认值作答——`resource` 由请求拼、
     * 没有 `authorization_servers`、没有 `scopes_supported`、`tls_client_certificate_bound_access_tokens`
     * 还是 `true`。官方 MCP SDK 的发现顺序是「先路径感知、404 才回退」，所以那份残缺文档会被直接采用。
     */
    @Test
    void protectedResourceMetadataSuffixPathIsComplete() {
        String resourcePath = URI.create(resourceIdentifier).getRawPath();
        ResponseEntity<String> suffix = getPlain(
                OAuthDiscoveryController.PROTECTED_RESOURCE_METADATA_PATH + resourcePath);
        ResponseEntity<String> root = getPlain(OAuthDiscoveryController.PROTECTED_RESOURCE_METADATA_PATH);

        assertThat(suffix.getStatusCode())
                .as("规范地址必须匿名可读（%s）", OAuthDiscoveryController.PROTECTED_RESOURCE_METADATA_PATH
                        + resourcePath)
                .isEqualTo(HttpStatus.OK);

        Map<String, Object> suffixDoc = json(suffix.getBody());
        assertThat(suffixDoc.get("resource")).isEqualTo(resourceIdentifier);
        assertThat(stringList(suffixDoc.get("authorization_servers")))
                .as("MCP 2025-06-18 MUST #2：authorization_servers 至少一个").isNotEmpty().contains(issuer);
        assertThat(stringList(suffixDoc.get("scopes_supported")))
                .as("客户端据此决定授权请求带哪个 scope").contains("mcp");
        assertThat(stringList(suffixDoc.get("bearer_methods_supported"))).contains("header");
        assertThat(suffixDoc.get("tls_client_certificate_bound_access_tokens"))
                .as("本系统不支持 mTLS 绑定令牌，必须是 false（默认值是 true，会误导客户端）")
                .isEqualTo(Boolean.FALSE);

        assertThat(suffixDoc).as("两份文档必须逐字段一致（同一份 customizer 作答）")
                .isEqualTo(json(root.getBody()));
    }

    // ======================================================================
    // 2. RFC 8414 授权服务器元数据（MCP MUST #4）
    // ======================================================================

    @Test
    void authorizationServerMetadataIsPublic() {
        ResponseEntity<String> resp = getPlain("/.well-known/oauth-authorization-server");
        assertThat(resp.getStatusCode()).as("授权服务器元数据必须匿名可读").isEqualTo(HttpStatus.OK);

        Map<String, Object> metadata = json(resp.getBody());
        assertThat(metadata.get("issuer")).as("issuer 来自 app.oauth.issuer，是发给客户端的权威标识")
                .isEqualTo(issuer);
        assertThat(metadata.get("authorization_endpoint"))
                .isEqualTo(trimTrailingSlash(issuer) + "/oauth2/authorize");
        assertThat(metadata.get("token_endpoint"))
                .isEqualTo(trimTrailingSlash(issuer) + "/oauth2/token");
        assertThat(metadata.get("jwks_uri"))
                .as("客户端要用它取公钥自己验签 RS256 令牌")
                .isEqualTo(trimTrailingSlash(issuer) + "/oauth2/jwks");
        assertThat(metadata.get("registration_endpoint"))
                .as("动态注册端点（RFC 7591）必须出现在元数据里")
                .isEqualTo(trimTrailingSlash(issuer) + "/oauth2/register");
        assertThat(stringList(metadata.get("code_challenge_methods_supported")))
                .as("只支持 S256（MCP MUST #8 要求 PKCE）")
                .contains("S256");
    }

    /**
     * 外部缺陷报告 D3 / D4（2026-11-11）：元数据必须**广告公钥客户端**与 `scopes_supported`。
     *
     * 服务端一直实际接受 `token_endpoint_auth_method: "none"`（PKCE、无 secret），但元数据里
     * `token_endpoint_auth_methods_supported` 没有 `none`；按 RFC 8414 从元数据挑方法的客户端
     * 会挑 `client_secret_post`，于是 MCP 客户端被注册成**机密客户端**——本不需要的 secret
     * 要落到客户端磁盘上。`scopes_supported` 是 RFC 8414 的可选字段，顺手补上。
     */
    @Test
    void authorizationServerMetadataAdvertisesPublicClientAndScopes() {
        Map<String, Object> metadata = json(getPlain("/.well-known/oauth-authorization-server").getBody());

        assertThat(stringList(metadata.get("token_endpoint_auth_methods_supported")))
                .as("MCP 要的是公钥客户端（PKCE、无 client_secret），必须广告 none")
                .contains("none");
        assertThat(stringList(metadata.get("scopes_supported")))
                .as("AS 元数据也要给出 scope，客户端可能只读这一份").contains("mcp");
    }

    // ======================================================================
    // 3. 匿名打 /mcp：401 + WWW-Authenticate（MCP MUST #3）
    // ======================================================================

    /**
     * 没有这个头，客户端只知道「401」，不知道该去哪授权——线上表现是「无法认证但没更多信息」。
     *
     * 头里的地址必须是 **配置拼出来的**（`app.oauth.issuer` + RFC 9728 §3.1 的**规范路径**，
     * 即 well-known 插在 host 与资源路径之间：本系统 resource 是 `<issuer>/mcp`，
     * 所以规范地址带 `/mcp` 后缀），不能是请求 Host。
     *
     * 而且**指向即有效**：断言里要真的 GET 这个地址，证明它不是一条指向残缺文档的字符串
     * （外部缺陷报告 D2 的反例：后缀形式 200 但缺 `authorization_servers`）。
     */
    @Test
    void anonymousMcpRequestReturns401WithWwwAuthenticate() {
        ResponseEntity<Map> resp = post(MCP_ENDPOINT, initializeBody(1), null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(resp.getBody().get("code")).as("仍走统一响应包装").isEqualTo(ErrorCode.UNAUTHORIZED.code());

        String resourcePath = URI.create(resourceIdentifier).getRawPath();
        String expected = "Bearer resource_metadata=\"" + trimTrailingSlash(issuer)
                + OAuthDiscoveryController.PROTECTED_RESOURCE_METADATA_PATH + resourcePath + "\"";
        String header = resp.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE);
        assertThat(header)
                .as("MCP 2025-06-18 MUST #3：401 必须带 WWW-Authenticate，且指向 RFC 9728 §3.1 规范地址")
                .isEqualTo(expected);

        // 指向即有效：真的去读一次，必须拿到完整文档（不是 404、不是缺 authorization_servers 的残缺版）。
        // ⚠️ 只取**路径**在本测试服务上读：头里的 host 来自 `app.oauth.issuer`（配置的权威地址，
        // 生产上是那个域名），而测试服务跑在随机端口上——按绝对地址去连会连到 8080。
        String metadataUrl = resourceMetadataUrlOf(header);
        ResponseEntity<String> metadata = getPlain(URI.create(metadataUrl).getRawPath());
        assertThat(metadata.getStatusCode())
                .as("挑战头里的地址必须可读（指向 404 是客户端最难自查的失败）").isEqualTo(HttpStatus.OK);
        assertThat(stringList(json(metadata.getBody()).get("authorization_servers")))
                .as("读到的 PRM 必须含 authorization_servers（MCP MUST #2）").isNotEmpty();
    }

    // ======================================================================
    // 4. RFC 7591 动态客户端注册
    // ======================================================================

    /**
     * 注册必须**匿名可达**（MCP 客户端没有浏览器会话），并且落库来源要记成 DYNAMIC
     * （排查「这个客户端是怎么进来的」唯一依据）。
     *
     * 另外钉住一条口径：DYNAMIC 客户端的 scope **由服务端一律覆盖成 `mcp`**
     * （本系统唯一 scope）。不覆盖的话，客户端自报的 scope 会原样落库，授权端点随后以
     * `invalid_scope` 拒绝，等于「注册成功但永远授权不了」——比注册失败更难查。
     */
    @Test
    void dynamicClientRegistrationWorks() {
        String clientName = "测试客户端-" + suffix;
        String clientId = registerClient(clientName);

        assertThat(jdbc.queryForObject(
                "select registered_by from public.t_oauth_client where client_id = ?", String.class, clientId))
                .as("动态注册落库来源必须是 DYNAMIC（不是 MANUAL）")
                .isEqualTo(OAuthStatuses.SOURCE_DYNAMIC);
        assertThat(jdbc.queryForObject(
                "select status from public.t_oauth_client where client_id = ?", String.class, clientId))
                .isEqualTo(OAuthStatuses.CLIENT_ENABLED);
        assertThat(jdbc.queryForObject(
                "select scopes from public.t_oauth_client where client_id = ?", String.class, clientId))
                .as("DYNAMIC 客户端的 scope 一律由服务端覆盖成 mcp（不采信请求值）")
                .isEqualTo("mcp");
        assertThat(jdbc.queryForObject(
                "select redirect_uris from public.t_oauth_client where client_id = ?", String.class, clientId))
                .as("登记过的回调地址要落库（授权时精确匹配的唯一依据）")
                .contains(REDIRECT_URI);
    }

    /**
     * 外部缺陷报告 D1（P1，2026-11-11）：**带 `scope` 的动态注册必须成功**。
     *
     * RFC 7591 §2 把 `scope` 定为标准客户端元数据字段；MCP 官方 SDK 在 DCR 时**一定**会带它
     * （取自 PRM 的 `scopes_supported`）。SAS 7.1.2 默认校验器会以 `invalid_scope` 拒绝整条请求，
     * 于是「任何按规范实现的客户端」都注册不进来——修复方式见 `OAuthServerConfig` 的 DCR 段。
     *
     * 判据用**官方 SDK 形态的请求体**（含 `response_types`、`token_endpoint_auth_method: "none"`）。
     */
    @Test
    void dynamicRegistrationAcceptsScopeFromMcpClients() {
        String clientName = "SDK 形态客户端-" + suffix;
        ResponseEntity<String> resp = postRegistration(sdkStyleRegistrationBody(clientName, "mcp"));

        assertThat(resp.getStatusCode())
                .as("带 scope 的 DCR 必须成功（D1）：%s", resp.getBody())
                .isEqualTo(HttpStatus.CREATED);
        Map<String, Object> body = json(resp.getBody());
        String clientId = String.valueOf(body.get("client_id"));
        assertThat(clientId).isNotBlank().isNotEqualTo("null");
        assertThat(body.get("token_endpoint_auth_method"))
                .as("请求了 none 就必须注册成公钥客户端（否则客户端要落盘一个多余的 secret）")
                .isEqualTo("none");
        assertThat(body.get("scope")).as("响应里的 scope 是服务端归一化后的值").isEqualTo("mcp");
        assertThat(jdbc.queryForObject(
                "select scopes from public.t_oauth_client where client_id = ?", String.class, clientId))
                .isEqualTo("mcp");
        assertThat(jdbc.queryForObject(
                "select registered_by from public.t_oauth_client where client_id = ?", String.class, clientId))
                .as("带 scope 的 DCR 也是动态注册，来源不能记错").isEqualTo(OAuthStatuses.SOURCE_DYNAMIC);
    }

    /**
     * 客户端自报一个**不认识的 scope**时：注册仍成功，但落库值必须是 `mcp`。
     *
     * 为什么不直接 400：拒绝会让「客户端多带一个本系统没有的 scope」变成整条注册失败，
     * 而服务端只有一个 scope，归一化是更宽容也更安全的选择；原样落库才是真正的坑
     * （授权端点会以 `invalid_scope` 拒绝，用户看到的是「注册成功但授权永远失败」）。
     */
    @Test
    void dynamicRegistrationNormalizesClientReportedScope() {
        ResponseEntity<String> resp = postRegistration(sdkStyleRegistrationBody("越权 scope 客户端-" + suffix, "bogus"));

        assertThat(resp.getStatusCode()).as("不认识的 scope 不该让整条注册失败：%s", resp.getBody())
                .isEqualTo(HttpStatus.CREATED);
        String clientId = String.valueOf(json(resp.getBody()).get("client_id"));
        assertThat(jdbc.queryForObject(
                "select scopes from public.t_oauth_client where client_id = ?", String.class, clientId))
                .as("客户端自报 bogus，落库必须是 mcp（本系统唯一 scope）").isEqualTo("mcp");
    }

    // ======================================================================
    // 5. 完整授权码 + PKCE 流程（本类核心）
    // ======================================================================

    /**
     * 走完整流程拿令牌，然后同时用 **JWT claims** 与 **库内状态** 两头证明：
     * - `aud` 含本 MCP 资源标识（MCP MUST #6；不在 `aud` 里的令牌在 /mcp 侧会被拒）；
     * - `exp - iat` 就是配置的 access token 有效期（15 分钟，不是默认值 / 不是别的 TTL）；
     * - `sub` 是 `T_USER.user_id`（不是登录名——两条身份线不能混）；
     * - `userType` 在（MCP 工具的权限判据读它；缺了 OAuth 身份没有任何角色）；
     * - 库里有一行 ACTIVE 授权（scopes=mcp）+ 两行 ACTIVE 令牌（access/refresh，**只存摘要**）
     *   + 一条 GRANT 留痕。
     *
     * 令牌交换刻意**不带浏览器会话 cookie**：真实 MCP 客户端没有用户会话，
     * 如果这里靠 cookie 才成功，生产上就是死的。
     */
    @Test
    void authorizationCodeFlowWithPkceIssuesTokenWithCorrectAudience() throws Exception {
        assertThat(refreshTokenDays).as("refresh token 有效期应当远长于 access token（短期 access + 长期 refresh）")
                .isGreaterThan(0);

        String loginName = "it_oauth_flow_" + suffix;
        createUserAndLogin(loginName, Roles.SHOP);
        String clientId = registerClient("流程客户端-" + suffix);

        Browser browser = new Browser(restClient(), port);
        browser.login(loginName);
        String verifier = "verifier-" + suffix + "-0123456789abcdef";
        String code = browser.approveAuthorization(clientId, "mcp", verifier);

        Map<String, Object> token = exchangeCode(clientId, code, verifier);
        assertThat(token.get("token_type")).as("OAuth 2.1 的令牌类型").isEqualTo("Bearer");
        assertThat(token.get("scope")).as("实际授予的 scope 要与请求的一致").isEqualTo("mcp");
        assertThat(token.get("access_token")).as("必须拿到 access token").isNotNull();
        // ⚠️ 不能用 String.valueOf(...).isNotBlank()：null 会变成字符串 "null"，断言会假绿
        assertThat(token.get("refresh_token"))
                .as("必须拿到 refresh token（用户拍板的「长期 refresh 30 天」口径）").isNotNull();
        long expiresIn = number(token.get("expires_in"));
        assertThat(expiresIn)
                .as("expires_in 应当是 15 分钟（SAS 按剩余 TTL 取整，允许 5 秒抖动；"
                        + "精确值由下面 JWT 的 exp-iat 钉住）")
                .isBetween(accessTokenMinutes * 60 - 5, accessTokenMinutes * 60);

        // ---------- JWT claims ----------
        Map<String, Object> claims = jwtClaims(String.valueOf(token.get("access_token")));
        String userId = userIdOf(loginName);
        assertThat(claims.get("sub")).as("sub 必须是 T_USER.user_id（不是登录名）").isEqualTo(userId);
        assertThat(audienceOf(claims)).as("MCP MUST #6：aud 必须含本资源标识，否则 /mcp 会拒")
                .contains(resourceIdentifier);
        assertThat(claims.get("iss")).as("iss 来自 app.oauth.issuer").isEqualTo(issuer);
        assertThat(claims.get("userType")).as("MCP 工具的权限判据读这个 claim（缺了没有角色）")
                .isEqualTo(Roles.SHOP);
        assertThat(claims.get("client_id")).as("排查用：这枚令牌是哪个客户端拿到的").isEqualTo(clientId);
        long iat = number(claims.get("iat"));
        long exp = number(claims.get("exp"));
        assertThat(exp - iat).as("access token 有效期 = app.oauth.access-token-minutes（15 分钟）")
                .isEqualTo(accessTokenMinutes * 60);

        // ---------- 库内状态：授权行 / 令牌行 / 留痕 ----------
        String clientPk = clientPkOf(clientId);
        String authorizationPk = jdbc.queryForObject(
                "select authorization_pk from public.t_oauth_authorization where user_id = ? and client_pk = ?",
                String.class, userId, clientPk);
        assertThat(authorizationPk).as("authorization_pk 是协议侧授权 id 去横杠（32 位）").hasSize(32);
        assertThat(jdbc.queryForObject(
                "select status from public.t_oauth_authorization where authorization_pk = ?",
                String.class, authorizationPk))
                .isEqualTo(OAuthStatuses.AUTHORIZATION_ACTIVE);
        assertThat(jdbc.queryForObject(
                "select scopes from public.t_oauth_authorization where authorization_pk = ?",
                String.class, authorizationPk))
                .isEqualTo("mcp");

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_oauth_token where authorization_pk = ?",
                Integer.class, authorizationPk))
                .as("一次授权码换令牌会登记 access + refresh 两枚").isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_oauth_token where authorization_pk = ? and token_type = ?",
                Integer.class, authorizationPk, OAuthStatuses.TOKEN_TYPE_REFRESH))
                .as("SAS 7.1.2 默认拒发 public client 的 refresh token，本系统补发后库里必须有 REFRESH 行（缺陷 ⑥）")
                .isEqualTo(1);
        String accessHash = OAuthTokenDigests.sha256Hex(String.valueOf(token.get("access_token")));
        assertThat(jdbc.queryForObject(
                "select token_type from public.t_oauth_token where token_hash = ?", String.class, accessHash))
                .as("T_OAUTH_TOKEN 只存摘要，按摘要能精确命中 access 行").isEqualTo(OAuthStatuses.TOKEN_TYPE_ACCESS);
        assertThat(jdbc.queryForObject(
                "select status from public.t_oauth_token where token_hash = ?", String.class, accessHash))
                .isEqualTo(OAuthStatuses.TOKEN_ACTIVE);
        String refreshHash = OAuthTokenDigests.sha256Hex(String.valueOf(token.get("refresh_token")));
        assertThat(jdbc.queryForObject(
                "select token_type from public.t_oauth_token where token_hash = ?", String.class, refreshHash))
                .isEqualTo(OAuthStatuses.TOKEN_TYPE_REFRESH);
        assertThat(jdbc.queryForObject(
                "select expires_at from public.t_oauth_token where token_hash = ?", java.sql.Timestamp.class,
                refreshHash))
                .as("refresh token 的到期时间必须落库（30 天口径，判据在库里）").isNotNull();

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_oauth_consent_log where authorization_pk = ? and action_type = ?",
                Integer.class, authorizationPk, OAuthStatuses.ACTION_GRANT))
                .as("同意要留痕（GRANT），这是「谁在何时同意了哪个客户端」的证据").isEqualTo(1);

        // ---------- ⑥ 的核心事实：补发的 refresh token **真的能换出新令牌** ----------
        //
        // 只断言「响应里有 refresh_token」是不够的：那枚令牌可能只是被发出来、SAS 后续不认。
        // 所以必须真的拿它打一次 grant_type=refresh_token，并且证明换出来的是**另一枚** access token。
        ResponseEntity<String> refreshed = refreshToken(clientId, String.valueOf(token.get("refresh_token")));
        assertThat(refreshed.getStatusCode())
                .as("补发的 refresh token 必须能换新令牌（⑥ 方案成立的唯一硬证据）：%s", refreshed.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> refreshedToken = json(refreshed.getBody());
        assertThat(refreshedToken.get("access_token")).as("刷新必须返回新的 access token").isNotNull();
        assertThat(refreshedToken.get("access_token")).as("新 access token 不能与旧的原样相同")
                .isNotEqualTo(token.get("access_token"));
        assertThat(audienceOf(jwtClaims(String.valueOf(refreshedToken.get("access_token")))))
                .as("刷新换来的 access token 也必须带正确的 aud（否则刷新一次就掉权限）")
                .contains(resourceIdentifier);

        // 刷新只新增 ACCESS 行（reuseRefreshTokens=true 不轮换，REFRESH 行不该变多）
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_oauth_token where authorization_pk = ? and token_type = ?",
                Integer.class, authorizationPk, OAuthStatuses.TOKEN_TYPE_ACCESS))
                .as("刷新后应当有 2 枚 ACCESS 行（授权码那枚 + 刷新换来的那枚）").isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_oauth_token where authorization_pk = ? and token_type = ?",
                Integer.class, authorizationPk, OAuthStatuses.TOKEN_TYPE_REFRESH))
                .as("不轮换：REFRESH 行仍然只有 1 枚").isEqualTo(1);
    }

    // ======================================================================
    // 6. PKCE 是硬要求
    // ======================================================================

    /**
     * 不带 `code_challenge` 的授权请求必须**被拒**，而且是「授权请求校验阶段就被拒」：
     * 302 回客户端并带 `error=invalid_request`，**不能**出现 `code=`。
     *
     * 同时给一条正对照（带 challenge 的同一请求进入同意页）：否则「被拒」可能只是因为
     * 这个客户端 / 请求本来就是坏的，分不清是 PKCE 闸门生效还是别的问题。
     */
    @Test
    void pkceIsRequired() throws Exception {
        String loginName = "it_oauth_pkce_" + suffix;
        createUserAndLogin(loginName, Roles.SHOP);
        String clientId = registerClient("PKCE 客户端-" + suffix);
        Browser browser = new Browser(restClient(), port);
        browser.login(loginName);
        String verifier = "verifier-" + suffix + "-0123456789abcdef";

        // 正对照：带 S256 challenge → 请求通过校验，进入同意页（不是错误回跳）
        ResponseEntity<String> withPkce = browser.get(authorizePath(clientId, "mcp",
                s256(verifier), "state-" + suffix, REDIRECT_URI));
        assertThat(withPkce.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(withPkce.getHeaders().getFirst(HttpHeaders.LOCATION))
                .as("带 PKCE 的授权请求应当进入同意页（而不是错误回跳）")
                .isNotNull()
                .doesNotContain("error=");

        // 反面对照：不带 code_challenge → 拒绝
        ResponseEntity<String> withoutPkce = browser.get(authorizePath(clientId, "mcp",
                null, "state-no-pkce-" + suffix, REDIRECT_URI));
        assertThat(withoutPkce.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        String location = withoutPkce.getHeaders().getFirst(HttpHeaders.LOCATION);
        assertThat(location).as("被拒时应当回跳到客户端 redirect_uri").startsWith(REDIRECT_URI);
        assertThat(queryParam(location, "error")).as("必须是 invalid_request").isEqualTo("invalid_request");
        assertThat(queryParam(location, "error_description"))
                .as("错误要能指明是 code_challenge 缺失，否则客户端无从修复")
                .contains("code_challenge");
        assertThat(queryParam(location, "code")).as("绝不能签发授权码").isNull();
    }

    // ======================================================================
    // 7. redirect_uri 必须精确匹配
    // ======================================================================

    /**
     * 这是防重定向攻击的**唯一**落点：多一个字符（本用例多一段 `/evil`）就必须拒绝，
     * 且**不能**把用户重定向到那个未登记的地址（否则攻击者能拿到 code）。
     *
     * 正对照用同一个客户端 + 逐字相同的回调地址：证明拒绝的是「不精确匹配」这件事本身，
     * 而不是这个客户端 / 这个请求坏了。
     */
    @Test
    void redirectUriMustMatchExactly() throws Exception {
        String loginName = "it_oauth_redirect_" + suffix;
        createUserAndLogin(loginName, Roles.SHOP);
        String clientId = registerClient("回调校验客户端-" + suffix);
        Browser browser = new Browser(restClient(), port);
        browser.login(loginName);
        String verifier = "verifier-" + suffix + "-0123456789abcdef";
        String challenge = s256(verifier);

        ResponseEntity<String> exact = browser.get(authorizePath(clientId, "mcp", challenge,
                "state-exact-" + suffix, REDIRECT_URI));
        assertThat(exact.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(exact.getHeaders().getFirst(HttpHeaders.LOCATION))
                .as("逐字相同的回调地址必须通过校验（进入同意页，不是错误回跳）")
                .isNotNull()
                .doesNotContain("error=");

        ResponseEntity<String> evil = browser.get(authorizePath(clientId, "mcp", challenge,
                "state-evil-" + suffix, REDIRECT_URI + "/evil"));
        assertThat(evil.getHeaders().getFirst(HttpHeaders.LOCATION))
                .as("绝不能重定向到未登记的回调地址（否则 code 会落到攻击者手里）")
                .isNull();
        assertThat(evil.getStatusCode().is4xxClientError())
                .as("未登记的回调地址必须被拒（实测 401：SAS 的校验过滤器抛异常后走 /error，"
                        + "被 api 链包装成 401；状态码不理想但不影响「拒绝」这个判据）")
                .isTrue();
        assertThat(evil.getBody()).as("响应里不能出现授权码").doesNotContain("code=");
    }

    // ======================================================================
    // 8. 角色闸门：玩家没有「授权」这件事（批次 92 / D114）
    // ======================================================================

    /**
     * 玩家调「我的授权」的 3 个端点必须一律 `40300`。
     *
     * 为什么要单独一条用例：批次 90/91 时这三个端点是「登录即可」，玩家顶栏还挂着
     * 「我的授权」入口；而 MCP 的**每个**工具第一行都是 `assertShopRole()`——
     * 玩家授权完拿到一枚调不出任何工具的令牌，看起来就像系统坏了。
     * 用户 2026-11-10 用玩家账号截图发现了这个口子（D114）。
     *
     * 正对照同时给：同一个端店家必须 200，否则「玩家 403」可能只是端点整体坏了。
     */
    @Test
    void playerIsForbiddenOnMyAuthorizationEndpoints() {
        String playerLoginName = "it_oauth_role_player_" + suffix;
        String playerToken = createUserAndLogin(playerLoginName, Roles.PLAYER);
        String shopLoginName = "it_oauth_role_shop_" + suffix;
        String shopToken = createUserAndLogin(shopLoginName, Roles.SHOP);

        // 正对照：店家能读列表（端点本身是通的）
        ResponseEntity<Map> shopList = get("/api/oauth/my-authorizations", shopToken);
        assertThat(shopList.getStatusCode()).as("店家必须能读自己的授权列表：%s", shopList.getBody())
                .isEqualTo(HttpStatus.OK);

        // 负面：玩家三个端点全部 403 + 40300
        ResponseEntity<Map> playerList = get("/api/oauth/my-authorizations", playerToken);
        assertThat(playerList.getStatusCode())
                .as("玩家读「我的授权」必须 403（D114：玩家没有 MCP 授权这回事）")
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(playerList.getBody())
                .as("错误码必须是 40300（角色不对），不是 40302 / 404").containsEntry("code",
                        ErrorCode.FORBIDDEN.code());

        ResponseEntity<Map> playerRevoke = post(
                "/api/oauth/my-authorizations/" + UUID.randomUUID() + "/revoke", Map.of(), playerToken);
        assertThat(playerRevoke.getStatusCode())
                .as("玩家解除授权必须 403：即使 id 是假的，也应当先被角色闸门挡下").isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(playerRevoke.getBody()).containsEntry("code", ErrorCode.FORBIDDEN.code());

        ResponseEntity<Map> playerRevokeAll = post("/api/oauth/my-authorizations/revoke-all", Map.of(), playerToken);
        assertThat(playerRevokeAll.getStatusCode()).as("玩家「全部解除」必须 403").isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(playerRevokeAll.getBody()).containsEntry("code", ErrorCode.FORBIDDEN.code());
    }

    /**
     * 同意页必须**显示当前登录账号**。
     *
     * 身份由浏览器会话决定，客户端看不见是哪个账号；不显示的话，
     * 浏览器里正好登着另一个店家时会**静默授成那个店家**（授权成功、不报错，但操作的是别人的内容）。
     */
    @Test
    void consentPageShowsCurrentAccount() {
        String loginName = "it_oauth_consent_shop_" + suffix;
        createUserAndLogin(loginName, Roles.SHOP);
        String clientId = registerClient("账号显示-" + suffix);
        Browser browser = new Browser(restClient(), port);
        browser.login(loginName);
        String verifier = "verifier-" + suffix + "-0123456789abcdef";

        ResponseEntity<String> authorize = browser.get(authorizePath(clientId, "mcp", s256(verifier),
                "state-account-" + suffix, REDIRECT_URI));
        assertThat(authorize.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        URI consentUri = URI.create(authorize.getHeaders().getFirst(HttpHeaders.LOCATION));
        assertThat(consentUri.getPath()).as("应当先到同意页").isEqualTo(OAuthConsentController.CONSENT_PATH);

        ResponseEntity<String> consent = browser.get(consentUri.getRawPath() + "?" + consentUri.getRawQuery());
        assertThat(consent.getStatusCode()).isEqualTo(HttpStatus.OK);
        String html = consent.getBody() == null ? "" : consent.getBody();
        assertThat(html).as("必须显示「当前登录账号」并给出登录名").contains("当前登录账号").contains(loginName);
        assertThat(html).as("账号旁要标出角色（店家）").contains("（店家）");
        assertThat(html).as("店家仍应看到「同意授权」按钮").contains("同意授权");
    }

    /**
     * 玩家被引到同意页时**看不到「同意授权」按钮**，只有「返回客户端」。
     *
     * 正对照由 {@link #authorizationCodeFlowWithPkceIssuesTokenWithCorrectAudience} 提供：
     * 同一条链路店家能拿到 code，说明「玩家看到拒绝页」不是同意页整体坏了。
     */
    @Test
    void consentPageRefusesPlayerAccounts() {
        String playerLoginName = "it_oauth_consent_player_" + suffix;
        createUserAndLogin(playerLoginName, Roles.PLAYER);
        String clientId = registerClient("玩家同意页-" + suffix);
        Browser browser = new Browser(restClient(), port);
        browser.login(playerLoginName);
        String verifier = "verifier-" + suffix + "-0123456789abcdef";

        ResponseEntity<String> authorize = browser.get(authorizePath(clientId, "mcp", s256(verifier),
                "state-player-" + suffix, REDIRECT_URI));
        assertThat(authorize.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        String location = authorize.getHeaders().getFirst(HttpHeaders.LOCATION);
        assertThat(location).as("第一次授权必须先到同意页：%s", location)
                .contains(OAuthConsentController.CONSENT_PATH);

        URI consentUri = URI.create(location);
        ResponseEntity<String> consent = browser.get(consentUri.getRawPath() + "?" + consentUri.getRawQuery());
        assertThat(consent.getStatusCode())
                .as("玩家打开同意页必须正常渲染（不能白屏 / 500）：%s", consent.getBody())
                .isEqualTo(HttpStatus.OK);
        String html = consent.getBody() == null ? "" : consent.getBody();
        assertThat(html).as("必须说清「MCP 授权只对店家账号开放」").contains("MCP 授权只对店家账号开放");
        assertThat(html).as("拒绝页也要显示当前登录账号（玩家登录名）").contains("当前登录账号")
                .contains(playerLoginName);
        assertThat(html).as("角色要标成玩家").contains("（玩家）");
        assertThat(html).as("不能给玩家「同意授权」按钮——拿到令牌也调不出任何工具")
                .doesNotContain("同意授权");
        assertThat(html).as("要留一条回客户端的路（SAS 按 access_denied 回跳）").contains("返回客户端");
        assertThat(html).as("拒绝页也要带 state（客户端要原样校验）")
                .contains("name=\"state\"");
    }

    // ======================================================================
    // 辅助：HTTP / PKCE / JWT / 库
    // ======================================================================

    /** 一个「浏览器」：持有 JSESSIONID、不跟随 302（要读 Location 里的 code / error）。 */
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

        /**
         * 表单登录：先 GET /login 拿 `_csrf`，再 POST `/login`。
         *
         * 两步都不能省：本链 CSRF 是开着的，没有 token 的 POST /login 会被 CSRF 过滤器 403；
         * 而 `_csrf` 只在登录页 HTML 里出现（默认登录页自带这个隐藏域）。
         */
        void login(String loginName) {
            ResponseEntity<String> page = get("/login");
            assertThat(page.getStatusCode())
                    .as("默认登录页必须存在（否则浏览器授权流程第一步就 404）").isEqualTo(HttpStatus.OK);
            Matcher matcher = CSRF_FIELD.matcher(page.getBody() == null ? "" : page.getBody());
            assertThat(matcher.find())
                    .as("默认登录页必须带 _csrf 隐藏域（本链 CSRF 是开着的）").isTrue();
            csrf = matcher.group(1);

            ResponseEntity<String> resp = send(HttpMethod.POST, "/login",
                    "username=" + encode(loginName) + "&password=" + encode(DEFAULT_PASSWORD)
                            + "&_csrf=" + encode(csrf),
                    MediaType.APPLICATION_FORM_URLENCODED);
            assertThat(resp.getStatusCode()).as("表单登录应当成功（本链是浏览器跳转流程，靠会话记住用户）")
                    .isEqualTo(HttpStatus.FOUND);
            assertThat(resp.getHeaders().getFirst(HttpHeaders.LOCATION))
                    .as("登录失败会跳 /login?error").doesNotContain("error");
        }

        /**
         * 走完「授权请求 → （必要时）同意 → 拿 code」，返回 authorization code。
         *
         * 两种情况都要认：第一次授权会 302 到同意页（`requireAuthorizationConsent(true)`），
         * 同一用户对同一客户端**再次**授权时 SAS 已经记住同意过（官方 consent 表），直接回 code。
         */
        String approveAuthorization(String clientId, String scope, String verifier) {
            String state = "state-" + UUID.randomUUID();
            ResponseEntity<String> resp = get(authorizePath(clientId, scope, s256(verifier), state, REDIRECT_URI));
            assertThat(resp.getStatusCode()).as("授权请求应当 302（去同意页或直接回 code）：%s", resp.getBody())
                    .isEqualTo(HttpStatus.FOUND);
            String location = resp.getHeaders().getFirst(HttpHeaders.LOCATION);
            assertThat(location).as("授权端点必须给出跳转地址").isNotNull();

            if (location.contains("/oauth2/consent")) {
                String consentState = queryParam(location, "state");
                assertThat(consentState).as("同意页 URL 必须带 state（防 CSRF 的一次性值）").isNotNull();
                ResponseEntity<String> consent = send(HttpMethod.POST, "/oauth2/authorize",
                        "client_id=" + encode(clientId)
                                + "&state=" + encode(consentState)
                                + "&scope=" + encode(scope)
                                + "&_csrf=" + encode(csrf),
                        MediaType.APPLICATION_FORM_URLENCODED);
                assertThat(consent.getStatusCode()).as("提交同意应当 302 回客户端")
                        .isEqualTo(HttpStatus.FOUND);
                location = consent.getHeaders().getFirst(HttpHeaders.LOCATION);
            }

            assertThat(location).as("最终应当回跳客户端 redirect_uri").startsWith(REDIRECT_URI);
            String code = queryParam(location, "code");
            assertThat(code).as("回跳必须带授权码；实际回跳：%s", location).isNotBlank();
            assertThat(queryParam(location, "state")).as("state 必须原样带回（防 CSRF）").isEqualTo(state);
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
                        // 登录后 Spring Security 会 changeSessionId（防会话固定），必须换成新值
                        cookie = pair;
                    }
                }
            }
            return resp;
        }
    }

    private RestClient restClient() {
        return RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .requestFactory(new JdkClientHttpRequestFactory(
                        HttpClient.newBuilder()
                                .version(HttpClient.Version.HTTP_1_1)
                                // 必须不跟随：302 的 Location 里才是 code / error
                                .followRedirects(HttpClient.Redirect.NEVER)
                                .build()))
                .build();
    }

    private ResponseEntity<String> getPlain(String path) {
        return plain.method(HttpMethod.GET)
                .uri(URI.create("http://localhost:" + port + path))
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .onStatus(status -> true, (request, response) -> {
                })
                .toEntity(String.class);
    }

    /** 动态客户端注册（RFC 7591；SAS 策略禁止带 `scope`，由服务端补默认 scope）。 */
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
        assertThat(resp.getStatusCode()).as("动态注册应当成功（RFC 7591 创 201）：%s", resp.getBody())
                .isEqualTo(HttpStatus.CREATED);
        Map<String, Object> body = json(resp.getBody());
        String clientId = String.valueOf(body.get("client_id"));
        assertThat(clientId).as("注册响应必须带 client_id").isNotBlank().isNotEqualTo("null");
        assertThat(body.get("token_endpoint_auth_method")).as("public client（MCP 用 PKCE，没有密钥）")
                .isEqualTo("none");
        assertThat(stringList(body.get("grant_types"))).contains("authorization_code", "refresh_token");
        return clientId;
    }

    /** 原样发一条动态注册请求（不预设结论：D1/D2 的负向与正向判据都要能看状态码）。 */
    private ResponseEntity<String> postRegistration(String json) {
        return plain.method(HttpMethod.POST)
                .uri(URI.create("http://localhost:" + port + "/oauth2/register"))
                .contentType(new MediaType(MediaType.APPLICATION_JSON, StandardCharsets.UTF_8))
                .accept(MediaType.APPLICATION_JSON)
                .body(json)
                .retrieve()
                .onStatus(status -> true, (request, response) -> {
                })
                .toEntity(String.class);
    }

    /**
     * 官方 MCP SDK（`@modelcontextprotocol/sdk` 的 `registerClient`）形态的注册体：
     * 带 `scope`、`grant_types`、`response_types`、`token_endpoint_auth_method: "none"`。
     */
    private String sdkStyleRegistrationBody(String clientName, String scope) {
        return "{\"client_name\":\"" + clientName + "\","
                + "\"redirect_uris\":[\"" + REDIRECT_URI + "\"],"
                + "\"grant_types\":[\"authorization_code\",\"refresh_token\"],"
                + "\"response_types\":[\"code\"],"
                + "\"token_endpoint_auth_method\":\"none\","
                + "\"scope\":\"" + scope + "\"}";
    }

    /** 从 `WWW-Authenticate` 头里取 `resource_metadata="…"` 的地址。 */
    private static String resourceMetadataUrlOf(String wwwAuthenticate) {
        Matcher matcher = Pattern.compile("resource_metadata=\"([^\"]+)\"")
                .matcher(wwwAuthenticate == null ? "" : wwwAuthenticate);
        assertThat(matcher.find()).as("WWW-Authenticate 里必须有 resource_metadata=\"…\"").isTrue();
        return matcher.group(1);
    }

    /** 授权端点 URL（PKCE challenge 为空时**不带** `code_challenge`，用于反向用例）。 */
    private static String authorizePath(String clientId, String scope, String challenge, String state,
                                        String redirectUri) {
        StringBuilder path = new StringBuilder("/oauth2/authorize?response_type=code")
                .append("&client_id=").append(encode(clientId))
                .append("&redirect_uri=").append(encode(redirectUri))
                .append("&scope=").append(encode(scope))
                .append("&state=").append(encode(state));
        if (challenge != null) {
            path.append("&code_challenge=").append(encode(challenge))
                    .append("&code_challenge_method=S256");
        }
        return path.toString();
    }

    /** 授权码换令牌（**不带 cookie**：真实 MCP 客户端没有浏览器会话）。 */
    private Map<String, Object> exchangeCode(String clientId, String code, String verifier) {
        String body = "grant_type=authorization_code&code=" + encode(code)
                + "&redirect_uri=" + encode(REDIRECT_URI)
                + "&client_id=" + encode(clientId)
                + "&code_verifier=" + encode(verifier);
        ResponseEntity<String> resp = plain.method(HttpMethod.POST)
                .uri(URI.create("http://localhost:" + port + "/oauth2/token"))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .onStatus(status -> true, (request, response) -> {
                })
                .toEntity(String.class);
        assertThat(resp.getStatusCode()).as("授权码换令牌应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return json(resp.getBody());
    }

    /** 刷新令牌换新令牌（**不带浏览器会话**：真实 MCP 客户端续期的形状）。 */
    private ResponseEntity<String> refreshToken(String clientId, String refreshToken) {
        String body = "grant_type=refresh_token&refresh_token=" + encode(refreshToken)
                + "&client_id=" + encode(clientId);
        return plain.method(HttpMethod.POST)
                .uri(URI.create("http://localhost:" + port + "/oauth2/token"))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .onStatus(status -> true, (request, response) -> {
                })
                .toEntity(String.class);
    }

    private Map<String, Object> initializeBody(int id) {
        return Map.of("jsonrpc", "2.0", "id", id, "method", "initialize",
                "params", Map.of("protocolVersion", PROTOCOL_VERSION,
                        "capabilities", Map.of(),
                        "clientInfo", Map.of("name", "junit", "version", "1")));
    }

    private String userIdOf(String loginName) {
        return jdbc.queryForObject("select user_id from public.t_user where login_name = ?",
                String.class, loginName);
    }

    private String clientPkOf(String clientId) {
        return jdbc.queryForObject("select client_pk from public.t_oauth_client where client_id = ?",
                String.class, clientId);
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

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String trimTrailingSlash(String value) {
        String result = value;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private static String queryParam(String uri, String name) {
        if (uri == null) {
            return null;
        }
        Matcher matcher = Pattern.compile("[?&]" + Pattern.quote(name) + "=([^&]*)").matcher(uri);
        return matcher.find() ? java.net.URLDecoder.decode(matcher.group(1), StandardCharsets.UTF_8) : null;
    }

    /** JWT 载荷（不验签：验签是 `/mcp` 侧的职责，这里看的是 claims 内容）。 */
    private static Map<String, Object> jwtClaims(String token) {
        String[] parts = token.split("\\.");
        assertThat(parts).as("JWT 必须有三段").hasSize(3);
        String json = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        return json(json);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> json(String body) {
        assertThat(body).as("响应体不应为空").isNotBlank();
        return MAPPER.readValue(body, Map.class);
    }

    /** audience 可能是字符串（单受众）也可能是数组，两种都要认。 */
    private static List<String> audienceOf(Map<String, Object> claims) {
        Object aud = claims.get("aud");
        if (aud instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return aud == null ? List.of() : List.of(String.valueOf(aud));
    }

    /** 数组或空格分隔字符串 → List（响应字段两种形态都可能）。 */
    private static List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        if (value == null) {
            return List.of();
        }
        return List.of(String.valueOf(value).split("\\s+"));
    }

    private static long number(Object value) {
        assertThat(value).as("这个 claim / 字段应当是数字").isInstanceOf(Number.class);
        return ((Number) value).longValue();
    }
}
