package com.flyfish.prd.asset;

import java.util.List;
import java.util.Map;

/**
 * **默认图的唯一解析实现**。
 *
 * 规则正本：`docs/业务规则契约.md` **§25 默认素材的通用规则**（R3「默认值不写进库，只在读侧解析」
 * 与 R4「是否默认必须可区分」）。接口落点见 `docs/接口契约.md` §63（封面 / 立绘）与 §66（技能图标）。
 *
 * 剧本封面 / 世界观封面 / 角色立绘 / 技能图标 / 天赋图标 / 物品图标这六处读侧都只调这里，
 * 谁都不许再写第二份「空白就补默认图」的判断。这样「什么是默认图」只有一个真源：以后加一张默认图、
 * 或者改一次 URL 前缀，改的是这个类，而不是散在六个 Service 里的字符串常量。
 *
 * 技能图标是第四处，天赋图标与物品图标是第五、第六处（默认素材通用规则 §25 明文：
 * 新增一处同类素材照那六条做，不另立规则）：它们连"空白 = 没填"这一条都照抄，
 * 因为表单撤掉图标之后提交的同样是空串。
 *
 * # 鬼魂立绘：另一类选图（契约 §75.1 / 业务规则 §32 R1）
 *
 * {@link #PORTRAIT_GHOST_FILE} 与上面几张**不是同一种规则**：上面全是「用户没填 → 补默认图」，
 * 鬼魂立绘是「**生命值状态** → 换一张图」（战役内生效生命值 ≤ 0）。它仍然留在这个类里、
 * 仍然只在读侧换算，因为「哪张图长什么样、文件名是什么、白名单有哪些」必须只有一个真源；
 * 但「什么时候用它」是业务判定，落在 `CampaignBoardService#charactersOf`（读卡面生命值的那一处），
 * 本类只提供 {@link #ghostPortraitUrl()} 这一条纯换算。反过来也不成立：
 * 鬼魂态**不影响** `portraitIsDefault` 的普通含义以外的任何列，库里一个字节都不写。
 *
 * # 选择规则的两类：单一兜底 vs 按属性挑图
 *
 * 封面 / 立绘 / 技能 / 天赋图标都只有**有限几张**：技能与天赋图标各自只有**一张**兜底图，
 * 缺口径是"类型细分属于新的选图规则，须另立口径"。
 *
 * 物品图标是**按物品类型挑图**（`itemType` 取字典 {@code ITEM_TYPE} 的码值）：
 * 七个码值各有对应的一张，`OTHER` / 空 / 未知码值落到通用兜底图 `item-icon.png`。
 * 这条映射刻意**只依赖码值本身**、不依赖物品名（同一类型的所有物品共用一张默认图），
 * 也因为码值真源是字典，这里只做"码值 → 文件名"的换算，不做码值是否合法的判定
 * （合法性由写入口按字典校验，见 {@code ItemService}）。
 *
 * # 为什么是静态工具类而不是注入的 Bean
 *
 * 调用方两边都在用：`CharacterService`（JPA）与 `CampaignBoardService`（`JdbcTemplate` 原生 SQL）。
 * 后者的角色行是**一次查询**里带出来的（Lead 裁定：不能在 Service 里逐行回调角色服务，会 N+1），
 * 所以它只需要「把 (种族名, 性别, 自定义 URL) 换算成生效 URL」这一个纯函数。
 * 纯函数没有依赖、没有状态，静态调用最省事，也不会把 asset 包拖进任何一个模块的依赖图里。
 *
 * # 效力边界（已声明，§25 R8 与业务规则 §22.2）
 *
 * **种族名映射只认三条**：`人类 → human`、`精灵 → elf`、`矮人 → dwarf`。这不是"种族表没读全"，
 * 是**刻意的**：默认图只有这些张，管理员自建的第四种、第五种种族没有对应图片。
 * 它们（以及种族为空 / 种族行缺失）一律落到 `portrait-generic.png`，这是**兜底**而不是错误。
 * 映射键必须与 `DemoDataSeeder.DEMO_RACES` 同名——那里种族名就是幂等键，不会改名。
 *
 * # 读侧解析，不落库
 *
 * 这些方法都**只做换算**，不写库（§25 R3）：`T_CHARACTER.portrait_url`、`T_SKILL.icon_url`
 * 等列存的仍然是「用户填了什么」。否则以后换默认图，历史数据不会跟着变——那就不是"默认"了。
 */
