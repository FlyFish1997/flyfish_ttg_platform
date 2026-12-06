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
 * 技能（契约 §39 / §59 / §76 / §109 / §128）：被删掉的 {@code SkillCastDamageFlowTest} /
 * {@code EffectRangeFlowTest} / {@code UseRangeZeroFlowTest} 中**仍存在**的战役层规则。
 *
 * <p>公式逐值手算：技能伤害池 = 定义 damage_value + 力量 + 精神（修正项全 0）；
 * 单体全额、范围按目标数向上取整分摊；单目标再减目标体质 + 魅力。
 * 命中靠把行动者敏捷 / 魅力拉高（命中值 ≥ 70）保证，骰值只断言落在 1..20。
 */
class CampaignSkillActionFlowTest extends AbstractCampaignActionTest {

    @Test
    @DisplayName("SKILL_DAMAGE 单体：10 + 力量 2 + 精神 3 − 体质 1 − 魅力 1 = 13（契约 §44 技能伤害公式）")
    void singleTargetSkillDamageIsNumeric() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "施法者");
        String targetCard = newNpc(world.token(), "受法者");
        readyForAction(actorCard);
        readyForAction(targetCard);
        setChar(actorCard, "strength", 2);
        setChar(actorCard, "spirit", 3);
        makeAlwaysHit(actorCard, targetCard);
        setChar(targetCard, "constitution", 1);
        setChar(targetCard, "charm", 1);
        setChar(targetCard, "health_point", 30);
        String actorCc = campaignCharacter(world, actorCard);
        String targetCc = campaignCharacter(world, targetCard);
        place(actorCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 1);
        String skillId = newSkill("单体火球", 1, 0, 10, 0, 0, "SINGLE", "ACTIVE");
        equipSkill(actorCard, skillId);

        Map<String, Object> action = actOk(world, body(
                "actionType", "SKILL_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "skillId", skillId));

        assertThat(action.get("skillId")).isEqualTo(skillId);
        assertThat(intOf(action, "isHit")).as("必中").isEqualTo(1);
        assertThat(intOf(action, "damageValue"))
                .as("伤害期望 13（10 + 2 + 3 − 1 − 1），实际 %s", action.get("damageValue")).isEqualTo(13);
        assertThat(intOf(action, "healthBefore")).isEqualTo(30);
        assertThat(intOf(action, "healthAfter")).isEqualTo(17);
        assertThat(healthOf(targetCard)).as("扣血落库").isEqualTo(17);
        assertThat(actionCountOfType(world, "SKILL_DAMAGE")).isEqualTo(1);
    }

    @Test
    @DisplayName("范围 SKILL_DAMAGE：池 15 分给 2 个目标向上取整 = 8，effect_range 外的人不掉血（契约 §109.3）")
    void areaSkillDamageSplitsPoolAcrossEffectRange() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "范围施法者");
        String firstCard = newNpc(world.token(), "范围目标甲");
        String secondCard = newNpc(world.token(), "范围目标乙");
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
        place(actorCard, world.mapId(), 2, 2);        // 距释放点 (0,1) 两格 → 不在作用范围
        place(firstCard, world.mapId(), 0, 1);
        place(secondCard, world.mapId(), 1, 1);
        String skillId = newSkill("范围火球", 3, 1, 10, 0, 0, "AREA", "ACTIVE");
        equipSkill(actorCard, skillId);

        // 只给释放点，不传 targetCampaignCharacterId
        actOk(world, body(
                "actionType", "SKILL_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "skillId", skillId,
                "releaseRowNo", 0, "releaseColNo", 1));

        List<Map<String, Object>> rows = actionsOf(world, "SKILL_DAMAGE");
        assertThat(rows).as("两个作用目标各写一条行动").hasSize(2);
        List<String> targets = rows.stream().map(row -> String.valueOf(row.get("targetCampaignCharacterId"))).toList();
        assertThat(targets).containsExactlyInAnyOrder(firstCc, secondCc);
        for (Map<String, Object> row : rows) {
            assertThat(intOf(row, "isHit")).as("每个目标独立掷命中且必中").isEqualTo(1);
            assertThat(intOf(row, "damageValue"))
                    .as("分摊 ceil(15 / 2) = 8；再减目标体质 0 魅力 0，实际 %s", row.get("damageValue"))
                    .isEqualTo(8);
            assertThat(intOf(row, "healthAfter")).isEqualTo(22);
        }
        assertThat(healthOf(firstCard)).isEqualTo(22);
        assertThat(healthOf(secondCard)).isEqualTo(22);
        assertThat(healthOf(actorCard)).as("施放者不在作用范围").isEqualTo(30);
    }

    @Test
    @DisplayName("释放距离 use_range：距离 2 超过 use_range=1 → 40949；改成 3 后可以打（契约 §59 / §77）")
    void skillUseRangeRestrictsTargets() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "短手施法者");
        String targetCard = newNpc(world.token(), "远处目标");
        readyForAction(actorCard);
        readyForAction(targetCard);
        setChar(actorCard, "strength", 2);
        setChar(actorCard, "spirit", 3);
        makeAlwaysHit(actorCard, targetCard);
        String actorCc = campaignCharacter(world, actorCard);
        String targetCc = campaignCharacter(world, targetCard);
        place(actorCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 2);      // 距离 2
        String skillId = newSkill("短程法术", 1, 0, 10, 0, 0, "SINGLE", "ACTIVE");
        equipSkill(actorCard, skillId);

        assertCode(act(world, body(
                        "actionType", "SKILL_DAMAGE",
                        "actorCampaignCharacterId", actorCc,
                        "targetCampaignCharacterId", targetCc,
                        "skillId", skillId)),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        assertThat(actionsOf(world, "SKILL_DAMAGE")).as("被拒的施法不落行动").isEmpty();

        setSkill(skillId, "use_range", 3);
        Map<String, Object> action = actOk(world, body(
                "actionType", "SKILL_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "skillId", skillId));
        // 本用例目标体质 / 魅力为 0（未像单体用例那样设 1）：10 + 2 + 3 − 0 − 0 = 15
        assertThat(intOf(action, "damageValue")).isEqualTo(15);
        assertThat(actionsOf(world, "SKILL_DAMAGE")).hasSize(1);
    }

    @Test
    @DisplayName("SKILL_CAST 增益型：目标获得一条属性状态（力量 +2，剩 2 回合，契约 §39.5 / §41.4）")
    void skillCastCreatesAttributeStateOnTarget() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "增益施放者");
        String targetCard = newNpc(world.token(), "增益目标");
        readyForAction(actorCard);
        readyForAction(targetCard);
        String actorCc = campaignCharacter(world, actorCard);
        String targetCc = campaignCharacter(world, targetCard);
        place(actorCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 1);
        String skillId = newSkill("鼓舞", 1, 0, 0, 2, 0, "SINGLE", "ACTIVE");
        skillEffect(skillId, "STRENGTH", 2);
        equipSkill(actorCard, skillId);

        Map<String, Object> action = actOk(world, body(
                "actionType", "SKILL_CAST",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "skillId", skillId));

        assertThat(action.get("actionType")).isEqualTo("SKILL_CAST");
        assertThat(action.get("targetCampaignCharacterId")).isEqualTo(targetCc);
        List<Map<String, Object>> states = characterStates(targetCard);
        assertThat(states).as("每条技能效果行生成一条角色状态").hasSize(1);
        Map<String, Object> state = states.get(0);
        assertThat(state.get("attr_code")).isEqualTo("STRENGTH");
        assertThat(((Number) state.get("modifier_value")).intValue()).as("力量 +2").isEqualTo(2);
        assertThat(((Number) state.get("remaining_rounds")).intValue()).as("持续 2 回合").isEqualTo(2);
        assertThat(state.get("status")).isEqualTo("ACTIVE");
        assertThat(state.get("source_type")).as("来源 = 技能").isEqualTo("SKILL");
        assertThat(state.get("source_id")).isEqualTo(skillId);
        assertThat(actionsOf(world, "SKILL_CAST")).hasSize(1);
    }

    @Test
    @DisplayName("SKILL_CAST 的物品消耗：一次施放扣 1 件（契约 §39.6）")
    void skillCastConsumesItemCost() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "吃耗材施法者");
        String targetCard = newNpc(world.token(), "耗材目标");
        readyForAction(actorCard);
        readyForAction(targetCard);
        makeAlwaysHit(actorCard, targetCard);
        String actorCc = campaignCharacter(world, actorCard);
        String targetCc = campaignCharacter(world, targetCard);
        place(actorCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 1);
        String itemId = newConsumable("施法耗材", 1);
        String characterItemId = giveItem(actorCard, itemId, 2);
        String skillId = newSkill("耗材火球", 1, 0, 10, 0, 0, "SINGLE", "ACTIVE");
        skillItemCost(skillId, "CONSUMABLE");
        equipSkill(actorCard, skillId);

        actOk(world, body(
                "actionType", "SKILL_CAST",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "skillId", skillId));

        assertThat(itemQuantity(characterItemId)).as("2 件 → 1 件").isEqualTo(1);
        assertThat(actionsOf(world, "SKILL_CAST")).hasSize(1);
    }

    @Test
    @DisplayName("点数不足 → 40937，且不扣物品、不落行动（契约 §39.6 / §128）")
    void skillCastRejectsWhenProfessionPointsInsufficient() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "缺蓝施法者");
        String targetCard = newNpc(world.token(), "缺蓝目标");
        readyForAction(actorCard);
        readyForAction(targetCard);
        setChar(actorCard, "profession_point", 1);   // 技能要 5 点
        makeAlwaysHit(actorCard, targetCard);
        String actorCc = campaignCharacter(world, actorCard);
        String targetCc = campaignCharacter(world, targetCard);
        place(actorCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 1);
        String skillId = newSkill("昂贵火球", 1, 0, 10, 0, 0, "SINGLE", "ACTIVE");
        skillCost(skillId, "PROFESSION", 5);
        equipSkill(actorCard, skillId);

        assertCode(act(world, body(
                        "actionType", "SKILL_CAST",
                        "actorCampaignCharacterId", actorCc,
                        "targetCampaignCharacterId", targetCc,
                        "skillId", skillId)),
                HttpStatus.CONFLICT, ErrorCode.POINT_NOT_ENOUGH);
        assertThat(charInt(actorCard, "profession_point")).as("被拒不扣点").isEqualTo(1);
        assertThat(actionsOf(world, "SKILL_CAST")).isEmpty();
    }

    @Test
    @DisplayName("冷却：SKILL_DAMAGE 后同回合再施放 → 40965；到 ready 回合放行（contract §128 / campaignSkillCooldown）")
    void skillCooldownBlocksSameRoundAndRecovers() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "冷却施法者");
        String targetCard = newNpc(world.token(), "冷却目标");
        readyForAction(actorCard);
        readyForAction(targetCard);
        setChar(actorCard, "strength", 2);
        setChar(actorCard, "spirit", 3);
        makeAlwaysHit(actorCard, targetCard);
        String actorCc = campaignCharacter(world, actorCard);
        String targetCc = campaignCharacter(world, targetCard);
        place(actorCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 1);
        String skillId = newSkill("冷却火球", 1, 0, 10, 0, 2, "SINGLE", "ACTIVE");
        equipSkill(actorCard, skillId);

        actOk(world, body(
                "actionType", "SKILL_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "skillId", skillId));
        Integer readyRound = jdbc.queryForObject(
                "select ready_round_no from public.t_campaign_skill_cooldown"
                        + " where campaign_character_id = ? and skill_id = ?", Integer.class, actorCc, skillId);
        assertThat(readyRound).as("第 1 回合施放、冷却 2 → 第 3 回合可再施放").isEqualTo(3);

        assertCode(act(world, body(
                        "actionType", "SKILL_CAST",
                        "actorCampaignCharacterId", actorCc,
                        "targetCampaignCharacterId", targetCc,
                        "skillId", skillId)),
                HttpStatus.CONFLICT, ErrorCode.SKILL_ON_COOLDOWN);
        assertThat(actionsOf(world, "SKILL_CAST")).as("被冷却拦下不落行动").isEmpty();

        setCampaignRound(world, 2);
        assertCode(act(world, body(
                        "actionType", "SKILL_CAST",
                        "actorCampaignCharacterId", actorCc,
                        "targetCampaignCharacterId", targetCc,
                        "skillId", skillId)),
                HttpStatus.CONFLICT, ErrorCode.SKILL_ON_COOLDOWN);

        setCampaignRound(world, 3);
        ResponseEntity<Map> allowed = act(world, body(
                "actionType", "SKILL_CAST",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "skillId", skillId));
        assertThat(allowed.getStatusCode()).as("ready 回合应当放行：%s", allowed.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(actionsOf(world, "SKILL_CAST")).hasSize(1);
    }
}
