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
 * （契约 §52）端到端测试：**必然先手四路** + **`DEFENSE` 进目标减免**。
 *
 * # 每个用例保护哪一条契约
 *
 * | 用例 | 契约 |
 * |---|---|
 * | 天赋路 | §52.3：持有行 `EFFECTIVE` + 定义启用 + `first_strike = 1` → 先手第 1 组；未持有 / 行失效 / 定义停用 / `first_strike = 0` 都不算 |
 * | 技能路 | §52.3：`EQUIPPED`（主动 / 被动都算）+ 定义启用；未装配 / 定义停用不算 |
 * | 物品路 | §52.3：`HELD` + 槽位非空（已装备）+ 定义启用；散放 / 未持有 / 定义停用不算 |
 * | 增益路 | §52.3 / §52.10：本场 `remaining_rounds > 0` 且 `first_strike = 1`；到期或 `first_strike = 0` 不算 |
 * | 双方都有必然先手 | §52.1 第 2 条：**继续逐项比较**（敏捷 → 力量 → 体质 → 魅力 → 精神），不重掷、不报错 |
 * | `SKILL_DAMAGE` 读 `DEFENSE` | §52.4：目标格减免 = `DAMAGE_REDUCTION + DEFENSE`（同向相加），命中公式不动 |
 * | `WEAPON_DAMAGE` 读 `DEFENSE` | §52.4：两种伤害行动都读，且与 `DAMAGE_REDUCTION` 叠加 |
 * | 定义端点 `firstStrike` | §52.5：天赋 / 技能 / 物品请求 + 视图往返，缺省 0，非 0/1 → `40000`（校验第 68 条） |
 * | 施加增益端点 `firstStrike` | §52.5：请求 + 增益列表视图往返，非 0/1（含非整数）→ `40000` |
 *
 * # 夹具纪律（与 `BattleFlowTest` / `BattleWeaponDamageFlowTest` 相同）
 *
 * 天赋 / 技能 / 物品定义与「持有 / 装配 / 装备」行、角色数值、格子属性**直接落库**——
 * 这些是**前置状态**，不是被测行为；被断言的始终是真实接口 / 库里的结算结果。
 * 定义端点本身的字段校验另由 {@code TalentFlowTest} / {@code SkillFlowTest} /
 * {@code ItemDefinitionFlowTest} 覆盖，这里只补 `firstStrike` 这一列。
 *
 * 期望值全部由**本用例按 §3.5 / §52.4 的公式自行算**，不抄实现的输出——实现一旦偏离就会红。
 */
class BattleFirstStrikeDefenseFlowTest extends AbstractApiTest {

    // ==================== 天赋路 ====================

    /**
     * 天赋路：低敏捷者持有「必然先手」天赋 → 排第 1；四种不成立情形逐条落回逐项比较。
     *
     * 负控顺序（每次重算先手，库里数据同步改）：
     * ① 未持有；② 持有但行 `INVALID`（已禁用）；③ 定义 `DISABLED`；④ 定义启用但 `first_strike = 0`。
     */
    @Test
    void talentFirstStrikeMovesLowAgilityParticipantFirst() {
        World world = newWorld();
        Duel duel = newDuel(world, 4701);
        String slow = duel.actorCharacter();    // 敏捷 1、力量 9
        String agile = duel.targetCharacter();  // 敏捷 5
        setCharacter(slow, 1, 9, 0, 0, 1, 0, 10, 10, 0);
        setCharacter(agile, 1, 0, 0, 0, 5, 0, 10, 10, 0);

        // ① 未持有：恒走逐项比较，高敏捷者在前
        assertInitiative(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc());

        // 正控：持有 + 生效 + 定义启用 + first_strike = 1 → 低敏捷者进第 1 组
        String talentId = newTalentDefinition(1, "ENABLED");
        grantTalent(slow, talentId, "EFFECTIVE");
        assertInitiative(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc());

        // ② 持有行失效（禁用天赋）→ 不计
        setTalentHoldStatus(slow, talentId, "INVALID");
        assertInitiative(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc());

        // ③ 行恢复生效、但天赋定义停用 → 定义必须启用，不计
        setTalentHoldStatus(slow, talentId, "EFFECTIVE");
        jdbc.update("update public.t_talent set status = 'DISABLED', updated_at = ? where talent_id = ?",
                LocalDateTime.now(), talentId);
        assertInitiative(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc());

        // ④ 定义重新启用、但 first_strike = 0 → 不声明必然先手
        jdbc.update("update public.t_talent set status = 'ENABLED', first_strike = 0, updated_at = ?"
                + " where talent_id = ?", LocalDateTime.now(), talentId);
        assertInitiative(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc());

        // ⑤ 未持有（删掉持有行）→ 仍不计
        jdbc.update("delete from public.t_character_talent where character_id = ?", slow);
        assertInitiative(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc());
    }

