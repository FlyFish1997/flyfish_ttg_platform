package com.flyfish.prd;

import com.flyfish.prd.schema.SchemaMigrator;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 迁移链路 ↔ 目标结构的**一致性守卫**（契约 §167 / D190，方案 A）。
 *
 * 盯一件事：从零只跑 `db/migration/V1..Vn` 得到的库，必须与直接执行 `schema.sql`（设计源的目标结构）逐列一致。
 * 以后有人改了 `tools/schema/designs/*.json` 并重新生成 `schema.sql`、却忘了写新的 `V{n}__*.sql` 迁移，
 * 或者迁移脚本与设计漂移，这条测试就会红——不需要真去删库验证。
 */
class SchemaMigrationConsistencyTest {

    @Test
    void freshDatabaseBuiltByMigrationsMatchesGeneratedSchemaSqlExactly() throws Exception {
        String dbMigrated = "jdbc:h2:mem:mig_consistency_" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1";
        String dbSchema = "jdbc:h2:mem:schema_consistency_" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1";
        DriverManagerDataSource migratedDs = new DriverManagerDataSource(dbMigrated, "sa", "");
        DriverManagerDataSource schemaDs = new DriverManagerDataSource(dbSchema, "sa", "");

        SchemaMigrator migrator = new SchemaMigrator(migratedDs, false, SchemaMigrator.DEFAULT_LOCATION);
        assertThat(migrator.migrate()).as("空库应执行 V1 基线、V2 存量库补齐脚本、V3 增量与 V4 删除 system_prompt 列").isEqualTo(4);
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(schemaDs);

        try (var conn = migratedDs.getConnection(); var expectedConn = schemaDs.getConnection()) {
            assertThat(columnsOf(conn)).as("V1..Vn 迁移结果与 schema.sql 的列（名称 / 顺序 / 类型 / 长度 / 可空 / 默认值 / 注释）必须完全一致")
                    .containsExactlyElementsOf(columnsOf(expectedConn));
            assertThat(constraintsOf(conn)).as("约束集合必须一致").containsExactlyInAnyOrderElementsOf(constraintsOf(expectedConn));
            assertThat(indexesOf(conn)).as("索引集合必须一致").containsExactlyInAnyOrderElementsOf(indexesOf(expectedConn));
            assertThat(tableNames(conn)).as("表集合必须一致").containsExactlyInAnyOrderElementsOf(tableNames(expectedConn));
        }
    }

    private static List<String> tableNames(java.sql.Connection conn) throws Exception {
        List<String> out = new ArrayList<>();
        try (var st = conn.createStatement();
             var rs = st.executeQuery("select table_name from information_schema.tables where table_schema = 'PUBLIC' order by table_name")) {
            while (rs.next()) out.add(rs.getString(1));
        }
        return out;
    }

    private static List<String> columnsOf(java.sql.Connection conn) throws Exception {
        List<String> out = new ArrayList<>();
        String sql = "select table_name, column_name, ordinal_position, data_type, character_maximum_length, "
                + "numeric_precision, numeric_scale, is_nullable, column_default, remarks "
                + "from information_schema.columns where table_schema = 'PUBLIC' order by table_name, ordinal_position";
        try (var st = conn.createStatement(); var rs = st.executeQuery(sql)) {
            while (rs.next()) {
                out.add(rs.getString(1) + "|" + rs.getString(2) + "|" + rs.getInt(3) + "|" + rs.getString(4) + "|"
                        + rs.getObject(5) + "|" + rs.getObject(6) + "|" + rs.getObject(7) + "|" + rs.getString(8) + "|"
                        + rs.getString(9) + "|" + rs.getString(10));
            }
        }
        return out;
    }

    private static List<String> constraintsOf(java.sql.Connection conn) throws Exception {
        List<String> out = new ArrayList<>();
        String sql = "select table_name, constraint_name, constraint_type from information_schema.table_constraints "
                + "where table_schema = 'PUBLIC' order by table_name, constraint_name";
        try (var st = conn.createStatement(); var rs = st.executeQuery(sql)) {
            while (rs.next()) {
                // H2 给主键约束自动起的系统名（PRIMARY_KEY_xxxx）随建库顺序可能不同，不属于设计结构，归一化后再比。
                String name = rs.getString(2);
                if (name != null && name.startsWith("PRIMARY_KEY")) name = "PRIMARY_KEY";
                out.add(rs.getString(1) + "|" + name + "|" + rs.getString(3));
            }
        }
        return out;
    }

    private static List<String> indexesOf(java.sql.Connection conn) throws Exception {
        List<String> out = new ArrayList<>();
        String sql = "select table_name, index_name, index_type_name from information_schema.indexes "
                + "where table_schema = 'PUBLIC' order by table_name, index_name";
        try (var st = conn.createStatement(); var rs = st.executeQuery(sql)) {
            while (rs.next()) {
                String name = rs.getString(2);
                if (name != null && name.startsWith("PRIMARY_KEY")) name = "PRIMARY_KEY";
                out.add(rs.getString(1) + "|" + name + "|" + rs.getString(3));
            }
        }
        return out;
    }
}
