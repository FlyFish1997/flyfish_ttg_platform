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
     * 「仓库容量调整」（D34，批次 24，契约 §31.4）。
     *
     * 本批**只有容量调整**写操作日志；发放 / 搬运刻意不写（§31.1「不做」与 §31.9 效力边界 ②）。
     */
    public static final String WAREHOUSE_CAPACITY_ADJUST = "WAREHOUSE_CAPACITY_ADJUST";

    /** 目标类型：建筑落位（`T_MAP_BUILDING` 的主键）。 */
    public static final String TARGET_MAP_BUILDING = "MAP_BUILDING";

    /** 目标类型：用户（`T_USER.user_id`）——仓库容量调整时指向**目标玩家**（§31.4）。 */
    public static final String TARGET_USER = "USER";

    private OperationLogActions() {
    }
}
