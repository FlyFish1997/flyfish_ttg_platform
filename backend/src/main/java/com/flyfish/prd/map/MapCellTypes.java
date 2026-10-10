package com.flyfish.prd.map;

/**
 * 格子类型码值，对应字典 {@code MAP_CELL_TYPE}。
 *
 * 注意字典里的口径：**「可不可以到达」由同一行的 `passable` 单独表达，不靠类型推**——
 * 水域可能可涉水、也可能不可，两者不是一回事。所以 {@code WATER} 不等于"不可通行"。
 *
 * 五个码值同样是**占位**（Q-61），「格子的类型到底有哪些、怎么影响战斗」定稿后
 * 在这里增删码值即可，不用迁移表。
 */
public final class MapCellTypes {

    public static final String FLOOR = "FLOOR";
    public static final String WALL = "WALL";
    public static final String OBSTACLE = "OBSTACLE";
    public static final String WATER = "WATER";
    public static final String RUINS = "RUINS";

    private MapCellTypes() {
    }
}
