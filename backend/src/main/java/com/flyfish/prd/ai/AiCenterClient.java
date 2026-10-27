package com.flyfish.prd.ai;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.config.AiCenterProperties;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/**
 * 出站 AI 中心客户端（批次 39 / D28，契约 §46.2；协议见 {@code docs/AI中心协议.md}）。
 *
 * 三个刻意的选择：
 * 1. **同步一次往返**：协议只有一种形态（一次请求 → 一次回执），不做流式、不做回调；
 * 2. **用 JDK 自带的 {@link HttpClient}**：项目惯例「能不加依赖就不加」，而它已够用
 *    （超时、请求头、状态码都在）；
 * 3. **失败一律转成本项目的错误码**（{@code 50200} / {@code 50201} / {@code 50202}），
 *    不把底层异常漏给调用方——主持人看到的必须是统一包装。
 */
@Component
public class AiCenterClient {

    private final AiCenterProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public AiCenterClient(AiCenterProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.max(500L, properties.getDecisionTimeoutMs())))
                .build();
    }

    public boolean isConfigured() {
        return properties.isEnabled() && !properties.getBaseUrl().isBlank();
    }

    /**
     * 发起一次决策请求，返回回执原文（JSON 字符串）。
     *
     * @param payloadJson 请求体（由服务层组装并已序列化，含 requestId / attemptNo）
     */
    public String requestDecision(String payloadJson) {
        if (!isConfigured()) {
            throw new BizException(ErrorCode.AI_CENTER_UNAVAILABLE, "AI 中心未配置（app.ai-center）");
        }
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(properties.getBaseUrl() + "/v1/decisions"))
                .timeout(Duration.ofMillis(properties.getDecisionTimeoutMs()))
                .header("Content-Type", "application/json")
                .header("X-AI-Center-Secret", properties.getSharedSecret())
                .header("X-AI-Center-Protocol", AiCodes.PROTOCOL_VERSION)
                .POST(HttpRequest.BodyPublishers.ofString(payloadJson))
                .build();
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (java.net.http.HttpConnectTimeoutException e) {
            // 批次 46 收口（契约 §46.2「超时」补注）：**TCP 建连超时属于「连接失败」**，不是
            // 「决策超时」——`HttpConnectTimeoutException` 是 `HttpTimeoutException` 的子类，
            // 必须先于它捕获，否则「AI 中心不在（端口不通）」会被误报成 `50201`（决策超时）。
            throw new BizException(ErrorCode.AI_CENTER_UNAVAILABLE,
                    "AI 中心连接超时（建连阶段）：" + e.getMessage());
        } catch (java.net.http.HttpTimeoutException e) {
            throw new BizException(ErrorCode.AI_CENTER_TIMEOUT);
        } catch (IOException e) {
            throw new BizException(ErrorCode.AI_CENTER_UNAVAILABLE, "AI 中心不可用：" + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(ErrorCode.AI_CENTER_UNAVAILABLE, "AI 中心调用被中断");
        }
        if (response.statusCode() / 100 != 2) {
            throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE,
                    "AI 中心返回 HTTP " + response.statusCode());
        }
        return response.body();
    }

    /** 把回执原文解析成 Map；不可解析 → {@code 50202}。 */
    public Map<String, Object> parseResponse(String responseJson) {
        try {
            Object parsed = objectMapper.readValue(responseJson, Object.class);
            if (!(parsed instanceof Map<?, ?> map)) {
                throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE, "回执不是 JSON 对象");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> typed = (Map<String, Object>) map;
            return typed;
        } catch (BizException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE, "回执不可解析");
        }
    }

    public String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (RuntimeException e) {
            throw new BizException(ErrorCode.INTERNAL, "序列化失败：" + e.getMessage());
        }
    }
}
