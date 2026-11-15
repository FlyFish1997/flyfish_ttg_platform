package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 83 / D104：玩家角色卡的**职业与等级固定**（契约 §80 / 业务规则 §36）。
 *
 * 用户原话：「职业新增码值：无职业。新建玩家角色卡时，职业默认为无职业且不可修改，等级默认为0且不可修改。
 * NPC角色卡不受限制。」两处拍板：①「无职业」= 职业下拉显式选项、`profession_id` 为空（不加职业行 / 字典）；
 * ② 等级由 0 改为**固定 1**。
 *
 * 本类钉住的判据（与契约 §80.3 的清单一一对应）：
 *
 * 1. 玩家卡建卡带职业 + 等级 → 服务端忽略，落库 `profession_id = null`、`level = 1`；
 * 2. 建卡只给五属性 → 等级仍 1、五属性照写、派生值按 1 级算；
 * 3. 建卡不给数值 → 只写 `level = 1`，其余数值列仍空；
 * 4. 玩家卡编辑换职业 → `400/40000`（message 点名「职业不可修改」）；
 * 5. 玩家卡编辑清空职业（空串）→ `400/40000`；
 * 6. 玩家卡编辑职业同值 + 改名 → 200 且职业保持（历史卡带职业也锁）；
 * 7. 建卡时带一个不存在的职业 → 不报 40400（职业被整体忽略）；
 * 8. NPC 建卡带职业 + 等级 → 原样落库；NPC 改职业 → 200（NPC 不受限制）。
 *
 * <p>（批次 100 追加第 9 条）**玩家卡改种族也会重算生命 / 精神上限**——本批把重算条件扩到
 * `raceId` 变化，这一支落在两类卡共用的 `CharacterService#updateOfKind` 上。独立验证 P3-3 指出的
 * 是「这条没被声明」，而不是「算错了」：旧行为会让玩家卡换种族后上限留在旧值（错）。
 * 本用例把它**钉成契约**（`docs/接口契约.md` §92.2 已写明两类卡共用），防止有人为「只动 NPC」
 * 去把 `raceId` 分支限定成 NPC 而把正确行为改回去。
 */
class PlayerCardProfessionLevelLockFlowTest extends AbstractApiTest {

    // ---------- ①：玩家卡建卡忽略职业 / 等级 ----------

    @Test
    void playerCreateIgnoresProfessionAndLevel() {
        String admin = createUserAndLogin("it_b83_adm_" + suffix, Roles.ADMIN);
        String player = createUserAndLogin("it_b83_p1_" + suffix, Roles.PLAYER);
        String professionId = createProfession(admin, "锁定测试职业");

        ResponseEntity<Map> resp = post("/api/characters", Map.of(
                "characterName", "带职业和等级的玩家卡",
                "gender", "M",
                "raceId", fixtureRaceId(),
                "professionId", professionId,
                "level", 5), player);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("characterKind")).isEqualTo("PLAYER");
        assertThat(body.get("professionId")).as("玩家卡职业固定「无职业」= null（契约 §80.1 R2）").isNull();
        assertThat(body.get("level")).as("玩家卡等级固定 1（请求 5 被忽略）").isEqualTo(1);

