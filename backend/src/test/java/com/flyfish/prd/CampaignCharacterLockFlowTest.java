package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * **战役中的角色卡：战役外不得调整**（批次 99 第二部分 / D122 / 契约 §91.9）。
 *
 * <p>用户口径（逐字）：「玩家角色卡处于战役中时，不允许在战役外的管理界面进行物品、装备、技能、天赋、
 * 属性、立绘的调整。」判据分五组：
 * <ol>
 *   <li>卡在未结束战役里 ACTIVE → 战役外的管理写全部 `40960`（HTTP 409）；</li>
 *   <li>同一个写带**匹配的** `campaignId` → 放行（战役内的入口）；带**别人的 / 别的战役的** id → 仍 `40960`；</li>
 *   <li>立绘与角色介绍：战役外改 → `40960`；同值（空串与 `null`）视为没改动、放行；</li>
 *   <li>批次 105：玩家卡的角色名 / 性别 / 种族**永久不可改** → `400/40000`（与战役无关）；</li>
 *   <li>战役结束（`COMPLETED`）→ 解锁；视图字段 `campaignLocked` 同步翻转；</li>
 *   <li>店家 / 管理员不受限（维护战役里的 NPC 卡），NPC 卡视图的 `campaignLocked` 恒 `false`。</li>
 * </ol>
 *
 * <p>仓库「取货到卡」不是卡级路径，但也是**往卡上加物品**，单独覆盖：不带上下文 `40960`、
 * 带匹配上下文 200（判序在扣仓库之前，被拒时仓库一行都没动）。
 */
class CampaignCharacterLockFlowTest extends AbstractApiTest {

    /** 一个「店家 + 已上架剧本 + 未结束战役 + 玩家卡 ACTIVE」的世界。 */
    private record World(String shopToken, String shopId, String playerToken, String playerId,
                         String campaignId, String characterId) {
    }

    // ==================== 1. 战役外的管理写全部 40960 ====================

    @Test
    void everyManagementWriteOutsideCampaignIsRejected() {
        World world = newWorld("block");

        // 物品 / 装备（4 条）——行 id 不存在无所谓：闸门在服务层之前
        assertLocked(post("/api/characters/" + world.characterId() + "/items",
                Map.of("itemId", "it_x_" + suffix, "quantity", 1), world.playerToken()));
        assertLocked(post("/api/characters/" + world.characterId() + "/items/it_x_" + suffix + "/equip",
                Map.of("equipSlot", "LEFT_HAND"), world.playerToken()));
        assertLocked(post("/api/characters/" + world.characterId() + "/items/it_x_" + suffix + "/unequip",
                null, world.playerToken()));
        assertLocked(post("/api/characters/" + world.characterId() + "/items/it_x_" + suffix + "/remove",
                null, world.playerToken()));

        // 技能 / 天赋（4 条；契约 §94 起「装配 / 拆下」合并成「授予 / 解除授予」）
        assertLocked(post("/api/characters/" + world.characterId() + "/skills",
                Map.of("skillId", "sk_x_" + suffix), world.playerToken()));
        assertLocked(post("/api/characters/" + world.characterId() + "/skills/cs_x_" + suffix + "/revoke",
                null, world.playerToken()));
        assertLocked(post("/api/characters/" + world.characterId() + "/talents",
                Map.of("talentId", "ta_x_" + suffix), world.playerToken()));
        assertLocked(post("/api/characters/" + world.characterId() + "/talents/ct_x_" + suffix + "/revoke",
                null, world.playerToken()));

        // 刷新同步也会改天赋 / 技能行
        assertLocked(post("/api/characters/" + world.characterId() + "/abilities/refresh",
                null, world.playerToken()));

        // 读口不受影响（锁定只拦写）
        assertThat(get("/api/characters/" + world.characterId() + "/items", world.playerToken())
                .getStatusCode()).as("读物品不受锁定影响").isEqualTo(HttpStatus.OK);
        assertThat(get("/api/characters/" + world.characterId() + "/abilities", world.playerToken())
                .getStatusCode()).as("读能力不受锁定影响").isEqualTo(HttpStatus.OK);
    }

