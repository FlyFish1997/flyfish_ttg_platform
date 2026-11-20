package com.flyfish.prd.campaign;

/**
 * 战役内「使用物品 / 施放技能」的请求体（D56，契约 §41.3）。
 *
 * 两个端点的 body 是同一个形状：`{targetCampaignCharacterId}`（**必填**，目标必须是本战役
 * 在用的战役角色卡）；消耗从施放者卡扣、效果落在目标卡上。
 */
public final class CampaignUseDtos {

    private CampaignUseDtos() {
    }

    /**
     * 指名目标（战役角色卡 id）。缺省 / 空白 → `40000`（由服务层判，顺序在战役可见性之前）。
     *
     * `costItems` 只在施放技能且技能有「物品」消耗、候选多于一件时给（契约 §39.6）；
     * 使用物品端点忽略它。
     */
    public record CampaignUseRequest(String targetCampaignCharacterId,
                                     java.util.List<com.flyfish.prd.characterability.CharacterAbilityDtos.CostItemChoice> costItems) {

        /** 兼容构造器：只给目标（使用物品、以及没有物品消耗的技能施放）。 */
        public CampaignUseRequest(String targetCampaignCharacterId) {
            this(targetCampaignCharacterId, null);
        }
    }
}
