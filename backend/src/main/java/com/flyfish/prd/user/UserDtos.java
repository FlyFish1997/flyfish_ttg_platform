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
     *
     * 批次 22（契约 §29.3）：新增**必填** `groupId`。**不挂 `@NotBlank`**——「缺失 / 空白 → `40000`」
     * 与「组不存在 → `40419`」「组停用 → `40902`」是**顺序判据**，交给服务层一处判（与 `CharacterDtos` 同理）。
     */
    public record RegisterRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 64) String loginName,

            @jakarta.validation.constraints.NotBlank
            @com.flyfish.prd.common.validation.ValidPassword String password,

            @jakarta.validation.constraints.Size(max = 100) String nickname,

            String groupId) {
    }

    public record LoginRequest(
            @jakarta.validation.constraints.NotBlank String loginName,
            @jakarta.validation.constraints.NotBlank String password) {
    }

    /**
     * 管理员创建店家账号（明确口径，Q-48）。
     *
     * **店家不能自行注册**——注册接口只产生玩家账号，店家账号只能由管理员建。
     * 手机号是**可重复的联系方式**（一个手机号可绑多个账号仍成立），不是登录凭据。
     *
     * 批次 22（契约 §29.3）：`groupId` **必填**，错误码与注册一致（缺失/空白 → `40000`）。
     */
    public record CreateShopRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 64) String loginName,

            @jakarta.validation.constraints.NotBlank
            @com.flyfish.prd.common.validation.ValidPassword String password,

            @jakarta.validation.constraints.Size(max = 100) String nickname,

            @jakarta.validation.constraints.Size(max = 32) String phone,

            String groupId) {
    }

    /** 管理员改组（批次 22，契约 §29.3）：把 SHOP / PLAYER 换到另一个**启用**组。 */
    public record AssignGroupRequest(String groupId) {
    }

    public record TokenResponse(String token, String userId, String userType, String nickname) {
    }

    /**
     * 改密请求（批次 14，契约 §22.1）。
     *
     * 两个字段都必填：`oldPassword` 用 {@code @NotBlank}（**刻意不套强度策略**——它是"当前密码"，
     * 历史密码可能不满足现在的策略，套上去会把合法用户挡在门外）；
     * `newPassword` 用 {@code @ValidPassword}（强度策略只约束"设置新密码"，同注册 / 建店家）。
     */
    public record ChangePasswordRequest(
            @jakarta.validation.constraints.NotBlank String oldPassword,

            @jakarta.validation.constraints.NotBlank
            @com.flyfish.prd.common.validation.ValidPassword String newPassword) {
    }

    /**
     * 改自己的资料（批次 41，契约 **§48.2** / 待办 D68）：**三个字段全部可选**，
     * 缺省或 `null` = **不改该字段**。
     *
     * 三个字段**一个约束注解都不挂**，长度口径**全部在服务层按 `trim` 后判**
     * （{@link UserService#updateProfile}）：
     * - 缺省是合法输入（部分更新），所以不能挂 `@NotBlank`；
     * - 长度也不能挂 `@Size`：`@Size` 判的是**原始值**，会把「100 个字 + 尾随空格」这种
     *   合法输入（trim 后正好 100）判成 400；而契约 §48.2 写的是「**trim 后** 1~100 / ≤500 / ≤1000」。
     *   两个判据只能留一个，留契约的那个。
     *
     * 于是这里只负责"把三个可能为 null 的字符串搬进服务层"，不表达任何规则——
     * 控制器上的 `@Valid` 仍然保留（将来加别的约束时不必再改签名）。
     */
    public record UpdateProfileRequest(String nickname, String avatarUrl, String intro) {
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

    /**
     * 管理员账号列表的一行（批次 22，契约 §29.3）：在 {@link UserProfile} 之外补
     * `groupId` / `groupName`——账号管理页要显示「这个店 / 这个玩家属于哪个组」。
     *
     * 为什么**不**直接给 {@code UserProfile} 加两个字段：`UserProfile` 也是
     * `GET /api/users/me` 的出参（自己的资料），契约 §29.3 只要求「管理员列表加」。
     * 加到共用 record 上会顺手改掉另一个已冻结接口的形状；这里单开一个，边界清楚。
     */
    public record AdminUserView(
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
            LocalDateTime createdAt,
            String groupId,
            String groupName) {

        public static AdminUserView of(UserEntity user, String groupName) {
            return new AdminUserView(
                    user.getUserId(), user.getUserType(), user.getLoginName(), user.getNickname(),
                    user.getPhone(), user.getAvatarUrl(), user.getGender(), user.getIntro(),
                    user.getStatus(), user.getLastLoginAt(), user.getCreatedAt(),
                    user.getGroupId(), groupName);
        }
    }

    /**
     * 选人下拉用的一行（契约 §14.5）。**只有三个字段**：`userId` / `loginName` / `nickname`。
     *
     * 刻意**不带** `phone` / `status` / `createdAt` 等：选人（转让玩家卡、店家拉人）只需要
     * "认出是谁"，多一个字段就多一处泄露面。这个 record 本身就是那条口径的落点——
     * 想"顺手多返回一个手机号"的人必须先改这里，改不动就说明没漏。
     *
     * 与 {@link UserProfile} 分开而不是复用它：`UserProfile` 是**自己的资料**（11 个字段），
     * 而这是**别人的**一行摘要——两者的可见范围根本不是一回事，共用一个 record 迟早出事。
     */
    public record PlayerBriefView(String userId, String loginName, String nickname) {

        public static PlayerBriefView of(UserEntity user) {
            return new PlayerBriefView(user.getUserId(), user.getLoginName(), user.getNickname());
        }
    }
}
