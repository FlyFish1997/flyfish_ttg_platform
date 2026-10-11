package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * MCP 适配层的端到端测试。
 *
 * 这一层最要紧的不是"工具能不能用"，而是**它有没有把业务动作无鉴权地暴露出去**——
 * Spring AI 的 MCP starter 官方明确不提供任何认证，默认"任何能连到端口的客户端
 * 都能列出并调用全部工具"。
 *
 * 所以这里盯两件事：
 * 1. **不带令牌必须被挡在门外**（这是安全边界，最容易被静默改坏）；
 * 2. 带令牌时工具能列出来、能调通，且**结果受同一套权限与可见性规则约束**。
 */
class McpFlowTest extends AbstractApiTest {

    private static final String MCP_ENDPOINT = "/mcp";
    private static final String PROTOCOL_VERSION = "2025-06-18";

    @Test
    void anonymousCannotReachMcpEndpoint() {
        ResponseEntity<Map> resp = post(MCP_ENDPOINT, initializeBody(1), null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
    }

    /** 伪造一个令牌也不行——验签是 Spring Security 那套，MCP 层不另开一条路。 */
    @Test
    void forgedTokenIsRejected() {
        ResponseEntity<Map> resp = post(MCP_ENDPOINT, initializeBody(1), "not.a.real.token");

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void authenticatedClientCanInitializeAndListTools() {
        String token = createShopAndLogin("it_mcp_" + suffix);

        String sessionId = initialize(token);
        assertThat(sessionId).as("握手应当返回会话ID").isNotBlank();

        String tools = rpc(token, sessionId, 2, "tools/list", "{}");
        assertThat(tools)
                .contains("list_my_scenarios")
                .contains("list_scenario_chapters")
                .contains("list_shelvable_scenarios");
    }

    /**
     * 只读工具必须**标成只读**。
     *
     * 不标的话默认是 {@code destructiveHint=true}，AI 客户端会以为调用有破坏性——
     * 这个字段是给客户端决定"要不要先问用户"用的，标错等于骗它。
     */
    @Test
    void readOnlyToolsAreMarkedReadOnly() {
        String token = createShopAndLogin("it_mcp_ro_" + suffix);
        String sessionId = initialize(token);

        String tools = rpc(token, sessionId, 2, "tools/list", "{}");

        assertThat(tools).contains("\"readOnlyHint\":true");
        assertThat(tools).doesNotContain("\"destructiveHint\":true");
    }

    /** 工具结果受**同一套可见性规则**约束：别人的草稿剧本，通过 MCP 也看不到。 */
    @Test
    void toolResultsObeyTheSameVisibilityRules() {
        String owner = createShopAndLogin("it_mcp_own_" + suffix);
        String other = createShopAndLogin("it_mcp_oth_" + suffix);
        String draftId = createDraftScenario(owner, "MCP 可见性测试");

        String ownerSession = initialize(owner);
        String ownerResult = callTool(owner, ownerSession, "list_scenario_chapters",
                "{\"scenarioId\":\"" + draftId + "\"}");
        // 拥有者看得到自己的草稿剧本（章节列表为空也算"看得到"）
        assertThat(ownerResult).doesNotContain("\"isError\":true");

        String otherSession = initialize(other);
        String otherResult = callTool(other, otherSession, "list_scenario_chapters",
                "{\"scenarioId\":\"" + draftId + "\"}");
        // 别人看不到 → 服务层抛 404，MCP 把它变成错误结果
        assertThat(otherResult).contains("\"isError\":true");
    }

    /**
     * **玩家调任何 MCP 读工具都被拒**（2026-10-11：MCP 与 REST 同源收紧）。
     *
     * 断言 `isError=true` **且**文案里带 `40300`——要的是**可读的错误**，不是空列表：
     * 空列表会让调用方（或 AI）以为"查过了、确实没数据"，把权限问题伪装成数据问题。
     * 三个工具**逐个**覆盖，不抽样。
     */
    @Test
    void playerTokenIsRejectedByEveryReadTool() {
        String shop = createShopAndLogin("it_mcp_gate1_" + suffix);
        String player = createUserAndLogin("it_mcp_gate2_" + suffix, Roles.PLAYER);
        String scenarioId = createDraftScenario(shop, "MCP 权限闸门");

        String session = initialize(player);
        for (String[] call : readToolCalls(scenarioId)) {
            String result = callTool(player, session, call[0], call[1]);
            assertThat(result).as("%s 应当对玩家报错", call[0]).contains("\"isError\":true");
            assertThat(result).as("%s 的错误应当可读（带 40300）", call[0]).contains("40300");
        }
    }

    /**
     * **正对照**：同一个招呼下，店家令牌调这三个工具都正常返回。
     *
     * 没有这一条，"玩家被拒"可能只是因为工具本身就坏了（那样两条都会绿／都会红），
     * 分不清是权限生效还是功能没通。
     */
    @Test
    void shopTokenStillUsesEveryReadTool() {
        String shop = createShopAndLogin("it_mcp_gate3_" + suffix);
        String scenarioId = createDraftScenario(shop, "MCP 权限闸门正向");
        ResponseEntity<Map> chapter = post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), shop);
        assertThat(chapter.getStatusCode()).isEqualTo(HttpStatus.OK);

        String session = initialize(shop);
        for (String[] call : readToolCalls(scenarioId)) {
            String result = callTool(shop, session, call[0], call[1]);
            assertThat(result).as("%s 店家应当正常返回", call[0]).doesNotContain("\"isError\":true");
        }
    }

