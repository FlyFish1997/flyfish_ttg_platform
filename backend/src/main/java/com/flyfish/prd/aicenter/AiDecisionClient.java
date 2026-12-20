package com.flyfish.prd.aicenter;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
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
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 决策协议 v2.0 出站客户端（唯一真源：flyfish_ttg_aicenter/docs/AI中心协议.md）。
 *
 * <p>地址与 Bearer 令牌只来自平台级 {@code T_AI_CENTER_ADMIN_CONFIG}（经 {@link AiCenterAdminConfigService} 解密），
 * 不读取旧的 {@code app.ai-center.shared-secret} 配置，不把令牌写入错误消息或日志。
 * 请求超时由 {@code app.ai-decision.timeout-ms} 控制，默认 60 秒（环境变量 APP_AI_DECISION_TIMEOUT_MS）。
 *
 * <p>本类只负责一次 HTTP 往返与响应校验，不执行动作、不写调用留痕：
 * 所有远端失败都返回 {@link DecisionCallResult}（success=false），由上层编排器统一降级与记录。
 */
@Component
public class AiDecisionClient {

    public static final String PROTOCOL_VERSION = "2.0";
    public static final String DECISIONS_PATH = "/v2/decisions";
    public static final long DEFAULT_TIMEOUT_MS = 60_000L;

    private final ObjectMapper objectMapper;
    private final AiCenterAdminConfigService configService;
    private final long timeoutMs;
    private final HttpClient httpClient;

