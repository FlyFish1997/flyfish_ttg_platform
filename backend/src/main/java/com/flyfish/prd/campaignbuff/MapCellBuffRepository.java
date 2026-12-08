package com.flyfish.prd.campaignbuff;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/**
 * 地图格增减益挂靠（模板行）仓储（{@code T_MAP_CELL_BUFF}）。
 *
 * 两个「按什么取」的维度刻意都留：`map_cell_id`（编辑页的单格挂靠）与 `map_id`
 * （列表端点 + 物化：物化是「这一章的地图上有哪些挂靠」，按地图取一次最省）。
 */
public interface MapCellBuffRepository extends JpaRepository<MapCellBuffEntity, String> {

    /**
     * 某张图的全部挂靠行（列表端点 + 物化共用）。
     *
     * 排序在服务层做、不在这里：契约 §70.6 的顺序是「`row_no, col_no, created_at`」，
     * 而 `row_no` / `col_no` **不在本表**（在 `T_MAP_CELL` 上），所以 SQL 排不出来——
     * 必须先取回来、再按格坐标排（见 {@code MapService#listCellBuffs}）。
     */
    List<MapCellBuffEntity> findByMapId(String mapId);

    /** upsert 的存在性判断（唯一键 {@code uq_t_map_cell_buff (map_cell_id, buff_id)} 的服务层查法）。 */
    Optional<MapCellBuffEntity> findByMapCellIdAndBuffId(String mapCellId, String buffId);

    /**
     * 取消挂靠（物理删除模板行，契约 §70.6 第 3 行）。删 0 行 = **幂等成功**，不是错误。
     *
     * 派生删除必须显式标 `@Modifying`：不标的话 Spring Data 会把它当查询、静默不删。
     * `@Transactional` 挂在这里是为了「被独立调用时（例如测试直调仓储）也有事务」；
     * 正常路径由 `MapService#removeCellBuff` 的 `@Transactional` 覆盖。
     */
    @Modifying
    @Transactional
    int deleteByMapCellIdAndBuffId(String mapCellId, String buffId);

    /**
     * 删除一张图的全部挂靠行（批次 158：删除地图的级联；`map_id` 就是这张表上的冗余列）。
     *
     * 与上面那条同一套约定：派生删除必须显式标 {@code @Modifying}，{@code @Transactional}
     * 是为了被独立调用时也有事务；正常路径由 {@code MapService#deleteMap} 的事务覆盖。
     */
    @Modifying
    @Transactional
    int deleteByMapId(String mapId);
}
