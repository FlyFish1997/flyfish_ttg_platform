package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 种族 / 职业自带能力清单接口的端到端测试（契约 §36.3 / §36.4）。
 *
 * 判据主线：
 * - **C1** 种族清单：GET 空 → PUT `{talentIds, skillIds}` → GET 回显（嵌定义视图）；
 *   **整体替换不删行**：移出列表的行置 `DISABLED`、重新加入**复用同一行**（行 id 不变）；
 * - **C2** 职业清单与种族同形（`40418` 换 `40417`）；
 * - **C3** 请求内重复 id / 空 id → `40000`；两列可空（null 与 `[]` 都 = 清空）；
 * - **C4** id 不存在 → `40422` / `40423`，且**整单回滚**（前面的合法 id 不会写进去）；
 * - **C5** 定义已停用不能加入 → `40000`；
 * - **C6** owner 不存在 → `40417` / `40418`；
 * - **C7** 读要登录、写只有管理员（匿名 `401` / 非管理员 `40300`）；
 * - **C8** GET 只出**行状态启用**的；但**定义已停用仍按原状态返回**（两个过滤器别混）。
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离；C8 需要构造"行启用但定义停用"的组合，
 * 所以直接落一行 `T_RACE_ABILITY`（接口本身不允许加停用定义）。
 */
class AbilityListFlowTest extends AbstractApiTest {

    // ==================== C1：种族清单整体替换 + 不删行 ====================

    @Test
    void raceAbilitiesAreReplacedWithoutDeletingRows() {
        String admin = adminToken();
        String raceId = createRace(admin, "自带种族-" + suffix);
        String talentId = createTalent(admin, "自带天赋-" + suffix);
        String skillId = createSkill(admin, "自带技能-" + suffix);
        String path = "/api/races/" + raceId + "/abilities";

        // 初始：空清单（两个数组都在，不是 null）
        Map<String, Object> before = data(get(path, admin));
        assertThat(before.get("raceId")).isEqualTo(raceId);
        assertThat(idsOf(before, "talents", "talentId")).isEmpty();
        assertThat(idsOf(before, "skills", "skillId")).isEmpty();

        // PUT 整体替换 → GET 回显；定义视图直接嵌进来（维护页不用再查一次）
        Map<String, Object> saved = saveAbilities(admin, path,
                List.of(talentId), List.of(skillId));
        assertThat(idsOf(saved, "talents", "talentId")).containsExactly(talentId);
        assertThat(idsOf(saved, "skills", "skillId")).containsExactly(skillId);
        assertThat(namesOf(saved, "talents", "talentName")).containsExactly("自带天赋-" + suffix);
        assertThat(namesOf(saved, "skills", "skillName")).containsExactly("自带技能-" + suffix);
        assertThat(rowsOf(raceId, "TALENT", null)).hasSize(1);
        assertThat(rowsOf(raceId, "SKILL", null)).hasSize(1);

        // 记住行 id：后面"重新加入复用同一行"要拿它比对
        String talentRowId = rowsOf(raceId, "TALENT", null).get(0).get("RACE_ABILITY_ID").toString();
        String skillRowId = rowsOf(raceId, "SKILL", null).get(0).get("RACE_ABILITY_ID").toString();

        // 整体替换：把天赋移出列表（技能保留）→ 天赋行置 DISABLED，行还在（不删）
        saveAbilities(admin, path, List.of(), List.of(skillId));
        Map<String, Object> afterRemove = data(get(path, admin));
        assertThat(idsOf(afterRemove, "talents", "talentId")).isEmpty();
        assertThat(idsOf(afterRemove, "skills", "skillId")).containsExactly(skillId);
        assertThat(rowsOf(raceId, "TALENT", null)).as("行不能物理删除").hasSize(1);
        assertThat(rowsOf(raceId, "TALENT", null).get(0).get("STATUS")).isEqualTo("DISABLED");
        assertThat(rowsOf(raceId, "SKILL", null).get(0).get("STATUS")).isEqualTo("ENABLED");

        // 重新加入天赋 → 复用同一行（id 不变、不新增行）
        saveAbilities(admin, path, List.of(talentId), List.of(skillId));
        assertThat(rowsOf(raceId, "TALENT", null)).as("重新加入不应新增行").hasSize(1);
        assertThat(rowsOf(raceId, "TALENT", null).get(0).get("RACE_ABILITY_ID"))
                .as("复用同一行（不是删了再插）").isEqualTo(talentRowId);
        assertThat(rowsOf(raceId, "TALENT", null).get(0).get("STATUS")).isEqualTo("ENABLED");
        assertThat(idsOf(data(get(path, admin)), "talents", "talentId")).containsExactly(talentId);
        assertThat(rowsOf(raceId, "SKILL", null).get(0).get("RACE_ABILITY_ID")).isEqualTo(skillRowId);

        // 两列都清空（[]）→ 两行都 DISABLED，但都还在
        Map<String, Object> cleared = saveAbilities(admin, path, List.of(), List.of());
        assertThat(idsOf(cleared, "talents", "talentId")).isEmpty();
        assertThat(idsOf(cleared, "skills", "skillId")).isEmpty();
        assertThat(rowsOf(raceId, "TALENT", null)).hasSize(1);
        assertThat(rowsOf(raceId, "SKILL", null)).hasSize(1);
        assertThat(rowsOf(raceId, "TALENT", "ENABLED")).isEmpty();
        assertThat(rowsOf(raceId, "SKILL", "ENABLED")).isEmpty();
    }

