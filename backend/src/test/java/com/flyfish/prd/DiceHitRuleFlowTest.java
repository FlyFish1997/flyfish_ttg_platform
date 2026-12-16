package com.flyfish.prd;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 2026-12-15 命中判定改版（契约 §159 / 业务规则 §184）：
 * ① `hitValue = max(0, 守方力量+敏捷+魅力 − 攻方力量+敏捷+魅力)`，格子加成不进命中；
 * ② `hitRoll >= hitValue` 命中；③ 掷出 20 大成功一定命中；④ 回执带 `hitRolls`。
 *
 * <p>否证设计：大成功一条用「命中值 21 + 首骰必为 20」的种子——若没有 20 必中规则，
 * `20 < 21` 必然不中；断言命中即可证明 20 覆盖了比较。
 */
class DiceHitRuleFlowTest extends AbstractCampaignActionTest {

    @Test
    @DisplayName("命中值公式：守方三项 − 攻方三项，格子 HIT / DODGE 不参与（契约 §159.1）")
    void hitValueUsesOnlyThreeAttrsNotCellBonus() {
        World world = newWorld();
        startCampaign(world);
        String attacker = newNpc(world.token(), "公式攻方");
        String target = newNpc(world.token(), "公式守方");
        readyForAction(attacker);
        readyForAction(target);
        // 攻方三项 = 2 + 3 + 4 = 9；守方三项 = 5 + 6 + 7 = 18 → 命中值 9
        setChar(attacker, "strength", 2);
        setChar(attacker, "agility", 3);
        setChar(attacker, "charm", 4);
        setChar(target, "strength", 5);
        setChar(target, "agility", 6);
        setChar(target, "charm", 7);
        String attackerCc = campaignCharacter(world, attacker);
        String targetCc = campaignCharacter(world, target);
        place(attacker, world.mapId(), 0, 0);
        place(target, world.mapId(), 0, 1);
        setCampaignSeed(world, 1234);

        Map<String, Object> action = actOk(world, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", attackerCc,
                "targetCampaignCharacterId", targetCc));

        assertThat(intOf(action, "hitValue")).as("守方 18 − 攻方 9 = 9，实际 %s", action.get("hitValue"))
                .isEqualTo(9);
    }

    @Test
    @DisplayName("命中值下限 0：攻方三项高于守方时为 0，1d20 恒命中（契约 §159.1）")
    void hitValueFloorIsZero() {
        World world = newWorld();
        startCampaign(world);
        String attacker = newNpc(world.token(), "高属性攻方");
        String target = newNpc(world.token(), "低属性守方");
        readyForAction(attacker);
        readyForAction(target);
        makeAlwaysHit(attacker, target);      // 攻方敏捷+魅力 60，守方三项 0 → 命中值 0
        String attackerCc = campaignCharacter(world, attacker);
        String targetCc = campaignCharacter(world, target);
        place(attacker, world.mapId(), 0, 0);
        place(target, world.mapId(), 0, 1);
        setCampaignSeed(world, 1234);

        Map<String, Object> action = actOk(world, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", attackerCc,
                "targetCampaignCharacterId", targetCc));

        assertThat(intOf(action, "hitValue")).isZero();
        assertThat(intOf(action, "isHit")).as("命中值 0，任何骰值都命中").isEqualTo(1);
    }

    @Test
    @DisplayName("20 大成功：命中值 21 且首骰为 20 时仍命中（契约 §159.1；没有大成功规则则必不中）")
    void roll20AlwaysHitsEvenAboveTargetValue() {
        World world = newWorld();
        startCampaign(world);
        String attacker = newNpc(world.token(), "大成功攻方");
        String target = newNpc(world.token(), "大成功守方");
        readyForAction(attacker);
        readyForAction(target);
        makeNeverHit(attacker, target);       // 守方三项 21、攻方三项 0 → 命中值 21
        String attackerCc = campaignCharacter(world, attacker);
        String targetCc = campaignCharacter(world, target);
        place(attacker, world.mapId(), 0, 0);
        place(target, world.mapId(), 0, 1);
        // 种子 1239 的第 1 次掷骰 = 20（BattleDice.roll(1239,1) == 20）
        setCampaignSeed(world, 1239);

        Map<String, Object> action = actOk(world, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", attackerCc,
                "targetCampaignCharacterId", targetCc));

        assertThat(intOf(action, "hitValue")).isEqualTo(21);
        assertThat(intOf(action, "hitRoll")).as("首骰必须为 20").isEqualTo(20);
        assertThat(intOf(action, "isHit")).as("20 大成功，命中值 21 也命中").isEqualTo(1);
        List<?> rolls = (List<?>) action.get("hitRolls");
        assertThat(rolls).as("回执带 hitRolls").hasSize(1);
        Map<?, ?> roll = (Map<?, ?>) rolls.get(0);
        assertThat(roll.get("critical")).as("critical = true").isEqualTo(true);
    }

    @Test
    @DisplayName("未命中：命中值 21 且首骰为 13（< 21）→ 不中、不扣血、回执 critical=false（契约 §159）")
    void missLeavesHitRollsWithCriticalFalse() {
        World world = newWorld();
        startCampaign(world);
        String attacker = newNpc(world.token(), "未中攻方");
        String target = newNpc(world.token(), "未中守方");
        readyForAction(attacker);
        readyForAction(target);
        makeNeverHit(attacker, target);       // 命中值 21
        setChar(target, "health_point", 20);
        String attackerCc = campaignCharacter(world, attacker);
        String targetCc = campaignCharacter(world, target);
        place(attacker, world.mapId(), 0, 0);
        place(target, world.mapId(), 0, 1);
        // 种子 1236 的第 1 次掷骰 = 7（< 21）
        setCampaignSeed(world, 1236);

        Map<String, Object> action = actOk(world, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", attackerCc,
                "targetCampaignCharacterId", targetCc));

        assertThat(intOf(action, "hitRoll")).isEqualTo(7);
        assertThat(intOf(action, "isHit")).as("7 < 21 未命中").isZero();
        assertThat(action.get("damageValue")).as("未命中不扣血").isNull();
        assertThat(healthOf(target)).isEqualTo(20);
        List<?> rolls = (List<?>) action.get("hitRolls");
        assertThat(rolls).hasSize(1);
        Map<?, ?> roll = (Map<?, ?>) rolls.get(0);
        assertThat(roll.get("critical")).isEqualTo(false);
    }
}
