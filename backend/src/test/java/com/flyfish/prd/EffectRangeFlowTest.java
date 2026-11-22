package com.flyfish.prd;

import com.flyfish.prd.battle.BattleDice;
import com.flyfish.prd.battle.CombatStatuses;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.damage.DamageManager;
import com.flyfish.prd.damage.DamageSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 技能 / 物品「作用距离」的**结算层**端到端测试（批次 79 / D99）。
 *
 * 口径正本：{@code docs/接口契约.md} **§76.3**（释放点、距离与作用范围判定口径：判序 / 错误码表）
 * 与 **§76.4**（结算口径），业务规则 {@code docs/业务规则契约.md} **§33 R1~R5**。
 *
 * # 每个用例保护哪一条契约
 *
 * | 用例 | 契约 |
 * |---|---|
 * | 非适用动作给 release ×2 | §76.3 第 1 条 / §33 R5：只对 `SKILL_DAMAGE` / `SKILL_CAST` / `ITEM_USE` 生效，其它 → `40000` |
 * | release 成对 ×1 | §76.3 第 1 条：只给一个 → `40000` |
 * | 释放点越界 / 不在网格 | §76.3 第 3.1 款：`40003` / `40000` |
 * | 释放点超 `use_range` | §76.3 第 4 条：`40949` |
 * | 释放点 = 行动者格恒合法 | §76.3 第 4 条：距离 0 恒合法（`use_range = 0` 也放行） |
 * | `effect_range = 1` 命中周围全员（含施放者） | §76.3 第 5~6 条 + §76.4 第 3 条：作用集合 / 排序 / 每目标一条增益 |
 * | 显式释放点决定范围、主目标出范围不被作用 | §76.3 第 3.1 款 + 第 5 条：作用集合完全由范围决定 |
 * | 显式释放点范围内无角色 | §76.3 第 5 条：`40000`（不写空行动） |
 * | 释放点不可知 → 只有主目标 | §76.3 第 5 条：兼容旧行为，不做范围扩散 |
 * | `effect_range` NULL 按 0 | §76.1 + §76.3 第 5 条：单目标旧行为逐字不变 |
 * | 技能伤害逐对象独立掷骰 | §76.4 第 1 条：骰序号按已落库 `hit_roll` 条数递增 |
 * | 物品只消耗 1 件 / 全员加血 / 治疗 0 也记录 | §76.4 第 2 条 |
 * | 技能施放点数只扣一次 / 每目标一套增益 | §76.4 第 3 条 |
 * | 战役层多目标（物品 / 技能） | §76.3 第 5 条 + §76.4 第 2、3 条：战役分支限本战役在用角色卡 |
 *
 * # 夹具纪律（沿用 `BattleFlowTest` / `BattleTurnFlowTest`）
 *
 * 「战役角色卡」「角色位置」「定义数值列」在本批仍**没有对应的写接口**，所以夹具**直接落库**造
 * 前置状态；被断言的始终是被测接口与库里的真实结果。**期望值由本用例按契约自己算**（如作用集合、
 * 排序、治疗量、骰值），不抄实现的输出——实现一旦偏离契约就会红。
 */
class EffectRangeFlowTest extends AbstractApiTest {

    private static final String SKILL_DAMAGE = "SKILL_DAMAGE";
    private static final String SKILL_CAST = "SKILL_CAST";
    private static final String ITEM_USE = "ITEM_USE";

    /** 契约 §110：伤害结算管理器（本类直接验它的战役隔离与结算口径）。 */
    @Autowired
    private DamageManager damageManager;

    // ==================== 一、释放点判序与错误码（§76.3） ====================

