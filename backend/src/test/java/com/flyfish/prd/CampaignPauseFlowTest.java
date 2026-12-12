package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 暂停 / 恢复战役（用户 2026-12-13，D182）。
 *
 * <p>口径（契约 §156 / 业务规则 §95）：
 * <ul>
 *   <li>店家可以把**进行中**的战役暂停（{@code POST /campaigns/{id}/pause}），暂停后**所有角色都不能再行动**；</li>
 *   <li>恢复（{@code /resume}）回到进行中，角色可以继续行动；</li>
 *   <li>只有进行中能暂停、只有暂停中能恢复，其它状态一律 {@code 40902}；</li>
 *   <li>暂停中的战役**仍在**「我参加的战役」里（{@code OPEN} 含 {@code PAUSED}）——暂停不是结束。</li>
 * </ul>
 *
 * <p>为什么用「状态」而不是布尔列：暂停与进行中互斥，用状态就不会出现两个开关同时为真。
 * 闸门只有一处（动作链路按 {@code ONGOING} 判），所以七个动作（含 END_TURN）不可能漏拦。
 */
class CampaignPauseFlowTest extends AbstractCampaignActionTest {

    @Test
    @DisplayName("暂停：进行中 → 暂停中；暂停后动作一律 40902；恢复后动作可以继续（§156）")
    void pauseBlocksActionsAndResumeRestoresThem() {
        World world = newWorld();
        startCampaign(world);
        String card = newNpc(world.token(), "暂停测试角色");
        readyForAction(card);
        String cc = campaignCharacter(world, card);
        place(card, world.mapId(), 0, 0);

        // 进行中：动作可以执行（基线，防止把「本来就不能动」误判成暂停生效）
        actOk(world, body("actionType", "SAY", "actorCampaignCharacterId", cc, "sayText", "暂停前可以说"));

        // ---- 暂停 ----
        ResponseEntity<Map> paused = post("/api/campaigns/" + world.campaignId() + "/pause", null, world.token());
        assertThat(paused.getStatusCode()).as("暂停应当成功：%s", paused.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(paused).get("status")).as("回执里的状态是暂停中").isEqualTo("PAUSED");
        assertThat(jdbc.queryForObject("select status from public.t_campaign where campaign_id = ?",
                String.class, world.campaignId())).as("库里确实写成 PAUSED").isEqualTo("PAUSED");

        // 暂停后：动作被 40902 拦住（不发请求体也能判：闸门在动作派发之前）
        assertCode(act(world, body(
                        "actionType", "SAY", "actorCampaignCharacterId", cc, "sayText", "暂停中不该能说")),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
        // 「结束回合」同样被拦——它是一个动作，不是「跳过」
        assertCode(act(world, body("actionType", "END_TURN", "actorCampaignCharacterId", cc)),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
        assertThat(actionsOf(world, "SAY")).as("暂停期间的动作一条都不落库").hasSize(1);

        // ---- 恢复 ----
        ResponseEntity<Map> resumed = post("/api/campaigns/" + world.campaignId() + "/resume", null, world.token());
        assertThat(resumed.getStatusCode()).as("恢复应当成功：%s", resumed.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(resumed).get("status")).as("回执里的状态回到进行中").isEqualTo("ONGOING");

        // 恢复后必须能再动一次：用 END_TURN 而不是第二条 SAY——
        // 对话有「每角色每回合一句」的限制（40969），拿它验「暂停闸门」会被无关规则挡住。
        actOk(world, body("actionType", "END_TURN", "actorCampaignCharacterId", cc));
    }

    @Test
    @DisplayName("状态机：筹备中不能暂停；进行中不能恢复；重复暂停/恢复 40902（§156）")
    void onlyOngoingCanPauseAndOnlyPausedCanResume() {
        World world = newWorld();
        // 筹备中（还没开始场次）：暂停没有意义 → 40902
        assertCode(post("/api/campaigns/" + world.campaignId() + "/pause", null, world.token()),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
        // 进行中但没暂停：恢复 → 40902
        startCampaign(world);
        assertCode(post("/api/campaigns/" + world.campaignId() + "/resume", null, world.token()),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
        // 暂停一次成功，再暂停 → 40902（不允许「已暂停还继续暂停」）
        assertThat(post("/api/campaigns/" + world.campaignId() + "/pause", null, world.token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertCode(post("/api/campaigns/" + world.campaignId() + "/pause", null, world.token()),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
        // 恢复一次成功，再恢复 → 40902
        assertThat(post("/api/campaigns/" + world.campaignId() + "/resume", null, world.token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertCode(post("/api/campaigns/" + world.campaignId() + "/resume", null, world.token()),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
    }

    @Test
    @DisplayName("暂停不是结束：暂停中的战役仍在「我参加的战役」里，也能被成员读到（§156）")
    void pausedCampaignStaysVisibleToMembers() {
        World world = newWorld();
        startCampaign(world);
        String player = createUserAndLogin("it_pause_player_" + suffix, Roles.PLAYER);
        String playerId = jdbc.queryForObject("select user_id from public.t_user where login_name = ?",
                String.class, "it_pause_player_" + suffix);
        assertThat(post("/api/campaigns/" + world.campaignId() + "/members",
                Map.of("userId", playerId), world.token()).getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(post("/api/campaigns/" + world.campaignId() + "/pause", null, world.token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        // 玩家列表里仍在（OPEN 含 PAUSED：暂停不是结束，不该从列表里消失）
        java.util.List<Map<String, Object>> joined = dataList(get("/api/campaigns/joined", player));
        assertThat(joined).as("暂停中的战役仍在玩家的「我参加的战役」里")
                .anySatisfy(row -> assertThat(row.get("campaignId")).isEqualTo(world.campaignId()));

        // 玩家不能暂停（Controller 上 SHOP_OR_ADMIN → 40300）
        assertCode(post("/api/campaigns/" + world.campaignId() + "/resume", null, player),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
    }
}
