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
 * 异常出口的端到端测试（契约 {@code docs/接口契约.md} §19，批次 10.1）。
 *
 * **真实 HTTP**（{@link AbstractApiTest} 的随机端口 + 真安全过滤器链），不用 MockMvc：
 * 本批验的恰好是「请求体在**进入 Controller 之前**就坏了」这条路径——内容协商、`HttpMessageConverter`
 * 与 `@RestControllerAdvice` 三者谁先接手，只有把请求真的发出去才看得到。
 *
 * 覆盖 §19.1 的三条触发条件与 §19.3 的三条**否证判据**：
 *
 * | 用例 | 触发条件 | 期望 |
 * |---|---|---|
 * | 1 | `@RequestBody` 收到畸形 JSON（`{not json`） | `400` / `40000` |
 * | 2 | `@RequestBody` 缺 body（`Content-Type: application/json`，零字节） | `400` / `40000` |
 * | 3 | `Content-Type: text/plain`（改前实测也是 `50000`） | `415` / `41500`（§19.1 条件式的"是"分支） |
 * | 否证① | `@Valid` 失败（合法 JSON 缺必填字段） | `400` / `40000` 且 message 带字段名 |
 * | 否证② | 真业务异常（不存在的战役放卡） | 自己的码 `40411`，**不是** `40000` |
 * | 否证③ | 正常登录 | `200` |
 *
 * 用 `POST /api/auth/login` 做前三条的载体是有意的：它在 {@code SecurityConfig} 的 `permitAll`
 * 三条里，不必先拿令牌——否则"畸形 body 换 401"会盖住要看的那个出口。
 */
class GlobalExceptionHandlerFlowTest extends AbstractApiTest {

    // ==================== 19.1 三条触发条件 ====================

    /** 畸形 JSON：`{not json` 是**调用方**写坏了请求，不是服务器坏了 → `400` / `40000`。 */
    @Test
    void malformedJsonBodyGets400Not500() {
        ResponseEntity<Map> resp = postRaw("/api/auth/login", "{not json", MediaType.APPLICATION_JSON, null);

        assertReadableBodyIsCallerFault(resp);
    }

    /** 缺 body：同样是调用方的问题（`@RequestBody` 默认必填，不写 `required = false`）。 */
    @Test
    void missingBodyGets400Not500() {
        ResponseEntity<Map> resp = postRaw("/api/auth/login", "", MediaType.APPLICATION_JSON, null);

        assertReadableBodyIsCallerFault(resp);
    }

    /**
     * `Content-Type: text/plain`：§19.1 把这一行的期望写成**条件式**（实测后再定）。
     *
     * 改前实测结果是 **`500` / `50000`**（见 `.probe/b101-impl-red.log`），所以按契约该"补一档 →
     * `415` / `41500`"，于是这里的期望值就是契约值本身。还额外钉住"不是 `50000`"：
     * 即使将来 Spring 换了默认行为，也不许它退回"服务器内部错误"。
     */
    @Test
    void nonJsonContentTypeGets415WithOwnCode() {
        ResponseEntity<Map> resp = postRaw("/api/auth/login", "{\"loginName\":\"x\"}", MediaType.TEXT_PLAIN, null);

        assertThat(resp.getStatusCode())
                .as("改前实测 500/50000 → 契约 §19.1 条件式要求补 415：实际 %s / body %s",
                        resp.getStatusCode(), resp.getBody())
                .isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        assertThat(resp.getBody().get("code"))
                .as("不许掉进兜底的 50000：body %s", resp.getBody())
                .isEqualTo(ErrorCode.UNSUPPORTED_MEDIA_TYPE.code());
        assertThat(ErrorCode.UNSUPPORTED_MEDIA_TYPE.code()).isEqualTo(41500);
    }

    // ==================== 19.3 否证判据 ====================

