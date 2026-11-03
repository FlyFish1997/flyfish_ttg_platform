package com.flyfish.prd.user;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.JwtService;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.shopgroup.ShopGroupEntity;
import com.flyfish.prd.shopgroup.ShopGroupService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Service
public class UserService {

    private final UserRepository repository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final ShopGroupService shopGroupService;

    public UserService(UserRepository repository, PasswordEncoder passwordEncoder, JwtService jwtService,
                       ShopGroupService shopGroupService) {
        this.repository = repository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.shopGroupService = shopGroupService;
    }

    /** 主键由程序生成：varchar(32)，取 UUID 去掉横杠正好 32 位。 */
    public static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * 注册（批次 22 起**必须选组**，契约 §29.3）。
     *
     * **只产生玩家账号**（{@link Roles#PLAYER}）——店家与管理员账号怎么产生还没有口径，
     * 所以这里不开放 {@code userType} 入参，免得先造出一个将来要废掉的公开接口。
     * 需要建店家账号时走 {@link #createShop} / {@link #createUser}。
     *
     * 校验顺序（§29.3）：`groupId` 缺失 / 空白 → `40000`；组不存在 → `40419`；组停用 → `40902`。
     * 前两条的「必填」由 {@link #requireGroupIdProvided} 判，后两条在
     * {@link ShopGroupService#requireEnabledGroup}（应用层校验第 42 条的唯一落点）。
     */
    @Transactional
    public UserEntity register(String loginName, String rawPassword, String nickname, String groupId) {
        String requiredGroupId = requireGroupIdProvided(groupId);
        return createUser(loginName, rawPassword, nickname, Roles.PLAYER, requiredGroupId);
    }

    /** 创建指定类型的用户（**不带分组**）。给"管理员建店家账号"那类场景与测试造数据用。 */
    @Transactional
    public UserEntity createUser(String loginName, String rawPassword, String nickname, String userType) {
        return createUser(loginName, rawPassword, nickname, userType, null);
    }

    /**
     * 创建指定类型的用户，并归属到一个分组（批次 22，契约 §29.3 / 校验第 42 条）。
     *
     * `groupId` 为空 = 不归属任何组（管理员恒为 NULL，历史 / 测试数据也允许）；
     * 非空则**必须存在且启用**，否则 `40419` / `40902`——判定只有
     * {@link ShopGroupService#requireEnabledGroup} 一处。
     */
    @Transactional
    public UserEntity createUser(String loginName, String rawPassword, String nickname, String userType,
                                 String groupId) {
        if (repository.existsByLoginName(loginName)) {
            throw new BizException(ErrorCode.LOGIN_NAME_TAKEN);
        }
        String group = blankToNull(groupId);
        if (group != null) {
            shopGroupService.requireEnabledGroup(group);
        }
        UserEntity user = new UserEntity();
        user.setUserId(newId());
        user.setUserType(userType);
        user.setLoginName(loginName);
        user.setPasswordHash(passwordEncoder.encode(rawPassword));
        user.setNickname(nickname == null || nickname.isBlank() ? loginName : nickname);
        user.setStatus(UserStatuses.ACTIVE);
        user.setGroupId(group);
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
     * 取账号，**不存在时返回 null**（不抛异常）。
     *
     * 给「另一个模块的二等数据」用：例如 {@code AbilityGroupGate} 要读定义创建者的 `group_id`，
     * 而创建者已经物理缺失属于脏数据——这时按「无组」处理比让一条**存在**的定义打成 404 更合理。
     * 主流程（登录 / 取当前账号）仍然一律走 {@link #requireById}，不要让 null 扩散。
     */
    @Transactional(readOnly = true)
    public UserEntity findByIdOrNull(String userId) {
        if (userId == null || userId.isBlank()) {
            return null;
        }
        return repository.findById(userId).orElse(null);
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
     * 管理员创建店家账号（明确口径，Q-48；批次 22 起**必须选组**，契约 §29.3）。
     *
     * 手机号只是联系方式、可以重复（「一个手机号可绑多个账号」仍然成立），所以这里不做唯一性检查。
     * 组校验与注册同一套（缺失 / 空白 → `40000`；不存在 → `40419`；停用 → `40902`）。
     */
    @Transactional
    public UserEntity createShop(String loginName, String rawPassword, String nickname, String phone,
                                 String groupId) {
        String requiredGroupId = requireGroupIdProvided(groupId);
        UserEntity shop = createUser(loginName, rawPassword, nickname, Roles.SHOP, requiredGroupId);
        shop.setPhone(phone);
        shop.setUpdatedAt(LocalDateTime.now());
        return shop;
    }

    /**
     * 兼容旧调用（不给组）：测试与历史代码用；新代码请走带 `groupId` 的那一版。
     *
     * **刻意不转调带组那一版**——那一版会走「组必填」校验（`40000`），而这条旧签名
     * 正是「没有组也能建」的兼容入口（管理员引导 / 既有测试造数据）。
     */
    @Transactional
    public UserEntity createShop(String loginName, String rawPassword, String nickname, String phone) {
        UserEntity shop = createUser(loginName, rawPassword, nickname, Roles.SHOP, null);
        shop.setPhone(phone);
        shop.setUpdatedAt(LocalDateTime.now());
        return shop;
    }

    // ---------- 店家分组（批次 22，契约 §29.3 / 校验第 42 条）----------

    /**
     * 管理员改组：把 **SHOP / PLAYER** 换到一个**启用**的分组。
     *
     * 错误码（§29.3）：目标是 ADMIN / 账号不存在 → `40000`（不是 404：这条端点按「操作对象不合法」判，
     * 且不能拿它探测某 ID 是不是管理员）；组缺失 / 空白 → `40000`；组不存在 → `40419`；组停用 → `40902`。
     *
     * 顺序：**先判目标账号，再判组**——与「先引用校验、再字段校验」的项目习惯一致，
     * 也避免拿一个坏账号去白白查库。
     */
    @Transactional
    public UserEntity assignGroup(String userId, String groupId) {
        UserEntity user = repository.findById(userId)
                .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID, "账号不存在或不是可改组的账号"));
        boolean managed = Roles.SHOP.equals(user.getUserType()) || Roles.PLAYER.equals(user.getUserType());
        if (!managed) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    Roles.ADMIN.equals(user.getUserType()) ? "管理员账号不属于任何分组" : "账号不存在或不是可改组的账号");
        }
        String requiredGroupId = requireGroupIdProvided(groupId);
        ShopGroupEntity group = shopGroupService.requireEnabledGroup(requiredGroupId);

        user.setGroupId(group.getGroupId());
        user.setUpdatedAt(LocalDateTime.now());
        return user;
    }

    /** 「改组 / 注册 / 建店家时组必填」的同一句话：缺失或空白 → `40000`（§29.3）。 */
    private static String requireGroupIdProvided(String groupId) {
        String value = blankToNull(groupId);
        if (value == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "groupId 必填");
        }
        return value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    // ---------- 管理员账号管理（2026-10-11，契约 §12.1）----------

    /**
     * 管理员：按类型列出账号。
     *
     * **刻意不含管理员**——管理员之间互不管，否则谁都能把别的管理员（甚至预设管理员）禁掉，
     * 一条误操作就能把系统锁死。管理对象只有店家与玩家，且**玩家只读**（见 {@link #setShopStatus}）。
     */
    @Transactional(readOnly = true)
    public List<UserEntity> listShopAndPlayerAccounts(String userType, String keyword) {
        List<String> types = (userType == null || userType.isBlank())
                ? List.of(Roles.SHOP, Roles.PLAYER)
                : List.of(userType);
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
     * 管理员列表的**按组精确过滤**（批次 22，契约 §29.3）：`groupId` 为空 = 不过滤。
     *
     * 传一个不存在的组 ID 只是「没有命中」，不报错——它是**筛选条件**，不是引用。
     */
    @Transactional(readOnly = true)
    public List<UserEntity> listShopAndPlayerAccounts(String userType, String keyword, String groupId) {
        List<UserEntity> accounts = listShopAndPlayerAccounts(userType, keyword);
        String wanted = blankToNull(groupId);
        if (wanted == null) {
            return accounts;
        }
        return accounts.stream().filter(user -> wanted.equals(user.getGroupId())).toList();
    }

    /**
     * 选人接口（`GET /api/players`）的**按组过滤**（批次 22，契约 §29.3 / 应用层校验第 43 条的前半）。
     *
     * 口径：
     * - **ADMIN → 全部**（管理员是特殊的店家，不受组限制）；
     * - **SHOP / PLAYER → 只返回本组玩家**（同一个组才能互相拉人 / 转卡）；
     * - **调用方 group 为 NULL → 不过滤**——**仅**兼容历史数据与测试造出来的账号（它们没有分组）。
     *   真实注册 / 建店家都强制选组（校验第 42 条），所以正常数据不会走到这一支。
     *
     * ⚠️ 组过滤在**关键词匹配之后**做，`limit 20` 的截断留给控制器——两者顺序反了会出现
     * 「本组玩家被别组玩家挤掉」的假空结果。
     */
    @Transactional(readOnly = true)
    public List<UserEntity> listPlayersForDirectory(String viewerId, String keyword) {
        UserEntity viewer = requireById(viewerId);
        List<UserEntity> players = listShopAndPlayerAccounts(Roles.PLAYER, keyword);
        if (Roles.ADMIN.equals(viewer.getUserType())) {
            return players;
        }
        String viewerGroup = viewer.getGroupId();
        // 兼容分支：历史 / 测试账号没有组（正常数据不会走到这里，见方法注释）
        if (viewerGroup == null) {
            return players;
        }
        return players.stream().filter(player -> viewerGroup.equals(player.getGroupId())).toList();
    }

    /**
     * 批次 48（契约 §53.4）：店家侧「玩家仓库」页的**完整名单**——`GET /api/shop/players`。
     *
     * 与 {@link #listPlayersForDirectory}（`GET /api/players`）的区别是**刻意**的，两者不能合并：
     * - 那个是**搜索**：关键字必填、最多 20 条、玩家也能调（转让自己的卡要用）；
     * - 这个是**名单**：**不收关键字、不分页**（本页就是「本组玩家」的完整清单），只有店家 / 管理员能调
     *   （角色闸在 {@code ShopPlayerController} 的 {@code @PreAuthorize(Roles.SHOP_OR_ADMIN)}，玩家 → `40300`）。
     *
     * 可见范围（§53.4 的表格，逐条都是判据）：
     * - 管理员 → **全部** `PLAYER`；
     * - 店家且 `group_id` 非空 → 同组 `PLAYER`；
     * - 店家且 `group_id` 为空 → **仅 `group_id` 为空的 `PLAYER`**（**不得返回全部**——无组不是通配符）。
     *
     * 排序由 {@link UserRepository} 的方法名钉住（`created_at` 倒序、`user_id` 升序），本方法不再排序：
     * 「同一份数据两次请求顺序一致」是接口契约的一部分。
     */
    @Transactional(readOnly = true)
    public List<UserEntity> listPlayersOfCallerGroup(String callerId) {
        UserEntity caller = requireById(callerId);
        if (Roles.ADMIN.equals(caller.getUserType())) {
            return repository.findByUserTypeOrderByCreatedAtDescUserIdAsc(Roles.PLAYER);
        }
        String groupId = blankToNull(caller.getGroupId());
        if (groupId == null) {
            return repository.findByUserTypeAndGroupIdIsNullOrderByCreatedAtDescUserIdAsc(Roles.PLAYER);
        }
        return repository.findByUserTypeAndGroupIdOrderByCreatedAtDescUserIdAsc(Roles.PLAYER, groupId);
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

    // ---------- 改资料（2026-10-26 批次 41，契约 §48 / 待办 D68）----------

    /**
     * 资料修改的三个长度上限（契约 §48.2，应用层校验第 64 条）。
     *
     * ⚠️ 判的是 **trim 后**的长度：这些数字**不能**搬到 DTO 上用 `@Size` ——
     * `@Size` 判原始值，会把「100 个字 + 尾随空格」这种 trim 后合法的输入判成 400，
     * 与契约「trim 后 1~100 / ≤500 / ≤1000」不一致（Lead 2026-10-26 口径订正）。
     */
    private static final int NICKNAME_MAX_LENGTH = 100;
    private static final int AVATAR_URL_MAX_LENGTH = 500;
    private static final int INTRO_MAX_LENGTH = 1000;

    /**
     * 改自己的资料：**只写 `nickname` / `avatar_url` / `intro` 三列（以及有改动时的 `updated_at`）**。
     *
     * 逐字段口径（§48.2，应用层校验第 64 条；**长度一律按 `trim` 后判**）：
     * - **`null` / 缺省 = 不改这一项**（这就是「部分更新」的全部含义，没有别的开关）；
     * - `nickname`：先 trim；trim 后为空 → `40000`（**昵称不可清空**）；
     *   trim 后长度不在 1~100 → `40000`；否则落 trim 后的值；
     * - `avatarUrl`：先 trim；trim 后为空 → **落 `NULL`**（「清空」的唯一写法）；
     *   trim 后长度 > 500 → `40000`；否则落 trim 后的值；
     * - `intro`：先 trim；trim 后为空 → **落 `NULL`**；trim 后长度 > 1000 → `40000`；否则落 trim 后的值。
     *
     * 为什么长度判据放在这里而不是 DTO 的 `@Size`：`@Size` 判**原始值**，
     * 「100 个字 + 尾随空格」会被它拒掉，而契约写的是 trim 后 1~100 —— 两个判据只能留一个，
     * 留契约的那个（`UpdateProfileRequest` 因此一个约束注解都没挂）。
     *
     * **刻意不碰**：`login_name` / `user_type` / `status` / `phone` / `group_id` / `token_version`。
     * 改资料**不是安全事件**：令牌不失效（与改密 / 禁用那条 `token_version + 1` 相反，§48.2）。
     * 令牌里的 `nickname` claim 也不回溯 —— 以本方法返回的实体 / `GET /api/users/me` 为准。
     *
     * 改谁**只由入参 `userId` 决定**：控制器传 {@link com.flyfish.prd.security.CurrentUser#id()}，
     * 路径里根本没有用户 ID，所以「改别人的资料」这件事在形式上不存在。
     *
     * 幂等（§48.2）：同一请求体重放结果相同——三个字段只写被给的那几项，失败（`40000`）时
     * 一行都不写（事务回滚），不会出现「报错了却已经改了」。
     */
    @Transactional
    public UserEntity updateProfile(String userId, UserDtos.UpdateProfileRequest request) {
        UserEntity user = requireById(userId);

        boolean touched = false;
        if (request.nickname() != null) {
            String nickname = request.nickname().trim();
            if (nickname.isEmpty()) {
                throw new BizException(ErrorCode.PARAM_INVALID, "昵称不能为空");
            }
            if (nickname.length() > NICKNAME_MAX_LENGTH) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "昵称长度 1~" + NICKNAME_MAX_LENGTH + "（当前 " + nickname.length() + " 个字符）");
            }
            user.setNickname(nickname);
            touched = true;
        }
        if (request.avatarUrl() != null) {
            String avatarUrl = request.avatarUrl().trim();
            if (avatarUrl.length() > AVATAR_URL_MAX_LENGTH) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "头像地址长度超限（≤ " + AVATAR_URL_MAX_LENGTH + "，当前 " + avatarUrl.length() + " 个字符）");
            }
            user.setAvatarUrl(avatarUrl.isEmpty() ? null : avatarUrl);
            touched = true;
        }
        if (request.intro() != null) {
            String intro = request.intro().trim();
            if (intro.length() > INTRO_MAX_LENGTH) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "个人简介长度超限（≤ " + INTRO_MAX_LENGTH + "，当前 " + intro.length() + " 个字符）");
            }
            user.setIntro(intro.isEmpty() ? null : intro);
            touched = true;
        }
        // 一个字段都没给（空 body / 全 null）= 纯读：什么都不写，连 updated_at 也不动
        // （那一列的口径是「资料最后修改时间」，没有修改就不该改它）。
        if (touched) {
            user.setUpdatedAt(LocalDateTime.now());
        }
        return user;
    }
}
