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

    public SecurityConfig(ObjectMapper objectMapper, UserRepository userRepository) {
        this.objectMapper = objectMapper;
        this.userRepository = userRepository;
    }

    @Bean
    SecurityFilterChain apiFilterChain(HttpSecurity http) throws Exception {        http
                // 无状态 + 令牌放 Authorization 头，不存在 CSRF 面
                .csrf(AbstractHttpConfigurer::disable)
                // 复用既有 WebCorsConfig 的白名单，不在这里再写一份
                .cors(Customizer.withDefaults())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // ⚠️ 批次 22（D40，契约 §29.3）：`/api/shop-groups`（**GET，仅启用组**）加入匿名面——
                        // 注册页要在**未登录**时拉组下拉。它是只读、只回 {groupId, groupName} 的公开列表，
                        // 管理端 CRUD 在 `/api/admin/shop-groups`（仍要管理员，不在这条 permitAll 里）。
                        //
                        // ⚠️ 批次 63（契约 §1.2）：两条**图片读口**加入匿名面——
                        // `/api/assets/defaults/**`（内置图，文件名走白名单）与
                        // `/api/assets/uploads/**`（32 位随机 fileId 取到的上传图）。
                        // 为什么必须匿名：图片要塞进 `<img src>` 与 WebGL `TextureLoader`，这两条路
                        // **带不了** `Authorization` 头（Bearer 存在 localStorage，只有 `fetch` 带得动），
                        // 要令牌就等于封面 / 立绘 / 3D 棋子立绘全部画不出来。
                        // 放开的是「只读、无归属、无隐私」的内容：内置图是有限的几张（批次 67 起十张）；
                        // 上传图要**猜中**一个随机 UUID 才能取到，且没有任何列表接口能枚举它。
                        // ⚠️ 上传口 `/api/assets/images` **不在这里**：它要登录（玩家也要能传自己的立绘）。
                        // 由此匿名面从 4 条变 **6 条**：健康检查 / 注册 / 登录 / 公开分组列表
                        // + 默认图 / 上传图——`CorsAndProductionConfigTest` 的「匿名可达面」一节盯着这个边界。
                        .requestMatchers("/api/health", "/api/auth/register", "/api/auth/login",
                                "/api/shop-groups",
                                "/api/assets/defaults/**", "/api/assets/uploads/**").permitAll()
                        // ⚠️ 2026-10-13 批次 9：这里原有 `.requestMatchers("/h2-console/**").permitAll()`——
                        // **已删除**。它放行的是一个**从来不存在**的路径：Spring Boot 4 的 H2 控制台
                        // 自动配置在独立模块 `spring-boot-h2console` 里，本项目从未声明该依赖，
                        // 所以 `/h2-console/**` 一直是 404（详见 application.yml 同处注释与
                        // `.probe/BATCH9-KICKOFF.md` §9 修订 1）。一句放行不存在的路径的 permitAll，
                        // 唯一的实际作用就是：**将来有人补上依赖时，它会顺手把无认证的库入口放出去**。
                        // 删掉它，匿名可达面就只剩上面的 permitAll 名单（批次 22 起五条、
                        // 批次 63 起**六条**：健康检查 / 注册 / 登录 / 公开分组列表 / 默认图 / 上传图，
                        // 由 CorsAndProductionConfigTest 盯住）。
                        // ⚠️ 2026-10-13 批次 8（D10）：`/` / `/index.html` / `/demo.html` 的放行**已删除**——
                        // 那是「没前端也能看一眼」的临时体验页，连同 `static/` 目录一起删了。
                        // 正式前端是 `frontend/`（Vite 自己的端口），不依赖 Spring 的静态资源。
                        // ⚠️ MCP 端点**必须**要令牌。Spring AI 的 MCP starter 自己不提供任何认证，
                        // 官方文档原话是"默认接受所有请求，任何能连到端口的客户端都能列出并调用全部工具"。
                        // 下面这行其实是多余的（anyRequest().authenticated() 已经覆盖它）——
                        // **写出来是为了让它显式、能被测试盯住，也不会被人误加进上面的 permitAll 名单。**
                        .requestMatchers("/mcp", "/mcp/**").authenticated()
                        .anyRequest().authenticated())
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((req, res, e) -> writeError(res, ErrorCode.UNAUTHORIZED))
                        .accessDeniedHandler((req, res, e) -> writeError(res, ErrorCode.FORBIDDEN)))
                .oauth2ResourceServer(oauth2 -> oauth2
                        .authenticationEntryPoint((req, res, e) -> writeError(res, ErrorCode.UNAUTHORIZED))
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(toAuthorities())));
                        // ⚠️ 2026-10-13 批次 9：这里原有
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

    private void writeError(HttpServletResponse response, ErrorCode code) throws IOException {
        response.setStatus(code.httpStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(), ApiResponse.fail(code));
    }
}
