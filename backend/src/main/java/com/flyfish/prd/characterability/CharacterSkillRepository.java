package com.flyfish.prd.characterability;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 角色技能行查询（契约 §37.3）。与 {@link CharacterTalentRepository} 一一对应：
 * 列表 / 同步读整卡行（含已拆下，按 `created_at` 升序）、按「行 id + 角色 id」定位（`40424`）、
 * 判重不带 status（`40934`）。多出来的一条是**装配数**：数 `EQUIPPED` 行（校验第 52 条）。
 */
public interface CharacterSkillRepository extends JpaRepository<CharacterSkillEntity, String> {

    /** 整卡的技能行（含已拆下），按 `created_at` 升序、同一时刻按主键兜底。 */
    List<CharacterSkillEntity> findByCharacterIdOrderByCreatedAtAscCharacterSkillIdAsc(
            String characterId);

    /** 按行 id + 角色 id 取：不属于该卡 → 空（调用方报 `40424`）。 */
    Optional<CharacterSkillEntity> findByCharacterSkillIdAndCharacterId(
            String characterSkillId, String characterId);

    /** 按「卡 + 技能定义」取一行（重新授予时复用已解除的历史行，契约 §94.2 第 3 条）。 */
    Optional<CharacterSkillEntity> findByCharacterIdAndSkillId(String characterId, String skillId);

    /** 这张卡是否**已授予**这个技能（`EQUIPPED`；已解除的行不算，契约 §94.2 第 3 条）。 */
    boolean existsByCharacterIdAndSkillIdAndStatus(String characterId, String skillId, String status);

    /** 该卡当前已装配的技能行数（装配上限判定用，校验第 52 条）。 */
    long countByCharacterIdAndStatus(String characterId, String status);
}
