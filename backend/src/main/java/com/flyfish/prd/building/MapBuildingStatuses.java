package com.flyfish.prd.building;

/**
 * 落位状态码值，对应字典 {@code MAP_BUILDING_STATUS}。
 *
 * 三态是**单向**的：{@code INTACT → DESTROYED}（摧毁）或 {@code INTACT → REMOVED}（撤下），
 * 两个终态都回不去（见 {@code docs/接口契约.md} §7.2）。
 * 这条单向性就是应用层校验里「已摧毁 / 已撤下的落位不能再摧毁或撤下 → 40902」的落点。
 */
public final class MapBuildingStatuses {

    /** 完好：这是唯一「占着格子」的状态——重叠判定只看它。 */
    public static final String INTACT = "INTACT";

    /** 已摧毁：整栋的格子降级为废墟（{@code MapCellTypes.RUINS}）。 */
    public static final String DESTROYED = "DESTROYED";

    /** 已撤下：格子数据原样留着，读取时按状态决定不再采用（露出地图底色）。 */
    public static final String REMOVED = "REMOVED";

    private MapBuildingStatuses() {
    }
}
