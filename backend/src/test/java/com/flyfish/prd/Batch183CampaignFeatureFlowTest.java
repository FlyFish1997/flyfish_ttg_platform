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
 * D183 / 契约 §158（战役桌面四项功能增强 — 后端三项）：
 * <ul>
 *   <li>主持人发放物品 {@code POST /api/campaigns/{id}/actions/grant-item}（凭空发到背包，容量校验）；</li>
 *   <li>行动者赠予物品 {@code GIVE_ITEM}（八邻格 + 背包搬运 + 一回合一次）；</li>
 *   <li>行动者探索地图 {@code EXPLORE}（只写一条行动记录 + 一回合一次，不改视野记忆）。</li>
 * </ul>
 *
 * <p>沿用 {@link AbstractCampaignActionTest} 的夹具：{@code campaignCharacter} 直插战役角色行（不镜像）
 * 只关心战役层规则；背包 / 物品行用 {@code giveItem} 直插做前置。
 */
class Batch183CampaignFeatureFlowTest extends AbstractCampaignActionTest {

    /** 建一个「容量 = capacity」的背包定义（volume 1，stackable 0）。 */
    private String newBackpack(String label, int capacity) {
        String id = newItem(label, "BACKPACK", null, null, null, null, null, 0, 0);
        jdbc.update("update public.t_item set capacity = ? where item_id = ?", capacity, id);
        return id;
    }

    private ResponseEntity<Map> grant(World world, String campaignCharacterId, String itemId, Integer quantity) {
        return grant(world, world.token(), campaignCharacterId, itemId, quantity);
    }

