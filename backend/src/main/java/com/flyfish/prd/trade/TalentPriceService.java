package com.flyfish.prd.trade;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.item.ItemEntity;
import com.flyfish.prd.item.ItemService;
import com.flyfish.prd.talent.TalentDtos;
import com.flyfish.prd.talent.TalentService;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 天赋价格（{@code T_TALENT_PRICE}，接口契约 §68.6 / 业务规则 §26 R6）。
 *
 * 与 {@link SkillPriceService} **逐一对应**（两张表同构，4 个端点同形），只把
 * 技能换成天赋、错误码 `40423` 换成 `40422`。刻意各写一份的理由见 {@link SkillPriceService} 类注释
 * （与 `SkillService` / `TalentService` 刻意并行是同一个理由）。
 *
 * 判序、幂等、not-physically-delete 三条口径都在 {@link SkillPriceService} 里逐条写明，这里不重复；
 * 唯一的差别是**读可见范围**用的定义模块是 {@link TalentService}。
 */
@Service
public class TalentPriceService {

    /** 单价的合法范围（§68.6：整数 1..999999，与物品价格同一区间）。 */
    private static final int MIN_PRICE = 1;
    private static final int MAX_PRICE = 999_999;

    /** 价格行状态，取字典 {@code ENABLE_STATUS}（`ENABLED` 上架 / `DISABLED` 下架，行保留）。 */
    private static final String STATUS_ENABLED = "ENABLED";
    private static final String STATUS_DISABLED = "DISABLED";

    private final TalentPriceRepository repository;
    private final TalentService talentService;
    private final ItemService itemService;

    public TalentPriceService(TalentPriceRepository repository,
                              TalentService talentService,
                              ItemService itemService) {
        this.repository = repository;
        this.talentService = talentService;
        this.itemService = itemService;
    }

    // ---------- 维护端（§68.6 后 4 行） ----------

    /** 某天赋的**全部**价格行（含停用），`updated_at` 倒序。 */
    @Transactional(readOnly = true)
    public List<AbilityPriceDtos.TalentPriceView> listForTalent(String talentId,
                                                                String callerId,
                                                                boolean admin) {
        requireOwnedTalent(talentId, callerId, admin);
        List<TalentPriceEntity> rows =
                repository.findByTalentIdOrderByUpdatedAtDescTalentPriceIdAsc(talentId);
        Map<String, ItemEntity> currencies = itemService.itemsById(currencyIdsOf(rows));
        return rows.stream()
                .map(row -> AbilityPriceDtos.TalentPriceView.of(
                        row, currencies.get(row.getCurrencyItemId())))
                .toList();
    }

