package com.flyfish.prd.campaign;

/**
 * 战役角色卡状态码值，对应字典 {@code CAMPAIGN_CHARACTER_STATUS}（§18.2）。
 *
 * 只有两态：**在用 / 已停用**。「从战役里拿掉一张卡」是**改状态而不删行**
 * （项目约定 2、§18.1 的「本批刻意不做 `DELETE`」）——所以这一列是这一批唯一的"删除"表达。
 *
 * 与 {@code ContentStatuses} / {@link MemberStatuses} 同理：真源在
 * {@code tools/schema/seeds/dict.json}，这里只是代码里引用它时的名字。
 */
public final class CampaignCharacterStatuses {

    /** 在用——战斗（§16.1 加参战者）只收这一种。 */
    public static final String ACTIVE = "ACTIVE";

    /** 已停用——仍留在列表里（§18.1 的 `GET` 返回**全部**行，含已停用）。 */
    public static final String INACTIVE = "INACTIVE";

    private CampaignCharacterStatuses() {
    }
}
