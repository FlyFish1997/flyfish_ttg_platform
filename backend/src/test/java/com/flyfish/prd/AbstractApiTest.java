package com.flyfish.prd;

import com.flyfish.prd.user.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 端到端接口测试的公共基座。
 *
 * 抽出来的理由很实际：每加一个业务模块就要再写一套 HTTP 辅助方法，
 * 而这个项目会有内容、上架、开团、角色四个模块。复制五遍之后没人会去改它们。
 *
 * 三个刻意的选择：
 *
 * 1. **真实 HTTP（RANDOM_PORT），不是 MockMvc**——要验的恰恰是**安全过滤器链**
 *    （401/403 的统一响应、令牌解析、权限映射），这些都挂在过滤器链上。
 *    MockMvc 得额外配置才能把链装进去，配错了就会出现"测试绿着、真实请求是另一回事"。
 * 2. **所有子类共用同一个库**（`target/it-db/api`）——这样 Spring 只建**一个**上下文，
 *    测试快很多；代价是库在同一个 `mvn test` 内是共享的，所以数据要**用随机后缀隔离**，
 *    不能假设"库是空的"。
 * 3. **`@SpringBootTest` 挂在这里**——子类不用重复声明；想换库的子类自行覆盖 properties。
 *
 * 注意 Spring Boot 4 已经移除了 `TestRestTemplate`，所以这里用 {@link RestClient}。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:file:./target/it-db/api;AUTO_SERVER=TRUE"
})
abstract class AbstractApiTest {

    /** 测试里造账号统一用这个密码：9 位、字母+数字，符合密码强度策略。 */
    protected static final String DEFAULT_PASSWORD = "secret123";

    @LocalServerPort
    protected int port;

    @Autowired
    protected UserService userService;

    @Autowired
    protected JdbcTemplate jdbc;

    protected RestClient client;

    /** 每个用例一个新后缀：库是共享的，靠它保证重复执行不冲突。 */
    protected final String suffix = UUID.randomUUID().toString().substring(0, 8);

    @BeforeEach
    void setUpApiClient() {
        client = RestClient.builder().baseUrl("http://localhost:" + port).build();
    }

    // ---------- 发请求 ----------

    protected ResponseEntity<Map> post(String path, Map<String, Object> body, String token) {
        return exchange(HttpMethod.POST, path, body, token);
    }

    /**
     * **动作的唯一入口**（批次 53 / 契约 §58）：按 `battleId` 反查 `campaignId` 得到战役层动作路径。
     *
     * 为什么测试也要走这条路：`POST /api/battles/{id}/actions` 已删除，动作只剩战役层一个入口；
     * 判据要覆盖的就是生产上真正被调用的那条路径。反查走 JDBC 而不是读接口，理由有两个：
     * 1. 负控用例（匿名 / 别的店家）调读接口本身就会被拒，拿不到 `campaignId`；
     * 2. 这里要证明的是「同一场战斗的动作行为」，不是再验一次读权限。
     */
    protected String actionPathOf(String battleId) {
        String campaignId = jdbc.queryForObject(
                "select campaign_id from public.t_battle where battle_id = ?", String.class, battleId);
        return "/api/campaigns/" + campaignId + "/actions";
    }

    protected ResponseEntity<Map> postAction(String battleId, Map<String, Object> body, String token) {
        // 战役里可能同时有多场进行中战斗（测试夹具经常这样），所以显式把 battleId 带上，
        // 让服务端把动作算进**这一场**而不是「最新那场」。
        java.util.Map<String, Object> withBattle = new java.util.LinkedHashMap<>(body);
        withBattle.put("battleId", battleId);
        return post(actionPathOf(battleId), withBattle, token);
    }

    protected ResponseEntity<Map> put(String path, Map<String, Object> body, String token) {
        return exchange(HttpMethod.PUT, path, body, token);
    }

    protected ResponseEntity<Map> get(String path, String token) {
        return exchange(HttpMethod.GET, path, null, token);
    }

    /**
     * {@code onStatus(predicate, noop)} 是关键：RestClient 默认把 4xx/5xx 当异常抛，
     * 而我们**要断言的就是那些错误响应**，所以显式压掉默认处理、自己看状态码。
     */
    protected ResponseEntity<Map> exchange(HttpMethod method, String path, Map<String, Object> body, String token) {
        RestClient.RequestBodySpec spec = client.method(method).uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON);
        if (token != null && !token.isBlank()) {
            spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        if (body != null) {
            spec.body(body);
        }
        return spec.retrieve()
                .onStatus(status -> true, (request, response) -> {
                    // 故意留空：错误响应也要原样返回给断言
                })
                .toEntity(Map.class);
    }

    // ---------- 读响应 ----------

