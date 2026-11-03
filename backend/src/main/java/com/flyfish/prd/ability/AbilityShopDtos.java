package com.flyfish.prd.ability;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 技能天赋商城与待授予清单的传输对象（接口契约 §68.7）。
 *
 * 与项目其它模块一致的纪律：
 *
 * 1. **入参不挂 Bean Validation**：字段错误统一报 `40000`，而「哪一条先判」是 §68.7 的**顺序**
 *    要求（定义可见且启用 → 定价 → 货币 → 余额），交给框架会把判序从契约手里拿走
 *    （与 `ItemDtos` / `TradeDtos` 同一条理由）。
 * 2. **出参形状按契约原文**：{@link ShopItemView} 的 8 项与 §68.7 的 `AbilityShopItemView` 逐字一致；
 *    {@link GrantView} 的 12 项与 `AbilityGrantView` 逐字一致。定义字段（名称 / 图标 / 等级 / 类型）
 *    摊平进视图，前端一次请求就能渲染，不必逐行再查定义详情。
 * 3. **`iconUrl` 是生效值、`iconIsDefault` 说它是不是默认图**（默认素材通用规则 §25 R4）：
 *    两者都取自定义视图，商城不重新解析「空白就补默认图」——那正是 `DefaultAssets` 存在要消掉的东西。
 *
 * 定义**物理缺失**时（脏数据 / 定义被直接删库），行视图的 `abilityName` / `iconUrl` /
 * `abilityLevel` / `typeCode` 出 `null` 而不是抛 500（§68.7 明文）：那是一条历史凭据，
 * 不该让整张「我的待授予」表打不开。
 */
public final class AbilityShopDtos {

    private AbilityShopDtos() {
    }

    // ---------- 请求体 ----------

    /**
     * 购买 `{abilityType, abilityId, currencyItemId}`（§68.7 的 `BuyAbilityRequest`）。
     *
     * **数量不在请求体里**：本批数量恒 1（§68.11「不做批量购买」），让前端传一个只能填 1 的字段
     * 只会多一条"必须等于 1"的校验和一处误解。
     */
    public record BuyAbilityRequest(String abilityType, String abilityId, String currencyItemId) {
    }

    /** 授予到卡 `{characterId}`：目标必须是自己名下的一张卡（§68.7）。 */
    public record GrantAbilityRequest(String characterId) {
    }

    // ---------- 响应 ----------

    /**
     * 商城的一种货币价：`{currencyItemId, currencyName, unitPrice}`。
     *
     * `unitPrice` = 本组**最低单价**（买家视角，§68.7）；同一 `(定义, 货币)` 只会出现一次。
     */
    public record CurrencyPriceView(String currencyItemId, String currencyName, Integer unitPrice) {
    }

    /**
     * 商城的一项（`AbilityShopItemView`，8 项）：
     * `{abilityType, abilityId, abilityName, iconUrl, iconIsDefault, abilityLevel, typeCode, prices[]}`。
     *
     * `abilityType` 取字典 {@code ABILITY_TYPE}（{@link AbilityTypes}）；`typeCode` 是该能力**自己的**
     * 类型码（技能取字典 {@code SKILL_TYPE}、天赋取 {@code TALENT_TYPE}）——两个不是一回事：
     * 前者说"这是技能还是天赋"，后者说"这个技能是主动还是被动"。
     *
     * **无价不出现**（§68.7）：`prices` 恒非空，这个列表里的每一行都至少有一种货币能买。
     */
    public record ShopItemView(
            String abilityType,
            String abilityId,
            String abilityName,
            String iconUrl,
            boolean iconIsDefault,
            Integer abilityLevel,
            String typeCode,
            List<CurrencyPriceView> prices) {
    }

    /**
     * 购买响应（`BuyAbilityResponse`）：`{tradeId, grantId, abilityType, abilityId, currencyItemId,
     * paidAmount, amount}`。
     *
     * `paidAmount` 与 `amount` 都保留（§68.7 原文两项都写了）：本批数量恒 1，所以两者恒相等；
     * 将来若开批量，`paidAmount` 是单价、`amount` 是总额——现在就把两个名字留出来，
     * 比到时候再改响应形状便宜。
     */
    public record BuyAbilityResponse(
            String tradeId,
            String grantId,
            String abilityType,
            String abilityId,
            String currencyItemId,
            Integer paidAmount,
            Integer amount) {
    }

    /**
     * 待授予清单的一项（`AbilityGrantView`，12 项）：`{grantId, abilityType, abilityId, abilityName,
     * iconUrl, abilityLevel, typeCode, status, grantedCharacterId, grantedAt, tradeId, createdAt}`。
     *
     * `grantedCharacterId` / `grantedAt` 为空 = 尚未授予（`PENDING`）；`tradeId` 为空 = 不是买来的。
     * `iconIsDefault` **不在**这个视图里（§68.7 原文没有它）：待授予清单只需要显示一张图，
     * 不提供"恢复默认"这类操作，所以不需要区分是不是默认图。
     */
    public record GrantView(
            String grantId,
            String abilityType,
            String abilityId,
            String abilityName,
            String iconUrl,
            Integer abilityLevel,
            String typeCode,
            String status,
            String grantedCharacterId,
            LocalDateTime grantedAt,
            String tradeId,
            LocalDateTime createdAt) {
    }
}
