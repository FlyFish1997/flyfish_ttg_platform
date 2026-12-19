package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 物品（契约 §39.4 / §41.3 / §77 / §91.9 / §123）：被删掉的 {@code ItemUseSkillCastFlowTest} /
 * {@code GhostReviveRulesFlowTest} 中**仍存在**的战役层规则。
 *
 * <p>用法一律走 {@code ITEM_USE} 动作（战斗接口已删）。NPC 用直插战役角色卡（不镜像），
 * 物品行读 / 写在 {@code T_CHARACTER_ITEM} 上，断言能直接读库交叉验证。
 */
class CampaignItemUseFlowTest extends AbstractCampaignActionTest {

    @Test
    @DisplayName("ITEM_USE 治疗：生命 5 + 10 = 15，可堆叠物品 2 → 1（契约 §39.4）")
    void itemUseHealsTargetAndConsumesOne() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "用药者");
        String targetCard = newNpc(world.token(), "受伤者");
        readyForAction(actorCard);
        readyForAction(targetCard);
        setChar(targetCard, "health_point", 5);
        setChar(targetCard, "max_health_point", 20);
        String actorCc = campaignCharacter(world, actorCard);
        String targetCc = campaignCharacter(world, targetCard);
        place(actorCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 1);
        String itemId = newConsumable("治疗药水", 10);
        String characterItemId = giveItem(actorCard, itemId, 2);

        Map<String, Object> action = actOk(world, body(
                "actionType", "ITEM_USE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "characterItemId", characterItemId));

        assertThat(action.get("actionType")).isEqualTo("ITEM_USE");
        assertThat(action.get("itemId")).isEqualTo(itemId);
        assertThat(intOf(action, "healthBefore")).isEqualTo(5);
        assertThat(intOf(action, "healthAfter")).as("5 + 10").isEqualTo(15);
        assertThat(healthOf(targetCard)).as("治疗落库").isEqualTo(15);
        assertThat(itemQuantity(characterItemId)).as("消耗 1 件").isEqualTo(1);
        assertThat(actionCountOfType(world, "ITEM_USE")).isEqualTo(1);
    }

    @Test
    @DisplayName("治疗封顶：生命 18 / 上限 20 + 10 → 20（契约 §39.4 封顶规则）")
    void itemUseHealIsCappedAtMaxHealth() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "封顶用药者");
        String targetCard = newNpc(world.token(), "近满血者");
        readyForAction(actorCard);
        readyForAction(targetCard);
        setChar(targetCard, "health_point", 18);
        setChar(targetCard, "max_health_point", 20);
        String actorCc = campaignCharacter(world, actorCard);
        String targetCc = campaignCharacter(world, targetCard);
        place(actorCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 1);
        String itemId = newConsumable("大治疗药水", 10);
        String characterItemId = giveItem(actorCard, itemId, 1);

        Map<String, Object> action = actOk(world, body(
                "actionType", "ITEM_USE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "characterItemId", characterItemId));

        assertThat(intOf(action, "healthBefore")).isEqualTo(18);
        assertThat(intOf(action, "healthAfter")).as("封顶 20，不是 28").isEqualTo(20);
        assertThat(healthOf(targetCard)).isEqualTo(20);
        assertThat(itemQuantity(characterItemId)).as("满血附近也照常消耗").isEqualTo(0);
    }

    @Test
    @DisplayName("复活：普通物品不给 0 血目标加血；带复活效果的物品回 10 并恢复可战斗（业务规则 §32）")
    void reviveItemRestoresGhostAndNormalItemDoesNot() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "复活施药者");
        String ghostCard = newNpc(world.token(), "鬼魂目标");
        readyForAction(actorCard);
        readyForAction(ghostCard);
        setChar(ghostCard, "health_point", 0);
        setChar(ghostCard, "max_health_point", 20);
        String actorCc = campaignCharacter(world, actorCard);
        String ghostCc = campaignCharacter(world, ghostCard);
        jdbc.update("update public.t_campaign_character set combat_status = ? where campaign_character_id = ?",
                UNFIGHTABLE, ghostCc);
        place(actorCard, world.mapId(), 0, 0);
        place(ghostCard, world.mapId(), 0, 1);

        String normalItemId = newConsumable("普通药水", 10);
        String normalItemRow = giveItem(actorCard, normalItemId, 1);
        Map<String, Object> normal = actOk(world, body(
                "actionType", "ITEM_USE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", ghostCc,
                "characterItemId", normalItemRow));
        assertThat(intOf(normal, "healthAfter")).as("普通物品不能复活：生命仍是 0").isZero();
        assertThat(healthOf(ghostCard)).isZero();
        assertThat(combatStatusOf(ghostCc)).as("仍不可战斗").isEqualTo(UNFIGHTABLE);
        assertThat(itemQuantity(normalItemRow)).as("物品照常消耗").isEqualTo(0);

        String reviveItemId = newReviveConsumable("复活药水", 10);
        String reviveItemRow = giveItem(actorCard, reviveItemId, 1);
        Map<String, Object> revived = actOk(world, body(
                "actionType", "ITEM_USE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", ghostCc,
                "characterItemId", reviveItemRow));
        assertThat(intOf(revived, "healthBefore")).isZero();
        assertThat(intOf(revived, "healthAfter")).as("0 + 10").isEqualTo(10);
        assertThat(healthOf(ghostCard)).isEqualTo(10);
        assertThat(combatStatusOf(ghostCc)).as("生命 > 0 → 本战役恢复可战斗").isEqualTo(FIGHTABLE);
    }

    @Test
    @DisplayName("非消耗品 → 40018，不落行动（契约 §39.4 物品可用性）")
    void nonConsumableItemIsRejectedWith40018() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "乱用药者");
        readyForAction(actorCard);
        String actorCc = campaignCharacter(world, actorCard);
        place(actorCard, world.mapId(), 0, 0);
        String weaponId = newWeapon("不能喝的长剑", 7, 1);
        String weaponRow = giveItem(actorCard, weaponId, 1, "RIGHT_HAND");

        assertCode(act(world, body(
                        "actionType", "ITEM_USE",
                        "actorCampaignCharacterId", actorCc,
                        "characterItemId", weaponRow)),
                HttpStatus.BAD_REQUEST, ErrorCode.ITEM_NOT_USABLE);
        assertThat(actionsOf(world, "ITEM_USE")).as("被拒的使用不落行动").isEmpty();
        assertThat(itemQuantity(weaponRow)).as("被拒不消耗").isEqualTo(1);
    }

    @Test
    @DisplayName("战役中的卡从仓库取货 → 40962，带 campaignId 也一样（契约 §91.9 / §123）")
    void warehouseTakeoutFromCampaignIsRejected() {
        World world = newWorld();
        String playerToken = loginPlayer("wh");
        String playerUserId = userIdOf(playerToken);
        addMember(world, playerUserId);
        String playerCard = newPlayerCard(playerToken, "仓库玩家卡");
        String playerCc = data(post("/api/campaigns/" + world.campaignId() + "/characters",
                Map.of("characterId", playerCard), world.token())).get("campaignCharacterId").toString();
        assertThat(playerCc).isNotBlank();
        startCampaign(world);     // 卡先 ACTIVE 进战役，再把战役推到 ONGOING（取货锁成立）

        // 仓库夹具（仓库读 / 写接口由 WarehouseFlowTest 覆盖；这里只造取货前置）。
        // 注册流程可能已经给玩家建了仓库，所以先按 user_id 取，取不到才插（避免撞 uq_t_warehouse_user_id）。
        String itemId = newConsumable("仓库药水", 5);
        LocalDateTime now = LocalDateTime.now();
        List<String> existingWarehouses = jdbc.queryForList(
                "select warehouse_id from public.t_warehouse where user_id = ?", String.class, playerUserId);
        String warehouseId;
        if (existingWarehouses.isEmpty()) {
            warehouseId = newId("wh");
            jdbc.update("insert into public.t_warehouse (warehouse_id, user_id, capacity, created_at, updated_at)"
                    + " values (?, ?, 100, ?, ?)", warehouseId, playerUserId, now, now);
        } else {
            warehouseId = existingWarehouses.get(0);
        }
        String warehouseItemId = newId("whi");
        jdbc.update("insert into public.t_warehouse_item"
                        + " (warehouse_item_id, warehouse_id, item_id, quantity, status, created_at, updated_at)"
                        + " values (?, ?, ?, 1, 'HELD', ?, ?)", warehouseItemId, warehouseId, itemId, now, now);

        assertCode(post("/api/warehouse/items/" + warehouseItemId + "/to-character"
                        + "?campaignId=" + world.campaignId(),
                body("characterId", playerCard, "quantity", 1), playerToken),
                HttpStatus.CONFLICT, ErrorCode.CAMPAIGN_WAREHOUSE_TAKEOUT_FORBIDDEN);
        assertCode(post("/api/warehouse/items/" + warehouseItemId + "/to-character",
                body("characterId", playerCard, "quantity", 1), playerToken),
                HttpStatus.CONFLICT, ErrorCode.CAMPAIGN_WAREHOUSE_TAKEOUT_FORBIDDEN);
        assertThat(jdbc.queryForObject("select quantity from public.t_warehouse_item"
                + " where warehouse_item_id = ?", Integer.class, warehouseItemId))
                .as("被拒时仓库一行都没动").isEqualTo(1);
    }
}
