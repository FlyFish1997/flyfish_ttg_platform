package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * `Accept` 头协商失败那一档的端到端测试（契约 {@code docs/接口契约.md} §20.1，批次 12 / 待办 D15）。
 *
 * **真实 HTTP**（{@link AbstractApiTest} 的随机端口 + 真安全过滤器链），不用 MockMvc：
 * 这条路径上「内容协商 → `HttpMessageConverter` → 安全出口」谁先接手只有真发请求才看得到。
 *
 * <table>
 *   <caption>判据</caption>
 *   <tr><th>用例</th><th>触发条件</th><th>期望</th></tr>
 *   <tr><td>1</td><td>匿名 `GET /api/health` + `Accept: application/xml`</td><td>`406` / `40600`（改前实测 `401` / `40100`）</td></tr>
 *   <tr><td>2</td><td>同上 + `Accept: text/html`</td><td>`406` / `40600`</td></tr>
 *   <tr><td>3</td><td>需令牌端点 + **有效令牌** + `Accept: application/xml`</td><td>`406` / `40600`</td></tr>
 *   <tr><td>否证①</td><td>`GET /api/health` + `Accept: application/json`</td><td>`200` / `code 0`</td></tr>
 *   <tr><td>否证②</td><td>业务异常端点 + `Accept: application/json`</td><td>仍是自己的码 `40411`</td></tr>
 *   <tr><td>否证③</td><td>`Content-Type: text/plain` + `Accept: application/json`</td><td>仍是 `415` / `41500`（§19 的档不许被顶掉）</td></tr>
 *   <tr><td>否证④</td><td>需令牌端点 + **无效令牌** + `Accept: application/xml`</td><td>仍是 `401` / `40100`（§20.4：这一档不改安全口径）</td></tr>
 *   <tr><td>D18 ①</td><td>业务错误端点 + 有效令牌 + `Accept: application/xml`</td><td>状态码与错误码不变，**body 不得为空**（改前实测 `500` + 零字节）</td></tr>
 *   <tr><td>D18 ②</td><td>`Content-Type: text/plain` + `Accept: application/xml`</td><td>仍是 `415` / `41500`，body 不得为空</td></tr>
 *   <tr><td>D18 ③</td><td>未知路由 + `Accept: application/xml`</td><td>仍是 `404` / `40400`，body 不得为空</td></tr>
 * </table>
 *
 * **为什么不让 {@code RestClient} 做内容协商**：它按响应头里的媒体类型挑转换器，`406` 那一档恰好
 * 会把这个机制自己顶住。这里改用 {@code exchange(...)} 拿原始 body，自己解析 JSON —— 这正是
 * 本批要钉的那个行为：**无论客户端接受什么，本项目都回统一包装的 JSON**（§20.1 响应形状）。
 */
class AcceptHeaderNotAcceptableFlowTest extends AbstractApiTest {

    // ==================== §20.1 触发条件 ====================

    /** `Accept: application/xml`：改前实测全站答 `401` / `40100`（连 permitAll 的健康检查也一样）。 */
    @Test
    void xmlAcceptGets406WithOwnCode() {
        ResponseEntity<String> resp = rawGet("/api/health", MediaType.APPLICATION_XML_VALUE, null);

        assertNotAcceptable(resp);
    }

    /** `Accept: text/html`：同一条路径的第二种取值（浏览器地址栏之外的常见取值）。 */
    @Test
    void htmlAcceptGets406WithOwnCode() {
        ResponseEntity<String> resp = rawGet("/api/health", MediaType.TEXT_HTML_VALUE, null);

        assertNotAcceptable(resp);
    }

    /**
     * 需令牌端点 + **有效令牌** + `Accept: application/xml` → `406/40600`。
     *
     * 这一条走的是**进了 Controller** 的同一段协商逻辑，用于证明这一档不只是 `permitAll` 端点的行为。
     */
    @Test
    void needsTokenEndpointWithValidTokenAlsoGets406() {
        String token = createShopAndLogin("b12acc_" + suffix);

        ResponseEntity<String> resp = rawGet("/api/users/me", MediaType.APPLICATION_XML_VALUE, token);

        assertNotAcceptable(resp);
    }

