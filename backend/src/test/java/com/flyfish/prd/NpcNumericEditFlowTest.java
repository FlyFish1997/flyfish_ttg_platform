package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * NPC 角色卡**数值编辑**（批次 95，契约 §88.1 / 业务规则 §40 R1~R3）。
 *
 * 用户原话：「NPC角色卡详情中应能修改等级和六维属性」（系统只有五项属性，用户拍板不新增第六项）。
 * 本类钉住的判据：
 *
 * <ol>
 *   <li>**校验顺序 1..8**（§88.1）逐条负控：<br>
 *       1 等级为负 → `40000`；2 职业等级为负 → `40000`；3 无职业却给职业等级 → `40000`；
 *       4 五项只给一部分 → `40000`；5 任一项 < 种族值 → `40010`；
 *       6 任一项 > 等级 × 10 → `40000`；7 Σ(属性 − 种族值) > 额度 → `40000`；
 *       8 只改等级时已有属性超新上限 → `40000`。</li>
 *   <li>**成功路径**：写五项属性、`attr_point = 额度 − 已分配`、生命 / 精神两列上限按新公式
 *       （批次 96 / §89）重算并**回满**、`action_point = 行动点上限`（§88.1 写库段）。</li>
 *   <li>**只改等级 / 职业等级**：写等级列；生命 / 精神两列上限**照 §89.2 重算**
 *       （等级与职业等级都是公式输入），但资源当前值 / `attr_point` / `action_point` 都不动。</li>
 *   <li>**无职业**：不许给职业等级；`professionId` 清空时 `profession_level` 一并置 NULL。</li>
 *   <li>**玩家卡仍不收数值**（§88.1 效力边界）。</li>
 *   <li>**整笔不写**：同一请求里数值非法时，身份类字段也不落库（校验在写入之前）。</li>
 * </ol>
 *
 * 夹具纪律与前几批一致：建卡 / 改卡全走真实接口；只有「把体力打掉再验回满」这种前置状态用 SQL 造。
 * 夹具种族没有 `T_RACE_ATTR` 行 → 五项种族值按 0 读（属性分配判据因此可算）。
 */
class NpcNumericEditFlowTest extends AbstractApiTest {

    // ==================== 成功路径：写属性 + 派生重算 + 回满 + attr_point ====================

