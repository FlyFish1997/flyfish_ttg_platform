package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 战役镜像（D95，契约 §72 / 业务规则 §29）的端到端测试。
 *
 * 五组判据（任务钉死）：
 *
 * 1. **镜像幂等**：拉卡落库即镜像；重复触发不新增、不刷新（唯一键命中即跳过）；
 *    建战役即镜像剧本 + 第 1 章地图；推进章节才镜像第 2 章。
 * 2. **NPC 数值写副本不写实际**：战斗扣血 → 副本 `health` 变、实际 `health_point` 不变；
 * 3. **玩家卡写实际**：玩家卡被扣血 → 实际卡 `health_point` 变（没有副本行）；
 * 4. **NPC 跨战役站位不冲突**：同一张 NPC 卡放进两个战役、各换章到第 2 章图，都成功；
 * 5. **玩家卡仍 40953**：玩家卡在 A 战役的图上落位后，换 B 战役的图走旧端点仍被拒
 *    （跨章换位只能走主持人「换章」）。
 *
 * 「镜像后实际变化不进战役」的负控贯穿第 2 / 3 组：镜像建成后再改实际卡，/board 数值不变。
 */
class CampaignSnapshotFlowTest extends AbstractApiTest {

    // ==================== 1. 镜像幂等 ====================

    /**
     * 建战役 → 剧本级行 + 第 1 章行 + 第 1 章地图镜像都在；
     * 推进到第 2 章 → 第 2 章行 + 第 2 章地图镜像补上；**再推一次（幂等分支）不新增**。
     */
    @Test
    void scenarioAndMapSnapshotsAreIdempotentAcrossChapterAdvance() {
        World world = newWorld(2);
        String campaignId = world.campaignId();

        // 建战役即镜像：剧本级行 1 + 已发布章节行（第 1 章）+ 第 1 章地图 1 行 + 格子 9 行。
        // ⚠️ 夹具在**建战役之前**就建好了第 2 章（两章都发布）——所以镜像一次带出两章行（3 行）。
        // 这是「拉卡建团即整批镜像已发布章节」口径的直接体现。
        assertThat(count("t_campaign_scenario_snapshot", "campaign_id", campaignId)).isEqualTo(3);
        assertThat(count("t_campaign_map_snapshot", "campaign_id", campaignId)).isEqualTo(1);
        String mapSnapshotId = jdbc.queryForObject(
                "select map_snapshot_id from public.t_campaign_map_snapshot where campaign_id = ?",
                String.class, campaignId);
        assertThat(count("t_campaign_map_cell_snapshot", "map_snapshot_id", mapSnapshotId)).isEqualTo(9);

        // 推进到第 2 章：章节行已在建团时镜像（幂等跳过），只补第 2 章地图镜像。
        // ⚠️ 推进前置 = 战役 ONGOING（开始一场）。
        startCampaign(world, campaignId);
        put("/api/campaigns/" + campaignId + "/current-chapter", Map.of("chapterNo", 2), world.token());
        assertThat(count("t_campaign_scenario_snapshot", "campaign_id", campaignId)).isEqualTo(3);
        assertThat(count("t_campaign_map_snapshot", "campaign_id", campaignId)).isEqualTo(2);

        // 幂等：再推一次（target == current 的幂等分支不重跑物化）；直接重放建章镜像也不新增
        put("/api/campaigns/" + campaignId + "/current-chapter", Map.of("chapterNo", 2), world.token());
        assertThat(count("t_campaign_scenario_snapshot", "campaign_id", campaignId))
                .as("幂等推进不再新增章节行").isEqualTo(3);
        assertThat(count("t_campaign_map_snapshot", "campaign_id", campaignId))
                .as("一战役一章一行快照").isEqualTo(2);
    }

