package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 手持方式（Q-26）的端到端测试（批次 43，契约 §49 / 业务规则 §19.1 / 应用层校验第 65 条）。
 *
 * 本类只覆盖**本批新长出来的口径**，既有的 §26.2 / §26.3 行为仍由
 * {@link ItemDefinitionFlowTest} / {@link CharacterItemFlowTest} 守：
 *
 * | 判据 | 契约 | 用例 |
 * |---|---|---|
 * | ① 武器缺省 / 空 → 视图与落库都归一成 `ONE_HAND` | §49.2 | {@link #weaponDefaultsToSingleHandInViewAndDatabase()} |
 * | ② 显式 `TWO_HAND` 建 / 改；PUT 缺省仍是单手（整体替换） | §49.2 | {@link #twoHandedWeaponCanBeCreatedAndUpdated()} |
 * | ③ 非武器填 `handHoldMode`（含显式 `ONE_HAND`）→ `400/40000` 且不落库 | §49.2 | {@link #nonWeaponCannotCarryHandHoldMode()} |
 * | ④ 非武器视图恒 `null`（不是 `ONE_HAND`） | §49.2 | {@link #nonWeaponViewReturnsNullHandHoldMode()} |
 * | ⑤ 双手武器装右手后，另一手再装武器 → `409/40923` | §49.3 第 1 条 | {@link #twoHandedWeaponBlocksBothHands()} |
 * | ⑥ 一手已装单手武器时，双手武器装另一手 → `409/40923`（两槽非空） | §49.3 第 1 条 | {@link #twoHandedWeaponIsRejectedWhenEitherHandIsOccupied()} |
 * | ⑦ 双手武器卸下后两槽都能再装（各 200） | §49.3 第 3 条 | {@link #unequippingTwoHandedWeaponFreesBothHands()} |
 * | ⑧ 散放双手武器不占槽：背包 / 头部槽 / 双手都能照常装 | §49.3 第 4 条 | {@link #looseTwoHandedWeaponDoesNotOccupyHands()} |
 * | ⑨ 重复装备同一槽沿用幂等分支（不报槽被占） | §49.3 + 既有口径 | {@link #repeatedEquipSameSlotIsIdempotent()} |
 * | ⑩ 武器填字典外的手持方式 → `400/40000`；全空格 → 归一成单手 | §49.2 | {@link #unknownHandHoldModeIsRejected()} |
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）：物品定义 / 角色卡都是本类现造的，
 * 断言只针对这些 id。装备判定依赖**已装备背包**（既有的散放前置），所以每条装武器的用例
 * 都先给卡装一件容量足够的背包——那是既有的 §26.3 规则，不是本批新增。
 */
class ItemHandHoldFlowTest extends AbstractApiTest {

    // ==================== ① 武器缺省 → ONE_HAND ====================

    /**
     * 武器不传 `handHoldMode`：视图返回 `ONE_HAND`（前端不必区分 null），**落库也是 `ONE_HAND`**
     * （契约 §49.2「武器缺省 / 空 → ONE_HAND（落库与视图都归一）」）。
     */
    @Test
    void weaponDefaultsToSingleHandInViewAndDatabase() {
        String admin = adminToken();
        String itemId = createItem(admin, weaponBody("缺省手持武器-" + suffix, null));

        Map<String, Object> view = data(get("/api/items/" + itemId, admin));
        assertThat(view.get("handHoldMode")).as("武器视图缺省应为 ONE_HAND").isEqualTo("ONE_HAND");
        assertThat(storedHandHoldMode(itemId)).as("武器缺省应把 ONE_HAND 落库").isEqualTo("ONE_HAND");

        // 全空格的「空」也走同一条归一化（blankToNull → null → ONE_HAND）
        Map<String, Object> blankBody = weaponBody("空白手持武器-" + suffix, "   ");
        String blankId = createItem(admin, blankBody);
        assertThat(data(get("/api/items/" + blankId, admin)).get("handHoldMode"))
                .as("空白字符串也应归一成 ONE_HAND").isEqualTo("ONE_HAND");
        assertThat(storedHandHoldMode(blankId)).isEqualTo("ONE_HAND");
    }

    // ==================== ② 显式 TWO_HAND 建 / 改 ====================

    /**
     * 显式 `TWO_HAND` 建成功；PUT 改成 `ONE_HAND`；再 PUT 时**省略** `handHoldMode`（整体替换）
     * → 武器回到缺省的 `ONE_HAND`，不是把旧值 `TWO_HAND` 留着。
     */
    @Test
    void twoHandedWeaponCanBeCreatedAndUpdated() {
        String admin = adminToken();
        String itemId = createItem(admin, weaponBody("双手斧-" + suffix, "TWO_HAND"));
        assertThat(data(get("/api/items/" + itemId, admin)).get("handHoldMode")).isEqualTo("TWO_HAND");
        assertThat(storedHandHoldMode(itemId)).isEqualTo("TWO_HAND");

        // 改成单手
        ResponseEntity<Map> toSingle = put("/api/items/" + itemId,
                weaponBody("双手斧-" + suffix, "ONE_HAND"), admin);
        assertThat(toSingle.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(toSingle).get("handHoldMode")).isEqualTo("ONE_HAND");
        assertThat(storedHandHoldMode(itemId)).isEqualTo("ONE_HAND");

        // 再改回双手
        ResponseEntity<Map> toTwo = put("/api/items/" + itemId,
                weaponBody("双手斧-" + suffix, "TWO_HAND"), admin);
        assertThat(toTwo.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(toTwo).get("handHoldMode")).isEqualTo("TWO_HAND");

        // PUT 省略 = 整体替换成缺省（单手），不是"这一项不改"
        ResponseEntity<Map> omitted = put("/api/items/" + itemId,
                weaponBody("双手斧-" + suffix, null), admin);
        assertThat(omitted.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(omitted).get("handHoldMode"))
                .as("PUT 省略 handHoldMode 时武器应回到缺省 ONE_HAND（整体替换）").isEqualTo("ONE_HAND");
        assertThat(storedHandHoldMode(itemId)).isEqualTo("ONE_HAND");
    }

    // ==================== ③ 非武器填 → 400/40000 ====================

    /** 防具 / 背包 / 消耗品填 `handHoldMode`（`TWO_HAND` 或显式 `ONE_HAND`）都 → `400/40000`，且不落库。 */
    @Test
    void nonWeaponCannotCarryHandHoldMode() {
        String admin = adminToken();

        Map<String, Map<String, Object>> bodies = Map.of(
                "防具", withHandHold(armorBody("B43 头盔-" + suffix, "HEAD"), "TWO_HAND"),
                "背包", withHandHold(backpackBody("B43 背包-" + suffix), "TWO_HAND"),
                "消耗品", withHandHold(consumableBody("B43 药水-" + suffix), "ONE_HAND"),
                "材料", withHandHold(materialBody("B43 材料-" + suffix), "TWO_HAND"));

        for (Map.Entry<String, Map<String, Object>> entry : bodies.entrySet()) {
            ResponseEntity<Map> resp = post("/api/items", entry.getValue(), admin);
            assertThat(resp.getStatusCode()).as("%s 填 handHoldMode 应 400", entry.getKey())
                    .isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(resp.getBody().get("code")).as("%s 填 handHoldMode 应 40000", entry.getKey())
                    .isEqualTo(ErrorCode.PARAM_INVALID.code());
            // 失败时一行都没落库（先判后写）
            assertThat(jdbc.queryForObject(
                    "select count(*) from public.t_item where item_name = ?",
                    Integer.class, entry.getValue().get("itemName")))
                    .as("%s 被拒后不得落库", entry.getKey()).isZero();
        }
    }

    // ==================== ④ 非武器视图 null ====================

    /** 非武器的视图口径是 `null`（「不适用」不是「单手」）：防具 / 背包 / 消耗品逐类验证。 */
    @Test
    void nonWeaponViewReturnsNullHandHoldMode() {
        String admin = adminToken();
        for (Map<String, Object> body : List.of(
                armorBody("B43 视图头盔-" + suffix, "HEAD"),
                backpackBody("B43 视图背包-" + suffix),
                consumableBody("B43 视图药水-" + suffix))) {
            String itemId = createItem(admin, body);
            Map<String, Object> view = data(get("/api/items/" + itemId, admin));
            assertThat(view.get("handHoldMode"))
                    .as("非武器（%s）视图应为 null", view.get("itemType")).isNull();
            assertThat(jdbc.queryForObject(
                    "select hand_hold_mode from public.t_item where item_id = ?", String.class, itemId))
                    .as("非武器落库应为 NULL").isNull();
        }
    }

    // ==================== ⑤ 双手武器占两槽 ====================

    /**
     * 双手武器装右手成功后：左手再装任何武器 → `409/40923`；连**把这把双手武器自己挪到左手**
     * 也 → `409/40923`（§49.3 第 1 条「两槽都必须空」的字面落地：同槽幂等只豁免「本来就在这个槽」）。
     * 被拒后目标行槽位不变（先判后写）。
     */
    @Test
    void twoHandedWeaponBlocksBothHands() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_hh_b5_" + suffix);
        String cardId = createNpc(shop, "双手武器角色-" + suffix);
        equipBackpack(admin, shop, cardId);

        String twoHanded = createItem(admin, weaponBody("B43 双手剑-" + suffix, "TWO_HAND"));
        String twoHandedRow = characterItemIdOf(addItemOk(shop, cardId, twoHanded));
        assertThat(equipOk(shop, cardId, twoHandedRow, "RIGHT_HAND").get("equipSlot"))
                .isEqualTo("RIGHT_HAND");

        // 另一手再装一把单手武器 → 40923
        String single = createItem(admin, weaponBody("B43 单手剑-" + suffix, "ONE_HAND"));
        String singleRow = characterItemIdOf(addItemOk(shop, cardId, single));
        assertError(equip(shop, cardId, singleRow, "LEFT_HAND"),
                HttpStatus.CONFLICT, ErrorCode.EQUIP_SLOT_OCCUPIED.code());
        assertThat(rowByItemId(itemsView(shop, cardId), single).get("equipSlot"))
                .as("被拒后散放的那把不应被装上槽").isNull();

        // 同一把双手武器从右手挪到左手也要两槽都空 → 40923（先卸下再装）
        assertError(equip(shop, cardId, twoHandedRow, "LEFT_HAND"),
                HttpStatus.CONFLICT, ErrorCode.EQUIP_SLOT_OCCUPIED.code());
        assertThat(jdbc.queryForObject(
                "select equip_slot from public.t_character_item where character_item_id = ?",
                String.class, twoHandedRow))
                .as("被拒的改槽不得落库").isEqualTo("RIGHT_HAND");
    }

    // ==================== ⑥ 一手已装单手时双手武器被拒 ====================

    /** 右手先装单手武器，再尝试把双手武器装左手（两槽非空）→ `409/40923`；反向也一致。 */
    @Test
    void twoHandedWeaponIsRejectedWhenEitherHandIsOccupied() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_hh_b6_" + suffix);
        String cardId = createNpc(shop, "两槽非空角色-" + suffix);
        equipBackpack(admin, shop, cardId);

        String single = createItem(admin, weaponBody("B43 先装单手-" + suffix, "ONE_HAND"));
        String singleRow = characterItemIdOf(addItemOk(shop, cardId, single));
        equipOk(shop, cardId, singleRow, "RIGHT_HAND");

        String twoHanded = createItem(admin, weaponBody("B43 后装双手-" + suffix, "TWO_HAND"));
        String twoHandedRow = characterItemIdOf(addItemOk(shop, cardId, twoHanded));
        assertError(equip(shop, cardId, twoHandedRow, "LEFT_HAND"),
                HttpStatus.CONFLICT, ErrorCode.EQUIP_SLOT_OCCUPIED.code());
        assertThat(rowByItemId(itemsView(shop, cardId), twoHanded).get("equipSlot")).isNull();

        // 反向：单手装左手、双手武器装右手同样 40923
        String single2 = createItem(admin, weaponBody("B43 先装单手2-" + suffix, "ONE_HAND"));
        String single2Row = characterItemIdOf(addItemOk(shop, cardId, single2));
        equipOk(shop, cardId, single2Row, "LEFT_HAND");
        assertError(equip(shop, cardId, twoHandedRow, "RIGHT_HAND"),
                HttpStatus.CONFLICT, ErrorCode.EQUIP_SLOT_OCCUPIED.code());
    }

    // ==================== ⑦ 卸下双手武器 → 两槽都空 ====================

    /** 双手武器卸下只清该行槽位：之后左手 / 右手都能各装一把单手武器（各 200）。 */
    @Test
    void unequippingTwoHandedWeaponFreesBothHands() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_hh_b7_" + suffix);
        String cardId = createNpc(shop, "卸下双手角色-" + suffix);
        equipBackpack(admin, shop, cardId);

        String twoHanded = createItem(admin, weaponBody("B43 卸下双手-" + suffix, "TWO_HAND"));
        String twoHandedRow = characterItemIdOf(addItemOk(shop, cardId, twoHanded));
        equipOk(shop, cardId, twoHandedRow, "RIGHT_HAND");

        ResponseEntity<Map> unequipped = post(
                "/api/characters/" + cardId + "/items/" + twoHandedRow + "/unequip", null, shop);
        assertThat(unequipped.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(unequipped).get("equipSlot")).as("卸下后回到散放").isNull();

        String left = createItem(admin, weaponBody("B43 卸后左手-" + suffix, "ONE_HAND"));
        String right = createItem(admin, weaponBody("B43 卸后右手-" + suffix, "ONE_HAND"));
        String leftRow = characterItemIdOf(addItemOk(shop, cardId, left));
        String rightRow = characterItemIdOf(addItemOk(shop, cardId, right));
        assertThat(equipOk(shop, cardId, leftRow, "LEFT_HAND").get("equipSlot")).isEqualTo("LEFT_HAND");
        assertThat(equipOk(shop, cardId, rightRow, "RIGHT_HAND").get("equipSlot")).isEqualTo("RIGHT_HAND");
    }

    // ==================== ⑧ 散放双手武器不占槽 ====================

    /** 散放的双手武器不占手部槽：背包槽、头部防具槽、左右手都能照常装（§49.3 第 4 条）。 */
    @Test
    void looseTwoHandedWeaponDoesNotOccupyHands() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_hh_b8_" + suffix);
        String cardId = createNpc(shop, "散放双手角色-" + suffix);

        // 先装背包（散放非背包物品的既有前置），再散放一件双手武器
        String backpack = createItem(admin, backpackBody("B43 散放背包-" + suffix));
        String backpackRow = characterItemIdOf(addItemOk(shop, cardId, backpack));
        equipOk(shop, cardId, backpackRow, "BACKPACK");
        String twoHanded = createItem(admin, weaponBody("B43 散放双手-" + suffix, "TWO_HAND"));
        assertThat(characterItemIdOf(addItemOk(shop, cardId, twoHanded))).isNotBlank();

        // 散放的双手武器不挡其它槽：头部防具照样能装
        String helmet = createItem(admin, armorBody("B43 散放头盔-" + suffix, "HEAD"));
        String helmetRow = characterItemIdOf(addItemOk(shop, cardId, helmet));
        assertThat(equipOk(shop, cardId, helmetRow, "HEAD").get("equipSlot")).isEqualTo("HEAD");

        // 左右手各装一把单手武器（各 200）——散放的双手武器不占手部槽
        String left = createItem(admin, weaponBody("B43 散放后左手-" + suffix, "ONE_HAND"));
        String right = createItem(admin, weaponBody("B43 散放后右手-" + suffix, "ONE_HAND"));
        String leftRow = characterItemIdOf(addItemOk(shop, cardId, left));
        String rightRow = characterItemIdOf(addItemOk(shop, cardId, right));
        assertThat(equipOk(shop, cardId, leftRow, "LEFT_HAND").get("equipSlot")).isEqualTo("LEFT_HAND");
        assertThat(equipOk(shop, cardId, rightRow, "RIGHT_HAND").get("equipSlot")).isEqualTo("RIGHT_HAND");

        // 那把双手武器始终散放（没有被"占槽"改写）
        assertThat(rowByItemId(itemsView(shop, cardId), twoHanded).get("equipSlot")).isNull();
    }

    // ==================== ⑨ 重复装备同一槽 = 幂等 ====================

    /** 重复装备**同一个槽**沿用既有幂等分支：双手武器也不该报「槽被占」（§49.3 / 既有口径）。 */
    @Test
    void repeatedEquipSameSlotIsIdempotent() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_hh_b9_" + suffix);
        String cardId = createNpc(shop, "幂等角色-" + suffix);
        equipBackpack(admin, shop, cardId);

        String twoHanded = createItem(admin, weaponBody("B43 幂等双手-" + suffix, "TWO_HAND"));
        String rowId = characterItemIdOf(addItemOk(shop, cardId, twoHanded));
        equipOk(shop, cardId, rowId, "RIGHT_HAND");
        assertThat(equipOk(shop, cardId, rowId, "RIGHT_HAND").get("equipSlot"))
                .as("同一个槽重复装备应幂等成功").isEqualTo("RIGHT_HAND");
    }

    // ==================== ⑩ 字典外取值 ====================

    /** 武器填字典外的码值（`BOTH_HAND`）→ `400/40000`，且不落库。 */
    @Test
    void unknownHandHoldModeIsRejected() {
        String admin = adminToken();
        Map<String, Object> body = weaponBody("B43 非法手持-" + suffix, "BOTH_HAND");
        ResponseEntity<Map> resp = post("/api/items", body, admin);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_item where item_name = ?",
                Integer.class, body.get("itemName"))).isZero();
    }

    // ==================== 辅助 ====================

    private String adminToken() {
        return createUserAndLogin("it_hh_admin_" + suffix, Roles.ADMIN);
    }

    private String createNpc(String token, String name) {
        ResponseEntity<Map> resp = post("/api/npc-characters",
                Map.of("characterName", name, "gender", "M", "raceId", fixtureRaceId()), token);
        assertThat(resp.getStatusCode()).as("建 NPC 应当成功").isEqualTo(HttpStatus.OK);
        return data(resp).get("characterId").toString();
    }

    /** 给 NPC 卡建并装备一件容量 50 的背包（散放非背包物品的既有前置）。 */
    private void equipBackpack(String admin, String shop, String cardId) {
        String backpack = createItem(admin, backpackBody("B43 背包前置-" + suffix));
        String rowId = characterItemIdOf(addItemOk(shop, cardId, backpack));
        assertThat(equipOk(shop, cardId, rowId, "BACKPACK").get("equipSlot")).isEqualTo("BACKPACK");
    }

    private Map<String, Object> weaponBody(String name, String handHoldMode) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "WEAPON");
        body.put("volume", 1);
        if (handHoldMode != null) {
            body.put("handHoldMode", handHoldMode);
        }
        return body;
    }

    private Map<String, Object> backpackBody(String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "BACKPACK");
        body.put("volume", 0);
        body.put("capacity", 50);
        return body;
    }

    private Map<String, Object> armorBody(String name, String armorPart) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "ARMOR");
        body.put("armorPart", armorPart);
        body.put("volume", 1);
        return body;
    }

    private Map<String, Object> consumableBody(String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "CONSUMABLE");
        body.put("volume", 1);
        body.put("stackable", 1);
        return body;
    }

    private Map<String, Object> materialBody(String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "MATERIAL");
        body.put("volume", 1);
        body.put("stackable", 1);
        return body;
    }

    private Map<String, Object> withHandHold(Map<String, Object> body, String handHoldMode) {
        body.put("handHoldMode", handHoldMode);
        return body;
    }

    private String createItem(String admin, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/items", body, admin);
        assertThat(resp.getStatusCode()).as("建物品应当成功：%s", body).isEqualTo(HttpStatus.OK);
        return data(resp).get("itemId").toString();
    }

    private String storedHandHoldMode(String itemId) {
        return jdbc.queryForObject(
                "select hand_hold_mode from public.t_item where item_id = ?", String.class, itemId);
    }

    private ResponseEntity<Map> addItem(String token, String cardId, String itemId) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemId", itemId);
        body.put("quantity", 1);
        return post("/api/characters/" + cardId + "/items", body, token);
    }

    private Map<String, Object> addItemOk(String token, String cardId, String itemId) {
        ResponseEntity<Map> resp = addItem(token, cardId, itemId);
        assertThat(resp.getStatusCode()).as("加物品应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private ResponseEntity<Map> equip(String token, String cardId, String rowId, String slot) {
        return post("/api/characters/" + cardId + "/items/" + rowId + "/equip",
                Map.of("equipSlot", slot), token);
    }

    private Map<String, Object> equipOk(String token, String cardId, String rowId, String slot) {
        ResponseEntity<Map> resp = equip(token, cardId, rowId, slot);
        assertThat(resp.getStatusCode()).as("装备应当成功：%s", slot).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private String characterItemIdOf(Map<String, Object> addedRow) {
        return addedRow.get("characterItemId").toString();
    }

    private Map<String, Object> itemsView(String token, String cardId) {
        ResponseEntity<Map> resp = get("/api/characters/" + cardId + "/items", token);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> rowsOf(Map<String, Object> view) {
        return (List<Map<String, Object>>) view.get("items");
    }

    private Map<String, Object> rowByItemId(Map<String, Object> view, String itemId) {
        return rowsOf(view).stream()
                .filter(row -> itemId.equals(row.get("itemId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("响应里没有物品 " + itemId + " 的持有行"));
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, int code) {
        assertThat(resp.getStatusCode()).isEqualTo(status);
        assertThat(resp.getBody().get("code")).isEqualTo(code);
    }
}
