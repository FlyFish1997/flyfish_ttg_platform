package com.flyfish.prd.security;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

/**
 * JWT 的签发与校验。
 *
 * 为什么走 Spring 自家的 oauth2-resource-server 而不是第三方 JWT 库：
 * 版本由 Spring Boot 的 BOM 托管，**不需要我们自己赌兼容性**；
 * 它内含 Nimbus JOSE，签发（{@link JwtEncoder}）与验签（{@link JwtDecoder}）都有。
 *
 * 密钥的启动自检：HS256 要求密钥不短于 256 位。**配短了就直接启动失败**，
 * 而不是悄悄降级成弱密钥——后者是那种上线很久都没人发现的问题。
 */
@Configuration
public class JwtConfig {

    private static final int MIN_SECRET_BYTES = 32;

    @Bean
    SecretKey jwtSecretKey(@Value("${app.jwt.secret}") String secret) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException(
                    "app.jwt.secret 至少需要 " + MIN_SECRET_BYTES + " 字节（HS256 要求不短于 256 位），当前只有 "
                            + bytes.length + " 字节");
        }
        return new SecretKeySpec(bytes, "HmacSHA256");
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey jwtSecretKey) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(jwtSecretKey));
    }

    /**
     * JWT 验签器：**按 `alg` 分派到 HS256 / RS256 两套**（批次 90 / D112，契约 §87.6）。
     *
     * ## 为什么必须双算法（不是历史遗留，别删任何一支）
     *
     * 系统里同时存在两种令牌，签名方式**本质不同**，不能合并：
     * - **登录令牌**（`/api/auth/login` 发）：HS256 对称签名，只有一个共享密钥。
     *   验签方与签发方是同一进程，够用。
     * - **OAuth access token**（`/oauth2/token` 发）：RS256 非对称签名。
     *   因为第三方 MCP 客户端要**自己验签**，只能拿公钥（`GET /oauth2/jwks`）；
     *   若用 HS256，公钥发布就等于把签名密钥公开，任何人都能签出「合法」令牌。
     *
     * 两种令牌都要能过 `/mcp` 与 `/api/**`，所以这里按令牌头里的 `alg` 分派。
     * **删掉 RS256 那一支** = OAuth 令牌全部 401；**删掉 HS256 那一支** = 现有前端全部被踢下线。
     *
     * ## 为什么不注册两个 `JwtDecoder` bean
     *
     * `oauth2ResourceServer().jwt()` 是按类型取**唯一**的 `JwtDecoder` bean；
     * 注册两个会因歧义启动失败（除非加 `@Primary`，那又会让另一半静默失效）。
     * 所以对外只有一个组合器。
     */
    @Bean
    JwtDecoder jwtDecoder(SecretKey jwtSecretKey,
                          com.nimbusds.jose.jwk.RSAKey oauthRsaKey) {
        NimbusJwtDecoder hs256 = NimbusJwtDecoder.withSecretKey(jwtSecretKey)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();

        java.security.PublicKey publicKey;
        try {
            publicKey = oauthRsaKey.toPublicKey();
        } catch (com.nimbusds.jose.JOSEException ex) {
            // 密钥是启动时自己生成的 RSAKey，取公钥失败说明 JCE 环境坏了 → 直接启动失败
            throw new IllegalStateException("无法从 OAuth RSA 密钥导出公钥，RS256 令牌将无法验签", ex);
        }
        NimbusJwtDecoder rs256 = NimbusJwtDecoder
                .withPublicKey((java.security.interfaces.RSAPublicKey) publicKey)
                .signatureAlgorithm(SignatureAlgorithm.RS256)
                .build();

        return token -> {
            com.nimbusds.jose.JWSAlgorithm algorithm = signingAlgorithmOf(token);
            if (com.nimbusds.jose.JWSAlgorithm.RS256.equals(algorithm)) {
                return rs256.decode(token);
            }
            if (com.nimbusds.jose.JWSAlgorithm.HS256.equals(algorithm)) {
                return hs256.decode(token);
            }
            // 只认这两种。别的算法（尤其是 `none`）必须当场拒：
            // JWT 安全里最经典的坑就是「接受 none / 接受算法混淆」。
            throw new JwtException("不支持的令牌签名算法：" + algorithm);
        };
    }

    /** 读令牌头里的 `alg`（不验签，只用来选验签器；验签本身仍由选中的 decoder 做）。 */
    private static com.nimbusds.jose.JWSAlgorithm signingAlgorithmOf(String token) {
        try {
            return com.nimbusds.jose.JWSObject.parse(token).getHeader().getAlgorithm();
        } catch (java.text.ParseException ex) {
            throw new JwtException("令牌格式不合法，读不出签名算法", ex);
        }
    }
}
