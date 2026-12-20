package com.flyfish.prd.ai;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/** AI 行动调用留痕仓库（每次 HTTP 请求尝试一行）。 */
public interface AiActionCallRepository extends JpaRepository<AiActionCallEntity, String> {

    List<AiActionCallEntity> findByCampaignIdOrderByCreatedAtAsc(String campaignId);

    List<AiActionCallEntity> findByRequestIdOrderByCreatedAtAsc(String requestId);

    List<AiActionCallEntity> findByCampaignIdAndCampaignCharacterIdAndRoundNoOrderByStepNoAscAttemptNoAsc(
            String campaignId, String campaignCharacterId, Integer roundNo);
}
