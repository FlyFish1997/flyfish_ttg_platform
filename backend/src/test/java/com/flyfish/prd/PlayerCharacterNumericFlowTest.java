package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 玩家卡建卡的数值字段（契约 §28.2 / §25.2 / §25.3 / §25.4，批次 21 D35）。
 *
 * 口径与 NPC 建卡**完全一致**：字段名、校验顺序（`40000` / `40010`）、派生值公式都一样，
 * 因为两侧走的是**同一个** {@code CharacterService.applyNumbers}。所以这里不重复抄 NPC 的每条边界，
 * 只钉「玩家卡这条端点路径确实走到了那份共用校验」，并补两条反向用例：
 *
 * ① 合法数值 → 五属性 + 派生上限/当前值**落库且回显**；
 * ② 属性低于种族值 → `40010`；③ Σ(属性−种族值) ≠ 10 → `40010`；
 * ④ 五项只给一部分 → `40000`；⑤ 等级为负 → `40000`；
 * ⑥ **不给数值** → 17 项全 `null`（向后兼容，反向用例）；
 * ⑦ **PUT 带数值仍不写**（反向用例）。
 *
 * 数据隔离沿用 {@link AbstractApiTest#suffix}：`T_RACE` 没有种子数据，本类自己插种族定义行；
 * 所有子类共用一个库，所以只断言"我造的这张卡"，不断言"库里只有我造的数据"。
 */
class PlayerCharacterNumericFlowTest extends AbstractApiTest {

    /** 契约 §25.4 的数值 17 项——顺序与视图一致。 */
    private static final List<String> NUMERIC_FIELDS = List.of(
            "level", "professionLevel", "exp", "professionExp",
            "strength", "constitution", "spirit", "agility", "charm",
            "healthPoint", "maxHealthPoint", "spiritPoint", "maxSpiritPoint",
            "staminaPoint", "maxStaminaPoint", "mindPoint", "professionPoint");

    // ---------- ①：数值写入 + 派生上限 / 当前值 ----------

    @Test
    void numbersAreWrittenAndLimitsAreDerived() {
        String player = createUserAndLogin("it_pn_write_" + suffix, Roles.PLAYER);
        // 该种族在 T_RACE_ATTR 里没有行 → 种族值按 0 读（§4.5 第 1 条），五项合计正好 10
        String raceId = seedRace();

        ResponseEntity<Map> resp = post("/api/characters", Map.of(
                "characterName", "带数值的玩家卡",
                "gender", "M",
                "raceId", raceId,
                "level", 3,
                "strength", 2,
                "constitution", 4,
                "spirit", 2,
                "agility", 2,
                "charm", 0), player);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("characterKind")).as("这个前缀恒 PLAYER").isEqualTo("PLAYER");
        assertThat(body).containsKeys(NUMERIC_FIELDS.toArray(String[]::new));

        // 等级与五属性原样回显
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

        // **落库**检查：不是只在响应对象上填了值（§25.3 写的是 T_CHARACTER 的列）
        String cardId = body.get("characterId").toString();
        assertThat(column(cardId, "level")).as("等级落库").isEqualTo(3);
        assertThat(column(cardId, "strength")).isEqualTo(2);
        assertThat(column(cardId, "constitution")).isEqualTo(4);
        assertThat(column(cardId, "spirit")).isEqualTo(2);
        assertThat(column(cardId, "agility")).isEqualTo(2);
        assertThat(column(cardId, "charm")).isEqualTo(0);
        assertThat(column(cardId, "max_health_point")).isEqualTo(4);
        assertThat(column(cardId, "health_point")).as("当前值初始化为上限").isEqualTo(4);
        assertThat(column(cardId, "max_spirit_point")).isEqualTo(2);
        assertThat(column(cardId, "spirit_point")).isEqualTo(2);
        assertThat(column(cardId, "max_stamina_point")).isEqualTo(3 * 2 + 2);
        assertThat(column(cardId, "stamina_point")).isEqualTo(3 * 2 + 2);
    }

    // ---------- ②：低于种族值 ----------

    @Test
    void attributeBelowRaceValueIsRejected() {
        String admin = createUserAndLogin("it_pn_b6adm_" + suffix, Roles.ADMIN);
        String player = createUserAndLogin("it_pn_b6_" + suffix, Roles.PLAYER);
        String raceId = seedRace();
        put("/api/race-attrs/" + raceId, Map.of("strength", 5), admin);

        // 力量 4 < 种族值 5，但**分配合计恰好 10**（(4−5) + 11 = 10）——这样只有第 4 条会拒绝；
        // 若第 4 条被摘掉，第 5 条不会顶上来（判据可判别）
        ResponseEntity<Map> resp = post("/api/characters", Map.of(
                "characterName", "低于种族值",
                "raceId", raceId, "gender", "M",
                "strength", 4, "constitution", 11, "spirit", 0, "agility", 0, "charm", 0), player);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code"))
                .isEqualTo(ErrorCode.ATTRIBUTE_ALLOCATION_INVALID.code());
        // 文案必须点到「种族值」：否则与「合计 ≠ 10」同码，这条判据就分不清两支
        assertThat(String.valueOf(resp.getBody().get("message"))).contains("种族值");
    }

    // ---------- ③：合计必须正好 10 点 ----------

    @Test
    void allocationMustBeExactlyTenPoints() {
        String player = createUserAndLogin("it_pn_b5_" + suffix, Roles.PLAYER);
        // 种族无 T_RACE_ATTR 行 → 五项种族值按 0 读，所以属性合计就是分配合计
        String raceId = seedRace();

        // 多 1 点（11）
        ResponseEntity<Map> more = post("/api/characters", Map.of(
                "characterName", "多给一点",
                "raceId", raceId, "gender", "M",
                "strength", 3, "constitution", 3, "spirit", 3, "agility", 2, "charm", 0), player);
        assertThat(more.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(more.getBody().get("code")).isEqualTo(ErrorCode.ATTRIBUTE_ALLOCATION_INVALID.code());

        // 少 1 点（9）——同一个错误码的另一侧
        ResponseEntity<Map> less = post("/api/characters", Map.of(
                "characterName", "少给一点",
                "raceId", raceId, "gender", "M",
                "strength", 2, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1), player);
        assertThat(less.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(less.getBody().get("code")).isEqualTo(ErrorCode.ATTRIBUTE_ALLOCATION_INVALID.code());

        // 两次都被拒 → 没有偷偷建出卡（拒绝发生在落库之前）
        assertThat(countCards(userIdOf(player))).as("被拒的建卡请求不该留下卡").isZero();
    }

    // ---------- ④ / ⑤：参数校验 40000 ----------

    @Test
    void partialAttributesAreRejected() {
        String player = createUserAndLogin("it_pn_b3_" + suffix, Roles.PLAYER);

        ResponseEntity<Map> resp = post("/api/characters", Map.of(
                "characterName", "只给两项",
                "gender", "M", "raceId", seedRace(),
                "strength", 5, "constitution", 5), player);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
        assertThat(countCards(userIdOf(player))).as("被拒的建卡请求不该留下卡").isZero();
    }

    @Test
    void negativeLevelIsRejected() {
        String player = createUserAndLogin("it_pn_lvneg_" + suffix, Roles.PLAYER);

        ResponseEntity<Map> resp = post("/api/characters",
                Map.of("characterName", "负等级", "gender", "M", "raceId", seedRace(),
                        "level", -1), player);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
        assertThat(countCards(userIdOf(player))).as("被拒的建卡请求不该留下卡").isZero();
    }

    // ---------- ⑥：旧请求行为一字不变（反向用例） ----------

    @Test
    void oldRequestWithoutNumbersKeepsAllSeventeenNull() {
        String player = createUserAndLogin("it_pn_old_" + suffix, Roles.PLAYER);

        ResponseEntity<Map> resp = post("/api/characters",
                Map.of("characterName", "只有身份字段的玩家卡",
                        "gender", "M", "raceId", seedRace()), player);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body).containsKeys(NUMERIC_FIELDS.toArray(String[]::new));
        for (String field : NUMERIC_FIELDS) {
            assertThat(body.get(field)).as("%s 未给数值时应为 null", field).isNull();
        }
    }

    // ---------- ⑦：PUT 带数值仍不写（反向用例） ----------

    /**
     * §28.2 第 4 条：`PUT /api/characters/{characterId}` **仍不收数值**。
     *
     * 这里先把卡建成"带数值的"，再在 PUT 里塞数值——若改卡接口某天误开数值写入，
     * 这条会红；而「建卡没给数值、PUT 也改不动」那一侧由
     * {@link PlayerCharacterFlowTest#updateDoesNotAcceptNumericFields} 覆盖。
     */
    @Test
    void updateEndpointDoesNotAcceptNumericFields() {
        String player = createUserAndLogin("it_pn_upd_" + suffix, Roles.PLAYER);
        ResponseEntity<Map> created = post("/api/characters", Map.of(
                "characterName", "有数值的玩家卡",
                "gender", "M", "raceId", seedRace(),
                "level", 2,
                "strength", 2, "constitution", 3, "spirit", 2, "agility", 3, "charm", 0), player);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);
        String cardId = data(created).get("characterId").toString();

        ResponseEntity<Map> resp = put("/api/characters/" + cardId, Map.of(
                "characterName", "改名后",
                "level", 99, "strength", 99, "constitution", 99,
                "healthPoint", 1, "maxHealthPoint", 999), player);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("characterName")).isEqualTo("改名后");
        assertThat(body.get("level")).as("改卡不动等级").isEqualTo(2);
        assertThat(body.get("strength")).isEqualTo(2);
        assertThat(body.get("constitution")).isEqualTo(3);
        assertThat(body.get("maxHealthPoint")).as("派生上限也不被改").isEqualTo(3);
        assertThat(body.get("healthPoint")).isEqualTo(3);
        // 库里也没变（响应与库都钉住，防"只在视图上盖住"）
        assertThat(column(cardId, "level")).isEqualTo(2);
        assertThat(column(cardId, "strength")).isEqualTo(2);
        assertThat(column(cardId, "max_health_point")).isEqualTo(3);
        assertThat(column(cardId, "health_point")).isEqualTo(3);
    }

    // ---------- 辅助 ----------

    /** 读 `T_CHARACTER` 的一个数值列——直接读库，绕开响应视图。 */
    private Integer column(String characterId, String columnName) {
        return jdbc.queryForObject(
                "select " + columnName + " from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    /** 我名下玩家卡的张数（用于断言被拒的建卡请求没有留下卡）。 */
    private int countCards(String userId) {
        return jdbc.queryForObject(
                "select count(*) from public.t_character where user_id = ? and character_kind = 'PLAYER'",
                Integer.class, userId);
    }

    /** 令牌 → 用户ID（卡主由服务端按当前登录者填，请求体里没有这一项）。 */
    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    /** 造一条真实的种族定义——`T_RACE` 没有种子数据，但 `raceId` 必须真实存在。 */
    private String seedRace() {
        return fixtureRaceId();
    }
}
