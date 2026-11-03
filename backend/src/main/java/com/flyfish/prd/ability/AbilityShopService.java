package com.flyfish.prd.ability;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.item.ItemEntity;
import com.flyfish.prd.item.ItemService;
import com.flyfish.prd.item.ItemStatuses;
import com.flyfish.prd.skill.SkillDtos;
import com.flyfish.prd.skill.SkillService;
import com.flyfish.prd.skill.SkillStatuses;
import com.flyfish.prd.talent.TalentDtos;
import com.flyfish.prd.talent.TalentService;
import com.flyfish.prd.talent.TalentStatuses;
import com.flyfish.prd.trade.AbilityPriceDtos;
import com.flyfish.prd.trade.AbilityTradeWriter;
import com.flyfish.prd.trade.SkillPriceService;
import com.flyfish.prd.trade.TalentPriceService;
import com.flyfish.prd.user.UserService;
import com.flyfish.prd.warehouse.WarehouseService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 技能天赋商城（玩家侧，接口契约 §68.7 前两行 / 业务规则 §26 R6）。
 *
 * ## 浏览
 *
 * 只含**启用**定义（且在调用者可见范围内，{@link AbilityVisibility} 与定义页同一口径）、
 * **启用**价格行、本组**状态正常**店家、**组启用**；同一 `(定义, 货币)` 取**最低单价**；
 * **无价不出现**。排序：`abilityType` 升序 → `abilityId` 升序（§68.7 明文，两请求顺序一致）。
 *
 * 「可见」与「能买」是两件事，分层实现：可见范围看定义与组（{@link AbilityVisibility}），
 * 能买看价格来源（本组 + 正常店家 + 组启用）。分开之后，「组被停用」表现为**空商店**（200 + `[]`）
 * 而不是 404——浏览不是写动作，没有"状态冲突"可报（与 `ItemPriceService#catalogForPlayer` 同一条）。
 *
 * ## 购买判序（顺序本身是判据，§68.7）
 *
 * ① 定义在可见范围内且启用（`40423` / `40422`、`40000`）→ ② 本组最低价存在（否则 `40000`「未定价」）
 * → ③ 货币物品存在 / 启用（`40415` / `40000`）且 `is_currency = 1`（`40000`）
 * → ④ 仓库货币够（`40927`）
 * → ⑤ 同事务：扣货币、写 `T_TRADE` + 两条明细、写 `T_ABILITY_GRANT`（`PENDING`）。
 *
 * **购买不判组闸**（§68.7 末条）：买来的是「待授予」凭据，越权在**授予**时按卡主的组拒绝
 * （{@link AbilityGroupGate}）。这条不是省事：凭据本身不带组，落在谁的卡上才决定合不合法，
 * 所以购买时根本无从判断。
 *
 * ## 不做
 *
 * 不做退款 / 转售 / 凭据转让 / 批量购买 / 库存与限购（§68.11 / 业务规则 §26.9）。
 * 交易记录只增不改——这条由「不写撤销端点」保证，不需要状态机。
 */
@Service
public class AbilityShopService {

    /** 能力类型码值，取字典 {@code ABILITY_TYPE}（沿 {@link AbilityTypes}）。 */
    private static final String TYPE_SKILL = AbilityTypes.SKILL;
    private static final String TYPE_TALENT = AbilityTypes.TALENT;

    /** 同一项内的货币价顺序：便宜的在前，价相同按货币 id 定序（与物品商店同一口径）。 */
    private static final Comparator<AbilityShopDtos.CurrencyPriceView> PRICE_ORDER = Comparator
            .comparing(AbilityShopDtos.CurrencyPriceView::unitPrice)
            .thenComparing(AbilityShopDtos.CurrencyPriceView::currencyItemId);

    /** 商城的稳定顺序：`abilityType` 升序 → `abilityId` 升序（§68.7）。 */
    private static final Comparator<AbilityShopDtos.ShopItemView> SHOP_ORDER = Comparator
            .comparing(AbilityShopDtos.ShopItemView::abilityType)
            .thenComparing(AbilityShopDtos.ShopItemView::abilityId);

