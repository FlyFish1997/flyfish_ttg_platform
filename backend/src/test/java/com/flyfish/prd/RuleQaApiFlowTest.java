package com.flyfish.prd;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 规则书语义问答端点的集成流程测试（真实 HTTP + 独立 H2 文件库 + 本机 JDK HttpServer 模拟 AI 中心）。
 *
 * <p>本类使用独立数据库 {@code target/it-db/rule-qa} 与较短的 {@code app.ai-rule-qa.timeout-ms=450}，
 * 不污染其它测试的上下文与平台级 AI 中心配置；每次测试自行把平台配置指向当次桩或清空。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:file:./target/it-db/rule-qa;AUTO_SERVER=TRUE",
        "app.ai-rule-qa.timeout-ms=450"
})
@SuppressWarnings({"unchecked", "rawtypes"})
class RuleQaApiFlowTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TOKEN = "aic_rule_qa_flow_secret_token_5566";
    private static final String QUESTION = "角色死亡后，他身上的装备会去哪里？";
    private static final String ANSWER = "角色死亡后，其身上的物品仍留在原处，由主持人按规则处理。";
    private static final String MSG_NOT_CONFIGURED = "AI 中心规则问答模型尚未配置，已切换为关键词检索。";
    private static final String MSG_TIMEOUT = "AI 问答超时，已切换为关键词检索。";
    private static final String MSG_MODEL_ERROR = "AI 问答暂不可用，已切换为关键词检索。";
    private static final String DEFAULT_PASSWORD = "secret123";

    @LocalServerPort
    private int port;

    @Autowired
    private UserService userService;

    private RestClient client;

    private final String suffix = UUID.randomUUID().toString().substring(0, 8);

    @BeforeEach
    void setUpApiClient() {
        client = RestClient.builder().baseUrl("http://localhost:" + port).build();
    }

    @Test
    void answeredPathSendsProtocolRequestMapsCitationsAndKeepsAuthorizationOutOfLogs() throws Exception {
        String admin = adminToken();
        String shop = createUserAndLogin("qa-shop-" + suffix, Roles.SHOP);
        Map<String, Object> toc = data(get("/api/rule-book/toc", shop));
        Map<String, String> volumeByChapter = volumeIdByChapter(toc);
        String edition = String.valueOf(toc.get("edition"));

        try (Stub stub = new Stub()) {
            stub.responder = request -> {
                List<Map<String, Object>> chunks = castList(request.get("chunks"));
                String chapterId = String.valueOf(chunks.get(0).get("ruleChapterId"));
                return okResponse(request, true, ANSWER, List.of(chapterId), List.of());
            };
            configurePlatform(admin, stub.baseUrl(), TOKEN);

            Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
            ListAppender<ILoggingEvent> appender = new ListAppender<>();
            appender.start();
            rootLogger.addAppender(appender);
            ResponseEntity<Map> response;
            try {
                response = qa(shop, "  " + QUESTION + "  ");
            } finally {
                rootLogger.detachAppender(appender);
                appender.stop();
            }
            assertThat(appender.list)
                    .allSatisfy(event -> assertThat(event.getFormattedMessage())
                            .doesNotContain(TOKEN, QUESTION, "Authorization"));

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            Map<String, Object> body = data(response);
            assertThat(body.get("question")).isEqualTo(QUESTION);
            assertThat(body.get("mode")).isEqualTo("ANSWERED");
            assertThat(body.get("answer")).isEqualTo(ANSWER);
            assertThat(body.get("candidateChapters")).isEqualTo(List.of());
            assertThat(body.get("degradeReason")).isNull();
            assertThat(body.get("degradeMessage")).isNull();
            assertThat(body.get("search")).isNull();

            assertThat(stub.hits()).isEqualTo(1);
            assertThat(stub.methods.get(0)).isEqualTo("POST");
            assertThat(stub.paths.get(0)).isEqualTo("/v2/rule-qa");
            assertThat(stub.authHeaders.get(0)).isEqualTo("Bearer " + TOKEN);
            assertThat(stub.contentTypes.get(0)).startsWith("application/json");
            Map<String, Object> sent = stub.requests.get(0);
            assertThat(sent.keySet()).containsExactly("protocolVersion", "requestId", "question", "book", "chunks");
            assertThat(sent.get("protocolVersion")).isEqualTo("1.0");
            String requestId = String.valueOf(sent.get("requestId"));
            assertThat(requestId).matches("[0-9a-f]{32}");
            assertThat(sent.get("question")).isEqualTo(QUESTION);
            Map<String, Object> book = castMap(sent.get("book"));
            assertThat(book.keySet()).containsExactly("ruleBookId", "bookName", "edition");
            assertThat(book).containsEntry("ruleBookId", "RB-0001")
                    .containsEntry("bookName", "业务规则书")
                    .containsEntry("edition", edition);

            List<Map<String, Object>> chunks = castList(sent.get("chunks"));
            assertThat(chunks).isNotEmpty().hasSizeLessThanOrEqualTo(8);
            Set<String> chunkIds = new LinkedHashSet<>();
            Map<String, Integer> perChapter = new HashMap<>();
            int totalTextLength = 0;
            for (Map<String, Object> chunk : chunks) {
                assertThat(chunk.keySet()).containsExactly(
                        "chunkId", "ruleChapterId", "chapterNo", "chapterTitle", "volumeNo", "volumeTitle", "text");
                String chunkId = String.valueOf(chunk.get("chunkId"));
                assertThat(chunkId).isNotBlank();
                assertThat(chunkId.length()).isBetween(1, 80);
                assertThat(chunkIds.add(chunkId)).as("chunkId 请求内唯一").isTrue();
                for (String field : List.of("ruleChapterId", "chapterNo", "chapterTitle", "volumeNo", "volumeTitle")) {
                    assertThat(String.valueOf(chunk.get(field))).as("chunk.%s 非空", field).isNotBlank();
                }
                String text = String.valueOf(chunk.get("text"));
                assertThat(text).isNotBlank();
                assertThat(text.length()).isLessThanOrEqualTo(480);
                totalTextLength += text.length();
                perChapter.merge(String.valueOf(chunk.get("ruleChapterId")), 1, Integer::sum);
            }
            assertThat(totalTextLength).isLessThanOrEqualTo(12000);
            assertThat(perChapter.values()).allSatisfy(count -> assertThat(count).isLessThanOrEqualTo(2));

            List<Map<String, Object>> citations = castList(body.get("citations"));
            assertThat(citations).hasSize(1);
            Map<String, Object> citation = citations.get(0);
            Map<String, Object> firstChunk = chunks.get(0);
            assertThat(citation.keySet()).containsExactly(
                    "ruleChapterId", "chapterNo", "title", "volumeId", "volumeNo", "volumeTitle", "excerpt");
            assertThat(citation.get("ruleChapterId")).isEqualTo(firstChunk.get("ruleChapterId"));
            assertThat(citation.get("chapterNo")).isEqualTo(firstChunk.get("chapterNo"));
            assertThat(citation.get("title")).isEqualTo(firstChunk.get("chapterTitle"));
            assertThat(citation.get("volumeId")).isEqualTo(volumeByChapter.get(String.valueOf(firstChunk.get("ruleChapterId"))));
            assertThat(citation.get("volumeNo")).isEqualTo(firstChunk.get("volumeNo"));
            assertThat(citation.get("volumeTitle")).isEqualTo(firstChunk.get("volumeTitle"));
            assertThat(citation.get("excerpt")).isEqualTo(firstChunk.get("text"));
            assertThat(String.valueOf(citation.get("excerpt"))).isNotBlank();

            // 第二次请求（管理员调用）：每次 HTTP 请求都生成新的 requestId。
            ResponseEntity<Map> second = qa(admin, QUESTION);
            assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(data(second).get("mode")).isEqualTo("ANSWERED");
            assertThat(stub.hits()).isEqualTo(2);
            String secondRequestId = String.valueOf(stub.requests.get(1).get("requestId"));
            assertThat(secondRequestId).matches("[0-9a-f]{32}");
            assertThat(secondRequestId).isNotEqualTo(requestId);
        }
    }

    @Test
    void invalidModelOutputDegradesToModelErrorWithFallbackKeywordSearch() throws Exception {
        String admin = adminToken();
        String shop = createUserAndLogin("qa-shop-" + suffix, Roles.SHOP);
        try (Stub stub = new Stub()) {
            configurePlatform(admin, stub.baseUrl(), TOKEN);
            List<StubResponder> responders = List.of(
                    request -> okResponse(request, true, "答案", List.of(), List.of()),
                    request -> okResponse(request, true, "答案", List.of("RB-NO-SUCH"), List.of()),
                    request -> okResponse(request, true, "   ", List.of(firstChapterId(request)), List.of()),
                    request -> okResponse(request, false, "模型解释不应出现", List.of(), List.of("RB-NO-SUCH")));
            for (StubResponder responder : responders) {
                stub.responder = responder;
                ResponseEntity<Map> response = qa(shop, QUESTION);
                assertDegraded(response, shop, "MODEL_ERROR", MSG_MODEL_ERROR);
            }
        }
    }

    @Test
    void noEvidenceIgnoresModelAnswerAndMapsCandidatesOnlyFromLocalHits() throws Exception {
        String admin = adminToken();
        String shop = createUserAndLogin("qa-shop-" + suffix, Roles.SHOP);
        try (Stub stub = new Stub()) {
            configurePlatform(admin, stub.baseUrl(), TOKEN);

            // 1) 模型给出候选章节：只映射该章节，忽略模型 answer，citations 固定为空。
            stub.responder = request -> {
                List<String> uniqueIds = uniqueChapterIds(castList(request.get("chunks")));
                return okResponse(request, false, "模型解释不应出现", List.of("RB-NO-SUCH"),
                        List.of(uniqueIds.get(uniqueIds.size() - 1)));
            };
            ResponseEntity<Map> first = qa(shop, QUESTION);
            assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);
            Map<String, Object> firstData = data(first);
            assertThat(firstData.get("mode")).isEqualTo("NO_EVIDENCE");
            assertThat(firstData.get("answer")).isEqualTo("");
            assertThat(firstData.get("citations")).isEqualTo(List.of());
            assertThat(firstData.get("degradeReason")).isNull();
            assertThat(firstData.get("degradeMessage")).isNull();
            assertThat(firstData.get("search")).isNull();
            List<Map<String, Object>> firstChunks = castList(stub.requests.get(0).get("chunks"));
            List<String> uniqueIds = uniqueChapterIds(firstChunks);
            String expectedId = uniqueIds.get(uniqueIds.size() - 1);
            List<Map<String, Object>> candidates = castList(firstData.get("candidateChapters"));
            assertThat(candidates).hasSize(1);
            Map<String, Object> candidate = candidates.get(0);
            Map<String, Object> sourceChunk = firstChunks.stream()
                    .filter(c -> expectedId.equals(c.get("ruleChapterId"))).findFirst().orElseThrow();
            assertThat(candidate.get("ruleChapterId")).isEqualTo(expectedId);
            assertThat(candidate.get("chapterNo")).isEqualTo(sourceChunk.get("chapterNo"));
            assertThat(candidate.get("title")).isEqualTo(sourceChunk.get("chapterTitle"));
            assertThat(String.valueOf(candidate.get("volumeId"))).isNotBlank();
            assertThat(candidate.get("volumeNo")).isEqualTo(sourceChunk.get("volumeNo"));
            assertThat(candidate.get("volumeTitle")).isEqualTo(sourceChunk.get("volumeTitle"));
            assertThat(candidate.get("excerpt")).isEqualTo(sourceChunk.get("text"));
            assertThat(String.valueOf(candidate.get("excerpt"))).isNotBlank();

            // 2) 模型候选为空：按本地命中章节补全，顺序为章节最佳检索得分降序。
            stub.responder = request -> okResponse(request, false, "模型解释不应出现", List.of(), List.of());
            ResponseEntity<Map> second = qa(shop, QUESTION);
            Map<String, Object> secondData = data(second);
            assertThat(secondData.get("mode")).isEqualTo("NO_EVIDENCE");
            assertThat(secondData.get("answer")).isEqualTo("");
            assertThat(secondData.get("citations")).isEqualTo(List.of());
            Map<String, Object> secondRequest = stub.requests.get(stub.requests.size() - 1);
            List<String> localOrder = uniqueChapterIds(castList(secondRequest.get("chunks")));
            List<Map<String, Object>> secondCandidates = castList(secondData.get("candidateChapters"));
            assertThat(secondCandidates).extracting(c -> c.get("ruleChapterId")).containsExactlyElementsOf(localOrder);
            for (Map<String, Object> item : secondCandidates) {
                assertThat(item.keySet()).containsExactly(
                        "ruleChapterId", "chapterNo", "title", "volumeId", "volumeNo", "volumeTitle", "excerpt");
                assertThat(item.get("ruleChapterId")).isIn(localOrder);
                assertThat(String.valueOf(item.get("chapterNo"))).isNotBlank();
                assertThat(String.valueOf(item.get("title"))).isNotBlank();
                assertThat(String.valueOf(item.get("volumeId"))).isNotBlank();
                assertThat(String.valueOf(item.get("volumeNo"))).isNotBlank();
                assertThat(String.valueOf(item.get("volumeTitle"))).isNotBlank();
                assertThat(String.valueOf(item.get("excerpt"))).isNotBlank();
            }
        }
    }

    @Test
    void noLocalCandidatesReturnsNoEvidenceWithoutRemoteCall() throws Exception {
        String admin = adminToken();
        String shop = createUserAndLogin("qa-shop-" + suffix, Roles.SHOP);
        try (Stub stub = new Stub()) {
            configurePlatform(admin, stub.baseUrl(), TOKEN);
            ResponseEntity<Map> response = qa(shop, "zzzzqqqq xxyy");
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            Map<String, Object> data = data(response);
            assertThat(data.get("question")).isEqualTo("zzzzqqqq xxyy");
            assertThat(data.get("mode")).isEqualTo("NO_EVIDENCE");
            assertThat(data.get("answer")).isEqualTo("");
            assertThat(data.get("citations")).isEqualTo(List.of());
            assertThat(data.get("candidateChapters")).isEqualTo(List.of());
            assertThat(data.get("degradeReason")).isNull();
            assertThat(data.get("degradeMessage")).isNull();
            assertThat(data.get("search")).isNull();
            assertThat(stub.hits()).isZero();
        }
    }

    @Test
    void notConfiguredPlatformDegradesWithoutRemoteCall() throws Exception {
        String admin = adminToken();
        String shop = createUserAndLogin("qa-shop-" + suffix, Roles.SHOP);
        try (Stub stub = new Stub()) {
            clearPlatform(admin);
            ResponseEntity<Map> response = qa(shop, QUESTION);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertDegraded(response, shop, "NOT_CONFIGURED", MSG_NOT_CONFIGURED);
            assertThat(stub.hits()).isZero();
        }
    }

    @Test
    void remoteFailuresDegradeWithExpectedReasonsMessagesAndSearchShape() throws Exception {
        String admin = adminToken();
        String shop = createUserAndLogin("qa-shop-" + suffix, Roles.SHOP);
        try (Stub stub = new Stub()) {
            configurePlatform(admin, stub.baseUrl(), TOKEN);
            record FailureCase(StubResponse response, String reason, String message) {
            }
            List<FailureCase> cases = List.of(
                    new FailureCase(errorResponse(503, 50300, "规则问答默认模型未配置"),
                            "NOT_CONFIGURED", MSG_NOT_CONFIGURED),
                    new FailureCase(errorResponse(504, 50400, "规则问答超时"), "TIMEOUT", MSG_TIMEOUT),
                    new FailureCase(errorResponse(502, 50200, "模型调用失败"), "MODEL_ERROR", MSG_MODEL_ERROR),
                    new FailureCase(new StubResponse(200, "不是 JSON", 0), "MODEL_ERROR", MSG_MODEL_ERROR),
                    new FailureCase(new StubResponse(200,
                            "{\"code\":0,\"message\":\"OK\",\"data\":{\"protocolVersion\":\"1.0\"}}", 0),
                            "MODEL_ERROR", MSG_MODEL_ERROR),
                    new FailureCase(errorResponse(401, 40100, "令牌无效"), "MODEL_ERROR", MSG_MODEL_ERROR),
                    new FailureCase(errorResponse(500, 50000, "内部错误"), "MODEL_ERROR", MSG_MODEL_ERROR));
            for (FailureCase testCase : cases) {
                stub.responder = request -> testCase.response();
                ResponseEntity<Map> response = qa(shop, QUESTION);
                assertThat(response.getStatusCode()).as("语义问答不得向前端抛 5xx").isEqualTo(HttpStatus.OK);
                assertDegraded(response, shop, testCase.reason(), testCase.message());
            }
        }
    }

    @Test
    void slowRemoteResponseYieldsRealReadTimeoutAndTimeoutDegrade() throws Exception {
        String admin = adminToken();
        String shop = createUserAndLogin("qa-shop-" + suffix, Roles.SHOP);
        try (Stub stub = new Stub()) {
            configurePlatform(admin, stub.baseUrl(), TOKEN);
            stub.responder = request -> new StubResponse(200,
                    "{\"code\":0,\"message\":\"OK\",\"data\":{}}", 2500L);
            long started = System.nanoTime();
            ResponseEntity<Map> response = qa(shop, QUESTION);
            long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertDegraded(response, shop, "TIMEOUT", MSG_TIMEOUT);
            assertThat(elapsedMs).as("应在短超时后返回，而不是等远端慢响应结束").isLessThan(2000L);
        }
    }

    @Test
    void questionValidationAndPermissionsFollowContract() throws Exception {
        String shop = createUserAndLogin("qa-shop-" + suffix, Roles.SHOP);
        String player = createUserAndLogin("qa-player-" + suffix, Roles.PLAYER);

        ResponseEntity<Map> anonymous = qa(null, QUESTION);
        assertThat(anonymous.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(((Number) anonymous.getBody().get("code")).intValue()).isEqualTo(40100);

        ResponseEntity<Map> forbidden = qa(player, QUESTION);
        assertThat(forbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(((Number) forbidden.getBody().get("code")).intValue()).isEqualTo(40300);

        for (String invalid : List.of("", "   ", " \t\n ")) {
            ResponseEntity<Map> response = qa(shop, invalid);
            assertThat(response.getStatusCode()).as("空白问题应被拒绝").isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(((Number) response.getBody().get("code")).intValue()).isEqualTo(40000);
        }
        ResponseEntity<Map> nullQuestion = qa(shop, null);
        assertThat(nullQuestion.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(((Number) nullQuestion.getBody().get("code")).intValue()).isEqualTo(40000);

        ResponseEntity<Map> missingField = post("/api/rule-book/qa", new LinkedHashMap<>(), shop);
        assertThat(missingField.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(((Number) missingField.getBody().get("code")).intValue()).isEqualTo(40000);

        ResponseEntity<Map> tooLong = qa(shop, "问".repeat(501));
        assertThat(tooLong.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(((Number) tooLong.getBody().get("code")).intValue()).isEqualTo(40000);

        ResponseEntity<Map> paddedTooLong = qa(shop, "  " + "问".repeat(501) + "  ");
        assertThat(paddedTooLong.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(((Number) paddedTooLong.getBody().get("code")).intValue()).isEqualTo(40000);

        // 去空白后恰好 500 字：合法；纯 ASCII 长词在本地无命中，直接 NO_EVIDENCE，不触发远端。
        String boundary = "z".repeat(500);
        ResponseEntity<Map> exact = qa(shop, "  " + boundary + "  ");
        assertThat(exact.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(exact).get("question")).isEqualTo(boundary);
        assertThat(data(exact).get("mode")).isEqualTo("NO_EVIDENCE");
    }

    // ---------- 降级断言 ----------

    private void assertDegraded(ResponseEntity<Map> response, String token, String reason, String message) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> data = data(response);
        assertThat(data.get("mode")).isEqualTo("DEGRADED");
        assertThat(data.get("answer")).isEqualTo("");
        assertThat(data.get("citations")).isEqualTo(List.of());
        assertThat(data.get("candidateChapters")).isEqualTo(List.of());
        assertThat(data.get("degradeReason")).isEqualTo(reason);
        assertThat(data.get("degradeMessage")).as("固定降级文案必须逐字一致").isEqualTo(message);

        Map<String, Object> search = castMap(data.get("search"));
        assertThat(search.keySet()).containsExactlyInAnyOrder("keyword", "terms", "total", "hits");
        String keyword = String.valueOf(search.get("keyword"));
        assertThat(keyword).isNotBlank();
        assertThat(keyword.length()).isLessThanOrEqualTo(100);
        List<String> terms = strings(search.get("terms"));
        assertThat(terms).containsExactly(keyword.split("\\s+"));
        List<Map<String, Object>> hits = castList(search.get("hits"));
        int total = ((Number) search.get("total")).intValue();
        assertThat(total).isEqualTo(hits.size());
        assertThat(hits).as("自然语言问题的降级关键词检索应有实际命中").isNotEmpty();
        for (Map<String, Object> hit : hits) {
            assertThat(hit.keySet()).containsExactlyInAnyOrder(
                    "ruleChapterId", "chapterNo", "title", "volumeId", "volumeNo", "volumeTitle",
                    "matchedInTitle", "snippet");
            assertThat(String.valueOf(hit.get("ruleChapterId"))).isNotBlank();
            assertThat(String.valueOf(hit.get("chapterNo"))).isNotBlank();
            assertThat(String.valueOf(hit.get("title"))).isNotBlank();
            assertThat(String.valueOf(hit.get("volumeId"))).isNotBlank();
            assertThat(String.valueOf(hit.get("volumeNo"))).isNotBlank();
            assertThat(String.valueOf(hit.get("volumeTitle"))).isNotBlank();
            assertThat(hit.get("matchedInTitle")).isInstanceOf(Boolean.class);
            assertThat(String.valueOf(hit.get("snippet"))).isNotBlank();
        }

        ResponseEntity<Map> existing = getSearch(keyword, token);
        assertThat(existing.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(existing)).as("降级 search 必须与既有 GET /api/rule-book/search 结果形状/内容一致")
                .isEqualTo(search);
    }

    // ---------- 身份与 HTTP 辅助 ----------

    private String adminToken() {
        return createUserAndLogin("qa-admin-" + suffix, Roles.ADMIN);
    }

    private String login(String loginName, String password) {
        ResponseEntity<Map> resp = post("/api/auth/login",
                Map.of("loginName", loginName, "password", password), null);
        assertThat(resp.getStatusCode()).as("登录应当成功：%s", loginName).isEqualTo(HttpStatus.OK);
        return data(resp).get("token").toString();
    }

    private String createUserAndLogin(String loginName, String userType) {
        userService.createUser(loginName, DEFAULT_PASSWORD, loginName, userType);
        return login(loginName, DEFAULT_PASSWORD);
    }

    private ResponseEntity<Map> post(String path, Map<String, Object> body, String token) {
        return exchange(HttpMethod.POST, path, body, token);
    }

    private ResponseEntity<Map> put(String path, Map<String, Object> body, String token) {
        return exchange(HttpMethod.PUT, path, body, token);
    }

    private ResponseEntity<Map> get(String path, String token) {
        return exchange(HttpMethod.GET, path, null, token);
    }

    private ResponseEntity<Map> exchange(HttpMethod method, String path, Map<String, Object> body, String token) {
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
                    // 错误响应也交给断言
                })
                .toEntity(Map.class);
    }

    private ResponseEntity<Map> getSearch(String keyword, String token) {
        return client.get()
                .uri(uriBuilder -> uriBuilder.path("/api/rule-book/search").queryParam("q", keyword).build())
                .accept(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .retrieve()
                .onStatus(status -> true, (request, response) -> {
                })
                .toEntity(Map.class);
    }

    private ResponseEntity<Map> qa(String token, String question) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("question", question);
        return post("/api/rule-book/qa", body, token);
    }

    private void configurePlatform(String adminToken, String baseUrl, String token) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("baseUrl", baseUrl);
        body.put("aiCenterUserId", "ai-qa-user");
        body.put("authToken", token);
        ResponseEntity<Map> response = put("/api/admin/ai-center-config", body, adminToken);
        assertThat(response.getStatusCode()).as("平台配置保存应成功：%s", response.getBody()).isEqualTo(HttpStatus.OK);
    }

    private void clearPlatform(String adminToken) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("baseUrl", "");
        body.put("aiCenterUserId", "");
        body.put("authToken", "");
        ResponseEntity<Map> response = put("/api/admin/ai-center-config", body, adminToken);
        assertThat(response.getStatusCode()).as("平台配置清空应成功：%s", response.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(response).get("configured")).isEqualTo(false);
    }

    private Map<String, Object> data(ResponseEntity<Map> resp) {
        Object data = resp.getBody() == null ? null : resp.getBody().get("data");
        assertThat(data).as("响应里应当有 data：%s", resp.getBody()).isInstanceOf(Map.class);
        return castMap(data);
    }

    private static Map<String, Object> castMap(Object value) {
        return (Map<String, Object>) value;
    }

    private static List<Map<String, Object>> castList(Object value) {
        return value == null ? List.of() : (List<Map<String, Object>>) value;
    }

    private static List<String> strings(Object value) {
        return value == null ? List.of() : (List<String>) value;
    }

    private static Map<String, String> volumeIdByChapter(Map<String, Object> toc) {
        Map<String, String> map = new HashMap<>();
        for (Map<String, Object> volume : castList(toc.get("volumes"))) {
            String volumeId = String.valueOf(volume.get("ruleChapterId"));
            for (Map<String, Object> chapter : castList(volume.get("chapters"))) {
                map.put(String.valueOf(chapter.get("ruleChapterId")), volumeId);
            }
        }
        return map;
    }

    private static List<String> uniqueChapterIds(List<Map<String, Object>> chunks) {
        List<String> ids = new ArrayList<>();
        for (Map<String, Object> chunk : chunks) {
            String id = String.valueOf(chunk.get("ruleChapterId"));
            if (!ids.contains(id)) {
                ids.add(id);
            }
        }
        return ids;
    }

    private static String firstChapterId(Map<String, Object> request) {
        List<Map<String, Object>> chunks = castList(request.get("chunks"));
        return chunks.isEmpty() ? "" : String.valueOf(chunks.get(0).get("ruleChapterId"));
    }

    // ---------- 本机 aicenter 桩 ----------

    @FunctionalInterface
    private interface StubResponder {
        StubResponse respond(Map<String, Object> request);
    }

    private record StubResponse(int status, String body, long delayMs) {
    }

    private static final class Stub implements AutoCloseable {
        final HttpServer server;
        final List<Map<String, Object>> requests = new CopyOnWriteArrayList<>();
        final List<String> methods = new CopyOnWriteArrayList<>();
        final List<String> paths = new CopyOnWriteArrayList<>();
        final List<String> authHeaders = new CopyOnWriteArrayList<>();
        final List<String> contentTypes = new CopyOnWriteArrayList<>();
        volatile StubResponder responder = request -> new StubResponse(200, "{}", 0);

        Stub() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v2/rule-qa", exchange -> {
                String raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Map<String, Object> parsed;
                try {
                    parsed = MAPPER.readValue(raw, Map.class);
                } catch (RuntimeException e) {
                    parsed = new LinkedHashMap<>();
                }
                requests.add(parsed);
                methods.add(exchange.getRequestMethod());
                paths.add(exchange.getRequestURI().getPath());
                authHeaders.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
                contentTypes.add(String.valueOf(exchange.getRequestHeaders().getFirst("Content-Type")));
                StubResponse response;
                try {
                    response = responder.respond(parsed);
                } catch (RuntimeException e) {
                    response = errorResponse(500, 50000, "stub error");
                }
                if (response.delayMs() > 0) {
                    try {
                        Thread.sleep(response.delayMs());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                try {
                    byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
                    exchange.sendResponseHeaders(response.status(), bytes.length);
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(bytes);
                    }
                } catch (IOException ignored) {
                    // 客户端已超时断开
                } finally {
                    exchange.close();
                }
            });
            server.setExecutor(Executors.newCachedThreadPool(runnable -> {
                Thread thread = new Thread(runnable, "rule-qa-stub");
                thread.setDaemon(true);
                return thread;
            }));
            server.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        int hits() {
            return requests.size();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    private static StubResponse okResponse(Map<String, Object> request, boolean answerable, String answer,
                                           List<String> citations, List<String> candidateChapterIds) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("protocolVersion", "1.0");
        data.put("requestId", request == null ? "" : request.get("requestId"));
        data.put("answerable", answerable);
        data.put("answer", answer);
        data.put("citations", citations);
        data.put("candidateChapterIds", candidateChapterIds);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("code", 0);
        root.put("message", "OK");
        root.put("data", data);
        return new StubResponse(200, writeJson(root), 0);
    }

    private static StubResponse errorResponse(int httpStatus, int code, String message) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("code", code);
        root.put("message", message);
        root.put("data", null);
        return new StubResponse(httpStatus, writeJson(root), 0);
    }

    private static String writeJson(Map<String, Object> root) {
        try {
            return MAPPER.writeValueAsString(root);
        } catch (RuntimeException e) {
            throw new IllegalStateException(e);
        }
    }
}
