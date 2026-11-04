package com.flyfish.prd.common;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 全局异常出口。
 *
 * 四条纪律：
 * 1. **业务异常不吞**：原样带出 ErrorCode，前端与测试按 code 断言；
 * 2. **框架异常要翻译**：参数校验、请求体不可读、权限不足都翻成自己的错误码，不让 Spring 默认体漏出去——
 *    否则同一套接口会出现两种错误响应形状；
 * 3. **未知异常记日志、对外只给通用文案**：内部细节不外泄，但服务端必须留痕；
 * 4. **错误响应自己写，不过内容协商**（2026-10-15 契约 §20 补，见下）。
 *
 * <h2>为什么每个出口都直接写 {@link HttpServletResponse}，而不是返回 {@code ResponseEntity}</h2>
 *
 * 返回 {@code ResponseEntity} 时，Spring 写出响应体前要按**请求的 `Accept` 头**挑转换器。
 * 客户端写 `Accept:application/xml`（本项目只提供 JSON）时，这一步会再抛一次
 * {@link HttpMediaTypeNotAcceptableException}；此时已经在"处理异常"的过程里，不会被本类接住，
 * 结果是**响应被已提交、body 丢掉**：改前实测业务错误变 `500` + **零字节**、
 * 未知路由变 `404` + 零字节（契约 §20 验证者发现的 D18）。
 *
 * 错误出口的职责是"把 code 与 message 送到调用方"，不是"满足调用方的表示偏好"：
 * 因此这里统一用 {@link #write} 直接把统一包装的 JSON 写进响应（与
 * {@code SecurityConfig.writeError} 的 401 / 403 出口同一口径），协商在错误路径上**不参与**。
 * 正常（成功）路径不受影响——`Accept` 产不出表示时仍由 {@link #handleNotAcceptable} 给 `406`。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final ObjectMapper objectMapper;

    public GlobalExceptionHandler(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @ExceptionHandler(BizException.class)
    public void handleBiz(BizException ex, HttpServletResponse response) throws IOException {
        ErrorCode code = ex.errorCode();
        write(response, code, ex.getMessage());
    }

    /** @Valid 校验失败。只回第一条，避免把字段名列表变成给攻击者的提示。 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public void handleInvalid(MethodArgumentNotValidException ex, HttpServletResponse response) throws IOException {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(e -> e.getField() + " " + e.getDefaultMessage())
                .orElse(null);
        write(response, ErrorCode.PARAM_INVALID, detail);
    }

    /**
     * 缺必填的查询参数 / 路径变量（2026-10-11 补）。
     *
     * 为什么必须显式接这一类：`@RequestParam` 少了会让 Spring 抛
     * {@link MissingServletRequestParameterException}，它**不属于**上面那条
     * {@code MethodArgumentNotValidException}，于是掉进最后的兜底分支 → 对外报
     * `50000 服务器内部错误`。而"你没传 mapId"明明是**调用方**的问题，报成"服务器坏了"会
     * 让前端与排错的人都找错方向（这条是契约 §12 位置模块的实现者发现的真缺口）。
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public void handleMissingParam(MissingServletRequestParameterException ex, HttpServletResponse response)
            throws IOException {
        write(response, ErrorCode.PARAM_INVALID, "缺少必填参数 " + ex.getParameterName());
    }

    /**
     * 方法参数上的 Bean Validation 失败（2026-10-11 补，契约 §14 实现者发现）。
     *
     * `@RequestParam` / `@PathVariable` 上挂校验注解时，抛的是这一类而**不是**
     * {@code MethodArgumentNotValidException}（那只管 `@RequestBody`）——不接它就会掉进兜底报成
     * `50000 服务器内部错误`，而"关键字太短"明明是调用方的问题。
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public void handleConstraint(ConstraintViolationException ex, HttpServletResponse response) throws IOException {
        String detail = ex.getConstraintViolations().stream()
                .findFirst()
                .map(v -> v.getPropertyPath() + " " + v.getMessage())
                .orElse(null);
        write(response, ErrorCode.PARAM_INVALID, detail);
    }

    /**
     * **请求体读不出来**（2026-10-14 补，契约 §18.1）。
     *
     * 为什么必须显式接这一类：body 不是合法 JSON（`{not json`）或干脆是空的时，Jackson 在
     * {@code @RequestBody} 的反序列化阶段就抛 {@link HttpMessageNotReadableException}，
     * 走不到 {@code @Valid} 那一档，于是掉进最后的兜底 → 对外报 `50000 服务器内部错误`。
     * 而"你的 JSON 语法错了"明明是**调用方**的问题，报成"服务器坏了"会让前端与排障的人都找错方向
     * （这条是契约 §18 独立验证者的 F1；同形状的畸形 JSON 打到契约 §14 的既有端点也是 50000，
     * 所以根因在**所有写端点共用**的异常出口，不属任何单个模块）。
     *
     * 注意与 {@code MethodArgumentNotValidException} 的分工：那一档管"JSON 合法但字段值不过关"，
     * 这一档只管"body 根本不是能读的 JSON"。两者都落 `40000`，但 message 不同。
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public void handleUnreadableBody(HttpMessageNotReadableException ex, HttpServletResponse response)
            throws IOException {
        // 刻意不把 Jackson 的原始报错外泄（里面带类名与位置），但服务端留一条 warn 便于排错。
        log.warn("请求体不可读：{}", ex.getMessage());
        write(response, ErrorCode.PARAM_INVALID, "请求体不是合法 JSON");
    }

    /**
     * **`Content-Type` 不是 JSON**（2026-10-14 补，契约 §18.1）。
     *
     * 改前实测：`text/plain` 打到 `POST /api/auth/login` 同样掉进兜底报 `50000`（见
     * `.probe/b101-impl-red.log`）。HTTP 语义上这一类的正解是 **415**，与 400 不是一回事，
     * 所以单给 {@link ErrorCode#UNSUPPORTED_MEDIA_TYPE}（`41500`）而不是并进 `40000`。
     * 契约 §19.1 把这一行写成条件式（"若也是 50000 才补 41500"），这里是**先实测后落档**。
     */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public void handleUnsupportedMediaType(HttpMediaTypeNotSupportedException ex, HttpServletResponse response)
            throws IOException {
        log.warn("Content-Type 不受支持：{}", ex.getContentType());
        write(response, ErrorCode.UNSUPPORTED_MEDIA_TYPE, "Content-Type 必须是 application/json");
    }

    /** 路径变量类型不对（如 `rowNo=abc`）——同样是调用方的问题，不该报 50000。 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public void handleTypeMismatch(MethodArgumentTypeMismatchException ex, HttpServletResponse response)
            throws IOException {
        write(response, ErrorCode.PARAM_INVALID, "参数类型不对：" + ex.getName());
    }

    /**
     * **产不出客户端接受的表示**（2026-10-15 补，契约 §20；待办 D15）。
     *
     * 改前实测：`Accept:application/xml`（或 `text/html`）打**任何**端点——连 `permitAll` 的
     * `GET /api/health` 也一样——拿到的是 `401` / `40100`「未登录或登录已失效」。原因是这一类
     * 异常没被接住，沿过滤器链上浮后被安全出口翻成了 401（见 `.probe/b12-d15-red.log`）。
     * 把「我产不出你要的表示」报成「你没登录」，会把前端与排障的人都引向"重新登录"这个错误方向。
     *
     * HTTP 语义上这一类的正解是 **406**（RFC 9110：服务端无法产出可接受的表示），
     * 所以单给 {@link ErrorCode#NOT_ACCEPTABLE}（`40600`），不并进 40000 也不并进 40100。
     *
     * 这一档只覆盖**成功路径**：错误路径上状态码优先（如业务 `404` / `415`），
     * 由上面各档照常写出统一包装——错误码比"表示偏好"更该被送到调用方（契约 §20.1.1）。
     */
    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    public void handleNotAcceptable(HttpMediaTypeNotAcceptableException ex, HttpServletResponse response)
            throws IOException {
        log.warn("Accept 头无法协商出可用表示：{}", ex.getMessage());
        write(response, ErrorCode.NOT_ACCEPTABLE, "无法按请求的 Accept 头产出响应，本接口只提供 application/json");
    }

    /**
     * **没有匹配的路由**（2026-10-11 补）。
     *
     * 不接它的话，访问一个不存在的路径会掉进兜底 → `50000`；而"这个地址不存在"应该是 **404**。
     * 注意这不改变静态资源的行为（原来也是 404，只是响应体不是统一包装）。
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public void handleNoResource(NoResourceFoundException ex, HttpServletResponse response) throws IOException {
        write(response, ErrorCode.NOT_FOUND, null);
    }

    /**
     * 方法级权限（@PreAuthorize）拒绝。
     * 注意：安全过滤器链上的 401/403 由 {@code SecurityConfig} 里的两个出口处理，
     * 这里接的是**进了 Controller 之后**才被拒的那一类。
     */
    @ExceptionHandler(AccessDeniedException.class)
    public void handleDenied(AccessDeniedException ex, HttpServletResponse response) throws IOException {
        write(response, ErrorCode.FORBIDDEN, null);
    }

    /**
     * 兜底。**先识别"框架自带 HTTP 状态码"的异常**（它们实现 {@code ErrorResponse}，如
     * `405` 方法不支持、`415`（已单列）等）：保留框架给的状态码，只把 body 换成统一包装。
     * 这一档与 D18 同源：不保留的话，非 JSON `Accept` 下这些错误会连状态码都变成 500。
     *
     * body 里的 code 按本项目的编号约定推导（前 3 位 = HTTP 状态码，后 2 位补 `00`，如 `405` → `40500`），
     * 不为框架异常另造一张码表。
     *
     * 真正未预期的异常仍走 `500` / `50000`（细节只进日志）。
     */
    @ExceptionHandler(Exception.class)
    public void handleOther(Exception ex, HttpServletResponse response) throws IOException {
        if (ex instanceof ErrorResponse errorResponse) {
            int httpStatus = errorResponse.getStatusCode().value();
            writeRaw(response, httpStatus, httpStatus * 100, "请求无法完成");
            return;
        }
        log.error("未预期的异常", ex);
        write(response, ErrorCode.INTERNAL, null);
    }

    // ---------- 统一出口 ----------

    /**
     * 把统一包装的 JSON 直接写进响应（**不过内容协商**，见类注释）。
     *
     * 只传错误码时用 {@link ErrorCode#defaultMessage()}——与 {@code ApiResponse.fail(code)} 同口径。
     */
    private void write(HttpServletResponse response, ErrorCode code, String message) throws IOException {
        writeRaw(response, code.httpStatus().value(), code.code(),
                message != null && !message.isBlank() ? message : code.defaultMessage());
    }

    private void writeRaw(HttpServletResponse response, int httpStatus, int code, String message) throws IOException {
        if (response.isCommitted()) {
            // 已经在写响应体了，再写会抛 IllegalStateException；留一条日志说明这一次错误没能送达调用方。
            log.warn("响应已提交，无法写出错误体：status={} code={}", httpStatus, code);
            return;
        }
        response.setStatus(httpStatus);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(), new ApiResponse<>(code, message, null));
    }
}
