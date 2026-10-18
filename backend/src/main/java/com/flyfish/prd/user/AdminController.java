package com.flyfish.prd.user;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.shopgroup.ShopGroupService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 管理员专用接口。
 *
 * 权限一律用 {@code hasRole('ADMIN')} 而不是 {@code Roles.SHOP_OR_ADMIN}——
 * 这里要的恰恰是"**只有**管理员"，与"管理员算店家"那条是相反方向的判定，别抄错。
 *
 * 两类能力：
 * 1. **建店家账号**（Q-48：先有预设管理员，再由它去创建店家账号）；
 * 2. **账号管理**（2026-10-11 新增，契约 §12.1）：查看 / 筛选所有店家与玩家、对店家启用 / 禁用。
 *    玩家**只读**；管理员自己不在管理范围内（列表不含管理员、按 id 查也当不存在）。
 *
 * 批次 22（D40，契约 §29.3）在本控制器加两处：
 * - `GET /api/admin/users` 每行补 `groupId` / `groupName`，并加可选 `groupId` 精确过滤；
 * - `POST /api/admin/users/{userId}/group` 改组（把 SHOP / PLAYER 换到另一个启用组）。
 * 分组定义本身的 CRUD 在 `ShopGroupController`，不在这里（职责不重叠）。
 *
 * 批次 23（D45，契约 §30.3）：`POST /api/admin/shops` 的响应由 `UserProfile` 改为
 * `AdminUserView`——建完店当场就能拿到 `groupId` / `groupName`，与管理员列表同一个视图。
 * **`GET /api/users/me` 的形状不变**：它仍出 `UserProfile`（11 字段）；差的正是
 * `groupId` / `groupName` 这两列（`AdminUserView` 13 字段）。
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final UserService userService;
    private final ShopGroupService shopGroupService;

    public AdminController(UserService userService, ShopGroupService shopGroupService) {
        this.userService = userService;
        this.shopGroupService = shopGroupService;
    }

    /**
     * 建店家账号（Q-48）。批次 23（D45，契约 §30.3）：响应改 {@link UserDtos.AdminUserView}——
     * 与 `GET /api/admin/users` 同视图，带 `groupId` / `groupName`。
     *
     * `groupName` 走 {@link ShopGroupService#namesByIds}（与列表同一取法，不另写一套）；
     * 建店成功的前提是本组存在且启用（应用层校验第 42 条），所以这里能取到名字。
     */
    @PostMapping("/shops")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<UserDtos.AdminUserView> createShop(
            @Valid @RequestBody UserDtos.CreateShopRequest request) {
        UserEntity shop = userService.createShop(
                request.loginName(), request.password(), request.nickname(), request.phone(), request.groupId());
        String groupName = shop.getGroupId() == null
                ? null
                : shopGroupService.namesByIds(List.of(shop.getGroupId())).get(shop.getGroupId());
        return ApiResponse.ok(UserDtos.AdminUserView.of(shop, groupName));
    }

    /**
     * 列出账号。`userType` 缺省 = 店家 + 玩家都返回；`keyword` 模糊匹配登录名与昵称；
     * `groupId`（批次 22，契约 §29.3）按组**精确**过滤，缺省 = 全部。
     * **不含管理员**——管理员之间互不管（避免一条误操作把系统锁死）。
     */
    @GetMapping("/users")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<List<UserDtos.AdminUserView>> listUsers(
            @RequestParam(name = "userType", required = false) String userType,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "groupId", required = false) String groupId) {
        List<UserEntity> users = userService.listShopAndPlayerAccounts(userType, keyword, groupId);
        Map<String, String> groupNames = shopGroupService.namesByIds(
                users.stream().map(UserEntity::getGroupId).filter(Objects::nonNull).toList());
        return ApiResponse.ok(users.stream()
                .map(user -> UserDtos.AdminUserView.of(user,
                        user.getGroupId() == null ? null : groupNames.get(user.getGroupId())))
                .toList());
    }

    @GetMapping("/users/{userId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<UserDtos.UserProfile> getUser(@PathVariable("userId") String userId) {
        return ApiResponse.ok(UserDtos.UserProfile.of(userService.requireManagedAccount(userId)));
    }

    @PostMapping("/users/{userId}/enable")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<UserDtos.UserProfile> enableUser(@PathVariable("userId") String userId) {
        return ApiResponse.ok(UserDtos.UserProfile.of(userService.setShopStatus(userId, true)));
    }

    /**
     * 禁用店家账号。**同时把令牌版本 +1** → 他手里已签发的令牌立刻失效
     * （无状态令牌本来无法吊销，靠的就是这一步）。
     */
    @PostMapping("/users/{userId}/disable")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<UserDtos.UserProfile> disableUser(@PathVariable("userId") String userId) {
        return ApiResponse.ok(UserDtos.UserProfile.of(userService.setShopStatus(userId, false)));
    }

    /**
     * 改组（批次 22，契约 §29.3）：把 **SHOP / PLAYER** 改到另一个**启用**分组。
     *
     * 错误码：目标是 ADMIN / 不存在 → `40000`；组缺失 / 空白 → `40000`；
     * 组不存在 → `40419`；组停用 → `40902`。判定全在 {@link UserService#assignGroup}。
     *
     * 响应带 `groupId` / `groupName`（改名后前端要就地刷新那一行，不用再拉一次列表）。
     */
    @PostMapping("/users/{userId}/group")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<UserDtos.AdminUserView> assignGroup(
            @PathVariable("userId") String userId,
            @RequestBody UserDtos.AssignGroupRequest request) {
        UserEntity user = userService.assignGroup(userId, request.groupId());
        String groupName = shopGroupService.namesByIds(List.of(user.getGroupId())).get(user.getGroupId());
        return ApiResponse.ok(UserDtos.AdminUserView.of(user, groupName));
    }
}
