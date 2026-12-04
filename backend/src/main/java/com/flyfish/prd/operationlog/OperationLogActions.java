package com.flyfish.prd.operationlog;

/**
 * 操作日志用的码值（契约 §30.2）。
 *
 * - 动作类别取字典 **`OPERATION_ACTION`**，本批只有 1 个码值 `MAP_BUILDING_RESTORE`；
 * - 目标类型用**字符串常量**而不是新字典：契约只对 `action_type` 指定了字典，
 *   `target_type` 是「如 `MAP_BUILDING`」的说明性字段（D34 起还会出现 `WAREHOUSE` / `USER`）。
 *
 * 真源在 {@code tools/schema/seeds/dict.json}，这里只是代码里的名字——别把字典码值
 * 直接写成散落的裸字符串，否则下一批改名时又得全仓搜。
 */
public final class OperationLogActions {

    /** 动作类别所属字典（契约 §30.2）。 */
    public static final String DICT_TYPE = "OPERATION_ACTION";

    /** 「整栋复原」（D33，本批唯一写入的动作）。 */
    public static final String MAP_BUILDING_RESTORE = "MAP_BUILDING_RESTORE";

    /**
     * 「仓库容量调整」（D34 契约 §31.4）。
     *
     * 本批**只有容量调整**写操作日志；发放 / 搬运刻意不写（§31.1「不做」与 §31.9 效力边界 ②）。
     */
    public static final String WAREHOUSE_CAPACITY_ADJUST = "WAREHOUSE_CAPACITY_ADJUST";

    /**
     * 「战斗经验结算」（D42，契约 §38.7）：一场战斗结束时**每人一行**——
     * 自动判定与店家手动 `finish` 都走这一条，`ABORTED` 不写。
     */
    public static final String BATTLE_EXP_GRANT = "BATTLE_EXP_GRANT";

    /** 「角色经验调整」（契约 §38.3 第 5 行）：店家手动补发 / 修正。 */
    public static final String CHAR_EXP_ADJUST = "CHAR_EXP_ADJUST";

    /** 「恢复可战斗」（契约 §38.3 第 4 行）：店家手动把战役角色卡置回可战斗。 */
    public static final String BATTLE_COMBAT_RESTORE = "BATTLE_COMBAT_RESTORE";

    /**
     * 「角色升级」（批次 84，契约 §81.3 / 业务规则 §37 R1）：**手动升级端点**写一行。
     *
     * 与 {@link #BATTLE_EXP_GRANT} / {@link #CHAR_EXP_ADJUST} 分开：那两个是**经验到账**，
     * 批次 84 起到账不再升级；等级的每一次变化只能由本动作解释（可连点 = 可多行）。
     */
    public static final String CHAR_LEVEL_UP = "CHAR_LEVEL_UP";

    /**
     * 「属性点加点」（批次 84，契约 §81.3 / 业务规则 §37 R2）：五项增量各一条日志，
     * `detail` 带五项前后值与属性点前后值；**升级本身不发点**，发点由 {@link #CHAR_LEVEL_UP} 解释。
     */
    public static final String CHAR_ATTR_ALLOCATE = "CHAR_ATTR_ALLOCATE";

    /**
     * 「物品使用（战斗外）」（D53，契约 §39.4 第 6 条）：**只在战斗外**写操作日志；
     * 战斗内的使用物品写 `T_BATTLE_ACTION`（不另写日志）。
     */
    public static final String ITEM_USE = "ITEM_USE";

    /**
     * 「技能施放（战斗外）」（D53，契约 §39.5 第 6 条）：战斗外只扣点 + 审计，
     * 不生成增益、不改生命值；战斗内的施放写 `T_BATTLE_ACTION`。
     */
    public static final String SKILL_CAST = "SKILL_CAST";

    /**
     * 「AI 决策处置」（D28，契约 §46.9 第 8 条）：通过 / 打回 / 代打 / 恢复 / 异议 / 回滚
     * 都写一行。**发起决策本身不写**——请求与回执原文已经在 {@code T_AI_DECISION} 里（三段式），
     * 再抄一份就是第二个来源。
     *
     * （D71，契约 §51.3 / §51.5）起这一条**还承载「自动暂停托管」与「重新开启托管」**：
     * 字典 {@code OPERATION_ACTION} 本批**不加码值**（契约写死「字典 170 不变」），
     * 区分方式在 `detail.action`（{@link com.flyfish.prd.ai.AiCodes#AUTO_PAUSE_ACTION} /
     * {@link com.flyfish.prd.ai.AiCodes#AUTO_RESUME_ACTION}），`operator_id` 用
     * {@link #SYSTEM_OPERATOR} 标「系统写入」。
     */
    public static final String AI_DECISION_REVIEW = "AI_DECISION_REVIEW";

    /**
     * 系统操作者（D71，契约 §51.3「操作者 = 系统」）：没有登录用户的写入
     * （目前只有调度器的「失败自动暂停托管」）。与真实 `user_id`（32 位 UUID 去横杠）不会撞值。
     */
    public static final String SYSTEM_OPERATOR = "SYSTEM";

    /**
     * 「视野共享开关」（D167 / 契约 §140.4）：店家开 / 关某个 NPC 的视野共享时写一行。
     * `detail` 带 `shared`（布尔）与 `campaignCharacterId`。
     */
    public static final String CHAR_VISION_SHARE = "CHAR_VISION_SHARE";

    /** 目标类型：AI 决策（`T_AI_DECISION.decision_id`）。 */
    /**
     * 代打（契约 §55.5）：店家替**别人的卡**（通常是玩家的玩家卡）行动时写一行。
     *
     * 为什么必须留痕：「主持人能替玩家打牌」是**例外**不是本职（用户 2026-10-29 手测指出
     * 店家不该能操作玩家卡，待办 D76 ②）。`detail` 带 `battleId` / `actorCampaignCharacterId` /
     * `actorOwnerUserId`，用于事后回答「这一步是谁的操作」。
     * 字典 `OPERATION_ACTION` 本批**不加码值**（与 §51.3 同一条纪律：动作细分走 `detail`）。
     */
    /** 代打审计的目标是**这场战斗**（target_type = BATTLE、target_id = battle_id）。 */
    public static final String TARGET_BATTLE = "BATTLE";

    public static final String BATTLE_HOST_ACTION = "BATTLE_HOST_ACTION";

    public static final String TARGET_AI_DECISION = "AI_DECISION";

    /** 目标类型：战役（`T_CAMPAIGN.campaign_id`）——AI 托管配置的变更落点。 */
    public static final String TARGET_CAMPAIGN = "CAMPAIGN";

    /** 目标类型：建筑落位（`T_MAP_BUILDING` 的主键）。 */
    public static final String TARGET_MAP_BUILDING = "MAP_BUILDING";

    /** 目标类型：用户（`T_USER.user_id`）——仓库容量调整时指向**目标玩家**（§31.4）。 */
    public static final String TARGET_USER = "USER";

    /**
     * 目标类型：角色卡（`T_CHARACTER.character_id`）——战斗经验结算的落点（契约 §38.7：
     * `target_type = CHARACTER`、`target_id = character_id`）。
     */
    public static final String TARGET_CHARACTER = "CHARACTER";

    /**
     * 目标类型：战役角色卡（`T_CAMPAIGN_CHARACTER.campaign_character_id`）——
     * 恢复可战斗（契约 §38.3 明写 `target_type = CAMPAIGN_CHARACTER`）与手调经验。
     */
    public static final String TARGET_CAMPAIGN_CHARACTER = "CAMPAIGN_CHARACTER";

    private OperationLogActions() {
    }
}
