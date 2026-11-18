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
 * 建卡数值口径（批次 97 / 契约 §90.1、§90.2；业务规则 §42 R1~R4）。
 *
 * <p>本类钉住四件事，全部走**真实 HTTP**（RANDOM_PORT，与生产同一条过滤器链 / 同一条
 * {@code CharacterService#applyNumbers}）：
 *
 * <ol>
 *   <li>**等级与职业等级的形状**（§90.1 第 1/2/3 条）：等级为负 → `400/40000`；
 *       职业等级为负 → `400/40000`；**无职业却给职业等级** → `400/40000`（文案「无职业」）。</li>
 *   <li>**职业等级真的落库、真的回显**（§90.1 写库段）：视图 2 项（视图 `professionLevel` 与
 *       `T_CHARACTER.profession_level`）都是 2，且生命上限**含** `floor(2/2) = 1` 这一项（§89 公式）。</li>
 *   <li>**额度 = `10 + 5 × max(0, 等级 − 1)`，只拦超过**（§90.1 第 7 条 / §42 R2）：
 *       等级 3 → 额度 20（20 收、21 拒）；等级空 → 额度 10（10 收、11 拒）；等级 5 只给 10 点也收。</li>
 *   <li>**旧请求与「只给职业等级」两支护栏**（§90.1 第 8/9 条）：无数值 → 列全 NULL；
 *       只给职业等级 → 只写 `profession_level`，上限 / 当前值 / `attr_point` 一个字节都不写。</li>
 * </ol>
 *
 * 为什么不把每条判据再复制到玩家卡上：玩家卡建卡与 NPC 建卡走**同一个** `applyNumbers`，
 * 额度公式因此是同一条代码；玩家卡唯一不同的口径是「不收 `professionLevel`」（§90.1 末段），
 * 那一条由 {@link #playerCardIgnoresProfessionLevelField()} 单独钉住。
 *
 * 夹具纪律同前几批：种族走 {@link AbstractApiTest#fixtureRaceId()}（该种族**没有**
 * `T_RACE_ATTR` 行 → 五项种族值按 0 读），于是「五项之和」就是「已分配点数」，
 * 额度判据可以直接用整数算，不用叠加族值。
 * 改卡端点的额度（§88.1 第 7 条）不在这里重复，见 {@link NpcNumericEditFlowTest}。
 */
class CreateNumericQuotaFlowTest extends AbstractApiTest {

    // ==================== 一、等级 / 职业等级的形状校验（§90.1 第 1~3 条） ====================

    /** §90.1 第 1 条（既有，不变）：等级为负 → `400/40000`，文案点到「等级」。 */
    @Test
    void negativeLevelIsRejected() {
        String shop = createShopAndLogin("it_b97_lvneg_" + suffix);

        ResponseEntity<Map> resp = post("/api/npc-characters",
                body("characterName", "负等级卡", "gender", "M", "raceId", fixtureRaceId(), "level", -1), shop);

        assertRejected(resp, ErrorCode.PARAM_INVALID, "等级不得为负");
        assertThat(countNpcCardsOf("it_b97_lvneg_" + suffix)).as("被拒的建卡不该留下卡").isEqualTo(0);
    }

    /**
     * §90.1 第 2 条（**新**）：职业等级为负 → `400/40000`，文案「职业等级不得为负」。
     *
     * <p>正控前提：同一张请求带**真实职业**，所以走的是「负值」这一条而不是「无职业」那一条——
     * 若把两条判据的顺序写反，这里的文案会变成「无职业…」，这条判据就会红。
     */
    @Test
    void negativeProfessionLevelIsRejected() {
        String admin = createUserAndLogin("it_b97_pnnegadm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b97_pnneg_" + suffix);
        String professionId = createProfession(admin, "负职业等级职业");

        ResponseEntity<Map> resp = post("/api/npc-characters", body(
                "characterName", "负职业等级卡", "gender", "M", "raceId", fixtureRaceId(),
                "professionId", professionId, "professionLevel", -2), shop);

        assertRejected(resp, ErrorCode.PARAM_INVALID, "职业等级不得为负");
        assertThat(countNpcCardsOf("it_b97_pnneg_" + suffix)).as("被拒的建卡不该留下卡").isEqualTo(0);
    }

    /**
     * §90.1 第 3 条（**新**）：无职业（本次 `professionId` 为空）却给 `professionLevel` → `400/40000`。
     *
     * <p>这条守的是「职业等级是职业的属性」：没有职业的卡上出现「职业等级 5」是自相矛盾的数据，
     * 而且行动点公式（§83.2）会把职业项一并算进去，后面的账就没法对了。
     */
    @Test
    void professionLevelWithoutProfessionIsRejected() {
        String shop = createShopAndLogin("it_b97_noprof_" + suffix);

        ResponseEntity<Map> resp = post("/api/npc-characters", body(
                "characterName", "无职业却给职业等级", "gender", "M", "raceId", fixtureRaceId(),
                "professionLevel", 1), shop);

        assertRejected(resp, ErrorCode.PARAM_INVALID, "无职业");
        assertThat(countNpcCardsOf("it_b97_noprof_" + suffix)).as("被拒的建卡不该留下卡").isEqualTo(0);
    }

    /**
     * §90.1 第 3 条的**空白字符串**一侧：`professionId = "   "` 与「不传」同义（无职业）。
     *
     * <p>单独一条的理由：判据用的是 `isBlank` 而不是 `== null`。如果以后有人把它改成只判 `null`，
     * 这个请求会**建出一张空白职业 + 职业等级的卡**，而上面的用例仍然全绿。
     */
    @Test
    void blankProfessionIdCountsAsNoProfession() {
        String shop = createShopAndLogin("it_b97_blankprof_" + suffix);

        ResponseEntity<Map> resp = post("/api/npc-characters", body(
                "characterName", "空白职业", "gender", "M", "raceId", fixtureRaceId(),
                "professionId", "   ", "professionLevel", 3), shop);

        assertRejected(resp, ErrorCode.PARAM_INVALID, "无职业");
    }

    // ==================== 二、职业等级落库与回显（§90.1 写库段） ====================

    /**
     * 有职业 + `professionLevel = 2` → 建卡成功；**视图与库列都是 2**，且生命上限含职业等级项。
     *
     * <p>公式逐项：等级 3、体质 2、种族族值 0 → 生命上限 = 2×10 + 3 + floor(2/2) + 0 = **24**
     * （§89 R1）。若 `profession_level` 只是被存下来、却漏给上限公式，这个数会是 23。
     */
    @Test
    void professionLevelIsWrittenAndShownWithCapFormulaTerm() {
        String admin = createUserAndLogin("it_b97_wadm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b97_write_" + suffix);
        String professionId = createProfession(admin, "落库职业");

        ResponseEntity<Map> resp = post("/api/npc-characters", body(
                "characterName", "带职业等级卡", "gender", "M", "raceId", fixtureRaceId(),
                "professionId", professionId, "professionLevel", 2,
                "level", 3,
                // 五项合计 10 ≤ 等级 3 的额度 20
                "strength", 2, "constitution", 2, "spirit", 2, "agility", 2, "charm", 2), shop);

        assertThat(resp.getStatusCode()).as("合法请求应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        String cardId = body.get("characterId").toString();

        assertThat(body.get("professionLevel")).as("视图回显职业等级").isEqualTo(2);
        assertThat(column(cardId, "profession_level")).as("落库列 profession_level").isEqualTo(2);
        assertThat(body.get("professionId")).as("职业原样落库").isEqualTo(professionId);

        // §89 R1：体质 2×10 + 等级 3 + floor(职业等级 2 / 2) + 种族族值 0 = 24
        assertThat(body.get("maxHealthPoint")).as("生命上限含职业等级项 floor(2/2)=1").isEqualTo(24);
        assertThat(body.get("healthPoint")).as("当前值初始化为上限").isEqualTo(24);
        assertThat(column(cardId, "max_health_point")).as("上限落点列").isEqualTo(24);
        // §83.2：行动点上限 = floor(3/10) + floor(2/10) + 1 = 1
        assertThat(body.get("actionPointCap")).isEqualTo(1);
    }

    // ==================== 三、额度边界（§90.1 第 7 条 / 业务规则 §42 R1~R2） ====================

    /**
     * 等级 3 → 额度 `10 + 5 × 2 = 20`：**恰好 20 收、21 拒**（`400/40010`）。
     *
     * <p>两个数只差 1 点，界必须落在 20 上：判据从「≠ 10」改成「> 额度」之后，
     * 既不能把 20 拒掉（那是「必须恰好 10」的旧行为），也不能让 21 溜过去。
     */
    @Test
    void quotaBoundaryAtLevelThreeIsTwenty() {
        String shop = createShopAndLogin("it_b97_q3_" + suffix);
        String raceId = fixtureRaceId();

        ResponseEntity<Map> exactly = post("/api/npc-characters", body(
                "characterName", "恰好 20 点", "gender", "M", "raceId", raceId, "level", 3,
                "strength", 4, "constitution", 4, "spirit", 4, "agility", 4, "charm", 4), shop);
        assertThat(exactly.getStatusCode()).as("恰好等于额度应当收下：%s", exactly.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(exactly).get("level")).isEqualTo(3);

        ResponseEntity<Map> over = post("/api/npc-characters", body(
                "characterName", "超 1 点", "gender", "M", "raceId", raceId, "level", 3,
                "strength", 5, "constitution", 4, "spirit", 4, "agility", 4, "charm", 4), shop);
        assertRejected(over, ErrorCode.ATTRIBUTE_ALLOCATION_INVALID, "超出额度");
        // §90.2：默认文案由「必须合计 10」改为「属性自由分配点超出额度」——同一码、语义不变
        assertThat(String.valueOf(over.getBody().get("message"))).contains("20");
    }

    /**
     * 等级**不传** → 按 0 读 → 额度 `10 + 5 × max(0, −1) = 10`：**10 收、11 拒**。
     *
     * <p>守的是「等级空按 0」这条读法（§88.2 第 3 条 / §90.1 第 7 条括号）。
     * 若有人把空值按 1 读，额度会变成 10 仍然是 10（1 级的额度也是 10），那这条仍然绿——
     * 所以另有一条「等级 3 的额度是 20」把公式的斜率钉住，两条合起来才能唯一确定公式。
     */
    @Test
    void missingLevelUsesQuotaTen() {
        String shop = createShopAndLogin("it_b97_q0_" + suffix);
        String raceId = fixtureRaceId();

        ResponseEntity<Map> exactly = post("/api/npc-characters", body(
                "characterName", "无等级恰好 10", "gender", "M", "raceId", raceId,
                "strength", 2, "constitution", 2, "spirit", 2, "agility", 2, "charm", 2), shop);
        assertThat(exactly.getStatusCode()).as("等级空、合计 10 应当收下：%s", exactly.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(column(data(exactly).get("characterId").toString(), "level")).as("等级列仍 NULL").isNull();

        ResponseEntity<Map> over = post("/api/npc-characters", body(
                "characterName", "无等级 11 点", "gender", "M", "raceId", raceId,
                "strength", 3, "constitution", 2, "spirit", 2, "agility", 2, "charm", 2), shop);
        assertRejected(over, ErrorCode.ATTRIBUTE_ALLOCATION_INVALID, "超出额度");
    }

    /**
     * **少给不拒**（§42 R2 后端宽松侧）：等级 5（额度 30）只给 10 点也收。
     *
     * <p>这条是「前端严格 / 后端宽松」的后端一半。它是**关于向后兼容**的判据：
     * 演示种子（等级 3、合计 10）与三张验收卡（等级 5、合计 10）都靠它不被拒（契约 §90.6 末条）。
     */
    @Test
    void lessThanQuotaIsAccepted() {
        String shop = createShopAndLogin("it_b97_less_" + suffix);

        ResponseEntity<Map> resp = post("/api/npc-characters", body(
                "characterName", "等级 5 只给 10 点", "gender", "M", "raceId", fixtureRaceId(), "level", 5,
                "strength", 2, "constitution", 2, "spirit", 2, "agility", 2, "charm", 2), shop);

        assertThat(resp.getStatusCode()).as("少于额度不该被拒（§42 R2）：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("strength")).isEqualTo(2);
        // 批次 107（§99 / 业务规则 §51）：建卡**结转**剩余额度 —— 等级 5 额度 30 − 已分配 10 = 20
        assertThat(column(body.get("characterId").toString(), "attr_point"))
                .as("建卡写 attr_point = 额度 30 − 已分配 10 = 20（批次 107）").isEqualTo(20);
    }

    /**
     * 判据**顺序**：低于种族值（第 6 条）先于额度（第 7 条）。
     *
     * <p>夹具把「分配点」做成**恰好等于额度**，所以只有「低于种族值」这一条会拒绝；
     * 若两条顺序写反（先判额度），报文里就不会出现「种族值」——这条判据因此可判别。
     */
    @Test
    void belowRaceValueIsJudgedBeforeQuota() {
        String admin = createUserAndLogin("it_b97_orderadm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b97_order_" + suffix);
        String raceId = fixtureRaceId();
        // 种族值：力量 5；其余四项 NULL → 按 0 读
        ResponseEntity<Map> putRace = put("/api/race-attrs/" + raceId, Map.of("strength", 5), admin);
        assertThat(putRace.getStatusCode()).isEqualTo(HttpStatus.OK);

        // 等级 1 → 额度 10。力量 4（< 种族值 5）、体质 11 → 分配 = (4−5) + 11 = 10 = 额度，
        // 所以「超额」这一条不会命中，只有「低于种族值」会命中。
        ResponseEntity<Map> resp = post("/api/npc-characters", body(
                "characterName", "低于种族值", "gender", "M", "raceId", raceId, "level", 1,
                "strength", 4, "constitution", 11, "spirit", 0, "agility", 0, "charm", 0), shop);

        assertRejected(resp, ErrorCode.ATTRIBUTE_ALLOCATION_INVALID, "种族值");
    }

    // ==================== 四、只给职业等级 / 旧请求（§90.1 第 8、9 条） ====================

    /**
     * **只给 `professionLevel`、不给属性**：写 `profession_level` 列，其余列与资源一个字节都不写。
     *
     * <p>§90.1 第 9 条：上限与当前值的重算只在「五项属性同时提供」那一支（v. §25.3）；
     * 只给职业等级时**不重算**生命 / 精神上限。落点列因此全 NULL，视图按 §88.2 读成 0。
     */
    @Test
    void onlyProfessionLevelWritesNothingButThatColumn() {
        String admin = createUserAndLogin("it_b97_onlyadm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b97_only_" + suffix);
        String professionId = createProfession(admin, "只给职业等级");

        ResponseEntity<Map> resp = post("/api/npc-characters", body(
                "characterName", "只给职业等级卡", "gender", "M", "raceId", fixtureRaceId(),
                "professionId", professionId, "professionLevel", 4), shop);

        assertThat(resp.getStatusCode()).as("只给职业等级应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        String cardId = body.get("characterId").toString();

        assertThat(body.get("professionLevel")).isEqualTo(4);
        assertThat(column(cardId, "profession_level")).as("职业等级落库（在提前 return 之前写）").isEqualTo(4);
        assertThat(column(cardId, "level")).as("等级没给 → NULL").isNull();
        assertThat(column(cardId, "strength")).as("属性没给 → NULL").isNull();
        assertThat(column(cardId, "max_health_point")).as("上限不重算").isNull();
        assertThat(column(cardId, "health_point")).isNull();
        assertThat(column(cardId, "max_spirit_point")).isNull();
        assertThat(column(cardId, "max_stamina_point")).isNull();
        assertThat(column(cardId, "attr_point")).isNull();
        assertThat(column(cardId, "action_point")).isNull();
        // 视图按 §88.2 的读法：空列一律 0（生命上限 0，不是 4 或任何推导值）
        assertThat(body.get("maxHealthPoint")).as("只给职业等级不重算上限").isEqualTo(0);
        assertThat(body.get("professionLevel")).isEqualTo(4);
    }

    /**
     * **旧请求**（一个数值字段都不给）：行为**一字不变**——数值列全 NULL、视图按 0 读。
     *
     * <p>这是本批的护栏杆：`professionLevel` 是新增的**可选**字段，不传时必须与批次 97 之前
     * 完全一样（§90.1 第 8 条 / §25.2 第 6 条 / §88.2 第 7 条）。
     */
    @Test
    void oldRequestWithoutAnyNumberIsUnchanged() {
        String shop = createShopAndLogin("it_b97_old_" + suffix);

        ResponseEntity<Map> resp = post("/api/npc-characters", body(
                "characterName", "只有身份字段", "gender", "M", "raceId", fixtureRaceId()), shop);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        String cardId = body.get("characterId").toString();

        assertThat(body.get("professionLevel")).as("视图按 0 读").isEqualTo(0);
        assertThat(body.get("level")).isEqualTo(0);
        assertThat(body.get("maxHealthPoint")).isEqualTo(0);
        assertThat(column(cardId, "profession_level")).as("列仍 NULL").isNull();
        assertThat(column(cardId, "level")).isNull();
        assertThat(column(cardId, "stamina_point")).isNull();
        assertThat(column(cardId, "action_point")).isNull();
    }

    // ==================== 五、玩家卡不收这个字段（§90.1 末段） ====================

    /**
     * 玩家卡建卡（`POST /api/characters`）**不收** `professionLevel`：传了也被忽略，不报错。
     *
     * <p>§90.1 末段：玩家卡职业固定「无职业」、等级固定 1（§80.1 R2 不变）。
     * 请求里带 `professionLevel` 时——因为请求 record 上没有这个组件——反序列化直接丢掉，
     * 所以既不触发「无职业不能给职业等级」，也不会写 `profession_level` 列。
     */
    @Test
    void playerCardIgnoresProfessionLevelField() {
        String player = createUserAndLogin("it_b97_pcard_" + suffix, Roles.PLAYER);

        ResponseEntity<Map> resp = post("/api/characters", body(
                "characterName", "玩家卡带职业等级", "gender", "M", "raceId", fixtureRaceId(),
                "professionLevel", 3), player);

        assertThat(resp.getStatusCode()).as("玩家卡建卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        String cardId = body.get("characterId").toString();
        assertThat(body.get("professionId")).as("玩家卡职业固定「无职业」").isNull();
        assertThat(body.get("professionLevel")).as("视图按 0 读").isEqualTo(0);
        assertThat(body.get("level")).as("等级固定 1").isEqualTo(1);
        assertThat(column(cardId, "profession_level")).as("列不写").isNull();
    }

    // ==================== 辅助 ====================

    /** 断言被拒：`400` + 指定错误码 + 文案含关键片段。 */
    private void assertRejected(ResponseEntity<Map> resp, ErrorCode code, String messageFragment) {
        assertThat(resp.getStatusCode()).as("应当被拒：%s", resp.getBody()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(code.code());
        assertThat(String.valueOf(resp.getBody().get("message")))
                .as("文案必须点到「%s」——否则同码的几支判据分不清", messageFragment)
                .contains(messageFragment);
    }

    /** 该店家名下的 NPC 卡数（按登录名反查 `user_id`，不靠 `like` 撞别的用例）。 */
    private int countNpcCardsOf(String loginName) {
        String userId = jdbc.queryForObject(
                "select user_id from public.t_user where login_name = ?", String.class, loginName);
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_character where user_id = ? and character_kind = 'NPC'",
                Integer.class, userId);
        return count == null ? 0 : count;
    }

    /** 读 `T_CHARACTER` 的一个数值列（绕开视图，钉「真的落库 / 真的没写」）。 */
    private Integer column(String characterId, String columnName) {
        return jdbc.queryForObject(
                "select " + columnName + " from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    /** 管理员建一条职业定义（走真实端点）。 */
    private String createProfession(String adminToken, String name) {
        ResponseEntity<Map> resp = post("/api/professions",
                body("professionName", name + "_" + suffix), adminToken);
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