    private final SkillService skillService;
    private final TalentService talentService;
    private final SkillPriceService skillPriceService;
    private final TalentPriceService talentPriceService;
    private final ItemService itemService;
    private final WarehouseService warehouseService;
    private final AbilityTradeWriter tradeWriter;
    private final AbilityGrantRepository grantRepository;
    private final AbilityVisibility visibility;

    public AbilityShopService(SkillService skillService,
                              TalentService talentService,
                              SkillPriceService skillPriceService,
                              TalentPriceService talentPriceService,
                              ItemService itemService,
                              WarehouseService warehouseService,
                              AbilityTradeWriter tradeWriter,
                              AbilityGrantRepository grantRepository,
                              AbilityVisibility visibility) {
        this.skillService = skillService;
        this.talentService = talentService;
        this.skillPriceService = skillPriceService;
        this.talentPriceService = talentPriceService;
        this.itemService = itemService;
        this.warehouseService = warehouseService;
        this.tradeWriter = tradeWriter;
        this.grantRepository = grantRepository;
        this.visibility = visibility;
    }

    // ---------- 浏览（§68.7 第一行） ----------

    /**
     * 本组可买的技能与天赋 + 各货币最低价。
     *
     * 五层过滤（顺序即口径）：价格来源店家（本组 + 正常 + 组启用）→ 启用价格行 →
     * 定义存在且启用 → 定义在玩家可见范围内 → 货币物品可用。
     * 最后按 `(定义, 货币)` 归并取最低价，无价的项不出现。
     */
    @Transactional(readOnly = true)
    public List<AbilityShopDtos.ShopItemView> catalog(String playerUserId) {
        String playerGroupId = visibility.groupIdOf(playerUserId);
        List<String> priceShopIds = visibility.priceSourceShopIds(playerGroupId);
        if (priceShopIds.isEmpty()) {
            // 无组 / 组停用 / 本组没有正常店家：没有"本组最低价"这个定义 → 空商店（不是报错）
            return List.of();
        }

        List<AbilityPriceDtos.AbilityPriceLine> skillLines =
                skillPriceService.enabledLinesOfShops(priceShopIds);
        List<AbilityPriceDtos.AbilityPriceLine> talentLines =
                talentPriceService.enabledLinesOfShops(priceShopIds);
        if (skillLines.isEmpty() && talentLines.isEmpty()) {
            return List.of();
        }

        Map<String, AbilityDefinition> definitions = new LinkedHashMap<>();
        definitions.putAll(skillDefinitions(idsOf(skillLines)));
        definitions.putAll(talentDefinitions(idsOf(talentLines)));

        // (abilityType, abilityId) → (currencyItemId → 最低单价)
        Map<String, Map<String, Integer>> lowest = new LinkedHashMap<>();
        Set<String> currencyIds = new LinkedHashSet<>();
        for (AbilityPriceDtos.AbilityPriceLine line : skillLines) {
            collectLowest(lowest, TYPE_SKILL, line, currencyIds, definitions, playerGroupId);
        }
        for (AbilityPriceDtos.AbilityPriceLine line : talentLines) {
            collectLowest(lowest, TYPE_TALENT, line, currencyIds, definitions, playerGroupId);
        }
        if (lowest.isEmpty()) {
            return List.of();
        }

        Map<String, ItemEntity> currencies = itemService.itemsById(currencyIds);
        List<AbilityShopDtos.ShopItemView> items = new ArrayList<>();
        for (Map.Entry<String, Map<String, Integer>> entry : lowest.entrySet()) {
            AbilityDefinition definition = definitions.get(entry.getKey());
            List<AbilityShopDtos.CurrencyPriceView> prices = new ArrayList<>();
            for (Map.Entry<String, Integer> price : entry.getValue().entrySet()) {
                ItemEntity currency = currencies.get(price.getKey());
                // 货币物品被停用 / 被删 / 被改成非货币之后，那条价挂不出去了：读侧过滤
                // （与 `ItemPriceService#catalogForPlayer` 同一口径，写入口只在定价时校验一次）
                if (!isUsableCurrency(currency)) {
                    continue;
                }
                prices.add(new AbilityShopDtos.CurrencyPriceView(
                        currency.getItemId(), currency.getItemName(), price.getValue()));
            }
            if (prices.isEmpty()) {
                // 无价不出现（§68.7）：全是挂不出去的货币价时整项消失
                continue;
            }
            prices.sort(PRICE_ORDER);
            items.add(new AbilityShopDtos.ShopItemView(
                    definition.abilityType(), definition.abilityId(), definition.name(),
                    definition.iconUrl(), definition.iconIsDefault(), definition.level(),
                    definition.typeCode(), prices));
        }
        items.sort(SHOP_ORDER);
        return items;
    }

