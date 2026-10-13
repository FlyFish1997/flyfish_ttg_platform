package com.flyfish.prd.battle;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 战斗模块的传输对象。字段名**逐字照**契约 §16.2（前端要照它写 `types.ts`）。
 *
 * 一条纪律：**不适用的字段一律 `null`**（不是 0）——「没掷骰」与「掷了个 0」必须能分开；
 * 「没移动」与「移动到 0,0」也一样。所以视图里的整型全部是包装类型。
 */
public final class BattleDtos {

    private BattleDtos() {
    }

    // ---------- 请求 ----------

    /**
     * 建战斗。`mapId` 必填；`randomSeed` **可选**（测试注入）。
     *
     * `randomSeed` 声明成 {@link Object} 是**故意的**：契约要求「`randomSeed` 不是整数 → `40000`」，
     * 而若声明成 `Integer`，`{"randomSeed":"abc"}` 会在反序列化阶段就抛
     * `HttpMessageNotReadableException`，被全局兜底接成 `50000`（服务器内部错误），
     * 把一个明确的调用方错误报成"服务器坏了"。收到 `Object` 之后由服务层判类型 → `40000`。
     */
    public record CreateBattleRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 32) String mapId,

            Object randomSeed) {
    }

    /** 加参战者：只能加**本战役**里**在用**（`ACTIVE`）的角色卡。 */
    public record AddParticipantRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 32) String campaignCharacterId) {
    }

    /**
     * 执行一次行动。
     *
     * `actionType` 只收 `MOVE` / `SKILL_DAMAGE`；`WEAPON_DAMAGE` 与别的值都是 `40000`（本批不产出）。
     * 坐标与技能字段**按行动类型分派**校验，所以都不用 `@NotNull`：
     * `MOVE` 缺坐标同样是 `40000`，但判断写在服务层、与 `actionType` 的校验在同一处。
     */
    public record BattleActionRequest(
            @jakarta.validation.constraints.NotBlank String actionType,

            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 32) String actorCampaignCharacterId,

            Integer toRowNo,

            Integer toColNo,

            @jakarta.validation.constraints.Size(max = 32) String targetCampaignCharacterId,

            @jakarta.validation.constraints.Size(max = 32) String skillId) {
    }

    // ---------- 响应 ----------

    /** 战斗视图（契约 §16.2）。 */
    public record BattleView(
            String battleId,
            String campaignId,
            String mapId,
            String status,
            Integer roundNo,
            Integer randomSeed,
            LocalDateTime startedAt,
            LocalDateTime endedAt,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        public static BattleView of(BattleEntity entity) {
            return new BattleView(
                    entity.getBattleId(), entity.getCampaignId(), entity.getMapId(), entity.getStatus(),
                    entity.getRoundNo(), entity.getRandomSeed(), entity.getStartedAt(), entity.getEndedAt(),
                    entity.getCreatedAt(), entity.getUpdatedAt());
        }
    }

    /**
     * 参战者视图（契约 §16.2）。
     *
     * `characterName` 从 `T_CHARACTER` **派生**、`combatStatus` 从
     * `T_CAMPAIGN_CHARACTER.combat_status` **派生**——前端要能一眼看出谁已经不可战斗。
     * `initiativeOrder` 在**先手结算前为 `null`**。
     */
    public record BattleParticipantView(
            String participantId,
            String battleId,
            String campaignCharacterId,
            String characterName,
            String combatStatus,
            Integer initiativeOrder,
            LocalDateTime createdAt) {
    }

    /**
     * 战斗详情 = 战斗 + 参战者（含先手顺序）。
     *
     * 战斗那 10 个字段**摊平在同一层**（与 {@link BattleView} 同名同义），只多一个 `participants`：
     * 嵌套一层 `battle` 会让前端为"详情"再学一套形状，而契约只说要"战斗 + 参战者"。
     */
    public record BattleDetailView(
            String battleId,
            String campaignId,
            String mapId,
            String status,
            Integer roundNo,
            Integer randomSeed,
            LocalDateTime startedAt,
            LocalDateTime endedAt,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            List<BattleParticipantView> participants) {

        public static BattleDetailView of(BattleEntity entity, List<BattleParticipantView> participants) {
            return new BattleDetailView(
                    entity.getBattleId(), entity.getCampaignId(), entity.getMapId(), entity.getStatus(),
                    entity.getRoundNo(), entity.getRandomSeed(), entity.getStartedAt(), entity.getEndedAt(),
                    entity.getCreatedAt(), entity.getUpdatedAt(), participants);
        }
    }

    /** 行动结果视图（契约 §16.2）：不适用本行动的字段都是 `null`。 */
    public record BattleActionView(
            String actionId,
            String battleId,
            Integer roundNo,
            String actionType,
            String actorParticipantId,
            String targetParticipantId,
            Integer fromRowNo,
            Integer fromColNo,
            Integer toRowNo,
            Integer toColNo,
            Integer staminaCost,
            String skillId,
            Integer hitValue,
            Integer hitRoll,
            Integer isHit,
            Integer damageValue,
            Integer healthBefore,
            Integer healthAfter,
            LocalDateTime createdAt) {

        public static BattleActionView of(BattleActionEntity entity) {
            return new BattleActionView(
                    entity.getActionId(), entity.getBattleId(), entity.getRoundNo(), entity.getActionType(),
                    entity.getActorParticipantId(), entity.getTargetParticipantId(),
                    entity.getFromRowNo(), entity.getFromColNo(), entity.getToRowNo(), entity.getToColNo(),
                    entity.getStaminaCost(), entity.getSkillId(),
                    entity.getHitValue(), entity.getHitRoll(), entity.getIsHit(),
                    entity.getDamageValue(), entity.getHealthBefore(), entity.getHealthAfter(),
                    entity.getCreatedAt());
        }
    }
}
