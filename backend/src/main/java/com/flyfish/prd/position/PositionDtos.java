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
            LocalDateTime updatedAt) {

        public static PositionView of(PositionEntity entity, boolean insideBuilding) {
            return new PositionView(
                    entity.getPositionId(), entity.getCharacterId(), entity.getMapId(),
                    entity.getRowNo(), entity.getColNo(), entity.getMapBuildingId(),
                    insideBuilding, entity.getStatus(), entity.getEnteredAt(),
                    entity.getCreatedAt(), entity.getUpdatedAt());
        }
    }
}
