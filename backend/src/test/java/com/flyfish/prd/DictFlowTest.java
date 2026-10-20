package com.flyfish.prd;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 字典接口的端到端测试：公开读（批次 2）+ 管理员码值维护（批次 28，契约 §35.2 / §35.3）。
 *
 * 要盯住的是**约定 6**（枚举值走字典、不写死在代码里）能不能真的用起来：
 * 前端下拉框的全部显示内容都来自这里，所以「顺序」「只出启用项」「字段名」都不是实现细节，
 * 而是契约——顺序错了下拉框就乱序，字段名错了前端直接读不到。
 *
 * 批次 28 的两条主线：① 维护页的 5 个管理员端点能真的改到**公开读**看到的东西
 * （新建出现 / 停用消失 / 再启用恢复）；② 停用一个码值后，**新写入**引用它会被
 * {@code DictService.requireCode} 按 `40000` 拒掉（历史数据不重写）。
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离：所有子类共用一个库，而 `t_dict_item` 里
 * 本来就有一批 `schema.sql` 播下的种子字典（GENDER 等），所以**不能假设库是空的**——
 * 断言一律针对自己造的 `dictType`，只有一个用例刻意去验种子数据能流出来。
 * 同理**绝不停用种子码值**（那会污染同一次 `mvn test` 里的其它类）：要验停用就只停自己新建的码值。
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

    // ==================== 批次 28：管理员码值维护（契约 §35.2 / §35.3）====================

    /**
     * `GET /api/admin/dicts` **含停用项**（公开读不含）。
     * 能区分两种错法：① 全量列表误用公开读的 `status = 1` 过滤（停用项看不见，维护页没法把它启用回来）；
     * ② 公开读被顺手改成含停用项（下拉框会冒出停用码值）。
     */
    @Test
    void adminListIncludesDisabledItems() {
        String admin = adminToken();
        String type = dictType();
        String enabledId = seedDictItem(type, "ON", "启用项", 1, ENABLED);
        String disabledId = seedDictItem(type, "OFF", "停用项", 2, DISABLED);

        List<Map<String, Object>> items = itemsOf(groupOf(dataList(get("/api/admin/dicts", admin)), type));

        assertThat(codesOf(items)).containsExactly("ON", "OFF");
        // 字段形状与公开读完全相同（11 字段）：维护列表不能多带 createdAt / updatedAt 这类列
        assertThat(items.get(0).keySet()).containsExactlyInAnyOrder(
                "dictId", "dictType", "itemCode", "itemLabel", "itemShort", "sortNo", "status",
                "colorValue", "numValue", "parentCode", "remark");
        // 维护页靠 status 区分行状态，所以全量视图必须把它带出来（11 字段形状不变）
        assertThat(items.get(0).get("status")).isEqualTo(ENABLED);
        assertThat(items.get(1).get("status")).isEqualTo(DISABLED);
        assertThat(items.get(0).get("dictId")).isEqualTo(enabledId);
        assertThat(items.get(1).get("dictId")).isEqualTo(disabledId);

        // 公开读仍是"只出启用项"（批次 2 的口径一行不改）
        assertThat(codesOf(dataList(get("/api/dicts/" + type, admin)))).containsExactly("ON");
    }

    /**
     * 全量列表的排序：`dictType` 升序，组内 `sortNo` 升序再 `itemCode` 升序（契约 §35.2）。
     * 能区分"按主键 / 插入顺序返回"（乱序插入后立刻暴露）与"只按 sortNo 排、同序号不稳定"。
     */
    @Test
    void adminListSortsByDictTypeThenSortNoThenItemCode() {
        String admin = adminToken();
        String typeA = dictType() + "_A";
        String typeB = dictType() + "_B";
        seedDictItem(typeB, "B1", "B 组一", 1, ENABLED);
        seedDictItem(typeA, "C", "丙", 3, ENABLED);
        seedDictItem(typeA, "B", "乙", 2, ENABLED);
        seedDictItem(typeA, "A", "甲", 2, ENABLED);   // 与 B 同 sortNo → 由 itemCode 决胜
        seedDictItem(typeA, "Z", "首", 1, ENABLED);

        List<Map<String, Object>> groups = dataList(get("/api/admin/dicts", admin));

        List<String> myTypes = groups.stream()
                .map(group -> String.valueOf(group.get("dictType")))
                .filter(type -> type.equals(typeA) || type.equals(typeB))
                .toList();
        assertThat(myTypes).as("dictType 升序").containsExactly(typeA, typeB);
        assertThat(codesOf(itemsOf(groupOf(groups, typeA)))).containsExactly("Z", "A", "B", "C");
    }

    /**
     * 5 个新端点都只有管理员能调：店家 / 玩家 → `40300`（契约 §35.3）。
     * 能区分"只给两个写端点加了权限、漏了 `GET /api/admin/dicts`"与"权限判定挂在服务层但抛 500"。
     */
    @Test
    void nonAdminCannotCallAnyAdminDictEndpoint() {
        String admin = adminToken();
        String type = dictType();
        seedDictItem(type, "BASE", "占位项", 1, ENABLED);
        String dictId = createDictItem(admin, type, itemBody("NONADM", "管理员建的")).get("dictId").toString();

        String shop = createShopAndLogin("it_dc_shop_" + suffix);
        String player = createUserAndLogin("it_dc_ply_" + suffix, Roles.PLAYER);

        for (String token : List.of(shop, player)) {
            assertForbidden(get("/api/admin/dicts", token));
            assertForbidden(post("/api/dicts/" + type, itemBody("FORBID", "非管理员想建"), token));
            assertForbidden(put("/api/dicts/" + type + "/items/" + dictId,
                    updateBody("非管理员想改", 1), token));
            assertForbidden(post("/api/dicts/" + type + "/items/" + dictId + "/enable", null, token));
            assertForbidden(post("/api/dicts/" + type + "/items/" + dictId + "/disable", null, token));
        }

        // 403 之后没有副作用：名字没被改、新码值没落库
        assertThat(publicItem(admin, type, "NONADM").get("itemLabel")).isEqualTo("管理员建的");
        assertThat(codesOf(dataList(get("/api/dicts/" + type, admin))))
                .containsExactlyInAnyOrder("BASE", "NONADM");
    }

    /**
     * 新建码值：`status` 恒 1、未传字段取缺省（`sortNo` 0 / `colorValue` null），
     * 且**立刻**出现在公开读的两个入口。
     * 能区分"只写了库、没接进公开读"与"缺省值没落库（出成 null / 被省略）"。
     */
    @Test
    void adminCreatesItemAndPublicReadSeesIt() {
        String admin = adminToken();
        String type = dictType();
        seedDictItem(type, "BASE", "占位项", 9998, ENABLED);   // 先让类型存在：不能借 POST 造新类型

        Map<String, Object> body = itemBody(itemCode("NEW"), "新码值");
        body.put("sortNo", 7);
        body.put("colorValue", "#123456");
        Map<String, Object> created = createDictItem(admin, type, body);

        assertThat(created.get("dictType")).isEqualTo(type);
        assertThat(created.get("itemCode")).isEqualTo(itemCode("NEW"));
        assertThat(created.get("itemLabel")).isEqualTo("新码值");
        assertThat(created.get("sortNo")).isEqualTo(7);
        assertThat(created.get("colorValue")).isEqualTo("#123456");
        assertThat(created.get("status")).as("新建恒启用").isEqualTo(ENABLED);
        assertThat(created.get("itemShort")).as("未映射的列是 null，不是被省略").isNull();
        assertThat(created.get("dictId")).isNotNull();

        // 缺省值：不传 sortNo → 0，不传 colorValue → null
        Map<String, Object> defaults = createDictItem(admin, type, itemBody(itemCode("DEF"), "缺省值项"));
        assertThat(defaults.get("sortNo")).as("sortNo 缺省 0").isEqualTo(0);
        assertThat(defaults.get("colorValue")).as("colorValue 缺省 null").isNull();
        assertThat(defaults.get("status")).isEqualTo(ENABLED);

        // 两个公开读入口都立刻能看到，顺序按 sortNo 升序（BASE 的 9998 排在最后）
        List<String> expected = List.of(itemCode("DEF"), itemCode("NEW"), "BASE");
        assertThat(codesOf(dataList(get("/api/dicts/" + type, admin))))
                .containsExactlyElementsOf(expected);
        assertThat(codesOf(itemsOf(groupOf(dataList(get("/api/dicts", admin)), type))))
                .containsExactlyElementsOf(expected);
    }

    /**
     * 同类型 `itemCode` 重复 → `40932`（契约 §35.3）。
     * 能区分"没有前置判重、等唯一索引抛异常掉 500"与"判重通过但请求已部分写入"。
     */
    @Test
    void duplicateItemCodeIsRejected() {
        String admin = adminToken();
        String type = dictType();
        seedDictItem(type, "BASE", "占位项", 1, ENABLED);
        createDictItem(admin, type, itemBody("DUP", "第一个"));

        assertConflict(post("/api/dicts/" + type, itemBody("DUP", "第二个"), admin));

        // 第二次请求不能留下第二行
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_dict_item where dict_type = ? and item_code = ?",
                Integer.class, type, "DUP")).isEqualTo(1);
    }

    /**
     * **停用项也占码值名**：停用后再建同码仍 `40932`（契约 §35.3，唯一索引不看 status）。
     * 能区分"判重时只查启用项"——那会漏到数据库唯一索引上，变成 500 或误建重复行。
     * 这是本批最容易写错的一条。
     */
    @Test
    void disabledItemCodeStillOccupiesName() {
        String admin = adminToken();
        String type = dictType();
        seedDictItem(type, "BASE", "占位项", 1, ENABLED);
        String dictId = createDictItem(admin, type, itemBody("STOPPED", "先停用的项")).get("dictId").toString();
        assertThat(data(post("/api/dicts/" + type + "/items/" + dictId + "/disable", null, admin))
                .get("status")).isEqualTo(DISABLED);

        assertConflict(post("/api/dicts/" + type, itemBody("STOPPED", "停用后想重建"), admin));
    }

    /**
     * 新建的字段校验全部 `40000`（契约 §35.3）：码格式 / 名称 / 排序 / 颜色。
     * 每条请求**只错一个字段**、都从合法基线出发，所以失败原因唯一——
     * 能区分"少判了某一条"（会 200 或 500）与"判得过严"（末尾的合法边界会 400）。
     */
    @Test
    void invalidCreateFieldsAreRejected() {
        String admin = adminToken();
        String type = dictType();
        seedDictItem(type, "BASE", "占位项", 1, ENABLED);

        // ---- itemCode 格式：小写开头 / 含连字符 / 数字开头 / 空 / 超 64 / 缺省 ----
        assertParamInvalid(post("/api/dicts/" + type, itemBody("bad_code", "小写码"), admin));
        assertParamInvalid(post("/api/dicts/" + type, itemBody("BAD-CODE", "连字符码"), admin));
        assertParamInvalid(post("/api/dicts/" + type, itemBody("1ABC", "数字开头"), admin));
        assertParamInvalid(post("/api/dicts/" + type, itemBody("", "空码"), admin));
        assertParamInvalid(post("/api/dicts/" + type, itemBody("A" + "B".repeat(64), "超长码"), admin));
        assertParamInvalid(post("/api/dicts/" + type, itemBody(null, "缺码"), admin));

        // ---- itemLabel：全空白 / 缺省 / 超 200 ----
        assertParamInvalid(post("/api/dicts/" + type, itemBody(itemCode("BLANK"), "   "), admin));
        assertParamInvalid(post("/api/dicts/" + type, itemBody(itemCode("NOLABEL"), null), admin));
        assertParamInvalid(post("/api/dicts/" + type, itemBody(itemCode("LONG"), "长".repeat(201)), admin));

        // ---- sortNo：越界（0..9999 之外） ----
        Map<String, Object> negativeSort = itemBody(itemCode("NEGSORT"), "负排序");
        negativeSort.put("sortNo", -1);
        assertParamInvalid(post("/api/dicts/" + type, negativeSort, admin));
        Map<String, Object> hugeSort = itemBody(itemCode("BIGSORT"), "超大排序");
        hugeSort.put("sortNo", 10000);
        assertParamInvalid(post("/api/dicts/" + type, hugeSort, admin));

        // ---- colorValue：非 #RRGGBB ----
        Map<String, Object> badColor = itemBody(itemCode("BADCOLOR"), "坏颜色");
        badColor.put("colorValue", "red");
        assertParamInvalid(post("/api/dicts/" + type, badColor, admin));
        Map<String, Object> shortHex = itemBody(itemCode("SHORTHEX"), "短颜色");
        shortHex.put("colorValue", "#12345");
        assertParamInvalid(post("/api/dicts/" + type, shortHex, admin));

        // ---- 合法边界：0 / 9999、纯数字与下划线码、大小写混合颜色都必须过 ----
        Map<String, Object> edge = itemBody(itemCode("EDGE"), "边界值");
        edge.put("sortNo", 9999);
        edge.put("colorValue", "#aBcDeF");
        assertThat(post("/api/dicts/" + type, edge, admin).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(post("/api/dicts/" + type, itemBody("X_9", "数字下划线码"), admin).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    /**
     * `dictType` 必须已存在（任意状态）→ 否则 `40000`；**不能借新增码值造新类型**（契约 §35.2）。
     * 能区分"忘了判类型存在性"（会 200 并留下一个孤类型）与"把存在性判成'有启用项'"：
     * 末尾反向用例里一个**全部项都被停用**的类型仍然合法，必须能继续新增。
     */
    @Test
    void unknownDictTypeCannotBeUsedToCreateItem() {
        String admin = adminToken();
        String unknown = "IT_NO_SUCH_DICT_" + suffix;

        assertParamInvalid(post("/api/dicts/" + unknown, itemBody(itemCode("NOPE"), "没有这个类型"), admin));
        // 第二次仍 40000：说明第一次没有把类型"顺手造出来"
        assertParamInvalid(post("/api/dicts/" + unknown, itemBody(itemCode("NOPE2"), "还是没有"), admin));
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_dict_item where dict_type = ?",
                Integer.class, unknown)).isZero();
        assertThat(dataList(get("/api/dicts/" + unknown, admin))).isEmpty();

        // 反向：一个"所有项都被停用"的类型仍然是合法类型（存在性判据不看 status）
        String disabledOnlyType = dictType() + "_DISABLED_ONLY";
        seedDictItem(disabledOnlyType, "OFF", "全是停用项", 1, DISABLED);
        assertThat(post("/api/dicts/" + disabledOnlyType,
                itemBody(itemCode("REVIVE"), "停用类型下新增"), admin).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    /**
     * 改名称 / 排序 / 颜色（**整体替换**，契约 §35.2）：
     * ① 三字段真的落库并立刻出现在公开读；② 不传 colorValue = **清空**、不传 sortNo = 0；
     * ③ `itemCode` / `status` 不随 PUT 改变；④ PUT 同样做字段校验且失败无副作用。
     * 能区分"把整体替换写成局部更新（不传就保留旧值）"与"PUT 顺手改了码值 / 状态"。
     */
    @Test
    void updateReplacesLabelSortAndColor() {
        String admin = adminToken();
        String type = dictType();
        seedDictItem(type, "BASE", "占位项", 9998, ENABLED);

        Map<String, Object> body = itemBody("UPD", "原名");
        body.put("sortNo", 5);
        body.put("colorValue", "#112233");
        String dictId = createDictItem(admin, type, body).get("dictId").toString();
        String path = "/api/dicts/" + type + "/items/" + dictId;

        Map<String, Object> update = updateBody("改后的名称", 2);
        update.put("colorValue", "#AABBCC");
        Map<String, Object> updated = data(put(path, update, admin));
        assertThat(updated.get("itemLabel")).isEqualTo("改后的名称");
        assertThat(updated.get("sortNo")).isEqualTo(2);
        assertThat(updated.get("colorValue")).isEqualTo("#AABBCC");
        assertThat(updated.get("itemCode")).as("PUT 不收 itemCode").isEqualTo("UPD");
        assertThat(updated.get("status")).as("PUT 不收 status，启停走独立端点").isEqualTo(ENABLED);

        // 整体替换：只传 itemLabel → sortNo = 0、colorValue = null（清空），不是"这一项不改"
        Map<String, Object> onlyLabel = new HashMap<>();
        onlyLabel.put("itemLabel", "只改名称");
        Map<String, Object> replaced = data(put(path, onlyLabel, admin));
        assertThat(replaced.get("sortNo")).isEqualTo(0);
        assertThat(replaced.get("colorValue")).isNull();

        // 公开读与落库看到的就是新值（不是只改了响应）
        Map<String, Object> fromPublic = publicItem(admin, type, "UPD");
        assertThat(fromPublic.get("itemLabel")).isEqualTo("只改名称");
        assertThat(fromPublic.get("sortNo")).isEqualTo(0);
        assertThat(fromPublic.get("colorValue")).isNull();
        assertThat(jdbc.queryForObject(
                "select item_label from public.t_dict_item where dict_id = ?", String.class, dictId))
                .isEqualTo("只改名称");

        // PUT 也校验字段：缺 itemLabel → 40000，且失败后旧值没被改（先判后写）
        assertParamInvalid(put(path, Map.of("sortNo", 3), admin));
        assertThat(publicItem(admin, type, "UPD").get("itemLabel")).isEqualTo("只改名称");
    }

    /**
     * `dictId` 不存在，或存在于**别的** `dictType`（路径参数矛盾）→ `40421`（契约 §35.3），
     * PUT / enable / disable 三个按 id 定位的端点都一样。
     * 能区分"跨类型时按 dictId 直接改（会改到别的类型的数据）"与"跨类型报 40000 / 500"。
     */
    @Test
    void itemOfAnotherTypeOrMissingIsNotFound() {
        String admin = adminToken();
        String typeA = dictType() + "_A";
        String typeB = dictType() + "_B";
        seedDictItem(typeB, "BASE", "占位项", 1, ENABLED);
        String dictIdB = createDictItem(admin, typeB, itemBody("CROSS", "B 类型项")).get("dictId").toString();
        String missing = "it_missing_dict_" + suffix;

        // 跨类型：B 的 dictId 拿到 A 的路径下 → 40421；不存在同样 40421
        assertNotFound(put("/api/dicts/" + typeA + "/items/" + dictIdB, updateBody("跨类型改", 1), admin));
        assertNotFound(put("/api/dicts/" + typeA + "/items/" + missing, updateBody("不存在改", 1), admin));
        assertNotFound(post("/api/dicts/" + typeA + "/items/" + dictIdB + "/enable", null, admin));
        assertNotFound(post("/api/dicts/" + typeA + "/items/" + missing + "/enable", null, admin));
        assertNotFound(post("/api/dicts/" + typeA + "/items/" + dictIdB + "/disable", null, admin));
        assertNotFound(post("/api/dicts/" + typeA + "/items/" + missing + "/disable", null, admin));

        // 跨类型失败不能有副作用：B 的项名字与状态都还是原样
        assertThat(publicItem(admin, typeB, "CROSS").get("itemLabel")).isEqualTo("B 类型项");
    }

    /**
     * 启用 / 停用**幂等**，且立刻反映到公开读（契约 §35.2 行为）：停用消失、再启用恢复。
     * 能区分"停用只改了接口响应没改库"（公开读仍在）与"非幂等实现（重复启停报 409）"。
     */
    @Test
    void enableDisableAreIdempotentAndTogglePublicRead() {
        String admin = adminToken();
        String type = dictType();
        seedDictItem(type, "BASE", "占位项", 9998, ENABLED);
        Map<String, Object> body = itemBody("TOGGLE", "可停用项");
        body.put("sortNo", 1);
        String dictId = createDictItem(admin, type, body).get("dictId").toString();
        String path = "/api/dicts/" + type + "/items/" + dictId;

        // 停用：公开读立刻消失，管理员全量仍能看到它（维护页要能把它启用回来）
        assertThat(data(post(path + "/disable", null, admin)).get("status")).isEqualTo(DISABLED);
        assertThat(codesOf(dataList(get("/api/dicts/" + type, admin)))).containsExactly("BASE");
        List<Map<String, Object>> adminItems = itemsOf(groupOf(dataList(get("/api/admin/dicts", admin)), type));
        assertThat(codesOf(adminItems)).containsExactly("TOGGLE", "BASE");
        assertThat(adminItems.get(0).get("status")).isEqualTo(DISABLED);

        // 幂等：重复停用仍成功、状态仍是停用
        assertThat(data(post(path + "/disable", null, admin)).get("status")).isEqualTo(DISABLED);

        // 再启用：公开读立刻恢复；重复启用同样成功
        assertThat(data(post(path + "/enable", null, admin)).get("status")).isEqualTo(ENABLED);
        assertThat(codesOf(dataList(get("/api/dicts/" + type, admin)))).containsExactly("TOGGLE", "BASE");
        assertThat(data(post(path + "/enable", null, admin)).get("status")).isEqualTo(ENABLED);
    }

    /**
     * **停用码值挡住新写入**（契约 §35.2 行为）：`requireCode` 只认启用项。
     * 用 `ITEM_TYPE` 下的**临时新码**（绝不停用种子码，避免污染共享测试库），三步：
     * 启用时能建物品 → 停用后同一请求 `40000` → 再启用立刻恢复。
     * 能区分"requireCode 把停用项也算合法"（中间那步会 200）与"码值本身非法"（第一步就会失败）。
     */
    @Test
    void disabledCodeIsRejectedByRequireCodeOnItemWrite() {
        String admin = adminToken();
        String tempCode = itemCode("SMOKE_TYPE");
        String dictId = createDictItem(admin, "ITEM_TYPE",
                itemBody(tempCode, "临时物品类型")).get("dictId").toString();
        String path = "/api/dicts/ITEM_TYPE/items/" + dictId;

        // 正向先验：启用时拿它建物品能成功（否则后面的 40000 分不清是"停用"还是"码值非法"）
        assertThat(post("/api/items", newItemBody(tempCode, "启用时能建-" + suffix), admin).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        // 停用 → 公开读看不到这个码值，新写入引用它被 requireCode 拒绝
        assertThat(data(post(path + "/disable", null, admin)).get("status")).isEqualTo(DISABLED);
        assertThat(codesOf(dataList(get("/api/dicts/ITEM_TYPE", admin)))).doesNotContain(tempCode);
        assertParamInvalid(post("/api/items", newItemBody(tempCode, "停用后不能建-" + suffix), admin));

        // 再启用 → 立刻恢复可写（证明 40000 来自启用状态，不是码值本身非法）
        assertThat(data(post(path + "/enable", null, admin)).get("status")).isEqualTo(ENABLED);
        assertThat(post("/api/items", newItemBody(tempCode, "恢复后能建-" + suffix), admin).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    // ---------- 辅助 ----------

    /** 造一个管理员（批次 28 的写入口都只认它）。 */
    private String adminToken() {
        return createUserAndLogin("it_dc_admin_" + suffix, Roles.ADMIN);
    }

    /** 测试码值：大写前缀 + suffix 的十六进制片段（suffix 是小写，转大写才过 `^[A-Z]...`）。 */
    private String itemCode(String prefix) {
        return prefix + "_" + suffix.toUpperCase(Locale.ROOT);
    }

    /** 新建码值的请求体：只放两个必填项，其余字段由用例按需补。 */
    private Map<String, Object> itemBody(String itemCode, String itemLabel) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemCode", itemCode);
        body.put("itemLabel", itemLabel);
        return body;
    }

    /** 改码值的请求体（**不含 itemCode / status**，契约 §35.2）。 */
    private Map<String, Object> updateBody(String itemLabel, Integer sortNo) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemLabel", itemLabel);
        body.put("sortNo", sortNo);
        return body;
    }

    /** 建物品定义的最小合法请求体（`itemType` 用来验 requireCode）。 */
    private Map<String, Object> newItemBody(String itemType, String itemName) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", itemName);
        body.put("itemType", itemType);
        body.put("volume", 1);
        return body;
    }

    /** 管理员建码值并返回响应 data（断言 200——建失败时后面的断言会指错方向）。 */
    private Map<String, Object> createDictItem(String admin, String dictType, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/dicts/" + dictType, body, admin);
        assertThat(resp.getStatusCode()).as("建码值应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    /** 从公开读里按码值取一项（列表里还有别的项，不能按位置取）。 */
    private Map<String, Object> publicItem(String token, String dictType, String itemCode) {
        List<Map<String, Object>> items = dataList(get("/api/dicts/" + dictType, token));
        return items.stream()
                .filter(row -> itemCode.equals(row.get("itemCode")))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "公开读里没有码值 " + itemCode + "，实际：" + codesOf(items)));
    }

    private void assertParamInvalid(ResponseEntity<Map> resp) {
        assertError(resp, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
    }

    private void assertForbidden(ResponseEntity<Map> resp) {
        assertError(resp, HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
    }

    private void assertConflict(ResponseEntity<Map> resp) {
        assertError(resp, HttpStatus.CONFLICT, ErrorCode.DICT_ITEM_CODE_TAKEN);
    }

    private void assertNotFound(ResponseEntity<Map> resp) {
        assertError(resp, HttpStatus.NOT_FOUND, ErrorCode.DICT_ITEM_NOT_FOUND);
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).isEqualTo(status);
        assertThat(resp.getBody().get("code")).isEqualTo(code.code());
    }

    /** 每个用例一种带 suffix 的字典类型，绝不与种子字典或其他用例撞车。 */
    private String dictType() {
        return "IT_DICT_" + suffix;
    }

    /** 直接落库造一项（返回 `dictId`；批次 28 起部分用例要拿它去调管理员接口）。 */
    private String seedDictItem(String dictType, String itemCode, String itemLabel, int sortNo, int status) {
        return seedDictItem(dictType, itemCode, itemLabel, sortNo, status, null, null);
    }

    private String seedDictItem(String dictType, String itemCode, String itemLabel, int sortNo, int status,
                                String colorValue, BigDecimal numValue) {
        String dictId = "it_dict_" + suffix + "_" + itemCode;
        jdbc.update("insert into public.t_dict_item "
                        + "(dict_id, dict_type, item_code, item_label, sort_no, status, "
                        + " color_value, num_value, created_at, updated_at) "
                        + "values (?, ?, ?, ?, ?, ?, ?, ?, current_timestamp, current_timestamp)",
                dictId, dictType, itemCode, itemLabel, sortNo, status,
                colorValue, numValue);
        return dictId;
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
