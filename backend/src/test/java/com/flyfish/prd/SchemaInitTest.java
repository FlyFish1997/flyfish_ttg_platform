package com.flyfish.prd;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 设计源 -> schema.sql -> 运行时库 这条链路的可执行一致性检查。
 *
 * 为什么必须有这一层：generate.mjs 为了让脚本可重复执行，把 DDL 改写成
 * `create table if not exists`。而 if not exists 对"表已存在但结构不同"会**静默跳过**——
 * 也就是说脚本执行成功不等于库结构与设计一致。这里直接读 information_schema 反向核对，
 * 覆盖 create table 语句本身的成功所证明不了的东西。
 *
 * 断言里的期望值来自 tools/schema/designs/*.json，改设计必须同步改这里。
 */
@SpringBootTest(properties = {
        // 用文件模式（与实际运行一致），落在 target/ 下，mvn clean 即重置
        "spring.datasource.url=jdbc:h2:file:./target/it-db/flyfish;AUTO_SERVER=TRUE"
})
class SchemaInitTest {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

    /**
     * H2 对 information_schema 的数值列返回 Long（实测 32L / 18L），不是 Integer。
     * 统一按 Number 取值比较，避免把 JDBC 的装箱类型写进断言。
     */
    private int number(Map<String, Object> row, String key) {
        Object value = row.get(key);
        assertThat(value).as("%s 应为数值", key).isInstanceOf(Number.class);
        return ((Number) value).intValue();
    }

    /**
     * 幂等性：Spring 启动时已经执行过一次 schema.sql，这里再执行一次。
     * 关键点：**这个测试必须能失败**——把 schema.sql 里的 if not exists 去掉，
     * 它就会抛 "Table ... already exists"。已按此做过反向验证。
     */
    @Test
    void schemaScriptCanRunRepeatedly() {
        ResourceDatabasePopulator populator =
                new ResourceDatabasePopulator(new ClassPathResource("schema.sql"));
        populator.execute(dataSource);

        Integer tables = jdbc.queryForObject(
                "select count(*) from information_schema.tables where table_name = 'T_DICT_ITEM'",
                Integer.class);
        assertThat(tables).isEqualTo(1);
    }

    // ---------------- T_DICT_ITEM 数据字典项 ----------------

    private Map<String, Object> dictColumn(String name) {
        return jdbc.queryForMap(
                "select data_type, character_maximum_length, numeric_precision, numeric_scale, remarks "
                        + "from information_schema.columns where table_name = 'T_DICT_ITEM' and column_name = ?",
                name);
    }

    @Test
    void dictTableIsCreatedByStartupScript() {
        Integer tables = jdbc.queryForObject(
                "select count(*) from information_schema.tables "
                        + "where table_schema = 'PUBLIC' and table_name = 'T_DICT_ITEM'",
                Integer.class);
        assertThat(tables).isEqualTo(1);
    }

