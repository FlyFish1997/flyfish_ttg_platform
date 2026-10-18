package com.flyfish.prd.shopgroup;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 店家分组仓储（批次 22，契约 §29.3）。
 *
 * 过滤写在方法名里而不是让调用方查出来再筛——「公开列表只出启用项」「管理端列表含停用」
 * 是**对外行为**，放进方法名就没有「调用方忘了过滤」的机会（与 {@code RaceRepository} 同一条纪律）。
 * `keyword` 模糊匹配在服务层做（要同时兼容大小写与中文，派生查询写成 `ContainingIgnoreCase` 可读性可以，
 * 但排序 + 上限 50 也在服务层，放一处更清楚）。
 */
public interface ShopGroupRepository extends JpaRepository<ShopGroupEntity, String> {

    /**
     * 某状态的**全部分组**，按创建时间升序、主键兜底。
     *
     * 语义：这是「注册页可选组」的候选集——顺序稳定（新建的在后），前端下拉不会每次刷新乱序。
     */
    List<ShopGroupEntity> findByStatusOrderByCreatedAtAscGroupIdAsc(String status);

    /**
     * 全部分组（含停用），按创建时间降序——给管理员列表用：最近建的在上，与其它管理列表一致。
     */
    List<ShopGroupEntity> findAllByOrderByCreatedAtDescGroupIdAsc();

    /** 组名判重（唯一索引的**前置拦截**：先给业务码 `40924`，约束仍留作并发下的最终防线）。 */
    Optional<ShopGroupEntity> findByGroupName(String groupName);

    /** 演示数据 / 种子按名幂等用。 */
    boolean existsByGroupName(String groupName);
}
