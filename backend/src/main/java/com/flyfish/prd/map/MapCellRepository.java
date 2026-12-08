package com.flyfish.prd.map;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.transaction.annotation.Transactional;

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

    /**
     * 删除整张图的格子（批次 158：删除地图的级联）。
     *
     * 派生删除必须显式标 {@code @Modifying}：不标的话 Spring Data 会把它当查询、静默不删
     * （与 {@code MapCellBuffRepository#deleteByMapCellIdAndBuffId} 同一先例）。
     * {@code @Transactional} 挂在这里是为了"被独立调用时（例如测试直调仓储）也有事务"；
     * 正常路径由 {@code MapService#deleteMap} 的 {@code @Transactional} 覆盖。
     */
    @Modifying
    @Transactional
    int deleteByMapId(String mapId);
}
