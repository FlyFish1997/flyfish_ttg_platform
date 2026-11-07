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
 * NPC 建卡的数值字段（契约 §25.2 / §25.3 / §25.4）。
 *
 * 判据编号对应 `.probe/BATCH17-KICKOFF.md` §6：
 * B1（写数值 + 派生上限）、B2（旧请求全 null）、B3（只给一部分 → 40000）、
 * B4（属性为负 → 40000）、B5（合计 ≠ 10 → 40010）、B6（低于种族值 → 40010）、
 * B7（只给等级）、
 * B13（玩家卡**不给数值**时 17 字段仍全 null——§28.2 起玩家卡也能带数值，
 * 这条守的是「旧请求行为一字不变」的那一侧；玩家卡带数值见 {@link PlayerCharacterNumericFlowTest}）。
 *
 * 「无种族行按 0 读」由 B1 覆盖：那个用例的种族**只存在于 `T_RACE`、没有 `T_RACE_ATTR` 行**，
 * 所以五项种族值全是 0，属性合计正好 10。PUT 之后建卡生效见 {@link RaceAttrFlowTest#raceValuesTakeEffectOnNpcCreation}。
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

        // §25.3：三种上限由属性推导，当前值 = 上限
        assertThat(body.get("maxHealthPoint")).as("生命上限 = 体质").isEqualTo(4);
        assertThat(body.get("healthPoint")).as("当前生命值 = 上限").isEqualTo(4);
        assertThat(body.get("maxSpiritPoint")).as("精神上限 = 精神").isEqualTo(2);
        assertThat(body.get("spiritPoint")).isEqualTo(2);
        assertThat(body.get("maxStaminaPoint")).as("体力上限 = 等级×2 + 敏捷").isEqualTo(3 * 2 + 2);
        assertThat(body.get("staminaPoint")).isEqualTo(3 * 2 + 2);

        // 本批不开放的五项保持 NULL（§4.5 第 5 条）
        assertThat(body.get("professionLevel")).isNull();
        assertThat(body.get("exp")).isNull();
        assertThat(body.get("professionExp")).isNull();
        assertThat(body.get("mindPoint")).isNull();
        assertThat(body.get("professionPoint")).isNull();
    }

    /** §25.3：等级未填时按 **1** 读（与战斗同一条读法），而不是按 0。 */
    @Test
    void missingLevelIsReadAsOneInStaminaFormula() {
        String shop = createShopAndLogin("it_num_lv0_" + suffix);

        ResponseEntity<Map> resp = post("/api/npc-characters", Map.of(
                "characterName", "未填等级",
                "gender", "M", "raceId", seedRace(),
                "strength", 2, "constitution", 2, "spirit", 2, "agility", 4, "charm", 0), shop);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("level")).as("未填 → NULL，不写 1").isNull();
        assertThat(body.get("maxStaminaPoint")).as("等级按 1 读：1×2 + 敏捷 4").isEqualTo(6);
        assertThat(body.get("staminaPoint")).isEqualTo(6);
    }

    // ---------- B2：旧请求行为一字不变 ----------

    @Test
    void oldRequestWithoutNumbersKeepsAllSeventeenNull() {
        String shop = createShopAndLogin("it_num_b2_" + suffix);

        // 此前 raceId / gender 必填，但数值六项仍然可以一个都不给
        ResponseEntity<Map> resp = post("/api/npc-characters",
                Map.of("characterName", "只有身份字段",
                        "gender", "M", "raceId", seedRace()), shop);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body).containsKeys(NUMERIC_FIELDS.toArray(String[]::new));
        assertAllNull(body);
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

    @Test
    void allocationMustBeExactlyTenPoints() {
        String shop = createShopAndLogin("it_num_b5_" + suffix);

        // 多 1 点（11）
        ResponseEntity<Map> more = post("/api/npc-characters", Map.of(
                "characterName", "多给一点",
                "gender", "M", "raceId", seedRace(),
                "strength", 3, "constitution", 3, "spirit", 3, "agility", 2, "charm", 0), shop);
        assertThat(more.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(more.getBody().get("code")).isEqualTo(ErrorCode.ATTRIBUTE_ALLOCATION_INVALID.code());

        // 少 1 点（9）——同一个错误码的另一侧
        ResponseEntity<Map> less = post("/api/npc-characters", Map.of(
                "characterName", "少给一点",
                "gender", "M", "raceId", seedRace(),
                "strength", 2, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1), shop);
        assertThat(less.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(less.getBody().get("code")).isEqualTo(ErrorCode.ATTRIBUTE_ALLOCATION_INVALID.code());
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
        // 文案必须点到「种族值」：否则「合计 ≠ 10」也返回同一个码，这条判据就分不清两支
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
        // 上限与当前值不写（缺属性不猜，§25.2 第 7 条）
        assertThat(body.get("maxHealthPoint")).isNull();
        assertThat(body.get("healthPoint")).isNull();
        assertThat(body.get("maxSpiritPoint")).isNull();
        assertThat(body.get("spiritPoint")).isNull();
        assertThat(body.get("maxStaminaPoint")).isNull();
        assertThat(body.get("staminaPoint")).isNull();
    }

    // ---------- 客户端不得提交派生值（§25.2 末段）----------

    /**
     * 上限与当前值由服务端推导（§25.3），请求里塞 `max_*` / `healthPoint` 也**不会被读取**。
     *
     * 这条与「未知字段被静默忽略」不是一回事：它钉的是"即使字段名对上了，也没有这条读路径"。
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
        assertThat(body.get("maxHealthPoint")).as("按体质 3 推导，不是请求里的 999").isEqualTo(3);
        assertThat(body.get("healthPoint")).isEqualTo(3);
        assertThat(body.get("maxSpiritPoint")).isEqualTo(2);
        assertThat(body.get("spiritPoint")).isEqualTo(2);
        assertThat(body.get("maxStaminaPoint")).as("2×2 + 敏捷 3 = 7").isEqualTo(7);
        assertThat(body.get("staminaPoint")).isEqualTo(7);
    }

    /** 改卡接口**不收**数值字段（§25.9）：请求里塞了也改不动库里的值。 */
    @Test
    void updateEndpointDoesNotAcceptNumericFields() {
        String shop = createShopAndLogin("it_num_upd_" + suffix);
        ResponseEntity<Map> created = post("/api/npc-characters", Map.of(
                "characterName", "改名前的数值卡",
                "gender", "M", "raceId", seedRace(),
                "level", 2,
                "strength", 2, "constitution", 3, "spirit", 2, "agility", 3, "charm", 0), shop);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);
        String cardId = data(created).get("characterId").toString();

        ResponseEntity<Map> resp = put("/api/npc-characters/" + cardId, Map.of(
                "characterName", "改名后",
                "level", 99, "strength", 99, "constitution", 99,
                "maxHealthPoint", 999, "healthPoint", 1), shop);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("characterName")).isEqualTo("改名后");
        assertThat(body.get("level")).as("改卡不动等级").isEqualTo(2);
        assertThat(body.get("strength")).isEqualTo(2);
        assertThat(body.get("constitution")).isEqualTo(3);
        assertThat(body.get("maxHealthPoint")).isEqualTo(3);
        assertThat(body.get("healthPoint")).isEqualTo(3);
    }

    // ---------- B13：玩家卡建卡不给数值时：只写等级 1，其余 16 项仍 null（批次 83 / 契约 §80.1 R2） ----------

    /**
     * 玩家卡建卡的「不给数值」侧（**批次 83 / D104 起口径变更**）：
     * 服务端强制 `level = 1`、`profession_id = null`；其它 16 项仍全 `null`（既有的「没给就不写」对它们照旧）。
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
            assertThat(body.get(field)).as("%s 未给数值时应为 null", field).isNull();
        }
    }

    // ---------- 辅助 ----------

    /** NPC 建卡不给数值时 17 项仍全 `null`（玩家卡那一侧已改为「等级固定 1」，故只服务 NPC 用例）。 */
    private void assertAllNull(Map<String, Object> body) {
        for (String field : NUMERIC_FIELDS) {
            assertThat(body.get(field)).as("%s 应为 null", field).isNull();
        }
    }

    private String seedRace() {
        return fixtureRaceId();
    }
}
