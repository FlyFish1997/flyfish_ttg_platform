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
 * 种族数值接口的端到端测试（契约 §25.5 / §25.6）。
 *
 * 这一组用例盯的是**两个读法不能混**：
 * - `GET /api/race-attrs` 是给前端看的：没有数值行或列为 NULL → 响应里是 **`null`**（§25.5）；
 * - 建卡校验是给规则用的：同一份数据 → 按 **0** 读（§25.1 / §4.5 第 1 条）。
 *
 * 判据编号对应 `.probe/BATCH17-KICKOFF.md` §6：B8（读）、B9（非管理员 40300）、
 * B10（种族不存在 40400）、B11（负值 40000）、B12（PUT 之后建卡生效）。
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离：`T_RACE` 没有种子数据，本类自己插种族定义行；
 * 所有子类共用一个库，所以**只断言"包含我造的种族"，不断言"只有我造的种族"**。
 */
class RaceAttrFlowTest extends AbstractApiTest {

    // ---------- B8：登录即可读，返回全部种族 ----------

    @Test
    void loggedInUserReadsEveryRaceAndMissingValuesComeBackNull() {
        String shop = createShopAndLogin("it_ra_shop_" + suffix);
        String admin = createUserAndLogin("it_ra_admin_" + suffix, Roles.ADMIN);
        String bare = seedRace("bare");
        String configured = seedRace("conf");
        String untouched = seedRace("untouched");

        // 只给两项 → 其余三项按「整体替换」写成 NULL
        ResponseEntity<Map> putResp = put("/api/race-attrs/" + configured,
                Map.of("strength", 3, "constitution", 2), admin);
        assertThat(putResp.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> resp = get("/api/race-attrs", shop);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> rows = dataList(resp);

        // 「全部种族」：本类造的每个种族都在，且不只包含配置过的那一个
        assertThat(rows.stream().map(row -> row.get("raceId").toString()).toList())
                .as("GET 应返回 T_RACE 全表").contains(bare, configured, untouched);

        Map<String, Object> bareRow = row(rows, bare);
        assertThat(bareRow.get("raceName")).isEqualTo("种族-bare");
        assertThat(bareRow.get("strength")).as("没有数值行 → null，不是 0").isNull();
        assertThat(bareRow.get("constitution")).isNull();
        assertThat(bareRow.get("spirit")).isNull();
        assertThat(bareRow.get("agility")).isNull();
        assertThat(bareRow.get("charm")).isNull();

        Map<String, Object> configuredRow = row(rows, configured);
        assertThat(configuredRow.get("raceName")).isEqualTo("种族-conf");
        assertThat(configuredRow.get("strength")).isEqualTo(3);
        assertThat(configuredRow.get("constitution")).isEqualTo(2);
        assertThat(configuredRow.get("spirit")).as("请求缺省 → NULL").isNull();
        assertThat(configuredRow.get("agility")).isNull();
        assertThat(configuredRow.get("charm")).isNull();
    }

    /** 「登录即可」的否定侧：没有令牌 → 40100。 */
    @Test
    void anonymousCannotReadRaceAttrs() {
        ResponseEntity<Map> resp = get("/api/race-attrs", null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
    }

    // ---------- B9：写接口仅管理员 ----------

    @Test
    void shopAndPlayerCannotPutRaceAttrs() {
        String raceId = seedRace("forbidden");
        String shop = createShopAndLogin("it_ra_forbid_" + suffix);
        String player = createUserAndLogin("it_ra_ply_" + suffix, Roles.PLAYER);

        for (String token : List.of(shop, player)) {
            ResponseEntity<Map> resp = put("/api/race-attrs/" + raceId, Map.of("strength", 1), token);
            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());
        }

        // 403 之后没有落库：仍然没有数值行
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_race_attr where race_id = ?",
                Integer.class, raceId)).isZero();
    }

    // ---------- B10 / B11：PUT 的两个 4xx ----------

    @Test
    void putUnknownRaceIsNotFound() {
        String admin = createUserAndLogin("it_ra_404_" + suffix, Roles.ADMIN);

        ResponseEntity<Map> resp = put("/api/race-attrs/it_missing_race_" + suffix,
                Map.of("strength", 1), admin);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.NOT_FOUND.code());
    }

    @Test
    void putNegativeValueIsRejected() {
        String admin = createUserAndLogin("it_ra_neg_" + suffix, Roles.ADMIN);
        String raceId = seedRace("neg");

        // 五项里任意一项为负都拒（这里轮一遍，防「只判了第一项」）
        for (String field : List.of("strength", "constitution", "spirit", "agility", "charm")) {
            ResponseEntity<Map> resp = put("/api/race-attrs/" + raceId, Map.of(field, -1), admin);
            assertThat(resp.getStatusCode()).as("%s 为负应被拒", field).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
        }

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_race_attr where race_id = ?",
                Integer.class, raceId)).isZero();
    }

    // ---------- B12：PUT 之后建卡按新种族值校验 ----------

    @Test
    void raceValuesTakeEffectOnNpcCreation() {
        String admin = createUserAndLogin("it_ra_b12_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_ra_b12shop_" + suffix);
        String raceId = seedRace("b12");

        // 只配力量 5；其余四项缺省 → NULL → 建卡校验按 0 读
        ResponseEntity<Map> putResp = put("/api/race-attrs/" + raceId, Map.of("strength", 5), admin);
        assertThat(putResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(putResp).get("raceId")).isEqualTo(raceId);
        assertThat(data(putResp).get("raceName")).isEqualTo("种族-b12");

        // 低于种族值（4 < 5）→ 40010；**分配合计恰好 10**（(4−5) + 11 = 10），
        // 这样只有第 4 条会拒绝——若第 4 条被摘掉，第 5 条不会顶上来（判据可判别，D26）
        ResponseEntity<Map> below = post("/api/npc-characters", Map.of(
                "characterName", "低于种族值",
                "raceId", raceId, "gender", "M",
                "strength", 4, "constitution", 11, "spirit", 0, "agility", 0, "charm", 0), shop);
        assertThat(below.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(below.getBody().get("code")).isEqualTo(ErrorCode.ATTRIBUTE_ALLOCATION_INVALID.code());
        // 文案必须点到「种族值」：否则「合计 ≠ 10」也返回同一个码，这条判据就分不清两支
        assertThat(String.valueOf(below.getBody().get("message"))).contains("种族值");

        // 恰好「种族值 + 10 点」→ 成功：力量 5 正好等于种族值（分配 0），体质 10 分到 10 点；
        // 其余四项种族值按 0 读，所以合计正好 10
        ResponseEntity<Map> ok = post("/api/npc-characters", Map.of(
                "characterName", "按种族值补齐",
                "raceId", raceId, "gender", "M",
                "strength", 5, "constitution", 10, "spirit", 0, "agility", 0, "charm", 0), shop);
        assertThat(ok.getStatusCode()).isEqualTo(HttpStatus.OK);
        // 等级未给（按 0）、体质 10、种族体质族值未配（按 0）→ 生命上限 = 10×10 + 0 = 100
        // （批次 96 契约 §89：生命上限 = 体质 × 10 + 等级 + 职业等级项 + 种族族值 + 常驻修正）
        assertThat(data(ok).get("maxHealthPoint")).as("体质 10 → 生命上限 100").isEqualTo(100);
    }

    /** `PUT` 是**整体替换**：第二次少给的项必须变 NULL，不是「保持旧值」。 */
    @Test
    void putReplacesTheWholeRow() {
        String admin = createUserAndLogin("it_ra_repl_" + suffix, Roles.ADMIN);
        String raceId = seedRace("repl");

        put("/api/race-attrs/" + raceId, Map.of(
                "strength", 1, "constitution", 2, "spirit", 3, "agility", 4, "charm", 5), admin);

        put("/api/race-attrs/" + raceId, Map.of("charm", 9), admin);

        Map<String, Object> row = row(dataList(get("/api/race-attrs", admin)), raceId);
        assertThat(row.get("charm")).isEqualTo(9);
        assertThat(row.get("strength")).as("缺省项写 NULL，不保留旧值").isNull();
        assertThat(row.get("constitution")).isNull();
        assertThat(row.get("spirit")).isNull();
        assertThat(row.get("agility")).isNull();
    }

    // ---------- 辅助 ----------

    private Map<String, Object> row(List<Map<String, Object>> rows, String raceId) {
        return rows.stream()
                .filter(row -> raceId.equals(row.get("raceId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("响应里没有种族 " + raceId));
    }

    private String seedRace(String tag) {
        String raceId = "it_ra_" + tag + "_" + suffix;
        jdbc.update("insert into public.t_race (race_id, race_name, status) values (?, ?, 'ENABLED')",
                raceId, "种族-" + tag);
        return raceId;
    }
}
