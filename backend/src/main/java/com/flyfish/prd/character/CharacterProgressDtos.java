package com.flyfish.prd.character;

/**
 * 玩家角色卡**战役外升级 / 加点**的传输对象（批次 106，契约 §98.1）。
 *
 * <p>与战役内那一套（{@code CampaignCharacterDtos.AttributeAllocationRequest} / {@code CharacterGrowthView}）
 * 的差别只有两点，其余逐字同形：
 * <ol>
 *   <li>回执首项从 {@code campaignCharacterId} 换成 <b>{@code characterId}</b>——这条路径没有战役上下文；</li>
 *   <li>本包的 DTO **不依赖 campaign 包**（依赖方向单向：campaign → character），所以两个 record
 *       各写一份，形状由契约 §98.1 钉死，不是两处各定一份口径。</li>
 * </ol>
 */
public final class CharacterProgressDtos {

    private CharacterProgressDtos() {
    }

    /**
     * 加点请求（契约 §98.1，与 §81.2 的请求体**逐字同形**）：五项增量，
     * **每项可空、给了必须 ≥ 1 的整数、至少给一项**。
     *
     * <p>五项声明成 {@link Object} 是**故意的**（与战役内那份同一理由）：负数 / 0 / 非整数
     * （`1.5` / `"abc"`）必须在服务层落 {@code 40000}，而不是在反序列化阶段被兜底成
     * {@code 50000}。解析实现是唯一的一份 {@link CharacterAttributeDeltaParser}
     * （两个端点共用，避免两套判定给出不同的错误码）。
     *
     * <p>未知字段由 Jackson 默认忽略（「未知字段不处理」）。
     */
    public record AttributeAllocationRequest(Object strength, Object constitution, Object spirit,
                                             Object agility, Object charm) {
    }

    /**
     * 升级 / 加点回执（契约 §98.1）：字段与 §81.3 的 {@code CharacterGrowthView} **逐项同形**，
     * 只把首项 {@code campaignCharacterId} 换成 {@code characterId}。
     *
     * <p>等级三项（`level` = 当前生效等级、`levelBefore` / `levelAfter`）与职业三项
     * （**无职业时三项 null**）都是生效值（NULL 按 0 读，批次 95 / 契约 §88.2）；
     * `exp` / `professionExp` 是当前累计值（升级 / 加点都不扣经验）；
     * `attrCap` = {@code levelAfter × 10}；三项上限是**操作后**的值（两个动作都只重算上限、
     * 当前值不动）。`attrsBefore` / `attrsAfter` 是五项基础属性的前后值。
     */
    public record CharacterProgressView(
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
}
