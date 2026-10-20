package com.flyfish.prd.ability;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 职业自带能力清单查询（批次 29，契约 §36.3）。与 {@link RaceAbilityRepository} 一一对应：
 *
 * - 带 `status` 的那条给 **GET** 用（只出启用行 = 当前自带来源）；
 * - 不带 `status` 的那条给 **PUT 整体替换**用（含停用行，复用而不是重复插入）。
 */
public interface ProfessionAbilityRepository
        extends JpaRepository<ProfessionAbilityEntity, String> {

    /** 某职业当前生效的自带来源（GET 用）。 */
    List<ProfessionAbilityEntity> findByProfessionIdAndStatusOrderByAbilityIdAsc(
            String professionId, String status);

    /** 某职业某能力类型的**全部行（含停用）**（PUT 整体替换用）。 */
    List<ProfessionAbilityEntity> findByProfessionIdAndAbilityTypeOrderByAbilityIdAsc(
            String professionId, String abilityType);
}
