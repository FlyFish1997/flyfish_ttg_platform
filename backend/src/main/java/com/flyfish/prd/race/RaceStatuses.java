package com.flyfish.prd.race;

/**
 * 种族定义的状态码值，对应字典 {@code ENABLE_STATUS}。
 *
 * 与 {@code Roles} / {@code ItemStatuses} / {@code MapStatuses} 同理：真源在
 * {@code tools/schema/seeds/dict.json}，这里只是代码里引用它时的名字。
 *
 * 种族与职业、物品共用同一组码值——它们的状态表达的是同一件事（这条定义还能不能用），
 * 没必要各造一套同义词（{@code ItemStatuses} 的类注释里已写死这条口径）。
 */
public final class RaceStatuses {

    public static final String ENABLED = "ENABLED";
    public static final String DISABLED = "DISABLED";

    private RaceStatuses() {
    }
}
