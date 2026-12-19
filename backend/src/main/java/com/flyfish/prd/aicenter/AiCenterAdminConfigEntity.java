package com.flyfish.prd.aicenter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 平台级 AI 中心接入配置（{@code T_AI_CENTER_ADMIN_CONFIG}，全平台固定单行，主键 {@code PLATFORM}）。
 *
 * <p>鉴权 Token 只以 AES-256-GCM 密文形式落在 {@code AUTH_TOKEN_CIPHER}；实体和接口都不保存、
 * 不返回明文或密文。任一管理员保存都更新同一行，所有管理员与店家同步共用。
 */
@Entity
@Table(name = "T_AI_CENTER_ADMIN_CONFIG")
public class AiCenterAdminConfigEntity {

    @Id
    @Column(name = "ADMIN_ID", length = 32, nullable = false)
    private String adminId;

    @Column(name = "BASE_URL", length = 500)
    private String baseUrl;

    @Column(name = "AI_CENTER_USER_ID", length = 128)
    private String aiCenterUserId;

    @Column(name = "AUTH_TOKEN_CIPHER", length = 4000)
    private String authTokenCipher;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected AiCenterAdminConfigEntity() {
    }

    public AiCenterAdminConfigEntity(String adminId) {
        this.adminId = adminId;
    }

    public String getAdminId() {
        return adminId;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getAiCenterUserId() {
        return aiCenterUserId;
    }

    public void setAiCenterUserId(String aiCenterUserId) {
        this.aiCenterUserId = aiCenterUserId;
    }

    public String getAuthTokenCipher() {
        return authTokenCipher;
    }

    public void setAuthTokenCipher(String authTokenCipher) {
        this.authTokenCipher = authTokenCipher;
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
}
