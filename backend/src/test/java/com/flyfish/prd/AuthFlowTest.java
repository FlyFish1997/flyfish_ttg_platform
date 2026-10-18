package com.flyfish.prd;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.AdminBootstrap;
import com.flyfish.prd.user.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 身份链路的端到端测试。
 *
 * 为什么用**真实 HTTP**（RANDOM_PORT）而不是 MockMvc：要验的恰恰是**安全过滤器链**——
 * 401/403 的统一响应、令牌解析、权限映射，这些都在过滤器链上。
 * 用 MockMvc 得额外配置才能把这条链装进去，一旦配错，测试会绿着而真实请求是另一回事。
 *
 * 注意 Spring Boot 4 已经**移除了 TestRestTemplate**，所以这里直接用 {@link RestClient}。
 *
 * 登录名带随机后缀，保证**重复执行不冲突**（库文件在 target/ 下，不 clean 也不炸）。
 */
class AuthFlowTest extends AbstractApiTest {

    @Autowired
    private AdminBootstrap adminBootstrap;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Value("${app.bootstrap-admin.login-name}")
    private String adminLogin;

    /** 与 AdminBootstrap 用同一套取值逻辑：配了就用配的，没配就用默认密码。 */
    @Value("${app.bootstrap-admin.password:}")
    private String adminConfiguredPassword;

    @Value("${app.bootstrap-admin.default-password}")
    private String adminDefaultPassword;

    /** 批次 22：本类共用的启用分组（懒建，见 {@link #groupId()}）。 */
    private String registerGroupId;

    private String adminPassword() {
        return adminConfiguredPassword.isBlank() ? adminDefaultPassword : adminConfiguredPassword;
    }

    /**
     * 批次 22（D24 的后续：契约 §29.3）——注册与建店家**必须选组**。
     *
     * 这里**懒建**一个启用分组：只有真正调用 `register` / `admin/shops` 的用例才付
     * 「管理员登录 + 建组」的开销，纯登录 / 改密 / 权限类的用例不受影响。
     * 组名带随机后缀，共用同一个库也不会撞唯一索引。
     */
    private String groupId() {
        if (registerGroupId == null) {
            registerGroupId = createShopGroup(login(adminLogin, adminPassword()), "it_auth_group_" + suffix);
        }
        return registerGroupId;
    }

    /** 注册请求体（补上批次 22 必填的 `groupId`）。 */
    private Map<String, Object> registerBody(String loginName, String password) {
        Map<String, Object> body = new HashMap<>();
        body.put("loginName", loginName);
        body.put("password", password);
        body.put("groupId", groupId());
        return body;
    }

    private Map<String, Object> registerBody(String loginName, String password, String nickname) {
        Map<String, Object> body = registerBody(loginName, password);
        body.put("nickname", nickname);
        return body;
    }

    /** 建店家请求体（补上批次 22 必填的 `groupId`）。 */
    private Map<String, Object> shopBody(String loginName, String password) {
        Map<String, Object> body = new HashMap<>();
        body.put("loginName", loginName);
        body.put("password", password);
        body.put("groupId", groupId());
        return body;
    }

    // ---------- 注册 / 登录 / 我是谁 ----------

