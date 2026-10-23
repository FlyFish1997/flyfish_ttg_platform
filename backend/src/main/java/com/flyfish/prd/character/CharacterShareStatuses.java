package com.flyfish.prd.character;

/**
 * NPC 复制授权的状态码值，对应字典 {@code CHARACTER_SHARE_STATUS}（批次 36 / D61，契约 §43.2）。
 *
 * 与 {@code ShelfStatuses} / {@code WorldviewStatuses} 同理：真源在
 * {@code tools/schema/seeds/dict.json}，这里只是代码里的名字。
 *
 * 三态是**一次性授权**的三种时刻：
 * {@link #ACTIVE} 可以复制一次 → 复制成功 {@link #USED} → 卡主可再次授权（同一行置回 {@code ACTIVE}）；
 * 撤回 / 放弃都把行置 {@link #REVOKED}（行保留，不物理删除）。
 */
public final class CharacterShareStatuses {

    /** 有效：被授权者可以复制一次。 */
    public static final String ACTIVE = "ACTIVE";

    /** 已使用：被授权者已经复制过一次；再用同一授权 → {@code 40307}。 */
    public static final String USED = "USED";

    /** 已撤回 / 已放弃；行保留，再次授权复用同一行。 */
    public static final String REVOKED = "REVOKED";

    private CharacterShareStatuses() {
    }
}
