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
 * 批次 38（D65 / D66，契约 §45）自动升级 + 上限重算 + 视图派生字段的端到端测试。
 *
 * # 每个用例保护哪一条契约
 *
 * | 用例 | 契约 |
 * |---|---|
 * | 角色轨单级边界 / 连升 | §45.2 第 1、4、5 条：阈值 `100×N`、**累计门槛**（升到 L 级 = `Σ100N`）、可连升、**判定用累计经验不扣经验** |
 * | 角色等级无上限 | §45.2「等级不设上限」/ §45.5 ⑤（补 1e6 经验） |
 * | 职业轨同值 / 表外沿用最后一行 / 曲线为空 / 只有停用行 | §45.2 第 2–5 条、§45.5 ③ |
 * | 无职业 | §45.2 第 2 条：`profession_exp` / `profession_level` 保持原样 |
 * | 两轨独立 | 角色轨照升、职业轨按自己的门槛不动 |
 * | 升级只重算上限、当前值不变 | §45.2 副作用段 + §4.2：`max_*` 重算、当前值与属性一律不动 |
 * | 补发校验 / 回执 / 日志 | §45.3 ② / §45.6：`amount ≤ 0` → `40000`、`expAwarded = amount`、`expNow = expBefore + amount`、4 个升级字段、日志 `detail` 追加两轨前后等级 |
 * | 战斗结算触发升级 | §45.2「两个到账入口都触发」：`BATTLE_EXP_GRANT` 回执带升级字段 |
 * | 战斗 0 经验不升级 | §45.2「`amount = 0` 不产生升级」：等级差修正把经验压到 0 时不写任何东西 |
 * | 视图 3 个派生字段 | §45.3 ①：`attrCap = level×10`、`expToNextLevel = 100×level`、`professionExpToNextLevel`（无职业 / 空曲线 / 表外 / 缺行） |
 *
 * # 夹具纪律
 *
 * 建卡走真实接口（能带等级 + 五属性 + 职业）；战役角色卡与职业曲线**直接落库**——前者没有面向
 * 「造一张已在战役里的卡」的测试入口，后者的维护端点不在本批范围。被断言的东西一律打在真实接口 / 库上。
 * 所有属性取 `3 / 2 / 2 / 2 / 1`（合计 = 自由分配 10 点，无种族值），所以创建时
 * `max_health_point = 2`、`max_spirit_point = 2`、`max_stamina_point = 1×2 + 2 = 4`。
 */
class LevelUpFlowTest extends AbstractApiTest {

    // ==================== 角色轨（契约 §45.2 第 1 / 4 / 5 条） ====================

    /** 单级边界：99 经验停在 1 级；再补 1 点、累计到 100（= 100×1）升 2 级。 */
    @Test
    void roleTrackUpgradesAtExactCumulativeThreshold() {
        World world = newWorld();
        String characterId = createNpcWithNumbers(world.token(), "边界卡");
        String cc = campaignCharacter(world.campaignId(), characterId);

        Map<String, Object> first = data(adjust(world, cc, 99));
        assertThat(first.get("expAwarded")).as("§45.6：恒等于 amount").isEqualTo(99);
        assertThat(first.get("expNow")).isEqualTo(99);
        assertThat(first.get("levelAfter")).as("99 < 升到 2 级的门槛 100").isEqualTo(1);
        assertThat(first.get("levelsGained")).isEqualTo(0);

        Map<String, Object> second = data(adjust(world, cc, 1));
        assertThat(second.get("expNow")).as("经验只累加、不扣减").isEqualTo(100);
        assertThat(second.get("levelAfter")).as("100 ≥ 100×1 → 升到 2 级").isEqualTo(2);
        assertThat(second.get("levelsGained")).isEqualTo(1);
        assertThat(expOf(characterId)).isEqualTo(100);
        assertThat(levelOf(characterId)).isEqualTo(2);
    }

