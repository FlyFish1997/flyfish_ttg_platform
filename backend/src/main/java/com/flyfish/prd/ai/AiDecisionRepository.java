package com.flyfish.prd.ai;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** AI 决策记录仓库（一次尝试一行；归组键 {@code (request_id, attempt_no)}）。 */
public interface AiDecisionRepository extends JpaRepository<AiDecisionEntity, String> {

    List<AiDecisionEntity> findByCampaignIdAndStatusOrderByCreatedAtAsc(String campaignId, String status);

    List<AiDecisionEntity> findByCampaignIdAndStatusOrderByCreatedAtDesc(String campaignId, String status);

    List<AiDecisionEntity> findByCampaignIdAndCharacterIdAndStatusOrderByCreatedAtAsc(
            String campaignId, String characterId, String status);

    List<AiDecisionEntity> findByCampaignIdOrderByCreatedAtDesc(String campaignId);

    List<AiDecisionEntity> findByRequestIdOrderByAttemptNoAsc(String requestId);

    Optional<AiDecisionEntity> findByRequestIdAndAttemptNo(String requestId, Integer attemptNo);

    List<AiDecisionEntity> findByCampaignIdAndStatusAndReviewDeadlineAtBefore(
            String campaignId, String status, LocalDateTime deadline);

    List<AiDecisionEntity> findByCampaignIdAndStatusInOrderByCreatedAtDesc(
            String campaignId, java.util.Collection<String> statuses);
}
