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
 * 技能释放距离 / 物品使用距离**可以为 0** 的端到端测试（批次 80 / D101）。
 *
 * 口径正本：{@code docs/接口契约.md} **§77**（`use_range` 0~99、0 = 只可以作用于自身，
 * 判定沿用 §76.3 的释放点口径）与 {@code docs/业务规则契约.md} **§34**；
 * `attack_range` 仍按 **§59**（1~99，不放开到 0）。
 *
 * # 每个用例保护哪一条契约
 *
 * | 用例 | 契约 |
 * |---|---|
 * | 物品定义建 / 改都收 `useRange = 0`，视图与库都是 0 | §77：0~99、空 = 1，0 是**合法值**不是"没填" |
 * | 技能定义建 / 改同上 | §77 |
 * | 物品 / 技能定义 `-1` / `100` → `40000` | §77：上界 99、下界 0 |
 * | 战斗内 `ITEM_USE`：`use_range = 0` + 邻格同伴 → `40949` | §77：只允许距离 0；message 带实际距离与允许 0 |
 * | 战斗内 `ITEM_USE`：`use_range = 0` + 自己 → 200 且只写一条行动记录 | §77 + §76.3 第 4 条：距离 0 恒合法 |
 * | 战斗内 `SKILL_CAST`：同上两条（正控 / 负控） | §77 |
 * | 显式释放点给邻格 → `40949`；给自己所在格 → 200 | §77 + §76.3 第 3.1 / 第 4 条 |
 * | `use_range = 0` + `effect_range = 1`：目标只能是自己，作用集合仍扩散到邻格 | §77 末条：只限制目标选择，不否决作用距离 |
 * | 战役层（无战斗）`ITEM_USE` 同口径 | §77 + §76.3 第 5 条：战役分支同一套规则 |
 *
 * # 夹具纪律
 *
 * 与 {@code EffectRangeFlowTest} 同一形状：定义数值列 / 参战者 / 位置行 / 持有物品在本批仍**没有写接口**
 * （或写接口不该出现在被测链路上），所以夹具**直接落库**造前置状态；被断言的始终是被测接口与库里的
 * 真实结果，期望值按契约自己算（距离、作用集合、行动条数），不抄实现的输出。
 */
class UseRangeZeroFlowTest extends AbstractApiTest {

    private static final String ITEM_USE = "ITEM_USE";
    private static final String SKILL_CAST = "SKILL_CAST";

    // ==================== 一、定义层：0 是合法值（§77） ====================

    /**
     * §77 第 1 条：物品定义 `useRange = 0` **建与改都成功**，视图与库都是 **0**；
     * 而 `-1` / `100` 仍越界 → `40000`（上界 99、下界 0）。
     *
     * 同时钉住「0 不被当成没填」：视图回显必须是 0，不能是缺省 1。
     */
    @Test
    void itemDefinitionAcceptsUseRangeZeroOnCreateAndUpdate() {
        String admin = adminToken();

        Map<String, Object> created = data(post("/api/items", itemBody("自身药水-" + suffix, 3), admin));
        assertThat(created.get("useRange")).as("建时 useRange = 0 应当原样回显 0").isEqualTo(0);
        String itemId = created.get("itemId").toString();
        assertThat(useRangeOfItem(itemId)).as("库里也必须是 0，不是归一成 1").isEqualTo(0);

        // 再读一次详情：0 不能在读侧被归一成 1
        assertThat(data(get("/api/items/" + itemId, admin)).get("useRange")).isEqualTo(0);

        // PUT 改成 0（建时给了 5，PUT 回 0）——整体替换语义下 0 也要落库
        Map<String, Object> ranged = itemBody("自身药水改-" + suffix, 3);
        ranged.put("useRange", 5);
        assertThat(data(put("/api/items/" + itemId, ranged, admin)).get("useRange")).isEqualTo(5);
        assertThat(useRangeOfItem(itemId)).isEqualTo(5);

        Map<String, Object> backToZero = itemBody("自身药水改-" + suffix, 3);
        backToZero.put("useRange", 0);
        assertThat(data(put("/api/items/" + itemId, backToZero, admin)).get("useRange"))
                .as("PUT useRange = 0 也要落 0").isEqualTo(0);
        assertThat(useRangeOfItem(itemId)).isEqualTo(0);

        // 越界：-1 / 100 → 40000（0 已经不在这里）
        for (int bad : new int[] {-1, 100}) {
            Map<String, Object> outOfRange = itemBody("越界使用距离-" + suffix, 3);
            outOfRange.put("useRange", bad);
            assertParamInvalid(post("/api/items", outOfRange, admin));
            assertParamInvalid(put("/api/items/" + itemId, outOfRange, admin));
        }
    }

