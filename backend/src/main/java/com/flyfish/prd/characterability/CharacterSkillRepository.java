package com.flyfish.prd.characterability;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 角色技能行查询（批次 30，契约 §37.3）。与 {@link CharacterTalentRepository} 一一对应：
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

    /** 这张卡是否已有这个技能（**任意状态**都算已拥有，含已拆下，§37.5）。 */
    boolean existsByCharacterIdAndSkillId(String characterId, String skillId);

    /** 该卡当前已装配的技能行数（装配上限判定用，校验第 52 条）。 */
    long countByCharacterIdAndStatus(String characterId, String status);
}
