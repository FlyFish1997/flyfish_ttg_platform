package com.flyfish.prd.building;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 建筑落位。
 *
 * 「某张地图上的落位」是唯一的列表口径：重叠判定要遍历同一张图上的 INTACT 落位，
 * 列表接口也返回同一批（只是不过滤状态）。按创建时间升序保证顺序确定。
 */
public interface MapBuildingRepository extends JpaRepository<MapBuildingEntity, String> {

    List<MapBuildingEntity> findByMapIdOrderByCreatedAtAsc(String mapId);
}