    /** §77 第 2 条：技能定义 `useRange = 0` 建与改都成功，视图与库都是 0；`-1` / `100` → `40000`。 */
    @Test
    void skillDefinitionAcceptsUseRangeZeroOnCreateAndUpdate() {
        String admin = adminToken();

        Map<String, Object> created = data(post("/api/skills", skillBody("自身技能-" + suffix), admin));
        assertThat(created.get("useRange")).as("建时 useRange = 0 应当原样回显 0").isEqualTo(0);
        String skillId = created.get("skillId").toString();
        assertThat(useRangeOfSkill(skillId)).as("库里也必须是 0").isEqualTo(0);
        assertThat(data(get("/api/skills/" + skillId, admin)).get("useRange")).isEqualTo(0);

        // PUT 不传 → 回到 1（「空 = 1」仍成立，0 只是另一个合法值）
        Map<String, Object> cleared = skillBodyWithoutRange("自身技能改-" + suffix);
        assertThat(data(put("/api/skills/" + skillId, cleared, admin)).get("useRange"))
                .as("PUT 不传 = 回到 1").isEqualTo(1);
        assertThat(useRangeOfSkill(skillId)).isEqualTo(1);

        // PUT 再传 0 → 又落 0
        Map<String, Object> backToZero = skillBody("自身技能改-" + suffix);
        backToZero.put("useRange", 0);
        assertThat(data(put("/api/skills/" + skillId, backToZero, admin)).get("useRange")).isEqualTo(0);
        assertThat(useRangeOfSkill(skillId)).isEqualTo(0);

        for (int bad : new int[] {-1, 100}) {
            Map<String, Object> outOfRange = skillBody("越界距离技能-" + suffix);
            outOfRange.put("useRange", bad);
            assertParamInvalid(post("/api/skills", outOfRange, admin));
            assertParamInvalid(put("/api/skills/" + skillId, outOfRange, admin));
        }
    }

    // ==================== 二、战斗内：目标选择只剩自己（§77 + §76.3 第 4 条） ====================

