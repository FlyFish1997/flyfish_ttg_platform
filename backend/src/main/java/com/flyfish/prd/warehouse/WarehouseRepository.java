package com.flyfish.prd.warehouse;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

/**
 * 仓库查询。
 *
 * `user_id` 上有唯一索引 `uq_t_warehouse_user_id`（§31.2），所以按玩家找仓库是确定的单行；
 * **过滤写在方法名里**（与 `DictItemRepository` / `ItemRepository` 同一条纪律）。
 */
public interface WarehouseRepository extends JpaRepository<WarehouseEntity, String> {

    /** 按玩家取仓库（懒建的唯一判定入口：有就复用，没有就建）。 */
    Optional<WarehouseEntity> findByUserId(String userId);
}
