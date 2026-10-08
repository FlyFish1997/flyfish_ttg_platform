package com.flyfish.prd.demo;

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

/**
 * 演示数据。**只在 `app.demo.enabled=true` 时生效**（默认关闭，生产不会有它）。
 *
 * 目的是让"把项目跑起来看一眼"这件事**不用先手工点二十次接口**：
 * 造好一个店家、一个玩家、一本带三章的已发布剧本、一个书架，并把它上架。
 *
 * 三条纪律：
 * 1. **幂等**：`demo_shop` 已存在就整体跳过——重复启动不会造出第二套演示数据；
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

    private final UserRepository userRepository;
    private final UserService userService;
    private final ScenarioService scenarioService;
    private final ChapterService chapterService;
    private final BookshelfService bookshelfService;
    private final ScenarioShareService shareService;

    public DemoDataSeeder(UserRepository userRepository,
                          UserService userService,
                          ScenarioService scenarioService,
                          ChapterService chapterService,
                          BookshelfService bookshelfService,
                          ScenarioShareService shareService) {
        this.userRepository = userRepository;
        this.userService = userService;
        this.scenarioService = scenarioService;
        this.chapterService = chapterService;
        this.bookshelfService = bookshelfService;
        this.shareService = shareService;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (userRepository.existsByLoginName(SHOP_LOGIN)) {
            log.info("演示数据已存在（{}），跳过", SHOP_LOGIN);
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
}
