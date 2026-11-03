package com.flyfish.prd.ability;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.CurrentUser;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 技能天赋商城（玩家侧，接口契约 §68.7 前两行 / 业务规则 §26 R6）。
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/ability-shop/prices` | `hasRole('PLAYER')`（本组可买的技能与天赋 + 各货币最低价） |
 * | POST | `/api/ability-shop/buy` | `hasRole('PLAYER')`（购买 → 扣仓库货币 → 写交易 → 建待授予行） |
 *
 * ## 权限轴只有一条：就"是不是玩家"
 *
 * 路径里**没有玩家 id**，视角由令牌决定（{@link CurrentUser#id()}）——也就不存在
 * "传别人的 id 看别人的商店 / 花别人的钱"的口子（与 `ShopPriceController` / `WarehouseController`
 * 的玩家端点同一条做法）。
 *
 * 店家 / 管理员调这里 → `40300`：管理员建的定义是对全平台开放的官方内容，但**它不因此变成
 * 免费**——管理员要给自己的卡加能力走角色卡能力端点（那是官方内容，本来就有权限）。
 * 让他走商城只会得到"买了还要授予"的两步，没有意义。
 *
 * ## 购买返回 7 项
 *
 * `{tradeId, grantId, abilityType, abilityId, currencyItemId, paidAmount, amount}`：
 * 前端拿 `grantId` 立刻就能在「我的待授予」里高亮这一条，不用为了取 id 再拉一次清单。
 */
@RestController
@RequestMapping("/api/ability-shop")
public class AbilityShopController {

    private final AbilityShopService abilityShopService;

    public AbilityShopController(AbilityShopService abilityShopService) {
        this.abilityShopService = abilityShopService;
    }

    /** 商城列表：本组可买 + 各货币最低价；无价不出现，组停用 / 无组 → 空数组（不是报错）。 */
    @GetMapping("/prices")
    @PreAuthorize("hasRole('PLAYER')")
    public ApiResponse<List<AbilityShopDtos.ShopItemView>> catalog() {
        return ApiResponse.ok(abilityShopService.catalog(CurrentUser.id()));
    }

    /** 购买 `{abilityType, abilityId, currencyItemId}`：数量恒 1（§68.11 不做批量）。 */
    @PostMapping("/buy")
    @PreAuthorize("hasRole('PLAYER')")
    public ApiResponse<AbilityShopDtos.BuyAbilityResponse> buy(
            @RequestBody(required = false) AbilityShopDtos.BuyAbilityRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请求体必填");
        }
        return ApiResponse.ok(abilityShopService.buy(CurrentUser.id(), request));
    }
}
