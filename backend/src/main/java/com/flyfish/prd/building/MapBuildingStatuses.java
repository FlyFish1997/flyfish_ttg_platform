package com.flyfish.prd.building;

/**
 * 落位状态码值，对应字典 {@code MAP_BUILDING_STATUS}。
 *
 * 状态图（单向，见 {@code docs/接口契约.md} §7.2）：
 *
 * ```
 * INTACT ──摧毁──▶ DESTROYED
 *    │                 │
 *    └────撤下─────────┴──▶ REMOVED
 * ```
 *
 * - **摧毁只认 {@code INTACT}**：已摧毁 / 已撤下都不能再摧毁 → 40902；
 * - **撤下认「完好」和「已摧毁」**（2026-10-11 放宽）：撤下是"让位"，废墟也该能从地图上清掉；
 *   此前只允许完好，导致"一栋被打成废墟的建筑既删不掉（40907 把已摧毁也算生效落位）
 *   也撤不掉（40902）"的死路；
 * - **{@code REMOVED} 是唯一的终态**，不能再撤下、也不能再摧毁。
 */
public final class MapBuildingStatuses {

    /** 完好：这是唯一「占着格子」的状态——重叠判定只看它。 */
    public static final String INTACT = "INTACT";

    /** 已摧毁：整栋的格子降级为废墟（{@code MapCellTypes.RUINS}）。 */
    public static final String DESTROYED = "DESTROYED";

    /**
     * 已撤下：格子数据原样留着，读取时按状态决定不再采用（露出地图底色）。
     *
     * 它同时是"不再占格子、不算建筑格"的依据——所以撤下之后同一位置可以重新落位别的建筑。
     */
    public static final String REMOVED = "REMOVED";

    private MapBuildingStatuses() {
    }
}
