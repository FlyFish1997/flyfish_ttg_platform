package com.flyfish.prd.trade;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 价格表接口（批次 25 / D41，契约 §32.4 的前 3 行）。前缀 **`/api/shop`**：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/shop/prices` | **PLAYER**（本组可买物品与各货币最低价） |
 * | GET | `/api/shop/{shopId}/prices` | 店家（自己）/ 管理员（`Roles.SHOP_OR_ADMIN` + 服务层归属闸） |
 * | PUT | `/api/shop/{shopId}/prices/{itemId}/{currencyItemId}` | 同上（upsert 设价 / 改价） |
 *
 * 两条权限轴分开：
 * - 玩家浏览用**方法级角色**（`hasRole('PLAYER')`）——路径里没有玩家 id，视角由令牌决定，
 *   不存在"传别人的 id 看别人的商店"的口子。
 * - 店家 / 管理员用 {@link Roles#SHOP_OR_ADMIN}（管理员是特殊的店家），**归属闸在服务层**：
 *   角色能表达"是不是店家"，表达不了"是不是这家店"（§32.3），所以
 *   {@link ItemPriceService#requireManageableShop} 是那道闸的唯一落点。
 *
 * 交易接口（`/api/trade/**`）不在这里，在 backend-b 的 `TradeController`。
 */
@RestController
@RequestMapping("/api/shop")
public class ShopPriceController {

    private final ItemPriceService itemPriceService;

    public ShopPriceController(ItemPriceService itemPriceService) {
        this.itemPriceService = itemPriceService;
    }

    /** 玩家商店：本组可买物品与各货币最低价（只含启用物品 / 启用货币，无价不出现）。 */
    @GetMapping("/prices")
    @PreAuthorize("hasRole('PLAYER')")
    public ApiResponse<List<ItemPriceDtos.ShopItemView>> catalog() {
        return ApiResponse.ok(itemPriceService.catalogForPlayer(CurrentUser.id()));
    }

    /** 店家自己的价格行（管理员可看任意 SHOP 账号的）。 */
    @GetMapping("/{shopId}/prices")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<ItemPriceDtos.PriceRowView>> list(@PathVariable String shopId) {
        return ApiResponse.ok(itemPriceService.listForShop(
                CurrentUser.id(), isAdmin(), shopId));
    }

    /** 设价 / 改价（upsert）：`{price}` 1..999999；响应 = 该价格行。 */
    @PutMapping("/{shopId}/prices/{itemId}/{currencyItemId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ItemPriceDtos.PriceRowView> upsert(
            @PathVariable String shopId,
            @PathVariable String itemId,
            @PathVariable String currencyItemId,
            @RequestBody(required = false) ItemPriceDtos.SavePriceRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请求体必填");
        }
        return ApiResponse.ok(itemPriceService.upsert(
                CurrentUser.id(), isAdmin(), shopId, itemId, currencyItemId, request.price()));
    }

    /** 当前调用方是不是管理员（管理员可代任意店家维护价格，§32.3）。 */
    private static boolean isAdmin() {
        return Roles.ADMIN.equals(CurrentUser.type());
    }
}
