package com.flyfish.prd.oauth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 令牌摘要：把令牌原文变成 {@code T_OAUTH_TOKEN.token_hash} 要的那个 64 位十六进制串。
 *
 * ## 为什么用 SHA-256 而不是 BCrypt
 *
 * 两个都是「不可逆」，但用途不同：
 * - BCrypt 是**慢哈希**，为「人会反复猜的口令」设计（每次校验几十毫秒是优点）；
 * - 令牌是**高熵随机串**，每秒可能校验很多次，且没有「猜口令」的攻击面——
 *   用 BCrypt 校验每一枚令牌会让每个 MCP 请求多几十毫秒，那个代价买不到任何安全性。
 * 所以这里用 SHA-256：快、定长、按唯一索引精确命中。
 *
 * ## 为什么不用 {@code token_hash} 做「加盐」
 *
 * 不需要加盐：加盐是为了防止「彩虹表预计算」，而令牌是高熵随机串，不存在可预计算的表；
 * 更重要的是**校验时必须能按摘要查**，加盐就得存盐、或者全表扫——前者多一列、后者不可用。
 *
 * ⚠️ 这个类**只做摘要**，不做任何比较。接口层的 `isTokenStillValid` 应当用
 * 「算摘要 → 按唯一索引查 → 判 status / expires_at」，不要自己去比字符串。
 */
public final class OAuthTokenDigests {

    private OAuthTokenDigests() {
    }

    /**
     * SHA-256 十六进制小写摘要（正好 64 字符，对齐 {@code token_hash varchar(64)}）。
     *
     * 入参为 {@code null} 时返回 {@code null}：调用方大多在「有没有这个令牌」的分支上，
     * 让 null 透传比抛异常更贴合用法（真正的 null 判定在外面做）。
     */
    public static String sha256Hex(String rawToken) {
        if (rawToken == null) {
            return null;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            // SHA-256 是 JDK 必备算法，走不到这里；真走到就是运行环境坏了，必须让启动/请求失败
            throw new IllegalStateException("JDK 不提供 SHA-256，无法对令牌做摘要", ex);
        }
    }
}
