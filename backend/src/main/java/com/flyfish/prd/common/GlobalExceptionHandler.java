package com.flyfish.prd.common;

import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 全局异常出口。
 *
 * 三条纪律：
 * 1. **业务异常不吞**：原样带出 ErrorCode，前端与测试按 code 断言；
 * 2. **框架异常要翻译**：参数校验、请求体不可读、权限不足都翻成自己的错误码，不让 Spring 默认体漏出去——
 *    否则同一套接口会出现两种错误响应形状；
 * 3. **未知异常记日志、对外只给通用文案**：内部细节不外泄，但服务端必须留痕。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Void>> handleBiz(BizException ex) {
        ErrorCode code = ex.errorCode();
        return ResponseEntity.status(code.httpStatus()).body(ApiResponse.fail(code, ex.getMessage()));
    }

    /** @Valid 校验失败。只回第一条，避免把字段名列表变成给攻击者的提示。 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleInvalid(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(e -> e.getField() + " " + e.getDefaultMessage())
                .orElse(null);
        return ResponseEntity.status(ErrorCode.PARAM_INVALID.httpStatus())
                .body(ApiResponse.fail(ErrorCode.PARAM_INVALID, detail));
    }

    /**
     * 缺必填的查询参数 / 路径变量（2026-10-11 补）。
     *
     * 为什么必须显式接这一类：`@RequestParam` 少了会让 Spring 抛
     * {@link MissingServletRequestParameterException}，它**不属于**上面那条
     * {@code MethodArgumentNotValidException}，于是掉进最后的兜底分支 → 对外报
     * `50000 服务器内部错误`。而"你没传 mapId"明明是**调用方**的问题，报成"服务器坏了"会
     * 让前端与排错的人都找错方向（这条是批次 4 位置模块的实现者发现的真缺口）。
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingParam(MissingServletRequestParameterException ex) {
        return ResponseEntity.status(ErrorCode.PARAM_INVALID.httpStatus())
                .body(ApiResponse.fail(ErrorCode.PARAM_INVALID, "缺少必填参数 " + ex.getParameterName()));
    }

    /**
     * 方法参数上的 Bean Validation 失败（2026-10-11 补，批次 6 实现者发现）。
     *
     * `@RequestParam` / `@PathVariable` 上挂校验注解时，抛的是这一类而**不是**
     * {@code MethodArgumentNotValidException}（那只管 `@RequestBody`）——不接它就会掉进兜底报成
     * `50000 服务器内部错误`，而"关键字太短"明明是调用方的问题。
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleConstraint(ConstraintViolationException ex) {
        String detail = ex.getConstraintViolations().stream()
                .findFirst()
                .map(v -> v.getPropertyPath() + " " + v.getMessage())
                .orElse(null);
        return ResponseEntity.status(ErrorCode.PARAM_INVALID.httpStatus())
                .body(ApiResponse.fail(ErrorCode.PARAM_INVALID, detail));
    }

    /**
     * **请求体读不出来**（2026-10-14 补，批次 10.1）。
     *
     * 为什么必须显式接这一类：body 不是合法 JSON（`{not json`）或干脆是空的时，Jackson 在
     * {@code @RequestBody} 的反序列化阶段就抛 {@link HttpMessageNotReadableException}，
     * 走不到 {@code @Valid} 那一档，于是掉进最后的兜底 → 对外报 `50000 服务器内部错误`。
     * 而"你的 JSON 语法错了"明明是**调用方**的问题，报成"服务器坏了"会让前端与排障的人都找错方向
     * （这条是批次 10 独立验证者的 F1；同形状的畸形 JSON 打到批次 6 的既有端点也是 50000，
     * 所以根因在**所有写端点共用**的异常出口，不属任何单个模块）。
     *
     * 注意与 {@code MethodArgumentNotValidException} 的分工：那一档管"JSON 合法但字段值不过关"，
     * 这一档只管"body 根本不是能读的 JSON"。两者都落 `40000`，但 detail 不同。
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnreadableBody(HttpMessageNotReadableException ex) {
        // 刻意不把 Jackson 的原始报错外泄（里面带类名与位置），但服务端留一条 warn 便于排错。
        log.warn("请求体不可读：{}", ex.getMessage());
        return ResponseEntity.status(ErrorCode.PARAM_INVALID.httpStatus())
                .body(ApiResponse.fail(ErrorCode.PARAM_INVALID, "请求体不是合法 JSON"));
    }

    /**
     * **`Content-Type` 不是 JSON**（2026-10-14 补，批次 10.1）。
     *
     * 改前实测：`text/plain` 打到 `POST /api/auth/login` 同样掉进兜底报 `50000`（见
     * `.probe/b101-impl-red.log`）。HTTP 语义上这一类的正解是 **415**，与 400 不是一回事，
     * 所以单给 {@link ErrorCode#UNSUPPORTED_MEDIA_TYPE}（`41500`）而不是并进 `40000`。
     * 契约 §19.1 把这一行写成条件式（"若也是 50000 才补 41500"），这里是**先实测后落档**。
     */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnsupportedMediaType(HttpMediaTypeNotSupportedException ex) {
        log.warn("Content-Type 不受支持：{}", ex.getContentType());
        return ResponseEntity.status(ErrorCode.UNSUPPORTED_MEDIA_TYPE.httpStatus())
                .body(ApiResponse.fail(ErrorCode.UNSUPPORTED_MEDIA_TYPE,
                        "Content-Type 必须是 application/json"));
    }

    /** 路径变量类型不对（如 `rowNo=abc`）——同样是调用方的问题，不该报 50000。 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return ResponseEntity.status(ErrorCode.PARAM_INVALID.httpStatus())
                .body(ApiResponse.fail(ErrorCode.PARAM_INVALID, "参数类型不对：" + ex.getName()));
    }

    /**
     * **没有匹配的路由**（2026-10-11 补）。
     *
     * 不接它的话，访问一个不存在的路径会掉进兜底 → `50000`；而"这个地址不存在"应该是 **404**。
     * 注意这不改变静态资源的行为（原来也是 404，只是响应体不是统一包装）。
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNoResource(NoResourceFoundException ex) {
        return ResponseEntity.status(ErrorCode.NOT_FOUND.httpStatus())
                .body(ApiResponse.fail(ErrorCode.NOT_FOUND));
    }

    /**
     * 方法级权限（@PreAuthorize）拒绝。
     * 注意：安全过滤器链上的 401/403 由 {@code RestAuthEntryPoint} / {@code RestAccessDeniedHandler}
     * 处理，这里接的是**进了 Controller 之后**才被拒的那一类。
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResponse<Void>> handleDenied(AccessDeniedException ex) {
        return ResponseEntity.status(ErrorCode.FORBIDDEN.httpStatus())
                .body(ApiResponse.fail(ErrorCode.FORBIDDEN));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleOther(Exception ex) {
        log.error("未预期的异常", ex);
        return ResponseEntity.status(ErrorCode.INTERNAL.httpStatus())
                .body(ApiResponse.fail(ErrorCode.INTERNAL));
    }
}
