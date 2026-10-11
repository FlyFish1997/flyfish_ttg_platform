package com.flyfish.prd.campaign;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 场次仓储。
 *
 * `session_no` 的分配靠 {@link #findFirstByCampaignIdOrderBySessionNoDesc}：
 * 取该战役已有的最大序号再 +1。唯一约束 `(campaign_id, session_no)` 是并发下的最终防线
 * （与"章节序号在同一剧本内唯一"是同一种处理）。
 */
public interface SessionRepository extends JpaRepository<SessionEntity, String> {

    List<SessionEntity> findByCampaignIdOrderBySessionNoAsc(String campaignId);

    Optional<SessionEntity> findFirstByCampaignIdOrderBySessionNoDesc(String campaignId);

    List<SessionEntity> findByCampaignIdInOrderBySessionNoAsc(Collection<String> campaignIds);

    long countByCampaignId(String campaignId);
}
