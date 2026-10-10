package com.flyfish.prd;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 字典查询接口的端到端测试（批次 2）。
 *
 * 要盯住的是**约定 6**（枚举值走字典、不写死在代码里）能不能真的用起来：
 * 前端下拉框的全部显示内容都来自这里，所以「顺序」「只出启用项」「字段名」都不是实现细节，
 * 而是契约——顺序错了下拉框就乱序，字段名错了前端直接读不到。
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离：所有子类共用一个库，而 `t_dict_item` 里
 * 本来就有一批 `schema.sql` 播下的种子字典（GENDER 等），所以**不能假设库是空的**——
 * 断言一律针对自己造的 `dictType`，只有一个用例刻意去验种子数据能流出来。
 */
class DictFlowTest extends AbstractApiTest {

    /** `status` 列的两个取值：1 启用 / 0 停用。 */
    private static final int ENABLED = 1;
    private static final int DISABLED = 0;

    // ---------- 分组接口 ----------

    @Test
    void loggedInUserGetsGroupedDicts() {
        String token = createShopAndLogin("it_dc_grp_" + suffix);
        String type = dictType();
        seedDictItem(type, "A", "甲", 1, ENABLED);
        seedDictItem(type, "B", "乙", 2, ENABLED);

        ResponseEntity<Map> resp = get("/api/dicts", token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody().get("code")).isEqualTo(ApiResponse.OK_CODE);

        Map<String, Object> myGroup = groupOf(dataList(resp), type);
        // 组的形状必须是 { dictType, items }——前端 DictGroupView 就这么定义的
        assertThat(myGroup.keySet()).containsExactlyInAnyOrder("dictType", "items");
        assertThat(codesOf(itemsOf(myGroup))).containsExactly("A", "B");
    }

    /** **只出启用项**（`status = 1`）：停用项一个都不许从两个入口漏出去。 */
    @Test
    void onlyEnabledItemsAreReturned() {
        String token = createShopAndLogin("it_dc_on_" + suffix);
        String type = dictType();
        seedDictItem(type, "ON", "启用项", 1, ENABLED);
        seedDictItem(type, "OFF", "停用项", 2, DISABLED);

        assertThat(codesOf(itemsOf(groupOf(dataList(get("/api/dicts", token)), type))))
                .containsExactly("ON");
        assertThat(codesOf(dataList(get("/api/dicts/" + type, token))))
                .containsExactly("ON");

        // 全被停用的类型 → 空数组，而不是 404（"没配字典"不是错误）
        String disabledOnly = dictType() + "_OFF";
        seedDictItem(disabledOnly, "X", "也是停用", 1, DISABLED);
        ResponseEntity<Map> resp = get("/api/dicts/" + disabledOnly, token);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(dataList(resp)).isEmpty();
    }

    /** 组内顺序：`sortNo` 升序，**同一 `sortNo` 时按 `itemCode`**。乱序插入也要出成有序。 */
    @Test
    void itemsAreSortedBySortNoThenItemCode() {
        String token = createShopAndLogin("it_dc_sort_" + suffix);
        String type = dictType();
        seedDictItem(type, "C", "丙", 3, ENABLED);
        seedDictItem(type, "B", "乙", 2, ENABLED);
        seedDictItem(type, "A", "甲", 2, ENABLED);   // 与 B 同 sortNo → 由 itemCode 决胜
        seedDictItem(type, "Z", "首", 1, ENABLED);

        List<String> expected = List.of("Z", "A", "B", "C");
        assertThat(codesOf(dataList(get("/api/dicts/" + type, token)))).containsExactlyElementsOf(expected);
        // 分组接口里，同一类型内部也正是这个顺序
        assertThat(codesOf(itemsOf(groupOf(dataList(get("/api/dicts", token)), type))))
                .containsExactlyElementsOf(expected);
    }

    // ---------- 单类型接口 ----------

    @Test
    void byTypeReturnsOnlyThatType() {
        String token = createShopAndLogin("it_dc_by_" + suffix);
        String mine = dictType();
        String other = dictType() + "_B";
        seedDictItem(mine, "M1", "我的项", 1, ENABLED);
        seedDictItem(other, "O1", "别人的项", 1, ENABLED);

        List<Map<String, Object>> items = dataList(get("/api/dicts/" + mine, token));

        assertThat(codesOf(items)).containsExactly("M1");
        assertThat(items).allSatisfy(row -> assertThat(row.get("dictType")).isEqualTo(mine));
    }

    /** 未知类型 → **200 + 空数组**，不是 404。 */
    @Test
    void unknownTypeReturnsEmptyArrayNot404() {
        String token = createShopAndLogin("it_dc_un_" + suffix);

        ResponseEntity<Map> resp = get("/api/dicts/IT_NO_SUCH_TYPE_" + suffix, token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody().get("code")).isEqualTo(ApiResponse.OK_CODE);
        assertThat(dataList(resp)).isEmpty();
    }

    // ---------- 出参字段名（前端 TS 类型写死）----------

