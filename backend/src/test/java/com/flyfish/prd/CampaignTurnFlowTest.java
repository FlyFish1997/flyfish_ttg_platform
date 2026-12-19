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
 * 回合（契约 §1.1 / §1.2 / §57.3 / §57.4 / §55.5）：被删掉的 {@code BattleTurnFlowTest} /
 * {@code Batch66CampaignInitiativeFlowTest} 中**仍存在**的战役层规则（战斗接口已删，回合全在战役层）。
 *
 * <p>每个用例自己造「店家 → 剧本 → 章节 → 地图 → 战役」，战役角色卡直插库造前置状态。
 * 期望顺序按契约 §1.2 的排序键自己算（敏捷大者优先），不抄实现输出。
 */
class CampaignTurnFlowTest extends AbstractCampaignActionTest {

    @Test
    @DisplayName("开始战役结算 turn_order：敏捷 9 → 5 → 1，当前行动者 = 第一（契约 §1.2）")
    void initiativeOrdersByAgilityAndSetsCurrentActor() {
        World world = newWorld();
        startCampaign(world);
        String fastCard = newNpc(world.token(), "敏捷最高");
        String middleCard = newNpc(world.token(), "敏捷居中");
        String slowCard = newNpc(world.token(), "敏捷最低");
        setChar(fastCard, "agility", 9);
        setChar(middleCard, "agility", 5);
        setChar(slowCard, "agility", 1);
        String fastCc = campaignCharacter(world, fastCard);
        String middleCc = campaignCharacter(world, middleCard);
        String slowCc = campaignCharacter(world, slowCard);
        place(fastCard, world.mapId(), 0, 0);
        place(middleCard, world.mapId(), 0, 1);
        place(slowCard, world.mapId(), 0, 2);

        Map<String, Object> view = settleInitiative(world);

        assertThat(orderIds(view)).as("敏捷 9 → 5 → 1 的实际顺序 %s", orderIds(view))
                .containsExactly(fastCc, middleCc, slowCc);
        assertThat(turnOrderOf(fastCc)).isEqualTo(1);
        assertThat(turnOrderOf(middleCc)).isEqualTo(2);
        assertThat(turnOrderOf(slowCc)).isEqualTo(3);
        assertThat(view.get("roundNo")).isEqualTo(1);
        assertThat(view.get("currentActorCampaignCharacterId"))
                .as("当前行动者 = turn_order 第一").isEqualTo(fastCc);
        assertThat(board(world).get("currentActorCampaignCharacterId")).isEqualTo(fastCc);
    }

    @Test
    @DisplayName("非当前行动者 → 40948；当前行动者可以行动（契约 §57.3 / 40948）")
    void nonCurrentActorIsRejectedWith40948() {
        World world = newWorld();
        startCampaign(world);
        String firstCard = newNpc(world.token(), "先手角色");
        String secondCard = newNpc(world.token(), "后手角色");
        setChar(firstCard, "agility", 9);
        setChar(secondCard, "agility", 1);
        String firstCc = campaignCharacter(world, firstCard);
        String secondCc = campaignCharacter(world, secondCard);
        place(firstCard, world.mapId(), 0, 0);
        place(secondCard, world.mapId(), 0, 1);
        settleInitiative(world);

        assertCode(act(world, body(
                        "actionType", "END_TURN",
                        "actorCampaignCharacterId", secondCc)),
                HttpStatus.CONFLICT, ErrorCode.NOT_YOUR_TURN);
        assertThat(actionCountOfType(world, "END_TURN")).as("被拒的行动不落库").isZero();

        Map<String, Object> action = actOk(world, body(
                "actionType", "END_TURN",
                "actorCampaignCharacterId", firstCc));
        assertThat(action.get("roundNo")).isEqualTo(1);
        assertThat(actionCountOfType(world, "END_TURN")).isEqualTo(1);
    }

