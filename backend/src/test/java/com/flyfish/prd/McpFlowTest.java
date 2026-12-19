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
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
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
 * 所以这里盯四件事：
 * 1. **不带令牌必须被挡在门外**（这是安全边界，最容易被静默改坏）；
 * 2. 带令牌时工具能列出来、能调通，且**结果受同一套权限与可见性规则约束**；
 * 3. **写工具的标注是事实描述**：`readOnlyHint=false`（它写库）、`destructiveHint=false`
 *    （只新建、不毁既有数据）、`idempotentHint=false`（建两次就是两条）；
 * 4. **MCP 与 REST 是同一份数据**：走 MCP 建出来的东西，用 REST 读得回来——
 *    只断言 MCP 自己的返回值证明不了这一点。
 *
 * ## 入参形状：新建工具的参数一律包在 `input` 里（实测）
 *
 * 12 个 `list_*` 是**扁平**参数（`{"scenarioId":"..."}`），因为它们的工具方法收的是
 * `@McpToolParam String scenarioId` 这种散参数。
 *
 * 8 个 `create_*` 收的是**一个** `McpToolInputs.XxxInput` record，所以 `tools/call` 的
 * `arguments` 是 `{"input": {...}}`——**不是**把 record 的组件摊平到顶层。
 * 依据是 Spring AI 2.0.1 的 `AbstractMcpToolMethodCallback#buildMethodArguments`：
 * 它对每个方法参数取 `Parameter.getName()`（编译时由 `-parameters` 落进 MethodParameters，
 * 这些方法里那个名字就是 `input`）当键去 `arguments` 里查，再反序列化成 record。
 * 所以本类里所有 `create_*` 的调法都写成 `{"input":{...}}`；写成扁平形状会拿到 null 入参。
 */
class McpFlowTest extends AbstractApiTest {

    private static final String MCP_ENDPOINT = "/mcp";
    private static final String PROTOCOL_VERSION = "2025-06-18";

    /**
     * 只读工具名（57 个，含人格 2 个）。范围口径（2026-12-19 用户拍板）：【内容创作】与【定义与价格】
     * 两个菜单下店家可操作的全部功能，外加建卡/枚举所需的只读辅助（种族/职业/种族数值/字典/玩家名单）
     * 与连接自检 whoami。
     */
    private static final List<String> READ_TOOLS = List.of(
            // 内容创作：剧本 / 章节 / 世界观 / 书架 / 分享
            "get_scenario", "get_scenario_worldview", "get_scenario_forbidden",
            "list_scenario_forbidden_candidates", "list_scenario_shares", "list_shares_to_me",
            "list_my_standalone_chapters", "get_chapter",
            "list_my_worldviews", "list_shared_worldviews", "list_attachable_worldviews",
            "get_worldview", "list_worldview_shares",
            // 内容创作 · 人格（本地人格配置，列表只看自己的）
            "list_personas", "get_persona",
            "list_my_bookshelves", "get_bookshelf",
            // NPC 角色卡
            "get_npc_character", "list_copyable_npc_characters", "list_npc_shares",
            "get_npc_items", "get_npc_abilities", "get_character_effective_attrs",
            "get_npc_persona", "list_race_attrs",
            // 地图 / 建筑
            "get_map", "list_map_cells", "list_map_characters", "list_map_cell_buffs",
            "list_map_buildings", "list_cell_type_stamina",
            "get_building", "list_copyable_buildings", "list_building_shares",
            // 定义与价格
            "get_item", "get_skill", "list_skill_prices", "get_talent", "list_talent_prices",
            "list_buffs", "get_buff", "list_shop_players", "list_shop_prices", "list_pricing_shops",
            // 旧有发现类 / 辅助
            "whoami", "list_my_scenarios", "list_scenario_chapters", "list_shelvable_scenarios",
            "list_my_maps", "list_my_buildings", "list_my_npc_characters",
            "list_items", "list_skills", "list_talents", "list_races", "list_professions", "list_dicts");

    /** 新建类写工具名（9 个）。名字取自 `@McpTool(name = ...)`，不是方法名。 */
    private static final List<String> CREATE_TOOLS = List.of(
            "create_scenario",
            "create_scenario_chapter",
            "create_map",
            "create_building",
            "create_npc_character",
            "create_item",
            "create_skill",
            "create_talent",
            "create_persona");

    /**
     * 其余**非破坏性写工具**（24 个含上面的 9 个 create_*，含 create_persona）：追加新记录 / 上传 / 落位 / upsert，
     * 不毁既有内容——`readOnlyHint=false` 且 `destructiveHint=false`。
     */
    private static final List<String> NON_DESTRUCTIVE_WRITE_TOOLS = List.of(
            "create_scenario", "create_scenario_chapter", "create_map", "create_building",
            "create_npc_character", "create_item", "create_skill", "create_talent",
            "create_standalone_chapter", "create_worldview", "create_bookshelf", "create_buff",
            "grant_skill_to_players", "grant_talent_to_players",
            "upsert_map_cells", "attach_map_cell_buff",
            "place_map_building", "place_fixed_building", "place_character_on_map",
            "copy_building", "copy_npc_character", "add_npc_item", "upload_image", "create_persona");

