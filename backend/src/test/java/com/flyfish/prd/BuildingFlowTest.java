package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 建筑与落位的端到端测试（契约 {@code docs/接口契约.md} §7）。
 *
 * 覆盖三块：
 * 1. **建筑定义**：形状校验（非空 / 坐标不重复 / 至少一个出入口）、形状不可改、启停、转让、授权、复制；
 * 2. **落位**：五条校验（地图归属方、建筑是自己名下、启用、不越界、不与 INTACT 落位重叠） +
 *    **服务端物化**（绝对坐标 = 原点 + 局部坐标、属性与 `is_entrance` 一并复制）；
 * 3. **摧毁 / 撤下**：`destructible=0` → 40906；摧毁把整栋格子降级为废墟且**其余列不动**；
 *    撤下**完全不动格子数据**；两个终态都不再接受摧毁/撤下 → 40902。
 * 4. **判法总纲**（§7.2）：不可见 → 404（`40408`/`40407`），看得见但不许写 → 403（`40302`）——
 *    **读接口与写接口同一套**，落位列表还带物化格子（`data[].cells[]`）。
 * 5. **批次 4**（§12.2 / §12.3）：建筑删除（有生效落位 40907、删后不可见）、被授权者放弃授权、
 *    创建时 `cellType` 必填、逐格废墟 / 恢复（含「已摧毁的落位全格恢复后回到完好」）；
 *    以及 2026-10-11 的放宽——**撤下允许作用在「已摧毁」的落位上**（解掉"有废墟的建筑删不掉"的死路）。
 * 6. **批次 5**（§13.1 / §13.2 / §13.3）：出入口的 **3 条**校验（`40008` 自身可通行 →
 *    `40006` 形状内要有可通行的 4 邻 → `40007` 要有 4 邻在形状外；对角不算相邻）、
 *    重叠范围扩到「完好 ∪ 已摧毁」、落位视图带建筑名与说明。
 *
 * ⚠️ 批次 5 起**"孤零零一格"不再是合法建筑**（§13.1 的第 1、3 条它都过不了→ 先 40008），
 * 所以不关心形状细节的用例统一用 {@code minimalShape()}（门口 + 一格内室）。
 *
 * 有几类事实**权限测试照不到**（比如"摧毁只改 cell_type"、"撤下没删格子"），
 * 所以这里有一批 **jdbc 查库断言**——那些才是它们的真凭据。摧毁后的 `RUINS` 与撤下后的
 * `cells` 现在**另有接口层的证据**（落位列表带 `cells`），两层都留着。
 */
class BuildingFlowTest extends AbstractApiTest {

    // ==================== 建筑：建 ====================

