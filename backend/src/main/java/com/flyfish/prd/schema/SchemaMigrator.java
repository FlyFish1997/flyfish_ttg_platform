package com.flyfish.prd.schema;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 自建轻量数据库迁移器（方案 A，2026-12-19 / 契约 §167）。
 *
 * <h2>为什么需要它</h2>
 * {@code schema.sql} 是由 {@code tools/schema/designs/*.json} 生成的全量建表脚本，被改写成
 * {@code create table if not exists} 以便重复执行；但「表已存在」时它会整条跳过——老库新增的列不会出现，
 * 过去只能 {@code start.ps1 -Reset} 删库重建，存量数据随之丢失。本类把「新库全量建表」与「老库增量升级」
 * 分开：
 * <ul>
 *   <li><b>新库（空库）</b>：按版本号顺序执行 {@code classpath:db/migration/V*__*.sql}（V1 为冻结的全量基线，
 *       V2 为存量库一次性补列脚本，对空库是幂等空操作，V3+ 为后续每次表结构变更）；</li>
 *   <li><b>存量老库（已有业务表、没有迁移历史）</b>：把 V1 记为基线（<b>跳过执行</b>），从 V2 开始执行——
 *       V2 用「create table if not exists + 逐列 alter table ... add column if not exists」补齐历史上新增的表与列，
 *       再执行注释 / 约束 / 索引 / 种子；<b>不删表、不删列、不改已有行</b>；</li>
 *   <li><b>已接入的库</b>：只执行 {@code T_SCHEMA_VERSION} 里尚未登记的更高版本脚本；每个脚本执行成功后立即登记
 *       版本、文件名、SHA-256 校验和与应用时间；已登记脚本的内容被改动（校验和不一致）或脚本文件缺失时启动失败。</li>
 * </ul>
 *
 * <h2>备份</h2>
 * 在任意会改动结构的迁移执行之前（空库首次建库除外），若连的是 H2 文件库且 {@code app.schema-migration.backup-enabled=true}，
 * 先用 H2 {@code BACKUP TO} 在线备份到库文件同级的 {@code <库名>.backups/schema-<库名>-<时间>-<from>_to_<to>.zip}；
 * 备份失败则中止迁移。H2 的 DDL 会隐式提交，因此不假设脚本失败能回滚：脚本必须写成幂等（if not exists / 先查后改），
 * 失败后修复可从失败的那个脚本重跑。
 *
 * <h2>入口时机</h2>
 * 实现 {@link InitializingBean}：在 Spring 容器里单例初始化阶段执行，早于任何 {@code ApplicationRunner}
 * （演示数据、规则书入库、管理员引导等）。{@code application.yml} 里 {@code spring.sql.init.mode} 已改为
 * {@code never}，{@code schema.sql} 不再由 Spring 直接执行，改由本迁移器执行 V1 基线。
 */
@Component
public class SchemaMigrator implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(SchemaMigrator.class);

    /** 迁移历史表（与 tools/schema/designs/t-schema-version.json 一致）。 */
    public static final String HISTORY_TABLE = "public.t_schema_version";

    /** 默认迁移脚本位置（classpath 通配，兼容 jar 内资源）。 */
    public static final String DEFAULT_LOCATION = "classpath*:db/migration/V*__*.sql";

    private static final Pattern SCRIPT_NAME = Pattern.compile("^V(\\d+)__([a-z0-9_]+)\\.sql$");
    private static final DateTimeFormatter BACKUP_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    private final DataSource dataSource;
    private final boolean backupEnabled;
    private final String migrationLocation;

    public SchemaMigrator(DataSource dataSource,
                          @Value("${app.schema-migration.backup-enabled:true}") boolean backupEnabled,
                          @Value("${app.schema-migration.location:" + DEFAULT_LOCATION + "}") String migrationLocation) {
        this.dataSource = dataSource;
        this.backupEnabled = backupEnabled;
        this.migrationLocation = migrationLocation;
    }

    @Override
    public void afterPropertiesSet() {
        migrate();
    }

    /**
     * 执行尚未应用的迁移。
     *
     * @return 本次实际执行的脚本数量（不含 SQL 内部语句数；存量库跳过 V1 不计入）
     */
    public int migrate() {
        List<Script> scripts = loadScripts();
        Map<String, Script> byVersion = new LinkedHashMap<>();
        for (Script s : scripts) {
            byVersion.put(s.version, s);
        }
        try (Connection conn = dataSource.getConnection()) {
            ensureHistoryTable(conn);
            Map<String, String> applied = loadAppliedChecksums(conn);
            verifyApplied(byVersion, applied);

            boolean nonEmpty = countBusinessTables(conn) > 0;
            if (applied.isEmpty() && nonEmpty) {
                Script baseline = byVersion.get("V1");
                if (baseline == null) {
                    throw new IllegalStateException("存量库缺少 V1 基线脚本，无法登记基线：" + migrationLocation);
                }
                recordApplied(conn, baseline, "（存量库基线：跳过执行）");
                applied.put(baseline.version, baseline.checksum);
                log.warn("数据库迁移：检测到存量库（无迁移历史），V1 基线记为已应用并跳过执行，随后执行增量迁移");
            }

            List<Script> pending = new ArrayList<>();
            for (Script s : scripts) {
                if (!applied.containsKey(s.version)) {
                    pending.add(s);
                }
            }
            if (pending.isEmpty()) {
                log.info("数据库迁移：结构已是最新（已应用 {} 个版本，最新 {}）",
                        applied.size(), scripts.get(scripts.size() - 1).version);
                return 0;
            }

            String url = conn.getMetaData().getURL();
            if (backupEnabled && !applied.isEmpty() && isH2File(url)) {
                backupBeforeMigrate(conn, url, applied, pending);
            }

            int executed = 0;
            for (Script script : pending) {
                try {
                    ScriptUtils.executeSqlScript(conn,
                            new EncodedResource(new ByteArrayResource(script.bytes), StandardCharsets.UTF_8));
                } catch (RuntimeException | Error e) {
                    throw new IllegalStateException("执行迁移脚本失败：" + script.fileName
                            + "（已成功的版本已登记；修复该脚本后重启即可从 " + script.version + " 重跑）："
                            + e.getMessage(), e);
                }
                recordApplied(conn, script, "");
                log.info("数据库迁移：已应用 {}（{}）", script.version, script.fileName);
                executed++;
            }
            return executed;
        } catch (SQLException e) {
            throw new IllegalStateException("数据库迁移失败（SQL 异常）：" + e.getMessage(), e);
        }
    }

    // ---------- 脚本加载与校验 ----------

    private List<Script> loadScripts() {
        try {
            ResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
            Resource[] resources = resolver.getResources(migrationLocation);
            List<Script> scripts = new ArrayList<>();
            for (Resource resource : resources) {
                String fileName = resource.getFilename();
                if (fileName == null) {
                    continue;
                }
                Matcher m = SCRIPT_NAME.matcher(fileName);
                if (!m.matches()) {
                    throw new IllegalStateException("迁移脚本命名不合法（应为 V{n}__{name}.sql，name 只含小写字母/数字/下划线）：" + fileName);
                }
                String version = "V" + Integer.parseInt(m.group(1));
                byte[] bytes;
                try (InputStream in = resource.getInputStream()) {
                    bytes = in.readAllBytes();
                }
                scripts.add(new Script(version, Integer.parseInt(m.group(1)), m.group(2), fileName, bytes, sha256(bytes)));
            }
            if (scripts.isEmpty()) {
                throw new IllegalStateException("找不到任何数据库迁移脚本：" + migrationLocation);
            }
            scripts.sort(Comparator.comparingInt(Script::number));
            if (scripts.get(0).number != 1 || !"V1".equals(scripts.get(0).version)) {
                throw new IllegalStateException("迁移脚本必须从 V1__baseline.sql 开始，实际第一个是：" + scripts.get(0).fileName);
            }
            for (int i = 1; i < scripts.size(); i++) {
                if (scripts.get(i).number == scripts.get(i - 1).number) {
                    throw new IllegalStateException("迁移版本号重复：V" + scripts.get(i).number);
                }
            }
            return scripts;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("加载迁移脚本失败：" + e.getMessage(), e);
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException("计算迁移脚本 SHA-256 失败", e);
        }
    }

    /**
     * 校验已登记的版本：脚本必须仍在、内容校验和必须一致。
     * 允许库里有比当前 classpath 更高的版本号？不允许——那说明代码回退到了更早的版本，结构未知，直接拒绝启动。
     */
    private static void verifyApplied(Map<String, Script> byVersion, Map<String, String> applied) {
        for (Map.Entry<String, String> e : applied.entrySet()) {
            Script script = byVersion.get(e.getKey());
            if (script == null) {
                throw new IllegalStateException("迁移历史登记了 " + e.getKey()
                        + "，但当前 classpath 找不到对应脚本（db/migration 下缺少文件，或应用版本回退）");
            }
            if (!script.checksum.equalsIgnoreCase(e.getValue())) {
                throw new IllegalStateException("迁移脚本校验和不一致：" + script.fileName
                        + " 已在库中登记执行过，但当前文件内容被改动过（已执行脚本不得修改；新增变化请写新的版本脚本）");
            }
        }
    }

    private void ensureHistoryTable(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("""
                    create table if not exists public.t_schema_version (
                        version varchar(32) not null,
                        description varchar(500),
                        script_name varchar(255),
                        checksum varchar(64),
                        created_at timestamp,
                        updated_at timestamp,
                        reserve_1 varchar(200),
                        reserve_2 varchar(200),
                        reserve_3 varchar(200)
                    )""");
            st.execute("alter table public.t_schema_version add constraint if not exists pk_t_schema_version primary key (version)");
        }
    }

    private Map<String, String> loadAppliedChecksums(Connection conn) throws SQLException {
        Map<String, String> applied = new HashMap<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("select version, checksum from public.t_schema_version order by version")) {
            while (rs.next()) {
                applied.put(rs.getString(1), rs.getString(2));
            }
        }
        return applied;
    }

    private long countBusinessTables(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("select count(*) from information_schema.tables "
                     + "where table_schema = 'PUBLIC' and table_name <> 'T_SCHEMA_VERSION'")) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private void recordApplied(Connection conn, Script script, String descriptionSuffix) throws SQLException {
        String description = "迁移：" + script.description;
        if (!descriptionSuffix.isEmpty()) {
            description = description + descriptionSuffix;
        }
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        try (PreparedStatement ps = conn.prepareStatement("insert into public.t_schema_version "
                + "(version, description, script_name, checksum, created_at, updated_at) values (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, script.version);
            ps.setString(2, description);
            ps.setString(3, script.fileName);
            ps.setString(4, script.checksum);
            ps.setTimestamp(5, now);
            ps.setTimestamp(6, now);
            ps.executeUpdate();
        }
    }

    // ---------- 备份 ----------

    private static boolean isH2File(String url) {
        return url != null && url.startsWith("jdbc:h2:file:");
    }

    /** 由 H2 文件库 URL 推导库文件基准路径：{@code jdbc:h2:file:./data/flyfish;...} → {@code <cwd>/data/flyfish}。 */
    static Path databaseBasePath(String url) {
        String raw = url.substring("jdbc:h2:file:".length());
        int cut = raw.length();
        for (char c : new char[]{';', '?'}) {
            int idx = raw.indexOf(c);
            if (idx >= 0 && idx < cut) {
                cut = idx;
            }
        }
        raw = raw.substring(0, cut);
        return Path.of(raw).toAbsolutePath().normalize();
    }

    /**
     * 迁移前在线备份（H2 BACKUP TO）。备份目录默认在库文件同级：{@code <库文件名>.backups/}。
     * 备份失败直接抛异常中止迁移；返回生成的备份文件路径。
     */
    Path backupBeforeMigrate(Connection conn, String url, Map<String, String> applied, List<Script> pending) {
        Path dbBase = databaseBasePath(url);
        Path backupDir = dbBase.resolveSibling(dbBase.getFileName().toString() + ".backups");
        String from = applied.keySet().stream()
                .map(v -> v.replace("V", ""))
                .filter(s -> s.matches("\\d+"))
                .map(Integer::parseInt)
                .max(Integer::compareTo)
                .map(n -> "v" + n)
                .orElse("v0");
        String to = "v" + pending.get(pending.size() - 1).number;
        String stamp = LocalDateTime.now().format(BACKUP_STAMP);
        Path backupFile = backupDir.resolve("schema-" + dbBase.getFileName() + "-" + stamp + "-" + from + "_to_" + to + ".zip");
        try {
            Files.createDirectories(backupDir);
            String target = backupFile.toAbsolutePath().toString().replace('\\', '/').replace("'", "''");
            try (Statement st = conn.createStatement()) {
                st.execute("BACKUP TO '" + target + "'");
            }
            if (!Files.isRegularFile(backupFile) || Files.size(backupFile) == 0) {
                throw new IllegalStateException("H2 BACKUP TO 未生成有效备份文件：" + backupFile);
            }
            log.info("数据库迁移：已备份 {} → {}", dbBase.getFileName(), backupFile);
            return backupFile;
        } catch (Exception e) {
            throw new IllegalStateException("迁移前备份失败，已中止迁移（未改动任何结构）：" + e.getMessage(), e);
        }
    }

    /** 一个迁移脚本：版本号（V1、V2…）、数字序号、说明（取自文件名）、文件名、原文与 SHA-256。 */
    private record Script(String version, int number, String description, String fileName, byte[] bytes, String checksum) {
    }
}