    /**
     * 会改动既有记录 / 关系的写工具（82 个）：`readOnlyHint=false` 且 `destructiveHint=true`。
     * 这三张表合起来必须恰好等于 `tools/list` 返回的全部工具（共 163 个）。
     */
    private static final List<String> DESTRUCTIVE_WRITE_TOOLS = List.of(
            // 内容创作
            "update_scenario", "publish_scenario", "unpublish_scenario", "archive_scenario",
            "unarchive_scenario", "transfer_scenario", "set_scenario_worldview",
            "save_scenario_forbidden", "share_scenario", "revoke_scenario_share",
            "update_chapter", "attach_chapter", "detach_chapter", "publish_chapter",
            "unpublish_chapter", "transfer_chapter",
            "update_worldview", "enable_worldview", "disable_worldview", "share_worldview",
            "revoke_worldview_share", "transfer_worldview",
            "update_bookshelf", "enable_bookshelf", "disable_bookshelf",
            "shelve_scenario", "delist_scenario",
            // NPC
            "update_npc_character", "enable_npc_character", "disable_npc_character",
            "transfer_npc_character", "share_npc_character", "revoke_npc_share",
            "equip_npc_item", "unequip_npc_item", "remove_npc_item",
            "grant_character_talent", "revoke_character_talent",
            "grant_character_skill", "revoke_character_skill",
            "refresh_character_abilities", "bind_npc_persona",
            // 地图 / 建筑
            "update_map", "delete_map", "remove_map_cell_buff",
            "remove_map_building", "destroy_map_building", "ruin_map_building_cell",
            "restore_map_building_cell", "restore_map_building", "leave_map",
            "update_building", "enable_building", "disable_building", "transfer_building",
            "share_building", "revoke_building_share", "abandon_building_share", "delete_building",
            // 定义与价格
            "update_item", "enable_item", "disable_item",
            "update_skill", "enable_skill", "disable_skill",
            "set_skill_price", "enable_skill_price", "disable_skill_price",
            "update_talent", "enable_talent", "disable_talent",
            "set_talent_price", "enable_talent_price", "disable_talent_price",
            "update_buff", "enable_buff", "disable_buff",
            "set_shop_price",
            // 内容创作 · 人格
            "update_persona", "delete_persona", "enable_persona", "disable_persona");

    /** JSON 解析用（与 Spring MVC 同一套 Jackson 3）。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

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

    /** 握手 + 工具清单：163 个工具（57 只读 + 24 非破坏性写 + 82 改动既有记录的写），逐个按名字核对。 */
    @Test
    void authenticatedClientCanInitializeAndListTools() {
        String token = createShopAndLogin("it_mcp_" + suffix);

        String sessionId = initialize(token);
        assertThat(sessionId).as("握手应当返回会话ID").isNotBlank();

        Map<String, Map<String, Object>> tools = toolsByName(rpc(token, sessionId, 2, "tools/list", "{}"));

        java.util.Set<String> expected = new java.util.TreeSet<>();
        expected.addAll(READ_TOOLS);
        expected.addAll(NON_DESTRUCTIVE_WRITE_TOOLS);
        expected.addAll(DESTRUCTIVE_WRITE_TOOLS);
        assertThat(READ_TOOLS).as("只读工具清单无重复").doesNotHaveDuplicates();
        assertThat(NON_DESTRUCTIVE_WRITE_TOOLS).as("非破坏性写工具清单无重复").doesNotHaveDuplicates();
        assertThat(DESTRUCTIVE_WRITE_TOOLS).as("破坏性写工具清单无重复").doesNotHaveDuplicates();
        assertThat(expected).as("三张清单互不重叠且合计 163 个工具").hasSize(163);
        assertThat(tools.keySet()).as("注册的工具集合必须与三张清单完全一致（不抽样）")
                .containsExactlyInAnyOrderElementsOf(expected);
    }

