package com.flyfish.prd;

import com.flyfish.prd.battle.BattleDice;
import com.flyfish.prd.battle.CombatStatuses;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * （批次 118）SKILL_CAST = **一次施放同时完成三件事**（扣消耗 / 施加增减益 / 结算技能伤害）的端到端判据，
 * 外加 /board 的 characters[].background（角色介绍生效值）。
 *
 * # 每个用例保护哪一条口径
 *
 * | 用例 | 保护的口径 |
 * |---|---|
 * | singleTargetSkillCastConsumesOneItemAndDealsDamage | 单体 SKILL_CAST：物品 -1、目标掉血、行动行写命中 / 伤害 / 生命 |
 * | areaSkillCastWithOnlyReleasePointHitsEveryTargetWithOneItemConsumed | 范围 SKILL_CAST 只给释放点：每个作用目标各掷一次、物品只扣一次 |
 * | damageOnlySkillIsCastableEvenWithZeroBuffRounds | 闸门放宽：damage_value > 0 且无效果行 / 无增减益行 / 持续回合 0 仍可施放 |
 * | skillWithoutDamageOrBuffsIsStillRejectedWith40938 | 三者都空仍 40938（旧口径不退让） |
 * | boardCharactersCarryBackgroundFromMirrorOrActualCard | 角色介绍生效值：NPC 读镜像、玩家卡读实际卡 |
 *
 * # 夹具纪律
 *
 * 与 EffectRangeFlowTest 同源：战役角色卡 / 位置 / 技能定义数值列在本批仍没有写接口，
 * 夹具**直接落库**造前置状态；被断言的始终是被测接口与库里的真实结果。
 * 命中一律靠「把行动者敏捷 / 魅力拉高」保证（1d20 最大 20，命中值 >= 70），
 * 这样伤害断言不必依赖骰值，而骰值本身只断言「落库了且落在 1..20」。
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离：所有子类共用一个库，不能假设库是空的。
 */
class SkillCastDamageFlowTest extends AbstractApiTest {

    private static final String SKILL_CAST = "SKILL_CAST";

    // ==================== 一、一次施放 = 消耗 + 伤害 ====================

