package com.flyfish.prd.campaignbuff;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 地图格增减益挂靠（模板行）。对应 {@code T_MAP_CELL_BUFF}（批次 71 / 契约 §70.2 / 业务规则 §28 R1）。
 *
 * ## 它只在「地图编辑」里存在
 *
 * 这一行是**模板**：战役章节开放时由 {@link MapCellBuffManager#materializeChapter} 复制成
 * `T_CAMPAIGN_BUFF` 的实例行。模板与副本**互不引用**（业务规则 §28 R1 / R8）——
 * 实例行不知道自己从哪份模板来，所以「删了模板，已建战役的副本不变」不需要另立规则。
 *
 * ## 唯一键是「同一增减益在同一格只有一份」的落点
 *
 * `uq_t_map_cell_buff (map_cell_id, buff_id)`（业务规则 §28 R4）：重复挂靠 = **刷新持续回合**，
 * 不新增行。所以 `PUT` 走 upsert，不是无脑 insert。
 *
 * `map_id` 是**冗余列**（契约 §70.2 明写）：供「按图列出」与「按章节物化」用——
 * 没有它，物化要先按章节取地图、再按 map_cell 反查所属地图，多一跳 join。
 *
 * `reserve_1/2/3` 刻意不映射（与 {@code ItemEntity} / {@code TalentEntity} 同一条纪律）。
 */
@Entity
@Table(name = "T_MAP_CELL_BUFF")
public class MapCellBuffEntity {

    @Id
    @Column(name = "MAP_CELL_BUFF_ID", length = 32, nullable = false)
    private String mapCellBuffId;

    /** 地图格子（{@code T_MAP_CELL.map_cell_id}）。**没有外键**（约定 7），归属由服务层校验。 */
    @Column(name = "MAP_CELL_ID", length = 32)
    private String mapCellId;

    /** 所属地图（冗余列，见类注释）。 */
    @Column(name = "MAP_ID", length = 32)
    private String mapId;

    /** 增减益定义（{@code T_BUFF.buff_id}）。 */
    @Column(name = "BUFF_ID", length = 32)
    private String buffId;

    /** 挂在格上的持续回合（1..99，**覆盖定义默认值**）。物化时它成为实例行的 `remaining_rounds`。 */
    @Column(name = "DURATION_ROUNDS")
    private Integer durationRounds;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected MapCellBuffEntity() {
    }

    /**
     * 新建一行：主键与审计时间由服务层给。
     *
     * 没有「改一行」的构造入口——upsert 的「存在则更新」只改 {@link #durationRounds}，
     * 走 setter 与脏检查（{@code created_at} 保持不变，它表达「这条挂靠什么时候开始存在」）。
     *
     * ⚠️ **`public`**：挂靠的写入口在 `map` 包（`MapService#attachCellBuff`，契约 §70.6 的端点
     * 挂在既有地图控制器上），跨包用不了包内可见的工厂方法。
     * 同包内它是唯一的构造入口，仍然只有一处会 new 出这张表的行。
     */
    public static MapCellBuffEntity create(String mapCellBuffId, String mapCellId, String mapId,
                                           String buffId, int durationRounds, LocalDateTime now) {
        MapCellBuffEntity row = new MapCellBuffEntity();
        row.mapCellBuffId = mapCellBuffId;
        row.mapCellId = mapCellId;
        row.mapId = mapId;
        row.buffId = buffId;
        row.durationRounds = durationRounds;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public String getMapCellBuffId() {
        return mapCellBuffId;
    }

    public String getMapCellId() {
        return mapCellId;
    }

    public String getMapId() {
        return mapId;
    }

    public String getBuffId() {
        return buffId;
    }

    public Integer getDurationRounds() {
        return durationRounds;
    }

    /** 重复挂靠 = 刷新持续回合（业务规则 §28 R4）。 */
    public void setDurationRounds(Integer durationRounds) {
        this.durationRounds = durationRounds;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
