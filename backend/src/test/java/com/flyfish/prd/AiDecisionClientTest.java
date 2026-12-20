package com.flyfish.prd;

import com.flyfish.prd.aicenter.AiCenterAdminConfigService;
import com.flyfish.prd.aicenter.AiDecisionClient;
import com.flyfish.prd.aicenter.AiDecisionClient.DecisionCallResult;
import com.flyfish.prd.aicenter.AiDecisionClient.Outcome;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 决策协议 v2.0 出站客户端（平台连接）的纯 HTTP 契约测试：不启动 Spring，用本机 JDK HttpServer 桩。
 * 覆盖成功、Bearer 与路径、超时、连接失败、非 2xx、各类非法响应、平台未配置。
 */
class AiDecisionClientTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TOKEN = "aic_decision_client_secret_token_9988";
    private static final String REQUEST_ID = "req-ok-0001";

    @Test
    void successSendsPostV2DecisionsWithBearerAndPortedPayload() throws Exception {
        AtomicReference<String> seenMethod = new AtomicReference<>();
        AtomicReference<String> seenPath = new AtomicReference<>();
        AtomicReference<String> seenAuth = new AtomicReference<>();
        AtomicReference<String> seenContentType = new AtomicReference<>();
        AtomicReference<String> seenSecretHeader = new AtomicReference<>();
        AtomicReference<String> seenLegacyProtocolHeader = new AtomicReference<>();
        AtomicReference<String> seenBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/decisions", exchange -> {
            seenMethod.set(exchange.getRequestMethod());
            seenPath.set(exchange.getRequestURI().getPath());
            seenAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            seenContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            seenSecretHeader.set(exchange.getRequestHeaders().getFirst("X-AI-Center-Secret"));
            seenLegacyProtocolHeader.set(exchange.getRequestHeaders().getFirst("X-AI-Center-Protocol"));
            seenBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = okBody(REQUEST_ID, "move", "{\"toRowNo\":5,\"toColNo\":7}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            AiDecisionClient client = client(baseUrl, 3000L);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("protocolVersion", "2.0");
            payload.put("requestId", REQUEST_ID);
            payload.put("campaignId", "camp-1");
            payload.put("tools", List.of(Map.of("type", "function", "function", Map.of("name", "move"))));

            DecisionCallResult result = client.requestDecision(REQUEST_ID, payload);

            assertThat(result.success()).isTrue();
            assertThat(result.outcome()).isEqualTo(Outcome.SUCCESS);
            assertThat(result.toolName()).isEqualTo("move");
            assertThat(result.arguments()).containsEntry("toRowNo", 5).containsEntry("toColNo", 7);
            assertThat(result.httpStatus()).isEqualTo(200);
            assertThat(result.latencyMs()).isGreaterThanOrEqualTo(0L);
            assertThat(result.errorMessage()).isNull();
            assertThat(result.toString()).doesNotContain(TOKEN);

            assertThat(seenMethod.get()).isEqualTo("POST");
            assertThat(seenPath.get()).isEqualTo("/v2/decisions");
            assertThat(seenAuth.get()).isEqualTo("Bearer " + TOKEN);
            assertThat(seenContentType.get()).startsWith("application/json");
            assertThat(seenSecretHeader.get()).as("旧共享密钥头已退出").isNull();
            assertThat(seenLegacyProtocolHeader.get()).as("旧协议头已退出").isNull();
            Map<String, Object> sent = MAPPER.readValue(seenBody.get(), Map.class);
            assertThat(sent).containsEntry("protocolVersion", "2.0").containsEntry("requestId", REQUEST_ID)
                    .containsEntry("campaignId", "camp-1");
            assertThat(sent.get("tools")).isInstanceOf(List.class);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void slowResponseYieldsTimeoutWithoutThrowingOrLeakingToken() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/decisions", exchange -> {
            try {
                Thread.sleep(1500L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            try {
                byte[] bytes = okBody(REQUEST_ID, "end_turn", "{}").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            } catch (IOException ignored) {
                // 客户端已超时断开
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            AiDecisionClient client = client("http://127.0.0.1:" + server.getAddress().getPort(), 300L);
            long started = System.nanoTime();
            DecisionCallResult result = client.requestDecision(REQUEST_ID, Map.of("requestId", REQUEST_ID));
            long elapsed = (System.nanoTime() - started) / 1_000_000L;
            assertThat(result.success()).isFalse();
            assertThat(result.outcome()).isEqualTo(Outcome.TIMEOUT);
            assertThat(result.httpStatus()).isNull();
            assertThat(result.errorMessage()).contains("超时").contains("300").doesNotContain(TOKEN);
            assertThat(elapsed).isLessThan(1500L);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void closedConnectionYieldsConnectionFailed() throws Exception {
        ServerSocket socket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        Thread thread = new Thread(() -> {
            while (!socket.isClosed()) {
                try (Socket accepted = socket.accept()) {
                    accepted.close();
                } catch (IOException ignored) {
                    return;
                }
            }
        }, "decision-client-closing-socket");
        thread.setDaemon(true);
        thread.start();
        try {
            AiDecisionClient client = client("http://127.0.0.1:" + socket.getLocalPort(), 2000L);
            DecisionCallResult result = client.requestDecision(REQUEST_ID, Map.of("requestId", REQUEST_ID));
            assertThat(result.success()).isFalse();
            assertThat(result.outcome()).isEqualTo(Outcome.CONNECTION_FAILED);
            assertThat(result.errorMessage()).doesNotContain(TOKEN).isNotBlank();
            assertThat(result.latencyMs()).isGreaterThanOrEqualTo(0L);
        } finally {
            socket.close();
        }
    }

    @Test
    void non2xxYieldsNon2xxWithStatusAndPeerMessageWithoutLeakingToken() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/decisions", exchange -> {
            byte[] bytes = "{\"code\":50200,\"message\":\"AI 中心暂不可用\",\"data\":null}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(503, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        try {
            AiDecisionClient client = client("http://127.0.0.1:" + server.getAddress().getPort(), 2000L);
            DecisionCallResult result = client.requestDecision(REQUEST_ID, Map.of("requestId", REQUEST_ID));
            assertThat(result.success()).isFalse();
            assertThat(result.outcome()).isEqualTo(Outcome.NON_2XX);
            assertThat(result.httpStatus()).isEqualTo(503);
            assertThat(result.toolName()).isNull();
            assertThat(result.arguments()).isNull();
            assertThat(result.errorMessage()).contains("HTTP 503").contains("AI 中心暂不可用").doesNotContain(TOKEN);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void malformedOrInconsistentSuccessResponsesYieldBadResponse() throws Exception {
        AtomicReference<String> current = new AtomicReference<>("");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/decisions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] bytes = current.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        try {
            AiDecisionClient client = client("http://127.0.0.1:" + server.getAddress().getPort(), 2000L);
            record Case(String body, String expectedError) {
            }
            String wrongVersion = "{\"code\":0,\"message\":\"OK\",\"data\":{\"protocolVersion\":\"1.0\",\"requestId\":\""
                    + REQUEST_ID + "\",\"toolName\":\"move\",\"arguments\":{}}}";
            String wrongRequestId = okBody("other-request", "move", "{}");
            String blankTool = okBody(REQUEST_ID, "  ", "{}");
            String stringArgs = okBody(REQUEST_ID, "move", "\"oops\"");
            String listArgs = okBody(REQUEST_ID, "move", "[]");
            List<Case> cases = List.of(
                    new Case("这不是 JSON", "不是合法 JSON"),
                    new Case("[]", "不是 JSON 对象"),
                    new Case("{\"code\":40000,\"message\":\"参数不合法\",\"data\":null}", "业务失败：参数不合法"),
                    new Case("{\"code\":0,\"message\":\"OK\"}", "缺少 data"),
                    new Case(wrongVersion, "protocolVersion"),
                    new Case(wrongRequestId, "requestId 与请求不一致"),
                    new Case(blankTool, "合法 toolName"),
                    new Case(stringArgs, "arguments 不是 JSON 对象"),
                    new Case(listArgs, "arguments 不是 JSON 对象"));
            for (Case c : cases) {
                current.set(c.body());
                DecisionCallResult result = client.requestDecision(REQUEST_ID, Map.of("requestId", REQUEST_ID));
                assertThat(result.success()).as(c.body()).isFalse();
                assertThat(result.outcome()).as(c.body()).isEqualTo(Outcome.BAD_RESPONSE);
                assertThat(result.toolName()).isNull();
                assertThat(result.arguments()).isNull();
                assertThat(result.errorMessage()).as(c.body()).contains(c.expectedError()).doesNotContain(TOKEN);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void missingPlatformConfigYieldsNotConfiguredAndSendsNoRequest() throws Exception {
        AtomicInteger hits = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/decisions", exchange -> {
            hits.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            AiCenterAdminConfigService config = mock(AiCenterAdminConfigService.class);
            when(config.requireConfigured()).thenThrow(
                    new BizException(ErrorCode.PARAM_INVALID, "平台尚未配置 AI 中心连接：请先由任一管理员在「运营管理 → AI中心配置」填写"));
            AiDecisionClient client = new AiDecisionClient(MAPPER, config, 2000L);
            DecisionCallResult result = client.requestDecision(REQUEST_ID, Map.of("requestId", REQUEST_ID));
            assertThat(result.success()).isFalse();
            assertThat(result.outcome()).isEqualTo(Outcome.NOT_CONFIGURED);
            assertThat(result.httpStatus()).isNull();
            assertThat(result.toolName()).isNull();
            assertThat(result.latencyMs()).isZero();
            assertThat(result.errorMessage()).contains("平台尚未配置 AI 中心连接").doesNotContain("Bearer");
            assertThat(hits.get()).isZero();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void defaultTimeoutConstantMatchesProtocolSixtySeconds() {
        assertThat(AiDecisionClient.DEFAULT_TIMEOUT_MS).isEqualTo(60_000L);
        assertThat(AiDecisionClient.PROTOCOL_VERSION).isEqualTo("2.0");
        assertThat(AiDecisionClient.DECISIONS_PATH).isEqualTo("/v2/decisions");
    }

    private static AiDecisionClient client(String baseUrl, long timeoutMs) {
        AiCenterAdminConfigService config = mock(AiCenterAdminConfigService.class);
        when(config.requireConfigured()).thenReturn(
                new AiCenterAdminConfigService.ResolvedConfig(baseUrl, "aic-user-1", TOKEN));
        return new AiDecisionClient(MAPPER, config, timeoutMs);
    }

    private static String okBody(String requestId, String toolName, String argumentsJson) {
        return "{\"code\":0,\"message\":\"OK\",\"data\":{\"protocolVersion\":\"2.0\",\"requestId\":\""
                + requestId + "\",\"toolName\":\"" + toolName + "\",\"arguments\":" + argumentsJson + "}}";
    }
}
