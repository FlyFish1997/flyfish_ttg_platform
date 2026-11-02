package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 「默认天赋图标 + 默认物品图标」的端到端判据（规则正本：业务规则契约 §25 默认素材的通用规则）。
 *
 * 天赋图标与物品图标是默认素材的**第五、第六处**，六条口径与前三处完全相同，因此这里不重抄别处的
 * 结构，只钉住这两处**新出现的分叉点**：
 *
 * 1. **默认值只在读侧解析**（§25 R3）——`T_TALENT.icon_url` / `T_ITEM.icon_url` 存的永远是
 *    「用户填了什么」。这条靠响应看不出来（响应里 URL 一定是对的，无论默认值来自读侧还是在建
 *    定义时写库），只有直接查库才分得出来。
 * 2. **`iconUrl` 永不为 null + `iconIsDefault` 是布尔**（§25 R4）——两者必须成对断言，
 *    只验其中一个会放过前端的两种退化：URL 为 null（画不出图）与布尔恒 false（把「恢复默认」按钮藏起来）。
 * 3. **空白与 `null` 同等**（§25 R3）——表单里把图标撤掉之后提交的是空串，不是 null。
 * 4. **PUT 是整体替换**（§25 R1：用默认是可撤销的选择）——改定义时不传 `iconUrl`，图标必须退回默认，
 *    而不是"保持原值"。
 * 5. **物品默认图按物品类型挑**（§25 R3 在本处的选图规则）——七个 `ITEM_TYPE` 码值各对应一张图，
 *    `OTHER` / 未知码值落到通用兜底图。这一条是物品侧独有的，天赋图标**不**按天赋类型分。
 *
 * 数据一律用 {@link AbstractApiTest#suffix} 隔离：所有子类共用一个库，不能假设库是空的。
 */
class DefaultIconFlowTest extends AbstractApiTest {

    /** 默认天赋图标对外路径。 */
    private static final String DEFAULT_TALENT_ICON = "/api/assets/defaults/talent-icon.png";

    /** 通用默认物品图标（`OTHER` / 未知类型兜底）。 */
    private static final String DEFAULT_ITEM_ICON = "/api/assets/defaults/item-icon.png";

    /** 七个 `ITEM_TYPE` 码值 → 默认图标文件名（§25 R3 的选图规则，逐个钉死）。 */
    private static final Map<String, String> ITEM_TYPE_ICONS = Map.of(
            "WEAPON", "/api/assets/defaults/item-weapon-icon.png",
            "ARMOR", "/api/assets/defaults/item-armor-icon.png",
            "BACKPACK", "/api/assets/defaults/item-backpack-icon.png",
            "CONSUMABLE", "/api/assets/defaults/item-consumable-icon.png",
            "MATERIAL", "/api/assets/defaults/item-material-icon.png",
            "CURRENCY", "/api/assets/defaults/item-currency-icon.png",
            "OTHER", DEFAULT_ITEM_ICON);

    /** 八张默认图（白名单 + 打包资源是否齐全的兜底判据）。 */
    private static final List<String> ALL_DEFAULT_ICONS = List.of(
            "talent-icon.png",
            "item-icon.png",
            "item-weapon-icon.png",
            "item-armor-icon.png",
            "item-backpack-icon.png",
            "item-currency-icon.png",
            "item-consumable-icon.png",
            "item-material-icon.png");

    // ==================== 一、天赋图标 ====================

    /**
     * §25 R3 / R4：不传 `iconUrl` → 详情与列表都给出默认天赋图标地址，且 `iconIsDefault = true`。
     *
     * 为什么**列表也要**验：`TalentView` 只有一个装配点（`TalentView.of`），但调用它的路径有三条
     * （详情 / 列表 / 启停回显），「详情对、列表漏」是真实出现过的退化形态，而基础数据维护页
     * 正是列表页——用户第一眼看到的就是它。
     */
    @Test
    void talentWithoutCustomIconFallsBackToDefault() {
        String admin = adminToken();

        Map<String, Object> created = createTalent(admin, talentBody("默认图标天赋-" + suffix));
        String talentId = created.get("talentId").toString();

        assertThat(created.get("iconUrl")).as("不传 iconUrl → 生效值 = 默认天赋图标（§25 R4：永不为 null）")
                .isEqualTo(DEFAULT_TALENT_ICON);
        assertThat(created.get("iconIsDefault")).as("没有自定义图标 → true").isEqualTo(true);

        // 详情（第二个装配点）
        Map<String, Object> detail = data(get("/api/talents/" + talentId, admin));
        assertThat(detail.get("iconUrl")).as("详情页也要给生效值").isEqualTo(DEFAULT_TALENT_ICON);
        assertThat(detail.get("iconIsDefault")).isEqualTo(true);

        // 列表（第三个装配点）
        Map<String, Object> row = rowByKey(dataList(get("/api/talents", admin)), "talentId", talentId);
        assertThat(row.get("iconUrl")).as("列表页也必须给生效值（不是 null、也不是库内原值）")
                .isEqualTo(DEFAULT_TALENT_ICON);
        assertThat(row.get("iconIsDefault")).as("列表页也必须给布尔").isEqualTo(true);
    }

    /**
     * §25 R3 第一分支：传了自定义 `iconUrl` 就原样回显，`iconIsDefault = false`。
     *
     * 这是**优先级**判据而不是回显判据：天赋图标是单张兜底图，默认值一定算得出来，所以实现若写成
     * "先算默认再覆盖"，URL 仍可能是对的——只有布尔能把那种实现区分出来。
     */
    @Test
    void talentCustomIconTakesPrecedenceOverDefault() {
        String admin = adminToken();
        String customUrl = "/api/assets/uploads/0123456789abcdef0123456789abcdef";

        Map<String, Object> body = talentBody("自定义图标天赋-" + suffix);
        body.put("iconUrl", customUrl);
        Map<String, Object> created = createTalent(admin, body);

        assertThat(created.get("iconUrl")).as("自定义图标原样回显（§25 R3 第一分支优先）")
                .isEqualTo(customUrl);
        assertThat(created.get("iconIsDefault")).as("用了自定义图 → false").isEqualTo(false);
        assertThat(jdbc.queryForObject(
                "select icon_url from public.t_talent where talent_id = ?", String.class,
                created.get("talentId").toString()))
                .as("库内值 = 用户填的自定义地址").isEqualTo(customUrl);
    }

    /**
     * §25 R3：`iconUrl` **空白（空串 / 纯空白）与 `null` 同等**视为「用默认天赋图标」。
     *
     * 空串是生产上最常见的真实输入（表单里撤掉图标后提交的就是它）。若实现只判 `== null`，
     * 空串会被当成自定义值原样回显——前端 `<img src="">` 拿到的是一个指向当前页面的 URL，
     * 列表上就是一行碎图，而布尔还会说"这是自定义图标"。纯空白串一并压住：`DefaultAssets.hasText`
     * 用的是 `isBlank()`，这条同时钉住了"实现没有把 trim 漏掉"。
     */
    @Test
    void talentBlankIconUrlIsTreatedAsDefault() {
        String admin = adminToken();

        for (String blank : List.of("", "   ")) {
            Map<String, Object> body = talentBody("空白图标天赋-" + blank.length() + "-" + suffix);
            body.put("iconUrl", blank);
            Map<String, Object> created = createTalent(admin, body);

            assertThat(created.get("iconUrl"))
                    .as("iconUrl = \"%s\" 与 null 同等 → 默认天赋图标（§25 R3）", blank)
                    .isEqualTo(DEFAULT_TALENT_ICON);
            assertThat(created.get("iconIsDefault")).as("空白图标也算用默认图（\"%s\"）", blank)
                    .isEqualTo(true);
        }
    }

    /**
     * §25 R3：**默认图标只在读侧解析**——`T_TALENT.icon_url` 仍然是空。
     *
     * 这条是靠响应看不出来的判据：响应里 `iconUrl` 一定是对的，无论默认值来自读侧解析还是来自
     * 建天赋时写库。写库的后果具体是：以后把默认天赋图标换成新素材，所有历史天赋都还挂着旧文件名，
     * 而这种退化要等部署后很久、有人抱怨"图标没更新"时才会被发现。
     */
    @Test
    void talentDefaultIconIsResolvedOnReadNotWrittenToDatabase() {
        String admin = adminToken();
        String talentId = createTalent(admin, talentBody("读侧解析图标-" + suffix))
                .get("talentId").toString();

        assertNoCustomIconInDb("t_talent", "talent_id", talentId,
                "库里必须仍是「用户填了什么」（这里是没填 → null / 空串），不能把默认图地址落库（§25 R3）");

        // 再读一次：读侧解析对**每一次读**都成立，不是只在建定义响应里补一次
        assertThat(data(get("/api/talents/" + talentId, admin)).get("iconUrl"))
                .as("详情页读口同样给出默认天赋图标").isEqualTo(DEFAULT_TALENT_ICON);
    }

    /**
     * §25 R5：`iconUrl` **可选、≤ 500**；超过 500（这里取 505）→ `400 / 40000`。
     *
     * 少了这条长度约束时，超长值会在写库那一刻才炸成 `500`（H2 的 `Value too long`），
     * 调用方拿到"服务器内部错误"——一个纯粹的表单错误被报成了系统故障。
     */
    @Test
    void talentIconUrlLongerThan500IsRejected() {
        String admin = adminToken();

        Map<String, Object> tooLong = talentBody("超长图标天赋-" + suffix);
        tooLong.put("iconUrl", "/api/assets/uploads/" + "a".repeat(485));
        ResponseEntity<Map> resp = post("/api/talents", tooLong, admin);
        assertThat(resp.getStatusCode()).as("505 字符的 iconUrl 是调用方错误，应为 400 而不是 500：%s",
                resp.getBody()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    /**
     * §25 R1 + §25 R5：改天赋时**不传 `iconUrl` → 退回默认天赋图标**（PUT 是整体替换）。
     *
     * ⚠️ 这一条与剧本封面的 `coverUrl` 是**相反**的口径（那边 `null = 不改`），必须单独钉住：
     * 凭"同是图片地址字段"去类比的实现会把改天赋的图标静默保留成旧值，而用户期望的是
     * 「我就是没填图标」＝默认图标。
     */
    @Test
    void talentUpdateWithoutIconUrlFallsBackToDefault() {
        String admin = adminToken();
        String customUrl = "/api/assets/uploads/ffffffffffffffffffffffffffffffff";

        Map<String, Object> body = talentBody("待改图标天赋-" + suffix);
        body.put("iconUrl", customUrl);
        String talentId = createTalent(admin, body).get("talentId").toString();

        ResponseEntity<Map> updated = put("/api/talents/" + talentId,
                talentBody("改名后图标天赋-" + suffix), admin);
        assertThat(updated.getStatusCode()).as("改天赋应当成功：%s", updated.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> view = data(updated);
        assertThat(view.get("iconUrl")).as("PUT 不传 iconUrl = 回到默认天赋图标（不是保持原值）")
                .isEqualTo(DEFAULT_TALENT_ICON);
        assertThat(view.get("iconIsDefault")).isEqualTo(true);
        assertNoCustomIconInDb("t_talent", "talent_id", talentId, "库里也要清掉自定义图标（只改视图不算数）");

        // 显式传 null 同义（省略键与显式 null 在整体替换里是一回事）
        Map<String, Object> withCustom = talentBody("再改图标天赋-" + suffix);
        withCustom.put("iconUrl", customUrl);
        assertThat(data(put("/api/talents/" + talentId, withCustom, admin)).get("iconUrl"))
                .as("再传一次自定义图标应当生效").isEqualTo(customUrl);

        Map<String, Object> explicitNull = new LinkedHashMap<>(talentBody("又一次改名-" + suffix));
        explicitNull.put("iconUrl", null);
        ResponseEntity<Map> cleared = put("/api/talents/" + talentId, explicitNull, admin);
        assertThat(cleared.getStatusCode()).as("PUT 传 iconUrl = null 应当成功：%s", cleared.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(cleared).get("iconUrl")).as("显式 null 也回到默认天赋图标")
                .isEqualTo(DEFAULT_TALENT_ICON);
        assertThat(data(cleared).get("iconIsDefault")).isEqualTo(true);
    }

    // ==================== 二、物品图标：按类型挑图 ====================

    /**
     * §25 R3 的选图规则：**不传 `iconUrl` → 按 `itemType` 给对应类型的默认图**（七个码值全覆盖）。
     *
     * 为什么七种都要建一遍而不是抽查两种：映射表漏一个码值、或者把两个相邻类型接错（武器 ↔ 防具），
     * 抽查是发现不了的——而这两种错在页面上都只表现为"图标不对"，没有任何日志。
     * `OTHER` 单独算兜底语义：它是**合法码值**，但刻意落到通用图而不是第七张专属图。
     */
    @Test
    void itemWithoutCustomIconUsesDefaultIconOfItsType() {
        String admin = adminToken();

        for (Map.Entry<String, String> entry : ITEM_TYPE_ICONS.entrySet()) {
            String itemType = entry.getKey();
            String expected = entry.getValue();

            Map<String, Object> created = createItem(admin,
                    itemBody("默认图标" + itemType + "-" + suffix, itemType));
            String itemId = created.get("itemId").toString();

            assertThat(created.get("iconUrl"))
                    .as("%s 的默认物品图标应为 %s（§25 R3 按类型选图）", itemType, expected)
                    .isEqualTo(expected);
            assertThat(created.get("iconIsDefault")).as("%s 没有自定义图标 → true", itemType)
                    .isEqualTo(true);

            // 详情与列表同一条解析：物品定义列表是基础数据页与上架页的共用读口
            assertThat(data(get("/api/items/" + itemId, admin)).get("iconUrl"))
                    .as("%s 的详情也要给类型默认图", itemType).isEqualTo(expected);
            assertThat(rowByKey(dataList(get("/api/items", admin)), "itemId", itemId).get("iconUrl"))
                    .as("%s 的列表也要给类型默认图", itemType).isEqualTo(expected);
        }
    }

    /**
     * 历史脏值兜底（§25 R4：生效值永不为 `null`）：`item_type` 为空 / 非字典码值时 → 通用兜底图。
     *
     * 这条走**真实读路径**而不是直接调 `DefaultAssets`，理由与其它判据一致：要证明的是
     * 「读接口遇到这种行不会炸、也不会给 null」。写入口按字典校验，所以这种行只可能来自历史数据
     * （字典码值被删过之类），把库里那一列直接改掉正是它的真实形态。
     */
    @Test
    void itemWithBlankOrUnknownTypeFallsBackToGenericIcon() {
        String admin = adminToken();

        String itemId = createItem(admin, itemBody("历史脏类型物品-" + suffix, "OTHER"))
                .get("itemId").toString();

        jdbc.update("update public.t_item set item_type = null where item_id = ?", itemId);
        Map<String, Object> blankType = data(get("/api/items/" + itemId, admin));
        assertThat(blankType.get("iconUrl")).as("itemType 为空 → 通用兜底图（§25 R4 永不为 null）")
                .isEqualTo(DEFAULT_ITEM_ICON);
        assertThat(blankType.get("iconIsDefault")).isEqualTo(true);

        jdbc.update("update public.t_item set item_type = 'LEGACY_TYPE' where item_id = ?", itemId);
        Map<String, Object> unknownType = data(get("/api/items/" + itemId, admin));
        assertThat(unknownType.get("iconUrl")).as("未知码值 → 通用兜底图，不是 404 / 500")
                .isEqualTo(DEFAULT_ITEM_ICON);
        assertThat(unknownType.get("iconIsDefault")).isEqualTo(true);
    }

    /**
     * §25 R3 第一分支：传了自定义 `iconUrl` 就原样回显，`iconIsDefault = false`——
     * **与物品类型无关**（自定义图优先于按类型选图）。
     */
    @Test
    void itemCustomIconTakesPrecedenceOverDefault() {
        String admin = adminToken();
        String customUrl = "/api/assets/uploads/0123456789abcdef0123456789abcdef";

        Map<String, Object> body = itemBody("自定义图标武器-" + suffix, "WEAPON");
        body.put("iconUrl", customUrl);
        Map<String, Object> created = createItem(admin, body);

        assertThat(created.get("iconUrl")).as("自定义图标原样回显（§25 R3 第一分支优先）")
                .isEqualTo(customUrl);
        assertThat(created.get("iconIsDefault")).as("用了自定义图 → false").isEqualTo(false);
        assertThat(jdbc.queryForObject(
                "select icon_url from public.t_item where item_id = ?", String.class,
                created.get("itemId").toString()))
                .as("库内值 = 用户填的自定义地址").isEqualTo(customUrl);
    }

    /**
     * §25 R3：`iconUrl` **空白（空串 / 纯空白）与 `null` 同等**视为「用默认物品图标」——
     * 且默认图仍然**按该物品的类型**挑，不是退回通用图。
     */
    @Test
    void itemBlankIconUrlIsTreatedAsDefault() {
        String admin = adminToken();

        for (String blank : List.of("", "   ")) {
            Map<String, Object> body = itemBody("空白图标背包-" + blank.length() + "-" + suffix,
                    "BACKPACK");
            body.put("iconUrl", blank);
            Map<String, Object> created = createItem(admin, body);

            assertThat(created.get("iconUrl"))
                    .as("iconUrl = \"%s\" 与 null 同等 → 按类型（BACKPACK）的默认图（§25 R3）", blank)
                    .isEqualTo(ITEM_TYPE_ICONS.get("BACKPACK"));
            assertThat(created.get("iconIsDefault")).as("空白图标也算用默认图（\"%s\"）", blank)
                    .isEqualTo(true);
        }
    }

    /**
     * §25 R3：**默认图标只在读侧解析**——`T_ITEM.icon_url` 仍然是空。
     *
     * 物品侧写库的代价比天赋侧更大：默认图是**按类型挑的**，一旦落库，用户后来把物品类型从
     * 武器改成防具，图标还会挂着武器那张——而响应里两边的 URL 都"看起来是对的"。
     */
    @Test
    void itemDefaultIconIsResolvedOnReadNotWrittenToDatabase() {
        String admin = adminToken();
        String itemId = createItem(admin, itemBody("读侧解析物品图标-" + suffix, "WEAPON"))
                .get("itemId").toString();

        assertNoCustomIconInDb("t_item", "item_id", itemId,
                "库里必须仍是「用户填了什么」（这里是没填 → null / 空串），不能把默认图地址落库（§25 R3）");

        assertThat(data(get("/api/items/" + itemId, admin)).get("iconUrl"))
                .as("详情页读口同样给出默认物品图标")
                .isEqualTo(ITEM_TYPE_ICONS.get("WEAPON"));
    }

    /** §25 R5：`iconUrl` 可选、≤ 500；超过 500（这里取 505）→ `400 / 40000`（与天赋 / 技能同一条口径）。 */
    @Test
    void itemIconUrlLongerThan500IsRejected() {
        String admin = adminToken();

        Map<String, Object> tooLong = itemBody("超长图标物品-" + suffix, "MATERIAL");
        tooLong.put("iconUrl", "/api/assets/uploads/" + "a".repeat(485));
        ResponseEntity<Map> resp = post("/api/items", tooLong, admin);
        assertThat(resp.getStatusCode()).as("505 字符的 iconUrl 是调用方错误，应为 400 而不是 500：%s",
                resp.getBody()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    /**
     * §25 R1 + §25 R5：改物品时**不传 `iconUrl` → 退回默认物品图标**，且默认图跟着**新的类型**走。
     *
     * 后半句是物品侧独有的判据：读侧解析若写成"建定义时算一次默认图存在内存里"，改类型后图标会不跟着变。
     * 用一个「武器 → 防具」的改动把这条钉住：不传 `iconUrl` 时，URL 必须从武器图变成防具图。
     */
    @Test
    void itemUpdateWithoutIconUrlFallsBackToDefaultOfNewType() {
        String admin = adminToken();
        String customUrl = "/api/assets/uploads/ffffffffffffffffffffffffffffffff";

        Map<String, Object> body = itemBody("待改图标武器-" + suffix, "WEAPON");
        body.put("iconUrl", customUrl);
        String itemId = createItem(admin, body).get("itemId").toString();

        // 整体替换：改成防具且不传 iconUrl → 回到「防具」的默认图（不是保持武器图，也不是保持自定义图）
        ResponseEntity<Map> updated = put("/api/items/" + itemId,
                itemBody("改名后图标防具-" + suffix, "ARMOR"), admin);
        assertThat(updated.getStatusCode()).as("改物品应当成功：%s", updated.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> view = data(updated);
        assertThat(view.get("iconUrl")).as("PUT 不传 iconUrl = 回到新类型（ARMOR）的默认图")
                .isEqualTo(ITEM_TYPE_ICONS.get("ARMOR"));
        assertThat(view.get("iconIsDefault")).isEqualTo(true);
        assertNoCustomIconInDb("t_item", "item_id", itemId, "库里也要清掉自定义图标（只改视图不算数）");

        // 显式传 null 同义（省略键与显式 null 在整体替换里是一回事）
        Map<String, Object> withCustom = itemBody("再改图标物品-" + suffix, "ARMOR");
        withCustom.put("iconUrl", customUrl);
        assertThat(data(put("/api/items/" + itemId, withCustom, admin)).get("iconUrl"))
                .as("再传一次自定义图标应当生效").isEqualTo(customUrl);

        Map<String, Object> explicitNull = new LinkedHashMap<>(
                itemBody("又一次改名-" + suffix, "ARMOR"));
        explicitNull.put("iconUrl", null);
        ResponseEntity<Map> cleared = put("/api/items/" + itemId, explicitNull, admin);
        assertThat(cleared.getStatusCode()).as("PUT 传 iconUrl = null 应当成功：%s", cleared.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(cleared).get("iconUrl")).as("显式 null 也回到默认物品图标")
                .isEqualTo(ITEM_TYPE_ICONS.get("ARMOR"));
        assertThat(data(cleared).get("iconIsDefault")).isEqualTo(true);
    }

    // ==================== 三、八张默认图真的能取到（白名单 + 资源都在）====================

    /**
     * 接口契约 §63.3：八张默认图**匿名**可读、`image/png`、body 是真图。
     *
     * 这条是整批的**兜底判据**，理由是失败形态特别隐蔽：`iconUrl` 拼对了、库对了、接口响应全对，
     * 但只要 `DefaultAssets.DEFAULT_FILE_NAMES` 漏了某个名字（或打包漏了资源文件），这个 URL 就是
     * `404`——而页面上表现出来只是"一行碎图"，没有任何日志。八张一次扫过去，漏哪个都会指名道姓。
     *
     * 断言用 `> 1000` 字节而不是固定值：这条盯的是「真的把 PNG 二进制读出来」，不是素材本身的大小。
     */
    @Test
    void allEightDefaultIconsAreReadableAnonymouslyAsPng() {
        for (String fileName : ALL_DEFAULT_ICONS) {
            ResponseEntity<byte[]> resp = getBinary("/api/assets/defaults/" + fileName, null);

            assertThat(resp.getStatusCode())
                    .as("默认图 %s 必须匿名可读（<img> 带不上 Authorization 头；"
                            + "404 = 白名单漏加或资源没打包）", fileName)
                    .isEqualTo(HttpStatus.OK);
            assertThat(resp.getHeaders().getContentType()).as("%s 必须是 PNG", fileName)
                    .isEqualTo(MediaType.IMAGE_PNG);
            assertThat(resp.getBody()).as("%s 的 body 必须是二进制字节", fileName).isNotNull();
            assertThat(resp.getBody().length).as("%s 返回了一张真正的图，不是占位空 body", fileName)
                    .isGreaterThan(1000);
        }
    }

    // ==================== 辅助 ====================

    private String adminToken() {
        return createUserAndLogin("it_dficon_admin_" + suffix, Roles.ADMIN);
    }

    /** 建天赋的最小合法请求体：类型 GENERAL（上限 5）、等级 1、不传图标。 */
    private Map<String, Object> talentBody(String talentName) {
        Map<String, Object> body = new HashMap<>();
        body.put("talentName", talentName);
        body.put("talentType", "GENERAL");
        body.put("talentLevel", 1);
        return body;
    }

    /**
     * 建物品的最小合法请求体：按类型补上各自的**条件字段**（§26.2）。
     *
     * 货币那套要一起给（`volume = 0` + `isCurrency = 1` + `stackable = 1`），
     * 否则会被「双条件」校验第 47 条翻成 `40000`，那测的就不是图标了。
     */
    private Map<String, Object> itemBody(String itemName, String itemType) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", itemName);
        body.put("itemType", itemType);
        body.put("volume", 1);
        if ("ARMOR".equals(itemType)) {
            body.put("armorPart", "BODY");
        }
        if ("BACKPACK".equals(itemType)) {
            body.put("capacity", 5);
        }
        if ("CURRENCY".equals(itemType)) {
            body.put("volume", 0);
            body.put("isCurrency", 1);
            body.put("stackable", 1);
        }
        return body;
    }

    private Map<String, Object> createTalent(String admin, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/talents", body, admin);
        assertThat(resp.getStatusCode()).as("建天赋应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private Map<String, Object> createItem(String admin, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/items", body, admin);
        assertThat(resp.getStatusCode()).as("建物品应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    /**
     * 库里这一行**没有自定义图标**。
     *
     * 允许 `null` 与空串两种形态：写入口刻意**不**把空白归一成 null（`icon_url` 存的就是
     * "用户填了什么"），所以"没填"在库里可能是两种值。反过来，只要库里出现**任何非空白值**
     * 就说明默认图被落库了——那才是这条要抓的东西。
     */
    private void assertNoCustomIconInDb(String table, String idColumn, String id, String why) {
        String stored = jdbc.queryForObject(
                "select icon_url from public." + table + " where " + idColumn + " = ?",
                String.class, id);
        assertThat(stored == null || stored.isBlank())
                .as("%s；实际库内值 = %s", why, stored)
                .isTrue();
    }

    /** 按主键取列表里那一行；取不到直接失败（列表里还有别的用例造的数据）。 */
    private Map<String, Object> rowByKey(List<Map<String, Object>> rows, String key, String id) {
        return rows.stream()
                .filter(row -> id.equals(String.valueOf(row.get(key))))
                .findFirst()
                .orElseThrow(() -> new AssertionError("列表里没有这一行：" + key + "=" + id));
    }

    /**
     * 匿名读一个**二进制**端点。
     *
     * 不能复用基座的 `get`：它固定 `Accept: application/json`，拿图片会先撞
     * `HttpMediaTypeNotAcceptableException` → `406`，测到的根本不是图片这条路
     * （照 `SkillIconFlowTest#getBinary` 的同一口径）。
     */
    private ResponseEntity<byte[]> getBinary(String url, String token) {
        RestClient.RequestHeadersSpec<?> spec = client.get().uri(url).accept(MediaType.ALL);
        if (token != null && !token.isBlank()) {
            spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return spec.retrieve()
                .onStatus(status -> true, (request, response) -> {
                    // 与基座同口径：4xx/5xx 也要原样拿回来做断言
                })
                .toEntity(byte[].class);
    }
}
