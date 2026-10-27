package com.flyfish.prd;

import com.flyfish.prd.battle.BattleService;
import com.flyfish.prd.campaign.CampaignCharacterService;
import com.flyfish.prd.campaign.CampaignDtos;
import com.flyfish.prd.campaign.CampaignService;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.demo.DemoDataSeeder;
import com.flyfish.prd.item.ItemService;
import com.flyfish.prd.map.MapService;
import com.flyfish.prd.profession.ProfessionService;
import com.flyfish.prd.race.RaceService;
import com.flyfish.prd.scenario.ChapterService;
import com.flyfish.prd.scenario.ScenarioService;
import com.flyfish.prd.shelf.BookshelfService;
import com.flyfish.prd.shelf.ScenarioShareService;
import com.flyfish.prd.shopgroup.ShopGroupService;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.warehouse.WarehouseService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 演示在途战役种子的幂等 / 补种测试（批次 48，契约 §53.6；kickoff §6.3）。
 *
 * 与 {@link DemoRaceProfessionSeedTest} 用**同一个独立库**（`target/it-db/demo-seed`）：
 * `DemoDataSeeder` 不是测试上下文里的 Bean（`app.demo.enabled` 默认关闭），要手工 new 出来跑；
 * 它造的数据会落进库里，所以不能落在共享的 `target/it-db/api`。
 *
 * 判据分两层：
 * 1. **幂等**：跑两次种子后，战役 / 成员 / 场次 / 出勤 / 角色卡 / 战斗 / 物品归属都只有一份；
 * 2. **老库补种**：把四件演示物品的 `creator_id` 清空、把演示战役整块删掉（= 批次 48 之前的
 *    演示库形态），再跑两次种子——物品归属补回、战役重建一次且不重复。
 *
 * 战役的「已存在」判定必须并上历史（`listHistory`）：`listMine` 只返回未结束的战役，
 * 演示时若有人把这一团结束 / 取消了，只查 `listMine` 会按名找不到、重启又造一个。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:file:./target/it-db/demo-seed;AUTO_SERVER=TRUE"
})
class DemoCampaignSeedTest extends AbstractApiTest {

    /** 契约 §53.6 冻结的四件演示物品（物品名就是幂等键）。 */
    private static final List<String> DEMO_ITEM_NAMES =
            List.of("演示·铁剑", "演示·皮甲", "演示·行囊", "演示·治疗药水");

    /** 演示战役的固定名（幂等键）。 */
    private static final String DEMO_CAMPAIGN_NAME = DemoDataSeeder.DEMO_CAMPAIGN_NAME;

    /**
     * 构造种子器要的全部依赖（种子器加依赖时这里会编译失败，提醒"新种子数据也要覆盖"——
     * 与 {@link DemoRaceProfessionSeedTest#demoDataSeeder()} 同一条做法，刻意逐个列出、不用反射）。
     */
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

