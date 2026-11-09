package com.flyfish.prd.oauth;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import java.util.UUID;

/**
 * OAuth access token 的签名密钥（批次 90 / D112，契约 §87）。
 *
 * ## 为什么必须是**非对称**（RS256），不能用既有的 HS256
 *
 * 既有的登录令牌是 HS256 对称签名（见 {@link com.flyfish.prd.security.JwtConfig}）：
 * 只有一个共享密钥，验签方必须持有**能签名的同一个密钥**。而 OAuth 的场景不同：
 * 第三方 MCP 客户端要**自己验证**令牌，它们只能拿到公钥。所以：
 * - 授权服务器用**私钥**签（本类持有）；
 * - {@code GET /oauth2/jwks} 公开**公钥**（RSA 的 public JWK）；
 * - 客户端 / 资源服务器用公钥验签。
 *
 * 用 HS256 的话，{@code /oauth2/jwks} 要么没意义，要么等于**把签名密钥公开发布**——
 * 任何人都能签出「合法」令牌。这就是本批必须引入 RSA 的原因，不是选型偏好。
 *
 * ## 密钥生命周期：**启动时生成，进程内持有**
 *
 * 本批不把密钥落库 / 落盘（契约 §87 的「明确不做」里没有密钥持久化，而它是安全项，
 * 该单独一批做）。由此产生一个**必须说清楚的后果**：
 *
 * > 重启后签名密钥变了 ⇒ 重启前签发的 access token 验签失败。
 *
 * access token 只有 15 分钟，且客户端有 refresh token 可以换新的，
 * 所以这个后果在实践上等于「重启后最多重试一次」。但**refresh token 换新令牌**这条路
 * 需要 SAS 的协议状态（在库里）与授权台账（也在库里）都还在——两者都在，所以刷新能成功。
 * 这条限制要写进文档，不能装作没有。
 *
 * ## 为什么不新增 {@code JwtEncoder} bean
 *
 * {@code JwtConfig} 已经有一个 {@code JwtEncoder}（HS256，给登录令牌用）。
 * 再暴露一个同类型的 bean 会让 {@code JwtService} 的构造器注入产生歧义
 * （Spring 按类型找到两个候选，且没有 {@code @Primary}）→ 启动失败。
 * 所以这里产出的 {@code NimbusJwtEncoder} 是**局部对象**，由
 * {@code OAuthServerConfig} 直接取用并显式交给授权服务器配置器，
 * 不注册成容器里的 bean。
 */
@Configuration
public class OAuthJwkConfig {

    /**
     * 签发 OAuth 令牌用的 RSA 密钥（私钥 + 公钥）。
     *
     * 2048 位：Nimbus 的 {@code RSAKeyGenerator.MIN_KEY_SIZE_BITS} 就是 2048，
     * 再低会被它直接拒；更高（4096）只会让每次签发慢一倍，收益在本场景不存在。
     *
     * {@code keyID} 用随机 UUID：JWKS 里每个 JWK 都要有 {@code kid}，
     * 客户端据此选验签密钥。随机而不是固定串，是为了让「重启换了密钥」这件事
     * 在客户端侧表现为「kid 变了」而不是「同一个 kid 验不过」——后者更难排查。
     */
    @Bean
    RSAKey oauthRsaKey() {
        try {
            return new RSAKeyGenerator(2048)
                    .keyID(UUID.randomUUID().toString())
                    .keyUse(KeyUse.SIGNATURE)
                    .algorithm(JWSAlgorithm.RS256)
                    .generate();
        } catch (JOSEException ex) {
            // 生成不出 RSA 密钥说明运行环境坏了（缺 JCE provider）。必须启动失败，不要静默降级
            throw new IllegalStateException("无法生成 OAuth 令牌签名用的 RSA 密钥", ex);
        }
    }

    /**
     * JWKSource：授权服务器从中取密钥来签名，{@code GET /oauth2/jwks} 从中取公钥来公开。
     *
     * SAS 的 {@code NimbusJwkSetEndpointFilter} 自己会调 {@code toPublicJWKSet()}
     * 再序列化，所以这里放**含私钥的完整 JWKSet** 是对的——私钥不会被出口泄漏出去。
     * 反过来，如果这里只放公钥，签名会直接失败。
     */
    @Bean
    JWKSource<SecurityContext> oauthJwkSource(RSAKey oauthRsaKey) {
        return new ImmutableJWKSet<>(new JWKSet(oauthRsaKey));
    }

    /**
     * 给授权服务器用的 JWT 编码器（RS256，私钥签名）。
     *
     * **刻意不标 {@code @Bean}**：理由见类注释末段（会与 {@code JwtConfig#jwtEncoder}
     * 撞类型）。它由 {@code OAuthServerConfig} 自己调用本方法拿到，
     * 属于「配置内部件」而不是「容器里的公共服务」。
     */
    JwtEncoder oauthJwtEncoder(JWKSource<SecurityContext> jwkSource) {
        return new NimbusJwtEncoder(jwkSource);
    }
}
