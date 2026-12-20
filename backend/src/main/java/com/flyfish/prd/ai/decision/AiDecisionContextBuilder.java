package com.flyfish.prd.ai.decision;

import com.flyfish.prd.campaign.CampaignCharacterEntity;
import com.flyfish.prd.campaign.CampaignCharacterRepository;
import com.flyfish.prd.campaign.CampaignCharacterStatuses;
import com.flyfish.prd.campaign.CampaignEntity;
import com.flyfish.prd.campaign.CampaignRepository;
import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterRepository;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 决策协议 v2.0 请求上下文组装入口（PRD-04 + PRD-05）。
 *
 * <p>返回 {@code roundNo + npc + state + history}。缺失战役角色 / 角色卡 / 生效数值 / 已同步人格时直接抛出业务异常，
 * 由上层编排器按请求失败处理并降级（改造清单 §5.1 末条）。
 */
@Service
public class AiDecisionContextBuilder {

    private final CampaignRepository campaignRepository;
    private final CampaignCharacterRepository campaignCharacterRepository;
    private final CharacterRepository characterRepository;
    private final AiDecisionVisionReader visionReader;
    private final AiDecisionStateReader stateReader;
    private final AiDecisionHistoryReader historyReader;

    public AiDecisionContextBuilder(CampaignRepository campaignRepository,
                                    CampaignCharacterRepository campaignCharacterRepository,
                                    CharacterRepository characterRepository,
                                    AiDecisionVisionReader visionReader,
                                    AiDecisionStateReader stateReader,
                                    AiDecisionHistoryReader historyReader) {
        this.campaignRepository = campaignRepository;
        this.campaignCharacterRepository = campaignCharacterRepository;
        this.characterRepository = characterRepository;
        this.visionReader = visionReader;
        this.stateReader = stateReader;
        this.historyReader = historyReader;
    }

    @Transactional(readOnly = true)
    public AiDecisionContext build(String campaignId, String campaignCharacterId) {
        CampaignEntity campaign = campaignRepository.findById(campaignId)
                .orElseThrow(() -> new BizException(ErrorCode.CAMPAIGN_NOT_FOUND));
        CampaignCharacterEntity cc = campaignCharacterRepository.findInCampaign(campaignId, campaignCharacterId)
                .orElseThrow(() -> new BizException(ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND,
                        "战役角色不在本战役中：" + campaignCharacterId));
        if (!CampaignCharacterStatuses.ACTIVE.equals(cc.getStatus())) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "AI 请求上下文缺失：战役角色不在用（status=" + cc.getStatus() + "）");
        }
        CharacterEntity character = characterRepository.findById(cc.getCharacterId())
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_NOT_FOUND));
        int roundNo = campaign.getRoundNo() == null ? 1 : campaign.getRoundNo();
        AiDecisionVisionReader.ActorVision vision = visionReader.visionOf(campaignId, campaignCharacterId);
        AiDecisionStateReader.NpcAndState npcAndState =
                stateReader.read(campaignId, campaignCharacterId, character, roundNo, vision);
        AiDecisionContext.History history = historyReader.read(campaignId, campaignCharacterId, roundNo);
        return new AiDecisionContext(roundNo, npcAndState.npc(), npcAndState.state(), history);
    }
}
