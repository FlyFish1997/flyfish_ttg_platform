package com.flyfish.prd.skill;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

/**
 * 技能消耗行仓储（{@code T_SKILL_COST}，契约 §39.6）。
 *
 * 两个用途：读（{@link #findBySkillIdInOrderBySkillIdAscSortNoAsc}，列表一次取完、不做 N+1）
 * 与写（{@link #deleteAllOfSkill}，保存时整体替换的第一步）。
 *
 * 排序钉在方法名里：读侧**按 `sort_no` 升序**（提交顺序），同号时按主键兜底，保证每次读回顺序一致。
 */
public interface SkillCostRepository extends JpaRepository<SkillCostEntity, String> {

    /** 一批技能的全部消耗行（按 `(skill_id, sort_no, skill_cost_id)` 升序）。 */
    List<SkillCostEntity> findBySkillIdInOrderBySkillIdAscSortNoAscSkillCostIdAsc(
            Collection<String> skillIds);

    /** 删掉某个技能的全部消耗行（保存时整体替换的第一步，同事务内随后按新列表重建）。 */
    @Modifying(flushAutomatically = true)
    @Query("delete from SkillCostEntity c where c.skillId = :skillId")
    int deleteAllOfSkill(@Param("skillId") String skillId);
}
