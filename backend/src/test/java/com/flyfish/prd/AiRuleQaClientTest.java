package com.flyfish.prd;

import com.flyfish.prd.aicenter.AiCenterAdminConfigService;
import com.flyfish.prd.aicenter.AiRuleQaClient;
import com.flyfish.prd.aicenter.AiRuleQaClient.Book;
import com.flyfish.prd.aicenter.AiRuleQaClient.CallRequest;
import com.flyfish.prd.aicenter.AiRuleQaClient.CallResult;
import com.flyfish.prd.aicenter.AiRuleQaClient.Chunk;
import com.flyfish.prd.aicenter.AiRuleQaClient.Outcome;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 规则问答协议 v1.0 出站客户端的纯 HTTP 契约测试：不启动 Spring，用本机 JDK HttpServer 桩。
 * 覆盖请求形状、Bearer、每次新 requestId、严格响应校验、失败分类、超时与信息不泄露。
 */
class AiRuleQaClientTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TOKEN = "aic_rule_qa_client_secret_token_8877";
    private static final String QUESTION = "角色死亡后，他身上的装备会去哪里？";
    private static final String CHUNK_TEXT = "【第六卷 战斗与行动 / 第五章 生命归零、鬼魂态与复活 / 鬼魂态行动限制】\n只可以执行结束回合。";

    @Test
    void successSendsPostV2RuleQaWithBearerAndFreshRequestShape() throws Exception {
        AtomicReference<String> seenMethod = new AtomicReference<>();
        AtomicReference<String> seenPath = new AtomicReference<>();
        AtomicReference<String> seenAuth = new AtomicReference<>();
        AtomicReference<String> seenContentType = new AtomicReference<>();
        AtomicReference<String> seenBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/rule-qa", exchange -> {
            String raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String, Object> parsed = MAPPER.readValue(raw, Map.class);
            seenMethod.set(exchange.getRequestMethod());
            seenPath.set(exchange.getRequestURI().getPath());
            seenAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            seenContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            seenBody.set(raw);
            writeJson(exchange, 200, okBody(String.valueOf(parsed.get("requestId")), true,
                    "角色死亡后，其物品留在原处。", List.of("RB-06-05"), List.of()));
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            CallResult result = client(baseUrl, 3000L).ask(sampleRequest());

            assertThat(result.success()).isTrue();
            assertThat(result.outcome()).isEqualTo(Outcome.SUCCESS);
            assertThat(result.answerable()).isTrue();
            assertThat(result.answer()).isEqualTo("角色死亡后，其物品留在原处。");
            assertThat(result.citations()).containsExactly("RB-06-05");
            assertThat(result.candidateChapterIds()).isEmpty();
            assertThat(result.httpStatus()).isEqualTo(200);
            assertThat(result.latencyMs()).isGreaterThanOrEqualTo(0L);
            assertThat(result.errorMessage()).isNull();
            assertThat(result.requestId()).matches("[0-9a-f]{32}");
            assertThat(result.toString()).doesNotContain(TOKEN);

            assertThat(seenMethod.get()).isEqualTo("POST");
            assertThat(seenPath.get()).isEqualTo("/v2/rule-qa");
            assertThat(seenAuth.get()).isEqualTo("Bearer " + TOKEN);
            assertThat(seenContentType.get()).startsWith("application/json");

            Map<String, Object> sent = MAPPER.readValue(seenBody.get(), Map.class);
            assertThat(sent.keySet()).containsExactly("protocolVersion", "requestId", "question", "book", "chunks");
            assertThat(sent.get("protocolVersion")).isEqualTo("1.0");
            assertThat(sent.get("requestId")).isEqualTo(result.requestId());
            assertThat(String.valueOf(sent.get("requestId"))).matches("[0-9a-f]{32}");
            assertThat(sent.get("question")).isEqualTo(QUESTION);

            Map<String, Object> book = castMap(sent.get("book"));
            assertThat(book.keySet()).containsExactly("ruleBookId", "bookName", "edition");
            assertThat(book).containsEntry("ruleBookId", "RB-0001")
                    .containsEntry("bookName", "业务规则书")
                    .containsEntry("edition", "2026-12-18 现行版");

            List<Map<String, Object>> chunks = castList(sent.get("chunks"));
            assertThat(chunks).hasSize(1);
            Map<String, Object> chunk = chunks.get(0);
            assertThat(chunk.keySet()).containsExactly(
                    "chunkId", "ruleChapterId", "chapterNo", "chapterTitle", "volumeNo", "volumeTitle", "text");
            assertThat(chunk).containsEntry("chunkId", "RB-06-05#1")
                    .containsEntry("ruleChapterId", "RB-06-05")
                    .containsEntry("chapterNo", "第五章")
                    .containsEntry("chapterTitle", "生命归零、鬼魂态与复活")
                    .containsEntry("volumeNo", "第六卷")
                    .containsEntry("volumeTitle", "战斗与行动")
                    .containsEntry("text", CHUNK_TEXT);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void eachCallGeneratesADifferentRequestId() throws Exception {
        List<String> requestIds = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/rule-qa", exchange -> {
            String raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String, Object> parsed = MAPPER.readValue(raw, Map.class);
            String requestId = String.valueOf(parsed.get("requestId"));
            requestIds.add(requestId);
            writeJson(exchange, 200, okBody(requestId, false, "", List.of(), List.of("RB-06-05")));
        });
        server.start();
        try {
            AiRuleQaClient client = client("http://127.0.0.1:" + server.getAddress().getPort(), 3000L);
            CallResult first = client.ask(sampleRequest());
            CallResult second = client.ask(sampleRequest());

            assertThat(first.success()).isTrue();
            assertThat(second.success()).isTrue();
            assertThat(first.requestId()).matches("[0-9a-f]{32}");
            assertThat(second.requestId()).matches("[0-9a-f]{32}");
            assertThat(first.requestId()).isNotEqualTo(second.requestId());
            assertThat(requestIds).containsExactly(first.requestId(), second.requestId());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void malformedOrInconsistentSuccessResponsesYieldModelErrorWithoutLeakingInputs() throws Exception {
        AtomicReference<String> current = new AtomicReference<>("");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/rule-qa", exchange -> {
            String raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String, Object> parsed = MAPPER.readValue(raw, Map.class);
            String actualRequestId = String.valueOf(parsed.get("requestId"));
            writeJson(exchange, 200, current.get().replace("\"rid\"", "\"" + actualRequestId + "\""));
        });
        server.start();
        try {
            AiRuleQaClient client = client("http://127.0.0.1:" + server.getAddress().getPort(), 2000L);
            record Case(String body, String expectedError) {
            }
            List<Case> cases = List.of(
                    new Case("这不是 JSON", "不是合法 JSON"),
                    new Case("[]", "不是 JSON 对象"),
                    new Case("{\"message\":\"OK\",\"data\":{}}", "缺少数字 code"),
                    new Case("{\"code\":40000,\"message\":\"参数不合法\",\"data\":null}", "调用失败"),
                    new Case("{\"code\":0,\"message\":\"OK\"}", "缺少 data"),
                    new Case(typedBody("2.0", "rid", true, "答案", List.of("RB-06-05"), List.of()), "protocolVersion"),
                    new Case(typedBody("1.0", "other-request", true, "答案", List.of("RB-06-05"), List.of()),
                            "requestId 与请求不一致"),
                    new Case(typedBody("1.0", "rid", "true", "答案", List.of("RB-06-05"), List.of()),
                            "answerable 不是布尔值"),
                    new Case(typedBody("1.0", "rid", true, 123, List.of("RB-06-05"), List.of()), "answer 不是字符串"),
                    new Case(typedBody("1.0", "rid", true, null, List.of("RB-06-05"), List.of()),
                            "answer 不是字符串"),
                    new Case(typedBody("1.0", "rid", true, "答案", "RB-06-05", List.of()),
                            "citations 不是字符串数组"),
                    new Case(typedBody("1.0", "rid", true, "答案", List.of(1), List.of()),
                            "citations 不是字符串数组"),
                    new Case(typedBody("1.0", "rid", true, "答案", List.of("RB-06-05"), null),
                            "candidateChapterIds 不是字符串数组"),
                    new Case(typedBody("1.0", "rid", true, "答案", List.of("RB-06-05"), List.of(true)),
                            "candidateChapterIds 不是字符串数组"));
            for (Case testCase : cases) {
                // typedBody 用占位 requestId "rid"，由桩按本次请求的真实 requestId 替换，才能走到后续字段校验。
                current.set(testCase.body());
                CallResult result = client.ask(sampleRequest());
                assertThat(result.success()).as(testCase.body()).isFalse();
                assertThat(result.outcome()).as(testCase.body()).isEqualTo(Outcome.MODEL_ERROR);
                assertThat(result.httpStatus()).as(testCase.body()).isEqualTo(200);
                assertThat(result.answer()).isNull();
                assertThat(result.citations()).isEmpty();
                assertThat(result.candidateChapterIds()).isEmpty();
                assertThat(result.errorMessage()).as(testCase.body())
                        .contains(testCase.expectedError())
                        .doesNotContain(TOKEN, QUESTION, CHUNK_TEXT, "Bearer");
                assertThat(result.toString()).doesNotContain(TOKEN, CHUNK_TEXT);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void remoteFailuresAreClassifiedByHttpStatusAndBusinessCode() throws Exception {
        AtomicInteger currentStatus = new AtomicInteger(200);
        AtomicReference<String> currentBody = new AtomicReference<>("");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/rule-qa", exchange -> {
            exchange.getRequestBody().readAllBytes();
            writeJson(exchange, currentStatus.get(), currentBody.get());
        });
        server.start();
        try {
            AiRuleQaClient client = client("http://127.0.0.1:" + server.getAddress().getPort(), 2000L);
            record Case(int status, String body, Outcome expected) {
            }
            List<Case> cases = List.of(
                    new Case(503, errorBody(50300, "规则问答默认模型未配置"), Outcome.NOT_CONFIGURED),
                    new Case(504, errorBody(50400, "规则问答超时"), Outcome.TIMEOUT),
                    new Case(502, errorBody(50200, "模型调用失败"), Outcome.MODEL_ERROR),
                    new Case(401, errorBody(40100, "令牌无效"), Outcome.MODEL_ERROR),
                    new Case(429, errorBody(42900, "额度用尽"), Outcome.MODEL_ERROR),
                    new Case(500, "oops", Outcome.MODEL_ERROR),
                    new Case(503, "not json", Outcome.NOT_CONFIGURED),
                    new Case(504, "not json", Outcome.TIMEOUT),
                    new Case(200, errorBody(50300, "未配置"), Outcome.NOT_CONFIGURED),
                    new Case(200, errorBody(50400, "超时"), Outcome.TIMEOUT),
                    new Case(200, errorBody(50000, "内部错误"), Outcome.MODEL_ERROR));
            for (Case testCase : cases) {
                currentStatus.set(testCase.status());
                currentBody.set(testCase.body());
                CallResult result = client.ask(sampleRequest());
                assertThat(result.success()).isFalse();
                assertThat(result.outcome()).as("HTTP %d / %s", testCase.status(), testCase.body())
                        .isEqualTo(testCase.expected());
                assertThat(result.httpStatus()).isEqualTo(testCase.status());
                assertThat(result.answer()).isNull();
                assertThat(result.errorMessage()).isNotBlank()
                        .doesNotContain(TOKEN, QUESTION, CHUNK_TEXT, "Bearer");
                assertThat(result.toString()).doesNotContain(TOKEN, CHUNK_TEXT);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void slowResponseYieldsTimeoutWithoutLeakingInputs() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/rule-qa", exchange -> {
            try {
                Thread.sleep(1500L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            try {
                writeJson(exchange, 200, okBody("late", false, "", List.of(), List.of("RB-06-05")));
            } catch (IOException ignored) {
                // 客户端已超时断开
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            AiRuleQaClient client = client("http://127.0.0.1:" + server.getAddress().getPort(), 300L);
            long started = System.nanoTime();
            CallResult result = client.ask(sampleRequest());
            long elapsed = (System.nanoTime() - started) / 1_000_000L;
            assertThat(result.success()).isFalse();
            assertThat(result.outcome()).isEqualTo(Outcome.TIMEOUT);
            assertThat(result.httpStatus()).isNull();
            assertThat(result.errorMessage()).contains("超时").contains("300")
                    .doesNotContain(TOKEN, QUESTION, CHUNK_TEXT, "Bearer");
            assertThat(elapsed).isLessThan(1500L);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void missingConfigOrIllegalAddressYieldsNotConfiguredWithoutLeakingToken() {
        AiCenterAdminConfigService missing = mock(AiCenterAdminConfigService.class);
        when(missing.requireConfigured()).thenThrow(new BizException(ErrorCode.PARAM_INVALID,
                "平台尚未配置 AI 中心连接：请先由任一管理员在「运营管理 → AI中心配置」填写"));
        CallResult missingResult = new AiRuleQaClient(MAPPER, missing, 2000L).ask(sampleRequest());
        assertThat(missingResult.success()).isFalse();
        assertThat(missingResult.outcome()).isEqualTo(Outcome.NOT_CONFIGURED);
        assertThat(missingResult.httpStatus()).isNull();
        assertThat(missingResult.latencyMs()).isZero();
        assertThat(missingResult.errorMessage()).isNotBlank().doesNotContain(TOKEN, QUESTION, CHUNK_TEXT, "Bearer");

        AiCenterAdminConfigService illegalAddress = mock(AiCenterAdminConfigService.class);
        when(illegalAddress.requireConfigured()).thenReturn(
                new AiCenterAdminConfigService.ResolvedConfig("http://[::1", "ai-user-1", TOKEN));
        CallResult addressResult = new AiRuleQaClient(MAPPER, illegalAddress, 2000L).ask(sampleRequest());
        assertThat(addressResult.success()).isFalse();
        assertThat(addressResult.outcome()).isEqualTo(Outcome.NOT_CONFIGURED);
        assertThat(addressResult.httpStatus()).isNull();
        assertThat(addressResult.errorMessage()).isNotBlank().doesNotContain(TOKEN, QUESTION, CHUNK_TEXT, "Bearer");
    }

    @Test
    void connectionFailureYieldsModelErrorWithoutLeakingInputs() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/rule-qa", exchange -> exchange.close());
        server.start();
        int port = server.getAddress().getPort();
        server.stop(0);
        CallResult result = client("http://127.0.0.1:" + port, 800L).ask(sampleRequest());
        assertThat(result.success()).isFalse();
        assertThat(result.outcome()).isEqualTo(Outcome.MODEL_ERROR);
        assertThat(result.httpStatus()).isNull();
        assertThat(result.errorMessage()).isNotBlank().doesNotContain(TOKEN, QUESTION, CHUNK_TEXT, "Bearer");
    }

    @Test
    void protocolConstantsMatchFrozenRuleQaProtocol() {
        assertThat(AiRuleQaClient.PROTOCOL_VERSION).isEqualTo("1.0");
        assertThat(AiRuleQaClient.RULE_QA_PATH).isEqualTo("/v2/rule-qa");
        assertThat(AiRuleQaClient.DEFAULT_TIMEOUT_MS).isEqualTo(35_000L);
    }

    private static AiRuleQaClient client(String baseUrl, long timeoutMs) {
        AiCenterAdminConfigService config = mock(AiCenterAdminConfigService.class);
        when(config.requireConfigured()).thenReturn(
                new AiCenterAdminConfigService.ResolvedConfig(baseUrl, "aic-user-1", TOKEN));
        return new AiRuleQaClient(MAPPER, config, timeoutMs);
    }

    private static CallRequest sampleRequest() {
        return new CallRequest(QUESTION,
                new Book("RB-0001", "业务规则书", "2026-12-18 现行版"),
                List.of(new Chunk("RB-06-05#1", "RB-06-05", "第五章", "生命归零、鬼魂态与复活",
                        "第六卷", "战斗与行动", CHUNK_TEXT)));
    }

    private static String okBody(String requestId, boolean answerable, String answer,
                                 List<String> citations, List<String> candidateChapterIds) {
        return typedBody("1.0", requestId, answerable, answer, citations, candidateChapterIds);
    }

    private static String typedBody(Object protocolVersion, Object requestId, Object answerable, Object answer,
                                    Object citations, Object candidateChapterIds) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("protocolVersion", protocolVersion);
        data.put("requestId", requestId);
        data.put("answerable", answerable);
        data.put("answer", answer);
        data.put("citations", citations);
        data.put("candidateChapterIds", candidateChapterIds);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("code", 0);
        root.put("message", "OK");
        root.put("data", data);
        try {
            return MAPPER.writeValueAsString(root);
        } catch (RuntimeException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String errorBody(int code, String message) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("code", code);
        root.put("message", message);
        root.put("data", null);
        try {
            return MAPPER.writeValueAsString(root);
        } catch (RuntimeException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void writeJson(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> castList(Object value) {
        return (List<Map<String, Object>>) value;
    }
}
