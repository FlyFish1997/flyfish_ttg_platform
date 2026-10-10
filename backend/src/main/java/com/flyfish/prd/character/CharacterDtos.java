package com.flyfish.prd.character;

import java.time.LocalDateTime;

/**
 * NPC 角色卡的传输对象。
 *
 * 与 {@code ScenarioDtos} / {@code ShelfDtos} 同一条纪律：
 * **入参里没有 `userId`、没有 `characterKind`、也没有 `status`**——
 * 卡主、类别、状态由服务端决定，绝不让调用方声明（校验第 8 条从根上断掉）。
 *
 * 出参也只有**身份类字段**：数值列（等级 / 经验 / 属性 / 资源点）不进响应——
 * 它们恒为空，返回它们只会让前端以为可以填。
 */
public final class CharacterDtos {

    private CharacterDtos() {
    }

    // ---------- NPC 角色卡 ----------

    public record CreateNpcCharacterRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 200) String characterName,

            @jakarta.validation.constraints.Size(max = 64) String gender,

            @jakarta.validation.constraints.Size(max = 32) String raceId,

            @jakarta.validation.constraints.Size(max = 32) String professionId,

            @jakarta.validation.constraints.Size(max = 500) String portraitUrl,

            @jakarta.validation.constraints.Size(max = 2000) String background) {
    }

    /**
     * 改身份类字段。**只改非空项**（口径见契约 §5.1）：没传的字段保持原样，
     * 所以这个 record 里没有 `@NotBlank`——名字为空表示"不改名字"，不是"把名字清空"。
     */
    public record UpdateNpcCharacterRequest(
            @jakarta.validation.constraints.Size(max = 200) String characterName,

            @jakarta.validation.constraints.Size(max = 64) String gender,

            @jakarta.validation.constraints.Size(max = 32) String raceId,

            @jakarta.validation.constraints.Size(max = 32) String professionId,

            @jakarta.validation.constraints.Size(max = 500) String portraitUrl,

            @jakarta.validation.constraints.Size(max = 2000) String background) {
    }

    /** 转让（Q-45）：`toUserId` 是接收方的用户ID，**必须是店家账号**，转让即刻生效。 */
    public record TransferNpcCharacterRequest(
            @jakarta.validation.constraints.NotBlank String toUserId) {
    }

    /**
     * NPC 角色卡视图。字段与契约 §5.2 一一对应。
     *
     * **刻意没有数值列**——`T_CHARACTER` 里那些列本期一律不写，也就不该出现在响应里。
     */
    public record NpcCharacterView(
            String characterId,
            String userId,
            String characterKind,
            String characterName,
            String gender,
            String raceId,
            String professionId,
            String portraitUrl,
            String background,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        public static NpcCharacterView of(CharacterEntity entity) {
            return new NpcCharacterView(
                    entity.getCharacterId(), entity.getUserId(), entity.getCharacterKind(),
                    entity.getCharacterName(), entity.getGender(), entity.getRaceId(),
                    entity.getProfessionId(), entity.getPortraitUrl(), entity.getBackground(),
                    entity.getStatus(), entity.getCreatedAt(), entity.getUpdatedAt());
        }
    }
}
