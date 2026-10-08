package com.flyfish.prd.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;

/**
 * 签发访问令牌。
 *
 * 载荷只放三样：**用户ID（sub）、用户类型（userType）、昵称**。
 * 刻意不放权限明细——权限从 userType 推导（见 {@link Roles}），
 * 放进去就会变成第二份真源，改了角色还得等令牌过期才生效。
 */
@Service
public class JwtService {

    /** 自定义 claim：用户类型。与字典 USER_TYPE 的码值一致。 */
    public static final String CLAIM_USER_TYPE = "userType";
    public static final String CLAIM_NICKNAME = "nickname";

    private final JwtEncoder encoder;
    private final Duration ttl;

    public JwtService(JwtEncoder encoder, @Value("${app.jwt.ttl-minutes:720}") long ttlMinutes) {
        this.encoder = encoder;
        this.ttl = Duration.ofMinutes(ttlMinutes);
    }

    public String issue(String userId, String userType, String nickname) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .subject(userId)
                .issuedAt(now)
                .expiresAt(now.plus(ttl))
                .claim(CLAIM_USER_TYPE, userType)
                .claim(CLAIM_NICKNAME, nickname)
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }
}
