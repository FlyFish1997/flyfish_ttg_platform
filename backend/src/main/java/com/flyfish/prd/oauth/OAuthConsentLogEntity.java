package com.flyfish.prd.oauth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * OAuth 同意与解除留痕。对应 {@code T_OAUTH_CONSENT_LOG}（批次 90 / D112，契约 §87）。
 *
 * ## 只增不改不删
 *
 * 这张表是**审计证据**：解除授权是安全事件，必须能回答「什么时候、谁、从哪个地址、
 * 解除了什么、连带打掉了多少枚令牌」。所以本应用**没有任何代码**会 update / delete 它，
 * 也没有对外的写入端点——行只能由服务层在同意 / 解除时插入。
 *
 * ## 为什么 {@code client_name} 与 {@code operator_role} 是快照
 *
 * 客户端后来改名、操作人后来换了角色，都不该让历史留痕对不上「当时看到的是谁」。
 * 冗余存一份快照就是为此（不是可推导的重复列）。
 */
@Entity
@Table(name = "T_OAUTH_CONSENT_LOG")
public class OAuthConsentLogEntity {

    /** 留痕主键：varchar(32)，UUID 去横杠。 */
    @Id
    @Column(name = "CONSENT_LOG_PK", length = 32, nullable = false)
    private String consentLogPk;

    /**
     * 动作：{@code GRANT} / {@code USER_REVOKE} / {@code ADMIN_REVOKE} / {@code CLIENT_DISABLED}
     * （字典 {@code OAUTH_CONSENT_ACTION}，见 {@link OAuthStatuses}）。
     */
    @Column(name = "ACTION_TYPE", length = 64)
    private String actionType;

    /** 关联的授权（同意时就是新建的那一条）。 */
    @Column(name = "AUTHORIZATION_PK", length = 32)
    private String authorizationPk;

    /** 关联的客户端（冗余：即使将来清理授权行，也能按客户端追溯它被解除过几次）。 */
    @Column(name = "CLIENT_PK", length = 32)
    private String clientPk;

    /** 动作发生时的客户端显示名（快照）。 */
    @Column(name = "CLIENT_NAME", length = 200)
    private String clientName;

    /** 操作人（{@code T_USER.user_id}）：用户自己解除时是本人，管理员强制解除时是管理员。 */
    @Column(name = "OPERATOR_ID", length = 32)
    private String operatorId;

    /** 操作人当时的角色（快照）。 */
    @Column(name = "OPERATOR_ROLE", length = 64)
    private String operatorRole;

    /** 本次动作**连带吊销的令牌数**（同意时为 0）。 */
    @Column(name = "REVOKED_TOKEN_COUNT")
    private Integer revokedTokenCount;

    /** 来源 IP（反代场景取 {@code X-Forwarded-For} 首个地址）。 */
    @Column(name = "CLIENT_IP", length = 64)
    private String clientIp;

    /** 来源 User-Agent（超长截断到 500）。 */
    @Column(name = "USER_AGENT", length = 500)
    private String userAgent;

    /** 动作时间。 */
    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    protected OAuthConsentLogEntity() {
        // JPA 需要
    }

    public String getConsentLogPk() {
        return consentLogPk;
    }

    public void setConsentLogPk(String consentLogPk) {
        this.consentLogPk = consentLogPk;
    }

    public String getActionType() {
        return actionType;
    }

    public void setActionType(String actionType) {
        this.actionType = actionType;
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

    public String getClientName() {
        return clientName;
    }

    public void setClientName(String clientName) {
        this.clientName = clientName;
    }

    public String getOperatorId() {
        return operatorId;
    }

    public void setOperatorId(String operatorId) {
        this.operatorId = operatorId;
    }

    public String getOperatorRole() {
        return operatorRole;
    }

    public void setOperatorRole(String operatorRole) {
        this.operatorRole = operatorRole;
    }

    public Integer getRevokedTokenCount() {
        return revokedTokenCount;
    }

    public void setRevokedTokenCount(Integer revokedTokenCount) {
        this.revokedTokenCount = revokedTokenCount;
    }

    public String getClientIp() {
        return clientIp;
    }

    public void setClientIp(String clientIp) {
        this.clientIp = clientIp;
    }

    public String getUserAgent() {
        return userAgent;
    }

    public void setUserAgent(String userAgent) {
        this.userAgent = userAgent;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