    /**
     * `whoami` 回答「这张令牌是谁的」——客户端靠它确认当前授权账号。
     *
     * 为什么必须有：OAuth 授权时身份由**浏览器里登录的账号**决定，客户端自己看不见；
     * 没有这个工具，客户端只能从 `list_my_*` 返回的内容反推，容易把「当前授权账号」报错。
     * 三个字段都要与令牌/库对得上，而不是「返回了个对象就算通」。
     */
    @Test
    void whoamiReportsTheTokenOwner() {
        String loginName = "it_mcp_who_" + suffix;
        String token = createShopAndLogin(loginName);
        String session = initialize(token);

        String result = callTool(token, session, "whoami", "{}");
        assertThat(result).as("whoami 不该报错").doesNotContain("\"isError\":true");

        Map<String, Object> view = asMap(toolText(result));
        assertThat(view.get("userId"))
                .as("userId 必须是 T_USER.user_id（不是登录名）")
                .isEqualTo(jdbc.queryForObject(
                        "select user_id from public.t_user where login_name = ?", String.class, loginName));
        assertThat(view.get("nickname"))
                .as("nickname 来自令牌 claim（夹具里昵称 = 登录名）").isEqualTo(loginName);
        assertThat(view.get("userType")).as("userType 来自令牌 claim").isEqualTo(Roles.SHOP);
    }

    /**
     * 只读工具必须**标成只读**。
     *
     * 不标的话默认是 {@code destructiveHint=true}，AI 客户端会以为调用有破坏性——
     * 这个字段是给客户端决定"要不要先问用户"用的，标错等于骗它。
     *
     * 本轮起**只对 12 个 `list_*`** 断言：新增的 8 个 `create_*` 确实写库，
     * 把它们也要求成只读就是在测一个假的口径（写工具的标注见下一条用例）。
     */
    @Test
    void listToolsAreMarkedReadOnly() {
        String token = createShopAndLogin("it_mcp_ro_" + suffix);
        String sessionId = initialize(token);

        Map<String, Map<String, Object>> tools = toolsByName(rpc(token, sessionId, 2, "tools/list", "{}"));

        for (String name : READ_TOOLS) {
            Map<String, Object> annotations = annotationsOf(tools.get(name));
            assertThat(annotations.get("readOnlyHint"))
                    .as("%s 应当标成只读（readOnlyHint=true）", name)
                    .isEqualTo(Boolean.TRUE);
            assertThat(annotations.get("destructiveHint"))
                    .as("%s 读操作不该被标成破坏性（destructiveHint=false）", name)
                    .isEqualTo(Boolean.FALSE);
        }
    }

    /**
     * **核心用例**：8 个 `create_*` 的三个标注都要是事实描述。
     *
     * 为什么这条最要紧：`destructiveHint=false` 是本轮开放「新建」的**前提**
     * （见 `docs/MCP适配层.md` §6.1——新建是追加语义，最坏结果是多一条垃圾数据）。
     * 一旦有人给它改回 `true`（或干脆删掉 `annotations`，默认就变 `true`），
     * 这条用例必须红——否则"只开放了不毁数据的写操作"这个承诺没有任何东西在盯。
     */
    @Test
    void createToolsAreMarkedNotDestructive() {
        String token = createShopAndLogin("it_mcp_cro_" + suffix);
        String sessionId = initialize(token);

        Map<String, Map<String, Object>> tools = toolsByName(rpc(token, sessionId, 2, "tools/list", "{}"));

        for (String name : CREATE_TOOLS) {
            Map<String, Object> annotations = annotationsOf(tools.get(name));
            assertThat(annotations.get("readOnlyHint"))
                    .as("%s 会写库，readOnlyHint 必须是 false", name)
                    .isEqualTo(Boolean.FALSE);
            assertThat(annotations.get("destructiveHint"))
                    .as("%s 只新建一条记录、不改既有数据，destructiveHint 必须是 false", name)
                    .isEqualTo(Boolean.FALSE);
            assertThat(annotations.get("idempotentHint"))
                    .as("%s 建两次就是两条，idempotentHint 必须是 false", name)
                    .isEqualTo(Boolean.FALSE);
        }
    }

