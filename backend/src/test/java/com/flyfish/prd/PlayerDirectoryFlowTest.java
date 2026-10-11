package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 选人接口（`GET /api/players?keyword=`，契约 §14.5）的端到端测试。
 *
 * 单独一个文件、而不是并进 {@link PlayerCharacterFlowTest}：这是 **`user` 包的端点**，
 * 不是角色卡的端点——它服务两个调用方（玩家转让自己的卡、店家拉人），将来开团那条线也会用。
 * 放在角色卡的测试里会让"谁坏了"变模糊；单独一个文件，红了一眼就知道是选人接口。
 *
 * 盯三件事：
 * 1. **匹配**：登录名或昵称命中都算，大小写不敏感（规则复用 UserService，只有一份）；
 * 2. **只有玩家**：店家与管理员即使名字命中也不能出现；
 * 3. **两条限制**（≥2 字、≤20 条）与**只给三个字段**——它们的理由是**隐私面**，
 *    不是随手加的：不加就等于给全站开了"一键拉全部玩家名单"的口子。
 */
class PlayerDirectoryFlowTest extends AbstractApiTest {

    /** 选人一行的完整字段集——**多一个字段就是泄露面**，这条哨兵盯着它。 */
    private static final Set<String> BRIEF_FIELDS = Set.of("userId", "loginName", "nickname");

    // ---------- 匹配 ----------

    /** 玩家自己也能搜（§14.5：登录即可，转让玩家卡要用）——所以这里刻意用玩家令牌。 */
    @Test
    void playerCanSearchByLoginName() {
        String player = newPlayer("hit");
        String playerId = userIdOf(player);

        List<Map<String, Object>> rows = search(suffix, player);

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("userId")).isEqualTo(playerId);
        assertThat(rows.get(0).get("loginName")).isEqualTo("it_pd_hit_" + suffix);
    }

    /**
     * **昵称命中也要能搜到**：登录名里不含关键字，只有昵称含——所以命中只可能来自昵称。
     */
    @Test
    void keywordAlsoMatchesNickname() {
        String kw = "kw" + suffix;                       // 与登录名里的 suffix 不同，避免"其实是登录名命中"
        String loginName = "it_pd_nick_" + suffix;       // 注意：这个登录名不含 kw
        userService.createUser(loginName, DEFAULT_PASSWORD, "昵称里带" + kw, Roles.PLAYER);

        List<Map<String, Object>> rows = search(kw, login(loginName, DEFAULT_PASSWORD));

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("loginName")).isEqualTo(loginName);
        assertThat(rows.get(0).get("nickname")).isEqualTo("昵称里带" + kw);
    }

    /** 大小写不敏感（匹配规则在 UserService 里统一小写化，这里不另写一套）。 */
    @Test
    void keywordIsCaseInsensitive() {
        String player = newPlayer("case");

        List<Map<String, Object>> rows = search(suffix.toUpperCase(), player);

        assertThat(rows).extracting(row -> row.get("userId")).contains(userIdOf(player));
    }

    @Test
    void unknownKeywordReturnsEmptyArrayNot404() {
        String player = newPlayer("miss");

        ResponseEntity<Map> resp = get("/api/players?keyword=" + "nosuch" + suffix, player);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(dataList(resp)).isEmpty();
    }

    // ---------- 两条限制 ----------

    /** `keyword` 必填且 ≥ 2 字：缺失 / 空串 / 1 个字都 → 40000。 */
    @Test
    void keywordMustBeAtLeastTwoChars() {
        String player = newPlayer("kw");

        ResponseEntity<Map> missing = get("/api/players", player);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(missing.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        ResponseEntity<Map> empty = get("/api/players?keyword=", player);
        assertThat(empty.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(empty.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        ResponseEntity<Map> oneChar = get("/api/players?keyword=a", player);
        assertThat(oneChar.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(oneChar.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    /** 边界：正好 2 个字放行（内容命中与否不重要，这里只验"不被 40000 挡掉"）。 */
    @Test
    void twoCharKeywordIsAccepted() {
        String player = newPlayer("two");

        ResponseEntity<Map> resp = get("/api/players?keyword=kk", player);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(dataList(resp)).isNotNull();
    }

    /** **最多 20 条**：造 25 个都命中的玩家，只应拿回 20 个。 */
    @Test
    void atMostTwentyResults() {
        String player = newPlayer("cap");
        for (int i = 0; i < 25; i++) {
            userService.createUser("it_pd_bulk" + i + "_" + suffix, DEFAULT_PASSWORD,
                    "批量玩家" + i + "_" + suffix, Roles.PLAYER);
        }

        List<Map<String, Object>> rows = search(suffix, player);

        assertThat(rows).as("命中 25 个也只能给 20 条").hasSize(20);
    }

    // ---------- 只返回玩家 ----------

    /**
     * 店家与管理员**即使名字命中也不能出现**——三者的登录名与昵称都含同一个关键字，
     * 所以只可能是类型过滤把它们挡掉的。
     */
    @Test
    void onlyPlayersAreReturned() {
        String player = newPlayer("onlyp");
        String shop = createShopAndLogin("it_pd_onlys_" + suffix);
        String admin = createUserAndLogin("it_pd_onlya_" + suffix, Roles.ADMIN);

        List<Map<String, Object>> rows = search(suffix, player);

        // 这个关键字只可能命中我这一组账号，所以"恰好只有玩家那一个"
        assertThat(rows).extracting(row -> row.get("userId"))
                .as("店家与管理员不能出现在选人结果里")
                .containsExactly(userIdOf(player));
        assertThat(rows).extracting(row -> row.get("userId"))
                .doesNotContain(userIdOf(shop), userIdOf(admin));
    }

    // ---------- 出参只有三个字段 ----------

    @Test
    void briefViewHasExactlyThreeFields() {
        String player = newPlayer("brief");

        Map<String, Object> row = search(suffix, player).get(0);

        assertThat(row.keySet()).containsExactlyInAnyOrderElementsOf(BRIEF_FIELDS);
        assertThat(row.get("userId")).isNotNull();
        assertThat(row.get("loginName")).isNotNull();
        assertThat(row.get("nickname")).isNotNull();
    }

    // ---------- 权限 ----------

    /** 匿名 → 401（登录即可，但不是不用登录）。 */
    @Test
    void anonymousIsUnauthorized() {
        ResponseEntity<Map> resp = get("/api/players?keyword=" + suffix, null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
    }

    // ---------- 辅助 ----------

    private String newPlayer(String label) {
        return createUserAndLogin("it_pd_" + label + "_" + suffix, Roles.PLAYER);
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    private List<Map<String, Object>> search(String keyword, String token) {
        return dataList(get("/api/players?keyword=" + keyword, token));
    }
}
