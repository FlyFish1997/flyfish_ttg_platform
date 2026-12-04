package com.flyfish.prd.campaign;

/**
 * 视野的传输对象（D167 / 契约 §140）。
 *
 * <p>与 {@link CampaignCharacterDtos} 同一套纪律：只放读视图与最小写请求体。
 */
public final class VisionDtos {

    private VisionDtos() {
    }

    /**
     * 写入探索记忆的请求（契约 §140.4）：只有 {@code mapId} 一项。
     *
     * <p>本次可见格**不在请求里**——服务端按调用者身份重算，玩家传什么都不会扩大探索范围。
     */
    public record ExploreRequest(String mapId) {
    }

    /** 写入探索记忆的回执。 */
    public record ExploreView(int newlyExplored, int exploredCount) {
    }

    /**
     * 店家开 / 关视野共享的请求（契约 §140.4）。
     *
     * <p>{@code shared} 声明成 {@link Object} 是**故意的**（与 {@code ExpAdjustRequest#amount} 同一理由）：
     * 非法类型必须在服务层落 {@code 40000}，而不是反序列化阶段被兜底成 {@code 50000}。
     */
    public record ShareRequest(Object shared) {
    }
}
