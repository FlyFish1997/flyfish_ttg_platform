package com.flyfish.prd.battle;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 战斗仓储。
 *
 * 无唯一约束可依赖（一场战役可以有多场战斗），所以这里只有查询方法，没有任何"先查后插"的技巧。
 */
public interface BattleRepository extends JpaRepository<BattleEntity, String> {

    /** 一场战役的战斗列表（新的在前）。 */
    List<BattleEntity> findByCampaignIdOrderByCreatedAtDesc(String campaignId);
}
