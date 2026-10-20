package com.flyfish.prd;

import com.flyfish.prd.battle.CombatStatuses;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 战斗模块端到端测试（契约 {@code docs/接口契约.md} §16；规则正本 {@code docs/业务规则契约.md} §3.5，
 * 用户 2026-10-12 逐字口径）。
 *
 * # 每个用例保护哪一条契约
 *
 * | 用例 | 契约 |
 * |---|---|
 * | create / list | §16.2 的 {@code BattleView} 字段 + §16.3「种子两种都落库、且要进响应」 |
 * | initiative ×3 | §3.2 先手两步（必然先手本批无来源 → 恒逐项比较）+ §16.1「可重复调用」 |
 * | hitValue ×2 | §16.2 第 1 步的公式 + §16.4 格子加成 `HIT` / `DODGE` 真的被读 |
 * | damage ×2 | §16.2 第 3 步的公式（本批恒 0 的项按 0 计）+ 未命中不扣血 |
 * | health to zero | §3.3「生命归零 → 本场战役不可战斗」+ 校验第 39 条 `40916` |
 * | dice replay | §16.3「同种子同序列 / 不同种子不是恒等序列」+ `hit_roll` 真的落库 |
 * | 跨界引用 | 校验第 38 条（`40413` / `40400`，且**不落库**） |
 * | 生命值归零按战役记 | 决策 34（换一场战役仍可战斗） |
 * | 移动 ×2 | §16.2 / §16.4：起止格 + `staminaCost` + 越界 / 不可通行 / 同格 / 体力不足 |
 * | 回合边界 | §3.5「每回合回满」+ 体力 / 职业点上限公式 |
 * | 权限 | §16.1 三类判定（`40300` / `40302` / `40412`）+ 在团成员可读 |
 *
 * # 夹具的一条纪律
 *
 * 「战役角色卡」（`T_CAMPAIGN_CHARACTER`）与「角色位置」本批**没有对应的写接口**
 * （玩家侧把卡放进战役、以及位置接口的批次 8 变更分别属于别的任务），所以夹具**直接落库造数据**：
 * 造的是**前置状态**，不是被测行为。所有断言仍然打在被测接口 / 库里的真实结果上。
 *
 * 属性值同理：建卡接口**刻意不接收数值列**（§5.2 / §14.2），所以公式类用例用 `UPDATE` 造数值——
 * 期望值由**本用例自己按契约算**（不抄实现的输出），因此实现一旦偏离公式就会红。
 */
class BattleFlowTest extends AbstractApiTest {

    // ==================== 契约字段 / 种子落库 ====================

    /** §16.2 的 `BattleView` 字段齐全；`randomSeed` 注入与自动生成**两种都落库**（§16.3）。 */
    @Test
    void battleCreateAndListExposeContractFieldsAndPersistSeed() {
        World world = newWorld();

        Map<String, Object> injected = data(post("/api/campaigns/" + world.campaignId() + "/battles",
                body("mapId", world.mapId(), "randomSeed", 20261013), world.token()));
        assertThat(injected.get("battleId")).isNotNull();
        assertThat(injected.get("campaignId")).isEqualTo(world.campaignId());
        assertThat(injected.get("mapId")).isEqualTo(world.mapId());
        assertThat(injected.get("status")).isEqualTo("ONGOING");
        assertThat(injected.get("roundNo")).isEqualTo(1);
        assertThat(injected.get("randomSeed")).as("注入的种子要原样进响应").isEqualTo(20261013);
        assertThat(injected.get("startedAt")).isNotNull();
        assertThat(injected.get("endedAt")).isNull();
        assertThat(injected.get("createdAt")).isNotNull();
        assertThat(injected.get("updatedAt")).isNotNull();
        // 「可复现」不能只靠实现者自己说：种子必须真的落库
        assertThat(jdbc.queryForObject("select random_seed from public.t_battle where battle_id = ?",
                Integer.class, injected.get("battleId"))).isEqualTo(20261013);

        Map<String, Object> generated = data(post("/api/campaigns/" + world.campaignId() + "/battles",
                body("mapId", world.mapId()), world.token()));
        assertThat(generated.get("randomSeed")).as("不传种子由服务端生成").isNotNull();
        assertThat(jdbc.queryForObject("select random_seed from public.t_battle where battle_id = ?",
                Integer.class, generated.get("battleId"))).as("生成的种子同样要落库")
                .isEqualTo(generated.get("randomSeed"));

        List<String> ids = dataList(get("/api/campaigns/" + world.campaignId() + "/battles", world.token()))
                .stream().map(row -> row.get("battleId").toString()).toList();
        assertThat(ids).contains(injected.get("battleId").toString(), generated.get("battleId").toString());
    }

    // ==================== 先手 ====================

    /** §3.2 第 2 步：`agility` 先比——敏捷低的即使力量更高也排在后面。 */
    @Test
    void initiativeComparesAgilityBeforeStrength() {
        World world = newWorld();
        Duel duel = newDuel(world, 1);
        String agile = duel.actorCharacter();      // 敏捷高、力量低
        String strong = duel.targetCharacter();    // 敏捷低、力量高
        setCharacter(agile, 1, 0, 0, 0, 5, 0, 10, 10, 0);
        setCharacter(strong, 1, 9, 0, 0, 1, 0, 10, 10, 0);

        List<Map<String, Object>> order = dataList(
                post("/api/battles/" + duel.battleId() + "/initiative", null, world.token()));

        assertThat(order.stream().map(row -> row.get("campaignCharacterId").toString()).toList())
                .as("先比敏捷，力量再高也不能插队").containsExactly(duel.actorCc(), duel.targetCc());
        assertThat(order.stream().map(row -> row.get("initiativeOrder")).toList()).containsExactly(1, 2);
    }

