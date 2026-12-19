package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 内容创作 · 人格的真实 HTTP 集成测试：CRUD、搜索、软删除、字段校验与归属权限。
 */
class PersonaFlowTest extends AbstractApiTest {

    private record Account(String userId, String loginName, String token) {
    }

    private Account account(String role, String loginName) {
        UserEntity user = userService.createUser(loginName, DEFAULT_PASSWORD, loginName, role);
        return new Account(user.getUserId(), loginName, login(loginName, DEFAULT_PASSWORD));
    }

    private Map<String, Object> body(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return map;
    }

    private ResponseEntity<Map> delete(String path, String token) {
        return exchange(HttpMethod.DELETE, path, null, token);
    }

    /** 用 UriBuilder 正确编码 query（直接拼 %20 会被 RestClient 再编码一次）。 */
    private ResponseEntity<Map> list(String token, String keyword, String status) {
        RestClient.RequestHeadersSpec<?> spec = client.get()
                .uri(ub -> {
                    ub.path("/api/personas");
                    if (keyword != null) {
                        ub.queryParam("keyword", keyword);
                    }
                    if (status != null) {
                        ub.queryParam("status", status);
                    }
                    return ub.build();
                })
                .accept(org.springframework.http.MediaType.APPLICATION_JSON);
        if (token != null) {
            spec.header("Authorization", "Bearer " + token);
        }
        return spec.retrieve().onStatus(s -> true, (req, res) -> {
        }).toEntity(Map.class);
    }

    private static int codeOf(ResponseEntity<Map> response) {
        return Integer.parseInt(String.valueOf(response.getBody().get("code")));
    }

