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
 * 技能定价接口（接口契约 §68.6 前 4 行）。前缀挂在**既有的** `/api/skills` 下：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/skills/{skillId}/prices` | `SHOP_OR_ADMIN`（该技能的全部价格行，含停用） |
 * | PUT | `/api/skills/{skillId}/prices/{currencyItemId}` | `SHOP_OR_ADMIN`（upsert `{price}`，置 ENABLED） |
 * | POST | `/api/skills/{skillId}/prices/{currencyItemId}/enable` | `SHOP_OR_ADMIN`（上架，幂等） |
 * | POST | `/api/skills/{skillId}/prices/{currencyItemId}/disable` | `SHOP_OR_ADMIN`（下架，幂等） |
 *
 * ## 为什么是**新类**而不是加进 {@code SkillController}
 *
 * Spring 允许多个 `@RestController` 挂同一前缀，子路径不冲突即可。定价是**交易模块**的事
 * （读 `T_ITEM` 判货币、写价格表、给商城供数），把它塞进定义模块的控制器会让「定义维护」与
 * 「商业定价」两条口径长在同一个类里；分成两个类，两边各自的判序注释就不会互相干扰。
 *
 * ## 两条权限轴分开
 *
 * - **角色**：{@link Roles#SHOP_OR_ADMIN}——角色注解只能表达「是不是店家」，表达不了
 *   「是不是这个技能的创建者」；
 * - **归属**：定价权 = 定义写权（业务规则 §26 R6），判在 {@link SkillPriceService}，
 *   店家动别人的定义 → `40302`，管理员不限定。
 *
 * 当前调用方身份一律从令牌取（{@link CurrentUser#id()}），路径里没有店家段——
 * 也就没有「替别人定价」的口子。
 */
@RestController
@RequestMapping("/api/skills")
public class SkillPriceController {

    private final SkillPriceService skillPriceService;

    public SkillPriceController(SkillPriceService skillPriceService) {
        this.skillPriceService = skillPriceService;
    }

    /** 该技能的全部价格行（含停用），`updated_at` 倒序。 */
    @GetMapping("/{skillId}/prices")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<AbilityPriceDtos.SkillPriceView>> list(@PathVariable String skillId) {
        return ApiResponse.ok(skillPriceService.listForSkill(
                skillId, CurrentUser.id(), isAdmin()));
    }

    /** 设价 / 改价（upsert）：`{price}` 1..999999；响应 = 该价格行。 */
    @PutMapping("/{skillId}/prices/{currencyItemId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AbilityPriceDtos.SkillPriceView> upsert(
            @PathVariable String skillId,
            @PathVariable String currencyItemId,
            @RequestBody(required = false) AbilityPriceDtos.SavePriceRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请求体必填");
        }
        return ApiResponse.ok(skillPriceService.upsert(
                skillId, currencyItemId, request.price(), CurrentUser.id(), isAdmin()));
    }

    /** 上架（幂等）；价格行不存在 → `40431`。 */
    @PostMapping("/{skillId}/prices/{currencyItemId}/enable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AbilityPriceDtos.SkillPriceView> enable(
            @PathVariable String skillId,
            @PathVariable String currencyItemId) {
        return ApiResponse.ok(skillPriceService.enable(
                skillId, currencyItemId, CurrentUser.id(), isAdmin()));
    }

    /** 下架（幂等，行保留）；价格行不存在 → `40431`。 */
    @PostMapping("/{skillId}/prices/{currencyItemId}/disable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AbilityPriceDtos.SkillPriceView> disable(
            @PathVariable String skillId,
            @PathVariable String currencyItemId) {
        return ApiResponse.ok(skillPriceService.disable(
                skillId, currencyItemId, CurrentUser.id(), isAdmin()));
    }

    /** 当前调用方是不是管理员（管理员可给任意定义定价，§68.6）。 */
    private static boolean isAdmin() {
        return Roles.ADMIN.equals(CurrentUser.type());
    }
}
