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
 * 批次 22（D40，契约 §29.3 / §29.8）：**管理员店家分组 CRUD + 权限 + 校验 + 改组**。
 *
 * 端点覆盖（7 个新端点里的 6 个 + 改组那 1 个）：
 * - 匿名 `GET /api/shop-groups`：只出启用项、只有 `{groupId, groupName}`、`keyword` ≤ 20 字；
 * - 管理员 5 个：列表（含停用）、新建、改名、启用、停用（启停**幂等**）；
 * - `POST /api/admin/users/{userId}/group` 改组（SHOP / PLAYER 可改，ADMIN / 不存在 → `40000`）。
 *
 * 判据口径：错误码 `40000` / `40419` / `40924` / `40902` / `40300`（契约 §29.4）。
 */
class AdminShopGroupFlowTest extends AbstractApiTest {

    /** 分组公开视图**恰好两个字段**（契约 §29.3）——多一个就是多一截暴露面。 */
    private static final Set<String> PUBLIC_VIEW_FIELDS = Set.of("groupId", "groupName");

    // ---------- 匿名读（注册页下拉） ----------

    @Test
    void anonymousSeesOnlyEnabledGroupsWithTwoFields() {
        String admin = admin("it_sg_anon_");
        String enabledId = createShopGroup(admin, "启用组_" + suffix);
        String disabledId = createShopGroup(admin, "停用组_" + suffix);
        post("/api/admin/shop-groups/" + disabledId + "/disable", null, admin);

        // 没有令牌也能读（这是全站第 4 条匿名路径）
        ResponseEntity<Map> resp = get("/api/shop-groups", null);
        assertThat(resp.getStatusCode()).as("注册页要能匿名拉组下拉").isEqualTo(HttpStatus.OK);

        List<Map<String, Object>> rows = dataList(resp);
        assertThat(rows.stream().map(r -> r.get("groupId").toString()).toList())
                .as("只出启用组").contains(enabledId).doesNotContain(disabledId);
        for (Map<String, Object> row : rows) {
            assertThat(row.keySet()).as("公开视图只回 {groupId, groupName}").isEqualTo(PUBLIC_VIEW_FIELDS);
        }

        // keyword 模糊匹配组名
        assertThat(dataList(get("/api/shop-groups?keyword=" + "启用组_" + suffix, null)))
                .extracting(row -> row.get("groupId").toString())
                .contains(enabledId)
                .doesNotContain(disabledId);

        // keyword 超长（> 20 字）→ 40000（契约 §29.3 写了上限就不静默截断）
        ResponseEntity<Map> tooLong = get("/api/shop-groups?keyword=" + "组".repeat(21), null);
        assertThat(tooLong.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(tooLong.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    // ---------- 管理员 CRUD ----------

    @Test
    void adminCrudLifecycleAndIdempotentToggles() {
        String admin = admin("it_sg_crud_");
        String groupName = "生命周期组_" + suffix;

        ResponseEntity<Map> created = post("/api/admin/shop-groups", Map.of("groupName", groupName), admin);
        assertThat(created.getStatusCode()).as("建组应当成功：%s", created.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> createdBody = data(created);
        String groupId = createdBody.get("groupId").toString();
        assertThat(createdBody.get("groupName")).isEqualTo(groupName);
        assertThat(createdBody.get("status")).as("新组从启用起步").isEqualTo("ENABLED");

        // 管理员列表（含停用）能看到，且带审计时间
        List<Map<String, Object>> list = dataList(get("/api/admin/shop-groups", admin));
        Map<String, Object> row = rowOf(list, groupId);
        assertThat(row.get("status")).isEqualTo("ENABLED");
        assertThat(row.get("createdAt")).isNotNull();
        assertThat(row.get("updatedAt")).isNotNull();

        // 改名
        String renamed = "改名后的组_" + suffix;
        ResponseEntity<Map> renamedResp = put("/api/admin/shop-groups/" + groupId,
                Map.of("groupName", renamed), admin);
        assertThat(renamedResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(renamedResp).get("groupName")).isEqualTo(renamed);

        // 管理端列表的 keyword 也按组名过滤（含停用项）
        assertThat(dataList(get("/api/admin/shop-groups?keyword=" + renamed, admin)).stream()
                .map(r -> r.get("groupId").toString()).toList()).containsExactly(groupId);

        // 停用（幂等）：两次都 200，状态停在 DISABLED
        for (int i = 0; i < 2; i++) {
            ResponseEntity<Map> disabled = post(
                    "/api/admin/shop-groups/" + groupId + "/disable", null, admin);
            assertThat(disabled.getStatusCode()).as("停用必须幂等（第 %d 次）", i + 1)
                    .isEqualTo(HttpStatus.OK);
            assertThat(data(disabled).get("status")).isEqualTo("DISABLED");
        }
        // 停用后不再出现在公开下拉里
        assertThat(dataList(get("/api/shop-groups", null)).stream()
                .map(r -> r.get("groupId").toString()).toList()).doesNotContain(groupId);

        // 启用（幂等）：两次都 200，重新出现在公开下拉里
        for (int i = 0; i < 2; i++) {
            ResponseEntity<Map> enabled = post(
                    "/api/admin/shop-groups/" + groupId + "/enable", null, admin);
            assertThat(enabled.getStatusCode()).as("启用必须幂等（第 %d 次）", i + 1)
                    .isEqualTo(HttpStatus.OK);
            assertThat(data(enabled).get("status")).isEqualTo("ENABLED");
        }
        assertThat(dataList(get("/api/shop-groups", null)).stream()
                .map(r -> r.get("groupId").toString()).toList()).contains(groupId);
    }

    @Test
    void duplicateGroupNameIsRejectedEvenWhenTheExistingGroupIsDisabled() {
        String admin = admin("it_sg_dup_");
        String groupName = "重名组_" + suffix;
        String groupId = createShopGroup(admin, groupName);

        ResponseEntity<Map> again = post("/api/admin/shop-groups", Map.of("groupName", groupName), admin);
        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(again.getBody().get("code")).isEqualTo(ErrorCode.SHOP_GROUP_NAME_TAKEN.code());

        // 停用组**也占名**：唯一索引不看状态（契约 §29.2）
        post("/api/admin/shop-groups/" + groupId + "/disable", null, admin);
        ResponseEntity<Map> afterDisable = post(
                "/api/admin/shop-groups", Map.of("groupName", groupName), admin);
        assertThat(afterDisable.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(afterDisable.getBody().get("code")).isEqualTo(ErrorCode.SHOP_GROUP_NAME_TAKEN.code());
    }

    @Test
    void renameValidationsKeepOwnNameAllowed() {
        String admin = admin("it_sg_rename_");
        String groupA = createShopGroup(admin, "改名A_" + suffix);
        createShopGroup(admin, "改名B_" + suffix);
        String nameA = "改名A_" + suffix;

        // 改成自己原来的名字是允许的（无改动的「保存」不该报重名）
        ResponseEntity<Map> self = put("/api/admin/shop-groups/" + groupA,
                Map.of("groupName", nameA), admin);
        assertThat(self.getStatusCode()).as("改成自己的名字应当成功：%s", self.getBody())
                .isEqualTo(HttpStatus.OK);

        // 改成别的组名 → 40924
        ResponseEntity<Map> conflict = put("/api/admin/shop-groups/" + groupA,
                Map.of("groupName", "改名B_" + suffix), admin);
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(conflict.getBody().get("code")).isEqualTo(ErrorCode.SHOP_GROUP_NAME_TAKEN.code());

        // 空名 → 40000
        ResponseEntity<Map> blank = put("/api/admin/shop-groups/" + groupA,
                Map.of("groupName", "   "), admin);
        assertThat(blank.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(blank.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        // 组不存在 → 40419
        ResponseEntity<Map> ghost = put("/api/admin/shop-groups/it_no_such_group_" + suffix,
                Map.of("groupName", "随便"), admin);
        assertThat(ghost.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(ghost.getBody().get("code")).isEqualTo(ErrorCode.SHOP_GROUP_NOT_FOUND.code());
    }

    @Test
    void createValidationsAndUnknownGroupToggles() {
        String admin = admin("it_sg_valid_");

        // 名称空 / 超长 → 40000
        for (String badName : List.of("", "   ", "组".repeat(201))) {
            ResponseEntity<Map> resp = post("/api/admin/shop-groups", Map.of("groupName", badName), admin);
            assertThat(resp.getStatusCode()).as("非法组名应被拒（长度 %d）", badName.length())
                    .isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
        }

        // 启停不存在的组 → 40419
        for (String action : List.of("enable", "disable")) {
            ResponseEntity<Map> resp = post(
                    "/api/admin/shop-groups/it_no_such_group_" + suffix + "/" + action, null, admin);
            assertThat(resp.getStatusCode()).as("%s 不存在的组应 404", action)
                    .isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.SHOP_GROUP_NOT_FOUND.code());
        }
    }

    // ---------- 权限 ----------

    @Test
    void nonAdminCannotTouchGroupManagement() {
        String admin = admin("it_sg_perm_");
        String groupId = createShopGroup(admin, "权限组_" + suffix);
        String shop = createShopAndLogin("it_sg_perm_shop_" + suffix);
        String player = createUserAndLogin("it_sg_perm_ply_" + suffix, Roles.PLAYER);

        for (String token : List.of(shop, player)) {
            assertThat(get("/api/admin/shop-groups", token).getStatusCode())
                    .isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(post("/api/admin/shop-groups",
                    Map.of("groupName", "偷建_" + suffix), token).getStatusCode())
                    .isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(put("/api/admin/shop-groups/" + groupId,
                    Map.of("groupName", "偷改_" + suffix), token).getStatusCode())
                    .isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(post("/api/admin/shop-groups/" + groupId + "/disable", null, token)
                    .getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());
        }

        // 匿名：管理端列表要令牌（401），公开列表不受影响（200）
        assertThat(get("/api/admin/shop-groups", null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(get("/api/shop-groups", null).getStatusCode()).isEqualTo(HttpStatus.OK);

        // 非管理员也没把组改坏
        Map<String, Object> row = rowOf(dataList(get("/api/admin/shop-groups", admin)), groupId);
        assertThat(row.get("groupName")).isEqualTo("权限组_" + suffix);
        assertThat(row.get("status")).isEqualTo("ENABLED");
    }

    // ---------- 改组 ----------

    @Test
    void adminCanAssignShopAndPlayerToAnotherGroup() {
        String admin = admin("it_sg_assign_");
        String groupA = createShopGroup(admin, "改组A_" + suffix);
        String groupB = createShopGroup(admin, "改组B_" + suffix);
        String groupBName = "改组B_" + suffix;

        // 建店家（带 A 组）
        ResponseEntity<Map> shopResp = post("/api/admin/shops", Map.of(
                "loginName", "it_sg_assign_shop_" + suffix,
                "password", "Shop12345",
                "groupId", groupA), admin);
        assertThat(shopResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        String shopId = data(shopResp).get("userId").toString();

        // 注册玩家（带 A 组；注册是匿名接口）
        ResponseEntity<Map> playerResp = post("/api/auth/register", Map.of(
                "loginName", "it_sg_assign_ply_" + suffix,
                "password", "secret123",
                "groupId", groupA), null);
        assertThat(playerResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        String playerId = data(playerResp).get("userId").toString();

        // 店家 A → B
        Map<String, Object> shopAfter = assignUserGroup(admin, shopId, groupB);
        assertThat(shopAfter.get("groupId")).isEqualTo(groupB);
        assertThat(shopAfter.get("groupName")).isEqualTo(groupBName);

        // 玩家 A → B
        Map<String, Object> playerAfter = assignUserGroup(admin, playerId, groupB);
        assertThat(playerAfter.get("groupId")).isEqualTo(groupB);
        assertThat(playerAfter.get("groupName")).isEqualTo(groupBName);

        // 管理员列表按 B 过滤，两个账号都在
        List<String> ids = dataList(get("/api/admin/users?groupId=" + groupB, admin)).stream()
                .map(row -> row.get("userId").toString())
                .toList();
        assertThat(ids).contains(shopId, playerId);
    }

    @Test
    void assignGroupRejectsBadTargetsGroupsAndDisabledGroups() {
        String admin = admin("it_sg_bad_");
        String groupId = createShopGroup(admin, "好组_" + suffix);
        String playerId = data(post("/api/auth/register", Map.of(
                "loginName", "it_sg_bad_ply_" + suffix,
                "password", "secret123",
                "groupId", groupId), null)).get("userId").toString();

        // 目标不存在 → 40000
        ResponseEntity<Map> missingTarget = post(
                "/api/admin/users/it_no_such_user_" + suffix + "/group",
                Map.of("groupId", groupId), admin);
        assertThat(missingTarget.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(missingTarget.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        // 目标是 ADMIN → 40000（管理员不属于任何组）
        String targetAdminId = data(get("/api/users/me", admin)).get("userId").toString();
        ResponseEntity<Map> adminTarget = post(
                "/api/admin/users/" + targetAdminId + "/group", Map.of("groupId", groupId), admin);
        assertThat(adminTarget.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(adminTarget.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        // 组不存在 → 40419
        ResponseEntity<Map> unknownGroup = post(
                "/api/admin/users/" + playerId + "/group",
                Map.of("groupId", "it_no_such_group_" + suffix), admin);
        assertThat(unknownGroup.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(unknownGroup.getBody().get("code")).isEqualTo(ErrorCode.SHOP_GROUP_NOT_FOUND.code());

        // 组缺失 → 40000
        ResponseEntity<Map> noGroup = post(
                "/api/admin/users/" + playerId + "/group", Map.of(), admin);
        assertThat(noGroup.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(noGroup.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        // 组停用 → 40902
        String disabledGroupId = createShopGroup(admin, "改组停用组_" + suffix);
        post("/api/admin/shop-groups/" + disabledGroupId + "/disable", null, admin);
        ResponseEntity<Map> disabledGroup = post(
                "/api/admin/users/" + playerId + "/group",
                Map.of("groupId", disabledGroupId), admin);
        assertThat(disabledGroup.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(disabledGroup.getBody().get("code"))
                .isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());

        // 被拒的改组一次都没落库：玩家仍在原来的好组
        assertThat(jdbc.queryForObject(
                "select group_id from public.t_user where user_id = ?", String.class, playerId))
                .isEqualTo(groupId);
    }

    // ---------- 辅助 ----------

    private String admin(String loginPrefix) {
        return createUserAndLogin(loginPrefix + suffix, Roles.ADMIN);
    }

    private Map<String, Object> rowOf(List<Map<String, Object>> rows, String groupId) {
        return rows.stream()
                .filter(row -> groupId.equals(row.get("groupId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("列表里没有分组 " + groupId));
    }
}
