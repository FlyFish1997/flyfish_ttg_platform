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
 * 技能定义接口的端到端测试（契约 §36.3 / §36.4）。
 *
 * 与 {@link TalentFlowTest} 是并行的一对（6 个端点同形），本类额外盯住**技能特有的两个消耗字段**
 * 与 `40423`：
 * - **B1** 管理员建 / 改 / 启停技能：视图字段（§68.2 起 **19 项**，§75.3 起 **20 项**）；`effects` 写 `T_ATTR_VALUE`
 *   （`owner_type = SKILL`）且 PUT 整体替换；
 * - **B2** 列表默认只出启用、店家 / 管理员可查停用（玩家仍 `40300`）；
 * - **B3** 写入口是 `SHOP_OR_ADMIN` + 归属：玩家 `40300`，店家只能写自己创建的（别人的 → `40302`）；
 *   归属与字段校验的判序、以及 `creator_id = null` 历史行只归管理员，见
 *   {@link AbilityOwnershipFlowTest}`（那里是与天赋合并后的完整矩阵）；
 * - **B4** 未知 skillId：4 个按 id 定位的端点都是 `40423`；
 * - **B5** 字段校验（名称 / 文本上限 / 类型 / 等级 / effects 全部 `40000`）；
 * - **B6** 等级上限取类型字典项的 `num_value`（校验第 51 条；null = 不限，需构造）；
 * - **B7** **消耗明细校验**（契约 §39.6：多条消耗、每条 1~999、ITEM 行 itemId / itemType 二选一）
 *   且 1~999）；
 * - **B8** 多条效果 / 负数 / 清空；
 * - **B9** 读要登录，匿名 `401`。
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离，只断言"我造的在 / 不在"。
 */
class SkillFlowTest extends AbstractApiTest {

    // ==================== B1：建 / 改 / 启停 + 消耗 + effects ====================

    @Test
    void adminCreatesUpdatesAndTogglesSkill() {
        String admin = adminToken();
        Map<String, Object> body = skillBody("测试技能-" + suffix);
        body.put("skillDesc", "技能说明");
        body.put("skillLevel", 2);
        body.put("effectDesc", "精神 +2");
        body.put("costDesc", "消耗 2 点职业点");
        body.put("costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 2)));
        body.put("effects", List.of(Map.of("attrCode", "SPIRIT", "numValue", 2)));

        Map<String, Object> created = createSkill(admin, body);
        String skillId = created.get("skillId").toString();
        assertThat(skillId).as("skillId 由服务端生成").isNotBlank();
        assertThat(created.get("skillName")).isEqualTo("测试技能-" + suffix);
        assertThat(created.get("skillDesc")).isEqualTo("技能说明");
        assertThat(created.get("skillType")).isEqualTo("ACTIVE");
        assertThat(created.get("damageValue")).as("§107：缺省 0").isEqualTo(0);
        assertThat(created.get("effectDesc")).isEqualTo("精神 +2");
        assertThat(created.get("costDesc")).isEqualTo("消耗 2 点职业点");
        List<Map<String, Object>> createdCosts = (List<Map<String, Object>>) created.get("costs");
        assertThat(createdCosts).hasSize(1);
        assertThat(createdCosts.get(0).get("costType")).isEqualTo("PROFESSION");
        assertThat(createdCosts.get(0).get("costAmount")).isEqualTo(2);
        assertThat(createdCosts.get(0).get("sortNo")).isEqualTo(0);
        assertThat(created.get("status")).as("新建恒启用").isEqualTo("ENABLED");
        // 视图字段形状是契约的一部分（§36.3 的 SkillView 13 项 + 的 buffDurationRounds；
        // §68.2 再加 creatorId，共 19 项；§75.3 加 reviveEffect，共 20 项；
        // §76.2 加 effectRange，共 21 项；批次 81（契约 §78.2）末尾加 buffs，共 22 项；
        // §109 末尾加 rangeType，共 23 项 ——多一个少一个都算漂移）
        assertThat(created.keySet()).containsExactlyInAnyOrder(
                "skillId", "creatorId", "skillName", "skillDesc", "skillType", "damageValue",
                "effectDesc", "costDesc", "costs", "buffDurationRounds",
                // （批次 135，契约 §128.2）：冷却时长，按列顺序在 buffDurationRounds 之后
                "cooldownRounds",
                "effects", "status", "createdAt", "updatedAt", "firstStrike", "reviveEffect", "useRange",
                // （契约 §76.2）：作用距离在 useRange 之后、图标两项之前
                "effectRange",
                // （契约 §2 第 2 条）：生效图标地址 + 是否默认，两项都在 useRange 与 status 之间
                "iconUrl", "iconIsDefault",
                // （批次 81，契约 §78.2）：增减益行（无行 = 空数组，不返回 null）
                "buffs",
                // （契约 §109）：范围类型在末尾；缺省请求（effectRange 不传 = 0）按推断为单体
                "rangeType");
        assertThat(created.get("rangeType")).as("§109：effectRange 缺省 0 → 推断为单体").isEqualTo("SINGLE");
        assertThat(created.get("creatorId")).as("管理员建技能时创建者归属 = 管理员自身")
                .isEqualTo(userIdOf(admin));
        assertThat(effectsOf(created)).containsExactly(Map.of("attrCode", "SPIRIT", "numValue", 2));

        // PUT 整体替换：消耗换心灵点、可空文本不传 = 清空（技能没有等级，类型仍 ACTIVE）
        Map<String, Object> update = new HashMap<>();
        update.put("skillName", "改名技能-" + suffix);
        update.put("skillType", "ACTIVE");
        update.put("costs", List.of(Map.of("costType", "MIND", "costAmount", 4)));
        update.put("effects", List.of(Map.of("attrCode", "CONSTITUTION", "numValue", -1)));
        ResponseEntity<Map> updatedResp = put("/api/skills/" + skillId, update, admin);
        assertThat(updatedResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> updated = data(updatedResp);
        assertThat(updated.get("skillName")).isEqualTo("改名技能-" + suffix);
        assertThat(updated.get("skillType")).isEqualTo("ACTIVE");
        assertThat(updated.get("skillDesc")).as("PUT 不传描述 = 清空").isNull();
        assertThat(updated.get("effectDesc")).as("PUT 不传效果说明 = 清空").isNull();
        assertThat(updated.get("costDesc")).as("PUT 不传消耗说明 = 清空").isNull();
        List<Map<String, Object>> updatedCosts = (List<Map<String, Object>>) updated.get("costs");
        assertThat(updatedCosts).hasSize(1);
        assertThat(updatedCosts.get(0).get("costType")).isEqualTo("MIND");
        assertThat(updatedCosts.get(0).get("costAmount")).isEqualTo(4);
        assertThat(updated.get("status")).as("PUT 不碰状态").isEqualTo("ENABLED");
        assertThat(effectsOf(updated))
                .containsExactly(Map.of("attrCode", "CONSTITUTION", "numValue", -1));

        // 落库：定义列与效果行都真的改了
        Map<String, Object> row = jdbc.queryForMap(
                "select skill_name, skill_type, damage_value "
                        + "from public.t_skill where skill_id = ?", skillId);
        assertThat(row.get("SKILL_NAME")).isEqualTo("改名技能-" + suffix);
        assertThat(row.get("SKILL_TYPE")).isEqualTo("ACTIVE");
        assertThat(row.get("DAMAGE_VALUE")).as("PUT 不传伤害 = 回到 0").isEqualTo(0);
        // 消耗是整体替换的子表：旧行删掉、新行按提交顺序重建
        assertThat(jdbc.queryForList(
                "select cost_type from public.t_skill_cost where skill_id = ? order by sort_no",
                String.class, skillId)).containsExactly("MIND");
        assertThat(jdbc.queryForObject(
                "select cost_amount from public.t_skill_cost where skill_id = ?",
                Integer.class, skillId)).isEqualTo(4);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_attr_value where owner_type = 'SKILL' and owner_id = ?",
                Integer.class, skillId)).as("整体替换后旧效果不能残留").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select attr_code from public.t_attr_value where owner_type = 'SKILL' and owner_id = ?",
                String.class, skillId)).isEqualTo("CONSTITUTION");

        // 启停 + 幂等
        assertThat(data(post("/api/skills/" + skillId + "/disable", null, admin)).get("status"))
                .isEqualTo("DISABLED");
        assertThat(post("/api/skills/" + skillId + "/disable", null, admin).getStatusCode())
                .as("重复停用幂等").isEqualTo(HttpStatus.OK);
        assertThat(get("/api/skills/" + skillId, admin).getStatusCode())
                .as("停用后详情仍可读").isEqualTo(HttpStatus.OK);
        assertThat(data(post("/api/skills/" + skillId + "/enable", null, admin)).get("status"))
                .isEqualTo("ENABLED");
        assertThat(post("/api/skills/" + skillId + "/enable", null, admin).getStatusCode())
                .as("重复启用幂等").isEqualTo(HttpStatus.OK);
    }

    // ==================== B2：列表的启用过滤 ====================

    @Test
    void listShowsOnlyEnabledAndAdminCanAskForDisabled() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_skl_list_" + suffix);

        String enabledId = createSkill(admin, skillBody("启用技能-" + suffix)).get("skillId").toString();
        String disabledId = createSkill(admin, skillBody("停用技能-" + suffix))
                .get("skillId").toString();
        post("/api/skills/" + disabledId + "/disable", null, admin);

        assertThat(skillIds(get("/api/skills", shop))).contains(enabledId).doesNotContain(disabledId);
        assertThat(skillIds(get("/api/skills", admin))).contains(enabledId).doesNotContain(disabledId);

        // 接口契约 §68.3：`?status=DISABLED` 由「仅管理员」放宽到 `SHOP_OR_ADMIN`
        assertThat(skillIds(get("/api/skills?status=DISABLED", admin)))
                .contains(disabledId).doesNotContain(enabledId);
        assertThat(skillIds(get("/api/skills?status=DISABLED", shop)))
                .as("店家也能查停用项（§68.3 放宽）").contains(disabledId);
        // 玩家仍 `40300`
        String player = createUserAndLogin("it_skl_list_ply_" + suffix, Roles.PLAYER);
        assertError(get("/api/skills?status=DISABLED", player),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertThat(skillIds(get("/api/skills?status=ENABLED", shop)))
                .contains(enabledId).doesNotContain(disabledId);

        assertParamInvalid(get("/api/skills?status=DELETED", admin));

        post("/api/skills/" + disabledId + "/enable", null, admin);
        assertThat(skillIds(get("/api/skills", shop))).contains(disabledId);
    }

    // ==================== B3：谁能写 ====================

    /**
     * 写入口是 `SHOP_OR_ADMIN` + **归属**（接口契约 §68.3 / 业务规则契约 §26 R1）：
     *
     * - **玩家**在 4 个写端点上都是 `40300`（角色闸在控制器），且 403 之后没有副作用；
     * - **店家**能建自己的；改别人创建的定义（这里是管理员建的那个）→ `40302`。
     */
    @Test
    void playerCannotWriteAndShopOnlyWritesOwnSkills() {
        String admin = adminToken();
        String skillId = createSkill(admin, skillBody("归属目标技能-" + suffix))
                .get("skillId").toString();
        String shop = createShopAndLogin("it_skl_shop_" + suffix);
        String player = createUserAndLogin("it_skl_ply_" + suffix, Roles.PLAYER);

        // 玩家：角色闸挡在控制器 → 40300
        assertForbidden(post("/api/skills", skillBody("玩家想建-" + suffix), player));
        assertForbidden(put("/api/skills/" + skillId,
                skillBody("玩家想改-" + suffix), player));
        assertForbidden(post("/api/skills/" + skillId + "/enable", null, player));
        assertForbidden(post("/api/skills/" + skillId + "/disable", null, player));

        // 店家：能建（§68.3 写入口下放），但改不了管理员创建的 → 40302
        assertThat(post("/api/skills", skillBody("店家自建-" + suffix), shop).getStatusCode())
                .as("店家能建自己的技能").isEqualTo(HttpStatus.OK);
        assertError(put("/api/skills/" + skillId,
                        skillBody("店家想改管理员的-" + suffix), shop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post("/api/skills/" + skillId + "/enable", null, shop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post("/api/skills/" + skillId + "/disable", null, shop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);

        assertThat(jdbc.queryForObject(
                "select skill_name from public.t_skill where skill_id = ?", String.class, skillId))
                .as("403 / 40302 之后没有副作用").isEqualTo("归属目标技能-" + suffix);
        assertThat(data(get("/api/skills/" + skillId, admin)).get("status")).isEqualTo("ENABLED");
    }

    // ==================== B4：未知 ID ====================

    /** 未知 skillId：4 个按 id 定位的端点都是 `404` + `40423`（契约 §36.4）。 */
    @Test
    void unknownSkillIdUsesSkillSpecificNotFoundCode() {
        String admin = adminToken();
        String missing = "it_missing_skill_" + suffix;

        assertError(get("/api/skills/" + missing, admin),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);
        assertError(put("/api/skills/" + missing, skillBody("不存在-" + suffix), admin),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);
        assertError(post("/api/skills/" + missing + "/enable", null, admin),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);
        assertError(post("/api/skills/" + missing + "/disable", null, admin),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);

        // 两个码互不串用：天赋 ID 打到技能接口上仍是 40423
        String talentId = createTalent(admin, talentBody("混淆天赋-" + suffix))
                .get("talentId").toString();
        assertError(get("/api/skills/" + talentId, admin),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);
    }

    // ==================== B5：字段校验 ====================

    /**
     * 名称 / 文本上限 / 类型 / 等级 / effects 的规则（契约 §36.4）：全部 `40000`。
     * 每条只错一个字段；末尾的合法边界防止"判得过严"。
     */
    @Test
    void fieldsAreValidated() {
        String admin = adminToken();
        String skillId = createSkill(admin, skillBody("校验目标技能-" + suffix))
                .get("skillId").toString();

        // 名称缺失 / 空白 / 超长
        Map<String, Object> noName = skillBody("占位");
        noName.remove("skillName");
        assertParamInvalid(post("/api/skills", noName, admin));
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("占位"), "skillName", "   "), admin));
        assertParamInvalid(post("/api/skills",
                bodyWith(skillBody("占位"), "skillName", "长".repeat(201)), admin));

        // 描述 / 效果说明 / 消耗说明超长
        assertParamInvalid(post("/api/skills",
                bodyWith(skillBody("长描述-" + suffix), "skillDesc", "字".repeat(2001)), admin));
        assertParamInvalid(post("/api/skills",
                bodyWith(skillBody("长效果-" + suffix), "effectDesc", "字".repeat(2001)), admin));
        assertParamInvalid(post("/api/skills",
                bodyWith(skillBody("长消耗-" + suffix), "costDesc", "字".repeat(501)), admin));

        // 类型缺失 / 非法 / 混用别的字典码值
        Map<String, Object> noType = skillBody("占位");
        noType.remove("skillType");
        assertParamInvalid(post("/api/skills", noType, admin));
        assertParamInvalid(post("/api/skills",
                bodyWith(skillBody("错类型-" + suffix), "skillType", "NO_SUCH_TYPE"), admin));
        assertParamInvalid(post("/api/skills",
                bodyWith(skillBody("混字典-" + suffix), "skillType", "GENERAL"), admin));

        // 技能没有等级：skillLevel 不再参与校验（传任意值都被忽略，契约 §107）

        // effects 非法（技能与天赋共用同一套规则）
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("错属性-" + suffix),
                "effects", List.of(Map.of("attrCode", "LUCK", "numValue", 1))), admin));
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("缺属性-" + suffix),
                "effects", List.of(Map.of("numValue", 1))), admin));
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("缺数值-" + suffix),
                "effects", List.of(Map.of("attrCode", "SPIRIT"))), admin));
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("重复属性-" + suffix),
                "effects", List.of(
                        Map.of("attrCode", "SPIRIT", "numValue", 1),
                        Map.of("attrCode", "SPIRIT", "numValue", 2))), admin));
        List<Object> nullEffect = new ArrayList<>();
        nullEffect.add(null);
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("空效果-" + suffix),
                "effects", nullEffect), admin));

        // PUT 同一套规则
        assertParamInvalid(put("/api/skills/" + skillId, Map.of(), admin));
        assertParamInvalid(put("/api/skills/" + skillId,
                bodyWith(skillBody("占位"), "skillName", "  "), admin));

        // 边界值必须合法：名称 200、文本 2000、消耗说明 500
        Map<String, Object> boundary = new HashMap<>();
        boundary.put("skillName", "边".repeat(200));
        boundary.put("skillType", "ACTIVE");
        boundary.put("costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 1)));
        boundary.put("skillDesc", "字".repeat(2000));
        boundary.put("effectDesc", "字".repeat(2000));
        boundary.put("costDesc", "字".repeat(500));
        assertThat(post("/api/skills", boundary, admin).getStatusCode())
                .as("名称 200 / 文本 2000 / 消耗说明 500 是边界内合法值")
                .isEqualTo(HttpStatus.OK);
    }

    // ==================== B6：技能基础伤害（契约 §107） ====================

    /**
     * 技能基础伤害（契约 §107）：**可选、缺省 0、0~999**；负数 / 1000 → `40000`。
     * 技能已无等级：`skillLevel` 不再参与任何判定。
     */
    @Test
    void damageValueIsValidated() {
        String admin = adminToken();

        Map<String, Object> created = createSkill(admin, skillBody("无伤害技能-" + suffix));
        assertThat(created.get("damageValue")).as("缺省 0").isEqualTo(0);

        for (int damage : List.of(0, 999)) {
            Map<String, Object> body = skillBody("伤害" + damage + "-" + suffix);
            body.put("damageValue", damage);
            assertThat(post("/api/skills", body, admin).getStatusCode())
                    .as("damageValue=%s 应当在 0..999 内合法", damage).isEqualTo(HttpStatus.OK);
        }
        assertParamInvalid(post("/api/skills",
                bodyWith(skillBody("负伤害-" + suffix), "damageValue", -1), admin));
        assertParamInvalid(post("/api/skills",
                bodyWith(skillBody("超伤害-" + suffix), "damageValue", 1000), admin));

        // 类型码必须是启用码值
        String disabledCode = seedTempSkillType("SKOFF", 0, new BigDecimal("5"));
        Map<String, Object> disabledType = skillBody("停用类型-" + suffix);
        disabledType.put("skillType", disabledCode);
        disabledType.put("skillLevel", 1);
        assertParamInvalid(post("/api/skills", disabledType, admin));
    }

    // ==================== B7：消耗明细校验（契约 §39.6） ====================

    /**
     * 一个技能可挂**多条**消耗（生命值 / 精神值 / 职业点 / 心灵点 / 物品）：
     * 每条 `costType` 取字典 `SKILL_COST_TYPE` 的启用码值、数量 1~999；
     * 只有 ITEM 行允许 `itemId` / `itemType` 且**二选一**；同一组合不能重复；最多 20 行。
     */
    @Test
    void costRowsAreValidated() {
        String admin = adminToken();

        // 行内 costType 缺省 → 40000
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("缺类型-" + suffix),
                "costs", List.of(Map.of("costAmount", 1))), admin));
        // 行内 costAmount 缺省 → 40000
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("缺数量-" + suffix),
                "costs", List.of(Map.of("costType", "PROFESSION"))), admin));
        // 数量 0 / 1000 → 40000
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("零数量-" + suffix),
                "costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 0))), admin));
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("越界数量-" + suffix),
                "costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 1000))), admin));
        // 类型不是 SKILL_COST_TYPE 的启用码值 → 40000
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("错消耗类型-" + suffix),
                "costs", List.of(Map.of("costType", "NO_SUCH_COST", "costAmount", 1))), admin));

        // 停用的 SKILL_COST_TYPE 码值也不能用（构造临时字典项）
        String disabledCode = seedTempCostType("CTOFF", 0);
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("停用消耗-" + suffix),
                "costs", List.of(Map.of("costType", disabledCode, "costAmount", 1))), admin));

        // ITEM 行：itemId / itemType 必须二选一
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("物品两选-" + suffix),
                "costs", List.of(Map.of("costType", "ITEM", "costAmount", 1,
                        "itemId", "itm-x", "itemType", "CONSUMABLE"))), admin));
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("物品都没选-" + suffix),
                "costs", List.of(Map.of("costType", "ITEM", "costAmount", 1))), admin));
        // 非 ITEM 行带 itemId → 40000
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("非物品带物品-" + suffix),
                "costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 1,
                        "itemId", "itm-x"))), admin));
        // ITEM 引用不存在的物品 / 物品类型码 → 40000
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("物品不存在-" + suffix),
                "costs", List.of(Map.of("costType", "ITEM", "costAmount", 1,
                        "itemId", "no-such-item"))), admin));
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("物品类型码错-" + suffix),
                "costs", List.of(Map.of("costType", "ITEM", "costAmount", 1,
                        "itemType", "NO_SUCH_ITEM_TYPE"))), admin));
        // 同一 (costType, itemId, itemType) 重复 → 40000
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("重复消耗-" + suffix),
                "costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 1),
                        Map.of("costType", "PROFESSION", "costAmount", 2))), admin));
        // （契约 §112 / 批次 119）不允许只消耗物品：ITEM 必须伴随至少一条非 ITEM 消耗
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("只物品消耗-" + suffix),
                "costs", List.of(Map.of("costType", "ITEM", "costAmount", 1,
                        "itemType", "CONSUMABLE"))), admin));
        // 合法：物品 + 精神值（两条都落库）
        Map<String, Object> itemAndSpirit = bodyWith(skillBody("物品加精神-" + suffix),
                "costs", List.of(
                        Map.of("costType", "SPIRIT", "costAmount", 2),
                        Map.of("costType", "ITEM", "costAmount", 1, "itemType", "CONSUMABLE")));
        Map<String, Object> itemAndSpiritView = createSkill(admin, itemAndSpirit);
        assertThat((List<?>) itemAndSpiritView.get("costs")).hasSize(2);

        // 合法：不传 costs → 空数组（不消耗）
        // 契约 §107：被动技能不需要消耗（合法，costs 为空数组）
        Map<String, Object> passive = skillBody("被动不消耗-" + suffix);
        passive.put("skillType", "PASSIVE");
        passive.remove("costs");
        Map<String, Object> free = createSkill(admin, passive);
        assertThat((List<?>) free.get("costs")).isEmpty();

        // 主动技能必须有至少一条消耗
        Map<String, Object> activeNoCost = skillBody("主动没消耗-" + suffix);
        activeNoCost.remove("costs");
        assertParamInvalid(post("/api/skills", activeNoCost, admin));
        // 被动技能不得有消耗
        Map<String, Object> passiveWithCost = skillBody("被动带消耗-" + suffix);
        passiveWithCost.put("skillType", "PASSIVE");
        assertParamInvalid(post("/api/skills", passiveWithCost, admin));

        // 契约 §107：只有生命值 / 精神值允许按上限比例；比例 1~100
        Map<String, Object> percentHealth = skillBody("比例生命-" + suffix);
        percentHealth.put("costs", List.of(Map.of("costType", "HEALTH",
                "costAmount", 50, "amountMode", "PERCENT")));
        Map<String, Object> percentCreated = createSkill(admin, percentHealth);
        List<Map<String, Object>> percentCosts =
                (List<Map<String, Object>>) percentCreated.get("costs");
        assertThat(percentCosts.get(0).get("amountMode")).isEqualTo("PERCENT");
        assertThat(percentCosts.get(0).get("costAmount")).isEqualTo(50);
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("比例越界-" + suffix),
                "costs", List.of(Map.of("costType", "SPIRIT", "costAmount", 101,
                        "amountMode", "PERCENT"))), admin));
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("点数按比例-" + suffix),
                "costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 10,
                        "amountMode", "PERCENT"))), admin));

        // 合法：多条消耗按提交顺序回显
        Map<String, Object> multi = skillBody("多消耗技能-" + suffix);
        multi.put("costs", List.of(
                Map.of("costType", "HEALTH", "costAmount", 3),
                Map.of("costType", "SPIRIT", "costAmount", 2),
                Map.of("costType", "PROFESSION", "costAmount", 1)));
        Map<String, Object> created = createSkill(admin, multi);
        List<Map<String, Object>> costs = (List<Map<String, Object>>) created.get("costs");
        assertThat(costs).hasSize(3);
        assertThat(costs.stream().map(c -> c.get("costType")).toList())
                .containsExactly("HEALTH", "SPIRIT", "PROFESSION");
        assertThat(costs.stream().map(c -> c.get("costAmount")).toList())
                .containsExactly(3, 2, 1);

        // 合法边界：数量 1 与 999
        for (int amount : List.of(1, 999)) {
            Map<String, Object> paid = skillBody("消耗" + amount + "-" + suffix);
            paid.put("costs", List.of(Map.of("costType", "PROFESSION", "costAmount", amount)));
            assertThat(post("/api/skills", paid, admin).getStatusCode())
                    .as("costAmount=%s 应当在 1..999 内合法", amount).isEqualTo(HttpStatus.OK);
        }

        // 超过 20 行 → 40000
        List<Map<String, Object>> tooMany = new java.util.ArrayList<>();
        for (int i = 0; i < 21; i++) {
            tooMany.add(Map.of("costType", "HEALTH", "costAmount", 1));
        }
        assertParamInvalid(post("/api/skills", bodyWith(skillBody("太多消耗-" + suffix),
                "costs", tooMany), admin));
    }

    // ==================== B8：多条效果 + 负数 + 清空 ====================

    @Test
    void effectsSupportMultipleAttrsAndNegativeValues() {
        String admin = adminToken();
        Map<String, Object> body = skillBody("多效果技能-" + suffix);
        body.put("effects", List.of(
                Map.of("attrCode", "STRENGTH", "numValue", 2),
                Map.of("attrCode", "AGILITY", "numValue", -1)));
        String skillId = createSkill(admin, body).get("skillId").toString();

        Map<String, Object> detail = data(get("/api/skills/" + skillId, admin));
        assertThat(effectsOf(detail)).containsExactly(
                Map.of("attrCode", "AGILITY", "numValue", -1),
                Map.of("attrCode", "STRENGTH", "numValue", 2));
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_attr_value where owner_type = 'SKILL' and owner_id = ?",
                Integer.class, skillId)).isEqualTo(2);

        ResponseEntity<Map> cleared = put("/api/skills/" + skillId,
                skillBody("多效果技能-" + suffix), admin);
        assertThat(cleared.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(effectsOf(data(cleared))).isEmpty();
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_attr_value where owner_type = 'SKILL' and owner_id = ?",
                Integer.class, skillId)).isZero();
    }

    // ==================== B9：谁能读 ====================

    @Test
    void anonymousCannotReadButAnyLoggedInUserCan() {
        String admin = adminToken();
        String skillId = createSkill(admin, skillBody("可读技能-" + suffix))
                .get("skillId").toString();

        ResponseEntity<Map> anonymous = get("/api/skills", null);
        assertThat(anonymous.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(anonymous.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
        assertThat(get("/api/skills/" + skillId, null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        String player = createUserAndLogin("it_skl_read_" + suffix, Roles.PLAYER);
        assertThat(get("/api/skills", player).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get("/api/skills/" + skillId, player).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    // ==================== （契约 §59）：技能释放距离 ====================

    /**
     * §59 /（批次 80 D101，契约 §77）：`useRange` **可选、缺省 / 空 = 1**、**0~99**
     * （越界 `40000`）；PUT 整体替换回 1。
     *
     * `0` 是合法值（0 = 只可以作用于自身），所以越界只从 `100` / `-1` 起算。
     */
    @Test
    void batch55UseRangeIsValidatedAndStored() {
        String admin = adminToken();

        // 缺省 → 1（视图回显与库都归一）
        Map<String, Object> created = createSkill(admin, skillBody("距离缺省技能-" + suffix));
        String skillId = created.get("skillId").toString();
        assertThat(created.get("useRange")).as("不传 useRange → 1").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select use_range from public.t_skill where skill_id = ?", Integer.class, skillId))
                .as("缺省值落库").isEqualTo(1);

        // 显式值 + 边界 99
        Map<String, Object> ranged = skillBody("远程技能-" + suffix);
        ranged.put("useRange", 3);
        assertThat(createSkill(admin, ranged).get("useRange")).isEqualTo(3);
        Map<String, Object> max = skillBody("满距离技能-" + suffix);
        max.put("useRange", 99);
        assertThat(createSkill(admin, max).get("useRange")).isEqualTo(99);

        // 下界 0 合法（批次 80 / D101，契约 §77）：不再算越界
        Map<String, Object> zero = skillBody("自身限定技能-" + suffix);
        zero.put("useRange", 0);
        assertThat(createSkill(admin, zero).get("useRange"))
                .as("useRange = 0 是合法值（0 = 只可以作用于自身）").isEqualTo(0);

        // 越界 100 / -1 → 40000
        for (int bad : new int[] {100, -1}) {
            Map<String, Object> body = skillBody("越界距离技能-" + suffix);
            body.put("useRange", bad);
            assertParamInvalid(post("/api/skills", body, admin));
        }

        // PUT 整体替换：不传 useRange → 回到 1
        ResponseEntity<Map> updated = put("/api/skills/" + skillId, skillBody("改名技能-" + suffix), admin);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(updated).get("useRange")).as("PUT 不传 = 回到 1").isEqualTo(1);
    }

    // ==================== 辅助 ====================

    private String adminToken() {
        return createUserAndLogin("it_skl_admin_" + suffix, Roles.ADMIN);
    }

    /** 令牌对应用户的 `userId`（归属断言的比对基准，§68.2 的 `creatorId`）。 */
    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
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

    private Map<String, Object> bodyWith(Map<String, Object> body, String field, Object value) {
        Map<String, Object> copy = new HashMap<>(body);
        copy.put(field, value);
        return copy;
    }

    /** 建一条天赋（本类只在"两个 404 码不串用"用例里用一次）：最小合法请求体。 */
    private Map<String, Object> talentBody(String talentName) {
        Map<String, Object> body = new HashMap<>();
        body.put("talentName", talentName);
        body.put("talentType", "GENERAL");
        body.put("talentLevel", 1);
        return body;
    }

    private Map<String, Object> createTalent(String admin, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/talents", body, admin);
        assertThat(resp.getStatusCode()).as("建天赋应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private Map<String, Object> createSkill(String admin, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/skills", body, admin);
        assertThat(resp.getStatusCode()).as("建技能应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private List<String> skillIds(ResponseEntity<Map> resp) {
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return dataList(resp).stream().map(row -> row.get("skillId").toString()).toList();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> effectsOf(Map<String, Object> view) {
        Object effects = view.get("effects");
        assertThat(effects).as("视图应带 effects 数组").isInstanceOf(List.class);
        return (List<Map<String, Object>>) effects;
    }

    /** 直接落一条**临时** SKILL_TYPE 字典项（suffix 隔离，不动种子），返回码值。 */
    private String seedTempSkillType(String prefix, int status, BigDecimal numValue) {
        String code = prefix + "_" + suffix.toUpperCase(Locale.ROOT);
        jdbc.update("insert into public.t_dict_item "
                        + "(dict_id, dict_type, item_code, item_label, sort_no, status, num_value,"
                        + " created_at, updated_at) "
                        + "values (?, 'SKILL_TYPE', ?, ?, 90, ?, ?, current_timestamp, current_timestamp)",
                "itd_" + suffix + "_" + code, code, "临时技能类型-" + code, status, numValue);
        return code;
    }

    /** 直接落一条**临时** SKILL_COST_TYPE 字典项（suffix 隔离，不动种子），返回码值。 */
    private String seedTempCostType(String prefix, int status) {
        String code = prefix + "_" + suffix.toUpperCase(Locale.ROOT);
        jdbc.update("insert into public.t_dict_item "
                        + "(dict_id, dict_type, item_code, item_label, sort_no, status, num_value,"
                        + " created_at, updated_at) "
                        + "values (?, 'SKILL_COST_TYPE', ?, ?, 90, ?, null, current_timestamp, current_timestamp)",
                "itd_" + suffix + "_" + code, code, "临时消耗类型-" + code, status);
        return code;
    }

    /** 直接落一条**临时** POINT_TYPE 字典项（suffix 隔离，不动种子），返回码值。 */
    private String seedTempPointType(String prefix, int status) {
        String code = prefix + "_" + suffix.toUpperCase(Locale.ROOT);
        jdbc.update("insert into public.t_dict_item "
                        + "(dict_id, dict_type, item_code, item_label, sort_no, status, num_value,"
                        + " created_at, updated_at) "
                        + "values (?, 'POINT_TYPE', ?, ?, 90, ?, null, current_timestamp, current_timestamp)",
                "itd_" + suffix + "_" + code, code, "临时点数类型-" + code, status);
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
