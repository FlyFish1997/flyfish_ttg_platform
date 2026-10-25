package com.flyfish.prd.ai;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/** AI 审核策略规则仓库（唯一键 {@code (campaign_id, scope_type, scope_value)}）。 */
public interface AiReviewRuleRepository extends JpaRepository<AiReviewRuleEntity, String> {

    List<AiReviewRuleEntity> findByCampaignIdOrderByCreatedAtAsc(String campaignId);

    Optional<AiReviewRuleEntity> findByCampaignIdAndScopeTypeAndScopeValue(
            String campaignId, String scopeType, String scopeValue);

    void deleteByCampaignId(String campaignId);
}
