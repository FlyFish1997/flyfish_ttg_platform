package com.flyfish.prd.building;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 建筑落位。
 *
 * 「某张地图上的落位」是列表与重叠判定的口径；「某个建筑的所有落位」是**删除建筑**
 * 的口径（要跨全部地图看这栋楼还有没有生效落位）。按创建时间升序保证顺序确定。
 */
public interface MapBuildingRepository extends JpaRepository<MapBuildingEntity, String> {

    List<MapBuildingEntity> findByMapIdOrderByCreatedAtAsc(String mapId);

    /** 某个建筑在**所有地图**上的落位（删除建筑时判「有没有生效落位」）。 */
    List<MapBuildingEntity> findByBuildingId(String buildingId);
}
