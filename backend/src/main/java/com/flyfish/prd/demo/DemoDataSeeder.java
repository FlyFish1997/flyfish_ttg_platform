package com.flyfish.prd.demo;

import com.flyfish.prd.item.ItemDtos;
import com.flyfish.prd.item.ItemService;
import com.flyfish.prd.item.ItemTypes;
import com.flyfish.prd.profession.ProfessionCurveDtos;
import com.flyfish.prd.profession.ProfessionDtos;
import com.flyfish.prd.profession.ProfessionService;
import com.flyfish.prd.race.RaceDtos;
import com.flyfish.prd.race.RaceService;
import com.flyfish.prd.scenario.ChapterService;
import com.flyfish.prd.scenario.ScenarioEntity;
import com.flyfish.prd.scenario.ScenarioService;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.shelf.BookshelfService;
import com.flyfish.prd.shelf.ScenarioShareService;
import com.flyfish.prd.shopgroup.ShopGroupDtos;
import com.flyfish.prd.shopgroup.ShopGroupEntity;
import com.flyfish.prd.shopgroup.ShopGroupService;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.user.UserService;
import com.flyfish.prd.warehouse.WarehouseService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 演示数据。**只在 `app.demo.enabled=true` 时生效**（默认关闭，生产不会有它）。
 *
 * 目的是让"把项目跑起来看一眼"这件事**不用先手工点二十次接口**：
 * 造好一个店家、一个玩家、一本带三章的已发布剧本、一个书架，并把它上架；
 * 批次 18 起再补四件演示物品（武器 / 防具 / 背包 / 消耗品各一件），
 * 否则物品界面与冒烟脚本没有可选项（契约 §26.6）；
 * 批次 20 起再补三条演示种族与三条演示职业（契约 §27.5），
 * 否则建卡表单的种族 / 职业下拉是空的；
 * 批次 22 起再补一个默认店家分组「演示店家组」，并把演示店家 / 演示玩家归入（契约 §29.6）——
 * 注册 / 建店家从本批起**必须选组**，没有组就连演示玩家都造不出来；
 * 批次 24 起再给演示玩家**幂等建仓库**（D34，契约 §31.2）——否则「我的仓库」页与冒烟第 42 条没有起始数据；
 * 批次 44 起再给 3 个演示职业**各补 6 级经验曲线**（D70，契约 §50.5）——
 * 否则演示库的职业轨永远不升级（曲线为空时 `CharacterProgressService` 保持职业等级不变）。
 *
 * 三条纪律：
 * 1. **幂等**：`demo_shop` 已存在就跳过账号与内容的创建——重复启动不会造出第二套演示数据；
 *    **物品 / 种族 / 职业 / 默认分组按名字单独判存在**（见 {@link #seedItems()} /
 *    {@link #seedDefinitions()} / {@link #seedDefaultGroup()}），因为它们要在"老演示库升级到本批"时补上——
 *    那时 `demo_shop` 已经存在，整体跳过就永远补不出来；
 *    **职业曲线按「职业 + 等级」判存在**（{@link #seedProfessionCurves()}），同一条道理；
 * 2. **只用公开的服务接口造数据**，不直接写库——顺带证明了这些服务在 Web 之外也能用；
 * 3. **绝不覆盖**已存在的账号（与字典种子、预设管理员同一条纪律）；
 *    老演示库里的演示账号若还没有分组，只**补空**（{@link #assignDemoUsersToGroup}），不改已有的组；
 *    演示曲线同理：管理员改过的 `required_exp` / 停用过的行**不覆盖、不重插**（契约 §50.5）。
 */
@Component
@ConditionalOnProperty(name = "app.demo.enabled", havingValue = "true")
@Order(100)   // 排在 AdminBootstrap 之后
public class DemoDataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);

    public static final String SHOP_LOGIN = "demo_shop";
    public static final String PLAYER_LOGIN = "demo_player";
    public static final String DEMO_PASSWORD = "Demo12345";

    /**
     * 默认演示分组（契约 §29.6）。**按名幂等**——名字就是幂等键，所以**不要改名**：
     * 改了会被当成新组再插一遍，而旧组还占着唯一索引。
     */
    public static final String DEMO_GROUP_NAME = "演示店家组";

    /**
     * 四件演示物品（契约 §26.6：武器 / 防具 / 背包 / 消耗品各一件）。
     *
     * 名字带「演示·」前缀：按名字判存在靠它，人一眼也看得出这是演示数据。
     * 只有武器带一条数值修正（力量 +1，`CHAR_ATTR`），用来验「`effects` 写 `T_ATTR_VALUE`」；
     * 演示背包容量 20，够装下另外三件（2 + 2 + 1 体积）。
     * 消耗品是可堆叠的（`stackable = 1`），用来验「合并单行 + 累加数量」；
     * 批次 32（D53，契约 §39.2）起消耗品带 `heal_amount = 10`，让演示数据里的治疗药水真的能喝。
     */
    private static final List<DemoItem> DEMO_ITEMS = List.of(
            new DemoItem("演示·铁剑", new ItemDtos.SaveItemRequest(
                    "演示·铁剑", ItemTypes.WEAPON, null, 2, null,
                    "一把很普通的铁剑。", "力量 +1", 0, 0, null, 0, 0, 0,
                    List.of(new ItemDtos.ItemEffectInput("STRENGTH", 1)))),
            new DemoItem("演示·皮甲", new ItemDtos.SaveItemRequest(
                    "演示·皮甲", ItemTypes.ARMOR, "BODY", 2, null,
                    "鞣制过的皮甲。", null, 0, 0, null, 0, 0, 0, List.of())),
            new DemoItem("演示·行囊", new ItemDtos.SaveItemRequest(
                    "演示·行囊", ItemTypes.BACKPACK, null, 1, 20,
                    "能装下不少东西的旅行背包。", "背包容量 20", 0, 0, null, 0, 0, 0, List.of())),
            new DemoItem("演示·治疗药水", new ItemDtos.SaveItemRequest(
                    "演示·治疗药水", ItemTypes.CONSUMABLE, null, 1, null,
                    "喝下去会好受一点。", null, 10, 0, null, 1, 0, 0, List.of())));

    /**
     * 三条演示种族（契约 §27.5：人类 / 精灵 / 矮人）。
     *
     * 名字就是幂等键（`T_RACE` 没有唯一约束，按名判存在），所以**不要改名**——
     * 改了会被当成新数据再插一遍。说明只是给人看的，不参与任何校验。
     */
    private static final List<RaceDtos.SaveRaceRequest> DEMO_RACES = List.of(
            new RaceDtos.SaveRaceRequest("人类", "适应力最强的种族，什么都学得会。"),
            new RaceDtos.SaveRaceRequest("精灵", "长寿而敏感，天生与魔法亲近。"),
            new RaceDtos.SaveRaceRequest("矮人", "生于石下，手艺与酒量都硬。"));

    /**
     * 三条演示职业（契约 §27.5：战士 / 法师 / 盗贼）。
     *
     * 同样按名幂等。批次 44（契约 §50.5）起它们的**等级经验曲线**由 {@link #seedProfessionCurves()}
     * 单独补：`required_exp = 100 × 等级`，各 6 级；曲线按「职业 + 等级」幂等，改了名就会
     * 被当成新职业再插一遍（曲线也跟着再补一份），所以**不要改名**。
     */
    private static final List<ProfessionDtos.SaveProfessionRequest> DEMO_PROFESSIONS = List.of(
            new ProfessionDtos.SaveProfessionRequest("战士", "正面接战、以力破巧。"),
            new ProfessionDtos.SaveProfessionRequest("法师", "以知识为刃，操纵元素。"),
            new ProfessionDtos.SaveProfessionRequest("盗贼", "开锁、潜行、翻墙，样样精通。"));

    /**
     * 演示职业曲线的级数：契约 §50.5「3 个演示职业各 6 行」。
     *
     * 6 级足够演示「职业轨会升级」，又不至于把演示库刷成一大张表；管理员自建职业的曲线
     * 仍然为空（§50.5 末行），由管理员自行录入。
     */
    private static final int DEMO_CURVE_LEVELS = 6;

    /** 演示曲线的单级经验步长：契约 §50.5「`required_exp = 100 × profession_level`」。 */
    private static final int DEMO_CURVE_EXP_STEP = 100;

    private final UserRepository userRepository;
    private final UserService userService;
    private final ScenarioService scenarioService;
    private final ChapterService chapterService;
    private final BookshelfService bookshelfService;
    private final ScenarioShareService shareService;
    private final ItemService itemService;
    private final RaceService raceService;
    private final ProfessionService professionService;
    private final ShopGroupService shopGroupService;
    private final WarehouseService warehouseService;

    public DemoDataSeeder(UserRepository userRepository,
                          UserService userService,
                          ScenarioService scenarioService,
                          ChapterService chapterService,
                          BookshelfService bookshelfService,
                          ScenarioShareService shareService,
                          ItemService itemService,
                          RaceService raceService,
                          ProfessionService professionService,
                          ShopGroupService shopGroupService,
                          WarehouseService warehouseService) {
        this.userRepository = userRepository;
        this.userService = userService;
        this.scenarioService = scenarioService;
        this.chapterService = chapterService;
        this.bookshelfService = bookshelfService;
        this.shareService = shareService;
        this.itemService = itemService;
        this.raceService = raceService;
        this.professionService = professionService;
        this.shopGroupService = shopGroupService;
        this.warehouseService = warehouseService;
    }

    @Override
    public void run(ApplicationArguments args) {
        // 物品 / 种族 / 职业 / 曲线 / 默认分组先补：老演示库里 demo_shop 已经存在时，下面的整体跳过会让它们永远补不出来
        seedItems();
        seedDefinitions();
        seedProfessionCurves();
        String demoGroupId = seedDefaultGroup();

        if (userRepository.existsByLoginName(SHOP_LOGIN)) {
            // 老演示库升级：账号已存在，但可能是批次 22 之前建的（没有分组）→ 只补空，不覆盖
            assignDemoUsersToGroup(demoGroupId);
            // 仓库是批次 24 才有的演示数据：不能挂在整体跳过之后，否则老演示库永远补不出来
            seedWarehouse();
            log.info("演示数据已存在（{}），跳过账号与内容；默认分组已确保存在", SHOP_LOGIN);
            return;
        }
        log.info("正在创建演示数据……");

        UserEntity shop = userService.createUser(
                SHOP_LOGIN, DEMO_PASSWORD, "演示店家", Roles.SHOP, demoGroupId);
        UserEntity player = userService.createUser(
                PLAYER_LOGIN, DEMO_PASSWORD, "演示玩家", Roles.PLAYER, demoGroupId);

        // 一本带三章的剧本（批次 27 / D43-①，契约 §34.2 第 1 行）：发布剧本的前置是
        // **该剧本下所有章节都已发布**，所以先逐章发布再发布剧本；否则种子器自己会撞 40930。
        ScenarioEntity scenario = scenarioService.create("迷雾灯塔", "三个人、一座灯塔、一个不该亮的夜晚。", shop.getUserId());
        List<String> chapterIds = List.of(
                chapterService.create(scenario.getScenarioId(), shop.getUserId(), 1, "第一章·抵岸", "渡船在雾里靠岸，码头没有人。").getChapterId(),
                chapterService.create(scenario.getScenarioId(), shop.getUserId(), 2, "第二章·灯芯", "守塔人失踪了，灯却每晚准时亮起。").getChapterId(),
                chapterService.create(scenario.getScenarioId(), shop.getUserId(), 3, "第三章·退潮", "潮水退去，礁石间露出不该有的东西。").getChapterId());
        for (String chapterId : chapterIds) {
            chapterService.publish(chapterId, shop.getUserId());
        }
        scenarioService.publish(scenario.getScenarioId(), shop.getUserId());

        // 一个书架，把它上架
        var shelf = bookshelfService.create(shop.getUserId(), "本店招牌本");
        bookshelfService.shelve(shelf.getBookshelfId(), shop.getUserId(), scenario.getScenarioId());

        // 一个草稿剧本——给体验页用来看"未发布不能上架"
        scenarioService.create("半成品剧本（草稿）", "故意留成草稿，用来试「未发布不能上架」。", shop.getUserId());

        // 批次 24（D34）：演示玩家要有一个仓库，否则「我的仓库」页与冒烟第 42 条没有起始数据
        seedWarehouse();

        log.info("演示数据就绪：店家 {} / 玩家 {}，密码都是 {}",
                SHOP_LOGIN, PLAYER_LOGIN, DEMO_PASSWORD);
    }

    /**
     * 给演示玩家**幂等**建仓库（批次 24 / D34，契约 §31.2：容量默认 100）。
     *
     * 幂等本身由 {@link WarehouseService#ensureWarehouse} 保证（按 `user_id` 取，没有才建；
     * 库里 `uq_t_warehouse_user_id` 是最终防线），所以重复启动不会建出第二个。
     * 玩家不存在时静默跳过——演示库被人工清掉某个账号时，不该让整个启动失败。
     */
    private void seedWarehouse() {
        userRepository.findByLoginName(PLAYER_LOGIN)
                .ifPresent(player -> warehouseService.ensureWarehouse(player.getUserId()));
    }

    /**
     * 补四件演示物品（**按物品名不存在才插**，保持幂等）。
     *
     * 为什么不跟账号一起"整体跳过"：物品是批次 18 才有的演示数据，而一个已经跑过批次的
     * 演示库里 `demo_shop` 早就在了——整体跳过会让它永远看不到物品，界面与冒烟脚本也就没得选。
     */
    private void seedItems() {
        int created = 0;
        for (DemoItem demo : DEMO_ITEMS) {
            if (itemService.existsByName(demo.itemName())) {
                continue;
            }
            itemService.create(demo.request());
            created++;
        }
        if (created > 0) {
            log.info("演示物品已补 {} 件（共 {} 件）", created, DEMO_ITEMS.size());
        }
    }

    /** 一件演示物品：名字（幂等键）+ 建它的请求体。 */
    private record DemoItem(String itemName, ItemDtos.SaveItemRequest request) {
    }

    /**
     * 补默认演示分组（批次 22，契约 §29.6）：**按名幂等**，且**独立于 `demo_shop` 的整体跳过分支**——
     * 老演示库里账号早就在了，而分组是批次 22 才有的；挂在整体跳过后面它就永远补不出来。
     *
     * 返回分组 ID 供下面的账号归组使用（已存在则复用，不重复建）。
     */
    private String seedDefaultGroup() {
        ShopGroupEntity existing = shopGroupService.findByName(DEMO_GROUP_NAME);
        if (existing != null) {
            return existing.getGroupId();
        }
        ShopGroupDtos.ShopGroupView created = shopGroupService.create(
                new ShopGroupDtos.SaveShopGroupRequest(DEMO_GROUP_NAME));
        log.info("演示默认分组已创建：{}", DEMO_GROUP_NAME);
        return created.groupId();
    }

    /**
     * 把演示店家 / 演示玩家归入默认分组（契约 §29.6）：**只补空，绝不覆盖**已有归属。
     *
     * 老的演示库升级上来时，两个演示账号是批次 22 之前建的（`group_id = NULL`）；
     * 不补的话，演示环境里「拉人同组闸」与「选人按组过滤」两条都看不到演示数据。
     * `admin` 保持 NULL（管理员不属于任何组，§29.2）。
     */
    private void assignDemoUsersToGroup(String groupId) {
        for (String login : List.of(SHOP_LOGIN, PLAYER_LOGIN)) {
            userRepository.findByLoginName(login)
                    .filter(user -> user.getGroupId() == null)
                    .ifPresent(user -> userService.assignGroup(user.getUserId(), groupId));
        }
    }

    /**
     * 补三条演示种族与三条演示职业（契约 §27.5，批次 20）。
     *
     * **按名字不存在才插**，两份数据各自独立判存在——重复启动、重复调用都不会插第二遍。
     * 与 {@link #seedItems()} 同一条理由：这些是后加的演示数据，不能挂在 `demo_shop` 的整体跳过后面。
     *
     * ⚠️ **不写 `T_RACE_ATTR`**：种族值保持留空，建卡时五项按 0 读（批次 17 冻结口径，§27.5）。
     * 本方法只调定义维护服务，连 `RaceAttrService` 都不注入——从结构上避免「顺手补一行数值」。
     */
    private void seedDefinitions() {
        int racesCreated = 0;
        for (RaceDtos.SaveRaceRequest demo : DEMO_RACES) {
            if (raceService.existsByName(demo.raceName())) {
                continue;
            }
            raceService.create(demo);
            racesCreated++;
        }
        if (racesCreated > 0) {
            log.info("演示种族已补 {} 条（共 {} 条）", racesCreated, DEMO_RACES.size());
        }

        int professionsCreated = 0;
        for (ProfessionDtos.SaveProfessionRequest demo : DEMO_PROFESSIONS) {
            if (professionService.existsByName(demo.professionName())) {
                continue;
            }
            professionService.create(demo);
            professionsCreated++;
        }
        if (professionsCreated > 0) {
            log.info("演示职业已补 {} 条（共 {} 条）", professionsCreated, DEMO_PROFESSIONS.size());
        }
    }

    /**
     * 补 3 个演示职业各 6 级的经验曲线（批次 44，契约 §50.5）。
     *
     * 三个口径：
     * 1. **幂等按「职业 + 等级」**：已有行（**含停用行**）就跳过——重启不重复插，也**不覆盖**
     *    管理员改过的 `required_exp`（§50.5 第 2 行）；
     * 2. **只给演示职业补**：按职业名找 id，找不到（演示职业被人工清掉）就跳过，不报错；
     *    管理员自建职业的曲线保持为空（§50.5 末行）——曲线为空时职业轨不升级，由管理员自行录入；
     * 3. **走公开的服务接口**（{@code ProfessionService#createCurve}），不直接写库（纪律 2）：
     *    顺带证明这 5 个曲线端点背后的服务在 Web 之外也能用。
     *
     * 落库内容：`required_exp = 100 × 等级`（1..6 → 100/200/…/600），`status = 启用`（§50.5 第 1 行）。
     */
    private void seedProfessionCurves() {
        int created = 0;
        for (ProfessionDtos.SaveProfessionRequest demo : DEMO_PROFESSIONS) {
            String professionId = professionService.professionIdByName(demo.professionName());
            if (professionId == null) {
                // 演示职业不在（老库被人工删过）：曲线无处可挂，跳过——种子不该因此让启动失败
                continue;
            }
            for (int level = 1; level <= DEMO_CURVE_LEVELS; level++) {
                if (professionService.curveLevelExists(professionId, level)) {
                    continue;
                }
                professionService.createCurve(professionId,
                        new ProfessionCurveDtos.SaveProfessionCurveRequest(
                                level, DEMO_CURVE_EXP_STEP * level));
                created++;
            }
        }
        if (created > 0) {
            log.info("演示职业曲线已补 {} 行（{} 个职业 × {} 级）",
                    created, DEMO_PROFESSIONS.size(), DEMO_CURVE_LEVELS);
        }
    }
}
