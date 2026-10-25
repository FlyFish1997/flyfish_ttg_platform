package com.flyfish.prd.campaign;

import java.time.LocalDateTime;

/**
 * 战役角色卡的传输对象（**§18.2 冻结的字段名**）。
 *
 * 与 {@link CampaignDtos} 同一套纪律：
 * 1. **入参里没有 `campaignId` / `characterId` 之外的任何东西**——主键、`status`、`combat_status`
 *    都由服务端决定（§18.3 R6）；
 * 2. **派生字段一律在 DTO 里拼好**（`characterName` / `characterKind` / `ownerUserId` /
 *    `ownerNickname`）——§18.2 明写前端不该自己再 join 一次。这也是服务层
 *    {@link CampaignCharacterService} 必须**批量**取卡与昵称的原因。
 */
public final class CampaignCharacterDtos {

    private CampaignCharacterDtos() {
    }

    /** 加卡：只有 `characterId` 一项；不存在 / 类别不是已知两种 → 40406，不是我的卡 → 40302。 */
    public record CreateCampaignCharacterRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 32) String characterId) {
    }

    /**
     * 手动补发经验（批次 31 / D42，契约 §38.3；批次 38 / §45.6 收紧）：
     * `amount` **必须是 > 0 的整数**（`≤ 0` → `40000`，不再允许扣经验）；`reason` 可选（进操作日志）。
     *
     * `amount` 声明成 {@link Object} 是**故意的**（与 `BattleDtos.CreateBattleRequest#randomSeed`
     * 同一理由）：非法类型必须在服务层落 `40000`，而不是反序列化阶段被兜底成 `50000`。
     */
    public record ExpAdjustRequest(Object amount, String reason) {
    }

    /**
     * 经验补发结果（批次 31，契约 §38.3；批次 38 追加升级结果，§45.3）：
     * `expAwarded` = 本次补发量，**恒等于请求里的 `amount`**（§45.6 起没有 `max(0, …)` 夹取，
     * 也就不再有「实际生效增量」这层语义）；`expNow` = `expBefore + amount`。
     *
     * 追加 4 项升级结果（`levelAfter` / `levelsGained` / `professionLevelAfter` /
     * `professionLevelsGained`）：经验到账后**自动升级**（`CharacterProgressService` 唯一实现），
     * 无职业时职业两项为 `null`。
     */
    public record ExpAdjustView(
            String campaignCharacterId,
            String characterId,
            String characterName,
            Integer expAwarded,
            Integer expNow,
            Integer levelAfter,
            Integer levelsGained,
            Integer professionLevelAfter,
            Integer professionLevelsGained) {
    }

    /**
     * 战役角色卡视图——**三个读口子与两个写口子共用这一个形状**（§18.2）。
     *
     * `ownerNickname` 取不到时给 `null`，**不留空串**（§18.2 明确）。
     * `combatStatus` 是这一行自己的列（批次 8 起由战斗写），本批只读不解释。
     */
    public record CampaignCharacterView(
            String campaignCharacterId,
            String campaignId,
            String characterId,
            String characterName,
            String characterKind,
            String ownerUserId,
            String ownerNickname,
            String status,
            String combatStatus,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        public static CampaignCharacterView of(CampaignCharacterEntity entity,
                                              String characterName,
                                              String characterKind,
                                              String ownerUserId,
                                              String ownerNickname) {
            return new CampaignCharacterView(entity.getCampaignCharacterId(), entity.getCampaignId(),
                    entity.getCharacterId(), characterName, characterKind, ownerUserId, ownerNickname,
                    entity.getStatus(), entity.getCombatStatus(),
                    entity.getCreatedAt(), entity.getUpdatedAt());
        }
    }
}