    @SuppressWarnings("unchecked")
    protected Map<String, Object> data(ResponseEntity<Map> resp) {
        Object data = resp.getBody() == null ? null : resp.getBody().get("data");
        assertThat(data).as("响应里应当有 data").isInstanceOf(Map.class);
        return new HashMap<>((Map<String, Object>) data);
    }

    /** 取 data 里的一个数组字段（列表类接口用）。 */
    @SuppressWarnings("unchecked")
    protected List<Map<String, Object>> dataList(ResponseEntity<Map> resp) {
        Object data = resp.getBody() == null ? null : resp.getBody().get("data");
        assertThat(data).as("响应里应当有 data 数组").isInstanceOf(List.class);
        return (List<Map<String, Object>>) data;
    }

    // ---------- 造身份 ----------

    protected String login(String loginName, String password) {
        ResponseEntity<Map> resp = post("/api/auth/login",
                Map.of("loginName", loginName, "password", password), null);
        assertThat(resp.getStatusCode()).as("登录应当成功：%s", loginName).isEqualTo(HttpStatus.OK);
        return data(resp).get("token").toString();
    }

    /**
     * 直接建一个指定类型的账号并登录。
     *
     * **不走注册接口是有意的**：注册只产生玩家账号（店家只能由管理员创建），
     * 而权限类测试需要店家与管理员。这里用服务层建，属于"造数据"，不是"测注册"。
     * 注册接口本身的行为由 AuthFlowTest 单独覆盖。
     */
    protected String createUserAndLogin(String loginName, String userType) {
        userService.createUser(loginName, DEFAULT_PASSWORD, loginName, userType);
        return login(loginName, DEFAULT_PASSWORD);
    }

    /** 造一个店家并登录——开团、建剧本这类用例都用得上。 */
    protected String createShopAndLogin(String loginName) {
        return createUserAndLogin(loginName, com.flyfish.prd.security.Roles.SHOP);
    }

    /**
     * 夹具用的**真实存在**的种族 ID（批次 63 起建卡要求 `raceId` 与 `gender` 必填）。
     *
     * 为什么放在基类：批次 63 把这两个字段改成必填之后，**所有**建卡夹具都要给一个真实种族；
     * 否则校验第 8 条（引用的对象必须真实存在）会把它翻成 `404`，或者必填校验翻成 `400`，
     * 那些用例测的根本不是建卡本身。各测试类各写一份就会散成二十几份同样的代码。
     *
     * 为什么直接落 `T_RACE` 行而不走 `POST /api/races`：
     * 1. 走接口要先造管理员并登录（两次额外 HTTP），而这里只是**造数据**、不是在被测行为上；
     * 2. 本仓已有的四个 `seedRace()`（`CharacterFlowTest` / `NpcCharacterNumericFlowTest` /
     *    `PlayerCharacterFlowTest` / `PlayerCharacterNumericFlowTest`）本来就是直接 insert，
     *    这里只是把那份写法收成一份共用实现。
     *
     * 每个测试实例最多造一次并缓存：`suffix` 是实例级的，所以缓存键天然唯一，不会撞主键。
     * 该种族**不写** `T_RACE_ATTR`（种族值按 0 读，数值类用例的分配判据因此可用）。
     */
    protected String fixtureRaceId() {
        if (fixtureRaceIdCache == null) {
            String raceId = "it_fx_race_" + suffix;
            jdbc.update("insert into public.t_race (race_id, race_name, status) values (?, ?, 'ENABLED')",
                    raceId, "夹具种族");
            fixtureRaceIdCache = raceId;
        }
        return fixtureRaceIdCache;
    }

    /** {@link #fixtureRaceId()} 的每实例缓存。 */
    private String fixtureRaceIdCache;

    // ---------- 批次 22：店家分组（D40）----------

    /**
     * 管理员造一个分组（**走真实接口**，顺带覆盖管理端新建），返回 `groupId`。
     *
     * 组名带后缀保证同库内不撞唯一索引；这是各测试类共用的造数据入口，
     * 免得三个新测试类各写一份 `POST /api/admin/shop-groups`。
     */
    protected String createShopGroup(String adminToken, String groupName) {
        ResponseEntity<Map> resp = post("/api/admin/shop-groups", Map.of("groupName", groupName), adminToken);
        assertThat(resp.getStatusCode()).as("建分组应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("groupId").toString();
    }

    /** 管理员把账号改组（批次 22，契约 §29.3），返回响应 `data`。 */
    protected Map<String, Object> assignUserGroup(String adminToken, String userId, String groupId) {
        ResponseEntity<Map> resp = post("/api/admin/users/" + userId + "/group",
                Map.of("groupId", groupId), adminToken);
        assertThat(resp.getStatusCode()).as("改组应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }
}