public final class DefaultAssets {

    /** 默认图对外路径前缀（接口契约 §63.3 的读端点形状）。 */
    public static final String DEFAULTS_PREFIX = "/api/assets/defaults/";

    /** 上传图对外路径前缀（接口契约 §63.3 的读端点形状）。 */
    public static final String UPLOADS_PREFIX = "/api/assets/uploads/";

    public static final String SCENARIO_COVER_FILE = "scenario-cover.png";
    public static final String WORLDVIEW_COVER_FILE = "worldview-cover.png";
    public static final String PORTRAIT_GENERIC_FILE = "portrait-generic.png";

    /** 默认残血立绘（D165 / 契约 §135）：生命值低于上限 20% 时用。 */
    public static final String PORTRAIT_LOW_FILE = "portrait-low.png";

    /**
     * 默认**鬼魂**立绘（契约 §75.1 / 业务规则 §32 R1）：战役内**生效生命值 ≤ 0** 时桌面展示的那一张。
     *
     * 为什么是**一张通用图**而不是按「种族 × 性别」挑：用户口径是「鬼魂立绘」单数，
     * 「按种族 × 性别挑图」是**普通立绘**的规则（{@link #portraitUrl}），不延伸到鬼魂态
     * （契约 §75.6 效力边界）。所以这里刻意不提供 `portraitUrl(raceName, gender, ghost)` 那种重载：
     * 鬼魂态只有一张图，多一个参数就是多一条没人用的规则。
     *
     * 与其它默认图同一条纪律：**读侧派生、不落库**——生命值一变，取哪张图立刻跟着变
     * （`T_CHARACTER.portrait_url` 里存的仍是用户填的值，§25 R3）。
     */
    public static final String PORTRAIT_GHOST_FILE = "portrait-ghost.png";

    /**
     * 默认技能图标（默认素材通用规则 §25 R2：默认图由系统内置、不进用户目录）。
     *
     * 只有**一张**兜底图标，不按技能类型分：§25 R1 的口径是「上传或默认，二者都合法」，
     * 类型细分（主动 / 被动各一张之类）属于新的「默认图选择规则」，须另立口径——
     * 真要做，它应该是 `T_SKILL.skill_type` 字典项上的一个属性，而不是在文件名里临时拼。
     */
    public static final String SKILL_ICON_FILE = "skill-icon.png";

    /**
     * 默认天赋图标（默认素材通用规则 §25 R2：默认图随程序分发、加文件 + 进白名单即可，不加表）。
     *
     * 与技能图标同样只有**一张**兜底图。天赋没有类型列（批次 116 已删），选图只看 `TALENT.icon_url`。
     */
    public static final String TALENT_ICON_FILE = "talent-icon.png";

    /**
     * 通用默认物品图标（默认素材通用规则 §25 R2）：`OTHER` / 空 / 未知物品类型的兜底图。
     *
     * 它也是整套物品默认图标里唯一**不按类型分**的那张——其余六张按 {@link #ITEM_ICON_FILES} 挑。
     */
    public static final String ITEM_ICON_FILE = "item-icon.png";

    /** 武器默认图标（`itemType = WEAPON`）。 */
    public static final String ITEM_WEAPON_ICON_FILE = "item-weapon-icon.png";

    /** 防具默认图标（`itemType = ARMOR`）。 */
    public static final String ITEM_ARMOR_ICON_FILE = "item-armor-icon.png";

