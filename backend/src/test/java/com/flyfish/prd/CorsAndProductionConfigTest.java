package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 9「生产形态」的口径测试（依据 `.probe/BATCH9-KICKOFF.md` §3.2 / §3.3 + §9 修订 1）。
 *
 * 它盯住三组**对外可观察**的契约，每组只有一个主 owner：
 *
 * 1. **跨域白名单**（§3.2）——真 HTTP 预检：白名单内的源拿到 `Access-Control-Allow-Origin`
 *    与收紧后的两个头；**白名单外的源一个 CORS 头都拿不到**（否证性判据，§8 第一行风险）。
 *    这是跨域行为的**唯一**判据层：Node 的 `fetch` 不实现 CORS，用脚本打后端永远测不出缺陷。
 * 2. **匿名可达面**（§3.3 + 修订 1）——`/h2-console/` 与普通业务接口都必须**要令牌**且走统一包装，
 *    只有四条放行路径仍匿名可达（批次 22 起加 `/api/shop-groups`：注册页要未登录选组）。
 *    批次 9 删掉了 `.requestMatchers("/h2-console/**").permitAll()`
 *    （它放行的是一个**从来不存在**的路径，见 application.yml 同处注释），本用例就是那行删除的回归网。
 *    刻意断言 **401 而不是 404**：`404` 在「路径不存在」和「控制台被关掉」两种情况下都会出现，
 *    是个恒真判据；`401` 才能因为「有人把 permitAll 加回来」而变红（test-audit 闸门要求）。
 * 3. **开发默认值仍在**（§3.4 约束 1）——不设环境变量时 JWT 密钥 / 管理员默认口令 /
 *    演示数据默认值 / 开发白名单都必须还在且可用，否则本地每次跑测试都要先设环境变量。
 *
 * **为什么预检不用基座的 {@code client}**：`Access-Control-Request-Method` 与
 * `Access-Control-Request-Headers` 是 `java.net.HttpURLConnection` 的**受限头**，
 * 用 `SimpleClientHttpRequestFactory` 会被**静默丢掉**——预检就退化成普通 OPTIONS，
 * 测试会"因为没发出预检而变绿"。所以这里显式用 JDK 的 HTTP 客户端，让这两个头真的发出去。
 *
 * ⚠️ **跑这个类的前提**：shell 里没有设 `APP_CORS_ALLOWED_ORIGINS` / `APP_DEMO_ENABLED` /
 * `APP_JWT_SECRET` 这类覆盖值（Spring 的属性优先级里**环境变量高于 application.yml**）。
 * 有覆盖时它测到的就不是"开发默认值"而是那份覆盖值，会红——请用干净 shell 跑 `mvn test`。
 */
class CorsAndProductionConfigTest extends AbstractApiTest {

    /** 冻结值（§3.2）：开发默认白名单里的 Vite 开发源。 */
    private static final String ALLOWED_ORIGIN = "http://localhost:5173";

    /**
     * 刻意取**白名单外但最接近**的源：同主机、只换端口。
     * 它比 `http://evil.example.com` 更能抓住"写成了模式匹配 / 前缀匹配"这类真实退化。
     */
    private static final String ORIGIN_OUTSIDE_WHITELIST = "http://localhost:5174";

    @Value("${app.jwt.secret}")
    private String jwtSecret;

    @Value("${app.bootstrap-admin.default-password}")
    private String bootstrapAdminDefaultPassword;

    @Value("${app.demo.enabled}")
    private boolean demoEnabled;

    @Value("${app.cors.allowed-origins}")
    private String allowedOriginsConfig;

    private RestClient preflightClient;

    @BeforeEach
    void buildPreflightClient() {
        // 显式指定 JDK 客户端 + 固定 HTTP/1.1：预检语义与协议版本无关，钉住版本只是
        // 不让"明文 HTTP/2 升级"这类无关变量混进跨域判据里（本机 Tomcat 未开 http2）。
        preflightClient = RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .requestFactory(new JdkClientHttpRequestFactory(
                        HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()))
                .build();
    }

    // ---------- 1. 跨域白名单 ----------

