package com.flyfish.prd.warehouse;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 仓库物品行查询。
 *
 * 排序：`created_at` 升序、同一时刻按主键升序兜底——「明细列表的顺序」是接口契约的一部分，
 * 散在调用处 try 迟早漂移（与 `CharacterItemRepository` 同一条做法）。
 *
 * **只查 HELD 的方法名里写死状态**：已占体积、明细、堆叠合并都以「持有中」为准；
 * 已移除的行只用于留痕，不参与任何业务计算。
 */
public interface WarehouseItemRepository extends JpaRepository<WarehouseItemEntity, String> {

    /** 某仓库某状态的行（明细 / 已占体积）。 */
    List<WarehouseItemEntity> findByWarehouseIdAndStatusOrderByCreatedAtAscWarehouseItemIdAsc(
            String warehouseId, String status);

    /**
     * 可堆叠物品的合并落点：同一仓库同一物品的「持有中」行。
     *
     * 只有在物品**可堆叠**时才调用它——不可堆叠物品允许同物品多行（§31.2 不建唯一索引的理由）。
     */
    Optional<WarehouseItemEntity> findFirstByWarehouseIdAndItemIdAndStatusOrderByCreatedAtAsc(
            String warehouseId, String itemId, String status);
}