    // ==================== 技能路 ====================

    /**
     * 技能路：**已装配** active 技能 → 第 1 组；`UNEQUIPPED`（未装配）与定义停用都不算；
     * 换成 **passive** 技能仍然算（§52.3：主动 / 被动都算）。
     */
    @Test
    void skillFirstStrikeRequiresEquippedSkillAndEnabledDefinition() {
        World world = newWorld();
        Duel duel = newDuel(world, 4702);
        String slow = duel.actorCharacter();
        String agile = duel.targetCharacter();
        setCharacter(slow, 1, 0, 0, 0, 1, 0, 10, 10, 0);
        setCharacter(agile, 1, 0, 0, 0, 5, 0, 10, 10, 0);

        // 正控：装配 active 技能（first_strike = 1）→ 低敏捷者在前
        String activeSkill = newSkillDefinition("ACTIVE", 1, "ENABLED");
        equipSkill(slow, activeSkill, "EQUIPPED");
        assertInitiative(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc());

        // 负控：未装配（行改成 UNEQUIPPED）→ 不计
        setSkillHoldStatus(slow, activeSkill, "UNEQUIPPED");
        assertInitiative(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc());

        // 负控：重新装配、但技能定义停用 → 定义必须启用，不计
        setSkillHoldStatus(slow, activeSkill, "EQUIPPED");
        jdbc.update("update public.t_skill set status = 'DISABLED', updated_at = ? where skill_id = ?",
                LocalDateTime.now(), activeSkill);
        assertInitiative(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc());

        // 正控（被动）：主动技能拆下、被动技能装配 → 仍然算必然先手
        jdbc.update("update public.t_skill set status = 'ENABLED', updated_at = ? where skill_id = ?",
                LocalDateTime.now(), activeSkill);
        setSkillHoldStatus(slow, activeSkill, "UNEQUIPPED");
        String passiveSkill = newSkillDefinition("PASSIVE", 1, "ENABLED");
        equipSkill(slow, passiveSkill, "EQUIPPED");
        assertInitiative(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc());
    }

    // ==================== 物品路 ====================

    /**
     * 物品路：`HELD` + 槽位非空（已装备）→ 第 1 组；散放（`equip_slot` 为空）/ 未持有 /
     * 定义停用都不算。
     */
    @Test
    void itemFirstStrikeRequiresHeldEquippedItemAndEnabledDefinition() {
        World world = newWorld();
        Duel duel = newDuel(world, 4703);
        String slow = duel.actorCharacter();
        String agile = duel.targetCharacter();
        setCharacter(slow, 1, 0, 0, 0, 1, 0, 10, 10, 0);
        setCharacter(agile, 1, 0, 0, 0, 5, 0, 10, 10, 0);

        String itemId = newItemDefinition("MATERIAL", null, 1, "ENABLED");
        String rowId = holdItem(slow, itemId, "LEFT_HAND", "HELD");

        // 正控：已装备 → 低敏捷者在前
        assertInitiative(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc());

        // 负控：散放（槽位为空）→ 不算
        jdbc.update("update public.t_character_item set equip_slot = null where character_item_id = ?", rowId);
        assertInitiative(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc());

        // 负控：重新装备、但物品定义停用 → 不算
        jdbc.update("update public.t_character_item set equip_slot = 'LEFT_HAND' where character_item_id = ?",
                rowId);
        jdbc.update("update public.t_item set status = 'DISABLED', updated_at = ? where item_id = ?",
                LocalDateTime.now(), itemId);
        assertInitiative(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc());

        // 负控：定义启用但未持有（行删掉）→ 不算
        jdbc.update("update public.t_item set status = 'ENABLED', updated_at = ? where item_id = ?",
                LocalDateTime.now(), itemId);
        jdbc.update("delete from public.t_character_item where character_item_id = ?", rowId);
        assertInitiative(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc());
    }

