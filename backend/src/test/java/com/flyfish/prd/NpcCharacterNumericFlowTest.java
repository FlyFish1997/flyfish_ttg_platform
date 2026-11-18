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
 * NPC 建卡的数值字段（契约 §25.2 / §25.3 / §25.4；视图空值按 0 见批次 95 / §88.2）。
 *
 * 判据编号对应 `.probe/BATCH17-KICKOFF.md` §6：
 * B1（写数值 + 派生上限）、B2（旧请求：列不写、视图 17 项按 0）、B3（只给一部分 → 40000）、
 * B4（属性为负 → 40000）、B5（**超额** → 40010、不足 → 收；批次 97 改口径）、B6（低于种族值 → 40010）、
 * B7（只给等级：列不写、视图派生按 0）、
 * B13（玩家卡**不给数值**时只写等级 1、其余视图按 0——§28.2 起玩家卡也能带数值，
 * 这条守的是「旧请求行为一字不变」的那一侧；玩家卡带数值见 {@link PlayerCharacterNumericFlowTest}）。
 *
 * 「无种族行按 0 读」由 B1 覆盖：那个用例的种族**只存在于 `T_RACE`、没有 `T_RACE_ATTR` 行**，
 * 所以五项种族值全是 0，属性合计正好 10。PUT 之后建卡生效见 {@link RaceAttrFlowTest#raceValuesTakeEffectOnNpcCreation}。
 * 改卡端点的数值编辑（校验 1..8 / 派生重算 / attr_point）见 {@link NpcNumericEditFlowTest}。
 */
class NpcCharacterNumericFlowTest extends AbstractApiTest {

    /** 契约 §25.4 的数值 17 项——顺序与视图一致。 */
    private static final List<String> NUMERIC_FIELDS = List.of(
            "level", "professionLevel", "exp", "professionExp",
            "strength", "constitution", "spirit", "agility", "charm",
            "healthPoint", "maxHealthPoint", "spiritPoint", "maxSpiritPoint",
            "staminaPoint", "maxStaminaPoint", "mindPoint", "professionPoint");

    // ---------- B1：数值写入 + 派生上限 / 当前值 ----------

    @Test
    void numbersAreWrittenAndLimitsAreDerived() {
        String shop = createShopAndLogin("it_num_b1_" + suffix);
        // 该种族在 T_RACE_ATTR 里没有行 → 种族值按 0 读（§4.5 第 1 条）
        String raceId = seedRace();

        ResponseEntity<Map> resp = post("/api/npc-characters", Map.of(
                "characterName", "带数值的 NPC",
                "gender", "M",
                "raceId", raceId,
                "level", 3,
                "strength", 2,
                "constitution", 4,
                "spirit", 2,
                "agility", 2,
                "charm", 0), shop);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);

        assertThat(body).containsKeys(NUMERIC_FIELDS.toArray(String[]::new));
        assertThat(body.get("level")).isEqualTo(3);
        assertThat(body.get("strength")).isEqualTo(2);
        assertThat(body.get("constitution")).isEqualTo(4);
        assertThat(body.get("spirit")).isEqualTo(2);
        assertThat(body.get("agility")).isEqualTo(2);
        assertThat(body.get("charm")).isEqualTo(0);

        // §25.3 / 批次 96 契约 §89：生命 / 精神上限按新公式推导，当前值 = 上限。
        // 夹具种族没有 T_RACE_ATTR 行 → 种族族值 0；新卡无天赋 / 技能 / 物品 → 常驻修正 0。
        assertThat(body.get("maxHealthPoint")).as("生命上限 = 体质 4×10 + 等级 3").isEqualTo(43);
        assertThat(body.get("healthPoint")).as("当前生命值 = 上限").isEqualTo(43);
        assertThat(body.get("maxSpiritPoint")).as("精神上限 = 精神 2×10 + 等级 3").isEqualTo(23);
        assertThat(body.get("spiritPoint")).isEqualTo(23);
        assertThat(body.get("maxStaminaPoint")).as("体力上限 = 等级×2 + 敏捷").isEqualTo(3 * 2 + 2);
        assertThat(body.get("staminaPoint")).isEqualTo(3 * 2 + 2);

        // 本批不开放的五项读出 NULL 按 0（批次 95 / 契约 §88.2 第 1 条；列仍保持 NULL）
        assertThat(body.get("professionLevel")).isEqualTo(0);
        assertThat(body.get("exp")).isEqualTo(0);
        assertThat(body.get("professionExp")).isEqualTo(0);
        assertThat(body.get("mindPoint")).isEqualTo(0);
        assertThat(body.get("professionPoint")).isEqualTo(0);
        // 派生 3 项同样按 0 读（等级 3 → attrCap 30 / 到下一级 300）
        assertThat(body.get("attrCap")).as("等级 3 × 10").isEqualTo(30);
        assertThat(body.get("expToNextLevel")).as("100 × 等级 3").isEqualTo(300);
        assertThat(body.get("professionExpToNextLevel")).as("无职业 → 0").isEqualTo(0);
    }

    /**
     * 等级未填：**建卡派生公式与读侧同一读法，都按 0**（批次 95 / 契约 §88.2 第 3 条；
     * Lead 2026-11-11 裁定建卡也按 0，避免「落点列当前值 > 读侧推导上限」）——所以
     * 落点列与视图都是 `0×2 + 敏捷 4 = 4`。
     */
    @Test
    void missingLevelIsReadAsZeroInCreateFormulaToo() {
        String shop = createShopAndLogin("it_num_lv0_" + suffix);

        ResponseEntity<Map> resp = post("/api/npc-characters", Map.of(
                "characterName", "未填等级",
                "gender", "M", "raceId", seedRace(),
                "strength", 2, "constitution", 2, "spirit", 2, "agility", 4, "charm", 0), shop);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("level")).as("未填 → 列 NULL，视图按 0 读（不写 1）").isEqualTo(0);
        assertThat(body.get("maxStaminaPoint")).as("建卡/读侧等级均按 0：0×2 + 敏捷 4").isEqualTo(4);
        assertThat(body.get("staminaPoint")).as("落点列与上限一致").isEqualTo(4);
        assertThat(body.get("attrCap")).as("等级 0 → 属性上限 0").isEqualTo(0);
        assertThat(body.get("expToNextLevel")).isEqualTo(0);
        // 落点列本身：等级 NULL、体力两列按 0×2+4 写入（不再是 1×2+4 = 6）
        String cardId = body.get("characterId").toString();
        assertThat(column(cardId, "level")).isNull();
        assertThat(column(cardId, "max_stamina_point")).isEqualTo(4);
        assertThat(column(cardId, "stamina_point")).isEqualTo(4);
        assertThat(column(cardId, "action_point")).isEqualTo(1);
    }

    // ---------- B2：旧请求行为（数值列仍不写，视图按 0 读） ----------

    @Test
    void oldRequestWithoutNumbersReadsAllNumbersAsZero() {
        String shop = createShopAndLogin("it_num_b2_" + suffix);

        // 此前 raceId / gender 必填，但数值六项仍然可以一个都不给
        ResponseEntity<Map> resp = post("/api/npc-characters",
                Map.of("characterName", "只有身份字段",
                        "gender", "M", "raceId", seedRace()), shop);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body).containsKeys(NUMERIC_FIELDS.toArray(String[]::new));
        // §88.2：视图 18 个数值字段读出 NULL 一律按 0（这一支等级 / 体力上限也全 0）
        assertAllZero(body);
        assertThat(body.get("attrCap")).isEqualTo(0);
        assertThat(body.get("expToNextLevel")).isEqualTo(0);
        assertThat(body.get("professionExpToNextLevel")).isEqualTo(0);
        // 但**列**仍是 NULL（「没给就不写」，§88.2 第 7 条）：抽两个代表列钉住
        String cardId = body.get("characterId").toString();
        assertThat(column(cardId, "level")).as("列仍 NULL").isNull();
        assertThat(column(cardId, "stamina_point")).as("列仍 NULL").isNull();
    }

    // ---------- B3 / B4 / B5：参数校验 ----------

    @Test
    void partialAttributesAreRejected() {
        String shop = createShopAndLogin("it_num_b3_" + suffix);

        ResponseEntity<Map> resp = post("/api/npc-characters", Map.of(
                "characterName", "只给两项",
                "gender", "M", "raceId", seedRace(),
                "strength", 5, "constitution", 5), shop);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    @Test
    void negativeAttributeIsRejected() {
        String shop = createShopAndLogin("it_num_b4_" + suffix);

        ResponseEntity<Map> resp = post("/api/npc-characters", Map.of(
                "characterName", "负属性",
                "gender", "M", "raceId", seedRace(),
                "strength", -1, "constitution", 11, "spirit", 0, "agility", 0, "charm", 0), shop);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    /** §25.2 第 1 条：等级为负 → 40000（与「属性为负」是两个不同的判据）。 */
    @Test
    void negativeLevelIsRejected() {
        String shop = createShopAndLogin("it_num_lvneg_" + suffix);

        ResponseEntity<Map> resp = post("/api/npc-characters",
                Map.of("characterName", "负等级", "gender", "M", "raceId", seedRace(),
                        "level", -1), shop);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    /**
     * B5（**批次 97 按契约 §90.1 第 7 条改造**）：属性分配**超额被拒、不足被收**。
     *
     * <p>旧口径是「`Σ(属性 − 种族值) ≠ 10` → `40010`」，所以**少 1 点也拒**；批次 97 起额度 =
     * `10 + 5 × max(0, 等级 − 1)`（等级空按 0 → 额度 10），后端**只拦超过**
     * （业务规则 §42 R2「前端严格 / 后端宽松」）。于是：
     * <ul>
     *   <li>等级空、合计 **11** → 超额度 → `400/40010`（这一侧行为不变）；</li>
     *   <li>等级空、合计 **9** → 在额度内 → **200 收下**（这一侧是本批的口径变更）。</li>
     * </ul>
     *
     * <p>为什么保留这两条而不是删掉旧用例：它们仍然钉着同一件事的两半——额度上界的位置，
     * 以及「低于额度不再被拒」这条向后兼容承诺（演示种子 / 三张验收卡靠它不被拒，契约 §90.6 末条）。
     * 额度随等级放大的那一侧（等级 3 → 额度 20）见 {@code CreateNumericQuotaFlowTest}。
     */
    @Test
    void allocationOverQuotaIsRejectedButUnderQuotaIsAccepted() {
        String shop = createShopAndLogin("it_num_b5_" + suffix);

        // 等级未给 → 额度 10；多 1 点（11）→ 超额度，拒
        ResponseEntity<Map> more = post("/api/npc-characters", Map.of(
                "characterName", "多给一点",
                "gender", "M", "raceId", seedRace(),
                "strength", 3, "constitution", 3, "spirit", 3, "agility", 2, "charm", 0), shop);
        assertThat(more.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(more.getBody().get("code")).isEqualTo(ErrorCode.ATTRIBUTE_ALLOCATION_INVALID.code());
        // §90.2 新文案：同一码，语义从「必须合计 10」变成「超出额度」
        assertThat(String.valueOf(more.getBody().get("message"))).contains("超出额度");

        // 少 1 点（9）→ 在额度内，**收下**（§42 R2 后端宽松侧；旧口径会拒）
        ResponseEntity<Map> less = post("/api/npc-characters", Map.of(
                "characterName", "少给一点",
                "gender", "M", "raceId", seedRace(),
                "strength", 2, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1), shop);
        assertThat(less.getStatusCode()).as("少于额度不该被拒（§90.1 第 7 条 / §42 R2）：%s",
                less.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(less);
        assertThat(body.get("strength")).isEqualTo(2);
        assertThat(body.get("charm")).isEqualTo(1);
        // 批次 107（§99 / §51）：建卡结转剩余额度 —— 等级空按 0 → 额度 10，已分配 9 → attr_point = 1
        assertThat(column(body.get("characterId").toString(), "attr_point"))
                .as("建卡写 attr_point = 额度 10 − 已分配 9 = 1（批次 107）").isEqualTo(1);
    }

    // ---------- B6：低于种族值 ----------

    @Test
    void attributeBelowRaceValueIsRejected() {
        String admin = createUserAndLogin("it_num_b6adm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_num_b6_" + suffix);
        String raceId = seedRace();
        put("/api/race-attrs/" + raceId, Map.of("strength", 5), admin);

        // 力量 4 < 种族值 5，但**分配合计恰好 10**（(4−5) + 11 = 10）——这样只有第 4 条会拒绝；
        // 若第 4 条被摘掉，第 5 条不会顶上来（判据可判别：独立验证者 I2 指出旧形状 4/6 两只规则同时命中）
        ResponseEntity<Map> resp = post("/api/npc-characters", Map.of(
                "characterName", "低于种族值",
                "raceId", raceId, "gender", "M",
                "strength", 4, "constitution", 11, "spirit", 0, "agility", 0, "charm", 0), shop);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code"))
                .isEqualTo(ErrorCode.ATTRIBUTE_ALLOCATION_INVALID.code());
        // 文案必须点到「种族值」：否则「超额」也返回同一个码，这条判据就分不清两支
        assertThat(String.valueOf(resp.getBody().get("message"))).contains("种族值");
    }

    // ---------- B7：只给等级 ----------

    @Test
    void onlyLevelIsWrittenWhenNoAttributesAreGiven() {
        String shop = createShopAndLogin("it_num_b7_" + suffix);

        ResponseEntity<Map> resp = post("/api/npc-characters",
                Map.of("characterName", "只给等级", "gender", "M", "raceId", seedRace(),
                        "level", 7), shop);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("level")).isEqualTo(7);
        // 上限与当前值**列**不写（缺属性不猜，§25.2 第 7 条）——落点列仍 NULL
        String cardId = body.get("characterId").toString();
        assertThat(column(cardId, "max_health_point")).isNull();
        assertThat(column(cardId, "health_point")).isNull();
        assertThat(column(cardId, "max_spirit_point")).isNull();
        assertThat(column(cardId, "spirit_point")).isNull();
        assertThat(column(cardId, "max_stamina_point")).isNull();
        assertThat(column(cardId, "stamina_point")).isNull();
        // 视图按 §88.2 的读法：生命 / 精神空列 → 0；体力上限是推导值（等级 7×2 + 敏捷 0）
        assertThat(body.get("healthPoint")).isEqualTo(0);
        assertThat(body.get("maxHealthPoint")).isEqualTo(0);
        assertThat(body.get("spiritPoint")).isEqualTo(0);
        assertThat(body.get("maxSpiritPoint")).isEqualTo(0);
        assertThat(body.get("staminaPoint")).as("当前体力列空 → 0").isEqualTo(0);
        assertThat(body.get("maxStaminaPoint")).as("推导上限：7×2 + 0").isEqualTo(14);
        assertThat(body.get("attrCap")).as("等级 7 × 10").isEqualTo(70);
        assertThat(body.get("expToNextLevel")).as("100 × 等级 7").isEqualTo(700);
    }

    // ---------- 客户端不得提交派生值（§25.2 末段）----------

    /**
     * 上限与当前值由服务端推导（§25.3 / §88.1），请求里塞 `max_*` / `healthPoint` 也**不会被读取**。
     *
     * <p>批次 95 起改卡接口收数值（等级 / 职业等级 / 五项属性），但**仍不收**上限与资源当前值——
     * 这条钉的是"即使字段名对上了，也没有这条读路径"。
     */
    @Test
    void clientSubmittedLimitsAndCurrentValuesAreIgnored() {
        String shop = createShopAndLogin("it_num_forge_" + suffix);

        Map<String, Object> forged = new HashMap<>(Map.of(
                "characterName", "想自己填上限",
                "gender", "M", "raceId", seedRace(),
                "level", 2,
                "strength", 2, "constitution", 3, "spirit", 2, "agility", 3, "charm", 0));
        forged.put("maxHealthPoint", 999);
        forged.put("healthPoint", 999);
        forged.put("maxSpiritPoint", 999);
        forged.put("spiritPoint", 999);
        forged.put("maxStaminaPoint", 999);
        forged.put("staminaPoint", 999);

        ResponseEntity<Map> resp = post("/api/npc-characters", forged, shop);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        // 等级 2、体质 3、精神 2：生命上限 = 3×10 + 2 = 32、精神上限 = 2×10 + 2 = 22（批次 96 契约 §89）
        assertThat(body.get("maxHealthPoint")).as("按生命公式推导（体质 3×10 + 等级 2），不是请求里的 999").isEqualTo(32);
        assertThat(body.get("healthPoint")).isEqualTo(32);
        assertThat(body.get("maxSpiritPoint")).as("精神 2×10 + 等级 2").isEqualTo(22);
        assertThat(body.get("spiritPoint")).isEqualTo(22);
        assertThat(body.get("maxStaminaPoint")).as("2×2 + 敏捷 3 = 7").isEqualTo(7);
        assertThat(body.get("staminaPoint")).isEqualTo(7);
    }

    /**
     * 改卡里的数值编辑（批次 95 / 契约 §88.1）：合法数值**会**写入，但客户端提交的上限 / 当前值
     * 仍被忽略（由属性重算）。"不改数值的旧请求行为"由 {@link CharacterFlowTest} 覆盖。
     */
    @Test
    void updateNumericEditRecomputesLimitsAndIgnoresClientSubmittedOnes() {
        String shop = createShopAndLogin("it_num_upd_" + suffix);
        ResponseEntity<Map> created = post("/api/npc-characters", Map.of(
                "characterName", "改名前的数值卡",
                "gender", "M", "raceId", seedRace(),
                "level", 2,
                "strength", 2, "constitution", 3, "spirit", 2, "agility", 3, "charm", 0), shop);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);
        String cardId = data(created).get("characterId").toString();

        Map<String, Object> patch = new HashMap<>(Map.of(
                "characterName", "改名后",
                "level", 3,
                "strength", 3, "constitution", 4, "spirit", 3, "agility", 4, "charm", 1,
                "maxHealthPoint", 999, "healthPoint", 1));
        patch.put("maxStaminaPoint", 999);
        ResponseEntity<Map> resp = put("/api/npc-characters/" + cardId, patch, shop);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("characterName")).isEqualTo("改名后");
        assertThat(body.get("level")).as("数值编辑生效").isEqualTo(3);
        assertThat(body.get("strength")).isEqualTo(3);
        assertThat(body.get("constitution")).isEqualTo(4);
        // 上限按新公式重算并回满（批次 96 契约 §89）；请求里的 999 / 1 不被读取。
        // 等级 3、体质 4 → 生命上限 4×10 + 3 = 43；精神 3 → 3×10 + 3 = 33。
        assertThat(body.get("maxHealthPoint")).as("体质 4×10 + 等级 3，不是请求里的 999").isEqualTo(43);
        assertThat(body.get("healthPoint")).as("回满 = 43，不是请求里的 1").isEqualTo(43);
        assertThat(body.get("maxSpiritPoint")).as("精神 3×10 + 等级 3").isEqualTo(33);
        assertThat(body.get("spiritPoint")).isEqualTo(33);
        assertThat(body.get("maxStaminaPoint")).as("3×2 + 敏捷 4 = 10，不是 999").isEqualTo(10);
        assertThat(body.get("staminaPoint")).isEqualTo(10);
        assertThat(body.get("attrCap")).as("等级 3 × 10").isEqualTo(30);
    }

    // ---------- B13：玩家卡建卡不给数值时：只写等级 1，其余 16 项视图按 0（批次 83 / 契约 §80.1 R2 + §88.2） ----------

    /**
     * 玩家卡建卡的「不给数值」侧（**批次 83 / D104 起口径变更**）：
     * 服务端强制 `level = 1`、`profession_id = null`；其它 16 项**列**仍全 `null`（「没给就不写」照旧），
     * **视图读出按 0**（批次 95 / 契约 §88.2 第 1 条）。
     *
     * <p>唯一不是 0 的是体力上限：它是读侧推导值（等级 1×2 + 敏捷 0 = 2），不是空值字段。
     *
     * §28.2 起玩家卡建卡**也能带数值**（「给了就填」）；等级这一项已改为「恒 1、请求值忽略」，
     * 带数值的正面用例见 {@link PlayerCharacterNumericFlowTest}。
     */
    @Test
    void playerCharacterWritesOnlyLevelOneWhenNumbersMissing() {
        String player = createUserAndLogin("it_num_b13_" + suffix, Roles.PLAYER);

        ResponseEntity<Map> resp = post("/api/characters",
                Map.of("characterName", "玩家卡不给数值",
                        "gender", "M", "raceId", seedRace()), player);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("characterKind")).isEqualTo("PLAYER");
        assertThat(body.get("professionId")).as("玩家卡职业固定「无职业」= null").isNull();
        assertThat(body.get("level")).as("玩家卡等级固定 1（契约 §80.1 R2）").isEqualTo(1);
        for (String field : NUMERIC_FIELDS) {
            if ("level".equals(field)) {
                continue;
            }
            if ("maxStaminaPoint".equals(field)) {
                assertThat(body.get(field)).as("推导上限：等级 1×2 + 敏捷 0").isEqualTo(2);
                continue;
            }
            assertThat(body.get(field)).as("%s 未给数值时视图按 0 读", field).isEqualTo(0);
        }
    }

    // ---------- 辅助 ----------

    /** 视图 17 个数值项读出全 0（§88.2 第 1 条）。 */
    private void assertAllZero(Map<String, Object> body) {
        for (String field : NUMERIC_FIELDS) {
            assertThat(body.get(field)).as("%s 应按 0 读", field).isEqualTo(0);
        }
    }

    /** 读 `T_CHARACTER` 的一个数值列（绕开视图，验证「没给就不写」与落点列真值）。 */
    private Integer column(String characterId, String columnName) {
        return jdbc.queryForObject(
                "select " + columnName + " from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private String seedRace() {
        return fixtureRaceId();
    }
}
