package com.flyfish.prd.worldview;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 世界观。对应 {@code T_WORLDVIEW}（D31，契约 §42.2）。
 *
 * 店家自建、**纯文本**（允许 Markdown，但不做渲染）、**可停用、不物理删**（约定 2）。
 * 一个世界观可以被多个剧本挂载；剧本首次发布时抄一份快照（{@link ScenarioWorldviewSnapshotEntity}），
 * 之后这里的内容怎么改都不影响已发布剧本。
 *
 * 真源是 {@code tools/schema/designs/t-worldview.json}，这里只映射，不靠 JPA 反改表。
 */
@Entity
@Table(name = "T_WORLDVIEW")
public class WorldviewEntity {

    /** 正文上限与 {@code T_WORLDVIEW.worldview_content} 的列宽一致（契约 §42.2）。 */
    public static final int MAX_CONTENT_LENGTH = 20000;

    /** 标题上限与 {@code T_WORLDVIEW.worldview_title} 的列宽一致（契约 §42.2）。 */
    public static final int MAX_TITLE_LENGTH = 200;

    @Id
    @Column(name = "WORLDVIEW_ID", length = 32, nullable = false)
    private String worldviewId;

    @Column(name = "WORLDVIEW_TITLE", length = MAX_TITLE_LENGTH, nullable = false)
    private String worldviewTitle;

    /** 正文：可空；空串按空存（契约 §42.4.1）。纯文本，允许 Markdown，不渲染 HTML。 */
    @Column(name = "WORLDVIEW_CONTENT", length = MAX_CONTENT_LENGTH)
    private String worldviewContent;

    /** 创建者。**由服务端按当前登录用户填**；转让后改这一列（§42.4.7）。 */
    @Column(name = "CREATOR_ID", length = 32, nullable = false)
    private String creatorId;

    /**
     * 封面图片地址（契约 §3.1）：**可空**，存的是**用户填了什么**，不是生效值。
     *
     * 为空 = 用默认封面。补默认图地址是**读侧**的事（{@code DefaultAssets.worldviewCoverUrl}），
     * 不写进这一列——否则以后换默认封面，历史世界观不会跟着变（契约 §4.3 同一条道理）。
     */
    @Column(name = "COVER_URL", length = 500)
    private String coverUrl;

    /** 状态：{@link WorldviewStatuses#WORLDVIEW_ENABLED} / {@link WorldviewStatuses#WORLDVIEW_DISABLED}。 */
    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    /** 最后修改时间——同时是快照里的「版本时间」（§42.4.3）。 */
    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    /**
     * AI 中心返回的世界观 ID（同步成功后保存；为空 = 尚未同步或尚未关联）。
     * 同步失败时不得改动这一列；PRD 自己的主键仍是 {@link #worldviewId}。
     */
    @Column(name = "AI_CENTER_WORLDVIEW_ID", length = 32)
    private String aiCenterWorldviewId;

    protected WorldviewEntity() {
    }

    public String getWorldviewId() {
        return worldviewId;
    }

    public void setWorldviewId(String worldviewId) {
        this.worldviewId = worldviewId;
    }

    public String getWorldviewTitle() {
        return worldviewTitle;
    }

    public void setWorldviewTitle(String worldviewTitle) {
        this.worldviewTitle = worldviewTitle;
    }

    public String getWorldviewContent() {
        return worldviewContent;
    }

    public void setWorldviewContent(String worldviewContent) {
        this.worldviewContent = worldviewContent;
    }

    public String getCreatorId() {
        return creatorId;
    }

    public void setCreatorId(String creatorId) {
        this.creatorId = creatorId;
    }

    public String getCoverUrl() {
        return coverUrl;
    }

    public void setCoverUrl(String coverUrl) {
        this.coverUrl = coverUrl;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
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

    public String getAiCenterWorldviewId() {
        return aiCenterWorldviewId;
    }

    public void setAiCenterWorldviewId(String aiCenterWorldviewId) {
        this.aiCenterWorldviewId = aiCenterWorldviewId;
    }
}
