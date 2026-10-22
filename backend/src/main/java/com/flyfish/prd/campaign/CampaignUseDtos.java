package com.flyfish.prd.campaign;

/**
 * 战役内「使用物品 / 施放技能」的请求体（批次 34 / D56，契约 §41.3）。
 *
 * 两个端点的 body 是同一个形状：`{targetCampaignCharacterId}`（**必填**，目标必须是本战役
 * 在用的战役角色卡）；消耗从施放者卡扣、效果落在目标卡上。
 */
public final class CampaignUseDtos {

    private CampaignUseDtos() {
    }

    /** 指名目标（战役角色卡 id）。缺省 / 空白 → `40000`（由服务层判，顺序在战役可见性之前）。 */
    public record CampaignUseRequest(String targetCampaignCharacterId) {
    }
}