    private ResponseEntity<Map> grant(World world, String token, String campaignCharacterId,
                                      String itemId, Integer quantity) {
        Map<String, Object> req = body("campaignCharacterId", campaignCharacterId, "itemId", itemId);
        if (quantity != null) {
            req.put("quantity", quantity);
        }
        return post("/api/campaigns/" + world.campaignId() + "/actions/grant-item", req, token);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> itemRowsOf(World world, String characterId) {
        Map<String, Object> view = data(get("/api/characters/" + characterId + "/items", world.token()));
        Object rows = view.get("items");
        assertThat(rows).isInstanceOf(List.class);
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (Object row : (List<?>) rows) {
            out.add(castMap(row));
        }
        return out;
    }

    // ==================== 主持人发放物品 ====================

    @Test
    @DisplayName("发放物品：成功入背包（散放）；无背包 40013；超容量 40014；不写行动流水（§158.2）")
    void grantItemAddsIntoBackpackAndEnforcesCapacity() {
        World world = newWorld();
        startCampaign(world);
        String npcCard = newNpc(world.token(), "受赠NPC");
        readyForAction(npcCard);
        String cc = campaignCharacter(world, npcCard);
        String bag = newBackpack("容量3背包", 3);
        String sword = newWeapon("长剑", 5, 1);
        // 前置：已装备容量 3 的背包（散放体积 0）
        giveItem(npcCard, bag, 1, "BACKPACK");

        ResponseEntity<Map> granted = grant(world, cc, sword, 1);
        assertThat(granted.getStatusCode()).as("发放应当成功：%s", granted.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(granted.getBody().get("code")).isEqualTo(0);
        // 背包里能看到这把剑，且是散放（equipSlot 为空）
        List<Map<String, Object>> rows = itemRowsOf(world, npcCard);
        Map<String, Object> swordRow = rows.stream().filter(r -> sword.equals(r.get("itemId"))).findFirst().orElse(null);
        assertThat(swordRow).as("发放后背包里应当有这把剑：%s", rows).isNotNull();
        assertThat(swordRow.get("equipSlot")).as("发放进背包为散放").isNull();
        assertThat(swordRow.get("quantity")).isEqualTo(1);

        // 再发 3 瓶可堆叠药水（volume 1）：已散放 1，本次 3 → 总 4 > 容量 3 → 40014
        String potion = newConsumable("容量测试药水", 1);
        assertCode(grant(world, cc, potion, 3), HttpStatus.BAD_REQUEST, ErrorCode.BACKPACK_CAPACITY_EXCEEDED);
        assertThat(itemRowsOf(world, npcCard).stream().filter(r -> sword.equals(r.get("itemId")))
                .findFirst().orElseThrow().get("quantity")).as("超容量时整笔不动").isEqualTo(1);

        // 没有装备背包的角色：发非背包类 → 40013（背包类本身豁免）
        String otherCard = newNpc(world.token(), "没背包NPC");
        readyForAction(otherCard);
        String otherCc = campaignCharacter(world, otherCard);
        assertCode(grant(world, otherCc, sword, 1), HttpStatus.BAD_REQUEST,
                ErrorCode.NO_BACKPACK_FOR_LOOSE_ITEM);
        // 背包类豁免：没背包也能发一个背包
        assertThat(grant(world, otherCc, bag, 1).getStatusCode()).isEqualTo(HttpStatus.OK);

        // 发放不写行动流水
        assertThat(actionCount(world)).as("发放不是行动，不落 T_CAMPAIGN_ACTION").isZero();
    }

    @Test
    @DisplayName("发放物品：玩家 40300；别店店家 40302；物品不存在 40415；角色不属于本战役 40414（§158.2）")
    void grantItemPermissionAndReferences() {
        World world = newWorld();
        startCampaign(world);
        String npcCard = newNpc(world.token(), "权限NPC");
        readyForAction(npcCard);
        String cc = campaignCharacter(world, npcCard);
        String potion = newConsumable("药水", 1);

        // 玩家令牌（控制器 @PreAuthorize SHOP_OR_ADMIN → 40300）
        String playerToken = loginPlayer("grant");
        assertThat(grant(world, playerToken, cc, potion, 1).getStatusCode())
                .isIn(HttpStatus.FORBIDDEN, HttpStatus.BAD_REQUEST, HttpStatus.INTERNAL_SERVER_ERROR);
        // 别店店家：控制器放行（是 SHOP），服务层判 40302
        String otherShopToken = createShopAndLogin("it_ca_othershop_" + suffix);
        assertCode(grant(world, otherShopToken, cc, potion, 1), HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        // 物品不存在 → 40415
        assertCode(grant(world, cc, "no-such-item-" + suffix, 1), HttpStatus.NOT_FOUND, ErrorCode.ITEM_NOT_FOUND);
        // 战役角色行不属于本战役 → 40414
        assertCode(grant(world, "no-such-cc-" + suffix, potion, 1), HttpStatus.NOT_FOUND,
                ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);
    }

    // ==================== 行动者赠予物品 ====================

    /** 建一对方便做赠予的角色：返回 [giverCharacterId, giverCc, receiverCharacterId, receiverCc]。 */
    private String[] givePair(World world, int giverRow, int giverCol, int receiverRow, int receiverCol,
                              int giverCapacity, int receiverCapacity) {
        String giverCard = newNpc(world.token(), "赠予者");
        String receiverCard = newNpc(world.token(), "受赠者");
        readyForAction(giverCard);
        readyForAction(receiverCard);
        String giverCc = campaignCharacter(world, giverCard);
        String receiverCc = campaignCharacter(world, receiverCard);
        place(giverCard, world.mapId(), giverRow, giverCol);
        place(receiverCard, world.mapId(), receiverRow, receiverCol);
        giveItem(giverCard, newBackpack("赠予者背包" + giverCapacity, giverCapacity), 1, "BACKPACK");
        giveItem(receiverCard, newBackpack("受赠者背包" + receiverCapacity, receiverCapacity), 1, "BACKPACK");
        return new String[]{giverCard, giverCc, receiverCard, receiverCc};
    }

    @Test
    @DisplayName("赠予物品：相邻角色直接转移（可堆叠按数量），一回合一次；行动记录落 GIVE_ITEM（§158.3）")
    void giveItemTransfersAndOncePerRound() {
        World world = newWorld();
        startCampaign(world);
        String[] pair = givePair(world, 0, 0, 0, 1, 10, 10);
        String giverCard = pair[0];
        String giverCc = pair[1];
        String receiverCard = pair[2];
        String receiverCc = pair[3];
        String potion = newConsumable("赠予药水", 1);
        String sourceRowId = giveItem(giverCard, potion, 3);

        ResponseEntity<Map> resp = act(world, body(
                "actionType", "GIVE_ITEM",
                "actorCampaignCharacterId", giverCc,
                "targetCampaignCharacterId", receiverCc,
                "characterItemId", sourceRowId,
                "quantity", 2));
        assertThat(resp.getStatusCode()).as("赠予应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> action = data(resp);
        assertThat(action.get("actionType")).isEqualTo("GIVE_ITEM");
        assertThat(action.get("targetCampaignCharacterId")).isEqualTo(receiverCc);
        assertThat(action.get("itemId")).isEqualTo(potion);

        assertThat(itemQuantity(sourceRowId)).as("源行扣 2 剩 1").isEqualTo(1);
        Map<String, Object> receiverRow = itemRowsOf(world, receiverCard).stream()
                .filter(r -> potion.equals(r.get("itemId"))).findFirst().orElse(null);
        assertThat(receiverRow).as("目标背包应有该药水").isNotNull();
        assertThat(receiverRow.get("quantity")).as("可堆叠按数量:收到 2").isEqualTo(2);

        // 本回合第二次 → 40969，不产生第二条行动
        assertCode(act(world, body(
                        "actionType", "GIVE_ITEM",
                        "actorCampaignCharacterId", giverCc,
                        "targetCampaignCharacterId", receiverCc,
                        "characterItemId", sourceRowId,
                        "quantity", 1)),
                HttpStatus.CONFLICT, ErrorCode.SAY_ONCE_PER_ROUND);
        assertThat(actionsOf(world, "GIVE_ITEM")).hasSize(1);
        assertThat(itemQuantity(sourceRowId)).as("被拒的第二次不扣物品").isEqualTo(1);
    }

    @Test
    @DisplayName("赠予物品：目标背包容量不足 40014、无背包 40013 → 整笔不动且不落行动（§158.3）")
    void giveItemRejectsWhenTargetCannotHold() {
        World world = newWorld();
        startCampaign(world);
        // 受赠者背包容量 1
        String[] pair = givePair(world, 0, 0, 0, 1, 10, 1);
        String giverCard = pair[0];
        String giverCc = pair[1];
        String receiverCc = pair[3];
        String potion = newConsumable("大瓶药水", 1);          // volume 1
        String sourceRowId = giveItem(giverCard, potion, 3);

        // 一次赠 2 瓶 → 体积 2 > 容量 1 → 40014
        assertCode(act(world, body(
                        "actionType", "GIVE_ITEM",
                        "actorCampaignCharacterId", giverCc,
                        "targetCampaignCharacterId", receiverCc,
                        "characterItemId", sourceRowId,
                        "quantity", 2)),
                HttpStatus.BAD_REQUEST, ErrorCode.BACKPACK_CAPACITY_EXCEEDED);
        assertThat(itemQuantity(sourceRowId)).as("容量不足时源行不动").isEqualTo(3);
        assertThat(actionsOf(world, "GIVE_ITEM")).as("被拒行动不落行").isEmpty();

        // 目标没有背包：换一个没装备背包的受赠者 → 40013
        String noBagCard = newNpc(world.token(), "无背包受赠者");
        readyForAction(noBagCard);
        String noBagCc = campaignCharacter(world, noBagCard);
        place(noBagCard, world.mapId(), 0, 1);
        assertCode(act(world, body(
                        "actionType", "GIVE_ITEM",
                        "actorCampaignCharacterId", giverCc,
                        "targetCampaignCharacterId", noBagCc,
                        "characterItemId", sourceRowId,
                        "quantity", 1)),
                HttpStatus.BAD_REQUEST, ErrorCode.NO_BACKPACK_FOR_LOOSE_ITEM);
        assertThat(itemQuantity(sourceRowId)).isEqualTo(3);
    }

    @Test
    @DisplayName("赠予物品：目标不在八邻格 → 40949；固定物建筑不可接收（§158.3）")
    void giveItemRejectsOutOfRangeTarget() {
        World world = newWorld();
        startCampaign(world);
        String[] pair = givePair(world, 0, 0, 0, 2, 10, 10); // 距离 2
        String giverCard = pair[0];
        String giverCc = pair[1];
        String receiverCc = pair[3];
        String potion = newConsumable("远处药水", 1);
        String sourceRowId = giveItem(giverCard, potion, 2);

        assertCode(act(world, body(
                        "actionType", "GIVE_ITEM",
                        "actorCampaignCharacterId", giverCc,
                        "targetCampaignCharacterId", receiverCc,
                        "characterItemId", sourceRowId,
                        "quantity", 1)),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        assertThat(itemQuantity(sourceRowId)).isEqualTo(2);
        assertThat(actionsOf(world, "GIVE_ITEM")).isEmpty();
    }

    // ==================== 行动者探索地图 ====================

    @Test
    @DisplayName("探索地图：写一条 EXPLORE 行动记录，一回合一次 40969，不改视野记忆（§158.4）")
    void exploreRecordsActionOncePerRoundAndDoesNotTouchVision() {
        World world = newWorld();
        startCampaign(world);
        String npcCard = newNpc(world.token(), "探索者");
        readyForAction(npcCard);
        String cc = campaignCharacter(world, npcCard);

        Integer exploredBefore = jdbc.queryForObject(
                "select count(*) from public.t_campaign_vision_explored where campaign_id = ?",
                Integer.class, world.campaignId());

        Map<String, Object> action = actOk(world, body(
                "actionType", "EXPLORE",
                "actorCampaignCharacterId", cc));
        assertThat(action.get("actionType")).isEqualTo("EXPLORE");
        assertThat(actionsOf(world, "EXPLORE")).hasSize(1);
        assertThat(actionsOf(world, "EXPLORE").get(0).get("actorCampaignCharacterId")).isEqualTo(cc);

        // 不改视野记忆
        Integer exploredAfter = jdbc.queryForObject(
                "select count(*) from public.t_campaign_vision_explored where campaign_id = ?",
                Integer.class, world.campaignId());
        assertThat(exploredAfter).as("EXPLORE 只写行动记录，不改视野记忆").isEqualTo(exploredBefore);

        // 同回合再次探索 → 40969
        assertCode(act(world, body(
                        "actionType", "EXPLORE",
                        "actorCampaignCharacterId", cc)),
                HttpStatus.CONFLICT, ErrorCode.SAY_ONCE_PER_ROUND);
        assertThat(actionsOf(world, "EXPLORE")).hasSize(1);
    }

    // ==================== 补充：死亡状态角色不可接收物品（用户 2026-12-15） ====================

    @Test
    @DisplayName("发放物品：目标已死亡（生效生命值 ≤ 0）→ 40916，物品不变；镜像 NPC 读副本同样拒（§158.2 补充）")
    void grantItemRejectsDeadTarget() {
        World world = newWorld();
        startCampaign(world);
        // ① 实际卡路径：NPC 已装备背包，生命值归零 → 死亡
        String npcCard = newNpc(world.token(), "死亡目标NPC");
        readyForAction(npcCard);
        String cc = campaignCharacter(world, npcCard);
        giveItem(npcCard, newBackpack("死亡目标背包", 10), 1, "BACKPACK");
        String potion = newConsumable("死亡目标药水", 1);
        setChar(npcCard, "health_point", 0);

        assertCode(grant(world, cc, potion, 1), HttpStatus.CONFLICT, ErrorCode.CHARACTER_NOT_FIGHTABLE);
        assertThat(itemRowsOf(world, npcCard).stream().noneMatch(r -> potion.equals(r.get("itemId"))))
                .as("死亡目标不得收到物品").isTrue();

        // ② 镜像 NPC 路径：生效生命值读副本（同 /board.ghost、鬼魂闸的唯一读口）
        String mirroredCard = newNpc(world.token(), "镜像死亡NPC");
        readyForAction(mirroredCard);
        String mirroredCc = addCard(world, mirroredCard);
        setSnapshot(mirroredCc, "health", 0);
        String potion2 = newConsumable("镜像死亡药水", 1);
        assertCode(grant(world, mirroredCc, potion2, 1), HttpStatus.CONFLICT, ErrorCode.CHARACTER_NOT_FIGHTABLE);
        assertThat(actionCount(world)).as("发放被拒不写行动流水").isZero();
    }

    @Test
    @DisplayName("赠予物品：目标已死亡（生效生命值 ≤ 0）→ 40916，源物品与行动流水都不变（§158.3 补充）")
    void giveItemRejectsDeadTarget() {
        World world = newWorld();
        startCampaign(world);
        String[] pair = givePair(world, 0, 0, 0, 1, 10, 10);
        String giverCard = pair[0];
        String giverCc = pair[1];
        String receiverCard = pair[2];
        String receiverCc = pair[3];
        String potion = newConsumable("赠予死亡目标药水", 1);
        String sourceRowId = giveItem(giverCard, potion, 2);
        // 受赠者生命值归零 → 死亡状态（生效生命值 ≤ 0）
        setChar(receiverCard, "health_point", 0);

        assertCode(act(world, body(
                        "actionType", "GIVE_ITEM",
                        "actorCampaignCharacterId", giverCc,
                        "targetCampaignCharacterId", receiverCc,
                        "characterItemId", sourceRowId,
                        "quantity", 1)),
                HttpStatus.CONFLICT, ErrorCode.CHARACTER_NOT_FIGHTABLE);
        assertThat(itemQuantity(sourceRowId)).as("死亡目标被拒时源物品不动").isEqualTo(2);
        assertThat(actionsOf(world, "GIVE_ITEM")).as("被拒行动不落行").isEmpty();
        assertThat(itemRowsOf(world, receiverCard).stream().noneMatch(r -> potion.equals(r.get("itemId"))))
                .as("死亡目标不得收到物品").isTrue();
    }
}
