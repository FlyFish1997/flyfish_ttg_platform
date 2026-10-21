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
     * 手动补发 / 调整经验（批次 31 / D42，契约 §38.3 第 5 行）：
     * `amount` **整型且非 0**（可为负，否则 `40000`）；`reason` 可选（进操作日志）。
     *
     * `amount` 声明成 {@link Object} 是**故意的**（与 `BattleDtos.CreateBattleRequest#randomSeed`
     * 同一理由）：非法类型必须在服务层落 `40000`，而不是反序列化阶段被兜底成 `50000`。
     */
    public record ExpAdjustRequest(Object amount, String reason) {
    }

    /**
     * 经验调整结果（批次 31，契约 §38.3）：`expAwarded` = **实际生效增量**
     * （`expAfter − expBefore`；被 `max(0, …)` 夹小时与请求里的 `amount` 不同）；
     * `expNow` = 调整后的 `T_CHARACTER.exp`。
     */
    public record ExpAdjustView(
            String campaignCharacterId,
            String characterId,
            String characterName,
            Integer expAwarded,
            Integer expNow) {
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
