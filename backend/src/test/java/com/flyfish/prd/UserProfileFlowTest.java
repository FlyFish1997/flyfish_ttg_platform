package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.sql.Timestamp;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 用户资料修改（批次 41，契约 **§48** / 待办 **D68**）：`PUT /api/users/me` 的端到端判据。
 *
 * 为什么用**真实 HTTP**（与其它 *FlowTest 一样）：这条端点要验的正是「改谁只认令牌」——
 * 路径里没有用户 ID、未登录必须 `401/40100`、改完**令牌不失效**。这些都挂在安全过滤器链上，
 * MockMvc 里配错了会出现「测试绿着、真实请求是另一回事」。
 *
 * 判据分两类，缺一不可：
 * 1. **正控**：三字段全改 / 只改一项 / 上界本身放行 / 空串清空 → 响应与库内真值都一致；
 * 2. **否证**：昵称清空、逐字段超长、未登录 → 被拒**且资料一个字没变**（不能"报错了却已经改了"）。
 *
 * 应用层校验第 64 条的完整口径见 {@code docs/表设计总览.md}，接口口径见契约 §48.2。
 */
class UserProfileFlowTest extends AbstractApiTest {

    // ---------- 辅助 ----------

    /** 按登录名取主键（后面所有库内断言都按主键查，不看登录名，避免"改错了行"时假绿）。 */
    private String userIdOf(String loginName) {
        return jdbc.queryForObject(
                "select user_id from public.t_user where login_name = ?", String.class, loginName);
    }

    /**
     * 一次读出本用例关心的全部库内真值。
     *
     * 用 `rs.getString("列名")` 而不是 `jdbc.queryForMap`：H2 把未加引号的标识符折成大写，
     * queryForMap 的键名大小写依驱动而定，按列名取向大小写不敏感，稳定。
     */
    private Map<String, Object> storedProfile(String userId) {
        return jdbc.queryForObject(
                "select login_name, user_type, nickname, phone, avatar_url, intro, status,"
                        + " token_version, created_at, updated_at, group_id"
                        + " from public.t_user where user_id = ?",
                (rs, rowNum) -> {
                    Map<String, Object> row = new HashMap<>();
                    row.put("loginName", rs.getString("login_name"));
                    row.put("userType", rs.getString("user_type"));
                    row.put("nickname", rs.getString("nickname"));
                    row.put("phone", rs.getString("phone"));
                    row.put("avatarUrl", rs.getString("avatar_url"));
                    row.put("intro", rs.getString("intro"));
                    row.put("status", rs.getString("status"));
                    row.put("tokenVersion", rs.getInt("token_version"));
                    row.put("createdAt", rs.getTimestamp("created_at"));
                    row.put("updatedAt", rs.getTimestamp("updated_at"));
                    row.put("groupId", rs.getString("group_id"));
                    return row;
                },
                userId);
    }

    /** 三字段请求体；**显式传 `null` 的项也会被序列化成 `null`**（Map 允许 null 值）。 */
    private static Map<String, Object> profileBody(String nickname, String avatarUrl, String intro) {
        Map<String, Object> body = new HashMap<>();
        body.put("nickname", nickname);
        body.put("avatarUrl", avatarUrl);
        body.put("intro", intro);
        return body;
    }

    private static Map<String, Object> only(String field, Object value) {
        Map<String, Object> body = new HashMap<>();
        body.put(field, value);
        return body;
    }

