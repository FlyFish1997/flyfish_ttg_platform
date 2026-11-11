package com.flyfish.prd;

import com.flyfish.prd.user.UserService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;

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
 * ：**AI 托管与人工审核**的端到端判据（契约 {@code docs/接口契约.md} §46）。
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

    /** 解析落库的请求原文（感知快照 / 合法动作断言用）：用 Spring 的同一份 ObjectMapper。 */
    @Autowired
    private ObjectMapper objectMapper;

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

    /** 假 AI 中心的回执模式：SAY = 正常台词；BAD = 缺字段（非法回执）；MOVE_OUT_OF_RANGE = 越界坐标。 */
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
                } else if ("MOVE_OUT_OF_RANGE".equals(STUB_MODE.get())) {
                    // 合法回执外壳 + 越界坐标：用于钉「§47.3 params 越界预校验 → 50202、不落待审行」
                    json = "{\"protocolVersion\":\"1.0\",\"requestId\":\"" + requestId
                            + "\",\"attemptNo\":" + attemptNo
                            + ",\"actionType\":\"MOVE\",\"params\":{\"row\":9999,\"col\":9999},"
                            + "\"reason\":\"故意越界\"}";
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

    // ============================================================ 6. （契约 §47.7）：Java 层守卫

    /**
     * §47.7 第 1 行：**战斗闸门**。待审决策存在时，人类发起的战斗行动与位置离场都必须 `409 / 40942`。
     *
     * 注入否证（Lead 做）：去掉 `BattleService.execute` 的 `requireClear` → 本例第一段必红；
     * 去掉 `PositionService.leave` 的 `requireClear` → 本例第二段必红。
     */
    @Test
    void pendingDecisionBlocksBattleActionAndPositionLeave() {
        String shopToken = createShopAndLogin("ai_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        AiWorld world = newAiWorld(shopToken);
        String npcId = npcRow(shopId);
        String campaignCharacterId = campaignCharacterRow(world.campaignId(), npcId);
        String battleId = startBattle(shopToken, world.campaignId(), world.mapId());
        addBattleParticipant(shopToken, battleId, campaignCharacterId);
        positionRow(npcId, world.mapId(), 1, 1);
        enableAi(shopToken, world.campaignId());
        String decisionId = triggerId(shopToken, world.campaignId(), npcId);

        ResponseEntity<Map> action = postAction(battleId, Map.of(
                "actionType", "MOVE",
                "actorCampaignCharacterId", campaignCharacterId,
                "toRowNo", 0,
                "toColNo", 0), shopToken);
        assertThat(action.getStatusCode()).as("待审窗口内人类战斗行动必须被拦")
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(code(action)).isEqualTo(AI_PENDING_BLOCKS);

        ResponseEntity<Map> leave = post("/api/characters/" + npcId + "/position/leave", null, shopToken);
        assertThat(leave.getStatusCode()).as("待审窗口内位置写入同样要拦（§47.2 批次 40 补齐）")
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(code(leave)).isEqualTo(AI_PENDING_BLOCKS);

        Map<String, Object> detail = data(get("/api/campaigns/" + world.campaignId()
                + "/ai/decisions/" + decisionId, shopToken));
        assertThat(decision(detail).get("status")).as("闸门只拦写，不改变决策状态")
                .isEqualTo("PENDING_REVIEW");
    }

    /**
     * §47.7 第 2 行：**指定 NPC 优先**。同一战役同时配 `CHARACTER`（`autoApprove = 0`）与
     * `ACTION_TYPE`（`autoApprove = 1`，覆盖同一动作类别 `SAY`）→ 发起后仍是 `PENDING_REVIEW`。
     *
     * 注入否证（Lead 做）：反转 `AiDecisionService.autoApproved` 的优先级 → 本例必红。
     */
    @Test
    void characterScopeRuleWinsOverActionTypeRule() {
        String shopToken = createShopAndLogin("ai_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String campaignId = campaignRow(shopId);
        String npcId = npcRow(shopId);

        Map<String, Object> body = new HashMap<>();
        body.put("aiEnabled", true);
        body.put("rules", List.of(
                Map.of("scopeType", "CHARACTER", "scopeValue", npcId, "autoApprove", false,
                        "note", "指定 NPC 仍需人审"),
                Map.of("scopeType", "ACTION_TYPE", "scopeValue", "SAY", "autoApprove", true,
                        "note", "同类内容默认自动通过")));
        data(put("/api/campaigns/" + campaignId + "/ai/config", body, shopToken));

        Map<String, Object> triggered = data(post("/api/campaigns/" + campaignId + "/ai/decisions",
                Map.of("characterId", npcId), shopToken));
        Map<String, Object> decision = decision(triggered);
        assertThat(decision.get("status")).as("指定 NPC 的规则优先于内容类别规则")
                .isEqualTo("PENDING_REVIEW");
        assertThat(decision.get("autoApproved")).isEqualTo(false);
    }

    /**
     * §47.3 + §47.9：回执 `params` 越界 → HTTP `502/50202`，该次尝试保持 `FAILED`、**不落待审行**。
     *
     * 用真实战斗内发起（`battleId` 非空）让 `legalActions.MOVE.allowedCells` 是真实取值范围，
     * 假 AI 中心回 `{row:9999,col:9999}`——不在范围里的坐标。
     *
     * 注入否证（Lead 做）：去掉 `AiDecisionService.validateParams` 的调用 → 本例必红
     * （HTTP 200 + `PENDING_REVIEW`）。
     */
    @Test
    void outOfRangeMoveResponseIsRejectedBeforePendingReview() {
        String shopToken = createShopAndLogin("ai_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        AiWorld world = newAiWorld(shopToken);
        String npcId = npcRow(shopId);
        String campaignCharacterId = campaignCharacterRow(world.campaignId(), npcId);
        String battleId = startBattle(shopToken, world.campaignId(), world.mapId());
        addBattleParticipant(shopToken, battleId, campaignCharacterId);
        positionRow(npcId, world.mapId(), 1, 1);
        enableAi(shopToken, world.campaignId());

        STUB_MODE.set("MOVE_OUT_OF_RANGE");
        ResponseEntity<Map> response;
        try {
            response = post("/api/campaigns/" + world.campaignId() + "/ai/decisions",
                    Map.of("characterId", npcId, "battleId", battleId), shopToken);
        } finally {
            STUB_MODE.set("SAY");
        }
        assertThat(response.getStatusCode()).as("回执 params 越界必须是 502")
                .isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(code(response)).isEqualTo(AI_CENTER_BAD_RESPONSE);

        List<Map<String, Object>> rows = jdbc.queryForList(
                "select status, action_type, response_payload from t_ai_decision"
                        + " where campaign_id = ? order by created_at desc", world.campaignId());
        assertThat(rows).as("一次尝试只留一行（FAILED）").hasSize(1);
        assertThat(rows.get(0).get("STATUS")).as("越界回执 → FAILED").isEqualTo("FAILED");
        assertThat(rows.get(0).get("ACTION_TYPE")).as("越界回执不被采纳").isNull();
        assertThat(rows.get(0).get("RESPONSE_PAYLOAD")).as("非法回执原文不落库").isNull();
        assertThat(jdbc.queryForObject(
                "select count(*) from t_ai_decision where campaign_id = ?"
                        + " and status in ('PENDING_REVIEW','SUSPENDED')", Integer.class, world.campaignId()))
                .as("不落待审行 / 不暂停").isZero();
    }

    /**
     * §47.5 F-4 遮挡：墙后格不进 `authoritySnapshot.visibleCells`，墙前格与 8 邻格仍在。
     *
     * 地图 5×5、行动者 (0,0)、墙 (2,0)：`(3,0)` / `(4,0)` 在墙后必须不可见；
     * `(0,0)` 自身格、`(1,1)` 8 邻格、`(1,0)` 墙前格恒可见；墙格 `(2,0)` 自身可见（挡路 ≠ 隐形）。
     *
     * 注入否证（Lead 做）：去掉 `AiSnapshotBuilder.visibleCells` 的 Bresenham 视线判定 → 本例必红
     * （墙后格出现在 `visibleCells` 里）。
     */
    @Test
    void visibleCellsAreBlockedByWalls() {
        String shopToken = createShopAndLogin("ai_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        AiWorld world = newAiWorld(shopToken, 5, 5);
        String npcId = npcRow(shopId);
        String battleId = startBattle(shopToken, world.campaignId(), world.mapId());
        positionRow(npcId, world.mapId(), 0, 0);
        jdbc.update("update t_map_cell set passable = 0 where map_id = ? and row_no = ? and col_no = ?",
                world.mapId(), 2, 0);
        enableAi(shopToken, world.campaignId());
        String decisionId = triggerWithBattleId(shopToken, world.campaignId(), npcId, battleId);

        Map<String, Object> detail = data(get("/api/campaigns/" + world.campaignId()
                + "/ai/decisions/" + decisionId, shopToken));
        Map<String, Object> payload = parseJson(detail.get("requestPayload").toString());
        List<Map<String, Object>> visibleCells = asMapList(asMap(payload.get("authoritySnapshot"))
                .get("visibleCells"));
        List<String> cells = visibleCells.stream()
                .map(cell -> cell.get("row") + "," + cell.get("col")).toList();
        assertThat(cells).as("自身格 / 8 邻格 / 墙前格恒可见").contains("0,0", "1,0", "1,1");
        assertThat(cells).as("墙格自身可见（挡路不等于隐形）").contains("2,0");
        assertThat(cells).as("墙后格必须被遮挡").doesNotContain("3,0", "4,0");

        Map<String, Object> wallCell = visibleCells.stream()
                .filter(cell -> "2,0".equals(cell.get("row") + "," + cell.get("col")))
                .findFirst()
                .orElseThrow();
        assertThat(wallCell.get("passable")).as("墙格 passable = 0").isEqualTo(0);
    }

    /**
     * §47.4 `targets` 收紧（Lead 2026-10-26 裁定）：`ATTACK.targets` / `USE_ITEM.targets` =
     * **本场战斗在战参战者** ∩ `knownTargets` ∩ `FIGHTABLE`。
     * 战役内但**未参战**的角色不得出现在 targets 里（给了也执行不了，会 `40413`）。
     *
     * 注入否证（Lead 做）：去掉 `fightableTargets` 的参战者过滤 → 本例必红（旁观者出现在 targets）。
     */
    @Test
    void attackTargetsExcludeCampaignCharactersOutsideTheBattle() {
        String shopToken = createShopAndLogin("ai_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        AiWorld world = newAiWorld(shopToken);
        String actorId = npcRow(shopId);        // 行动者（参战）
        String buddyId = npcRow(shopId);        // 同场参战者（应出现）
        String bystanderId = npcRow(shopId);    // 战役内、但未参战（不应出现）
        String actorCc = campaignCharacterRow(world.campaignId(), actorId);
        String buddyCc = campaignCharacterRow(world.campaignId(), buddyId);
        campaignCharacterRow(world.campaignId(), bystanderId);
        String battleId = startBattle(shopToken, world.campaignId(), world.mapId());
        addBattleParticipant(shopToken, battleId, actorCc);
        addBattleParticipant(shopToken, battleId, buddyCc);
        positionRow(actorId, world.mapId(), 1, 1);
        positionRow(buddyId, world.mapId(), 1, 2);
        positionRow(bystanderId, world.mapId(), 0, 1);
        enableAi(shopToken, world.campaignId());
        String decisionId = triggerWithBattleId(shopToken, world.campaignId(), actorId, battleId);

        Map<String, Object> detail = data(get("/api/campaigns/" + world.campaignId()
                + "/ai/decisions/" + decisionId, shopToken));
        Map<String, Object> payload = parseJson(detail.get("requestPayload").toString());
        List<String> attackTargets = asStringList(legalActionParams(payload, "ATTACK").get("targets"));
        assertThat(attackTargets).as("同场在战参战者是合法攻击目标").contains(buddyId);
        assertThat(attackTargets).as("战役内但未参战的角色不得给出").doesNotContain(bystanderId);
        List<String> useItemTargets = asStringList(legalActionParams(payload, "USE_ITEM").get("targets"));
        assertThat(useItemTargets).as("USE_ITEM 与 ATTACK 共用同一份 targets").isEqualTo(attackTargets);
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
        // （批次 95 / 契约 §88.2）本批起数值空值按 0 → 空生命即鬼魂态（除结束回合外不能行动）；
        // AI 决策的「通过 / 代打」会真的执行 SAY，所以夹具必须给生命值。
        jdbc.update("insert into t_character (character_id, user_id, character_kind, character_name, "
                        + "persona_id, status, level, health_point, max_health_point,"
                        + " stamina_point, max_stamina_point, created_at, updated_at)"
                        + " values (?, ?, 'NPC', ?, ?, 'ACTIVE', 1, 100, 100, 10, 10, ?, ?)",
                id, shopId, "守门人 " + suffix, "persona-" + suffix, now, now);
        return id;
    }

    private String playerCardRow(String shopId) {
        String id = UserService.newId();
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into t_character (character_id, user_id, character_kind, character_name, "
                        + "status, level, health_point, max_health_point, stamina_point, max_stamina_point,"
                        + " created_at, updated_at)"
                        + " values (?, ?, 'PLAYER', ?, 'ACTIVE', 1, 100, 100, 10, 10, ?, ?)",
                id, shopId, "玩家卡 " + suffix, now, now);
        return id;
    }

    private void enableAi(String shopToken, String campaignId) {
        Map<String, Object> body = new HashMap<>();
        body.put("aiEnabled", true);
        body.put("rules", List.of());
        data(put("/api/campaigns/" + campaignId + "/ai/config", body, shopToken));
    }

    // ---------- ：建战斗 / 位置闸门用例需要真实归属链（剧本 → 章节 → 书架 → 战役 → 地图）----------

    private record AiWorld(String campaignId, String mapId) {
    }

    /**
     * 一套最小「剧本 → 已发布章节 → 书架 → 战役 → 地图」夹具。
     *
     * 走真实接口而不是直接落库：战斗归属（地图必须挂在该战役剧本的章节下）与位置的战役发现
     * （地图 → 章节 → 剧本 → 战役）都依赖这条链路，直接造表会把被测判定绕过去。
     */
    private AiWorld newAiWorld(String shopToken) {
        return newAiWorld(shopToken, 3, 3);
    }

    private AiWorld newAiWorld(String shopToken, int rows, int cols) {
        String scenarioId = data(post("/api/scenarios", Map.of(
                "scenarioName", "AI 剧本 " + suffix, "scenarioSummary", "自动化测试"), shopToken))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", Map.of(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), shopToken))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, shopToken);
        post("/api/scenarios/" + scenarioId + "/publish", null, shopToken);
        String bookshelfId = data(post("/api/bookshelves",
                Map.of("bookshelfName", "AI 书架 " + suffix), shopToken))
                .get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios",
                Map.of("scenarioId", scenarioId), shopToken);
        String campaignId = data(post("/api/campaigns", Map.of(
                "campaignName", "AI 战役 " + suffix, "scenarioId", scenarioId), shopToken))
                .get("campaignId").toString();
        String mapId = data(post("/api/maps", Map.of(
                "chapterId", chapterId, "mapName", "AI 地图 " + suffix,
                "rowCount", rows, "colCount", cols, "mapType", "OUTDOOR"), shopToken))
                .get("mapId").toString();
        return new AiWorld(campaignId, mapId);
    }

    /** 战役角色卡（`T_CAMPAIGN_CHARACTER`）：直接落库造「在用 + 可战斗」的前置状态（与战斗模块夹具同法）。 */
    private String campaignCharacterRow(String campaignId, String characterId) {
        String id = UserService.newId();
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into t_campaign_character (campaign_character_id, campaign_id, character_id,"
                        + " status, combat_status, created_at, updated_at)"
                        + " values (?, ?, ?, 'ACTIVE', 'FIGHTABLE', ?, ?)",
                id, campaignId, characterId, now, now);
        return id;
    }

    /** 位置行（`T_CHARACTER_POSITION`）：直接落库造「在图中」；离场闸门只读行，不判可达性。 */
    private void positionRow(String characterId, String mapId, int rowNo, int colNo) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into t_character_position (position_id, character_id, map_id,"
                        + " row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, 'ON_MAP', ?, ?)",
                UserService.newId(), characterId, mapId, rowNo, colNo, now, now);
    }

    private String startBattle(String shopToken, String campaignId, String mapId) {
        Map<String, Object> created = data(post("/api/campaigns/" + campaignId + "/battles",
                Map.of("mapId", mapId, "randomSeed", 7), shopToken));
        return created.get("battleId").toString();
    }

    private void addBattleParticipant(String shopToken, String battleId, String campaignCharacterId) {
        data(post("/api/battles/" + battleId + "/participants",
                Map.of("campaignCharacterId", campaignCharacterId), shopToken));
    }

    private String triggerId(String shopToken, String campaignId, String npcId) {
        Map<String, Object> triggered = data(post("/api/campaigns/" + campaignId + "/ai/decisions",
                Map.of("characterId", npcId), shopToken));
        return decision(triggered).get("decisionId").toString();
    }

    /** 战斗内发起（`battleId` 非空 → 合法动作清单含战斗动作、感知快照带真实可见格）。 */
    private String triggerWithBattleId(String shopToken, String campaignId, String npcId, String battleId) {
        Map<String, Object> triggered = data(post("/api/campaigns/" + campaignId + "/ai/decisions",
                Map.of("characterId", npcId, "battleId", battleId), shopToken));
        return decision(triggered).get("decisionId").toString();
    }

    /** 落库的请求原文 → JSON 对象（感知快照 / 合法动作断言用）。 */
    private Map<String, Object> parseJson(String json) {
        try {
            return objectMapper.readValue(json, Map.class);
        } catch (RuntimeException e) {
            throw new AssertionError("请求原文不是合法 JSON：" + json, e);
        }
    }

    /** 从落库请求原文的 `legalActions` 里取某个动作的 `params`。 */
    private Map<String, Object> legalActionParams(Map<String, Object> payload, String actionType) {
        for (Map<String, Object> action : asMapList(payload.get("legalActions"))) {
            if (actionType.equals(action.get("actionType"))) {
                return asMap(action.get("params"));
            }
        }
        throw new AssertionError("请求原文里没有合法动作：" + actionType);
    }

    @SuppressWarnings("unchecked")
    private static List<String> asStringList(Object value) {
        assertThat(value).as("应当是 JSON 字符串数组").isInstanceOf(List.class);
        return ((List<Object>) value).stream().map(String::valueOf).toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        assertThat(value).as("应当是 JSON 对象").isInstanceOf(Map.class);
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asMapList(Object value) {
        assertThat(value).as("应当是 JSON 数组").isInstanceOf(List.class);
        return (List<Map<String, Object>>) value;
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
