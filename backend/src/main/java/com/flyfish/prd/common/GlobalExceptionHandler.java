package com.flyfish.prd.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 全局异常出口。
 *
 * 三条纪律：
 * 1. **业务异常不吞**：原样带出 ErrorCode，前端与测试按 code 断言；
 * 2. **框架异常要翻译**：参数校验、权限不足都翻成自己的错误码，不让 Spring 默认体漏出去——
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
