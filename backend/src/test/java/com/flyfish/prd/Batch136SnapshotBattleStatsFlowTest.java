package com.flyfish.prd;

import com.flyfish.prd.battle.CombatStatuses;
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
 * 批次 136（D106 / D87）：战役内 NPC 的**生效卡面**（副本表 T_CAMPAIGN_CHARACTER_SNAPSHOT）
 * 进入战斗公式的端到端测试。
 *
 * # 背景（为什么要这一批）
 *
 * D95 起「数值双轨」：NPC 的数值在战役内以副本行为准、玩家卡仍读实际卡
 * （CampaignSnapshotReader 是唯一读口，契约 §72.4 / 业务规则 §29 R3）。
 * 但战斗公式（命中 / 伤害 / 先手 / 经验等级差）此前读的是实际卡 T_CHARACTER：
 *
 * - **D106**：战斗层与战役层的命中 / 伤害 / 先手、以及经验结算的「等级差」都要改读生效卡面
 *   （NPC 读副本、玩家卡读实际卡）；
 * - **D87**：战役层（无战斗）的 campaignEffectiveAttrs 只加「常驻三路」修正、
 *   漏了基础五项，导致无战斗命中 / 伤害漏算基础属性。
 *
 * # 每个用例保护哪一条口径
 *
 * | 用例 | 保护的口径 |
 * |---|---|
 * | {@link #battleHitAndDamageUseSnapshotAttributes()} | D106：**战斗层**武器伤害的命中五项（敏捷 / 力量 / 魅力 / 目标敏捷）与伤害（力量 / 精神 / 目标体质 / 目标力量）取副本，不取实际卡 |
 * | {@link #campaignLayerHitIncludesBaseAttributes()} | D87 + D106：**战役层**（不建战斗、请求不带 battleId）的命中至少含副本五项基础属性，而不是只有常驻修正 |
 * | {@link #campaignInitiativeUsesSnapshotAgility()} | D106：POST /api/campaigns/{id}/initiative 按**副本敏捷**排序，而不是实际卡敏捷 |
 * | {@link #experienceLevelDiffUsesSnapshotLevel()} | D106：经验结算的「对手方平均等级 − 本人等级」取副本等级，而不是实际卡等级 |
 *
 * # 夹具纪律（与仓库既有流程测试一致）
 *
 * 与被测行为无关的前置状态（NPC 实际卡数值列、副本列、战役角色卡、站位）**直接落库**：
 * 这些列没有面向本测试的写接口。被断言的东西一律打在真实接口 / 库上。
 * 「实际卡与副本不一致」就是靠 jdbc 直改 T_CAMPAIGN_CHARACTER_SNAPSHOT 制造的。
 *
 * # 战役层武器伤害的请求形状（源码确认）
 *
 * 动作只有一个入口 POST /api/campaigns/{campaignId}/actions
 * （CampaignActionController；服务层 BattleService#executeCampaignAction）。
 * **不传 battleId** 时 BattleService#resolveActionBattleId 在「本战役没有进行中战斗」的情况下
 * 返回 null，分发到战役层 BattleService#campaignWeaponDamage，行动行的 battle_id 落 null。
 * 请求体：{actionType, actorCampaignCharacterId, targetCampaignCharacterId, characterItemId?}，
 * 省略 characterItemId = 空手（武器修正 0）。既有夹具
 * BattleWeaponDamageFlowTest#campaignAttackWeapon 就是这条路径。
 *
 * 注意：AGENTS.md §3 明确「本机行数不可靠」，所以上面引用的是**类名 + 方法名**；
 * 行号会随批次 136 的实现提交变化，不做判据。
 */
class Batch136SnapshotBattleStatsFlowTest extends AbstractApiTest {

    // ==================== 1. 战斗层：命中 / 伤害读副本（D106） ====================

    /**
     * 保护 D106 的战斗层读口：命中公式
     * 10 + 敏捷 + 力量 + 魅力 − 目标敏捷 + 格子、伤害公式
     * 武器修正 + 力量 + 精神 − 目标体质 − 目标力量 + 格子 的输入取**副本**。
     *
     * 夹具故意让实际卡与副本相反：实际卡攻击方敏捷 / 力量 / 魅力 = 1、防守方敏捷 = 1；
     * 副本改成攻击方 11 / 11 / 11、防守方敏捷 0。于是：
     *
     * - 读副本：命中值 = 10 + 11 + 11 + 11 − 0 = **43**（≥ 骰面上限 20 → 必中）；
     * - 误读实际卡：命中值 = 10 + 1 + 1 + 1 − 1 = 12 —— 断言 43 能把它区分出来；
     * - 空手伤害 = 0（武器修正）+ 副本力量 11 + 副本精神 0 − 副本体质 0 − 副本力量 0 = **11**
     *   （实际卡力量只有 1，误读会得到 1）。
     *
     * 格子项不计入期望：本用例只在 3×3 图上把两人摆在相邻两格，不写任何 T_ATTR_VALUE
     * 的 MAP_CELL 行（cellBonus 读出 0），所以命中值与伤害值都是逐项整数。
     */
    @Test
    void battleHitAndDamageUseSnapshotAttributes() {
        World world = newWorld("hit");
        DivergedPair pair = divergedNpcPair(world);

        String battleId = startBattle(world.token(), world.campaignId(), world.mapId(), 13601);
        addParticipant(world.token(), battleId, pair.attackerCc());
        addParticipant(world.token(), battleId, pair.defenderCc());
        place(pair.attackerCharacter(), world.mapId(), 0, 0);
        place(pair.defenderCharacter(), world.mapId(), 0, 1);

        // 省略 characterItemId = 空手（武器修正 0），伤害只由「副本力量 + 副本精神 − 副本减项」决定
        Map<String, Object> action = data(attackWeapon(world.token(), battleId,
                pair.attackerCc(), pair.defenderCc(), null));

        assertThat(action.get("actionType")).isEqualTo("WEAPON_DAMAGE");
        assertThat(intOf(action, "hitValue"))
                .as("命中取副本：10 + 副本敏捷 11 + 副本力量 11 + 副本魅力 11 − 防守方副本敏捷 0 = 43（误读实际卡是 12）")
                .isEqualTo(43);
        assertThat(intOf(action, "isHit"))
                .as("命中值 43 ≥ 骰面上限 20，1d20 必中（若未命中则本断言先红，说明夹具 / 公式有变动）")
                .isEqualTo(1);
        assertThat(intOf(action, "damageValue"))
                .as("空手伤害 = 武器 0 + 副本力量 11 + 副本精神 0 − 副本体质 0 − 副本力量 0 = 11（误读实际卡是 1）")
                .isEqualTo(11);
        assertThat(intOf(action, "healthBefore")).as("受击前生命取副本").isEqualTo(100);
        assertThat(intOf(action, "healthAfter")).as("副本 100 − 11 = 89").isEqualTo(89);

        assertThat(snapshotInt(pair.defenderCc(), "health")).as("扣血落副本（D95 双轨）").isEqualTo(89);
        assertThat(jdbc.queryForObject(
                "select health_point from public.t_character where character_id = ?",
                Integer.class, pair.defenderCharacter())).as("实际卡不参与战役扣血").isEqualTo(100);
    }

    // ==================== 2. 战役层：命中含基础五项（D87 + D106） ====================

    /**
     * 保护 D87 + D106 的战役层读口：**不建战斗**时走
     * POST /api/campaigns/{campaignId}/actions（请求体不带 battleId），
     * 命中公式同样必须含**副本的基础五项**，而不是只加常驻三路（天赋 / 被动技能 / 物品 / 角色状态）。
     *
     * 夹具与用例 1 同一形状（实际卡 1 / 1 / 1，副本 11 / 11 / 11，防守方副本敏捷 0），
     * 期望命中值与用例 1 逐值相同：10 + 11 + 11 + 11 − 0 = **43**。
     * D87 未修时该方法只返回 residentSums（本夹具全 0）→ 命中值会掉到 10，
     * 所以「至少 10 + 副本五项相关属性」这条判据能精确区分。
     *
     * 战役层行动需要「当前行动者」：夹具直接用 jdbc 写 turn_order（1 = 攻击方、2 = 防守方），
     * 与 Batch66CampaignInitiativeFlowTest 同一条造数纪律；战役先开始一场推到 ONGOING。
     */
    @Test
    void campaignLayerHitIncludesBaseAttributes() {
        World world = newWorld("campaignhit");
        DivergedPair pair = divergedNpcPair(world);
        startCampaign(world);
        setTurnOrder(pair.attackerCc(), 1);
        setTurnOrder(pair.defenderCc(), 2);
        place(pair.attackerCharacter(), world.mapId(), 0, 0);
        place(pair.defenderCharacter(), world.mapId(), 0, 1);

        // 不带 battleId：本战役没有进行中战斗 → 服务端分发到战役层 campaignWeaponDamage
        Map<String, Object> action = data(campaignAttackWeapon(world, pair.attackerCc(), pair.defenderCc()));

        assertThat(action.get("battleId")).as("不传 battleId → 行动落战役层（battle_id 为空）").isNull();
        assertThat(intOf(action, "hitValue"))
                .as("战役层命中 = 10 + 副本敏捷 11 + 副本力量 11 + 副本魅力 11 − 防守方副本敏捷 0 = 43；"
                        + "D87 未修时只剩常驻修正（本夹具 0）→ 10")
                .isGreaterThanOrEqualTo(10 + 11 + 11 + 11)
                .isEqualTo(43);
        assertThat(intOf(action, "isHit")).as("命中值 43 ≥ 骰面上限 20，必中").isEqualTo(1);
        assertThat(intOf(action, "damageValue"))
                .as("空手伤害 = 副本力量 11 + 副本精神 0 − 副本体质 0 − 副本力量 0 = 11")
                .isEqualTo(11);
        assertThat(intOf(action, "healthAfter")).as("副本 100 − 11 = 89").isEqualTo(89);
        assertThat(snapshotInt(pair.defenderCc(), "health")).as("战役层扣血同样落副本").isEqualTo(89);
    }

    // ==================== 3. 先手：按副本敏捷排序（D106） ====================

    /**
     * 保护 D106 的先手读口：POST /api/campaigns/{campaignId}/initiative
     * 的排序键（敏捷 → 力量 → 体质 → 魅力 → 精神）取**生效卡面**，而不是实际卡。
     *
     * 夹具让实际卡与副本完全相反：实际卡敏捷 1 / 9，副本敏捷改成 9 / 1。
     * 期望顺序 = 副本敏捷 9 的那张在前；若仍读实际卡，顺序会**恰好反转**，
     * 所以这条断言是双向判据（不只是「顺序非空」）。
     */
    @Test
    void campaignInitiativeUsesSnapshotAgility() {
        World world = newWorld("init");
        String lowActual = newNpcCard(world.token(), "实际敏捷低");
        String highActual = newNpcCard(world.token(), "实际敏捷高");
        // 实际卡：敏捷 1 / 9，其余四项全 0（让期望顺序只由敏捷决定）
        setCharacter(lowActual, 1, 0, 0, 0, 1, 0, 100, 10, 0);
        setCharacter(highActual, 1, 0, 0, 0, 9, 0, 100, 10, 0);
        String lowActualCc = ccidOf(addCardOk(world.token(), world.campaignId(), lowActual));
        String highActualCc = ccidOf(addCardOk(world.token(), world.campaignId(), highActual));
        // 副本敏捷反过来：实际 1 的副本 9、实际 9 的副本 1
        jdbc.update("update public.t_campaign_character_snapshot set agility = 9 where campaign_character_id = ?",
                lowActualCc);
        jdbc.update("update public.t_campaign_character_snapshot set agility = 1 where campaign_character_id = ?",
                highActualCc);
        startCampaign(world);

        Map<String, Object> view = data(settleInitiative(world));

        assertThat(orderIds(view))
                .as("按副本敏捷 9 → 1 排序（读实际卡会是反转的 1 → 9）")
                .containsExactly(lowActualCc, highActualCc);
        assertThat(turnOrderOf(lowActualCc)).as("副本敏捷 9 排第一").isEqualTo(1);
        assertThat(turnOrderOf(highActualCc)).as("副本敏捷 1 排第二").isEqualTo(2);
        assertThat(view.get("currentActorCampaignCharacterId"))
                .as("当前行动者 = 排第一的人（与 turn_order 同源）").isEqualTo(lowActualCc);
    }

    // ==================== 4. 经验等级差：按副本等级结算（D106） ====================

    /**
     * 保护 D106 的经验读口：契约 §38.7 的等级差修正
     * clamp(对手方在战参战者平均等级 − 本人等级, −5, +5) 取**副本等级**。
     *
     * 夹具：NPC 实际等级 1、副本等级 10；玩家卡实际等级 1（玩家卡没有副本，读实际卡）。
     * 一击打死玩家最后一个在战者 → 自动判定 NPC_WIN 并在同事务结算经验：
     *
     * - NPC：基数 15（胜）+ clamp(玩家平均等级 1 − 副本等级 10, −5, +5) = 15 − 5 = **10**；
     *   若误读实际等级 1 → 15 + 0 = 15。
     * - 玩家：基数 5（负）+ clamp(NPC 平均等级 10 − 本人等级 1, −5, +5) = 5 + 5 = **10**；
     *   若误读实际等级 1 → 5 + 0 = 5（对手方平均等级取的是 NPC 侧花名册等级，同样走副本）。
     *
     * 经验到账按 D95 双轨：NPC 落副本 exp、实际卡 exp 不动；玩家卡落实际卡。
     */
    @Test
    void experienceLevelDiffUsesSnapshotLevel() {
        World world = newWorld("exp");
        String npc = newNpcCard(world.token(), "副本高等级NPC");
        // 实际卡：等级 1 / 力量 5 / 敏捷 11 / 魅力 11 / 生命 100；exp 显式 0，让副本经验初值可预期
        setCharacter(npc, 1, 5, 0, 0, 11, 11, 100, 10, 0);
        jdbc.update("update public.t_character set exp = 0 where character_id = ?", npc);
        // 武器与持有行必须在**拉卡前**建好：D161 起战役内武器校验读物品副本（拉卡后实际卡变化不进战役）。
        String weaponId = newWeapon("经验结算武器", 7, "ENABLED");
        String characterItemId = heldItem(npc, weaponId, "RIGHT_HAND", "HELD");
        String npcCc = ccidOf(addCardOk(world.token(), world.campaignId(), npc));
        // 副本等级抬高到 10（实际卡仍是 1）——这一行就是「实际卡与副本不一致」的前置状态
        jdbc.update("update public.t_campaign_character_snapshot set level = 10 where campaign_character_id = ?", npcCc);

        // 玩家卡：没有副本（D95），读实际卡；等级 1、生命 5（一击必死，用来触发自动判定）
        String player = newPlayerCard(world.playerToken(), "经验差额玩家");
        setCharacter(player, 1, 0, 0, 0, 0, 0, 5, 10, 0);
        jdbc.update("update public.t_character set exp = 0 where character_id = ?", player);
        String playerCc = campaignCharacter(world.campaignId(), player, "ACTIVE");

        String battleId = startBattle(world.token(), world.campaignId(), world.mapId(), 13604);
        addParticipant(world.token(), battleId, npcCc);
        addParticipant(world.token(), battleId, playerCc);

        // 武器修正 7 + 副本力量 5 = 12 ≥ 玩家生命 5；命中 10 + 副本敏捷 11 + 副本力量 5 + 副本魅力 11 − 0 = 37 必中
        Map<String, Object> action = data(attackWeapon(world.token(), battleId, npcCc, playerCc, characterItemId));

        assertThat(intOf(action, "isHit")).isEqualTo(1);
        assertThat(intOf(action, "damageValue")).as("7 + 副本力量 5 + 精神 0 − 目标体质 0 − 目标力量 0 = 12").isEqualTo(12);
        assertThat(intOf(action, "healthAfter")).as("生命下限 0（批次 121：不出现负数）").isZero();
        assertThat(combatStatusOf(playerCc)).as("玩家方在战者全灭 → 自动判定").isEqualTo(CombatStatuses.UNFIGHTABLE);

        Map<String, Object> detail = detailOf(battleId, world.token());
        assertThat(detail.get("status")).as("自动结束战斗").isEqualTo("FINISHED");
        assertThat(detail.get("result")).isEqualTo("NPC_WIN");

        // 对方平均等级 1 − 本人副本等级 10 → 夹到 −5 → 15 − 5 = 10（若读实际等级 1 会是 15）
        assertThat(snapshotInt(npcCc, "exp")).as("NPC 经验按副本等级差结算（15 − 5 = 10）").isEqualTo(10);
        assertThat(jdbc.queryForObject("select exp from public.t_character where character_id = ?",
                Integer.class, npc)).as("NPC 经验落副本，实际卡经验不动（D95 双轨）").isZero();
        // 对手方（NPC）平均等级读副本 10 − 玩家等级 1 → 夹到 +5 → 5 + 5 = 10（若读实际等级 1 会是 5）
        assertThat(jdbc.queryForObject("select exp from public.t_character where character_id = ?",
                Integer.class, player)).as("玩家经验按 NPC 副本等级差结算（5 + 5 = 10）").isEqualTo(10);
    }

    // ==================== 夹具：数值双轨的「实际卡 ≠ 副本」最小形状 ====================

    /**
     * 用例 1 / 2 共用的一对 NPC 卡：实际卡与副本故意不一致。
     *
     * - 实际卡：攻击方 敏捷 / 力量 / 魅力 = 1；防守方 敏捷 = 1（其余属性 0，生命 100 保证不被一击打死）；
     * - 拉进战役（addCardOk）自动镜像后，jdbc 把**攻击方副本**改成 力量 / 敏捷 / 魅力 = 11，
     *   **防守方副本**敏捷改成 0。
     *
     * 于是「读副本」与「读实际卡」在命中值与伤害值上都有若干点差异，读错必然红。
     */
    private DivergedPair divergedNpcPair(World world) {
        String attacker = newNpcCard(world.token(), "副本攻击方");
        String defender = newNpcCard(world.token(), "副本防守方");
        setCharacter(attacker, 1, 1, 0, 0, 1, 1, 100, 10, 0);
        setCharacter(defender, 1, 0, 0, 0, 1, 0, 100, 10, 0);
        String attackerCc = ccidOf(addCardOk(world.token(), world.campaignId(), attacker));
        String defenderCc = ccidOf(addCardOk(world.token(), world.campaignId(), defender));
        jdbc.update("update public.t_campaign_character_snapshot"
                + " set strength = 11, agility = 11, charm = 11 where campaign_character_id = ?", attackerCc);
        jdbc.update("update public.t_campaign_character_snapshot set agility = 0 where campaign_character_id = ?",
                defenderCc);
        return new DivergedPair(attackerCc, attacker, defenderCc, defender);
    }

    /** 一对「实际卡与副本相反」的 NPC 战役角色（用例 1 / 2 的共用夹具）。 */
    private record DivergedPair(String attackerCc, String attackerCharacter,
                                String defenderCc, String defenderCharacter) {
    }

    // ==================== 夹具：世界 / 战役 ====================

    /** 一套「店家 + 玩家 + 已发布已上架的 1 章剧本 + 第 1 章 3×3 地图 + 战役」。 */
    private record World(String token, String playerToken, String campaignId, String mapId) {
    }

    /**
     * 造世界。**地图在建战役之前**：建团时镜像第 1 章地图（与 CampaignSnapshotFlowTest 同序），
     * 战役层默认地图 / 站位判定都能解析到它。
     */
    private World newWorld(String label) {
        String uid = suffix;
        String token = createShopAndLogin("it_b136_shop_" + label + "_" + uid);
        String playerToken = createUserAndLogin("it_b136_player_" + label + "_" + uid, Roles.PLAYER);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "批次136剧本_" + label + "_" + uid, "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "批次136书架_" + label + "_" + uid), token))
                .get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "批次136地图_" + label + "_" + uid,
                "rowCount", 3, "colCount", 3, "mapType", "OUTDOOR"), token))
                .get("mapId").toString();
        String campaignId = data(post("/api/campaigns",
                body("campaignName", "批次136团_" + label + "_" + uid, "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        return new World(token, playerToken, campaignId, mapId);
    }

    /** 开始一场让战役 PREPARING → ONGOING（先手 / 战役层行动的闸门要求）。 */
    private void startCampaign(World world) {
        String sessionId = data(post("/api/campaigns/" + world.campaignId() + "/sessions",
                Map.of(), world.token())).get("sessionId").toString();
        assertThat(post("/api/sessions/" + sessionId + "/start", null, world.token()).getStatusCode())
                .as("开始场次应当成功").isEqualTo(HttpStatus.OK);
    }

    // ==================== 夹具：角色卡 / 数值 / 站位 ====================

    private String newNpcCard(String token, String name) {
        String characterId = data(post("/api/npc-characters", body(
                "characterName", name + "_" + newId("n"),
                "gender", "M", "raceId", fixtureRaceId()), token)).get("characterId").toString();
        post("/api/npc-characters/" + characterId + "/enable", null, token);
        return characterId;
    }

    private String newPlayerCard(String token, String name) {
        String characterId = data(post("/api/characters", body(
                "characterName", name + "_" + newId("p"),
                "gender", "M", "raceId", fixtureRaceId()), token)).get("characterId").toString();
        post("/api/characters/" + characterId + "/enable", null, token);
        return characterId;
    }

    /**
     * 角色实际卡数值列（建卡接口刻意不收，§5.2 / §14.2；本仓库测试惯例允许直插夹具）。
     *
     * 参数顺序与 BattleWeaponDamageFlowTest#setCharacter 一致：
     * 等级 / 力量 / 体质 / 精神 / 敏捷 / 魅力 / 生命 / 体力 / 职业点。
     */
    private void setCharacter(String characterId, int level, int strength, int constitution, int spirit,
                              int agility, int charm, int health, int stamina, int profession) {
        jdbc.update("update public.t_character set level = ?, strength = ?, constitution = ?, spirit = ?,"
                        + " agility = ?, charm = ?, health_point = ?, stamina_point = ?, profession_point = ?,"
                        + " updated_at = ? where character_id = ?",
                level, strength, constitution, spirit, agility, charm, health, stamina, profession,
                LocalDateTime.now(), characterId);
    }

    /** 把角色放到指定地图的一格（直插库：位置没有「开局摆放」之外的夹具需求）。 */
    private void place(String characterId, String mapId, int rowNo, int colNo) {
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, 'ON_MAP', ?, ?)",
                newId("p"), characterId, mapId, rowNo, colNo,
                LocalDateTime.now(), LocalDateTime.now());
    }

    /** 战役角色卡（直接落库：本批仍没有它的写接口）；玩家卡也走这里（玩家卡没有副本）。 */
    private String campaignCharacter(String campaignId, String characterId, String campaignCharacterStatus) {
        String id = newId("cc");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)",
                id, campaignId, characterId, campaignCharacterStatus, CombatStatuses.FIGHTABLE, now, now);
        return id;
    }

    /** 拉卡进战役（**走真实接口**，同时触发 D95 副本自动镜像）；返回响应 data。 */
    private Map<String, Object> addCardOk(String token, String campaignId, String characterId) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/characters",
                Map.of("characterId", characterId), token);
        assertThat(resp.getStatusCode()).as("拉卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private String ccidOf(Map<String, Object> view) {
        return view.get("campaignCharacterId").toString();
    }

    /** 直接写战役角色的行动顺序（战役层行动要「当前行动者」；本仓库既有测试同一做法）。 */
    private void setTurnOrder(String campaignCharacterId, int turnOrder) {
        jdbc.update("update public.t_campaign_character set turn_order = ?, updated_at = ?"
                        + " where campaign_character_id = ?",
                turnOrder, LocalDateTime.now(), campaignCharacterId);
    }

    // ==================== 夹具：武器 / 战斗 ====================

    /** 武器定义（直接落库：写接口的字段校验由 ItemDefinitionFlowTest 覆盖）。 */
    private String newWeapon(String name, int weaponDamage, String status) {
        String itemId = newId("it");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_item"
                        + " (item_id, item_name, item_type, volume, weapon_damage, status, created_at, updated_at)"
                        + " values (?, ?, 'WEAPON', 1, ?, ?, ?, ?)",
                itemId, name + "_" + suffix, weaponDamage, status, now, now);
        return itemId;
    }

    /** 角色持有行（返回 character_item_id，请求里要传它）。 */
    private String heldItem(String characterId, String itemId, String equipSlot, String status) {
        String id = newId("ci");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_item"
                        + " (character_item_id, character_id, item_id, equip_slot, quantity, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, 1, ?, ?, ?)",
                id, characterId, itemId, equipSlot, status, now, now);
        return id;
    }

    private String startBattle(String token, String campaignId, String mapId, Integer seed) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/battles",
                body("mapId", mapId, "randomSeed", seed), token);
        assertThat(resp.getStatusCode()).as("建战斗应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("battleId").toString();
    }

    private void addParticipant(String token, String battleId, String campaignCharacterId) {
        ResponseEntity<Map> resp = post("/api/battles/" + battleId + "/participants",
                body("campaignCharacterId", campaignCharacterId), token);
        assertThat(resp.getStatusCode()).as("加参战者应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    /**
     * 战斗层武器伤害：走唯一动作入口 POST /api/campaigns/{id}/actions，**显式带 battleId**
     * （postAction）→ 服务端走战斗语义 BattleService#weaponDamage。
     *
     * characterItemId = null 表示**省略字段**（空手），与「传空串」是两件事。
     */
    private ResponseEntity<Map> attackWeapon(String token, String battleId, String actorCc,
                                             String targetCc, String characterItemId) {
        return postAction(battleId, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "characterItemId", characterItemId), token);
    }

    /**
     * **战役层**武器伤害（无 battleId）：直接打 POST /api/campaigns/{campaignId}/actions。
     *
     * 这是源码确认过的请求形状：不传 battleId 时服务端在「本战役没有进行中战斗」的情况下
     * 分发到 BattleService#campaignWeaponDamage，行动行 battle_id 落 null；
     * 既有夹具 BattleWeaponDamageFlowTest#campaignAttackWeapon 同形。
     */
    private ResponseEntity<Map> campaignAttackWeapon(World world, String actorCc, String targetCc) {
        return post("/api/campaigns/" + world.campaignId() + "/actions", body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc), world.token());
    }

    private Map<String, Object> detailOf(String battleId, String token) {
        return data(get("/api/battles/" + battleId, token));
    }

    private String combatStatusOf(String campaignCharacterId) {
        return jdbc.queryForObject("select combat_status from public.t_campaign_character"
                + " where campaign_character_id = ?", String.class, campaignCharacterId);
    }

    // ==================== 断言 / 读库工具 ====================

    /** 副本行的一列（NULL 按 0 读；战役内 NPC 数值读 / 写都该是这张表）。 */
    private Integer snapshotInt(String campaignCharacterId, String column) {
        return jdbc.queryForObject("select coalesce(" + column + ", 0)"
                        + " from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, campaignCharacterId);
    }

    private Integer turnOrderOf(String campaignCharacterId) {
        return jdbc.queryForObject("select turn_order from public.t_campaign_character"
                + " where campaign_character_id = ?", Integer.class, campaignCharacterId);
    }

    private ResponseEntity<Map> settleInitiative(World world) {
        return post("/api/campaigns/" + world.campaignId() + "/initiative", null, world.token());
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> order(Map<String, Object> view) {
        Object order = view.get("order");
        assertThat(order).as("响应里应当有 order 数组").isInstanceOf(List.class);
        return (List<Map<String, Object>>) order;
    }

    private List<String> orderIds(Map<String, Object> view) {
        return order(view).stream().map(row -> row.get("campaignCharacterId").toString()).toList();
    }

    /** 取响应里的整数（Object 走 Number 收窄；assertj 的 ObjectAssert 没有大小比较）。 */
    private int intOf(Map<String, Object> view, String key) {
        Object value = view.get(key);
        assertThat(value).as("响应字段 %s 应当存在", key).isInstanceOf(Number.class);
        return ((Number) value).intValue();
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

    private String newId(String prefix) {
        return (prefix + UUID.randomUUID().toString().replace("-", "")).substring(0, 32);
    }
}