    /**
     * 使用 / 施放**不锁**：它们是「使用」不是「调整」，战役内的正确路径是战役动作
     * `ITEM_USE` / `SKILL_CAST`（D122 第一部分）。这里用不存在的行做负控——断言的是
     * **不是 `40960`**，而不是「成功」。
     */
    @Test
    void useAndCastAreNotTreatedAsManagement() {
        World world = newWorld("usecast");

        ResponseEntity<Map> use = post("/api/characters/" + world.characterId()
                + "/items/it_missing_" + suffix + "/use", null, world.playerToken());
        ResponseEntity<Map> cast = post("/api/characters/" + world.characterId()
                + "/skills/cs_missing_" + suffix + "/cast", null, world.playerToken());

        assertThat(use.getBody()).as("物品使用不该被战役锁拦住").isNotNull();
        assertThat(use.getBody().get("code")).as("用不存在的行 → 物品侧业务码，不是 40960")
                .isNotEqualTo(ErrorCode.CHARACTER_IN_CAMPAIGN_LOCKED.code());
        assertThat(cast.getBody()).as("技能施放不该被战役锁拦住").isNotNull();
        assertThat(cast.getBody().get("code")).as("用不存在的行 → 能力侧业务码，不是 40960")
                .isNotEqualTo(ErrorCode.CHARACTER_IN_CAMPAIGN_LOCKED.code());
    }

    // ==================== 2. 带匹配的战役上下文 → 放行 ====================

    @Test
    void matchingCampaignContextAllowsTheWrite() {
        World world = newWorld("ctx");
        // 刷新同步是最轻的正向写：不需要先造行
        ResponseEntity<Map> refresh = post("/api/characters/" + world.characterId()
                        + "/abilities/refresh?campaignId=" + world.campaignId(), null, world.playerToken());
        assertThat(refresh.getStatusCode()).as("带本战役上下文的刷新应放行：%s", refresh.getBody())
                .isEqualTo(HttpStatus.OK);
    }

    @Test
    void foreignOrUnknownCampaignContextIsStillRejected() {
        World world = newWorld("ctxbad");
        World other = newWorld("ctxother");

        // 别人的战役 id：这张卡并不在那个战役里 → 上下文不成立
        assertLocked(post("/api/characters/" + world.characterId()
                        + "/abilities/refresh?campaignId=" + other.campaignId(), null, world.playerToken()));
        // 不存在的战役 id
        assertLocked(post("/api/characters/" + world.characterId()
                        + "/abilities/refresh?campaignId=it_no_such_campaign_" + suffix, null,
                world.playerToken()));
    }

    // ==================== 3. 立绘锁定 / 其它身份字段可改 ====================

