package com.flyfish.prd.trade;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.item.ItemEntity;
import com.flyfish.prd.item.ItemService;
import com.flyfish.prd.item.ItemStatuses;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.shopgroup.ShopGroupRepository;
import com.flyfish.prd.shopgroup.ShopGroupStatuses;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.user.UserService;
import com.flyfish.prd.user.UserStatuses;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 物品价格（`T_ITEM_PRICE`，批次 25 / D41，契约 §32.2–§32.4）。
 *
 * 本类是价格表的**唯一服务入口**；`TradeService`（backend-b 的交易模块）复用
 * {@link #lowestPriceForPlayer} 取「玩家本组最低价」——那是**冻结签名**，不得改名 / 改参数 / 改返回类型。
 *
 * ## 权限与组闸（§32.3）
 *
 * - **价格维护**：`SHOP` 只能维护 `shopId = 自己` 的价（否则 `40302`）；`ADMIN` 可以维护任意
 *   **SHOP** 账号的价格（目标非 SHOP → `40000`；目标不存在 → `40400`）。
 *   唯一落点是 {@link #requireManageableShop}——读列表与 upsert 共用同一道闸。
 * - **玩家浏览**：只返回**本组**（玩家 `group_id`）里**状态正常**的店家、且**组启用**的价格；
 *   玩家没有组 / 组已停用 → **空列表**（不是报错：浏览不是写操作，没有"状态冲突"可报）。
 *
 * ## 价格口径（§32.5 / §15 第 1、3 条）
 *
 * - 同一 `(item, currency)` 跨店家只取**最低单价**（买家视角）；
 * - 店家自己看到的是**自己的全部价格行**（不聚合）；
 * - 价格表**没有历史版本**：PUT 即 upsert，旧价被覆盖（§32.9 效力边界 ⑧）。
 *
 * ## 判序（顺序本身是判据）
 *
 * upsert：权限（`40400` / `40000` / `40302`）→ `price` 必填与范围 1..999999（`40000`）
 * → 物品存在且启用（`40415` / `40000`）→ 货币物品存在且启用（`40415` / `40000`）
 * 且 `is_currency = 1`（`40000`）。
 *
 * 与「启用」有关的两件事分开：**写价格**要求物品 / 货币都启用（不然等于给停用品标价），
 * **读价格**（玩家商店）也过滤停用项；但 {@link #lowestPriceForPlayer} **不过滤启用状态**——
 * 购买 / 出售的判序里「有没有价」是第 ① 步、物品是否启用是第 ② 步（§32.5），
 * 两件事分开才能给出正确的错误码。
 */
@Service
public class ItemPriceService {

    /** 单价的合法范围（§32.3：整数 1..999999）。 */
    private static final int MIN_PRICE = 1;
    private static final int MAX_PRICE = 999_999;

    /** 玩家商店里物品的稳定顺序：新建的在前、同一时刻按主键升序（与 `GET /api/items` 一致）。 */
    private static final Comparator<ItemEntity> ITEM_ORDER = Comparator
            .comparing((ItemEntity item) ->
                    item.getCreatedAt() == null ? LocalDateTime.MIN : item.getCreatedAt())
            .reversed()
            .thenComparing(ItemEntity::getItemId);

    private final ItemPriceRepository priceRepository;
    private final ItemService itemService;
    private final UserService userService;
    private final UserRepository userRepository;
    private final ShopGroupRepository shopGroupRepository;

    public ItemPriceService(ItemPriceRepository priceRepository,
                            ItemService itemService,
                            UserService userService,
                            UserRepository userRepository,
                            ShopGroupRepository shopGroupRepository) {
        this.priceRepository = priceRepository;
        this.itemService = itemService;
        this.userService = userService;
        this.userRepository = userRepository;
        this.shopGroupRepository = shopGroupRepository;
    }

    // ---------- 玩家商店（§32.4 第一行） ----------

    /**
     * 玩家视角的商店：本组可买物品与各货币**最低价**。
     *
     * 只含启用物品 / 启用货币、无价不出现、同一 `(item, currency)` 取本组最低价。
     * 物品顺序见 {@link #ITEM_ORDER}；同一物品内按「单价升序、货币 id 升序」——便宜的在前，
     * 价相同再按 id 定序，两次请求顺序一致。
     */
    @Transactional(readOnly = true)
    public List<ItemPriceDtos.ShopItemView> catalogForPlayer(String playerUserId) {
        List<String> shopIds = activeShopIdsOfPlayer(playerUserId);
        if (shopIds.isEmpty()) {
            return List.of();
        }
        List<ItemPriceEntity> rows = priceRepository.findByShopIdIn(shopIds);
        if (rows.isEmpty()) {
            return List.of();
        }

        Set<String> itemIds = new LinkedHashSet<>();
        for (ItemPriceEntity row : rows) {
            itemIds.add(row.getItemId());
            itemIds.add(row.getCurrencyItemId());
        }
        Map<String, ItemEntity> items = itemService.itemsById(itemIds);

        Map<String, ItemEntity> visibleItems = new LinkedHashMap<>();
        Map<String, Map<String, Integer>> lowest = new LinkedHashMap<>();
        for (ItemPriceEntity row : rows) {
            ItemEntity item = items.get(row.getItemId());
            ItemEntity currency = items.get(row.getCurrencyItemId());
            // 只含启用物品 / 启用货币；货币物品还必须是 is_currency = 1（脏数据防御）
            if (!isEnabled(item) || !isEnabled(currency) || !isCurrency(currency)) {
                continue;
            }
            Integer price = row.getPrice();
            if (price == null) {
                continue;
            }
            visibleItems.putIfAbsent(item.getItemId(), item);
            lowest.computeIfAbsent(item.getItemId(), key -> new LinkedHashMap<>())
                    .merge(currency.getItemId(), price, Math::min);
        }

        return visibleItems.values().stream()
                .sorted(ITEM_ORDER)
                .map(item -> new ItemPriceDtos.ShopItemView(
                        item.getItemId(),
                        item.getItemName(),
                        item.getItemType(),
                        item.getVolume(),
                        item.getStackable(),
                        lowest.get(item.getItemId()).entrySet().stream()
                                .sorted(Comparator
                                        .comparing((Map.Entry<String, Integer> entry) -> entry.getValue())
                                        .thenComparing(Map.Entry::getKey))
                                .map(entry -> new ItemPriceDtos.CurrencyPriceView(
                                        entry.getKey(),
                                        items.get(entry.getKey()).getItemName(),
                                        entry.getValue()))
                                .toList()))
                .toList();
    }

    // ---------- 店家价格表（§32.4 第二 / 三行） ----------

    /** 某店家的全部价格行（店家只能看自己；管理员可看任意 SHOP）。 */
    @Transactional(readOnly = true)
    public List<ItemPriceDtos.PriceRowView> listForShop(String operatorId, boolean admin, String shopId) {
        requireManageableShop(operatorId, admin, shopId);
        List<ItemPriceEntity> rows =
                priceRepository.findByShopIdOrderByItemIdAscCurrencyItemIdAsc(shopId);
        if (rows.isEmpty()) {
            return List.of();
        }
        Set<String> itemIds = new LinkedHashSet<>();
        for (ItemPriceEntity row : rows) {
            itemIds.add(row.getItemId());
            itemIds.add(row.getCurrencyItemId());
        }
        Map<String, ItemEntity> items = itemService.itemsById(itemIds);
        return rows.stream()
                .map(row -> ItemPriceDtos.PriceRowView.of(
                        row, items.get(row.getItemId()), items.get(row.getCurrencyItemId())))
                .toList();
    }

    /**
     * 设价 / 改价（upsert）：同一店家同一 `(物品, 货币)` 只有一行，存在则原地改价。
     *
     * 判序见类注释。改价**不写操作日志**（本批只对交易留痕，价格表无历史版本口径）。
     */
    @Transactional
    public ItemPriceDtos.PriceRowView upsert(String operatorId,
                                             boolean admin,
                                             String shopId,
                                             String itemId,
                                             String currencyItemId,
                                             Integer price) {
        requireManageableShop(operatorId, admin, shopId);

        if (price == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "price 必填");
        }
        if (price < MIN_PRICE || price > MAX_PRICE) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "price 必须在 " + MIN_PRICE + "~" + MAX_PRICE + " 之间，当前 " + price);
        }

        ItemEntity item = itemService.requireEnabled(itemId);
        ItemEntity currency = itemService.requireEnabled(currencyItemId);
        if (!isCurrency(currency)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "currencyItemId 必须是货币物品（is_currency = 1）");
        }

        LocalDateTime now = LocalDateTime.now();
        ItemPriceEntity row = priceRepository
                .findByShopIdAndItemIdAndCurrencyItemId(shopId, itemId, currencyItemId)
                .orElse(null);
        if (row == null) {
            row = ItemPriceEntity.create(UserService.newId(), now);
            row.setShopId(shopId);
            row.setItemId(itemId);
            row.setCurrencyItemId(currencyItemId);
        }
        row.setPrice(price);
        row.setUpdatedAt(now);
        row = priceRepository.save(row);
        return ItemPriceDtos.PriceRowView.of(row, item, currency);
    }

    // ---------- 给交易模块（TradeService）的冻结入口 ----------

    /**
     * 玩家视角的本组最低单价（**冻结签名**，backend-b 的购买 / 出售按它算成交价 / 回收价）。
     *
     * 口径（§32.5「价格查找」）：玩家所在组内、**状态正常**的店家、**组启用**的店家，
     * 对同一 `(item, currency)` 的最小 `price`；**没有这个价 → `Optional.empty()`**。
     *
     * **不过滤物品 / 货币的启用状态**（见类注释）：那是买卖判序的后续步骤的事。
     * 玩家没有组 / 组已停用 / 本组一家店都没有 → `empty`。
     */
    @Transactional(readOnly = true)
    public Optional<Integer> lowestPriceForPlayer(String playerUserId,
                                                  String itemId,
                                                  String currencyItemId) {
        if (itemId == null || currencyItemId == null) {
            return Optional.empty();
        }
        List<String> shopIds = activeShopIdsOfPlayer(playerUserId);
        if (shopIds.isEmpty()) {
            return Optional.empty();
        }
        return priceRepository.findByShopIdInAndItemIdAndCurrencyItemId(
                        shopIds, itemId, currencyItemId).stream()
                .map(ItemPriceEntity::getPrice)
                .filter(Objects::nonNull)
                .min(Integer::compareTo);
    }

    // ---------- 权限与组闸 ----------

    /**
     * 「这个店家的价格能不能被当前调用方看 / 改」的**唯一判定**（§32.3）。
     *
     * 判序：目标不存在 → `40400`；目标不是 `SHOP` → `40000`（管理员 / 玩家账号没有价格表）；
     * 店家改 / 看**别人**的 → `40302`（不可见即无权限，不暴露"这家店存不存在价格"）；
     * 管理员不受这条限制。
     *
     * 抽成 public 方法是为了让读列表与 upsert 用同一个答案；交易模块不需要它
     * （交易只看玩家本组最低价，不看某家店的表）。
     */
    @Transactional(readOnly = true)
    public UserEntity requireManageableShop(String operatorId, boolean admin, String shopId) {
        UserEntity target = userService.requireById(shopId);
        if (!Roles.SHOP.equals(target.getUserType())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "目标账号必须是店家");
        }
        if (!admin && !target.getUserId().equals(operatorId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能维护自己的价格");
        }
        return target;
    }

    // ---------- 内部：本组店家 ----------

    /**
     * 玩家所在组里「状态正常」的店家 id 列表（价格查找的第一层过滤）。
     *
     * 玩家没有组（历史 / 测试数据）或组已停用 → 空列表：这两种情况下「本组最低价」没有定义，
     * 浏览给空、购买按「未定价」处理（`40000`），不报组停用——交易契约里没有这条错误。
     *
     * 店家用 `findByUserTypeInOrderByCreatedAtDesc(SHOP)` 一次取出再内存过滤：账号规模小，
     * `group_id` 上没有组合索引，这样比"逐店铺 join"直白（与 `UserService` 的目录过滤同一条理由）。
     */
    private List<String> activeShopIdsOfPlayer(String playerUserId) {
        UserEntity player = userService.requireById(playerUserId);
        String groupId = player.getGroupId();
        if (groupId == null || !groupEnabled(groupId)) {
            return List.of();
        }
        return userRepository.findByUserTypeInOrderByCreatedAtDesc(List.of(Roles.SHOP)).stream()
                .filter(shop -> UserStatuses.ACTIVE.equals(shop.getStatus()))
                .filter(shop -> groupId.equals(shop.getGroupId()))
                .map(UserEntity::getUserId)
                .toList();
    }

    private boolean groupEnabled(String groupId) {
        return shopGroupRepository.findById(groupId)
                .map(group -> ShopGroupStatuses.ENABLED.equals(group.getStatus()))
                .orElse(false);
    }

    private static boolean isEnabled(ItemEntity item) {
        return item != null && ItemStatuses.ENABLED.equals(item.getStatus());
    }

    private static boolean isCurrency(ItemEntity item) {
        return item != null && item.getIsCurrency() != null && item.getIsCurrency() == 1;
    }
}
