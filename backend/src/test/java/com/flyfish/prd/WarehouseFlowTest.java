package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 仓库模块的端到端测试（批次 24 / D34，契约 §31.1–§31.4、§31.6、§31.7）。
 *
 * 覆盖（与 task-5 的验收项一一对应）：
 *
 * | 判据 | 用例 |
 * |---|---|
 * | 懒建 + 初始容量 100 + 幂等（不建第二个） | {@link #lazyCreateInitialCapacity100AndIdempotent()} |
 * | 明细只出 HELD、`usedVolume = Σ(volume × quantity)` | {@link #detailListsHeldRowsAndComputesUsedVolume()} |
 * | 容量 0 / 999 边界、越界 `40000` | {@link #capacityAcceptsBoundariesAndRejectsOutOfRange()} |
 * | 低于已占 → `40926`，恰好等于已占允许 | {@link #capacityBelowUsedVolumeIsRejected()} |
 * | 发放：可堆叠合并单行 / 不可堆叠多行 / 数量校验 | {@link #grantMergesStackableAndKeepsNonStackableRows()} |
 * | 发放：超容量 `40017`、停用 `40000`、不存在 `40415` | {@link #grantOverCapacityAndDisabledItemsAreRejected()} |
 * | 组闸：同组放行 / 跨组 `40925` / 管理员不受限 | {@link #groupGateAllowsSameGroupAndAdminButRejectsCrossGroup()} |
 * | 组闸：两侧 NULL 视为同组、只有一侧 NULL 是跨组 | {@link #groupGateTreatsTwoNullsAsSameGroupAndOneNullAsCrossGroup()} |
 * | 组闸：组停用 `40902` | {@link #groupGateRejectsDisabledGroup()} |
 * | 权限：玩家调管理端点 / 店家与管理员调玩家端点 → `40300` | {@link #playerEndpointAndManagementEndpointsAreRoleSeparated()} |
 * | 目标不存在 `40400` / 非 PLAYER `40000` | {@link #managedTargetsMustExistAndBePlayers()} |
 * | 容量调整写 1 行操作日志、发放不写 | {@link #capacityAdjustWritesOneOperationLogRowPerAdjustment()} |
 *
 * 断言都能区分「成功」与「没生效」：每个成功用例都会回查库（容量 / 行数 / 已占体积），
 * 每个失败用例都会断言库里一个字节没动（`warehouseCount` / `capacityInDb` / `heldRowCount`）。
 * 数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）。
 */
class WarehouseFlowTest extends AbstractApiTest {

    // ==================== 懒建与明细 ====================

    @Test
    void lazyCreateInitialCapacity100AndIdempotent() {
        CreatedUser player = createPlayer("it_wh_lazy_" + suffix, null);
        CreatedUser other = createPlayer("it_wh_lazy2_" + suffix, null);

        // 首次 GET 之前一行都没有
        assertThat(warehouseCount(player.userId())).isZero();

        Map<String, Object> view = myWarehouse(player.token());
        assertThat(view.get("userId")).as("明细里的 userId 必须是被查的玩家").isEqualTo(player.userId());
        assertThat(view.get("warehouseId")).as("懒建返回新仓库 id").isNotNull();
        assertThat(view.get("capacity")).as("新建仓库容量默认 100").isEqualTo(100);
        assertThat(view.get("usedVolume")).as("空仓库已占体积 0").isEqualTo(0);
        assertThat(rowsOf(view)).as("空仓库明细为空").isEmpty();

        String warehouseId = view.get("warehouseId").toString();
        assertThat(warehouseCount(player.userId())).isEqualTo(1);
        assertThat(capacityInDb(player.userId())).isEqualTo(100);

        // 再 GET 一次：复用同一行，不建第二个（uq_t_warehouse_user_id 的业务面）
        Map<String, Object> again = myWarehouse(player.token());
        assertThat(again.get("warehouseId")).isEqualTo(warehouseId);
        assertThat(warehouseCount(player.userId())).isEqualTo(1);

        // 另一个玩家有自己的仓库（不是共用一个）
        String otherWarehouseId = myWarehouse(other.token()).get("warehouseId").toString();
        assertThat(otherWarehouseId).isNotEqualTo(warehouseId);
        assertThat(warehouseCount(other.userId())).isEqualTo(1);
    }

    @Test
    void detailListsHeldRowsAndComputesUsedVolume() {
        String admin = adminToken();
        CreatedUser player = createPlayer("it_wh_detail_" + suffix, null);

        String sword = createItem(admin, weaponBody("明细剑-" + suffix, 3));
        String potion = createItem(admin, consumableBody("明细药水-" + suffix, 2));

        grantOk(admin, player.userId(), sword, 1);
        grantOk(admin, player.userId(), potion, 3);

        Map<String, Object> view = myWarehouse(player.token());
        // usedVolume = 3 × 1 + 2 × 3 = 9（只算 HELD，按 Σ(volume × quantity)）
        assertThat(view.get("usedVolume")).isEqualTo(9);
        assertThat(rowsOf(view)).hasSize(2);

        Map<String, Object> swordRow = rowByItemId(view, sword);
        assertThat(swordRow.get("itemName")).isEqualTo("明细剑-" + suffix);
        assertThat(swordRow.get("itemType")).isEqualTo("WEAPON");
        assertThat(swordRow.get("volume")).isEqualTo(3);
        assertThat(swordRow.get("quantity")).isEqualTo(1);
        assertThat(swordRow.get("warehouseItemId")).isNotNull();
        assertThat(swordRow.keySet()).as("明细行字段与 §31.4 第一行一致")
                .contains("warehouseItemId", "itemId", "itemName", "itemType", "armorPart",
                        "volume", "capacity", "stackable", "quantity", "createdAt", "updatedAt");

        assertThat(data(myWarehouseResp(player.token())).get("userId")).isEqualTo(player.userId());
        // 库侧再算一遍：接口值不是"只靠内存拼出来的"
        assertThat(usedVolumeInDb(player.userId())).isEqualTo(9);

        // 只出 HELD 行：直接塞一条已移除行（取货扣到 0 的行就长这样），明细与已占体积都不该变
        String warehouseId = view.get("warehouseId").toString();
        String removedItem = createItem(admin, weaponBody("已移除剑-" + suffix, 50));
        insertWarehouseItem("it_wh_removed_" + suffix, warehouseId, removedItem, 5, "REMOVED");

        Map<String, Object> afterRemoved = myWarehouse(player.token());
        assertThat(rowsOf(afterRemoved)).as("明细只出 HELD 行").hasSize(2);
        assertThat(afterRemoved.get("usedVolume")).as("REMOVED 行不占体积").isEqualTo(9);
    }

    // ==================== 容量调整 ====================

    @Test
    void capacityAcceptsBoundariesAndRejectsOutOfRange() {
        String admin = adminToken();
        CreatedUser player = createPlayer("it_wh_cap_" + suffix, null);

        // 调容量也会懒建（契约 §31.2：首次调容量时按 user_id 建）
        assertThat(warehouseCount(player.userId())).isZero();
        assertThat(adjustOk(admin, player.userId(), 0).get("capacity")).isEqualTo(0);
        assertThat(capacityInDb(player.userId())).isZero();
        assertThat(warehouseCount(player.userId())).isEqualTo(1);

        assertThat(adjustOk(admin, player.userId(), 999).get("capacity")).isEqualTo(999);
        assertThat(capacityInDb(player.userId())).isEqualTo(999);

        // 越界 / 缺字段 → 40000，且库里的值不变
        assertError(adjust(admin, player.userId(), 1000),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertError(adjust(admin, player.userId(), -1),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertError(adjust(admin, player.userId(), null),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertThat(capacityInDb(player.userId())).as("失败不得改库").isEqualTo(999);
    }

    @Test
    void capacityBelowUsedVolumeIsRejected() {
        String admin = adminToken();
        CreatedUser player = createPlayer("it_wh_below_" + suffix, null);

        String heavy = createItem(admin, weaponBody("低于已占剑-" + suffix, 3));
        grantOk(admin, player.userId(), heavy, 1);
        assertThat(usedVolumeInDb(player.userId())).isEqualTo(3);

        assertError(adjust(admin, player.userId(), 2),
                HttpStatus.CONFLICT, ErrorCode.WAREHOUSE_CAPACITY_BELOW_USED.code());
        assertThat(capacityInDb(player.userId())).as("40926 时容量不得改").isEqualTo(100);

        // 恰好等于已占体积：允许（"不得低于"是 ≤ 边界，不是 <）
        assertThat(adjustOk(admin, player.userId(), 3).get("capacity")).isEqualTo(3);
        assertThat(capacityInDb(player.userId())).isEqualTo(3);
    }

    // ==================== 发放 ====================

    @Test
    void grantMergesStackableAndKeepsNonStackableRows() {
        String admin = adminToken();
        CreatedUser player = createPlayer("it_wh_grant_" + suffix, null);

        // 可堆叠：两次发放合并成一行、数量累加
        String potion = createItem(admin, consumableBody("合并药水-" + suffix, 1));
        grantOk(admin, player.userId(), potion, 2);
        grantOk(admin, player.userId(), potion, 3);
        assertThat(heldRowCount(player.userId(), potion)).as("可堆叠物品同一仓库只保留一行").isEqualTo(1);
        assertThat(rowByItemId(myWarehouse(player.token()), potion).get("quantity")).isEqualTo(5);

        // 不可堆叠：同一物品两次发放 = 两行，各 1（不建 (warehouse_id,item_id) 唯一索引的理由）
        String weapon = createItem(admin, weaponBody("不可堆叠剑-" + suffix, 1));
        grantOk(admin, player.userId(), weapon, 1);
        grantOk(admin, player.userId(), weapon, 1);
        assertThat(heldRowCount(player.userId(), weapon)).isEqualTo(2);

        // 不可堆叠 quantity 必须为 1 → 40000，且不加行
        assertError(grant(admin, player.userId(), weapon, 2),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertThat(heldRowCount(player.userId(), weapon)).isEqualTo(2);
        // quantity < 1 → 40000
        assertError(grant(admin, player.userId(), potion, 0),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertThat(rowByItemId(myWarehouse(player.token()), potion).get("quantity")).isEqualTo(5);

        // quantity 省略按 1
        String dagger = createItem(admin, weaponBody("省略数量匕首-" + suffix, 1));
        grantOk(admin, player.userId(), dagger, null);
        assertThat(heldRowCount(player.userId(), dagger)).isEqualTo(1);

        // usedVolume = 5 + 2 + 1 = 8
        assertThat(usedVolumeInDb(player.userId())).isEqualTo(8);
    }

    @Test
    void grantOverCapacityAndDisabledItemsAreRejected() {
        String admin = adminToken();
        CreatedUser player = createPlayer("it_wh_over_" + suffix, null);

        // 容量 100：先发一件体积 60 的（成功），再发一件 → 120 超容量 → 40017
        String big = createItem(admin, weaponBody("超容量大剑-" + suffix, 60));
        grantOk(admin, player.userId(), big, 1);
        assertThat(usedVolumeInDb(player.userId())).isEqualTo(60);

        assertError(grant(admin, player.userId(), big, 1),
                HttpStatus.BAD_REQUEST, ErrorCode.WAREHOUSE_CAPACITY_EXCEEDED.code());
        assertThat(heldRowCount(player.userId(), big)).as("超容量时不得加行").isEqualTo(1);
        assertThat(usedVolumeInDb(player.userId())).isEqualTo(60);

        // 可堆叠物品按合并后的总量算：体积 30 × 4 = 120 > 100 → 40017，一行都不建
        String stackable = createItem(admin, consumableBody("超容量药水-" + suffix, 30));
        assertError(grant(admin, player.userId(), stackable, 4),
                HttpStatus.BAD_REQUEST, ErrorCode.WAREHOUSE_CAPACITY_EXCEEDED.code());
        assertThat(heldRowCount(player.userId(), stackable)).isZero();
        assertThat(usedVolumeInDb(player.userId())).isEqualTo(60);

        // 停用物品不能发放（40000），不存在的物品 → 40415
        String disabled = createItem(admin, consumableBody("停用发放物品-" + suffix, 1));
        post("/api/items/" + disabled + "/disable", null, admin);
        assertError(grant(admin, player.userId(), disabled, 1),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertThat(heldRowCount(player.userId(), disabled)).isZero();

        assertError(grant(admin, player.userId(), "it_wh_missing_item_" + suffix, 1),
                HttpStatus.NOT_FOUND, ErrorCode.ITEM_NOT_FOUND.code());
    }

    // ==================== 组闸 ====================

    @Test
    void groupGateAllowsSameGroupAndAdminButRejectsCrossGroup() {
        String admin = adminToken();
        String groupA = createShopGroup(admin, "仓库组A-" + suffix);
        String groupB = createShopGroup(admin, "仓库组B-" + suffix);

        CreatedUser shopA = createShop("it_wh_shopa_" + suffix, groupA);
        CreatedUser playerA = createPlayer("it_wh_playera_" + suffix, groupA);
        CreatedUser playerB = createPlayer("it_wh_playerb_" + suffix, groupB);

        String item = createItem(admin, weaponBody("组闸物品-" + suffix, 1));

        // 同组：摘要 / 调容量 / 发放全部放行
        assertThat(summaryOk(shopA.token(), playerA.userId()).get("capacity")).isEqualTo(100);
        assertThat(adjustOk(shopA.token(), playerA.userId(), 150).get("capacity")).isEqualTo(150);
        assertThat(grantOk(shopA.token(), playerA.userId(), item, 1).get("usedVolume")).isEqualTo(1);

        // 跨组：三种管理端点都 40925
        assertError(summary(shopA.token(), playerB.userId()),
                HttpStatus.CONFLICT, ErrorCode.SHOP_GROUP_MISMATCH.code());
        assertError(adjust(shopA.token(), playerB.userId(), 120),
                HttpStatus.CONFLICT, ErrorCode.SHOP_GROUP_MISMATCH.code());
        assertError(grant(shopA.token(), playerB.userId(), item, 1),
                HttpStatus.CONFLICT, ErrorCode.SHOP_GROUP_MISMATCH.code());

        // 跨组失败没有副作用：连仓库都没懒建出来（组闸先于懒建），发放也没落行
        assertThat(warehouseCount(playerB.userId())).as("跨组失败不得建仓库").isZero();
        assertThat(heldRowCount(playerB.userId(), item)).isZero();

        // 管理员不受组限制：跨组也能调
        assertThat(adjustOk(admin, playerB.userId(), 200).get("capacity")).isEqualTo(200);
        assertThat(capacityInDb(playerB.userId())).isEqualTo(200);
    }

    @Test
    void groupGateTreatsTwoNullsAsSameGroupAndOneNullAsCrossGroup() {
        String admin = adminToken();
        String group = createShopGroup(admin, "仓库组C-" + suffix);

        // 两侧 group 都为 NULL：视为同组（兼容历史 / 测试数据）
        CreatedUser shopNoGroup = createShop("it_wh_shoping_shop_" + suffix, null);
        CreatedUser playerNoGroup = createPlayer("it_wh_playering_" + suffix, null);
        assertThat(adjustOk(shopNoGroup.token(), playerNoGroup.userId(), 120).get("capacity"))
                .isEqualTo(120);
        assertThat(capacityInDb(playerNoGroup.userId())).isEqualTo(120);

        // 只有一侧为 NULL：是不同组（NULL 不是通配符）
        CreatedUser playerInGroup = createPlayer("it_wh_playerg_" + suffix, group);
        assertError(adjust(shopNoGroup.token(), playerInGroup.userId(), 120),
                HttpStatus.CONFLICT, ErrorCode.SHOP_GROUP_MISMATCH.code());

        CreatedUser shopInGroup = createShop("it_wh_shopg_" + suffix, group);
        assertError(adjust(shopInGroup.token(), playerNoGroup.userId(), 120),
                HttpStatus.CONFLICT, ErrorCode.SHOP_GROUP_MISMATCH.code());
        assertThat(capacityInDb(playerNoGroup.userId())).as("40925 不得改库").isEqualTo(120);
    }

    @Test
    void groupGateRejectsDisabledGroup() {
        String admin = adminToken();
        String group = createShopGroup(admin, "仓库组D-" + suffix);
        CreatedUser shop = createShop("it_wh_shopd_" + suffix, group);
        CreatedUser player = createPlayer("it_wh_playerd_" + suffix, group);
        String item = createItem(admin, weaponBody("停用组物品-" + suffix, 1));

        // 组停用后：调容量 / 摘要 / 发放都 → 40902（应用层校验第 46 条 / §31.3）
        post("/api/admin/shop-groups/" + group + "/disable", null, admin);

        assertError(adjust(shop.token(), player.userId(), 120),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());
        assertError(summary(shop.token(), player.userId()),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());
        assertError(grant(shop.token(), player.userId(), item, 1),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());

        assertThat(warehouseCount(player.userId())).as("组停用失败不得建仓库").isZero();
        assertThat(heldRowCount(player.userId(), item)).isZero();
    }

    // ==================== 权限 / 目标校验 ====================

    @Test
    void playerEndpointAndManagementEndpointsAreRoleSeparated() {
        String admin = adminToken();
        CreatedUser player = createPlayer("it_wh_perm_" + suffix, null);
        CreatedUser shop = createShop("it_wh_permshop_" + suffix, null);
        String item = createItem(admin, weaponBody("权限物品-" + suffix, 1));

        // 玩家调管理端点 → 40300（方法级角色，不看组）
        assertError(summary(player.token(), player.userId()),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN.code());
        assertError(adjust(player.token(), player.userId(), 120),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN.code());
        assertError(grant(player.token(), player.userId(), item, 1),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN.code());

        // 店家 / 管理员调玩家本人端点 → 40300（不是 PLAYER）
        assertError(get("/api/warehouse", shop.token()),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN.code());
        assertError(get("/api/warehouse", admin),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN.code());

        // 已登录玩家本人可以；被拒的请求没有产生任何副作用
        assertThat(myWarehouse(player.token()).get("capacity")).isEqualTo(100);
        assertThat(warehouseCount(player.userId())).isEqualTo(1);
        assertThat(heldRowCount(player.userId(), item)).isZero();
    }

    @Test
    void managedTargetsMustExistAndBePlayers() {
        String admin = adminToken();
        CreatedUser shopTarget = createShop("it_wh_targetshop_" + suffix, null);
        String adminTargetLogin = "it_wh_targetadmin_" + suffix;
        createUserAndLogin(adminTargetLogin, Roles.ADMIN);
        String adminTargetId = jdbc.queryForObject(
                "select user_id from public.t_user where login_name = ?", String.class, adminTargetLogin);
        String item = createItem(admin, weaponBody("目标校验物品-" + suffix, 1));

        // 目标不存在 → 40400
        assertError(summary(admin, "it_wh_no_such_user_" + suffix),
                HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND.code());
        assertError(adjust(admin, "it_wh_no_such_user_" + suffix, 120),
                HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND.code());

        // 目标是店家 / 管理员 → 40000（不是 PLAYER）
        assertError(summary(admin, shopTarget.userId()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertError(adjust(admin, shopTarget.userId(), 120),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertError(grant(admin, shopTarget.userId(), item, 1),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertError(summary(admin, adminTargetId),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());

        assertThat(warehouseCount(shopTarget.userId())).as("目标不合法不得建仓库").isZero();
    }

    // ==================== 操作日志 ====================

    @Test
    void capacityAdjustWritesOneOperationLogRowPerAdjustment() {
        String admin = adminToken();
        String adminUserId = jdbc.queryForObject(
                "select user_id from public.t_user where login_name = ?", String.class,
                "it_wh_admin_" + suffix);
        CreatedUser player = createPlayer("it_wh_log_" + suffix, null);
        String item = createItem(admin, weaponBody("日志物品-" + suffix, 1));

        adjustOk(admin, player.userId(), 150);

        List<Map<String, Object>> rows = capacityLogs(player.userId());
        assertThat(rows).as("一次容量调整写 1 行日志").hasSize(1);

        Map<String, Object> log = rows.get(0);
        assertThat(log.get("operator_id")).isEqualTo(adminUserId);
        assertThat(log.get("action_type")).isEqualTo("WAREHOUSE_CAPACITY_ADJUST");
        assertThat(log.get("target_type")).isEqualTo("USER");
        assertThat(log.get("target_id")).isEqualTo(player.userId());
        assertThat(log.get("detail")).as("detail 是 JSON 文本，字段名与顺序按 §31.4 冻结")
                .isEqualTo("{\"oldCapacity\":100,\"newCapacity\":150}");
        assertThat(log.get("created_at")).isNotNull();
        assertThat(log.get("created_at")).isEqualTo(log.get("updated_at"));

        // 发放**不写**日志（§31.1「不做」/ §31.9 效力边界 ②）
        grantOk(admin, player.userId(), item, 1);
        assertThat(capacityLogs(player.userId())).hasSize(1);

        // 再调一次 → 第 2 行，旧值取的是上一次的新值
        adjustOk(admin, player.userId(), 200);
        List<Map<String, Object>> after = capacityLogs(player.userId());
        assertThat(after).hasSize(2);
        assertThat(after.get(1).get("detail"))
                .isEqualTo("{\"oldCapacity\":150,\"newCapacity\":200}");
    }

    // ==================== 辅助：造数据 ====================

    private String adminToken() {
        return createUserAndLogin("it_wh_admin_" + suffix, Roles.ADMIN);
    }

    /** 造一个玩家账号并登录（`groupId` 可为 null：兼容历史 / 测试数据的 NULL 组）。 */
    private CreatedUser createPlayer(String loginName, String groupId) {
        UserEntity user = userService.createUser(
                loginName, DEFAULT_PASSWORD, loginName, Roles.PLAYER, groupId);
        return new CreatedUser(user.getUserId(), login(loginName, DEFAULT_PASSWORD));
    }

    /** 造一个店家账号并登录（`groupId` 可为 null）。 */
    private CreatedUser createShop(String loginName, String groupId) {
        UserEntity user = userService.createUser(
                loginName, DEFAULT_PASSWORD, loginName, Roles.SHOP, groupId);
        return new CreatedUser(user.getUserId(), login(loginName, DEFAULT_PASSWORD));
    }

    private String createItem(String admin, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/items", body, admin);
        assertThat(resp.getStatusCode()).as("建物品应当成功：%s", body).isEqualTo(HttpStatus.OK);
        return data(resp).get("itemId").toString();
    }

    private Map<String, Object> weaponBody(String name, int volume) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "WEAPON");
        body.put("volume", volume);
        return body;
    }

    private Map<String, Object> consumableBody(String name, int volume) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "CONSUMABLE");
        body.put("volume", volume);
        body.put("stackable", 1);
        return body;
    }

    private void insertWarehouseItem(String id, String warehouseId, String itemId,
                                     int quantity, String status) {
        jdbc.update("insert into public.t_warehouse_item "
                        + "(warehouse_item_id, warehouse_id, item_id, quantity, status,"
                        + " created_at, updated_at) "
                        + "values (?, ?, ?, ?, ?, current_timestamp, current_timestamp)",
                id, warehouseId, itemId, quantity, status);
    }

    // ==================== 辅助：发请求 ====================

    private ResponseEntity<Map> myWarehouseResp(String token) {
        return get("/api/warehouse", token);
    }

    private Map<String, Object> myWarehouse(String token) {
        ResponseEntity<Map> resp = myWarehouseResp(token);
        assertThat(resp.getStatusCode()).as("查本人仓库应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private ResponseEntity<Map> summary(String token, String userId) {
        return get("/api/warehouse/" + userId, token);
    }

    private Map<String, Object> summaryOk(String token, String userId) {
        ResponseEntity<Map> resp = summary(token, userId);
        assertThat(resp.getStatusCode()).as("查仓库摘要应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private ResponseEntity<Map> adjust(String token, String userId, Integer capacity) {
        Map<String, Object> body = new HashMap<>();
        if (capacity != null) {
            body.put("capacity", capacity);
        }
        return put("/api/warehouse/" + userId + "/capacity", body, token);
    }

    private Map<String, Object> adjustOk(String token, String userId, Integer capacity) {
        ResponseEntity<Map> resp = adjust(token, userId, capacity);
        assertThat(resp.getStatusCode()).as("调容量应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private ResponseEntity<Map> grant(String token, String userId, String itemId, Integer quantity) {
        Map<String, Object> body = new HashMap<>();
        if (itemId != null) {
            body.put("itemId", itemId);
        }
        if (quantity != null) {
            body.put("quantity", quantity);
        }
        return post("/api/warehouse/" + userId + "/items", body, token);
    }

    private Map<String, Object> grantOk(String token, String userId, String itemId, Integer quantity) {
        ResponseEntity<Map> resp = grant(token, userId, itemId, quantity);
        assertThat(resp.getStatusCode()).as("发放应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    // ==================== 辅助：读响应 / 查库 ====================

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> rowsOf(Map<String, Object> view) {
        return (List<Map<String, Object>>) view.get("items");
    }

    private Map<String, Object> rowByItemId(Map<String, Object> view, String itemId) {
        return rowsOf(view).stream()
                .filter(row -> itemId.equals(row.get("itemId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("明细里没有物品 " + itemId + " 的行"));
    }

    private int warehouseCount(String userId) {
        return jdbc.queryForObject(
                "select count(*) from public.t_warehouse where user_id = ?", Integer.class, userId);
    }

    private int capacityInDb(String userId) {
        return jdbc.queryForObject(
                "select capacity from public.t_warehouse where user_id = ?", Integer.class, userId);
    }

    private int heldRowCount(String userId, String itemId) {
        return jdbc.queryForObject(
                "select count(*) from public.t_warehouse_item wi "
                        + "join public.t_warehouse w on w.warehouse_id = wi.warehouse_id "
                        + "where w.user_id = ? and wi.item_id = ? and wi.status = 'HELD'",
                Integer.class, userId, itemId);
    }

    /** 库侧重算已占体积（与契约同一公式、同一状态过滤）——接口值不是只靠内存拼出来的。 */
    private long usedVolumeInDb(String userId) {
        Long used = jdbc.queryForObject(
                "select coalesce(sum(i.volume * wi.quantity), 0) from public.t_warehouse_item wi "
                        + "join public.t_warehouse w on w.warehouse_id = wi.warehouse_id "
                        + "join public.t_item i on i.item_id = wi.item_id "
                        + "where w.user_id = ? and wi.status = 'HELD'",
                Long.class, userId);
        return used == null ? 0 : used;
    }

    private List<Map<String, Object>> capacityLogs(String targetUserId) {
        return jdbc.queryForList(
                "select operator_id, action_type, target_type, target_id, detail, created_at, updated_at "
                        + "from public.t_operation_log "
                        + "where target_id = ? and action_type = 'WAREHOUSE_CAPACITY_ADJUST' "
                        + "order by created_at, log_id",
                targetUserId);
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, int code) {
        assertThat(resp.getStatusCode()).as("错误响应的 HTTP 状态").isEqualTo(status);
        assertThat(resp.getBody().get("code")).as("错误响应的业务码").isEqualTo(code);
    }

    /** 一个造出来的账号：user_id 与登录令牌。 */
    private record CreatedUser(String userId, String token) {
    }
}
