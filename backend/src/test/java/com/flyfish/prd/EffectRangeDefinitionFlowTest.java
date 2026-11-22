package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 「作用距离」（`effectRange`）**定义层**的端到端测试（契约 §76.1 / §76.2 / 业务规则 §33 R1）。
 *
 * 结算层（释放点解析、作用集合、多目标结算）不在这里验：那是 `EffectRangeFlowTest` 与
 * `BattleService` 的判据（契约 §76.3 / §76.4，be-battle 的范围）。本类只盯住
 * 「技能 / 物品定义能不能**存、读、校验**这个字段」：
 *
 * | # | 判据 | 期望 |
 * |---|---|---|
 * | ① | 建技能 / 物品**不传** `effectRange` | 视图 `0`、库里落 `0`（空 = 0，不写 NULL） |
 * | ② | 显式传 `0` | 合法，视图 / 库都是 `0`（0 = 只作用释放点那一格） |
 * | ③ | 上边界 `99` | 合法，视图 / 库都是 `99` |
 * | ④ | `-1` 与 `100` | `400 / 40000`，message 带字段名与范围（技能 / 物品各验一次） |
 * | ⑤ | 历史行 `effect_range = NULL` | 详情与列表视图都归一成 `0` |
 * | ⑥ | PUT 不传 `effectRange` | 回到 `0`（整体替换；与 `useRange` 不传即回到 1 同源） |
 * | ⑦ | 详情与列表回读 | 两边都回显同一个值 |
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）：只断言「我造的那条」，不断言列表里只有我造的。
 */
class EffectRangeDefinitionFlowTest extends AbstractApiTest {

    // ==================== ①②③：合法值 ====================

    /** ①：不传 → 视图 `0`、库里 `0`（缺省归一化，不是 NULL）。 */
    @Test
    void defaultEffectRangeIsZeroAndStored() {
        String admin = adminToken();

        Map<String, Object> skill = createSkill(admin, skillBody("缺省作用距离技能-" + suffix));
        String skillId = skill.get("skillId").toString();
        assertThat(skill.get("effectRange")).as("技能不传 effectRange → 视图 0").isEqualTo(0);
        assertThat(skillEffectRangeInDb(skillId)).as("缺省值落库为 0（不是 NULL）").isEqualTo(0);

        Map<String, Object> item = createItem(admin, weaponBody("缺省作用距离武器-" + suffix));
        String itemId = item.get("itemId").toString();
        assertThat(item.get("effectRange")).as("物品不传 effectRange → 视图 0").isEqualTo(0);
        assertThat(itemEffectRangeInDb(itemId)).as("缺省值落库为 0（不是 NULL）").isEqualTo(0);
    }

    /** ②：显式 `0` 是合法值（0 = 只作用释放点那一格）。 */
    @Test
    void explicitZeroIsLegal() {
        String admin = adminToken();

        Map<String, Object> skill = createSkill(admin,
                withEffectRange(skillBody("零作用距离技能-" + suffix), 0));
        String skillId = skill.get("skillId").toString();
        assertThat(skill.get("effectRange")).isEqualTo(0);
        assertThat(skillEffectRangeInDb(skillId)).isEqualTo(0);

        Map<String, Object> item = createItem(admin,
                withEffectRange(weaponBody("零作用距离武器-" + suffix), 0));
        String itemId = item.get("itemId").toString();
        assertThat(item.get("effectRange")).isEqualTo(0);
        assertThat(itemEffectRangeInDb(itemId)).isEqualTo(0);
    }

    /** ③：上边界 `99` 合法。 */
    @Test
    void upperBoundary99IsLegal() {
        String admin = adminToken();

        Map<String, Object> skill = createSkill(admin,
                withEffectRange(skillBody("满作用距离技能-" + suffix), 99));
        String skillId = skill.get("skillId").toString();
        assertThat(skill.get("effectRange")).as("技能 99 回显").isEqualTo(99);
        assertThat(skillEffectRangeInDb(skillId)).as("技能 99 落库").isEqualTo(99);

        Map<String, Object> item = createItem(admin,
                withEffectRange(weaponBody("满作用距离武器-" + suffix), 99));
        String itemId = item.get("itemId").toString();
        assertThat(item.get("effectRange")).as("物品 99 回显").isEqualTo(99);
        assertThat(itemEffectRangeInDb(itemId)).as("物品 99 落库").isEqualTo(99);
    }

