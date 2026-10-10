package com.flyfish.prd.character;

/**
 * 角色卡状态码值，对应字典 {@code CHARACTER_STATUS}。
 *
 * 与 {@code ContentStatuses} / {@code ShelfStatuses} 同理：真源在
 * {@code tools/schema/seeds/dict.json}，这里只是代码里的名字。
 */
public final class CharacterStatuses {

    /** 草稿。 */
    public static final String CHARACTER_DRAFT = "DRAFT";

    /** 启用——`POST /{id}/enable` 落的就是它。 */
    public static final String CHARACTER_ACTIVE = "ACTIVE";

    /** 停用——`POST /{id}/disable` 落的就是它。 */
    public static final String CHARACTER_DISABLED = "DISABLED";

    private CharacterStatuses() {
    }
}
