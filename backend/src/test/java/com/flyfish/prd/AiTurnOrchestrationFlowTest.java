package com.flyfish.prd;

import com.flyfish.prd.ai.decision.CampaignAiTurnOrchestrator;
import com.flyfish.prd.aicenter.AiCenterAdminConfigDtos;
import com.flyfish.prd.aicenter.AiCenterAdminConfigService;
import com.flyfish.prd.common.ErrorCode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.ObjectMapper;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PRD-09 / PRD-10 / PRD-11：回合编排、托管指定、连续决策循环、非法重试、上限、降级、人工接管与迟到响应丢弃。
 * 使用本机 HttpServer 桩模拟 aicenter v2 响应，所有动作走真实 BattleService / 数据表。
 */
class AiTurnOrchestrationFlowTest extends AbstractCampaignActionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TOKEN = "orchestration-test-token";

    @Autowired
    CampaignAiTurnOrchestrator orchestrator;

    @Autowired
    AiCenterAdminConfigService configService;

    private record Fixture(World world, String actorCc, String actorChar, String targetCc, String targetChar,
                           String personaId) {
    }

    private String uid() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private Fixture fixture(int stamina) {
        World world = newWorld(5, 5);
        String tag = uid().substring(0, 8);
        String actorChar = newNpc(world.token(), "AI循环者", null);
        String targetChar = newNpc(world.token(), "非托管后继者", null);
        String actorCc = addCard(world, actorChar);
        String targetCc = addCard(world, targetChar);
        place(actorChar, world.mapId(), 2, 2);
        place(targetChar, world.mapId(), 4, 4);
        String ownerId = jdbc.queryForObject("select user_id from public.t_character where character_id=?", String.class, actorChar);
        String personaId = bindPersona(actorChar, ownerId, tag);
        jdbc.update("update public.t_campaign_character_snapshot set level=3, strength=3, constitution=3, spirit_attr=3, agility=2, charm=2,"
                        + " health=30, max_health=30, spirit=10, max_spirit=10, stamina=?, max_stamina=?, profession_point=10, mind=10, vision_range=5"
                        + " where campaign_character_id in (?, ?)", stamina, stamina, actorCc, targetCc);
        jdbc.update("update public.t_campaign set status='ONGOING', round_no=1 where campaign_id=?", world.campaignId());
        setTurnOrder(actorCc, 1);
        setTurnOrder(targetCc, 2);
        return new Fixture(world, actorCc, actorChar, targetCc, targetChar, personaId);
    }

    private String bindPersona(String characterId, String ownerId, String tag) {
        String worldviewId = "ow-" + tag;
        String personaId = "op-" + tag;
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_worldview (worldview_id, worldview_title, creator_id, status, ai_center_worldview_id, created_at, updated_at) values (?, ?, ?, 'ENABLED', ?, ?, ?)",
                worldviewId, "编排世界观-" + tag, ownerId, "aw-" + tag, now, now);
        jdbc.update("insert into public.t_persona (persona_id, persona_name, worldview_id, status, ai_center_persona_id, creator_id, created_at, updated_at) values (?, ?, ?, 'ENABLED', ?, ?, ?, ?)",
                personaId, "编排人格-" + tag, worldviewId, "ap-" + tag, ownerId, now, now);
        jdbc.update("update public.t_character set persona_id=? where character_id=?", personaId, characterId);
        return personaId;
    }

    private String stubUrl(StubAiCenter stub) {
        return "http://127.0.0.1:" + stub.server.getAddress().getPort();
    }

    private void configurePlatform(StubAiCenter stub) {
        configService.update(new AiCenterAdminConfigDtos.UpdateAiCenterConfigRequest(stubUrl(stub), "ai-user", TOKEN));
    }

    private void enableConfig(Fixture f) {
        ResponseEntity<Map> resp = put("/api/campaigns/" + f.world().campaignId() + "/ai/config",
                Map.of("aiEnabled", true), f.world().token());
        assertThat(resp.getStatusCode()).as("开启战役托管应成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private ResponseEntity<Map> hosting(Fixture f, String ccId, boolean enabled) {
        return put("/api/campaigns/" + f.world().campaignId() + "/characters/" + ccId + "/ai-hosting",
                Map.of("enabled", enabled), f.world().token());
    }

    private void enableHosting(Fixture f) {
        ResponseEntity<Map> resp = hosting(f, f.actorCc(), true);
        assertThat(resp.getStatusCode()).as("指定角色托管应成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private int callCount(String campaignId) {
        Integer n = jdbc.queryForObject("select count(*) from public.t_ai_action_call where campaign_id=?", Integer.class, campaignId);
        return n == null ? 0 : n;
    }

    private List<Map<String, Object>> calls(String campaignId) {
        return jdbc.queryForList("select * from public.t_ai_action_call where campaign_id=? order by created_at, call_id", campaignId);
    }

    private boolean hosted(String ccId) {
        return Integer.valueOf(1).equals(jdbc.queryForObject("select ai_hosted from public.t_campaign_character where campaign_character_id=?", Integer.class, ccId));
    }

    private void await(String label, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(30);
        }
        assertThat(condition.getAsBoolean()).as(label).isTrue();
    }

    // ==================== PRD-09 条件与指定校验 ====================

    @Test
    void hostingValidationAndStartConditionsBlockWithoutCallingAiCenter() throws Exception {
        try (StubAiCenter stub = new StubAiCenter((req, idx) -> okBody(req, "end_turn", "{}"))) {
            configurePlatform(stub);
            Fixture f = fixture(10);

            // 未开启战役托管
            assertThat(orchestrator.tryStart(f.world().campaignId(), f.actorCc()).started()).isFalse();
            assertThat(orchestrator.tryStart(f.world().campaignId(), f.actorCc()).reason()).contains("未开启");
            enableConfig(f);

            // 无有效人格的 NPC：端点拒绝并给出可读原因
            String badChar = newNpc(f.world().token(), "无人格NPC", null);
            String badCc = addCard(f.world(), badChar);
            place(badChar, f.world().mapId(), 1, 1);
            ResponseEntity<Map> badResp = hosting(f, badCc, true);
            assertThat(codeOf(badResp)).isEqualTo(ErrorCode.PARAM_INVALID.code());
            assertThat(String.valueOf(badResp.getBody().get("message"))).contains("人格");

            // 固定物建筑拒绝
            String fixedChar = newFixedBuildingCard(f.world().token(), "AI固定物");
            String fixedCc = addCard(f.world(), fixedChar);
            ResponseEntity<Map> fixedResp = hosting(f, fixedCc, true);
            assertThat(codeOf(fixedResp)).isEqualTo(ErrorCode.PARAM_INVALID.code());
            assertThat(String.valueOf(fixedResp.getBody().get("message"))).contains("固定物");

            // 别的店家不能操作指定
            String otherToken = createShopAndLogin("it_ai_other_shop_" + suffix);
            ResponseEntity<Map> forbidden = put("/api/campaigns/" + f.world().campaignId() + "/characters/" + f.actorCc() + "/ai-hosting",
                    Map.of("enabled", true), otherToken);
            assertThat(codeOf(forbidden)).isEqualTo(ErrorCode.NOT_OWNER.code());

            // 直接写托管位，逐项验证发起条件均不发请求
            jdbc.update("update public.t_campaign_character set ai_hosted=1 where campaign_character_id=?", f.actorCc());
            jdbc.update("update public.t_campaign set status='PAUSED' where campaign_id=?", f.world().campaignId());
            assertThat(orchestrator.tryStart(f.world().campaignId(), f.actorCc()).reason()).contains("暂停");
            jdbc.update("update public.t_campaign set status='COMPLETED' where campaign_id=?", f.world().campaignId());
            assertThat(orchestrator.tryStart(f.world().campaignId(), f.actorCc()).reason()).contains("结束");
            jdbc.update("update public.t_campaign set status='ONGOING' where campaign_id=?", f.world().campaignId());

            // 非当前行动者
            setTurnOrder(f.actorCc(), 3);
            setTurnOrder(f.targetCc(), 1);
            assertThat(orchestrator.tryStart(f.world().campaignId(), f.actorCc()).reason()).contains("不是当前行动者");
            setTurnOrder(f.actorCc(), 1);
            setTurnOrder(f.targetCc(), 2);

            // 人格停用不发起
            jdbc.update("update public.t_persona set status='DISABLED' where persona_id=?", f.personaId());
            assertThat(orchestrator.tryStart(f.world().campaignId(), f.actorCc()).reason()).contains("未启用");
            jdbc.update("update public.t_persona set status='ENABLED' where persona_id=?", f.personaId());

            // 未指定托管
            jdbc.update("update public.t_campaign_character set ai_hosted=0 where campaign_character_id=?", f.actorCc());
            assertThat(orchestrator.tryStart(f.world().campaignId(), f.actorCc()).reason()).contains("未被指定");

            assertThat(stub.requests).isEmpty();
            assertThat(callCount(f.world().campaignId())).isZero();
        }
    }

    // ==================== PRD-10 正常循环 ====================

    @Test
    void loopRefreshesContextIncrementsStepAndStopsAfterEndTurn() throws Exception {
        try (StubAiCenter stub = new StubAiCenter((req, idx) -> idx == 0
                ? okBody(req, "explore", "{}") : okBody(req, "end_turn", "{}"))) {
            configurePlatform(stub);
            Fixture f = fixture(10);
            enableConfig(f);
            enableHosting(f);

            await("两次调用完成", () -> callCount(f.world().campaignId()) == 2 && !orchestrator.isRunning(f.world().campaignId()));
            assertThat(stub.requests).hasSize(2);
            Map<String, Object> first = stub.requests.get(0);
            assertThat(first.get("protocolVersion")).isEqualTo("2.0");
            assertThat(first.get("campaignId")).isEqualTo(f.world().campaignId());
            assertThat(first.get("roundNo")).isEqualTo(1);
            assertThat(first.get("stepNo")).isEqualTo(1);
            assertThat(first.get("feedback")).isNull();
            @SuppressWarnings("unchecked")
            Map<String, Object> npc = (Map<String, Object>) first.get("npc");
            assertThat(npc.get("personaId")).isEqualTo("ap-" + f.personaId().substring(3));
            assertThat(npc.get("characterName")).isEqualTo("AI循环者_" + suffix);
            @SuppressWarnings("unchecked")
            Map<String, Object> tools = (Map<String, Object>) ((List<Object>) first.get("tools")).stream()
                    .collect(java.util.stream.Collectors.toMap(t -> ((Map<?, ?>) ((Map<?, ?>) t).get("function")).get("name"), t -> t,
                            (a, b) -> a, LinkedHashMap::new));
            assertThat(tools.keySet()).contains("move", "dialogue", "explore", "end_turn");
            @SuppressWarnings("unchecked")
            Map<String, Object> state = (Map<String, Object>) first.get("state");
            assertThat(state.get("explored")).isEqualTo(false);
            @SuppressWarnings("unchecked")
            Map<String, Object> state2 = (Map<String, Object>) stub.requests.get(1).get("state");
            assertThat(stub.requests.get(1).get("stepNo")).isEqualTo(2);
            assertThat(state2.get("explored")).isEqualTo(true);
            @SuppressWarnings("unchecked")
            Map<String, Object> history2 = (Map<String, Object>) stub.requests.get(1).get("history");
            assertThat(String.valueOf(history2.get("actions"))).contains("探索了地图");
            assertThat(stub.authHeaders).containsOnly("Bearer " + TOKEN);

            List<Map<String, Object>> rows = calls(f.world().campaignId());
            assertThat(rows).hasSize(2);
            assertThat(rows.get(0).get("STATUS")).isEqualTo("EXECUTED");
            assertThat(rows.get(0).get("TOOL_NAME")).isEqualTo("explore");
            assertThat(rows.get(0).get("STEP_NO")).isEqualTo(1);
            assertThat(rows.get(0).get("ACTION_ID")).isNotNull();
            assertThat(rows.get(1).get("STATUS")).isEqualTo("EXECUTED");
            assertThat(rows.get(1).get("TOOL_NAME")).isEqualTo("end_turn");
            assertThat(rows.get(1).get("STEP_NO")).isEqualTo(2);
            List<String> actionTypes = jdbc.queryForList("select action_type from public.t_campaign_action where campaign_id=? order by created_at, action_id", String.class, f.world().campaignId());
            assertThat(actionTypes).containsExactly("EXPLORE", "END_TURN");
            assertThat(hosted(f.actorCc())).isTrue();
            assertThat(jdbc.queryForObject("select ai_enabled from public.t_ai_campaign_config where campaign_id=?", Integer.class, f.world().campaignId())).isEqualTo(1);
        }
    }

    // ==================== PRD-10 非法重试与降级 ====================

    @Test
    void illegalActionRetriesThreeTimesWithFeedbackThenDegradesOnlyCurrentCharacter() throws Exception {
        try (StubAiCenter stub = new StubAiCenter((req, idx) -> okBody(req, "move", "{\"toRowNo\":99,\"toColNo\":99}"))) {
            configurePlatform(stub);
            Fixture f = fixture(10);
            // 另一个角色也被指定托管，降级不应清除它
            jdbc.update("update public.t_campaign_character set ai_hosted=1 where campaign_character_id=?", f.targetCc());
            enableConfig(f);
            enableHosting(f);

            await("三次非法尝试后降级", () -> callCount(f.world().campaignId()) == 3 && !orchestrator.isRunning(f.world().campaignId()));
            assertThat(stub.requests).hasSize(3);
            for (Map<String, Object> req : stub.requests) {
                assertThat(req.get("stepNo")).isEqualTo(1);
            }
            assertThat(stub.requests.get(0).get("feedback")).isNull();
            for (int i = 1; i < 3; i++) {
                @SuppressWarnings("unchecked")
                Map<String, Object> fb = (Map<String, Object>) stub.requests.get(i).get("feedback");
                assertThat(fb.get("rejectedTool")).isEqualTo("move");
                assertThat(String.valueOf(fb.get("reason"))).isNotBlank();
            }
            List<Map<String, Object>> rows = calls(f.world().campaignId());
            assertThat(rows).extracting(r -> r.get("STATUS")).containsExactly("REJECTED", "REJECTED", "FAILED");
            assertThat(rows).extracting(r -> r.get("ATTEMPT_NO")).containsExactly(1, 2, 3);
            assertThat(rows).extracting(r -> r.get("STEP_NO")).containsExactly(1, 1, 1);
            assertThat(String.valueOf(rows.get(2).get("FAILURE_REASON"))).contains("ILLEGAL_ACTION_RETRIES_EXHAUSTED");
            for (Map<String, Object> row : rows) {
                assertThat(String.valueOf(row.get("REJECT_REASON"))).isNotBlank();
            }
            assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action where campaign_id=?", Integer.class, f.world().campaignId())).isZero();
            assertThat(jdbc.queryForObject("select row_no from public.t_character_position where character_id=?", Integer.class, f.actorChar())).isEqualTo(2);
            assertThat(jdbc.queryForObject("select stamina from public.t_campaign_character_snapshot where campaign_character_id=?", Integer.class, f.actorCc())).isEqualTo(10);
            assertThat(hosted(f.actorCc())).isFalse();
            assertThat(hosted(f.targetCc())).isTrue();
            assertThat(jdbc.queryForObject("select ai_enabled from public.t_ai_campaign_config where campaign_id=?", Integer.class, f.world().campaignId())).isEqualTo(1);
        }
    }

    @Test
    void remoteModelFailureDegradesAndClearsOnlyHostingNotCampaignSwitch() throws Exception {
        try (StubAiCenter stub = new StubAiCenter((req, idx) -> "{\"code\":50200,\"message\":\"模型调用失败\",\"data\":null}")) {
            configurePlatform(stub);
            Fixture f = fixture(10);
            jdbc.update("update public.t_campaign_character set ai_hosted=1 where campaign_character_id=?", f.targetCc());
            enableConfig(f);
            enableHosting(f);

            await("远端失败降级", () -> callCount(f.world().campaignId()) == 1 && !orchestrator.isRunning(f.world().campaignId()));
            assertThat(stub.requests).hasSize(1);
            Map<String, Object> row = calls(f.world().campaignId()).get(0);
            assertThat(row.get("STATUS")).isEqualTo("FAILED");
            assertThat(String.valueOf(row.get("FAILURE_REASON"))).contains("BAD_RESPONSE").contains("模型调用失败");
            assertThat(hosted(f.actorCc())).isFalse();
            assertThat(hosted(f.targetCc())).isTrue();
            assertThat(jdbc.queryForObject("select ai_enabled from public.t_ai_campaign_config where campaign_id=?", Integer.class, f.world().campaignId())).isEqualTo(1);
            assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action where campaign_id=?", Integer.class, f.world().campaignId())).isZero();
        }
    }

    // ==================== 人工接管与迟到响应 ====================

    @Test
    void manualHostActionCancelsLoopAndLateResponseIsAbandonedNotExecuted() throws Exception {
        CountDownLatch arrived = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (StubAiCenter stub = new StubAiCenter((req, idx) -> okBody(req, "move", "{\"toRowNo\":1,\"toColNo\":1}"))) {
            stub.arrived = arrived;
            stub.release = release;
            configurePlatform(stub);
            Fixture f = fixture(10);
            enableConfig(f);
            enableHosting(f);
            assertThat(arrived.await(5, TimeUnit.SECONDS)).as("AI 请求应到达桩").isTrue();

            // 主持人在 AI 在途时手动操作该角色（真实人类行动端点）
            ResponseEntity<Map> human = post("/api/campaigns/" + f.world().campaignId() + "/actions",
                    Map.of("actionType", "EXPLORE", "actorCampaignCharacterId", f.actorCc()), f.world().token());
            assertThat(human.getStatusCode()).as("主持人手动操作应成功：%s", human.getBody()).isEqualTo(HttpStatus.OK);
            await("人工操作清除托管", () -> !hosted(f.actorCc()));
            release.countDown();

            await("迟到响应标作废", () -> callCount(f.world().campaignId()) == 1
                    && "ABANDONED".equals(calls(f.world().campaignId()).get(0).get("STATUS"))
                    && !orchestrator.isRunning(f.world().campaignId()));
            assertThat(stub.requests).hasSize(1);
            List<String> types = jdbc.queryForList("select action_type from public.t_campaign_action where campaign_id=? order by created_at, action_id", String.class, f.world().campaignId());
            assertThat(types).containsExactly("EXPLORE");
            assertThat(jdbc.queryForObject("select row_no from public.t_character_position where character_id=?", Integer.class, f.actorChar())).isEqualTo(2);
            assertThat(hosted(f.actorCc())).isFalse();
        }
    }

    @Test
    void hostingDisabledStopsFurtherRequestsAndAbandonsInflight() throws Exception {
        CountDownLatch arrived = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (StubAiCenter stub = new StubAiCenter((req, idx) -> okBody(req, "move", "{\"toRowNo\":1,\"toColNo\":1}"))) {
            stub.arrived = arrived;
            stub.release = release;
            configurePlatform(stub);
            Fixture f = fixture(10);
            enableConfig(f);
            enableHosting(f);
            assertThat(arrived.await(5, TimeUnit.SECONDS)).isTrue();
            ResponseEntity<Map> disabled = hosting(f, f.actorCc(), false);
            assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.OK);
            release.countDown();
            await("禁用后响应作废", () -> callCount(f.world().campaignId()) == 1
                    && "ABANDONED".equals(calls(f.world().campaignId()).get(0).get("STATUS"))
                    && !orchestrator.isRunning(f.world().campaignId()));
            assertThat(stub.requests).hasSize(1);
            assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action where campaign_id=?", Integer.class, f.world().campaignId())).isZero();
            // 主持人取消托管导致迟到响应 ABANDONED：桌面不得把它显示成 AI 降级失败原因。
            ResponseEntity<Map> boardResp = get("/api/campaigns/" + f.world().campaignId() + "/board", f.world().token());
            assertThat(boardResp.getStatusCode()).isEqualTo(HttpStatus.OK);
            @SuppressWarnings("unchecked")
            Map<String, Object> boardData = (Map<String, Object>) boardResp.getBody().get("data");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> boardChars = (List<Map<String, Object>>) boardData.get("characters");
            Map<String, Object> actorRow = boardChars.stream()
                    .filter(c -> f.actorCc().equals(c.get("campaignCharacterId")))
                    .findFirst().orElseThrow();
            assertThat(actorRow.get("aiHosted")).isEqualTo(0);
            assertThat(actorRow.get("aiFailureReason")).isNull();
        }
    }

    // ==================== 20 个动作上限 ====================

    @Test
    void twentiethNonEndActionDegradesWithoutTwentyFirstRequest() throws Exception {
        try (StubAiCenter stub = new StubAiCenter((req, idx) -> idx % 2 == 0
                ? okBody(req, "move", "{\"toRowNo\":2,\"toColNo\":3}")
                : okBody(req, "move", "{\"toRowNo\":2,\"toColNo\":2}"))) {
            configurePlatform(stub);
            Fixture f = fixture(100);
            enableConfig(f);
            enableHosting(f);

            await("二十个动作后降级", () -> callCount(f.world().campaignId()) == 20 && !orchestrator.isRunning(f.world().campaignId()));
            Thread.sleep(150);
            assertThat(stub.requests).as("不得发出第 21 个请求").hasSize(20);
            List<Map<String, Object>> rows = calls(f.world().campaignId());
            assertThat(rows).hasSize(20);
            assertThat(rows).allMatch(r -> "EXECUTED".equals(r.get("STATUS")));
            assertThat(rows).extracting(r -> r.get("STEP_NO")).containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20);
            assertThat(String.valueOf(rows.get(19).get("FAILURE_REASON"))).contains("MAX_ACTIONS_REACHED");
            assertThat(hosted(f.actorCc())).isFalse();
            assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action where campaign_id=? and action_type='MOVE'", Integer.class, f.world().campaignId())).isEqualTo(20);
            assertThat(jdbc.queryForObject("select row_no from public.t_character_position where character_id=?", Integer.class, f.actorChar())).isEqualTo(2);
            assertThat(jdbc.queryForObject("select col_no from public.t_character_position where character_id=?", Integer.class, f.actorChar())).isEqualTo(2);
        }
    }

    @Test
    void endTurnAsTwentiethActionEndsNormallyWithoutDegrade() throws Exception {
        try (StubAiCenter stub = new StubAiCenter((req, idx) -> {
            if (idx >= 19) {
                return okBody(req, "end_turn", "{}");
            }
            return idx % 2 == 0
                    ? okBody(req, "move", "{\"toRowNo\":2,\"toColNo\":3}")
                    : okBody(req, "move", "{\"toRowNo\":2,\"toColNo\":2}");
        })) {
            configurePlatform(stub);
            Fixture f = fixture(100);
            enableConfig(f);
            enableHosting(f);
            await("第 20 个动作为结束回合", () -> callCount(f.world().campaignId()) == 20 && !orchestrator.isRunning(f.world().campaignId()));
            List<Map<String, Object>> rows = calls(f.world().campaignId());
            assertThat(rows).hasSize(20);
            assertThat(rows.get(19).get("STATUS")).isEqualTo("EXECUTED");
            assertThat(rows.get(19).get("TOOL_NAME")).isEqualTo("end_turn");
            assertThat(rows.get(19).get("FAILURE_REASON")).isNull();
            assertThat(hosted(f.actorCc())).as("正常结束回合不清除托管").isTrue();
            assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action where campaign_id=? and action_type='END_TURN'", Integer.class, f.world().campaignId())).isEqualTo(1);
        }
    }

    // ==================== PRD-11 旧链路下线 ====================

    @Test
    void legacyReviewEndpointsAreGoneAndOldPendingRowNoLongerBlocksActions() {
        Fixture f = fixture(10);
        // 旧审核端点全部下线（404 / 405，而非 2xx）
        for (String path : List.of("/api/campaigns/" + f.world().campaignId() + "/ai/decisions",
                "/api/campaigns/" + f.world().campaignId() + "/ai/narrative")) {
            ResponseEntity<Map> resp = get(path, f.world().token());
            assertThat(resp.getStatusCode().is2xxSuccessful()).as("旧端点应下线：" + path).isFalse();
        }
        ResponseEntity<Map> trigger = post("/api/campaigns/" + f.world().campaignId() + "/ai/decisions",
                Map.of("characterId", f.actorChar()), f.world().token());
        assertThat(trigger.getStatusCode().is2xxSuccessful()).isFalse();

        // 遗留 PENDING_REVIEW 旧决策不再冻结任何行动（旧待审闸门已移除）
        jdbc.update("insert into public.t_ai_decision (decision_id, request_id, attempt_no, campaign_id, character_id, persona_id, round_no, status, created_at, updated_at) "
                        + "values (?, ?, 1, ?, ?, ?, 1, 'PENDING_REVIEW', current_timestamp, current_timestamp)",
                uid(), uid(), f.world().campaignId(), f.actorChar(), f.personaId());
        ResponseEntity<Map> human = post("/api/campaigns/" + f.world().campaignId() + "/actions",
                Map.of("actionType", "EXPLORE", "actorCampaignCharacterId", f.actorCc()), f.world().token());
        assertThat(human.getStatusCode()).as("旧待审不得再阻断动作：%s", human.getBody()).isEqualTo(HttpStatus.OK);
        // 新流程不写旧叙事表
        assertThat(jdbc.queryForObject("select count(*) from public.t_ai_narrative_message where campaign_id=?", Integer.class, f.world().campaignId())).isZero();
    }

    // ==================== 桩与工具 ====================

    private static String okBody(Map<String, Object> req, String toolName, String argumentsJson) {
        String requestId = String.valueOf(req.get("requestId"));
        return "{\"code\":0,\"message\":\"OK\",\"data\":{\"protocolVersion\":\"2.0\",\"requestId\":\""
                + requestId + "\",\"toolName\":\"" + toolName + "\",\"arguments\":" + argumentsJson + "}}";
    }

    @SuppressWarnings("unchecked")
    private Integer codeOf(ResponseEntity<Map> resp) {
        Object code = resp.getBody() == null ? null : resp.getBody().get("code");
        return code instanceof Number n ? n.intValue() : null;
    }

    private final class StubAiCenter implements AutoCloseable {
        final HttpServer server;
        final List<Map<String, Object>> requests = new CopyOnWriteArrayList<>();
        final List<String> authHeaders = new CopyOnWriteArrayList<>();
        final AtomicInteger counter = new AtomicInteger();
        final java.util.function.BiFunction<Map<String, Object>, Integer, String> responder;
        volatile CountDownLatch arrived;
        volatile CountDownLatch release;

        StubAiCenter(java.util.function.BiFunction<Map<String, Object>, Integer, String> responder) throws Exception {
            this.responder = responder;
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v2/decisions", exchange -> {
                byte[] raw = exchange.getRequestBody().readAllBytes();
                Map<String, Object> req = MAPPER.readValue(new String(raw, StandardCharsets.UTF_8), Map.class);
                requests.add(req);
                authHeaders.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
                int idx = counter.getAndIncrement();
                CountDownLatch a = arrived;
                if (a != null) {
                    a.countDown();
                }
                CountDownLatch r = release;
                if (r != null) {
                    try {
                        r.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                byte[] bytes = responder.apply(req, idx).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            });
            server.start();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