    // ==================== C2：职业清单同形 ====================

    @Test
    void professionAbilitiesAreReplacedWithoutDeletingRows() {
        String admin = adminToken();
        String professionId = createProfession(admin, "自带职业-" + suffix);
        String talentId = createTalent(admin, "职业自带天赋-" + suffix);
        String skillId = createSkill(admin, "职业自带技能-" + suffix);
        String path = "/api/professions/" + professionId + "/abilities";

        Map<String, Object> saved = saveAbilities(admin, path,
                List.of(talentId), List.of(skillId));
        assertThat(saved.get("professionId")).isEqualTo(professionId);
        assertThat(idsOf(saved, "talents", "talentId")).containsExactly(talentId);
        assertThat(idsOf(saved, "skills", "skillId")).containsExactly(skillId);
        assertThat(professionRows(professionId, "TALENT", null)).hasSize(1);
        assertThat(professionRows(professionId, "SKILL", null)).hasSize(1);

        // 移出技能 → 行停用不删除；再移回来复用
        String skillRowId = professionRows(professionId, "SKILL", null).get(0)
                .get("PROFESSION_ABILITY_ID").toString();
        saveAbilities(admin, path, List.of(talentId), List.of());
        assertThat(professionRows(professionId, "SKILL", null)).hasSize(1);
        assertThat(professionRows(professionId, "SKILL", null).get(0).get("STATUS"))
                .isEqualTo("DISABLED");

        saveAbilities(admin, path, List.of(talentId), List.of(skillId));
        assertThat(professionRows(professionId, "SKILL", null)).hasSize(1);
        assertThat(professionRows(professionId, "SKILL", null).get(0)
                .get("PROFESSION_ABILITY_ID")).isEqualTo(skillRowId);
        assertThat(idsOf(data(get(path, admin)), "skills", "skillId")).containsExactly(skillId);
    }

    // ==================== C3：重复 / 空 id / 两列可空 ====================

    /**
     * 请求内重复 id → `40000`、空 id → `40000`（不能让 `findById(null)` 掉成 500）；
     * 两列都缺省（`{}`）= 清空、不是错误——契约 §36.3「两列都可空」。
     */
    @Test
    void duplicateAndBlankIdsAreRejected() {
        String admin = adminToken();
        String raceId = createRace(admin, "重复校验种族-" + suffix);
        String talentId = createTalent(admin, "重复校验天赋-" + suffix);
        String path = "/api/races/" + raceId + "/abilities";

        saveAbilities(admin, path, List.of(talentId), List.of());

        // 同一列表里重复
        assertParamInvalid(put(path, abilitiesBody(List.of(talentId, talentId), List.of()), admin));
        // 空字符串 id / null id
        assertParamInvalid(put(path, abilitiesBody(List.of(""), List.of()), admin));
        assertParamInvalid(put(path, abilitiesBody(null, List.of("  ")), admin));

        // 没有副作用：清单仍是原来那条
        assertThat(idsOf(data(get(path, admin)), "talents", "talentId")).containsExactly(talentId);

        // 两列都缺省 = 清空（200），行停用但保留
        Map<String, Object> cleared = data(put(path, new HashMap<>(), admin));
        assertThat(idsOf(cleared, "talents", "talentId")).isEmpty();
        assertThat(rowsOf(raceId, "TALENT", null)).hasSize(1);
        assertThat(rowsOf(raceId, "TALENT", null).get(0).get("STATUS")).isEqualTo("DISABLED");
    }

