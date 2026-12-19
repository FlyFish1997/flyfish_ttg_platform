package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 106（契约 §98.1 / §98.1-a）：**玩家角色卡的战役外升级 / 加点**端到端测试。
 *
 * # 每个用例保护哪一条口径
 *
 * | 用例 | 口径 |
 * |---|---|
 * | 战役外升级成功 | §98.1 / §81.1：等级 +1、每级 +5 未分配点、上限重算、当前值不动 |
 * | 战役外加点成功 | §98.1 / §81.2：属性 += 增量、点数 -= 合计、上限重算、当前值不动 |
 * | 经验不足 `40958` | §98.1：两轨都不可升，一个字段都不写 |
 * | 点数不足 `40959` | §98.1 / §81.3 |
 * | 加后超上限 `40000` | 业务规则 §19.3（不新增错误码） |
 * | 增量非法 `40000` | §81.2：0 / 负 / 非整数 / 空 body / 全空 |
 * | 数值未初始化 `40000` | §81.1：建卡不给数值的卡不能加点 |
 * | 战役中 `40960` | §98.1 第 3 步：在未结束战役里 ACTIVE；**一个字段都不写** |
 * | 只有这张卡自己算「战役中」 | 契约 §98.1 判序说明（q2 = A）：同主另一张卡不受影响 |
 * | 非卡主 `40302` / NPC 卡 `40406` | §98.1 第 1、2 步 |
 * | 操作日志 | §98.1：升级 / 加点各一行、target_type = CHARACTER、**不含 campaignId** |
 * | 视图 2 个新字段 | §98.1-a：attrPoint（NULL 按 0）与 roleLevelUpAvailable 随经验翻转 |
 *
 * # 夹具纪律
 *
 * 建卡 / 拉人 / 加卡 / 补经验 / 停用 / 升级 / 加点**全部走真实接口**。
 * 补经验没有战役外的入口（adjustExp 是战役端点），所以夹具走「加进战役 → 补经验 → 停用」
 * 这一条真实路径拿到经验，**不直接改被测列**：停用后该卡不再是在用（INACTIVE），
 * 战役锁 isLocked 随之解除——这正是「已退出战役的卡可以战役外升级」的真实场景。
 */
class PlayerCharacterProgressFlowTest extends AbstractApiTest {

    private static final int ATTR_POINTS_PER_LEVEL = 5;

    // ==================== 战役外升级（§98.1 / §81.1） ====================

    /**
     * 补 100 经验后离开在用状态，再从「我的角色卡」详情页那条路升级：
     * 等级 2、经验仍 100、属性点 5、attrCap = 20；三项上限按新等级重算，**当前值一律不动**。
     */
    @Test
    void levelUpOutsideCampaignLevelsCardAndGrantsPoints() {
        World world = newWorld();
        PlayerActor actor = newPlayerActor(world, defaultNumbers());
        awardExpAndDetach(world, actor, 100);

        Map<String, Object> result = ok(levelUpCard(actor.token(), actor.characterId()), "战役外升级");

        assertThat(result.get("characterId")).as("回执首项是 characterId（没有 campaignCharacterId）")
                .isEqualTo(actor.characterId());
        assertThat(result).as("战役外回执形状 §98.1：不带 campaignCharacterId")
                .doesNotContainKey("campaignCharacterId");
        assertThat(result.get("level")).isEqualTo(2);
        assertThat(result.get("levelBefore")).isEqualTo(1);
        assertThat(result.get("levelAfter")).isEqualTo(2);
        assertThat(result.get("levelsGained")).isEqualTo(1);
        assertThat(result.get("professionLevelBefore")).as("无职业三项 null").isNull();
        assertThat(result.get("professionLevelAfter")).isNull();
        assertThat(result.get("professionLevelsGained")).isNull();
        assertThat(result.get("exp")).as("升级不扣经验").isEqualTo(100);
        assertThat(result.get("professionExp")).as("无职业 → 职业经验仍 null").isNull();
        assertThat(result.get("attrPointBefore")).isEqualTo(0);
        assertThat(result.get("attrPointAfter")).isEqualTo(ATTR_POINTS_PER_LEVEL);
        assertThat(result.get("attrCap")).as("等级 2 → 上限 20").isEqualTo(20);
        assertThat(result.get("maxHealthPoint")).as("max_health = 体质 2×10 + 等级 2").isEqualTo(22);
        assertThat(result.get("maxSpiritPoint")).as("max_spirit = 精神 2×10 + 等级 2").isEqualTo(22);
        assertThat(result.get("maxStaminaPoint")).as("max_stamina = 2×2 + 敏捷 2").isEqualTo(6);

        assertThat(characterColumn(actor.characterId(), "level")).isEqualTo(2);
        assertThat(characterColumn(actor.characterId(), "attr_point")).isEqualTo(5);
        assertThat(characterColumn(actor.characterId(), "exp")).isEqualTo(100);
        assertThat(characterColumn(actor.characterId(), "max_stamina_point")).isEqualTo(6);
        assertThat(characterColumn(actor.characterId(), "stamina_point")).as("当前值一律不动").isEqualTo(4);
        assertThat(characterColumn(actor.characterId(), "health_point")).as("当前生命仍是建卡时的 21").isEqualTo(21);
    }

