package com.flyfish.prd.talent;

import com.flyfish.prd.ability.AbilityGrantService;
import com.flyfish.prd.ability.AbilityShopDtos;
import com.flyfish.prd.ability.AbilityTypes;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 天赋定义接口（契约 §36.3 / §100.2）。7 个端点：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/talents` | 登录（默认只出启用项；**按组过滤**，店家 / 管理员可传 `status=DISABLED`） |
 * | GET | `/api/talents/{talentId}` | 登录（**按组过滤**；范围外与不存在一样都是 `40422`） |
 * | POST | `/api/talents` | `SHOP_OR_ADMIN`（创建者 = 调用者） |
 * | PUT | `/api/talents/{talentId}` | `SHOP_OR_ADMIN`（管理员全部；店家只能改自己创建的） |
 * | POST | `/api/talents/{talentId}/enable` `/disable` | 同上 |
 * | POST | `/api/talents/{talentId}/grant` | `SHOP_OR_ADMIN`（发放凭据给玩家，§100） |
 *
 * 写权限是**角色 + 归属**两层（接口契约 §68.3 / 业务规则契约 §26 R1）：角色由本类的方法注解判
 * （`Roles.SHOP_OR_ADMIN`，玩家 `40300`），归属由 {@link TalentService#update} /
 * {@link TalentService#enable} / {@link TalentService#disable} 判（店家改别人的 → `40302`）。
 * 读侧的按组可见范围在 {@link TalentService#list} / {@link TalentService#detail}。
 *
 * 读侧只要登录：建卡 / 角色面板要拿天赋下拉，而 `GET` 不含写能力。
 * 详情**不按状态过滤**（停用天赋可能已被旧卡引用，前端要能显示它是谁），但**按组过滤**。
 *
 * 角色判定用注解里的常量（与 {@code ItemController} 一致）：{@code Roles.ADMIN} 是裸字符串
 * {@code "ADMIN"}，直接写进注解不是 SpEL，会启动即报错。
 *
 * 效果的读写都在 {@link TalentService}：`effects` 落 {@code T_ATTR_VALUE}
 * （{@code owner_type = TALENT}），本批只存不算（§36.6 效力边界 ③）。
 */
@RestController
@RequestMapping("/api/talents")
public class TalentController {

    private final TalentService talentService;
    /** 发放给玩家的写入口（§100.2）：判序全在服务层，控制器只做角色闸与空请求体。 */
    private final AbilityGrantService abilityGrantService;

    public TalentController(TalentService talentService,
                            AbilityGrantService abilityGrantService) {
        this.talentService = talentService;
        this.abilityGrantService = abilityGrantService;
    }

    /** 列表。`status` 缺省看启用项；`DISABLED` 是店家 / 管理员的能力（玩家 → `40300`）。 */
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<List<TalentDtos.TalentView>> list(
            @RequestParam(required = false) String status) {
        return ApiResponse.ok(talentService.list(status, CurrentUser.id(), isAdmin()));
    }

    /** 详情：任意状态；**范围外与不存在一样都是 `40422`**（接口契约 §68.4）。响应带 `effects`。 */
    @GetMapping("/{talentId}")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<TalentDtos.TalentView> get(@PathVariable String talentId) {
        return ApiResponse.ok(talentService.detail(talentId, CurrentUser.id(), isAdmin()));
    }

    /** 新建：`creator_id` 取令牌里的调用者，**请求体里没有这一项**。 */
    @PostMapping
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<TalentDtos.TalentView> create(
            @RequestBody TalentDtos.SaveTalentRequest request) {
        return ApiResponse.ok(talentService.create(CurrentUser.id(), request));
    }

    /** 改名称 / 描述 / 类型 / 等级 / 效果说明 / 效果（整体替换）；管理员放行，店家只能改自己创建的。 */
    @PutMapping("/{talentId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<TalentDtos.TalentView> update(
            @PathVariable String talentId,
            @RequestBody TalentDtos.SaveTalentRequest request) {
        return ApiResponse.ok(talentService.update(
                talentId, CurrentUser.id(), isAdmin(), request));
    }

    /** 启用：归属判定同 PUT。 */
    @PostMapping("/{talentId}/enable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<TalentDtos.TalentView> enable(@PathVariable String talentId) {
        return ApiResponse.ok(talentService.enable(talentId, CurrentUser.id(), isAdmin()));
    }

    /** 停用：归属判定同 PUT。 */
    @PostMapping("/{talentId}/disable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<TalentDtos.TalentView> disable(@PathVariable String talentId) {
        return ApiResponse.ok(talentService.disable(talentId, CurrentUser.id(), isAdmin()));
    }

    /**
     * 发放给玩家（接口契约 §100.2 / §100.3、业务规则 §52）：请求 `{playerIds}`，回执
     * `GrantToPlayersView`。判序（可见 → 启用 → 形状 → 目标 → 组 → 组闸 → 重复跳过 → 建凭据）
     * 全在 {@link AbilityGrantService#grantToPlayers}，控制器只做角色闸与空请求体（`40000`）。
     */
    @PostMapping("/{talentId}/grant")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AbilityShopDtos.GrantToPlayersView> grant(
            @PathVariable String talentId,
            @RequestBody(required = false) AbilityShopDtos.GrantToPlayersRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请求体必填");
        }
        return ApiResponse.ok(abilityGrantService.grantToPlayers(
                CurrentUser.id(), isAdmin(), AbilityTypes.TALENT, talentId,
                request.playerIds()));
    }

    /** 是否管理员：只有它决定「归属判定的管理员放行」与「列表不过滤」这两支。 */
    private static boolean isAdmin() {
        return Roles.ADMIN.equals(CurrentUser.type());
    }
}
