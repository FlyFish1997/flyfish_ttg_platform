package com.flyfish.prd;

import com.flyfish.prd.battle.BattleService;
import com.flyfish.prd.campaign.CampaignCharacterService;
import com.flyfish.prd.campaign.CampaignService;
import com.flyfish.prd.character.CharacterCampaignLockService;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.characterability.CharacterAbilityService;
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

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 演示种族 / 职业种子的幂等性测试（契约 §27.5，判据 **B7**）。
 *
 * 为什么单独一个类、单独一个库：
 * - `DemoDataSeeder` 只在 `app.demo.enabled=true` 时是 Bean，测试里要**手工 new 出来跑**；
 *   它会造演示店家 / 玩家 / 剧本 / 书架 / 物品——这些数据一旦落进共享的 `target/it-db/api`，
 *   其它测试类看到的世界就悄悄变了（它们的断言虽然多数按归属隔离，但没有必要赌）。
 *   所以这里覆盖数据源到 `target/it-db/demo-seed`（与 `SchemaInitTest` 同一种做法）。
 * - 「重启两次不重复插」只能靠**真的跑两次**证明，所以 {@code run()} 调两次，
 *   第二次必须全部走「按名判存在 → 跳过」那条路。
 *
 * B8 里「指向新建的演示定义 → 200」也在这里验：只有这个类手里有演示定义的 ID。
 * 「指向不存在的 ID 仍 `40400`」在 {@link RaceProfessionDefinitionFlowTest}。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:file:./target/it-db/demo-seed;AUTO_SERVER=TRUE"
})
class DemoRaceProfessionSeedTest extends AbstractApiTest {

    /** 契约 §27.5 冻结的三条演示种族。 */
    private static final List<String> DEMO_RACE_NAMES = List.of("人类", "精灵", "矮人");

    /** 契约 §27.5 冻结的三条演示职业。 */
    private static final List<String> DEMO_PROFESSION_NAMES = List.of("战士", "法师", "盗贼");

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

    /** （D34）：种子器要给演示玩家建仓库，构造它时需要这个依赖（见 {@link #demoDataSeeder}）。 */
    @Autowired
    private WarehouseService warehouseService;

    /** （契约 §53.6）：演示在途战役的 5 个依赖（见 {@link #demoDataSeeder}）。 */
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
     * 2026-11-01 验收数据集新增的 5 个依赖。与上面几个同一条做法：**逐个列出**，
     * 种子器加依赖时这里编译失败，提醒"新种子数据也要覆盖"。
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