    // ---------- 购买（§68.7 第二行） ----------

    /**
     * 购买一件能力：扣仓库货币、写交易、建一条待授予凭据。
     *
     * 判序见类注释。⑤ 之后的三个写动作在**同一个事务**里（本方法 `@Transactional`，
     * 三个协作者都是 `REQUIRED`）：货币扣了但凭据没落会变成"钱花了什么也没有"，
     * 那是本批最不能接受的失败形态。
     */
    @Transactional
    public AbilityShopDtos.BuyAbilityResponse buy(String playerUserId,
                                                  AbilityShopDtos.BuyAbilityRequest request) {
        String abilityType = requireAbilityType(request == null ? null : request.abilityType());
        // `request == null` 已在上一行按「abilityType 必填」报 40000；这里取其余字段也必须走同一道
        // 空判，否则空 body 会变成 NPE → 500，把「参数不合法」错报成「服务器内部错误」。
        String abilityId = requireText(request == null ? null : request.abilityId(), "abilityId");
        String currencyItemId = requireText(request == null ? null : request.currencyItemId(),
                "currencyItemId");

        String playerGroupId = visibility.groupIdOf(playerUserId);

        // ① 定义存在 + 在可见范围内 + 启用（不可见即 404，§68.4 末条）
        AbilityDefinition definition = requireVisibleEnabledDefinition(
                abilityType, abilityId, playerGroupId);

        // ② 本组最低价（未定价 / 全部下架 → 40000「未定价」）
        List<String> priceShopIds = visibility.priceSourceShopIds(playerGroupId);
        int unitPrice = lowestPrice(abilityType, priceShopIds, abilityId, currencyItemId);

        // ③ 货币物品存在 / 启用 / is_currency = 1（40415 / 40000）
        ItemEntity currency = requireCurrencyItem(currencyItemId);

        // ④ 仓库货币够（40927）
        int held = warehouseService.quantityOf(playerUserId, currency.getItemId());
        if (held < unitPrice) {
            throw new BizException(ErrorCode.TRADE_CURRENCY_INSUFFICIENT,
                    "仓库内货币不足：需要 " + unitPrice + "，持有 " + held);
        }

        // ⑤ 同事务：扣货币 → 写交易（主记录 + 两条明细）→ 建待授予行（PENDING）
        LocalDateTime now = LocalDateTime.now();
        warehouseService.deduct(playerUserId, currency.getItemId(), unitPrice);
        String tradeId = tradeWriter.recordPurchase(
                playerUserId, tradeTypeOf(abilityType), currency.getItemId(), unitPrice,
                abilityType, definition.abilityId());
        AbilityGrantEntity grant = grantRepository.save(AbilityGrantEntity.create(
                UserService.newId(), playerUserId, abilityType, definition.abilityId(), tradeId, now));

        return new AbilityShopDtos.BuyAbilityResponse(
                tradeId, grant.getGrantId(), abilityType, definition.abilityId(),
                currency.getItemId(), unitPrice, unitPrice);
    }

    // ---------- 定义读取（批量，不做 N+1） ----------