        String cardId = body.get("characterId").toString();
        assertThat(columnOf(cardId, "profession_id")).as("落库职业为空").isNull();
        assertThat(columnOf(cardId, "level")).as("落库等级为 1").isEqualTo(1);
    }

    @Test
    void playerCreateWithAttributesWritesOnlyForcedLevel() {
        String player = createUserAndLogin("it_b83_p2_" + suffix, Roles.PLAYER);

        // 夹具种族没有 T_RACE_ATTR 行 → 五项种族值按 0 读，属性合计正好 10（走既有属性校验）
        ResponseEntity<Map> resp = post("/api/characters", Map.of(
                "characterName", "只给属性的玩家卡",
                "gender", "M",
                "raceId", fixtureRaceId(),
                "level", 9,
                "strength", 2,
                "constitution", 4,
                "spirit", 2,
                "agility", 2,
                "charm", 0), player);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("level")).as("等级恒 1，属性照写").isEqualTo(1);
        assertThat(body.get("strength")).isEqualTo(2);
        assertThat(body.get("constitution")).isEqualTo(4);
        assertThat(body.get("maxHealthPoint")).as("生命上限 = 体质 4×10 + 等级 1（批次 96 / §89）").isEqualTo(41);
        assertThat(body.get("maxStaminaPoint")).as("体力上限 = 等级×2 + 敏捷 = 1×2 + 2").isEqualTo(4);
        assertThat(body.get("attrCap")).as("等级 1 → 属性上限 10").isEqualTo(10);
        assertThat(body.get("expToNextLevel")).as("等级 1 → 到下一级需 100").isEqualTo(100);
        assertThat(body.get("professionExpToNextLevel")).as("无职业 → 0（§88.2）").isEqualTo(0);
    }

    @Test
    void playerCreateWithoutNumbersWritesOnlyLevelOne() {
        String player = createUserAndLogin("it_b83_p3_" + suffix, Roles.PLAYER);

        ResponseEntity<Map> resp = post("/api/characters", Map.of(
                "characterName", "不给数值的玩家卡",
                "gender", "M",
                "raceId", fixtureRaceId()), player);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("level")).isEqualTo(1);
        assertThat(body.get("professionId")).isNull();
        assertThat(body.get("strength")).as("五属性列仍不写；视图按 §88.2 读成 0").isEqualTo(0);
        assertThat(body.get("attrCap")).as("等级直接算派生，不因属性为空而 null").isEqualTo(10);
        assertThat(body.get("expToNextLevel")).isEqualTo(100);
    }

    /**
     * 建卡请求里带一个**不存在**的职业 ID：职业被整体忽略 → **不报 40400**、建卡成功。
     * 这是「忽略」语义与「校验引用」语义的分界：玩家卡根本不会去引用那个职业。
     */
    @Test
    void playerCreateWithUnknownProfessionIsStillAccepted() {
        String player = createUserAndLogin("it_b83_p4_" + suffix, Roles.PLAYER);

        ResponseEntity<Map> resp = post("/api/characters", Map.of(
                "characterName", "职业 ID 不存在的玩家卡",
                "gender", "M",
                "raceId", fixtureRaceId(),
                "professionId", "it_no_such_profession_" + suffix), player);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("professionId")).isNull();
    }

    // ---------- ②：玩家卡编辑锁职业 ----------

    @Test
    void changingProfessionOnPlayerCardIsRejected() {
        String admin = createUserAndLogin("it_b83_adm2_" + suffix, Roles.ADMIN);
        String player = createUserAndLogin("it_b83_e1_" + suffix, Roles.PLAYER);
        String professionA = createProfession(admin, "锁定职业A");
        String cardId = createPlayerCard(player, "换职业负控");

        String response = putExpectError(cardId, player, professionA);
        assertThat(response).as("换职业的 40000 message 必须点名职业不可修改").contains("职业不可修改");
        assertThat(columnOf(cardId, "profession_id")).as("职业保持为空（没被偷偷写进去）").isNull();
    }

    @Test
    void clearingProfessionOnPlayerCardIsRejected() {
        String player = createUserAndLogin("it_b83_e2_" + suffix, Roles.PLAYER);
        String cardId = createPlayerCard(player, "清空职业负控");

        // 传空串 = 清空职业：与「当前值 null」不同（"" != null）→ 同样 40000。
        String response = putExpectError(cardId, player, "");
        assertThat(response).contains("职业不可修改");
    }

    @Test
    void editingPlayerCardWithSameProfessionIsAllowed() {
        String admin = createUserAndLogin("it_b83_adm3_" + suffix, Roles.ADMIN);
        String player = createUserAndLogin("it_b83_e3_" + suffix, Roles.PLAYER);
        String professionA = createProfession(admin, "锁定职业B");
        String cardId = createPlayerCard(player, "同职业放行");

        // 造一张「历史卡」：本批前带职业的玩家卡（服务层直接改库，模拟存量数据）
        jdbc.update("update public.t_character set profession_id = ? where character_id = ?",
                professionA, cardId);

        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("characterName", "改名后");
        patch.put("professionId", professionA);   // 与当前值相同 → 放行（职业被锁，但不算修改）
        ResponseEntity<Map> resp = put("/api/characters/" + cardId, patch, player);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("characterName")).isEqualTo("改名后");
        assertThat(body.get("professionId")).as("职业保持不变（历史卡不回溯）").isEqualTo(professionA);
    }

    // ---------- ④（批次 100 追加）：玩家卡改种族也重算上限 ----------

    /**
     * 玩家卡改种族 → 生命 / 精神上限按**新种族族值**重算，当前值不补满（§89.2）。
     *
     * <p>批次 100 把上限重算条件扩到 `raceId` 变化，这一支落在两类卡共用的
     * `CharacterService#updateOfKind` 上，所以玩家卡也生效。独立验证 P3-3 指出这属于
     * 「未声明的行为变更」；口径已在 `docs/接口契约.md` §92.2 写明，本用例把它钉住——
     * 别为了「只动 NPC」把正确行为改回去。
     *
     * <p>夹具：种族 A 族值 0、种族 B 体质族值 5 / 精神族值 4；玩家卡固定 1 级、
     * 建卡时五属性照收（体质 2 / 精神 1），所以上限从 2×10 + 1 = 21 / 1×10 + 1 = 11
     * 变成 21 + 5 = 26 / 11 + 4 = 15。
     */
    @Test
    void playerCardRaceChangeRecomputesCaps() {
        String admin = createUserAndLogin("it_b100_pcraceadm_" + suffix, Roles.ADMIN);
        String player = createUserAndLogin("it_b100_pcrace_" + suffix, Roles.PLAYER);
        String raceA = createRace(admin, "玩家卡种族A");
        String raceB = createRace(admin, "玩家卡种族B");
        ResponseEntity<Map> attrs = put("/api/race-attrs/" + raceB,
                Map.of("constitution", 5, "spirit", 4), admin);
        assertThat(attrs.getStatusCode()).as("写种族族值应当成功：%s", attrs.getBody()).isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> created = post("/api/characters", Map.of(
                "characterName", "换种族玩家卡_" + suffix,
                "gender", "M",
                "raceId", raceA,
                "strength", 2, "constitution", 2, "spirit", 1, "agility", 4, "charm", 1), player);
        assertThat(created.getStatusCode()).as("建玩家卡应当成功：%s", created.getBody()).isEqualTo(HttpStatus.OK);
        String cardId = data(created).get("characterId").toString();
        assertThat(columnOf(cardId, "max_health_point")).as("种族 A 族值 0：2×10 + 等级 1").isEqualTo(21);
        assertThat(columnOf(cardId, "max_spirit_point")).as("种族 A 族值 0：1×10 + 等级 1").isEqualTo(11);

        // 前置：把当前值打低，证明「重算只改上限、不补满」
        jdbc.update("update public.t_character set health_point = 7, spirit_point = 3 where character_id = ?",
                cardId);

        ResponseEntity<Map> resp = put("/api/characters/" + cardId, Map.of("raceId", raceB), player);
        assertThat(resp.getStatusCode()).as("玩家卡改种族应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);

        assertThat(columnOf(cardId, "max_health_point")).as("含新种族体质族值 5：21 + 5").isEqualTo(26);
        assertThat(columnOf(cardId, "max_spirit_point")).as("含新种族精神族值 4：11 + 4").isEqualTo(15);
        assertThat(columnOf(cardId, "health_point")).as("当前值不补满（§89.2）").isEqualTo(7);
        assertThat(columnOf(cardId, "spirit_point")).isEqualTo(3);
        assertThat(columnOf(cardId, "level")).as("等级仍固定 1（§80.1）").isEqualTo(1);
    }

    // ---------- ③：NPC 不受限制 ----------    @Test
    void npcCreateAndUpdateStillAcceptProfessionAndLevel() {
        String admin = createUserAndLogin("it_b83_adm4_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b83_shop_" + suffix);
        String professionA = createProfession(admin, "NPC职业A");
        String professionB = createProfession(admin, "NPC职业B");

        ResponseEntity<Map> created = post("/api/npc-characters", Map.of(
                "characterName", "带职业和等级的 NPC",
                "gender", "F",
                "raceId", fixtureRaceId(),
                "professionId", professionA,
                "level", 4), shop);

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(created);
        String npcId = body.get("characterId").toString();
        assertThat(body.get("professionId")).as("NPC 职业原样落库（不受批次 83 限制）").isEqualTo(professionA);
        assertThat(body.get("level")).as("NPC 等级原样落库").isEqualTo(4);
        assertThat(columnOf(npcId, "profession_id")).isEqualTo(professionA);
        assertThat(columnOf(npcId, "level")).isEqualTo(4);

        ResponseEntity<Map> updated = put("/api/npc-characters/" + npcId,
                Map.of("professionId", professionB), shop);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(updated).get("professionId")).as("NPC 改职业照旧放行").isEqualTo(professionB);
        assertThat(columnOf(npcId, "profession_id")).isEqualTo(professionB);
    }

    // ---------- 辅助 ----------

    /** 走玩家建卡端点，返回卡片 ID（等级恒 1、职业恒空）。 */    private String createPlayerCard(String token, String name) {
        ResponseEntity<Map> resp = post("/api/characters", Map.of(
                "characterName", name + "_" + suffix,
                "gender", "M",
                "raceId", fixtureRaceId()), token);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return data(resp).get("characterId").toString();
    }

    /** 发一次「预期被拒」的玩家卡编辑，断言 `400/40000`，返回错误 message。 */
    private String putExpectError(String cardId, String token, String professionId) {
        ResponseEntity<Map> resp = put("/api/characters/" + cardId,
                Map.of("professionId", professionId), token);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
        return String.valueOf(resp.getBody().get("message"));
    }

    /** 管理员建一条职业定义（走真实端点），返回 `professionId`。 */
    private String createProfession(String admin, String name) {
        ResponseEntity<Map> resp = post("/api/professions",
                Map.of("professionName", name + "_" + suffix), admin);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return data(resp).get("professionId").toString();
    }

    /** 管理员建一条种族定义（走真实端点），返回 `raceId`。 */
    private String createRace(String admin, String name) {
        ResponseEntity<Map> resp = post("/api/races",
                Map.of("raceName", name + "_" + suffix), admin);
        assertThat(resp.getStatusCode()).as("建种族应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("raceId").toString();
    }

    /** 直接读 `T_CHARACTER` 的一列（绕开响应视图）。 */
    private Object columnOf(String characterId, String columnName) {
        return jdbc.queryForObject(
                "select " + columnName + " from public.t_character where character_id = ?",
                Object.class, characterId);
    }
}
