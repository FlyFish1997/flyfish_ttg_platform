package com.flyfish.prd.building;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 建筑与落位的传输对象。
 *
 * 与内容 / 上架的 DTO 同一条纪律：**入参里没有 `ownerId`、没有 `status`、没有物化结果**——
 * 归属由服务端按当前登录用户填，落位格子由服务端从模板复制。
 * 调用方只能给"想摆什么、摆在哪"。
 */
public final class BuildingDtos {

    private BuildingDtos() {
    }

    // ---------- 建筑：入参 ----------

    /**
     * 形状里的一格。`rowNo / colNo` 是**相对左上角的局部坐标**（从 0 起）。
     *
     * `cellType / passable / moveCost / effectDesc / isEntrance` 都可空，缺省值在服务端补
     * （见 {@code BuildingService} 的默认常量）——与建图的默认格是同一个理由：
     * 这些是占位默认值，不是规则，等战斗规则定稿后再调。
     */
    public record CellSpec(
            @NotNull Integer rowNo,
            @NotNull Integer colNo,
            @Size(max = 64) String cellType,
            Integer passable,
            Integer moveCost,
            @Size(max = 2000) String effectDesc,
            Integer isEntrance) {
    }

    public record CreateBuildingRequest(
            @NotBlank @Size(max = BuildingEntity.MAX_NAME_LENGTH) String buildingName,
            @Size(max = BuildingEntity.MAX_DESC_LENGTH) String buildingDesc,
            Integer destructible,
            @NotEmpty @Valid List<CellSpec> cells) {
    }

    /**
     * 改建筑：**刻意没有 `cells` 字段**——形状不可改（§7.2）。
     *
     * 不是"先收下再忽略"，而是**这个入参根本不存在**：前端想改形状无从下手，
     * 服务端也不需要写"照旧"的代码。
     */
    public record UpdateBuildingRequest(
            @Size(max = BuildingEntity.MAX_NAME_LENGTH) String buildingName,
            @Size(max = BuildingEntity.MAX_DESC_LENGTH) String buildingDesc,
            Integer destructible) {
    }

    public record ShareRequest(@NotBlank String toUserId) {
    }

    public record TransferRequest(@NotBlank String toUserId) {
    }

    // ---------- 建筑：出参 ----------

    public record BuildingCellView(
            String buildingCellId,
            Integer rowNo,
            Integer colNo,
            String cellType,
            Integer passable,
            Integer moveCost,
            String effectDesc,
            Integer isEntrance,
            String status) {

        public static BuildingCellView of(BuildingCellEntity entity) {
            return new BuildingCellView(entity.getBuildingCellId(), entity.getRowNo(), entity.getColNo(),
                    entity.getCellType(), entity.getPassable(), entity.getMoveCost(), entity.getEffectDesc(),
                    entity.getIsEntrance(), entity.getStatus());
        }
    }

    /** 建筑的元信息（列表用，**不含形状**）。 */
    public record BuildingView(
            String buildingId,
            String ownerId,
            String buildingName,
            String buildingDesc,
            Integer destructible,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        public static BuildingView of(BuildingEntity entity) {
            return new BuildingView(entity.getBuildingId(), entity.getOwnerId(), entity.getBuildingName(),
                    entity.getBuildingDesc(), entity.getDestructible(), entity.getStatus(),
                    entity.getCreatedAt(), entity.getUpdatedAt());
        }
    }

    /**
     * 建筑详情：元信息 + 形状（**同一层平铺**，形状在 `cells` 里）。
     *
     * 刻意不做成 `{building: {...}, cells: [...]}` 的嵌套：这里就是"一个资源 + 它的子集合"，
     * 平铺之后前端与测试都能直接 `data.buildingId` / `data.cells` 取到，少一层解包。
     */
    public record BuildingDetailView(
            String buildingId,
            String ownerId,
            String buildingName,
            String buildingDesc,
            Integer destructible,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            List<BuildingCellView> cells) {

        public static BuildingDetailView of(BuildingEntity entity, List<BuildingCellEntity> cells) {
            return new BuildingDetailView(entity.getBuildingId(), entity.getOwnerId(), entity.getBuildingName(),
                    entity.getBuildingDesc(), entity.getDestructible(), entity.getStatus(),
                    entity.getCreatedAt(), entity.getUpdatedAt(),
                    cells.stream().map(BuildingCellView::of).toList());
        }
    }

