package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 天赋定义接口的端到端测试（契约 §36.3 / §36.4，批次 29）。
 *
 * 判据主线：
 * - **A1** 管理员建 / 改 / 启停天赋：200；视图字段（§68.2 起 **14 项**）；`effects` 写
 *   `T_ATTR_VALUE`（`owner_type = TALENT`）且 PUT 整体替换；
 * - **A2** 列表默认只出启用、店家 / 管理员可查停用（玩家仍 `40300`）；
 * - **A3** 写入口是 `SHOP_OR_ADMIN` + 归属：玩家 `40300`，店家只能写自己创建的（别人的 → `40302`）；
 *   归属与字段校验的判序、以及 `creator_id = null` 历史行只归管理员，见
 *   {@link AbilityOwnershipFlowTest}（那里是与技能合并后的完整矩阵）；
 * - **A4** 未知 talentId：按 id 定位的 4 个端点都是 `40422`；
 * - **A5** 字段校验（名称 / 文本上限 / 类型 / 等级 / effects 全部 `40000`）；
 * - **A6** **等级上限取类型字典项的 `num_value`**（应用层校验第 51 条；`num_value` null = 不限）；
 * - **A7** 多条效果与负数值都能写能读，PUT 不传 `effects` = 清空；
 * - **A8** 读要登录（匿名 `401`），停用天赋详情仍可读。
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）：只断言"我造的在 / 不在"，
 * 不断言"列表里只有我造的"。`num_value` 为空 = 不限这条**只能构造**：种子 TALENT_TYPE
 * 两个类型都有上限，所以用例直接落一条临时字典项（不碰种子、suffix 唯一）来验。
 */
class TalentFlowTest extends AbstractApiTest {

    // ==================== A1：建 / 改 / 启停 + effects ====================

