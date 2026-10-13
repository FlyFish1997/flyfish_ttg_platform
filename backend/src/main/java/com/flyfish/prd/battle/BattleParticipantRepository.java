package com.flyfish.prd.battle;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 参战者仓储。
 *
 * 唯一约束 `uq_t_battle_participant(battle_id, campaign_character_id)` 是**数据库保证**的
 * 「同一角色一场只参战一次」；业务码 `40918` 由服务层先查给出，约束只是并发下的最终防线。
 */
public interface BattleParticipantRepository extends JpaRepository<BattleParticipantEntity, String> {

    /** 一场战斗的参战者（按加入顺序）。 */
    List<BattleParticipantEntity> findByBattleIdOrderByCreatedAtAsc(String battleId);

    /** 这张角色卡是否已经在这场战斗的名单里（重复加 → 40918）。 */
    boolean existsByBattleIdAndCampaignCharacterId(String battleId, String campaignCharacterId);

    /** 一场战斗的参战者条数（先手结算等场景用）。 */
    long countByBattleId(String battleId);
}
