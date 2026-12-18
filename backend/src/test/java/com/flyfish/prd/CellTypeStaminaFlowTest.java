package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.map.MapCellTypes;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 「格类型体力」基础数据的端到端测试（契约 §59；契约 §62 改口径）。
 *
 * 保护的口径：
 * - **码值来源 = 字典 `MAP_CELL_TYPE` 的全部行**（含停用，按 `sortNo` 排序）：
 *   `GET` 每行 `{cellType, cellTypeLabel, status, staminaCost}`；种子里的九行默认值是
 *   SWAMP = 2、其余八类（含 2026-12-18 追加的 SNOW 雪地）= 1；**新增类型默认 1**；
 * - **`GET` 权限 = `SHOP_OR_ADMIN`**：店家 200、玩家 `40300`、匿名 `401`；
 *   **`PUT` 仍仅管理员**（店家 / 玩家 `40300`）；
 * - **`PUT` 是 upsert**：存在则改、不存在则建；0~99（0 合法）；码值必须**存在于字典（含已停用）**
 *   否则 `40000`；数值缺失 / 越界同样 `40000`；
 * - **建图取表值**：补建指定类型缺格时 `move_cost` 取该类型的 `staminaCost`（此前新增码值也走这条）。
 *
 * 这张表与字典都是**全局基础数据**（同一 `mvn test` 内所有测试类共用一个库）：
 * - `T_CELL_TYPE_STAMINA` 每个用例结束清空（「无行 = 默认值」的初始状态还给其它用例）；
 * - 本类新增的字典码值（唯一后缀）在 `finally` 里从 `T_DICT_ITEM` 物理删掉——没有删除接口是产品口径，
 *   测试夹具要自己收拾干净，否则会污染 `SchemaInitTest` 对 `MAP_CELL_TYPE` 五行的逐字断言。
 */
class CellTypeStaminaFlowTest extends AbstractApiTest {

    /** 字典类型（契约 §62.1 第 1 条：码值唯一真源）。 */
    private static final String MAP_CELL_TYPE = "MAP_CELL_TYPE";

    /**
     * 种子九行的默认值（D158 / 批次 134 拍板：沼泽难走 = 2、其余七类 = 1；2026-12-18 追加 SNOW = 1）。
     *
     * `WATER` 不再是 2：它现在**默认不可通行**，走不进去，单列一个消耗值没有意义；
     * 2 点消耗跟着「难走但能走」的那一类落到 `SWAMP` 身上。
     */
    private static final Map<String, Integer> DEFAULTS = Map.of(
            MapCellTypes.GRASS, 1,
            MapCellTypes.SOIL, 1,
            MapCellTypes.STONE, 1,
            MapCellTypes.WOOD, 1,
            MapCellTypes.SWAMP, 2,
            MapCellTypes.WATER, 1,
            MapCellTypes.RUINS, 1,
            MapCellTypes.OBSTACLE, 1,
            MapCellTypes.SNOW, 1);

    /** 固定顺序（字典 `sortNo` = 1..9，与 GET 的返回顺序一致）。 */
    private static final List<String> ORDER = List.of(
            MapCellTypes.GRASS, MapCellTypes.SOIL, MapCellTypes.STONE, MapCellTypes.WOOD,
            MapCellTypes.SWAMP, MapCellTypes.WATER, MapCellTypes.RUINS, MapCellTypes.OBSTACLE,
            MapCellTypes.SNOW);

    /** 种子九行的中文标签（与 `schema.sql` 的字典种子逐字一致）。 */
    private static final Map<String, String> LABELS = Map.of(
            MapCellTypes.GRASS, "草地",
            MapCellTypes.SOIL, "泥土地",
            MapCellTypes.STONE, "石头地",
            MapCellTypes.WOOD, "木板地",
            MapCellTypes.SWAMP, "沼泽",
            MapCellTypes.WATER, "水域",
            MapCellTypes.RUINS, "废墟",
            MapCellTypes.OBSTACLE, "障碍物",
            MapCellTypes.SNOW, "雪地");

    // ==================== GET：全部字典码值 + 默认值 ====================

