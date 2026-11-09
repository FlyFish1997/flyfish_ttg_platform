package com.flyfish.prd.oauth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * OAuth 令牌台账。对应 {@code T_OAUTH_TOKEN}（批次 90 / D112，契约 §87）。
 *
 * 一行 = 一枚签发出去的 access / refresh 令牌。
 *
 * ## ⚠️ 只存**摘要**，绝不存令牌原文
 *
 * {@code token_hash} 是令牌的 SHA-256（十六进制 64 字符）。校验时把来者令牌算一遍摘要
 * 再按这一列查。用哈希而不是明文：**令牌就是密码**，库被读走不该等于账号被接管。
 * 见 {@code OAuthTokenDigests#sha256Hex}。
 *
 * ## 这一张表是 R2 的唯一落点
 *
 * R2 = 「解除授权后，已签发未过期的 access token **立即失效**（不等它自然到期）」。
 * 无状态 JWT 本身做不到这件事，所以资源侧每次请求都要拿 JWT 的 {@code jti}
 * 算摘要回查这一行的 {@code status}（代价：每个 OAuth 令牌请求多一次按唯一索引的查询，
 * 与既有 {@code T_USER.token_version} 那次查询同级）。
 *
 * ## 行不会被删
 *
 * 到期 / 轮换 / 解除 / 客户端禁用**统一**置 {@code status = REVOKED} 并写 {@code revoked_at}，
 * 行本身保留（审计要能回答「这枚令牌后来怎么了」）。自然到期的行 {@code revoked_at} 为 {@code NULL}。
 */
@Entity
@Table(name = "T_OAUTH_TOKEN")
public class OAuthTokenEntity {

    /** 令牌主键：varchar(32)，UUID 去横杠。 */
    @Id
    @Column(name = "TOKEN_PK", length = 32, nullable = false)
    private String tokenPk;

    /** 令牌的 SHA-256 摘要（64 位十六进制）。**绝不存原文**。 */
    @Column(name = "TOKEN_HASH", length = 64)
    private String tokenHash;

    /** {@code ACCESS} / {@code REFRESH}（字典 {@code OAUTH_TOKEN_TYPE}）。 */
    @Column(name = "TOKEN_TYPE", length = 64)
    private String tokenType;

    /**
     * 所属授权（{@code T_OAUTH_AUTHORIZATION.authorization_pk}）。
     *
     * 解除授权时按这一列级联吊销——**一条授权下的所有令牌一起失效**。
     * 这枚令牌**必须**能反查到授权：没有授权的令牌是不该存在的状态，写入前就该拦。
     */
    @Column(name = "AUTHORIZATION_PK", length = 32)
    private String authorizationPk;

    /** 令牌代表的用户（冗余存一份，校验时免一次连表；必须与所属授权的 user_id 一致）。 */
    @Column(name = "USER_ID", length = 32)
    private String userId;

    /** 令牌所属客户端（冗余存一份；客户端被禁用时按这一列批量吊销）。 */
    @Column(name = "CLIENT_PK", length = 32)
    private String clientPk;

    /** 令牌的权限范围（空格分隔），签发时从授权复制。 */
    @Column(name = "SCOPES", length = 200)
    private String scopes;

    /** {@code ACTIVE} / {@code REVOKED}（字典 {@code OAUTH_TOKEN_STATUS}）。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    /**
     * 到期时间。**到期判定以本列为准**，不依赖 JWT 里的 {@code exp}
     * （JWT 的 exp 是给客户端看的，服务端的权威判据在这里）。
     */
    @Column(name = "EXPIRES_AT")
    private LocalDateTime expiresAt;

    /** 签发时间。 */
    @Column(name = "ISSUED_AT")
    private LocalDateTime issuedAt;

    /** 失效时间（被吊销 / 轮换 / 解除 / 客户端禁用的时刻）；自然到期为 {@code NULL}。 */
    @Column(name = "REVOKED_AT")
    private LocalDateTime revokedAt;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    protected OAuthTokenEntity() {
        // JPA 需要
    }

    public String getTokenPk() {
        return tokenPk;
    }

    public void setTokenPk(String tokenPk) {
        this.tokenPk = tokenPk;
    }

    public String getTokenHash() {
        return tokenHash;
    }

    public void setTokenHash(String tokenHash) {
        this.tokenHash = tokenHash;
    }

    public String getTokenType() {
        return tokenType;
    }

    public void setTokenType(String tokenType) {
        this.tokenType = tokenType;
    }

    public String getAuthorizationPk() {
        return authorizationPk;
    }

    public void setAuthorizationPk(String authorizationPk) {
        this.authorizationPk = authorizationPk;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getClientPk() {
        return clientPk;
    }

    public void setClientPk(String clientPk) {
        this.clientPk = clientPk;
    }

    public String getScopes() {
        return scopes;
    }

    public void setScopes(String scopes) {
        this.scopes = scopes;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public LocalDateTime getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(LocalDateTime expiresAt) {
        this.expiresAt = expiresAt;
    }

    public LocalDateTime getIssuedAt() {
        return issuedAt;
    }

    public void setIssuedAt(LocalDateTime issuedAt) {
        this.issuedAt = issuedAt;
    }

    public LocalDateTime getRevokedAt() {
        return revokedAt;
    }

    public void setRevokedAt(LocalDateTime revokedAt) {
        this.revokedAt = revokedAt;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    /** 是否还有效：状态为 ACTIVE **且** 未到期。null 状态按已失效读。 */
    public boolean isUsableAt(LocalDateTime now) {
        return OAuthStatuses.TOKEN_ACTIVE.equals(status)
                && (expiresAt == null || expiresAt.isAfter(now));
    }
}
