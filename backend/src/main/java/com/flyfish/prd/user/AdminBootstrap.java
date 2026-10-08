package com.flyfish.prd.user;

import com.flyfish.prd.common.validation.PasswordStrengthValidator;
import com.flyfish.prd.security.Roles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 预设管理员账号（明确口径，Q-48）：**先有管理员，再由管理员去创建店家账号**。
 *
 * 两条纪律，都是本项目已有的惯例：
 *
 * 1. **不存在才创建，绝不覆盖**——与 `seeds/dict.json` 的字典种子同一条道理。
 *    否则管理员改过的密码会在下次重启时被配置里的默认值冲回去。
 * 2. **配置不合格就启动失败**——与 `JwtConfig` 的密钥长度自检同一条道理。
 *    预设密码不符合自己定的强度策略，属于"上线才发现"的那种问题，不如现在就不让起。
 */
@Component
public class AdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

    private final UserRepository repository;
    private final UserService userService;
    private final String loginName;
    private final String configuredPassword;
    private final String defaultPassword;

    public AdminBootstrap(UserRepository repository,
                          UserService userService,
                          @Value("${app.bootstrap-admin.login-name}") String loginName,
                          @Value("${app.bootstrap-admin.password:}") String configuredPassword,
                          @Value("${app.bootstrap-admin.default-password}") String defaultPassword) {
        this.repository = repository;
        this.userService = userService;
        this.loginName = loginName;
        this.configuredPassword = configuredPassword;
        this.defaultPassword = defaultPassword;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (repository.existsByLoginName(loginName)) {
            log.info("预设管理员账号 [{}] 已存在，跳过创建（不覆盖，改过的密码不会被冲掉）", loginName);
            return;
        }

        boolean usingDefault = configuredPassword == null || configuredPassword.isBlank();
        String password = usingDefault ? defaultPassword : configuredPassword;

        if (!PasswordStrengthValidator.isStrong(password)) {
            throw new IllegalStateException(
                    "预设管理员密码不符合密码强度策略（9~13 位、字母+数字、无特殊字符）。"
                            + "请设置环境变量 APP_BOOTSTRAP_ADMIN_PASSWORD，或修改 app.bootstrap-admin.default-password。");
        }

        userService.createUser(loginName, password, "管理员", Roles.ADMIN);
        if (usingDefault) {
            log.warn("已用**默认密码**创建预设管理员 [{}] —— 上线前必须替换（"
                    + "设置环境变量 APP_BOOTSTRAP_ADMIN_PASSWORD 后删掉这条账号重建，或直接改密码）", loginName);
        } else {
            log.info("已创建预设管理员 [{}]", loginName);
        }
    }
}
