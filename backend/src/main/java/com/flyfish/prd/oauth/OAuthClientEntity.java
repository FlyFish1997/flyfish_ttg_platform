package com.flyfish.prd.oauth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * OAuth 客户端台账。对应 {@code T_OAUTH_CLIENT}（批次 90 / D112，契约 §87）。
 *
 * 表结构的唯一真源是 {@code tools/schema/designs/t-oauth-client.json}，
 * 这里只是映射，**绝不靠 JPA 反向改表**（{@code ddl-auto: none}）。
 *
 * ## 它同时是 Spring Authorization Server 的 {@code RegisteredClientRepository} 的数据源
 *
 * 为什么不用官方的 {@code JdbcRegisteredClientRepository}：官方那张
 * {@code oauth2_registered_client} 表装不下本批必须留的两列——
 * {@code status}（禁用要级联解除，是 R4 的落点）与 {@code registered_by}（动态注册要能排查来源，
 * 任务书 §2 明写 {@code registered_by=DYNAMIC}）。所以客户端登记只有这一处真源，
 * {@code OAuthClientRegisteredClientConverter}（见 {@code OAuthPersistenceConfig}）负责
 * 在「台账行 → SAS 的 {@code RegisteredClient}」之间转换。
 *
 * ⚠️ **{@code client_pk} 与 {@code client_id} 是两件事**：前者是程序生成的内部主键，
 * 后者是第三方可见的 OAuth 标识。本系统不把内部主键暴露给第三方（见设计源字段说明）。
 */
@Entity
@Table(name = "T_OAUTH_CLIENT")
public class OAuthClientEntity {

    /** 内部主键：varchar(32)，UUID 去横杠。第三方**看不到**它。 */
    @Id
    @Column(name = "CLIENT_PK", length = 32, nullable = false)
    private String clientPk;

    /** OAuth 客户端标识（第三方可见）。动态注册时由服务端生成，全局唯一。 */
    @Column(name = "CLIENT_ID", length = 128)
    private String clientId;

    /** 显示名：用户在「我的授权」页看到它。为空时展示 {@link #clientId}。 */
    @Column(name = "CLIENT_NAME", length = 200)
    private String clientName;

    /**
     * 客户端密钥的**加密串**。公开客户端（PKCE）为 {@code NULL}。
     *
     * 本批只做 public client（MCP 规范 MUST 要求 PKCE，而 PKCE 客户端本来就不该有密钥），
     * 所以这一列**一直写 null**；留着它是因为「管理员手工登记的机密客户端」将来要用，
     * 而加列比留列贵。
     */
    @Column(name = "CLIENT_SECRET_HASH", length = 100)
    private String clientSecretHash;

    /** 回调地址清单（JSON 数组文本）。授权时必须**精确匹配**其中之一。 */
    @Column(name = "REDIRECT_URIS", length = 2000)
    private String redirectUris;

    /** 允许的授权类型（JSON 数组文本，如 {@code ["authorization_code","refresh_token"]}）。 */
    @Column(name = "GRANT_TYPES", length = 200)
    private String grantTypes;

    /** 该客户端可申请的权限范围（空格分隔）。本系统目前只有 {@code mcp} 一个。 */
    @Column(name = "SCOPES", length = 200)
    private String scopes;

    /** 状态：{@code ENABLED} / {@code DISABLED}（字典 {@code OAUTH_CLIENT_STATUS}）。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    /** 登记来源：{@code DYNAMIC} / {@code MANUAL}（字典 {@code OAUTH_CLIENT_SOURCE}）。 */
    @Column(name = "REGISTERED_BY", length = 64)
    private String registeredBy;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected OAuthClientEntity() {
        // JPA 需要
    }

    public String getClientPk() {
        return clientPk;
    }

    public void setClientPk(String clientPk) {
        this.clientPk = clientPk;
    }

    public String getClientId() {
        return clientId;
    }

    public void setClientId(String clientId) {
        this.clientId = clientId;
    }

    public String getClientName() {
        return clientName;
    }

    public void setClientName(String clientName) {
        this.clientName = clientName;
    }

    public String getClientSecretHash() {
        return clientSecretHash;
    }

    public void setClientSecretHash(String clientSecretHash) {
        this.clientSecretHash = clientSecretHash;
    }

    public String getRedirectUris() {
        return redirectUris;
    }

    public void setRedirectUris(String redirectUris) {
        this.redirectUris = redirectUris;
    }

    public String getGrantTypes() {
        return grantTypes;
    }

    public void setGrantTypes(String grantTypes) {
        this.grantTypes = grantTypes;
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

    public String getRegisteredBy() {
        return registeredBy;
    }

    public void setRegisteredBy(String registeredBy) {
        this.registeredBy = registeredBy;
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

    /** 是否启用。**null 按禁用读**——状态不明的客户端不该被放进来。 */
    public boolean isEnabled() {
        return OAuthStatuses.CLIENT_ENABLED.equals(status);
    }
}
