package com.flyfish.prd.rulebook;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.InputStream;

/**
 * 启动时把内置的《业务规则书》正文（{@code classpath:rulebook/rulebook.json}）幂等入库。
 *
 * - 不覆盖管理员以外的数据：规则书表只读，库里只有这份内置正文；
 * - 缺文件 / 正文不合法 → 直接抛异常让启动失败（不带着残本继续跑）；
 * - 资源更新后重启：同一 ID 的行原地更新（保留 createdAt），消失的行删除。
 */
@Component
@Order(30)
public class RuleBookInitializer implements ApplicationRunner {

    public static final String SEED_LOCATION = "rulebook/rulebook.json";

    private final RuleBookService ruleBookService;
    private final ObjectMapper objectMapper;

    public RuleBookInitializer(RuleBookService ruleBookService, ObjectMapper objectMapper) {
        this.ruleBookService = ruleBookService;
        this.objectMapper = objectMapper;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        ClassPathResource resource = new ClassPathResource(SEED_LOCATION);
        if (!resource.exists()) {
            throw new IllegalStateException("规则书内置正文缺失：classpath:" + SEED_LOCATION);
        }
        try (InputStream in = resource.getInputStream()) {
            RuleBookDtos.SeedBook seed = objectMapper.readValue(in, RuleBookDtos.SeedBook.class);
            ruleBookService.syncFromSeed(seed);
        }
    }
}
