package com.flyfish.prd.map;

/**
 * 地图与格子的状态码值，对应字典 {@code ENABLE_STATUS}。
 *
 * 与 {@code Roles} / {@code ContentStatuses} / {@code ShelfStatuses} 同理：
 * 真源在 {@code tools/schema/seeds/dict.json}，这里只是代码里引用它时的名字。
 *
 * 地图与格子共用同一组码值——它们的状态表达的是同一件事（这一行还能不能用），
 * 没必要各造一套同义词。
 */
public final class MapStatuses {

    public static final String ENABLED = "ENABLED";
    public static final String DISABLED = "DISABLED";

    private MapStatuses() {
    }
}