    /** 连升：补 300 → 升到 3 级（门槛 100 + 200）；补 299 → 只到 2 级（300 差 1 点）。 */
    @Test
    void roleTrackChainsMultipleLevels() {
        World world = newWorld();
        String chainCard = createNpcWithNumbers(world.token(), "连升卡");
        Map<String, Object> chain = data(adjust(world, campaignCharacter(world.campaignId(), chainCard), 300));
        assertThat(chain.get("levelAfter")).isEqualTo(3);
        assertThat(chain.get("levelsGained")).as("1 → 3 共 2 级").isEqualTo(2);
        assertThat(chain.get("expNow")).isEqualTo(300);

        String nearCard = createNpcWithNumbers(world.token(), "差一点卡");
        Map<String, Object> near = data(adjust(world, campaignCharacter(world.campaignId(), nearCard), 299));
        assertThat(near.get("levelAfter")).as("299 < 300（升到 3 级的总门槛）").isEqualTo(2);
        assertThat(near.get("levelsGained")).isEqualTo(1);
    }

    /**
     * 角色等级**不设上限**：一次补 1,000,000 经验。
     *
     * 升到 L 级的累计门槛 = `50 × (L−1) × L`：L=141 → 987,000 ≤ 1,000,000；
     * L=142 → 1,001,100 > 1,000,000 → 应停在 **141 级**（`levelsGained = 140`）。
     */
    @Test
    void roleTrackHasNoLevelCap() {
        World world = newWorld();
        String characterId = createNpcWithNumbers(world.token(), "无限升级卡");

        Map<String, Object> result = data(adjust(world, campaignCharacter(world.campaignId(), characterId),
                1_000_000));

        assertThat(result.get("expNow")).isEqualTo(1_000_000);
        assertThat(result.get("levelAfter")).isEqualTo(141);
        assertThat(result.get("levelsGained")).isEqualTo(140);
        assertThat(levelOf(characterId)).isEqualTo(141);
    }

    // ==================== 职业轨（契约 §45.2 第 2–5 条 / §45.5 ③） ====================

    /** 职业轨与角色轨**同值**加经验，并按曲线连升：曲线 {1:100, 2:200}，补 300 → 两轨都到 3 级。 */
    @Test
    void professionTrackUsesCurveAndSameAmount() {
        World world = newWorld();
        String professionId = newProfession("成长职业");
        curveRow(professionId, 1, 100, "ENABLED");
        curveRow(professionId, 2, 200, "ENABLED");
        String characterId = createNpcWithNumbers(world.token(), "双轨卡", professionId);

        Map<String, Object> result = data(adjust(world, campaignCharacter(world.campaignId(), characterId), 300));

        assertThat(result.get("levelAfter")).isEqualTo(3);
        assertThat(result.get("professionLevelAfter")).as("曲线累计 100 + 200 = 300").isEqualTo(3);
        assertThat(result.get("professionLevelsGained")).isEqualTo(2);
        assertThat(professionExpOf(characterId)).as("职业经验与角色经验同值").isEqualTo(300);
        assertThat(professionLevelOf(characterId)).isEqualTo(3);
    }

    /** 曲线表外：按**最后一行**的 `required_exp` 继续升，不要求管理员补行。 */
    @Test
    void professionTrackBeyondCurveReusesLastRow() {
        World world = newWorld();
        String professionId = newProfession("短曲线职业");
        curveRow(professionId, 1, 100, "ENABLED");
        curveRow(professionId, 2, 100, "ENABLED");
        String characterId = createNpcWithNumbers(world.token(), "表外卡", professionId);

        Map<String, Object> result = data(adjust(world, campaignCharacter(world.campaignId(), characterId), 350));

        // 职业轨门槛 100 / 200 / 300 / 400（第 3 级之后沿用最后一行 100）→ 350 停在 4 级
        assertThat(result.get("professionLevelAfter")).isEqualTo(4);
        assertThat(result.get("professionLevelsGained")).isEqualTo(3);
        assertThat(professionExpOf(characterId)).isEqualTo(350);
    }

