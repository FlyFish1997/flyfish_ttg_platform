package com.flyfish.prd.security;

/**
 * 角色码值常量。
 *
 * 与字典 {@code USER_TYPE} 的码值一一对应——**这里是编译期常量，不是第二份真源**：
 * 真源仍是 {@code tools/schema/seeds/dict.json}，这里只是代码里引用它时的名字。
 */
public final class Roles {

    public static final String PLAYER = "PLAYER";
    public static final String SHOP = "SHOP";
    public static final String ADMIN = "ADMIN";

    /**
     * 「必须是店家」的判定表达式——**管理员是特殊的店家**（跨表决策 24）。
     *
     * 凡是校验清单里写「必须是店家」的地方（第 1、16、18 条），一律用这个常量，
     * 不要写成 {@code hasRole('SHOP')}——那样会把管理员挡在外面，而且三处容易改漏。
     */
    public static final String SHOP_OR_ADMIN = "hasAnyRole('SHOP','ADMIN')";

    private Roles() {
    }
}
