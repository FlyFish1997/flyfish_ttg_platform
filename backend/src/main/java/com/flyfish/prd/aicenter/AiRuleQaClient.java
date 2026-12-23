package com.flyfish.prd.aicenter;

import com.flyfish.prd.common.BizException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 规则问答协议 v1.0 出站客户端（唯一真源：flyfish_ttg_aicenter/docs/规则问答协议.md）。
 *
 * <p>地址与 Bearer 令牌只来自平台级 {@code T_AI_CENTER_ADMIN_CONFIG}（经
 * {@link AiCenterAdminConfigService#requireConfigured()} 解密），不读取模型 API 密钥，
 * 不在错误消息或日志中输出令牌、问题原文、切片正文或响应原文。
 * 请求超时由 {@code app.ai-rule-qa.timeout-ms} 控制，默认 35 秒（环境变量
 * {@code APP_AI_RULE_QA_TIMEOUT_MS}）。
 *
 * <p>本类只负责一次 HTTP 往返、生成新的 {@code requestId} 与严格校验协议响应；
 * 所有远端失败都归入 {@link CallResult}（success=false），由业务层统一降级。
 */
@Component
public class AiRuleQaClient {

    public static final String PROTOCOL_VERSION = "1.0";
    public static final String RULE_QA_PATH = "/v2/rule-qa";
    public static final long DEFAULT_TIMEOUT_MS = 35_000L;

    private final ObjectMapper objectMapper;
    private final AiCenterAdminConfigService configService;
    private final long timeoutMs;
    private final HttpClient httpClient;

    public AiRuleQaClient(ObjectMapper objectMapper,
                          AiCenterAdminConfigService configService,
                          @Value("${app.ai-rule-qa.timeout-ms:35000}") long timeoutMs) {
        this.objectMapper = objectMapper;
        this.configService = configService;
        this.timeoutMs = Math.max(1L, timeoutMs);
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(this.timeoutMs)).build();
    }

    /**
     * 发起一次规则问答请求。每次调用都会生成新的 32 位十六进制 {@code requestId}，
     * 放进请求体并在响应中逐字核对。
     */
    public CallResult ask(CallRequest request) {
        String requestId = newRequestId();
        if (request == null) {
            return CallResult.failure(Outcome.MODEL_ERROR, requestId, null, 0L, "规则问答请求为空");
        }

        AiCenterAdminConfigService.ResolvedConfig config;
        try {
            config = configService.requireConfigured();
        } catch (BizException e) {
            return CallResult.failure(Outcome.NOT_CONFIGURED, requestId, null, 0L,
                    "AI 中心规则问答平台配置不可用");
        } catch (RuntimeException e) {
            return CallResult.failure(Outcome.MODEL_ERROR, requestId, null, 0L,
                    "AI 中心规则问答平台配置读取失败");
        }

        String requestJson;
        try {
            requestJson = objectMapper.writeValueAsString(buildPayload(requestId, request));
        } catch (RuntimeException e) {
            return CallResult.failure(Outcome.MODEL_ERROR, requestId, null, 0L, "规则问答请求序列化失败");
        }

        HttpRequest httpRequest;
        try {
            httpRequest = HttpRequest.newBuilder()
                    .uri(URI.create(config.baseUrl() + RULE_QA_PATH))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("Authorization", "Bearer " + config.authToken())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(requestJson, StandardCharsets.UTF_8))
                    .build();
        } catch (RuntimeException e) {
            return CallResult.failure(Outcome.NOT_CONFIGURED, requestId, null, 0L,
                    "平台配置的 AI 中心地址不合法，无法发起规则问答请求");
        }

        long started = System.nanoTime();
        HttpResponse<String> response;
        try {
            response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpConnectTimeoutException e) {
            // 建连阶段超时：请求尚未发出，按协议归为 MODEL_ERROR（只有读超时才是 TIMEOUT）。
            return CallResult.failure(Outcome.MODEL_ERROR, requestId, null, elapsedMs(started),
                    "连接 AI 中心超时");
        } catch (HttpTimeoutException e) {
            return CallResult.failure(Outcome.TIMEOUT, requestId, null, elapsedMs(started),
                    "AI 中心规则问答请求超时（" + timeoutMs + " ms）");
        } catch (IOException e) {
            return CallResult.failure(Outcome.MODEL_ERROR, requestId, null, elapsedMs(started),
                    "无法连接 AI 中心规则问答服务");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return CallResult.failure(Outcome.MODEL_ERROR, requestId, null, elapsedMs(started),
                    "规则问答请求被中断");
        } catch (RuntimeException e) {
            return CallResult.failure(Outcome.MODEL_ERROR, requestId, null, elapsedMs(started),
                    "规则问答请求异常");
        }

        long latency = elapsedMs(started);
        int status = response.statusCode();
        String body = response.body() == null ? "" : response.body();
        if (status / 100 != 2) {
            Long peerCode = extractCode(body);
            Outcome outcome = classify(status, peerCode);
            return CallResult.failure(outcome, requestId, status, latency, failureMessage(outcome, status, peerCode));
        }

        Map<String, Object> root;
        try {
            Object parsed = objectMapper.readValue(body, Object.class);
            if (!(parsed instanceof Map<?, ?> map)) {
                return CallResult.failure(Outcome.MODEL_ERROR, requestId, status, latency,
                        "AI 中心规则问答响应不是 JSON 对象");
            }
            root = toStringKeyed(map);
        } catch (RuntimeException e) {
            return CallResult.failure(Outcome.MODEL_ERROR, requestId, status, latency,
                    "AI 中心规则问答响应不是合法 JSON");
        }

        Object code = root.get("code");
        if (!(code instanceof Number number)) {
            return CallResult.failure(Outcome.MODEL_ERROR, requestId, status, latency,
                    "AI 中心规则问答响应缺少数字 code");
        }
        if (number.longValue() != 0L) {
            long peerCode = number.longValue();
            Outcome outcome = classifyBusinessCode(peerCode);
            return CallResult.failure(outcome, requestId, status, latency,
                    failureMessage(outcome, status, peerCode));
        }
        if (!(root.get("data") instanceof Map<?, ?> rawData)) {
            return CallResult.failure(Outcome.MODEL_ERROR, requestId, status, latency,
                    "AI 中心规则问答响应缺少 data 对象");
        }
        Map<String, Object> data = toStringKeyed(rawData);
        if (!PROTOCOL_VERSION.equals(data.get("protocolVersion"))) {
            return CallResult.failure(Outcome.MODEL_ERROR, requestId, status, latency,
                    "AI 中心规则问答响应的 protocolVersion 不是 " + PROTOCOL_VERSION);
        }
        if (!(data.get("requestId") instanceof String responseRequestId)
                || !requestId.equals(responseRequestId)) {
            return CallResult.failure(Outcome.MODEL_ERROR, requestId, status, latency,
                    "AI 中心规则问答响应的 requestId 与请求不一致");
        }
        if (!(data.get("answerable") instanceof Boolean answerable)) {
            return CallResult.failure(Outcome.MODEL_ERROR, requestId, status, latency,
                    "AI 中心规则问答响应的 answerable 不是布尔值");
        }
        if (!(data.get("answer") instanceof String answer)) {
            return CallResult.failure(Outcome.MODEL_ERROR, requestId, status, latency,
                    "AI 中心规则问答响应的 answer 不是字符串");
        }
        List<String> citations = stringList(data.get("citations"));
        if (citations == null) {
            return CallResult.failure(Outcome.MODEL_ERROR, requestId, status, latency,
                    "AI 中心规则问答响应的 citations 不是字符串数组");
        }
        List<String> candidateChapterIds = stringList(data.get("candidateChapterIds"));
        if (candidateChapterIds == null) {
            return CallResult.failure(Outcome.MODEL_ERROR, requestId, status, latency,
                    "AI 中心规则问答响应的 candidateChapterIds 不是字符串数组");
        }
        return CallResult.success(requestId, answerable, answer, citations, candidateChapterIds, status, latency);
    }

    public static String newRequestId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private Map<String, Object> buildPayload(String requestId, CallRequest request) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("protocolVersion", PROTOCOL_VERSION);
        payload.put("requestId", requestId);
        payload.put("question", request.question());

        Book book = request.book();
        Map<String, Object> bookBody = new LinkedHashMap<>();
        bookBody.put("ruleBookId", book == null ? "" : nullToEmpty(book.ruleBookId()));
        bookBody.put("bookName", book == null ? "" : nullToEmpty(book.bookName()));
        bookBody.put("edition", book == null || book.edition() == null ? "" : book.edition());
        payload.put("book", bookBody);

        List<Map<String, Object>> chunkBodies = new ArrayList<>();
        if (request.chunks() != null) {
            for (Chunk chunk : request.chunks()) {
                if (chunk == null) {
                    continue;
                }
                Map<String, Object> chunkBody = new LinkedHashMap<>();
                chunkBody.put("chunkId", chunk.chunkId());
                chunkBody.put("ruleChapterId", chunk.ruleChapterId());
                chunkBody.put("chapterNo", chunk.chapterNo());
                chunkBody.put("chapterTitle", chunk.chapterTitle());
                chunkBody.put("volumeNo", chunk.volumeNo());
                chunkBody.put("volumeTitle", chunk.volumeTitle());
                chunkBody.put("text", chunk.text());
                chunkBodies.add(chunkBody);
            }
        }
        payload.put("chunks", chunkBodies);
        return payload;
    }

    private Long extractCode(String body) {
        try {
            Object parsed = objectMapper.readValue(body, Object.class);
            if (parsed instanceof Map<?, ?> map && map.get("code") instanceof Number number) {
                return number.longValue();
            }
        } catch (RuntimeException ignored) {
            // 非 JSON 错误体不解析、不回显。
        }
        return null;
    }

    private static Outcome classify(int httpStatus, Long businessCode) {
        if (httpStatus == 503 || (businessCode != null && businessCode == 50300L)) {
            return Outcome.NOT_CONFIGURED;
        }
        if (httpStatus == 504 || (businessCode != null && businessCode == 50400L)) {
            return Outcome.TIMEOUT;
        }
        return Outcome.MODEL_ERROR;
    }

    private static Outcome classifyBusinessCode(long code) {
        if (code == 50300L) {
            return Outcome.NOT_CONFIGURED;
        }
        if (code == 50400L) {
            return Outcome.TIMEOUT;
        }
        return Outcome.MODEL_ERROR;
    }

    private static String failureMessage(Outcome outcome, int httpStatus, Long peerCode) {
        if (outcome == Outcome.NOT_CONFIGURED) {
            return peerCode != null ? "AI 中心规则问答模型未配置（code=" + peerCode + "）"
                    : "AI 中心规则问答服务返回 HTTP " + httpStatus;
        }
        if (outcome == Outcome.TIMEOUT) {
            return peerCode != null ? "AI 中心规则问答调用超时（code=" + peerCode + "）"
                    : "AI 中心规则问答服务返回 HTTP " + httpStatus;
        }
        return peerCode != null ? "AI 中心规则问答调用失败（HTTP " + httpStatus + "，code=" + peerCode + "）"
                : "AI 中心规则问答服务返回 HTTP " + httpStatus;
    }

    private static List<String> stringList(Object value) {
        if (!(value instanceof List<?> list)) {
            return null;
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof String text)) {
                return null;
            }
            out.add(text);
        }
        return List.copyOf(out);
    }

    private static Map<String, Object> toStringKeyed(Map<?, ?> raw) {
        Map<String, Object> copy = new LinkedHashMap<>();
        raw.forEach((key, value) -> copy.put(String.valueOf(key), value));
        return copy;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static long elapsedMs(long startedNanos) {
        return Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000L);
    }

    /** 远端规则问答调用的分类结果。 */
    public enum Outcome {
        SUCCESS,
        NOT_CONFIGURED,
        TIMEOUT,
        MODEL_ERROR
    }

    /** 规则书标识（协议 §3 的 book 对象）。 */
    public record Book(String ruleBookId, String bookName, String edition) {
    }

    /** 候选切片（协议 §3 的 chunks[]，只含协议字段，不带本地得分等内部信息）。 */
    public record Chunk(String chunkId, String ruleChapterId, String chapterNo, String chapterTitle,
                        String volumeNo, String volumeTitle, String text) {
    }

    /** 一次规则问答的输入（问题、规则书标识与本地召回的 1..8 条切片）。 */
    public record CallRequest(String question, Book book, List<Chunk> chunks) {
    }

    /**
     * 一次规则问答调用结果。失败时 answer / citations / candidateChapterIds 为空，
     * errorMessage 只给固定类别文案（绝不含令牌、问题、切片或远端响应原文）。
     */
    public record CallResult(boolean success, Outcome outcome, String requestId, boolean answerable,
                             String answer, List<String> citations, List<String> candidateChapterIds,
                             Integer httpStatus, long latencyMs, String errorMessage) {

        public static CallResult success(String requestId, boolean answerable, String answer,
                                         List<String> citations, List<String> candidateChapterIds,
                                         Integer httpStatus, long latencyMs) {
            return new CallResult(true, Outcome.SUCCESS, requestId, answerable, answer,
                    citations == null ? List.of() : List.copyOf(citations),
                    candidateChapterIds == null ? List.of() : List.copyOf(candidateChapterIds),
                    httpStatus, latencyMs, null);
        }

        public static CallResult failure(Outcome outcome, String requestId, Integer httpStatus,
                                         long latencyMs, String errorMessage) {
            return new CallResult(false, outcome, requestId, false, null, List.of(), List.of(),
                    httpStatus, latencyMs, errorMessage);
        }
    }
}
