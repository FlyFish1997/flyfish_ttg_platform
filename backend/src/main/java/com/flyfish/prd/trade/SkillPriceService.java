package com.flyfish.prd.trade;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.item.ItemEntity;
import com.flyfish.prd.item.ItemService;
import com.flyfish.prd.skill.SkillDtos;
import com.flyfish.prd.skill.SkillService;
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
 * 技能价格（{@code T_SKILL_PRICE}，接口契约 §68.6 / 业务规则 §26 R6）。
 *
 * 与 {@link TalentPriceService} 是**并行的一对**（两张表完全同构，8 个端点一一对应）。
 * 刻意各写一份而不抽公共基类：与 `SkillService` / `TalentService` 刻意并行是同一个理由——
 * 两张表的读侧口径将来很可能分叉（技能价格要带消耗信息、天赋价格不需要），
 * 现在抽出来的「共性」很快会变成要加开关的抽象。
 *
 * ## 权限：定价权 = 定义写权（§26 R6 / 接口契约 §68.6）
 *
 * 店家只能给自己创建的技能定价；管理员不限定。`creator_id` 为空的历史定义对店家一律 `40302`
 * （它不是「公共技能」，只有管理员能维护——与物品定义 §53.3、业务规则 §26 R1 逐字同一条口径）。
 *
 * ## 判序（顺序本身是判据，§68.6）
 *
 * 定义不存在（`40423`）→ **写权**（`40302`）→ `price` 1..999999（`40000`）
 * → 货币物品存在 / 启用（`40415` / `40000`）且 `is_currency = 1`（`40000`）。
 *
 * ## 价格行不物理删除
 *
 * 下架 = `status = DISABLED`（行保留），再次上架复用同一行。`enable` / `disable` 幂等，
 * 行不存在 → `40431`。
 *
 * ## 一行价格属于「定价人」
 *
 * 表的唯一键是 `(shop_id, skill_id, currency_item_id)`，而 `enable` / `disable` 的路径里**没有店家段**
 * （`POST /api/skills/{id}/prices/{currencyItemId}/disable`）——所以这一行的店家只能是**调用者自己**：
 * 路径里的 `currencyItemId` 加上调用者身份才唯一确定一行。这不是限制而是判据：
 * 定价权 = 定义写权，谁定价谁维护自己那行。读列表则给**该定义的「全部」价格行**（§68.6 原文），
 * 所以定义页也能看到管理员给自己挂过的价。
 */
@Service
public class SkillPriceService {

    /** 单价的合法范围（§68.6：整数 1..999999，与物品价格同一区间）。 */
    private static final int MIN_PRICE = 1;
    private static final int MAX_PRICE = 999_999;

    /**
     * 价格行的状态码值，对应字典 {@code ENABLE_STATUS}（真源 {@code tools/schema/seeds/dict.json}）。
     *
     * 与技能的启用状态是**同一组码值但不同含义**：这里表示「这条价上不上架」，
     * 与技能定义本身是否启用无关（技能停用不自动下架它的价——停用只是不再能被授予 / 施放）。
     */
    private static final String STATUS_ENABLED = "ENABLED";
    private static final String STATUS_DISABLED = "DISABLED";

    private final SkillPriceRepository repository;
    private final SkillService skillService;
    private final ItemService itemService;

    public SkillPriceService(SkillPriceRepository repository,
                             SkillService skillService,
                             ItemService itemService) {
        this.repository = repository;
        this.skillService = skillService;
        this.itemService = itemService;
    }

    // ---------- 维护端（§68.6 前 4 行） ----------

    /** 某技能的**全部**价格行（含停用），`updated_at` 倒序。 */
    @Transactional(readOnly = true)
    public List<AbilityPriceDtos.SkillPriceView> listForSkill(String skillId,
                                                              String callerId,
                                                              boolean admin) {
        requireOwnedSkill(skillId, callerId, admin);
        List<SkillPriceEntity> rows =
                repository.findBySkillIdOrderByUpdatedAtDescSkillPriceIdAsc(skillId);
        Map<String, ItemEntity> currencies = itemService.itemsById(currencyIdsOf(rows));
        return rows.stream()
                .map(row -> AbilityPriceDtos.SkillPriceView.of(
                        row, currencies.get(row.getCurrencyItemId())))
                .toList();
    }

