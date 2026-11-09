package com.flyfish.prd.oauth;

import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;

/**
 * 令牌**签发之后**的回调缝：把每一枚签发出去的令牌登记进 {@code T_OAUTH_TOKEN}。
 *
 * ## 为什么需要这个缝，而不是写在某个 Service 里
 *
 * access token（自包含 JWT）与 refresh token（不透明串）都是 **Spring Authorization Server
 * 在内部生成**的，我们的代码拿不到「刚签发的那一枚」。唯一能拿到它的地方是
 * {@code OAuth2TokenGenerator} 的出口，所以 {@link OAuthServerConfig} 用装饰器把
 * 这个回调挂在生成器后面（见 {@code recordingTokenGenerator}）。
 *
 * ## 为什么是接口而不是直接写实现
 *
 * 登记令牌要写 {@code T_OAUTH_AUTHORIZATION} 与 {@code T_OAUTH_TOKEN} 两张表，
 * 而「哪一枚令牌属于哪一条授权」需要授权台账的写入顺序配合 —— 那属于解除授权服务
 * （task-6 的 {@code OAuthAuthorizationService}）的职责。这里只留一个**能力声明**：
 * 「令牌签出来了，参数都在这儿」。没有实现时（{@code ObjectProvider} 取不到）
 * 装饰器什么都不做——那是**不完整的部署**（令牌不会被登记，R2 失效），
 * 所以要打一条 WARN，而不是静默跳过。
 *
 * ⚠️ 实现方**必须**保证幂等与短事务：本回调在 SAS 的请求线程里同步执行，
 * 抛异常会让令牌签发整体失败（宁可签发失败，也不要「签出去了但库上没有记录」）。
 */
public interface OAuthTokenRecorder {

    /**
     * 记录一枚刚签发的令牌。
     *
     * @param context SAS 的令牌上下文（含 {@code RegisteredClient}、授权主体、授权类型、scope）
     * @param token   刚生成的令牌（access / refresh / id_token 之一）
     */
    void record(OAuth2TokenContext context, OAuth2Token token);
}
