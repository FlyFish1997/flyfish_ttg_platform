package com.flyfish.prd.campaignskillcooldown;

import java.util.List;

/**
 * 战役技能冷却的传输对象（契约 §128.5）。
 *
 * 冷却行按「战役角色卡 × 技能」各自一行：同一技能在 A 卡上进入冷却，B 卡照常可用。
 * 读口只返回**仍在冷却中**的行（remainingRounds >= 1），到期的行不返回。
 */
public final class CampaignSkillCooldownDtos {

    private CampaignSkillCooldownDtos() {
    }

    /**
     * 一条仍在冷却中的技能（契约 §128.5）：
     *
     * - cooldownRounds：技能定义上的冷却时长（回合；0 = 不冷却，不会出现在本列表里）；
     * - readyRoundNo：最早可再次施放的**战役回合号（含）**；
     * - remainingRounds：从当前战役回合算起还要等几个回合（readyRoundNo - roundNo，恒 ≥ 1）。
     */
    public record SkillCooldownView(
            String skillId,
            String skillName,
            Integer cooldownRounds,
            Integer readyRoundNo,
            Integer remainingRounds) {
    }

    /** 一张战役角色卡的冷却清单（cooldowns 恒为数组，不返回 null）。 */
    public record SkillCooldownsView(
            String campaignId,
            String campaignCharacterId,
            /** 读这条清单时的战役回合号（T_CAMPAIGN.round_no，从 1 起）。 */
            Integer roundNo,
            List<SkillCooldownView> cooldowns) {
    }
}
