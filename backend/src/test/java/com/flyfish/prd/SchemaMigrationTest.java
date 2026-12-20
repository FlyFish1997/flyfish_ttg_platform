package com.flyfish.prd;

import com.flyfish.prd.schema.SchemaMigrator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 自建轻量迁移器 SchemaMigrator 的核心性质（契约 §167 / D190，方案 A）。
 *
 * | 性质 | 用例 |
 * |---|---|
 * | 空库：按序执行 V1..V5 并登记历史；重复启动不再执行 | {@link #freshDatabaseRunsAllMigrationsOnceAndIsIdempotent()} |
 * | 存量老库：无迁移历史时跳过 V1 记为基线；V2 补齐缺列与缺表、**已有数据一行不丢** | {@link #legacyDatabaseSkipsBaselineRestoresMissingColumnsAndKeepsRows()} |
 * | 校验和：已登记的脚本内容被改动 → 启动失败并指明原因 | {@link #checksumMismatchFailsFast()} |
 * | 备份：升级存量文件库前自动生成非空 zip 备份；之后才执行迁移 | {@link #fileDatabaseIsBackedUpBeforeUpgrade(Path)} |
 * | 校验和：登记的脚本在 classpath 缺失 → 启动失败 | {@link #missingScriptForAppliedVersionFailsFast()} |
 */
class SchemaMigrationTest {

    private static String memUrl() {
        return "jdbc:h2:mem:mig_" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1";
    }

    @Test
    void freshDatabaseRunsAllMigrationsOnceAndIsIdempotent() throws Exception {
        DriverManagerDataSource ds = new DriverManagerDataSource(memUrl(), "sa", "");
        SchemaMigrator migrator = new SchemaMigrator(ds, false, SchemaMigrator.DEFAULT_LOCATION);

        assertThat(migrator.migrate()).as("空库应执行 V1、V2、V3、V4、V5 五个脚本").isEqualTo(5);
        try (Connection conn = ds.getConnection()) {
            assertThat(history(conn)).containsExactly("V1|V1__baseline.sql", "V2|V2__legacy_catchup.sql",
                    "V3|V3__ai_center_config_and_persona.sql", "V4|V4__persona_drop_system_prompt.sql",
                    "V5|V5__ai_hosted_persona_ref_action_call.sql");
            assertThat(scalar(conn, "select count(*) from information_schema.tables where table_schema = 'PUBLIC'"))
                    .as("空库建完后公开表数 = 89（含迁移历史表与新表 T_AI_ACTION_CALL）").isEqualTo(89);
            assertThat(scalar(conn, "select count(*) from public.t_schema_version where length(checksum) = 64 and created_at is not null and updated_at is not null"))
                    .isEqualTo(5);
            assertThat(scalar(conn, "select count(*) from information_schema.columns where table_schema='PUBLIC' "
                    + "and table_name='T_PERSONA' and column_name='SYSTEM_PROMPT'"))
                    .as("V4 后 T_PERSONA 不再有 SYSTEM_PROMPT 列").isZero();
            assertThat(scalar(conn, "select count(*) from information_schema.columns where table_schema='PUBLIC' "
                    + "and table_name='T_PERSONA' and column_name='DESCRIPTION'")).isEqualTo(1);
            assertThat(scalar(conn, "select count(*) from information_schema.columns where table_schema='PUBLIC' "
                    + "and table_name='T_CAMPAIGN_CHARACTER' and column_name='AI_HOSTED'"))
                    .as("V5 后 T_CAMPAIGN_CHARACTER 有 AI_HOSTED 列").isEqualTo(1);
            assertThat(scalar(conn, "select count(*) from public.t_dict_item where dict_type='AI_ACTION_CALL_STATUS'"))
                    .as("V5 的种子应插入 AI_ACTION_CALL_STATUS 5 个码值").isEqualTo(5);
        }

        assertThat(migrator.migrate()).as("已是最新时重复调用不执行任何脚本").isZero();
        try (Connection conn = ds.getConnection()) {
            assertThat(history(conn)).hasSize(5);
        }
    }

    @Test
    void legacyDatabaseSkipsBaselineRestoresMissingColumnsAndKeepsRows() throws Exception {
        String url = memUrl();
        try (Connection conn = DriverManager.getConnection(url, "sa", "");
             Statement st = conn.createStatement()) {
            // 模拟一个很多批之前的存量库：只有一张被裁剪过的老表 + 一条已有数据（没有迁移历史表）
            st.execute("create table public.t_campaign_character ("
                    + "campaign_character_id varchar(32) not null, campaign_id varchar(32), character_id varchar(32), "
                    + "status varchar(64), created_at timestamp, updated_at timestamp, "
                    + "constraint pk_t_campaign_character primary key (campaign_character_id))");
            st.execute("insert into public.t_campaign_character "
                    + "(campaign_character_id, campaign_id, character_id, status, created_at) values "
                    + "('legacy-cc-1', 'legacy-campaign', 'legacy-character', 'ACTIVE', current_timestamp)");
        }
        DriverManagerDataSource ds = new DriverManagerDataSource(url, "sa", "");
        SchemaMigrator migrator = new SchemaMigrator(ds, false, SchemaMigrator.DEFAULT_LOCATION);

        assertThat(migrator.migrate()).as("存量库跳过 V1，执行 V2、V3、V4 与 V5，返回实际执行 4 个").isEqualTo(4);

        try (Connection conn = ds.getConnection()) {
            assertThat(history(conn)).containsExactly("V1|V1__baseline.sql", "V2|V2__legacy_catchup.sql",
                    "V3|V3__ai_center_config_and_persona.sql", "V4|V4__persona_drop_system_prompt.sql",
                    "V5|V5__ai_hosted_persona_ref_action_call.sql");
            assertThat(historyDescription(conn, "V1")).as("V1 必须标注为存量库基线（跳过执行）").contains("存量库基线");
            assertThat(historyDescription(conn, "V2")).doesNotContain("存量库基线");
            // 老表缺失的列被补回（包括最近新增的 turn_designated 等）
            for (String col : List.of("TURN_DESIGNATED", "VISION_SHARED_TO_PLAYERS", "COMBAT_STATUS", "TURN_ORDER", "RESERVE_3")) {
                assertThat(scalar(conn, "select count(*) from information_schema.columns where table_schema='PUBLIC' "
                        + "and table_name='T_CAMPAIGN_CHARACTER' and column_name='" + col + "'"))
                        .as("老表应补齐列 " + col).isEqualTo(1);
            }
            // 已有数据一行不丢、值不变；新列按可空读取
            assertThat(scalar(conn, "select count(*) from public.t_campaign_character where campaign_character_id = 'legacy-cc-1' "
                    + "and campaign_id = 'legacy-campaign' and character_id = 'legacy-character' and status = 'ACTIVE'"))
                    .as("存量行必须原样保留").isEqualTo(1);
            assertThat(scalar(conn, "select count(*) from public.t_campaign_character where turn_designated is null")).isEqualTo(1);
            assertThat(scalar(conn, "select count(*) from public.t_campaign_character where ai_hosted is null")).isEqualTo(1);
            // 老库没有的其它表由 V2 的 create table if not exists 补齐
            assertThat(scalar(conn, "select count(*) from information_schema.tables where table_schema='PUBLIC'"))
                    .isEqualTo(89);
            assertThat(scalar(conn, "select count(*) from information_schema.tables where table_schema='PUBLIC' and table_name='T_RULE_BOOK'"))
                    .isEqualTo(1);
        }

        assertThat(migrator.migrate()).as("已接入的存量库再次启动不再执行任何脚本").isZero();
        try (Connection conn = ds.getConnection()) {
            assertThat(scalar(conn, "select count(*) from public.t_campaign_character")).isEqualTo(1);
        }
    }

    @Test
    void checksumMismatchFailsFast() throws Exception {
        String url = memUrl();
        DriverManagerDataSource ds = new DriverManagerDataSource(url, "sa", "");
        new SchemaMigrator(ds, false, SchemaMigrator.DEFAULT_LOCATION).migrate();
        try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
            st.executeUpdate("update public.t_schema_version set checksum = 'tampered' where version = 'V1'");
        }
        assertThatThrownBy(() -> new SchemaMigrator(ds, false, SchemaMigrator.DEFAULT_LOCATION).migrate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("校验和不一致")
                .hasMessageContaining("V1__baseline.sql");
    }

    @Test
    void missingScriptForAppliedVersionFailsFast() throws Exception {
        String url = memUrl();
        DriverManagerDataSource ds = new DriverManagerDataSource(url, "sa", "");
        new SchemaMigrator(ds, false, SchemaMigrator.DEFAULT_LOCATION).migrate();
        try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
            st.executeUpdate("insert into public.t_schema_version (version, checksum, script_name) values ('V99', 'x', 'V99__gone.sql')");
        }
        assertThatThrownBy(() -> new SchemaMigrator(ds, false, SchemaMigrator.DEFAULT_LOCATION).migrate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("找不到对应脚本")
                .hasMessageContaining("V99");
    }

    @Test
    void fileDatabaseIsBackedUpBeforeUpgrade(@TempDir Path dir) throws Exception {
        Path dbFile = dir.resolve("flyfish");
        String url = "jdbc:h2:file:" + dbFile.toAbsolutePath().toString().replace('\\', '/');
        try (Connection conn = DriverManager.getConnection(url, "sa", "");
             Statement st = conn.createStatement()) {
            st.execute("create table public.t_legacy_probe (id varchar(32) not null, note varchar(100), "
                    + "constraint pk_t_legacy_probe primary key (id))");
            st.execute("insert into public.t_legacy_probe (id, note) values ('keep-me', '存量数据')");
        }
        DriverManagerDataSource ds = new DriverManagerDataSource(url, "sa", "");
        SchemaMigrator migrator = new SchemaMigrator(ds, true, SchemaMigrator.DEFAULT_LOCATION);

        assertThat(migrator.migrate()).as("存量文件库应执行 V2、V3、V4、V5（V1 跳过）并先备份").isEqualTo(4);
        Path backupDir = dir.resolve("flyfish.backups");
        assertThat(backupDir).as("备份目录应与库文件同级：<库名>.backups").isDirectory();
        List<Path> backups = new ArrayList<>();
        try (Stream<Path> s = Files.list(backupDir)) {
            s.filter(p -> p.getFileName().toString().matches("schema-flyfish-\\d{8}-\\d{6}-\\d{3}-v1_to_v5\\.zip"))
                    .forEach(backups::add);
        }
        assertThat(backups).as("升级前必须生成 1 个 zip 备份，文件名标注 from/to 版本").hasSize(1);
        assertThat(Files.size(backups.get(0))).as("备份文件不能为空").isGreaterThan(0);
        try (Connection conn = ds.getConnection()) {
            assertThat(scalar(conn, "select count(*) from public.t_legacy_probe where id = 'keep-me' and note = '存量数据'"))
                    .as("迁移后存量数据仍在").isEqualTo(1);
            assertThat(history(conn)).containsExactly("V1|V1__baseline.sql", "V2|V2__legacy_catchup.sql",
                    "V3|V3__ai_center_config_and_persona.sql", "V4|V4__persona_drop_system_prompt.sql",
                    "V5|V5__ai_hosted_persona_ref_action_call.sql");
        }
    }

    @Test
    void v5MigratesOldExternalPersonaRefsToValidLocalRefsAndClearsInvalidOnesIdempotently() throws Exception {
        DriverManagerDataSource ds = new DriverManagerDataSource(memUrl(), "sa", "");
        ResourceDatabasePopulator beforeV5 = new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V1__baseline.sql"),
                new ClassPathResource("db/migration/V2__legacy_catchup.sql"),
                new ClassPathResource("db/migration/V3__ai_center_config_and_persona.sql"),
                new ClassPathResource("db/migration/V4__persona_drop_system_prompt.sql"));
        beforeV5.execute(ds);
        try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
            st.execute("insert into public.t_worldview (worldview_id, worldview_title, creator_id, status, ai_center_worldview_id) values "
                    + "('w-ok', '已同步世界', 'u1', 'ENABLED', 'ext-w-ok'), ('w-unsynced', '未同步世界', 'u5', 'ENABLED', null)");
            st.execute("insert into public.t_persona (persona_id, persona_name, worldview_id, status, ai_center_persona_id, creator_id) values "
                    + "('p1', '有效人格', 'w-ok', 'ENABLED', 'ext-p1', 'u1'),"
                    + "('p2a', '重复A', 'w-ok', 'ENABLED', 'ext-p2', 'u2'), ('p2b', '重复B', 'w-ok', 'ENABLED', 'ext-p2', 'u2'),"
                    + "('p3', '停用', 'w-ok', 'DISABLED', 'ext-p3', 'u3'),"
                    + "('p4', '未同步', 'w-ok', 'ENABLED', null, 'u4'),"
                    + "('p5', '世界未同步', 'w-unsynced', 'ENABLED', 'ext-p5', 'u5'),"
                    + "('p6', '别人的人格', 'w-ok', 'ENABLED', 'ext-p6', 'u6')");
            st.execute("insert into public.t_character (character_id, user_id, character_kind, persona_id) values "
                    + "('c1', 'u1', 'NPC', 'ext-p1'),"
                    + "('c2', 'u2', 'NPC', 'ext-p2'),"
                    + "('c3', 'u3', 'NPC', 'ext-p3'),"
                    + "('c4', 'u4', 'NPC', 'ext-p4'),"
                    + "('c5', 'u5', 'NPC', 'ext-p5'),"
                    + "('c6', 'u7', 'NPC', 'ext-p6'),"
                    + "('c7', 'u1', 'NPC', 'p1'),"
                    + "('c8', 'u1', 'PLAYER', 'p1'),"
                    + "('c9', 'u1', 'NPC', 'legacy-garbage')");
        }
        ResourceDatabasePopulator v5 = new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V5__ai_hosted_persona_ref_action_call.sql"));
        v5.execute(ds);
        v5.execute(ds);
        try (Connection conn = ds.getConnection()) {
            assertThat(scalar(conn, "select count(*) from public.t_character where character_id='c1' and persona_id='p1'")).isEqualTo(1);
            assertThat(scalar(conn, "select count(*) from public.t_character where character_id in ('c2','c3','c4','c5','c6','c8','c9') and persona_id is not null")).isZero();
            assertThat(scalar(conn, "select count(*) from public.t_character where character_id='c7' and persona_id='p1'")).isEqualTo(1);
            assertThat(scalar(conn, "select count(*) from public.t_dict_item where dict_type='AI_ACTION_CALL_STATUS'")).isEqualTo(5);
        }
    }

    private static List<String> history(Connection conn) throws Exception {
        List<String> rows = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("select version, script_name from public.t_schema_version order by version")) {
            while (rs.next()) rows.add(rs.getString(1) + "|" + rs.getString(2));
        }
        return rows;
    }

    private static String historyDescription(Connection conn, String version) throws Exception {
        try (var ps = conn.prepareStatement("select description from public.t_schema_version where version = ?")) {
            ps.setString(1, version);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }

    private static long scalar(Connection conn, String sql) throws Exception {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }
}
