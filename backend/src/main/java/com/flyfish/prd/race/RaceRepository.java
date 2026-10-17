package com.flyfish.prd.race;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RaceRepository extends JpaRepository<RaceEntity, String> {

    /**
     * 全部种族，按 `race_id` 排序。
     *
     * 排序不是契约要求（§25.5 只说「全部种族」），而是为了让 `GET /api/race-attrs`
     * 的响应**稳定**：没有 `order by` 时 H2 的返回顺序随数据变化，前端展示与测试都会闪。
     * 按主键排是最不容易被后续插行打乱的一种。
     */
    List<RaceEntity> findAllByOrderByRaceIdAsc();

    /**
     * 某状态的种族定义（批次 20，契约 §27.2 的列表）：默认查启用；管理员可查停用。
     *
     * 过滤写在方法名里，不靠调用方查出来再筛——「列表默认只出启用项」是**对外行为**，
     * 放在方法名里就没有「调用方忘了过滤」的机会（与 {@code ItemRepository} 同一条纪律）。
     *
     * 排序 `created_at` 降序、同一时刻按主键升序兜底：新建的在前，且顺序确定。
     */
    List<RaceEntity> findByStatusOrderByCreatedAtDescRaceIdAsc(String status);

    /**
     * 演示数据用：按种族名判断是否已存在。
     *
     * 为什么按**名字**：演示数据的 ID 每次随机生成，只有名字是稳定标识；而 `T_RACE` 没有
     * 唯一约束（名称唯一性属于未定口径，§27.1），所以这里只做「存在就不插」。
     */
    boolean existsByRaceName(String raceName);
}