    /**
     * 单体 SKILL_CAST（战斗内分支）：
     *
     * - 技能带 1 条 ITEM（类型 CONSUMABLE）消耗 → 施放后那叠物品 **-1**；
     * - damage_value = 10、无增减益行、持续回合 0 → 闸门放行，目标**掉血**；
     * - 该目标的 SKILL_CAST 行动行写 hitValue / hitRoll / isHit / damageValue /
     *   healthBefore / healthAfter（与 SKILL_DAMAGE 同形）。
     *
     * 期望伤害按 §44 技能伤害公式手算：池 = 基础 10 + 力量 0 + 精神 0 + 出手格 0 = 10（单体不分摊），
     * 减目标体质 0 / 魅力 0 / 目标格减免 0 → **10**；生命 20 → 10。
     */
    @Test
    void singleTargetSkillCastConsumesOneItemAndDealsDamage() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "单体施放甲");
        String targetCharacter = newNpcCard(world.token(), "单体施放乙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter);
        String battleId = startBattle(world, 11801);
        addParticipant(world, battleId, actorCc);
        addParticipant(world, battleId, targetCc);
        ready(actorCharacter);
        ready(targetCharacter);
        // 命中值 = 10 + 敏捷 + 力量 + 魅力 - 目标敏捷；拉高敏捷 / 魅力保证 1d20（<= 20）必中。
        raiseAccuracy(actorCharacter);
        place(actorCharacter, world.mapId(), 0, 0);
        place(targetCharacter, world.mapId(), 0, 1);
        String itemRowId = giveItem(actorCharacter, newConsumable("掷火耗材"), 2);
        String skillId = newSkill("单体伤害施放", 1, 0, 0, 10);
        rangeType(skillId, "SINGLE");
        addItemCost(skillId, "CONSUMABLE");
        equip(actorCharacter, skillId);

        Map<String, Object> view = data(battleAction(world, battleId, body(
                "actionType", SKILL_CAST, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc, "skillId", skillId)));

        List<Map<String, Object>> actions = actionsOf(world, SKILL_CAST);
        assertThat(actions).as("一次施放对一个目标写一条 SKILL_CAST 行动").hasSize(1);
        Map<String, Object> row = actions.get(0);
        assertThat(row.get("targetCampaignCharacterId")).isEqualTo(targetCc);
        // （契约 §113 / 批次 120）历史读口补技能名（客户端不必再反查定义）。
        assertThat(row.get("skillName")).as("行动流水应带技能名").isEqualTo("单体伤害施放_" + suffix);
        assertThat(((Number) row.get("isHit")).intValue()).as("命中结果已落库（1 = 命中）").isEqualTo(1);
        assertThat(row.get("hitValue")).as("命中值已落库").isNotNull();
        int roll = ((Number) row.get("hitRoll")).intValue();
        assertThat(roll).as("1d20 骰值落在 1..20").isBetween(1, 20);
        assertThat(((Number) row.get("damageValue")).intValue())
                .as("技能伤害 = 基础 10 + 力量 0 + 精神 0 + 格 0 - 体质 0 - 魅力 0 - 减免 0 = 10").isEqualTo(10);
        assertThat(((Number) row.get("healthBefore")).intValue()).isEqualTo(20);
        assertThat(((Number) row.get("healthAfter")).intValue()).isEqualTo(10);
        assertThat(((Number) view.get("damageValue")).intValue()).isEqualTo(10);
        assertThat(healthOf(targetCharacter)).as("目标真的掉血（读库，不只看回执）").isEqualTo(10);
        assertThat(itemQuantityOf(itemRowId)).as("物品消耗 1 件").isEqualTo(1);
    }

    /**
     * 范围 SKILL_CAST（战斗外 / 战役层分支）：**只给 releaseRowNo / releaseColNo，不传 target**。
     *
     * - 作用集合 = 释放点 (0,1) 切比雪夫 <= effect_range(1) 的角色卡：乙 (0,1) 与丙 (1,1)；
     *   施放者甲在 (2,2)，距离 2 → **不在**范围内，不掉血；
     * - 每个目标各掷一次命中、各掉血；§109.3 分摊：池 10 / 2 → ceil = 5，减体质 / 魅力 0 → 每目标 **5**；
     * - 物品消耗只做**一次**（施放前扣）→ 那叠物品 2 → 1。
     */
    @Test
    void areaSkillCastWithOnlyReleasePointHitsEveryTargetWithOneItemConsumed() {
        World world = newWorld(5, 5);
        String actorCharacter = newNpcCard(world.token(), "范围施放甲");
        String firstCharacter = newNpcCard(world.token(), "范围施放乙");
        String secondCharacter = newNpcCard(world.token(), "范围施放丙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String firstCc = campaignCharacter(world.campaignId(), firstCharacter);
        String secondCc = campaignCharacter(world.campaignId(), secondCharacter);
        for (String character : List.of(actorCharacter, firstCharacter, secondCharacter)) {
            ready(character);
        }
        place(actorCharacter, world.mapId(), 2, 2);       // 距释放点 (0,1) 两格 → 不在范围内
        place(firstCharacter, world.mapId(), 0, 1);       // 主目标位置不传，作用集合完全由释放点决定
        place(secondCharacter, world.mapId(), 1, 1);
        String itemRowId = giveItem(actorCharacter, newConsumable("掷火耗材"), 2);
        String skillId = newSkill("范围伤害施放", 3, 1, 0, 10);
        rangeType(skillId, "AREA");
        addItemCost(skillId, "CONSUMABLE");
        equip(actorCharacter, skillId);
        // 战役层命中值 = 10（campaignEffectiveAttrs 只算常驻三路 + 增减益，不含基础属性；
        // 这里没有常驻修正 / 增减益）；用战役种子把前两次 1d20 固定到 <=10，伤害断言因此与骰值无关。
        forceCampaignHits(world, 2);

        Map<String, Object> view = data(campaignAction(world, body(
                "actionType", SKILL_CAST, "actorCampaignCharacterId", actorCc,
                "skillId", skillId, "releaseRowNo", 0, "releaseColNo", 1)));

        List<Map<String, Object>> actions = actionsOf(world, SKILL_CAST);
        assertThat(actions).as("范围技能只给释放点也能施放：作用集合 = 两名目标").hasSize(2);
        assertThat(targetsOf(actions)).containsExactlyInAnyOrder(firstCc, secondCc);
        assertThat(actions).allSatisfy(row -> {
            assertThat(((Number) row.get("isHit")).intValue()).as("每个目标各掷一次命中").isEqualTo(1);
            assertThat(((Number) row.get("damageValue")).intValue())
                    .as("分摊：池 10 / 2 → ceil = 5，目标侧减免 0").isEqualTo(5);
            assertThat(((Number) row.get("healthBefore")).intValue()).isEqualTo(20);
            assertThat(((Number) row.get("healthAfter")).intValue()).isEqualTo(15);
        });
        assertThat(healthOf(firstCharacter)).as("乙掉血").isEqualTo(15);
        assertThat(healthOf(secondCharacter)).as("丙掉血").isEqualTo(15);
        assertThat(healthOf(actorCharacter)).as("施放者不在作用范围内，不掉血").isEqualTo(20);
        assertThat(itemQuantityOf(itemRowId)).as("一次施放只扣 1 件物品").isEqualTo(1);
        assertThat(view.get("targetCampaignCharacterId")).as("回执 = 排序第一条").isNotNull();
    }

    /**
     * 范围 SKILL_CAST（**战斗内**分支回归，批次 118）：只给 releaseRowNo / releaseColNo，**不传 target**。
     *
     * 战斗分支原先第一步就 `requireText(targetCampaignCharacterId)` → `40000`；本批与战役层统一口径：
     * 范围技能不要求选目标角色，主目标锚点缺省为施放者本人，作用集合完全由释放点 + 作用距离决定。
     * 这条用例就是那个缺陷的回归钉（端到端复验在演示战役上撞到过同一个 40000）。
     */
    @Test
    void areaSkillCastInBattleWorksWithoutTarget() {
        World world = newWorld(5, 5);
        String actorCharacter = newNpcCard(world.token(), "战斗范围甲");
        String firstCharacter = newNpcCard(world.token(), "战斗范围乙");
        String secondCharacter = newNpcCard(world.token(), "战斗范围丙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String firstCc = campaignCharacter(world.campaignId(), firstCharacter);
        String secondCc = campaignCharacter(world.campaignId(), secondCharacter);
        String battleId = startBattle(world, 11803);
        addParticipant(world, battleId, actorCc);
        addParticipant(world, battleId, firstCc);
        addParticipant(world, battleId, secondCc);
        for (String character : List.of(actorCharacter, firstCharacter, secondCharacter)) {
            ready(character);
        }
        raiseAccuracy(actorCharacter);
        place(actorCharacter, world.mapId(), 2, 2);       // 距释放点 (0,1) 两格 → 不在范围内
        place(firstCharacter, world.mapId(), 0, 1);
        place(secondCharacter, world.mapId(), 1, 1);
        String itemRowId = giveItem(actorCharacter, newConsumable("战斗掷火耗材"), 2);
        String skillId = newSkill("战斗范围伤害施放", 3, 1, 0, 10);
        rangeType(skillId, "AREA");
        addItemCost(skillId, "CONSUMABLE");
        equip(actorCharacter, skillId);

        ResponseEntity<Map> resp = battleAction(world, battleId, body(
                "actionType", SKILL_CAST, "actorCampaignCharacterId", actorCc,
                "skillId", skillId, "releaseRowNo", 0, "releaseColNo", 1));
        assertThat(resp.getStatusCode()).as("战斗内范围技能只给释放点也能施放：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> actions = actionsOf(world, SKILL_CAST);
        assertThat(actions).as("作用集合 = 两名目标").hasSize(2);
        assertThat(targetsOf(actions)).containsExactlyInAnyOrder(firstCc, secondCc);
        assertThat(actions).allSatisfy(row -> {
            assertThat(((Number) row.get("isHit")).intValue()).as("每个目标各掷一次命中").isEqualTo(1);
            assertThat(((Number) row.get("damageValue")).intValue())
                    .as("分摊：池 10 / 2 → ceil = 5").isEqualTo(5);
            assertThat(((Number) row.get("healthAfter")).intValue()).isEqualTo(15);
        });
        assertThat(healthOf(firstCharacter)).isEqualTo(15);
        assertThat(healthOf(secondCharacter)).isEqualTo(15);
        assertThat(healthOf(actorCharacter)).as("施放者不在作用范围内，不掉血").isEqualTo(20);
        assertThat(itemQuantityOf(itemRowId)).as("一次施放只扣 1 件物品").isEqualTo(1);
    }

    // ==================== 二、可施放闸门放宽 ====================

    /**
     * 闸门放宽（批次 118 第 2 条）：
     * damage_value > 0、buff_duration_rounds = 0、**没有**属性效果行、**没有** T_SKILL_BUFF 行
     * 的技能 → SKILL_CAST **成功**（不再 40938），并且同一次施放确实结算伤害。
     *
     * 走战役层分支（无进行中战斗）：prepareCampaignCast → requireStateEffects 是这条路径的闸门。
     */
    @Test
    void damageOnlySkillIsCastableEvenWithZeroBuffRounds() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "纯伤害甲");
        String targetCharacter = newNpcCard(world.token(), "纯伤害乙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter);
        ready(actorCharacter);
        ready(targetCharacter);
        place(actorCharacter, world.mapId(), 0, 0);
        place(targetCharacter, world.mapId(), 0, 1);
        String skillId = newSkill("纯伤害施放", 1, 0, 0, 10);   // 无消耗 / 无效果行 / 无增减益行 / 持续回合 0
        rangeType(skillId, "SINGLE");
        equip(actorCharacter, skillId);
        forceCampaignHits(world, 1);   // 战役层命中值 = 10，固定第一次骰值 <=10 保证命中

        ResponseEntity<Map> resp = campaignAction(world, body(
                "actionType", SKILL_CAST, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc, "skillId", skillId));
        assertThat(resp.getStatusCode()).as("闸门放宽后应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> view = data(resp);
        assertThat(view.get("actionType")).isEqualTo(SKILL_CAST);

        List<Map<String, Object>> actions = actionsOf(world, SKILL_CAST);
        assertThat(actions).hasSize(1);
        assertThat(((Number) actions.get(0).get("damageValue")).intValue()).isEqualTo(10);
        assertThat(healthOf(targetCharacter)).isEqualTo(10);
    }

    /**
     * 负控：damage_value = 0 且**没有**增减益行、**没有**属性效果行、持续回合 0 →
     * 战斗内与战役层都仍 40938（闸门放宽只多放「有伤害」这一类，旧口径不退让）。
     */
    @Test
    void skillWithoutDamageOrBuffsIsStillRejectedWith40938() {
        // 战斗内分支
        World battleWorld = newWorld(3, 3);
        String battleActorCharacter = newNpcCard(battleWorld.token(), "空技能战斗甲");
        String battleTargetCharacter = newNpcCard(battleWorld.token(), "空技能战斗乙");
        String battleActorCc = campaignCharacter(battleWorld.campaignId(), battleActorCharacter);
        String battleTargetCc = campaignCharacter(battleWorld.campaignId(), battleTargetCharacter);
        String battleId = startBattle(battleWorld, 11802);
        addParticipant(battleWorld, battleId, battleActorCc);
        addParticipant(battleWorld, battleId, battleTargetCc);
        ready(battleActorCharacter);
        ready(battleTargetCharacter);
        place(battleActorCharacter, battleWorld.mapId(), 0, 0);
        place(battleTargetCharacter, battleWorld.mapId(), 0, 1);
        String battleSkillId = newSkill("空技能战斗", 1, 0, 0, 0);
        rangeType(battleSkillId, "SINGLE");
        equip(battleActorCharacter, battleSkillId);

        assertCode(battleAction(battleWorld, battleId, body(
                        "actionType", SKILL_CAST, "actorCampaignCharacterId", battleActorCc,
                        "targetCampaignCharacterId", battleTargetCc, "skillId", battleSkillId)),
                HttpStatus.CONFLICT, ErrorCode.SKILL_NOT_CASTABLE);
        assertThat(actionsOf(battleWorld, SKILL_CAST)).as("被拒的施放不落行动").isEmpty();

        // 战役层分支
        World campaignWorld = newWorld(3, 3);
        String campaignActorCharacter = newNpcCard(campaignWorld.token(), "空技能战役甲");
        String campaignTargetCharacter = newNpcCard(campaignWorld.token(), "空技能战役乙");
        String campaignActorCc = campaignCharacter(campaignWorld.campaignId(), campaignActorCharacter);
        String campaignTargetCc = campaignCharacter(campaignWorld.campaignId(), campaignTargetCharacter);
        ready(campaignActorCharacter);
        ready(campaignTargetCharacter);
        place(campaignActorCharacter, campaignWorld.mapId(), 0, 0);
        place(campaignTargetCharacter, campaignWorld.mapId(), 0, 1);
        String campaignSkillId = newSkill("空技能战役", 1, 0, 0, 0);
        rangeType(campaignSkillId, "SINGLE");
        equip(campaignActorCharacter, campaignSkillId);

        assertCode(campaignAction(campaignWorld, body(
                        "actionType", SKILL_CAST, "actorCampaignCharacterId", campaignActorCc,
                        "targetCampaignCharacterId", campaignTargetCc, "skillId", campaignSkillId)),
                HttpStatus.CONFLICT, ErrorCode.SKILL_NOT_CASTABLE);
        assertThat(actionsOf(campaignWorld, SKILL_CAST)).as("被拒的施放不落行动").isEmpty();
    }

    // ==================== 三、/board 的角色介绍 ====================

    /**
     * GET /campaigns/{id}/board 的 characters[].background（批次 118）：
     *
     * - **NPC**：读拉卡那一刻的**镜像**副本 → 之后改实际卡的 background **不影响**桌面值；
     * - **玩家卡**：读**实际卡** T_CHARACTER.background → 改实际卡后桌面值跟着变。
     *
     * 两条一起断言才分得清「读的是镜像还是实际卡」：只验一条的话，两边都返回同一个值也能绿。
     */
    @Test
    void boardCharactersCarryBackgroundFromMirrorOrActualCard() {
        World world = newWorld(3, 3);
        String shop = world.token();

        // NPC 卡：建卡带 background → 启用 → 拉进战役（拉卡即镜像，background 进副本行）
        String npcBackground = "守夜人介绍·镜像时刻";
        String npcCardId = data(post("/api/npc-characters", body(
                "characterName", "守夜人_" + suffix, "gender", "M", "raceId", fixtureRaceId(),
                "background", npcBackground), shop)).get("characterId").toString();
        post("/api/npc-characters/" + npcCardId + "/enable", null, shop);
        ResponseEntity<Map> npcAdded = post("/api/campaigns/" + world.campaignId() + "/characters",
                Map.of("characterId", npcCardId), shop);
        assertThat(npcAdded.getStatusCode()).as("NPC 卡放得进战役：%s", npcAdded.getBody()).isEqualTo(HttpStatus.OK);

        // 玩家卡：建卡带 background → 启用 → 玩家入团 → 玩家自己拉进战役（玩家卡不镜像）
        String player = createUserAndLogin("it_b118_p_" + suffix, Roles.PLAYER);
        ResponseEntity<Map> member = post("/api/campaigns/" + world.campaignId() + "/members",
                Map.of("userId", userIdOf(player)), shop);
        assertThat(member.getStatusCode()).as("玩家入团：%s", member.getBody()).isEqualTo(HttpStatus.OK);
        String playerBackground = "船工介绍·实际卡";
        String playerCardId = data(post("/api/characters", body(
                "characterName", "渡口船工_" + suffix, "gender", "F", "raceId", fixtureRaceId(),
                "background", playerBackground), player)).get("characterId").toString();
        post("/api/characters/" + playerCardId + "/enable", null, player);
        ResponseEntity<Map> playerAdded = post("/api/campaigns/" + world.campaignId() + "/characters",
                Map.of("characterId", playerCardId), player);
        assertThat(playerAdded.getStatusCode()).as("玩家卡放得进战役：%s", playerAdded.getBody())
                .isEqualTo(HttpStatus.OK);

        // 把两张实际卡的 background 都改掉：NPC 桌面值应仍是镜像值，玩家卡桌面值应跟着实际卡变。
        updateBackground(npcCardId, "守夜人介绍·实际卡已改");
        updateBackground(playerCardId, "船工介绍·实际卡已改");

        Map<String, Object> board = data(get("/api/campaigns/" + world.campaignId() + "/board", shop));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> characters = (List<Map<String, Object>>) board.get("characters");
        assertThat(characters).as("战役里放进去的两张卡都应在桌面上").hasSizeGreaterThanOrEqualTo(2);
        Map<String, Map<String, Object>> byCard = new HashMap<>();
        for (Map<String, Object> row : characters) {
            byCard.put(String.valueOf(row.get("characterId")), row);
        }
        assertThat(byCard.get(npcCardId).get("background"))
                .as("NPC 读镜像副本的 background（实际卡改了也不跟着变）").isEqualTo(npcBackground);
        assertThat(byCard.get(playerCardId).get("background"))
                .as("玩家卡读实际卡 T_CHARACTER.background").isEqualTo("船工介绍·实际卡已改");
    }

    // ==================== 夹具 ====================

    /** 一套「店家 + 已发布且已上架的剧本 + 战役 + n×m 地图」。 */
    private record World(String token, String campaignId, String mapId) {
    }

    /** 每个 World 一个独立店家账号：同一用例里建两个 World 时账号不能撞名。 */
    private int worldCount;

    private World newWorld(int rows, int cols) {
        String token = createShopAndLogin("it_b118_shop_" + worldCount++ + "_" + suffix);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "施放伤害剧本_" + UUID.randomUUID(), "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "施放伤害书架_" + UUID.randomUUID()), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        String campaignId = data(post("/api/campaigns",
                body("campaignName", "施放伤害团_" + UUID.randomUUID(), "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "施放伤害地图_" + UUID.randomUUID(),
                "rowCount", rows, "colCount", cols, "mapType", "OUTDOOR"), token))
                .get("mapId").toString();
        return new World(token, campaignId, mapId);
    }

    private String newNpcCard(String token, String name) {
        return data(post("/api/npc-characters",
                body("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    /** 战役角色卡（T_CAMPAIGN_CHARACTER）：夹具直接落库造前置状态（本批没有放卡接口的最小路径）。 */
    private String campaignCharacter(String campaignId, String characterId) {
        String id = newId("cc");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)",
                id, campaignId, characterId, "ACTIVE", CombatStatuses.FIGHTABLE, now, now);
        return id;
    }

    /** 位置行（ON_MAP）：夹具直接落库。 */
    private void place(String characterId, String mapId, int rowNo, int colNo) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("p"), characterId, mapId, rowNo, colNo, "ON_MAP", now, now);
    }

    /** 数值列（建卡接口刻意不收）：属性全 0、生命 20 / 上限 100；「有血」是为了不撞鬼魂态闸门。 */
    private void ready(String characterId) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("update public.t_character set level = 1, profession_level = 1, strength = 0,"
                        + " constitution = 0, spirit = 0, agility = 0, charm = 0,"
                        + " health_point = 20, max_health_point = 100,"
                        + " profession_point = 0, mind_point = 0, updated_at = ? where character_id = ?",
                now, characterId);
    }

    /** 命中值拉高到 >= 70（1d20 最大 20）→ 伤害断言与骰值无关。 */
    private void raiseAccuracy(String characterId) {
        jdbc.update("update public.t_character set agility = 30, charm = 30, updated_at = ?"
                + " where character_id = ?", LocalDateTime.now(), characterId);
    }

    /**
     * 把战役种子换成一个「前 rolls 次 1d20 都 <= 10」的值，让战役层的命中判定确定成立。
     *
     * 为什么要这么绕：战役层有效属性只用常驻三路（天赋 / 被动技能 / 物品）+ 增减益，
     * **不含 T_CHARACTER 的基础属性**（既有待办 D87），所以夹具没法靠「拉高敏捷」提高命中值；
     * 命中值此时恒为 10，只能从骰值这一侧固定。
     */
    private void forceCampaignHits(World world, int rolls) {
        for (int seed = 0; seed < 100_000; seed++) {
            boolean allHit = true;
            for (int index = 1; index <= rolls; index++) {
                if (BattleDice.roll(seed, index) > 10) {
                    allHit = false;
                    break;
                }
            }
            if (allHit) {
                jdbc.update("update public.t_campaign set random_seed = ? where campaign_id = ?",
                        seed, world.campaignId());
                return;
            }
        }
        throw new IllegalStateException("找不到能保证命中的战役种子");
    }

    private void updateBackground(String characterId, String background) {
        jdbc.update("update public.t_character set background = ?, updated_at = ? where character_id = ?",
                background, LocalDateTime.now(), characterId);
    }

    /**
     * 技能定义（夹具直插）：use_range / effect_range / buff_duration_rounds / damage_value。
     * 不写效果行 / 增减益行，伤害类用例正是要验「三者都空里只多放一个 damage_value」的闸门。
     */
    private String newSkill(String name, int useRange, Integer effectRange, int buffRounds, int damageValue) {
        String skillId = newId("s");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill (skill_id, skill_name, skill_type, status, created_at, updated_at)"
                + " values (?, ?, ?, ?, ?, ?)", skillId, name + "_" + suffix, "ACTIVE", "ENABLED", now, now);
        jdbc.update("update public.t_skill set use_range = ?, effect_range = ?, buff_duration_rounds = ?,"
                        + " damage_value = ? where skill_id = ?",
                useRange, effectRange, buffRounds, damageValue, skillId);
        return skillId;
    }

    /** 技能范围类型（契约 §109）：直接落库；作用距离 0 也可以是范围技能。 */
    private void rangeType(String skillId, String rangeType) {
        jdbc.update("update public.t_skill set range_type = ? where skill_id = ?", rangeType, skillId);
    }

    /** 一条「物品」消耗行（按物品类型 itemType 扣）。 */
    private void addItemCost(String skillId, String itemType) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill_cost (skill_cost_id, skill_id, cost_type,"
                        + " cost_amount, amount_mode, item_id, item_type, sort_no, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, null, ?, 0, ?, ?)",
                newId("sc"), skillId, "ITEM", 1, "FIXED", itemType, now, now);
    }

    private void equip(String characterId, String skillId) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_skill"
                        + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                newId("cs"), characterId, skillId, "EQUIPPED", now, now);
    }

    /** 消耗品定义（夹具直插）：类型 CONSUMABLE、可堆叠。 */
    private String newConsumable(String name) {
        String itemId = newId("it");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_item (item_id, item_name, item_type, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                itemId, name + "_" + suffix, "CONSUMABLE", "ENABLED", now, now);
        jdbc.update("update public.t_item set stackable = 1, revive_effect = 0, use_range = 1,"
                + " effect_range = 0, heal_amount = 0 where item_id = ?", itemId);
        return itemId;
    }

    private String giveItem(String characterId, String itemId, int quantity) {
        String rowId = newId("ci");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_item"
                        + " (character_item_id, character_id, item_id, equip_slot, quantity, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                rowId, characterId, itemId, null, quantity, "HELD", now, now);
        return rowId;
    }

    private String startBattle(World world, int seed) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/battles",
                body("mapId", world.mapId(), "randomSeed", seed), world.token());
        assertThat(resp.getStatusCode()).as("建战斗应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("battleId").toString();
    }

    private void addParticipant(World world, String battleId, String campaignCharacterId) {
        ResponseEntity<Map> resp = post("/api/battles/" + battleId + "/participants",
                body("campaignCharacterId", campaignCharacterId), world.token());
        assertThat(resp.getStatusCode()).as("加参战者应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    /** 战斗内动作（battleId 显式带上，动作仍走战役层唯一入口）。 */
    private ResponseEntity<Map> battleAction(World world, String battleId, Map<String, Object> body) {
        return postAction(battleId, body, world.token());
    }

    /** 战役层动作（不带 battleId，落战役层分支）。 */
    private ResponseEntity<Map> campaignAction(World world, Map<String, Object> body) {
        return post("/api/campaigns/" + world.campaignId() + "/actions", body, world.token());
    }

    // ---------- 读库断言 ----------

    private List<Map<String, Object>> actionsOf(World world, String actionType) {
        return dataList(get("/api/campaigns/" + world.campaignId() + "/actions", world.token())).stream()
                .filter(row -> actionType.equals(row.get("actionType")))
                .toList();
    }

    private List<String> targetsOf(List<Map<String, Object>> actions) {
        return actions.stream().map(row -> String.valueOf(row.get("targetCampaignCharacterId"))).toList();
    }

    private Integer healthOf(String characterId) {
        return jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer itemQuantityOf(String characterItemId) {
        return jdbc.queryForObject("select quantity from public.t_character_item"
                + " where character_item_id = ?", Integer.class, characterItemId);
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    private void assertCode(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody()).isEqualTo(code.code());
    }

    /** 可变 body：Map.of 不收 null，而"不传某个可选字段"正是这里要表达的东西。 */
    private Map<String, Object> body(Object... keyValues) {
        Map<String, Object> body = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            if (keyValues[i + 1] != null) {
                body.put((String) keyValues[i], keyValues[i + 1]);
            }
        }
        return body;
    }

    private String newId(String prefix) {
        return (prefix + UUID.randomUUID().toString().replace("-", "")).substring(0, 32);
    }
}
