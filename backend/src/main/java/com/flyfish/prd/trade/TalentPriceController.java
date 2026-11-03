package com.flyfish.prd.trade;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 天赋定价接口（接口契约 §68.6 后 4 行）。前缀挂在**既有的** `/api/talents` 下：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/talents/{talentId}/prices` | `SHOP_OR_ADMIN`（该天赋的全部价格行，含停用） |
 * | PUT | `/api/talents/{talentId}/prices/{currencyItemId}` | `SHOP_OR_ADMIN`（upsert `{price}`） |
 * | POST | `/api/talents/{talentId}/prices/{currencyItemId}/enable` | `SHOP_OR_ADMIN`（上架，幂等） |
 * | POST | `/api/talents/{talentId}/prices/{currencyItemId}/disable` | `SHOP_OR_ADMIN`（下架，幂等） |
 *
 * 与 {@link SkillPriceController} 刻意各写一份（理由见 {@link SkillPriceService} 类注释）。
 * 两条权限轴（角色 `SHOP_OR_ADMIN` + 归属「定价权 = 定义写权」）分开的口径同技能版，这里不重复。
 */
@RestController
@RequestMapping("/api/talents")
public class TalentPriceController {

    private final TalentPriceService talentPriceService;

    public TalentPriceController(TalentPriceService talentPriceService) {
        this.talentPriceService = talentPriceService;
    }

    /** 该天赋的全部价格行（含停用），`updated_at` 倒序。 */
    @GetMapping("/{talentId}/prices")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<AbilityPriceDtos.TalentPriceView>> list(@PathVariable String talentId) {
        return ApiResponse.ok(talentPriceService.listForTalent(
                talentId, CurrentUser.id(), isAdmin()));
    }

    /** 设价 / 改价（upsert）：`{price}` 1..999999；响应 = 该价格行。 */
    @PutMapping("/{talentId}/prices/{currencyItemId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AbilityPriceDtos.TalentPriceView> upsert(
            @PathVariable String talentId,
            @PathVariable String currencyItemId,
            @RequestBody(required = false) AbilityPriceDtos.SavePriceRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请求体必填");
        }
        return ApiResponse.ok(talentPriceService.upsert(
                talentId, currencyItemId, request.price(), CurrentUser.id(), isAdmin()));
    }

    /** 上架（幂等）；价格行不存在 → `40431`。 */
    @PostMapping("/{talentId}/prices/{currencyItemId}/enable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AbilityPriceDtos.TalentPriceView> enable(
            @PathVariable String talentId,
            @PathVariable String currencyItemId) {
        return ApiResponse.ok(talentPriceService.enable(
                talentId, currencyItemId, CurrentUser.id(), isAdmin()));
    }

    /** 下架（幂等，行保留）；价格行不存在 → `40431`。 */
    @PostMapping("/{talentId}/prices/{currencyItemId}/disable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AbilityPriceDtos.TalentPriceView> disable(
            @PathVariable String talentId,
            @PathVariable String currencyItemId) {
        return ApiResponse.ok(talentPriceService.disable(
                talentId, currencyItemId, CurrentUser.id(), isAdmin()));
    }

    /** 当前调用方是不是管理员（管理员可给任意定义定价，§68.6）。 */
    private static boolean isAdmin() {
        return Roles.ADMIN.equals(CurrentUser.type());
    }
}
