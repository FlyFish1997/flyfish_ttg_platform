package com.flyfish.prd.map;

/**
 * 格子类型码值，对应字典 {@code MAP_CELL_TYPE}（真源：`tools/schema/seeds/dict.json`）。
 *
 * # 九个码值（D158 / 批次 134 拍板前八个、废止 FLOOR / WALL；2026-12-18 用户追加 SNOW 雪地）
 *
 * GRASS 草地 / SOIL 泥土地 / STONE 石头地 / WOOD 木板地 / SWAMP 沼泽 / WATER 水域 /
 * RUINS 废墟 / OBSTACLE 障碍物 / SNOW 雪地。这九个决定地图上这一格显示哪张默认底图
 * （{@code DefaultAssets#cellTypeImageUrl}，读端点 {@code GET /api/assets/defaults/cell-types}）。
 *
 * # 通行性：默认值在这里，判定仍在格子的 `passable` 列
 *
 * {@link #defaultPassable(String)} 只给**建图 / 补建格子时填的默认值**：
 * {@code WATER} 与 {@code OBSTACLE} 不可通行（0），其余七类（含 SNOW 雪地）可通行（1）。
 * 它**不**参与任何运行时判定——能不能走到某格永远看那一格自己的 {@code passable}，
 * 因为同一个类型可能逐格不同（水域可能可涉水、也可能不可）。
 *
 * 废止 FLOOR / WALL 的代价：旧库里的历史行不会被自动改写，所以升级必须
 * **-Reset 重建**（口径已由用户拍板）。
 */
public final class MapCellTypes {

    public static final String GRASS = "GRASS";
    public static final String SOIL = "SOIL";
    public static final String STONE = "STONE";
    public static final String WOOD = "WOOD";
    public static final String SWAMP = "SWAMP";
    public static final String WATER = "WATER";
    public static final String RUINS = "RUINS";
    public static final String OBSTACLE = "OBSTACLE";
    /** 雪地（2026-12-18 用户追加的第 9 个内置格类型；默认底图 cell-snow.png）。 */
    public static final String SNOW = "SNOW";

    /** 不可通行的类型码值（{@link #defaultPassable(String)} 返回 0 的那几个）。 */
    private static final java.util.Set<String> IMPASSABLE_BY_DEFAULT =
            java.util.Set.of(WATER, OBSTACLE);

    private MapCellTypes() {
    }

    /**
     * 某一类型的**默认通行性**：{@code WATER} / {@code OBSTACLE} = 0，其余 = 1。
     *
     * 用途只有一处——建图与「不存在则建」的补建格子（{@link MapService#defaultCell}）。
     * 刻意不把「不可通行」写进类型定义：通行性逐格可覆盖，这里的返回值只是**起手值**。
     * 未知码值（历史脏值 / 管理员新增的字典码值）同样按 1 兜底，与体力消耗的兜底方向一致
     * （{@code CellTypeStaminaService} 对新增码值默认 1）。
     */
    public static int defaultPassable(String cellType) {
        return cellType != null && IMPASSABLE_BY_DEFAULT.contains(cellType.trim()) ? 0 : 1;
    }
}
