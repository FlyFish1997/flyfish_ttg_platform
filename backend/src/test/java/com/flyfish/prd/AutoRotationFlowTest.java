package com.flyfish.prd;

import com.flyfish.prd.user.UserService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * ：**自动轮转调度器**的端到端判据（契约 {@code docs/接口契约.md} §51）。
 *
 * 与 {@code AiFlowTest} 同一套手法：JDK 自带 {@code com.sun.net.httpserver.HttpServer} 起假 AI
 * 中心（不引依赖、端口 0），真实 HTTP 跑「调度器 tick → 内部发起 → 落待审 / 失败暂停 → 主持人恢复」
 * 整条链；等待用 {@link org.awaitility.Awaitility} 轮询，不靠 `Thread.sleep` 赌时序。
 *
 * # 为什么本类用独立的 H2 库
 *
 * 调度器是**后台线程**：如果和其它测试类共用 `target/it-db/api`，别的测试上下文的调度器
 * （tick 默认 3 秒）也会扫到本类造的「自动轮转开启」战役，两个假 AI 中心会同时收到请求，
 * 断言必然飘。所以本类用 `target/it-db/auto-rotation` 独立库 + `tick-ms = 500`（配置下限），
 * 与其它测试类互不可见。
 *
 * # 覆盖（对应任务清单 ①~⑦）
 *
 * 1. **开关缺省关**：`PUT` 不带两字段 → `autoRotationEnabled = false` / 间隔 3，且不发起；
 *    `ai_enabled = 0` + `auto_rotation_enabled = 1` 同样不发起（扫描对象是两个 1 的交集）；
 * 2. **战斗内自动发起**：先手已结算、当前行动者是已绑定人格的 NPC → 自动落一条
 *    `PENDING_REVIEW`（带 `battleId` / `roundNo`）；批准后**同回合不重复发起**（实现期解读 A′）；
 * 3. **非战斗轮转 + 节流**：按 `character_id` 升序取第一位 → 批准后**间隔内不连发** →
 *    把最近一条决策的时间改早（制造「到点」）→ 下一位 NPC；
 * 4. **待审闸门**：该战役已有 `PENDING_REVIEW` 时调度器跳过（不会多出第二条）；
 * 5. **AI 中心失败 → 暂停**：stub 故意回一次 HTTP 500 → 该次决策 `FAILED`、`ai_enabled = 0`、
 *    系统操作日志（`operator_id = SYSTEM`，detail 含 errorCode / decisionId / characterId / reason）、
 *    `GET ai/config.lastAutoPause` 同步可见；且**暂停是幂等的**（不重复写日志）；
 * 6. **主持人恢复后继续**：`PUT ai/config` 重新开启托管 → 下一次 tick 继续发起；
 * 7. **应用层校验第 67 条**：间隔 0 / 61 / 非整数、开关 2 → `40000`；PUT 缺省 = `false` / 3
 *    且仍是**整体替换**（第二次只带 `aiEnabled` 会把两字段冲回缺省）。
 *
 * 已知覆盖缺口（交付时写进回报）：`tick-ms` 越界「启动失败」没有用例（那需要单独一个
 * `ApplicationContextRunner` / 独立上下文，且会让整个测试类起不来）；由
 * {@code AiAutoRotationProperties#validate} 的显式判断 + 类注释保证。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        // 独立库：调度器是后台线程，与其它测试类共享库会互相扫到对方的战役（见类注释）。
        "spring.datasource.url=jdbc:h2:file:./target/it-db/auto-rotation;AUTO_SERVER=TRUE"
})
class AutoRotationFlowTest extends AbstractApiTest {

    /** 契约 §46.6 / §51 冻结的错误码（字面量）：参数不合法。 */
    private static final int PARAM_INVALID = 40000;

    /** 调度器 tick（配置下限 500ms；契约 §51.3 范围 500..60000）。 */
    private static final long TICK_MS = 500L;

