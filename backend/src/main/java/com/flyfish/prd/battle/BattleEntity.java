package com.flyfish.prd.battle;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 一场战斗。对应 {@code T_BATTLE}（设计源 {@code tools/schema/designs/t-battle.json}）。
 *
 * 真源是设计源 → `schema.sql`，这里只映射，**不靠 JPA 反改表**（`ddl-auto: none`）。
 *
 * 两个关键取舍（决策 33）：
 * - **`random_seed` 存在战斗上**：服务端掷骰的可复现来源，一场战斗一个值；
 *   骰值同时写进 `T_BATTLE_ACTION.hit_roll`，所以重放「既能重算也能对账」；
 * - **先手不在这里**——它记在参战者的 `initiative_order` 上。
 */
@Entity
@Table(name = "T_BATTLE")
public class BattleEntity {

    @Id
    @Column(name = "BATTLE_ID", length = 32, nullable = false)
    private String battleId;

    /** 所属战役（存 `T_CAMPAIGN.campaign_id`）。 */
    @Column(name = "CAMPAIGN_ID", length = 32)
    private String campaignId;

    /** 战斗发生的地图（存 `T_MAP.map_id`）——战斗中的移动都在这张图上结算。 */
    @Column(name = "MAP_ID", length = 32)
    private String mapId;

    /** 取字典 {@code BATTLE_STATUS}：{@code ONGOING} / {@code FINISHED}。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    /**
     * 战斗结果（批次 31 / D42，契约 §38.2）：取字典 {@code BATTLE_RESULT} 四值
     * （{@code NPC_WIN} / {@code PLAYER_WIN} / {@code DRAW} / {@code ABORTED}）。
     *
     * **进行中为 {@code null}**；自动判定与店家手动 `finish` 共用这一列。
     */
    @Column(name = "RESULT", length = 64)
    private String result;

    /** 当前回合序号，**从 1 起**。 */
    @Column(name = "ROUND_NO")
    private Integer roundNo;

    /** 本场战斗的随机种子：注入的或服务端生成的，**两种都落库**。 */
    @Column(name = "RANDOM_SEED")
    private Integer randomSeed;

    @Column(name = "STARTED_AT")
    private LocalDateTime startedAt;

    @Column(name = "ENDED_AT")
    private LocalDateTime endedAt;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected BattleEntity() {
    }

    public String getBattleId() {
        return battleId;
    }

    public void setBattleId(String battleId) {
        this.battleId = battleId;
    }

    public String getCampaignId() {
        return campaignId;
    }

    public void setCampaignId(String campaignId) {
        this.campaignId = campaignId;
    }

    public String getMapId() {
        return mapId;
    }

    public void setMapId(String mapId) {
        this.mapId = mapId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getResult() {
        return result;
    }

    public void setResult(String result) {
        this.result = result;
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

    public LocalDateTime getStartedAt() {
        return startedAt;
    }

    public void setStartedAt(LocalDateTime startedAt) {
        this.startedAt = startedAt;
    }

    public LocalDateTime getEndedAt() {
        return endedAt;
    }

    public void setEndedAt(LocalDateTime endedAt) {
        this.endedAt = endedAt;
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
