package com.flyfish.prd.demo;

import com.flyfish.prd.battle.BattleDtos;
import com.flyfish.prd.battle.BattleService;
import com.flyfish.prd.campaign.AttendanceStatuses;
import com.flyfish.prd.campaign.CampaignCharacterDtos;
import com.flyfish.prd.campaign.CampaignCharacterService;
import com.flyfish.prd.campaign.CampaignCharacterStatuses;
import com.flyfish.prd.campaign.CampaignDtos;
import com.flyfish.prd.campaign.CampaignService;
import com.flyfish.prd.character.CharacterDtos;
import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterKinds;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.character.CharacterStatuses;
import com.flyfish.prd.item.ItemDtos;
import com.flyfish.prd.item.ItemService;
import com.flyfish.prd.item.ItemTypes;
import com.flyfish.prd.map.MapEntity;
import com.flyfish.prd.map.MapService;
import com.flyfish.prd.position.CharacterStaminaStore;
import com.flyfish.prd.position.PositionDtos;
import com.flyfish.prd.position.PositionService;
import com.flyfish.prd.position.PositionStatuses;
import com.flyfish.prd.profession.ProfessionCurveDtos;
import com.flyfish.prd.profession.ProfessionDtos;
import com.flyfish.prd.profession.ProfessionService;
import com.flyfish.prd.race.RaceDtos;
import com.flyfish.prd.race.RaceService;
import com.flyfish.prd.scenario.ChapterEntity;
import com.flyfish.prd.scenario.ChapterService;
import com.flyfish.prd.scenario.ScenarioEntity;
import com.flyfish.prd.scenario.ScenarioService;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.shelf.BookshelfEntity;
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

