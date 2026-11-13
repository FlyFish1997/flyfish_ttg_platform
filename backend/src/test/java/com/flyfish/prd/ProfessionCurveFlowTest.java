package com.flyfish.prd;

import com.flyfish.prd.battle.BattleService;
import com.flyfish.prd.battle.CombatStatuses;
import com.flyfish.prd.campaign.CampaignCharacterService;
import com.flyfish.prd.campaign.CampaignService;
import com.flyfish.prd.character.CharacterCampaignLockService;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.characterability.CharacterAbilityService;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.demo.DemoDataSeeder;
import com.flyfish.prd.item.CharacterItemService;
import com.flyfish.prd.item.ItemService;
import com.flyfish.prd.map.MapService;
import com.flyfish.prd.position.CharacterStaminaStore;
import com.flyfish.prd.position.PositionService;
import com.flyfish.prd.profession.ProfessionService;
import com.flyfish.prd.race.RaceService;
import com.flyfish.prd.scenario.ChapterService;
import com.flyfish.prd.scenario.ScenarioService;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.shelf.BookshelfService;
import com.flyfish.prd.shelf.ScenarioShareService;
import com.flyfish.prd.shopgroup.ShopGroupService;
import com.flyfish.prd.skill.SkillService;
import com.flyfish.prd.talent.TalentService;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.warehouse.WarehouseService;
import com.flyfish.prd.warehouse.WarehouseTransferService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 职业等级经验曲线维护端点的端到端测试（契约 §50）。
 *
 * # 每个用例保护哪一条判据
 *
 * | 用例 | 契约 |
 * |---|---|
 * | 演示 3 职业各 6 行、`required_exp = 100 × 等级`、按「职业 + 等级」幂等且不覆盖 | §50.5 |
 * | 登录可读、按 `professionLevel` 升序、视图 7 字段 | §50.2 第一行 / 末行 |
 * | 匿名读 / 写 → `401` / `40100` | §50.2 权限列 |
 * | 店家 / 玩家写 4 个写端点 → `403` / `40300`，且 403 之后没有副作用 | §50.2 权限列 |
 * | 职业不存在 → `40418`（5 个端点都先过这道前置） | §50.2 / §50.4 |
 * | 新增成功（服务端生成 id、新行启用起步） | §50.2 第二行 |
 * | 同职业同等级重复 → `409` / `40947`（**停用行也占等级**） | §50.3 第 3 行 / §50.4 |
 * | `requiredExp` 0 / -1 / 1000000 / 缺失 → `40000`；边界 1 / 999999 合法 | §50.3 |
 * | `professionLevel` 0 / -1 / 1000 / 缺失 → `40000`；边界 1 / 999 合法 | §50.3 |
 * | 改 `requiredExp` 成功且不动等级 / 状态（请求形状里就没有那两个字段） | §50.2 第三行 |
 * | 行不存在 / 跨职业的行 → `404` / `40429`，且不改原行 | §50.2 / §50.4 |
 * | 停用后默认列表隐藏、管理员 `status=DISABLED` 可见、非管理员带 → `40300`、启停幂等 | §50.2 第一行 |
 * | **端点写入的曲线被 `CharacterProgressService` 读到**：+300 越过 100+200 → 职业 1 → 3 级；两行停用后不升 | §50.1 第 4 条 |
 *
 * # 为什么这个类用独立库（`target/it-db/curve`）
 *
 * 上表第一行是**演示种子**的判据（§50.5）：要验它就得真的跑一遍 {@link DemoDataSeeder}，
 * 而它还会造演示店家 / 玩家 / 剧本 / 书架 / 物品。这些数据如果落进共享的 `target/it-db/api`，
 * 其它测试类看到的世界就悄悄变了（与 {@link DemoRaceProfessionSeedTest} / {@link SchemaInitTest}
 * 同一种做法、同一条理由）。
 *
 * 除演示种子那条外，每条用例都**现造自己的职业**并用 {@link AbstractApiTest#suffix} 隔离，
 * 断言只针对自己造的 id，不假设库里是空的。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:file:./target/it-db/curve;AUTO_SERVER=TRUE"
})
class ProfessionCurveFlowTest extends AbstractApiTest {

    /** 契约 §50.5 冻结的三个演示职业名。 */
    private static final List<String> DEMO_PROFESSION_NAMES = List.of("战士", "法师", "盗贼");

    /** 契约 §50.5：演示曲线各 6 级，`required_exp = 100 × 等级`。 */
    private static final int DEMO_CURVE_LEVELS = 6;
    private static final int DEMO_CURVE_EXP_STEP = 100;

    // ---------- 演示种子要用的依赖（种子器在测试上下文里不是 Bean，只能手工 new，见 helper） ----------

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ScenarioService scenarioService;

