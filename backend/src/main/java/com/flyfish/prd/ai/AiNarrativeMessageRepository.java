package com.flyfish.prd.ai;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/** AI 叙事消息仓库。 */
public interface AiNarrativeMessageRepository extends JpaRepository<AiNarrativeMessageEntity, String> {

    List<AiNarrativeMessageEntity> findByCampaignIdAndStatusOrderByCreatedAtAsc(String campaignId, String status);

    List<AiNarrativeMessageEntity> findByCampaignIdOrderByCreatedAtAsc(String campaignId);

    Optional<AiNarrativeMessageEntity> findByDecisionId(String decisionId);
}
