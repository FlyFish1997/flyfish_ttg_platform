package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AI 托管的**非战斗决策**（契约 §46 / §47 / §58）：{@code AiFlowTest} 被删后补回仍存在的链路。
 *
 * <p>战斗动作接口已删，托管决策只剩战斗外清单（SAY / NARRATE / END_TURN）。本类用 JDK 自带
 * {@code com.sun.net.httpserver.HttpServer} 起一个**假 AI 中心**（端口 0，不引依赖），
 * 覆盖：非战斗「创建（PENDING_REVIEW）→ 审核通过（EXECUTED）→ 叙事消息」以及
 * 「未开启托管 40941 / NPC 未绑定人格 40000」两条前置闸门。
 *
 * <p>若 Lead 把「非战斗决策执行」进一步改成写战役层动作流水，只需在
 * {@link #nonBattleDecisionCreatedApprovedAndExecuted()} 里追加 T_CAMPAIGN_ACTION 断言；
 * 当前源码的 SAY 执行走叙事消息通道（{@code writeNarrative}），本类按现状断言。
 */
class AiCampaignDecisionFlowTest extends AbstractCampaignActionTest {

    private static final AtomicReference<String> STUB_MODE = new AtomicReference<>("SAY");
    private static final HttpServer STUB;
    private static final Pattern REQUEST_ID = Pattern.compile("\"requestId\"\\s*:\\s*\"([0-9a-zA-Z]+)\"");
    private static final Pattern ATTEMPT_NO = Pattern.compile("\"attemptNo\"\\s*:\\s*(\\d+)");

    static {
        try {
            STUB = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            STUB.createContext("/v1/decisions", exchange -> {
                String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Matcher idMatcher = REQUEST_ID.matcher(requestBody);
                Matcher attemptMatcher = ATTEMPT_NO.matcher(requestBody);
                String requestId = idMatcher.find() ? idMatcher.group(1) : "unknown";
                String attemptNo = attemptMatcher.find() ? attemptMatcher.group(1) : "1";
                String json;
                if ("BAD".equals(STUB_MODE.get())) {
                    json = "{\"protocolVersion\":\"1.0\"}";
                } else {
                    json = "{\"protocolVersion\":\"1.0\",\"requestId\":\"" + requestId
                            + "\",\"attemptNo\":" + attemptNo
                            + ",\"actionType\":\"SAY\",\"params\":{},"
                            + "\"dialogueText\":\"守门人开口了\",\"reason\":\"按岗位规矩喝止\","
                            + "\"confidence\":0.8}";
                }
                byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            });
            STUB.start();
        } catch (IOException e) {
            throw new IllegalStateException("假 AI 中心启动失败", e);
        }
    }

    @DynamicPropertySource
    static void aiCenterProperties(DynamicPropertyRegistry registry) {
        registry.add("app.ai-center.enabled", () -> true);
        registry.add("app.ai-center.base-url", () -> "http://127.0.0.1:" + STUB.getAddress().getPort());
        registry.add("app.ai-center.shared-secret", () -> "test-secret");
        registry.add("app.ai-center.decision-timeout-ms", () -> 2000);
    }

    @Test
    @DisplayName("非战斗决策：创建 → PENDING_REVIEW → 审核通过 → EXECUTED + 叙事可见（契约 §46.4 / §58）")
    void nonBattleDecisionCreatedApprovedAndExecuted() {
        World world = newWorld();
        String npcCard = newPersonaNpc(world);
        enableAi(world);

        ResponseEntity<Map> triggered = post("/api/campaigns/" + world.campaignId() + "/ai/decisions",
                Map.of("characterId", npcCard), world.token());
        assertThat(triggered.getStatusCode()).as("发起非战斗决策应当成功：%s", triggered.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> detail = data(triggered);
        Map<String, Object> decision = castMap(detail.get("decision"));
        String decisionId = decision.get("decisionId").toString();
        assertThat(decision.get("status")).as("落待审").isEqualTo("PENDING_REVIEW");
        assertThat(decision.get("actionType")).isEqualTo("SAY");
        assertThat(decision.get("dialogueText")).isEqualTo("守门人开口了");
        assertThat(decision.get("battleId")).as("非战斗决策没有 battleId").isNull();
        assertThat(decision.get("reviewDeadlineAt")).isNotNull();
        assertThat(detail.get("requestPayload").toString())
                .as("三段式第一段（请求原文）落库")
                .contains("legalActions").contains("SAY");

        List<Map<String, Object>> pending = dataList(get(
                "/api/campaigns/" + world.campaignId() + "/ai/decisions?status=PENDING_REVIEW", world.token()));
        assertThat(pending).hasSize(1);

        // 待审窗口阻塞下一次发起（40942）
        assertCode(post("/api/campaigns/" + world.campaignId() + "/ai/decisions",
                        Map.of("characterId", npcCard), world.token()),
                HttpStatus.CONFLICT, ErrorCode.AI_PENDING_BLOCKS);

        ResponseEntity<Map> approved = post("/api/campaigns/" + world.campaignId()
                + "/ai/decisions/" + decisionId + "/approve", null, world.token());
        assertThat(approved.getStatusCode()).as("审核通过应当成功：%s", approved.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> executed = data(approved);
        assertThat(executed.get("status")).isEqualTo("EXECUTED");
        assertThat(executed.get("executionRef")).as("执行结果引用（叙事消息 ID）").isNotNull();

        List<Map<String, Object>> narrative = dataList(get(
                "/api/campaigns/" + world.campaignId() + "/ai/narrative", world.token()));
        assertThat(narrative).hasSize(1);
        assertThat(narrative.get(0).get("content")).isEqualTo("守门人开口了");
        assertThat(narrative.get(0).get("status")).isEqualTo("VISIBLE");
        assertThat(narrative.get(0).get("decisionId")).isEqualTo(decisionId);
        assertThat(narrative.get(0).get("messageId")).as("执行结果引用 = 叙事消息 ID")
                .isEqualTo(executed.get("executionRef"));
    }

    @Test
    @DisplayName("非战斗决策前置：未开启托管 40941；NPC 未绑定人格 40000（契约 §46.4）")
    void nonBattleDecisionRequiresAiEnabledAndPersona() {
        World world = newWorld();
        String npcCard = newNpc(world.token(), "未托管NPC");   // 新建 NPC 的 persona_id 为空

        assertCode(post("/api/campaigns/" + world.campaignId() + "/ai/decisions",
                        Map.of("characterId", npcCard), world.token()),
                HttpStatus.CONFLICT, ErrorCode.AI_DISABLED);

        enableAi(world);
        assertCode(post("/api/campaigns/" + world.campaignId() + "/ai/decisions",
                        Map.of("characterId", npcCard), world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
    }

    // ---------- 夹具 ----------

    /** 建 NPC + 绑定人格（personaId 为空时 trigger 直接 40000，AI 中心根本不会被调用）。 */
    private String newPersonaNpc(World world) {
        String characterId = newNpc(world.token(), "守门人");
        // 决策协议 v2.0：角色卡绑定本地 T_PERSONA.persona_id；发往 AI 中心的人格 ID 取 ai_center_persona_id。
        String ownerId = jdbc.queryForObject(
                "select user_id from public.t_character where character_id = ?", String.class, characterId);
        String worldviewId = "aiw-" + suffix;
        String personaId = "aip-" + suffix;
        jdbc.update("insert into public.t_worldview (worldview_id, worldview_title, creator_id, status, ai_center_worldview_id, created_at, updated_at) "
                        + "values (?, ?, ?, 'ENABLED', ?, current_timestamp, current_timestamp)",
                worldviewId, "AI 决策用世界观-" + suffix, ownerId, "aiw-ext-" + suffix);
        jdbc.update("insert into public.t_persona (persona_id, persona_name, worldview_id, status, ai_center_persona_id, creator_id, created_at, updated_at) "
                        + "values (?, ?, ?, 'ENABLED', ?, ?, current_timestamp, current_timestamp)",
                personaId, "AI 决策用人格-" + suffix, worldviewId, "aip-ext-" + suffix, ownerId);
        setChar(characterId, "persona_id", personaId);
        return characterId;
    }

    /** 开启托管：PUT /api/campaigns/{id}/ai/config（整体替换，规则为空 = 全部人工审核）。 */
    private void enableAi(World world) {
        ResponseEntity<Map> resp = put("/api/campaigns/" + world.campaignId() + "/ai/config",
                body("aiEnabled", true, "rules", List.of()), world.token());
        assertThat(resp.getStatusCode()).as("开启 AI 托管应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
    }
}
