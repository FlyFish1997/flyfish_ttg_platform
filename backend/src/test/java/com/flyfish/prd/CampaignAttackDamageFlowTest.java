package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 攻击与伤害（契约 §44.3 / §59 / §75.4）：被删掉的 {@code BattleWeaponDamageFlowTest} /
 * {@code BattleFlowTest} 中**仍存在**的战役层规则。
 *
 * <p>动作只走 {@code POST /api/campaigns/{campaignId}/actions}（无战斗表、无 battleId）。
 * 命中靠属性把命中值压到 {@code 0}（恒命中）或抬到 {@code 21}（恒不中），
 * 伤害逐值手算；战役 {@code random_seed} 固定，但断言只钉"骰值落在 1..20"，不复制实现公式。
 *
 * | 用例 | 条款 |
 * |---|---|
 * | 命中文档公式逐值 | §44.3 第 2~3 步：伤害 = 武器修正 + 力量 + 精神 − 目标体质 − 目标力量 |
 * | 空手 | §44.3：characterItemId 可省，武器修正 0、item_id 留空 |
 * | 未命中 | §44.3 第 4 步：伤害/生命字段全 null、不扣血，武器与骰值仍落库 |
 * | 攻击距离 | §59：空手 = 1；武器 attack_range 读定义 |
 * | 跨图 | §60.1：目标/行动者在别的图有 ON_MAP → 40949 |
 * | 鬼魂 | §75.4 第 2 条：生命 ≤ 0 只能 END_TURN，其它行动 40916 |
 */
class CampaignAttackDamageFlowTest extends AbstractCampaignActionTest {

