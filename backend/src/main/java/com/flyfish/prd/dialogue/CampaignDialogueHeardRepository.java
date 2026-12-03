package com.flyfish.prd.dialogue;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

/**
 * 对话收听明细仓储（{@code T_CAMPAIGN_DIALOGUE_HEARD}）。
 *
 * <p>两个查法对应两种问法：「这一句被谁听见了」（按 {@code dialogueId}）与
 * 「本批次这些句子分别被谁听见了」（按 {@code dialogueId} 集合，列表端点批量装配用——
 * 不做 N+1）。
 */
public interface CampaignDialogueHeardRepository extends JpaRepository<CampaignDialogueHeardEntity, String> {

    /** 一句的听者行（一句的明细，通常十几条）。 */
    List<CampaignDialogueHeardEntity> findByDialogueId(String dialogueId);

    /** 一批句子的听者行（列表端点一次取回，避免逐句查）。 */
    List<CampaignDialogueHeardEntity> findByDialogueIdIn(Collection<String> dialogueIds);

    /** 「张三听到了哪些话」——按听者查（{@code campaignId} 限定战役隔离）。 */
    List<CampaignDialogueHeardEntity> findByCampaignIdAndHearerCampaignCharacterId(
            String campaignId, String hearerCampaignCharacterId);
}