    // ==================== C4：id 不存在 → 40422 / 40423，整单回滚 ====================

    @Test
    void missingIdsAreRejectedAndNothingIsWritten() {
        String admin = adminToken();
        String raceId = createRace(admin, "缺 id 种族-" + suffix);
        String professionId = createProfession(admin, "缺 id 职业-" + suffix);
        String talentId = createTalent(admin, "合法天赋-" + suffix);
        String racePath = "/api/races/" + raceId + "/abilities";
        String professionPath = "/api/professions/" + professionId + "/abilities";
        String missingTalent = "it_missing_talent_" + suffix;
        String missingSkill = "it_missing_skill_" + suffix;

        // 天赋 id 不存在 → 40422；技能 id 不存在 → 40423（种族 / 职业都一样）
        assertError(put(racePath, abilitiesBody(List.of(missingTalent), List.of()), admin),
                HttpStatus.NOT_FOUND, ErrorCode.TALENT_NOT_FOUND);
        assertError(put(racePath, abilitiesBody(List.of(), List.of(missingSkill)), admin),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);
        assertError(put(professionPath, abilitiesBody(List.of(missingTalent), List.of()), admin),
                HttpStatus.NOT_FOUND, ErrorCode.TALENT_NOT_FOUND);
        assertError(put(professionPath, abilitiesBody(List.of(), List.of(missingSkill)), admin),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);

        // 整单不写：合法天赋 + 不存在的技能一起传 → 40423，**校验先于写入**，天赋那半截也不能落库
        assertError(put(racePath,
                        abilitiesBody(List.of(talentId), List.of(missingSkill)), admin),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);
        assertThat(rowsOf(raceId, "TALENT", null))
                .as("校验失败时不能先写一半（先校验后写入）").isEmpty();
        assertThat(professionRows(professionId, "TALENT", null)).isEmpty();
    }

    // ==================== C5：定义停用不能加入 ====================

    /**
     * 自带清单只收**启用**定义（`40000`）：能区分"只看存在不看状态"（停用定义会被加进去）
     * 与"报 404"（定义其实存在，只是不能作为来源）。
     */
    @Test
    void disabledDefinitionsCannotBeAdded() {
        String admin = adminToken();
        String raceId = createRace(admin, "停用定义种族-" + suffix);
        String talentId = createTalent(admin, "将被停用天赋-" + suffix);
        String skillId = createSkill(admin, "将被停用技能-" + suffix);
        post("/api/talents/" + talentId + "/disable", null, admin);
        post("/api/skills/" + skillId + "/disable", null, admin);
        String path = "/api/races/" + raceId + "/abilities";

        assertParamInvalid(put(path, abilitiesBody(List.of(talentId), List.of()), admin));
        assertParamInvalid(put(path, abilitiesBody(List.of(), List.of(skillId)), admin));
        assertThat(rowsOf(raceId, "TALENT", null)).isEmpty();
        assertThat(rowsOf(raceId, "SKILL", null)).isEmpty();
    }

    // ==================== C6：owner 不存在 ====================

    @Test
    void unknownOwnerUsesOwnerSpecificNotFoundCode() {
        String admin = adminToken();
        String missingRace = "it_missing_race_" + suffix;
        String missingProfession = "it_missing_prof_" + suffix;

        assertError(get("/api/races/" + missingRace + "/abilities", admin),
                HttpStatus.NOT_FOUND, ErrorCode.RACE_NOT_FOUND);
        assertError(put("/api/races/" + missingRace + "/abilities",
                        abilitiesBody(List.of(), List.of()), admin),
                HttpStatus.NOT_FOUND, ErrorCode.RACE_NOT_FOUND);
        assertError(get("/api/professions/" + missingProfession + "/abilities", admin),
                HttpStatus.NOT_FOUND, ErrorCode.PROFESSION_NOT_FOUND);
        assertError(put("/api/professions/" + missingProfession + "/abilities",
                        abilitiesBody(List.of(), List.of()), admin),
                HttpStatus.NOT_FOUND, ErrorCode.PROFESSION_NOT_FOUND);

        // 两个码不串用：种族 id 打到职业端点仍是 40418
        String raceId = createRace(admin, "串用校验种族-" + suffix);
        assertError(get("/api/professions/" + raceId + "/abilities", admin),
                HttpStatus.NOT_FOUND, ErrorCode.PROFESSION_NOT_FOUND);
    }

