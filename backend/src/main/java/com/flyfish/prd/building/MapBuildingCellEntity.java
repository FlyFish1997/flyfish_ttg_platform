package com.flyfish.prd.building;

import com.flyfish.prd.map.MapCellTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 落位格子。对应 {@code T_MAP_BUILDING_CELL}——落位时**逐格物化**出来的格子。
 *
 * {@code row_no / col_no} 是**地图上的绝对坐标**（= 落位原点 + 建筑格子的局部坐标）。
 * 属性在摆放那一刻从建筑模板复制，**之后与模板脱钩**：改建筑定义不会影响已经落位的格子，
 * 摧毁也只会改这里的 `cell_type`（降级为废墟），不会回头动模板。
 *
 * 唯一约束 {@code (map_building_id, row_no, col_no)} 保证一次落位里坐标不重复。
 */
@Entity
@Table(name = "T_MAP_BUILDING_CELL")
public class MapBuildingCellEntity {

    @Id
    @Column(name = "MAP_BUILDING_CELL_ID", length = 32, nullable = false)
    private String mapBuildingCellId;

    @Column(name = "MAP_BUILDING_ID", length = 32, nullable = false)
    private String mapBuildingId;

    @Column(name = "ROW_NO")
    private Integer rowNo;

    @Column(name = "COL_NO")
    private Integer colNo;

    @Column(name = "CELL_TYPE", length = 64)
    private String cellType;

    @Column(name = "PASSABLE")
    private Integer passable;

    @Column(name = "MOVE_COST")
    private Integer moveCost;

    @Column(name = "EFFECT_DESC", length = 2000)
    private String effectDesc;

    @Column(name = "IS_ENTRANCE")
    private Integer isEntrance;

    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected MapBuildingCellEntity() {
    }

    /**
     * 物化一格：把建筑模板格子复制到地图上的绝对坐标。
     *
     * `is_entrance` **一并复制**（§7.2）——出入口是建筑的属性，落位之后地图上还要认得它；
     * `status` 也照抄，不另起一套默认值。
     */
    public static MapBuildingCellEntity materialize(BuildingCellEntity template,
                                                    String mapBuildingId,
                                                    int absoluteRow,
                                                    int absoluteCol) {
        MapBuildingCellEntity cell = new MapBuildingCellEntity();
        cell.setMapBuildingCellId(com.flyfish.prd.user.UserService.newId());
        cell.setMapBuildingId(mapBuildingId);
        cell.setRowNo(absoluteRow);
        cell.setColNo(absoluteCol);
        cell.setCellType(template.getCellType());
        cell.setPassable(template.getPassable());
        cell.setMoveCost(template.getMoveCost());
        cell.setEffectDesc(template.getEffectDesc());
        cell.setIsEntrance(template.getIsEntrance());
        cell.setStatus(template.getStatus());
        LocalDateTime now = LocalDateTime.now();
        cell.setCreatedAt(now);
        cell.setUpdatedAt(now);
        return cell;
    }

    /**
     * 降级为废墟：**只改 `cell_type`，其余列（passable / move_cost / effect_desc）不动**。
     *
     * 整栋 `destroy` 走这一条——契约 §12.3 明文「摧毁只把 `cell_type` 改写为 RUINS，其余列不动」，
     * 所以**不要**把"逐格废墟可选通行性"塞进这个方法里（那会让整栋摧毁顺手改了通行性）。
     * 逐格 `ruin` 走 {@link #ruin(Integer)}。
     */
    public void ruin() {
        this.cellType = MapCellTypes.RUINS;
        this.updatedAt = LocalDateTime.now();
    }

    /**
     * 逐格降级为废墟（§12.3 的逐格 `ruin`，契约 §16 起带可选通行性）：`cellType = RUINS`，
     * 并**把这一格的 `passable` 落成给定值**。
     *
     * 口径来自 F1 / 应用层校验第 37 条：废墟格的通行性**逐格可选、默认不可通行**——
     * 缺省由服务层归一成 `0` 再传进来（这里只管落值，不猜缺省）。
     * `null` = 不改 `passable`（只有整栋摧毁那条路径会用到，见 {@link #ruin()}）。
     *
     * ⚠️ 「`cellType = RUINS`」与「能不能走」是**两件事**：前者只让"建筑格"这个身份失效
     * （进出建筑的限制不再适用），后者完全由 `passable` 决定。所以这里既不删格、也不动
     * `move_cost / effect_desc / is_entrance`。
     */
    public void ruin(Integer passable) {
        this.cellType = MapCellTypes.RUINS;
        if (passable != null) {
            this.passable = passable;
        }
        this.updatedAt = LocalDateTime.now();
    }

    /**
     * 从建筑模板的**同局部坐标**那一格恢复原状（§12.3）。
     *
     * 抄回 `cellType / passable / moveCost / effectDesc / isEntrance` 五项——
     * 契约点名的就是这五项（`status` 不在此列，它从来不是"原状"的一部分，也没有接口能改它）。
     *
     * 「原状」不需要新列：**形状不可改**，模板里那一格永远是最初的值。
     */
    public void restoreFrom(BuildingCellEntity template) {
        this.cellType = template.getCellType();
        this.passable = template.getPassable();
        this.moveCost = template.getMoveCost();
        this.effectDesc = template.getEffectDesc();
        this.isEntrance = template.getIsEntrance();
        this.updatedAt = LocalDateTime.now();
    }

    public String getMapBuildingCellId() {
        return mapBuildingCellId;
    }

    public void setMapBuildingCellId(String mapBuildingCellId) {
        this.mapBuildingCellId = mapBuildingCellId;
    }

    public String getMapBuildingId() {
        return mapBuildingId;
    }

    public void setMapBuildingId(String mapBuildingId) {
        this.mapBuildingId = mapBuildingId;
    }

    public Integer getRowNo() {
        return rowNo;
    }

    public void setRowNo(Integer rowNo) {
        this.rowNo = rowNo;
    }

    public Integer getColNo() {
        return colNo;
    }

    public void setColNo(Integer colNo) {
        this.colNo = colNo;
    }

    public String getCellType() {
        return cellType;
    }

    public void setCellType(String cellType) {
        this.cellType = cellType;
    }

    public Integer getPassable() {
        return passable;
    }

    public void setPassable(Integer passable) {
        this.passable = passable;
    }

    public Integer getMoveCost() {
        return moveCost;
    }

    public void setMoveCost(Integer moveCost) {
        this.moveCost = moveCost;
    }

    public String getEffectDesc() {
        return effectDesc;
    }

    public void setEffectDesc(String effectDesc) {
        this.effectDesc = effectDesc;
    }

    public Integer getIsEntrance() {
        return isEntrance;
    }

    public void setIsEntrance(Integer isEntrance) {
        this.isEntrance = isEntrance;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
