package com.flyfish.prd.building;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/**
 * 落位格子（绝对坐标）。
 *
 * 按行列升序取：摧毁要遍历整栋、列表要给人看，两者都要求确定顺序。
 * 点查单个格子是**逐格废墟 / 恢复**的口径（坐标 = 绝对行号 + 绝对列号）。
 */
public interface MapBuildingCellRepository extends JpaRepository<MapBuildingCellEntity, String> {

    List<MapBuildingCellEntity> findByMapBuildingIdOrderByRowNoAscColNoAsc(String mapBuildingId);

    Optional<MapBuildingCellEntity> findByMapBuildingIdAndRowNoAndColNo(String mapBuildingId,
                                                                       Integer rowNo, Integer colNo);

    /**
     * 删除一次落位的全部物化格（批次 158：删除地图的级联）。
     *
     * 本表**没有 `map_id`**（只有 `map_building_id` + 绝对坐标），所以按图删除必须先经
     * {@code T_MAP_BUILDING} 拿到这张图上的落位、再逐个按落位删（见 {@code MapService#deleteMap}）。
     * 派生删除必须显式标 {@code @Modifying}；{@code @Transactional} 同 `MapCellBuffRepository` 的理由。
     */
    @Modifying
    @Transactional
    int deleteByMapBuildingId(String mapBuildingId);
}
