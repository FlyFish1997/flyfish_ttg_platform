package com.flyfish.prd.trade;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 交易模块的传输对象（契约 §32.4 / §32.5，批次 25 D41）。
 *
 * 与项目其它模块一致的纪律：
 *
 * 1. **入参不挂 Bean Validation**：字段错误统一报 `40000`，而「哪一条先判」是 §32.5 的**顺序**要求，
 *    交给框架会把判序从契约手里拿走（同 `ItemDtos` / `WarehouseDtos` 的理由）；
 * 2. **出参形状按契约原文**：`TradeView` 的 8 个字段与 §32.4「交易响应形状」逐字一致；
 *    `direction` 取字典 `TRADE_DIRECTION`，且**相对发起人**（IN / OUT）。
 *
 * `quantity` 一律用 `Integer`（请求）与 `Integer`（响应），与表里的 `int` 对齐；
 * 这里没有「服务端推导」的字段——金额 / 回收价都在服务层算完才落明细。
 */
public final class TradeDtos {

    private TradeDtos() {
    }

    // ---------- 请求体 ----------

    /** 购买 / 出售 `{itemId, quantity, currencyItemId}`（§32.4 第 4 / 5 行）。 */
    public record BuySellRequest(String itemId, Integer quantity, String currencyItemId) {
    }

    /** P2P 明细的一行：`{itemId, quantity}`。 */
    public record TradeItemInput(String itemId, Integer quantity) {
    }

    /**
     * 发起 P2P：`{counterpartyUserId, give[], receive[]}`。
     *
     * `give` = 我给对方的东西（相对发起人方向 `OUT`）；`receive` = 我向对方要的东西（`IN`）。
     * **两侧可一侧为空（纯赠予）**；两侧都空 → `40000`（§32.5「纯赠予」条）。
     */
    public record CreateTradeRequest(String counterpartyUserId,
                                     List<TradeItemInput> give,
                                     List<TradeItemInput> receive) {
    }

    // ---------- 响应 ----------

    /**
     * 一行交易明细：`{direction, itemId, itemName, quantity}`。
     *
     * `direction` 字典值（IN / OUT）**相对发起人**；`itemName` 从 `T_ITEM` 摊进来，前端一次请求就能渲染。
     */
    public record TradeDetailView(
            String direction,
            String itemId,
            String itemName,
            Integer quantity) {
    }

    /**
     * 交易视图（购买 / 出售 / 发起 / 确认 / 拒绝**同一套**，契约 §32.4 原文 8 个字段）：
     * `{tradeId, tradeType, status, initiatorUserId, counterpartyUserId, createdAt, updatedAt, details[]}`。
     *
     * `counterpartyUserId` 为 `null` = 系统方（购买 / 出售）。
     */
    public record TradeView(
            String tradeId,
            String tradeType,
            String status,
            String initiatorUserId,
            String counterpartyUserId,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            List<TradeDetailView> details) {
    }

    /**
     * 待确认请求列表的一项（`GET /api/trade/requests`，§32.4 第 7 行）：
     * 在 {@link TradeView} 的字段之外**加双方昵称**（契约要求「含对方昵称 / userId 与明细」）。
     *
     * 为什么两个昵称都给：`incoming` 时「对方」是 initiator，`outgoing` 时是 counterparty；
     * 前端按 direction 取一个即可，服务端不替它猜方向。
     */
    public record TradeRequestView(
            String tradeId,
            String tradeType,
            String status,
            String initiatorUserId,
            String initiatorNickname,
            String counterpartyUserId,
            String counterpartyNickname,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            List<TradeDetailView> details) {
    }
}
