package com.flyfish.prd.worldview;

/**
 * 世界观模块的两个状态码值，对应字典 {@code WORLDVIEW_STATUS} 与 {@code SHARE_STATUS}
 * （批次 35 / D31，契约 §42.2）。
 *
 * 与 {@code Roles} / {@code ContentStatuses} / {@code ShelfStatuses} 同理：
 * 真源在 {@code tools/schema/seeds/dict.json}，这里只是代码里的名字。
 *
 * `SHARE_STATUS` 与剧本分享**共用同一组码值**（ACTIVE / REVOKED），但记录分别落在
 * `T_WORLDVIEW_SHARE` 与 `T_SCENARIO_SHARE` 两张表上，语义各自独立。
 */
public final class WorldviewStatuses {

    // ---- 世界观（WORLDVIEW_STATUS）----

    /** 启用：可被挂载。 */
    public static final String WORLDVIEW_ENABLED = "ENABLED";

    /** 停用：不能新挂载；已挂剧本的发布 / 读取 / 快照不受影响。 */
    public static final String WORLDVIEW_DISABLED = "DISABLED";

    // ---- 授权（SHARE_STATUS）----

    /** 有效授权。注意**有效性还要看** `from_user_id = 世界观当前 creator_id`（读取时判定）。 */
    public static final String SHARE_ACTIVE = "ACTIVE";

    /** 已撤回（或转让后顺手作废）。行保留，重新授权时复用同一行。 */
    public static final String SHARE_REVOKED = "REVOKED";

    private WorldviewStatuses() {
    }
}
