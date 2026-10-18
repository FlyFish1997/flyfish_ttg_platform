package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 整栋复原（批次 23 / D33，契约 {@code docs/接口契约.md} §30.3）的端到端测试。
 *
 * 只覆盖后端口径：
 * 1. **成功路径**：{@code POST /api/maps/{mapId}/buildings/{mapBuildingId}/restore}——
 *    全部物化格从模板同局部坐标抄回五项、全格非 {@code RUINS}、落位状态回 {@code INTACT}、
 *    **日志恰 1 行**且 6 个字段值正确（日志用 JDBC 查表，不靠接口返回——本批没有日志读接口）；
 * 2. **负控判序**：完好 → 40902、已撤下 → 40902、建筑停用 → 40902、别人的地图 → 40407、
 *    别的图的落位 → 40409；失败时**不复原、不写日志**；
 * 3. **权限**：玩家调 → 40300。
 *
 * ⚠️ 断言强度的关键：整栋 `destroy` **只改 `cell_type`**（其余列不动），所以"只摧毁后直接复原"
 * 是看不出"抄回五项"的——`passable` / `move_cost` 本来就和模板一样。这里刻意制造差异：
 * 逐格 `ruin` 把门口格的 `passable` 落成 0（批次 8 F1 的接口能力），再用 JDBC 注入另一格的
 * 其余列（与既有逐格恢复用例 {@code BuildingFlowTest#restoreCellCopiesTemplateValuesBack} 同一手法）。
 * 这样"复原了"与"没复原"在库里可区分。
 *
 * 「日志写失败 → 复原回滚」由实现保证（同一事务，见 {@code OperationLogService}）；要制造一次
 * 插入失败只能在共享测试库上改表结构，得不偿失，这里不写伪造失败的用例。
 */
class MapBuildingRestoreAllFlowTest extends AbstractApiTest {

    @Autowired
    private ObjectMapper objectMapper;

    // ==================== 成功路径 ====================

    /**
     * 整栋复原成功：物化格五项回到模板值、状态回 INTACT、日志恰 1 行且字段值正确。
     *
     * 形状：门口（`WATER` / `passable=1` / `moveCost=7` / `涉水门口` / `isEntrance=1`）
     * + 内室（`FLOOR` / `passable=1` / `moveCost=3` / `大厅` / `isEntrance=0`）。
     * 数值刻意各不相同，这样"抄错列 / 抄错格"能被断言抓到。
     */
    @Test
    void restoreAllCopiesWholeBuildingBackAndWritesOneLogRow() {
        String token = createShopAndLogin("it_ra1_" + suffix);
        String buildingId = newBuilding(token, "整栋复原楼", 1, List.of(
                Map.of("rowNo", 0, "colNo", 0, "cellType", "WATER", "passable", 1, "moveCost", 7,
                        "effectDesc", "涉水门口", "isEntrance", 1),
                Map.of("rowNo", 0, "colNo", 1, "cellType", "FLOOR", "passable", 1, "moveCost", 3,
                        "effectDesc", "大厅", "isEntrance", 0)));
        String mapName = "复原图_" + suffix;
        String mapId = newMap(token, mapName, 4, 4);
        String placementId = placeBuilding(token, mapId, buildingId, 1, 1);
        String operatorId = uidOf(token);

        // 先整栋摧毁：这是整栋复原的唯一合法前驱状态
        destroy(token, mapId, placementId);
        Timestamp destroyedAt = placementUpdatedAt(placementId);
        assertThat(logCount(placementId)).as("复原之前不该有日志").isZero();

        // 让"摧毁后"与"模板值"真的不同：门口格逐格废墟（passable 缺省 0），内室格 JDBC 注入。
        post("/api/maps/" + mapId + "/buildings/" + placementId + "/cells/1/1/ruin", null, token);
        jdbc.update("update public.t_map_building_cell set passable = 0, move_cost = 99, "
                        + "effect_desc = '被外因改过', is_entrance = 1 "
                        + "where map_building_id = ? and row_no = 1 and col_no = 2",
                placementId);

        ResponseEntity<Map> resp = restoreAll(token, mapId, placementId);

        assertThat(resp.getStatusCode()).as("整栋复原应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> view = data(resp);
        assertThat(view.get("mapBuildingId")).isEqualTo(placementId);
        assertThat(view.get("mapId")).isEqualTo(mapId);
        assertThat(view.get("buildingName")).isEqualTo("整栋复原楼");
        assertThat(view.get("status")).isEqualTo("INTACT");
        assertThat(cellsOf(view)).as("响应应当带全部物化格").hasSize(2);

        // 全格非 RUINS（库里的真凭据）
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_map_building_cell where map_building_id = ? and cell_type = 'RUINS'",
                Integer.class, placementId)).isZero();

        // 抽两格逐项断言：cellType / passable / moveCost / effectDesc / isEntrance 全部回到模板值；
        // 其中门口格的 passable 复原前被落成 0、内室格的其余列被注入，说明"真的抄回来了"。
        assertCell(placementId, 1, 1, "WATER", 1, 7, "涉水门口", 1);
        assertCell(placementId, 1, 2, "FLOOR", 1, 3, "大厅", 0);

        // 落位行：状态回完好、updated_at 刷新
        assertThat(jdbc.queryForObject(
                "select status from public.t_map_building where map_building_id = ?",
                String.class, placementId)).isEqualTo("INTACT");
        assertThat(placementUpdatedAt(placementId)).as("复原应当刷新 updated_at").isAfter(destroyedAt);

        // 操作日志：恰 1 行，字段值逐个对
        List<Map<String, Object>> logs = logsOf(placementId);
        assertThat(logs).as("整栋复原应当写且只写 1 行操作日志").hasSize(1);
        Map<String, Object> log = logs.get(0);
        assertThat(log.get("logId").toString()).as("log_id 由程序生成，32 位").hasSize(32).isNotBlank();
        assertThat(log.get("operatorId")).isEqualTo(operatorId);
        assertThat(log.get("actionType")).isEqualTo("MAP_BUILDING_RESTORE");
        assertThat(log.get("targetType")).isEqualTo("MAP_BUILDING");
        assertThat(log.get("targetId")).isEqualTo(placementId);
        Map<String, Object> detail = parseJson(log.get("detail").toString());
        assertThat(detail).containsEntry("mapId", mapId)
                .containsEntry("mapName", mapName)
                .containsEntry("buildingName", "整栋复原楼");
        assertThat(log.get("createdAt")).isNotNull();
        assertThat(log.get("updatedAt")).isEqualTo(log.get("createdAt"));
    }

    // ==================== 负控：落位状态 ====================

    /** 完好的落位不复原 → 40902，且没写日志。 */
    @Test
    void restoreAllOnIntactPlacementIs40902() {
        String token = createShopAndLogin("it_ra2_" + suffix);
        String buildingId = newBuilding(token, "完好楼", 1, minimalShape());
        String mapId = newMap(token, "完好图_" + suffix, 3, 3);
        String placementId = placeBuilding(token, mapId, buildingId, 0, 0);

        ResponseEntity<Map> resp = restoreAll(token, mapId, placementId);

        assertRejectedWith(resp, HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
        assertThat(jdbc.queryForObject(
                "select status from public.t_map_building where map_building_id = ?",
                String.class, placementId)).isEqualTo("INTACT");
        assertThat(logCount(placementId)).as("被拒的复原不该写日志").isZero();
    }

    /** 已撤下的落位不复原（REMOVED 是终态）→ 40902，且没写日志。 */
    @Test
    void restoreAllOnRemovedPlacementIs40902() {
        String token = createShopAndLogin("it_ra3_" + suffix);
        String buildingId = newBuilding(token, "撤下楼", 1, minimalShape());
        String mapId = newMap(token, "撤下图_" + suffix, 3, 3);
        String placementId = placeBuilding(token, mapId, buildingId, 0, 0);
        destroy(token, mapId, placementId);
        remove(token, mapId, placementId);

        ResponseEntity<Map> resp = restoreAll(token, mapId, placementId);

        assertRejectedWith(resp, HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
        assertThat(jdbc.queryForObject(
                "select status from public.t_map_building where map_building_id = ?",
                String.class, placementId)).isEqualTo("REMOVED");
        assertThat(logCount(placementId)).as("被拒的复原不该写日志").isZero();
    }

    /**
     * 建筑停用（含已删除）时不允许整栋复原 → 40902。
     *
     * 判序上这条在"落位是不是已摧毁"**之前**（契约 §30.3 第 3 条），所以状态是合法的
     * {@code DESTROYED} 也照样拒——顺带证明判序：若先看落位，这条会成功。
     */
    @Test
    void restoreAllOnDisabledBuildingIs40902() {
        String token = createShopAndLogin("it_ra4_" + suffix);
        String buildingId = newBuilding(token, "停用楼", 1, minimalShape());
        String mapId = newMap(token, "停用图_" + suffix, 3, 3);
        String placementId = placeBuilding(token, mapId, buildingId, 0, 0);
        destroy(token, mapId, placementId);
        ResponseEntity<Map> disabled = post("/api/buildings/" + buildingId + "/disable", null, token);
        assertThat(disabled.getStatusCode()).as("停用建筑应当成功：%s", disabled.getBody())
                .isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> resp = restoreAll(token, mapId, placementId);

        assertRejectedWith(resp, HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
        // 没复原：状态仍是 DESTROYED、格子仍是废墟
        assertThat(jdbc.queryForObject(
                "select status from public.t_map_building where map_building_id = ?",
                String.class, placementId)).isEqualTo("DESTROYED");
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_map_building_cell where map_building_id = ? and cell_type = 'RUINS'",
                Integer.class, placementId)).isEqualTo(2);
        assertThat(logCount(placementId)).as("被拒的复原不该写日志").isZero();
    }

    // ==================== 负控：地图归属与路径自洽 ====================

    /**
     * 判序：**最外层的地图先判**。
     *
     * 非归属方 → 地图不可见 → 40407；地图不存在 → 40407；
     * 地图是我的、但落位在另一张图上 → 40409（路径参数不自洽）。
     * 三种失败都不复原、不写日志。
     */
    @Test
    void restoreAllChecksMapVisibilityAndPlacementOwnership() {
        String owner = createShopAndLogin("it_ra5a_" + suffix);
        String other = createShopAndLogin("it_ra5b_" + suffix);
        String buildingId = newBuilding(owner, "归属楼", 1, minimalShape());
        String mapId = newMap(owner, "归属图_" + suffix, 3, 3);
        String placementId = placeBuilding(owner, mapId, buildingId, 0, 0);
        destroy(owner, mapId, placementId);

        // 不是归属方：地图本期只对归属方可见，所以是 40407 而不是 403
        assertRejectedWith(restoreAll(other, mapId, placementId),
                HttpStatus.NOT_FOUND, ErrorCode.MAP_NOT_FOUND);

        // 地图不存在 → 同一层资源问题 → 40407
        assertRejectedWith(restoreAll(owner, "it_no_such_map_" + suffix, placementId),
                HttpStatus.NOT_FOUND, ErrorCode.MAP_NOT_FOUND);

        // 地图是我的、落位属于另一张图 → 40409（拿别的图的落位 id 拼我的地图 id 是矛盾的）
        String anotherMapId = newMap(owner, "另一张图_" + suffix, 3, 3);
        String anotherPlacementId = placeBuilding(owner, anotherMapId, buildingId, 0, 0);
        assertRejectedWith(restoreAll(owner, mapId, anotherPlacementId),
                HttpStatus.NOT_FOUND, ErrorCode.PLACEMENT_NOT_FOUND);

        // 三下都没产生副作用
        assertThat(jdbc.queryForObject(
                "select status from public.t_map_building where map_building_id = ?",
                String.class, placementId)).isEqualTo("DESTROYED");
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_map_building_cell where map_building_id = ? and cell_type = 'RUINS'",
                Integer.class, placementId)).isEqualTo(2);
        assertThat(logCount(placementId)).isZero();
        assertThat(logCount(anotherPlacementId)).isZero();
    }

    // ==================== 权限 ====================

    /** 玩家不能调整栋复原 → 40300（角色判定在归属判定之前，与既有落位动作一致）。 */
    @Test
    void playerCannotRestoreAll() {
        String player = createUserAndLogin("it_ra6_" + suffix, Roles.PLAYER);
        String placementId = "it_placement_" + suffix;

        ResponseEntity<Map> resp = restoreAll(player, "it_map_" + suffix, placementId);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());
        assertThat(logCount(placementId)).isZero();
    }

    // ==================== 「本批唯一写入点」====================

    /**
     * 逐格恢复**不写**操作日志：§30.2 说日志是「关键写操作留痕」，§30.3 只把
     * 整栋复原定为本批的写入点。这条用例把"逐格恢复会不会顺手写一行"钉住——
     * 若哪天有人给逐格恢复补日志，这里会红。
     */
    @Test
    void singleCellRestoreDoesNotWriteOperationLog() {
        String token = createShopAndLogin("it_ra7_" + suffix);
        String buildingId = newBuilding(token, "逐格恢复不记日志", 1, minimalShape());
        String mapId = newMap(token, "逐格图_" + suffix, 3, 3);
        String placementId = placeBuilding(token, mapId, buildingId, 0, 0);
        destroy(token, mapId, placementId);

        ResponseEntity<Map> resp = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/cells/0/0/restore", null, token);

        assertThat(resp.getStatusCode()).as("逐格恢复应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        // 只恢复了一格，另一格还是废墟 → 落位仍是已摧毁（§12.3 例外条款的反面）
        assertThat(data(resp).get("status")).isEqualTo("DESTROYED");
        assertThat(logCount(placementId)).as("逐格恢复不是本批的日志写入点").isZero();
    }

    // ==================== 辅助 ====================

    /** 形状里的一格：默认 FLOOR / passable=1 / moveCost=1，只区分是否出入口。 */
    private Map<String, Object> cell(int rowNo, int colNo, int isEntrance) {
        return Map.of("rowNo", rowNo, "colNo", colNo, "cellType", "FLOOR",
                "passable", 1, "moveCost", 1, "isEntrance", isEntrance);
    }

    /** 最小合法形状（门口 + 一格可通行内室，满足 §13.1 的门口三条校验）。 */
    private List<Map<String, Object>> minimalShape() {
        return List.of(cell(0, 0, 1), cell(0, 1, 0));
    }

    private String newBuilding(String token, String name, int destructible,
                               List<Map<String, Object>> cells) {
        ResponseEntity<Map> resp = post("/api/buildings", Map.of(
                "buildingName", name,
                "buildingDesc", "测试建筑",
                "destructible", destructible,
                "cells", cells), token);
        assertThat(resp.getStatusCode()).as("建建筑应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("buildingId").toString();
    }

    /** 建一张地图：先建独立章节（Q-55），再挂一张 n×m 的图。 */
    private String newMap(String token, String mapName, int rowCount, int colCount) {
        ResponseEntity<Map> chapter = post("/api/chapters",
                Map.of("chapterName", "章_" + suffix, "chapterContent", "测试正文"), token);
        assertThat(chapter.getStatusCode()).as("建章节应当成功：%s", chapter.getBody())
                .isEqualTo(HttpStatus.OK);
        String chapterId = data(chapter).get("chapterId").toString();

        ResponseEntity<Map> resp = post("/api/maps", Map.of(
                "chapterId", chapterId,
                "mapName", mapName,
                "rowCount", rowCount,
                "colCount", colCount,
                "mapType", "OUTDOOR"), token);
        assertThat(resp.getStatusCode()).as("建地图应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("mapId").toString();
    }

    private String placeBuilding(String token, String mapId, String buildingId,
                                 int originRow, int originCol) {
        ResponseEntity<Map> resp = post("/api/maps/" + mapId + "/buildings",
                Map.of("buildingId", buildingId, "originRow", originRow, "originCol", originCol), token);
        assertThat(resp.getStatusCode()).as("落位应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("mapBuildingId").toString();
    }

    private void destroy(String token, String mapId, String placementId) {
        ResponseEntity<Map> resp = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/destroy", null, token);
        assertThat(resp.getStatusCode()).as("摧毁应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private void remove(String token, String mapId, String placementId) {
        ResponseEntity<Map> resp = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/remove", null, token);
        assertThat(resp.getStatusCode()).as("撤下应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private ResponseEntity<Map> restoreAll(String token, String mapId, String placementId) {
        return post("/api/maps/" + mapId + "/buildings/" + placementId + "/restore", null, token);
    }

    private void assertRejectedWith(ResponseEntity<Map> resp, HttpStatus status, ErrorCode expected) {
        assertThat(resp.getStatusCode()).as("整栋复原应当被拒：%s", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody().get("code")).as("错误码").isEqualTo(expected.code());
    }

    private String uidOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    private Timestamp placementUpdatedAt(String placementId) {
        return jdbc.queryForObject(
                "select updated_at from public.t_map_building where map_building_id = ?",
                Timestamp.class, placementId);
    }

    /** 按目标落位查日志行（本批没有日志读接口，只能 JDBC 查表）。 */
    private List<Map<String, Object>> logsOf(String placementId) {
        return jdbc.queryForList(
                "select log_id as \"logId\", operator_id as \"operatorId\", action_type as \"actionType\", "
                        + "target_type as \"targetType\", target_id as \"targetId\", detail as \"detail\", "
                        + "created_at as \"createdAt\", updated_at as \"updatedAt\" "
                        + "from public.t_operation_log "
                        + "where target_type = 'MAP_BUILDING' and target_id = ?",
                placementId);
    }

    private int logCount(String placementId) {
        return jdbc.queryForObject(
                "select count(*) from public.t_operation_log "
                        + "where target_type = 'MAP_BUILDING' and target_id = ?",
                Integer.class, placementId);
    }

    /** 断言某一格五项（`cellType / passable / moveCost / effectDesc / isEntrance`）的库内值。 */
    private void assertCell(String placementId, int rowNo, int colNo,
                            String cellType, int passable, int moveCost,
                            String effectDesc, int isEntrance) {
        Map<String, Object> row = jdbc.queryForMap(
                "select cell_type as \"cellType\", passable as \"passable\", move_cost as \"moveCost\", "
                        + "effect_desc as \"effectDesc\", is_entrance as \"isEntrance\" "
                        + "from public.t_map_building_cell "
                        + "where map_building_id = ? and row_no = ? and col_no = ?",
                placementId, rowNo, colNo);
        assertThat(row.get("cellType")).as("格 %s,%s 的 cell_type", rowNo, colNo).isEqualTo(cellType);
        assertThat(row.get("passable")).as("格 %s,%s 的 passable", rowNo, colNo).isEqualTo(passable);
        assertThat(row.get("moveCost")).as("格 %s,%s 的 move_cost", rowNo, colNo).isEqualTo(moveCost);
        assertThat(row.get("effectDesc")).as("格 %s,%s 的 effect_desc", rowNo, colNo).isEqualTo(effectDesc);
        assertThat(row.get("isEntrance")).as("格 %s,%s 的 is_entrance", rowNo, colNo).isEqualTo(isEntrance);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> cellsOf(Map<String, Object> view) {
        Object cells = view.get("cells");
        assertThat(cells).as("视图应当带 cells").isInstanceOf(List.class);
        return (List<Map<String, Object>>) cells;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseJson(String json) {
        return objectMapper.readValue(json, Map.class);
    }
}
