package com.flyfish.prd;

import com.flyfish.prd.ai.AiCenterClient;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.config.AiCenterProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 批次 46 / 质量收尾：{@link AiCenterClient} 的**三种失败码**在客户端层的运行期判据
 * （契约 §46.2 / §46.6；批次 45 §51.3 的「失败暂停」依赖这三种码）。
 *
 * 为什么补这一组：批次 45 的独立验证只把 `50201`（超时）写成**代码审查**结论，
 * 运行期没有覆盖（`AutoRotationFlowTest` 只制造了 `50202` 与 `50200`）。本类不启 Spring
 * 上下文，直接用 JDK {@code HttpServer} 打真实往返，把三个码全部打实：
 *
 * <ul>
 *   <li>对端睡过 {@code decision-timeout-ms} → **`50201`**；</li>
 *   <li>对端回非 2xx → **`50202`**；</li>
 *   <li>端口无人监听（连接被拒）→ **`50200`**；</li>
 * </ul>
 *
 * 另带一条「回执不是 JSON 对象 → `50202`」的解析判据，以及出站请求头（协议 §2 的
 * `X-AI-Center-Secret` / `X-AI-Center-Protocol`）确实带上的正控。
 */
class AiCenterClientFailureCodesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 超时判据用的超时值（毫秒）：必须远小于对端睡眠时间。 */
    private static final long TIMEOUT_MS = 300L;

    /** 对端睡眠时间（毫秒）：> TIMEOUT_MS，确保 HttpClient 先超时。 */
    private static final long SERVER_DELAY_MS = 1500L;

    private static final AtomicInteger REQUEST_COUNT = new AtomicInteger();

    /** 最近一次请求收到的请求头（正控用）。 */
    private static volatile String seenSecret = "";
    private static volatile String seenProtocol = "";

    private static HttpServer slowServer;
    private static HttpServer errorServer;
    private static String slowBaseUrl;
    private static String errorBaseUrl;
    /**
     * 「接受连接但立刻关闭、永不回 HTTP 响应」的裸 TCP 服务：客户端会拿到 IO 失败 → `50200`。
     * 不用「关掉的端口」来造 50200：Windows 上关端口后建连可能落成**请求超时**（`50201`），
     * 判据会飘（批次 46 实测踩到）。
     */
    private static java.net.ServerSocket closingSocket;
    private static String closingBaseUrl;
    private static Thread closingThread;

    @BeforeAll
    static void startStubs() throws IOException {
        // ① 慢服务：睡过客户端超时，用来打 50201。
        slowServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        slowServer.createContext("/v1/decisions", exchange -> {
            REQUEST_COUNT.incrementAndGet();
            seenSecret = String.valueOf(exchange.getRequestHeaders().getFirst("X-AI-Center-Secret"));
            seenProtocol = String.valueOf(exchange.getRequestHeaders().getFirst("X-AI-Center-Protocol"));
            try {
                Thread.sleep(SERVER_DELAY_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] bytes = "{\"protocolVersion\":\"1.0\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        slowServer.start();
        slowBaseUrl = "http://127.0.0.1:" + slowServer.getAddress().getPort();

        // ② 错误服务：直接回 HTTP 500，用来打 50202。
        errorServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        errorServer.createContext("/v1/decisions", exchange -> {
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        errorServer.start();
        errorBaseUrl = "http://127.0.0.1:" + errorServer.getAddress().getPort();

        // ③ 裸 TCP：accept 后立即 close，客户端读不到 HTTP 响应 → IOException → 50200。
        closingSocket = new java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"));
        closingBaseUrl = "http://127.0.0.1:" + closingSocket.getLocalPort();
        closingThread = new Thread(() -> {
            while (!closingSocket.isClosed()) {
                try (java.net.Socket socket = closingSocket.accept()) {
                    // 立刻关闭：不发任何字节。
                    socket.close();
                } catch (IOException ignored) {
                    return;
                }
            }
        }, "ai-center-closing-socket");
        closingThread.setDaemon(true);
        closingThread.start();
    }

    @AfterAll
    static void stopStubs() {
        if (slowServer != null) {
            slowServer.stop(0);
        }
        if (errorServer != null) {
            errorServer.stop(0);
        }
        try {
            if (closingSocket != null) {
                closingSocket.close();
            }
        } catch (IOException ignored) {
            // 关闭失败不影响判据
        }
    }

    /** 对端睡过超时 → `50201`（批次 45 §51.3 失败暂停的三码之一，此前只有代码审查）。 */
    @Test
    void slowPeerYields50201Timeout() {
        BizException ex = expectFailure(slowBaseUrl, TIMEOUT_MS);
        assertThat(ex.errorCode()).isEqualTo(ErrorCode.AI_CENTER_TIMEOUT);
        assertThat(ex.errorCode().code()).isEqualTo(50201);
    }

    /** 非 2xx → `50202`。 */
    @Test
    void non2xxYields50202BadResponse() {
        BizException ex = expectFailure(errorBaseUrl, 5000L);
        assertThat(ex.errorCode()).isEqualTo(ErrorCode.AI_CENTER_BAD_RESPONSE);
        assertThat(ex.errorCode().code()).isEqualTo(50202);
    }

    /** 对端接受连接后立刻关闭、回不了 HTTP 响应 → `50200`（连接层失败）。 */
    @Test
    void closedConnectionYields50200Unavailable() {
        BizException ex = expectFailure(closingBaseUrl, 2000L);
        assertThat(ex.errorCode()).isEqualTo(ErrorCode.AI_CENTER_UNAVAILABLE);
        assertThat(ex.errorCode().code()).isEqualTo(50200);
    }

    /** 未配置（enabled=false）也走 `50200`，且**不发请求**。 */
    @Test
    void notConfiguredYields50200WithoutRequest() {
        int before = REQUEST_COUNT.get();
        AiCenterProperties properties = properties(slowBaseUrl, 5000L);
        properties.setEnabled(false);
        AiCenterClient client = new AiCenterClient(properties, MAPPER);

        assertThatThrownBy(() -> client.requestDecision("{}"))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).errorCode())
                        .isEqualTo(ErrorCode.AI_CENTER_UNAVAILABLE));
        assertThat(REQUEST_COUNT.get()).isEqualTo(before);
    }

    /** 回执不是 JSON 对象 → `50202`（解析路径，不涉及网络）。 */
    @Test
    void unparsableResponseYields50202() {
        AiCenterClient client = new AiCenterClient(properties(slowBaseUrl, 5000L), MAPPER);
        for (String bad : List.of("不是 JSON", "[]", "null")) {
            assertThatThrownBy(() -> client.parseResponse(bad))
                    .isInstanceOf(BizException.class)
                    .satisfies(e -> assertThat(((BizException) e).errorCode())
                            .isEqualTo(ErrorCode.AI_CENTER_BAD_RESPONSE));
        }
    }

    /** 正控：出站请求真的带上了协议 §2 的两个请求头（否则对端根本认不出请求）。 */
    @Test
    void requestCarriesProtocolHeaders() {
        AiCenterProperties properties = properties(slowBaseUrl, 5000L);
        properties.setSharedSecret("secret-for-test");
        AiCenterClient client = new AiCenterClient(properties, MAPPER);

        // 慢服务 1.5 秒后回 200；超时放宽到 5 秒，所以这里能正常拿到回执原文。
        String body = client.requestDecision("{}");
        assertThat(body).contains("protocolVersion");
        assertThat(seenSecret).isEqualTo("secret-for-test");
        assertThat(seenProtocol).isEqualTo("1.0");
    }

    // ---------- 小工具 ----------

    private static BizException expectFailure(String baseUrl, long timeoutMs) {
        AiCenterClient client = new AiCenterClient(properties(baseUrl, timeoutMs), MAPPER);
        try {
            client.requestDecision("{}");
            throw new AssertionError("应抛 BizException，但调用成功返回了");
        } catch (BizException e) {
            return e;
        }
    }

    private static AiCenterProperties properties(String baseUrl, long timeoutMs) {
        AiCenterProperties properties = new AiCenterProperties();
        properties.setEnabled(true);
        properties.setBaseUrl(baseUrl);
        properties.setSharedSecret("test-secret");
        properties.setDecisionTimeoutMs(timeoutMs);
        return properties;
    }
}