import java.time.LocalDate;
import java.time.LocalDateTime;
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
 * 否则演示库的职业轨永远不升级（曲线为空时 `CharacterProgressService` 保持职业等级不变）；
 * 批次 48 起再补一场**在途战役**「迷雾灯塔·在途团」（契约 §53.6）——
 * 进行中战役 + 成员 + 3 场次 + 出勤 + 双角色卡 + 1 场进行中战斗，
 * 否则演示环境里「在途战役」相关界面没有一行可看；同批起演示物品带**创建者归属**
 * （`T_ITEM.creator_id` = 演示店家，契约 §53.2）；
 * 批次 49 起再给那两张演示卡**补落位**（契约 §54）——战役桌面以地图为主，
 * 「严格回合 + 邻格」都读位置行，没有位置就一动不能动。
 *
 * 三条纪律：
 * 1. **幂等**：`demo_shop` 已存在就不重复建账号——重复启动不会造出第二套演示数据；
 *    **物品 / 种族 / 职业 / 默认分组 / 职业曲线 / 在途战役 / 角色落位按各自的幂等键单独判存在**
 *    （见 {@link #seedItems(String)} / {@link #seedDefinitions()} / {@link #seedDefaultGroup()} /
 *    {@link #seedProfessionCurves()} / {@link #seedDemoCampaign} / {@link #seedDemoPositions}），
 *    因为它们要在"老演示库升级到本批"时补上——那时 `demo_shop` 已经存在，整体跳过就永远补不出来；
 * 2. **只用公开的服务接口造数据**，不直接写库——顺带证明了这些服务在 Web 之外也能用；
 * 3. **绝不覆盖**已存在的账号 / 数据（与字典种子、预设管理员同一条纪律）：
 *    老演示库里的演示账号若还没有分组，只**补空**（{@link #assignDemoUsersToGroup}），不改已有的组；
 *    演示曲线同理：管理员改过的 `required_exp` / 停用过的行**不覆盖、不重插**（契约 §50.5）；
 *    演示物品的 `creator_id` 同理：老库**只补空**（`ItemService#backfillCreatorIfAbsent`），已有归属不覆盖；
 *    演示战役只要同名已存在（含已结束 / 已取消的历史战役）就**整块跳过**。
 *
 * 批次 48 的执行顺序（契约 §53.6 / kickoff §6.1）：
 * 定义类数据 → 默认分组 → **确保演示账号存在** → 物品（此时才有 `user_id` 可写创建者）→
 * 仓库 → fresh 才建剧本 / 章节 / 书架 → 在途战役（前置缺失只 `log.warn` 跳过，**绝不让启动失败**）。
 * 批次 49 在**最后**再加一步「两张演示卡的落位」（契约 §54）——刻意排在战役之后、且不在它的
 * 整块跳过分支里，否则批次 48 建的老演示库永远补不出位置。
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

    /** 演示剧本名（批次 27 起就有，契约 §34.2 第 1 行）。**在途战役的前置之一**。 */
    public static final String DEMO_SCENARIO_NAME = "迷雾灯塔";

    /** 演示书架名（批次 27 起就有）。开团要求剧本**上架在启用书架上**（校验第 2 条）。 */
    public static final String DEMO_SHELF_NAME = "本店招牌本";

    /**
     * 演示在途战役名（批次 48，契约 §53.6）。**名字就是幂等键，不要改名**——
     * 判存在 = `listMine` ∪ `listHistory`（按名），改了会被当成新战役再建一遍。
     */
    public static final String DEMO_CAMPAIGN_NAME = "迷雾灯塔·在途团";

    /** 演示战役用的地图名（挂在第一章；一章一张，已有则复用）。 */
    public static final String DEMO_MAP_NAME = "演示·灯塔外滩";

    /** 演示战役的 NPC 角色卡（`demo_shop` 名下）。 */
    public static final String DEMO_NPC_CARD_NAME = "演示·守塔人";

    /** 演示战役的玩家角色卡（`demo_player` 名下，由玩家自己放进战役）。 */
    public static final String DEMO_PLAYER_CARD_NAME = "演示·调查员";

    /** 两张演示角色卡的种族（必须是 {@link #DEMO_RACES} 里的一条）。 */
    public static final String DEMO_CARD_RACE_NAME = "人类";

    /** NPC 卡职业（必须是 {@link #DEMO_PROFESSIONS} 里的一条）。 */
    public static final String DEMO_NPC_PROFESSION_NAME = "战士";

    /** 玩家卡职业（必须是 {@link #DEMO_PROFESSIONS} 里的一条）。 */
    public static final String DEMO_PLAYER_PROFESSION_NAME = "盗贼";

    /** 演示地图尺寸：6×8 = 48 格，够摆两个人，又不至于把演示库刷大。 */
    private static final int DEMO_MAP_ROW_COUNT = 6;
    private static final int DEMO_MAP_COL_COUNT = 8;

    /**
     * 批次 49（契约 §54）：两张演示卡在演示地图上的落位——**同一行、相邻两列**
     * （曼哈顿距离 = 1，正好满足 §54.7「物品 / 技能只能对邻格使用」）。
     *
     * 行列都在 {@link #DEMO_MAP_ROW_COUNT} × {@link #DEMO_MAP_COL_COUNT} 之内；
     * 选 (2,3) / (2,4) 而不是 (0,0) 是因为演示图 6×8、摆在中偏上更容易在 2.5D 桌面上看全。
     * **两张卡不同格**（同格会撞 `place` 的 40913「这一格已经有角色了」）。
     */
    private static final int DEMO_NPC_ROW_NO = 2;
    private static final int DEMO_NPC_COL_NO = 3;
    private static final int DEMO_PLAYER_ROW_NO = 2;
    private static final int DEMO_PLAYER_COL_NO = 4;

    /** 演示战役的简介 / 人数上限 / 开团日期（相对今天，让演示列表里看得出「在途」）。 */
    private static final String DEMO_CAMPAIGN_SUMMARY =
            "演示用的进行中战役：已跑完一场、正在进行一场、还排了一场。";
    private static final int DEMO_CAMPAIGN_PLAYER_LIMIT = 4;
    private static final int DEMO_CAMPAIGN_STARTED_DAYS_AGO = 14;

    /**
     * 四件演示物品（契约 §26.6：武器 / 防具 / 背包 / 消耗品各一件）。
     *
     * 名字带「演示·」前缀：按名字判存在靠它，人一眼也看得出这是演示数据。
     * 只有武器带一条数值修正（力量 +1，`CHAR_ATTR`），用来验「`effects` 写 `T_ATTR_VALUE`」；
     * 演示背包容量 20，够装下另外三件（2 + 2 + 1 体积）。
     * 消耗品是可堆叠的（`stackable = 1`），用来验「合并单行 + 累加数量」；
     * 批次 32（D53，契约 §39.2）起消耗品带 `heal_amount = 10`，让演示数据里的治疗药水真的能喝。
     * 批次 48（契约 §53.2）起这四件物品的 `creator_id` = 演示店家。
     */
    private static final List<DemoItem> DEMO_ITEMS = List.of(
            // 批次 55（契约 §59）：距离字段不传 → 服务层归一成 attackRange = 1 / useRange = 1
            new DemoItem("演示·铁剑", new ItemDtos.SaveItemRequest(
                    "演示·铁剑", ItemTypes.WEAPON, null, 2, null,
                    "一把很普通的铁剑。", "力量 +1", 0, 0, null, 0, 0, 0, null, null,
                    List.of(new ItemDtos.ItemEffectInput("STRENGTH", 1)))),
            new DemoItem("演示·皮甲", new ItemDtos.SaveItemRequest(
                    "演示·皮甲", ItemTypes.ARMOR, "BODY", 2, null,
                    "鞣制过的皮甲。", null, 0, 0, null, 0, 0, 0, null, null, List.of())),
            new DemoItem("演示·行囊", new ItemDtos.SaveItemRequest(
                    "演示·行囊", ItemTypes.BACKPACK, null, 1, 20,
                    "能装下不少东西的旅行背包。", "背包容量 20", 0, 0, null, 0, 0, 0, null, null, List.of())),
            new DemoItem("演示·治疗药水", new ItemDtos.SaveItemRequest(
                    "演示·治疗药水", ItemTypes.CONSUMABLE, null, 1, null,
                    "喝下去会好受一点。", null, 10, 0, null, 1, 0, 0, null, null, List.of())));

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

    /**
     * 演示角色卡不写数值：六项全 `null` = 「这次没给」，服务层一个数值列都不动
     * （契约 §25.2 第 6 条）。刻意不用 0 占位——0 会被当成「给了属性」去走分配点校验。
     */
    private static final CharacterDtos.CharacterNumbers NO_NUMBERS =
            new CharacterDtos.CharacterNumbers(null, null, null, null, null, null);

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
    /** 批次 48：在途战役（契约 §53.6）。全部只用公开服务接口，不直接写库。 */
    private final CampaignService campaignService;
    private final MapService mapService;
    private final CharacterService characterService;
    private final CampaignCharacterService campaignCharacterService;
    private final BattleService battleService;
    /**
     * 批次 49（契约 §54）：战役桌面以地图为主，「严格回合 + 邻格」都靠位置行判定，
     * 所以演示库的两张卡必须有落位。**只用公开的 `place` / `view`**，不直接写
     * `T_CHARACTER_POSITION`（纪律 2：位置判定只有 `PositionService` 一份实现）。
     */
    private final PositionService positionService;

    /**
     * 体力仓（批次 49 补落位用）。**只**用于补位之后把那一点回满，不参与其它种子流程。
     *
     * 为什么必须注入它：`place` 是探索移动，进格按 §16.4 扣 `move_cost` 点体力。全新库由
     * 「加参战者时回满」补回，但**升级路径**（老演示库、战役与战斗已存在、补位在 `run()` 末尾单独跑）
     * 没有那次回满，两张卡会各少 1 点，而演示桌面正是按体力算可达格——少 1 点会让演示算错。
     * 体力读写只有 {@link CharacterStaminaStore} 一份实现（kickoff §9 修订 3），这里绝不自写 SQL。
     */
    private final CharacterStaminaStore staminaStore;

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
                          WarehouseService warehouseService,
                          CampaignService campaignService,
                          MapService mapService,
                          CharacterService characterService,
                          CampaignCharacterService campaignCharacterService,
                          BattleService battleService,
                          PositionService positionService,
                          CharacterStaminaStore staminaStore) {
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
        this.campaignService = campaignService;
        this.mapService = mapService;
        this.characterService = characterService;
        this.campaignCharacterService = campaignCharacterService;
        this.battleService = battleService;
        this.positionService = positionService;
        this.staminaStore = staminaStore;
    }

    @Override
    public void run(ApplicationArguments args) {
        // 1) 定义类演示数据先补：老演示库里 demo_shop 已经存在时，这些定义不能挂在整体跳过之后
        seedDefinitions();
        seedProfessionCurves();
        String demoGroupId = seedDefaultGroup();

        // 2) 批次 48（契约 §53.6）：**先确保演示账号存在**——物品要写创建者、战役要拉人，
        //    都必须先拿到 demo_shop / demo_player 的 user_id。老库只补空分组，不覆盖。
        boolean freshLibrary = !userRepository.existsByLoginName(SHOP_LOGIN);
        UserEntity shop = ensureDemoAccount(SHOP_LOGIN, "演示店家", Roles.SHOP, demoGroupId);
        UserEntity player = ensureDemoAccount(PLAYER_LOGIN, "演示玩家", Roles.PLAYER, demoGroupId);
        assignDemoUsersToGroup(demoGroupId);

        // 3) 演示物品：新建时带创建者；老演示库（批次 48 之前建的）**只补空** creator_id
        seedItems(shop.getUserId());

        // 4) 演示玩家仓库（批次 24 / D34）：不能挂在整体跳过之后，否则老演示库永远补不出来
        seedWarehouse();

        // 5) 剧本 / 章节 / 书架 / 草稿：只在全新演示库造。
        //    老库可能被人工删改过——不强行补建，交给第 6 步按「前置缺失」判并跳过
        if (freshLibrary) {
            seedScenarioAndShelf(shop.getUserId());
        } else {
            log.info("演示数据已存在（{}），跳过账号与剧本内容的创建；物品 / 仓库 / 战役按各自幂等键补齐",
                    SHOP_LOGIN);
        }

        // 6) 演示在途战役（批次 48，契约 §53.6）：幂等键 = 战役名；前置缺失只跳过、不抛
        seedDemoCampaign(shop, player);

        // 7) 批次 49（契约 §54）：两张演示卡在演示地图上的落位。
        //    **刻意排在战役之后、且不挂在第 6 步的「战役已存在就整块跳过」里面**——
        //    批次 48 建的演示库战役早就有了，挂在里面就永远补不出位置（与物品 creator_id 同一条坑）。
        //    全新演示库里第 6 步内部已经放过一次（那时排在战斗之前，好让「加参战者回满」接上），
        //    这里再调一次是**幂等空转**：已有 `ON_MAP` 行的卡直接跳过。
        seedDemoPositions(shop, player);

        log.info("演示数据就绪：店家 {} / 玩家 {}，密码都是 {}",
                SHOP_LOGIN, PLAYER_LOGIN, DEMO_PASSWORD);
    }

    // ==================== 账号 / 分组 ====================

    /**
     * 确保演示账号存在（批次 48 起这是**物品与战役的前置**）：
     * 已有就原样返回（**绝不覆盖**），没有才按默认密码与演示分组创建。
     *
     * 与旧实现的差别：旧代码是「`demo_shop` 在就整体跳过」，于是 `demo_player` 被人工删掉时
     * 再也补不回来；现在两个账号各自判存在，缺失的单独补。
     */
    private UserEntity ensureDemoAccount(String loginName, String nickname, String userType,
                                         String demoGroupId) {
        return userRepository.findByLoginName(loginName)
                .orElseGet(() -> userService.createUser(
                        loginName, DEMO_PASSWORD, nickname, userType, demoGroupId));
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

    // ==================== 物品 ====================

    /**
     * 补四件演示物品（**按物品名不存在才插**，保持幂等）。
     *
     * 为什么不跟账号一起"整体跳过"：物品是批次 18 才有的演示数据，而一个已经跑过批次的
     * 演示库里 `demo_shop` 早就在了——整体跳过会让它永远看不到物品，界面与冒烟脚本也就没得选。
     *
     * 批次 48（契约 §53.2）：新建时把 `creatorId` 传成演示店家（调用者语义）；
     * 老演示库里的物品 `creator_id` 为空 → 走 {@code ItemService#backfillCreatorIfAbsent} **只补空**；
     * 已有创建者（含管理员后来改过归属的）**不覆盖**。
     */
    private void seedItems(String shopUserId) {
        int created = 0;
        for (DemoItem demo : DEMO_ITEMS) {
            if (itemService.existsByName(demo.itemName())) {
                // 老演示库升级：只把空的 creator_id 补成演示店家；已有值 / 找不到都不改
                itemService.backfillCreatorIfAbsent(demo.itemName(), shopUserId);
                continue;
            }
            itemService.create(shopUserId, demo.request());
            created++;
        }
        if (created > 0) {
            log.info("演示物品已补 {} 件（共 {} 件），创建者 = 演示店家", created, DEMO_ITEMS.size());
        }
    }

    /** 一件演示物品：名字（幂等键）+ 建它的请求体。 */
    private record DemoItem(String itemName, ItemDtos.SaveItemRequest request) {
    }

    // ==================== 仓库 ====================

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

    // ==================== 剧本 / 章节 / 书架 ====================

    /**
     * 全新演示库才造的内容：一个带三章的已发布剧本 + 一个书架并上架 + 一个草稿剧本。
     *
     * 发布剧本的前置是**该剧本下所有章节都已发布**，所以先逐章发布再发布剧本；
     * 否则种子器自己会撞 40930。
     */
    private void seedScenarioAndShelf(String shopId) {
        log.info("正在创建演示数据……");

        ScenarioEntity scenario = scenarioService.create(DEMO_SCENARIO_NAME,
                "三个人、一座灯塔、一个不该亮的夜晚。", shopId);
        List<String> chapterIds = List.of(
                chapterService.create(scenario.getScenarioId(), shopId, 1, "第一章·抵岸",
                        "渡船在雾里靠岸，码头没有人。").getChapterId(),
                chapterService.create(scenario.getScenarioId(), shopId, 2, "第二章·灯芯",
                        "守塔人失踪了，灯却每晚准时亮起。").getChapterId(),
                chapterService.create(scenario.getScenarioId(), shopId, 3, "第三章·退潮",
                        "潮水退去，礁石间露出不该有的东西。").getChapterId());
        for (String chapterId : chapterIds) {
            chapterService.publish(chapterId, shopId);
        }
        scenarioService.publish(scenario.getScenarioId(), shopId);

        // 一个书架，把它上架
        var shelf = bookshelfService.create(shopId, DEMO_SHELF_NAME);
        bookshelfService.shelve(shelf.getBookshelfId(), shopId, scenario.getScenarioId());

        // 一个草稿剧本——给体验页用来看"未发布不能上架"
        scenarioService.create("半成品剧本（草稿）", "故意留成草稿，用来试「未发布不能上架」。", shopId);
    }

    // ==================== 在途战役（批次 48 / 契约 §53.6） ====================

    /**
     * 演示在途战役「迷雾灯塔·在途团」：进行中战役 + 成员 + 3 场次（1 已结束 / 1 已开始 / 1 计划中）
     * + 1 条出勤 + 两张战役角色卡（NPC + 玩家）+ 1 场进行中战斗（2 名参战者并结算先手）。
     *
     * **幂等键 = 战役名**：`listMine` ∪ `listHistory` 里按名命中 → **整块跳过**。
     * 之所以要并上 `listHistory`：`listMine` 只返回未结束的战役（筹备中 / 进行中），
     * 演示时若有人把这一团结束 / 取消了，只查 `listMine` 会按名找不到、下次启动又造一个。
     *
     * **前置全部先查再动手**，缺任何一项只 `log.warn` 跳过：剧本 / 第一章 / 书架 / 演示玩家 /
     * 演示种族与职业 / 两账号同组。整块再包一层 `RuntimeException` 兜底——
     * 演示数据再怎么样也**不能让应用起不来**（契约 §53.6 末行）。
     *
     * **只用公开服务接口**（`CampaignService` / `MapService` / `CharacterService` /
     * `CampaignCharacterService` / `BattleService`），不直接写库。
     */
    private void seedDemoCampaign(UserEntity shop, UserEntity player) {
        String shopId = shop.getUserId();
        if (demoCampaignExists(shopId)) {
            return;   // 幂等：同名战役（含已结束 / 已取消）已存在，整块跳过
        }
        if (player == null) {
            log.warn("演示在途战役跳过：找不到演示玩家账号 {}", PLAYER_LOGIN);
            return;
        }
        ScenarioEntity scenario = scenarioByName(shopId);
        if (scenario == null) {
            log.warn("演示在途战役跳过：演示剧本「{}」不存在", DEMO_SCENARIO_NAME);
            return;
        }
        if (!bookshelfExists(shopId)) {
            log.warn("演示在途战役跳过：演示书架「{}」不存在", DEMO_SHELF_NAME);
            return;
        }
        ChapterEntity firstChapter = firstChapterOf(scenario.getScenarioId(), shopId);
        if (firstChapter == null) {
            log.warn("演示在途战役跳过：剧本「{}」下没有第一章", DEMO_SCENARIO_NAME);
            return;
        }
        String raceId = demoRaceId();
        String npcProfessionId = professionService.professionIdByName(DEMO_NPC_PROFESSION_NAME);
        String playerProfessionId = professionService.professionIdByName(DEMO_PLAYER_PROFESSION_NAME);
        if (raceId == null || npcProfessionId == null || playerProfessionId == null) {
            log.warn("演示在途战役跳过：演示种族「{}」或演示职业缺席（{} / {}）",
                    DEMO_CARD_RACE_NAME, DEMO_NPC_PROFESSION_NAME, DEMO_PLAYER_PROFESSION_NAME);
            return;
        }
        if (!sameShopGroup(shop, player)) {
            // 拉人要求同组（应用层校验第 43 条）；先判在这里，避免"战役建了、人拉不进来"的半截数据
            log.warn("演示在途战役跳过：演示店家与演示玩家不在同一个店家组");
            return;
        }

        try {
            String campaignId = campaignService.create(shopId,
                            new CampaignDtos.CreateCampaignRequest(DEMO_CAMPAIGN_NAME,
                                    scenario.getScenarioId(), DEMO_CAMPAIGN_SUMMARY,
                                    DEMO_CAMPAIGN_PLAYER_LIMIT,
                                    LocalDate.now().minusDays(DEMO_CAMPAIGN_STARTED_DAYS_AGO), null))
                    .campaignId();
            campaignService.addMember(campaignId, shopId, player.getUserId());

            MapEntity map = ensureDemoMap(shopId, firstChapter.getChapterId());
            CharacterEntity npc = ensureDemoCharacter(shopId, CharacterKinds.NPC, DEMO_NPC_CARD_NAME,
                    raceId, npcProfessionId, "守塔人，话不多，认得每一种雾。");
            CharacterEntity playerCard = ensureDemoCharacter(player.getUserId(), CharacterKinds.PLAYER,
                    DEMO_PLAYER_CARD_NAME, raceId, playerProfessionId, "被委托来查灯塔的年轻调查员。");

            // NPC 由店家放进战役；玩家卡必须由**玩家自己**放入（店家放不了玩家的卡，§18.3 R3）
            String npcRowId = addCampaignCharacter(campaignId, shopId, npc.getCharacterId());
            String playerRowId = addCampaignCharacter(campaignId, player.getUserId(),
                    playerCard.getCharacterId());

            seedDemoSessions(campaignId, shopId, firstChapter.getChapterId(), player.getUserId());
            // 落位刻意排在战斗**之前**：探路进格会扣 1 点体力（`place` 的批次 8 第 ③ 关），
            // 排在后面的话「加参战者时回满」已经跑过，演示开局就是残体力；排在这里由它补回来。
            seedDemoPositions(shop, player);
            seedDemoBattle(campaignId, shopId, map.getMapId(), npcRowId, playerRowId);

            log.info("演示在途战役已创建：{}", DEMO_CAMPAIGN_NAME);
        } catch (RuntimeException ex) {
            // 兜底：演示数据的问题只记账，不抛出（下次启动按战役名判断是否还缺）
            log.warn("演示在途战役种子跳过：{}", ex.getMessage());
        }
    }

    /**
     * 按名判战役是否已存在：**未结束的（`listMine`）与历史的（`listHistory`）都算**。
     *
     * 只看 `listMine` 会在"演示时把这一团结束 / 取消了"之后按名找不到 → 重启又造一个；
     * 两个视图都有 `campaignName`，不需要额外查询方法（Lead 2026-10-28 口径）。
     */
    private boolean demoCampaignExists(String shopId) {
        for (CampaignDtos.CampaignView campaign : campaignService.listMine(shopId)) {
            if (DEMO_CAMPAIGN_NAME.equals(campaign.campaignName())) {
                return true;
            }
        }
        for (CampaignDtos.CampaignHistoryView campaign : campaignService.listHistory(shopId)) {
            if (DEMO_CAMPAIGN_NAME.equals(campaign.campaignName())) {
                return true;
            }
        }
        return false;
    }

    /** 演示剧本（按名；必须是 `demo_shop` 名下的）。找不到返回 null，由调用方 warn 跳过。 */
    private ScenarioEntity scenarioByName(String shopId) {
        for (ScenarioEntity scenario : scenarioService.listMine(shopId)) {
            if (DEMO_SCENARIO_NAME.equals(scenario.getScenarioName())) {
                return scenario;
            }
        }
        return null;
    }

    /** 演示书架是否存在（按名）。开团的前置是「剧本上架在启用书架上」，这里只判书架在不在。 */
    private boolean bookshelfExists(String shopId) {
        for (BookshelfEntity bookshelf : bookshelfService.listMine(shopId)) {
            if (DEMO_SHELF_NAME.equals(bookshelf.getBookshelfName())) {
                return true;
            }
        }
        return false;
    }

    /** 剧本下的第一章（演示地图与第一场场的进度章节都挂在它上面）。 */
    private ChapterEntity firstChapterOf(String scenarioId, String shopId) {
        for (ChapterEntity chapter : chapterService.listVisibleByScenario(scenarioId, shopId)) {
            if (chapter.getChapterNo() != null && chapter.getChapterNo() == 1) {
                return chapter;
            }
        }
        return null;
    }

    /**
     * 演示地图「演示·灯塔外滩」：按名复用；一章一张——如果这一章已经有别的图（名字被人工改过）
     * 就复用那张；都没有才建。只用公开的 `MapService`，不直接写库。
     */
    private MapEntity ensureDemoMap(String shopId, String chapterId) {
        MapEntity byName = demoMapOf(shopId);
        if (byName != null) {
            return byName;
        }
        MapEntity mapOfChapter = null;
        for (MapEntity map : mapService.listMine(shopId)) {
            if (mapOfChapter == null && chapterId.equals(map.getChapterId())) {
                mapOfChapter = map;
            }
        }
        if (mapOfChapter != null) {
            return mapOfChapter;
        }
        return mapService.create(shopId, chapterId, DEMO_MAP_NAME,
                DEMO_MAP_ROW_COUNT, DEMO_MAP_COL_COUNT, null, "演示用的灯塔外滩地图。");
    }

    /**
     * **只读**地按名找演示地图（找不到返回 `null`，不建）。
     *
     * 与 {@link #ensureDemoMap} 共用同一份「按名」判法：放位那一步（{@link #seedDemoPositions}）
     * 不该顺手建图——建图是开团的一部分，放位只是给已有图补棋子。
     */
    private MapEntity demoMapOf(String shopId) {
        for (MapEntity map : mapService.listMine(shopId)) {
            if (DEMO_MAP_NAME.equals(map.getMapName())) {
                return map;
            }
        }
        return null;
    }

    /**
     * 取或建一张演示角色卡（按名字幂等），并确保它是**启用**状态
     * （`DRAFT` 的卡放不进战役，§18.3 R4）。
     *
     * 数值一律不写（{@link #NO_NUMBERS}）：演示卡不需要参与属性分配点校验。
     */
    private CharacterEntity ensureDemoCharacter(String ownerId, String kind, String characterName,
                                                String raceId, String professionId, String background) {
        CharacterEntity existing = demoCardOf(ownerId, kind, characterName);
        if (existing != null) {
            ensureCharacterActive(existing, ownerId);
            return existing;
        }
        CharacterEntity created = CharacterKinds.NPC.equals(kind)
                ? characterService.create(ownerId, characterName, null, raceId, professionId,
                        null, background, NO_NUMBERS)
                : characterService.createPlayer(ownerId, characterName, null, raceId, professionId,
                        null, background, NO_NUMBERS);
        ensureCharacterActive(created, ownerId);
        return created;
    }

    /**
     * **只读**地按名找一张演示角色卡（找不到返回 `null`）。
     *
     * 与 {@link #ensureDemoCharacter} 共用同一份「卡主 + 类别 + 名字」判法，但**不建卡、不改状态**：
     * 批次 49 的补位步骤只给已存在的演示卡放棋子，不能顺手把用户删掉的卡又造回来、
     * 也不能因为它顺手改状态（补位是「补位置」，不是「补卡」）。
     */
    private CharacterEntity demoCardOf(String ownerId, String kind, String characterName) {
        for (CharacterEntity character : characterService.listMine(ownerId, kind)) {
            if (characterName.equals(character.getCharacterName())) {
                return character;
            }
        }
        return null;
    }

    /** 卡不是启用状态就启用它（重复启用是幂等的，§5.1）。 */
    private void ensureCharacterActive(CharacterEntity character, String ownerId) {
        if (!CharacterStatuses.CHARACTER_ACTIVE.equals(character.getStatus())) {
            characterService.setStatusOfKind(character.getCharacterKind(),
                    character.getCharacterId(), ownerId, CharacterStatuses.CHARACTER_ACTIVE);
        }
    }

    /**
     * 把角色卡放进战役，并确保它 `ACTIVE`。
     *
     * NPC 卡加进去就是 `ACTIVE`；玩家卡若在别的未结束战役里已在用（校验 14 / 19）只会被降级成
     * `INACTIVE`（服务层不报错），所以这里再调一次 `activate` 拉回在用。仍拉不回来时只 warn 返回
     * `null`——后面的战斗会因此跳过，但不会让启动失败。
     */
    private String addCampaignCharacter(String campaignId, String ownerId, String characterId) {
        CampaignCharacterDtos.CampaignCharacterView row = campaignCharacterService.add(campaignId, ownerId,
                new CampaignCharacterDtos.CreateCampaignCharacterRequest(characterId));
        if (!CampaignCharacterStatuses.ACTIVE.equals(row.status())) {
            try {
                row = campaignCharacterService.activate(campaignId, row.campaignCharacterId(), ownerId);
            } catch (RuntimeException ex) {
                log.warn("演示战役角色卡「{}」没能拉回在用：{}", row.characterName(), ex.getMessage());
                return null;
            }
        }
        return row.campaignCharacterId();
    }

    /**
     * 三场场次（契约 §53.6）：
     * ① 第 1 场：开始 + 结束（进度章节 = 第一章，出勤 `demo_player = PRESENT`）；
     * ② 第 2 场：开始（→ 战役自动转 `ONGOING`；场次状态仍是 `PLANNED`，界面靠"开始了没结束"显示进行中）；
     * ③ 第 3 场：计划中。
     */
    private void seedDemoSessions(String campaignId, String shopId, String firstChapterId,
                                  String playerId) {
        LocalDateTime firstPlannedStart = LocalDateTime.now().minusDays(7);

        String firstSessionId = campaignService.createSession(campaignId, shopId,
                new CampaignDtos.CreateSessionRequest(
                        firstPlannedStart, firstPlannedStart.plusHours(3))).sessionId();
        campaignService.startSession(firstSessionId, shopId);
        campaignService.finishSession(firstSessionId, shopId,
                new CampaignDtos.FinishSessionRequest(firstChapterId,
                        "渡船靠岸，众人第一次听见灯塔的钟声。"));
        campaignService.recordAttendance(firstSessionId, shopId,
                List.of(new CampaignDtos.AttendanceEntry(playerId, AttendanceStatuses.PRESENT)));

        LocalDateTime secondPlannedStart = firstPlannedStart.plusDays(7);
        String secondSessionId = campaignService.createSession(campaignId, shopId,
                new CampaignDtos.CreateSessionRequest(
                        secondPlannedStart, secondPlannedStart.plusHours(3))).sessionId();
        campaignService.startSession(secondSessionId, shopId);

        LocalDateTime thirdPlannedStart = firstPlannedStart.plusDays(14);
        campaignService.createSession(campaignId, shopId,
                new CampaignDtos.CreateSessionRequest(
                        thirdPlannedStart, thirdPlannedStart.plusHours(3)));
    }

    /**
     * 1 场进行中战斗（契约 §53.6）：地图 = 演示地图；双方两张**战役角色卡**都参战，并结算一次先手。
     *
     * 两张卡里只要有一张没能在用，就只 warn 跳过（场次与战役已经造好，不为了战斗整块回滚）。
     */
    private void seedDemoBattle(String campaignId, String shopId, String mapId,
                                String npcRowId, String playerRowId) {
        if (npcRowId == null || playerRowId == null) {
            log.warn("演示战斗跳过：两张战役角色卡没有都在用");
            return;
        }
        String battleId = battleService.create(campaignId, shopId,
                new BattleDtos.CreateBattleRequest(mapId, null)).battleId();
        battleService.addParticipant(battleId, shopId,
                new BattleDtos.AddParticipantRequest(npcRowId));
        battleService.addParticipant(battleId, shopId,
                new BattleDtos.AddParticipantRequest(playerRowId));
        battleService.resolveInitiative(battleId, shopId);
    }

    /**
     * 批次 49（契约 §54）：把两张演示卡放到演示地图的**相邻两格**上。
     *
     * 战役桌面以地图为主，而「严格回合」与「邻格判定」都读位置行（§54.3 / §54.7：
     * 任一方无位置记录 → `40949`）。没有这一步，演示库一打开就是「棋子不在图上、动不了」。
     *
     * 三条口径：
     *
     * 1. **幂等按「该卡在该图已有 `ON_MAP` 行」判**——有就整张卡跳过，**不是**每次都重放同一坐标。
     *    理由：用户可能已经在演示里把角色挪去别处，重放会把他的操作搬回原格。
     *    用 `positionService.view` 读（没有行 → `40410`，正好是「还没放位」的判据），
     *    不打第二条「读位置」的路子（读位置只有这一个入口）。
     * 2. **两张卡不同格**：(2,3) / (2,4)——`place` 对目标格已被别的角色占着报 `40913`，
     *    同格会直接把第二张卡挡下来。
     * 3. **任何运行时异常只 `log.warn`**：演示图可能已被人工改动（别的角色占位 / 格子改成不可通行 /
     *    角色卡被删 / 战役在待审窗口里 `40942`），这些都不该让应用启动失败——与
     *    {@link #seedDemoCampaign} 的兜底同一条纪律。兜底是**整段**的（见 {@link #seedDemoPositions}）：
     *    读地图 / 读卡 / 读位置哪一步抛都不往外冒。
     *
     * ✅ **体力的那 1 点已处理**：`place` 是探索移动，进格按 §16.4 扣 `move_cost` 点体力，
     * 而升级路径（老演示库、战役与战斗已存在、本步骤在 `run()` 末尾单独补跑）没有
     * 「加参战者时回满」那一步。所以补位成功后对这两张卡各 `staminaStore.refill` 一次
     * ——**只对真的放上去的卡回满**（{@link #placeDemoCard} 返回 `true`），
     * 已有位置 / 放位失败都不回满：没有位移就没有消耗，回满反而会洗掉用户手动扣掉的体力。
     * 全新库这条路径仍排在 {@link #seedDemoBattle} 之前，回满与「加参战者时回满」重合、无副作用。
     *
     * **不建图、不建卡**：图与卡由 {@link #ensureDemoMap} / {@link #ensureDemoCharacter} 负责，
     * 这一步只补「位置」这一件事（缺图 / 缺卡 → warn 跳过，不顺手补别的）。
     */
    private void seedDemoPositions(UserEntity shop, UserEntity player) {
        try {
            doSeedDemoPositions(shop, player);
        } catch (RuntimeException ex) {
            // 整段兜底（不只是 place）：`listMine` / 读位置也可能因为数据被外力改坏而抛，
            // 而这一步在 `run()` 末尾是**裸调用**——不吞掉就会让应用启动失败。
            log.warn("演示落位跳过：{}", ex.getMessage());
        }
    }

    /** {@link #seedDemoPositions} 的实现体；异常由外层统一吞成 warn。 */
    private void doSeedDemoPositions(UserEntity shop, UserEntity player) {
        if (player == null) {
            log.warn("演示落位跳过：找不到演示玩家账号 {}", PLAYER_LOGIN);
            return;
        }
        String shopId = shop.getUserId();
        MapEntity map = demoMapOf(shopId);
        if (map == null) {
            log.warn("演示落位跳过：演示地图「{}」不存在", DEMO_MAP_NAME);
            return;
        }
        CharacterEntity npc = demoCardOf(shopId, CharacterKinds.NPC, DEMO_NPC_CARD_NAME);
        if (npc == null) {
            log.warn("演示落位跳过：演示 NPC 卡「{}」不存在", DEMO_NPC_CARD_NAME);
            return;
        }
        CharacterEntity playerCard = demoCardOf(player.getUserId(), CharacterKinds.PLAYER,
                DEMO_PLAYER_CARD_NAME);
        if (playerCard == null) {
            log.warn("演示落位跳过：演示玩家卡「{}」不存在（卡主 {}）", DEMO_PLAYER_CARD_NAME,
                    PLAYER_LOGIN);
            return;
        }
        // 坐标越界先在这里判：图被人工改小（6×8 → 3×3）时不该靠 place 的 40003 当"跳过"
        if (!inDemoBounds(map, DEMO_NPC_ROW_NO, DEMO_NPC_COL_NO)
                || !inDemoBounds(map, DEMO_PLAYER_ROW_NO, DEMO_PLAYER_COL_NO)) {
            log.warn("演示落位跳过：演示地图「{}」只有 {}×{}，放不下 ({},{}) / ({},{})",
                    DEMO_MAP_NAME, map.getRowCount(), map.getColCount(),
                    DEMO_NPC_ROW_NO, DEMO_NPC_COL_NO, DEMO_PLAYER_ROW_NO, DEMO_PLAYER_COL_NO);
            return;
        }

        if (placeDemoCard(npc.getCharacterId(), shopId, map.getMapId(),
                DEMO_NPC_ROW_NO, DEMO_NPC_COL_NO, DEMO_NPC_CARD_NAME)) {
            staminaStore.refill(npc.getCharacterId());
        }
        if (placeDemoCard(playerCard.getCharacterId(), player.getUserId(), map.getMapId(),
                DEMO_PLAYER_ROW_NO, DEMO_PLAYER_COL_NO, DEMO_PLAYER_CARD_NAME)) {
            staminaStore.refill(playerCard.getCharacterId());
        }
    }

    /**
     * 给一张演示卡补落位——**已有 `ON_MAP` 行就跳过**（见 {@link #seedDemoPositions} 第 1 条）。
     *
     * 卡主必须是调用者（`place` 的写入口判 `40302`）：所以 NPC 用店家的 id、玩家卡用玩家的 id，
     * 与 {@link #seedDemoCampaign} 里「谁把卡放进战役」同一条口径。
     *
     * @return **`true` = 这一步真的放上去了**（调用方据此回满体力）；已有位置 / 放位失败都是 `false`——
     *         没有位移就没有体力消耗，回满反而会把用户手动扣掉的体力洗掉。
     */
    private boolean placeDemoCard(String characterId, String ownerId, String mapId,
                                  int rowNo, int colNo, String cardName) {
        if (hasOnMapPosition(characterId, ownerId, mapId)) {
            return false;   // 已在图上：用户可能手动挪过，不再搬回原格
        }
        try {
            positionService.place(characterId, ownerId, mapId, rowNo, colNo);
            log.info("演示卡「{}」已放到 ({},{})", cardName, rowNo, colNo);
            return true;
        } catch (RuntimeException ex) {
            // 目标格已被别的角色占（40913）/ 格子不可通行（40009）/ 待审窗口（40942）/ 卡被删…
            // 一律只记账：演示数据不该阻塞启动
            log.warn("演示卡「{}」落位跳过：{}", cardName, ex.getMessage());
            return false;
        }
    }

    /**
     * 这张卡在这张图上是不是**已经有 `ON_MAP` 位置行**。
     *
     * 走 `PositionService.view`：没有行时它抛 `40410`（`POSITION_NOT_FOUND`）——那就是"还没放位"；
     * 有行但 `OFF_MAP`（曾经在图上、后来离场）算**没有落位**，应当补回去。
     * 其它异常（卡被删 `40406`、图不归 / 不在参战剧本下 `40407`）也当"没有"处理，
     * 交给随后的 `place` 去撞同一个错、由它 warn——这里只回答"要不要放"。
     */
    private boolean hasOnMapPosition(String characterId, String ownerId, String mapId) {
        try {
            PositionDtos.PositionView view = positionService.view(characterId, ownerId, mapId);
            return PositionStatuses.ON_MAP.equals(view.status());
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /** 坐标是否落在这张图的 `rowCount × colCount` 之内（含 0 起点口径，与 `place` 的 40003 一致）。 */
    private static boolean inDemoBounds(MapEntity map, int rowNo, int colNo) {
        Integer rowCount = map.getRowCount();
        Integer colCount = map.getColCount();
        if (rowCount == null || colCount == null) {
            return false;
        }
        return rowNo >= 0 && rowNo < rowCount && colNo >= 0 && colNo < colCount;
    }

    /**
     * 演示种族 id（按名）：先查启用项，再查停用项——管理员把演示种族停用后，
     * 已经存在的演示卡仍然引用得到它。找不到返回 null，由调用方跳过战役。
     *
     * `RaceService` 没有 `idByName`，所以走公开的 `list(status, admin)`，不新增服务方法。
     */
    private String demoRaceId() {
        String id = raceIdIn(raceService.list(null, true), DEMO_CARD_RACE_NAME);
        if (id != null) {
            return id;
        }
        return raceIdIn(raceService.list("DISABLED", true), DEMO_CARD_RACE_NAME);
    }

    private static String raceIdIn(List<RaceDtos.RaceView> races, String raceName) {
        for (RaceDtos.RaceView race : races) {
            if (raceName.equals(race.raceName())) {
                return race.raceId();
            }
        }
        return null;
    }

    /**
     * 同组判定（与 `CampaignService` 的校验第 43 条同一口径）：
     * 两侧都为 NULL 视为同组；只有一侧 NULL 是不同组。
     */
    private static boolean sameShopGroup(UserEntity shop, UserEntity player) {
        String shopGroup = shop.getGroupId();
        String playerGroup = player.getGroupId();
        if (shopGroup == null || playerGroup == null) {
            return shopGroup == null && playerGroup == null;
        }
        return shopGroup.equals(playerGroup);
    }

    // ==================== 种族 / 职业 / 曲线 ====================

    /**
     * 补三条演示种族与三条演示职业（契约 §27.5，批次 20）。
     *
     * **按名字不存在才插**，两份数据各自独立判存在——重复启动、重复调用都不会插第二遍。
     * 与 {@link #seedItems(String)} 同一条理由：这些是后加的演示数据，不能挂在 `demo_shop` 的整体跳过后面。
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
