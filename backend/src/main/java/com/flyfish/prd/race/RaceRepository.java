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
}
