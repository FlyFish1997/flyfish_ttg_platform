package com.flyfish.prd.building;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 建筑。
 *
 * 只声明必要的方法——建筑按归属查「我创建的」是列表页唯一的查询口径。
 * 形状格子单独走 {@link BuildingCellRepository}，不在这里做关联映射：
 * 形状是一组无序的格子，用 @OneToMany 拉进来只会让「形状不可改」这件事更难看清。
 */
public interface BuildingRepository extends JpaRepository<BuildingEntity, String> {

    /**
     * 「我创建的、**还没被我删掉**的」建筑（`/mine` 的口径）。
     *
     * `DELETED` 是状态不是删行（约定 2），所以排除它必须写成查询条件——
     * 行还在库里，只是从店家的列表里隐藏。
     */
    List<BuildingEntity> findByOwnerIdAndStatusNotOrderByCreatedAtDesc(String ownerId, String status);
}
