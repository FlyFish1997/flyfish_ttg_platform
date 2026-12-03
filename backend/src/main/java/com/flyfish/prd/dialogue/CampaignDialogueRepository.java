package com.flyfish.prd.dialogue;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 对话记录仓储（{@code T_CAMPAIGN_DIALOGUE}）。
 *
 * <p>查询口径都带 {@code campaignId}：对话按战役隔离，不存在「跨战役取某一句」的口子。
 * 列表端的过滤（回合 / 角色 / 关键词）与排序在 {@code CampaignDialogueService} 用一条 SQL 做完——
 * 那里要 join 名字、还要按「听者」做存在性子查询，分散成多个派生查询反而更慢、更容易漂移。
 */
public interface CampaignDialogueRepository extends JpaRepository<CampaignDialogueEntity, String> {

    /** 本战役的全部对话（升序由调用方定；用于按 action 反查与测试断言）。 */
    List<CampaignDialogueEntity> findByCampaignId(String campaignId);

    /** 「这句 SAY 已经记过对话」的判据（幂等 / 对账用）。 */
    List<CampaignDialogueEntity> findByCampaignIdAndActionId(String campaignId, String actionId);
}
