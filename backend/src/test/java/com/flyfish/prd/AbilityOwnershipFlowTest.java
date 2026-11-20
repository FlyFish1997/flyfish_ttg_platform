package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 技能 / 天赋定义的**归属与可见范围**端到端测试（接口契约 §68.3 / §68.4，
 * 业务规则契约 §26 R1、R2、R5）。
 *
 * 与 {@link SkillFlowTest} / {@link TalentFlowTest} 的分工：那两个类守字段规则与状态机，
 * 本类只守**谁能写、谁看得见**这两件事——它们是本批新增的两条规则，且判序本身就是判据。
 *
 * 判据（每条都成对做，技能与天赋各一轮）：
 * - **①** 店家建自己的定义 → `creatorId` = 自己（响应 / 详情 / 列表 / 落库四处一致）；
 * - **②** 店家改别人的 → `40302`；
 * - **③** 管理员改店家的 → 200（管理员放行全部）；
 * - **④** `creator_id = NULL` 的历史行：店家一律 `40302`（空**不是**公共内容），管理员可改；
 * - **⑤** 列表按组过滤：同组店家互见、别组店家看不见（两侧都 NULL 视为同组）；
 * - **⑥** 玩家只看「管理员的 + 本组店家的」；
 * - **⑦** 范围外详情 → `40423` / `40422`（**不区分**「不存在」与「不可见」）；
 * - 附加判序：**归属（`40302`）先于字段校验（`40000`）**，不存在（404）又在归属之前。
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）：只断言"我造的在 / 不在"。
 */
class AbilityOwnershipFlowTest extends AbstractApiTest {

    // ==================== ① 创建者归属 ====================

