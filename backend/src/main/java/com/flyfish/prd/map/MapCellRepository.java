package com.flyfish.prd.map;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 地图格子仓储。
 *
 * 两个方法都是**跨模块冻结签名**（§7.4 建筑模块要用），签名不要改：
 * - 读整张图（按行列升序）——落位校验要判"与已有落位是否重叠"时先拿到地形；
 * - 按坐标定位单格——upsert 的存在性判断。
 */
public interface MapCellRepository extends JpaRepository<MapCellEntity, String> {

    List<MapCellEntity> findByMapIdOrderByRowNoAscColNoAsc(String mapId);

    Optional<MapCellEntity> findByMapIdAndRowNoAndColNo(String mapId, int rowNo, int colNo);
}
