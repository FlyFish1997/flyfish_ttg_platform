package com.flyfish.prd.user;

/**
 * 用户状态码值，对应字典 {@code USER_STATUS}。
 *
 * 与 {@code Roles} 同理：真源在 {@code tools/schema/seeds/dict.json}，这里只是代码里的名字。
 * 约定 2 要求**不物理删除**，注销用 {@link #CLOSED} 表示，不是删行。
 */
public final class UserStatuses {

    public static final String ACTIVE = "ACTIVE";
    public static final String DISABLED = "DISABLED";
    public static final String CLOSED = "CLOSED";

    private UserStatuses() {
    }
}