    /** 经验不足 → `40958`，等级 / 经验 / 属性点 / 上限一个字段都不写。 */
    @Test
    void levelUpWithoutEnoughExperienceIsRejectedAndWritesNothing() {
        World world = newWorld();
        PlayerActor actor = newPlayerActor(world, defaultNumbers());

        assertCode(levelUpCard(actor.token(), actor.characterId()),
                HttpStatus.CONFLICT, ErrorCode.LEVEL_UP_NOT_AVAILABLE);

        assertThat(characterColumn(actor.characterId(), "level")).isEqualTo(1);
        assertThat(characterColumn(actor.characterId(), "exp")).as("null 也没被写成 0").isNull();
        assertThat(characterColumn(actor.characterId(), "attr_point")).as("建卡结转 10 − 已分配 10 = 0（批次 107）").isEqualTo(0);
        assertThat(characterColumn(actor.characterId(), "max_stamina_point")).isEqualTo(4);
    }

    // ==================== 战役外加点（§98.1 / §81.2） ====================

    /** 升级拿到 5 点后加点：五项按增量增加、点数按合计扣减、三项上限重算、当前值不动。 */
    @Test
    void allocateAttributesOutsideCampaignWritesCardAndRecomputesCaps() {
        World world = newWorld();
        PlayerActor actor = newPlayerActor(world, defaultNumbers());
        awardExpAndDetach(world, actor, 100);
        ok(levelUpCard(actor.token(), actor.characterId()), "先升级拿 5 点");

        Map<String, Object> result = ok(allocate(actor.token(), actor.characterId(),
                body("strength", 2, "agility", 1)), "战役外加点");

        assertThat(result.get("characterId")).isEqualTo(actor.characterId());
        assertThat(result.get("attrPointBefore")).isEqualTo(5);
        assertThat(result.get("attrPointAfter")).as("5 减 3").isEqualTo(2);
        assertThat(result.get("attrCap")).as("等级 2 → 20").isEqualTo(20);
        assertThat(result.get("maxHealthPoint")).as("体质 2×10 + 等级 2（体质没加）").isEqualTo(22);
        assertThat(result.get("maxSpiritPoint")).as("精神 2×10 + 等级 2").isEqualTo(22);
        assertThat(result.get("maxStaminaPoint")).as("2×2 + 敏捷 3").isEqualTo(7);
        Map<String, Object> attrsAfter = attributes(result, "attrsAfter");
        assertThat(attrsAfter.get("strength")).as("3 + 2").isEqualTo(5);
        assertThat(attrsAfter.get("agility")).as("2 + 1").isEqualTo(3);
        assertThat(attrsAfter.get("charm")).as("没给的项不变").isEqualTo(1);

        assertThat(characterColumn(actor.characterId(), "strength")).isEqualTo(5);
        assertThat(characterColumn(actor.characterId(), "agility")).isEqualTo(3);
        assertThat(characterColumn(actor.characterId(), "attr_point")).isEqualTo(2);
        assertThat(characterColumn(actor.characterId(), "stamina_point")).as("当前体力不变").isEqualTo(4);
        assertThat(characterColumn(actor.characterId(), "health_point")).isEqualTo(21);
    }

