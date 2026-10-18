package com.flyfish.prd.common;

/**
 * 业务异常：带一个 {@link ErrorCode}，由 {@link GlobalExceptionHandler} 统一转成响应。
 *
 * 应用层校验（`docs/表设计总览.md` 的「应用层校验清单」，当前 43 条）违反时一律抛这个——不抛裸 RuntimeException，
 * 否则前端拿不到可区分的 code，测试也没法按规则编号断言。
 */
public class BizException extends RuntimeException {

    private final ErrorCode errorCode;

    public BizException(ErrorCode errorCode) {
        this(errorCode, null);
    }

    public BizException(ErrorCode errorCode, String message) {
        super(message == null ? errorCode.defaultMessage() : message);
        this.errorCode = errorCode;
    }

    public ErrorCode errorCode() {
        return errorCode;
    }
}
