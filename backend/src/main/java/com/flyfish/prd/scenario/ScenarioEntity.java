package com.flyfish.prd.scenario;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 剧本。对应 {@code T_SCENARIO}——**内容**，与「战役」（使用）是两件事。
 *
 * 真源是 {@code tools/schema/designs/t-scenario.json}，这里只映射，不靠 JPA 反改表。
 */
@Entity
@Table(name = "T_SCENARIO")
public class ScenarioEntity {

    @Id
    @Column(name = "SCENARIO_ID", length = 32, nullable = false)
    private String scenarioId;

    @Column(name = "SCENARIO_NAME", length = 200, nullable = false)
    private String scenarioName;

    @Column(name = "SCENARIO_SUMMARY", length = 1000)
    private String scenarioSummary;

    /**
     * 挂载的世界观（批次 35 / D31，契约 §42.2 / §42.4.2）：可空；存 `T_WORLDVIEW.worldview_id`。
     *
     * **首次发布后锁死**：一旦存在世界观快照，换挂 / 解挂一律 `40940`，回退草稿也不解冻。
     */
    @Column(name = "WORLDVIEW_ID", length = 32)
    private String worldviewId;

    /** 创建人。**只能由服务端按当前登录用户填**，绝不从请求体里收。 */
    @Column(name = "CREATOR_ID", length = 32, nullable = false)
    private String creatorId;

    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected ScenarioEntity() {
    }

    public String getScenarioId() {
        return scenarioId;
    }

    public void setScenarioId(String scenarioId) {
        this.scenarioId = scenarioId;
    }

    public String getScenarioName() {
        return scenarioName;
    }

    public void setScenarioName(String scenarioName) {
        this.scenarioName = scenarioName;
    }

    public String getScenarioSummary() {
        return scenarioSummary;
    }

    public void setScenarioSummary(String scenarioSummary) {
        this.scenarioSummary = scenarioSummary;
    }

    public String getWorldviewId() {
        return worldviewId;
    }

    public void setWorldviewId(String worldviewId) {
        this.worldviewId = worldviewId;
    }

    public String getCreatorId() {
        return creatorId;
    }

    public void setCreatorId(String creatorId) {
        this.creatorId = creatorId;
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
}
