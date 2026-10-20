package com.flyfish.prd.talent;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 天赋定义查询（批次 29，契约 §36.3）。
 *
 * **过滤写在方法名里**，不靠调用方查出来再筛（与 {@code ItemRepository} / {@code RaceRepository}
 * 同一条纪律）：「列表默认只出启用项」是 §36.3 的对外行为，放在方法名里就没有"调用方忘了过滤"的机会。
 *
 * 排序 `created_at` 降序、同一时刻按主键升序兜底：新建的在前，且顺序确定。
 * 详情 / 自带清单读侧**不经过这里的状态过滤**——它们按 id 取（{@code findById} / {@code findAllById}），
 * 定义停用了也要能按原状态回显（§36.3 自带清单那一行）。
 */
public interface TalentRepository extends JpaRepository<TalentEntity, String> {

    /** 某状态的天赋定义（默认查启用；管理员可显式查停用）。 */
    List<TalentEntity> findByStatusOrderByCreatedAtDescTalentIdAsc(String status);
}
