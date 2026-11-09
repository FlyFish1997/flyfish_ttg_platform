package com.flyfish.prd.oauth;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 管理员的 OAuth 客户端管控（批次 90 / D112，契约 §87）。
 *
 * ## 权限一律 {@code hasRole('ADMIN')}，不是 {@code Roles.SHOP_OR_ADMIN}
 *
 * 与 {@code AdminController} 同一条：这里要的恰恰是「**只有**管理员」。
 * 「管理员算店家」那条（{@code SHOP_OR_ADMIN}）是反方向的判定，抄过来会把店家账号也放进
 * 客户端管控面——店家看得见 / 能禁用第三方客户端是不该有的能力。
 *
 * ## 为什么没有「单个令牌吊销」端点
 *
 * 本批的粒度是**授权**（一个授权 = 一个用户 × 一个客户端），不做到令牌级
 * （kickoff §8 明确不做）。管理员要「让某人不能用某客户端」的等价动作是
 * 「让那个用户重新授权一次」——即禁用再启用客户端，或由用户自己在「我的授权」页解除。
 * 因此这里**不新增** kickoff 之外的第 8 个端点。
 */
@RestController
@RequestMapping("/api/admin/oauth")
public class OAuthAdminController {

    private final OAuthAuthorizationService authorizationService;

    public OAuthAdminController(OAuthAuthorizationService authorizationService) {
        this.authorizationService = authorizationService;
    }

    /**
     * 全部客户端 + 每个的授权数 / 活跃授权数 / 活跃令牌数 / 状态 / 登记来源。
     *
     * 排序与其它管理端列表一致：建得最晚的在前。
     */
    @GetMapping("/clients")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<List<OAuthDtos.AdminClientView>> clients() {
        return ApiResponse.ok(authorizationService.listClients());
    }

    /**
     * 禁用客户端（R4）：**级联解除该客户端名下全部用户的授权 + 吊销全部令牌**。
     *
     * 幂等：已禁用时再调不会重复留痕。禁用后 SAS 直接查不到这个客户端
     * （{@code OAuthPersistenceConfig} 的过滤器），所以新授权与刷新都会被拒。
     */
    @PostMapping("/clients/{clientId}/disable")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<OAuthDtos.AdminClientView> disableClient(@PathVariable("clientId") String clientId) {
        return ApiResponse.ok(authorizationService.disableClient(
                clientId, CurrentUser.id(), CurrentUser.type()));
    }

    /**
     * 恢复启用（**不恢复已解除的授权**：用户需重新走授权流程，kickoff §4.4）。
     */
    @PostMapping("/clients/{clientId}/enable")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<OAuthDtos.AdminClientView> enableClient(@PathVariable("clientId") String clientId) {
        return ApiResponse.ok(authorizationService.enableClient(clientId));
    }

    /**
     * 同意 / 解除留痕查询，按时间倒序。
     *
     * 三个筛选项都可省略、可任意组合：
     * - {@code clientId}：OAuth 客户端标识（第三方可见的那一串，不是内部主键）；
     * - {@code operatorId}：操作人的 {@code T_USER.user_id}；
     * - {@code actionType}：{@code GRANT} / {@code USER_REVOKE} / {@code ADMIN_REVOKE} / {@code CLIENT_DISABLED}。
     *
     * 留痕里 {@code clientName} / {@code operatorRole} 是**动作发生时的快照**，
     * 不随后来的改名 / 改角色变化——审计要回答的是「当时看到的是谁」。
     */
    @GetMapping("/consent-logs")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<List<OAuthDtos.ConsentLogView>> consentLogs(
            @RequestParam(name = "clientId", required = false) String clientId,
            @RequestParam(name = "operatorId", required = false) String operatorId,
            @RequestParam(name = "actionType", required = false) String actionType) {
        return ApiResponse.ok(authorizationService.listConsentLogs(clientId, operatorId, actionType));
    }
}
