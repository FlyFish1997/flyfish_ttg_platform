package com.flyfish.prd.campaignevent;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 角色事件仓储（{@code T_CAMPAIGN_CHARACTER_EVENT}）。
 *
 * <p>幂等判据走 {@code findByActionIdAndCharacterRoleAndCampaignCharacterId}——
 * 与库里的唯一键 {@code uq_t_campaign_character_event} 逐列一致。**不能只按
 * {@code action_id + character_role} 判**：一次范围技能会有多条 {@code AFFECTED} 行
 * （每个被波及者一条），只按两列判会把第二个目标的事件吞掉。
 */
public interface CampaignCharacterEventRepository extends JpaRepository<CampaignCharacterEventEntity, String> {

    /** 唯一键的读法：这条「行动 × 身份 × 角色」已经记过没有。 */
    List<CampaignCharacterEventEntity> findByActionIdAndCharacterRoleAndCampaignCharacterId(
            String actionId, String characterRole, String campaignCharacterId);

    /** 本战役的全部事件（测试断言 / 反查用）。 */
    List<CampaignCharacterEventEntity> findByCampaignId(String campaignId);
}
