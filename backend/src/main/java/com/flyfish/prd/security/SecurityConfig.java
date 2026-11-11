package com.flyfish.prd.security;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.user.UserStatuses;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.SecurityFilterChain;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 安全配置：**无状态 JWT + 令牌版本号吊销**。
 *
 * 为什么无状态而不是服务端会话：前后端分离 + 已有 CORS 白名单，无状态令牌不需要新增令牌表、
 * 不需要会话存储。
 *
 * ⚠️ **2026-10-11 起多了一次读库**：用户要求「管理员禁用店家要立即生效」，
 * 而无状态令牌本身无法吊销 → 每个请求都要拿令牌里的 `ver` 与 `T_USER.token_version` 比对。
 * 这是"可吊销"必然的代价（原注释里写的"真要吊销时再引入令牌版本号"就是这一步）。
 * 仍然**不**从库里读角色：权限继续只由令牌里的 `userType` 推导（改了角色不会影响已有令牌）。
 *
 * 两个出口都自建：**401 与 403 也必须走统一响应包装**。
 * 用 Spring 默认出口的话，同一套接口会出现两种错误响应形状，前端得写两套判断。
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private final ObjectMapper objectMapper;
    private final UserRepository userRepository;
    private final com.flyfish.prd.oauth.OAuthProperties oauthProperties;
    private final com.flyfish.prd.oauth.OAuthAuthorizationService oauthAuthorizationService;

    public SecurityConfig(ObjectMapper objectMapper, UserRepository userRepository,
                          com.flyfish.prd.oauth.OAuthProperties oauthProperties,
                          com.flyfish.prd.oauth.OAuthAuthorizationService oauthAuthorizationService) {
        this.objectMapper = objectMapper;
        this.userRepository = userRepository;
        this.oauthProperties = oauthProperties;
        this.oauthAuthorizationService = oauthAuthorizationService;
    }

    @Bean
    SecurityFilterChain apiFilterChain(HttpSecurity http) throws Exception {        http
                // 无状态 + 令牌放 Authorization 头，不存在 CSRF 面
                .csrf(AbstractHttpConfigurer::disable)
                // 复用既有 WebCorsConfig 的白名单，不在这里再写一份
                .cors(Customizer.withDefaults())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // ⚠️ （D40，契约 §29.3）：`/api/shop-groups`（**GET，仅启用组**）加入匿名面——
                        // 注册页要在**未登录**时拉组下拉。它是只读、只回 {groupId, groupName} 的公开列表，
                        // 管理端 CRUD 在 `/api/admin/shop-groups`（仍要管理员，不在这条 permitAll 里）。
                        //
                        // ⚠️ 接口契约 §63.3（默认素材通用规则 §25 R6「读取不鉴权」）：两条**图片读口**
                        // 加入匿名面——`/api/assets/defaults/**`（内置图，文件名走白名单）与
                        // `/api/assets/uploads/**`（32 位随机 fileId 取到的上传图）。
                        // 为什么必须匿名：图片要塞进 `<img src>` 与 WebGL `TextureLoader`，这两条路
                        // **带不了** `Authorization` 头（Bearer 存在 localStorage，只有 `fetch` 带得动），
                        // 要令牌就等于封面 / 立绘 / 技能图标 / 3D 棋子立绘全部画不出来。
                        // 放开的是「只读、无归属、无隐私」的内容：内置图是有限的十张（白名单可枚举）；
                        // 上传图要**猜中**一个随机 UUID 才能取到，且没有任何列表接口能枚举它。
                        // ⚠️ 上传口 `/api/assets/images` **不在这里**：它要登录（玩家也要能传自己的立绘）。
                        // 由此匿名面从 4 条变 **6 条**：健康检查 / 注册 / 登录 / 公开分组列表
                        // + 默认图 / 上传图——`CorsAndProductionConfigTest` 的「匿名可达面」一节盯着这个边界。
                        .requestMatchers("/api/health", "/api/auth/register", "/api/auth/login",
                                "/api/shop-groups",
                                "/api/assets/defaults/**", "/api/assets/uploads/**").permitAll()
                        // ⚠️ 批次 90（D112，契约 §87）：**新增 4 条**匿名面，且只增这 4 条——
                        // 6 条变 **10 条**。MCP 规范 2025-06-18 Authorization 章的要求逼出来的：
                        // 1. `/.well-known/oauth-protected-resource`（RFC 9728，MUST #1）：
                        //    客户端被 401 打回来之后**在没有令牌的情况下**读它，才知道该去哪个
                        //    授权服务器要令牌。它要是需要令牌，整条引导链就永远起不来。
                        // 2. `/.well-known/oauth-authorization-server`（RFC 8414，MUST #4）：
                        //    同上，授权服务器元数据是引导链的第二站。
                        // 3. `/oauth2/**`：授权服务器自己的端点。`/oauth2/authorize` 是**浏览器
                        //    导航**（不受 Bearer 保护，由会话 + PKCE + state 保护）；`/oauth2/token`
                        //    与 `/oauth2/register` 是**客户端认证**（public client 无密钥，
                        //    靠 PKCE 与 redirect_uri 精确匹配）；`/oauth2/jwks` 是公开公钥。
                        //    把它们挡在令牌后面会造成「要先有令牌才能拿令牌」的死锁。
                        // 4. `/oauth2/consent`：同意页。用户在这一页之前当然还没同意，
                        //    也就谈不上持有 OAuth 令牌；它是登录会话的一部分。
                        //
                        // ⚠️ 这 4 条**不影响** `/api/**` 与 `/mcp` 的任何一条（它们仍 authenticated）。
                        // ⚠️ 这 4 条里**没有** `/login`：formLogin 的登录页只在授权服务器那条
                        //    链（`OAuthServerConfig`，order=1）里生效，本链不需要也不该放行它。
                        .requestMatchers(
                                com.flyfish.prd.oauth.OAuthDiscoveryController.PROTECTED_RESOURCE_METADATA_PATH,
                                // RFC 9728 §3.1 的规范地址带资源路径后缀（本系统 `.../mcp`）。
                                // 正常会先被授权服务器链（order=1）接管并作答；这里再放行一次是**兜底**，
                                // 避免哪天链的匹配写漏后，客户端读元数据掉到 api 链拿 401。
                                // 外部缺陷报告 D2（2026-11-11）就是「后缀形式落到 api 链 → 内容残缺」。
                                com.flyfish.prd.oauth.OAuthDiscoveryController.PROTECTED_RESOURCE_METADATA_PATH + "/**",
                                "/.well-known/oauth-authorization-server",
                                "/oauth2/**",
                                com.flyfish.prd.oauth.OAuthConsentController.CONSENT_PATH).permitAll()
                        // ⚠️ 2026-10-13 契约 §17：这里原有 `.requestMatchers("/h2-console/**").permitAll()`——
                        // **已删除**。它放行的是一个**从来不存在**的路径：Spring Boot 4 的 H2 控制台
                        // 自动配置在独立模块 `spring-boot-h2console` 里，本项目从未声明该依赖，
                        // 所以 `/h2-console/**` 一直是 404（详见 application.yml 同处注释与
                        // `.probe/BATCH9-KICKOFF.md` §9 修订 1）。一句放行不存在的路径的 permitAll，
                        // 唯一的实际作用就是：**将来有人补上依赖时，它会顺手把无认证的库入口放出去**。
                        // 删掉它，匿名可达面就只剩上面的 permitAll 名单：健康检查 / 注册 / 登录 /
                        // 公开分组列表 / 默认图 / 上传图（共六条，由 CorsAndProductionConfigTest 盯住）。
                        // ⚠️ 2026-10-13 契约 §16（D10）：`/` / `/index.html` / `/demo.html` 的放行**已删除**——
                        // 那是「没前端也能看一眼」的临时体验页，连同 `static/` 目录一起删了。
                        // 正式前端是 `frontend/`（Vite 自己的端口），不依赖 Spring 的静态资源。
                        // ⚠️ MCP 端点**必须**要令牌。Spring AI 的 MCP starter 自己不提供任何认证，
                        // 官方文档原话是"默认接受所有请求，任何能连到端口的客户端都能列出并调用全部工具"。
                        // 下面这行其实是多余的（anyRequest().authenticated() 已经覆盖它）——
                        // **写出来是为了让它显式、能被测试盯住，也不会被人误加进上面的 permitAll 名单。**
                        .requestMatchers("/mcp", "/mcp/**").authenticated()
                        .anyRequest().authenticated())
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((req, res, e) -> writeUnauthorized(res))
                        .accessDeniedHandler((req, res, e) -> writeError(res, ErrorCode.FORBIDDEN)))
                .oauth2ResourceServer(oauth2 -> oauth2
                        .authenticationEntryPoint((req, res, e) -> writeUnauthorized(res))
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(toAuthorities())));
                        // ⚠️ 2026-10-13 契约 §17：这里原有
                        // `.headers(headers -> headers.frameOptions(frame -> frame.sameOrigin()))`——**已删除**。
                        // 它唯一的用途是让 H2 控制台能在同源 iframe 里打开，而那个控制台不存在
                        // （见上面 authorizeHttpRequests 的注释）；`backend/src/main/resources/` 下
                        // 也没有任何 HTML（D10 已删 `static/`），所以不需要放宽 frameOptions。
                        // 删掉后 Spring Security 默认的 `X-Frame-Options: DENY` 生效，是更紧的一侧。
        return http.build();
    }

    /**
     * 密码加密器。BCrypt 自带随机盐——**同一个密码每次编码结果都不同**，
     * 所以校验只能走 {@code matches}，不能用字符串相等。
     */
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /**
     * 把令牌里的 {@code userType} 变成 Spring Security 的权限，并**顺手校验令牌是否已被吊销**。
     *
     * 映射成 {@code ROLE_<TYPE>}，于是方法上可以写 {@code @PreAuthorize(Roles.SHOP_OR_ADMIN)}。
     * 刻意**不**再从数据库读角色：类型是注册时定的、极少变，读库会让每个请求多一次查询。
     *
     * 但**令牌版本号必须读库**（一次按主键的查询）：禁用 / 改密会把版本 +1，
     * 这里不一致就抛 {@link BadCredentialsException}，由资源服务器的 401 出口包成统一响应。
     */
    private Converter<Jwt, AbstractAuthenticationToken> toAuthorities() {
        return jwt -> {
            // ---------- audience 校验（批次 90 / D112，MCP 规范 MUST #6）----------
            //
            // 语义：OAuth access token 的 `aud` 必须是「本 MCP 资源标识」，
            // 否则这枚令牌是签给**别的**资源的，不能拿来打我们。
            //
            // ⚠️ **判定规则刻意为「有 aud 才校验」**，不要改成「必须有 aud」：
            // `/api/auth/login` 发的既有登录令牌**没有 aud**，而它必须继续可用
            // （前端、既有 12 条 McpFlowTest 全靠它）。要求所有令牌都带 aud
            // 会把现有前端整片踢下线——这是本批最容易改错的一处。
            List<String> audience = jwt.getAudience();
            boolean isOAuthToken = audience != null && !audience.isEmpty();
            if (isOAuthToken && !audience.contains(oauthProperties.getResourceIdentifier())) {
                throw new BadCredentialsException(
                        "令牌的受众不是本资源（aud=" + audience + "，期望含 "
                                + oauthProperties.getResourceIdentifier() + "）");
            }

            // ---------- 吊销即时生效（批次 90 / D112，契约 §87.5 的 R2）----------
            //
            // 【为什么必须查库，不能只信签名】
            // JWT 签名只能证明「这枚令牌确实是我们签出去的」，它**证明不了**「这枚令牌现在
            // 还有效」。用户点「解除授权」后，那枚 access token 里的 exp 还在（最长 15 分钟），
            // 签名也照样合法——不查库的话，解除授权要等它自然过期才生效，
            // 而那 15 分钟里被解除的客户端仍然能读写用户数据。
            //
            // 【只对 OAuth 令牌查】
            // 既有 HS256 登录令牌不在 T_OAUTH_TOKEN 里（它靠 `ver` 比对吊销，见上面那段），
            // 对它查库会一律 false，把现有前端与 12 条 McpFlowTest 全部打红。
            //
            // 【代价】每个 OAuth 令牌请求多一次按唯一索引（token_hash）的查询，
            // 与既有 tokenVersion 那次主键查询同级。不接 markAuthorizationUsed，
            // 所以**不会**多一次写——`last_used_at` 因此可能滞后（已知边界，见契约 §87）。
            if (isOAuthToken) {
                String tokenDigest = com.flyfish.prd.oauth.OAuthTokenDigests
                        .sha256Hex(jwt.getTokenValue());
                if (!oauthAuthorizationService.isAccessTokenUsable(tokenDigest)) {
                    throw new BadCredentialsException("令牌已被解除授权或已失效");
                }
            }

            UserEntity user = userRepository.findById(jwt.getSubject())
                    .orElseThrow(() -> new BadCredentialsException("令牌对应的账号不存在"));
            if (!UserStatuses.ACTIVE.equals(user.getStatus())) {
                throw new BadCredentialsException("账号已被禁用或注销");
            }
            if (JwtService.tokenVersionOf(jwt) != user.tokenVersionOrDefault()) {
                throw new BadCredentialsException("令牌已被吊销（账号被禁用或改过密码）");
            }

            String userType = jwt.getClaimAsString(JwtService.CLAIM_USER_TYPE);
            List<GrantedAuthority> authorities = (userType == null || userType.isBlank())
                    ? List.of()
                    : List.of(new SimpleGrantedAuthority("ROLE_" + userType));
            return new JwtAuthenticationToken(jwt, authorities, jwt.getSubject());
        };
    }

    /**
     * 401 出口：统一包装 **+ {@code WWW-Authenticate} 头**（批次 90 / D112，MCP 规范 MUST #3）。
     *
     * ## 为什么必须带这个头
     *
     * MCP 2025-06-18 Authorization 章的 MUST：401 响应**必须**用 {@code WWW-Authenticate}
     * 指出受保护资源元数据的地址。客户端靠它完成整条引导：
     * 无令牌请求 → 401 + 头 → 读 {@code resource_metadata} 指向的 RFC 9728 元数据 →
     * 找到 {@code authorization_servers} → 走 OAuth 授权 → 拿令牌重试。
     *
     * 没有这个头，客户端只知道「401」，不知道该去哪授权——线上表现是
     * 「MCP 客户端报无法认证，但没有更多信息」，排查成本极高。
     *
     * ## 头里的地址来自配置，不是来自请求
     *
     * 用 {@code app.oauth.issuer} 拼（见 {@code OAuthProperties#protectedResourceMetadataUrl}），
     * 不用请求的 Host：反代 / 多域名下 Host 不可信，而元数据地址必须与客户端「发现」
     * 用的地址一致。代价是多注入一个 {@code OAuthProperties}，换来的是行为可预测。
     *
     * ## ⚠️ 只对 401 加，403 不加
     *
     * 403 是「你已认证但没有权限」，再让客户端去授权只会误导它重新走一遍流程
     * （它已经有令牌了，重走一遍拿到的还是同一个没有权限的身份）。
     * 所以 {@code writeError(res, ErrorCode.FORBIDDEN)} 那条路**没有**这个头。
     */
    private void writeUnauthorized(HttpServletResponse response) throws IOException {
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE,
                "Bearer resource_metadata=\"" + oauthProperties.protectedResourceMetadataUrl() + "\"");
        writeError(response, ErrorCode.UNAUTHORIZED);
    }

    private void writeError(HttpServletResponse response, ErrorCode code) throws IOException {
        response.setStatus(code.httpStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(), ApiResponse.fail(code));
    }
}