    /** 三个读工具及其参数——权限用例对三个都要覆盖，所以抽出来共用。 */
    private List<String[]> readToolCalls(String scenarioId) {
        return List.of(
                new String[]{"list_my_scenarios", "{}"},
                new String[]{"list_scenario_chapters", "{\"scenarioId\":\"" + scenarioId + "\"}"},
                new String[]{"list_shelvable_scenarios", "{}"});
    }

    // ---------- MCP 协议辅助（手写 JSON-RPC，不引客户端 SDK）----------

    private Map<String, Object> initializeBody(int id) {
        return Map.of("jsonrpc", "2.0", "id", id, "method", "initialize",
                "params", Map.of("protocolVersion", PROTOCOL_VERSION,
                        "capabilities", Map.of(),
                        "clientInfo", Map.of("name", "junit", "version", "1")));
    }

    /** 握手并返回会话ID。 */
    private String initialize(String token) {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{"
                + "\"protocolVersion\":\"" + PROTOCOL_VERSION + "\","
                + "\"capabilities\":{},\"clientInfo\":{\"name\":\"junit\",\"version\":\"1\"}}}";
        ResponseEntity<String> resp = raw(token, null, body);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return resp.getHeaders().getFirst("Mcp-Session-Id");
    }

    private String rpc(String token, String sessionId, int id, String method, String paramsJson) {
        ResponseEntity<String> resp = raw(token, sessionId,
                "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + paramsJson + "}");
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return jsonRpcPayload(resp.getBody());
    }

    private String callTool(String token, String sessionId, String name, String argsJson) {
        return rpc(token, sessionId, 3, "tools/call",
                "{\"name\":\"" + name + "\",\"arguments\":" + argsJson + "}");
    }

    private ResponseEntity<String> raw(String token, String sessionId, String body) {
        RestClient.RequestBodySpec spec = client.method(HttpMethod.POST).uri(MCP_ENDPOINT)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM);
        if (token != null) {
            spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        if (sessionId != null) {
            spec.header("Mcp-Session-Id", sessionId);
        }
        return spec.body(body).retrieve()
                .onStatus(status -> true, (request, response) -> {
                    // 错误响应也要原样返回给断言
                })
                .toEntity(String.class);
    }

    /**
     * 从响应体里取出 JSON-RPC 载荷。
     *
     * 同一个端点**两种响应形状**：`initialize` 回的是 `application/json`，
     * 而 `tools/list` / `tools/call` 回的是 `text/event-stream`（`data: {...}` 行）。
     * 所以两种都要认——只认一种的话，测试会在另一个上莫名拿到空串。
     */
    private String jsonRpcPayload(String body) {
        if (body == null) {
            return "";
        }
        if (!body.startsWith("event:") && !body.startsWith("data:")) {
            return body;
        }
        StringBuilder payload = new StringBuilder();
        for (String line : body.split("\n")) {
            if (line.startsWith("data:")) {
                payload.append(line.substring(5).trim());
            }
        }
        return payload.toString();
    }

    private String write(Map<String, Object> body) {
        // 这几个请求体是自己拼的固定结构，不必绕 ObjectMapper
        return "{\"jsonrpc\":\"2.0\",\"id\":" + body.get("id") + ",\"method\":\"initialize\","
                + "\"params\":{\"protocolVersion\":\"" + PROTOCOL_VERSION + "\","
                + "\"capabilities\":{},\"clientInfo\":{\"name\":\"junit\",\"version\":\"1\"}}}";
    }

    private String createDraftScenario(String token, String name) {
        ResponseEntity<Map> resp = post("/api/scenarios", Map.of("scenarioName", name), token);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return data(resp).get("scenarioId").toString();
    }
}
