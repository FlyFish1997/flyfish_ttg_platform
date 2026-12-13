package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.map.MapCellTypes;
import com.flyfish.prd.map.MapDefaults;
import com.flyfish.prd.map.MapStatuses;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 地图模块的端到端测试（§6）。
 *
 * 覆盖的是**规格里的口径**，不是实现细节：
 * - 6 个端点的路径与权限（写接口只有店家，玩家 40300）；
 * - 建图：章节归属（40402 / 40302）→ 一章一张（40904）→ 尺寸（40005）→ **一次性生成 n×m 格**；
 * - 格子批量 upsert：**存在则更新、不存在则建**（两个分支都真的走到）、坐标越界 40003、
 *   passable / moveCost 非法 40000、整批原子；
 * - 归属：地图编辑权 = 章节归属方（含**剧本转让后归属跟着走**），别人的图一律 40407；
 * - ：**废墟格通行性逐格可选、缺省不可通行**，且移动真的按它判（`ruin` 缺省 → 40009；
 *   `ruin?passable=1` → 能走进去且 `insideBuilding = false`）；
 * - `T_ATTR_VALUE` 没有任何写入口；
 * - 删除地图（批次 158）：**物理删除 + 按表级联清理**（位置行按"离场"处理、不删行），
 *   删完同一章节可重新建图（不再 40904）。
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离：库是同一个 `mvn test` 内共享的。
 */
class MapFlowTest extends AbstractApiTest {

    // ---------- 端点 1：建图 + 端点 4：读格子 ----------

