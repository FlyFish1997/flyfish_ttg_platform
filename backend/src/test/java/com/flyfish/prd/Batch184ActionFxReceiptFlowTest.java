package com.flyfish.prd;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * D184 / 契约 §162：即时回执的**逐目标结果** `targetResults[]`。
 *
 * <p>保护的口径：
 * ① 范围技能每个作用目标各一条（伤害 / 生命前后 / 命中 / 是否大成功），不再只有排序第一条；
 * ② 武器伤害单目标也带一条（命中带伤害与生命；未命中三项为 null）；
 * ③ 范围治疗物品逐目标带 `healthBefore` / `healthAfter` / `healValue`（= 治疗后 − 治疗前，≥ 0）；
 * ④ 纯增益施放只给目标 ID（其余 null）；带伤害的施放与技能伤害同形；
 * ⑤ 历史读口（GET /actions）与不适用行动（SAY）一律 null——逐目标结果只属于即时回执。
 */
class Batch184ActionFxReceiptFlowTest extends AbstractCampaignActionTest {

    @Test
    @DisplayName("范围 SKILL_DAMAGE：即时回执 targetResults 逐目标给出伤害 / 生命 / 命中，历史读口为 null")
    void areaSkillDamageReceiptCarriesEveryTargetResult() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "回执范围施法者");
        String firstCard = newNpc(world.token(), "回执目标甲");
        String secondCard = newNpc(world.token(), "回执目标乙");
        for (String card : List.of(actorCard, firstCard, secondCard)) {
            readyForAction(card);
            setChar(card, "health_point", 30);
        }
        setChar(actorCard, "strength", 2);
        setChar(actorCard, "spirit", 3);
        makeAlwaysHit(actorCard, firstCard);
        setChar(secondCard, "agility", 0);
        String actorCc = campaignCharacter(world, actorCard);
        String firstCc = campaignCharacter(world, firstCard);
        String secondCc = campaignCharacter(world, secondCard);
        place(actorCard, world.mapId(), 2, 2);
        place(firstCard, world.mapId(), 0, 1);
        place(secondCard, world.mapId(), 1, 1);
        String skillId = newSkill("回执范围火球", 3, 1, 10, 0, 0, "AREA", "ACTIVE");
        equipSkill(actorCard, skillId);
        setCampaignSeed(world, 1234);

        Map<String, Object> action = actOk(world, body(
                "actionType", "SKILL_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "skillId", skillId,
                "releaseRowNo", 0, "releaseColNo", 1));

        List<?> rolls = (List<?>) action.get("hitRolls");
        assertThat(rolls).as("即时回执 hitRolls 仍为全部目标").hasSize(2);
        List<?> results = (List<?>) action.get("targetResults");
        assertThat(results).as("即时回执 targetResults 必须逐目标给出（2 个）").isNotNull().hasSize(2);
        List<String> ids = results.stream().map(r -> String.valueOf(((Map<?, ?>) r).get("targetCampaignCharacterId"))).toList();
        assertThat(ids).containsExactlyInAnyOrder(firstCc, secondCc);
        for (Object raw : results) {
            Map<?, ?> row = (Map<?, ?>) raw;
            assertThat(row.get("targetCampaignCharacterId")).as("范围外施放者不得混入").isIn(firstCc, secondCc);
            assertThat(row.get("isHit")).as("每个目标独立掷命中且必中").isEqualTo(1);
            assertThat(row.get("hitValue")).isInstanceOf(Number.class);
            assertThat(row.get("hitRoll")).isInstanceOf(Number.class);
            assertThat(row.get("critical")).isInstanceOf(Boolean.class);
            assertThat(row.get("damageValue")).as("分摊 ceil(15 / 2) = 8").isEqualTo(8);
            assertThat(row.get("healthBefore")).isEqualTo(30);
            assertThat(row.get("healthAfter")).isEqualTo(22);
            assertThat(row.get("healValue")).as("伤害行动不带治疗量").isNull();
        }
        // 排序第一条仍是顶层字段（向后兼容）
        assertThat(intOf(action, "damageValue")).isEqualTo(8);
        // 历史读口：逐目标结果只属于即时回执
        List<Map<String, Object>> history = actionsOf(world, "SKILL_DAMAGE");
        assertThat(history).hasSize(2);
        for (Map<String, Object> row : history) {
            assertThat(row.get("targetResults")).as("历史读口 targetResults 必须为 null").isNull();
        }
    }

    @Test
    @DisplayName("WEAPON_DAMAGE：命中带伤害与生命变化；未命中的伤害 / 生命三项为 null")
    void weaponDamageReceiptCarriesSingleTargetResult() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "回执武器攻方");
        String targetCard = newNpc(world.token(), "回执武器守方");
        readyForAction(actorCard);
        readyForAction(targetCard);
        makeAlwaysHit(actorCard, targetCard);
        setChar(actorCard, "strength", 2);
        setChar(actorCard, "spirit", 3);
        String actorCc = campaignCharacter(world, actorCard);
        String targetCc = campaignCharacter(world, targetCard);
        place(actorCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 1);
        setCampaignSeed(world, 1234);

        Map<String, Object> hit = actOk(world, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc));
        List<?> hitResults = (List<?>) hit.get("targetResults");
        assertThat(hitResults).as("武器伤害也带单元素 targetResults").isNotNull().hasSize(1);
        Map<?, ?> hitRow = (Map<?, ?>) hitResults.get(0);
        assertThat(hitRow.get("targetCampaignCharacterId")).isEqualTo(targetCc);
        assertThat(hitRow.get("isHit")).isEqualTo(1);
        assertThat(hitRow.get("damageValue")).as("空手 0 + 力量 2 + 精神 3 − 体质 0 − 力量 0 = 5").isEqualTo(5);
        assertThat(hitRow.get("healthBefore")).isEqualTo(20);
        assertThat(hitRow.get("healthAfter")).isEqualTo(15);
        assertThat(hitRow.get("healValue")).isNull();
        assertThat(hitRow.get("hitValue")).isEqualTo(hit.get("hitValue"));
        assertThat(hitRow.get("hitRoll")).isEqualTo(hit.get("hitRoll"));

        // 第二个战役：未命中
        World missWorld = newWorld();
        startCampaign(missWorld);
        String missActor = newNpc(missWorld.token(), "回执未中攻方");
        String missTarget = newNpc(missWorld.token(), "回执未中守方");
        readyForAction(missActor);
        readyForAction(missTarget);
        makeNeverHit(missActor, missTarget);
        setChar(missTarget, "health_point", 20);
        String missActorCc = campaignCharacter(missWorld, missActor);
        String missTargetCc = campaignCharacter(missWorld, missTarget);
        place(missActor, missWorld.mapId(), 0, 0);
        place(missTarget, missWorld.mapId(), 0, 1);
        setCampaignSeed(missWorld, 1236);   // 首骰 = 7 < 21

        Map<String, Object> miss = actOk(missWorld, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", missActorCc,
                "targetCampaignCharacterId", missTargetCc));
        List<?> missResults = (List<?>) miss.get("targetResults");
        assertThat(missResults).hasSize(1);
        Map<?, ?> missRow = (Map<?, ?>) missResults.get(0);
        assertThat(missRow.get("isHit")).isEqualTo(0);
        assertThat(missRow.get("critical")).isEqualTo(false);
        assertThat(missRow.get("damageValue")).as("未命中不带伤害").isNull();
        assertThat(missRow.get("healthBefore")).isNull();
        assertThat(missRow.get("healthAfter")).isNull();
        assertThat(missRow.get("healValue")).isNull();
        assertThat(actionsOf(missWorld, "WEAPON_DAMAGE").get(0).get("targetResults")).isNull();
    }

    @Test
    @DisplayName("ITEM_USE 范围治疗：逐目标 healValue = 治疗后 − 治疗前（≥ 0），不掷命中")
    void itemUseReceiptCarriesPerTargetHeal() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "回执用药者");
        String firstCard = newNpc(world.token(), "回执伤者甲");
        String secondCard = newNpc(world.token(), "回执伤者乙");
        for (String card : List.of(actorCard, firstCard, secondCard)) {
            readyForAction(card);
        }
        setChar(actorCard, "health_point", 20);
        setChar(firstCard, "health_point", 10);
        setChar(secondCard, "health_point", 15);
        String actorCc = campaignCharacter(world, actorCard);
        String firstCc = campaignCharacter(world, firstCard);
        String secondCc = campaignCharacter(world, secondCard);
        place(actorCard, world.mapId(), 1, 1);
        place(firstCard, world.mapId(), 0, 0);
        place(secondCard, world.mapId(), 0, 2);
        // 治疗 8、使用距离 1、作用距离 1：以 (1,1) 为释放点覆盖 3×3 → 三个目标都在作用集合
        String itemId = newItem("回执治疗药", "CONSUMABLE", 8, null, null, 1, 1, 1, 0);
        String characterItemId = giveItem(actorCard, itemId, 1);

        Map<String, Object> action = actOk(world, body(
                "actionType", "ITEM_USE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", firstCc,
                "characterItemId", characterItemId,
                "releaseRowNo", 1, "releaseColNo", 1));

        List<?> results = (List<?>) action.get("targetResults");
        assertThat(results).as("范围治疗逐目标给出结果").isNotNull().hasSize(3);
        Map<String, Integer> beforeByTarget = Map.of(firstCc, 10, secondCc, 15, actorCc, 20);
        for (Object raw : results) {
            Map<?, ?> row = (Map<?, ?>) raw;
            String id = String.valueOf(row.get("targetCampaignCharacterId"));
            assertThat(beforeByTarget).containsKey(id);
            int before = beforeByTarget.get(id);
            assertThat(row.get("healthBefore")).isEqualTo(before);
            assertThat(row.get("healthAfter")).as("治疗 8 且未超上限").isEqualTo(before + 8);
            assertThat(row.get("healValue")).as("healValue = healthAfter − healthBefore").isEqualTo(8);
            assertThat(row.get("isHit")).as("治疗不掷命中").isNull();
            assertThat(row.get("damageValue")).isNull();
            assertThat(row.get("hitRoll")).isNull();
        }
        assertThat(healthOf(firstCard)).isEqualTo(18);
        assertThat(healthOf(secondCard)).isEqualTo(23);
        assertThat(healthOf(actorCard)).isEqualTo(28);
        List<Map<String, Object>> history = actionsOf(world, "ITEM_USE");
        assertThat(history).hasSize(3);
        for (Map<String, Object> row : history) {
            assertThat(row.get("targetResults")).as("历史读口 targetResults 必须为 null").isNull();
        }
    }

    @Test
    @DisplayName("SKILL_CAST：纯增益只给目标 ID；带伤害的施放逐目标给命中 / 伤害 / 生命")
    void skillCastReceiptCoversBuffAndDamage() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "回执增益施放者");
        String targetCard = newNpc(world.token(), "回执增益目标");
        readyForAction(actorCard);
        readyForAction(targetCard);
        String actorCc = campaignCharacter(world, actorCard);
        String targetCc = campaignCharacter(world, targetCard);
        place(actorCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 1);
        String buffSkill = newSkill("回执鼓舞", 1, 0, 0, 2, 0, "SINGLE", "ACTIVE");
        skillEffect(buffSkill, "STRENGTH", 2);
        equipSkill(actorCard, buffSkill);

        Map<String, Object> buffAction = actOk(world, body(
                "actionType", "SKILL_CAST",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "skillId", buffSkill));
        List<?> buffResults = (List<?>) buffAction.get("targetResults");
        assertThat(buffResults).as("纯增益施放也带逐目标结果（目标 ID）").isNotNull().hasSize(1);
        Map<?, ?> buffRow = (Map<?, ?>) buffResults.get(0);
        assertThat(buffRow.get("targetCampaignCharacterId")).isEqualTo(targetCc);
        assertThat(buffRow.get("isHit")).isNull();
        assertThat(buffRow.get("damageValue")).isNull();
        assertThat(buffRow.get("healValue")).isNull();
        assertThat(buffRow.get("healthBefore")).isNull();
        assertThat(buffRow.get("healthAfter")).isNull();

        World dmgWorld = newWorld();
        startCampaign(dmgWorld);
        String caster = newNpc(dmgWorld.token(), "回执伤害施法者");
        String victim = newNpc(dmgWorld.token(), "回执伤害目标");
        readyForAction(caster);
        readyForAction(victim);
        makeAlwaysHit(caster, victim);
        setChar(caster, "strength", 2);
        setChar(caster, "spirit", 3);
        setChar(victim, "health_point", 30);
        String casterCc = campaignCharacter(dmgWorld, caster);
        String victimCc = campaignCharacter(dmgWorld, victim);
        place(caster, dmgWorld.mapId(), 0, 0);
        place(victim, dmgWorld.mapId(), 0, 1);
        String dmgSkill = newSkill("回执伤害施放", 3, 0, 10, 0, 0, "SINGLE", "ACTIVE");
        equipSkill(caster, dmgSkill);
        setCampaignSeed(dmgWorld, 1234);

        Map<String, Object> dmgAction = actOk(dmgWorld, body(
                "actionType", "SKILL_CAST",
                "actorCampaignCharacterId", casterCc,
                "targetCampaignCharacterId", victimCc,
                "skillId", dmgSkill));
        List<?> dmgResults = (List<?>) dmgAction.get("targetResults");
        assertThat(dmgResults).isNotNull().hasSize(1);
        Map<?, ?> dmgRow = (Map<?, ?>) dmgResults.get(0);
        assertThat(dmgRow.get("targetCampaignCharacterId")).isEqualTo(victimCc);
        assertThat(dmgRow.get("isHit")).isEqualTo(1);
        assertThat(dmgRow.get("damageValue")).as("10 + 力量 2 + 精神 3 = 15").isEqualTo(15);
        assertThat(dmgRow.get("healthBefore")).isEqualTo(30);
        assertThat(dmgRow.get("healthAfter")).isEqualTo(15);
        assertThat(dmgRow.get("healValue")).isNull();
        for (Map<String, Object> row : actionsOf(dmgWorld, "SKILL_CAST")) {
            assertThat(row.get("targetResults")).as("历史读口 targetResults 必须为 null").isNull();
        }
    }

    @Test
    @DisplayName("不适用行动（SAY / EXPLORE）：即时回执 targetResults 为 null")
    void nonEffectActionsHaveNullTargetResults() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "回执说话者");
        readyForAction(actorCard);
        String actorCc = campaignCharacter(world, actorCard);
        place(actorCard, world.mapId(), 0, 0);

        Map<String, Object> say = actOk(world, body(
                "actionType", "SAY",
                "actorCampaignCharacterId", actorCc,
                "sayText", "回执测试台词"));
        assertThat(say.get("targetResults")).as("SAY 不适用逐目标结果").isNull();
        Map<String, Object> explore = actOk(world, body(
                "actionType", "EXPLORE",
                "actorCampaignCharacterId", actorCc));
        assertThat(explore.get("targetResults")).as("EXPLORE 不适用逐目标结果").isNull();
    }
}
