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
import java.util.Map;

/**
 * AI 中心世界观同步客户端（独立于决策通道 {@code AiCenterClient}，不读 app.ai-center 全局决策配置）。
 * 凭据只来自平台级配置的 Token，并只放入 Authorization 头；任何错误消息都不包含请求头或 Token。
 */
@Component
public class AiCenterSyncClient {

    public static final String WORLDVIEW_SYNC_PATH = "/api/integration/worldviews/sync";
    public static final String PERSONA_SYNC_PATH = "/api/integration/personas/sync";
    /** 兼容旧名：世界观同步路径。 */
    public static final String SYNC_PATH = WORLDVIEW_SYNC_PATH;

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final Duration timeout;

    public AiCenterSyncClient(ObjectMapper objectMapper,
                              @Value("${app.ai-center.sync-timeout-ms:8000}") long timeoutMs) {
        this.objectMapper = objectMapper;
        long safeTimeout = Math.max(1000L, Math.min(timeoutMs, 30000L));
        this.timeout = Duration.ofMillis(safeTimeout);
        this.httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    public SyncResponse sync(String baseUrl, String token, Map<String, Object> payload) {
        RemoteResult result = execute(baseUrl, token, payload, WORLDVIEW_SYNC_PATH, "worldviewId");
        return new SyncResponse(result.remoteId(), result.created());
    }

    /** 人格同步：POST {baseUrl}/api/integration/personas/sync，成功须返回非空 ≤32 字符的 data.personaId。 */
    public PersonaSyncResponse syncPersona(String baseUrl, String token, Map<String, Object> payload) {
        RemoteResult result = execute(baseUrl, token, payload, PERSONA_SYNC_PATH, "personaId");
        return new PersonaSyncResponse(result.remoteId(), result.created());
    }

    private RemoteResult execute(String baseUrl, String token, Map<String, Object> payload,
                                 String path, String idField) {
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + path))
                    .timeout(timeout)
                    .header("Authorization", "Bearer " + token)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
                    .build();
        } catch (RuntimeException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "AI 中心地址不合法，无法发起同步");
        }
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (HttpConnectTimeoutException e) {
            throw new BizException(ErrorCode.AI_CENTER_UNAVAILABLE, "连接 AI 中心超时：请检查地址与网络后重试");
        } catch (HttpTimeoutException e) {
            throw new BizException(ErrorCode.AI_CENTER_TIMEOUT, "AI 中心响应超时：请稍后重试");
        } catch (IOException e) {
            throw new BizException(ErrorCode.AI_CENTER_UNAVAILABLE, "无法连接 AI 中心：请检查地址、服务状态与网络后重试");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(ErrorCode.AI_CENTER_UNAVAILABLE, "AI 中心同步被中断，请稍后重试");
        } catch (RuntimeException e) {
            throw new BizException(ErrorCode.AI_CENTER_UNAVAILABLE, "无法连接 AI 中心：请检查地址、服务状态与网络后重试");
        }
        String body = response.body() == null ? "" : response.body();
        if (response.statusCode() / 100 != 2) {
            String detail = safePeerMessage(body);
            throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE,
                    "AI 中心同步失败（HTTP " + response.statusCode() + "）" + (detail.isEmpty() ? "" : "：" + detail));
        }
        Map<String, Object> result;
        try {
            Object parsed = objectMapper.readValue(body, Object.class);
            if (!(parsed instanceof Map<?, ?> map)) {
                throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE, "AI 中心同步响应不是 JSON 对象");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> typed = (Map<String, Object>) map;
            result = typed;
        } catch (BizException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE, "AI 中心同步响应不是合法 JSON");
        }
        Object code = result.get("code");
        if (!(code instanceof Number number) || number.longValue() != 0L) {
            String message = result.get("message") instanceof String s ? truncate(s, 200) : "";
            throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE,
                    "AI 中心同步失败" + (message.isBlank() ? "（返回码非 0）" : "：" + message));
        }
        Object data = result.get("data");
        if (!(data instanceof Map<?, ?> dataMap)) {
            throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE, "AI 中心同步响应缺少 data");
        }
        Object remoteId = dataMap.get(idField);
        if (!(remoteId instanceof String id) || id.isBlank() || id.length() > 32) {
            throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE,
                    "AI 中心同步响应缺少合法的 " + idField + "（最长 32 字符）");
        }
        boolean created = dataMap.get("created") instanceof Boolean b && b;
        return new RemoteResult(id, created);
    }

    private String safePeerMessage(String body) {
        try {
            Object parsed = objectMapper.readValue(body, Object.class);
            if (parsed instanceof Map<?, ?> map && map.get("message") instanceof String message) {
                return truncate(message, 200);
            }
        } catch (RuntimeException ignored) {
            // 非 JSON 错误体不回显，避免把任意内容带进用户提示
        }
        return "";
    }

    private static String truncate(String value, int max) {
        String trimmed = value == null ? "" : value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max) + "…";
    }

    public record SyncResponse(String worldviewId, boolean created) {
    }

    public record PersonaSyncResponse(String personaId, boolean created) {
    }

    private record RemoteResult(String remoteId, boolean created) {
    }
}
