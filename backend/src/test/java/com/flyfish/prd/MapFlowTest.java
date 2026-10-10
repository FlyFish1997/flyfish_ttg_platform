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
 * - `T_ATTR_VALUE` 没有任何写入口。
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

        // 默认格：FLOOR / passable=1 / moveCost=1 / ENABLED / effectDesc=null
        for (Map<String, Object> cell : cells) {
            assertThat(cell.get("cellType")).isEqualTo(MapCellTypes.FLOOR);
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
                Map.of("rowNo", 0, "colNo", 0, "cellType", MapCellTypes.WALL,
                        "passable", 0, "moveCost", 0, "effectDesc", "石墙"),
                Map.of("rowNo", 1, "colNo", 1, "passable", 0))), token);

        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(updated).get("updated")).isEqualTo(2);

        Map<String, Object> wall = cellAt(token, mapId, 0, 0);
        assertThat(wall.get("cellType")).isEqualTo(MapCellTypes.WALL);
        assertThat(wall.get("passable")).isEqualTo(0);
        assertThat(wall.get("moveCost")).isEqualTo(0);
        assertThat(wall.get("effectDesc")).isEqualTo("石墙");
        // 只给 passable 的条目：其余列不动
        Map<String, Object> corner = cellAt(token, mapId, 1, 1);
        assertThat(corner.get("passable")).isEqualTo(0);
        assertThat(corner.get("cellType")).isEqualTo(MapCellTypes.FLOOR);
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
                Map.of("rowNo", 0, "colNo", 0, "cellType", MapCellTypes.WALL),
                Map.of("rowNo", 2, "colNo", 0, "cellType", MapCellTypes.WALL))), token);

        assertThat(tooFar.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(tooFar.getBody().get("code")).isEqualTo(ErrorCode.CELL_COORD_OUT_OF_RANGE.code());
        // 第 1 条虽然合法，但整批回滚——不能留半截状态
        assertThat(cellAt(token, mapId, 0, 0).get("cellType")).isEqualTo(MapCellTypes.FLOOR);

        ResponseEntity<Map> negative = put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", -1, "colNo", 0))), token);
        assertThat(negative.getBody().get("code")).isEqualTo(ErrorCode.CELL_COORD_OUT_OF_RANGE.code());

        ResponseEntity<Map> colTooFar = put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                Map.of("rowNo", 1, "colNo", 2))), token);
        assertThat(colTooFar.getBody().get("code")).isEqualTo(ErrorCode.CELL_COORD_OUT_OF_RANGE.code());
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
                Map.of("rowNo", 0, "colNo", 0, "cellType", MapCellTypes.WALL))), other)
                .getBody().get("code")).isEqualTo(ErrorCode.MAP_NOT_FOUND.code());

        // 不存在的 mapId 也是同一个答案——否则 404/403 的差别就成了一条探测通道
        assertThat(get("/api/maps/it_no_such_map", other).getBody().get("code"))
                .isEqualTo(ErrorCode.MAP_NOT_FOUND.code());

        // 数据没被改动
        assertThat(cellAt(owner, mapId, 0, 0).get("cellType")).isEqualTo(MapCellTypes.FLOOR);
    }

    /** 玩家调**任何写接口**都是 40300（在进服务层之前就被挡下）。 */
    @Test
    void playerCannotCallMapWriteEndpoints() {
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
                Map.of("rowNo", 0, "colNo", 0, "cellType", MapCellTypes.WALL))), player);
        assertThat(cells.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(cells.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());

        // 读接口不拦角色，但**不是归属方就看不到**：玩家同样 40407
        assertThat(get("/api/maps/" + mapId, player).getBody().get("code"))
                .isEqualTo(ErrorCode.MAP_NOT_FOUND.code());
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
                Map.of("rowNo", 0, "colNo", 0, "cellType", MapCellTypes.WALL))), from)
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
                Map.of("rowNo", 0, "colNo", 0, "cellType", MapCellTypes.WALL,
                        "passable", 0, "moveCost", 0, "effectDesc", "石墙"))), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(attrRowsOf(mapId)).as("地图不该被写入任何属性值").isZero();

        String anyCellId = cellAt(token, mapId, 0, 0).get("mapCellId").toString();
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_attr_value where owner_id = ?", Integer.class, anyCellId))
                .as("格子不该被写入任何属性值").isZero();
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

    private int countCells(String mapId) {
        return jdbc.queryForObject("select count(*) from public.t_map_cell where map_id = ?",
                Integer.class, mapId);
    }

    private int countMapsOfChapter(String chapterId) {
        return jdbc.queryForObject("select count(*) from public.t_map where chapter_id = ?",
                Integer.class, chapterId);
    }

    private int attrRowsOf(String mapId) {
        return jdbc.queryForObject("select count(*) from public.t_attr_value where owner_id = ?",
                Integer.class, mapId);
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }
}
