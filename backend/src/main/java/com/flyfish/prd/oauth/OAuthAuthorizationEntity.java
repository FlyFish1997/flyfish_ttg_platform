package com.flyfish.prd.oauth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * OAuth 授权台账。对应 {@code T_OAUTH_AUTHORIZATION}（批次 90 / D112，契约 §87）。
 *
 * 一行 = **某用户同意某客户端访问的一次授权**。表结构的唯一真源是
 * {@code tools/schema/designs/t-oauth-authorization.json}。
 *
 * ## 为什么解除授权是「改状态」而不是「删行」
 *
 * 解除授权是**安全事件**：谁在何时从哪个 IP 解除了什么，必须留得下来
 * （kickoff §5 末段明文）。所以这里只把 {@code status} 置 {@code REVOKED} 并写
 * {@code revoked_at}，**任何一行都不物理删除**。
 *
 * ## ⚠️ {@code (user_id, client_pk)} 上**刻意没有唯一约束**
 *
 * 原来是 `uq_t_oauth_auth_user_client` 唯一索引，批次 90 实现时发现它与 R5 直接冲突：
 * R5 要求「重新授权（同一用户 + 同一客户端）会**新建一条**授权记录，旧的 REVOKED 行保留」
 * ——有唯一索引时第二行根本插不进去。于是改成普通索引 `idx_t_oauth_auth_user_client`。
 *
 * **由此带来的唯一后果**：同一 (user, client) 可能同时存在**多行 ACTIVE**
 * （例如并发的两次授权请求各建了一行）。这是可接受的——两行都代表同一个意思，
 * 解除时按 `status = ACTIVE` 全部置 REVOKED 即可；
 * **绝不要**写「按 (user, client) 取一条」的代码，取「当前有效授权」一律按
 * `status = 'ACTIVE'` 过滤（可能 0 条、可能多条）。
 */
@Entity
@Table(name = "T_OAUTH_AUTHORIZATION")
public class OAuthAuthorizationEntity {

    /** 授权主键：varchar(32)，UUID 去横杠。 */
    @Id
    @Column(name = "AUTHORIZATION_PK", length = 32, nullable = false)
    private String authorizationPk;

    /** 客户端（存 {@code T_OAUTH_CLIENT.client_pk}，**不是** client_id）。 */
    @Column(name = "CLIENT_PK", length = 32)
    private String clientPk;

    /** 授权人（存 {@code T_USER.user_id}）。 */
    @Column(name = "USER_ID", length = 32)
    private String userId;

    /** 用户实际同意的权限范围（空格分隔；可能与客户端申请的不完全一致）。 */
    @Column(name = "SCOPES", length = 200)
    private String scopes;

    /** 状态：{@code ACTIVE} / {@code REVOKED}（字典 {@code OAUTH_AUTHORIZATION_STATUS}）。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    /** 授权时间（用户点「同意」的时刻）。 */
    @Column(name = "GRANTED_AT")
    private LocalDateTime grantedAt;

    /** 解除时间；未解除为 {@code NULL}。 */
    @Column(name = "REVOKED_AT")
    private LocalDateTime revokedAt;

    /** 最后使用时间（该授权下的令牌最近一次成功调用工具的时刻）。 */
    @Column(name = "LAST_USED_AT")
    private LocalDateTime lastUsedAt;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected OAuthAuthorizationEntity() {
        // JPA 需要
    }

    public String getAuthorizationPk() {
        return authorizationPk;
    }

    public void setAuthorizationPk(String authorizationPk) {
        this.authorizationPk = authorizationPk;
    }

    public String getClientPk() {
        return clientPk;
    }

    public void setClientPk(String clientPk) {
        this.clientPk = clientPk;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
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

    public LocalDateTime getGrantedAt() {
        return grantedAt;
    }

    public void setGrantedAt(LocalDateTime grantedAt) {
        this.grantedAt = grantedAt;
    }

    public LocalDateTime getRevokedAt() {
        return revokedAt;
    }

    public void setRevokedAt(LocalDateTime revokedAt) {
        this.revokedAt = revokedAt;
    }

    public LocalDateTime getLastUsedAt() {
        return lastUsedAt;
    }

    public void setLastUsedAt(LocalDateTime lastUsedAt) {
        this.lastUsedAt = lastUsedAt;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }

    /** 是否生效中。**null 按已解除读**（状态不明不放行，与客户端那条同一取向）。 */
    public boolean isActive() {
        return OAuthStatuses.AUTHORIZATION_ACTIVE.equals(status);
    }
}
