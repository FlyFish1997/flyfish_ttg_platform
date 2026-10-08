package com.flyfish.prd.shelf;

/**
 * 上架与授权用的状态码值，对应三个字典类型。
 *
 * 与 {@code Roles} / {@code ContentStatuses} 同理：真源在 {@code tools/schema/seeds/dict.json}，
 * 这里只是代码里的名字。
 */
public final class ShelfStatuses {

    // ---- 书架（BOOKSHELF_STATUS）----
    public static final String BOOKSHELF_ENABLED = "ENABLED";
    public static final String BOOKSHELF_DISABLED = "DISABLED";

    // ---- 书架上的剧本（SHELF_SCENARIO_STATUS）----
    public static final String SHELF_SHELVED = "SHELVED";
    public static final String SHELF_UNSHELVED = "UNSHELVED";

    // ---- 分享（SHARE_STATUS）----
    public static final String SHARE_ACTIVE = "ACTIVE";
    public static final String SHARE_REVOKED = "REVOKED";

    private ShelfStatuses() {
    }
}
