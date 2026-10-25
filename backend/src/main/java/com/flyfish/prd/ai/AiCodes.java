package com.flyfish.prd.ai;

/**
 * AI 托管用的码值常量（批次 39 / D28，契约 §46）。
 *
 * 与字典 {@code AI_DECISION_STATUS} / {@code AI_ACTION_TYPE} / {@code AI_REVIEW_SCOPE} /
 * {@code AI_NARRATIVE_STATUS} 一一对应——**这���是编译期名字，不是第二份真源**：
 * 真源仍是 {@code tools/schema/seeds/dict.json}。
 */
public final class AiCodes {

    // ---------- 决策状态（AI_DECISION_STATUS）----------
    public static final String PENDING_REVIEW = "PENDING_REVIEW";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";
    public static final String OVERRIDDEN = "OVERRIDDEN";
    public static final String EXECUTED = "EXECUTED";
    public static final String SUSPENDED = "SUSPENDED";
    public static final String ROLLED_BACK = "ROLLED_BACK";
    public static final String FAILED = "FAILED";

    // ---------- 动作类型（AI_ACTION_TYPE）----------
    public static final String SAY = "SAY";
    public static final String NARRATE = "NARRATE";
    public static final String MOVE = "MOVE";
    public static final String ATTACK = "ATTACK";
    public static final String USE_ITEM = "USE_ITEM";
    public static final String END_TURN = "END_TURN";

    /** 合法动作清单的顺序（也是「内容类别」审核规则的取值范围）。 */
    public static final java.util.List<String> ACTION_TYPES =
            java.util.List.of(SAY, NARRATE, MOVE, ATTACK, USE_ITEM, END_TURN);

    /** 叙事类动作：只写叙事消息，不进战斗行动表。 */
    public static final java.util.List<String> NARRATIVE_ACTIONS = java.util.List.of(SAY, NARRATE);

    // ---------- 审核范围（AI_REVIEW_SCOPE）----------
    public static final String SCOPE_ACTION_TYPE = "ACTION_TYPE";
    public static final String SCOPE_CHARACTER = "CHARACTER";

    // ---------- 叙事消息状态（AI_NARRATIVE_STATUS）----------
    public static final String NARRATIVE_VISIBLE = "VISIBLE";
    public static final String NARRATIVE_ROLLED_BACK = "ROLLED_BACK";

    /** 协议版本（见 {@code docs/AI中心协议.md}）。 */
    public static final String PROTOCOL_VERSION = "1.0";

    /** 人审超时（秒）。口径定死 60 秒（业务规则 §18.2 第 3 条）。 */
    public static final long REVIEW_TIMEOUT_SECONDS = 60L;

    /** 打回上限：最多 3 次尝试（业务规则 §18.2 第 4 条）。 */
    public static final int MAX_ATTEMPT = 3;

    private AiCodes() {
    }
}
