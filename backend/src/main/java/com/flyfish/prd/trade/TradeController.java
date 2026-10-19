package com.flyfish.prd.trade;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 交易接口（契约 §32.4，批次 25 / D41）。**7 个端点**（前缀 `/api/trade` 与 `/api/trades`）：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | POST | `/api/trade/buy` | 玩家 |
 * | POST | `/api/trade/sell` | 玩家 |
 * | POST | `/api/trade/requests` | 玩家（发起 P2P） |
 * | GET | `/api/trade/requests?direction=incoming\|outgoing` | 玩家 |
 * | POST | `/api/trade/requests/{tradeId}/confirm` | 玩家（对方） |
 * | POST | `/api/trade/requests/{tradeId}/reject` | 玩家（对方） |
 * | GET | `/api/trades` | 玩家（本人参与的记录） |
 *
 * ## 权限只有一层：角色 `PLAYER`
 *
 * §32.3 明文「购买 / 出售 / 玩家间交易仅 PLAYER（非 PLAYER → 40300）」——这层用
 * `@PreAuthorize("hasRole('PLAYER')")` 表达。**归属类判定**（只有对方能确认 / 拒绝）表达不成角色注解，
 * 在服务层判（`40302`），与项目其它「角色注解 + 服务层归属」的分工一致。
 *
 * ## 为什么没有 `/api/trade/requests/{tradeId}` 详情端点
 *
 * 契约没有列它；发起 / 确认 / 拒绝的响应已经带完整 `TradeView`（含明细），记录列表也有明细，
 * 不再多开一个只读端点（「能力开得越少越好」）。
 */
@RestController
@RequestMapping("/api")
public class TradeController {

    private final TradeService tradeService;

    public TradeController(TradeService tradeService) {
        this.tradeService = tradeService;
    }

    /** 购买 `{itemId, quantity, currencyItemId}`：按本组最低价付款，物品入本人仓库。 */
    @PreAuthorize("hasRole('PLAYER')")
    @PostMapping("/trade/buy")
    public ApiResponse<TradeDtos.TradeView> buy(
            @RequestBody(required = false) TradeDtos.BuySellRequest request) {
        return ApiResponse.ok(tradeService.buy(CurrentUser.id(), request));
    }

    /** 出售 `{itemId, quantity, currencyItemId}`：回收价 = floor(本组最低价 / 2)。 */
    @PreAuthorize("hasRole('PLAYER')")
    @PostMapping("/trade/sell")
    public ApiResponse<TradeDtos.TradeView> sell(
            @RequestBody(required = false) TradeDtos.BuySellRequest request) {
        return ApiResponse.ok(tradeService.sell(CurrentUser.id(), request));
    }

    /** 发起 P2P `{counterpartyUserId, give[], receive[]}`：写待确认记录，不预扣物品。 */
    @PreAuthorize("hasRole('PLAYER')")
    @PostMapping("/trade/requests")
    public ApiResponse<TradeDtos.TradeView> createRequest(
            @RequestBody(required = false) TradeDtos.CreateTradeRequest request) {
        return ApiResponse.ok(tradeService.createRequest(CurrentUser.id(), request));
    }

    /** 待确认请求列表：`direction` 缺省 `incoming`；只出 `PENDING`。 */
    @PreAuthorize("hasRole('PLAYER')")
    @GetMapping("/trade/requests")
    public ApiResponse<List<TradeDtos.TradeRequestView>> listRequests(
            @RequestParam(name = "direction", required = false) String direction) {
        return ApiResponse.ok(tradeService.listRequests(CurrentUser.id(), direction));
    }

    /** 确认（只有对方）：硬校验双方数量与容量后双方各扣各加，状态 → `COMPLETED`。 */
    @PreAuthorize("hasRole('PLAYER')")
    @PostMapping("/trade/requests/{tradeId}/confirm")
    public ApiResponse<TradeDtos.TradeView> confirm(@PathVariable String tradeId) {
        return ApiResponse.ok(tradeService.confirm(CurrentUser.id(), tradeId));
    }

    /** 拒绝（只有对方）：`PENDING → REJECTED`；已拒绝幂等 200；已完成为 `40902`。 */
    @PreAuthorize("hasRole('PLAYER')")
    @PostMapping("/trade/requests/{tradeId}/reject")
    public ApiResponse<TradeDtos.TradeView> reject(@PathVariable String tradeId) {
        return ApiResponse.ok(tradeService.reject(CurrentUser.id(), tradeId));
    }

    /** 交易记录：本人参与（发起人或对方），创建时间倒序，最多 200 条，含明细。 */
    @PreAuthorize("hasRole('PLAYER')")
    @GetMapping("/trades")
    public ApiResponse<List<TradeDtos.TradeView>> listTrades() {
        return ApiResponse.ok(tradeService.listTrades(CurrentUser.id()));
    }
}
