package com.flyfish.prd.common;

import org.springframework.http.HttpStatus;

/**
 * 错误码。
 *
 * 编号约定：<b>5 位数字</b>，前 3 位对齐 HTTP 状态码类别，后 2 位是同类的细分。
 * 例如 40101 表示"未通过认证"这一类（401）里的"账号或密码不正确"。
 *
 * 为什么不用纯 HTTP 状态码：业务错误需要细分（40001 账号重复 vs 40002 参数不合法），
 * 而 HTTP 状态码分不到这么细。两者一起给：状态码给机器和网关，code 给业务代码与前端。
 */
public enum ErrorCode {

    PARAM_INVALID(40000, HttpStatus.BAD_REQUEST, "参数不合法"),
    LOGIN_NAME_TAKEN(40001, HttpStatus.CONFLICT, "登录账号已被占用"),

    UNAUTHORIZED(40100, HttpStatus.UNAUTHORIZED, "未登录或登录已失效"),
    BAD_CREDENTIALS(40101, HttpStatus.UNAUTHORIZED, "账号或密码不正确"),

    FORBIDDEN(40300, HttpStatus.FORBIDDEN, "没有权限"),
    USER_DISABLED(40301, HttpStatus.FORBIDDEN, "账号已被禁用或注销"),

    NOT_FOUND(40400, HttpStatus.NOT_FOUND, "资源不存在"),
    CONFLICT(40900, HttpStatus.CONFLICT, "状态冲突"),
    INTERNAL(50000, HttpStatus.INTERNAL_SERVER_ERROR, "服务器内部错误");

    private final int code;
    private final HttpStatus httpStatus;
    private final String defaultMessage;

    ErrorCode(int code, HttpStatus httpStatus, String defaultMessage) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.defaultMessage = defaultMessage;
    }

    public int code() {
        return code;
    }

    public HttpStatus httpStatus() {
        return httpStatus;
    }

    public String defaultMessage() {
        return defaultMessage;
    }
}
