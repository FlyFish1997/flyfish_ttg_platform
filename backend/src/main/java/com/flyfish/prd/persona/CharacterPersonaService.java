package com.flyfish.prd.persona;

import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.worldview.WorldviewEntity;
import com.flyfish.prd.worldview.WorldviewRepository;
import org.springframework.stereotype.Service;

/**
 * 角色卡人格绑定的唯一校验实现（决策协议 v2.0 第二步）。
 *
 * <p>口径：{@code T_CHARACTER.persona_id} 存本地 {@code T_PERSONA.persona_id}。可绑定的「有效人格」必须同时满足：
 * 未删除、启用、已同步到 AI 中心（ai_center_persona_id 非空）、所属世界观存在且已同步（ai_center_worldview_id 非空），
 * 并且人格属于该角色卡的卡主。发起新决策时取 {@code ai_center_persona_id} 发给 AI 中心。
 */
@Service
public class CharacterPersonaService {

    private final PersonaRepository personaRepository;
    private final WorldviewRepository worldviewRepository;

    public CharacterPersonaService(PersonaRepository personaRepository, WorldviewRepository worldviewRepository) {
        this.personaRepository = personaRepository;
        this.worldviewRepository = worldviewRepository;
    }

    /** 已通过校验的绑定人格：本地引用与 AI 中心侧 ID 同时给出，调用方按用途取值。 */
    public record BoundPersona(PersonaEntity persona, String localPersonaId, String aiCenterPersonaId) {
    }

    /** 绑定入口用：非空 personaId 必须是可绑定的有效本地人格。空值清交由调用方处理。 */
    public BoundPersona requireBindable(String rawPersonaId, CharacterEntity character) {
        String localId = rawPersonaId == null ? "" : rawPersonaId.trim();
        if (localId.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "personaId 不能为空");
        }
        if (localId.length() > 32) {
            throw new BizException(ErrorCode.PARAM_INVALID, "personaId 必须是本地人格 ID（最长 32 字符），不接受外部字符串");
        }
        PersonaEntity persona = personaRepository.findById(localId)
                .filter(p -> !PersonaStatuses.DELETED.equals(p.getStatus()))
                .orElseThrow(() -> new BizException(ErrorCode.PERSONA_NOT_FOUND,
                        "人格不存在或已删除：" + localId));
        return validate(persona, character, true);
    }

    /** 决策发起前用：解析当前绑定人格，并取出发给 AI 中心的 ai_center_persona_id。 */
    public BoundPersona requireDecisionPersona(CharacterEntity character) {
        String localId = character == null || character.getPersonaId() == null
                ? "" : character.getPersonaId().trim();
        if (localId.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "这张 NPC 还没有绑定人格（personaId 为空）");
        }
        PersonaEntity persona = personaRepository.findById(localId)
                .filter(p -> !PersonaStatuses.DELETED.equals(p.getStatus()))
                .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID,
                        "绑定的人格不存在或已删除，请店家重新选择已同步的有效人格"));
        return validate(persona, character, false);
    }

    /**
     * 只读可绑定原因（PRD-12 桌面展示用）：有效返回 null；不可指定时返回可读中文原因。
     * 与 requireBindable 同判据：本地人格存在未删、卡主名下、启用、已同步，所属世界观存在且已同步。
     */
    public String bindableBlockedReason(String personaId, String creatorId) {
        String localId = personaId == null ? "" : personaId.trim();
        if (localId.isEmpty()) {
            return "尚未绑定人格";
        }
        PersonaEntity persona = personaRepository.findById(localId).orElse(null);
        if (persona == null || PersonaStatuses.DELETED.equals(persona.getStatus())) {
            return "人格不存在或已删除";
        }
        if (persona.getCreatorId() == null || !persona.getCreatorId().equals(creatorId)) {
            return "人格不属于角色卡主";
        }
        if (!PersonaStatuses.ENABLED.equals(persona.getStatus())) {
            return "人格已停用";
        }
        if (trimToEmpty(persona.getAiCenterPersonaId()).isEmpty()) {
            return "人格尚未同步到 AI 中心";
        }
        String worldviewId = trimToEmpty(persona.getWorldviewId());
        if (worldviewId.isEmpty()) {
            return "人格未挂靠世界观";
        }
        WorldviewEntity worldview = worldviewRepository.findById(worldviewId).orElse(null);
        if (worldview == null) {
            return "人格所属世界观不存在";
        }
        if (trimToEmpty(worldview.getAiCenterWorldviewId()).isEmpty()) {
            return "人格所属世界观尚未同步到 AI 中心";
        }
        return null;
    }

    private BoundPersona validate(PersonaEntity persona, CharacterEntity character, boolean forBinding) {
        boolean ownerMatches = persona.getCreatorId() != null
                && persona.getCreatorId().equals(character.getUserId());
        if (!ownerMatches) {
            if (forBinding) {
                throw new BizException(ErrorCode.NOT_OWNER, "只能绑定该角色卡主创建的本地人格");
            }
            throw new BizException(ErrorCode.PARAM_INVALID, "绑定的人格不属于角色卡主，请店家重新选择有效人格");
        }
        if (!PersonaStatuses.ENABLED.equals(persona.getStatus())) {
            throw invalid("人格未启用（status=" + persona.getStatus() + "），不能用于 AI 托管");
        }
        String aiCenterPersonaId = trimToEmpty(persona.getAiCenterPersonaId());
        if (aiCenterPersonaId.isEmpty()) {
            throw invalid("人格尚未同步到 AI 中心（aiCenterPersonaId 为空）");
        }
        if (aiCenterPersonaId.length() > 32) {
            throw invalid("人格的 AI 中心 ID 不合法（最长 32 字符）");
        }
        String worldviewId = trimToEmpty(persona.getWorldviewId());
        if (worldviewId.isEmpty()) {
            throw invalid("人格未挂靠世界观，不能用于 AI 托管");
        }
        WorldviewEntity worldview = worldviewRepository.findById(worldviewId).orElse(null);
        if (worldview == null || trimToEmpty(worldview.getAiCenterWorldviewId()).isEmpty()) {
            throw invalid("人格所属世界观不存在或尚未同步到 AI 中心");
        }
        return new BoundPersona(persona, persona.getPersonaId(), aiCenterPersonaId);
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.PARAM_INVALID, message);
    }

    private static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }
}
