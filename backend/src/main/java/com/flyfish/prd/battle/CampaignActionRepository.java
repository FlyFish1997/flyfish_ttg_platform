package com.flyfish.prd.battle;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * 战役行动记录仓储（批次 52 / 契约 §57.2，替代 {@code BattleActionRepository}）。
 *
 * 掷骰序号取的是「**已经落库的命中骰值条数 + 1**」——用不容变的行动记录做序号来源，
 * 而不是内存里的计数器：重启 / 重放都不会让骰值漂移（契约 §16.3）。
 */
public interface CampaignActionRepository extends JpaRepository<CampaignActionEntity, String> {

    /** 这场战斗里已经落了骰值的行动条数——即下一次掷骰的序号减一。 */
    long countByBattleIdAndHitRollIsNotNull(String battleId);

    /** 这场**战役**里无战斗（`battle_id` 为空）且已落骰值的行动条数（批次 52 / §57.4：战役层掷骰序号）。 */
    long countByCampaignIdAndBattleIdIsNullAndHitRollIsNotNull(String campaignId);
}
