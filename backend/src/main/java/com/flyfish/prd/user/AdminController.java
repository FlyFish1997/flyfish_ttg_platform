package com.flyfish.prd.user;

import com.flyfish.prd.common.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员专用接口。
 *
 * 现状只有一个：创建店家账号（Q-48：先有预设管理员，再由它去创建店家账号）。
 * 权限用 {@code hasRole('ADMIN')} 而不是 {@code Roles.SHOP_OR_ADMIN}——
 * 这里要的恰恰是"**只有**管理员"，与"管理员算店家"那条是相反方向的判定，别抄错。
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
}
