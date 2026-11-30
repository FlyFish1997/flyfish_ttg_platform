package com.flyfish.prd.campaign;

import com.flyfish.prd.character.CharacterDtos;
import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterKinds;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.character.CharacterStatuses;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 战役内「放入 / 移除固定物建筑」的两个写口子（D162，契约 §132）。
 *
 * <p>用户口径（2026-11-30）：「店家可以在战役中任意增加或移除这种类型的角色卡」。
 * 所以这两个端点是**战役级**的、只对**本战役店家 / 管理员**开放，判序与其它战役写口同形：
 * 战役不存在 / 不可见 → 40411；不是本战役店家 → 40302；终态战役 → 40902。
 *
 * <p>「放入」= 建一张 {@code FIXED_BUILDING} 卡（状态直接置「启用」）+ 复用
 * {@link CampaignCharacterService#add} 拉进战役（镜像、行动点初始化、禁用清单都走同一份实现，
 * 本类**不重复实现**任何拉卡规则）。「移除」= 把该行置停用（不删行，项目约定 2）。
 */
@Service
public class FixedBuildingService {

    private final CampaignService campaignService;
    private final CampaignCharacterService campaignCharacterService;
    private final CharacterService characterService;

    public FixedBuildingService(CampaignService campaignService,
                                CampaignCharacterService campaignCharacterService,
                                CharacterService characterService) {
        this.campaignService = campaignService;
        this.campaignCharacterService = campaignCharacterService;
        this.characterService = characterService;
    }

    /**
     * 放入一个固定物建筑（店家 / 管理员，只能操作自己的战役）。
     *
     * <p>先建卡再拉卡：拉卡失败（例如剧本禁用清单命中）整笔回滚，不会留下半张卡。
     * 性别固定 {@code U}、种族留空——固定物建筑是场景物件，默认立绘走兜底图。
     */
    @Transactional
    public CampaignCharacterDtos.CampaignCharacterView place(
            String campaignId, String operatorId, FixedBuildingDtos.PlaceFixedBuildingRequest request) {
        CampaignEntity campaign = campaignService.requireVisibleCampaign(campaignId, operatorId);  // 40411
        if (!campaign.getShopId().equals(operatorId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能往自己开的战役里放固定物建筑");      // 40302
        }
        if (CampaignStatuses.isTerminal(campaign.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "战役已经是 " + campaign.getStatus() + "，不能放入固定物建筑");            // 40902
        }
        CharacterEntity card = characterService.createFixedBuilding(
                operatorId,
                request.characterName(),
                "U",
                null,
                null,
                request.portraitUrl(),
                request.background(),
                new CharacterDtos.CharacterNumbers(null, null, null, null, null, null, null));
        // 固定物建筑由店家在战役里创建，建完立刻可用（createFixedBuilding 直接落「启用」）。
        return campaignCharacterService.add(campaignId, operatorId,
                new CampaignCharacterDtos.CreateCampaignCharacterRequest(card.getCharacterId()));
    }

    /**
     * 从本战役移除一个固定物建筑（店家 / 管理员）：置停用，行保留。
     *
     * <p>非固定物建筑走这个端点 → 40000：这个口子只服务固定物建筑，别拿它当通用「移除角色卡」用
     * （普通 NPC / 玩家卡仍走既有的停用端点，判权口径不同）。
     */
    @Transactional
    public CampaignCharacterDtos.CampaignCharacterView remove(
            String campaignId, String campaignCharacterId, String operatorId) {
        CampaignEntity campaign = campaignService.requireVisibleCampaign(campaignId, operatorId);  // 40411
        if (!campaign.getShopId().equals(operatorId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能从自己开的战役里移除固定物建筑");      // 40302
        }
        CampaignCharacterEntity row = campaignCharacterService.requireRowOfCampaign(
                campaignId, campaignCharacterId);                                                  // 40414
        CharacterEntity card = characterService.requireOwnedByAnyKind(
                row.getCharacterId(), operatorId);                                                 // 40302 / 40406
        if (!CharacterKinds.FIXED_BUILDING.equals(card.getCharacterKind())) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "这张卡不是固定物建筑：普通 NPC / 玩家卡请用「停用」入口移除");               // 40000
        }
        if (CampaignStatuses.isTerminal(campaign.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "战役已经是 " + campaign.getStatus() + "，不能移除固定物建筑");            // 40902
        }
        return campaignCharacterService.deactivate(campaignId, campaignCharacterId, operatorId);
    }
}
