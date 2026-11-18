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
 * 玩家卡建卡的数值字段（契约 §28.2 / §25.2 / §25.3 / §25.4，D35）。
 *
 * 口径与 NPC 建卡**基本一致**：字段名、属性校验顺序（`40000` / `40010`）、派生值公式都一样，
 * 因为两侧走的是**同一个** {@code CharacterService.applyNumbers}。**但批次 83 / D104 起**，
 * 玩家卡建卡的**等级固定为 1、职业固定为空**（契约 §80.1 R2 / 业务规则 §36 R2）：请求里的等级被忽略，
 * 校验顺序里也不再有「等级为负」这一支（NPC 仍保留，见 Npc 侧测试）。
 *
 * ① 合法数值 → 五属性 + 派生上限/当前值**落库且回显**（等级恒 1）；
 * ② 属性低于种族值 → `40010`；③ Σ(属性−种族值) **超过额度** → `40010`、不足 → 收
 * （批次 97 改口径，额度 = `10 + 5 × max(0, 等级 − 1)`，玩家卡等级恒 1 → 额度恒 10）；
 * ④ 五项只给一部分 → `40000`；⑤ 等级请求值（含负数）被忽略 → 恒 1；
 * ⑥ **不给数值** → 列上除 `level = 1` 外仍 `null`，视图按 §88.2 读成 0（体力上限是推导值，例外）；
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

        // 等级被服务端固定为 1（批次 83 / D104，契约 §80.1 R2：请求里的 3 被忽略）
        assertThat(body.get("level")).isEqualTo(1);
        assertThat(body.get("strength")).isEqualTo(2);
        assertThat(body.get("constitution")).isEqualTo(4);
        assertThat(body.get("spirit")).isEqualTo(2);
        assertThat(body.get("agility")).isEqualTo(2);
        assertThat(body.get("charm")).isEqualTo(0);

        // 批次 96 契约 §89：生命 / 精神上限按新公式推导（等级恒 1），当前值 = 上限
        assertThat(body.get("maxHealthPoint")).as("生命上限 = 体质 4×10 + 等级 1").isEqualTo(41);
        assertThat(body.get("healthPoint")).as("当前生命值 = 上限").isEqualTo(41);
        assertThat(body.get("maxSpiritPoint")).as("精神上限 = 精神 2×10 + 等级 1").isEqualTo(21);
        assertThat(body.get("spiritPoint")).isEqualTo(21);
        assertThat(body.get("maxStaminaPoint")).as("体力上限 = 等级×2 + 敏捷（等级恒 1）").isEqualTo(1 * 2 + 2);
        assertThat(body.get("staminaPoint")).isEqualTo(1 * 2 + 2);

        // 本批不开放的五项读出 NULL 按 0（批次 95 / 契约 §88.2 第 1 条；列仍保持 NULL）
        assertThat(body.get("professionLevel")).isEqualTo(0);
        assertThat(body.get("exp")).isEqualTo(0);
        assertThat(body.get("professionExp")).isEqualTo(0);
        assertThat(body.get("mindPoint")).isEqualTo(0);
        assertThat(body.get("professionPoint")).isEqualTo(0);
        // 无职业 → 职业曲线派生按 0（§88.2 第 1 条：无职业 / 曲线缺失 → 0）
        assertThat(body.get("professionExpToNextLevel")).isEqualTo(0);

        // **落库**检查：不是只在响应对象上填了值（§25.3 写的是 T_CHARACTER 的列）
        String cardId = body.get("characterId").toString();
        assertThat(column(cardId, "level")).as("等级落库（固定 1）").isEqualTo(1);
        assertThat(column(cardId, "strength")).isEqualTo(2);
        assertThat(column(cardId, "constitution")).isEqualTo(4);
        assertThat(column(cardId, "spirit")).isEqualTo(2);
        assertThat(column(cardId, "agility")).isEqualTo(2);
        assertThat(column(cardId, "charm")).isEqualTo(0);
        assertThat(column(cardId, "max_health_point")).as("4×10 + 等级 1").isEqualTo(41);
        assertThat(column(cardId, "health_point")).as("当前值初始化为上限").isEqualTo(41);
        assertThat(column(cardId, "max_spirit_point")).as("2×10 + 等级 1").isEqualTo(21);
        assertThat(column(cardId, "spirit_point")).isEqualTo(21);
        assertThat(column(cardId, "max_stamina_point")).isEqualTo(1 * 2 + 2);
        assertThat(column(cardId, "stamina_point")).isEqualTo(1 * 2 + 2);
    }

    /**
     * **批次 107（契约 §99 / 业务规则 §51）：建卡结转未分配属性点。**
     *
     * <p>这是用户 2026-11-18 截图反馈的那条路径：玩家卡建卡等级恒 1 → 额度 10；五项恰好等于种族值
     * （本夹具种族没有 T_RACE_ATTR 行 → 种族值全 0，所以五项给 0/0/0/0/0）→ 已分配 0 →
     * attr_point = 10。旧口径下列留 NULL、详情页显示 0，用户反馈「建卡时等级 1 的角色卡应有 10 点」。
     */
    @Test
    void creationCarriesOverRemainingQuotaIntoAttrPoint() {
        String player = createUserAndLogin("it_pn_carry_" + suffix, Roles.PLAYER);
        String raceId = seedRace();

        ResponseEntity<Map> resp = post("/api/characters", Map.of(
                "characterName", "建卡结转玩家卡",
                "gender", "M",
                "raceId", raceId,
                "strength", 0,
                "constitution", 0,
                "spirit", 0,
                "agility", 0,
                "charm", 0), player);

        assertThat(resp.getStatusCode()).as("五项都给（Σ = 0 是合法例外）：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        String cardId = body.get("characterId").toString();

        // 落库：额度 10 − 已分配 0 = 10（既不是 NULL、也不是 0）
        assertThat(column(cardId, "attr_point")).as("建卡结转 额度 10 − 已分配 0 = 10（批次 107）")
                .isEqualTo(10);
        // 视图同口径（NpcCharacterView.attrPoint；NULL 按 0 读）
        assertThat(body.get("attrPoint")).as("视图回显未分配属性点 10").isEqualTo(10);
        // 其它派生不变：属性上限 = 等级 1 × 10
        assertThat(body.get("attrCap")).as("属性上限仍 = 等级 1 × 10").isEqualTo(10);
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
        // 文案必须点到「种族值」：否则「超额」也返回同一个码，这条判据就分不清两支
        assertThat(String.valueOf(resp.getBody().get("message"))).contains("种族值");
    }

    // ---------- ③：超额被拒、不足被收（批次 97 改口径，§90.1 第 7 条 / §42 R2） ----------

    /**
     * **批次 97 改造**：额度 = `10 + 5 × max(0, 等级 − 1)`、后端**只拦超过**。
     *
     * <p>玩家卡的等级由服务端固定为 1（§80.1 R2），所以额度恒 `10 + 5 × 0 = 10`：
     * 合计 **11** → `400/40010`；合计 **9** → **收下**（旧口径「必须正好 10」会拒）。
     * 与 NPC 侧同一判据镜像（{@link NpcCharacterNumericFlowTest}），因为两侧走同一个
     * `CharacterService#applyNumbers`；额度随等级放大只发生在 NPC 建卡（玩家卡等级恒 1）。
     */
    @Test
    void allocationOverQuotaIsRejectedButUnderQuotaIsAccepted() {
        String player = createUserAndLogin("it_pn_b5_" + suffix, Roles.PLAYER);
        // 种族无 T_RACE_ATTR 行 → 五项种族值按 0 读，所以属性合计就是分配合计
        String raceId = seedRace();

        // 多 1 点（11 > 额度 10）→ 拒
        ResponseEntity<Map> more = post("/api/characters", Map.of(
                "characterName", "多给一点",
                "raceId", raceId, "gender", "M",
                "strength", 3, "constitution", 3, "spirit", 3, "agility", 2, "charm", 0), player);
        assertThat(more.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(more.getBody().get("code")).isEqualTo(ErrorCode.ATTRIBUTE_ALLOCATION_INVALID.code());
        assertThat(String.valueOf(more.getBody().get("message"))).contains("超出额度");

        // 少 1 点（9 ≤ 额度 10）→ **收下**（§42 R2 后端宽松侧；旧口径会拒）
        ResponseEntity<Map> less = post("/api/characters", Map.of(
                "characterName", "少给一点",
                "raceId", raceId, "gender", "M",
                "strength", 2, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1), player);
        assertThat(less.getStatusCode()).as("少于额度不该被拒（§90.1 第 7 条）：%s", less.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(less).get("strength")).isEqualTo(2);
        assertThat(data(less).get("level")).as("等级仍被服务端固定为 1").isEqualTo(1);

        // 被拒的那一次没有偷偷建出卡（拒绝发生在落库之前）
        assertThat(countCards(userIdOf(player))).as("只有「少给」那一次建成了卡").isEqualTo(1);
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
        assertThat(countCards(userIdOf(player))).as("被拒的建卡请求不该留下卡").isEqualTo(0);
    }

    @Test
    void requestLevelIsIgnoredAndForcedToOne() {
        String player = createUserAndLogin("it_pn_lvneg_" + suffix, Roles.PLAYER);

        // 批次 83 / D104（契约 §80.1 R2）：玩家卡建卡的等级由服务端固定为 1，请求值（含负数）被忽略、不报错。
        ResponseEntity<Map> resp = post("/api/characters",
                Map.of("characterName", "负等级请求", "gender", "M", "raceId", seedRace(),
                        "level", -1), player);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("level")).as("等级恒 1（请求 -1 被忽略）").isEqualTo(1);
        assertThat(column(body.get("characterId").toString(), "level")).isEqualTo(1);
        assertThat(countCards(userIdOf(player))).as("请求被接受、卡已建出").isEqualTo(1);
    }

    // ---------- ⑥：旧请求行为（等级固定 1；其余列仍 null，视图读出按 0） ----------

    /**
     * 玩家卡建卡不给数值：**列**上只有 `level = 1`（批次 83 / D104），其余 16 项仍 `null`；
     * **视图**按批次 95 / 契约 §88.2 第 1 条把空值读成 0——唯一不是 0 的是体力上限
     * （读侧推导值：等级 1×2 + 敏捷 0 = 2）。
     */
    @Test
    void oldRequestWithoutNumbersReadsAllNumbersAsZero() {
        String player = createUserAndLogin("it_pn_old_" + suffix, Roles.PLAYER);

        ResponseEntity<Map> resp = post("/api/characters",
                Map.of("characterName", "只有身份字段的玩家卡",
                        "gender", "M", "raceId", seedRace()), player);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body).containsKeys(NUMERIC_FIELDS.toArray(String[]::new));
        for (String field : NUMERIC_FIELDS) {
            if ("level".equals(field)) {
                assertThat(body.get(field)).as("等级由服务端固定 1（契约 §80.1 R2）").isEqualTo(1);
                continue;
            }
            if ("maxStaminaPoint".equals(field)) {
                assertThat(body.get(field)).as("推导上限：等级 1×2 + 敏捷 0").isEqualTo(2);
                continue;
            }
            assertThat(body.get(field)).as("%s 未给数值时视图按 0 读", field).isEqualTo(0);
        }
        // 列仍 NULL（「没给就不写」，§88.2 第 7 条）
        String cardId = body.get("characterId").toString();
        assertThat(column(cardId, "strength")).isNull();
        assertThat(column(cardId, "stamina_point")).isNull();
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
                "background", "改介绍后",
                "level", 99, "strength", 99, "constitution", 99,
                "healthPoint", 1, "maxHealthPoint", 999), player);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("background")).isEqualTo("改介绍后");
        assertThat(body.get("characterName")).as("角色名不可改（批次 105），本用例只验证数值被拒收")
                .isEqualTo("有数值的玩家卡");
        assertThat(body.get("level")).as("改卡不动等级（建卡固定 1）").isEqualTo(1);
        assertThat(body.get("strength")).isEqualTo(2);
        assertThat(body.get("constitution")).isEqualTo(3);
        assertThat(body.get("maxHealthPoint")).as("派生上限也不被改（3×10 + 1）").isEqualTo(31);
        assertThat(body.get("healthPoint")).isEqualTo(31);
        // 库里也没变（响应与库都钉住，防"只在视图上盖住"）
        assertThat(column(cardId, "level")).isEqualTo(1);
        assertThat(column(cardId, "strength")).isEqualTo(2);
        assertThat(column(cardId, "max_health_point")).isEqualTo(31);
        assertThat(column(cardId, "health_point")).isEqualTo(31);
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