    /**
     * 设价 / 改价（upsert）：同一店家同一 `(技能, 货币)` 只有一行，存在则原地改价并置 `ENABLED`。
     *
     * 判序见类注释。改价**不写操作日志**、也**不留历史版本**（§68.11：改价即覆盖，与物品价格同一条口径）。
     */
    @Transactional
    public AbilityPriceDtos.SkillPriceView upsert(String skillId,
                                                  String currencyItemId,
                                                  Integer price,
                                                  String callerId,
                                                  boolean admin) {
        requireOwnedSkill(skillId, callerId, admin);

        if (price == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "price 必填");
        }
        if (price < MIN_PRICE || price > MAX_PRICE) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "price 必须在 " + MIN_PRICE + "~" + MAX_PRICE + " 之间，当前 " + price);
        }

        ItemEntity currency = requireCurrencyItem(currencyItemId);

        LocalDateTime now = LocalDateTime.now();
        SkillPriceEntity row = repository
                .findByShopIdAndSkillIdAndCurrencyItemId(callerId, skillId, currencyItemId)
                .orElse(null);
        if (row == null) {
            row = SkillPriceEntity.create(UserService.newId(), now);
            row.setShopId(callerId);
            row.setSkillId(skillId);
            row.setCurrencyItemId(currencyItemId);
        }
        row.setPrice(price);
        // PUT 的语义是「这条价现在生效」：新价一律上架，下架是显式的 /disable 动作
        row.setStatus(STATUS_ENABLED);
        row.setUpdatedAt(now);
        row = repository.save(row);
        return AbilityPriceDtos.SkillPriceView.of(row, currency);
    }

    /** 上架（幂等）：行不存在 → `40431`；已是 `ENABLED` 就不动（也不刷新 `updated_at`）。 */
    @Transactional
    public AbilityPriceDtos.SkillPriceView enable(String skillId,
                                                  String currencyItemId,
                                                  String callerId,
                                                  boolean admin) {
        return setStatus(skillId, currencyItemId, callerId, admin, STATUS_ENABLED);
    }

    /** 下架（幂等）：行**保留**，只改状态（§68.6 末行：不物理删除）。 */
    @Transactional
    public AbilityPriceDtos.SkillPriceView disable(String skillId,
                                                   String currencyItemId,
                                                   String callerId,
                                                   boolean admin) {
        return setStatus(skillId, currencyItemId, callerId, admin, STATUS_DISABLED);
    }

    private AbilityPriceDtos.SkillPriceView setStatus(String skillId,
                                                      String currencyItemId,
                                                      String callerId,
                                                      boolean admin,
                                                      String status) {
        requireOwnedSkill(skillId, callerId, admin);
        SkillPriceEntity row = repository
                .findByShopIdAndSkillIdAndCurrencyItemId(callerId, skillId, currencyItemId)
                .orElseThrow(() -> new BizException(ErrorCode.ABILITY_PRICE_NOT_FOUND));
        if (!status.equals(row.getStatus())) {
            row.setStatus(status);
            row.setUpdatedAt(LocalDateTime.now());
            repository.save(row);
        }
        return AbilityPriceDtos.SkillPriceView.of(row,
                itemService.itemsById(List.of(currencyItemId)).get(currencyItemId));
    }

    // ---------- 商城侧（供 AbilityShopService 用） ----------

    /**
     * 一批店家的**启用**价格行（商城浏览的原料）。
     *
     * 只返回启用行、且 `price` 非空：**下架 = 不可买**。技能是否启用、调用者是否可见、
     * 店家 / 组是否正常都由调用方判（那是商城模块的口径，不是价格表的口径）。
     */
    @Transactional(readOnly = true)
    public List<AbilityPriceDtos.AbilityPriceLine> enabledLinesOfShops(Collection<String> shopIds) {
        if (shopIds.isEmpty()) {
            return List.of();
        }
        List<AbilityPriceDtos.AbilityPriceLine> lines = new ArrayList<>();
        for (SkillPriceEntity row : repository.findByShopIdIn(shopIds)) {
            if (!STATUS_ENABLED.equals(row.getStatus()) || row.getPrice() == null) {
                continue;
            }
            lines.add(new AbilityPriceDtos.AbilityPriceLine(
                    row.getSkillId(), row.getCurrencyItemId(), row.getPrice()));
        }
        return lines;
    }

    /**
     * 本组最低价（购买判序第 ② 步）：这批店家对该技能该货币的**启用**行里最小的 `price`。
     *
     * 没有（无价 / 全部下架）→ `Optional.empty()`，调用方翻成 `40000`「未定价」。
     * **不过滤技能与货币的启用状态**：那是判序的后续步骤（① 与 ③），两件事混在一起就给不出正确的错误码
     * （与 {@code ItemPriceService#lowestPriceForPlayer} 同一条口径）。
     */
    @Transactional(readOnly = true)
    public Optional<Integer> lowestEnabledPrice(Collection<String> shopIds,
                                                String skillId,
                                                String currencyItemId) {
        if (shopIds.isEmpty() || skillId == null || currencyItemId == null) {
            return Optional.empty();
        }
        return repository.findByShopIdInAndSkillIdAndCurrencyItemId(shopIds, skillId, currencyItemId)
                .stream()
                .filter(row -> STATUS_ENABLED.equals(row.getStatus()))
                .map(SkillPriceEntity::getPrice)
                .filter(price -> price != null)
                .min(Integer::compareTo);
    }

    // ---------- 判序 ① / ② ----------

    /**
     * 取技能定义并断言**当前调用者能维护它**（判序 ① + ②：先 `40423`，再 `40302`）。
     *
     * 用 {@code viewsByIds} 而不是 {@code detail}：后者是**对外读口**，按组过滤可见范围（§68.4），
     * 而定价是内部写路径——判「这个定义存不存在」只看定义表本身，不能因为调用者看不到就打 404。
     * 返回的视图只用来取 `creatorId`（`null` = 历史定义 / 管理员早期建的定义）。
     */
    private void requireOwnedSkill(String skillId, String callerId, boolean admin) {
        if (skillId == null || skillId.isBlank()) {
            throw new BizException(ErrorCode.SKILL_NOT_FOUND);
        }
        SkillDtos.SkillView definition = skillService.viewsByIds(List.of(skillId)).get(skillId);
        if (definition == null) {
            throw new BizException(ErrorCode.SKILL_NOT_FOUND);
        }
        if (admin) {
            return;
        }
        String creatorId = definition.creatorId();
        if (creatorId == null || !creatorId.equals(callerId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能给自己创建的技能定价");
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
    private static Set<String> currencyIdsOf(List<SkillPriceEntity> rows) {
        Set<String> ids = new LinkedHashSet<>();
        for (SkillPriceEntity row : rows) {
            if (row.getCurrencyItemId() != null && !row.getCurrencyItemId().isBlank()) {
                ids.add(row.getCurrencyItemId());
            }
        }
        return ids;
    }
}
