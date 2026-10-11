package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 契约 §12.1：管理员账号管理（查看 / 筛选店家与玩家、对店家启用禁用）+ **令牌吊销**。
 *
 * 这一批最核心的判据是最后一个用例里带 ★ 的那几条：**管理员禁用之后，
 * 店家手里"已经签发"的令牌下一次请求就必须失效**。无状态令牌本身做不到这件事，
 * 靠的是 `T_USER.token_version` 与令牌里的 `ver` 比对。
 */
class AdminUserFlowTest extends AbstractApiTest {

    private static List<String> logins(List<Map<String, Object>> rows) {
        return rows.stream().map(r -> String.valueOf(r.get("loginName"))).toList();
    }

    private static List<String> types(List<Map<String, Object>> rows) {
        return rows.stream().map(r -> String.valueOf(r.get("userType"))).distinct().toList();
    }

    @Test
    void 管理员能列出店家与玩家但列表不含管理员() {
        String adminToken = createUserAndLogin("adm" + suffix, Roles.ADMIN);
        String shopLogin = "shop" + suffix;
        userService.createShop(shopLogin, DEFAULT_PASSWORD, "店" + suffix, null);
        String playerLogin = "ply" + suffix;
        userService.createUser(playerLogin, DEFAULT_PASSWORD, "玩" + suffix, Roles.PLAYER);

        ResponseEntity<Map> all = get("/api/admin/users", adminToken);
        assertThat(all.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(logins(dataList(all))).contains(shopLogin, playerLogin);
        // ★ 管理员之间互不管：自己不在列表里
        assertThat(logins(dataList(all))).doesNotContain("adm" + suffix);

        List<Map<String, Object>> shops = dataList(get("/api/admin/users?userType=SHOP", adminToken));
        assertThat(logins(shops)).contains(shopLogin);
        assertThat(types(shops)).containsExactly(Roles.SHOP);

        List<Map<String, Object>> players = dataList(get("/api/admin/users?userType=PLAYER", adminToken));
        assertThat(logins(players)).contains(playerLogin);
        assertThat(types(players)).containsExactly(Roles.PLAYER);

        // keyword 同时匹配登录名与昵称
        assertThat(logins(dataList(get("/api/admin/users?keyword=" + shopLogin, adminToken))))
                .containsExactly(shopLogin);
        assertThat(logins(dataList(get("/api/admin/users?keyword=玩" + suffix, adminToken))))
                .containsExactly(playerLogin);
        assertThat(dataList(get("/api/admin/users?keyword=zzz" + suffix, adminToken))).isEmpty();

        // 非法类型：管理员不是"可管理对象"
        ResponseEntity<Map> bad = get("/api/admin/users?userType=ADMIN", adminToken);
        assertThat(bad.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(bad.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    @Test
    void 查看账号_管理员与不存在的账号都当不存在_且响应不含密码() {
        String adminToken = createUserAndLogin("adm" + suffix, Roles.ADMIN);
        String shopLogin = "shop" + suffix;
        UserEntity shop = userService.createShop(shopLogin, DEFAULT_PASSWORD, "店" + suffix, null);
        String playerLogin = "ply" + suffix;
        UserEntity player = userService.createUser(playerLogin, DEFAULT_PASSWORD, "玩" + suffix, Roles.PLAYER);

        ResponseEntity<Map> shopResp = get("/api/admin/users/" + shop.getUserId(), adminToken);
        assertThat(shopResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(shopResp).get("loginName")).isEqualTo(shopLogin);
        // ★ 出参永远不许出现密码相关字段
        assertThat(data(shopResp)).doesNotContainKeys("password", "passwordHash", "password_hash");

        assertThat(data(get("/api/admin/users/" + player.getUserId(), adminToken)).get("userType"))
                .isEqualTo(Roles.PLAYER);

        // 管理员账号不在管理范围内 → 按"不可见即不存在"返回 404
        String adminId = String.valueOf(data(
                post("/api/auth/login", Map.of("loginName", "adm" + suffix, "password", DEFAULT_PASSWORD), null))
                .get("userId"));
        ResponseEntity<Map> adminAsTarget = get("/api/admin/users/" + adminId, adminToken);
        assertThat(adminAsTarget.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(adminAsTarget.getBody().get("code")).isEqualTo(ErrorCode.NOT_FOUND.code());

        ResponseEntity<Map> missing = get("/api/admin/users/nope" + suffix, adminToken);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missing.getBody().get("code")).isEqualTo(ErrorCode.NOT_FOUND.code());
    }

    @Test
    void 玩家只读_启用或禁用玩家都被拒() {
        String adminToken = createUserAndLogin("adm" + suffix, Roles.ADMIN);
        UserEntity player = userService.createUser("ply" + suffix, DEFAULT_PASSWORD, "玩" + suffix, Roles.PLAYER);

        ResponseEntity<Map> enable = post("/api/admin/users/" + player.getUserId() + "/enable", Map.of(), adminToken);
        assertThat(enable.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(enable.getBody().get("code")).isEqualTo(ErrorCode.ADMIN_PLAYER_READONLY.code());

        ResponseEntity<Map> disable = post("/api/admin/users/" + player.getUserId() + "/disable", Map.of(), adminToken);
        assertThat(disable.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(disable.getBody().get("code")).isEqualTo(ErrorCode.ADMIN_PLAYER_READONLY.code());

        // 玩家状态一个字都没变
        assertThat(jdbc.queryForObject(
                "select status from t_user where user_id = ?", String.class, player.getUserId()))
                .isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject(
                "select token_version from t_user where user_id = ?", Integer.class, player.getUserId()))
                .isZero();
    }

    @Test
    void 非管理员调用账号管理一律403() {
        String shopToken = createShopAndLogin("shop" + suffix);
        String playerToken = createUserAndLogin("ply" + suffix, Roles.PLAYER);

        for (String token : List.of(shopToken, playerToken)) {
            for (String path : List.of("/api/admin/users", "/api/admin/users/whatever")) {
                ResponseEntity<Map> resp = get(path, token);
                assertThat(resp.getStatusCode()).as("非管理员访问 %s", path).isEqualTo(HttpStatus.FORBIDDEN);
                assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());
            }
            ResponseEntity<Map> enable = post("/api/admin/users/whatever/enable", Map.of(), token);
            assertThat(enable.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(enable.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());
        }
    }

    @Test
    void 禁用店家后旧令牌立刻失效_且不能再登录_启用后恢复() {
        String adminToken = createUserAndLogin("adm" + suffix, Roles.ADMIN);
        String shopLogin = "shop" + suffix;
        UserEntity shop = userService.createShop(shopLogin, DEFAULT_PASSWORD, "店" + suffix, null);
        String shopToken = login(shopLogin, DEFAULT_PASSWORD);

        // 前置：这张令牌现在是好用的
        assertThat(get("/api/npc-characters", shopToken).getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> disabled =
                post("/api/admin/users/" + shop.getUserId() + "/disable", Map.of(), adminToken);
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(disabled).get("status")).isEqualTo("DISABLED");

        // ★ 核心判据：**手里已有的令牌**下一次请求就失效（不是"等它 12 小时后过期"）
        ResponseEntity<Map> withOldToken = get("/api/npc-characters", shopToken);
        assertThat(withOldToken.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(withOldToken.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());

        // ★ 也不能再登录（登录时校验状态）
        ResponseEntity<Map> relogin = post("/api/auth/login",
                Map.of("loginName", shopLogin, "password", DEFAULT_PASSWORD), null);
        assertThat(relogin.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(relogin.getBody().get("code")).isEqualTo(ErrorCode.USER_DISABLED.code());

        // 令牌版本确实 +1 了（版本号是"立刻失效"的机制，不是副作用）
        assertThat(jdbc.queryForObject(
                "select token_version from t_user where user_id = ?", Integer.class, shop.getUserId()))
                .isEqualTo(1);

        // 启用回来 → 能重新登录、新令牌好用
        ResponseEntity<Map> enabled =
                post("/api/admin/users/" + shop.getUserId() + "/enable", Map.of(), adminToken);
        assertThat(enabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(enabled).get("status")).isEqualTo("ACTIVE");

        String freshToken = login(shopLogin, DEFAULT_PASSWORD);
        assertThat(get("/api/npc-characters", freshToken).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void 重新登录后新旧令牌的版本号一致_禁用一次只影响一次签发() {
        String adminToken = createUserAndLogin("adm" + suffix, Roles.ADMIN);
        String shopLogin = "shop" + suffix;
        UserEntity shop = userService.createShop(shopLogin, DEFAULT_PASSWORD, "店" + suffix, null);

        // 禁用 → 启用 → 再登录：此时库里版本已 =1，新令牌带的也是 1，所以可用
        post("/api/admin/users/" + shop.getUserId() + "/disable", Map.of(), adminToken);
        post("/api/admin/users/" + shop.getUserId() + "/enable", Map.of(), adminToken);
        String token = login(shopLogin, DEFAULT_PASSWORD);
        assertThat(get("/api/npc-characters", token).getStatusCode()).isEqualTo(HttpStatus.OK);

        // 再禁用一次 → 版本变 2，刚签发的令牌也立刻失效
        post("/api/admin/users/" + shop.getUserId() + "/disable", Map.of(), adminToken);
        assertThat(get("/api/npc-characters", token).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
}
