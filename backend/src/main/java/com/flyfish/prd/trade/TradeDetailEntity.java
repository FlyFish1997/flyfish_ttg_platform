package com.flyfish.prd.trade;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 交易明细。对应 {@code T_TRADE_DETAIL}（批次 25 / D41，契约 §32.2）——一行 = 「这次交易里某物品的一进或一出」。
 *
 * `direction` 取字典 {@code TRADE_DIRECTION}（IN / OUT）且**相对发起人**：
 * - 购买：`OUT` 货币 / `IN` 物品（发起人付出货币、收到物品）；
 * - 出售：`OUT` 物品 / `IN` 货币；
 * - P2P：`give` → `OUT`（发起人给出）、`receive` → `IN`（发起人收到）。
 *
 * `item_id` **可以是货币物品**（§32.5 末条：P2P 可换货币）。`reserve_1/2/3` 刻意不映射。
 */
@Entity
@Table(name = "T_TRADE_DETAIL")
public class TradeDetailEntity {

    @Id
    @Column(name = "TRADE_DETAIL_ID", length = 32, nullable = false)
    private String tradeDetailId;

    /** 存 `T_TRADE.trade_id`。 */
    @Column(name = "TRADE_ID", length = 32)
    private String tradeId;

    /** 取字典 {@code TRADE_DIRECTION}（IN / OUT），**相对发起人**。 */
    @Column(name = "DIRECTION", length = 64)
    private String direction;

    /** 存 `T_ITEM.item_id`（可以是货币物品）。 */
    @Column(name = "ITEM_ID", length = 32)
    private String itemId;

    /** 数量（正整数）。 */
    @Column(name = "QUANTITY")
    private Integer quantity;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected TradeDetailEntity() {
        // JPA 需要
    }

    static TradeDetailEntity create(String tradeDetailId, String tradeId, String direction,
                                    String itemId, int quantity, LocalDateTime now) {
        TradeDetailEntity detail = new TradeDetailEntity();
        detail.tradeDetailId = tradeDetailId;
        detail.tradeId = tradeId;
        detail.direction = direction;
        detail.itemId = itemId;
        detail.quantity = quantity;
        detail.createdAt = now;
        detail.updatedAt = now;
        return detail;
    }

    public String getTradeDetailId() {
        return tradeDetailId;
    }

    public String getTradeId() {
        return tradeId;
    }

    public String getDirection() {
        return direction;
    }

    public String getItemId() {
        return itemId;
    }

    public Integer getQuantity() {
        return quantity;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }
}