    /** 建图成功，且**格子数 = n×m**，默认值全部来自 {@link MapDefaults}。 */
    @Test
    void shopCanCreateMapAndAllCellsAreGenerated() {
        String token = createShopAndLogin("it_map_new_" + suffix);
        String chapterId = createStandaloneChapter(token, "第一章");

        ResponseEntity<Map> resp = post("/api/maps", Map.of(
                "chapterId", chapterId,
                "mapName", "地牢一层",
                "rowCount", 3,
                "colCount", 4,
                "mapType", "INDOOR",
                "effectDesc", "潮湿，火系 -1"), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> map = data(resp);
        String mapId = map.get("mapId").toString();
        assertThat(map.get("chapterId")).isEqualTo(chapterId);
        assertThat(map.get("mapName")).isEqualTo("地牢一层");
        assertThat(map.get("rowCount")).isEqualTo(3);
        assertThat(map.get("colCount")).isEqualTo(4);
        assertThat(map.get("mapType")).isEqualTo("INDOOR");
        // 建图状态：启用（ENABLE_STATUS 字典）
        assertThat(map.get("status")).isEqualTo(MapStatuses.ENABLED);
        // 元信息接口**不含格子**：3×4=12 格不该出现在这里
        assertThat(map).doesNotContainKey("cells");

        List<Map<String, Object>> cells = dataList(get("/api/maps/" + mapId + "/cells", token));
        assertThat(cells).as("建图必须一次性生成 n×m 个格子").hasSize(12);

        // 按行列升序
        assertThat(cells.stream().map(c -> c.get("rowNo") + "," + c.get("colNo")).toList())
                .containsExactly("0,0", "0,1", "0,2", "0,3",
                        "1,0", "1,1", "1,2", "1,3",
                        "2,0", "2,1", "2,2", "2,3");

        // 默认格：GRASS / passable=1 / moveCost=1 / ENABLED / effectDesc=null
        for (Map<String, Object> cell : cells) {
            assertThat(cell.get("cellType")).isEqualTo(MapCellTypes.GRASS);
            assertThat(cell.get("passable")).isEqualTo(MapDefaults.PASSABLE);
            assertThat(cell.get("moveCost")).isEqualTo(MapDefaults.MOVE_COST);
            assertThat(cell.get("status")).isEqualTo(MapStatuses.ENABLED);
            assertThat(cell.get("effectDesc")).isNull();
        }

        // 落到库里也是 12 行（响应正确不等于数据正确）
        assertThat(countCells(mapId)).isEqualTo(12);
    }

    /** 章节挂在剧本下时，归属看**剧本创建者**（§6「复用 ChapterService.ownerOf」）。 */
    @Test
    void mapCanBeCreatedOnChapterOfOwnScenario() {
        String token = createShopAndLogin("it_map_sc_" + suffix);
        String scenarioId = createScenario(token, "带地图的剧本");
        String chapterId = createChapter(token, scenarioId, 1, "第一章");

        assertThat(createMap(token, chapterId, "剧本里的图", 2, 2)).isNotBlank();
    }

    // ---------- 端点 1：建图的三种拒绝 ----------

    /** 别人的章节 → 40302；不存在的章节 → 40402。 */
    @Test
    void cannotCreateMapOnSomeoneElsesChapter() {
        String owner = createShopAndLogin("it_map_o1_" + suffix);
        String other = createShopAndLogin("it_map_o2_" + suffix);
        String scenarioId = createScenario(owner, "别人的剧本");
        String chapterId = createChapter(owner, scenarioId, 1, "第一章");

        ResponseEntity<Map> asOther = post("/api/maps", Map.of(
                "chapterId", chapterId, "mapName", "插一脚",
                "rowCount", 2, "colCount", 2, "mapType", "INDOOR"), other);

        assertThat(asOther.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(asOther.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());

        ResponseEntity<Map> missing = post("/api/maps", Map.of(
                "chapterId", "it_no_such_chapter", "mapName", "孤儿图",
                "rowCount", 2, "colCount", 2, "mapType", "INDOOR"), owner);

        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missing.getBody().get("code")).isEqualTo(ErrorCode.CHAPTER_NOT_FOUND.code());

        // 两种拒绝都不该留下任何地图行
        assertThat(countMapsOfChapter(chapterId)).isZero();
    }

    /** 一章一张图（`uq_t_map_chapter`）→ 40904。 */
    @Test
    void sameChapterCannotHaveTwoMaps() {
        String token = createShopAndLogin("it_map_dup_" + suffix);
        String chapterId = createStandaloneChapter(token, "只该有一张图");
        createMap(token, chapterId, "第一张", 2, 2);

        ResponseEntity<Map> again = post("/api/maps", Map.of(
                "chapterId", chapterId, "mapName", "第二张",
                "rowCount", 2, "colCount", 2, "mapType", "INDOOR"), token);

        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(again.getBody().get("code")).isEqualTo(ErrorCode.CHAPTER_MAP_EXISTS.code());
        assertThat(countMapsOfChapter(chapterId)).as("冲突不能留下第二张图").isEqualTo(1);
    }

    /** 尺寸 `1..200`，越界 → 40005（含 0 与 201），且**不留半张图**。 */
    @Test
    void mapSizeOutOfRangeIsRejected() {
        String token = createShopAndLogin("it_map_size_" + suffix);

        assertThat(createMapExpectingFailure(token, "it_map_size_a_" + suffix, 201, 1))
                .isEqualTo(ErrorCode.MAP_TOO_LARGE.code());
        assertThat(createMapExpectingFailure(token, "it_map_size_b_" + suffix, 0, 5))
                .isEqualTo(ErrorCode.MAP_TOO_LARGE.code());
        assertThat(createMapExpectingFailure(token, "it_map_size_c_" + suffix, 200, 201))
                .isEqualTo(ErrorCode.MAP_TOO_LARGE.code());
        assertThat(createMapExpectingFailure(token, "it_map_size_d_" + suffix, -1, 10))
                .isEqualTo(ErrorCode.MAP_TOO_LARGE.code());

        // 边界内必须放行：1×1 与 200×1（不用 200×200——那是 4 万行，测试没必要花这个时间）
        String chapter1 = createStandaloneChapter(token, "最小的图");
        assertThat(createMap(token, chapter1, "1×1", 1, 1)).isNotBlank();
        assertThat(countCells(createMap(token, createStandaloneChapter(token, "长条图"), "200×1", 200, 1)))
                .isEqualTo(200);
    }

    /** 尺寸字段缺失是**参数问题**（40000），不是尺寸超限（40005）——两者要能区分。 */
    @Test
    void missingDimensionIsParamInvalidNotTooLarge() {
        String token = createShopAndLogin("it_map_null_" + suffix);
        String chapterId = createStandaloneChapter(token, "缺维度");

        Map<String, Object> body = new HashMap<>();
        body.put("chapterId", chapterId);
        body.put("mapName", "没写行数");
        body.put("rowCount", null);
        body.put("colCount", 2);
        body.put("mapType", "INDOOR");

        ResponseEntity<Map> resp = post("/api/maps", body, token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
        assertThat(countMapsOfChapter(chapterId)).isZero();
    }

    // ---------- 端点 6：格子批量 upsert ----------

    /** **两个分支都走到**：已存在的格被改，缺掉的格被建。响应 `{"updated": N}`。 */
    @Test
    void batchUpsertUpdatesExistingCellsAndCreatesMissingOnes() {
        String token = createShopAndLogin("it_map_up1_" + suffix);
        String chapterId = createStandaloneChapter(token, "upsert");
        String mapId = createMap(token, chapterId, "2×2", 2, 2);

        ResponseEntity<Map> updated = put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 0, "colNo", 0, "cellType", MapCellTypes.OBSTACLE,
                        "passable", 0, "moveCost", 0, "effectDesc", "石墙"),
                Map.of("rowNo", 1, "colNo", 1, "passable", 0))), token);

        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(updated).get("updated")).isEqualTo(2);

        Map<String, Object> wall = cellAt(token, mapId, 0, 0);
        assertThat(wall.get("cellType")).isEqualTo(MapCellTypes.OBSTACLE);
        assertThat(wall.get("passable")).isEqualTo(0);
        assertThat(wall.get("moveCost")).isEqualTo(0);
        assertThat(wall.get("effectDesc")).isEqualTo("石墙");
        // 只给 passable 的条目：其余列不动
        Map<String, Object> corner = cellAt(token, mapId, 1, 1);
        assertThat(corner.get("passable")).isEqualTo(0);
        assertThat(corner.get("cellType")).isEqualTo(MapCellTypes.GRASS);
        assertThat(corner.get("moveCost")).isEqualTo(MapDefaults.MOVE_COST);

        // 造一个"洞"（正常流程下建图已铺满，所以"不存在则建"是兜底路径）：
        // 这条路径必须真的能建回一格，否则接口在数据被外力改过时就不自洽了
        jdbc.update("delete from public.t_map_cell where map_id = ? and row_no = ? and col_no = ?",
                mapId, 0, 1);
        assertThat(countCells(mapId)).isEqualTo(3);

        ResponseEntity<Map> recreated = put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 0, "colNo", 1, "cellType", MapCellTypes.WATER,
                        "passable", 0, "moveCost", 3))), token);

        assertThat(recreated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(recreated).get("updated")).isEqualTo(1);
        assertThat(countCells(mapId)).isEqualTo(4);

        Map<String, Object> water = cellAt(token, mapId, 0, 1);
        assertThat(water.get("cellType")).isEqualTo(MapCellTypes.WATER);
        assertThat(water.get("passable")).isEqualTo(0);
        assertThat(water.get("moveCost")).isEqualTo(3);
        // 新建的行也带默认 status
        assertThat(water.get("status")).isEqualTo(MapStatuses.ENABLED);
    }

    /** 坐标越界 → 40003；且**整批原子**：前面那条合法格子不会被写进去。 */
    @Test
    void cellCoordOutOfRangeIsRejectedAndWholeBatchRollsBack() {
        String token = createShopAndLogin("it_map_up2_" + suffix);
        String mapId = createMap(token, createStandaloneChapter(token, "越界"), "2×2", 2, 2);

        ResponseEntity<Map> tooFar = put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 0, "colNo", 0, "cellType", MapCellTypes.OBSTACLE),
                Map.of("rowNo", 2, "colNo", 0, "cellType", MapCellTypes.OBSTACLE))), token);

        assertThat(tooFar.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(tooFar.getBody().get("code")).isEqualTo(ErrorCode.CELL_COORD_OUT_OF_RANGE.code());
        // 第 1 条虽然合法，但整批回滚——不能留半截状态
        assertThat(cellAt(token, mapId, 0, 0).get("cellType")).isEqualTo(MapCellTypes.GRASS);

        ResponseEntity<Map> negative = put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", -1, "colNo", 0))), token);
        assertThat(negative.getBody().get("code")).isEqualTo(ErrorCode.CELL_COORD_OUT_OF_RANGE.code());

        ResponseEntity<Map> colTooFar = put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 1, "colNo", 2))), token);
        assertThat(colTooFar.getBody().get("code")).isEqualTo(ErrorCode.CELL_COORD_OUT_OF_RANGE.code());
    }

    /**
     * （契约 §59）：建图 / 补建格子的 `move_cost` 默认值取「格类型体力」基础数据；
     * **显式逐格 upsert 仍以请求体为准**（既有优先序不变）。
     */
    @Test
    void batch55CellMoveCostDefaultsComeFromCellTypeStaminaTable() {
        String token = createShopAndLogin("it_map_b55_" + suffix);
        String admin = createUserAndLogin("it_map_b55_admin_" + suffix, Roles.ADMIN);
        try {
            // ① 建图：每格默认类型 GRASS，先把 GRASS 的默认消耗改成 3 → 新图每格 move_cost = 3
            assertThat(put("/api/admin/cell-type-stamina/GRASS",
                    Map.of("staminaCost", 3), admin).getStatusCode()).isEqualTo(HttpStatus.OK);
            String mapId = createMap(token, createStandaloneChapter(token, "表值默认图"), "3×3", 3, 3);
            assertThat(cellAt(token, mapId, 0, 0).get("moveCost")).as("建图取 GRASS 表值").isEqualTo(3);
            assertThat(cellAt(token, mapId, 2, 2).get("moveCost")).isEqualTo(3);

            // ② 补建缺失格：WATER = 3 时，用 cellType=WATER 补建且不给 moveCost → 新格取表值 3
            assertThat(put("/api/admin/cell-type-stamina/WATER",
                    Map.of("staminaCost", 3), admin).getStatusCode()).isEqualTo(HttpStatus.OK);
            jdbc.update("delete from public.t_map_cell where map_id = ? and row_no = ? and col_no = ?",
                    mapId, 1, 1);
            assertThat(put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                    Map.of("rowNo", 1, "colNo", 1, "cellType", MapCellTypes.WATER))), token)
                    .getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(cellAt(token, mapId, 1, 1).get("cellType")).isEqualTo(MapCellTypes.WATER);
            assertThat(cellAt(token, mapId, 1, 1).get("moveCost")).as("补建的格子取 WATER 表值").isEqualTo(3);

            // ③ 显式 moveCost 仍以请求体为准（不改既有优先序）
            assertThat(put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                    Map.of("rowNo", 0, "colNo", 0, "cellType", MapCellTypes.WATER,
                            "moveCost", 7))), token).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(cellAt(token, mapId, 0, 0).get("moveCost")).as("请求体优先").isEqualTo(7);
        } finally {
            // 基础数据是全局共享的：恢复成「八行都无行 = 默认值」，避免污染同库其它用例
            jdbc.update("delete from public.t_cell_type_stamina");
        }
    }

    /** `passable` 只收 0/1；`moveCost ≥ 0`；否则 40000。 */
    @Test
    void cellFieldValidation() {
        String token = createShopAndLogin("it_map_up3_" + suffix);
        String mapId = createMap(token, createStandaloneChapter(token, "字段校验"), "2×2", 2, 2);

        assertThat(put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 0, "colNo", 0, "passable", 2))), token)
                .getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        assertThat(put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 0, "colNo", 0, "passable", -1))), token)
                .getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        assertThat(put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 0, "colNo", 0, "moveCost", -1))), token)
                .getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        // 合法边界值放行
        assertThat(put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 0, "colNo", 0, "passable", 1, "moveCost", 0))), token)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(cellAt(token, mapId, 0, 0).get("moveCost")).isEqualTo(0);
    }

    // ---------- ：被建筑占用的格子不许普通写入（§12.3）----------

    /**
     * 占用格被拒 → **整批 40908**；并且**全或无**：同一批里那格合法格**一格都没被改动**。
     *
     * 这条用例的否证力全在最后那几条"读回默认值"的断言上——
     * 只断言 40908 的话，"先写了一半再报错"的实现照样能通过。
     */
    @Test
    void occupiedCellBlocksTheWholeBatch() {
        String token = createShopAndLogin("it_map_occ_" + suffix);
        String mapId = createMap(token, createStandaloneChapter(token, "有建筑的图"), "3×3", 3, 3);
        String buildingId = newBuilding(token, "酒馆", 1,
                // 形状至少两格：门口 (0,0) + 一格可通行内室 (0,1)。
                // §13.1 起单格（1×1）建筑必然 40006——门口 4 邻里不可能有本形状内的可通行格。
                List.of(shapeCell(0, 0, 1), shapeCell(0, 1, 0)));
        placeBuilding(token, mapId, buildingId, 1, 1);   // 两格形状落在 (1,1) 与 (1,2)：都在 3×3 内

        // ① 只写被占用那一格 → 40908
        ResponseEntity<Map> onlyOccupied = put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 1, "colNo", 1, "cellType", MapCellTypes.WATER))), token);
        assertThat(onlyOccupied.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(onlyOccupied.getBody().get("code")).isEqualTo(ErrorCode.CELL_OCCUPIED_BY_BUILDING.code());

        // ② 一格合法 (0,0) + 一格被占用 (1,1) → 40908，**合法那格一格都没被写**
        ResponseEntity<Map> mixed = put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 0, "colNo", 0, "cellType", MapCellTypes.OBSTACLE,
                        "passable", 0, "moveCost", 0, "effectDesc", "不该被写进去"),
                Map.of("rowNo", 1, "colNo", 1, "cellType", MapCellTypes.WATER))), token);

        assertThat(mixed.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(mixed.getBody().get("code")).isEqualTo(ErrorCode.CELL_OCCUPIED_BY_BUILDING.code());

        Map<String, Object> legal = cellAt(token, mapId, 0, 0);
        assertThat(legal.get("cellType")).as("被拒时一格都不许写").isEqualTo(MapCellTypes.GRASS);
        assertThat(legal.get("passable")).isEqualTo(MapDefaults.PASSABLE);
        assertThat(legal.get("moveCost")).isEqualTo(MapDefaults.MOVE_COST);
        assertThat(legal.get("effectDesc")).isNull();
        // 占用格自己也没被改：物化不动 T_MAP_CELL，所以它还是建图时的 GRASS（若写成功会变 WATER）
        assertThat(cellAt(token, mapId, 1, 1).get("cellType")).isEqualTo(MapCellTypes.GRASS);

        // ③ 没被占用的格子照旧能写（拒绝不能连累正常编辑）
        ResponseEntity<Map> freeCell = put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 0, "colNo", 0, "cellType", MapCellTypes.OBSTACLE, "passable", 0, "moveCost", 0))), token);
        assertThat(freeCell.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(freeCell).get("updated")).isEqualTo(1);
        assertThat(cellAt(token, mapId, 0, 0).get("cellType")).isEqualTo(MapCellTypes.OBSTACLE);

        // ④ 全或无也要盖住"不存在则建"那条路径：先挖掉一格，再用「被占用格」把整批打回，
        //    被挖掉的那格**不许**被悄悄建回来（只回滚更新、放过新建的实现会在这里露馅）
        jdbc.update("delete from public.t_map_cell where map_id = ? and row_no = ? and col_no = ?",
                mapId, 2, 2);
        assertThat(countCells(mapId)).isEqualTo(8);

        ResponseEntity<Map> createBlocked = put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 2, "colNo", 2, "cellType", MapCellTypes.OBSTACLE),
                Map.of("rowNo", 1, "colNo", 1, "cellType", MapCellTypes.WATER))), token);

        assertThat(createBlocked.getBody().get("code")).isEqualTo(ErrorCode.CELL_OCCUPIED_BY_BUILDING.code());
        assertThat(countCells(mapId)).as("被拒时连新建的格子都不许落库").isEqualTo(8);
    }

    /** **已撤下的落位不算占用**（验收口径：让位、对地图零影响）→ 那格照旧能写。 */
    @Test
    void removedPlacementDoesNotOccupyCells() {
        String token = createShopAndLogin("it_map_rem_" + suffix);
        String mapId = createMap(token, createStandaloneChapter(token, "撤下后的图"), "3×3", 3, 3);
        String buildingId = newBuilding(token, "可撤下的酒馆", 1,
                List.of(shapeCell(0, 0, 1), shapeCell(0, 1, 0)));   // 门口 + 内室（§13.1）
        String placementId = placeBuilding(token, mapId, buildingId, 1, 1);

        // 撤下前先证明"同一坐标确实是被占用的"——否则"撤下后能写"可能只是因为占用判定压根没生效
        assertThat(put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 1, "colNo", 1, "cellType", MapCellTypes.WATER))), token)
                .getBody().get("code")).isEqualTo(ErrorCode.CELL_OCCUPIED_BY_BUILDING.code());

        ResponseEntity<Map> removed = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/remove", null, token);
        assertThat(removed.getStatusCode()).as("撤下应当成功：%s", removed.getBody()).isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> write = put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 1, "colNo", 1, "cellType", MapCellTypes.WATER,
                        "passable", 0, "moveCost", 2))), token);

        assertThat(write.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(write).get("updated")).isEqualTo(1);
        Map<String, Object> cell = cellAt(token, mapId, 1, 1);
        assertThat(cell.get("cellType")).isEqualTo(MapCellTypes.WATER);
        assertThat(cell.get("passable")).isEqualTo(0);
        assertThat(cell.get("moveCost")).isEqualTo(2);
    }

    /** **已摧毁的落位仍然算占用**：整栋成了废墟，格子还是"建筑的格子"，只能逐格恢复。 */
    @Test
    void destroyedPlacementStillOccupiesCells() {
        String token = createShopAndLogin("it_map_des_" + suffix);
        String mapId = createMap(token, createStandaloneChapter(token, "被摧毁的图"), "3×3", 3, 3);
        String buildingId = newBuilding(token, "能拆的酒馆", 1,
                List.of(shapeCell(0, 0, 1), shapeCell(0, 1, 0)));   // 门口 + 内室（§13.1）
        String placementId = placeBuilding(token, mapId, buildingId, 1, 1);

        ResponseEntity<Map> destroyed = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/destroy", null, token);
        assertThat(destroyed.getStatusCode()).as("摧毁应当成功：%s", destroyed.getBody()).isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> write = put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 1, "colNo", 1, "cellType", MapCellTypes.GRASS))), token);

        assertThat(write.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(write.getBody().get("code")).isEqualTo(ErrorCode.CELL_OCCUPIED_BY_BUILDING.code());
    }

    /** 占用判定**只对本图**生效：别的图上的落位不该把这张图的同坐标也锁住。 */
    @Test
    void occupancyIsScopedToTheMapWithTheBuilding() {
        String token = createShopAndLogin("it_map_scope_" + suffix);
        String withBuilding = createMap(token, createStandaloneChapter(token, "有建筑的图"), "3×3", 3, 3);
        String withoutBuilding = createMap(token, createStandaloneChapter(token, "没建筑的图"), "3×3", 3, 3);
        String buildingId = newBuilding(token, "只摆在一张图上", 1,
                List.of(shapeCell(0, 0, 1), shapeCell(0, 1, 0)));   // 门口 + 内室（§13.1）
        placeBuilding(token, withBuilding, buildingId, 1, 1);

        assertThat(put("/api/maps/" + withBuilding + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 1, "colNo", 1, "cellType", MapCellTypes.WATER))), token)
                .getBody().get("code")).isEqualTo(ErrorCode.CELL_OCCUPIED_BY_BUILDING.code());

        // 同样的坐标在另一张图上没有落位 → 照旧能写
        assertThat(put("/api/maps/" + withoutBuilding + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 1, "colNo", 1, "cellType", MapCellTypes.WATER))), token)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(cellAt(token, withoutBuilding, 1, 1).get("cellType")).isEqualTo(MapCellTypes.WATER);
    }

    // ---------- 端点 2 / 3 / 5 ----------

    /** 「我的地图」只含我名下章节的地图；元信息**不含格子**。 */
    @Test
    void myMapsListOnlyContainsMine() {
        String mine = createShopAndLogin("it_map_mine_" + suffix);
        String theirs = createShopAndLogin("it_map_theirs_" + suffix);
        String myMapId = createMap(mine, createStandaloneChapter(mine, "我的图"), "我的图", 2, 3);
        String theirMapId = createMap(theirs, createStandaloneChapter(theirs, "别人的图"), "别人的图", 2, 3);

        List<Map<String, Object>> list = dataList(get("/api/maps/mine", mine));

        assertThat(list.stream().map(row -> row.get("mapId").toString()).toList())
                .contains(myMapId).doesNotContain(theirMapId);
        Map<String, Object> one = list.stream()
                .filter(row -> myMapId.equals(row.get("mapId").toString())).findFirst().orElseThrow();
        assertThat(one.get("rowCount")).isEqualTo(2);
        assertThat(one.get("colCount")).isEqualTo(3);
        assertThat(one).doesNotContainKey("cells");
    }

    /** 别人的地图：读元信息 / 读格子 / 改属性 / 写格子**全部 40407**（不是 403）。 */
    @Test
    void otherShopCannotSeeMyMap() {
        String owner = createShopAndLogin("it_map_v1_" + suffix);
        String other = createShopAndLogin("it_map_v2_" + suffix);
        String mapId = createMap(owner, createStandaloneChapter(owner, "私有图"), "私有图", 2, 2);

        ResponseEntity<Map> detail = get("/api/maps/" + mapId, other);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        // 404 而不是 403：403 等于承认"这张图存在"
        assertThat(detail.getBody().get("code")).isEqualTo(ErrorCode.MAP_NOT_FOUND.code());

        assertThat(get("/api/maps/" + mapId + "/cells", other).getBody().get("code"))
                .isEqualTo(ErrorCode.MAP_NOT_FOUND.code());
        assertThat(put("/api/maps/" + mapId, Map.of("mapName", "改名"), other).getBody().get("code"))
                .isEqualTo(ErrorCode.MAP_NOT_FOUND.code());
        assertThat(put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 0, "colNo", 0, "cellType", MapCellTypes.OBSTACLE))), other)
                .getBody().get("code")).isEqualTo(ErrorCode.MAP_NOT_FOUND.code());

        // 不存在的 mapId 也是同一个答案——否则 404/403 的差别就成了一条探测通道
        assertThat(get("/api/maps/it_no_such_map", other).getBody().get("code"))
                .isEqualTo(ErrorCode.MAP_NOT_FOUND.code());

        // 数据没被改动
        assertThat(cellAt(owner, mapId, 0, 0).get("cellType")).isEqualTo(MapCellTypes.GRASS);
    }

    /** 玩家调地图接口（**读写都算**）一律 40300（2026-10-11 起读接口也收紧）。 */
    @Test
    void playerCannotCallMapEndpoints() {
        String shop = createShopAndLogin("it_map_p0_" + suffix);
        String player = createUserAndLogin("it_map_p1_" + suffix, Roles.PLAYER);
        String chapterId = createStandaloneChapter(shop, "店家的章节");
        String mapId = createMap(shop, chapterId, "店家的图", 2, 2);

        ResponseEntity<Map> create = post("/api/maps", Map.of(
                "chapterId", chapterId, "mapName", "玩家想建图",
                "rowCount", 2, "colCount", 2, "mapType", "INDOOR"), player);
        assertThat(create.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(create.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());

        ResponseEntity<Map> update = put("/api/maps/" + mapId, Map.of("mapName", "玩家想改名"), player);
        assertThat(update.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(update.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());

        ResponseEntity<Map> cells = put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 0, "colNo", 0, "cellType", MapCellTypes.OBSTACLE))), player);
        assertThat(cells.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(cells.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());

        // 读接口同样拒玩家：地图是店家专属模块（2026-10-11 收紧，原来是"登录即可 + 非归属方 40407"）
        ResponseEntity<Map> read = get("/api/maps/" + mapId, player);
        assertThat(read.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(read.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());
    }

    /** 改地图属性：名称 / 类型 / 效果说明；显式空白 → 40000。 */
    @Test
    void ownerCanUpdateMapProperties() {
        String token = createShopAndLogin("it_map_upd_" + suffix);
        String mapId = createMap(token, createStandaloneChapter(token, "待改"), "原名", 2, 2);

        ResponseEntity<Map> resp = put("/api/maps/" + mapId, Map.of(
                "mapName", "新名", "mapType", "OUTDOOR", "effectDesc", "露天，视野 +1"), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("mapName")).isEqualTo("新名");
        assertThat(body.get("mapType")).isEqualTo("OUTDOOR");
        assertThat(body.get("effectDesc")).isEqualTo("露天，视野 +1");
        // 尺寸不可改：请求里根本表达不了，原值保持不变
        assertThat(body.get("rowCount")).isEqualTo(2);
        assertThat(body.get("colCount")).isEqualTo(2);

        ResponseEntity<Map> blank = put("/api/maps/" + mapId, Map.of("mapName", "   "), token);
        assertThat(blank.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(blank.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    // ---------- 归属跟着章节走 ----------

    /**
     * 地图编辑权 = **章节归属方**。剧本转让后，章节的归属变成新店主，
     * 所以**地图的编辑权也跟着走**——这条断言不能省：只查"谁建的图"也能通过前一半，
     * 但转让后就会露馅。
     */
    @Test
    void mapOwnershipFollowsChapterOwnerAfterScenarioTransfer() {
        String from = createShopAndLogin("it_map_t1_" + suffix);
        String to = createShopAndLogin("it_map_t2_" + suffix);
        String scenarioId = createScenario(from, "待转让的剧本");
        String chapterId = createChapter(from, scenarioId, 1, "第一章");
        String mapId = createMap(from, chapterId, "随剧本走的图", 2, 2);
        // （契约 §34.2 第 1 行）：章节先发布，剧本才能发布（否则 40930）
        post("/api/chapters/" + chapterId + "/publish", null, from);
        post("/api/scenarios/" + scenarioId + "/publish", null, from);

        ResponseEntity<Map> transfer = post("/api/scenarios/" + scenarioId + "/transfer",
                Map.of("toUserId", userIdOf(to)), from);
        assertThat(transfer.getStatusCode()).isEqualTo(HttpStatus.OK);

        // 新店主看得到、改得动
        assertThat(get("/api/maps/" + mapId, to).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(put("/api/maps/" + mapId, Map.of("mapName", "新店主改名"), to).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        // 原店主立刻失去
        ResponseEntity<Map> asOld = get("/api/maps/" + mapId, from);
        assertThat(asOld.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(asOld.getBody().get("code")).isEqualTo(ErrorCode.MAP_NOT_FOUND.code());
        assertThat(put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 0, "colNo", 0, "cellType", MapCellTypes.OBSTACLE))), from)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        // 转让后「我的地图」里也是新店主的
        assertThat(dataList(get("/api/maps/mine", to)).stream()
                .map(row -> row.get("mapId").toString()).toList()).contains(mapId);
    }

    // ---------- T_ATTR_VALUE：没有写入口 ----------

    /**
     * 地图与格子的战斗数值**本期没有写入口**（Q-60 / Q-67）：走完「建图 + 改地图 + 批量写格子」
     * 全流程，`T_ATTR_VALUE` 里**一行都不该有**地图或格子的记录。
     *
     * 这是**否证性**断言：它不能证明"没有属性接口"，但能证明"没有任何代码路径顺手写了属性"。
     * 接口层面的证据在源码：`map` 包没有属性实体、没有属性端点（全模块 grep `T_ATTR_VALUE` 为空）。
     */
    @Test
    void noAttrValueIsEverWritten() {
        String token = createShopAndLogin("it_map_attr_" + suffix);
        String mapId = createMap(token, createStandaloneChapter(token, "无属性"), "无属性", 2, 2);
        put("/api/maps/" + mapId, Map.of("mapName", "改个名", "effectDesc", "也没属性"), token);

        ResponseEntity<Map> resp = put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 0, "colNo", 0, "cellType", MapCellTypes.OBSTACLE,
                        "passable", 0, "moveCost", 0, "effectDesc", "石墙"))), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(attrRowsOf(mapId)).as("地图不该被写入任何属性值").isZero();

        String anyCellId = cellAt(token, mapId, 0, 0).get("mapCellId").toString();
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_attr_value where owner_id = ?", Integer.class, anyCellId))
                .as("格子不该被写入任何属性值").isZero();
    }

    // ---------- ：废墟格的通行性（F1 / 应用层校验第 37 条）----------
    //
    // 分工（同一契约只留一个最强边界的主 owner）：
    // - **BuildingFlowTest** 自己那两条钉「`ruin` 把哪个值写进 `passable`」（缺省 0 / 显式 1 / 非法 40000，库层断言）；
    // - **这里**钉「写进去之后，移动到底读不读它」——两个端点串起来的**端到端**行为，
    //   顺带把「不算建筑格 ≠ 能走进去」这条分开判的口径逼出来。

    /**
     * `ruin` 缺省（= `passable 0`，F1）之后，这一格**走不进去** → `40009`。
     *
     * ⚠️ 这一格 `cellType = RUINS` 已经**不算建筑格**（§12.4 规则 4），所以拿到的不是
     * 40909/40911 那类建筑错误码，而是"这一格自己不可通行"的 **40009**——
     * 把"不算建筑格"误当成"一定能走"的实现会在这里变红（§16.4 最后一句）。
     */
    @Test
    void ruinedCellDefaultsToImpassableAndCannotBeEntered() {
        RuinsFixture f = newRuinsFixture("it_map_ruin1");

        ruinCell(f.token(), f.mapId(), f.placementId(), 1, 2, null);   // 缺省 = 不可通行

        ResponseEntity<Map> resp = move(f.token(), f.characterId(), f.mapId(), 1, 2);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.TARGET_CELL_NOT_PASSABLE.code());
        assertThat(countPositions(f.characterId(), f.mapId())).as("被拒的移动不留位置行").isZero();
    }

    /**
     * `ruin?passable=1`（逐格可选通行）之后，同一格**能走进去**，且落位时 `insideBuilding = false`
     * ——"可通行"不代表"进了建筑"：这一格是废墟，**不算建筑格**。
     */
    @Test
    void ruinedCellWithPassableOneCanBeWalkedInto() {
        RuinsFixture f = newRuinsFixture("it_map_ruin2");

        ruinCell(f.token(), f.mapId(), f.placementId(), 1, 2, 1);

        ResponseEntity<Map> resp = move(f.token(), f.characterId(), f.mapId(), 1, 2);

        assertThat(resp.getStatusCode()).as("可通行的废墟格应当能走进去：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> view = data(resp);
        assertThat(view.get("rowNo")).isEqualTo(1);
        assertThat(view.get("colNo")).isEqualTo(2);
        assertThat(view.get("insideBuilding")).as("废墟格不算建筑格：踩上去不等于进门").isEqualTo(false);
        assertThat(view.get("mapBuildingId")).isNull();
    }

    /** 端到端场景：一栋 2 格楼摆在 (1,1)——(1,1) 是门、(1,2) 是内室；外加一个 NPC 角色卡。 */
    private record RuinsFixture(String token, String mapId, String placementId, String characterId) {
    }

    private RuinsFixture newRuinsFixture(String loginLabel) {
        String token = createShopAndLogin(loginLabel + "_" + suffix);
        String mapId = createMap(token, createStandaloneChapter(token, "废墟通行性"), "废墟图", 4, 4);
        String buildingId = newBuilding(token, "两格楼", 1,
                List.of(shapeCell(0, 0, 1), shapeCell(0, 1, 0)));
        String placementId = placeBuilding(token, mapId, buildingId, 1, 1);
        return new RuinsFixture(token, mapId, placementId, newNpc(token, "废墟试走"));
    }

    // ---------- 删除地图（批次 158：物理删除 + 自动清理级联）----------

    /**
     * 店家删自己的图：**物理删除**——读接口 40407、「我的地图」不再返回、库里地图行没了，
     * 而且**同一章节能重新建图**（`uq_t_map_chapter` 因为行已删，不再撞 40904）。
     */
    @Test
    void ownerCanDeleteMapAndSameChapterCanBeRecreated() {
        String token = createShopAndLogin("it_map_del1_" + suffix);
        String chapterId = createStandaloneChapter(token, "可删的章节");
        String mapId = createMap(token, chapterId, "待删的图", 2, 2);
        assertThat(dataList(get("/api/maps/mine", token)).stream()
                .map(row -> row.get("mapId").toString()).toList()).contains(mapId);

        ResponseEntity<Map> resp = post("/api/maps/" + mapId + "/delete", null, token);
        assertThat(resp.getStatusCode()).as("删除应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody().get("code")).as("ApiResponse.ok() 的 code 是 0").isEqualTo(0);
        assertThat(resp.getBody().get("data")).as("返回 ApiResponse<Void>").isNull();

        // 读口退化成"图不存在"（与"别人的图"同一个答案，不新增探测通道）
        assertThat(get("/api/maps/" + mapId, token).getBody().get("code"))
                .isEqualTo(ErrorCode.MAP_NOT_FOUND.code());
        assertThat(get("/api/maps/" + mapId + "/cells", token).getBody().get("code"))
                .isEqualTo(ErrorCode.MAP_NOT_FOUND.code());
        // 「我的地图」不再返回它
        assertThat(dataList(get("/api/maps/mine", token)).stream()
                .map(row -> row.get("mapId").toString()).toList()).doesNotContain(mapId);
        // 库里地图行真的没了
        assertThat(countMapsOfChapter(chapterId)).isZero();

        // 同章节可重新建图（不再 40904）
        String recreated = createMap(token, chapterId, "重建的图", 2, 2);
        assertThat(recreated).isNotEqualTo(mapId);
        assertThat(countCells(recreated)).isEqualTo(4);
        assertThat(countCells(mapId)).as("旧图的格子不该复活").isZero();
    }

    /**
     * 级联清理（需求 A 的 6 步）：建筑落位 + 物化格、格增减益挂靠、格子、战役探索记忆全删；
     * 位置行**变 OFF_MAP 且坐标 / 落位 / enteredAt 清空，但行本身保留**（离场不删行）。
     *
     * 每条断言前都先证明**数据真的造出来了**——否则"删空库也能通过"的断言没有否证力。
     * 另外造一张**不该被牵连**的图：级联只作用于被删的那一张。
     */
    @Test
    void deletingMapCascadesItsBuildingsBuffsCellsPositionsAndVisionMemory() {
        String token = createShopAndLogin("it_map_del2_" + suffix);
        String chapterId = createStandaloneChapter(token, "有数据的章节");
        String mapId = createMap(token, chapterId, "有数据的图", 3, 3);
        // 同店家的另一张图：删除不该碰它
        String otherChapterId = createStandaloneChapter(token, "另一张图的章节");
        String otherMapId = createMap(token, otherChapterId, "不该被牵连的图", 2, 2);
        String otherBuilding = newBuilding(token, "另一张图的楼", 1,
                List.of(shapeCell(0, 0, 1), shapeCell(0, 1, 0)));
        String otherPlacement = placeBuilding(token, otherMapId, otherBuilding, 0, 0);

        // ① 建筑落位 + 物化格（两格）
        String buildingId = newBuilding(token, "待清理的酒馆", 1,
                List.of(shapeCell(0, 0, 1), shapeCell(0, 1, 0)));
        String placementId = placeBuilding(token, mapId, buildingId, 1, 1);
        // ② 格增减益挂靠（一个已启用的定义，挂到 (0,0)）
        String buffId = newBuff(token, "待清理的增益");
        String cellId = cellAt(token, mapId, 0, 0).get("mapCellId").toString();
        assertThat(put("/api/maps/" + mapId + "/cells/" + cellId + "/buffs/" + buffId,
                Map.of("durationRounds", 2), token).getStatusCode()).isEqualTo(HttpStatus.OK);
        // ③ 位置行（放一个 NPC 到 (0,0)）
        String npc = newNpc(token, "待离场");
        assertThat(move(token, npc, mapId, 0, 0).getStatusCode()).isEqualTo(HttpStatus.OK);
        // ④ 战役探索记忆（表没有仓储 / 端点，直插一行）
        insertVisionExploredRow("it_camp_" + suffix, mapId, 0, 0);

        // 前置：数据真的造出来了
        assertThat(countCells(mapId)).isEqualTo(9);
        assertThat(countRows("t_map_building", "map_id", mapId)).isEqualTo(1);
        assertThat(countRows("t_map_building_cell", "map_building_id", placementId)).isEqualTo(2);
        assertThat(countRows("t_map_cell_buff", "map_id", mapId)).isEqualTo(1);
        assertThat(countRows("t_campaign_vision_explored", "map_id", mapId)).isEqualTo(1);
        assertThat(countPositions(npc, mapId)).isEqualTo(1);

        assertThat(post("/api/maps/" + mapId + "/delete", null, token).getStatusCode())
                .as("删除应当成功").isEqualTo(HttpStatus.OK);

        // 级联：逐张表清空
        assertThat(countRows("t_map", "map_id", mapId)).as("地图行").isZero();
        assertThat(countCells(mapId)).as("地图格子").isZero();
        assertThat(countRows("t_map_building", "map_id", mapId)).as("建筑落位").isZero();
        assertThat(countRows("t_map_building_cell", "map_building_id", placementId))
                .as("落位物化格").isZero();
        assertThat(countRows("t_map_cell_buff", "map_id", mapId)).as("格增减益挂靠").isZero();
        assertThat(countRows("t_campaign_vision_explored", "map_id", mapId)).as("战役探索记忆").isZero();

        // 位置行：**行保留**，但已离场且坐标 / 落位 / enteredAt 清空
        assertThat(countPositions(npc, mapId)).as("离场不删行").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select status from public.t_character_position where character_id = ? and map_id = ?",
                String.class, npc, mapId)).isEqualTo("OFF_MAP");
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_position where character_id = ? and map_id = ?"
                        + " and (row_no is not null or col_no is not null or map_building_id is not null"
                        + " or entered_at is not null)",
                Integer.class, npc, mapId)).as("坐标 / 落位 / enteredAt 清空").isZero();

        // 另一张图一行不少（级联不外溢）
        assertThat(countCells(otherMapId)).isEqualTo(4);
        assertThat(countRows("t_map_building", "map_id", otherMapId)).isEqualTo(1);
        assertThat(countRows("t_map_building_cell", "map_building_id", otherPlacement)).isEqualTo(2);
        assertThat(countMapsOfChapter(otherChapterId)).isEqualTo(1);
    }

    /**
     * 删除的权限与既有地图写口同一口径：**另一个店家 → 40407**（不是他的图）、**玩家 → 40300**、
     * **不存在的图 → 40407**；本人删过之后**重复删除 → 40407**（删除总是成功，不新增错误码）。
     */
    @Test
    void deletingMapRequiresOwnershipAndIsNotRepeatable() {
        String owner = createShopAndLogin("it_map_del3_" + suffix);
        String otherShop = createShopAndLogin("it_map_del3o_" + suffix);
        String player = createUserAndLogin("it_map_del3p_" + suffix, Roles.PLAYER);
        String chapterId = createStandaloneChapter(owner, "只有店家能删的章节");
        String mapId = createMap(owner, chapterId, "只有店家能删的图", 2, 2);

        // 另一店家 → 40407（不能暴露"图存在"），且图还在
        ResponseEntity<Map> asOther = post("/api/maps/" + mapId + "/delete", null, otherShop);
        assertThat(asOther.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(asOther.getBody().get("code")).isEqualTo(ErrorCode.MAP_NOT_FOUND.code());
        assertThat(countMapsOfChapter(chapterId)).isEqualTo(1);

        // 玩家 → 40300（控制器 SHOP_OR_ADMIN 兜住）
        ResponseEntity<Map> asPlayer = post("/api/maps/" + mapId + "/delete", null, player);
        assertThat(asPlayer.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(asPlayer.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());
        assertThat(countMapsOfChapter(chapterId)).isEqualTo(1);

        // 不存在的图 → 40407
        assertThat(post("/api/maps/it_no_such_map_" + suffix + "/delete", null, owner)
                .getBody().get("code")).isEqualTo(ErrorCode.MAP_NOT_FOUND.code());

        // 本人删除成功；重复删除 → 40407（幂等语义由 40407 表达，不新增错误码）
        assertThat(post("/api/maps/" + mapId + "/delete", null, owner).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        ResponseEntity<Map> again = post("/api/maps/" + mapId + "/delete", null, owner);
        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(again.getBody().get("code")).isEqualTo(ErrorCode.MAP_NOT_FOUND.code());
    }

    // ---------- 辅助 ----------

    private String createStandaloneChapter(String token, String name) {
        ResponseEntity<Map> resp = post("/api/chapters",
                Map.of("chapterName", name + "_" + suffix, "chapterContent", "正文"), token);
        assertThat(resp.getStatusCode()).as("建独立章节应当成功").isEqualTo(HttpStatus.OK);
        return data(resp).get("chapterId").toString();
    }

    private String createScenario(String token, String name) {
        ResponseEntity<Map> resp = post("/api/scenarios",
                Map.of("scenarioName", name + "_" + suffix, "scenarioSummary", "自动化测试创建"), token);
        assertThat(resp.getStatusCode()).as("建剧本应当成功").isEqualTo(HttpStatus.OK);
        return data(resp).get("scenarioId").toString();
    }

    private String createChapter(String token, String scenarioId, int chapterNo, String name) {
        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", chapterNo, "chapterName", name, "chapterContent", "正文"), token);
        assertThat(resp.getStatusCode()).as("建章节应当成功").isEqualTo(HttpStatus.OK);
        return data(resp).get("chapterId").toString();
    }

    private String createMap(String token, String chapterId, String name, int rowCount, int colCount) {
        ResponseEntity<Map> resp = post("/api/maps", Map.of(
                "chapterId", chapterId, "mapName", name,
                "rowCount", rowCount, "colCount", colCount, "mapType", "INDOOR"), token);
        assertThat(resp.getStatusCode()).as("建图应当成功").isEqualTo(HttpStatus.OK);
        return data(resp).get("mapId").toString();
    }

    /** 建图失败用例：返回错误码，并断言库里没留下任何这一章的地图。 */
    private int createMapExpectingFailure(String token, String chapterName, int rowCount, int colCount) {
        String chapterId = createStandaloneChapter(token, chapterName);
        ResponseEntity<Map> resp = post("/api/maps", Map.of(
                "chapterId", chapterId, "mapName", "超限图",
                "rowCount", rowCount, "colCount", colCount, "mapType", "INDOOR"), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(countMapsOfChapter(chapterId)).as("尺寸不合法不能留下地图行").isZero();
        return (Integer) resp.getBody().get("code");
    }

    private Map<String, Object> cellAt(String token, String mapId, int rowNo, int colNo) {
        return dataList(get("/api/maps/" + mapId + "/cells", token)).stream()
                .filter(cell -> Integer.valueOf(rowNo).equals(cell.get("rowNo"))
                        && Integer.valueOf(colNo).equals(cell.get("colNo")))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "地图 " + mapId + " 上找不到格子 (" + rowNo + "," + colNo + ")"));
    }

    /**
     * 建一个建筑（§7）——占用判定要用**真实落位**，不能靠 jdbc 塞几行假装。
     * 用真接口的好处是：万一 building 模块的物化没落进 `T_MAP_BUILDING_CELL`，
     * 这里的 40908 就不会出现，缺陷会当场暴露，而不是被一个假 fixture 掩盖过去。
     */
    private String newBuilding(String token, String name, int destructible, List<Map<String, Object>> cells) {
        ResponseEntity<Map> resp = post("/api/buildings", Map.of(
                "buildingName", name + "_" + suffix,
                "buildingDesc", "地图格子写入限制用例",
                "destructible", destructible,
                "cells", cells), token);
        assertThat(resp.getStatusCode()).as("建建筑应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("buildingId").toString();
    }

    /** 形状里的一格：默认 GRASS / passable=1 / moveCost=1，只区分是否出入口。 */
    private Map<String, Object> shapeCell(int rowNo, int colNo, int isEntrance) {
        return Map.of("rowNo", rowNo, "colNo", colNo, "cellType", MapCellTypes.GRASS,
                "passable", 1, "moveCost", 1, "isEntrance", isEntrance);
    }

    /** 落位（服务端逐格物化）→ 返回 mapBuildingId。 */
    private String placeBuilding(String token, String mapId, String buildingId, int originRow, int originCol) {
        ResponseEntity<Map> resp = post("/api/maps/" + mapId + "/buildings",
                Map.of("buildingId", buildingId, "originRow", originRow, "originCol", originCol), token);
        assertThat(resp.getStatusCode()).as("落位应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("mapBuildingId").toString();
    }

    private int countCells(String mapId) {
        return jdbc.queryForObject("select count(*) from public.t_map_cell where map_id = ?",
                Integer.class, mapId);
    }

    private int countMapsOfChapter(String chapterId) {
        return jdbc.queryForObject("select count(*) from public.t_map where chapter_id = ?",
                Integer.class, chapterId);
    }

    /** 建一条增减益定义（删除地图的挂靠用例需要一个**已启用**的定义；归属 = 调用者）。 */
    private String newBuff(String token, String name) {
        ResponseEntity<Map> resp = post("/api/buffs", Map.of(
                "buffName", name + "_" + suffix,
                "buffDesc", "地图删除用例",
                "buffCategory", "BUFF",
                "effects", List.of(Map.of("effectTarget", "MIND_POINT", "effectValue", 1))), token);
        assertThat(resp.getStatusCode()).as("建增减益应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("buffId").toString();
    }

    /** 冻结表行数（删除级联的"逐张表"对账；表名 / 列名都是本测试自己的字面量）。 */
    private int countRows(String table, String column, String value) {
        return jdbc.queryForObject("select count(*) from public." + table + " where " + column + " = ?",
                Integer.class, value);
    }

    /** 直插一行战役探索记忆（这张表没有仓储 / 端点，删除级联只能这么造前置数据）。 */
    private void insertVisionExploredRow(String campaignId, String mapId, int rowNo, int colNo) {
        jdbc.update("insert into public.t_campaign_vision_explored"
                        + " (explored_id, campaign_id, map_id, row_no, col_no, explored_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                "vis_" + suffix + "_" + rowNo, campaignId, mapId, rowNo, colNo,
                java.time.LocalDateTime.now());
    }

    private int attrRowsOf(String mapId) {
        return jdbc.queryForObject("select count(*) from public.t_attr_value where owner_id = ?",
                Integer.class, mapId);
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    // ---------- 的辅助 ----------

    /**
     * 逐格变废墟（§12.3 的 `ruin` 端点）。此前它带可选 `passable`：
     * `null` = 不传 = 缺省 **0（不可通行）**，`1` = 这一格废墟可以走进去。
     */
    private void ruinCell(String token, String mapId, String placementId,
                          int rowNo, int colNo, Integer passable) {
        String path = "/api/maps/" + mapId + "/buildings/" + placementId
                + "/cells/" + rowNo + "/" + colNo + "/ruin";
        if (passable != null) {
            path = path + "?passable=" + passable;
        }
        ResponseEntity<Map> resp = post(path, null, token);
        assertThat(resp.getStatusCode()).as("逐格变废墟应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    /**
     * 建 NPC 角色卡——位置接口要一张卡，这里只借它的宿主（位置自身的权限在 PositionFlowTest 覆盖）。
     *
     * <p>（批次 158）夹具刻意把体力写成 **0**：地图编辑的「放 / 移」不扣体力、也不因体力不足报
     * `40915`，所以 0 点体力也必须放得进去——`mapCharactersListsOnlyOnMapRowsAndGuardsOwnership`
     * 顺带断言"放完体力仍是 0"（旧口径在这里会直接 `40915`）。
     */
    private String newNpc(String token, String name) {
        ResponseEntity<Map> resp = post("/api/npc-characters",
                Map.of("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token);
        assertThat(resp.getStatusCode()).as("建 NPC 应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        String characterId = data(resp).get("characterId").toString();
        // 批次 158：放 / 移不扣体力，所以夹具刻意把当前体力写成 0（体力列显式写 0）
        jdbc.update("update public.t_character set level = 5, agility = 0,"
                        + " stamina_point = 0, max_stamina_point = 0 where character_id = ?", characterId);
        return characterId;
    }

    private ResponseEntity<Map> move(String token, String characterId, String mapId, int rowNo, int colNo) {
        return put("/api/characters/" + characterId + "/position",
                Map.of("mapId", mapId, "rowNo", rowNo, "colNo", colNo), token);
    }

    private int countPositions(String characterId, String mapId) {
        return jdbc.queryForObject(
                "select count(*) from public.t_character_position where character_id = ? and map_id = ?",
                Integer.class, characterId, mapId);
    }

    // ---------- （D94，契约 §71.2）图上角色标记端点 ----------

    /**
     * 图上角色标记（`GET /api/maps/{mapId}/characters`）：
     * 只有 `ON_MAP` 行出现（放 1 个、离场 1 个、再放 1 个 → 只有 1 行）、
     * 坐标 / 名字正确；别人的图 40407；玩家 40300（权限在控制器 `SHOP_OR_ADMIN`）。
     */
    @Test
    void mapCharactersListsOnlyOnMapRowsAndGuardsOwnership() {
        String token = createShopAndLogin("it_map_chars_" + suffix);
        String otherShop = createShopAndLogin("it_map_chars_o_" + suffix);
        String player = createUserAndLogin("it_map_chars_p_" + suffix, Roles.PLAYER);
        String chapterId = createStandaloneChapter(token, "图上角色");
        String mapId = createMap(token, chapterId, "有人的图", 3, 3);
        String npcA = newNpc(token, "标记A");
        String npcB = newNpc(token, "标记B");

        // 初始为空
        assertThat(dataList(get("/api/maps/" + mapId + "/characters", token))).isEmpty();

        // 放 A 到 (0,0)、B 到 (1,1) → 两行
        assertThat(move(token, npcA, mapId, 0, 0).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(move(token, npcB, mapId, 1, 1).getStatusCode()).isEqualTo(HttpStatus.OK);
        // （批次 158）放 NPC **不扣体力**：夹具刻意给 0 点体力，放上两张卡之后仍是 0
        // （旧口径下这一步会先撞 `40915`）。
        assertThat(jdbc.queryForObject(
                "select stamina_point from public.t_character where character_id = ?", Integer.class, npcA))
                .as("放位不扣体力").isZero();
        List<Map<String, Object>> two = dataList(get("/api/maps/" + mapId + "/characters", token));
        assertThat(two).hasSize(2);
        assertThat(two.stream().map(row -> row.get("characterId")).toList())
                .containsExactlyInAnyOrder(npcA, npcB);
        Map<String, Object> rowA = two.stream()
                .filter(row -> npcA.equals(row.get("characterId"))).findFirst().orElseThrow();
        assertThat(rowA.get("rowNo")).isEqualTo(0);
        assertThat(rowA.get("colNo")).isEqualTo(0);
        assertThat(rowA.get("status")).isEqualTo("ON_MAP");
        assertThat(rowA.get("characterName")).asString().contains("标记A");
        // （批次 172）立绘：地图编辑页用立绘画角色（与战役桌面视觉一致）。
        // 未上传自定义立绘时服务端按默认图兜底，所以这里断言「非空且是图片地址」。
        assertThat(rowA.get("portraitUrl")).asString().isNotBlank();
        assertThat(rowA.get("portraitUrl")).asString().contains(".png");

        // A 离场 → 只剩 B
        assertThat(post("/api/characters/" + npcA + "/position/leave?mapId=" + mapId, null, token)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> one = dataList(get("/api/maps/" + mapId + "/characters", token));
        assertThat(one).hasSize(1);
        assertThat(one.get(0).get("characterId")).isEqualTo(npcB);

        // 别人的图 → 40407（另一店家与玩家都拿不到——玩家在权限层被 SHOP_OR_ADMIN 拦下）
        assertThat(get("/api/maps/" + mapId + "/characters", otherShop).getBody().get("code"))
                .isEqualTo(ErrorCode.MAP_NOT_FOUND.code());
        assertThat(get("/api/maps/" + mapId + "/characters", player).getBody().get("code"))
                .isEqualTo(ErrorCode.FORBIDDEN.code());
    }
}
