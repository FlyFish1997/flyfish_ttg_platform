package com.flyfish.prd.trade;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 交易主记录。对应 {@code T_TRADE}（批次 25 / D41，契约 §32.2）——
 * 购买 / 出售 / 玩家间交易**共用**一条主记录 + 多行明细（{@link TradeDetailEntity}）。
 *
 * 三个维度分开，别混：
 * - **类型** {@link #tradeType}：`BUY` / `SELL` / `P2P`（字典 `TRADE_TYPE`）；
 * - **状态** {@link #status}：`PENDING` / `COMPLETED` / `REJECTED`（字典 `TRADE_STATUS`）；
 *   购买 / 出售**直接 COMPLETED**，只有 P2P 先 PENDING；
 * - **双方**：`initiator` = 发起人；`counterparty` **可空**——购买 / 出售为空 = 系统方。
 *
 * 「只增不改」（§32.1 不做退款 / 撤销）：本表除 P2P 的 `status` / `updated_at` 之外没有可变字段；
 * 不做物理删除。`reserve_1/2/3` 刻意不映射（本批没有读写口径）。
 */
@Entity
@Table(name = "T_TRADE")
public class TradeEntity {

    @Id
    @Column(name = "TRADE_ID", length = 32, nullable = false)
    private String tradeId;

    /** 取字典 {@code TRADE_TYPE}：BUY / SELL / P2P。 */
    @Column(name = "TRADE_TYPE", length = 64)
    private String tradeType;

    /** 发起人（购买 / 出售 = 玩家；P2P = 发起方）。 */
    @Column(name = "INITIATOR_USER_ID", length = 32)
    private String initiatorUserId;

    /** 对方（P2P = 对方玩家；购买 / 出售为空 = 系统方）。 */
    @Column(name = "COUNTERPARTY_USER_ID", length = 32)
    private String counterpartyUserId;

    /** 取字典 {@code TRADE_STATUS}：PENDING / COMPLETED / REJECTED。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected TradeEntity() {
        // JPA 需要
    }

    /** 新建一条交易主记录（时间戳由调用方给，保证同一次事务里全链一致）。 */
    static TradeEntity create(String tradeId, String tradeType, String initiatorUserId,
                             String counterpartyUserId, String status, LocalDateTime now) {
        TradeEntity trade = new TradeEntity();
        trade.tradeId = tradeId;
        trade.tradeType = tradeType;
        trade.initiatorUserId = initiatorUserId;
        trade.counterpartyUserId = counterpartyUserId;
        trade.status = status;
        trade.createdAt = now;
        trade.updatedAt = now;
        return trade;
    }

    public String getTradeId() {
        return tradeId;
    }

    public String getTradeType() {
        return tradeType;
    }

    public String getInitiatorUserId() {
        return initiatorUserId;
    }

    public String getCounterpartyUserId() {
        return counterpartyUserId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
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
