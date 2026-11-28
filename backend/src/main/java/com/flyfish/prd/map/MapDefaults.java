package com.flyfish.prd.map;

/**
 * 建图相关的**默认值常量**，对应 §6.2「建图默认格」。
 *
 * 为什么单独放一个类而不是散在建图代码里：这些值是**占位常量、不是规则**——
 * `cell_type=GRASS` / `passable=1` / `move_cost=1` / `status=ENABLED` 都是
 * 「Q-67（战斗规则）还没定稿」时先填上的东西。集中在一处，等规则定稿后
 * **只改这一个文件**，不用去翻服务层每一个 `new MapCellEntity()`。
 *
 * 尺寸上限同样是口径而不是实现细节：`1..200` 且 `n×m ≤ 40000`。
 * （附注：两个维度都不超过 200 时，乘积最大就是 200×200=40000，所以乘积那条判断
 * 在当前口径下**恒不触发**；保留它是防御性的——万一将来放宽单维上限，乘积这条还在。）
 */
public final class MapDefaults {

    // ---- 尺寸 ----

    /** 单维下限。0 行或 0 列的地图没有意义。 */
    public static final int MIN_DIMENSION = 1;

    /** 单维上限：「一行一格，40k 格已是单次请求能承受的上限」。 */
    public static final int MAX_DIMENSION = 200;

    /** 格子总数上限（行 × 列）。 */
    public static final int MAX_CELLS = 40000;

    // ---- 建图生成的默认格 ----

    /** 建图默认格类型：D158 / 批次 134 起是草地（旧口径的 `FLOOR` 已废止）。 */
    public static final String CELL_TYPE = MapCellTypes.GRASS;

    /**
     * 默认通行性（草地可通行）。
     *
     * ⚠️ 建图**不再**用它取默认格：{@link MapService#defaultCell} 改用
     * {@link MapCellTypes#defaultPassable(String)}，因为通行性默认值本来就随类型走
     * （水域 / 障碍物 = 0）。这个常量保留，是给「读不到格子时的兜底」那些地方用的
     * （{@code PositionService} / {@code AiSnapshotBuilder}：格子行缺失时按可通行算）。
     */
    public static final int PASSABLE = 1;
    public static final int MOVE_COST = 1;
    public static final String CELL_STATUS = MapStatuses.ENABLED;

    // ---- 地图自身的默认值 ----

    public static final String MAP_STATUS = MapStatuses.ENABLED;

    // ---- 文本列长度（与 schema.sql 的列长度一致，超长会 500，所以要提前拦成 40000）----

    public static final int MAX_NAME_LENGTH = 200;
    public static final int MAX_TYPE_LENGTH = 64;
    public static final int MAX_EFFECT_DESC_LENGTH = 2000;

    private MapDefaults() {
    }
}
