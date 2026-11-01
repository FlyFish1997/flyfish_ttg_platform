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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 种族 / 职业定义接口的端到端测试（契约 §27.2 / §27.3 / §27.4，批次 20）。
 *
 * 判据编号对应 `.probe/BATCH20-KICKOFF.md` §6：
 * - **B1** 管理员建种族 / 职业并改名称与说明：200，响应含 id / 名称 / 说明 / 状态 / 时间；
 * - **B2** 非管理员（店家 / 玩家）调写接口 → `40300`，且 403 之后没有副作用；
 * - **B3** 未登录读 → `401` / `40100`；
 * - **B4** 列表默认只返回启用；管理员可看停用；非管理员传 `status=DISABLED` → `40300`；
 * - **B5** 详情 / 改 / 启停不存在的 ID → `40417`（种族）/ `40418`（职业）；启停幂等；
 * - **B6** 名称缺失 / 空白 / 超长、说明超长、`status` 过滤值非法 → `40000`；
 * - **B8** 引用校验不变：建 NPC 时指向不存在的种族 / 职业仍 `40400`；指向新建定义 → 200。
 *
 * **B7（演示种子幂等）不在这里**：它要跑 `DemoDataSeeder` 且必须不污染共享库，
 * 所以单独放在 {@link DemoRaceProfessionSeedTest}（独立库）。
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）：本类只断言"我造的在 / 不在"，
 * 不断言"列表里只有我造的"。
 */
class RaceProfessionDefinitionFlowTest extends AbstractApiTest {

    // ==================== B1：建 / 改 / 启停 ====================

