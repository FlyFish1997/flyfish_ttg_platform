package com.flyfish.prd.trade;

import com.flyfish.prd.item.ItemEntity;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 价格表接口的传输对象（批次 25 / D41，契约 §32.4 的前 3 行）。
 *
 * 两条与其它模块一致的纪律：
 *
 * 1. **入参不做 Bean Validation**：字段错误统一报 `40000`，而「哪一条先判」是契约 §32.3 的
 *    顺序要求（权限 → `price` 范围 → 物品 → 货币），交给注解会把顺序交给框架
 *    （与 `ItemDtos` / `WarehouseDtos` 同一条理由）。
 * 2. **出参字段顺序按契约原文**；`unitPrice` 用 `Integer`，与 `T_ITEM_PRICE.price` 的 `int` 对齐。
 */
public final class ItemPriceDtos {

    private ItemPriceDtos() {
    }

    /** 设价 / 改价 `{price}`：整数 `1..999999`（§32.3）。 */
    public record SavePriceRequest(Integer price) {
    }

    /**
     * 店家自己的一条价格行（`GET /api/shop/{shopId}/prices` 与 PUT 的响应）。
     *
     * 物品名 / 货币名摊进来，前端价格表页一次请求就能渲染（与 `ItemView` 摊展示字段同一条做法）。
     */
    public record PriceRowView(
            String priceId,
            String itemId,
            String itemName,
            String currencyItemId,
            String currencyName,
            Integer price,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        static PriceRowView of(ItemPriceEntity row, ItemEntity item, ItemEntity currency) {
            return new PriceRowView(
                    row.getPriceId(),
                    row.getItemId(),
                    item == null ? null : item.getItemName(),
                    row.getCurrencyItemId(),
                    currency == null ? null : currency.getItemName(),
                    row.getPrice(),
                    row.getCreatedAt(),
                    row.getUpdatedAt());
        }
    }

    /** 玩家商店里「某货币的价格」一项。 */
    public record CurrencyPriceView(
            String currencyItemId,
            String currencyName,
            Integer unitPrice) {
    }

    /**
     * 玩家商店条目（`GET /api/shop/prices`）：一件**启用**物品 + 它在**本组**的各货币最低价。
     *
     * 契约 §32.4 第一行：只含启用物品 / 启用货币；**无价不出现**（所以每项的 `prices` 至少一条）。
     * 同一 `(item, currency)` 跨多个店家只出**最低单价**——买家视角就是这个数。
     */
    public record ShopItemView(
            String itemId,
            String itemName,
            String itemType,
            Integer volume,
            Integer stackable,
            List<CurrencyPriceView> prices) {
    }
}