    /**
     * 两次种子后：演示战役恰好 1 个且在途，成员 / 场次 / 出勤 / 角色卡 / 战斗都只有一份，
     * 四件演示物品的创建者是演示店家。
     */
    @Test
    void demoCampaignIsSeededIdempotently() {
        // ---------- 两次种子：第二次必须按名整块跳过 ----------
        demoDataSeeder().run(null);
        demoDataSeeder().run(null);

        String shopId = demoUserId(DemoDataSeeder.SHOP_LOGIN);
        String playerId = demoUserId(DemoDataSeeder.PLAYER_LOGIN);

        // ---------- 战役：恰好 1 个，名称为「迷雾灯塔·在途团」，状态进行中 ----------
        // 走服务读口（冒烟第 82 条读的就是它），而不是只信库里的行数
        List<CampaignDtos.CampaignView> openCampaigns = campaignService.listMine(shopId);
        assertThat(openCampaigns).as("演示店家名下应当恰好有一个未结束战役（重复种子不建第二个）")
                .hasSize(1);
        CampaignDtos.CampaignView campaign = openCampaigns.get(0);
        assertThat(campaign.campaignName()).isEqualTo(DEMO_CAMPAIGN_NAME);
        assertThat(campaign.status()).as("第二场开始后战役转为进行中").isEqualTo("ONGOING");
        assertThat(campaignService.listHistory(shopId)).as("演示战役不是历史战役").isEmpty();

        String campaignId = campaign.campaignId();

        // ---------- 成员：1 条 ACTIVE，且是演示玩家 ----------
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign_member where campaign_id = ?",
                Integer.class, campaignId)).as("成员恰好 1 条").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign_member "
                        + "where campaign_id = ? and user_id = ? and status = 'ACTIVE'",
                Integer.class, campaignId, playerId))
                .as("演示玩家在团（ACTIVE）").isEqualTo(1);

        // ---------- 场次：3 条（1 已结束 / 1 已开始未结束 / 1 计划中） ----------
        assertThat(sessionCount(campaignId)).as("三场场次").isEqualTo(3);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_session where campaign_id = ? and status = 'FINISHED'",
                Integer.class, campaignId)).as("第 1 场已结束").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_session where campaign_id = ? and status = 'PLANNED' "
                        + "and actual_start_at is not null and actual_end_at is null",
                Integer.class, campaignId)).as("第 2 场已开始但未结束").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_session where campaign_id = ? and status = 'PLANNED' "
                        + "and actual_start_at is null",
                Integer.class, campaignId)).as("第 3 场还没开始").isEqualTo(1);

        // 第 1 场的进度章节 = 剧本「迷雾灯塔」的第一章
        String firstChapterId = jdbc.queryForObject(
                "select c.chapter_id from public.t_chapter c "
                        + "join public.t_scenario s on s.scenario_id = c.scenario_id "
                        + "where s.scenario_name = ? and c.chapter_no = 1",
                String.class, DemoDataSeeder.DEMO_SCENARIO_NAME);
        assertThat(jdbc.queryForObject(
                "select progress_chapter_id from public.t_session where campaign_id = ? and status = 'FINISHED'",
                String.class, campaignId)).as("第 1 场的进度章节 = 第一章").isEqualTo(firstChapterId);

        // ---------- 出勤：1 条 PRESENT，且演示玩家到场 ----------
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_session_attendance a "
                        + "join public.t_session s on s.session_id = a.session_id where s.campaign_id = ?",
                Integer.class, campaignId)).as("出勤恰好 1 条").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_session_attendance a "
                        + "join public.t_session s on s.session_id = a.session_id "
                        + "where s.campaign_id = ? and a.user_id = ? and a.status = 'PRESENT'",
                Integer.class, campaignId, playerId)).as("演示玩家第 1 场到场（PRESENT）").isEqualTo(1);

        // ---------- 战役角色卡：2 张（NPC + PLAYER），都在战役里且 ACTIVE ----------
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign_character where campaign_id = ?",
                Integer.class, campaignId)).as("战役角色卡恰好 2 张").isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign_character cc "
                        + "join public.t_character c on c.character_id = cc.character_id "
                        + "where cc.campaign_id = ? and cc.status = 'ACTIVE' "
                        + "and c.character_kind = 'NPC' and c.character_name = ? and c.user_id = ?",
                Integer.class, campaignId, DemoDataSeeder.DEMO_NPC_CARD_NAME, shopId))
                .as("NPC 卡「演示·守塔人」在战役里在用、属演示店家").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign_character cc "
                        + "join public.t_character c on c.character_id = cc.character_id "
                        + "where cc.campaign_id = ? and cc.status = 'ACTIVE' "
                        + "and c.character_kind = 'PLAYER' and c.character_name = ? and c.user_id = ?",
                Integer.class, campaignId, DemoDataSeeder.DEMO_PLAYER_CARD_NAME, playerId))
                .as("玩家卡「演示·调查员」在战役里在用、属演示玩家").isEqualTo(1);

        // ---------- 战斗：1 场 ONGOING，2 名参战者，先手已结算 ----------
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_battle where campaign_id = ?",
                Integer.class, campaignId)).as("恰好 1 场战斗").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_battle where campaign_id = ? and status = 'ONGOING'",
                Integer.class, campaignId)).as("战斗进行中").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_battle b join public.t_map m on m.map_id = b.map_id "
                        + "where b.campaign_id = ? and m.map_name = ?",
                Integer.class, campaignId, DemoDataSeeder.DEMO_MAP_NAME))
                .as("战斗在「演示·灯塔外滩」地图上").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_battle_participant p "
                        + "join public.t_battle b on b.battle_id = p.battle_id where b.campaign_id = ?",
                Integer.class, campaignId)).as("双方两张战役角色卡都参战").isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_battle_participant p "
                        + "join public.t_battle b on b.battle_id = p.battle_id "
                        + "where b.campaign_id = ? and p.initiative_order is not null",
                Integer.class, campaignId)).as("先手已结算（两名参战者都有名次）").isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_battle_participant p "
                        + "join public.t_battle b on b.battle_id = p.battle_id "
                        + "where b.campaign_id = ? and p.campaign_character_id in "
                        + "(select campaign_character_id from public.t_campaign_character where campaign_id = ?)",
                Integer.class, campaignId, campaignId))
                .as("参战者就是本战役的两张角色卡").isEqualTo(2);

        // ---------- 物品归属：四件演示物品的 creator_id = 演示店家 ----------
        assertThat(demoItemsOwnedByCount(shopId))
                .as("四件演示物品都由演示店家创建").isEqualTo(DEMO_ITEM_NAMES.size());

        // 两次种子都只造一份：再数一遍战役名
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign where campaign_name = ?",
                Integer.class, DEMO_CAMPAIGN_NAME)).as("按名判存在：重复种子不建第二个战役").isEqualTo(1);
    }

    /**
     * 老演示库补种：物品 `creator_id` 为空、演示战役整块不存在时，再跑两次种子——
     * 物品归属补回、战役重建**一次且只有一次**，各块数据齐。
     */
    @Test
    void oldDemoLibraryIsBackfilledWithoutDuplicates() {
        // 先把演示库造齐（同库其它用例可能已经造过，也可能还没造）
        demoDataSeeder().run(null);

        String shopId = demoUserId(DemoDataSeeder.SHOP_LOGIN);

        // ---------- 制造「批次 48 之前的演示库」 ----------
        // 1) 物品没有创建者（本批之前 T_ITEM 根本没有这一列）
        jdbc.update("update public.t_item set creator_id = null where item_name in (?, ?, ?, ?)",
                DEMO_ITEM_NAMES.get(0), DEMO_ITEM_NAMES.get(1),
                DEMO_ITEM_NAMES.get(2), DEMO_ITEM_NAMES.get(3));
        assertThat(demoItemsOwnedByCount(shopId)).as("前置：物品归属已被清空").isZero();
        // 2) 演示战役整块不存在（批次 48 之前演示库没有任何战役）
        deleteDemoCampaignRows();
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign where campaign_name = ?",
                Integer.class, DEMO_CAMPAIGN_NAME)).as("前置：演示战役已删除").isZero();

        // 3) 同库其它用例可能把演示玩家挪到别的组；演示战役拉人要求同组（校验第 43 条），先放回默认组
        restoreDemoAccountsToDefaultGroup();

        // ---------- 补种两次 ----------
        demoDataSeeder().run(null);
        demoDataSeeder().run(null);

        // ---------- 物品归属补回，已有值 / 找不到不改（此处是"补空"路径） ----------
        assertThat(demoItemsOwnedByCount(shopId))
                .as("老演示库里为空的 creator_id 已被补回（只补空）")
                .isEqualTo(DEMO_ITEM_NAMES.size());

        // ---------- 战役重建一次且不重复 ----------
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign where campaign_name = ?",
                Integer.class, DEMO_CAMPAIGN_NAME)).as("按名幂等：重建后仍只有 1 个战役").isEqualTo(1);
        String campaignId = jdbc.queryForObject(
                "select campaign_id from public.t_campaign where campaign_name = ?",
                String.class, DEMO_CAMPAIGN_NAME);
        assertThat(jdbc.queryForObject(
                "select status from public.t_campaign where campaign_id = ?",
                String.class, campaignId)).as("重建的战役同样在途").isEqualTo("ONGOING");
        assertThat(sessionCount(campaignId)).as("重建的战役同样有 3 场场次").isEqualTo(3);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_session_attendance a "
                        + "join public.t_session s on s.session_id = a.session_id where s.campaign_id = ?",
                Integer.class, campaignId)).as("重建的战役同样有 1 条出勤").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign_character where campaign_id = ?",
                Integer.class, campaignId)).as("重建的战役同样有 2 张角色卡").isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_battle where campaign_id = ?",
                Integer.class, campaignId)).as("重建的战役同样有 1 场战斗").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_battle_participant p "
                        + "join public.t_battle b on b.battle_id = p.battle_id where b.campaign_id = ?",
                Integer.class, campaignId)).as("重建的战斗同样有 2 名参战者").isEqualTo(2);

        // ---------- 再验 `listHistory` 分支：战役被演示用户结束 / 取消后，重启不得再建第二个 ----------
        // 幂等「按名判存在」不能只看 listMine（它只返回未结束的战役）——这一小段就是那个分支的判据。
        jdbc.update("update public.t_campaign set status = 'COMPLETED', end_date = current_date"
                + " where campaign_id = ?", campaignId);
        assertThat(campaignService.listMine(shopId)).as("已结束的演示战役不在未结束列表里").isEmpty();
        assertThat(campaignService.listHistory(shopId)).as("已结束的演示战役出现在历史列表里").hasSize(1);

        demoDataSeeder().run(null);

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign where campaign_name = ?",
                Integer.class, DEMO_CAMPAIGN_NAME))
                .as("已结束的同名战役也算存在：重启不得再造一个").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select status from public.t_campaign where campaign_id = ?",
                String.class, campaignId)).as("种子不把已结束的演示战役改回进行中").isEqualTo("COMPLETED");

        // 收尾还原：其它用例（含本类另一个、以及同库的 DemoRaceProfessionSeedTest）都假设
        // 演示战役是「进行中」，这里把它改回去，避免用例顺序影响结果。
        jdbc.update("update public.t_campaign set status = 'ONGOING', end_date = null"
                + " where campaign_id = ?", campaignId);
    }

    // ---------- 辅助 ----------

    /** 手工造一个种子器实例（它在测试上下文里不是 Bean：`app.demo.enabled` 默认关闭）。 */
    private DemoDataSeeder demoDataSeeder() {
        return new DemoDataSeeder(userRepository, userService, scenarioService, chapterService,
                bookshelfService, shareService, itemService, raceService, professionService,
                shopGroupService, warehouseService, campaignService, mapService, characterService,
                campaignCharacterService, battleService);
    }

    private String demoUserId(String loginName) {
        String userId = jdbc.queryForObject(
                "select user_id from public.t_user where login_name = ?", String.class, loginName);
        assertThat(userId).as("演示账号 %s 应当存在", loginName).isNotBlank();
        return userId;
    }

    private int sessionCount(String campaignId) {
        return jdbc.queryForObject(
                "select count(*) from public.t_session where campaign_id = ?",
                Integer.class, campaignId);
    }

    /** 四件演示物品里 `creator_id` 等于给定用户的条数。 */
    private int demoItemsOwnedByCount(String ownerUserId) {
        return jdbc.queryForObject(
                "select count(*) from public.t_item where item_name in (?, ?, ?, ?) and creator_id = ?",
                Integer.class, DEMO_ITEM_NAMES.get(0), DEMO_ITEM_NAMES.get(1),
                DEMO_ITEM_NAMES.get(2), DEMO_ITEM_NAMES.get(3), ownerUserId);
    }

    /** 把演示战役连同它的战斗 / 场次 / 出勤 / 角色卡 / 成员整块删掉（模拟"批次 48 之前没有战役"）。 */
    private void deleteDemoCampaignRows() {
        String campaignIds = "(select campaign_id from public.t_campaign where campaign_name = ?)";
        jdbc.update("delete from public.t_battle_action where battle_id in "
                + "(select battle_id from public.t_battle where campaign_id in " + campaignIds + ")",
                DEMO_CAMPAIGN_NAME);
        jdbc.update("delete from public.t_battle_participant where battle_id in "
                + "(select battle_id from public.t_battle where campaign_id in " + campaignIds + ")",
                DEMO_CAMPAIGN_NAME);
        jdbc.update("delete from public.t_battle where campaign_id in " + campaignIds,
                DEMO_CAMPAIGN_NAME);
        jdbc.update("delete from public.t_session_attendance where session_id in "
                + "(select session_id from public.t_session where campaign_id in " + campaignIds + ")",
                DEMO_CAMPAIGN_NAME);
        jdbc.update("delete from public.t_session where campaign_id in " + campaignIds,
                DEMO_CAMPAIGN_NAME);
        jdbc.update("delete from public.t_campaign_character where campaign_id in " + campaignIds,
                DEMO_CAMPAIGN_NAME);
        jdbc.update("delete from public.t_campaign_member where campaign_id in " + campaignIds,
                DEMO_CAMPAIGN_NAME);
        jdbc.update("delete from public.t_campaign where campaign_name = ?", DEMO_CAMPAIGN_NAME);
    }

    /** 把两个演示账号放回默认演示分组（同库其它用例可能改过演示玩家的组）。 */
    private void restoreDemoAccountsToDefaultGroup() {
        String groupId = jdbc.queryForObject(
                "select group_id from public.t_shop_group where group_name = ?",
                String.class, DemoDataSeeder.DEMO_GROUP_NAME);
        assertThat(groupId).as("默认演示分组应当存在").isNotBlank();
        jdbc.update("update public.t_user set group_id = ? where login_name in (?, ?)",
                groupId, DemoDataSeeder.SHOP_LOGIN, DemoDataSeeder.PLAYER_LOGIN);
    }
}