    /** 设价 / 改价（upsert）：同一店家同一 `(天赋, 货币)` 只有一行，存在则原地改价并置 `ENABLED`。 */
    @Transactional
    public AbilityPriceDtos.TalentPriceView upsert(String talentId,
                                                   String currencyItemId,
                                                   Integer price,
                                                   String callerId,
                                                   boolean admin) {
        requireOwnedTalent(talentId, callerId, admin);

        if (price == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "price 必填");
        }
        if (price < MIN_PRICE || price > MAX_PRICE) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "price 必须在 " + MIN_PRICE + "~" + MAX_PRICE + " 之间，当前 " + price);
        }

        ItemEntity currency = requireCurrencyItem(currencyItemId);

        LocalDateTime now = LocalDateTime.now();
        TalentPriceEntity row = repository
                .findByShopIdAndTalentIdAndCurrencyItemId(callerId, talentId, currencyItemId)
                .orElse(null);
        if (row == null) {
            row = TalentPriceEntity.create(UserService.newId(), now);
            row.setShopId(callerId);
            row.setTalentId(talentId);
            row.setCurrencyItemId(currencyItemId);
        }
        row.setPrice(price);
        // PUT 的语义是「这条价现在生效」：新价一律上架，下架是显式的 /disable 动作
        row.setStatus(STATUS_ENABLED);
        row.setUpdatedAt(now);
        row = repository.save(row);
        return AbilityPriceDtos.TalentPriceView.of(row, currency);
    }

    /** 上架（幂等）：行不存在 → `40431`；已是 `ENABLED` 就不动（也不刷新 `updated_at`）。 */
    @Transactional
    public AbilityPriceDtos.TalentPriceView enable(String talentId,
                                                   String currencyItemId,
                                                   String callerId,
                                                   boolean admin) {
        return setStatus(talentId, currencyItemId, callerId, admin, STATUS_ENABLED);
    }

    /** 下架（幂等）：行**保留**，只改状态（§68.6 末行：不物理删除）。 */
    @Transactional
    public AbilityPriceDtos.TalentPriceView disable(String talentId,
                                                    String currencyItemId,
                                                    String callerId,
                                                    boolean admin) {
        return setStatus(talentId, currencyItemId, callerId, admin, STATUS_DISABLED);
    }

    private AbilityPriceDtos.TalentPriceView setStatus(String talentId,
                                                       String currencyItemId,
                                                       String callerId,
                                                       boolean admin,
                                                       String status) {
        requireOwnedTalent(talentId, callerId, admin);
        TalentPriceEntity row = repository
                .findByShopIdAndTalentIdAndCurrencyItemId(callerId, talentId, currencyItemId)
                .orElseThrow(() -> new BizException(ErrorCode.ABILITY_PRICE_NOT_FOUND));
        if (!status.equals(row.getStatus())) {
            row.setStatus(status);
            row.setUpdatedAt(LocalDateTime.now());
            repository.save(row);
        }
        return AbilityPriceDtos.TalentPriceView.of(row,
                itemService.itemsById(List.of(currencyItemId)).get(currencyItemId));
    }

    // ---------- 商城侧（供 AbilityShopService 用） ----------

    /** 一批店家的**启用**价格行（商城浏览的原料）；过滤口径见 {@link SkillPriceService#enabledLinesOfShops}。 */
    @Transactional(readOnly = true)
    public List<AbilityPriceDtos.AbilityPriceLine> enabledLinesOfShops(Collection<String> shopIds) {
        if (shopIds.isEmpty()) {
            return List.of();
        }
        List<AbilityPriceDtos.AbilityPriceLine> lines = new ArrayList<>();
        for (TalentPriceEntity row : repository.findByShopIdIn(shopIds)) {
            if (!STATUS_ENABLED.equals(row.getStatus()) || row.getPrice() == null) {
                continue;
            }
            lines.add(new AbilityPriceDtos.AbilityPriceLine(
                    row.getTalentId(), row.getCurrencyItemId(), row.getPrice()));
        }
        return lines;
    }

    /**
     * 本组最低价（购买判序第 ② 步）：这批店家对该天赋该货币的**启用**行里最小的 `price`。
     * 没有 → `Optional.empty()`，调用方翻成 `40000`「未定价」（与 {@link SkillPriceService#lowestEnabledPrice} 同口径）。
     */
    @Transactional(readOnly = true)
    public Optional<Integer> lowestEnabledPrice(Collection<String> shopIds,
                                                String talentId,
                                                String currencyItemId) {
        if (shopIds.isEmpty() || talentId == null || currencyItemId == null) {
            return Optional.empty();
        }
        return repository.findByShopIdInAndTalentIdAndCurrencyItemId(shopIds, talentId, currencyItemId)
                .stream()
                .filter(row -> STATUS_ENABLED.equals(row.getStatus()))
                .map(TalentPriceEntity::getPrice)
                .filter(price -> price != null)
                .min(Integer::compareTo);
    }

    // ---------- 判序 ① / ② ----------

    /**
     * 取天赋定义并断言**当前调用者能维护它**（判序 ① + ②：先 `40422`，再 `40302`）。
     *
     * 用 {@code viewsByIds} 而不是 {@code detail}：后者按组过滤可见范围（§68.4），
     * 而定价是内部写路径，判「存不存在」只看定义表本身。
     */
    private void requireOwnedTalent(String talentId, String callerId, boolean admin) {
        if (talentId == null || talentId.isBlank()) {
            throw new BizException(ErrorCode.TALENT_NOT_FOUND);
        }
        TalentDtos.TalentView definition =
                talentService.viewsByIds(List.of(talentId)).get(talentId);
        if (definition == null) {
            throw new BizException(ErrorCode.TALENT_NOT_FOUND);
        }
        if (admin) {
            return;
        }
        String creatorId = definition.creatorId();
        if (creatorId == null || !creatorId.equals(callerId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能给自己创建的天赋定价");
        }
    }

    /** 货币物品校验（判序 ③）：存在 / 启用（`40415` / `40000`）+ `is_currency = 1`（`40000`）。 */
    private ItemEntity requireCurrencyItem(String currencyItemId) {
        if (currencyItemId == null || currencyItemId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "currencyItemId 必填");
        }
        ItemEntity currency = itemService.requireEnabled(currencyItemId);
        if (currency.getIsCurrency() == null || currency.getIsCurrency() != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "currencyItemId 必须是货币物品（is_currency = 1）");
        }
        return currency;
    }

    /** 列表要摊平的货币 id（去重、丢空；`itemsById` 一次批量读，不做 N+1）。 */
    private static Set<String> currencyIdsOf(List<TalentPriceEntity> rows) {
        Set<String> ids = new LinkedHashSet<>();
        for (TalentPriceEntity row : rows) {
            if (row.getCurrencyItemId() != null && !row.getCurrencyItemId().isBlank()) {
                ids.add(row.getCurrencyItemId());
            }
        }
        return ids;
    }
}
