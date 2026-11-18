package com.flyfish.prd.ability;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 技能天赋商城与清单（「我已拥有」）的传输对象（接口契约 §68.7 / §98.2）。
 *
 * 与项目其它模块一致的纪律：
 *
 * 1. **入参不挂 Bean Validation**：字段错误统一报 `40000`，而「哪一条先判」是 §68.7 的**顺序**
 *    要求（定义可见且启用 → 定价 → 货币 → 余额），交给框架会把判序从契约手里拿走
 *    （与 `ItemDtos` / `TradeDtos` 同一条理由）。
 * 2. **出参形状按契约原文**：{@link ShopItemView} 的 8 项与 §68.7 的 `AbilityShopItemView` 逐字一致；
 *    {@link GrantView} 的 12 项与 `AbilityGrantView` 逐字一致，第 13 项 `grantedCards`
 *    是批次 106（§98.2）追加的。定义字段（名称 / 图标 / 等级 / 类型）
 *    摊平进视图，前端一次请求就能渲染，不必逐行再查定义详情。
 * 3. **`iconUrl` 是生效值、`iconIsDefault` 说它是不是默认图**（默认素材通用规则 §25 R4）：
 *    两者都取自定义视图，商城不重新解析「空白就补默认图」——那正是 `DefaultAssets` 存在要消掉的东西。
 *
 * 定义**物理缺失**时（脏数据 / 定义被直接删库），行视图的 `abilityName` / `iconUrl` /
 * `abilityLevel` / `typeCode` 出 `null` 而不是抛 500（§68.7 明文）：那是一条历史凭据，
 * 不该让整张「我已拥有」表打不开。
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

    /**
     * 店家 / 管理员发放给玩家 `{playerIds}`（接口契约 §100.2 的 `GrantToPlayersRequest`）。
     *
     * **去重后 1~200 个**：空数组 / 非数组 / 超过 200 → `40000`。这里不挂 Bean Validation，
     * 理由同类注释：判序（可见 → 启用 → 形状 → 目标 → 组 → 组闸 → 重复跳过）在服务层，
     * 交给框架校验会把顺序从契约手里拿走。
     */
    public record GrantToPlayersRequest(List<String> playerIds) {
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
     * 一份凭据「已经授予到」的一张卡：`{characterId, characterName}`（§98.2）。
     *
     * 只列**本人名下、且该卡现在仍拥有这条能力**的卡（技能看 `EQUIPPED`、天赋看 `EFFECTIVE`）：
     * 解除授予之后这张卡就不算「已授予到」，可以重新授予（§94.2 与 §98.2 同一条口径）。
     */
    public record GrantedCardView(String characterId, String characterName) {
    }

    /**
     * 我已拥有清单的一项（`AbilityGrantView`，**13 项**）：`{grantId, abilityType, abilityId,
     * abilityName, iconUrl, abilityLevel, typeCode, status, grantedCharacterId, grantedAt, tradeId,
     * createdAt, grantedCards}`。
     *
     * 前 12 项与 §68.7 原文逐字一致；第 13 项 `grantedCards` 是批次 106（§98.2）**追加**的：
     * 一份凭据可授予多张卡之后，界面要能显示「已授予 N 张卡」，光有最近一次的
     * `grantedCharacterId` 不够。
     *
     * 语义按 §98.2 的新口径读：
     * - `status = PENDING` = 还没授予过任何卡；`GRANTED` = **已至少授予过一张卡，仍可继续授予**；
     * - `grantedCharacterId` / `grantedAt` 记**最近一次**授予的卡与时间，不是「唯一一次」；
     * - `grantedCards` 按 `characterId` 升序，没有则空数组 `[]`（**不返回 null**：前端不必再判空）。
     *
     * `tradeId` 为空 = 不是买来的。`iconIsDefault` **不在**这个视图里（§68.7 原文没有它）：
     * 清单只需要显示一张图，不提供"恢复默认"这类操作，所以不需要区分是不是默认图。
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
            LocalDateTime createdAt,
            List<GrantedCardView> grantedCards) {
    }

    /**
     * 发放成功的一名玩家：`{grantId, playerId, playerName}`（接口契约 §100.2 的 `GrantedPlayerView`）。
     *
     * `grantId` 是这次新落的 `PENDING` 凭据 id；`playerName` 取**昵称，空则登录名**（§100.2）。
     */
    public record GrantedPlayerView(String grantId, String playerId, String playerName) {
    }

    /**
     * 被跳过的一名玩家：`{playerId, playerName, reason}`（接口契约 §100.2 的 `SkippedPlayerView`）。
     *
     * 本批 `reason` 只有 `ALREADY_OWNED`（该玩家已有这件能力的凭据，`PENDING` / `GRANTED` 任意状态）——
     * 业务规则 §52 R4：重复发放是**跳过**，不是失败，其余玩家照发。
     */
    public record SkippedPlayerView(String playerId, String playerName, String reason) {
    }

    /**
     * 发放回执（接口契约 §100.2 的 `GrantToPlayersView`）：
     * `{abilityType, abilityId, grantedCount, skippedCount, granted[], skipped[]}`。
     *
     * `granted` / `skipped` 都按**请求里 `playerIds` 的顺序**输出（去重后保留首次出现的位置）。
     * `grantedCount` / `skippedCount` 是两项数组的长度，单独给出是为了前端不必自己数数组。
     */
    public record GrantToPlayersView(
            String abilityType,
            String abilityId,
            int grantedCount,
            int skippedCount,
            List<GrantedPlayerView> granted,
            List<SkippedPlayerView> skipped) {
    }
}
