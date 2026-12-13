package com.flyfish.prd.map;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 地图与格子的传输对象。
 *
 * 与 {@code ScenarioDtos} / {@code ShelfDtos} 同一条纪律：
 * **入参里没有 `mapId`、没有 `status`**——主键与状态由服务端决定，绝不让调用方声明。
 *
 * 列表与详情分开：地图元信息（{@link MapView}）**不含格子**；格子单独走
 * `GET /api/maps/{id}/cells`。理由与章节列表不带正文同一个：
 * 一张 200×200 的图就是 40000 格，元信息接口带上它纯属自伤。
 *
 * **入参里也没有任何属性表（`T_ATTR_VALUE`）字段**：本期不开放（Q-60 / Q-67）。
 */
public final class MapDtos {

    private MapDtos() {
    }

    // ---------- 建图 ----------

    /**
     * 建图：`chapterId + 名称 + n×m + 类型`。
     *
     * 维度只用 `@NotNull`，**范围不用 `@Min/@Max`**：`@Valid` 失败一律翻成 40000，
     * 而尺寸越界要的是 40005。所以范围判定放在服务层，见
     * {@link MapService}（`1..200` 且 `n×m ≤ 40000`）。
     */
    public record CreateMapRequest(
            @jakarta.validation.constraints.NotBlank String chapterId,

            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = MapDefaults.MAX_NAME_LENGTH) String mapName,

            @jakarta.validation.constraints.NotNull Integer rowCount,

            @jakarta.validation.constraints.NotNull Integer colCount,

            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = MapDefaults.MAX_TYPE_LENGTH) String mapType,

            @jakarta.validation.constraints.Size(max = MapDefaults.MAX_EFFECT_DESC_LENGTH) String effectDesc) {
    }

    // ---------- 改地图属性 ----------

    /**
     * 改名称 / 类型 / 效果说明——**尺寸不可改**。
     *
     * 改尺寸意味着格子要增删，而"删掉的格子上原来有落位建筑怎么办"没有口径
     * （与「建筑形状不可改」是同一条道理：改形状会让已物化的落位与模板不一致）。
     * 所有字段都是可选的：`null` = 不改。显式给空白串 → 40000，而不是静默忽略。
     */
    public record UpdateMapRequest(
            @jakarta.validation.constraints.Size(max = MapDefaults.MAX_NAME_LENGTH) String mapName,

            @jakarta.validation.constraints.Size(max = MapDefaults.MAX_TYPE_LENGTH) String mapType,

            @jakarta.validation.constraints.Size(max = MapDefaults.MAX_EFFECT_DESC_LENGTH) String effectDesc) {
    }

    // ---------- 格子批量 upsert ----------

    /** 批量 upsert 的请求体：`{ "cells": [ ... ] }`。 */
    public record UpsertCellsRequest(
            @jakarta.validation.constraints.NotNull @jakarta.validation.Valid List<CellUpsert> cells) {
    }

    /**
     * 一个格子的写入意图。除行列号外**都是可选的**：
     * `null` = 这一项不改（新建的格子用 {@link MapDefaults} 的默认值）。
     *
     * 行列号用 `@NotNull` 而不是 `@Min(0)`：坐标下界依赖地图尺寸（`0..n-1`），
     * 静态注解表达不了，而且越界要的是 40003 不是 40000，所以放服务层判。
     */
    public record CellUpsert(
            @jakarta.validation.constraints.NotNull Integer rowNo,

            @jakarta.validation.constraints.NotNull Integer colNo,

            String cellType,

            Integer passable,

            Integer moveCost,

            @jakarta.validation.constraints.Size(max = MapDefaults.MAX_EFFECT_DESC_LENGTH) String effectDesc) {
    }

    /** 批量 upsert 的响应：`{ "updated": N }`，N = 本次处理的格子条数（新建的也算）。 */
    public record UpsertCellsResponse(int updated) {
    }

    // ---------- 出参 ----------

    /** 地图元信息，**不含格子**。 */
    public record MapView(
            String mapId,
            String chapterId,
            String mapName,
            Integer rowCount,
            Integer colCount,
            String mapType,
            String effectDesc,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        public static MapView of(MapEntity entity) {
            return new MapView(
                    entity.getMapId(), entity.getChapterId(), entity.getMapName(),
                    entity.getRowCount(), entity.getColCount(), entity.getMapType(),
                    entity.getEffectDesc(), entity.getStatus(),
                    entity.getCreatedAt(), entity.getUpdatedAt());
        }
    }

    public record MapCellView(
            String mapCellId,
            String mapId,
            Integer rowNo,
            Integer colNo,
            String cellType,
            Integer passable,
            Integer moveCost,
            String effectDesc,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        public static MapCellView of(MapCellEntity entity) {
            return new MapCellView(
                    entity.getMapCellId(), entity.getMapId(), entity.getRowNo(), entity.getColNo(),
                    entity.getCellType(), entity.getPassable(), entity.getMoveCost(),
                    entity.getEffectDesc(), entity.getStatus(),
                    entity.getCreatedAt(), entity.getUpdatedAt());
        }
    }

    /**
     * （批次 74 / D94）图上角色标记：地图编辑页画 ◆ 用的最小字段集。
     *
     * 数据源是 `T_CHARACTER_POSITION`（`status = ON_MAP` 的行）+ `T_CHARACTER.character_name`；
     * `rowNo` / `colNo` 理论上不会为空（ON_MAP 行必带坐标），声明成包装类型是照抄
     * 既有 View 的风格——真遇到脏数据由前端按「画不了就跳过」兜底。
     */
    /**
     * 图上角色标记。
     *
     * <p>`portraitUrl`（批次 172）：地图编辑页也用**立绘**画角色，与战役桌面视觉一致。
     * 取值口径与战役桌面同一份判定（{@code CharacterPortraits} 三态 + 默认图兜底），
     * 但地图编辑期没有「战役生效值」，按**角色卡自身**生命值 / 上限判状态。
     */
    public record MapCharacterView(
            String characterId,
            String characterName,
            Integer rowNo,
            Integer colNo,
            String status,
            String portraitUrl) {
    }
}