    @Test
    @DisplayName("武器伤害命中：7 + 力量 4 + 精神 6 − 体质 3 − 力量 2 = 12（契约 §44.3）")
    void weaponHitAppliesWeaponDamageFormula() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "持剑者");
        String targetCard = newNpc(world.token(), "挨打者");
        readyForAction(actorCard);
        readyForAction(targetCard);
        setChar(actorCard, "strength", 4);
        setChar(actorCard, "spirit", 6);
        makeAlwaysHit(actorCard, targetCard);
        setChar(targetCard, "constitution", 3);
        setChar(targetCard, "strength", 2);
        setChar(targetCard, "health_point", 20);
        String actorCc = campaignCharacter(world, actorCard);
        String targetCc = campaignCharacter(world, targetCard);
        place(actorCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 1);
        setCampaignSeed(world, 1234);
        String weaponId = newWeapon("重剑", 7, 1);
        String characterItemId = giveItem(actorCard, weaponId, 1, "RIGHT_HAND");

        Map<String, Object> action = actOk(world, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "characterItemId", characterItemId));

        assertThat(action.get("actionType")).isEqualTo("WEAPON_DAMAGE");
        assertThat(action.get("battleId")).as("无进行中战斗 → 战役层动作，battleId 为 null").isNull();
        // 命中值 = max(0, 目标(0+0+0) − 攻方(4+0+30)) = 0 → 必中
        assertThat(intOf(action, "hitValue")).as("命中值期望 0，实际 %s", action.get("hitValue")).isZero();
        assertThat(intOf(action, "isHit")).as("必中").isEqualTo(1);
        assertThat(intOf(action, "hitRoll")).as("1d20 骰值").isBetween(1, 20);
        // 7 + 4 + 6 − 3 − 2 = 12
        assertThat(intOf(action, "damageValue")).as("伤害期望 12，实际 %s", action.get("damageValue")).isEqualTo(12);
        assertThat(intOf(action, "healthBefore")).isEqualTo(20);
        assertThat(intOf(action, "healthAfter")).as("20 − 12").isEqualTo(8);
        assertThat(action.get("itemId")).as("回执 itemId 是武器定义 ID").isEqualTo(weaponId);
        assertThat(healthOf(targetCard)).as("扣血落库").isEqualTo(8);
        assertThat(jdbc.queryForObject("select item_id from public.t_campaign_action where action_id = ?",
                String.class, action.get("actionId"))).as("行动记录 item_id").isEqualTo(weaponId);
    }

    @Test
    @DisplayName("空手：不传 characterItemId → 武器修正 0、item_id 留空（契约 §44.3）")
    void emptyHandUsesZeroWeaponModifier() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "拳手");
        String targetCard = newNpc(world.token(), "沙包");
        readyForAction(actorCard);
        readyForAction(targetCard);
        setChar(actorCard, "strength", 4);
        setChar(actorCard, "spirit", 6);
        makeAlwaysHit(actorCard, targetCard);
        setChar(targetCard, "constitution", 3);
        setChar(targetCard, "strength", 2);
        String actorCc = campaignCharacter(world, actorCard);
        String targetCc = campaignCharacter(world, targetCard);
        place(actorCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 1);
        setCampaignSeed(world, 1235);

        Map<String, Object> action = actOk(world, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc));

        assertThat(intOf(action, "isHit")).isEqualTo(1);
        // 0 + 4 + 6 − 3 − 2 = 5
        assertThat(intOf(action, "damageValue")).as("空手伤害期望 5，实际 %s", action.get("damageValue")).isEqualTo(5);
        assertThat(intOf(action, "healthAfter")).isEqualTo(15);
        assertThat(action.get("itemId")).as("空手 itemId 为 null").isNull();
        assertThat(jdbc.queryForObject("select item_id from public.t_campaign_action where action_id = ?",
                String.class, action.get("actionId"))).as("空手库里也留空").isNull();
    }

    @Test
    @DisplayName("未命中：伤害/生命字段全 null、不扣血，武器与骰值仍落库（契约 §44.3 第 4 步）")
    void missLeavesDamageFieldsNull() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "手滑者");
        String targetCard = newNpc(world.token(), "灵巧者");
        readyForAction(actorCard);
        readyForAction(targetCard);
        makeNeverHit(actorCard, targetCard);
        setChar(targetCard, "health_point", 20);
        String actorCc = campaignCharacter(world, actorCard);
        String targetCc = campaignCharacter(world, targetCard);
        place(actorCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 1);
        setCampaignSeed(world, 1236);
        String weaponId = newWeapon("短剑", 7, 1);
        String characterItemId = giveItem(actorCard, weaponId, 1, "RIGHT_HAND");

        Map<String, Object> action = actOk(world, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "characterItemId", characterItemId));

        assertThat(intOf(action, "hitValue")).as("命中值 max(0, 7+7+7 − 0) = 21").isEqualTo(21);
        assertThat(intOf(action, "isHit")).as("1d20 最大 20，命中值 21 → 永远打不中").isEqualTo(0);
        assertThat(nullableIntOf(action, "damageValue")).as("未命中伤害为 null").isNull();
        assertThat(nullableIntOf(action, "healthBefore")).isNull();
        assertThat(nullableIntOf(action, "healthAfter")).isNull();
        assertThat(action.get("itemId")).as("未命中仍记下武器").isEqualTo(weaponId);
        assertThat(healthOf(targetCard)).as("未命中不扣血").isEqualTo(20);
        assertThat(jdbc.queryForObject("select damage_value from public.t_campaign_action where action_id = ?",
                Integer.class, action.get("actionId"))).as("库里伤害也留空，不是 0").isNull();
    }

    @Test
    @DisplayName("伤害下限 0：空手 6/4 打高防御固定物 33/7，公式 -30 按 0 落库且生命 337→337（2026-12-18 用户口径）")
    void weaponDamageFloorsAtZeroAgainstHighDefense() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "弱攻打方");
        String targetCard = newNpc(world.token(), "高防铁门");
        readyForAction(actorCard);
        readyForAction(targetCard);
        makeAlwaysHit(actorCard, targetCard);   // 攻方敏捷/魅力 30、守方三项 0 → 命中值 0（必中）
        setChar(actorCard, "strength", 6);
        setChar(actorCard, "spirit", 4);
        setChar(targetCard, "constitution", 33);
        setChar(targetCard, "strength", 7);
        setChar(targetCard, "health_point", 337);
        setChar(targetCard, "max_health_point", 337);
        String actorCc = campaignCharacter(world, actorCard);
        String targetCc = campaignCharacter(world, targetCard);
        place(actorCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 1);
        setCampaignSeed(world, 1234);

        Map<String, Object> action = actOk(world, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc));

        // 空手 0 + 力量 6 + 精神 4 − 体质 33 − 力量 7 = -30 → 按 0 结算
        assertThat(intOf(action, "isHit")).as("命中值 0，必中").isEqualTo(1);
        assertThat(intOf(action, "damageValue")).as("负伤害必须按 0 落库").isZero();
        assertThat(intOf(action, "healthBefore")).isEqualTo(337);
        assertThat(intOf(action, "healthAfter")).as("伤害 0，生命不变").isEqualTo(337);
        assertThat(healthOf(targetCard)).as("扣血落库 0，生命仍 337").isEqualTo(337);
        List<?> targetResults = (List<?>) action.get("targetResults");
        assertThat(targetResults).hasSize(1);
        Map<?, ?> row = (Map<?, ?>) targetResults.get(0);
        assertThat(row.get("isHit")).isEqualTo(1);
        assertThat(row.get("damageValue")).as("逐目标结果同样为 0，不得带 -30").isEqualTo(0);
        assertThat(row.get("healthBefore")).isEqualTo(337);
        assertThat(row.get("healthAfter")).isEqualTo(337);
        assertThat(actionsOf(world, "WEAPON_DAMAGE").get(0).get("damageValue"))
                .as("历史读口的 damage_value 也必须是 0").isEqualTo(0);
        assertThat(jdbc.queryForObject("select damage_value from public.t_campaign_action where action_id = ?",
                Integer.class, action.get("actionId"))).as("库里落 0，不是 -30").isZero();
    }

    @Test
    @DisplayName("攻击距离：空手 = 1，武器 attack_range 读定义（契约 §59）")
    void weaponAttackRangeComesFromDefinition() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "远攻者");
        String targetCard = newNpc(world.token(), "远程目标");
        readyForAction(actorCard);
        readyForAction(targetCard);
        setChar(actorCard, "strength", 4);
        setChar(actorCard, "spirit", 6);
        makeAlwaysHit(actorCard, targetCard);
        setChar(targetCard, "constitution", 3);
        setChar(targetCard, "strength", 2);
        String actorCc = campaignCharacter(world, actorCard);
        String targetCc = campaignCharacter(world, targetCard);
        place(actorCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 2);      // 切比雪夫距离 = 2
        setCampaignSeed(world, 1237);
        String longWeaponId = newWeapon("长弓", 7, 3);
        String characterItemId = giveItem(actorCard, longWeaponId, 1, "RIGHT_HAND");

        // 空手距离 1：距离 2 → 40949，且不落行动
        assertCode(act(world, body(
                        "actionType", "WEAPON_DAMAGE",
                        "actorCampaignCharacterId", actorCc,
                        "targetCampaignCharacterId", targetCc)),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        assertThat(actionCountOfType(world, "WEAPON_DAMAGE")).as("被拒的空手攻击不落行动").isZero();

        // 武器 attack_range = 3：同一距离 2 可以打
        Map<String, Object> action = actOk(world, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "characterItemId", characterItemId));
        assertThat(intOf(action, "isHit")).isEqualTo(1);
        assertThat(intOf(action, "damageValue")).as("7 + 4 + 6 − 3 − 2 = 12").isEqualTo(12);
        assertThat(actionCountOfType(world, "WEAPON_DAMAGE")).as("只有成功那次落行动").isEqualTo(1);
    }

    @Test
    @DisplayName("跨图：目标或行动者在别的图有位置 → 40949（契约 §60.1 规则 3）")
    void crossMapInteractionIsOutOfRange() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "本图角色");
        String targetCard = newNpc(world.token(), "他图角色");
        readyForAction(actorCard);
        readyForAction(targetCard);
        makeAlwaysHit(actorCard, targetCard);
        String actorCc = campaignCharacter(world, actorCard);
        String targetCc = campaignCharacter(world, targetCard);
        place(actorCard, world.mapId(), 0, 0);
        // 目标在另一张图上有 ON_MAP 行（没有本图位置）→ 40949
        place(targetCard, "it_other_map_" + suffix, 0, 0);
        setCampaignSeed(world, 1238);

        assertCode(act(world, body(
                        "actionType", "WEAPON_DAMAGE",
                        "actorCampaignCharacterId", actorCc,
                        "targetCampaignCharacterId", targetCc)),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);

        // 行动者也不在本图（只有别的图的位置）→ 40949
        World second = newWorld();
        startCampaign(second);
        String secondActorCard = newNpc(second.token(), "他图行动者");
        String secondTargetCard = newNpc(second.token(), "本图目标");
        readyForAction(secondActorCard);
        readyForAction(secondTargetCard);
        makeAlwaysHit(secondActorCard, secondTargetCard);
        String secondActorCc = campaignCharacter(second, secondActorCard);
        String secondTargetCc = campaignCharacter(second, secondTargetCard);
        place(secondActorCard, "it_other_map_" + suffix + "_a", 0, 0);
        place(secondTargetCard, second.mapId(), 0, 1);

        assertCode(act(second, body(
                        "actionType", "WEAPON_DAMAGE",
                        "actorCampaignCharacterId", secondActorCc,
                        "targetCampaignCharacterId", secondTargetCc)),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        assertThat(actionCountOfType(second, "WEAPON_DAMAGE")).isZero();
    }

    @Test
    @DisplayName("鬼魂（生命 ≤ 0）只能 END_TURN，其它行动 40916（契约 §75.4 第 2 条）")
    void ghostActorCanOnlyEndTurn() {
        World world = newWorld();
        startCampaign(world);
        String ghostCard = newNpc(world.token(), "鬼魂");
        String otherCard = newNpc(world.token(), "活人");
        readyForAction(ghostCard);
        readyForAction(otherCard);
        setChar(ghostCard, "health_point", 0);       // 生命 0 但状态仍 FIGHTABLE = 鬼魂态
        String ghostCc = campaignCharacter(world, ghostCard);
        String otherCc = campaignCharacter(world, otherCard);
        place(ghostCard, world.mapId(), 0, 0);
        place(otherCard, world.mapId(), 0, 1);
        setCampaignSeed(world, 1239);

        assertCode(act(world, body(
                        "actionType", "WEAPON_DAMAGE",
                        "actorCampaignCharacterId", ghostCc,
                        "targetCampaignCharacterId", otherCc)),
                HttpStatus.CONFLICT, ErrorCode.CHARACTER_NOT_FIGHTABLE);
        assertCode(act(world, body(
                        "actionType", "MOVE",
                        "actorCampaignCharacterId", ghostCc,
                        "toRowNo", 1, "toColNo", 1)),
                HttpStatus.CONFLICT, ErrorCode.CHARACTER_NOT_FIGHTABLE);
        assertThat(actionCount(world)).as("被拒的行动一条都不落库").isZero();

        Map<String, Object> endTurn = actOk(world, body(
                "actionType", "END_TURN",
                "actorCampaignCharacterId", ghostCc));
        assertThat(endTurn.get("actionType")).isEqualTo("END_TURN");
        assertThat(actionCountOfType(world, "END_TURN")).as("END_TURN 落一条行动流水").isEqualTo(1);
    }

    /** 便捷：取动作流水里第一条指定类型（本类未使用但保留给复查的读口示例）。 */
    @SuppressWarnings("unused")
    private Map<String, Object> firstActionOf(World world, String actionType) {
        List<Map<String, Object>> rows = actionsOf(world, actionType);
        assertThat(rows).as("应当有 %s 行动", actionType).isNotEmpty();
        return rows.get(0);
    }
}
