package com.flyfish.prd.ai.decision;

import com.flyfish.prd.ai.AiCampaignConfigEntity;
import com.flyfish.prd.ai.AiCampaignConfigRepository;
import com.flyfish.prd.campaign.CampaignCharacterEntity;
import com.flyfish.prd.campaign.CampaignCharacterRepository;
import com.flyfish.prd.campaign.CampaignCharacterStatuses;
import com.flyfish.prd.campaign.CampaignEntity;
import com.flyfish.prd.campaign.CampaignRepository;
import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterKinds;
import com.flyfish.prd.character.CharacterRepository;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.persona.CharacterPersonaService;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 战役级 AI 开关与角色级托管指定（PRD-09）。旧自动轮转字段不再读取 / 写入。
 */
@Service
public class AiHostingService {

    private final CampaignRepository campaignRepository;
    private final CampaignCharacterRepository campaignCharacterRepository;
    private final CharacterRepository characterRepository;
    private final UserRepository userRepository;
    private final AiCampaignConfigRepository configRepository;
    private final CharacterPersonaService characterPersonaService;
    private final CampaignAiTurnOrchestrator orchestrator;
    private final AiDecisionCallLogService callLogService;

    public AiHostingService(CampaignRepository campaignRepository,
                            CampaignCharacterRepository campaignCharacterRepository,
                            CharacterRepository characterRepository,
                            UserRepository userRepository,
                            AiCampaignConfigRepository configRepository,
                            CharacterPersonaService characterPersonaService,
                            CampaignAiTurnOrchestrator orchestrator,
                            AiDecisionCallLogService callLogService) {
        this.campaignRepository = campaignRepository;
        this.campaignCharacterRepository = campaignCharacterRepository;
        this.characterRepository = characterRepository;
        this.userRepository = userRepository;
        this.configRepository = configRepository;
        this.characterPersonaService = characterPersonaService;
        this.orchestrator = orchestrator;
        this.callLogService = callLogService;
    }

    public AiHostingDtos.ConfigView getConfig(String campaignId, String userId) {
        requireHost(campaignId, userId);
        AiCampaignConfigEntity config = configRepository.findByCampaignId(campaignId).orElse(null);
        return new AiHostingDtos.ConfigView(campaignId,
                config != null && Integer.valueOf(1).equals(config.getAiEnabled()));
    }

    /** 保存战役级开关。旧自动轮转列保留只读，本方法不再读写它们。 */
    public AiHostingDtos.ConfigView putConfig(String campaignId, String userId, AiHostingDtos.SaveConfigRequest request) {
        requireHost(campaignId, userId);
        boolean enabled = request != null && Boolean.TRUE.equals(request.aiEnabled());
        AiCampaignConfigEntity config = configRepository.findByCampaignId(campaignId).orElse(null);
        LocalDateTime now = LocalDateTime.now();
        if (config == null) {
            config = new AiCampaignConfigEntity();
            config.setConfigId(UserService.newId());
            config.setCampaignId(campaignId);
            config.setCreatedAt(now);
        }
        config.setAiEnabled(enabled ? 1 : 0);
        config.setUpdatedAt(now);
        configRepository.save(config);
        if (enabled) {
            orchestrator.maybeStart(campaignId);
        } else {
            orchestrator.cancelForCampaignDisabled(campaignId);
        }
        return new AiHostingDtos.ConfigView(campaignId, enabled);
    }

    /** 为在用 NPC 指定 / 取消 AI 托管。取消不需要人格仍有效；指定必须全部校验通过。 */
    public AiHostingDtos.HostingView setHosting(String campaignId, String campaignCharacterId,
                                                 String userId, AiHostingDtos.HostingRequest request) {
        requireHost(campaignId, userId);
        boolean enabled = request != null && Boolean.TRUE.equals(request.enabled());
        CampaignCharacterEntity cc = campaignCharacterRepository.findInCampaign(campaignId, campaignCharacterId)
                .orElseThrow(() -> new BizException(ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND,
                        "战役角色不存在或不属于本战役：" + campaignCharacterId));
        if (enabled) {
            CharacterEntity character = characterRepository.findById(cc.getCharacterId())
                    .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_NOT_FOUND));
            if (!CampaignCharacterStatuses.ACTIVE.equals(cc.getStatus())) {
                throw new BizException(ErrorCode.PARAM_INVALID, "角色不在用，不能指定 AI 托管");
            }
            if (CharacterKinds.FIXED_BUILDING.equals(character.getCharacterKind())) {
                throw new BizException(ErrorCode.PARAM_INVALID, "固定物建筑不能指定 AI 托管");
            }
            if (!CharacterKinds.NPC.equals(character.getCharacterKind())) {
                throw new BizException(ErrorCode.PARAM_INVALID, "只有 NPC 可以指定 AI 托管");
            }
            characterPersonaService.requireDecisionPersona(character);
            cc.setAiHosted(1);
            cc.setUpdatedAt(LocalDateTime.now());
            campaignCharacterRepository.save(cc);
            // 不是当前行动者 / 战役未开启 / 暂停中时只保存指定，不发起请求；条件满足时由回合事件触发。
            orchestrator.tryStart(campaignId, campaignCharacterId);
        } else {
            cc.setAiHosted(0);
            cc.setUpdatedAt(LocalDateTime.now());
            campaignCharacterRepository.save(cc);
            orchestrator.cancelForHostingDisabled(campaignId, campaignCharacterId);
        }
        return new AiHostingDtos.HostingView(campaignId, campaignCharacterId, enabled);
    }

    /** AI 行动调用留痕只读列表（店家 / 管理员，按时间升序）。 */
    public List<AiDecisionCallLogService.CallLogView> listCalls(String campaignId, String userId) {
        requireHost(campaignId, userId);
        return callLogService.list(campaignId);
    }

    private CampaignEntity requireHost(String campaignId, String userId) {
        CampaignEntity campaign = campaignRepository.findById(campaignId)
                .orElseThrow(() -> new BizException(ErrorCode.CAMPAIGN_NOT_FOUND));
        boolean admin = userRepository.findById(userId).map(UserEntity::getUserType)
                .map(Roles.ADMIN::equals).orElse(false);
        if (!campaign.getShopId().equals(userId) && !admin) {
            throw new BizException(ErrorCode.NOT_OWNER, "只有该战役的店家 / 管理员可以操作 AI 托管");
        }
        return campaign;
    }
}
