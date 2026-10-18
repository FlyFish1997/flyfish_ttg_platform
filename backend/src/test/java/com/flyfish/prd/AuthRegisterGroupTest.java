package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 22（D40，契约 §29.3 / §29.8）：**注册与建店家必须选组**。
 *
 * 覆盖四条判据（每条都有正向与反向）：
 * - `groupId` 缺失 / 空白 → `40000`；
 * - 组不存在 → `40419`；
 * - 组已停用 → `40902`；
 * - 合法组 → 成功，且库里 `T_USER.group_id` 真的写进去了（不是只回了 200）。
 *
 * 为什么两个入口都测：注册（匿名、只产生玩家）与建店家（管理员）虽然共用
 * `UserService.createUser`，但**校验入口是两条**（`register` / `createShop`），
 * 只测一边的话另一边漏掉「必填」不会被发现。
 */
class AuthRegisterGroupTest extends AbstractApiTest {

    private static final String PLAYER_PASSWORD = "secret123";
    private static final String SHOP_PASSWORD = "Shop12345";

    // ---------- 注册 ----------

    @Test
    void registerWithoutGroupIsRejected() {
        // 缺字段 / 空串 / 纯空白，三种都是「没选组」→ 40000
        Map<String, Object> missing = new HashMap<>();
        missing.put("loginName", "it_arg_miss_" + suffix);
        missing.put("password", PLAYER_PASSWORD);

        Map<String, Object> empty = new HashMap<>(missing);
        empty.put("loginName", "it_arg_empty_" + suffix);
        empty.put("groupId", "");

        Map<String, Object> blank = new HashMap<>(missing);
        blank.put("loginName", "it_arg_blank_" + suffix);
        blank.put("groupId", "   ");

        for (Map<String, Object> body : List.of(missing, empty, blank)) {
            ResponseEntity<Map> resp = post("/api/auth/register", body, null);
            assertThat(resp.getStatusCode()).as("没选组必须被拒：%s", body).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
        }
    }

    @Test
    void registerWithUnknownGroupIsRejected() {
        ResponseEntity<Map> resp = post("/api/auth/register", Map.of(
                "loginName", "it_arg_ghost_" + suffix,
                "password", PLAYER_PASSWORD,
                "groupId", "it_no_such_group_" + suffix), null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.SHOP_GROUP_NOT_FOUND.code());
    }

    @Test
    void registerWithDisabledGroupIsRejected() {
        String adminToken = createAdmin("it_arg_dis_admin_");
        String groupId = createShopGroup(adminToken, "停用组_" + suffix);
        ResponseEntity<Map> disabled = post("/api/admin/shop-groups/" + groupId + "/disable", null, adminToken);
        assertThat(disabled.getStatusCode()).as("停用组应当成功（否则后续断言测不到停用分支）：%s", disabled.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(disabled).get("status")).isEqualTo("DISABLED");

        ResponseEntity<Map> resp = post("/api/auth/register", Map.of(
                "loginName", "it_arg_dis_" + suffix,
                "password", PLAYER_PASSWORD,
                "groupId", groupId), null);

        assertThat(resp.getStatusCode()).as("停用组不能注册：%s", resp.getBody())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());