    // ==================== C7：谁能读 / 谁能写 ====================

    @Test
    void anonymousCannotReadAndNonAdminCannotReplace() {
        String admin = adminToken();
        String raceId = createRace(admin, "权限种族-" + suffix);
        String professionId = createProfession(admin, "权限职业-" + suffix);
        String talentId = createTalent(admin, "权限天赋-" + suffix);

        // 匿名读 → 401（四个端点都只要求登录）
        assertThat(get("/api/races/" + raceId + "/abilities", null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(get("/api/professions/" + professionId + "/abilities", null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        // 非管理员写 → 40300（店家 / 玩家各打一遍）
        String shop = createShopAndLogin("it_ab_shop_" + suffix);
        String player = createUserAndLogin("it_ab_ply_" + suffix, Roles.PLAYER);
        for (String token : List.of(shop, player)) {
            assertForbidden(put("/api/races/" + raceId + "/abilities",
                    abilitiesBody(List.of(talentId), List.of()), token));
            assertForbidden(put("/api/professions/" + professionId + "/abilities",
                    abilitiesBody(List.of(talentId), List.of()), token));
        }
        assertThat(rowsOf(raceId, "TALENT", null)).as("403 之后没有副作用").isEmpty();
        assertThat(professionRows(professionId, "TALENT", null)).isEmpty();

        // 登录玩家可读（含空清单）
        assertThat(get("/api/races/" + raceId + "/abilities", player).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(get("/api/professions/" + professionId + "/abilities", player).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    // ==================== C8：GET 的两个过滤器别混 ====================

    /**
     * GET 的过滤条件是**清单行**的 `status = ENABLED`，不是定义的状态。
     *
     * 两个错法靠这条区分：
     * ① 行停用了却还出现在 GET 里（漏了行状态过滤）；
     * ② 定义停用了、行还是启用，GET 却把定义藏起来（把定义状态当过滤器）——
     *    契约 §36.3 明说"定义可能已停用，按定义原状态返回"。
     */
    @Test
    void getFiltersEnabledRowsButKeepsDisabledDefinitionStatus() {
        String admin = adminToken();
        String enabledTalent = createTalent(admin, "启用定义天赋-" + suffix);
        String disabledTalent = createTalent(admin, "停用定义天赋-" + suffix);
        post("/api/talents/" + disabledTalent + "/disable", null, admin);

        // 种族 A：行启用（合法写入）+ 直接落一条行停用的
        String raceA = createRace(admin, "行过滤种族-" + suffix);
        saveAbilities(admin, "/api/races/" + raceA + "/abilities",
                List.of(enabledTalent), List.of());
        insertRaceAbility(raceA, "TALENT", disabledTalent, "DISABLED");

        Map<String, Object> viewA = data(get("/api/races/" + raceA + "/abilities", admin));
        assertThat(idsOf(viewA, "talents", "talentId"))
                .as("只出行状态启用的：停用行不能出现").containsExactly(enabledTalent);

        // 种族 B：直接落一条"行启用但定义停用"的（接口不允许，构造出来）
        String raceB = createRace(admin, "定义状态种族-" + suffix);
        insertRaceAbility(raceB, "TALENT", disabledTalent, "ENABLED");

        Map<String, Object> viewB = data(get("/api/races/" + raceB + "/abilities", admin));
        assertThat(idsOf(viewB, "talents", "talentId"))
                .as("行启用就要出现，即使定义已停用").containsExactly(disabledTalent);
        assertThat(talentStatusOf(viewB)).as("定义按原状态返回")
                .containsExactly("DISABLED");
    }

    // ==================== 辅助 ====================

    private String adminToken() {
        return createUserAndLogin("it_ab_admin_" + suffix, Roles.ADMIN);
    }

    private Map<String, Object> abilitiesBody(List<String> talentIds, List<String> skillIds) {
        Map<String, Object> body = new HashMap<>();
        body.put("talentIds", talentIds);
        body.put("skillIds", skillIds);
        return body;
    }

    /** PUT 自带清单并返回响应 data（断言 200）。 */
    private Map<String, Object> saveAbilities(String admin, String path,
                                              List<String> talentIds, List<String> skillIds) {
        ResponseEntity<Map> resp = put(path, abilitiesBody(talentIds, skillIds), admin);
        assertThat(resp.getStatusCode()).as("保存自带清单应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private String createRace(String admin, String raceName) {
        ResponseEntity<Map> resp = post("/api/races", Map.of("raceName", raceName), admin);
        assertThat(resp.getStatusCode()).as("建种族应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("raceId").toString();
    }

    private String createProfession(String admin, String professionName) {
        ResponseEntity<Map> resp = post("/api/professions",
                Map.of("professionName", professionName), admin);
        assertThat(resp.getStatusCode()).as("建职业应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("professionId").toString();
    }

    private String createTalent(String admin, String talentName) {
        Map<String, Object> body = new HashMap<>();
        body.put("talentName", talentName);
        body.put("talentType", "GENERAL");
        body.put("talentLevel", 1);
        ResponseEntity<Map> resp = post("/api/talents", body, admin);
        assertThat(resp.getStatusCode()).as("建天赋应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("talentId").toString();
    }

    private String createSkill(String admin, String skillName) {
        Map<String, Object> body = new HashMap<>();
        body.put("skillName", skillName);
        body.put("skillType", "ACTIVE");
        body.put("skillLevel", 1);
        body.put("costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 1)));
        ResponseEntity<Map> resp = post("/api/skills", body, admin);
        assertThat(resp.getStatusCode()).as("建技能应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("skillId").toString();
    }

    /** 直接落一行种族自带清单（构造"行启用但定义停用"或"行停用"的组合，接口不允许这么写）。 */
    private void insertRaceAbility(String raceId, String abilityType, String abilityId, String status) {
        jdbc.update("insert into public.t_race_ability "
                        + "(race_ability_id, race_id, ability_type, ability_id, status,"
                        + " created_at, updated_at) "
                        + "values (?, ?, ?, ?, ?, current_timestamp, current_timestamp)",
                UserService.newId(), raceId, abilityType, abilityId, status);
    }

    /** 某种族某类型的行（status 为 null = 不过滤状态），按 ability_id 升序。 */
    private List<Map<String, Object>> rowsOf(String raceId, String abilityType, String status) {
        if (status == null) {
            return jdbc.queryForList("select race_ability_id, ability_id, status "
                    + "from public.t_race_ability where race_id = ? and ability_type = ? "
                    + "order by ability_id", raceId, abilityType);
        }
        return jdbc.queryForList("select race_ability_id, ability_id, status "
                + "from public.t_race_ability where race_id = ? and ability_type = ? and status = ? "
                + "order by ability_id", raceId, abilityType, status);
    }

    /** 某职业某类型的行（status 为 null = 不过滤状态）。 */
    private List<Map<String, Object>> professionRows(String professionId, String abilityType,
                                                     String status) {
        if (status == null) {
            return jdbc.queryForList("select profession_ability_id, ability_id, status "
                    + "from public.t_profession_ability where profession_id = ? and ability_type = ? "
                    + "order by ability_id", professionId, abilityType);
        }
        return jdbc.queryForList("select profession_ability_id, ability_id, status "
                + "from public.t_profession_ability where profession_id = ? and ability_type = ? "
                + "and status = ? order by ability_id", professionId, abilityType, status);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listOf(Map<String, Object> view, String field) {
        Object value = view.get(field);
        assertThat(value).as("视图应带 %s 数组", field).isInstanceOf(List.class);
        return (List<Map<String, Object>>) value;
    }

    private List<String> idsOf(Map<String, Object> view, String field, String idField) {
        return listOf(view, field).stream().map(row -> row.get(idField).toString()).toList();
    }

    private List<String> namesOf(Map<String, Object> view, String field, String nameField) {
        return listOf(view, field).stream().map(row -> row.get(nameField).toString()).toList();
    }

    private List<String> talentStatusOf(Map<String, Object> view) {
        return listOf(view, "talents").stream().map(row -> row.get("status").toString()).toList();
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