    private void assertNoData(ResponseEntity<Map> resp) {
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().get("data")).as("错误响应不应带 data").isNull();
    }

    // ---------- ① 正控：三字段全改，响应 / 库内一致 ----------

    @Test
    void updateAllThreeFieldsPersistsAndEchoesProfile() {
        String login = "it_pf_all_" + suffix;
        String token = createUserAndLogin(login, Roles.PLAYER);
        String userId = userIdOf(login);
        Timestamp updatedAtBefore = (Timestamp) storedProfile(userId).get("updatedAt");

        ResponseEntity<Map> resp = put("/api/users/me",
                profileBody("批次41新昵称", "https://example.com/a.png", "这是我的个人简介"), token);

        assertThat(resp.getStatusCode()).as("body %s", resp.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody().get("code")).isEqualTo(0);
        Map<String, Object> profile = data(resp);
        assertThat(profile.get("userId")).isEqualTo(userId);
        assertThat(profile.get("nickname")).isEqualTo("批次41新昵称");
        assertThat(profile.get("avatarUrl")).isEqualTo("https://example.com/a.png");
        assertThat(profile.get("intro")).isEqualTo("这是我的个人简介");
        // 响应形状 = GET /api/users/me（§48.2：11 字段，且永远不含密码类字段）
        assertThat(profile).hasSize(11);
        assertThat(profile).doesNotContainKey("passwordHash");

        Map<String, Object> stored = storedProfile(userId);
        assertThat(stored.get("nickname")).isEqualTo("批次41新昵称");
        assertThat(stored.get("avatarUrl")).isEqualTo("https://example.com/a.png");
        assertThat(stored.get("intro")).isEqualTo("这是我的个人简介");
        assertThat((Timestamp) stored.get("updatedAt"))
                .as("写资料必须落 updated_at（DDL 注释：资料最后修改时间）")
                .isNotEqualTo(updatedAtBefore);
        assertThat((Timestamp) stored.get("updatedAt"))
                .isAfter((Timestamp) stored.get("createdAt"));
        assertThat(stored.get("tokenVersion")).as("改资料不动令牌版本").isEqualTo(0);
    }

    // ---------- ② 部分更新：没给的字段一个字都不改 ----------

    @Test
    void partialUpdateLeavesOtherProfileFieldsUntouched() {
        String login = "it_pf_part_" + suffix;
        String token = createUserAndLogin(login, Roles.PLAYER);
        String userId = userIdOf(login);

        // 前置：先把头像 / 简介写成非空，否则「没被清掉」与「本来就是 null」分不清（会假绿）
        assertThat(put("/api/users/me",
                profileBody("旧昵称", "https://example.com/old.png", "旧简介"), token).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        // 只给昵称：头像 / 简介必须原样保留
        ResponseEntity<Map> onlyNickname = put("/api/users/me", only("nickname", "只改昵称"), token);
        assertThat(onlyNickname.getStatusCode()).as("body %s", onlyNickname.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> profile = data(onlyNickname);
        assertThat(profile.get("nickname")).isEqualTo("只改昵称");
        assertThat(profile.get("avatarUrl")).isEqualTo("https://example.com/old.png");
        assertThat(profile.get("intro")).isEqualTo("旧简介");

        // 空 body（三个字段都缺省）= 什么都不改，仍 200
        ResponseEntity<Map> empty = put("/api/users/me", new HashMap<>(), token);
        assertThat(empty.getStatusCode()).as("body %s", empty.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(empty).get("nickname")).isEqualTo("只改昵称");

        // 显式 null 也 = 不改（与「空串 = 清空」是两回事，§48.2）
        ResponseEntity<Map> explicitNull = put("/api/users/me",
                only("avatarUrl", null), token);
        assertThat(explicitNull.getStatusCode()).as("body %s", explicitNull.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(explicitNull).get("avatarUrl")).isEqualTo("https://example.com/old.png");
        assertThat(storedProfile(userId).get("intro")).isEqualTo("旧简介");
    }

    // ---------- ③ 否证：昵称全空格 / 空串 → 40000，且资料不变 ----------

    @Test
    void blankNicknameIsRejectedAndProfileUnchanged() {
        String login = "it_pf_blank_" + suffix;
        String token = createUserAndLogin(login, Roles.PLAYER);
        String userId = userIdOf(login);

        assertThat(put("/api/users/me",
                profileBody("可保留的昵称", "https://example.com/keep.png", "可保留的简介"), token).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> before = storedProfile(userId);

        for (String blank : List.of("", "   ", "\t\n ")) {
            ResponseEntity<Map> resp = put("/api/users/me", profileBody(blank, null, null), token);

            assertThat(resp.getStatusCode()).as("昵称 %s 应被拒：body %s", blank, resp.getBody())
                    .isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
            assertThat(String.valueOf(resp.getBody().get("message")))
                    .as("40000 的 message 要是可核对的人话（§48.2：昵称不可清空）")
                    .contains("昵称不能为空");
            assertNoData(resp);
        }

        Map<String, Object> after = storedProfile(userId);
        assertThat(after.get("nickname")).as("被拒的请求不得改动昵称").isEqualTo("可保留的昵称");
        assertThat(after.get("avatarUrl")).isEqualTo("https://example.com/keep.png");
        assertThat(after.get("intro")).isEqualTo("可保留的简介");
        assertThat(after.get("updatedAt")).as("整条请求回滚了，updated_at 不该被写").isEqualTo(before.get("updatedAt"));
    }

    // ---------- ④ 逐字段上限：101 / 501 / 1001 被拒，上界本身放行 ----------

    @Test
    void fieldLengthUpperBoundsAreRejected() {
        String login = "it_pf_len_" + suffix;
        String token = createUserAndLogin(login, Roles.PLAYER);
        String userId = userIdOf(login);

        record TooLong(String field, Object value, String messagePart) {
        }
        List<TooLong> tooLong = List.of(
                new TooLong("nickname", "n".repeat(101), "昵称长度"),
                new TooLong("avatarUrl", "a".repeat(501), "头像地址长度超限"),
                new TooLong("intro", "i".repeat(1001), "简介长度超限"));

        for (TooLong bad : tooLong) {
            ResponseEntity<Map> resp = put("/api/users/me", only(bad.field(), bad.value()), token);

            assertThat(resp.getStatusCode()).as("%s 超长应被拒：body %s", bad.field(), resp.getBody())
                    .isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
            assertThat(String.valueOf(resp.getBody().get("message")))
                    .as("40000 的 message 要是可核对的人话（指出哪一项超限）")
                    .contains(bad.messagePart());
        }
        // 全被拒 → 一个字段都没落库
        Map<String, Object> afterRejects = storedProfile(userId);
        assertThat(afterRejects.get("nickname")).isEqualTo(login);
        assertThat(afterRejects.get("avatarUrl")).isNull();
        assertThat(afterRejects.get("intro")).isNull();

        // 边界本身必须放行（否则规则就从「≤ 100」缩成了「≤ 99」）
        ResponseEntity<Map> boundary = put("/api/users/me",
                profileBody("n".repeat(100), "a".repeat(500), "i".repeat(1000)), token);
        assertThat(boundary.getStatusCode()).as("上界应放行：body %s", boundary.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> profile = data(boundary);
        assertThat(String.valueOf(profile.get("nickname"))).hasSize(100);
        assertThat(String.valueOf(profile.get("avatarUrl"))).hasSize(500);
        assertThat(String.valueOf(profile.get("intro"))).hasSize(1000);
    }

    // ---------- ④-b 长度按 **trim 后** 判（批次 41 口径订正的钉子）----------

    /**
     * 「100 个字 + 2 个尾随空格」必须 **200** 且落库为 trim 后的 100 字。
     *
     * 这条钉的是一条**判据位置**：长度若按原始值判（例如挂在 DTO 上的 `@Size`），
     * 上面这个合法输入会被判 400，与契约 §48.2「trim 后 1~100」不一致。
     * 头像地址 / 简介的上界同样按 trim 后判（500 / 1000 各带尾随空格放行）。
     */
    @Test
    void lengthsAreMeasuredAfterTrim() {
        String login = "it_pf_trim_" + suffix;
        String token = createUserAndLogin(login, Roles.PLAYER);
        String userId = userIdOf(login);

        String nickname = "n".repeat(100);
        String avatarUrl = "a".repeat(500);
        String intro = "i".repeat(1000);

        ResponseEntity<Map> resp = put("/api/users/me",
                profileBody(nickname + "  ", avatarUrl + " ", intro + " "), token);

        assertThat(resp.getStatusCode())
                .as("trim 后正好在上界的输入必须放行（长度按 trim 后判）：body %s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> profile = data(resp);
        assertThat(profile.get("nickname")).as("落库值应是 trim 后的 100 字").isEqualTo(nickname);
        assertThat(profile.get("avatarUrl")).isEqualTo(avatarUrl);
        assertThat(profile.get("intro")).isEqualTo(intro);

        Map<String, Object> stored = storedProfile(userId);
        assertThat(stored.get("nickname")).isEqualTo(nickname);
        assertThat(String.valueOf(stored.get("nickname"))).hasSize(100);
        assertThat(stored.get("avatarUrl")).isEqualTo(avatarUrl);
        assertThat(stored.get("intro")).isEqualTo(intro);
    }

    // ---------- ⑤ 空串 = 清空（落 NULL），不影响没给的字段 ----------

    @Test
    void emptyStringsClearAvatarAndIntroToNull() {
        String login = "it_pf_clear_" + suffix;
        String token = createUserAndLogin(login, Roles.PLAYER);
        String userId = userIdOf(login);

        assertThat(put("/api/users/me",
                profileBody("昵称保持不动", "https://example.com/old.png", "待清空的简介"), token).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> cleared = put("/api/users/me", profileBody(null, "", "   "), token);
        assertThat(cleared.getStatusCode()).as("body %s", cleared.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> profile = data(cleared);
        assertThat(profile.get("avatarUrl")).as("空串 = 清空 → 响应里是 null").isNull();
        assertThat(profile.get("intro")).as("全空格也 = 清空 → 响应里是 null").isNull();
        assertThat(profile.get("nickname")).as("nickname 没给 = 不改").isEqualTo("昵称保持不动");

        Map<String, Object> stored = storedProfile(userId);
        assertThat(stored.get("avatarUrl")).isNull();
        assertThat(stored.get("intro")).isNull();
        assertThat(stored.get("nickname")).isEqualTo("昵称保持不动");
    }

    // ---------- ⑥ 否证：未登录 → 401/40100 ----------

    @Test
    void updateProfileRequiresToken() {
        ResponseEntity<Map> resp = exchange(HttpMethod.PUT, "/api/users/me",
                profileBody("没登录不能改", null, null), null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
        assertNoData(resp);
    }

    // ---------- ⑦ 令牌不失效：改资料后原令牌仍可用、token_version 不动 ----------

    @Test
    void updateProfileKeepsTokenValidAndVersionUnchanged() {
        String login = "it_pf_token_" + suffix;
        String token = createUserAndLogin(login, Roles.PLAYER);
        String userId = userIdOf(login);

        ResponseEntity<Map> changed = put("/api/users/me",
                profileBody("改完资料昵称", "https://example.com/t.png", "改完资料简介"), token);
        assertThat(changed.getStatusCode()).as("body %s", changed.getBody()).isEqualTo(HttpStatus.OK);

        // 核心判据：同一个令牌**不用重新登录**就能读回新值（改资料不是安全事件，§48.2）
        ResponseEntity<Map> me = exchange(HttpMethod.GET, "/api/users/me", null, token);
        assertThat(me.getStatusCode()).as("改资料不得让令牌失效：body %s", me.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(me).get("nickname")).isEqualTo("改完资料昵称");
        assertThat(data(me).get("avatarUrl")).isEqualTo("https://example.com/t.png");

        assertThat(storedProfile(userId).get("tokenVersion"))
                .as("改资料不得写 token_version（与改密 / 禁用相反）")
                .isEqualTo(0);
    }

    // ---------- ⑧ 身份列不动：login_name / user_type / status / phone / group_id ----------

    @Test
    void updateProfileDoesNotTouchIdentityColumns() {
        String login = "it_pf_id_" + suffix;
        // 用店家账号（带手机号）而不是玩家：phone 这一列才有非空值可断言「没被清掉」
        userService.createShop(login, DEFAULT_PASSWORD, "店家原昵称", "13800001111");
        String token = login(login, DEFAULT_PASSWORD);
        String userId = userIdOf(login);
        Map<String, Object> before = storedProfile(userId);

        ResponseEntity<Map> changed = put("/api/users/me",
                profileBody("店家新昵称", "https://example.com/shop.png", "店家新简介"), token);
        assertThat(changed.getStatusCode()).as("body %s", changed.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(changed).get("loginName")).isEqualTo(login);
        assertThat(data(changed).get("userType")).isEqualTo(Roles.SHOP);

        Map<String, Object> after = storedProfile(userId);
        assertThat(after.get("loginName")).as("login_name 不许改").isEqualTo(before.get("loginName"));
        assertThat(after.get("userType")).as("user_type 不许改").isEqualTo(before.get("userType"));
        assertThat(after.get("status")).as("status 不许改").isEqualTo(before.get("status"));
        assertThat(after.get("phone")).as("phone 不许改").isEqualTo("13800001111");
        assertThat(after.get("groupId")).as("group_id 不许改").isEqualTo(before.get("groupId"));
        assertThat(after.get("tokenVersion")).isEqualTo(before.get("tokenVersion"));
        assertThat(after.get("nickname")).isEqualTo("店家新昵称");
    }
}
