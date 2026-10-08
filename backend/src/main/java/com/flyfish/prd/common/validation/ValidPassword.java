package com.flyfish.prd.common.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 密码强度：**9 ~ 13 位，必须同时包含英文字母与数字，不得含特殊字符**（明确口径，Q-49）。
 *
 * 为什么不用一条正则写死：规则是三条独立的约束（长度 / 必须有字母和数字 / 不许有别的字符），
 * 写成 {@code ^(?=.*[A-Za-z])(?=.*\d)[A-Za-z0-9]{9,13}$} 之后，
 * 想把失败原因说清楚就得再写一套解释逻辑。这里用校验器逐条判，失败时能给出人话。
 */
@Documented
@Constraint(validatedBy = PasswordStrengthValidator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
public @interface ValidPassword {

    String message() default "密码需为 9 ~ 13 位，且同时包含英文字母和数字，不得含特殊字符";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