    /**
     * 按 id 批量取**技能**定义（内部入口 {@code viewsByIds}，**不过滤状态与可见范围**）。
     *
     * 不用 {@code detail}：那是对外读口，会按组过滤并对范围外给 404；这里是商城自己的读路径，
     * 「可见范围」由 {@link AbilityVisibility} 单独判——两件事分开才能给出契约要的错误码
     * （范围外与不存在都是 `40423`，但停用是 `40000`，判据在下面的 {@code status} 处）。
     */
    private Map<String, AbilityDefinition> skillDefinitions(Set<String> skillIds) {
        if (skillIds.isEmpty()) {
            return Map.of();
        }
        Map<String, AbilityDefinition> definitions = new LinkedHashMap<>();
        for (Map.Entry<String, SkillDtos.SkillView> entry
                : skillService.viewsByIds(skillIds).entrySet()) {
            SkillDtos.SkillView view = entry.getValue();
            definitions.put(TYPE_SKILL + "|" + entry.getKey(), new AbilityDefinition(
                    TYPE_SKILL, view.skillId(), view.skillName(), view.iconUrl(),
                    view.iconIsDefault(), view.skillLevel(), view.skillType(),
                    view.creatorId(), view.status()));
        }
        return definitions;
    }

    /** 按 id 批量取**天赋**定义（口径同 {@link #skillDefinitions}，只换定义模块）。 */
    private Map<String, AbilityDefinition> talentDefinitions(Set<String> talentIds) {
        if (talentIds.isEmpty()) {
            return Map.of();
        }
        Map<String, AbilityDefinition> definitions = new LinkedHashMap<>();
        for (Map.Entry<String, TalentDtos.TalentView> entry
                : talentService.viewsByIds(talentIds).entrySet()) {
            TalentDtos.TalentView view = entry.getValue();
            definitions.put(TYPE_TALENT + "|" + entry.getKey(), new AbilityDefinition(
                    TYPE_TALENT, view.talentId(), view.talentName(), view.iconUrl(),
                    view.iconIsDefault(), view.talentLevel(), view.talentType(),
                    view.creatorId(), view.status()));
        }
        return definitions;
    }

