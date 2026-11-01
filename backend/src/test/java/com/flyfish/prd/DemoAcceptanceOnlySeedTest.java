package com.flyfish.prd;

import com.flyfish.prd.campaign.CampaignDtos;
import com.flyfish.prd.character.CharacterKinds;
import com.flyfish.prd.campaign.CampaignService;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.demo.DemoDataSeeder;
import com.flyfish.prd.map.MapEntity;
import com.flyfish.prd.map.MapService;
import com.flyfish.prd.scenario.ScenarioEntity;
import com.flyfish.prd.scenario.ScenarioService;
import com.flyfish.prd.shelf.BookshelfEntity;
import com.flyfish.prd.shelf.BookshelfService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * **验收库裁剪**的判据（批次 63 返工，用户 2026-11-01 口径：
 * 「每批次交付验收前，需要**只留用于验收最新批次的测试数据**，以免旧批次产生影响」）。
 *
 * 做法是 `app.demo.acceptance-only=true`：{@link DemoDataSeeder} 跳过老演示数据集
 * （迷雾灯塔剧本 / 书架 / 在途战役 / 场次 / 战斗 / 两张演示卡的落位），只造账号 / 定义 /
 * 物品 / 仓库 / **验收数据集**。
 *
 * **本类必须独立库 + 独立上下文**：它把属性设成 `true`，而 {@link DemoAcceptanceSeedTest}
 * 与 {@link DemoCampaignSeedTest} 都要求默认值 `false`（两者都造）。共库会互相踩。
 *
 * 防的退化：有人在 `run()` 里把「跳过老演示数据」那段的条件写反 / 写漏，
 * 验收库又变回「验收数据 + 一堆旧批次东西」，用户当场分不清哪个是验收对象。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:file:./target/it-db/demo-acceptance-only;AUTO_SERVER=TRUE",
        // **必须打开 app.demo.enabled**：本类的判据要的是"真实 Bean 在启动时按 @Value 跑一遍"。
        // 别的演示种子测试（DemoAcceptanceSeedTest 等）是 `new DemoDataSeeder(...)` 手工调的，
        // 那样 `@Value` 注入不生效、`acceptance-only` 会是默认 false —— 这里不能走那条路。
        "app.demo.enabled=true",
        "app.demo.acceptance-only=true"
})
class DemoAcceptanceOnlySeedTest extends AbstractApiTest {

    /** 老演示数据集里**不该出现**在验收库里的东西（名字与 DemoDataSeeder 的常量同源）。 */
    private static final String LEGACY_SCENARIO = DemoDataSeeder.DEMO_SCENARIO_NAME;
    private static final String LEGACY_SHELF = DemoDataSeeder.DEMO_SHELF_NAME;
    private static final String LEGACY_CAMPAIGN = DemoDataSeeder.DEMO_CAMPAIGN_NAME;
    private static final String LEGACY_MAP = DemoDataSeeder.DEMO_MAP_NAME;

    @Autowired
    private ScenarioService scenarioService;

    @Autowired
    private BookshelfService bookshelfService;

    @Autowired
    private CampaignService campaignService;

    @Autowired
    private MapService mapService;

    @Autowired
    private CharacterService characterService;

    @Test
    void acceptanceOnlyLibraryKeepsOnlyTheAcceptanceDataSet() {
        String shopId = demoUserId(DemoDataSeeder.SHOP_LOGIN);

        List<String> scenarioNames = new ArrayList<>();
        for (ScenarioEntity scenario : scenarioService.listMine(shopId)) {
            scenarioNames.add(scenario.getScenarioName());
        }
        assertThat(scenarioNames)
                .as("验收库应当**只有**验收剧本；老演示剧本「%s」必须被跳过", LEGACY_SCENARIO)
                .contains(DemoDataSeeder.ACCEPTANCE_SCENARIO_NAME)
                .doesNotContain(LEGACY_SCENARIO);

        List<String> shelfNames = new ArrayList<>();
        for (BookshelfEntity shelf : bookshelfService.listMine(shopId)) {
            shelfNames.add(shelf.getBookshelfName());
        }
        assertThat(shelfNames)
                .as("验收库应当**只有**验收书架；老演示书架「%s」必须被跳过", LEGACY_SHELF)
                .contains(DemoDataSeeder.ACCEPTANCE_SHELF_NAME)
                .doesNotContain(LEGACY_SHELF);

        List<String> campaignNames = new ArrayList<>();
        for (CampaignDtos.CampaignView campaign : campaignService.listMine(shopId)) {
            campaignNames.add(campaign.campaignName());
        }
        assertThat(campaignNames)
                .as("验收库应当**只有**验收战役；老演示战役「%s」必须被跳过（它是用户被误导的元凶）",
                        LEGACY_CAMPAIGN)
                .contains(DemoDataSeeder.ACCEPTANCE_CAMPAIGN_NAME)
                .doesNotContain(LEGACY_CAMPAIGN);

        List<String> mapNames = new ArrayList<>();
        for (MapEntity map : mapService.listMine(shopId)) {
            mapNames.add(map.getMapName());
        }
        assertThat(mapNames)
                .as("验收库不应当有老演示地图「%s」", LEGACY_MAP)
                .doesNotContain(LEGACY_MAP);
        assertThat(mapNames)
                .as("验收数据集的三张地图仍要在")
                .contains(DemoDataSeeder.ACCEPTANCE_MAP_NAMES.toArray(new String[0]));
    }

    @Test
    void acceptanceOnlyStillSeedsAllThreeCardsAndAccounts() {
        // 第二个玩家账号必须仍被创建（验收数据要用它）
        assertThat(demoUserId(DemoDataSeeder.ACCEPTANCE_PLAYER2_LOGIN))
                .as("验收库仍应创建第二个玩家账号 %s", DemoDataSeeder.ACCEPTANCE_PLAYER2_LOGIN)
                .isNotBlank();

        String shopId = demoUserId(DemoDataSeeder.SHOP_LOGIN);
        List<String> npcNames = new ArrayList<>();
        characterService.listMine(shopId, CharacterKinds.NPC).forEach(c -> npcNames.add(c.getCharacterName()));
        assertThat(npcNames)
                .as("验收库应当**只有**验收 NPC 卡；老演示卡「%s」必须被跳过", DemoDataSeeder.DEMO_NPC_CARD_NAME)
                .contains(DemoDataSeeder.ACCEPTANCE_NPC_CARD_NAME)
                .doesNotContain(DemoDataSeeder.DEMO_NPC_CARD_NAME);
    }

    /** 按登录名取 user_id（`DemoAcceptanceSeedTest` 里同名私有方法，这里复制一份，避免改公共基类）。 */
    private String demoUserId(String loginName) {
        String userId = jdbc.queryForObject(
                "select user_id from public.t_user where login_name = ?", String.class, loginName);
        assertThat(userId).as("演示账号 %s 应当存在", loginName).isNotBlank();
        return userId;
    }
}
