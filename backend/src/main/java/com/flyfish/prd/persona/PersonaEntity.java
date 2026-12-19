package com.flyfish.prd.persona;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 人格（{@code T_PERSONA}，内容创作模块的本地人格配置）。
 *
 * <p>与 {@code T_CHARACTER.persona_id}（外部 AI 中心人格 ID 字符串）是两件事，互不覆盖、互不约束。
 * 删除是状态（{@code DELETED}）不是删行，遵循表设计约定 2。
 */
@Entity
@Table(name = "T_PERSONA")
public class PersonaEntity {

    public static final int MAX_NAME_LENGTH = 200;
    public static final int MAX_TITLE_LENGTH = 200;
    public static final int MAX_DESCRIPTION_LENGTH = 4000;
    public static final int MAX_SYSTEM_PROMPT_LENGTH = 20000;
    public static final int MAX_TAGS_LENGTH = 1000;

    @Id
    @Column(name = "PERSONA_ID", length = 32, nullable = false)
    private String personaId;

    @Column(name = "PERSONA_NAME", length = MAX_NAME_LENGTH, nullable = false)
    private String personaName;

    @Column(name = "TITLE", length = MAX_TITLE_LENGTH)
    private String title;

    @Column(name = "DESCRIPTION", length = MAX_DESCRIPTION_LENGTH)
    private String description;

    @Column(name = "SYSTEM_PROMPT", length = MAX_SYSTEM_PROMPT_LENGTH)
    private String systemPrompt;

    /** 标签：英文逗号分隔的单个字符串（可空）。 */
    @Column(name = "TAGS", length = MAX_TAGS_LENGTH)
    private String tags;

    /** 所属 PRD 世界观（T_WORLDVIEW.worldview_id；应用层必填并校验可见性）。 */
    @Column(name = "WORLDVIEW_ID", length = 32)
    private String worldviewId;

    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    /** AI 中心返回的人格 ID（同步成功后保存；可空，失败不改动）。 */
    @Column(name = "AI_CENTER_PERSONA_ID", length = 32)
    private String aiCenterPersonaId;

    @Column(name = "CREATOR_ID", length = 32, nullable = false)
    private String creatorId;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected PersonaEntity() {
    }

    public String getPersonaId() {
        return personaId;
    }

    public void setPersonaId(String personaId) {
        this.personaId = personaId;
    }

    public String getPersonaName() {
        return personaName;
    }

    public void setPersonaName(String personaName) {
        this.personaName = personaName;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getSystemPrompt() {
        return systemPrompt;
    }

    public void setSystemPrompt(String systemPrompt) {
        this.systemPrompt = systemPrompt;
    }

    public String getTags() {
        return tags;
    }

    public void setTags(String tags) {
        this.tags = tags;
    }

    public String getWorldviewId() {
        return worldviewId;
    }

    public void setWorldviewId(String worldviewId) {
        this.worldviewId = worldviewId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getAiCenterPersonaId() {
        return aiCenterPersonaId;
    }

    public void setAiCenterPersonaId(String aiCenterPersonaId) {
        this.aiCenterPersonaId = aiCenterPersonaId;
    }

    public String getCreatorId() {
        return creatorId;
    }

    public void setCreatorId(String creatorId) {
        this.creatorId = creatorId;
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
