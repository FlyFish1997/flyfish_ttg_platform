package com.flyfish.prd.aicenter;

import jakarta.validation.constraints.Size;

/**
 * AI 中心配置接口的传输对象。
 *
 * <p>响应只有 {@code baseUrl / aiCenterUserId / hasAuthToken / configured} 四项：
 * 永远不返回鉴权 Token 的明文、密文或片段。
 */
public final class AiCenterAdminConfigDtos {

    private AiCenterAdminConfigDtos() {
    }

    /**
     * 更新请求。{@code authToken} 为 null / 空串 / 全空白时保留已保存的旧 Token；
     * {@code baseUrl} 与 {@code aiCenterUserId} 传空即清空对应项。
     */
    public record UpdateAiCenterConfigRequest(
            @Size(max = 500) String baseUrl,
            @Size(max = 128) String aiCenterUserId,
            @Size(max = 2048) String authToken) {
    }

    /**
     * 配置视图。{@code hasAuthToken} 只表示是否存有 Token；{@code configured} 表示三项齐全。
     */
    public record AiCenterConfigView(
            String baseUrl,
            String aiCenterUserId,
            boolean hasAuthToken,
            boolean configured) {
    }
}
