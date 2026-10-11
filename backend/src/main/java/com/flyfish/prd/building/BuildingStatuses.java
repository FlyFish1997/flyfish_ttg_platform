package com.flyfish.prd.building;

/**
 * 建筑与建筑格子用的状态码值。
 *
 * **两组字典，别混用**：
 *
 * | 用在哪 | 字典 | 码值 |
 * |---|---|---|
 * | `T_BUILDING.status`（建筑自身） | `BUILDING_STATUS` | 启用 / 停用 / **已删除** |
 * | `T_BUILDING_CELL.status` / `T_MAP_BUILDING_CELL.status`（格子） | `ENABLE_STATUS` | 只有「启用」 |
 *
 * 建筑原本与其它「定义表」共用 `ENABLE_STATUS`；2026-10-11 用户要求「建筑可删除」之后，
 * 它长出了自己的生命周期（启用 / 停用 / 已删除），于是**单独建了 `BUILDING_STATUS` 字典**——
 * 不往共用的 `ENABLE_STATUS` 里塞「已删除」，否则地图格子、种族、职业那些下拉会冒出这个码值。
 *
 * 与 `ShelfStatuses` / `UserStatuses` 同理：真源在 {@code tools/schema/seeds/dict.json}，
 * 这里只是代码里的名字。
 *
 * 落位自己的三态（完好 / 已摧毁 / 已撤下）是第三套字典，在 {@link MapBuildingStatuses}。
 */
public final class BuildingStatuses {

    // ---- 建筑自身（字典 BUILDING_STATUS：启用 / 停用 / 已删除）----

    public static final String ENABLED = "ENABLED";
    public static final String DISABLED = "DISABLED";

    /**
     * 已删除（约定 2：**是状态不是删行**）。
     *
     * 删了之后建筑**对所有人不可见**（`/mine` 不再返回、`GET /{id}` → 40408），
     * 也不能被摆放（40902）、不能授权 / 复制——行留着，只是从列表里隐藏。
     */
    public static final String DELETED = "DELETED";

    // ---- 格子（字典 ENABLE_STATUS：目前只会是「启用」）----

    /**
     * 建筑格子 / 落位格子的 `status`。
     *
     * 单独起个名字而不是复用 {@link #ENABLED}：那个名字现在属于 `BUILDING_STATUS` 字典，
     * 拿它去写格子会让人以为格子也有「已删除」。**没有任何接口能改格子的这个字段**，
     * 它只是建格子 / 物化时照抄的占位值。
     */
    public static final String CELL_ENABLED = "ENABLED";

    private BuildingStatuses() {
    }
}
