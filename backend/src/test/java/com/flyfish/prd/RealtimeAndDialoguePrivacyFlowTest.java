package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 2026-12-23 用户需求：① 多玩家多机器接入同一战役时，角色动画对所有参与者可见；
 * ② 对话框（气泡）只给能收到对话的角色看，对话记录查询只回操作者名下角色收到（说出 / 作为对象 / 听见）的对话。
 *
 * <p>写侧全部走真实接口（建世界 / 建玩家卡 / 拉卡 / 发动作）；只有站位与「名下角色」的玩家卡走既有辅助。
 */
class RealtimeAndDialoguePrivacyFlowTest extends AbstractCampaignActionTest {

    @Test
    void moveActionIsBroadcastToOtherParticipantsWithItsPathAndOriginClient() {
        World world = newWorld(6, 6);
        Player p1 = newPlayer(world, "rt_p1");
        Player p2 = newPlayer(world, "rt_p2");
        place(p1.characterId(), world.mapId(), 1, 1);

        long baseHost = realtime(world.campaignId(), world.token(), null).latestSeq();
        long baseP2 = realtime(world.campaignId(), p2.token(), null).latestSeq();

        ResponseEntity<Map> moved = post("/api/campaigns/" + world.campaignId()
                + "/actions?clientId=tab-A", body(
                "actionType", "MOVE",
                "actorCampaignCharacterId", p1.campaignCharacterId(),
                "toRowNo", 2, "toColNo", 3,
                "pathCells", List.of(Map.of("rowNo", 2, "colNo", 2), Map.of("rowNo", 2, "colNo", 3))),
                p1.token());
        assertThat(moved.getStatusCode()).as("移动应当成功：%s", moved.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> receipt = data(moved);
        String actionId = String.valueOf(receipt.get("actionId"));

        // 其他参与者（主持人 + 另一名玩家）都收到同一动作的回执与逐格路径
        for (String token : List.of(world.token(), p2.token())) {
            Poll poll = realtime(world.campaignId(), token, Math.max(baseHost, baseP2));
            assertThat(poll.events()).as("其他参与者应收到移动事件").hasSize(1);
            Map<String, Object> event = poll.events().get(0);
            assertThat(event.get("type")).isEqualTo("ACTION");
            Map<String, Object> action = castMap(event.get("action"));
            assertThat(action.get("actionId")).isEqualTo(actionId);
            assertThat(action.get("actionType")).isEqualTo("MOVE");
            assertThat(action.get("actorCampaignCharacterId")).isEqualTo(p1.campaignCharacterId());
            assertThat(castList(event.get("movePath"))).as("远程端要按真实路径逐格播放")
                    .containsExactly(Map.of("rowNo", 2, "colNo", 2), Map.of("rowNo", 2, "colNo", 3));
            assertThat(event.get("mapId")).isEqualTo(world.mapId());
            assertThat(event.get("originClientId")).isEqualTo("tab-A");
            assertThat(((Number) event.get("occurredAt")).longValue()).isPositive();
        }

        // 游标之后没有新事件 → 空数组；不带 afterSeq → 只给基线
        long afterEvents = realtime(world.campaignId(), world.token(), null).latestSeq();
        assertThat(realtime(world.campaignId(), world.token(), afterEvents).events()).isEmpty();
        assertThat(realtime(world.campaignId(), world.token(), null).events()).isEmpty();

        // 被拒绝的动作不留事件（事件只在事务提交后追加）
        long afterMove = realtime(world.campaignId(), world.token(), null).latestSeq();
        ResponseEntity<Map> rejected = post("/api/campaigns/" + world.campaignId() + "/actions", body(
                "actionType", "MOVE", "actorCampaignCharacterId", p1.campaignCharacterId(),
                "toRowNo", 99, "toColNo", 99), p1.token());
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(realtime(world.campaignId(), world.token(), afterMove).events())
                .as("回滚的失败动作不得广播动画").isEmpty();
        assertThat(realtime(world.campaignId(), world.token(), null).latestSeq()).isEqualTo(afterMove);

        // 非战役成员 / 别的店家不能订阅实时事件
        String nonMemberToken = loginPlayer("rt_out");
        ResponseEntity<Map> denied = get("/api/campaigns/" + world.campaignId() + "/realtime", nonMemberToken);
        assertThat(denied.getStatusCode()).as("非在团玩家不可读实时事件：%s", denied.getBody())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(denied.getBody().get("code")).isEqualTo(ErrorCode.CAMPAIGN_NOT_FOUND.code());
    }

    @Test
    void sayBubbleDialogueHistoryActionsAndRealtimeAreScopedToOwnCharacters() {
        World world = newWorld(6, 6);
        Player speaker = newPlayer(world, "say_spk");
        Player listener = newPlayer(world, "say_lst");
        Player outsider = newPlayer(world, "say_out");
        place(speaker.characterId(), world.mapId(), 1, 1);
        place(listener.characterId(), world.mapId(), 1, 2);
        place(outsider.characterId(), world.mapId(), 5, 5);

        long baseP1 = realtime(world.campaignId(), speaker.token(), null).latestSeq();
        long baseP2 = realtime(world.campaignId(), listener.token(), null).latestSeq();
        long baseP3 = realtime(world.campaignId(), outsider.token(), null).latestSeq();
        long baseHost = realtime(world.campaignId(), world.token(), null).latestSeq();

        String secret = "只有邻近的人听见_" + suffix;
        ResponseEntity<Map> said = post("/api/campaigns/" + world.campaignId() + "/actions?clientId=tab-speaker",
                body("actionType", "SAY",
                        "actorCampaignCharacterId", speaker.campaignCharacterId(),
                        "targetCampaignCharacterId", listener.campaignCharacterId(),
                        "sayText", secret), speaker.token());
        assertThat(said.getStatusCode()).as("说话应当成功：%s", said.getBody()).isEqualTo(HttpStatus.OK);
        String sayActionId = String.valueOf(data(said).get("actionId"));

        // ---------- ① 对话框（/board 气泡）：说话者、对话对象 / 听者看得到；旁人、没听见的店家看不到 ----------
        assertThat(bubbleTextOf(world, speaker.token(), speaker.campaignCharacterId()))
                .as("说话者自己的角色能看到自己头顶的气泡").isEqualTo(secret);
        assertThat(bubbleTextOf(world, listener.token(), speaker.campaignCharacterId()))
                .as("能听见的对话对象能看到气泡").isEqualTo(secret);
        assertThat(bubbleTextOf(world, outsider.token(), speaker.campaignCharacterId()))
                .as("距离远、听不见的玩家看不到气泡").isNull();
        assertThat(bubbleTextOf(world, world.token(), speaker.campaignCharacterId()))
                .as("主持人名下没有听见这句的角色，同样看不到气泡").isNull();
        Map<String, Object> outsiderBubble = characterOf(board(world, outsider.token()), speaker.campaignCharacterId());
        assertThat(outsiderBubble.get("speechBubbleRoundNo")).as("看不到气泡时回合号也为 null").isNull();

        // ---------- ② 对话记录查询：只回自己名下角色说出 / 收到（对象或听见）的对话 ----------
        assertThat(dialogueTexts(world, listener.token(), null, null)).as("对话对象能查到")
                .containsExactly(secret);
        assertThat(dialogueTexts(world, speaker.token(), null, null)).as("说话者名下的角色能查到")
                .containsExactly(secret);
        assertThat(dialogueTexts(world, outsider.token(), null, null)).as("听不见的玩家查不到").isEmpty();
        assertThat(dialogueTexts(world, world.token(), null, null)).as("主持人的名下角色没参与就查不到").isEmpty();
        assertThat(dialogueTexts(world, outsider.token(), speaker.campaignCharacterId(), null))
                .as("不能借别人名下的角色 id 查询").isEmpty();
        assertThat(dialogueTexts(world, outsider.token(), null, "邻近"))
                .as("不能借关键词探测私密对话").isEmpty();
        assertThat(dialogueTexts(world, listener.token(), listener.campaignCharacterId(), null))
                .as("按自己名下角色筛选（作为对话对象）能查到").containsExactly(secret);

        // ---------- ③ 行动流水：非参与者的行动记录里不出现 SAY 行，关键词也探不到 ----------
        assertThat(actionSayTexts(world, outsider.token(), null)).isEmpty();
        assertThat(actionSayTexts(world, world.token(), null)).isEmpty();
        assertThat(actionSayTexts(world, outsider.token(), "邻近")).isEmpty();
        assertThat(actionSayTexts(world, listener.token(), null)).containsExactly(secret);

        // ---------- ④ 实时事件：SAY 只发给有资格的操作者；其他动作仍全员广播 ----------
        assertThat(realtime(world.campaignId(), listener.token(), baseP2).events())
                .as("听者应收到 SAY 动画事件").hasSize(1);
        assertThat(castMap(realtime(world.campaignId(), listener.token(), baseP2).events().get(0).get("action"))
                .get("sayText")).isEqualTo(secret);
        assertThat(castMap(realtime(world.campaignId(), speaker.token(), baseP1).events().get(0).get("action"))
                .get("actionId")).isEqualTo(sayActionId);
        Poll outsiderAfterSay = realtime(world.campaignId(), outsider.token(), baseP3);
        assertThat(outsiderAfterSay.events()).as("听不见的玩家收不到 SAY 事件（内容不外泄）").isEmpty();
        assertThat(realtime(world.campaignId(), world.token(), baseHost).events())
                .as("主持人的名下角色没参与，收不到 SAY 事件").isEmpty();

        // 紧接着说话者移动：这是所有参与者都能看到的动画
        ResponseEntity<Map> moved = post("/api/campaigns/" + world.campaignId() + "/actions", body(
                "actionType", "MOVE", "actorCampaignCharacterId", speaker.campaignCharacterId(),
                "toRowNo", 2, "toColNo", 1,
                "pathCells", List.of(Map.of("rowNo", 2, "colNo", 1))), speaker.token());
        assertThat(moved.getStatusCode()).as("说话后移动应当成功：%s", moved.getBody()).isEqualTo(HttpStatus.OK);
        Poll outsiderAfterMove = realtime(world.campaignId(), outsider.token(), baseP3);
        assertThat(outsiderAfterMove.events()).as("非 SAY 动作仍对所有参与者广播").hasSize(1);
        assertThat(castMap(outsiderAfterMove.events().get(0).get("action")).get("actionType")).isEqualTo("MOVE");
        assertThat(realtime(world.campaignId(), outsider.token(), baseP3).events())
                .allSatisfy(event -> assertThat(castMap(event.get("action")).get("actionType")).isNotEqualTo("SAY"));
    }

    // ==================== 夹具 / 读口 ====================

    private record Player(String token, String characterId, String campaignCharacterId) {
    }

    /** 建一个在团玩家 + 他名下的一张启用玩家卡，并拉进本战役。 */
    private Player newPlayer(World world, String label) {
        String token = loginPlayer(label);
        addMember(world, userIdOf(token));
        String characterId = newPlayerCard(token, label);
        String campaignCharacterId = addCard(world, characterId);
        return new Player(token, characterId, campaignCharacterId);
    }

    private void place(World world, String characterId, int rowNo, int colNo) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, 'ON_MAP', ?, ?)",
                ("p" + UUID.randomUUID().toString().replace("-", "")).substring(0, 32),
                characterId, world.mapId(), rowNo, colNo, now, now);
    }

    private record Poll(long latestSeq, List<Map<String, Object>> events) {
    }

    @SuppressWarnings("unchecked")
    private Poll realtime(String campaignId, String token, Long afterSeq) {
        String path = "/api/campaigns/" + campaignId + "/realtime" + (afterSeq == null ? "" : "?afterSeq=" + afterSeq);
        ResponseEntity<Map> resp = get(path, token);
        assertThat(resp.getStatusCode()).as("实时事件轮询应成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> data = data(resp);
        long latest = ((Number) data.get("latestSeq")).longValue();
        List<Map<String, Object>> events = (List<Map<String, Object>>) data.get("events");
        return new Poll(latest, events == null ? List.of() : events);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> characterOf(Map<String, Object> board, String campaignCharacterId) {
        for (Map<String, Object> view : (List<Map<String, Object>>) board.get("characters")) {
            if (campaignCharacterId.equals(view.get("campaignCharacterId"))) {
                return view;
            }
        }
        throw new AssertionError("桌面里没有这个战役角色卡：" + campaignCharacterId);
    }

    private String bubbleTextOf(World world, String token, String campaignCharacterId) {
        Object value = characterOf(board(world, token), campaignCharacterId).get("speechBubbleText");
        return value == null ? null : String.valueOf(value);
    }

    private List<String> dialogueTexts(World world, String token, String characterId, String keyword) {
        StringBuilder path = new StringBuilder("/api/campaigns/" + world.campaignId() + "/dialogues?x=1");
        if (characterId != null) {
            path.append("&characterId=").append(characterId);
        }
        if (keyword != null) {
            path.append("&keyword=").append(java.net.URLEncoder.encode(keyword, java.nio.charset.StandardCharsets.UTF_8));
        }
        ResponseEntity<Map> resp = get(path.toString(), token);
        assertThat(resp.getStatusCode()).as("对话记录查询应成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return dataList(resp).stream().map(row -> String.valueOf(row.get("sayText"))).toList();
    }

    private List<String> actionSayTexts(World world, String token, String keyword) {
        String path = "/api/campaigns/" + world.campaignId() + "/actions?x=1"
                + (keyword == null ? "" : "&keyword="
                + java.net.URLEncoder.encode(keyword, java.nio.charset.StandardCharsets.UTF_8));
        ResponseEntity<Map> resp = get(path, token);
        assertThat(resp.getStatusCode()).as("行动流水查询应成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return dataList(resp).stream()
                .filter(row -> "SAY".equals(row.get("actionType")))
                .map(row -> row.get("sayText") == null ? "" : String.valueOf(row.get("sayText")))
                .toList();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> castList(Object value) {
        return (List<Map<String, Object>>) value;
    }
}
