package com.flyfish.prd.ability;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 种族自带能力清单查询（批次 29，契约 §36.3）。
 *
 * 两条查询的用途不同，别混：
 * - 带 `status` 的那条给 **GET** 用（只出启用行 = 当前自带来源）；
 * - 不带 `status` 的那条给 **PUT 整体替换**用（要把停用行也读出来复用，不能重复插入）。
 *
 * 排序 `ability_id` 升序：GET 的组内顺序因此确定（契约不要求顺序，但顺序稳定才好断言 / 好对比）。
 */
public interface RaceAbilityRepository extends JpaRepository<RaceAbilityEntity, String> {

    /** 某种族当前生效的自带来源（GET 用）。 */
    List<RaceAbilityEntity> findByRaceIdAndStatusOrderByAbilityIdAsc(String raceId, String status);

    /** 某种族某能力类型的**全部行（含停用）**（PUT 整体替换用）。 */
    List<RaceAbilityEntity> findByRaceIdAndAbilityTypeOrderByAbilityIdAsc(String raceId,
                                                                          String abilityType);
}