        // 被拒的注册不得留下账号
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_user where login_name = ?",
                Integer.class, "it_arg_dis_" + suffix)).isZero();
    }

    @Test
    void registerWithEnabledGroupSucceedsAndGroupIsStored() {
        String adminToken = createAdmin("it_arg_ok_admin_");
        String groupName = "注册组_" + suffix;
        String groupId = createShopGroup(adminToken, groupName);

        ResponseEntity<Map> resp = post("/api/auth/register", Map.of(
                "loginName", "it_arg_ok_" + suffix,
                "password", PLAYER_PASSWORD,
                "nickname", "有组的玩家",
                "groupId", groupId), null);

        assertThat(resp.getStatusCode()).as("选了启用组应当注册成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        String userId = data(resp).get("userId").toString();

        // 落库检查：不是只回了 token
        assertThat(jdbc.queryForObject(
                "select group_id from public.t_user where user_id = ?", String.class, userId))
                .isEqualTo(groupId);

        // 管理员列表按组过滤能看到他，并且行上带 groupName
        List<Map<String, Object>> rows = dataList(get(
                "/api/admin/users?userType=PLAYER&groupId=" + groupId, adminToken));
        Map<String, Object> row = rows.stream()
                .filter(r -> userId.equals(r.get("userId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("按组过滤应当能看到刚注册的玩家"));
        assertThat(row.get("groupId")).isEqualTo(groupId);
        assertThat(row.get("groupName")).isEqualTo(groupName);
    }

    // ---------- 建店家 ----------

    @Test
    void createShopWithoutValidGroupIsRejected() {
        String adminToken = createAdmin("it_arg_shop_admin_");

        // 缺字段 → 40000
        ResponseEntity<Map> missing = post("/api/admin/shops", Map.of(
                "loginName", "it_arg_shop_miss_" + suffix,
                "password", SHOP_PASSWORD), adminToken);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(missing.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        // 组不存在 → 40419
        ResponseEntity<Map> unknown = post("/api/admin/shops", Map.of(
                "loginName", "it_arg_shop_ghost_" + suffix,
                "password", SHOP_PASSWORD,
                "groupId", "it_no_such_group_" + suffix), adminToken);
        assertThat(unknown.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(unknown.getBody().get("code")).isEqualTo(ErrorCode.SHOP_GROUP_NOT_FOUND.code());

        // 组停用 → 40902
        String disabledGroupId = createShopGroup(adminToken, "建店停用组_" + suffix);
        ResponseEntity<Map> disabledGroup = post(
                "/api/admin/shop-groups/" + disabledGroupId + "/disable", null, adminToken);
        assertThat(disabledGroup.getStatusCode()).as("停用组应当成功：%s", disabledGroup.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(disabledGroup).get("status")).isEqualTo("DISABLED");
        ResponseEntity<Map> disabled = post("/api/admin/shops", Map.of(
                "loginName", "it_arg_shop_dis_" + suffix,
                "password", SHOP_PASSWORD,
                "groupId", disabledGroupId), adminToken);
        assertThat(disabled.getStatusCode()).as("停用组不能建店：%s", disabled.getBody())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(disabled.getBody().get("code")).isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());

        // 三次被拒都不得留下账号（逐个按精确登录名查，别用 LIKE——本用例自己造的管理员
        // 登录名 `it_arg_shop_admin_<suffix>` 也会命中宽泛的 `it_arg_shop_%_<suffix>` 模式）
        for (String loginName : List.of(
                "it_arg_shop_miss_" + suffix,
                "it_arg_shop_ghost_" + suffix,
                "it_arg_shop_dis_" + suffix)) {
            assertThat(jdbc.queryForObject(
                    "select count(*) from public.t_user where login_name = ?",
                    Integer.class, loginName))
                    .as("被拒的建店家请求不得留下账号：%s", loginName)
                    .isZero();
        }
    }

    @Test
    void createShopWithEnabledGroupSucceedsAndGroupIsStored() {
        String adminToken = createAdmin("it_arg_shop_ok_admin_");
        String groupName = "建店组_" + suffix;
        String groupId = createShopGroup(adminToken, groupName);

        ResponseEntity<Map> resp = post("/api/admin/shops", Map.of(
                "loginName", "it_arg_shop_ok_" + suffix,
                "password", SHOP_PASSWORD,
                "nickname", "有组的店家",
                "groupId", groupId), adminToken);

        assertThat(resp.getStatusCode()).as("选了启用组应当建店成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        String userId = data(resp).get("userId").toString();
        assertThat(jdbc.queryForObject(
                "select group_id from public.t_user where user_id = ?", String.class, userId))
                .isEqualTo(groupId);

        // 店家能登录（组不影响登录链路）
        assertThat(login("it_arg_shop_ok_" + suffix, SHOP_PASSWORD)).isNotBlank();
    }

    // ---------- 辅助 ----------

    private String createAdmin(String loginPrefix) {
        return createUserAndLogin(loginPrefix + suffix, Roles.ADMIN);
    }
}
