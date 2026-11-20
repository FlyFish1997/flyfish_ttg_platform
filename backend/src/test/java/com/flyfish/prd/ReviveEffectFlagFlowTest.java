package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 技能 / 物品「是否拥有复活效果」属性的端到端测试（契约 §75.2 / §75.3，业务规则 §32 R4）。
 *
 * 三条口径：
 *
 * 1. 列 `revive_effect` 是**可空整型**（`1` 有 / `0` 无）；历史行 / 未填的 `NULL` 一律按 **0** 读；
 * 2. 写入口 `reviveEffect` **可选、缺省 0**，只收 0 / 1，其它值 → `400/40000`
 *    （与 `firstStrike` 同一条归一化写法）；
 * 3. PUT 是**整体替换**（§26.2 / §36.3 的写入口纪律，与 `firstStrike` 一致）：不传即回到 0。
 *
 * 用例表：
 *
 * | # | 用例 | 判据 |
 * |---|---|---|
 * | ① | 建技能 / 物品不传 `reviveEffect` | 视图 `0`、库里落 `0`（缺省归一化，不写 NULL） |
 * | ② | 直接落 `NULL` 的历史行 | 视图 `0`（「NULL 按 0 读」） |
 * | ③ | 建时传 `1` | 视图 `1`、库里 `1`（技能 / 物品各一次） |
 * | ④ | 建时传 `2` / `-1` | `400/40000`（技能 / 物品各一次） |
 * | ⑤ | PUT 不传 `reviveEffect` | 回到 `0`（整体替换） |
 *
 * 「`reviveEffect = 1` 才允许给生命值 ≤ 0 的角色加血」这条**读侧闸门**不在这里验：它归
 * {@code ItemUseService#applyUse}（§75.4 效力边界），由战役桌面的复活用例覆盖。
 * 本类只盯属性本身的往返与校验，**不断言实现细节**——`T_SKILL` / `T_ITEM` 的列形态归
 * {@code SchemaInitTest}。
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）：只断言"我造的那条在 / 不在"，
 * 不断言"库里只有这一条"。
 */
class ReviveEffectFlagFlowTest extends AbstractApiTest {

    // ==================== ① 缺省 → 0（视图与库都归一） ====================

    /**
     * ①：建技能 / 物品**不传** `reviveEffect` → 视图 `0`、库里也落 `0`。
     *
     * 为什么库里是 `0` 而不是 `NULL`：写入口把缺省归一成 0（与 `firstStrike` / `stackable` 同一条），
     * `NULL` 只留给「加列之前就存在」的历史行（用例 ② 单独验）。
     */
    @Test
    void createWithoutReviveEffectDefaultsToZero() {
        String admin = adminToken();

        Map<String, Object> skill = createSkill(admin, skillBody("缺省复活技能-" + suffix));
        String skillId = skill.get("skillId").toString();
        assertThat(skill.get("reviveEffect")).as("技能不传 reviveEffect → 视图 0").isEqualTo(0);
        assertThat(storedSkillReviveEffect(skillId)).as("技能缺省值落库（不是 NULL）").isEqualTo(0);

        Map<String, Object> item = createItem(admin, itemBody("缺省复活物品-" + suffix));
        String itemId = item.get("itemId").toString();
        assertThat(item.get("reviveEffect")).as("物品不传 reviveEffect → 视图 0").isEqualTo(0);
        assertThat(storedItemReviveEffect(itemId)).as("物品缺省值落库（不是 NULL）").isEqualTo(0);
    }

    // ==================== ② 历史行 NULL → 视图 0 ====================

    /**
     * ②：直接落一条 `revive_effect` 为 `NULL` 的行（= 加列之前的历史数据），读接口按 **0** 回。
     *
     * 用 JDBC 造行而不走接口是有意的：接口写不出 NULL（缺省归一成 0），而"历史行怎么读"
     * 恰恰是这一列可空的唯一理由。
     */
    @Test
    void legacyNullReviveEffectReadsAsZero() {
        String admin = adminToken();

        String skillId = "it_rv_skl_" + suffix;
        jdbc.update("insert into public.t_skill "
                        + "(skill_id, skill_name, skill_type, status, revive_effect)"
                        + " values (?, ?, 'ACTIVE', 'ENABLED', null)",
                skillId, "历史复活技能-" + suffix);
        assertThat(jdbc.queryForObject(
                "select revive_effect from public.t_skill where skill_id = ?", Integer.class, skillId))
                .as("夹具：该行的 revive_effect 确实是 NULL")
                .isNull();
        assertThat(data(get("/api/skills/" + skillId, admin)).get("reviveEffect"))
                .as("历史 NULL 按 0 读（契约 §75.3 视图口径）").isEqualTo(0);

        String itemId = "it_rv_itm_" + suffix;
        jdbc.update("insert into public.t_item "
                        + "(item_id, item_name, item_type, volume, status, revive_effect)"
                        + " values (?, ?, 'MATERIAL', 1, 'ENABLED', null)",
                itemId, "历史复活物品-" + suffix);
        assertThat(jdbc.queryForObject(
                "select revive_effect from public.t_item where item_id = ?", Integer.class, itemId))
                .as("夹具：该行的 revive_effect 确实是 NULL")
                .isNull();
        assertThat(data(get("/api/items/" + itemId, admin)).get("reviveEffect"))
                .as("历史 NULL 按 0 读（契约 §75.3 视图口径）").isEqualTo(0);
    }

    // ==================== ③ 传 1 → 视图 1、库 1 ====================

    /** ③：建技能 / 物品时传 `reviveEffect = 1` → 视图 `1`、库里 `1`。 */
    @Test
    void createWithReviveEffectStoresAndReturnsOne() {
        String admin = adminToken();

        Map<String, Object> skill = createSkill(admin,
                bodyWith(skillBody("复活技能-" + suffix), "reviveEffect", 1));
        String skillId = skill.get("skillId").toString();
        assertThat(skill.get("reviveEffect")).as("技能视图回 reviveEffect").isEqualTo(1);
        assertThat(storedSkillReviveEffect(skillId)).as("技能 revive_effect 落库").isEqualTo(1);

        Map<String, Object> item = createItem(admin,
                bodyWith(itemBody("复活药水-" + suffix), "reviveEffect", 1));
        String itemId = item.get("itemId").toString();
        assertThat(item.get("reviveEffect")).as("物品视图回 reviveEffect").isEqualTo(1);
        assertThat(storedItemReviveEffect(itemId)).as("物品 revive_effect 落库").isEqualTo(1);
    }

    // ==================== ④ 非 0 / 1 → 400/40000 ====================

    /** ④：`reviveEffect` 只收 0 / 1；`2` 与 `-1` → `400/40000`（技能 / 物品各验一次）。 */
    @Test
    void reviveEffectAcceptsOnlyZeroOrOne() {
        String admin = adminToken();

        for (int bad : new int[] {2, -1}) {
            assertParamInvalid(post("/api/skills",
                    bodyWith(skillBody("越界复活技能-" + suffix), "reviveEffect", bad), admin));
            assertParamInvalid(post("/api/items",
                    bodyWith(itemBody("越界复活物品-" + suffix), "reviveEffect", bad), admin));
        }
    }

    // ==================== ⑤ PUT 不传 → 回到 0（整体替换） ====================

    /**
     * ⑤：建时传 `1`，PUT 不传 `reviveEffect` → 视图 `0`、库里 `0`。
     *
     * 这是 PUT 的**整体替换**语义（与 `firstStrike` / `useRange` 一致）：
     * 「不拥有复活效果」是可撤回的选择，不传就回到缺省值，而不是保留原值。
     */
    @Test
    void putWithoutReviveEffectResetsToZero() {
        String admin = adminToken();

        Map<String, Object> skill = createSkill(admin,
                bodyWith(skillBody("可撤销复活技能-" + suffix), "reviveEffect", 1));
        String skillId = skill.get("skillId").toString();
        assertThat(storedSkillReviveEffect(skillId)).as("前置：技能建时为 1").isEqualTo(1);

        Map<String, Object> skillUpdated = data(put("/api/skills/" + skillId,
                skillBody("可撤销复活技能-" + suffix), admin));
        assertThat(skillUpdated.get("reviveEffect")).as("技能 PUT 不传 = 回到 0").isEqualTo(0);
        assertThat(storedSkillReviveEffect(skillId)).as("技能库里也回到 0").isEqualTo(0);

        Map<String, Object> item = createItem(admin,
                bodyWith(itemBody("可撤销复活物品-" + suffix), "reviveEffect", 1));
        String itemId = item.get("itemId").toString();
        assertThat(storedItemReviveEffect(itemId)).as("前置：物品建时为 1").isEqualTo(1);

        Map<String, Object> itemUpdated = data(put("/api/items/" + itemId,
                itemBody("可撤销复活物品-" + suffix), admin));
        assertThat(itemUpdated.get("reviveEffect")).as("物品 PUT 不传 = 回到 0").isEqualTo(0);
        assertThat(storedItemReviveEffect(itemId)).as("物品库里也回到 0").isEqualTo(0);
    }

    // ==================== 辅助 ====================

    private String adminToken() {
        return createUserAndLogin("it_rv_admin_" + suffix, Roles.ADMIN);
    }

    /** 建技能的最小合法请求体：类型 ACTIVE（上限 5）、等级 1、不消耗点数。 */
    private Map<String, Object> skillBody(String skillName) {
        Map<String, Object> body = new HashMap<>();
        body.put("skillName", skillName);
        body.put("skillType", "ACTIVE");
        body.put("skillLevel", 1);
        body.put("costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 1)));
        return body;
    }

    /** 建物品的最小合法请求体：材料（无条件字段）、体积 1。 */
    private Map<String, Object> itemBody(String itemName) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", itemName);
        body.put("itemType", "MATERIAL");
        body.put("volume", 1);
        return body;
    }

    private Map<String, Object> bodyWith(Map<String, Object> body, String field, Object value) {
        Map<String, Object> copy = new HashMap<>(body);
        copy.put(field, value);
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

    private Integer storedSkillReviveEffect(String skillId) {
        return jdbc.queryForObject(
                "select revive_effect from public.t_skill where skill_id = ?", Integer.class, skillId);
    }

    private Integer storedItemReviveEffect(String itemId) {
        return jdbc.queryForObject(
                "select revive_effect from public.t_item where item_id = ?", Integer.class, itemId);
    }

    private void assertParamInvalid(ResponseEntity<Map> resp) {
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody())
                .isEqualTo(ErrorCode.PARAM_INVALID.code());
    }
}