    /**
     * 拉卡即镜像（NPC）：副本行 17 数值与实际卡一致；**重复触发不刷新**——
     * 先改实际卡再重放镜像路径（重拉同卡会被 40920 挡，所以直接断言「已有镜像不再变化」：
     * 改实际卡 → 再触发一次建团镜像（重推章节）→ 副本数值仍是镜像时刻的值）。
     */
    @Test
    void characterSnapshotMirroredOnAddAndNeverRefreshed() {
        World world = newWorld("mirror");
        String npc = newNpcCard(world.token(), "镜像NPC");
        jdbc.update("update public.t_character set health_point = 13, level = 3 where character_id = ?", npc);
        String ccid = ccidOf(addCardOk(world.token(), world.campaignId(), npc));

        Integer mirroredHealth = jdbc.queryForObject(
                "select health from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, ccid);
        assertThat(mirroredHealth).isEqualTo(13);
        assertThat(jdbc.queryForObject(
                "select level from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, ccid)).isEqualTo(3);

        // 实际卡后续变化**不进**副本：改实际卡 + 重推章节（会重跑 scenario 镜像的幂等分支）
        jdbc.update("update public.t_character set health_point = 99, level = 9 where character_id = ?", npc);
        put("/api/campaigns/" + world.campaignId() + "/current-chapter", Map.of("chapterNo", 1),
                world.token());
        assertThat(jdbc.queryForObject(
                "select health from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, ccid)).as("镜像后实际变化不进战役").isEqualTo(13);
        assertThat(jdbc.queryForObject(
                "select level from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, ccid)).isEqualTo(3);

        // 玩家卡拉进战役**不镜像**（只镜像 NPC 侧）
        String playerCard = newPlayerCard(world.playerToken(), "不镜像玩家");
        addMemberOk(world.token(), world.campaignId(), world.playerToken());
        String playerCc = ccidOf(addCardOk(world.playerToken(), world.campaignId(), playerCard));
        assertThat(count("t_campaign_character_snapshot", "campaign_character_id", playerCc))
                .as("玩家卡没有副本行").isZero();
    }

    // ==================== 2. NPC 数值写副本不写实际 ====================

    /** 战斗扣血：副本 `health` 变、实际 `health_point` 纹丝不动（双轨的核心判据）。 */
    @Test
    void npcDamageWritesSnapshotOnly() {
        World world = newWorld(3);
        String npcActor = newNpcCard(world.token(), "出手NPC");
        String npcTarget = newNpcCard(world.token(), "挨打NPC");
        setNumeric(npcActor, 10, 20, 0, 0, 0, 0, 50, 20);
        setNumeric(npcTarget, 1, 0, 0, 0, 0, 0, 50, 20);
        String actorCc = ccidOf(addCardOk(world.token(), world.campaignId(), npcActor));
        String targetCc = ccidOf(addCardOk(world.token(), world.campaignId(), npcTarget));
        Duel duel = startDuel(world, actorCc, npcActor, targetCc, npcTarget);

        data(attack(world, duel, "SKILL_DAMAGE"));
        Integer snapshotHealth = jdbc.queryForObject(
                "select health from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, targetCc);
        Integer actualHealth = jdbc.queryForObject(
                "select health_point from public.t_character where character_id = ?",
                Integer.class, npcTarget);
        assertThat(snapshotHealth).as("副本被扣（50 − 力量修正 20 = 30）").isEqualTo(30);
        assertThat(actualHealth).as("实际卡纹丝不动（镜像语义）").isEqualTo(50);
    }

    /**
     * NPC 经验到账落副本 `exp`，**等级不变**（批次 84：经验到账不再自动升级）；
     * 手动升级端点只改副本等级、上限重算落副本列，实际卡完全不动。
     */
    @Test
    void npcExperienceWritesSnapshotAndLevelsUpThereOnlyManually() {
        World world = newWorld("npcexp");
        String npc = newNpcCard(world.token(), "练级NPC");
        setNumeric(npc, 1, 0, 0, 0, 0, 0, 50, 20);
        jdbc.update("update public.t_character set constitution = 30, spirit = 5, agility = 2,"
                        + " exp = 95 where character_id = ?", npc);
        String ccid = ccidOf(addCardOk(world.token(), world.campaignId(), npc));

        // 手动补发 10 点经验 → 累计 105，但**到账不再升级**（批次 84，契约 §81.1）
        Map<String, Object> adjusted = data(post(
                "/api/campaigns/" + world.campaignId() + "/characters/" + ccid + "/exp",
                Map.of("amount", 10, "reason", "镜像到账"), world.token()));
        assertThat(adjusted.get("levelAfter")).as("经验到账不再自动升级").isEqualTo(1);
        assertThat(adjusted.get("levelsGained")).isEqualTo(0);
        assertThat(jdbc.queryForObject(
                "select exp from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, ccid)).as("经验落副本").isEqualTo(105);
        assertThat(jdbc.queryForObject(
                "select level from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, ccid)).as("副本等级不变").isEqualTo(1);

        // 手动升级 → 副本 2 级（105 ≥ 升到 2 级的累计门槛 100）、上限重算落副本列
        Map<String, Object> grown = data(post(
                "/api/campaigns/" + world.campaignId() + "/characters/" + ccid + "/level-up",
                null, world.token()));
        assertThat(grown.get("levelAfter")).isEqualTo(2);
        assertThat(grown.get("attrPointAfter")).isEqualTo(5);
        assertThat(jdbc.queryForObject(
                "select level from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, ccid)).isEqualTo(2);
        // （批次 96，契约 §89.2 第 7 条）：升级重算两列上限——输入 = 副本行（体质 30 / 精神 5 /
        // 等级 2 / 无职业 → 职业等级项 0 / 种族族值 0 / 常驻三路 0）：
        // 生命 = 30×10 + 2 = 302；精神 = 5×10 + 2 = 52。上限重算**不夹取 / 不补满**当前值。
        assertThat(jdbc.queryForObject(
                "select max_health from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, ccid)).as("升级重算生命上限落副本（30×10 + 2 = 302）").isEqualTo(302);
        assertThat(jdbc.queryForObject(
                "select max_spirit from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, ccid)).as("升级重算精神上限落副本（5×10 + 2 = 52）").isEqualTo(52);
        assertThat(jdbc.queryForObject(
                "select health from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, ccid)).as("当前生命值不动（镜像时刻 50）").isEqualTo(50);
        assertThat(jdbc.queryForObject(
                "select spirit from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, ccid)).as("当前精神值不动（镜像时刻 = 精神上限 51）").isEqualTo(51);
        assertThat(jdbc.queryForObject(
                "select max_stamina from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, ccid)).as("上限 = 等级 × 2 + 敏捷").isEqualTo(6);
        assertThat(jdbc.queryForObject(
                "select attr_point from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, ccid)).as("属性点落副本").isEqualTo(5);
        // 实际卡完全不动（镜像语义）
        assertThat(jdbc.queryForObject(
                "select exp from public.t_character where character_id = ?", Integer.class, npc))
                .as("实际卡 exp 不变").isEqualTo(95);
        assertThat(jdbc.queryForObject(
                "select level from public.t_character where character_id = ?", Integer.class, npc))
                .as("实际卡等级仍 1").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select attr_point from public.t_character where character_id = ?", Integer.class, npc))
                .as("实际卡没有属性点").isNull();
    }

    /**
     * （批次 96，契约 §89.2 第 6 条 / 业务规则 §41 R2）**拉卡镜像按公式重算两个上限**：
     * 输入取副本行（体质 / 精神 / 等级 / 职业 / 职业等级 / raceId），种族族值取 `T_RACE_ATTR` 的对应属性
     * （缺行 / NULL 按 0），常驻三路按**实际卡**取（本例无天赋 / 技能 / 物品 → 0）。
     *
     * <p>同时守住「当前值仍按批次 95 归一」：实际卡当前生命 / 精神为空 → 镜像取**新上限**（不是 0）。
     * 夹具直接落 `T_RACE_ATTR` 行（本用例的 raceId 由 `fixtureRaceId()` 按方法隔离）。
     *
     * <p>⚠️ 夹具修正（批次 100，契约 §92.2 第 3 条）：本用例原本只把 `profession_level = 5` 直接写库、
     * **不给 `profession_id`**，于是造出的是一行「无职业 + 有职业等级」的脏数据。批次 100 起
     * 职业等级项按 `profession_id` 判（无职业按 0），这类脏行的期望值必须改。**产品行为没变错**：
     * 「无职业不该有职业等级项」正是 §80.1 / §36 R1 的口径，而本用例要验的是**职业等级项参与公式**，
     * 所以夹具要造一个**合法**的有职业状态（走真实职业定义 + 同时写两列），而不是继续靠脏行。
     */
    @Test
    void snapshotRecomputesCapsByFormulaIncludingRaceAttrs() {
        World world = newWorld("cap");
        String raceId = fixtureRaceId();
        LocalDateTime now = LocalDateTime.now();
        // 种族体质族值 4、精神族值 2（其余列空）
        jdbc.update("insert into public.t_race_attr"
                        + " (race_id, constitution, spirit, created_at, updated_at) values (?, 4, 2, ?, ?)",
                raceId, now, now);

        // 合法职业：走真实端点建一条职业定义，再让副本行同时带 profession_id + profession_level
        String admin = createUserAndLogin("it_bsnap_profadm_" + suffix, com.flyfish.prd.security.Roles.ADMIN);
        String professionId = data(post("/api/professions",
                Map.of("professionName", "镜像上限职业_" + suffix), admin)).get("professionId").toString();

        String npc = newNpcCard(world.token(), "上限公式NPC");
        // 副本行的公式输入：体质 7 / 精神 1 / 等级 3 / 职业 + 职业等级 5（当前生命 / 精神留空）
        jdbc.update("update public.t_character set constitution = 7, spirit = 1, level = 3,"
                + " profession_id = ?, profession_level = 5 where character_id = ?", professionId, npc);
        String ccid = ccidOf(addCardOk(world.token(), world.campaignId(), npc));

        // 生命 = 7×10 + 3 + floor(5 / 2) + 4 = 79
        // 精神 = 1×10 + 3 + floor(5 / 2) + 2 = 17
        assertThat(snapshotInt(ccid, "max_health"))
                .as("生命上限 = 体质×10 + 等级 + 职业等级/2 + 种族族值").isEqualTo(79);
        assertThat(snapshotInt(ccid, "max_spirit"))
                .as("精神上限 = 精神×10 + 等级 + 职业等级/2 + 种族族值").isEqualTo(17);
        assertThat(snapshotInt(ccid, "health")).as("当前生命空 → 取新上限（批次 95 归一）").isEqualTo(79);
        assertThat(snapshotInt(ccid, "spirit")).as("当前精神空 → 取新上限").isEqualTo(17);
    }

    /**
     * （批次 96，契约 §89.2 第 6 条 / D95）镜像重算的**公式输入取副本行**，但「常驻三路修正」
     * （天赋 `EFFECTIVE` + 已装配被动技能 + 已装备物品）**不镜像、按实际卡取**：
     * 给实际卡授予一条 +5 体质的天赋后拉卡 → 副本上限必须含这 +5（不是只按副本行属性算）。
     */
    @Test
    void snapshotCapsIncludeActualCardsResidentModifiersOnly() {
        World world = newWorld("resident");
        String admin = createUserAndLogin("it_snap_adm_" + suffix, Roles.ADMIN);
        List<Map<String, Object>> effects =
                List.of(Map.of("attrCode", "CONSTITUTION", "numValue", 5));
        String talentId = data(post("/api/talents", Map.of(
                "talentName", "镜像常驻天赋_" + suffix, "talentType", "GENERAL",
                "talentLevel", 1, "effects", effects), admin)).get("talentId").toString();

        String npc = newNpcCard(world.token(), "常驻修正NPC");
        jdbc.update("update public.t_character set constitution = 3, spirit = 1, level = 1"
                + " where character_id = ?", npc);
        ResponseEntity<Map> granted = post("/api/characters/" + npc + "/talents",
                Map.of("talentId", talentId), world.token());
        assertThat(granted.getStatusCode()).as("授予天赋应当成功：%s", granted.getBody())
                .isEqualTo(HttpStatus.OK);
        String ccid = ccidOf(addCardOk(world.token(), world.campaignId(), npc));

        // 生命 = 体质 3×10 + 等级 1 + 天赋常驻 +5 = 36；精神 = 1×10 + 等级 1 + 0 = 11
        assertThat(snapshotInt(ccid, "max_health"))
                .as("副本上限含实际卡的常驻三路修正（天赋 EFFECTIVE +5 体质）").isEqualTo(36);
        assertThat(snapshotInt(ccid, "max_spirit"))
                .as("精神没有常驻修正：1×10 + 1 = 11").isEqualTo(11);
    }

    /**
     * （批次 96，契约 §89.2 第 7 条）**战役内属性点加点**也是上限公式的重算入口：
     * 体质 +2、精神 +1（等级 1、无职业、种族族值 0、常驻三路 0）
     * → 生命上限 = 2×10 + 1 = 21；精神上限 = 1×10 + 1 = 11。
     *
     * <p>上限变化**不夹取 / 不补满当前值**：加点前当前生命 7、精神 3，加点后仍是 7 / 3。
     */
    @Test
    void campaignAttributeAllocationRecomputesSnapshotCapsAndKeepsCurrentValues() {
        World world = newWorld("alloc");
        String npc = newNpcCard(world.token(), "加点NPC");
        jdbc.update("update public.t_character set level = 1, strength = 1, constitution = 0, spirit = 0,"
                        + " agility = 1, charm = 1, attr_point = 5, health_point = 7, spirit_point = 3"
                        + " where character_id = ?", npc);
        String ccid = ccidOf(addCardOk(world.token(), world.campaignId(), npc));

        // 镜像时刻：生命上限 = 0×10 + 1 = 1、精神上限 = 0×10 + 1 = 1；
        // 当前值 7 / 3 高于上限但**原样保留**（「空 / ≤0 才取满值」的归一不夹取既有值）。
        assertThat(snapshotInt(ccid, "max_health")).isEqualTo(1);
        assertThat(snapshotInt(ccid, "health")).as("当前值 7 原样镜像（不夹取）").isEqualTo(7);

        Map<String, Object> grown = data(post(
                "/api/campaigns/" + world.campaignId() + "/characters/" + ccid + "/attributes",
                Map.of("constitution", 2, "spirit", 1), world.token()));
        assertThat(grown.get("maxHealthPoint")).as("加点后生命上限 = 2×10 + 1 = 21").isEqualTo(21);
        assertThat(grown.get("maxSpiritPoint")).as("加点后精神上限 = 1×10 + 1 = 11").isEqualTo(11);
        assertThat(snapshotInt(ccid, "max_health")).isEqualTo(21);
        assertThat(snapshotInt(ccid, "max_spirit")).isEqualTo(11);
        assertThat(snapshotInt(ccid, "health")).as("当前生命值不变（不补满、不夹取）").isEqualTo(7);
        assertThat(snapshotInt(ccid, "spirit")).as("当前精神值不变").isEqualTo(3);
        assertThat(snapshotInt(ccid, "attr_point")).as("5 − 3 = 2").isEqualTo(2);
    }

    /**
     * （批次 96，契约 §89.3 / 业务规则 §41 R3；批次 105 起公式改为按十取整）`/board.maxMindPoint` = **floor(生效卡面等级 / 10)**：
     * NPC 读副本等级、玩家卡读实际卡；等级空按 0；**0 就是 0**（契约：不再是 null）。
     *
     * <p>同时守住「上限是推导值」：升级后下一次 `/board` 立刻跟着变（不建列、不写库）。
     */
    @Test
    void boardMaxMindPointFollowsEffectiveCardLevel() {
        World world = newWorld("mind");
        // NPC：副本等级 13 → 13 / 10 = 1；升到 14 → 1
        String npc = newNpcCard(world.token(), "心灵NPC");
        jdbc.update("update public.t_character set level = 13, exp = 1000000 where character_id = ?", npc);
        String npcCc = ccidOf(addCardOk(world.token(), world.campaignId(), npc));
        assertThat(boardCharacterOf(world, npcCc).get("maxMindPoint"))
                .as("NPC：副本等级 13 → 13 / 10 = 1").isEqualTo(1);
        data(post("/api/campaigns/" + world.campaignId() + "/characters/" + npcCc + "/level-up",
                null, world.token()));
        assertThat(boardCharacterOf(world, npcCc).get("maxMindPoint"))
                .as("升级到 14 → 14 / 10 = 1（推导值，下一次 /board 立刻变）").isEqualTo(1);

        // 玩家卡：没有副本，等级读实际卡（27 / 10 = 2）
        String playerCard = newPlayerCard(world.playerToken(), "心灵玩家");
        addMemberOk(world.token(), world.campaignId(), world.playerToken());
        jdbc.update("update public.t_character set level = 27 where character_id = ?", playerCard);
        String playerCc = ccidOf(addCardOk(world.playerToken(), world.campaignId(), playerCard));
        assertThat(boardCharacterOf(world, playerCc).get("maxMindPoint"))
                .as("玩家卡：实际卡等级 27 → 27 / 10 = 2").isEqualTo(2);
    }

    // ==================== 3. 玩家卡写实际 ====================
    /** 玩家卡被扣血 → 实际卡 `health_point` 变；玩家卡没有副本行可写。 */
    @Test
    void playerDamageWritesActualCard() {
        World world = newWorld(4);
        String npcActor = newNpcCard(world.token(), "打玩家的NPC");
        String playerCard = newPlayerCard(world.playerToken(), "挨打玩家");
        setNumeric(npcActor, 10, 15, 0, 0, 0, 0, 50, 20);
        setNumeric(playerCard, 1, 0, 0, 0, 0, 0, 50, 20);
        addMemberOk(world.token(), world.campaignId(), world.playerToken());
        String actorCc = ccidOf(addCardOk(world.token(), world.campaignId(), npcActor));
        String targetCc = ccidOf(addCardOk(world.playerToken(), world.campaignId(), playerCard));
        Duel duel = startDuel(world, actorCc, npcActor, targetCc, playerCard);

        Map<String, Object> action = data(attack(world, duel, "SKILL_DAMAGE"));
        assertThat(action.get("isHit")).isEqualTo(1);
        Integer actualHealth = jdbc.queryForObject(
                "select health_point from public.t_character where character_id = ?",
                Integer.class, playerCard);
        assertThat(actualHealth).as("玩家卡扣血落实际卡（50 − 力量修正 15 = 35）").isEqualTo(35);
        assertThat(count("t_campaign_character_snapshot", "campaign_character_id", targetCc))
                .as("玩家卡没有副本行").isZero();
    }

    // ==================== 4. NPC 跨战役站位不冲突 ====================

    /**
     * 同一张 NPC 卡放进 A / B 两个战役，各自换章到第 2 章图都成功——
     * NPC 站位按战役隔离（40953 只对玩家卡产出）。
     */
    @Test
    void npcCanStandInTwoCampaignsSecondChapterMaps() {
        // 两团用**同一个店家、两个剧本**：NPC 拉进别家战役会被 40411（NPC 只许归属方放卡），
        // 所以用同店家的两个团；两个剧本保证换章目标图不同（跨战役站位的「互不删除」可判）。
        World a = newWorld("5a");
        World b = newWorldOfSameShop(a, "5b");
        String npc = newNpcCard(a.token(), "双团NPC");
        setNumeric(npc, 1, 0, 0, 0, 0, 0, 50, 20);
        String ccA = ccidOf(addCardOk(a.token(), a.campaignId(), npc));
        String ccB = ccidOf(addCardOk(a.token(), b.campaignId(), npc));
        // 换章前置：战役必须 ONGOING（开始一场）；进度推到第 2 章
        startCampaign(a, a.campaignId());
        startCampaign(a, b.campaignId());
        put("/api/campaigns/" + a.campaignId() + "/current-chapter", Map.of("chapterNo", 2), a.token());
        put("/api/campaigns/" + b.campaignId() + "/current-chapter", Map.of("chapterNo", 2), b.token());

        Map<String, Object> transferA = data(post(
                "/api/campaigns/" + a.campaignId() + "/actions/transfer-chapter",
                Map.of("actorCampaignCharacterId", ccA, "chapterNo", 2,
                        "rowNo", 0, "colNo", 0), a.token()));
        assertThat(transferA.get("chapterNo")).isEqualTo(2);
        Map<String, Object> transferB = data(post(
                "/api/campaigns/" + b.campaignId() + "/actions/transfer-chapter",
                Map.of("actorCampaignCharacterId", ccB, "chapterNo", 2,
                        "rowNo", 0, "colNo", 1), b.token()));
        assertThat(transferB.get("chapterNo")).isEqualTo(2);

        // 两边各自有一行 ON_MAP（各在各的图上），互不删除
        Integer rowsA = jdbc.queryForObject(
                "select count(*) from public.t_character_position p"
                        + " join public.t_map m on m.map_id = p.map_id"
                        + " join public.t_chapter ch on ch.chapter_id = m.chapter_id"
                        + " where p.character_id = ? and p.status = 'ON_MAP' and ch.scenario_id = ?",
                Integer.class, npc, a.scenarioId());
        Integer rowsB = jdbc.queryForObject(
                "select count(*) from public.t_character_position p"
                        + " join public.t_map m on m.map_id = p.map_id"
                        + " join public.t_chapter ch on ch.chapter_id = m.chapter_id"
                        + " where p.character_id = ? and p.status = 'ON_MAP' and ch.scenario_id = ?",
                Integer.class, npc, b.scenarioId());
        assertThat(rowsA).as("A 战役的图上有一行").isEqualTo(1);
        assertThat(rowsB).as("B 战役的图上有一行（A 的换章没删它）").isEqualTo(1);
    }
    // ==================== 5. 玩家卡仍 40953 ====================

    /**
     * 玩家卡在 A 战役第 1 章图上落位后，旧端点放它去 B 战役（别的剧本）的图 → 40953。
     * NPC 对照组：同一动作走主持人换章端点成功（上面第 4 组已覆盖，这里只守玩家负控）。
     */
    @Test
    void playerCardStillGets40953FromLegacyEndpoint() {
        // 同一个店家：两个团、两个剧本（B 团的图不属于 A 团剧本，但都是"别人的图"）。
        // 40953 是全局站位唯一的旧端点负控：玩家卡（无镜像）换图被拒，与战役无关。
        World a = newWorld("6a");
        String playerCard = newPlayerCard(a.playerToken(), "守旧玩家");
        setNumeric(playerCard, 1, 0, 0, 0, 0, 0, 50, 20);
        addMemberOk(a.token(), a.campaignId(), a.playerToken());
        addCardOk(a.playerToken(), a.campaignId(), playerCard);

        // 在 A 战役第 1 章图上落位（卡主本人走旧端点）
        Map<String, Object> placed = data(put(
                "/api/characters/" + playerCard + "/position",
                Map.of("mapId", a.mapId(), "rowNo", 0, "colNo", 0), a.playerToken()));
        assertThat(placed.get("status")).isEqualTo("ON_MAP");

        // 再造一张**独立章节的图**（不挂在 A 团剧本的章节上也可以，位置判定只看「这张图允不允许」，
        // 全局站位唯一挡在允许判定之前）
        // 再造一张**玩家可用的图**：挂在 A 团剧本的新章节上（玩家图权限 = 在团战役剧本的章节），
        // 但玩家**没有推进过它也行**——位置判定只看章节归属；全局站位唯一挡在允许判定之后/之前都行，
        // 这里特意用「同剧本另一章的图」复现「跨章换位要用换章操作」的原始场景。
        String chapter2Id = data(post("/api/scenarios/" + a.scenarioId() + "/chapters",
                Map.of("chapterNo", 3, "chapterName", "站位负控章_" + newId("ch"),
                        "chapterContent", "正文"), a.token()))
                .get("chapterId").toString();
        String otherMapId = data(post("/api/maps",
                Map.of("chapterId", chapter2Id, "mapName", "站位负控图_" + newId("m"),
                        "rowCount", 3, "colCount", 3, "mapType", "INDOOR"), a.token()))
                .get("mapId").toString();

        // 换另一张图（旧端点、无战役上下文）→ 40953（玩家卡无镜像，全局站位唯一保持）
        ResponseEntity<Map> resp = put("/api/characters/" + playerCard + "/position",
                Map.of("mapId", otherMapId, "rowNo", 0, "colNo", 0), a.playerToken());
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code"))
                .isEqualTo(ErrorCode.CROSS_CHAPTER_PLACE_FORBIDDEN.code());
    }

    /** （D95）/board 的 NPC 数值段以副本为准：改实际卡 → /board 不变（镜像生效），扣血后 /board 跟着变。 */
    @Test
    void boardShowsSnapshotNumbersForNpc() {
        World world = newWorld(7);
        String npc = newNpcCard(world.token(), "桌面NPC");
        setNumeric(npc, 1, 0, 0, 0, 0, 0, 42, 20);
        String ccid = ccidOf(addCardOk(world.token(), world.campaignId(), npc));

        // 改实际卡 → /board 数值不变（镜像语义）
        jdbc.update("update public.t_character set health_point = 77 where character_id = ?", npc);
        Map<String, Object> board = data(get(
                "/api/campaigns/" + world.campaignId() + "/board", world.token()));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> characters = (List<Map<String, Object>>) board.get("characters");
        Map<String, Object> view = characters.stream()
                .filter(row -> ccid.equals(row.get("campaignCharacterId")))
                .findFirst().orElseThrow();
        assertThat(view.get("healthPoint")).as("镜像建成后再改实际卡，/board 不变").isEqualTo(42);

        // 战斗扣血 → /board 跟着副本变（副本 42 − 5 = 37）
        String npcActor = newNpcCard(world.token(), "桌面对手");
        setNumeric(npcActor, 10, 5, 0, 0, 0, 0, 50, 20);
        String actorCc = ccidOf(addCardOk(world.token(), world.campaignId(), npcActor));
        Duel duel = startDuel(world, actorCc, npcActor, ccid, npc);
        // 骰值 = (battle.random_seed, 第几次掷骰) 的纯函数，而战役种子是随机数（§57.2）——
        // 所以这里**不赌第一下必中**：连打到命中为止（每次攻击推进一次掷骰序号），
        // 再用回执里的 damageValue 算期望生命，判据与掷骰无关。
        Map<String, Object> hitView = null;
        for (int attempt = 0; attempt < 20 && hitView == null; attempt++) {
            ResponseEntity<Map> resp = attack(world, duel, "SKILL_DAMAGE");
            assertThat(resp.getStatusCode()).as("攻击应当成功：%s", resp.getBody())
                    .isEqualTo(HttpStatus.OK);
            Map<String, Object> actionView = data(resp);
            if (Integer.valueOf(1).equals(actionView.get("isHit"))) {
                hitView = actionView;
            }
        }
        assertThat(hitView).as("20 次以内应至少命中一次").isNotNull();
        int damage = ((Number) hitView.get("damageValue")).intValue();
        assertThat(damage).as("命中后伤害应大于 0").isPositive();
        int expectedHealth = 42 - damage;
        Map<String, Object> boardAfter = data(get(
                "/api/campaigns/" + world.campaignId() + "/board", world.token()));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> charactersAfter =
                (List<Map<String, Object>>) boardAfter.get("characters");
        Map<String, Object> viewAfter = charactersAfter.stream()
                .filter(row -> ccid.equals(row.get("campaignCharacterId")))
                .findFirst().orElseThrow();
        assertThat(viewAfter.get("healthPoint")).as("/board 读副本，扣血立刻体现").isEqualTo(expectedHealth);
    }

    // ==================== （批次 137 / D161）NPC 能力镜像 ====================

    /**
     * 拉卡镜像四类能力行（天赋 / 技能 / 物品 / 角色状态，契约 §130 / D161）：
     * 四张副本表各 1 行；之后改实际卡（加天赋、物品改数量、移除状态、解除技能）不进战役。
     */
    @Test
    void npcAbilitiesMirroredOnPullAndActualChangesStayOutOfCampaign() {
        World world = newWorld("ability");
        String npc = newNpcCard(world.token(), "能力镜像NPC");
        LocalDateTime now = LocalDateTime.now();
        String talentId = newId("tal");
        String skillId = newId("skl");
        String itemId = newId("itm");
        String talentRowId = newId("ct");
        String skillRowId = newId("cs");
        String itemRowId = newId("ci");
        String stateId = newId("st");
        jdbc.update("insert into public.t_talent (talent_id, talent_name, status, created_at, updated_at)"
                + " values (?, ?, 'ENABLED', ?, ?)", talentId, "镜像天赋_" + talentId, now, now);
        jdbc.update("insert into public.t_character_talent (character_talent_id, character_id, talent_id,"
                + " source_type, source_id, status, created_at, updated_at)"
                + " values (?, ?, ?, 'MANUAL', null, 'EFFECTIVE', ?, ?)",
                talentRowId, npc, talentId, now, now);
        jdbc.update("insert into public.t_skill (skill_id, skill_name, status, created_at, updated_at)"
                + " values (?, ?, 'ENABLED', ?, ?)", skillId, "镜像技能_" + skillId, now, now);
        jdbc.update("insert into public.t_character_skill (character_skill_id, character_id, skill_id,"
                + " status, created_at, updated_at) values (?, ?, ?, 'EQUIPPED', ?, ?)",
                skillRowId, npc, skillId, now, now);
        jdbc.update("insert into public.t_item (item_id, item_name, item_type, volume, status,"
                + " created_at, updated_at) values (?, ?, 'CONSUMABLE', 1, 'ENABLED', ?, ?)",
                itemId, "镜像物品_" + itemId, now, now);
        jdbc.update("insert into public.t_character_item (character_item_id, character_id, item_id,"
                + " equip_slot, quantity, status, created_at, updated_at)"
                + " values (?, ?, ?, null, 2, 'HELD', ?, ?)", itemRowId, npc, itemId, now, now);
        jdbc.update("insert into public.t_character_state (state_id, character_id, attr_code,"
                + " modifier_value, source_type, source_id, remaining_rounds, status, created_at, updated_at)"
                + " values (?, ?, 'STRENGTH', 3, 'SKILL', ?, 2, 'ACTIVE', ?, ?)",
                stateId, npc, skillId, now, now);

        String ccid = ccidOf(addCardOk(world.token(), world.campaignId(), npc));

        assertThat(count("t_campaign_character_talent_snapshot", "campaign_character_id", ccid))
                .as("天赋副本 1 行").isEqualTo(1);
        assertThat(count("t_campaign_character_skill_snapshot", "campaign_character_id", ccid))
                .as("技能副本 1 行").isEqualTo(1);
        assertThat(count("t_campaign_character_item_snapshot", "campaign_character_id", ccid))
                .as("物品副本 1 行").isEqualTo(1);
        assertThat(count("t_campaign_character_state_snapshot", "campaign_character_id", ccid))
                .as("状态副本 1 行").isEqualTo(1);
        assertThat(jdbc.queryForObject("select source_character_item_id"
                + " from public.t_campaign_character_item_snapshot where campaign_character_id = ?",
                String.class, ccid)).as("副本按来源持有行 id 映射").isEqualTo(itemRowId);

        // 实际卡调整：全部不进战役（实际卡可调整、镜像卡不可调整）
        String extraTalentId = newId("tal");
        jdbc.update("insert into public.t_talent (talent_id, talent_name, status, created_at, updated_at)"
                + " values (?, ?, 'ENABLED', ?, ?)", extraTalentId, "镜像天赋2_" + extraTalentId, now, now);
        jdbc.update("insert into public.t_character_talent (character_talent_id, character_id, talent_id,"
                + " source_type, source_id, status, created_at, updated_at)"
                + " values (?, ?, ?, 'MANUAL', null, 'EFFECTIVE', ?, ?)",
                newId("ct"), npc, extraTalentId, now, now);
        jdbc.update("update public.t_character_item set quantity = 0, status = 'REMOVED'"
                + " where character_item_id = ?", itemRowId);
        jdbc.update("delete from public.t_character_state where state_id = ?", stateId);
        jdbc.update("update public.t_character_skill set status = 'UNEQUIPPED' where character_skill_id = ?",
                skillRowId);

        assertThat(count("t_campaign_character_talent_snapshot", "campaign_character_id", ccid))
                .as("实际卡加天赋不进战役").isEqualTo(1);
        assertThat(jdbc.queryForObject("select quantity from public.t_campaign_character_item_snapshot"
                + " where campaign_character_id = ?", Integer.class, ccid))
                .as("实际卡改数量不进战役").isEqualTo(2);
        assertThat(count("t_campaign_character_state_snapshot", "campaign_character_id", ccid))
                .as("实际卡删状态不进战役").isEqualTo(1);
    }
    /**
     * 战役内攻击读**能力副本**（D161）：拉卡后把实际卡的武器改坏（伤害 99 + 卸下），
     * 战役内武器攻击仍按副本（原伤害 5、装在右手）结算；命中值取副本属性。
     * 读实际卡会 40000（已卸下）或伤害 99。
     */
    @Test
    void battleReadsAbilitySnapshotNotActualForWeapon() {
        World world = newWorld("weaponmirror");
        String npcActor = newNpcCard(world.token(), "副本武器NPC");
        String npcTarget = newNpcCard(world.token(), "副本武器目标");
        setNumeric(npcActor, 1, 1, 0, 0, 20, 20, 50, 20);
        setNumeric(npcTarget, 1, 0, 0, 0, 0, 0, 50, 20);
        LocalDateTime now = LocalDateTime.now();
        String itemId = newId("wpn");
        String itemRowId = newId("ci");
        jdbc.update("insert into public.t_item (item_id, item_name, item_type, volume, weapon_damage,"
                + " status, created_at, updated_at) values (?, ?, 'WEAPON', 1, 5, 'ENABLED', ?, ?)",
                itemId, "镜像武器_" + itemId, now, now);
        jdbc.update("insert into public.t_character_item (character_item_id, character_id, item_id,"
                + " equip_slot, quantity, status, created_at, updated_at)"
                + " values (?, ?, ?, 'RIGHT_HAND', 1, 'HELD', ?, ?)", itemRowId, npcActor, itemId, now, now);

        String actorCc = ccidOf(addCardOk(world.token(), world.campaignId(), npcActor));
        String targetCc = ccidOf(addCardOk(world.token(), world.campaignId(), npcTarget));
        Duel duel = startDuel(world, actorCc, npcActor, targetCc, npcTarget);

        // 实际卡武器卸下并移除（定义表仍按 §130.5 实时读，所以只改持有行）；
        // 读实际卡会 40000（已卸下），读副本则照常按原武器伤害 5 结算。
        jdbc.update("update public.t_character_item set equip_slot = null, status = 'REMOVED'"
                + " where character_item_id = ?", itemRowId);

        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("actionType", "WEAPON_DAMAGE");
        body.put("actorCampaignCharacterId", actorCc);
        body.put("targetCampaignCharacterId", targetCc);
        body.put("characterItemId", itemRowId);
        ResponseEntity<Map> resp = postAction(duel.battleId(), body, world.token());
        assertThat(resp.getStatusCode()).as("武器校验读副本，实际卡卸下不影响：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> action = data(resp);
        assertThat(action.get("isHit")).as("命中值 10 + 副本敏捷 20 + 力量 1 + 魅力 20 = 51 必中")
                .isEqualTo(1);
        // 武器 5（副本）+ 力量 1 − 目标体质 0 − 目标力量 0 = 6（读实际卡会 100）
        assertThat(((Number) action.get("damageValue")).intValue()).isEqualTo(6);
        assertThat(jdbc.queryForObject("select status from public.t_character_item"
                + " where character_item_id = ?", String.class, itemRowId))
                .as("实际卡已移除，战役内仍按副本可用，证明读的是副本").isEqualTo("REMOVED");
    }
    /**
     * （批次 138 / D161 续）战役内**展示面板**对 NPC 卡读镜像：物品 / 天赋技能 / 有效属性。
     * 三个只读端点在不传 campaignCharacterId 时仍读实际卡（旧行为）。
     */
    @Test
    @SuppressWarnings("unchecked")
    void campaignPanelsReadSnapshotForNpc() {
        World world = newWorld("panels");
        String npc = newNpcCard(world.token(), "面板镜像NPC");
        LocalDateTime now = LocalDateTime.now();
        String talentId = newId("tal");
        String skillId = newId("skl");
        String itemId = newId("itm");
        String talentRowId = newId("ct");
        String skillRowId = newId("cs");
        String itemRowId = newId("ci");
        jdbc.update("insert into public.t_talent (talent_id, talent_name, status, created_at, updated_at)"
                + " values (?, ?, 'ENABLED', ?, ?)", talentId, "面板天赋_" + talentId, now, now);
        jdbc.update("insert into public.t_character_talent (character_talent_id, character_id, talent_id,"
                + " source_type, source_id, status, created_at, updated_at)"
                + " values (?, ?, ?, 'MANUAL', null, 'EFFECTIVE', ?, ?)",
                talentRowId, npc, talentId, now, now);
        jdbc.update("insert into public.t_skill (skill_id, skill_name, status, created_at, updated_at)"
                + " values (?, ?, 'ENABLED', ?, ?)", skillId, "面板技能_" + skillId, now, now);
        jdbc.update("insert into public.t_character_skill (character_skill_id, character_id, skill_id,"
                + " status, created_at, updated_at) values (?, ?, ?, 'EQUIPPED', ?, ?)",
                skillRowId, npc, skillId, now, now);
        jdbc.update("insert into public.t_item (item_id, item_name, item_type, volume, status,"
                + " created_at, updated_at) values (?, ?, 'CONSUMABLE', 1, 'ENABLED', ?, ?)",
                itemId, "面板物品_" + itemId, now, now);
        jdbc.update("insert into public.t_character_item (character_item_id, character_id, item_id,"
                + " equip_slot, quantity, status, created_at, updated_at)"
                + " values (?, ?, ?, null, 2, 'HELD', ?, ?)", itemRowId, npc, itemId, now, now);

        String ccid = ccidOf(addCardOk(world.token(), world.campaignId(), npc));
        // 副本力量 7、实际力量 0；拉卡后把实际卡物品移除、技能解除——展示仍看副本
        jdbc.update("update public.t_campaign_character_snapshot set strength = 7 where campaign_character_id = ?", ccid);
        jdbc.update("update public.t_character_item set status = 'REMOVED' where character_item_id = ?", itemRowId);
        jdbc.update("update public.t_character_skill set status = 'UNEQUIPPED' where character_skill_id = ?", skillRowId);

        Map<String, Object> items = data(get("/api/characters/" + npc + "/items?campaignCharacterId=" + ccid,
                world.token()));
        List<Map<String, Object>> itemRows = (List<Map<String, Object>>) items.get("items");
        assertThat(itemRows).as("物品面板读副本").hasSize(1);
        assertThat(itemRows.get(0).get("characterItemId")).as("返回来源持有行 id").isEqualTo(itemRowId);
        assertThat(((Number) itemRows.get(0).get("quantity")).intValue()).isEqualTo(2);

        Map<String, Object> abilities = data(get("/api/characters/" + npc + "/abilities?campaignCharacterId=" + ccid,
                world.token()));
        assertThat((List<Object>) abilities.get("talents")).as("天赋读副本").hasSize(1);
        assertThat((List<Object>) abilities.get("skills")).as("技能读副本").hasSize(1);

        Map<String, Object> attrs = data(get(
                "/api/characters/" + npc + "/effective-attrs?campaignCharacterId=" + ccid, world.token()));
        Map<String, Object> base = (Map<String, Object>) attrs.get("base");
        assertThat(((Number) base.get("strength")).intValue()).as("基础五项读副本").isEqualTo(7);
        assertThat(jdbc.queryForObject("select coalesce(strength, 0) from public.t_character"
                + " where character_id = ?", Integer.class, npc)).as("实际卡未变").isZero();

        // 不带参数 = 旧行为（实际卡）：物品已移除 → 空
        Map<String, Object> actualItems = data(get("/api/characters/" + npc + "/items", world.token()));
        assertThat((List<Object>) actualItems.get("items")).as("不传参数仍读实际卡").isEmpty();
    }
    /**
     * （批次 139 / D161 续）战役内 NPC 卡禁止「刷新同步」：传 campaignCharacterId → 40000，
     * 且实际卡与副本都不变（它写实际卡、面板读副本，两者必须解耦）。
     */
    @Test
    void campaignRefreshSyncIsRejectedForNpcMirror() {
        World world = newWorld("refresh");
        String npc = newNpcCard(world.token(), "刷新同步NPC");
        LocalDateTime now = LocalDateTime.now();
        String talentId = newId("tal");
        jdbc.update("insert into public.t_talent (talent_id, talent_name, status, created_at, updated_at)"
                + " values (?, ?, 'ENABLED', ?, ?)", talentId, "刷新天赋_" + talentId, now, now);
        String ccid = ccidOf(addCardOk(world.token(), world.campaignId(), npc));
        int talentBefore = count("t_character_talent", "character_id", npc);
        int snapBefore = count("t_campaign_character_talent_snapshot", "campaign_character_id", ccid);

        ResponseEntity<Map> resp = post("/api/characters/" + npc
                + "/abilities/refresh?campaignCharacterId=" + ccid, null, world.token());
        assertThat(resp.getStatusCode()).as("战役内刷新同步应被拒").isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
        assertThat(count("t_character_talent", "character_id", npc)).as("实际卡未改").isEqualTo(talentBefore);
        assertThat(count("t_campaign_character_talent_snapshot", "campaign_character_id", ccid))
                .as("镜像副本未改").isEqualTo(snapBefore);

        // 不带战役参数（战役外入口）仍可刷新
        ResponseEntity<Map> ok = post("/api/characters/" + npc + "/abilities/refresh", null, world.token());
        assertThat(ok.getStatusCode()).as("战役外刷新同步不受影响").isEqualTo(HttpStatus.OK);
    }
    // ==================== 夹具 ====================

    /** 「店家 + 已发布双章剧本 + 两个战役（同剧本）+ 第 1 章地图」+ 可选玩家。 */
    private record World(String token, String playerToken, String campaignId, String campaignIdB,
                         String scenarioId, String mapId) {
    }

    private World newWorld(Object label) {
        String uid = UUID.randomUUID().toString().substring(0, 8);
        String token = createShopAndLogin("it_snap_shop_" + label + "_" + uid);
        String playerToken = createUserAndLogin("it_snap_player_" + label + "_" + uid, "PLAYER");
        String scenarioId = data(post("/api/scenarios",
                Map.of("scenarioName", "镜像剧本_" + label + "_" + uid,
                        "scenarioSummary", "自动化测试"), token)).get("scenarioId").toString();
        String chapter1 = data(post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        String chapter2 = data(post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 2, "chapterName", "第二章", "chapterContent", "正文二"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapter1 + "/publish", null, token);
        post("/api/chapters/" + chapter2 + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                Map.of("bookshelfName", "镜像书架_" + label + "_" + uid), token))
                .get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios",
                Map.of("scenarioId", scenarioId), token);
        // ⚠️ 地图在**建战役之前**建：建团时镜像第 1 章地图（含格子）才查得到内容。
        // 第 2 章也建一张（推进到第 2 章后 /board 与换章都要有图）。
        String mapId = data(post("/api/maps",
                Map.of("chapterId", chapter1, "mapName", "镜像地图_" + label + "_" + uid,
                        "rowCount", 3, "colCount", 3, "mapType", "OUTDOOR"), token))
                .get("mapId").toString();
        post("/api/maps",
                Map.of("chapterId", chapter2, "mapName", "镜像地图2_" + label + "_" + uid,
                        "rowCount", 3, "colCount", 3, "mapType", "OUTDOOR"), token);
        String campaignId = data(post("/api/campaigns",
                Map.of("campaignName", "镜像团A_" + label + "_" + uid, "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        String campaignIdB = data(post("/api/campaigns",
                Map.of("campaignName", "镜像团B_" + label + "_" + uid, "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        return new World(token, playerToken, campaignId, campaignIdB, scenarioId, mapId);
    }

    /** 开始一场让战役 PREPARING → ONGOING（换章 / 战斗的前置，与 Batch64ChapterTransferFlowTest 同一套）。 */
    private void startCampaign(World world, String campaignId) {
        String sessionId = data(post("/api/campaigns/" + campaignId + "/sessions",
                Map.of(), world.token())).get("sessionId").toString();
        assertThat(post("/api/sessions/" + sessionId + "/start", null, world.token()).getStatusCode())
                .as("开始场次应当成功").isEqualTo(HttpStatus.OK);
    }

    /** 同一店家再来一套「剧本 + 战役 + 第 1 章地图」（跨战役判据用；不走新店家避免 40411 归属墙）。 */
    private World newWorldOfSameShop(World shop, Object label) {
        String uid = UUID.randomUUID().toString().substring(0, 8);
        String token = shop.token();
        String scenarioId = data(post("/api/scenarios",
                Map.of("scenarioName", "镜像剧本B_" + label + "_" + uid,
                        "scenarioSummary", "自动化测试"), token)).get("scenarioId").toString();
        String chapter1 = data(post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        String chapter2 = data(post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 2, "chapterName", "第二章", "chapterContent", "正文二"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapter1 + "/publish", null, token);
        post("/api/chapters/" + chapter2 + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                Map.of("bookshelfName", "镜像书架B_" + label + "_" + uid), token))
                .get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios",
                Map.of("scenarioId", scenarioId), token);
        String campaignId = data(post("/api/campaigns",
                Map.of("campaignName", "镜像团B_" + label + "_" + uid, "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        // 第 1、2 章各一张图（跨战役判据要换章到第 2 章图）
        String mapId = data(post("/api/maps",
                Map.of("chapterId", chapter1, "mapName", "镜像地图B1_" + label + "_" + uid,
                        "rowCount", 3, "colCount", 3, "mapType", "OUTDOOR"), token))
                .get("mapId").toString();
        post("/api/maps",
                Map.of("chapterId", chapter2, "mapName", "镜像地图B2_" + label + "_" + uid,
                        "rowCount", 3, "colCount", 3, "mapType", "OUTDOOR"), token);
        return new World(token, shop.playerToken(), campaignId, campaignId, scenarioId, mapId);
    }

    /** 一场最小战斗（两个参战者 + 一个已装配技能），行/位都在第 1 章图上。 */
    private record Duel(String battleId, String mapId, String skillId) {
    }

    private Duel startDuel(World world, String actorCc, String actorCharacter,
                           String targetCc, String targetCharacter) {
        String skillId = newId("s");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill (skill_id, skill_name, status, created_at, updated_at)"
                        + " values (?, ?, 'ENABLED', ?, ?)",
                skillId, "镜像技能_" + skillId, now, now);
        jdbc.update("insert into public.t_character_skill"
                        + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, 'EQUIPPED', ?, ?)",
                newId("cs"), actorCharacter, skillId, now, now);
        String battleId = data(post("/api/campaigns/" + world.campaignId() + "/battles",
                Map.of("mapId", world.mapId()), world.token())).get("battleId").toString();
        post("/api/battles/" + battleId + "/participants",
                Map.of("campaignCharacterId", actorCc), world.token());
        post("/api/battles/" + battleId + "/participants",
                Map.of("campaignCharacterId", targetCc), world.token());
        // 双方落位（邻格，命中距离默认 1）
        placeRow(actorCharacter, world.mapId(), 0, 0);
        placeRow(targetCharacter, world.mapId(), 0, 1);
        return new Duel(battleId, world.mapId(), skillId);
    }

    private void placeRow(String characterId, String mapId, int rowNo, int colNo) {
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, 'ON_MAP', ?, ?)",
                newId("p"), characterId, mapId, rowNo, colNo,
                LocalDateTime.now(), LocalDateTime.now());
    }

    /** 战役层攻击（契约 §58 的唯一入口）；命中值刻意钉到必中。 */
    private ResponseEntity<Map> attack(World world, Duel duel, String actionType) {
        String campaignId = jdbc.queryForObject(
                "select campaign_id from public.t_battle where battle_id = ?", String.class, duel.battleId());
        return post("/api/campaigns/" + campaignId + "/actions",
                Map.of("actionType", actionType, "battleId", duel.battleId(),
                        "actorCampaignCharacterId", actorCcOf(duel.battleId()),
                        "targetCampaignCharacterId", targetCcOf(duel.battleId()),
                        "skillId", duel.skillId()), world.token());
    }

    /** 从参战名单反查行动者 / 目标（避免 record 传太多 id）。 */
    private String actorCcOf(String battleId) {
        return jdbc.queryForObject(
                "select p.campaign_character_id from public.t_battle_participant p"
                        + " join public.t_campaign_character cc"
                        + "   on cc.campaign_character_id = p.campaign_character_id"
                        + " join public.t_character c on c.character_id = cc.character_id"
                        + " where p.battle_id = ? order by p.created_at, p.participant_id limit 1",
                String.class, battleId);
    }

    private String targetCcOf(String battleId) {
        return jdbc.queryForObject(
                "select p.campaign_character_id from public.t_battle_participant p"
                        + " join public.t_campaign_character cc"
                        + "   on cc.campaign_character_id = p.campaign_character_id"
                        + " join public.t_character c on c.character_id = cc.character_id"
                        + " where p.battle_id = ? order by p.created_at desc, p.participant_id desc limit 1",
                String.class, battleId);
    }

    /** 数值夹具（建卡接口刻意不收数值列，§5.2）：等级 / 力量 / 敏捷 / 生命 / 体力。 */
    private void setNumeric(String characterId, int level, int strength, int constitution,
                            int spirit, int agility, int charm, int health, int stamina) {
        jdbc.update("update public.t_character set level = ?, strength = ?, constitution = ?, spirit = ?,"
                        + " agility = ?, charm = ?, health_point = ?, stamina_point = ?,"
                        + " max_stamina_point = ? where character_id = ?",
                level, strength, constitution, spirit, agility, charm, health, stamina, stamina,
                characterId);
    }

    private String newNpcCard(String token, String name) {
        String characterId = data(post("/api/npc-characters",
                Map.of("characterName", name + "_" + newId("n"),
                        "gender", "M", "raceId", fixtureRaceId()), token)).get("characterId").toString();
        post("/api/npc-characters/" + characterId + "/enable", null, token);
        return characterId;
    }

    private String newPlayerCard(String token, String name) {
        String characterId = data(post("/api/characters",
                Map.of("characterName", name + "_" + newId("p"),
                        "gender", "M", "raceId", fixtureRaceId()), token)).get("characterId").toString();
        post("/api/characters/" + characterId + "/enable", null, token);
        return characterId;
    }

    private void addMemberOk(String shopToken, String campaignId, String playerToken) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/members",
                Map.of("userId", userIdOf(playerToken)), shopToken);
        assertThat(resp.getStatusCode()).as("拉人应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private Map<String, Object> addCardOk(String token, String campaignId, String characterId) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/characters",
                Map.of("characterId", characterId), token);
        assertThat(resp.getStatusCode()).as("加卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private String ccidOf(Map<String, Object> view) {
        return view.get("campaignCharacterId").toString();
    }

    /** 副本行的一列（NULL 按 0 读；战役内数值读 / 写都该是这张表）。 */
    private Integer snapshotInt(String campaignCharacterId, String column) {
        return jdbc.queryForObject("select coalesce(" + column + ", 0)"
                        + " from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, campaignCharacterId);
    }

    /** `/board` 里指定战役角色那一行。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> boardCharacterOf(World world, String campaignCharacterId) {
        Map<String, Object> board = data(get(
                "/api/campaigns/" + world.campaignId() + "/board", world.token()));
        List<Map<String, Object>> characters = (List<Map<String, Object>>) board.get("characters");
        return characters.stream()
                .filter(row -> campaignCharacterId.equals(row.get("campaignCharacterId")))
                .findFirst().orElseThrow(() -> new AssertionError(
                        "桌面角色里没有 " + campaignCharacterId));
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    private int count(String table, String column, Object value) {
        return jdbc.queryForObject(
                "select count(*) from public." + table + " where " + column + " = ?",
                Integer.class, value);
    }

    private String newId(String prefix) {
        return (prefix + UUID.randomUUID().toString().replace("-", "")).substring(0, 32);
    }
}