    @Autowired
    private ChapterService chapterService;

    @Autowired
    private BookshelfService bookshelfService;

    @Autowired
    private ScenarioShareService shareService;

    @Autowired
    private ItemService itemService;

    @Autowired
    private RaceService raceService;

    @Autowired
    private ProfessionService professionService;

    @Autowired
    private ShopGroupService shopGroupService;

    @Autowired
    private WarehouseService warehouseService;

    /**
     * （契约 §53.6）：演示种子新增了「在途战役」的 5 个依赖。
     * 构造参数逐个列出是刻意的（见 {@link #demoDataSeeder()}）。
     */
    @Autowired
    private CampaignService campaignService;

    @Autowired
    private MapService mapService;

    @Autowired
    private CharacterService characterService;

    @Autowired
    private CampaignCharacterService campaignCharacterService;

    @Autowired
    private BattleService battleService;

    /** （契约 §54）：演示种子给两张演示卡补落位，构造它时要多一个 `PositionService`。 */
    @Autowired
    private PositionService positionService;

    /** ：补位后回满那 1 点体力，构造种子器时还要多一个 `CharacterStaminaStore`。 */
    @Autowired
    private CharacterStaminaStore staminaStore;

    /**
     * 2026-11-01 验收数据集新增的 5 个依赖。构造参数逐个列出（见 {@link #demoDataSeeder()}）：
     * 种子器加依赖时这里会编译失败，提醒"新加的种子数据也要在测试里覆盖"。
     */
    @Autowired
    private TalentService talentService;

    @Autowired
    private SkillService skillService;

    @Autowired
    private CharacterItemService characterItemService;

    @Autowired
    private CharacterAbilityService characterAbilityService;

    @Autowired
    private WarehouseTransferService warehouseTransferService;

    // ==================== §50.5 演示种子：3 职业 × 6 行，幂等且不覆盖 ====================

    /**
     * 演示种子（契约 §50.5）：3 个演示职业各 6 行、`required_exp = 100 × 等级`、全启用；
     * 重复播种不重复插、**不覆盖管理员改过的值**。
     *
     * 「登录可读、6 行、第 1 行 100」也在这里验：种子真跑过之后，用**普通店家令牌**读出来。
     */
    @Test
    void demoProfessionsGetSixLevelCurvesIdempotently() {
        // 独立库在非 clean 运行时可能保留上次的演示曲线：先清掉，才能验「从头插满 6 行」。
        // 幂等本身由下面的「再播种一次」验，不靠这里。
        jdbc.update("delete from public.t_profession_level_exp where profession_id in "
                        + "(select profession_id from public.t_profession where profession_name in (?, ?, ?))",
                DEMO_PROFESSION_NAMES.get(0), DEMO_PROFESSION_NAMES.get(1),
                DEMO_PROFESSION_NAMES.get(2));

        demoDataSeeder().run(null);

        String shop = createShopAndLogin("it_curve_seed_shop_" + suffix);
        for (String name : DEMO_PROFESSION_NAMES) {
            String professionId = demoProfessionId(name);
            List<Map<String, Object>> rows = curveRows(shop, professionId, null);
            assertThat(rows).as("演示职业 %s 应当有 %d 行曲线（§50.5）", name, DEMO_CURVE_LEVELS)
                    .hasSize(DEMO_CURVE_LEVELS);
            for (int level = 1; level <= DEMO_CURVE_LEVELS; level++) {
                Map<String, Object> row = rows.get(level - 1);
                assertThat(row.get("professionLevel")).as("%s 的第 %d 行等级", name, level)
                        .isEqualTo(level);
                assertThat(row.get("requiredExp")).as("required_exp = %d × 等级（§50.5）",
                                DEMO_CURVE_EXP_STEP)
                        .isEqualTo(DEMO_CURVE_EXP_STEP * level);
                assertThat(row.get("status")).as("演示曲线一律启用").isEqualTo("ENABLED");
            }
        }

        // 第二次播种：按「职业 + 等级」幂等——不重复插
        String warrior = demoProfessionId("战士");
        String firstRowId = curveRows(shop, warrior, null).get(0).get("levelExpId").toString();
        String admin = createUserAndLogin("it_curve_seed_admin_" + suffix, Roles.ADMIN);
        // 管理员改第 1 行：改完再播种，值不得被种子冲回去（§50.5 第 2 行「不覆盖管理员改过的值」）
        assertThat(data(put(curveRowPath(warrior, firstRowId), body("requiredExp", 777), admin))
                .get("requiredExp")).isEqualTo(777);

        demoDataSeeder().run(null);

        assertThat(curveRowCount(warrior)).as("重复播种不得插出第二份曲线").isEqualTo(DEMO_CURVE_LEVELS);
        assertThat(requiredExpOf(firstRowId)).as("种子不得覆盖管理员改过的 required_exp").isEqualTo(777);
    }