    @Test
    void adminCreatesUpdatesAndTogglesDefinitions() {
        String admin = adminToken();

        // ---------- 种族 ----------
        ResponseEntity<Map> createdRace = post("/api/races",
                Map.of("raceName", "测试种族-" + suffix, "raceDesc", "测试用种族说明"), admin);
        assertThat(createdRace.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> race = data(createdRace);
        String raceId = race.get("raceId").toString();
        assertThat(raceId).as("raceId 由服务端生成").isNotBlank();
        assertThat(race.get("raceName")).isEqualTo("测试种族-" + suffix);
        assertThat(race.get("raceDesc")).isEqualTo("测试用种族说明");
        assertThat(race.get("status")).as("新定义一律启用").isEqualTo("ENABLED");
        assertThat(race.get("createdAt")).as("响应含创建时间").isNotNull();
        assertThat(race.get("updatedAt")).as("响应含最后修改时间").isNotNull();

        // 详情：登录即可读，字段一致
        assertThat(data(get("/api/races/" + raceId, admin)).get("raceName"))
                .isEqualTo("测试种族-" + suffix);

        // PUT 改名称 / 说明；**不含 status**，状态保持不变
        ResponseEntity<Map> updatedRace = put("/api/races/" + raceId,
                Map.of("raceName", "改名种族-" + suffix, "raceDesc", "改过的说明"), admin);
        assertThat(updatedRace.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(updatedRace).get("raceName")).isEqualTo("改名种族-" + suffix);
        assertThat(data(updatedRace).get("raceDesc")).isEqualTo("改过的说明");
        assertThat(data(updatedRace).get("status")).as("PUT 不碰状态").isEqualTo("ENABLED");

        // 落库：改过的字段真的写进了 T_RACE（不是只改响应）
        assertThat(jdbc.queryForObject(
                "select race_name from public.t_race where race_id = ?", String.class, raceId))
                .isEqualTo("改名种族-" + suffix);

        // 启停 + 幂等：重复停用 / 重复启用都不报错
        assertThat(data(post("/api/races/" + raceId + "/disable", null, admin)).get("status"))
                .isEqualTo("DISABLED");
        assertThat(post("/api/races/" + raceId + "/disable", null, admin).getStatusCode())
                .as("重复停用幂等").isEqualTo(HttpStatus.OK);
        assertThat(get("/api/races/" + raceId, admin).getStatusCode())
                .as("停用后详情仍可读").isEqualTo(HttpStatus.OK);
        assertThat(data(post("/api/races/" + raceId + "/enable", null, admin)).get("status"))
                .isEqualTo("ENABLED");
        assertThat(post("/api/races/" + raceId + "/enable", null, admin).getStatusCode())
                .as("重复启用幂等").isEqualTo(HttpStatus.OK);

        // ---------- 职业：与种族同一套 ----------
        ResponseEntity<Map> createdProfession = post("/api/professions",
                Map.of("professionName", "测试职业-" + suffix, "professionDesc", "测试用职业说明"), admin);
        assertThat(createdProfession.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> profession = data(createdProfession);
        String professionId = profession.get("professionId").toString();
        assertThat(professionId).as("professionId 由服务端生成").isNotBlank();
        assertThat(profession.get("professionName")).isEqualTo("测试职业-" + suffix);
        assertThat(profession.get("professionDesc")).isEqualTo("测试用职业说明");
        assertThat(profession.get("status")).isEqualTo("ENABLED");
        assertThat(profession.get("createdAt")).isNotNull();
        assertThat(profession.get("updatedAt")).isNotNull();

        assertThat(data(get("/api/professions/" + professionId, admin)).get("professionName"))
                .isEqualTo("测试职业-" + suffix);

        ResponseEntity<Map> updatedProfession = put("/api/professions/" + professionId,
                Map.of("professionName", "改名职业-" + suffix, "professionDesc", "改过的职业说明"), admin);
        assertThat(updatedProfession.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(updatedProfession).get("professionName")).isEqualTo("改名职业-" + suffix);
        assertThat(data(updatedProfession).get("professionDesc")).isEqualTo("改过的职业说明");
        assertThat(data(updatedProfession).get("status")).isEqualTo("ENABLED");

        assertThat(jdbc.queryForObject(
                "select profession_name from public.t_profession where profession_id = ?",
                String.class, professionId)).isEqualTo("改名职业-" + suffix);

        assertThat(data(post("/api/professions/" + professionId + "/disable", null, admin))
                .get("status")).isEqualTo("DISABLED");
        assertThat(post("/api/professions/" + professionId + "/disable", null, admin).getStatusCode())
                .as("重复停用幂等").isEqualTo(HttpStatus.OK);
        assertThat(get("/api/professions/" + professionId, admin).getStatusCode())
                .as("停用后详情仍可读").isEqualTo(HttpStatus.OK);
        assertThat(data(post("/api/professions/" + professionId + "/enable", null, admin))
                .get("status")).isEqualTo("ENABLED");
        assertThat(post("/api/professions/" + professionId + "/enable", null, admin).getStatusCode())
                .as("重复启用幂等").isEqualTo(HttpStatus.OK);
    }

    // ==================== B2：非管理员不能写 ====================

    /** 写接口只有管理员：店家 / 玩家在两张定义表的 4 个写端点上都是 `40300`。 */
    @Test
    void shopAndPlayerCannotWriteDefinitions() {
        String admin = adminToken();
        String raceId = createRace(admin, "非管理员目标种族-" + suffix);
        String professionId = createProfession(admin, "非管理员目标职业-" + suffix);
        String shop = createShopAndLogin("it_def_shop_" + suffix);
        String player = createUserAndLogin("it_def_ply_" + suffix, Roles.PLAYER);

        for (String token : List.of(shop, player)) {
            assertForbidden(post("/api/races", Map.of("raceName", "非管理员想建-" + suffix), token));
            assertForbidden(put("/api/races/" + raceId,
                    Map.of("raceName", "非管理员想改-" + suffix), token));
            assertForbidden(post("/api/races/" + raceId + "/enable", null, token));
            assertForbidden(post("/api/races/" + raceId + "/disable", null, token));

            assertForbidden(post("/api/professions",
                    Map.of("professionName", "非管理员想建-" + suffix), token));
            assertForbidden(put("/api/professions/" + professionId,
                    Map.of("professionName", "非管理员想改-" + suffix), token));
            assertForbidden(post("/api/professions/" + professionId + "/enable", null, token));
            assertForbidden(post("/api/professions/" + professionId + "/disable", null, token));
        }

        // 403 之后没有副作用：名字没被改、状态没被停
        assertThat(jdbc.queryForObject(
                "select race_name from public.t_race where race_id = ?", String.class, raceId))
                .isEqualTo("非管理员目标种族-" + suffix);
        assertThat(data(get("/api/races/" + raceId, admin)).get("status")).isEqualTo("ENABLED");
        assertThat(jdbc.queryForObject(
                "select profession_name from public.t_profession where profession_id = ?",
                String.class, professionId)).isEqualTo("非管理员目标职业-" + suffix);
        assertThat(data(get("/api/professions/" + professionId, admin)).get("status"))
                .isEqualTo("ENABLED");
    }

    // ==================== B3：读要登录 ====================

    /** 读接口要登录：匿名 → `401` / `40100`。 */
    @Test
    void anonymousCannotReadDefinitions() {
        ResponseEntity<Map> raceList = get("/api/races", null);
        assertThat(raceList.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(raceList.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
        assertThat(get("/api/races/whatever", null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        ResponseEntity<Map> professionList = get("/api/professions", null);
        assertThat(professionList.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(professionList.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
        assertThat(get("/api/professions/whatever", null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    // ==================== B4：列表的启用过滤 ====================

    @Test
    void listShowsOnlyEnabledAndAdminCanAskForDisabled() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_def_list_" + suffix);

        String enabledRace = createRace(admin, "启用种族-" + suffix);
        String disabledRace = createRace(admin, "停用种族-" + suffix);
        post("/api/races/" + disabledRace + "/disable", null, admin);

        String enabledProfession = createProfession(admin, "启用职业-" + suffix);
        String disabledProfession = createProfession(admin, "停用职业-" + suffix);
        post("/api/professions/" + disabledProfession + "/disable", null, admin);

        // 默认列表：只有启用的那个；停用的那个对谁都不出现
        assertThat(ids(get("/api/races", shop), "raceId"))
                .contains(enabledRace).doesNotContain(disabledRace);
        assertThat(ids(get("/api/races", admin), "raceId"))
                .contains(enabledRace).doesNotContain(disabledRace);
        assertThat(ids(get("/api/professions", shop), "professionId"))
                .contains(enabledProfession).doesNotContain(disabledProfession);
        assertThat(ids(get("/api/professions", admin), "professionId"))
                .contains(enabledProfession).doesNotContain(disabledProfession);

        // 管理员显式查停用项；店家查停用项 → 40300（契约 §27.1：管理员专属）
        assertThat(ids(get("/api/races?status=DISABLED", admin), "raceId")).contains(disabledRace);
        assertThat(ids(get("/api/professions?status=DISABLED", admin), "professionId"))
                .contains(disabledProfession);
        assertError(get("/api/races?status=DISABLED", shop),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertError(get("/api/professions?status=DISABLED", shop),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);

        // 显式 status=ENABLED 对店家是合法的（不是"带 status 就拒"）
        assertThat(ids(get("/api/races?status=ENABLED", shop), "raceId"))
                .contains(enabledRace).doesNotContain(disabledRace);

        // 启停即时生效：启用后立刻出现在默认列表
        post("/api/races/" + disabledRace + "/enable", null, admin);
        assertThat(ids(get("/api/races", shop), "raceId")).contains(disabledRace);
        post("/api/professions/" + disabledProfession + "/enable", null, admin);
        assertThat(ids(get("/api/professions", shop), "professionId")).contains(disabledProfession);

        // status 只接受两个字典码值（§27.4：过滤值非法 → 40000）
        assertParamInvalid(get("/api/races?status=DELETED", admin));
        assertParamInvalid(get("/api/professions?status=DELETED", admin));
    }

    // ==================== B5：不存在的 ID + 幂等 ====================

    /** 未知 ID：4 个按 id 定位的端点都是 `404` + 各自的码（种族 `40417` / 职业 `40418`）。 */
    @Test
    void unknownIdUsesDefinitionSpecificNotFoundCode() {
        String admin = adminToken();
        String missingRace = "it_missing_race_" + suffix;
        String missingProfession = "it_missing_profession_" + suffix;

        assertError(get("/api/races/" + missingRace, admin),
                HttpStatus.NOT_FOUND, ErrorCode.RACE_NOT_FOUND);
        assertError(put("/api/races/" + missingRace,
                        Map.of("raceName", "不存在-" + suffix), admin),
                HttpStatus.NOT_FOUND, ErrorCode.RACE_NOT_FOUND);
        assertError(post("/api/races/" + missingRace + "/enable", null, admin),
                HttpStatus.NOT_FOUND, ErrorCode.RACE_NOT_FOUND);
        assertError(post("/api/races/" + missingRace + "/disable", null, admin),
                HttpStatus.NOT_FOUND, ErrorCode.RACE_NOT_FOUND);

        assertError(get("/api/professions/" + missingProfession, admin),
                HttpStatus.NOT_FOUND, ErrorCode.PROFESSION_NOT_FOUND);
        assertError(put("/api/professions/" + missingProfession,
                        Map.of("professionName", "不存在-" + suffix), admin),
                HttpStatus.NOT_FOUND, ErrorCode.PROFESSION_NOT_FOUND);
        assertError(post("/api/professions/" + missingProfession + "/enable", null, admin),
                HttpStatus.NOT_FOUND, ErrorCode.PROFESSION_NOT_FOUND);
        assertError(post("/api/professions/" + missingProfession + "/disable", null, admin),
                HttpStatus.NOT_FOUND, ErrorCode.PROFESSION_NOT_FOUND);

        // 两个码互不串用：种族 ID 打到职业接口上仍是 40418（而不是 40417 / 40400）
        assertError(get("/api/professions/" + missingRace, admin),
                HttpStatus.NOT_FOUND, ErrorCode.PROFESSION_NOT_FOUND);
    }

    // ==================== B6：字段校验 ====================

    /** 名称 / 说明 / status 的字段规则（契约 §27.3 / §27.4）：全部 `40000`。 */
    @Test
    void fieldsAreValidated() {
        String admin = adminToken();

        // 名称缺失 / 空白 / 超长
        assertParamInvalid(post("/api/races", Map.of("raceDesc", "没有名字"), admin));
        assertParamInvalid(post("/api/races", Map.of("raceName", "   "), admin));
        assertParamInvalid(post("/api/races", Map.of("raceName", "长".repeat(201)), admin));
        assertParamInvalid(post("/api/professions", Map.of("professionDesc", "没有名字"), admin));
        assertParamInvalid(post("/api/professions", Map.of("professionName", "   "), admin));
        assertParamInvalid(post("/api/professions",
                Map.of("professionName", "长".repeat(201)), admin));

        // 说明超长
        Map<String, Object> tooLongRaceDesc = new HashMap<>();
        tooLongRaceDesc.put("raceName", "长说明种族-" + suffix);
        tooLongRaceDesc.put("raceDesc", "字".repeat(2001));
        assertParamInvalid(post("/api/races", tooLongRaceDesc, admin));

        Map<String, Object> tooLongProfessionDesc = new HashMap<>();
        tooLongProfessionDesc.put("professionName", "长说明职业-" + suffix);
        tooLongProfessionDesc.put("professionDesc", "字".repeat(2001));
        assertParamInvalid(post("/api/professions", tooLongProfessionDesc, admin));

        // PUT 同一套字段规则：名称必填（整体替换，不是"不传就不改"）
        String raceId = createRace(admin, "校验目标种族-" + suffix);
        assertParamInvalid(put("/api/races/" + raceId, Map.of(), admin));
        assertParamInvalid(put("/api/races/" + raceId, Map.of("raceName", "  "), admin));
        assertParamInvalid(put("/api/races/" + raceId, Map.of("raceName", "长".repeat(201)), admin));

        String professionId = createProfession(admin, "校验目标职业-" + suffix);
        assertParamInvalid(put("/api/professions/" + professionId, Map.of(), admin));
        assertParamInvalid(put("/api/professions/" + professionId,
                Map.of("professionName", "  "), admin));
        assertParamInvalid(put("/api/professions/" + professionId,
                Map.of("professionName", "长".repeat(201)), admin));

        // 名称 200 + 说明 2000 是边界内的合法值
        Map<String, Object> boundaryRace = new HashMap<>();
        boundaryRace.put("raceName", "边".repeat(200));
        boundaryRace.put("raceDesc", "字".repeat(2000));
        assertThat(post("/api/races", boundaryRace, admin).getStatusCode())
                .as("边界值应当合法").isEqualTo(HttpStatus.OK);
        Map<String, Object> boundaryProfession = new HashMap<>();
        boundaryProfession.put("professionName", "边".repeat(200));
        boundaryProfession.put("professionDesc", "字".repeat(2000));
        assertThat(post("/api/professions", boundaryProfession, admin).getStatusCode())
                .as("边界值应当合法").isEqualTo(HttpStatus.OK);

        // 说明可以不传（可选字段）
        assertThat(post("/api/races", Map.of("raceName", "无说明种族-" + suffix), admin)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(post("/api/professions",
                Map.of("professionName", "无说明职业-" + suffix), admin)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    // ==================== B8：引用校验不变 ====================

    /**
     * 建 NPC 时的 `raceId` / `professionId` 校验口径**不变**（契约 §27.7）：
     * - 指向不存在的 ID → `40400`（通用 NOT_FOUND，不是 40417 / 40418）；
     * - 指向本批新建的定义 → 200。
     */
    @Test
    void npcCreationReferenceValidationIsUnchanged() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_def_npc_" + suffix);

        // 指向不存在 → 仍是 40400（与批次 20 之前的口径一字不差）
        // 批次 63 起 gender 必填，所以这里补上，让拒绝点落在「种族 / 职业不存在」这一条上
        assertError(post("/api/npc-characters", Map.of(
                        "characterName", "不存在种族-" + suffix,
                        "gender", "M",
                        "raceId", "it_missing_race_" + suffix), shop),
                HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND);
        assertError(post("/api/npc-characters", Map.of(
                        "characterName", "不存在职业-" + suffix,
                        "gender", "M",
                        "raceId", fixtureRaceId(),
                        "professionId", "it_missing_prof_" + suffix), shop),
                HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND);

        // 指向本批新建的定义 → 200，且响应原样带回两个 ID
        String raceId = createRace(admin, "可引用种族-" + suffix);
        String professionId = createProfession(admin, "可引用职业-" + suffix);
        ResponseEntity<Map> created = post("/api/npc-characters", Map.of(
                "characterName", "带种族职业的 NPC-" + suffix,
                "gender", "M",
                "raceId", raceId,
                "professionId", professionId), shop);
        assertThat(created.getStatusCode()).as("引用的定义真实存在 → 建卡成功")
                .isEqualTo(HttpStatus.OK);
        assertThat(data(created).get("raceId")).isEqualTo(raceId);
        assertThat(data(created).get("professionId")).isEqualTo(professionId);

        // 停用不影响"引用存在"：停用只是下拉不再出现，不是删除（§27.8）
        post("/api/races/" + raceId + "/disable", null, admin);
        assertThat(post("/api/npc-characters", Map.of(
                        "characterName", "引用停用种族的 NPC-" + suffix,
                        "gender", "M",
                        "raceId", raceId), shop).getStatusCode())
                .as("停用的定义仍可被引用（存在性校验不看状态）").isEqualTo(HttpStatus.OK);
    }

    // ==================== 批次 29：职业的 skillSlotLimit（契约 §36.2 / §36.3）====================

    /**
     * `ProfessionView` 追加 `skillSlotLimit`（**既有 6 字段 + 1**）；`RaceView` 不变。
     *
     * 三个点分开验，能区分三种错法：① 建职业不传时没落缺省（响应 null / 0 而不是 3）；
     * ② 只写侧缺省、读侧不兜底（库里为空的旧职业读出 null——它必须读成 3）；
     * ③ 顺手把字段加到了 `RaceView` 上（种族没有装配上限）。
     */
    @Test
    void professionViewCarriesSkillSlotLimit() {
        String admin = adminToken();

        Map<String, Object> created = data(post("/api/professions",
                Map.of("professionName", "装配上限职业-" + suffix), admin));
        assertThat(created.get("skillSlotLimit")).as("不传时缺省 3").isEqualTo(3);
        // 视图形状是契约的一部分：既有 6 字段 + skillSlotLimit
        assertThat(created.keySet()).containsExactlyInAnyOrder(
                "professionId", "professionName", "professionDesc", "skillSlotLimit",
                "status", "createdAt", "updatedAt");

        // 库内为空按 3 读：直接落一行 skill_slot_limit = null 的"旧职业"（批次 29 之前的行）
        String legacyId = "it_legacy_prof_" + suffix;
        jdbc.update("insert into public.t_profession "
                        + "(profession_id, profession_name, status, created_at, updated_at) "
                        + "values (?, ?, 'ENABLED', current_timestamp, current_timestamp)",
                legacyId, "旧职业-" + suffix);
        assertThat(data(get("/api/professions/" + legacyId, admin)).get("skillSlotLimit"))
                .as("库内为空按 3 读（§36.2）").isEqualTo(3);

        // 新建时真的把 3 落库（不是只靠读侧兜底）
        assertThat(jdbc.queryForObject(
                "select skill_slot_limit from public.t_profession where profession_id = ?",
                Integer.class, created.get("professionId"))).isEqualTo(3);

        // 对照：RaceView 没有这个字段（种族不设装配上限）
        String raceId = createRace(admin, "对照种族-" + suffix);
        assertThat(data(get("/api/races/" + raceId, admin)))
                .as("RaceView 不变").doesNotContainKey("skillSlotLimit");
    }

    /**
     * `SaveProfessionRequest.skillSlotLimit`：0~99 合法（**0 有意义**：不能装配技能），
     * 越界 → `40000`；PUT 是整体替换——不传就是缺省 3，不是"保留旧值"。
     */
    @Test
    void professionSkillSlotLimitIsValidatedAndReplaced() {
        String admin = adminToken();

        // 边界 0 / 99 合法；越界 100 / -1 拒绝
        assertThat(data(post("/api/professions", Map.of(
                "professionName", "零上限职业-" + suffix, "skillSlotLimit", 0), admin))
                .get("skillSlotLimit")).as("0 = 不能装配技能，是合法值").isEqualTo(0);
        assertThat(data(post("/api/professions", Map.of(
                "professionName", "满上限职业-" + suffix, "skillSlotLimit", 99), admin))
                .get("skillSlotLimit")).isEqualTo(99);
        assertParamInvalid(post("/api/professions", Map.of(
                "professionName", "超上限职业-" + suffix, "skillSlotLimit", 100), admin));
        assertParamInvalid(post("/api/professions", Map.of(
                "professionName", "负上限职业-" + suffix, "skillSlotLimit", -1), admin));

        // PUT：改成 2 生效；再不传 → 整体替换成缺省 3
        String professionId = createProfession(admin, "装配上限改-" + suffix);
        assertThat(data(put("/api/professions/" + professionId, Map.of(
                "professionName", "改名职业-" + suffix, "skillSlotLimit", 2), admin))
                .get("skillSlotLimit")).isEqualTo(2);
        assertThat(data(put("/api/professions/" + professionId, Map.of(
                "professionName", "再改名职业-" + suffix), admin)).get("skillSlotLimit"))
                .as("PUT 不传 = 缺省 3（整体替换，不是保留旧值）").isEqualTo(3);
        assertThat(jdbc.queryForObject(
                "select skill_slot_limit from public.t_profession where profession_id = ?",
                Integer.class, professionId)).isEqualTo(3);

        // PUT 同样校验越界
        assertParamInvalid(put("/api/professions/" + professionId, Map.of(
                "professionName", "越界职业-" + suffix, "skillSlotLimit", 100), admin));
    }

    // ==================== 辅助 ====================

    private String adminToken() {
        return createUserAndLogin("it_def_admin_" + suffix, Roles.ADMIN);
    }

    /** 建一条种族定义并返回 raceId（断言 200——建失败时后面的断言会指错方向）。 */
    private String createRace(String token, String raceName) {
        ResponseEntity<Map> resp = post("/api/races", Map.of("raceName", raceName), token);
        assertThat(resp.getStatusCode()).as("建种族应当成功：%s", raceName).isEqualTo(HttpStatus.OK);
        return data(resp).get("raceId").toString();
    }

    private String createProfession(String token, String professionName) {
        ResponseEntity<Map> resp = post("/api/professions",
                Map.of("professionName", professionName), token);
        assertThat(resp.getStatusCode()).as("建职业应当成功：%s", professionName)
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("professionId").toString();
    }

    private List<String> ids(ResponseEntity<Map> resp, String idField) {
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<String> ids = new ArrayList<>();
        for (Map<String, Object> row : dataList(resp)) {
            ids.add(row.get(idField).toString());
        }
        return ids;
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