    // ==================== ④：越界 ====================

    /** ④：`-1` / `100` → `400 / 40000`，技能与物品各验一次；message 带当前值。 */
    @Test
    void outOfRangeIsRejected() {
        String admin = adminToken();

        for (int bad : new int[] {-1, 100}) {
            ResponseEntity<Map> skillResp = post("/api/skills",
                    withEffectRange(skillBody("越界作用距离技能-" + suffix), bad), admin);
            assertThat(skillResp.getStatusCode()).as("技能 effectRange=%s 应 400", bad)
                    .isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(skillResp.getBody().get("code")).as("技能 effectRange 越界码")
                    .isEqualTo(ErrorCode.PARAM_INVALID.code());
            assertThat(skillResp.getBody().get("message").toString())
                    .as("message 带字段名、范围与当前值")
                    .contains("effectRange 必须在 0 ~ 99 之间，当前 " + bad);
            assertThat(skillResp.getBody().get("data")).as("越界不落库、不回数据").isNull();

            ResponseEntity<Map> itemResp = post("/api/items",
                    withEffectRange(weaponBody("越界作用距离武器-" + suffix), bad), admin);
            assertThat(itemResp.getStatusCode()).as("物品 effectRange=%s 应 400", bad)
                    .isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(itemResp.getBody().get("code")).as("物品 effectRange 越界码")
                    .isEqualTo(ErrorCode.PARAM_INVALID.code());
            assertThat(itemResp.getBody().get("message").toString())
                    .contains("effectRange 必须在 0 ~ 99 之间，当前 " + bad);
        }
    }

    // ==================== ⑤：NULL → 0 ====================

    /**
     * ⑤：历史行 `effect_range = NULL`（本列引入之前写下的行）→ 详情与列表视图都归一成 `0`。
     *
     * 直接落库而不是走接口：写入口会把 NULL 归一成 0，构造不出「库里有 NULL」这个历史状态。
     */
    @Test
    void viewNormalizesNullToZero() {
        String admin = adminToken();
        LocalDateTime now = LocalDateTime.now();

        String skillId = "it-er-skill-" + suffix;
        jdbc.update("insert into public.t_skill "
                        + "(skill_id, skill_name, skill_type, status, created_at, updated_at) "
                        + "values (?, ?, 'ACTIVE', 'ENABLED', ?, ?)",
                skillId, "历史技能-" + suffix, now, now);
        assertThat(skillEffectRangeInDb(skillId)).as("夹具确实是 NULL").isNull();

        String itemId = "it-er-item-" + suffix;
        jdbc.update("insert into public.t_item "
                        + "(item_id, item_name, item_type, volume, status, created_at, updated_at) "
                        + "values (?, ?, 'CONSUMABLE', 1, 'ENABLED', ?, ?)",
                itemId, "历史物品-" + suffix, now, now);
        assertThat(itemEffectRangeInDb(itemId)).as("夹具确实是 NULL").isNull();

        // 详情
        assertThat(data(get("/api/skills/" + skillId, admin)).get("effectRange"))
                .as("技能历史行 NULL → 详情 0").isEqualTo(0);
        assertThat(data(get("/api/items/" + itemId, admin)).get("effectRange"))
                .as("物品历史行 NULL → 详情 0").isEqualTo(0);

        // 列表（同一口径，不是只在详情里归一）
        assertThat(findBy(dataList(get("/api/skills", admin)), "skillId", skillId).get("effectRange"))
                .as("技能历史行 NULL → 列表 0").isEqualTo(0);
        assertThat(findBy(dataList(get("/api/items", admin)), "itemId", itemId).get("effectRange"))
                .as("物品历史行 NULL → 列表 0").isEqualTo(0);
    }

