package com.flyfish.prd.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;

/**
 * 签发访问令牌。
 *
 * 载荷只放四样：**用户ID（sub）、用户类型（userType）、昵称、令牌版本号（ver）**。
 * 刻意不放权限明细——权限从 userType 推导（见 {@link Roles}），
 * 放进去就会变成第二份真源，改了角色还得等令牌过期才生效。
 *
 * 版本号（2026-10-11 新增）是**唯一一个允许让令牌"过期前失效"的字段**：
 * 它不表达权限，只表达"这张令牌是不是还认"——见 {@link #tokenVersionOf}。
 */
@Service
public class JwtService {

    /** 自定义 claim：用户类型。与字典 USER_TYPE 的码值一致。 */
    public static final String CLAIM_USER_TYPE = "userType";
    public static final String CLAIM_NICKNAME = "nickname";
    /** 自定义 claim：令牌版本号。与 {@code T_USER.token_version} 比对，不等即拒。 */
    public static final String CLAIM_TOKEN_VERSION = "ver";

    private final JwtEncoder encoder;
    private final Duration ttl;

    public JwtService(JwtEncoder encoder, @Value("${app.jwt.ttl-minutes:720}") long ttlMinutes) {
        this.encoder = encoder;
        this.ttl = Duration.ofMinutes(ttlMinutes);
    }

    public String issue(String userId, String userType, String nickname, int tokenVersion) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .subject(userId)
                .issuedAt(now)
                .expiresAt(now.plus(ttl))
                .claim(CLAIM_USER_TYPE, userType)
                .claim(CLAIM_NICKNAME, nickname)
                .claim(CLAIM_TOKEN_VERSION, tokenVersion)
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    /**
     * 从解析好的令牌里读版本号。
     *
     * 没有这个 claim 的老令牌返回 0——与库里"没设过 = 0"对齐（{@code tokenVersionOrDefault()}），
     * 否则升级那一刻所有在线的人都会被踢下线。
     */
    public static int tokenVersionOf(Jwt jwt) {
        Object raw = jwt.getClaim(CLAIM_TOKEN_VERSION);
        return raw instanceof Number number ? number.intValue() : 0;
    }
}
