package com.flyfish.prd;

import com.flyfish.prd.demo.DemoDataSeeder;
import com.flyfish.prd.item.ItemService;
import com.flyfish.prd.profession.ProfessionService;
import com.flyfish.prd.race.RaceService;
import com.flyfish.prd.scenario.ChapterService;
import com.flyfish.prd.scenario.ScenarioService;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.shelf.BookshelfService;
import com.flyfish.prd.shelf.ScenarioShareService;
import com.flyfish.prd.user.UserRepository;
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

    /**
     * 跑两次种子：
     * 1. 第一次造出 3 种族 + 3 职业；
     * 2. 第二次不重复插（按名判存在）——两次之后表里仍是 3 + 3，账号也只有一份；
     * 3. 演示定义可用：登录用户能从接口读到、建 NPC 时引用它们是 200；
     * 4. `T_RACE_ATTR` 仍留空（批次 17 口径：没配 = 五项按 0 读，§27.5）。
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
                "raceId", raceId,
                "professionId", professionId), shop);
        assertThat(created.getStatusCode()).as("引用演示种族 / 职业建卡应当成功")
                .isEqualTo(HttpStatus.OK);
        assertThat(data(created).get("raceId")).isEqualTo(raceId);
        assertThat(data(created).get("professionId")).isEqualTo(professionId);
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
                bookshelfService, shareService, itemService, raceService, professionService);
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
