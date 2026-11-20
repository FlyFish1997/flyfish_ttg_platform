package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 技能 / 物品定义层「增减益行」的端到端测试（批次 81，契约 §78.2 / 业务规则 §35 R1）。
 *
 * | # | 判据 | 期望 |
 * |---|---|---|
 * | ① | 建技能带两行增减益 | 回读 `buffs` 8 项、按 `buffId` 升序、定义字段 / 效果 / 标签齐全 |
 * | ② | 建物品带两行增减益 | 回读 `buffs` 10 项（多 `timingType` + label）、按 `buffId` 升序 |
 * | ③ | 不传 `buffs` | 回读 `buffs` 是**空数组**（不是 `null`） |
 * | ④ | `PUT` 是整体替换 | 旧行删干净（查库）、新列表重建、不传 = 清空 |
 * | ⑤ | 增减益定义不存在 | `404 / 40432`（技能与物品各一次） |
 * | ⑥ | 增减益定义停用 | `400 / 40000` |
 * | ⑦ | `targetType` / `timingType` 取字典 | 非法码值 → `400 / 40000` |
 * | ⑧ | `durationRounds` 1~99（物品无无限回合） | 0 / 100 / -1 → `40000`；1 / 99 合法 |
 * | ⑨ | 被动技能行 | 只允许 `SELF`（`CAST_TARGET` → `40000`）；回合数**归一为 `-1`** |
 * | ⑩ | 主动技能行 | `-1` → `40000`（不允许无限回合） |
 * | ⑪ | 物品 `USE_TARGET` | `timingType` **归一为 `USE`**（不报错） |
 * | ⑫ | 物品 `timingType = USE` | 只允许消耗品；武器 → `400 / 40000` |
 * | ⑬ | 重复行 | 同一 `(buffId, targetType[, timingType])` 两行 → `400 / 40000`；不同 targetType 合法 |
 * | ⑭ | 行数 51 | `400 / 40000`（上限 50） |
 * | ⑮ | 行不传 `durationRounds` | 取增减益定义的 `T_BUFF.duration_rounds`（空按 1） |
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）：只断言「我造的那条」。
 * 增减益定义走真实接口建（`POST /api/buffs`，管理员）；本类不测运行时挂载 / 结算，
 * 那是 `CampaignBuffManagerFlowTest` 的判据（契约 §78.3~§78.5）。
 */
class SkillItemBuffDefinitionFlowTest extends AbstractApiTest {

    /** `SkillBuffView` 的 8 项（契约 §78.2）。少一项 / 多一项都是契约漂移。 */
    private static final Set<String> SKILL_BUFF_VIEW_FIELDS = Set.of(
            "buffId", "buffName", "buffCategory", "buffCategoryLabel", "durationRounds",
            "targetType", "targetTypeLabel", "effects");

    /** `ItemBuffView` 的 10 项 = 上述 8 项 + 作用时点两项（契约 §78.2）。 */
    private static final Set<String> ITEM_BUFF_VIEW_FIELDS = Set.of(
            "buffId", "buffName", "buffCategory", "buffCategoryLabel", "durationRounds",
            "targetType", "targetTypeLabel", "timingType", "timingTypeLabel", "effects");

    // ==================== ①②③：建 + 回读 ====================

