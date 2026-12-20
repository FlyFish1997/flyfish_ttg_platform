package com.flyfish.prd.ai.decision;

/** AI 托管配置与角色指定接口的传输对象（PRD-09）。 */
public final class AiHostingDtos {

    private AiHostingDtos() {
    }

    /** 战役级托管开关请求；旧自动轮转字段不再接收。 */
    public record SaveConfigRequest(Boolean aiEnabled) {
    }

    public record ConfigView(String campaignId, boolean aiEnabled) {
    }

    /** 角色级托管指定请求。 */
    public record HostingRequest(Boolean enabled) {
    }

    public record HostingView(String campaignId, String campaignCharacterId, boolean enabled) {
    }
}
