package com.flyfish.prd;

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
 * （D65 / D66 → 批次 84 改口径，契约 §81 / 业务规则 §37）**经验到账只累加** + 视图派生字段 + 手动升级入口的端到端测试。
 *
 * # 批次 84 的改口径
 *
 * 旧口径「经验到账即自动升级、可连升多级」（业务规则 §4.1 2026-10-24 条）**已废止**：
 * {@code CharacterProgressService#applyExperience} / {@code CampaignSnapshotManager#applyExperience}
 * 现在**只累加 `exp` / `profession_exp`**——等级不变、`levelsGained` / `professionLevelsGained` 恒 0、
 * 不重算上限、不发放属性点。升级改由 {@code CharacterGrowthFlowTest} 覆盖的手动升级端点触发。
 *
 * # 每个用例保护哪一条
 *
 * | 用例 | 口径 |
 * |---|---|
 * | 经验到账不升级（角色轨 / 职业轨 / 两轨同值） | §81.1：只累加、等级不变、回执恒 0 |
 * | 大额经验 / 表外曲线 / 空曲线 / 停用曲线 | §81.1：到账入口不再判定升级，旧曲线边界只影响手动升级 |
 * | 到账不重算上限、不动当前值与属性 | §81.1 + §4.2 |
 * | 补发校验 / 回执 / 日志 | §45.3 ② / §45.6 / §81.1：`amount ≤ 0` → 40000、前后等级恒相同 |
 * | 战斗结算只累加 | §81.1：`BATTLE_EXP_GRANT` 回执等级不变 |
 * | 视图 3 个派生字段 | §45.3 ①：`attrCap = level×10`、`expToNextLevel = 100×level`、`professionExpToNextLevel` |
 * | 手动升级是唯一的等级变化入口 | §81.1：补 100 经验后点升级才到 2 级（两轨各 +1） |
 *
 * # 夹具纪律
 *
 * 建卡走真实接口（能带等级 + 五属性 + 职业）；战役角色卡与职业曲线**直接落库**——前者没有面向
 * 「造一张已在战役里的卡」的测试入口，后者的维护端点不在本类关心范围内（另见
 * {@code ProfessionCurveFlowTest}）。所有属性取 `3 / 2 / 2 / 2 / 1`（合计 = 自由分配 10 点，无种族值），
 * 所以创建时 `max_health_point = 21`（体质 2×10 + 等级 1）、`max_spirit_point = 21`、
 * `max_stamina_point = 1×2 + 2 = 4`（批次 96 契约 §89 起生命 / 精神上限改用新公式）。
 */
class LevelUpFlowTest extends AbstractApiTest {

    // ==================== 角色轨：经验只累加（§81.1） ====================

    /** 99 → 再补 1 → 累计 100：两次数值都只是累加，**等级恒 1、升级级数恒 0**。 */
    @Test
    void roleExpAccumulatesWithoutLevelUp() {
        World world = newWorld();
        String characterId = createNpcWithNumbers(world.token(), "边界卡");
        String cc = campaignCharacter(world.campaignId(), characterId);

        Map<String, Object> first = data(adjust(world, cc, 99));
        assertThat(first.get("expAwarded")).as("§45.6：恒等于 amount").isEqualTo(99);
        assertThat(first.get("expNow")).isEqualTo(99);
        assertThat(first.get("levelAfter")).as("经验到账不再升级（批次 84）").isEqualTo(1);
        assertThat(first.get("levelsGained")).isEqualTo(0);

        Map<String, Object> second = data(adjust(world, cc, 1));
        assertThat(second.get("expNow")).as("经验只累加、不扣减").isEqualTo(100);
        assertThat(second.get("levelAfter")).as("100 经验也不再自动升级").isEqualTo(1);
        assertThat(second.get("levelsGained")).isEqualTo(0);
        assertThat(expOf(characterId)).isEqualTo(100);
        assertThat(levelOf(characterId)).as("等级一个字段都不写").isEqualTo(1);
    }

    /** 大额经验（1,000,000）：只累加，不再一次连升多级。 */
    @Test
    void roleExpAccumulatesLargeAmountWithoutLevelUp() {
        World world = newWorld();
        String characterId = createNpcWithNumbers(world.token(), "无限升级卡");

        Map<String, Object> result = data(adjust(world, campaignCharacter(world.campaignId(), characterId),
                1_000_000));

        assertThat(result.get("expNow")).isEqualTo(1_000_000);
        assertThat(result.get("levelAfter")).as("旧口径的 141 级不再产生").isEqualTo(1);
        assertThat(result.get("levelsGained")).isEqualTo(0);
        assertThat(levelOf(characterId)).isEqualTo(1);
    }

    // ==================== 职业轨：经验也只累加（§81.1） ====================

    /** 曲线 {1:100, 2:200}：两轨经验同值累加；职业等级仍 NULL、回执恒 0。 */
    @Test
    void professionExpAccumulatesWithoutLevelUp() {
        World world = newWorld();
        String professionId = newProfession("成长职业");
        curveRow(professionId, 1, 100, "ENABLED");
        curveRow(professionId, 2, 200, "ENABLED");
        String characterId = createNpcWithNumbers(world.token(), "双轨卡", professionId);

        Map<String, Object> result = data(adjust(world, campaignCharacter(world.campaignId(), characterId), 300));

        assertThat(result.get("levelAfter")).as("角色轨不再自动升级").isEqualTo(1);
        assertThat(result.get("professionLevelAfter")).as("职业轨不再自动升级（等级原为 NULL，一个字段都不写）").isNull();
        assertThat(result.get("professionLevelsGained")).isEqualTo(0);
        assertThat(professionExpOf(characterId)).as("职业经验与角色经验同值").isEqualTo(300);
        assertThat(professionLevelOf(characterId)).as("职业等级一个字段都不写").isNull();
    }

    /** 曲线表外（短曲线）：也不自动升级；经验照常累加。 */
    @Test
    void professionCurveBeyondTableDoesNotLevelUpAutomatically() {
        World world = newWorld();
        String professionId = newProfession("短曲线职业");
        curveRow(professionId, 1, 100, "ENABLED");
        curveRow(professionId, 2, 100, "ENABLED");
        String characterId = createNpcWithNumbers(world.token(), "表外卡", professionId);

        Map<String, Object> result = data(adjust(world, campaignCharacter(world.campaignId(), characterId), 350));

        assertThat(result.get("professionLevelAfter")).as("等级原为 NULL、到账不写").isNull();
        assertThat(result.get("professionLevelsGained")).isEqualTo(0);
        assertThat(professionExpOf(characterId)).isEqualTo(350);
        assertThat(professionLevelOf(characterId)).isNull();
    }

    /** 曲线表**没有任何启用行**：职业轨不升（不报错），经验照常累加；视图派生字段为 null。 */
    @Test
    void professionWithNoCurveAccumulatesButDoesNotLevel() {
        World world = newWorld();
        String professionId = newProfession("无曲线职业");
        String characterId = createNpcWithNumbers(world.token(), "无曲线卡", professionId);

        Map<String, Object> result = data(adjust(world, campaignCharacter(world.campaignId(), characterId), 300));

        assertThat(result.get("levelAfter")).isEqualTo(1);
        assertThat(result.get("professionLevelAfter")).as("等级原为 NULL、到账不写").isNull();
        assertThat(result.get("professionLevelsGained")).isEqualTo(0);
        assertThat(professionExpOf(characterId)).as("经验照常累加").isEqualTo(300);
        assertThat(professionLevelOf(characterId)).as("等级一个字段都不写").isNull();
        assertThat(viewOf(world.token(), characterId).get("professionExpToNextLevel"))
                .as("曲线表空 → 到下一级所需按 0 读（§88.2：无职业 / 曲线缺失 → 0）").isEqualTo(0);
    }

    /** 曲线只读**启用行**：只有停用行时等价于曲线为空（职业等级保持 NULL）。 */
    @Test
    void disabledCurveRowsDoNotCauseLevelUp() {
        World world = newWorld();
        String professionId = newProfession("停用曲线职业");
        curveRow(professionId, 1, 100, "DISABLED");
        String characterId = createNpcWithNumbers(world.token(), "停用曲线卡", professionId);

        Map<String, Object> result = data(adjust(world, campaignCharacter(world.campaignId(), characterId), 300));

        assertThat(result.get("professionLevelAfter")).as("等级原为 NULL、到账不写").isNull();
        assertThat(result.get("professionLevelsGained")).isEqualTo(0);
        assertThat(professionLevelOf(characterId)).isNull();
    }

    /** 无职业：职业字段保持原样（NULL），角色轨经验照常累加。 */
    @Test
    void noProfessionLeavesProfessionFieldsNull() {
        World world = newWorld();
        String characterId = createNpcWithNumbers(world.token(), "无职业卡");

        Map<String, Object> result = data(adjust(world, campaignCharacter(world.campaignId(), characterId), 300));

        assertThat(result.get("levelAfter")).isEqualTo(1);
        assertThat(result.get("professionLevelAfter")).isNull();
        assertThat(result.get("professionLevelsGained")).isNull();
        assertThat(professionExpOf(characterId)).as("无职业不拿职业经验").isNull();
        assertThat(professionLevelOf(characterId)).isNull();
    }

    /** 两轨独立：无论职业曲线门槛高低，到账入口都只累加同一数值、两轨等级都不动。 */
    @Test
    void twoTracksAccumulateIndependentlyWithoutLeveling() {
        World world = newWorld();
        String professionId = newProfession("高门槛职业");
        curveRow(professionId, 1, 500, "ENABLED");
        String characterId = createNpcWithNumbers(world.token(), "独立两轨卡", professionId);

        Map<String, Object> result = data(adjust(world, campaignCharacter(world.campaignId(), characterId), 300));

        assertThat(result.get("levelAfter")).isEqualTo(1);
        assertThat(result.get("professionLevelAfter")).as("等级原为 NULL、到账不写").isNull();
        assertThat(professionExpOf(characterId)).isEqualTo(300);
        assertThat(levelOf(characterId)).isEqualTo(1);
    }

    // ==================== 到账副作用：什么都不动（§81.1 / §4.2） ====================

    /**
     * 经验到账**不重算上限、不动当前值、不涨属性、不发属性点**：
     * 补 300 后等级仍 1，上限仍是创建时的 21 / 21 / 4，当前值仍是 21 / 21 / 4，五项属性不变
     * （批次 96 契约 §89：生命 / 精神上限 = 体质 / 精神 ×10 + 等级）。
     */
    @Test
    void experienceAwardDoesNotRecomputeCapsOrAttributes() {
        World world = newWorld();
        String characterId = createNpcWithNumbers(world.token(), "上限卡");
        assertThat(maxStaminaOf(characterId)).as("创建口径：1×2 + 2").isEqualTo(4);
        assertThat(staminaOf(characterId)).isEqualTo(4);

        data(adjust(world, campaignCharacter(world.campaignId(), characterId), 300));

        assertThat(levelOf(characterId)).isEqualTo(1);
        assertThat(maxHealthOf(characterId)).as("到账不重算上限（建卡 2×10 + 1 = 21）").isEqualTo(21);
        assertThat(maxSpiritOf(characterId)).isEqualTo(21);
        assertThat(maxStaminaOf(characterId)).isEqualTo(4);

        assertThat(healthOf(characterId)).as("当前值一律不变").isEqualTo(21);
        assertThat(spiritPointOf(characterId)).isEqualTo(21);
        assertThat(staminaOf(characterId)).isEqualTo(4);

        assertThat(strengthOf(characterId)).as("到账不涨属性").isEqualTo(3);
        assertThat(constitutionOf(characterId)).isEqualTo(2);
        assertThat(spiritOf(characterId)).isEqualTo(2);
        assertThat(agilityOf(characterId)).isEqualTo(2);
        assertThat(charmOf(characterId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select attr_point from public.t_character where character_id = ?",
                Integer.class, characterId)).as("到账不发属性点（建卡结转 10 − 已分配 10 = 0，批次 107）").isEqualTo(0);
    }

    /** 没升级就**不碰上限**：补 50 停在 1 级，体力上限仍是 4。 */
    @Test
    void noLevelUpLeavesCapsUntouched() {
        World world = newWorld();
        String characterId = createNpcWithNumbers(world.token(), "不升级卡");

        data(adjust(world, campaignCharacter(world.campaignId(), characterId), 50));

        assertThat(levelOf(characterId)).isEqualTo(1);
        assertThat(maxStaminaOf(characterId)).isEqualTo(4);
        assertThat(staminaOf(characterId)).isEqualTo(4);
    }

    // ==================== 手动补发：校验 / 回执 / 日志（§45.3 / §45.6 / §81.1） ====================

    /** `amount` 必须是 **> 0 的整数**：缺失 / 0 / 负数 / 非整数 → `40000`，且经验一个字不改。 */
    @Test
    void adjustRejectsZeroNegativeAndNonIntegerAmounts() {
        World world = newWorld();
        String characterId = createNpcWithNumbers(world.token(), "校验卡");
        String cc = campaignCharacter(world.campaignId(), characterId);
        // 建卡不写经验（库里是 NULL，而「NULL」与「0 经验」是两回事）——先垫成 0，
        // 后面才能用「读回来仍是 0」证明被拒的补发没有改动经验。
        jdbc.update("update public.t_character set exp = 0 where character_id = ?", characterId);

        assertCode(adjustRaw(world, cc, null), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(adjustRaw(world, cc, 0), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(adjustRaw(world, cc, -1), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(adjustRaw(world, cc, -100), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(adjustRaw(world, cc, "abc"), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(adjustRaw(world, cc, 1.5), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        assertThat(expOf(characterId)).as("被拒的补发不改经验").isEqualTo(0);
        assertThat(levelOf(characterId)).as("被拒的补发不改等级").isEqualTo(1);
    }

    /** 回执等级四项恒「不变」+ 操作日志 `detail` 前后等级相同（§81.1）。 */
    @Test
    void adjustResponseAndLogExposeUnchangedLevelFields() {
        World world = newWorld();
        String professionId = newProfession("日志职业");
        curveRow(professionId, 1, 100, "ENABLED");
        curveRow(professionId, 2, 200, "ENABLED");
        String characterId = createNpcWithNumbers(world.token(), "日志卡", professionId);
        String cc = campaignCharacter(world.campaignId(), characterId);

        Map<String, Object> result = data(post("/api/campaigns/" + world.campaignId()
                + "/characters/" + cc + "/exp", body("amount", 300, "reason", "到账验证"), world.token()));

        assertThat(result.get("expAwarded")).isEqualTo(300);
        assertThat(result.get("expNow")).isEqualTo(300);
        assertThat(result.get("levelAfter")).as("到账不升级").isEqualTo(1);
        assertThat(result.get("levelsGained")).isEqualTo(0);
        assertThat(result.get("professionLevelAfter")).as("职业轨也不升级（等级原为 NULL）").isNull();
        assertThat(result.get("professionLevelsGained")).isEqualTo(0);

        assertThat(lastLogDetail("CHAR_EXP_ADJUST", cc))
                .contains("\"amount\":300")
                .contains("\"reason\":\"到账验证\"")
                .contains("\"expBefore\":0")
                .contains("\"expAfter\":300")
                .contains("\"levelBefore\":1")
                .contains("\"levelAfter\":1")
                // 职业等级 NULL 按 0 读（批次 95 / §88.2 第 3 条，原按 1）
                .contains("\"professionLevelBefore\":0")
                .contains("\"professionLevelAfter\":null");
    }

    // ==================== 战斗结算入口（§81.1：也只累加） ====================

    /** 战斗结算只累加经验：NPC 经验 95 + 胜利 15 = 110 → 等级仍 1，回执等级不变。 */
    @Test
    void battleSettlementAccumulatesExperienceWithoutLevelUp() {
        World world = newWorld();
        String npcCharacter = createNpcWithNumbers(world.token(), "战斗升级 NPC");
        String otherNpcCharacter = createNpcWithNumbers(world.token(), "战斗陪练 NPC");
        String npcCc = campaignCharacter(world.campaignId(), npcCharacter);
        String otherCc = campaignCharacter(world.campaignId(), otherNpcCharacter);
        jdbc.update("update public.t_character set exp = 95 where character_id = ?", npcCharacter);
        String battleId = startBattle(world, 3801);
        addParticipant(world, battleId, npcCc);
        addParticipant(world, battleId, otherCc);

        Map<String, Object> finished = data(post("/api/battles/" + battleId + "/finish",
                body("result", "NPC_WIN"), world.token()));

        Map<String, Object> award = awardOf(finished, npcCc);
        assertThat(award.get("expAwarded")).isEqualTo(15);
        assertThat(award.get("expNow")).as("95 + 15").isEqualTo(110);
        assertThat(award.get("levelAfter")).as("到账不再升级").isEqualTo(1);
        assertThat(award.get("levelsGained")).isEqualTo(0);
        assertThat(award.get("professionLevelAfter")).isNull();
        assertThat(levelOf(npcCharacter)).as("等级一个字段都不写").isEqualTo(1);
        assertThat(expOf(npcCharacter)).isEqualTo(110);
        // 战斗结算日志同样保留两轨前后等级（批次 84 起恒相同）
        assertThat(lastLogDetail("BATTLE_EXP_GRANT", npcCharacter))
                .contains("\"expAfter\":110")
                .contains("\"levelBefore\":1")
                .contains("\"levelAfter\":1");
        // 陪练同样结算（0 经验 + 15），等级也不变
        assertThat(awardOf(finished, otherCc).get("levelsGained")).isEqualTo(0);
    }

    /**
     * 战斗结算的 `expAwarded = 0`：等级差修正把经验压到 0 时**什么都不写**（契约 §81.1 /
     * 旧 §45.2 的「amount = 0 不写噪声」继续有效）。
     *
     * 构造：NPC 6 级、经验 600；对手玩家 1 级；结果 `PLAYER_WIN` → NPC 负 5 + clamp(1 − 6, ±5) = **0**。
     */
    @Test
    void battleZeroAwardDoesNotWriteAnything() {
        World world = newWorld();
        String npcCharacter = createNpcWithNumbers(world.token(), "零经验 NPC");
        jdbc.update("update public.t_character set level = 6, exp = 600 where character_id = ?", npcCharacter);
        String playerToken = createUserAndLogin("it_b38_player_" + suffix, Roles.PLAYER);
        String playerCharacter = data(post("/api/characters",
                body("characterName", "零经验玩家_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), playerToken))
                .get("characterId").toString();
        String npcCc = campaignCharacter(world.campaignId(), npcCharacter);
        String playerCc = campaignCharacter(world.campaignId(), playerCharacter);
        String battleId = startBattle(world, 3802);
        addParticipant(world, battleId, npcCc);
        addParticipant(world, battleId, playerCc);

        Map<String, Object> finished = data(post("/api/battles/" + battleId + "/finish",
                body("result", "PLAYER_WIN"), world.token()));

        Map<String, Object> npcAward = awardOf(finished, npcCc);
        assertThat(npcAward.get("expAwarded")).as("负 5 + clamp(1 − 6, ±5) = 0").isEqualTo(0);
        assertThat(npcAward.get("expNow")).as("经验一个字段都不写").isEqualTo(600);
        assertThat(npcAward.get("levelAfter")).as("等级不变").isEqualTo(6);
        assertThat(npcAward.get("levelsGained")).isEqualTo(0);
        assertThat(levelOf(npcCharacter)).isEqualTo(6);
        assertThat(expOf(npcCharacter)).isEqualTo(600);
        // 玩家侧照常结算：胜 15 + clamp(6 − 1, ±5) = 20
        assertThat(awardOf(finished, playerCc).get("expAwarded")).isEqualTo(20);
    }

    // ==================== 视图派生字段（契约 §45.3 ①） ====================

    /** 视图派生字段只看等级列：补经验不改变它们；改等级列后两个值立刻跟着变。 */
    @Test
    void viewExposesAttrCapAndRoleExpToNextLevel() {
        World world = newWorld();
        String characterId = createNpcWithNumbers(world.token(), "视图卡");

        Map<String, Object> before = viewOf(world.token(), characterId);
        assertThat(before.get("level")).isEqualTo(1);
        assertThat(before.get("attrCap")).isEqualTo(10);
        assertThat(before.get("expToNextLevel")).isEqualTo(100);
        assertThat(before.get("professionExpToNextLevel")).as("无职业 → 0（§88.2）").isEqualTo(0);

        data(adjust(world, campaignCharacter(world.campaignId(), characterId), 150));

        Map<String, Object> afterAward = viewOf(world.token(), characterId);
        assertThat(afterAward.get("level")).as("到账不升级，派生字段也不变").isEqualTo(1);
        assertThat(afterAward.get("attrCap")).isEqualTo(10);
        assertThat(afterAward.get("expToNextLevel")).isEqualTo(100);

        // 视图派生字段直接由等级列计算（等级现在只由手动升级端点改；这里直接改列验证公式）
        setLevel(characterId, 2);
        Map<String, Object> afterLevel = viewOf(world.token(), characterId);
        assertThat(afterLevel.get("attrCap")).as("2 × 10").isEqualTo(20);
        assertThat(afterLevel.get("expToNextLevel")).as("2 × 100").isEqualTo(200);
    }

    /**
     * 等级未初始化（建卡没给数值）：视图里的等级与三个派生字段都按 **0** 读
     * （批次 95 / 契约 §88.2：空值按 0，不再返回 `null`、也不瞎猜成 1 级）。
     */
    @Test
    void viewDerivedLevelFieldsAreZeroWhenLevelIsNull() {
        World world = newWorld();
        String characterId = data(post("/api/npc-characters",
                body("characterName", "无数值卡_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), world.token()))
                .get("characterId").toString();

        Map<String, Object> view = viewOf(world.token(), characterId);
        assertThat(view.get("level")).isEqualTo(0);
        assertThat(view.get("attrCap")).as("等级 0 × 10").isEqualTo(0);
        assertThat(view.get("expToNextLevel")).as("100 × 等级 0").isEqualTo(0);
        assertThat(view.get("professionExpToNextLevel")).isEqualTo(0);
    }

    /**
     * 职业轨「到下一级所需」的取行规则（§45.3 ① / §45.5 ③）：
     * 曲线 {1:100, 3:300}——**职业等级 NULL 按 0 读（批次 95 / §88.2 第 3 条）→ 低于最小行 → 沿用最后一行 300**；
     * 2 级取「≤2 的最大行」= 100；3 级取 300；表外（7 级）仍取最后一行 = 300。
     */
    @Test
    void viewProfessionExpToNextLevelFollowsCurveIncludingGapsAndBeyondTable() {
        World world = newWorld();
        String professionId = newProfession("视图曲线职业");
        curveRow(professionId, 1, 100, "ENABLED");
        curveRow(professionId, 3, 300, "ENABLED");
        String characterId = createNpcWithNumbers(world.token(), "视图曲线卡", professionId);

        assertThat(viewOf(world.token(), characterId).get("professionExpToNextLevel"))
                .as("职业等级 NULL 按 0 读 → 低于最小行，沿用最后一行 300").isEqualTo(300);

        setProfessionLevel(characterId, 2);
        assertThat(viewOf(world.token(), characterId).get("professionExpToNextLevel"))
                .as("2 级缺行 → ≤2 的最大行（第 1 行）").isEqualTo(100);

        setProfessionLevel(characterId, 3);
        assertThat(viewOf(world.token(), characterId).get("professionExpToNextLevel")).isEqualTo(300);

        setProfessionLevel(characterId, 7);
        assertThat(viewOf(world.token(), characterId).get("professionExpToNextLevel"))
                .as("超出表内最大行 → 沿用最后一行").isEqualTo(300);
    }

    // ==================== 手动升级是唯一的等级变化入口（§81.1） ====================

    /** 补 100 经验等级不动；点一次手动升级才 +1 级（两轨都达门槛时各 +1）。 */
    @Test
    void manualLevelUpIsTheOnlyWayToChangeLevel() {
        World world = newWorld();
        String professionId = newProfession("手动升级职业");
        curveRow(professionId, 1, 100, "ENABLED");
        String characterId = createNpcWithNumbers(world.token(), "手动升级卡", professionId);
        String cc = campaignCharacter(world.campaignId(), characterId);

        data(adjust(world, cc, 100));
        assertThat(levelOf(characterId)).as("到账不升级").isEqualTo(1);
        assertThat(professionLevelOf(characterId)).isNull();

        data(levelUp(world, cc));

        assertThat(levelOf(characterId)).isEqualTo(2);
        assertThat(expOf(characterId)).as("升级不扣经验").isEqualTo(100);
        assertThat(maxStaminaOf(characterId)).as("2×2 + 敏捷 2").isEqualTo(6);
    }

    /** 职业轨升级走手动端点：曲线门槛满足时点一次 → `profession_level + 1`（且不发放属性点）。 */
    @Test
    void manualLevelUpDrivesProfessionTrackFromCurve() {
        World world = newWorld();
        String professionId = newProfession("手动职业轨");
        curveRow(professionId, 1, 100, "ENABLED");
        String characterId = createNpcWithNumbers(world.token(), "手动职业卡", professionId);
        String cc = campaignCharacter(world.campaignId(), characterId);
        data(adjust(world, cc, 150));

        data(levelUp(world, cc));

        assertThat(levelOf(characterId)).as("角色轨也达门槛（150 ≥ 100）").isEqualTo(2);
        assertThat(professionLevelOf(characterId))
                .as("职业等级 NULL 按 0 读（批次 95 / §88.2）→ 第一次升级 0 → 1").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select attr_point from public.t_character where character_id = ?",
                Integer.class, characterId)).as("只有角色轨发 5 点").isEqualTo(5);
    }

    // ==================== 夹具 ====================

    private record World(String token, String campaignId, String mapId) {
    }

    private World newWorld() {
        String token = createShopAndLogin("it_b38_shop_" + suffix);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "升级剧本_" + UUID.randomUUID(), "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "书架_" + UUID.randomUUID()), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        String campaignId = data(post("/api/campaigns",
                body("campaignName", "升级团_" + UUID.randomUUID(), "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "升级地图_" + UUID.randomUUID(),
                "rowCount", 2, "colCount", 2, "mapType", "OUTDOOR"), token))
                .get("mapId").toString();
        return new World(token, campaignId, mapId);
    }

    /** 建 NPC：等级 1 + 五项属性（合计 10 点）+ 可选职业。返回 `characterId`。 */
    private String createNpcWithNumbers(String token, String name) {
        return createNpcWithNumbers(token, name, null);
    }

    private String createNpcWithNumbers(String token, String name, String professionId) {
        Map<String, Object> request = body(
                "characterName", name + "_" + suffix,
                // 此前 raceId / gender 必填；夹具种族没有 T_RACE_ATTR 行 → 五项种族值按 0 读，
                // 下面的属性合计正好 10 点，数值校验因此通过
                "gender", "M", "raceId", fixtureRaceId(),
                "professionId", professionId,
                "level", 1,
                "strength", 3, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1);
        return data(post("/api/npc-characters", request, token)).get("characterId").toString();
    }

    /** 职业定义走真实接口（管理员专属）；曲线表没有维护端点之外的造数入口，直接落库（夹具）。 */
    private String newProfession(String name) {
        String admin = createUserAndLogin("it_b38_admin_" + suffix, Roles.ADMIN);
        return data(post("/api/professions", body("professionName", name + "_" + suffix), admin))
                .get("professionId").toString();
    }

    private void curveRow(String professionId, int level, int requiredExp, String status) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_profession_level_exp"
                        + " (profession_level_exp_id, profession_id, profession_level, required_exp,"
                        + " status, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)",
                newId("ple"), professionId, level, requiredExp, status, now, now);
    }

    /** 战役角色卡（直接落库：本批没有「把已有卡放进战役」之外的造数入口，前置状态属夹具）。 */
    private String campaignCharacter(String campaignId, String characterId) {
        String id = newId("cc");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " created_at, updated_at) values (?, ?, ?, 'ACTIVE', ?, ?, ?)",
                id, campaignId, characterId, CombatStatuses.FIGHTABLE, now, now);
        return id;
    }

    private ResponseEntity<Map> adjustRaw(World world, String campaignCharacterId, Object amount) {
        return post("/api/campaigns/" + world.campaignId() + "/characters/" + campaignCharacterId + "/exp",
                body("amount", amount, "reason", "测试补发"), world.token());
    }

    private ResponseEntity<Map> adjust(World world, String campaignCharacterId, Object amount) {
        ResponseEntity<Map> resp = adjustRaw(world, campaignCharacterId, amount);
        assertThat(resp.getStatusCode()).as("补发经验应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return resp;
    }

    private ResponseEntity<Map> levelUp(World world, String campaignCharacterId) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId()
                + "/characters/" + campaignCharacterId + "/level-up", null, world.token());
        assertThat(resp.getStatusCode()).as("手动升级应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return resp;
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

    @SuppressWarnings("unchecked")
    private Map<String, Object> awardOf(Map<String, Object> finishView, String campaignCharacterId) {
        List<Map<String, Object>> awards = (List<Map<String, Object>>) finishView.get("expAwards");
        return awards.stream()
                .filter(row -> campaignCharacterId.equals(row.get("campaignCharacterId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("expAwards 里没有 " + campaignCharacterId));
    }

    private Map<String, Object> viewOf(String token, String characterId) {
        return data(get("/api/npc-characters/" + characterId, token));
    }

    private void setProfessionLevel(String characterId, int professionLevel) {
        jdbc.update("update public.t_character set profession_level = ? where character_id = ?",
                professionLevel, characterId);
    }

    private void setLevel(String characterId, int level) {
        jdbc.update("update public.t_character set level = ? where character_id = ?", level, characterId);
    }

    private Integer levelOf(String characterId) {
        return jdbc.queryForObject("select level from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer expOf(String characterId) {
        return jdbc.queryForObject("select exp from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer professionLevelOf(String characterId) {
        return jdbc.queryForObject("select profession_level from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer professionExpOf(String characterId) {
        return jdbc.queryForObject("select profession_exp from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer maxHealthOf(String characterId) {
        return jdbc.queryForObject("select max_health_point from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer healthOf(String characterId) {
        return jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer maxSpiritOf(String characterId) {
        return jdbc.queryForObject("select max_spirit_point from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer spiritPointOf(String characterId) {
        return jdbc.queryForObject("select spirit_point from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer maxStaminaOf(String characterId) {
        return jdbc.queryForObject("select max_stamina_point from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer staminaOf(String characterId) {
        return jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer strengthOf(String characterId) {
        return jdbc.queryForObject("select strength from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer constitutionOf(String characterId) {
        return jdbc.queryForObject("select constitution from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer spiritOf(String characterId) {
        return jdbc.queryForObject("select spirit from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer agilityOf(String characterId) {
        return jdbc.queryForObject("select agility from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer charmOf(String characterId) {
        return jdbc.queryForObject("select charm from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private String lastLogDetail(String actionType, String targetId) {
        List<String> details = jdbc.queryForList("select detail from public.t_operation_log"
                        + " where action_type = ? and target_id = ? order by created_at desc, log_id desc",
                String.class, actionType, targetId);
        assertThat(details).as("应当有 %s 日志（target=%s）", actionType, targetId).isNotEmpty();
        return details.get(0);
    }

    private void assertCode(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody()).isEqualTo(code.code());
    }

    /** 可变 body：{@code Map.of} 不收 null，而"不传某个可选字段"正是这里要表达的东西。 */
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