    /** 背包默认图标（`itemType = BACKPACK`）。 */
    public static final String ITEM_BACKPACK_ICON_FILE = "item-backpack-icon.png";

    /** 消耗品默认图标（`itemType = CONSUMABLE`）。 */
    public static final String ITEM_CONSUMABLE_ICON_FILE = "item-consumable-icon.png";

    /** 材料默认图标（`itemType = MATERIAL`）。 */
    public static final String ITEM_MATERIAL_ICON_FILE = "item-material-icon.png";

    /** 货币默认图标（`itemType = CURRENCY`）。 */
    public static final String ITEM_CURRENCY_ICON_FILE = "item-currency-icon.png";

    // ---------- 地图格类型默认底图（D158 / 批次 134）----------
    //
    // 九张一一对应字典 {@code MAP_CELL_TYPE} 的九个码值（真源 tools/schema/seeds/dict.json；
    // 前八张 D158 / 批次 134，第九张 SNOW 雪地 2026-12-18 用户追加）。
    // 地图编辑器 / 桌面按格子类型挑底图时只调 {@link #cellTypeImageUrl(String)}，不自己拼文件名——
    // 与技能 / 物品图标同一条纪律：换默认图只改这个类。
    //
    // 与「用户没填 → 补默认图」的那几处**不是同一种规则**：格类型没有用户自定义图片这一说，
    // 底图恒由类型派生（库里的 T_MAP_CELL.cell_type 就是全部输入，§25 R3 的读侧派生）。

    /** 草地默认底图。 */
    public static final String CELL_GRASS_FILE = "cell-grass.png";

    /** 泥土地默认底图。 */
    public static final String CELL_SOIL_FILE = "cell-soil.png";

    /** 石头地默认底图。 */
    public static final String CELL_STONE_FILE = "cell-stone.png";

    /** 木板地默认底图。 */
    public static final String CELL_WOOD_FILE = "cell-wood.png";

    /** 沼泽默认底图。 */
    public static final String CELL_SWAMP_FILE = "cell-swamp.png";

    /** 水域默认底图。 */
    public static final String CELL_WATER_FILE = "cell-water.png";

    /** 废墟默认底图。 */
    public static final String CELL_RUINS_FILE = "cell-ruins.png";

    /** 障碍物默认底图。 */
    public static final String CELL_OBSTACLE_FILE = "cell-obstacle.png";

    /** 雪地默认底图（2026-12-18 用户追加的 SNOW 格类型；512×512 无缝纹理）。 */
    public static final String CELL_SNOW_FILE = "cell-snow.png";

    /**
     * 默认图**文件名白名单**（接口契约 §63.3：读端点只认白名单里的名字）。
     *
     * 读默认图端点直接拿 URL 里的文件名拼 classpath 路径，如果不设白名单，
     * `../application.yml` 这类值会被当成相对路径解析到 classpath 别处去。
     * 白名单是这条路上唯一需要的防线，也让"到底有哪些默认图"变成可枚举的事实。
     */
    public static final List<String> DEFAULT_FILE_NAMES = List.of(
            SCENARIO_COVER_FILE,
            WORLDVIEW_COVER_FILE,
            "portrait-human-male.png",
            "portrait-human-female.png",
            "portrait-elf-male.png",
            "portrait-elf-female.png",
            "portrait-dwarf-male.png",
            "portrait-dwarf-female.png",
            PORTRAIT_GENERIC_FILE,
            // 鬼魂立绘（契约 §75.1）：白名单从 18 张变 19 张。漏加这一步的表现与其它默认图一样——
            // 桌面上那张鬼魂图是碎图（读端点对它回 404），而 `/board` 响应里的 URL 完全正确。
            PORTRAIT_GHOST_FILE,
            // 残血立绘（D165 / 契约 §135）：漏加＝桌面上那张图是碎图，同 ghost 的失败形态。
            PORTRAIT_LOW_FILE,
            // 技能默认图标。加进白名单这一步**不能忘**——忘了的表现是「技能列表全是碎图」，
            // 因为读端点会对它回 404，而技能行本身、库里的数据、接口响应全都是对的。
            SKILL_ICON_FILE,
            // 天赋 / 物品默认图标（默认素材通用规则 §25 R2）：同一处失败形态——漏一个名字就是一行碎图。
            TALENT_ICON_FILE,
            ITEM_ICON_FILE,
            ITEM_WEAPON_ICON_FILE,
            ITEM_ARMOR_ICON_FILE,
            ITEM_BACKPACK_ICON_FILE,
            ITEM_CONSUMABLE_ICON_FILE,
            ITEM_MATERIAL_ICON_FILE,
            ITEM_CURRENCY_ICON_FILE,
            // 地图格类型底图（D158 / 批次 134 八张 + 2026-12-18 SNOW 雪地第九张）。漏一个的表现与其它默认图一样——
            // 读端点对它回 404、地图上那一格是碎图，而接口响应里的 URL 完全正确。
            CELL_GRASS_FILE,
            CELL_SOIL_FILE,
            CELL_STONE_FILE,
            CELL_WOOD_FILE,
            CELL_SWAMP_FILE,
            CELL_WATER_FILE,
            CELL_RUINS_FILE,
            CELL_OBSTACLE_FILE,
            CELL_SNOW_FILE);

