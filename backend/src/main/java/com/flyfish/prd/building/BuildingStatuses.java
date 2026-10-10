package com.flyfish.prd.building;

/**
 * 建筑与建筑格子用的启用状态码值，对应字典 {@code ENABLE_STATUS}。
 *
 * 与 {@code ShelfStatuses} / {@code UserStatuses} 同理：真源在
 * {@code tools/schema/seeds/dict.json}，这里只是代码里的名字。
 *
 * 落位自己的三态（完好 / 已摧毁 / 已撤下）是另一套字典，在 {@link MapBuildingStatuses}。
 */
public final class BuildingStatuses {

    public static final String ENABLED = "ENABLED";
    public static final String DISABLED = "DISABLED";

    private BuildingStatuses() {
    }
}
