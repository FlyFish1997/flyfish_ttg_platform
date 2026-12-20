package com.flyfish.prd.ai;

/**
 * AI 行动调用状态码值（字典 {@code AI_ACTION_CALL_STATUS}；真源是 tools/schema/seeds/dict.json）。
 * 仅承载 {@code T_AI_ACTION_CALL.status} 的命名常量，不是第二份字典定义。
 */
public final class AiActionCallStatuses {

    /** 已落占位行，等待 AI 中心响应。 */
    public static final String REQUESTING = "REQUESTING";
    /** 模型返回的工具调用非法或被行动规则拒绝（拒绝原因写入 reject_reason）。 */
    public static final String REJECTED = "REJECTED";
    /** 已由 PRD 行动引擎成功执行（action_id 指向行动记录）。 */
    public static final String EXECUTED = "EXECUTED";
    /** 超时、连接失败、模型失败、响应非法等请求级失败。 */
    public static final String FAILED = "FAILED";
    /** 在途请求的迟到响应已被丢弃（主持人接管、取消托管或暂停战役后）。 */
    public static final String ABANDONED = "ABANDONED";

    private AiActionCallStatuses() {
    }
}
