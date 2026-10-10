package com.flyfish.prd.building;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 落位格子（绝对坐标）。
 *
 * 按行列升序取：摧毁要遍历整栋、列表要给人看，两者都要求确定顺序。
 */
public interface MapBuildingCellRepository extends JpaRepository<MapBuildingCellEntity, String> {

    List<MapBuildingCellEntity> findByMapBuildingIdOrderByRowNoAscColNoAsc(String mapBuildingId);
}
