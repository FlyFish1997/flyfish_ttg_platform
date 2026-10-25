package com.flyfish.prd;

import com.flyfish.prd.user.UserService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 39 / D28：**AI 托管与人工审核**的端到端判据（契约 {@code docs/接口契约.md} §46）。
 *
 * 用 JDK 自带 {@code com.sun.net.httpserver.HttpServer} 起一个**假 AI 中心**（不引依赖、端口 0），
 * 按 {@code docs/AI中心协议.md} 回固定回执；这样"项目侧"的整条链（组装快照 → 出站调用 →
 * 落待审 → 人审 → 执行 / 回滚）都能用真实 HTTP 跑通。
 *
 * 覆盖：
 * 1. 托管配置读写 + 权限（玩家 40300 / 匿名 40100）；
 * 2. 人格绑定（NPC 可绑、玩家卡拒绝、空串解绑）；
 * 3. 发起决策：未托管 40941、写入待审、三段式详情、**待审窗口阻塞下一次发起 40942**；
 * 4. 通过 → 执行 → 叙事消息可见；打回 → 重试 ≤3 次 → 第 4 次 40944；代打 → 已执行；
 * 5. 超时是**惰性判定**（把 deadline 改到过去 → 读队列变 SUSPENDED → 通过 40945 → 恢复）；
 * 6. 回执非法 50202；回滚只改状态与叙事可见性（ROLLED_BACK + 玩家不可见）。
 *
 * 已知覆盖缺口（交付时写进验证报告）：战斗内动作（MOVE / ATTACK / USE_ITEM）的执行路径未在本类覆盖，
 * 需要建战斗 / 参战者 / 位置三套夹具，留给独立验证补探针。
 */
class AiFlowTest extends AbstractApiTest {

    // ---------- 契约 §46.6 冻结的错误码（字面量）----------
    private static final int PARAM_INVALID = 40000;
    private static final int FORBIDDEN = 40300;
    private static final int NOT_OWNER = 40302;
    private static final int UNAUTHORIZED = 40100;
    private static final int CAMPAIGN_NOT_FOUND = 40411;
    private static final int AI_DECISION_NOT_FOUND = 40428;
    private static final int AI_DISABLED = 40941;
    private static final int AI_PENDING_BLOCKS = 40942;
    private static final int AI_DECISION_STATE_INVALID = 40943;
    private static final int AI_RETRY_EXHAUSTED = 40944;
    private static final int AI_REVIEW_TIMEOUT = 40945;
    private static final int AI_CENTER_BAD_RESPONSE = 50202;

    /** 假 AI 中心的回执模式：SAY = 正常台词；BAD = 缺字段（非法回执）。 */
    private static final AtomicReference<String> STUB_MODE = new AtomicReference<>("SAY");
    private static final AtomicReference<String> LAST_SECRET = new AtomicReference<>();
    private static final HttpServer STUB;

    private static final Pattern REQUEST_ID = Pattern.compile("\"requestId\"\\s*:\\s*\"([0-9a-zA-Z]+)\"");
    private static final Pattern ATTEMPT_NO = Pattern.compile("\"attemptNo\"\\s*:\\s*(\\d+)");