    /** §3.2 第 2 步的**逐项**比较：体质 → 魅力 → 精神依次决定名次。 */
    @Test
    void initiativeFallsThroughConstitutionCharmAndSpirit() {
        World world = newWorld();
        World w = world;
        String c1 = campaignCharacter(w.campaignId(), newNpcCard(w.token(), "丁"), "ACTIVE");
        String c2 = campaignCharacter(w.campaignId(), newNpcCard(w.token(), "丙"), "ACTIVE");
        String c3 = campaignCharacter(w.campaignId(), newNpcCard(w.token(), "乙"), "ACTIVE");
        String c4 = campaignCharacter(w.campaignId(), newNpcCard(w.token(), "甲"), "ACTIVE");
        String battleId = startBattle(w.token(), w.campaignId(), w.mapId(), 7);
        for (String cc : List.of(c1, c2, c3, c4)) {
            addParticipant(w.token(), battleId, cc);
        }

        // 四项都在 agi / str 上打平：D 靠体质胜出；B 与 C 靠魅力胜出且 C 的精神更高；A 全平最低
        setCharacter(characterOf(c1), 1, 0, 1, 0, 0, 0, 10, 10, 0);   // D：体质 1
        setCharacter(characterOf(c2), 1, 0, 0, 2, 0, 1, 10, 10, 0);   // C：魅力 1、精神 2
        setCharacter(characterOf(c3), 1, 0, 0, 0, 0, 1, 10, 10, 0);   // B：魅力 1、精神 0
        setCharacter(characterOf(c4), 1, 0, 0, 0, 0, 0, 10, 10, 0);   // A：全平最低

        List<Map<String, Object>> order = dataList(post("/api/battles/" + battleId + "/initiative", null, w.token()));

        assertThat(order.stream().map(row -> row.get("campaignCharacterId").toString()).toList())
                .as("体质 → 魅力 → 精神 逐项比较").containsExactly(c1, c2, c3, c4);
    }

    /** 先手是**纯确定性**的：同一批参战者与属性必得同一顺序；且**可以重复调用**（重算覆盖，不报错）。 */
    @Test
    void initiativeIsDeterministicAndCanBeRecalculated() {
        World world = newWorld();
        Duel duel = newDuel(world, 2);
        // 五项全平：顺序只能靠确定性的兜底（加入时间 / 参战者 id），不能靠数据库返回顺序
        setCharacter(duel.actorCharacter(), 1, 1, 1, 1, 1, 1, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 1, 1, 1, 1, 1, 10, 10, 0);

        List<Map<String, Object>> first = dataList(
                post("/api/battles/" + duel.battleId() + "/initiative", null, world.token()));
        List<Map<String, Object>> second = dataList(
                post("/api/battles/" + duel.battleId() + "/initiative", null, world.token()));

        assertThat(second.stream().map(row -> row.get("campaignCharacterId").toString()).toList())
                .as("重算得到同一顺序（可重放）")
                .isEqualTo(first.stream().map(row -> row.get("campaignCharacterId").toString()).toList());
        assertThat(second.stream().map(row -> row.get("initiativeOrder")).toList()).containsExactly(1, 2);
        assertThat(jdbc.queryForList("select initiative_order from public.t_battle_participant"
                + " where battle_id = ? order by initiative_order", Integer.class, duel.battleId()))
                .containsExactly(1, 2);
    }

    // ==================== 命中值 ====================

