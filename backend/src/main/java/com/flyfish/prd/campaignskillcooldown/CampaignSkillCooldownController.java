package com.flyfish.prd.campaignskillcooldown;

import com.flyfish.prd.campaign.CampaignCharacterEntity;
import com.flyfish.prd.campaign.CampaignCharacterRepository;
import com.flyfish.prd.campaign.CampaignEntity;
import com.flyfish.prd.campaign.CampaignService;
import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.CurrentUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 战役技能冷却的只读端点（契约 §128.5，1 个端点）：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | /api/campaigns/{campaignId}/characters/{campaignCharacterId}/skill-cooldowns | 战役可见者 |
 *
 * 只为**展示**服务：前端选行动者后读一次，把「还在冷却中的技能 + 还需几回合」标在技能下拉上，
 * 并禁用施放按钮。真正的闸门在服务端施放路径（SkillCastService / BattleService 的 40965），
 * 本端点不写任何数据——**前端禁用不是权限**。
 *
 * 可见性沿用战役读口径（CampaignService#requireVisibleCampaign）：战役不存在 / 不可见 → 40411；
 * 角色卡不属于这个战役 → 40414。这里没有调用者的写权限要求：冷却信息与技能清单一样是战役内公开信息。
 */
@RestController
@RequestMapping("/api/campaigns/{campaignId}")
public class CampaignSkillCooldownController {

    private final CampaignSkillCooldownService cooldownService;
    private final CampaignService campaignService;
    private final CampaignCharacterRepository campaignCharacterRepository;

    public CampaignSkillCooldownController(CampaignSkillCooldownService cooldownService,
                                           CampaignService campaignService,
                                           CampaignCharacterRepository campaignCharacterRepository) {
        this.cooldownService = cooldownService;
        this.campaignService = campaignService;
        this.campaignCharacterRepository = campaignCharacterRepository;
    }

    @GetMapping("/characters/{campaignCharacterId}/skill-cooldowns")
    public ApiResponse<CampaignSkillCooldownDtos.SkillCooldownsView> list(
            @PathVariable String campaignId,
            @PathVariable String campaignCharacterId) {
        CampaignEntity campaign = campaignService.requireVisibleCampaign(campaignId, CurrentUser.id());  // 40411
        CampaignCharacterEntity card = campaignCharacterRepository.findById(campaignCharacterId)
                .orElseThrow(() -> new BizException(ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND));            // 40414
        if (!campaignId.equals(card.getCampaignId())) {
            throw new BizException(ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);                            // 40414
        }
        int roundNo = campaign.getRoundNo() == null ? 1 : campaign.getRoundNo();
        return ApiResponse.ok(cooldownService.list(campaignId, campaignCharacterId, roundNo));
    }
}