    /** 否证①：合法 JSON 但缺必填字段——新档**不得**把它吞成别的形状，仍要 `400` / `40000` 且带字段名。 */
    @Test
    void validationFailureStillGets400WithFieldName() {
        // loginName 给非空、password 给空串：**只留一个**不过关的字段。
        // 不这么写就会踩到 fieldErrors 的顺序：两个字段都缺时 Bean Validation 先报哪个，
        // 取决于校验器的实现顺序，拿它当判据会写出一个时绿时红的测试。
        ResponseEntity<Map> resp = postRaw("/api/auth/login", "{\"loginName\":\"someone\",\"password\":\"\"}",
                MediaType.APPLICATION_JSON, null);

        assertThat(resp.getStatusCode()).as("body %s", resp.getBody()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
        assertThat(resp.getBody().get("message").toString())
                .as("§19.3 否证①要求 message 里带字段名：body %s", resp.getBody())
                .contains("password");
    }

    /**
     * 否证②：真业务异常仍走自己的码。
     *
     * 打一个**存在的路由 + 不存在的战役**：服务层必须抛 `BizException(40411)`，而不是被新档
     * 当成"请求体读不出来"吞成 `40000`。这条同时压住「新档别接太宽」这个风险。
     */
    @Test
    void realBizExceptionKeepsItsOwnCode() {
        String token = createShopAndLogin("b101biz_" + suffix);

        ResponseEntity<Map> resp = post("/api/campaigns/no_such_campaign_" + suffix + "/characters",
                Map.of("characterId", "any"), token);

        assertThat(resp.getStatusCode()).as("body %s", resp.getBody()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code"))
                .as("业务异常不得被异常出口吞成 40000：body %s", resp.getBody())
                .isEqualTo(ErrorCode.CAMPAIGN_NOT_FOUND.code());
        assertThat(ErrorCode.CAMPAIGN_NOT_FOUND.code()).as("§19.3 举的例子就是 40411").isEqualTo(40411);
    }

    /** 否证③：正常请求仍是 `200`（新的异常档不能在正常路径上误触发）。 */
    @Test
    void normalRequestStillGets200() {
        String loginName = "b101ok_" + suffix;
        userService.createUser(loginName, DEFAULT_PASSWORD, loginName,
                com.flyfish.prd.security.Roles.SHOP);

        ResponseEntity<Map> resp = post("/api/auth/login",
                Map.of("loginName", loginName, "password", DEFAULT_PASSWORD), null);

        assertThat(resp.getStatusCode()).as("body %s", resp.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody().get("code")).isEqualTo(0);
    }

    // ==================== 辅助 ====================

    /**
     * 发一个**字节级可控**的 body。
     *
     * 为什么不复用 {@code AbstractApiTest.post}：那条路把 body 当 `Map` 序列化，发不出
     * "写坏了的 JSON"；而且它把 `Content-Type` 固定成 JSON，压不出 `text/plain` 这一条。
     * 这里显式用 {@code byte[]}，`RestClient` 会原样写出、不经过任何转换。
     */
    private ResponseEntity<Map> postRaw(String path, String rawBody, MediaType contentType, String token) {
        RestClient.RequestBodySpec spec = client.method(HttpMethod.POST).uri(path)
                .contentType(contentType)
                .accept(MediaType.APPLICATION_JSON);
        if (token != null && !token.isBlank()) {
            spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return spec.body(rawBody.getBytes(StandardCharsets.UTF_8))
                .retrieve()
                .onStatus(status -> true, (request, response) -> {
                    // 与基座同口径：4xx/5xx 也要原样拿回来做断言
                })
                .toEntity(Map.class);
    }

    /** §19.1 前两行的共同判据：`400` / `40000`，且**不是**兜底的 `500` / `50000`。 */
    private void assertReadableBodyIsCallerFault(ResponseEntity<Map> resp) {
        Object code = resp.getBody() == null ? null : resp.getBody().get("code");
        assertThat(resp.getStatusCode())
                .as("请求体不可读是调用方的问题，应该是 400：实际 HTTP %s / body %s",
                        resp.getStatusCode(), resp.getBody())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(code)
                .as("不许掉进兜底的 50000：实际 HTTP %s / body %s", resp.getStatusCode(), resp.getBody())
                .isEqualTo(ErrorCode.PARAM_INVALID.code());
    }
}