    // ==================== ⑥：PUT 整体替换 ====================

    /** ⑥：建时传 `99`，PUT 不传 `effectRange` → 视图 / 库都回到 `0`（整体替换，与 `useRange` 同源）。 */
    @Test
    void putWithoutEffectRangeResetsToZero() {
        String admin = adminToken();

        Map<String, Object> skill = createSkill(admin,
                withEffectRange(skillBody("可撤销作用技能-" + suffix), 99));
        String skillId = skill.get("skillId").toString();
        assertThat(skill.get("effectRange")).isEqualTo(99);

        ResponseEntity<Map> skillUpdated = put("/api/skills/" + skillId,
                skillBody("撤销后的作用技能-" + suffix), admin);
        assertThat(skillUpdated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(skillUpdated).get("effectRange")).as("技能 PUT 不传 = 回到 0").isEqualTo(0);
        assertThat(skillEffectRangeInDb(skillId)).as("技能 PUT 不传 = 库里回到 0").isEqualTo(0);

        Map<String, Object> item = createItem(admin,
                withEffectRange(weaponBody("可撤销作用武器-" + suffix), 99));
        String itemId = item.get("itemId").toString();
        assertThat(item.get("effectRange")).isEqualTo(99);

        ResponseEntity<Map> itemUpdated = put("/api/items/" + itemId,
                weaponBody("撤销后的作用武器-" + suffix), admin);
        assertThat(itemUpdated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(itemUpdated).get("effectRange")).as("物品 PUT 不传 = 回到 0").isEqualTo(0);
        assertThat(itemEffectRangeInDb(itemId)).as("物品 PUT 不传 = 库里回到 0").isEqualTo(0);
    }

    // ==================== ⑦：详情 / 列表回读一致 ====================

    /** ⑦：同一份定义在详情与列表里回显同一个 `effectRange`（两处都读同一列、同一条归一化）。 */
    @Test
    void detailAndListReadBackConsistently() {
        String admin = adminToken();

        Map<String, Object> skill = createSkill(admin,
                withEffectRange(skillBody("回读作用技能-" + suffix), 5));
        String skillId = skill.get("skillId").toString();
        Map<String, Object> skillDetail = data(get("/api/skills/" + skillId, admin));
        Map<String, Object> skillRow = findBy(dataList(get("/api/skills", admin)), "skillId", skillId);
        assertThat(skillDetail.get("effectRange")).as("技能详情回读").isEqualTo(5);
        assertThat(skillRow.get("effectRange")).as("技能列表回读").isEqualTo(5);
        assertThat(skillRow.get("effectRange")).as("详情与列表一致").isEqualTo(skillDetail.get("effectRange"));

        Map<String, Object> item = createItem(admin,
                withEffectRange(weaponBody("回读作用武器-" + suffix), 4));
        String itemId = item.get("itemId").toString();
        Map<String, Object> itemDetail = data(get("/api/items/" + itemId, admin));
        Map<String, Object> itemRow = findBy(dataList(get("/api/items", admin)), "itemId", itemId);
        assertThat(itemDetail.get("effectRange")).as("物品详情回读").isEqualTo(4);
        assertThat(itemRow.get("effectRange")).as("物品列表回读").isEqualTo(4);
        assertThat(itemRow.get("effectRange")).as("详情与列表一致").isEqualTo(itemDetail.get("effectRange"));
    }

    // ==================== ⑧：范围类型（契约 §109） ====================

    /** §109.2：单体技能的作用距离只能为 0；显式 1 → 40000，message 点名字段。 */
    @Test
    void singleRangeTypeForbidsPositiveEffectRange() {
        String admin = adminToken();
        Map<String, Object> body = withEffectRange(skillBody("单体越距技能-" + suffix), 1);
        body.put("rangeType", "SINGLE");
        ResponseEntity<Map> resp = post("/api/skills", body, admin);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
        assertThat(resp.getBody().get("message").toString()).contains("单体技能的作用距离只能为 0");
    }