    /** 轮询等待上限：默认 tick 500ms，10 秒足够跑十几轮（慢机上也不赌时序）。 */
    private static final Duration WAIT = Duration.ofSeconds(10);

    /** 假 AI 中心：下一次 `/v1/decisions` 回 HTTP 500（一次），之后恢复正常。 */
    private static final AtomicBoolean FAIL_NEXT = new AtomicBoolean(false);
    /** 被调用次数（诊断用，不进判据）。 */
    private static final AtomicInteger CALL_COUNT = new AtomicInteger();

    private static final Pattern REQUEST_ID = Pattern.compile("\"requestId\"\\s*:\\s*\"([0-9a-zA-Z]+)\"");
    private static final Pattern ATTEMPT_NO = Pattern.compile("\"attemptNo\"\\s*:\\s*(\\d+)");
    private static final HttpServer STUB;

    static {
        try {
            STUB = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            STUB.createContext("/v1/decisions", exchange -> {
                CALL_COUNT.incrementAndGet();
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Matcher idMatcher = REQUEST_ID.matcher(body);
                Matcher attemptMatcher = ATTEMPT_NO.matcher(body);
                String requestId = idMatcher.find() ? idMatcher.group(1) : "unknown";
                String attemptNo = attemptMatcher.find() ? attemptMatcher.group(1) : "1";
                int status = 200;
                String json;
                if (FAIL_NEXT.getAndSet(false)) {
                    // 非 2xx → AiCenterClient 转 50202（契约 §46.6）；覆盖 §51.3 的失败暂停路径。
                    status = 500;
                    json = "{\"error\":\"stub 故意失败一次\"}";
                } else {
                    json = "{\"protocolVersion\":\"1.0\",\"requestId\":\"" + requestId
                            + "\",\"attemptNo\":" + attemptNo
                            + ",\"actionType\":\"SAY\",\"params\":{},"
                            + "\"dialogueText\":\"自动轮转的 NPC 开口了\",\"reason\":\"按人格说话\","
                            + "\"confidence\":0.8}";
                }
                byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            });
            STUB.start();
        } catch (IOException e) {
            throw new IllegalStateException("假 AI 中心启动失败", e);
        }
    }

    @DynamicPropertySource
    static void autoRotationProperties(DynamicPropertyRegistry registry) {
        registry.add("app.ai-center.enabled", () -> true);
        registry.add("app.ai-center.base-url", () -> "http://127.0.0.1:" + STUB.getAddress().getPort());
        registry.add("app.ai-center.shared-secret", () -> "test-secret");
        registry.add("app.ai-center.decision-timeout-ms", () -> 2000);
        registry.add("app.ai-center.auto-rotation.enabled", () -> true);
        registry.add("app.ai-center.auto-rotation.tick-ms", () -> TICK_MS);
    }

    /** 解析操作日志 `detail` / 决策原文用（与 Spring MVC 同一份 ObjectMapper）。 */
    @Autowired
    private ObjectMapper objectMapper;

    /**
     * 每个用例开始前把本库里的「自动轮转」全部关掉：上一次跑挂掉可能留下 `ai_enabled = 1` +
     * `auto_rotation_enabled = 1` 的旧战役，调度器会在本用例还没造数据时就发起决策。
     */
    @BeforeEach
    void silenceLeftoverAutoRotation() {
        jdbc.update("update public.t_ai_campaign_config set ai_enabled = 0, auto_rotation_enabled = 0");
        FAIL_NEXT.set(false);
    }

    /** 每个用例结束后同样关掉：不让后台线程在后续用例里继续发起（本类库独立，改动无外溢）。 */
    @AfterEach
    void stopAutoRotationAfterEach() {
        jdbc.update("update public.t_ai_campaign_config set ai_enabled = 0, auto_rotation_enabled = 0");
        FAIL_NEXT.set(false);
    }

