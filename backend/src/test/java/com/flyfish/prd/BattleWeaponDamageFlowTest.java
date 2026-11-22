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
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * （契约 §44）武器伤害 `WEAPON_DAMAGE` 的端到端测试。
 *
 * # 每个用例保护哪一条契约
 *
 * | 用例 | 契约 |
 * |---|---|
 * | 命中 / 伤害逐值 | §44.3 第 2–3 步：命中公式与 `SKILL_DAMAGE` 相同；伤害 = 武器修正 + 力量 + 精神 − 目标体质 − **目标力量** + 格子项 |
 * | 空手 | §44.3：`characterItemId` 可省，武器修正按 0、`item_id` 留空 |
 * | 未命中 | §44.3 第 4 步：伤害相关字段全 `null`、不扣血；`item_id` / 骰值仍落库 |
 * | 同一 1d20 序列 | §44.3 第 2 步：`SKILL_DAMAGE` 与 `WEAPON_DAMAGE` 共用同一串骰值 |
 * | 技能不被武器污染 | §44.7 效力边界 ⑤：`SKILL_DAMAGE` 的武器修正仍按 0 |
 * | 武器不合格 | §44.3 第 1 步 / §44.5：行不存在或不属于行动者 → `40416`；非武器 / 未装备 / 停用 / 非 HELD → `40000` |
 * | 目标 / 行动者边界 | §44.5：目标缺 → `40000`、不是参战者 → `40413`、已退出 → `40935`、行动者不可战斗 → `40916` |
 * | 击杀与自动判定 | §44.3 第 5–6 步：生命 ≤ 0 → 本战役 `UNFIGHTABLE`；自动判定因武器伤害触发（含击杀与未命中） |
 * | 批次 121 生命下限 | 伤害超过剩余生命 → 行动行 `healthAfter = 0`、库里生命 0，**不出现负数** |
 * | 批次 121 每回合一次 | 同角色同战役回合第二击 → `400 / 40000`、不落行、生命不变；下一回合可再击（战斗内 + 战役层两条路径） |
 *
 * # 夹具纪律
 *
 * 与 `BattleFlowTest` 相同：与被测行为无关的前置状态（战役角色卡、`T_CHARACTER` 数值、物品定义、
 * 手里的物品行）**直接落库**——这些列没有面向本测试的写接口；被断言的东西一律打在真实接口 / 库上。
 * `T_ITEM.weapon_damage` 的写接口校验由 {@code ItemDefinitionFlowTest} 覆盖，这里只负责战斗结算。
 */
class BattleWeaponDamageFlowTest extends AbstractApiTest {

    // ==================== 伤害公式 ====================