    @Test
    void adminCreatesUpdatesAndTogglesTalent() {
        String admin = adminToken();
        Map<String, Object> body = talentBody("测试天赋-" + suffix);
        body.put("talentDesc", "天赋说明");
        body.put("talentLevel", 2);
        body.put("effectDesc", "力量 +1");
        body.put("effects", List.of(Map.of("attrCode", "STRENGTH", "numValue", 1)));

        Map<String, Object> created = createTalent(admin, body);
        String talentId = created.get("talentId").toString();
        assertThat(talentId).as("talentId 由服务端生成").isNotBlank();
        assertThat(created.get("talentName")).isEqualTo("测试天赋-" + suffix);
        assertThat(created.get("talentDesc")).isEqualTo("天赋说明");
        assertThat(created.get("talentType")).isEqualTo("GENERAL");
        assertThat(created.get("talentLevel")).isEqualTo(2);
        assertThat(created.get("effectDesc")).isEqualTo("力量 +1");
        assertThat(created.get("status")).as("新建恒启用").isEqualTo("ENABLED");
        assertThat(created.get("createdAt")).isNotNull();
        assertThat(created.get("updatedAt")).isNotNull();
        // 视图字段形状是契约的一部分（§36.3 的 TalentView 10 项 + `firstStrike` + 图标两项
        // + §68.2 的 `creatorId`，共 14 项，多一个少一个都算漂移）
        assertThat(created.keySet()).containsExactlyInAnyOrder(
                "talentId", "creatorId", "talentName", "talentDesc", "talentType", "talentLevel",
                "effectDesc", "effects", "iconUrl", "iconIsDefault", "status", "createdAt",
                "updatedAt", "firstStrike");
        assertThat(created.get("creatorId")).as("管理员建天赋时创建者归属 = 管理员自身")
                .isEqualTo(userIdOf(admin));
        assertThat(effectsOf(created)).containsExactly(Map.of("attrCode", "STRENGTH", "numValue", 1));

        // 详情：登录即可读，带 effects（读侧不是另一套形状）
        Map<String, Object> detail = data(get("/api/talents/" + talentId, admin));
        assertThat(detail.get("talentName")).isEqualTo("测试天赋-" + suffix);
        assertThat(effectsOf(detail)).containsExactly(Map.of("attrCode", "STRENGTH", "numValue", 1));

        // PUT **整体替换**：类型 / 等级改掉、描述与效果说明不传 = 清空、effects 换成 AGILITY -2
        Map<String, Object> update = new HashMap<>();
        update.put("talentName", "改名天赋-" + suffix);
        update.put("talentType", "COMBAT");   // 战斗天赋最多 3 级
        update.put("talentLevel", 3);
        update.put("effects", List.of(Map.of("attrCode", "AGILITY", "numValue", -2)));
        ResponseEntity<Map> updatedResp = put("/api/talents/" + talentId, update, admin);
        assertThat(updatedResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> updated = data(updatedResp);
        assertThat(updated.get("talentName")).isEqualTo("改名天赋-" + suffix);
        assertThat(updated.get("talentType")).isEqualTo("COMBAT");
        assertThat(updated.get("talentLevel")).isEqualTo(3);
        assertThat(updated.get("talentDesc")).as("PUT 不传描述 = 清空").isNull();
        assertThat(updated.get("effectDesc")).as("PUT 不传效果说明 = 清空").isNull();
        assertThat(updated.get("status")).as("PUT 不碰状态").isEqualTo("ENABLED");
        assertThat(effectsOf(updated)).containsExactly(Map.of("attrCode", "AGILITY", "numValue", -2));

        // 落库：定义列与效果行都真的改了（不是只改响应）
        Map<String, Object> row = jdbc.queryForMap(
                "select talent_name, talent_type, talent_level from public.t_talent where talent_id = ?",
                talentId);
        assertThat(row.get("TALENT_NAME")).isEqualTo("改名天赋-" + suffix);
        assertThat(row.get("TALENT_TYPE")).isEqualTo("COMBAT");
        assertThat(row.get("TALENT_LEVEL")).isEqualTo(3);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_attr_value where owner_type = 'TALENT' and owner_id = ?",
                Integer.class, talentId)).as("整体替换后旧效果不能残留").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select attr_code from public.t_attr_value where owner_type = 'TALENT' and owner_id = ?",
                String.class, talentId)).isEqualTo("AGILITY");

        // 启停 + 幂等：重复停用 / 重复启用都不报错；停用后详情仍可读
        assertThat(data(post("/api/talents/" + talentId + "/disable", null, admin)).get("status"))
                .isEqualTo("DISABLED");
        assertThat(post("/api/talents/" + talentId + "/disable", null, admin).getStatusCode())
                .as("重复停用幂等").isEqualTo(HttpStatus.OK);
        assertThat(get("/api/talents/" + talentId, admin).getStatusCode())
                .as("停用后详情仍可读（任意状态）").isEqualTo(HttpStatus.OK);
        assertThat(data(post("/api/talents/" + talentId + "/enable", null, admin)).get("status"))
                .isEqualTo("ENABLED");
        assertThat(post("/api/talents/" + talentId + "/enable", null, admin).getStatusCode())
                .as("重复启用幂等").isEqualTo(HttpStatus.OK);
    }

    // ==================== A2：列表的启用过滤 ====================

    @Test
    void listShowsOnlyEnabledAndAdminCanAskForDisabled() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_tal_list_" + suffix);

        String enabledId = createTalent(admin, talentBody("启用天赋-" + suffix)).get("talentId").toString();
        String disabledId = createTalent(admin, talentBody("停用天赋-" + suffix))
                .get("talentId").toString();
        post("/api/talents/" + disabledId + "/disable", null, admin);

        // 默认列表：只有启用的那个；停用的对谁都不出现
        assertThat(talentIds(get("/api/talents", shop))).contains(enabledId).doesNotContain(disabledId);
        assertThat(talentIds(get("/api/talents", admin))).contains(enabledId).doesNotContain(disabledId);

        // 店家显式查停用项（§68.3 由「仅管理员」放宽到 SHOP_OR_ADMIN）；
        // 玩家查停用项仍 → 40300
        assertThat(talentIds(get("/api/talents?status=DISABLED", admin)))
                .contains(disabledId).doesNotContain(enabledId);
        assertThat(talentIds(get("/api/talents?status=DISABLED", shop)))
                .as("店家也能查停用项（§68.3 放宽）").contains(disabledId);
        String player = createUserAndLogin("it_tal_list_ply_" + suffix, Roles.PLAYER);
        assertError(get("/api/talents?status=DISABLED", player),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);

        // 显式 status=ENABLED 对非管理员是合法的（不是"带 status 就拒"）
        assertThat(talentIds(get("/api/talents?status=ENABLED", shop)))
                .contains(enabledId).doesNotContain(disabledId);

        // status 只接受两个字典码值（§36.4：过滤值非法 → 40000）
        assertParamInvalid(get("/api/talents?status=DELETED", admin));

        // 启停即时生效：启用后立刻出现在默认列表
        post("/api/talents/" + disabledId + "/enable", null, admin);
        assertThat(talentIds(get("/api/talents", shop))).contains(disabledId);
    }

    // ==================== A3：谁能写 ====================

    /**
     * 写入口是 `SHOP_OR_ADMIN` + **归属**（接口契约 §68.3 / 业务规则契约 §26 R1）：
     *
     * - **玩家**在 4 个写端点上都是 `40300`（角色闸在控制器），且 403 之后没有副作用；
     * - **店家**能建自己的；改别人创建的定义（这里是管理员建的那个）→ `40302`。
     */
    @Test
    void playerCannotWriteAndShopOnlyWritesOwnTalents() {
        String admin = adminToken();
        String talentId = createTalent(admin, talentBody("归属目标天赋-" + suffix))
                .get("talentId").toString();
        String shop = createShopAndLogin("it_tal_shop_" + suffix);
        String player = createUserAndLogin("it_tal_ply_" + suffix, Roles.PLAYER);

        // 玩家：角色闸挡在控制器 → 40300
        assertForbidden(post("/api/talents", talentBody("玩家想建-" + suffix), player));
        assertForbidden(put("/api/talents/" + talentId,
                talentBody("玩家想改-" + suffix), player));
        assertForbidden(post("/api/talents/" + talentId + "/enable", null, player));
        assertForbidden(post("/api/talents/" + talentId + "/disable", null, player));

        // 店家：能建，但改不了管理员创建的 → 40302
        assertThat(post("/api/talents", talentBody("店家自建-" + suffix), shop).getStatusCode())
                .as("店家能建自己的天赋").isEqualTo(HttpStatus.OK);
        assertError(put("/api/talents/" + talentId,
                        talentBody("店家想改管理员的-" + suffix), shop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post("/api/talents/" + talentId + "/enable", null, shop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post("/api/talents/" + talentId + "/disable", null, shop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);

        // 403 / 40302 之后没有副作用：名字没被改、状态没被停
        assertThat(jdbc.queryForObject(
                "select talent_name from public.t_talent where talent_id = ?", String.class, talentId))
                .isEqualTo("归属目标天赋-" + suffix);
        assertThat(data(get("/api/talents/" + talentId, admin)).get("status")).isEqualTo("ENABLED");
    }

    // ==================== A4：未知 ID ====================

    /** 未知 talentId：4 个按 id 定位的端点都是 `404` + `40422`（契约 §36.4）。 */
    @Test
    void unknownTalentIdUsesTalentSpecificNotFoundCode() {
        String admin = adminToken();
        String missing = "it_missing_talent_" + suffix;

        assertError(get("/api/talents/" + missing, admin),
                HttpStatus.NOT_FOUND, ErrorCode.TALENT_NOT_FOUND);
        assertError(put("/api/talents/" + missing, talentBody("不存在-" + suffix), admin),
                HttpStatus.NOT_FOUND, ErrorCode.TALENT_NOT_FOUND);
        assertError(post("/api/talents/" + missing + "/enable", null, admin),
                HttpStatus.NOT_FOUND, ErrorCode.TALENT_NOT_FOUND);
        assertError(post("/api/talents/" + missing + "/disable", null, admin),
                HttpStatus.NOT_FOUND, ErrorCode.TALENT_NOT_FOUND);
    }

    // ==================== A5：字段校验 ====================

    /**
     * 名称 / 文本上限 / 类型 / 等级 / effects 的规则（契约 §36.4）：全部 `40000`。
     * 每条请求**只错一个字段**，失败原因唯一——能区分"少判了某一条"与"判得过严"。
     */
    @Test
    void fieldsAreValidated() {
        String admin = adminToken();
        String talentId = createTalent(admin, talentBody("校验目标天赋-" + suffix))
                .get("talentId").toString();

        // 名称缺失 / 空白 / 超长
        Map<String, Object> noName = talentBody("占位");
        noName.remove("talentName");
        assertParamInvalid(post("/api/talents", noName, admin));
        assertParamInvalid(post("/api/talents", bodyWith(talentBody("占位"), "talentName", "   "), admin));
        assertParamInvalid(post("/api/talents", bodyWith(talentBody("占位"), "talentName", "长".repeat(201)), admin));

        // 描述 / 效果说明超长
        assertParamInvalid(post("/api/talents",
                bodyWith(talentBody("长描述-" + suffix), "talentDesc", "字".repeat(2001)), admin));
        assertParamInvalid(post("/api/talents",
                bodyWith(talentBody("长效果说明-" + suffix), "effectDesc", "字".repeat(2001)), admin));

        // 类型缺失 / 不是 TALENT_TYPE 的启用码值
        Map<String, Object> noType = talentBody("占位");
        noType.remove("talentType");
        assertParamInvalid(post("/api/talents", noType, admin));
        assertParamInvalid(post("/api/talents",
                bodyWith(talentBody("错类型-" + suffix), "talentType", "NO_SUCH_TYPE"), admin));
        // 用别的字典的码值混进来也必须拒（CHAR_ATTR 的 STRENGTH 不是天赋类型）
        assertParamInvalid(post("/api/talents",
                bodyWith(talentBody("混字典-" + suffix), "talentType", "STRENGTH"), admin));

        // 等级缺失 / < 1
        Map<String, Object> noLevel = talentBody("占位");
        noLevel.remove("talentLevel");
        assertParamInvalid(post("/api/talents", noLevel, admin));
        assertParamInvalid(post("/api/talents",
                bodyWith(talentBody("零级-" + suffix), "talentLevel", 0), admin));
        assertParamInvalid(post("/api/talents",
                bodyWith(talentBody("负级-" + suffix), "talentLevel", -1), admin));

        // effects：非法属性码 / 缺属性码 / 缺数值 / 重复属性码 / null 项
        assertParamInvalid(post("/api/talents", bodyWith(talentBody("错属性-" + suffix),
                "effects", List.of(Map.of("attrCode", "LUCK", "numValue", 1))), admin));
        assertParamInvalid(post("/api/talents", bodyWith(talentBody("缺属性-" + suffix),
                "effects", List.of(Map.of("numValue", 1))), admin));
        assertParamInvalid(post("/api/talents", bodyWith(talentBody("缺数值-" + suffix),
                "effects", List.of(Map.of("attrCode", "STRENGTH"))), admin));
        assertParamInvalid(post("/api/talents", bodyWith(talentBody("重复属性-" + suffix),
                "effects", List.of(
                        Map.of("attrCode", "STRENGTH", "numValue", 1),
                        Map.of("attrCode", "STRENGTH", "numValue", 2))), admin));
        List<Object> nullEffect = new ArrayList<>();
        nullEffect.add(null);
        assertParamInvalid(post("/api/talents", bodyWith(talentBody("空效果-" + suffix),
                "effects", nullEffect), admin));

        // PUT 同一套规则：名称必填（整体替换，不是"不传就不改"）
        assertParamInvalid(put("/api/talents/" + talentId, Map.of(), admin));
        assertParamInvalid(put("/api/talents/" + talentId,
                bodyWith(talentBody("占位"), "talentName", "  "), admin));

        // 边界值必须合法（200 / 2000 / 2000 字），否则就是"判得过严"
        Map<String, Object> boundary = new HashMap<>();
        boundary.put("talentName", "边".repeat(200));
        boundary.put("talentType", "GENERAL");
        boundary.put("talentLevel", 5);
        boundary.put("talentDesc", "字".repeat(2000));
        boundary.put("effectDesc", "字".repeat(2000));
        assertThat(post("/api/talents", boundary, admin).getStatusCode())
                .as("名称 200 / 文本 2000 是边界内合法值").isEqualTo(HttpStatus.OK);
    }

    // ==================== A6：等级上限取字典 num_value ====================

    /**
     * **等级上限取类型字典项的 `num_value`**（应用层校验第 51 条，契约 §36.2 / §36.4）。
     *
     * - 种子：`GENERAL` = 5、`COMBAT` = 3；上限本身与 +1 两侧都验，能区分
     *   "上限写死 / 漏判"（+1 会 200）与"判得过严"（上限当天花板）。
     * - **`num_value` 为空 = 不限**：只能构造——直接落一条临时字典项（不碰种子），
     *   用 9999 级建天赋必须 200；这能区分"把 null 当 0 读"（9999 会被拒）。
     * - 类型码必须是**启用**码值：落一条停用的临时字典项，用它建天赋必须 40000——
     *   能区分"只查表里存在、不看状态"。
     */
    @Test
    void levelLimitComesFromTalentTypeNumValue() {
        String admin = adminToken();

        // GENERAL 上限 5：5 合法、6 越界
        assertThat(post("/api/talents",
                bodyWith(talentBody("通用五级-" + suffix), "talentLevel", 5), admin)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertParamInvalid(post("/api/talents",
                bodyWith(talentBody("通用六级-" + suffix), "talentLevel", 6), admin));

        // COMBAT 上限 3：3 合法、4 越界
        Map<String, Object> combat = talentBody("战斗三级-" + suffix);
        combat.put("talentType", "COMBAT");
        combat.put("talentLevel", 3);
        assertThat(post("/api/talents", combat, admin).getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> combatTooHigh = talentBody("战斗四级-" + suffix);
        combatTooHigh.put("talentType", "COMBAT");
        combatTooHigh.put("talentLevel", 4);
        assertParamInvalid(post("/api/talents", combatTooHigh, admin));

        // num_value 为空 = 不限（构造临时字典项；suffix 隔离，不动种子）
        String unlimitedCode = seedTempTalentType("FREE", 1, null);
        Map<String, Object> unlimited = talentBody("不限等级-" + suffix);
        unlimited.put("talentType", unlimitedCode);
        unlimited.put("talentLevel", 9999);
        assertThat(post("/api/talents", unlimited, admin).getStatusCode())
                .as("num_value 为空 = 不限，9999 级也应合法").isEqualTo(HttpStatus.OK);

        // 类型码必须是启用码值：停用的临时类型项必须 40000
        String disabledCode = seedTempTalentType("OFFTYPE", 0, new BigDecimal("5"));
        Map<String, Object> disabledType = talentBody("停用类型-" + suffix);
        disabledType.put("talentType", disabledCode);
        disabledType.put("talentLevel", 1);
        assertParamInvalid(post("/api/talents", disabledType, admin));
    }

    // ==================== A7：多条效果 + 负数 + 清空 ====================

    /**
     * 多条效果、负数值、清空：能区分"只写第一条"（回读少一项）、"负数被当非法"
     * （会 40000）、"PUT 不传 effects 时保留旧效果"（DB 会残留两行）。
     */
    @Test
    void effectsSupportMultipleAttrsAndNegativeValues() {
        String admin = adminToken();
        Map<String, Object> body = talentBody("多效果天赋-" + suffix);
        body.put("effects", List.of(
                Map.of("attrCode", "STRENGTH", "numValue", 2),
                Map.of("attrCode", "CHARM", "numValue", -3)));
        String talentId = createTalent(admin, body).get("talentId").toString();

        // 回读按 attr_code 升序（CHARM < STRENGTH），且负数原样返回
        Map<String, Object> detail = data(get("/api/talents/" + talentId, admin));
        assertThat(effectsOf(detail)).containsExactly(
                Map.of("attrCode", "CHARM", "numValue", -3),
                Map.of("attrCode", "STRENGTH", "numValue", 2));
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_attr_value where owner_type = 'TALENT' and owner_id = ?",
                Integer.class, talentId)).isEqualTo(2);

        // PUT 不传 effects = 清空（整体替换语义），行必须真的删掉
        ResponseEntity<Map> cleared = put("/api/talents/" + talentId,
                talentBody("多效果天赋-" + suffix), admin);
        assertThat(cleared.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(effectsOf(data(cleared))).isEmpty();
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_attr_value where owner_type = 'TALENT' and owner_id = ?",
                Integer.class, talentId)).isZero();
    }

    // ==================== A8：谁能读 ====================

    /** 读要登录（匿名 → `401` / `40100`）；登录玩家与管理员都能读列表与详情。 */
    @Test
    void anonymousCannotReadButAnyLoggedInUserCan() {
        String admin = adminToken();
        String talentId = createTalent(admin, talentBody("可读天赋-" + suffix))
                .get("talentId").toString();

        ResponseEntity<Map> anonymous = get("/api/talents", null);
        assertThat(anonymous.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(anonymous.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
        assertThat(get("/api/talents/" + talentId, null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        String player = createUserAndLogin("it_tal_read_" + suffix, Roles.PLAYER);
        assertThat(get("/api/talents", player).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get("/api/talents/" + talentId, player).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    // ==================== 辅助 ====================

    private String adminToken() {
        return createUserAndLogin("it_tal_admin_" + suffix, Roles.ADMIN);
    }

    /** 令牌对应用户的 `userId`（归属断言的比对基准，§68.2 的 `creatorId`）。 */
    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    /** 建天赋的最小合法请求体：类型 GENERAL（上限 5）、等级 1。 */
    private Map<String, Object> talentBody(String talentName) {
        Map<String, Object> body = new HashMap<>();
        body.put("talentName", talentName);
        body.put("talentType", "GENERAL");
        body.put("talentLevel", 1);
        return body;
    }

    /** 复制一份 body 并覆盖一个字段（每条校验只错一个字段，失败原因才唯一）。 */
    private Map<String, Object> bodyWith(Map<String, Object> body, String field, Object value) {
        Map<String, Object> copy = new HashMap<>(body);
        copy.put(field, value);
        return copy;
    }

    /** 管理员建天赋并返回响应 data（断言 200——建失败时后面的断言会指错方向）。 */
    private Map<String, Object> createTalent(String admin, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/talents", body, admin);
        assertThat(resp.getStatusCode()).as("建天赋应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private List<String> talentIds(ResponseEntity<Map> resp) {
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return dataList(resp).stream().map(row -> row.get("talentId").toString()).toList();
    }

    /** 从视图里取 `effects` 数组（契约形状 `[{attrCode, numValue}]`）。 */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> effectsOf(Map<String, Object> view) {
        Object effects = view.get("effects");
        assertThat(effects).as("视图应带 effects 数组").isInstanceOf(List.class);
        return (List<Map<String, Object>>) effects;
    }

    /**
     * 直接落一条**临时** TALENT_TYPE 字典项（suffix 隔离，不动种子），返回码值。
     *
     * 用途：`num_value` 为空 = 不限的构造，以及"类型码必须启用"的反向用例——
     * 种子两个类型都有上限且全是启用，这两条判据不构造就验不了。
     */
    private String seedTempTalentType(String prefix, int status, BigDecimal numValue) {
        String code = prefix + "_" + suffix.toUpperCase(Locale.ROOT);
        jdbc.update("insert into public.t_dict_item "
                        + "(dict_id, dict_type, item_code, item_label, sort_no, status, num_value,"
                        + " created_at, updated_at) "
                        + "values (?, 'TALENT_TYPE', ?, ?, 90, ?, ?, current_timestamp, current_timestamp)",
                "itd_" + suffix + "_" + code, code, "临时天赋类型-" + code, status, numValue);
        return code;
    }

    private void assertParamInvalid(ResponseEntity<Map> resp) {
        assertError(resp, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
    }

    private void assertForbidden(ResponseEntity<Map> resp) {
        assertError(resp, HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).isEqualTo(status);
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody())
                .isEqualTo(code.code());
    }
}