    /**
     * 字段名与类型逐条核对：前端 `frontend/src/api/types.ts` 的 `DictItemView`
     * 按这 11 个名字写死，**少一个前端就读不到**；多一个虽不致命但会让契约漂移。
     */
    @Test
    void itemViewContainsExactlyTheFrozenFields() {
        String token = createShopAndLogin("it_dc_fld_" + suffix);
        String type = dictType();
        seedDictItem(type, "F1", "字段检查", 1, ENABLED, "#112233", new BigDecimal("1.50"));

        Map<String, Object> item = dataList(get("/api/dicts/" + type, token)).get(0);

        assertThat(item.keySet()).containsExactlyInAnyOrder(
                "dictId", "dictType", "itemCode", "itemLabel", "itemShort", "sortNo", "status",
                "colorValue", "numValue", "parentCode", "remark");

        assertThat(item.get("dictType")).isEqualTo(type);
        assertThat(item.get("itemCode")).isEqualTo("F1");
        assertThat(item.get("itemLabel")).isEqualTo("字段检查");
        assertThat(item.get("sortNo")).isEqualTo(1);
        assertThat(item.get("status")).isEqualTo(ENABLED);
        assertThat(item.get("colorValue")).isEqualTo("#112233");

        // numeric(18,2) 必须出成 **JSON 数字**（前端类型是 number | null），不是字符串
        assertThat(item.get("numValue")).isInstanceOf(Number.class);
        assertThat(item.get("numValue")).isEqualTo(1.5);

        // 没值的字段是 null，**不是被省略**——省略会让前端 `item.itemShort` 变成 undefined
        assertThat(item.get("itemShort")).isNull();
        assertThat(item.get("parentCode")).isNull();
        assertThat(item.get("remark")).isNull();
        assertThat(item.get("dictId")).isNotNull();
    }

    // ---------- 谁能读 ----------

    /** 任何登录用户都能读（下拉框人人都要），玩家也不例外。 */
    @Test
    void anyLoggedInUserCanReadDicts() {
        String player = createUserAndLogin("it_dc_pl_" + suffix, Roles.PLAYER);

        assertThat(get("/api/dicts", player).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get("/api/dicts/GENDER", player).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /** **匿名 401**：字典是内部码表，不进 permitAll；两个端点都要挡住。 */
    @Test
    void anonymousIsUnauthorized() {
        ResponseEntity<Map> all = get("/api/dicts", null);
        assertThat(all.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(all.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());

        ResponseEntity<Map> byType = get("/api/dicts/GENDER", null);
        assertThat(byType.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(byType.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
    }

    // ---------- 真实种子数据（约定 6 真的能跑起来）----------

    /**
     * 用 `schema.sql` 播下的真实字典验一遍：GENDER 三态按 `sortNo` 出成 男 / 女 / 未指定。
     *
     * 这条用例盯的不是我的实现，而是**"码表 → 接口"这条链路真的通**——
     * 只造自己的假数据的话，整条链路里"种子字典能不能被读出来"就没被验过。
     *
     * 断言用 `startsWith` 而不是 `containsExactly`：GENDER 是**共享的种子数据**，
     * 将来往里加一个码值是合法变更，不该让这条用例误报；而"顺序"的精确断言在
     * {@link #itemsAreSortedBySortNoThenItemCode} 里用我自己造的数据盯住了。
     */
    @Test
    void seededGenderDictFlowsThroughInOrder() {
        String token = createShopAndLogin("it_dc_seed_" + suffix);

        List<Map<String, Object>> byType = dataList(get("/api/dicts/GENDER", token));

        assertThat(codesOf(byType)).startsWith("M", "F", "U");
        assertThat(byType.get(0).get("itemLabel")).isEqualTo("男");

        // 两个入口对同一个类型必须给出一模一样的东西——分组不是另一套逻辑
        List<Map<String, Object>> inGroup = itemsOf(groupOf(dataList(get("/api/dicts", token)), "GENDER"));
        assertThat(codesOf(inGroup)).isEqualTo(codesOf(byType));
    }

    // ---------- 辅助 ----------

    /** 每个用例一种带 suffix 的字典类型，绝不与种子字典或其他用例撞车。 */
    private String dictType() {
        return "IT_DICT_" + suffix;
    }

    private void seedDictItem(String dictType, String itemCode, String itemLabel, int sortNo, int status) {
        seedDictItem(dictType, itemCode, itemLabel, sortNo, status, null, null);
    }

    private void seedDictItem(String dictType, String itemCode, String itemLabel, int sortNo, int status,
                              String colorValue, BigDecimal numValue) {
        jdbc.update("insert into public.t_dict_item "
                        + "(dict_id, dict_type, item_code, item_label, sort_no, status, "
                        + " color_value, num_value, created_at, updated_at) "
                        + "values (?, ?, ?, ?, ?, ?, ?, ?, current_timestamp, current_timestamp)",
                "it_dict_" + suffix + "_" + itemCode, dictType, itemCode, itemLabel, sortNo, status,
                colorValue, numValue);
    }

    private Map<String, Object> groupOf(List<Map<String, Object>> groups, String dictType) {
        List<Map<String, Object>> hit = groups.stream()
                .filter(group -> dictType.equals(group.get("dictType")))
                .toList();
        // 分组是按 dictType 归堆的，所以同一个 dictType 只该出现一次
        assertThat(hit).as("应当有且只有一个 dictType=%s 的分组", dictType).hasSize(1);
        return hit.get(0);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> itemsOf(Map<String, Object> group) {
        Object items = group.get("items");
        assertThat(items).as("分组里应当有 items 数组").isInstanceOf(List.class);
        return (List<Map<String, Object>>) items;
    }

    private List<String> codesOf(List<Map<String, Object>> items) {
        return items.stream().map(row -> String.valueOf(row.get("itemCode"))).toList();
    }
}