    @Test
    void registerThenLoginThenReadMe() {
        String login = "it_reg_" + suffix;

        ResponseEntity<Map> registered = post("/api/auth/register",
                registerBody(login, "secret123", "测试玩家"), null);
        assertThat(registered.getStatusCode()).isEqualTo(HttpStatus.OK);
        String token = data(registered).get("token").toString();
        assertThat(token).isNotBlank();

        ResponseEntity<Map> me = exchange(HttpMethod.GET, "/api/users/me", null, token);
        assertThat(me.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> profile = data(me);
        assertThat(profile.get("loginName")).isEqualTo(login);
        assertThat(profile.get("nickname")).isEqualTo("测试玩家");
        assertThat(profile.get("userType")).isEqualTo(Roles.PLAYER);
        // 出参里绝不能出现密码字段
        assertThat(profile).doesNotContainKey("passwordHash");
        assertThat(profile).doesNotContainKey("password");
    }

    @Test
    void loginWithCorrectPasswordIssuesToken() {
        String login = "it_login_" + suffix;
        post("/api/auth/register", registerBody(login, "secret123"), null);

        ResponseEntity<Map> login1 = post("/api/auth/login",
                Map.of("loginName", login, "password", "secret123"), null);

        assertThat(login1.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(login1).get("token").toString()).isNotBlank();
    }

    @Test
    void passwordIsStoredHashedNotPlain() {
        String login = "it_hash_" + suffix;
        post("/api/auth/register", registerBody(login, "secret123"), null);

        String stored = jdbc.queryForObject(
                "select password_hash from public.t_user where login_name = ?", String.class, login);

        assertThat(stored).isNotNull();
        assertThat(stored).isNotEqualTo("secret123");
        assertThat(stored).startsWith("$2");   // BCrypt 标识
    }

    // ---------- 否证：这些必须被拒 ----------

    @Test
    void wrongPasswordIsRejected() {
        String login = "it_badpw_" + suffix;
        post("/api/auth/register", registerBody(login, "secret123"), null);

        ResponseEntity<Map> resp = post("/api/auth/login",
                Map.of("loginName", login, "password", "WRONG"), null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.BAD_CREDENTIALS.code());
        assertThat(resp.getBody().get("data")).isNull();
    }

    /**
     * **账号不存在与密码错误必须长得一模一样**——否则这个接口就成了"某账号是否存在"的探测器。
     * 这条是安全性质，不是风格问题。
     */
    @Test
    void unknownAccountIsIndistinguishableFromWrongPassword() {
        String login = "it_none_" + suffix;
        post("/api/auth/register", registerBody(login, "secret123"), null);

        ResponseEntity<Map> wrongPw = post("/api/auth/login",
                Map.of("loginName", login, "password", "WRONG"), null);
        ResponseEntity<Map> noSuchUser = post("/api/auth/login",
                Map.of("loginName", "it_ghost_" + suffix, "password", "secret123"), null);

        assertThat(noSuchUser.getStatusCode()).isEqualTo(wrongPw.getStatusCode());
        assertThat(noSuchUser.getBody().get("code")).isEqualTo(wrongPw.getBody().get("code"));
        assertThat(noSuchUser.getBody().get("message")).isEqualTo(wrongPw.getBody().get("message"));
    }

    @Test
    void duplicateLoginNameIsRejected() {
        String login = "it_dup_" + suffix;
        post("/api/auth/register", registerBody(login, "secret123"), null);

        // 第二次也必须带合法 groupId：否则会先命中「groupId 必填 → 40000」，
        // 这条用例就测不到「登录名重复 → 409」了（批次 22 改坏过一次，故写明）。
        ResponseEntity<Map> again = post("/api/auth/register",
                registerBody(login, "secret123"), null);

        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(again.getBody().get("code")).isEqualTo(ErrorCode.LOGIN_NAME_TAKEN.code());
    }

    @Test
    void tooShortPasswordIsRejected() {
        ResponseEntity<Map> resp = post("/api/auth/register",
                registerBody("it_short_" + suffix, "123"), null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    /**
     * 密码强度策略（Q-49）：**9 ~ 13 位、必须同时含英文字母和数字、不得含特殊字符**。
     *
     * 每条子规则一个用例——只拿一个"非法密码"去测的话，删掉其中任何一条检查它都可能还是绿的。
     */
    @Test
    void passwordPolicyRejectsEachBrokenRule() {
        record Bad(String password, String why) {
        }
        List<Bad> invalid = List.of(
                new Bad("abc1234", "7 位，太短"),
                new Bad("abc12345", "8 位——「大于 8 位」意味着最少 9 位"),
                new Bad("abc12345678901", "14 位，超过 13 位"),
                new Bad("abcdefghi", "只有字母，没有数字"),
                new Bad("123456789", "只有数字，没有字母"),
                new Bad("abc123!@#", "含特殊字符"),
                new Bad("abc 123456", "含空格"));

        int i = 0;
        for (Bad bad : invalid) {
            ResponseEntity<Map> resp = post("/api/auth/register",
                    registerBody("it_pw" + (i++) + "_" + suffix, bad.password()), null);

            assertThat(resp.getStatusCode()).as("应被拒（%s）", bad.why()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(resp.getBody().get("code")).as("应被拒（%s）", bad.why())
                    .isEqualTo(ErrorCode.PARAM_INVALID.code());
        }
    }

    /** 边界：正好 9 位与正好 13 位都必须放行——否则规则就从「9~13」缩成了「10~12」。 */
    @Test
    void passwordPolicyAcceptsBothBoundaries() {
        for (String password : List.of("abcdefg12", "abcdefghijk12")) {
            ResponseEntity<Map> resp = post("/api/auth/register",
                    registerBody("it_pwok" + password.length() + "_" + suffix, password), null);

            assertThat(resp.getStatusCode()).as("应放行（%d 位）", password.length()).isEqualTo(HttpStatus.OK);
        }
    }

    /**
     * 登录**不套密码强度策略**：策略是"设置密码时"的规则。
     * 拿它卡登录会把"密码不合法"与"密码错误"搅成两种错，还会把历史密码挡在门外。
     * 所以一个"不合策略"的密码在登录时得到的应当是**凭据错误**，而不是参数错误。
     */
    @Test
    void loginDoesNotApplyPasswordPolicy() {
        ResponseEntity<Map> resp = post("/api/auth/login",
                Map.of("loginName", "it_ghost_" + suffix, "password", "123"), null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.BAD_CREDENTIALS.code());
    }

    /** 不带令牌访问受保护接口 → 401，且**响应形状与业务错误一致**（统一包装）。 */
    @Test
    void missingTokenIsUnauthorizedWithUnifiedShape() {
        ResponseEntity<Map> resp = exchange(HttpMethod.GET, "/api/users/me", null, null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
        assertThat(resp.getBody()).containsKeys("code", "message", "data");
    }

    @Test
    void garbageTokenIsUnauthorized() {
        ResponseEntity<Map> resp = exchange(HttpMethod.GET, "/api/users/me", null, "not-a-real-token");

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
    }

    // ---------- 改密与登出（批次 14，契约 §22.1 / 待办 D8） ----------

    /**
     * **核心判据（两步）**：改密成功后，用**改密前**的令牌再打一次需认证端点 → `40100`。
     *
     * 为什么必须"两步"：只断言改密接口返回 200，证明不了"旧令牌真的失效了"——
     * 而这正是「令牌主动吊销收尾」这项的全部意义（契约 §22.1）。
     */
    @Test
    void changePasswordInvalidatesOldToken() {
        String loginName = "it_cp_" + suffix;
        String oldPassword = DEFAULT_PASSWORD;
        String newPassword = "newsecret456";
        userService.createUser(loginName, oldPassword, loginName, Roles.PLAYER);
        String oldToken = login(loginName, oldPassword);

        // 前置：改密前这个令牌是好用的
        assertThat(exchange(HttpMethod.GET, "/api/users/me", null, oldToken).getStatusCode())
                .as("前置不成立：改密前令牌应当有效")
                .isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> changed = exchange(HttpMethod.POST, "/api/users/me/password",
                Map.of("oldPassword", oldPassword, "newPassword", newPassword), oldToken);
        assertThat(changed.getStatusCode()).as("body %s", changed.getBody()).isEqualTo(HttpStatus.OK);

        // 第一步：改密前的令牌立刻失效
        ResponseEntity<Map> afterOld = exchange(HttpMethod.GET, "/api/users/me", null, oldToken);
        assertThat(afterOld.getStatusCode())
                .as("改密后旧令牌必须立刻失效（版本闸 +1）：body %s", afterOld.getBody())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(afterOld.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());

        // 第二步：新密码能登录、旧密码不能
        assertThat(login(loginName, newPassword)).as("新密码应当能登录").isNotBlank();
        ResponseEntity<Map> withOldPassword = exchange(HttpMethod.POST, "/api/auth/login",
                Map.of("loginName", loginName, "password", oldPassword), null);
        assertThat(withOldPassword.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(withOldPassword.getBody().get("code")).isEqualTo(ErrorCode.BAD_CREDENTIALS.code());
    }

    /** 否证①：原密码错 → `40103`，**且密码没被改**（用旧密码仍能登录）。 */
    @Test
    void wrongOldPasswordIsRejectedAndPasswordUnchanged() {
        String loginName = "it_cpw_" + suffix;
        String token = createUserAndLogin(loginName, Roles.PLAYER);

        ResponseEntity<Map> resp = exchange(HttpMethod.POST, "/api/users/me/password",
                Map.of("oldPassword", "wrongpass123", "newPassword", "newsecret456"), token);

        assertThat(resp.getStatusCode()).as("body %s", resp.getBody()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.OLD_PASSWORD_WRONG.code());

        // 否证：不能"报错了却已经改了"
        assertThat(login(loginName, DEFAULT_PASSWORD)).as("原密码报错后，旧密码必须仍然可用").isNotBlank();
    }

    /** 否证②：新旧相同 → `40922`，**且令牌仍然有效**（不得把"没改"变成掉登录）。 */
    @Test
    void sameNewPasswordIsRejectedAndTokenStillValid() {
        String loginName = "it_cps_" + suffix;
        String token = createUserAndLogin(loginName, Roles.PLAYER);

        ResponseEntity<Map> resp = exchange(HttpMethod.POST, "/api/users/me/password",
                Map.of("oldPassword", DEFAULT_PASSWORD, "newPassword", DEFAULT_PASSWORD), token);

        assertThat(resp.getStatusCode()).as("body %s", resp.getBody()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.SAME_AS_OLD_PASSWORD.code());

        assertThat(exchange(HttpMethod.GET, "/api/users/me", null, token).getStatusCode())
                .as("被拒的改密不得消耗令牌版本号")
                .isEqualTo(HttpStatus.OK);
    }

    /** 否证③：新密码不满足强度策略 → `40000`，且 message 带字段名。 */
    @Test
    void weakNewPasswordIsRejected() {
        String loginName = "it_cpk_" + suffix;
        String token = createUserAndLogin(loginName, Roles.PLAYER);

        ResponseEntity<Map> resp = exchange(HttpMethod.POST, "/api/users/me/password",
                Map.of("oldPassword", DEFAULT_PASSWORD, "newPassword", "short"), token);

        assertThat(resp.getStatusCode()).as("body %s", resp.getBody()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
        assertThat(resp.getBody().get("message").toString()).contains("newPassword");
    }

    /** 否证④：没带令牌改密 → `40100`（新端点不属于 `permitAll`）。 */
    @Test
    void changePasswordRequiresToken() {
        ResponseEntity<Map> resp = exchange(HttpMethod.POST, "/api/users/me/password",
                Map.of("oldPassword", DEFAULT_PASSWORD, "newPassword", "newsecret456"), null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
    }

    /** 登出后同一令牌立刻失效（核心判据）。 */
    @Test
    void logoutInvalidatesSameToken() {
        String loginName = "it_lo_" + suffix;
        String token = createUserAndLogin(loginName, Roles.PLAYER);

        ResponseEntity<Map> resp = exchange(HttpMethod.POST, "/api/auth/logout", null, token);
        assertThat(resp.getStatusCode()).as("body %s", resp.getBody()).isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> after = exchange(HttpMethod.GET, "/api/users/me", null, token);
        assertThat(after.getStatusCode()).as("登出后同一令牌必须失效：body %s", after.getBody())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(after.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
    }

    /** 否证⑤：无效令牌登出 → 同样 `40100`（幂等；前端把 401 也当登出成功）。 */
    @Test
    void logoutWithGarbageTokenIsUnauthorized() {
        ResponseEntity<Map> resp = exchange(HttpMethod.POST, "/api/auth/logout", null, "not-a-real-token");

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
    }

    /** 否证⑥：改密 / 登出**不得**影响别的账号的令牌（版本闸是账号级的）。 */
    @Test
    void changingOneAccountDoesNotAffectAnother() {
        String loginA = "it_iso_a_" + suffix;
        String loginB = "it_iso_b_" + suffix;
        String tokenA = createUserAndLogin(loginA, Roles.PLAYER);
        String tokenB = createUserAndLogin(loginB, Roles.PLAYER);

        ResponseEntity<Map> resp = exchange(HttpMethod.POST, "/api/users/me/password",
                Map.of("oldPassword", DEFAULT_PASSWORD, "newPassword", "newsecret456"), tokenA);
        assertThat(resp.getStatusCode()).as("body %s", resp.getBody()).isEqualTo(HttpStatus.OK);

        assertThat(exchange(HttpMethod.GET, "/api/users/me", null, tokenB).getStatusCode())
                .as("别的账号的令牌不得被连累")
                .isEqualTo(HttpStatus.OK);
    }

    // ---------- 方法级权限 + 「管理员是特殊的店家」 ----------

    @Test
    void playerTokenCannotReachShopOnlyEndpoint() {
        String token = createUserAndLogin("it_player_" + suffix, Roles.PLAYER);

        ResponseEntity<Map> resp = exchange(HttpMethod.GET, "/api/_probe/shop-only", null, token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());
    }

    @Test
    void shopTokenReachesShopOnlyEndpoint() {
        String token = createUserAndLogin("it_shop_" + suffix, Roles.SHOP);

        ResponseEntity<Map> resp = exchange(HttpMethod.GET, "/api/_probe/shop-only", null, token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /**
     * **跨表决策 24：管理员是特殊的店家。**
     * 凡是「必须是店家」的地方，管理员同样放行——这条一旦被写成 {@code hasRole('SHOP')}，本用例会红。
     */
    @Test
    void adminAlsoReachesShopOnlyEndpoint() {
        String token = createUserAndLogin("it_admin_" + suffix, Roles.ADMIN);

        ResponseEntity<Map> resp = exchange(HttpMethod.GET, "/api/_probe/shop-only", null, token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    // ---------- 预设管理员 + 店家账号（Q-48） ----------

    /** 预设管理员账号由启动引导创建，可以直接登录。 */
    @Test
    void bootstrapAdminCanLogin() {
        ResponseEntity<Map> resp = post("/api/auth/login",
                Map.of("loginName", adminLogin, "password", adminPassword()), null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("userType")).isEqualTo(Roles.ADMIN);
    }

    /**
     * **引导"不存在才创建"，绝不覆盖。**
     *
     * 改掉密码后再跑一次引导，新密码必须仍然可登录——否则管理员改过的密码
     * 会在下次重启时被配置里的默认值冲回去（与字典种子同一条纪律）。
     */
    @Test
    void bootstrapDoesNotOverwriteExistingAdmin() {
        String originalHash = jdbc.queryForObject(
                "select password_hash from public.t_user where login_name = ?", String.class, adminLogin);

        try {
            String changed = "Changed1234";
            jdbc.update("update public.t_user set password_hash = ? where login_name = ?",
                    passwordEncoder.encode(changed), adminLogin);

            adminBootstrap.run(null);   // 再跑一次引导

            ResponseEntity<Map> resp = post("/api/auth/login",
                    Map.of("loginName", adminLogin, "password", changed), null);
            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        } finally {
            // 上下文在同类各用例间共享，改过的密码必须还原，否则会污染其它用例
            jdbc.update("update public.t_user set password_hash = ? where login_name = ?", originalHash, adminLogin);
        }
    }

    /** 管理员建店家账号 → 店家能登录，且类型是 SHOP。 */
    @Test
    void adminCreatesShopAndShopCanLogin() {
        String adminToken = login(adminLogin, adminPassword());
        String shopLogin = "it_shopacc_" + suffix;

        Map<String, Object> body = shopBody(shopLogin, "Shop12345");
        body.put("nickname", "测试店家");
        body.put("phone", "13800000000");
        ResponseEntity<Map> created = exchange(HttpMethod.POST, "/api/admin/shops", body, adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(created).get("userType")).isEqualTo(Roles.SHOP);

        // 批次 22（契约 §29.3）：建店家时选的组必须真的落库
        assertThat(jdbc.queryForObject(
                "select group_id from public.t_user where login_name = ?", String.class, shopLogin))
                .as("建店家必须写入所选分组").isEqualTo(groupId());

        ResponseEntity<Map> loginResp = post("/api/auth/login",
                Map.of("loginName", shopLogin, "password", "Shop12345"), null);
        assertThat(loginResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(loginResp).get("userType")).isEqualTo(Roles.SHOP);
    }

    /** **只有管理员**能建店家账号——店家自己也不行，玩家更不行。 */
    @Test
    void onlyAdminCanCreateShop() {
        String playerToken = createUserAndLogin("it_p_" + suffix, Roles.PLAYER);
        String shopToken = createUserAndLogin("it_s_" + suffix, Roles.SHOP);

        for (String token : List.of(playerToken, shopToken)) {
            ResponseEntity<Map> resp = exchange(HttpMethod.POST, "/api/admin/shops",
                    Map.of("loginName", "it_nope_" + suffix, "password", "Nope12345"), token);
            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());
        }
    }

    /** 建店家账号也要守密码强度策略——管理员不能成为绕过策略的后门。 */
    @Test
    void createShopAlsoEnforcesPasswordPolicy() {
        String adminToken = login(adminLogin, adminPassword());

        // 带上合法 groupId，确保被拒的唯一原因是密码策略（批次 22 起组是必填项）
        ResponseEntity<Map> resp = exchange(HttpMethod.POST, "/api/admin/shops",
                shopBody("it_weakshop_" + suffix, "abc"), adminToken);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
        assertThat(String.valueOf(resp.getBody().get("message"))).contains("password");
    }

    /**
     * **手机号登录撤回后，这条既有口径完好无损**：一个手机号仍可绑多个账号。
     * 它同时也证明「撤回」没有被顺手扩大成"把 phone 也一起改了"。
     */
    @Test
    void onePhoneCanStillBindMultipleAccounts() {
        String adminToken = login(adminLogin, adminPassword());
        String phone = "139" + suffix.replaceAll("[^0-9]", "0");

        for (int i = 0; i < 2; i++) {
            Map<String, Object> body = shopBody("it_share" + i + "_" + suffix, "Shop12345");
            body.put("phone", phone);
            ResponseEntity<Map> resp = exchange(HttpMethod.POST, "/api/admin/shops", body, adminToken);
            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        }

        Integer bound = jdbc.queryForObject(
                "select count(*) from public.t_user where phone = ?", Integer.class, phone);
        assertThat(bound).isEqualTo(2);
    }

    // ---------- 辅助 ----------
    // 发请求 / 读响应 / 造身份这些方法已抽到 AbstractApiTest（所有端到端测试共用）

    /**
     * 只为测试存在的一个「店家专用」接口。
     *
     * 刻意**不放进生产代码**：生产里为测试加一个端点，早晚会被人当成真接口用。
     * 这里用嵌套的 {@code @TestConfiguration}，Spring Boot 会自动捡起来。
     */
    @TestConfiguration
    static class ProbeConfig {
        @Bean
        ProbeController probeController() {
            return new ProbeController();
        }
    }

    @RestController
    static class ProbeController {
        @GetMapping("/api/_probe/shop-only")
        @PreAuthorize(Roles.SHOP_OR_ADMIN)
        public ApiResponse<String> shopOnly() {
            return ApiResponse.ok("ok");
        }
    }
}
