package com.flyfish.prd.aicenter;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.persona.PersonaEntity;
import com.flyfish.prd.persona.PersonaService;
import com.flyfish.prd.persona.PersonaStatuses;
import com.flyfish.prd.worldview.WorldviewEntity;
import com.flyfish.prd.worldview.WorldviewService;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 把内容创作「人格」同步到平台级 AI 中心连接（任一管理员配置的单行，全平台共用）。
 *
 * <p>权限：创建者本人或 ADMIN（管理员可同步任意人格，含店家创建的）；其它店家 40302。
 * 创建者本人是店家时同样使用平台级配置的 Token 同步，不再需要管理员代为同步。
 * 平台尚未配置（三项不齐或 Token 不可解密）→ 40000，不出站。
 * 所属世界观尚未同步（worldview.aiCenterWorldviewId 为空）→ 40000，不出站。
 *
 * <p>请求：POST {baseUrl}/api/integration/personas/sync，Bearer 用平台配置 Token，
 * 体为 {personaId, externalId, worldviewId, name, title, description, systemPrompt, tags, enabled}；
 * 已有 aiCenterPersonaId 时 personaId 带旧值（更新）。只有收到成功响应并解析出新的 personaId
 * 才回写 ai_center_persona_id；任何失败都不改旧 ID，错误不泄露 Token。
 */
@Service
public class AiCenterPersonaSyncService {

    private final PersonaService personaService;
    private final AiCenterAdminConfigService configService;
    private final AiCenterSyncClient syncClient;
    private final WorldviewService worldviewService;

    public AiCenterPersonaSyncService(PersonaService personaService,
                                      AiCenterAdminConfigService configService,
                                      AiCenterSyncClient syncClient,
                                      WorldviewService worldviewService) {
        this.personaService = personaService;
        this.configService = configService;
        this.syncClient = syncClient;
        this.worldviewService = worldviewService;
    }

    public PersonaEntity sync(String personaId, String operatorId) {
        // 先判存在性（40435）与归属 / 管理员（40302），再判配置与世界观前置
        PersonaEntity persona = personaService.requireSyncable(personaId, operatorId);
        AiCenterAdminConfigService.ResolvedConfig config = configService.requireConfigured();

        if (persona.getWorldviewId() == null || persona.getWorldviewId().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "人格尚未挂靠世界观，不能同步到 AI 中心");
        }
        WorldviewEntity worldview = worldviewService.requireById(persona.getWorldviewId());
        String aiCenterWorldviewId = worldview.getAiCenterWorldviewId();
        if (aiCenterWorldviewId == null || aiCenterWorldviewId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "人格所属世界观「" + worldview.getWorldviewTitle()
                            + "」尚未同步到 AI 中心，请先到世界观页把该世界观同步到 AI 中心");
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("personaId", persona.getAiCenterPersonaId());
        payload.put("externalId", persona.getPersonaId());
        payload.put("worldviewId", aiCenterWorldviewId);
        payload.put("name", persona.getPersonaName());
        payload.put("title", persona.getTitle());
        payload.put("description", persona.getDescription());
        payload.put("systemPrompt", persona.getSystemPrompt());
        payload.put("tags", persona.getTags());
        payload.put("enabled", PersonaStatuses.ENABLED.equals(persona.getStatus()));

        AiCenterSyncClient.PersonaSyncResponse response =
                syncClient.syncPersona(config.baseUrl(), config.authToken(), payload);
        // 出站成功后才回写；失败在上一行抛出，旧 ai_center_persona_id 保持不变
        return personaService.saveAiCenterPersonaId(personaId, response.personaId());
    }
}
