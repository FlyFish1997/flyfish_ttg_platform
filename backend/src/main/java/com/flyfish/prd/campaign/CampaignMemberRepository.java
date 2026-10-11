package com.flyfish.prd.campaign;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 战役成员仓储。
 *
 * `(campaign_id, user_id)` 上有唯一约束，所以「拉人」必须先按这两个字段找行：
 * 找到 `LEFT` 的要**复用那一行**改回在团，不能插新行。
 */
public interface CampaignMemberRepository extends JpaRepository<CampaignMemberEntity, String> {

    List<CampaignMemberEntity> findByCampaignIdOrderByCreatedAtAsc(String campaignId);

    List<CampaignMemberEntity> findByCampaignIdAndStatusOrderByCreatedAtAsc(String campaignId, String status);

    Optional<CampaignMemberEntity> findByCampaignIdAndUserId(String campaignId, String userId);

    /** 我参加的战役：只认在团（{@link MemberStatuses#ACTIVE}）。 */
    List<CampaignMemberEntity> findByUserIdAndStatusOrderByCreatedAtDesc(String userId, String status);

    /** 我参与过的战役（任何状态，含已退团）——历史对局与出勤查询的入口。 */
    List<CampaignMemberEntity> findByUserIdOrderByCreatedAtDesc(String userId);

    /** 成员行是否存在（任何状态）：读取可见性与"参与过"判定的最小查询。 */
    boolean existsByCampaignIdAndUserId(String campaignId, String userId);

    long countByCampaignIdAndStatus(String campaignId, String status);

    List<CampaignMemberEntity> findByCampaignIdIn(Collection<String> campaignIds);
}
