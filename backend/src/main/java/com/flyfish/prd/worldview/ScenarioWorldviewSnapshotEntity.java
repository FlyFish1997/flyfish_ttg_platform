package com.flyfish.prd.worldview;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 剧本世界观快照。对应 {@code T_SCENARIO_WORLDVIEW_SNAPSHOT}（批次 35 / D31，契约 §42.2）。
 *
 * **一个剧本最多一份**（唯一约束 `uq_t_scenario_worldview_snapshot`）：只在剧本首次发布时抄一份，
 * 之后世界观怎么改都不影响已发布剧本；快照行不可改、永不更新（{@code unarchive} 不重拍）。
 * 它同时是「世界观是否冻结」的**唯一判据**（存在即冻结，不看剧本当前状态）。
 */
@Entity
@Table(name = "T_SCENARIO_WORLDVIEW_SNAPSHOT")
public class ScenarioWorldviewSnapshotEntity {

    @Id
    @Column(name = "SNAPSHOT_ID", length = 32, nullable = false)
    private String snapshotId;

    /** 所属剧本。**唯一**——一个剧本只有一份快照。 */
    @Column(name = "SCENARIO_ID", length = 32, nullable = false)
    private String scenarioId;

    /** 快照来源世界观。 */
    @Column(name = "WORLDVIEW_ID", length = 32, nullable = false)
    private String worldviewId;

    @Column(name = "WORLDVIEW_TITLE", length = WorldviewEntity.MAX_TITLE_LENGTH)
    private String worldviewTitle;

    @Column(name = "WORLDVIEW_CONTENT", length = WorldviewEntity.MAX_CONTENT_LENGTH)
    private String worldviewContent;

    /** 快照时的世界观创建者（转让后也不变——它记录的是那一刻的事实）。 */
    @Column(name = "CREATOR_ID", length = 32)
    private String creatorId;

    /** 快照时的**版本时间** = 快照那一刻世界观的 {@code updated_at}。 */
    @Column(name = "WORLDVIEW_UPDATED_AT")
    private LocalDateTime worldviewUpdatedAt;

    /** 创建时间 = 剧本发布时刻。 */
    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected ScenarioWorldviewSnapshotEntity() {
    }

    public String getSnapshotId() {
        return snapshotId;
    }

    public void setSnapshotId(String snapshotId) {
        this.snapshotId = snapshotId;
    }

    public String getScenarioId() {
        return scenarioId;
    }

    public void setScenarioId(String scenarioId) {
        this.scenarioId = scenarioId;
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

    public LocalDateTime getWorldviewUpdatedAt() {
        return worldviewUpdatedAt;
    }

    public void setWorldviewUpdatedAt(LocalDateTime worldviewUpdatedAt) {
        this.worldviewUpdatedAt = worldviewUpdatedAt;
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