    /**
     * 物品类型码值 → 默认图标文件名（默认素材通用规则 §25 R3 的选图规则）。
     *
     * 键是字典 {@code ITEM_TYPE} 的码值（真源在 `tools/schema/seeds/dict.json`），
     * 七个码值一个不少；查不到（`OTHER` / 空 / 历史上没有的码值）由
     * {@link #itemIconFile} 统一落到 {@link #ITEM_ICON_FILE}。
     *
     * 为什么这么写而不是 `switch`：一一对应的表比分支语句更能一眼看出"哪七个码值"、
     * 以及"有没有漏"。也刻意不 import `ItemTypes`——那会把 asset 包反向拖进 item 模块，
     * 而本类对"类型"只应该知道**码值字符串**这一层。
     */
    private static final Map<String, String> ITEM_ICON_FILES = Map.of(
            "WEAPON", ITEM_WEAPON_ICON_FILE,
            "ARMOR", ITEM_ARMOR_ICON_FILE,
            "BACKPACK", ITEM_BACKPACK_ICON_FILE,
            "CONSUMABLE", ITEM_CONSUMABLE_ICON_FILE,
            "MATERIAL", ITEM_MATERIAL_ICON_FILE,
            "CURRENCY", ITEM_CURRENCY_ICON_FILE,
            "OTHER", ITEM_ICON_FILE);

    /**
     * 种族名 → 文件名里的种族 key。**只有这三条**（见类注释的效力边界）。
     */
    private static final Map<String, String> RACE_KEYS = Map.of(
            "人类", "human",
            "精灵", "elf",
            "矮人", "dwarf");

    /** 性别字典 {@code M} / {@code F} / {@code U}：只有前两个能挑到立绘，`U` 与其它值走兜底。 */
    private static final String GENDER_MALE = "M";
    private static final String GENDER_FEMALE = "F";

    private DefaultAssets() {
    }

    /** 默认剧本封面的生效 URL。 */
    public static String defaultScenarioCoverUrl() {
        return DEFAULTS_PREFIX + SCENARIO_COVER_FILE;
    }

    /** 默认世界观封面的生效 URL。 */
    public static String defaultWorldviewCoverUrl() {
        return DEFAULTS_PREFIX + WORLDVIEW_COVER_FILE;
    }

    /** 默认兜底立绘的生效 URL。 */
    public static String defaultPortraitUrl() {
        return DEFAULTS_PREFIX + PORTRAIT_GENERIC_FILE;
    }