    @Test
    void attributeEditRecomputesCapsRefillsAndWritesAttrPoint() {
        String shop = createShopAndLogin("it_b95_ok_" + suffix);
        String cardId = createNpc(shop, "数值编辑卡", body(
                "level", 3, "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0));

        // 前置：把生命 / 体力打掉，证明保存后**回满**（不是只改上限）
        jdbc.update("update public.t_character set health_point = 1, stamina_point = 1 where character_id = ?",
                cardId);

        // 等级 5：额度 = 10 + 5 × (5−1) = 30；已分配 = 5+5+5+5+0 = 20 → attr_point = 10
        Map<String, Object> body = editOk(shop, cardId, body(
                "level", 5,
                "strength", 5, "constitution", 5, "spirit", 5, "agility", 5, "charm", 0));

        assertThat(body.get("level")).isEqualTo(5);
        assertThat(body.get("strength")).isEqualTo(5);
        assertThat(body.get("constitution")).isEqualTo(5);
        assertThat(body.get("spirit")).isEqualTo(5);
        assertThat(body.get("agility")).isEqualTo(5);
        assertThat(body.get("charm")).isEqualTo(0);

        // 三项上限按新公式重算（批次 96 契约 §89）、生命 / 精神当前值回满、体力上限不变
        // 等级 5、体质 5 → 生命上限 5×10 + 5 = 55；精神 5 → 精神上限 55
        assertThat(body.get("maxHealthPoint")).as("生命上限 = 体质 5×10 + 等级 5").isEqualTo(55);
        assertThat(body.get("healthPoint")).as("生命回满（不是前置的 1）").isEqualTo(55);
        assertThat(body.get("maxSpiritPoint")).as("精神上限 = 精神 5×10 + 等级 5").isEqualTo(55);
        assertThat(body.get("spiritPoint")).isEqualTo(55);
        assertThat(body.get("maxStaminaPoint")).as("体力上限 = 等级×2 + 敏捷 = 5×2 + 5").isEqualTo(15);
        assertThat(body.get("staminaPoint")).as("体力回满（不是前置的 1）").isEqualTo(15);

        // 视图派生：attrCap = 等级 × 10；actionPoint = 行动点上限（floor(5/10) + 0 + 1 = 1）
        assertThat(body.get("attrCap")).isEqualTo(50);
        assertThat(body.get("actionPointCap")).isEqualTo(1);
        assertThat(body.get("actionPoint")).as("提交属性时行动点 = 上限").isEqualTo(1);

        // 落库检查：不是只在响应对象上算出来的
        assertThat(column(cardId, "level")).isEqualTo(5);
        assertThat(column(cardId, "strength")).isEqualTo(5);
        assertThat(column(cardId, "constitution")).isEqualTo(5);
        assertThat(column(cardId, "spirit")).isEqualTo(5);
        assertThat(column(cardId, "agility")).isEqualTo(5);
        assertThat(column(cardId, "attr_point")).as("额度 30 − 已分配 20").isEqualTo(10);
        assertThat(column(cardId, "max_health_point")).isEqualTo(55);
        assertThat(column(cardId, "health_point")).isEqualTo(55);
        assertThat(column(cardId, "max_spirit_point")).isEqualTo(55);
        assertThat(column(cardId, "spirit_point")).isEqualTo(55);
        assertThat(column(cardId, "max_stamina_point")).isEqualTo(15);
        assertThat(column(cardId, "stamina_point")).isEqualTo(15);
        assertThat(column(cardId, "action_point")).isEqualTo(1);
    }

    /** 额度跟随等级：等级 2 的额度 15 够用、降到 1（额度 10）就不够 → `40000`。 */
    @Test
    void quotaFollowsLevelFormula() {
        String shop = createShopAndLogin("it_b95_quota_" + suffix);
        String cardId = createNpc(shop, "额度卡", body(
                "level", 2, "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0));

        // 等级 2 → 额度 15；已分配 15 → attr_point 0
        editOk(shop, cardId, body(
                "level", 2,
                "strength", 3, "constitution", 4, "spirit", 3, "agility", 4, "charm", 1));
        assertThat(column(cardId, "attr_point")).isEqualTo(0);

        // 同一组属性在等级 1 下额度只有 10 → 额度不足
        Map<String, Object> rejected = editError(shop, cardId, body(
                "level", 1,
                "strength", 3, "constitution", 4, "spirit", 3, "agility", 4, "charm", 1),
                ErrorCode.PARAM_INVALID);
        assertThat(String.valueOf(rejected.get("message"))).contains("额度");
        assertThat(column(cardId, "level")).as("被拒后等级不写（整笔不写）").isEqualTo(2);
    }

    /** 属性可减：减少的点数回到未分配属性点（`attr_point = 额度 − 已分配`）。 */
    @Test
    void decreasingAttributesReturnsPointsToAttrPoint() {
        String shop = createShopAndLogin("it_b95_dec_" + suffix);
        String cardId = createNpc(shop, "减属性卡", body(
                "level", 5, "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0));

        editOk(shop, cardId, body(
                "strength", 0, "constitution", 0, "spirit", 0, "agility", 0, "charm", 0));

        assertThat(column(cardId, "attr_point")).as("等级 5 额度 30 − 已分配 0").isEqualTo(30);
        assertThat(column(cardId, "max_health_point")).as("体质 0 → 生命上限 = 0×10 + 等级 5").isEqualTo(5);
    }

    // ==================== 校验 1 / 2：负值 ====================

    @Test
    void negativeLevelIsRejected() {
        String shop = createShopAndLogin("it_b95_lvneg_" + suffix);
        String cardId = createNpc(shop, "负等级卡", body(
                "level", 3, "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0));

        Map<String, Object> rejected = editError(shop, cardId, body("level", -1),
                ErrorCode.PARAM_INVALID);
        assertThat(String.valueOf(rejected.get("message"))).contains("等级不得为负");
        assertThat(column(cardId, "level")).isEqualTo(3);
    }

    @Test
    void negativeProfessionLevelIsRejected() {
        String admin = createUserAndLogin("it_b95_pnadm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b95_pn_" + suffix);
        String professionId = createProfession(admin, "负职业等级");
        String cardId = createNpc(shop, "负职业等级卡", body(
                "professionId", professionId,
                "level", 3, "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0));

        Map<String, Object> rejected = editError(shop, cardId, body("professionLevel", -2),
                ErrorCode.PARAM_INVALID);
        assertThat(String.valueOf(rejected.get("message"))).contains("职业等级不得为负");
        assertThat(column(cardId, "profession_level")).isNull();
    }

    // ==================== 校验 3：无职业不许给职业等级 ====================

    @Test
    void professionLevelWithoutProfessionIsRejected() {
        String shop = createShopAndLogin("it_b95_noprof_" + suffix);
        String cardId = createNpc(shop, "无职业卡", body(
                "level", 3, "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0));

        Map<String, Object> rejected = editError(shop, cardId, body("professionLevel", 1),
                ErrorCode.PARAM_INVALID);
        assertThat(String.valueOf(rejected.get("message"))).contains("无职业");
        assertThat(column(cardId, "profession_level")).as("被拒后不写职业等级").isNull();
    }

    // ==================== 校验 4：五项同给同省 ====================

    @Test
    void partialAttributesAreRejected() {
        String shop = createShopAndLogin("it_b95_part_" + suffix);
        String cardId = createNpc(shop, "只给两项卡", body(
                "level", 3, "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0));

        Map<String, Object> rejected = editError(shop, cardId,
                body("strength", 3, "constitution", 5), ErrorCode.PARAM_INVALID);
        assertThat(String.valueOf(rejected.get("message"))).contains("五项属性必须同时提供");
        assertThat(column(cardId, "strength")).as("被拒后属性不写").isEqualTo(2);
    }

    // ==================== 校验 5：低于种族值 → 40010 ====================

    @Test
    void attributeBelowRaceValueIsRejected() {
        String admin = createUserAndLogin("it_b95_raceadm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b95_race_" + suffix);
        String cardId = createNpc(shop, "种族值卡", body(
                "level", 10, "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0));
        // 建卡之后才配种族值：力量种族值 5（建卡时该种族还没有数值行，按 0 读）
        put("/api/race-attrs/" + fixtureRaceId(), Map.of("strength", 5), admin);

        // 力量 4 < 种族值 5，而合计恰好 20（(4−5) + 11 + 5 + 5 + 0 = 20 = 等级 10 额度）——
        // 所以只有「不低于种族值」这一条会拒绝；若它被摘掉，额度这一条不会顶上来（判据可判别）
        Map<String, Object> rejected = editError(shop, cardId, body(
                "strength", 4, "constitution", 11, "spirit", 5, "agility", 5, "charm", 0),
                ErrorCode.ATTRIBUTE_ALLOCATION_INVALID);
        assertThat(String.valueOf(rejected.get("message"))).contains("种族值");
        assertThat(column(cardId, "strength")).isEqualTo(2);
    }

    // ==================== 校验 6：超过等级 × 10 ====================

    @Test
    void attributeAboveLevelCapIsRejected() {
        String shop = createShopAndLogin("it_b95_cap_" + suffix);
        String cardId = createNpc(shop, "上限卡", body(
                "level", 2, "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0));

        // 等级 2 → 每项上限 20；力量 21 超限
        Map<String, Object> rejected = editError(shop, cardId, body(
                "strength", 21, "constitution", 0, "spirit", 0, "agility", 0, "charm", 0),
                ErrorCode.PARAM_INVALID);
        assertThat(String.valueOf(rejected.get("message"))).contains("上限");
        assertThat(column(cardId, "strength")).isEqualTo(2);
    }

    // ==================== 校验 7：额度不足 ====================

    @Test
    void allocationBeyondQuotaIsRejected() {
        String shop = createShopAndLogin("it_b95_quota2_" + suffix);
        String cardId = createNpc(shop, "额度不足卡", body(
                "level", 1, "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0));

        // 等级 1 额度 10；已分配 12（每项都 ≤ 等级×10 = 10，所以只撞额度这一条）
        Map<String, Object> rejected = editError(shop, cardId, body(
                "strength", 3, "constitution", 3, "spirit", 3, "agility", 3, "charm", 0),
                ErrorCode.PARAM_INVALID);
        assertThat(String.valueOf(rejected.get("message"))).contains("额度");
        assertThat(column(cardId, "attr_point")).as("被拒后不写属性点（保留建卡结转的 0，批次 107）").isEqualTo(0);
    }

    // ==================== 校验 8：等级不能降到已有属性之上 ====================

    @Test
    void levelDowngradeBelowExistingAttributesIsRejected() {
        String shop = createShopAndLogin("it_b95_down_" + suffix);
        String cardId = createNpc(shop, "降级卡", body(
                "level", 5, "strength", 2, "constitution", 2, "spirit", 2, "agility", 2, "charm", 2));

        // 等级 5 额度 30：把力量顶到 25（其余 0）→ 已分配 25 ≤ 30，合法
        editOk(shop, cardId, body(
                "strength", 25, "constitution", 0, "spirit", 0, "agility", 0, "charm", 0));
        assertThat(column(cardId, "strength")).isEqualTo(25);

        // 只改等级到 2（每项上限 20）→ 已有力量 25 > 20，拒绝（§88.1 第 8 条）
        Map<String, Object> rejected = editError(shop, cardId, body("level", 2),
                ErrorCode.PARAM_INVALID);
        assertThat(String.valueOf(rejected.get("message"))).contains("上限");
        assertThat(column(cardId, "level")).as("被拒后等级不写").isEqualTo(5);
    }

    // ==================== 只改等级：上限重算、但不动当前值 / attr_point / action_point ====================

    /**
     * 只改等级（不传属性）：**生命 / 精神两列上限照 §89.2 重算**（等级是公式输入），
     * 但资源当前值、`attr_point`、`action_point` 一个都不动（上限变化不补满、不夹取）。
     */
    @Test
    void levelOnlyEditRecomputesCapsButKeepsCurrentValues() {
        String shop = createShopAndLogin("it_b95_lvonly_" + suffix);
        String cardId = createNpc(shop, "只改等级卡", body(
                "level", 3, "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0));

        // 建卡写下的落点值：生命 4×10 + 3 = 43、精神 2×10 + 3 = 23（当前值 = 上限）、
        // 体力（3×2+2）= 8 / 8、行动点 1；attr_point = 建卡结转 20 − 已分配 10 = 10（批次 107）
        Map<String, Object> body = editOk(shop, cardId, body("level", 5));

        assertThat(body.get("level")).isEqualTo(5);
        // 等级 3 → 5：两列上限 +2（等级项），当前值仍是建卡时的 43 / 23
        assertThat(column(cardId, "max_health_point")).as("等级 5 → 4×10 + 5").isEqualTo(45);
        assertThat(column(cardId, "health_point")).as("当前值不补满 / 不夹取").isEqualTo(43);
        assertThat(column(cardId, "max_spirit_point")).as("等级 5 → 2×10 + 5").isEqualTo(25);
        assertThat(column(cardId, "spirit_point")).as("当前值不补满 / 不夹取").isEqualTo(23);
        assertThat(column(cardId, "max_stamina_point")).as("体力上限落点列不动（读侧推导）").isEqualTo(8);
        assertThat(column(cardId, "stamina_point")).isEqualTo(8);
        assertThat(column(cardId, "action_point")).as("只改等级不动行动点当前值").isEqualTo(1);
        assertThat(column(cardId, "attr_point")).as("只改等级不动 attr_point（建卡结转的 10 原样，批次 107）").isEqualTo(10);

        // 读侧按新等级算派生：attrCap 50、体力上限 5×2 + 敏捷 2 = 12（落点列仍是 8）
        assertThat(body.get("attrCap")).isEqualTo(50);
        assertThat(body.get("maxStaminaPoint")).as("读侧推导：5×2 + 2").isEqualTo(12);
        assertThat(body.get("maxHealthPoint")).as("视图读落点列（已重算）").isEqualTo(45);
        assertThat(body.get("healthPoint")).as("视图读列（当前值没动）").isEqualTo(43);
    }

    /** 不传等级、只传属性：等级与职业不变，派生按**库里的等级**算。 */
    @Test
    void attributeEditWithoutLevelUsesStoredLevel() {
        String shop = createShopAndLogin("it_b95_nolv_" + suffix);
        String cardId = createNpc(shop, "不带等级卡", body(
                "level", 4, "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0));

        // 等级 4 额度 25；已分配 20 → attr_point 5；体力上限 = 4×2 + 5 = 13
        Map<String, Object> body = editOk(shop, cardId, body(
                "strength", 3, "constitution", 5, "spirit", 3, "agility", 5, "charm", 4));

        assertThat(body.get("level")).as("没传等级 → 不动").isEqualTo(4);
        assertThat(column(cardId, "level")).isEqualTo(4);
        assertThat(column(cardId, "attr_point")).isEqualTo(5);
        assertThat(column(cardId, "max_stamina_point")).as("4×2 + 敏捷 5").isEqualTo(13);
    }

    /**
     * 只改职业等级：写职业等级列、**生命 / 精神上限按 §89.2 重算**（职业等级项也是公式输入）、
     * 当前值与行动点当前值不动；视图上限按新职业等级推导。
     */
    @Test
    void professionLevelOnlyEditRecomputesCapsButKeepsCurrentValues() {
        String admin = createUserAndLogin("it_b95_profadm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b95_prof_" + suffix);
        String professionId = createProfession(admin, "职业等级卡职业");
        String cardId = createNpc(shop, "职业等级卡", body(
                "professionId", professionId,
                "level", 3, "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0));
        assertThat(column(cardId, "action_point")).as("建卡时职业等级空 → 职业项 0").isEqualTo(1);

        Map<String, Object> body = editOk(shop, cardId, body("professionLevel", 10));

        assertThat(body.get("professionLevel")).isEqualTo(10);
        assertThat(column(cardId, "profession_level")).isEqualTo(10);
        assertThat(column(cardId, "level")).as("等级不动").isEqualTo(3);
        // 职业等级项 = floor(10 / 2) = 5：生命 4×10 + 3 + 5 = 48、精神 2×10 + 3 + 5 = 28
        assertThat(column(cardId, "max_health_point")).as("上限按职业等级项重算").isEqualTo(48);
        assertThat(column(cardId, "health_point")).as("当前值不补满").isEqualTo(43);
        assertThat(column(cardId, "max_spirit_point")).isEqualTo(28);
        assertThat(column(cardId, "spirit_point")).isEqualTo(23);
        assertThat(column(cardId, "action_point")).as("只改职业等级不动行动点当前值").isEqualTo(1);
        // 视图行动点上限按新职业等级推导：floor(3/10) + floor(10/10) + 1 = 2
        assertThat(body.get("actionPointCap")).isEqualTo(2);
        assertThat(body.get("actionPoint")).as("当前值仍是建卡写的 1").isEqualTo(1);
    }

    // ==================== 无职业：清空 professionId 时职业等级置 NULL ====================

    /**
     * 清空职业（请求传空串）→ `profession_id` **落 NULL**、`profession_level` 一并置 NULL，
     * 且生命 / 精神上限按「无职业」重算（职业等级项归 0）。
     *
     * <p>批次 100（2026-11-15）：「落 NULL 而不是空串」与「改职业也是上限公式输入」这两条
     * 是本批新钉的口径——前端「无职业」选项现在真的会保存，所以这两条必须由测试守住。
     */
    @Test
    void clearingProfessionAlsoClearsProfessionLevel() {
        String admin = createUserAndLogin("it_b95_clradm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b95_clr_" + suffix);
        String professionId = createProfession(admin, "清空职业");
        String cardId = createNpc(shop, "清空职业卡", body(
                "professionId", professionId,
                "level", 3, "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0));

        // 职业等级 4 → 职业等级项 floor(4/2) = 2：生命 4×10 + 3 + 2 = 45、精神 2×10 + 3 + 2 = 25
        editOk(shop, cardId, body("professionLevel", 4));
        assertThat(column(cardId, "profession_level")).isEqualTo(4);
        assertThat(column(cardId, "max_health_point")).as("含职业等级项 2").isEqualTo(45);
        assertThat(column(cardId, "max_spirit_point")).as("含职业等级项 2").isEqualTo(25);

        // 清空 professionId（空串 = 无职业）→ profession_id 落 NULL、profession_level 一并置 NULL
        editOk(shop, cardId, body("professionId", ""));

        assertThat(textColumn(cardId, "profession_id")).as("无职业落 NULL，不落空串").isNull();
        assertThat(column(cardId, "profession_level")).as("无职业 → 职业等级置 NULL").isNull();
        // 上限按「无职业」重算（职业等级项归 0）：45 − 2 = 43、25 − 2 = 23
        assertThat(column(cardId, "max_health_point")).as("清空职业后上限去掉职业等级项").isEqualTo(43);
        assertThat(column(cardId, "max_spirit_point")).as("清空职业后上限去掉职业等级项").isEqualTo(23);
        assertThat(column(cardId, "health_point")).as("当前值不补满 / 不夹取").isEqualTo(43);
    }

    /**
     * 只改职业（不传数值）：换到另一个职业后生命 / 精神上限**仍按公式重算**（种族族值不变、
     * 职业等级项按现有职业等级），当前值不动。
     *
     * <p>为什么这条要单独钉：改职业不是数值编辑，但它是上限公式的输入变化。若重算只挂在
     * 「numeric 非空」上，界面会表现为「换了职业上限纹丝不动」。
     */
    @Test
    void professionChangeAloneRecomputesCaps() {
        String admin = createUserAndLogin("it_b100_pradm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b100_prof_" + suffix);
        String professionA = createProfession(admin, "换职业A");
        String professionB = createProfession(admin, "换职业B");
        String cardId = createNpc(shop, "换职业卡", body(
                "professionId", professionA,
                "level", 3, "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0));

        // 职业等级 6 → 职业等级项 floor(6/2) = 3：生命 43 + 3 = 46、精神 23 + 3 = 26
        editOk(shop, cardId, body("professionLevel", 6));
        assertThat(column(cardId, "max_health_point")).isEqualTo(46);

        // 只换职业：职业等级不动（仍是 6）→ 上限仍是 46 / 26；关键是**真的走了一遍重算**，
        // 而不是把旧值留在库里（下面把上限列改成脏值来证明重算确实发生）。
        jdbc.update("update public.t_character set max_health_point = 999, max_spirit_point = 888"
                + " where character_id = ?", cardId);
        editOk(shop, cardId, body("professionId", professionB));

        assertThat(textColumn(cardId, "profession_id")).isEqualTo(professionB);
        assertThat(column(cardId, "profession_level")).as("换职业不动职业等级").isEqualTo(6);
        assertThat(column(cardId, "max_health_point")).as("换职业触发重算（覆盖脏值 999）").isEqualTo(46);
        assertThat(column(cardId, "max_spirit_point")).as("换职业触发重算（覆盖脏值 888）").isEqualTo(26);
    }

    /**
     * 同一请求里「改成有职业 + 填职业等级」一次成立（批次 100 前端口径：职业与等级同一个保存按钮）。
     *
     * <p>判据顺序的关键点：服务端按**本次请求**的 `professionId` 判「无职业不能给职业等级」，
     * 所以从无职业 → 有职业 + 等级必须在同一个请求里通过，不能要求先存职业再存等级。
     */
    @Test
    void setProfessionAndLevelInOneRequestFromNoProfession() {
        String admin = createUserAndLogin("it_b100_oneadm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b100_one_" + suffix);
        String professionId = createProfession(admin, "一次设职业");
        String cardId = createNpc(shop, "一次设职业卡", body(
                "level", 3, "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0));
        assertThat(textColumn(cardId, "profession_id")).isNull();

        Map<String, Object> body = editOk(shop, cardId, body(
                "professionId", professionId, "professionLevel", 2));

        assertThat(body.get("professionId")).isEqualTo(professionId);
        assertThat(body.get("professionLevel")).isEqualTo(2);
        // 职业等级项 floor(2/2) = 1：生命 43 + 1 = 44、精神 23 + 1 = 24
        assertThat(column(cardId, "max_health_point")).as("同一请求的等级项参与重算").isEqualTo(44);
        assertThat(column(cardId, "max_spirit_point")).isEqualTo(24);
    }

    // ==================== 玩家卡仍不收数值（§88.1 效力边界） ====================

    @Test
    void playerCardUpdateStillIgnoresNumericFields() {
        String player = createUserAndLogin("it_b95_player_" + suffix, Roles.PLAYER);
        ResponseEntity<Map> created = post("/api/characters", body(
                "characterName", "玩家卡_" + suffix, "gender", "M", "raceId", fixtureRaceId(),
                "strength", 3, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1), player);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);
        String cardId = data(created).get("characterId").toString();

        ResponseEntity<Map> resp = put("/api/characters/" + cardId, body(
                "level", 99, "professionLevel", 9,
                "strength", 99, "constitution", 99, "spirit", 99, "agility", 99, "charm", 99), player);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> view = data(resp);
        assertThat(view.get("level")).as("玩家卡等级仍固定 1（请求 99 被忽略）").isEqualTo(1);
        assertThat(view.get("strength")).as("玩家卡属性不受改卡请求影响").isEqualTo(3);
        assertThat(view.get("constitution")).isEqualTo(2);
        assertThat(column(cardId, "level")).isEqualTo(1);
        assertThat(column(cardId, "strength")).isEqualTo(3);
    }

    // ==================== 整笔不写：数值非法时身份类字段也不落库 ====================

    @Test
    void invalidNumericEditWritesNothingIncludingIdentityFields() {
        String shop = createShopAndLogin("it_b95_atomic_" + suffix);
        String cardId = createNpc(shop, "整笔不写卡", body(
                "level", 3, "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0));

        // 身份字段合法（改名）+ 数值只给一部分 → 40000；改名也不能生效
        editError(shop, cardId,
                body("characterName", "新名字", "strength", 3, "constitution", 5),
                ErrorCode.PARAM_INVALID);

        Map<String, Object> view = getNpc(shop, cardId);
        assertThat(view.get("characterName")).as("被拒的请求不许改身份类字段").isEqualTo("整笔不写卡_" + suffix);
        assertThat(view.get("level")).isEqualTo(3);
        assertThat(column(cardId, "strength")).isEqualTo(2);
        assertThat(column(cardId, "constitution")).isEqualTo(4);
    }

    // ==================== 身份类字段行为不变 ====================

    /** 只改身份类字段时数值与派生一个都不变（与批次 95 之前的「只改非空项」一字不变）。 */
    @Test
    void identityOnlyUpdateLeavesNumbersUntouched() {
        String shop = createShopAndLogin("it_b95_idonly_" + suffix);
        String cardId = createNpc(shop, "身份改卡", body(
                "level", 3, "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0));
        Map<String, Object> before = getNpc(shop, cardId);

        Map<String, Object> after = editOk(shop, cardId, body("characterName", "改过的名字"));

        assertThat(after.get("characterName")).isEqualTo("改过的名字");
        for (String field : new String[]{"level", "professionLevel", "exp", "professionExp",
                "strength", "constitution", "spirit", "agility", "charm",
                "healthPoint", "maxHealthPoint", "spiritPoint", "maxSpiritPoint",
                "staminaPoint", "maxStaminaPoint", "attrCap", "expToNextLevel",
                "professionExpToNextLevel", "actionPoint", "actionPointCap", "maxProfessionPoint",
                // 批次 106 / 契约 §98.1-a：末尾追加 2 项（身份类改动同样不影响它们）
                "attrPoint", "roleLevelUpAvailable"}) {
            assertThat(after.get(field)).as("身份类改动不影响 %s", field)
                    .isEqualTo(before.get(field));
        }
        assertThat(column(cardId, "attr_point")).as("身份类改动不动建卡结转的 10 点（批次 107）").isEqualTo(10);
    }

    // ==================== 辅助 ====================

    /** 建一张 NPC 卡（身份类必填项由这里补齐），返回 `characterId`。 */
    private String createNpc(String shopToken, String name, Map<String, Object> numbers) {
        Map<String, Object> request = new HashMap<>(numbers);
        request.putIfAbsent("characterName", name + "_" + suffix);
        request.putIfAbsent("gender", "M");
        request.putIfAbsent("raceId", fixtureRaceId());
        ResponseEntity<Map> resp = post("/api/npc-characters", request, shopToken);
        assertThat(resp.getStatusCode()).as("建卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("characterId").toString();
    }

    /** 改卡成功：返回响应 `data`。 */
    private Map<String, Object> editOk(String shopToken, String cardId, Map<String, Object> patch) {
        ResponseEntity<Map> resp = put("/api/npc-characters/" + cardId, patch, shopToken);
        assertThat(resp.getStatusCode()).as("改卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    /** 改卡被拒：断言 `400` + 指定错误码，返回错误响应体（用于断言 message）。 */
    private Map<String, Object> editError(String shopToken, String cardId,
                                          Map<String, Object> patch, ErrorCode expectedCode) {
        ResponseEntity<Map> resp = put("/api/npc-characters/" + cardId, patch, shopToken);
        assertThat(resp.getStatusCode()).as("应当被拒：%s", resp.getBody()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(expectedCode.code());
        return resp.getBody();
    }

    private Map<String, Object> getNpc(String shopToken, String cardId) {
        ResponseEntity<Map> resp = get("/api/npc-characters/" + cardId, shopToken);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    /** 读 `T_CHARACTER` 的一个**数值列**（绕开视图，钉「真的落库 / 真的没动」）。 */
    private Integer column(String characterId, String columnName) {
        return jdbc.queryForObject(
                "select " + columnName + " from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    /** 读 `T_CHARACTER` 的一个**文本列**。 */
    private String textColumn(String characterId, String columnName) {
        return jdbc.queryForObject(
                "select " + columnName + " from public.t_character where character_id = ?",
                String.class, characterId);
    }

    /** 管理员建一条职业定义（走真实端点）。 */
    private String createProfession(String adminToken, String name) {
        ResponseEntity<Map> resp = post("/api/professions",
                Map.of("professionName", name + "_" + suffix), adminToken);
        assertThat(resp.getStatusCode()).as("建职业应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("professionId").toString();
    }

    /** 可变 body：`Map.of` 不收 null，而「不传某个可选字段」正是这里要表达的东西。 */
    private Map<String, Object> body(Object... keyValues) {
        Map<String, Object> body = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            if (keyValues[i + 1] != null) {
                body.put((String) keyValues[i], keyValues[i + 1]);
            }
        }
        return body;
    }
}
