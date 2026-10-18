package com.flyfish.prd.user;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 用户。对应 {@code T_USER}——**玩家 / 店家 / 管理员统一身份**（跨表决策 1）。
 *
 * 表结构的唯一真源是 {@code tools/schema/designs/t-user.json}，
 * 这里只是映射，**绝不靠 JPA 反向改表**（ddl-auto=none）。
 *
 * 三个 {@code reserve_*} 备用列刻意不映射：它们目前没有用途，映射进来只会让实体多三行噪声；
 * 将来真要用时，先改设计源并写清用途，再回到这里加字段。
 */
@Entity
@Table(name = "T_USER")
public class UserEntity {

    /** 主键由程序生成：varchar(32)，见表设计约定 1（ctdutil 不支持自增）。 */
    @Id
    @Column(name = "USER_ID", length = 32, nullable = false)
    private String userId;

    @Column(name = "USER_TYPE", length = 64, nullable = false)
    private String userType;

    @Column(name = "LOGIN_NAME", length = 64, nullable = false)
    private String loginName;

    /** 加密后的串，绝不存明文。 */
    @Column(name = "PASSWORD_HASH", length = 100, nullable = false)
    private String passwordHash;

    @Column(name = "NICKNAME", length = 100)
    private String nickname;

    @Column(name = "PHONE", length = 32)
    private String phone;

    @Column(name = "AVATAR_URL", length = 500)
    private String avatarUrl;

    @Column(name = "GENDER", length = 64)
    private String gender;

    @Column(name = "BIRTHDAY")
    private LocalDate birthday;

    @Column(name = "INTRO", length = 1000)
    private String intro;

    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    /**
     * 令牌版本号（2026-10-11 新增）：签发令牌时把它写进 claim，每次请求与这里比对。
     * **禁用 / 改密时 +1**，于是「已经发出去的令牌」立刻作废——无状态令牌本身无法吊销，
     * 这是让管理员的「禁用」立即生效的那把钥匙。老数据为 null 时按 0 处理。
     */
    @Column(name = "TOKEN_VERSION")
    private Integer tokenVersion;

    @Column(name = "LAST_LOGIN_AT")
    private LocalDateTime lastLoginAt;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    /**
     * 所属店家分组（批次 22，契约 §29.2）：可空——**管理员恒为 NULL**，历史 / 测试数据也可能为 NULL。
     *
     * 没有外键（表设计约定 7），所以「组必须存在且启用」由应用层校验第 42 条保证；
     * 拉人同组闸（第 41 条）在 `CampaignService.addMember`，别在这里判。
     */
    @Column(name = "GROUP_ID", length = 32)
    private String groupId;

    protected UserEntity() {
        // JPA 需要
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getUserType() {
        return userType;
    }

    public void setUserType(String userType) {
        this.userType = userType;
    }

    public String getLoginName() {
        return loginName;
    }

    public void setLoginName(String loginName) {
        this.loginName = loginName;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public void setPasswordHash(String passwordHash) {
        this.passwordHash = passwordHash;
    }

    public String getNickname() {
        return nickname;
    }

    public void setNickname(String nickname) {
        this.nickname = nickname;
    }

    public String getPhone() {
        return phone;
    }

    public void setPhone(String phone) {
        this.phone = phone;
    }

    public String getAvatarUrl() {
        return avatarUrl;
    }

    public void setAvatarUrl(String avatarUrl) {
        this.avatarUrl = avatarUrl;
    }

    public String getGender() {
        return gender;
    }

    public void setGender(String gender) {
        this.gender = gender;
    }

    public LocalDate getBirthday() {
        return birthday;
    }

    public void setBirthday(LocalDate birthday) {
        this.birthday = birthday;
    }

    public String getIntro() {
        return intro;
    }

    public void setIntro(String intro) {
        this.intro = intro;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Integer getTokenVersion() {
        return tokenVersion;
    }

    public void setTokenVersion(Integer tokenVersion) {
        this.tokenVersion = tokenVersion;
    }

    /** 取版本号，null（历史行 / 未设过）按 0 算——别让"没设过"与"版本 0"变成两种意思。 */
    public int tokenVersionOrDefault() {
        return tokenVersion == null ? 0 : tokenVersion;
    }

    public LocalDateTime getLastLoginAt() {
        return lastLoginAt;
    }

    public void setLastLoginAt(LocalDateTime lastLoginAt) {
        this.lastLoginAt = lastLoginAt;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }

    public String getGroupId() {
        return groupId;
    }

    public void setGroupId(String groupId) {
        this.groupId = groupId;
    }
}
