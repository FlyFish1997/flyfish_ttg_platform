package com.flyfish.prd.position;

import java.time.LocalDateTime;

/**
 * 角色位置的传输对象。
 *
 * 与其它模块同一条纪律：**入参里没有 `characterId`、没有 `mapBuildingId`、没有 `status`**——
 * 「在不在建筑里、在哪栋里」由服务端按规则判定（§12.4 / 应用层校验第 33 条），
 * 调用方只能给"我想去哪一格"。这正是那条校验从根上断掉的做法：请求体里没有可声明的归属。
 *
 * 出参里的 {@code insideBuilding} 是**派生值**（`map_building_id` 指向的落位是否仍然完好、
 * 当前格是否仍是非废墟的物化格），与移动判定用的是同一个帮手，不会出现"读出来在楼里、
 * 判定说在楼外"这种两套口径。
 */
public final class PositionDtos {

    private PositionDtos() {
    }

    /**
     * 放置 / 移动。
     *
     * 行列号只用 `@NotNull`，**不用 `@Min(0)`**：`@Valid` 失败一律翻成 40000，
     * 而"坐标越界"要的是 **40003**（与 {@code MapDtos.CellUpsert} 同一条道理）——
     * 负坐标是越界，不是"字段没填"。
     */
    public record PlaceCharacterRequest(
            @jakarta.validation.constraints.NotBlank String mapId,

            @jakarta.validation.constraints.NotNull Integer rowNo,

            @jakarta.validation.constraints.NotNull Integer colNo) {
    }

    /**
     * 位置出参。契约 §16 起补两列**体力**（§16.4）：移动会扣体力，扣了就得让调用方看得见
     * （否则前端只能"猜"为什么下一步走不动）。
     *
     * 这两列取自 `T_CHARACTER`，**不是**位置表自己的列——所以它们是**派生值**，
     * 与 `insideBuilding` 一样在服务层拼好；位置行上不存第二份（同一个事实两个来源的陷阱）。
     */
    public record PositionView(
            String positionId,
            String characterId,
            String mapId,
            Integer rowNo,
            Integer colNo,
            String mapBuildingId,
            boolean insideBuilding,
            String status,
            LocalDateTime enteredAt,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            Integer staminaPoint,
            Integer maxStaminaPoint) {

        public static PositionView of(PositionEntity entity, boolean insideBuilding,
                                      Integer staminaPoint, Integer maxStaminaPoint) {
            return new PositionView(
                    entity.getPositionId(), entity.getCharacterId(), entity.getMapId(),
                    entity.getRowNo(), entity.getColNo(), entity.getMapBuildingId(),
                    insideBuilding, entity.getStatus(), entity.getEnteredAt(),
                    entity.getCreatedAt(), entity.getUpdatedAt(),
                    staminaPoint, maxStaminaPoint);
        }
    }

    // ---------- 契约 §33（D16）：只读的「站位界面」数据 ----------

    /**
     * 可选地图列表的一项（给「站到地图上」的下拉）。
     *
     * `campaignId` / `campaignName` 只有**玩家**视角才有值（玩家的图来自「在团且未结束」的战役）；
     * 店家 / 管理员的图来自自己的剧本 / 独立章节，没有战役上下文 → 这两个字段为 `null`
     * （§33.2 原文：「无战役的字段为 null」）。`scenarioName` 对**独立章节**的图也是 `null`
     * （章节还没被任何剧本使用，Q-55）。
     */
    public record AvailableMapView(
            String mapId,
            String mapName,
            Integer rowCount,
            Integer colCount,
            String chapterId,
            String chapterName,
            String scenarioName,
            String campaignId,
            String campaignName) {
    }

    /** 定位面板里的地图元信息（比 `MapEntity` 少：只要画布需要的四项 + 类型）。 */
    public record PositionMapSummary(
            String mapId,
            String mapName,
            Integer rowCount,
            Integer colCount,
            String mapType) {
    }

    /** 定位面板里的一格**地形**（`T_MAP_CELL` 原样，不与落位格合并）。 */
    public record PositionMapCellView(
            Integer rowNo,
            Integer colNo,
            String cellType,
            Integer passable,
            Integer moveCost,
            String effectDesc) {
    }

    /** 定位面板里一个**生效落位**的物化格（绝对坐标；`isEntrance` 画出入口 ▲）。 */
    public record PositionPlacementCellView(
            Integer rowNo,
            Integer colNo,
            String cellType,
            Integer isEntrance,
            Integer passable) {
    }

    /**
     * 定位面板里的一栋**生效落位**（`INTACT` ∪ `DESTROYED`；`REMOVED` 不返回，§33.3）。
     *
     * 格子是**物化格的原始值**，不与地形合并——前端按「生效落位覆盖地形」画，
     * 与地图编辑器同一口径（跨表决策 29）。
     */
    public record PositionPlacementView(
            String mapBuildingId,
            String buildingName,
            String status,
            java.util.List<PositionPlacementCellView> cells) {
    }

    /**
     * 定位面板的整包数据（`GET .../position/maps/{mapId}`）。
     *
     * `position` 是当前角色在这张图上的位置行；**没有记录时为 `null`**（不是 404——
     * 面板要先能画出图，玩家还没放位时只是"还没站上去"）。`cells` 按行列升序、
     * `placements` 只含生效落位。
     */
    public record PositionMapView(
            PositionMapSummary map,
            java.util.List<PositionMapCellView> cells,
            java.util.List<PositionPlacementView> placements,
            PositionView position) {
    }
}