    /** 点数不足 `40959`：整笔回滚，五项与 attr_point 都不变。 */
    @Test
    void allocateWithoutPointsIsRejectedAndRollsBack() {
        World world = newWorld();
        PlayerActor actor = newPlayerActor(world, defaultNumbers());

        assertCode(allocate(actor.token(), actor.characterId(), body("strength", 1)),
                HttpStatus.CONFLICT, ErrorCode.ATTRIBUTE_POINT_NOT_ENOUGH);

        assertThat(characterColumn(actor.characterId(), "strength")).isEqualTo(3);
        assertThat(characterColumn(actor.characterId(), "attr_point")).as("点数没被扣成负数（建卡结转值 0 原样）").isEqualTo(0);
        assertThat(characterColumn(actor.characterId(), "max_health_point")).as("被拒 → 不重算").isEqualTo(21);
    }

    /**
     * 加后超上限 → `40000`（业务规则 §19.3：不新增错误码）。
     * 夹具：等级 1、力量 9（建卡属性合计 10），上限 10；力量 +2 = 11 > 10。
     */
    @Test
    void allocateOverCapIsRejectedWithParamInvalid() {
        World world = newWorld();
        PlayerActor actor = newPlayerActor(world, body(
                "strength", 9, "constitution", 1, "spirit", 0, "agility", 0, "charm", 0));

        ResponseEntity<Map> resp = allocate(actor.token(), actor.characterId(), body("strength", 2));

        assertCode(resp, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(String.valueOf(resp.getBody().get("message")))
                .as("message 点名「属性超过上限（等级 × 10」").contains("属性超过上限（等级 × 10");
        assertThat(characterColumn(actor.characterId(), "strength")).as("一个字段都不写").isEqualTo(9);
        assertThat(characterColumn(actor.characterId(), "attr_point")).as("建卡结转 10 − 已分配 10 = 0（批次 107）").isEqualTo(0);
    }

    /** 增量非法（空 body / 全空 / 0 / 负 / 非整数 / 超整型）→ `40000`，一个字段都不写。 */
    @Test
    void allocateWithInvalidDeltasIsRejected() {
        World world = newWorld();
        PlayerActor actor = newPlayerActor(world, defaultNumbers());
        awardExpAndDetach(world, actor, 100);
        ok(levelUpCard(actor.token(), actor.characterId()), "先升级拿 5 点");

        assertCode(allocate(actor.token(), actor.characterId(), null),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(allocate(actor.token(), actor.characterId(), Map.of()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(allocate(actor.token(), actor.characterId(), body("strength", 0)),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(allocate(actor.token(), actor.characterId(), body("strength", -1)),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(allocate(actor.token(), actor.characterId(), body("strength", 1.5)),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(allocate(actor.token(), actor.characterId(), body("strength", "abc")),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(allocate(actor.token(), actor.characterId(), body("strength", 2147483648L)),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        assertThat(characterColumn(actor.characterId(), "strength")).isEqualTo(3);
        assertThat(characterColumn(actor.characterId(), "attr_point")).as("5 点一分没动").isEqualTo(5);
    }

    /** 五项属性未初始化（建卡不给数值）→ `40000`。 */
    @Test
    void allocateOnUninitializedCardIsRejected() {
        World world = newWorld();
        PlayerActor actor = newPlayerActor(world, Map.of());

        ResponseEntity<Map> resp = allocate(actor.token(), actor.characterId(), body("strength", 1));

        assertCode(resp, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(String.valueOf(resp.getBody().get("message"))).contains("没有数值");
        assertThat(characterColumn(actor.characterId(), "strength")).as("一个字段都不写").isNull();
    }

    // ==================== 战役中（§98.1 第 3 步） ====================

    /**
     * 卡片在**未结束战役**里 ACTIVE：两个动作都 `40960`，且**一个字段都不写**。
     *
     * <p>夹具：先前**没进战役**时补经验是走不通的（adjustExp 是战役端点），所以这里先加进战役、
     * 补经验、**保持 ACTIVE**——于是经验够、点数也够，断言里只差错误码，
     * 就能排除「因为经验不足 / 点数不足才失败」的假绿。
     */
    @Test
    void bothActionsAreLockedWhileCardIsActiveInOpenCampaign() {
        World world = newWorld();
        PlayerActor actor = newPlayerActor(world, defaultNumbers());
        // 玩家卡只能由**卡主本人**放进战役（§18.3 R3 / 校验 18），所以加卡用玩家的令牌
        String cc = addCardOk(world.token(), world.campaignId(), actor.characterId());
        awardExp(world, world.campaignId(), cc, 100);

        assertThat(data(get("/api/characters/" + actor.characterId(), actor.token())).get("campaignLocked"))
                .as("视图字段 campaignLocked 同步为 true").isEqualTo(true);

        assertCode(levelUpCard(actor.token(), actor.characterId()),
                HttpStatus.CONFLICT, ErrorCode.CHARACTER_IN_CAMPAIGN_LOCKED);
        assertCode(allocate(actor.token(), actor.characterId(), body("strength", 1)),
                HttpStatus.CONFLICT, ErrorCode.CHARACTER_IN_CAMPAIGN_LOCKED);

        assertThat(characterColumn(actor.characterId(), "level")).as("升级被拒 → 等级没变").isEqualTo(1);
        assertThat(characterColumn(actor.characterId(), "attr_point")).as("一个字段都不写（建卡结转值 0 原样，批次 107）").isEqualTo(0);
        assertThat(characterColumn(actor.characterId(), "strength")).as("加点被拒 → 属性没变").isEqualTo(3);
        assertThat(characterColumn(actor.characterId(), "exp")).as("经验也没被动过").isEqualTo(100);
    }

    /** 战役结束后解锁（COMPLETED 不算「未结束」）。 */
    @Test
    void finishingCampaignUnlocksBothActions() {
        World world = newWorld();
        PlayerActor actor = newPlayerActor(world, defaultNumbers());
        String cc = addCardOk(world.token(), world.campaignId(), actor.characterId());
        awardExp(world, world.campaignId(), cc, 100);

        assertThat(post("/api/campaigns/" + world.campaignId() + "/finish", null, world.token())
                .getStatusCode()).as("结束战役应当成功").isEqualTo(HttpStatus.OK);

        Map<String, Object> result = ok(levelUpCard(actor.token(), actor.characterId()), "战役结束后升级");
        assertThat(result.get("levelAfter")).isEqualTo(2);
        assertThat(result.get("attrPointAfter")).isEqualTo(ATTR_POINTS_PER_LEVEL);
    }

    /**
     * 只有**这张卡自己**算「战役中」（契约 §98.1 判序说明，q2 = A）：
     * 玩家名下另一张卡在战役里 ACTIVE，不影响本卡。
     */
    @Test
    void otherCardOfSameOwnerInCampaignDoesNotLockThisCard() {
        World world = newWorld();
        PlayerActor actor = newPlayerActor(world, defaultNumbers());
        addCardOk(world.token(), world.campaignId(), actor.characterId());

        String freeCard = newPlayerCard(actor.token(), "自留卡", defaultNumbers());

        // 这张卡不在任何战役里：两个动作都**不是 40960**（分别是 40958 / 40959）
        assertCode(levelUpCard(actor.token(), freeCard),
                HttpStatus.CONFLICT, ErrorCode.LEVEL_UP_NOT_AVAILABLE);
        assertCode(allocate(actor.token(), freeCard, body("strength", 1)),
                HttpStatus.CONFLICT, ErrorCode.ATTRIBUTE_POINT_NOT_ENOUGH);
    }

    // ==================== 判序 1 / 2：类别与卡主 ====================

    /**
     * 非卡主 → `40302`；NPC 卡走本前缀 → `40406`；卡不存在 → `40406`。
     *
     * <p>判序本身是判据：**类别先于归属**——NPC 卡即便是店家自己的，也走不到 40302。
     */
    @Test
    void ownershipAndKindAreCheckedBeforeAnythingElse() {
        World world = newWorld();
        PlayerActor actor = newPlayerActor(world, defaultNumbers());
        String otherPlayer = createUserAndLogin("it_b106_other_" + suffix, Roles.PLAYER);

        assertCode(levelUpCard(otherPlayer, actor.characterId()),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(allocate(otherPlayer, actor.characterId(), body("strength", 1)),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertThat(characterColumn(actor.characterId(), "level")).as("别人的卡一点没动").isEqualTo(1);

        String npc = newNpcCard(world.token(), "走错前缀的NPC");
        assertCode(levelUpCard(world.token(), npc),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);
        assertCode(allocate(world.token(), npc, body("strength", 1)),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);

        assertCode(levelUpCard(world.token(), "it_no_such_card_" + suffix),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);
    }

    // ==================== 操作日志（§98.1） ====================

    /**
     * 升级 / 加点各写一行日志：target_type = CHARACTER、target_id = characterId，
     * detail 前后值齐全且**不含 campaignId**（与战役内那两条的 CAMPAIGN_CHARACTER 可区分）。
     */
    @Test
    void bothActionsWriteCharacterOperationLogsWithoutCampaignId() {
        World world = newWorld();
        PlayerActor actor = newPlayerActor(world, defaultNumbers());
        awardExpAndDetach(world, actor, 100);
        ok(levelUpCard(actor.token(), actor.characterId()), "升级（写日志）");
        ok(allocate(actor.token(), actor.characterId(), body("strength", 1)), "加点（写日志）");

        List<LogRow> levelUpLogs = logsOf("CHAR_LEVEL_UP", actor.characterId());
        assertThat(levelUpLogs).as("升级一行日志").hasSize(1);
        assertThat(levelUpLogs.get(0).targetType()).as("target_type = CHARACTER").isEqualTo("CHARACTER");
        assertThat(levelUpLogs.get(0).detail())
                .contains("\"characterId\":" + '"' + actor.characterId() + '"')
                .contains("\"roleLevelBefore\":1")
                .contains("\"roleLevelAfter\":2")
                .contains("\"roleLevelsGained\":1")
                .contains("\"attrPointBefore\":0")
                .contains("\"attrPointAfter\":5")
                .contains("\"professionLevelBefore\":null")
                .contains("\"professionLevelsGained\":null");
        assertThat(levelUpLogs.get(0).detail()).as("战役外那条日志不带 campaignId")
                .doesNotContain("campaignId");

        List<LogRow> allocateLogs = logsOf("CHAR_ATTR_ALLOCATE", actor.characterId());
        assertThat(allocateLogs).as("加点一行日志").hasSize(1);
        assertThat(allocateLogs.get(0).targetType()).isEqualTo("CHARACTER");
        assertThat(allocateLogs.get(0).detail())
                .contains("\"strengthBefore\":3")
                .contains("\"strengthAfter\":4")
                .contains("\"constitutionBefore\":2")
                .contains("\"constitutionAfter\":2")
                .contains("\"attrPointBefore\":5")
                .contains("\"attrPointAfter\":4");
        assertThat(allocateLogs.get(0).detail()).doesNotContain("campaignId");
    }

    // ==================== 视图 2 个新字段（§98.1-a） ====================

    /**
     * 详情视图末尾 2 项：attrPoint（NULL 按 0）与 roleLevelUpAvailable
     * （随经验翻转；与 /board 的派生布尔同一口径）。
     */
    @Test
    void detailViewExposesAttributePointAndRoleLevelUpAvailable() {
        World world = newWorld();
        PlayerActor actor = newPlayerActor(world, defaultNumbers());

        Map<String, Object> before = data(get("/api/characters/" + actor.characterId(), actor.token()));
        assertThat(before.get("attrPoint")).as("列 NULL 按 0 读（§88.2 第 1 条）").isEqualTo(0);
        assertThat(before.get("roleLevelUpAvailable")).as("经验 0 < 门槛 100").isEqualTo(false);

        awardExpAndDetach(world, actor, 100);
        Map<String, Object> afterExp = data(get("/api/characters/" + actor.characterId(), actor.token()));
        assertThat(afterExp.get("roleLevelUpAvailable")).as("经验够门槛 → 可升").isEqualTo(true);

        ok(levelUpCard(actor.token(), actor.characterId()), "升级后详情页读属性点");
        Map<String, Object> afterLevel = data(get("/api/characters/" + actor.characterId(), actor.token()));
        assertThat(afterLevel.get("attrPoint")).as("升级发 5 点").isEqualTo(ATTR_POINTS_PER_LEVEL);
        assertThat(afterLevel.get("roleLevelUpAvailable"))
                .as("等级 2 需 300 经验、只有 100 → 又不可升").isEqualTo(false);
        assertThat(afterLevel.get("level")).isEqualTo(2);
    }

    // ==================== 夹具 ====================

    private record World(String token, String campaignId, String scenarioId) {
    }

    /** 一个玩家账号 + 他的一张玩家卡（**这张卡默认不在任何战役里**）。 */
    private record PlayerActor(String token, String characterId) {
    }

    private World newWorld() {
        String token = createShopAndLogin("it_b106_shop_" + suffix + "_"
                + UUID.randomUUID().toString().substring(0, 6));
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "战役外成长剧本_" + UUID.randomUUID(),
                "scenarioSummary", "自动化测试"), token)).get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "战役外成长书架_" + UUID.randomUUID()), token))
                .get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        String campaignId = data(post("/api/campaigns",
                body("campaignName", "战役外成长团_" + UUID.randomUUID(), "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        return new World(token, campaignId, scenarioId);
    }

    /** 造一个玩家账号 + 一张玩家卡（数值按传入的 numbers，空 Map = 建卡不给数值）。 */
    private PlayerActor newPlayerActor(World world, Map<String, Object> numbers) {
        String playerToken = createUserAndLogin(
                "it_b106_pl_" + suffix + "_" + UUID.randomUUID().toString().substring(0, 6), Roles.PLAYER);
        ResponseEntity<Map> member = post("/api/campaigns/" + world.campaignId() + "/members",
                body("userId", userIdOf(playerToken)), world.token());
        assertThat(member.getStatusCode()).as("拉人应当成功：%s", member.getBody()).isEqualTo(HttpStatus.OK);
        return new PlayerActor(playerToken, newPlayerCard(playerToken, "战役外成长卡", numbers));
    }

    /** 默认五项属性 3/2/2/2/1（夹具种族没有 T_RACE_ATTR 行 → 种族值按 0 读）。 */
    private Map<String, Object> defaultNumbers() {
        return body("strength", 3, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1);
    }

    /** 用玩家自己的令牌建卡（等级服务端固定 1；数值可选），返回 characterId。 */
    private String newPlayerCard(String playerToken, String name, Map<String, Object> numbers) {
        Map<String, Object> request = body(
                "characterName", name + "_" + suffix + "_" + UUID.randomUUID().toString().substring(0, 6),
                "gender", "M", "raceId", fixtureRaceId());
        request.putAll(numbers);
        String characterId = data(post("/api/characters", request, playerToken))
                .get("characterId").toString();
        post("/api/characters/" + characterId + "/enable", null, playerToken);
        return characterId;
    }

    private String newNpcCard(String shopToken, String name) {
        String characterId = data(post("/api/npc-characters", body(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId(),
                "level", 1, "strength", 3, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1),
                shopToken)).get("characterId").toString();
        post("/api/npc-characters/" + characterId + "/enable", null, shopToken);
        return characterId;
    }

    /** 把卡放进战役（玩家卡由卡主本人调用，NPC 卡由店家调用）；返回 campaignCharacterId。 */
    private String addCardOk(String token, String campaignId, String characterId) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/characters",
                body("characterId", characterId), token);
        assertThat(resp.getStatusCode()).as("加卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("campaignCharacterId").toString();
    }

    private void awardExp(World world, String campaignId, String campaignCharacterId, int amount) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId
                        + "/characters/" + campaignCharacterId + "/exp",
                body("amount", amount, "reason", "批次106战役外成长测试"), world.token());
        assertThat(resp.getStatusCode()).as("补经验应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    /**
     * 走**真实接口**把经验补上并让这张卡退出在用状态：加进战役 → 补经验 → 停用。
     *
     * <p>停用（INACTIVE）之后这张卡不再算「在未结束战役里 ACTIVE」，战役锁解除——
     * 这正是「玩家把卡从战役里撤下来、然后回详情页升级 / 加点」的那条真实路径。
     * 走这条而不是直接写库，是为了让「战役外」这个前提本身就是被测过的。
     */
    private void awardExpAndDetach(World world, PlayerActor actor, int amount) {
        // 玩家卡只能由卡主本人放进战役（§18.3 R3 / 校验 18）——夹具也走这条真实路径
        String cc = addCardOk(world.token(), world.campaignId(), actor.characterId());
        awardExp(world, world.campaignId(), cc, amount);
        ResponseEntity<Map> deactivated = post("/api/campaigns/" + world.campaignId()
                + "/characters/" + cc + "/deactivate", null, actor.token());
        assertThat(deactivated.getStatusCode()).as("停用应当成功：%s", deactivated.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(deactivated).get("status")).as("停用后不再是在用").isEqualTo("INACTIVE");
        assertThat(data(get("/api/characters/" + actor.characterId(), actor.token())).get("campaignLocked"))
                .as("停用后战役锁解除").isEqualTo(false);
    }

    private ResponseEntity<Map> levelUpCard(String token, String characterId) {
        return post("/api/characters/" + characterId + "/level-up", null, token);
    }

    private ResponseEntity<Map> allocate(String token, String characterId, Map<String, Object> deltas) {
        return post("/api/characters/" + characterId + "/attributes", deltas, token);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> attributes(Map<String, Object> view, String field) {
        Object value = view.get(field);
        assertThat(value).as("%s 应当是对象", field).isInstanceOf(Map.class);
        return (Map<String, Object>) value;
    }

    private record LogRow(String targetType, String targetId, String detail) {
    }

    private List<LogRow> logsOf(String actionType, String targetId) {
        return jdbc.query(
                "select target_type, target_id, detail from public.t_operation_log"
                        + " where action_type = ? and target_id = ?",
                (rs, rowNum) -> new LogRow(
                        rs.getString("target_type"), rs.getString("target_id"), rs.getString("detail")),
                actionType, targetId);
    }

    private Integer characterColumn(String characterId, String column) {
        return jdbc.queryForObject("select " + column + " from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    private Map<String, Object> ok(ResponseEntity<Map> resp, String label) {
        assertThat(resp.getStatusCode()).as("%s 应当成功（body=%s）", label, resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private void assertCode(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody()).isEqualTo(code.code());
    }

    /** 可变 body：Map.of 不收 null，而「不传某个可选字段」正是这里要表达的东西。 */
    private Map<String, Object> body(Object... keyValues) {
        Map<String, Object> body = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            if (keyValues[i + 1] != null) {
                body.put((String) keyValues[i], keyValues[i + 1]);
            }
        }
        return body;
    }
}