    @Test
    void dictColumnTypesMatchDesign() {
        Map<String, Object> dictType = dictColumn("DICT_TYPE");
        assertThat(dictType.get("DATA_TYPE")).isEqualTo("CHARACTER VARYING");
        assertThat(number(dictType, "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(64);

        Map<String, Object> numValue = dictColumn("NUM_VALUE");
        assertThat(numValue.get("DATA_TYPE")).isEqualTo("NUMERIC");
        assertThat(number(numValue, "NUMERIC_PRECISION")).isEqualTo(18);
        assertThat(number(numValue, "NUMERIC_SCALE")).isEqualTo(2);

        assertThat(number(dictColumn("COLOR_VALUE"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(32);
        assertThat(number(dictColumn("RESERVE_1"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(200);
        assertThat(number(dictColumn("RESERVE_2"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(200);
        assertThat(number(dictColumn("RESERVE_3"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(200);
        assertThat(number(dictColumn("REMARK"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(500);

        assertThat(dictColumn("SORT_NO").get("DATA_TYPE")).isEqualTo("INTEGER");
        assertThat(dictColumn("STATUS").get("DATA_TYPE")).isEqualTo("INTEGER");
        assertThat(dictColumn("CREATED_AT").get("DATA_TYPE")).isEqualTo("TIMESTAMP");
        assertThat(dictColumn("UPDATED_AT").get("DATA_TYPE")).isEqualTo("TIMESTAMP");
    }

    /**
     * 16 个字段的中文注释逐字核对。改设计源必须同步改这里，
     * 否则「字段说明改了但库里没跟上」这种漂移不会被任何人发现。
     */
    @Test
    void dictChineseCommentsLandedVerbatim() {
        List<String> remarks = jdbc.queryForList(
                "select remarks from information_schema.columns "
                        + "where table_name = 'T_DICT_ITEM' order by ordinal_position",
                String.class);

        assertThat(remarks).containsExactly(
                "字典项ID",
                "字典类型编码，如 CAMPAIGN_STATUS",
                "代码，如 IN_PROGRESS",
                "中文含义",
                "简称",
                "同类型内排序号，升序",
                "0 停用 / 1 启用",
                "显示颜色，约定存 #RRGGBB",
                "参与计算的数值",
                "备用字段1（用途待定）",
                "备用字段2（用途待定）",
                "备用字段3（用途待定）",
                "上级代码，非树形字典留空",
                "备注",
                "创建时间",
                "更新时间");

        String tableRemarks = jdbc.queryForObject(
                "select remarks from information_schema.tables where table_name = 'T_DICT_ITEM'",
                String.class);
        assertThat(tableRemarks).isEqualTo("数据字典项（码值与中文含义对照）");
    }

    /**
     * 唯一性是这张表的命根子，而它**不在 ctdutil 的生成物里**（工具表达不了 unique），
     * 是 manual/constraints.sql 追加进来的。
     * 所以这条必须真的验证「重复被拦」，否则那段人工 SQL 写错了也没人知道。
     */
    @Test
    void sameCodeCannotRepeatWithinOneDictType() {
        insertDict("it-dup-1", "IT_DICT_TYPE", "A", "甲");

        assertThatThrownBy(() -> insertDict("it-dup-2", "IT_DICT_TYPE", "A", "甲二号"))
                .isInstanceOf(DataIntegrityViolationException.class);

        // 换个代码能插进去——证明不是整张表被锁死
        insertDict("it-dup-3", "IT_DICT_TYPE", "B", "乙");

        jdbc.update("delete from public.t_dict_item where dict_type = ?", "IT_DICT_TYPE");
    }

    private void insertDict(String id, String type, String code, String label) {
        jdbc.update(
                "insert into public.t_dict_item "
                        + "(dict_id, dict_type, item_code, item_label, sort_no, status) "
                        + "values (?, ?, ?, ?, 1, 1)",
                id, type, code, label);
    }

    // ---------------- T_USER 用户 ----------------

    private Map<String, Object> userColumn(String name) {
        return jdbc.queryForMap(
                "select data_type, character_maximum_length, numeric_precision, numeric_scale, is_nullable, remarks "
                        + "from information_schema.columns where table_name = 'T_USER' and column_name = ?",
                name);
    }

    @Test
    void userTableIsCreatedByStartupScript() {
        Integer tables = jdbc.queryForObject(
                "select count(*) from information_schema.tables "
                        + "where table_schema = 'PUBLIC' and table_name = 'T_USER'",
                Integer.class);
        assertThat(tables).isEqualTo(1);
    }

    @Test
    void userColumnTypesMatchDesign() {
        assertThat(number(userColumn("USER_ID"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(32);
        assertThat(number(userColumn("LOGIN_NAME"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(64);
        assertThat(number(userColumn("PASSWORD_HASH"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(100);
        assertThat(number(userColumn("AVATAR_URL"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(500);
        assertThat(number(userColumn("INTRO"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(1000);
        // （契约 §29.2）：T_USER 加 group_id（可空、varchar(32)、普通索引）
        assertThat(number(userColumn("GROUP_ID"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(32);
        assertThat(userColumn("GROUP_ID").get("IS_NULLABLE")).isEqualTo("YES");
        assertThat(number(userColumn("RESERVE_1"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(200);
        assertThat(number(userColumn("RESERVE_2"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(200);
        assertThat(number(userColumn("RESERVE_3"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(200);

        assertThat(userColumn("BIRTHDAY").get("DATA_TYPE")).isEqualTo("DATE");
        assertThat(userColumn("LAST_LOGIN_AT").get("DATA_TYPE")).isEqualTo("TIMESTAMP");
        assertThat(userColumn("CREATED_AT").get("DATA_TYPE")).isEqualTo("TIMESTAMP");
        assertThat(userColumn("UPDATED_AT").get("DATA_TYPE")).isEqualTo("TIMESTAMP");
    }

    @Test
    void userChineseCommentsLandedVerbatim() {
        List<String> remarks = jdbc.queryForList(
                "select remarks from information_schema.columns "
                        + "where table_name = 'T_USER' order by ordinal_position",
                String.class);

        assertThat(remarks).containsExactly(
                "用户ID",
                "用户类型：玩家 / 店家 / 管理员（取字典 USER_TYPE）",
                "登录账号",
                "密码（加密后的串，绝不存明文）",
                "昵称，界面上显示的名字",
                "手机号（可重复，一个号可绑定多个账号）",
                "头像图片地址",
                "性别（取字典 GENDER）",
                "生日",
                "个人简介",
                "状态：正常 / 禁用 / 注销（取字典 USER_STATUS）",
                // 2026-10-11 新增：令牌吊销（管理员禁用 → 已签发令牌立刻失效）
                "令牌版本号：每次「禁用 / 改密 / 强制下线」就 +1。校验令牌时与库里的值比对，不一致即拒绝（401）——无状态令牌本来无法吊销，靠这一列才能让管理员「禁用」立即生效",
                "最后一次登录时间",
                "注册时间",
                "资料最后修改时间",
                // （D40，契约 §29.2）：所属店家分组（可空；管理员恒为 NULL）
                "所属店家分组（存分组表的 group_id；可空，管理员恒为 NULL）",
                "备用字段1（用途待定）",
                "备用字段2（用途待定）",
                "备用字段3（用途待定）");

        String tableRemarks = jdbc.queryForObject(
                "select remarks from information_schema.tables where table_name = 'T_USER'",
                String.class);
        assertThat(tableRemarks).isEqualTo("用户（玩家 / 店家 / 管理员统一身份）");
    }

    @Test
    void loginNameCannotRepeat() {
        insertUser("it-u-1", "it_login", "13800000001");

        assertThatThrownBy(() -> insertUser("it-u-2", "it_login", "13800000002"))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("delete from public.t_user where login_name = ?", "it_login");
    }

    /**
     * 反过来的守卫：手机号**故意没有**唯一约束（明确要求一个手机号能绑多个账号）。
     * 这条测试防止将来有人「顺手」给 phone 补上唯一约束，把需求悄悄改掉。
     */
    @Test
    void onePhoneCanBindMultipleAccounts() {
        insertUser("it-u-3", "it_login_a", "13800000009");
        insertUser("it-u-4", "it_login_b", "13800000009");

        Integer n = jdbc.queryForObject(
                "select count(*) from public.t_user where phone = ?", Integer.class, "13800000009");
        assertThat(n).isEqualTo(2);

        jdbc.update("delete from public.t_user where phone = ?", "13800000009");
    }

    private void insertUser(String id, String loginName, String phone) {
        jdbc.update(
                "insert into public.t_user "
                        + "(user_id, user_type, login_name, password_hash, nickname, phone, status) "
                        + "values (?, 'PLAYER', ?, 'x', '测试用户', ?, 'ACTIVE')",
                id, loginName, phone);
    }

    // ---------------- 字典种子数据（seeds/dict.json） ----------------

    @Test
    void dictSeedRowsAreLoaded() {
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'USER_TYPE' order by sort_no",
                String.class)).containsExactly("玩家", "店家", "管理员");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'USER_STATUS' order by sort_no",
                String.class)).containsExactly("正常", "禁用", "注销");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'GENDER' order by sort_no",
                String.class)).containsExactly("男", "女", "未指定");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'SCENARIO_STATUS' order by sort_no",
                String.class)).containsExactly("草稿", "已发布", "已归档");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'CHAPTER_STATUS' order by sort_no",
                String.class)).containsExactly("草稿", "已发布");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'BOOKSHELF_STATUS' order by sort_no",
                String.class)).containsExactly("启用", "停用");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'SHELF_SCENARIO_STATUS' order by sort_no",
                String.class)).containsExactly("上架", "下架");

        // （用户 2026-12-13）：加「暂停中」（PAUSED，paused 状态），排在「进行中」之后。
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'CAMPAIGN_STATUS' order by sort_no",
                String.class)).containsExactly("筹备中", "进行中", "暂停中", "已完结", "已取消");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'CAMPAIGN_MEMBER_STATUS' order by sort_no",
                String.class)).containsExactly("在团", "已退团");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'SESSION_STATUS' order by sort_no",
                String.class)).containsExactly("计划中", "已结束", "已取消");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'ATTENDANCE_STATUS' order by sort_no",
                String.class)).containsExactly("到场", "迟到", "缺席", "请假");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'SHARE_STATUS' order by sort_no",
                String.class)).containsExactly("有效", "已撤回");

        // （D31，契约 §42.2）：新字典 WORLDVIEW_STATUS——启用 / 停用两态（停用只拦新挂载）
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'WORLDVIEW_STATUS' order by sort_no",
                String.class)).containsExactly("启用", "停用");

        // （D61，契约 §43.2）：新字典 CHARACTER_SHARE_STATUS——一次性复制授权的三态
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item"
                        + " where dict_type = 'CHARACTER_SHARE_STATUS' order by sort_no",
                String.class)).containsExactly("有效", "已使用", "已撤回");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'CHARACTER_STATUS' order by sort_no",
                String.class)).containsExactly("草稿", "启用", "停用");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'CHARACTER_KIND' order by sort_no",
                // （D162，契约 §132）：CHARACTER_KIND 追加「固定物建筑」（sort_no 3）
                String.class)).containsExactly("玩家角色", "NPC", "固定物建筑");

        // （D41，契约 §32.2）：ITEM_TYPE 加「货币」（sort_no 6，排在「其他」sort_no 99 之前）
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'ITEM_TYPE' order by sort_no",
                String.class)).containsExactly("武器", "防具", "背包", "消耗品", "材料", "货币", "其他");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'ARMOR_PART' order by sort_no",
                String.class)).containsExactly("头部", "上身", "下身");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'EQUIP_SLOT' order by sort_no",
                String.class)).containsExactly("背包", "左手武器", "右手武器", "头部防具", "上身防具", "下身防具");

        // （契约 §49.2 / 业务规则 §19.1）：新字典 HAND_HOLD_MODE——单手 / 双手两态
        // （只有武器填；双手武器占左右两个手部槽，判定由「存在 TWO_HAND 手部行」推导）
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'HAND_HOLD_MODE' order by sort_no",
                String.class)).containsExactly("单手", "双手");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'ENABLE_STATUS' order by sort_no",
                String.class)).containsExactly("启用", "停用");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'HOLD_STATUS' order by sort_no",
                String.class)).containsExactly("持有中", "已移除");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'TALENT_HOLD_STATUS' order by sort_no",
                String.class)).containsExactly("生效", "失效");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'SKILL_HOLD_STATUS' order by sort_no",
                String.class)).containsExactly("已装配", "已拆下");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item "
                        + "where dict_type = 'CAMPAIGN_CHARACTER_STATUS' order by sort_no",
                String.class)).containsExactly("在用", "已停用");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'MAP_TYPE' order by sort_no",
                String.class)).containsExactly("室内", "室外", "地下", "其他");

        // 「废墟」是 Q-62/Q-63 的落点：建筑被摧毁后落位格子降到这个类型
        // D158 / 批次 134：地图格类型改为 8 个码值（废止 FLOOR / WALL）；2026-12-18 追加第 9 个 SNOW 雪地，顺序 = sortNo 1..9
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'MAP_CELL_TYPE' order by sort_no",
                String.class)).containsExactly("草地", "泥土地", "石头地", "木板地", "沼泽", "水域", "废墟", "障碍物", "雪地");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'MAP_BUILDING_STATUS' order by sort_no",
                String.class)).containsExactly("完好", "已摧毁", "已撤下");

        // （契约 §5.4 第 1、2 条）：owner_type 加 CHARACTER / ITEM（排序 5 / 6），
        // （契约 §36.2）：再加 TALENT / SKILL（排序 7 / 8）——天赋 / 技能的效果也走属性子表；
        // 属性码值按 owner_type 分流——地图类用 MAP_ATTR，角色 / 物品 / 天赋 / 技能用 CHAR_ATTR
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'ATTR_OWNER_TYPE' order by sort_no",
                String.class)).containsExactly("地图", "地图格子", "建筑格子", "落位格子", "角色", "物品",
                "天赋", "技能");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'CHAR_ATTR' order by sort_no",
                String.class)).containsExactly("力量", "体质", "精神", "敏捷", "魅力");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'MAP_ATTR' order by sort_no",
                String.class)).containsExactly("命中修正", "伤害修正", "防御修正", "躲避修正", "减伤");

        // ：不可战斗按战役记（字典 CAMPAIGN_COMBAT_STATUS）、战斗两态、行动类型两态；
        // （D53，契约 §39.2）：BATTLE_ACTION_TYPE 追加「使用物品 / 施放技能」→ 5 个码值
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item "
                        + "where dict_type = 'CAMPAIGN_COMBAT_STATUS' order by sort_no",
                String.class)).containsExactly("可战斗", "不可战斗");


        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'BUILDING_STATUS' order by sort_no",
                String.class)).containsExactly("启用", "停用", "已删除");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'POSITION_STATUS' order by sort_no",
                String.class)).containsExactly("在图上", "已离场");

        // （D33，契约 §30.2）：操作日志的动作类别，本批只有「整栋复原」1 个码值；
        // （D34，契约 §31.2）：加「仓库容量调整」→ 2 个码值（只增不删，历史日志按码值回溯）；
        // （D42，契约 §38.2）：追加「战斗经验结算 / 角色经验调整 / 恢复可战斗」→ 5 个码值；
        // （D53，契约 §39.2）：追加「物品使用（战斗外）/ 技能施放（战斗外）」→ 7 个码值
        // （D28，契约 §46.9）：追加「AI 决策处置」→ 8 个码值
        // （批次 84，契约 §81.2）：追加「角色升级 / 属性点加点」→ 10 个码值
        // （D167 / 契约 §140.4）：追加「视野共享开关」→ 11 个码值
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'OPERATION_ACTION' order by sort_no",
                String.class)).containsExactly("整栋复原", "仓库容量调整", "角色经验调整", "恢复可战斗",
                "物品使用（战斗外）", "技能施放（战斗外）", "AI 决策处置", "角色升级", "属性点加点", "视野共享开关");

        // （D41，契约 §32.2）：交易三组字典——类型 3 / 状态 3 / 明细方向 2
        // 契约 §68.2（技能 / 天赋可上架商城）：TRADE_TYPE 追加「购买技能」「购买天赋」两条 → 3 + 2 = 5
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'TRADE_TYPE' order by sort_no",
                String.class)).containsExactly("购买", "出售", "玩家间交易", "购买技能", "购买天赋");
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'TRADE_STATUS' order by sort_no",
                String.class)).containsExactly("待确认", "已完成", "已拒绝");
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'TRADE_DIRECTION' order by sort_no",
                String.class)).containsExactly("收到", "给出");

        // 契约 §68.2（技能 / 天赋商城）：待授予状态两态；只是码值，num_value 必须为空
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'ABILITY_GRANT_STATUS' order by sort_no",
                String.class)).containsExactly("待授予", "已授予");
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_dict_item "
                        + "where dict_type = 'ABILITY_GRANT_STATUS' and num_value is null",
                Integer.class)).as("待授予状态只是码值，num_value 必须为空").isEqualTo(2);

        // （D92，契约 §69.2）：禁用清单的三类定义；只是码值，num_value 必须为空
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'FORBIDDEN_TYPE' order by sort_no",
                String.class)).containsExactly("技能", "天赋", "物品");
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_dict_item "
                        + "where dict_type = 'FORBIDDEN_TYPE' and num_value is null",
                Integer.class)).as("禁用类型只是码值，num_value 必须为空").isEqualTo(3);

        // （批次 81，契约 §78.1）：技能 / 物品增减益行的三组字典——作用对象与时点，都是纯码值
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item "
                        + "where dict_type = 'SKILL_BUFF_TARGET' order by sort_no",
                String.class)).containsExactly("自身", "被施放对象");
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item "
                        + "where dict_type = 'ITEM_BUFF_TARGET' order by sort_no",
                String.class)).containsExactly("自身", "被使用对象");
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item "
                        + "where dict_type = 'ITEM_BUFF_TIMING' order by sort_no",
                String.class)).containsExactly("持有", "使用");
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_dict_item where dict_type in "
                        + "('SKILL_BUFF_TARGET', 'ITEM_BUFF_TARGET', 'ITEM_BUFF_TIMING') "
                        + "and num_value is null",
                Integer.class)).as("增减益行的作用对象 / 时点只是码值，num_value 必须为空").isEqualTo(6);

        // （D44-a，契约 §36.2）：天赋 / 技能类型 + 消耗点数类型 + 自带能力类型（10 条新码值）。
        // 类型项的 num_value 就是该类型允许的最高等级（应用层校验第 51 条），所以这里连数值一起钉住；
        // POINT_TYPE / ABILITY_TYPE 只是码值，num_value 必须为空（别把"上限"语义串到它们身上）。
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'TALENT_TYPE' order by sort_no",
                String.class)).containsExactly("通用", "战斗");
        assertThat(jdbc.queryForObject(
                "select num_value from public.t_dict_item "
                        + "where dict_type = 'TALENT_TYPE' and item_code = 'GENERAL'",
                BigDecimal.class)).as("通用天赋最高 5 级").isEqualByComparingTo("5");
        assertThat(jdbc.queryForObject(
                "select num_value from public.t_dict_item "
                        + "where dict_type = 'TALENT_TYPE' and item_code = 'COMBAT'",
                BigDecimal.class)).as("战斗天赋最高 3 级").isEqualByComparingTo("3");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'SKILL_TYPE' order by sort_no",
                String.class)).containsExactly("主动", "被动");
        assertThat(jdbc.queryForObject(
                "select num_value from public.t_dict_item "
                        + "where dict_type = 'SKILL_TYPE' and item_code = 'ACTIVE'",
                BigDecimal.class)).as("主动技能最高 5 级").isEqualByComparingTo("5");
        assertThat(jdbc.queryForObject(
                "select num_value from public.t_dict_item "
                        + "where dict_type = 'SKILL_TYPE' and item_code = 'PASSIVE'",
                BigDecimal.class)).as("被动技能最高 3 级").isEqualByComparingTo("3");

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'POINT_TYPE' order by sort_no",
                String.class)).containsExactly("职业点", "心灵点");
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_dict_item "
                        + "where dict_type = 'POINT_TYPE' and num_value is null",
                Integer.class)).as("消耗点数类型没有等级上限语义，num_value 必须为空").isEqualTo(2);

        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'ABILITY_TYPE' order by sort_no",
                String.class)).containsExactly("天赋", "技能");

        // （D44-b，契约 §37.2）：能力来源三态——刷新同步只自动失效 RACE / PROFESSION 行
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'ABILITY_SOURCE' order by sort_no",
                String.class)).containsExactly("种族自带", "职业自带", "手动授予");
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_dict_item "
                        + "where dict_type = 'ABILITY_SOURCE' and num_value is null",
                Integer.class)).as("能力来源只是码值，没有等级上限语义，num_value 必须为空").isEqualTo(3);

        // （D168 / 批次 151）：战斗结果 / 参战状态两个字典已删；增益来源字典保留（角色状态 source_type 仍用 SKILL / ITEM）。
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'BATTLE_BUFF_SOURCE' order by sort_no",
                String.class)).containsExactly("技能", "物品");
        // （D56，契约 §41.2）：角色状态行的两态；只是码值，num_value 必须为空
        assertThat(jdbc.queryForList(
                "select item_label from public.t_dict_item where dict_type = 'CHARACTER_STATE_STATUS' order by sort_no",
                String.class)).containsExactly("生效中", "已失效");
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_dict_item where dict_type = 'CHARACTER_STATE_STATUS'"
                        + " and num_value is null",
                Integer.class)).as("角色状态状态只是码值，num_value 必须为空").isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_dict_item where dict_type = 'BATTLE_BUFF_SOURCE' "
                        + "and num_value is null",
                Integer.class)).as("增益来源只是码值，num_value 必须为空").isEqualTo(2);

        Integer n = jdbc.queryForObject(
                "select count(*) from public.t_dict_item where dict_type in "
                        + "('USER_TYPE', 'USER_STATUS', 'GENDER', 'SCENARIO_STATUS', 'CHAPTER_STATUS',"
                        + " 'BOOKSHELF_STATUS', 'SHELF_SCENARIO_STATUS', 'CAMPAIGN_STATUS',"
                        + " 'CAMPAIGN_MEMBER_STATUS', 'SESSION_STATUS', 'ATTENDANCE_STATUS',"
                        + " 'SHARE_STATUS', 'CHARACTER_STATUS', 'CHARACTER_KIND', 'ITEM_TYPE',"
                        + " 'ARMOR_PART', 'EQUIP_SLOT', 'ENABLE_STATUS', 'HOLD_STATUS',"
                        + " 'TALENT_HOLD_STATUS', 'SKILL_HOLD_STATUS', 'CAMPAIGN_CHARACTER_STATUS',"
                        + " 'MAP_TYPE', 'MAP_CELL_TYPE', 'MAP_BUILDING_STATUS', 'ATTR_OWNER_TYPE', 'MAP_ATTR',"
                        + " 'BUILDING_STATUS', 'POSITION_STATUS', 'CAMPAIGN_COMBAT_STATUS',"
                        + " 'CHAR_ATTR', 'OPERATION_ACTION',"
                        + " 'TRADE_TYPE', 'TRADE_STATUS', 'TRADE_DIRECTION',"
                        + " 'TALENT_TYPE', 'SKILL_TYPE', 'POINT_TYPE', 'ABILITY_TYPE',"
                        + " 'ABILITY_SOURCE', 'BATTLE_BUFF_SOURCE',"
                        + " 'CHARACTER_STATE_STATUS', 'WORLDVIEW_STATUS',"
                        + " 'CHARACTER_SHARE_STATUS',"
                        + " 'AI_DECISION_STATUS', 'AI_ACTION_TYPE', 'AI_REVIEW_SCOPE', 'AI_NARRATIVE_STATUS',"
                        + " 'HAND_HOLD_MODE', 'CAMPAIGN_ACTION_TYPE', 'ABILITY_GRANT_STATUS',"
                        // （D92，契约 §69.2）：禁用清单的三类定义
                        // （D74，契约 §70.2）：增减益的三组字典类型——**加进白名单这一步不能漏**，
                        // 漏了的表现是「期望改了、实际数还是旧值」，因为下面这条 SQL 是 dict_type in (白名单)
                        // 而不是 select count(*) from t_dict_item（后者会把测试自己插的脏行也数进去）。
                        // （批次 81，契约 §78.1）：技能 / 物品增减益行的三组字典（SKILL_BUFF_TARGET /
                        // ITEM_BUFF_TARGET / ITEM_BUFF_TIMING，共 6 条码值）。
                        + " 'FORBIDDEN_TYPE', 'BUFF_CATEGORY', 'BUFF_EFFECT_TARGET', 'CAMPAIGN_BUFF_TARGET',"
                        + " 'SKILL_BUFF_TARGET', 'ITEM_BUFF_TARGET', 'ITEM_BUFF_TIMING',"
                        // （批次 90，契约 §87 / D112）：MCP OAuth 2.1 的 6 组字典
                        // （OAUTH_CLIENT_STATUS / OAUTH_CLIENT_SOURCE / OAUTH_AUTHORIZATION_STATUS /
                        //   OAUTH_TOKEN_TYPE / OAUTH_TOKEN_STATUS / OAUTH_CONSENT_ACTION，共 14 条码值）。
                        // ⚠️ 加进白名单这一步不能漏：下面的 SQL 是 `dict_type in (…)` 而不是全表计数，
                        // 漏了的表现是「期望改了、实际数还是 204」。
                        + " 'OAUTH_CLIENT_STATUS', 'OAUTH_CLIENT_SOURCE', 'OAUTH_AUTHORIZATION_STATUS',"
                        + " 'OAUTH_TOKEN_TYPE', 'OAUTH_TOKEN_STATUS', 'OAUTH_CONSENT_ACTION',"
                        // （D150 / 批次 146，契约 §138）：角色事件身份 ACTOR / AFFECTED 两组共 2 条码值。
                        // ⚠️ 加进白名单这一步同样不能漏——下面的 SQL 是 dict_type in (…)，漏了的表现是
                        // 「期望 224、实际仍是 222」。
                        // AI 中心配置 / 内容创作人格（PERSONA_STATUS：ENABLED / DISABLED / DELETED，共 3 条码值）
                        + " 'CAMPAIGN_EVENT_ROLE', 'PERSONA_STATUS', 'AI_ACTION_CALL_STATUS')",
                Integer.class);
        // ：ATTR_OWNER_TYPE +2（CHARACTER / ITEM）+ 新字典 CHAR_ATTR 5 → 96 + 7 = 103
        // ：新字典 OPERATION_ACTION +1 → 104
        // ：OPERATION_ACTION 再加 1 个码值（WAREHOUSE_CAPACITY_ADJUST）→ 105
        // ：ITEM_TYPE 加 CURRENCY 1 + 新字典 TRADE_TYPE 3 / TRADE_STATUS 3 / TRADE_DIRECTION 2 → 114
        // ：ATTR_OWNER_TYPE 加 TALENT / SKILL 2 + 新字典 TALENT_TYPE 2 / SKILL_TYPE 2 /
        //          POINT_TYPE 2 / ABILITY_TYPE 2 → 124
        // ：新字典 ABILITY_SOURCE 3（RACE / PROFESSION / MANUAL）→ 127
        // ：OPERATION_ACTION 再加 3 个码值 + 新字典 BATTLE_RESULT 4 / BATTLE_BUFF_SOURCE 2 /
        //          BATTLE_PARTICIPANT_STATUS 2 → 127 + 11 = 138
        // （D53，契约 §39.2）：BATTLE_ACTION_TYPE +2 / OPERATION_ACTION +2 → 138 + 4 = 142
        // （D56，契约 §41.2）：新字典 CHARACTER_STATE_STATUS 2 → 142 + 2 = 144
        // （D31，契约 §42.2）：新字典 WORLDVIEW_STATUS 2 → 144 + 2 = 146
        // （D61，契约 §43.2）：新字典 CHARACTER_SHARE_STATUS 3 → 146 + 3 = 149
        // （D28，契约 §46.5）：新字典 AI_DECISION_STATUS 8 / AI_ACTION_TYPE 6 /
        //          AI_REVIEW_SCOPE 2 / AI_NARRATIVE_STATUS 2（+18）+ OPERATION_ACTION 加 AI_DECISION_REVIEW 1
        //          → 149 + 18 + 1 = 168
        // （契约 §49.2）：新字典 HAND_HOLD_MODE 2（ONE_HAND / TWO_HAND）→ 168 + 2 = 170
        //          （类型数 52 → 53；实现期订正：§49.6 初稿误写「168 → 169」，按 2 条码值的真实值取 170）
        // （契约 §54.2）：BATTLE_ACTION_TYPE 追加 SAY 1 个码值 → 170 + 1 = 171（类型数仍 53）
    // （契约 §55.3）：BATTLE_ACTION_TYPE 追加 END_TURN 1 个码值 → 171 + 1 = 172（类型数仍 53）
    // （契约 §57.2）：新增字典 CAMPAIGN_ACTION_TYPE 7 个码值 → 172 + 7 = 179（类型数 53 → 54）
    // 契约 §68.2（技能 / 天赋归属与商城）：TRADE_TYPE 加 SKILL_BUY / TALENT_BUY 2 个码值 +
    //          新字典 ABILITY_GRANT_STATUS 2（PENDING / GRANTED）→ 179 + 4 = 183（类型数 54 → 55）
    // （D92，契约 §69.2）：新字典 FORBIDDEN_TYPE 3 个码值（SKILL 技能 / TALENT 天赋 / ITEM 物品）
    //          → 183 + 3 = 186（类型数 55 → 56）
    // （D74，契约 §70.2）：新字典 BUFF_CATEGORY 2（BUFF / DEBUFF）+ BUFF_EFFECT_TARGET 6
    //          + CAMPAIGN_BUFF_TARGET 2 → 186 + 10 = 196（类型数 56 → 59）
    // （批次 81，契约 §78.1）：新字典 SKILL_BUFF_TARGET 2（SELF / CAST_TARGET）+
    //          ITEM_BUFF_TARGET 2（SELF / USE_TARGET）+ ITEM_BUFF_TIMING 2（HOLD / USE）
    //          → 196 + 6 = 202（类型数 59 → 62）
    // （批次 84，契约 §81.2）：OPERATION_ACTION 追加 CHAR_LEVEL_UP / CHAR_ATTR_ALLOCATE 2 个码值
    //          → 202 + 2 = 204（类型数仍 62）
    // （批次 90，契约 §87 / D112，MCP OAuth 2.1）：新增 6 组字典共 14 个码值
    //          OAUTH_CLIENT_STATUS 2（ENABLED / DISABLED）+ OAUTH_CLIENT_SOURCE 2（DYNAMIC / MANUAL）
    //          + OAUTH_AUTHORIZATION_STATUS 2（ACTIVE / REVOKED）+ OAUTH_TOKEN_TYPE 2（ACCESS / REFRESH）
    //          + OAUTH_TOKEN_STATUS 2（ACTIVE / REVOKED）+ OAUTH_CONSENT_ACTION 4
    //          （GRANT / USER_REVOKE / ADMIN_REVOKE / CLIENT_DISABLED）
    //          → 204 + 14 = 218（类型数 62 → 68）
    // （D158 / 批次 134）：MAP_CELL_TYPE 由 5 个码值改为 8 个（废止 FLOOR / WALL，
    //          新增 GRASS / SOIL / STONE / WOOD / SWAMP，标签与顺序见上面的逐项断言）
    //          → 218 + 3 = 221（类型数仍 68）
    // （D162，契约 §132）：CHARACTER_KIND 追加 FIXED_BUILDING 1 个码值 → 221 + 1 = 222（类型数仍 68）。
    // （D150 / 批次 146，契约 §138）：新字典 CAMPAIGN_EVENT_ROLE 2 个码值（ACTOR 发起 / AFFECTED 被波及）
    //          → 222 + 2 = 224（类型数 71 → 72，与本批 dictTypes.generated.ts 的 72 个类型一致）。
    // （D167 / 批次 148，契约 §140.4）：OPERATION_ACTION 追加 CHAR_VISION_SHARE 1 个码值 → 224 + 1 = 225。
    // （D168 / 批次 151）：删 4 个战斗字典类型 15 个码值 + OPERATION_ACTION 的 BATTLE_EXP_GRANT 1 个码值 → 225 - 16 = 209。
    // （D182 / 批次 166，用户 2026-12-13）：CAMPAIGN_STATUS 追加 PAUSED（暂停中）1 个码值 → 209 + 1 = 210。
    // （D183 / 契约 §158）：CAMPAIGN_ACTION_TYPE 追加 GIVE_ITEM / EXPLORE 2 个码值 → 210 + 2 = 212。
    // （2026-12-18 用户追加雪地格类型）：MAP_CELL_TYPE 追加 SNOW 1 个码值 → 212 + 1 = 213（类型数仍 72）。
    // 人格状态 PERSONA_STATUS 3 个码值 → 213 + 3 = 216。
    // （决策协议 v2.0 第二步）：AI_ACTION_CALL_STATUS 5 个码值（REQUESTING / REJECTED / EXECUTED / FAILED / ABANDONED）→ 216 + 5 = 221。
    assertThat(n).isEqualTo(221);
    }

    /**
     * 种子是「初始化」不是「同步」：库里已有的值，重跑 schema.sql **不许覆盖**。
     *
     * 这条盯的是真实风险——等字典管理界面做出来，管理员改过的叫法
     * 不能在下次重启时被种子数据冲回去。
     * 如果哪天有人把种子改成 MERGE / upsert，这条会立刻变红。
     */
    @Test
    void seedDoesNotOverwriteChangedLabel() {
        final String update = "update public.t_dict_item set item_label = ? "
                + "where dict_type = 'GENDER' and item_code = 'U'";
        try {
            jdbc.update(update, "保密");

            new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(dataSource);

            String label = jdbc.queryForObject(
                    "select item_label from public.t_dict_item "
                            + "where dict_type = 'GENDER' and item_code = 'U'",
                    String.class);
            assertThat(label).isEqualTo("保密");
        } finally {
            jdbc.update(update, "未指定");
        }
    }

    /** 种子重跑不许长出重复行。 */
    @Test
    void seedDoesNotDuplicateOnRestart() {
        Integer before = jdbc.queryForObject("select count(*) from public.t_dict_item", Integer.class);

        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(dataSource);

        Integer after = jdbc.queryForObject("select count(*) from public.t_dict_item", Integer.class);
        assertThat(after).isEqualTo(before);
    }

    // ---------------- T_SCENARIO 剧本 / T_CHAPTER 章节 ----------------

    private boolean tableExists(String table) {
        Integer n = jdbc.queryForObject(
                "select count(*) from information_schema.tables "
                        + "where table_schema = 'PUBLIC' and table_name = ?",
                Integer.class, table);
        return n != null && n == 1;
    }

    private boolean columnExists(String table, String column) {
        Integer n = jdbc.queryForObject(
                "select count(*) from information_schema.columns "
                        + "where table_name = ? and column_name = ?",
                Integer.class, table, column);
        return n != null && n == 1;
    }

    private List<String> columnRemarks(String table) {
        return jdbc.queryForList(
                "select remarks from information_schema.columns "
                        + "where table_name = ? order by ordinal_position",
                String.class, table);
    }

    @Test
    void scenarioAndChapterTablesAreCreatedByStartupScript() {
        assertThat(tableExists("T_SCENARIO")).isTrue();
        assertThat(tableExists("T_CHAPTER")).isTrue();
    }

    @Test
    void scenarioAndChapterChineseCommentsLandedVerbatim() {
        assertThat(columnRemarks("T_SCENARIO")).containsExactly(
                "剧本ID",
                "剧本名",
                "剧本简介",
                // （契约 §2.1）：封面列（列顺序在 scenario_summary 之后、worldview_id 之前）
                "剧本封面图片地址（可空；为空表示用默认封面，读取时由服务端补默认图地址）",
                // （D31，契约 §42.2）：T_SCENARIO +1 列 worldview_id
                "挂载的世界观（可空；存世界观的 worldview_id。首次发布时锁死，回退草稿也不解冻）",
                "创建人（存用户表里的 user_id）",
                "状态：草稿 / 已发布 / 已归档（取字典 SCENARIO_STATUS）",
                "创建时间",
                "最后修改时间",
                "备用字段1（用途待定）",
                "备用字段2（用途待定）",
                "备用字段3（用途待定）");

        assertThat(columnRemarks("T_CHAPTER")).containsExactly(
                "章节ID",
                "所属剧本（存剧本的 scenario_id）",
                "章节序号",
                "章节名",
                "章节内容",
                "创建人（存用户表里的 user_id）",
                "状态：草稿 / 已发布（取字典 CHAPTER_STATUS）",
                "创建时间",
                "最后修改时间",
                "备用字段1（用途待定）",
                "备用字段2（用途待定）",
                "备用字段3（用途待定）");

        assertThat(jdbc.queryForObject(
                "select remarks from information_schema.tables where table_name = 'T_SCENARIO'", String.class))
                .isEqualTo("剧本（多个章节构成一个剧本）");
        assertThat(jdbc.queryForObject(
                "select remarks from information_schema.tables where table_name = 'T_CHAPTER'", String.class))
                .isEqualTo("章节（属于某个剧本）");
    }

    @Test
    void chapterNoCannotRepeatWithinOneScenario() {
        insertChapter("it-c-1", "it-sc-1", 1, "第一章");

        assertThatThrownBy(() -> insertChapter("it-c-2", "it-sc-1", 1, "又一个第一章"))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("delete from public.t_chapter where scenario_id = ?", "it-sc-1");
    }

    /** 反过来的守卫：**不同**剧本当然可以有相同的章节序号，别把约束加过头。 */
    @Test
    void sameChapterNoInDifferentScenariosIsAllowed() {
        insertChapter("it-c-3", "it-sc-a", 1, "第一章");
        insertChapter("it-c-4", "it-sc-b", 1, "第一章");

        Integer n = jdbc.queryForObject(
                "select count(*) from public.t_chapter "
                        + "where chapter_no = 1 and scenario_id in ('it-sc-a', 'it-sc-b')",
                Integer.class);
        assertThat(n).isEqualTo(2);

        jdbc.update("delete from public.t_chapter where scenario_id in ('it-sc-a', 'it-sc-b')");
    }

    /**
     * 章节内容长度实测：正好 20000 能存，20001 被数据库拦下。
     * 这条防的是「超长被静默截断」——截断不报错，只会悄悄丢内容，最难发现。
     */
    @Test
    void chapterContentAccepts20000AndRejectsOverflow() {
        jdbc.update("insert into public.t_chapter "
                        + "(chapter_id, scenario_id, chapter_no, chapter_name, chapter_content) "
                        + "values ('it-c-len', 'it-sc-len', 1, '长度测试', ?)",
                "字".repeat(20000));

        Integer stored = jdbc.queryForObject(
                "select length(chapter_content) from public.t_chapter where chapter_id = 'it-c-len'",
                Integer.class);
        assertThat(stored).isEqualTo(20000);

        assertThatThrownBy(() -> jdbc.update(
                "insert into public.t_chapter "
                        + "(chapter_id, scenario_id, chapter_no, chapter_name, chapter_content) "
                        + "values ('it-c-len2', 'it-sc-len', 2, '超长测试', ?)",
                "字".repeat(20001)))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("delete from public.t_chapter where scenario_id = ?", "it-sc-len");
    }

    private void insertChapter(String id, String scenarioId, int no, String name) {
        jdbc.update("insert into public.t_chapter "
                        + "(chapter_id, scenario_id, chapter_no, chapter_name, status) "
                        + "values (?, ?, ?, ?, 'DRAFT')",
                id, scenarioId, no, name);
    }

    // ---------------- T_BOOKSHELF 书架 / T_BOOKSHELF_SCENARIO 书架上的剧本 ----------------

    @Test
    void bookshelfTablesAreCreatedByStartupScript() {
        assertThat(tableExists("T_BOOKSHELF")).isTrue();
        assertThat(tableExists("T_BOOKSHELF_SCENARIO")).isTrue();
    }

    @Test
    void bookshelfChineseCommentsLandedVerbatim() {
        assertThat(columnRemarks("T_BOOKSHELF")).containsExactly(
                "书架ID",
                "所属店家（存用户表的 user_id，该用户 user_type = SHOP）",
                "书架名，如「本店恐怖本专区」",
                "状态：启用 / 停用（取字典 BOOKSHELF_STATUS）",
                "创建时间",
                "最后修改时间",
                "备用字段1（用途待定）",
                "备用字段2（用途待定）",
                "备用字段3（用途待定）");

        assertThat(columnRemarks("T_BOOKSHELF_SCENARIO")).containsExactly(
                "记录ID",
                "所属书架（存书架的 bookshelf_id）",
                "剧本（存剧本的 scenario_id）",
                "状态：上架 / 下架（取字典 SHELF_SCENARIO_STATUS）",
                "上架时间",
                "最后修改时间",
                "备用字段1（用途待定）",
                "备用字段2（用途待定）",
                "备用字段3（用途待定）");

        assertThat(jdbc.queryForObject(
                "select remarks from information_schema.tables where table_name = 'T_BOOKSHELF'",
                String.class)).isEqualTo("书架（一个店家可以有多个书架）");
        assertThat(jdbc.queryForObject(
                "select remarks from information_schema.tables where table_name = 'T_BOOKSHELF_SCENARIO'",
                String.class)).isEqualTo("书架上的剧本（书架与剧本的多对多关系）");
    }

    /** 一个店家可以有多个书架——别把约束加过头成「一个店家只能有一个书架」。 */
    @Test
    void oneShopCanHaveMultipleBookshelves() {
        insertBookshelf("it-bs-1", "it-shop-1", "恐怖本专区");
        insertBookshelf("it-bs-2", "it-shop-1", "欢乐本专区");

        Integer n = jdbc.queryForObject(
                "select count(*) from public.t_bookshelf where shop_id = ?", Integer.class, "it-shop-1");
        assertThat(n).isEqualTo(2);

        jdbc.update("delete from public.t_bookshelf where shop_id = ?", "it-shop-1");
    }

    @Test
    void sameScenarioCannotSitTwiceOnOneShelf() {
        insertShelfScenario("it-bss-1", "it-bs-x", "it-sc-x");

        assertThatThrownBy(() -> insertShelfScenario("it-bss-2", "it-bs-x", "it-sc-x"))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("delete from public.t_bookshelf_scenario where bookshelf_id = ?", "it-bs-x");
    }

    /** 反过来的守卫：同一个剧本可以同时摆在**不同**书架上（多对多的另一半）。 */
    @Test
    void sameScenarioCanSitOnDifferentShelves() {
        insertShelfScenario("it-bss-3", "it-bs-p", "it-sc-y");
        insertShelfScenario("it-bss-4", "it-bs-q", "it-sc-y");

        Integer n = jdbc.queryForObject(
                "select count(*) from public.t_bookshelf_scenario "
                        + "where scenario_id = ? and bookshelf_id in ('it-bs-p', 'it-bs-q')",
                Integer.class, "it-sc-y");
        assertThat(n).isEqualTo(2);

        jdbc.update("delete from public.t_bookshelf_scenario where scenario_id = ?", "it-sc-y");
    }

    private void insertBookshelf(String id, String shopId, String name) {
        jdbc.update("insert into public.t_bookshelf "
                        + "(bookshelf_id, shop_id, bookshelf_name, status) values (?, ?, ?, 'ENABLED')",
                id, shopId, name);
    }

    private void insertShelfScenario(String id, String bookshelfId, String scenarioId) {
        jdbc.update("insert into public.t_bookshelf_scenario "
                        + "(bookshelf_scenario_id, bookshelf_id, scenario_id, status) "
                        + "values (?, ?, ?, 'SHELVED')",
                id, bookshelfId, scenarioId);
    }

    // ---------------- T_CAMPAIGN 战役 ----------------

    @Test
    void campaignTableIsCreatedByStartupScript() {
        assertThat(tableExists("T_CAMPAIGN")).isTrue();
    }

    @Test
    void campaignChineseCommentsLandedVerbatim() {
        assertThat(columnRemarks("T_CAMPAIGN")).containsExactly(
                "战役ID",
                "战役名",
                "所属店家（存用户表的 user_id，该用户 user_type = SHOP）",
                "使用的剧本（存剧本的 scenario_id）",
                "状态：筹备中 / 进行中 / 暂停中 / 已完结 / 已取消（取字典 CAMPAIGN_STATUS）",
                "开团日期",
                "结团日期（未结团留空）",
                "计划人数上限",
                "战役简介",
                "本战役最新进度章节序号（1 起）",
                "当前回合序号（从 1 起；契约 §57 起回合是战役层机制，无论有没有进行中的战斗都照样轮流、照样结束回合——这是回合号的唯一真源）",
                "战役层掷骰种子（建战役时生成；攻击 / 技能命中的骰值一律用它，重复同种子得同串骰值）",
                "创建时间",
                "最后修改时间",
                "备用字段1（用途待定）",
                "备用字段2（用途待定）",
                "备用字段3（用途待定）");

        assertThat(jdbc.queryForObject(
                "select remarks from information_schema.tables where table_name = 'T_CAMPAIGN'",
                String.class)).isEqualTo("战役（必须挂在店家名下，一个店家可持有多个）");
    }

    /**
     * （契约 §64.2 / ⑦）：`T_CAMPAIGN.current_chapter_no` 是**非空 + 默认 1 的整型**。
     *
     * 这一列是本批唯一一处「ctdutil 表达不了、走 `manual/constraints.sql` 逃生口」的约束，
     * 所以必须在这里证明那两条 `alter table` **真的被执行了**（生成器把它并进 schema.sql 只是必要条件，
     * 真正生效要读 `information_schema`）。三条断言各有分工：
     * 1. 类型：整型（不是 varchar / bigint）；
     * 2. `IS_NULLABLE = NO`：非空——否则「进度未知」会以 NULL 混进来；
     * 3. `COLUMN_DEFAULT = 1`：默认 1——本仓大量夹具直接 `insert into t_campaign (...)` 不带这一列，
     *    没有默认值它们会撞非空约束；同时它保证「开团没写这一列时」进度是 1 而不是空。
     *
     * 位置（`summary` 之后、`round_no` 之前）不在这里断言：`columnRemarks` 是按
     * `ordinal_position` 顺序比对的，上面那条逐列注释用例已经把它钉住了。
     */
    @Test
    void batch64CampaignCurrentChapterColumnIsIntNotNullDefaultOne() {
        Map<String, Object> meta = jdbc.queryForMap(
                "select data_type, is_nullable, column_default from information_schema.columns "
                        + "where table_name = 'T_CAMPAIGN' and column_name = 'CURRENT_CHAPTER_NO'");
        assertThat(meta.get("DATA_TYPE")).as("current_chapter_no 应是整型").isEqualTo("INTEGER");
        assertThat(meta.get("IS_NULLABLE")).as("current_chapter_no 应非空（契约 §64.2）").isEqualTo("NO");
        assertThat(String.valueOf(meta.get("COLUMN_DEFAULT"))).as("current_chapter_no 默认 1")
                .isEqualTo("1");
    }

    /** 一个店家可以持有多个战役——别把约束加过头。 */
    @Test
    void oneShopCanHoldMultipleCampaigns() {
        insertCampaign("it-cp-c", "it-cp-shop-9", "it-cp-sc-p");
        insertCampaign("it-cp-d", "it-cp-shop-9", "it-cp-sc-q");

        Integer n = jdbc.queryForObject(
                "select count(*) from public.t_campaign where shop_id = ?",
                Integer.class, "it-cp-shop-9");
        assertThat(n).isEqualTo(2);

        jdbc.update("delete from public.t_campaign where shop_id = ?", "it-cp-shop-9");
    }

    /** 同一个剧本可以被很多家店反复开团——战役表上不该有 scenario_id 的唯一约束。 */
    @Test
    void sameScenarioCanBeRunByManyCampaigns() {
        insertCampaign("it-cp-a", "it-cp-shop-1", "it-cp-sc-x");
        insertCampaign("it-cp-b", "it-cp-shop-2", "it-cp-sc-x");

        Integer n = jdbc.queryForObject(
                "select count(*) from public.t_campaign where scenario_id = ?",
                Integer.class, "it-cp-sc-x");
        assertThat(n).isEqualTo(2);

        jdbc.update("delete from public.t_campaign where scenario_id = ?", "it-cp-sc-x");
    }

    /**
     * 进度改成「看最新场次」之后（明确口径），战役表里**不该再有** current_chapter_id——
     * 留着它同一件事就有两个来源，正是选这个方案要避免的。
     * 这条既验证新路径能查，也防止那一列偷偷长回来。
     *
     * ⚠️ （契约 §64.2）加了 **`current_chapter_no`**（序号），与这条**不冲突**：
     * 被判"不该长回来"的是旧的 `current_chapter_id`（章节主键副本，与场次的
     * `progress_chapter_id` 争同一个真源）；`current_chapter_no` 是「当前进度是第几章」的
     * 当前值，用户要求「不结束场次也能推进章节」之后它成了唯一可写进度，属于新事实而不是旧副本。
     */
    @Test
    void campaignProgressIsDerivedFromLatestSession() {
        Integer legacyColumn = jdbc.queryForObject(
                "select count(*) from information_schema.columns "
                        + "where table_name = 'T_CAMPAIGN' and column_name = 'CURRENT_CHAPTER_ID'",
                Integer.class);
        assertThat(legacyColumn).as("战役表不该再有 current_chapter_id").isZero();

        jdbc.update("insert into public.t_scenario (scenario_id, scenario_name, status) "
                + "values ('it-cp-sc', '进度测试剧本', 'PUBLISHED')");
        insertChapter("it-cp-ch1", "it-cp-sc", 1, "第一章");
        insertChapter("it-cp-ch2", "it-cp-sc", 2, "第二章");
        insertCampaign("it-cp-1", "it-cp-shop", "it-cp-sc");

        insertSession("it-s-1", "it-cp-1", 1, "it-cp-ch1", "FINISHED");
        insertSession("it-s-2", "it-cp-1", 2, "it-cp-ch2", "FINISHED");

        // 「当前进度」= 这个战役里场次号最大的那一场的 progress_chapter_id
        assertThat(jdbc.queryForObject(
                "select c.chapter_name from public.t_session s "
                        + "join public.t_chapter c on c.chapter_id = s.progress_chapter_id "
                        + "where s.campaign_id = 'it-cp-1' "
                        + "order by s.session_no desc limit 1",
                String.class)).isEqualTo("第二章");

        jdbc.update("delete from public.t_session where campaign_id = 'it-cp-1'");
        jdbc.update("delete from public.t_campaign where campaign_id = 'it-cp-1'");
        jdbc.update("delete from public.t_chapter where scenario_id = 'it-cp-sc'");
        jdbc.update("delete from public.t_scenario where scenario_id = 'it-cp-sc'");
    }

    private void insertCampaign(String id, String shopId, String scenarioId) {
        jdbc.update("insert into public.t_campaign "
                        + "(campaign_id, campaign_name, shop_id, scenario_id, status) "
                        + "values (?, '测试战役', ?, ?, 'PREPARING')",
                id, shopId, scenarioId);
    }

    // ---------------- T_SESSION 场次 ----------------

    @Test
    void sessionTableIsCreatedByStartupScript() {
        assertThat(tableExists("T_SESSION")).isTrue();
    }

    @Test
    void sessionChineseCommentsLandedVerbatim() {
        assertThat(columnRemarks("T_SESSION")).containsExactly(
                "场次ID",
                "所属战役（存战役的 campaign_id）",
                "本战役的第几场",
                "本场结束时跑到哪一章（存章节的 chapter_id；未推进留空）——进度的唯一真源",
                "计划开始时间",
                "计划结束时间",
                "实际开始时间（未开团留空）",
                "实际结束时间（未结束留空）",
                "状态：计划中 / 已结束 / 已取消（取字典 SESSION_STATUS）",
                "本场纪要：这一场发生了什么",
                "创建时间",
                "最后修改时间",
                "备用字段1（用途待定）",
                "备用字段2（用途待定）",
                "备用字段3（用途待定）");

        assertThat(jdbc.queryForObject(
                "select remarks from information_schema.tables where table_name = 'T_SESSION'",
                String.class)).isEqualTo("场次（一次实际开团）");
    }

    @Test
    void sessionNoCannotRepeatWithinOneCampaign() {
        insertSession("it-s-a", "it-s-cp", 1, null, "PLANNED");

        assertThatThrownBy(() -> insertSession("it-s-b", "it-s-cp", 1, null, "PLANNED"))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("delete from public.t_session where campaign_id = ?", "it-s-cp");
    }

    /** 反过来的守卫：不同战役当然可以都有「第 1 场」。 */
    @Test
    void sameSessionNoInDifferentCampaignsIsAllowed() {
        insertSession("it-s-c", "it-s-cp1", 1, null, "PLANNED");
        insertSession("it-s-d", "it-s-cp2", 1, null, "PLANNED");

        Integer n = jdbc.queryForObject(
                "select count(*) from public.t_session "
                        + "where session_no = 1 and campaign_id in ('it-s-cp1', 'it-s-cp2')",
                Integer.class);
        assertThat(n).isEqualTo(2);

        jdbc.update("delete from public.t_session where campaign_id in ('it-s-cp1', 'it-s-cp2')");
    }

    private void insertSession(String id, String campaignId, int no, String chapterId, String status) {
        jdbc.update("insert into public.t_session "
                        + "(session_id, campaign_id, session_no, progress_chapter_id, status) "
                        + "values (?, ?, ?, ?, ?)",
                id, campaignId, no, chapterId, status);
    }

    // ---------------- T_SESSION_ATTENDANCE 出勤 ----------------

    @Test
    void attendanceTableIsCreatedByStartupScript() {
        assertThat(tableExists("T_SESSION_ATTENDANCE")).isTrue();
    }

    @Test
    void attendanceChineseCommentsLandedVerbatim() {
        assertThat(columnRemarks("T_SESSION_ATTENDANCE")).containsExactly(
                "出勤记录ID",
                "所属场次（存场次的 session_id）",
                "玩家（存用户表的 user_id）",
                "出勤状态：到场 / 迟到 / 缺席 / 请假（取字典 ATTENDANCE_STATUS）",
                "创建时间",
                "最后修改时间",
                "备用字段1（用途待定）",
                "备用字段2（用途待定）",
                "备用字段3（用途待定）");

        assertThat(jdbc.queryForObject(
                "select remarks from information_schema.tables where table_name = 'T_SESSION_ATTENDANCE'",
                String.class)).isEqualTo("出勤（场次 × 玩家）");
    }

    @Test
    void samePlayerCannotBeMarkedTwiceInOneSession() {
        insertAttendance("it-at-1", "it-at-s", "it-at-u");

        assertThatThrownBy(() -> insertAttendance("it-at-2", "it-at-s", "it-at-u"))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("delete from public.t_session_attendance where session_id = ?", "it-at-s");
    }

    /** 反过来的守卫：同一个玩家当然可以出现在不同场次的出勤里。 */
    @Test
    void samePlayerCanAttendDifferentSessions() {
        insertAttendance("it-at-3", "it-at-s1", "it-at-u9");
        insertAttendance("it-at-4", "it-at-s2", "it-at-u9");

        Integer n = jdbc.queryForObject(
                "select count(*) from public.t_session_attendance "
                        + "where user_id = ? and session_id in ('it-at-s1', 'it-at-s2')",
                Integer.class, "it-at-u9");
        assertThat(n).isEqualTo(2);

        jdbc.update("delete from public.t_session_attendance where user_id = ?", "it-at-u9");
    }

    private void insertAttendance(String id, String sessionId, String userId) {
        jdbc.update("insert into public.t_session_attendance "
                        + "(attendance_id, session_id, user_id, status) values (?, ?, ?, 'PRESENT')",
                id, sessionId, userId);
    }

    // ---------------- T_SCENARIO_SHARE 剧本分享 ----------------

    @Test
    void scenarioShareTableIsCreatedByStartupScript() {
        assertThat(tableExists("T_SCENARIO_SHARE")).isTrue();
    }

    @Test
    void scenarioShareChineseCommentsLandedVerbatim() {
        assertThat(columnRemarks("T_SCENARIO_SHARE")).containsExactly(
                "分享记录ID",
                "被分享的剧本（存剧本的 scenario_id）",
                "分享者（存用户表的 user_id，通常就是剧本作者）",
                "接收者（存用户表的 user_id；拿到后可上架到自己书架）",
                "状态：有效 / 已撤回（取字典 SHARE_STATUS）",
                "创建时间",
                "最后修改时间",
                "备用字段1（用途待定）",
                "备用字段2（用途待定）",
                "备用字段3（用途待定）");

        assertThat(jdbc.queryForObject(
                "select remarks from information_schema.tables where table_name = 'T_SCENARIO_SHARE'",
                String.class)).isEqualTo("剧本分享（作者把剧本授权给别的店家上架）");
    }

    @Test
    void sameScenarioCannotBeSharedTwiceToSameShop() {
        insertShare("it-sh-1", "it-sh-sc", "it-sh-from", "it-sh-to");

        assertThatThrownBy(() -> insertShare("it-sh-2", "it-sh-sc", "it-sh-from", "it-sh-to"))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("delete from public.t_scenario_share where scenario_id = ?", "it-sh-sc");
    }

    /** 反过来的守卫：同一个剧本可以分享给**不同**的店家。 */
    @Test
    void sameScenarioCanBeSharedToDifferentShops() {
        insertShare("it-sh-3", "it-sh-sc2", "it-sh-from", "it-sh-to1");
        insertShare("it-sh-4", "it-sh-sc2", "it-sh-from", "it-sh-to2");

        Integer n = jdbc.queryForObject(
                "select count(*) from public.t_scenario_share where scenario_id = ?",
                Integer.class, "it-sh-sc2");
        assertThat(n).isEqualTo(2);

        jdbc.update("delete from public.t_scenario_share where scenario_id = ?", "it-sh-sc2");
    }

    private void insertShare(String id, String scenarioId, String fromUser, String toUser) {
        jdbc.update("insert into public.t_scenario_share "
                        + "(share_id, scenario_id, from_user_id, to_user_id, status) "
                        + "values (?, ?, ?, ?, 'ACTIVE')",
                id, scenarioId, fromUser, toUser);
    }

    // ---------------- 索引冗余守卫 ----------------

    /**
     * T_DICT_ITEM 上不该有「同一组列」的两条索引。
     *
     * 背景：唯一约束原先写在 manual/constraints.sql，而设计源里还留着一条同列的普通索引
     * `(dict_type, item_code)`。两条索引列完全相同——唯一索引已经能替代普通索引做检索，
     * 多出来的那条只是白白拖慢写入。是个一直没被发现的既有冗余，随迁移一并清掉。
     * 这条守卫防止它再长回来。
     */
    @Test
    void dictTableHasNoRedundantIndexOnSameColumns() {
        List<String> indexes = jdbc.queryForList(
                "select index_name from information_schema.indexes where table_name = 'T_DICT_ITEM'",
                String.class);

        // 主键自带的索引 + (dict_type, item_code) 唯一索引，就这两条
        assertThat(indexes).hasSize(2);
        assertThat(indexes).anyMatch(n -> n.toUpperCase().contains("UQ_T_DICT_ITEM_TYPE_CODE"));
    }

    // ---------------- T_CAMPAIGN_MEMBER 战役成员 ----------------

    @Test
    void campaignMemberTableIsCreatedByStartupScript() {
        assertThat(tableExists("T_CAMPAIGN_MEMBER")).isTrue();
    }

    @Test
    void campaignMemberChineseCommentsLandedVerbatim() {
        assertThat(columnRemarks("T_CAMPAIGN_MEMBER")).containsExactly(
                "成员记录ID",
                "所属战役（存战役的 campaign_id）",
                "玩家（存用户表的 user_id）",
                "状态：在团 / 已退团（取字典 CAMPAIGN_MEMBER_STATUS）",
                "加入时间",
                "最后修改时间",
                "备用字段1（用途待定）",
                "备用字段2（用途待定）",
                "备用字段3（用途待定）");

        assertThat(jdbc.queryForObject(
                "select remarks from information_schema.tables where table_name = 'T_CAMPAIGN_MEMBER'",
                String.class)).isEqualTo("战役成员（只记玩家；主持人即店家，见 T_CAMPAIGN.shop_id）");
    }

    @Test
    void samePlayerCannotJoinOneCampaignTwice() {
        insertCampaignMember("it-cm-1", "it-cm-campaign", "it-cm-player");

        assertThatThrownBy(() -> insertCampaignMember("it-cm-2", "it-cm-campaign", "it-cm-player"))
                .isInstanceOf(DataIntegrityViolationException.class);

        // 换个玩家能进来——证明不是整张表被锁死
        insertCampaignMember("it-cm-3", "it-cm-campaign", "it-cm-player2");

        jdbc.update("delete from public.t_campaign_member where campaign_id = ?", "it-cm-campaign");
    }

    /** 反过来的守卫：同一个玩家可以参加多个战役。 */
    @Test
    void samePlayerCanJoinDifferentCampaigns() {
        insertCampaignMember("it-cm-4", "it-cm-ca", "it-cm-player9");
        insertCampaignMember("it-cm-5", "it-cm-cb", "it-cm-player9");

        Integer n = jdbc.queryForObject(
                "select count(*) from public.t_campaign_member "
                        + "where user_id = ? and campaign_id in ('it-cm-ca', 'it-cm-cb')",
                Integer.class, "it-cm-player9");
        assertThat(n).isEqualTo(2);

        jdbc.update("delete from public.t_campaign_member where user_id = ?", "it-cm-player9");
    }

    /**
     * 名单真的能查：一个战役里的玩家，能 join 出昵称来显示。
     * 这是这张表存在的唯一理由，所以要有一条端到端的断言。
     */
    @Test
    void campaignRosterJoinsBackToUserNickname() {
        jdbc.update("insert into public.t_user "
                + "(user_id, user_type, login_name, password_hash, nickname, status) "
                + "values ('it-cm-u1', 'PLAYER', 'it_cm_login', 'x', '张三', 'ACTIVE')");
        insertCampaignMember("it-cm-6", "it-cm-roster", "it-cm-u1");

        List<String> nicknames = jdbc.queryForList(
                "select u.nickname from public.t_campaign_member m "
                        + "join public.t_user u on u.user_id = m.user_id "
                        + "where m.campaign_id = ? and m.status = 'ACTIVE'",
                String.class, "it-cm-roster");
        assertThat(nicknames).containsExactly("张三");

        jdbc.update("delete from public.t_campaign_member where campaign_id = ?", "it-cm-roster");
        jdbc.update("delete from public.t_user where user_id = ?", "it-cm-u1");
    }

    private void insertCampaignMember(String id, String campaignId, String userId) {
        jdbc.update("insert into public.t_campaign_member "
                        + "(member_id, campaign_id, user_id, status) values (?, ?, ?, 'ACTIVE')",
                id, campaignId, userId);
    }

    // ---------------- T_CHARACTER 角色卡 ----------------

    private Map<String, Object> characterColumn(String name) {
        return jdbc.queryForMap(
                "select data_type, character_maximum_length, numeric_precision, numeric_scale, remarks "
                        + "from information_schema.columns where table_name = 'T_CHARACTER' and column_name = ?",
                name);
    }

    @Test
    void characterTableIsCreatedByStartupScript() {
        assertThat(tableExists("T_CHARACTER")).isTrue();
    }

    @Test
    void characterColumnTypesMatchDesign() {
        assertThat(number(characterColumn("CHARACTER_ID"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(32);
        assertThat(number(characterColumn("USER_ID"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(32);
        assertThat(number(characterColumn("CHARACTER_KIND"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(64);
        assertThat(number(characterColumn("SOURCE_CHARACTER_ID"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(32);
        assertThat(number(characterColumn("CHARACTER_NAME"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(200);
        assertThat(number(characterColumn("RACE_ID"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(32);
        assertThat(number(characterColumn("GENDER"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(64);
        assertThat(number(characterColumn("PROFESSION_ID"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(32);
        assertThat(number(characterColumn("BACKGROUND"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(2000);
        assertThat(number(characterColumn("PORTRAIT_URL"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(500);
        assertThat(number(characterColumn("PORTRAIT_LOW_URL"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(500);
        assertThat(number(characterColumn("PORTRAIT_DEAD_URL"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(500);
        assertThat(number(characterColumn("STATUS"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(64);
        assertThat(number(characterColumn("RESERVE_1"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(200);
        assertThat(number(characterColumn("RESERVE_2"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(200);
        assertThat(number(characterColumn("RESERVE_3"), "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(200);

        // 等级、经验、八种资源点（生命 / 精神 / 体力各有当前+上限，心灵 / 职业只有单值）、五项属性
        // 在设计源里全是「整型」
        for (String numeric : List.of(
                "LEVEL", "EXP", "PROFESSION_LEVEL", "PROFESSION_EXP",
                "HEALTH_POINT", "MAX_HEALTH_POINT", "SPIRIT_POINT", "MAX_SPIRIT_POINT",
                "MIND_POINT", "PROFESSION_POINT", "STAMINA_POINT", "MAX_STAMINA_POINT",
                "ACTION_POINT",
                "STRENGTH", "CONSTITUTION", "SPIRIT", "AGILITY", "CHARM", "ATTR_POINT")) {
            assertThat(characterColumn(numeric).get("DATA_TYPE"))
                    .as("%s 应为整型", numeric).isEqualTo("INTEGER");
        }

        assertThat(characterColumn("CREATED_AT").get("DATA_TYPE")).isEqualTo("TIMESTAMP");
        assertThat(characterColumn("UPDATED_AT").get("DATA_TYPE")).isEqualTo("TIMESTAMP");
    }

    @Test
    void characterChineseCommentsLandedVerbatim() {
        assertThat(columnRemarks("T_CHARACTER")).containsExactly(
                "角色卡ID",
                "卡主（存用户表的 user_id；玩家角色的卡主是玩家，NPC 的卡主是创建它的店家）",
                "角色类别：玩家角色 / NPC（取字典 CHARACTER_KIND）",
                "来源模板卡（固定物建筑实例用：从哪张模板卡复制而来；模板本身为空）",
                "角色名（姓名）",
                "种族（存种族表的 race_id）",
                "性别（取字典 GENDER）",
                "等级",
                "现有经验值",
                "职业（存职业表的 profession_id）",
                "职业等级",
                "职业现有经验值",
                "当前生命值（上限见 max_health_point）",
                "生命值上限",
                "当前精神值（与「精神属性 spirit」是两回事；上限见 max_spirit_point）",
                "精神值上限",
                "心灵点",
                "职业点",
                "当前体力点（上限见 max_stamina_point）",
                "体力点上限",
                "当前行动点（上限 = 等级÷10 + 职业等级÷10 + 1，推导值不建列；每战役回合推进时回满；空按上限读）",
                "力量属性",
                "体质属性",
                "精神属性（与「精神值 spirit_point」是两回事）",
                "敏捷属性",
                "魅力属性",
                "未分配属性点（角色等级每升 1 级 +5；加点时扣减。空按 0 读）",
                "角色介绍",
                "立绘图片地址",
                "残血立绘图片地址（生命值低于上限 20% 时使用；空 = 用默认残血立绘）",
                "死亡立绘图片地址（生命值归零时使用；空 = 用默认死亡立绘）",
                // （D167 / 契约 §140.1）：视野距离列（设计源 desc 逐字；列序在 portrait_dead_url 之后、persona_id 之前）
                "视野距离（战役桌面中能获得最远多少邻格的视野；缺省 5，空按 5；角色详情只读展示、不可修改，D167）",
                "绑定人格引用（存 PRD T_PERSONA.persona_id；只有 NPC 可绑定，为空 = 未绑定；决策时取该人格的 ai_center_persona_id 发给 AI 中心）",
                "状态：草稿 / 启用 / 停用（取字典 CHARACTER_STATUS）",
                "创建时间",
                "最后修改时间",
                "备用字段1（用途待定）",
                "备用字段2（用途待定）",
                "备用字段3（用途待定）");

        assertThat(jdbc.queryForObject(
                "select remarks from information_schema.tables where table_name = 'T_CHARACTER'",
                String.class)).isEqualTo("角色卡（玩家角色与 NPC 共用一张表；卡片是卡主的全局资产，可跨战役复用）");
    }

    /**
     * 口径守卫：角色卡是**卡主名下的全局资产**，可跨战役复用（讨论中明确选择）。
     * 所以这张表里不该出现 campaign_id / member_id —— 一旦把卡挂回某个战役，
     * 「同一张卡在两个战役里各有一份数值」这个矛盾就会回来，而它正是当初否掉
     * 「把卡挂到战役成员上」的理由。
     *
     * 这条防的是「为了查着方便，把战役列挂回卡上」这种回退。
     * 代价要说清楚：**「本战役用的是哪张卡」目前无处存放**——那需要一张
     * 「战役成员 × 角色卡」的关联表，尚未落地（见 docs/表设计总览.md 的待办）。
     */
    @Test
    void characterCardIsGlobalNotBoundToCampaign() {
        List<String> boundColumns = jdbc.queryForList(
                "select column_name from information_schema.columns "
                        + "where table_name = 'T_CHARACTER' "
                        + "and column_name in ('CAMPAIGN_ID', 'MEMBER_ID')",
                String.class);
        assertThat(boundColumns).as("角色卡上不该有战役 / 成员的挂载列").isEmpty();
    }

    /**
     * 口径守卫（两条都是讨论中明确定下的，实测把任意一列加回设计源都会立刻变红）：
     *
     * 1. 六个装备位置（背包 / 左手 / 右手 / 头部 / 上身 / 下身）走 `T_CHARACTER_ITEM` 的字典槽位，
     *    卡上**不该**出现 `xxx_item_id` 这类列。理由不是「规范化更好看」，而是：
     *    背包内容物本来就必须用关联表表达，若再把装备做成卡上的列，
     *    「角色持有什么物品」这同一个事实就有了两个来源。
     *
     * 2. 「升级所需经验值」与「职业升级所需经验值」**不存**，由规则推导
     *    （明确选择），所以卡上不该有对应的列。
     */
    @Test
    void characterCardCarriesNoEquipmentColumnsAndNoExpCurve() {
        List<String> forbidden = jdbc.queryForList(
                "select column_name from information_schema.columns where table_name = 'T_CHARACTER' "
                        + "and column_name in ('BACKPACK_ITEM_ID', 'LEFT_HAND_ITEM_ID', 'RIGHT_HAND_ITEM_ID',"
                        + " 'HEAD_ITEM_ID', 'BODY_ITEM_ID', 'LEG_ITEM_ID',"
                        + " 'EXP_TO_NEXT', 'PROFESSION_EXP_TO_NEXT')",
                String.class);
        assertThat(forbidden).as("角色卡上不该有装备列，也不该有升级经验曲线列").isEmpty();
    }

    /**
     * 反过来的守卫：一个卡主可以有多张角色卡（明确口径），
     * 所以 `user_id` 上**不该有**唯一约束——加了就变成「一人一卡」。
     */
    @Test
    void oneUserCanOwnMultipleCharacters() {
        insertCharacter("it-ch-1", "it-ch-user-1", "阿尔法");
        insertCharacter("it-ch-2", "it-ch-user-1", "贝塔");

        Integer n = jdbc.queryForObject(
                "select count(*) from public.t_character where user_id = ?",
                Integer.class, "it-ch-user-1");
        assertThat(n).isEqualTo(2);

        jdbc.update("delete from public.t_character where user_id = ?", "it-ch-user-1");
    }

    /**
     * 卡真的能查：卡主的角色卡列表 join 回用户表能读出昵称与状态。
     */
    @Test
    void characterCardJoinsBackToPlayerNickname() {
        jdbc.update("insert into public.t_user "
                + "(user_id, user_type, login_name, password_hash, nickname, status) "
                + "values ('it-ch-u1', 'PLAYER', 'it_ch_login', 'x', '李四', 'ACTIVE')");
        insertCharacter("it-ch-3", "it-ch-u1", "伽马");

        List<String> names = jdbc.queryForList(
                "select c.character_name from public.t_character c "
                        + "join public.t_user u on u.user_id = c.user_id "
                        + "where u.nickname = ? and c.status = 'ACTIVE'",
                String.class, "李四");
        assertThat(names).containsExactly("伽马");

        jdbc.update("delete from public.t_character where user_id = ?", "it-ch-u1");
        jdbc.update("delete from public.t_user where user_id = ?", "it-ch-u1");
    }

    /** NPC 与玩家角色共用一张表：靠 character_kind 区分（明确口径）。 */
    @Test
    void npcAndPlayerCharactersShareOneTable() {
        insertCharacterOfKind("it-ch-p", "it-ch-owner", "PLAYER", "玩家角色甲");
        insertCharacterOfKind("it-ch-n", "it-ch-owner", "NPC", "同一个卡主名下的 NPC 乙");

        assertThat(jdbc.queryForList(
                "select character_kind from public.t_character where user_id = ? order by character_kind",
                String.class, "it-ch-owner")).containsExactly("NPC", "PLAYER");

        jdbc.update("delete from public.t_character where user_id = ?", "it-ch-owner");
    }

    private void insertCharacter(String id, String userId, String name) {
        jdbc.update("insert into public.t_character "
                        + "(character_id, user_id, character_name, status) values (?, ?, ?, 'ACTIVE')",
                id, userId, name);
    }

    private void insertCharacterOfKind(String id, String userId, String kind, String name) {
        jdbc.update("insert into public.t_character "
                        + "(character_id, user_id, character_kind, character_name, status) "
                        + "values (?, ?, ?, ?, 'ACTIVE')",
                id, userId, kind, name);
    }

    // ---------------- 种族 / 职业 / 物品 / 天赋 / 技能 与三张关联表 ----------------

    /**
     * 十张新表的「表注释 + 字段注释逐字」一次性核对。
     *
     * 为什么写成一表一行的数据、而不是十段抄下来的断言：改设计源时漏改其中一张是最容易发生的事，
     * 而失败信息里带表名（`as(...)`）就够定位。列类型/长度由各表自己的断言覆盖。
     */
    @Test
    void newTablesChineseCommentsLandedVerbatim() {
        record ExpectedTable(String table, String tableRemark, List<String> columnRemarks) {}

        List<ExpectedTable> expected = List.of(
                // （D167 / 契约 §140.1）：探索记忆表（9 列）
                new ExpectedTable("T_CAMPAIGN_VISION_EXPLORED",
                        "战役探索记忆（按战役 × 地图 × 格一行：玩家视野扫到过的格子；已探索 = 本表 ∪ 本次可见，全战役共享、不按玩家分，D167）",
                        List.of(
                        "探索记忆行ID",
                        "所属战役（存战役的 campaign_id；记忆按战役隔离）",
                        "所属地图（存地图的 map_id；同一战役的不同章节地图各记各的）",
                        "行号（0 起，与地图格坐标同口径）",
                        "列号（0 起，与地图格坐标同口径）",
                        "首次探索时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_RACE", "种族（角色卡可选的种族定义）", List.of(
                        "种族ID", "种族名", "种族说明",
                        "状态：启用 / 停用（取字典 ENABLE_STATUS）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_PROFESSION", "职业（角色卡可选，带独立的职业等级与职业经验）", List.of(
                        "职业ID", "职业名", "职业说明",
                        // （D44-a，契约 §36.2）：装配上限列（的校验第 52 条读它）
                        "同时装配技能的数量上限（0~99；0 = 不能装配技能；为空按 3 读）",
                        "状态：启用 / 停用（取字典 ENABLE_STATUS）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_ITEM", "物品（武器 / 防具 / 背包 / 消耗品 / 材料都是物品）", List.of(
                        "物品ID",
                        // （契约 §53.2）：创建者归属列（列顺序插在 item_id 之后）
                        "创建人（存用户表的 user_id；为空 = 本批之前创建的历史物品，只有管理员能维护；店家只能维护自己创建的物品）",
                        "物品名",
                        // （D41，契约 §32.2）：字典 ITEM_TYPE 加 CURRENCY，列注释同步加「货币」
                        "物品类型：武器 / 防具 / 背包 / 消耗品 / 材料 / 货币 / 其他（取字典 ITEM_TYPE）",
                        "防具部位：头部 / 上身 / 下身（仅防具填写，其余留空；取字典 ARMOR_PART）",
                        "本物品每件占用的体积",
                        "可容纳的体积上限（仅背包类物品填写，其余留空）",
                        "物品描述", "效果说明（规则相关，先用文本描述）",
                        // （D53，契约 §39.2）：治疗量列（列顺序在 effect_desc 之后）
                        "使用消耗品时恢复的生命值（0 或空 = 不治疗；1~999；仅消耗品可 > 0）",
                        // （契约 §44.2）：武器伤害列（列顺序在 heal_amount 之后、stackable 之前）
                        "武器提供的伤害修正值（0 或空 = 无加成；0~999；仅武器可 > 0；契约 §44）",
                        // （契约 §49.2）：手持方式列（列顺序在 weapon_damage 之后、stackable 之前）
                        "手持方式：单手 / 双手（仅武器填写，其余留空；取字典 HAND_HOLD_MODE；双手武器占两个手部槽；契约 §49）",
                        "是否可以堆叠：0 不可 / 1 可",
                        // （D41，契约 §32.2，列顺序在 stackable 之后）：货币也是物品，
                        // 与 item_type = CURRENCY 是双条件（校验第 47 条）
                        "是否货币：0 不是 / 1 是（是货币时必须体积 0、可堆叠、类型为 CURRENCY；D41）",
                        // （契约 §52.2）：必然先手列（列顺序在 is_currency 之后、status 之前）
                        "必然先手：0 不声明 / 1 必然先手（角色已装备该物品时先手排序排前；契约 §52）",
                        // （契约 §75.2 / 业务规则 §32 R4）：复活效果列（列顺序在 first_strike 之后、
                        // attack_range 之前）
                        "是否拥有复活效果：1 有 / 0 无（只有拥有复活效果的技能与物品能给生命值归 0 的角色增加生命值；业务规则 §32）",
                        // （契约 §59）：两个距离列（列顺序在 first_strike 之后、status 之前）；
                        // use_range 的下界见契约 §77 / 业务规则 §34
                        "武器攻击距离（格；仅武器填写，其余留空；空 = 1；1~99；空手攻击距离 = 1；契约 §59）",
                        "物品使用距离（格；空 = 1；0~99；0 = 只可以作用于自身；对自身使用恒合法（距离 0）；契约 §59 / §77）",
                        // （契约 §76.2 / 业务规则 §33 R1）：作用距离列（列顺序在 use_range 之后、icon_url 之前）
                        "作用距离（格；0~99；空 = 0；作用范围 = 以释放点为中心的切比雪夫距离 ≤ 作用距离的地图格；业务规则 §33）",
                        // 物品图标 `icon_url`（默认素材通用规则 §25 R2 / R3）：列顺序在 effect_range 之后、status 之前
                        "物品图标图片地址（可空；为空表示用默认物品图标，读取时由服务端按物品类型补默认图地址）",
                        "状态：启用 / 停用（取字典 ENABLE_STATUS）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_TALENT", "天赋（角色身上的天赋定义；天赋不可拆装）", List.of(
                        "天赋ID",
                        // 契约 §68.2（技能 / 天赋归属）：创建者归属列（列顺序插在 talent_id 之后）
                        "创建人（存用户表的 user_id；为空 = 管理员创建、或本列之前的历史天赋，只有管理员能维护；店家只能维护自己创建的天赋）",
                        "天赋名", "天赋描述",
                        // （批次 116 / 契约 §108）：天赋类型 + 等级两列已删
                        "效果说明（规则相关，先用文本描述）",
                        // （契约 §52.2）：必然先手列（列顺序在 effect_desc 之后、status 之前）
                        "必然先手：0 不声明 / 1 必然先手（角色持有且生效时先手排序排前；契约 §52）",
                        // 天赋图标 `icon_url`（默认素材通用规则 §25 R2 / R3）：列顺序在 first_strike 之后、status 之前
                        "天赋图标图片地址（可空；为空表示用默认天赋图标，读取时由服务端补默认图地址）",
                        "状态：启用 / 停用（取字典 ENABLE_STATUS）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_SKILL", "技能（角色身上的技能定义；技能可拆装）", List.of(
                        "技能ID",
                        // 契约 §68.2（技能 / 天赋归属）：创建者归属列（列顺序插在 skill_id 之后）
                        "创建人（存用户表的 user_id；为空 = 管理员创建、或本列之前的历史技能，只有管理员能维护；店家只能维护自己创建的技能）",
                        "技能名", "技能描述",
                        // （D44-a，契约 §36.2；批次 115 / §107）：类型保留、等级取消、新增基础伤害
                        "技能类型码值（取字典 SKILL_TYPE：主动 / 被动；技能不再有等级）",
                        "技能基础伤害（0~999；0 = 无基础伤害；只在「技能伤害」行动里作为基础伤害加入公式，施放增益不产伤害）",
                        "效果说明（规则相关，先用文本描述）",
                        "消耗说明（自由文本备注；数值消耗见 T_SKILL_COST，不参与自动扣除）",
                        // （D53，契约 §39.2）：增益持续回合列（列顺序在 cost_desc 之后）
                        "施放后增益的持续回合数（0 或空 = 不产生增益；1~99；战斗内施放时生效，回合开始时递减）",
                        // （批次 135，契约 §128.2 / 业务规则 §75）：冷却时长列（列顺序在 buff_duration_rounds 之后）
                        "冷却时长（回合；0 = 不冷却、可以连续施放；1 = 下一个战役回合才能再次施放；按角色各自计算——同一技能在不同角色之间互不影响）",
                        // （契约 §52.2）：必然先手列（列顺序在 buff_duration_rounds 之后、status 之前）
                        "必然先手：0 不声明 / 1 必然先手（角色已装配该技能时先手排序排前；主动 / 被动都算；契约 §52）",
                        // （契约 §75.2 / 业务规则 §32 R4）：复活效果列（列顺序在 first_strike 之后、
                        // use_range 之前）
                        "是否拥有复活效果：1 有 / 0 无（只有拥有复活效果的技能与物品能给生命值归 0 的角色增加生命值；业务规则 §32）",
                        // （契约 §59）：技能释放距离（列顺序在 first_strike 之后、status 之前）；
                        // use_range 的下界见契约 §77 / 业务规则 §34
                        "技能释放距离（格；空 = 1；0~99；0 = 只可以作用于自身；对自身施放恒合法（距离 0）；契约 §59 / §77）",
                        // （契约 §76.2 / 业务规则 §33 R1）：作用距离列（列顺序在 use_range 之后、icon_url 之前）
                        "作用距离（格；0~99；空 = 0；作用范围 = 以释放点为中心的切比雪夫距离 ≤ 作用距离的地图格；业务规则 §33）",
                        // （契约 §109 / 业务规则 §61）：技能范围类型列（列顺序在 effect_range 之后、icon_url 之前）
                        "技能范围类型码值（取字典 SKILL_RANGE_TYPE：单体 / 范围；单体技能的作用距离只能为 0，且只能选角色作为施放目标；范围技能可选地图格或角色作为施放点，伤害由作用范围内目标分摊向上取整；空 = 按作用距离推断：0 视为单体、>0 视为范围）",
                        // 技能图标 `icon_url`（默认素材通用规则 §25 R3）：列顺序在 effect_range 之后、status 之前
                        "技能图标图片地址（可空；为空表示用默认技能图标，读取时由服务端补默认图地址）",
                        "状态：启用 / 停用（取字典 ENABLE_STATUS）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                // （契约 §39.6 / 业务规则 §12.2）：技能消耗明细（一个技能多条：生命值 / 精神值 / 职业点 / 心灵点 / 物品）
                new ExpectedTable("T_SKILL_COST",
                        "技能消耗明细（一个技能可以挂多条消耗：生命值 / 精神值 / 职业点 / 心灵点 / 物品；施放时逐条扣减；契约 §39.6）",
                        List.of(
                        "技能消耗行ID",
                        "技能ID（指向 T_SKILL.skill_id）",
                        "消耗类型（取字典 SKILL_COST_TYPE：生命值 / 精神值 / 职业点 / 心灵点 / 物品）",
                        "每次施放消耗的数量：amount_mode = FIXED 时 1~999；= PERCENT 时是百分比 1~100",
                        "数量口径（取字典 SKILL_COST_MODE：FIXED 固定数量 / PERCENT 按上限比例；只有生命值 / 精神值允许 PERCENT，为空按 FIXED 读）",
                        "按具体物品消耗时填的物品ID（指向 T_ITEM.item_id；cost_type = ITEM 且按具体物品时必填，其余为空）",
                        "按物品类型消耗时填的类型（取字典 ITEM_TYPE；cost_type = ITEM 且按类型时必填，其余为空；与 item_id 二选一）",
                        "排序号（保存时按提交顺序重排 0 起；列表与详情按它升序展示）",
                        "创建时间", "最后修改时间")),
                new ExpectedTable("T_CHARACTER_ITEM", "角色持有的物品（装备在哪个位置，或散放在背包里）", List.of(
                        "记录ID", "角色（存角色卡的 character_id）", "物品（存物品表的 item_id）",
                        "装备位置：背包 / 左手武器 / 右手武器 / 头部防具 / 上身防具 / 下身防具；"
                                + "散放在背包里的物品留空（取字典 EQUIP_SLOT）",
                        "数量（可堆叠物品用）",
                        "状态：持有中 / 已移除（取字典 HOLD_STATUS）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_CHARACTER_TALENT", "角色拥有的天赋（天赋不唯一、且不可拆装）", List.of(
                        "记录ID", "角色（存角色卡的 character_id）", "天赋（存天赋表的 talent_id）",
                        // （D44-b，契约 §37.2）：来源两列——刷新同步据此判断「来源是否还在」
                        "来源类型：RACE 种族自带 / PROFESSION 职业自带 / MANUAL 手动授予（取字典 ABILITY_SOURCE）；刷新同步据此判断「来源是否还在」",
                        "来源 ID（种族自带存 race_id、职业自带存 profession_id；MANUAL 留空）",
                        "状态：生效 / 失效（取字典 TALENT_HOLD_STATUS）——天赋不可拆装，故没有「已拆下」",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_CHARACTER_SKILL", "角色拥有的技能（技能不唯一、且可拆装）", List.of(
                        "记录ID", "角色（存角色卡的 character_id）", "技能（存技能表的 skill_id）",
                        "来源类型：RACE 种族自带 / PROFESSION 职业自带 / MANUAL 手动授予（取字典 ABILITY_SOURCE）；刷新同步据此判断「来源是否还在」",
                        "来源 ID（种族自带存 race_id、职业自带存 profession_id；MANUAL 留空）",
                        "状态：已装配 / 已拆下（取字典 SKILL_HOLD_STATUS）——技能可拆装",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_CAMPAIGN_CHARACTER",
                        "战役角色卡（某个战役里出现的角色；玩家的卡与 NPC 共用这张表）", List.of(
                        "记录ID", "所属战役（存战役的 campaign_id）",
                        "角色卡（存角色卡的 character_id；玩家角色与 NPC 都是角色卡）",
                        "状态：在用 / 已停用（取字典 CAMPAIGN_CHARACTER_STATUS）",
                        // 2026-10-13 ：「不可战斗」按战役记（生命值归零 → 不可战斗，不新增阵亡 / 退役）
                        "战斗状态：可战斗 / 不可战斗（取字典 CAMPAIGN_COMBAT_STATUS）。生命值归零 → 不可战斗，可由物品 / 技能恢复；刻意不引入阵亡 / 退役",
                        "战役层行动顺序（1 最小、先行动；按先手规则算定后固定不变；为空 = 先手尚未结算。契约 §57.2 起回合只在战役层，开始战役时按先手规则写入）",
                        // （D167 / 契约 §140.1）：视野共享开关列（设计源 desc 逐字）
                        "视野是否共享给玩家（0 = 不共享，1 = 共享；只对 NPC 与固定物建筑有意义，玩家卡恒 0；缺省 0，D167）",
                        // （用户 2026-12-19）：主持人指定参与行动排序
                        "主持人指定参与行动排序（0 = 未指定，1 = 指定；只对 NPC 有意义，玩家卡恒 0；缺省 0。用户 2026-12-19）",
                        "加入本战役的时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）",
                        // （决策协议 v2.0 第二步）：追加在表末尾，与 V5 的 alter table add column 追加顺序一致
                        "是否由 AI 托管（0 = 未指定或已暂停，1 = 店家指定该角色由 AI 托管；只对战役内在用 NPC 有意义，玩家卡恒 0；缺省 0）")),
                new ExpectedTable("T_PROFESSION_LEVEL_EXP",
                        "职业等级经验曲线（每个职业一条曲线，一行一个等级；由管理员维护）", List.of(
                        "记录ID", "职业（存职业表的 profession_id）", "职业等级",
                        "从该职业等级升到下一级所需的经验值",
                        "状态：启用 / 停用（取字典 ENABLE_STATUS）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                // （契约 §59）：新表「格类型 → 体力消耗」；键 = 字典 MAP_CELL_TYPE 的码值
                new ExpectedTable("T_CELL_TYPE_STAMINA",
                        "地图格类型 → 体力消耗的基础数据（键 = 字典 MAP_CELL_TYPE 的码值；管理员维护；新建地图的格子默认按它写 move_cost；契约 §59）",
                        List.of(
                        "记录ID",
                        "地图格类型（取字典 MAP_CELL_TYPE 的码值：GRASS / SOIL / STONE / WOOD / SWAMP / WATER / RUINS / OBSTACLE）",
                        "进入该类型格子的默认体力消耗（0~99；新建地图写格子时用它填 move_cost）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                // 契约 §68.2（技能 / 天赋提级 + 归属 + 组闸 + 商城）：三张新表
                new ExpectedTable("T_SKILL_PRICE",
                        "技能价格表（技能 × 货币物品 → 单价；店家只能维护自己名下技能与自己的价；商城取本组最低价；D91）",
                        List.of(
                        "价格行ID",
                        "店家（存用户表的 user_id，必须是 SHOP 账号；管理员定价时为管理员账号 = 平台直售、对所有组可见）",
                        "技能ID（T_SKILL）",
                        "货币物品ID（T_ITEM，is_currency = 1）",
                        "单价（正整数，单位 = 该货币物品的数量）",
                        "状态：启用 / 停用（取字典 ENABLE_STATUS；停用 = 下架，行保留不物理删除）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_TALENT_PRICE",
                        "天赋价格表（天赋 × 货币物品 → 单价；店家只能维护自己名下天赋与自己的价；商城取本组最低价；D91）",
                        List.of(
                        "价格行ID",
                        "店家（存用户表的 user_id，必须是 SHOP 账号；管理员定价时为管理员账号 = 平台直售、对所有组可见）",
                        "天赋ID（T_TALENT）",
                        "货币物品ID（T_ITEM，is_currency = 1）",
                        "单价（正整数，单位 = 该货币物品的数量）",
                        "状态：启用 / 停用（取字典 ENABLE_STATUS；停用 = 下架，行保留不物理删除）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_ABILITY_GRANT",
                        "待授予清单（玩家在商城买到的技能 / 天赋先入这里，再由玩家自己授予自己的角色卡；D91）",
                        List.of(
                        "待授予行ID",
                        "所属玩家（存用户表的 user_id；只有本人能看到与使用）",
                        "能力类型：技能 / 天赋（取字典 ABILITY_TYPE）",
                        "能力定义ID（按 ability_type 指向 T_SKILL.skill_id 或 T_TALENT.talent_id）",
                        "来源交易ID（T_TRADE；为空 = 非购买来源）",
                        "状态：待授予 / 已授予（取字典 ABILITY_GRANT_STATUS；行保留不物理删除）",
                        "授予到的角色卡ID（T_CHARACTER；为空 = 尚未授予）",
                        "授予时间（为空 = 尚未授予）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                // （D92，契约 §69.2）：剧本禁用清单（9 列）
                new ExpectedTable("T_SCENARIO_FORBIDDEN",
                        "剧本的禁用清单（不可使用的技能 / 不可使用的天赋 / 不可携带的物品；拉角色进战役时按它拦截；D92）",
                        List.of(
                        "禁用清单行ID",
                        "剧本ID（T_SCENARIO）",
                        "禁用类型：技能 / 天赋 / 物品（取字典 FORBIDDEN_TYPE；物品含装备、消耗品、材料、货币等全部物品类型）",
                        "被禁用的定义ID（按 forbidden_type 指向 T_SKILL.skill_id / T_TALENT.talent_id / T_ITEM.item_id）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                // （D74，契约 §70.2）：增减益四张表（13 + 10 + 10 + 11 列）
                new ExpectedTable("T_BUFF",
                        "增减益定义（增益 / 减益两类；效果行见 T_BUFF_EFFECT；可施加到角色，也可挂靠在地图格上；D93）",
                        List.of(
                        "增减益ID",
                        "创建人（存用户表的 user_id；为空 = 管理员创建、或本列之前的历史增减益，只有管理员能维护；店家只能维护自己创建的增减益）",
                        "增减益名称",
                        "增减益描述",
                        "类别：增益 / 减益（取字典 BUFF_CATEGORY；纯展示分类，不参与效果计算）",
                        "默认持续回合（1~99；施加到角色或挂靠到地图格时可覆盖，缺省取本值）",
                        "效果说明（规则相关，先用文本描述）",
                        // （D162，契约 §132）：能否对固定物建筑生效（0 / 1，空按 0 读）
                        "能否对固定物建筑生效：0 不能 / 1 能（空按 0 读；固定物建筑是角色卡的一种类别，见契约 §132）",
                        "状态：启用 / 停用（取字典 ENABLE_STATUS；停用后不能新施加、不能新挂靠，已存在的行照原回合数走完）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_BUFF_EFFECT",
                        "增减益效果行（一行一种效果；一个增减益可同时改多项；属性能量类即时结算，属性类并入有效属性）",
                        List.of(
                        "效果行ID",
                        "所属增减益（存增减益的 buff_id）",
                        "作用目标：生命值 / 精神值 / 体力点 / 心灵点 / 职业点 / 五项属性（取字典 BUFF_EFFECT_TARGET）",
                        "属性码（取字典 CHAR_ATTR；只有 effect_target = ATTR 时有值，其余目标必须为空）",
                        "效果数值（可为负；不得为 0；|值| ≤ 999；负值即为减益方向，与 buff_category 无关）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_MAP_CELL_BUFF",
                        "地图格增减益挂靠（地图编辑期维护的模板行：一格可挂多条，同一条在同一格只能挂一份；战役建立时按章节物化成战役副本）",
                        List.of(
                        "地图格增减益行ID",
                        "地图格子（存地图格子的 map_cell_id）",
                        "所属地图（存地图的 map_id；冗余列，供按图列出与按章节物化使用）",
                        "增减益定义（存增减益定义的 buff_id）",
                        "挂在格上的持续回合（1~99，覆盖增减益定义的默认值）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_CAMPAIGN_BUFF",
                        "战役增减益实例（按战役隔离：地图格挂靠物化出来的副本与施加到角色身上的增减益都落这里；战役回合推进时剩余回合 −1，为 0 即删除行）",
                        List.of(
                        "战役增减益行ID",
                        "所属战役（存战役的 campaign_id；增减益实例按战役隔离）",
                        "挂靠目标类型：地图格 / 角色（取字典 CAMPAIGN_BUFF_TARGET）",
                        "目标ID（按 target_type 指向 T_MAP_CELL.map_cell_id 或 T_CAMPAIGN_CHARACTER.campaign_character_id）",
                        "增减益定义（存增减益定义的 buff_id）",
                        // （批次 81，契约 §78.1）：`remaining_rounds` 口径扩展为「-1 = 无限回合」，
                        // 列类型不变、只改注释原文（设计源 t-campaign-buff.json 已同步）
                        "剩余回合（每个战役回合 −1；为 0 即删除本行；-1 = 无限回合，永不递减、永不删除（被动技能作用于自身的增减益）；挂到角色时重复施加 = 刷新本列而不是新增行）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                // （D95，契约 §72.2）：战役镜像四张快照表（15 + 15 + 14 + 33 列）
                new ExpectedTable("T_CAMPAIGN_SCENARIO_SNAPSHOT",
                        "战役剧本镜像（拉卡建战役时从实际剧本与章节整批复制；之后两边各自变化互不影响，D95）", List.of(
                        "快照行ID",
                        "所属战役（存战役的 campaign_id；镜像行按战役隔离）",
                        "来源剧本（存剧本的 scenario_id；只作溯源，运行时读本表不回查实际剧本）",
                        "镜像时的剧本名",
                        "来源章节（存章节的 chapter_id；为空 = 本行是剧本级镜像行，只镜像剧本不镜像章节）",
                        "镜像时的章节序号（剧本级行为空）",
                        "镜像时的章节名（剧本级行为空）",
                        "镜像时的章节内容（剧本级行为空）",
                        "镜像时战役的最新进度章节序号（从战役的 current_chapter_no 复制，之后战役推进只改战役表，不回写镜像）",
                        "镜像行状态：启用 / 停用（取字典 ENABLE_STATUS；停用 = 该章节在本战役内不再可进入，行保留不物理删除）",
                        "镜像时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_CAMPAIGN_MAP_SNAPSHOT",
                        "战役地图镜像（战役实际用到的地图在拉卡建战役时逐张复制；之后地图怎么改都不影响本战役，格子镜像见 T_CAMPAIGN_MAP_CELL_SNAPSHOT，D95）", List.of(
                        "地图快照ID",
                        "所属战役（存战役的 campaign_id；镜像行按战役隔离）",
                        "来源地图（存地图的 map_id；只作溯源，运行时读本表不回查实际地图）",
                        "所属章节（存来源章节的 chapter_id；沿用实际地图「一个章节一张地图」的口径）",
                        "镜像时的地图名",
                        "镜像时的行数 n",
                        "镜像时的列数 m",
                        "镜像时的地图类型（取字典 MAP_TYPE）",
                        "镜像时的地图属性对战斗的影响（规则相关，先用文本描述）",
                        "镜像行状态：启用 / 停用（取字典 ENABLE_STATUS；停用 = 本战役不再使用这张镜像地图，行保留不物理删除）",
                        "镜像时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_CAMPAIGN_MAP_CELL_SNAPSHOT",
                        "战役地图格子镜像（拉卡建战役时逐格复制实际地图的地形；之后格子怎么改都不影响本战役，与实际格子彻底脱钩，D95）", List.of(
                        "格子快照ID",
                        "所属地图快照（存地图快照的 map_snapshot_id）",
                        "来源格子（存地图格子的 map_cell_id；只作溯源，运行时读本表不回查实际格子）",
                        "镜像时的行号（从 0 起）",
                        "镜像时的列号（从 0 起）",
                        "镜像时的格子类型（取字典 MAP_CELL_TYPE）",
                        "镜像时是否可以到达：0 不可到达 / 1 可通行",
                        "镜像时进入这一格消耗的体力点（不可到达的格子该值无意义）",
                        "镜像时这一格的属性对战斗的影响（规则相关，先用文本描述）",
                        "镜像时是否出入口：0 不是 / 1 是（从落位物化格复制）",
                        "来源落位（存落位的 map_building_id；为空 = 本格不是落位物化出来的建筑格）",
                        "来源落位格（存落位物化格的 map_building_cell_id；为空 = 本格不是落位物化出来的建筑格。只作溯源，运行时用它在 T_ATTR_VALUE 里按 owner_type = MAP_BUILDING_CELL 读格子加成）",
                        "镜像时是否废墟：0 不是 / 1 是（cell_type = RUINS 即 1；废墟格的通行性看 passable 列，F1）",
                        "镜像时间", "最后修改时间")),
                // （批次 159 / 契约 §149.2）：战役建筑镜像（14 列）——建筑定义随地图镜像一起冻结。
                new ExpectedTable("T_CAMPAIGN_BUILDING_SNAPSHOT",
                        "战役建筑镜像（建战役时随地图镜像复制该图生效落位对应的建筑定义；之后实际建筑怎么删改都不影响本战役，形状与落位见地图格快照，契约 §149）", List.of(
                        "战役建筑快照ID",
                        "所属战役（存战役的 campaign_id；镜像行按战役隔离）",
                        "所属地图快照（存地图快照的 map_snapshot_id）",
                        "来源落位（存落位的 map_building_id；只作溯源，运行时读本表不回查实际落位）",
                        "来源建筑（存建筑的 building_id；只作溯源）",
                        "镜像时的建筑名",
                        "镜像时的建筑说明",
                        "镜像时是否可被摧毁：0 不可摧毁 / 1 可摧毁",
                        "镜像行状态：启用 / 停用（取字典 ENABLE_STATUS；停用 = 本战役不再使用这栋镜像建筑，行保留不物理删除）",
                        "镜像时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_CAMPAIGN_CHARACTER_SNAPSHOT",
                        "战役 NPC 卡镜像（拉卡进战役时从实际 NPC 卡复制一份数值；之后战斗只写副本、实际卡只写实际，两边互不影响，D95）", List.of(
                        "快照行ID",
                        "所属战役（存战役的 campaign_id；镜像行按战役隔离）",
                        "战役角色（存战役角色卡的 campaign_character_id；本战役内唯一，一个战役角色最多一份镜像）",
                        "来源角色卡（存角色卡的 character_id；只作溯源，运行时读本表不回查实际卡）",
                        "镜像时的角色名（姓名）",
                        "镜像时的种族（存种族表的 race_id）",
                        "镜像时的性别（取字典 GENDER）",
                        "镜像时的等级",
                        "镜像时的现有经验值",
                        "镜像时的职业（存职业表的 profession_id）",
                        "镜像时的职业等级",
                        "镜像时的职业现有经验值",
                        "镜像时的当前生命值（上限见 max_health；副本侧战斗从这里扣）",
                        "镜像时的生命值上限",
                        "镜像时的当前精神值（与「精神属性 spirit_attr」是两回事；上限见 max_spirit）",
                        "镜像时的精神值上限",
                        "镜像时的心灵点",
                        "镜像时的职业点",
                        "镜像时的当前体力点（上限见 max_stamina）",
                        "镜像时的体力点上限",
                        "镜像 / 战役内当前行动点（上限同公式，推导不建列；每战役回合推进时回满；空按上限读）",
                        "镜像时的力量属性",
                        "镜像时的体质属性",
                        "精神属性（副本；与当前精神值 spirit_point 是两回事）",
                        "镜像时的敏捷属性",
                        "镜像时的魅力属性",
                        "镜像 / 战役内升级获得的未分配属性点（空按 0 读）",
                        "镜像时的角色介绍",
                        "镜像时的立绘图片地址",
                        "镜像时的残血立绘图片地址（生命值低于上限 20% 时使用；空 = 用默认残血立绘）",
                        "镜像时的死亡立绘图片地址（生命值归零时使用；空 = 用默认死亡立绘）",
                        // （D167 / 契约 §140.1）：镜像视野距离列（设计源 desc 逐字）
                        "镜像时的视野距离（战役桌面中能获得最远多少邻格的视野；空按 5，NPC 与固定物建筑在战役内读本列，D167）",
                        "镜像行状态：启用 / 停用（取字典 ENABLE_STATUS；停用 = 本战役不再使用这份镜像，行保留不物理删除）",
                        "镜像时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                // （批次 81，契约 §78.1）：技能 / 物品增减益行（10 + 11 列）
                new ExpectedTable("T_SKILL_BUFF",
                        "技能增减益行（一个技能零个及以上行；一行 = 一个增减益 + 作用回合数 + 作用对象；战役内施放 / 回合开始时由增减益管理器挂到角色身上）",
                        List.of(
                        "技能增减益行ID",
                        "所属技能（存技能的 skill_id；一个技能零个及以上增减益行）",
                        "增减益定义（存增减益定义的 buff_id）",
                        "作用回合数（正整数；空 / NULL 按 1 读；-1 = 无限回合，只有「作用对象 = 自身且技能类型 = 被动」允许）",
                        "作用对象：自身 / 被施放对象（取字典 SKILL_BUFF_TARGET；自身挂到施放者，被施放对象挂到目标；业务规则 §35 R5 / R6）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_ITEM_BUFF",
                        "物品增减益行（一个物品零个及以上行；一行 = 一个增减益 + 作用回合数 + 作用对象 + 作用时点；战役内使用 / 回合开始时由增减益管理器挂到角色或地图格上）",
                        List.of(
                        "物品增减益行ID",
                        "所属物品（存物品的 item_id；一个物品零个及以上增减益行）",
                        "增减益定义（存增减益定义的 buff_id）",
                        "作用回合数（正整数；空 / NULL 按 1 读；物品没有无限回合）",
                        "作用对象：自身 / 被使用对象（取字典 ITEM_BUFF_TARGET；自身挂到使用者，被使用对象挂到目标；业务规则 §35 R5 / R6）",
                        "作用时点：持有 / 使用（取字典 ITEM_BUFF_TIMING；作用对象 = 被使用对象时固定为使用；持有 = 回合开始挂载，使用 = 使用物品时挂载）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                        // （批次 135，契约 §128.5）：战役技能冷却（7 + 3 列）——按战役角色卡 × 技能各算各的
                        // （批次 137，契约 §130）：NPC 能力镜像四表（D161）
                        new ExpectedTable("T_CAMPAIGN_CHARACTER_TALENT_SNAPSHOT",
                                "战役角色天赋副本（D161：拉卡时镜像 NPC 的 T_CHARACTER_TALENT 生效行；镜像后实际卡变化不进战役，战役内天赋只读、不可调整）",
                                List.of("战役角色天赋副本行ID",
                                "所属战役角色卡（存战役角色卡的 campaign_character_id）",
                                "来源持有行（存 T_CHARACTER_TALENT.character_talent_id；镜像幂等与回溯用）",
                                "天赋定义（存 T_TALENT.talent_id）",
                                "来源类型（取字典 ABILITY_SOURCE：种族自带 / 职业自带 / 手动授予）",
                                "来源主键（种族 / 职业 / 授予记录 ID；手动授予为空）",
                                "状态（取字典 TALENT_HOLD_STATUS：生效中 / 已失效）",
                                "创建时间", "最后修改时间",
                                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                        new ExpectedTable("T_CAMPAIGN_CHARACTER_SKILL_SNAPSHOT",
                                "战役角色技能副本（D161：拉卡时镜像 NPC 的 T_CHARACTER_SKILL 生效行；镜像后实际卡变化不进战役，战役内技能只读、不可调整）",
                                List.of("战役角色技能副本行ID",
                                "所属战役角色卡（存战役角色卡的 campaign_character_id）",
                                "来源持有行（存 T_CHARACTER_SKILL.character_skill_id；镜像幂等与回溯用）",
                                "技能定义（存 T_SKILL.skill_id）",
                                "来源类型（取字典 ABILITY_SOURCE：职业自带 / 手动授予）",
                                "来源主键（职业 / 授予记录 ID；手动授予为空）",
                                "状态（取字典 SKILL_HOLD_STATUS：已装配 / 已解除）",
                                "创建时间", "最后修改时间",
                                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                        new ExpectedTable("T_CAMPAIGN_CHARACTER_ITEM_SNAPSHOT",
                                "战役角色物品副本（D161：拉卡时镜像 NPC 的 T_CHARACTER_ITEM 持有中行；战役内使用 / 技能消耗写副本，实际卡不动）",
                                List.of("战役角色物品副本行ID",
                                "所属战役角色卡（存战役角色卡的 campaign_character_id）",
                                "来源持有行（存 T_CHARACTER_ITEM.character_item_id；镜像幂等与回溯用）",
                                "物品定义（存 T_ITEM.item_id）",
                                "装备位置（取字典 EQUIP_SLOT；散放在背包里留空）",
                                "数量（可堆叠物品用）",
                                "状态（取字典 HOLD_STATUS：持有中 / 已移除）",
                                "创建时间", "最后修改时间",
                                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                        new ExpectedTable("T_CAMPAIGN_CHARACTER_STATE_SNAPSHOT",
                                "战役角色状态副本（D161：拉卡时镜像 NPC 的 T_CHARACTER_STATE 生效行；战役内创建 / 回合递减 / 到期写副本，实际卡不动）",
                                List.of("战役角色状态副本行ID",
                                "所属战役角色卡（存战役角色卡的 campaign_character_id）",
                                "来源状态行（存 T_CHARACTER_STATE.state_id；镜像幂等与回溯用）",
                                "修正的属性（取字典 CHAR_ATTR）",
                                "属性修正值（可为负；不受属性上限约束）",
                                "来源类别（取字典 BATTLE_BUFF_SOURCE：技能 / 物品）",
                                "来源主键（技能存 skill_id、物品存 item_id）",
                                "剩余回合（每个战役回合 −1；为 0 即失效，行保留）",
                                "状态（取字典 CHARACTER_STATE_STATUS：生效中 / 已失效）",
                                "创建时间", "最后修改时间",
                                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                        new ExpectedTable("T_CAMPAIGN_SKILL_COOLDOWN",
                                "战役技能冷却（按战役角色卡 × 技能一行：技能施放后记录最早可再次施放的战役回合号；走到该回合即恢复，冷却时长 = 技能定义的 cooldown_rounds；同一技能在不同角色卡上各算各的）",
                                List.of(
                                "战役技能冷却行ID",
                                "所属战役（存战役的 campaign_id；冷却按战役隔离）",
                                "冷却归属的战役角色卡（存战役角色卡的 campaign_character_id；冷却按角色各自计算）",
                                "技能定义（存技能定义的 skill_id；与角色卡一起唯一确定一条冷却）",
                                "最早可再次施放的战役回合号（含；= 施放时战役回合号 + 技能冷却时长；当前回合号 ≥ 本列即可再次施放）",
                                "创建时间", "最后修改时间",
                                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                        // （批次 146 / D150，契约 §138）：对话与角色事件三张表
                        new ExpectedTable("T_CAMPAIGN_DIALOGUE",
                                "战役对话记录（一句「对话」行动一行：谁在第几回合对谁说了什么、有多少人听到；不指定对话对象即自言自语；AI 托管的对话同样落这里）",
                                List.of("对话记录ID",
                                "所属战役（存战役的 campaign_id；对话按战役隔离）",
                                "第几回合（与行动发生时战役的回合号一致；契约 §57.3 起回合号是战役层的）",
                                "对应的行动记录（存 T_CAMPAIGN_ACTION 的 action_id；对话与行动流水一对一）",
                                "说话者（存战役角色卡的 campaign_character_id）",
                                "对话对象（存战役角色卡的 campaign_character_id；为空 = 自言自语）",
                                "对话内容（trim 后 1~100 字）",
                                "听到这句的角色数（= 收听明细表里本句的行数）",
                                "创建时间", "最后修改时间",
                                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                        new ExpectedTable("T_CAMPAIGN_DIALOGUE_HEARD",
                                "对话收听明细（一句话 × 一个听者一行：8 邻格且受建筑听觉规则约束；用于「角色听到了哪些话」的按角色查询）",
                                List.of("收听明细ID",
                                "所属战役（存战役的 campaign_id；收听明细按战役隔离）",
                                "哪一句（存对话记录的 dialogue_id）",
                                "第几回合（冗余自对话记录，便于按回合快速筛选）",
                                "听到这句的角色（存战役角色卡的 campaign_character_id；不含说话者本人）",
                                "创建时间", "最后修改时间",
                                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                        new ExpectedTable("T_CAMPAIGN_CHARACTER_EVENT",
                                "战役角色事件（角色 × 一次行动 × 角色在其中的身份：发起者或被波及者；记录角色在第几回合做了什么、被什么波及、生命值怎么变，供按角色回溯）",
                                List.of("角色事件ID",
                                "所属战役（存战役的 campaign_id；事件按战役隔离）",
                                "第几回合（与行动发生时战役的回合号一致）",
                                "对应的行动记录（存 T_CAMPAIGN_ACTION 的 action_id）",
                                "行动类型（冗余自行动记录，取字典 CAMPAIGN_ACTION_TYPE）",
                                "角色在本次行动中的身份：发起者 / 被波及者（取字典 CAMPAIGN_EVENT_ROLE）",
                                "事件归属的角色（存战役角色卡的 campaign_character_id）",
                                "对端角色（发起者事件填被作用的目标；被波及事件填行动者；没有对端时留空）",
                                "该角色在本次行动前的生命值（被波及事件填；发起者事件留空）",
                                "该角色在本次行动后的生命值（被波及事件填；发起者事件留空）",
                                "影响说明（规则相关，先用文本描述：如 受到 5 点伤害（生命 12 → 7））",
                                "创建时间", "最后修改时间",
                                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")));

        for (ExpectedTable t : expected) {
            assertThat(tableExists(t.table())).as("%s 应由启动脚本建出", t.table()).isTrue();
            assertThat(columnRemarks(t.table())).as("%s 的字段注释", t.table())
                    .containsExactlyElementsOf(t.columnRemarks());
            assertThat(jdbc.queryForObject(
                    "select remarks from information_schema.tables where table_name = ?",
                    String.class, t.table())).as("%s 的表注释", t.table()).isEqualTo(t.tableRemark());
        }
    }

    /** 每个装备位置最多一件物品——唯一约束真的拦得住。 */
    @Test
    void oneItemPerEquipSlot() {
        insertCharacterItem("it-ci-1", "it-ci-ch", "it-ci-item-1", "LEFT_HAND", 1);

        assertThatThrownBy(() -> insertCharacterItem("it-ci-2", "it-ci-ch", "it-ci-item-2", "LEFT_HAND", 1))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("delete from public.t_character_item where character_id = ?", "it-ci-ch");
    }

    /**
     * 散放在背包里的物品（`equip_slot` 为空）可以有很多件。
     *
     * 这条同时**验证了这个设计所依赖的 H2 语义**：唯一索引里多行 NULL 互不相等。
     * 若哪天 H2 改了这条语义、或有人把约束换成别的写法，这里会立刻变红——
     * 而不是等运行时才发现「背包只能放一件东西」。
     */
    @Test
    void manyLooseItemsCanSitInBackpack() {
        insertCharacterItem("it-ci-3", "it-ci-ch2", "it-ci-item-3", null, 1);
        insertCharacterItem("it-ci-4", "it-ci-ch2", "it-ci-item-4", null, 3);

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_item "
                        + "where character_id = ? and equip_slot is null",
                Integer.class, "it-ci-ch2")).isEqualTo(2);

        jdbc.update("delete from public.t_character_item where character_id = ?", "it-ci-ch2");
    }

    /** 反过来的守卫：占位只在这一个角色的这一个槽，别的角色占同一个槽不受影响。 */
    @Test
    void sameSlotOnDifferentCharactersIsIndependent() {
        insertCharacterItem("it-ci-5", "it-ci-cha", "it-ci-item-5", "HEAD", 1);
        insertCharacterItem("it-ci-6", "it-ci-chb", "it-ci-item-5", "HEAD", 1);

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_item where equip_slot = 'HEAD' "
                        + "and character_id in (?, ?)",
                Integer.class, "it-ci-cha", "it-ci-chb")).isEqualTo(2);

        jdbc.update("delete from public.t_character_item where character_id in (?, ?)", "it-ci-cha", "it-ci-chb");
    }

    @Test
    void sameTalentCannotBeTakenTwiceByOneCharacter() {
        insertCharacterTalent("it-ct-1", "it-ct-ch", "it-ct-talent");

        assertThatThrownBy(() -> insertCharacterTalent("it-ct-2", "it-ct-ch", "it-ct-talent"))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("delete from public.t_character_talent where character_id = ?", "it-ct-ch");
    }

    @Test
    void sameSkillCannotBeTakenTwiceByOneCharacter() {
        insertCharacterSkill("it-cs-1", "it-cs-ch", "it-cs-skill");

        assertThatThrownBy(() -> insertCharacterSkill("it-cs-2", "it-cs-ch", "it-cs-skill"))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("delete from public.t_character_skill where character_id = ?", "it-cs-ch");
    }

    /** 反过来的守卫：同一个天赋 / 技能当然可以被不同角色分别拥有（「不唯一」的另一半含义）。 */
    @Test
    void differentCharactersCanShareOneTalentAndOneSkill() {
        insertCharacterTalent("it-ct-3", "it-ct-cha", "it-ct-talent2");
        insertCharacterTalent("it-ct-4", "it-ct-chb", "it-ct-talent2");
        insertCharacterSkill("it-cs-3", "it-cs-cha", "it-cs-skill2");
        insertCharacterSkill("it-cs-4", "it-cs-chb", "it-cs-skill2");

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_talent where talent_id = ?",
                Integer.class, "it-ct-talent2")).isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_skill where skill_id = ?",
                Integer.class, "it-cs-skill2")).isEqualTo(2);

        jdbc.update("delete from public.t_character_talent where talent_id = ?", "it-ct-talent2");
        jdbc.update("delete from public.t_character_skill where skill_id = ?", "it-cs-skill2");
    }

    /** 卡能一路查到它装了什么：角色 → 关联表 → 物品定义（这条链路是关联表存在的理由）。 */
    @Test
    void characterEquipmentJoinsBackToItemDefinition() {
        jdbc.update("insert into public.t_item (item_id, item_name, item_type, status) "
                + "values ('it-eq-item', '测试长剑', 'WEAPON', 'ENABLED')");
        insertCharacterItem("it-eq-1", "it-eq-ch", "it-eq-item", "RIGHT_HAND", 1);

        assertThat(jdbc.queryForList(
                "select i.item_name from public.t_character_item ci "
                        + "join public.t_item i on i.item_id = ci.item_id "
                        + "where ci.character_id = ? and ci.equip_slot = 'RIGHT_HAND'",
                String.class, "it-eq-ch")).containsExactly("测试长剑");

        jdbc.update("delete from public.t_character_item where character_id = ?", "it-eq-ch");
        jdbc.update("delete from public.t_item where item_id = ?", "it-eq-item");
    }

    private void insertCharacterItem(String id, String characterId, String itemId, String slot, int quantity) {
        jdbc.update("insert into public.t_character_item "
                        + "(character_item_id, character_id, item_id, equip_slot, quantity, status) "
                        + "values (?, ?, ?, ?, ?, 'HELD')",
                id, characterId, itemId, slot, quantity);
    }

    private void insertCharacterTalent(String id, String characterId, String talentId) {
        jdbc.update("insert into public.t_character_talent "
                        + "(character_talent_id, character_id, talent_id, status) values (?, ?, ?, 'EFFECTIVE')",
                id, characterId, talentId);
    }

    private void insertCharacterSkill(String id, String characterId, String skillId) {
        jdbc.update("insert into public.t_character_skill "
                        + "(character_skill_id, character_id, skill_id, status) values (?, ?, ?, 'EQUIPPED')",
                id, characterId, skillId);
    }

    // ---------------- T_CAMPAIGN_CHARACTER 战役角色卡 ----------------

    @Test
    void sameCharacterCannotBeRegisteredTwiceInOneCampaign() {
        insertCampaignCharacter("it-cc-1", "it-cc-campaign", "it-cc-char");

        assertThatThrownBy(() -> insertCampaignCharacter("it-cc-2", "it-cc-campaign", "it-cc-char"))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("delete from public.t_campaign_character where campaign_id = ?", "it-cc-campaign");
    }

    /**
     * 反过来的守卫：同一张角色卡当然可以被**不同**战役登记。
     * NPC 更是明确允许同时出现在多个战役里（Q-13），所以「一张卡同时只能占用一个未结束的战役」
     * 这条应用层规则**只约束玩家角色**——这里用两行同时存在来守住这条区分。
     */
    @Test
    void sameCharacterCanBeRegisteredInDifferentCampaigns() {
        insertCampaignCharacter("it-cc-3", "it-cc-ca", "it-cc-char9");
        insertCampaignCharacter("it-cc-4", "it-cc-cb", "it-cc-char9");

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign_character where character_id = ?",
                Integer.class, "it-cc-char9")).isEqualTo(2);

        jdbc.update("delete from public.t_campaign_character where character_id = ?", "it-cc-char9");
    }

    /** 一个战役里可以有多张角色卡（玩家的 + NPC 的），所以 `campaign_id` 上不该有唯一约束。 */
    @Test
    void oneCampaignCanHoldMultipleCharacters() {
        insertCampaignCharacter("it-cc-5", "it-cc-campaign2", "it-cc-chara");
        insertCampaignCharacter("it-cc-6", "it-cc-campaign2", "it-cc-charb");

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign_character where campaign_id = ?",
                Integer.class, "it-cc-campaign2")).isEqualTo(2);

        jdbc.update("delete from public.t_campaign_character where campaign_id = ?", "it-cc-campaign2");
    }

    /**
     * 口径守卫：两条讨论中被明确否掉的回头路。
     *
     * 1. 关联表**不存卡主快照**（`user_id` 之类）——「这卡是谁的」由 `T_CHARACTER.user_id` 推出，
     *    一列一义；存一份就会出现「卡主、快照、转让」三处要对齐。前提是**转让只发生在战役之外**（Q-44）。
     * 2. 「哪张卡在用」**不挪到 `T_CAMPAIGN_MEMBER` 上**（乙案）——那会让 NPC 没有落点，
     *    并把「退团」与「当前用哪张卡」耦合起来。
     *
     * 实测：把任意一列加回设计源，这条立刻变红。
     */
    @Test
    void campaignCharacterDesignDoesNotRegress() {
        assertThat(jdbc.queryForList(
                "select column_name from information_schema.columns "
                        + "where table_name = 'T_CAMPAIGN_CHARACTER' "
                        + "and column_name in ('USER_ID', 'OWNER_ID', 'PLAYER_ID')",
                String.class)).as("关联表不该存卡主快照").isEmpty();

        assertThat(jdbc.queryForList(
                "select column_name from information_schema.columns "
                        + "where table_name = 'T_CAMPAIGN_MEMBER' and column_name = 'ACTIVE_CHARACTER_ID'",
                String.class)).as("「哪张卡在用」不该挪到成员表上").isEmpty();
    }

    private void insertCampaignCharacter(String id, String campaignId, String characterId) {
        jdbc.update("insert into public.t_campaign_character "
                        + "(campaign_character_id, campaign_id, character_id, status) "
                        + "values (?, ?, ?, 'ACTIVE')",
                id, campaignId, characterId);
    }

    // ---------------- T_PROFESSION_LEVEL_EXP 职业等级经验曲线 ----------------

    /** 「职业 + 职业等级」一行一条——同一个职业的同一个等级只能有一条。 */
    @Test
    void oneRowPerProfessionLevel() {
        insertProfessionLevelExp("it-ple-1", "it-ple-prof", 1, 100);

        assertThatThrownBy(() -> insertProfessionLevelExp("it-ple-2", "it-ple-prof", 1, 200))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("delete from public.t_profession_level_exp where profession_id = ?", "it-ple-prof");
    }

    /** 反过来的守卫：不同职业当然可以各自有「1 级」这条曲线，别把约束加过头。 */
    @Test
    void differentProfessionsCanHaveTheirOwnCurve() {
        insertProfessionLevelExp("it-ple-3", "it-ple-pa", 1, 100);
        insertProfessionLevelExp("it-ple-4", "it-ple-pb", 1, 300);

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_profession_level_exp "
                        + "where profession_level = 1 and profession_id in (?, ?)",
                Integer.class, "it-ple-pa", "it-ple-pb")).isEqualTo(2);

        jdbc.update("delete from public.t_profession_level_exp where profession_id in (?, ?)",
                "it-ple-pa", "it-ple-pb");
    }

    /**
     * 背包容量的单位是**体积**（Q-41），所以每个物品也必须能记体积——
     * 否则「不得超过容量」这条规则根本算不出来。两个列都必须是整型。
     */
    @Test
    void itemVolumeAndCapacityAreIntegers() {
        for (String col : List.of("VOLUME", "CAPACITY")) {
            assertThat(jdbc.queryForMap(
                    "select data_type from information_schema.columns "
                            + "where table_name = 'T_ITEM' and column_name = ?", col)
                    .get("DATA_TYPE")).as("%s 应为整型", col).isEqualTo("INTEGER");
        }
    }

    private void insertProfessionLevelExp(String id, String professionId, int level, int requiredExp) {
        jdbc.update("insert into public.t_profession_level_exp "
                        + "(profession_level_exp_id, profession_id, profession_level, required_exp, status) "
                        + "values (?, ?, ?, ?, 'ENABLED')",
                id, professionId, level, requiredExp);
    }

    // ---------------- 地图与建筑（T_MAP / T_MAP_CELL / T_BUILDING / T_BUILDING_CELL /
    //                                T_MAP_BUILDING / T_MAP_BUILDING_CELL / T_BUILDING_SHARE） ----------------

    /**
     * 这七张表的「表注释 + 字段注释逐字」一次性核对——写法与上面那批新表一致，
     * 理由相同：改设计源时漏改其中一张最容易发生，而失败信息里带表名就够定位。
     */
    @Test
    void mapAndBuildingChineseCommentsLandedVerbatim() {
        record ExpectedTable(String table, String tableRemark, List<String> columnRemarks) {}

        List<ExpectedTable> expected = List.of(
                new ExpectedTable("T_MAP", "地图（章节的地图；n 行 × m 列的格子网格，一个章节一张地图）", List.of(
                        "地图ID",
                        "所属章节（存章节的 chapter_id；一个章节一张地图）",
                        "地图名", "行数 n", "列数 m", "地图类型（取字典 MAP_TYPE）",
                        "地图属性对战斗的影响（规则相关，先用文本描述）",
                        "状态：启用 / 停用（取字典 ENABLE_STATUS）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_MAP_CELL",
                        "地图格子（地图自身的每一格；一行一格，指落位建筑之前的地形）", List.of(
                        "格子ID", "所属地图（存地图的 map_id）", "行号（从 0 起）", "列号（从 0 起）",
                        "格子类型（取字典 MAP_CELL_TYPE）",
                        "是否可以到达：0 不可到达 / 1 可通行",
                        "进入这一格消耗的体力点（不可到达的格子该值无意义）",
                        "这一格的属性对战斗的影响（规则相关，先用文本描述）",
                        "状态：启用 / 停用（取字典 ENABLE_STATUS）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_BUILDING",
                        "建筑（店家创建的可复用建筑；由若干格子构成，可跨地图复用）", List.of(
                        "建筑ID",
                        "所有者（存用户表的 user_id，该用户 user_type = SHOP 或 ADMIN）",
                        "建筑名", "建筑说明",
                        "是否可被摧毁：0 不可摧毁 / 1 可摧毁",
                        "状态：启用 / 停用（取字典 ENABLE_STATUS）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_BUILDING_CELL",
                        "建筑格子（建筑的形状定义：相对建筑左上角的坐标；落位时逐格复制到地图上）", List.of(
                        "格子ID", "所属建筑（存建筑的 building_id）",
                        "局部行号（相对建筑左上角，从 0 起）",
                        "局部列号（相对建筑左上角，从 0 起）",
                        "格子类型（取字典 MAP_CELL_TYPE）",
                        "是否可以到达：0 不可到达 / 1 可通行",
                        "进入这一格消耗的体力点（不可到达的格子该值无意义）",
                        "这一格的属性对战斗的影响（规则相关，先用文本描述）",
                        "是否出入口：0 不是 / 1 是（建筑至少要有一个格子是出入口）",
                        "状态：启用 / 停用（取字典 ENABLE_STATUS）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_MAP_BUILDING",
                        "建筑落位（某个建筑摆到某张地图上的一次摆放；格子由落位时物化，整栋一起被摧毁）", List.of(
                        "落位ID", "所在地图（存地图的 map_id）", "建筑（存建筑的 building_id）",
                        "落位左上角所在行号", "落位左上角所在列号",
                        "状态：完好 / 已摧毁 / 已撤下（取字典 MAP_BUILDING_STATUS）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_MAP_BUILDING_CELL",
                        "落位格子（建筑落位时逐格物化出来的格子；摆放那一刻从建筑复制，之后与建筑定义脱钩）",
                        List.of(
                        "格子ID", "所属落位（存落位的 map_building_id）",
                        "行号（地图上的绝对行号）", "列号（地图上的绝对列号）",
                        "格子类型（取字典 MAP_CELL_TYPE）",
                        "是否可以到达：0 不可到达 / 1 可通行",
                        "进入这一格消耗的体力点（不可到达的格子该值无意义）",
                        "这一格的属性对战斗的影响（规则相关，先用文本描述）",
                        "是否出入口：0 不是 / 1 是（物化时从建筑格子复制）",
                        "状态：启用 / 停用（取字典 ENABLE_STATUS）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")),
                new ExpectedTable("T_BUILDING_SHARE",
                        "建筑授权（建筑所有者允许别的店家复制自己的建筑）", List.of(
                        "授权记录ID", "被授权的建筑（存建筑的 building_id）",
                        "授权者（存用户表的 user_id，必须是建筑所有者）",
                        "被授权者（存用户表的 user_id；拿到后可复制一份归自己）",
                        "状态：有效 / 已撤回（取字典 SHARE_STATUS）",
                        "创建时间", "最后修改时间",
                        "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）")));

        for (ExpectedTable t : expected) {
            assertThat(tableExists(t.table())).as("%s 应由启动脚本建出", t.table()).isTrue();
            assertThat(columnRemarks(t.table())).as("%s 的字段注释", t.table())
                    .containsExactlyElementsOf(t.columnRemarks());
            assertThat(jdbc.queryForObject(
                    "select remarks from information_schema.tables where table_name = ?",
                    String.class, t.table())).as("%s 的表注释", t.table()).isEqualTo(t.tableRemark());
        }
    }

    @Test
    void mapAndBuildingTablesAreCreatedByStartupScript() {
        for (String table : List.of("T_MAP", "T_MAP_CELL", "T_BUILDING", "T_BUILDING_CELL",
                "T_MAP_BUILDING", "T_MAP_BUILDING_CELL", "T_BUILDING_SHARE")) {
            assertThat(tableExists(table)).as("%s 应由启动脚本建出", table).isTrue();
        }
    }

    /** 「每一个章节都应该有一张地图」——唯一约束真的拦得住。 */
    @Test
    void oneChapterHasExactlyOneMap() {
        insertMap("it-map-1", "it-map-ch");

        assertThatThrownBy(() -> insertMap("it-map-2", "it-map-ch"))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("delete from public.t_map where chapter_id = ?", "it-map-ch");
    }

    /** 反过来的守卫：不同章节各有各的地图，别把约束加过头。 */
    @Test
    void differentChaptersCanHaveTheirOwnMaps() {
        insertMap("it-map-3", "it-map-cha");
        insertMap("it-map-4", "it-map-chb");

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_map where chapter_id in (?, ?)",
                Integer.class, "it-map-cha", "it-map-chb")).isEqualTo(2);

        jdbc.update("delete from public.t_map where chapter_id in (?, ?)", "it-map-cha", "it-map-chb");
    }

    /** 「地图是 n×m 的格子」：同一张地图里同一个坐标只能有一格。 */
    @Test
    void oneCellPerCoordinateOnAMap() {
        insertMapCell("it-mc-1", "it-mc-map", 0, 0, "GRASS", 1, 1);

        assertThatThrownBy(() -> insertMapCell("it-mc-2", "it-mc-map", 0, 0, "OBSTACLE", 0, 0))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("delete from public.t_map_cell where map_id = ?", "it-mc-map");
    }

    /** 反过来的守卫：同一个坐标在不同地图上各有一格，互不影响。 */
    @Test
    void sameCoordinateOnDifferentMapsIsIndependent() {
        insertMapCell("it-mc-3", "it-mc-mapa", 0, 0, "GRASS", 1, 1);
        insertMapCell("it-mc-4", "it-mc-mapb", 0, 0, "OBSTACLE", 0, 0);

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_map_cell where row_no = 0 and col_no = 0 "
                        + "and map_id in (?, ?)",
                Integer.class, "it-mc-mapa", "it-mc-mapb")).isEqualTo(2);

        jdbc.update("delete from public.t_map_cell where map_id in (?, ?)", "it-mc-mapa", "it-mc-mapb");
    }

    /** 建筑的形状里，同一个局部坐标只能有一格。 */
    @Test
    void oneCellPerCoordinateInABuilding() {
        insertBuildingCell("it-bc-1", "it-bc-bld", 0, 0, 1);

        assertThatThrownBy(() -> insertBuildingCell("it-bc-2", "it-bc-bld", 0, 0, 0))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("delete from public.t_building_cell where building_id = ?", "it-bc-bld");
    }

    /**
     * 口径守卫：建筑**跨地图复用**——所以建筑模板上不该出现地图 / 章节 / 地图格子的列。
     * 与「角色卡是卡主名下的全局资产」那条守卫同源：挂到某一张图上，就退化成只能用于那一张。
     */
    @Test
    void buildingIsReusableAcrossMaps() {
        assertThat(jdbc.queryForList(
                "select column_name from information_schema.columns where table_name = 'T_BUILDING' "
                        + "and column_name in ('MAP_ID', 'CHAPTER_ID', 'MAP_CELL_ID', 'MAP_BUILDING_ID')",
                String.class)).as("建筑上不该有地图 / 章节的挂载列").isEmpty();
    }

    /**
     * 口径守卫：**落位不因为「这个建筑在别处摆过」而被拦**——同一个建筑可以摆到多张地图上，
     * 同一张地图上不同位置也能各摆一份。这条守的是「别把唯一约束加过头」。
     */
    @Test
    void oneBuildingCanBePlacedManyTimes() {
        insertMapBuilding("it-mb-1", "it-mb-map1", "it-mb-bld", 0, 0);
        insertMapBuilding("it-mb-2", "it-mb-map1", "it-mb-bld", 5, 5);
        insertMapBuilding("it-mb-3", "it-mb-map2", "it-mb-bld", 0, 0);

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_map_building where building_id = ?",
                Integer.class, "it-mb-bld")).isEqualTo(3);

        jdbc.update("delete from public.t_map_building where building_id = ?", "it-mb-bld");
    }

    /** 落位物化：同一个落位里同一个坐标只能有一格。 */
    @Test
    void oneMaterializedCellPerCoordinateInAPlacement() {
        insertMapBuildingCell("it-mbc-1", "it-mbc-mb", 0, 0);

        assertThatThrownBy(() -> insertMapBuildingCell("it-mbc-2", "it-mbc-mb", 0, 0))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("delete from public.t_map_building_cell where map_building_id = ?", "it-mbc-mb");
    }

    /**
     * 口径守卫：地图格子与落位格子是**两层**（跨表决策 29）——
     * 地图自身地形在 `T_MAP_CELL`，落位物化的结果在 `T_MAP_BUILDING_CELL`。
     * 往 `T_MAP_CELL` 加建筑列，会让「这一格是什么」立刻有两个来源，
     * 而「同一件事只留一个来源」正是当初删掉 `T_CAMPAIGN.current_chapter_id` 的理由。
     */
    @Test
    void mapCellCarriesNoBuildingColumns() {
        assertThat(jdbc.queryForList(
                "select column_name from information_schema.columns where table_name = 'T_MAP_CELL' "
                        + "and column_name in ('BUILDING_ID', 'MAP_BUILDING_ID', 'IS_ENTRANCE')",
                String.class)).as("地图格子上不该有建筑列").isEmpty();
    }

    /**
     * 口径守卫：落位格子**不存 `map_id`**（「它属于哪张地图」由落位推出）。
     * 与「关联表不存卡主快照」同源：存一份就多一处要对齐。
     */
    @Test
    void materializedCellDoesNotDuplicateMapId() {
        assertThat(jdbc.queryForList(
                "select column_name from information_schema.columns "
                        + "where table_name = 'T_MAP_BUILDING_CELL' "
                        + "and column_name in ('MAP_ID', 'MAP_ROW_NO', 'MAP_COL_NO')",
                String.class)).as("落位格子不该重复存地图标识").isEmpty();
    }

    /** 同一建筑授权给同一店家只留一条（撤回后重新授权是改状态，不新增行——与剧本分享同型）。 */
    @Test
    void buildingCannotBeSharedTwiceToTheSameShop() {
        insertBuildingShare("it-bs-1", "it-bs-bld", "it-bs-owner", "it-bs-shop");

        assertThatThrownBy(() -> insertBuildingShare("it-bs-2", "it-bs-bld", "it-bs-owner", "it-bs-shop"))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("delete from public.t_building_share where building_id = ?", "it-bs-bld");
    }

    /** 反过来的守卫：同一建筑当然可以授权给不同店家。 */
    @Test
    void sameBuildingCanBeSharedToDifferentShops() {
        insertBuildingShare("it-bs-3", "it-bs-bld2", "it-bs-owner", "it-bs-shop-a");
        insertBuildingShare("it-bs-4", "it-bs-bld2", "it-bs-owner", "it-bs-shop-b");

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_building_share where building_id = ?",
                Integer.class, "it-bs-bld2")).isEqualTo(2);

        jdbc.update("delete from public.t_building_share where building_id = ?", "it-bs-bld2");
    }

    /**
     * 口径守卫（Q-42 这一轮**只答了体力点**）：体力点拆成了当前 + 上限，
     * 而心灵点 / 职业点仍是单值——顺手把另外两个也拆开就是加过头，这里守住。
     */
    @Test
    void onlyStaminaPointGotSplitInThisRound() {
        assertThat(jdbc.queryForList(
                "select column_name from information_schema.columns where table_name = 'T_CHARACTER' "
                        + "and column_name in ('MAX_MIND_POINT', 'MAX_PROFESSION_POINT')",
                String.class)).as("心灵点 / 职业点这一轮没有被拆分").isEmpty();

        // 反过来：体力点确实拆了，两列都是整型
        for (String col : List.of("STAMINA_POINT", "MAX_STAMINA_POINT")) {
            assertThat(jdbc.queryForMap(
                    "select data_type from information_schema.columns "
                            + "where table_name = 'T_CHARACTER' and column_name = ?", col)
                    .get("DATA_TYPE")).as("%s 应为整型", col).isEqualTo("INTEGER");
        }
    }

    /** 格子的三个属性（可通行 / 移动消耗 / 是否出入口）都是整型——移动消耗这一轮明确是逐格不同。 */
    @Test
    void cellAttributesAreIntegers() {
        for (String table : List.of("T_MAP_CELL", "T_BUILDING_CELL", "T_MAP_BUILDING_CELL")) {
            for (String col : List.of("PASSABLE", "MOVE_COST")) {
                assertThat(jdbc.queryForMap(
                        "select data_type from information_schema.columns "
                                + "where table_name = ? and column_name = ?", table, col)
                        .get("DATA_TYPE")).as("%s.%s 应为整型", table, col).isEqualTo("INTEGER");
            }
        }

        for (String table : List.of("T_BUILDING_CELL", "T_MAP_BUILDING_CELL")) {
            assertThat(jdbc.queryForMap(
                    "select data_type from information_schema.columns "
                            + "where table_name = ? and column_name = 'IS_ENTRANCE'", table)
                    .get("DATA_TYPE")).as("%s.IS_ENTRANCE 应为整型", table).isEqualTo("INTEGER");
        }
    }

    private void insertMap(String id, String chapterId) {
        jdbc.update("insert into public.t_map "
                        + "(map_id, chapter_id, map_name, row_count, col_count, map_type, status) "
                        + "values (?, ?, '测试地图', 3, 3, 'OUTDOOR', 'ENABLED')",
                id, chapterId);
    }

    private void insertMapCell(String id, String mapId, int row, int col,
                               String cellType, int passable, int moveCost) {
        jdbc.update("insert into public.t_map_cell "
                        + "(map_cell_id, map_id, row_no, col_no, cell_type, passable, move_cost, status) "
                        + "values (?, ?, ?, ?, ?, ?, ?, 'ENABLED')",
                id, mapId, row, col, cellType, passable, moveCost);
    }

    private void insertBuildingCell(String id, String buildingId, int row, int col, int entrance) {
        jdbc.update("insert into public.t_building_cell "
                        + "(building_cell_id, building_id, row_no, col_no, cell_type, passable, move_cost,"
                        + " is_entrance, status) values (?, ?, ?, ?, 'GRASS', 1, 1, ?, 'ENABLED')",
                id, buildingId, row, col, entrance);
    }

    private void insertMapBuilding(String id, String mapId, String buildingId, int row, int col) {
        jdbc.update("insert into public.t_map_building "
                        + "(map_building_id, map_id, building_id, origin_row, origin_col, status) "
                        + "values (?, ?, ?, ?, ?, 'INTACT')",
                id, mapId, buildingId, row, col);
    }

    private void insertMapBuildingCell(String id, String mapBuildingId, int row, int col) {
        jdbc.update("insert into public.t_map_building_cell "
                        + "(map_building_cell_id, map_building_id, row_no, col_no, cell_type, passable,"
                        + " move_cost, is_entrance, status) values (?, ?, ?, ?, 'GRASS', 1, 1, 0, 'ENABLED')",
                id, mapBuildingId, row, col);
    }

    private void insertBuildingShare(String id, String buildingId, String fromUser, String toUser) {
        jdbc.update("insert into public.t_building_share "
                        + "(share_id, building_id, from_user_id, to_user_id, status) "
                        + "values (?, ?, ?, ?, 'ACTIVE')",
                id, buildingId, fromUser, toUser);
    }

    // ---------------- T_ATTR_VALUE 属性值（地图与格子的属性 × 数值） ----------------

    /**
     * 通用属性值子表（Q-60 的落点）：**属性是一列码值，不是一个列名**——
     * 规则定稿后要加「士气修正」这类属性，只加一条字典码值，不用迁移表。
     *
     * 它是**多态**的（`owner_type` + `owner_id` 指向四处「带属性的东西」），所以在 ER 图里
     * **只是一张孤立实体、不连任何关系线**：一条 `owner_id` 连到四张表，硬连线会误导人
     * ——与「字典只在图下方用一句话说明」是同一条理由。
     */
    @Test
    void attrValueTableIsCreatedByStartupScript() {
        assertThat(tableExists("T_ATTR_VALUE")).isTrue();

        assertThat(columnRemarks("T_ATTR_VALUE")).containsExactly(
                "记录ID",
                "主体类型：地图 / 地图格子 / 建筑格子 / 落位格子（取字典 ATTR_OWNER_TYPE）",
                "主体ID（按 owner_type 指向 T_MAP / T_MAP_CELL / T_BUILDING_CELL / T_MAP_BUILDING_CELL 的主键）",
                "属性（取字典 MAP_ATTR，如命中修正 / 伤害修正）",
                "属性数值（可为负）",
                "状态：启用 / 停用（取字典 ENABLE_STATUS）",
                "创建时间", "最后修改时间",
                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）");

        assertThat(jdbc.queryForObject(
                "select remarks from information_schema.tables where table_name = 'T_ATTR_VALUE'",
                String.class)).isEqualTo(
                "属性值（地图与格子的属性 × 数值；规则定稿后加属性只加字典码值，不用迁移表）");

        Map<String, Object> numValue = jdbc.queryForMap(
                "select data_type, numeric_precision, numeric_scale from information_schema.columns "
                        + "where table_name = 'T_ATTR_VALUE' and column_name = 'NUM_VALUE'");
        assertThat(numValue.get("DATA_TYPE")).as("属性数值应为数值型").isEqualTo("NUMERIC");
        assertThat(number(numValue, "NUMERIC_PRECISION")).isEqualTo(18);
        assertThat(number(numValue, "NUMERIC_SCALE")).isEqualTo(2);
    }

    /** 同一个主体上的同一个属性只留一条——改数值是改这一行，不是新增一行。 */
    @Test
    void oneValuePerSubjectAndAttribute() {
        insertAttrValue("it-av-1", "MAP_CELL", "it-av-cell", "HIT", 2);

        assertThatThrownBy(() -> insertAttrValue("it-av-2", "MAP_CELL", "it-av-cell", "HIT", 3))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("delete from public.t_attr_value where owner_id = ?", "it-av-cell");
    }

    /** 反过来的守卫：不同主体 / 不同属性 / 不同主体类型各能各有一条，别把约束加过头。 */
    @Test
    void differentSubjectsAndAttributesCoexist() {
        insertAttrValue("it-av-3", "MAP_CELL", "it-av-cell2", "HIT", 1);
        insertAttrValue("it-av-4", "MAP_CELL", "it-av-cell2", "DAMAGE", 2);
        insertAttrValue("it-av-5", "MAP", "it-av-cell2", "HIT", 3);
        insertAttrValue("it-av-6", "MAP_BUILDING_CELL", "it-av-cell2", "HIT", 4);

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_attr_value where owner_id = ?",
                Integer.class, "it-av-cell2")).isEqualTo(4);

        jdbc.update("delete from public.t_attr_value where owner_id = ?", "it-av-cell2");
    }

    /**
     * 口径守卫：属性表用**两列**（`owner_type` + `owner_id`）表达「挂在谁身上」，
     * 不是给四张表各开一列（`map_cell_id` / `building_cell_id` / …）——
     * 那样每多一处「带属性的东西」就要加一列、改一次表。
     */
    @Test
    void attrValueUsesPolymorphicOwnerInsteadOfFourColumns() {
        assertThat(jdbc.queryForList(
                "select column_name from information_schema.columns where table_name = 'T_ATTR_VALUE' "
                        + "and column_name in ('MAP_ID', 'MAP_CELL_ID', 'BUILDING_CELL_ID',"
                        + " 'MAP_BUILDING_CELL_ID', 'BUILDING_ID')",
                String.class)).as("属性表不该给四张表各开一列").isEmpty();
    }

    /**
     * 口径守卫：**移动消耗不在属性表里**——它已经有格子上的 `move_cost` 列（决策 30），
     * 再放一个「移动消耗修正」就是同一个事实两个来源。
     */
    @Test
    void movementCostIsNotAnAttributeCode() {
        assertThat(jdbc.queryForList(
                "select item_code from public.t_dict_item where dict_type = 'MAP_ATTR' "
                        + "and (item_code like '%MOVE%' or item_code like '%COST%')",
                String.class)).as("移动消耗该走 move_cost 列，不该进属性字典").isEmpty();
    }

    private void insertAttrValue(String id, String ownerType, String ownerId, String attrCode, int numValue) {
        jdbc.update("insert into public.t_attr_value "
                        + "(attr_value_id, owner_type, owner_id, attr_code, num_value, status) "
                        + "values (?, ?, ?, ?, ?, 'ENABLED')",
                id, ownerType, ownerId, attrCode, numValue);
    }

    // ---------------- ：T_RACE_ATTR 种族数值 ----------------

    /**
     * 的新表（契约 §25.1 / §25.7）：建表存在、五列 `INTEGER`、主键是 `race_id`。
     *
     * 为什么连「可空」也钉住：§4.5 第 1 条的口径是「行不存在**或列为 NULL**按 0 读」，
     * 一旦有人把某列改成 `not null` 并顺手补个默认值 0，「没填过」与「填了 0」就分不开，
     * 维护接口的「缺省 = NULL」（§25.5）也再写不出来。
     */
    @Test
    void raceAttrTableIsCreatedByStartupScript() {
        assertThat(tableExists("T_RACE_ATTR")).isTrue();

        for (String column : List.of("STRENGTH", "CONSTITUTION", "SPIRIT", "AGILITY", "CHARM")) {
            Map<String, Object> meta = jdbc.queryForMap(
                    "select data_type, is_nullable from information_schema.columns "
                            + "where table_name = 'T_RACE_ATTR' and column_name = ?",
                    column);
            assertThat(meta.get("DATA_TYPE")).as("%s 应为整型", column).isEqualTo("INTEGER");
            assertThat(meta.get("IS_NULLABLE")).as("%s 应可空（NULL 按 0 读）", column).isEqualTo("YES");
        }

        assertThat(jdbc.queryForList(
                "select k.column_name from information_schema.key_column_usage k "
                        + "join information_schema.table_constraints t "
                        + "on t.constraint_name = k.constraint_name and t.table_name = k.table_name "
                        + "where t.table_name = 'T_RACE_ATTR' and t.constraint_type = 'PRIMARY KEY' "
                        + "order by k.ordinal_position",
                String.class)).as("主键应当只有 race_id 一列").containsExactly("RACE_ID");
    }

    /** 一种族一行：`race_id` 是主键，重复插入必须被数据库拦下（不是靠应用层记得先查）。 */
    @Test
    void oneAttrRowPerRace() {
        jdbc.update("insert into public.t_race_attr (race_id, strength) values (?, ?)", "it-ra-1", 5);

        assertThatThrownBy(() -> jdbc.update(
                "insert into public.t_race_attr (race_id, strength) values (?, ?)", "it-ra-1", 6))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("delete from public.t_race_attr where race_id = ?", "it-ra-1");
    }

    /** 新表的中文说明逐字核对（照 `newTablesChineseCommentsLandedVerbatim` 的同一条纪律）。 */
    @Test
    void raceAttrChineseCommentsLandedVerbatim() {
        assertThat(tableRemark("T_RACE_ATTR")).isEqualTo(
                "种族数值（五项属性的种族初始值；每种族一行，行或列为空按 0 读；由管理员维护）");

        assertThat(columnRemarks("T_RACE_ATTR")).containsExactly(
                "种族（存种族表的 race_id；一种族一行）",
                "力量种族值（为空按 0 读）",
                "体质种族值（为空按 0 读）",
                "精神种族值（为空按 0 读）",
                "敏捷种族值（为空按 0 读）",
                "魅力种族值（为空按 0 读）",
                "创建时间", "最后修改时间",
                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）");
    }

    // ---------------- ：战斗 3 表 + 「不可战斗」状态列 ----------------

    private String tableRemark(String table) {
        return jdbc.queryForObject(
                "select remarks from information_schema.tables where table_name = ?", String.class, table);
    }

    // ---------------- ：T_SHOP_GROUP 店家分组 + T_USER.group_id ----------------

    /**
     * （D40，契约 §29.2）：新表 `T_SHOP_GROUP` 的形态与两个索引。
     *
     * 「组名唯一」是**唯一索引**而不是应用层判重：停用组也占名，所以唯一约束不能带
     * `status = ENABLED` 条件；`T_USER.group_id` 按要求是**普通索引**（`idx_t_user_group_id`）。
     */
    @Test
    void shopGroupTableIsCreatedWithDesignShape() {
        assertThat(tableExists("T_SHOP_GROUP")).isTrue();

        Map<String, Object> groupName = jdbc.queryForMap(
                "select data_type, character_maximum_length from information_schema.columns "
                        + "where table_name = 'T_SHOP_GROUP' and column_name = 'GROUP_NAME'");
        assertThat(groupName.get("DATA_TYPE")).isEqualTo("CHARACTER VARYING");
        assertThat(number(groupName, "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(200);

        assertThat(jdbc.queryForList(
                "select index_name from information_schema.indexes "
                        + "where table_name = 'T_SHOP_GROUP' and index_type_name = 'UNIQUE INDEX'",
                String.class))
                .as("组名唯一（停用组也占名）").contains("UQ_T_SHOP_GROUP_GROUP_NAME");

        assertThat(jdbc.queryForList(
                "select index_name from information_schema.indexes "
                        + "where table_name = 'T_USER' and index_name = 'IDX_T_USER_GROUP_ID'",
                String.class))
                .as("T_USER.group_id 要求普通索引").isNotEmpty();
    }

    /** 新表的中文说明逐字核对（表注释 + 全部字段注释）。 */
    @Test
    void shopGroupChineseCommentsLandedVerbatim() {
        assertThat(tableRemark("T_SHOP_GROUP"))
                .isEqualTo("店家分组（管理员维护；注册与建店家必须选组；组名唯一，停用组也占名）");

        assertThat(columnRemarks("T_SHOP_GROUP")).containsExactly(
                "分组ID",
                "分组名（唯一；停用组也占名）",
                "状态：启用 / 停用（取字典 ENABLE_STATUS）",
                "创建时间", "最后修改时间",
                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）");
    }

    /** （D33，契约 §30.2）新表的中文说明逐字核对（表注释 + 全部 11 列注释）。 */
    @Test
    void operationLogChineseCommentsLandedVerbatim() {
        assertThat(tableRemark("T_OPERATION_LOG"))
                .isEqualTo("操作日志（关键写操作的留痕；本批只写不读，D34 仓库容量调整复用）");

        assertThat(columnRemarks("T_OPERATION_LOG")).containsExactly(
                "日志ID",
                "操作人（user_id）",
                "动作类别（取字典 OPERATION_ACTION）",
                "目标类型（如 MAP_BUILDING / WAREHOUSE / USER）",
                "目标主键（按 target_type 解释）",
                "附加说明（JSON 文本：本批写 mapId / mapName / buildingName 等）",
                "创建时间（= 操作发生时间）",
                "最后修改时间",
                "备用字段1（用途待定）",
                "备用字段2（用途待定）",
                "备用字段3（用途待定）");
    }

    /** 新表真的被建出来，且两条设计索引都在（`generate.mjs --check` 只看设计源与脚本，看不到运行时库）。 */
    @Test
    void operationLogTableAndIndexesAreCreatedByStartupScript() {
        assertThat(tableExists("T_OPERATION_LOG")).isTrue();

        List<String> indexes = jdbc.queryForList(
                "select index_name from information_schema.indexes where table_name = 'T_OPERATION_LOG'",
                String.class);
        assertThat(indexes).anyMatch(name -> "IDX_T_OPERATION_LOG_01".equalsIgnoreCase(name));
        assertThat(indexes).anyMatch(name -> "IDX_T_OPERATION_LOG_02".equalsIgnoreCase(name));
    }

    /**
     * （D34，契约 §31.2）：两张新表的中文说明逐字核对（表注释 + 全部列注释）。
     *
     * `T_WAREHOUSE` 8 列、`T_WAREHOUSE_ITEM` 9 列——列数本身就是口径：
     * 仓库**没有** `used_volume` 列（已占体积实时算），物品行**没有** `equip_slot` 列
     * （仓库里的东西不装备）。注释逐字钉住，是为了让「字段说明改了但库里没跟上」的漂移能被发现。
     */
    @Test
    void warehouseChineseCommentsLandedVerbatim() {
        assertThat(tableRemark("T_WAREHOUSE"))
                .isEqualTo("玩家仓库（每玩家一个；容量默认 100，店家/管理员可调 0~999；D34）");
        assertThat(columnRemarks("T_WAREHOUSE")).containsExactly(
                "仓库ID",
                "玩家（存用户表的 user_id；每玩家一行）",
                "仓库容量（体积上限；0~999，默认 100）",
                "创建时间", "最后修改时间",
                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）");

        assertThat(tableRemark("T_WAREHOUSE_ITEM"))
                .isEqualTo("仓库物品（可堆叠物品同一仓库只保留一行；已移除的行置 REMOVED，不物理删除；D34）");
        assertThat(columnRemarks("T_WAREHOUSE_ITEM")).containsExactly(
                "仓库物品ID",
                "仓库ID",
                "物品ID",
                "数量（可堆叠累加；不可堆叠恒 1）",
                "状态：持有中 / 已移除（取字典 HOLD_STATUS）",
                "创建时间", "最后修改时间",
                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）");
    }

    /**
     * 新表真的被建出来，且设计源里的索引都在。
     *
     * `uq_t_warehouse_user_id` 必须存在，否则「每玩家一个仓库」只剩应用层自觉：
     * 懒建的并发请求会建出第二个仓库，两个仓库各算各的已占体积。
     * `T_WAREHOUSE_ITEM` 刻意**没有** `(warehouse_id, item_id)` 唯一索引（不可堆叠物品允许同物品多行），
     * 这里只钉两条普通索引。
     */
    @Test
    void warehouseTablesAndIndexesAreCreatedByStartupScript() {
        assertThat(tableExists("T_WAREHOUSE")).isTrue();
        assertThat(tableExists("T_WAREHOUSE_ITEM")).isTrue();

        assertThat(jdbc.queryForList(
                "select index_name from information_schema.indexes "
                        + "where table_name = 'T_WAREHOUSE' and index_type_name = 'UNIQUE INDEX'",
                String.class))
                .as("每玩家一个仓库：user_id 必须是唯一索引").contains("UQ_T_WAREHOUSE_USER_ID");

        List<String> indexes = jdbc.queryForList(
                "select index_name from information_schema.indexes where table_name = 'T_WAREHOUSE_ITEM'",
                String.class);
        assertThat(indexes).anyMatch(name -> "IDX_T_WAREHOUSE_ITEM_01".equalsIgnoreCase(name));
        assertThat(indexes).anyMatch(name -> "IDX_T_WAREHOUSE_ITEM_02".equalsIgnoreCase(name));
    }

    // ---------------- ：T_ITEM.is_currency + 价格表 / 交易两表 ----------------

    /**
     * （D41，契约 §32.2）：三张新表真的建出来，唯一约束与三条索引都在。
     *
     * `uq_t_item_price_01 (shop_id, item_id, currency_item_id)` 是「一个店家对同一对 (物品, 货币)
     * 只有一行」的最终防线（改价必须走 upsert，不能新插一行）；另外三条索引分别服务
     * 「玩家商店聚合最低价」与「我发起的 / 待我确认的交易」两条列表查询。
     */
    @Test
    void batch25TablesAndIndexesAreCreatedByStartupScript() {
        assertThat(tableExists("T_ITEM_PRICE")).isTrue();
        assertThat(tableExists("T_TRADE")).isTrue();
        assertThat(tableExists("T_TRADE_DETAIL")).isTrue();

        assertThat(jdbc.queryForList(
                "select index_name from information_schema.indexes "
                        + "where table_name = 'T_ITEM_PRICE' and index_type_name = 'UNIQUE INDEX'",
                String.class))
                .as("(shop_id,item_id,currency_item_id) 必须唯一（校验第 48 条）")
                .contains("UQ_T_ITEM_PRICE_01");
        assertThat(jdbc.queryForList(
                "select index_name from information_schema.indexes where table_name = 'T_ITEM_PRICE'",
                String.class))
                .anyMatch(name -> "IDX_T_ITEM_PRICE_02".equalsIgnoreCase(name));

        List<String> tradeIndexes = jdbc.queryForList(
                "select index_name from information_schema.indexes where table_name = 'T_TRADE'",
                String.class);
        assertThat(tradeIndexes).anyMatch(name -> "IDX_T_TRADE_01".equalsIgnoreCase(name));
        assertThat(tradeIndexes).anyMatch(name -> "IDX_T_TRADE_02".equalsIgnoreCase(name));

        assertThat(jdbc.queryForList(
                "select index_name from information_schema.indexes where table_name = 'T_TRADE_DETAIL'",
                String.class))
                .anyMatch(name -> "IDX_T_TRADE_DETAIL_01".equalsIgnoreCase(name));
    }

    /** 三张新表的中文说明逐字核对（表注释 + 全部 10 + 10 + 10 列注释）。 */
    @Test
    void batch25ChineseCommentsLandedVerbatim() {
        assertThat(tableRemark("T_ITEM_PRICE"))
                .isEqualTo("物品价格表（物品 × 货币物品 → 单价；店家只能维护自己的价；D41）");
        assertThat(columnRemarks("T_ITEM_PRICE")).containsExactly(
                "价格行ID",
                "店家（存用户表的 user_id，必须是 SHOP 账号）",
                "物品ID（T_ITEM）",
                "货币物品ID（T_ITEM，is_currency = 1）",
                "单价（正整数，单位 = 该货币物品的数量）",
                "创建时间", "最后修改时间",
                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）");

        assertThat(tableRemark("T_TRADE"))
                .isEqualTo("交易主记录（购买 / 出售 / 玩家间交易共用；购买出售即时完成，玩家间先待确认；"
                        + "只增不改，不退款不撤销；D41）");
        assertThat(columnRemarks("T_TRADE")).containsExactly(
                "交易ID（玩家间交易也用它承载待确认记录）",
                "交易类型：购买 / 出售 / 玩家间交易（取字典 TRADE_TYPE）",
                "发起人（购买 / 出售 = 玩家；玩家间 = 发起方）",
                "对方（玩家间交易 = 对方玩家；购买 / 出售 = 空 = 系统方）",
                "状态：待确认 / 已完成 / 已拒绝（取字典 TRADE_STATUS；购买出售直接已完成）",
                "创建时间（发起时间）",
                "最后修改时间（确认 / 拒绝时间）",
                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）");

        assertThat(tableRemark("T_TRADE_DETAIL"))
                .isEqualTo("交易明细（方向相对发起人：给出 / 收到；记录物品与数量，D41）");
        assertThat(columnRemarks("T_TRADE_DETAIL")).containsExactly(
                "明细ID",
                "交易ID（T_TRADE）",
                "方向（相对发起人）：收到 / 给出（取字典 TRADE_DIRECTION）",
                "物品ID（T_ITEM；可以是货币物品；技能 / 天赋买卖时为空）",
                // 契约 §68.2（技能 / 天赋可上架商城）：两列插在 item_id 之后、quantity 之前
                "能力类型：技能 / 天赋（取字典 ABILITY_TYPE；物品交易时为空；D91）",
                "能力定义ID（按 ability_type 指向 T_SKILL.skill_id 或 T_TALENT.talent_id；物品交易时为空；D91）",
                "数量（正整数）",
                "创建时间", "最后修改时间",
                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）");
    }

    /**
     * 校验第 48 条的数据库侧：唯一键是**三元组** (shop_id, item_id, currency_item_id)。
     *
     * 同一店家同一对 (物品, 货币) 插两次必须被拦（服务层 upsert 因此可以先查后写）；
     * 换店家或换货币就是另一行——这正是「同一物品可被多个店家各定各价」的结构基础。
     */
    @Test
    void itemPriceUniqueConstraintIsPerShopItemCurrency() {
        insertPrice("it-ip-1", "it-ip-shop", "it-ip-item", "it-ip-cur", 10);

        assertThatThrownBy(() -> insertPrice("it-ip-2", "it-ip-shop", "it-ip-item", "it-ip-cur", 20))
                .isInstanceOf(DataIntegrityViolationException.class);

        // 换店家 / 换货币都能插进（唯一键是三元组，不是二元组）
        insertPrice("it-ip-3", "it-ip-shop2", "it-ip-item", "it-ip-cur", 20);
        insertPrice("it-ip-4", "it-ip-shop", "it-ip-item", "it-ip-cur2", 30);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_item_price where item_id = ?",
                Integer.class, "it-ip-item")).isEqualTo(3);

        jdbc.update("delete from public.t_item_price where item_id = ?", "it-ip-item");
    }

    /**
     * （契约 §32.2）：`T_ITEM.is_currency` 是可空整型（设计源未加 `not null`）。
     *
     * 刻意**不加 not null**：既有物品是此前建的，`is_currency` 为 NULL 时按 0 读
     * （「不是货币」），与 `T_RACE_ATTR` 的「行 / 列为空按 0 读」是同一条兼容纪律。
     */
    @Test
    void itemIsCurrencyColumnIsIntegerAndNullable() {
        Map<String, Object> meta = jdbc.queryForMap(
                "select data_type, is_nullable from information_schema.columns "
                        + "where table_name = 'T_ITEM' and column_name = 'IS_CURRENCY'");
        assertThat(meta.get("DATA_TYPE")).as("is_currency 应为整型").isEqualTo("INTEGER");
        assertThat(meta.get("IS_NULLABLE")).as("为兼容既有物品，允许 NULL（按 0 读）").isEqualTo("YES");
    }

    private void insertPrice(String id, String shopId, String itemId, String currencyItemId, int price) {
        jdbc.update("insert into public.t_item_price "
                        + "(price_id, shop_id, item_id, currency_item_id, price) "
                        + "values (?, ?, ?, ?, ?)",
                id, shopId, itemId, currencyItemId, price);
    }

    // ---------------- ：T_RACE_ABILITY / T_PROFESSION_ABILITY + 定义表加列 ----------------

    /**
     * （D44-a，契约 §36.2）：两张自带能力清单表真的建出来，且设计源里的索引都在。
     *
     * 唯一键是**三元组** `(owner_id, ability_type, ability_id)`：同一 owner 下同一个 id
     * 换个 `ability_type` 必须能进（天赋与技能是两套定义表）；而重复的同一三元组必须被拦——
     * 整体替换时"重新加入复用同一行"就靠它兜底，不能退化成插第二条。
     */
    @Test
    void batch29AbilityTablesAndIndexesAreCreatedByStartupScript() {
        assertThat(tableExists("T_RACE_ABILITY")).isTrue();
        assertThat(tableExists("T_PROFESSION_ABILITY")).isTrue();

        assertThat(jdbc.queryForList(
                "select index_name from information_schema.indexes where table_name = 'T_RACE_ABILITY'",
                String.class))
                .anyMatch(name -> "UQ_T_RACE_ABILITY".equalsIgnoreCase(name))
                .anyMatch(name -> "IDX_T_RACE_ABILITY_02".equalsIgnoreCase(name));
        assertThat(jdbc.queryForList(
                "select index_name from information_schema.indexes "
                        + "where table_name = 'T_PROFESSION_ABILITY'",
                String.class))
                .anyMatch(name -> "UQ_T_PROFESSION_ABILITY".equalsIgnoreCase(name))
                .anyMatch(name -> "IDX_T_PROFESSION_ABILITY_02".equalsIgnoreCase(name));

        // 唯一键真的拦重复：同一 (race, TALENT, talent-1) 插两次必须失败
        insertRaceAbilityRow("it-b29-ra-1", "it-b29-race", "TALENT", "it-b29-talent-1");
        assertThatThrownBy(() -> insertRaceAbilityRow(
                "it-b29-ra-2", "it-b29-race", "TALENT", "it-b29-talent-1"))
                .isInstanceOf(DataIntegrityViolationException.class);

        // 换 ability_type（同 id）能进——两张定义表的 id 空间独立
        insertRaceAbilityRow("it-b29-ra-3", "it-b29-race", "SKILL", "it-b29-talent-1");
        // 换 owner 能进——清单是"每个种族各自一份"
        insertRaceAbilityRow("it-b29-ra-4", "it-b29-race-2", "TALENT", "it-b29-talent-1");

        jdbc.update("delete from public.t_race_ability where race_id like 'it-b29-race%'");
    }

    /** （D44-a，契约 §36.2）两张新表的中文说明逐字核对（表注释 + 全部 10 列注释）。 */
    @Test
    void batch29ChineseCommentsLandedVerbatim() {
        assertThat(tableRemark("T_RACE_ABILITY"))
                .isEqualTo("种族自带能力清单（天赋 / 技能；停用行表示「不再作为自带来源」，不物理删除）");
        assertThat(columnRemarks("T_RACE_ABILITY")).containsExactly(
                "记录ID",
                "种族（存种族的 race_id）",
                "能力类型：TALENT 天赋 / SKILL 技能（取字典 ABILITY_TYPE）",
                "定义ID（按 ability_type 指向 T_TALENT.talent_id 或 T_SKILL.skill_id）",
                "状态：启用 / 停用（取字典 ENABLE_STATUS）；停用 = 不再作为自带来源",
                "创建时间", "最后修改时间",
                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）");

        assertThat(tableRemark("T_PROFESSION_ABILITY"))
                .isEqualTo("职业自带能力清单（天赋 / 技能；停用行表示「不再作为自带来源」，不物理删除）");
        assertThat(columnRemarks("T_PROFESSION_ABILITY")).containsExactly(
                "记录ID",
                "职业（存职业的 profession_id）",
                "能力类型：TALENT 天赋 / SKILL 技能（取字典 ABILITY_TYPE）",
                "定义ID（按 ability_type 指向 T_TALENT.talent_id 或 T_SKILL.skill_id）",
                "状态：启用 / 停用（取字典 ENABLE_STATUS）；停用 = 不再作为自带来源",
                "创建时间", "最后修改时间",
                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）");
    }

    /**
     * （D44-a，契约 §36.2）：三张既有定义表加列的类型与可空性。
     *
     * **全部可空**是刻意的：加列之前建的行没有这些列的值，靠「读侧兜底」兼容——
     * 技能类型为空的历史行不参与类型判定，职业 `skill_slot_limit` 为空按 3 读。
     * 一旦有人把它们改成 `not null`，"此前的行"就会在迁移时被拦下。
     */
    @Test
    void batch29DefinitionColumnsAreAdded() {
        // （批次 116 / 契约 §108）：天赋等级 / 类型取消——两列必须不存在
        assertThat(columnExists("T_TALENT", "TALENT_LEVEL")).isFalse();
        assertThat(columnExists("T_TALENT", "TALENT_TYPE")).isFalse();

        assertIntegerColumn("T_SKILL", "DAMAGE_VALUE");
        assertVarcharColumn("T_SKILL", "SKILL_TYPE", 64);
        // （批次 115 / 契约 §107）：技能等级取消——列必须不存在
        assertThat(columnExists("T_SKILL", "SKILL_LEVEL")).isFalse();
        // （契约 §39.6）：消耗从 T_SKILL 的两列搬进 T_SKILL_COST——旧两列**必须不存在**
        assertThat(tableExists("T_SKILL_COST")).isTrue();
        assertThat(columnExists("T_SKILL", "COST_POINT_TYPE")).isFalse();
        assertThat(columnExists("T_SKILL", "COST_AMOUNT")).isFalse();
        assertNewTableColumn("T_SKILL_COST", "SKILL_COST_ID", "CHARACTER VARYING", 32, "NO");
        assertNewTableColumn("T_SKILL_COST", "SKILL_ID", "CHARACTER VARYING", 32, "YES");
        assertNewTableColumn("T_SKILL_COST", "COST_TYPE", "CHARACTER VARYING", 64, "YES");
        assertNewTableColumn("T_SKILL_COST", "COST_AMOUNT", "INTEGER", null, "YES");
        assertNewTableColumn("T_SKILL_COST", "AMOUNT_MODE", "CHARACTER VARYING", 16, "YES");
        assertNewTableColumn("T_SKILL_COST", "ITEM_ID", "CHARACTER VARYING", 32, "YES");
        assertNewTableColumn("T_SKILL_COST", "ITEM_TYPE", "CHARACTER VARYING", 64, "YES");
        assertNewTableColumn("T_SKILL_COST", "SORT_NO", "INTEGER", null, "YES");

        // 的装配校验第 52 条读它；为空按 3 读，所以必须可空
        assertIntegerColumn("T_PROFESSION", "SKILL_SLOT_LIMIT");
    }

    private void insertRaceAbilityRow(String id, String raceId, String abilityType,
                                      String abilityId) {
        jdbc.update("insert into public.t_race_ability "
                        + "(race_ability_id, race_id, ability_type, ability_id, status) "
                        + "values (?, ?, ?, ?, 'ENABLED')",
                id, raceId, abilityType, abilityId);
    }

    private void assertIntegerColumn(String table, String column) {
        Map<String, Object> meta = jdbc.queryForMap(
                "select data_type, is_nullable from information_schema.columns "
                        + "where table_name = ? and column_name = ?", table, column);
        assertThat(meta.get("DATA_TYPE")).as("%s.%s 应为整型", table, column).isEqualTo("INTEGER");
        assertThat(meta.get("IS_NULLABLE")).as("%s.%s 应可空（兼容加列前的行）", table, column)
                .isEqualTo("YES");
    }

    private void assertVarcharColumn(String table, String column, int maxLength) {
        Map<String, Object> meta = jdbc.queryForMap(
                "select data_type, character_maximum_length, is_nullable "
                        + "from information_schema.columns where table_name = ? and column_name = ?",
                table, column);
        assertThat(meta.get("DATA_TYPE")).as("%s.%s 应为字符型", table, column)
                .isEqualTo("CHARACTER VARYING");
        assertThat(number(meta, "CHARACTER_MAXIMUM_LENGTH")).as("%s.%s 长度", table, column)
                .isEqualTo(maxLength);
        assertThat(meta.get("IS_NULLABLE")).as("%s.%s 应可空", table, column).isEqualTo("YES");
    }

    /**
     * 新表（批次 81 起）的一列：列类型 / 列宽（字符型才有） / 可空性 / **DB 无默认值**。
     *
     * 「无默认值」单独钉住：定义子表的缺省全在**应用层**归一（`duration_rounds` 空按 1、
     * 被动技能自身行归一 -1、`target_type` 缺省 SELF，契约 §78.2），DB 一旦冒出 DEFAULT，
     * 历史行与写入口的语义就会分叉（与 `first_strike` / `revive_effect` / `effect_range`
     * 「DB 不设 DEFAULT」是同一条纪律）。
     */
    private void assertNewTableColumn(String table, String column, String dataType,
                                      Integer maxLength, String nullable) {
        Map<String, Object> meta = jdbc.queryForMap(
                "select data_type, character_maximum_length, is_nullable, column_default "
                        + "from information_schema.columns where table_name = ? and column_name = ?",
                table, column);
        assertThat(meta.get("DATA_TYPE")).as("%s.%s 列类型", table, column).isEqualTo(dataType);
        if (maxLength != null) {
            assertThat(number(meta, "CHARACTER_MAXIMUM_LENGTH")).as("%s.%s 列宽", table, column)
                    .isEqualTo(maxLength);
        }
        assertThat(meta.get("IS_NULLABLE")).as("%s.%s 可空性", table, column).isEqualTo(nullable);
        assertThat(meta.get("COLUMN_DEFAULT"))
                .as("%s.%s 不应有 DB 默认值（缺省在应用层归一，契约 §78.2）", table, column)
                .isNull();
    }

    // ---------------- ：T_CHARACTER_TALENT / T_CHARACTER_SKILL 加来源两列 ----------------

    /**
     * （D44-b，契约 §37.2）：两张角色能力关联表各加 `source_type` / `source_id`。
     *
     * **两列都可空**是刻意的：加列之前建的行（以及「此前就在库里的卡」）没有来源，
     * 刷新同步按「既不是 RACE 也不是 PROFESSION」处理、不自动失效（保守方向，不误伤历史数据）。
     * 同时钉住唯一索引还在：加列若顺带重建表，索引可能丢——而「同一张卡同一能力只有一行」
     * 是刷新同步幂等与 `40934` 的数据库兜底。
     */
    @Test
    void batch30CharacterAbilitySourceColumnsAreAdded() {
        assertVarcharColumn("T_CHARACTER_TALENT", "SOURCE_TYPE", 64);
        assertVarcharColumn("T_CHARACTER_TALENT", "SOURCE_ID", 32);
        assertVarcharColumn("T_CHARACTER_SKILL", "SOURCE_TYPE", 64);
        assertVarcharColumn("T_CHARACTER_SKILL", "SOURCE_ID", 32);

        assertThat(jdbc.queryForList(
                "select index_name from information_schema.indexes "
                        + "where table_name = 'T_CHARACTER_TALENT' "
                        + "and index_type_name = 'UNIQUE INDEX'",
                String.class)).as("一张卡对同一个天赋只有一行")
                .contains("UQ_T_CHARACTER_TALENT");
        assertThat(jdbc.queryForList(
                "select index_name from information_schema.indexes "
                        + "where table_name = 'T_CHARACTER_SKILL' "
                        + "and index_type_name = 'UNIQUE INDEX'",
                String.class)).as("一张卡对同一个技能只有一行")
                .contains("UQ_T_CHARACTER_SKILL");
    }

    /**
     * ：唯一索引 `(character_id, talent_id)` / `(character_id, skill_id)` 真的拦重复行。
     *
     * 刷新同步的「不重复插行」是**先查后写 + 唯一索引兜底**两层一起成立的；这条只验第二层——
     * 把唯一索引去掉（或改成带 status 的条件索引），这里立刻变红。
     */
    @Test
    void batch30UniqueIndexBlocksDuplicateAbilityRows() {
        insertCharacterTalent("it-b30-ct-1", "it-b30-char", "it-b30-talent-1");
        assertThatThrownBy(() -> insertCharacterTalent(
                "it-b30-ct-2", "it-b30-char", "it-b30-talent-1"))
                .isInstanceOf(DataIntegrityViolationException.class);

        // 换天赋 / 换卡都能插——唯一键是二元组，不是单列
        insertCharacterTalent("it-b30-ct-3", "it-b30-char", "it-b30-talent-2");
        insertCharacterTalent("it-b30-ct-4", "it-b30-char-2", "it-b30-talent-1");

        insertCharacterSkill("it-b30-cs-1", "it-b30-char", "it-b30-skill-1");
        assertThatThrownBy(() -> insertCharacterSkill(
                "it-b30-cs-2", "it-b30-char", "it-b30-skill-1"))
                .isInstanceOf(DataIntegrityViolationException.class);
        insertCharacterSkill("it-b30-cs-3", "it-b30-char-2", "it-b30-skill-1");

        jdbc.update("delete from public.t_character_talent where character_id like 'it-b30-%'");
        jdbc.update("delete from public.t_character_skill where character_id like 'it-b30-%'");
    }

    /**
     * 表的数量与字段总数也要钉住。
     *
     * **owner 边界**：`node tools/schema/generate.mjs --check` 管「设计源 ↔ schema.sql」，
     * 这条管「schema.sql ↔ 运行时库」——它是 `create table if not exists` 那句静默跳过
     * （tools/schema/README.md 的约束 2：表已存在但结构不同时不报错）在**库这一侧**的唯一判据。
     * 两个数来自 `tools/schema/designs/*.json`（此前 44 份设计源、535 个字段；
     * 新增的是 `T_SHOP_GROUP` 的 8 个字段与 `T_USER.group_id` 这 1 列，
     * 新增的是 `T_OPERATION_LOG` 的 11 个字段，
     * 新增的是 `T_WAREHOUSE` 的 8 个字段与 `T_WAREHOUSE_ITEM` 的 10 个字段，
     * 新增的是 `T_ITEM.is_currency` 1 列与 `T_ITEM_PRICE` / `T_TRADE` / `T_TRADE_DETAIL`
     * 各 10 个字段，
     * （D44-a）新增的是 `T_RACE_ABILITY` / `T_PROFESSION_ABILITY` 各 10 个字段
     * 与三张定义表加列：`T_TALENT` +2、`T_SKILL` +4、`T_PROFESSION` +1，
     * （D44-b）新增的是 `T_CHARACTER_TALENT` / `T_CHARACTER_SKILL` 各加
     * `source_type` + `source_id` 2 列），改设计源必须同步改这里。
     *
     * ⚠️ 计数：契约 §31.2 初稿误写「T_WAREHOUSE_ITEM（9 字段）」「字段 472」，**已订正为
     * 10 字段 / 473**（Lead 2026-10-19 裁定）。设计源 `t-warehouse-item.json` 实际是 10 列
     * （warehouse_item_id / warehouse_id / item_id / quantity / status / created_at / updated_at /
     * reserve_1..3），`generate.mjs` 生成的 schema.sql 与运行时库也都是 10 列；455 + 8 + 10 = **473**。
     * 这里按**设计源与库的真实值**断言，不按初稿那句算错的数。
     * 计数：504 + 2 + 4 + 1 + 10 + 10 = **531**（表 42 + 2 = **44**）。
     * 计数：531 + 2 + 2 = **535**（表仍 **44**）。
     * （D42，契约 §38.2）：新表 `T_BATTLE_BUFF` 13 字段 + `T_BATTLE.result` 1 列
     * + `T_BATTLE_PARTICIPANT` 的 `join_round` / `participant_status` / `left_round` 3 列
     * → 535 + 13 + 1 + 3 = **552**（表 44 + 1 = **45**）。
     * （D53，契约 §39.2）：`T_ITEM.heal_amount` + `T_SKILL.buff_duration_rounds`
     * + `t_campaign_action.item_id` 3 列 → 552 + 3 = **555**（表仍 **45**）。
     * （D56，契约 §41.2）：新表 `T_CHARACTER_STATE` 13 字段 → 555 + 13 = **568**
     * （表 45 + 1 = **46**）。
     * （D31，契约 §42.2）：新表 `T_WORLDVIEW` 10 字段 + `T_WORLDVIEW_SHARE` 10 字段
     * + `T_SCENARIO_WORLDVIEW_SNAPSHOT` 12 字段 + `T_SCENARIO.worldview_id` 1 列
     * → 568 + 10 + 10 + 12 + 1 = **601**（表 46 + 3 = **49**）。
     * （D61，契约 §43.2）：新表 `T_CHARACTER_SHARE` 11 字段 → 601 + 11 = **612**
     * （表 49 + 1 = **50**）。
     * （契约 §44.2）：`T_ITEM.weapon_damage` 1 列 → 612 + 1 = **613**（表仍 **50**）。
     * （D28，契约 §46.5）：新表 `T_AI_CAMPAIGN_CONFIG` 9 + `T_AI_REVIEW_RULE` 11 +
     * `T_AI_DECISION` 33 + `T_AI_NARRATIVE_MESSAGE` 12 = 65 字段，加 `T_CHARACTER.persona_id` 1 列
     * → 613 + 66 = **679**（表 50 + 4 = **54**）。
     * （契约 §49.2）：`T_ITEM.hand_hold_mode` 1 列 → 679 + 1 = **680**（表仍 **54**）。
     * （D71，契约 §51.4）：`T_AI_CAMPAIGN_CONFIG` 加 `auto_rotation_enabled` +
     * `auto_rotation_interval_seconds` 2 列 → 680 + 2 = **682**（表仍 **54**；字典 170 不变）。
     * （契约 §52.2）：`T_TALENT` / `T_SKILL` / `T_ITEM` / `T_BATTLE_BUFF` 各加
     * `first_strike` 1 列 → 682 + 4 = **686**（表仍 **54**；字典 170 / 接口 213 不变）。
     * （契约 §53.2）：`T_ITEM.creator_id` 1 列 → 686 + 1 = **687**
     * （表仍 **54**；字典 170 不变；接口 213 → **214**，见 `ShopPlayerDirectoryFlowTest`）。
     * （契约 §54.2）：`t_campaign_action.say_text` 1 列 → 687 + 1 = **688**
     * （表仍 **54**；字典 170 → **171**，接口 214 → **216**，见 `BattleTurnFlowTest`）。
     * 契约 §55 / §57 的列与表也在中间几批累加过；**当前基线以本段末尾的合计为准**（见下方各批累加式）。
     * （契约 §59）：新表 `T_CELL_TYPE_STAMINA` 8 字段 + `T_ITEM.attack_range` / `use_range`
     * 2 列 + `T_SKILL.use_range` 1 列 → 692 + 11 = **703**（表 54 + 1 = **55**；
     * 字典 179 / 接口不变，见 `CellTypeStaminaFlowTest`）。
     * （契约 §2.1 / §3.1）：`T_SCENARIO.cover_url` 1 列 + `T_WORLDVIEW.cover_url` 1 列
     * → 703 + 2 = **705**（表仍 **55**；字典 179 / 接口 216 不变）。
     * （契约 §64.2）：`T_CAMPAIGN.current_chapter_no` 1 列 → 705 + 1 = **706**
     * （表仍 **55**；字典 179 不变；接口 221 → **223**，见 `Batch64ChapterSwitchFlowTest`）。
     * `T_SKILL.icon_url` 1 列（技能图标，默认素材通用规则 §25 R3）→ 706 + 1 = **707**
     * （表仍 **55**；字典 179 不变；接口数不变——技能那 6 个端点只加字段不加端点）。
     * `T_TALENT.icon_url` / `T_ITEM.icon_url` 各 1 列（天赋图标 / 物品图标，默认素材通用规则 §25 R2 / R3）
     * → 707 + 2 = **709**（表仍 **55**；字典 179 不变；接口数不变——天赋 / 物品的定义端点只加字段不加端点）。
     *
     * 契约 §68.2（技能 / 天赋提级 + 归属 + 组闸 + 商城）：
     * `T_SKILL.creator_id` / `T_TALENT.creator_id` 各 1 列（写权归属）→ 709 + 2 = 711；
     * 新表 `T_SKILL_PRICE` 11 列 + `T_TALENT_PRICE` 11 列 + `T_ABILITY_GRANT` 13 列
     * → 711 + 35 = 746；`T_TRADE_DETAIL.ability_type` / `ability_id` 各 1 列 → 746 + 2 = **748**；
     * 表 **55 → 58**；字典 179 → **183**；接口 224 → **236**。
     *
     * （D92，契约 §69.2）：新表 `T_SCENARIO_FORBIDDEN` **9 列**
     * （scenario_forbidden_id / scenario_id / forbidden_type / target_id / created_at / updated_at /
     * reserve_1..3）→ 748 + 9 = **757**；表 **58 → 59**；
     * 字典 183 → **186**（新类型 `FORBIDDEN_TYPE` 3 条码值 → 类型数 55 → 56）；接口 236 → **239**。
     *
     * （D74，契约 §70.2）：四张新表 `T_BUFF` **13 列** + `T_BUFF_EFFECT` **10 列** +
     * `T_MAP_CELL_BUFF` **10 列** + `T_CAMPAIGN_BUFF` **11 列** → 757 + 44 = **801**；
     * 表 **59 → 63**；字典 186 → **196**（`BUFF_CATEGORY` 2 + `BUFF_EFFECT_TARGET` 6 +
     * `CAMPAIGN_BUFF_TARGET` 2 → 类型数 56 → 59）；接口 239 → **251**。
     *
     * （D94，契约 §71.2）：**零表改动**（字段 / 表 / 字典全不变）；只读端点
     * `GET /api/maps/{mapId}/characters` 1 个 → 接口 251 → **252**（见 `MapEditorNpcFlowTest`）。
     *
     * （D95，契约 §72.2）：四张快照新表 `T_CAMPAIGN_SCENARIO_SNAPSHOT` **15 列** +
     * `T_CAMPAIGN_MAP_SNAPSHOT` **15 列** + `T_CAMPAIGN_MAP_CELL_SNAPSHOT` **15 列** +
     * `T_CAMPAIGN_CHARACTER_SNAPSHOT` **33 列** → 801 + 77 = **878**；表 **63 → 67**
     * （字典与接口数不动：本批只落表结构，镜像读写端点归 task-2 / task-3）。
     *
     * （契约 §75.2 / §75.3 / 业务规则 §32 R4）：`T_SKILL.revive_effect` / `T_ITEM.revive_effect`
     * 各 1 列 → 878 + 2 = **880**（表仍 **67**；字典 196 / 接口数不变——技能 / 物品定义端点**只加字段
     * 不加端点**）。
     *
     * （契约 §76.1 / §76.2 / 业务规则 §33 R1）：`T_SKILL.effect_range` / `T_ITEM.effect_range`
     * 各 1 列 → 880 + 2 = **882**（表仍 **67**；字典 196 / 接口数不变——技能 / 物品定义端点**只加字段
     * 不加端点**）。
     *
     * （批次 81，契约 §78.1）：新表 `T_SKILL_BUFF` **10 列** + `T_ITEM_BUFF` **11 列**
     * → 882 + 21 = **903**（表 **67 → 69**；字典 196 → **202**（`SKILL_BUFF_TARGET` /
     * `ITEM_BUFF_TARGET` / `ITEM_BUFF_TIMING` 三组共 6 条码值）；接口 252 不变——
     * 技能 / 物品定义端点只加字段不加端点，`buffs` 嵌在既有保存 / 读取里）。
     *
     * （批次 84，契约 §81.2 / 业务规则 §37）：`T_CHARACTER.attr_point` +
     * `T_CAMPAIGN_CHARACTER_SNAPSHOT.attr_point` 各 1 列 → 903 + 2 = **905**（表仍 **69**）；
     * 字典 202 → **204**（`OPERATION_ACTION` 追加 `CHAR_LEVEL_UP` / `CHAR_ATTR_ALLOCATE`）；
     * 接口 252 → **254**（手动升级 / 属性点加点两个端点，见 `CharacterGrowthFlowTest`）。
     *
     * （批次 86，契约 §83.2 / 业务规则 §39）：`T_CHARACTER.action_point` +
     * `T_CAMPAIGN_CHARACTER_SNAPSHOT.action_point` 各 1 列 → 905 + 2 = **907**（表仍 **69**）；
     * 字典 204 不变、错误码 133 不变（本批**不建 40961**）、接口 254 不变——
     * 行动点只加字段与展示字段，**不实现消耗、不拦截动作、不加端点**。
     *
     * （批次 90，契约 §87 / D112，MCP OAuth 2.1）：表 69 → **75**、字段 907 → **987**。
     * 明细：
     * - **+4 张自定台账表**（`T_OAUTH_CLIENT` 11 列 / `T_OAUTH_AUTHORIZATION` 10 列 /
     *   `T_OAUTH_TOKEN` 12 列 / `T_OAUTH_CONSENT_LOG` 11 列 = 44 列）；
     * - **+2 张 Spring Authorization Server 官方表**（`oauth2_authorization` 33 列 /
     *   `oauth2_authorization_consent` 3 列 = 36 列）。
     * - 44 + 36 = 80；907 + 80 = **987**，表 69 + 6 = **75**。
     * 字典 204 → **218**（+14：`OAUTH_CLIENT_STATUS` 2 / `OAUTH_CLIENT_SOURCE` 2 /
     * `OAUTH_AUTHORIZATION_STATUS` 2 / `OAUTH_TOKEN_TYPE` 2 / `OAUTH_TOKEN_STATUS` 2 /
     * `OAUTH_CONSENT_ACTION` 4）。
     *
     * ⚠️ 那 2 张官方表的列名是小写加下划线（`oauth2_authorization` 等）而**不是**项目惯例的
     * `T_*` 大写：`JdbcOAuth2AuthorizationService` 的表名硬编码在 SQL 常量里、列类型靠
     * `DatabaseMetaData.getColumns` 按名查，改不了（实测无 `setTableName`）。结构仍逐列同构，
     * 只把 `blob` 换成 `varchar(4000)` 适配 ctdutil。详见 `docs/接口契约.md` §87。
     */
    @Test
    void publicTableAndFieldCountsMatchDesign() {
        assertThat(jdbc.queryForObject(
                "select count(*) from information_schema.tables where table_schema = 'PUBLIC'",
                // （D150 / 批次 146，契约 §138）：新增 3 张表（T_CAMPAIGN_DIALOGUE 13 列 /
                // T_CAMPAIGN_DIALOGUE_HEARD 10 列 / T_CAMPAIGN_CHARACTER_EVENT 16 列 = 39 列）
                // → 表 81 + 3 = 84，字段 1061 + 39 = 1100。
                // （D167 / 批次 148，契约 §140）：新增 1 张表 T_CAMPAIGN_VISION_EXPLORED（9 列）→ 表 84 + 1 = 85。
                // （D168 / 批次 150 遗留）：删除战斗三表 T_BATTLE / T_BATTLE_PARTICIPANT / T_BATTLE_BUFF
                // → 表 85 − 3 = 82。
                // （批次 159 / 契约 §149.2）：新增 1 张表 T_CAMPAIGN_BUILDING_SNAPSHOT（14 列）→ 表 82 + 1 = 83。
                // （业务规则书）：新增 2 张表 T_RULE_BOOK（9 列）+ T_RULE_CHAPTER（12 列）→ 表 83 + 2 = 85。
                // （D190 / 契约 §167，数据库迁移方案 A）：新增迁移历史表 T_SCHEMA_VERSION（9 列）→ 表 85 + 1 = 86。
                // （AI 中心配置 + 人格）：新增 T_AI_CENTER_ADMIN_CONFIG（9 列）+ T_PERSONA（13 列）→ 表 86 + 2 = 88。
                // （决策协议 v2.0 第二步）：新增 T_AI_ACTION_CALL（21 列）→ 表 88 + 1 = 89。
                Integer.class)).as("公开表数量应等于 designs/*.json 的份数").isEqualTo(89);

        assertThat(jdbc.queryForObject(
                "select count(*) from information_schema.columns where table_schema = 'PUBLIC'",
                // （D162，契约 §132）：T_BUFF.affect_building 1 列 → 1055 + 1 = 1056（表仍 81）。
                // （D165，契约 §135）：T_CHARACTER 与 T_CAMPAIGN_CHARACTER_SNAPSHOT 各 2 列 → 1056 + 4 = 1060。
                // （D164 追加，契约 §137）：T_CHARACTER.source_character_id 1 列 → 1060 + 1 = 1061。
                // （D150 / 批次 146，契约 §138）：三张新表共 39 列 → 1061 + 39 = 1100。
                // （D167 / 批次 148，契约 §140）：T_CAMPAIGN_VISION_EXPLORED 9 列 +
                // T_CHARACTER.vision_range 1 列 + T_CAMPAIGN_CHARACTER_SNAPSHOT.vision_range 1 列 +
                // T_CAMPAIGN_CHARACTER.vision_shared_to_players 1 列 = 12 列 → 1100 + 12 = 1112。
                // （D168 / 批次 150 遗留）：删 T_BATTLE（14）/ T_BATTLE_PARTICIPANT（12）/ T_BATTLE_BUFF（14）
                // 三表 40 列 + T_CAMPAIGN_ACTION.battle_id + T_AI_DECISION.battle_id 2 列 → 1112 − 42 = 1070。
                // （批次 159 / 契约 §149.2）：T_CAMPAIGN_BUILDING_SNAPSHOT 14 列 → 1070 + 14 = 1084。
                // （批次 159 追加 / 契约 §149.2）：T_CAMPAIGN_MAP_CELL_SNAPSHOT 加
                // source_map_building_cell_id 1 列 → 1084 + 1 = 1085。
                // （业务规则书）：T_RULE_BOOK 9 列 + T_RULE_CHAPTER 12 列 = 21 列 → 1085 + 21 = 1106。
                // （用户 2026-12-19）：T_CAMPAIGN_CHARACTER 加 turn_designated 1 列 → 1106 + 1 = 1107。
                // （D190 / 契约 §167）：新表 T_SCHEMA_VERSION 9 列（version / description / script_name / checksum /
                // created_at / updated_at / reserve_1..3）→ 1107 + 9 = 1116。
                // （AI 中心配置 + 人格）：T_AI_CENTER_ADMIN_CONFIG 9 列 + T_PERSONA 14 列（移除 system_prompt；含 worldview_id / ai_center_persona_id）+ T_WORLDVIEW 1 列 → 1116 + 24 = 1140。
                // （决策协议 v2.0 第二步）：T_CAMPAIGN_CHARACTER.ai_hosted 1 列 + T_AI_ACTION_CALL 21 列 → 1140 + 22 = 1162。
                Integer.class)).as("公开表字段总数应与设计源一致").isEqualTo(1162);
    }

    /**
     * （契约 §59）：三个新列的**形态** + 新表 `T_CELL_TYPE_STAMINA` 的键与类型。
     *
     * 中文说明的逐字核对归 {@link #newTablesChineseCommentsLandedVerbatim()}
     * （T_ITEM / T_SKILL / T_CELL_TYPE_STAMINA 都在那一份清单里，同一契约只有一个 owner）。
     */
    @Test
    void batch55DistanceColumnsAndCellTypeStaminaTableShape() {
        // 三列都是「可空整型」（空 = 1 的归一化在应用层，DB 不设 DEFAULT）
        assertIntegerColumn("T_ITEM", "ATTACK_RANGE");
        assertIntegerColumn("T_ITEM", "USE_RANGE");
        assertIntegerColumn("T_SKILL", "USE_RANGE");

        // 新表：id / cell_type 字符型（id 是主键 → NOT NULL；其余列可空），stamina_cost 整型可空
        assertThat(tableExists("T_CELL_TYPE_STAMINA")).isTrue();
        Map<String, Object> idColumn = jdbc.queryForMap(
                "select data_type, character_maximum_length, is_nullable"
                        + " from information_schema.columns"
                        + " where table_name = 'T_CELL_TYPE_STAMINA' and column_name = 'CELL_TYPE_STAMINA_ID'");
        assertThat(idColumn.get("DATA_TYPE")).isEqualTo("CHARACTER VARYING");
        assertThat(number(idColumn, "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(32);
        assertThat(idColumn.get("IS_NULLABLE")).as("主键列非空").isEqualTo("NO");
        assertVarcharColumn("T_CELL_TYPE_STAMINA", "CELL_TYPE", 64);
        assertIntegerColumn("T_CELL_TYPE_STAMINA", "STAMINA_COST");

        // 键 = 格类型：唯一索引 uq_t_cell_type_stamina 真的建在 cell_type 上（upsert 依赖它）
        assertThat(jdbc.queryForList(
                "select index_name from information_schema.indexes"
                        + " where table_name = 'T_CELL_TYPE_STAMINA' and index_type_name = 'UNIQUE INDEX'",
                String.class)).as("cell_type 唯一索引").contains("UQ_T_CELL_TYPE_STAMINA");
        assertThat(jdbc.queryForList(
                "select column_name from information_schema.index_columns"
                        + " where table_name = 'T_CELL_TYPE_STAMINA'"
                        + " and index_name = 'UQ_T_CELL_TYPE_STAMINA'",
                String.class)).containsExactly("CELL_TYPE");
    }

    /**
     * （契约 §54.2）：`t_campaign_action` 加对话内容列 `say_text`（字符型 500、**可空**）。
     *
     * 可空是**兼容语义**：非 `SAY` 行动一律留空（NULL），加列之前的行动记录也没有这一列的值。
     * 这里只管列的形态；中文说明的逐字核对归 {@link #battleChineseCommentsLandedVerbatim()}。
     */
    @Test
    void batch49BattleActionSayTextColumnIsAdded() {
        assertVarcharColumn("T_CAMPAIGN_ACTION", "SAY_TEXT", 500);
        assertThat(jdbc.queryForList(
                "select remarks from information_schema.columns"
                        + " where table_name = 'T_CAMPAIGN_ACTION' order by ordinal_position",
                String.class))
                .as("§57.2 / §139：say_text 的中文说明逐字落库")
                .contains("对话内容（仅「对话」行动填写；trim 后 1~100 字，其余行动留空；每角色每战役回合最多一条对话，批次 147）");
    }

    /**
     * （契约 §52.2）：四张表各加一列 `first_strike`（整数 0 / 1；DB 无 DEFAULT、应用层缺省 0）。
     *
     * 这里只管**列的形态**（整型 + 可空：历史行 NULL 按 0 读）；中文说明的逐字核对归
     * {@link #newTablesChineseCommentsLandedVerbatim()}（T_TALENT / T_SKILL / T_ITEM）——同一契约只有一个 owner。
     */
    @Test
    void batch47FirstStrikeColumnsAreAdded() {
        for (String table : List.of("T_TALENT", "T_SKILL", "T_ITEM")) {
            // 整型 + 可空（NULL 按 0 读；设计源没有 not null / DEFAULT，见 §52.2）
            assertIntegerColumn(table, "FIRST_STRIKE");
        }
    }

    /**
     * （契约 §75.2 / 业务规则 §32 R4）：`T_SKILL` / `T_ITEM` 各加一列 `revive_effect`
     * （是否拥有复活效果：**1 有 / 0 无**；整数、**可空**——历史行 `NULL` 按 0 读）。
     *
     * 这里只管**列的形态与列序**（DB 不设 `DEFAULT`、缺省 0 在应用层归一化，与 `first_strike` 同一条纪律）；
     * 中文说明的逐字核对归 {@link #newTablesChineseCommentsLandedVerbatim()}（同一契约只有一个 owner）。
     * 列序也是口径：两表都在 `first_strike` 之后（`T_SKILL` 在 `use_range` 之前、`T_ITEM` 在
     * `attack_range` 之前）——位置错了以后，ALTER 出来的库与新建出来的库列序不同，
     * 逐列注释比对会开始在不同机器上出现不同结果。
     */
    @Test
    void reviveEffectColumnsAreAddedOnSkillAndItem() {
        // 整型 + 可空（NULL 按 0 读；设计源没有 not null / DEFAULT）
        assertIntegerColumn("T_SKILL", "REVIVE_EFFECT");
        assertIntegerColumn("T_ITEM", "REVIVE_EFFECT");

        assertThat(jdbc.queryForList(
                "select column_name from information_schema.columns "
                        + "where table_name = 'T_SKILL' order by ordinal_position",
                String.class))
                .as("技能 revive_effect 落在 first_strike 之后、use_range 之前（契约 §75.2 的列序）")
                .containsSubsequence("FIRST_STRIKE", "REVIVE_EFFECT", "USE_RANGE");
        assertThat(jdbc.queryForList(
                "select column_name from information_schema.columns "
                        + "where table_name = 'T_ITEM' order by ordinal_position",
                String.class))
                .as("物品 revive_effect 落在 first_strike 之后、attack_range 之前（契约 §75.2 的列序）")
                .containsSubsequence("FIRST_STRIKE", "REVIVE_EFFECT", "ATTACK_RANGE");
    }

    /**
     * （契约 §76.1 / §76.2 / 业务规则 §33 R1）：`T_SKILL` / `T_ITEM` 各加一列 `effect_range`
     * （作用距离：**0~99**；整数、**可空**——历史行 `NULL` 按 0 读）。
     *
     * 这里只管**列的形态与列序**（DB 不设 `DEFAULT`、缺省 0 在应用层归一化，与 `first_strike` /
     * `revive_effect` 同一条纪律）；中文说明的逐字核对归
     * {@link #newTablesChineseCommentsLandedVerbatim()}（同一契约只有一个 owner）。
     * 列序也是口径：两表都在 `use_range` 之后、`icon_url` 之前——位置错了以后，ALTER 出来的库
     * 与新建出来的库列序不同，逐列注释比对会开始在不同机器上出现不同结果。
     */
    @Test
    void batch79EffectRangeColumnsAreAddedOnSkillAndItem() {
        // 整型 + 可空（NULL 按 0 读；设计源没有 not null / DEFAULT）
        assertIntegerColumn("T_SKILL", "EFFECT_RANGE");
        assertIntegerColumn("T_ITEM", "EFFECT_RANGE");

        assertThat(jdbc.queryForList(
                "select column_name from information_schema.columns "
                        + "where table_name = 'T_SKILL' order by ordinal_position",
                String.class))
                .as("技能 effect_range 落在 use_range 之后、icon_url 之前（契约 §76.1 的列序）")
                .containsSubsequence("USE_RANGE", "EFFECT_RANGE", "ICON_URL");
        assertThat(jdbc.queryForList(
                "select column_name from information_schema.columns "
                        + "where table_name = 'T_ITEM' order by ordinal_position",
                String.class))
                .as("物品 effect_range 落在 use_range 之后、icon_url 之前（契约 §76.1 的列序）")
                .containsSubsequence("USE_RANGE", "EFFECT_RANGE", "ICON_URL");
    }

    /**
     * （批次 81，契约 §78.1）：新表 `T_SKILL_BUFF` 的**列形态 / 列序 / 唯一键**。
     *
     * 只管表结构：中文说明的逐字核对归 {@link #newTablesChineseCommentsLandedVerbatim()}
     * （同一契约只有一个 owner）；`duration_rounds` 的取值区间（主动 1~99 / 被动 -1）与
     * 作用对象字典由 `SkillService` 校验，DB 既不设 `DEFAULT` 也不设 CHECK。
     *
     * 列序也是口径：设计源顺序错位后，ALTER 出来的库与新建出来的库列序不同，
     * 逐列注释比对会在不同机器上出现不同结果（与 `revive_effect` / `effect_range` 同一条纪律）。
     */
    @Test
    void batch81SkillBuffTableShapeIsFrozen() {
        assertThat(tableExists("T_SKILL_BUFF")).isTrue();

        // 主键 NOT NULL；其余全可空（定义行的取值由服务层判）；唯一键 / 普通索引见下
        assertNewTableColumn("T_SKILL_BUFF", "SKILL_BUFF_ID", "CHARACTER VARYING", 32, "NO");
        assertNewTableColumn("T_SKILL_BUFF", "SKILL_ID", "CHARACTER VARYING", 32, "YES");
        assertNewTableColumn("T_SKILL_BUFF", "BUFF_ID", "CHARACTER VARYING", 32, "YES");
        assertNewTableColumn("T_SKILL_BUFF", "DURATION_ROUNDS", "INTEGER", null, "YES");
        assertNewTableColumn("T_SKILL_BUFF", "TARGET_TYPE", "CHARACTER VARYING", 64, "YES");
        assertNewTableColumn("T_SKILL_BUFF", "CREATED_AT", "TIMESTAMP", null, "YES");
        assertNewTableColumn("T_SKILL_BUFF", "UPDATED_AT", "TIMESTAMP", null, "YES");
        for (String column : List.of("RESERVE_1", "RESERVE_2", "RESERVE_3")) {
            assertNewTableColumn("T_SKILL_BUFF", column, "CHARACTER VARYING", 200, "YES");
        }

        // 列序 = 设计源顺序（t-skill-buff.json 的 fields 顺序）
        assertThat(jdbc.queryForList(
                "select column_name from information_schema.columns "
                        + "where table_name = 'T_SKILL_BUFF' order by ordinal_position",
                String.class))
                .as("列序必须与设计源 t-skill-buff.json 一致")
                .containsExactly("SKILL_BUFF_ID", "SKILL_ID", "BUFF_ID", "DURATION_ROUNDS",
                        "TARGET_TYPE", "CREATED_AT", "UPDATED_AT",
                        "RESERVE_1", "RESERVE_2", "RESERVE_3");

        // 唯一键 = (skill_id,buff_id,target_type)：保存整体替换后「同一技能同一增减益同一作用对象只一行」
        assertThat(jdbc.queryForList(
                "select index_name from information_schema.indexes "
                        + "where table_name = 'T_SKILL_BUFF' and index_type_name = 'UNIQUE INDEX'",
                String.class)).as("技能增减益行的唯一索引").contains("UQ_T_SKILL_BUFF");
        assertThat(jdbc.queryForList(
                "select column_name from information_schema.index_columns "
                        + "where table_name = 'T_SKILL_BUFF' and index_name = 'UQ_T_SKILL_BUFF' "
                        + "order by ordinal_position",
                String.class)).as("唯一键列序").containsExactly(
                        "SKILL_ID", "BUFF_ID", "TARGET_TYPE");
        // 普通索引落在 skill_id（按技能一次取全部增减益行）
        assertThat(jdbc.queryForList(
                "select index_name from information_schema.indexes "
                        + "where table_name = 'T_SKILL_BUFF'",
                String.class)).as("skill_id 普通索引").contains("IDX_T_SKILL_BUFF_02");
    }

    /**
     * （批次 81，契约 §78.1）：新表 `T_ITEM_BUFF` 的**列形态 / 列序 / 唯一键**。
     *
     * 与 {@link #batch81SkillBuffTableShapeIsFrozen()} 同一套纪律；物品多一列 `timing_type`
     * （字典 `ITEM_BUFF_TIMING`），唯一键因此是四列 `(item_id, buff_id, target_type, timing_type)`。
     * 「作用对象 = 被使用对象 → 作用时点固定为使用」是**应用层归一**（契约 §78.2 第 9 条），
     * DB 不设 CHECK、不设 DEFAULT。
     */
    @Test
    void batch81ItemBuffTableShapeIsFrozen() {
        assertThat(tableExists("T_ITEM_BUFF")).isTrue();

        // 主键 NOT NULL；其余全可空（定义行的取值由服务层判）
        assertNewTableColumn("T_ITEM_BUFF", "ITEM_BUFF_ID", "CHARACTER VARYING", 32, "NO");
        assertNewTableColumn("T_ITEM_BUFF", "ITEM_ID", "CHARACTER VARYING", 32, "YES");
        assertNewTableColumn("T_ITEM_BUFF", "BUFF_ID", "CHARACTER VARYING", 32, "YES");
        assertNewTableColumn("T_ITEM_BUFF", "DURATION_ROUNDS", "INTEGER", null, "YES");
        assertNewTableColumn("T_ITEM_BUFF", "TARGET_TYPE", "CHARACTER VARYING", 64, "YES");
        assertNewTableColumn("T_ITEM_BUFF", "TIMING_TYPE", "CHARACTER VARYING", 64, "YES");
        assertNewTableColumn("T_ITEM_BUFF", "CREATED_AT", "TIMESTAMP", null, "YES");
        assertNewTableColumn("T_ITEM_BUFF", "UPDATED_AT", "TIMESTAMP", null, "YES");
        for (String column : List.of("RESERVE_1", "RESERVE_2", "RESERVE_3")) {
            assertNewTableColumn("T_ITEM_BUFF", column, "CHARACTER VARYING", 200, "YES");
        }

        // 列序 = 设计源顺序（t-item-buff.json 的 fields 顺序）
        assertThat(jdbc.queryForList(
                "select column_name from information_schema.columns "
                        + "where table_name = 'T_ITEM_BUFF' order by ordinal_position",
                String.class))
                .as("列序必须与设计源 t-item-buff.json 一致")
                .containsExactly("ITEM_BUFF_ID", "ITEM_ID", "BUFF_ID", "DURATION_ROUNDS",
                        "TARGET_TYPE", "TIMING_TYPE", "CREATED_AT", "UPDATED_AT",
                        "RESERVE_1", "RESERVE_2", "RESERVE_3");

        // 唯一键 = (item_id,buff_id,target_type,timing_type)
        assertThat(jdbc.queryForList(
                "select index_name from information_schema.indexes "
                        + "where table_name = 'T_ITEM_BUFF' and index_type_name = 'UNIQUE INDEX'",
                String.class)).as("物品增减益行的唯一索引").contains("UQ_T_ITEM_BUFF");
        assertThat(jdbc.queryForList(
                "select column_name from information_schema.index_columns "
                        + "where table_name = 'T_ITEM_BUFF' and index_name = 'UQ_T_ITEM_BUFF' "
                        + "order by ordinal_position",
                String.class)).as("唯一键列序").containsExactly(
                        "ITEM_ID", "BUFF_ID", "TARGET_TYPE", "TIMING_TYPE");
        // 普通索引落在 item_id（按物品一次取全部增减益行）
        assertThat(jdbc.queryForList(
                "select index_name from information_schema.indexes "
                        + "where table_name = 'T_ITEM_BUFF'",
                String.class)).as("item_id 普通索引").contains("IDX_T_ITEM_BUFF_02");
    }

    /**
     * （契约 §53.2）：`T_ITEM` 加创建者归属列 `creator_id`（字符型 32、**可空**、单列索引）。
     *
     * 可空是**兼容语义**（不是「公共物品」）：为空 = 本批之前创建的历史物品，只有管理员能维护
     * （§53.10）。这里只管列的形态；中文说明的逐字核对归
     * {@link #newTablesChineseCommentsLandedVerbatim()}（同一契约只有一个 owner）。
     */
    @Test
    void batch48ItemCreatorColumnIsVarchar32NullableWithIndex() {
        assertVarcharColumn("T_ITEM", "CREATOR_ID", 32);

        assertThat(jdbc.queryForList(
                "select index_name from information_schema.indexes where table_name = 'T_ITEM'",
                String.class))
                .as("creator_id 单列索引（§53.2）")
                .anyMatch(name -> "IDX_T_ITEM_01".equalsIgnoreCase(name));
        assertThat(jdbc.queryForList(
                "select column_name from information_schema.index_columns "
                        + "where table_name = 'T_ITEM' and index_name = 'IDX_T_ITEM_01'",
                String.class))
                .as("该索引建在 creator_id 上")
                .containsExactly("CREATOR_ID");
    }

    /**
     * （契约 §2.1 / §3.1）：`T_SCENARIO` 与 `T_WORLDVIEW` 各加一列封面地址 `cover_url`
     * （字符型 500、**可空**），两列的中文说明逐字落库。
     *
     * **可空是语义的一部分，不是偷懒**：契约 §1.3 的 `DefaultAssets` 在**读侧**把空白补成默认图地址，
     * 表里存的永远是「用户填了什么」（§4.3 同一条纪律：不写默认值，否则以后改默认图历史数据不跟着变）。
     * 所以这条只验两件事：列形态是 `varchar(500)` 且可空；注释是设计源 `desc` 原文。
     *
     * 为什么 `T_WORLDVIEW` 的逐列注释清单也写在这里：落地时只给了 `T_SCENARIO` 与
     * `T_CHAPTER` 的清单（{@link #scenarioAndChapterChineseCommentsLandedVerbatim}），
     * `T_WORLDVIEW` 一直**没有**逐列注释 owner——本批既然动了这张表的列，就把整张表的清单一次补齐，
     * 免得这张表继续裸奔（否则「`cover_url` 注释对不对」根本没有判据）。
     */
    @Test
    void batch63ScenarioAndWorldviewCoverUrlColumnsAndCommentsLanded() {
        assertVarcharColumn("T_SCENARIO", "COVER_URL", 500);
        assertVarcharColumn("T_WORLDVIEW", "COVER_URL", 500);

        // T_SCENARIO 的整表清单归 #scenarioAndChapterChineseCommentsLandedVerbatim（已插入 cover_url），
        // 这里只钉 T_WORLDVIEW——它此前没有 owner。列顺序 = 设计源顺序（cover_url 在 worldview_content 之后）。
        assertThat(columnRemarks("T_WORLDVIEW")).containsExactly(
                "世界观ID",
                "世界观标题",
                "世界观正文（纯文本，允许 Markdown；上限 20000 字符）",
                // （契约 §3.1）：封面列（列顺序在 worldview_content 之后、creator_id 之前）
                "世界观封面图片地址（可空；为空表示用默认封面，读取时由服务端补默认图地址）",
                "创建者（存用户表里的 user_id；转让后改这一列）",
                "状态：启用 / 停用（取字典 WORLDVIEW_STATUS；停用后已挂剧本继续可用、不能新挂）",
                "创建时间",
                "最后修改时间（同时是快照里的「版本时间」）",
                "备用字段1（用途待定）",
                "备用字段2（用途待定）",
                "备用字段3（用途待定）",
                // AI 中心同步 ID：追加在表末尾（V3 ALTER 加列也落在末尾，列序才与新建库一致）。
                "AI 中心返回的世界观 ID（同步成功后保存；为空 = 尚未同步；同步失败不改动）");
    }

    /**
     * `T_SKILL` 的 `icon_url` 列（技能图标地址，字符型 500、**可空**；默认素材通用规则 §25 R3）。
     *
     * 只管**列的形态**：可空本身就是口径（契约 §2 第 1 条「默认图不落库」——为空 =
     * 用默认技能图标，生效值由 `DefaultAssets.skillIconUrl` 在读侧补）。若哪天有人把它改成
     * `not null default '/api/assets/defaults/skill-icon.png'`，字段总数这条会绿、注释这条也会绿，
     * 而"读侧解析"的纪律已经悄悄没了，所以这条单独钉可空 + 长度。
     * 中文说明的逐字核对归 {@link #newTablesChineseCommentsLandedVerbatim()}（同一契约只有一个 owner）。
     */
    @Test
    void batch67SkillIconColumnIsVarchar500Nullable() {
        assertVarcharColumn("T_SKILL", "ICON_URL", 500);

        // 列序也是口径（契约 §3 表格：use_range 之后、status 之前）——
        // 「能往后追加就不算加列」是这张表上真实容易犯的错：位置错了以后，ALTER 出来的库
        // 与新建出来的库列序不同，逐列注释比对会开始在不同机器上出现不同结果。
        assertThat(jdbc.queryForList(
                "select column_name from information_schema.columns "
                        + "where table_name = 'T_SKILL' order by ordinal_position",
                String.class))
                .as("icon_url 落在 use_range 之后、status 之前（接口契约 §66.2 的列序）")
                .containsSubsequence("USE_RANGE", "ICON_URL", "STATUS");
    }

    /**
     * `T_TALENT` / `T_ITEM` 的 `icon_url` 列（天赋图标 / 物品图标地址，字符型 500、**可空**；
     * 默认素材通用规则 §25 R2 / R3）。
     *
     * 只管**列的形态与列序**：可空本身就是口径（§25 R3「默认值不落库、读侧解析」——为空 =
     * 用默认图标，生效值由 `DefaultAssets` 在读侧补）。若哪天有人把它改成
     * `not null default '/api/assets/defaults/...'`，字段总数这条会绿、逐列注释那条也会绿，
     * 而"读侧解析"的纪律已经悄悄没了，所以这里单独钉可空 + 长度。
     * 中文说明的逐字核对归 {@link #newTablesChineseCommentsLandedVerbatim()}（同一契约只有一个 owner）。
     */
    @Test
    void talentAndItemIconColumnsAreVarchar500Nullable() {
        assertVarcharColumn("T_TALENT", "ICON_URL", 500);
        assertVarcharColumn("T_ITEM", "ICON_URL", 500);

        // 列序也是口径（默认素材通用规则 §25 R2 的列位：天赋在 first_strike 之后、
        // 物品在 use_range 之后，两者都在 status 之前）——「能往后追加就不算加列」是这张表上
        // 真实容易犯的错：位置错了以后，ALTER 出来的库与新建出来的库列序不同，
        // 逐列注释比对会开始在不同机器上出现不同结果。
        assertThat(jdbc.queryForList(
                "select column_name from information_schema.columns "
                        + "where table_name = 'T_TALENT' order by ordinal_position",
                String.class))
                .as("天赋 icon_url 落在 first_strike 之后、status 之前")
                .containsSubsequence("FIRST_STRIKE", "ICON_URL", "STATUS");
        assertThat(jdbc.queryForList(
                "select column_name from information_schema.columns "
                        + "where table_name = 'T_ITEM' order by ordinal_position",
                String.class))
                .as("物品 icon_url 落在 use_range 之后、status 之前")
                .containsSubsequence("USE_RANGE", "ICON_URL", "STATUS");
    }

    /**
     * （D71，契约 §51.4）：`T_AI_CAMPAIGN_CONFIG` 的两列**真的建出来**、
     * 且表注释 + 11 列注释逐字落库。
     *
     * 新列的注释是口径的一部分（「仅在 ai_enabled = 1 时生效」「范围 1..60，缺省 3」），
     * 设计源没写默认值——默认值是应用层语义，靠注释与 §51.5 的 PUT 缺省值对齐；
     * 所以这里逐字核对注释，比只数字段多守一层。列顺序 = 设计源顺序（两列插在 ai_enabled 之后）。
     */
    @Test
    void batch45AiCampaignConfigAutoRotationColumnsAndCommentsLanded() {
        assertThat(tableExists("T_AI_CAMPAIGN_CONFIG")).isTrue();
        assertIntegerColumn("T_AI_CAMPAIGN_CONFIG", "AUTO_ROTATION_ENABLED");
        assertIntegerColumn("T_AI_CAMPAIGN_CONFIG", "AUTO_ROTATION_INTERVAL_SECONDS");
        assertThat(columnRemarks("T_AI_CAMPAIGN_CONFIG")).containsExactly(
                "配置ID",
                "所属战役（存战役表的 campaign_id；一个战役最多一行，唯一）",
                "是否开启 AI 托管：0 未开启 / 1 已开启（未开启时不能请求 AI 决策，40941）",
                "是否开启自动轮转：0 关 / 1 开（仅在 ai_enabled = 1 时生效；缺省 0 = 关；契约 §51.4）",
                "自动轮转间隔秒数（非战斗叙事两次发起之间的最小间隔；范围 1..60，缺省 3；契约 §51.4）",
                "备注（主持人自由填写）",
                "创建时间",
                "最后修改时间",
                "备用字段1（用途待定）",
                "备用字段2（用途待定）",
                "备用字段3（用途待定）");
    }

    @Test
    void campaignActionTableIsCreatedByStartupScript() {
        assertThat(tableExists("T_CAMPAIGN_ACTION")).isTrue();
    }

    /** 战役行动记录的中文说明逐字核对（表注释 + 全部字段注释，D168 删除 battle_id 后）。 */
    @Test
    void campaignActionChineseCommentsLandedVerbatim() {
        assertThat(tableRemark("T_CAMPAIGN_ACTION"))
                .isEqualTo("战役行动记录（战役层回合里每一次行动的结果：移动 / 命中检定 / 伤害与骰值 / 对话，供重放与审计）");

        assertThat(columnRemarks("T_CAMPAIGN_ACTION")).containsExactly(
                "行动记录ID",
                "所属战役（存战役的 campaign_id；回合的归属，必填）",
                "第几回合（从 1 起，与行动发生时战役的回合号一致；契约 §57.3 起回合号是战役层的）",
                "行动类型：移动 / 技能伤害 / 武器伤害 / 使用物品 / 施放技能 / 对话 / 结束回合（取字典 CAMPAIGN_ACTION_TYPE）",
                "行动者（存战役角色卡的 campaign_character_id；不再存参战者 ID——无战斗时也可能有行动）",
                "目标（存战役角色卡的 campaign_character_id；移动与无目标行动留空）",
                "移动起点行号（非移动行动留空）",
                "移动起点列号（非移动行动留空）",
                "移动终点行号（非移动行动留空）",
                "移动终点列号（非移动行动留空）",
                "本次移动消耗的体力点（= 最短路径上逐格 move_cost 之和；非移动行动留空；契约 §59）",
                "使用的技能（存技能表的 skill_id；技能伤害 / 施放技能行动填写，其余留空）",
                "使用的物品（存物品表的 item_id；使用物品行动、以及武器伤害行动所选武器填写，其余留空）",
                "命中值（10 + 敏捷修正 + 力量修正 + 魅力修正 − 目标敏捷修正，再加格子加成；非攻击行动留空）",
                "命中骰值（用战役层 T_CAMPAIGN.random_seed 掷出并写入，重放时逐值对齐；非攻击行动留空）",
                "是否命中：0 未命中 / 1 命中（非攻击行动留空）",
                "伤害值（技能伤害 = 技能基础伤害 + 各修正 − 目标各减免；武器伤害 = 武器 weapon_damage + 各修正 − 目标各减免；未命中或非攻击行动留空）",
                "目标受击前的生命值（非攻击行动留空）",
                "目标受击后的生命值（归零即把该角色在本战役置为「不可战斗」；非攻击行动留空）",
                "对话内容（仅「对话」行动填写；trim 后 1~100 字，其余行动留空；每角色每战役回合最多一条对话，批次 147）",
                "行动发生时间",
                "最后修改时间",
                "备用字段1（用途待定）",
                "备用字段2（用途待定）",
                "备用字段3（用途待定）");
    }


    /**
     * （D56，契约 §41.2）：新表 `T_CHARACTER_STATE` 真的建出来、
     * `character_id` 普通索引在，且设计源里的表注释 + 13 列注释逐字落库。
     *
     * 状态**没有唯一约束**：同一角色同一属性可以有多条（重复施放叠加，不合并、不设层数上限）。
     */
    @Test
    void batch34CharacterStateTableIndexAndCommentsLanded() {
        assertThat(tableExists("T_CHARACTER_STATE")).isTrue();
        assertThat(jdbc.queryForList(
                "select index_name from information_schema.indexes where table_name = 'T_CHARACTER_STATE'",
                String.class))
                .anyMatch(name -> "IDX_T_CHARACTER_STATE_01".equalsIgnoreCase(name));
        assertThat(tableRemark("T_CHARACTER_STATE")).isEqualTo(
                "角色状态（跨战斗的持续效果：属性修正 + 剩余回合；剩余回合按战役回合递减，不区分战斗 / 非战斗）");
        assertThat(columnRemarks("T_CHARACTER_STATE")).containsExactly(
                "状态ID",
                "角色卡（存角色卡的 character_id；状态挂在角色卡上、跨战役生效）",
                "修正的属性（取字典 CHAR_ATTR：力量 / 体质 / 精神 / 敏捷 / 魅力）",
                "属性修正值（可为负；并入有效属性时不受属性上限约束）",
                "来源类别：技能 / 物品（取字典 BATTLE_BUFF_SOURCE）",
                "来源主键（技能存 skill_id、物品存 item_id）",
                "剩余回合（每个战役回合 −1；为 0 即失效，行保留不物理删除）",
                "状态：生效中 / 已失效（取字典 CHARACTER_STATE_STATUS）",
                "创建时间",
                "最后修改时间",
                "备用字段1（用途待定）",
                "备用字段2（用途待定）",
                "备用字段3（用途待定）");
    }


    /**
     * 「不可战斗」按战役记（用户 2026-10-12 明确）——它落在既有的战役角色卡表上，**不新建表、不落角色卡**。
     *
     * 这里只管**列的形态**（`varchar(64)`）：中文说明的逐字核对归
     * {@link #newTablesChineseCommentsLandedVerbatim()}（同一契约只有一个 owner）。
     * 「没有阵亡 / 退役码值」由 `dictSeedRowsAreLoaded` 里的 `CHARACTER_STATUS` 断言盯着。
     */
    @Test
    void combatStatusColumnLandedOnCampaignCharacter() {
        Map<String, Object> column = jdbc.queryForMap(
                "select data_type, character_maximum_length from information_schema.columns "
                        + "where table_name = 'T_CAMPAIGN_CHARACTER' and column_name = 'COMBAT_STATUS'");

        assertThat(column.get("DATA_TYPE")).isEqualTo("CHARACTER VARYING");
        assertThat(number(column, "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(64);
    }


    /**
     * 口径守卫：**「一个格只站一个角色」必须留在应用层**（用户 2026-10-12，F3）。
     *
     * 理由：物品 / 技能 / 天赋都要能声明「允许同格」的**例外**，一旦给
     * `T_CHARACTER_POSITION` 加上 `(map_id, row_no, col_no)` 唯一约束，合法的例外会被一起拦掉。
     * 这条盯着「顺手补一条唯一约束」的回头路——实测：把那条唯一约束加回设计源，这条立刻变红。
     */
    @Test
    void sameCellOccupancyIsNotEnforcedByDatabase() {
        List<Map<String, Object>> offenders = jdbc.queryForList(
                "select i.index_name, count(*) as n from information_schema.indexes i "
                        + "join information_schema.index_columns c "
                        + "on c.index_name = i.index_name and c.table_name = i.table_name "
                        + "where i.table_name = 'T_CHARACTER_POSITION' "
                        + "and i.index_type_name = 'UNIQUE INDEX' "
                        + "group by i.index_name "
                        + "having count(*) = 3 "
                        + "and sum(case when c.column_name in ('MAP_ID', 'ROW_NO', 'COL_NO')"
                        + " then 1 else 0 end) = 3");

        assertThat(offenders)
                .as("T_CHARACTER_POSITION 上不该有 (map_id, row_no, col_no) 唯一约束")
                .isEmpty();
    }

    /** 规则书两张新表的中文说明逐字核对（表注释 + 全部字段注释）。 */
    @Test
    void ruleBookChineseCommentsLandedVerbatim() {
        assertThat(tableRemark("T_RULE_BOOK"))
                .isEqualTo("规则书（系统内置的规则手册书籍，启动时由内置正文幂等入库）");
        assertThat(columnRemarks("T_RULE_BOOK")).containsExactly(
                "规则书ID",
                "书名",
                "书籍简介（封面页展示）",
                "版本标识（如「2026-12-18 现行版」）",
                "创建时间", "最后修改时间",
                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）");

        assertThat(tableRemark("T_RULE_CHAPTER"))
                .isEqualTo("规则书章节（卷级目录节点 + 可阅读的章节点，两级树）");
        assertThat(columnRemarks("T_RULE_CHAPTER")).containsExactly(
                "规则章节ID",
                "所属规则书（存规则书的 rule_book_id）",
                "上级章节ID（为空 = 卷级目录节点；非空 = 该卷下可阅读的章，存所属卷的 rule_chapter_id）",
                "章节编号文案（如「第一卷」「第一章」）",
                "章节标题",
                "章节正文（Markdown 子集；卷级目录节点为空）",
                "排序号（同级内从小到大）",
                "创建时间", "最后修改时间",
                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）");
    }

    /** 规则书两张表真的被建出来，且目录树索引在（运行时库，不只是 schema 文件）。 */
    @Test
    void ruleBookTablesAndTreeIndexAreCreatedByStartupScript() {
        assertThat(tableExists("T_RULE_BOOK")).isTrue();
        assertThat(tableExists("T_RULE_CHAPTER")).isTrue();

        List<String> indexes = jdbc.queryForList(
                "select index_name from information_schema.indexes where table_name = 'T_RULE_CHAPTER'",
                String.class);
        assertThat(indexes).anyMatch(name -> "IDX_RULE_CHAPTER_TREE".equalsIgnoreCase(name));
    }

    /** 平台级 AI 中心配置表与人格表：列形态、注释逐字落库，人格按创建者与世界观建索引。 */
    @Test
    void aiCenterAdminConfigAndPersonaTablesAreCreatedWithComments() {
        assertThat(tableExists("T_AI_CENTER_ADMIN_CONFIG")).isTrue();
        assertThat(tableExists("T_PERSONA")).isTrue();

        // 主键列 NOT NULL（assertVarcharColumn 是给可空列用的，主键单独核对）
        Map<String, Object> adminId = jdbc.queryForMap(
                "select data_type, character_maximum_length, is_nullable from information_schema.columns "
                        + "where table_name = 'T_AI_CENTER_ADMIN_CONFIG' and column_name = 'ADMIN_ID'");
        assertThat(adminId.get("DATA_TYPE")).isEqualTo("CHARACTER VARYING");
        assertThat(number(adminId, "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(32);
        assertThat(adminId.get("IS_NULLABLE")).isEqualTo("NO");
        assertVarcharColumn("T_AI_CENTER_ADMIN_CONFIG", "BASE_URL", 500);
        assertVarcharColumn("T_AI_CENTER_ADMIN_CONFIG", "AI_CENTER_USER_ID", 128);
        assertVarcharColumn("T_AI_CENTER_ADMIN_CONFIG", "AUTH_TOKEN_CIPHER", 4000);
        assertThat(tableRemark("T_AI_CENTER_ADMIN_CONFIG"))
                .isEqualTo("平台级 AI 中心接入配置（全平台固定单行，admin_id = PLATFORM；所有管理员与店家同步共用；鉴权 Token 只存 AES-256-GCM 密文，接口永不回显）");
        assertThat(columnRemarks("T_AI_CENTER_ADMIN_CONFIG")).containsExactly(
                "配置行主键（平台级固定单行，恒为 PLATFORM；沿用列名/结构，不再按管理员隔离）",
                "平台级 AI 中心根地址（http/https，末尾斜杠会被去掉；为空 = 未配置）",
                "平台级 AI 中心用户ID（同步维度第一段；为空 = 未配置）",
                "AI 中心鉴权 Token 的 AES-256-GCM 密文（v1:Base64(IV|密文+认证标签)；绝不明文存储或回显）",
                "创建时间", "最后修改时间",
                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）");

        Map<String, Object> personaId = jdbc.queryForMap(
                "select data_type, character_maximum_length, is_nullable from information_schema.columns "
                        + "where table_name = 'T_PERSONA' and column_name = 'PERSONA_ID'");
        assertThat(personaId.get("DATA_TYPE")).isEqualTo("CHARACTER VARYING");
        assertThat(number(personaId, "CHARACTER_MAXIMUM_LENGTH")).isEqualTo(32);
        assertThat(personaId.get("IS_NULLABLE")).isEqualTo("NO");
        assertVarcharColumn("T_PERSONA", "PERSONA_NAME", 200);
        assertVarcharColumn("T_PERSONA", "TITLE", 200);
        assertVarcharColumn("T_PERSONA", "DESCRIPTION", 4000);
        assertVarcharColumn("T_PERSONA", "TAGS", 1000);
        assertThat(columnExists("T_PERSONA", "SYSTEM_PROMPT")).as("系统提示词列已移除（由 V4 删除）").isFalse();
        assertVarcharColumn("T_PERSONA", "WORLDVIEW_ID", 32);
        assertVarcharColumn("T_PERSONA", "STATUS", 64);
        assertVarcharColumn("T_PERSONA", "AI_CENTER_PERSONA_ID", 32);
        assertVarcharColumn("T_PERSONA", "CREATOR_ID", 32);
        assertThat(tableRemark("T_PERSONA"))
                .isEqualTo("人格（内容创作模块的 AI 人格配置，挂靠 PRD 世界观、按创建者隔离；角色卡 T_CHARACTER.persona_id 绑定到本表 persona_id）");
        assertThat(columnRemarks("T_PERSONA")).containsExactly(
                "人格ID（PRD 本地主键；角色卡 T_CHARACTER.persona_id 绑定到这里）",
                "人格名称",
                "身份 / 定位（可空，如「守门人」「冷静的向导」）",
                "人格介绍（可空，≤ 4000 字；作为人格介绍内容同步给 AI 中心与后续模型）",
                "标签（英文逗号分隔，可空）",
                "所属世界观（存世界观表的 worldview_id；必填，创建/编辑时校验存在且当前用户可见）",
                "状态：启用 / 停用 / 已删除（取字典 PERSONA_STATUS；已删除仅软删留痕）",
                "AI 中心返回的人格 ID（同步成功后保存；为空 = 尚未同步；同步失败不改动；决策请求使用它作为 npc.personaId）",
                "创建者（存用户表的 user_id；只有创建者本人可改删，列表只看自己的）",
                "创建时间", "最后修改时间",
                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）");

        assertThat(jdbc.queryForList(
                "select column_name from information_schema.index_columns "
                        + "where table_name = 'T_PERSONA' and index_name = 'IDX_T_PERSONA_01'",
                String.class))
                .as("人格索引建在 creator_id 上").containsExactly("CREATOR_ID");
        assertThat(jdbc.queryForList(
                "select column_name from information_schema.index_columns "
                        + "where table_name = 'T_PERSONA' and index_name = 'IDX_T_PERSONA_WORLDVIEW_ID'",
                String.class))
                .as("人格索引建在 worldview_id 上").containsExactly("WORLDVIEW_ID");
    }

    /** 决策协议 v2.0 第二步：T_AI_ACTION_CALL 新表与 T_CAMPAIGN_CHARACTER.ai_hosted 的列形态、注释与索引。 */
    @Test
    void aiStep2ActionCallTableAndHostingColumnMatchDesign() {
        assertThat(tableExists("T_AI_ACTION_CALL")).isTrue();
        assertIntegerColumn("T_CAMPAIGN_CHARACTER", "AI_HOSTED");
        assertThat(tableRemark("T_AI_ACTION_CALL"))
                .isEqualTo("AI 行动调用留痕（决策协议 v2.0：每次 HTTP 请求尝试一行，记录工具调用与执行结果；只增不改）");

        assertThat(columnExists("T_AI_ACTION_CALL", "CALL_ID")).isTrue();
        assertThat(jdbc.queryForObject(
                "select character_maximum_length from information_schema.columns "
                        + "where table_name = 'T_AI_ACTION_CALL' and column_name = 'CALL_ID'", Integer.class))
                .isEqualTo(32);
        assertVarcharColumn("T_AI_ACTION_CALL", "REQUEST_ID", 64);
        assertVarcharColumn("T_AI_ACTION_CALL", "CAMPAIGN_ID", 32);
        assertVarcharColumn("T_AI_ACTION_CALL", "CAMPAIGN_CHARACTER_ID", 32);
        assertVarcharColumn("T_AI_ACTION_CALL", "CHARACTER_ID", 32);
        assertVarcharColumn("T_AI_ACTION_CALL", "PERSONA_ID", 32);
        for (String numeric : List.of("ROUND_NO", "STEP_NO", "ATTEMPT_NO", "DURATION_MS")) {
            assertIntegerColumn("T_AI_ACTION_CALL", numeric);
        }
        assertVarcharColumn("T_AI_ACTION_CALL", "TOOL_NAME", 64);
        assertVarcharColumn("T_AI_ACTION_CALL", "TOOL_ARGUMENTS", 4000);
        assertVarcharColumn("T_AI_ACTION_CALL", "STATUS", 64);
        assertVarcharColumn("T_AI_ACTION_CALL", "REJECT_REASON", 500);
        assertVarcharColumn("T_AI_ACTION_CALL", "ACTION_ID", 32);
        assertVarcharColumn("T_AI_ACTION_CALL", "FAILURE_REASON", 1000);
        assertThat(columnRemarks("T_AI_ACTION_CALL")).containsExactly(
                "调用留痕ID（单次 HTTP 请求尝试一行）",
                "请求ID（单次 HTTP 请求唯一，与 AI 中心的 request_id 对应；最长 64）",
                "所属战役（存战役表的 campaign_id）",
                "行动的战役角色（存 T_CAMPAIGN_CHARACTER.campaign_character_id）",
                "行动的角色卡（存角色卡的 character_id）",
                "AI 中心侧的人格 ID（发起请求时由本地绑定人格的 ai_center_persona_id 解析得到）",
                "战役回合号（存战役表的 round_no）",
                "本回合该角色的第几步（1 起；每成功执行一个动作 +1）",
                "同一步的第几次尝试（1..3；非法动作重试时 +1）",
                "模型返回的工具名（失败或未返回时为空）",
                "模型返回的工具参数 JSON（原样留痕，不用于重放）",
                "调用状态：待响应 / 已拒绝 / 已执行 / 失败 / 已作废（取字典 AI_ACTION_CALL_STATUS）",
                "拒绝原因（工具调用非法或执行被规则拒绝时写入，作为下一次请求的 feedback）",
                "执行成功后对应的行动记录 ID（存 T_CAMPAIGN_ACTION.action_id；未执行时为空）",
                "失败原因摘要（超时、连接失败、模型失败、响应非法等；成功时为空）",
                "单次 HTTP 请求耗时毫秒数（未发出请求时为空）",
                "创建时间", "最后修改时间",
                "备用字段1（用途待定）", "备用字段2（用途待定）", "备用字段3（用途待定）");

        assertThat(jdbc.queryForList(
                "select column_name from information_schema.index_columns "
                        + "where table_name = 'T_AI_ACTION_CALL' and index_name = 'IDX_T_AI_ACTION_CALL_ROUND' "
                        + "order by ordinal_position", String.class))
                .containsExactly("CAMPAIGN_ID", "CAMPAIGN_CHARACTER_ID", "ROUND_NO");
        assertThat(jdbc.queryForList(
                "select column_name from information_schema.index_columns "
                        + "where table_name = 'T_AI_ACTION_CALL' and index_name = 'IDX_T_AI_ACTION_CALL_REQUEST'",
                String.class))
                .containsExactly("REQUEST_ID");
    }

}
