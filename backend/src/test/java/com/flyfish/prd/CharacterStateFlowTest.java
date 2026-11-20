package com.flyfish.prd;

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
 * （D56）端到端测试：**跨战斗角色状态 + 战斗外指名目标**（契约 `docs/接口契约.md` §41；
 * 规则正本 `docs/业务规则契约.md` §17；应用层校验第 60 条）。
 *
 * # 每个用例保护哪一条契约
 *
 * | 用例 | 契约 |
 * |---|---|
 * | 战斗外施放生成状态 | §41.4 第 1 条：每条效果行一条 `T_CHARACTER_STATE`（`source_type = SKILL`、`source_id`、`remaining = buff_duration_rounds`、`ACTIVE`）；返回 `states` |
 * | 失败整笔回滚 | §41.4 第 1 条：持续回合 0 / 无效果行 → `40938`；点数已扣也要回滚、不写状态 |
 * | 有效属性并入状态 | §41.4 第 2、7 条：`ACTIVE` + `remaining > 0` 才并入；`sourceType = STATE`、`remainingRounds`；不封顶；`EXPIRED` / 0 回合不出现 |
 * | 叠加 | §41.4 第 4 条：同一技能重复施放 → 多行累加（不合并、无层数上限） |
 * | 回合递减 | §41.4 第 3 条（契约 §57 起）：`rounds/next` 现语义 = 推进**战役回合**，同战役全部角色卡（不区分战斗 / 非战斗、含场外角色）的状态 `−1`，到 0 → `EXPIRED`、行保留；没有战役回合推进时不递减 |
 * | 战斗内叠加 | §41.4 第 5 条：战斗内 `SKILL_CAST` 仍写 `T_BATTLE_BUFF`，不写角色状态；战斗有效属性 = 常驻（含状态）+ 本场增益 |
 * | 战役内施放 | §41.3：消耗从施放者扣、状态写目标；视图归属（`SkillCastView.characterId` = 施放者、`states[].characterId` = 目标）；写日志 |
 * | 战役内使用物品 | §41.3：消耗从施放者扣、对目标治疗（封顶）、`health > 0` 恢复该战役可战斗；`ItemUseView.characterId` = 目标；写日志；不产生状态 |
 * | 权限矩阵 ×2 | §41.3：卡主 / 该战役店家 → 200；他店店家 → `40302`；在团玩家非卡主 → `40302`；非在团 / 非归属管理员 → `40411`；匿名 → `401` |
 * | 归属 / 参数 ×2 | §41.3 / §41.4 第 8 条：缺 body → `40000`；施放者 / 目标不是本战役在用卡 → `40414`；`characterSkillId` / `characterItemId` 不属于施放者 → `40000`；技能未装配 `40000`、点数 `40937`、被动 / 不可施放 `40938` |
 * | 战斗外物品使用不变 | §41.4 第 6 条：角色卡范围的使用仍只治疗、不产生状态 |
 *
 * # 夹具纪律
 *
 * 技能 / 物品**定义**与角色行的部分状态（战役角色卡、角色数值、状态行）直接落库或走管理端接口
 * 造**前置状态**；被断言的东西一律打在被测端点与真实库上（与 `BattleFlowTest` / `EffectiveAttrsFlowTest` 同一做法）。
 *
 * # 口径变更：治疗生命值 ≤ 0 的目标要 `revive_effect = 1`（契约 §75.4 第 4 条 / 业务规则 §32 R4）
 *
 * 「战役内使用物品」与「战斗外物品使用」两条用例的目标生命值都是 0（旧口径直接从 0 起算治疗）。
 * 新口径下鬼魂态只认「拥有复活效果」的物品：普通物品不加血（生命不变、`healAmount = 0`）但仍消耗。
 * 所以这两处夹具物品改为**复活药水**（{@link #createReviveConsumable}）——判据仍是 §41.3 / §41.4
 * 的治疗与可战斗恢复；鬼魂态规则本身由 `GhostReviveRulesFlowTest` 覆盖。
 */
class CharacterStateFlowTest extends AbstractApiTest {

    private static final String ACTIVE = "ACTIVE";
    private static final String EXPIRED = "EXPIRED";
    private static final String STATE = "STATE";

    // ==================== 状态生成 / 有效属性 ====================

    /**
     * 战斗外施放成功 → 生成一条 `ACTIVE` 状态（§41.4 第 1 条），并立刻进 `effective-attrs`：
     * `sourceType = STATE`、`sourceName` = 技能名、`remainingRounds` = 定义值；基础 + 状态 = 有效属性。
     */
    @Test
    void characterScopedCastCreatesStateAndFeedsEffectiveAttrs() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "状态角色");
        setBase(characterId, 1, 0, 0, 0, 0);
        setHealth(characterId, 10, 10);
        Map<String, Object> skill = createSkill(admin, "力量状态技能", "ACTIVE", null, null, 2,
                List.of(effect("STRENGTH", 3)));
        String skillId = skill.get("skillId").toString();
        String skillName = skill.get("skillName").toString();
        String skillRowId = grantAndEquip(world.token(), characterId, skillId);

        Map<String, Object> view = ok(post("/api/characters/" + characterId + "/skills/"
                + skillRowId + "/cast", null, world.token()), "战斗外施放");
        assertThat(view.get("characterId")).isEqualTo(characterId);
        List<Map<String, Object>> states = listOf(view, "states");
        assertThat(states).hasSize(1);
        assertThat(states.get(0).get("characterId")).isEqualTo(characterId);
        assertThat(states.get(0).get("remainingRounds")).isEqualTo(2);

        // 库里的状态行（source_type 复用 BATTLE_BUFF_SOURCE = SKILL）
        String stateId = states.get(0).get("stateId").toString();
        assertThat(jdbc.queryForObject("select attr_code from public.t_character_state where state_id = ?",
                String.class, stateId)).isEqualTo("STRENGTH");
        assertThat(jdbc.queryForObject("select modifier_value from public.t_character_state"
                + " where state_id = ?", Integer.class, stateId)).isEqualTo(3);
        assertThat(jdbc.queryForObject("select source_type from public.t_character_state"
                + " where state_id = ?", String.class, stateId)).isEqualTo("SKILL");
        assertThat(jdbc.queryForObject("select source_id from public.t_character_state"
                + " where state_id = ?", String.class, stateId)).isEqualTo(skillId);
        assertThat(jdbc.queryForObject("select remaining_rounds from public.t_character_state"
                + " where state_id = ?", Integer.class, stateId)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select status from public.t_character_state"
                + " where state_id = ?", String.class, stateId)).isEqualTo(ACTIVE);
        assertThat(jdbc.queryForObject("select character_id from public.t_character_state"
                + " where state_id = ?", String.class, stateId)).isEqualTo(characterId);

        Map<String, Object> attrs = ok(get("/api/characters/" + characterId + "/effective-attrs",
                world.token()), "有效属性带状态");
        List<Map<String, Object>> modifiers = listOf(attrs, "modifiers");
        assertThat(modifiers).hasSize(1);
        Map<String, Object> modifier = modifiers.get(0);
        assertThat(modifier.get("sourceType")).isEqualTo(STATE);
        assertThat(modifier.get("sourceId")).isEqualTo(skillId);
        assertThat(modifier.get("sourceName")).isEqualTo(skillName);
        assertThat(modifier.get("attrCode")).isEqualTo("STRENGTH");
        assertThat(modifier.get("value")).isEqualTo(3);
        assertThat(modifier.get("remainingRounds")).as("STATE 行必须有剩余回合").isEqualTo(2);
        assertThat(attrMap(attrs, "base")).containsEntry("strength", 1);
        assertThat(attrMap(attrs, "effective")).as("基础 1 + 状态 3，不封顶").containsEntry("strength", 4);
    }

    /** §41.4 第 1 条：失败（无持续回合 / 无效果行）→ `40938`，点数已扣也整笔回滚、不生成状态。 */
    @Test
    void castFailureRollsBackPointsAndCreatesNoState() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "回滚角色");
        setBase(characterId, 1, 0, 0, 0, 0);
        setHealth(characterId, 10, 10);
        setPoints(characterId, 5, 0);

        String noDuration = createSkill(admin, "无持续回合", "ACTIVE", "PROFESSION", 2, 0,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        String noDurationRow = grantAndEquip(world.token(), characterId, noDuration);
        assertCode(post("/api/characters/" + characterId + "/skills/" + noDurationRow + "/cast",
                null, world.token()), HttpStatus.CONFLICT, ErrorCode.SKILL_NOT_CASTABLE);
        assertThat(professionOf(characterId)).as("失败整笔回滚，不白扣点").isEqualTo(5);
        assertThat(stateCount(characterId)).isZero();

        String noEffect = createSkill(admin, "无效果行", "ACTIVE", null, null, 1, List.of())
                .get("skillId").toString();
        String noEffectRow = grantAndEquip(world.token(), characterId, noEffect);
        assertCode(post("/api/characters/" + characterId + "/skills/" + noEffectRow + "/cast",
                null, world.token()), HttpStatus.CONFLICT, ErrorCode.SKILL_NOT_CASTABLE);
        assertThat(stateCount(characterId)).isZero();
    }

    /** §41.4 第 4 条：同一技能重复施放 → 多条状态行累加（不合并、不封顶）。 */
    @Test
    void repeatedCastStacksStateRowsAndSumsWithoutCap() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "叠加角色");
        setBase(characterId, 1, 0, 0, 0, 0);
        setHealth(characterId, 10, 10);
        String skillId = createSkill(admin, "叠加状态技能", "ACTIVE", null, null, 1,
                List.of(effect("STRENGTH", 2))).get("skillId").toString();
        String skillRowId = grantAndEquip(world.token(), characterId, skillId);

        ok(post("/api/characters/" + characterId + "/skills/" + skillRowId + "/cast", null,
                world.token()), "第一次");
        ok(post("/api/characters/" + characterId + "/skills/" + skillRowId + "/cast", null,
                world.token()), "第二次");
        assertThat(stateCount(characterId)).as("两行、不合并").isEqualTo(2);

        Map<String, Object> attrs = ok(get("/api/characters/" + characterId + "/effective-attrs",
                world.token()), "叠加后有效属性");
        assertThat(listOf(attrs, "modifiers")).hasSize(2);
        assertThat(attrMap(attrs, "effective")).as("基础 1 + 2 + 2 = 5").containsEntry("strength", 5);
    }

    /** §41.4 第 2、7 条：`EXPIRED` 与 `remaining_rounds = 0` 的状态**不出现**在明细里、也不加成。 */
    @Test
    void expiredAndZeroRoundStatesAreExcludedFromModifiers() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "失效状态角色");
        setBase(characterId, 1, 1, 1, 1, 1);
        String skillId = createSkill(admin, "失效来源技能", "ACTIVE", null, null, 1, List.of())
                .get("skillId").toString();
        insertState(characterId, "STRENGTH", 4, 2, ACTIVE, skillId);
        insertState(characterId, "STRENGTH", 100, 5, EXPIRED, skillId);
        insertState(characterId, "STRENGTH", 100, 0, ACTIVE, skillId);

        Map<String, Object> attrs = ok(get("/api/characters/" + characterId + "/effective-attrs",
                world.token()), "只有一条生效状态");
        List<Map<String, Object>> modifiers = listOf(attrs, "modifiers");
        assertThat(modifiers).as("EXPIRED / 0 回合的行不出现").hasSize(1);
        assertThat(modifiers.get(0).get("value")).isEqualTo(4);
        assertThat(modifiers.get(0).get("remainingRounds")).isEqualTo(2);
        assertThat(attrMap(attrs, "effective")).containsEntry("strength", 5);

        // 行本身保留（约定 2）
        assertThat(stateRowCount(characterId)).isEqualTo(3);
    }

    /**
     * 排序（§41.3）：`TALENT → SKILL → ITEM → STATE` 再按 `sourceId`；常驻三路的
     * `remainingRounds` 为 `null`，只有 STATE 行有值。
     */
    @Test
    void stateModifiersSortLastAndOnlyStateRowsCarryRemainingRounds() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "排序角色");
        setBase(characterId, 0, 0, 0, 0, 0);
        String talentId = createTalent(admin, "排序天赋", List.of(effect("CONSTITUTION", 1)));
        grantTalent(world.token(), characterId, talentId);
        String passiveId = createSkill(admin, "排序被动", "PASSIVE", null, null, null,
                List.of(effect("SPIRIT", 1))).get("skillId").toString();
        grantAndEquip(world.token(), characterId, passiveId);

        String itemId = ok(post("/api/items", body("itemName", "排序武器_" + suffix,
                "itemType", "WEAPON", "volume", 1, "effects", List.of(effect("AGILITY", 1))), admin),
                "建武器").get("itemId").toString();
        String itemRowId = addCharacterItem(world.token(), characterId, itemId);
        ok(post("/api/characters/" + characterId + "/items/" + itemRowId + "/equip",
                body("equipSlot", "LEFT_HAND"), world.token()), "装备武器");

        String stateSkillId = createSkill(admin, "排序状态", "ACTIVE", null, null, 1,
                List.of(effect("CHARM", 1))).get("skillId").toString();
        insertState(characterId, "CHARM", 2, 1, ACTIVE, stateSkillId);

        List<Map<String, Object>> modifiers = listOf(ok(get("/api/characters/" + characterId
                + "/effective-attrs", world.token()), "四路明细"), "modifiers");
        assertThat(modifiers).extracting(row -> row.get("sourceType"))
                .as("§41.3：TALENT → SKILL → ITEM → STATE").containsExactly("TALENT", "SKILL", "ITEM", STATE);
        for (Map<String, Object> row : modifiers) {
            if (STATE.equals(row.get("sourceType"))) {
                assertThat(row.get("remainingRounds")).isEqualTo(1);
            } else {
                assertThat(row.get("remainingRounds")).as("常驻来源没有剩余回合").isNull();
            }
        }
    }

    // ==================== 回合递减 ====================

    /**
     * （契约 §58）：`rounds/next` 推进的是**战役回合**——同战役**全部在用角色卡**的
     * ACTIVE 状态 −1（含已退出战斗的卡）；到 0 → `EXPIRED`（行保留）；战斗外不递减。
     */
    @Test
    void nextRoundDecrementsStatesOfAllCampaignCharacters() {
        World world = newWorld();
        String admin = adminToken();
        Duel duel = newDuel(world, 3401);
        String outsider = newNpcCard(world.token(), "场外角色");
        String outsiderCc = campaignCharacter(world.campaignId(), outsider, "ACTIVE");
        String lateCharacter = newNpcCard(world.token(), "已退出角色");
        String lateCc = campaignCharacter(world.campaignId(), lateCharacter, "ACTIVE");
        addParticipant(world.token(), duel.battleId(), lateCc);
        String lateParticipantId = participantIdOf(duel.battleId(), lateCc);
        ok(post("/api/battles/" + duel.battleId() + "/participants/" + lateParticipantId + "/leave",
                null, world.token()), "中途退出");

        String skillId = createSkill(admin, "递减来源技能", "ACTIVE", null, null, 1,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        String actorState = insertState(duel.actorCharacter(), "STRENGTH", 2, 2, ACTIVE, skillId);
        String targetState = insertState(duel.targetCharacter(), "STRENGTH", 2, 1, ACTIVE, skillId);
        String lateState = insertState(lateCharacter, "STRENGTH", 2, 2, ACTIVE, skillId);
        String outsiderState = insertState(outsider, "STRENGTH", 2, 2, ACTIVE, skillId);

        ok(post("/api/battles/" + duel.battleId() + "/rounds/next", null, world.token()), "下一回合");
        assertThat(stateRemaining(actorState)).isEqualTo(1);
        assertThat(stateStatus(actorState)).isEqualTo(ACTIVE);
        assertThat(stateStatus(targetState)).as("1 → 0 即失效").isEqualTo(EXPIRED);
        assertThat(stateRemaining(targetState)).isZero();
        assertThat(stateRemaining(lateState)).as("已退出者回合照常流逝").isEqualTo(1);
        // （契约 §58）：回合是**战役层**的——同战役所有角色状态一起递减，场外角色也 −1
        assertThat(stateRemaining(outsiderState)).as("战役回合递减覆盖同战役全部角色状态").isEqualTo(1);

        // 行都保留（约定 2），目标的失效状态从有效属性里消失
        assertThat(stateRowCount(duel.targetCharacter())).isEqualTo(1);
        assertThat(listOf(ok(get("/api/characters/" + duel.targetCharacter() + "/effective-attrs",
                world.token()), "失效后明细"), "modifiers")).as("EXPIRED 不再出现").isEmpty();

        ok(post("/api/battles/" + duel.battleId() + "/rounds/next", null, world.token()), "再下一回合");
        assertThat(stateStatus(actorState)).isEqualTo(EXPIRED);
        assertThat(outsiderCc).as("场外角色仍有一条 ACTIVE 状态行").isNotBlank();
        // 战役回合递减覆盖同战役全部角色状态：两轮之后 2 → 0
        assertThat(stateRemaining(outsiderState)).as("同战役场外角色的状态两轮后归零").isZero();
    }

    /** 角色参与两场战斗时，每场 `rounds/next` 都推进战役回合并各递减一次（契约 §57 起回合在战役层，不区分战斗 / 非战斗）。 */
    @Test
    void eachBattleRoundDecrementsStateIndependently() {
        World world = newWorld();
        String admin = adminToken();
        Duel first = newDuel(world, 3402);
        String characterId = first.actorCharacter();
        String skillId = createSkill(admin, "多战斗来源技能", "ACTIVE", null, null, 1,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        String stateId = insertState(characterId, "STRENGTH", 1, 3, ACTIVE, skillId);

        // 第二场战斗：同一角色再参战
        String secondBattleId = startBattle(world, 3403);
        addParticipant(world.token(), secondBattleId, first.actorCc());

        ok(post("/api/battles/" + first.battleId() + "/rounds/next", null, world.token()), "第一场");
        assertThat(stateRemaining(stateId)).isEqualTo(2);
        ok(post("/api/battles/" + secondBattleId + "/rounds/next", null, world.token()), "第二场");
        assertThat(stateRemaining(stateId)).isEqualTo(1);
        ok(post("/api/battles/" + secondBattleId + "/rounds/next", null, world.token()), "第二场再下一回合");
        assertThat(stateStatus(stateId)).isEqualTo(EXPIRED);
    }

    // ==================== 战斗内计算 / 战斗内施放 ====================

    /**
     * §41.4 第 2、5 条：角色状态并入**战斗有效属性**（与战斗增益并存、累加、不封顶）；
     * 战斗内 `SKILL_CAST` 仍只写 `T_BATTLE_BUFF`，**不写角色状态**。
     */
    @Test
    void characterStateFeedsBattleEffectiveAttrsAndBattleCastStillWritesBuffsOnly() {
        World world = newWorld();
        String admin = adminToken();
        Duel duel = newDuel(world, 3404);
        setCharacter(duel.actorCharacter(), 1, 1, 0, 0, 5, 20, 10, 10);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 100, 10);

        Map<String, Object> before = data(attack(world, duel, duel.actorCc(), duel.targetCc()));
        assertThat(before.get("hitValue")).as("10 + 敏捷 5 + 力量 1 + 魅力 20 = 36").isEqualTo(36);
        assertThat(before.get("damageValue")).as("力量 1").isEqualTo(1);

        String stateSkill = createSkill(admin, "战斗常驻状态", "ACTIVE", null, null, 1,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        insertState(duel.actorCharacter(), "STRENGTH", 2, 2, ACTIVE, stateSkill);
        setCharacterProfession(duel.actorCharacter(), 10);
        applyBuff(world.token(), duel.battleId(), duel.actorCc(), "STRENGTH", 3, "SKILL",
                duel.skillId(), 1);

        Map<String, Object> buffed = data(attack(world, duel, duel.actorCc(), duel.targetCc()));
        assertThat(buffed.get("hitValue")).as("力量 1 + 状态 2 + 增益 3 = 6 → 10 + 5 + 6 + 20 = 41")
                .isEqualTo(41);
        assertThat(buffed.get("damageValue")).as("力量 6").isEqualTo(6);

        // 战斗内施放主动技能：只生成 T_BATTLE_BUFF，不生成角色状态
        String castSkill = createSkill(admin, "战斗内施放技能", "ACTIVE", null, null, 1,
                List.of(effect("AGILITY", 1))).get("skillId").toString();
        String castRow = grantAndEquip(world.token(), duel.actorCharacter(), castSkill);
        assertThat(castRow).isNotBlank();
        DataAction battleCast = castSkillInBattle(world, duel, castSkill);
        assertThat(battleCast.view().get("actionType")).isEqualTo("SKILL_CAST");
        assertThat(jdbc.queryForObject("select count(*) from public.t_battle_buff"
                + " where battle_id = ? and source_id = ?", Integer.class, duel.battleId(), castSkill))
                .as("战斗内写战斗增益").isEqualTo(1);
        assertThat(stateCount(duel.actorCharacter())).as("战斗内施放不写角色状态").isEqualTo(1);

        // 角色状态 + 战斗增益都随回合递减：状态 2→1，增益 1→0
        ok(post("/api/battles/" + duel.battleId() + "/rounds/next", null, world.token()), "下一回合");
        assertThat(stateRemainingOfSkill(duel.actorCharacter(), stateSkill)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select remaining_rounds from public.t_battle_buff"
                + " where battle_id = ? and source_id = ?", Integer.class, duel.battleId(), duel.skillId()))
                .isZero();
    }

    // ==================== 战役内施放（§41.3 第 3 行） ====================

    /**
     * 战役内施放：**消耗从施放者卡扣、状态写在目标卡上**；
     * 视图归属（`characterId` = 施放者、`states[].characterId` = 目标）；写 `SKILL_CAST` 日志（含战役上下文字段）。
     */
    @Test
    void campaignCastGivesTargetStateAndDeductsCasterPoints() {
        World world = newWorld();
        String admin = adminToken();
        String player = createUserAndLogin("it_b34_cp_" + suffix, Roles.PLAYER);
        String caster = newNpcCard(world.token(), "战役施法者");
        String target = newPlayerCard(player, "战役被施法者");
        String casterCc = campaignCharacter(world.campaignId(), caster, "ACTIVE");
        String targetCc = campaignCharacter(world.campaignId(), target, "ACTIVE");
        setBase(target, 1, 0, 0, 0, 0);
        setPoints(caster, 10, 0);
        Map<String, Object> skill = createSkill(admin, "战役状态技能", "ACTIVE", "PROFESSION", 2, 2,
                List.of(effect("STRENGTH", 3)));
        String skillId = skill.get("skillId").toString();
        String skillName = skill.get("skillName").toString();
        String skillRowId = grantAndEquip(world.token(), caster, skillId);

        Map<String, Object> view = ok(campaignCast(world.token(), world.campaignId(), casterCc,
                skillRowId, targetCc), "战役内施放");
        assertThat(view.get("characterId")).as("§41.3：视图 characterId = 施放者").isEqualTo(caster);
        assertThat(view.get("characterSkillId")).isEqualTo(skillRowId);
        assertThat(view.get("skillId")).isEqualTo(skillId);
        List<Map<String, Object>> castCosts = listOf(view, "costs");
        assertThat(castCosts).hasSize(1);
        assertThat(castCosts.get(0).get("costType")).isEqualTo("PROFESSION");
        assertThat(castCosts.get(0).get("before")).isEqualTo(10);
        assertThat(castCosts.get(0).get("after")).as("点数从施放者卡扣").isEqualTo(8);
        List<Map<String, Object>> states = listOf(view, "states");
        assertThat(states).hasSize(1);
        assertThat(states.get(0).get("characterId")).as("§41.3：states 归属 = 目标").isEqualTo(target);
        assertThat(states.get(0).get("sourceName")).isEqualTo(skillName);
        assertThat(states.get(0).get("remainingRounds")).isEqualTo(2);

        assertThat(professionOf(caster)).isEqualTo(8);
        assertThat(stateCount(caster)).as("状态写在目标卡上，不写施放者").isZero();
        assertThat(stateRowCount(target)).isEqualTo(1);

        Map<String, Object> attrs = ok(get("/api/characters/" + target + "/effective-attrs",
                world.token()), "目标有效属性");
        assertThat(attrMap(attrs, "effective")).as("目标基础 1 + 3").containsEntry("strength", 4);
        assertThat(listOf(attrs, "modifiers")).hasSize(1);
        assertThat(listOf(attrs, "modifiers").get(0).get("sourceType")).isEqualTo(STATE);

        // 审计：SKILL_CAST / target_type = CHARACTER / detail 含战役上下文
        assertThat(logCount("SKILL_CAST", target)).isEqualTo(1);
        assertThat(lastLogDetail("SKILL_CAST", target))
                .contains("\"campaignId\":\"" + world.campaignId() + "\"")
                .contains("\"casterCampaignCharacterId\":\"" + casterCc + "\"")
                .contains("\"targetCampaignCharacterId\":\"" + targetCc + "\"")
                .contains("\"skillId\":\"" + skillId + "\"")
                .contains("\"costType\":\"PROFESSION\"")
                .contains("\"before\":10")
                .contains("\"after\":8");
    }

    /**
     * 冒烟第 63 条的核心链路：战役内施放生成的状态，随**目标角色参与的战斗** `rounds/next` 递减；
     * 到期后从有效属性里消失（§41.4 第 3、7 条）。
     */
    @Test
    void campaignCastStateExpiresWithBattleRounds() {
        World world = newWorld();
        String admin = adminToken();
        String player = createUserAndLogin("it_b34_round_p_" + suffix, Roles.PLAYER);
        String caster = newNpcCard(world.token(), "回合施法者");
        String target = newPlayerCard(player, "回合目标");
        setHealth(caster, 10, 10);
        String casterCc = campaignCharacter(world.campaignId(), caster, "ACTIVE");
        String targetCc = campaignCharacter(world.campaignId(), target, "ACTIVE");
        setBase(target, 1, 0, 0, 0, 0);
        String skillId = createSkill(admin, "两回合状态技能", "ACTIVE", null, null, 2,
                List.of(effect("STRENGTH", 3))).get("skillId").toString();
        String skillRowId = grantAndEquip(world.token(), caster, skillId);

        ok(campaignCast(world.token(), world.campaignId(), casterCc, skillRowId, targetCc),
                "战役内施放");
        assertThat(listOf(ok(get("/api/characters/" + target + "/effective-attrs", world.token()),
                "施放后"), "modifiers")).hasSize(1);

        String battleId = startBattle(world, 3410);
        addParticipant(world.token(), battleId, targetCc);
        ok(post("/api/battles/" + battleId + "/rounds/next", null, world.token()), "下一回合");
        Map<String, Object> oneLeft = listOf(ok(get("/api/characters/" + target + "/effective-attrs",
                world.token()), "剩余 1 回合"), "modifiers").get(0);
        assertThat(oneLeft.get("remainingRounds")).isEqualTo(1);

        ok(post("/api/battles/" + battleId + "/rounds/next", null, world.token()), "再下一回合");
        assertThat(listOf(ok(get("/api/characters/" + target + "/effective-attrs", world.token()),
                "到期后"), "modifiers")).as("到期后从属性来源里消失").isEmpty();
        assertThat(attrMap(ok(get("/api/characters/" + target + "/effective-attrs", world.token()),
                "到期后基础"), "effective")).containsEntry("strength", 1);
    }

    /** 战役内施放的权限矩阵（§41.3）：卡主 / 该战役店家放行；他店 `40302`；在团非卡主 `40302`；非在团 / 非归属管理员 `40411`。 */
    @Test
    void campaignCastPermissionMatrix() {
        World world = newWorld();
        String admin = adminToken();
        String player = createUserAndLogin("it_b34_cp_owner_" + suffix, Roles.PLAYER);
        String memberPlayer = createUserAndLogin("it_b34_cp_member_" + suffix, Roles.PLAYER);
        String caster = newPlayerCard(player, "玩家施法卡");
        setHealth(caster, 10, 10);
        String casterCc = campaignCharacter(world.campaignId(), caster, "ACTIVE");
        String target = newNpcCard(world.token(), "战役目标 NPC");
        String targetCc = campaignCharacter(world.campaignId(), target, "ACTIVE");
        setBase(caster, 1, 0, 0, 0, 0);
        setPoints(caster, 10, 0);
        String skillId = createSkill(admin, "权限战役技能", "ACTIVE", null, null, 1,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        // 夹具用**直接落库**而不是「玩家自己授予」：业务规则 §26 R8 起，玩家卡的能力只能从商城购买获得，
        // 这条用例验的是**施放权限**、不是获得渠道，所以照实际语义造「已经拥有」的前置状态。
        String skillRowId = equipSkillRaw(caster, skillId);

        // 卡主（玩家）→ 200
        assertThat(ok(campaignCast(player, world.campaignId(), casterCc, skillRowId, targetCc),
                "卡主施放").get("characterId")).isEqualTo(caster);
        // 该战役店家（非卡主）→ 200
        assertThat(ok(campaignCast(world.token(), world.campaignId(), casterCc, skillRowId, targetCc),
                "该战役店家施放").get("characterId")).isEqualTo(caster);

        String otherShop = createShopAndLogin("it_b34_cp_shop_" + suffix);
        String otherPlayer = createUserAndLogin("it_b34_cp_other_" + suffix, Roles.PLAYER);
        assertCode(campaignCast(otherShop, world.campaignId(), casterCc, skillRowId, targetCc),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        // 在团玩家但非卡主 → 40302（看得见战役、无权限）
        joinCampaign(world, memberPlayer);
        assertCode(campaignCast(memberPlayer, world.campaignId(), casterCc, skillRowId, targetCc),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        // 非在团玩家 / 非归属管理员 → 40411（战役不可见）
        assertCode(campaignCast(otherPlayer, world.campaignId(), casterCc, skillRowId, targetCc),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);
        String adminUser = createUserAndLogin("it_b34_cp_admin_" + suffix, Roles.ADMIN);
        assertCode(campaignCast(adminUser, world.campaignId(), casterCc, skillRowId, targetCc),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);
        assertCode(campaignCast(null, world.campaignId(), casterCc, skillRowId, targetCc),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
        assertCode(campaignCast(world.token(), "camp_missing_" + suffix, casterCc, skillRowId, targetCc),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);
    }

    /** 战役内施放的归属 / 参数矩阵：`40000` / `40414` / `40423` / `40937` / `40938`。 */
    @Test
    void campaignCastValidatesCasterTargetSkillAndPoints() {
        World world = newWorld();
        String admin = adminToken();
        String caster = newNpcCard(world.token(), "校验施法者");
        String target = newNpcCard(world.token(), "校验目标");
        setHealth(caster, 10, 10);
        String casterCc = campaignCharacter(world.campaignId(), caster, "ACTIVE");
        String targetCc = campaignCharacter(world.campaignId(), target, "ACTIVE");
        setBase(caster, 1, 0, 0, 0, 0);
        setPoints(caster, 5, 0);
        String validSkill = createSkill(admin, "校验有效技能", "ACTIVE", null, null, 1,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        String validRow = grantAndEquip(world.token(), caster, validSkill);

        // 缺 body / 缺 target → 40000
        assertCode(post("/api/campaigns/" + world.campaignId() + "/characters/" + casterCc
                + "/skills/" + validRow + "/cast", null, world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(post("/api/campaigns/" + world.campaignId() + "/characters/" + casterCc
                + "/skills/" + validRow + "/cast", body("targetCampaignCharacterId", null), world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 施放者 / 目标不是本战役在用卡 → 40414
        World other = newWorld();
        String foreignCc = campaignCharacter(other.campaignId(),
                newNpcCard(world.token(), "外团卡"), "ACTIVE");
        assertCode(campaignCast(world.token(), world.campaignId(), foreignCc, validRow, targetCc),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);
        assertCode(campaignCast(world.token(), world.campaignId(), casterCc, validRow, foreignCc),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);
        String inactiveCaster = newNpcCard(world.token(), "停用施法者");
        String inactiveCasterCc = campaignCharacter(world.campaignId(), inactiveCaster, "INACTIVE");
        assertCode(campaignCast(world.token(), world.campaignId(), inactiveCasterCc, validRow, targetCc),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);
        String inactiveTarget = campaignCharacter(world.campaignId(),
                newNpcCard(world.token(), "停用目标"), "INACTIVE");
        assertCode(campaignCast(world.token(), world.campaignId(), casterCc, validRow, inactiveTarget),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);

        // characterSkillId 不属于施放者 → 40000（§41.4 第 8 条）
        String foreignRow = grantAndEquip(world.token(), target, validSkill);
        assertCode(campaignCast(world.token(), world.campaignId(), casterCc, foreignRow, targetCc),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(campaignCast(world.token(), world.campaignId(), casterCc,
                "cs_missing_" + suffix, targetCc), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 已解除授予（契约 §94：拆下即解除授予，行不再是 EQUIPPED）→ 40000
        String revokedSkill = createSkill(admin, "已解除技能", "ACTIVE", null, null, 1,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        String revokedRow = grantSkill(world.token(), caster, revokedSkill);
        ok(post("/api/characters/" + caster + "/skills/" + revokedRow + "/revoke", null,
                world.token()), "解除授予技能");
        assertCode(campaignCast(world.token(), world.campaignId(), casterCc, revokedRow, targetCc),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 定义停用 → 40423
        String disabled = createSkill(admin, "停用技能", "ACTIVE", null, null, 1,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        String disabledRow = equipSkillRaw(caster, disabled);
        ok(post("/api/skills/" + disabled + "/disable", null, admin), "停用定义");
        assertCode(campaignCast(world.token(), world.campaignId(), casterCc, disabledRow, targetCc),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);

        // 被动 / 无持续回合 / 无效果行 → 40938
        String passive = createSkill(admin, "被动技能", "PASSIVE", null, null, 1,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        String passiveRow = equipSkillRaw(caster, passive);
        assertCode(campaignCast(world.token(), world.campaignId(), casterCc, passiveRow, targetCc),
                HttpStatus.CONFLICT, ErrorCode.SKILL_NOT_CASTABLE);
        String noDuration = createSkill(admin, "无持续", "ACTIVE", null, null, 0,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        String noDurationRow = equipSkillRaw(caster, noDuration);
        assertCode(campaignCast(world.token(), world.campaignId(), casterCc, noDurationRow, targetCc),
                HttpStatus.CONFLICT, ErrorCode.SKILL_NOT_CASTABLE);
        String noEffect = createSkill(admin, "无效果", "ACTIVE", null, null, 1, List.of())
                .get("skillId").toString();
        String noEffectRow = equipSkillRaw(caster, noEffect);
        assertCode(campaignCast(world.token(), world.campaignId(), casterCc, noEffectRow, targetCc),
                HttpStatus.CONFLICT, ErrorCode.SKILL_NOT_CASTABLE);
        assertThat(stateRowCount(target)).as("失败都不生成状态").isZero();

        // 点数不足 → 40937（点数不变、无状态）
        String expensive = createSkill(admin, "昂贵技能", "ACTIVE", "PROFESSION", 9, 1,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        String expensiveRow = equipSkillRaw(caster, expensive);
        assertCode(campaignCast(world.token(), world.campaignId(), casterCc, expensiveRow, targetCc),
                HttpStatus.CONFLICT, ErrorCode.POINT_NOT_ENOUGH);
        assertThat(professionOf(caster)).isEqualTo(5);
        assertThat(stateRowCount(target)).isZero();
    }

    // ==================== 战役内使用物品（§41.3 第 4 行） ====================

    /**
     * 战役内使用物品：消耗从**施放者**扣、对**目标**治疗（封顶）、`health > 0` 恢复**该战役**可战斗；
     * 视图归属（`ItemUseView.characterId` = 目标）；写 `ITEM_USE` 日志；**不产生角色状态**。
     */
    @Test
    void campaignUseHealsTargetConsumesCasterItemAndRestoresCampaignCombat() {
        World world = newWorld();
        String admin = adminToken();
        String player = createUserAndLogin("it_b34_up_" + suffix, Roles.PLAYER);
        String caster = newNpcCard(world.token(), "战役用药者");
        String target = newPlayerCard(player, "战役被治疗者");
        String casterCc = campaignCharacter(world.campaignId(), caster, "ACTIVE");
        String targetCc = campaignCharacter(world.campaignId(), target, "ACTIVE");
        jdbc.update("update public.t_campaign_character set combat_status = ? where campaign_character_id = ?",
                "UNFIGHTABLE", targetCc);
        // 目标同时在另一场未结束战役里也不可战斗——本端点只恢复**本战役**那一行
        String otherCampaign = newCampaign(world, "ONGOING");
        String otherTargetCc = campaignCharacter(otherCampaign, target, "ACTIVE");
        jdbc.update("update public.t_campaign_character set combat_status = ? where campaign_character_id = ?",
                "UNFIGHTABLE", otherTargetCc);
        setHealth(target, 0, 10);
        // 目标生命 0（鬼魂态）→ 复活药水，否则这张卡加不了血（契约 §75.4 第 4 条）
        String itemId = createReviveConsumable(admin, "战役治疗药水", 10);
        String itemRowId = addCharacterItem(world.token(), caster, itemId);

        Map<String, Object> view = ok(campaignUse(world.token(), world.campaignId(), casterCc,
                itemRowId, targetCc), "战役内使用物品");
        assertThat(view.keySet()).containsExactlyInAnyOrder(
                "characterItemId", "characterId", "itemId", "itemName", "healAmount",
                "healthBefore", "healthAfter", "combatStatus", "quantityLeft", "characterItemStatus");
        assertThat(view.get("characterId")).as("§41.3：视图 characterId = 目标").isEqualTo(target);
        assertThat(view.get("characterItemId")).as("物品行来自施放者").isEqualTo(itemRowId);
        assertThat(view.get("healthBefore")).isEqualTo(0);
        assertThat(view.get("healthAfter")).isEqualTo(10);
        assertThat(view.get("combatStatus")).isEqualTo("FIGHTABLE");
        assertThat(view.get("quantityLeft")).isEqualTo(0);
        assertThat(view.get("characterItemStatus")).isEqualTo("REMOVED");

        assertThat(healthOf(target)).isEqualTo(10);
        assertThat(combatStatusOf(targetCc)).as("本战役目标行恢复可战斗").isEqualTo("FIGHTABLE");
        assertThat(combatStatusOf(otherTargetCc)).as("别的战役那一行不动").isEqualTo("UNFIGHTABLE");
        assertThat(stateRowCount(target)).as("物品使用不产生角色状态（§41.4 第 6 条）").isZero();

        assertThat(logCount("ITEM_USE", target)).isEqualTo(1);
        assertThat(lastLogDetail("ITEM_USE", target))
                .contains("\"campaignId\":\"" + world.campaignId() + "\"")
                .contains("\"casterCampaignCharacterId\":\"" + casterCc + "\"")
                .contains("\"targetCampaignCharacterId\":\"" + targetCc + "\"")
                .contains("\"itemId\":\"" + itemId + "\"")
                .contains("\"healthBefore\":0")
                .contains("\"healthAfter\":10");
    }

    /** 战役内使用物品的权限矩阵 + 参数 / 归属错误码。 */
    @Test
    void campaignUsePermissionAndValidationMatrix() {
        World world = newWorld();
        String admin = adminToken();
        String player = createUserAndLogin("it_b34_up_owner_" + suffix, Roles.PLAYER);
        String memberPlayer = createUserAndLogin("it_b34_up_member_" + suffix, Roles.PLAYER);
        String caster = newPlayerCard(player, "物品施放者");
        String casterCc = campaignCharacter(world.campaignId(), caster, "ACTIVE");
        String target = campaignCharacter(world.campaignId(),
                newNpcCard(world.token(), "物品目标"), "ACTIVE");
        setHealth(caster, 10, 10);
        String itemId = createConsumable(admin, "权限治疗药水", 10);

        String ownerRow = addCharacterItem(player, caster, itemId);
        assertThat(ok(campaignUse(player, world.campaignId(), casterCc, ownerRow, target),
                "卡主使用").get("characterId")).isEqualTo(characterOf(target));
        String shopRow = addCharacterItem(player, caster, itemId);
        assertThat(ok(campaignUse(world.token(), world.campaignId(), casterCc, shopRow, target),
                "该战役店家使用").get("characterId")).isEqualTo(characterOf(target));

        String otherShop = createShopAndLogin("it_b34_up_shop_" + suffix);
        String otherPlayer = createUserAndLogin("it_b34_up_other_" + suffix, Roles.PLAYER);
        String row = addCharacterItem(player, caster, itemId);
        assertCode(campaignUse(otherShop, world.campaignId(), casterCc, row, target),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        joinCampaign(world, memberPlayer);
        assertCode(campaignUse(memberPlayer, world.campaignId(), casterCc, row, target),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(campaignUse(otherPlayer, world.campaignId(), casterCc, row, target),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);
        String adminUser = createUserAndLogin("it_b34_up_admin_" + suffix, Roles.ADMIN);
        assertCode(campaignUse(adminUser, world.campaignId(), casterCc, row, target),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);
        assertCode(campaignUse(null, world.campaignId(), casterCc, row, target),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);

        // 缺 body / 缺 target → 40000
        assertCode(post("/api/campaigns/" + world.campaignId() + "/characters/" + casterCc
                + "/items/" + row + "/use", null, world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        // 目标 / 施放者不是本战役在用卡 → 40414（跨战役目标）
        World other = newWorld();
        String foreignCc = campaignCharacter(other.campaignId(),
                newNpcCard(world.token(), "外团物品目标"), "ACTIVE");
        assertCode(campaignUse(world.token(), world.campaignId(), casterCc, row, foreignCc),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);
        String foreignCasterCc = campaignCharacter(other.campaignId(),
                newNpcCard(world.token(), "外团物品施放者"), "ACTIVE");
        assertCode(campaignUse(world.token(), world.campaignId(), foreignCasterCc, row, target),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);

        // characterItemId 不属于施放者 → 40000（§41.4 第 8 条，与 characterSkillId 同口径）
        String foreignItemRow = addCharacterItem(world.token(), characterOf(target), itemId);
        assertCode(campaignUse(world.token(), world.campaignId(), casterCc, foreignItemRow, target),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(campaignUse(world.token(), world.campaignId(), casterCc,
                "ci_missing_" + suffix, target), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        String weaponId = ok(createItemRaw(admin, "不可用武器", "WEAPON", null), "建不可用武器")
                .get("itemId").toString();
        String weaponRow = addCharacterItem(world.token(), caster, weaponId);
        assertCode(campaignUse(world.token(), world.campaignId(), casterCc, weaponRow, target),
                HttpStatus.BAD_REQUEST, ErrorCode.ITEM_NOT_USABLE);
        String removedRow = addCharacterItemWithStatus(world.token(), caster, itemId, 1, "REMOVED");
        assertCode(campaignUse(world.token(), world.campaignId(), casterCc, removedRow, target),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_ITEM_NOT_FOUND);
    }

    /** 战役内物品治疗封顶：目标 8/10 → 10（不是 18）。 */
    @Test
    void campaignUseHealIsCappedAtMaxHealth() {
        World world = newWorld();
        String admin = adminToken();
        String caster = newNpcCard(world.token(), "封顶施放者");
        String target = newNpcCard(world.token(), "封顶目标");
        String casterCc = campaignCharacter(world.campaignId(), caster, "ACTIVE");
        String targetCc = campaignCharacter(world.campaignId(), target, "ACTIVE");
        setHealth(target, 8, 10);
        String itemId = createConsumable(admin, "封顶治疗药水", 10);
        String itemRowId = addCharacterItem(world.token(), caster, itemId);

        Map<String, Object> view = ok(campaignUse(world.token(), world.campaignId(), casterCc,
                itemRowId, targetCc), "封顶治疗");
        assertThat(view.get("healthBefore")).isEqualTo(8);
        assertThat(view.get("healthAfter")).as("min(10, 8+10) = 10").isEqualTo(10);
        assertThat(healthOf(target)).isEqualTo(10);
    }

    /**
     * 战役必须**未结束**（`PREPARING` / `ONGOING`）：已结束 / 已取消 → `40411`（按「不可见」口径，
     * 不新增错误码；Lead 2026-10-22 裁定）。否证同时断言不生成状态、不写日志、不消耗物品。
     */
    @Test
    void endedCampaignRejectsCampaignUseAndCast() {
        World world = newWorld();
        String admin = adminToken();
        String caster = newNpcCard(world.token(), "结束战役施放者");
        String target = newNpcCard(world.token(), "结束战役目标");
        String casterCc = campaignCharacter(world.campaignId(), caster, "ACTIVE");
        String targetCc = campaignCharacter(world.campaignId(), target, "ACTIVE");
        setHealth(target, 0, 10);
        String skillId = createSkill(admin, "结束战役技能", "ACTIVE", null, null, 1,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        String skillRowId = grantAndEquip(world.token(), caster, skillId);
        String itemId = createConsumable(admin, "结束战役药水", 10);
        String itemRowId = addCharacterItem(world.token(), caster, itemId);

        // 已结束（COMPLETED）→ 40411
        jdbc.update("update public.t_campaign set status = ? where campaign_id = ?",
                "COMPLETED", world.campaignId());
        assertCode(campaignCast(world.token(), world.campaignId(), casterCc, skillRowId, targetCc),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);
        assertCode(campaignUse(world.token(), world.campaignId(), casterCc, itemRowId, targetCc),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);

        // 已取消（CANCELLED）同样 → 40411
        jdbc.update("update public.t_campaign set status = ? where campaign_id = ?",
                "CANCELLED", world.campaignId());
        assertCode(campaignCast(world.token(), world.campaignId(), casterCc, skillRowId, targetCc),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);

        assertThat(stateRowCount(target)).as("被拒的施放不生成状态").isZero();
        assertThat(logCount("SKILL_CAST", target)).as("被拒的施放不写日志").isZero();
        assertThat(logCount("ITEM_USE", target)).as("被拒的使用不写日志").isZero();
        assertThat(healthOf(target)).as("被拒的使用不治疗").isZero();
        assertThat(jdbc.queryForObject("select status from public.t_character_item"
                + " where character_item_id = ?", String.class, itemRowId))
                .as("被拒的使用不消耗物品").isEqualTo("HELD");
    }

    // ==================== 战斗外物品使用不变 ====================

    /** §41.4 第 6 条：角色卡范围的使用物品**行为不变**（自用、只治疗、不产生状态）。 */
    @Test
    void characterScopedItemUseStaysSelfTargetedAndCreatesNoState() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "物品自用角色");
        setHealth(characterId, 0, 10);
        // 角色生命 0（鬼魂态）→ 复活药水（契约 §75.4 第 4 条）
        String itemId = createReviveConsumable(admin, "自用药水", 6);
        String itemRowId = addCharacterItem(world.token(), characterId, itemId);

        Map<String, Object> view = ok(post("/api/characters/" + characterId + "/items/"
                + itemRowId + "/use", null, world.token()), "战斗外自用");
        assertThat(view.get("characterId")).isEqualTo(characterId);
        assertThat(view.get("healthAfter")).isEqualTo(6);
        assertThat(stateRowCount(characterId)).isZero();
    }

    // ==================== 夹具 / 工具 ====================

    /** 一套「店家 + 已发布且已上架的剧本 + 战役 + 3×3 地图」。 */
    private record World(String token, String campaignId, String scenarioId, String mapId) {
    }

    /** 一场最小战斗：两名 NPC 参战者 + 一个「行动者已装配」的战斗技能（的 SKILL_DAMAGE 用）。 */
    private record Duel(String battleId, String actorCc, String targetCc,
                        String actorCharacter, String targetCharacter, String skillId) {
    }

    private record DataAction(Map<String, Object> view) {
    }

    private String adminToken() {
        return createUserAndLogin("it_b34_admin_" + suffix, Roles.ADMIN);
    }

    private World newWorld() {
        String token = createShopAndLogin("it_b34_shop_" + suffix + "_"
                + UUID.randomUUID().toString().substring(0, 6));
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "批次34剧本_" + UUID.randomUUID(), "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves", body(
                "bookshelfName", "批次34书架_" + UUID.randomUUID()), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        String campaignId = data(post("/api/campaigns", body(
                "campaignName", "批次34团_" + UUID.randomUUID(), "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "批次34地图_" + UUID.randomUUID(),
                "rowCount", 3, "colCount", 3, "mapType", "OUTDOOR"), token))
                .get("mapId").toString();
        return new World(token, campaignId, scenarioId, mapId);
    }

    /** 同一剧本下再开一个战役（`status` 非空时直接改库；本批只用于「一场战役一行」的判据）。 */
    private String newCampaign(World world, String status) {
        String campaignId = data(post("/api/campaigns", body(
                "campaignName", "批次34团_" + UUID.randomUUID(), "scenarioId", world.scenarioId()),
                world.token())).get("campaignId").toString();
        if (status != null) {
            jdbc.update("update public.t_campaign set status = ? where campaign_id = ?", status, campaignId);
        }
        return campaignId;
    }

    private String newNpcCard(String token, String name) {
        return data(post("/api/npc-characters",
                body("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    private String newPlayerCard(String token, String name) {
        return data(post("/api/characters",
                body("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    private String campaignCharacter(String campaignId, String characterId, String status) {
        String id = newId("cc");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)",
                id, campaignId, characterId, status, "FIGHTABLE", now, now);
        return id;
    }

    private Duel newDuel(World world, int seed) {
        String actorCharacter = newNpcCard(world.token(), "批次34甲");
        String targetCharacter = newNpcCard(world.token(), "批次34乙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter, "ACTIVE");
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter, "ACTIVE");
        String battleId = startBattle(world, seed);
        addParticipant(world.token(), battleId, actorCc);
        addParticipant(world.token(), battleId, targetCc);
        String skillId = createBattleSkillDefinition();
        equipBattleSkill(actorCharacter, skillId);
        return new Duel(battleId, actorCc, targetCc, actorCharacter, targetCharacter, skillId);
    }

    private String createBattleSkillDefinition() {
        String skillId = newId("bs");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill"
                        + " (skill_id, skill_name, skill_type, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                skillId, "战斗技能_" + suffix, "ACTIVE", "ENABLED", now, now);
        return skillId;
    }

    private void equipBattleSkill(String characterId, String skillId) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_skill"
                        + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                newId("cs"), characterId, skillId, "EQUIPPED", now, now);
    }

    private String startBattle(World world, int seed) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/battles",
                body("mapId", world.mapId(), "randomSeed", seed), world.token());
        assertThat(resp.getStatusCode()).as("建战斗应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("battleId").toString();
    }

    private void addParticipant(String token, String battleId, String campaignCharacterId) {
        ResponseEntity<Map> resp = post("/api/battles/" + battleId + "/participants",
                body("campaignCharacterId", campaignCharacterId), token);
        assertThat(resp.getStatusCode()).as("加参战者应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private String participantIdOf(String battleId, String campaignCharacterId) {
        return jdbc.queryForObject("select participant_id from public.t_battle_participant"
                        + " where battle_id = ? and campaign_character_id = ?",
                String.class, battleId, campaignCharacterId);
    }

    private String characterOf(String campaignCharacterId) {
        return jdbc.queryForObject("select character_id from public.t_campaign_character"
                + " where campaign_character_id = ?", String.class, campaignCharacterId);
    }

    // ---------- 数值 ----------

    private void setBase(String characterId, int strength, int constitution, int spirit,
                         int agility, int charm) {
        jdbc.update("update public.t_character set level = 1, strength = ?, constitution = ?,"
                        + " spirit = ?, agility = ?, charm = ?, updated_at = ? where character_id = ?",
                strength, constitution, spirit, agility, charm, LocalDateTime.now(), characterId);
    }

    private void setHealth(String characterId, int healthPoint, int maxHealthPoint) {
        jdbc.update("update public.t_character set health_point = ?, max_health_point = ?, updated_at = ?"
                + " where character_id = ?", healthPoint, maxHealthPoint, LocalDateTime.now(), characterId);
    }

    private void setPoints(String characterId, int professionPoint, int mindPoint) {
        jdbc.update("update public.t_character set profession_point = ?, mind_point = ?, updated_at = ?"
                + " where character_id = ?", professionPoint, mindPoint, LocalDateTime.now(), characterId);
    }

    private void setCharacter(String characterId, int level, int strength, int constitution,
                              int spirit, int agility, int charm, int health, int profession) {
        jdbc.update("update public.t_character set level = ?, strength = ?, constitution = ?, spirit = ?,"
                        + " agility = ?, charm = ?, health_point = ?, profession_point = ?, updated_at = ?"
                        + " where character_id = ?",
                level, strength, constitution, spirit, agility, charm, health, profession,
                LocalDateTime.now(), characterId);
    }

    private void setCharacterProfession(String characterId, int professionPoint) {
        jdbc.update("update public.t_character set profession_point = ?, updated_at = ? where character_id = ?",
                professionPoint, LocalDateTime.now(), characterId);
    }

    private Integer healthOf(String characterId) {
        return jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer professionOf(String characterId) {
        return jdbc.queryForObject("select profession_point from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private String combatStatusOf(String campaignCharacterId) {
        return jdbc.queryForObject("select combat_status from public.t_campaign_character"
                + " where campaign_character_id = ?", String.class, campaignCharacterId);
    }

    private int logCount(String actionType, String targetId) {
        return jdbc.queryForObject("select count(*) from public.t_operation_log"
                + " where action_type = ? and target_id = ?", Integer.class, actionType, targetId);
    }

    private String lastLogDetail(String actionType, String targetId) {
        List<String> details = jdbc.queryForList("select detail from public.t_operation_log"
                        + " where action_type = ? and target_id = ? order by created_at desc, log_id desc",
                String.class, actionType, targetId);
        return details.isEmpty() ? null : details.get(0);
    }

    // ---------- 定义 / 角色行（管理端 + 卡主写接口） ----------

    private Map<String, Object> createSkill(String admin, String name, String skillType,
                                            String pointType, Integer costAmount, Integer duration,
                                            List<Map<String, Object>> effects) {
        Map<String, Object> body = new HashMap<>();
        body.put("skillName", name + "_" + suffix);
        body.put("skillType", skillType);
        body.put("skillLevel", 1);
        if ("PASSIVE".equals(skillType)) {
            // 被动技能不需要消耗（契约 §107）
        } else if (pointType != null) {
            body.put("costs", List.of(Map.of("costType", pointType, "costAmount", costAmount)));
        } else {
            body.put("costs", List.of(Map.of("costType", "HEALTH", "costAmount", 1)));
        }
        if (duration != null) {
            body.put("buffDurationRounds", duration);
        }
        body.put("effects", effects);
        return ok(post("/api/skills", body, admin), "建技能应当成功");
    }

    private ResponseEntity<Map> createItemRaw(String admin, String name, String itemType, Integer healAmount) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name + "_" + suffix);
        body.put("itemType", itemType);
        body.put("volume", 0);
        body.put("stackable", "CONSUMABLE".equals(itemType) ? 1 : 0);
        if (healAmount != null) {
            body.put("healAmount", healAmount);
        }
        return post("/api/items", body, admin);
    }

    private String createConsumable(String admin, String name, int healAmount) {
        return ok(createItemRaw(admin, name, "CONSUMABLE", healAmount), "建消耗品应当成功")
                .get("itemId").toString();
    }

    /**
     * **带复活效果**的消耗品（契约 §75.4 第 4 条 / 业务规则 §32 R4）：治疗生命值 ≤ 0 的目标时，
     * 只有 `revive_effect = 1` 的物品能加血，普通物品会把生命值原样留着、回执 `healAmount = 0`。
     *
     * 本类那两条用例的目标都是「生命 0」的卡（验的是 §41.3 / §41.4 的治疗与可战斗恢复），
     * 所以夹具物品按复活药水造。`revive_effect` 的写入口（接口字段）由 `ReviveEffectFlagFlowTest` 覆盖，
     * 这里直插列只是造前置状态。
     */
    private String createReviveConsumable(String admin, String name, int healAmount) {
        String itemId = createConsumable(admin, name, healAmount);
        jdbc.update("update public.t_item set revive_effect = 1 where item_id = ?", itemId);
        return itemId;
    }

    private String grantSkill(String token, String characterId, String skillId) {
        return ok(post("/api/characters/" + characterId + "/skills", body("skillId", skillId), token),
                "授予技能应当成功").get("characterSkillId").toString();
    }

    /** 授予技能（契约 §94 起**授予即装配**：一次调用就落到 `EQUIPPED`）。 */
    private String grantAndEquip(String token, String characterId, String skillId) {
        return grantSkill(token, characterId, skillId);
    }

    /** 直接落库装配（绕过职业装配上限）：只用于「校验矩阵」里一次要装很多个技能的夹具，返回行 id。 */
    private String equipSkillRaw(String characterId, String skillId) {
        String rowId = newId("cs");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_skill"
                        + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                rowId, characterId, skillId, "EQUIPPED", now, now);
        return rowId;
    }

    private String createTalent(String admin, String name, List<Map<String, Object>> effects) {
        return ok(post("/api/talents", body("talentName", name + "_" + suffix, "talentType", "GENERAL",
                "talentLevel", 1, "effects", effects), admin), "建天赋应当成功")
                .get("talentId").toString();
    }

    private void grantTalent(String token, String characterId, String talentId) {
        ok(post("/api/characters/" + characterId + "/talents", body("talentId", talentId), token),
                "授予天赋应当成功");
    }

    /** 角色物品行（本批没有「必须已装备背包」的前置约束需要，直接落库造前置状态）。 */
    private String addCharacterItem(String token, String characterId, String itemId) {
        return addCharacterItemWithStatus(token, characterId, itemId, 1, "HELD");
    }

    private String addCharacterItemWithStatus(String token, String characterId, String itemId,
                                              int quantity, String status) {
        String id = newId("ci");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_item"
                        + " (character_item_id, character_id, item_id, equip_slot, quantity, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                id, characterId, itemId, null, quantity, status, now, now);
        return id;
    }

    private Map<String, Object> effect(String attrCode, int numValue) {
        return Map.of("attrCode", attrCode, "numValue", numValue);
    }

    // ---------- 状态行（直接落库造前置 / 回查） ----------

    private String insertState(String characterId, String attrCode, int modifierValue,
                               int remainingRounds, String status, String sourceId) {
        String id = newId("st");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_state"
                        + " (state_id, character_id, attr_code, modifier_value, source_type, source_id,"
                        + " remaining_rounds, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, characterId, attrCode, modifierValue, "SKILL", sourceId, remainingRounds, status, now, now);
        return id;
    }

    private Map<String, Object> stateRow(String characterId, String sourceId) {
        return jdbc.queryForMap("select * from public.t_character_state"
                + " where character_id = ? and source_id = ? order by created_at, state_id", characterId, sourceId);
    }

    private int stateCount(String characterId) {
        return jdbc.queryForObject("select count(*) from public.t_character_state where character_id = ?",
                Integer.class, characterId);
    }

    private int stateRowCount(String characterId) {
        return stateCount(characterId);
    }

    private Integer stateRemaining(String stateId) {
        return jdbc.queryForObject("select remaining_rounds from public.t_character_state where state_id = ?",
                Integer.class, stateId);
    }

    private Integer stateRemainingOfSkill(String characterId, String skillId) {
        return jdbc.queryForObject("select remaining_rounds from public.t_character_state"
                + " where character_id = ? and source_id = ?", Integer.class, characterId, skillId);
    }

    private String stateStatus(String stateId) {
        return jdbc.queryForObject("select status from public.t_character_state where state_id = ?",
                String.class, stateId);
    }

    // ---------- 端点 ----------

    private ResponseEntity<Map> campaignCast(String token, String campaignId, String casterCcId,
                                             String skillRowId, String targetCcId) {
        return post("/api/campaigns/" + campaignId + "/characters/" + casterCcId
                + "/skills/" + skillRowId + "/cast",
                body("targetCampaignCharacterId", targetCcId), token);
    }

    private ResponseEntity<Map> campaignUse(String token, String campaignId, String casterCcId,
                                            String characterItemId, String targetCcId) {
        return post("/api/campaigns/" + campaignId + "/characters/" + casterCcId
                + "/items/" + characterItemId + "/use",
                body("targetCampaignCharacterId", targetCcId), token);
    }

    private ResponseEntity<Map> attack(World world, Duel duel, String actorCc, String targetCc) {
        return postAction(duel.battleId(), body(
                "actionType", "SKILL_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "skillId", duel.skillId()), world.token());
    }

    private void applyBuff(String token, String battleId, String targetCc, String attrCode,
                           int modifierValue, String sourceType, String sourceId, int remainingRounds) {
        ok(post("/api/battles/" + battleId + "/buffs", body(
                "targetCampaignCharacterId", targetCc,
                "attrCode", attrCode,
                "modifierValue", modifierValue,
                "sourceType", sourceType,
                "sourceId", sourceId,
                "remainingRounds", remainingRounds), token), "施加增益");
    }

    private DataAction castSkillInBattle(World world, Duel duel, String skillId) {
        return new DataAction(ok(postAction(duel.battleId(), body(
                "actionType", "SKILL_CAST",
                "actorCampaignCharacterId", duel.actorCc(),
                "targetCampaignCharacterId", duel.targetCc(),
                "skillId", skillId), world.token()), "战斗内施放"));
    }

    /**
     * 战斗技能：真库插入一个 `ENABLED` 的 ACTIVE 技能并装到**行动者**身上。
     * （`newDuel` 需要行动者卡 id，所以这里由调用方回填——见 {@link #newDuel} 里的重载。）
     */
    private String equipBattleSkill(String characterId) {
        String skillId = newId("bs");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill"
                        + " (skill_id, skill_name, skill_type, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                skillId, "战斗技能_" + suffix, "ACTIVE", "ENABLED", now, now);
        jdbc.update("insert into public.t_character_skill"
                        + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                newId("cs"), characterId, skillId, "EQUIPPED", now, now);
        return skillId;
    }

    // ---------- 响应解析 ----------

    private String attrsPath(String characterId) {
        return "/api/characters/" + characterId + "/effective-attrs";
    }

    @SuppressWarnings("unchecked")
    private Map<String, Integer> attrMap(Map<String, Object> view, String section) {
        Object value = view.get(section);
        assertThat(value).as("字段 %s 应当是对象", section).isInstanceOf(Map.class);
        Map<String, Integer> attrs = new HashMap<>();
        ((Map<String, Object>) value).forEach(
                (key, raw) -> attrs.put(key, ((Number) raw).intValue()));
        return attrs;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listOf(Map<String, Object> view, String field) {
        Object value = view.get(field);
        assertThat(value).as("字段 %s 应当是数组", field).isInstanceOf(List.class);
        return (List<Map<String, Object>>) value;
    }

    private void joinCampaign(World world, String memberToken) {
        String userId = data(get("/api/users/me", memberToken)).get("userId").toString();
        ok(post("/api/campaigns/" + world.campaignId() + "/members", body("userId", userId),
                world.token()), "拉人进战役");
    }

    // ---------- 小工具 ----------

    private Map<String, Object> ok(ResponseEntity<Map> resp, String message) {
        assertThat(resp.getStatusCode()).as(message + "（body=%s）", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private void assertCode(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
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
