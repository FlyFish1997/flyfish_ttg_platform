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
 * 角色持有物品接口的端到端测试（契约 §26.3 / §26.4）。
 *
 * 判据编号对应 `.probe/BATCH18-KICKOFF.md` §6：
 *
 * | 判据 | 用例 |
 * |---|---|
 * | B4 无背包散放非背包 → `40013`；背包类豁免 | {@link #noBackpackForbidsLooseItemsButExemptsBackpacks()} |
 * | B5 背包 → 装备背包 → 武器 → 装备武器，汇总与公式一致 | {@link #backpackThenWeaponsFlowAndSummary()} |
 * | B6 槽位不匹配 / 可堆叠上槽 / 同槽重复 | {@link #slotRulesRejectMismatchStackableAndDuplicate()} |
 * | B7 可堆叠合并单行、数量累加；不可堆叠 `quantity ≠ 1` | {@link #stackableItemsMergeIntoOneRow()} |
 * | B8 体积超容量（按 `volume × quantity`） | {@link #volumeOverCapacityIsRejected()} |
 * | B9 移除 → `REMOVED` 且 `equip_slot` 清空 | {@link #removeClearsEquipSlotAndFreesItForOthers()} |
 * | B10 背包非空时卸下 / 移除背包：需确认（`40012`），确认后散放物品一并搬走 | {@link #backpackWithLooseItemsRequiresConfirmationThenClearsThem()} |
 * | B10-2 换装背包：容量 ≥ 当前才允许，旧背包变散放 | {@link #swappingBackpackRequiresGreaterOrEqualCapacity()}|
 * | B11 非卡主 `40302`；不可见 `40406`；记录不属于该角色 `40416` | {@link #ownershipIsCheckedOnEveryItemEndpoint()} |
 * | （补充）玩家卡与 NPC 卡共用同一套规则；玩家卡加物品被拒、物品只能从仓库取 | {@link #playerCardItemsComeFromWarehouseAndShareTheSameRules()} |
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）：物品 id / 角色卡 id 都是本类现造的，
 * 断言只针对这些 id。
 */
class CharacterItemFlowTest extends AbstractApiTest {

    // ==================== B4：背包前置 + 背包类豁免 ====================

    @Test
    void noBackpackForbidsLooseItemsButExemptsBackpacks() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_ci_b4_" + suffix);
        String cardId = createNpc(shop, "无背包角色-" + suffix);

        String weapon = createItem(admin, weaponBody("B4 武器-" + suffix, 1));
        String backpack = createItem(admin, backpackBody("B4 背包-" + suffix, 1, 10));

        // 没有背包时散放非背包物品 → 40013，且一行都没落库
        assertError(addItem(shop, cardId, weapon, 1),
                HttpStatus.BAD_REQUEST, ErrorCode.NO_BACKPACK_FOR_LOOSE_ITEM.code());
        assertThat(heldRowCount(cardId, weapon)).isZero();

        // **背包类物品豁免**：否则角色永远没法起步
        ResponseEntity<Map> addedBackpack = addItem(shop, cardId, backpack, 1);
        assertThat(addedBackpack.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(addedBackpack).get("equipSlot")).as("新加的行一律散放").isNull();
        assertThat(data(addedBackpack).get("quantity")).isEqualTo(1);

        // 汇总：没有装备背包 → backpackCapacity 为 null（不是 0）；散放体积 = 背包自身的体积
        Map<String, Object> view = itemsView(shop, cardId);
        assertThat(view.get("backpackCapacity")).isNull();
        assertThat(view.get("looseVolume")).isEqualTo(1);

        // 停用的物品不能再发放 → 40000（§26.3 第 2 步）
        String disabledItem = createItem(admin, weaponBody("B4 停用武器-" + suffix, 1));
        post("/api/items/" + disabledItem + "/disable", null, admin);
        assertError(addItem(shop, cardId, disabledItem, 1),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());

        // 不存在的物品 → 40415
        assertError(addItem(shop, cardId, "it_missing_" + suffix, 1),
                HttpStatus.NOT_FOUND, ErrorCode.ITEM_NOT_FOUND.code());
    }

    // ==================== B5：完整流程 + 汇总公式 ====================

    @Test
    void backpackThenWeaponsFlowAndSummary() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_ci_b5_" + suffix);
        String cardId = createNpc(shop, "装备流程角色-" + suffix);

        String backpack = createItem(admin, backpackBody("B5 背包-" + suffix, 1, 10));
        String sword = createItem(admin, weaponBody("B5 剑-" + suffix, 3));
        String dagger = createItem(admin, weaponBody("B5 匕首-" + suffix, 1));

        // 先加背包（豁免）→ 装备背包
        String backpackRow = characterItemIdOf(addItemOk(shop, cardId, backpack, 1));
        assertThat(equipOk(shop, cardId, backpackRow, "BACKPACK").get("equipSlot"))
                .isEqualTo("BACKPACK");

        // 有背包之后：加武器（散放）+ 装备武器
        String swordRow = characterItemIdOf(addItemOk(shop, cardId, sword, 1));
        Map<String, Object> looseView = itemsView(shop, cardId);
        assertThat(looseView.get("backpackCapacity")).as("容量真源是装备的背包").isEqualTo(10);
        assertThat(looseView.get("looseVolume")).as("散放体积 = 3 × 1").isEqualTo(3);

        assertThat(equipOk(shop, cardId, swordRow, "RIGHT_HAND").get("equipSlot"))
                .isEqualTo("RIGHT_HAND");
        Map<String, Object> armedView = itemsView(shop, cardId);
        assertThat(armedView.get("looseVolume")).as("装备后不再占背包体积").isEqualTo(0);

        // 两把单手武器可以同时装备（左右手两个槽天然成立）
        String daggerRow = characterItemIdOf(addItemOk(shop, cardId, dagger, 1));
        assertThat(equipOk(shop, cardId, daggerRow, "LEFT_HAND").get("equipSlot"))
                .isEqualTo("LEFT_HAND");

        // 汇总：三行都在，装备槽与物品字段（名称 / 类型 / 体积）都在响应里
        Map<String, Object> view = itemsView(shop, cardId);
        assertThat(rowsOf(view)).hasSize(3);
        Map<String, Object> swordRowView = rowByItemId(view, sword);
        assertThat(swordRowView.get("equipSlot")).isEqualTo("RIGHT_HAND");
        assertThat(swordRowView.get("itemName")).isEqualTo("B5 剑-" + suffix);
        assertThat(swordRowView.get("itemType")).isEqualTo("WEAPON");
        assertThat(swordRowView.get("volume")).isEqualTo(3);
        assertThat(rowByItemId(view, backpack).get("equipSlot")).isEqualTo("BACKPACK");

        // 落库：装备槽真的写进了 T_CHARACTER_ITEM
        assertThat(jdbc.queryForObject(
                "select equip_slot from public.t_character_item where character_item_id = ?",
                String.class, swordRow)).isEqualTo("RIGHT_HAND");
    }

    // ==================== B6：槽位规则 ====================

    @Test
    void slotRulesRejectMismatchStackableAndDuplicate() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_ci_b6_" + suffix);
        String cardId = createNpc(shop, "槽位规则角色-" + suffix);

        String backpack = createItem(admin, backpackBody("B6 背包-" + suffix, 1, 20));
        String weapon = createItem(admin, weaponBody("B6 剑-" + suffix, 1));
        String otherWeapon = createItem(admin, weaponBody("B6 斧-" + suffix, 1));
        String headArmor = createItem(admin, armorBody("B6 头盔-" + suffix, "HEAD", 1));
        String potion = createItem(admin, consumableBody("B6 药水-" + suffix, 1));

        String backpackRow = characterItemIdOf(addItemOk(shop, cardId, backpack, 1));
        equipOk(shop, cardId, backpackRow, "BACKPACK");
        addItemOk(shop, cardId, weapon, 1);
        addItemOk(shop, cardId, otherWeapon, 1);
        String headRow = characterItemIdOf(addItemOk(shop, cardId, headArmor, 1));
        String potionRow = characterItemIdOf(addItemOk(shop, cardId, potion, 2));

        // 校验第 9 条：槽位与类型 / 部位不匹配 → 40011
        String weaponRow = rowIdOf(shop, cardId, weapon);
        assertError(equip(shop, cardId, weaponRow, "HEAD"),
                HttpStatus.BAD_REQUEST, ErrorCode.EQUIP_SLOT_MISMATCH.code());
        assertError(equip(shop, cardId, headRow, "BODY"),
                HttpStatus.BAD_REQUEST, ErrorCode.EQUIP_SLOT_MISMATCH.code());
        assertError(equip(shop, cardId, backpackRow, "RIGHT_HAND"),
                HttpStatus.BAD_REQUEST, ErrorCode.EQUIP_SLOT_MISMATCH.code());

        // 可堆叠物品不得上槽（Q-29）→ 40015
        assertError(equip(shop, cardId, potionRow, "RIGHT_HAND"),
                HttpStatus.BAD_REQUEST, ErrorCode.STACKABLE_CANNOT_EQUIP.code());

        // 先占右槽，再用另一把武器抢同一个槽 → 40923
        assertThat(equipOk(shop, cardId, weaponRow, "RIGHT_HAND").get("equipSlot"))
                .isEqualTo("RIGHT_HAND");
        String otherWeaponRow = rowIdOf(shop, cardId, otherWeapon);
        assertError(equip(shop, cardId, otherWeaponRow, "RIGHT_HAND"),
                HttpStatus.CONFLICT, ErrorCode.EQUIP_SLOT_OCCUPIED.code());

        // 另一个手是空的：能装
        assertThat(equipOk(shop, cardId, otherWeaponRow, "LEFT_HAND").get("equipSlot"))
                .isEqualTo("LEFT_HAND");

        // 重复装备到**同一个槽**是幂等的（不是"槽被占"）
        assertThat(equipOk(shop, cardId, weaponRow, "RIGHT_HAND").get("equipSlot"))
                .isEqualTo("RIGHT_HAND");

        // 上半身槽空着：合法部位能装
        assertThat(equipOk(shop, cardId, headRow, "HEAD").get("equipSlot")).isEqualTo("HEAD");

        // 卸下之后槽位腾空：左手空出来了，右手那件可以挪过去（同一行改槽，允许）
        assertThat(unequipOk(shop, cardId, otherWeaponRow).get("equipSlot")).isNull();
        assertThat(equipOk(shop, cardId, weaponRow, "LEFT_HAND").get("equipSlot"))
                .isEqualTo("LEFT_HAND");
        // 右手随之空出来：另一件能装进去
        assertThat(equipOk(shop, cardId, otherWeaponRow, "RIGHT_HAND").get("equipSlot"))
                .isEqualTo("RIGHT_HAND");
    }

    // ==================== B12：持有行带图标生效值（批次 101 / 契约 §93.2）====================

    /**
     * 持有行必须带 `iconUrl` / `iconIsDefault` 两项（批次 101 / 契约 §93.2）。
     *
     * 为什么钉在持有行上而不是「前端逐行再查 `GET /api/items/{itemId}`」：装备区要画六个槽的图标，
     * 逐行再查就是 N+1 次请求；而且那两次拿到的必须是**同一个**生效值，否则会在两个页面上
     * 看到两张不同的图（一份来自定义、一份来自本地映射）。这里断言三件事：
     *
     * 1. 字段存在且 `iconUrl` **永不为 null**（默认素材通用规则 §25 R4）；
     * 2. **没自定义图标**时：`iconUrl` = 该**物品类型**的默认图、`iconIsDefault = true`
     *    （武器 / 背包各自一张，不是全都落通用兜底图）；
     * 3. **有自定义图标**时：`iconUrl` = 自定义值、`iconIsDefault = false`（自定义优先于类型，§25 R3）。
     */
    @Test
    void heldRowsCarryEffectiveIconUrlAndDefaultFlag() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_ci_b12_" + suffix);
        String cardId = createNpc(shop, "图标角色-" + suffix);

        String backpack = createItem(admin, backpackBody("B12 背包-" + suffix, 1, 10));
        Map<String, Object> backpackBody = weaponBody("B12 剑-" + suffix, 1);
        String weapon = createItem(admin, backpackBody);

        // ① 没自定义图标：按类型落默认图，并标记「用的是默认图」
        equipOk(shop, cardId, characterItemIdOf(addItemOk(shop, cardId, backpack, 1)), "BACKPACK");
        String weaponRow = characterItemIdOf(addItemOk(shop, cardId, weapon, 1));
        equipOk(shop, cardId, weaponRow, "RIGHT_HAND");

        Map<String, Object> view = itemsView(shop, cardId);
        Map<String, Object> weaponRowView = rowByItemId(view, weapon);
        assertThat(weaponRowView.get("iconUrl"))
                .as("武器没自定义图标时 = 武器类型的默认图标")
                .isEqualTo("/api/assets/defaults/item-weapon-icon.png");
        assertThat(weaponRowView.get("iconIsDefault")).as("用的是默认图").isEqualTo(true);
        assertThat(rowByItemId(view, backpack).get("iconUrl"))
                .as("背包没自定义图标时 = 背包类型的默认图标（按类型挑图，不是通用兜底图）")
                .isEqualTo("/api/assets/defaults/item-backpack-icon.png");

        // ② 有自定义图标：自定义优先，且不再标记为默认图
        String customIcon = "https://example.test/icons/custom-sword-" + suffix + ".png";
        Map<String, Object> patched = new HashMap<>(weaponBody("B12 剑-" + suffix, 1));
        patched.put("iconUrl", customIcon);
        assertThat(put("/api/items/" + weapon, patched, admin).getStatusCode()).isEqualTo(HttpStatus.OK);

        Map<String, Object> afterPatch = rowByItemId(itemsView(shop, cardId), weapon);
        assertThat(afterPatch.get("iconUrl")).as("自定义图标优先于类型默认图").isEqualTo(customIcon);
        assertThat(afterPatch.get("iconIsDefault")).as("自定义图标不再算默认图").isEqualTo(false);

        // ③ 装备槽与图标在同一行上：装备区靠 `equipSlot` 决定画哪个槽、靠 `iconUrl` 画图
        assertThat(afterPatch.get("equipSlot")).as("这一行仍在右手槽（图标字段不改变槽位）")
                .isEqualTo("RIGHT_HAND");
    }

    // ==================== B7：可堆叠合并 ====================

    @Test
    void stackableItemsMergeIntoOneRow() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_ci_b7_" + suffix);
        String cardId = createNpc(shop, "堆叠角色-" + suffix);

        String backpack = createItem(admin, backpackBody("B7 背包-" + suffix, 1, 50));
        equipOk(shop, cardId, characterItemIdOf(addItemOk(shop, cardId, backpack, 1)), "BACKPACK");

        String potion = createItem(admin, consumableBody("B7 药水-" + suffix, 1));
        String weapon = createItem(admin, weaponBody("B7 剑-" + suffix, 1));

        // 可堆叠：第一次加 2，第二次加 3 → 同一行、数量累加 5
        String firstRowId = characterItemIdOf(addItemOk(shop, cardId, potion, 2));
        String secondRowId = characterItemIdOf(addItemOk(shop, cardId, potion, 3));
        assertThat(secondRowId).as("可堆叠物品必须合并到同一行").isEqualTo(firstRowId);
        assertThat(rowByItemId(itemsView(shop, cardId), potion).get("quantity")).isEqualTo(5);
        assertThat(heldRowCount(cardId, potion)).as("同一角色同一物品只保留一行").isEqualTo(1);

        // quantity 缺省按 1 读（仍然合并进同一行）
        String thirdRowId = characterItemIdOf(addItemOk(shop, cardId, potion, null));
        assertThat(thirdRowId).isEqualTo(firstRowId);
        assertThat(rowByItemId(itemsView(shop, cardId), potion).get("quantity")).isEqualTo(6);

        // 不可堆叠：quantity 必须等于 1 → 40000
        assertError(addItem(shop, cardId, weapon, 2),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertThat(heldRowCount(cardId, weapon)).isZero();

        // quantity < 1 → 40000
        assertError(addItem(shop, cardId, potion, 0),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
    }

    // ==================== B8：体积上限 ====================

    @Test
    void volumeOverCapacityIsRejected() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_ci_b8_" + suffix);
        String cardId = createNpc(shop, "容量角色-" + suffix);

        // 背包容量 5；装备后散放体积按 volume × quantity 累加
        String backpack = createItem(admin, backpackBody("B8 背包-" + suffix, 1, 5));
        equipOk(shop, cardId, characterItemIdOf(addItemOk(shop, cardId, backpack, 1)), "BACKPACK");

        String heavy = createItem(admin, weaponBody("B8 重剑-" + suffix, 3));
        String anotherHeavy = createItem(admin, weaponBody("B8 重锤-" + suffix, 3));
        String potion = createItem(admin, consumableBody("B8 药水-" + suffix, 1));

        // 3 ≤ 5 → 收下
        addItemOk(shop, cardId, heavy, 1);
        // 3 + 3 = 6 > 5 → 40014，且没有落库
        assertError(addItem(shop, cardId, anotherHeavy, 1),
                HttpStatus.BAD_REQUEST, ErrorCode.BACKPACK_CAPACITY_EXCEEDED.code());
        assertThat(heldRowCount(cardId, anotherHeavy)).isZero();

        // 3 + (1 × 2) = 5 → 恰好等于容量，允许
        addItemOk(shop, cardId, potion, 2);
        assertThat(itemsView(shop, cardId).get("looseVolume")).isEqualTo(5);

        // 再塞 1 点体积就超了
        assertError(addItem(shop, cardId, createItem(admin, weaponBody("B8 短刀-" + suffix, 1)), 1),
                HttpStatus.BAD_REQUEST, ErrorCode.BACKPACK_CAPACITY_EXCEEDED.code());

        // 背包类物品**散放**也占体积（豁免的是"没有背包时不得散放"，不是"不占地方"）
        assertError(addItem(shop, cardId, createItem(admin, backpackBody("B8 副包-" + suffix, 1, 5)), 1),
                HttpStatus.BAD_REQUEST, ErrorCode.BACKPACK_CAPACITY_EXCEEDED.code());
    }

    // ==================== B9：移除清槽（校验第 12 条）====================

    @Test
    void removeClearsEquipSlotAndFreesItForOthers() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_ci_b9_" + suffix);
        String cardId = createNpc(shop, "移除角色-" + suffix);

        String backpack = createItem(admin, backpackBody("B9 背包-" + suffix, 1, 10));
        equipOk(shop, cardId, characterItemIdOf(addItemOk(shop, cardId, backpack, 1)), "BACKPACK");

        String sword = createItem(admin, weaponBody("B9 剑-" + suffix, 1));
        String swordRow = characterItemIdOf(addItemOk(shop, cardId, sword, 1));
        equipOk(shop, cardId, swordRow, "RIGHT_HAND");

        // 移除：status = REMOVED **且** equip_slot 清空（唯一索引不带 status，留槽会永久占死）
        Map<String, Object> removed = data(post(
                "/api/characters/" + cardId + "/items/" + swordRow + "/remove", null, shop));
        assertThat(removed.get("status")).isEqualTo("REMOVED");
        assertThat(removed.get("equipSlot")).isNull();
        assertThat(jdbc.queryForObject(
                "select status from public.t_character_item where character_item_id = ?",
                String.class, swordRow)).isEqualTo("REMOVED");
        assertThat(jdbc.queryForObject(
                "select equip_slot from public.t_character_item where character_item_id = ?",
                String.class, swordRow)).isNull();

        // 列表只出「持有中」：已移除的行不在了
        assertThat(rowsOf(itemsView(shop, cardId)))
                .noneMatch(row -> swordRow.equals(row.get("characterItemId")));

        // 槽位真的腾出来了：另一件武器能装进右手
        String dagger = createItem(admin, weaponBody("B9 匕首-" + suffix, 1));
        String daggerRow = characterItemIdOf(addItemOk(shop, cardId, dagger, 1));
        assertThat(equipOk(shop, cardId, daggerRow, "RIGHT_HAND").get("equipSlot"))
                .isEqualTo("RIGHT_HAND");

        // 已移除的记录不能再装备（状态冲突）；再移除一次是幂等的
        assertError(equip(shop, cardId, swordRow, "RIGHT_HAND"),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());
        assertThat(data(post("/api/characters/" + cardId + "/items/" + swordRow + "/remove", null, shop))
                .get("status")).isEqualTo("REMOVED");
    }

    // ==================== B10：背包非空时的卸下 / 移除（契约 §95.3）====================

    /**
     * B10（契约 §95.3，批次 103）：已装备背包且背包里有散放物品时，**支持卸下 / 移除**，
     * 但**必须人工确认**；确认后散放物品**全部搬走**（NPC 卡 = 移除，店家没有仓库）。
     *
     * 三条判据各钉一件事：
     * 1. 不带 `confirm` → `40012`，且**一行都不动**（背包仍占槽、散放物品仍 HELD）——这否定「静默搬走」；
     * 2. 带 `confirm=true` 卸下 → 背包回散放、散放物品全变 REMOVED（GET 列表里都消失）；
     * 3. 同理对「移除」：确认后背包与散放物品都是 REMOVED，且没有槽位残留。
     */
    @Test
    void backpackWithLooseItemsRequiresConfirmationThenClearsThem() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_ci_b10_" + suffix);
        String cardId = createNpc(shop, "背包非空角色-" + suffix);

        String backpack = createItem(admin, backpackBody("B10 背包-" + suffix, 1, 10));
        String backpackRow = characterItemIdOf(addItemOk(shop, cardId, backpack, 1));
        equipOk(shop, cardId, backpackRow, "BACKPACK");

        String sword = createItem(admin, weaponBody("B10 剑-" + suffix, 2));
        String swordRow = characterItemIdOf(addItemOk(shop, cardId, sword, 1));

        // 1) 不带确认 → 40012（判据：缺确认时服务端必须拒绝，不能静默搬走别人的东西）
        assertError(post("/api/characters/" + cardId + "/items/" + backpackRow + "/unequip", null, shop),
                HttpStatus.BAD_REQUEST, ErrorCode.CONFIRM_REQUIRED.code());
        assertError(post("/api/characters/" + cardId + "/items/" + backpackRow + "/remove", null, shop),
                HttpStatus.BAD_REQUEST, ErrorCode.CONFIRM_REQUIRED.code());
        // 显式 confirm=false 与「不传」同义（前端老请求体 / 脚本误写都不能绕过）
        assertError(post("/api/characters/" + cardId + "/items/" + backpackRow + "/unequip",
                        Map.of("confirm", false), shop),
                HttpStatus.BAD_REQUEST, ErrorCode.CONFIRM_REQUIRED.code());

        // 拒绝之后状态一字未动：背包仍装备、剑仍散放
        Map<String, Object> view = itemsView(shop, cardId);
        assertThat(rowByItemId(view, backpack).get("equipSlot")).isEqualTo("BACKPACK");
        assertThat(rowByItemId(view, sword).get("equipSlot")).isNull();
        assertThat(rowByItemId(view, sword).get("status")).isEqualTo("HELD");

        // 2) 带确认卸下 → 背包回散放，散放物品被移除（NPC 卡：店家没有仓库）
        assertThat(unequipOk(shop, cardId, backpackRow, true).get("equipSlot")).isNull();
        Map<String, Object> afterUnequip = itemsView(shop, cardId);
        assertThat(rowByItemId(afterUnequip, backpack).get("equipSlot")).isNull();
        assertThat(rowsOf(afterUnequip))
                .as("确认卸下背包后，散放物品必须被搬走（NPC 卡 = 移除，不再出现在持有列表里）")
                .extracting(row -> row.get("characterItemId"))
                .doesNotContain(swordRow);

        // 3) 背包类物品本身散放时不受这条限制；但它现在是散放的，移除它不需要确认
        assertThat(data(post("/api/characters/" + cardId + "/items/" + backpackRow + "/remove",
                        Map.of("confirm", true), shop)).get("status")).isEqualTo("REMOVED");

        // 4) 重新装一个背包 + 散放武器，这次走「移除背包」：确认后两者都 REMOVED、槽位无残留
        String backpack2 = createItem(admin, backpackBody("B10 背包二-" + suffix, 1, 10));
        String backpack2Row = characterItemIdOf(addItemOk(shop, cardId, backpack2, 1));
        equipOk(shop, cardId, backpack2Row, "BACKPACK");
        String sword2 = createItem(admin, weaponBody("B10 剑二-" + suffix, 1));
        String sword2Row = characterItemIdOf(addItemOk(shop, cardId, sword2, 1));
        assertError(post("/api/characters/" + cardId + "/items/" + backpack2Row + "/remove", null, shop),
                HttpStatus.BAD_REQUEST, ErrorCode.CONFIRM_REQUIRED.code());
        assertThat(data(post("/api/characters/" + cardId + "/items/" + backpack2Row + "/remove",
                        Map.of("confirm", true), shop)).get("status")).isEqualTo("REMOVED");

        Map<String, Object> afterRemove = itemsView(shop, cardId);
        assertThat(afterRemove.get("items")).as("确认移除背包后卡上不该还有持有中的行").isNotNull();
        assertThat(rowsOf(afterRemove))
                .extracting(row -> row.get("characterItemId"))
                .as("背包与散放武器都必须离开持有列表（都已移除；背包槽位不得残留占位）")
                .doesNotContain(backpack2Row, sword2Row);
        assertThat(afterRemove.get("backpackCapacity")).as("没有已装备背包 → 容量为 null").isNull();
    }

    // ==================== B10-2：换装背包（契约 §95.2）====================

    /**
     * 换装（契约 §95.2，批次 103）：已装备背包时可以**直接装另一件背包**，
     * 要求新背包 `capacity` ≥ 当前（否则 `40019`）；旧背包回到散放，容量真源切到新背包。
     *
     * 三条判据：① 小 → 大允许、旧背包变散放、`backpackCapacity` 跟着变；
     * ② 大 → 小被拒 `40019` 且整笔不动；③ 等容量允许（用户原话「大于等于」）。
     * 另外钉一条边界：换装后旧背包变散放，散放体积超新容量 → `40014` 整笔拒绝。
     */
    @Test
    void swappingBackpackRequiresGreaterOrEqualCapacity() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_ci_swap_" + suffix);
        String cardId = createNpc(shop, "换包角色-" + suffix);

        String small = createItem(admin, backpackBody("B10-2 小包-" + suffix, 1, 10));
        String smallRow = characterItemIdOf(addItemOk(shop, cardId, small, 1));
        equipOk(shop, cardId, smallRow, "BACKPACK");
        assertThat(itemsView(shop, cardId).get("backpackCapacity")).isEqualTo(10);

        // ① 小 → 大：允许，旧背包变散放，容量切到新背包
        String big = createItem(admin, backpackBody("B10-2 大包-" + suffix, 1, 30));
        String bigRow = characterItemIdOf(addItemOk(shop, cardId, big, 1));
        assertThat(equipOk(shop, cardId, bigRow, "BACKPACK").get("equipSlot")).isEqualTo("BACKPACK");
        Map<String, Object> afterSwap = itemsView(shop, cardId);
        assertThat(afterSwap.get("backpackCapacity")).as("容量真源必须切到新背包").isEqualTo(30);
        assertThat(rowByItemId(afterSwap, small).get("equipSlot")).isNull();
        assertThat(rowByItemId(afterSwap, small).get("status")).isEqualTo("HELD");
        // 旧背包体积 1 变成散放 → looseVolume = 1（Long 与 long 比较必须显式取值，不能拿 Integer 比）
        assertThat(((Number) afterSwap.get("looseVolume")).longValue())
                .as("旧背包的体积要算进散放").isEqualTo(1L);

        // ② 大 → 小：40019，且整笔不动（大包仍装备、小包仍散放）
        String tiny = createItem(admin, backpackBody("B10-2 迷你包-" + suffix, 1, 5));
        String tinyRow = characterItemIdOf(addItemOk(shop, cardId, tiny, 1));
        assertError(equip(shop, cardId, tinyRow, "BACKPACK"),
                HttpStatus.BAD_REQUEST, ErrorCode.BACKPACK_SWAP_SHRINK_FORBIDDEN.code());
        Map<String, Object> afterReject = itemsView(shop, cardId);
        assertThat(rowByItemId(afterReject, big).get("equipSlot")).as("被拒后大包仍在背包槽").isEqualTo("BACKPACK");
        assertThat(rowByItemId(afterReject, tiny).get("equipSlot")).isNull();
        assertThat(afterReject.get("backpackCapacity")).isEqualTo(30);

        // ③ 等容量：允许（用户原话「容积大于等于当前背包」）
        String same = createItem(admin, backpackBody("B10-2 同容量包-" + suffix, 1, 30));
        String sameRow = characterItemIdOf(addItemOk(shop, cardId, same, 1));
        assertThat(equipOk(shop, cardId, sameRow, "BACKPACK").get("equipSlot")).isEqualTo("BACKPACK");
        Map<String, Object> afterSame = itemsView(shop, cardId);
        assertThat(rowByItemId(afterSame, big).get("equipSlot")).as("同容量换装后旧包回散放").isNull();
        assertThat(afterSame.get("backpackCapacity")).isEqualTo(30);

        // ④ 边界：换装会让**旧背包变成散放**，若因此超过新背包容量 → 40014 整笔拒绝。
        //    场景（另起一张卡，避免前面几次换装叠出来的散放量干扰）：
        //    当前背包 容量 10 / 体积 5（很占地方）+ 散放 6 → 换一个 容量 10 / 体积 1 的包，
        //    换完散放 = 6 + 5 = 11 > 10 → 40014（容量相等允许，但放不下旧背包）。
        String bulkyCard = createNpc(shop, "换包边界角色-" + suffix);
        String bulky = createItem(admin, backpackBody("B10-2 重型包-" + suffix, 5, 10));
        String bulkyRow = characterItemIdOf(addItemOk(shop, bulkyCard, bulky, 1));
        equipOk(shop, bulkyCard, bulkyRow, "BACKPACK");
        String filler = createItem(admin, weaponBody("B10-2 填充剑-" + suffix, 6));
        addItemOk(shop, bulkyCard, filler, 1);

        String light = createItem(admin, backpackBody("B10-2 轻便包-" + suffix, 1, 10));
        String lightRow = characterItemIdOf(addItemOk(shop, bulkyCard, light, 1));
        assertError(equip(shop, bulkyCard, lightRow, "BACKPACK"),
                HttpStatus.BAD_REQUEST, ErrorCode.BACKPACK_CAPACITY_EXCEEDED.code());
        Map<String, Object> afterOverflow = itemsView(shop, bulkyCard);
        assertThat(rowByItemId(afterOverflow, bulky).get("equipSlot"))
                .as("40014 整笔拒绝后重型包仍在背包槽").isEqualTo("BACKPACK");
        assertThat(rowByItemId(afterOverflow, light).get("equipSlot")).isNull();
        assertThat(((Number) afterOverflow.get("looseVolume")).longValue())
                .as("散放体积不变（填充剑 6 + 轻便包 1 = 7）").isEqualTo(7L);

        // ⑤ 反向边界（这一条专盯「换装体积复核的算法」）：**要装上去的那一件自己现在也是散放的**，
        //    它换完就上槽、不再占散放体积，所以必须先减掉它自己，再算旧背包挤进来。
        //    场景：背包 容量 2 / 体积 1；散放 = 待装包（体积 1）+ 填充（体积 1）= 2。
        //    正确算法：2 − 1（待装包上槽）＋ 1（旧背包变散放）= 2 ≤ 2 → **允许**。
        //    漏掉「减掉待装包」的算法会算成 2 + 1 = 3 > 2 → 误拒 40014。
        String tightCard = createNpc(shop, "换包紧容量角色-" + suffix);
        String tightOld = createItem(admin, backpackBody("B10-2 紧容量旧包-" + suffix, 1, 2));
        String tightOldRow = characterItemIdOf(addItemOk(shop, tightCard, tightOld, 1));
        equipOk(shop, tightCard, tightOldRow, "BACKPACK");
        String tightNew = createItem(admin, backpackBody("B10-2 紧容量新包-" + suffix, 1, 2));
        String tightNewRow = characterItemIdOf(addItemOk(shop, tightCard, tightNew, 1));
        String tightFiller = createItem(admin, weaponBody("B10-2 紧容量填充-" + suffix, 1));
        addItemOk(shop, tightCard, tightFiller, 1);
        assertThat(((Number) itemsView(shop, tightCard).get("looseVolume")).longValue())
                .as("前置：待装包 1 + 填充 1 = 2").isEqualTo(2L);

        assertThat(equipOk(shop, tightCard, tightNewRow, "BACKPACK").get("equipSlot"))
                .as("换装后恰好等于容量（2）→ 必须允许：这一条盯住「先减掉待装包自己」的算法")
                .isEqualTo("BACKPACK");
        Map<String, Object> afterTight = itemsView(shop, tightCard);
        assertThat(afterTight.get("backpackCapacity")).isEqualTo(2);
        assertThat(((Number) afterTight.get("looseVolume")).longValue())
                .as("换完只剩旧背包 1 + 填充 1 = 2").isEqualTo(2L);
        assertThat(rowByItemId(afterTight, tightOld).get("equipSlot")).isNull();
    }

    // ==================== B11：权限与归属 ====================

    @Test
    void ownershipIsCheckedOnEveryItemEndpoint() {
        String admin = adminToken();
        String owner = createShopAndLogin("it_ci_own_" + suffix);
        String other = createShopAndLogin("it_ci_oth_" + suffix);
        String cardId = createNpc(owner, "归属角色-" + suffix);
        String otherCardId = createNpc(owner, "归属角色二-" + suffix);

        String backpack = createItem(admin, backpackBody("B11 背包-" + suffix, 1, 10));
        String sword = createItem(admin, weaponBody("B11 剑-" + suffix, 1));

        // 别人的卡：读 → 40406（不可见即 404）；写 → 40302（可见但非卡主写）
        assertError(get("/api/characters/" + cardId + "/items", other),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND.code());
        assertError(addItem(other, cardId, backpack, 1),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER.code());
        assertError(post("/api/characters/" + cardId + "/items/it_missing_" + suffix + "/equip",
                        Map.of("equipSlot", "RIGHT_HAND"), other),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER.code());

        // 不存在的角色卡：40406
        assertError(get("/api/characters/it_missing_" + suffix + "/items", owner),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND.code());

        // 记录不属于这个角色：40416（用另一张自己的卡去操作第一张卡上的记录）
        String rowOnFirstCard = characterItemIdOf(addItemOk(owner, cardId, backpack, 1));
        assertError(post("/api/characters/" + otherCardId + "/items/" + rowOnFirstCard + "/equip",
                        Map.of("equipSlot", "BACKPACK"), owner),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_ITEM_NOT_FOUND.code());
        // 不存在的记录同样 40416
        assertError(post("/api/characters/" + cardId + "/items/it_missing_" + suffix + "/equip",
                        Map.of("equipSlot", "RIGHT_HAND"), owner),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_ITEM_NOT_FOUND.code());

        // 记录属于自己这张卡时一切正常（前一格测试的否证：40416 不是"什么都拒"）
        assertThat(equipOk(owner, cardId, rowOnFirstCard, "BACKPACK").get("equipSlot"))
                .isEqualTo("BACKPACK");
        assertThat(characterItemIdOf(addItemOk(owner, cardId, sword, 1))).isNotBlank();
    }

    // ==================== 补充：玩家卡同规则（物品只能从仓库来） ====================

    /**
     * 「NPC 与玩家卡通用」是 §26.3 / §5.4 第 4 条的明文：操作者 = 卡主，卡类别不参与判断。
     *
     * （契约 §31.5）起玩家卡多一条**来源**上的分岔：卡上的物品只能从本人仓库取出，
     * 「按 itemId 直接加」被拒（`40000`，校验第 44 条）。除此之外读 / 装备 / 汇总规则与 NPC 卡一致。
     *
     * 这是**独立的契约风险**（不是 B11 的重复）：`/api/npc-characters` 与 `/api/characters`
     * 是两个控制器，物品模块若误用了只认 NPC 的入口，这里会先红。
     */
    @Test
    void playerCardItemsComeFromWarehouseAndShareTheSameRules() {
        String admin = adminToken();
        String ownerLogin = "it_ci_pcown_" + suffix;
        String otherLogin = "it_ci_pcoth_" + suffix;
        String owner = createUserAndLogin(ownerLogin, Roles.PLAYER);
        String other = createUserAndLogin(otherLogin, Roles.PLAYER);
        String ownerId = userIdOf(ownerLogin);
        String cardId = createPlayerCard(owner, "玩家物品角色-" + suffix);

        String backpack = createItem(admin, backpackBody("玩家卡背包-" + suffix, 1, 10));

        // ：玩家卡「直接加物品」→ 40000（消息指明只能从仓库取）
        ResponseEntity<Map> rejected = addItem(owner, cardId, backpack, 1);
        assertError(rejected, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertThat(rejected.getBody().get("message").toString()).contains("玩家卡物品只能从仓库取出");

        // 正路：管理员发放到本人仓库 → 取货到卡（§31.4 第 5 行）
        grant(admin, ownerId, backpack, 1);
        ResponseEntity<Map> taken = post(
                "/api/warehouse/items/" + warehouseItemIdOf(owner, backpack) + "/to-character",
                Map.of("characterId", cardId, "quantity", 1), owner);
        assertThat(taken.getStatusCode()).as("取货到玩家卡应当成功：%s", taken.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(rowsOf(data(taken))).as("响应 = CharacterItemsView").isNotEmpty();

        // 非卡主：读 40406 / 写 40302（归属判定与 NPC 卡同一套）
        assertError(get("/api/characters/" + cardId + "/items", other),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND.code());
        assertError(addItem(other, cardId, backpack, 1),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER.code());

        // 装备 / 汇总同样可用（来源不同，卡上的规则不变）
        String rowId = rowIdOf(owner, cardId, backpack);
        assertThat(equipOk(owner, cardId, rowId, "BACKPACK").get("equipSlot"))
                .isEqualTo("BACKPACK");
        assertThat(itemsView(owner, cardId).get("backpackCapacity")).isEqualTo(10);
    }

    // ==================== 辅助 ====================

    private String adminToken() {
        return createUserAndLogin("it_ci_admin_" + suffix, Roles.ADMIN);
    }

    /** 按登录名取 user_id（：发放 / 取货这条链路要 userId）。 */
    private String userIdOf(String loginName) {
        return jdbc.queryForObject(
                "select user_id from public.t_user where login_name = ?", String.class, loginName);
    }

    /** 管理员把物品发放到玩家仓库（本类只用于「玩家卡物品从仓库来」那条用例）。 */
    private void grant(String admin, String playerId, String itemId, Integer quantity) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemId", itemId);
        if (quantity != null) {
            body.put("quantity", quantity);
        }
        ResponseEntity<Map> resp = post("/api/warehouse/" + playerId + "/items", body, admin);
        assertThat(resp.getStatusCode()).as("发放应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    /** 玩家仓库明细里该物品那一行的 `warehouseItemId`（取货端点要它）。 */
    @SuppressWarnings("unchecked")
    private String warehouseItemIdOf(String playerToken, String itemId) {
        ResponseEntity<Map> resp = get("/api/warehouse", playerToken);
        assertThat(resp.getStatusCode()).as("查仓库应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) data(resp).get("items");
        return rows.stream()
                .filter(row -> itemId.equals(row.get("itemId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("仓库里没有物品 " + itemId + " 的行"))
                .get("warehouseItemId").toString();
    }

    private String createNpc(String token, String name) {
        ResponseEntity<Map> resp = post("/api/npc-characters",
                Map.of("characterName", name, "gender", "M", "raceId", fixtureRaceId()), token);
        assertThat(resp.getStatusCode()).as("建 NPC 应当成功").isEqualTo(HttpStatus.OK);
        return data(resp).get("characterId").toString();
    }

    private String createPlayerCard(String token, String name) {
        ResponseEntity<Map> resp = post("/api/characters",
                Map.of("characterName", name, "gender", "M", "raceId", fixtureRaceId()), token);
        assertThat(resp.getStatusCode()).as("建玩家卡应当成功").isEqualTo(HttpStatus.OK);
        return data(resp).get("characterId").toString();
    }

    private Map<String, Object> weaponBody(String name, int volume) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "WEAPON");
        body.put("volume", volume);
        return body;
    }

    private Map<String, Object> backpackBody(String name, int volume, int capacity) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "BACKPACK");
        body.put("volume", volume);
        body.put("capacity", capacity);
        return body;
    }

    private Map<String, Object> armorBody(String name, String part, int volume) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "ARMOR");
        body.put("armorPart", part);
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

    private String createItem(String admin, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/items", body, admin);
        assertThat(resp.getStatusCode()).as("建物品应当成功：%s", body).isEqualTo(HttpStatus.OK);
        return data(resp).get("itemId").toString();
    }

    /** 加物品（`quantity` 传 null = 缺省，服务层按 1 读）。 */
    private ResponseEntity<Map> addItem(String token, String cardId, String itemId, Integer quantity) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemId", itemId);
        if (quantity != null) {
            body.put("quantity", quantity);
        }
        return post("/api/characters/" + cardId + "/items", body, token);
    }

    private Map<String, Object> addItemOk(String token, String cardId, String itemId, Integer quantity) {
        ResponseEntity<Map> resp = addItem(token, cardId, itemId, quantity);
        assertThat(resp.getStatusCode()).as("加物品应当成功").isEqualTo(HttpStatus.OK);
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

    private Map<String, Object> unequipOk(String token, String cardId, String rowId) {
        return unequipOk(token, cardId, rowId, false);
    }

    /** `confirm = true` 走过人工确认（契约 §95.3：背包非空时卸下 / 移除必须带它）。 */
    private Map<String, Object> unequipOk(String token, String cardId, String rowId, boolean confirm) {
        ResponseEntity<Map> resp = post(
                "/api/characters/" + cardId + "/items/" + rowId + "/unequip",
                Map.of("confirm", confirm), token);
        assertThat(resp.getStatusCode()).as("卸下应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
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

    private String rowIdOf(String token, String cardId, String itemId) {
        return rowByItemId(itemsView(token, cardId), itemId).get("characterItemId").toString();
    }

    private int heldRowCount(String cardId, String itemId) {
        return jdbc.queryForObject(
                "select count(*) from public.t_character_item "
                        + "where character_id = ? and item_id = ? and status = 'HELD'",
                Integer.class, cardId, itemId);
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, int code) {
        assertThat(resp.getStatusCode()).isEqualTo(status);
        assertThat(resp.getBody().get("code")).isEqualTo(code);
    }
}
