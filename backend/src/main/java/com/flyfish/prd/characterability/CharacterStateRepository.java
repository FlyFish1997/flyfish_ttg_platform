package com.flyfish.prd.characterability;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 角色状态行查询（批次 34 / D56，契约 §41.2）。
 *
 * 写侧只有「战斗外施放技能生成状态」；读侧的有效属性走 `JdbcTemplate`（要 join 定义表取来源名，
 * 与 {@link EffectiveAttributeService} 的另外三路同一做法），所以这里只保留两条最常用的定位查询。
 * 回合递减是一次集合 UPDATE（`BattleService#nextRound`），不需要逐行取出。
 */
public interface CharacterStateRepository extends JpaRepository<CharacterStateEntity, String> {

    /** 一张角色卡的全部状态行（含已失效；按创建时间升序、同一时刻按主键兜底）。 */
    List<CharacterStateEntity> findByCharacterIdOrderByCreatedAtAscStateIdAsc(String characterId);

    /** 一张角色卡某个状态下的行（`ACTIVE` / `EXPIRED`）。 */
    List<CharacterStateEntity> findByCharacterIdAndStatusOrderByCreatedAtAscStateIdAsc(
            String characterId, String status);
}