    /** ①：技能带两行增减益（倒序传入）→ 回读按 `buffId` 升序、8 项齐全。 */
    @Test
    void skillBuffsReadBackEightFieldsSortedById() {
        String admin = adminToken();
        Map<String, Object> buffA = createBuff(admin, "验技增益-" + suffix, "BUFF", 3);
        Map<String, Object> buffB = createBuff(admin, "验技减益-" + suffix, "DEBUFF", 5);
        String buffAId = buffA.get("buffId").toString();
        String buffBId = buffB.get("buffId").toString();

        Map<String, Object> body = skillBody("验技技能-" + suffix, "ACTIVE", 1);
        // 故意倒序传：读侧必须按 buffId 升序重排，而不是照输入顺序回显
        body.put("buffs", List.of(
                skillBuffRow(buffBId, 2, "CAST_TARGET"),
                skillBuffRow(buffAId, null, "SELF")));

        Map<String, Object> created = createSkill(admin, body);
        String skillId = created.get("skillId").toString();
        List<Map<String, Object>> buffs = buffsOf(created);
        assertThat(buffs).as("两行增减益都要回读").hasSize(2);
        assertThat(buffIds(buffs)).as("读侧按 buffId 升序")
                .containsExactlyElementsOf(sorted(buffAId, buffBId));

        // 主键是服务端随机生成的十六进制串，谁排前面不确定——按 id 取行断言字段
        Map<String, Map<String, Object>> byId = new HashMap<>();
        buffs.forEach(row -> byId.put(String.valueOf(row.get("buffId")), row));

        Map<String, Object> rowA = byId.get(buffAId);
        assertThat(rowA.keySet()).as("SkillBuffView 共 8 项").isEqualTo(SKILL_BUFF_VIEW_FIELDS);
        assertThat(rowA.get("buffName")).isEqualTo("验技增益-" + suffix);
        assertThat(rowA.get("buffCategory")).isEqualTo("BUFF");
        assertThat(rowA.get("buffCategoryLabel")).as("类别取字典 BUFF_CATEGORY").isEqualTo("增益");
        assertThat(rowA.get("durationRounds")).as("行值原样返回（未传则取定义 3）").isEqualTo(3);
        assertThat(rowA.get("targetType")).isEqualTo("SELF");
        assertThat(rowA.get("targetTypeLabel")).as("作用对象取字典 SKILL_BUFF_TARGET").isEqualTo("自身");
        assertThat((List<?>) rowA.get("effects")).as("效果行按定义展开（复用 BuffEffectView）")
                .hasSize(1);
        Map<?, ?> effect = (Map<?, ?>) ((List<?>) rowA.get("effects")).get(0);
        assertThat(effect.get("effectTarget")).isEqualTo("HEALTH_POINT");
        assertThat(effect.get("effectValue")).isEqualTo(-2);

        Map<String, Object> rowB = byId.get(buffBId);
        assertThat(rowB.get("buffCategoryLabel")).isEqualTo("减益");
        assertThat(rowB.get("durationRounds")).isEqualTo(2);
        assertThat(rowB.get("targetType")).isEqualTo("CAST_TARGET");
        assertThat(rowB.get("targetTypeLabel")).isEqualTo("被施放对象");

        // 落库：两行都在，主动技能的行按输入值落库（2 / 3）
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_skill_buff where skill_id = ?",
                Integer.class, skillId)).isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select duration_rounds from public.t_skill_buff "
                        + "where skill_id = ? and buff_id = ?", Integer.class, skillId, buffBId))
                .isEqualTo(2);

        // 详情与列表同一口径（不是只在创建响应里拼出来的）
        assertThat(buffIds(buffsOf(data(get("/api/skills/" + skillId, admin)))))
                .containsExactlyElementsOf(sorted(buffAId, buffBId));
        assertThat(buffIds(buffsOf(findBy(dataList(get("/api/skills", admin)), "skillId", skillId))))
                .containsExactlyElementsOf(sorted(buffAId, buffBId));
    }

    /** ②：物品带两行增减益 → 回读 10 项（多 `timingType` + label）、按 `buffId` 升序。 */
    @Test
    void itemBuffsReadBackTenFieldsSortedById() {
        String admin = adminToken();
        Map<String, Object> buffA = createBuff(admin, "验物增益-" + suffix, "BUFF", 4);
        Map<String, Object> buffB = createBuff(admin, "验物减益-" + suffix, "DEBUFF", 6);
        String buffAId = buffA.get("buffId").toString();
        String buffBId = buffB.get("buffId").toString();

        Map<String, Object> body = consumableBody("验物药品-" + suffix);
        body.put("buffs", List.of(
                itemBuffRow(buffBId, 3, "SELF", "USE"),
                itemBuffRow(buffAId, null, "SELF", "HOLD")));

        Map<String, Object> created = createItem(admin, body);
        String itemId = created.get("itemId").toString();
        List<Map<String, Object>> buffs = buffsOf(created);
        assertThat(buffs).hasSize(2);
        assertThat(buffIds(buffs)).containsExactlyElementsOf(sorted(buffAId, buffBId));

        Map<String, Map<String, Object>> byId = new HashMap<>();
        buffs.forEach(row -> byId.put(String.valueOf(row.get("buffId")), row));

        Map<String, Object> rowA = byId.get(buffAId);
        assertThat(rowA.keySet()).as("ItemBuffView 共 10 项").isEqualTo(ITEM_BUFF_VIEW_FIELDS);
        assertThat(rowA.get("buffName")).isEqualTo("验物增益-" + suffix);
        assertThat(rowA.get("buffCategoryLabel")).isEqualTo("增益");
        assertThat(rowA.get("durationRounds")).as("未传 → 取定义 4").isEqualTo(4);
        assertThat(rowA.get("targetTypeLabel")).isEqualTo("自身");
        assertThat(rowA.get("timingType")).isEqualTo("HOLD");
        assertThat(rowA.get("timingTypeLabel")).as("作用时点取字典 ITEM_BUFF_TIMING").isEqualTo("持有");
        assertThat((List<?>) rowA.get("effects")).hasSize(1);

        Map<String, Object> rowB = byId.get(buffBId);
        assertThat(rowB.get("durationRounds")).isEqualTo(3);
        assertThat(rowB.get("timingType")).isEqualTo("USE");
        assertThat(rowB.get("timingTypeLabel")).isEqualTo("使用");

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_item_buff where item_id = ?",
                Integer.class, itemId)).isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select timing_type from public.t_item_buff "
                        + "where item_id = ? and buff_id = ?", String.class, itemId, buffBId))
                .isEqualTo("USE");
    }

    /** ③：技能 / 物品都不传 `buffs` → 回读是**空数组**（契约 §78.2：不返回 `null`）。 */
    @Test
    void noRowsMeansEmptyArrayNotNull() {
        String admin = adminToken();

        Map<String, Object> skill = createSkill(admin, skillBody("无增减益技能-" + suffix, "ACTIVE", 1));
        assertThat(skill.get("buffs")).as("无行 = 空数组，不是 null").isInstanceOf(List.class);
        assertThat((List<?>) skill.get("buffs")).isEmpty();

        Map<String, Object> item = createItem(admin, weaponBody("无增减益武器-" + suffix));
        assertThat(item.get("buffs")).as("无行 = 空数组，不是 null").isInstanceOf(List.class);
        assertThat((List<?>) item.get("buffs")).isEmpty();
    }

    // ==================== ④：整体替换 ====================

    /** ④：`POST` 两行 → `PUT` 一行（整体替换，旧行不能残留）→ `PUT` 不传 = 清空。 */
    @Test
    void putReplacesBuffsWholly() {
        String admin = adminToken();
        Map<String, Object> buffA = createBuff(admin, "换行增益A-" + suffix, "BUFF", 2);
        Map<String, Object> buffB = createBuff(admin, "换行增益B-" + suffix, "BUFF", 3);
        String buffAId = buffA.get("buffId").toString();
        String buffBId = buffB.get("buffId").toString();

        Map<String, Object> body = skillBody("换行技能-" + suffix, "ACTIVE", 1);
        body.put("buffs", List.of(skillBuffRow(buffAId, 1, "SELF"),
                skillBuffRow(buffBId, 2, "SELF")));
        String skillId = createSkill(admin, body).get("skillId").toString();
        assertThat(rowsOfSkill(skillId)).isEqualTo(2);

        // 改：只留 B 一行
        Map<String, Object> update = skillBody("换行技能改名-" + suffix, "ACTIVE", 1);
        update.put("buffs", List.of(skillBuffRow(buffBId, 9, "CAST_TARGET")));
        Map<String, Object> updated = data(put("/api/skills/" + skillId, update, admin));
        assertThat(buffIds(buffsOf(updated))).containsExactly(buffBId);
        assertThat(buffsOf(updated).get(0).get("durationRounds")).isEqualTo(9);
        assertThat(rowsOfSkill(skillId)).as("旧行必须删干净").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_skill_buff where skill_id = ? and buff_id = ?",
                Integer.class, skillId, buffAId)).as("A 行不能残留").isZero();

        // 再改：不传 buffs = 清空（PUT 整体替换）
        Map<String, Object> cleared = data(put("/api/skills/" + skillId,
                skillBody("换行技能再改-" + suffix, "ACTIVE", 1), admin));
        assertThat((List<?>) cleared.get("buffs")).isEmpty();
        assertThat(rowsOfSkill(skillId)).as("不传 buffs = 清空全部行").isZero();
    }

    // ==================== ⑤⑥：定义存在 / 启用 ====================

    /** ⑤：增减益定义不存在 → `404 / 40432`（技能与物品各一次，先于其它行内校验）。 */
    @Test
    void unknownBuffIdIsNotFound() {
        String admin = adminToken();
        String missing = "no_such_buff_" + suffix;

        Map<String, Object> skillBody = skillBody("坏引用技能-" + suffix, "ACTIVE", 1);
        skillBody.put("buffs", List.of(skillBuffRow(missing, 1, "SELF")));
        assertBuffNotFound(post("/api/skills", skillBody, admin));

        Map<String, Object> itemBody = consumableBody("坏引用物品-" + suffix);
        itemBody.put("buffs", List.of(itemBuffRow(missing, 1, "SELF", "HOLD")));
        assertBuffNotFound(post("/api/items", itemBody, admin));
    }

    /** ⑥：增减益定义已停用 → `400 / 40000`（停用的定义不能新挂到技能 / 物品上）。 */
    @Test
    void disabledBuffIsRejected() {
        String admin = adminToken();
        Map<String, Object> buff = createBuff(admin, "停用增减益-" + suffix, "BUFF", 2);
        String buffId = buff.get("buffId").toString();
        assertThat(post("/api/buffs/" + buffId + "/disable", null, admin).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        Map<String, Object> skillBody = skillBody("停用引用技能-" + suffix, "ACTIVE", 1);
        skillBody.put("buffs", List.of(skillBuffRow(buffId, 1, "SELF")));
        assertParamInvalid(post("/api/skills", skillBody, admin), "增减益未启用");

        Map<String, Object> itemBody = consumableBody("停用引用物品-" + suffix);
        itemBody.put("buffs", List.of(itemBuffRow(buffId, 1, "SELF", "HOLD")));
        assertParamInvalid(post("/api/items", itemBody, admin), "增减益未启用");
    }

    // ==================== ⑦：字典取值 ====================

    /** ⑦：`targetType` / `timingType` 不是对应字典的启用码值 → `400 / 40000`。 */
    @Test
    void invalidDictCodesAreRejected() {
        String admin = adminToken();
        String buffId = createBuff(admin, "字典增减益-" + suffix, "BUFF", 2)
                .get("buffId").toString();

        Map<String, Object> badSkillTarget = skillBody("坏作用对象技能-" + suffix, "ACTIVE", 1);
        badSkillTarget.put("buffs", List.of(skillBuffRow(buffId, 1, "NOPE")));
        assertParamInvalid(post("/api/skills", badSkillTarget, admin), "targetType");

        Map<String, Object> badItemTarget = consumableBody("坏作用对象物品-" + suffix);
        badItemTarget.put("buffs", List.of(itemBuffRow(buffId, 1, "NOPE", "HOLD")));
        assertParamInvalid(post("/api/items", badItemTarget, admin), "targetType");

        Map<String, Object> badItemTiming = consumableBody("坏作用时点物品-" + suffix);
        badItemTiming.put("buffs", List.of(itemBuffRow(buffId, 1, "SELF", "NOPE")));
        assertParamInvalid(post("/api/items", badItemTiming, admin), "timingType");
    }

    // ==================== ⑧⑨⑩：回合数 ====================

    /**
     * ⑧：`durationRounds` 范围。技能主动行 0 / 100 / -1 → `40000`，1 / 99 合法；
     * 物品 0 / 100 / -1 → `40000`（物品没有无限回合）。
     */
    @Test
    void durationOutOfRangeIsRejected() {
        String admin = adminToken();
        String buffId = createBuff(admin, "回合数增减益-" + suffix, "BUFF", 2)
                .get("buffId").toString();

        for (int bad : new int[] {0, 100, -1}) {
            Map<String, Object> skillBody = skillBody("越界回合技能-" + suffix, "ACTIVE", 1);
            skillBody.put("buffs", List.of(skillBuffRow(buffId, bad, "SELF")));
            ResponseEntity<Map> resp = post("/api/skills", skillBody, admin);
            assertParamInvalid(resp, "durationRounds");

            Map<String, Object> itemBody = consumableBody("越界回合物品-" + suffix);
            itemBody.put("buffs", List.of(itemBuffRow(buffId, bad, "SELF", "HOLD")));
            assertParamInvalid(post("/api/items", itemBody, admin), "durationRounds");
        }

        // 边界 1 / 99 合法（技能与物品都验一次）
        Map<String, Object> low = skillBody("下界回合技能-" + suffix, "ACTIVE", 1);
        low.put("buffs", List.of(skillBuffRow(buffId, 1, "SELF")));
        assertThat(buffsOf(createSkill(admin, low)).get(0).get("durationRounds")).isEqualTo(1);

        Map<String, Object> high = skillBody("上界回合技能-" + suffix, "ACTIVE", 1);
        high.put("buffs", List.of(skillBuffRow(buffId, 99, "SELF")));
        assertThat(buffsOf(createSkill(admin, high)).get(0).get("durationRounds")).isEqualTo(99);

        Map<String, Object> itemHigh = consumableBody("上界回合物品-" + suffix);
        itemHigh.put("buffs", List.of(itemBuffRow(buffId, 99, "SELF", "HOLD")));
        assertThat(buffsOf(createItem(admin, itemHigh)).get(0).get("durationRounds")).isEqualTo(99);
    }

    /** ⑨：被动技能：行只允许 `SELF`（`CAST_TARGET` → `40000`）；`durationRounds` 归一为 `-1`。 */
    @Test
    void passiveSkillOnlySelfAndRoundsNormalizedToInfinite() {
        String admin = adminToken();
        String buffId = createBuff(admin, "被动增减益-" + suffix, "BUFF", 5)
                .get("buffId").toString();

        Map<String, Object> passive = skillBody("被动带增减益-" + suffix, "PASSIVE", 2);
        // 显式给一个有限回合：被动技能应**归一为 -1 且不报错**
        passive.put("buffs", List.of(skillBuffRow(buffId, 7, "SELF")));
        Map<String, Object> created = createSkill(admin, passive);
        String skillId = created.get("skillId").toString();
        assertThat(buffsOf(created).get(0).get("durationRounds")).as("被动自身行归一为 -1（无限）")
                .isEqualTo(-1);
        assertThat(jdbc.queryForObject(
                "select duration_rounds from public.t_skill_buff where skill_id = ?",
                Integer.class, skillId)).as("库里也必须是 -1").isEqualTo(-1);

        // 被动技能不允许「作用于被施放对象」的行
        Map<String, Object> bad = skillBody("被动坏目标-" + suffix, "PASSIVE", 1);
        bad.put("buffs", List.of(skillBuffRow(buffId, 1, "CAST_TARGET")));
        assertParamInvalid(post("/api/skills", bad, admin), "只允许作用对象 = SELF");
    }

    /** ⑩：主动技能不允许无限回合（`durationRounds = -1` → `40000`）。 */
    @Test
    void activeSkillRejectsInfiniteRounds() {
        String admin = adminToken();
        String buffId = createBuff(admin, "主动无限增减益-" + suffix, "BUFF", 5)
                .get("buffId").toString();

        Map<String, Object> body = skillBody("主动无限回合-" + suffix, "ACTIVE", 1);
        body.put("buffs", List.of(skillBuffRow(buffId, -1, "SELF")));
        assertParamInvalid(post("/api/skills", body, admin), "主动技能不允许无限回合");
    }

    // ==================== ⑪⑫：物品作用时点 ====================

    /** ⑪：物品 `targetType = USE_TARGET` → `timingType` **归一为 `USE`**（传 HOLD 也不报错）。 */
    @Test
    void itemUseTargetNormalizesTimingToUse() {
        String admin = adminToken();
        String buffId = createBuff(admin, "被使用对象增减益-" + suffix, "DEBUFF", 3)
                .get("buffId").toString();

        Map<String, Object> body = consumableBody("被使用对象药品-" + suffix);
        body.put("buffs", List.of(itemBuffRow(buffId, 2, "USE_TARGET", "HOLD")));
        Map<String, Object> created = createItem(admin, body);
        String itemId = created.get("itemId").toString();
        Map<String, Object> row = buffsOf(created).get(0);
        assertThat(row.get("targetType")).isEqualTo("USE_TARGET");
        assertThat(row.get("targetTypeLabel")).isEqualTo("被使用对象");
        assertThat(row.get("timingType")).as("USE_TARGET → 时点固定为 USE").isEqualTo("USE");
        assertThat(row.get("timingTypeLabel")).isEqualTo("使用");
        assertThat(jdbc.queryForObject(
                "select timing_type from public.t_item_buff where item_id = ?",
                String.class, itemId)).as("库里也必须归一为 USE").isEqualTo("USE");
    }

    /** ⑫：`timingType = USE` 的行只允许出现在消耗品上（武器 → `40000`，含 `USE_TARGET` 归一后）。 */
    @Test
    void nonConsumableUseRowIsRejected() {
        String admin = adminToken();
        String buffId = createBuff(admin, "使用行增减益-" + suffix, "BUFF", 2)
                .get("buffId").toString();

        // 显式 SELF + USE 的武器
        Map<String, Object> weaponExplicit = weaponBody("使用行武器-" + suffix);
        weaponExplicit.put("buffs", List.of(itemBuffRow(buffId, 1, "SELF", "USE")));
        assertParamInvalid(post("/api/items", weaponExplicit, admin), "只有消耗品");

        // USE_TARGET 归一成 USE 后，同样只允许消耗品
        Map<String, Object> weaponNormalized = weaponBody("使用对象武器-" + suffix);
        weaponNormalized.put("buffs", List.of(itemBuffRow(buffId, 1, "USE_TARGET", "HOLD")));
        assertParamInvalid(post("/api/items", weaponNormalized, admin), "只有消耗品");

        // 对照：同一行挂在消耗品上合法
        Map<String, Object> potion = consumableBody("使用行药品-" + suffix);
        potion.put("buffs", List.of(itemBuffRow(buffId, 1, "SELF", "USE")));
        assertThat(buffsOf(createItem(admin, potion))).hasSize(1);
    }

    // ==================== ⑬⑭：重复行 / 行数 ====================

    /** ⑬：同一 `(buffId, targetType[, timingType])` 两行 → `40000`；不同 targetType 合法。 */
    @Test
    void duplicateRowsAreRejected() {
        String admin = adminToken();
        String buffId = createBuff(admin, "重复行增减益-" + suffix, "BUFF", 2)
                .get("buffId").toString();

        Map<String, Object> skillBody = skillBody("重复行技能-" + suffix, "ACTIVE", 1);
        skillBody.put("buffs", List.of(skillBuffRow(buffId, 1, "SELF"),
                skillBuffRow(buffId, 2, "SELF")));
        assertParamInvalid(post("/api/skills", skillBody, admin), "不能出现两次");

        Map<String, Object> itemBody = consumableBody("重复行物品-" + suffix);
        itemBody.put("buffs", List.of(itemBuffRow(buffId, 1, "SELF", "HOLD"),
                itemBuffRow(buffId, 2, "SELF", "HOLD")));
        assertParamInvalid(post("/api/items", itemBody, admin), "不能出现两次");

        // 正控：同一增减益、不同作用对象 → 两行都合法（唯一键含 target_type）
        Map<String, Object> twoTargets = skillBody("双目标技能-" + suffix, "ACTIVE", 1);
        twoTargets.put("buffs", List.of(skillBuffRow(buffId, 1, "SELF"),
                skillBuffRow(buffId, 2, "CAST_TARGET")));
        assertThat(buffsOf(createSkill(admin, twoTargets))).hasSize(2);
    }

    /** ⑭：行数上限 50（51 行 → `400 / 40000`，技能与物品各一次）。 */
    @Test
    void tooManyRowsAreRejected() {
        String admin = adminToken();
        String buffId = createBuff(admin, "行数增减益-" + suffix, "BUFF", 2)
                .get("buffId").toString();

        List<Map<String, Object>> skillRows = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            skillRows.add(skillBuffRow(buffId, 1, "SELF"));
        }
        Map<String, Object> skillBody = skillBody("超行数技能-" + suffix, "ACTIVE", 1);
        skillBody.put("buffs", skillRows);
        assertParamInvalid(post("/api/skills", skillBody, admin), "行数不能超过 50");

        List<Map<String, Object>> itemRows = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            itemRows.add(itemBuffRow(buffId, 1, "SELF", "HOLD"));
        }
        Map<String, Object> itemBody = consumableBody("超行数物品-" + suffix);
        itemBody.put("buffs", itemRows);
        assertParamInvalid(post("/api/items", itemBody, admin), "行数不能超过 50");
    }

    // ==================== ⑮：回合数缺省 ====================

    /** ⑮：行不传 `durationRounds` → 取增减益定义的 `T_BUFF.duration_rounds`。 */
    @Test
    void durationFallsBackToBuffDefinition() {
        String admin = adminToken();
        String buffId = createBuff(admin, "缺省回合增减益-" + suffix, "BUFF", 4)
                .get("buffId").toString();

        Map<String, Object> skillBody = skillBody("缺省回合技能-" + suffix, "ACTIVE", 1);
        skillBody.put("buffs", List.of(skillBuffRow(buffId, null, "SELF")));
        assertThat(buffsOf(createSkill(admin, skillBody)).get(0).get("durationRounds"))
                .as("技能行不传 → 取定义 4").isEqualTo(4);

        Map<String, Object> itemBody = consumableBody("缺省回合物品-" + suffix);
        itemBody.put("buffs", List.of(itemBuffRow(buffId, null, "SELF", "HOLD")));
        assertThat(buffsOf(createItem(admin, itemBody)).get(0).get("durationRounds"))
                .as("物品行不传 → 取定义 4").isEqualTo(4);
    }

    // ==================== 辅助 ====================

    private String adminToken() {
        return createUserAndLogin("it_sib_admin_" + suffix, Roles.ADMIN);
    }

    /** 建一条增减益定义（走真实接口）：固定一条即时结算效果，类型由调用方给。 */
    private Map<String, Object> createBuff(String admin, String name, String category, int durationRounds) {
        Map<String, Object> effect = new HashMap<>();
        effect.put("effectTarget", "HEALTH_POINT");
        effect.put("attrCode", null);
        effect.put("effectValue", -2);

        Map<String, Object> body = new HashMap<>();
        body.put("buffName", name);
        body.put("buffCategory", category);
        body.put("durationRounds", durationRounds);
        body.put("effects", List.of(effect));
        ResponseEntity<Map> resp = post("/api/buffs", body, admin);
        assertThat(resp.getStatusCode()).as("建增减益应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    /** 技能最小合法体：类型 / 等级由调用方给（ACTIVE ≤ 5、PASSIVE ≤ 3）。 */
    private Map<String, Object> skillBody(String skillName, String skillType, int skillLevel) {
        Map<String, Object> body = new HashMap<>();
        body.put("skillName", skillName);
        body.put("skillType", skillType);
        body.put("skillLevel", skillLevel);
        if ("ACTIVE".equals(skillType)) {
            body.put("costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 1)));
        }
        return body;
    }

    /** 消耗品最小合法体（`healAmount` 缺省 0：契约 §78.7 起纯增减益物品可存）。 */
    private Map<String, Object> consumableBody(String itemName) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", itemName);
        body.put("itemType", "CONSUMABLE");
        body.put("volume", 1);
        return body;
    }

    private Map<String, Object> weaponBody(String itemName) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", itemName);
        body.put("itemType", "WEAPON");
        body.put("volume", 1);
        return body;
    }

    private Map<String, Object> skillBuffRow(String buffId, Integer durationRounds, String targetType) {
        Map<String, Object> row = new HashMap<>();
        row.put("buffId", buffId);
        row.put("durationRounds", durationRounds);
        row.put("targetType", targetType);
        return row;
    }

    private Map<String, Object> itemBuffRow(String buffId, Integer durationRounds, String targetType,
                                            String timingType) {
        Map<String, Object> row = skillBuffRow(buffId, durationRounds, targetType);
        row.put("timingType", timingType);
        return row;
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

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> buffsOf(Map<String, Object> view) {
        Object buffs = view.get("buffs");
        assertThat(buffs).as("视图里应当有 buffs 数组").isInstanceOf(List.class);
        return (List<Map<String, Object>>) buffs;
    }

    private List<String> buffIds(List<Map<String, Object>> buffs) {
        return buffs.stream().map(row -> String.valueOf(row.get("buffId"))).toList();
    }

    /** 期望的升序（H2 / Java 对 ASCII 主键的排序一致：`UserService.newId` 是十六进制串）。 */
    private static List<String> sorted(String... ids) {
        return java.util.Arrays.stream(ids).sorted().toList();
    }

    private int rowsOfSkill(String skillId) {
        return jdbc.queryForObject(
                "select count(*) from public.t_skill_buff where skill_id = ?",
                Integer.class, skillId);
    }

    /** 断言 `400 / 40000`，且 message 带指定片段（判序 / 文案都要对得上）。 */
    private void assertParamInvalid(ResponseEntity<Map> resp, String messageFragment) {
        assertThat(resp.getStatusCode()).as("应当 400：%s", resp.getBody())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
        assertThat(resp.getBody().get("message").toString()).contains(messageFragment);
        assertThat(resp.getBody().get("data")).as("校验失败不落库、不回数据").isNull();
    }

    /** 断言 `404 / 40432`（增减益定义不存在）。 */
    private void assertBuffNotFound(ResponseEntity<Map> resp) {
        assertThat(resp.getStatusCode()).as("应当 404：%s", resp.getBody())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.BUFF_NOT_FOUND.code());
        assertThat(resp.getBody().get("data")).as("校验失败不落库、不回数据").isNull();
    }

    /** 按主键在列表响应里找出自己造的那一行（列表里还有别的用例的数据）。 */
    private Map<String, Object> findBy(List<Map<String, Object>> rows, String key, String id) {
        return rows.stream()
                .filter(row -> id.equals(String.valueOf(row.get(key))))
                .findFirst()
                .orElseThrow(() -> new AssertionError("列表里应能找到 " + id));
    }
}