    /**
     * §77：战斗内 `ITEM_USE`，物品 `use_range = 0`，目标是**邻格同伴** → `40949`
     * （释放点 = 目标所在格，与行动者距离 1 > 0），message 带实际距离与允许距离 0；
     * 被拒的行动**不落库、不消耗物品**（整笔事务回滚）。
     */
    @Test
    void battleItemUseWithUseRangeZeroRejectsNeighbourTarget() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "零距离物品甲");
        String neighbourCharacter = newNpcCard(world.token(), "零距离物品乙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String neighbourCc = campaignCharacter(world.campaignId(), neighbourCharacter);
        String battleId = startBattle(world, 8001);
        addParticipant(world, battleId, actorCc);
        addParticipant(world, battleId, neighbourCc);
        ready(actorCharacter);
        ready(neighbourCharacter);
        place(actorCharacter, world.mapId(), 1, 1);
        place(neighbourCharacter, world.mapId(), 1, 2);        // 切比雪夫距离 1 > use_range(0)
        String itemId = newItem("自身药水", 3, 0, 0);
        String itemRowId = giveItem(actorCharacter, itemId, 2);

        ResponseEntity<Map> resp = battleAction(world, battleId, body(
                "actionType", ITEM_USE, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", neighbourCc, "characterItemId", itemRowId));

        assertCode(resp, HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        assertThat(String.valueOf(resp.getBody().get("message")))
                .as("message 带实际距离 1 与允许距离 0").contains("实际距离 1").contains("允许 0");
        assertThat(actionsOf(world, ITEM_USE)).as("被拒的行动不落库").isEmpty();
        assertThat(itemQuantityOf(itemRowId)).as("事务回滚 → 物品不被消耗").isEqualTo(2);
    }

    /**
     * §77 + §76.3 第 4 条：战斗内 `ITEM_USE`，`use_range = 0`，目标是**自己** → 200，
     * 且只写**一条**行动记录（作用距离 0 → 作用集合 = 自己那一格）。
     */
    @Test
    void battleItemUseWithUseRangeZeroAllowsSelfTargetOnly() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "零距离自疗甲");
        String neighbourCharacter = newNpcCard(world.token(), "零距离自疗乙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String neighbourCc = campaignCharacter(world.campaignId(), neighbourCharacter);
        String battleId = startBattle(world, 8002);
        addParticipant(world, battleId, actorCc);
        addParticipant(world, battleId, neighbourCc);
        stats(actorCharacter, 10, 100);
        stats(neighbourCharacter, 10, 100);
        place(actorCharacter, world.mapId(), 1, 1);
        place(neighbourCharacter, world.mapId(), 1, 2);
        String itemId = newItem("自身药水2", 3, 0, 0);
        String itemRowId = giveItem(actorCharacter, itemId, 2);

        Map<String, Object> view = data(battleAction(world, battleId, body(
                "actionType", ITEM_USE, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", actorCc, "characterItemId", itemRowId)));

        assertThat(view.get("actionType")).isEqualTo(ITEM_USE);
        List<Map<String, Object>> actions = actionsOf(world, ITEM_USE);
        assertThat(actions).as("use_range = 0 + effect_range = 0 → 只有自己一条").hasSize(1);
        assertThat(actions.get(0).get("targetCampaignCharacterId")).isEqualTo(actorCc);
        assertThat(healthOf(actorCharacter)).as("自己按 +3 治疗结算").isEqualTo(13);
        assertThat(healthOf(neighbourCharacter)).as("邻格同伴不被作用").isEqualTo(10);
        assertThat(itemQuantityOf(itemRowId)).as("一次行动只消耗 1 件").isEqualTo(1);
    }

    /** §77：战斗内 `SKILL_CAST`，技能 `use_range = 0`，目标是邻格同伴 → `40949`，不写行动、不生成增益。 */
    @Test
    void battleSkillCastWithUseRangeZeroRejectsNeighbourTarget() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "零距离施放甲");
        String neighbourCharacter = newNpcCard(world.token(), "零距离施放乙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String neighbourCc = campaignCharacter(world.campaignId(), neighbourCharacter);
        String battleId = startBattle(world, 8003);
        addParticipant(world, battleId, actorCc);
        addParticipant(world, battleId, neighbourCc);
        ready(actorCharacter);
        ready(neighbourCharacter);
        place(actorCharacter, world.mapId(), 1, 1);
        place(neighbourCharacter, world.mapId(), 2, 2);        // 对角邻格，切比雪夫距离 1 > use_range(0)
        String skillId = newSkill("自身技能施放", 0, 0, 1);
        addSkillAttr(skillId, "STRENGTH", 2);
        equip(actorCharacter, skillId);

        ResponseEntity<Map> resp = battleAction(world, battleId, body(
                "actionType", SKILL_CAST, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", neighbourCc, "skillId", skillId));

        assertCode(resp, HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        assertThat(String.valueOf(resp.getBody().get("message")))
                .as("message 带实际距离 1 与允许距离 0").contains("实际距离 1").contains("允许 0");
        assertThat(actionsOf(world, SKILL_CAST)).isEmpty();
        assertThat(buffCount(battleId)).as("被拒的施放不生成增益").isZero();
    }

    /** §77 + §76.3 第 4 条：战斗内 `SKILL_CAST`，`use_range = 0`，目标是**自己** → 200 且只写一条记录。 */
    @Test
    void battleSkillCastWithUseRangeZeroAllowsSelfTargetOnly() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "零距离自施甲");
        String neighbourCharacter = newNpcCard(world.token(), "零距离自施乙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String neighbourCc = campaignCharacter(world.campaignId(), neighbourCharacter);
        String battleId = startBattle(world, 8004);
        addParticipant(world, battleId, actorCc);
        addParticipant(world, battleId, neighbourCc);
        ready(actorCharacter);
        ready(neighbourCharacter);
        place(actorCharacter, world.mapId(), 1, 1);
        place(neighbourCharacter, world.mapId(), 1, 2);
        String skillId = newSkill("自身技能施放2", 0, 0, 2);
        addSkillAttr(skillId, "AGILITY", 1);
        equip(actorCharacter, skillId);

        Map<String, Object> view = data(battleAction(world, battleId, body(
                "actionType", SKILL_CAST, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", actorCc, "skillId", skillId)));

        assertThat(view.get("actionType")).isEqualTo(SKILL_CAST);
        List<Map<String, Object>> actions = actionsOf(world, SKILL_CAST);
        assertThat(actions).as("只有自己一条行动记录").hasSize(1);
        assertThat(actions.get(0).get("targetCampaignCharacterId")).isEqualTo(actorCc);
        // 1 条效果行 × 1 个作用对象 = 1 条增益
        assertThat(buffCount(battleId)).as("只有自己一套增益").isEqualTo(1);
        assertThat(buffTargetCount(battleId)).isEqualTo(1);
    }

    // ==================== 三、显式释放点（§76.3 第 3.1 / 第 4 条 + §77） ====================

    /** §77：显式释放点给**邻格**（与行动者距离 1 > `use_range = 0`）→ `40949`。 */
    @Test
    void explicitReleaseCellNeighbouringTheActorIsRejectedWhenUseRangeIsZero() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "显式释放甲");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String battleId = startBattle(world, 8005);
        addParticipant(world, battleId, actorCc);
        ready(actorCharacter);
        place(actorCharacter, world.mapId(), 1, 1);
        String itemId = newItem("显式释放药水", 3, 0, 0);
        String itemRowId = giveItem(actorCharacter, itemId, 2);

        ResponseEntity<Map> resp = battleAction(world, battleId, body(
                "actionType", ITEM_USE, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", actorCc, "characterItemId", itemRowId,
                "releaseRowNo", 1, "releaseColNo", 2));         // 距离 1 > use_range(0)

        assertCode(resp, HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        assertThat(actionsOf(world, ITEM_USE)).isEmpty();
        assertThat(itemQuantityOf(itemRowId)).isEqualTo(2);
    }

    /**
     * §77 + §76.3 第 4 条：显式释放点 = **行动者自己所在格**（距离 0）→ 200。
     *
     * 这是 `use_range = 0` 下唯一合法的显式释放点；作用集合 = 释放点那一格（`effect_range = 0`）。
     */
    @Test
    void explicitReleaseCellAtTheActorCellIsAcceptedWhenUseRangeIsZero() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "显式释放乙");
        String neighbourCharacter = newNpcCard(world.token(), "显式释放丙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String neighbourCc = campaignCharacter(world.campaignId(), neighbourCharacter);
        String battleId = startBattle(world, 8006);
        addParticipant(world, battleId, actorCc);
        addParticipant(world, battleId, neighbourCc);
        ready(actorCharacter);
        ready(neighbourCharacter);
        place(actorCharacter, world.mapId(), 1, 1);
        place(neighbourCharacter, world.mapId(), 1, 2);
        String itemId = newItem("显式释放药水2", 3, 0, 0);
        String itemRowId = giveItem(actorCharacter, itemId, 2);

        Map<String, Object> view = data(battleAction(world, battleId, body(
                "actionType", ITEM_USE, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", actorCc, "characterItemId", itemRowId,
                "releaseRowNo", 1, "releaseColNo", 1)));

        assertThat(view.get("actionType")).isEqualTo(ITEM_USE);
        List<Map<String, Object>> actions = actionsOf(world, ITEM_USE);
        assertThat(actions).as("释放点(1,1) 切比雪夫 ≤ 0 → 只有行动者").hasSize(1);
        assertThat(actions.get(0).get("targetCampaignCharacterId")).isEqualTo(actorCc);
        assertThat(targetsOf(actions)).doesNotContain(neighbourCc);
        assertThat(itemQuantityOf(itemRowId)).isEqualTo(1);
    }

    // ==================== 四、只限制目标选择，不否决作用距离（§77 末条） ====================

    /**
     * §77 末条（用户 2026-11-07 拍板）：`use_range = 0` **只限制目标 / 释放点的选择**，
     * 若该定义另有 `effect_range > 0`，作用集合仍以释放点（= 自己所在格）为中心扩散。
     *
     * 夹具：技能 `use_range = 0` + `effect_range = 1`，行动者 (2,2)、同伴 (2,3)。
     * 断言两件事：
     * 1. 目标选同伴 → `40949`（目标选择被限死在自己）；
     * 2. 目标选自己 → 200，且作用集合**含施放者与邻格同伴**（2 条行动记录、2 条增益）。
     */
    @Test
    void useRangeZeroDoesNotVetoEffectRangeSpreading() {
        World world = newWorld(5, 5);
        String actorCharacter = newNpcCard(world.token(), "零距离扩散甲");
        String neighbourCharacter = newNpcCard(world.token(), "零距离扩散乙");
        String farCharacter = newNpcCard(world.token(), "零距离扩散丙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String neighbourCc = campaignCharacter(world.campaignId(), neighbourCharacter);
        String farCc = campaignCharacter(world.campaignId(), farCharacter);
        String battleId = startBattle(world, 8007);
        for (String cc : List.of(actorCc, neighbourCc, farCc)) {
            addParticipant(world, battleId, cc);
        }
        for (String character : List.of(actorCharacter, neighbourCharacter, farCharacter)) {
            ready(character);
        }
        place(actorCharacter, world.mapId(), 2, 2);
        place(neighbourCharacter, world.mapId(), 2, 3);        // 距离 1 → 在 effect_range 内
        place(farCharacter, world.mapId(), 0, 0);              // 距离 2 → 出 effect_range
        String skillId = newSkill("零距离扩散技能", 0, 1, 1);
        addSkillAttr(skillId, "SPIRIT", 1);
        equip(actorCharacter, skillId);

        // 1) 目标选择仍被 use_range = 0 限死：选同伴 → 40949
        assertCode(battleAction(world, battleId, body(
                        "actionType", SKILL_CAST, "actorCampaignCharacterId", actorCc,
                        "targetCampaignCharacterId", neighbourCc, "skillId", skillId)),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        assertThat(actionsOf(world, SKILL_CAST)).isEmpty();
        assertThat(buffCount(battleId)).isZero();

        // 2) 选自己 → 200，作用集合按释放点(2,2) 切比雪夫 ≤ 1 扩散：自己 + 邻格同伴
        data(battleAction(world, battleId, body(
                "actionType", SKILL_CAST, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", actorCc, "skillId", skillId)));

        List<Map<String, Object>> actions = actionsOf(world, SKILL_CAST);
        assertThat(actions).as("作用集合仍按 effect_range 扩散：自己 + 邻格同伴").hasSize(2);
        assertThat(targetsOf(actions))
                .as("排序 = 主目标（自己，距离 0）第一，邻格同伴第二")
                .containsExactly(actorCc, neighbourCc)
                .doesNotContain(farCc);
        // 1 条效果行 × 2 个作用对象 = 2 条增益，挂在 2 个不同参战者上
        assertThat(buffCount(battleId)).isEqualTo(2);
        assertThat(buffTargetCount(battleId)).isEqualTo(2);
    }

    // ==================== 五、战役层（无战斗）同口径（§76.3 第 5 条 + §77） ====================

    /**
     * §77 + §76.3 第 5 条：**战役层（无进行中战斗）**的 `ITEM_USE` 与战斗内同一口径——
     * `use_range = 0` 时目标只能是行动者本人：邻格同伴 → `40949`；自己 → 200 且只写一条记录。
     */
    @Test
    void campaignItemUseWithUseRangeZeroOnlyAllowsTheActorItself() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "战役零距离甲");
        String neighbourCharacter = newNpcCard(world.token(), "战役零距离乙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String neighbourCc = campaignCharacter(world.campaignId(), neighbourCharacter);
        stats(actorCharacter, 10, 100);
        stats(neighbourCharacter, 10, 100);
        place(actorCharacter, world.mapId(), 1, 1);
        place(neighbourCharacter, world.mapId(), 1, 2);
        String itemId = newItem("战役自身药水", 3, 0, 0);
        String itemRowId = giveItem(actorCharacter, itemId, 3);

        // 1) 目标 = 邻格同伴 → 40949（战役层与战斗内同一套释放点判据）
        ResponseEntity<Map> resp = campaignAction(world, body(
                "actionType", ITEM_USE, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", neighbourCc, "characterItemId", itemRowId));
        assertCode(resp, HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        assertThat(actionsOf(world, ITEM_USE)).isEmpty();
        assertThat(itemQuantityOf(itemRowId)).isEqualTo(3);

        // 2) 目标 = 自己 → 200，一条记录
        Map<String, Object> view = data(campaignAction(world, body(
                "actionType", ITEM_USE, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", actorCc, "characterItemId", itemRowId)));
        assertThat(view.get("actionType")).isEqualTo(ITEM_USE);
        List<Map<String, Object>> actions = actionsOf(world, ITEM_USE);
        assertThat(actions).as("作用集合 = 自己那一格").hasSize(1);
        assertThat(actions.get(0).get("targetCampaignCharacterId")).isEqualTo(actorCc);
        assertThat(healthOf(actorCharacter)).isEqualTo(13);
        assertThat(healthOf(neighbourCharacter)).isEqualTo(10);
        assertThat(itemQuantityOf(itemRowId)).isEqualTo(2);
    }

    // ==================== 夹具 ====================

    /** 一套「店家 + 已发布且已上架的剧本 + 战役 + n×m 地图」。 */
    private record World(String token, String campaignId, String mapId) {
    }

    private World newWorld(int rows, int cols) {
        String token = createShopAndLogin("it_b80_shop_" + suffix);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "零距离剧本_" + UUID.randomUUID(), "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "零距离书架_" + UUID.randomUUID()), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        String campaignId = data(post("/api/campaigns",
                body("campaignName", "零距离团_" + UUID.randomUUID(), "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "零距离地图_" + UUID.randomUUID(),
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

    /** 战役角色卡（`T_CAMPAIGN_CHARACTER`）：夹具直接落库造前置状态（本批没有放卡接口）。 */
    private String campaignCharacter(String campaignId, String characterId) {
        String id = newId("cc");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)",
                id, campaignId, characterId, "ACTIVE", CombatStatuses.FIGHTABLE, now, now);
        return id;
    }

    /** 位置行（`ON_MAP`）。 */
    private void place(String characterId, String mapId, int rowNo, int colNo) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("p"), characterId, mapId, rowNo, colNo, "ON_MAP", now, now);
    }

    /** 数值列（建卡接口刻意不收）：属性全 0、生命 20 / 上限 100；「有血」是为了不撞鬼魂态闸门。 */
    private void ready(String characterId) {
        stats(characterId, 20, 100);
    }

    private void stats(String characterId, int health, int maxHealth) {
        jdbc.update("update public.t_character set level = 1, strength = 0, constitution = 0, spirit = 0,"
                        + " agility = 0, charm = 0, health_point = ?, max_health_point = ?,"
                        + " profession_point = 0, mind_point = 0, updated_at = ? where character_id = ?",
                health, maxHealth, LocalDateTime.now(), characterId);
    }

    /**
     * 技能定义（夹具直插）：`use_range` / `effect_range` / `buff_duration_rounds`，不扣点。
     *
     * 建定义写接口已由定义层用例覆盖；这里造的是「已启用、带指定两个距离」的战斗内前置状态。
     */
    private String newSkill(String name, int useRange, int effectRange, int buffRounds) {
        String skillId = newId("s");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill (skill_id, skill_name, skill_type, status, created_at, updated_at)"
                + " values (?, ?, ?, ?, ?, ?)", skillId, name + "_" + suffix, "ACTIVE", "ENABLED", now, now);
        jdbc.update("update public.t_skill set use_range = ?, effect_range = ?, buff_duration_rounds = ?"
                        + " where skill_id = ?", useRange, effectRange, buffRounds, skillId);
        return skillId;
    }

    private void addSkillAttr(String skillId, String attrCode, int value) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_attr_value"
                        + " (attr_value_id, owner_type, owner_id, attr_code, num_value, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("av"), "SKILL", skillId, attrCode, value, "ENABLED", now, now);
    }

    private void equip(String characterId, String skillId) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_skill"
                        + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                newId("cs"), characterId, skillId, "EQUIPPED", now, now);
    }

    /** 消耗品定义（夹具直插）：治疗量 / 使用距离 / 作用距离。 */
    private String newItem(String name, int healAmount, int useRange, int effectRange) {
        String itemId = newId("it");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_item (item_id, item_name, item_type, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                itemId, name + "_" + suffix, "CONSUMABLE", "ENABLED", now, now);
        jdbc.update("update public.t_item set heal_amount = ?, use_range = ?, effect_range = ?,"
                        + " stackable = 1, revive_effect = 0 where item_id = ?",
                healAmount, useRange, effectRange, itemId);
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

    /** 战斗内动作（`battleId` 显式带上，动作仍走战役层唯一入口）。 */
    private ResponseEntity<Map> battleAction(World world, String battleId, Map<String, Object> body) {
        return postAction(battleId, body, world.token());
    }

    /** 战役层动作（不带 `battleId`，落战役层分支）。 */
    private ResponseEntity<Map> campaignAction(World world, Map<String, Object> body) {
        return post("/api/campaigns/" + world.campaignId() + "/actions", body, world.token());
    }

    // ---------- 定义层请求体 ----------

    private String adminToken() {
        return createUserAndLogin("it_b80_admin_" + suffix, Roles.ADMIN);
    }

    /** 消耗品的最小合法请求体；`useRange = 0` 由调用方按需覆写。 */
    private Map<String, Object> itemBody(String name, int healAmount) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "CONSUMABLE");
        body.put("volume", 1);
        body.put("healAmount", healAmount);
        body.put("stackable", 1);
        body.put("useRange", 0);
        return body;
    }

    /** 技能的最小合法请求体（`skillType = ACTIVE` 上限 5、等级 1、不消耗点数）；`useRange = 0`。 */
    private Map<String, Object> skillBody(String name) {
        Map<String, Object> body = skillBodyWithoutRange(name);
        body.put("useRange", 0);
        return body;
    }

    /** 同一个技能请求体但**不传 `useRange`**（验证「不传 = 回到 1」，与 0 是两个不同输入）。 */
    private Map<String, Object> skillBodyWithoutRange(String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("skillName", name);
        body.put("skillType", "ACTIVE");
        body.put("skillLevel", 1);
        body.put("costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 1)));
        return body;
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

    private Integer useRangeOfItem(String itemId) {
        return jdbc.queryForObject("select use_range from public.t_item where item_id = ?",
                Integer.class, itemId);
    }

    private Integer useRangeOfSkill(String skillId) {
        return jdbc.queryForObject("select use_range from public.t_skill where skill_id = ?",
                Integer.class, skillId);
    }

    private Integer healthOf(String characterId) {
        return jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer itemQuantityOf(String characterItemId) {
        return jdbc.queryForObject("select quantity from public.t_character_item"
                + " where character_item_id = ?", Integer.class, characterItemId);
    }

    private int buffCount(String battleId) {
        return jdbc.queryForObject("select count(*) from public.t_battle_buff where battle_id = ?",
                Integer.class, battleId);
    }

    private int buffTargetCount(String battleId) {
        return jdbc.queryForObject("select count(distinct participant_id) from public.t_battle_buff"
                + " where battle_id = ?", Integer.class, battleId);
    }

    private void assertCode(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody()).isEqualTo(code.code());
    }

    private void assertParamInvalid(ResponseEntity<Map> resp) {
        assertCode(resp, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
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
