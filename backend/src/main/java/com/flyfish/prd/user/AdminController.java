package com.flyfish.prd.user;

import com.flyfish.prd.common.ApiResponse;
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
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final UserService userService;

    public AdminController(UserService userService) {
        this.userService = userService;
    }

    @PostMapping("/shops")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<UserDtos.UserProfile> createShop(@Valid @RequestBody UserDtos.CreateShopRequest request) {
        UserEntity shop = userService.createShop(
                request.loginName(), request.password(), request.nickname(), request.phone());
        return ApiResponse.ok(UserDtos.UserProfile.of(shop));
    }

    /**
     * 列出账号。`userType` 缺省 = 店家 + 玩家都返回；`keyword` 模糊匹配登录名与昵称。
     * **不含管理员**——管理员之间互不管（避免一条误操作把系统锁死）。
     */
    @GetMapping("/users")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<List<UserDtos.UserProfile>> listUsers(
            @RequestParam(name = "userType", required = false) String userType,
            @RequestParam(name = "keyword", required = false) String keyword) {
        return ApiResponse.ok(userService.listShopAndPlayerAccounts(userType, keyword).stream()
                .map(UserDtos.UserProfile::of)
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
}