    public record BuildingShareView(
            String shareId,
            String buildingId,
            String fromUserId,
            String toUserId,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        public static BuildingShareView of(BuildingShareEntity entity) {
            return new BuildingShareView(entity.getShareId(), entity.getBuildingId(), entity.getFromUserId(),
                    entity.getToUserId(), entity.getStatus(), entity.getCreatedAt(), entity.getUpdatedAt());
        }
    }

    /** 「被授权给我复制」的建筑：授权记录 + 建筑本身。带 `shareId` 方便前端直接撤回。 */
    public record CopyableBuildingView(
            String buildingId,
            String buildingName,
            String buildingDesc,
            String ownerId,
            Integer destructible,
            String status,
            String shareId) {
    }

    // ---------- 落位：入参 ----------

    /**
     * 落位只传建筑 + 左上角坐标，**格子由服务端物化**（§7.2）。
     *
     * 这正是"物化在服务端"最直接的体现：请求体里没有格子，调用方也塞不进来——
     * 想把别的建筑拼进来，得先拿到它的形状，而形状在授权之外拿不到。
     */
    public record PlaceBuildingRequest(
            @NotBlank String buildingId,
            @NotNull Integer originRow,
            @NotNull Integer originCol) {
    }

    // ---------- 落位：出参 ----------

    public record MapBuildingCellView(
            String mapBuildingCellId,
            Integer rowNo,
            Integer colNo,
            String cellType,
            Integer passable,
            Integer moveCost,
            String effectDesc,
            Integer isEntrance,
            String status) {

        public static MapBuildingCellView of(MapBuildingCellEntity entity) {
            return new MapBuildingCellView(entity.getMapBuildingCellId(), entity.getRowNo(), entity.getColNo(),
                    entity.getCellType(), entity.getPassable(), entity.getMoveCost(), entity.getEffectDesc(),
                    entity.getIsEntrance(), entity.getStatus());
        }
    }

    /**
     * 落位视图。
     *
     * `buildingName` / `buildingDesc` 是**冗余带出来**的（§13.3）：落位归地图方，而建筑可以被
     * 转让——前端拿 `buildingId` 去查很可能查不到（那栋楼已经不是他的了），所以名字必须由
     * 后端在落位查询里一并给出，前端才能在地图详情与画布悬浮上显示"这是哪栋楼"。
     */
    public record MapBuildingView(
            String mapBuildingId,
            String mapId,
            String buildingId,
            String buildingName,
            String buildingDesc,
            Integer originRow,
            Integer originCol,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        public static MapBuildingView of(MapBuildingEntity entity, BuildingEntity building) {
            return new MapBuildingView(entity.getMapBuildingId(), entity.getMapId(), entity.getBuildingId(),
                    building.getBuildingName(), building.getBuildingDesc(),
                    entity.getOriginRow(), entity.getOriginCol(), entity.getStatus(),
                    entity.getCreatedAt(), entity.getUpdatedAt());
        }
    }

    /**
     * 落位详情：落位行 + 物化出来的格子（同样平铺）。
     *
     * 落位接口返回它，前端一次就能拿到"摆在哪、整栋有哪些格"——不用再发一次请求。
     * 同样带建筑名与说明（§13.3，理由见 {@link MapBuildingView}）。
     */
    public record MapBuildingDetailView(
            String mapBuildingId,
            String mapId,
            String buildingId,
            String buildingName,
            String buildingDesc,
            Integer originRow,
            Integer originCol,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            List<MapBuildingCellView> cells) {

        public static MapBuildingDetailView of(MapBuildingEntity entity, BuildingEntity building,
                                               List<MapBuildingCellEntity> cells) {
            return new MapBuildingDetailView(entity.getMapBuildingId(), entity.getMapId(),
                    entity.getBuildingId(), building.getBuildingName(), building.getBuildingDesc(),
                    entity.getOriginRow(), entity.getOriginCol(), entity.getStatus(),
                    entity.getCreatedAt(), entity.getUpdatedAt(),
                    cells.stream().map(MapBuildingCellView::of).toList());
        }
    }
}
