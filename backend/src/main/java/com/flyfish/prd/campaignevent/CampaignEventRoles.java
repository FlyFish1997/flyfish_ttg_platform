package com.flyfish.prd.campaignevent;

/**
 * 角色在行动中的身份码值，对应字典 {@code CAMPAIGN_EVENT_ROLE}（D150）。
 *
 * <p>与 {@code CampaignCharacterStatuses} / {@code Roles} 同理：真源在
 * {@code tools/schema/seeds/dict.json}，这里只是代码引用它时的名字。
 *
 * <p>只有两种身份，且它们**互斥**：一行要么是"我发起了这件事"，要么是"我被这件事波及"。
 * 同一个人同一次行动里可能两行都有（例如他自己放的技能把自己也打到了），
 * 因为那是两个不同的事实。
 */
public final class CampaignEventRoles {

    /** 发起者：这一行的角色是行动的发起人。 */
    public static final String ACTOR = "ACTOR";

    /** 被波及者：这一行的角色受到这次行动的影响（伤害 / 治疗 / 命中）。 */
    public static final String AFFECTED = "AFFECTED";

    private CampaignEventRoles() {
    }
}
