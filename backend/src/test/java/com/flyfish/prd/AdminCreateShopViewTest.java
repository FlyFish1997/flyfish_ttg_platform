package com.flyfish.prd;

import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 23（D45，契约 §30.3）：`POST /api/admin/shops` 的响应改 `AdminUserView`。
 *
 * 为什么单开一个测试类：这条改的是**既有接口的出参形状**，最容易出现"库里写对了、
 * 回给前端的还是旧视图"——只看 HTTP 200 看不出来。这里直接断言字段集合与取值。
 *
 * 同时钉住另一半：`GET /api/users/me` **不许**跟着长出 `groupId` / `groupName`
 * （契约明确「`/api/users/me` 形状不变」；共用 record 顺手改形状是这里最容易犯的错）。
 */
class AdminCreateShopViewTest extends AbstractApiTest {

    private static final String SHOP_PASSWORD = "Shop12345";

    /** `AdminUserView` = `UserProfile` 的 11 个字段 + `groupId` / `groupName`（契约 §29.3 / §30.3）。 */
    private static final Set<String> ADMIN_VIEW_FIELDS = Set.of(
            "userId", "userType", "loginName", "nickname", "phone",
            "avatarUrl", "gender", "intro", "status", "lastLoginAt", "createdAt",
            "groupId", "groupName");

    /** `UserProfile`：`/api/users/me` 的形状，批次 23 不改它。 */
    private static final Set<String> PROFILE_FIELDS = Set.of(
            "userId", "userType", "loginName", "nickname", "phone",
            "avatarUrl", "gender", "intro", "status", "lastLoginAt", "createdAt");

    @Test
    void createShopResponseCarriesGroupIdAndName() {
        String admin = createUserAndLogin("it_csv_admin_" + suffix, Roles.ADMIN);
        String groupName = "建店回报组_" + suffix;
        String groupId = createShopGroup(admin, groupName);
        String loginName = "it_csv_shop_" + suffix;

        ResponseEntity<Map> resp = post("/api/admin/shops", Map.of(
                "loginName", loginName,
                "password", SHOP_PASSWORD,
                "nickname", "有组店家",
                "groupId", groupId), admin);

        assertThat(resp.getStatusCode()).as("管理员建店家应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);

        Map<String, Object> view = data(resp);
        assertThat(view.keySet()).as("建店家响应必须是 AdminUserView（13 字段，含分组两列）")
                .isEqualTo(ADMIN_VIEW_FIELDS);
        assertThat(view.get("userType")).isEqualTo(Roles.SHOP);
        assertThat(view.get("loginName")).isEqualTo(loginName);
        assertThat(view.get("nickname")).isEqualTo("有组店家");
        // 值也要对：只回个字段名、里面是 null 不算数
        assertThat(view.get("groupId")).isEqualTo(groupId);
        assertThat(view.get("groupName")).isEqualTo(groupName);

        // 响应里的分组与库里一致（不是只把请求体回显回来）
        assertThat(jdbc.queryForObject(
                "select group_id from public.t_user where user_id = ?",
                String.class, view.get("userId").toString()))
                .isEqualTo(groupId);
    }

    @Test
    void usersMeShapeDoesNotGainGroupFields() {
        String admin = createUserAndLogin("it_csv_me_admin_" + suffix, Roles.ADMIN);
        String groupName = "建店回报组_" + suffix;
        String groupId = createShopGroup(admin, groupName);
        String loginName = "it_csv_me_" + suffix;

        ResponseEntity<Map> created = post("/api/admin/shops", Map.of(
                "loginName", loginName,
                "password", SHOP_PASSWORD,
                "groupId", groupId), admin);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);

        String shopToken = login(loginName, SHOP_PASSWORD);
        Map<String, Object> me = data(get("/api/users/me", shopToken));

        assertThat(me.keySet()).as("/api/users/me 仍是 UserProfile 的 11 字段")
                .isEqualTo(PROFILE_FIELDS);
        assertThat(me).doesNotContainKeys("groupId", "groupName");
    }
}
