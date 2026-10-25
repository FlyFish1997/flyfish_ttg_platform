package com.flyfish.prd.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * AI 中心接入配置（批次 39 / D28，契约 §46.2）。
 *
 * 口径「共享密钥、配置项控制」（2026-10-22 用户拍板）——**地址与密钥不进库**，
 * 全部走配置项，因此没有管理界面，也不需要迁移。
 *
 * 默认关闭：`app.ai-center.enabled=false`。关闭时发起决策一律 `40941`。
 */
@Component
@ConfigurationProperties(prefix = "app.ai-center")
public class AiCenterProperties {

    /** 是否启用 AI 决策通道。 */
    private boolean enabled = false;

    /** AI 中心根地址（本地 / 内网）；末尾斜杠会被去掉。 */
    private String baseUrl = "";

    /** 共享密钥，出站请求头 `X-AI-Center-Secret` 带它。 */
    private String sharedSecret = "";

    /** 决策超时（毫秒）。口径定 5 秒。 */
    private long decisionTimeoutMs = 5000L;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getBaseUrl() {
        return baseUrl == null ? "" : baseUrl.trim().replaceAll("/+$", "");
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getSharedSecret() {
        return sharedSecret == null ? "" : sharedSecret;
    }

    public void setSharedSecret(String sharedSecret) {
        this.sharedSecret = sharedSecret;
    }

    public long getDecisionTimeoutMs() {
        return decisionTimeoutMs;
    }

    public void setDecisionTimeoutMs(long decisionTimeoutMs) {
        this.decisionTimeoutMs = decisionTimeoutMs;
    }
}
