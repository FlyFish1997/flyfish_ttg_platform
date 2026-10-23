package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 物品定义接口的端到端测试（契约 §26.2 / §26.4，批次 18）。
 *
 * 判据编号对应 `.probe/BATCH18-KICKOFF.md` §6：
 * - **B1** 物品定义 CRUD + 启停；非管理员写 `40300`；未知 itemId `40415`；
 * - **B2** 条件字段（`armorPart` 仅防具、`capacity` 仅背包、其它类型必须为空）与 `effects` 码值 → `40000`；
 * - **B3** 列表默认只返回启用项；管理员 `status=DISABLED` 可看停用；启停即时生效；
 * - **B13** `effects` 写 `T_ATTR_VALUE`（`owner_type = ITEM`）且 PUT 整体替换。
 *
 * B13 里「物品数值**不参与战斗计算**」的一半由既有 {@code BattleFlowTest} 全绿证明：
 * 本批没有改 `BattleService`，它读属性表时只认格子类 owner（`MAP_CELL` / `MAP_BUILDING_CELL`），
 * 所以这里**不复制**一份战斗断言——同一契约只留一个最强的守卫。
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）：本类只断言"我造的物品在 / 不在"，
 * 不断言"列表里只有我造的"。
 */
class ItemDefinitionFlowTest extends AbstractApiTest {

    // ==================== B1：CRUD + 启停 ====================

    @Test
    void adminCreatesUpdatesAndTogglesItem() {
        String admin = adminToken();
        Map<String, Object> body = weaponBody("测试剑-" + suffix);

        ResponseEntity<Map> created = post("/api/items", body, admin);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> item = data(created);
        String itemId = item.get("itemId").toString();
        assertThat(item.get("itemName")).isEqualTo("测试剑-" + suffix);
        assertThat(item.get("itemType")).isEqualTo("WEAPON");
        assertThat(item.get("stackable")).as("stackable 缺省 0").isEqualTo(0);
        assertThat(item.get("status")).as("新定义一律启用").isEqualTo("ENABLED");
        assertThat(item.get("armorPart")).isNull();
        assertThat(item.get("capacity")).isNull();
        assertThat((List<?>) item.get("effects")).isEmpty();

        // 详情：登录即可读，字段与 POST 响应一致
        ResponseEntity<Map> detail = get("/api/items/" + itemId, admin);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(detail).get("itemName")).isEqualTo("测试剑-" + suffix);

