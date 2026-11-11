package com.flyfish.prd.oauth;

import com.flyfish.prd.security.JwtService;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.user.UserStatuses;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientRegistrationAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientRegistrationAuthenticationValidator;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.token.DelegatingOAuth2TokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.JwtGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2AccessTokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2RefreshTokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Spring Authorization Server 的过滤器链（批次 90 / D112，契约 §87）。
 *
 * ## 两条链的分界（本批最容易被改坏的地方）
 *
 * | 链 | order | requestMatcher |
 * |---|---|---|
 * | **本链（AS）** | {@code @Order(1)}，先执行 | **只有**授权服务器端点 + 两个 `.well-known` + `/login` + `/oauth2/consent` |
 * | {@code SecurityConfig#apiFilterChain} | 未标（= {@link Ordered#LOWEST_PRECEDENCE}，后执行） | 其余一切（含 `/api/**` 与 `/mcp`） |
 *
 * **必须守住的边界**：
 * 1. 本链 matcher 里**绝不能**出现 `/api/**` 或 `/mcp` —— 否则前端与既有测试会掉进这条链，
 *    拿到 formLogin 的 302 而不是既有的统一 401 包装（{@code McpFlowTest} 会立刻红）。
 * 2. 本链的登录入口是 formLogin 的 `/login`，只在浏览器授权流程里被用到；
 *    REST 侧 401 仍走 api 链的统一包装（含 401 的 {@code WWW-Authenticate} 头）。
 *
 * ## 为什么这条链要有会话（而 api 链是无状态）
 *
 * 授权码流程是**浏览器跳转**的多步交互：`/oauth2/authorize` → 登录 → 同意页 →
 * POST 回 `/oauth2/authorize` → 302 带 code。这几步之间「用户是谁」必须被记住，
 * 而浏览器跳转**带不了** `Authorization` 头（既有前端把令牌存 localStorage，
 * 只有 `fetch` 能带）。所以本链用会话；api 链继续 STATELESS，一个字节不改。
 *
 * ## 为什么令牌生成器是自己拼的
 *
 * 需要在「令牌刚签出来」那一刻拿到**原文**登记进 {@code T_OAUTH_TOKEN}（R2 的前提），
 * 而 SAS 内部生成后立刻返回、外部拿不到。装饰器是唯一的位置，见
 * {@link #tokenGenerator}。
 */
@Configuration
public class OAuthServerConfig {

    /** 授权服务器端点前缀。本链的 matcher 与匿名面都以它为准（不是枚举每个子路径）。 */
    public static final String OAUTH2_PREFIX = "/oauth2";

    /**
     * 授权服务器链（order = 1，排在既有 api 链之前）。
     *
     * 参数里注入的都是**已完成装配的 bean**（而不是在方法内临时 new）：
     * 这样 {@code @Bean} 之间的依赖关系由容器解析，不会出现「方法内自己造一个
     * Repository 导致两个实例」这类隐性错误。
     */
    @Bean
    @Order(1)
    SecurityFilterChain authorizationServerFilterChain(
            HttpSecurity http,
            OAuthProperties properties,
            OAuthClientRepository clients,
            ObjectProvider<OAuthTokenRecorder> tokenRecorderProvider,
            UserDetailsService oauthUserDetailsService,
            PasswordEncoder passwordEncoder,
            com.nimbusds.jose.jwk.source.JWKSource<com.nimbusds.jose.proc.SecurityContext> oauthJwkSource,
            UserRepository userRepository,
            RegisteredClientRepository registeredClientRepository,
            ObjectMapper objectMapper) throws Exception {

        OAuth2AuthorizationServerConfigurer authorizationServer =
                new OAuth2AuthorizationServerConfigurer();

        // ---------- 授权端点：指定同意页 ----------
        // 用户还没同意过当前 scope 时，SAS 会 302 到这一页（见 OAuthConsentController）
        authorizationServer.authorizationEndpoint(endpoint ->
                endpoint.consentPage(OAuthConsentController.CONSENT_PATH));

        // ---------- 动态客户端注册（RFC 7591）----------
        // MCP 规范 SHOULD #5。注册的处理链路最终调 RegisteredClientRepository#save，
        // 而那个实现就是 OAuthPersistenceConfig 里「写 T_OAUTH_CLIENT」的那一个——
        // 所以落库来源自然是我们的台账（registered_by 由它按请求路径判定，见那边的注释）。
        //
        // ⚠️ **必须替换掉 SAS 默认的 scope 校验器**（2026-11-11 外部缺陷报告 D1）：
        // SAS 7.1.2 的 `OAuth2ClientRegistrationAuthenticationValidator` 默认把
        // 「redirect_uri」「jwks_uri」「**scope 必须为空**」三段串起来，带 `scope` 的注册请求
        // 直接 400 `invalid_scope`。而 RFC 7591 §2 把 `scope` 定为标准客户端元数据字段，
        // MCP 官方 SDK（`@modelcontextprotocol/sdk`）在 DCR 时**一定会带** `scope`（取自 PRM 的
        // `scopes_supported`），所以不放开这一条，所有按规范实现的客户端都注册不进来。
        // 这里只保留前两段校验（重定向 URI 与 jwks_uri 的形态仍是安全边界），去掉 scope 那一段。
        // 客户端自报的 scope 不会被采信：落库时 DYNAMIC 一律覆盖成 `mcp`（见
        // `OAuthPersistenceConfig#save`），避免「请求垃圾 scope → 落库 → 授权端点拒绝」。
        authorizationServer.clientRegistrationEndpoint(endpoint -> endpoint
                .openRegistrationAllowed(true)
                .authenticationProviders(providers -> providers.replaceAll(provider -> {
                    if (provider instanceof OAuth2ClientRegistrationAuthenticationProvider registrationProvider) {
                        registrationProvider.setAuthenticationValidator(
                                OAuth2ClientRegistrationAuthenticationValidator.DEFAULT_REDIRECT_URI_VALIDATOR
                                        .andThen(OAuth2ClientRegistrationAuthenticationValidator
                                                .DEFAULT_JWK_SET_URI_VALIDATOR));
                    }
                    return provider;
                })));

        // ---------- 授权服务器元数据（RFC 8414）的补字段 ----------
        //
        // 外部缺陷报告 D3 / D4（2026-11-11）：
        // 1. `token_endpoint_auth_methods_supported` 里没有 `none`，但服务端**实际接受**
        //    公钥客户端（PKCE、无 secret）。按 RFC 8414 从元数据挑注册方式的客户端会挑
        //    `client_secret_post`，于是 MCP 客户端被注册成**机密客户端**（多一份 secret 落盘风险）。
        //    MCP 要的是公钥客户端，所以 `none` 必须广告出来。
        // 2. `scopes_supported` 缺：RFC 8414 里可选，但补上省得客户端只读 AS 元数据时无从判断。
        // 用户 customizer 在 SAS 默认 customizer **之后**执行（框架源码里是
        // `defaultCustomizer.andThen(userCustomizer)`），所以这里能覆盖默认值。
        authorizationServer.authorizationServerMetadataEndpoint(metadata -> metadata
                .authorizationServerMetadataCustomizer(builder -> {
                    builder.claim("token_endpoint_auth_methods_supported",
                            List.of("none", "client_secret_basic", "client_secret_post"));
                    builder.claim("scopes_supported", List.of(OAuthScopes.MCP));
                }));

        // ---------- 令牌生成器：JWT 签名（RS256）+ 登记回调 ----------
        //
        // ⚠️ **这里刻意不调 `authorizationServer.tokenGenerator(...)`**。
        // Spring Security 7.1.1 的 `OAuth2AuthorizationServerConfigurer#tokenGenerator(...)`
        // 内部第一件事是 `getBuilder()`（实测字节码：`getBuilder().setSharedObject(...)`），
        // 而 `getBuilder()` 在 `init(http)` 之前是 null —— 直接抛
        // `IllegalStateException: securityBuilder cannot be null`（2026-11-09 实测踩过）。
        // 正确的 7.x 用法是**把生成器定义成 bean**：`OAuth2ConfigurerUtils#getTokenGenerator`
        // 在拿不到 shared object 时会 `getOptionalBean(http, OAuth2TokenGenerator.class)`
        // 自动取它（反编译确认）。见本类的 {@code oauth2TokenGenerator} bean。

        http
                // ----- 只接管授权服务器端点 + 发现端点 + 登录页 + 同意页 -----
                //
                // 两个**必须**：
                // 1. 用 `getEndpointsMatcher()`（SAS 自己给的匹配器），不手打路径：
                //    它对「端点路径 + 方法」一并匹配，手打路径会在方法不对时误接管；
                // 2. 把两个 `.well-known` 与 `/login` / `/oauth2/consent` 显式并进来，
                //    否则它们会掉到 api 链拿到 401（元数据必须匿名可读、登录页必须能打开）。
                //
                // ⚠️ 绝不能把 `/api/**` 或 `/mcp` 放进这个并集。
                //
                // ⚠️ 批次 90 收尾修正（R-③）：RFC 9728 受保护资源元数据（PRM）继续由本链接管，
                // 但**必须显式配置内容**，不能吃 Spring Security 的默认值。
                // 默认值的问题（实测原文）：`{"resource":"http://localhost:<随机端口>",
                // "bearer_methods_supported":["header"],"tls_client_certificate_bound_access_tokens":true}`
                // —— `resource` 是**请求 Host 拼的**（反代 / 多域名下不可信，且与本系统签发的
                // `aud` 对不上），而且**完全没有 `authorization_servers`**（MCP 2025-06-18 MUST #2 不成立）。
                // 为什么不能像最初设想那样「去掉本链 matcher、让 OAuthDiscoveryController 接管」：
                // 实测 api 链里也有同一个 `OAuth2ProtectedResourceMetadataFilter`（`OAuth2ResourceServerConfigurer`
                // 无条件挂它），所以挪到 api 链照样被抢答；要排除它必须改 `SecurityConfig`（安全边界，本批不动）。
                // 因此按 Spring Security 7 的 PRM 配置 API 把三项口径钉死，见下面的 `oauth2ResourceServer(...)`。
                .securityMatcher(new OrRequestMatcher(List.of(
                        authorizationServer.getEndpointsMatcher(),
                        pathMatcher("/.well-known/oauth-authorization-server"),
                        pathMatcher("/.well-known/oauth-authorization-server/**"),
                        pathMatcher(OAuthDiscoveryController.PROTECTED_RESOURCE_METADATA_PATH),
                        // RFC 9728 §3.1 的**规范地址**是「well-known 插在 host 与资源路径之间」，
                        // 本系统 resource = `<issuer>/mcp`，所以规范地址是 `.../oauth-protected-resource/mcp`。
                        // 这条后缀必须由**本链**接管：否则会落到 api 链，由那边的
                        // `OAuth2ProtectedResourceMetadataFilter` 用 Spring 默认值作答
                        // （无 authorization_servers / 无 scopes_supported / tls 绑定 true），
                        // 官方 MCP SDK 的「先路径感知、404 才回退根形式」会命中这份残缺文档且**不回退**
                        // （外部缺陷报告 D2，2026-11-11）。
                        pathMatcher(OAuthDiscoveryController.PROTECTED_RESOURCE_METADATA_PATH + "/**"),
                        pathMatcher("/login"),
                        pathMatcher(OAuthConsentController.CONSENT_PATH))))
                .with(authorizationServer, Customizer.withDefaults())
                // ---------- RFC 9728 PRM 的**内容口径**（R-③）----------
                //
                // 为什么在这里配：该端点由 Spring Security 的 `OAuth2ProtectedResourceMetadataFilter`
                // 在 MVC 之前作答（api 链同样有一份，挪链不解决问题），所以只能改「它答什么」。
                // 三个必须钉死的值：
                // 1. `resource` = `app.oauth.resource-identifier`（**不是请求 Host**）：
                //    它必须与签发给本资源的 access token 的 `aud` 一致，否则客户端会认为
                //    「这枚令牌不是给这个资源的」而拒用；反代 / 多域名下请求 Host 也不可信。
                // 2. `authorization_servers` = issuer：MCP 2025-06-18 MUST #2 要求至少一个，
                //    本系统自己就是授权服务器（默认值里**没有**这个字段，必须补）。
                // 3. `scopes_supported` = `["mcp"]`：MCP 客户端据此决定授权请求要带哪个 scope。
                //    AS 元数据（RFC 8414）里 SAS 不输出这个字段，但客户端读的是 PRM，所以补在这里。
                // 另外把 `tls_client_certificate_bound_access_tokens` 显式置 false：默认值 true 是
                // Spring 的假定，本系统不支持 mTLS 绑定令牌，写 true 会误导客户端。
                .oauth2ResourceServer(resourceServer -> resourceServer
                        .protectedResourceMetadata(metadata -> metadata
                                .protectedResourceMetadataCustomizer(builder -> {
                                    builder.resource(properties.getResourceIdentifier());
                                    builder.authorizationServer(properties.getIssuer());
                                    builder.scope(OAuthScopes.MCP);
                                    builder.tlsClientCertificateBoundAccessTokens(false);
                                })))
                .authorizeHttpRequests(auth -> auth
                        // 发现端点必须匿名：客户端在**没有令牌**时就要读它（这正是它的用途）。
                        // 后缀形式（`.../oauth-protected-resource/mcp`，RFC 9728 §3.1 规范地址）同样匿名。
                        .requestMatchers(
                                OAuthDiscoveryController.PROTECTED_RESOURCE_METADATA_PATH,
                                OAuthDiscoveryController.PROTECTED_RESOURCE_METADATA_PATH + "/**",
                                "/.well-known/oauth-authorization-server").permitAll()
                        // ⚠️ 批次 90 收尾修正（R-②）：**动态客户端注册必须匿名可达**（RFC 7591）。
                        // Spring Security 7 把 SAS 的端点过滤器挂在 `AuthorizationFilter` **之后**
                        // （实测：25 个过滤器里 `OAuth2ClientRegistrationEndpointFilter` 排 25、
                        // `AuthorizationFilter` 排 20），所以 `.anyRequest().authenticated()` 会先把它
                        // 401 掉——注册链路根本走不到 SAS 自己的 `openRegistrationAllowed(true)`。
                        // 这里放行的是**授权判定层**；注册端点自身的校验（字段合法、重定向 URI 形态等）
                        // 仍由 SAS 的 `OAuth2ClientRegistrationAuthenticationProvider` 负责，没有被绕过。
                        //
                        // ⚠️ 不要顺手写成 `/oauth2/**`：`/oauth2/authorize` 必须保持「未登录 → 跳登录页」，
                        // 否则浏览器授权流程会退化成 401。
                        .requestMatchers("/oauth2/register").permitAll()
                        // 登录页与同意页：未登录 / 未同意的人要能打开
                        .requestMatchers("/login", OAuthConsentController.CONSENT_PATH).permitAll()
                        // 其余（SAS 端点本身）交 SAS 自己的 filter 判定（token 端点走客户端认证）
                        .anyRequest().authenticated())
                // CSRF：只对**无会话的客户端直连端点**关掉。
                // 为什么不能整链关：本链有会话，而登录表单的 CSRF 是必要保护。
                // 为什么必须对这三个关：/oauth2/token 与 /oauth2/register 是机器对机器调用、
                // 没有浏览器会话，也不会走 form 提交；/oauth2/jwks 是 GET（CSRF 不涉及写）。
                // SAS 的授权端点 POST 由它自己的 state 机制防 CSRF（state 是服务端一次性值）。
                .csrf(csrf -> csrf.ignoringRequestMatchers(
                        pathMatcher("/oauth2/token"),
                        pathMatcher("/oauth2/register"),
                        pathMatcher("/oauth2/jwks")))
                // 会话：本链需要（浏览器跳转要记住「用户是谁」）。api 链仍 STATELESS。
                .sessionManagement(session -> session
                        .sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                // ---------- public client 的 refresh grant 客户端认证（批次 90 收尾，缺陷 ⑥ 的 D 方案）----------
                //
                // 加在 `AuthorizationFilter` **之前**：本链的授权规则是 `.anyRequest().authenticated()`，
                // 而 SAS 不会为 `grant_type=refresh_token` 的请求做 public client 认证（原因见过滤器类注释），
                // 于是那个请求会在 `AuthorizationFilter` 处被判「未认证」→ 401。
                //
                // ⚠️ 这也是 D 方案相对于「把 `/oauth2/token` permitAll」的关键优势：
                // **没有放宽任何一条授权规则**——`/oauth2/token` 仍然是 authenticated，
                // 只是让「已登记的 public client + refresh grant」这一个窄场景真的能通过认证。
                .addFilterBefore(new PublicClientRefreshGrantAuthenticationFilter(registeredClientRepository),
                        AuthorizationFilter.class)
                .exceptionHandling(ex -> ex
                        // 浏览器打授权端点 → 跳登录页
                        .defaultAuthenticationEntryPointFor(
                                new LoginUrlAuthenticationEntryPoint("/login"),
                                pathMatcher("/oauth2/authorize"))
                        // 其余 → 401 JSON（第三方客户端收到 HTML 登录页什么都解析不出来）
                        .defaultAuthenticationEntryPointFor(
                                (request, response, authException) -> writeOAuthError(response, objectMapper),
                                AnyRequestHolder.INSTANCE))
                .formLogin(form -> form
                        // ⚠️ 批次 90 收尾修正（R-①）：**不要调 `.loginPage("/login")`**。
                        // 显式设置 loginPage 会让 `AbstractAuthenticationFilterConfigurer#isCustomLoginPage()`
                        // 变成 true，`FormLoginConfigurer#initDefaultLoginFilter` 于是**不注册**
                        // `DefaultLoginPageGeneratingFilter`——默认登录页不会生成，而本仓又没有
                        // `/login` 的控制器或模板（`resources/` 下没有 templates）。实测表现：
                        // `/oauth2/authorize` 302 到 `/login`，而 `GET /login` 是 404，
                        // **整个浏览器授权流程第一步就死**（PKCE 全流程与 R1~R5 全部无法成立）。
                        // 去掉 loginPage 后 `isCustomLoginPage()` = false，Spring 的默认登录页生效：
                        // 它自带 `_csrf` 隐藏域（本链 CSRF 是开着的，缺了它 POST /login 会 403），
                        // 表单 action 就是 `/login`，正好是 `UsernamePasswordAuthenticationFilter` 的
                        // 处理地址，也是本链 matcher / permitAll 里那一条。
                        // 默认登录页 URL 仍是 `/login`，所以 `LoginUrlAuthenticationEntryPoint("/login")`
                        // 与上面 matcher 里的 `pathMatcher("/login")` 都不用改。
                        .permitAll())
                .logout(logout -> logout.permitAll())
                // 认证提供者：表单登录校验本系统账号（复用既有 PasswordEncoder / BCrypt）
                .authenticationProvider(daoAuthProvider(oauthUserDetailsService, passwordEncoder));

        return http.build();
    }

    /** 「其余一切」的匹配器（用于兜底的 401 入口）。 */
    private static final class AnyRequestHolder {
        static final RequestMatcher INSTANCE = request -> true;
    }

    /**
     * 令牌生成器：JWT（RS256）+ 刷新令牌 + 登记装饰器。
     *
     * ## 为什么 access token 一定是 JWT
     *
     * `aud` 校验、`/oauth2/jwks` 验签、无状态校验都依赖它。{@code JwtGenerator} 用
     * 我们给的 RSA 私钥签（{@link NimbusJwtEncoder} + {@link #oauthJwkSource}）。
     *
     * ## 登记装饰器为什么在最外层
     *
     * 它在 SAS 生成令牌**之后**拿到 {@code OAuth2Token}（含原文），转手交给
     * {@link OAuthTokenRecorder} 登记摘要。若登记失败就整体失败——
     * 宁可客户端拿不到令牌，也不要「签出去了但库里没有记录」（那样 R2 失效不掉它）。
     *
     * ## 为什么做成 bean 而不是调 configurer 的 setter
     *
     * Spring Security 7.1.1 里 `OAuth2AuthorizationServerConfigurer#tokenGenerator(...)`
     * 会 `getBuilder().setSharedObject(...)`，而 `getBuilder()` 要等 `init(http)` 之后才非空，
     * 在 `@Bean` 方法里调它必抛 `securityBuilder cannot be null`。
     * 定义成 bean 后，{@code OAuth2ConfigurerUtils#getTokenGenerator} 会自动取到它
     * （反编译确认：先查 shared object，拿不到就 `getOptionalBean(http, OAuth2TokenGenerator.class)`）。
     */
    @Bean
    OAuth2TokenGenerator<OAuth2Token> oauth2TokenGenerator(
            OAuthProperties properties,
            com.nimbusds.jose.jwk.source.JWKSource<com.nimbusds.jose.proc.SecurityContext> jwkSource,
            ObjectProvider<OAuthTokenRecorder> recorderProvider,
            UserRepository userRepository) {

        JwtGenerator jwtGenerator = new JwtGenerator(new NimbusJwtEncoder(jwkSource));
        jwtGenerator.setJwtCustomizer(audienceCustomizer(properties, userRepository));

        OAuth2TokenGenerator<OAuth2Token> delegate = new DelegatingOAuth2TokenGenerator(
                jwtGenerator,
                // 兜底：本批不走 REFERENCE 格式，但留着比让生成器返回 null 好
                new OAuth2AccessTokenGenerator(),
                new OAuth2RefreshTokenGenerator());

        return context -> {
            OAuth2Token token = delegate.generate(context);
            if (token == null) {
                // 只补「refresh token 被 SAS 拒绝发放」这一种情况，见 refreshTokenFallback 的注释
                token = refreshTokenFallback(context);
            }
            if (token == null) {
                return null;
            }
            OAuthTokenRecorder recorder = recorderProvider.getIfAvailable();
            if (recorder != null) {
                recorder.record(context, token);
            }
            return token;
        };
    }

    /**
     * 给 **public client 的授权码流程**补发 refresh token（批次 90 收尾，缺陷 ⑥）。
     *
     * ## 为什么需要这个兜底
     *
     * Spring Authorization Server 7.1.2 的 `OAuth2RefreshTokenGenerator#generate` 里有：
     * <pre>
     * if (!OAuth2TokenType.REFRESH_TOKEN.equals(context.getTokenType())) return null;
     * if (isPublicClientForAuthorizationCodeGrant(context)) return null;   // ← 就是这一句
     * </pre>
     * `isPublicClientForAuthorizationCodeGrant` 的判据是「授权类型 = authorization_code
     * 且客户端认证方式是 {@code ClientAuthenticationMethod.NONE}」（实测字节码）。
     * 而本系统的 MCP 客户端**按 OAuth 2.1 就是 public client**（PKCE、`token_endpoint_auth_method=none`，
     * 见 `OAuthPersistenceConfig#toRegisteredClient`），所以**一枚 refresh token 都发不出来**。
     *
     * 后果不是「刷新偶尔失败」而是**刷新永远不可能**：没有第一枚 refresh token，就没有可换的对象。
     * 而 kickoff §1 用户拍板的口径是「短期 access（15 分钟）+ 长期 refresh（30 天滑动）」，
     * 契约 §87 的 R1（解除后 refresh 不能再换令牌）也**以 refresh token 存在为前提**。
     * 所以这里必须补发，否则口径直接不成立。
     *
     * ## 四条边界（改这里之前先读）
     *
     * 1. **只在「delegate 返回 null 且 tokenType == REFRESH_TOKEN」时兜底**，不是无条件替换。
     *    将来 SAS 某版恢复给 public client 发 refresh token（或换了别的策略），我们这层不会
     *    把它盖掉——它只在 SAS 明确不发的时候才生效。
     * 2. **TTL 取 `RegisteredClient.getTokenSettings().getRefreshTokenTimeToLive()`**，
     *    不读我们自己的 `app.oauth.refresh-token-days` 再换算一遍。后者是配置入口，
     *    SAS 的 `TokenSettings` 已经是从它算出来的**唯一真源**；在这里再算一次就是第二个真源，
     *    配置改了只有一边生效的那种 bug。
     * 3. **补发后照常走 {@code recorder.record(...)}**（在调用方统一做），所以 `T_OAUTH_TOKEN`
     *    里会真的出现 REFRESH 行：R1 的「刷新令牌所属授权非 ACTIVE → invalid_grant」与
     *    R2 的「按摘要回查状态」两套判定**一行都不用改**。
     * 4. **这是对 SAS 默认策略的「有意偏离」，不是 SAS 推荐配置**，必须如实记在这里：
     *    SAS 不让 public client 拿 refresh token 的出发点是「public client 无法保证长期凭据的机密性」。
     *    本系统的缓解是：refresh token **只存 SHA-256 摘要**（库被读走也不能直接冒用）、
     *    **可按授权即时吊销**（解除授权 → 该授权下全部令牌立刻 REVOKED，R1/R2 就是证明这件事）、
     *    **30 天 TTL**、且**不轮换**（`reuseRefreshTokens(true)`，解除授权的判据不依赖客户端手里是哪一枚）。
     *    换句话说：我们接受「长期 bearer 凭据」这个风险，换取的就是「可即时吊销」——
     *    而这正是本批要交付的能力。若将来产品接受「public client 不发 refresh」，
     *    删掉这个兜底并把口径改回短期 access 即可。
     *
     * ## 为什么不用 `OAuth2RefreshTokenGenerator` 再试一次
     *
     * 拒绝逻辑就在那个类内部（`private static`），外部无法绕过；只能自己造一枚。
     * 生成值用 48 字节 `SecureRandom` 做 URL-safe Base64（与 SAS 自己用的 key generator 同级熵）。
     *
     * @return 仅当「令牌类型是 refresh token」且上下文里有客户端配置时返回补发的令牌；
     *         其余情况返回 {@code null}，把「发不发得出来」的决定权留给 SAS
     */
    private static OAuth2Token refreshTokenFallback(OAuth2TokenContext context) {
        if (!OAuth2TokenType.REFRESH_TOKEN.equals(context.getTokenType())) {
            return null;
        }
        if (context.getRegisteredClient() == null) {
            return null;
        }
        Instant issuedAt = Instant.now();
        Instant expiresAt = issuedAt.plus(
                context.getRegisteredClient().getTokenSettings().getRefreshTokenTimeToLive());
        return new OAuth2RefreshToken(newRefreshTokenValue(), issuedAt, expiresAt);
    }

    /** 补发 refresh token 的随机值：48 字节 SecureRandom → URL-safe Base64（无填充）。 */
    private static String newRefreshTokenValue() {
        byte[] bytes = new byte[48];
        REFRESH_TOKEN_SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** 补发 refresh token 用的随机源（`SecureRandom` 线程安全，全类共用一个即可）。 */
    private static final SecureRandom REFRESH_TOKEN_SECURE_RANDOM = new SecureRandom();

    /**
     * JWT 自定义：**把 {@code aud} 覆盖成 MCP 资源标识**（MCP 规范 MUST #6）。
     *
     * ⚠️ 这一步不能省。SAS 的 {@code JwtGenerator} 默认把 {@code aud} 设成
     * **客户端 id**（实测字节码：`Collections.singletonList(registeredClient.getClientId())`），
     * 不是资源服务器标识。不覆盖的话，{@code /mcp} 侧的 audience 校验会把**所有**
     * OAuth 令牌拒掉——整批白做。
     *
     * ## 只改 ACCESS_TOKEN
     *
     * `aud` 的语义是「这枚令牌签给谁」。id_token 的受众是客户端，改它会破坏 OIDC 语义
     * （本批不启用 OIDC，但也没理由写错的东西）。refresh token 不是 JWT，不过这里。
     *
     * ## refresh 换来的新 access token 也带正确的 aud
     *
     * customizer 对**每一次** ACCESS_TOKEN 生成都执行，与授权类型无关
     * （授权码换令牌 / refresh 换令牌走同一个 {@code JwtGenerator#generate}）。
     * 所以刷新一次不会掉权限。
     *
     * ## 还写两个 claim
     *
     * - {@code userType}：MCP 工具的权限判据（{@code CurrentUser.isShop()} / {@code Roles}）
     *   都读这个 claim。缺了它，OAuth 令牌换出来的身份没有任何角色，MCP 工具会一律 40300。
     *   这与既有登录令牌（{@code JwtService#issue}）用的是**同一个 claim 名**，
     *   所以 {@code SecurityConfig#toAuthorities} 不用改就能认。
     * - {@code client_id}：只用于排查「这枚令牌是哪个客户端拿到的」，不参与鉴权
     *   （鉴权看 sub + aud + userType），所以不是第二份权限真源。
     *
     * ## ⚠️ `aud` 必须用 `Collections.singletonList(...)`，不能用 `List.of(...)`
     *
     * 这条是 refresh grant 打通时才暴露的（缺陷 ⑥ 的第 3 个坑）：SAS 会把 access token 的
     * claims 一起序列化进官方表 `oauth2_authorization.attributes`，读回时用的是
     * `JdbcOAuth2AuthorizationService$Jackson3` —— 带**类型白名单**
     * （`SecurityJacksonModules`，`BasicPolymorphicTypeValidator`）。
     * 写 `List.of(x)` 时序列化出来的类型 id 是 `java.util.ImmutableCollections$List12`，
     * 不在白名单里，于是**刷新令牌换新令牌时在 `findByToken` 反序列化这一步直接抛**
     * `IllegalArgumentException: Could not resolve type id 'java.util.ImmutableCollections$List12'`
     * （实测堆栈：`...["metadata.token.claims"]->["aud"]`）。
     * SAS 自己默认写的是 `Collections.singletonList(registeredClient.getClientId())`，
     * 这个类型在白名单里——跟着它写即可。**不要**改回 `List.of` / `List.copyOf` / `Stream#toList`。
     */
    private static OAuth2TokenCustomizer<JwtEncodingContext> audienceCustomizer(
            OAuthProperties properties, UserRepository userRepository) {
        return context -> {
            if (!OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType())) {
                return;
            }
            context.getClaims().audience(Collections.singletonList(properties.getResourceIdentifier()));
            context.getClaims().claim("client_id", context.getRegisteredClient().getClientId());

            // 授权主体名是本链 UserDetails 的 username（= T_USER.login_name），
            // 而 JWT 的 sub 需要的是 user_id。这两者不能混（既有 REST 与 MCP 都按
            // user_id 认身份），所以这里把 subject 换掉。
            String principalName = context.getPrincipal() == null ? null : context.getPrincipal().getName();
            UserEntity user = principalName == null ? null
                    : userRepository.findByLoginName(principalName).orElse(null);
            if (user == null) {
                // 账号在授权过程中被删了：让签发失败，不要签出一枚「没有身份」的令牌。
                // 那枚令牌在 /mcp 侧会因为找不到用户而 401，等于把错误推迟到最难查的地方。
                throw new IllegalStateException("授权主体对应的账号已不存在：" + principalName);
            }
            context.getClaims().subject(user.getUserId());
            context.getClaims().claim(JwtService.CLAIM_USER_TYPE, user.getUserType());
            if (user.getNickname() != null) {
                context.getClaims().claim(JwtService.CLAIM_NICKNAME, user.getNickname());
            }
            // ⚠️ 刻意**不写** CLAIM_TOKEN_VERSION（ver）：那个 claim 的语义是「与
            // T_USER.token_version 比对，不等即拒」，它属于**登录令牌**的吊销机制。
            // OAuth 令牌的吊销走 T_OAUTH_TOKEN（解除授权即时生效，见 R2），
            // 两套机制混用会让「改密后 OAuth 令牌还能不能用」变成没有口径的问题。
        };
    }

    /**
     * 把既有的 {@code T_USER} 账号表接成 formLogin 的 {@code UserDetailsService}。
     *
     * ## 为什么必须用 loginName
     *
     * 用户在浏览器登录页输入的只能是登录名 + 密码（与 `POST /api/auth/login` 一致）。
     * 密码校验复用既有的 {@code PasswordEncoder} bean（BCrypt）——**不另造一套哈希**。
     *
     * ## 角色
     *
     * 只映射成 {@code ROLE_<userType>}（与 {@code SecurityConfig#toAuthorities} 同一口径）。
     * 授权流程本身不区分角色：任何活跃账号都能授权，能不能调工具由 MCP 侧判。
     *
     * ## 账号状态
     *
     * 非 {@code ACTIVE} 的账号在这里就拒。用 {@code BadCredentialsException} 而不是
     * {@code DisabledException}，是为了不透露「这个登录名存在但被禁用了」。
     */
    @Bean
    UserDetailsService oauthUserDetailsService(UserRepository userRepository) {
        return loginName -> {
            UserEntity user = userRepository.findByLoginName(loginName)
                    .orElseThrow(() -> new UsernameNotFoundException("账号不存在"));
            if (!UserStatuses.ACTIVE.equals(user.getStatus())) {
                throw new BadCredentialsException("账号已被禁用或注销");
            }
            List<GrantedAuthority> authorities = new ArrayList<>();
            if (user.getUserType() != null && !user.getUserType().isBlank()) {
                authorities.add(new SimpleGrantedAuthority("ROLE_" + user.getUserType()));
            }
            return User.withUsername(user.getLoginName())
                    .password(user.getPasswordHash())
                    .authorities(authorities)
                    .build();
        };
    }

    private static DaoAuthenticationProvider daoAuthProvider(UserDetailsService userDetailsService,
                                                            PasswordEncoder passwordEncoder) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(userDetailsService);
        provider.setPasswordEncoder(passwordEncoder);
        return provider;
    }

    /**
     * 授权服务器的 settings（RFC 8414 元数据与 issuer 都由它决定）。
     *
     * endpoint 路径全部显式写出来（而不是吃 SAS 的默认值）：默认值散在它们的代码里，
     * 升级 SAS 版本时可能漂移；写在这里就是本仓的契约，改不改一眼看得出。
     */
    @Bean
    AuthorizationServerSettings authorizationServerSettings(OAuthProperties properties) {
        return AuthorizationServerSettings.builder()
                .issuer(properties.getIssuer())
                .authorizationEndpoint("/oauth2/authorize")
                .tokenEndpoint("/oauth2/token")
                .jwkSetEndpoint("/oauth2/jwks")
                .tokenRevocationEndpoint("/oauth2/revoke")
                .tokenIntrospectionEndpoint("/oauth2/introspect")
                .clientRegistrationEndpoint("/oauth2/register")
                .build();
    }

    // ---------- public client 的 refresh grant 客户端认证（缺陷 ⑥ 的 D 方案）----------

    /** 令牌端点路径（与 {@link #authorizationServerSettings} 里 {@code tokenEndpoint} 必须一致）。 */
    private static final String TOKEN_ENDPOINT_PATH = "/oauth2/token";

    /**
     * 只为一件事存在的过滤器：让**已登记的 public client** 能用 refresh token 换新令牌。
     *
     * ## 为什么必须偏离 SAS 的默认策略
     *
     * Spring Authorization Server 7.1.2 的 `PublicClientAuthenticationConverter#convert` 第一行是
     * {@code if (!OAuth2EndpointUtils.matchesPkceTokenRequest(request)) return null;}
     * （反编译确认），而它等价于
     * `grant_type == authorization_code && code_verifier != null`。
     * 也就是说：**SAS 只在「授权码兑换」这一步给 public client 做客户端认证**，
     * `grant_type=refresh_token` 的请求**根本不会被认证**。
     * 未认证 → 本链的 `.anyRequest().authenticated()` 在 `AuthorizationFilter` 处拒 → 401
     * （实测响应就是本类 {@link #writeOAuthError} 那份 JSON）。
     *
     * 由此还引出 SAS 的第二处限制（`OAuth2RefreshTokenGenerator` 里）：
     * public client 的授权码流程**不发 refresh token**（已由上面的 {@link #refreshTokenFallback} 补上）。
     * 两处限制叠加的结果是「public client + 30 天 refresh」在 SAS 上根本不存在——
     * 而这是用户 2026-11-09 拍板的口径、也是 MCP 客户端不必每 15 分钟重走浏览器授权的前提。
     *
     * ## 为什么安全上可接受
     *
     * - refresh token **本身就是 bearer 凭据**（对 public client 尤其如此：它没有 client secret，
     *   能证明「我是这个客户端」的只有它手里的那枚 refresh token）；
     *   `client_id` 不是秘密。OAuth 2.1 允许 public client 使用 refresh token（建议轮换）。
     * - 我们**没有引入任何新的秘密传递**：本过滤器不读 body、不读密码、只读三个参数
     *   （method / path / grant_type / client_id 其中 client_id 本来就是公开值）。
     * - 我们**没有放宽任何授权规则**：`/oauth2/token` 仍然是 `authenticated`，
     *   也没有 permitAll、没有改 CSRF 名单。与「把 token 端点整个 permitAll」相比，这是窄得多的口子。
     * - 我们**不校验 refresh token 的有效性**：那是 SAS `OAuth2RefreshTokenAuthenticationProvider`
     *   的职责（它按官方表校验、再交由本系统 `T_OAUTH_TOKEN` 的 R1 拦截）。
     *   本过滤器只往 SecurityContext 里放「这个客户端是它自己」这一个事实，
     *   不碰令牌、不碰库、不写日志事件。
     *
     * ## ⚠️ 这是本批第 **2** 处对 SAS 默认策略的有意偏离
     *
     * 第 1 处是 {@link #refreshTokenFallback}（补发 public client 的 refresh token）。
     * **升级 Spring Authorization Server / Spring Security 时必须重测这两处**：
     * 重测方法就是跑 `OAuthRevocationFlowTest#R1_revokedAuthorizationCannotRefresh`
     * （它要求「拿 refresh token → 解除授权 → 换令牌 → invalid_grant」这条真实链路仍然成立），
     * 以及 `OAuthFlowTest#authorizationCodeFlowWithPkceIssuesTokenWithCorrectAudience`
     * （它要求授权码兑换仍按 SAS 自己的 PKCE 客户端认证工作）。
     *
     * ## 六条硬约束（改这个类之前先看）
     *
     * 1. **只处理 `POST /oauth2/token`**：方法或路径不对 → 立即 {@code chain.doFilter}，不碰 SecurityContext；
     * 2. **只处理 `grant_type=refresh_token`**：其他 grant（尤其 `authorization_code`）一律不碰——
     *    授权码链路由 SAS 自己的 PKCE converter 认证，我们绝不能替它做主；
     * 3. **只处理「已登记 + ENABLED + 认证方式含 NONE」的客户端**：查不到 / 已禁用 / 不含 NONE
     *    → 什么都不做，让请求自然被 401（**不自造错误响应**，错误语义归 SAS；
     *    「已禁用」由本系统 `OAuthClientBackedRepository#findByClientId` 直接返回 null 覆盖）；
     * 4. **认证对象只用 `OAuth2ClientAuthenticationToken(registeredClient, NONE, null)`**，
     *    不塞任何凭据，也**不自己校验 refresh token**；
     * 5. **必须 {@code addFilterBefore(..., AuthorizationFilter.class)}**，且**不得**为了它去
     *    permitAll `/oauth2/token`（见本类链上那处调用的注释）；
     * 6. **无状态、无副作用**：不写库、不记业务日志；上下文用完在 finally 里恢复原值
     *    （容器线程复用，不恢复会让下一个请求继承「已认证客户端」，是比不生效更难查的串味）。
     */
    private static final class PublicClientRefreshGrantAuthenticationFilter extends OncePerRequestFilter {

        private final RegisteredClientRepository registeredClientRepository;

        PublicClientRefreshGrantAuthenticationFilter(RegisteredClientRepository registeredClientRepository) {
            this.registeredClientRepository = registeredClientRepository;
        }

        @Override
        protected void doFilterInternal(jakarta.servlet.http.HttpServletRequest request,
                                        jakarta.servlet.http.HttpServletResponse response,
                                        jakarta.servlet.FilterChain filterChain)
                throws jakarta.servlet.ServletException, java.io.IOException {
            // 约束 1：只处理 POST /oauth2/token
            if (!org.springframework.http.HttpMethod.POST.matches(request.getMethod())
                    || !TOKEN_ENDPOINT_PATH.equals(request.getRequestURI())) {
                filterChain.doFilter(request, response);
                return;
            }
            // 约束 2：只处理 grant_type=refresh_token（授权码链路交给 SAS 自己的 converter）
            if (!AuthorizationGrantType.REFRESH_TOKEN.getValue().equals(request.getParameter("grant_type"))) {
                filterChain.doFilter(request, response);
                return;
            }
            // 约束 3：只处理已登记、启用中、且认证方式含 NONE（= public client）的客户端
            String clientId = request.getParameter("client_id");
            RegisteredClient registeredClient = clientId == null
                    ? null : registeredClientRepository.findByClientId(clientId);
            if (registeredClient == null
                    || !registeredClient.getClientAuthenticationMethods().contains(ClientAuthenticationMethod.NONE)) {
                // 查不到 / 已禁用 / 非 public client：什么都不做，让请求自然被 SAS/授权规则拒
                filterChain.doFilter(request, response);
                return;
            }
            // 已经被前面的 SAS converter 认证过（理论上不会走到）就不要覆盖
            Authentication existing = SecurityContextHolder.getContext().getAuthentication();
            if (existing instanceof OAuth2ClientAuthenticationToken clientAuthentication
                    && clientAuthentication.isAuthenticated()) {
                filterChain.doFilter(request, response);
                return;
            }
            // 约束 4：只放「这个客户端是它自己」这一个事实，不塞凭据、不校验 refresh token
            OAuth2ClientAuthenticationToken publicClientAuthentication =
                    new OAuth2ClientAuthenticationToken(registeredClient, ClientAuthenticationMethod.NONE, null);
            publicClientAuthentication.setAuthenticated(true);
            SecurityContextHolder.getContext().setAuthentication(publicClientAuthentication);
            try {
                filterChain.doFilter(request, response);
            } finally {
                // 约束 6：恢复原值（容器线程复用）
                SecurityContextHolder.getContext().setAuthentication(existing);
            }
        }
    }

    // ---------- 小工具 ----------

    /**
     * 路径匹配器。用 {@code PathPatternRequestMatcher}（不是已弃用的
     * {@code AntPathRequestMatcher}），与 api 链的 {@code requestMatchers(String...)}
     * 保持同一套路径语义。
     */
    private static RequestMatcher pathMatcher(String pattern) {
        return PathPatternRequestMatcher.pathPattern(pattern);
    }

    /**
     * 本链的 401 出口：**JSON，不是登录页**。
     *
     * 浏览器走 {@code /oauth2/authorize} 时由 {@code LoginUrlAuthenticationEntryPoint}
     * 跳登录页；其余路径（客户端直连、刷新失败等）不该给一个 HTML 登录页——
     * 第三方客户端拿 HTML 解析不出任何东西。这里回一个最小的 OAuth 错误体。
     */
    private static void writeOAuthError(jakarta.servlet.http.HttpServletResponse response,
                                       ObjectMapper objectMapper) throws java.io.IOException {
        response.setStatus(jakarta.servlet.http.HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(), Map.of(
                "error", "unauthorized",
                "error_description", "需要先登录才能继续这个授权流程"));
    }
}
