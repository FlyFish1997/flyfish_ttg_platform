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

    /** 主持人指定 / 取消指定某个 NPC 参与行动排序（用户 2026-12-19）：`designated` 必填布尔值。 */
    public record TurnDesignationRequest(Object designated) {
    }

    /**
     * 手动补发经验（D42，契约 §38.3；§45.6 收紧）：
     * `amount` **必须是 > 0 的整数**（`≤ 0` → `40000`，不再允许扣经验）；`reason` 可选（进操作日志）。
     *
     * `amount` 声明成 {@link Object} 是**故意的**（与 `BattleDtos.CreateBattleRequest#randomSeed`
     * 同一理由）：非法类型必须在服务层落 `40000`，而不是反序列化阶段被兜底成 `50000`。
     */
    public record ExpAdjustRequest(Object amount, String reason) {
    }

    /**
     * 经验补发结果（契约 §38.3；契约 §45 追加升级结果，§45.3；**批次 84 起不再自动升级**）：
     * `expAwarded` = 本次补发量，**恒等于请求里的 `amount`**（§45.6 起没有 `max(0,…)` 夹取，
     * 也就不再有「实际生效增量」这层语义）；`expNow` = `expBefore + amount`。
     *
     * 4 项升级结果（`levelAfter` / `levelsGained` / `professionLevelAfter` /
     * `professionLevelsGained`）**保留形状**：批次 84 起经验到账只累加，等级前后恒相同、
     * `levelsGained` 恒 0；升级由 `CharacterGrowthService#levelUp` 手动触发并返回
     * {@link CharacterGrowthView}。无职业时职业两项仍为 `null`。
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
     * 属性点加点请求（批次 84，契约 §81.3）：五项增量，**每项可空、给了必须 ≥ 1 的整数、至少给一项**。
     *
     * <p>五项声明成 {@link Object} 是**故意的**（与 {@link ExpAdjustRequest#amount()} 同一理由）：
     * 负数 / 0 / 非整数（`1.5` / `"abc"`）必须在服务层落 `40000`，而不是在反序列化阶段被
     * 兜底成 `50000`。未知字段由 Jackson 默认忽略（「未知字段不处理」）。
     */
    public record AttributeAllocationRequest(Object strength, Object constitution, Object spirit,
                                             Object agility, Object charm) {
    }

    /**
     * 升级 / 加点回执（批次 84，契约 §81.3，两个端点同一形状）。
     *
     * <p>等级三项（`level` = 当前生效等级、`levelBefore` / `levelAfter`）与职业三项
     * （**无职业时三项 null**）都是**生效值**（NULL 按 1 读）；`exp` / `professionExp` 是当前累计值
     * （升级 / 加点都不扣经验）。`attrCap` = `levelAfter × 10`；三项上限是**操作后**的值
     * （升级 / 加点都只重算上限、当前值不动）。`attrsBefore` / `attrsAfter` 是五项基础属性的前后值。
     */
    public record CharacterGrowthView(
            String campaignCharacterId,
            String characterId,
            String characterName,
            Integer level,
            Integer levelBefore,
            Integer levelAfter,
            Integer levelsGained,
            Integer professionLevelBefore,
            Integer professionLevelAfter,
            Integer professionLevelsGained,
            Integer exp,
            Integer professionExp,
            Integer attrPointBefore,
            Integer attrPointAfter,
            AttributeValues attrsBefore,
            AttributeValues attrsAfter,
            Integer attrCap,
            Integer maxHealthPoint,
            Integer maxSpiritPoint,
            Integer maxStaminaPoint) {
    }

    /** 五项基础属性的一组值（回执里 `attrsBefore` / `attrsAfter` 的元素形状）。 */
    public record AttributeValues(
            Integer strength,
            Integer constitution,
            Integer spirit,
            Integer agility,
            Integer charm) {
    }

    /**
     * 战役角色卡视图——**三个读口子与两个写口子共用这一个形状**（§18.2）。
     *
     * `ownerNickname` 取不到时给 `null`，**不留空串**（§18.2 明确）。
     * `combatStatus` 是这一行自己的列（契约 §16 起由战斗写），本批只读不解释。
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
            LocalDateTime updatedAt,
            /**
             * **视野是否共享给玩家**（D167 / 契约 §140.1）：0 = 不共享，1 = 共享；空按 0。
             * 只对 NPC 与固定物建筑有意义，玩家卡恒 0。
             */
            Integer visionSharedToPlayers,
            /**
             * 主持人指定参与行动排序（用户 2026-12-19）：0 = 未指定，1 = 指定；空按 0。
             * 只对 NPC 有意义，玩家卡恒 0。
             */
            Integer turnDesignated) {

        public static CampaignCharacterView of(CampaignCharacterEntity entity,
                                              String characterName,
                                              String characterKind,
                                              String ownerUserId,
                                              String ownerNickname) {
            return new CampaignCharacterView(entity.getCampaignCharacterId(), entity.getCampaignId(),
                    entity.getCharacterId(), characterName, characterKind, ownerUserId, ownerNickname,
                    entity.getStatus(), entity.getCombatStatus(),
                    entity.getCreatedAt(), entity.getUpdatedAt(),
                    entity.getVisionSharedToPlayers() == null ? 0 : entity.getVisionSharedToPlayers(),
                    entity.getTurnDesignated() == null ? 0 : entity.getTurnDesignated());
        }
    }

    /**
     * **拉人时可选的玩家角色卡**（批次 157 / 契约 §147）：店家搜到玩家后先选卡，再把「人 + 卡」一起拉进战役。
     *
     * <p>口径（用户 2026-12-08 更正）：「可被拉进战役」= **拉进来会在用**（`ACTIVE`）——
     * 因此校验 14（这张卡在别的未结束战役里在用）与校验 19（他在本战役已有一张在用玩家卡）
     * 命中的卡**不出现在候选里**，不能靠「拉进来先停用」凑数。
     * 已在本战役的卡同样不出现在候选里。
     */
    public record PlayerCardCandidateView(
            String characterId,
            String characterName,
            Integer level,
            String portraitUrl) {
    }
}
