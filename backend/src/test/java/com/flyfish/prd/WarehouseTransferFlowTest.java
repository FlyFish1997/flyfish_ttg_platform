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
 * 「仓库 ↔ 角色卡」搬运与角色物品行为改造的端到端测试
 * （契约 §31.4 第 5 行 / §31.5 / §31.6）。
 *
 * | 判据（§31.4 / §31.5 / §31.9） | 用例 |
 * |---|---|
 * | 取货 = 扣源 + 加目标；可堆叠合并；归零行 `REMOVED` | {@link #takeOutToCharacterMovesQuantityAndMergesStackables()} |
 * | 取超量 / 数量 ≤ 0 → `40000`，仓库不动 | {@link #takeOutOverQuantityIsRejectedWithoutDeduction()} |
 * | 别人的仓库行 / 不存在的行 → `40420`（不暴露存在性） | {@link #takeOutRowOfAnotherPlayerIsHidden()} |
 * | 目标卡不属本人 → `40302`；不存在 → `40406`；非 PLAYER → `40300` | {@link #takeOutTargetsMustBeOwnPlayerCards()} |
 * | 无背包 → `40013`，**扣减回滚** | {@link #takeOutWithoutBackpackIsRejectedAndRolledBack()} |
 * | 超背包容量 → `40014`，扣减回滚 | {@link #takeOutExceedingBackpackCapacityIsRejected()} |
 * | 卸下放得进背包 → 回背包散放（不回仓库） | {@link #unequipReturnsToBackpackWhenItFits()} |
 * | 卸下无背包 → 玩家卡回仓库（行 `REMOVED`、仓库 +1） | {@link #unequipWithoutBackpackReturnsItemToWarehouse()} |
 * | 卸下超背包容量 → 玩家卡回仓库 | {@link #unequipOverCapacityReturnsItemToWarehouse()} |
 * | 回仓库容量不足 → `40017`，槽位保持原样（整笔回滚） | {@link #unequipReturnIsRolledBackWhenWarehouseIsFull()} |
 * | 移除玩家卡 → 回仓库；重复移除幂等（不重复入仓） | {@link #removeOnPlayerCardReturnsItemToWarehouse()} |
 * | NPC 卡：移除仍丢弃、卸下无背包仍报错，仓库不变 | {@link #npcCardKeepsDiscardSemanticsAndNeverTouchesWarehouse()} |
 * | 玩家卡直接加物品 → `40000`（消息指明只能从仓库取）；NPC 卡不变 | {@link #directAddOnPlayerCardIsRejectedWhileNpcStillWorks()} |
 * | 店铺持有的 `PLAYER` 类别卡按店铺卡处理：直接加 200、不进仓库取货链路 | {@link #shopOwnedPlayerKindCardIsTreatedAsShopCardAndStaysOutOfWarehouseFlow()} |
 * | 玩家卡卸下 / 移除已装备背包且卡上有散放物品：需确认（`40012`），确认后散放物品全部退回仓库（§95.3） | {@link #playerCardDetachingBackpackWithLooseItemsNeedsConfirmThenReturnsThemToWarehouse()} |
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）；物品 / 角色卡 / 账号都是本类现造的，
 * 断言既查接口响应也查库（`T_WAREHOUSE_ITEM` / `T_CHARACTER_ITEM`），不只看一边。
 */
class WarehouseTransferFlowTest extends AbstractApiTest {

    // ==================== 取货：成功 / 扣源加目标 / 堆叠合并 / 归零 REMOVED ====================

    @Test
    void takeOutToCharacterMovesQuantityAndMergesStackables() {
        String admin = adminToken();
        String login = "it_wt_ok_" + suffix;
        String player = createUserAndLogin(login, Roles.PLAYER);
        String playerId = userIdOf(login);
        String cardId = createPlayerCard(player, "取货角色-" + suffix);

        String backpack = createItem(admin, backpackBody("WT 背包-" + suffix, 1, 10));
        String potion = createItem(admin, consumableBody("WT 药水-" + suffix, 1));
        grant(admin, playerId, backpack, 1);
        grant(admin, playerId, potion, 3);

        // 仓库里可堆叠物品只有一行、数量 3；已占体积 = 1（背包）+ 3（药水）
        Map<String, Object> warehouse = warehouseView(player);
        assertThat(warehouse.get("capacity")).isEqualTo(100);
        assertThat(warehouse.get("usedVolume")).isEqualTo(4);
        assertUsedVolume(player, playerId, 4L);
        Map<String, Object> potionWarehouseRow = warehouseRowByItemId(warehouse, potion);
        assertThat(potionWarehouseRow.get("quantity")).as("发放时已按可堆叠合并单行").isEqualTo(3);
        String backpackRowId = warehouseItemIdOf(warehouseRowByItemId(warehouse, backpack));
        String potionRowId = warehouseItemIdOf(potionWarehouseRow);

        // ---- 取背包到卡：响应与 GET /api/characters/{id}/items 同形状 ----
        Map<String, Object> takenBackpack = toCharacterOk(player, backpackRowId, cardId, 1);
        assertThat(takenBackpack.get("backpackCapacity")).as("还没装备背包").isNull();
        assertThat(takenBackpack.get("looseVolume")).isEqualTo(1);
        assertThat(rowsOf(takenBackpack)).hasSize(1);
        assertThat(warehouseItemStatus(backpackRowId)).as("取空了 → REMOVED（不物理删）").isEqualTo("REMOVED");
        assertThat(warehouseHeldQuantity(backpack)).as("仓库里不再有 HELD 的背包").isZero();
        warehouse = warehouseView(player);
        assertThat(rowsOf(warehouse)).as("明细只出 HELD 行").hasSize(1);
        assertThat(rowsOf(warehouse))
                .as("取空的背包行不再出现在明细里")
                .noneMatch(row -> backpack.equals(row.get("itemId")));
        assertThat(warehouse.get("usedVolume")).isEqualTo(3);
        assertUsedVolume(player, playerId, 3L);
        // 归零行：数量写 0（与「扣数量、归零 → REMOVED」一致）
        assertThat(jdbc.queryForObject(
                "select quantity from public.t_warehouse_item where warehouse_item_id = ?",
                Integer.class, backpackRowId)).as("背包归零行 quantity 应为 0").isEqualTo(0);

        // 装备背包后才有容量真源
        equipOk(player, cardId, rowIdOf(player, cardId, backpack), "BACKPACK");

        // ---- 取药水 1 件，再取 2 件：卡上合并同一行 ----
        toCharacterOk(player, potionRowId, cardId, 1);
        assertThat(warehouseHeldQuantity(potion)).isEqualTo(2);
        String firstPotionRow = rowIdOf(player, cardId, potion);
        Map<String, Object> takenRest = toCharacterOk(player, potionRowId, cardId, 2);
        assertThat(takenRest.get("looseVolume")).as("药水散放 3 件 × volume 1").isEqualTo(3);
        assertThat(rowIdOf(player, cardId, potion)).as("可堆叠物品合并到同一行").isEqualTo(firstPotionRow);
        assertThat(rowByItemId(takenRest, potion).get("quantity")).isEqualTo(3);
        assertThat(heldRowCount(cardId, potion)).as("同一角色同一物品只保留一行").isEqualTo(1);

        // 仓库行归零 → REMOVED；玩家仓库清空
        assertThat(warehouseItemStatus(potionRowId)).isEqualTo("REMOVED");
        assertThat(warehouseHeldQuantity(potion)).isZero();
        warehouse = warehouseView(player);
        assertThat(warehouse.get("items")).isEqualTo(List.of());
        assertThat(warehouse.get("usedVolume")).isEqualTo(0);
        assertUsedVolume(player, playerId, 0L);

        // ---- 查库双向：两张表都真的写对了 ----
        assertThat(characterItemStatus(firstPotionRow)).isEqualTo("HELD");
        assertThat(jdbc.queryForObject(
                "select quantity from public.t_character_item where character_item_id = ?",
                Integer.class, firstPotionRow)).isEqualTo(3);
        assertThat(jdbc.queryForObject(
                "select quantity from public.t_warehouse_item where warehouse_item_id = ?",
                Integer.class, potionRowId)).as("归零行数量写 0").isEqualTo(0);
    }

    // ==================== 取货：数量边界 ====================

    @Test
    void takeOutOverQuantityIsRejectedWithoutDeduction() {
        String admin = adminToken();
        String login = "it_wt_over_" + suffix;
        String player = createUserAndLogin(login, Roles.PLAYER);
        String playerId = userIdOf(login);
        String cardId = createPlayerCard(player, "超量角色-" + suffix);

        String potion = createItem(admin, consumableBody("WT 超量药水-" + suffix, 1));
        grant(admin, playerId, potion, 2);
        String warehouseRowId = warehouseItemIdOf(warehouseRowByItemId(warehouseView(player), potion));

        // 取 3 > 行数量 2 → 40000；0 件同样 40000（契约 §31.4「quantity 1..仓库行数量」）
        assertError(toCharacter(player, warehouseRowId, cardId, 3),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertError(toCharacter(player, warehouseRowId, cardId, 0),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 没有生效：仓库还是 2 件，卡上一行都没有
        assertThat(warehouseHeldQuantity(potion)).isEqualTo(2);
        assertThat(rowsOf(warehouseView(player))).hasSize(1);
        assertThat(rowsOf(itemsView(player, cardId))).isEmpty();
    }

    // ==================== 取货：仓库行归属（40420 不暴露存在性）====================

    @Test
    void takeOutRowOfAnotherPlayerIsHidden() {
        String admin = adminToken();
        String ownerLogin = "it_wt_own_" + suffix;
        String otherLogin = "it_wt_oth_" + suffix;
        String owner = createUserAndLogin(ownerLogin, Roles.PLAYER);
        String other = createUserAndLogin(otherLogin, Roles.PLAYER);
        String ownerId = userIdOf(ownerLogin);
        String otherCardId = createPlayerCard(other, "旁人卡-" + suffix);

        String potion = createItem(admin, consumableBody("WT 归属药水-" + suffix, 1));
        grant(admin, ownerId, potion, 2);
        String ownerRowId = warehouseItemIdOf(warehouseRowByItemId(warehouseView(owner), potion));

        // 别人的仓库行 → 40420（与「不存在」同一个答案，不提供探测通道）
        assertError(toCharacter(other, ownerRowId, otherCardId, 1),
                HttpStatus.NOT_FOUND, ErrorCode.WAREHOUSE_ITEM_NOT_FOUND);
        assertError(toCharacter(owner, "it_missing_wh_" + suffix, createPlayerCard(owner, "缺行卡-" + suffix), 1),
                HttpStatus.NOT_FOUND, ErrorCode.WAREHOUSE_ITEM_NOT_FOUND);

        // 没被扣：仓库还是 2 件
        assertThat(warehouseHeldQuantity(potion)).isEqualTo(2);
    }

    // ==================== 取货：目标卡归属 / 权限 ====================

    @Test
    void takeOutTargetsMustBeOwnPlayerCards() {
        String admin = adminToken();
        String ownerLogin = "it_wt_cardown_" + suffix;
        String otherLogin = "it_wt_cardoth_" + suffix;
        String owner = createUserAndLogin(ownerLogin, Roles.PLAYER);
        String other = createUserAndLogin(otherLogin, Roles.PLAYER);
        String ownerId = userIdOf(ownerLogin);
        String otherCardId = createPlayerCard(other, "他人卡-" + suffix);

        String potion = createItem(admin, consumableBody("WT 目标卡药水-" + suffix, 1));
        grant(admin, ownerId, potion, 1);
        String rowId = warehouseItemIdOf(warehouseRowByItemId(warehouseView(owner), potion));

        // 取到别人的卡 → 40302（卡存在但卡主不是你）；扣减回滚
        assertError(toCharacter(owner, rowId, otherCardId, 1),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertThat(warehouseHeldQuantity(potion)).as("失败必须回滚扣减（不许凭空少）").isEqualTo(1);
        assertUsedVolume(owner, ownerId, 1L);

        // 取到不存在的卡 → 40406
        assertError(toCharacter(owner, rowId, "it_missing_card_" + suffix, 1),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);
        assertThat(warehouseHeldQuantity(potion)).isEqualTo(1);

        // 非 PLAYER 调用 → 40300（§31.3「非 PLAYER 调用」）
        String shop = createShopAndLogin("it_wt_shop_" + suffix);
        String ownerCardId = createPlayerCard(owner, "本人卡-" + suffix);
        assertError(toCharacter(shop, rowId, ownerCardId, 1),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertThat(warehouseHeldQuantity(potion)).isEqualTo(1);
    }

    // ==================== 取货：卡侧校验（40013 / 40014 且扣减回滚）====================

    @Test
    void takeOutWithoutBackpackIsRejectedAndRolledBack() {
        String admin = adminToken();
        String login = "it_wt_nobag_" + suffix;
        String player = createUserAndLogin(login, Roles.PLAYER);
        String playerId = userIdOf(login);
        String cardId = createPlayerCard(player, "无背包取货-" + suffix);

        String weapon = createItem(admin, weaponBody("WT 无背包武器-" + suffix, 1));
        grant(admin, playerId, weapon, 1);
        String rowId = warehouseItemIdOf(warehouseRowByItemId(warehouseView(player), weapon));

        assertError(toCharacter(player, rowId, cardId, 1),
                HttpStatus.BAD_REQUEST, ErrorCode.NO_BACKPACK_FOR_LOOSE_ITEM);
        assertThat(warehouseHeldQuantity(weapon)).as("加卡失败 → 扣减回滚").isEqualTo(1);
        assertThat(rowsOf(itemsView(player, cardId))).isEmpty();
        assertThat(warehouseItemStatus(rowId)).isEqualTo("HELD");
    }

    @Test
    void takeOutExceedingBackpackCapacityIsRejected() {
        String admin = adminToken();
        String login = "it_wt_vol_" + suffix;
        String player = createUserAndLogin(login, Roles.PLAYER);
        String playerId = userIdOf(login);
        String cardId = createPlayerCard(player, "超容量取货-" + suffix);

        String backpack = createItem(admin, backpackBody("WT 小包-" + suffix, 1, 1));
        String weapon = createItem(admin, weaponBody("WT 重武-" + suffix, 2));
        grant(admin, playerId, backpack, 1);
        grant(admin, playerId, weapon, 1);

        // 先把背包取到卡并装备（容量 1）
        toCharacterOk(player, warehouseItemIdOf(warehouseRowByItemId(warehouseView(player), backpack)), cardId, 1);
        equipOk(player, cardId, rowIdOf(player, cardId, backpack), "BACKPACK");

        String weaponRowId = warehouseItemIdOf(warehouseRowByItemId(warehouseView(player), weapon));
        assertError(toCharacter(player, weaponRowId, cardId, 1),
                HttpStatus.BAD_REQUEST, ErrorCode.BACKPACK_CAPACITY_EXCEEDED);
        assertThat(warehouseHeldQuantity(weapon)).as("加卡失败 → 扣减回滚").isEqualTo(1);
        assertThat(heldRowCount(cardId, weapon)).isZero();
    }

    // ==================== 卸下：放得进背包 → 回背包 ====================

    @Test
    void unequipReturnsToBackpackWhenItFits() {
        String admin = adminToken();
        String login = "it_wt_uneq_" + suffix;
        String player = createUserAndLogin(login, Roles.PLAYER);
        String playerId = userIdOf(login);
        String cardId = createPlayerCard(player, "卸下回背包-" + suffix);

        String backpack = createItem(admin, backpackBody("WT 卸下包-" + suffix, 1, 10));
        String weapon = createItem(admin, weaponBody("WT 卸下剑-" + suffix, 3));
        grant(admin, playerId, backpack, 1);
        grant(admin, playerId, weapon, 1);
        toCharacterOk(player, warehouseItemIdOf(warehouseRowByItemId(warehouseView(player), backpack)), cardId, 1);
        equipOk(player, cardId, rowIdOf(player, cardId, backpack), "BACKPACK");
        toCharacterOk(player, warehouseItemIdOf(warehouseRowByItemId(warehouseView(player), weapon)), cardId, 1);

        String weaponRow = rowIdOf(player, cardId, weapon);
        equipOk(player, cardId, weaponRow, "RIGHT_HAND");
        assertThat(itemsView(player, cardId).get("looseVolume")).as("装备后不占背包体积").isEqualTo(0);

        // 卸下：放得进背包 → 回背包散放，**不进仓库**
        Map<String, Object> unequipped = unequipOk(player, cardId, weaponRow);
        assertThat(unequipped.get("equipSlot")).isNull();
        assertThat(unequipped.get("status")).isEqualTo("HELD");
        assertThat(characterItemSlot(weaponRow)).isNull();
        assertThat(characterItemStatus(weaponRow)).isEqualTo("HELD");
        assertThat(itemsView(player, cardId).get("looseVolume")).isEqualTo(3);
        assertThat(warehouseHeldQuantity(weapon)).as("回背包不是回仓库").isZero();
        // 回背包成功 → 仓库 usedVolume 仍是 0，且卡上该物品仍是 HELD 行
        assertUsedVolume(player, playerId, 0L);
        assertThat(jdbc.queryForList(
                "select item_id from public.t_character_item where character_id = ? and status = 'HELD'",
                String.class, cardId)).as("回背包后卡上仍有该物品的 HELD 行").contains(weapon);
    }

    // ==================== 卸下：无背包 → 玩家卡回仓库 ====================

    @Test
    void unequipWithoutBackpackReturnsItemToWarehouse() {
        String admin = adminToken();
        String login = "it_wt_uneqnb_" + suffix;
        String player = createUserAndLogin(login, Roles.PLAYER);
        String playerId = userIdOf(login);
        String cardId = createPlayerCard(player, "卸下无背包-" + suffix);

        String backpack = createItem(admin, backpackBody("WT 卸下无包-" + suffix, 1, 10));
        String weapon = createItem(admin, weaponBody("WT 卸下无包剑-" + suffix, 2));
        grant(admin, playerId, backpack, 1);
        grant(admin, playerId, weapon, 1);
        toCharacterOk(player, warehouseItemIdOf(warehouseRowByItemId(warehouseView(player), backpack)), cardId, 1);
        String backpackRow = rowIdOf(player, cardId, backpack);
        equipOk(player, cardId, backpackRow, "BACKPACK");
        toCharacterOk(player, warehouseItemIdOf(warehouseRowByItemId(warehouseView(player), weapon)), cardId, 1);
        String weaponRow = rowIdOf(player, cardId, weapon);
        equipOk(player, cardId, weaponRow, "RIGHT_HAND");

        // 先移除已装备背包（玩家卡 = 回仓库，且此时没有散放物品 → 不需要确认）
        assertThat(data(post("/api/characters/" + cardId + "/items/" + backpackRow + "/remove", null, player))
                .get("status")).isEqualTo("REMOVED");
        assertThat(warehouseHeldQuantity(backpack)).isEqualTo(1);
        assertUsedVolume(player, playerId, 1L);
        assertCardHasNoHeldItem(cardId, backpack);

        // 卡上已无装备背包：卸下武器 → 40013 情形 → 玩家卡**不报错、自动回仓库**
        Map<String, Object> unequipped = unequipOk(player, cardId, weaponRow);
        assertThat(unequipped.get("status")).isEqualTo("REMOVED");
        assertThat(unequipped.get("equipSlot")).isNull();
        assertThat(characterItemStatus(weaponRow)).isEqualTo("REMOVED");
        assertThat(characterItemSlot(weaponRow)).isNull();
        assertThat(warehouseHeldQuantity(weapon)).as("卸下回仓库：仓库 +1").isEqualTo(1);
        // 两边对齐：仓库 usedVolume = 背包 1 + 武器 2；卡上已无这两件物品的 HELD 行
        assertUsedVolume(player, playerId, 3L);
        assertCardHasNoHeldItem(cardId, weapon);
        assertThat(rowsOf(itemsView(player, cardId))).isEmpty();
        // 查库双向：仓库行真的在
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_warehouse_item where item_id = ? and status = 'HELD'",
                Integer.class, weapon)).isEqualTo(1);
    }

    // ==================== 卸下：超背包容量 → 玩家卡回仓库 ====================

    @Test
    void unequipOverCapacityReturnsItemToWarehouse() {
        String admin = adminToken();
        String login = "it_wt_uneqvol_" + suffix;
        String player = createUserAndLogin(login, Roles.PLAYER);
        String playerId = userIdOf(login);
        String cardId = createPlayerCard(player, "卸下超容量-" + suffix);

        String backpack = createItem(admin, backpackBody("WT 超容包-" + suffix, 1, 3));
        String weaponA = createItem(admin, weaponBody("WT 超容剑A-" + suffix, 2));
        String weaponB = createItem(admin, weaponBody("WT 超容剑B-" + suffix, 2));
        grant(admin, playerId, backpack, 1);
        grant(admin, playerId, weaponA, 1);
        grant(admin, playerId, weaponB, 1);

        toCharacterOk(player, warehouseItemIdOf(warehouseRowByItemId(warehouseView(player), backpack)), cardId, 1);
        equipOk(player, cardId, rowIdOf(player, cardId, backpack), "BACKPACK");
        toCharacterOk(player, warehouseItemIdOf(warehouseRowByItemId(warehouseView(player), weaponA)), cardId, 1);
        String rowA = rowIdOf(player, cardId, weaponA);
        equipOk(player, cardId, rowA, "RIGHT_HAND");
        toCharacterOk(player, warehouseItemIdOf(warehouseRowByItemId(warehouseView(player), weaponB)), cardId, 1);
        assertThat(itemsView(player, cardId).get("looseVolume")).isEqualTo(2);

        // 卸下 A：散放 2 + 2 = 4 > 容量 3 → 玩家卡改道回仓库
        Map<String, Object> unequipped = unequipOk(player, cardId, rowA);
        assertThat(unequipped.get("status")).isEqualTo("REMOVED");
        assertThat(unequipped.get("equipSlot")).isNull();
        assertThat(characterItemStatus(rowA)).isEqualTo("REMOVED");
        assertThat(warehouseHeldQuantity(weaponA)).isEqualTo(1);
        // 两边对齐：仓库 usedVolume = 回仓武器 2；卡上已无 A 的 HELD 行，B 仍是散放持有行
        assertUsedVolume(player, playerId, 2L);
        assertCardHasNoHeldItem(cardId, weaponA);
        assertThat(rowByItemId(itemsView(player, cardId), weaponB).get("status")).isEqualTo("HELD");
        assertThat(rowByItemId(itemsView(player, cardId), weaponB).get("equipSlot")).isNull();
    }

    // ==================== 卸下改道回仓库：仓库满 → 40017 且槽位不动 ====================

    @Test
    void unequipReturnIsRolledBackWhenWarehouseIsFull() {
        String admin = adminToken();
        String login = "it_wt_full_" + suffix;
        String player = createUserAndLogin(login, Roles.PLAYER);
        String playerId = userIdOf(login);
        String cardId = createPlayerCard(player, "仓库满回滚-" + suffix);

        String backpack = createItem(admin, backpackBody("WT 满仓包-" + suffix, 1, 3));
        String weaponA = createItem(admin, weaponBody("WT 满仓剑A-" + suffix, 2));
        String weaponB = createItem(admin, weaponBody("WT 满仓剑B-" + suffix, 2));
        grant(admin, playerId, backpack, 1);
        grant(admin, playerId, weaponA, 1);
        grant(admin, playerId, weaponB, 1);
        toCharacterOk(player, warehouseItemIdOf(warehouseRowByItemId(warehouseView(player), backpack)), cardId, 1);
        equipOk(player, cardId, rowIdOf(player, cardId, backpack), "BACKPACK");
        toCharacterOk(player, warehouseItemIdOf(warehouseRowByItemId(warehouseView(player), weaponA)), cardId, 1);
        String rowA = rowIdOf(player, cardId, weaponA);
        equipOk(player, cardId, rowA, "RIGHT_HAND");
        toCharacterOk(player, warehouseItemIdOf(warehouseRowByItemId(warehouseView(player), weaponB)), cardId, 1);

        // 仓库清空后把容量调到 0：回仓必然放不下
        assertThat(warehouseView(player).get("usedVolume")).isEqualTo(0);
        adjustCapacityOk(admin, playerId, 0);

        assertError(post("/api/characters/" + cardId + "/items/" + rowA + "/unequip", null, player),
                HttpStatus.BAD_REQUEST, ErrorCode.WAREHOUSE_CAPACITY_EXCEEDED);
        // 整笔回滚：槽位保持原样、行仍持有、仓库没有多出东西
        assertThat(characterItemSlot(rowA)).as("仓库不足时槽位保持原样").isEqualTo("RIGHT_HAND");
        assertThat(characterItemStatus(rowA)).isEqualTo("HELD");
        assertThat(warehouseHeldQuantity(weaponA)).isZero();
        // 两边对齐：整笔回滚后仓库仍是空仓（usedVolume = 0），卡上该行仍占槽
        assertUsedVolume(player, playerId, 0L);
        assertThat(rowsOf(itemsView(player, cardId)))
                .anyMatch(row -> rowA.equals(row.get("characterItemId")) && "RIGHT_HAND".equals(row.get("equipSlot")));
    }

    // ==================== 移除：玩家卡回仓库 + 幂等 ====================

    @Test
    void removeOnPlayerCardReturnsItemToWarehouse() {
        String admin = adminToken();
        String login = "it_wt_rem_" + suffix;
        String player = createUserAndLogin(login, Roles.PLAYER);
        String playerId = userIdOf(login);
        String cardId = createPlayerCard(player, "移除回仓库-" + suffix);

        String backpack = createItem(admin, backpackBody("WT 移除包-" + suffix, 1, 10));
        String weapon = createItem(admin, weaponBody("WT 移除剑-" + suffix, 2));
        grant(admin, playerId, backpack, 1);
        grant(admin, playerId, weapon, 1);
        toCharacterOk(player, warehouseItemIdOf(warehouseRowByItemId(warehouseView(player), backpack)), cardId, 1);
        equipOk(player, cardId, rowIdOf(player, cardId, backpack), "BACKPACK");
        toCharacterOk(player, warehouseItemIdOf(warehouseRowByItemId(warehouseView(player), weapon)), cardId, 1);
        String weaponRow = rowIdOf(player, cardId, weapon);

        // 移除（散放的武器）→ 玩家卡回仓库
        Map<String, Object> removed = data(post(
                "/api/characters/" + cardId + "/items/" + weaponRow + "/remove", null, player));
        assertThat(removed.get("status")).isEqualTo("REMOVED");
        assertThat(removed.get("equipSlot")).isNull();
        assertThat(characterItemStatus(weaponRow)).isEqualTo("REMOVED");
        assertThat(warehouseHeldQuantity(weapon)).isEqualTo(1);
        // 两边对齐：仓库 usedVolume = 回仓武器 2；卡上已无该物品的 HELD 行
        assertUsedVolume(player, playerId, 2L);
        assertCardHasNoHeldItem(cardId, weapon);

        // 再移除一次：幂等，**不会重复入仓**
        Map<String, Object> again = data(post(
                "/api/characters/" + cardId + "/items/" + weaponRow + "/remove", null, player));
        assertThat(again.get("status")).isEqualTo("REMOVED");
        assertThat(warehouseHeldQuantity(weapon)).as("重复移除不能把同一件东西再塞一次仓库").isEqualTo(1);
        assertUsedVolume(player, playerId, 2L);
    }

    // ==================== NPC 卡：丢弃语义 / 无背包报错，仓库不变 ====================

    @Test
    void npcCardKeepsDiscardSemanticsAndNeverTouchesWarehouse() {
        String admin = adminToken();
        String shopLogin = "it_wt_npc_" + suffix;
        String shop = createShopAndLogin(shopLogin);
        String shopId = userIdOf(shopLogin);
        String cardId = createNpc(shop, "NPC 物品角色-" + suffix);

        String backpack = createItem(admin, backpackBody("WT NPC 包-" + suffix, 1, 10));
        String weapon = createItem(admin, weaponBody("WT NPC 剑-" + suffix, 1));

        // NPC 卡：直接加物品的行为保持不变（背包类豁免、装备后武器可加）
        String backpackRow = characterItemIdOf(addItemOk(shop, cardId, backpack, 1));
        equipOk(shop, cardId, backpackRow, "BACKPACK");
        String weaponRow = characterItemIdOf(addItemOk(shop, cardId, weapon, 1));
        equipOk(shop, cardId, weaponRow, "RIGHT_HAND");

        // 移除已装备背包（卡上无散放物品）→ 原「丢弃」：REMOVED，不进仓库
        assertThat(data(post("/api/characters/" + cardId + "/items/" + backpackRow + "/remove", null, shop))
                .get("status")).isEqualTo("REMOVED");
        assertThat(warehouseHeldQuantity(backpack)).isZero();

        // 此时卡上无装备背包：卸下武器 → NPC 卡**保持报错 40013**（不回仓库）
        assertError(post("/api/characters/" + cardId + "/items/" + weaponRow + "/unequip", null, shop),
                HttpStatus.BAD_REQUEST, ErrorCode.NO_BACKPACK_FOR_LOOSE_ITEM);
        assertThat(characterItemSlot(weaponRow)).isEqualTo("RIGHT_HAND");
        assertThat(characterItemStatus(weaponRow)).isEqualTo("HELD");

        // 移除武器 → 仍丢弃
        assertThat(data(post("/api/characters/" + cardId + "/items/" + weaponRow + "/remove", null, shop))
                .get("status")).isEqualTo("REMOVED");
        assertThat(characterItemSlot(weaponRow)).isNull();
        assertThat(warehouseHeldQuantity(weapon)).isZero();
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_warehouse where user_id = ?", Integer.class, shopId))
                .as("店家 / 管理员没有仓库：NPC 卡的操作不能建出仓库").isEqualTo(0);
    }

    // ==================== 玩家卡直接加物品 → 40000；NPC 卡不变 ====================

    @Test
    void directAddOnPlayerCardIsRejectedWhileNpcStillWorks() {
        String admin = adminToken();
        String login = "it_wt_direct_" + suffix;
        String player = createUserAndLogin(login, Roles.PLAYER);
        String cardId = createPlayerCard(player, "直接加拒绝-" + suffix);
        String backpack = createItem(admin, backpackBody("WT 直接加包-" + suffix, 1, 10));

        // 玩家卡 → 40000，message 指明只能从仓库取
        ResponseEntity<Map> rejected = post("/api/characters/" + cardId + "/items",
                Map.of("itemId", backpack, "quantity", 1), player);
        assertError(rejected, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(rejected.getBody().get("message").toString()).contains("玩家卡物品只能从仓库取出");
        assertThat(rowsOf(itemsView(player, cardId))).isEmpty();

        // NPC 卡：原行为不变（正控，证明 40000 不是"什么都拒"）
        String shop = createShopAndLogin("it_wt_directshop_" + suffix);
        String npcCardId = createNpc(shop, "直接加 NPC-" + suffix);
        assertThat(addItemOk(shop, npcCardId, backpack, 1).get("characterId")).isEqualTo(npcCardId);
    }

    // ==================== 店铺持有的 PLAYER 类别卡：按店铺卡处理（§31.5 口径）====================

    /**
     * 边界：**店家可以建 `characterKind = PLAYER` 的卡**（§14.2 明文「玩家与店家都能建自己的卡」），
     * 但 §31.5 的「玩家卡 / NPC 卡」按**卡主的 `user_type`** 判，所以这张卡要按**店铺卡**处理：
     *
     * 1. 「直接加物品」成功（200）——玩家卡的 40000 不适用于它；
     * 2. **不进玩家仓库链路**：玩家不能把仓库物品取到这张卡上（卡主不是该玩家 → `40302`）；
     *    卡主自己也进不了取货端点（调用方非 `PLAYER` → `40300`）。
     *
     * 否证点：若有人把判定改成 `character_kind`，第 1 条会变成 40000；
     * 若取货链路漏判卡主，第 2 条会成功或返回别的码。
     */
    @Test
    void shopOwnedPlayerKindCardIsTreatedAsShopCardAndStaysOutOfWarehouseFlow() {
        String admin = adminToken();
        String shopLogin = "it_wt_shopcard_" + suffix;
        String shop = createShopAndLogin(shopLogin);
        String playerLogin = "it_wt_shopcardown_" + suffix;
        String player = createUserAndLogin(playerLogin, Roles.PLAYER);
        String playerId = userIdOf(playerLogin);

        // 边界前提：这张卡的类别确实是 PLAYER，但卡主是店家（user_type = SHOP）
        String cardId = createPlayerCard(shop, "店铺玩家类别卡-" + suffix);
        assertThat(data(get("/api/characters/" + cardId, shop)).get("characterKind"))
                .as("边界前提：卡的类别是 PLAYER（卡主却是店家）").isEqualTo("PLAYER");

        String backpack = createItem(admin, backpackBody("WT 店铺卡包-" + suffix, 1, 10));

        // 1) 按卡主 user_type 判 → 店铺卡：直接加物品成功（玩家卡 40000 不适用）
        ResponseEntity<Map> added = addItem(shop, cardId, backpack, 1);
        assertThat(added.getStatusCode())
                .as("店铺持有的 PLAYER 类别卡应按店铺卡处理，直接加物品应当 200：%s", added.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(characterItemIdOf(data(added))).isNotBlank();

        // 2) 不进玩家仓库链路：玩家取货到这张卡 → 40302（卡主不是该玩家），且仓库扣减回滚
        String potion = createItem(admin, consumableBody("WT 店铺卡药水-" + suffix, 1));
        grant(admin, playerId, potion, 1);
        String potionRowId = warehouseItemIdOf(warehouseRowByItemId(warehouseView(player), potion));
        assertError(toCharacter(player, potionRowId, cardId, 1),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertThat(warehouseHeldQuantity(potion))
                .as("对店铺卡取货失败 → 仓库扣减必须回滚").isEqualTo(1);
        assertUsedVolume(player, playerId, 1L);
        // 卡主自己也进不了取货端点（非 PLAYER 调用 → 40300）：这张卡没有「从仓库取」的入口
        assertError(toCharacter(shop, potionRowId, cardId, 1),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
    }

    // ==================== 玩家卡：卸下 / 移除已装备背包且背包非空（契约 §95.3）====================

    /**
     * 玩家卡与 NPC 卡同一套规则（契约 §95.3，批次 103）：已装备背包且背包里有散放物品时，
     * 卸下 / 移除**支持**，但**必须人工确认**；确认后散放物品**全部退回仓库**。
     *
     * 判据（每条都带否证）：
     * 1. 不带确认 → `40012`，且**一行都没动、仓库没多出行**——否定「静默搬走」；
     * 2. 带确认卸下 → 背包回散放、散放武器离开卡（`REMOVED` 且不在持有列表）、仓库多出该武器、
     *    `usedVolume` 与 `Σ(volume × quantity)` 两边对齐（扣源 + 加目标，校验第 44 条）；
     * 3. 仓库剩余容量不足（调成 0）时 → `40017` 整笔回滚：背包仍占槽、武器仍在卡上、仓库不多行。
     */
    @Test
    void playerCardDetachingBackpackWithLooseItemsNeedsConfirmThenReturnsThemToWarehouse() {
        String admin = adminToken();
        String login = "it_wt_pcguard_" + suffix;
        String player = createUserAndLogin(login, Roles.PLAYER);
        String playerId = userIdOf(login);
        String cardId = createPlayerCard(player, "玩家卡95.3-" + suffix);

        String backpack = createItem(admin, backpackBody("WT 玩家卡背包-" + suffix, 1, 10));
        String weapon = createItem(admin, weaponBody("WT 玩家卡守卫剑-" + suffix, 2));
        grant(admin, playerId, backpack, 1);
        grant(admin, playerId, weapon, 1);
        toCharacterOk(player, warehouseItemIdOf(warehouseRowByItemId(warehouseView(player), backpack)), cardId, 1);
        String backpackRow = rowIdOf(player, cardId, backpack);
        equipOk(player, cardId, backpackRow, "BACKPACK");
        toCharacterOk(player, warehouseItemIdOf(warehouseRowByItemId(warehouseView(player), weapon)), cardId, 1);
        String weaponRow = rowIdOf(player, cardId, weapon);
        assertUsedVolume(player, playerId, 0L);

        // 1) 缺确认 → 40012，且状态与仓库都没动（否证）
        assertError(post("/api/characters/" + cardId + "/items/" + backpackRow + "/unequip", null, player),
                HttpStatus.BAD_REQUEST, ErrorCode.CONFIRM_REQUIRED);
        assertError(post("/api/characters/" + cardId + "/items/" + backpackRow + "/remove", null, player),
                HttpStatus.BAD_REQUEST, ErrorCode.CONFIRM_REQUIRED);
        assertThat(characterItemStatus(backpackRow)).as("40012 拒绝后背包行必须仍 HELD").isEqualTo("HELD");
        assertThat(characterItemSlot(backpackRow)).as("40012 拒绝后背包槽位必须仍是 BACKPACK").isEqualTo("BACKPACK");
        assertThat(characterItemStatus(weaponRow)).as("40012 拒绝后散放武器必须仍 HELD").isEqualTo("HELD");
        assertThat(warehouseHeldQuantity(backpack)).as("40012 不是「回仓库」：仓库不应多出背包").isZero();
        assertThat(warehouseHeldQuantity(weapon)).as("40012 不是「回仓库」：仓库不应多出武器").isZero();
        assertThat(rowsOf(itemsView(player, cardId)))
                .extracting(row -> row.get("characterItemId"))
                .as("拒绝后卡上仍应有背包与武器两行")
                .contains(backpackRow, weaponRow);

        // 2) 仓库先塞满（容量调 0）→ 带确认卸下仍要拒 40017 并整笔回滚
        adjustCapacityOk(admin, playerId, 0);
        assertError(post("/api/characters/" + cardId + "/items/" + backpackRow + "/unequip",
                        Map.of("confirm", true), player),
                HttpStatus.BAD_REQUEST, ErrorCode.WAREHOUSE_CAPACITY_EXCEEDED);
        assertThat(characterItemStatus(backpackRow)).as("40017 回滚后背包仍 HELD").isEqualTo("HELD");
        assertThat(characterItemSlot(backpackRow)).as("40017 回滚后背包槽位不变").isEqualTo("BACKPACK");
        assertThat(characterItemStatus(weaponRow)).as("40017 回滚后武器仍在卡上").isEqualTo("HELD");
        assertThat(warehouseHeldQuantity(weapon)).as("40017 是整笔回滚：仓库不该多出武器").isZero();

        // 3) 容量放开后再确认卸下 → 散放物品回仓库，背包回散放
        adjustCapacityOk(admin, playerId, 100);
        assertThat(unequipOk(player, cardId, backpackRow, true).get("equipSlot")).isNull();
        assertThat(characterItemSlot(backpackRow)).as("背包回散放").isNull();
        assertThat(characterItemStatus(weaponRow)).as("散放武器离开卡（回仓库）").isEqualTo("REMOVED");
        assertThat(characterItemSlot(weaponRow)).as("回仓库的行也要清槽").isNull();
        assertThat(warehouseHeldQuantity(weapon)).as("武器进了仓库").isEqualTo(1);
        assertThat(warehouseHeldQuantity(backpack)).as("背包只是回散放，**不进**仓库").isZero();
        assertUsedVolume(player, playerId, 2L);
        // 卡上只剩背包一行（散放）
        assertThat(rowsOf(itemsView(player, cardId)))
                .extracting(row -> row.get("characterItemId"))
                .as("确认卸下后卡上只剩散放的背包").containsExactly(backpackRow);
    }

    // ==================== 辅助 ====================

    private String adminToken() {
        return createUserAndLogin("it_wt_admin_" + suffix, Roles.ADMIN);
    }

    /** 按登录名取 user_id（造数据用；仓库管理端点要 userId）。 */
    private String userIdOf(String loginName) {
        return jdbc.queryForObject(
                "select user_id from public.t_user where login_name = ?", String.class, loginName);
    }

    private String createPlayerCard(String token, String name) {
        ResponseEntity<Map> resp = post("/api/characters",
                Map.of("characterName", name, "gender", "M", "raceId", fixtureRaceId()), token);
        assertThat(resp.getStatusCode()).as("建玩家卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("characterId").toString();
    }

    private String createNpc(String token, String name) {
        ResponseEntity<Map> resp = post("/api/npc-characters",
                Map.of("characterName", name, "gender", "M", "raceId", fixtureRaceId()), token);
        assertThat(resp.getStatusCode()).as("建 NPC 卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("characterId").toString();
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

    private Map<String, Object> backpackBody(String name, int volume, int capacity) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "BACKPACK");
        body.put("volume", volume);
        body.put("capacity", capacity);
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

    /** 发放物品到玩家仓库（管理员不受组限）。 */
    private void grant(String admin, String playerId, String itemId, Integer quantity) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemId", itemId);
        if (quantity != null) {
            body.put("quantity", quantity);
        }
        ResponseEntity<Map> resp = post("/api/warehouse/" + playerId + "/items", body, admin);
        assertThat(resp.getStatusCode()).as("发放应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private void adjustCapacityOk(String admin, String playerId, int capacity) {
        ResponseEntity<Map> resp = put("/api/warehouse/" + playerId + "/capacity",
                Map.of("capacity", capacity), admin);
        assertThat(resp.getStatusCode()).as("调容量应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private Map<String, Object> warehouseView(String playerToken) {
        ResponseEntity<Map> resp = get("/api/warehouse", playerToken);
        assertThat(resp.getStatusCode()).as("查仓库应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private ResponseEntity<Map> toCharacter(String playerToken, String warehouseItemId,
                                            String cardId, Integer quantity) {
        Map<String, Object> body = new HashMap<>();
        body.put("characterId", cardId);
        if (quantity != null) {
            body.put("quantity", quantity);
        }
        return post("/api/warehouse/items/" + warehouseItemId + "/to-character", body, playerToken);
    }

    private Map<String, Object> toCharacterOk(String playerToken, String warehouseItemId,
                                             String cardId, Integer quantity) {
        ResponseEntity<Map> resp = toCharacter(playerToken, warehouseItemId, cardId, quantity);
        assertThat(resp.getStatusCode()).as("取货应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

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
        assertThat(resp.getStatusCode()).as("加物品应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private Map<String, Object> equipOk(String token, String cardId, String rowId, String slot) {
        ResponseEntity<Map> resp = post("/api/characters/" + cardId + "/items/" + rowId + "/equip",
                Map.of("equipSlot", slot), token);
        assertThat(resp.getStatusCode()).as("装备应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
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

    private Map<String, Object> itemsView(String token, String cardId) {
        ResponseEntity<Map> resp = get("/api/characters/" + cardId + "/items", token);
        assertThat(resp.getStatusCode()).as("查角色物品应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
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
                .orElseThrow(() -> new AssertionError("响应里没有物品 " + itemId + " 的行"));
    }

    private String rowIdOf(String token, String cardId, String itemId) {
        return rowByItemId(itemsView(token, cardId), itemId).get("characterItemId").toString();
    }

    private Map<String, Object> warehouseRowByItemId(Map<String, Object> warehouseView, String itemId) {
        return rowsOf(warehouseView).stream()
                .filter(row -> itemId.equals(row.get("itemId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("仓库响应里没有物品 " + itemId + " 的行"));
    }

    private String warehouseItemIdOf(Map<String, Object> warehouseRow) {
        return warehouseRow.get("warehouseItemId").toString();
    }

    private String characterItemIdOf(Map<String, Object> addedRow) {
        return addedRow.get("characterItemId").toString();
    }

    private int heldRowCount(String cardId, String itemId) {
        return jdbc.queryForObject(
                "select count(*) from public.t_character_item "
                        + "where character_id = ? and item_id = ? and status = 'HELD'",
                Integer.class, cardId, itemId);
    }

    private String characterItemStatus(String characterItemId) {
        return jdbc.queryForObject(
                "select status from public.t_character_item where character_item_id = ?",
                String.class, characterItemId);
    }

    private String characterItemSlot(String characterItemId) {
        return jdbc.queryForObject(
                "select equip_slot from public.t_character_item where character_item_id = ?",
                String.class, characterItemId);
    }

    /** 仓库里该物品 HELD 行的数量合计（可堆叠合并后只有一行）。 */
    private int warehouseHeldQuantity(String itemId) {
        return jdbc.queryForObject(
                "select coalesce(sum(quantity), 0) from public.t_warehouse_item "
                        + "where item_id = ? and status = 'HELD'",
                Integer.class, itemId);
    }

    private String warehouseItemStatus(String warehouseItemId) {
        return jdbc.queryForObject(
                "select status from public.t_warehouse_item where warehouse_item_id = ?",
                String.class, warehouseItemId);
    }

    /**
     * 回仓「数量 / 体积两边对齐」的独立口径（§31.2：已占体积 = `Σ(T_ITEM.volume × quantity)`，只算 HELD）：
     *
     * 1. **直查库**算出的 `Σ(volume × quantity)` 必须等于 `expected`；
     * 2. 接口 `GET /api/warehouse` 的 `usedVolume` 也必须等于同一个值。
     *
     * 为什么直查库而不复用接口 items 求和：接口的两个字段若同源同错，求和断言会一起绿；
     * 用 SQL 独立算一遍才是否证性的（失败信息直接指出「库算 X / 接口 Y / 期望 Z」）。
     */
    private void assertUsedVolume(String playerToken, String playerId, long expected) {
        Long dbSum = jdbc.queryForObject(
                "select coalesce(sum(i.volume * wi.quantity), 0) "
                        + "from public.t_warehouse_item wi "
                        + "join public.t_warehouse w on w.warehouse_id = wi.warehouse_id "
                        + "join public.t_item i on i.item_id = wi.item_id "
                        + "where w.user_id = ? and wi.status = 'HELD'",
                Long.class, playerId);
        long dbValue = dbSum == null ? 0L : dbSum;
        Number usedVolume = (Number) warehouseView(playerToken).get("usedVolume");
        assertThat(dbValue)
                .as("直查库的 HELD 行 Σ(volume×quantity) 应为 %s（数量 / 体积两边对齐）", expected)
                .isEqualTo(expected);
        assertThat(usedVolume.longValue())
                .as("接口 usedVolume 应等于 HELD 行 Σ(volume×quantity)=%s", expected)
                .isEqualTo(expected);
    }

    /** 卡上「持有中」的行里**不再包含**某物品（回仓后卡上不该还有它）。 */
    private void assertCardHasNoHeldItem(String characterId, String itemId) {
        List<String> heldItemIds = jdbc.queryForList(
                "select item_id from public.t_character_item where character_id = ? and status = 'HELD'",
                String.class, characterId);
        assertThat(heldItemIds)
                .as("回仓后卡上不应再有该物品的 HELD 行：%s", itemId)
                .doesNotContain(itemId);
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("错误状态码：%s", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码：%s", resp.getBody()).isEqualTo(code.code());
    }
}
