package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 对话 SAY（契约 §54.6 / 批次 147 口径③）：被删掉的 {@code BattleTurnFlowTest} /
 * {@code Batch146DialogueEventFlowTest} 中**仍存在**的规则。
 *
 * <p>SAY 走战役层动作：文本 trim 后 1~100 字；落 {@code T_CAMPAIGN_ACTION.say_text}；
 * 给了 {@code targetCampaignCharacterId}（@ 目标）就必须同图且邻格（切比雪夫距离 ≤ 1，否则 40949）；
 * 每角色每战役回合最多一条对话（再来一条 → 40969）。
 */
class CampaignSayActionFlowTest extends AbstractCampaignActionTest {

    @Test
    @DisplayName("SAY 落 T_CAMPAIGN_ACTION.say_text；@ 目标写进 target 列；同回合第二条 40969（契约 §54.6）")
    void sayRecordsTextAndTarget() {
        World world = newWorld();
        startCampaign(world);
        String speakerCard = newNpc(world.token(), "说话者");
        String listenerCard = newNpc(world.token(), "听者");
        readyForAction(speakerCard);
        readyForAction(listenerCard);
        String speakerCc = campaignCharacter(world, speakerCard);
        String listenerCc = campaignCharacter(world, listenerCard);
        place(speakerCard, world.mapId(), 0, 0);
        place(listenerCard, world.mapId(), 0, 1);

        Map<String, Object> action = actOk(world, body(
                "actionType", "SAY",
                "actorCampaignCharacterId", speakerCc,
                "targetCampaignCharacterId", listenerCc,
                "sayText", "你好，旅人"));

        assertThat(action.get("actionType")).isEqualTo("SAY");
        assertThat(action.get("sayText")).as("回执带 trim 后的台词").isEqualTo("你好，旅人");
        assertThat(action.get("targetCampaignCharacterId")).as("@ 目标落在目标列").isEqualTo(listenerCc);
        assertThat(jdbc.queryForObject("select say_text from public.t_campaign_action where action_id = ?",
                String.class, action.get("actionId"))).as("台词确实落 T_CAMPAIGN_ACTION").isEqualTo("你好，旅人");

        assertCode(act(world, body(
                        "actionType", "SAY",
                        "actorCampaignCharacterId", speakerCc,
                        "sayText", "再说一句")),
                HttpStatus.CONFLICT, ErrorCode.SAY_ONCE_PER_ROUND);
        assertThat(actionsOf(world, "SAY")).as("被拒的第二条不落库").hasSize(1);
    }

    @Test
    @DisplayName("SAY 长度：trim 后 100 字可以，101 字 → 40000（契约 §54.6 / 批次 147）")
    void sayTextLengthLimitIsOneHundredAfterTrim() {
        World world = newWorld();
        startCampaign(world);
        String firstCard = newNpc(world.token(), "百字说话者");
        String secondCard = newNpc(world.token(), "第二位说话者");
        readyForAction(firstCard);
        readyForAction(secondCard);
        String firstCc = campaignCharacter(world, firstCard);
        String secondCc = campaignCharacter(world, secondCard);

        String hundred = "字".repeat(100);
        Map<String, Object> action = actOk(world, body(
                "actionType", "SAY",
                "actorCampaignCharacterId", firstCc,
                "sayText", "  " + hundred + "  "));     // trim 后正好 100 字
        assertThat(String.valueOf(action.get("sayText"))).hasSize(100);

        assertCode(act(world, body(
                        "actionType", "SAY",
                        "actorCampaignCharacterId", secondCc,
                        "sayText", "字".repeat(101))),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(actionsOf(world, "SAY")).as("超长台词不落库").hasSize(1);

        // 空白台词（trim 后为空）同样 40000
        assertCode(act(world, body(
                        "actionType", "SAY",
                        "actorCampaignCharacterId", secondCc,
                        "sayText", "   ")),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
    }

    @Test
    @DisplayName("SAY 目标不在邻格 → 40949（契约 §54.6 邻格 = 切比雪夫距离 ≤ 1）")
    void sayTargetMustBeAdjacent() {
        World world = newWorld();
        startCampaign(world);
        String speakerCard = newNpc(world.token(), "远处说话者");
        String listenerCard = newNpc(world.token(), "远处听者");
        readyForAction(speakerCard);
        readyForAction(listenerCard);
        String speakerCc = campaignCharacter(world, speakerCard);
        String listenerCc = campaignCharacter(world, listenerCard);
        place(speakerCard, world.mapId(), 0, 0);
        place(listenerCard, world.mapId(), 0, 2);        // 距离 2

        assertCode(act(world, body(
                        "actionType", "SAY",
                        "actorCampaignCharacterId", speakerCc,
                        "targetCampaignCharacterId", listenerCc,
                        "sayText", "听得到吗")),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        assertThat(actionsOf(world, "SAY")).isEmpty();
    }
}
