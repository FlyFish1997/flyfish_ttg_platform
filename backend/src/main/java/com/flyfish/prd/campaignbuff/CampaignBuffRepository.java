package com.flyfish.prd.campaignbuff;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 战役增减益实例仓储（{@code T_CAMPAIGN_BUFF}）。
 *
 * 查询口径都带 `campaign_id`：业务规则 §28 R7 明写「管理器只按战役操作，**不跨战役**」，
 * 所以这里**没有**「按 buff_id 取全部战役行」之类的查询——那正是会把隔离打破的口子。
 */
public interface CampaignBuffRepository extends JpaRepository<CampaignBuffEntity, String> {

    /** 本战役全部实例行（列表端点用；排序由服务层做，见 {@code CampaignBuffService#list}）。 */
    List<CampaignBuffEntity> findByCampaignId(String campaignId);

    /** 本战役某一类目标的实例行（`?targetType=MAP_CELL` 过滤用）。 */
    List<CampaignBuffEntity> findByCampaignIdAndTargetType(String campaignId, String targetType);

    /** 「同一目标同一增减益恒一份」的判据（唯一键 {@code uq_t_campaign_buff} 的服务层查法）。 */
    Optional<CampaignBuffEntity> findByCampaignIdAndTargetTypeAndTargetIdAndBuffId(
            String campaignId, String targetType, String targetId, String buffId);

    /** 物化幂等判据：这一章已物化过哪些「目标 × 增减益」（一次取回，避免逐行查）。 */
    List<CampaignBuffEntity> findByCampaignIdAndTargetTypeAndTargetIdIn(
            String campaignId, String targetType, Collection<String> targetIds);

    /**
     * **删掉某战役某目标身上的全部实例行**（业务规则 §32 R2 / 契约 §75.4 第 1 条：
     * 生效生命值归 0 时把该角色的增减益全部删除）。
     *
     * 三个条件缺一不可，它们正是「只删该删的」的判据：
     * - `campaign_id`：增减益按战役隔离（§28 R7），不能顺手删另一个战役同名角色的行；
     * - `target_type`：调用方目前只传 `CHARACTER`——格子级实例行（`MAP_CELL`）不是
     *   「角色身上的增减益」，归 0 不该动它们（§32 R2）；
     * - `target_id`：`CHARACTER` 时它是 `campaign_character_id`（不是 `character_id`，
     *   同角色在别的战役里是另一行）。
     *
     * 派生删除**必须**显式标 `@Modifying`：不标的话 Spring Data 会把它当查询、静默不删
     * （与 `MapCellBuffRepository#deleteByMapCellIdAndBuffId` 同一条纪律）。
     * `flushAutomatically = true` 是因为「把生命打到 0 的那一条」正是在**同一事务里刚被
     * `saveAndFlush` 插进去/刷新过**的行：先落库、再按结算后的生命判定、再删。
     *
     * @return 实际删除的行数
     */
    @Modifying(flushAutomatically = true)
    @Query("delete from CampaignBuffEntity b where b.campaignId = :campaignId"
            + " and b.targetType = :targetType and b.targetId = :targetId")
    int deleteByCampaignIdAndTargetTypeAndTargetId(@Param("campaignId") String campaignId,
                                                   @Param("targetType") String targetType,
                                                   @Param("targetId") String targetId);
}
