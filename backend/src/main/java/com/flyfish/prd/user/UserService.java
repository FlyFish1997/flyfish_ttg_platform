package com.flyfish.prd.user;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.JwtService;
import com.flyfish.prd.security.Roles;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.UUID;

@Service
public class UserService {

    private final UserRepository repository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public UserService(UserRepository repository, PasswordEncoder passwordEncoder, JwtService jwtService) {
        this.repository = repository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    /** 主键由程序生成：varchar(32)，取 UUID 去掉横杠正好 32 位。 */
    public static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * 注册。
     *
     * **只产生玩家账号**（{@link Roles#PLAYER}）——店家与管理员账号怎么产生还没有口径，
     * 所以这里不开放 {@code userType} 入参，免得先造出一个将来要废掉的公开接口。
     * 需要建店家账号时走 {@link #createUser}。
     */
    @Transactional
    public UserEntity register(String loginName, String rawPassword, String nickname) {
        return createUser(loginName, rawPassword, nickname, Roles.PLAYER);
    }

    /** 创建指定类型的用户。给"管理员建店家账号"那类场景用；目前还没有对外的入口。 */
    @Transactional
    public UserEntity createUser(String loginName, String rawPassword, String nickname, String userType) {
        if (repository.existsByLoginName(loginName)) {
            throw new BizException(ErrorCode.LOGIN_NAME_TAKEN);
        }
        UserEntity user = new UserEntity();
        user.setUserId(newId());
        user.setUserType(userType);
        user.setLoginName(loginName);
        user.setPasswordHash(passwordEncoder.encode(rawPassword));
        user.setNickname(nickname == null || nickname.isBlank() ? loginName : nickname);
        user.setStatus(UserStatuses.ACTIVE);
        // 令牌版本号从 0 起：禁用 / 改密时 +1，让已签发的令牌立刻作废
        user.setTokenVersion(0);
        LocalDateTime now = LocalDateTime.now();
        user.setCreatedAt(now);
        user.setUpdatedAt(now);
        return repository.save(user);
    }

    /**
     * 登录。
     *
     * **账号不存在与密码错误返回同一个错误码**（{@link ErrorCode#BAD_CREDENTIALS}）——
     * 区分开就等于给了一个"这个账号存不存在"的探测接口。
     */
    @Transactional
    public UserDtos.TokenResponse login(String loginName, String rawPassword) {
        UserEntity user = repository.findByLoginName(loginName)
                .orElseThrow(() -> new BizException(ErrorCode.BAD_CREDENTIALS));

        if (!passwordEncoder.matches(rawPassword, user.getPasswordHash())) {
            throw new BizException(ErrorCode.BAD_CREDENTIALS);
        }
        if (!UserStatuses.ACTIVE.equals(user.getStatus())) {
            throw new BizException(ErrorCode.USER_DISABLED);
        }

        LocalDateTime now = LocalDateTime.now();
        user.setLastLoginAt(now);
        user.setUpdatedAt(now);

        String token = jwtService.issue(
                user.getUserId(), user.getUserType(), user.getNickname(), user.tokenVersionOrDefault());
        return new UserDtos.TokenResponse(token, user.getUserId(), user.getUserType(), user.getNickname());
    }

    @Transactional(readOnly = true)
    public UserEntity requireById(String userId) {
        return repository.findById(userId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "用户不存在"));
    }

    /**
     * 取出来并断言「这是个店家账号」。
     *
     * 抽成公共方法是因为它有两处调用（转让剧本、转让独立章节）——
     * 各写一遍迟早会漂移成两种判定，而「管理员算店家」这条口径（决策 24）正是靠这里保证的。
     */
    @Transactional(readOnly = true)
    public UserEntity requireShopAccount(String userId) {
        UserEntity user = requireById(userId);
        boolean isShop = Roles.SHOP.equals(user.getUserType()) || Roles.ADMIN.equals(user.getUserType());
        if (!isShop) {
            throw new BizException(ErrorCode.PARAM_INVALID, "目标账号必须是店家");
        }
        return user;
    }

    /**
     * 管理员创建店家账号（明确口径，Q-48）。**店家不能自行注册**。
     *
     * 手机号只是联系方式、可以重复（「一个手机号可绑多个账号」仍然成立），所以这里不做唯一性检查。
     */
    @Transactional
    public UserEntity createShop(String loginName, String rawPassword, String nickname, String phone) {
        UserEntity shop = createUser(loginName, rawPassword, nickname, Roles.SHOP);
        shop.setPhone(phone);
        shop.setUpdatedAt(LocalDateTime.now());
        return shop;
    }

    // ---------- 管理员账号管理（2026-10-11，契约 §12.1）----------

    /**
     * 管理员：按类型列出账号。
     *
     * **刻意不含管理员**——管理员之间互不管，否则谁都能把别的管理员（甚至预设管理员）禁掉，
     * 一条误操作就能把系统锁死。管理对象只有店家与玩家，且**玩家只读**（见 {@link #setShopStatus}）。
     */
    @Transactional(readOnly = true)
    public java.util.List<UserEntity> listShopAndPlayerAccounts(String userType, String keyword) {
        java.util.List<String> types = (userType == null || userType.isBlank())
                ? java.util.List.of(Roles.SHOP, Roles.PLAYER)
                : java.util.List.of(userType);
        for (String type : types) {
            if (!Roles.SHOP.equals(type) && !Roles.PLAYER.equals(type)) {
                throw new BizException(ErrorCode.PARAM_INVALID, "userType 只能是 SHOP 或 PLAYER");
            }
        }
        String kw = keyword == null ? "" : keyword.trim().toLowerCase();
        return repository.findByUserTypeInOrderByCreatedAtDesc(types).stream()
                .filter(u -> kw.isEmpty()
                        || (u.getLoginName() != null && u.getLoginName().toLowerCase().contains(kw))
                        || (u.getNickname() != null && u.getNickname().toLowerCase().contains(kw)))
                .toList();
    }

    /**
     * 管理员查看一个账号（店家 / 玩家）。
     * 管理员账号**不在管理范围内**——按「不可见即 404」的判法返回 `40400`，不泄露"它存在但不能管"。
     */
    @Transactional(readOnly = true)
    public UserEntity requireManagedAccount(String userId) {
        UserEntity user = repository.findById(userId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "账号不存在"));
        boolean managed = Roles.SHOP.equals(user.getUserType()) || Roles.PLAYER.equals(user.getUserType());
        if (!managed) {
            throw new BizException(ErrorCode.NOT_FOUND, "账号不存在");
        }
        return user;
    }

    /**
     * 管理员启用 / 禁用**店家**账号。
     *
     * - 玩家只读 → {@link ErrorCode#ADMIN_PLAYER_READONLY}（管理员能看，但不能动）；
     * - **禁用时 `token_version + 1`**：他手里已有的令牌下一次请求就失效（契约 §12.1 的核心判据）。
     *   启用**不**加版本号（旧令牌早就失效了，再加只是徒增混乱）。
     */
    @Transactional
    public UserEntity setShopStatus(String userId, boolean enabled) {
        UserEntity user = requireManagedAccount(userId);
        if (!Roles.SHOP.equals(user.getUserType())) {
            throw new BizException(ErrorCode.ADMIN_PLAYER_READONLY);
        }
        if (enabled) {
            user.setStatus(UserStatuses.ACTIVE);
        } else {
            user.setStatus(UserStatuses.DISABLED);
            user.setTokenVersion(user.tokenVersionOrDefault() + 1);
        }
        user.setUpdatedAt(LocalDateTime.now());
        return user;
    }

    // ---------- 改密与登出（2026-10-16 批次 14，契约 §22.1 / 待办 D8）----------

    /**
     * 改密。**成功即 `token_version + 1`** → 该账号**所有已签发令牌立刻失效**（含发起改密的这个会话）。
     *
     * 为什么连当前会话也踢：契约 §12.1 早就冻结「禁用 / 改密都要 +1」。要"保留当前会话"就得区分
     * "当前令牌"与"其它令牌"，那需要给 JWT 加令牌 ID —— 属新机制，本批不做。
     *
     * 两条否证要求（判据在 `AuthFlowTest`）：
     * - 原密码不对 → `40103`，**且密码一个字没改**（不能"报错了却已经改了"）；
     * - 新旧相同 → `40922`，**且令牌仍然有效**（不能把"没改"变成掉登录）。
     */
    @Transactional
    public void changePassword(String userId, String oldPassword, String newPassword) {
        UserEntity user = requireById(userId);
        if (!passwordEncoder.matches(oldPassword, user.getPasswordHash())) {
            throw new BizException(ErrorCode.OLD_PASSWORD_WRONG);
        }
        // 用 matches 判定"相同"而不是字符串相等：库里存的是 BCrypt 哈希，明文比不了。
        if (passwordEncoder.matches(newPassword, user.getPasswordHash())) {
            throw new BizException(ErrorCode.SAME_AS_OLD_PASSWORD);
        }
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        user.setTokenVersion(user.tokenVersionOrDefault() + 1);
        user.setUpdatedAt(LocalDateTime.now());
    }

    /**
     * 登出（单设备登出）。**`token_version + 1`** → 手里这个令牌立刻失效。
     *
     * 计数器是**账号级**的，所以同一账号的其它设备也会一起下线；真"只退一台"要令牌级标识（`jti`），
     * 本批不做（契约 §22.3 效力边界）。
     */
    @Transactional
    public void logout(String userId) {
        UserEntity user = requireById(userId);
        user.setTokenVersion(user.tokenVersionOrDefault() + 1);
        user.setUpdatedAt(LocalDateTime.now());
    }
}
