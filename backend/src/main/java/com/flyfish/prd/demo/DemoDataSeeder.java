package com.flyfish.prd.demo;

import com.flyfish.prd.item.ItemDtos;
import com.flyfish.prd.item.ItemService;
import com.flyfish.prd.item.ItemTypes;
import com.flyfish.prd.scenario.ChapterService;
import com.flyfish.prd.scenario.ScenarioEntity;
import com.flyfish.prd.scenario.ScenarioService;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.shelf.BookshelfService;
import com.flyfish.prd.shelf.ScenarioShareService;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.user.UserService;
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
 * 否则物品界面与冒烟脚本没有可选项（契约 §26.6）。
 *
 * 三条纪律：
 * 1. **幂等**：`demo_shop` 已存在就跳过账号与内容的创建——重复启动不会造出第二套演示数据；
 *    **物品按物品名单独判存在**（见 {@link #seedItems()}），因为它要在"老演示库升级到本批"
 *    时补上——那时 `demo_shop` 已经存在，整体跳过就永远补不出来；
 * 2. **只用公开的服务接口造数据**，不直接写库——顺带证明了这些服务在 Web 之外也能用；
 * 3. **绝不覆盖**已存在的账号（与字典种子、预设管理员同一条纪律）。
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
     * 四件演示物品（契约 §26.6：武器 / 防具 / 背包 / 消耗品各一件）。
     *
     * 名字带「演示·」前缀：按名字判存在靠它，人一眼也看得出这是演示数据。
     * 只有武器带一条数值修正（力量 +1，`CHAR_ATTR`），用来验「`effects` 写 `T_ATTR_VALUE`」；
     * 演示背包容量 20，够装下另外三件（2 + 2 + 1 体积）。
     * 消耗品是可堆叠的（`stackable = 1`），用来验「合并单行 + 累加数量」。
     */
    private static final List<DemoItem> DEMO_ITEMS = List.of(
            new DemoItem("演示·铁剑", new ItemDtos.SaveItemRequest(
                    "演示·铁剑", ItemTypes.WEAPON, null, 2, null,
                    "一把很普通的铁剑。", "力量 +1", 0,
                    List.of(new ItemDtos.ItemEffectInput("STRENGTH", 1)))),
            new DemoItem("演示·皮甲", new ItemDtos.SaveItemRequest(
                    "演示·皮甲", ItemTypes.ARMOR, "BODY", 2, null,
                    "鞣制过的皮甲。", null, 0, List.of())),
            new DemoItem("演示·行囊", new ItemDtos.SaveItemRequest(
                    "演示·行囊", ItemTypes.BACKPACK, null, 1, 20,
                    "能装下不少东西的旅行背包。", "背包容量 20", 0, List.of())),
            new DemoItem("演示·治疗药水", new ItemDtos.SaveItemRequest(
                    "演示·治疗药水", "CONSUMABLE", null, 1, null,
                    "喝下去会好受一点。", null, 1, List.of())));

    private final UserRepository userRepository;
    private final UserService userService;
    private final ScenarioService scenarioService;
    private final ChapterService chapterService;
    private final BookshelfService bookshelfService;
    private final ScenarioShareService shareService;
    private final ItemService itemService;

    public DemoDataSeeder(UserRepository userRepository,
                          UserService userService,
                          ScenarioService scenarioService,
                          ChapterService chapterService,
                          BookshelfService bookshelfService,
                          ScenarioShareService shareService,
                          ItemService itemService) {
        this.userRepository = userRepository;
        this.userService = userService;
        this.scenarioService = scenarioService;
        this.chapterService = chapterService;
        this.bookshelfService = bookshelfService;
        this.shareService = shareService;
        this.itemService = itemService;
    }

    @Override
    public void run(ApplicationArguments args) {
        // 物品先补：老演示库里 demo_shop 已经存在时，下面的整体跳过会让物品永远补不出来
        seedItems();

        if (userRepository.existsByLoginName(SHOP_LOGIN)) {
            log.info("演示数据已存在（{}），跳过账号与内容", SHOP_LOGIN);
            return;
        }
        log.info("正在创建演示数据……");

        UserEntity shop = userService.createUser(SHOP_LOGIN, DEMO_PASSWORD, "演示店家", Roles.SHOP);
        UserEntity player = userService.createUser(PLAYER_LOGIN, DEMO_PASSWORD, "演示玩家", Roles.PLAYER);

        // 一本带三章的剧本
        ScenarioEntity scenario = scenarioService.create("迷雾灯塔", "三个人、一座灯塔、一个不该亮的夜晚。", shop.getUserId());
        chapterService.create(scenario.getScenarioId(), shop.getUserId(), 1, "第一章·抵岸", "渡船在雾里靠岸，码头没有人。");
        chapterService.create(scenario.getScenarioId(), shop.getUserId(), 2, "第二章·灯芯", "守塔人失踪了，灯却每晚准时亮起。");
        chapterService.create(scenario.getScenarioId(), shop.getUserId(), 3, "第三章·退潮", "潮水退去，礁石间露出不该有的东西。");
        scenarioService.publish(scenario.getScenarioId(), shop.getUserId());

        // 一个书架，把它上架
        var shelf = bookshelfService.create(shop.getUserId(), "本店招牌本");
        bookshelfService.shelve(shelf.getBookshelfId(), shop.getUserId(), scenario.getScenarioId());

        // 一个草稿剧本——给体验页用来看"未发布不能上架"
        scenarioService.create("半成品剧本（草稿）", "故意留成草稿，用来试「未发布不能上架」。", shop.getUserId());

        log.info("演示数据就绪：店家 {} / 玩家 {}，密码都是 {}",
                SHOP_LOGIN, PLAYER_LOGIN, DEMO_PASSWORD);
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
}