    // ============================================================ ① 开关缺省关

    /**
     * `PUT` 不带两字段 → 视图缺省 `false` / 3（契约 §51.5「PUT 仍是整体替换，缺省 = false / 3」），
     * 且调度器**不发起**（缺省关，契约 §51.8「演示库重启后缺省 0，不会自己开轮转」）。
     */
    @Test
    void autoRotationDefaultsOffAndDoesNotTrigger() {
        String shopToken = createShopAndLogin("auto_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String campaignId = campaignRow(shopId);
        String npcId = npcRow(shopId, "persona-a");
        campaignCharacterRow(campaignId, npcId);

        Map<String, Object> saved = data(put("/api/campaigns/" + campaignId + "/ai/config",
                Map.of("aiEnabled", true, "rules", List.of()), shopToken));
        assertThat(saved.get("autoRotationEnabled")).as("PUT 缺省 = 关").isEqualTo(false);
        assertThat(saved.get("autoRotationIntervalSeconds")).as("PUT 缺省 = 3").isEqualTo(3);
        assertThat(saved.get("lastAutoPause")).as("没有暂停过 → null").isNull();

        // 再显式开自动轮转但关闭托管：扫描对象是两个 1 的交集（§51.2），仍不该发起。
        data(put("/api/campaigns/" + campaignId + "/ai/config",
                Map.of("aiEnabled", false, "autoRotationEnabled", true,
                        "autoRotationIntervalSeconds", 1, "rules", List.of()), shopToken));

        awaitNothing(campaignId, "缺省关 / 托管关闭时不应自动发起");
    }

    // ============================================================ ② 战斗内自动发起

    /**
     * 战斗内：先手已结算、唯一在战参战者 = 已绑定人格的 NPC → 自动落一条待审，带
     * `battleId` / `roundNo`。批准后同回合**不再重复发起**（实现期解读 A′：AI 决策行也算
     * 「本回合已行动」，否则 SAY 不写 `T_CAMPAIGN_ACTION` 会让同一个 NPC 每 tick 重复发起）。
     */
    @Test
    void battleCurrentActorNpcIsTriggeredAutomatically() {
        String shopToken = createShopAndLogin("auto_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        AiWorld world = newAiWorld(shopToken);
        String npcId = npcRow(shopId, "persona-battle");
        String campaignCharacterId = campaignCharacterRow(world.campaignId(), npcId);
        String battleId = startBattle(shopToken, world.campaignId(), world.mapId());
        addBattleParticipant(shopToken, battleId, campaignCharacterId);
        // A′ 的前提：先手已结算（否则调度器不知道「当前」是谁）。
        post("/api/battles/" + battleId + "/initiative", null, shopToken);
        putAutoRotation(shopToken, world.campaignId(), 3);

        Map<String, Object> decision = awaitFirstDecision(world.campaignId(), shopToken);
        assertThat(decision.get("battleId")).as("战斗内发起必须带 battleId").isEqualTo(battleId);
        assertThat(decision.get("characterId")).as("当前行动者 = 已绑定人格的 NPC").isEqualTo(npcId);
        assertThat(decision.get("roundNo")).as("roundNo 由战斗现状取").isEqualTo(1);
        assertThat(decision.get("status")).isEqualTo("PENDING_REVIEW");

        // 批准 → 执行（SAY 只写叙事，不写 T_CAMPAIGN_ACTION）；A′ 仍视为本回合已行动。
        data(post("/api/campaigns/" + world.campaignId() + "/ai/decisions/"
                + decision.get("decisionId") + "/approve", null, shopToken));
        awaitStill(world.campaignId(), 1, "A′：同一回合同一 NPC 不应重复发起");
    }

    // ============================================================ ③ 非战斗轮转 + 节流

    /**
     * 非战斗：候选按 `character_id` 升序，第一位先发；批准后**间隔内不连发**；把最近一条
     * 非战斗决策的时间改早（制造「到点」）后，下一位 NPC 发起（尾部不走到，两张卡验证续位）。
     */
    @Test
    void narrativeRotationFollowsNpcOrderAndThrottles() {
        String shopToken = createShopAndLogin("auto_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String campaignId = campaignRow(shopId);
        String first = npcRow(shopId, "persona-first");
        String second = npcRow(shopId, "persona-second");
        campaignCharacterRow(campaignId, first);
        campaignCharacterRow(campaignId, second);
        // character_id 是 UUID：升序起点由真实 ID 决定，不假设插入顺序。
        String smaller = first.compareTo(second) < 0 ? first : second;
        String larger = smaller.equals(first) ? second : first;
        putAutoRotation(shopToken, campaignId, 5);

        Map<String, Object> firstDecision = awaitFirstDecision(campaignId, shopToken);
        assertThat(firstDecision.get("characterId")).as("起点 = 候选第一位（character_id 升序）")
                .isEqualTo(smaller);
        assertThat(firstDecision.get("battleId")).as("非战斗决策不带 battleId").isNull();

        // 批准掉待审（否则待审闸门会先挡住，测不到「节流」本身）。
        data(post("/api/campaigns/" + campaignId + "/ai/decisions/"
                + firstDecision.get("decisionId") + "/approve", null, shopToken));

        // 节流窗口内（5 秒）不应出现第二条：等约 1.1 秒（≥ 2 个 tick）后计数仍为 1。
        sleepSilently(1100);
        assertThat(decisionRows(campaignId)).as("间隔内不连发").hasSize(1);

        // 把最近一条非战斗决策的 created_at 改早 10 秒 = 制造「已到间隔」；下一次 tick 应轮到下一位。
        jdbc.update("update public.t_ai_decision set created_at = ? where campaign_id = ?"
                + " and battle_id is null", LocalDateTime.now().minusSeconds(10), campaignId);
        Map<String, Object> secondDecision = awaitDecisionCount(campaignId, 2, shopToken).get(1);
        assertThat(secondDecision.get("characterId")).as("续位 = 最近一条非战斗决策的下一位")
                .isEqualTo(larger);
        assertThat(secondDecision.get("status")).isEqualTo("PENDING_REVIEW");
    }

    // ============================================================ ④ 待审闸门

    /** 该战役已有 `PENDING_REVIEW` → 调度器跳过（§51.2 第 1 条），不会多出第二条。 */
    @Test
    void pendingReviewSkipsAutoRotation() {
        String shopToken = createShopAndLogin("auto_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String campaignId = campaignRow(shopId);
        String npcId = npcRow(shopId, "persona-pending");
        campaignCharacterRow(campaignId, npcId);
        // 先只开托管（自动轮转关）→ 主持人手工发起一条，制造待审窗口；再打开自动轮转。
        // 这个顺序是刻意的：若先开自动轮转，调度器可能抢在手工发起之前先落一条（race）。
        data(put("/api/campaigns/" + campaignId + "/ai/config",
                Map.of("aiEnabled", true, "rules", List.of()), shopToken));
        data(post("/api/campaigns/" + campaignId + "/ai/decisions",
                Map.of("characterId", npcId), shopToken));
        assertThat(decisionRows(campaignId)).hasSize(1);

        putAutoRotation(shopToken, campaignId, 1);
        awaitStill(campaignId, 1, "待审期间调度器必须跳过");
    }

    // ============================================================ ⑤ 失败 → 暂停

    /**
     * stub 回一次 HTTP 500 → `50202`：该次决策 `FAILED`、该战役 `ai_enabled = 0`、写系统操作日志、
     * `GET ai/config.lastAutoPause` 可见（错误码 / 时间 / 简述）；并验证暂停**幂等**（不重复写日志）。
     */
    @Test
    void aiCenterFailurePausesCampaignAndExposesLastAutoPause() {
        String shopToken = createShopAndLogin("auto_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String campaignId = campaignRow(shopId);
        String npcId = npcRow(shopId, "persona-fail");
        campaignCharacterRow(campaignId, npcId);

        // 先把 stub 置成「失败一次」，再打开自动轮转——否则调度器可能抢在置位之前先成功一次。
        FAIL_NEXT.set(true);
        putAutoRotation(shopToken, campaignId, 1);
        awaitUntil("AI 中心失败后托管应被自动暂停", () ->
                Boolean.FALSE.equals(config(shopToken, campaignId).get("aiEnabled")));

        Map<String, Object> config = config(shopToken, campaignId);
        assertThat(config.get("autoRotationEnabled")).as("暂停只关托管，不动自动轮转开关").isEqualTo(true);
        @SuppressWarnings("unchecked")
        Map<String, Object> lastAutoPause = (Map<String, Object>) config.get("lastAutoPause");
        assertThat(lastAutoPause).as("GET config.lastAutoPause 必须可见").isNotNull();
        assertThat(lastAutoPause.get("errorCode")).as("错误码 ∈ {50200,50201,50202}").isIn(50200, 50201, 50202);
        assertThat(lastAutoPause.get("at")).as("暂停时刻").isNotNull();
        assertThat(String.valueOf(lastAutoPause.get("detail"))).as("给前端看的简述非空").isNotBlank();

        // 该次决策行置 FAILED（AI 中心类失败不产生待审行）。
        List<Map<String, Object>> rows = decisionRows(campaignId);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("STATUS")).isEqualTo("FAILED");
        assertThat(rows.get(0).get("CHARACTER_ID")).isEqualTo(npcId);

        // 系统操作日志：operator = SYSTEM、target = 该战役、detail 带四个契约字段。
        List<Map<String, Object>> logs = systemPauseLogs(campaignId);
        assertThat(logs).as("失败暂停写且只写一条系统日志").hasSize(1);
        Map<String, Object> detail = parseJson(String.valueOf(logs.get(0).get("DETAIL")));
        assertThat(detail.get("errorCode")).isIn(50200, 50201, 50202);
        assertThat(detail.get("decisionId")).isEqualTo(rows.get(0).get("DECISION_ID"));
        assertThat(detail.get("characterId")).isEqualTo(npcId);
        assertThat(String.valueOf(detail.get("reason"))).isNotBlank();
        assertThat(detail.get("action")).isEqualTo("auto_pause");

        // 暂停后不会再发起、也不会重复写日志（幂等）。
        sleepSilently(1200);
        assertThat(decisionRows(campaignId)).as("暂停后不再发起").hasSize(1);
        assertThat(systemPauseLogs(campaignId)).as("暂停日志幂等").hasSize(1);
    }

    // ============================================================ ⑥ 主持人恢复

    /** 主持人 `PUT ai/config` 重新开启托管 → 下一次 tick 继续发起；恢复动作写日志。 */
    @Test
    void hostResumeLetsSchedulerContinue() {
        String shopToken = createShopAndLogin("auto_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String campaignId = campaignRow(shopId);
        String npcId = npcRow(shopId, "persona-resume");
        campaignCharacterRow(campaignId, npcId);

        // 先置失败位再开自动轮转，避免「抢在置位之前成功一次」的 race。
        FAIL_NEXT.set(true);
        putAutoRotation(shopToken, campaignId, 1);
        awaitUntil("先进入自动暂停", () ->
                Boolean.FALSE.equals(config(shopToken, campaignId).get("aiEnabled")));

        // 主持人重新开启托管（保持自动轮转开启）→ 恢复动作写 T_OPERATION_LOG（§51.3）。
        Map<String, Object> resumed = putAutoRotation(shopToken, campaignId, 1);
        assertThat(resumed.get("aiEnabled")).as("恢复后托管重新开启").isEqualTo(true);

        Map<String, Object> nextDecision = awaitDecisionCount(campaignId, 2, shopToken).get(1);
        assertThat(nextDecision.get("status")).as("恢复后下一次 tick 继续发起").isEqualTo("PENDING_REVIEW");
        assertThat(nextDecision.get("battleId")).isNull();

        List<Map<String, Object>> resumeLogs = jdbc.queryForList(
                "select detail from public.t_operation_log"
                        + " where target_type = 'CAMPAIGN' and target_id = ? and operator_id <> 'SYSTEM'"
                        + " order by created_at desc", campaignId);
        assertThat(resumeLogs).as("恢复动作必须留痕").isNotEmpty();
        assertThat(parseJson(String.valueOf(resumeLogs.get(0).get("DETAIL"))).get("action"))
                .as("恢复日志用 auto_resume 区分").isEqualTo("auto_resume");
    }

    // ============================================================ ⑦ 应用层校验第 67 条

    /**
     * 间隔 1..60、开关 0/1（越界 / 非整数 → `40000`）；PUT 缺省 = `false` / 3 且是**整体替换**。
     */
    @Test
    void configValidationAndReplacementSemantics() {
        String shopToken = createShopAndLogin("auto_shop_" + suffix);
        String shopId = me(shopToken).get("userId").toString();
        String campaignId = campaignRow(shopId);
        String path = "/api/campaigns/" + campaignId + "/ai/config";

        // 缺省：两字段都给缺省值（整体替换语义下「不传 = 关 / 3」）。
        Map<String, Object> saved = data(put(path, Map.of("aiEnabled", true, "rules", List.of()), shopToken));
        assertThat(saved.get("autoRotationEnabled")).isEqualTo(false);
        assertThat(saved.get("autoRotationIntervalSeconds")).isEqualTo(3);

        // 越界 / 非整数 / 开关非 0-1 → 40000。
        for (Object badInterval : List.of(0, 61, "abc", 1.5)) {
            Map<String, Object> body = new HashMap<>();
            body.put("aiEnabled", true);
            body.put("autoRotationEnabled", true);
            body.put("autoRotationIntervalSeconds", badInterval);
            body.put("rules", List.of());
            assertThat(code(put(path, body, shopToken)))
                    .as("interval 越界 / 非整数必须 40000：%s", badInterval).isEqualTo(PARAM_INVALID);
        }
        assertThat(code(put(path, Map.of("aiEnabled", true, "autoRotationEnabled", 2,
                "rules", List.of()), shopToken)))
                .as("开关只收 0 / 1").isEqualTo(PARAM_INVALID);
        // 非法请求不能改动已存配置（校验在写之前）。
        assertThat(config(shopToken, campaignId).get("autoRotationIntervalSeconds")).isEqualTo(3);

        // 边界值 1 / 60 都合法；再 PUT 只带 aiEnabled → 两字段被整体替换回缺省。
        Map<String, Object> boundary = data(put(path, Map.of("aiEnabled", true,
                "autoRotationEnabled", 1, "autoRotationIntervalSeconds", 60, "rules", List.of()), shopToken));
        assertThat(boundary.get("autoRotationEnabled")).isEqualTo(true);
        assertThat(boundary.get("autoRotationIntervalSeconds")).isEqualTo(60);
        Map<String, Object> replaced = data(put(path, Map.of("aiEnabled", true, "rules", List.of()), shopToken));
        assertThat(replaced.get("autoRotationEnabled")).as("整体替换：缺省 = 关").isEqualTo(false);
        assertThat(replaced.get("autoRotationIntervalSeconds")).as("整体替换：缺省 = 3").isEqualTo(3);
    }

    // ============================================================ 夹具

    private Map<String, Object> me(String token) {
        return data(get("/api/users/me", token));
    }

    /** 直接落战役行（同 {@code AiFlowTest}：配置读写只认 `campaign.shop_id`，不需要完整剧本链）。 */
    private String campaignRow(String shopId) {
        String id = UserService.newId();
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into t_campaign (campaign_id, campaign_name, shop_id, status, created_at, updated_at) "
                + "values (?, ?, ?, ?, ?, ?)", id, "自动轮转战役 " + suffix, shopId, "OPEN", now, now);
        return id;
    }

    /** 直接落一张已绑定人格的 NPC 卡（同 {@code AiFlowTest.npcRow}）。 */
    private String npcRow(String shopId, String personaId) {
        String id = UserService.newId();
        LocalDateTime now = LocalDateTime.now();
        // （批次 95 / 契约 §88.2）空值按 0 → 空生命即鬼魂态；「通过」会真的执行 SAY，夹具必须给生命值。
        jdbc.update("insert into t_character (character_id, user_id, character_kind, character_name, "
                        + "persona_id, status, level, health_point, max_health_point,"
                        + " stamina_point, max_stamina_point, created_at, updated_at)"
                        + " values (?, ?, 'NPC', ?, ?, 'ACTIVE', 1, 100, 100, 10, 10, ?, ?)",
                id, shopId, "自动轮转 NPC " + suffix, personaId + "-" + suffix, now, now);
        return id;
    }

    private String campaignCharacterRow(String campaignId, String characterId) {
        String id = UserService.newId();
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into t_campaign_character (campaign_character_id, campaign_id, character_id,"
                        + " status, combat_status, created_at, updated_at)"
                        + " values (?, ?, ?, 'ACTIVE', 'FIGHTABLE', ?, ?)",
                id, campaignId, characterId, now, now);
        return id;
    }

    /** 一套最小「剧本 → 章节 → 书架 → 战役 → 地图」夹具（与 {@code AiFlowTest.newAiWorld} 同法）。 */
    private record AiWorld(String campaignId, String mapId) {
    }

    private AiWorld newAiWorld(String shopToken) {
        String scenarioId = data(post("/api/scenarios", Map.of(
                "scenarioName", "自动轮转剧本 " + suffix, "scenarioSummary", "自动化测试"), shopToken))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", Map.of(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), shopToken))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, shopToken);
        post("/api/scenarios/" + scenarioId + "/publish", null, shopToken);
        String bookshelfId = data(post("/api/bookshelves",
                Map.of("bookshelfName", "自动轮转书架 " + suffix), shopToken))
                .get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios",
                Map.of("scenarioId", scenarioId), shopToken);
        String campaignId = data(post("/api/campaigns", Map.of(
                "campaignName", "自动轮转战役 " + suffix, "scenarioId", scenarioId), shopToken))
                .get("campaignId").toString();
        String mapId = data(post("/api/maps", Map.of(
                "chapterId", chapterId, "mapName", "自动轮转地图 " + suffix,
                "rowCount", 3, "colCount", 3, "mapType", "OUTDOOR"), shopToken))
                .get("mapId").toString();
        return new AiWorld(campaignId, mapId);
    }

    private String startBattle(String shopToken, String campaignId, String mapId) {
        return data(post("/api/campaigns/" + campaignId + "/battles",
                Map.of("mapId", mapId, "randomSeed", 7), shopToken)).get("battleId").toString();
    }

    private void addBattleParticipant(String shopToken, String battleId, String campaignCharacterId) {
        data(post("/api/battles/" + battleId + "/participants",
                Map.of("campaignCharacterId", campaignCharacterId), shopToken));
    }

    // ---------- 自动轮转专用夹具 / 断言 ----------

    /** 开托管 + 开自动轮转（指定间隔），返回 `GET/PUT config` 的 data。 */
    private Map<String, Object> putAutoRotation(String shopToken, String campaignId, int intervalSeconds) {
        Map<String, Object> body = new HashMap<>();
        body.put("aiEnabled", true);
        body.put("autoRotationEnabled", true);
        body.put("autoRotationIntervalSeconds", intervalSeconds);
        body.put("rules", List.of());
        return data(put("/api/campaigns/" + campaignId + "/ai/config", body, shopToken));
    }

    private Map<String, Object> config(String shopToken, String campaignId) {
        return data(get("/api/campaigns/" + campaignId + "/ai/config", shopToken));
    }

    /** 该战役的全部决策行（JDBC 直查；断言状态 / 角色 / 耗时用，HTTP 的决策列表是同一份数据）。 */
    private List<Map<String, Object>> decisionRows(String campaignId) {
        return jdbc.queryForList("select * from public.t_ai_decision where campaign_id = ?"
                + " order by created_at, decision_id", campaignId);
    }

    /** 系统写入的暂停日志（`operator_id = SYSTEM` 且 detail.action = auto_pause）。 */
    private List<Map<String, Object>> systemPauseLogs(String campaignId) {
        return jdbc.queryForList("select log_id, detail, created_at from public.t_operation_log"
                        + " where target_type = 'CAMPAIGN' and target_id = ? and operator_id = 'SYSTEM'"
                        + " and action_type = 'AI_DECISION_REVIEW'"
                        + " and detail like '%\"action\":\"auto_pause\"%'"
                        + " order by created_at", campaignId);
    }

    /** 等到该战役出现第一条决策，返回其视图（HTTP 决策列表里的元素）。 */
    private Map<String, Object> awaitFirstDecision(String campaignId, String shopToken) {
        return awaitDecisionCount(campaignId, 1, shopToken).get(0);
    }

    /** 等到该战役的决策行数达到 `expected`，返回**按时间升序**的前 `expected` 条（HTTP 列表是倒序）。 */
    private List<Map<String, Object>> awaitDecisionCount(String campaignId, int expected, String shopToken) {
        awaitUntil("该战役的决策行数应达到 " + expected, () -> decisionRows(campaignId).size() >= expected);
        List<Map<String, Object>> newestFirst =
                dataList(get("/api/campaigns/" + campaignId + "/ai/decisions", shopToken));
        assertThat(newestFirst).hasSizeGreaterThanOrEqualTo(expected);
        List<Map<String, Object>> oldestFirst = new java.util.ArrayList<>(newestFirst);
        java.util.Collections.reverse(oldestFirst);
        return oldestFirst.stream().limit(expected).toList();
    }

    /** 等一段时间后断言「该战役一条新决策都没有」——用于「不该发起」的反向判据。 */
    private void awaitNothing(String campaignId, String reason) {
        sleepSilently(1500);
        assertThat(decisionRows(campaignId)).as(reason).isEmpty();
    }

    /** 等一段时间后断言决策数**停在** `expected`（用于「不会再发起第二条」的反向判据）。 */
    private void awaitStill(String campaignId, int expected, String reason) {
        sleepSilently(1500);
        assertThat(decisionRows(campaignId)).as(reason).hasSize(expected);
    }

    /** 简单轮询等待（Awaitility）；超时抛 AssertionError，消息带场景。 */
    private void awaitUntil(String what, java.util.function.BooleanSupplier condition) {
        await().atMost(WAIT).pollInterval(Duration.ofMillis(150)).untilAsserted(() ->
                assertThat(condition.getAsBoolean()).as(what).isTrue());
    }

    private void sleepSilently(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待被中断", e);
        }
    }

    /** 日志 / 决策详情里的 JSON 文本 → Map（诊断断言用）。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> parseJson(String json) {
        try {
            return objectMapper.readValue(json, Map.class);
        } catch (RuntimeException e) {
            throw new AssertionError("不是合法 JSON：" + json, e);
        }
    }

    private int code(ResponseEntity<Map> response) {
        Map<String, Object> body = response.getBody();
        assertThat(body).as("错误响应应当有统一包装").isNotNull();
        return Integer.parseInt(String.valueOf(body.get("code")));
    }
}
