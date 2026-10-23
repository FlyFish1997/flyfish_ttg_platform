package com.flyfish.prd.character;

import java.time.LocalDateTime;

/**
 * NPC 复制模块的传输对象（批次 36 / D61，契约 §43.3）。
 *
 * 与项目其它 DTO 同一条纪律：**入参里没有 `fromUserId`、没有 `status`、没有 `usedAt`**——
 * 授权者是服务端按当前卡主填的，状态与使用时间由复制动作决定。
 *
 * 视图字段与契约 §43.3 的冻结形状逐字一致：
 * - {@link CharacterShareView}：`{shareId, characterId, toUserId, status, usedAt, createdAt}`；
 * - {@link CopyableNpcView}：`{characterId, characterName, ownerId, shareId}`。
 */
public final class CharacterCloneDtos {

    private CharacterCloneDtos() {
    }

    /** 授权给同组店家：`toUserId` 必填（目标是否合法由服务层判，不合法 → `40000`）。 */
    public record ShareRequest(
            @jakarta.validation.constraints.NotBlank String toUserId) {
    }

    /** 一条复制授权（**含已使用 / 已撤回**；仅卡主能看到列表）。 */
    public record CharacterShareView(
            String shareId,
            String characterId,
            String toUserId,
            String status,
            LocalDateTime usedAt,
            LocalDateTime createdAt) {

        public static CharacterShareView of(CharacterShareEntity entity) {
            return new CharacterShareView(entity.getShareId(), entity.getCharacterId(),
                    entity.getToUserId(), entity.getStatus(), entity.getUsedAt(),
                    entity.getCreatedAt());
        }
    }

    /** 「被授权给我复制」的 NPC：授权记录 + 卡片本身。带 `shareId` 方便前端直接放弃。 */
    public record CopyableNpcView(
            String characterId,
            String characterName,
            String ownerId,
            String shareId) {
    }
}
