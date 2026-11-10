package com.flyfish.prd.oauth;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 用户自助的 OAuth 授权管理（批次 90 / D112，批次 92 / D114 收紧角色，契约 §87）。
 *
 * ## 权限：{@code SHOP_OR_ADMIN}（批次 92 修正，原来是「登录即可」）
 *
 * **玩家没有 OAuth 授权这回事**，所以三个端点一律 {@code Roles.SHOP_OR_ADMIN}：
 * MCP 的每个工具第一行都是 {@code assertShopRole()}（{@code McpTools} / {@code McpCreateTools}），
 * 玩家拿到的令牌调不出任何工具。给玩家一个「我的授权」页只会让他以为能授权、授权完却什么都做不了
 * （用户 2026-11-10 实机截图发现玩家顶栏有「我的授权」入口，D114 修正）。
 * 管理员算店家（跨表决策 24），所以用 {@code SHOP_OR_ADMIN} 而不是 {@code hasRole('SHOP')}。
 *
 * ## 越权：身份只取令牌，路径里没有 userId
 *
 * 三个端点操作的都是「**我自己**」的授权：身份一律取 {@link CurrentUser#id()}，
 * 路径 / 请求体里**没有** "userId" 这种字段（也没有请求体）。所以不存在「越权操作别人的授权」
 * 的表达方式——单条解除再叠加一层归属校验（{@code 40302}，见
 * {@link OAuthAuthorizationService#revokeMyAuthorization}）作为第二道闸。
 *
 * `/api/**` 在 {@code SecurityConfig#apiFilterChain} 里是 {@code authenticated}，
 * 角色这一层用 {@code @PreAuthorize}（与全项目其它控制器同一写法），不改 SecurityConfig。
 */
@RestController
@RequestMapping("/api/oauth")
// 类级注解：三个端点同一口径，别在方法上重复写（重复写会给出「这里可以放开一条」的错觉）
@PreAuthorize(Roles.SHOP_OR_ADMIN)
public class OAuthMyController {

    private final OAuthAuthorizationService authorizationService;

    public OAuthMyController(OAuthAuthorizationService authorizationService) {
        this.authorizationService = authorizationService;
    }

    /**
     * 我授过权的客户端列表（**含已解除的行**，前端让已解除的行置灰）。
     *
     * 返回的 `activeTokenCount` 与 `/mcp` 侧鉴权用同一个判据
     * （{@link OAuthAuthorizationService#isAccessTokenUsable}）。
     */
    @GetMapping("/my-authorizations")
    public ApiResponse<List<OAuthDtos.MyAuthorizationView>> myAuthorizations() {
        return ApiResponse.ok(authorizationService.listMyAuthorizations(CurrentUser.id()));
    }

    /**
     * 解除**单条**授权。
     *
     * 不是自己的（或 id 不存在）→ `40302`；已解除再解除 → 幂等成功（不再留痕）。
     * 解除后该授权下的 refresh / access 令牌立刻失效（R1 / R2）。
     */
    @PostMapping("/my-authorizations/{authorizationId}/revoke")
    public ApiResponse<OAuthDtos.RevokeResult> revokeAuthorization(
            @PathVariable("authorizationId") String authorizationId) {
        return ApiResponse.ok(authorizationService.revokeMyAuthorization(
                CurrentUser.id(), authorizationId, CurrentUser.type()));
    }

    /**
     * 解除我的**全部生效中**授权，返回解除的授权条数与连带吊销的令牌总数。
     *
     * 已解除的行不受影响（R5：旧的 REVOKED 行保留，不覆盖、不物理删除）。
     */
    @PostMapping("/my-authorizations/revoke-all")
    public ApiResponse<OAuthDtos.RevokeAllResult> revokeAllAuthorizations() {
        return ApiResponse.ok(authorizationService.revokeAllMyAuthorizations(
                CurrentUser.id(), CurrentUser.type()));
    }
}
