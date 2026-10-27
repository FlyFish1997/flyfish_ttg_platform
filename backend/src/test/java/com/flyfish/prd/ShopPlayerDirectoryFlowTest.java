package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 店家侧「玩家仓库」名单接口（`GET /api/shop/players`，批次 48 / 契约 §53.4）的端到端测试。
 *
 * 单独一个文件、而不是并进 {@link PlayerDirectoryFlowTest}：两者**口径不同**，混在一起会让
 * 「哪个接口坏了」变模糊——
 * 那个是**搜索**（关键字必填、最多 20 条、玩家也能调），这个是**本组玩家完整名单**
 * （不收关键字、不分页、只有店家 / 管理员能调）。
 *
 * 本类盯四件事（与 §53.4 的表格一一对应）：
 * 1. **可见范围**：管理员 → 全部 `PLAYER`；同组店家 → 只本组；**无组店家 → 只无组玩家**
 *    （无组不是通配符，**不得返回全部**）；
 * 2. **只有玩家**：店家 / 管理员即使自己那一行也不出现；
 * 3. **权限**：玩家 `40300`、匿名 `40100`；
 * 4. **形状与确定性**：恰好 3 字段（`userId` / `loginName` / `nickname`），两次请求顺序一致。
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）：本类只断言"我造的人在 / 不在"，
 * 不断言"名单里只有我造的人"——但**组过滤**的断言可以做成"别组那个一定不在"。
 */
class ShopPlayerDirectoryFlowTest extends AbstractApiTest {

    /** 名单一行的完整字段集——**多一个字段就是泄露面**（手机号 / 状态 / 组名都不该出现）。 */
    private static final Set<String> BRIEF_FIELDS = Set.of("userId", "loginName", "nickname");

    // ==================== 可见范围 ====================

    /** 管理员看到**全部**玩家（两个组各一个玩家，都在名单里），且名单里没有店家 / 管理员。 */
    @Test
    void adminSeesAllPlayers() {
        String admin = createUserAndLogin("it_sp_admin_" + suffix, Roles.ADMIN);
        String adminId = userIdOf(admin);
        String groupA = createShopGroup(admin, "玩家仓库组A-" + suffix);
        String groupB = createShopGroup(admin, "玩家仓库组B-" + suffix);

        UserEntity playerA = createPlayer("it_sp_pa_" + suffix, groupA);
        UserEntity playerB = createPlayer("it_sp_pb_" + suffix, groupB);
        UserEntity shopA = createShop("it_sp_shopa_" + suffix, groupA);

        List<String> ids = userIds(admin);

        assertThat(ids).as("管理员看到全部玩家（两组都在）")
                .contains(playerA.getUserId(), playerB.getUserId());
        assertThat(ids).as("名单只含 PLAYER：店家 / 管理员不出现")
                .doesNotContain(shopA.getUserId(), adminId);
    }

    /** 同组店家只看到本组玩家：A 组店家看不到 B 组玩家，反过来也一样。 */
    @Test
    void shopSeesOnlySameGroupPlayers() {
        String admin = createUserAndLogin("it_sp_admin2_" + suffix, Roles.ADMIN);
        String groupA = createShopGroup(admin, "玩家仓库组C-" + suffix);
        String groupB = createShopGroup(admin, "玩家仓库组D-" + suffix);

        UserEntity shopA = createShop("it_sp_shopc_" + suffix, groupA);
        UserEntity shopB = createShop("it_sp_shopd_" + suffix, groupB);
        UserEntity playerA = createPlayer("it_sp_pc_" + suffix, groupA);
        UserEntity playerB = createPlayer("it_sp_pd_" + suffix, groupB);

        String tokenA = login(shopA.getLoginName(), DEFAULT_PASSWORD);
        assertThat(userIds(tokenA)).as("A 组店家看到本组玩家")
                .contains(playerA.getUserId())
                .as("A 组店家看不到 B 组玩家")
                .doesNotContain(playerB.getUserId());

        String tokenB = login(shopB.getLoginName(), DEFAULT_PASSWORD);
        assertThat(userIds(tokenB)).as("B 组店家看到本组玩家")
                .contains(playerB.getUserId())
                .as("B 组店家看不到 A 组玩家")
                .doesNotContain(playerA.getUserId());
    }

