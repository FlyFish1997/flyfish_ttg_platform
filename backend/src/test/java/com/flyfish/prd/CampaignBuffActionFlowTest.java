package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 增减益（契约 §70.7 / §70.8 / §78.1 / §132）：被删掉的 {@code CampaignBuffFlowTest} /
 * {@code CampaignBuffManagerFlowTest} / {@code MapCellBuffFlowTest} 中**仍存在**的规则。
 *
 * <p>施加走 {@code POST /api/campaigns/{id}/buffs}（实例行 = T_CAMPAIGN_BUFF）；
 * 到期递减由战役回合推进完成（归零即物理删除）；技能 / 物品的增减益行走 SKILL_CAST / ITEM_USE；
 * 地图格模板在「建战役」时物化，走进格子即触发。
 */
class CampaignBuffActionFlowTest extends AbstractCampaignActionTest {

    @Test
    @DisplayName("施加增减益即时结算 + 每回合递减、归零删除（契约 §70.7 / §70.8）")
    void applyBuffSettlesImmediatelyAndDecrementsEachRound() {
        World world = newWorld();
        startCampaign(world);
        String firstCard = newNpc(world.token(), "被增益者");
        String secondCard = newNpc(world.token(), "回合伙伴");
        readyForAction(firstCard);
        readyForAction(secondCard);
        setChar(firstCard, "health_point", 5);
        setChar(firstCard, "max_health_point", 20);
        String firstCc = campaignCharacter(world, firstCard);
        String secondCc = campaignCharacter(world, secondCard);
        // （批次 153 / 契约 §144.1）：参与行动排序的前提是「有确切地图位置」
        place(firstCard, world.mapId(), 0, 0);
        place(secondCard, world.mapId(), 0, 1);
        setTurnOrder(firstCc, 1);
        setTurnOrder(secondCc, 2);
        String buffId = newBuff(world, "战前祝福", "BUFF", 2,
                List.of(instantEffect("HEALTH_POINT", 3), attrEffect("STRENGTH", 2)), null);

        ResponseEntity<Map> applied = post("/api/campaigns/" + world.campaignId() + "/buffs",
                body("campaignCharacterId", firstCc, "buffId", buffId, "durationRounds", 2), world.token());
        assertThat(applied.getStatusCode()).as("施加增减益应当成功：%s", applied.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> view = data(applied);
        assertThat(view.get("targetType")).isEqualTo("CHARACTER");
        assertThat(view.get("targetId")).isEqualTo(firstCc);
        assertThat(view.get("remainingRounds")).as("请求覆盖为 2 回合").isEqualTo(2);
        assertThat(healthOf(firstCard)).as("即时结算：5 + 3").isEqualTo(8);
        assertThat(campaignBuffs(world)).hasSize(1);

        // 第一轮全员结束 → 回合 +1，剩余回合 2 → 1
        actOk(world, body("actionType", "END_TURN", "actorCampaignCharacterId", firstCc));
        actOk(world, body("actionType", "END_TURN", "actorCampaignCharacterId", secondCc));
        assertThat(campaignRound(world)).isEqualTo(2);
        assertThat(campaignBuffs(world)).hasSize(1);
        assertThat(campaignBuffs(world).get(0).get("remainingRounds")).isEqualTo(1);

        // 第二轮全员结束 → 回合 +1，剩余 1 → 0 即物理删除
        actOk(world, body("actionType", "END_TURN", "actorCampaignCharacterId", firstCc));
        actOk(world, body("actionType", "END_TURN", "actorCampaignCharacterId", secondCc));
        assertThat(campaignRound(world)).isEqualTo(3);
        assertThat(campaignBuffs(world)).as("到期实例行物理删除").isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_buff where campaign_id = ?",
                Integer.class, world.campaignId())).isZero();
    }

    @Test
    @DisplayName("技能增减益目标类型 SELF / CAST_TARGET 各自挂到正确角色（契约 §78.4 / 业务规则 §35 R5-R6）")
    void skillBuffTargetTypesHangOnCorrectCharacters() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), " buff施放者");
        String targetCard = newNpc(world.token(), "buff目标");
        readyForAction(actorCard);
        readyForAction(targetCard);
        String actorCc = campaignCharacter(world, actorCard);
        String targetCc = campaignCharacter(world, targetCard);
        place(actorCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 1);
        String selfBuff = newBuff(world, "自身增益", "BUFF", 1,
                List.of(attrEffect("AGILITY", 1)), null);
        String targetBuff = newBuff(world, "目标增益", "BUFF", 1,
                List.of(attrEffect("STRENGTH", 1)), null);
        String skillId = newSkill("双向祝福", 1, 0, 0, 1, 0, "SINGLE", "ACTIVE");
        skillBuff(skillId, selfBuff, 1, "SELF");
        skillBuff(skillId, targetBuff, 1, "CAST_TARGET");
        equipSkill(actorCard, skillId);

        actOk(world, body(
                "actionType", "SKILL_CAST",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "skillId", skillId));

        assertThat(hasCharacterBuff(world, actorCc, selfBuff)).as("SELF 行挂到施放者").isTrue();
        assertThat(hasCharacterBuff(world, targetCc, targetBuff)).as("CAST_TARGET 行挂到目标").isTrue();
        assertThat(hasCharacterBuff(world, actorCc, targetBuff)).as("目标行不挂施放者").isFalse();
    }

    @Test
    @DisplayName("物品增减益目标类型 SELF / USE_TARGET（契约 §78.4 / 业务规则 §35 R5-R6）")
    void itemBuffTargetTypesHangOnCorrectCharacters() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "物品施放者");
        String targetCard = newNpc(world.token(), "物品目标");
        readyForAction(actorCard);
        readyForAction(targetCard);
        String actorCc = campaignCharacter(world, actorCard);
        String targetCc = campaignCharacter(world, targetCard);
        place(actorCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 1);
        String selfBuff = newBuff(world, "物品自身增益", "BUFF", 1,
                List.of(attrEffect("AGILITY", 1)), null);
        String targetBuff = newBuff(world, "物品目标增益", "BUFF", 1,
                List.of(attrEffect("STRENGTH", 1)), null);
        String itemId = newConsumable("祝福药水", 5);
        itemBuff(itemId, selfBuff, 1, "SELF");
        itemBuff(itemId, targetBuff, 1, "USE_TARGET");
        String characterItemId = giveItem(actorCard, itemId, 1);

        actOk(world, body(
                "actionType", "ITEM_USE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "characterItemId", characterItemId));

        assertThat(hasCharacterBuff(world, actorCc, selfBuff)).as("SELF 行挂到使用者").isTrue();
        assertThat(hasCharacterBuff(world, targetCc, targetBuff)).as("USE_TARGET 行挂到目标").isTrue();
    }

    @Test
    @DisplayName("地图格增减益：模板建团时物化，走进格子即触发并挂到角色（契约 §70.6 / §70.8 / D97）")
    void mapCellBuffTriggersWhenMovingOntoCell() {
        World shell = newShell(3, 3);
        String buffId = newBuff(shell, "灼热地面", "DEBUFF", 1,
                List.of(instantEffect("HEALTH_POINT", -1)), null);
        attachCellBuff(shell, cellId(shell.mapId(), 0, 1), buffId, 1);
        World world = openCampaign(shell);
        startCampaign(world);
        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_buff"
                        + " where campaign_id = ? and target_type = 'MAP_CELL'",
                Integer.class, world.campaignId())).as("建战役时把地图格模板物化成战役实例").isEqualTo(1);

        String card = newNpc(world.token(), "踩火者");
        readyForAction(card);
        setChar(card, "health_point", 10);
        String cc = campaignCharacter(world, card);
        place(card, world.mapId(), 0, 0);
        setTurnOrder(cc, 1);

        Map<String, Object> action = actOk(world, body(
                "actionType", "MOVE",
                "actorCampaignCharacterId", cc,
                "toRowNo", 0, "toColNo", 1));

        List<?> triggered = (List<?>) action.get("triggeredBuffs");
        assertThat(triggered).as("移动回执带本次触发的格增减益").isNotNull().hasSize(1);
        Map<String, Object> first = castMap(triggered.get(0));
        assertThat(first.get("buffId")).isEqualTo(buffId);
        assertThat(hasCharacterBuff(world, cc, buffId)).as("触发后挂到角色身上").isTrue();
        assertThat(healthOf(card)).as("即时结算：10 − 1").isEqualTo(9);
    }

    @Test
    @DisplayName("固定物建筑挂增减益：affect_building 缺省 0 → 40968；开 1 后可施加（契约 §132）")
    void fixedBuildingBuffRequiresAffectBuilding() {
        World world = newWorld();
        startCampaign(world);
        String buildingCard = newFixedBuildingCard(world.token(), "火盆");
        String buildingCc = addCard(world, buildingCard);
        // 固定物建筑的镜像要有正生命，否则即时结算（+3 生命）会把「0 血 → 鬼魂」判成真、清掉刚挂的行
        setSnapshot(buildingCc, "health", 100);
        setSnapshot(buildingCc, "max_health", 100);
        String buffId = newBuff(world, "建筑祝福", "BUFF", 1,
                List.of(instantEffect("HEALTH_POINT", 3)), null);

        assertCode(post("/api/campaigns/" + world.campaignId() + "/buffs",
                        body("campaignCharacterId", buildingCc, "buffId", buffId), world.token()),
                HttpStatus.CONFLICT, ErrorCode.BUFF_NOT_APPLICABLE_TO_BUILDING);
        assertThat(campaignBuffs(world)).as("被拒时不落实例行").isEmpty();

        Map<String, Object> update = new LinkedHashMap<>();
        update.put("buffName", "建筑祝福_" + suffix);
        update.put("buffCategory", "BUFF");
        update.put("durationRounds", 1);
        update.put("affectBuilding", 1);
        update.put("effects", List.of(instantEffect("HEALTH_POINT", 3)));
        assertThat(put("/api/buffs/" + buffId, update, world.token()).getStatusCode())
                .as("改定义应当成功").isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> applied = post("/api/campaigns/" + world.campaignId() + "/buffs",
                body("campaignCharacterId", buildingCc, "buffId", buffId), world.token());
        assertThat(applied.getStatusCode()).as("affect_building=1 后可以施加：%s", applied.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(hasCharacterBuff(world, buildingCc, buffId))
                .as("建筑增减益应落库；列表=%s 响应=%s", campaignBuffs(world), applied.getBody())
                .isTrue();
    }

    @Test
    @DisplayName("ATTR 增减益并入战役层命中 / 伤害公式（契约 §70.9）")
    void attrBuffFeedsCampaignDamageFormula() {
        World world = newWorld();
        startCampaign(world);
        String actorCard = newNpc(world.token(), "受祝福攻击者");
        String targetCard = newNpc(world.token(), "祝福靶");
        readyForAction(actorCard);
        readyForAction(targetCard);
        makeAlwaysHit(actorCard, targetCard);      // 命中值已 ≥ 20：敏捷 30
        String actorCc = campaignCharacter(world, actorCard);
        String targetCc = campaignCharacter(world, targetCard);
        place(actorCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 1);
        String buffId = newBuff(world, "力量祝福", "BUFF", 5,
                List.of(attrEffect("STRENGTH", 2)), null);
        assertThat(post("/api/campaigns/" + world.campaignId() + "/buffs",
                body("campaignCharacterId", actorCc, "buffId", buffId), world.token()).getStatusCode())
                .as("施加属性增减益").isEqualTo(HttpStatus.OK);

        Map<String, Object> action = actOk(world, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc));

        // 空手伤害 = 0 + 力量(0 + 2) + 精神 0 − 目标体质 0 − 目标力量 0 = 2
        assertThat(intOf(action, "isHit")).isEqualTo(1);
        assertThat(intOf(action, "damageValue")).as("增减益力量 +2 必须进伤害公式").isEqualTo(2);
    }

    // ---------- 读接口：某角色身上是否有一条实例行 ----------

    private boolean hasCharacterBuff(World world, String campaignCharacterId, String buffId) {
        return campaignBuffs(world).stream().anyMatch(row ->
                "CHARACTER".equals(row.get("targetType"))
                        && campaignCharacterId.equals(row.get("targetId"))
                        && buffId.equals(row.get("buffId")));
    }
}
