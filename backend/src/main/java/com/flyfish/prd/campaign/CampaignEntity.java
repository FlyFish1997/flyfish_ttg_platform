package com.flyfish.prd.campaign;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 战役。对应 {@code T_CAMPAIGN}——**必须挂在店家名下**（`shop_id` = 开团的店家），
 * 并且选定一个剧本（见 {@link CampaignService#create} 的书架校验）。
 *
 * 表设计里刻意**没有进度字段**：战役进度从**最新一场已结束场次**的
 * `progress_chapter_id` 推导（`T_SESSION` 才是唯一真源）。多一份进度副本迟早会打架。
 *
 * `player_limit` 是**计划**人数上限，不是硬约束——"满了还能不能拉人"没有口径
 * （Q-17 只管加入流程），所以本模块**不拿它拦人**，只存与展示。
 */
@Entity
@Table(name = "T_CAMPAIGN")
public class CampaignEntity {

    @Id
    @Column(name = "CAMPAIGN_ID", length = 32, nullable = false)
    private String campaignId;

    @Column(name = "CAMPAIGN_NAME", length = 200, nullable = false)
    private String campaignName;

    @Column(name = "SHOP_ID", length = 32, nullable = false)
    private String shopId;

    @Column(name = "SCENARIO_ID", length = 32, nullable = false)
    private String scenarioId;

    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    @Column(name = "START_DATE")
    private LocalDate startDate;

    /** 结团日期：未结团留空（结束 / 取消战役时才写）。 */
    @Column(name = "END_DATE")
    private LocalDate endDate;

    @Column(name = "PLAYER_LIMIT")
    private Integer playerLimit;

    @Column(name = "SUMMARY", length = 1000)
    private String summary;

    /**
     * 当前回合序号（批次 52 / 契约 §57.2）：**战役层回合号**，从 1 起。
     * 无论有没有进行中的战斗，战役都照样轮流、照样结束回合——这是回合号的唯一真源。
     * 建战役时置 1；`BattleService.advanceRound` 推进它。
     */
    @Column(name = "ROUND_NO")
    private Integer roundNo;

    /**
     * 战役层掷骰种子（批次 52 / 契约 §57.2）：建战役时生成。
     * 无战斗时的攻击用它掷骰；有进行中战斗的攻击仍用 `T_BATTLE.random_seed`。
     */
    @Column(name = "RANDOM_SEED")
    private Integer randomSeed;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected CampaignEntity() {
    }

    public String getCampaignId() {
        return campaignId;
    }

    public void setCampaignId(String campaignId) {
        this.campaignId = campaignId;
    }

    public String getCampaignName() {
        return campaignName;
    }

    public void setCampaignName(String campaignName) {
        this.campaignName = campaignName;
    }

    public String getShopId() {
        return shopId;
    }

    public void setShopId(String shopId) {
        this.shopId = shopId;
    }

    public String getScenarioId() {
        return scenarioId;
    }

    public void setScenarioId(String scenarioId) {
        this.scenarioId = scenarioId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public LocalDate getStartDate() {
        return startDate;
    }

    public void setStartDate(LocalDate startDate) {
        this.startDate = startDate;
    }

    public LocalDate getEndDate() {
        return endDate;
    }

    public void setEndDate(LocalDate endDate) {
        this.endDate = endDate;
    }

    public Integer getPlayerLimit() {
        return playerLimit;
    }

    public void setPlayerLimit(Integer playerLimit) {
        this.playerLimit = playerLimit;
    }

    public String getSummary() {
        return summary;
    }

    public void setSummary(String summary) {
        this.summary = summary;
    }

    public Integer getRoundNo() {
        return roundNo;
    }

    public void setRoundNo(Integer roundNo) {
        this.roundNo = roundNo;
    }

    public Integer getRandomSeed() {
        return randomSeed;
    }

    public void setRandomSeed(Integer randomSeed) {
        this.randomSeed = randomSeed;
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
