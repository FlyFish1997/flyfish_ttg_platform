package com.flyfish.prd.demo;

import com.flyfish.prd.battle.BattleDtos;
import com.flyfish.prd.battle.BattleService;
import com.flyfish.prd.campaign.AttendanceStatuses;
import com.flyfish.prd.campaign.CampaignCharacterDtos;
import com.flyfish.prd.campaign.CampaignCharacterService;
import com.flyfish.prd.campaign.CampaignCharacterStatuses;
import com.flyfish.prd.campaign.CampaignDtos;
import com.flyfish.prd.campaign.CampaignService;
import com.flyfish.prd.campaign.CampaignStatuses;
import com.flyfish.prd.campaign.MemberStatuses;
import com.flyfish.prd.character.CharacterCampaignLockService;
import com.flyfish.prd.character.CharacterDtos;
import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterKinds;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.character.CharacterStatuses;
import com.flyfish.prd.characterability.CharacterAbilityDtos;
import com.flyfish.prd.characterability.CharacterAbilityService;
import com.flyfish.prd.characterability.SkillHoldStatuses;
import com.flyfish.prd.characterability.TalentHoldStatuses;
import com.flyfish.prd.item.CharacterItemService;
import com.flyfish.prd.item.EquipSlots;
import com.flyfish.prd.item.HandHoldModes;
import com.flyfish.prd.item.HoldStatuses;
import com.flyfish.prd.item.ItemDtos;
import com.flyfish.prd.item.ItemService;
import com.flyfish.prd.item.ItemTypes;
import com.flyfish.prd.map.MapCellEntity;
import com.flyfish.prd.map.MapCellTypes;
import com.flyfish.prd.map.MapDtos;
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
import com.flyfish.prd.scenario.ContentStatuses;
import com.flyfish.prd.scenario.ScenarioEntity;
import com.flyfish.prd.scenario.ScenarioService;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.shelf.BookshelfEntity;
import com.flyfish.prd.shelf.BookshelfService;
import com.flyfish.prd.shelf.ScenarioShareService;
import com.flyfish.prd.shopgroup.ShopGroupDtos;
import com.flyfish.prd.shopgroup.ShopGroupEntity;
import com.flyfish.prd.shopgroup.ShopGroupService;
import com.flyfish.prd.skill.SkillDtos;
import com.flyfish.prd.skill.SkillService;
import com.flyfish.prd.talent.TalentDtos;
import com.flyfish.prd.talent.TalentService;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.user.UserService;
import com.flyfish.prd.warehouse.WarehouseDtos;
import com.flyfish.prd.warehouse.WarehouseService;
import com.flyfish.prd.warehouse.WarehouseTransferService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 演示数据。**只在 `app.demo.enabled=true` 时生效**（默认关闭，生产不会有它）。
 *
 * 目的是让"把项目跑起来看一眼"这件事**不用先手工点二十次接口**：
 * 造好一个店家、一个玩家、一本带三章的已发布剧本、一个书架，并把它上架；
 * 契约 §26 起再补四件演示物品（武器 / 防具 / 背包 / 消耗品各一件），
 * 否则物品界面与冒烟脚本没有可选项（契约 §26.6）；
 * 契约 §27 起再补三条演示种族与三条演示职业（契约 §27.5），
 * 否则建卡表单的种族 / 职业下拉是空的；
 * 契约 §29 起再补一个默认店家分组「演示店家组」，并把演示店家 / 演示玩家归入（契约 §29.6）——
 * 注册 / 建店家从本批起**必须选组**，没有组就连演示玩家都造不出来；
 * 契约 §31 起再给演示玩家**幂等建仓库**（D34，契约 §31.2）——否则「我的仓库」页与冒烟第 42 条没有起始数据；
 * 契约 §50 起再给 3 个演示职业**各补 6 级经验曲线**（D70，契约 §50.5）——
 * 否则演示库的职业轨永远不升级（曲线为空时 `CharacterProgressService` 保持职业等级不变）；
 * 契约 §53 起再补一场**在途战役**「迷雾灯塔·在途团」（契约 §53.6）——
 * 进行中战役 + 成员 + 3 场次 + 出勤 + 双角色卡 + 1 场进行中战斗，
 * 否则演示环境里「在途战役」相关界面没有一行可看；同批起演示物品带**创建者归属**
 * （`T_ITEM.creator_id` = 演示店家，契约 §53.2）；
 * 契约 §54 起再给那两张演示卡**补落位**（契约 §54）——战役桌面以地图为主，
 * 「严格回合 + 邻格」都读位置行，没有位置就一动不能动。
 *
 * 2026-11-01 用户手测反馈（「一个 NPC 两个玩家、格子里的物品 / 天赋 / 技能 / 装备 / 属性都要不一样、
 * 等级 5」「三章剧本、战役进到第一章末尾、能进第二章地图」）起，本类**再补一份独立的验收数据集**
 * （见 {@link #ACCEPTANCE_SCENARIO_NAME} 与 {@link #seedAcceptanceDataSet}）：
 * 第二个玩家账号 `demo_player2`、一个三章剧本 + 三张地图 + 一个书架、三张**等级 5** 的角色卡
 * （种族 / 性别 / 职业 / 五项属性两两不同，且各自带一套互不重名的物品 / 装备 / 天赋 / 技能）、
 * 一个挂该剧本的战役（两个玩家都在团、三张卡都在用）、场次只跑到**第一章末尾**，
 * 三张卡落在**第一章地图**的相邻格上；第二章地图只建不站人（只证明"能进第二章"）。
 * **验收数据全部带「验收·」前缀**，与上面对演示数据的名字一眼可分；
 * 现有演示数据（剧本 / 在途团 / 两张卡 / 地图 / 战斗 / 场次）**一个字都不动**——
 * 冒烟脚本有大量断言依赖它们的确切形状。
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
 * 的执行顺序（契约 §53.6 / kickoff §6.1）：
 * 定义类数据 → 默认分组 → **确保演示账号存在** → 物品（此时才有 `user_id` 可写创建者）→
 * 仓库 → fresh 才建剧本 / 章节 / 书架 → 在途战役（前置缺失只 `log.warn` 跳过，**绝不让启动失败**）。
 * 在**最后**再加一步「两张演示卡的落位」（契约 §54）——刻意排在战役之后、且不在它的
 * 整块跳过分支里，否则（契约 §53）建的老演示库永远补不出位置。
 */
@Component
@ConditionalOnProperty(name = "app.demo.enabled", havingValue = "true")
@Order(100)   // 排在 AdminBootstrap 之后
public class DemoDataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);

    /**
     * 只造「本批验收数据集」、**跳过老演示数据集**（见契约 §63，用户 2026-11-01：
     * 「每批次交付验收前，需要只留用于验收最新批次的测试数据，以免旧批次产生影响」）。
     *
     * 为什么用字段注入而不是构造函数参数：本类的构造函数已经有 18 个参数，三个测试类都手工
     * `new DemoDataSeeder(...)`，再加一个参数就是第三/四处机械改动；而测试**不该**为
     * 一个"验收库裁剪开关"付出改造成本。
     *
     * 默认 `false`（两者都造）——**冒烟依赖老演示数据（迷雾灯塔 / 在途战役 / 战斗 / 落位），
     * 所以冒烟库必须保持 false**。
     */
    @Value("${app.demo.acceptance-only:false}")
    private boolean acceptanceOnly;

    public static final String SHOP_LOGIN = "demo_shop";
    public static final String PLAYER_LOGIN = "demo_player";
    public static final String DEMO_PASSWORD = "Demo12345";

    /**
     * 默认演示分组（契约 §29.6）。**按名幂等**——名字就是幂等键，所以**不要改名**：
     * 改了会被当成新组再插一遍，而旧组还占着唯一索引。
     */
    public static final String DEMO_GROUP_NAME = "演示店家组";

    /** 演示剧本名（契约 §34 起就有，契约 §34.2 第 1 行）。**在途战役的前置之一**。 */
    public static final String DEMO_SCENARIO_NAME = "迷雾灯塔";

    /** 演示书架名（契约 §34 起就有）。开团要求剧本**上架在启用书架上**（校验第 2 条）。 */
    public static final String DEMO_SHELF_NAME = "本店招牌本";

    /**
     * 演示在途战役名（契约 §53.6）。**名字就是幂等键，不要改名**——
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
     * （契约 §54）：两张演示卡在演示地图上的落位——**同一行、相邻两列**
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
     * （D53，契约 §39.2）起消耗品带 `heal_amount = 10`，让演示数据里的治疗药水真的能喝。
     * （契约 §53.2）起这四件物品的 `creator_id` = 演示店家。
     * 图标一律传 `null`（= 用默认物品图标，默认素材通用规则 §25 R3）：演示数据的用途是
     * "打开页面能看到东西"，而不是挑图标；给它们各配一张自定义图会把「默认图标这条兜底路通不通」
     * 从验收视野里移走——而按类型选图正是这四件物品各自最该被看到的东西（武器 / 防具 / 背包 / 消耗品）。
     */
    private static final List<DemoItem> DEMO_ITEMS = List.of(
            // （契约 §59）：距离字段不传 → 服务层归一成 attackRange = 1 / useRange = 1
            // （契约 §75.3）：复活效果传 0（演示物品都不带复活效果；缺省也是 0）
            // （契约 §76.2）：作用距离传 0（缺省也是 0 = 只作用释放点那一格，演示数据不扩散范围）
            new DemoItem("演示·铁剑", new ItemDtos.SaveItemRequest(
                    "演示·铁剑", ItemTypes.WEAPON, null, 2, null,
                    "一把很普通的铁剑。", "力量 +1", 0, 0, null, 0, 0, 0, 0, null, null, 0, null,
                    List.of(new ItemDtos.ItemEffectInput("STRENGTH", 1)))),
            new DemoItem("演示·皮甲", new ItemDtos.SaveItemRequest(
                    "演示·皮甲", ItemTypes.ARMOR, "BODY", 2, null,
                    "鞣制过的皮甲。", null, 0, 0, null, 0, 0, 0, 0, null, null, 0, null, List.of())),
            new DemoItem("演示·行囊", new ItemDtos.SaveItemRequest(
                    "演示·行囊", ItemTypes.BACKPACK, null, 1, 20,
                    "能装下不少东西的旅行背包。", "背包容量 20", 0, 0, null, 0, 0, 0, 0, null, null, 0, null,
                    List.of())),
            new DemoItem("演示·治疗药水", new ItemDtos.SaveItemRequest(
                    "演示·治疗药水", ItemTypes.CONSUMABLE, null, 1, null,
                    "喝下去会好受一点。", null, 10, 0, null, 1, 0, 0, 0, null, null, 0, null, List.of())));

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
     * 同样按名幂等。（契约 §50.5）起它们的**等级经验曲线**由 {@link #seedProfessionCurves()}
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
     * 演示战役两张卡的数值（批次 95 / 契约 §88.4 / 业务规则 §40 R4）。
     *
     * 本批起**角色数值空值一律按 0**：空值卡一进战役就是「生命 0 → 鬼魂态」（除结束回合外不能行动）。
     * 演示卡必须补数值，否则演示开局两张卡都动不了；修复入口（NPC 详情编辑）对老库也有效，
     * 但「已存在的卡不重建」——补数值只对**新建**的演示卡生效（幂等，§88.2 第 7 条不做存量迁移）。
     *
     * 演示种族**不写 `T_RACE_ATTR`**（种族值按 0 读，见 {@link #seedDefinitions()}），所以
     * 建卡「Σ(属性 − 种族值) 不超过额度」等价于「自由分配点不超额」（批次 97 / 契约 §90.1 第 7 条）：
     * NPC 等级 3（额度 20）、五项 3/3/2/1/1（合计 10）；玩家卡等级 1（额度 10）、同样的分布。
     * 两个合计都在额度内 → 无需重做种子（契约 §90.6 末条）。职业等级不填（`null`）。
     */
    private static final CharacterDtos.CharacterNumbers DEMO_NPC_CARD_NUMBERS =
            new CharacterDtos.CharacterNumbers(3, null, 3, 3, 2, 1, 1);

    private static final CharacterDtos.CharacterNumbers DEMO_PLAYER_CARD_NUMBERS =
            new CharacterDtos.CharacterNumbers(1, null, 3, 3, 2, 1, 1);

    // ==================== 验收数据集（2026-11-01 用户手测口径） ====================
    //
    // 与上面那套演示数据**完全独立、互不引用**：幂等键都是名字，名字一律带「验收·」前缀，
    // 于是同一张启动日志里"哪些是演示、哪些是验收"一眼可分，也不会和演示数据撞名。
    // 「不要动现有演示数据」是硬约束：冒烟脚本大量断言依赖它们在库里的确切形状。

    /** 第二个玩家账号（用户口径「一个 NPC 两个玩家」）。密码同 {@link #DEMO_PASSWORD}。 */
    public static final String ACCEPTANCE_PLAYER2_LOGIN = "demo_player2";
    public static final String ACCEPTANCE_PLAYER2_NICKNAME = "演示玩家2";

    /** 验收剧本名（幂等键）。三章 + 逐章发布 → 再发布剧本（发布前置 = 所有章已发布）。 */
    public static final String ACCEPTANCE_SCENARIO_NAME = "验收·三章剧本";

    /** 三个章节名，下标 = 章节序号 − 1。 */
    public static final List<String> ACCEPTANCE_CHAPTER_NAMES = List.of(
            "验收·第一章·渡口", "验收·第二章·钟楼", "验收·第三章·地窖");

    /** 验收书架名（幂等键）。开团前置：剧本必须上架在**启用**书架上。 */
    public static final String ACCEPTANCE_SHELF_NAME = "验收·书架";

    /** 三张地图名，下标 = 章节序号 − 1（一章一张，`uq_t_map_chapter` 的硬约束）。 */
    public static final List<String> ACCEPTANCE_MAP_NAMES = List.of(
            "验收·第一章地图", "验收·第二章地图", "验收·第三章地图");

    /** 验收战役名（幂等键）。挂验收剧本；场次只跑到第一章末尾。 */
    public static final String ACCEPTANCE_CAMPAIGN_NAME = "验收·三章战役";

    /** 三张角色卡名（幂等键 = 卡主 + 类别 + 名字）。 */
    public static final String ACCEPTANCE_NPC_CARD_NAME = "验收·守夜人";
    public static final String ACCEPTANCE_PLAYER1_CARD_NAME = "验收·抄书人";
    public static final String ACCEPTANCE_PLAYER2_CARD_NAME = "验收·撬锁匠";

    /** 三张卡的种族（必须是 {@link #DEMO_RACES} 里的一条）与职业（必须是 {@link #DEMO_PROFESSIONS} 里的一条）。 */
    public static final String ACCEPTANCE_NPC_RACE_NAME = "精灵";
    public static final String ACCEPTANCE_PLAYER1_RACE_NAME = "人类";
    public static final String ACCEPTANCE_PLAYER2_RACE_NAME = "矮人";
    public static final String ACCEPTANCE_NPC_PROFESSION_NAME = "战士";
    public static final String ACCEPTANCE_PLAYER1_PROFESSION_NAME = "法师";
    public static final String ACCEPTANCE_PLAYER2_PROFESSION_NAME = "盗贼";

    /** 三张卡都是等级 5（用户口径）。 */
    public static final int ACCEPTANCE_CARD_LEVEL = 5;

    /** 五条验收天赋名（定义数量断言 / 验收单都读它）。 */
    public static final List<String> ACCEPTANCE_TALENT_NAMES = List.of(
            "验收·夜眼", "验收·守誓", "验收·过目不忘", "验收·轻手轻脚", "验收·顺手牵羊");

    /** 六条验收技能名。 */
    public static final List<String> ACCEPTANCE_SKILL_NAMES = List.of(
            "验收·盾墙", "验收·挑衅", "验收·火花箭", "验收·霜缚", "验收·疾风步", "验收·背刺");

    /** 三张地图的尺寸（行 × 列），下标 = 章节序号 − 1。第二章**必须有图**——用户要"能进第二章"。 */
    private static final List<int[]> ACCEPTANCE_MAP_SIZES = List.of(
            new int[]{8, 8}, new int[]{8, 8}, new int[]{6, 6});

    /**
     * 三个章节正文。只用于建章，不参与任何校验。
     */
    private static final List<String> ACCEPTANCE_CHAPTER_CONTENTS = List.of(
            "渡船靠岸，摆渡人说钟楼昨夜响过。",
            "钟楼的门开着，里面一步一声回响。",
            "地窖的台阶往下数不完，最底下有光。");

    /** 验收战役简介 / 人数上限（≥ 2，用户口径「两个玩家」）/ 开团日期（相对今天）。 */
    private static final String ACCEPTANCE_CAMPAIGN_SUMMARY =
            "验收用战役：第 1 场已把进度推到第一章末尾，第二章地图已就绪。";
    private static final int ACCEPTANCE_CAMPAIGN_PLAYER_LIMIT = 4;
    private static final int ACCEPTANCE_CAMPAIGN_STARTED_DAYS_AGO = 3;

    /**
     * 三张卡在**第一章地图**上的落位（相邻三格，曼哈顿距离 1——「邻格」判定读位置行）。
     *
     * 坐标在 8×8 图的内部区域（外圈是 `OBSTACLE`），三格都落在 `GRASS` 上；
     * 第二章地图**只建不站人**（用户口径：只证明"可以进入"）。
     */
    private static final int ACCEPTANCE_NPC_ROW_NO = 2;
    private static final int ACCEPTANCE_NPC_COL_NO = 2;
    private static final int ACCEPTANCE_PLAYER1_ROW_NO = 2;
    private static final int ACCEPTANCE_PLAYER1_COL_NO = 3;
    private static final int ACCEPTANCE_PLAYER2_ROW_NO = 2;
    private static final int ACCEPTANCE_PLAYER2_COL_NO = 4;

    /**
     * 一张验收角色卡的定义（种族 / 职业**按名字**存，建卡时再换成 id）。
     *
     * 五项属性的和必须恰好 = 10（契约 §25.2 第 5 条：自由分配点固定 10，演示种族值全空），
     * 且三张卡两两不同（用户口径「属性不一样」）。
     */
    private record AcceptanceCard(String cardName, String kind, String raceName, String professionName,
                                  String gender, CharacterDtos.CharacterNumbers numbers,
                                  String background) {
    }

    private static final AcceptanceCard ACCEPTANCE_NPC_CARD = new AcceptanceCard(
            ACCEPTANCE_NPC_CARD_NAME, CharacterKinds.NPC, ACCEPTANCE_NPC_RACE_NAME,
            ACCEPTANCE_NPC_PROFESSION_NAME, "M",
            new CharacterDtos.CharacterNumbers(ACCEPTANCE_CARD_LEVEL, null, 4, 2, 1, 2, 1),
            "守夜人：认得每一种钟声，也认得每一种雾。");

    private static final AcceptanceCard ACCEPTANCE_PLAYER1_CARD = new AcceptanceCard(
            ACCEPTANCE_PLAYER1_CARD_NAME, CharacterKinds.PLAYER, ACCEPTANCE_PLAYER1_RACE_NAME,
            ACCEPTANCE_PLAYER1_PROFESSION_NAME, "M",
            new CharacterDtos.CharacterNumbers(ACCEPTANCE_CARD_LEVEL, null, 1, 2, 4, 2, 1),
            "抄书人：把见过的每一页都背了下来。");

    private static final AcceptanceCard ACCEPTANCE_PLAYER2_CARD = new AcceptanceCard(
            ACCEPTANCE_PLAYER2_CARD_NAME, CharacterKinds.PLAYER, ACCEPTANCE_PLAYER2_RACE_NAME,
            ACCEPTANCE_PLAYER2_PROFESSION_NAME, "F",
            new CharacterDtos.CharacterNumbers(ACCEPTANCE_CARD_LEVEL, null, 2, 3, 1, 4, 0),
            "撬锁匠：手比嘴快，开锁比说话利索。");

    /** 一件验收物品定义：名字（幂等键）+ 建它的请求 + 装到哪个槽。 */
    private record AcceptanceItem(String itemName, String equipSlot, ItemDtos.SaveItemRequest request) {
    }

    /**
     * 验收物品定义：**每人 5 件**（背包 + 武器 + 头 / 上身 / 下身防具），三人的名字不重名。
     *
     * ⚠️ **背包必须排在列表第一位**：`CharacterItemService` 第 5 条校验要求「没装备背包时
     * 非背包物品不许散放」（`40013`），所以拿到顺序 = 列表顺序，背包先到、先装。
     */
    private static final List<AcceptanceItem> ACCEPTANCE_NPC_ITEMS = List.of(
            new AcceptanceItem("验收·守夜行囊", EquipSlots.BACKPACK,
                    acceptanceBackpack("验收·守夜行囊", 24)),
            new AcceptanceItem("验收·守夜长枪", EquipSlots.LEFT_HAND,
                    acceptanceWeapon("验收·守夜长枪", 4, 2,
                            List.of(new ItemDtos.ItemEffectInput("STRENGTH", 1)), "力量 +1")),
            new AcceptanceItem("验收·守夜头巾", EquipSlots.HEAD,
                    acceptanceArmor("验收·守夜头巾", "HEAD")),
            new AcceptanceItem("验收·守夜锁甲", EquipSlots.BODY,
                    acceptanceArmor("验收·守夜锁甲", "BODY")),
            new AcceptanceItem("验收·守夜护腿", EquipSlots.LEG,
                    acceptanceArmor("验收·守夜护腿", "LEG")));

    private static final List<AcceptanceItem> ACCEPTANCE_PLAYER1_ITEMS = List.of(
            new AcceptanceItem("验收·抄书书袋", EquipSlots.BACKPACK,
                    acceptanceBackpack("验收·抄书书袋", 30)),
            new AcceptanceItem("验收·抄书笔杖", EquipSlots.LEFT_HAND,
                    acceptanceWeapon("验收·抄书笔杖", 2, 3,
                            List.of(new ItemDtos.ItemEffectInput("SPIRIT", 1)), "精神 +1")),
            new AcceptanceItem("验收·抄书软帽", EquipSlots.HEAD,
                    acceptanceArmor("验收·抄书软帽", "HEAD")),
            new AcceptanceItem("验收·抄书长袍", EquipSlots.BODY,
                    acceptanceArmor("验收·抄书长袍", "BODY")),
            new AcceptanceItem("验收·抄书布裤", EquipSlots.LEG,
                    acceptanceArmor("验收·抄书布裤", "LEG")));

    private static final List<AcceptanceItem> ACCEPTANCE_PLAYER2_ITEMS = List.of(
            new AcceptanceItem("验收·撬锁腰包", EquipSlots.BACKPACK,
                    acceptanceBackpack("验收·撬锁腰包", 18)),
            new AcceptanceItem("验收·撬锁短刃", EquipSlots.LEFT_HAND,
                    acceptanceWeapon("验收·撬锁短刃", 3, 1,
                            List.of(new ItemDtos.ItemEffectInput("AGILITY", 1)), "敏捷 +1")),
            new AcceptanceItem("验收·撬锁皮帽", EquipSlots.HEAD,
                    acceptanceArmor("验收·撬锁皮帽", "HEAD")),
            new AcceptanceItem("验收·撬锁皮衣", EquipSlots.BODY,
                    acceptanceArmor("验收·撬锁皮衣", "BODY")),
            new AcceptanceItem("验收·撬锁绑腿", EquipSlots.LEG,
                    acceptanceArmor("验收·撬锁绑腿", "LEG")));

    /**
     * 验收物品里「全部名字」——种子测试与验收单都读它（不重复抄一份名字）。
     */
    public static List<String> acceptanceItemNames() {
        List<String> names = new ArrayList<>();
        for (AcceptanceItem item : allAcceptanceItems()) {
            names.add(item.itemName());
        }
        return names;
    }

    /** 三套验收物品定义合在一起（建定义时只关心"这份全不全"）。 */
    private static List<AcceptanceItem> allAcceptanceItems() {
        List<AcceptanceItem> all = new ArrayList<>();
        all.addAll(ACCEPTANCE_NPC_ITEMS);
        all.addAll(ACCEPTANCE_PLAYER1_ITEMS);
        all.addAll(ACCEPTANCE_PLAYER2_ITEMS);
        return all;
    }

    /**
     * 武器请求：`weaponDamage` / `handHoldMode=ONE_HAND` / `attackRange` 只有武器能填；
     * `stackable=0`、`isCurrency=0`、`firstStrike=0`、`reviveEffect=0`、`useRange=1`、
     * `effectRange=0` 是"不适用就填中性值"的口径（作用距离 0 = 只作用释放点那一格）。
     * `iconUrl = null` → 用默认物品图标（按类型挑，§25 R3）。
     */
    private static ItemDtos.SaveItemRequest acceptanceWeapon(String itemName, int weaponDamage,
                                                            int attackRange,
                                                            List<ItemDtos.ItemEffectInput> effects,
                                                            String effectDesc) {
        return new ItemDtos.SaveItemRequest(itemName, ItemTypes.WEAPON, null, 2, null,
                "验收数据：" + itemName, effectDesc, 0, weaponDamage, HandHoldModes.ONE_HAND, 0, 0, 0, 0,
                attackRange, 1, 0, null, effects);
    }

    /** 防具请求：`armorPart` 必填且与槽位同名（HEAD / BODY / LEG，见 `ArmorParts`）。 */
    private static ItemDtos.SaveItemRequest acceptanceArmor(String itemName, String armorPart) {
        return new ItemDtos.SaveItemRequest(itemName, ItemTypes.ARMOR, armorPart, 2, null,
                "验收数据：" + itemName, null, 0, 0, null, 0, 0, 0, 0, null, 1, 0, null, List.of());
    }

    /** 背包请求：只有背包能填 `capacity`，它是散放物品体积上限的真源。 */
    private static ItemDtos.SaveItemRequest acceptanceBackpack(String itemName, int capacity) {
        return new ItemDtos.SaveItemRequest(itemName, ItemTypes.BACKPACK, null, 1, capacity,
                "验收数据：" + itemName, "背包容量 " + capacity, 0, 0, null, 0, 0, 0, 0, null, 1, 0, null,
                List.of());
    }

    /**
     * 五条验收天赋定义。
     *
     * 批次 116 / 契约 §108 起天赋**没有类型、没有等级**：这里不再传 `talentType` / `talentLevel`。
     *
     * `iconUrl` 一律传 `null`（= 用默认天赋图标，默认素材通用规则 §25 R3）：验收数据的用途是
     * "打开页面能看到东西"；给了自定义图就看不出「默认图标这条兜底路通不通」了。
     */
    private static final List<TalentDtos.SaveTalentRequest> ACCEPTANCE_TALENTS = List.of(
            new TalentDtos.SaveTalentRequest("验收·夜眼", "在暗处也看得清。",
                    "敏捷 +1", 0, null, List.of(new TalentDtos.EffectInput("AGILITY", 1))),
            new TalentDtos.SaveTalentRequest("验收·守誓", "立过誓的人不怕疼。",
                    "体质 +1", 0, null, List.of(new TalentDtos.EffectInput("CONSTITUTION", 1))),
            new TalentDtos.SaveTalentRequest("验收·过目不忘", "翻过的书页都还在脑子里。",
                    "精神 +1", 0, null, List.of(new TalentDtos.EffectInput("SPIRIT", 1))),
            new TalentDtos.SaveTalentRequest("验收·轻手轻脚", "落地没有声音。",
                    "敏捷 +2", 0, null, List.of(new TalentDtos.EffectInput("AGILITY", 2))),
            new TalentDtos.SaveTalentRequest("验收·顺手牵羊", "拿了就走。",
                    "力量 +1", 0, null, List.of(new TalentDtos.EffectInput("STRENGTH", 1))));

    /**
     * 六条验收技能定义。
     *
     * ⚠️ 字典字段别写错：`skillType` 取 `SKILL_TYPE`（`ACTIVE` / `PASSIVE`），
     * 消耗行的 `costType` 取 `SKILL_COST_TYPE`（`HEALTH` / `SPIRIT` / `PROFESSION` / `MIND` / `ITEM`）——
     * 写成 `STAMINA` 会 `40000`。
     *
     * 契约 §66 起 `SaveSkillRequest` 多一个 `iconUrl`（在 `useRange` 之后、`effects` 之前）。
     * 这里六条**一律传 `null`**（= 用默认技能图标）：验收数据的用途是"打开页面能看到东西"，
     * 而不是挑图标；给它们各配一张自定义图会把「默认图标这条兜底路通不通」从验收视野里移走。
     *
     * 契约 §75.2 起又多一个 `reviveEffect`（在 `firstStrike` 之后、`useRange` 之前），
     * 这里六条**一律传 0**（= 不拥有复活效果）：验收技能的用途是演示「技能能建能改」，
     * 复活效果对「0 血角色只可被带复活效果的技能与物品加血」这条闸门才有意义（§75.4），
     * 那属于战役桌面的验收场景，不在定义层演示数据里制造。
     *
     * 契约 §76.2 起再加一个 `effectRange`（在 `useRange` 之后、`iconUrl` 之前），
     * 这里六条**一律传 0**（= 只作用释放点那一格）：作用距离影响的是战斗 / 战役结算的作用集合，
     * 不在定义层演示数据里制造多目标行为（那样会改变既有演示战斗的验收读数）。
     */
    private static final List<SkillDtos.SaveSkillRequest> ACCEPTANCE_SKILLS = List.of(
            new SkillDtos.SaveSkillRequest("验收·盾墙", "把盾立在身前。", "PASSIVE", 0,
                    "体质 +1", "不消耗", List.of(), 0, 0, 0, 1, 0, null,
                    List.of(new SkillDtos.EffectInput("CONSTITUTION", 1))),
            new SkillDtos.SaveSkillRequest("验收·挑衅", "吼一声把仇恨拉过来。", "ACTIVE", 0,
                    "魅力 +1", "1 点职业点",
                    List.of(new SkillDtos.SaveSkillCostItem("PROFESSION", 1, null, null, null)),
                    2, 0, 0, 1, 0, null,
                    List.of(new SkillDtos.EffectInput("CHARM", 1))),
            new SkillDtos.SaveSkillRequest("验收·火花箭", "一支带火星的箭。", "ACTIVE", 0,
                    "精神 +1", "2 点职业点",
                    List.of(new SkillDtos.SaveSkillCostItem("PROFESSION", 2, null, null, null)),
                    0, 0, 0, 3, 0, null,
                    List.of(new SkillDtos.EffectInput("SPIRIT", 1))),
            new SkillDtos.SaveSkillRequest("验收·霜缚", "冻住脚下的地面。", "ACTIVE", 0,
                    "敏捷 -1", "2 点心灵点",
                    List.of(new SkillDtos.SaveSkillCostItem("MIND", 2, null, null, null)),
                    2, 0, 0, 2, 0, null,
                    List.of(new SkillDtos.EffectInput("AGILITY", -1))),
            new SkillDtos.SaveSkillRequest("验收·疾风步", "脚下生风。", "PASSIVE", 0,
                    "敏捷 +2", "不消耗", List.of(), 0, 0, 0, 1, 0, null,
                    List.of(new SkillDtos.EffectInput("AGILITY", 2))),
            new SkillDtos.SaveSkillRequest("验收·背刺", "从背后捅一刀。", "ACTIVE", 0,
                    "力量 +2", "2 点职业点",
                    List.of(new SkillDtos.SaveSkillCostItem("PROFESSION", 2, null, null, null)),
                    0, 0, 0, 1, 0, null,
                    List.of(new SkillDtos.EffectInput("STRENGTH", 2))));

    /** 每人一套天赋（NPC 2 / 玩家1 1 / 玩家2 2）与技能（2 / 3 / 1），三人两两不同。 */
    private static final List<String> ACCEPTANCE_NPC_TALENTS = List.of("验收·夜眼", "验收·守誓");
    private static final List<String> ACCEPTANCE_NPC_SKILLS = List.of("验收·盾墙", "验收·挑衅");
    private static final List<String> ACCEPTANCE_PLAYER1_TALENTS = List.of("验收·过目不忘");
    private static final List<String> ACCEPTANCE_PLAYER1_SKILLS =
            List.of("验收·火花箭", "验收·霜缚", "验收·疾风步");
    private static final List<String> ACCEPTANCE_PLAYER2_TALENTS =
            List.of("验收·轻手轻脚", "验收·顺手牵羊");
    private static final List<String> ACCEPTANCE_PLAYER2_SKILLS = List.of("验收·背刺");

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
    /**：在途战役（契约 §53.6）。全部只用公开服务接口，不直接写库。 */
    private final CampaignService campaignService;
    private final MapService mapService;
    private final CharacterService characterService;
    private final CampaignCharacterService campaignCharacterService;
    private final BattleService battleService;
    /**
     * （契约 §54）：战役桌面以地图为主，「严格回合 + 邻格」都靠位置行判定，
     * 所以演示库的两张卡必须有落位。**只用公开的 `place` / `view`**，不直接写
     * `T_CHARACTER_POSITION`（纪律 2：位置判定只有 `PositionService` 一份实现）。
     */
    private final PositionService positionService;

    /**
     * 体力仓（契约 §54 补落位用）。**只**用于补位之后把那一点回满，不参与其它种子流程。
     *
     * 为什么必须注入它：`place` 是一次移动，进格按 §16.4 扣 `move_cost` 点体力。补位在 `run()` 末尾
     * 单独跑（老演示库里战役与战斗已存在），之后**没有任何回满点会再来**——2026-11-16 起
     * 「加入战斗时回满」已废止（契约 §92.9 / 业务规则 §18.1 第 7 条），回满只剩「战役回合推进」一个时点。
     * 不回满的话两张卡会各少 1 点，而演示桌面正是按体力算可达格——少 1 点会让演示算错。
     * 体力读写只有 {@link CharacterStaminaStore} 一份实现（kickoff §9 修订 3），这里绝不自写 SQL。
     */
    private final CharacterStaminaStore staminaStore;

    /**
     * 验收数据集（2026-11-01）要用的五个服务，全部**只用公开接口**造数据：
     * - {@link TalentService} / {@link SkillService}：五条天赋 / 六条技能定义（全局库，无归属列）；
     * - {@link CharacterItemService}：NPC 卡直接加物品 / 逐件装备（玩家卡必须走仓库，见下）；
     * - {@link CharacterAbilityService}：授予天赋 / 技能（契约 §94 起**授予即装配**，一次调用就生效）；
     * - {@link WarehouseTransferService}：玩家卡的物品只能「店家发到仓库 → 玩家取货到卡」这条路
     *   （`CharacterItemService#add` 对玩家卡直接 `40000`）。
     */
    private final TalentService talentService;
    private final SkillService skillService;
    private final CharacterItemService characterItemService;
    private final CharacterAbilityService characterAbilityService;
    private final WarehouseTransferService warehouseTransferService;

    /**
     * 战役锁（D122 第二部分 / 契约 §91.9）。种子数据往**验收玩家卡**上取货时，那些卡在验收战役里
     * ACTIVE——但种子路径不是用户操作、没有登录态。这里查出它们真实的战役 id 当作战役上下文，
     * 仍然走 {@code CharacterCampaignLockService} 的同一条规则（不开旁路）。
     */
    private final CharacterCampaignLockService campaignLockService;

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
                          CharacterStaminaStore staminaStore,
                          TalentService talentService,
                          SkillService skillService,
                          CharacterItemService characterItemService,
                          CharacterAbilityService characterAbilityService,
                          WarehouseTransferService warehouseTransferService,
                          CharacterCampaignLockService campaignLockService) {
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
        this.talentService = talentService;
        this.skillService = skillService;
        this.characterItemService = characterItemService;
        this.characterAbilityService = characterAbilityService;
        this.warehouseTransferService = warehouseTransferService;
        this.campaignLockService = campaignLockService;
    }

    @Override
    public void run(ApplicationArguments args) {
        // 1) 定义类演示数据先补：老演示库里 demo_shop 已经存在时，这些定义不能挂在整体跳过之后
        seedDefinitions();
        seedProfessionCurves();
        String demoGroupId = seedDefaultGroup();

        // 2) （契约 §53.6）：**先确保演示账号存在**——物品要写创建者、战役要拉人，
        //    都必须先拿到 demo_shop / demo_player 的 user_id。老库只补空分组，不覆盖。
        boolean freshLibrary = !userRepository.existsByLoginName(SHOP_LOGIN);
        UserEntity shop = ensureDemoAccount(SHOP_LOGIN, "演示店家", Roles.SHOP, demoGroupId);
        UserEntity player = ensureDemoAccount(PLAYER_LOGIN, "演示玩家", Roles.PLAYER, demoGroupId);
        assignDemoUsersToGroup(demoGroupId);

        // 3) 演示物品：新建时带创建者；老演示库（契约 §53 之前建的）**只补空** creator_id
        seedItems(shop.getUserId());

        // 4) 演示玩家仓库（D34）：不能挂在整体跳过之后，否则老演示库永远补不出来
        seedWarehouse();

        // 5)~7) 老演示数据集（迷雾灯塔剧本 / 书架 / 在途战役 / 场次 / 战斗 / 两张演示卡的落位）。
        //    **`app.demo.acceptance-only=true` 时整段跳过**（见契约 §63）：验收库只能留本批数据，
        //    否则用户会在「战役管理」里看到一堆旧批次的东西（113 个战役那种），分不清哪个是验收对象。
        //    ⚠️ 冒烟**依赖**这一段，所以冒烟库必须保持 acceptance-only=false。
        if (acceptanceOnly) {
            log.info("app.demo.acceptance-only=true：**跳过**老演示数据集（迷雾灯塔剧本 / 书架 / "
                    + "在途战役 / 场次 / 战斗 / 演示卡落位），只造账号 / 定义 / 仓库 / 验收数据集");
        } else {
            // 5) 剧本 / 章节 / 书架 / 草稿：只在全新演示库造。
            //    老库可能被人工删改过——不强行补建，交给第 6 步按「前置缺失」判并跳过
            if (freshLibrary) {
                seedScenarioAndShelf(shop.getUserId());
            } else {
                log.info("演示数据已存在（{}），跳过账号与剧本内容的创建；物品 / 仓库 / 战役按各自幂等键补齐",
                        SHOP_LOGIN);
            }

            // 6) 演示在途战役（契约 §53.6）：幂等键 = 战役名；前置缺失只跳过、不抛
            seedDemoCampaign(shop, player);

            // 7) （契约 §54）：两张演示卡在演示地图上的落位。
            //    **刻意排在战役之后、且不挂在第 6 步的「战役已存在就整块跳过」里面**——
            //    契约 §53 建的演示库战役早就有了，挂在里面就永远补不出位置（与物品 creator_id 同一条坑）。
            //    全新演示库里第 6 步内部已经放过一次（那次由它自己 `staminaStore.refill` 补回扣掉的体力），
            //    这里再调一次是**幂等空转**：已有 `ON_MAP` 行的卡直接跳过。
            seedDemoPositions(shop, player);
        }

        // 10) 验收数据集（2026-11-01 用户手测口径；任务书统称「第 10 步」，实际就排在原第 7 步之后）。
        //     **刻意排在最后**：它建自己的账号 / 剧本 / 地图 / 卡 / 战役，不依赖上面的演示数据，
        //     也不改它们一行；整块自带兜底（失败只 warn），绝不让应用起不来。
        seedAcceptanceDataSet(shop, player);

        log.info("演示数据就绪：店家 {} / 玩家 {} / {}，密码都是 {}（acceptance-only={}）",
                SHOP_LOGIN, PLAYER_LOGIN, ACCEPTANCE_PLAYER2_LOGIN, DEMO_PASSWORD, acceptanceOnly);
    }

    // ==================== 账号 / 分组 ====================

    /**
     * 确保演示账号存在（契约 §53 起这是**物品与战役的前置**）：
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
     * 补默认演示分组（契约 §29.6）：**按名幂等**，且**独立于 `demo_shop` 的整体跳过分支**——
     * 老演示库里账号早就在了，而分组是（契约 §29）才有的；挂在整体跳过后面它就永远补不出来。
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
     * 老的演示库升级上来时，两个演示账号是（契约 §29）之前建的（`group_id = NULL`）；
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
     * 为什么不跟账号一起"整体跳过"：物品是（契约 §26）才有的演示数据，而一个已经跑过批次的
     * 演示库里 `demo_shop` 早就在了——整体跳过会让它永远看不到物品，界面与冒烟脚本也就没得选。
     *
     * （契约 §53.2）：新建时把 `creatorId` 传成演示店家（调用者语义）；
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
     * 给演示玩家**幂等**建仓库（D34，契约 §31.2：容量默认 100）。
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

    // ==================== 在途战役（契约 §53.6） ====================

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
                    raceId, npcProfessionId, "守塔人，话不多，认得每一种雾。", DEMO_NPC_CARD_NUMBERS);
            CharacterEntity playerCard = ensureDemoCharacter(player.getUserId(), CharacterKinds.PLAYER,
                    DEMO_PLAYER_CARD_NAME, raceId, playerProfessionId, "被委托来查灯塔的年轻调查员。",
                    DEMO_PLAYER_CARD_NUMBERS);

            // NPC 由店家放进战役；玩家卡必须由**玩家自己**放入（店家放不了玩家的卡，§18.3 R3）
            String npcRowId = addCampaignCharacter(campaignId, shopId, npc.getCharacterId());
            String playerRowId = addCampaignCharacter(campaignId, player.getUserId(),
                    playerCard.getCharacterId());

            seedDemoSessions(campaignId, shopId, firstChapter.getChapterId(), player.getUserId());
            // 落位刻意排在战斗**之前**：移动进格会扣 1 点体力（`place` 的契约 §16 第 ③ 关），
            // 排在这里由 `seedDemoPositions` 自己 `staminaStore.refill` 补回来（2026-11-16 起
            // 「加入战斗时回满」已废止，再也没有第二个回满点会替它补）。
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
        return scenarioByName(shopId, DEMO_SCENARIO_NAME);
    }

    /**
     * 按名找一个**我名下**的剧本（幂等键 = 剧本名）。
     *
     * 抽成带名字的版本是为了验收剧本复用同一份判法：两套数据都只按名判存在，不按 id 记死。
     */
    private ScenarioEntity scenarioByName(String shopId, String scenarioName) {
        for (ScenarioEntity scenario : scenarioService.listMine(shopId)) {
            if (scenarioName.equals(scenario.getScenarioName())) {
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
     * 数值走 {@code numbers}（批次 95 / 契约 §88.4）：本批起空值按 0，演示卡不给数值就会
     * 一进战役即鬼魂态（生命 0）。幂等：已存在的演示卡**不重建、不补数值**。
     */
    private CharacterEntity ensureDemoCharacter(String ownerId, String kind, String characterName,
                                                String raceId, String professionId, String background,
                                                CharacterDtos.CharacterNumbers numbers) {
        CharacterEntity existing = demoCardOf(ownerId, kind, characterName);
        if (existing != null) {
            ensureCharacterActive(existing, ownerId);
            return existing;
        }
        // （D164，契约 §134）：建卡的性别 / 种族必填改到服务层按种类判，演示数据也要给值；
        // `U` 与以前的 `null` 走同一张兜底立绘（`DefaultAssets#portraitGenderSuffix` 对 `U` 返回 null）。
        CharacterEntity created = CharacterKinds.NPC.equals(kind)
                ? characterService.create(ownerId, characterName, "U", raceId, professionId,
                        null, background, numbers)
                : characterService.createPlayer(ownerId, characterName, "U", raceId, professionId,
                        null, background, numbers);
        ensureCharacterActive(created, ownerId);
        return created;
    }

    /**
     * **只读**地按名找一张演示角色卡（找不到返回 `null`）。
     *
     * 与 {@link #ensureDemoCharacter} 共用同一份「卡主 + 类别 + 名字」判法，但**不建卡、不改状态**：
     * 契约 §54 的补位步骤只给已存在的演示卡放棋子，不能顺手把用户删掉的卡又造回来、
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
     * （契约 §54）：把两张演示卡放到演示地图的**相邻两格**上。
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
     * ✅ **体力的那 1 点已处理**：`place` 是一次移动，进格按 §16.4 扣 `move_cost` 点体力，
     * 之后不会有任何回满点来补它（「加入战斗时回满」已于 2026-11-16 废止，契约 §92.9）。
     * 所以补位成功后对这两张卡各 `staminaStore.refill` 一次
     * ——**只对真的放上去的卡回满**（{@link #placeDemoCard} 返回 `true`），
     * 已有位置 / 放位失败都不回满：没有位移就没有消耗，回满反而会洗掉用户手动扣掉的体力。
     *
     * 为什么种子器可以直接 `refill`：业务规则 §18.1 第 7 条的判据只约束**业务代码**
     * （`staminaStore.refill*` 只许出现在 `advanceCampaignRound` 一处），**种子器 / 测试夹具除外**——
     * 它们是「造数据」，不是在跑玩法。这里就是演示数据的一次性初始化。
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
        return raceIdByName(DEMO_CARD_RACE_NAME);
    }

    /**
     * 按名取种族 id（验收数据集要三种族，演示卡只要人类，所以把判法抽出来共用一份）。
     * 先查启用，再查停用——管理员停用演示种族后，已存在的卡仍然引用得到它。
     */
    private String raceIdByName(String raceName) {
        String id = raceIdIn(raceService.list(null, true), raceName);
        if (id != null) {
            return id;
        }
        return raceIdIn(raceService.list("DISABLED", true), raceName);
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
     * 补三条演示种族与三条演示职业（契约 §27.5）。
     *
     * **按名字不存在才插**，两份数据各自独立判存在——重复启动、重复调用都不会插第二遍。
     * 与 {@link #seedItems(String)} 同一条理由：这些是后加的演示数据，不能挂在 `demo_shop` 的整体跳过后面。
     *
     * ⚠️ **不写 `T_RACE_ATTR`**：种族值保持留空，建卡时五项按 0 读（契约 §25 冻结口径，§27.5）。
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
     * 补 3 个演示职业各 6 级的经验曲线（契约 §50.5）。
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

    // ==================== 验收数据集（2026-11-01 用户手测口径） ====================
    //
    // 用户 2026-11-01 手测反馈：「测试数据要一个 NPC 两个玩家，格子里的物品 / 天赋 / 技能 / 装备 /
    // 属性都不相同，等级 5」以及「三章剧本，战役进到第一章末尾，可以进入第二章地图」。
    // 这一整段就是按这两句话造的**独立验收数据集**，与上面的演示数据互不引用、互不修改。

    /**
     * 验收数据集的总入口（`run()` 的最后一步，任务书里称「第 10 步」）。
     *
     * **整块兜底**：任何运行时异常只 `log.warn`，绝不让应用起不来——与
     * {@link #seedDemoCampaign} / {@link #seedDemoPositions} 同一条纪律。
     * 内部的物品 / 天赋 / 技能 / 落位还各自再兜一层，避免「某张卡的道具拿不到」把战役本身拖掉。
     */
    private void seedAcceptanceDataSet(UserEntity shop, UserEntity player) {
        try {
            doSeedAcceptanceDataSet(shop, player);
        } catch (RuntimeException ex) {
            log.warn("验收演示数据跳过：{}", ex.getMessage());
        }
    }

    /** {@link #seedAcceptanceDataSet} 的实现体；异常由外层统一吞成 warn。 */
    private void doSeedAcceptanceDataSet(UserEntity shop, UserEntity player) {
        if (shop == null || player == null) {
            log.warn("验收演示数据跳过：找不到演示店家 / 演示玩家账号（{} / {}）",
                    SHOP_LOGIN, PLAYER_LOGIN);
            return;
        }
        String shopId = shop.getUserId();

        // ---------- 1) 第二个玩家账号（进同一个演示分组，密码同 DEMO_PASSWORD） ----------
        UserEntity player2 = ensureDemoAccount(ACCEPTANCE_PLAYER2_LOGIN,
                ACCEPTANCE_PLAYER2_NICKNAME, Roles.PLAYER, seedDefaultGroup());

        // ---------- 2) 三张卡的种族 / 职业：必须是演示定义里已有的那几条 ----------
        String npcRaceId = raceIdByName(ACCEPTANCE_NPC_RACE_NAME);
        String player1RaceId = raceIdByName(ACCEPTANCE_PLAYER1_RACE_NAME);
        String player2RaceId = raceIdByName(ACCEPTANCE_PLAYER2_RACE_NAME);
        String npcProfessionId = professionService.professionIdByName(ACCEPTANCE_NPC_PROFESSION_NAME);
        String player1ProfessionId = professionService.professionIdByName(ACCEPTANCE_PLAYER1_PROFESSION_NAME);
        String player2ProfessionId = professionService.professionIdByName(ACCEPTANCE_PLAYER2_PROFESSION_NAME);
        if (npcRaceId == null || player1RaceId == null || player2RaceId == null
                || npcProfessionId == null || player1ProfessionId == null
                || player2ProfessionId == null) {
            log.warn("验收演示数据跳过：演示种族 / 职业缺席（精灵·人类·矮人 / 战士·法师·盗贼）");
            return;
        }

        // ---------- 3) 剧本 + 三章（逐章发布 → 再发布剧本）+ 书架并上架 ----------
        ScenarioEntity scenario = ensureAcceptanceScenario(shopId);
        ensureAcceptanceChapters(shopId, scenario);
        if (!publishAcceptanceContent(shopId, scenario)) {
            log.warn("验收演示数据跳过：剧本「{}」没能发布（可能已被归档）", ACCEPTANCE_SCENARIO_NAME);
            return;
        }
        BookshelfEntity shelf = ensureAcceptanceShelf(shopId);
        bookshelfService.shelve(shelf.getBookshelfId(), shopId, scenario.getScenarioId());

        // ---------- 4) 三张地图（一章一张；第一章 8×8 / 第二章 8×8 / 第三章 6×6） ----------
        MapEntity chapter1Map = ensureAcceptanceMap(shopId, scenario, 1);
        ensureAcceptanceMap(shopId, scenario, 2);
        ensureAcceptanceMap(shopId, scenario, 3);
        if (chapter1Map == null) {
            log.warn("验收演示数据跳过：第一章地图建不出来（剧本「{}」）", ACCEPTANCE_SCENARIO_NAME);
            return;
        }

        // ---------- 5) 三张等级 5 的卡（建完立刻启用，否则放不进战役 §18.3 R4） ----------
        CharacterEntity npc = ensureAcceptanceCharacter(shopId, ACCEPTANCE_NPC_CARD,
                npcRaceId, npcProfessionId);
        CharacterEntity player1Card = ensureAcceptanceCharacter(player.getUserId(),
                ACCEPTANCE_PLAYER1_CARD, player1RaceId, player1ProfessionId);
        CharacterEntity player2Card = ensureAcceptanceCharacter(player2.getUserId(),
                ACCEPTANCE_PLAYER2_CARD, player2RaceId, player2ProfessionId);

        // ---------- 6) 每人一套物品 / 装备 / 天赋 / 技能（各自再兜底） ----------
        seedAcceptanceLoadouts(shopId, npc, player1Card, player2Card,
                player.getUserId(), player2.getUserId());

        // ---------- 7) 战役 + 两个玩家成员 + 三张卡在用 + 第 1 场推到第一章末尾 ----------
        seedAcceptanceCampaign(shop, player, player2, scenario,
                acceptanceChapter(shopId, scenario, 1), npc, player1Card, player2Card);

        // ---------- 8) 三张卡落在第一章地图的相邻格（第二章地图只建不站人） ----------
        seedAcceptancePositions(shop, player, player2, chapter1Map, npc, player1Card, player2Card);

        log.info("验收演示数据就绪：剧本 {} / 战役 {} / 卡 {} · {} · {} / 玩家 {} · {}，密码都是 {}",
                ACCEPTANCE_SCENARIO_NAME, ACCEPTANCE_CAMPAIGN_NAME,
                ACCEPTANCE_NPC_CARD_NAME, ACCEPTANCE_PLAYER1_CARD_NAME, ACCEPTANCE_PLAYER2_CARD_NAME,
                PLAYER_LOGIN, ACCEPTANCE_PLAYER2_LOGIN, DEMO_PASSWORD);
    }

    // ---------- 验收：剧本 / 章节 / 书架 / 地图 ----------

    /** 验收剧本（按名幂等；没有才建）。 */
    private ScenarioEntity ensureAcceptanceScenario(String shopId) {
        ScenarioEntity existing = scenarioByName(shopId, ACCEPTANCE_SCENARIO_NAME);
        if (existing != null) {
            return existing;
        }
        return scenarioService.create(ACCEPTANCE_SCENARIO_NAME,
                "验收用三章剧本：渡口 → 钟楼 → 地窖。", shopId);
    }

    /** 三章按序号补：已有就复用（章节的幂等键是「剧本 + 序号」），不重建。 */
    private void ensureAcceptanceChapters(String shopId, ScenarioEntity scenario) {
        for (int chapterNo = 1; chapterNo <= ACCEPTANCE_CHAPTER_NAMES.size(); chapterNo++) {
            if (acceptanceChapter(shopId, scenario, chapterNo) != null) {
                continue;
            }
            chapterService.create(scenario.getScenarioId(), shopId, chapterNo,
                    ACCEPTANCE_CHAPTER_NAMES.get(chapterNo - 1),
                    ACCEPTANCE_CHAPTER_CONTENTS.get(chapterNo - 1));
        }
    }

    /** 剧本下第 `chapterNo` 章；没有返回 `null`（**只读，不建**）。 */
    private ChapterEntity acceptanceChapter(String shopId, ScenarioEntity scenario, int chapterNo) {
        for (ChapterEntity chapter : chapterService.listVisibleByScenario(
                scenario.getScenarioId(), shopId)) {
            if (chapter.getChapterNo() != null && chapter.getChapterNo() == chapterNo) {
                return chapter;
            }
        }
        return null;
    }

    /**
     * **逐章发布 → 再发布剧本**（剧本发布的前置是它下面所有章节都已发布，否则 40930）。
     *
     * 已是 `PUBLISHED` 的一律跳过（`publish` 只能从草稿走）；剧本被归档时返回 `false`，
     * 由调用方整块跳过——不为了验收数据把归档动作撤销掉。
     */
    private boolean publishAcceptanceContent(String shopId, ScenarioEntity scenario) {
        for (ChapterEntity chapter : chapterService.listVisibleByScenario(
                scenario.getScenarioId(), shopId)) {
            if (ContentStatuses.CHAPTER_DRAFT.equals(chapter.getStatus())) {
                chapterService.publish(chapter.getChapterId(), shopId);
            }
        }
        ScenarioEntity current = scenarioService.requireById(scenario.getScenarioId());
        if (ContentStatuses.SCENARIO_DRAFT.equals(current.getStatus())) {
            scenarioService.publish(current.getScenarioId(), shopId);
        }
        return ContentStatuses.SCENARIO_PUBLISHED.equals(
                scenarioService.requireById(scenario.getScenarioId()).getStatus());
    }

    /** 验收书架（按名幂等；没有才建）。开团前置：剧本上架在**启用**书架上。 */
    private BookshelfEntity ensureAcceptanceShelf(String shopId) {
        for (BookshelfEntity shelf : bookshelfService.listMine(shopId)) {
            if (ACCEPTANCE_SHELF_NAME.equals(shelf.getBookshelfName())) {
                return shelf;
            }
        }
        return bookshelfService.create(shopId, ACCEPTANCE_SHELF_NAME);
    }

    /**
     * 第 `chapterNo` 章的地图：**一章一张**（`uq_t_map_chapter`）——按 `chapterId` 命中就复用，
     * 没有再按名建，建完把外圈铺成 `OBSTACLE`、内部铺成 `GRASS`。
     */
    private MapEntity ensureAcceptanceMap(String shopId, ScenarioEntity scenario, int chapterNo) {
        ChapterEntity chapter = acceptanceChapter(shopId, scenario, chapterNo);
        if (chapter == null) {
            log.warn("验收地图跳过：剧本「{}」下没有第 {} 章", ACCEPTANCE_SCENARIO_NAME, chapterNo);
            return null;
        }
        for (MapEntity map : mapService.listMine(shopId)) {
            if (chapter.getChapterId().equals(map.getChapterId())) {
                shapeAcceptanceMap(map, shopId);
                return map;
            }
        }
        int[] size = ACCEPTANCE_MAP_SIZES.get(chapterNo - 1);
        MapEntity created = mapService.create(shopId, chapter.getChapterId(),
                ACCEPTANCE_MAP_NAMES.get(chapterNo - 1), size[0], size[1], "OUTDOOR",
                "验收用" + ACCEPTANCE_CHAPTER_NAMES.get(chapterNo - 1) + "地图。");
        shapeAcceptanceMap(created, shopId);
        return created;
    }

    /**
     * 铺格：外圈 `OBSTACLE`（`passable = 0`）、内部 `GRASS`（`passable = 1`、`move_cost = 1`）。
     *
     * **只在"还没铺过"时铺**（这张图上已有任何一格 `passable = 0` 就算铺过）：重复启动是空转，
     * 也不把用户在演示里改过的格子洗回去（与「已存在的绝不覆盖」同一条纪律）。
     * 走公开的 `MapService#upsertCells`，不直接写 `T_MAP_CELL`。
     */
    private void shapeAcceptanceMap(MapEntity map, String shopId) {
        for (MapCellEntity cell : mapService.cellsOf(map.getMapId(), shopId)) {
            if (cell.getPassable() != null && cell.getPassable() == 0) {
                return;
            }
        }
        int rowCount = map.getRowCount();
        int colCount = map.getColCount();
        List<MapDtos.CellUpsert> upserts = new ArrayList<>();
        for (int rowNo = 0; rowNo < rowCount; rowNo++) {
            for (int colNo = 0; colNo < colCount; colNo++) {
                boolean edge = rowNo == 0 || colNo == 0
                        || rowNo == rowCount - 1 || colNo == colCount - 1;
                upserts.add(new MapDtos.CellUpsert(rowNo, colNo,
                        edge ? MapCellTypes.OBSTACLE : MapCellTypes.GRASS,
                        edge ? 0 : 1, 1, null));
            }
        }
        mapService.upsertCells(map.getMapId(), shopId, upserts);
    }

    // ---------- 验收：角色卡 ----------

    /**
     * 取或建一张验收角色卡（幂等键 = 卡主 + 类别 + 名字），并**启用**它
     * （`DRAFT` 的卡放不进战役，§18.3 R4）。
     *
     * 数值走 {@link CharacterDtos.CharacterNumbers}：等级 5 + 五项属性（职业等级不填 = `null`）；
     * 五项之和 = 10，**在批次 97 起的额度内**（额度 = `10 + 5 × max(0, 等级 − 1)`，等级 5 → 30），
     * 所以无需重做种子（契约 §90.6 末条）。演示种族值全空，因此「五项之和」就是「自由分配点」。
     */
    private CharacterEntity ensureAcceptanceCharacter(String ownerId, AcceptanceCard card,
                                                      String raceId, String professionId) {
        CharacterEntity existing = demoCardOf(ownerId, card.kind(), card.cardName());
        if (existing != null) {
            ensureCharacterActive(existing, ownerId);
            return existing;
        }
        CharacterEntity created = CharacterKinds.NPC.equals(card.kind())
                ? characterService.create(ownerId, card.cardName(), card.gender(), raceId,
                        professionId, null, card.background(), card.numbers())
                : characterService.createPlayer(ownerId, card.cardName(), card.gender(), raceId,
                        professionId, null, card.background(), card.numbers());
        ensureCharacterActive(created, ownerId);
        log.info("验收角色卡已创建：{}（{}/{}/Lv{}）", card.cardName(),
                card.raceName(), card.professionName(), ACCEPTANCE_CARD_LEVEL);
        return created;
    }

    // ---------- 验收：物品 / 装备 / 天赋 / 技能 ----------

    /**
     * 三张卡各自的一套物品 / 装备 / 天赋 / 技能。
     *
     * 定义先建、卡上的再发：某张卡的道具拿不到（仓库组闸 / 背包容量 / 卡在别的战役里…）时
     * 只 warn，不让「验收战役 / 场次 / 落位」一起没了。
     */
    private void seedAcceptanceLoadouts(String shopId, CharacterEntity npc, CharacterEntity player1Card,
                                        CharacterEntity player2Card, String player1Id, String player2Id) {
        Map<String, String> itemIds;
        try {
            seedAcceptanceItemDefinitions(shopId);
            seedAcceptanceAbilityDefinitions();
            itemIds = acceptanceItemIds();
        } catch (RuntimeException ex) {
            log.warn("验收物品 / 天赋 / 技能定义跳过：{}", ex.getMessage());
            return;
        }
        seedAcceptanceCardItems(shopId, npc, shopId, true, ACCEPTANCE_NPC_ITEMS, itemIds);
        seedAcceptanceCardItems(shopId, player1Card, player1Id, false, ACCEPTANCE_PLAYER1_ITEMS, itemIds);
        seedAcceptanceCardItems(shopId, player2Card, player2Id, false, ACCEPTANCE_PLAYER2_ITEMS, itemIds);
        seedAcceptanceCardAbilities(npc, shopId, ACCEPTANCE_NPC_TALENTS, ACCEPTANCE_NPC_SKILLS);
        seedAcceptanceCardAbilities(player1Card, player1Id,
                ACCEPTANCE_PLAYER1_TALENTS, ACCEPTANCE_PLAYER1_SKILLS);
        seedAcceptanceCardAbilities(player2Card, player2Id,
                ACCEPTANCE_PLAYER2_TALENTS, ACCEPTANCE_PLAYER2_SKILLS);
    }

    /** 建 15 件验收物品定义（按名幂等；创建者 = 演示店家，店家在界面里能维护它们）。 */
    private void seedAcceptanceItemDefinitions(String shopId) {
        List<AcceptanceItem> all = allAcceptanceItems();
        int created = 0;
        for (AcceptanceItem item : all) {
            if (itemService.existsByName(item.itemName())) {
                continue;
            }
            itemService.create(shopId, item.request());
            created++;
        }
        if (created > 0) {
            log.info("验收物品定义已补 {} 件（共 {} 件）", created, all.size());
        }
    }

    /** 建 5 条天赋 + 6 条技能定义（全局库，按名幂等；定义没有归属列）。 */
    private void seedAcceptanceAbilityDefinitions() {
        int talents = 0;
        for (TalentDtos.SaveTalentRequest talent : ACCEPTANCE_TALENTS) {
            if (talentIdByName(talent.talentName()) != null) {
                continue;
            }
            talentService.create(talent);
            talents++;
        }
        int skills = 0;
        for (SkillDtos.SaveSkillRequest skill : ACCEPTANCE_SKILLS) {
            if (skillIdByName(skill.skillName()) != null) {
                continue;
            }
            skillService.create(skill);
            skills++;
        }
        if (talents > 0 || skills > 0) {
            log.info("验收天赋 / 技能定义已补 {} / {} 条", talents, skills);
        }
    }

    /** 物品名 → id（一次列表读全，避免逐件按名查）。 */
    private Map<String, String> acceptanceItemIds() {
        Set<String> wanted = new HashSet<>(acceptanceItemNames());
        Map<String, String> byName = new LinkedHashMap<>();
        for (ItemDtos.ItemView item : itemService.list(null, null, true)) {
            if (wanted.contains(item.itemName())) {
                byName.putIfAbsent(item.itemName(), item.itemId());
            }
        }
        return byName;
    }

    /** 天赋名 → id（按名判存在用；全局库没有唯一约束，所以走列表匹配）。 */
    private String talentIdByName(String talentName) {
        for (TalentDtos.TalentView talent : talentService.list(null, true)) {
            if (talentName.equals(talent.talentName())) {
                return talent.talentId();
            }
        }
        return null;
    }

    /** 技能名 → id。 */
    private String skillIdByName(String skillName) {
        for (SkillDtos.SkillView skill : skillService.list(null, true)) {
            if (skillName.equals(skill.skillName())) {
                return skill.skillId();
            }
        }
        return null;
    }

    /**
     * 给一张卡补齐它那一套物品并**逐件装上**。
     *
     * 三条硬约束（踩过就会返工）：
     * 1. **背包必须先到手、先装备**：没装备背包时非背包物品散放会被 `40013` 拒掉，
     *    所以列表顺序 = 拿到顺序，背包排在第一位（见 {@link #ACCEPTANCE_NPC_ITEMS} 的注释）；
     * 2. **玩家卡的物品只能从仓库取**（`CharacterItemService#add` 对玩家卡直接 `40000`）：
     *    店家 `grant` 到玩家仓库 → `viewForPlayer` 取 `warehouseItemId` → `toCharacter` 落卡；
     * 3. **装备槽不能用 `itemType` 当槽位**：武器 → `LEFT_HAND`，防具 → 它的 `armorPart`
     *    （`ARMOR` 不是合法槽位），背包 → `BACKPACK`；{@link AcceptanceItem#equipSlot()} 已带好。
     *
     * 幂等：卡上已有这件（`HELD` 行）就不再发第二件；已在该槽就跳过 `equip`（`equip` 本身也幂等）。
     * 单件失败只 warn，继续下一件——一件拿不到不该让整套都缺。
     */
    private void seedAcceptanceCardItems(String shopId, CharacterEntity card, String ownerId,
                                         boolean npcCard, List<AcceptanceItem> items,
                                         Map<String, String> itemIds) {
        for (AcceptanceItem item : items) {
            try {
                String itemId = itemIds.get(item.itemName());
                if (itemId == null) {
                    log.warn("验收卡「{}」的「{}」跳过：物品定义不存在",
                            card.getCharacterName(), item.itemName());
                    continue;
                }
                ItemDtos.CharacterItemView row =
                        heldAcceptanceItemRow(card.getCharacterId(), ownerId, itemId);
                if (row == null) {
                    row = npcCard
                            ? characterItemService.add(card.getCharacterId(), ownerId,
                                    new ItemDtos.AddItemRequest(itemId, 1))
                            : takeAcceptanceItemFromWarehouse(shopId, ownerId,
                                    card.getCharacterId(), itemId);
                }
                if (row == null) {
                    continue;
                }
                if (!item.equipSlot().equals(row.equipSlot())) {
                    characterItemService.equip(card.getCharacterId(), ownerId,
                            row.characterItemId(), new ItemDtos.EquipItemRequest(item.equipSlot()));
                }
            } catch (RuntimeException ex) {
                log.warn("验收卡「{}」的「{}」跳过：{}",
                        card.getCharacterName(), item.itemName(), ex.getMessage());
            }
        }
    }

    /** 卡上「持有中」的这一件；没有返回 `null`。 */
    private ItemDtos.CharacterItemView heldAcceptanceItemRow(String characterId, String ownerId,
                                                             String itemId) {
        for (ItemDtos.CharacterItemView row : characterItemService.list(characterId, ownerId).items()) {
            if (HoldStatuses.HELD.equals(row.status()) && itemId.equals(row.itemId())) {
                return row;
            }
        }
        return null;
    }

    /**
     * 玩家卡取物品的**唯一合法路径**：店家发到玩家仓库 → 玩家自己取货到卡
     * （`CharacterItemService#add` 对玩家卡直接报 `40000 玩家卡物品只能从仓库取出`）。
     *
     * 仓库里已经有这件就**不再发**：`grant` 每次都会加一行，重复发会让演示库的仓库越滚越多。
     */
    private ItemDtos.CharacterItemView takeAcceptanceItemFromWarehouse(String shopId, String playerUserId,
                                                                      String characterId, String itemId) {
        String warehouseItemId = warehouseItemIdOf(playerUserId, itemId);
        if (warehouseItemId == null) {
            warehouseService.grant(shopId, false, playerUserId, itemId, 1);
            warehouseItemId = warehouseItemIdOf(playerUserId, itemId);
        }
        if (warehouseItemId == null) {
            log.warn("验收物品「{}」没能发到玩家 {} 的仓库", itemId, playerUserId);
            return null;
        }
        // 批次 123 起「战役中不能从仓库取物品」是**用户路径**的规则（`40962`），种子装配不是用户操作。
        // 卡已经在验收战役里 ACTIVE 时（老库重跑 / 补物品），走内部两段：扣仓库 + 落卡，
        // 与 toCharacter 同一个事务语义，但不经那条对用户关闭的闸门。
        if (campaignLockService.isLocked(characterId)) {
            warehouseService.takeOut(playerUserId, warehouseItemId, 1);
            characterItemService.addFromWarehouse(characterId, playerUserId, itemId, 1);
        } else {
            warehouseTransferService.toCharacter(playerUserId, warehouseItemId,
                    new ItemDtos.TakeOutToCharacterRequest(characterId, 1), null);
        }
        return heldAcceptanceItemRow(characterId, playerUserId, itemId);
    }

    /** 玩家仓库里这件物品（`HELD` 且数量 ≥ 1）的仓库行 id；没有返回 `null`。 */
    private String warehouseItemIdOf(String playerUserId, String itemId) {
        for (WarehouseDtos.WarehouseItemView row : warehouseService.viewForPlayer(playerUserId).items()) {
            if (itemId.equals(row.itemId()) && row.quantity() != null && row.quantity() >= 1) {
                return row.warehouseItemId();
            }
        }
        return null;
    }

    /**
     * 给一张卡授予天赋 / 技能（契约 §94 起**授予即装配**，技能不再需要额外的 equipSkill 调用）。
     *
     * <p>幂等：已授予的天赋 / 技能跳过（重复授予会 `40934`；已解除的历史行会被重新激活，
     * 种子不会重复调用它们）。**每条能力单独 try**：某条超槽位（`40933`）或定义缺失时只跳过它，
     * 不连累同卡的其它能力——旧写法一个异常就会让整张卡剩下的能力全部不种。
     */
    private void seedAcceptanceCardAbilities(CharacterEntity card, String ownerId,
                                             List<String> talentNames, List<String> skillNames) {
        CharacterAbilityDtos.CharacterAbilitiesView view;
        try {
            view = characterAbilityService.abilities(card.getCharacterId(), ownerId);
        } catch (RuntimeException ex) {
            log.warn("验收卡「{}」的天赋 / 技能跳过：{}", card.getCharacterName(), ex.getMessage());
            return;
        }
        Set<String> grantedTalentIds = new HashSet<>();
        for (CharacterAbilityDtos.CharacterTalentView row : view.talents()) {
            if (TalentHoldStatuses.EFFECTIVE.equals(row.status())) {
                grantedTalentIds.add(row.talentId());
            }
        }
        Set<String> grantedSkillIds = new HashSet<>();
        for (CharacterAbilityDtos.CharacterSkillView row : view.skills()) {
            if (SkillHoldStatuses.EQUIPPED.equals(row.status())) {
                grantedSkillIds.add(row.skillId());
            }
        }
        for (String talentName : talentNames) {
            String talentId = talentIdByName(talentName);
            if (talentId == null) {
                log.warn("验收天赋「{}」跳过：定义不存在", talentName);
                continue;
            }
            if (grantedTalentIds.contains(talentId)) {
                continue;
            }
            try {
                characterAbilityService.grantTalent(card.getCharacterId(), ownerId,
                        new CharacterAbilityDtos.GrantTalentRequest(talentId));
            } catch (RuntimeException ex) {
                log.warn("验收天赋「{}」跳过：{}", talentName, ex.getMessage());
            }
        }
        for (String skillName : skillNames) {
            String skillId = skillIdByName(skillName);
            if (skillId == null) {
                log.warn("验收技能「{}」跳过：定义不存在", skillName);
                continue;
            }
            if (grantedSkillIds.contains(skillId)) {
                continue;
            }
            try {
                // 契约 §94.2：授予即装配，不再调 equipSkill
                characterAbilityService.grantSkill(card.getCharacterId(), ownerId,
                        new CharacterAbilityDtos.GrantSkillRequest(skillId));
            } catch (RuntimeException ex) {
                log.warn("验收技能「{}」跳过：{}", skillName, ex.getMessage());
            }
        }
    }

    // ---------- 验收：战役 / 场次 ----------

    /** 验收战役的「幂等命中」结果（列表视图与历史视图是两种 record，这里只留调用方要的两个字段）。 */
    private record AcceptanceCampaignRef(String campaignId, String status) {
    }

    /**
     * 验收战役：幂等键 = 战役名（`listMine` ∪ `listHistory`，与 {@link #demoCampaignExists} 同口径）。
     *
     * 建：挂验收剧本（前置：剧本已发布 + 上架在启用书架上）、`playerLimit ≥ 2`；
     * 两个玩家都拉进成员、三张卡都在战役里且 `ACTIVE`；
     * 第 1 场 → 开始 → 结束（进度章节 = 第一章）——**不建第 2 场**
     * （用户口径：保持「第一章末尾、第二章还没开始」）。
     */
    private void seedAcceptanceCampaign(UserEntity shop, UserEntity player, UserEntity player2,
                                        ScenarioEntity scenario, ChapterEntity chapter1,
                                        CharacterEntity npc, CharacterEntity player1Card,
                                        CharacterEntity player2Card) {
        String shopId = shop.getUserId();
        AcceptanceCampaignRef existing = acceptanceCampaign(shopId);
        String campaignId;
        if (existing == null) {
            campaignId = campaignService.create(shopId, new CampaignDtos.CreateCampaignRequest(
                            ACCEPTANCE_CAMPAIGN_NAME, scenario.getScenarioId(),
                            ACCEPTANCE_CAMPAIGN_SUMMARY, ACCEPTANCE_CAMPAIGN_PLAYER_LIMIT,
                            LocalDate.now().minusDays(ACCEPTANCE_CAMPAIGN_STARTED_DAYS_AGO), null))
                    .campaignId();
            log.info("验收战役已创建：{}", ACCEPTANCE_CAMPAIGN_NAME);
        } else {
            campaignId = existing.campaignId();
            if (CampaignStatuses.isTerminal(existing.status())) {
                // 演示时被人工结束 / 取消了：按名幂等（不再造第二个），也不把状态改回去
                log.warn("验收战役「{}」已是 {}，成员 / 场次 / 落位不再补种",
                        ACCEPTANCE_CAMPAIGN_NAME, existing.status());
                return;
            }
        }
        ensureAcceptanceMember(campaignId, shopId, player.getUserId());
        ensureAcceptanceMember(campaignId, shopId, player2.getUserId());
        ensureAcceptanceCampaignCharacter(campaignId, shopId, shopId,
                npc.getCharacterId(), ACCEPTANCE_NPC_CARD_NAME);
        ensureAcceptanceCampaignCharacter(campaignId, shopId, player.getUserId(),
                player1Card.getCharacterId(), ACCEPTANCE_PLAYER1_CARD_NAME);
        ensureAcceptanceCampaignCharacter(campaignId, shopId, player2.getUserId(),
                player2Card.getCharacterId(), ACCEPTANCE_PLAYER2_CARD_NAME);
        if (chapter1 == null) {
            log.warn("验收场次跳过：找不到剧本「{}」的第一章", ACCEPTANCE_SCENARIO_NAME);
            return;
        }
        seedAcceptanceSession(campaignId, shopId, chapter1);
    }

    /** 按名判验收战役是否存在（未结束 ∪ 历史）。 */
    private AcceptanceCampaignRef acceptanceCampaign(String shopId) {
        for (CampaignDtos.CampaignView campaign : campaignService.listMine(shopId)) {
            if (ACCEPTANCE_CAMPAIGN_NAME.equals(campaign.campaignName())) {
                return new AcceptanceCampaignRef(campaign.campaignId(), campaign.status());
            }
        }
        for (CampaignDtos.CampaignHistoryView campaign : campaignService.listHistory(shopId)) {
            if (ACCEPTANCE_CAMPAIGN_NAME.equals(campaign.campaignName())) {
                return new AcceptanceCampaignRef(campaign.campaignId(), campaign.status());
            }
        }
        return null;
    }

    /** 成员：已在团就跳过；不在就拉（退过团的会被 `addMember` 复用那一行改回在团）。 */
    private void ensureAcceptanceMember(String campaignId, String shopId, String userId) {
        for (CampaignDtos.CampaignMemberView member : campaignService.listMembers(campaignId, shopId)) {
            if (userId.equals(member.userId()) && MemberStatuses.ACTIVE.equals(member.status())) {
                return;
            }
        }
        campaignService.addMember(campaignId, shopId, userId);
    }

    /** 战役角色卡：已有行就复用（不是 `ACTIVE` 就拉回在用），没有才 `add`。 */
    private void ensureAcceptanceCampaignCharacter(String campaignId, String shopId, String ownerId,
                                                   String characterId, String cardName) {
        try {
            for (CampaignCharacterDtos.CampaignCharacterView row
                    : campaignCharacterService.list(campaignId, shopId)) {
                if (characterId.equals(row.characterId())) {
                    if (!CampaignCharacterStatuses.ACTIVE.equals(row.status())) {
                        campaignCharacterService.activate(campaignId,
                                row.campaignCharacterId(), ownerId);
                    }
                    return;
                }
            }
            addCampaignCharacter(campaignId, ownerId, characterId);
        } catch (RuntimeException ex) {
            log.warn("验收战役角色卡「{}」跳过：{}", cardName, ex.getMessage());
        }
    }

    /**
     * 第 1 场：排 → 开始 → 结束（进度章节 = 第一章），**只建这一场**。
     *
     * 已有场次就整段跳过：场次是"已经打过的历史"，重建会打乱进度与序号；
     * 进度章节由结束场次**同事务**抬到战役的 `current_chapter_no`（契约 §64.2：
     * 它不再是"最新已结束场次推导"，而是结束场次与「推进章节」端点共用的一个当前值，只升不降）。
     */
    private void seedAcceptanceSession(String campaignId, String shopId, ChapterEntity chapter1) {
        if (!campaignService.listSessions(campaignId, shopId).isEmpty()) {
            return;
        }
        LocalDateTime plannedStart = LocalDateTime.now().minusDays(2);
        String sessionId = campaignService.createSession(campaignId, shopId,
                new CampaignDtos.CreateSessionRequest(
                        plannedStart, plannedStart.plusHours(3))).sessionId();
        campaignService.startSession(sessionId, shopId);
        campaignService.finishSession(sessionId, shopId,
                new CampaignDtos.FinishSessionRequest(chapter1.getChapterId(),
                        "第一章收尾：众人退到钟楼下，第二章的门就在眼前。"));
        log.info("验收战役已推进到第一章末尾：{}", ACCEPTANCE_CHAPTER_NAMES.get(0));
    }

    // ---------- 验收：落位 ----------

    /**
     * 三张卡落在**第一章地图**的相邻三格（与 {@link #seedDemoPositions} 同一做法：`place` + 回满体力）。
     *
     * 这样桌面（桌面地图 = 最新进度章节 = 第一章的地图）能直接看到三个立绘；
     * **第二章地图只建不站人**（用户口径：只证明"可以进入第二章"）。
     * 幂等靠 {@link #placeDemoCard} 的「已有 `ON_MAP` 行就跳过」——不把用户挪过的棋子搬回去。
     */
    private void seedAcceptancePositions(UserEntity shop, UserEntity player, UserEntity player2,
                                         MapEntity chapter1Map, CharacterEntity npc,
                                         CharacterEntity player1Card, CharacterEntity player2Card) {
        try {
            placeAcceptanceCard(npc.getCharacterId(), shop.getUserId(), chapter1Map,
                    ACCEPTANCE_NPC_ROW_NO, ACCEPTANCE_NPC_COL_NO, ACCEPTANCE_NPC_CARD_NAME);
            placeAcceptanceCard(player1Card.getCharacterId(), player.getUserId(), chapter1Map,
                    ACCEPTANCE_PLAYER1_ROW_NO, ACCEPTANCE_PLAYER1_COL_NO,
                    ACCEPTANCE_PLAYER1_CARD_NAME);
            placeAcceptanceCard(player2Card.getCharacterId(), player2.getUserId(), chapter1Map,
                    ACCEPTANCE_PLAYER2_ROW_NO, ACCEPTANCE_PLAYER2_COL_NO,
                    ACCEPTANCE_PLAYER2_CARD_NAME);
        } catch (RuntimeException ex) {
            log.warn("验收卡落位跳过：{}", ex.getMessage());
        }
    }

    /** 放一张验收卡；真的放上去了才回满体力（`place` 进格按 §16.4 扣 `move_cost`）。 */
    private void placeAcceptanceCard(String characterId, String ownerId, MapEntity map,
                                     int rowNo, int colNo, String cardName) {
        if (!inDemoBounds(map, rowNo, colNo)) {
            log.warn("验收卡「{}」落位跳过：地图「{}」只有 {}×{}，放不下 ({},{})", cardName,
                    map.getMapName(), map.getRowCount(), map.getColCount(), rowNo, colNo);
            return;
        }
        if (placeDemoCard(characterId, ownerId, map.getMapId(), rowNo, colNo, cardName)) {
            staminaStore.refill(characterId);
        }
    }
}