    /** 曲线表**没有任何启用行** → 职业轨不升（不报错），职业经验照常累加。 */
    @Test
    void professionTrackWithNoCurveAccumulatesButDoesNotLevel() {
        World world = newWorld();
        String professionId = newProfession("无曲线职业");
        String characterId = createNpcWithNumbers(world.token(), "无曲线卡", professionId);

        Map<String, Object> result = data(adjust(world, campaignCharacter(world.campaignId(), characterId), 300));

        assertThat(result.get("levelAfter")).as("角色轨照常升级").isEqualTo(3);
        assertThat(result.get("professionLevelAfter")).as("曲线为空 → 职业等级不变（原为 NULL）").isNull();
        assertThat(result.get("professionLevelsGained")).isEqualTo(0);
        assertThat(professionExpOf(characterId)).as("经验照常累加").isEqualTo(300);
        assertThat(professionLevelOf(characterId)).as("等级一个字段都不写").isNull();
        assertThat(viewOf(world.token(), characterId).get("professionExpToNextLevel"))
                .as("曲线表空 → 到下一级所需为 null").isNull();
    }

    /** 曲线只读**启用行**：停用行不参与判定（这里只有停用行，等价于曲线为空）。 */
    @Test
    void professionTrackIgnoresDisabledCurveRows() {
        World world = newWorld();
        String professionId = newProfession("停用曲线职业");
        curveRow(professionId, 1, 100, "DISABLED");
        String characterId = createNpcWithNumbers(world.token(), "停用曲线卡", professionId);

        Map<String, Object> result = data(adjust(world, campaignCharacter(world.campaignId(), characterId), 300));

        assertThat(result.get("professionLevelAfter")).isNull();
        assertThat(result.get("professionLevelsGained")).isEqualTo(0);
        assertThat(professionLevelOf(characterId)).isNull();
    }

    /** 无职业：职业经验 / 职业等级保持原样，角色轨照常升级；回执里职业两项为 `null`。 */
    @Test
    void noProfessionLeavesProfessionFieldsNull() {
        World world = newWorld();
        String characterId = createNpcWithNumbers(world.token(), "无职业卡");

        Map<String, Object> result = data(adjust(world, campaignCharacter(world.campaignId(), characterId), 300));

        assertThat(result.get("levelAfter")).isEqualTo(3);
        assertThat(result.get("professionLevelAfter")).isNull();
        assertThat(result.get("professionLevelsGained")).isNull();
        assertThat(professionExpOf(characterId)).as("无职业不拿职业经验").isNull();
        assertThat(professionLevelOf(characterId)).isNull();
    }

    /** 两轨独立：职业曲线门槛高时，角色轨连升而职业轨不动（等级保持 NULL、经验照加）。 */
    @Test
    void twoTracksAdvanceIndependently() {
        World world = newWorld();
        String professionId = newProfession("高门槛职业");
        curveRow(professionId, 1, 500, "ENABLED");
        String characterId = createNpcWithNumbers(world.token(), "独立两轨卡", professionId);

        Map<String, Object> result = data(adjust(world, campaignCharacter(world.campaignId(), characterId), 300));

        assertThat(result.get("levelAfter")).as("角色轨升到 3 级").isEqualTo(3);
        assertThat(result.get("professionLevelAfter")).as("职业轨门槛 500 未到").isNull();
        assertThat(result.get("professionLevelsGained")).isEqualTo(0);
        assertThat(professionExpOf(characterId)).isEqualTo(300);
    }

