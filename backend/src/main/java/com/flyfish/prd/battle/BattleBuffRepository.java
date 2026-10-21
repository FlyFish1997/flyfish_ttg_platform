package com.flyfish.prd.battle;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 战斗增益仓储（批次 31 / D42，契约 §38）。
 *
 * 没有唯一约束：同一参战者可以同时挂多条增益（不同属性、甚至同一属性多条），
 * 所以这里只有查询方法。**读列表按 `created_at` 升序**（同值按 `buff_id` 兜底，保证确定性）。
 */
public interface BattleBuffRepository extends JpaRepository<BattleBuffEntity, String> {

    /** 一场战斗的全部增益（含剩余回合为 0 的历史行——约定 2 不物理删除）。 */
    List<BattleBuffEntity> findByBattleIdOrderByCreatedAtAscBuffIdAsc(String battleId);

    /** 一场战斗的增益条数（测试 / 对账用）。 */
    long countByBattleId(String battleId);
}
