package com.flyfish.prd.common.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

/**
 * {@link ValidPassword} 的判定实现。
 *
 * 三条规则一票否决，逐字符判而不是正则：
 * 顺带就完成了「不得含特殊字符」——只要出现一个既不是字母也不是数字的字符，直接不合规。
 */
public class PasswordStrengthValidator implements ConstraintValidator<ValidPassword, String> {

    /** 「大于 8 位」→ 最少 9 位；「不超过 13 位」→ 最多 13 位。 */
    static final int MIN_LENGTH = 9;
    static final int MAX_LENGTH = 13;

    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        // null 交给 @NotBlank 报错；这里判成不合规，避免"去掉 @NotBlank 就静默放行"
        if (value == null) {
            return false;
        }
        if (value.length() < MIN_LENGTH || value.length() > MAX_LENGTH) {
            return false;
        }

        boolean hasLetter = false;
        boolean hasDigit = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (isAsciiLetter(c)) {
                hasLetter = true;
            } else if (c >= '0' && c <= '9') {
                hasDigit = true;
            } else {
                // 既不是字母也不是数字 —— 就是"特殊字符"
                return false;
            }
        }
        return hasLetter && hasDigit;
    }

    private boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }
}
