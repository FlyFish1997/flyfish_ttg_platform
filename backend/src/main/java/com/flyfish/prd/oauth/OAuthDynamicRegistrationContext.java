package com.flyfish.prd.oauth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 标记「这次 `RegisteredClientRepository#save` 是不是来自动态注册」（批次 90 / D112，契约 §87）。
 *
 * ## 为什么需要它
 *
 * `T_OAUTH_CLIENT.registered_by` 要区分 DYNAMIC（第三方自己调 `POST /oauth2/register`）与
 * MANUAL（管理员手工建）。但 Spring Authorization Server 的动态注册链路最终只是调
 * `RegisteredClientRepository#save(RegisteredClient)` —— 这个方法**没有任何参数**能告诉我们
 * 「请求是从哪个端点进来的」。
 *
 * （task-5 的注释里曾写「动态注册走 OAuthClientRegistrationService」，那个类实际不存在；
 * 这是批次 90 收尾时发现的缺口，本类就是补它的。）
 *
 * ## 为什么用 ThreadLocal + 过滤器，而不是改 SAS
 *
 * 改 SAS 不可能（第三方 jar）。而 `save` 与 HTTP 请求在**同一个线程**里（Servlet 同步调用链），
 * 所以在过滤器里按请求路径打标记、在 `save` 里读，是能站住的最小实现。
 *
 * ⚠️ **不适用于异步线程池**：若将来把授权服务器链改成异步（`type=ASYNC` / WebFlux），
 * 线程会切换，这个标记会丢（表现为 `registered_by` 一律记成 MANUAL）。届时改成
 * 「在 save 的入参里带来源」或「用请求上下文传递」。
 *
 * ## 为什么一定要在 finally 里清理
 *
 * 容器线程是复用的。不清理会让**下一个请求**继承上一个请求的「动态注册」标记，
 * 把管理员手工建的客户端记成 DYNAMIC——这类串味 bug 极难排查。
 *
 * ## ⚠️ 为什么必须带 `@Order`、而且必须**早于** Spring Security 的过滤器链（批次 90 收尾修正）
 *
 * ### 1. 不写 order 就是「永不执行」，不是「偶尔不准」
 *
 * 这个类是 `@Component`，Spring Boot 会把它当**普通 servlet filter** 注册；不给 order 时
 * 默认落在 `Ordered.LOWEST_PRECEDENCE`（实测 Boot 的 filter 映射日志原文：
 * `OAuthDynamicRegistrationContext urls=[/*] order=2147483647`），而
 * `springSecurityFilterChain` 的 order 是 **-100** —— 本过滤器因此排在安全链**之后**。
 *
 * 后果是**必然失效**：`/oauth2/register` 由 AS 链里的
 * `OAuth2ClientRegistrationEndpointFilter` 处理，它写完响应就**不再调 `chain.doFilter`**，
 * 所以排在安全链之后的这个过滤器**一次都不会执行**，ThreadLocal 恒为 false，
 * `OAuthClientBackedRepository#save` 一律把来源记成 MANUAL。
 * 这就是「批次 90 收尾时 `dynamicClientRegistrationWorks` 断言 `registered_by='DYNAMIC'` 实测拿到 MANUAL」的原因。
 *
 * ### 2. 为什么用「安全链默认 order - 1」这个具体数值
 *
 * 必须早于 `springSecurityFilterChain`。该值来自 Spring Boot 的
 * `spring.security.filter.order` 默认值 **-100**（`SecurityProperties.DEFAULT_FILTER_ORDER`），
 * 所以这里取 **-101**：
 * - 不能取「随便一个很小/很大的值」：order 太小（如 `HIGHEST_PRECEDENCE`）会排到
 *   `characterEncodingFilter` 之前，无谓地改变请求编码阶段的顺序；order 太大（默认值）就是上面那个死局。
 * - 理想写法是引用 `SecurityProperties.DEFAULT_FILTER_ORDER - 1`，跟着 Spring Security 的常量走；
 *   但本项目的**编译期不依赖** Boot 4 的 `spring-boot-security` 自动配置模块
 *   （`SecurityProperties` 在 Boot 4 已从 `spring-boot-autoconfigure` 挪到
 *   `org.springframework.boot.security.autoconfigure`，该 jar 不在编译 classpath 上），
 *   而本批**不允许改 `pom.xml`**。所以这里写死 `-101` 并把来源写清楚；
 *   若将来 Boot 改了默认 order，需要同步改这个数字（偏离时本类的标记就会重新失效，
 *   `dynamicClientRegistrationWorks` 会立刻变红，不会静默）。
 *
 * 这样注册请求一进来就先打标记，安全链处理完返回时 `finally` 清理，
 * `save()` 在同一线程里读得到 true。
 */
@Component
@Order(-101)
public class OAuthDynamicRegistrationContext extends OncePerRequestFilter {

    /** RFC 7591 的注册端点路径（与 SAS 默认一致）。 */
    static final String REGISTRATION_PATH = "/oauth2/register";

    private static final ThreadLocal<Boolean> CURRENT_REQUEST_IS_DYNAMIC = new ThreadLocal<>();

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        boolean dynamic = REGISTRATION_PATH.equals(request.getRequestURI());
        Boolean previous = CURRENT_REQUEST_IS_DYNAMIC.get();
        CURRENT_REQUEST_IS_DYNAMIC.set(dynamic);
        try {
            filterChain.doFilter(request, response);
        } finally {
            // 恢复而不是无条件 remove：过滤器理论上可嵌套，恢复上一层的值才不破坏语义
            if (previous == null) {
                CURRENT_REQUEST_IS_DYNAMIC.remove();
            } else {
                CURRENT_REQUEST_IS_DYNAMIC.set(previous);
            }
        }
    }

    /**
     * 当前线程是否正在处理一次动态注册请求。
     *
     * 拿不到标记（非 Web 线程，如启动期种子数据）时返回 {@code false}，
     * 即按 MANUAL 记——那正是「手工建」的语义。
     */
    static boolean isDynamicRegistration() {
        return Boolean.TRUE.equals(CURRENT_REQUEST_IS_DYNAMIC.get());
    }
}
