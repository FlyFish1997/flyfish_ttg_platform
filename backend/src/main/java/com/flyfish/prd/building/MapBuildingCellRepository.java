package com.flyfish.prd.building;

import org.springframework.data.jpa.repository.JpaRepository;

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
}
