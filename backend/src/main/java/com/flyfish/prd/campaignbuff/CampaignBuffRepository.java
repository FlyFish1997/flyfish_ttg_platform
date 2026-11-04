package com.flyfish.prd.campaignbuff;

import org.springframework.data.jpa.repository.JpaRepository;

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
}
