package com.flyfish.prd.asset;

import java.util.List;
import java.util.Map;

/**
 * **默认图的唯一解析实现**。
 *
 * 规则正本：`docs/业务规则契约.md` **§25 默认素材的通用规则**（R3「默认值不写进库，只在读侧解析」
 * 与 R4「是否默认必须可区分」）。接口落点见 `docs/接口契约.md` §63（封面 / 立绘）与 §66（技能图标）。
 *
 * 剧本封面 / 世界观封面 / 角色立绘 / 技能图标这四处读侧都只调这里，谁都不许再写第二份
 * 「空白就补默认图」的判断。这样「什么是默认图」只有一个真源：以后加一张默认图、
 * 或者改一次 URL 前缀，改的是这个类，而不是散在四个 Service 里的字符串常量。
 *
 * 技能图标是第四处（§25 明文：新增第五处同类素材照那六条做，不另立规则）：
 * 它连"空白 = 没填"这一条都照抄，因为技能表单撤掉图标之后提交的同样是空串。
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

    /**
     * 默认技能图标（默认素材通用规则 §25 R2：默认图由系统内置、不进用户目录）。
     *
     * 只有**一张**兜底图标，不按技能类型分：§25 R1 的口径是「上传或默认，二者都合法」，
     * 类型细分（主动 / 被动各一张之类）属于新的「默认图选择规则」，须另立口径——
     * 真要做，它应该是 `T_SKILL.skill_type` 字典项上的一个属性，而不是在文件名里临时拼。
     */
    public static final String SKILL_ICON_FILE = "skill-icon.png";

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
            // 技能默认图标。加进白名单这一步**不能忘**——忘了的表现是「技能列表全是碎图」，
            // 因为读端点会对它回 404，而技能行本身、库里的数据、接口响应全都是对的。
            SKILL_ICON_FILE);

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