    /**
     * **边界（否证④）**：需令牌端点 + **无效令牌** + `Accept: application/xml` → **仍是 `401/40100`**。
     *
     * 这条不是为了证明 406，而是为了**钉住这一档的作用范围**：无效令牌在安全过滤器链上就被拒了，
     * 请求根本没进 MVC，协商逻辑无从谈起。契约 §20.4 明写「服务端带非法 `Authorization` 就回 401
     * 这条是既有安全口径，本批不改」——这里把它变成可执行的否证判据。
     */
    @Test
    void badTokenIsStill401EvenWithXmlAccept() {
        ResponseEntity<String> resp = rawGet("/api/users/me", MediaType.APPLICATION_XML_VALUE, "garbage.token.value");

        assertThat(resp.getStatusCode())
                .as("无效令牌在进入 MVC 之前就被拒：body %s", resp.getBody())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(codeOf(resp)).as("body %s", resp.getBody()).isEqualTo(ErrorCode.UNAUTHORIZED.code());
    }

    // ==================== §20.1.1 错误路径（批次 12 验证者发现的 D18） ====================

    /**
     * **业务错误 + `Accept: application/xml` → 自己的状态码与错误码，且**必须**留下包装**。
     *
     * 改前（本批第一版修复后也一样）实测：`500` + **零字节 body**、无 `Content-Type`。
     * 原因是这一档 `ResponseEntity` 没有写死 `Content-Type`，写响应时又撞一次协商失败。
     */
    @Test
    void bizErrorKeepsItsCodeWithEnvelopeUnderXmlAccept() {
        String token = createShopAndLogin("b12d18_" + suffix);

        ResponseEntity<String> resp = rawGet("/api/campaigns/no_such_campaign_" + suffix + "/characters",
                MediaType.APPLICATION_XML_VALUE, token);

        assertThat(resp.getStatusCode())
                .as("业务错误的状态码优先于 406：body %s", resp.getBody())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(codeOf(resp)).as("body %s", resp.getBody()).isEqualTo(ErrorCode.CAMPAIGN_NOT_FOUND.code());
        assertThat(resp.getBody()).as("错误体不得为空").contains("\"message\"", "\"data\"");
    }