    /** §109.1 / §109.4：显式类型原样保存；不传按作用距离推断；历史 NULL 行按作用距离读回。 */
    @Test
    void rangeTypeIsStoredInferredAndReadBack() {
        String admin = adminToken();
        Map<String, Object> single = createSkill(admin, skillBody("默认单体技能-" + suffix));
        assertThat(single.get("rangeType")).as("作用距离 0 且不传类型 → 单体").isEqualTo("SINGLE");

        Map<String, Object> areaBody = skillBody("显式范围技能-" + suffix);
        areaBody.put("rangeType", "AREA");
        Map<String, Object> area = createSkill(admin, areaBody);
        assertThat(area.get("rangeType")).as("显式 AREA 原样保存").isEqualTo("AREA");

        Map<String, Object> inferred = createSkill(admin,
                withEffectRange(skillBody("推断范围技能-" + suffix), 2));
        assertThat(inferred.get("rangeType")).as("作用距离 2 且不传类型 → 范围").isEqualTo("AREA");

        String legacyId = "it-rt-skill-" + suffix;
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill (skill_id, skill_name, skill_type, status,"
                        + " created_at, updated_at) values (?, ?, 'ACTIVE', 'ENABLED', ?, ?)",
                legacyId, "历史范围技能-" + suffix, now, now);
        jdbc.update("update public.t_skill set effect_range = 3, range_type = null where skill_id = ?",
                legacyId);
        assertThat(data(get("/api/skills/" + legacyId, admin)).get("rangeType"))
                .as("历史行 NULL + 作用距离 3 → 范围").isEqualTo("AREA");
    }

    // ==================== 辅助 ====================

    private String adminToken() {
        return createUserAndLogin("it_er_admin_" + suffix, Roles.ADMIN);
    }

    /** 建技能的最小合法请求体：类型 ACTIVE（等级上限 5）、等级 1、不消耗点数。 */
    private Map<String, Object> skillBody(String skillName) {
        Map<String, Object> body = new HashMap<>();
        body.put("skillName", skillName);
        body.put("skillType", "ACTIVE");
        body.put("skillLevel", 1);
        body.put("costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 1)));
        return body;
    }

    /** 建物品的最小合法请求体：武器（`volume` 必填、`attackRange` 缺省 1）。 */
    private Map<String, Object> weaponBody(String itemName) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", itemName);
        body.put("itemType", "WEAPON");
        body.put("volume", 1);
        return body;
    }

    private Map<String, Object> withEffectRange(Map<String, Object> body, int effectRange) {
        Map<String, Object> copy = new HashMap<>(body);
        copy.put("effectRange", effectRange);
        return copy;
    }

    private Map<String, Object> createSkill(String admin, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/skills", body, admin);
        assertThat(resp.getStatusCode()).as("建技能应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private Map<String, Object> createItem(String admin, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/items", body, admin);
        assertThat(resp.getStatusCode()).as("建物品应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    /** 库里的 `effect_range`（`NULL` 时返回 `null`；用 `Integer` 而不是 `int` 正是为了区分）。 */
    private Integer skillEffectRangeInDb(String skillId) {
        return jdbc.queryForObject(
                "select effect_range from public.t_skill where skill_id = ?", Integer.class, skillId);
    }

    private Integer itemEffectRangeInDb(String itemId) {
        return jdbc.queryForObject(
                "select effect_range from public.t_item where item_id = ?", Integer.class, itemId);
    }

    /** 按主键在列表响应里找出自己造的那一行（列表里还有别的用例的数据）。 */
    private Map<String, Object> findBy(List<Map<String, Object>> rows, String key, String id) {
        return rows.stream()
                .filter(row -> id.equals(String.valueOf(row.get(key))))
                .findFirst()
                .orElseThrow(() -> new AssertionError("列表里应能找到 " + id));
    }
}
