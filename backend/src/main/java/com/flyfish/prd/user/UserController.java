package com.flyfish.prd.user;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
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

    /**
     * 注册（批次 22 起请求体**必须带 `groupId`**，契约 §29.3）。
     *
     * 注册成功直接发令牌，省掉一次登录往返。组校验（必填 / 存在 / 启用）在
     * {@link UserService#register}，错误码 `40000` / `40419` / `40902`。
     */
    @PostMapping("/auth/register")
    public ApiResponse<UserDtos.TokenResponse> register(@Valid @RequestBody UserDtos.RegisterRequest request) {
        UserEntity user = userService.register(
                request.loginName(), request.password(), request.nickname(), request.groupId());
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

    /**
     * 改自己的密码（批次 14，契约 §22.1 / 待办 D8）。
     *
     * **路径里没有用户 ID**：改谁一律由令牌里的 `sub` 决定（{@link CurrentUser}），
     * 所以"改别人的密码"这件事在形式上不存在。
     *
     * ⚠️ **改密后当前令牌也失效**（`token_version + 1`）：调用方拿到 200 之后必须重新登录。
     */
    @PostMapping("/users/me/password")
    public ApiResponse<Void> changePassword(@Valid @RequestBody UserDtos.ChangePasswordRequest request) {
        userService.changePassword(CurrentUser.id(), request.oldPassword(), request.newPassword());
        return ApiResponse.ok();
    }

    /**
     * 改自己的资料（批次 41，契约 **§48.2** / 待办 D68）：`PUT /api/users/me`。
     *
     * 请求体三个字段**全部可选**（`nickname` / `avatarUrl` / `intro`）：缺省或 `null` = 不改该项；
     * 昵称 trim 后为空 → `40000`（不可清空）；头像地址 / 简介传空串 = 清空（落 `NULL`）。
     * 详细口径在 {@link UserService#updateProfile}（应用层校验第 64 条）。
     *
     * 与 {@link #changePassword} 同一个原则：**路径里没有用户 ID**，改谁只由令牌 `sub` 决定。
     * 与它**相反**的一点：改资料**不失效令牌**（`token_version` 不动，§48.2）——
     * 改昵称不是安全事件，不该把人踢下线。
     *
     * 响应 = 更新后的 `UserDtos.UserProfile`（与 {@link #me()} **同形状**，11 字段）。
     */
    @PutMapping("/users/me")
    public ApiResponse<UserDtos.UserProfile> updateMe(@Valid @RequestBody UserDtos.UpdateProfileRequest request) {
        return ApiResponse.ok(UserDtos.UserProfile.of(userService.updateProfile(CurrentUser.id(), request)));
    }

    /**
     * 登出（批次 14，契约 §22.1）：让手里这个令牌失效（`token_version + 1`）。
     *
     * 无请求体；**幂等**——令牌已经失效时再调，安全链会先给 `401/40100`，前端把 401 也当登出成功
     * （本地清令牌 + 回登录页），所以这里不需要为"重复登出"再补一条成功路径。
     */
    @PostMapping("/auth/logout")
    public ApiResponse<Void> logout() {
        userService.logout(CurrentUser.id());
        return ApiResponse.ok();
    }
}