    /**
     * 跑两次种子：
     * 1. 第一次造出 3 种族 + 3 职业；
     * 2. 第二次不重复插（按名判存在）——两次之后表里仍是 3 + 3，账号也只有一份；
     * 3. 演示定义可用：登录用户能从接口读到、建 NPC 时引用它们是 200；
     * 4. `T_RACE_ATTR` 仍留空（口径：没配 = 五项按 0 读，§27.5）。
     */
    @Test
    void demoDefinitionsAreSeededIdempotentlyAndUsable() {
        // ---------- 第一次种子 ----------
        demoDataSeeder().run(null);
        int racesAfterFirst = countRacesByNames();
        int professionsAfterFirst = countProfessionsByNames();
        assertThat(racesAfterFirst).as("三条演示种族都应被插入").isEqualTo(3);
        assertThat(professionsAfterFirst).as("三条演示职业都应被插入").isEqualTo(3);

        // ---------- 第二次种子：幂等 ----------
        demoDataSeeder().run(null);
        assertThat(countRacesByNames()).as("重复种子不得插出第二份种族").isEqualTo(3);
        assertThat(countProfessionsByNames()).as("重复种子不得插出第二份职业").isEqualTo(3);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_user where login_name = ?", Integer.class,
                DemoDataSeeder.SHOP_LOGIN))
                .as("演示账号也只有一份").isEqualTo(1);

        // （D34，契约 §31.2）：演示玩家有一个仓库（容量默认 100），重复种子不得建第二个
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_warehouse w join public.t_user u "
                        + "on u.user_id = w.user_id where u.login_name = ?",
                Integer.class, DemoDataSeeder.PLAYER_LOGIN))
                .as("演示玩家应当恰好有一个仓库（重复种子不建第二个）").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select w.capacity from public.t_warehouse w join public.t_user u "
                        + "on u.user_id = w.user_id where u.login_name = ?",
                Integer.class, DemoDataSeeder.PLAYER_LOGIN))
                .as("演示仓库容量默认 100").isEqualTo(100);

        // ---------- 接口能读到，且每条名称只出现一次 ----------
        String admin = createUserAndLogin("it_seed_admin_" + suffix, Roles.ADMIN);

        Map<String, Integer> raceNameCounts = nameCounts(
                dataList(get("/api/races", admin)), "raceName");
        for (String name : DEMO_RACE_NAMES) {
            assertThat(raceNameCounts.get(name)).as("演示种族 %s 应当恰好一条", name)
                    .isEqualTo(1);
        }
        Map<String, Integer> professionNameCounts = nameCounts(
                dataList(get("/api/professions", admin)), "professionName");
        for (String name : DEMO_PROFESSION_NAMES) {
            assertThat(professionNameCounts.get(name)).as("演示职业 %s 应当恰好一条", name)
                    .isEqualTo(1);
        }

        // ---------- T_RACE_ATTR 仍留空 ----------
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_race_attr where race_id in "
                        + "(select race_id from public.t_race where race_name in (?, ?, ?))",
                Integer.class, DEMO_RACE_NAMES.get(0), DEMO_RACE_NAMES.get(1),
                DEMO_RACE_NAMES.get(2)))
                .as("演示种族不得写种族值（没配 = 五项按 0 读）").isZero();

        // ---------- B8 的另一半：指向新建的演示定义 → 200 ----------
        String shop = createShopAndLogin("it_seed_shop_" + suffix);
        String raceId = demoIdByName(get("/api/races", shop), "raceId", "raceName", "人类");
        String professionId = demoIdByName(get("/api/professions", shop), "professionId",
                "professionName", "战士");

        ResponseEntity<Map> created = post("/api/npc-characters", Map.of(
                "characterName", "引用演示定义的 NPC-" + suffix,
                "gender", "M",
                "raceId", raceId,
                "professionId", professionId), shop);
        assertThat(created.getStatusCode()).as("引用演示种族 / 职业建卡应当成功")
                .isEqualTo(HttpStatus.OK);
        assertThat(data(created).get("raceId")).isEqualTo(raceId);
        assertThat(data(created).get("professionId")).isEqualTo(professionId);
    }

    /**
     * （契约 §29.6）：默认分组「演示店家组」按名幂等，演示店家 / 玩家归入，管理员保持 NULL。
     *
     * 判据分三层：
     * 1. **幂等**：跑两次种子后同名分组仍只有一行（按名判存在，不靠随机 ID）；
     * 2. **归入**：`demo_shop` / `demo_player` 的 `group_id` = 该组 ID；
     * 3. **不覆盖**：先手工把 `demo_player` 改到「另一个组」，再跑种子——它必须还在那个组
     *    （纪律 3：绝不覆盖已存在的账号），而 `demo_shop` 仍归默认组。
     *
     * 同 `DemoRaceProfessionSeedTest` 的其它用例，本类用独立的库（target/it-db/demo-seed）。
     */
    @Test
    void demoDefaultShopGroupIsSeededIdempotentlyAndAccountsAreAssigned() {
        // 先在「演示账号已存在」的状态下跑一次（同一库文件可能保留了上次运行的演示账号），
        // 再把它们的 group_id 清空 —— 这就精确复现了「此前建的老演示库」。
        demoDataSeeder().run(null);
        jdbc.update("update public.t_user set group_id = null where login_name in (?, ?)",
                DemoDataSeeder.SHOP_LOGIN, DemoDataSeeder.PLAYER_LOGIN);

        // 升级补写：分组按名创建，两个演示账号归入
        demoDataSeeder().run(null);

        String groupId = jdbc.queryForObject(
                "select group_id from public.t_shop_group where group_name = ?",
                String.class, DemoDataSeeder.DEMO_GROUP_NAME);
        assertThat(groupId).as("默认演示分组应当存在").isNotBlank();
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_shop_group where group_name = ?",
                Integer.class, DemoDataSeeder.DEMO_GROUP_NAME))
                .as("按名幂等：重复种子后仍只有一行").isEqualTo(1);

        assertThat(jdbc.queryForObject(
                "select group_id from public.t_user where login_name = ?",
                String.class, DemoDataSeeder.SHOP_LOGIN))
                .as("演示店家应归入默认组").isEqualTo(groupId);
        assertThat(jdbc.queryForObject(
                "select group_id from public.t_user where login_name = ?",
                String.class, DemoDataSeeder.PLAYER_LOGIN))
                .as("演示玩家应归入默认组").isEqualTo(groupId);

        // 「绝不覆盖」：手工把演示玩家挪到另一个组，再跑种子——它不得被搬回默认组
        String otherGroupId = shopGroupService.create(
                new com.flyfish.prd.shopgroup.ShopGroupDtos.SaveShopGroupRequest(
                        "另一个演示组-" + suffix)).groupId();
        jdbc.update("update public.t_user set group_id = ? where login_name = ?",
                otherGroupId, DemoDataSeeder.PLAYER_LOGIN);

        demoDataSeeder().run(null);

        assertThat(jdbc.queryForObject(
                "select group_id from public.t_user where login_name = ?",
                String.class, DemoDataSeeder.PLAYER_LOGIN))
                .as("已有归属不得被种子覆盖").isEqualTo(otherGroupId);
        assertThat(jdbc.queryForObject(
                "select group_id from public.t_user where login_name = ?",
                String.class, DemoDataSeeder.SHOP_LOGIN))
                .as("演示店家的归属保持默认组").isEqualTo(groupId);

        // 收尾还原：本用例把演示玩家挪到了「另一个演示组」，而演示在途战役拉人要求同组
        // （应用层校验第 43 条）——不还原的话，同库的演示战役用例若重建战役会被 40925 挡下。
        jdbc.update("update public.t_user set group_id = ? where login_name = ?",
                groupId, DemoDataSeeder.PLAYER_LOGIN);
    }

    // ---------- 辅助 ----------

    /**
     * 手工造一个种子器实例（它在测试上下文里不是 Bean：`app.demo.enabled` 默认关闭）。
     *
     * 构造参数刻意一个个列出来：种子器加依赖时这里会编译失败，提醒"新加的种子数据
     * 也要在测试里覆盖"——比反射/自动装配更吵，但更诚实。
     */
    private DemoDataSeeder demoDataSeeder() {
        return new DemoDataSeeder(userRepository, userService, scenarioService, chapterService,
                bookshelfService, shareService, itemService, raceService, professionService,
                shopGroupService, warehouseService, campaignService, mapService, characterService,
                campaignCharacterService, battleService, positionService, staminaStore,
                talentService, skillService, characterItemService, characterAbilityService,
                warehouseTransferService, new CharacterCampaignLockService(jdbc));
    }

    private int countRacesByNames() {
        return jdbc.queryForObject(
                "select count(*) from public.t_race where race_name in (?, ?, ?)",
                Integer.class, DEMO_RACE_NAMES.get(0), DEMO_RACE_NAMES.get(1),
                DEMO_RACE_NAMES.get(2));
    }

    private int countProfessionsByNames() {
        return jdbc.queryForObject(
                "select count(*) from public.t_profession where profession_name in (?, ?, ?)",
                Integer.class, DEMO_PROFESSION_NAMES.get(0), DEMO_PROFESSION_NAMES.get(1),
                DEMO_PROFESSION_NAMES.get(2));
    }

    private Map<String, Integer> nameCounts(List<Map<String, Object>> rows, String field) {
        Map<String, Integer> counts = new HashMap<>();
        for (Map<String, Object> row : rows) {
            counts.merge(row.get(field).toString(), 1, Integer::sum);
        }
        return counts;
    }

    private String demoIdByName(ResponseEntity<Map> listResponse, String idField,
                                String nameField, String name) {
        assertThat(listResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        for (Map<String, Object> row : dataList(listResponse)) {
            if (name.equals(row.get(nameField))) {
                return row.get(idField).toString();
            }
        }
        throw new AssertionError("列表里找不到演示定义：" + name);
    }
}
