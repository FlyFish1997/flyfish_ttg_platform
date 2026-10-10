package com.flyfish.prd;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * `GET /api/health` 的一致性检查。
 *
 * 为什么要专门给它一个测试类：2026-10-10 独立验证者实测发现它**返回裸 body**
 * （`{"status":"UP",...}`），与 [`docs/接口契约.md`](../../../../../docs/接口契约.md) §1.1
 * 「所有接口同一个响应形状」不一致——而当时 **263 个用例全绿**，因为
 * `grep api/health backend/src/test` **零命中**：**全绿证明不了没人测的东西**。
 *
 * 两条判据：
 * 1. 形状：必须走统一包装（`code` / `message` / `data`）；
 * 2. 数字：`data.publicTables` 必须等于 `schema.sql` 里的 `create table` 语句数——
 *    这是「设计源 → schema.sql → 运行时库」三者的**可执行一致性检查**。
 *    它在「改了设计源但开发库没重建」时会红（`create table if not exists` 不会补表）。
 */
class HealthApiTest extends AbstractApiTest {

    @Test
    void healthIsPublicAndUsesTheUnifiedResponseEnvelope() {
        ResponseEntity<Map> resp = get("/api/health", null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody()).as("必须有统一包装").containsKeys("code", "message", "data");
        assertThat(resp.getBody().get("code")).isEqualTo(0);
        assertThat(data(resp).get("status")).isEqualTo("UP");
    }

    @Test
    void reportedTableCountMatchesSchemaScript() throws IOException {
        int tablesInScript = tableCountInSchemaScript();
        assertThat(tablesInScript).as("schema.sql 里应当能数出建表语句").isGreaterThan(0);

        assertThat(data(get("/api/health", null)).get("publicTables"))
                .as("运行时库的表数必须等于 schema.sql 的建表语句数（不等 = 改了设计源但库没重建）")
                .isEqualTo(tablesInScript);
    }

    private int tableCountInSchemaScript() throws IOException {
        String sql = new String(new ClassPathResource("schema.sql").getInputStream().readAllBytes(),
                StandardCharsets.UTF_8);
        return (int) Pattern.compile("(?m)^create table if not exists public\\.")
                .matcher(sql).results().count();
    }
}
