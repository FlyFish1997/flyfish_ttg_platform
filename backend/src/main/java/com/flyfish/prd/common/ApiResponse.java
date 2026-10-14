package com.flyfish.prd.common;

/**
 * 统一响应包装。
 *
 * 为什么要有它：接口错误分两类——**参数/权限这类框架错误**和**业务规则错误**（应用层校验清单那 39 条，
 * 正本见 `docs/表设计总览.md` 的「应用层校验清单」）。
 * 统一成一个形状，前端只需看 code，测试也只需断言一个字段。
 *
 * 注意：本包装**不改变 HTTP 状态码**——401/403/409 该是什么还是什么，
 * 这样浏览器、网关、运维工具看到的状态仍然是对的；是"包装"而不是"一律 200"。
 */
public record ApiResponse<T>(int code, String message, T data) {

    public static final int OK_CODE = 0;

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(OK_CODE, "ok", data);
    }

    public static ApiResponse<Void> ok() {
        return new ApiResponse<>(OK_CODE, "ok", null);
    }

    public static <T> ApiResponse<T> fail(ErrorCode errorCode) {
        return new ApiResponse<>(errorCode.code(), errorCode.defaultMessage(), null);
    }

    /** 允许带一句更具体的说明；传空则用错误码的默认文案。 */
    public static <T> ApiResponse<T> fail(ErrorCode errorCode, String message) {
        String text = (message == null || message.isBlank()) ? errorCode.defaultMessage() : message;
        return new ApiResponse<>(errorCode.code(), text, null);
    }
}
