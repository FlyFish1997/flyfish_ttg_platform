package com.flyfish.prd.characterability;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 角色天赋行查询（批次 30，契约 §37.3）。
 *
 * 三条用途分开写，别混：
 * - 列表 / 刷新同步读**整卡的所有行**（含失效），按 `created_at` 升序（契约明说顺序）；
 * - 按「行 id + 角色 id」取一行：**行不属于这张卡也当不存在**（`40424`，不提供跨卡探测）；
 * - 判重「这张卡是否已有同一天赋」：**不带 status**——失效行也占名（§37.5 的 `40934`）。
 */
public interface CharacterTalentRepository extends JpaRepository<CharacterTalentEntity, String> {

    /** 整卡的天赋行（含失效），按 `created_at` 升序、同一时刻按主键兜底。 */
    List<CharacterTalentEntity> findByCharacterIdOrderByCreatedAtAscCharacterTalentIdAsc(
            String characterId);

    /** 按行 id + 角色 id 取：不属于该卡 → 空（调用方报 `40424`）。 */
    Optional<CharacterTalentEntity> findByCharacterTalentIdAndCharacterId(
            String characterTalentId, String characterId);

    /** 这张卡是否已有这个天赋（**任意状态**都算已拥有，§37.5）。 */
    boolean existsByCharacterIdAndTalentId(String characterId, String talentId);
}