    /** §76.3 第 1 条 / §33 R5：`releaseRowNo` / `releaseColNo` 只对三类动作生效，其它动作给了 → `40000`。 */
    @Test
    void releaseFieldsAreRejectedForOtherActionTypes() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "弃用释放点甲");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String battleId = startBattle(world, 7901);
        addParticipant(world, battleId, actorCc);
        ready(actorCharacter);

        ResponseEntity<Map> endTurn = battleAction(world, battleId, body(
                "actionType", "END_TURN", "actorCampaignCharacterId", actorCc,
                "releaseRowNo", 0, "releaseColNo", 0));
        assertCode(endTurn, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(String.valueOf(endTurn.getBody().get("message")))
                .as("错误提示要说明 release 字段只对三类动作生效").contains("releaseRowNo");
        assertThat(actionsOf(world, "END_TURN")).as("被拒的动作不落库").isEmpty();

        // WEAPON_DAMAGE 也不适用（仍单目标、按 attack_range 判）
        String targetCharacter = newNpcCard(world.token(), "弃用释放点乙");
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter);
        addParticipant(world, battleId, targetCc);
        ready(targetCharacter);
        assertCode(battleAction(world, battleId, body(
                        "actionType", "WEAPON_DAMAGE", "actorCampaignCharacterId", actorCc,
                        "targetCampaignCharacterId", targetCc,
                        "releaseRowNo", 0, "releaseColNo", 0)),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(actionsOf(world, "WEAPON_DAMAGE")).isEmpty();
    }

    /** §76.3 第 1 条：两个字段**成对**——只给其中一个 → `40000`。 */
    @Test
    void releaseCoordinatesMustBeGivenAsAPair() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "半对释放点");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String battleId = startBattle(world, 7902);
        addParticipant(world, battleId, actorCc);
        ready(actorCharacter);

        ResponseEntity<Map> rowOnly = battleAction(world, battleId, body(
                "actionType", SKILL_CAST, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", actorCc, "skillId", "sk_missing_" + suffix,
                "releaseRowNo", 1));
        assertCode(rowOnly, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(String.valueOf(rowOnly.getBody().get("message")))
                .as("错误提示要说明必须成对").contains("成对");

        ResponseEntity<Map> colOnly = battleAction(world, battleId, body(
                "actionType", SKILL_CAST, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", actorCc, "skillId", "sk_missing_" + suffix,
                "releaseColNo", 1));
        assertCode(colOnly, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(actionsOf(world, SKILL_CAST)).isEmpty();
    }

    /** §76.3 第 3.1 款：释放点坐标超出地图范围 → `40003`。 */
    @Test
    void explicitReleasePointOutsideMapIsOutOfRange() {
        World world = newWorld(3, 3);
        Fixture fixture = newSkillFixture(world, 7903, 1, 0, 1);
        rangeType(fixture.skillId(), "AREA");   // 契约 §109：作用距离 0 的范围技能仍可用地图格作施放点

        assertCode(battleAction(world, fixture.battleId(), body(
                        "actionType", SKILL_CAST, "actorCampaignCharacterId", fixture.actorCc(),
                        "targetCampaignCharacterId", fixture.targetCc(), "skillId", fixture.skillId(),
                        "releaseRowNo", 3, "releaseColNo", 0)),
                HttpStatus.BAD_REQUEST, ErrorCode.CELL_COORD_OUT_OF_RANGE);
        assertThat(actionsOf(world, SKILL_CAST)).isEmpty();
    }

    /** §76.3 第 3.1 款：释放点不在该图网格里（地图声明了 3×3，但这一格没有 `T_MAP_CELL` 行）→ `40000`。 */
    @Test
    void explicitReleasePointMissingFromGridIsParamInvalid() {
        World world = newWorld(3, 3);
        Fixture fixture = newSkillFixture(world, 7904, 2, 0, 1);
        rangeType(fixture.skillId(), "AREA");   // 契约 §109：范围技能才允许地图格释放点
        jdbc.update("delete from public.t_map_cell where map_id = ? and row_no = 2 and col_no = 2",
                world.mapId());

        ResponseEntity<Map> resp = battleAction(world, fixture.battleId(), body(
                "actionType", SKILL_CAST, "actorCampaignCharacterId", fixture.actorCc(),
                "targetCampaignCharacterId", fixture.targetCc(), "skillId", fixture.skillId(),
                "releaseRowNo", 2, "releaseColNo", 2));
        assertCode(resp, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(String.valueOf(resp.getBody().get("message"))).contains("网格");
        assertThat(actionsOf(world, SKILL_CAST)).isEmpty();
    }

    /** §76.3 第 4 条：释放点与行动者的切比雪夫距离 > `use_range` → `40949`（message 带两个距离）。 */
    @Test
    void releasePointBeyondUseRangeIsRejected() {
        World world = newWorld(5, 5);
        Fixture fixture = newSkillFixture(world, 7905, 1, 1, 1);
        place(fixture.actorCharacter(), world.mapId(), 0, 0);
        place(fixture.targetCharacter(), world.mapId(), 0, 1);

        ResponseEntity<Map> resp = battleAction(world, fixture.battleId(), body(
                "actionType", SKILL_CAST, "actorCampaignCharacterId", fixture.actorCc(),
                "targetCampaignCharacterId", fixture.targetCc(), "skillId", fixture.skillId(),
                "releaseRowNo", 0, "releaseColNo", 3));        // 距离 3 > use_range(1)
        assertCode(resp, HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        assertThat(String.valueOf(resp.getBody().get("message")))
                .as("message 带实际距离与允许距离").contains("3").contains("1");
        assertThat(actionsOf(world, SKILL_CAST)).isEmpty();
        assertThat(buffCount(fixture.battleId())).as("被拒的施放不生成增益").isZero();
    }

    /** §76.3 第 4 条：**释放点 = 行动者所在格恒合法**（距离 0），即使定义 `use_range = 0` 也放行。 */
    @Test
    void releasePointEqualToActorCellIsAlwaysLegal() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "原地释放");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String battleId = startBattle(world, 7906);
        addParticipant(world, battleId, actorCc);
        ready(actorCharacter);
        place(actorCharacter, world.mapId(), 1, 1);
        String itemId = newItem("原地药水", 3, 0, 0);
        String itemRowId = giveItem(actorCharacter, itemId, 2);

        Map<String, Object> view = data(battleAction(world, battleId, body(
                "actionType", ITEM_USE, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", actorCc, "characterItemId", itemRowId,
                "releaseRowNo", 1, "releaseColNo", 1)));
        assertThat(view.get("actionType")).isEqualTo(ITEM_USE);
        assertThat(itemQuantityOf(itemRowId)).as("物品真的被消耗").isEqualTo(1);
        // 作用集合 = 释放点(1,1) 切比雪夫 ≤ effect_range(0) 的参战者 = 只有行动者本人
        assertThat(actionsOf(world, ITEM_USE)).hasSize(1);
        assertThat(actionsOf(world, ITEM_USE).get(0).get("targetCampaignCharacterId")).isEqualTo(actorCc);
    }

    // ==================== 二、作用集合与排序（§76.3 第 5~6 条） ====================

    /**
     * §76.3 第 5~6 条 + §76.4 第 3 条：`effect_range = 1` 时命中释放点周围**全部角色**
     * （**含施放者、不分敌我**）；排序 = 主目标第一，其余按（距离 → 行 → 列 → 战役角色卡 ID）。
     */
    @Test
    void effectRangeOneHitsEveryCharacterAroundTheReleasePointIncludingTheCaster() {
        World world = newWorld(5, 5);
        String actorCharacter = newNpcCard(world.token(), "范围施放甲");
        String targetCharacter = newNpcCard(world.token(), "范围施放乙");
        String nearCharacter = newNpcCard(world.token(), "范围施放丙");
        String farCharacter = newNpcCard(world.token(), "范围施放丁");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter);
        String nearCc = campaignCharacter(world.campaignId(), nearCharacter);
        String farCc = campaignCharacter(world.campaignId(), farCharacter);
        String battleId = startBattle(world, 7907);
        for (String cc : List.of(actorCc, targetCc, nearCc, farCc)) {
            addParticipant(world, battleId, cc);
        }
        for (String character : List.of(actorCharacter, targetCharacter, nearCharacter, farCharacter)) {
            ready(character);
        }
        place(actorCharacter, world.mapId(), 2, 2);
        place(targetCharacter, world.mapId(), 2, 3);      // 主目标 = 释放点
        place(nearCharacter, world.mapId(), 3, 3);        // 与释放点距离 1
        place(farCharacter, world.mapId(), 0, 0);         // 距离 3 → 出范围
        String skillId = newSkill("范围施放", 1, 1, 1);
        addSkillAttr(skillId, "STRENGTH", 2);
        equip(actorCharacter, skillId);

        Map<String, Object> view = data(battleAction(world, battleId, body(
                "actionType", SKILL_CAST, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc, "skillId", skillId)));

        List<Map<String, Object>> actions = actionsOf(world, SKILL_CAST);
        assertThat(actions).as("释放点(2,3) 切比雪夫 ≤1 的全部角色：乙 甲 丙").hasSize(3);
        assertThat(targetsOf(actions))
                .as("排序 = 主目标第一，其余按 距离 → 行 → 列")
                .containsExactly(targetCc, actorCc, nearCc);
        assertThat(view.get("targetCampaignCharacterId"))
                .as("回执 = 排序第一条（主目标）").isEqualTo(targetCc);
        // 每个作用对象一套增益行（1 条效果行 × 3 目标），且确实挂在 3 个不同参战者上
        assertThat(buffCount(battleId)).isEqualTo(3);
        assertThat(buffTargetCount(battleId)).isEqualTo(3);
        assertThat(targetsOf(actions)).as("出范围的角色不被作用").doesNotContain(farCc);
    }

    /**
     * §76.3 第 3.1 款 + 第 5 条：显式释放点（**空格**）决定作用集合；主目标**不在范围内就不被作用**。
     */
    @Test
    void explicitEmptyReleaseCellDecidesTheAreaAndDropsOutOfRangePrimaryTarget() {
        World world = newWorld(5, 5);
        String actorCharacter = newNpcCard(world.token(), "空格释放甲");
        String targetCharacter = newNpcCard(world.token(), "空格释放乙");
        String nearCharacter = newNpcCard(world.token(), "空格释放丙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter);
        String nearCc = campaignCharacter(world.campaignId(), nearCharacter);
        String battleId = startBattle(world, 7908);
        for (String cc : List.of(actorCc, targetCc, nearCc)) {
            addParticipant(world, battleId, cc);
        }
        for (String character : List.of(actorCharacter, targetCharacter, nearCharacter)) {
            ready(character);
        }
        place(actorCharacter, world.mapId(), 0, 0);
        place(targetCharacter, world.mapId(), 0, 4);      // 主目标离释放点很远
        place(nearCharacter, world.mapId(), 0, 2);        // 释放点 (0,2) 上的角色
        String skillId = newSkill("空格施放", 2, 0, 1);
        rangeType(skillId, "AREA");             // 契约 §109：地图格作施放点需要范围技能
        addSkillAttr(skillId, "SPIRIT", 1);
        equip(actorCharacter, skillId);

        Map<String, Object> view = data(battleAction(world, battleId, body(
                "actionType", SKILL_CAST, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc, "skillId", skillId,
                "releaseRowNo", 0, "releaseColNo", 2)));

        List<Map<String, Object>> actions = actionsOf(world, SKILL_CAST);
        assertThat(actions).as("作用集合完全由范围决定：只有 (0,2) 上的丙").hasSize(1);
        assertThat(actions.get(0).get("targetCampaignCharacterId")).isEqualTo(nearCc);
        assertThat(view.get("targetCampaignCharacterId")).as("回执是范围内唯一那条").isEqualTo(nearCc);
        assertThat(actions)
                .as("主目标乙在范围外 → 不被作用，也不被单独保留")
                .noneMatch(row -> targetCc.equals(row.get("targetCampaignCharacterId")));
    }

    /** §76.3 第 5 条：显式释放点下作用范围内一个角色都没有 → `40000`（不写空行动）。 */
    @Test
    void explicitReleaseCellWithNoCharacterInRangeIsRejected() {
        World world = newWorld(3, 3);
        Fixture fixture = newSkillFixture(world, 7909, 2, 0, 1);
        rangeType(fixture.skillId(), "AREA");   // 契约 §109：范围技能 + 空格释放点 → 空集合 → 40000
        place(fixture.actorCharacter(), world.mapId(), 0, 0);
        place(fixture.targetCharacter(), world.mapId(), 0, 1);

        ResponseEntity<Map> resp = battleAction(world, fixture.battleId(), body(
                "actionType", SKILL_CAST, "actorCampaignCharacterId", fixture.actorCc(),
                "targetCampaignCharacterId", fixture.targetCc(), "skillId", fixture.skillId(),
                "releaseRowNo", 2, "releaseColNo", 2));       // 空格且 effect_range = 0
        assertCode(resp, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(String.valueOf(resp.getBody().get("message"))).contains("作用范围内没有角色");
        assertThat(actionsOf(world, SKILL_CAST)).isEmpty();
        assertThat(buffCount(fixture.battleId())).isZero();
    }

    /**
     * §76.3 第 5 条（兼容）：**释放点不可知**（目标与行动者都没有位置）→ 作用集合 = 只有主目标一人，
     * 不做范围扩散——即使定义 `effect_range = 1` 也只写一条。
     */
    @Test
    void unknownReleasePointFallsBackToTheSinglePrimaryTarget() {
        World world = newWorld(3, 3);
        Fixture fixture = newSkillFixture(world, 7910, 1, 1, 1);   // 双方都没有位置行
        String thirdCharacter = newNpcCard(world.token(), "无位置第三人");
        String thirdCc = campaignCharacter(world.campaignId(), thirdCharacter);
        addParticipant(world, fixture.battleId(), thirdCc);
        ready(thirdCharacter);
        place(thirdCharacter, world.mapId(), 0, 0);                // 第三人反而有位置

        Map<String, Object> view = data(battleAction(world, fixture.battleId(), body(
                "actionType", SKILL_CAST, "actorCampaignCharacterId", fixture.actorCc(),
                "targetCampaignCharacterId", fixture.targetCc(), "skillId", fixture.skillId())));
        List<Map<String, Object>> actions = actionsOf(world, SKILL_CAST);
        assertThat(actions).as("释放点不可知 → 退化为只有主目标").hasSize(1);
        assertThat(actions.get(0).get("targetCampaignCharacterId")).isEqualTo(fixture.targetCc());
        assertThat(view.get("targetCampaignCharacterId")).isEqualTo(fixture.targetCc());
    }

    /**
     * §76.1 + §76.3 第 5 条（向后兼容）：`effect_range = NULL` 按 0 读且未给 release 字段时，
     * 行为与旧口径**逐字不变**——只作用主目标那一格，邻格角色不被波及。
     */
    @Test
    void effectRangeNullKeepsTheOldSingleTargetBehaviour() {
        World world = newWorld(3, 3);
        Fixture fixture = newSkillFixture(world, 7911, 1, null, 1);   // effect_range = NULL
        String neighbourCharacter = newNpcCard(world.token(), "旧口径邻格");
        String neighbourCc = campaignCharacter(world.campaignId(), neighbourCharacter);
        addParticipant(world, fixture.battleId(), neighbourCc);
        ready(neighbourCharacter);
        place(fixture.actorCharacter(), world.mapId(), 0, 0);
        place(fixture.targetCharacter(), world.mapId(), 0, 1);        // 释放点 = 主目标所在格
        place(neighbourCharacter, world.mapId(), 1, 1);               // 与主目标邻格（effect_range=1 才会被波及）
        assertThat(effectRangeOfSkill(fixture.skillId())).as("夹具的 effect_range 必须是 NULL").isNull();

        Map<String, Object> view = data(battleAction(world, fixture.battleId(), body(
                "actionType", SKILL_CAST, "actorCampaignCharacterId", fixture.actorCc(),
                "targetCampaignCharacterId", fixture.targetCc(), "skillId", fixture.skillId())));
        List<Map<String, Object>> actions = actionsOf(world, SKILL_CAST);
        assertThat(actions).as("NULL 按 0 读 → 单目标，与旧行为一致").hasSize(1);
        assertThat(actions.get(0).get("targetCampaignCharacterId")).isEqualTo(fixture.targetCc());
        assertThat(view.get("targetCampaignCharacterId")).isEqualTo(fixture.targetCc());
        assertThat(buffCount(fixture.battleId())).as("只有主目标一套增益").isEqualTo(1);
    }

    // ==================== 三、结算口径（§76.4） ====================

    /**
     * §76.4 第 1 条：技能伤害**逐对象独立**掷命中骰——骰序号按「本场已落库 `hit_roll` 条数 + 1」
     * 递增，所以两个作用对象的骰值必须等于 `(seed, 1)` 与 `(seed, 2)`（逐字按契约算，不抄实现）。
     */
    @Test
    void skillDamageRollsAnIndependentHitRollForEveryEffectTarget() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "逐对象掷骰甲");
        String targetCharacter = newNpcCard(world.token(), "逐对象掷骰乙");
        String thirdCharacter = newNpcCard(world.token(), "逐对象掷骰丙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter);
        String thirdCc = campaignCharacter(world.campaignId(), thirdCharacter);
        String battleId = startBattle(world, 7912);
        for (String cc : List.of(actorCc, targetCc, thirdCc)) {
            addParticipant(world, battleId, cc);
        }
        for (String character : List.of(actorCharacter, targetCharacter, thirdCharacter)) {
            ready(character);
        }
        place(actorCharacter, world.mapId(), 0, 0);
        place(targetCharacter, world.mapId(), 0, 1);      // 主目标 = 释放点
        place(thirdCharacter, world.mapId(), 0, 2);       // 距释放点 1
        String skillId = newSkill("逐对象伤害", 1, 1, 1);
        equip(actorCharacter, skillId);

        data(battleAction(world, battleId, body(
                "actionType", SKILL_DAMAGE, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc, "skillId", skillId)));

        List<Map<String, Object>> actions = actionsOf(world, SKILL_DAMAGE);
        assertThat(actions).as("作用集合 = 释放点(0,1) 切比雪夫 ≤1 的全部角色：乙、甲、丙").hasSize(3);
        assertThat(targetsOf(actions)).containsExactly(targetCc, actorCc, thirdCc);
        assertThat(((Number) actions.get(0).get("hitRoll")).intValue())
                .as("第一条（主目标）用第 1 次骰").isEqualTo(BattleDice.roll(7912, 1));
        assertThat(((Number) actions.get(1).get("hitRoll")).intValue())
                .as("第二条用第 2 次骰（序号按已落库条数递增）").isEqualTo(BattleDice.roll(7912, 2));
        assertThat(((Number) actions.get(2).get("hitRoll")).intValue())
                .as("第三条用第 3 次骰").isEqualTo(BattleDice.roll(7912, 3));
    }

    /**
     * §76.4 第 2 条：**物品只校验 / 消耗 1 件**，作用集合内每个角色都按既有治疗规则加血；
     * 每人一条行动记录，回执 = 排序第一条。
     */
    @Test
    void itemUseConsumesOneItemAndHealsEveryEffectTarget() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "群疗甲");
        String targetCharacter = newNpcCard(world.token(), "群疗乙");
        String thirdCharacter = newNpcCard(world.token(), "群疗丙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter);
        String thirdCc = campaignCharacter(world.campaignId(), thirdCharacter);
        String battleId = startBattle(world, 7913);
        for (String cc : List.of(actorCc, targetCc, thirdCc)) {
            addParticipant(world, battleId, cc);
        }
        stats(actorCharacter, 10, 100);
        stats(targetCharacter, 5, 100);
        stats(thirdCharacter, 7, 100);
        place(actorCharacter, world.mapId(), 1, 1);
        place(targetCharacter, world.mapId(), 1, 2);      // 主目标 = 释放点
        place(thirdCharacter, world.mapId(), 2, 1);       // 距释放点 1
        String itemId = newItem("群疗药水", 3, 1, 1);
        String itemRowId = giveItem(actorCharacter, itemId, 3);

        Map<String, Object> view = data(battleAction(world, battleId, body(
                "actionType", ITEM_USE, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc, "characterItemId", itemRowId)));

        assertThat(itemQuantityOf(itemRowId)).as("一次行动只消耗 1 件（3 个目标也只扣 1）").isEqualTo(2);
        assertThat(actionsOf(world, ITEM_USE)).as("每个作用对象各一条行动记录").hasSize(3);
        assertThat(view.get("targetCampaignCharacterId")).as("回执 = 排序第一条（主目标）").isEqualTo(targetCc);
        // 每人按「+3 治疗、上限 100」结算：A 10→13、B 5→8、C 7→10
        assertThat(healthOf(actorCharacter)).isEqualTo(13);
        assertThat(healthOf(targetCharacter)).isEqualTo(8);
        assertThat(healthOf(thirdCharacter)).isEqualTo(10);
        // 行动记录里的 healthBefore / healthAfter 是**逐对象**的
        assertThat(healthAfterOf(actionsOf(world, ITEM_USE), targetCc)).isEqualTo(8);
        assertThat(healthAfterOf(actionsOf(world, ITEM_USE), thirdCc)).isEqualTo(10);
        assertThat(healthAfterOf(actionsOf(world, ITEM_USE), actorCc)).isEqualTo(13);
    }

    /** §76.4 第 2 条：**被作用但治疗量为 0 的对象也写一条行动记录**（`healthBefore = healthAfter`）。 */
    @Test
    void itemUseRecordsZeroHealTargetsToo() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "满血甲");
        String targetCharacter = newNpcCard(world.token(), "满血乙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter);
        String battleId = startBattle(world, 7914);
        for (String cc : List.of(actorCc, targetCc)) {
            addParticipant(world, battleId, cc);
        }
        stats(actorCharacter, 10, 10);                    // 满血
        stats(targetCharacter, 10, 10);
        place(actorCharacter, world.mapId(), 1, 1);
        place(targetCharacter, world.mapId(), 1, 2);
        String itemId = newItem("满血药水", 3, 1, 1);
        String itemRowId = giveItem(actorCharacter, itemId, 2);

        data(battleAction(world, battleId, body(
                "actionType", ITEM_USE, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc, "characterItemId", itemRowId)));

        List<Map<String, Object>> actions = actionsOf(world, ITEM_USE);
        assertThat(actions).as("满血的两个作用对象也各有一条记录").hasSize(2);
        for (Map<String, Object> action : actions) {
            assertThat(action.get("healthBefore")).isEqualTo(10);
            assertThat(action.get("healthAfter")).isEqualTo(10);
        }
        assertThat(itemQuantityOf(itemRowId)).as("仍只消耗 1 件").isEqualTo(1);
    }

    /**
     * §76.4 第 3 条：技能施放**点数只扣一次**（`prepareCast` 一次），每个作用对象各生成一套增益行。
     */
    @Test
    void skillCastDeductsPointsOnceAndWritesBuffsForEveryTarget() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "群施放甲");
        String targetCharacter = newNpcCard(world.token(), "群施放乙");
        String thirdCharacter = newNpcCard(world.token(), "群施放丙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter);
        String thirdCc = campaignCharacter(world.campaignId(), thirdCharacter);
        String battleId = startBattle(world, 7915);
        for (String cc : List.of(actorCc, targetCc, thirdCc)) {
            addParticipant(world, battleId, cc);
        }
        for (String character : List.of(actorCharacter, targetCharacter, thirdCharacter)) {
            ready(character);
        }
        setProfession(actorCharacter, 10);
        place(actorCharacter, world.mapId(), 1, 1);
        place(targetCharacter, world.mapId(), 1, 2);
        place(thirdCharacter, world.mapId(), 2, 1);
        String skillId = newSkill("群施放", 1, 1, 2, "PROFESSION", 3);
        addSkillAttr(skillId, "STRENGTH", 2);
        addSkillAttr(skillId, "AGILITY", 1);
        equip(actorCharacter, skillId);

        Map<String, Object> view = data(battleAction(world, battleId, body(
                "actionType", SKILL_CAST, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc, "skillId", skillId)));

        assertThat(professionOf(actorCharacter))
                .as("3 个作用对象也只扣一次点数（10 - 3）").isEqualTo(7);
        assertThat(actionsOf(world, SKILL_CAST)).hasSize(3);
        assertThat(view.get("targetCampaignCharacterId")).isEqualTo(targetCc);
        // 2 条效果行 × 3 个作用对象 = 6 条增益行，分布在 3 个参战者上
        assertThat(buffCount(battleId)).isEqualTo(6);
        assertThat(buffTargetCount(battleId)).isEqualTo(3);
    }

    // ==================== 四、战役层分支（§76.3 第 5 / §76.4 第 2、3 条） ====================

    /** 战役层物品使用：作用集合 = 本战役在用角色卡；一次消耗、全员加血、每人一条行动记录。 */
    @Test
    void campaignLayerItemUseHealsAllTargetsAndWritesOneActionPerCharacter() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "战役群疗甲");
        String targetCharacter = newNpcCard(world.token(), "战役群疗乙");
        String thirdCharacter = newNpcCard(world.token(), "战役群疗丙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter);
        String thirdCc = campaignCharacter(world.campaignId(), thirdCharacter);
        stats(actorCharacter, 10, 100);
        stats(targetCharacter, 5, 100);
        stats(thirdCharacter, 7, 100);
        place(actorCharacter, world.mapId(), 1, 1);
        place(targetCharacter, world.mapId(), 1, 2);      // 主目标 = 释放点
        place(thirdCharacter, world.mapId(), 2, 1);
        String itemId = newItem("战役群疗药水", 3, 1, 1);
        String itemRowId = giveItem(actorCharacter, itemId, 4);

        // 无进行中战斗 → 战役层分支
        Map<String, Object> view = data(campaignAction(world, body(
                "actionType", ITEM_USE, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc, "characterItemId", itemRowId)));

        assertThat(itemQuantityOf(itemRowId)).as("一次行动只消耗 1 件").isEqualTo(3);
        List<Map<String, Object>> actions = actionsOf(world, ITEM_USE);
        assertThat(actions).as("每个作用对象各一条行动记录（含施放者本人）").hasSize(3);
        assertThat(targetsOf(actions)).containsExactly(targetCc, actorCc, thirdCc);
        assertThat(view.get("targetCampaignCharacterId")).as("回执 = 排序第一条").isEqualTo(targetCc);
        assertThat(healthOf(actorCharacter)).isEqualTo(13);
        assertThat(healthOf(targetCharacter)).isEqualTo(8);
        assertThat(healthOf(thirdCharacter)).isEqualTo(10);
    }

    /** 战役层技能施放：点数只扣一次、逐目标生成 `T_CHARACTER_STATE`、每人一条行动记录。 */
    @Test
    void campaignLayerSkillCastCreatesStatesForEveryTarget() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "战役群施甲");
        String targetCharacter = newNpcCard(world.token(), "战役群施乙");
        String thirdCharacter = newNpcCard(world.token(), "战役群施丙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter);
        String thirdCc = campaignCharacter(world.campaignId(), thirdCharacter);
        for (String character : List.of(actorCharacter, targetCharacter, thirdCharacter)) {
            ready(character);
        }
        setProfession(actorCharacter, 9);
        place(actorCharacter, world.mapId(), 1, 1);
        place(targetCharacter, world.mapId(), 1, 2);
        place(thirdCharacter, world.mapId(), 2, 1);
        String skillId = newSkill("战役群施", 1, 1, 2, "PROFESSION", 4);
        addSkillAttr(skillId, "SPIRIT", 2);
        equip(actorCharacter, skillId);

        Map<String, Object> view = data(campaignAction(world, body(
                "actionType", SKILL_CAST, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc, "skillId", skillId)));

        assertThat(professionOf(actorCharacter)).as("点数只扣一次（9 - 4）").isEqualTo(5);
        List<Map<String, Object>> actions = actionsOf(world, SKILL_CAST);
        assertThat(actions).as("每个作用对象各一条行动记录").hasSize(3);
        assertThat(targetsOf(actions)).containsExactly(targetCc, actorCc, thirdCc);
        assertThat(view.get("targetCampaignCharacterId")).isEqualTo(targetCc);
        // 1 条效果行 × 3 个作用对象 = 3 条角色状态，分别挂在 3 张角色卡上
        assertThat(stateCount(actorCharacter)).isEqualTo(1);
        assertThat(stateCount(targetCharacter)).isEqualTo(1);
        assertThat(stateCount(thirdCharacter)).isEqualTo(1);
    }

    /**
     * 战役层技能伤害（§76.4 第 1 条战役层口径）：逐对象独立掷骰，骰序号 = 本战役已落库
     * `hit_roll` 条数 + 1；骰值按战役种子算（不抄实现）。
     */
    @Test
    void campaignLayerSkillDamageRollsPerEffectTarget() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "战役伤害甲");
        String targetCharacter = newNpcCard(world.token(), "战役伤害乙");
        String thirdCharacter = newNpcCard(world.token(), "战役伤害丙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter);
        String thirdCc = campaignCharacter(world.campaignId(), thirdCharacter);
        for (String character : List.of(actorCharacter, targetCharacter, thirdCharacter)) {
            ready(character);
        }
        place(actorCharacter, world.mapId(), 0, 0);
        place(targetCharacter, world.mapId(), 0, 1);      // 主目标 = 释放点
        place(thirdCharacter, world.mapId(), 0, 2);
        String skillId = newSkill("战役伤害技能", 1, 1, 1);
        equip(actorCharacter, skillId);
        Integer campaignSeed = jdbc.queryForObject(
                "select random_seed from public.t_campaign where campaign_id = ?",
                Integer.class, world.campaignId());
        int seed = campaignSeed == null ? 0 : campaignSeed;      // 与实现同一口径：空种子按 0

        data(campaignAction(world, body(
                "actionType", SKILL_DAMAGE, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc, "skillId", skillId)));

        List<Map<String, Object>> actions = actionsOf(world, SKILL_DAMAGE);
        assertThat(actions).as("作用集合 = 释放点(0,1) 切比雪夫 ≤1：乙、甲、丙").hasSize(3);
        assertThat(targetsOf(actions)).containsExactly(targetCc, actorCc, thirdCc);
        assertThat(((Number) actions.get(0).get("hitRoll")).intValue()).isEqualTo(BattleDice.roll(seed, 1));
        assertThat(((Number) actions.get(1).get("hitRoll")).intValue()).isEqualTo(BattleDice.roll(seed, 2));
        assertThat(((Number) actions.get(2).get("hitRoll")).intValue()).isEqualTo(BattleDice.roll(seed, 3));
    }

    // ==================== 夹具 ====================

    /** 一套「店家 + 已发布且已上架的剧本 + 战役 + n×m 地图」。 */
    private record World(String token, String campaignId, String mapId) {
    }

    /** 一场最小战斗：甲（行动者）/ 乙（主目标）+ 甲已装配的技能。 */
    private record Fixture(String battleId, String actorCc, String targetCc,
                           String actorCharacter, String targetCharacter, String skillId) {
    }

    private World newWorld(int rows, int cols) {
        String token = createShopAndLogin("it_b79_shop_" + suffix);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "作用距离剧本_" + UUID.randomUUID(), "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "作用距离书架_" + UUID.randomUUID()), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        String campaignId = data(post("/api/campaigns",
                body("campaignName", "作用距离团_" + UUID.randomUUID(), "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "作用距离地图_" + UUID.randomUUID(),
                "rowCount", rows, "colCount", cols, "mapType", "OUTDOOR"), token))
                .get("mapId").toString();
        return new World(token, campaignId, mapId);
    }

    // ==================== 四、单体 / 范围（契约 §109）与伤害结算管理器（§110） ====================

    /** §109.3：范围技能把攻击侧伤害池按目标数分摊（向上取整），每目标一条行动记录。 */
    @Test
    void areaSkillDamageSplitsThePoolAcrossTargetsRoundedUp() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "分摊甲");
        String firstCharacter = newNpcCard(world.token(), "分摊乙");
        String secondCharacter = newNpcCard(world.token(), "分摊丙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String firstCc = campaignCharacter(world.campaignId(), firstCharacter);
        String secondCc = campaignCharacter(world.campaignId(), secondCharacter);
        String battleId = startBattle(world, 7914);
        for (String cc : List.of(actorCc, firstCc, secondCc)) {
            addParticipant(world, battleId, cc);
        }
        for (String character : List.of(actorCharacter, firstCharacter, secondCharacter)) {
            ready(character);
        }
        stats(actorCharacter, 30, 100);
        // 命中值 = 10 + 敏捷 + 力量 + 魅力 − 目标敏捷；拉高敏捷 / 魅力保证命中（1d20 ≤ 70）。
        jdbc.update("update public.t_character set agility = 30, charm = 30 where character_id = ?",
                actorCharacter);
        stats(firstCharacter, 20, 100);
        stats(secondCharacter, 20, 100);
        place(actorCharacter, world.mapId(), 2, 2);       // 施放者离释放点 2 格，不在作用范围内
        place(firstCharacter, world.mapId(), 0, 1);
        place(secondCharacter, world.mapId(), 1, 1);
        String skillId = newSkill("范围分摊技能", 2, 1, 0);
        rangeType(skillId, "AREA");                        // 契约 §109：范围技能可只给地图格
        jdbc.update("update public.t_skill set damage_value = 5 where skill_id = ?", skillId);
        equip(actorCharacter, skillId);

        Map<String, Object> view = data(battleAction(world, battleId, body(
                "actionType", SKILL_DAMAGE, "actorCampaignCharacterId", actorCc,
                "skillId", skillId, "releaseRowNo", 0, "releaseColNo", 1)));

        List<Map<String, Object>> actions = actionsOf(world, SKILL_DAMAGE);
        assertThat(actions).as("范围技能只给地图格也能施放：作用集合 = 两名目标").hasSize(2);
        assertThat(view.get("targetCampaignCharacterId")).as("回执 = 排序第一条").isNotNull();
        assertThat(actions).allSatisfy(row -> {
            assertThat(((Number) row.get("damageValue")).intValue())
                    .as("伤害池 5 ÷ 2 → 每个目标 ceil = 3").isEqualTo(3);
            assertThat(((Number) row.get("healthAfter")).intValue()).isEqualTo(17);
        });
        assertThat(healthOf(firstCharacter)).isEqualTo(17);
        assertThat(healthOf(secondCharacter)).isEqualTo(17);
        assertThat(healthOf(actorCharacter)).as("施放者不在范围内，不被分摊").isEqualTo(30);
    }

    /** §109.2：单体技能不接受地图格释放点（只能选角色作为施放目标）。 */
    @Test
    void singleSkillRejectsGroundReleasePoint() {
        World world = newWorld(3, 3);
        Fixture fixture = newSkillFixture(world, 7915, 2, 0, 1);   // 作用距离 0 → 单体
        place(fixture.actorCharacter(), world.mapId(), 0, 0);
        place(fixture.targetCharacter(), world.mapId(), 0, 1);

        ResponseEntity<Map> resp = battleAction(world, fixture.battleId(), body(
                "actionType", SKILL_DAMAGE, "actorCampaignCharacterId", fixture.actorCc(),
                "targetCampaignCharacterId", fixture.targetCc(), "skillId", fixture.skillId(),
                "releaseRowNo", 0, "releaseColNo", 1));
        assertCode(resp, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(String.valueOf(resp.getBody().get("message"))).contains("单体技能");
        assertThat(actionsOf(world, SKILL_DAMAGE)).isEmpty();
    }

    /** §110：伤害结算管理器按战役隔离——别的战役的卡直接 40414，生命值不动。 */
    @Test
    void damageManagerRejectsCardFromAnotherCampaign() {
        World first = newWorld(3, 3);
        String character = newNpcCard(first.token(), "隔离甲");
        String cc = campaignCharacter(first.campaignId(), character);
        stats(character, 20, 100);

        // 换一个不存在的战役 id：管理器必须按「卡确实属于该战役」判 40414，而不是照打。
        assertThatThrownBy(() -> damageManager.apply(
                "it-missing-campaign-" + suffix, cc, 5, DamageSource.SKILL, LocalDateTime.now()))
                .isInstanceOf(BizException.class);
        assertThat(healthOf(character)).as("跨战役被拒，生命值不动").isEqualTo(20);

        DamageManager.DamageApplied applied = damageManager.apply(
                first.campaignId(), cc, 5, DamageSource.WEAPON, LocalDateTime.now());
        assertThat(applied.healthBefore()).isEqualTo(20);
        assertThat(applied.healthAfter()).isEqualTo(15);
        assertThat(applied.unfightable()).isFalse();
        assertThat(healthOf(character)).isEqualTo(15);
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

    /** 位置行（`ON_MAP`）：本批位置写接口属别的任务，夹具直接落库。 */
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

    private void setProfession(String characterId, int professionPoint) {
        jdbc.update("update public.t_character set profession_point = ?, updated_at = ? where character_id = ?",
                professionPoint, LocalDateTime.now(), characterId);
    }

    /**
     * 技能定义（夹具直插）：`use_range` / `effect_range`（可空 = NULL）/ `buff_duration_rounds`，
     * 不扣点。定义写接口由定义层任务覆盖，这里造的是「已启用、带作用距离」的前置状态。
     */
    private String newSkill(String name, int useRange, Integer effectRange, int buffRounds) {
        return newSkill(name, useRange, effectRange, buffRounds, null, 0);
    }

    private String newSkill(String name, int useRange, Integer effectRange, int buffRounds,
                            String costType, int costAmount) {
        String skillId = newId("s");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill (skill_id, skill_name, skill_type, status, created_at, updated_at)"
                + " values (?, ?, ?, ?, ?, ?)", skillId, name + "_" + suffix, "ACTIVE", "ENABLED", now, now);
        jdbc.update("update public.t_skill set use_range = ?, effect_range = ?, buff_duration_rounds = ?"
                        + " where skill_id = ?", useRange, effectRange, buffRounds, skillId);
        if (costType != null && costAmount > 0) {
            jdbc.update("insert into public.t_skill_cost (skill_cost_id, skill_id, cost_type,"
                            + " cost_amount, item_id, item_type, sort_no, created_at, updated_at)"
                            + " values (?, ?, ?, ?, null, null, 0, ?, ?)",
                    newId("sc"), skillId, costType, costAmount, now, now);
        }
        return skillId;
    }

    private void addSkillAttr(String skillId, String attrCode, int value) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_attr_value"
                        + " (attr_value_id, owner_type, owner_id, attr_code, num_value, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("av"), "SKILL", skillId, attrCode, value, "ENABLED", now, now);
    }

    /** 契约 §109：给夹具技能显式定范围类型（直接落库；作用距离 0 也可以是范围技能）。 */
    private void rangeType(String skillId, String rangeType) {
        jdbc.update("update public.t_skill set range_type = ? where skill_id = ?", rangeType, skillId);
    }

    private void equip(String characterId, String skillId) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_skill"
                        + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                newId("cs"), characterId, skillId, "EQUIPPED", now, now);
    }

    /** 消耗品定义（夹具直插）：治疗量 / 使用距离 / 作用距离 / 可堆叠。 */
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

    /** 一场最小战斗 + 一个已装配技能（攻击距离 / 作用距离由调用方给）。 */
    private Fixture newSkillFixture(World world, int seed, int useRange, Integer effectRange, int buffRounds) {
        String actorCharacter = newNpcCard(world.token(), "夹具甲");
        String targetCharacter = newNpcCard(world.token(), "夹具乙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter);
        String battleId = startBattle(world, seed);
        addParticipant(world, battleId, actorCc);
        addParticipant(world, battleId, targetCc);
        ready(actorCharacter);
        ready(targetCharacter);
        String skillId = newSkill("夹具技能", useRange, effectRange, buffRounds);
        addSkillAttr(skillId, "STRENGTH", 1);
        equip(actorCharacter, skillId);
        return new Fixture(battleId, actorCc, targetCc, actorCharacter, targetCharacter, skillId);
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

    // ---------- 读库断言 ----------

    private List<Map<String, Object>> actionsOf(World world, String actionType) {
        return dataList(get("/api/campaigns/" + world.campaignId() + "/actions", world.token())).stream()
                .filter(row -> actionType.equals(row.get("actionType")))
                .toList();
    }

    private List<String> targetsOf(List<Map<String, Object>> actions) {
        return actions.stream().map(row -> String.valueOf(row.get("targetCampaignCharacterId"))).toList();
    }

    private Integer healthAfterOf(List<Map<String, Object>> actions, String campaignCharacterId) {
        return actions.stream()
                .filter(row -> campaignCharacterId.equals(row.get("targetCampaignCharacterId")))
                .map(row -> ((Number) row.get("healthAfter")).intValue())
                .findFirst().orElseThrow(() -> new AssertionError("作用集合里没有 " + campaignCharacterId));
    }

    private Integer healthOf(String characterId) {
        return jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer professionOf(String characterId) {
        return jdbc.queryForObject("select profession_point from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer itemQuantityOf(String characterItemId) {
        return jdbc.queryForObject("select quantity from public.t_character_item"
                + " where character_item_id = ?", Integer.class, characterItemId);
    }

    private Integer effectRangeOfSkill(String skillId) {
        return jdbc.queryForObject("select effect_range from public.t_skill where skill_id = ?",
                Integer.class, skillId);
    }

    private int buffCount(String battleId) {
        return jdbc.queryForObject("select count(*) from public.t_battle_buff where battle_id = ?",
                Integer.class, battleId);
    }

    private int buffTargetCount(String battleId) {
        return jdbc.queryForObject("select count(distinct participant_id) from public.t_battle_buff"
                + " where battle_id = ?", Integer.class, battleId);
    }

    private int stateCount(String characterId) {
        return jdbc.queryForObject("select count(*) from public.t_character_state where character_id = ?",
                Integer.class, characterId);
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
