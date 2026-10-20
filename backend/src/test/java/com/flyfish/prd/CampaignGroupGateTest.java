package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 22（D40，契约 §29.3 / §29.8，应用层校验第 43 条）：**拉人同组闸**。
 *
 * 三条判据，缺一不可：
 * 1. 同组 → 放行（否则功能等于被关掉）；
 * 2. 跨组 → `40925`，且**一个成员行都不许留下**；
 * 3. **两侧 group 都为 NULL 视为同组**（兼容历史 / 测试数据）；**只有一侧为 NULL 是不同组**——
 *    NULL 不是通配符，否则「店家有组、玩家没组」的脏数据会被悄悄放行。
 */
class CampaignGroupGateTest extends AbstractApiTest {

    // ---------- 同组放行 ----------

    @Test
    void sameGroupPlayerCanJoinCampaign() {
        String admin = createUserAndLogin("it_cgg_admin_" + suffix, Roles.ADMIN);
        String groupId = createShopGroup(admin, "同组_" + suffix);
        String shop = createShopWithGroup(admin, "it_cgg_shop_" + suffix, groupId);
        String campaignId = createCampaign(shop, "同组团");

        String playerId = registerPlayer("it_cgg_same_ply_", groupId);

        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/members",
                Map.of("userId", playerId), shop);
        assertThat(resp.getStatusCode()).as("同组玩家应当能进团：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("userId")).isEqualTo(playerId);
    }

    // ---------- 跨组拒绝 ----------