    @Test
    void portraitChangeIsLockedButOtherIdentityFieldsStayEditable() {
        World world = newWorld("portrait");
        // 先给卡一个**自定义立绘**（此时还没进战役，允许）
        String card = newPlayerCard(world.playerToken(), "有立绘的卡");
        String customPortrait = "/assets/portraits/custom-" + suffix + ".png";
        assertThat(put("/api/characters/" + card, Map.of("portraitUrl", customPortrait),
                world.playerToken()).getStatusCode()).as("进战役前改立绘应放行").isEqualTo(HttpStatus.OK);
        // 再把它放进未结束战役 → 立绘从此锁住。同一战役只能有一张在用卡：先把原来那张停用，
        // 否则新卡会被服务端降级成「已停用」（那样它就不在 ACTIVE 里，锁不上）。
        String oldRow = campaignCharacterIdOf(world.playerToken(), world.campaignId(), world.characterId());
        post("/api/campaigns/" + world.campaignId() + "/characters/" + oldRow + "/deactivate",
                null, world.playerToken());
        assertThat(post("/api/campaigns/" + world.campaignId() + "/characters",
                Map.of("characterId", card), world.shopToken()).getStatusCode())
                .as("带自定义立绘的卡进团应当成功").isEqualTo(HttpStatus.OK);
        assertThat(dataList(get("/api/campaigns/" + world.campaignId() + "/characters/mine",
                world.playerToken()))
                .stream().anyMatch(row -> card.equals(row.get("characterId"))
                        && "ACTIVE".equals(row.get("status"))))
                .as("这张卡应当是在用（否则锁定无从谈起）").isTrue();

        // 换成另一张自定义立绘 → 40960
        assertLocked(put("/api/characters/" + card,
                Map.of("portraitUrl", "/assets/portraits/locked-" + suffix + ".png"), world.playerToken()));
        // 清空自定义立绘（空串）也是一次改动 → 40960
        assertLocked(put("/api/characters/" + card, Map.of("portraitUrl", ""), world.playerToken()));
        // 传与库里**相同**的自定义值 = 没变化 → 放行（不能把同义请求当改动拒掉）
        assertThat(put("/api/characters/" + card, Map.of("portraitUrl", customPortrait), world.playerToken())
                .getStatusCode()).as("立绘没有真变化时不该被拦").isEqualTo(HttpStatus.OK);

        // 批次 105：**角色介绍**也进战役锁——战役外改背景 → 40960；同值放行
        jdbc.update("update public.t_character set background = ? where character_id = ?",
                "战役中的介绍", card);
        assertThat(put("/api/characters/" + card,
                Map.of("background", "战役中的介绍"), world.playerToken()).getStatusCode())
                .as("角色介绍没有真变化时不该被拦").isEqualTo(HttpStatus.OK);
        assertLocked(put("/api/characters/" + card,
                Map.of("background", "战役中改背景"), world.playerToken()));

        // 批次 105：角色名 / 性别 / 种族**永久不可改**（与战役锁无关）→ 400 / 40000
        ResponseEntity<Map> renamed = put("/api/characters/" + card,
                Map.of("characterName", "战役中改名-" + suffix), world.playerToken());
        assertThat(renamed.getStatusCode()).as("玩家卡角色名不可修改：%s", renamed.getBody())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(renamed.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
        assertThat(String.valueOf(renamed.getBody().get("message"))).contains("角色名不可修改");
        assertThat(jdbc.queryForObject(
                "select character_name from public.t_character where character_id = ?",
                String.class, card)).as("名字没被偷偷改掉").isEqualTo("有立绘的卡_" + suffix);
    }

    // ==================== 4. 战役结束 → 解锁；视图字段翻转 ====================

    @Test
    void finishingTheCampaignUnlocksTheCard() {
        World world = newWorld("finish");

        assertThat(data(get("/api/characters/" + world.characterId(), world.playerToken()))
                .get("campaignLocked")).as("ACTIVE 在未结束战役里 → campaignLocked = true")
                .isEqualTo(true);
        assertLocked(post("/api/characters/" + world.characterId()
                + "/abilities/refresh", null, world.playerToken()));

        assertThat(post("/api/campaigns/" + world.campaignId() + "/finish", null, world.shopToken())
                .getStatusCode()).as("结束战役应当成功").isEqualTo(HttpStatus.OK);

        assertThat(data(get("/api/characters/" + world.characterId(), world.playerToken()))
                .get("campaignLocked")).as("战役结束后 campaignLocked = false")
                .isEqualTo(false);
        assertThat(post("/api/characters/" + world.characterId()
                        + "/abilities/refresh", null, world.playerToken()).getStatusCode())
                .as("战役结束后战役外可以调整").isEqualTo(HttpStatus.OK);
        assertThat(put("/api/characters/" + world.characterId(),
                Map.of("portraitUrl", "/assets/portraits/unlocked-" + suffix + ".png"), world.playerToken())
                .getStatusCode()).as("战役结束后立绘可以改").isEqualTo(HttpStatus.OK);
    }

    /** 卡在**已结束**战役里不锁（`COMPLETED` / `CANCELLED` 都不算「未结束」）。 */
    @Test
    void terminalCampaignDoesNotLockTheCard() {
        World world = newWorld("terminal");
        post("/api/campaigns/" + world.campaignId() + "/finish", null, world.shopToken());

        assertThat(data(get("/api/characters/" + world.characterId(), world.playerToken()))
                .get("campaignLocked")).isEqualTo(false);
    }

    /** 不在任何战役里的玩家卡照常：`campaignLocked = false`、管理写不是 40960。 */
    @Test
    void cardOutsideAnyCampaignIsNotLocked() {
        World world = newWorld("free");
        String freeCard = newPlayerCard(world.playerToken(), "没进战役的卡");

        assertThat(data(get("/api/characters/" + freeCard, world.playerToken()))
                .get("campaignLocked")).isEqualTo(false);
        ResponseEntity<Map> refresh = post("/api/characters/" + freeCard + "/abilities/refresh",
                null, world.playerToken());
        assertThat(refresh.getStatusCode()).as("不在战役里 → 放行：%s", refresh.getBody())
                .isEqualTo(HttpStatus.OK);
    }

    // ==================== 5. 仓库取货到卡 ====================

    @Test
    void warehouseTakeOutIsForbiddenWhileCardIsInCampaign() {
        World world = newWorld("warehouse");
        String backpackId = createBackpack(world.shopToken(), "锁定背包-" + suffix);
        grantToWarehouse(world.shopToken(), world.playerId(), backpackId);

        String warehouseItemId = warehouseItemIdOf(world.playerToken(), backpackId);
        Map<String, Object> takeBody = Map.of("characterId", world.characterId(), "quantity", 1);

        // ① 不带战役上下文 → 40962（不是 40960：40960 说的是「请进战役里改」）
        int before = warehouseQuantity(world.playerToken(), backpackId);
        ResponseEntity<Map> noContext = post("/api/warehouse/items/" + warehouseItemId
                + "/to-character", takeBody, world.playerToken());
        assertThat(noContext.getBody().get("code")).as("战役中取货 → 40962：%s", noContext.getBody())
                .isEqualTo(ErrorCode.CAMPAIGN_WAREHOUSE_TAKEOUT_FORBIDDEN.code());

        // ② 带匹配的战役上下文 → **仍然 40962**（旧口径的放行分支已在批次 123 废止）
        ResponseEntity<Map> withContext = post("/api/warehouse/items/" + warehouseItemId
                + "/to-character?campaignId=" + world.campaignId(), takeBody, world.playerToken());
        assertThat(withContext.getBody().get("code"))
                .as("带上战役上下文也不能取货：%s", withContext.getBody())
                .isEqualTo(ErrorCode.CAMPAIGN_WAREHOUSE_TAKEOUT_FORBIDDEN.code());
        assertThat(warehouseQuantity(world.playerToken(), backpackId))
                .as("被拒的取货不得扣仓库").isEqualTo(before);

        // ③ 拿到一件「手上已有」的背包：先停用战役角色行 → 取货 → 再启用（真实可达状态）
        String characterItemId = takeOutWhileDeactivated(world, warehouseItemId, backpackId);
        assertThat(post("/api/characters/" + world.characterId() + "/items/" + characterItemId
                        + "/equip?campaignId=" + world.campaignId(),
                Map.of("equipSlot", "BACKPACK"), world.playerToken()).getStatusCode())
                .as("战役内装备应放行").isEqualTo(HttpStatus.OK);

        // ④ 战役中**不许卸下背包**（批次 123；替代路径是换装，见 §95.2）
        ResponseEntity<Map> detach = post("/api/characters/" + world.characterId() + "/items/"
                + characterItemId + "/unequip?campaignId=" + world.campaignId(),
                Map.of("confirm", true), world.playerToken());
        assertThat(detach.getBody().get("code")).as("战役中卸下背包 → 40963：%s", detach.getBody())
                .isEqualTo(ErrorCode.CAMPAIGN_BACKPACK_DETACH_FORBIDDEN.code());

        // ⑤ 非背包物品不受这条影响：用「不存在行」做负控，断言不是 40963
        ResponseEntity<Map> notBackpack = post("/api/characters/" + world.characterId()
                + "/items/ci_missing_" + suffix + "/unequip?campaignId=" + world.campaignId(),
                null, world.playerToken());
        assertThat(notBackpack.getBody().get("code"))
                .as("非背包物品不该命中 40963：%s", notBackpack.getBody())
                .isNotEqualTo(ErrorCode.CAMPAIGN_BACKPACK_DETACH_FORBIDDEN.code());
    }

    /**
     * 战役中的卡要拿到一件「手上已有」的背包：取货已被禁，所以先**停用战役角色行**（卡不再
     * 「在战役中 ACTIVE」→ 取货解锁）→ 取货 → 再启用。这样造的是**真实可达状态**，
     * 不是绕过规则直接写库。
     */
    private String takeOutWhileDeactivated(World world, String warehouseItemId, String itemId) {
        String campaignCharacterId = campaignCharacterIdOf(
                world.playerToken(), world.campaignId(), world.characterId());
        // 停用 / 启用都只能由**卡主本人**做（§18.3 R9：店家对自己的玩家卡也一样拒 40302）
        assertThat(post("/api/campaigns/" + world.campaignId() + "/characters/" + campaignCharacterId
                + "/deactivate", null, world.playerToken()).getStatusCode())
                .as("停用战役角色行应成功").isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> taken = post("/api/warehouse/items/" + warehouseItemId + "/to-character",
                Map.of("characterId", world.characterId(), "quantity", 1), world.playerToken());
        assertThat(taken.getStatusCode()).as("退役期间的取货应放行：%s", taken.getBody())
                .isEqualTo(HttpStatus.OK);

        assertThat(post("/api/campaigns/" + world.campaignId() + "/characters/" + campaignCharacterId
                + "/activate", null, world.playerToken()).getStatusCode())
                .as("重新启用战役角色行应成功").isEqualTo(HttpStatus.OK);
        return characterItemIdOf(taken, itemId);
    }

    /** 取货响应（`CharacterItemsView`）里这件物品的持有行 id。 */
    @SuppressWarnings("unchecked")
    private String characterItemIdOf(ResponseEntity<Map> takenView, String itemId) {
        Object rows = data(takenView).get("items");
        assertThat(rows).as("取货响应应带 items 数组").isInstanceOf(List.class);
        return ((List<Map<String, Object>>) rows).stream()
                .filter(row -> itemId.equals(row.get("itemId")))
                .findFirst().orElseThrow(() -> new AssertionError("取货响应里应有刚取的物品 " + itemId))
                .get("characterItemId").toString();
    }

    // ==================== 6. 店家 / 管理员不受限；NPC 卡恒不锁 ====================

    @Test
    void shopStillManagesNpcCardsInsideCampaign() {
        World world = newWorld("shop");
        String talentId = createTalent(world.shopToken(), "店家战役内天赋-" + suffix);
        String npcId = newNpcCard(world.shopToken(), "战役内NPC");
        assertThat(post("/api/campaigns/" + world.campaignId() + "/characters",
                Map.of("characterId", npcId), world.shopToken()).getStatusCode())
                .as("NPC 卡进团应当成功").isEqualTo(HttpStatus.OK);

        assertThat(data(get("/api/npc-characters/" + npcId, world.shopToken())).get("campaignLocked"))
                .as("NPC 卡视图恒 campaignLocked = false").isEqualTo(false);

        // 不带战役上下文：店家不受限（与玩家卡同一路径的反证）
        ResponseEntity<Map> granted = post("/api/characters/" + npcId + "/talents",
                Map.of("talentId", talentId), world.shopToken());
        assertThat(granted.getStatusCode()).as("店家在战役外管理 NPC 卡应放行：%s", granted.getBody())
                .isEqualTo(HttpStatus.OK);
    }

    // ==================== 夹具 ====================

    private World newWorld(String label) {
        String shopToken = createShopAndLogin("it_lock_shop_" + label + "_" + suffix);
        String shopId = userIdOf(shopToken);
        String scenarioId = shelveNewScenario(shopToken, "锁定剧本" + label);
        String campaignId = data(post("/api/campaigns",
                Map.of("campaignName", "锁定团" + label + "_" + suffix, "scenarioId", scenarioId),
                shopToken)).get("campaignId").toString();
        String playerToken = createUserAndLogin("it_lock_ply_" + label + "_" + suffix,
                com.flyfish.prd.security.Roles.PLAYER);
        String playerId = userIdOf(playerToken);
        assertThat(post("/api/campaigns/" + campaignId + "/members",
                Map.of("userId", playerId), shopToken).getStatusCode())
                .as("拉玩家进战役应当成功").isEqualTo(HttpStatus.OK);
        String characterId = newPlayerCard(playerToken, "锁定卡" + label);
        // 用户 2026-12-19：玩家不能自助放卡，由店家拉卡进战役
        ResponseEntity<Map> joined = post("/api/campaigns/" + campaignId + "/characters",
                Map.of("characterId", characterId), shopToken);
        assertThat(joined.getStatusCode()).as("店家拉玩家卡进团应当成功：%s", joined.getBody())
                .isEqualTo(HttpStatus.OK);
        return new World(shopToken, shopId, playerToken, playerId, campaignId, characterId);
    }

    private String shelveNewScenario(String token, String name) {
        String scenarioId = data(post("/api/scenarios",
                Map.of("scenarioName", name + "_" + suffix, "scenarioSummary", "自动化测试创建"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                Map.of("bookshelfName", "锁定书架_" + suffix), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", Map.of("scenarioId", scenarioId), token);
        return scenarioId;
    }

    private String newPlayerCard(String token, String name) {
        String characterId = data(post("/api/characters",
                Map.of("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token)).get("characterId").toString();
        post("/api/characters/" + characterId + "/enable", null, token);
        return characterId;
    }

    private String newNpcCard(String token, String name) {
        String characterId = data(post("/api/npc-characters",
                Map.of("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token)).get("characterId").toString();
        post("/api/npc-characters/" + characterId + "/enable", null, token);
        return characterId;
    }

    private String createTalent(String token, String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("talentName", name);
        body.put("talentType", "GENERAL");
        body.put("talentLevel", 1);
        return data(post("/api/talents", body, token)).get("talentId").toString();
    }

    private String createBackpack(String token, String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "BACKPACK");
        body.put("volume", 1);
        body.put("capacity", 20);
        return data(post("/api/items", body, token)).get("itemId").toString();
    }

    private void grantToWarehouse(String shopToken, String playerId, String itemId) {
        ResponseEntity<Map> resp = post("/api/warehouse/" + playerId + "/items",
                Map.of("itemId", itemId, "quantity", 1), shopToken);
        assertThat(resp.getStatusCode()).as("店家发到玩家仓库应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
    }

    private String warehouseItemIdOf(String playerToken, String itemId) {
        List<Map<String, Object>> rows = warehouseRows(playerToken);
        return rows.stream().filter(row -> itemId.equals(row.get("itemId")))
                .findFirst().orElseThrow(() -> new AssertionError("仓库里应有刚发的物品 " + itemId))
                .get("warehouseItemId").toString();
    }

    private int warehouseQuantity(String playerToken, String itemId) {
        List<Map<String, Object>> rows = warehouseRows(playerToken);
        return rows.stream().filter(row -> itemId.equals(row.get("itemId")))
                .map(row -> ((Number) row.get("quantity")).intValue())
                .findFirst().orElse(0);
    }

    /** 本人仓库的明细行（`GET /api/warehouse` 返回的是 `{warehouseId,...,items:[]}`，不是数组）。 */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> warehouseRows(String playerToken) {
        Object rows = data(get("/api/warehouse", playerToken)).get("items");
        assertThat(rows).as("仓库响应应带 items 数组").isInstanceOf(List.class);
        return (List<Map<String, Object>>) rows;
    }

    /** 我在本战役里某张卡的角色卡行 id（`/characters/mine` 的行）。 */
    private String campaignCharacterIdOf(String playerToken, String campaignId, String characterId) {
        return dataList(get("/api/campaigns/" + campaignId + "/characters/mine", playerToken)).stream()
                .filter(row -> characterId.equals(row.get("characterId")))
                .findFirst().orElseThrow(() -> new AssertionError("战役里应有这张卡 " + characterId))
                .get("campaignCharacterId").toString();
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    /** 断言「被战役锁拒绝」：HTTP 409 + 业务码 `40960`。 */
    private void assertLocked(ResponseEntity<Map> resp) {
        assertThat(resp.getStatusCode()).as("应被战役锁拒绝（body=%s）", resp.getBody())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
        assertThat(resp.getBody().get("code")).as("业务码（body=%s）", resp.getBody())
                .isEqualTo(ErrorCode.CHARACTER_IN_CAMPAIGN_LOCKED.code());
    }
}
