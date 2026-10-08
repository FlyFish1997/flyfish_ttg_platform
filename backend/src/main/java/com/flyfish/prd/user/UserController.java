package com.flyfish.prd.user;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    /** 注册。注册成功直接发令牌，省掉一次登录往返。 */
    @PostMapping("/auth/register")
    public ApiResponse<UserDtos.TokenResponse> register(@Valid @RequestBody UserDtos.RegisterRequest request) {
        UserEntity user = userService.register(request.loginName(), request.password(), request.nickname());
        return ApiResponse.ok(userService.login(user.getLoginName(), request.password()));
    }

    @PostMapping("/auth/login")
    public ApiResponse<UserDtos.TokenResponse> login(@Valid @RequestBody UserDtos.LoginRequest request) {
        return ApiResponse.ok(userService.login(request.loginName(), request.password()));
    }

    /**
     * 当前登录用户。
     *
     * 这个接口是**权限类校验的前提**：客户端拿它确认身份，服务端则用它证明
     * "令牌 → 用户"这条链路是通的。取用户一律走 {@link CurrentUser}，
     * **不要从请求参数里收 userId**——那等于把"我是谁"交给调用方声明。
     */
    @GetMapping("/users/me")
    public ApiResponse<UserDtos.UserProfile> me() {
        return ApiResponse.ok(UserDtos.UserProfile.of(userService.requireById(CurrentUser.id())));
    }
}
