package com.flyfish.prd.profession;

/**
 * 职业定义的状态码值，对应字典 {@code ENABLE_STATUS}。
 *
 * 与 {@code Roles} / {@code ItemStatuses} / {@code RaceStatuses} 同理：真源在
 * {@code tools/schema/seeds/dict.json}，这里只是代码里引用它时的名字。
 */
public final class ProfessionStatuses {

    public static final String ENABLED = "ENABLED";
    public static final String DISABLED = "DISABLED";

    private ProfessionStatuses() {
    }
}
