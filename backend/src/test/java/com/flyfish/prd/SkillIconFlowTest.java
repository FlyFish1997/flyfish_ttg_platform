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
 * 「默认技能图标」的端到端判据（规则正本：业务规则契约 §25 默认素材的通用规则；接口落点 §66）。
 *
 * 这一批的**全部内容**是「技能定义多了一个可选的图标地址，读侧补默认图」，而它的口径与
 * 三类默认图（剧本封面 / 世界观封面 / 角色立绘）完全相同（同一条 §25）。所以这里不重抄别处的
 * 结构，只钉住**技能这一侧新出现的四个分叉点**：
 *
 * 1. **默认图标只在读侧解析**（§25 R3）——`T_SKILL.icon_url` 存的永远是「用户填了什么」。
 *    这条靠响应看不出来（响应里 URL 一定是对的，无论默认值来自读侧还是在建时写库），
 *    只有直接查库才分得出来，所以单独一条（{@link #defaultIconIsResolvedOnReadNotWrittenToDatabase()}）。
 * 2. **`iconUrl` 永不为 null + `iconIsDefault` 是布尔**（§25 R4）——两者必须成对断言，
 *    只验其中一个会放过前端的两种退化：URL 为 null（画不出图）与布尔恒 false（把「恢复默认」按钮藏起来）。
 * 3. **空白与 `null` 同等**（§25 R3）——前端把图标撤掉之后提交的是空串，不是 null。
 *    若实现只判 `== null`，用户点一下「移除图标」就会看到一行碎图。
 * 4. **PUT 是整体替换**（接口契约 §66.3 + §25 R1）——与 `useRange` 不传即回到 1 同源：
 *    改技能时不传 `iconUrl`，图标必须退回默认，而不是"保持原值"。这一点与剧本封面的
 *    `coverUrl` 恰好**相反**（那里是 `null = 不改`），所以必须单独钉住，不能凭类比推断。
 *
 * 数据一律用 {@link AbstractApiTest#suffix} 隔离：所有子类共用一个库，不能假设库是空的。
 */
class SkillIconFlowTest extends AbstractApiTest {

    /** 默认技能图标对外路径（接口契约 §66.4 的默认图清单）。 */
    private static final String DEFAULT_SKILL_ICON = "/api/assets/defaults/skill-icon.png";

    // ==================== 一、默认图标：读侧生效值 + 布尔 ====================

    /**
     * §25 R3 / R4：不传 `iconUrl` → 详情与列表都给出默认图标地址，且 `iconIsDefault = true`。
     *
     * 为什么**列表也要**验：`SkillView` 只有一个装配点（`SkillView.of`），但调用它的路径有三条
     * （详情 / 列表 / 启停回显）。`ScenarioView` 上「详情对、列表漏」是真实出现过的
     * 退化形态，而基础数据维护页正是列表页——用户第一眼看到的就是它。
     */
    @Test
    void skillWithoutCustomIconFallsBackToDefaultInDetailAndList() {
        String admin = adminToken();

        Map<String, Object> created = createSkill(admin, skillBody("默认图标技能-" + suffix));
        String skillId = created.get("skillId").toString();

        assertThat(created.get("iconUrl")).as("不传 iconUrl → 生效值 = 默认技能图标（§25 R4：永不为 null）")
                .isEqualTo(DEFAULT_SKILL_ICON);
        assertThat(created.get("iconIsDefault")).as("没有自定义图标 → true").isEqualTo(true);

        // 详情（第二个装配点）
        Map<String, Object> detail = data(get("/api/skills/" + skillId, admin));
        assertThat(detail.get("iconUrl")).as("详情页也要给生效值").isEqualTo(DEFAULT_SKILL_ICON);
        assertThat(detail.get("iconIsDefault")).isEqualTo(true);

        // 列表（第三个装配点）
        Map<String, Object> row = rowById(dataList(get("/api/skills", admin)), skillId);
        assertThat(row.get("iconUrl")).as("列表页也必须给生效值（不是 null、也不是库内原值）")
                .isEqualTo(DEFAULT_SKILL_ICON);
        assertThat(row.get("iconIsDefault")).as("列表页也必须给布尔").isEqualTo(true);
    }

    /**
     * §25 R3 第一分支：传了自定义 `iconUrl` 就原样回显，`iconIsDefault = false`。
     *
     * 这是**优先级**判据而不是回显判据：默认图一定算得出来（技能图标是单张兜底图，
     * 不像立绘要按种族 / 性别挑），所以实现若写成"先算默认再覆盖"或"只在算不出默认时才用自定义"，
     * 结果仍可能是对的 URL ——只有布尔能把那种实现区分出来。
     */
    @Test
    void customIconTakesPrecedenceOverDefault() {
        String admin = adminToken();
        String customUrl = "/api/assets/uploads/0123456789abcdef0123456789abcdef";

        Map<String, Object> body = skillBody("自定义图标技能-" + suffix);
        body.put("iconUrl", customUrl);
        Map<String, Object> created = createSkill(admin, body);

        assertThat(created.get("iconUrl")).as("自定义图标原样回显（§25 R3 第一分支优先）")
                .isEqualTo(customUrl);
        assertThat(created.get("iconIsDefault")).as("用了自定义图 → false").isEqualTo(false);

        // 库里存的也是用户填的值（不是默认图地址）
        assertThat(jdbc.queryForObject(
                "select icon_url from public.t_skill where skill_id = ?", String.class,
                created.get("skillId").toString()))
                .as("库内值 = 用户填的自定义地址").isEqualTo(customUrl);
    }

    /**
     * §25 R3：`iconUrl` **空白（空串）与 `null` 同等**视为「用默认图标」。
     *
     * 空串是**生产上最常见的真实输入**（表单里撤掉图标后提交的就是它），所以这条不是等价类里
     * 随手挑的一个值。若实现只判 `== null`，空串会被当成自定义值原样回显——前端 `<img src="">`
     * 拿到的是一个指向当前页面的 URL，列表上就是一行碎图，而布尔还会说"这是自定义图标"。
     *
     * 纯空白串（`"   "`）一并压住：`DefaultAssets.hasText` 用的是 `isBlank()`，这条同时钉住了
     * "实现没有把 trim 漏掉"。
     */
    @Test
    void blankIconUrlIsTreatedAsDefault() {
        String admin = adminToken();

        for (String blank : List.of("", "   ")) {
            // 名字带上一个编号区分两次建（`T_SKILL` 对 skill_name 没有唯一约束，但同名两行会让
            // 失败信息里的 "哪一次" 变模糊，这里不值当为省一行代码换来难读的输出）
            Map<String, Object> body = skillBody("空白图标技能-" + blank.length() + "-" + suffix);
            body.put("iconUrl", blank);
            Map<String, Object> created = createSkill(admin, body);

            assertThat(created.get("iconUrl"))
                    .as("iconUrl = \"%s\" 与 null 同等 → 默认图标（§25 R3）", blank)
                    .isEqualTo(DEFAULT_SKILL_ICON);
            assertThat(created.get("iconIsDefault")).as("空白图标也算用默认图（\"%s\"）", blank)
                    .isEqualTo(true);
        }
    }

    /**
     * §25 R3：**默认图标只在读侧解析**——`T_SKILL.icon_url` 仍然是空。
     *
     * 这条是本批**唯一一条靠响应看不出来的**判据：响应里 `iconUrl` 一定是对的，无论默认值
     * 来自读侧解析还是来自建技能时写库。只有直接查库分得出来。写库的后果具体是：
     * 以后把默认技能图标换成新素材，**所有历史技能都还挂着旧文件名**——而这种退化要等
     * 部署后好几个月、有人抱怨"图标没更新"时才会被发现，届时无从判断是哪一批写进去的。
     *
     * `null` 与空串两种"没填"的落库形态都允许（本批不把空白归一成 null，见 `SkillService` 的
     * 第 12 条注释），所以断言是「库里没有默认图地址」而不是「库里必须是 null」。
     */
    @Test
    void defaultIconIsResolvedOnReadNotWrittenToDatabase() {
        String admin = adminToken();
        String skillId = createSkill(admin, skillBody("读侧解析图标-" + suffix))
                .get("skillId").toString();

        assertNoCustomIconInDb(skillId, "库里必须仍是「用户填了什么」（这里是没填 → null / 空串），"
                + "不能把默认图地址落库（§25 R3）");

        // 再读一次：读侧解析对**每一次读**都成立，不是只在建技能响应里补一次
        assertThat(data(get("/api/skills/" + skillId, admin)).get("iconUrl"))
                .as("详情页读口同样给出默认图标").isEqualTo(DEFAULT_SKILL_ICON);
    }

    // ==================== 二、字段约束（§25 R5）====================

    /**
     * §25 R5：`iconUrl` **可选、≤ 500**；超过 500（这里取 505）→ `400 / 40000`。
     *
     * 500 既是**列宽**又（沿用三类封面的口径）是应用层上限，同源。少了这条长度约束时，
     * 超长值会在写库那一刻才炸成 `500`（H2 的 `Value too long`），调用方拿到"服务器内部错误"
     * ——一个纯粹的表单错误被报成了系统故障。所以这里断言的是 `400` 而不是"最终会被拒"。
     *
     * 同时给 500 字的**合法边界**：只判"超长被拒"的实现可以靠 `> 0` 之类的写法蒙过去，
     * 边界内必过才说明上限落在 500 而不是别的数。
     */
    @Test
    void iconUrlLongerThan500IsRejected() {
        String admin = adminToken();

        Map<String, Object> tooLong = skillBody("超长图标技能-" + suffix);
        tooLong.put("iconUrl", "/api/assets/uploads/" + "a".repeat(485));
        ResponseEntity<Map> resp = post("/api/skills", tooLong, admin);
        assertThat(resp.getStatusCode()).as("505 字符的 iconUrl 是调用方错误，应为 400 而不是 500：%s",
                resp.getBody()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        // 500 字（恰好等于列宽）是合法边界
        String exactly500 = "/api/assets/uploads/" + "b".repeat(480);
        assertThat(exactly500).hasSize(500);
        Map<String, Object> boundary = skillBody("满长图标技能-" + suffix);
        boundary.put("iconUrl", exactly500);
        Map<String, Object> created = createSkill(admin, boundary);
        assertThat(created.get("iconUrl")).as("500 字是上限内合法值").isEqualTo(exactly500);
        assertThat(created.get("iconIsDefault")).as("500 字仍算自定义图标").isEqualTo(false);
    }

    /**
     * §25 R5 的反向守卫：`iconUrl` **不做必填**，也不做 URL 形态校验。
     *
     * 这条防的是"把『必须上传图标或使用默认图标』理解成后端必填"这种读法。契约把它交给了
     * 前端控件（§25 R5），后端一旦强制非空，就把「使用默认图标」这条兜底路直接堵死了——
     * 而这恰恰是本批要支持的场景。所以不传必须 200，传一个不像 URL 的字符串也必须 200。
     */
    @Test
    void iconUrlIsOptionalAndNotUrlShaped() {
        String admin = adminToken();

        // 完全不传 → 200（默认图标）
        assertThat(post("/api/skills", skillBody("不传图标-" + suffix), admin).getStatusCode())
                .as("不传 iconUrl 必须成功（后端不强制上传图标，§25 R5）")
                .isEqualTo(HttpStatus.OK);

        // 不像 URL 的值也应原样接受：本字段是自由文本，与本批其它默认图字段同一条口径
        Map<String, Object> freeText = skillBody("自由文本图标-" + suffix);
        freeText.put("iconUrl", "not-a-url-at-all");
        Map<String, Object> created = createSkill(admin, freeText);
        assertThat(created.get("iconUrl")).as("iconUrl 不做 URL 形态校验，原样回显")
                .isEqualTo("not-a-url-at-all");
        assertThat(created.get("iconIsDefault")).isEqualTo(false);
    }

    // ==================== 三、PUT 整体替换（与剧本封面 coverUrl 的语义相反）====================

    /**
     * §25 R5 + `SkillDtos` 的 PUT 纪律（接口契约 §66.3）：改技能时**不传 `iconUrl` → 退回默认图标**。
     *
     * ⚠️ 这一条与剧本封面的 `coverUrl` 是**相反**的口径（那边 `null = 不改`，接口契约 §63.4），必须单独钉住：
     * 凭"同是图片地址字段"去类比的实现会把改技能的图标静默保留成旧值，而用户期望的是
     * 「我就是没填图标」＝默认图标。技能定义这 6 个端点从此前就是整体替换，
     * 本批只是把一个新字段纳进同一条纪律。
     */
    @Test
    void updateWithoutIconUrlFallsBackToDefault() {
        String admin = adminToken();
        String customUrl = "/api/assets/uploads/ffffffffffffffffffffffffffffffff";

        Map<String, Object> body = skillBody("待改图标技能-" + suffix);
        body.put("iconUrl", customUrl);
        String skillId = createSkill(admin, body).get("skillId").toString();

        // 整体替换：不传 iconUrl → 回到默认
        ResponseEntity<Map> updated = put("/api/skills/" + skillId,
                skillBody("改名后图标技能-" + suffix), admin);
        assertThat(updated.getStatusCode()).as("改技能应当成功：%s", updated.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> view = data(updated);
        assertThat(view.get("iconUrl")).as("PUT 不传 iconUrl = 回到默认图标（不是保持原值）")
                .isEqualTo(DEFAULT_SKILL_ICON);
        assertThat(view.get("iconIsDefault")).isEqualTo(true);
        assertNoCustomIconInDb(skillId, "库里也要清掉自定义图标（只改视图不算数）");

        // 显式传 null 同义（省略键与显式 null 在整体替换里是一回事）
        Map<String, Object> withCustom = skillBody("再改图标技能-" + suffix);
        withCustom.put("iconUrl", customUrl);
        assertThat(data(put("/api/skills/" + skillId, withCustom, admin)).get("iconUrl"))
                .as("再传一次自定义图标应当生效").isEqualTo(customUrl);

        Map<String, Object> explicitNull = new LinkedHashMap<>(skillBody("又一次改名-" + suffix));
        explicitNull.put("iconUrl", null);
        ResponseEntity<Map> cleared = put("/api/skills/" + skillId, explicitNull, admin);
        assertThat(cleared.getStatusCode()).as("PUT 传 iconUrl = null 应当成功：%s", cleared.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(cleared).get("iconUrl")).as("显式 null 也回到默认图标").isEqualTo(DEFAULT_SKILL_ICON);
        assertThat(data(cleared).get("iconIsDefault")).isEqualTo(true);
    }

    // ==================== 四、图片真的能取到（白名单 + 资源都在）====================

    /**
     * 接口契约 §63.3 / §66.4：`GET /api/assets/defaults/skill-icon.png` **匿名**可读、`image/png`、body 是真图。
     *
     * 这条是整批的**兜底判据**，理由是失败形态特别隐蔽：`iconUrl` 拼对了、库对了、接口响应全对，
     * 但只要 `DefaultAssets.DEFAULT_FILE_NAMES` 漏了 `skill-icon.png`（或打包漏了资源文件），
     * 这个 URL 就是 `404`——而技能页面上表现出来只是"一行碎图"，没有任何日志。
     *
     * 断言用 `> 1000` 字节而不是固定值：这条盯的是「真的把 PNG 二进制读出来」，
     * 不是素材本身的大小。换一张图标不该让判据红。
     */
    @Test
    void defaultSkillIconIsReadableAnonymouslyAsPng() {
        ResponseEntity<byte[]> resp = getBinary(DEFAULT_SKILL_ICON, null);

        assertThat(resp.getStatusCode())
                .as("默认技能图标必须匿名可读（<img> 带不上 Authorization 头；404 = 白名单漏加或资源没打包）")
                .isEqualTo(HttpStatus.OK);
        assertThat(resp.getHeaders().getContentType()).as("必须是 PNG，不能被当成 JSON 或八位流")
                .isEqualTo(MediaType.IMAGE_PNG);
        assertThat(resp.getBody()).as("body 必须是二进制字节").isNotNull();
        assertThat(resp.getBody().length).as("返回了一张真正的图，不是占位空 body").isGreaterThan(1000);

        // 缓存头与其它默认图同口径：技能列表几十行都是同一张图，没有缓存就是几十次磁盘读
        String cacheControl = resp.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL);
        assertThat(cacheControl).as("默认图必须带 Cache-Control（接口契约 §63.3 冻结值）").isNotNull();
    }

    // ==================== 辅助 ====================

    private String adminToken() {
        return createUserAndLogin("it_b67_admin_" + suffix, Roles.ADMIN);
    }

    /** 建技能的最小合法请求体：类型 ACTIVE（上限 5）、等级 1、不消耗点数、不传图标。 */
    private Map<String, Object> skillBody(String skillName) {
        Map<String, Object> body = new HashMap<>();
        body.put("skillName", skillName);
        body.put("skillType", "ACTIVE");
        body.put("skillLevel", 1);
        body.put("costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 1)));
        return body;
    }

    /**
     * 库里这一行**没有自定义图标**。
     *
     * 允许 `null` 与空串两种形态：本批刻意**不**把空白归一成 null（`T_SKILL.icon_url`
     * 存的就是"用户填了什么"，见 `SkillService` 第 12 条注释），所以"没填"在库里可能是两种值。
     * 反过来，只要库里出现了**任何非空白值**就说明默认图被落库了——那才是这条要抓的东西。
     */
    private void assertNoCustomIconInDb(String skillId, String why) {
        String stored = jdbc.queryForObject(
                "select icon_url from public.t_skill where skill_id = ?", String.class, skillId);
        assertThat(stored == null || stored.isBlank())
                .as("%s；实际库内值 = %s", why, stored)
                .isTrue();
    }

    private Map<String, Object> createSkill(String admin, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/skills", body, admin);
        assertThat(resp.getStatusCode()).as("建技能应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    /** 按主键取列表里那一行；取不到直接失败（列表里还有别的用例造的数据）。 */
    private Map<String, Object> rowById(List<Map<String, Object>> rows, String id) {
        return rows.stream()
                .filter(row -> id.equals(String.valueOf(row.get("skillId"))))
                .findFirst()
                .orElseThrow(() -> new AssertionError("列表里没有这一行：skillId=" + id));
    }

    /**
     * 匿名读一个**二进制**端点。
     *
     * 不能复用基座的 `get`：它固定 `Accept: application/json`，拿图片会先撞
     * `HttpMediaTypeNotAcceptableException` → `406`，测到的根本不是图片这条路
     * （照 `AssetAndCoverFlowTest#getBinary` 的同一口径）。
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