    /** 缺行：曲线 {1,3}、当前职业等级 2（表内缺 2）→ 按「≤当前等级的最大行」= 第 1 行 100 判定。 */
    @Test
    void professionTrackGapUsesLowerRow() {
        World world = newWorld();
        String professionId = newProfession("缺行职业");
        curveRow(professionId, 1, 100, "ENABLED");
        curveRow(professionId, 3, 300, "ENABLED");
        String characterId = createNpcWithNumbers(world.token(), "缺行卡", professionId);
        // 与「等级 2」一致的累计经验 = 第 1 行 100（经验是累计值，夹具不能造出 level/exp 互相矛盾的状态）
        jdbc.update("update public.t_character set profession_level = 2, profession_exp = 100"
                + " where character_id = ?", characterId);

        Map<String, Object> result = data(adjust(world, campaignCharacter(world.campaignId(), characterId), 100));

        // 升到 3 级的累计门槛 = 成本(1) 100 + 成本(2) 100（缺行取第 1 行）= 200；100 + 100 正好够
        assertThat(result.get("professionLevelAfter")).as("门槛取「≤当前等级的最大行」100 → 升到 3 级")
                .isEqualTo(3);
        assertThat(result.get("professionLevelsGained")).isEqualTo(1);
        assertThat(professionLevelOf(characterId)).isEqualTo(3);
        assertThat(professionExpOf(characterId)).isEqualTo(200);
    }

    // ==================== 升级副作用：只重算上限（契约 §45.2 / §4.2） ====================

    /**
     * 升级后：三个上限按公式重算、**当前值与属性一律不变**。
     *
     * 创建时（等级 1、体质 2、精神 2、敏捷 2）：生命 2/2、精神 2/2、体力 4/4；
     * 补 300 → 等级 3 后：`max_health = 2`、`max_spirit = 2`、`max_stamina = 3×2 + 2 = 8`，
     * 当前生命 / 精神 / 体力仍是 2 / 2 / 4，五项属性仍是 3 / 2 / 2 / 2 / 1。
     */
    @Test
    void levelUpRecomputesCapsButKeepsCurrentValuesAndAttributes() {
        World world = newWorld();
        String characterId = createNpcWithNumbers(world.token(), "上限卡");
        assertThat(maxStaminaOf(characterId)).as("创建口径：1×2 + 2").isEqualTo(4);
        assertThat(staminaOf(characterId)).isEqualTo(4);

        data(adjust(world, campaignCharacter(world.campaignId(), characterId), 300));

        assertThat(levelOf(characterId)).isEqualTo(3);
        assertThat(maxHealthOf(characterId)).as("max_health_point = 体质").isEqualTo(2);
        assertThat(maxSpiritOf(characterId)).as("max_spirit_point = 精神").isEqualTo(2);
        assertThat(maxStaminaOf(characterId)).as("max_stamina_point = 3×2 + 敏捷 2").isEqualTo(8);

        assertThat(healthOf(characterId)).as("当前值一律不变").isEqualTo(2);
        assertThat(spiritPointOf(characterId)).isEqualTo(2);
        assertThat(staminaOf(characterId)).as("不回满、不补发").isEqualTo(4);

        assertThat(strengthOf(characterId)).as("升级不涨属性").isEqualTo(3);
        assertThat(constitutionOf(characterId)).isEqualTo(2);
        assertThat(spiritOf(characterId)).isEqualTo(2);
        assertThat(agilityOf(characterId)).isEqualTo(2);
        assertThat(charmOf(characterId)).isEqualTo(1);
    }

    /** 没升级就**不碰上限**：补 50 停在 1 级，体力上限仍是 4（不是按「未升级」重算出一个别的值）。 */
    @Test
    void noLevelUpLeavesCapsUntouched() {
        World world = newWorld();
        String characterId = createNpcWithNumbers(world.token(), "不升级卡");

        data(adjust(world, campaignCharacter(world.campaignId(), characterId), 50));

        assertThat(levelOf(characterId)).isEqualTo(1);
        assertThat(maxStaminaOf(characterId)).isEqualTo(4);
        assertThat(staminaOf(characterId)).isEqualTo(4);
    }

    // ==================== 手动补发：校验 / 回执 / 日志（§45.3 / §45.6） ====================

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