    @Test
    void crossGroupPlayerIsRejectedWithNoMemberRow() {
        String admin = createUserAndLogin("it_cgg_admin2_" + suffix, Roles.ADMIN);
        String shopGroup = createShopGroup(admin, "店家组_" + suffix);
        String otherGroup = createShopGroup(admin, "别组_" + suffix);
        String shop = createShopWithGroup(admin, "it_cgg_shop2_" + suffix, shopGroup);
        String campaignId = createCampaign(shop, "跨组团");

        String otherPlayerId = registerPlayer("it_cgg_cross_ply_", otherGroup);

        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/members",
                Map.of("userId", otherPlayerId), shop);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.SHOP_GROUP_MISMATCH.code());

        // 拒绝必须发生在落库之前：成员列表仍是空的
        assertThat(dataList(get("/api/campaigns/" + campaignId + "/members", shop)))
                .as("被同组闸拒绝的拉人不得留下成员行").isEmpty();
    }

    /** 只有一侧为 NULL 是**不同组**——NULL 不是通配符。 */
    @Test
    void oneSidedNullGroupIsStillAMismatch() {
        String admin = createUserAndLogin("it_cgg_admin3_" + suffix, Roles.ADMIN);
        String groupId = createShopGroup(admin, "单边组_" + suffix);
        String groupedShop = createShopWithGroup(admin, "it_cgg_shop3_" + suffix, groupId);
        String groupedCampaign = createCampaign(groupedShop, "单边团A");
        String ungroupedPlayerId = createUngroupedPlayer("it_cgg_null_ply_");

        ResponseEntity<Map> playerWithoutGroup = post("/api/campaigns/" + groupedCampaign + "/members",
                Map.of("userId", ungroupedPlayerId), groupedShop);
        assertThat(playerWithoutGroup.getStatusCode())
                .as("店家有组、玩家没组 → 不同组").isEqualTo(HttpStatus.CONFLICT);
        assertThat(playerWithoutGroup.getBody().get("code"))
                .isEqualTo(ErrorCode.SHOP_GROUP_MISMATCH.code());

        // 反向：店家没组、玩家有组 → 同样不同组
        String ungroupedShop = createUngroupedShop("it_cgg_null_shop_");
        String ungroupedCampaign = createCampaign(ungroupedShop, "单边团B");
        String groupedPlayerId = registerPlayer("it_cgg_grp_ply_", groupId);

        ResponseEntity<Map> shopWithoutGroup = post("/api/campaigns/" + ungroupedCampaign + "/members",
                Map.of("userId", groupedPlayerId), ungroupedShop);
        assertThat(shopWithoutGroup.getStatusCode())
                .as("店家没组、玩家有组 → 不同组").isEqualTo(HttpStatus.CONFLICT);
        assertThat(shopWithoutGroup.getBody().get("code"))
                .isEqualTo(ErrorCode.SHOP_GROUP_MISMATCH.code());
    }

    // ---------- 双 NULL 兼容 ----------

    @Test
    void bothNullGroupsAreTreatedAsSameGroup() {
        // 两侧都走「服务层造账号」的旧路径 → group 为 NULL（历史 / 测试数据的真实形态）
        String shop = createUngroupedShop("it_cgg_legacy_shop_");
        String playerId = createUngroupedPlayer("it_cgg_legacy_ply_");
        String campaignId = createCampaign(shop, "遗留兼容团");

        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/members",
                Map.of("userId", playerId), shop);
        assertThat(resp.getStatusCode()).as("两侧 group 都为 NULL 视为同组（兼容历史数据）：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("userId")).isEqualTo(playerId);
    }

    // ---------- 选人接口按调用方分组过滤 ----------

    /**
     * 契约 §29.3：`GET /api/players` 对 **SHOP / PLAYER 只回本组玩家**；ADMIN 全部；
     * 调用方 group 为 NULL 时**不过滤**（仅兼容历史 / 测试数据）。
     *
     * 造两个组、两个玩家，分别验证三支——只造一个组的话，「过滤」与「全量」看起来一样。
     */
    @Test
    void playerDirectoryIsFilteredByCallerGroup() {
        String admin = createUserAndLogin("it_cgg_dir_admin_" + suffix, Roles.ADMIN);
        String groupA = createShopGroup(admin, "选人A_" + suffix);
        String groupB = createShopGroup(admin, "选人B_" + suffix);
        String shopA = createShopWithGroup(admin, "it_cgg_dir_shop_" + suffix, groupA);

        String playerAId = registerPlayer("it_cgg_dir_ply_a_", groupA);
        String playerBId = registerPlayer("it_cgg_dir_ply_b_", groupB);

        // SHOP（A 组）只看到 A 组玩家
        assertThat(idsOf(shopA)).contains(playerAId).doesNotContain(playerBId);

        // PLAYER（A 组）同样只看到本组
        String playerAToken = login("it_cgg_dir_ply_a_" + suffix, "secret123");
        assertThat(idsOf(playerAToken)).contains(playerAId).doesNotContain(playerBId);

        // ADMIN 看到全部
        assertThat(idsOf(admin)).contains(playerAId, playerBId);

        // 未分组的老账号（NULL）→ 不过滤（兼容分支）
        String legacyShop = createUngroupedShop("it_cgg_dir_legacy_");
        assertThat(idsOf(legacyShop)).contains(playerAId, playerBId);
    }

    /** 选人结果里的 id 列表（用本测试的 suffix 作关键字，避免别组数据干扰）。 */
    private List<String> idsOf(String token) {
        ResponseEntity<Map> resp = get("/api/players?keyword=" + suffix, token);
        assertThat(resp.getStatusCode()).as("选人接口应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return dataList(resp).stream()
                .map(row -> row.get("userId").toString())
                .toList();
    }

    // ---------- 造数据 ----------

    /** 管理员建一个带组的店家并登录。 */
    private String createShopWithGroup(String adminToken, String loginPrefix, String groupId) {
        String loginName = loginPrefix + suffix;
        ResponseEntity<Map> created = post("/api/admin/shops", Map.of(
                "loginName", loginName,
                "password", "Shop12345",
                "groupId", groupId), adminToken);
        assertThat(created.getStatusCode()).as("建店家应当成功：%s", created.getBody())
                .isEqualTo(HttpStatus.OK);
        return login(loginName, "Shop12345");
    }

    /** 不走注册接口的旧路径（group 为 NULL）——模拟历史 / 既有测试账号。 */
    private String createUngroupedShop(String loginPrefix) {
        String loginName = loginPrefix + suffix;
        userService.createShop(loginName, DEFAULT_PASSWORD, loginName, null);
        return login(loginName, DEFAULT_PASSWORD);
    }

    /**
     * 注册一个玩家并返回 userId（走真实注册，自动登录拿 id）。
     *
     * ⚠️ `loginPrefix` **不含后缀**——本方法内部自己拼 `+ suffix`；调用方若再拼一次，
     * 实际注册名会变成 `..._<suffix><suffix>`，之后按「含一次后缀」的名字登录必然 401
     * （批次 22 踩过这个坑，所以写在参数名与注释里）。
     */
    private String registerPlayer(String loginPrefix, String groupId) {
        ResponseEntity<Map> resp = post("/api/auth/register", Map.of(
                "loginName", loginPrefix + suffix,
                "password", "secret123",
                "groupId", groupId), null);
        assertThat(resp.getStatusCode()).as("注册应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("userId").toString();
    }

    private String createUngroupedPlayer(String loginPrefix) {
        userService.createUser(loginPrefix + suffix, DEFAULT_PASSWORD, loginPrefix, Roles.PLAYER);
        return userIdOf(login(loginPrefix + suffix, DEFAULT_PASSWORD));
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    // ---------- 战役前置（已发布 + 已上架的剧本） ----------

    private String createCampaign(String shopToken, String campaignName) {
        String scenarioId = shelveNewScenario(shopToken, campaignName);
        ResponseEntity<Map> resp = post("/api/campaigns",
                Map.of("campaignName", campaignName + "_" + suffix, "scenarioId", scenarioId), shopToken);
        assertThat(resp.getStatusCode()).as("建战役应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("campaignId").toString();
    }

    private String shelveNewScenario(String token, String name) {
        ResponseEntity<Map> scenario = post("/api/scenarios",
                Map.of("scenarioName", name + "_" + suffix, "scenarioSummary", "同组闸测试"), token);
        assertThat(scenario.getStatusCode()).isEqualTo(HttpStatus.OK);
        String scenarioId = data(scenario).get("scenarioId").toString();

        ResponseEntity<Map> chapter = post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token);
        assertThat(chapter.getStatusCode()).isEqualTo(HttpStatus.OK);

        // 批次 27（契约 §34.2 第 1 行）：剧本发布前置 = 章节全部已发布
        String chapterId = data(chapter).get("chapterId").toString();
        ResponseEntity<Map> publishedChapter = post("/api/chapters/" + chapterId + "/publish", null, token);
        assertThat(publishedChapter.getStatusCode()).as("发布章节应当成功：%s", publishedChapter.getBody())
                .isEqualTo(HttpStatus.OK);

        post("/api/scenarios/" + scenarioId + "/publish", null, token);

        ResponseEntity<Map> shelf = post("/api/bookshelves",
                Map.of("bookshelfName", "书架_" + suffix), token);
        assertThat(shelf.getStatusCode()).isEqualTo(HttpStatus.OK);
        String bookshelfId = data(shelf).get("bookshelfId").toString();

        ResponseEntity<Map> shelved = post("/api/bookshelves/" + bookshelfId + "/scenarios",
                Map.of("scenarioId", scenarioId), token);
        assertThat(shelved.getStatusCode()).as("上架应当成功：%s", shelved.getBody()).isEqualTo(HttpStatus.OK);
        return scenarioId;
    }
}
