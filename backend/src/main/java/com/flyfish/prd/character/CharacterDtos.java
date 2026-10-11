package com.flyfish.prd.character;

import java.time.LocalDateTime;

/**
 * 角色卡的传输对象（NPC 与玩家卡）。
 *
 * 与 {@code ScenarioDtos} / {@code ShelfDtos} 同一条纪律：
 * **入参里没有 `userId`、没有 `characterKind`、也没有 `status`**——
 * 卡主、类别、状态由服务端决定，绝不让调用方声明（校验第 8 条从根上断掉）。
 *
 * 出参也只有**身份类字段**：数值列（等级 / 经验 / 属性 / 资源点）不进响应——
 * 它们恒为空，返回它们只会让前端以为可以填。
 *
 * 请求 record 两个前缀**各有一套**（`CreateNpcCharacterRequest` / `CreatePlayerCharacterRequest` …）：
 * 请求体是**每个端点自己的契约**（§5 与 §14.2 是两个契约，今天字段恰好一样，将来可能分叉）。
 * 但**出参共用一个视图** {@link NpcCharacterView}——见它的注释。
 */
public final class CharacterDtos {

    private CharacterDtos() {
    }

    // ---------- NPC 角色卡（§5）----------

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

    // ---------- 玩家角色卡（§14.2）----------

    /**
     * 建玩家卡。字段与 NPC 的建卡请求**一样是身份类 6 项**——没有 `characterKind`、没有 `userId`：
     * 类别由端点决定（这个前缀恒 `PLAYER`），卡主是当前登录者。
     */
    public record CreatePlayerCharacterRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 200) String characterName,

            @jakarta.validation.constraints.Size(max = 64) String gender,

            @jakarta.validation.constraints.Size(max = 32) String raceId,

            @jakarta.validation.constraints.Size(max = 32) String professionId,

            @jakarta.validation.constraints.Size(max = 500) String portraitUrl,

            @jakarta.validation.constraints.Size(max = 2000) String background) {
    }

    /** 改玩家卡：同 NPC 的「只改非空项」。**刻意不接收任何数值字段**（Q-04/05/06/08）。 */
    public record UpdatePlayerCharacterRequest(
            @jakarta.validation.constraints.Size(max = 200) String characterName,

            @jakarta.validation.constraints.Size(max = 64) String gender,

            @jakarta.validation.constraints.Size(max = 32) String raceId,

            @jakarta.validation.constraints.Size(max = 32) String professionId,

            @jakarta.validation.constraints.Size(max = 500) String portraitUrl,

            @jakarta.validation.constraints.Size(max = 2000) String background) {
    }

    /** 转让玩家卡（§14.2）：`toUserId` **必须是玩家账号**，转给自己 → 40000。 */
    public record TransferPlayerCharacterRequest(
            @jakarta.validation.constraints.NotBlank String toUserId) {
    }

    // ---------- 出参（两类卡共用）----------

    /**
     * 角色卡视图：**NPC 与玩家卡共用同一份字段定义**（就是身份类那 11 个，契约 §5.2 / §14.2）。
     *
     * 名字里的 `Npc` 是历史原因（§5 先落地），**不是"只能给 NPC 用"**：玩家卡接口直接复用它。
     * 为什么不分两个 record：这份视图正是"**数值列不进响应**"这条硬要求的落点，
     * 复制成两份迟早会有一份被人加上 `level`——那时候"玩家卡也不写数值列"就悄悄失效了。
     *
     * （`NpcCharacterController` 同一批由另一位成员在改，所以现在也不宜为了改名去动它；
     * 等那个文件空下来，可以整体改名成 `CharacterView`，那是纯重命名。）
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
