package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 管理员 AI 中心配置 + 世界观同步的真实 HTTP 集成测试（RANDOM_PORT + 本机 HttpServer 桩）。
 *
 * <p>配置为平台级固定单行（admin_id=PLATFORM），任一管理员保存、所有管理员与店家同步共用；Token 在库里是
 * AES-256-GCM 密文，响应永不回显；创建者本人或管理员同步时用平台 Token 作为 Bearer 发到约定路径，
 * 世界观按创建者身份拼维度，成功后只回写 AI 中心返回的 ID，任何失败不改旧 id。
 */
class AiCenterConfigAndSyncFlowTest extends AbstractApiTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String SYNC_PATH = "/api/integration/worldviews/sync";
    private static final String PERSONA_SYNC_PATH = "/api/integration/personas/sync";

    private record Account(String userId, String loginName, String token) {
    }

    /** 平台配置是全局单行：每个用例从「平台未配置」开始，避免其它用例留下的平台行影响断言。 */
    @BeforeEach
    void resetPlatformAiCenterConfig() {
        jdbc.update("delete from public.t_ai_center_admin_config");
    }

    @Test
    void aiCenterConfigIsPlatformSharedShopReadableTokenEncryptedNeverEchoedAndBlankUpdatePreservesIt() {
        Account admin = account(Roles.ADMIN, "it_aic_adm_" + suffix);
        Account admin2 = account(Roles.ADMIN, "it_aic_adm2_" + suffix);
        Account shop = account(Roles.SHOP, "it_aic_shop_" + suffix);
        Account player = account(Roles.PLAYER, "it_aic_ply_" + suffix);

        // GET 四项非敏感视图：未登录 401、玩家 40300、店家与管理员可读同一份；PUT 仍仅 ADMIN
        assertThat(get("/api/admin/ai-center-config", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(codeOf(get("/api/admin/ai-center-config", player.token()))).isEqualTo(ErrorCode.FORBIDDEN.code());
        assertThat(get("/api/admin/ai-center-config", shop.token()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(codeOf(put("/api/admin/ai-center-config",
                Map.of("baseUrl", "http://127.0.0.1:1", "aiCenterUserId", "x", "authToken", "t"), shop.token())))
                .isEqualTo(ErrorCode.FORBIDDEN.code());
        assertThat(codeOf(put("/api/admin/ai-center-config",
                Map.of("baseUrl", "http://127.0.0.1:1", "aiCenterUserId", "x", "authToken", "t"), player.token())))
                .isEqualTo(ErrorCode.FORBIDDEN.code());
        assertThat(get("/api/admin/ai-center-config", admin.token()).getStatusCode()).isEqualTo(HttpStatus.OK);

        // 平台默认未配置：字段恰好四项，无 token 字段；管理员与店家读到同一份
        ResponseEntity<Map> initial = get("/api/admin/ai-center-config", admin.token());
        Map<String, Object> empty = data(initial);
        assertThat(empty).containsOnlyKeys("baseUrl", "aiCenterUserId", "hasAuthToken", "configured");
        assertThat(empty.get("baseUrl")).isEqualTo("");
        assertThat(empty.get("aiCenterUserId")).isEqualTo("");
        assertThat(empty.get("hasAuthToken")).isEqualTo(false);
        assertThat(empty.get("configured")).isEqualTo(false);
        assertThat(String.valueOf(initial.getBody())).doesNotContain("authToken\":\"").doesNotContain("v1:");
        assertThat(data(get("/api/admin/ai-center-config", shop.token()))).isEqualTo(empty);

        String token1 = "aic-secret-token-1-" + suffix + "-QA9z";
        String baseUrl = "http://127.0.0.1:18080/";
        ResponseEntity<Map> saved = put("/api/admin/ai-center-config",
                Map.of("baseUrl", baseUrl, "aiCenterUserId", "aic-admin-" + suffix, "authToken", token1), admin.token());
        assertThat(saved.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> view = data(saved);
        assertThat(view).containsOnlyKeys("baseUrl", "aiCenterUserId", "hasAuthToken", "configured");
        assertThat(view.get("baseUrl")).isEqualTo("http://127.0.0.1:18080");
        assertThat(view.get("aiCenterUserId")).isEqualTo("aic-admin-" + suffix);
        assertThat(view.get("hasAuthToken")).isEqualTo(true);
        assertThat(view.get("configured")).isEqualTo(true);
        assertThat(String.valueOf(saved.getBody())).doesNotContain(token1).doesNotContain("v1:");

        // 全平台固定单行：主键恒为 PLATFORM，不按管理员 user_id 落行
        assertThat(jdbc.queryForObject("select count(*) from public.t_ai_center_admin_config", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select admin_id from public.t_ai_center_admin_config", String.class))
                .isEqualTo("PLATFORM");
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_ai_center_admin_config where admin_id in (?, ?)",
                Integer.class, admin.userId(), admin2.userId())).isZero();
        String cipher1 = jdbc.queryForObject(
                "select auth_token_cipher from public.t_ai_center_admin_config where admin_id = ?",
                String.class, "PLATFORM");
        assertThat(cipher1).startsWith("v1:").isNotEqualTo(token1).doesNotContain(token1);
        assertThat(cipher1.length()).isGreaterThan(token1.length());
        assertThat(jdbc.queryForObject("select base_url from public.t_ai_center_admin_config where admin_id = ?",
                String.class, "PLATFORM")).isEqualTo("http://127.0.0.1:18080");

        // 任一管理员（admin2）PUT 同一平台行；Token 留空保留旧密文；店家 GET 看到同一份更新
        ResponseEntity<Map> kept = put("/api/admin/ai-center-config",
                Map.of("baseUrl", "http://127.0.0.1:18081/", "aiCenterUserId", "aic-admin2-" + suffix, "authToken", ""),
                admin2.token());
        Map<String, Object> keptView = data(kept);
        assertThat(keptView.get("baseUrl")).isEqualTo("http://127.0.0.1:18081");
        assertThat(keptView.get("aiCenterUserId")).isEqualTo("aic-admin2-" + suffix);
        assertThat(keptView.get("hasAuthToken")).isEqualTo(true);
        assertThat(keptView.get("configured")).isEqualTo(true);
        assertThat(jdbc.queryForObject(
                "select auth_token_cipher from public.t_ai_center_admin_config where admin_id = ?",
                String.class, "PLATFORM")).isEqualTo(cipher1);
        Map<String, Object> shopView = data(get("/api/admin/ai-center-config", shop.token()));
        assertThat(shopView).isEqualTo(keptView);
        assertThat(shopView).containsOnlyKeys("baseUrl", "aiCenterUserId", "hasAuthToken", "configured");
        assertThat(String.valueOf(get("/api/admin/ai-center-config", shop.token()).getBody()))
                .doesNotContain(token1).doesNotContain("v1:");
        assertThat(data(get("/api/admin/ai-center-config", admin.token())).get("aiCenterUserId"))
                .isEqualTo("aic-admin2-" + suffix);

        // 同一 Token 再存一次因随机 IV 密文不同，仍只有 PLATFORM 一行
        put("/api/admin/ai-center-config",
                Map.of("baseUrl", "http://127.0.0.1:18082", "aiCenterUserId", "other-aic", "authToken", token1),
                admin.token());
        String cipher1Again = jdbc.queryForObject(
                "select auth_token_cipher from public.t_ai_center_admin_config where admin_id = ?",
                String.class, "PLATFORM");
        assertThat(cipher1Again).startsWith("v1:").isNotEqualTo(cipher1).doesNotContain(token1);

        String token2 = "aic-secret-token-2-" + suffix + "-Z7x";
        put("/api/admin/ai-center-config",
                Map.of("baseUrl", "http://127.0.0.1:18083", "aiCenterUserId", "aic-admin-other", "authToken", token2),
                admin2.token());
        assertThat(jdbc.queryForObject("select count(*) from public.t_ai_center_admin_config", Integer.class))
                .isEqualTo(1);
        assertThat(data(get("/api/admin/ai-center-config", admin.token())).get("aiCenterUserId"))
                .isEqualTo("aic-admin-other");
        assertThat(data(get("/api/admin/ai-center-config", shop.token())).get("aiCenterUserId"))
                .isEqualTo("aic-admin-other");
    }

    @Test
    void configRejectsInvalidFieldsAndPartialConfigIsNotConfigured() {
        Account admin = account(Roles.ADMIN, "it_aic_val_" + suffix);
        for (String bad : List.of("not-a-url", "ftp://127.0.0.1:1", "http://user:pw@127.0.0.1:1",
                "http://127.0.0.1:1/?q=1", "http://127.0.0.1:1/#frag")) {
            ResponseEntity<Map> resp = put("/api/admin/ai-center-config",
                    Map.of("baseUrl", bad, "aiCenterUserId", "u", "authToken", "t"), admin.token());
            assertThat(codeOf(resp)).as("非法地址 %s 应 40000", bad).isEqualTo(ErrorCode.PARAM_INVALID.code());
        }
        ResponseEntity<Map> badUser = put("/api/admin/ai-center-config",
                Map.of("baseUrl", "http://127.0.0.1:1", "aiCenterUserId", "a/b", "authToken", "t"), admin.token());
        assertThat(codeOf(badUser)).isEqualTo(ErrorCode.PARAM_INVALID.code());

        // 只填地址和用户 ID、没给过 Token：configured=false
        Map<String, Object> partial = data(put("/api/admin/ai-center-config",
                Map.of("baseUrl", "http://127.0.0.1:1/", "aiCenterUserId", "u", "authToken", ""), admin.token()));
        assertThat(partial.get("hasAuthToken")).isEqualTo(false);
        assertThat(partial.get("configured")).isEqualTo(false);
        assertThat(jdbc.queryForObject(
                "select auth_token_cipher from public.t_ai_center_admin_config where admin_id = ?",
                String.class, "PLATFORM")).isNull();

        Map<String, Object> withToken = data(put("/api/admin/ai-center-config",
                Map.of("baseUrl", "http://127.0.0.1:1", "aiCenterUserId", "u", "authToken", "tok"), admin.token()));
        assertThat(withToken.get("configured")).isEqualTo(true);
        // 清空非敏感字段后 configured=false，且旧 Token 仍保留（hasAuthToken=true）
        Map<String, Object> cleared = data(put("/api/admin/ai-center-config",
                Map.of("baseUrl", "", "aiCenterUserId", "", "authToken", ""), admin.token()));
        assertThat(cleared.get("hasAuthToken")).isEqualTo(true);
        assertThat(cleared.get("configured")).isEqualTo(false);
        assertThat(cleared.get("baseUrl")).isEqualTo("");
    }

    @Test
    void adminSyncsAdminAndShopWorldviewsWithCorrectDimensionHeadersAndUpdateSemantics() throws Exception {
        Account admin = account(Roles.ADMIN, "it_aic_syncadm_" + suffix);
        Account shop = account(Roles.SHOP, "it_aic_syncshop_" + suffix);
        String token = "Bearer-secret-" + suffix;
        try (AiCenterStub stub = new AiCenterStub()) {
            configure(admin, stub.baseUrl(), "aic-admin-" + suffix, token);

            String shopWv = createWorldview(shop.token(), "店家世界观-" + suffix, "初稿正文");
            String adminWv = createWorldview(admin.token(), "管理员世界观-" + suffix, "管理员的正文");

            // ---- 店家世界观：维度 adminId/shopCreatorId，首次 worldviewId=null ----
            stub.enqueue(200, syncOk("aic-wv-shop-1"));
            ResponseEntity<Map> first = post("/api/worldviews/" + shopWv + "/sync-ai-center", Map.of(), admin.token());
            assertThat(first.getStatusCode()).as("同步应成功：%s", first.getBody()).isEqualTo(HttpStatus.OK);
            Map<String, Object> firstView = data(first);
            assertThat(firstView.get("worldviewId")).isEqualTo(shopWv);
            assertThat(firstView.get("aiCenterWorldviewId")).isEqualTo("aic-wv-shop-1");
            assertThat(jdbc.queryForObject(
                    "select ai_center_worldview_id from public.t_worldview where worldview_id = ?",
                    String.class, shopWv)).isEqualTo("aic-wv-shop-1");

            RecordedRequest req1 = stub.singleRequest();
            assertThat(req1.method()).isEqualTo("POST");
            assertThat(req1.path()).isEqualTo(SYNC_PATH);
            assertThat(req1.authorization()).isEqualTo("Bearer " + token);
            assertThat(req1.contentType()).startsWith("application/json");
            Map<String, Object> body1 = req1.json();
            assertThat(body1).containsOnlyKeys("worldviewId", "externalId", "dimension", "name", "content");
            assertThat(body1.get("worldviewId")).isNull();
            assertThat(body1.get("externalId")).isEqualTo(shopWv);
            assertThat(body1.get("dimension")).isEqualTo("aic-admin-" + suffix + "/" + shop.userId());
            assertThat(body1.get("name")).isEqualTo("店家世界观-" + suffix);
            assertThat(body1.get("content")).isEqualTo("初稿正文");

            // 留空 Token 保存后旧 Token 仍可用；内容修改后再次同步必须带已保存 id 作为更新
            ResponseEntity<Map> keep = put("/api/admin/ai-center-config",
                    Map.of("baseUrl", stub.baseUrl(), "aiCenterUserId", "aic-admin-" + suffix, "authToken", ""),
                    admin.token());
            assertThat(data(keep).get("hasAuthToken")).isEqualTo(true);
            put("/api/worldviews/" + shopWv,
                    Map.of("worldviewTitle", "店家世界观改-" + suffix, "worldviewContent", "二稿正文"), shop.token());
            stub.enqueue(200, syncOk("aic-wv-shop-2"));
            ResponseEntity<Map> second = post("/api/worldviews/" + shopWv + "/sync-ai-center", Map.of(), admin.token());
            assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(data(second).get("aiCenterWorldviewId")).isEqualTo("aic-wv-shop-2");
            RecordedRequest req2 = stub.singleRequest();
            assertThat(req2.authorization()).isEqualTo("Bearer " + token);
            Map<String, Object> body2 = req2.json();
            assertThat(body2.get("worldviewId")).isEqualTo("aic-wv-shop-1");
            assertThat(body2.get("externalId")).isEqualTo(shopWv);
            assertThat(body2.get("name")).isEqualTo("店家世界观改-" + suffix);
            assertThat(body2.get("content")).isEqualTo("二稿正文");
            assertThat(jdbc.queryForObject(
                    "select ai_center_worldview_id from public.t_worldview where worldview_id = ?",
                    String.class, shopWv)).isEqualTo("aic-wv-shop-2");

            // ---- 管理员创建的世界观：维度两段都是当前配置的 aicenter 用户 ID ----
            stub.enqueue(200, "{\"code\":0,\"message\":\"OK\",\"data\":{\"worldviewId\":\"aic-wv-admin-1\",\"created\":true}}");
            ResponseEntity<Map> adminSync = post("/api/worldviews/" + adminWv + "/sync-ai-center", Map.of(), admin.token());
            assertThat(adminSync.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(data(adminSync).get("aiCenterWorldviewId")).isEqualTo("aic-wv-admin-1");
            RecordedRequest req3 = stub.singleRequest();
            Map<String, Object> body3 = req3.json();
            assertThat(body3.get("worldviewId")).isNull();
            assertThat(body3.get("externalId")).isEqualTo(adminWv);
            assertThat(body3.get("dimension")).isEqualTo("aic-admin-" + suffix + "/aic-admin-" + suffix);
            assertThat(body3.get("content")).isEqualTo("管理员的正文");

            // GET 详情 / 列表都带同一新字段（店家看自己的世界观，管理员看自己的；管理员可同步任意但既有读可见性不变）
            assertThat(data(get("/api/worldviews/" + shopWv, shop.token())).get("aiCenterWorldviewId"))
                    .isEqualTo("aic-wv-shop-2");
            ResponseEntity<Map> mine = get("/api/worldviews", admin.token());
            Map<String, Object> adminRow = dataList(mine).stream()
                    .filter(m -> adminWv.equals(m.get("worldviewId"))).findFirst().orElseThrow();
            assertThat(adminRow.get("aiCenterWorldviewId")).isEqualTo("aic-wv-admin-1");
        }
    }

    @Test
    void syncGateRequiresOwnerOrAdminAndPlatformConfigAndDoesNotCallAiCenterWhenRejected() throws Exception {
        Account admin = account(Roles.ADMIN, "it_aic_gateadm_" + suffix);
        Account shopOwner = account(Roles.SHOP, "it_aic_gateshop_" + suffix);
        Account shopOther = account(Roles.SHOP, "it_aic_gateother_" + suffix);
        Account player = account(Roles.PLAYER, "it_aic_gateply_" + suffix);
        String wv = createWorldview(shopOwner.token(), "门禁世界观-" + suffix, "正文");
        String adminWv = createWorldview(admin.token(), "门禁管理员世界观-" + suffix, "正文");
        try (AiCenterStub stub = new AiCenterStub()) {
            // 平台未配置（BeforeEach 已清空平台行）：店家创建者本人与管理员都 40000，不出站、不写 ID
            ResponseEntity<Map> ownerUnconfigured = post("/api/worldviews/" + wv + "/sync-ai-center",
                    Map.of(), shopOwner.token());
            assertThat(ownerUnconfigured.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(codeOf(ownerUnconfigured)).isEqualTo(ErrorCode.PARAM_INVALID.code());
            assertThat(String.valueOf(ownerUnconfigured.getBody().get("message")))
                    .contains("平台").contains("配置").doesNotContain("代为");
            ResponseEntity<Map> adminUnconfigured = post("/api/worldviews/" + adminWv + "/sync-ai-center",
                    Map.of(), admin.token());
            assertThat(adminUnconfigured.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(codeOf(adminUnconfigured)).isEqualTo(ErrorCode.PARAM_INVALID.code());
            assertThat(savedAiId(wv)).isNull();
            assertThat(savedAiId(adminWv)).isNull();

            // 玩家 40300 / 匿名 401，不出站
            assertThat(codeOf(post("/api/worldviews/" + wv + "/sync-ai-center", Map.of(), player.token())))
                    .isEqualTo(ErrorCode.FORBIDDEN.code());
            assertThat(post("/api/worldviews/" + wv + "/sync-ai-center", Map.of(), null).getStatusCode())
                    .isEqualTo(HttpStatus.UNAUTHORIZED);

            // 任一管理员配置平台行后：非创建者的其它店家仍 40302；不存在 40425
            configure(admin, stub.baseUrl(), "aic-gate", "tok-gate");
            ResponseEntity<Map> foreign = post("/api/worldviews/" + wv + "/sync-ai-center",
                    Map.of(), shopOther.token());
            assertThat(foreign.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(codeOf(foreign)).isEqualTo(ErrorCode.NOT_OWNER.code());

            ResponseEntity<Map> missing = post("/api/worldviews/no-such-wv-" + suffix + "/sync-ai-center",
                    Map.of(), admin.token());
            assertThat(codeOf(missing)).isEqualTo(ErrorCode.WORLDVIEW_NOT_FOUND.code());
            assertThat(stub.requestCount()).as("被拒的请求不得出站").isZero();
        }
    }

    @Test
    void shopCreatorSyncsOwnWorldviewUsingPlatformConfigAndAdminCanSyncAny() throws Exception {
        Account admin = account(Roles.ADMIN, "it_aic_wshopadm_" + suffix);
        Account shop = account(Roles.SHOP, "it_aic_wshopowner_" + suffix);
        Account shopOther = account(Roles.SHOP, "it_aic_wshopother_" + suffix);
        Account player = account(Roles.PLAYER, "it_aic_wshopplayer_" + suffix);
        String platformToken = "platform-shared-token-" + suffix;
        String wv = createWorldview(shop.token(), "店家世界观-" + suffix, "店家正文");
        try (AiCenterStub stub = new AiCenterStub()) {
            configure(admin, stub.baseUrl(), "aic-platform-user-" + suffix, platformToken);

            // 店家创建者本人使用平台配置同步自己的世界观：维度 = 平台配置的 aicenter 用户ID / 店家 PRD userId
            stub.enqueue(200, syncOk("aic-wv-owner-1"));
            ResponseEntity<Map> ownerSync = post("/api/worldviews/" + wv + "/sync-ai-center",
                    Map.of(), shop.token());
            assertThat(ownerSync.getStatusCode()).as("店家创建者同步自己的世界观应成功：%s", ownerSync.getBody())
                    .isEqualTo(HttpStatus.OK);
            assertThat(data(ownerSync).get("aiCenterWorldviewId")).isEqualTo("aic-wv-owner-1");
            assertThat(savedAiId(wv)).isEqualTo("aic-wv-owner-1");
            RecordedRequest req1 = stub.singleRequest();
            assertThat(req1.method()).isEqualTo("POST");
            assertThat(req1.path()).isEqualTo(SYNC_PATH);
            assertThat(req1.authorization()).isEqualTo("Bearer " + platformToken);
            assertThat(req1.contentType()).startsWith("application/json");
            Map<String, Object> body1 = req1.json();
            assertThat(body1.get("worldviewId")).isNull();
            assertThat(body1.get("externalId")).isEqualTo(wv);
            assertThat(body1.get("dimension")).isEqualTo("aic-platform-user-" + suffix + "/" + shop.userId());
            assertThat(body1.get("name")).isEqualTo("店家世界观-" + suffix);
            assertThat(body1.get("content")).isEqualTo("店家正文");

            // 其它店家非创建者：40302，不出站
            ResponseEntity<Map> foreign = post("/api/worldviews/" + wv + "/sync-ai-center",
                    Map.of(), shopOther.token());
            assertThat(foreign.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(codeOf(foreign)).isEqualTo(ErrorCode.NOT_OWNER.code());
            assertThat(stub.requestCount()).isZero();

            // 玩家 40300
            assertThat(codeOf(post("/api/worldviews/" + wv + "/sync-ai-center", Map.of(), player.token())))
                    .isEqualTo(ErrorCode.FORBIDDEN.code());
            assertThat(stub.requestCount()).isZero();

            // 管理员仍可同步任意店家世界观（带已保存旧 id 更新；维度仍按世界观创建者身份计算）
            stub.enqueue(200, syncOk("aic-wv-admin-updated"));
            ResponseEntity<Map> adminSync = post("/api/worldviews/" + wv + "/sync-ai-center",
                    Map.of(), admin.token());
            assertThat(adminSync.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(data(adminSync).get("aiCenterWorldviewId")).isEqualTo("aic-wv-admin-updated");
            RecordedRequest req2 = stub.singleRequest();
            assertThat(req2.authorization()).isEqualTo("Bearer " + platformToken);
            Map<String, Object> body2 = req2.json();
            assertThat(body2.get("worldviewId")).isEqualTo("aic-wv-owner-1");
            assertThat(body2.get("dimension")).isEqualTo("aic-platform-user-" + suffix + "/" + shop.userId());
            assertThat(savedAiId(wv)).isEqualTo("aic-wv-admin-updated");
        }
    }

    @Test
    void failedSyncKeepsSavedAiCenterWorldviewIdAndDoesNotLeakToken() throws Exception {
        Account admin = account(Roles.ADMIN, "it_aic_failadm_" + suffix);
        Account shop = account(Roles.SHOP, "it_aic_failshop_" + suffix);
        String token = "very-secret-fail-token-" + suffix;
        String wv = createWorldview(shop.token(), "失败不改ID-" + suffix, "正文");
        try (AiCenterStub stub = new AiCenterStub()) {
            configure(admin, stub.baseUrl(), "aic-fail-admin", token);
            stub.enqueue(200, syncOk("aic-stable-id"));
            assertThat(post("/api/worldviews/" + wv + "/sync-ai-center", Map.of(), admin.token())
                    .getStatusCode()).isEqualTo(HttpStatus.OK);
            stub.singleRequest();
            assertThat(savedAiId(wv)).isEqualTo("aic-stable-id");

            List<String[]> failures = List.of(
                    new String[]{"500", "{\"code\":500,\"message\":\"backend exploded\"}"},
                    new String[]{"200", "{\"code\":40001,\"message\":\"name rejected\"}"},
                    new String[]{"200", "{\"code\":0,\"message\":\"OK\",\"data\":{}}"},
                    new String[]{"200", "not json at all"},
                    new String[]{"401", "{\"code\":401,\"message\":\"bad token\"}"},
                    new String[]{"200", "{\"code\":0,\"data\":{\"worldviewId\":\"" + "x".repeat(33) + "\"}}"});
            for (String[] failure : failures) {
                stub.enqueue(Integer.parseInt(failure[0]), failure[1]);
                ResponseEntity<Map> resp = post("/api/worldviews/" + wv + "/sync-ai-center", Map.of(), admin.token());
                assertThat(resp.getStatusCode()).as("失败应映射为 502：%s", failure[1]).isEqualTo(HttpStatus.BAD_GATEWAY);
                assertThat(codeOf(resp)).isEqualTo(ErrorCode.AI_CENTER_BAD_RESPONSE.code());
                String message = String.valueOf(resp.getBody().get("message"));
                assertThat(message).as("错误信息不得泄露 Token").doesNotContain(token).doesNotContain("Bearer");
                assertThat(savedAiId(wv)).as("失败后已保存的 AI 中心 id 不得改变").isEqualTo("aic-stable-id");
                stub.singleRequest();
            }

            // 连接被对端立即关闭 → 50200（连接失败），仍不改 id、不回显 Token
            try (ClosingSocketServer closing = new ClosingSocketServer()) {
                put("/api/admin/ai-center-config",
                        Map.of("baseUrl", closing.baseUrl(), "aiCenterUserId", "aic-fail-admin", "authToken", ""),
                        admin.token());
                ResponseEntity<Map> resp = post("/api/worldviews/" + wv + "/sync-ai-center", Map.of(), admin.token());
                assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
                assertThat(codeOf(resp)).isEqualTo(ErrorCode.AI_CENTER_UNAVAILABLE.code());
                assertThat(String.valueOf(resp.getBody().get("message")))
                        .doesNotContain(token).doesNotContain("Bearer");
                assertThat(savedAiId(wv)).isEqualTo("aic-stable-id");
            }
        }
    }

    // ---------- 辅助 ----------

    @Test
    void adminSyncsShopAndAdminPersonasWithPayloadAndUpdateSemantics() throws Exception {
        Account admin = account(Roles.ADMIN, "it_aic_padm_" + suffix);
        Account shop = account(Roles.SHOP, "it_aic_pshop_" + suffix);
        String token = "persona-sync-secret-" + suffix;
        try (AiCenterStub stub = new AiCenterStub()) {
            configure(admin, stub.baseUrl(), "aic-persona-admin-" + suffix, token);
            String shopWv = createWorldview(shop.token(), "人格用店家世界观-" + suffix, "世界观正文");
            stub.enqueue(200, syncOk("aic-wv-for-persona"));
            assertThat(post("/api/worldviews/" + shopWv + "/sync-ai-center", Map.of(), admin.token())
                    .getStatusCode()).isEqualTo(HttpStatus.OK);
            stub.singleRequest();

            // 店家创建人格（必须挂靠自己可见的世界观）；管理员可代同步任意人格
            ResponseEntity<Map> created = post("/api/personas", Map.of(
                    "personaName", "守门人格-" + suffix,
                    "worldviewId", shopWv,
                    "title", "守门人",
                    "description", "沉默可靠：只回答必要的话。",
                    "tags", "守门,冷静"), shop.token());
            assertThat(created.getStatusCode()).as("创建人格应成功：%s", created.getBody()).isEqualTo(HttpStatus.OK);
            Map<String, Object> createdView = data(created);
            String personaId = createdView.get("personaId").toString();
            assertThat(createdView.get("worldviewId")).isEqualTo(shopWv);
            assertThat(createdView.get("worldviewName")).isEqualTo("人格用店家世界观-" + suffix);
            assertThat(createdView.get("aiCenterPersonaId")).isNull();
            assertThat(createdView).doesNotContainKey("systemPrompt");

            stub.enqueue(200, syncPersonaOk("aic-persona-1"));
            ResponseEntity<Map> synced = post("/api/personas/" + personaId + "/sync-ai-center",
                    Map.of(), admin.token());
            assertThat(synced.getStatusCode()).as("管理员同步店家创建的人格应成功：%s", synced.getBody())
                    .isEqualTo(HttpStatus.OK);
            Map<String, Object> syncedView = data(synced);
            assertThat(syncedView.get("personaId")).isEqualTo(personaId);
            assertThat(syncedView.get("aiCenterPersonaId")).isEqualTo("aic-persona-1");
            assertThat(syncedView.get("worldviewId")).isEqualTo(shopWv);
            assertThat(syncedView.get("worldviewName")).isEqualTo("人格用店家世界观-" + suffix);
            assertThat(syncedView.get("status")).isEqualTo("ENABLED");
            assertThat(savedPersonaAiId(personaId)).isEqualTo("aic-persona-1");

            RecordedRequest req1 = stub.singleRequest();
            assertThat(req1.method()).isEqualTo("POST");
            assertThat(req1.path()).isEqualTo(PERSONA_SYNC_PATH);
            assertThat(req1.authorization()).isEqualTo("Bearer " + token);
            assertThat(req1.contentType()).startsWith("application/json");
            Map<String, Object> body1 = req1.json();
            assertThat(body1).containsOnlyKeys("personaId", "externalId", "worldviewId", "name", "title",
                    "description", "tags", "enabled");
            assertThat(body1).as("同步请求不再发送 systemPrompt").doesNotContainKey("systemPrompt");
            assertThat(req1.body()).doesNotContain("systemPrompt");
            assertThat(body1.get("personaId")).isNull();
            assertThat(body1.get("externalId")).isEqualTo(personaId);
            assertThat(body1.get("worldviewId")).isEqualTo("aic-wv-for-persona");
            assertThat(body1.get("name")).isEqualTo("守门人格-" + suffix);
            assertThat(body1.get("title")).isEqualTo("守门人");
            assertThat(body1.get("description")).as("description 发送人格介绍").isEqualTo("沉默可靠：只回答必要的话。");
            assertThat(body1.get("tags")).isEqualTo("守门,冷静");
            assertThat(body1.get("enabled")).isEqualTo(true);

            // 更新内容并停用：再次同步必须带旧 aic personaId，enabled=false，成功回写新返回 ID
            assertThat(put("/api/personas/" + personaId, Map.of(
                    "personaName", "守门人格改-" + suffix,
                    "title", "",
                    "description", "新的人格介绍",
                    "tags", "向导,可靠"), shop.token()).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(post("/api/personas/" + personaId + "/disable", Map.of(), shop.token())
                    .getStatusCode()).isEqualTo(HttpStatus.OK);
            stub.enqueue(200, syncPersonaOk("aic-persona-2"));
            ResponseEntity<Map> second = post("/api/personas/" + personaId + "/sync-ai-center",
                    Map.of(), admin.token());
            assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(data(second).get("aiCenterPersonaId")).isEqualTo("aic-persona-2");
            RecordedRequest req2 = stub.singleRequest();
            Map<String, Object> body2 = req2.json();
            assertThat(body2.get("personaId")).isEqualTo("aic-persona-1");
            assertThat(body2.get("externalId")).isEqualTo(personaId);
            assertThat(body2.get("worldviewId")).isEqualTo("aic-wv-for-persona");
            assertThat(body2.get("name")).isEqualTo("守门人格改-" + suffix);
            assertThat(body2.get("title")).isNull();
            assertThat(body2.get("description")).isEqualTo("新的人格介绍");
            assertThat(body2).doesNotContainKey("systemPrompt");
            assertThat(req2.body()).doesNotContain("systemPrompt");
            assertThat(body2.get("tags")).isEqualTo("向导,可靠");
            assertThat(body2.get("enabled")).isEqualTo(false);
            assertThat(savedPersonaAiId(personaId)).isEqualTo("aic-persona-2");

            // 管理员自己创建的世界观与人格：同样走平台级单行配置；null 字段仍按契约发送
            String adminWv = createWorldview(admin.token(), "管理员人格世界观-" + suffix, "管理正文");
            stub.enqueue(200, syncOk("aic-wv-admin-persona"));
            assertThat(post("/api/worldviews/" + adminWv + "/sync-ai-center", Map.of(), admin.token())
                    .getStatusCode()).isEqualTo(HttpStatus.OK);
            stub.singleRequest();
            String adminPersonaId = data(post("/api/personas", Map.of(
                    "personaName", "管理员人格-" + suffix, "worldviewId", adminWv), admin.token()))
                    .get("personaId").toString();
            stub.enqueue(200, syncPersonaOk("aic-persona-admin-1"));
            ResponseEntity<Map> adminSync = post("/api/personas/" + adminPersonaId + "/sync-ai-center",
                    Map.of(), admin.token());
            assertThat(adminSync.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(data(adminSync).get("aiCenterPersonaId")).isEqualTo("aic-persona-admin-1");
            RecordedRequest req3 = stub.singleRequest();
            assertThat(req3.path()).isEqualTo(PERSONA_SYNC_PATH);
            Map<String, Object> body3 = req3.json();
            assertThat(body3.get("personaId")).isNull();
            assertThat(body3.get("externalId")).isEqualTo(adminPersonaId);
            assertThat(body3.get("worldviewId")).isEqualTo("aic-wv-admin-persona");
            assertThat(body3.get("name")).isEqualTo("管理员人格-" + suffix);
            assertThat(body3.get("title")).isNull();
            assertThat(body3.get("description")).isNull();
            assertThat(body3).doesNotContainKey("systemPrompt");
            assertThat(req3.body()).doesNotContain("systemPrompt");
            assertThat(body3.get("tags")).isNull();
            assertThat(body3.get("enabled")).isEqualTo(true);
            assertThat(savedPersonaAiId(adminPersonaId)).isEqualTo("aic-persona-admin-1");
        }
    }

    @Test
    void personaSyncGateRequiresOwnerOrAdminPlatformConfigAndSyncedWorldview() throws Exception {
        Account admin = account(Roles.ADMIN, "it_aic_pgate_" + suffix);
        Account shopOwner = account(Roles.SHOP, "it_aic_powner_" + suffix);
        Account shopOther = account(Roles.SHOP, "it_aic_pother_" + suffix);
        Account player = account(Roles.PLAYER, "it_aic_pplayer_" + suffix);
        String shopWv = createWorldview(shopOwner.token(), "未同步世界观-" + suffix, "正文");
        String personaId = data(post("/api/personas", Map.of(
                "personaName", "待同步人格-" + suffix, "worldviewId", shopWv), shopOwner.token()))
                .get("personaId").toString();
        try (AiCenterStub stub = new AiCenterStub()) {
            // 平台未配置：匿名 401；玩家 40300；非创建者 40302；创建者店家与管理员都 40000，不出站
            assertThat(post("/api/personas/" + personaId + "/sync-ai-center", Map.of(), null).getStatusCode())
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(codeOf(post("/api/personas/" + personaId + "/sync-ai-center", Map.of(), player.token())))
                    .isEqualTo(ErrorCode.FORBIDDEN.code());
            ResponseEntity<Map> foreign = post("/api/personas/" + personaId + "/sync-ai-center",
                    Map.of(), shopOther.token());
            assertThat(foreign.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(codeOf(foreign)).isEqualTo(ErrorCode.NOT_OWNER.code());
            ResponseEntity<Map> ownerUnconfigured = post("/api/personas/" + personaId + "/sync-ai-center",
                    Map.of(), shopOwner.token());
            assertThat(ownerUnconfigured.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(codeOf(ownerUnconfigured)).isEqualTo(ErrorCode.PARAM_INVALID.code());
            assertThat(String.valueOf(ownerUnconfigured.getBody().get("message")))
                    .contains("平台").contains("配置").doesNotContain("代为").doesNotContain("Bearer");
            ResponseEntity<Map> adminUnconfigured = post("/api/personas/" + personaId + "/sync-ai-center",
                    Map.of(), admin.token());
            assertThat(adminUnconfigured.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(codeOf(adminUnconfigured)).isEqualTo(ErrorCode.PARAM_INVALID.code());
            assertThat(savedPersonaAiId(personaId)).isNull();

            // 任一管理员配置平台级连接后：店家创建者与管理员都可用平台配置，但世界观未同步 → 40000，不出站
            configure(admin, stub.baseUrl(), "aic-persona-gate", "tok-persona-gate");
            ResponseEntity<Map> ownerWorldNotSynced = post("/api/personas/" + personaId + "/sync-ai-center",
                    Map.of(), shopOwner.token());
            assertThat(ownerWorldNotSynced.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(codeOf(ownerWorldNotSynced)).isEqualTo(ErrorCode.PARAM_INVALID.code());
            assertThat(String.valueOf(ownerWorldNotSynced.getBody().get("message"))).contains("世界观");
            ResponseEntity<Map> adminWorldNotSynced = post("/api/personas/" + personaId + "/sync-ai-center",
                    Map.of(), admin.token());
            assertThat(adminWorldNotSynced.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(codeOf(adminWorldNotSynced)).isEqualTo(ErrorCode.PARAM_INVALID.code());
            assertThat(String.valueOf(adminWorldNotSynced.getBody().get("message"))).contains("世界观");
            assertThat(stub.requestCount()).as("所有被拒请求都不得出站").isZero();
            assertThat(savedPersonaAiId(personaId)).isNull();
            // 不存在 / 已删除人格 → 40435，不出站
            ResponseEntity<Map> missing = post("/api/personas/no-such-p-" + suffix + "/sync-ai-center",
                    Map.of(), admin.token());
            assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(codeOf(missing)).isEqualTo(ErrorCode.PERSONA_NOT_FOUND.code());
            assertThat(delete("/api/personas/" + personaId, shopOwner.token()).getStatusCode())
                    .isEqualTo(HttpStatus.OK);
            ResponseEntity<Map> deleted = post("/api/personas/" + personaId + "/sync-ai-center",
                    Map.of(), admin.token());
            assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(codeOf(deleted)).isEqualTo(ErrorCode.PERSONA_NOT_FOUND.code());
            assertThat(stub.requestCount()).isZero();
        }
    }

    @Test
    void shopCreatorSyncsOwnPersonaUsingPlatformConfigAndNonOwnerRejected() throws Exception {
        Account admin = account(Roles.ADMIN, "it_aic_psownadm_" + suffix);
        Account shop = account(Roles.SHOP, "it_aic_psown_" + suffix);
        Account shopOther = account(Roles.SHOP, "it_aic_psownother_" + suffix);
        Account player = account(Roles.PLAYER, "it_aic_psownplayer_" + suffix);
        String platformToken = "platform-persona-token-" + suffix;
        try (AiCenterStub stub = new AiCenterStub()) {
            configure(admin, stub.baseUrl(), "aic-platform-persona-" + suffix, platformToken);
            String wv = createWorldview(shop.token(), "店家自己的世界观-" + suffix, "世界观正文");
            // 店家先自行同步自己的世界观（平台配置共用）
            stub.enqueue(200, syncOk("aic-wv-shop-own"));
            assertThat(post("/api/worldviews/" + wv + "/sync-ai-center", Map.of(), shop.token()).getStatusCode())
                    .isEqualTo(HttpStatus.OK);
            stub.singleRequest();

            ResponseEntity<Map> created = post("/api/personas", Map.of(
                    "personaName", "店家自己的人格-" + suffix,
                    "worldviewId", wv,
                    "title", "店主",
                    "description", "自用接待人格：你好，欢迎光临。",
                    "tags", "店家,热情"), shop.token());
            String personaId = data(created).get("personaId").toString();

            // 店家创建者本人直接同步自己的世界观下的人格：Bearer 用平台配置 Token
            stub.enqueue(200, syncPersonaOk("aic-p-owner-1"));
            ResponseEntity<Map> ownerSync = post("/api/personas/" + personaId + "/sync-ai-center",
                    Map.of(), shop.token());
            assertThat(ownerSync.getStatusCode()).as("店家创建者同步自己的人格应成功：%s", ownerSync.getBody())
                    .isEqualTo(HttpStatus.OK);
            assertThat(data(ownerSync).get("aiCenterPersonaId")).isEqualTo("aic-p-owner-1");
            assertThat(savedPersonaAiId(personaId)).isEqualTo("aic-p-owner-1");
            RecordedRequest req1 = stub.singleRequest();
            assertThat(req1.method()).isEqualTo("POST");
            assertThat(req1.path()).isEqualTo(PERSONA_SYNC_PATH);
            assertThat(req1.authorization()).isEqualTo("Bearer " + platformToken);
            assertThat(req1.contentType()).startsWith("application/json");
            Map<String, Object> body1 = req1.json();
            assertThat(body1.get("personaId")).isNull();
            assertThat(body1.get("externalId")).isEqualTo(personaId);
            assertThat(body1.get("worldviewId")).isEqualTo("aic-wv-shop-own");
            assertThat(body1.get("name")).isEqualTo("店家自己的人格-" + suffix);
            assertThat(body1.get("title")).isEqualTo("店主");
            assertThat(body1.get("description")).as("description 发送人格介绍").isEqualTo("自用接待人格：你好，欢迎光临。");
            assertThat(body1).doesNotContainKey("systemPrompt");
            assertThat(req1.body()).doesNotContain("systemPrompt");
            assertThat(body1.get("tags")).isEqualTo("店家,热情");
            assertThat(body1.get("enabled")).isEqualTo(true);

            // 其它店家看不到、也不能同步：40302；玩家 40300；都不出站
            ResponseEntity<Map> foreign = post("/api/personas/" + personaId + "/sync-ai-center",
                    Map.of(), shopOther.token());
            assertThat(foreign.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(codeOf(foreign)).isEqualTo(ErrorCode.NOT_OWNER.code());
            assertThat(codeOf(post("/api/personas/" + personaId + "/sync-ai-center", Map.of(), player.token())))
                    .isEqualTo(ErrorCode.FORBIDDEN.code());
            assertThat(stub.requestCount()).isZero();

            // 管理员仍可同步任意人格（带旧 personaId 更新）
            stub.enqueue(200, syncPersonaOk("aic-p-admin-2"));
            ResponseEntity<Map> adminSync = post("/api/personas/" + personaId + "/sync-ai-center",
                    Map.of(), admin.token());
            assertThat(adminSync.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(data(adminSync).get("aiCenterPersonaId")).isEqualTo("aic-p-admin-2");
            RecordedRequest req2 = stub.singleRequest();
            assertThat(req2.authorization()).isEqualTo("Bearer " + platformToken);
            assertThat(req2.json().get("personaId")).isEqualTo("aic-p-owner-1");
            assertThat(savedPersonaAiId(personaId)).isEqualTo("aic-p-admin-2");
        }
    }

    @Test
    void failedPersonaSyncKeepsSavedAiCenterPersonaIdAndDoesNotLeakToken() throws Exception {
        Account admin = account(Roles.ADMIN, "it_aic_pfailadm_" + suffix);
        Account shop = account(Roles.SHOP, "it_aic_pfailshop_" + suffix);
        String token = "persona-fail-secret-" + suffix;
        try (AiCenterStub stub = new AiCenterStub()) {
            configure(admin, stub.baseUrl(), "aic-pfail-admin", token);
            String wv = createWorldview(shop.token(), "人格失败世界观-" + suffix, "正文");
            stub.enqueue(200, syncOk("aic-wv-pfail"));
            assertThat(post("/api/worldviews/" + wv + "/sync-ai-center", Map.of(), admin.token())
                    .getStatusCode()).isEqualTo(HttpStatus.OK);
            stub.singleRequest();
            String personaId = data(post("/api/personas", Map.of(
                    "personaName", "失败不改ID-" + suffix, "worldviewId", wv), shop.token()))
                    .get("personaId").toString();
            stub.enqueue(200, syncPersonaOk("aic-p-stable"));
            assertThat(post("/api/personas/" + personaId + "/sync-ai-center", Map.of(), admin.token())
                    .getStatusCode()).isEqualTo(HttpStatus.OK);
            stub.singleRequest();
            assertThat(savedPersonaAiId(personaId)).isEqualTo("aic-p-stable");

            List<String[]> failures = List.of(
                    new String[]{"500", "{\"code\":500,\"message\":\"backend exploded\"}"},
                    new String[]{"200", "{\"code\":40002,\"message\":\"persona rejected\"}"},
                    new String[]{"200", "{\"code\":0,\"message\":\"OK\",\"data\":{}}"},
                    new String[]{"200", "{\"code\":0,\"data\":{\"personaId\":\"\"}}"},
                    new String[]{"200", "{\"code\":0,\"data\":{\"personaId\":\"" + "x".repeat(33) + "\"}}"},
                    new String[]{"200", "not json at all"},
                    new String[]{"401", "{\"code\":401,\"message\":\"bad token\"}"});
            for (String[] failure : failures) {
                stub.enqueue(Integer.parseInt(failure[0]), failure[1]);
                ResponseEntity<Map> resp = post("/api/personas/" + personaId + "/sync-ai-center",
                        Map.of(), admin.token());
                assertThat(resp.getStatusCode()).as("失败应映射为 502：%s", failure[1]).isEqualTo(HttpStatus.BAD_GATEWAY);
                assertThat(codeOf(resp)).isEqualTo(ErrorCode.AI_CENTER_BAD_RESPONSE.code());
                String message = String.valueOf(resp.getBody().get("message"));
                assertThat(message).as("错误信息不得泄露 Token").doesNotContain(token).doesNotContain("Bearer");
                assertThat(savedPersonaAiId(personaId)).as("失败后已保存的 AI 中心人格 id 不得改变")
                        .isEqualTo("aic-p-stable");
                stub.singleRequest();
            }

            try (ClosingSocketServer closing = new ClosingSocketServer()) {
                put("/api/admin/ai-center-config",
                        Map.of("baseUrl", closing.baseUrl(), "aiCenterUserId", "aic-pfail-admin", "authToken", ""),
                        admin.token());
                ResponseEntity<Map> resp = post("/api/personas/" + personaId + "/sync-ai-center",
                        Map.of(), admin.token());
                assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
                assertThat(codeOf(resp)).isEqualTo(ErrorCode.AI_CENTER_UNAVAILABLE.code());
                assertThat(String.valueOf(resp.getBody().get("message")))
                        .doesNotContain(token).doesNotContain("Bearer");
                assertThat(savedPersonaAiId(personaId)).isEqualTo("aic-p-stable");
            }
        }
    }

    // ---------- 辅助 ----------

    private Account account(String role, String loginName) {
        UserEntity user = userService.createUser(loginName, DEFAULT_PASSWORD, loginName, role);
        return new Account(user.getUserId(), loginName, login(loginName, DEFAULT_PASSWORD));
    }

    private void configure(Account admin, String baseUrl, String aicUserId, String token) {
        ResponseEntity<Map> resp = put("/api/admin/ai-center-config",
                Map.of("baseUrl", baseUrl, "aiCenterUserId", aicUserId, "authToken", token), admin.token());
        assertThat(resp.getStatusCode()).as("保存 AI 中心配置应成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private String createWorldview(String token, String title, String content) {
        ResponseEntity<Map> resp = post("/api/worldviews", Map.of("worldviewTitle", title, "worldviewContent", content), token);
        assertThat(resp.getStatusCode()).as("建世界观应成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("worldviewId").toString();
    }

    private ResponseEntity<Map> delete(String path, String token) {
        return exchange(HttpMethod.DELETE, path, null, token);
    }

    private String savedAiId(String worldviewId) {
        return jdbc.queryForObject("select ai_center_worldview_id from public.t_worldview where worldview_id = ?",
                String.class, worldviewId);
    }

    private String savedPersonaAiId(String personaId) {
        return jdbc.queryForObject("select ai_center_persona_id from public.t_persona where persona_id = ?",
                String.class, personaId);
    }

    private static String syncOk(String worldviewId) {
        return "{\"code\":0,\"message\":\"OK\",\"data\":{\"worldviewId\":\"" + worldviewId
                + "\",\"created\":true,\"extra\":\"ignored\"}}";
    }

    private static String syncPersonaOk(String personaId) {
        return "{\"code\":0,\"message\":\"OK\",\"data\":{\"personaId\":\"" + personaId
                + "\",\"created\":true,\"extra\":\"ignored\"}}";
    }

    private static int codeOf(ResponseEntity<Map> response) {
        return Integer.parseInt(String.valueOf(response.getBody().get("code")));
    }

    private record Reply(int status, String body) {
    }

    private record RecordedRequest(String method, String path, String authorization, String contentType, String body) {
        Map<String, Object> json() {
            @SuppressWarnings("unchecked")
            Map<String, Object> map = MAPPER.readValue(body, Map.class);
            return map;
        }
    }

    /** 本机 JDK HttpServer 桩：记录真实出站请求，按队列返回预设响应。 */
    private static final class AiCenterStub implements AutoCloseable {
        private final HttpServer server;
        private final ConcurrentLinkedQueue<Reply> replies = new ConcurrentLinkedQueue<>();
        private final List<RecordedRequest> requests = new CopyOnWriteArrayList<>();

        AiCenterStub() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(SYNC_PATH, this::handle);
            server.createContext(PERSONA_SYNC_PATH, this::handle);
            server.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void enqueue(int status, String body) {
            replies.add(new Reply(status, body));
        }

        int requestCount() {
            return requests.size();
        }

        RecordedRequest singleRequest() {
            assertThat(requests).as("应当恰好收到一次同步请求").hasSize(1);
            RecordedRequest req = requests.getFirst();
            requests.clear();
            return req;
        }

        private void handle(HttpExchange exchange) throws IOException {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(new RecordedRequest(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    exchange.getRequestHeaders().getFirst("Content-Type"), body));
            Reply reply = replies.poll();
            if (reply == null) {
                reply = new Reply(500, "{\"code\":500,\"message\":\"stub queue empty\"}");
            }
            byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply.status(), bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    /** 接受连接后立即关闭的裸 TCP 服务，用于稳定制造连接失败（50200）。 */
    private static final class ClosingSocketServer implements AutoCloseable {
        private final ServerSocket socket;
        private final Thread thread;

        ClosingSocketServer() throws IOException {
            socket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
            thread = new Thread(() -> {
                while (!socket.isClosed()) {
                    try (Socket accepted = socket.accept()) {
                        accepted.close();
                    } catch (IOException ignored) {
                        return;
                    }
                }
            }, "it-aic-closing-socket");
            thread.setDaemon(true);
            thread.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + socket.getLocalPort();
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