    /** §16.2 第 1 步：命中值 = 10 + 敏捷 + 力量 + 魅力 − 目标敏捷 **+ 出手方格 HIT − 目标格 DODGE**。 */
    @Test
    void hitValueAddsCellHitAndSubtractsTargetCellDodge() {
        World world = newWorld();
        Duel duel = newDuel(world, 3);
        setCharacter(duel.actorCharacter(), 1, 2, 0, 0, 3, 1, 10, 10, 0);     // 敏捷 3 / 力量 2 / 魅力 1
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 1, 0, 10, 10, 0);   // 目标敏捷 1
        place(duel.actorCharacter(), world.mapId(), 0, 0);
        place(duel.targetCharacter(), world.mapId(), 0, 1);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 0, 0), "HIT", 2);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 0, 1), "DODGE", 1);

        Map<String, Object> action = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));

        // 由本用例按契约算出期望值：10 + 3 + 2 + 1 − 1 + 2 − 1 = 16
        assertThat(action.get("hitValue")).isEqualTo(16);
        int roll = ((Number) action.get("hitRoll")).intValue();
        assertThat(roll).as("1d20").isBetween(1, 20);
        assertThat(action.get("isHit")).as("hitRoll ≤ hitValue 即命中")
                .isEqualTo(roll <= 16 ? 1 : 0);
        // §16.3：骰值必须真的写进库（重放要能对账）
        assertThat(jdbc.queryForObject("select hit_roll from public.t_battle_action where action_id = ?",
                Integer.class, action.get("actionId"))).isEqualTo(roll);
    }

    /**
     * §16.2 第 1 步的**符号方向**：目标敏捷修正与目标格 DODGE 都是**减项**，
     * 修正项为负可以直接把命中值压到 0 以下——那时 1d20（≥1）**永远打不中**。
     */
    @Test
    void negativeHitValueNeverHitsAndProvesSignDirection() {
        World world = newWorld();
        Duel duel = newDuel(world, 4);
        setCharacter(duel.actorCharacter(), 1, 0, 0, 0, 0, 0, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 8, 0, 10, 10, 0);   // 目标敏捷 8
        place(duel.actorCharacter(), world.mapId(), 0, 0);
        place(duel.targetCharacter(), world.mapId(), 1, 1);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 1, 1), "DODGE", 3);

        Map<String, Object> action = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));

        // 10 + 0 + 0 + 0 − 8 + 0 − 3 = −1
        assertThat(action.get("hitValue")).isEqualTo(-1);
        assertThat(action.get("isHit")).isEqualTo(0);
    }

    // ==================== 伤害 ====================

    /**
     * §16.2 第 3 步：`damageValue = 技能基础伤害(0) + 天赋修正(0) + 武器修正(0) + 力量修正 + 精神修正
     * − 目标体质修正 − 目标魅力修正 − 目标减伤(0) + 出手方格 DAMAGE − 目标格 DAMAGE_REDUCTION`。
     *
     * 本例把命中值推到 20 以上（骰面最大值），让「命中」必然发生，于是伤害公式可以被精确钉住
     * ——**若有人把「天赋 / 武器 / 技能基础 / 目标减伤」写成非 0，这个期望值立刻对不上**。
     */
    @Test
    void skillDamageUsesOnlyStrengthSpiritMinusTargetDefencesAndCellDamage() {
        World world = newWorld();
        Duel duel = newDuel(world, 5);
        setCharacter(duel.actorCharacter(), 1, 4, 0, 6, 6, 11, 10, 10, 0);   // 力量 4 / 精神 6
        setCharacter(duel.targetCharacter(), 1, 0, 2, 0, 0, 1, 20, 10, 0);   // 体质 2 / 魅力 1，生命 20
        place(duel.actorCharacter(), world.mapId(), 1, 0);
        place(duel.targetCharacter(), world.mapId(), 1, 1);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 1, 0), "DAMAGE", 3);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 1, 1), "DAMAGE_REDUCTION", 1);

        Map<String, Object> action = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));

        assertThat(action.get("isHit")).as("命中值 10+6+4+11=31 ≥ 骰面上限，必中").isEqualTo(1);
        // 0 + 0 + 0 + 4 + 6 − 2 − 1 − 0 + 3 − 1 = 9
        assertThat(action.get("damageValue")).isEqualTo(9);
        assertThat(action.get("healthBefore")).isEqualTo(20);
        assertThat(action.get("healthAfter")).isEqualTo(11);
        assertThat(action.get("targetParticipantId")).as("行动记录指向目标的参战者行")
                .isEqualTo(jdbc.queryForObject("select participant_id from public.t_battle_participant"
                        + " where battle_id = ? and campaign_character_id = ?",
                        String.class, duel.battleId(), duel.targetCc()));
        assertThat(action.get("skillId")).isEqualTo(duel.skillId());
        assertThat(jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, duel.targetCharacter())).as("扣血要落库").isEqualTo(11);
    }

    /** §16.2 第 3 步的**未命中**：伤害相关字段全 `null`、**不扣生命**。 */
    @Test
    void missLeavesDamageFieldsNullAndHealthUntouched() {
        World world = newWorld();
        Duel duel = newDuel(world, 6);
        setCharacter(duel.actorCharacter(), 1, 0, 0, 0, 0, 0, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 9, 0, 20, 10, 0);   // 目标敏捷 9
        place(duel.actorCharacter(), world.mapId(), 2, 0);
        place(duel.targetCharacter(), world.mapId(), 2, 1);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 2, 1), "DODGE", 3);    // 命中值 10 − 9 − 3 = −2

        Map<String, Object> action = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));

        assertThat(action.get("isHit")).as("命中值 −2，1d20 永远打不中").isEqualTo(0);
        assertThat(action.get("damageValue")).isNull();
        assertThat(action.get("healthBefore")).isNull();
        assertThat(action.get("healthAfter")).isNull();
        assertThat(jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, duel.targetCharacter())).as("未命中不扣生命").isEqualTo(20);
        assertThat(jdbc.queryForObject("select damage_value from public.t_battle_action where action_id = ?",
                Integer.class, action.get("actionId"))).as("未命中时库里也留空，不是 0").isNull();
    }

    /**
     * §3.3：生命值**恰好归零** ⇒ 该角色在**本场战役**进入「不可战斗」，且**不得再发起战斗行动**（`40916`）。
     * 同时钉住「不新增阵亡 / 退役」：`T_CHARACTER.status` 一个码值都不动。
     */
    @Test
    void healthExactlyZeroMarksUnfightableAndBlocksFurtherActions() {
        World world = newWorld();
        Duel duel = newDuel(world, 7);
        setCharacter(duel.actorCharacter(), 1, 5, 0, 0, 6, 10, 10, 10, 0);   // 必中
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 5, 10, 0);    // 生命 5，刚好等于这一击的伤害
        String targetStatusBefore = jdbc.queryForObject(
                "select status from public.t_character where character_id = ?", String.class, duel.targetCharacter());

        Map<String, Object> action = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));

        assertThat(action.get("damageValue")).isEqualTo(5);      // 力量修正 5
        assertThat(action.get("healthBefore")).isEqualTo(5);
        assertThat(action.get("healthAfter")).as("恰好归零也算不可战斗").isEqualTo(0);
        assertThat(jdbc.queryForObject("select combat_status from public.t_campaign_character"
                + " where campaign_character_id = ?", String.class, duel.targetCc()))
                .isEqualTo(CombatStatuses.UNFIGHTABLE);
        assertThat(jdbc.queryForObject("select status from public.t_character where character_id = ?",
                String.class, duel.targetCharacter())).as("角色卡自身的状态不动（没有阵亡 / 退役）")
                .isEqualTo(targetStatusBefore);

        // 先给目标一个**合法落点**：这样 MOVE 若被放行就会成功，
        // **唯一的拒绝理由只剩「不可战斗」**——「行动者没有位置记录」是本实现自己的额外守卫，
        // 契约里没有它（§16.2 的动作字段表只有 40413 / 40916 / 40917 与坐标地形体力那几条），
        // 所以不该让这道守卫的顺序成为这条判据的失败原因。
        place(duel.targetCharacter(), world.mapId(), 1, 1);

        // 已经不可战斗的角色再发起行动 → 40916，并且**不写行动记录**
        assertCode(move(world, duel, duel.targetCc(), 0, 1), HttpStatus.CONFLICT, ErrorCode.CHARACTER_NOT_FIGHTABLE);
        assertCode(attack(world, duel, duel.targetCc(), duel.actorCc(), duel.skillId()),
                HttpStatus.CONFLICT, ErrorCode.CHARACTER_NOT_FIGHTABLE);
        assertThat(jdbc.queryForObject("select count(*) from public.t_battle_action where battle_id = ?",
                Integer.class, duel.battleId())).as("被拒的行动不落库").isEqualTo(1);
    }

    /** 决策 34：「不可战斗」**按战役记**——同一张角色卡换一场战役仍然是可战斗的。 */
    @Test
    void unfightableIsRecordedPerCampaignNotPerCharacterCard() {
        World first = newWorld();
        Duel duel = newDuel(first, 8);
        setCharacter(duel.actorCharacter(), 1, 5, 0, 0, 6, 10, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 5, 10, 0);
        data(attack(first, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        assertThat(jdbc.queryForObject("select combat_status from public.t_campaign_character"
                + " where campaign_character_id = ?", String.class, duel.targetCc()))
                .isEqualTo(CombatStatuses.UNFIGHTABLE);

        // 另一个战役：同一张角色卡再入一场，combat_status 是另一行、仍是可战斗
        World second = newWorldFor(first.token(), 2, 2);
        String cc = campaignCharacter(second.campaignId(), duel.targetCharacter(), "ACTIVE");
        String battleId = startBattle(second.token(), second.campaignId(), second.mapId(), 9);
        Map<String, Object> participant = addParticipant(second.token(), battleId, cc);
        assertThat(participant.get("combatStatus")).isEqualTo(CombatStatuses.FIGHTABLE);

        String skillId = newSkill("第二场的技能");
        equip(duel.targetCharacter(), skillId);
        place(duel.targetCharacter(), second.mapId(), 0, 0);
        assertThat(move(second, battleId, cc, 0, 1).getStatusCode())
                .as("在第二场战役里他还能行动").isEqualTo(HttpStatus.OK);
    }

    // ==================== 掷骰可复现 ====================

    /**
     * §16.3 的两半**必须同时成立**：同种子 → 同一串骰值；不同种子 → **不是**恒等序列
     * （否则"可复现"是假的：任何实现只要忽略种子都能满足前半句）。
     *
     * 同时验 `hit_roll` 真的落库：库里那串骰值与响应里的一模一样。
     */
    @Test
    void sameSeedReplaysSameHitRollSequenceAndDifferentSeedDoesNot() {
        World world = newWorld();
        Duel duel = newDuel(world, 424242);
        setCharacter(duel.actorCharacter(), 1, 1, 0, 1, 1, 1, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 100000, 10, 0);
        String replayBattle = startBattle(world.token(), world.campaignId(), world.mapId(), 424242);
        addParticipant(world.token(), replayBattle, duel.actorCc());
        addParticipant(world.token(), replayBattle, duel.targetCc());
        String otherSeedBattle = startBattle(world.token(), world.campaignId(), world.mapId(), 424243);
        addParticipant(world.token(), otherSeedBattle, duel.actorCc());
        addParticipant(world.token(), otherSeedBattle, duel.targetCc());

        List<Integer> firstRun = hitRolls(attackMany(world.token(), duel.battleId(),
                duel.actorCc(), duel.targetCc(), duel.skillId(), 6));
        List<Integer> replay = hitRolls(attackMany(world.token(), replayBattle,
                duel.actorCc(), duel.targetCc(), duel.skillId(), 6));
        List<Integer> otherSeed = hitRolls(attackMany(world.token(), otherSeedBattle,
                duel.actorCc(), duel.targetCc(), duel.skillId(), 6));

        assertThat(firstRun).as("同种子同序列").isEqualTo(replay);
        assertThat(otherSeed).as("不同种子不是恒等序列").isNotEqualTo(firstRun);
        assertThat(firstRun).hasSize(6);
        // 每次掷骰的骰值都写进库（重放 = 重放请求 + 对账历史）
        List<Integer> stored = jdbc.queryForList("select hit_roll from public.t_battle_action"
                + " where battle_id = ? and hit_roll is not null", Integer.class, duel.battleId());
        assertThat(stored).containsExactlyInAnyOrderElementsOf(firstRun);
    }

    // ==================== 引用边界 ====================

    /** 校验第 38 条：别场战斗的参战者 → `40413`、别场战役的角色卡 → `40400`，**都不得落库**。 */
    @Test
    void crossBattleAndCrossCampaignReferencesAreRejected() {
        World world = newWorld();
        Duel duel = newDuel(world, 10);
        Duel other = newDuel(world, 11);   // 同一战役里的第二场战斗

        // 别场战斗的参战者：查询带 battle_id 条件 → 查不出来
        assertCode(attack(world, duel, other.actorCc(), duel.targetCc(), duel.skillId()),
                HttpStatus.NOT_FOUND, ErrorCode.BATTLE_PARTICIPANT_NOT_FOUND);
        assertCode(attack(world, duel, duel.actorCc(), other.targetCc(), duel.skillId()),
                HttpStatus.NOT_FOUND, ErrorCode.BATTLE_PARTICIPANT_NOT_FOUND);

        // 别场战役的角色卡：不属于这一场战役
        World stranger = newWorldFor(world.token(), 2, 2);
        String strangerCc = campaignCharacter(stranger.campaignId(),
                newNpcCard(stranger.token(), "外团角色"), "ACTIVE");
        assertCode(post("/api/battles/" + duel.battleId() + "/participants",
                body("campaignCharacterId", strangerCc), world.token()),
                HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND);

        assertThat(jdbc.queryForObject("select count(*) from public.t_battle_action where battle_id = ?",
                Integer.class, duel.battleId())).as("被拒的行动 / 参战者都不得落库").isEqualTo(0);
        assertThat(jdbc.queryForObject("select count(*) from public.t_battle_participant where battle_id = ?",
                Integer.class, duel.battleId())).isEqualTo(2);
    }

    /** 参战者的两张卡校验：重复加 → `40918`；不存在 / 不是「在用」→ `40400`。 */
    @Test
    void duplicateParticipantAndUnusableCardAreRejected() {
        World world = newWorld();
        Duel duel = newDuel(world, 12);
        String battleId = duel.battleId();

        assertCode(post("/api/battles/" + battleId + "/participants",
                body("campaignCharacterId", duel.actorCc()), world.token()),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_PARTICIPANT_EXISTS);

        assertCode(post("/api/battles/" + battleId + "/participants",
                body("campaignCharacterId", "it_no_such_cc_" + suffix), world.token()),
                HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND);

        String inactive = campaignCharacter(world.campaignId(), newNpcCard(world.token(), "停用卡"), "INACTIVE");
        assertCode(post("/api/battles/" + battleId + "/participants",
                body("campaignCharacterId", inactive), world.token()),
                HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND);
    }

    // ==================== 参数校验 ====================

    /** `actionType` 只收 `MOVE` / `SKILL_DAMAGE`；`randomSeed` 必须是整数（§16.5 → `40000`）。 */
    @Test
    void actionTypeAndRandomSeedAreValidated() {
        World world = newWorld();
        Duel duel = newDuel(world, 13);
        String path = "/api/battles/" + duel.battleId() + "/actions";

        Map<String, Object> weapon = body("actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", duel.actorCc(),
                "targetCampaignCharacterId", duel.targetCc(), "skillId", duel.skillId());
        assertCode(post(path, weapon, world.token()), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        Map<String, Object> unknown = body("actionType", "TELEPORT", "actorCampaignCharacterId", duel.actorCc());
        assertCode(post(path, unknown, world.token()), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        Map<String, Object> moveWithoutCoords = body("actionType", "MOVE",
                "actorCampaignCharacterId", duel.actorCc());
        assertCode(post(path, moveWithoutCoords, world.token()), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        Map<String, Object> skillWithoutSkillId = body("actionType", "SKILL_DAMAGE",
                "actorCampaignCharacterId", duel.actorCc(), "targetCampaignCharacterId", duel.targetCc());
        assertCode(post(path, skillWithoutSkillId, world.token()), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        assertCode(post("/api/campaigns/" + world.campaignId() + "/battles",
                body("mapId", world.mapId(), "randomSeed", "abc"), world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
    }

    /** 战斗必须挂在该战役所用剧本下的地图上 → 别的战役的地图 / 不存在的地图都是 `40407`。 */
    @Test
    void mapMustBelongToTheCampaignScenario() {
        World world = newWorld();
        World other = newWorldFor(world.token(), 2, 2);

        assertCode(post("/api/campaigns/" + world.campaignId() + "/battles",
                body("mapId", other.mapId()), world.token()),
                HttpStatus.NOT_FOUND, ErrorCode.MAP_NOT_FOUND);
        assertCode(post("/api/campaigns/" + world.campaignId() + "/battles",
                body("mapId", "it_no_such_map_" + suffix), world.token()),
                HttpStatus.NOT_FOUND, ErrorCode.MAP_NOT_FOUND);
        // 不存在的地图不能建战斗：库里一场都没多出来
        assertThat(jdbc.queryForObject("select count(*) from public.t_battle where campaign_id = ?",
                Integer.class, world.campaignId())).isEqualTo(0);
    }

    /** 已结束的战斗：`initiative` / `actions` / `participants` / `rounds/next` / `finish` 全部 `40917`。 */
    @Test
    void finishedBattleRejectsEveryWriteWith40917() {
        World world = newWorld();
        Duel duel = newDuel(world, 14);
        String battleId = duel.battleId();

        Map<String, Object> finished = data(post("/api/battles/" + battleId + "/finish", null, world.token()));
        assertThat(finished.get("status")).isEqualTo("FINISHED");
        assertThat(finished.get("endedAt")).isNotNull();

        assertCode(post("/api/battles/" + battleId + "/finish", null, world.token()),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_ENDED);
        assertCode(post("/api/battles/" + battleId + "/initiative", null, world.token()),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_ENDED);
        assertCode(post("/api/battles/" + battleId + "/rounds/next", null, world.token()),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_ENDED);
        assertCode(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_ENDED);
        assertCode(post("/api/battles/" + battleId + "/participants",
                body("campaignCharacterId", campaignCharacter(world.campaignId(),
                        newNpcCard(world.token(), "迟到的人"), "ACTIVE")), world.token()),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_ENDED);

        // 读接口照常，且状态是终态
        assertThat(data(get("/api/battles/" + battleId, world.token())).get("status")).isEqualTo("FINISHED");
    }

    // ==================== 参战者视图 ====================

    /**
     * `BattleParticipantView` 的派生字段：`characterName` 从 `T_CHARACTER` 取、
     * `combatStatus` 从 `T_CAMPAIGN_CHARACTER` 取、`initiativeOrder` 结算前为 `null`。
     */
    @Test
    void participantViewDerivesNameAndCampaignCombatStatus() {
        World world = newWorld();
        Duel duel = newDuel(world, 15);

        Map<String, Object> before = participantOf(duel.battleId(), duel.actorCc(), world.token());
        assertThat(before.get("participantId")).isNotNull();
        assertThat(before.get("battleId")).isEqualTo(duel.battleId());
        assertThat(before.get("characterName")).as("角色名派生自 T_CHARACTER").isNotNull();
        assertThat(before.get("combatStatus")).isEqualTo(CombatStatuses.FIGHTABLE);
        assertThat(before.get("initiativeOrder")).as("结算先手前为 null").isNull();
        assertThat(before.get("createdAt")).isNotNull();

        // 库里改战役角色卡的 combat_status（模拟别场打完后进入不可战斗）→ 派生字段跟着变
        jdbc.update("update public.t_campaign_character set combat_status = ? where campaign_character_id = ?",
                CombatStatuses.UNFIGHTABLE, duel.targetCc());
        Map<String, Object> after = participantOf(duel.battleId(), duel.targetCc(), world.token());
        assertThat(after.get("combatStatus")).as("派生自 T_CAMPAIGN_CHARACTER，前端一眼看出谁倒下了")
                .isEqualTo(CombatStatuses.UNFIGHTABLE);
    }

    /**
     * §16.2 第 6 步的**另一半**：「进入战斗时回满」落在**加参战者**那一刻——
     * 一个探索时被扣过体力的角色，加入战斗后体力回到上限（探索移动不回满，这是区别所在）。
     */
    @Test
    void addingParticipantRefillsStaminaToCap() {
        World world = newWorld();
        String card = newNpcCard(world.token(), "探索时跑过图的角色");
        // 等级 3、敏捷 4 → 上限 10；探索扣到只剩 2
        setCharacter(card, 3, 0, 0, 0, 4, 0, 10, 2, 0);
        String cc = campaignCharacter(world.campaignId(), card, "ACTIVE");
        String battleId = startBattle(world.token(), world.campaignId(), world.mapId(), 22);

        addParticipant(world.token(), battleId, cc);

        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, card)).as("进入战斗时回满").isEqualTo(10);
        assertThat(jdbc.queryForObject("select max_stamina_point from public.t_character where character_id = ?",
                Integer.class, card)).isEqualTo(10);
    }

    // ==================== 战斗移动 ====================

    /** 战斗中的移动：写 `T_BATTLE_ACTION`（起止格 + `staminaCost`）、扣体力、位置跟着走。 */
    @Test
    void battleMoveRecordsStartEndAndDeductsStamina() {
        World world = newWorld();
        Duel duel = newDuel(world, 16);
        setCharacter(duel.actorCharacter(), 1, 1, 1, 1, 1, 1, 10, 5, 0);
        place(duel.actorCharacter(), world.mapId(), 0, 0);
        setCell(world.mapId(), 0, 1, 1, 3);

        Map<String, Object> action = data(move(world, duel, duel.actorCc(), 0, 1));

        assertThat(action.get("actionType")).isEqualTo("MOVE");
        assertThat(action.get("fromRowNo")).isEqualTo(0);
        assertThat(action.get("fromColNo")).isEqualTo(0);
        assertThat(action.get("toRowNo")).isEqualTo(0);
        assertThat(action.get("toColNo")).isEqualTo(1);
        assertThat(action.get("staminaCost")).isEqualTo(3);
        assertThat(action.get("hitValue")).isNull();
        assertThat(action.get("hitRoll")).isNull();
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("扣该格的 move_cost").isEqualTo(2);
        assertThat(jdbc.queryForObject("select stamina_cost from public.t_battle_action where action_id = ?",
                Integer.class, action.get("actionId"))).as("移动也写行动记录").isEqualTo(3);
        assertThat(jdbc.queryForObject("select col_no from public.t_character_position"
                + " where character_id = ? and map_id = ?", Integer.class, duel.actorCharacter(), world.mapId()))
                .isEqualTo(1);
    }

    /**
     * 移动的四条负向守卫，各自打在**具体错误码**上：
     * 越界 `40003`、不可通行 `40009`、同格已有角色 `40913`、体力不足 `40915`；
     * 并证明**体力不会被扣成负数**、被拒的移动不落行动记录。
     */
    @Test
    void moveRejectsOutOfRangeImpassableOccupiedAndUnaffordable() {
        World world = newWorld();
        Duel duel = newDuel(world, 17);
        setCharacter(duel.actorCharacter(), 1, 1, 1, 1, 1, 1, 10, 3, 0);
        place(duel.actorCharacter(), world.mapId(), 0, 0);

        // ① 越界
        assertCode(move(world, duel, duel.actorCc(), 9, 9), HttpStatus.BAD_REQUEST, ErrorCode.CELL_COORD_OUT_OF_RANGE);
        // ② 不可通行
        setCell(world.mapId(), 0, 1, 0, 1);
        assertCode(move(world, duel, duel.actorCc(), 0, 1), HttpStatus.BAD_REQUEST,
                ErrorCode.TARGET_CELL_NOT_PASSABLE);
        // ③ 同格已有别的角色（应用层校验第 35 条）
        setCell(world.mapId(), 1, 1, 1, 1);
        place(duel.targetCharacter(), world.mapId(), 1, 1);
        assertCode(move(world, duel, duel.actorCc(), 1, 1), HttpStatus.CONFLICT,
                ErrorCode.CELL_OCCUPIED_BY_CHARACTER);
        // ④ 体力不足：move_cost 10 > 体力 3
        setCell(world.mapId(), 2, 2, 1, 10);
        assertCode(move(world, duel, duel.actorCc(), 2, 2), HttpStatus.CONFLICT, ErrorCode.STAMINA_NOT_ENOUGH);

        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("体力不能被扣成负数").isEqualTo(3);
        assertThat(jdbc.queryForObject("select row_no from public.t_character_position"
                + " where character_id = ? and map_id = ?", Integer.class, duel.actorCharacter(), world.mapId()))
                .as("被拒的移动不改变位置").isEqualTo(0);
        assertThat(jdbc.queryForObject("select count(*) from public.t_battle_action where battle_id = ?",
                Integer.class, duel.battleId())).as("被拒的移动不落库").isEqualTo(0);
    }

    /**
     * **Q2 统一口径**：体力 `NULL` = **未初始化 → 视为满值**（上限 = 等级×2 + 敏捷修正；
     * `level` NULL 视为 1、`agility` NULL 视为 0），扣减时**当前值与上限一并落库**。
     *
     * 旧读法（`NULL → 0`）下这条必红：未初始化的角色会被 `40915` 拒掉、连正常移动都走不动。
     */
    @Test
    void nullStaminaIsTreatedAsFullAndDeductWritesCurrentWithCap() {
        World world = newWorld();
        Duel duel = newDuel(world, 20);
        // 等级 3、敏捷 4 → 上限 = 3×2 + 4 = 10；体力两列都是 NULL（未初始化）
        setCharacter(duel.actorCharacter(), 3, 0, 0, 0, 4, 0, 10, 0, 0);
        jdbc.update("update public.t_character set stamina_point = null, max_stamina_point = null"
                + " where character_id = ?", duel.actorCharacter());
        place(duel.actorCharacter(), world.mapId(), 0, 0);
        setCell(world.mapId(), 0, 1, 1, 3);

        Map<String, Object> action = data(move(world, duel, duel.actorCc(), 0, 1));

        assertThat(action.get("staminaCost")).isEqualTo(3);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("NULL 视为满值 10，扣 3 得 7").isEqualTo(7);
        assertThat(jdbc.queryForObject("select max_stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("扣减时上限一并落库").isEqualTo(10);
    }

    /** Q2 的另外两半：`level` / `agility` 也为 NULL 时上限退化为 `1×2 + 0 = 2`；超扣 `40915` 且不得为负。 */
    @Test
    void nullLevelAndAgilityFallBackToTwoPointsAndOverdrawIsRejected() {
        World world = newWorld();
        Duel duel = newDuel(world, 21);
        jdbc.update("update public.t_character set level = null, agility = null,"
                + " stamina_point = null, max_stamina_point = null where character_id = ?", duel.actorCharacter());
        place(duel.actorCharacter(), world.mapId(), 0, 0);

        // 上限 2 < 3 → 40915，且被拒时一列都不写（仍是 NULL）
        setCell(world.mapId(), 0, 1, 1, 3);
        assertCode(move(world, duel, duel.actorCc(), 0, 1), HttpStatus.CONFLICT, ErrorCode.STAMINA_NOT_ENOUGH);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("被拒时不落库").isNull();

        // 2 ≤ 上限 2 → 允许，落 0 / 2
        setCell(world.mapId(), 0, 2, 1, 2);
        assertThat(move(world, duel, duel.actorCc(), 0, 2).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).isEqualTo(0);
        assertThat(jdbc.queryForObject("select max_stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).isEqualTo(2);

        // 已经没有体力了：再走一格 → 40915，且**不得为负**
        setCell(world.mapId(), 1, 0, 1, 1);
        assertCode(move(world, duel, duel.actorCc(), 1, 0), HttpStatus.CONFLICT, ErrorCode.STAMINA_NOT_ENOUGH);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("体力不得为负").isEqualTo(0);
    }

    // ==================== 回合边界 ====================

    /**
     * §3.5「每回合回满」：`round_no + 1`，体力点与职业点回满到**上限公式**
     * （体力 = 等级×2 + 敏捷修正；职业 = 等级×10；本批天赋 / 物品修正为 0）；
     * **心灵点不回满**（店家手动发放）。
     */
    @Test
    void roundBoundaryRefillsStaminaAndProfessionPointsButNotMindPoints() {
        World world = newWorld();
        Duel duel = newDuel(world, 18);
        // 等级 3、敏捷 4 → 体力上限 = 3×2 + 4 = 10；职业点上限 = 3×10 = 30
        setCharacter(duel.actorCharacter(), 3, 0, 0, 0, 4, 0, 10, 0, 0);
        jdbc.update("update public.t_character set mind_point = 7 where character_id = ?", duel.actorCharacter());
        setCharacter(duel.targetCharacter(), 2, 0, 0, 0, 1, 0, 10, 0, 0);

        Map<String, Object> battle = data(post("/api/battles/" + duel.battleId() + "/rounds/next", null, world.token()));

        assertThat(battle.get("roundNo")).isEqualTo(2);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).isEqualTo(10);
        assertThat(jdbc.queryForObject("select max_stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("上限落点列与公式一致").isEqualTo(10);
        assertThat(jdbc.queryForObject("select profession_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).isEqualTo(30);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.targetCharacter())).as("全体参战者都回满").isEqualTo(5);
        assertThat(jdbc.queryForObject("select mind_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("心灵点不回满").isEqualTo(7);
    }

    /**
     * **`level` 为 NULL 一律视为 1**（Lead 裁定：全队只留一条读法）——
     * 于是职业点上限 = `1 × 10 = 10`，体力上限 = `1 × 2 + 敏捷 4 = 6`。
     *
     * 与「等级真的是 0」必须可区分：所以库里写的是 **NULL**，不是 0。
     */
    @Test
    void nullLevelMeansOneForProfessionPointCap() {
        World world = newWorld();
        Duel duel = newDuel(world, 23);
        jdbc.update("update public.t_character set level = null, agility = 4, stamina_point = 1,"
                + " profession_point = 1, max_stamina_point = 1 where character_id = ?", duel.actorCharacter());

        data(post("/api/battles/" + duel.battleId() + "/rounds/next", null, world.token()));

        assertThat(jdbc.queryForObject("select profession_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("level NULL 视为 1 → 上限 1×10").isEqualTo(10);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("体力上限 = 1×2 + 敏捷 4 = 6").isEqualTo(6);
    }

    // ==================== 权限 ====================

    /**
     * §16.1 的三类判定 + §14.1 的战役可见性：
     * 玩家调写接口 → `40300`；别的店家 → `40302`；不在团的人读 → `40412` / `40411`；
     * **在团成员（参战玩家）读得到**；未登录 → `401`。
     */
    @Test
    void writeIsShopOnlyAndReadFollowsCampaignVisibility() {
        World world = newWorld();
        Duel duel = newDuel(world, 19);
        String otherShop = createShopAndLogin("it_bt_other_" + suffix);
        String member = createUserAndLogin("it_bt_member_" + suffix, Roles.PLAYER);
        String outsider = createUserAndLogin("it_bt_outsider_" + suffix, Roles.PLAYER);

        // 在团成员：拉进战役 + 把他的卡放进参战名单（"参战玩家"）
        post("/api/campaigns/" + world.campaignId() + "/members",
                body("userId", userIdOf(member)), world.token());
        String memberCard = data(post("/api/characters", body("characterName", "参战玩家的卡"), member))
                .get("characterId").toString();
        String memberCc = campaignCharacter(world.campaignId(), memberCard, "ACTIVE");
        addParticipant(world.token(), duel.battleId(), memberCc);

        // 玩家账号调写接口 → 40300（Controller 上的角色守卫，进不了服务层）
        assertCode(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId(), member),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertCode(post("/api/campaigns/" + world.campaignId() + "/battles",
                body("mapId", world.mapId()), member), HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);

        // 别的店家：是店家但不是这个战役的店家 → 40302
        assertCode(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId(), otherShop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(get("/api/campaigns/" + world.campaignId() + "/battles", otherShop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(get("/api/battles/" + duel.battleId(), otherShop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);

        // 不在团的玩家：不可见 → 战斗详情 40412、战役战斗列表 40411
        assertCode(get("/api/battles/" + duel.battleId(), outsider),
                HttpStatus.NOT_FOUND, ErrorCode.BATTLE_NOT_FOUND);
        assertCode(get("/api/campaigns/" + world.campaignId() + "/battles", outsider),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);

        // 参战玩家（在团成员）读得到，并且能看到参战名单
        Map<String, Object> detail = data(get("/api/battles/" + duel.battleId(), member));
        assertThat(detail.get("battleId")).isEqualTo(duel.battleId());
        assertThat((List<?>) detail.get("participants")).hasSize(3);
        assertThat(get("/api/campaigns/" + world.campaignId() + "/battles", member).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        // 未登录 → 401（统一响应包装）
        assertCode(get("/api/battles/" + duel.battleId(), null),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
    }

    // ==================== 夹具 ====================

    /** 一套"店家 + 已发布且已上架的剧本 + 战役 + n×m 地图"。 */
    private record World(String token, String campaignId, String mapId) {
    }

    /**
     * 一场最小战斗：两个参战者 + 一个「行动者已装配」的技能。
     *
     * 两个参战者的角色卡分别记在 {@code actorCharacter} / {@code targetCharacter} 上，
     * 战役角色卡 id 记在 {@code actorCc} / {@code targetCc} 上（公式类用例要按 id 写属性 / 位置）。
     */
    private record Duel(String battleId, String actorCc, String targetCc,
                        String actorCharacter, String targetCharacter, String skillId) {
    }

    private World newWorld() {
        return newWorldFor(createShopAndLogin("it_bt_shop_" + suffix), 3, 3);
    }

    private World newWorldFor(String token, int rows, int cols) {
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "战斗剧本_" + UUID.randomUUID(), "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        // 批次 27（契约 §34.2 第 1 行）：章节先发布，剧本才能发布（否则 40930）
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "书架_" + UUID.randomUUID()), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        String campaignId = data(post("/api/campaigns",
                body("campaignName", "战斗团_" + UUID.randomUUID(), "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "战斗地图_" + UUID.randomUUID(),
                "rowCount", rows, "colCount", cols, "mapType", "OUTDOOR"), token))
                .get("mapId").toString();
        return new World(token, campaignId, mapId);
    }

    private Duel newDuel(World world, int seed) {
        String actorCharacter = newNpcCard(world.token(), "战斗者甲");
        String targetCharacter = newNpcCard(world.token(), "战斗者乙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter, "ACTIVE");
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter, "ACTIVE");
        String battleId = startBattle(world.token(), world.campaignId(), world.mapId(), seed);
        addParticipant(world.token(), battleId, actorCc);
        addParticipant(world.token(), battleId, targetCc);
        String skillId = newSkill("测试技能");
        equip(actorCharacter, skillId);
        return new Duel(battleId, actorCc, targetCc, actorCharacter, targetCharacter, skillId);
    }

    private String newNpcCard(String token, String name) {
        return data(post("/api/npc-characters", body("characterName", name + "_" + suffix), token))
                .get("characterId").toString();
    }

    private String newSkill(String name) {
        String skillId = newId("s");
        jdbc.update("insert into public.t_skill (skill_id, skill_name, status, created_at, updated_at)"
                + " values (?, ?, ?, ?, ?)", skillId, name + "_" + suffix, "ENABLED",
                LocalDateTime.now(), LocalDateTime.now());
        return skillId;
    }

    private void equip(String characterId, String skillId) {
        jdbc.update("insert into public.t_character_skill"
                + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                + " values (?, ?, ?, ?, ?, ?)",
                newId("cs"), characterId, skillId, "EQUIPPED", LocalDateTime.now(), LocalDateTime.now());
    }

    /**
     * 战役角色卡（`T_CAMPAIGN_CHARACTER`）。**直接落库是有意的**：本批没有"把角色卡放进战役"的
     * 写接口（属玩家侧的后续批次），夹具造的是前置状态。
     *
     * 第三个参数是 `CAMPAIGN_CHARACTER_STATUS`（在用 / 已停用）；`combat_status` 一律从
     * 「可战斗」起步——「不可战斗」由被测的战斗结算去写。
     */
    private String campaignCharacter(String campaignId, String characterId, String campaignCharacterStatus) {
        String id = newId("cc");
        jdbc.update("insert into public.t_campaign_character"
                + " (campaign_character_id, campaign_id, character_id, status, combat_status, created_at, updated_at)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                id, campaignId, characterId, campaignCharacterStatus, CombatStatuses.FIGHTABLE,
                LocalDateTime.now(), LocalDateTime.now());
        return id;
    }

    /** 数值列（建卡接口刻意不收，见 §5.2 / §14.2）。 */
    private void setCharacter(String characterId, int level, int strength, int constitution, int spirit,
                              int agility, int charm, int health, int stamina, int profession) {
        jdbc.update("update public.t_character set level = ?, strength = ?, constitution = ?, spirit = ?,"
                        + " agility = ?, charm = ?, health_point = ?, stamina_point = ?, profession_point = ?,"
                        + " updated_at = ? where character_id = ?",
                level, strength, constitution, spirit, agility, charm, health, stamina, profession,
                LocalDateTime.now(), characterId);
    }

    private void place(String characterId, String mapId, int rowNo, int colNo) {
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("p"), characterId, mapId, rowNo, colNo, "ON_MAP",
                LocalDateTime.now(), LocalDateTime.now());
    }

    private String cellId(String mapId, int rowNo, int colNo) {
        return jdbc.queryForObject("select map_cell_id from public.t_map_cell"
                + " where map_id = ? and row_no = ? and col_no = ?", String.class, mapId, rowNo, colNo);
    }

    private void setCell(String mapId, int rowNo, int colNo, int passable, int moveCost) {
        jdbc.update("update public.t_map_cell set passable = ?, move_cost = ?"
                + " where map_id = ? and row_no = ? and col_no = ?", passable, moveCost, mapId, rowNo, colNo);
    }

    /** 格子加成（`T_ATTR_VALUE`，校验第 36 条）。 */
    private void setCellAttr(String ownerType, String ownerId, String attrCode, int value) {
        jdbc.update("insert into public.t_attr_value"
                        + " (attr_value_id, owner_type, owner_id, attr_code, num_value, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("av"), ownerType, ownerId, attrCode, value, "ENABLED",
                LocalDateTime.now(), LocalDateTime.now());
    }

    private String characterOf(String campaignCharacterId) {
        return jdbc.queryForObject("select character_id from public.t_campaign_character"
                + " where campaign_character_id = ?", String.class, campaignCharacterId);
    }

    /** 从战斗详情里取一个参战者（派生字段用例用）。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> participantOf(String battleId, String campaignCharacterId, String token) {
        Map<String, Object> detail = data(get("/api/battles/" + battleId, token));
        return ((List<Map<String, Object>>) detail.get("participants")).stream()
                .filter(row -> campaignCharacterId.equals(row.get("campaignCharacterId")))
                .findFirst().orElseThrow(() -> new AssertionError("参战名单里没有 " + campaignCharacterId));
    }

    private String startBattle(String token, String campaignId, String mapId, Integer seed) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/battles",
                body("mapId", mapId, "randomSeed", seed), token);
        assertThat(resp.getStatusCode()).as("建战斗应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("battleId").toString();
    }

    private Map<String, Object> addParticipant(String token, String battleId, String campaignCharacterId) {
        ResponseEntity<Map> resp = post("/api/battles/" + battleId + "/participants",
                body("campaignCharacterId", campaignCharacterId), token);
        assertThat(resp.getStatusCode()).as("加参战者应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private ResponseEntity<Map> attack(World world, Duel duel, String actorCc, String targetCc, String skillId) {
        return attack(world, duel, actorCc, targetCc, skillId, world.token());
    }

    private ResponseEntity<Map> attack(World world, Duel duel, String actorCc, String targetCc,
                                       String skillId, String token) {
        return post("/api/battles/" + duel.battleId() + "/actions", body(
                "actionType", "SKILL_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "skillId", skillId), token);
    }

    private ResponseEntity<Map> move(World world, Duel duel, String actorCc, int rowNo, int colNo) {
        return move(world, duel.battleId(), actorCc, rowNo, colNo);
    }

    private ResponseEntity<Map> move(World world, String battleId, String actorCc, int rowNo, int colNo) {
        return post("/api/battles/" + battleId + "/actions", body(
                "actionType", "MOVE",
                "actorCampaignCharacterId", actorCc,
                "toRowNo", rowNo,
                "toColNo", colNo), world.token());
    }

    /** 连打 N 次技能伤害，返回每次的响应（用于骰值序列）。 */
    private List<Map<String, Object>> attackMany(String token, String battleId, String actorCc,
                                                 String targetCc, String skillId, int times) {
        List<Map<String, Object>> results = new ArrayList<>();
        for (int i = 0; i < times; i++) {
            ResponseEntity<Map> resp = post("/api/battles/" + battleId + "/actions", body(
                    "actionType", "SKILL_DAMAGE",
                    "actorCampaignCharacterId", actorCc,
                    "targetCampaignCharacterId", targetCc,
                    "skillId", skillId), token);
            assertThat(resp.getStatusCode()).as("第 %d 次攻击应当成功：%s", i + 1, resp.getBody())
                    .isEqualTo(HttpStatus.OK);
            results.add(data(resp));
        }
        return results;
    }

    private List<Integer> hitRolls(List<Map<String, Object>> actions) {
        return actions.stream().map(action -> ((Number) action.get("hitRoll")).intValue()).toList();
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

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }
}
