package com.flyfish.prd.trade;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 物品价格。对应 {@code T_ITEM_PRICE}（批次 25 / D41，契约 §32.2）——一行 =
 * 「某店家把某件物品按某货币物品的单价」。
 *
 * 三条要读的口径：
 * - **带 `shop_id`**：同一 `(物品, 货币物品)` 可以被多个店家各定一个价（§15 第 1 条），
 *   买家按**本组最低价**成交（见 {@link ItemPriceService#lowestPriceForPlayer}）。
 * - **唯一约束 `uq_t_item_price_01 (shop_id, item_id, currency_item_id)`**：一个店家的同一对
 *   (物品, 货币) 只有一行；改价是 **upsert**（§32.4 的 PUT），不是新插一行。
 * - **没有历史版本**（§32.9 效力边界 ⑧）：改价即覆盖，`updated_at` 变、旧价不留痕。
 *
 * 真源是 {@code tools/schema/designs/t-item-price.json}，表由生成器产出，**不要反向改表**
 * （{@code ddl-auto: none}）。`reserve_1/2/3` 刻意不映射（本批没有读写口径）。
 */
@Entity
@Table(name = "T_ITEM_PRICE")
public class ItemPriceEntity {

    @Id
    @Column(name = "PRICE_ID", length = 32, nullable = false)
    private String priceId;

    /** 店家：存 `T_USER.user_id`，必须是 `user_type = SHOP` 的账号（应用层校验，数据库无外键）。 */
    @Column(name = "SHOP_ID", length = 32)
    private String shopId;

    /** 被定价的物品：存 `T_ITEM.item_id`。 */
    @Column(name = "ITEM_ID", length = 32)
    private String itemId;

    /** 计价用的货币物品：存 `T_ITEM.item_id`，且该物品 `is_currency = 1`（应用层校验第 47 条）。 */
    @Column(name = "CURRENCY_ITEM_ID", length = 32)
    private String currencyItemId;

    /** 单价：正整数（1..999999），单位 = 该货币物品的数量（§32.3）。 */
    @Column(name = "PRICE")
    private Integer price;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected ItemPriceEntity() {
        // JPA 需要
    }

    /** 新建一行价格（改价不新建行，见 {@link ItemPriceService} 的 upsert）。 */
    static ItemPriceEntity create(String priceId, LocalDateTime now) {
        ItemPriceEntity row = new ItemPriceEntity();
        row.priceId = priceId;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public String getPriceId() {
        return priceId;
    }

    public String getShopId() {
        return shopId;
    }

    public void setShopId(String shopId) {
        this.shopId = shopId;
    }

    public String getItemId() {
        return itemId;
    }

    public void setItemId(String itemId) {
        this.itemId = itemId;
    }

    public String getCurrencyItemId() {
        return currencyItemId;
    }

    public void setCurrencyItemId(String currencyItemId) {
        this.currencyItemId = currencyItemId;
    }

    public Integer getPrice() {
        return price;
    }

    public void setPrice(Integer price) {
        this.price = price;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
