package com.flyfish.prd.security;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.common.ErrorCode;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AbstractAuthenticationToken;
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
 * 安全配置：**无状态 JWT**。
 *
 * 为什么无状态而不是服务端会话：前后端分离 + 已有 CORS 白名单，无状态令牌不需要新增令牌表、
 * 不需要会话存储；代价是无法主动吊销单个令牌（只能等过期）——在开发期这个代价可以接受，
 * 真要吊销时再引入"令牌版本号"字段并重新讨论。
 *
 * 两个出口都自建：**401 与 403 也必须走统一响应包装**。
 * 用 Spring 默认出口的话，同一套接口会出现两种错误响应形状，前端得写两套判断。
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private final ObjectMapper objectMapper;

    public SecurityConfig(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Bean
    SecurityFilterChain apiFilterChain(HttpSecurity http) throws Exception {        http
                // 无状态 + 令牌放 Authorization 头，不存在 CSRF 面
                .csrf(AbstractHttpConfigurer::disable)
                // 复用既有 WebCorsConfig 的白名单，不在这里再写一份
                .cors(Customizer.withDefaults())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/health", "/api/auth/register", "/api/auth/login").permitAll()
                        // H2 控制台是开发工具；生产必须关掉（见 application.yml 的开关）
                        .requestMatchers("/h2-console/**").permitAll()
                        // 静态体验页（开发期临时件，见 docs/部署与启动.md）。
                        // 页面本身不含任何数据，数据全靠带令牌的接口拿，所以可以公开。
                        .requestMatchers("/", "/index.html", "/demo.html", "/favicon.ico").permitAll()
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
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(toAuthorities())))
                // 只为 H2 控制台放行同源 iframe；业务接口不依赖它
                .headers(headers -> headers.frameOptions(frame -> frame.sameOrigin()));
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
     * 把令牌里的 {@code userType} 变成 Spring Security 的权限。
     *
     * 映射成 {@code ROLE_<TYPE>}，于是方法上可以写 {@code @PreAuthorize(Roles.SHOP_OR_ADMIN)}。
     * 刻意**不**再从数据库读角色：类型是注册时定的、极少变，读库会让每个请求多一次查询。
     */
    private Converter<Jwt, AbstractAuthenticationToken> toAuthorities() {
        return jwt -> {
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
