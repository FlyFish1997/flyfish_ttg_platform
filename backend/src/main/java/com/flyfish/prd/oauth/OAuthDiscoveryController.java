package com.flyfish.prd.oauth;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OAuth 发现端点（批次 90 / D112，契约 §87）。
 *
 * 两个端点**都必须匿名可读**：客户端的整条引导流程就是「先被 401 打回来 → 读元数据 →
 * 找到授权服务器 → 走授权」，所以读它们的时候当然还没有令牌。
 * 匿名放行落在 {@code SecurityConfig#apiFilterChain} 的 permitAll 名单里
 * （那是本批新增的 4 条匿名面之一，由 {@code CorsAndProductionConfigTest} 盯着边界）。
 *
 * ## 为什么这里自己写 JSON 而不是用 SAS 的元数据端点
 *
 * 两种元数据是**不同规范**的两件事，不能混：
 * - {@code /.well-known/oauth-authorization-server}（RFC 8414，**授权服务器**元数据）
 *   由 SAS 自带 filter 提供，落在授权服务器链（见 {@code OAuthServerConfig}）。
 * - {@code /.well-known/oauth-protected-resource}（RFC 9728，**受保护资源**元数据）
 *   SAS 不提供（它只做授权服务器这一侧），而 MCP 规范 MUST #1 / #2 明确要求它。
 *   所以本类是**我们**的 MCP 资源侧声明：告诉客户端「令牌要带给谁、谁发的令牌算数」。
 *
 * ## ⚠️ 批次 90 收尾（R-③）：本类的 `@GetMapping` 实际**不会被执行**
 *
 * 实测：Spring Security 7.1.1 的 `OAuth2ResourceServerConfigurer` 会无条件挂上
 * `OAuth2ProtectedResourceMetadataFilter`，它在 MVC 之前就把这个路径答掉了
 * （api 链与授权服务器链各有一份，挪链也解决不了）。所以**对外真正生效的那份 JSON
 * 是在 `OAuthServerConfig` 里用 `protectedResourceMetadataCustomizer` 配的**，
 * 不是本方法返回的。
 *
 * 本类保留两个用途（**不要删**）：
 * 1. {@link #PROTECTED_RESOURCE_METADATA_PATH} 被 `SecurityConfig` 的匿名面名单与
 *    `OAuthServerConfig` 的 matcher 引用，是「路径只有一份」的落点；
 * 2. 它记录了我们**期望**的资源侧元数据形状（resource / authorization_servers /
 *    bearer_methods_supported / scopes_supported）。`OAuthServerConfig` 里的 PRM 配置
 *    必须与这里逐字段一致，否则两边会漂移——`OAuthFlowTest` 断言的是**线上生效值**。
 */
@RestController
public class OAuthDiscoveryController {

    /**
     * 受保护资源元数据地址（RFC 9728）。
     *
     * 这个常量被多处引用，**必须只有一份**：
     * 1. 本类自己的 {@code @GetMapping}（精确路径，兜底）；
     * 2. {@code SecurityConfig} 的匿名面名单（精确路径 + 后缀形式）；
     * 3. {@code OAuthServerConfig} 授权服务器链的 securityMatcher（精确路径 + 后缀形式）；
     * 4. {@code OAuthProperties#protectedResourceMetadataUrl()} 拼出的
     *    401 响应头 {@code WWW-Authenticate: Bearer resource_metadata="<这个地址 + 资源路径>"}。
     *
     * 四组写法不一致的话，客户端会「按头里的地址去读元数据，读回来 404 / 读到残缺文档」——
     * 那是 MCP 客户端最难自查的一类失败（它只会报「认证配置无效」）。
     *
     * ## 两个地址都要能读（2026-11-11 修正，外部缺陷报告 D2）
     *
     * RFC 9728 §3.1 的**规范地址**是「well-known 插在 host 与资源路径之间」：
     * {@code /.well-known/oauth-protected-resource/mcp}（本系统 resource = {@code <issuer>/mcp}）。
     * 官方 MCP SDK 的发现顺序是「先路径感知，404 才回退根形式」，所以**规范地址必须返回完整文档**。
     * 现在两份都由授权服务器链上的 `OAuth2ProtectedResourceMetadataFilter` 作答（同一份 customizer），
     * 内容逐字段一致。
     */
    public static final String PROTECTED_RESOURCE_METADATA_PATH = "/.well-known/oauth-protected-resource";

    /** 本系统只支持把令牌放 {@code Authorization} 头（Bearer）。 */
    private static final List<String> BEARER_METHODS_SUPPORTED = List.of("header");

    private final OAuthProperties properties;

    public OAuthDiscoveryController(OAuthProperties properties) {
        this.properties = properties;
    }

    /**
     * RFC 9728 受保护资源元数据。
     *
     * 四个字段的含义与取值：
     * - {@code resource}：**本 MCP 服务器**的资源标识，必须与签发给我们的令牌里的
     *   {@code aud} 一致（否则客户端会认为「这个令牌不是给这个资源的」而拒绝使用）；
     * - {@code authorization_servers}：MCP 规范 MUST #2 要求至少一个。本系统自己就是
     *   授权服务器，所以指向自己的 issuer；
     * - {@code bearer_methods_supported}：只支持头部。**不支持** query 参数传令牌
     *   （URL 会进日志、进 Referer，泄漏面太大）；
     * - {@code scopes_supported}：本系统目前只有 {@code mcp} 一个范围。
     *
     * 加 {@code Cache-Control: public, max-age=3600}：这些值只在配置变更时才会变，
     * 客户端每次启动都来问一次没必要；而它们**不含任何秘密**，缓存没有风险。
     */
    @GetMapping({PROTECTED_RESOURCE_METADATA_PATH, PROTECTED_RESOURCE_METADATA_PATH + "/**"})
    public ResponseEntity<Map<String, Object>> protectedResourceMetadata() {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("resource", properties.getResourceIdentifier());
        // 单元素数组：MCP 规范要求 authorization_servers 至少有一个，本系统就一个
        metadata.put("authorization_servers", List.of(properties.getIssuer()));
        metadata.put("bearer_methods_supported", BEARER_METHODS_SUPPORTED);
        metadata.put("scopes_supported", List.of(OAuthScopes.MCP));
        // 资源文档地址：便于人排查（RFC 9728 的可选项）。指向仓库里的 MCP 适配层文档的
        // 线上版本没有意义（本地部署没有站点），所以这里省略而不是填一个打不开的地址。
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(java.time.Duration.ofHours(1)).cachePublic())
                .contentType(MediaType.APPLICATION_JSON)
                .body(metadata);
    }
}
