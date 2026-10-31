package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.map.MapCellTypes;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 「格类型体力」基础数据的端到端测试（批次 55 / 契约 §59，2 个管理员端点）。
 *
 * 保护的口径：
 * - **GET 返回五行**（固定顺序 FLOOR / WALL / OBSTACLE / WATER / RUINS），**库中无行时返回默认值**
 *   （FLOOR 1 / WALL 1 / OBSTACLE 1 / WATER 2 / RUINS 1）——「表是空的」与「都是默认值」对调用方等价；
 * - **PUT 是 upsert**：存在则改、不存在则建；返回 `{cellType, staminaCost}`；范围 0~99（0 合法）；
 * - **未知格类型 / 数值缺失 / 越界 → 40000**；非管理员 → 40300；匿名 → 401。
 *
 * 这张表是**全局基础数据**（同一 `mvn test` 内所有测试类共用一个库），每个用例结束都清空
 * `T_CELL_TYPE_STAMINA`，把「无行 = 默认值」这个初始状态还给后面的用例。
 */
class CellTypeStaminaFlowTest extends AbstractApiTest {

    /** 契约 §59 冻结的五行使默认值。 */
    private static final Map<String, Integer> DEFAULTS = Map.of(
            MapCellTypes.FLOOR, 1,
            MapCellTypes.WALL, 1,
            MapCellTypes.OBSTACLE, 1,
            MapCellTypes.WATER, 2,
            MapCellTypes.RUINS, 1);

    /** 固定顺序（与 GET 的返回顺序一致）。 */
    private static final List<String> ORDER = List.of(
            MapCellTypes.FLOOR, MapCellTypes.WALL, MapCellTypes.OBSTACLE,
            MapCellTypes.WATER, MapCellTypes.RUINS);

    @Test
    void getReturnsFiveRowsWithDefaultsWhenNoRowsStored() {
        clearRows();
        String admin = adminToken();

        List<Map<String, Object>> rows = dataList(get("/api/admin/cell-type-stamina", admin));

        assertThat(rows).as("五行固定").hasSize(5);
        assertThat(rows.stream().map(row -> row.get("cellType").toString()).toList())
                .as("顺序固定 FLOOR / WALL / OBSTACLE / WATER / RUINS").containsExactlyElementsOf(ORDER);
        for (Map<String, Object> row : rows) {
            String cellType = row.get("cellType").toString();
            assertThat(row.get("staminaCost")).as("%s 的默认值", cellType)
                    .isEqualTo(DEFAULTS.get(cellType));
        }
    }

    @Test
    void putUpsertsOneRowAndGetReflectsIt() {
        clearRows();
        String admin = adminToken();
        try {
            // 首次 PUT：库中还没有这一行 → 建
            ResponseEntity<Map> created = put("/api/admin/cell-type-stamina/WATER",
                    Map.of("staminaCost", 4), admin);
            assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(data(created).get("cellType")).isEqualTo(MapCellTypes.WATER);
            assertThat(data(created).get("staminaCost")).isEqualTo(4);

            assertThat(rowsByType(admin)).as("GET 立刻生效，其它四行仍是默认值")
                    .containsEntry(MapCellTypes.WATER, 4)
                    .containsEntry(MapCellTypes.FLOOR, 1)
                    .containsEntry(MapCellTypes.RUINS, 1);

            // 再 PUT 同一行：改而不是插（唯一索引 uq_t_cell_type_stamina 下必须 upsert）
            assertThat(data(put("/api/admin/cell-type-stamina/WATER",
                    Map.of("staminaCost", 0), admin)).get("staminaCost")).as("0 合法").isEqualTo(0);
            assertThat(rowsByType(admin)).containsEntry(MapCellTypes.WATER, 0);
            assertThat(jdbc.queryForObject(
                    "select count(*) from public.t_cell_type_stamina where cell_type = ?",
                    Integer.class, MapCellTypes.WATER)).as("upsert 不产生重复行").isEqualTo(1);
        } finally {
            clearRows();
        }
    }

    @Test
    void unknownCellTypeAndInvalidCostAreParamInvalid() {
        clearRows();
        String admin = adminToken();
        try {
            // 未知格类型 → 40000（不是 404：这是参数集合，不是资源定位）
            assertParamInvalid(put("/api/admin/cell-type-stamina/LAVA",
                    Map.of("staminaCost", 1), admin));

            // 数值缺失 / 越界 → 40000；边界 0 / 99 合法
            assertParamInvalid(put("/api/admin/cell-type-stamina/FLOOR", Map.of(), admin));
            assertParamInvalid(put("/api/admin/cell-type-stamina/FLOOR",
                    Map.of("staminaCost", -1), admin));
            assertParamInvalid(put("/api/admin/cell-type-stamina/FLOOR",
                    Map.of("staminaCost", 100), admin));
            assertThat(put("/api/admin/cell-type-stamina/FLOOR",
                    Map.of("staminaCost", 0), admin).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(put("/api/admin/cell-type-stamina/FLOOR",
                    Map.of("staminaCost", 99), admin).getStatusCode()).isEqualTo(HttpStatus.OK);
        } finally {
            clearRows();
        }
    }

    /** 两个端点都只有管理员能调：店家 / 玩家 → 40300；匿名 → 401。 */
    @Test
    void onlyAdminMayReadOrWrite() {
        clearRows();
        String shop = createShopAndLogin("it_cellstam_shop_" + suffix);
        String player = createUserAndLogin("it_cellstam_player_" + suffix, Roles.PLAYER);

        for (String token : List.of(shop, player)) {
            assertError(get("/api/admin/cell-type-stamina", token),
                    HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
            assertError(put("/api/admin/cell-type-stamina/WATER",
                    Map.of("staminaCost", 2), token), HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        }
        assertError(get("/api/admin/cell-type-stamina", null),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
        assertError(put("/api/admin/cell-type-stamina/WATER", Map.of("staminaCost", 2), null),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
        assertThat(jdbc.queryForObject("select count(*) from public.t_cell_type_stamina",
                Integer.class)).as("403 / 401 不得落库").isZero();
    }

    // ==================== 辅助 ====================

    private String adminToken() {
        return createUserAndLogin("it_cellstam_admin_" + suffix, Roles.ADMIN);
    }

    /** GET 的 `{cellType: staminaCost}` 映射（断言「某一行改没改」比逐行比数组更直白）。 */
    private Map<String, Integer> rowsByType(String admin) {
        Map<String, Integer> byType = new java.util.LinkedHashMap<>();
        for (Map<String, Object> row : dataList(get("/api/admin/cell-type-stamina", admin))) {
            byType.put(row.get("cellType").toString(), (Integer) row.get("staminaCost"));
        }
        return byType;
    }

    /** 恢复「无行 = 默认值」的初始状态（基础数据是全局共享的）。 */
    private void clearRows() {
        jdbc.update("delete from public.t_cell_type_stamina");
    }

    private void assertParamInvalid(ResponseEntity<Map> resp) {
        assertError(resp, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody())
                .isEqualTo(code.code());
    }
}
