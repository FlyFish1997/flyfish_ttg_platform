package com.flyfish.prd.persona;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;

/**
 * 人格模块的传输对象。归属（{@code creatorId}）和状态（{@code status}）从不由请求体接收。
 */
public final class PersonaDtos {

    private PersonaDtos() {
    }

    public record CreatePersonaRequest(
            @NotBlank @Size(max = PersonaEntity.MAX_NAME_LENGTH) String personaName,
            @NotBlank @Size(max = 32) String worldviewId,
            @Size(max = PersonaEntity.MAX_TITLE_LENGTH) String title,
            @Size(max = PersonaEntity.MAX_DESCRIPTION_LENGTH) String description,
            @Size(max = PersonaEntity.MAX_SYSTEM_PROMPT_LENGTH) String systemPrompt,
            @Size(max = PersonaEntity.MAX_TAGS_LENGTH) String tags) {
    }

    /**
     * 部分更新：字段为 null 不改；可选文本传空串即清空；personaName 非 null 时必须非空白；
     * worldviewId 非 null 时必须非空白且是当前用户可见的世界观（所属世界观不可清空）。
     */
    public record UpdatePersonaRequest(
            @Size(max = PersonaEntity.MAX_NAME_LENGTH) String personaName,
            @Size(max = 32) String worldviewId,
            @Size(max = PersonaEntity.MAX_TITLE_LENGTH) String title,
            @Size(max = PersonaEntity.MAX_DESCRIPTION_LENGTH) String description,
            @Size(max = PersonaEntity.MAX_SYSTEM_PROMPT_LENGTH) String systemPrompt,
            @Size(max = PersonaEntity.MAX_TAGS_LENGTH) String tags) {
    }

    public record PersonaView(
            String personaId,
            String personaName,
            String title,
            String description,
            String systemPrompt,
            String tags,
            String status,
            String creatorId,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            /** 所属 PRD 世界观 ID。 */
            String worldviewId,
            /** 所属世界观标题（读侧实时解析；世界观行缺失时为 null）。 */
            String worldviewName,
            /** AI 中心返回的人格 ID；null = 尚未同步（异步保存 ID 的追加字段）。 */
            String aiCenterPersonaId) {

        public static PersonaView of(PersonaEntity entity, String worldviewName) {
            return new PersonaView(entity.getPersonaId(), entity.getPersonaName(), entity.getTitle(),
                    entity.getDescription(), entity.getSystemPrompt(), entity.getTags(),
                    entity.getStatus(), entity.getCreatorId(),
                    entity.getCreatedAt(), entity.getUpdatedAt(),
                    entity.getWorldviewId(), worldviewName, entity.getAiCenterPersonaId());
        }
    }
}