    // ==================== 读：升序 + 视图字段（§50.2 第一行 / 末行） ====================

    /** 登录即可读（店家 = 非管理员也行）；按 `professionLevel` 升序；视图就是契约那 7 个字段。 */
    @Test
    void loggedInUserReadsCurveSortedByLevelWithContractFields() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_curve_read_shop_" + suffix);
        String professionId = createProfession(admin, "读曲线职业-" + suffix);

        // 管理员自建职业的曲线默认是空的（§50.5 末行）——这正是"职业轨不会升级"的起始状态
        assertThat(curveRows(shop, professionId, null)).as("新职业的曲线默认为空").isEmpty();

        // 故意乱序插入：先 3、再 1、再 2
        createCurveRow(admin, professionId, 3, 300);
        createCurveRow(admin, professionId, 1, 100);
        createCurveRow(admin, professionId, 2, 200);

        List<Map<String, Object>> rows = curveRows(shop, professionId, null);
        assertThat(levelsOf(rows)).as("按 professionLevel 升序（§50.2）").containsExactly(1, 2, 3);
        assertThat(rows.get(0).keySet()).as("视图字段与契约 §50.2 末行逐一对应")
                .containsExactlyInAnyOrder("levelExpId", "professionId", "professionLevel",
                        "requiredExp", "status", "createdAt", "updatedAt");
        assertThat(rows.get(0).get("professionId")).isEqualTo(professionId);
        assertThat(rows.get(0).get("requiredExp")).isEqualTo(100);
        assertThat(rows.get(0).get("status")).isEqualTo("ENABLED");
        assertThat(rows.get(0).get("createdAt")).isNotNull();
        assertThat(rows.get(0).get("updatedAt")).isNotNull();
    }

    // ==================== 权限（§50.2） ====================

    /** 读要登录：匿名 → `401` / `40100`；写同样先被安全出口挡下（没进来就谈不上 40300）。 */
    @Test
    void anonymousCannotReadOrWriteCurve() {
        String admin = adminToken();
        String professionId = createProfession(admin, "匿名曲线职业-" + suffix);

        assertError(get(curvePath(professionId), null),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
        assertError(post(curvePath(professionId), body("professionLevel", 1, "requiredExp", 100), null),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
        assertError(put(curveRowPath(professionId, "whichever"), body("requiredExp", 100), null),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
    }

    /** 写接口只有管理员：店家 / 玩家在 4 个写端点上都是 `403` / `40300`，且 403 之后没有副作用。 */
    @Test
    void nonAdminCannotWriteCurve() {
        String admin = adminToken();
        String professionId = createProfession(admin, "非管理员目标曲线职业-" + suffix);
        String rowId = createCurveRowId(admin, professionId, 1, 100);
        String shop = createShopAndLogin("it_curve_shop_" + suffix);
        String player = createUserAndLogin("it_curve_ply_" + suffix, Roles.PLAYER);

        for (String token : List.of(shop, player)) {
            assertForbidden(post(curvePath(professionId),
                    body("professionLevel", 2, "requiredExp", 200), token));
            assertForbidden(put(curveRowPath(professionId, rowId),
                    body("requiredExp", 999), token));
            assertForbidden(post(curveRowPath(professionId, rowId) + "/enable", null, token));
            assertForbidden(post(curveRowPath(professionId, rowId) + "/disable", null, token));
        }

        // 403 之后没有副作用：还是那一行、还是 100、还是启用
        assertThat(curveRowCount(professionId)).isEqualTo(1);
        assertThat(requiredExpOf(rowId)).as("被拒的改不得落库").isEqualTo(100);
        assertThat(statusOf(rowId)).as("被拒的停用不得落库").isEqualTo("ENABLED");
    }

    // ==================== 职业不存在 → 40418（§50.4） ====================

    /** 5 个端点都先过「职业存在」这道前置：职业不存在 → `404` / `40418`。 */
    @Test
    void unknownProfessionUses40418() {
        String admin = adminToken();
        String missing = "it_missing_curve_prof_" + suffix;

        assertError(get(curvePath(missing), admin),
                HttpStatus.NOT_FOUND, ErrorCode.PROFESSION_NOT_FOUND);
        assertError(post(curvePath(missing), body("professionLevel", 1, "requiredExp", 100), admin),
                HttpStatus.NOT_FOUND, ErrorCode.PROFESSION_NOT_FOUND);
        assertError(put(curveRowPath(missing, "whichever"), body("requiredExp", 100), admin),
                HttpStatus.NOT_FOUND, ErrorCode.PROFESSION_NOT_FOUND);
        assertError(post(curveRowPath(missing, "whichever") + "/enable", null, admin),
                HttpStatus.NOT_FOUND, ErrorCode.PROFESSION_NOT_FOUND);
        assertError(post(curveRowPath(missing, "whichever") + "/disable", null, admin),
                HttpStatus.NOT_FOUND, ErrorCode.PROFESSION_NOT_FOUND);
    }

    // ==================== 新增（§50.2 第二行 / §50.3） ====================

    /** 新增成功：`levelExpId` 服务端生成、新行启用起步、字段原样回来并落库。 */
    @Test
    void adminCreatesCurveRow() {
        String admin = adminToken();
        String professionId = createProfession(admin, "新增曲线职业-" + suffix);

        ResponseEntity<Map> resp = post(curvePath(professionId),
                body("professionLevel", 1, "requiredExp", 100), admin);
        assertThat(resp.getStatusCode()).as("新增曲线行应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);

        Map<String, Object> view = data(resp);
        String levelExpId = view.get("levelExpId").toString();
        assertThat(levelExpId).as("levelExpId 由服务端生成").isNotBlank();
        assertThat(view.get("professionId")).isEqualTo(professionId);
        assertThat(view.get("professionLevel")).isEqualTo(1);
        assertThat(view.get("requiredExp")).isEqualTo(100);
        assertThat(view.get("status")).as("新行一律启用起步（§50.2）").isEqualTo("ENABLED");
        assertThat(view.get("createdAt")).isNotNull();
        assertThat(view.get("updatedAt")).isNotNull();

        // 落库：响应之外的第二个事实来源
        assertThat(requiredExpOf(levelExpId)).isEqualTo(100);
        assertThat(statusOf(levelExpId)).isEqualTo("ENABLED");
        assertThat(curveRowCount(professionId)).isEqualTo(1);
    }

    /** 同职业同等级重复 → `409` / `40947`；**停用行也占等级**（唯一索引不看状态）；被拒时不覆盖原行。 */
    @Test
    void duplicateLevelIsRejectedEvenWhenTheRowIsDisabled() {
        String admin = adminToken();
        String professionId = createProfession(admin, "重复曲线职业-" + suffix);
        String rowId = createCurveRowId(admin, professionId, 1, 100);

        assertError(post(curvePath(professionId), body("professionLevel", 1, "requiredExp", 200), admin),
                HttpStatus.CONFLICT, ErrorCode.PROFESSION_LEVEL_EXP_LEVEL_TAKEN);
        assertThat(curveRowCount(professionId)).as("被拒的重复新增不得多出一行").isEqualTo(1);
        assertThat(requiredExpOf(rowId)).as("被拒的重复新增不得覆盖原行").isEqualTo(100);

        // 停用后仍占这个等级：判重不能加 status = ENABLED
        assertThat(data(post(curveRowPath(professionId, rowId) + "/disable", null, admin))
                .get("status")).isEqualTo("DISABLED");
        assertError(post(curvePath(professionId), body("professionLevel", 1, "requiredExp", 200), admin),
                HttpStatus.CONFLICT, ErrorCode.PROFESSION_LEVEL_EXP_LEVEL_TAKEN);
    }

    /** `requiredExp` 必填、1..999999（§50.3）：0 / -1 / 1000000 / 缺失 → `40000`；边界 1 与 999999 合法。 */
    @Test
    void requiredExpIsValidated() {
        String admin = adminToken();
        String professionId = createProfession(admin, "经验值校验职业-" + suffix);

        for (Object invalid : List.of(0, -1, 1_000_000)) {
            assertParamInvalid(post(curvePath(professionId),
                    body("professionLevel", 1, "requiredExp", invalid), admin));
        }
        // 缺失（body 里根本不带 requiredExp）
        assertParamInvalid(post(curvePath(professionId), body("professionLevel", 1), admin));
        assertThat(curveRowCount(professionId)).as("全部被拒 → 一行都没落库").isZero();

        // 边界合法
        String minRow = createCurveRowId(admin, professionId, 1, 1);
        String maxRow = createCurveRowId(admin, professionId, 2, 999_999);
        assertThat(requiredExpOf(minRow)).as("下界 1 合法").isEqualTo(1);
        assertThat(requiredExpOf(maxRow)).as("上界 999999 合法").isEqualTo(999_999);

        // 改的校验口径相同，且越界不落库
        for (Object invalid : List.of(0, -1, 1_000_000)) {
            assertParamInvalid(put(curveRowPath(professionId, minRow),
                    body("requiredExp", invalid), admin));
        }
        assertParamInvalid(put(curveRowPath(professionId, minRow), body(), admin));
        assertThat(requiredExpOf(minRow)).as("被拒的改不得落库").isEqualTo(1);
    }

    /** `professionLevel` 必填、1..999（§50.3）：0 / -1 / 1000 / 缺失 → `40000`；边界 1 与 999 合法。 */
    @Test
    void professionLevelIsValidated() {
        String admin = adminToken();
        String professionId = createProfession(admin, "等级校验职业-" + suffix);

        for (Object invalid : List.of(0, -1, 1_000)) {
            assertParamInvalid(post(curvePath(professionId),
                    body("professionLevel", invalid, "requiredExp", 100), admin));
        }
        assertParamInvalid(post(curvePath(professionId), body("requiredExp", 100), admin));
        assertThat(curveRowCount(professionId)).as("全部被拒 → 一行都没落库").isZero();

        // 边界合法
        createCurveRow(admin, professionId, 1, 100);
        createCurveRow(admin, professionId, 999, 100);
        assertThat(curveRowCount(professionId)).as("下界 1 / 上界 999 都合法").isEqualTo(2);
    }

    // ==================== 修改（§50.2 第三行） ====================

    /** 改 `requiredExp` 成功：只有这一个字段会变（等级与状态原样）。 */
    @Test
    void updateChangesOnlyRequiredExp() {
        String admin = adminToken();
        String professionId = createProfession(admin, "改曲线职业-" + suffix);
        String rowId = createCurveRowId(admin, professionId, 2, 200);

        ResponseEntity<Map> resp = put(curveRowPath(professionId, rowId),
                body("requiredExp", 500), admin);
        assertThat(resp.getStatusCode()).as("改 requiredExp 应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("requiredExp")).isEqualTo(500);
        assertThat(data(resp).get("professionLevel")).as("PUT 不改等级").isEqualTo(2);
        assertThat(data(resp).get("status")).as("PUT 不改状态").isEqualTo("ENABLED");

        assertThat(requiredExpOf(rowId)).isEqualTo(500);
        assertThat(professionLevelOfRow(rowId)).isEqualTo(2);
        assertThat(statusOf(rowId)).isEqualTo("ENABLED");
    }

    /** 行不存在 → `404` / `40429`：改 / 启用 / 停用三条路都给同一个答案。 */
    @Test
    void unknownCurveRowUses40429() {
        String admin = adminToken();
        String professionId = createProfession(admin, "缺行曲线职业-" + suffix);
        String missing = "it_missing_curve_row_" + suffix;

        assertError(put(curveRowPath(professionId, missing), body("requiredExp", 100), admin),
                HttpStatus.NOT_FOUND, ErrorCode.PROFESSION_LEVEL_EXP_NOT_FOUND);
        assertError(post(curveRowPath(professionId, missing) + "/enable", null, admin),
                HttpStatus.NOT_FOUND, ErrorCode.PROFESSION_LEVEL_EXP_NOT_FOUND);
        assertError(post(curveRowPath(professionId, missing) + "/disable", null, admin),
                HttpStatus.NOT_FOUND, ErrorCode.PROFESSION_LEVEL_EXP_NOT_FOUND);
    }

    /** 行属于别的职业 → `404` / `40429`（路径里的两个 id 对不上），且原行一个字不改。 */
    @Test
    void curveRowOfAnotherProfessionUses40429() {
        String admin = adminToken();
        String professionA = createProfession(admin, "曲线职业甲-" + suffix);
        String professionB = createProfession(admin, "曲线职业乙-" + suffix);
        String rowOfA = createCurveRowId(admin, professionA, 1, 100);

        // 用乙的路径打甲的行：改 / 停用都不得手
        assertError(put(curveRowPath(professionB, rowOfA), body("requiredExp", 999), admin),
                HttpStatus.NOT_FOUND, ErrorCode.PROFESSION_LEVEL_EXP_NOT_FOUND);
        assertError(post(curveRowPath(professionB, rowOfA) + "/disable", null, admin),
                HttpStatus.NOT_FOUND, ErrorCode.PROFESSION_LEVEL_EXP_NOT_FOUND);

        assertThat(requiredExpOf(rowOfA)).as("跨职业的改不得落库").isEqualTo(100);
        assertThat(statusOf(rowOfA)).as("跨职业的停用不得落库").isEqualTo("ENABLED");
        assertThat(curveRowCount(professionB)).as("乙的曲线一直是空的").isZero();
    }

    // ==================== 启停与列表可见性（§50.2 第一行） ====================

    /** 停用 → 默认列表隐藏、管理员 `status=DISABLED` 可见、非管理员带 → `40300`、启停幂等。 */
    @Test
    void disabledRowsLeaveDefaultListAndCanBeReEnabled() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_curve_toggle_shop_" + suffix);
        String professionId = createProfession(admin, "启停曲线职业-" + suffix);
        createCurveRow(admin, professionId, 1, 100);
        String secondRow = createCurveRowId(admin, professionId, 2, 200);

        // 停用 + 幂等（重复停用仍 200，状态不变）
        assertThat(data(post(curveRowPath(professionId, secondRow) + "/disable", null, admin))
                .get("status")).isEqualTo("DISABLED");
        assertThat(post(curveRowPath(professionId, secondRow) + "/disable", null, admin)
                .getStatusCode()).as("重复停用幂等").isEqualTo(HttpStatus.OK);
        assertThat(statusOf(secondRow)).isEqualTo("DISABLED");

        // 默认列表：店家与管理员都只看得到启用的那一行
        assertThat(levelsOf(curveRows(shop, professionId, null)))
                .as("停用行从默认列表消失").containsExactly(1);
        assertThat(levelsOf(curveRows(admin, professionId, null))).containsExactly(1);
        // 管理员显式查停用项
        assertThat(levelsOf(curveRows(admin, professionId, "DISABLED")))
                .as("管理员可看停用项（§50.2）").containsExactly(2);
        // 非管理员带 DISABLED → 40300（不静默忽略）
        assertError(get(curvePath(professionId) + "?status=DISABLED", shop),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        // status 只认字典两个码值，其它 → 40000
        assertParamInvalid(get(curvePath(professionId) + "?status=DELETED", admin));

        // 启用回来 + 幂等
        assertThat(data(post(curveRowPath(professionId, secondRow) + "/enable", null, admin))
                .get("status")).isEqualTo("ENABLED");
        assertThat(post(curveRowPath(professionId, secondRow) + "/enable", null, admin)
                .getStatusCode()).as("重复启用幂等").isEqualTo(HttpStatus.OK);
        assertThat(levelsOf(curveRows(shop, professionId, null)))
                .as("启用后立刻回到默认列表").containsExactly(1, 2);
    }

    // ==================== 最重要的一条：端点写入的曲线真的驱动升级 ====================

    /**
     * 证明**维护端点写进 `T_PROFESSION_LEVEL_EXP` 的数据被 {@code CharacterProgressService} 读到**
     * （批次 84 起升级改为手动：经验到账只累加，点「升级」才升）：
     *
     * 1. 通过 5 个端点里的「新增」配好 1 级 100 / 2 级 200 → 给带这个职业的 NPC 补 300 经验
     *    → 职业等级仍不变（到账不升级）；**点两次手动升级** → 职业等级 1 → 3（累计门槛 100 + 200 = 300）；
     * 2. 把两行都通过「停用」端点停掉 → 曲线为空 → 另一张同职业的卡补 300 经验：
     *    职业经验照常累加，手动升级时**职业等级一个字段都不写**（§50.1 第 4 条「停用一行 = 该级门槛消失」）。
     *
     * 夹具里只有「把卡放进战役」这一步是直接落库（没有面向它的造数入口），与
     * {@link LevelUpFlowTest} 完全一致；被断言的东西全打在真实接口与库上。
     */
    @Test
    void curveRowsWrittenThroughEndpointsDriveProfessionLevelUp() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_curve_level_shop_" + suffix);
        String professionId = createProfession(admin, "曲线升级职业-" + suffix);
        // 「配好曲线」= 走维护端点，不直接写库
        String level1Row = createCurveRowId(admin, professionId, 1, 100);
        String level2Row = createCurveRowId(admin, professionId, 2, 200);
        World world = newCampaign(shop);

        // ---------- ① 曲线配好后：经验到账不升级，点两次手动升级才升到 3 级 ----------
        String upgradedCard = createNpc(shop, "曲线升级卡-" + suffix, professionId);
        String upgradedCc = campaignCharacter(world.campaignId(), upgradedCard);
        Map<String, Object> awarded = data(adjustExp(world, upgradedCc, 300));
        assertThat(awarded.get("professionLevelAfter")).as("批次 84：经验到账不再自动升级")
                .isNull();
        assertThat(awarded.get("professionLevelsGained")).isEqualTo(0);
        assertThat(professionLevelOfCharacter(upgradedCard)).as("职业等级一个字段都不写").isNull();

        data(levelUp(world, upgradedCc));   // 1 → 2（角色轨同时 1 → 2；职业等级 0 → 1）
        Map<String, Object> second = data(levelUp(world, upgradedCc));   // 角色 2 → 3（累计 300）
        assertThat(second.get("professionLevelsGained")).as("第二次点击职业轨 1 → 2").isEqualTo(1);
        assertThat(professionLevelOfCharacter(upgradedCard))
                .as("职业等级 NULL 按 0 读（§88.2）→ 两次点击后职业 2 级").isEqualTo(2);
        assertThat(professionExpOfCharacter(upgradedCard)).isEqualTo(300);

        // ---------- ② 停用两行后：曲线为空，手动升级不再升职业轨 ----------
        assertDisabledOk(admin, professionId, level1Row);
        assertDisabledOk(admin, professionId, level2Row);

        String flatCard = createNpc(shop, "停用曲线卡-" + suffix, professionId);
        String flatCc = campaignCharacter(world.campaignId(), flatCard);
        data(adjustExp(world, flatCc, 300));
        Map<String, Object> flat = data(levelUp(world, flatCc));
        assertThat(flat.get("professionLevelsGained"))
                .as("停用行不参与升级：曲线为空 → 职业轨不升（§50.1 第 4 条）").isEqualTo(0);
        assertThat(flat.get("professionLevelBefore"))
                .as("有职业但职业等级 NULL → 按 0 读（批次 95 / §88.2 第 3 条，原按 1）").isEqualTo(0);
        assertThat(professionLevelOfCharacter(flatCard)).as("职业等级一个字段都不写").isNull();
        assertThat(professionExpOfCharacter(flatCard)).as("职业经验照常累加").isEqualTo(300);
        assertThat(data(get("/api/npc-characters/" + flatCard, shop)).get("professionExpToNextLevel"))
                .as("曲线为空 → 到下一级所需按 0 读（§88.2：无职业 / 曲线缺失 → 0）").isEqualTo(0);
    }

    // ==================== 辅助：HTTP ====================

    private String curvePath(String professionId) {
        return "/api/professions/" + professionId + "/level-exp";
    }

    private String curveRowPath(String professionId, String levelExpId) {
        return curvePath(professionId) + "/" + levelExpId;
    }

    private String adminToken() {
        return createUserAndLogin("it_curve_admin_" + suffix, Roles.ADMIN);
    }

    private String createProfession(String token, String professionName) {
        ResponseEntity<Map> resp = post("/api/professions",
                Map.of("professionName", professionName), token);
        assertThat(resp.getStatusCode()).as("建职业应当成功：%s", professionName)
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("professionId").toString();
    }

    /** 新增一行并断言 200，返回视图。 */
    private Map<String, Object> createCurveRow(String token, String professionId,
                                               int professionLevel, int requiredExp) {
        ResponseEntity<Map> resp = post(curvePath(professionId),
                body("professionLevel", professionLevel, "requiredExp", requiredExp), token);
        assertThat(resp.getStatusCode()).as("新增曲线行应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private String createCurveRowId(String token, String professionId,
                                    int professionLevel, int requiredExp) {
        return createCurveRow(token, professionId, professionLevel, requiredExp)
                .get("levelExpId").toString();
    }

    private void assertDisabledOk(String token, String professionId, String levelExpId) {
        ResponseEntity<Map> resp = post(curveRowPath(professionId, levelExpId) + "/disable", null, token);
        assertThat(resp.getStatusCode()).as("停用曲线行应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
    }

    /** 取某职业的曲线列表（`status` 为 null 时走默认口径 = 只出启用项）。 */
    private List<Map<String, Object>> curveRows(String token, String professionId, String status) {
        String path = status == null ? curvePath(professionId) : curvePath(professionId) + "?status=" + status;
        ResponseEntity<Map> resp = get(path, token);
        assertThat(resp.getStatusCode()).as("读曲线列表应当成功（%s）：%s", path, resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return dataList(resp);
    }

    private List<Integer> levelsOf(List<Map<String, Object>> rows) {
        List<Integer> levels = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            levels.add((Integer) row.get("professionLevel"));
        }
        return levels;
    }

    // ==================== 辅助：落库事实 ====================

    private Integer curveRowCount(String professionId) {
        return jdbc.queryForObject(
                "select count(*) from public.t_profession_level_exp where profession_id = ?",
                Integer.class, professionId);
    }

    private Integer requiredExpOf(String levelExpId) {
        return jdbc.queryForObject(
                "select required_exp from public.t_profession_level_exp"
                        + " where profession_level_exp_id = ?",
                Integer.class, levelExpId);
    }

    private Integer professionLevelOfRow(String levelExpId) {
        return jdbc.queryForObject(
                "select profession_level from public.t_profession_level_exp"
                        + " where profession_level_exp_id = ?",
                Integer.class, levelExpId);
    }

    private String statusOf(String levelExpId) {
        return jdbc.queryForObject(
                "select status from public.t_profession_level_exp"
                        + " where profession_level_exp_id = ?",
                String.class, levelExpId);
    }

    private String demoProfessionId(String professionName) {
        return jdbc.queryForObject(
                "select profession_id from public.t_profession where profession_name = ?",
                String.class, professionName);
    }

    // ==================== 辅助：升级夹具（与 LevelUpFlowTest 同一套构造） ====================

    private record World(String shop, String campaignId) {
    }

    /** 造一个能补发经验的战役（剧本 → 章节 → 发布 → 书架上架 → 开团）。 */
    private World newCampaign(String shop) {
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "曲线剧本_" + UUID.randomUUID(),
                "scenarioSummary", "自动化测试"), shop)).get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), shop))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, shop);
        post("/api/scenarios/" + scenarioId + "/publish", null, shop);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "曲线书架_" + UUID.randomUUID()), shop))
                .get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios",
                body("scenarioId", scenarioId), shop);
        String campaignId = data(post("/api/campaigns", body(
                "campaignName", "曲线团_" + UUID.randomUUID(),
                "scenarioId", scenarioId), shop)).get("campaignId").toString();
        return new World(shop, campaignId);
    }

    /** 建一张带职业的 NPC 卡（等级 1 + 五项属性合计 10 点，与 LevelUpFlowTest 同口径）。 */
    private String createNpc(String token, String name, String professionId) {
        Map<String, Object> request = body(
                "characterName", name,
                // 此前 raceId / gender 必填；夹具种族没有 T_RACE_ATTR 行 → 种族值按 0 读
                "gender", "M", "raceId", fixtureRaceId(),
                "professionId", professionId,
                "level", 1,
                "strength", 3, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1);
        return data(post("/api/npc-characters", request, token)).get("characterId").toString();
    }

    /** 战役角色卡（直接落库：本批没有「把已有卡放进战役」之外的造数入口，属夹具）。 */
    private String campaignCharacter(String campaignId, String characterId) {
        String id = newId("cc");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " created_at, updated_at) values (?, ?, ?, 'ACTIVE', ?, ?, ?)",
                id, campaignId, characterId, CombatStatuses.FIGHTABLE, now, now);
        return id;
    }

    /** 走真实的「补发经验」端点（§45.6），它是 {@code CharacterProgressService} 的到账入口之一。 */
    private ResponseEntity<Map> adjustExp(World world, String campaignCharacterId, int amount) {
        return post("/api/campaigns/" + world.campaignId() + "/characters/" + campaignCharacterId + "/exp",
                body("amount", amount, "reason", "曲线升级验证"), world.shop());
    }

    /** 走真实的「手动升级」端点（批次 84，契约 §81.3）——批次 84 起这是唯一的等级变化入口。 */
    private ResponseEntity<Map> levelUp(World world, String campaignCharacterId) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId()
                + "/characters/" + campaignCharacterId + "/level-up", null, world.shop());
        assertThat(resp.getStatusCode()).as("手动升级应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return resp;
    }

    private Integer professionLevelOfCharacter(String characterId) {
        return jdbc.queryForObject(
                "select profession_level from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer professionExpOfCharacter(String characterId) {
        return jdbc.queryForObject(
                "select profession_exp from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    // ==================== 辅助：演示种子 ====================

    /**
     * 手工造一个种子器实例（它在测试上下文里不是 Bean：`app.demo.enabled` 默认关闭）。
     *
     * 构造参数刻意一个个列出来：种子器加依赖时这里会编译失败，提醒"新加的种子数据
     * 也要在测试里覆盖"（与 {@link DemoRaceProfessionSeedTest} 同一条纪律）。
     */
    private DemoDataSeeder demoDataSeeder() {
        return new DemoDataSeeder(userRepository, userService, scenarioService, chapterService,
                bookshelfService, shareService, itemService, raceService, professionService,
                shopGroupService, warehouseService, campaignService, mapService, characterService,
                campaignCharacterService, battleService, positionService, staminaStore,
                talentService, skillService, characterItemService, characterAbilityService,
                warehouseTransferService, new CharacterCampaignLockService(jdbc));
    }

    // ==================== 辅助：断言与造 body ====================

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody())
                .isEqualTo(code.code());
    }

    private void assertParamInvalid(ResponseEntity<Map> resp) {
        assertError(resp, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
    }

    private void assertForbidden(ResponseEntity<Map> resp) {
        assertError(resp, HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
    }

    /** 可变 body：{@code Map.of} 不收 null，而"不传某个可选字段"正是这里要表达的东西。 */
    private Map<String, Object> body(Object... keyValues) {
        Map<String, Object> body = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            if (keyValues[i + 1] != null) {
                body.put((String) keyValues[i], keyValues[i + 1]);
            }
        }
        return body;
    }

    private String newId(String prefix) {
        return (prefix + UUID.randomUUID().toString().replace("-", "")).substring(0, 32);
    }
}