        // PUT 改可变字段
        Map<String, Object> update = weaponBody("改名后的剑-" + suffix);
        update.put("volume", 3);
        ResponseEntity<Map> updated = put("/api/items/" + itemId, update, admin);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(updated).get("itemName")).isEqualTo("改名后的剑-" + suffix);
        assertThat(data(updated).get("volume")).isEqualTo(3);

        // 启停：停用后详情仍可读（任意状态），列表里消失
        ResponseEntity<Map> disabled = post("/api/items/" + itemId + "/disable", null, admin);
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(disabled).get("status")).isEqualTo("DISABLED");
        assertThat(get("/api/items/" + itemId, admin).getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> enabled = post("/api/items/" + itemId + "/enable", null, admin);
        assertThat(enabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(enabled).get("status")).isEqualTo("ENABLED");

        // 幂等：重复启用 / 重复停用都不报错
        assertThat(post("/api/items/" + itemId + "/enable", null, admin).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(post("/api/items/" + itemId + "/disable", null, admin).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(post("/api/items/" + itemId + "/enable", null, admin).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        // 落库：改过的字段真的写进了 T_ITEM（不是只改响应）
        assertThat(jdbc.queryForObject(
                "select item_name from public.t_item where item_id = ?", String.class, itemId))
                .isEqualTo("改名后的剑-" + suffix);
        assertThat(jdbc.queryForObject(
                "select volume from public.t_item where item_id = ?", Integer.class, itemId))
                .isEqualTo(3);
    }

    /** 写接口只有管理员：店家 / 玩家在 4 个写端点上都是 `40300`。 */
    @Test
    void shopAndPlayerCannotWriteItems() {
        String admin = adminToken();
        String itemId = createItem(admin, weaponBody("非管理员目标-" + suffix));
        String shop = createShopAndLogin("it_item_shop_" + suffix);
        String player = createUserAndLogin("it_item_ply_" + suffix, Roles.PLAYER);

        for (String token : List.of(shop, player)) {
            assertForbidden(post("/api/items", backpackBody("非管理员想建-" + suffix), token));
            assertForbidden(put("/api/items/" + itemId, weaponBody("非管理员想改-" + suffix), token));
            assertForbidden(post("/api/items/" + itemId + "/enable", null, token));
            assertForbidden(post("/api/items/" + itemId + "/disable", null, token));
        }

        // 403 之后没有副作用：名字没被改、状态没被停
        assertThat(jdbc.queryForObject(
                "select item_name from public.t_item where item_id = ?", String.class, itemId))
                .isEqualTo("非管理员目标-" + suffix);
        assertThat(data(get("/api/items/" + itemId, admin)).get("status")).isEqualTo("ENABLED");
    }

    /** 读接口要登录：匿名 → `401` / `40100`。 */
    @Test
    void anonymousCannotReadItems() {
        ResponseEntity<Map> list = get("/api/items", null);
        assertThat(list.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(list.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());

        assertThat(get("/api/items/whatever", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    /** 未知 itemId：4 个按 id 定位的端点都是 `404` / `40415`。 */
    @Test
    void unknownItemIdIsNotFound() {
        String admin = adminToken();
        String missing = "it_missing_item_" + suffix;

        assertError(get("/api/items/" + missing, admin), HttpStatus.NOT_FOUND, ErrorCode.ITEM_NOT_FOUND);
        assertError(put("/api/items/" + missing, weaponBody("不存在-" + suffix), admin),
                HttpStatus.NOT_FOUND, ErrorCode.ITEM_NOT_FOUND);
        assertError(post("/api/items/" + missing + "/enable", null, admin),
                HttpStatus.NOT_FOUND, ErrorCode.ITEM_NOT_FOUND);
        assertError(post("/api/items/" + missing + "/disable", null, admin),
                HttpStatus.NOT_FOUND, ErrorCode.ITEM_NOT_FOUND);
    }

    // ==================== B2：条件字段 ====================

    /**
     * `armorPart` 仅防具、`capacity` 仅背包、其它类型必须为空（契约 §26.2 / §26.4）。
     *
     * 每条都单独打一次接口：一次只错一项，失败原因才唯一。
     */
    @Test
    void armorPartAndCapacityAreConditionalFields() {
        String admin = adminToken();

        // ---- 防具部位 ----
        Map<String, Object> armor = new HashMap<>();
        armor.put("itemName", "缺部位防具-" + suffix);
        armor.put("itemType", "ARMOR");
        armor.put("volume", 1);
        assertParamInvalid(post("/api/items", armor, admin));

        Map<String, Object> badPart = new HashMap<>(armor);
        badPart.put("armorPart", "NOSE");
        assertParamInvalid(post("/api/items", badPart, admin));

        Map<String, Object> weaponWithPart = weaponBody("武器带部位-" + suffix);
        weaponWithPart.put("armorPart", "HEAD");
        assertParamInvalid(post("/api/items", weaponWithPart, admin));

        // 正向：防具 + 合法部位 → 200
        Map<String, Object> goodArmor = new HashMap<>(armor);
        goodArmor.put("armorPart", "HEAD");
        assertThat(post("/api/items", goodArmor, admin).getStatusCode()).isEqualTo(HttpStatus.OK);

        // ---- 背包容量 ----
        Map<String, Object> backpack = new HashMap<>();
        backpack.put("itemName", "缺容量背包-" + suffix);
        backpack.put("itemType", "BACKPACK");
        backpack.put("volume", 1);
        assertParamInvalid(post("/api/items", backpack, admin));

        Map<String, Object> negativeCapacity = new HashMap<>(backpack);
        negativeCapacity.put("capacity", -1);
        assertParamInvalid(post("/api/items", negativeCapacity, admin));

        Map<String, Object> weaponWithCapacity = weaponBody("武器带容量-" + suffix);
        weaponWithCapacity.put("capacity", 5);
        assertParamInvalid(post("/api/items", weaponWithCapacity, admin));

        // 正向：背包 + 合法容量（0 也合法，≥ 0）→ 200
        Map<String, Object> goodBackpack = new HashMap<>(backpack);
        goodBackpack.put("capacity", 0);
        assertThat(post("/api/items", goodBackpack, admin).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /** 基础字段：名称 / 类型 / 体积 / 可堆叠 / 文本长度（契约 §26.2 的前 7 条）。 */
    @Test
    void basicFieldsAreValidated() {
        String admin = adminToken();

        assertParamInvalid(post("/api/items", weaponBody("  "), admin));

        Map<String, Object> noType = new HashMap<>();
        noType.put("itemName", "缺类型-" + suffix);
        noType.put("volume", 1);
        assertParamInvalid(post("/api/items", noType, admin));

        Map<String, Object> badType = weaponBody("错类型-" + suffix);
        badType.put("itemType", "SWORD");
        assertParamInvalid(post("/api/items", badType, admin));

        Map<String, Object> noVolume = weaponBody("缺体积-" + suffix);
        noVolume.remove("volume");
        assertParamInvalid(post("/api/items", noVolume, admin));

        Map<String, Object> negativeVolume = weaponBody("负体积-" + suffix);
        negativeVolume.put("volume", -1);
        assertParamInvalid(post("/api/items", negativeVolume, admin));

        Map<String, Object> badStackable = weaponBody("错可堆叠-" + suffix);
        badStackable.put("stackable", 2);
        assertParamInvalid(post("/api/items", badStackable, admin));

        Map<String, Object> tooLongName = weaponBody("长".repeat(201));
        assertParamInvalid(post("/api/items", tooLongName, admin));

        Map<String, Object> tooLongDesc = weaponBody("长描述-" + suffix);
        tooLongDesc.put("itemDesc", "字".repeat(2001));
        assertParamInvalid(post("/api/items", tooLongDesc, admin));

        // 正向：可堆叠 1 + 两段描述都到上限 → 200
        Map<String, Object> ok = weaponBody("边界值-" + suffix);
        ok.put("stackable", 1);
        ok.put("itemDesc", "字".repeat(2000));
        ok.put("effectDesc", "字".repeat(2000));
        assertThat(post("/api/items", ok, admin).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    // ==================== 批次 25：货币物品（校验第 47 条） ====================

    /**
     * 货币物品的双条件与四条附带约束（批次 25 / D41，契约 §32.2 / 校验第 47 条）。
     *
     * 每条都单独打一次接口：一次只错一项，失败原因才唯一。最后给正向与 PUT 的整体替换语义
     * 各一条，证明「拒绝」不是「什么货币都拒」。
     */
    @Test
    void currencyItemsFollowBiconditionalRules() {
        String admin = adminToken();

        // 1) itemType=CURRENCY 但没给 isCurrency → 40000（不是静默派生）
        Map<String, Object> noFlag = new HashMap<>();
        noFlag.put("itemName", "缺货币标记-" + suffix);
        noFlag.put("itemType", "CURRENCY");
        noFlag.put("volume", 0);
        noFlag.put("stackable", 1);
        assertParamInvalid(post("/api/items", noFlag, admin));

        // 2) isCurrency=1 但 itemType=WEAPON → 40000
        Map<String, Object> flagOnWeapon = weaponBody("武器标货币-" + suffix);
        flagOnWeapon.put("isCurrency", 1);
        assertParamInvalid(post("/api/items", flagOnWeapon, admin));

        // 3) isCurrency 只接受 0 / 1
        Map<String, Object> badFlag = currencyBody("错货币标记-" + suffix);
        badFlag.put("isCurrency", 2);
        assertParamInvalid(post("/api/items", badFlag, admin));

        // 4) 是货币时体积必须 0
        Map<String, Object> withVolume = currencyBody("有体积货币-" + suffix);
        withVolume.put("volume", 1);
        assertParamInvalid(post("/api/items", withVolume, admin));

        // 5) 是货币时必须可堆叠（缺省 stackable=0 也不行）
        Map<String, Object> notStackable = currencyBody("不可堆叠货币-" + suffix);
        notStackable.remove("stackable");
        assertParamInvalid(post("/api/items", notStackable, admin));

        // 6) 是货币时 capacity / armorPart 必须为空（CURRENCY 不是背包 / 防具）
        Map<String, Object> withCapacity = currencyBody("带容量货币-" + suffix);
        withCapacity.put("capacity", 5);
        assertParamInvalid(post("/api/items", withCapacity, admin));
        Map<String, Object> withArmorPart = currencyBody("带部位货币-" + suffix);
        withArmorPart.put("armorPart", "HEAD");
        assertParamInvalid(post("/api/items", withArmorPart, admin));

        // ---- 正向：合法货币 → 200，响应与库都带 is_currency=1 ----
        String currencyId = createItem(admin, currencyBody("金币-" + suffix));
        Map<String, Object> created = data(get("/api/items/" + currencyId, admin));
        assertThat(created.get("itemType")).isEqualTo("CURRENCY");
        assertThat(created.get("isCurrency")).as("详情返回 isCurrency").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select is_currency from public.t_item where item_id = ?", Integer.class, currencyId))
                .as("is_currency 真的写进库").isEqualTo(1);

        // 列表按 itemType=CURRENCY 过滤得到它（字典码值已种入）
        assertThat(itemIds(get("/api/items?itemType=CURRENCY", admin))).contains(currencyId);

        // 非货币即使显式传 isCurrency=0 也可以（显式 0 与缺省同义）
        Map<String, Object> plain = weaponBody("显式非货币武器-" + suffix);
        plain.put("isCurrency", 0);
        assertThat(post("/api/items", plain, admin).getStatusCode()).isEqualTo(HttpStatus.OK);

        // ---- PUT 是整体替换：货币物品不带 isCurrency → 双条件不成立 → 40000，且一个字没改 ----
        assertParamInvalid(put("/api/items/" + currencyId, Map.of(
                "itemName", "改坏的货币-" + suffix,
                "itemType", "CURRENCY",
                "volume", 0,
                "stackable", 1), admin));
        assertThat(jdbc.queryForObject(
                "select item_name from public.t_item where item_id = ?", String.class, currencyId))
                .as("被拒的 PUT 不得改库").isEqualTo("金币-" + suffix);
        assertThat(jdbc.queryForObject(
                "select is_currency from public.t_item where item_id = ?", Integer.class, currencyId))
                .isEqualTo(1);
    }

    /** 货币物品的请求体（合法形状）。 */
    private Map<String, Object> currencyBody(String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "CURRENCY");
        body.put("isCurrency", 1);
        body.put("volume", 0);
        body.put("stackable", 1);
        return body;
    }

    // ==================== 批次 37：武器伤害（契约 §44.4 / 校验第 62 条） ====================

    /**
     * `weaponDamage`：`null` 归一化 0、0~999、**仅武器可 > 0**；视图与库都带这一列。
     *
     * 能区分「忘了映射新列」「只判上限没判类型」「视图把 NULL 直接透出（契约要求归一化整数）」。
     */
    @Test
    void weaponDamageIsNormalizedRangedAndRestrictedToWeapons() {
        String admin = adminToken();

        // ---- 正向：武器带 1~999，落库并在详情 / 列表回显 ----
        Map<String, Object> sword = weaponBody("带伤害武器-" + suffix);
        sword.put("weaponDamage", 7);
        Map<String, Object> created = createItemView(admin, sword);
        String swordId = created.get("itemId").toString();
        assertThat(created.get("weaponDamage")).as("视图带 weaponDamage").isEqualTo(7);
        assertThat(data(get("/api/items/" + swordId, admin)).get("weaponDamage"))
                .as("详情也带 weaponDamage").isEqualTo(7);
        assertThat(jdbc.queryForObject("select weapon_damage from public.t_item where item_id = ?",
                Integer.class, swordId)).as("这一列必须真的落库").isEqualTo(7);
        assertThat(itemIds(get("/api/items?itemType=WEAPON", admin))).contains(swordId);

        // 缺省 → 归一化 0（「0 或空 = 无加成」，前端不必区分 null / 0）
        assertThat(createItemView(admin, weaponBody("无伤害武器-" + suffix)).get("weaponDamage"))
                .isEqualTo(0);
        // 边界：0 / 999 都可以
        Map<String, Object> zero = weaponBody("零伤害武器-" + suffix);
        zero.put("weaponDamage", 0);
        assertThat(createItemView(admin, zero).get("weaponDamage")).isEqualTo(0);
        Map<String, Object> max = weaponBody("满伤害武器-" + suffix);
        max.put("weaponDamage", 999);
        assertThat(createItemView(admin, max).get("weaponDamage")).isEqualTo(999);

        // ---- 越界 → 40000 ----
        Map<String, Object> negative = weaponBody("负伤害武器-" + suffix);
        negative.put("weaponDamage", -1);
        assertParamInvalid(post("/api/items", negative, admin));
        Map<String, Object> tooLarge = weaponBody("超上限武器-" + suffix);
        tooLarge.put("weaponDamage", 1000);
        assertParamInvalid(post("/api/items", tooLarge, admin));

        // ---- 类型不匹配 → 40000（防具 / 消耗品填出武器伤害） ----
        Map<String, Object> armor = new HashMap<>();
        armor.put("itemName", "带伤害防具-" + suffix);
        armor.put("itemType", "ARMOR");
        armor.put("armorPart", "HEAD");
        armor.put("volume", 1);
        armor.put("weaponDamage", 5);
        assertParamInvalid(post("/api/items", armor, admin));

        Map<String, Object> potion = new HashMap<>();
        potion.put("itemName", "带伤害药水-" + suffix);
        potion.put("itemType", "CONSUMABLE");
        potion.put("volume", 1);
        potion.put("weaponDamage", 1);
        assertParamInvalid(post("/api/items", potion, admin));

        // 非武器填 0 是合法的（契约只约束 > 0；与 healAmount「仅消耗品可 > 0」同一条写法）
        Map<String, Object> backpackZero = backpackBody("零伤害背包-" + suffix);
        backpackZero.put("weaponDamage", 0);
        assertThat(createItemView(admin, backpackZero).get("weaponDamage")).isEqualTo(0);

        // ---- PUT 是整体替换：给了就改，不传就清回 0 ----
        Map<String, Object> changed = weaponBody("改伤害武器-" + suffix);
        changed.put("weaponDamage", 9);
        assertThat(data(put("/api/items/" + swordId, changed, admin)).get("weaponDamage")).isEqualTo(9);
        assertThat(jdbc.queryForObject("select weapon_damage from public.t_item where item_id = ?",
                Integer.class, swordId)).isEqualTo(9);
        assertThat(data(put("/api/items/" + swordId, weaponBody("改回无伤害-" + suffix), admin))
                .get("weaponDamage")).as("PUT 整体替换：不传 = 0").isEqualTo(0);
        assertThat(jdbc.queryForObject("select weapon_damage from public.t_item where item_id = ?",
                Integer.class, swordId)).isEqualTo(0);
    }

    /**
     * 旧数据（批次 37 之前建的物品）`weapon_damage` 是 NULL：视图必须返回归一化后的 **0**，
     * 不是 `null`（契约 §44.4「视图统一返回归一化后的整数」）。
     */
    @Test
    void legacyNullWeaponDamageIsExposedAsZero() {
        String admin = adminToken();
        String legacyId = "it_legacy_weapon_" + suffix;
        jdbc.update("insert into public.t_item "
                        + "(item_id, item_name, item_type, volume, status, created_at, updated_at) "
                        + "values (?, ?, 'WEAPON', 1, 'ENABLED', current_timestamp, current_timestamp)",
                legacyId, "旧武器-" + suffix);
        assertThat(jdbc.queryForObject("select weapon_damage from public.t_item where item_id = ?",
                Integer.class, legacyId)).as("这条旧数据的 weapon_damage 是 NULL").isNull();

        assertThat(data(get("/api/items/" + legacyId, admin)).get("weaponDamage"))
                .as("视图把 NULL 归一化成 0").isEqualTo(0);
    }

    // ==================== B3：列表的启用过滤 ====================

    @Test
    void listShowsOnlyEnabledAndAdminCanAskForDisabled() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_item_list_" + suffix);

        String enabledId = createItem(admin, weaponBody("启用物品-" + suffix));
        String disabledId = createItem(admin, weaponBody("停用物品-" + suffix));
        assertThat(post("/api/items/" + disabledId + "/disable", null, admin).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        // 默认列表：只有启用的那个；停用的那个对谁都不出现
        List<String> shopIds = itemIds(get("/api/items", shop));
        assertThat(shopIds).contains(enabledId).doesNotContain(disabledId);
        List<String> adminDefaultIds = itemIds(get("/api/items", admin));
        assertThat(adminDefaultIds).doesNotContain(disabledId);

        // 管理员显式查停用项；店家查停用项 → 40300（§26.2：管理员专属）
        assertThat(itemIds(get("/api/items?status=DISABLED", admin))).contains(disabledId);
        assertError(get("/api/items?status=DISABLED", shop),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);

        // 启停即时生效：启用后立刻出现在默认列表
        post("/api/items/" + disabledId + "/enable", null, admin);
        assertThat(itemIds(get("/api/items", shop))).contains(disabledId);

        // itemType 过滤：武器 / 背包各自只出自己那一类；非法类型 → 40000
        String backpackId = createItem(admin, backpackBody("过滤背包-" + suffix));
        List<String> weapons = itemIds(get("/api/items?itemType=WEAPON", shop));
        assertThat(weapons).contains(enabledId).doesNotContain(backpackId);
        List<String> backpacks = itemIds(get("/api/items?itemType=BACKPACK", shop));
        assertThat(backpacks).contains(backpackId).doesNotContain(enabledId);
        assertParamInvalid(get("/api/items?itemType=SWORD", shop));

        // status 只接受两个字典码值
        assertParamInvalid(get("/api/items?status=DELETED", admin));
    }

    // ==================== B13：effects → T_ATTR_VALUE ====================

    /**
     * `effects` 写进 `T_ATTR_VALUE`（`owner_type = ITEM`、`attr_code` 取 `CHAR_ATTR`），
     * 详情能读回；PUT 是**整体替换**（旧行被删、新行写入）。
     */
    @Test
    void effectsAreWrittenReplacedAndReadBack() {
        String admin = adminToken();
        Map<String, Object> body = weaponBody("带效果武器-" + suffix);
        body.put("effects", List.of(
                Map.of("attrCode", "STRENGTH", "numValue", 1),
                Map.of("attrCode", "AGILITY", "numValue", -2)));

        String itemId = createItem(admin, body);

        // 读出：按 attr_code 升序，数值可负
        Map<String, Object> detail = data(get("/api/items/" + itemId, admin));
        Map<String, Integer> effects = effectValues(detail);
        assertThat(effects).containsExactlyInAnyOrderEntriesOf(Map.of("STRENGTH", 1, "AGILITY", -2));

        // 落库：owner_type = ITEM、attr_code 取 CHAR_ATTR 的码值
        assertThat(jdbc.queryForList(
                "select attr_code from public.t_attr_value "
                        + "where owner_type = 'ITEM' and owner_id = ? order by attr_code",
                String.class, itemId)).containsExactly("AGILITY", "STRENGTH");
        assertThat(jdbc.queryForObject(
                "select num_value from public.t_attr_value "
                        + "where owner_type = 'ITEM' and owner_id = ? and attr_code = 'AGILITY'",
                Integer.class, itemId)).isEqualTo(-2);

        // PUT 整体替换：只给一个属性 → 旧的两条都不在了
        Map<String, Object> replaced = weaponBody("带效果武器-" + suffix);
        replaced.put("effects", List.of(Map.of("attrCode", "CHARM", "numValue", 3)));
        assertThat(put("/api/items/" + itemId, replaced, admin).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(effectValues(data(get("/api/items/" + itemId, admin))))
                .containsExactlyInAnyOrderEntriesOf(Map.of("CHARM", 3));
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_attr_value where owner_type = 'ITEM' and owner_id = ?",
                Integer.class, itemId)).isEqualTo(1);

        // PUT 不传 effects = 这件物品没有固有修正（清空），不是"这一项不改"
        assertThat(put("/api/items/" + itemId, weaponBody("带效果武器-" + suffix), admin)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(effectValues(data(get("/api/items/" + itemId, admin)))).isEmpty();
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_attr_value where owner_type = 'ITEM' and owner_id = ?",
                Integer.class, itemId)).isZero();
    }

    /** `effects` 的码值 / 数值 / 重复项校验（契约 §26.2 第 8 条）：全部 `40000`。 */
    @Test
    void invalidEffectsAreRejected() {
        String admin = adminToken();

        Map<String, Object> unknownCode = weaponBody("错属性码-" + suffix);
        unknownCode.put("effects", List.of(Map.of("attrCode", "LUCK", "numValue", 1)));
        assertParamInvalid(post("/api/items", unknownCode, admin));

        Map<String, Object> missingCode = weaponBody("缺属性码-" + suffix);
        missingCode.put("effects", List.of(Map.of("numValue", 1)));
        assertParamInvalid(post("/api/items", missingCode, admin));

        Map<String, Object> missingValue = weaponBody("缺属性值-" + suffix);
        missingValue.put("effects", List.of(Map.of("attrCode", "CHARM")));
        assertParamInvalid(post("/api/items", missingValue, admin));

        // 同一 attrCode 出现两次：唯一索引 (owner_type, owner_id, attr_code) 是最终防线，
        // 这里必须提前给 40000 而不是掉成 500
        Map<String, Object> duplicate = weaponBody("重复属性-" + suffix);
        duplicate.put("effects", List.of(
                Map.of("attrCode", "CHARM", "numValue", 1),
                Map.of("attrCode", "CHARM", "numValue", 2)));
        assertParamInvalid(post("/api/items", duplicate, admin));

        // 反向守卫：MAP_ATTR 的码值**不能**混进 CHAR_ATTR（一张字典不混两种语义，§5.4 第 1 条）
        Map<String, Object> mapCode = weaponBody("混字典码-" + suffix);
        mapCode.put("effects", List.of(Map.of("attrCode", "HIT", "numValue", 1)));
        assertParamInvalid(post("/api/items", mapCode, admin));
    }

    // ==================== 辅助 ====================

    private String adminToken() {
        return createUserAndLogin("it_item_admin_" + suffix, Roles.ADMIN);
    }

    private Map<String, Object> weaponBody(String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "WEAPON");
        body.put("volume", 1);
        return body;
    }

    private Map<String, Object> backpackBody(String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "BACKPACK");
        body.put("volume", 1);
        body.put("capacity", 20);
        return body;
    }

    /** 建一件物品并返回 itemId（断言 200——建失败时后面的断言会指错方向）。 */
    private String createItem(String token, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/items", body, token);
        assertThat(resp.getStatusCode()).as("建物品应当成功：%s", body).isEqualTo(HttpStatus.OK);
        return data(resp).get("itemId").toString();
    }

    /** 建一件物品并返回完整视图（批次 37 的字段回显用例要直接读响应）。 */
    private Map<String, Object> createItemView(String token, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/items", body, token);
        assertThat(resp.getStatusCode()).as("建物品应当成功：%s", body).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private List<String> itemIds(ResponseEntity<Map> resp) {
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<String> ids = new ArrayList<>();
        for (Map<String, Object> row : dataList(resp)) {
            ids.add(row.get("itemId").toString());
        }
        return ids;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Integer> effectValues(Map<String, Object> item) {
        Map<String, Integer> values = new HashMap<>();
        for (Map<String, Object> effect : (List<Map<String, Object>>) item.get("effects")) {
            values.put(effect.get("attrCode").toString(), (Integer) effect.get("numValue"));
        }
        return values;
    }

    private void assertParamInvalid(ResponseEntity<Map> resp) {
        assertError(resp, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
    }

    private void assertForbidden(ResponseEntity<Map> resp) {
        assertError(resp, HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).isEqualTo(status);
        assertThat(resp.getBody().get("code")).isEqualTo(code.code());
    }
}