    @Test
    void getReturnsAllDictionaryCellTypesWithDefaultsWhenNoRowsStored() {
        clearRows();
        String admin = adminToken();

        List<Map<String, Object>> rows = dataList(get("/api/admin/cell-type-stamina", admin));

        assertThat(rows).as("码值 = 字典 MAP_CELL_TYPE 的全部行（种子 9 行）").hasSize(9);
        assertThat(rows.stream().map(row -> row.get("cellType").toString()).toList())
                .as("顺序 = 字典 sortNo 升序").containsExactlyElementsOf(ORDER);
        for (Map<String, Object> row : rows) {
            String cellType = row.get("cellType").toString();
            assertThat(row).as("%s 的四个字段", cellType)
                    .containsKeys("cellType", "cellTypeLabel", "status", "staminaCost");
            assertThat(row.get("cellTypeLabel")).as("%s 的字典标签", cellType)
                    .isEqualTo(LABELS.get(cellType));
            assertThat(row.get("status")).as("%s 启用", cellType)
                    .isEqualTo(1);
            assertThat(row.get("staminaCost")).as("%s 的默认消耗", cellType)
                    .isEqualTo(DEFAULTS.get(cellType));
        }
    }

    // ==================== 权限：店家可读、写仍仅管理员 ====================

    @Test
    void shopMayReadButOnlyAdminMayWrite() {
        clearRows();
        String shop = createShopAndLogin("it_cellstam_shop_" + suffix);
        String player = createUserAndLogin("it_cellstam_player_" + suffix, Roles.PLAYER);

        // GET：店家 200 且含五行默认值（地图编辑器要自动带入消耗，§62.1 第 2 条）
        Map<String, Integer> shopRows = rowsByType(shop);
        assertThat(shopRows).as("店家可读").hasSize(9);
        assertThat(shopRows).containsEntry(MapCellTypes.SWAMP, 2).containsEntry(MapCellTypes.GRASS, 1)
                .containsEntry(MapCellTypes.SNOW, 1);
        // 玩家不在 SHOP_OR_ADMIN 里 → 40300；匿名 → 401
        assertError(get("/api/admin/cell-type-stamina", player),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertError(get("/api/admin/cell-type-stamina", null),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);

        // PUT：店家 / 玩家都是 40300，匿名 401；且一行都不落库
        for (String token : List.of(shop, player)) {
            assertError(put("/api/admin/cell-type-stamina/WATER",
                    Map.of("staminaCost", 2), token), HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        }
        assertError(put("/api/admin/cell-type-stamina/WATER", Map.of("staminaCost", 2), null),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
        assertThat(jdbc.queryForObject("select count(*) from public.t_cell_type_stamina",
                Integer.class)).as("403 / 401 不得落库").isZero();
    }

    // ==================== PUT 既有口径（upsert / 校验） ====================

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
            assertThat(data(created).get("cellTypeLabel")).as("PUT 也回字典标签").isEqualTo("水域");
            assertThat(data(created).get("status")).isEqualTo(1);
            assertThat(data(created).get("staminaCost")).isEqualTo(4);

            assertThat(rowsByType(admin)).as("GET 立刻生效，其它七行仍是默认值")
                    .containsEntry(MapCellTypes.WATER, 4)
                    .containsEntry(MapCellTypes.GRASS, 1)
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
            // 字典里没有的码值 → 40000（不是 404：这是参数集合，不是资源定位）
            assertParamInvalid(put("/api/admin/cell-type-stamina/NO_SUCH_TYPE_" + suffix.toUpperCase(),
                    Map.of("staminaCost", 1), admin));
            // 大小写不同也算不存在（码值是精确值，不做归一化）
            assertParamInvalid(put("/api/admin/cell-type-stamina/water",
                    Map.of("staminaCost", 1), admin));

            // 数值缺失 / 越界 → 40000；边界 0 / 99 合法
            assertParamInvalid(put("/api/admin/cell-type-stamina/GRASS", Map.of(), admin));
            assertParamInvalid(put("/api/admin/cell-type-stamina/GRASS",
                    Map.of("staminaCost", -1), admin));
            assertParamInvalid(put("/api/admin/cell-type-stamina/GRASS",
                    Map.of("staminaCost", 100), admin));
            assertThat(put("/api/admin/cell-type-stamina/GRASS",
                    Map.of("staminaCost", 0), admin).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(put("/api/admin/cell-type-stamina/GRASS",
                    Map.of("staminaCost", 99), admin).getStatusCode()).isEqualTo(HttpStatus.OK);
        } finally {
            clearRows();
        }
    }

    // ==================== 新增字典码值：自动出现 + PUT 读回 + 建图取表值 ====================

    /**
     * §62.1 第 1、2、4 条：管理员经**字典端点**新增一个 `MAP_CELL_TYPE` 码值 →
     * 「格类型体力」GET **自动出现**该行且默认 `staminaCost = 1`；PUT 改 3 → 读回 3；
     * 建图补建该类型缺格时 `move_cost` 取表值 3（既有的「建图取表值」口径对新增类型同样成立）。
     */
    @Test
    void adminAddedDictCodeAppearsWithDefaultThenPutAndMapBuildingUseIt() {
        clearRows();
        String admin = adminToken();
        String shop = createShopAndLogin("it_cellstam_b61_shop_" + suffix);
        String code = uniqueCode("LAVA");
        String dictId = null;
        try {
            // ① 管理员在「基础数据维护 → 字典」新增类型（没有新接口：就是既有字典端点）
            Map<String, Object> created = data(post("/api/dicts/" + MAP_CELL_TYPE,
                    Map.of("itemCode", code, "itemLabel", "熔岩", "sortNo", 90), admin));
            dictId = created.get("dictId").toString();
            assertThat(created.get("itemCode")).isEqualTo(code);

            // ② GET 自动出现该行，默认消耗 1（新增码值的默认值）
            Map<String, Object> added = rowOf(admin, code);
            assertThat(added.get("cellTypeLabel")).as("标签来自字典").isEqualTo("熔岩");
            assertThat(added.get("status")).as("新建码值恒启用").isEqualTo(1);
            assertThat(added.get("staminaCost")).as("新增码值默认 1").isEqualTo(1);
            // 店家读也看得到（地图编辑器要按类型带入消耗）
            assertThat(rowOf(shop, code).get("staminaCost")).as("店家可读新类型").isEqualTo(1);

            // ③ PUT 新码值 → 3；GET 读回 3
            ResponseEntity<Map> updated = put("/api/admin/cell-type-stamina/" + code,
                    Map.of("staminaCost", 3), admin);
            assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(data(updated).get("staminaCost")).isEqualTo(3);
            assertThat(data(updated).get("cellTypeLabel")).isEqualTo("熔岩");
            assertThat(rowOf(shop, code).get("staminaCost")).as("店家读回表值").isEqualTo(3);

            // ④ 建图取表值：建图（默认 GRASS）→ 删一格 → 用新类型补建，不给 moveCost → 取表值 3
            String mapId = createMap(shop, createStandaloneChapter(shop, "批次61新类型图"), 3, 3);
            assertThat(cellAt(shop, mapId, 0, 0).get("moveCost"))
                    .as("建图默认 GRASS 的消耗仍取默认值 1").isEqualTo(1);
            jdbc.update("delete from public.t_map_cell where map_id = ? and row_no = ? and col_no = ?",
                    mapId, 1, 1);
            assertThat(put("/api/maps/" + mapId + "/cells", Map.of("cells", List.of(
                    Map.of("rowNo", 1, "colNo", 1, "cellType", code))), shop)
                    .getStatusCode()).as("补建新类型格应当成功").isEqualTo(HttpStatus.OK);
            assertThat(cellAt(shop, mapId, 1, 1).get("cellType")).isEqualTo(code);
            assertThat(cellAt(shop, mapId, 1, 1).get("moveCost"))
                    .as("补建的新类型格取表值 3").isEqualTo(3);
        } finally {
            clearRows();
            deleteDictItem(dictId);
        }
    }

    // ==================== 停用码值：仍出现在 GET、仍可 PUT（含停用） ====================

    /**
     * §62.1 第 2、3 条：字典里**停用**的类型：
     * - 仍出现在「格类型体力」GET（带 `status = 0`）——停用只影响编辑器下拉，不抹掉基础数据；
     * - 仍可被管理员 PUT（「含已停用」的码值合法）；
     * - 公开字典读（`GET /api/dicts/MAP_CELL_TYPE`，只出启用项）里**不出现**它。
     */
    @Test
    void disabledDictCodeStillListedAndPuttable() {
        clearRows();
        String admin = adminToken();
        String shop = createShopAndLogin("it_cellstam_b61_shop2_" + suffix);
        String code = uniqueCode("BOG");
        String dictId = null;
        try {
            Map<String, Object> created = data(post("/api/dicts/" + MAP_CELL_TYPE,
                    Map.of("itemCode", code, "itemLabel", "沼泽", "sortNo", 91), admin));
            dictId = created.get("dictId").toString();
            assertThat(post("/api/dicts/" + MAP_CELL_TYPE + "/items/" + dictId + "/disable",
                    null, admin).getStatusCode()).as("停用字典项").isEqualTo(HttpStatus.OK);

            // ① GET（管理员 / 店家都）列出该行，status = 0，默认消耗 1
            Map<String, Object> disabled = rowOf(admin, code);
            assertThat(disabled.get("status")).as("停用码值也返回，status = 0").isEqualTo(0);
            assertThat(disabled.get("staminaCost")).as("无行 → 默认 1").isEqualTo(1);
            assertThat(rowOf(shop, code).get("status")).as("店家读同样含停用行").isEqualTo(0);

            // ② 公开字典读只出启用项 → 不含它（编辑器下拉据此不出现停用类型）
            List<Map<String, Object>> enabledDict = dataList(get("/api/dicts/" + MAP_CELL_TYPE, shop));
            assertThat(enabledDict.stream().map(row -> row.get("itemCode")))
                    .as("停用类型不出现在公开字典读").doesNotContain(code);

            // ③ 停用码值仍可 PUT（含已停用），返回的 status 仍是 0
            ResponseEntity<Map> updated = put("/api/admin/cell-type-stamina/" + code,
                    Map.of("staminaCost", 4), admin);
            assertThat(updated.getStatusCode()).as("停用码值仍可设值").isEqualTo(HttpStatus.OK);
            assertThat(data(updated).get("staminaCost")).isEqualTo(4);
            assertThat(data(updated).get("status")).isEqualTo(0);
            assertThat(rowOf(admin, code).get("staminaCost")).isEqualTo(4);
        } finally {
            clearRows();
            deleteDictItem(dictId);
        }
    }

    // ==================== 辅助 ====================

    private String adminToken() {
        return createUserAndLogin("it_cellstam_admin_" + suffix, Roles.ADMIN);
    }

    /** 每次运行唯一的字典码值（大写字母 / 数字 / 下划线；避免上次残留撞 40932）。 */
    private String uniqueCode(String prefix) {
        return prefix + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
    }

    /** GET 的 `{cellType: staminaCost}` 映射（断言「某一行改没改」比逐行比数组更直白）。 */
    private Map<String, Integer> rowsByType(String token) {
        Map<String, Integer> byType = new LinkedHashMap<>();
        for (Map<String, Object> row : dataList(get("/api/admin/cell-type-stamina", token))) {
            byType.put(row.get("cellType").toString(), (Integer) row.get("staminaCost"));
        }
        return byType;
    }

    /** GET 里某个格类型那一行；不存在 → 断言失败。 */
    private Map<String, Object> rowOf(String token, String cellType) {
        return dataList(get("/api/admin/cell-type-stamina", token)).stream()
                .filter(row -> cellType.equals(row.get("cellType")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("GET 里没有格类型 " + cellType));
    }

    /** 建独立章节（地图挂它，无需剧本）。 */
    private String createStandaloneChapter(String token, String name) {
        ResponseEntity<Map> resp = post("/api/chapters",
                Map.of("chapterName", name + "_" + suffix, "chapterContent", "正文"), token);
        assertThat(resp.getStatusCode()).as("建独立章节应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("chapterId").toString();
    }

    private String createMap(String token, String chapterId, int rowCount, int colCount) {
        ResponseEntity<Map> resp = post("/api/maps", Map.of(
                "chapterId", chapterId, "mapName", "批次61图_" + suffix,
                "rowCount", rowCount, "colCount", colCount, "mapType", "INDOOR"), token);
        assertThat(resp.getStatusCode()).as("建图应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("mapId").toString();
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
     * 恢复「无行 = 默认值」的初始状态（基础数据是全局共享的）。
     * `T_CELL_TYPE_STAMINA` 每个用例结束都清空。
     */
    private void clearRows() {
        jdbc.update("delete from public.t_cell_type_stamina");
    }

    /**
     * 删掉本类新增的字典项（夹具清理；产品上字典**只停用不物理删除**）。
     *
     * 必须真删：`SchemaInitTest` 对 `MAP_CELL_TYPE` 的 9 行标签做逐字断言，
     * 残留一个测试类型就会让那条断言在别的测试类里红。
     */
    private void deleteDictItem(String dictId) {
        if (dictId != null) {
            jdbc.update("delete from public.t_dict_item where dict_id = ?", dictId);
        }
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
