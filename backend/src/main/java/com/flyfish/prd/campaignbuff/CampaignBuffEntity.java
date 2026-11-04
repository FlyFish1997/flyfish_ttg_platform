package com.flyfish.prd.campaignbuff;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 战役增减益实例。对应 {@code T_CAMPAIGN_BUFF}（批次 71 / 契约 §70.2 / 业务规则 §28 R1）。
 *
 * ## 一行 = 「某个战役里，某个目标身上还有某个增减益，还剩几回合」
 *
 * - {@link #targetType} 决定 {@link #targetId} 指向地图格还是战役角色卡
 *   （字典 {@code CAMPAIGN_BUFF_TARGET}，见 {@link CampaignBuffTypes}）；
 * - 唯一键 `uq_t_campaign_buff (campaign_id, target_type, target_id, buff_id)` 是
 *   「同一目标同一增减益恒一份」的落点（业务规则 §28 R4）——重复施加走**刷新**而不是新插一行；
 * - **本行只存 `buff_id` 与剩余回合**，不存效果数值：效果在**读取时**按定义展开
 *   （契约 §70.7 第 3 条）。这样改了定义的效果，未到期的实例立刻跟着变，符合「只向前生效」。
 *
 * ## 唯一的「到期物理删除」表
 *
 * `T_BATTLE_BUFF` / `T_CHARACTER_STATE` 到期是「行保留、`remaining_rounds = 0`」，
 * 本表按用户口径（「持续回合为 0 则删除」）**删除行**——这是**刻意的例外**，
 * 理由写在业务规则 §28 R6：战役增减益是短期状态而不是历史记录。代价是没有痕迹（§70.13 第 1 条）。
 *
 * `reserve_1/2/3` 刻意不映射（与 {@code ItemEntity} / {@code TalentEntity} 同一条纪律）。
 */
@Entity
@Table(name = "T_CAMPAIGN_BUFF")
public class CampaignBuffEntity {

    @Id
    @Column(name = "CAMPAIGN_BUFF_ID", length = 32, nullable = false)
    private String campaignBuffId;

    /** 所属战役。增减益实例**按战役隔离**：同一个增减益在两个战役里是两行、各自计回合。 */
    @Column(name = "CAMPAIGN_ID", length = 32)
    private String campaignId;

    /** 取字典 {@code CAMPAIGN_BUFF_TARGET}：{@code MAP_CELL} / {@code CHARACTER}。 */
    @Column(name = "TARGET_TYPE", length = 64)
    private String targetType;

    /** 按 {@link #targetType} 指向 {@code T_MAP_CELL.map_cell_id} 或 {@code T_CAMPAIGN_CHARACTER.campaign_character_id}。 */
    @Column(name = "TARGET_ID", length = 32)
    private String targetId;

    /** 增减益定义（{@code T_BUFF.buff_id}）。实例不知道自己是「从哪份模板物化来的」（业务规则 §28 R1）。 */
    @Column(name = "BUFF_ID", length = 32)
    private String buffId;

    /** 剩余回合：每个战役回合 −1，**为 0 即物理删除本行**（{@link MapCellBuffManager#tickCampaignRound}）。 */
    @Column(name = "REMAINING_ROUNDS")
    private Integer remainingRounds;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected CampaignBuffEntity() {
    }

    /**
     * 新建一行：主键与审计时间由服务层给（本表的行只由物化与施加两条路产生，
     * 两者都在本包内：{@link MapCellBuffManager} / {@link CampaignBuffService}）。
     */
    static CampaignBuffEntity create(String campaignBuffId, String campaignId, String targetType,
                                     String targetId, String buffId, int remainingRounds,
                                     LocalDateTime now) {
        CampaignBuffEntity row = new CampaignBuffEntity();
        row.campaignBuffId = campaignBuffId;
        row.campaignId = campaignId;
        row.targetType = targetType;
        row.targetId = targetId;
        row.buffId = buffId;
        row.remainingRounds = remainingRounds;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public String getCampaignBuffId() {
        return campaignBuffId;
    }

    public String getCampaignId() {
        return campaignId;
    }

    public String getTargetType() {
        return targetType;
    }

    public String getTargetId() {
        return targetId;
    }

    public String getBuffId() {
        return buffId;
    }

    public Integer getRemainingRounds() {
        return remainingRounds;
    }

    /** 刷新剩余回合（重复施加 / 重复物化都走这里，不新增行）。 */
    public void setRemainingRounds(Integer remainingRounds) {
        this.remainingRounds = remainingRounds;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