    /**
     * 命中后伤害逐值 = **武器修正(7) + 力量(4) + 精神(6) − 目标体质(3) − 目标力量(2)**
     * **+ 出手格 DAMAGE(3) − 目标格 DAMAGE_REDUCTION(1) = 14**。
     *
     * 目标魅力故意设成 5（≠ 目标力量 2）：若实现误用技能伤害的「目标魅力」，期望值会变成 11
     * ——这条能区分「复制了技能公式」和「按 §3.5 武器伤害行实现」。
     * 同时验 `item_id` 写的是**武器定义 ID**、生命值真的扣、行动记录指向目标参战者。
     */
    @Test
    void hitAppliesWeaponModifierAndTargetStrength() {
        World world = newWorld();
        Duel duel = newDuel(world, 3701);
        String weaponId = newWeapon("重剑", 7, "ENABLED");
        String characterItemId = heldItem(duel.actorCharacter(), weaponId, "RIGHT_HAND", "HELD");

        // 命中值 = 10 + 敏捷 11 + 力量 4 + 魅力 11 − 目标敏捷 0 + 出手格 HIT 2 − 目标格 DODGE 1 = 37 ≥ 骰面上限 → 必中
        setCharacter(duel.actorCharacter(), 1, 4, 0, 6, 11, 11, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 2, 3, 0, 0, 5, 20, 10, 0);
        place(duel.actorCharacter(), world.mapId(), 1, 0);
        place(duel.targetCharacter(), world.mapId(), 1, 1);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 1, 0), "DAMAGE", 3);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 1, 1), "DAMAGE_REDUCTION", 1);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 1, 0), "HIT", 2);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 1, 1), "DODGE", 1);

        Map<String, Object> action = data(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(),
                characterItemId));

        assertThat(action.get("actionType")).isEqualTo("WEAPON_DAMAGE");
        assertThat(action.get("hitValue")).as("命中公式与技能伤害相同（含格子 HIT / DODGE）").isEqualTo(37);
        assertThat(action.get("isHit")).as("命中值 37 ≥ 骰面上限，必中").isEqualTo(1);
        // 7 + 4 + 6 − 3 − 2 + 3 − 1 = 14（若误用目标魅力 5 会是 11）
        assertThat(action.get("damageValue")).isEqualTo(14);
        assertThat(action.get("healthBefore")).isEqualTo(20);
        assertThat(action.get("healthAfter")).isEqualTo(6);
        assertThat(jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, duel.targetCharacter())).as("扣血要落库").isEqualTo(6);

        // item_id = **武器定义 ID**（不是 character_item_id），行动类型与目标参战者都写对
        assertThat(action.get("itemId")).as("响应 itemId 是武器定义 ID").isEqualTo(weaponId);
        assertThat(action.get("targetCampaignCharacterId"))
                .isEqualTo(duel.targetCc());
        assertThat(jdbc.queryForObject("select item_id from public.t_campaign_action where action_id = ?",
                String.class, action.get("actionId"))).as("item_id 要落到行动记录").isEqualTo(weaponId);
        assertThat(jdbc.queryForObject("select action_type from public.t_campaign_action where action_id = ?",
                String.class, action.get("actionId"))).isEqualTo("WEAPON_DAMAGE");
    }

    /** 空手：不传 `characterItemId` → 行动成立、武器修正按 0、`item_id` 留空（不是 `40000`）。 */
    @Test
    void emptyHandUsesZeroWeaponModifierAndLeavesItemIdNull() {
        World world = newWorld();
        Duel duel = newDuel(world, 3702);
        setCharacter(duel.actorCharacter(), 1, 4, 0, 6, 11, 11, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 2, 3, 0, 0, 5, 20, 10, 0);
        place(duel.actorCharacter(), world.mapId(), 0, 0);
        place(duel.targetCharacter(), world.mapId(), 0, 1);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 0, 0), "DAMAGE", 3);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 0, 1), "DAMAGE_REDUCTION", 1);

        Map<String, Object> action = data(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(), null));

        assertThat(action.get("isHit")).isEqualTo(1);
        // 0 + 4 + 6 − 3 − 2 + 3 − 1 = 7
        assertThat(action.get("damageValue")).as("空手只是武器修正按 0").isEqualTo(7);
        assertThat(action.get("healthAfter")).isEqualTo(13);
        assertThat(action.get("itemId")).as("空手 itemId 为 null").isNull();
        assertThat(jdbc.queryForObject("select item_id from public.t_campaign_action where action_id = ?",
                String.class, action.get("actionId"))).as("空手时库里也留空").isNull();
    }

    /**
     * 未命中：伤害 / 生命字段全 `null`、不扣血；但**武器与骰值照常落库**（契约 §44.3 第 4 步只说
     * 「伤害相关字段全 null」——`item_id` 不是伤害字段）。
     */
    @Test
    void missLeavesDamageFieldsNullButRecordsWeaponAndRoll() {
        World world = newWorld();
        Duel duel = newDuel(world, 3703);
        String weaponId = newWeapon("短剑", 7, "ENABLED");
        String characterItemId = heldItem(duel.actorCharacter(), weaponId, "RIGHT_HAND", "HELD");
        setCharacter(duel.actorCharacter(), 1, 0, 0, 0, 0, 0, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 9, 0, 20, 10, 0);   // 目标敏捷 9
        place(duel.actorCharacter(), world.mapId(), 2, 0);
        place(duel.targetCharacter(), world.mapId(), 2, 1);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 2, 1), "DODGE", 3);    // 命中值 10 − 9 − 3 = −2

        Map<String, Object> action = data(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(),
                characterItemId));

        assertThat(action.get("hitValue")).isEqualTo(-2);
        assertThat(action.get("isHit")).as("命中值 −2，1d20 永远打不中").isEqualTo(0);
        assertThat(action.get("hitRoll")).isEqualTo(BattleDice.roll(3703, 1));
        assertThat(action.get("damageValue")).isNull();
        assertThat(action.get("healthBefore")).isNull();
        assertThat(action.get("healthAfter")).isNull();
        assertThat(jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, duel.targetCharacter())).as("未命中不扣生命").isEqualTo(20);
        assertThat(jdbc.queryForObject("select damage_value from public.t_campaign_action where action_id = ?",
                Integer.class, action.get("actionId"))).as("未命中时库里也留空，不是 0").isNull();
        assertThat(jdbc.queryForObject("select item_id from public.t_campaign_action where action_id = ?",
                String.class, action.get("actionId"))).as("未命中也要记下用的是哪把武器").isEqualTo(weaponId);
    }

    // ==================== 与技能伤害的关系 ====================

    /**
     * 契约 §44.3 第 2 步：命中公式与 `SKILL_DAMAGE` **完全相同、同一 1d20 序列**。
     *
     * 同场战斗先打一次技能、再打一次武器伤害：两次 `hitValue` 必须相等，骰值必须分别等于
     * `BattleDice.roll(种子, 1)` / `roll(种子, 2)`——「同一序列」不是"各自从头掷"。
     */
    @Test
    void weaponDamageSharesSkillDamageHitFormulaAndD20Sequence() {
        World world = newWorld();
        Duel duel = newDuel(world, 3704);
        String skillId = newSkill("同序列技能");
        equip(duel.actorCharacter(), skillId);
        String weaponId = newWeapon("同序列武器", 3, "ENABLED");
        String characterItemId = heldItem(duel.actorCharacter(), weaponId, "LEFT_HAND", "HELD");
        setCharacter(duel.actorCharacter(), 1, 4, 0, 6, 11, 11, 100, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 2, 2, 0, 0, 5, 100, 10, 0);

        Map<String, Object> skill = data(attackSkill(world, duel, duel.actorCc(), duel.targetCc(), skillId));
        Map<String, Object> weapon = data(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(),
                characterItemId));

        assertThat(skill.get("hitValue")).as("同一公式").isEqualTo(weapon.get("hitValue"));
        assertThat(skill.get("hitRoll")).as("技能伤害是第 1 次掷骰").isEqualTo(BattleDice.roll(3704, 1));
        assertThat(weapon.get("hitRoll")).as("武器伤害接着用第 2 次掷骰（同一序列）")
                .isEqualTo(BattleDice.roll(3704, 2));
        assertThat(jdbc.queryForObject("select hit_roll from public.t_campaign_action where action_id = ?",
                Integer.class, skill.get("actionId"))).as("技能行动的骰值落库").isEqualTo(BattleDice.roll(3704, 1));
        assertThat(jdbc.queryForObject("select hit_roll from public.t_campaign_action where action_id = ?",
                Integer.class, weapon.get("actionId"))).as("武器行动的骰值落库").isEqualTo(BattleDice.roll(3704, 2));
    }

    /**
     * §44.7 效力边界 ⑤：`SKILL_DAMAGE` **一字不改**——装备了高伤害武器也不进技能伤害公式
     * （技能公式里的「武器修正」仍按 0；只有 `WEAPON_DAMAGE` 读 `weapon_damage`）。
     *
     * 目标魅力 5（≠ 目标力量 2）是故意的：技能伤害减项是目标魅力，武器伤害减项是目标力量，
     * 两条公式在这里必须分道扬镳。
     */
    @Test
    void skillDamageStillIgnoresEquippedWeapon() {
        World world = newWorld();
        Duel duel = newDuel(world, 3705);
        String skillId = newSkill("不吃武器技能");
        equip(duel.actorCharacter(), skillId);
        String weaponId = newWeapon("高伤害武器", 9, "ENABLED");
        heldItem(duel.actorCharacter(), weaponId, "RIGHT_HAND", "HELD");
        setCharacter(duel.actorCharacter(), 1, 4, 0, 6, 11, 11, 50, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 2, 2, 0, 0, 5, 50, 10, 0);

        Map<String, Object> action = data(attackSkill(world, duel, duel.actorCc(), duel.targetCc(), skillId));

        // 技能伤害 = 技能基础(0) + 天赋(0) + 武器修正(0) + 力量 4 + 精神 6 − 目标体质 2 − 目标魅力 5 = 3
        assertThat(action.get("damageValue")).as("装备武器不改变技能伤害公式").isEqualTo(3);
        assertThat(action.get("itemId")).as("技能伤害不写 item_id").isNull();
    }

    // ==================== 武器不合格 ====================

    /**
     * `characterItemId` 给了就必须是**行动者身上的 HELD 启用武器、且装备在左右手槽**
     * （契约 §44.3 第 1 步 / §44.5）：行不存在或不属于行动者 → `40416`；其余 → `40000`。
     *
     * 每条单独打一次接口（一次只错一项），并断言**被拒的行动一条都不落库**。
     */
    @Test
    void invalidOrUnusableWeaponsAreRejected() {
        World world = newWorld();
        Duel duel = newDuel(world, 3706);
        String actor = duel.actorCharacter();

        // 行不存在 → 40416
        assertCode(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(),
                        "it_no_such_ci_" + suffix),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_ITEM_NOT_FOUND);

        // 别人的武器 → 40416
        String stranger = newNpcCard(world.token(), "武器主人");
        String strangerWeaponId = newWeapon("别人的剑", 5, "ENABLED");
        String strangerItemId = heldItem(stranger, strangerWeaponId, "RIGHT_HAND", "HELD");
        assertCode(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(), strangerItemId),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_ITEM_NOT_FOUND);

        // 非武器（消耗品）即使 HELD + 在右手里 → 40000（类型）
        String potionId = newItem("不是武器", "CONSUMABLE", "ENABLED");
        String potionItemId = heldItem(actor, potionId, "RIGHT_HAND", "HELD");
        assertCode(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(), potionItemId),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 武器但散放在背包（equip_slot 为空）→ 40000（未装备）
        String looseWeaponId = newWeapon("背包里的剑", 5, "ENABLED");
        String looseItemId = heldItem(actor, looseWeaponId, null, "HELD");
        assertCode(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(), looseItemId),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 武器定义停用 → 40000
        String disabledWeaponId = newWeapon("停用武器", 5, "DISABLED");
        String disabledItemId = heldItem(actor, disabledWeaponId, "LEFT_HAND", "HELD");
        assertCode(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(), disabledItemId),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 武器但没在左右手槽（HEAD 是非法数据，直接落库造前置状态）→ 40000（槽位）
        String headWeaponId = newWeapon("头上的剑", 5, "ENABLED");
        String headItemId = heldItem(actor, headWeaponId, "HEAD", "HELD");
        assertCode(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(), headItemId),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 已移除的持有行 → 40000（HELD 条件）
        String removedWeaponId = newWeapon("已移除的剑", 5, "ENABLED");
        String removedItemId = heldItem(actor, removedWeaponId, null, "REMOVED");
        assertCode(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(), removedItemId),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 「省略 = 空手」，空串不是省略：落到「持有行查不到」→ 40416（契约 §44.3 只说省略是空手）
        assertCode(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(), ""),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_ITEM_NOT_FOUND);

        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action where battle_id = ?",
                Integer.class, duel.battleId())).as("被拒的行动一条都不落库").isZero();
    }

    // ==================== 目标 / 行动者边界 ====================

    /** 目标缺 → `40000`；不是本战斗参战者 → `40413`；已退出 → `40935`（§44.5）。 */
    @Test
    void targetMustBeInBattleAndStillActive() {
        World world = newWorld();
        Duel duel = newDuel(world, 3707);

        assertCode(postAction(duel.battleId(),
                        body("actionType", "WEAPON_DAMAGE",
                                "actorCampaignCharacterId", duel.actorCc()), world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        String outsider = campaignCharacter(world.campaignId(), newNpcCard(world.token(), "局外人"), "ACTIVE");
        assertCode(attackWeapon(world, duel, duel.actorCc(), outsider, null),
                HttpStatus.NOT_FOUND, ErrorCode.BATTLE_PARTICIPANT_NOT_FOUND);
        assertCode(attackWeapon(world, duel, duel.actorCc(), "cc_no_such_" + suffix, null),
                HttpStatus.NOT_FOUND, ErrorCode.BATTLE_PARTICIPANT_NOT_FOUND);

        data(leave(world.token(), duel.battleId(), participantIdOf(duel.battleId(), duel.targetCc())));
        assertCode(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(), null),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_PARTICIPANT_LEFT);

        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action where battle_id = ?",
                Integer.class, duel.battleId())).as("被拒的行动一条都不落库").isZero();
    }

    /** 行动者不可战斗 → `40916`（与技能伤害同一套判定顺序）。 */
    @Test
    void unfightableActorCannotWeaponDamage() {
        World world = newWorld();
        Duel duel = newDuel(world, 3708);
        jdbc.update("update public.t_campaign_character set combat_status = ? where campaign_character_id = ?",
                CombatStatuses.UNFIGHTABLE, duel.actorCc());

        assertCode(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(), null),
                HttpStatus.CONFLICT, ErrorCode.CHARACTER_NOT_FIGHTABLE);
        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action where battle_id = ?",
                Integer.class, duel.battleId())).isZero();
    }

    // ==================== 击杀 + 胜负自动判定（§44.3 第 5–6 步） ====================

    /**
     * 武器伤害击杀最后一个玩家方在战者：目标生命归零 → 本战役 `UNFIGHTABLE`；
     * **自动判定触发** → 战斗 `FINISHED` / `NPC_WIN`，并按 §38.7 结算经验。
     */
    @Test
    void weaponKillMarksUnfightableAndAutoFinishesWithNpcWin() {
        World world = newWorld();
        String playerToken = createUserAndLogin("it_b37_wd_p_" + suffix, Roles.PLAYER);
        Mixed mixed = newMixedBattle(world, playerToken, 3709);
        String weaponId = newWeapon("击杀武器", 7, "ENABLED");
        String characterItemId = heldItem(mixed.npcCharacter(), weaponId, "RIGHT_HAND", "HELD");
        // 必中（敏捷 11 + 力量 5 + 魅力 11）；伤害 7 + 5 = 12 ≥ 目标生命 5
        setCharacter(mixed.npcCharacter(), 1, 5, 0, 0, 11, 11, 100, 10, 0);
        setCharacter(mixed.playerCharacter(), 1, 0, 0, 0, 0, 0, 5, 10, 0);

        Map<String, Object> action = data(attackWeapon(world, mixed.battleId(), mixed.npcCc(),
                mixed.playerCc(), characterItemId));

        assertThat(action.get("isHit")).isEqualTo(1);
        assertThat(action.get("damageValue")).isEqualTo(12);
        // （批次 121）生命值不可为负：12 点伤害打在 5 点生命上 → 结算值夹到 0（原 -7 已废止）
        assertThat(action.get("healthAfter")).isEqualTo(0);
        assertThat(jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, mixed.playerCharacter())).as("库里生命也不出现负数").isZero();
        assertThat(combatStatusOf(mixed.playerCc())).as("生命 ≤ 0 → 本战役不可战斗")
                .isEqualTo(CombatStatuses.UNFIGHTABLE);

        Map<String, Object> detail = detailOf(mixed.battleId(), world.token());
        assertThat(detail.get("status")).as("玩家方在战者全灭 → 自动结束").isEqualTo("FINISHED");
        assertThat(detail.get("result")).isEqualTo("NPC_WIN");
        // 双方都是 1 级：NPC 胜 15 + 0，玩家负 5 + 0
        assertThat(expOf(mixed.npcCharacter())).isEqualTo(15);
        assertThat(expOf(mixed.playerCharacter())).isEqualTo(5);
    }

    /**
     * 契约 §44.3 第 6 步：自动判定在**结算完成后（含未命中）**触发。
     *
     * 夹具先把玩家方在战者置为不可战斗，再发一次**必中的反面——必不中**的武器伤害：
     * 若实现把触发点写成「只在命中后」，战斗会停在 `ONGOING`。
     */
    @Test
    void autoJudgementTriggersEvenWhenWeaponDamageMisses() {
        World world = newWorld();
        String playerToken = createUserAndLogin("it_b37_wd_p2_" + suffix, Roles.PLAYER);
        Mixed mixed = newMixedBattle(world, playerToken, 3710);
        String weaponId = newWeapon("打不中的武器", 7, "ENABLED");
        String characterItemId = heldItem(mixed.npcCharacter(), weaponId, "RIGHT_HAND", "HELD");
        setCharacter(mixed.npcCharacter(), 1, 0, 0, 0, 0, 0, 10, 10, 0);
        setCharacter(mixed.playerCharacter(), 1, 0, 0, 0, 15, 0, 10, 10, 0);   // 命中值 10 − 15 < 1
        // 玩家方已在战者全部不可战斗（前置状态用夹具造）
        jdbc.update("update public.t_campaign_character set combat_status = ? where campaign_character_id = ?",
                CombatStatuses.UNFIGHTABLE, mixed.playerCc());

        Map<String, Object> action = data(attackWeapon(world, mixed.battleId(), mixed.npcCc(),
                mixed.playerCc(), characterItemId));

        assertThat(action.get("isHit")).as("必不中").isEqualTo(0);
        assertThat(combatStatusOf(mixed.playerCc())).isEqualTo(CombatStatuses.UNFIGHTABLE);
        assertThat(jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, mixed.playerCharacter())).as("未命中不扣生命").isEqualTo(10);

        Map<String, Object> detail = detailOf(mixed.battleId(), world.token());
        assertThat(detail.get("status")).as("未命中也要触发自动判定（§44.3 第 6 步）").isEqualTo("FINISHED");
        assertThat(detail.get("result")).isEqualTo("NPC_WIN");
        assertThat(expOf(mixed.npcCharacter())).isEqualTo(15);
    }

    // ==================== 数值来源与效力边界 ====================

    /**
     * 武器修正确实来自**所选武器定义**：同一场战斗、同样的属性与格子，换成 `weapon_damage` 小 5 的武器，
     * 伤害就差 5。只钉「有武器修正」而不钉「差多少」的话，读错列（比如读成治疗量 / 读成固定值）
     * 仍然可能碰巧对上。
     */
    @Test
    void weaponModifierComesFromTheSelectedWeaponDefinition() {
        World world = newWorld();
        Duel duel = newDuel(world, 3711);
        String strongWeaponId = newWeapon("强武器", 7, "ENABLED");
        String weakWeaponId = newWeapon("弱武器", 2, "ENABLED");
        String strongItemId = heldItem(duel.actorCharacter(), strongWeaponId, "RIGHT_HAND", "HELD");
        String weakItemId = heldItem(duel.actorCharacter(), weakWeaponId, "LEFT_HAND", "HELD");
        setCharacter(duel.actorCharacter(), 1, 4, 0, 6, 11, 11, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 100, 10, 0);

        int strongDamage = ((Number) data(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(),
                strongItemId)).get("damageValue")).intValue();
        // （批次 121）每角色每战役回合最多一次武器攻击：两次数值比较必须跨回合
        nextRound(world.token(), duel.battleId());
        int weakDamage = ((Number) data(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(),
                weakItemId)).get("damageValue")).intValue();

        // 两次都必中（命中值 36），只有武器修正不同：7 − 2 = 5
        assertThat(strongDamage - weakDamage).as("伤害差 = 两把武器的 weapon_damage 差").isEqualTo(5);
    }

    /**
     * （批次 121）**生命值不可为负**：伤害超过剩余生命 → 行动行 `healthAfter = 0`、
     * 库里生命 = 0，任何位置都不出现负数。
     */
    @Test
    void overkillClampsHealthAtZeroInActionAndDatabase() {
        World world = newWorld();
        Duel duel = newDuel(world, 3800);
        String weaponId = newWeapon("过量伤害武器", 50, "ENABLED");
        String characterItemId = heldItem(duel.actorCharacter(), weaponId, "RIGHT_HAND", "HELD");
        setCharacter(duel.actorCharacter(), 1, 0, 0, 0, 11, 11, 100, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 5, 10, 0);   // 5 点生命

        Map<String, Object> action = data(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(),
                characterItemId));

        assertThat(action.get("isHit")).isEqualTo(1);
        assertThat(((Number) action.get("healthBefore")).intValue()).isEqualTo(5);
        assertThat(((Number) action.get("damageValue")).intValue()).as("50 > 5，超过剩余生命").isGreaterThan(5);
        assertThat(action.get("healthAfter")).as("结算值下限 0，不是负数").isEqualTo(0);
        assertThat(jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, duel.targetCharacter())).as("库里生命也不出现负数").isZero();
        assertThat(jdbc.queryForObject("select health_after from public.t_campaign_action where action_id = ?",
                Integer.class, action.get("actionId"))).as("行动行 health_after 落 0").isZero();
    }

    /**
     * （批次 121）**每角色每战役回合最多一次武器攻击**（战斗内路径）：同回合第二击 →
     * `400 / 40000`，不落行动行、生命不变；推进到下一回合后可以再次攻击。
     */
    @Test
    void secondWeaponAttackInSameRoundIsRejectedUntilNextRound() {
        World world = newWorld();
        Duel duel = newDuel(world, 3801);
        String weaponId = newWeapon("每回合一次武器", 3, "ENABLED");
        String characterItemId = heldItem(duel.actorCharacter(), weaponId, "RIGHT_HAND", "HELD");
        setCharacter(duel.actorCharacter(), 1, 0, 0, 0, 11, 11, 100, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 100, 10, 0);

        data(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(), characterItemId));
        int healthAfterFirst = jdbc.queryForObject(
                "select health_point from public.t_character where character_id = ?",
                Integer.class, duel.targetCharacter());
        int actionsAfterFirst = jdbc.queryForObject(
                "select count(*) from public.t_campaign_action where battle_id = ?",
                Integer.class, duel.battleId());

        ResponseEntity<Map> second = attackWeapon(world, duel, duel.actorCc(), duel.targetCc(), characterItemId);
        assertCode(second, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(String.valueOf(second.getBody().get("message")))
                .as("错误提示要说明每回合最多一次").contains("每回合").contains("一次");
        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action where battle_id = ?",
                Integer.class, duel.battleId())).as("被拒的第二击不落行动行").isEqualTo(actionsAfterFirst);
        assertThat(jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, duel.targetCharacter())).as("被拒的第二击不改生命").isEqualTo(healthAfterFirst);

        // 推进到下一回合 → 同一角色可以再次武器攻击
        nextRound(world.token(), duel.battleId());
        assertThat(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(), characterItemId).getStatusCode())
                .as("新回合可以再次武器攻击").isEqualTo(HttpStatus.OK);
        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action"
                        + " where battle_id = ? and action_type = ?",
                Integer.class, duel.battleId(), "WEAPON_DAMAGE")).as("两次成功攻击各落一行").isEqualTo(2);
    }

    /**
     * （批次 121）同一限制对**战役层路径**（无进行中战斗 → `campaignWeaponDamage`）同样生效：
     * 同回合第二击 → `400 / 40000`、不落行、生命不变；战役回合 +1 后可再次攻击。
     */
    @Test
    void campaignWeaponAttackIsLimitedToOnePerCampaignRound() {
        World world = newWorld();
        String actorCharacter = newNpcCard(world.token(), "战役层攻击者");
        String targetCharacter = newNpcCard(world.token(), "战役层目标");
        setCharacter(actorCharacter, 1, 0, 0, 0, 0, 0, 100, 10, 0);
        setCharacter(targetCharacter, 1, 0, 0, 0, 0, 0, 100, 10, 0);
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter, "ACTIVE");
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter, "ACTIVE");

        Map<String, Object> first = data(campaignAttackWeapon(world.token(), world.campaignId(), actorCc, targetCc));
        assertThat(first.get("battleId")).as("无进行中战斗 → 战役层行动").isNull();
        int healthAfterFirst = jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, targetCharacter);

        ResponseEntity<Map> second = campaignAttackWeapon(world.token(), world.campaignId(), actorCc, targetCc);
        assertCode(second, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(String.valueOf(second.getBody().get("message"))).contains("每回合").contains("一次");
        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action"
                        + " where campaign_id = ? and action_type = ?",
                Integer.class, world.campaignId(), "WEAPON_DAMAGE")).as("被拒的第二击不落行动行").isEqualTo(1);
        assertThat(jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, targetCharacter)).as("被拒的第二击不改生命").isEqualTo(healthAfterFirst);

        // 无战斗时没有 rounds/next 入口：直接推进战役回合（造「下一回合」状态）。
        jdbc.update("update public.t_campaign set round_no = round_no + 1 where campaign_id = ?",
                world.campaignId());
        assertThat(campaignAttackWeapon(world.token(), world.campaignId(), actorCc, targetCc).getStatusCode())
                .as("新回合可以再次武器攻击").isEqualTo(HttpStatus.OK);
        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action"
                        + " where campaign_id = ? and action_type = ?",
                Integer.class, world.campaignId(), "WEAPON_DAMAGE")).isEqualTo(2);
    }

    /** 生命值**恰好归零**也算不可战斗（与技能伤害同口径，§44.3 第 5 步的「≤ 0」）。 */
    @Test
    void healthExactlyZeroAfterWeaponDamageMarksUnfightable() {
        World world = newWorld();
        Duel duel = newDuel(world, 3712);
        String weaponId = newWeapon("刚好打空的武器", 7, "ENABLED");
        String characterItemId = heldItem(duel.actorCharacter(), weaponId, "RIGHT_HAND", "HELD");
        // 伤害 = 7 + 力量 3 = 10 = 目标生命 → 恰好归零
        setCharacter(duel.actorCharacter(), 1, 3, 0, 0, 11, 11, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 10, 10, 0);

        Map<String, Object> action = data(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(),
                characterItemId));

        assertThat(action.get("isHit")).isEqualTo(1);
        assertThat(action.get("damageValue")).isEqualTo(10);
        assertThat(action.get("healthAfter")).as("恰好归零也算不可战斗").isEqualTo(0);
        assertThat(combatStatusOf(duel.targetCc())).isEqualTo(CombatStatuses.UNFIGHTABLE);
    }

    /**
     * §44.7 效力边界 ③：**不做武器耐久 / 消耗 / 双持**——一次行动只**读**一把武器，
     * 所以武器行与定义一个字段都不该被改（不掉耐久、不消耗、不卸下）。
     */
    @Test
    void weaponDamageNeitherConsumesNorMutatesTheWeapon() {
        World world = newWorld();
        Duel duel = newDuel(world, 3713);
        String weaponId = newWeapon("耐久之剑", 6, "ENABLED");
        String characterItemId = heldItem(duel.actorCharacter(), weaponId, "LEFT_HAND", "HELD");
        setCharacter(duel.actorCharacter(), 1, 4, 0, 6, 11, 11, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 30, 10, 0);

        data(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(), characterItemId));

        assertThat(jdbc.queryForObject("select quantity from public.t_character_item"
                + " where character_item_id = ?", Integer.class, characterItemId)).as("不消耗件数").isEqualTo(1);
        assertThat(jdbc.queryForObject("select status from public.t_character_item"
                + " where character_item_id = ?", String.class, characterItemId)).as("仍是持有中").isEqualTo("HELD");
        assertThat(jdbc.queryForObject("select equip_slot from public.t_character_item"
                + " where character_item_id = ?", String.class, characterItemId)).as("仍装备在左手").isEqualTo("LEFT_HAND");
        assertThat(jdbc.queryForObject("select weapon_damage from public.t_item where item_id = ?",
                Integer.class, weaponId)).as("定义上的数值不被写回").isEqualTo(6);
    }

    /**
     * 已结束的战斗（契约 §58）：`WEAPON_DAMAGE` 不再撞 `40917`——动作走战役层，
     * 结果落 `T_CAMPAIGN_ACTION` 且 `battle_id = null`。
     */
    @Test
    void weaponDamageAfterBattleFinishFallsBackToCampaignLayer() {
        World world = newWorld();
        Duel duel = newDuel(world, 3714);
        String weaponId = newWeapon("收场后的武器", 7, "ENABLED");
        String characterItemId = heldItem(duel.actorCharacter(), weaponId, "RIGHT_HAND", "HELD");
        data(post("/api/battles/" + duel.battleId() + "/finish", null, world.token()));

        Map<String, Object> after =
                data(attackWeapon(world, duel, duel.actorCc(), duel.targetCc(), characterItemId));
        assertThat(after.get("battleId")).as("战斗结束后的动作落战役层").isNull();
        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action where battle_id = ?",
                Integer.class, duel.battleId())).isZero();
    }

    // ==================== 夹具 ====================

    private record World(String token, String campaignId, String mapId) {
    }

    /** 一场最小战斗：两名 NPC 参战者（行动者甲 / 目标乙）。 */
    private record Duel(String battleId, String actorCc, String targetCc,
                        String actorCharacter, String targetCharacter) {
    }

    /** 一套「NPC 一方 + 玩家一方」的战斗（自动判定用例的夹具）。 */
    private record Mixed(String battleId, String npcCc, String playerCc,
                         String npcCharacter, String playerCharacter) {
    }

    private World newWorld() {
        String token = createShopAndLogin("it_b37_wd_shop_" + suffix);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "武器伤害剧本_" + UUID.randomUUID(), "scenarioSummary", "自动化测试"), token))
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
                body("campaignName", "武器伤害团_" + UUID.randomUUID(), "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "武器伤害地图_" + UUID.randomUUID(),
                "rowCount", 3, "colCount", 3, "mapType", "OUTDOOR"), token))
                .get("mapId").toString();
        return new World(token, campaignId, mapId);
    }

    private Duel newDuel(World world, int seed) {
        String actorCharacter = newNpcCard(world.token(), "持械者");
        String targetCharacter = newNpcCard(world.token(), "挨打者");
        // （批次 95 / 契约 §88.2）本批起数值空值按 0 → 空生命即鬼魂态（除结束回合外不能行动）、
        // 空体力走不动。给「不关心公式」的用例一份可行动基线；关心公式的用例随后用 setCharacter 覆盖。
        setCharacter(actorCharacter, 1, 0, 0, 0, 0, 0, 100, 10, 0);
        setCharacter(targetCharacter, 1, 0, 0, 0, 0, 0, 100, 10, 0);
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter, "ACTIVE");
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter, "ACTIVE");
        String battleId = startBattle(world.token(), world.campaignId(), world.mapId(), seed);
        addParticipant(world.token(), battleId, actorCc);
        addParticipant(world.token(), battleId, targetCc);
        return new Duel(battleId, actorCc, targetCc, actorCharacter, targetCharacter);
    }

    private Mixed newMixedBattle(World world, String playerToken, int seed) {
        String npcCharacter = newNpcCard(world.token(), "武器 NPC");
        String playerCharacter = data(post("/api/characters",
                body("characterName", "武器玩家_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), playerToken))
                .get("characterId").toString();
        String npcCc = campaignCharacter(world.campaignId(), npcCharacter, "ACTIVE");
        String playerCc = campaignCharacter(world.campaignId(), playerCharacter, "ACTIVE");
        String battleId = startBattle(world.token(), world.campaignId(), world.mapId(), seed);
        addParticipant(world.token(), battleId, npcCc);
        addParticipant(world.token(), battleId, playerCc);
        return new Mixed(battleId, npcCc, playerCc, npcCharacter, playerCharacter);
    }

    private String newNpcCard(String token, String name) {
        return data(post("/api/npc-characters",
                body("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    /** 武器定义（直接落库：写接口的字段校验由 `ItemDefinitionFlowTest` 覆盖）。 */
    private String newWeapon(String name, int weaponDamage, String status) {
        String itemId = newId("it");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_item"
                        + " (item_id, item_name, item_type, volume, weapon_damage, status, created_at, updated_at)"
                        + " values (?, ?, 'WEAPON', 1, ?, ?, ?, ?)",
                itemId, name + "_" + suffix, weaponDamage, status, now, now);
        return itemId;
    }

    /** 非武器定义（负控用：验证「类型不是武器」这一条）。 */
    private String newItem(String name, String itemType, String status) {
        String itemId = newId("it");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_item"
                        + " (item_id, item_name, item_type, volume, status, created_at, updated_at)"
                        + " values (?, ?, ?, 1, ?, ?, ?)",
                itemId, name + "_" + suffix, itemType, status, now, now);
        return itemId;
    }

    /**
     * 角色持有行。返回 `character_item_id`（请求里要传它）。
     * `equipSlot = null` = 散放；`status` 取字典 `HOLD_STATUS`。
     */
    private String heldItem(String characterId, String itemId, String equipSlot, String status) {
        String id = newId("ci");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_item"
                        + " (character_item_id, character_id, item_id, equip_slot, quantity, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, 1, ?, ?, ?)",
                id, characterId, itemId, equipSlot, status, now, now);
        return id;
    }

    private String campaignCharacter(String campaignId, String characterId, String campaignCharacterStatus) {
        String id = newId("cc");
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)",
                id, campaignId, characterId, campaignCharacterStatus, CombatStatuses.FIGHTABLE,
                LocalDateTime.now(), LocalDateTime.now());
        return id;
    }

    /** 数值列（建卡接口刻意不收，§5.2 / §14.2）。 */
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

    private void setCellAttr(String ownerType, String ownerId, String attrCode, int value) {
        jdbc.update("insert into public.t_attr_value"
                        + " (attr_value_id, owner_type, owner_id, attr_code, num_value, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("av"), ownerType, ownerId, attrCode, value, "ENABLED",
                LocalDateTime.now(), LocalDateTime.now());
    }

    private String newSkill(String name) {
        String skillId = newId("s");
        jdbc.update("insert into public.t_skill (skill_id, skill_name, status, created_at, updated_at)"
                        + " values (?, ?, 'ENABLED', ?, ?)",
                skillId, name + "_" + suffix, LocalDateTime.now(), LocalDateTime.now());
        return skillId;
    }

    private void equip(String characterId, String skillId) {
        jdbc.update("insert into public.t_character_skill"
                        + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, 'EQUIPPED', ?, ?)",
                newId("cs"), characterId, skillId, LocalDateTime.now(), LocalDateTime.now());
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

    /** 推进一个战役回合（走真实端点：`T_CAMPAIGN.round_no + 1` 并同步进行中战斗的展示回合）。 */
    private void nextRound(String token, String battleId) {
        ResponseEntity<Map> resp = post("/api/battles/" + battleId + "/rounds/next", null, token);
        assertThat(resp.getStatusCode()).as("推进回合应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    /** 战役层武器攻击（无 `battleId`）：走 `/campaigns/{id}/actions`。 */
    private ResponseEntity<Map> campaignAttackWeapon(String token, String campaignId,
                                                     String actorCc, String targetCc) {
        return post("/api/campaigns/" + campaignId + "/actions", body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc), token);
    }

    private ResponseEntity<Map> attackWeapon(World world, Duel duel, String actorCc, String targetCc,
                                             String characterItemId) {
        return attackWeapon(world.token(), duel.battleId(), actorCc, targetCc, characterItemId);
    }

    private ResponseEntity<Map> attackWeapon(World world, String battleId, String actorCc, String targetCc,
                                             String characterItemId) {
        return attackWeapon(world.token(), battleId, actorCc, targetCc, characterItemId);
    }

    /**
     * 发一次 `WEAPON_DAMAGE`。`characterItemId = null` 表示**省略字段**（空手），
     * 与"传一个空串"是两件事（后者走"持有行查不到"）。
     */
    private ResponseEntity<Map> attackWeapon(String token, String battleId, String actorCc,
                                             String targetCc, String characterItemId) {
        return postAction(battleId, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "characterItemId", characterItemId), token);
    }

    private ResponseEntity<Map> attackSkill(World world, Duel duel, String actorCc, String targetCc,
                                            String skillId) {
        return postAction(duel.battleId(), body(
                "actionType", "SKILL_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "skillId", skillId), world.token());
    }

    private ResponseEntity<Map> leave(String token, String battleId, String participantId) {
        return post("/api/battles/" + battleId + "/participants/" + participantId + "/leave", null, token);
    }

    private Map<String, Object> detailOf(String battleId, String token) {
        return data(get("/api/battles/" + battleId, token));
    }

    private String participantIdOf(String battleId, String campaignCharacterId) {
        return jdbc.queryForObject("select participant_id from public.t_battle_participant"
                        + " where battle_id = ? and campaign_character_id = ?",
                String.class, battleId, campaignCharacterId);
    }

    private Integer expOf(String characterId) {
        return jdbc.queryForObject("select exp from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private String combatStatusOf(String campaignCharacterId) {
        return jdbc.queryForObject("select combat_status from public.t_campaign_character"
                + " where campaign_character_id = ?", String.class, campaignCharacterId);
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