    /**
     * 店家自己 `group_id` 为空 → **只返回 `group_id` 为空的玩家**，**不返回全部**（§53.4 明文）。
     *
     * 这条是本类最重要的一条：如果实现写成「无组就不过滤」，这里会看到有组玩家而变红。
     */
    @Test
    void shopWithoutGroupSeesOnlyPlayersWithoutGroup() {
        String admin = createUserAndLogin("it_sp_admin3_" + suffix, Roles.ADMIN);
        String group = createShopGroup(admin, "玩家仓库组E-" + suffix);

        UserEntity shopNoGroup = createShop("it_sp_shopng_" + suffix, null);
        UserEntity playerNoGroup = createPlayer("it_sp_png_" + suffix, null);
        UserEntity playerInGroup = createPlayer("it_sp_pg_" + suffix, group);

        List<String> ids = userIds(login(shopNoGroup.getLoginName(), DEFAULT_PASSWORD));

        assertThat(ids).as("无组店家看到无组玩家").contains(playerNoGroup.getUserId());
        assertThat(ids).as("无组店家**不得**看到有组玩家（无组不是通配符）")
                .doesNotContain(playerInGroup.getUserId());
    }

    // ==================== 权限 ====================

    /** 玩家调用 → `40300`（方法级角色）；匿名 → `40100`。 */
    @Test
    void playerIsForbiddenAndAnonymousIsUnauthorized() {
        String player = createUserAndLogin("it_sp_ply_" + suffix, Roles.PLAYER);

        ResponseEntity<Map> forbidden = get("/api/shop/players", player);
        assertThat(forbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(forbidden.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());

        ResponseEntity<Map> anonymous = get("/api/shop/players", null);
        assertThat(anonymous.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(anonymous.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
    }

    // ==================== 形状与确定性 ====================

    /**
     * 出参恰好 3 字段（隐私口径与 `GET /api/players` 相同）+ **排序确定性** + **不收关键字**。
     *
     * 不收关键字：本页是名单不是搜索（§53.4），传了 `keyword` 不报错也不过滤——它根本没有这个参数。
     */
    @Test
    void briefViewHasExactlyThreeFieldsAndOrderIsStable() {
        String admin = createUserAndLogin("it_sp_admin4_" + suffix, Roles.ADMIN);
        String group = createShopGroup(admin, "玩家仓库组F-" + suffix);
        UserEntity shop = createShop("it_sp_shopf_" + suffix, group);
        UserEntity player = createPlayer("it_sp_pf_" + suffix, group);
        String token = login(shop.getLoginName(), DEFAULT_PASSWORD);

        Map<String, Object> row = dataList(get("/api/shop/players", token)).stream()
                .filter(r -> player.getUserId().equals(r.get("userId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("名单里应有本组玩家 " + player.getUserId()));
        assertThat(row.keySet()).containsExactlyInAnyOrderElementsOf(BRIEF_FIELDS);
        assertThat(row.get("loginName")).isEqualTo(player.getLoginName());
        assertThat(row.get("nickname")).isEqualTo(player.getNickname());

        List<String> first = userIds(token);
        List<String> second = userIds(token);
        assertThat(second).as("同一份数据两次请求顺序一致（§53.4 排序确定性）").isEqualTo(first);

        // 不收关键字：传了也返回同一份完整名单（200，不报 40000）
        ResponseEntity<Map> withKeyword = get("/api/shop/players?keyword=" + suffix, token);
        assertThat(withKeyword.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(dataList(withKeyword)).hasSameSizeAs(first);
    }

    // ==================== 辅助 ====================

    /** 调名单接口并取出 `userId` 序列（断言 200——失败时后续断言会指错方向）。 */
    private List<String> userIds(String token) {
        ResponseEntity<Map> resp = get("/api/shop/players", token);
        assertThat(resp.getStatusCode()).as("名单接口应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return dataList(resp).stream().map(row -> row.get("userId").toString()).toList();
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    /** 造一个指定组的店家（`groupId` 可为 null：兼容历史 / 测试数据）。 */
    private UserEntity createShop(String loginName, String groupId) {
        return userService.createUser(loginName, DEFAULT_PASSWORD, loginName, Roles.SHOP, groupId);
    }

    /** 造一个指定组的玩家（`groupId` 可为 null）。 */
    private UserEntity createPlayer(String loginName, String groupId) {
        return userService.createUser(loginName, DEFAULT_PASSWORD, loginName, Roles.PLAYER, groupId);
    }
}
