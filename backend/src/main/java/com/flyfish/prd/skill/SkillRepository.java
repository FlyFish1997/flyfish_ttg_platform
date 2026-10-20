package com.flyfish.prd.skill;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 技能定义查询（批次 29，契约 §36.3）。
 *
 * **过滤写在方法名里**（与 {@code ItemRepository} / {@code TalentRepository} 同一条纪律）：
 * 「列表默认只出启用项」是 §36.3 的对外行为，放在方法名里就没有"调用方忘了过滤"的机会。
 *
 * 排序 `created_at` 降序、同一时刻按主键升序兜底：新建的在前，且顺序确定。
 * 详情 / 自带清单读侧**不经过这里的状态过滤**——按 id 取，定义停用了也要能按原状态回显。
 */
public interface SkillRepository extends JpaRepository<SkillEntity, String> {

    /** 某状态的技能定义（默认查启用；管理员可显式查停用）。 */
    List<SkillEntity> findByStatusOrderByCreatedAtDescSkillIdAsc(String status);
}