    /**
     * ① 的完整判定：定义存在（`40423` / `40422`）→ 在玩家可见范围内（同一个 404）→ 启用（`40000`）。
     *
     * 三个判定共用一个入口，是为了让浏览与购买**必然**同一口径：浏览用的
     * {@link #collectLowest} 走的也是这三个条件，只是它过滤而不是抛。
     */
    private AbilityDefinition requireVisibleEnabledDefinition(String abilityType,
                                                              String abilityId,
                                                              String playerGroupId) {
        Map<String, AbilityDefinition> definitions = TYPE_SKILL.equals(abilityType)
                ? skillDefinitions(Set.of(abilityId))
                : talentDefinitions(Set.of(abilityId));
        AbilityDefinition definition = definitions.get(abilityType + "|" + abilityId);
        if (definition == null) {
            throw new BizException(TYPE_SKILL.equals(abilityType)
                    ? ErrorCode.SKILL_NOT_FOUND : ErrorCode.TALENT_NOT_FOUND);
        }
        if (!visibility.isVisibleToPlayer(definition.creatorId(), playerGroupId)) {
            // 不可见即 404（§68.4 末条）：分开报就等于给了一条"这个定义存不存在"的探测通道
            throw new BizException(TYPE_SKILL.equals(abilityType)
                    ? ErrorCode.SKILL_NOT_FOUND : ErrorCode.TALENT_NOT_FOUND);
        }
        if (!isEnabled(definition)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    (TYPE_SKILL.equals(abilityType) ? "技能" : "天赋") + "未启用，不能购买");
        }
        return definition;
    }

    /** ② 本组最低价（`40000`「未定价」）：**购买不判组闸**，只判价（§68.7 末条）。 */
    private int lowestPrice(String abilityType, List<String> priceShopIds,
                            String abilityId, String currencyItemId) {
        Optional<Integer> price = TYPE_SKILL.equals(abilityType)
                ? skillPriceService.lowestEnabledPrice(priceShopIds, abilityId, currencyItemId)
                : talentPriceService.lowestEnabledPrice(priceShopIds, abilityId, currencyItemId);
        return price.orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID, "该能力未定价"));
    }

    // ---------- 内部：归并 ----------

    /**
     * 把一条价格行并进最低价表；同时把「通过浏览口径」的定义留在 `definitions` 里。
     *
     * 浏览口径（§68.7）：定义存在 + 启用 + 玩家可见。不通过的**整条价被丢掉**，
     * 于是那一项可能一个价都不剩 → 无价不出现。
     */
    private void collectLowest(Map<String, Map<String, Integer>> lowest,
                               String abilityType,
                               AbilityPriceDtos.AbilityPriceLine line,
                               Set<String> currencyIds,
                               Map<String, AbilityDefinition> definitions,
                               String playerGroupId) {
        AbilityDefinition definition = definitions.get(abilityType + "|" + line.abilityId());
        if (definition == null || !isEnabled(definition)
                || !visibility.isVisibleToPlayer(definition.creatorId(), playerGroupId)) {
            return;
        }
        lowest.computeIfAbsent(abilityType + "|" + definition.abilityId(),
                        key -> new LinkedHashMap<>())
                .merge(line.currencyItemId(), line.price(), Math::min);
        currencyIds.add(line.currencyItemId());
    }

    private static Set<String> idsOf(List<AbilityPriceDtos.AbilityPriceLine> lines) {
        Set<String> ids = new LinkedHashSet<>();
        for (AbilityPriceDtos.AbilityPriceLine line : lines) {
            if (line.abilityId() != null && !line.abilityId().isBlank()) {
                ids.add(line.abilityId());
            }
        }
        return ids;
    }

    // ---------- 内部：取值与判定 ----------

    private static String requireAbilityType(String abilityType) {
        String value = requireText(abilityType, "abilityType");
        if (!TYPE_SKILL.equals(value) && !TYPE_TALENT.equals(value)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "abilityType 只接受 " + TYPE_SKILL + " 或 " + TYPE_TALENT);
        }
        return value;
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, field + " 必填");
        }
        return value;
    }

    /** 定义是否启用：技能 / 天赋各用自己的状态码值（同一组码值，真源是字典 {@code ENABLE_STATUS}）。 */
    private static boolean isEnabled(AbilityDefinition definition) {
        return TYPE_SKILL.equals(definition.abilityType())
                ? SkillStatuses.ENABLED.equals(definition.status())
                : TalentStatuses.ENABLED.equals(definition.status());
    }

    /** 交易类型：两种能力各一个码值（§68.2 的 `TRADE_TYPE` 新增项）。 */
    private static String tradeTypeOf(String abilityType) {
        return TYPE_SKILL.equals(abilityType)
                ? AbilityTradeWriter.TYPE_SKILL_BUY
                : AbilityTradeWriter.TYPE_TALENT_BUY;
    }

    /** ③ 货币物品校验：存在 / 启用（`40415` / `40000`）+ `is_currency = 1`（`40000`）。 */
    private ItemEntity requireCurrencyItem(String currencyItemId) {
        ItemEntity currency = itemService.requireEnabled(currencyItemId);
        if (currency.getIsCurrency() == null || currency.getIsCurrency() != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "currencyItemId 必须是货币物品（is_currency = 1）");
        }
        return currency;
    }

    /** 浏览侧对货币物品的可用性判断（读侧过滤，不抛错——脏价不该让整张商城打不开）。 */
    private static boolean isUsableCurrency(ItemEntity currency) {
        return currency != null
                && ItemStatuses.ENABLED.equals(currency.getStatus())
                && currency.getIsCurrency() != null
                && currency.getIsCurrency() == 1;
    }

    /** 定义在商城语境下的最小字段集（技能 / 天赋各摊一次，之后的所有判定都只看它）。 */
    private record AbilityDefinition(
            String abilityType,
            String abilityId,
            String name,
            String iconUrl,
            boolean iconIsDefault,
            Integer level,
            String typeCode,
            String creatorId,
            String status) {
    }
}
