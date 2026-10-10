package com.flyfish.prd.web;

import com.flyfish.prd.common.ApiResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 健康检查。顺带回报 public 下的表数量，用于确认
 * tools/schema/designs/*.json -> schema.sql -> 运行时库 这条链路真的生效了。
 *
 * ⚠️ 它必须走统一响应包装（{@link ApiResponse}）——2026-10-10 验证者实测发现这里曾经返回**裸 body**
 * （`{"status":"UP",...}`），与接口契约 §1.1「所有接口同一个形状」不一致，而且**当时零测试覆盖**
 * （263 个用例全绿也证明不了它）。现在由 {@code HealthApiTest} 同时钉住两件事：
 * 包装形状，以及 `publicTables` 与 `schema.sql` 里的建表语句数**一致**。
 */
@RestController
@RequestMapping("/api")
public class HealthController {

    private final JdbcTemplate jdbc;

    public HealthController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/health")
    public ApiResponse<Map<String, Object>> health() {
        Integer tables = jdbc.queryForObject(
                "select count(*) from information_schema.tables where table_schema = 'PUBLIC'",
                Integer.class);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("time", Instant.now().toString());
        body.put("publicTables", tables);
        return ApiResponse.ok(body);
    }
}