    /** 参数错误（415 那一档）+ 非 JSON `Accept`：状态码与码都保留，body 不得为空。 */
    @Test
    void unsupportedContentTypeKeepsEnvelopeUnderXmlAccept() {
        ResponseEntity<String> resp = rawPost("/api/auth/login", "{\"loginName\":\"x\"}",
                MediaType.TEXT_PLAIN_VALUE, MediaType.APPLICATION_XML_VALUE, null);

        assertThat(resp.getStatusCode()).as("body %s", resp.getBody()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        assertThat(codeOf(resp)).as("body %s", resp.getBody()).isEqualTo(ErrorCode.UNSUPPORTED_MEDIA_TYPE.code());
        assertThat(resp.getBody()).as("错误体不得为空").contains("\"message\"");
    }

    /**
     * 未知路由 + 非 JSON `Accept`：`404` / `40400` 且 body 不得为空。
     *
     * **必须带有效令牌**：`anyRequest().authenticated()`，匿名打未知路由会在安全过滤器链上先得
     * `401/40100`（那是 §20.4 的既有口径，不是路由 404）。要验的是路由解析后的那一档。
     */
    @Test
    void unknownRouteKeepsEnvelopeUnderXmlAccept() {
        String token = createShopAndLogin("b12404_" + suffix);

        ResponseEntity<String> resp = rawGet("/api/no_such_route_" + suffix, MediaType.APPLICATION_XML_VALUE, token);

        assertThat(resp.getStatusCode()).as("body %s", resp.getBody()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(codeOf(resp)).as("body %s", resp.getBody()).isEqualTo(ErrorCode.NOT_FOUND.code());
        assertThat(resp.getBody()).as("错误体不得为空").contains("\"message\"");
    }

    // ==================== §20.1 否证判据 ====================

    /** 否证①：`Accept: application/json` 照常 `200` —— 新档不得误伤正常请求。 */
    @Test
    void jsonAcceptStillGets200() {
        ResponseEntity<String> resp = rawGet("/api/health", MediaType.APPLICATION_JSON_VALUE, null);

        assertThat(resp.getStatusCode()).as("body %s", resp.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(codeOf(resp)).as("body %s", resp.getBody()).isEqualTo(0);
    }

    /** 否证②：真业务异常仍按自己的码返回 —— 新档不得把它吞成 `406`。 */
    @Test
    void jsonAcceptBizExceptionKeepsItsOwnCode() {
        String token = createShopAndLogin("b12acc_" + suffix);

        ResponseEntity<String> resp = rawPost("/api/campaigns/no_such_campaign_" + suffix + "/characters",
                "{\"characterId\":\"any\"}", MediaType.APPLICATION_JSON_VALUE, MediaType.APPLICATION_JSON_VALUE, token);

        assertThat(resp.getStatusCode()).as("body %s", resp.getBody()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(codeOf(resp)).as("body %s", resp.getBody()).isEqualTo(ErrorCode.CAMPAIGN_NOT_FOUND.code());
    }

    /** 否证③：`Content-Type` 不受支持仍是 `415` / `41500` —— §19 那两档不许被顶掉。 */
    @Test
    void unsupportedContentTypeStillGets415() {
        ResponseEntity<String> resp = rawPost("/api/auth/login", "{\"loginName\":\"x\"}",
                MediaType.TEXT_PLAIN_VALUE, MediaType.APPLICATION_JSON_VALUE, null);

        assertThat(resp.getStatusCode()).as("body %s", resp.getBody()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        assertThat(codeOf(resp)).as("body %s", resp.getBody()).isEqualTo(ErrorCode.UNSUPPORTED_MEDIA_TYPE.code());
    }

    // ==================== 共同判据与辅助 ====================

    /**
     * `406` + `40600`，且**不是** `401` / `40100`，形状仍是统一包装的 JSON。
     *
     * 「不是 401」必须显式断言：改前这条路径的实测值就是 401，只断言 406 的话，
     * 将来有人把这一档删掉、值退回 401，失败信息看不出发生了什么。
     */
    private void assertNotAcceptable(ResponseEntity<String> resp) {
        int code = codeOf(resp);
        assertThat(resp.getStatusCode())
                .as("Accept 协商失败应为 406（改前实测 401），不是 401/40100：实际 HTTP %s / body %s",
                        resp.getStatusCode(), resp.getBody())
                .isEqualTo(HttpStatus.NOT_ACCEPTABLE);
        assertThat(code)
                .as("应是自己的码 40600，不是安全出口的 40100：body %s", resp.getBody())
                .isEqualTo(ErrorCode.NOT_ACCEPTABLE.code())
                .isNotEqualTo(ErrorCode.UNAUTHORIZED.code());
        assertThat(ErrorCode.NOT_ACCEPTABLE.code()).as("契约 §8 钉的码").isEqualTo(40600);
        assertThat(resp.getHeaders().getFirst(HttpHeaders.CONTENT_TYPE))
                .as("统一包装必须是 JSON：body %s", resp.getBody())
                .contains("application/json");
    }

    private int codeOf(ResponseEntity<String> resp) {
        if (resp.getBody() == null || resp.getBody().isBlank()) {
            return Integer.MIN_VALUE;
        }
        String body = resp.getBody();
        int at = body.indexOf("\"code\"");
        assertThat(at).as("响应体应是统一包装的 JSON：%s", body).isGreaterThanOrEqualTo(0);
        int colon = body.indexOf(':', at);
        int end = colon + 1;
        while (end < body.length() && (Character.isDigit(body.charAt(end)) || body.charAt(end) == '-')) {
            end++;
        }
        return Integer.parseInt(body.substring(colon + 1, end).trim());
    }

    /**
     * 发一个**自己定 `Accept`** 的 GET，并拿原始 body。
     *
     * `accept(...)` 用字符串重载：`StringHttpMessageConverter` 在 `application/json` 缺席时
     * 仍能读回 body（这正是「服务端回了客户端不接受的表示」时要看的东西）。
     */
    private ResponseEntity<String> rawGet(String path, String accept, String token) {
        RestClient.RequestHeadersSpec<?> spec = client.method(HttpMethod.GET).uri(path)
                .accept(MediaType.parseMediaType(accept));
        if (token != null && !token.isBlank()) {
            spec = spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return spec.exchange((request, response) -> ResponseEntity
                .status(response.getStatusCode())
                .headers(response.getHeaders())
                .body(new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8)));
    }

    private ResponseEntity<String> rawPost(String path, String rawBody, String contentType, String accept, String token) {
        RestClient.RequestBodySpec spec = client.method(HttpMethod.POST).uri(path)
                .contentType(MediaType.parseMediaType(contentType))
                .accept(MediaType.parseMediaType(accept));
        if (token != null && !token.isBlank()) {
            spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return spec.body(rawBody.getBytes(StandardCharsets.UTF_8))
                .exchange((request, response) -> ResponseEntity
                        .status(response.getStatusCode())
                        .headers(response.getHeaders())
                        .body(new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8)));
    }
}