    // ==================== 增益路 ====================

    /**
     * 增益路：本场 `remaining_rounds > 0` 且 `first_strike = 1` → 第 1 组；
     * 到期（`remaining_rounds = 0`）或 `first_strike = 0` 都不算（§52.3 / §52.10）。
     *
     * 增益是**临时来源**：改库后同一次重算立即按新值判，不缓存（与有效属性同一条纪律）。
     */
    @Test
    void buffFirstStrikeOnlyCountsWhileRemainingRoundsPositive() {
        World world = newWorld();
        Duel duel = newDuel(world, 4704);
        String slow = duel.actorCharacter();
        String agile = duel.targetCharacter();
        setCharacter(slow, 1, 0, 0, 0, 1, 0, 10, 10, 0);
        setCharacter(agile, 1, 0, 0, 0, 5, 0, 10, 10, 0);
        String sourceSkill = newSkillDefinition("ACTIVE", 0, "ENABLED");

        // 无增益：高敏捷者在前
        assertInitiative(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc());

        // 正控：本场增益 first_strike = 1 且剩余回合 > 0 → 低敏捷者在前
        Map<String, Object> buff = data(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                sourceSkill, 2, 1));
        assertThat(buff.get("firstStrike")).as("增益视图要回 firstStrike（§52.5）").isEqualTo(1);
        assertThat(jdbc.queryForObject("select first_strike from public.t_battle_buff where buff_id = ?",
                Integer.class, buff.get("buffId"))).as("firstStrike 要落到增益行").isEqualTo(1);
        assertInitiative(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc());

        // 负控：到期（remaining_rounds = 0）→ 不算
        jdbc.update("update public.t_battle_buff set remaining_rounds = 0 where buff_id = ?",
                buff.get("buffId"));
        assertInitiative(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc());

        // 负控：新增益 remaining_rounds > 0 但 first_strike = 0（缺省）→ 不算
        data(applyBuff(world.token(), duel.battleId(), duel.actorCc(), sourceSkill, 2, null));
        assertInitiative(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc());

