package com.flyfish.prd.buff;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 增减益定义查询（批次 71 / D74，契约 §70.3）。
 *
 * **过滤写在方法名里**（与 {@code SkillRepository} / {@code ItemRepository} 同一条纪律）：
 * 「列表默认只出启用项」是 §70.3 的对外行为，放在方法名里就没有"调用方忘了过滤"的机会。
 * 排序 `created_at` 降序、同一时刻按主键升序兜底：新建的在前，且顺序确定。
 *
 * 详情 / 内部入口**不经过这里的状态过滤**——按 id 取（{@code findById}），定义停用了也要能取到：
 * 已存在的模板行与实例行照原回合数走完（契约 §70.4 第 6 条）。
 */
public interface BuffRepository extends JpaRepository<BuffEntity, String> {

    /** 某状态的定义（默认查启用；店家 / 管理员可显式查停用）。 */
    List<BuffEntity> findByStatusOrderByCreatedAtDescBuffIdAsc(String status);
}