    /**
     * 店家建自己的技能 → `creatorId` = 自己，且**请求体里塞 `creatorId` 不生效**
     * （接口契约 §68.3：这一列只由服务端按令牌填）。
     */
    @Test
    void shopCreatedSkillCarriesOwnCreatorId() {
        String shop = createShopInGroup("it_own_skl_c_" + suffix, null);
        String shopId = userIdOf(shop);

        Map<String, Object> created = createSkill(shop, skillBody("店家自建技能-" + suffix));
        String skillId = created.get("skillId").toString();
        assertThat(created.get("creatorId")).as("新建时 creator_id = 调用者").isEqualTo(shopId);
        assertThat(jdbc.queryForObject(
                "select creator_id from public.t_skill where skill_id = ?", String.class, skillId))
                .as("creator_id 必须真的落库").isEqualTo(shopId);

        // 详情 / 列表也带（不是只在创建响应里塞一个值）
        assertThat(data(get("/api/skills/" + skillId, shop)).get("creatorId"))
                .as("详情也带 creatorId").isEqualTo(shopId);
        Map<String, Object> listed = dataList(get("/api/skills", shop)).stream()
                .filter(row -> skillId.equals(row.get("skillId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("列表里应有刚建的技能 " + skillId));
        assertThat(listed.get("creatorId")).as("列表行也带 creatorId").isEqualTo(shopId);

        // 请求体里塞 creatorId 也不生效：归属只由令牌定（§68.3）
        Map<String, Object> forged = skillBody("伪造归属技能-" + suffix);
        forged.put("creatorId", "someone_else_" + suffix);
        assertThat(data(post("/api/skills", forged, shop)).get("creatorId"))
                .as("请求体的 creatorId 被忽略").isEqualTo(shopId);
    }

    /** 天赋侧同一条：店家建的天赋归属是自己，落库一致。 */
    @Test
    void shopCreatedTalentCarriesOwnCreatorId() {
        String shop = createShopInGroup("it_own_tal_c_" + suffix, null);
        String shopId = userIdOf(shop);

        Map<String, Object> created = createTalent(shop, talentBody("店家自建天赋-" + suffix));
        String talentId = created.get("talentId").toString();
        assertThat(created.get("creatorId")).isEqualTo(shopId);
        assertThat(jdbc.queryForObject(
                "select creator_id from public.t_talent where talent_id = ?", String.class, talentId))
                .isEqualTo(shopId);
        assertThat(data(get("/api/talents/" + talentId, shop)).get("creatorId")).isEqualTo(shopId);

        Map<String, Object> forged = talentBody("伪造归属天赋-" + suffix);
        forged.put("creatorId", "someone_else_" + suffix);
        assertThat(data(post("/api/talents", forged, shop)).get("creatorId"))
                .as("请求体的 creatorId 被忽略").isEqualTo(shopId);
    }

    // ==================== ②③④ 写权归属 ====================

    /**
     * 写权的三层判定（接口契约 §68.3 / 业务规则契约 §26 R1）：
     * 店家改别人的 `40302`、管理员改店家的 200、历史空归属对店家 `40302`、判序 404 → 40302 → 40000。
     */
    @Test
    void skillWritePermissionFollowsCreator() {
        String admin = adminToken();
        String shopA = createShopInGroup("it_own_skl_a_" + suffix, null);
        String shopB = createShopInGroup("it_own_skl_b_" + suffix, null);

        // ② 店家改管理员建的 → 40302（改 / 启 / 停三个入口都判）
        String adminSkill = createSkill(admin, skillBody("管理员建的技能-" + suffix))
                .get("skillId").toString();
        assertError(put("/api/skills/" + adminSkill, skillBody("店家想改-" + suffix), shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post("/api/skills/" + adminSkill + "/disable", null, shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post("/api/skills/" + adminSkill + "/enable", null, shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);

        // ② 店家改别家店建的 → 40302
        String shopBSkill = createSkill(shopB, skillBody("别家店建的技能-" + suffix))
                .get("skillId").toString();
        assertError(put("/api/skills/" + shopBSkill, skillBody("跨店改-" + suffix), shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post("/api/skills/" + shopBSkill + "/disable", null, shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);

        // 附加判序：归属先于字段校验——非法请求体改别人的，仍 40302 而不是 40000
        assertError(put("/api/skills/" + adminSkill, skillBody("   "), shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        // 判序第一步：不存在 → 40423（先于归属）
        assertError(put("/api/skills/it_missing_" + suffix, skillBody("不存在-" + suffix), shopA),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);
        assertError(post("/api/skills/it_missing_" + suffix + "/disable", null, shopA),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);

        // ③ 管理员改店家的 → 200（管理员不受归属限制，§26 R1）
        String shopASkill = createSkill(shopA, skillBody("店家A自建技能-" + suffix))
                .get("skillId").toString();
        ResponseEntity<Map> adminEdits = put("/api/skills/" + shopASkill,
                skillBody("管理员改店家的技能-" + suffix), admin);
        assertThat(adminEdits.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(adminEdits).get("skillName")).isEqualTo("管理员改店家的技能-" + suffix);
        assertThat(data(post("/api/skills/" + shopASkill + "/disable", null, admin)).get("status"))
                .as("管理员也能停用店家的定义").isEqualTo("DISABLED");
        assertThat(data(post("/api/skills/" + shopASkill + "/enable", null, admin)).get("status"))
                .isEqualTo("ENABLED");

        // 店家改自己的 → 200（正控：证明 40302 是归属判出来的，不是"店家一律不能写"）
        assertThat(data(put("/api/skills/" + shopASkill,
                skillBody("店家改自己的技能-" + suffix), shopA)).get("skillName"))
                .isEqualTo("店家改自己的技能-" + suffix);

        // ④ creator_id 为空的历史行：店家一律 40302（空不是公共内容），管理员可改
        String legacyId = "it_legacy_skl_" + suffix;
        jdbc.update("insert into public.t_skill "
                        + "(skill_id, creator_id, skill_name, skill_type, status,"
                        + " created_at, updated_at) "
                        + "values (?, null, ?, 'ACTIVE', 'ENABLED', current_timestamp,"
                        + " current_timestamp)",
                legacyId, "历史技能-" + suffix);
        assertThat(jdbc.queryForObject(
                "select creator_id from public.t_skill where skill_id = ?", String.class, legacyId))
                .as("这条历史技能的 creator_id 是 NULL").isNull();
        assertError(put("/api/skills/" + legacyId, skillBody("店家想改历史-" + suffix), shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post("/api/skills/" + legacyId + "/disable", null, shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertThat(data(put("/api/skills/" + legacyId,
                skillBody("管理员改历史技能-" + suffix), admin)).get("skillName"))
                .as("管理员能维护空归属的历史技能").isEqualTo("管理员改历史技能-" + suffix);
    }

    /** 天赋侧同一条写权矩阵。 */
    @Test
    void talentWritePermissionFollowsCreator() {
        String admin = adminToken();
        String shopA = createShopInGroup("it_own_tal_a_" + suffix, null);
        String shopB = createShopInGroup("it_own_tal_b_" + suffix, null);

        String adminTalent = createTalent(admin, talentBody("管理员建的天赋-" + suffix))
                .get("talentId").toString();
        assertError(put("/api/talents/" + adminTalent, talentBody("店家想改-" + suffix), shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post("/api/talents/" + adminTalent + "/disable", null, shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post("/api/talents/" + adminTalent + "/enable", null, shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);

        String shopBTalent = createTalent(shopB, talentBody("别家店建的天赋-" + suffix))
                .get("talentId").toString();
        assertError(put("/api/talents/" + shopBTalent, talentBody("跨店改-" + suffix), shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);

        // 判序：归属先于字段校验；不存在先于归属
        assertError(put("/api/talents/" + adminTalent, talentBody("   "), shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(put("/api/talents/it_missing_" + suffix,
                        talentBody("不存在-" + suffix), shopA),
                HttpStatus.NOT_FOUND, ErrorCode.TALENT_NOT_FOUND);

        // 管理员改店家的 → 200
        String shopATalent = createTalent(shopA, talentBody("店家A自建天赋-" + suffix))
                .get("talentId").toString();
        assertThat(data(put("/api/talents/" + shopATalent,
                talentBody("管理员改店家的天赋-" + suffix), admin)).get("talentName"))
                .isEqualTo("管理员改店家的天赋-" + suffix);
        assertThat(data(post("/api/talents/" + shopATalent + "/disable", null, admin)).get("status"))
                .isEqualTo("DISABLED");
        assertThat(data(post("/api/talents/" + shopATalent + "/enable", null, admin)).get("status"))
                .isEqualTo("ENABLED");
        assertThat(data(put("/api/talents/" + shopATalent,
                talentBody("店家改自己的天赋-" + suffix), shopA)).get("talentName"))
                .isEqualTo("店家改自己的天赋-" + suffix);

        // ④ 空归属历史行：店家 40302，管理员可改
        String legacyId = "it_legacy_tal_" + suffix;
        jdbc.update("insert into public.t_talent "
                        + "(talent_id, creator_id, talent_name, talent_type, talent_level, status,"
                        + " created_at, updated_at) "
                        + "values (?, null, ?, 'GENERAL', 1, 'ENABLED', current_timestamp,"
                        + " current_timestamp)",
                legacyId, "历史天赋-" + suffix);
        assertError(put("/api/talents/" + legacyId, talentBody("店家想改历史-" + suffix), shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post("/api/talents/" + legacyId + "/disable", null, shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertThat(data(put("/api/talents/" + legacyId,
                talentBody("管理员改历史天赋-" + suffix), admin)).get("talentName"))
                .isEqualTo("管理员改历史天赋-" + suffix);
    }

    // ==================== ⑤ 店家列表按组过滤 ====================

    /**
     * ⑤ 列表按组过滤（接口契约 §68.4 第 2、3 行）：
     * 同组店家互见、别组店家看不见；**无组的店家只看得到无组店家建的**
     * （两侧都 NULL 视为同组，只一侧 NULL 是不同组——NULL 不是通配符）。
     */
    @Test
    void skillListIsFilteredByShopGroup() {
        String admin = adminToken();
        String groupA = createShopGroup(admin, "归属技能组A-" + suffix);
        String groupB = createShopGroup(admin, "归属技能组B-" + suffix);
        String shopA = createShopInGroup("it_own_skl_ga_" + suffix, groupA);
        String shopA2 = createShopInGroup("it_own_skl_ga2_" + suffix, groupA);
        String shopB = createShopInGroup("it_own_skl_gb_" + suffix, groupB);
        String shopNoGroup = createShopInGroup("it_own_skl_ng_" + suffix, null);

        String byAdmin = createSkill(admin, skillBody("官方技能-" + suffix))
                .get("skillId").toString();
        String byA = createSkill(shopA, skillBody("A组店家技能-" + suffix)).get("skillId").toString();
        String byA2 = createSkill(shopA2, skillBody("A组另一店家技能-" + suffix))
                .get("skillId").toString();
        String byB = createSkill(shopB, skillBody("B组店家技能-" + suffix)).get("skillId").toString();
        String byNoGroup = createSkill(shopNoGroup, skillBody("无组店家技能-" + suffix))
                .get("skillId").toString();

        List<String> seenByA = skillIds(get("/api/skills", shopA));
        assertThat(seenByA).as("同组店家互见").contains(byA, byA2, byAdmin);
        assertThat(seenByA).as("别组店家的看不见").doesNotContain(byB);
        // 自己（group A）与无组店家：只一侧为 NULL → 不同组，看不见
        assertThat(seenByA).as("只一侧无组是不同组，不是通配符").doesNotContain(byNoGroup);

        List<String> seenByNoGroup = skillIds(get("/api/skills", shopNoGroup));
        assertThat(seenByNoGroup).as("无组店家看到自己的 + 无组的其它店家").contains(byNoGroup);
        assertThat(seenByNoGroup).as("有组的店家对无组调用方是不同组").doesNotContain(byA, byB);
        assertThat(seenByNoGroup).as("管理员建的对谁都可见").contains(byAdmin);

        // 管理员看全部（§68.4 第 1 行）
        assertThat(skillIds(get("/api/skills", admin))).contains(byAdmin, byA, byB, byNoGroup);
    }

    /** 天赋侧同一条：店家列表按组过滤。 */
    @Test
    void talentListIsFilteredByShopGroup() {
        String admin = adminToken();
        String groupA = createShopGroup(admin, "归属天赋组A-" + suffix);
        String groupB = createShopGroup(admin, "归属天赋组B-" + suffix);
        String shopA = createShopInGroup("it_own_tal_ga_" + suffix, groupA);
        String shopB = createShopInGroup("it_own_tal_gb_" + suffix, groupB);

        String byAdmin = createTalent(admin, talentBody("官方天赋-" + suffix))
                .get("talentId").toString();
        String byA = createTalent(shopA, talentBody("A组店家天赋-" + suffix))
                .get("talentId").toString();
        String byB = createTalent(shopB, talentBody("B组店家天赋-" + suffix))
                .get("talentId").toString();

        List<String> seenByA = talentIds(get("/api/talents", shopA));
        assertThat(seenByA).contains(byA, byAdmin);
        assertThat(seenByA).as("别组店家的看不见").doesNotContain(byB);
        assertThat(talentIds(get("/api/talents", admin)))
                .as("管理员看全部").contains(byAdmin, byA, byB);
    }

    // ==================== ⑥ 玩家列表按组过滤 ====================

    /**
     * ⑥ 玩家只看「`creator_id is null` / 管理员的 + **本组**店家的」（接口契约 §68.4 第 4 行）。
     *
     * 这里显式验了两个方向：本组店家的看得见、别组店家的看不见；管理员建的恒可见
     * （业务规则契约 §26 R3：管理员建的内容是平台官方内容）。
     */
    @Test
    void playerSeesAdminAndOwnGroupSkills() {
        String admin = adminToken();
        String groupA = createShopGroup(admin, "玩家可见技能组A-" + suffix);
        String groupB = createShopGroup(admin, "玩家可见技能组B-" + suffix);
        String shopA = createShopInGroup("it_own_pskl_a_" + suffix, groupA);
        String shopB = createShopInGroup("it_own_pskl_b_" + suffix, groupB);
        String player = createPlayerInGroup("it_own_pskl_p_" + suffix, groupA);

        String byAdmin = createSkill(admin, skillBody("玩家可见官方技能-" + suffix))
                .get("skillId").toString();
        String byA = createSkill(shopA, skillBody("玩家本组技能-" + suffix))
                .get("skillId").toString();
        String byB = createSkill(shopB, skillBody("玩家别组技能-" + suffix))
                .get("skillId").toString();

        List<String> seen = skillIds(get("/api/skills", player));
        assertThat(seen).as("管理员建的对玩家可见").contains(byAdmin);
        assertThat(seen).as("本组店家的可见").contains(byA);
        assertThat(seen).as("别组店家的对玩家不可见").doesNotContain(byB);

        // 详情同一份范围：本组可读、别组 40423
        assertThat(get("/api/skills/" + byA, player).getStatusCode())
                .as("本组的详情可读").isEqualTo(HttpStatus.OK);
        assertError(get("/api/skills/" + byB, player),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);
    }

    /** 天赋侧同一条：玩家只看管理员建的 + 本组店家建的。 */
    @Test
    void playerSeesAdminAndOwnGroupTalents() {
        String admin = adminToken();
        String groupA = createShopGroup(admin, "玩家可见天赋组A-" + suffix);
        String groupB = createShopGroup(admin, "玩家可见天赋组B-" + suffix);
        String shopA = createShopInGroup("it_own_ptal_a_" + suffix, groupA);
        String shopB = createShopInGroup("it_own_ptal_b_" + suffix, groupB);
        String player = createPlayerInGroup("it_own_ptal_p_" + suffix, groupA);

        String byAdmin = createTalent(admin, talentBody("玩家可见官方天赋-" + suffix))
                .get("talentId").toString();
        String byA = createTalent(shopA, talentBody("玩家本组天赋-" + suffix))
                .get("talentId").toString();
        String byB = createTalent(shopB, talentBody("玩家别组天赋-" + suffix))
                .get("talentId").toString();

        List<String> seen = talentIds(get("/api/talents", player));
        assertThat(seen).contains(byAdmin, byA);
        assertThat(seen).doesNotContain(byB);
        assertError(get("/api/talents/" + byB, player),
                HttpStatus.NOT_FOUND, ErrorCode.TALENT_NOT_FOUND);
    }

    // ==================== ⑦ 范围外详情 = 404 ====================

    /**
     * ⑦ 范围外详情与「不存在」**报同一个码**（接口契约 §68.4：「不可见即 404」，
     * 不暴露存在性——否则就成了探测接口）。
     */
    @Test
    void outOfScopeDetailIsIndistinguishableFromMissing() {
        String admin = adminToken();
        String groupA = createShopGroup(admin, "越界技能组A-" + suffix);
        String groupB = createShopGroup(admin, "越界技能组B-" + suffix);
        String shopA = createShopInGroup("it_own_oskl_a_" + suffix, groupA);
        String shopB = createShopInGroup("it_own_oskl_b_" + suffix, groupB);
        String talentB = createTalent(shopB, talentBody("越界天赋-" + suffix))
                .get("talentId").toString();
        String skillB = createSkill(shopB, skillBody("越界技能-" + suffix))
                .get("skillId").toString();

        // 范围外（别组店家）的详情：与真不存在的 id 同一个 404
        assertError(get("/api/skills/" + skillB, shopA),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);
        assertError(get("/api/skills/it_missing_" + suffix, shopA),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);
        assertError(get("/api/talents/" + talentB, shopA),
                HttpStatus.NOT_FOUND, ErrorCode.TALENT_NOT_FOUND);
        assertError(get("/api/talents/it_missing_" + suffix, shopA),
                HttpStatus.NOT_FOUND, ErrorCode.TALENT_NOT_FOUND);

        // 写接口**不**受可见范围影响：范围外的定义对店家是 40302（归属判），不是 404
        // —— 写权只看 creator_id（§26 R2「能不能改」与「能不能用」是两条独立规则）
        assertError(put("/api/skills/" + skillB, skillBody("越界改-" + suffix), shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(put("/api/talents/" + talentB, talentBody("越界改-" + suffix), shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);

        // 正控：本组店家的详情可读
        assertThat(get("/api/skills/" + skillB, shopB).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get("/api/talents/" + talentB, shopB).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    // ==================== 辅助 ====================

    private String adminToken() {
        return createUserAndLogin("it_own_admin_" + suffix, Roles.ADMIN);
    }

    /**
     * 造一个**指定组**的店家并登录（`groupId` 可为 null：兼容历史 / 测试数据）。
     *
     * 走 `UserService.createUser` 造账号、走真实登录接口取令牌——与
     * {@code ShopPlayerDirectoryFlowTest} 同一条做法：这里要的是「一个有组的店家身份」，
     * 不是被测行为本身。
     */
    private String createShopInGroup(String loginName, String groupId) {
        return createUserInGroup(loginName, Roles.SHOP, groupId);
    }

    /** 造一个**指定组**的玩家并登录。 */
    private String createPlayerInGroup(String loginName, String groupId) {
        return createUserInGroup(loginName, Roles.PLAYER, groupId);
    }

    private String createUserInGroup(String loginName, String userType, String groupId) {
        UserEntity user = userService.createUser(
                loginName, DEFAULT_PASSWORD, loginName, userType, groupId);
        assertThat(user.getUserId()).as("造账号应当成功").isNotBlank();
        return login(loginName, DEFAULT_PASSWORD);
    }

    /** 令牌对应用户的 `userId`（归属断言的比对基准）。 */
    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    /** 建技能的最小合法请求体：类型 ACTIVE（上限 5）、等级 1、不消耗点数。 */
    private Map<String, Object> skillBody(String skillName) {
        Map<String, Object> body = new HashMap<>();
        body.put("skillName", skillName);
        body.put("skillType", "ACTIVE");
        body.put("skillLevel", 1);
        body.put("costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 1)));
        return body;
    }

    /** 建天赋的最小合法请求体：类型 GENERAL（上限 5）、等级 1。 */
    private Map<String, Object> talentBody(String talentName) {
        Map<String, Object> body = new HashMap<>();
        body.put("talentName", talentName);
        body.put("talentType", "GENERAL");
        body.put("talentLevel", 1);
        return body;
    }

    private Map<String, Object> createSkill(String token, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/skills", body, token);
        assertThat(resp.getStatusCode()).as("建技能应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private Map<String, Object> createTalent(String token, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/talents", body, token);
        assertThat(resp.getStatusCode()).as("建天赋应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private List<String> skillIds(ResponseEntity<Map> resp) {
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return dataList(resp).stream().map(row -> row.get("skillId").toString()).toList();
    }

    private List<String> talentIds(ResponseEntity<Map> resp) {
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return dataList(resp).stream().map(row -> row.get("talentId").toString()).toList();
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).isEqualTo(status);
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody())
                .isEqualTo(code.code());
    }
}