        assertThat(expOf(characterId)).as("被拒的补发不改经验").isZero();
        assertThat(levelOf(characterId)).as("被拒的补发不改等级").isEqualTo(1);
    }

    /** 回执 4 个升级字段 + 操作日志 `detail` 追加两轨前后等级（§45.3 ② / §45.2 事务与日志）。 */
    @Test
    void adjustResponseAndLogExposeLevelUpFields() {
        World world = newWorld();
        String professionId = newProfession("日志职业");
        curveRow(professionId, 1, 100, "ENABLED");
        curveRow(professionId, 2, 200, "ENABLED");
        String characterId = createNpcWithNumbers(world.token(), "日志卡", professionId);
        String cc = campaignCharacter(world.campaignId(), characterId);

        Map<String, Object> result = data(post("/api/campaigns/" + world.campaignId()
                + "/characters/" + cc + "/exp", body("amount", 300, "reason", "升级验证"), world.token()));

        assertThat(result.get("expAwarded")).isEqualTo(300);
        assertThat(result.get("expNow")).isEqualTo(300);
        assertThat(result.get("levelAfter")).isEqualTo(3);
        assertThat(result.get("levelsGained")).isEqualTo(2);
        assertThat(result.get("professionLevelAfter")).isEqualTo(3);
        assertThat(result.get("professionLevelsGained")).isEqualTo(2);

        assertThat(lastLogDetail("CHAR_EXP_ADJUST", cc))
                .contains("\"amount\":300")
                .contains("\"reason\":\"升级验证\"")
                .contains("\"expBefore\":0")
                .contains("\"expAfter\":300")
                .contains("\"levelBefore\":1")
                .contains("\"levelAfter\":3")
                .contains("\"professionLevelBefore\":1")
                .contains("\"professionLevelAfter\":3");
    }

    // ==================== 战斗结算入口（§45.2：两个到账入口都触发） ====================

    /** 战斗结算触发升级：NPC 经验 95 + 胜利 15 = 110 → 升到 2 级，回执带升级字段。 */
    @Test
    void battleSettlementTriggersLevelUp() {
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
        assertThat(award.get("levelAfter")).as("110 ≥ 100 → 升到 2 级").isEqualTo(2);
        assertThat(award.get("levelsGained")).isEqualTo(1);
        assertThat(award.get("professionLevelAfter")).isNull();
        assertThat(levelOf(npcCharacter)).isEqualTo(2);
        assertThat(expOf(npcCharacter)).isEqualTo(110);
        // 战斗结算日志同样追加两轨升级前后等级（§45.2「事务与日志」）
        assertThat(lastLogDetail("BATTLE_EXP_GRANT", npcCharacter))
                .contains("\"expAfter\":110")
                .contains("\"levelBefore\":1")
                .contains("\"levelAfter\":2");
        // 陪练同样结算（0 经验 + 15），但没到门槛
        assertThat(awardOf(finished, otherCc).get("levelsGained")).isEqualTo(0);
    }

    /**
     * 战斗结算的 `expAwarded = 0`：等级差修正把经验压到 0 时**不产生升级、不写任何字段**
     * （契约 §45.2「`amount = 0` 不产生升级，也不写「升 0 级」噪声」）。
     *
     * 构造：NPC 6 级、经验 600（刚好是升 7 级的累计门槛）；对手玩家 1 级；结果 `PLAYER_WIN`
     * → NPC 负 5 + clamp(1 − 6, ±5) = **0**。若不跳过 0，600 经验会把 NPC 升到 7 级。
     */
    @Test
    void battleZeroAwardDoesNotProduceLevelUp() {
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
        assertThat(npcAward.get("levelAfter")).as("0 经验不触发升级").isEqualTo(6);
        assertThat(npcAward.get("levelsGained")).isEqualTo(0);
        assertThat(levelOf(npcCharacter)).isEqualTo(6);
        assertThat(expOf(npcCharacter)).isEqualTo(600);
        // 玩家侧照常结算：胜 15 + clamp(6 − 1, ±5) = 20
        assertThat(awardOf(finished, playerCc).get("expAwarded")).isEqualTo(20);
    }

    // ==================== 视图派生字段（契约 §45.3 ①） ====================

    /** 已知等级：`attrCap = level×10`、`expToNextLevel = 100×level`；升级后两个值立刻跟着变。 */
    @Test
    void viewExposesAttrCapAndRoleExpToNextLevel() {
        World world = newWorld();
        String characterId = createNpcWithNumbers(world.token(), "视图卡");

        Map<String, Object> before = viewOf(world.token(), characterId);
        assertThat(before.get("level")).isEqualTo(1);
        assertThat(before.get("attrCap")).isEqualTo(10);
        assertThat(before.get("expToNextLevel")).isEqualTo(100);
        assertThat(before.get("professionExpToNextLevel")).as("无职业 → null").isNull();

        data(adjust(world, campaignCharacter(world.campaignId(), characterId), 150));

        Map<String, Object> after = viewOf(world.token(), characterId);
        assertThat(after.get("level")).isEqualTo(2);
        assertThat(after.get("attrCap")).as("2 × 10").isEqualTo(20);
        assertThat(after.get("expToNextLevel")).as("2 × 100").isEqualTo(200);
    }

    /** 等级未初始化（建卡没给数值）：两个由等级算的派生字段都是 `null`，不瞎猜成 1 级。 */
    @Test
    void viewDerivedLevelFieldsAreNullWhenLevelIsNull() {
        World world = newWorld();
        String characterId = data(post("/api/npc-characters",
                body("characterName", "无数值卡_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), world.token()))
                .get("characterId").toString();

        Map<String, Object> view = viewOf(world.token(), characterId);
        assertThat(view.get("level")).isNull();
        assertThat(view.get("attrCap")).isNull();
        assertThat(view.get("expToNextLevel")).isNull();
        assertThat(view.get("professionExpToNextLevel")).isNull();
    }

    /**
     * 职业轨「到下一级所需」的取行规则（§45.3 ① / §45.5 ③）：
     * 曲线 {1:100, 3:300}——1 级取 100；**2 级缺行取「≤2 的最大行」= 100**；
     * 3 级取 300；**表外（7 级）取最后一行 = 300**。
     */
    @Test
    void viewProfessionExpToNextLevelFollowsCurveIncludingGapsAndBeyondTable() {
        World world = newWorld();
        String professionId = newProfession("视图曲线职业");
        curveRow(professionId, 1, 100, "ENABLED");
        curveRow(professionId, 3, 300, "ENABLED");
        String characterId = createNpcWithNumbers(world.token(), "视图曲线卡", professionId);

        assertThat(viewOf(world.token(), characterId).get("professionExpToNextLevel"))
                .as("职业等级 NULL 按 1 读 → 第 1 行 100").isEqualTo(100);

        setProfessionLevel(characterId, 2);
        assertThat(viewOf(world.token(), characterId).get("professionExpToNextLevel"))
                .as("2 级缺行 → ≤2 的最大行（第 1 行）").isEqualTo(100);

        setProfessionLevel(characterId, 3);
        assertThat(viewOf(world.token(), characterId).get("professionExpToNextLevel")).isEqualTo(300);

        setProfessionLevel(characterId, 7);
        assertThat(viewOf(world.token(), characterId).get("professionExpToNextLevel"))
                .as("超出表内最大行 → 沿用最后一行").isEqualTo(300);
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
                // 批次 63 起 raceId / gender 必填；夹具种族没有 T_RACE_ATTR 行 → 五项种族值按 0 读，
                // 下面的属性合计正好 10 点，数值校验因此通过
                "gender", "M", "raceId", fixtureRaceId(),
                "professionId", professionId,
                "level", 1,
                "strength", 3, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1);
        return data(post("/api/npc-characters", request, token)).get("characterId").toString();
    }

    /** 职业定义走真实接口（管理员专属）；曲线表没有维护端点，直接落库（夹具）。 */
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