        // 正控：再来一条 first_strike = 1 且剩余回合 > 0 的增益 → 重新进第 1 组
        applyBuff(world.token(), duel.battleId(), duel.actorCc(), sourceSkill, 2, 1);
        assertInitiative(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc());
    }

    // ==================== 双方都有必然先手 ====================

    /**
     * 口径 2（§52.1 第 2 条）：**双方都必然先手 → 继续逐项比较**（敏捷优先），
     * 不重掷、不报错；两边都有「必然先手」来源只影响第 1 步分组，组内仍按五项属性排。
     *
     * 两次重算：先「乙敏捷高」→ 乙在前；再把甲敏捷调高 → 甲在前。
     * 若实现把「双方都有」当成兜底 / 报错，第一次断言就对不上。
     */
    @Test
    void bothSidesGuaranteedInitiativeContinueComparingAttributes() {
        World world = newWorld();
        Duel duel = newDuel(world, 4705);
        String actor = duel.actorCharacter();
        String target = duel.targetCharacter();
        String talentId = newTalentDefinition(1, "ENABLED");
        grantTalent(actor, talentId, "EFFECTIVE");
        String skillId = newSkillDefinition("ACTIVE", 1, "ENABLED");
        equipSkill(target, skillId, "EQUIPPED");

        // 双方都有：甲敏捷 2、乙敏捷 9 → 组内比较，乙在前
        setCharacter(actor, 1, 9, 0, 0, 2, 0, 10, 10, 0);
        setCharacter(target, 1, 0, 0, 0, 9, 0, 10, 10, 0);
        assertInitiative(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc());

        // 双方都有：甲敏捷反超 → 甲在前（继续逐项比较的另一端）
        setCharacter(actor, 1, 0, 0, 0, 20, 0, 10, 10, 0);
        setCharacter(target, 1, 9, 0, 0, 1, 0, 10, 10, 0);
        assertInitiative(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc());
    }

    // ==================== DEFENSE：技能伤害 ====================

    /**
     * §52.4：`SKILL_DAMAGE` 的目标减免 = `DAMAGE_REDUCTION + DEFENSE`（同向相加、同一格两值都非 0）。
     *
     * 命中值 = 10 + 敏捷 11 + 力量 4 + 魅力 0 − 目标敏捷 0 + HIT 0 − DODGE 0 = 25 ≥ 骰面上限 → 必中。
     * 伤害 = 技能基础 0 + 天赋 0 + 武器 0 + 力量 4 + 精神 6 − 目标体质 2 − 目标魅力 1
     * （− 目标减伤 0）+ 出手格 DAMAGE 1 − 目标格 (DAMAGE_REDUCTION 2 + DEFENSE 3) = **3**。
     * 若不读 `DEFENSE` 会得到 6，若不读 `DAMAGE_REDUCTION` 会得到 5——这条能区分三种实现。
     */
    @Test
    void skillDamageSubtractsDamageReductionPlusDefense() {
        World world = newWorld();
        Duel duel = newDuel(world, 4706);
        String actor = duel.actorCharacter();
        String target = duel.targetCharacter();
        String skillId = newSkillDefinition("ACTIVE", 0, "ENABLED");
        equipSkill(actor, skillId, "EQUIPPED");

        setCharacter(actor, 1, 4, 0, 6, 11, 0, 10, 10, 0);     // 力量 4 / 精神 6 / 敏捷 11
        setCharacter(target, 1, 0, 2, 0, 0, 1, 20, 10, 0);     // 体质 2 / 魅力 1，生命 20
        place(actor, world.mapId(), 1, 0);
        place(target, world.mapId(), 1, 1);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 1, 0), "DAMAGE", 1);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 1, 1), "DAMAGE_REDUCTION", 2);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 1, 1), "DEFENSE", 3);

        Map<String, Object> action = data(attackSkill(world.token(), duel.battleId(),
                duel.actorCc(), duel.targetCc(), skillId));

        assertThat(action.get("isHit")).as("命中值 25 ≥ 骰面上限，必中").isEqualTo(1);
        // 4 + 6 − 2 − 1 + 1 − (2 + 3) = 3
        assertThat(action.get("damageValue")).as("目标减免 = DAMAGE_REDUCTION + DEFENSE").isEqualTo(3);
        assertThat(action.get("healthBefore")).isEqualTo(20);
        assertThat(action.get("healthAfter")).isEqualTo(17);
        assertThat(jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, target)).as("扣血要落库").isEqualTo(17);
    }

    /**
     * 契约 §107：`T_SKILL.damage_value` 作为「技能自身基础伤害」加入公式。
     * 同一组必中夹具下，基础伤害 7 → 伤害 3 + 7 = 10。
     */
    @Test
    void skillDamageAddsDefinitionDamageValue() {
        World world = newWorld();
        Duel duel = newDuel(world, 4708);
        String actor = duel.actorCharacter();
        String target = duel.targetCharacter();
        String skillId = newSkillDefinition("ACTIVE", 0, "ENABLED");
        jdbc.update("update public.t_skill set damage_value = 7 where skill_id = ?", skillId);
        equipSkill(actor, skillId, "EQUIPPED");

        setCharacter(actor, 1, 4, 0, 6, 11, 0, 10, 10, 0);
        setCharacter(target, 1, 0, 2, 0, 0, 1, 20, 10, 0);
        place(actor, world.mapId(), 1, 0);
        place(target, world.mapId(), 1, 1);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 1, 0), "DAMAGE", 1);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 1, 1), "DAMAGE_REDUCTION", 2);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 1, 1), "DEFENSE", 3);

        Map<String, Object> action = data(attackSkill(world.token(), duel.battleId(),
                duel.actorCc(), duel.targetCc(), skillId));
        assertThat(action.get("isHit")).as("必中").isEqualTo(1);
        // 7 + 4 + 6 − 2 − 1 + 1 − (2 + 3) = 10
        assertThat(action.get("damageValue")).as("技能基础伤害 7 已加入公式").isEqualTo(10);
        assertThat(action.get("healthAfter")).isEqualTo(10);
    }

    // ==================== DEFENSE：武器伤害 ====================

    /**
     * §52.4：`WEAPON_DAMAGE` 的目标减免同样 = `DAMAGE_REDUCTION + DEFENSE`。
     *
     * 命中值 = 10 + 敏捷 11 + 力量 4 + 魅力 0 − 目标敏捷 0 + HIT 0 − DODGE 0 = 25 → 必中。
     * 伤害 = 天赋 0 + 武器 4 + 力量 4 + 精神 6 − 目标体质 3 − 目标力量 2（− 目标减伤 0）
     * + 出手格 DAMAGE 1 − 目标格 (DAMAGE_REDUCTION 2 + DEFENSE 3) = **5**。
     * 目标魅力故意设 5（≠ 目标力量 2）：若误用技能公式的「目标魅力」会变成 2。
     */
    @Test
    void weaponDamageSubtractsDamageReductionPlusDefense() {
        World world = newWorld();
        Duel duel = newDuel(world, 4707);
        String actor = duel.actorCharacter();
        String target = duel.targetCharacter();
        String weaponId = newItemDefinition("WEAPON", 4, 0, "ENABLED");
        String characterItemId = holdItem(actor, weaponId, "RIGHT_HAND", "HELD");

        setCharacter(actor, 1, 4, 0, 6, 11, 0, 10, 10, 0);     // 力量 4 / 精神 6 / 敏捷 11
        setCharacter(target, 1, 2, 3, 0, 0, 5, 20, 10, 0);     // 力量 2 / 体质 3 / 魅力 5
        place(actor, world.mapId(), 1, 0);
        place(target, world.mapId(), 1, 1);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 1, 0), "DAMAGE", 1);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 1, 1), "DAMAGE_REDUCTION", 2);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 1, 1), "DEFENSE", 3);

        Map<String, Object> action = data(attackWeapon(world.token(), duel.battleId(),
                duel.actorCc(), duel.targetCc(), characterItemId));

        assertThat(action.get("actionType")).isEqualTo("WEAPON_DAMAGE");
        assertThat(action.get("isHit")).as("命中值 25 ≥ 骰面上限，必中").isEqualTo(1);
        // 4 + 4 + 6 − 3 − 2 + 1 − (2 + 3) = 5（若误用目标魅力 5 会是 2）
        assertThat(action.get("damageValue")).as("目标减免 = DAMAGE_REDUCTION + DEFENSE").isEqualTo(5);
        assertThat(action.get("healthBefore")).isEqualTo(20);
        assertThat(action.get("healthAfter")).isEqualTo(15);
        assertThat(action.get("itemId")).as("武器伤害仍记录武器定义 ID").isEqualTo(weaponId);
    }

    // ==================== 定义端点：firstStrike 往返 + 0/1 校验 ====================

    /**
     * §52.5 + 校验第 68 条：天赋 / 技能 / 物品定义的 `firstStrike` **可选、缺省 0、只收 0/1**。
     *
     * 三个定义各验：建时传 1 → 视图与库都是 1；PUT 不传 → 回到 0（整体替换语义）；
     * 传 2 / −1 → `400/40000`。
     */
    @Test
    void definitionEndpointsRoundTripFirstStrikeAndValidateRange() {
        String admin = adminToken();

        // 天赋
        Map<String, Object> talent = data(post("/api/talents", body(
                "talentName", "先手天赋_" + suffix, "talentType", "GENERAL", "talentLevel", 1,
                "firstStrike", 1), admin));
        assertThat(talent.get("firstStrike")).as("天赋视图回 firstStrike").isEqualTo(1);
        String talentId = talent.get("talentId").toString();
        assertThat(storedFirstStrike("T_TALENT", "talent_id", talentId)).isEqualTo(1);
        Map<String, Object> talentUpdated = data(put("/api/talents/" + talentId, body(
                "talentName", "先手天赋_" + suffix, "talentType", "GENERAL", "talentLevel", 1), admin));
        assertThat(talentUpdated.get("firstStrike")).as("PUT 不传 = 回到 0（整体替换）").isEqualTo(0);
        assertThat(storedFirstStrike("T_TALENT", "talent_id", talentId)).isEqualTo(0);
        assertParamInvalid(post("/api/talents", body(
                "talentName", "越界天赋_" + suffix, "talentType", "GENERAL", "talentLevel", 1,
                "firstStrike", 2), admin));
        assertParamInvalid(post("/api/talents", body(
                "talentName", "负数天赋_" + suffix, "talentType", "GENERAL", "talentLevel", 1,
                "firstStrike", -1), admin));

        // 技能
        Map<String, Object> skill = data(post("/api/skills", body(
                "skillName", "先手技能_" + suffix, "skillType", "ACTIVE", "skillLevel", 1,
                "costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 1)),
                "firstStrike", 1), admin));
        assertThat(skill.get("firstStrike")).as("技能视图回 firstStrike").isEqualTo(1);
        String skillId = skill.get("skillId").toString();
        assertThat(storedFirstStrike("T_SKILL", "skill_id", skillId)).isEqualTo(1);
        Map<String, Object> skillUpdated = data(put("/api/skills/" + skillId, body(
                "skillName", "先手技能_" + suffix, "skillType", "ACTIVE", "skillLevel", 1,
                "costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 1))), admin));
        assertThat(skillUpdated.get("firstStrike")).as("PUT 不传 = 回到 0").isEqualTo(0);
        assertThat(storedFirstStrike("T_SKILL", "skill_id", skillId)).isEqualTo(0);
        assertParamInvalid(post("/api/skills", body(
                "skillName", "越界技能_" + suffix, "skillType", "ACTIVE", "skillLevel", 1,
                "firstStrike", 2), admin));
        assertParamInvalid(post("/api/skills", body(
                "skillName", "负数技能_" + suffix, "skillType", "ACTIVE", "skillLevel", 1,
                "firstStrike", -1), admin));

        // 物品
        Map<String, Object> item = data(post("/api/items", body(
                "itemName", "先手指环_" + suffix, "itemType", "MATERIAL", "volume", 1,
                "firstStrike", 1), admin));
        assertThat(item.get("firstStrike")).as("物品视图回 firstStrike").isEqualTo(1);
        String itemId = item.get("itemId").toString();
        assertThat(storedFirstStrike("T_ITEM", "item_id", itemId)).isEqualTo(1);
        Map<String, Object> itemUpdated = data(put("/api/items/" + itemId, body(
                "itemName", "先手指环_" + suffix, "itemType", "MATERIAL", "volume", 1), admin));
        assertThat(itemUpdated.get("firstStrike")).as("PUT 不传 = 回到 0").isEqualTo(0);
        assertThat(storedFirstStrike("T_ITEM", "item_id", itemId)).isEqualTo(0);
        assertParamInvalid(post("/api/items", body(
                "itemName", "越界指环_" + suffix, "itemType", "MATERIAL", "volume", 1,
                "firstStrike", 2), admin));
        assertParamInvalid(post("/api/items", body(
                "itemName", "负数指环_" + suffix, "itemType", "MATERIAL", "volume", 1,
                "firstStrike", -1), admin));
    }

    // ==================== 施加增益端点：firstStrike 往返 + 0/1 校验 ====================

    /**
     * §52.5 + 校验第 68 条：`POST /api/battles/{battleId}/buffs` 的 `firstStrike` 可选、缺省 0；
     * 增益列表视图回 `firstStrike`；2 / −1 / 非整数 → `400/40000`。
     */
    @Test
    void applyBuffEndpointRoundTripsFirstStrikeAndValidatesRange() {
        World world = newWorld();
        Duel duel = newDuel(world, 4708);
        String sourceSkill = newSkillDefinition("ACTIVE", 0, "ENABLED");

        Map<String, Object> buff = data(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                sourceSkill, 2, 1));
        assertThat(buff.get("firstStrike")).as("施加增益响应回 firstStrike").isEqualTo(1);
        assertThat(jdbc.queryForObject("select first_strike from public.t_battle_buff where buff_id = ?",
                Integer.class, buff.get("buffId"))).isEqualTo(1);

        // 增益列表同样回 firstStrike（NULL → 0 归一）
        List<Map<String, Object>> buffs = dataList(get("/api/battles/" + duel.battleId() + "/buffs",
                world.token()));
        assertThat(buffs).anySatisfy(row -> {
            assertThat(row.get("buffId")).isEqualTo(buff.get("buffId"));
            assertThat(row.get("firstStrike")).isEqualTo(1);
        });
        Map<String, Object> defaultBuff = data(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                sourceSkill, 2, null));
        assertThat(defaultBuff.get("firstStrike")).as("缺省 firstStrike 按 0 读").isEqualTo(0);

        // 非 0/1（含非整数）→ 40000
        assertParamInvalid(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                sourceSkill, 2, 2));
        assertParamInvalid(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                sourceSkill, 2, -1));
        assertParamInvalid(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                sourceSkill, 2, "abc"));
        assertThat(jdbc.queryForObject("select count(*) from public.t_battle_buff where battle_id = ?"
                        + " and first_strike not in (0, 1)",
                Integer.class, duel.battleId())).as("非法请求不得落库").isZero();
    }

    // ==================== 夹具 ====================

    /** 一套「店家 + 已发布且已上架的剧本 + 战役 + 3×3 地图」。 */
    private record World(String token, String campaignId, String mapId) {
    }

    /** 一场最小战斗：两名 NPC 参战者（甲 = actor / 乙 = target）。 */
    private record Duel(String battleId, String actorCc, String targetCc,
                        String actorCharacter, String targetCharacter) {
    }

    private World newWorld() {
        String token = createShopAndLogin("it_b47_fs_shop_" + suffix);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "先手剧本_" + UUID.randomUUID(), "scenarioSummary", "自动化测试"), token))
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
                body("campaignName", "先手团_" + UUID.randomUUID(), "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "先手地图_" + UUID.randomUUID(),
                "rowCount", 3, "colCount", 3, "mapType", "OUTDOOR"), token))
                .get("mapId").toString();
        return new World(token, campaignId, mapId);
    }

    private Duel newDuel(World world, int seed) {
        String actorCharacter = newNpcCard(world.token(), "战斗者甲");
        String targetCharacter = newNpcCard(world.token(), "战斗者乙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter);
        String battleId = startBattle(world.token(), world.campaignId(), world.mapId(), seed);
        addParticipant(world.token(), battleId, actorCc);
        addParticipant(world.token(), battleId, targetCc);
        return new Duel(battleId, actorCc, targetCc, actorCharacter, targetCharacter);
    }

    private String newNpcCard(String token, String name) {
        return data(post("/api/npc-characters",
                body("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    private String campaignCharacter(String campaignId, String characterId) {
        String id = newId("cc");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " created_at, updated_at) values (?, ?, ?, 'ACTIVE', ?, ?, ?)",
                id, campaignId, characterId, CombatStatuses.FIGHTABLE, now, now);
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
                        + " values (?, ?, ?, ?, ?, 'ON_MAP', ?, ?)",
                newId("p"), characterId, mapId, rowNo, colNo,
                LocalDateTime.now(), LocalDateTime.now());
    }

    private String cellId(String mapId, int rowNo, int colNo) {
        return jdbc.queryForObject("select map_cell_id from public.t_map_cell"
                + " where map_id = ? and row_no = ? and col_no = ?", String.class, mapId, rowNo, colNo);
    }

    /** 格子加成（`T_ATTR_VALUE`；同一格同一列只有一行，靠 `(owner_type, owner_id, attr_code)` 唯一索引）。 */
    private void setCellAttr(String ownerType, String ownerId, String attrCode, int value) {
        jdbc.update("insert into public.t_attr_value"
                        + " (attr_value_id, owner_type, owner_id, attr_code, num_value, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, 'ENABLED', ?, ?)",
                newId("av"), ownerType, ownerId, attrCode, value,
                LocalDateTime.now(), LocalDateTime.now());
    }

    // ---------- 定义 / 持有行（直接落库造前置状态） ----------

    private String newTalentDefinition(int firstStrike, String status) {
        String talentId = newId("tal");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_talent"
                        + " (talent_id, talent_name, talent_type, talent_level, first_strike, status,"
                        + " created_at, updated_at) values (?, ?, 'GENERAL', 1, ?, ?, ?, ?)",
                talentId, "先手天赋_" + suffix, firstStrike, status, now, now);
        return talentId;
    }

    private void grantTalent(String characterId, String talentId, String holdStatus) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_talent"
                        + " (character_talent_id, character_id, talent_id, source_type, status,"
                        + " created_at, updated_at) values (?, ?, ?, 'MANUAL', ?, ?, ?)",
                newId("ct"), characterId, talentId, holdStatus, now, now);
    }

    private void setTalentHoldStatus(String characterId, String talentId, String holdStatus) {
        jdbc.update("update public.t_character_talent set status = ? where character_id = ? and talent_id = ?",
                holdStatus, characterId, talentId);
    }

    private String newSkillDefinition(String skillType, int firstStrike, String status) {
        String skillId = newId("s");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill"
                        + " (skill_id, skill_name, skill_type, first_strike, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)",
                skillId, "先手技能_" + suffix, skillType, firstStrike, status, now, now);
        return skillId;
    }

    private void equipSkill(String characterId, String skillId, String holdStatus) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_skill"
                        + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                newId("cs"), characterId, skillId, holdStatus, now, now);
    }

    private void setSkillHoldStatus(String characterId, String skillId, String holdStatus) {
        jdbc.update("update public.t_character_skill set status = ? where character_id = ? and skill_id = ?",
                holdStatus, characterId, skillId);
    }

    private String newItemDefinition(String itemType, Integer weaponDamage, int firstStrike, String status) {
        String itemId = newId("it");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_item"
                        + " (item_id, item_name, item_type, volume, weapon_damage, first_strike, status,"
                        + " created_at, updated_at) values (?, ?, ?, 1, ?, ?, ?, ?, ?)",
                itemId, "先手物品_" + suffix, itemType, weaponDamage, firstStrike, status, now, now);
        return itemId;
    }

    /** 角色持有行；`equipSlot = null` = 散放（未装备）。 */
    private String holdItem(String characterId, String itemId, String equipSlot, String status) {
        String id = newId("ci");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_item"
                        + " (character_item_id, character_id, item_id, equip_slot, quantity, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, 1, ?, ?, ?)",
                id, characterId, itemId, equipSlot, status, now, now);
        return id;
    }

    // ---------- 请求 ----------

    private String startBattle(String token, String campaignId, String mapId, int seed) {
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

    /** 重算先手并断言顺序（按 `initiativeOrder` 1..n）与 `campaignCharacterId` 列表。 */
    private void assertInitiative(String token, String battleId, String... expectedCampaignCharacterIds) {
        ResponseEntity<Map> resp = post("/api/battles/" + battleId + "/initiative", null, token);
        assertThat(resp.getStatusCode()).as("结算先手应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> rows = dataList(resp);
        assertThat(rows.stream().map(row -> row.get("campaignCharacterId").toString()).toList())
                .as("先手顺序").containsExactly(expectedCampaignCharacterIds);
        for (int i = 0; i < rows.size(); i++) {
            assertThat(((Number) rows.get(i).get("initiativeOrder")).intValue())
                    .as("第 %d 位的 initiativeOrder", i + 1).isEqualTo(i + 1);
        }
    }

    private ResponseEntity<Map> attackSkill(String token, String battleId, String actorCc,
                                            String targetCc, String skillId) {
        return postAction(battleId, body(
                "actionType", "SKILL_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "skillId", skillId), token);
    }

    private ResponseEntity<Map> attackWeapon(String token, String battleId, String actorCc,
                                             String targetCc, String characterItemId) {
        return postAction(battleId, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "characterItemId", characterItemId), token);
    }

    /** 施加一条增益：`firstStrike = null` 表示**省略字段**（走缺省 0）。 */
    private ResponseEntity<Map> applyBuff(String token, String battleId, String targetCc,
                                          String sourceSkillId, Object remainingRounds, Object firstStrike) {
        return post("/api/battles/" + battleId + "/buffs", body(
                "targetCampaignCharacterId", targetCc,
                "attrCode", "STRENGTH",
                "modifierValue", 1,
                "sourceType", "SKILL",
                "sourceId", sourceSkillId,
                "remainingRounds", remainingRounds,
                "firstStrike", firstStrike), token);
    }

    private int storedFirstStrike(String table, String idColumn, String id) {
        return jdbc.queryForObject("select first_strike from public." + table.toLowerCase()
                + " where " + idColumn + " = ?", Integer.class, id);
    }

    private String adminToken() {
        return createUserAndLogin("it_b47_fs_admin_" + suffix, Roles.ADMIN);
    }

    private void assertParamInvalid(ResponseEntity<Map> resp) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody())
                .isEqualTo(ErrorCode.PARAM_INVALID.code());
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