    @Test
    void createBuildingStoresShapeAndServerSideOwner() {
        String token = createShopAndLogin("it_bd1_" + suffix);

        ResponseEntity<Map> resp = post("/api/buildings", Map.of(
                "buildingName", "临街酒馆",
                "buildingDesc", "两层，一楼是门厅",
                "destructible", 1,
                "cells", List.of(cell(0, 0, 1), cell(0, 1, 0), cell(1, 0, 0))), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> building = data(resp);
        String buildingId = building.get("buildingId").toString();
        // owner 由服务端按当前登录用户填，不是请求里给的
        assertThat(building.get("ownerId")).isEqualTo(uidOf(token));
        assertThat(building.get("status")).isEqualTo("ENABLED");
        assertThat(building.get("destructible")).isEqualTo(1);

        List<Map<String, Object>> cells = nestedList(resp, "cells");
        assertThat(cells).hasSize(3);
        assertThat(cells.stream().filter(c -> Integer.valueOf(1).equals(c.get("isEntrance"))).count())
                .as("出入口标记必须被保留").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_building_cell where building_id = ?",
                Integer.class, buildingId)).isEqualTo(3);
    }

    /** 契约：形状至少要有一个出入口，否则 40002。 */
    @Test
    void createBuildingWithoutEntranceIs40002() {
        String token = createShopAndLogin("it_bd2_" + suffix);

        ResponseEntity<Map> resp = post("/api/buildings", Map.of(
                "buildingName", "没有门的房子", "cells", List.of(cell(0, 0, 0), cell(0, 1, 0))), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.BUILDING_NEEDS_ENTRANCE.code());
    }

    @Test
    void createBuildingWithEmptyShapeIs40000() {
        String token = createShopAndLogin("it_bd3_" + suffix);

        ResponseEntity<Map> resp = post("/api/buildings", Map.of(
                "buildingName", "空形状", "cells", List.of()), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    @Test
    void createBuildingWithDuplicateLocalCoordIs40000() {
        String token = createShopAndLogin("it_bd4_" + suffix);

        ResponseEntity<Map> resp = post("/api/buildings", Map.of(
                "buildingName", "坐标重复",
                "cells", List.of(cell(0, 0, 1), cell(0, 0, 0))), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    @Test
    void createBuildingWithNegativeLocalCoordIs40000() {
        String token = createShopAndLogin("it_bd5_" + suffix);

        ResponseEntity<Map> resp = post("/api/buildings", Map.of(
                "buildingName", "负坐标",
                "cells", List.of(cell(0, 0, 1), cell(-1, 0, 0))), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    @Test
    void playerCannotCreateBuilding() {
        String token = createUserAndLogin("it_bd6_" + suffix, Roles.PLAYER);

        ResponseEntity<Map> resp = post("/api/buildings", Map.of(
                "buildingName", "玩家的房子", "cells", minimalShape()), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());
    }

    // ==================== 建筑：改 / 启停 ====================

    /**
     * **形状不可改**（§7.2）：PUT 只改名称 / 说明 / 可摧毁。
     * 请求里就算带了 `cells`，形状也必须一格不变——这里用查库断言钉住。
     */
    @Test
    void updateChangesOnlyNameDescDestructibleShapeUntouched() {
        String token = createShopAndLogin("it_bd7_" + suffix);
        String buildingId = newBuilding(token, "旧名", 1, List.of(cell(0, 0, 1), cell(0, 1, 0)));

        ResponseEntity<Map> resp = put("/api/buildings/" + buildingId, Map.of(
                "buildingName", "新名",
                "buildingDesc", "新说明",
                "destructible", 0,
                "cells", List.of(cell(0, 0, 1), cell(0, 1, 0), cell(1, 1, 0))), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("buildingName")).isEqualTo("新名");
        assertThat(data(resp).get("destructible")).isEqualTo(0);

        // 形状没变：还是 2 格，且没有出现 (1,1)
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_building_cell where building_id = ?",
                Integer.class, buildingId)).as("形状不能被 PUT 改掉").isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_building_cell where building_id = ? and row_no = 1 and col_no = 1",
                Integer.class, buildingId)).isEqualTo(0);

        List<Map<String, Object>> cells = nestedList(get("/api/buildings/" + buildingId, token), "cells");
        assertThat(cells).hasSize(2);
    }

    /** 停用的建筑**不能被摆放** → 40902；重新启用之后又能摆了。 */
    @Test
    void disabledBuildingCannotBePlaced() {
        String token = createShopAndLogin("it_bd8_" + suffix);
        String buildingId = newBuilding(token, "停用楼", minimalShape());
        String mapId = newMap(token, 3, 3);

        ResponseEntity<Map> disabled = post("/api/buildings/" + buildingId + "/disable", null, token);
        assertThat(data(disabled).get("status")).isEqualTo("DISABLED");

        ResponseEntity<Map> rejected = post("/api/maps/" + mapId + "/buildings",
                Map.of("buildingId", buildingId, "originRow", 0, "originCol", 0), token);
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(rejected.getBody().get("code")).isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());

        ResponseEntity<Map> enabled = post("/api/buildings/" + buildingId + "/enable", null, token);
        assertThat(data(enabled).get("status")).isEqualTo("ENABLED");
        placeBuilding(token, mapId, buildingId, 0, 0);
    }

    // ==================== 落位：物化 ====================

    /**
     * **物化在服务端做**：绝对坐标 = 原点 + 局部坐标；属性（cell_type / passable / move_cost /
     * effect_desc）与 `is_entrance` 从模板逐格复制。
     *
     * 请求体里只有建筑 id 与原点，格子一格都没传——这就是"物化在服务端"的证据。
     *
     * 门口用 `WATER`（`passable=1`）：§13.1 第 3 条要求**出入口自身可通行**，
     * 所以门口不能再是 `passable=0` 的墙；两种 `cell_type` 仍然不同，
     * 逐列断言照样能证明"每一列都是照抄模板、不是重新生成的默认值"（尤其 `move_cost=3`）。
     */
    @Test
    void placementMaterializesAbsoluteCellsFromTemplate() {
        String token = createShopAndLogin("it_bd9_" + suffix);
        String buildingId = newBuilding(token, "带涉水门口的门厅", 1, List.of(
                Map.of("rowNo", 0, "colNo", 0, "cellType", "WATER", "passable", 1, "moveCost", 3,
                        "effectDesc", "涉水门口", "isEntrance", 1),
                Map.of("rowNo", 0, "colNo", 1, "cellType", "FLOOR", "passable", 1, "moveCost", 2,
                        "effectDesc", "门厅", "isEntrance", 0)));
        String mapId = newMap(token, 5, 5);

        ResponseEntity<Map> resp = post("/api/maps/" + mapId + "/buildings",
                Map.of("buildingId", buildingId, "originRow", 1, "originCol", 2), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> placement = data(resp);
        String placementId = placement.get("mapBuildingId").toString();
        assertThat(placement.get("status")).isEqualTo("INTACT");
        assertThat(placement.get("originRow")).isEqualTo(1);
        assertThat(placement.get("originCol")).isEqualTo(2);

        List<Map<String, Object>> cells = nestedList(resp, "cells");
        assertThat(cells).hasSize(2);
        // 绝对坐标 = 原点(1,2) + 局部
        assertThat(cells).extracting(c -> c.get("rowNo") + ":" + c.get("colNo"))
                .containsExactlyInAnyOrder("1:2", "1:3");

        // 属性从模板复制（落库口径，逐列断言）
        assertThat(jdbc.queryForObject(
                "select cell_type from public.t_map_building_cell where map_building_id = ? and row_no = 1 and col_no = 2",
                String.class, placementId)).isEqualTo("WATER");
        assertThat(jdbc.queryForObject(
                "select passable from public.t_map_building_cell where map_building_id = ? and row_no = 1 and col_no = 2",
                Integer.class, placementId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select move_cost from public.t_map_building_cell where map_building_id = ? and row_no = 1 and col_no = 2",
                Integer.class, placementId)).isEqualTo(3);
        assertThat(jdbc.queryForObject(
                "select effect_desc from public.t_map_building_cell where map_building_id = ? and row_no = 1 and col_no = 2",
                String.class, placementId)).isEqualTo("涉水门口");
        // is_entrance 一并复制
        assertThat(jdbc.queryForObject(
                "select is_entrance from public.t_map_building_cell where map_building_id = ? and row_no = 1 and col_no = 2",
                Integer.class, placementId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select is_entrance from public.t_map_building_cell where map_building_id = ? and row_no = 1 and col_no = 3",
                Integer.class, placementId)).isEqualTo(0);
        assertThat(jdbc.queryForObject(
                "select move_cost from public.t_map_building_cell where map_building_id = ? and row_no = 1 and col_no = 3",
                Integer.class, placementId)).isEqualTo(2);

        // 落位行只有一行，且物化出 2 格
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_map_building where map_id = ? and building_id = ?",
                Integer.class, mapId, buildingId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_map_building_cell where map_building_id = ?",
                Integer.class, placementId)).isEqualTo(2);
    }

    /**
     * 落位列表接口能读到刚落的那一栋，**并且带着它的物化格子 `cells`**（§7.1）。
     *
     * 这条是物化层唯一的接口读出口：没有 `cells`，前端与验证者只能直接查库。
     */
    @Test
    void placementListShowsPlacedBuildingWithMaterializedCells() {
        String token = createShopAndLogin("it_bd10_" + suffix);
        String buildingId = newBuilding(token, "列表楼", minimalShape());
        String mapId = newMap(token, 3, 3);
        // 形状是 1×2（门口在左），摆在 (2,1)：北边留一行、东边留一列，正好不越界
        String placementId = placeBuilding(token, mapId, buildingId, 2, 1);

        List<Map<String, Object>> list = dataList(get("/api/maps/" + mapId + "/buildings", token));

        assertThat(list).extracting(row -> row.get("mapBuildingId").toString()).contains(placementId);
        Map<String, Object> row = list.stream()
                .filter(r -> placementId.equals(r.get("mapBuildingId")))
                .findFirst().orElseThrow();
        assertThat(row.get("status")).isEqualTo("INTACT");
        assertThat(row.get("buildingId")).isEqualTo(buildingId);

        List<Map<String, Object>> cells = cellsOf(row);
        assertThat(cells).hasSize(2);
        assertThat(cells).extracting(c -> c.get("rowNo") + ":" + c.get("colNo"))
                .containsExactlyInAnyOrder("2:1", "2:2");
        assertThat(cells).extracting(c -> c.get("cellType")).containsOnly("FLOOR");
        // 出入口标记跟着物化格走到绝对坐标 (2,1)
        Map<String, Object> entrance = cells.stream()
                .filter(c -> Integer.valueOf(1).equals(c.get("isEntrance")))
                .findFirst().orElseThrow();
        assertThat(entrance.get("rowNo")).isEqualTo(2);
        assertThat(entrance.get("colNo")).isEqualTo(1);
    }

    // ==================== 落位：校验 ====================

    /** 校验①：目标地图**只对归属方可见** → 非归属方拿到 40407（不是 403，见 §7.2 的口径裁定）。 */
    @Test
    void placementRequiresMapOwner() {
        String owner = createShopAndLogin("it_bd11a_" + suffix);
        String other = createShopAndLogin("it_bd11b_" + suffix);
        String buildingId = newBuilding(other, "别人家的楼", minimalShape());
        String mapId = newMap(owner, 3, 3);

        ResponseEntity<Map> resp = post("/api/maps/" + mapId + "/buildings",
                Map.of("buildingId", buildingId, "originRow", 0, "originCol", 0), other);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.MAP_NOT_FOUND.code());
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_map_building where map_id = ?",
                Integer.class, mapId)).as("校验失败不能留下落位").isEqualTo(0);
    }

    /** 校验②之一：建筑**对我不可见** → 40408（不可见一律 404）。 */
    @Test
    void cannotPlaceInvisibleBuildingIs40408() {
        String mine = createShopAndLogin("it_bd12a_" + suffix);
        String theirs = createShopAndLogin("it_bd12b_" + suffix);
        String theirBuilding = newBuilding(theirs, "没分享给我的楼", minimalShape());
        String myMap = newMap(mine, 3, 3);

        ResponseEntity<Map> resp = post("/api/maps/" + myMap + "/buildings",
                Map.of("buildingId", theirBuilding, "originRow", 0, "originCol", 0), mine);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.BUILDING_NOT_FOUND.code());
    }

    /**
     * 校验②之二：建筑**对我可见但不是我的**（我拿到了复制授权却跳过复制直接摆）→ 40302。
     *
     * 与上一条成对：差别只在"看不看得见"，返回码就从 404 变成 403。
     */
    @Test
    void placingVisibleButNotOwnedBuildingIs40302() {
        String mine = createShopAndLogin("it_bd12c_" + suffix);
        String theirs = createShopAndLogin("it_bd12d_" + suffix);
        String theirBuilding = newBuilding(theirs, "授权给我复制的楼", minimalShape());
        shareBuilding(theirs, theirBuilding, mine);
        String myMap = newMap(mine, 3, 3);

        ResponseEntity<Map> resp = post("/api/maps/" + myMap + "/buildings",
                Map.of("buildingId", theirBuilding, "originRow", 0, "originCol", 0), mine);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());

        // 先复制成自己的，就能摆了
        String copied = copyBuilding(mine, theirBuilding);
        placeBuilding(mine, myMap, copied, 0, 0);
    }

    /** 校验④：越界 → 40004（超右边界与负原点都算越界）。 */
    @Test
    void placementOutOfBoundsIs40004() {
        String token = createShopAndLogin("it_bd13_" + suffix);
        String buildingId = newBuilding(token, "两格宽", List.of(cell(0, 0, 1), cell(0, 1, 0)));
        String mapId = newMap(token, 3, 3);

        ResponseEntity<Map> beyond = post("/api/maps/" + mapId + "/buildings",
                Map.of("buildingId", buildingId, "originRow", 0, "originCol", 2), token);
        assertThat(beyond.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(beyond.getBody().get("code")).isEqualTo(ErrorCode.PLACEMENT_OUT_OF_BOUNDS.code());

        ResponseEntity<Map> negative = post("/api/maps/" + mapId + "/buildings",
                Map.of("buildingId", buildingId, "originRow", -1, "originCol", 0), token);
        assertThat(negative.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(negative.getBody().get("code")).isEqualTo(ErrorCode.PLACEMENT_OUT_OF_BOUNDS.code());
    }

    /** 校验⑤：与同地图上 INTACT 的落位重叠 → 40905；不重叠则允许。 */
    @Test
    void placementOverlappingIntactIs40905() {
        String token = createShopAndLogin("it_bd14_" + suffix);
        String buildingId = newBuilding(token, "横向两格", List.of(cell(0, 0, 1), cell(0, 1, 0)));
        String mapId = newMap(token, 3, 3);
        placeBuilding(token, mapId, buildingId, 0, 0);

        ResponseEntity<Map> overlap = post("/api/maps/" + mapId + "/buildings",
                Map.of("buildingId", buildingId, "originRow", 0, "originCol", 1), token);
        assertThat(overlap.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(overlap.getBody().get("code")).isEqualTo(ErrorCode.PLACEMENT_OVERLAPS.code());

        // 不重叠：下一行随便摆
        placeBuilding(token, mapId, buildingId, 1, 0);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_map_building where map_id = ?",
                Integer.class, mapId)).isEqualTo(2);
    }

    /** 重叠只看 INTACT：**撤下之后原位可以重新摆**（撤下 = 让位）。 */
    @Test
    void removedPlacementFreesItsSpot() {
        String token = createShopAndLogin("it_bd15_" + suffix);
        String buildingId = newBuilding(token, "可撤下的楼", minimalShape());
        String mapId = newMap(token, 3, 3);
        String placementId = placeBuilding(token, mapId, buildingId, 0, 0);

        post("/api/maps/" + mapId + "/buildings/" + placementId + "/remove", null, token);

        placeBuilding(token, mapId, buildingId, 0, 0);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_map_building where map_id = ?",
                Integer.class, mapId)).isEqualTo(2);
    }

    /** 地图不存在 → 40407；建筑不存在 → 40408。 */
    @Test
    void placementMissingMapOrBuildingIs404() {
        String token = createShopAndLogin("it_bd16_" + suffix);
        String buildingId = newBuilding(token, "正常楼", minimalShape());
        String mapId = newMap(token, 3, 3);

        ResponseEntity<Map> noMap = post("/api/maps/it_no_such_map_" + suffix + "/buildings",
                Map.of("buildingId", buildingId, "originRow", 0, "originCol", 0), token);
        assertThat(noMap.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(noMap.getBody().get("code")).isEqualTo(ErrorCode.MAP_NOT_FOUND.code());

        ResponseEntity<Map> noBuilding = post("/api/maps/" + mapId + "/buildings",
                Map.of("buildingId", "it_no_such_building_" + suffix, "originRow", 0, "originCol", 0), token);
        assertThat(noBuilding.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(noBuilding.getBody().get("code")).isEqualTo(ErrorCode.BUILDING_NOT_FOUND.code());
    }

    /** 玩家不能调落位写接口 → 40300。 */
    @Test
    void playerCannotCallPlacementWrites() {
        String player = createUserAndLogin("it_bd17_" + suffix, Roles.PLAYER);

        ResponseEntity<Map> place = post("/api/maps/it_map_" + suffix + "/buildings",
                Map.of("buildingId", "x", "originRow", 0, "originCol", 0), player);
        assertThat(place.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(place.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());

        ResponseEntity<Map> destroy = post("/api/maps/it_map_" + suffix + "/buildings/p/destroy", null, player);
        assertThat(destroy.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(destroy.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());
    }

    // ==================== 摧毁 / 撤下 ====================

    /**
     * 摧毁：`INTACT → DESTROYED`，该落位**所有格子的 `cell_type` 改 RUINS**，
     * **其余列（passable / move_cost / effect_desc / is_entrance）一概不动**（Q-62 未定，不猜）。
     *
     * 门口用 `WATER`（`passable=1`）满足 §13.1 第 3 条；`move_cost=7` 是特有值，
     * 这样"摧毁没把它顺手重置"才验得出来。
     */
    @Test
    void destroyTurnsAllCellsToRuinsAndKeepsOtherColumns() {
        String token = createShopAndLogin("it_bd18_" + suffix);
        String buildingId = newBuilding(token, "能拆的楼", 1, List.of(
                Map.of("rowNo", 0, "colNo", 0, "cellType", "WATER", "passable", 1, "moveCost", 7,
                        "effectDesc", "涉水门口", "isEntrance", 1),
                Map.of("rowNo", 0, "colNo", 1, "cellType", "FLOOR", "passable", 1, "moveCost", 3,
                        "effectDesc", "大厅", "isEntrance", 0)));
        String mapId = newMap(token, 4, 4);
        String placementId = placeBuilding(token, mapId, buildingId, 1, 1);

        ResponseEntity<Map> resp = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/destroy", null, token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("status")).isEqualTo("DESTROYED");
        assertThat(jdbc.queryForObject(
                "select status from public.t_map_building where map_building_id = ?",
                String.class, placementId)).isEqualTo("DESTROYED");

        // 整栋 2 格全变废墟
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_map_building_cell where map_building_id = ? and cell_type = 'RUINS'",
                Integer.class, placementId)).isEqualTo(2);
        // 其余列不动
        assertThat(jdbc.queryForObject(
                "select passable from public.t_map_building_cell where map_building_id = ? and row_no = 1 and col_no = 1",
                Integer.class, placementId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select move_cost from public.t_map_building_cell where map_building_id = ? and row_no = 1 and col_no = 1",
                Integer.class, placementId)).isEqualTo(7);
        assertThat(jdbc.queryForObject(
                "select move_cost from public.t_map_building_cell where map_building_id = ? and row_no = 1 and col_no = 2",
                Integer.class, placementId)).isEqualTo(3);
        assertThat(jdbc.queryForObject(
                "select effect_desc from public.t_map_building_cell where map_building_id = ? and row_no = 1 and col_no = 2",
                String.class, placementId)).isEqualTo("大厅");
        assertThat(jdbc.queryForObject(
                "select is_entrance from public.t_map_building_cell where map_building_id = ? and row_no = 1 and col_no = 1",
                Integer.class, placementId)).isEqualTo(1);

        // **接口层**也要看得见废墟：落位列表带着物化格子（§7.1 新口径），全是 RUINS
        Map<String, Object> listed = placementRow(token, mapId, placementId);
        assertThat(listed.get("status")).isEqualTo("DESTROYED");
        assertThat(cellsOf(listed)).hasSize(2);
        assertThat(cellsOf(listed)).extracting(c -> c.get("cellType")).containsOnly("RUINS");
    }

    /** `destructible=0` 的建筑不能被摧毁 → 40906，且状态保持 INTACT、格子不降级。 */
    @Test
    void destroyNonDestructibleBuildingIs40906() {
        String token = createShopAndLogin("it_bd19_" + suffix);
        String buildingId = newBuilding(token, "不可摧毁的楼", 0, minimalShape());
        String mapId = newMap(token, 3, 3);
        String placementId = placeBuilding(token, mapId, buildingId, 0, 0);

        ResponseEntity<Map> resp = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/destroy", null, token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.BUILDING_NOT_DESTRUCTIBLE.code());
        assertThat(jdbc.queryForObject(
                "select status from public.t_map_building where map_building_id = ?",
                String.class, placementId)).isEqualTo("INTACT");
        assertThat(jdbc.queryForObject(
                "select cell_type from public.t_map_building_cell where map_building_id = ? and row_no = 0 and col_no = 0",
                String.class, placementId)).isEqualTo("FLOOR");
    }

    /**
     * 撤下：`INTACT → REMOVED`，**完全不动格子数据**。
     *
     * 「露出地图底色」在数据上的两层含义：① 落位状态是 REMOVED（读取时不再采用，跨表决策 29）；
     * ② 地图自己的格子（T_MAP_CELL）从头到尾没被落位改过。**查库与走接口各验一遍**：
     * 落位列表（带 `cells`）证明格子还在、还是 FLOOR，map 的格子接口给出合成底色所需的底图。
     * 撤下之后它自己就是终态：再撤一次、或撤下后摧毁，都 40902。
     * （**已摧毁**的落位现在也允许撤下，见 `removeDestroyedPlacementIsAllowed`。）
     */
    @Test
    void removeLeavesCellsUntouchedAndExposesMapBackground() {
        String token = createShopAndLogin("it_bd20_" + suffix);
        String buildingId = newBuilding(token, "可撤下的楼", 1, List.of(cell(0, 0, 1), cell(0, 1, 0)));
        String mapId = newMap(token, 4, 4);
        String placementId = placeBuilding(token, mapId, buildingId, 2, 2);

        ResponseEntity<Map> resp = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/remove", null, token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("status")).isEqualTo("REMOVED");

        // 格子一行都没删、一列都没改
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_map_building_cell where map_building_id = ?",
                Integer.class, placementId)).isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_map_building_cell where map_building_id = ? and cell_type = 'FLOOR'",
                Integer.class, placementId)).isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select is_entrance from public.t_map_building_cell where map_building_id = ? and row_no = 2 and col_no = 2",
                Integer.class, placementId)).isEqualTo(1);

        // 地图底色（T_MAP_CELL）没被落位动过
        assertThat(jdbc.queryForObject(
                "select cell_type from public.t_map_cell where map_id = ? and row_no = 2 and col_no = 2",
                String.class, mapId)).isEqualTo("FLOOR");

        // **接口层**：落位列表里这一项是 REMOVED，`cells` 一格没少、仍是 FLOOR
        // （"露出地图底色"由读取端按状态合成——底色来自 map 的格子接口，见下一条断言）
        Map<String, Object> listed = placementRow(token, mapId, placementId);
        assertThat(listed.get("status")).isEqualTo("REMOVED");
        assertThat(cellsOf(listed)).hasSize(2);
        assertThat(cellsOf(listed)).extracting(c -> c.get("cellType")).containsOnly("FLOOR");
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_map_building_cell where map_building_id = ?",
                Integer.class, placementId)).isEqualTo(2);

        // 底色由 **map 模块的格子接口**给出：那一格仍是 FLOOR（跨表决策 29 的合成材料）
        Map<String, Object> background = dataList(get("/api/maps/" + mapId + "/cells", token)).stream()
                .filter(c -> Integer.valueOf(2).equals(c.get("rowNo")) && Integer.valueOf(2).equals(c.get("colNo")))
                .findFirst().orElseThrow();
        assertThat(background.get("cellType")).as("撤下后露出的底色").isEqualTo("FLOOR");

        // 终态：重复撤下 → 40902
        ResponseEntity<Map> again = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/remove", null, token);
        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(again.getBody().get("code")).isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());

        // 终态：撤下之后再摧毁也 → 40902
        ResponseEntity<Map> destroyAfterRemove = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/destroy", null, token);
        assertThat(destroyAfterRemove.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(destroyAfterRemove.getBody().get("code")).isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());
    }

    /**
     * **撤下允许作用在「已摧毁」的落位上**（2026-10-11 放宽）：撤下 = 让位，废墟也该能清掉。
     *
     * 放宽之前只允许完好，于是"被打成废墟的建筑"既删不掉（40907 把已摧毁也算生效落位）
     * 也撤不掉（40902）——这条与 `destroyedPlacementCanBeRemovedSoBuildingBecomesDeletable`
     * 一起把新语义钉住。
     */
    @Test
    void removeDestroyedPlacementIsAllowed() {
        String token = createShopAndLogin("it_bd53_" + suffix);
        String buildingId = newBuilding(token, "废墟也能撤下", 1, List.of(cell(0, 0, 1), cell(0, 1, 0)));
        String mapId = newMap(token, 3, 3);
        String placementId = placeBuilding(token, mapId, buildingId, 0, 0);
        post("/api/maps/" + mapId + "/buildings/" + placementId + "/destroy", null, token);

        ResponseEntity<Map> resp = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/remove", null, token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("status")).isEqualTo("REMOVED");
        assertThat(jdbc.queryForObject("select status from public.t_map_building where map_building_id = ?",
                String.class, placementId)).isEqualTo("REMOVED");
        // 撤下不动格子数据：两格照样是废墟
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_map_building_cell where map_building_id = ?",
                Integer.class, placementId)).isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_map_building_cell where map_building_id = ? and cell_type = 'RUINS'",
                Integer.class, placementId)).isEqualTo(2);
        // 接口层：列表里是 REMOVED，cells 还在
        Map<String, Object> listed = placementRow(token, mapId, placementId);
        assertThat(listed.get("status")).isEqualTo("REMOVED");
        assertThat(cellsOf(listed)).extracting(c -> c.get("cellType")).containsOnly("RUINS");
        // 撤下 = 让位：同一位置可以重新落位；但 REMOVED 仍是终态，不能重复撤下
        placeBuilding(token, mapId, buildingId, 0, 0);
        ResponseEntity<Map> again = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/remove", null, token);
        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(again.getBody().get("code")).isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());
    }

    /** 重复摧毁 → 40902（第一个终态之后状态不再变）。 */
    @Test
    void destroyTwiceIs40902() {
        String token = createShopAndLogin("it_bd21_" + suffix);
        String buildingId = newBuilding(token, "拆两次", 1, minimalShape());
        String mapId = newMap(token, 3, 3);
        String placementId = placeBuilding(token, mapId, buildingId, 0, 0);

        post("/api/maps/" + mapId + "/buildings/" + placementId + "/destroy", null, token);
        ResponseEntity<Map> again = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/destroy", null, token);

        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(again.getBody().get("code")).isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());
        assertThat(jdbc.queryForObject(
                "select status from public.t_map_building where map_building_id = ?",
                String.class, placementId)).isEqualTo("DESTROYED");
    }

    /** 落位不存在 / 用别的地图 id 拼这个落位 id → 40409。 */
    @Test
    void destroyMissingPlacementIs40409() {
        String token = createShopAndLogin("it_bd22_" + suffix);
        String mapId = newMap(token, 3, 3);

        ResponseEntity<Map> resp = post(
                "/api/maps/" + mapId + "/buildings/it_no_such_placement/destroy", null, token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PLACEMENT_NOT_FOUND.code());
    }

    /** 落位的编辑权归**地图归属方**：建筑原作者不是地图归属方 → 40407（图对他不可见，Q-65）。 */
    @Test
    void onlyMapOwnerCanDestroyPlacements() {
        String mapOwner = createShopAndLogin("it_bd23a_" + suffix);
        String buildingOwner = createShopAndLogin("it_bd23b_" + suffix);
        // 建筑所有者把建筑授权给地图归属方，对方复制成自己的，再摆到自己的图上
        String source = newBuilding(buildingOwner, "授权楼", minimalShape());
        shareBuilding(buildingOwner, source, mapOwner);
        String copiedId = copyBuilding(mapOwner, source);
        String mapId = newMap(mapOwner, 3, 3);
        String placementId = placeBuilding(mapOwner, mapId, copiedId, 0, 0);

        // 建筑原作者（不是地图归属方）不能摧毁这一落位：地图对他不可见 → 40407
        ResponseEntity<Map> resp = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/destroy", null, buildingOwner);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.MAP_NOT_FOUND.code());
        assertThat(jdbc.queryForObject(
                "select status from public.t_map_building where map_building_id = ?",
                String.class, placementId)).isEqualTo("INTACT");
    }

    // ==================== 授权 / 复制 ====================

    /**
     * 不可见的建筑不能复制 → **40408**（§7.2 判法总纲：403 等于承认这栋楼存在）。
     *
     * 与下一条成对：都是"没有复制授权"，差别只在**看不看得见**。
     */
    @Test
    void copyInvisibleBuildingIs40408() {
        String author = createShopAndLogin("it_bd24a_" + suffix);
        String other = createShopAndLogin("it_bd24b_" + suffix);
        String buildingId = newBuilding(author, "没授权的楼", minimalShape());

        ResponseEntity<Map> resp = post("/api/buildings/" + buildingId + "/copy", null, other);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.BUILDING_NOT_FOUND.code());
        // 没有复制出任何东西
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_building where owner_id = ?",
                Integer.class, uidOf(other))).isZero();
    }

    /**
     * 所有者自己复制自己的建筑 → **40304**：他看得见，但身上没有授权记录——
     * 复制是给别人的（授权得先给出去）。40304 的语义就收窄到这里。
     */
    @Test
    void ownerCopyingOwnBuildingIs40304() {
        String author = createShopAndLogin("it_bd24c_" + suffix);
        String buildingId = newBuilding(author, "自己的楼", minimalShape());

        ResponseEntity<Map> resp = post("/api/buildings/" + buildingId + "/copy", null, author);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.BUILDING_NOT_SHARED.code());
        // 也没有多出一栋
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_building where owner_id = ?",
                Integer.class, uidOf(author))).isEqualTo(1);
    }

    /**
     * 复制品是**独立的新建筑**：新 `building_id`、`owner_id` = 我、形状复制一份、**不记来源**。
     */
    @Test
    void copyProducesIndependentBuildingWithCopiedShape() {
        String author = createShopAndLogin("it_bd25a_" + suffix);
        String recipient = createShopAndLogin("it_bd25b_" + suffix);
        String sourceId = newBuilding(author, "原版楼", 1, List.of(
                cell(0, 0, 1), cell(0, 1, 0), cell(1, 1, 0)));
        shareBuilding(author, sourceId, recipient);

        ResponseEntity<Map> resp = post("/api/buildings/" + sourceId + "/copy", null, recipient);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> copied = data(resp);
        String copiedId = copied.get("buildingId").toString();
        assertThat(copiedId).isNotEqualTo(sourceId);
        assertThat(copied.get("ownerId")).isEqualTo(uidOf(recipient));
        assertThat(copied.get("status")).isEqualTo("ENABLED");

        List<Map<String, Object>> copiedCells = nestedList(resp, "cells");
        assertThat(copiedCells).hasSize(3);
        assertThat(copiedCells).extracting(c -> c.get("rowNo") + ":" + c.get("colNo"))
                .containsExactlyInAnyOrder("0:0", "0:1", "1:1");
        assertThat(copiedCells.stream().filter(c -> Integer.valueOf(1).equals(c.get("isEntrance"))).count())
                .isEqualTo(1);
        // 复制品是自己的：出现在我的建筑列表里
        assertThat(dataList(get("/api/buildings/mine", recipient)))
                .extracting(row -> row.get("buildingId").toString())
                .contains(copiedId);
        // 原建筑一格没多
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_building_cell where building_id = ?",
                Integer.class, sourceId)).isEqualTo(3);
        // **不记来源**：T_BUILDING 里没有任何「来源建筑」列
        assertThat(jdbc.queryForList(
                "select column_name from information_schema.columns where table_name = 'T_BUILDING'",
                String.class))
                .noneMatch(c -> c.toUpperCase().contains("SOURCE") || c.toUpperCase().contains("FROM_BUILDING"));
    }

    /** 撤回授权之后不能复制，且「可复制列表」里也不再有它。 */
    @Test
    void revokedShareBlocksCopyAndDisappearsFromCopyableList() {
        String author = createShopAndLogin("it_bd26a_" + suffix);
        String recipient = createShopAndLogin("it_bd26b_" + suffix);
        String buildingId = newBuilding(author, "先授权再撤回", minimalShape());
        String shareId = shareBuilding(author, buildingId, recipient);

        assertThat(dataList(get("/api/buildings/copyable", recipient)))
                .extracting(row -> row.get("buildingId").toString()).contains(buildingId);

        post("/api/buildings/" + buildingId + "/shares/" + shareId + "/revoke", null, author);

        ResponseEntity<Map> resp = post("/api/buildings/" + buildingId + "/copy", null, recipient);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.BUILDING_NOT_FOUND.code());
        assertThat(dataList(get("/api/buildings/copyable", recipient)))
                .extracting(row -> row.get("buildingId").toString()).doesNotContain(buildingId);

        // 撤回之后**可见面也收回了**：读接口与写接口都回到 40408（§7.2 判法总纲）
        ResponseEntity<Map> read = get("/api/buildings/" + buildingId, recipient);
        assertThat(read.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(read.getBody().get("code")).isEqualTo(ErrorCode.BUILDING_NOT_FOUND.code());

        ResponseEntity<Map> write = put("/api/buildings/" + buildingId,
                Map.of("buildingName", "撤回后想改名"), recipient);
        assertThat(write.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(write.getBody().get("code")).isEqualTo(ErrorCode.BUILDING_NOT_FOUND.code());
    }

    /** 授权列表只有所有者能看，且能看到被授权者与状态。 */
    @Test
    void shareListShowsAuthorizationRecords() {
        String author = createShopAndLogin("it_bd27a_" + suffix);
        String recipient = createShopAndLogin("it_bd27b_" + suffix);
        String buildingId = newBuilding(author, "带授权列表的楼", minimalShape());
        shareBuilding(author, buildingId, recipient);

        List<Map<String, Object>> shares = dataList(get("/api/buildings/" + buildingId + "/shares", author));
        assertThat(shares).hasSize(1);
        assertThat(shares.get(0).get("toUserId")).isEqualTo(uidOf(recipient));
        assertThat(shares.get(0).get("fromUserId")).isEqualTo(uidOf(author));
        assertThat(shares.get(0).get("status")).isEqualTo("ACTIVE");

        // 被授权者看不到别人的授权列表（他不是所有者）
        ResponseEntity<Map> resp = get("/api/buildings/" + buildingId + "/shares", recipient);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());
    }

    /** 授权给自己、授权给玩家账号都不行 → 40000。 */
    @Test
    void cannotShareToSelfOrToPlayer() {
        String author = createShopAndLogin("it_bd28_" + suffix);
        String player = createUserAndLogin("it_bd28p_" + suffix, Roles.PLAYER);
        String buildingId = newBuilding(author, "授权目标校验", minimalShape());

        ResponseEntity<Map> toSelf = post("/api/buildings/" + buildingId + "/shares",
                Map.of("toUserId", uidOf(author)), author);
        assertThat(toSelf.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(toSelf.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        ResponseEntity<Map> toPlayer = post("/api/buildings/" + buildingId + "/shares",
                Map.of("toUserId", uidOf(player)), author);
        assertThat(toPlayer.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(toPlayer.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    /** 撤回之后再授权给同一个人：唯一约束 (building_id, to_user_id) 决定**复用同一行**。 */
    @Test
    void revokedShareIsReactivatedNotDuplicated() {
        String author = createShopAndLogin("it_bd29a_" + suffix);
        String recipient = createShopAndLogin("it_bd29b_" + suffix);
        String buildingId = newBuilding(author, "撤回再授权", minimalShape());
        String shareId = shareBuilding(author, buildingId, recipient);
        post("/api/buildings/" + buildingId + "/shares/" + shareId + "/revoke", null, author);

        shareBuilding(author, buildingId, recipient);

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_building_share where building_id = ? and to_user_id = ?",
                Integer.class, buildingId, uidOf(recipient))).as("撤回后重新授权必须复用同一行").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select status from public.t_building_share where building_id = ? and to_user_id = ?",
                String.class, buildingId, uidOf(recipient))).isEqualTo("ACTIVE");
    }

    // ==================== 转让（Q-65）====================

    /**
     * 转让：只换 `owner_id`，**不影响已落位**——落位行与物化格子原样不动。
     * 转让之后原所有者不能再摆这栋建筑（归属真的换了）。
     */
    @Test
    void transferChangesOwnerAndLeavesPlacementsIntact() {
        String owner = createShopAndLogin("it_bd30a_" + suffix);
        String newOwner = createShopAndLogin("it_bd30b_" + suffix);
        String buildingId = newBuilding(owner, "要转让的楼", 1, List.of(cell(0, 0, 1), cell(0, 1, 0)));
        String mapId = newMap(owner, 4, 4);
        String placementId = placeBuilding(owner, mapId, buildingId, 1, 1);

        ResponseEntity<Map> resp = post("/api/buildings/" + buildingId + "/transfer",
                Map.of("toUserId", uidOf(newOwner)), owner);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("ownerId")).isEqualTo(uidOf(newOwner));
        assertThat(jdbc.queryForObject(
                "select owner_id from public.t_building where building_id = ?",
                String.class, buildingId)).isEqualTo(uidOf(newOwner));

        // 已落位一行没动、格子一格没改
        assertThat(jdbc.queryForObject(
                "select status from public.t_map_building where map_building_id = ?",
                String.class, placementId)).isEqualTo("INTACT");
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_map_building_cell where map_building_id = ?",
                Integer.class, placementId)).isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select cell_type from public.t_map_building_cell where map_building_id = ? and row_no = 1 and col_no = 1",
                String.class, placementId)).isEqualTo("FLOOR");

        // 原所有者已经不是建筑所有者了、也没拿到这栋楼的授权 → 建筑对他不可见 → 40408
        ResponseEntity<Map> rejected = post("/api/maps/" + mapId + "/buildings",
                Map.of("buildingId", buildingId, "originRow", 3, "originCol", 3), owner);
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(rejected.getBody().get("code")).isEqualTo(ErrorCode.BUILDING_NOT_FOUND.code());
    }

    /**
     * 转让后的**读取时判定**：授权是否有效看「授权者是否仍是建筑当前所有者」。
     *
     * 这条用例把转让时的清理（把旧授权改成 REVOKED）**人为撤销**，接收方仍然复制不了——
     * 证明拦截不依赖清理代码（与 ShelfFlowTest 里那条同构）。
     * 返回码是 **40408**：那条失效授权已经代表不了当前所有者，接收方不在可见面上。
     */
    @Test
    void transferBlocksOldShareEvenWithoutCleanup() {
        String author = createShopAndLogin("it_bd31a_" + suffix);
        String recipient = createShopAndLogin("it_bd31b_" + suffix);
        String newOwner = createShopAndLogin("it_bd31c_" + suffix);
        String buildingId = newBuilding(author, "转让后旧授权失效", minimalShape());
        shareBuilding(author, buildingId, recipient);
        post("/api/buildings/" + buildingId + "/transfer", Map.of("toUserId", uidOf(newOwner)), author);

        // 人为把清理结果改回去：这条授权现在状态是「有效」，但授权者已经不是当前所有者
        jdbc.update("update public.t_building_share set status = 'ACTIVE' "
                + "where building_id = ? and to_user_id = ?", buildingId, uidOf(recipient));

        ResponseEntity<Map> resp = post("/api/buildings/" + buildingId + "/copy", null, recipient);

        // 读取时判定拦住了复制；而且这条授权已经代表不了当前所有者，接收方**不在可见面上** →
        // 返回码是 40408（不是 40304，更不是"复制成功"）
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.BUILDING_NOT_FOUND.code());
        // 库里仍留着"有效"的假象，说明拦住它的是读取时判定、不是清理
        assertThat(jdbc.queryForObject(
                "select status from public.t_building_share where building_id = ? and to_user_id = ?",
                String.class, buildingId, uidOf(recipient))).isEqualTo("ACTIVE");
    }

    // ==================== 可见性 ====================

    /** 没被授权的店家看不到我的建筑（404，不是 403）；被授权者能看到详情（含形状）。 */
    @Test
    void buildingVisibilityFollowsOwnershipAndShare() {
        String owner = createShopAndLogin("it_bd32a_" + suffix);
        String recipient = createShopAndLogin("it_bd32b_" + suffix);
        String stranger = createShopAndLogin("it_bd32c_" + suffix);
        String buildingId = newBuilding(owner, "只给被授权者看", minimalShape());

        ResponseEntity<Map> hidden = get("/api/buildings/" + buildingId, stranger);
        assertThat(hidden.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(hidden.getBody().get("code")).isEqualTo(ErrorCode.BUILDING_NOT_FOUND.code());

        shareBuilding(owner, buildingId, recipient);
        ResponseEntity<Map> visible = get("/api/buildings/" + buildingId, recipient);
        assertThat(visible.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(visible).get("buildingId")).isEqualTo(buildingId);
        assertThat(nestedList(visible, "cells")).hasSize(2);
    }

    /**
     * §7.2 判法总纲也管**写接口**：「不可见 → 40408，看得见但不许写 → 40302」。
     *
     * 三种身份各试一次改/转让：所有者放行（别处覆盖）、被授权者 40302、陌生人 40408。
     * 差别只在"看不看得见"，返回码就从 404 变成 403——这一条正是把分档钉死的地方。
     */
    @Test
    void buildingWriteEndpointsFollowVisibilityRule() {
        String author = createShopAndLogin("it_bd34a_" + suffix);
        String recipient = createShopAndLogin("it_bd34b_" + suffix);
        String stranger = createShopAndLogin("it_bd34c_" + suffix);
        String buildingId = newBuilding(author, "写权限分档", minimalShape());
        shareBuilding(author, buildingId, recipient);

        // 被授权者看得见、但没有写权 → 40302
        ResponseEntity<Map> visibleButNotOwner = put("/api/buildings/" + buildingId,
                Map.of("buildingName", "被授权者想改名"), recipient);
        assertThat(visibleButNotOwner.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(visibleButNotOwner.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());

        // 陌生人压根看不见 → 40408（403 等于承认它存在）
        ResponseEntity<Map> invisible = put("/api/buildings/" + buildingId,
                Map.of("buildingName", "陌生人想改名"), stranger);
        assertThat(invisible.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(invisible.getBody().get("code")).isEqualTo(ErrorCode.BUILDING_NOT_FOUND.code());

        // 转让同样分档：被授权者 40302、陌生人 40408
        ResponseEntity<Map> transferByAuthorized = post("/api/buildings/" + buildingId + "/transfer",
                Map.of("toUserId", uidOf(stranger)), recipient);
        assertThat(transferByAuthorized.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(transferByAuthorized.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());

        ResponseEntity<Map> transferByStranger = post("/api/buildings/" + buildingId + "/transfer",
                Map.of("toUserId", uidOf(stranger)), stranger);
        assertThat(transferByStranger.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(transferByStranger.getBody().get("code")).isEqualTo(ErrorCode.BUILDING_NOT_FOUND.code());

        // 名称与归属都没被任何一次未授权调用改动
        assertThat(jdbc.queryForObject("select building_name from public.t_building where building_id = ?",
                String.class, buildingId)).isEqualTo("写权限分档");
        assertThat(jdbc.queryForObject("select owner_id from public.t_building where building_id = ?",
                String.class, buildingId)).isEqualTo(uidOf(author));
    }

    /** `/mine` 只给我自己创建的建筑。 */
    @Test
    void mineListOnlyContainsMyBuildings() {
        String me = createShopAndLogin("it_bd33a_" + suffix);
        String other = createShopAndLogin("it_bd33b_" + suffix);
        String myBuilding = newBuilding(me, "我的楼", minimalShape());
        String theirBuilding = newBuilding(other, "别人的楼", minimalShape());

        List<String> ids = dataList(get("/api/buildings/mine", me)).stream()
                .map(row -> row.get("buildingId").toString())
                .toList();

        assertThat(ids).contains(myBuilding);
        assertThat(ids).doesNotContain(theirBuilding);
    }

    // ==================== 批次 4：删除建筑（§12.2）====================

    /** 有「生效落位」（完好 / 已摧毁）时不能删 → 40907；「已撤下」不算。 */
    @Test
    void deleteBlockedWhileLivePlacementExists() {
        String token = createShopAndLogin("it_bd40_" + suffix);
        String mapId = newMap(token, 3, 3);

        // 完好落位
        String intactBuilding = newBuilding(token, "有完好落位", 1, minimalShape());
        placeBuilding(token, mapId, intactBuilding, 0, 0);
        ResponseEntity<Map> blocked = post("/api/buildings/" + intactBuilding + "/delete", null, token);
        assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(blocked.getBody().get("code")).isEqualTo(ErrorCode.BUILDING_IN_USE.code());
        assertThat(jdbc.queryForObject("select status from public.t_building where building_id = ?",
                String.class, intactBuilding)).as("删失败不能改状态").isEqualTo("ENABLED");

        // 已摧毁的落位也算「生效落位」——它还在图上占着格子
        String destroyedBuilding = newBuilding(token, "有摧毁落位", 1, minimalShape());
        String destroyedPlacement = placeBuilding(token, mapId, destroyedBuilding, 1, 0);
        post("/api/maps/" + mapId + "/buildings/" + destroyedPlacement + "/destroy", null, token);
        ResponseEntity<Map> blockedByDestroyed =
                post("/api/buildings/" + destroyedBuilding + "/delete", null, token);
        assertThat(blockedByDestroyed.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(blockedByDestroyed.getBody().get("code")).isEqualTo(ErrorCode.BUILDING_IN_USE.code());
    }

    /** 落位撤下之后（已让位）就能删；删除是状态不是删行。 */
    @Test
    void deleteAllowedWhenNoLivePlacementRemains() {
        String token = createShopAndLogin("it_bd41_" + suffix);
        String buildingId = newBuilding(token, "撤下后可删", 1, minimalShape());
        String mapId = newMap(token, 3, 3);
        String placementId = placeBuilding(token, mapId, buildingId, 0, 0);
        post("/api/maps/" + mapId + "/buildings/" + placementId + "/remove", null, token);

        ResponseEntity<Map> resp = post("/api/buildings/" + buildingId + "/delete", null, token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("status")).isEqualTo("DELETED");
        // 约定 2：行留着
        assertThat(jdbc.queryForObject("select count(*) from public.t_building where building_id = ?",
                Integer.class, buildingId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select status from public.t_building where building_id = ?",
                String.class, buildingId)).isEqualTo("DELETED");
        // 删了就不在「我的建筑」里了
        assertThat(dataList(get("/api/buildings/mine", token)))
                .extracting(row -> row.get("buildingId").toString()).doesNotContain(buildingId);
    }

    /**
     * **用户选"改行为"要解决的那条死路，端到端钉住**：
     * 楼摆上 → 打成废墟 → （新）撤下废墟 → 建筑就能删了。
     *
     * 旧行为下这条链是断的：删除要求"没有生效落位"，而**已摧毁也算生效落位**（40907）；
     * 撤下又只允许完好（40902）——一栋在地图上被打成废墟的建筑两边都走不通，
     * 只剩"逐格恢复成完好再撤下"这条弯路。
     */
    @Test
    void destroyedPlacementCanBeRemovedSoBuildingBecomesDeletable() {
        String token = createShopAndLogin("it_bd54_" + suffix);
        String buildingId = newBuilding(token, "废墟死路", 1, minimalShape());
        String mapId = newMap(token, 3, 3);
        String placementId = placeBuilding(token, mapId, buildingId, 0, 0);

        // 完好落位 → 删不掉（生效落位还占着）
        assertThat(post("/api/buildings/" + buildingId + "/delete", null, token).getBody().get("code"))
                .isEqualTo(ErrorCode.BUILDING_IN_USE.code());

        // 打成废墟 → 照样删不掉——死路的前一半
        post("/api/maps/" + mapId + "/buildings/" + placementId + "/destroy", null, token);
        assertThat(post("/api/buildings/" + buildingId + "/delete", null, token).getBody().get("code"))
                .isEqualTo(ErrorCode.BUILDING_IN_USE.code());

        // （新）撤下废墟 → 生效落位清空 → 能删了（死路的后一半被打通）
        ResponseEntity<Map> removed = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/remove", null, token);
        assertThat(removed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(removed).get("status")).isEqualTo("REMOVED");

        ResponseEntity<Map> deleted = post("/api/buildings/" + buildingId + "/delete", null, token);
        assertThat(deleted.getStatusCode()).as("撤下之后 40907 不再拦：%s", deleted.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(deleted).get("status")).isEqualTo("DELETED");
        assertThat(jdbc.queryForObject("select status from public.t_building where building_id = ?",
                String.class, buildingId)).isEqualTo("DELETED");
    }

    /** 删除之后对所有人不可见：读 40408、写 40408、不能再摆放 40902、授权与复制一并失效。 */
    @Test
    void deletedBuildingIsInvisibleAndUnplaceable() {
        String owner = createShopAndLogin("it_bd42a_" + suffix);
        String recipient = createShopAndLogin("it_bd42b_" + suffix);
        String buildingId = newBuilding(owner, "待删除的楼", minimalShape());
        shareBuilding(owner, buildingId, recipient);
        String mapId = newMap(owner, 3, 3);

        ResponseEntity<Map> deleted = post("/api/buildings/" + buildingId + "/delete", null, owner);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.OK);

        // 读接口 → 40408（所有者也不例外：删了就是"不可见"）
        ResponseEntity<Map> read = get("/api/buildings/" + buildingId, owner);
        assertThat(read.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(read.getBody().get("code")).isEqualTo(ErrorCode.BUILDING_NOT_FOUND.code());

        // 写接口 → 40408
        assertThat(put("/api/buildings/" + buildingId, Map.of("buildingName", "删了还想改名"), owner)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(post("/api/buildings/" + buildingId + "/enable", null, owner).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(post("/api/buildings/" + buildingId + "/transfer",
                Map.of("toUserId", uidOf(recipient)), owner).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(post("/api/buildings/" + buildingId + "/shares",
                Map.of("toUserId", uidOf(recipient)), owner).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(get("/api/buildings/" + buildingId + "/shares", owner).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);

        // 不能再被摆放 → 40902（它不再是 ENABLED）
        ResponseEntity<Map> place = post("/api/maps/" + mapId + "/buildings",
                Map.of("buildingId", buildingId, "originRow", 0, "originCol", 0), owner);
        assertThat(place.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(place.getBody().get("code")).isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());

        // 被授权者：复制 → 40408；可复制列表里也没有它
        ResponseEntity<Map> copy = post("/api/buildings/" + buildingId + "/copy", null, recipient);
        assertThat(copy.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(copy.getBody().get("code")).isEqualTo(ErrorCode.BUILDING_NOT_FOUND.code());
        assertThat(dataList(get("/api/buildings/copyable", recipient)))
                .extracting(row -> row.get("buildingId").toString()).doesNotContain(buildingId);
        // 数据卫生：删除时把还"有效"的授权顺手作废（拦截本身在读取时判定）
        assertThat(jdbc.queryForObject(
                "select status from public.t_building_share where building_id = ?",
                String.class, buildingId)).isEqualTo("REVOKED");
    }

    // ==================== 批次 4：放弃授权（§12.2）====================

    /** 被授权者本人可以放弃：`/copyable` 不再返回，之后也复制不了了。 */
    @Test
    void recipientCanAbandonShare() {
        String author = createShopAndLogin("it_bd43a_" + suffix);
        String recipient = createShopAndLogin("it_bd43b_" + suffix);
        String buildingId = newBuilding(author, "放弃授权", minimalShape());
        String shareId = shareBuilding(author, buildingId, recipient);
        assertThat(dataList(get("/api/buildings/copyable", recipient)))
                .extracting(row -> row.get("buildingId").toString()).contains(buildingId);

        ResponseEntity<Map> resp = post(
                "/api/buildings/" + buildingId + "/shares/" + shareId + "/abandon", null, recipient);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("status")).isEqualTo("REVOKED");
        assertThat(data(resp).get("toUserId")).isEqualTo(uidOf(recipient));
        assertThat(dataList(get("/api/buildings/copyable", recipient)))
                .extracting(row -> row.get("buildingId").toString()).doesNotContain(buildingId);
        // 唯一约束决定：还是那一行，只是状态变了
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_building_share where building_id = ? and to_user_id = ?",
                Integer.class, buildingId, uidOf(recipient))).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select status from public.t_building_share where building_id = ? and to_user_id = ?",
                String.class, buildingId, uidOf(recipient))).isEqualTo("REVOKED");
        // 放弃之后就不在可见面上了 → 复制 40408
        ResponseEntity<Map> copy = post("/api/buildings/" + buildingId + "/copy", null, recipient);
        assertThat(copy.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(copy.getBody().get("code")).isEqualTo(ErrorCode.BUILDING_NOT_FOUND.code());
    }

    /** 只有被授权者本人能放弃：作者 40302、陌生人 40408、记录不存在 / 不匹配 40404。 */
    @Test
    void onlyRecipientCanAbandonShare() {
        String author = createShopAndLogin("it_bd44a_" + suffix);
        String recipient = createShopAndLogin("it_bd44b_" + suffix);
        String stranger = createShopAndLogin("it_bd44c_" + suffix);
        String buildingId = newBuilding(author, "谁能放弃", minimalShape());
        String shareId = shareBuilding(author, buildingId, recipient);

        // 作者该走 revoke；用 abandon → 看得见但不许写 → 40302
        ResponseEntity<Map> byAuthor = post(
                "/api/buildings/" + buildingId + "/shares/" + shareId + "/abandon", null, author);
        assertThat(byAuthor.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(byAuthor.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());

        // 陌生人看不见这栋楼 → 40408
        ResponseEntity<Map> byStranger = post(
                "/api/buildings/" + buildingId + "/shares/" + shareId + "/abandon", null, stranger);
        assertThat(byStranger.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(byStranger.getBody().get("code")).isEqualTo(ErrorCode.BUILDING_NOT_FOUND.code());

        // 分享记录不存在 → 40404
        ResponseEntity<Map> missing = post(
                "/api/buildings/" + buildingId + "/shares/it_no_such_share/abandon", null, recipient);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missing.getBody().get("code")).isEqualTo(ErrorCode.SHARE_NOT_FOUND.code());

        // 记录不属于这个建筑（路径参数自相矛盾）→ 40404
        String otherBuilding = newBuilding(author, "另一栋楼", minimalShape());
        ResponseEntity<Map> mismatch = post(
                "/api/buildings/" + otherBuilding + "/shares/" + shareId + "/abandon", null, recipient);
        assertThat(mismatch.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(mismatch.getBody().get("code")).isEqualTo(ErrorCode.SHARE_NOT_FOUND.code());

        // 这几下都没把授权弄掉
        assertThat(jdbc.queryForObject("select status from public.t_building_share where share_id = ?",
                String.class, shareId)).isEqualTo("ACTIVE");
    }

    /** 放弃授权**不影响已经复制出来的副本**：副本是独立的新建筑。 */
    @Test
    void abandonLeavesExistingCopyUntouched() {
        String author = createShopAndLogin("it_bd45a_" + suffix);
        String recipient = createShopAndLogin("it_bd45b_" + suffix);
        String sourceId = newBuilding(author, "先复制再放弃", 1, List.of(cell(0, 0, 1), cell(0, 1, 0)));
        String shareId = shareBuilding(author, sourceId, recipient);
        String copiedId = copyBuilding(recipient, sourceId);

        post("/api/buildings/" + sourceId + "/shares/" + shareId + "/abandon", null, recipient);

        ResponseEntity<Map> copied = get("/api/buildings/" + copiedId, recipient);
        assertThat(copied.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(copied).get("ownerId")).isEqualTo(uidOf(recipient));
        assertThat(nestedList(copied, "cells")).hasSize(2);
        assertThat(dataList(get("/api/buildings/mine", recipient)))
                .extracting(row -> row.get("buildingId").toString()).contains(copiedId);
        // 但不能再复制第二次了（授权已放弃）
        ResponseEntity<Map> second = post("/api/buildings/" + sourceId + "/copy", null, recipient);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    // ==================== 批次 4：cellType 必填（§12.3）====================

    /**
     * `cellType` 缺失 / 空白 → 40000（批次 4 起必填）。
     *
     * 这里的载荷故意还是**单格**（批次 5 起单格本身也不合法）：`cellType` 是**逐格**校验的，
     * 排在出入口相邻规则**之前**——所以缺类型先撞 40000，而不是 40006。
     * 这条顺序本身也值得钉住：用户填了空类型时，该告诉他"类型没填"，不是"门口没邻居"。
     */
    @Test
    void createBuildingWithoutCellTypeIs40000() {
        String token = createShopAndLogin("it_bd46_" + suffix);

        ResponseEntity<Map> missing = post("/api/buildings", Map.of(
                "buildingName", "没有类型的格子",
                "cells", List.of(Map.of("rowNo", 0, "colNo", 0, "isEntrance", 1))), token);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(missing.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        ResponseEntity<Map> blank = post("/api/buildings", Map.of(
                "buildingName", "空白类型的格子",
                "cells", List.of(Map.of("rowNo", 0, "colNo", 0, "cellType", "   ", "isEntrance", 1))), token);
        assertThat(blank.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(blank.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    /** `passable` / `moveCost` 仍可缺省：默认 1 / 1。 */
    @Test
    void passableAndMoveCostStillDefaultWhenOmitted() {
        String token = createShopAndLogin("it_bd47_" + suffix);

        // 只给 cellType（与是否出入口）：形状是 §13.1 要求的最小合法形状（门口 + 一格内室）
        ResponseEntity<Map> resp = post("/api/buildings", Map.of(
                "buildingName", "只给类型",
                "cells", List.of(
                        Map.of("rowNo", 0, "colNo", 0, "cellType", "FLOOR", "isEntrance", 1),
                        Map.of("rowNo", 0, "colNo", 1, "cellType", "FLOOR", "isEntrance", 0))), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        String buildingId = data(resp).get("buildingId").toString();
        assertThat(jdbc.queryForObject(
                "select passable from public.t_building_cell where building_id = ? and row_no = 0 and col_no = 0",
                Integer.class, buildingId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select move_cost from public.t_building_cell where building_id = ? and row_no = 0 and col_no = 0",
                Integer.class, buildingId)).isEqualTo(1);
    }

    // ==================== 批次 4：逐格废墟 / 恢复（§12.3）====================

    /**
     * 逐格废墟：`cellType → RUINS`，并按批次 8 的 F1 落这一格的通行性——**缺省 0（不可通行）**；
     * 其余属性（`move_cost` / `effect_desc` / `is_entrance`）一律不动，**落位状态仍是完好**。
     *
     * 门口用 `WATER`（`passable=1`）满足 §13.1 第 3 条；`move_cost=7`、`effect_desc=涉水门口`
     * 都是"特有的值"，这样"其余列没被顺手重置成默认值"才验得出来。
     *
     * ⚠️ 批次 8 之前这里断言"`passable` 仍是 1"（Q-62 未定、不猜）；§16.4 把缺省定成 **0**，
     * 所以这条断言按新契约改成 0 ——**改的是被推翻的旧期望，不是产品行为回归**。
     */
    @Test
    void ruinOneCellKeepsPlacementIntactAndOtherColumns() {
        String token = createShopAndLogin("it_bd48_" + suffix);
        String buildingId = newBuilding(token, "逐格废墟", 1, List.of(
                Map.of("rowNo", 0, "colNo", 0, "cellType", "WATER", "passable", 1, "moveCost", 7,
                        "effectDesc", "涉水门口", "isEntrance", 1),
                Map.of("rowNo", 0, "colNo", 1, "cellType", "FLOOR", "passable", 1, "moveCost", 2,
                        "effectDesc", "门厅", "isEntrance", 0)));
        String mapId = newMap(token, 3, 3);
        String placementId = placeBuilding(token, mapId, buildingId, 0, 0);

        ResponseEntity<Map> resp = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/cells/0/0/ruin", null, token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("status")).as("逐格操作不改落位状态").isEqualTo("INTACT");
        assertThat(jdbc.queryForObject(
                "select cell_type from public.t_map_building_cell where map_building_id = ? and row_no = 0 and col_no = 0",
                String.class, placementId)).isEqualTo("RUINS");
        // 批次 8：ruin 缺省 `passable = 0`（废墟默认不可通行，F1）
        assertThat(jdbc.queryForObject(
                "select passable from public.t_map_building_cell where map_building_id = ? and row_no = 0 and col_no = 0",
                Integer.class, placementId)).as("缺省 = 不可通行").isEqualTo(0);
        // 其余列一概不动
        assertThat(jdbc.queryForObject(
                "select move_cost from public.t_map_building_cell where map_building_id = ? and row_no = 0 and col_no = 0",
                Integer.class, placementId)).isEqualTo(7);
        assertThat(jdbc.queryForObject(
                "select effect_desc from public.t_map_building_cell where map_building_id = ? and row_no = 0 and col_no = 0",
                String.class, placementId)).isEqualTo("涉水门口");
        assertThat(jdbc.queryForObject(
                "select is_entrance from public.t_map_building_cell where map_building_id = ? and row_no = 0 and col_no = 0",
                Integer.class, placementId)).isEqualTo(1);
        // 另一格没被牵连
        assertThat(jdbc.queryForObject(
                "select cell_type from public.t_map_building_cell where map_building_id = ? and row_no = 0 and col_no = 1",
                String.class, placementId)).isEqualTo("FLOOR");
        // 接口层：列表里也还是完好（状态与 cells 一起给）
        assertThat(placementRow(token, mapId, placementId).get("status")).isEqualTo("INTACT");
    }

    /**
     * `passable` 是**逐格可选**的（F1 / 应用层校验第 37 条）：显式给 1 就是"这一格废墟可通行"。
     *
     * 与上一条的分工：上一条钉**缺省 0**，这一条钉**显式 1 真的落库**。两条一起才说明
     * "可选"不是"碰巧缺省值"。
     */
    @Test
    void ruinWithExplicitPassableOneMarksTheCellPassable() {
        String token = createShopAndLogin("it_bd50_" + suffix);
        String buildingId = newBuilding(token, "废墟可选通行", minimalShape());
        String mapId = newMap(token, 3, 3);
        String placementId = placeBuilding(token, mapId, buildingId, 0, 0);

        ResponseEntity<Map> resp = post("/api/maps/" + mapId + "/buildings/" + placementId
                + "/cells/0/0/ruin?passable=1", null, token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(jdbc.queryForObject(
                "select cell_type from public.t_map_building_cell where map_building_id = ? and row_no = 0 and col_no = 0",
                String.class, placementId)).isEqualTo("RUINS");
        assertThat(jdbc.queryForObject(
                "select passable from public.t_map_building_cell where map_building_id = ? and row_no = 0 and col_no = 0",
                Integer.class, placementId)).as("显式 1 = 这一格废墟可以走进去").isEqualTo(1);
        assertThat(data(resp).get("status")).isEqualTo("INTACT");
    }

    /**
     * `passable` 只收 `0` / `1`，别的值 → **40000**（§16.4 最后一行），且**一行都不写**
     * （不会"先变废墟再报参数错"）。
     */
    @Test
    void ruinWithInvalidPassableIs40000() {
        String token = createShopAndLogin("it_bd51_" + suffix);
        String buildingId = newBuilding(token, "废墟非法通行性", minimalShape());
        String mapId = newMap(token, 3, 3);
        String placementId = placeBuilding(token, mapId, buildingId, 0, 0);

        ResponseEntity<Map> resp = post("/api/maps/" + mapId + "/buildings/" + placementId
                + "/cells/0/0/ruin?passable=2", null, token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
        assertThat(jdbc.queryForObject(
                "select cell_type from public.t_map_building_cell where map_building_id = ? and row_no = 0 and col_no = 0",
                String.class, placementId)).as("参数不合法时不该已经变废墟").isEqualTo("FLOOR");
        assertThat(jdbc.queryForObject(
                "select passable from public.t_map_building_cell where map_building_id = ? and row_no = 0 and col_no = 0",
                Integer.class, placementId)).isEqualTo(1);
    }

    /**
     * 逐格恢复：从**建筑模板**的同局部坐标抄回五项（形状不可改 ⇒ 模板就是原状）。
     *
     * 为了证明"五项**都**被抄回来了"而不是碰巧没变，这里分两步制造差异：
     * ① 用 `ruin` 把 `cell_type` 改成废墟（接口能做的那一步）；
     * ② 剩下的四项没有任何接口能改，就用 jdbc 直接改成另一组值（**注入**）——
     *    然后 `restore` 必须把它们全部还原成模板值。
     *
     * 门口用 `WATER`（`passable=1`）满足 §13.1 第 3 条。
     */
    @Test
    void restoreCellCopiesTemplateValuesBack() {
        String token = createShopAndLogin("it_bd49_" + suffix);
        String buildingId = newBuilding(token, "逐格恢复", 1, List.of(
                Map.of("rowNo", 0, "colNo", 0, "cellType", "WATER", "passable", 1, "moveCost", 7,
                        "effectDesc", "涉水门口", "isEntrance", 1),
                Map.of("rowNo", 0, "colNo", 1, "cellType", "FLOOR", "passable", 1, "moveCost", 2,
                        "effectDesc", "门厅", "isEntrance", 0)));
        String mapId = newMap(token, 3, 3);
        String placementId = placeBuilding(token, mapId, buildingId, 0, 0);
        post("/api/maps/" + mapId + "/buildings/" + placementId + "/cells/0/0/ruin", null, token);
        // 注入：把这一格改成"处处都不是原状"，看 restore 能不能全抄回来
        jdbc.update("update public.t_map_building_cell set cell_type = 'OBSTACLE', passable = 0, "
                        + "move_cost = 99, effect_desc = '被外因改过', is_entrance = 0 "
                        + "where map_building_id = ? and row_no = 0 and col_no = 0",
                placementId);

        ResponseEntity<Map> resp = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/cells/0/0/restore", null, token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("status")).isEqualTo("INTACT");
        assertThat(jdbc.queryForObject(
                "select cell_type from public.t_map_building_cell where map_building_id = ? and row_no = 0 and col_no = 0",
                String.class, placementId)).isEqualTo("WATER");
        assertThat(jdbc.queryForObject(
                "select passable from public.t_map_building_cell where map_building_id = ? and row_no = 0 and col_no = 0",
                Integer.class, placementId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select move_cost from public.t_map_building_cell where map_building_id = ? and row_no = 0 and col_no = 0",
                Integer.class, placementId)).isEqualTo(7);
        assertThat(jdbc.queryForObject(
                "select effect_desc from public.t_map_building_cell where map_building_id = ? and row_no = 0 and col_no = 0",
                String.class, placementId)).isEqualTo("涉水门口");
        assertThat(jdbc.queryForObject(
                "select is_entrance from public.t_map_building_cell where map_building_id = ? and row_no = 0 and col_no = 0",
                Integer.class, placementId)).isEqualTo(1);
    }

    /**
     * 「已摧毁」的落位：逐格恢复**不立刻**改状态；只有当**全格**都恢复成非 RUINS 之后，
     * 状态才回到「完好」（§12.3 的例外条款）。
     */
    @Test
    void fullCellRestoreBringsDestroyedPlacementBackToIntact() {
        String token = createShopAndLogin("it_bd50_" + suffix);
        String buildingId = newBuilding(token, "整栋拆了再逐格修", 1, List.of(cell(0, 0, 1), cell(0, 1, 0)));
        String mapId = newMap(token, 3, 3);
        String placementId = placeBuilding(token, mapId, buildingId, 0, 0);
        post("/api/maps/" + mapId + "/buildings/" + placementId + "/destroy", null, token);

        // 全格废墟之后再"废墟"一格：还是已摧毁（逐格操作不改状态）
        ResponseEntity<Map> ruinAgain = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/cells/0/0/ruin", null, token);
        assertThat(data(ruinAgain).get("status")).isEqualTo("DESTROYED");

        // 恢复一格：另一格还是废墟 → 仍是已摧毁
        ResponseEntity<Map> firstRestore = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/cells/0/0/restore", null, token);
        assertThat(data(firstRestore).get("status")).isEqualTo("DESTROYED");
        assertThat(jdbc.queryForObject(
                "select status from public.t_map_building where map_building_id = ?",
                String.class, placementId)).isEqualTo("DESTROYED");

        // 恢复最后一格 → 全格非废墟 → 回到完好
        ResponseEntity<Map> secondRestore = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/cells/0/1/restore", null, token);
        assertThat(data(secondRestore).get("status")).isEqualTo("INTACT");
        assertThat(jdbc.queryForObject("select status from public.t_map_building where map_building_id = ?",
                String.class, placementId)).isEqualTo("INTACT");
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_map_building_cell where map_building_id = ? and cell_type = 'RUINS'",
                Integer.class, placementId)).isZero();
        // 接口层同样能看到回到完好
        assertThat(placementRow(token, mapId, placementId).get("status")).isEqualTo("INTACT");
    }

    /**
     * 逐格操作的权限与坐标校验（**路径最外层的资源决定 404 给哪个码**）：
     * 地图不可见 / 不存在 → **40407**；地图是我的、落位不在其中 → **40409**；坐标不属于落位 → **40003**。
     */
    @Test
    void cellOpsCheckOwnerAndCoordinates() {
        String owner = createShopAndLogin("it_bd51a_" + suffix);
        String other = createShopAndLogin("it_bd51b_" + suffix);
        String buildingId = newBuilding(owner, "逐格权限", minimalShape());
        String mapId = newMap(owner, 3, 3);
        String placementId = placeBuilding(owner, mapId, buildingId, 0, 0);

        // 不是我的图 → 地图对外不可见 → 40407（与批次 1 的 destroy / remove 同一判法）
        ResponseEntity<Map> byOther = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/cells/0/0/ruin", null, other);
        assertThat(byOther.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(byOther.getBody().get("code")).isEqualTo(ErrorCode.MAP_NOT_FOUND.code());

        // 地图不存在 → 也是最外层资源的问题 → 40407
        ResponseEntity<Map> noMap = post(
                "/api/maps/it_no_such_map_" + suffix + "/buildings/" + placementId + "/cells/0/0/ruin", null, owner);
        assertThat(noMap.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(noMap.getBody().get("code")).isEqualTo(ErrorCode.MAP_NOT_FOUND.code());

        // 地图是我的、但落位不在其中 → 40409
        ResponseEntity<Map> missing = post(
                "/api/maps/" + mapId + "/buildings/it_no_such_placement/cells/0/0/restore", null, owner);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missing.getBody().get("code")).isEqualTo(ErrorCode.PLACEMENT_NOT_FOUND.code());

        // 坐标不属于这个落位 → 40003
        ResponseEntity<Map> badCoord = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/cells/2/2/ruin", null, owner);
        assertThat(badCoord.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(badCoord.getBody().get("code")).isEqualTo(ErrorCode.CELL_COORD_OUT_OF_RANGE.code());

        // 这几下都没改到那一格
        assertThat(jdbc.queryForObject(
                "select cell_type from public.t_map_building_cell where map_building_id = ? and row_no = 0 and col_no = 0",
                String.class, placementId)).isEqualTo("FLOOR");
    }

    /**
     * 已撤下的落位：逐格操作**允许，但状态不变**。
     *
     * 契约只写了「逐格操作不改落位状态」+「全格恢复后已摧毁→完好」这一条例外，
     * 没有说已撤下要拦——所以按字面读法：允许，状态仍是 REMOVED。
     */
    @Test
    void ruinOnRemovedPlacementKeepsRemovedStatus() {
        String token = createShopAndLogin("it_bd52_" + suffix);
        String buildingId = newBuilding(token, "撤下后逐格", 1, minimalShape());
        String mapId = newMap(token, 3, 3);
        String placementId = placeBuilding(token, mapId, buildingId, 0, 0);
        post("/api/maps/" + mapId + "/buildings/" + placementId + "/remove", null, token);

        ResponseEntity<Map> ruined = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/cells/0/0/ruin", null, token);
        assertThat(ruined.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(ruined).get("status")).as("逐格操作不改落位状态").isEqualTo("REMOVED");

        ResponseEntity<Map> restored = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/cells/0/0/restore", null, token);
        assertThat(restored.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(restored).get("status")).isEqualTo("REMOVED");
        assertThat(jdbc.queryForObject(
                "select cell_type from public.t_map_building_cell where map_building_id = ? and row_no = 0 and col_no = 0",
                String.class, placementId)).isEqualTo("FLOOR");
    }

    // ==================== 批次 5：出入口相邻校验（§13.1）====================

    /**
     * 门口在形状内**没有可通行的相邻格** → `40006`（进门后进不了楼里）。
     *
     * 这里门口的邻居是一堵墙（`passable=0`），所以形状"有邻居"但不"走得动"。
     */
    @Test
    void entranceWithoutPassableNeighbourIs40006() {
        String token = createShopAndLogin("it_bd56_" + suffix);

        ResponseEntity<Map> resp = post("/api/buildings", Map.of(
                "buildingName", "门口被墙堵死",
                "cells", List.of(
                        cell(0, 0, 1),
                        Map.of("rowNo", 0, "colNo", 1, "cellType", "WALL", "passable", 0,
                                "isEntrance", 0))), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.ENTRANCE_NO_PASSABLE_NEIGHBOUR.code());
    }

    /**
     * 门口**四周都被自己的格子包住** → `40007`（地图上没有任何位置能踏上它）。
     *
     * 3×3 实心块、正中间一格是门：4 邻全在形状内（且都可通行，所以能过 40006 那一关）。
     */
    @Test
    void entranceWalledInByOwnCellsIs40007() {
        String token = createShopAndLogin("it_bd57_" + suffix);

        ResponseEntity<Map> resp = post("/api/buildings", Map.of(
                "buildingName", "包在正中间的门",
                "cells", List.of(
                        cell(0, 0, 0), cell(0, 1, 0), cell(0, 2, 0),
                        cell(1, 0, 0), cell(1, 1, 1), cell(1, 2, 0),
                        cell(2, 0, 0), cell(2, 1, 0), cell(2, 2, 0))), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.ENTRANCE_NOT_ON_EDGE.code());
    }

    /**
     * **对角不算相邻**（否证「用了 8 邻」）：
     * 门口唯一的同伴在斜角上 → 仍然 `40006`；把同伴挪到正下方（4 邻）→ 通过。
     *
     * 两条放在一起才是否证：只看第一条，"任何形状都 40006"也能让它变绿。
     */
    @Test
    void diagonalNeighbourDoesNotCountAsAdjacent() {
        String token = createShopAndLogin("it_bd58_" + suffix);

        ResponseEntity<Map> diagonalOnly = post("/api/buildings", Map.of(
                "buildingName", "只有斜角邻居",
                "cells", List.of(cell(0, 0, 1), cell(1, 1, 0))), token);
        assertThat(diagonalOnly.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(diagonalOnly.getBody().get("code"))
                .as("斜角相邻不算相邻：门口还是没有可通行的 4 邻")
                .isEqualTo(ErrorCode.ENTRANCE_NO_PASSABLE_NEIGHBOUR.code());

        ResponseEntity<Map> orthogonal = post("/api/buildings", Map.of(
                "buildingName", "正下方有内室",
                "cells", List.of(cell(0, 0, 1), cell(1, 0, 0))), token);
        assertThat(orthogonal.getStatusCode()).as("4 邻有可通行格就通过：%s", orthogonal.getBody())
                .isEqualTo(HttpStatus.OK);
    }

    /**
     * 出入口格**自身**必须可通行 → `40008`（门口是你要踏上去的那一格）。
     *
     * 两条载荷都**同时**踩中别的毛病，用来钉住错误码的**优先顺序**：
     * 单格形状（同时也撞 40006）、3×3 实心块正中间的门（同时也撞 40007）——都必须**先报 40008**。
     */
    @Test
    void entranceNotPassableIs40008() {
        String token = createShopAndLogin("it_bd62_" + suffix);

        ResponseEntity<Map> single = post("/api/buildings", Map.of(
                "buildingName", "门自己就过不去",
                "cells", List.of(Map.of("rowNo", 0, "colNo", 0, "cellType", "WALL",
                        "passable", 0, "isEntrance", 1))), token);
        assertThat(single.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(single.getBody().get("code"))
                .as("自身不可通行排在 40006 之前")
                .isEqualTo(ErrorCode.ENTRANCE_NOT_PASSABLE.code());

        ResponseEntity<Map> walled = post("/api/buildings", Map.of(
                "buildingName", "包在中间又不可通行的门",
                "cells", List.of(
                        cell(0, 0, 0), cell(0, 1, 0), cell(0, 2, 0),
                        cell(1, 0, 0), Map.of("rowNo", 1, "colNo", 1, "cellType", "WALL",
                                "passable", 0, "isEntrance", 1), cell(1, 2, 0),
                        cell(2, 0, 0), cell(2, 1, 0), cell(2, 2, 0))), token);
        assertThat(walled.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(walled.getBody().get("code"))
                .as("自身不可通行排在 40007 之前")
                .isEqualTo(ErrorCode.ENTRANCE_NOT_PASSABLE.code());

        // 对照：门口可通行、且有可通行内室 → 通过
        ResponseEntity<Map> fine = post("/api/buildings", Map.of(
                "buildingName", "门口可通行",
                "cells", List.of(cell(0, 0, 1), cell(0, 1, 0))), token);
        assertThat(fine.getStatusCode()).as("门口可通行就通过：%s", fine.getBody()).isEqualTo(HttpStatus.OK);
    }

    /**
     * 出入口的 `passable` **缺省按 1**：不传就是可通行，不会被 `40008` 拦。
     *
     * 与 `newCell` 的 `passable == null ? 1` 同口径——判定用的通行性必须和落库的一致。
     */
    @Test
    void entranceWithDefaultPassableIsAccepted() {
        String token = createShopAndLogin("it_bd63_" + suffix);

        ResponseEntity<Map> resp = post("/api/buildings", Map.of(
                "buildingName", "门口没写 passable",
                "cells", List.of(
                        Map.of("rowNo", 0, "colNo", 0, "cellType", "FLOOR", "isEntrance", 1),
                        Map.of("rowNo", 0, "colNo", 1, "cellType", "FLOOR", "isEntrance", 0))), token);

        assertThat(resp.getStatusCode()).as("缺省按 1：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        String buildingId = data(resp).get("buildingId").toString();
        assertThat(jdbc.queryForObject(
                "select passable from public.t_building_cell where building_id = ? and row_no = 0 and col_no = 0",
                Integer.class, buildingId)).isEqualTo(1);
    }

    // ==================== 批次 5：重叠含已摧毁（§13.2）====================

    /**
     * 与**已摧毁**落位重叠也拒 `40905`（§13.2）：废墟还占着格子。
     *
     * 同一用例里对照"不重叠照摆"与"撤下后位置让出来"，证明这不是"有废墟就全图禁摆"。
     */
    @Test
    void placementOverlappingDestroyedIs40905() {
        String token = createShopAndLogin("it_bd59_" + suffix);
        String buildingId = newBuilding(token, "废墟也占位", 1, minimalShape());
        String mapId = newMap(token, 3, 3);
        String placementId = placeBuilding(token, mapId, buildingId, 0, 0);
        post("/api/maps/" + mapId + "/buildings/" + placementId + "/destroy", null, token);

        // 与废墟的物化格 (0,1) 重叠 → 40905
        ResponseEntity<Map> overlap = post("/api/maps/" + mapId + "/buildings",
                Map.of("buildingId", buildingId, "originRow", 0, "originCol", 1), token);
        assertThat(overlap.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(overlap.getBody().get("code")).isEqualTo(ErrorCode.PLACEMENT_OVERLAPS.code());

        // 不重叠的那一行照摆
        placeBuilding(token, mapId, buildingId, 1, 0);

        // 撤下废墟 → 让位 → 原位置可以重新摆
        post("/api/maps/" + mapId + "/buildings/" + placementId + "/remove", null, token);
        placeBuilding(token, mapId, buildingId, 0, 0);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_map_building where map_id = ?",
                Integer.class, mapId)).isEqualTo(3);
    }

    // ==================== 批次 5：落位视图带建筑名（§13.3）====================

    /** 落位（与它的详情）都带 `buildingName` / `buildingDesc`。 */
    @Test
    void placementViewCarriesBuildingNameAndDesc() {
        String token = createShopAndLogin("it_bd60_" + suffix);
        String buildingId = newBuilding(token, "观星台", 1, minimalShape());
        String mapId = newMap(token, 3, 3);

        ResponseEntity<Map> placed = post("/api/maps/" + mapId + "/buildings",
                Map.of("buildingId", buildingId, "originRow", 0, "originCol", 0), token);
        assertThat(placed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(placed).get("buildingName")).isEqualTo("观星台");
        assertThat(data(placed).get("buildingDesc")).isEqualTo("测试建筑");
        String placementId = data(placed).get("mapBuildingId").toString();

        // 列表（详情视图）也带
        Map<String, Object> row = placementRow(token, mapId, placementId);
        assertThat(row.get("buildingName")).isEqualTo("观星台");
        assertThat(row.get("buildingDesc")).isEqualTo("测试建筑");

        // 逐格操作的响应（详情形状）与摧毁 / 撤下（视图形状）同样带
        assertThat(data(post("/api/maps/" + mapId + "/buildings/" + placementId + "/cells/0/0/ruin",
                null, token)).get("buildingName")).isEqualTo("观星台");
        assertThat(data(post("/api/maps/" + mapId + "/buildings/" + placementId + "/destroy",
                null, token)).get("buildingName")).isEqualTo("观星台");
        assertThat(data(post("/api/maps/" + mapId + "/buildings/" + placementId + "/remove",
                null, token)).get("buildingName")).isEqualTo("观星台");
    }

    /**
     * **转让之后地图上仍能读到建筑名**——这正是把 `buildingName` 放后端的理由（§13.3）。
     *
     * 转让之后：① 地图归属方**已经不是**建筑所有者、也没有授权 → `GET /api/buildings/{id}` 是 40408；
     * ② 新所有者**不是**地图归属方 → 他连这张图的落位列表都读不到（40407）。
     * 所以前端无论站在哪一边，都不可能自己"按 buildingId 查名字"——名字只能由落位视图带出来。
     */
    @Test
    void placementStillShowsBuildingNameAfterTransfer() {
        String mapOwner = createShopAndLogin("it_bd61a_" + suffix);
        String newOwner = createShopAndLogin("it_bd61b_" + suffix);
        String buildingId = newBuilding(mapOwner, "转让后仍显示", 1, minimalShape());
        String mapId = newMap(mapOwner, 3, 3);
        String placementId = placeBuilding(mapOwner, mapId, buildingId, 0, 0);

        ResponseEntity<Map> transferred = post("/api/buildings/" + buildingId + "/transfer",
                Map.of("toUserId", uidOf(newOwner)), mapOwner);
        assertThat(transferred.getStatusCode()).isEqualTo(HttpStatus.OK);

        // 地图归属方仍读得到落位，且名字还在
        Map<String, Object> row = placementRow(mapOwner, mapId, placementId);
        assertThat(row.get("buildingId")).isEqualTo(buildingId);
        assertThat(row.get("buildingName")).isEqualTo("转让后仍显示");

        // 而他自己去查那栋建筑已经查不到了（40408）——前端 join 的路走不通
        assertThat(get("/api/buildings/" + buildingId, mapOwner).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        // 新所有者也不是地图归属方，读不到这张图的落位列表（40407）
        assertThat(get("/api/maps/" + mapId + "/buildings", newOwner).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    // ==================== 辅助 ====================

    /** 形状里的一格：默认 FLOOR / passable=1 / moveCost=1，只区分是否出入口。 */
    private Map<String, Object> cell(int rowNo, int colNo, int isEntrance) {
        return Map.of("rowNo", rowNo, "colNo", colNo, "cellType", "FLOOR",
                "passable", 1, "moveCost", 1, "isEntrance", isEntrance);
    }

    /**
     * **最小的合法形状**（§13.1 之后）：一格门口 + 一格可通行的内室。
     *
     * 批次 5 起"孤零零一格"不再是合法建筑——门口既要在形状内有一个可通行的相邻格（否则 40006），
     * 又要有一个 4 邻在形状外（否则 40007）；1 格形状连第一个条件都过不了。
     * 所以凡是不关心形状细节的用例，都用这个 2 格形状。
     */
    private List<Map<String, Object>> minimalShape() {
        return List.of(cell(0, 0, 1), cell(0, 1, 0));
    }

    private String newBuilding(String token, String name, List<Map<String, Object>> cells) {
        return newBuilding(token, name, 1, cells);
    }

    private String newBuilding(String token, String name, int destructible, List<Map<String, Object>> cells) {
        ResponseEntity<Map> resp = post("/api/buildings", Map.of(
                "buildingName", name,
                "buildingDesc", "测试建筑",
                "destructible", destructible,
                "cells", cells), token);
        assertThat(resp.getStatusCode()).as("建建筑应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("buildingId").toString();
    }

    /** 建一张地图：先建独立章节（Q-55），再挂一张 n×m 的图。 */
    private String newMap(String token, int rowCount, int colCount) {
        ResponseEntity<Map> chapter = post("/api/chapters",
                Map.of("chapterName", "章节_" + suffix, "chapterContent", "测试正文"), token);
        assertThat(chapter.getStatusCode()).as("建章节应当成功：%s", chapter.getBody()).isEqualTo(HttpStatus.OK);
        String chapterId = data(chapter).get("chapterId").toString();

        ResponseEntity<Map> resp = post("/api/maps", Map.of(
                "chapterId", chapterId,
                "mapName", "地图_" + suffix,
                "rowCount", rowCount,
                "colCount", colCount,
                "mapType", "OUTDOOR"), token);
        assertThat(resp.getStatusCode()).as("建地图应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("mapId").toString();
    }

    private String placeBuilding(String token, String mapId, String buildingId, int originRow, int originCol) {
        ResponseEntity<Map> resp = post("/api/maps/" + mapId + "/buildings",
                Map.of("buildingId", buildingId, "originRow", originRow, "originCol", originCol), token);
        assertThat(resp.getStatusCode()).as("落位应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("mapBuildingId").toString();
    }

    private String shareBuilding(String fromToken, String buildingId, String toToken) {
        ResponseEntity<Map> resp = post("/api/buildings/" + buildingId + "/shares",
                Map.of("toUserId", uidOf(toToken)), fromToken);
        assertThat(resp.getStatusCode()).as("授权应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("shareId").toString();
    }

    private String copyBuilding(String token, String buildingId) {
        ResponseEntity<Map> resp = post("/api/buildings/" + buildingId + "/copy", null, token);
        assertThat(resp.getStatusCode()).as("复制应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("buildingId").toString();
    }

    private String uidOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    /** 从落位列表接口取一条落位（列表项是**平铺的详情视图**，含 `cells`）。 */
    private Map<String, Object> placementRow(String token, String mapId, String placementId) {
        return dataList(get("/api/maps/" + mapId + "/buildings", token)).stream()
                .filter(row -> placementId.equals(row.get("mapBuildingId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("落位列表里应当有这个落位：" + placementId));
    }

    /** 取视图里的 `cells` 数组（建筑的 `cells` 是形状格子，落位的是物化格子）。 */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> cellsOf(Map<String, Object> view) {
        Object cells = view.get("cells");
        assertThat(cells).as("视图应当带 cells").isInstanceOf(List.class);
        return (List<Map<String, Object>>) cells;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> nestedList(ResponseEntity<Map> resp, String field) {
        Object value = data(resp).get(field);
        assertThat(value).as("响应 data.%s 应当是数组", field).isInstanceOf(List.class);
        return (List<Map<String, Object>>) value;
    }
}