    @Test
    void allowedOriginPreflightIsGrantedAuthorizationAndContentType() {
        ResponseEntity<String> resp = preflight(ALLOWED_ORIGIN);

        assertThat(resp.getStatusCode()).as("白名单内的源，预检必须被放行").isEqualTo(HttpStatus.OK);
        assertThat(resp.getHeaders().getFirst(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
                .as("必须原样回显被允许的源（收紧后不能是 *）")
                .isEqualTo(ALLOWED_ORIGIN);

        String allowHeaders = resp.getHeaders().getFirst(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS);
        assertThat(allowHeaders).as("预检必须给出 Access-Control-Allow-Headers").isNotNull();
        assertThat(headerValues(allowHeaders))
                .as("前端真正会发的两个非安全列表头都在放行清单里（client.ts 只发这两个，"
                        + "Accept 是安全列表头、浏览器不会列进预检）")
                .contains("authorization", "content-type");

        assertThat(resp.getHeaders().getFirst(HttpHeaders.ACCESS_CONTROL_MAX_AGE))
                .as("预检缓存时长是 §3.2 的冻结值，不随收紧而改")
                .isEqualTo("3600");
    }

    @Test
    void originOutsideTheWhitelistGetsNoCorsGrantAtAll() {
        ResponseEntity<String> resp = preflight(ORIGIN_OUTSIDE_WHITELIST);
        HttpHeaders headers = resp.getHeaders();

        assertThat(headers.getFirst(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
                .as("白名单外的源**不得**出现 Access-Control-Allow-Origin——浏览器据此拒绝把响应交给脚本")
                .isNull();
        assertThat(headers.getFirst(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS))
                .as("不给源放行时也不得给出允许头清单").isNull();
        assertThat(headers.getFirst(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS))
                .as("不给源放行时也不得给出允许方法清单").isNull();
        assertThat(headers.getFirst(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS))
                .as("不给源放行时也不得给出凭证放行").isNull();
    }

    @Test
    void allowedPreflightDoesNotGrantCredentialsBecauseTheClientUsesBearerTokensNotCookies() {
        ResponseEntity<String> resp = preflight(ALLOWED_ORIGIN);

        assertThat(resp.getHeaders().getFirst(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS))
                .as("前端令牌存 localStorage、跨域走 Authorization 头（frontend/src/api/client.ts + token.ts），"
                        + "`fetch` 也没有 credentials 选项 ⇒ 跨域请求本来就不带 cookie，"
                        + "放行凭证没有收益、只有暴露面")
                .isNull();
    }

    // ---------- 2. 匿名可达面 ----------

    @Test
    void h2ConsoleIsNoLongerAnonymousAndTheDocumentedAnonymousPathStillWorks() {
        // 批次 9 修订 1 删掉了这行的 permitAll；它现在必须回到「需要令牌」。
        // 若有人把它加回来，这里会从 401 变成 404/200 → 红。
        ResponseEntity<Map> console = exchange(HttpMethod.GET, "/h2-console/", null, null);
        assertThat(console.getStatusCode())
                .as("/h2-console/ 不得是匿名入口（它的 permitAll 已在批次 9 删除）")
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(console.getBody()).as("匿名被拒也必须走统一响应包装").containsKeys("code", "message", "data");
        assertThat(console.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());

        // 普通业务接口同样要令牌（防止"删 h2 那行时顺手动了 authorizeHttpRequests"）
        ResponseEntity<Map> me = exchange(HttpMethod.GET, "/api/users/me", null, null);
        assertThat(me.getStatusCode()).as("未带令牌访问业务接口必须是 401").isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(me.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());

        // 反向控制：不能为了关掉 h2 而把真正的匿名路径（三条）也关掉
        ResponseEntity<Map> health = exchange(HttpMethod.GET, "/api/health", null, null);
        assertThat(health.getStatusCode())
                .as("健康检查是四条文档化匿名路径之一，删 h2 的 permitAll 不得波及它")
                .isEqualTo(HttpStatus.OK);
    }

    // ---------- 3. 开发默认值 ----------

    @Test
    void devDefaultsSurviveSoLocalRunsNeedNoEnvironmentVariables() {
        assertThat(jwtSecret).as("JWT 开发默认密钥不得删除（用户约束 1）").isNotBlank();
        assertThat(jwtSecret.getBytes(StandardCharsets.UTF_8).length)
                .as("必须满足 JwtConfig 的 32 字节下限，否则不设环境变量就启动失败")
                .isGreaterThanOrEqualTo(32);

        assertThat(bootstrapAdminDefaultPassword)
                .as("预设管理员的开发默认口令不得删除（Q-48：不设环境变量也要能登录）")
                .isNotBlank();

        assertThat(demoEnabled)
                .as("演示数据默认必须关闭（§3.3：生产不得被灌入假数据）")
                .isFalse();

        assertThat(Arrays.stream(allowedOriginsConfig.split(",")).map(String::trim).toList())
                .as("开发默认白名单不得删除（§3.2），否则本地前端跨域全挂")
                .contains("http://localhost:5173", "http://127.0.0.1:5173");
    }

    // ---------- 辅助 ----------

    /**
     * 发一个**真实浏览器形态**的预检：非简单请求（POST + JSON + Bearer 头）。
     * `${BASE}${path}` 走绝对基址（开发期没有 Vite 代理由此路径），所以这确实是跨域请求。
     */
    private ResponseEntity<String> preflight(String origin) {
        return preflightClient.method(HttpMethod.OPTIONS)
                .uri("/api/auth/login")
                .header(HttpHeaders.ORIGIN, origin)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization,content-type")
                .retrieve()
                // 与基座同理：401/403 也是要断言的响应，不能让 RestClient 先抛异常
                .onStatus(status -> true, (request, response) -> {
                })
                .toEntity(String.class);
    }

    private List<String> headerValues(String rawHeader) {
        return Arrays.stream(rawHeader.split(","))
                .map(value -> value.trim().toLowerCase(Locale.ROOT))
                .filter(value -> !value.isEmpty())
                .toList();
    }
}
