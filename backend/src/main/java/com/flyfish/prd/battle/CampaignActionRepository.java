package com.flyfish.prd.battle;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * 战役行动记录仓储（契约 §57.2，替代 {@code BattleActionRepository}）。
 *
 * 掷骰序号取的是「**已经落库的命中骰值条数 + 1**」——用不容变的行动记录做序号来源，
 * 而不是内存里的计数器：重启 / 重放都不会让骰值漂移（契约 §16.3）。
 */
public interface CampaignActionRepository extends JpaRepository<CampaignActionEntity, String> {

    /** 这场战役里已经落了骰值的行动条数（§57.4：战役层掷骰序号）。 */
    long countByCampaignIdAndHitRollIsNotNull(String campaignId);
}