    /**
     * **鬼魂立绘**的生效 URL（契约 §75.1 / 业务规则 §32 R1）。
     *
     * 调用方只有一个：`CampaignBoardService#charactersOf` 在**生效生命值 ≤ 0** 时用它替换
     * 普通立绘的生效值。判定在那边做（生命值从 `CampaignSnapshotReader` 的生效卡面读），
     * 本方法只做「文件名 → URL」这一件纯换算，不碰数据库、不看生命值：
     * 默认图的解析规则都在这个类里，但「什么时候用哪张图」是读侧的业务判定。
     */
    public static String ghostPortraitUrl() {
        return DEFAULTS_PREFIX + PORTRAIT_GHOST_FILE;
    }

    /**
     * 默认**残血**立绘（D165 / 契约 §135）：生命值低于上限 20% 时展示的那一张。
     *
     * <p>与鬼魂立绘同一类规则：只有一张通用图，不按种族 / 性别挑；
     * 「什么时候用它」在 {@code CharacterPortraits} 一处判定，本方法只做文件名换算。
     */
    public static String lowPortraitUrl() {
        return DEFAULTS_PREFIX + PORTRAIT_LOW_FILE;
    }

    /**
     * 默认**死亡**立绘（D165 / 契约 §135）：生命值归零时展示。
     *
     * <p>沿用既有的鬼魂图（契约 §75.1）：0 血 = 鬼魂态，语义一致；
     * 这样「死亡」不新增第二张默认图，也避免两张图表达同一件事。
     */
    public static String deadPortraitUrl() {
        return ghostPortraitUrl();
    }

    /** 默认技能图标的生效 URL（默认素材通用规则 §25 R2 / R3）。 */
    public static String defaultSkillIconUrl() {
        return DEFAULTS_PREFIX + SKILL_ICON_FILE;
    }

    /**
     * 剧本封面的**生效值**：自定义非空白就用它，否则用默认封面（默认素材通用规则 §25 R3）。
     *
     * 空白（而不是只有 `null`）也算"没填"：前端表单清空后提交的是空串，
     * 把它当自定义值会让浏览器去请求一个空 URL（等于碎图）。
     */
    public static String scenarioCoverUrl(String customUrl) {
        return hasText(customUrl) ? customUrl : defaultScenarioCoverUrl();
    }

    /** 世界观封面的**生效值**，口径同 {@link #scenarioCoverUrl}。 */
    public static String worldviewCoverUrl(String customUrl) {
        return hasText(customUrl) ? customUrl : defaultWorldviewCoverUrl();
    }

    /**
     * 立绘的**生效值**（默认素材通用规则 §25 R3；按「种族 + 性别」选图的特殊规则见业务规则 §22.2）：
     *
     * <ol>
     *   <li>自定义值非空白 → 用它；</li>
     *   <li>性别不是 {@code M} / {@code F} → 兜底图（`U`、空、历史脏值都走这条）；</li>
     *   <li>种族名落在三条映射里 → `portrait-{raceKey}-{male|female}.png`；</li>
     *   <li>否则 → 兜底图。</li>
     * </ol>
     *
     * `raceName` 要的是**种族名**而不是 `raceId`：文件名按名字挑图，而 `raceId` 是随机 32 位，
     * 拿它拼出来的路径永远命中不了任何一张图。调用方负责把 `raceName` 查出来传进来
     * （本类不碰数据库，见类注释）。
     */
    public static String portraitUrl(String raceName, String gender, String customUrl) {
        if (hasText(customUrl)) {
            return customUrl;
        }
        String suffix = portraitGenderSuffix(gender);
        if (suffix == null) {
            return defaultPortraitUrl();
        }
        String raceKey = raceName == null ? null : RACE_KEYS.get(raceName.trim());
        if (raceKey == null) {
            return defaultPortraitUrl();
        }
        return DEFAULTS_PREFIX + "portrait-" + raceKey + "-" + suffix + ".png";
    }

