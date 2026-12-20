package com.flyfish.prd.persona;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 人格（{@code T_PERSONA}，内容创作模块的本地人格配置）。
 *
 * <p>{@code T_CHARACTER.persona_id} 现在绑定到本表的本地 {@code persona_id}；发往 AI 中心时使用同步返回的
 * {@code ai_center_persona_id}。两列各司其职：本地引用只在本项目内有效，外部 ID 只由同步写入。
 * 删除是状态（{@code DELETED}）不是删行，遵循表设计约定 2。
 */
@Entity
@Table(name = "T_PERSONA")
public class PersonaEntity {

    public static final int MAX_NAME_LENGTH = 200;
    public static final int MAX_TITLE_LENGTH = 200;
    public static final int MAX_DESCRIPTION_LENGTH = 4000;
    public static final int MAX_TAGS_LENGTH = 1000;

    @Id
    @Column(name = "PERSONA_ID", length = 32, nullable = false)
    private String personaId;

    @Column(name = "PERSONA_NAME", length = MAX_NAME_LENGTH, nullable = false)
    private String personaName;

    @Column(name = "TITLE", length = MAX_TITLE_LENGTH)
    private String title;

    /** 人格介绍：只保留这一份人格内容；同步到 AI 中心与后续送给模型都使用它（≤4000 字）。 */
    @Column(name = "DESCRIPTION", length = MAX_DESCRIPTION_LENGTH)
    private String description;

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
