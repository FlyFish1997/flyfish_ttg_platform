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

    // ---------- 自动轮转（批次 45 / D71，契约 §51）----------

    /**
     * `detail.action` 的取值：**调度器自动暂停托管**（契约 §51.3 失败处理）。
     *
     * 为什么不加新字典码值：契约 §51.5 明写「错误码不变（113）」「不写新的审计表」，
     * `T_OPERATION_LOG.action_type` 继续复用既有 {@code AI_DECISION_REVIEW}（字典码值不加），
     * 「这一次是暂停」由 `detail.action` 区分——恢复动作走既有 `PUT ai/config`，
     * 它的日志 `detail.action` 是 {@code auto_resume}。
     */
    public static final String AUTO_PAUSE_ACTION = "auto_pause";

    /** 与 {@link #AUTO_PAUSE_ACTION} 成对：主持人重新开启托管（`PUT ai/config`，契约 §51.3 恢复）。 */
    public static final String AUTO_RESUME_ACTION = "auto_resume";

    /** 自动轮转间隔秒数的缺省值（契约 §51.4；`PUT` 缺省 = 3）。 */
    public static final int DEFAULT_AUTO_ROTATION_INTERVAL_SECONDS = 3;

    /** 自动轮转间隔秒数的下界（应用层校验第 67 条；越界 → `40000`）。 */
    public static final int MIN_AUTO_ROTATION_INTERVAL_SECONDS = 1;

    /** 自动轮转间隔秒数的上界（同上）。 */
    public static final int MAX_AUTO_ROTATION_INTERVAL_SECONDS = 60;

    /** 调度器 tick 的下界（毫秒；契约 §51.3「范围 500..60000，越界启动失败」）。 */
    public static final long MIN_AUTO_ROTATION_TICK_MS = 500L;

    /** 调度器 tick 的上界（毫秒；同上）。 */
    public static final long MAX_AUTO_ROTATION_TICK_MS = 60_000L;

    /**
     * 「失败 → 自动暂停托管」的错误码集合（契约 §51.3 / 口径 3）：
     * `50200` 不可用 / `50201` 超时 / `50202` 回执非法。其它错误（参数、状态冲突）
     * 说明是数据问题而不是 AI 中心不可用，**不暂停**。
     */
    public static final java.util.Set<Integer> AUTO_PAUSE_ERROR_CODES =
            java.util.Set.of(50200, 50201, 50202);

    /** 这个错误码是否触发「自动暂停托管」（契约 §51.3）。 */
    public static boolean isAutoPauseCode(Integer code) {
        return code != null && AUTO_PAUSE_ERROR_CODES.contains(code);
    }

    private AiCodes() {
    }
}