    /** 该剧本是否**没有**自定义封面（`true` = 用的是默认图）。 */
    public static boolean isDefaultScenarioCover(String customUrl) {
        return !hasText(customUrl);
    }

    /** 该世界观是否**没有**自定义封面。 */
    public static boolean isDefaultWorldviewCover(String customUrl) {
        return !hasText(customUrl);
    }

    /** 该角色是否**没有**自定义立绘（`true` = 用的是默认立绘）。 */
    public static boolean isDefaultPortrait(String customUrl) {
        return !hasText(customUrl);
    }

    /**
     * 技能图标的**生效值**（默认素材通用规则 §25 R3）：自定义非空白就用它，否则用默认技能图标。
     *
     * 空白也算"没填"的理由与 {@link #scenarioCoverUrl} 一字不差：技能表单里把图标撤掉之后
     * 提交的是空串，把它当自定义值会让 `<img>` 去请求一个空 URL——列表页上就是一行碎图，
     * 而不是"回到默认图标"。
     */
    public static String skillIconUrl(String customUrl) {
        return hasText(customUrl) ? customUrl : defaultSkillIconUrl();
    }

    /** 该技能是否**没有**自定义图标（`true` = 用的是默认技能图标；§25 R4 的布尔来源）。 */
    public static boolean isDefaultSkillIcon(String customUrl) {
        return !hasText(customUrl);
    }

    /** 默认天赋图标的生效 URL（默认素材通用规则 §25 R2 / R3）。 */
    public static String defaultTalentIconUrl() {
        return DEFAULTS_PREFIX + TALENT_ICON_FILE;
    }

    /**
     * 天赋图标的**生效值**（默认素材通用规则 §25 R3）：自定义非空白就用它，否则用默认天赋图标。
     *
     * 空白也算"没填"的理由与 {@link #skillIconUrl} 一字不差：表单里把图标撤掉之后提交的是空串。
     * 天赋没有类型列（批次 116 已删）：默认天赋图标只有一张，不按类型分。
     */
    public static String talentIconUrl(String customUrl) {
        return hasText(customUrl) ? customUrl : defaultTalentIconUrl();
    }

    /** 该天赋是否**没有**自定义图标（`true` = 用的是默认天赋图标；§25 R4 的布尔来源）。 */
    public static boolean isDefaultTalentIcon(String customUrl) {
        return !hasText(customUrl);
    }

    /**
     * 物品类型 → 默认图标**文件名**（默认素材通用规则 §25 R3 的选图规则）。
     *
     * `itemType` 取字典 {@code ITEM_TYPE} 的码值；`null` / 空 / 未知码值一律落到通用兜底图
     * {@link #ITEM_ICON_FILE}——这是**兜底**而不是错误：码值合法性由写入口按字典判
     * （{@code ItemService}），读侧遇到历史脏值也不该抛异常、更不该给 `null`
     * （§25 R4：生效值永不为 `null`）。
     */
    public static String itemIconFile(String itemType) {
        if (itemType == null) {
            return ITEM_ICON_FILE;
        }
        return ITEM_ICON_FILES.getOrDefault(itemType.trim(), ITEM_ICON_FILE);
    }

    /** 默认物品图标的生效 URL（按物品类型挑图，见 {@link #itemIconFile}）。 */
    public static String defaultItemIconUrl(String itemType) {
        return DEFAULTS_PREFIX + itemIconFile(itemType);
    }

    /**
     * 物品图标的**生效值**（默认素材通用规则 §25 R3）：自定义非空白就用它，否则按物品类型给默认图。
     *
     * 顺序是**自定义优先**：用户挑了图就一定要显示它，与类型无关；「按类型选图」只发生在
     * 用户没填的时候。
     */
    public static String itemIconUrl(String itemType, String customUrl) {
        return hasText(customUrl) ? customUrl : defaultItemIconUrl(itemType);
    }

    /** 该物品是否**没有**自定义图标（`true` = 用的是默认物品图标；§25 R4 的布尔来源）。 */
    public static boolean isDefaultItemIcon(String customUrl) {
        return !hasText(customUrl);
    }

