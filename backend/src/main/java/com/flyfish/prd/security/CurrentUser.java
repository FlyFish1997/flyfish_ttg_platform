package com.flyfish.prd.security;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * 当前登录用户。
 *
 * 这是**所有权限类校验的前提**——校验清单第 1、13、16、18、19 条都要问「现在是谁在操作」。
 * 拿不到就抛 401，绝不返回 null 让调用方自己判断（那会养出"忘了判空"的漏洞）。
 */
public final class CurrentUser {

    private CurrentUser() {
    }

    public static String id() {
        return token().getToken().getSubject();
    }

    public static String type() {
        String type = token().getToken().getClaimAsString(JwtService.CLAIM_USER_TYPE);
        return type == null ? "" : type;
    }

    /**
     * 是否具备「店家」身份。**管理员算店家**（跨表决策 24）——
     * 所有「必须是店家」的判断都走这里，不要在别处写 {@code type().equals("SHOP")}。
     */
    public static boolean isShop() {
        String type = type();
        return Roles.SHOP.equals(type) || Roles.ADMIN.equals(type);
    }

    /**
     * 令牌里的昵称（`nickname` claim）。没有就回**空串**——不返回 null，
     * 免得调用方把它拼进 JSON / 页面时出现字符串 "null"。
     */
    public static String nickname() {
        String nickname = token().getToken().getClaimAsString(JwtService.CLAIM_NICKNAME);
        return nickname == null ? "" : nickname;
    }

    private static JwtAuthenticationToken token() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken jwtAuth && jwtAuth.isAuthenticated()) {
            return jwtAuth;
        }
        throw new BizException(ErrorCode.UNAUTHORIZED);
    }
}