    static {
        try {
            STUB = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            STUB.createContext("/v1/decisions", exchange -> {
                LAST_SECRET.set(exchange.getRequestHeaders().getFirst("X-AI-Center-Secret"));
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Matcher idMatcher = REQUEST_ID.matcher(body);
                Matcher attemptMatcher = ATTEMPT_NO.matcher(body);
                String requestId = idMatcher.find() ? idMatcher.group(1) : "unknown";
                String attemptNo = attemptMatcher.find() ? attemptMatcher.group(1) : "1";
                String json;
                int status = 200;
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
                exchange.sendResponseHeaders(status, bytes.length);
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

    // ============================================================ 1. 托管配置

    @Test
    void hostReadsAndWritesAiConfig() {
        String shopToken = createShopAndLogin("ai_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String campaignId = campaignRow(shopId);

        Map<String, Object> initial = data(get("/api/campaigns/" + campaignId + "/ai/config", shopToken));
        assertThat(initial.get("aiEnabled")).as("默认未开启").isEqualTo(false);
        assertThat((List<?>) initial.get("rules")).isEmpty();

        Map<String, Object> body = new HashMap<>();
        body.put("aiEnabled", true);
        body.put("note", "本战役试托管");
        body.put("rules", List.of(Map.of("scopeType", "ACTION_TYPE", "scopeValue", "SAY",
                "autoApprove", false, "note", "台词仍然人审")));
        Map<String, Object> saved = data(put("/api/campaigns/" + campaignId + "/ai/config", body, shopToken));
        assertThat(saved.get("aiEnabled")).isEqualTo(true);
        assertThat((List<?>) saved.get("rules")).hasSize(1);

        Map<String, Object> reread = data(get("/api/campaigns/" + campaignId + "/ai/config", shopToken));
        assertThat(reread.get("aiEnabled")).isEqualTo(true);
        assertThat(me(shopToken)).isNotEmpty();
    }

    @Test
    void duplicateReviewRulesAreRejected() {
        String shopToken = createShopAndLogin("ai_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String campaignId = campaignRow(shopId);

        Map<String, Object> rule = Map.of("scopeType", "ACTION_TYPE", "scopeValue", "SAY",
                "autoApprove", false);
        Map<String, Object> body = new HashMap<>();
        body.put("aiEnabled", true);
        body.put("rules", List.of(rule, rule));
        // verifier F-12：重复入参撞唯一键被兜底成 500/50000；修后必须是 40000。
        assertThat(code(put("/api/campaigns/" + campaignId + "/ai/config", body, shopToken)))
                .isEqualTo(PARAM_INVALID);
    }

    @Test
    void reviewDeadlineIsExactlySixtySecondsAfterCreatedAt() {
        String shopToken = createShopAndLogin("ai_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String campaignId = campaignRow(shopId);
        String npcId = npcRow(shopId);
        enableAi(shopToken, campaignId);
        String decisionId = triggerId(shopToken, campaignId, npcId);

        // verifier F-12 诊断：created_at 与 deadline 必须由同一个 now 推出（否则前端倒计时显示 61）。
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select created_at, review_deadline_at from t_ai_decision where decision_id = ?", decisionId);
        LocalDateTime created = ((java.sql.Timestamp) rows.get(0).get("CREATED_AT")).toLocalDateTime();
        LocalDateTime deadline = ((java.sql.Timestamp) rows.get(0).get("REVIEW_DEADLINE_AT")).toLocalDateTime();
        assertThat(java.time.Duration.between(created, deadline).getSeconds()).isEqualTo(60);
    }

    @Test
    void rejectSameAttemptTwiceIsRejected() {
        String shopToken = createShopAndLogin("ai_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String campaignId = campaignRow(shopId);
        String npcId = npcRow(shopId);
        enableAi(shopToken, campaignId);
        String first = triggerId(shopToken, campaignId, npcId);

        data(post("/api/campaigns/" + campaignId + "/ai/decisions/" + first + "/reject",
                Map.of("feedback", "第一次打回"), shopToken));
        // verifier F-19：对已 REJECTED 且已有后续尝试的行再打回，必须 40000 而不是撞唯一键 500。
        assertThat(code(post("/api/campaigns/" + campaignId + "/ai/decisions/" + first + "/reject",
                Map.of("feedback", "再打一次"), shopToken))).isEqualTo(PARAM_INVALID);
    }

    @Test
    void playerAndAnonymousCannotTouchAiConfig() {
        String shopToken = createShopAndLogin("ai_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String campaignId = campaignRow(shopId);
        String playerToken = createUserAndLogin("ai_player_" + suffix, "PLAYER");

        assertThat(get("/api/campaigns/" + campaignId + "/ai/config", playerToken).getStatusCode())
                .as("玩家拿到 403").isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(get("/api/campaigns/" + campaignId + "/ai/config", null).getStatusCode())
                .as("匿名拿到 401").isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(code(get("/api/campaigns/" + campaignId + "/ai/config", playerToken))).isEqualTo(FORBIDDEN);
        assertThat(code(get("/api/campaigns/" + campaignId + "/ai/config", null))).isEqualTo(UNAUTHORIZED);
    }

    // ============================================================ 2. 人格绑定

    @Test
    void personaBindsOnlyNpcCards() {
        String shopToken = createShopAndLogin("ai_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String npcId = npcRow(shopId);
        String playerCardId = playerCardRow(shopId);

        Map<String, Object> bound = data(put("/api/characters/" + npcId + "/persona",
                Map.of("personaId", "persona-gatekeeper"), shopToken));
        assertThat(bound.get("personaId")).isEqualTo("persona-gatekeeper");
        assertThat(data(get("/api/characters/" + npcId + "/persona", shopToken)).get("personaId"))
                .isEqualTo("persona-gatekeeper");

        assertThat(code(put("/api/characters/" + playerCardId + "/persona",
                Map.of("personaId", "x"), shopToken))).as("玩家卡不可绑").isEqualTo(PARAM_INVALID);

        Map<String, Object> cleared = data(put("/api/characters/" + npcId + "/persona",
                Map.of("personaId", ""), shopToken));
        assertThat(cleared.get("personaId")).as("空串 = 解绑").isNull();

        String outsider = createShopAndLogin("ai_outsider_" + suffix);
        assertThat(code(get("/api/characters/" + npcId + "/persona", outsider)))
                .as("跨组店家不可读人格绑定").isEqualTo(NOT_OWNER);
    }

    // ============================================================ 3. 发起决策

    @Test
    void triggerRequiresAiEnabled() {
        String shopToken = createShopAndLogin("ai_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String campaignId = campaignRow(shopId);
        String npcId = npcRow(shopId);

        assertThat(code(post("/api/campaigns/" + campaignId + "/ai/decisions",
                Map.of("characterId", npcId), shopToken))).isEqualTo(AI_DISABLED);
    }

    @Test
    void triggerStoresPendingDecisionAndBlocksNextAction() {
        String shopToken = createShopAndLogin("ai_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String campaignId = campaignRow(shopId);
        String npcId = npcRow(shopId);
        enableAi(shopToken, campaignId);

        Map<String, Object> triggered = data(post("/api/campaigns/" + campaignId + "/ai/decisions",
                Map.of("characterId", npcId), shopToken));
        Map<String, Object> decision = decision(triggered);
        assertThat(decision.get("status")).isEqualTo("PENDING_REVIEW");
        assertThat(decision.get("actionType")).isEqualTo("SAY");
        assertThat(decision.get("dialogueText")).isEqualTo("守门人开口了");
        assertThat(decision.get("reviewDeadlineAt")).isNotNull();
        assertThat(triggered.get("requestPayload").toString())
                .as("请求原文（三段式第一段）应当落库")
                .contains("protocolVersion").contains("legalActions").contains("authoritySnapshot");
        assertThat(triggered.get("responsePayload").toString()).contains("守门人开口了");
        assertThat(LAST_SECRET.get()).as("出站请求带共享密钥").isEqualTo("test-secret");

        List<Map<String, Object>> pending = dataList(get(
                "/api/campaigns/" + campaignId + "/ai/decisions?status=PENDING_REVIEW", shopToken));
        assertThat(pending).hasSize(1);

        assertThat(code(post("/api/campaigns/" + campaignId + "/ai/decisions",
                Map.of("characterId", npcId), shopToken)))
                .as("前位行动未完成，后位不能行动").isEqualTo(AI_PENDING_BLOCKS);
    }

    // ============================================================ 4. 人审处置

    @Test
    void approveExecutesAndWritesNarrative() {
        String shopToken = createShopAndLogin("ai_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String campaignId = campaignRow(shopId);
        String npcId = npcRow(shopId);
        enableAi(shopToken, campaignId);
        String decisionId = triggerId(shopToken, campaignId, npcId);

        Map<String, Object> approved = data(post(
                "/api/campaigns/" + campaignId + "/ai/decisions/" + decisionId + "/approve", null, shopToken));
        assertThat(approved.get("status")).isEqualTo("EXECUTED");
        assertThat(approved.get("executionRef")).as("执行结果引用（叙事消息 ID）").isNotNull();

        List<Map<String, Object>> narrative = dataList(get(
                "/api/campaigns/" + campaignId + "/ai/narrative", shopToken));
        assertThat(narrative).hasSize(1);
        assertThat(narrative.get(0).get("content")).isEqualTo("守门人开口了");
        assertThat(narrative.get(0).get("status")).isEqualTo("VISIBLE");
    }

    @Test
    void rejectRetriesThreeTimesThenRequiresOverride() {
        String shopToken = createShopAndLogin("ai_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String campaignId = campaignRow(shopId);
        String npcId = npcRow(shopId);
        enableAi(shopToken, campaignId);
        String first = triggerId(shopToken, campaignId, npcId);

        Map<String, Object> second = data(post("/api/campaigns/" + campaignId + "/ai/decisions/"
                + first + "/reject", Map.of("feedback", "台词太硬"), shopToken));
        assertThat(second.get("attemptNo")).isEqualTo(2);
        assertThat(second.get("status")).isEqualTo("PENDING_REVIEW");
        String secondId = second.get("decisionId").toString();

        Map<String, Object> third = data(post("/api/campaigns/" + campaignId + "/ai/decisions/"
                + secondId + "/reject", Map.of("feedback", "还是太硬"), shopToken));
        assertThat(third.get("attemptNo")).isEqualTo(3);
        String thirdId = third.get("decisionId").toString();

        assertThat(code(post("/api/campaigns/" + campaignId + "/ai/decisions/" + thirdId + "/reject",
                Map.of("feedback", "再来一次"), shopToken))).as("第 4 次必须代打").isEqualTo(AI_RETRY_EXHAUSTED);

        Map<String, Object> override = data(post("/api/campaigns/" + campaignId + "/ai/decisions/"
                + thirdId + "/override", Map.of("actionType", "SAY",
                "dialogueText", "我亲自来。", "reason", "主持人代打"), shopToken));
        assertThat(override.get("status")).isEqualTo("EXECUTED");
        assertThat(override.get("dialogueText")).isEqualTo("我亲自来。");
    }

    @Test
    void timeoutIsLazyAndCanResume() {
        String shopToken = createShopAndLogin("ai_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String campaignId = campaignRow(shopId);
        String npcId = npcRow(shopId);
        enableAi(shopToken, campaignId);
        String decisionId = triggerId(shopToken, campaignId, npcId);

        jdbc.update("update t_ai_decision set review_deadline_at = ? where decision_id = ?",
                LocalDateTime.now().minusSeconds(5), decisionId);

        List<Map<String, Object>> pending = dataList(get(
                "/api/campaigns/" + campaignId + "/ai/decisions?status=PENDING_REVIEW", shopToken));
        assertThat(pending).as("过期的待审不再算待审").isEmpty();
        Map<String, Object> suspended = data(get(
                "/api/campaigns/" + campaignId + "/ai/decisions/" + decisionId, shopToken));
        assertThat(decision(suspended).get("status")).isEqualTo("SUSPENDED");

        assertThat(code(post("/api/campaigns/" + campaignId + "/ai/decisions",
                Map.of("characterId", npcId), shopToken)))
                .as("超时暂停也算「未完成」，整场仍暂停（业务规则 §18.1）").isEqualTo(AI_PENDING_BLOCKS);

        assertThat(code(post("/api/campaigns/" + campaignId + "/ai/decisions/" + decisionId + "/approve",
                null, shopToken))).isEqualTo(AI_REVIEW_TIMEOUT);

        Map<String, Object> resumed = data(post(
                "/api/campaigns/" + campaignId + "/ai/decisions/" + decisionId + "/resume", null, shopToken));
        assertThat(resumed.get("status")).isEqualTo("PENDING_REVIEW");
        assertThat(resumed.get("reviewDeadlineAt")).isNotNull();
    }

    @Test
    void badAiCenterResponseIsRejected() {
        String shopToken = createShopAndLogin("ai_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String campaignId = campaignRow(shopId);
        String npcId = npcRow(shopId);
        enableAi(shopToken, campaignId);
        STUB_MODE.set("BAD");
        try {
            assertThat(code(post("/api/campaigns/" + campaignId + "/ai/decisions",
                    Map.of("characterId", npcId), shopToken))).isEqualTo(AI_CENTER_BAD_RESPONSE);
        } finally {
            STUB_MODE.set("SAY");
        }
        List<Map<String, Object>> failed = dataList(get(
                "/api/campaigns/" + campaignId + "/ai/decisions?status=FAILED", shopToken));
        assertThat(failed).as("失败尝试也留一行（三段式可复盘）").hasSize(1);

        assertThat(code(get("/api/campaigns/" + campaignId + "/ai/decisions/" + UserService.newId(),
                shopToken))).isEqualTo(AI_DECISION_NOT_FOUND);
    }

    // ============================================================ 5. 异议与回滚

    @Test
    void rollbackHidesNarrativeAndKeepsRow() {
        String shopToken = createShopAndLogin("ai_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String campaignId = campaignRow(shopId);
        String npcId = npcRow(shopId);
        enableAi(shopToken, campaignId);
        String decisionId = triggerId(shopToken, campaignId, npcId);

        assertThat(code(post("/api/campaigns/" + campaignId + "/ai/decisions/" + decisionId + "/rollback",
                Map.of("reason", "还没执行"), shopToken))).as("未执行不能回滚").isEqualTo(AI_DECISION_STATE_INVALID);

        data(post("/api/campaigns/" + campaignId + "/ai/decisions/" + decisionId + "/approve", null, shopToken));
        Map<String, Object> rolled = data(post("/api/campaigns/" + campaignId + "/ai/decisions/"
                + decisionId + "/rollback", Map.of("reason", "玩家有异议"), shopToken));
        assertThat(rolled.get("status")).isEqualTo("ROLLED_BACK");
        assertThat(rolled.get("rollbackReason")).isEqualTo("玩家有异议");

        assertThat(dataList(get("/api/campaigns/" + campaignId + "/ai/narrative", shopToken)))
                .as("默认只返回可见消息").isEmpty();
        List<Map<String, Object>> withRolled = dataList(get(
                "/api/campaigns/" + campaignId + "/ai/narrative?includeRolledBack=true", shopToken));
        assertThat(withRolled).hasSize(1);
        assertThat(withRolled.get(0).get("status")).isEqualTo("ROLLED_BACK");
    }

    @Test
    void nonMemberCannotReadNarrative() {
        String shopToken = createShopAndLogin("ai_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String campaignId = campaignRow(shopId);
        String outsider = createShopAndLogin("ai_outsider_" + suffix);

        assertThat(code(get("/api/campaigns/" + campaignId + "/ai/narrative", outsider)))
                .as("非归属方 / 非成员不可见").isEqualTo(CAMPAIGN_NOT_FOUND);
    }

    // ============================================================ 夹具

    private Map<String, Object> me(String token) {
        return data(get("/api/users/me", token));
    }

    private String campaignRow(String shopId) {
        String id = UserService.newId();
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into t_campaign (campaign_id, campaign_name, shop_id, status, created_at, updated_at) "
                + "values (?, ?, ?, ?, ?, ?)", id, "AI 战役 " + suffix, shopId, "OPEN", now, now);
        return id;
    }

    private String npcRow(String shopId) {
        String id = UserService.newId();
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into t_character (character_id, user_id, character_kind, character_name, "
                        + "persona_id, status, created_at, updated_at) values (?, ?, 'NPC', ?, ?, 'ACTIVE', ?, ?)",
                id, shopId, "守门人 " + suffix, "persona-" + suffix, now, now);
        return id;
    }

    private String playerCardRow(String shopId) {
        String id = UserService.newId();
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into t_character (character_id, user_id, character_kind, character_name, "
                        + "status, created_at, updated_at) values (?, ?, 'PLAYER', ?, 'ACTIVE', ?, ?)",
                id, shopId, "玩家卡 " + suffix, now, now);
        return id;
    }

    private void enableAi(String shopToken, String campaignId) {
        Map<String, Object> body = new HashMap<>();
        body.put("aiEnabled", true);
        body.put("rules", List.of());
        data(put("/api/campaigns/" + campaignId + "/ai/config", body, shopToken));
    }

    private String triggerId(String shopToken, String campaignId, String npcId) {
        Map<String, Object> triggered = data(post("/api/campaigns/" + campaignId + "/ai/decisions",
                Map.of("characterId", npcId), shopToken));
        return decision(triggered).get("decisionId").toString();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> decision(Map<String, Object> detailPayload) {
        return (Map<String, Object>) detailPayload.get("decision");
    }

    private int code(ResponseEntity<Map> response) {
        Map<String, Object> body = response.getBody();
        assertThat(body).as("错误响应应当有统一包装").isNotNull();
        return Integer.parseInt(String.valueOf(body.get("code")));
    }
}