    /**
     * 地图格类型码值 → 默认底图文件名的**规范顺序**（= 字典 {@code MAP_CELL_TYPE} 的 sortNo 1..9）。
     *
     * 用 `LinkedHashMap` 而不是 `Map.of`：{@link #cellTypeImageUrls()} 与
     * `GET /api/assets/defaults/cell-types` 的**响应顺序就是这个顺序**，
     * 前端 / 测试按它断言不必自己排序；`Map.of` 的迭代顺序未定义，会随机漂。
     *
     * 键必须与种子里的 itemCode 逐字一致（改名 = 断图，不报错）。新增码值要一张新图：
     * 加常量 + 进白名单 + 加到这里，三处都在本类里。
     */
    private static final Map<String, String> CELL_TYPE_IMAGE_FILES = cellTypeImageFiles();

    private static Map<String, String> cellTypeImageFiles() {
        Map<String, String> byType = new java.util.LinkedHashMap<>();
        byType.put("GRASS", CELL_GRASS_FILE);
        byType.put("SOIL", CELL_SOIL_FILE);
        byType.put("STONE", CELL_STONE_FILE);
        byType.put("WOOD", CELL_WOOD_FILE);
        byType.put("SWAMP", CELL_SWAMP_FILE);
        byType.put("WATER", CELL_WATER_FILE);
        byType.put("RUINS", CELL_RUINS_FILE);
        byType.put("OBSTACLE", CELL_OBSTACLE_FILE);
        byType.put("SNOW", CELL_SNOW_FILE);
        return java.util.Collections.unmodifiableMap(byType);
    }

    /**
     * 格类型码值 → 默认底图的**生效 URL**；没有内置底图的码值返回 `null`。
     *
     * 为什么这里允许 `null`（其它默认图都保证非 null）：格类型是**管理员可扩的字典**，
     * 新增一个码值时程序里还没有对应图片，编不出一个"正确"的 URL。返回 `null` 让调用方
     * 回落到字典里那一项的 `colorValue` 纯色填充，比给一张**错误的**图（比如一律给草地）诚实。
     * 九个内置码值恒有图——它们与 {@link #DEFAULT_FILE_NAMES} 一一对应。
     */
    public static String cellTypeImageUrl(String cellType) {
        if (cellType == null) {
            return null;
        }
        String fileName = CELL_TYPE_IMAGE_FILES.get(cellType.trim());
        return fileName == null ? null : DEFAULTS_PREFIX + fileName;
    }

    /**
     * 九个格类型码值 → 默认底图 URL，**顺序 = 字典 sortNo 升序**（见 {@link #CELL_TYPE_IMAGE_FILES}）。
     *
     * 返回不可变的有序 Map：`GET /api/assets/defaults/cell-types` 直接把它放进响应 `data`，
     * 前端拿到就能按顺序渲染字典页 / 调色板，不必再取一次字典。
     */
    public static Map<String, String> cellTypeImageUrls() {
        Map<String, String> urls = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, String> entry : CELL_TYPE_IMAGE_FILES.entrySet()) {
            urls.put(entry.getKey(), DEFAULTS_PREFIX + entry.getValue());
        }
        return java.util.Collections.unmodifiableMap(urls);
    }

    /** 文件名是否在白名单里（读默认图端点的唯一判据，接口契约 §63.3）。 */
    public static boolean isKnownDefaultFile(String fileName) {
        return fileName != null && DEFAULT_FILE_NAMES.contains(fileName);
    }

    /** 性别 → 文件名后缀；不在 `{M, F}` 里返回 `null`（交给调用方走兜底）。 */
    private static String portraitGenderSuffix(String gender) {
        if (GENDER_MALE.equals(gender)) {
            return "male";
        }
        if (GENDER_FEMALE.equals(gender)) {
            return "female";
        }
        return null;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