    public AiDecisionClient(ObjectMapper objectMapper,
                            AiCenterAdminConfigService configService,
                            @Value("${app.ai-decision.timeout-ms:60000}") long timeoutMs) {
        this.objectMapper = objectMapper;
        this.configService = configService;
        this.timeoutMs = Math.max(1L, timeoutMs);
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(this.timeoutMs)).build();
    }

    /**
     * 发起一次决策请求。payload 必须是已按协议组装好的完整请求体（含 requestId / attemptNo 等）。
     *
     * @param requestId 本次 HTTP 请求唯一的 requestId，用于核对响应
     * @param payload   请求体对象（Map / record 等可序列化对象）
     */
    public DecisionCallResult requestDecision(String requestId, Object payload) {
        if (requestId == null || requestId.isBlank()) {
            throw new IllegalArgumentException("requestId 必填");
        }
        AiCenterAdminConfigService.ResolvedConfig config;
        try {
            config = configService.requireConfigured();
        } catch (BizException e) {
            return DecisionCallResult.failure(Outcome.NOT_CONFIGURED, null, 0L, e.getMessage());
        }

        String requestJson;
        try {
            requestJson = objectMapper.writeValueAsString(payload);
        } catch (RuntimeException e) {
            throw new BizException(ErrorCode.INTERNAL, "决策请求序列化失败");
        }

        HttpRequest request;
        try {
            request = HttpRequest.newBuilder()
                    .uri(URI.create(config.baseUrl() + DECISIONS_PATH))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("Authorization", "Bearer " + config.authToken())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(requestJson))
                    .build();
        } catch (RuntimeException e) {
            return DecisionCallResult.failure(Outcome.NOT_CONFIGURED, null, 0L,
                    "平台配置的 AI 中心地址不合法，无法发起决策请求");
        }

        long started = System.nanoTime();
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (HttpConnectTimeoutException e) {
            // 建连阶段超时：请求尚未发出，归为连接失败（不是读超时）。
            return DecisionCallResult.failure(Outcome.CONNECTION_FAILED, null, elapsedMs(started),
                    "连接 AI 中心超时，请检查地址与网络");
        } catch (HttpTimeoutException e) {
            return DecisionCallResult.failure(Outcome.TIMEOUT, null, elapsedMs(started),
                    "AI 中心决策请求超时（" + timeoutMs + " ms）");
        } catch (IOException e) {
            return DecisionCallResult.failure(Outcome.CONNECTION_FAILED, null, elapsedMs(started),
                    "无法连接 AI 中心，请检查服务状态与网络");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return DecisionCallResult.failure(Outcome.CONNECTION_FAILED, null, elapsedMs(started), "决策请求被中断");
        } catch (RuntimeException e) {
            return DecisionCallResult.failure(Outcome.CONNECTION_FAILED, null, elapsedMs(started), "决策请求异常");
        }

        long latency = elapsedMs(started);
        int status = response.statusCode();
        String body = response.body() == null ? "" : response.body();
        if (status / 100 != 2) {
            String detail = safePeerMessage(body);
            return DecisionCallResult.failure(Outcome.NON_2XX, status, latency,
                    "AI 中心返回 HTTP " + status + (detail.isEmpty() ? "" : "：" + detail));
        }

        Map<String, Object> root;
        try {
            Object parsed = objectMapper.readValue(body, Object.class);
            if (!(parsed instanceof Map<?, ?> map)) {
                return DecisionCallResult.failure(Outcome.BAD_RESPONSE, status, latency,
                        "AI 中心响应不是 JSON 对象");
            }
            root = toStringKeyed(map);
        } catch (RuntimeException e) {
            return DecisionCallResult.failure(Outcome.BAD_RESPONSE, status, latency, "AI 中心响应不是合法 JSON");
        }

        Object code = root.get("code");
        if (!(code instanceof Number number) || number.longValue() != 0L) {
            String message = root.get("message") instanceof String s ? truncate(s.trim(), 200) : "";
            return DecisionCallResult.failure(Outcome.BAD_RESPONSE, status, latency,
                    "AI 中心返回业务失败" + (message.isEmpty() ? "（code 非 0）" : "：" + message));
        }
        if (!(root.get("data") instanceof Map<?, ?> data)) {
            return DecisionCallResult.failure(Outcome.BAD_RESPONSE, status, latency, "AI 中心响应缺少 data 对象");
        }
        if (!PROTOCOL_VERSION.equals(data.get("protocolVersion"))) {
            return DecisionCallResult.failure(Outcome.BAD_RESPONSE, status, latency,
                    "AI 中心响应的 protocolVersion 不是 " + PROTOCOL_VERSION);
        }
        if (!(data.get("requestId") instanceof String responseRequestId)
                || !requestId.equals(responseRequestId)) {
            return DecisionCallResult.failure(Outcome.BAD_RESPONSE, status, latency,
                    "AI 中心响应的 requestId 与请求不一致");
        }
        if (!(data.get("toolName") instanceof String toolName) || toolName.isBlank()) {
            return DecisionCallResult.failure(Outcome.BAD_RESPONSE, status, latency, "AI 中心响应缺少合法 toolName");
        }
        if (!(data.get("arguments") instanceof Map<?, ?> arguments)) {
            return DecisionCallResult.failure(Outcome.BAD_RESPONSE, status, latency,
                    "AI 中心响应的 arguments 不是 JSON 对象");
        }
        return DecisionCallResult.success(status, latency, toolName, toStringKeyed(arguments));
    }

    private String safePeerMessage(String body) {
        try {
            Object parsed = objectMapper.readValue(body, Object.class);
            if (parsed instanceof Map<?, ?> map && map.get("message") instanceof String message) {
                return truncate(message.trim(), 200);
            }
        } catch (RuntimeException ignored) {
            // 非 JSON 错误体不回显，避免把任意内容带进提示或日志。
        }
        return "";
    }

    private static Map<String, Object> toStringKeyed(Map<?, ?> raw) {
        Map<String, Object> copy = new LinkedHashMap<>();
        raw.forEach((key, value) -> copy.put(String.valueOf(key), value));
        return copy;
    }

    private static String truncate(String value, int max) {
        String trimmed = value == null ? "" : value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    private static long elapsedMs(long startedNanos) {
        return Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000L);
    }

    /** 远端调用失败的分类；SUCCESS 表示拿到了合法工具调用。 */
    public enum Outcome {
        SUCCESS,
        NOT_CONFIGURED,
        TIMEOUT,
        CONNECTION_FAILED,
        NON_2XX,
        BAD_RESPONSE
    }

    /**
     * 一次决策调用结果。失败时 toolName / arguments 为空、errorMessage 给出可读原因（绝不含令牌）。
     */
    public record DecisionCallResult(
            boolean success,
            Outcome outcome,
            String toolName,
            Map<String, Object> arguments,
            Integer httpStatus,
            long latencyMs,
            String errorMessage) {

        public static DecisionCallResult success(Integer httpStatus, long latencyMs,
                                                 String toolName, Map<String, Object> arguments) {
            return new DecisionCallResult(true, Outcome.SUCCESS, toolName, arguments, httpStatus, latencyMs, null);
        }

        public static DecisionCallResult failure(Outcome outcome, Integer httpStatus, long latencyMs,
                                                  String errorMessage) {
            return new DecisionCallResult(false, outcome, null, null, httpStatus, latencyMs, errorMessage);
        }
    }
}
