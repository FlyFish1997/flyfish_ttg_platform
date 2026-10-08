package com.flyfish.prd.user;

import java.time.LocalDateTime;

/**
 * 用户相关的传输对象。集中放一处，避免每个 Controller 各造一套。
 *
 * 注意 {@link UserProfile} 里**没有 passwordHash**——这类字段永远不出现在出参里，
 * 所以出参用独立的 record，而不是把实体直接序列化出去。
 */
public final class UserDtos {

    private UserDtos() {
    }

    /**
     * 注册请求。
     *
     * 密码强度走 {@code @ValidPassword}（9~13 位、字母+数字、无特殊字符）——**明确口径，见 Q-49**。
     * 登录请求**刻意不套这条**：策略是"设置密码时"的规则，不是"校验密码时"的；
     * 拿它去卡登录只会把"密码不合法"和"密码错误"搅成两种错，还会把历史密码挡在门外。
     */
    public record RegisterRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 64) String loginName,

            @jakarta.validation.constraints.NotBlank
            @com.flyfish.prd.common.validation.ValidPassword String password,

            @jakarta.validation.constraints.Size(max = 100) String nickname) {
    }

    public record LoginRequest(
            @jakarta.validation.constraints.NotBlank String loginName,
            @jakarta.validation.constraints.NotBlank String password) {
    }

    public record TokenResponse(String token, String userId, String userType, String nickname) {
    }

    public record UserProfile(
            String userId,
            String userType,
            String loginName,
            String nickname,
            String phone,
            String avatarUrl,
            String gender,
            String intro,
            String status,
            LocalDateTime lastLoginAt,
            LocalDateTime createdAt) {

        public static UserProfile of(UserEntity user) {
            return new UserProfile(
                    user.getUserId(), user.getUserType(), user.getLoginName(), user.getNickname(),
                    user.getPhone(), user.getAvatarUrl(), user.getGender(), user.getIntro(),
                    user.getStatus(), user.getLastLoginAt(), user.getCreatedAt());
        }
    }
}