    private String createWorldview(String token, String title) {
        ResponseEntity<Map> resp = post("/api/worldviews", Map.of("worldviewTitle", title), token);
        assertThat(resp.getStatusCode()).as("建世界观应成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("worldviewId").toString();
    }

    @Test
    void personaCrudSearchEnableDisableAndSoftDeleteFlow() {
        Account shop = account(Roles.SHOP, "it_persona_crud_" + suffix);
        String wv1 = createWorldview(shop.token(), "人格世界观-" + suffix);
        String wv2 = createWorldview(shop.token(), "第二世界观-" + suffix);

        // 创建：必须挂靠可见世界观；初始 ENABLED，creatorId 服务端填，标签归一（中英文逗号、去重、去空白）
        ResponseEntity<Map> created = post("/api/personas", body(
                "personaName", "Gatekeeper-" + suffix,
                "worldviewId", wv1,
                "title", "Cold Gate",
                "description", "keeps the north gate in winter",
                "tags", "守门人， 冷静,guard，守门人"), shop.token());
        assertThat(created.getStatusCode()).as("创建人格应成功：%s", created.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> p1 = data(created);
        String id1 = String.valueOf(p1.get("personaId"));
        assertThat(id1).isNotBlank().hasSizeLessThanOrEqualTo(32);
        assertThat(p1.get("personaName")).isEqualTo("Gatekeeper-" + suffix);
        assertThat(p1.get("title")).isEqualTo("Cold Gate");
        assertThat(p1.get("description")).isEqualTo("keeps the north gate in winter");
        assertThat(p1).as("人格只保留 description（人格介绍），不再有 systemPrompt").doesNotContainKey("systemPrompt");
        assertThat(String.valueOf(created.getBody())).doesNotContain("systemPrompt").doesNotContain("system_prompt");
        assertThat(p1.get("tags")).isEqualTo("守门人,冷静,guard");
        assertThat(p1.get("status")).isEqualTo("ENABLED");
        assertThat(p1.get("creatorId")).isEqualTo(shop.userId());
        assertThat(p1.get("worldviewId")).isEqualTo(wv1);
        assertThat(p1.get("worldviewName")).isEqualTo("人格世界观-" + suffix);
        assertThat(p1.get("aiCenterPersonaId")).isNull();
        assertThat(p1.get("createdAt")).isNotNull();
        assertThat(p1.get("updatedAt")).isNotNull();

        String id2 = String.valueOf(data(post("/api/personas", body(
                "personaName", "TravelGuide-" + suffix, "worldviewId", wv1, "title", "Guide",
                "description", "helps travellers", "tags", "guide"), shop.token())).get("personaId"));
        assertThat(id2).isNotBlank().isNotEqualTo(id1);

        // 列表：只自己的未删除；关键词多词 AND（大小写不敏感）；status 过滤
        List<Map<String, Object>> all = dataList(get("/api/personas", shop.token()));
        assertThat(all).extracting(m -> m.get("personaId")).contains(id1, id2);
        assertThat(all).allSatisfy(m -> {
            assertThat(m.get("worldviewId")).isEqualTo(wv1);
            assertThat(m.get("worldviewName")).isEqualTo("人格世界观-" + suffix);
            assertThat(m).containsKey("aiCenterPersonaId");
        });
        List<Map<String, Object>> byKeyword = dataList(list(shop.token(), "NORTH guard", null));
        assertThat(byKeyword).extracting(m -> m.get("personaId")).containsExactly(id1);
        assertThat(dataList(list(shop.token(), "guide gate", null))).isEmpty();
        assertThat(dataList(list(shop.token(), "守门人", null)))
                .extracting(m -> m.get("personaId")).containsExactly(id1);

        // 停用 / 启用（幂等），停用状态仍可编辑
        ResponseEntity<Map> disabled = post("/api/personas/" + id1 + "/disable", Map.of(), shop.token());
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(disabled).get("status")).isEqualTo("DISABLED");
        assertThat(dataList(list(shop.token(), null, "DISABLED")))
                .extracting(m -> m.get("personaId")).containsExactly(id1);
        assertThat(dataList(list(shop.token(), null, "ENABLED")))
                .extracting(m -> m.get("personaId")).containsExactly(id2);

        ResponseEntity<Map> updated = put("/api/personas/" + id1, body(
                "personaName", "GatekeeperRenamed-" + suffix,
                "worldviewId", wv2,
                "title", "",
                "description", "Updated persona introduction",
                "tags", "guide, reliable,guide"), shop.token());
        assertThat(updated.getStatusCode()).as("停用状态可编辑：%s", updated.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> p1Updated = data(updated);
        assertThat(p1Updated.get("personaName")).isEqualTo("GatekeeperRenamed-" + suffix);
        assertThat(p1Updated.get("title")).isNull();
        assertThat(p1Updated.get("description")).isEqualTo("Updated persona introduction");
        assertThat(p1Updated).doesNotContainKey("systemPrompt");
        assertThat(p1Updated.get("tags")).isEqualTo("guide,reliable");
        assertThat(p1Updated.get("status")).isEqualTo("DISABLED");
        assertThat(p1Updated.get("worldviewId")).isEqualTo(wv2);
        assertThat(p1Updated.get("worldviewName")).isEqualTo("第二世界观-" + suffix);
        assertThat(data(get("/api/personas/" + id1, shop.token())).get("personaName"))
                .isEqualTo("GatekeeperRenamed-" + suffix);

        ResponseEntity<Map> enabled = post("/api/personas/" + id1 + "/enable", Map.of(), shop.token());
        assertThat(data(enabled).get("status")).isEqualTo("ENABLED");
        assertThat(data(post("/api/personas/" + id1 + "/enable", Map.of(), shop.token())).get("status"))
                .isEqualTo("ENABLED");

        // 软删除：行保留且置 DELETED；列表 / 详情 / 修改 / 启停 / 再删除全部不可用
        ResponseEntity<Map> deleted = delete("/api/personas/" + id1, shop.token());
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(deleted).get("status")).isEqualTo("DELETED");
        assertThat(jdbc.queryForObject("select status from public.t_persona where persona_id = ?", String.class, id1))
                .isEqualTo("DELETED");
        assertThat(dataList(get("/api/personas", shop.token()))).extracting(m -> m.get("personaId"))
                .doesNotContain(id1).contains(id2);
        for (ResponseEntity<Map> resp : List.of(
                get("/api/personas/" + id1, shop.token()),
                put("/api/personas/" + id1, body("personaName", "no"), shop.token()),
                post("/api/personas/" + id1 + "/enable", Map.of(), shop.token()),
                post("/api/personas/" + id1 + "/disable", Map.of(), shop.token()),
                delete("/api/personas/" + id1, shop.token()))) {
            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(codeOf(resp)).isEqualTo(ErrorCode.PERSONA_NOT_FOUND.code());
        }
    }

    @Test
    void personaFieldValidationRejectsBadInputWithoutPersisting() {
        Account shop = account(Roles.SHOP, "it_persona_val_" + suffix);
        String wv = createWorldview(shop.token(), "校验世界观-" + suffix);
        int before = jdbc.queryForObject("select count(*) from public.t_persona where creator_id = ?",
                Integer.class, shop.userId());

        List<Map<String, Object>> invalidCreates = List.of(
                body("personaName", "no-worldview"),
                body("personaName", "blank-worldview", "worldviewId", ""),
                body("personaName", "blank-worldview2", "worldviewId", "   "),
                body("personaName", "", "worldviewId", wv),
                body("personaName", "   ", "worldviewId", wv),
                body("title", "no name"),
                body("personaName", "x".repeat(201), "worldviewId", wv),
                body("personaName", "ok", "worldviewId", wv, "title", "x".repeat(201)),
                body("personaName", "ok", "worldviewId", wv, "description", "x".repeat(4001)),
                body("personaName", "ok", "worldviewId", wv, "tags", "x".repeat(1001)),
                body("personaName", "ok", "worldviewId", "x".repeat(33)));
        for (Map<String, Object> req : invalidCreates) {
            ResponseEntity<Map> resp = post("/api/personas", req, shop.token());
            assertThat(resp.getStatusCode()).as("非法创建请求应 400：%s", req.keySet()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(codeOf(resp)).isEqualTo(ErrorCode.PARAM_INVALID.code());
        }
        assertThat(jdbc.queryForObject("select count(*) from public.t_persona where creator_id = ?",
                Integer.class, shop.userId())).isEqualTo(before);

        // 世界观必须存在且当前用户可见（不存在 / 别人的 / 不可见 → 40425）
        assertThat(codeOf(post("/api/personas", body("personaName", "ghost", "worldviewId", "missing-" + suffix),
                shop.token()))).isEqualTo(ErrorCode.WORLDVIEW_NOT_FOUND.code());
        Account other = account(Roles.SHOP, "it_persona_other_" + suffix);
        String otherWv = createWorldview(other.token(), "别人的世界观-" + suffix);
        assertThat(codeOf(post("/api/personas", body("personaName", "hijack-wv", "worldviewId", otherWv),
                shop.token()))).isEqualTo(ErrorCode.WORLDVIEW_NOT_FOUND.code());

        String id = String.valueOf(data(post("/api/personas",
                body("personaName", "Valid-" + suffix, "worldviewId", wv), shop.token())).get("personaId"));
        assertThat(codeOf(put("/api/personas/" + id, body("personaName", " "), shop.token())))
                .isEqualTo(ErrorCode.PARAM_INVALID.code());
        assertThat(codeOf(put("/api/personas/" + id, body("worldviewId", ""), shop.token())))
                .isEqualTo(ErrorCode.PARAM_INVALID.code());
        assertThat(codeOf(put("/api/personas/" + id, body("worldviewId", otherWv), shop.token())))
                .isEqualTo(ErrorCode.WORLDVIEW_NOT_FOUND.code());
        assertThat(codeOf(put("/api/personas/" + id, body("tags", "x".repeat(1001)), shop.token())))
                .isEqualTo(ErrorCode.PARAM_INVALID.code());
        assertThat(codeOf(list(shop.token(), null, "DELETED")))
                .isEqualTo(ErrorCode.PARAM_INVALID.code());
        assertThat(codeOf(list(shop.token(), "x".repeat(201), null)))
                .isEqualTo(ErrorCode.PARAM_INVALID.code());
        assertThat(data(get("/api/personas/" + id, shop.token())).get("personaName"))
                .as("被拒的更新不得部分落库").isEqualTo("Valid-" + suffix);
    }

    @Test
    void personaIsOwnerOnlyAndShopRoleOnlyEvenForAdmin() {
        Account shopA = account(Roles.SHOP, "it_persona_ownA_" + suffix);
        Account shopB = account(Roles.SHOP, "it_persona_ownB_" + suffix);
        Account admin = account(Roles.ADMIN, "it_persona_admin_" + suffix);
        Account player = account(Roles.PLAYER, "it_persona_player_" + suffix);

        String wvA = createWorldview(shopA.token(), "A的世界观-" + suffix);
        String wvAdmin = createWorldview(admin.token(), "管理员的世界观-" + suffix);
        String id = String.valueOf(data(post("/api/personas",
                body("personaName", "Private-" + suffix, "worldviewId", wvA), shopA.token())).get("personaId"));

        // 同角色他人：列表看不到；详情 / 改 / 删 / 启停都是 40302
        assertThat(dataList(get("/api/personas", shopB.token()))).extracting(m -> m.get("personaId"))
                .doesNotContain(id);
        for (ResponseEntity<Map> resp : List.of(
                get("/api/personas/" + id, shopB.token()),
                put("/api/personas/" + id, body("personaName", "hack"), shopB.token()),
                post("/api/personas/" + id + "/disable", Map.of(), shopB.token()),
                post("/api/personas/" + id + "/enable", Map.of(), shopB.token()),
                delete("/api/personas/" + id, shopB.token()))) {
            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(codeOf(resp)).isEqualTo(ErrorCode.NOT_OWNER.code());
        }
        assertThat(jdbc.queryForObject("select status from public.t_persona where persona_id = ?", String.class, id))
                .isEqualTo("ENABLED");

        // 管理员不跨用户管理：只看到自己的，读别人的也是 40302
        assertThat(dataList(get("/api/personas", admin.token()))).extracting(m -> m.get("personaId"))
                .doesNotContain(id);
        assertThat(codeOf(get("/api/personas/" + id, admin.token()))).isEqualTo(ErrorCode.NOT_OWNER.code());
        String adminOwn = String.valueOf(data(post("/api/personas",
                body("personaName", "AdminOwn-" + suffix, "worldviewId", wvAdmin), admin.token())).get("personaId"));
        assertThat(dataList(get("/api/personas", admin.token()))).extracting(m -> m.get("personaId"))
                .containsExactly(adminOwn);
        // 管理员创建人格也沿用世界观可见性：未授权给自己的店家世界观不可挂靠
        ResponseEntity<Map> adminHijackWv = post("/api/personas",
                body("personaName", "AdminBadWv-" + suffix, "worldviewId", wvA), admin.token());
        assertThat(codeOf(adminHijackWv)).isEqualTo(ErrorCode.WORLDVIEW_NOT_FOUND.code());

        // 玩家 / 匿名：40300 / 40100
        assertThat(codeOf(get("/api/personas", player.token()))).isEqualTo(ErrorCode.FORBIDDEN.code());
        assertThat(codeOf(post("/api/personas", body("personaName", "x", "worldviewId", wvA), player.token())))
                .isEqualTo(ErrorCode.FORBIDDEN.code());
        assertThat(codeOf(get("/api/personas/" + id, player.token()))).isEqualTo(ErrorCode.FORBIDDEN.code());
        assertThat(get("/api/personas", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(post("/api/personas", body("personaName", "x", "worldviewId", wvA), null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // 不存在的 id：40435
        ResponseEntity<Map> missing = get("/api/personas/no-such-" + suffix, shopA.token());
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(codeOf(missing)).isEqualTo(ErrorCode.PERSONA_NOT_FOUND.code());
    }
}