    /**
     * 全部 163 个工具的标注都必须是事实描述：
     * 只读 → readOnly=true、destructive=false；非破坏性写 → readOnly=false、destructive=false；
     * 改既有记录的写 → readOnly=false、destructive=true。任何新加工具没标注解（Spring AI 默认
     * readOnly=false、destructive=true）都会在这条里暴露成「只读/非破坏性类别的标注不符」。
     */
    @Test
    void everyToolHasTruthfulAnnotations() {
        String token = createShopAndLogin("it_mcp_anno_" + suffix);
        String sessionId = initialize(token);
        Map<String, Map<String, Object>> tools = toolsByName(rpc(token, sessionId, 2, "tools/list", "{}"));

        for (String name : READ_TOOLS) {
            Map<String, Object> a = annotationsOf(tools.get(name));
            assertThat(a.get("readOnlyHint")).as("%s 只读工具 readOnlyHint=true", name).isEqualTo(Boolean.TRUE);
            assertThat(a.get("destructiveHint")).as("%s 只读工具 destructiveHint=false", name).isEqualTo(Boolean.FALSE);
            assertThat(a.get("openWorldHint")).as("%s openWorldHint=false", name).isEqualTo(Boolean.FALSE);
        }
        for (String name : NON_DESTRUCTIVE_WRITE_TOOLS) {
            Map<String, Object> a = annotationsOf(tools.get(name));
            assertThat(a.get("readOnlyHint")).as("%s 会写库 readOnlyHint=false", name).isEqualTo(Boolean.FALSE);
            assertThat(a.get("destructiveHint")).as("%s 非破坏性写 destructiveHint=false", name).isEqualTo(Boolean.FALSE);
        }
        for (String name : DESTRUCTIVE_WRITE_TOOLS) {
            Map<String, Object> a = annotationsOf(tools.get(name));
            assertThat(a.get("readOnlyHint")).as("%s 会写库 readOnlyHint=false", name).isEqualTo(Boolean.FALSE);
            assertThat(a.get("destructiveHint")).as("%s 改既有记录 destructiveHint=true", name).isEqualTo(Boolean.TRUE);
        }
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
     * 13 个只读工具**逐个**覆盖，不抽样（含 whoami）。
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
     * **玩家调任何 MCP 新建工具也被拒**：写工具与读工具过的是**同一道闸门**。
     *
     * 这条比读工具那条更值得单独钉：读走不通只是"看不到"，写走不通才是没被越权造数据。
     * 参数给的是**最小合法形状**（`{"input":{...}}`），这样失败原因只可能是权限，
     * 不可能是"参数缺了导致 schema 先拒"——后者会给出一条不含 40300 的错误，
     * 那时这条用例会红，正好把"闸门被绕过"和"参数写错"分开。
     */
    @Test
    void playerTokenIsRejectedByEveryCreateTool() {
        String player = createUserAndLogin("it_mcp_cgate_" + suffix, Roles.PLAYER);

        String session = initialize(player);
        for (String[] call : createToolCalls()) {
            String result = callTool(player, session, call[0], call[1]);
            assertThat(result).as("%s 应当对玩家报错", call[0]).contains("\"isError\":true");
            assertThat(result).as("%s 的错误应当可读（带 40300）", call[0]).contains("40300");
        }
    }

    /**
     * **玩家调每一个注册的 MCP 工具都被拒**（全部 163 个，不抽样）。
     *
     * 参数不是手写的：按每个工具 `tools/list` 返回的 inputSchema 递归生成「满足 required 的最小
     * 占位参数」——这样不会在 schema 校验阶段先失败（那样文案不含 40300），每条都必须到达
     * 工具方法第一行的 `assertShopRole()` 并拿到可读的 40300。
     */
    @Test
    void playerTokenIsRejectedByEveryRegisteredTool() {
        String player = createUserAndLogin("it_mcp_allgate_" + suffix, Roles.PLAYER);
        String session = initialize(player);
        Map<String, Map<String, Object>> tools = toolsByName(rpc(player, session, 2, "tools/list", "{}"));

        assertThat(tools).as("工具总数应为 163").hasSize(163);
        for (Map.Entry<String, Map<String, Object>> entry : tools.entrySet()) {
            String name = entry.getKey();
            Map<String, Object> args = new LinkedHashMap<>();
            Object schema = entry.getValue().get("inputSchema");
            if (schema instanceof Map<?, ?> schemaMap) {
                @SuppressWarnings("unchecked")
                Map<String, Object> typed = (Map<String, Object>) schemaMap;
                Object generated = placeholderFor(typed);
                if (generated instanceof Map<?, ?> argMap) {
                    for (Map.Entry<?, ?> e : argMap.entrySet()) {
                        args.put(String.valueOf(e.getKey()), e.getValue());
                    }
                }
            }
            String argsJson = MAPPER.writeValueAsString(args);
            String result = callTool(player, session, name, argsJson);
            assertThat(result).as("%s 应当对玩家报错（args=%s）", name, argsJson).contains("\"isError\":true");
            assertThat(result).as("%s 的错误应可读并带 40300（args=%s）", name, argsJson).contains("40300");
        }
    }

    /** 按 inputSchema 生成满足 required 的最小占位值（对象递归、数组给空、标量给合法类型）。 */
    private Object placeholderFor(Map<String, Object> schema) {
        Object enumValues = schema.get("enum");
        if (enumValues instanceof List<?> list && !list.isEmpty()) {
            return list.getFirst();
        }
        Object type = schema.get("type");
        if (type instanceof List<?> types) {
            Object chosen = "string";
            for (Object t : types) {
                if (!"null".equals(String.valueOf(t))) {
                    chosen = t;
                    break;
                }
            }
            type = chosen;
        }
        String typeName = type == null ? (schema.containsKey("properties") ? "object" : "string")
                : String.valueOf(type);
        return switch (typeName) {
            case "object" -> {
                Map<String, Object> result = new LinkedHashMap<>();
                Object required = schema.get("required");
                Object props = schema.get("properties");
                if (required instanceof List<?> keys && props instanceof Map<?, ?> properties) {
                    Map<?, ?> rawProperties = properties;
                    for (Object key : keys) {
                        Object propSchema = rawProperties.get(key);
                        if (propSchema instanceof Map<?, ?> ps) {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> typed = (Map<String, Object>) ps;
                            result.put(String.valueOf(key), placeholderFor(typed));
                        } else {
                            result.put(String.valueOf(key), "x");
                        }
                    }
                }
                yield result;
            }
            case "array" -> new java.util.ArrayList<>();
            case "integer", "number" -> 1;
            case "boolean" -> Boolean.FALSE;
            default -> "x";
        };
    }

    /**
     * **正对照**：同一个招呼下，店家令牌调这 13 个只读工具都正常返回。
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

    /**
     * **核心用例**：走 MCP 建出来的剧本与章节，用 **REST** 读得回来。
     *
     * 这是「MCP 与 REST 是同一份数据」的直接证据。只断言 MCP 自己的返回值是不够的——
     * 那只能证明"函数返回了一个看着像剧本的对象"，证明不了它落了库、也证明不了
     * 另一个入口看得见它。所以这里两次写入之后，两次都转到 REST 口回读并核对字段。
     */
    @Test
    void createScenarioViaMcpLandsInDatabase() {
        String shop = createShopAndLogin("it_mcp_land_" + suffix);
        String session = initialize(shop);

        String scenarioName = "MCP 落地核对 " + suffix;
        String createdScenario = callTool(shop, session, "create_scenario",
                "{\"input\":{\"scenarioName\":\"" + scenarioName + "\"}}");
        assertThat(createdScenario).as("create_scenario 不该报错").doesNotContain("\"isError\":true");

        Map<String, Object> scenarioView = asMap(toolText(createdScenario));
        String scenarioId = String.valueOf(scenarioView.get("scenarioId"));
        assertThat(scenarioId).as("MCP 返回里应当带 scenarioId").isNotBlank().isNotEqualTo("null");

        // ① REST 回读剧本：证明这一行真的在库里，且创建人就是令牌身份（服务端填的）
        ResponseEntity<Map> scenarioResp = get("/api/scenarios/" + scenarioId, shop);
        assertThat(scenarioResp.getStatusCode()).as("REST 应当读得到刚用 MCP 建的剧本")
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> scenario = data(scenarioResp);
        assertThat(scenario.get("scenarioName")).isEqualTo(scenarioName);
        assertThat(scenario.get("status")).isEqualTo("DRAFT");
        assertThat(scenario.get("scenarioId")).isEqualTo(scenarioId);

        // ② 用返回的 scenarioId 建章节（这一步同时证明 scenarioId 是**可用**的，不只是看着像）
        String chapterName = "MCP 第一章";
        String createdChapter = callTool(shop, session, "create_scenario_chapter",
                "{\"input\":{\"scenarioId\":\"" + scenarioId + "\","
                        + "\"chapterNo\":1,\"chapterName\":\"" + chapterName + "\"}}");
        assertThat(createdChapter).as("create_scenario_chapter 不该报错").doesNotContain("\"isError\":true");

        Map<String, Object> chapterView = asMap(toolText(createdChapter));
        String chapterId = String.valueOf(chapterView.get("chapterId"));
        assertThat(chapterId).as("MCP 返回里应当带 chapterId").isNotBlank().isNotEqualTo("null");

        // ③ REST 回读章节：序号、所属剧本、名字三项都要对得上
        ResponseEntity<Map> chapterResp = get("/api/chapters/" + chapterId, shop);
        assertThat(chapterResp.getStatusCode()).as("REST 应当读得到刚用 MCP 建的章节")
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> chapter = data(chapterResp);
        assertThat(chapter.get("chapterNo")).as("章节序号").isEqualTo(1);
        assertThat(chapter.get("scenarioId")).as("章节应当挂在这个剧本下").isEqualTo(scenarioId);
        assertThat(chapter.get("chapterName")).isEqualTo(chapterName);
    }

    /**
     * **业务校验没有被 MCP 层绕过**：非法 `itemType` 一样被拒，且一行都没落库。
     *
     * ## 为什么这里不直接断言 `40000`
     *
     * MCP 的错误结果只带 `ex.getMessage()`（Spring AI 的 `createSyncErrorResult`：
     * `isError=true` + `e.getMessage() + 换行 + 根因.getMessage()`），**错误码不在里面**。
     * 而 `ItemService` 抛的是 `BizException(PARAM_INVALID, "…")`，`PARAM_INVALID` 的
     * 默认文案不参与拼接——所以服务端回的文本里既没有 `40000` 也没有"参数不合法"。
     * 全仓唯一把码写进 message 的地方是 `assertShopRole()` 那句"没有权限（40300）"。
     *
     * 结论：`contains("40000")` 在 MCP 这一层会是**永远红的假判据**，不能写。
     * 想钉住"业务码还是 `40000`"只能去**另一个同源入口**（REST）取——它的响应体里带 code。
     * 所以这条用例的判据是两截：
     * 1. MCP 侧：同一个非法入参被拒，且文案就是 `ItemService` 那句（说明走到了业务校验）；
     * 2. REST 侧：同样的非法入参打到 `POST /api/items`，`code` **确实是 `40000`**。
     * 两截合起来才等于"同一个业务规则、同一个错误码，没有被 MCP 层替换掉"。
     */
    @Test
    void createToolsObeyTheSameBusinessRules() {
        String shop = createShopAndLogin("it_mcp_rule_" + suffix);
        String session = initialize(shop);
        String itemName = "非法类型物品 " + suffix;

        String result = callTool(shop, session, "create_item",
                "{\"input\":{\"itemName\":\"" + itemName + "\","
                        + "\"itemType\":\"NOT_A_TYPE\",\"volume\":1}}");

        assertThat(result).as("非法 itemType 应当被拒").contains("\"isError\":true");
        String text = toolText(result);
        assertThat(text).as("应当落到 ItemService 的字典校验上（说明业务校验没被绕过）")
                .contains("必须取字典")
                .contains("ITEM_TYPE");
        assertThat(text).as("店家令牌已过权限闸门，失败原因不该是 40300").doesNotContain("40300");

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_item where item_name = ?", Integer.class, itemName))
                .as("被业务校验拒掉的请求不该留下任何一行")
                .isZero();

        // REST 侧同一个非法入参：错误码必须是 40000，且文案与 MCP 拿到的是同一句
        ResponseEntity<Map> rest = post("/api/items",
                Map.of("itemName", itemName, "itemType", "NOT_A_TYPE", "volume", 1), shop);
        assertThat(rest.getStatusCode()).as("同一个非法类型在 REST 上也是 400")
                .isEqualTo(ErrorCode.PARAM_INVALID.httpStatus());
        assertThat(codeOf(rest)).as("REST 的码就是 40000").isEqualTo(ErrorCode.PARAM_INVALID.code());
        // MCP 的文本是 `e.getMessage() + 换行 + 根因.getMessage()`（Spring AI 原样拼），
        // 同一个 BizException 会被拼两遍；所以这里用 contains 而不是 isEqualTo。
        assertThat(text).as("MCP 的文案就是 REST 那句 message（同一个 BizException）")
                .contains(String.valueOf(rest.getBody().get("message")));
    }

    /**
     * **归属判定也同源**：店家 B 往店家 A 的剧本里建章节 → 拒，且是 `40302`（不是 `40300`）。
     *
     * 两个码必须分开：`40300` 是"你不是店家"（角色闸门），`40302` 是"这不是你的东西"
     * （归属闸门）。两者都拒，但对调用方的下一步完全不同，混成一个码就等于说不出原因。
     *
     * 与上一条同理：MCP 的文本里没有码，所以"确实是 `40302`"这件事要由 **REST** 那一侧证明——
     * 同样的越权请求打到 `POST /api/scenarios/{id}/chapters` 拿到的 `code` 才是 `40302`。
     * 而 MCP 侧 `doesNotContain("40300")` 排掉的是角色闸门（店家 B 明明过了它）。
     */
    @Test
    void createToolsRespectOwnership() {
        String shopA = createShopAndLogin("it_mcp_owna_" + suffix);
        String shopB = createShopAndLogin("it_mcp_ownb_" + suffix);
        String scenarioId = createDraftScenario(shopA, "MCP 归属 " + suffix);

        String sessionB = initialize(shopB);
        String result = callTool(shopB, sessionB, "create_scenario_chapter",
                "{\"input\":{\"scenarioId\":\"" + scenarioId + "\","
                        + "\"chapterNo\":1,\"chapterName\":\"越权章节\"}}");

        assertThat(result).as("往别人的剧本里建章节应当被拒").contains("\"isError\":true");
        String text = toolText(result);
        assertThat(text).as("应当是「不是归属方」（40302 那一条）的文案")
                .contains("只能修改自己创建的内容");
        assertThat(text).as("店家 B 过了角色闸门，所以不该是 40300 的文案").doesNotContain("40300");

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_chapter where scenario_id = ?", Integer.class, scenarioId))
                .as("被归属校验拒掉的请求不该在那份剧本下留下章节")
                .isZero();

        // REST 侧同样的越权：码必须是 40302（NOT_OWNER），而不是 40300（FORBIDDEN）
        ResponseEntity<Map> rest = post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 1, "chapterName", "越权章节"), shopB);
        assertThat(codeOf(rest)).as("同一个越权动作在 REST 上是 40302，不是 40300")
                .isEqualTo(ErrorCode.NOT_OWNER.code())
                .isNotEqualTo(ErrorCode.FORBIDDEN.code());
        assertThat(text).as("MCP 的文案就是 REST 那句 message（同一个 BizException）")
                .contains(String.valueOf(rest.getBody().get("message")));
    }

    /**
     * 13 个只读工具及其参数——权限用例对 13 个都要覆盖，所以抽出来共用。
     *
     * 参数给的是**能正常返回**的形状（店家正控要用同一份）：无参的传 `{}`，
     * 需要 id 的传真实 id，其余可选过滤项不传（不传 = 不过滤，是最窄的请求）。
     */
    private List<String[]> readToolCalls(String scenarioId) {
        return List.of(
                new String[]{"whoami", "{}"},
                new String[]{"list_my_scenarios", "{}"},
                new String[]{"list_scenario_chapters", "{\"scenarioId\":\"" + scenarioId + "\"}"},
                new String[]{"list_shelvable_scenarios", "{}"},
                new String[]{"list_my_maps", "{}"},
                new String[]{"list_my_buildings", "{}"},
                new String[]{"list_my_npc_characters", "{}"},
                new String[]{"list_items", "{}"},
                new String[]{"list_skills", "{}"},
                new String[]{"list_talents", "{}"},
                new String[]{"list_races", "{}"},
                new String[]{"list_professions", "{}"},
                new String[]{"list_dicts", "{}"});
    }

    /**
     * 8 个新建工具的**最小合法入参**（注意形状：参数包在 `input` 里，见类注释）。
     *
     * 只用来验权限闸门，所以 id 类字段填一个不存在的占位值就够了——
     * 权限判在所有入参使用之前。除 `create_scenario` 外都故意带上"看起来合法"的值，
     * 免得将来有人把闸门挪到入参校验后面时，失败原因变成参数问题而掩盖权限问题。
     */
    private List<String[]> createToolCalls() {
        return List.of(
                new String[]{"create_scenario",
                        "{\"input\":{\"scenarioName\":\"MCP 闸门\"}}"},
                new String[]{"create_scenario_chapter",
                        "{\"input\":{\"scenarioId\":\"missing\",\"chapterNo\":1,"
                                + "\"chapterName\":\"第一章\"}}"},
                new String[]{"create_map",
                        "{\"input\":{\"chapterId\":\"missing\",\"mapName\":\"图\","
                                + "\"rowCount\":2,\"colCount\":2,\"mapType\":\"PLAIN\"}}"},
                new String[]{"create_building",
                        "{\"input\":{\"buildingName\":\"屋\",\"cells\":[{\"rowNo\":0,\"colNo\":0,"
                                + "\"cellType\":\"GRASS\",\"isEntrance\":1}]}}"},
                new String[]{"create_npc_character",
                        "{\"input\":{\"characterName\":\"NPC\",\"gender\":\"MALE\","
                                + "\"raceId\":\"missing\"}}"},
                new String[]{"create_item",
                        "{\"input\":{\"itemName\":\"物品\",\"itemType\":\"OTHER\",\"volume\":1}}"},
                new String[]{"create_skill",
                        "{\"input\":{\"skillName\":\"技能\",\"skillType\":\"ACTIVE\","
                                + "\"costs\":[{\"costType\":\"PROFESSION\",\"costAmount\":1}]}}"},
                new String[]{"create_talent",
                        "{\"input\":{\"talentName\":\"天赋\",\"talentType\":\"ACTIVE\","
                                + "\"talentLevel\":1}}"},
                new String[]{"create_persona",
                        "{\"input\":{\"personaName\":\"MCP 权限占位人格\",\"worldviewId\":\"missing\"}}"});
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
        ResponseEntity<byte[]> resp = raw(token, null, body);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return resp.getHeaders().getFirst("Mcp-Session-Id");
    }

    /**
     * 发一次 JSON-RPC 并取出载荷。
     *
     * ⚠️ **必须按字节读、再自己按 UTF-8 解码**（见 {@link #raw}）：
     * 这条端点回的是 `text/event-stream` 且**不带 `charset`**，
     * Spring 的 {@code StringHttpMessageConverter} 在这种情况按 **ISO-8859-1** 解，
     * 中文断言会拿到一串 `åªè½ä¿®...`——看着像业务错了，其实是解码错了。
     * 这不是被测系统的缺陷，是客户端读法的问题，所以修在测试这一侧。
     */
    private String rpc(String token, String sessionId, int id, String method, String paramsJson) {
        ResponseEntity<byte[]> resp = raw(token, sessionId,
                "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + paramsJson + "}");
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return jsonRpcPayload(utf8(resp));
    }

    private String callTool(String token, String sessionId, String name, String argsJson) {
        return rpc(token, sessionId, 3, "tools/call",
                "{\"name\":\"" + name + "\",\"arguments\":" + argsJson + "}");
    }

    /** 按 **字节** 取响应体：`String` 转换器会按 ISO-8859-1 解掉没有 charset 的 SSE。 */
    private ResponseEntity<byte[]> raw(String token, String sessionId, String body) {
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
                .toEntity(byte[].class);
    }

    /** 响应体 → UTF-8 文本（MCP 端点回的是 UTF-8 但没声明，所以不交给转换器猜）。 */
    private String utf8(ResponseEntity<byte[]> resp) {
        byte[] body = resp.getBody();
        return body == null ? "" : new String(body, StandardCharsets.UTF_8);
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
        // 判据用「第一个非空白字符是不是 `{`」，而不是「是不是以 event:/data: 开头」：
        // 实测（Spring AI 2.0.1 + MCP SDK 2.0.0）这条流的第一行是 **`id:<uuid>`**，
        // 之后才是 `event:message` 与 `data:{...}`。按前缀判断会把整段 SSE 当成 JSON 返回，
        // 解析时炸在 `Unrecognized token 'id'`。
        String trimmed = body.stripLeading();
        if (trimmed.startsWith("{")) {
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

    // ---------- JSON-RPC 载荷的拆包（断言要看的是里面的字段，不是子串）----------

    /** `tools/list` 的结果 → 工具名 → 整个工具对象（含 `annotations` / `inputSchema`）。 */
    private Map<String, Map<String, Object>> toolsByName(String payload) {
        Map<String, Object> result = toolResult(payload);
        Object raw = result.get("tools");
        assertThat(raw).as("tools/list 的结果里应当有 tools 数组：%s", payload).isInstanceOf(List.class);
        Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
        for (Object item : (List<?>) raw) {
            assertThat(item).isInstanceOf(Map.class);
            @SuppressWarnings("unchecked")
            Map<String, Object> tool = (Map<String, Object>) item;
            byName.put(String.valueOf(tool.get("name")), tool);
        }
        return byName;
    }

    /** 取一个工具的 `annotations`（没标时给空 Map，让断言自己报"缺了"而不是 NPE）。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> annotationsOf(Map<String, Object> tool) {
        assertThat(tool).as("工具清单里应当有这个名字").isNotNull();
        Object annotations = tool.get("annotations");
        assertThat(annotations).as("%s 应当带 annotations", tool.get("name")).isInstanceOf(Map.class);
        return (Map<String, Object>) annotations;
    }

    /** JSON-RPC 响应里的 `result`（`tools/call` 与 `tools/list` 都走这里）。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> toolResult(String payload) {
        Map<String, Object> root = asMap(payload);
        Object result = root.get("result");
        assertThat(result).as("JSON-RPC 响应里应当有 result：%s", payload).isInstanceOf(Map.class);
        return (Map<String, Object>) result;
    }

    /** `tools/call` 结果的正文：工具返回的是**字符串化的 JSON**，所以这里拿到的是一个 JSON 字符串。 */
    @SuppressWarnings("unchecked")
    private String toolText(String payload) {
        Map<String, Object> result = toolResult(payload);
        Object content = result.get("content");
        assertThat(content).as("tool 结果应当带 content 数组：%s", payload).isInstanceOf(List.class);
        List<Object> items = (List<Object>) content;
        assertThat(items).as("tool 结果的 content 不该为空：%s", payload).isNotEmpty();
        Object first = items.getFirst();
        assertThat(first).isInstanceOf(Map.class);
        return String.valueOf(((Map<String, Object>) first).get("text"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(String json) {
        assertThat(json).as("要解析的 JSON 文本不该为空").isNotBlank();
        Object parsed = MAPPER.readValue(json, Map.class);
        assertThat(parsed).as("应当是一个 JSON 对象：%s", json).isInstanceOf(Map.class);
        return (Map<String, Object>) parsed;
    }

    /** REST 统一包装里的 `code`（MCP 的文本不带码，所以码只能从 REST 侧读）。 */
    private int codeOf(ResponseEntity<Map> response) {
        Map<String, Object> body = response.getBody();
        assertThat(body).as("错误响应应当有统一包装").isNotNull();
        Object code = body.get("code");
        assertThat(code).as("统一包装里应当有 code").isNotNull();
        return Integer.parseInt(String.valueOf(code));
    }

    private String createDraftScenario(String token, String name) {
        ResponseEntity<Map> resp = post("/api/scenarios", Map.of("scenarioName", name), token);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return data(resp).get("scenarioId").toString();
    }
}