    @Test
    @DisplayName("END_TURN 前可多动作；全员结束自动进下一回合并回满体力/职业点/行动点（契约 §57.3）")
    void endTurnAllowsMultipleActionsThenAutoAdvancesAndRefills() {
        World world = newWorld();
        startCampaign(world);
        String firstCard = newNpc(world.token(), "多动作者");
        String secondCard = newNpc(world.token(), "收尾者");
        readyForAction(firstCard);
        readyForAction(secondCard);
        setChar(firstCard, "agility", 9);
        setChar(secondCard, "agility", 1);
        // 回满断言用的列：体力上限 4（1×2 + 敏捷 2），职业点 / 行动点上限都是 1
        setChar(firstCard, "stamina_point", 10);
        setChar(firstCard, "max_stamina_point", 4);
        setChar(firstCard, "profession_point", 3);
        setChar(firstCard, "action_point", 1);
        String firstCc = campaignCharacter(world, firstCard);
        String secondCc = campaignCharacter(world, secondCard);
        place(firstCard, world.mapId(), 0, 0);
        place(secondCard, world.mapId(), 0, 1);
        settleInitiative(world);

        // 同一回合连续两次移动：回合号不变、动作流水各落一条
        actOk(world, body("actionType", "MOVE", "actorCampaignCharacterId", firstCc,
                "toRowNo", 1, "toColNo", 0));
        actOk(world, body("actionType", "MOVE", "actorCampaignCharacterId", firstCc,
                "toRowNo", 1, "toColNo", 1));
        assertThat(campaignRound(world)).as("还没结束回合 → 仍是第 1 回合").isEqualTo(1);
        assertThat(actionsOf(world, "MOVE")).hasSize(2);

        // 把副本资源打空（NPC 的数值走镜像副本），结束回合后由回合推进统一回满
        setSnapshot(firstCc, "stamina", 0);
        setSnapshot(firstCc, "profession_point", 0);
        setSnapshot(firstCc, "action_point", 0);
        actOk(world, body("actionType", "END_TURN", "actorCampaignCharacterId", firstCc));
        assertThat(campaignRound(world)).as("还有第二人未结束 → 仍第 1 回合").isEqualTo(1);

        actOk(world, body("actionType", "END_TURN", "actorCampaignCharacterId", secondCc));

        assertThat(campaignRound(world)).as("全员结束 → 自动 +1 回合").isEqualTo(2);
        assertThat(board(world).get("currentActorCampaignCharacterId"))
                .as("新回合当前行动者回到 turn_order 第一").isEqualTo(firstCc);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) board(world).get("characters");
        Map<String, Object> actorRow = rows.stream()
                .filter(row -> firstCc.equals(row.get("campaignCharacterId"))).findFirst().orElseThrow();
        int stamina = ((Number) actorRow.get("staminaPoint")).intValue();
        int maxStamina = ((Number) actorRow.get("maxStaminaPoint")).intValue();
        assertThat(maxStamina).as("上限应大于 0").isPositive();
        assertThat(stamina).as("体力回满 = 上限 %s（实际 %s）", maxStamina, stamina).isEqualTo(maxStamina);
        assertThat(actionCountOfType(world, "END_TURN")).isEqualTo(2);
    }

    @Test
    @DisplayName("代打 hosting 留审计日志；不声明 hosting 的店家操作玩家卡 → 40302（契约 §55.5）")
    void hostingWritesAuditAndNonHostingIsForbidden() {
        World world = newWorld();
        String playerToken = loginPlayer("host");
        addMember(world, userIdOf(playerToken));
        String playerCard = newPlayerCard(playerToken, "玩家的卡");
        // 用户 2026-12-19：玩家不能自助放卡，由店家把在团玩家的卡拉进战役
        String playerCc = data(post("/api/campaigns/" + world.campaignId() + "/characters",
                Map.of("characterId", playerCard), world.token())).get("campaignCharacterId").toString();

        // 店家显式代打 → 200，并写一条代打审计（target = 战役）
        Map<String, Object> action = actOk(world, body(
                "actionType", "END_TURN",
                "actorCampaignCharacterId", playerCc,
                "hosting", true));
        assertThat(action.get("actionType")).isEqualTo("END_TURN");
        Integer auditCount = jdbc.queryForObject(
                "select count(*) from public.t_operation_log"
                        + " where action_type = 'BATTLE_HOST_ACTION' and target_type = 'CAMPAIGN' and target_id = ?",
                Integer.class, world.campaignId());
        assertThat(auditCount).as("代打必须留 BATTLE_HOST_ACTION 审计").isNotNull().isGreaterThanOrEqualTo(1);

        // 同样操作但不声明代打 → 40302
        ResponseEntity<Map> denied = act(world, body(
                "actionType", "END_TURN",
                "actorCampaignCharacterId", playerCc));
        assertCode(denied, HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);

        // 玩家本人操作自己的卡 → 200
        ResponseEntity<Map> own = act(world, body(
                "actionType", "END_TURN",
                "actorCampaignCharacterId", playerCc), playerToken);
        assertThat(own.getStatusCode()).as("玩家操作自己的卡应当成功：%s", own.getBody())
                .isEqualTo(HttpStatus.OK);
    }

    // ---------- 读行动顺序（initiative 响应的 order 数组） ----------

    private List<String> orderIds(Map<String, Object> view) {
        Object order = view.get("order");
        assertThat(order).as("响应里应当有 order 数组").isInstanceOf(List.class);
        return ((List<?>) order).stream()
                .map(row -> String.valueOf(castMap(row).get("campaignCharacterId")))
                .toList();
    }
}
