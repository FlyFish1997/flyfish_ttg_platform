package com.flyfish.prd.mcp;

import com.flyfish.prd.building.BuildingDtos;
import com.flyfish.prd.building.BuildingService;
import com.flyfish.prd.character.CharacterDtos;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.dict.DictService;
import com.flyfish.prd.item.ItemService;
import com.flyfish.prd.map.MapDtos;
import com.flyfish.prd.map.MapService;
import com.flyfish.prd.profession.ProfessionService;
import com.flyfish.prd.race.RaceService;
import com.flyfish.prd.scenario.ChapterService;
import com.flyfish.prd.scenario.ScenarioDtos;
import com.flyfish.prd.scenario.ScenarioService;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.shelf.BookshelfService;
import com.flyfish.prd.shelf.ShelfDtos;
import com.flyfish.prd.skill.SkillService;
import com.flyfish.prd.talent.TalentService;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

/**
 * MCP 适配层：把业务动作暴露给 AI 客户端。
 *
 * ## 这一层刻意做得很薄
 *
 * 每个工具都是**既有 Service 的一层包装**——权限判定、可见性、状态机全都不在这里重写。
 * 理由很直接：那套规则已经有几百个测试盯着，在这里再实现一遍就是第二套真源，
 * 早晚会和第一套漂移。
 *
 * ## 身份：以**调用者令牌**行事
 *
 * 工具里取身份用 {@link CurrentUser}，它读的是 Spring Security 的上下文——
 * 也就是调用方在 `/mcp` 上出示的那张令牌。所以**权限规则与 REST 接口完全一致**。
 *
 * > 这里**不引入服务账号**。用一个高权限身份代跑，就等于在业务规则旁边开了一条后门，
 * > 而这条后门正是 MCP 最容易出的问题（AI 客户端能调的东西比调用者本人能做的多）。
 *
 * ## 权限：与 REST **同源**（2026-10-11 收紧）
 *
 * MCP 与 REST 是**同一份数据的两个入口**，权限必须同源——控制器收紧了、MCP 还开着，
 * 等于同一件事两套判据，这正是本项目反复吃过的亏。所以：用户要求「玩家不能有这些权限」
 * 之后，这里的**每个工具第一行都要过 {@link #assertShopRole()}**（{@code SHOP_OR_ADMIN}）。
 *
 * 被拒时抛 {@link BizException}：MCP 会把它变成 `isError=true` 的可读错误结果，
 * **不是空列表**——空列表会让调用方以为"确实没数据"，把权限问题伪装成数据问题。
 *
 * ⚠️ **加新工具时第一行也要调 `assertShopRole()`**；将来若真有"玩家也能用"的工具，
 * 再为它单独放行，别默默把这条判定去掉。
 *
 * ## 只读
 *
 * 这一批**只暴露只读工具**。写操作（建剧本、发布、上架、转让）没有暴露——
 * 理由见 `docs/MCP适配层.md`：其中「转让」是不可逆的，「发布」会改变对外可见性，
 * 该不该让 AI 直接调是产品判断，不是技术问题。
 */
@Component
public class McpTools {

    private final ScenarioService scenarioService;
    private final ChapterService chapterService;
    private final BookshelfService bookshelfService;
    private final MapService mapService;
    private final BuildingService buildingService;
    private final CharacterService characterService;
    private final ItemService itemService;
    private final SkillService skillService;
    private final TalentService talentService;
    private final RaceService raceService;
    private final ProfessionService professionService;
    private final DictService dictService;
    private final ObjectMapper objectMapper;

    public McpTools(ScenarioService scenarioService,
                    ChapterService chapterService,
                    BookshelfService bookshelfService,
                    MapService mapService,
                    BuildingService buildingService,
                    CharacterService characterService,
                    ItemService itemService,
                    SkillService skillService,
                    TalentService talentService,
                    RaceService raceService,
                    ProfessionService professionService,
                    DictService dictService,
                    ObjectMapper objectMapper) {
        this.scenarioService = scenarioService;
        this.chapterService = chapterService;
        this.bookshelfService = bookshelfService;
        this.mapService = mapService;
        this.buildingService = buildingService;
        this.characterService = characterService;
        this.itemService = itemService;
        this.skillService = skillService;
        this.talentService = talentService;
        this.raceService = raceService;
        this.professionService = professionService;
        this.dictService = dictService;
        this.objectMapper = objectMapper;
    }

    // ---------- 身份自检 ----------

    /**
     * 「我是谁」：告诉客户端这枚令牌属于哪个账号。
     *
     * ## 为什么需要它
     *
     * OAuth 授权流程里，身份由**浏览器里登录的账号**决定，客户端自己看不见
     * （MCP 协议没有「选择店家」这一步）。没有这个工具时，客户端只能从
     * `list_my_*` 返回的内容反推身份，容易把「当前授权账号」报错。
     *
     * 建议客户端**连接后先调一次**，把 `nickname` / `userType` 显示给用户确认，
     * 尤其在同一台机器上轮流给多个店家授权时（令牌会互相覆盖）。
     *
     * 只回三个字段，不回登录名与令牌：登录名属于账号凭据，MCP 侧没有理由外带。
     */
    @McpTool(name = "whoami",
            description = "返回当前令牌所属账号：userId / nickname / userType。不需要参数。"
                    + "建议客户端连接后先调一次，确认这张令牌代表哪个账号（授权身份由浏览器登录的账号决定）。"
                    + "仅店家/管理员可用（玩家令牌会返回 40300）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String whoami() {
        assertShopRole();
        return toJson(Map.of(
                "userId", CurrentUser.id(),
                "nickname", CurrentUser.nickname(),
                "userType", CurrentUser.type()));
    }

    @McpTool(name = "list_my_scenarios",
            description = "列出**当前身份创建**的剧本，含状态（DRAFT/PUBLISHED/ARCHIVED）。不需要参数。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listMyScenarios() {
        assertShopRole();
        List<ScenarioDtos.ScenarioView> views = scenarioService.listMine(CurrentUser.id()).stream()
                .map(ScenarioDtos.ScenarioView::of)
                .toList();
        return toJson(views);
    }

    @McpTool(name = "list_scenario_chapters",
            description = "列出某个剧本下的章节（**不含正文**，只有序号、名称、状态与字数）。"
                    + "仅店家/管理员可用；可见性规则与接口一致：拥有者看得到全部，其他人只看得到已发布的。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listScenarioChapters(
            @McpToolParam(description = "剧本ID", required = true) String scenarioId) {
        assertShopRole();
        List<ScenarioDtos.ChapterSummary> chapters =
                chapterService.listVisibleByScenario(scenarioId, CurrentUser.id()).stream()
                        .map(ScenarioDtos.ChapterSummary::of)
                        .toList();
        return toJson(chapters);
    }

    @McpTool(name = "list_shelvable_scenarios",
            description = "列出**我能上架的剧本** = 自己创作的 ∪ 别人分享给我的（只含已发布的）。"
                    + "这是店家视角，仅店家/管理员可用。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listShelvableScenarios() {
        assertShopRole();
        List<ShelfDtos.ShelvableScenarioView> views = bookshelfService.listShelvable(CurrentUser.id());
        return toJson(views);
    }

    // ---------- 发现类：建内容所需的 id 从哪来 ----------

    /*
     * 这一组解决的是「AI 客户端想建东西，但不知道 `chapterId` / `raceId` / `professionId` 是什么」。
     * 没有它们，`mcp` 就只能建那些字段自足的实体；有了它们，调用方可以先用只读工具把 id 捞出来。
     *
     * 每个都只是既有 Service 读口的包装——**可见性（谁看得到谁的）一律由 Service 决定**，
     * 这里不重写。所以「我名下」的三个（地图 / 建筑 / NPC 卡）直接以 `CurrentUser.id()` 作过滤条件，
     * 而定义类（物品 / 技能 / 天赋 / 种族 / 职业 / 字典）把调用者身份交给 Service 去算可见范围。
     */

    @McpTool(name = "list_my_maps",
            description = "列出**我名下章节**的地图元信息（不含格子）：mapId / chapterId / 尺寸 / 状态。"
                    + "不需要参数。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listMyMaps() {
        assertShopRole();
        List<MapDtos.MapView> views = mapService.listMine(CurrentUser.id()).stream()
                .map(MapDtos.MapView::of)
                .toList();
        return toJson(views);
    }

    @McpTool(name = "list_my_buildings",
            description = "列出**我创建的、未删除**的建筑元信息（不含形状）：buildingId / 名称 / 状态。"
                    + "不需要参数。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listMyBuildings() {
        assertShopRole();
        List<BuildingDtos.BuildingView> views = buildingService.listMine(CurrentUser.id()).stream()
                .map(BuildingDtos.BuildingView::of)
                .toList();
        return toJson(views);
    }

    @McpTool(name = "list_my_npc_characters",
            description = "列出**我名下的 NPC 线角色卡**（含 NPC 与固定物建筑模板，玩家角色不在内）：characterId / 名称 / 等级等。"
                    + "不需要参数。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listMyNpcCharacters() {
        assertShopRole();
        List<CharacterDtos.NpcCharacterView> views = characterService.listMine(CurrentUser.id()).stream()
                .map(characterService::viewOf)
                .toList();
        return toJson(views);
    }

    @McpTool(name = "list_items",
            description = "列出物品定义（含 effects / buffs），用于拿到 itemId。默认只出启用项；"
                    + "status 传 DISABLED 是店家/管理员能力（玩家传会被拒，不是静默忽略）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listItems(
            @McpToolParam(description = "物品类型码（取字典 ITEM_TYPE）；不传则不过滤",
                    required = false) String itemType,
            @McpToolParam(description = "状态：ENABLED / DISABLED；不传默认只出启用项",
                    required = false) String status) {
        assertShopRole();
        return toJson(itemService.list(itemType, status, CurrentUser.isShop()));
    }

    @McpTool(name = "list_skills",
            description = "列出技能定义（含 effects / buffs），用于拿到 skillId。可见范围按组过滤，由服务端判定；"
                    + "status 传 DISABLED 是店家/管理员能力。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listSkills(
            @McpToolParam(description = "状态：ENABLED / DISABLED；不传默认只出启用项",
                    required = false) String status) {
        assertShopRole();
        return toJson(skillService.list(status, CurrentUser.id(), isAdmin()));
    }

    @McpTool(name = "list_talents",
            description = "列出天赋定义（含 effects），用于拿到 talentId。可见范围按组过滤，由服务端判定；"
                    + "status 传 DISABLED 是店家/管理员能力。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listTalents(
            @McpToolParam(description = "状态：ENABLED / DISABLED；不传默认只出启用项",
                    required = false) String status) {
        assertShopRole();
        return toJson(talentService.list(status, CurrentUser.id(), isAdmin()));
    }

    @McpTool(name = "list_races",
            description = "列出种族定义，用于拿到 raceId（建 NPC 卡时要用）。默认只出启用项；"
                    + "status 传 DISABLED 仅管理员可用。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listRaces(
            @McpToolParam(description = "状态：ENABLED / DISABLED；不传默认只出启用项",
                    required = false) String status) {
        assertShopRole();
        return toJson(raceService.list(status, isAdmin()));
    }

    @McpTool(name = "list_professions",
            description = "列出职业定义，用于拿到 professionId（建 NPC 卡时要用）。默认只出启用项；"
                    + "status 传 DISABLED 仅管理员可用。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listProfessions(
            @McpToolParam(description = "状态：ENABLED / DISABLED；不传默认只出启用项",
                    required = false) String status) {
        assertShopRole();
        return toJson(professionService.list(status, isAdmin()));
    }

    @McpTool(name = "list_dicts",
            description = "列出字典码值。不传 dictType 时返回**全部字典类型分组**；传了就返回该类型的码值数组"
                    + "（类型不存在返回空数组，不是错误）。用于查 ITEM_TYPE / USER_TYPE 等取值。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listDicts(
            @McpToolParam(description = "字典类型码（如 ITEM_TYPE）；不传则返回全部类型分组",
                    required = false) String dictType) {
        assertShopRole();
        String type = dictType == null || dictType.isBlank() ? null : dictType.trim();
        if (type == null) {
            return toJson(dictService.listGrouped());
        }
        return toJson(dictService.listByType(type));
    }

    /** 是否管理员：照抄 {@code ItemController#isAdmin}——只有它决定「管理员放行」这一支。 */
    private static boolean isAdmin() {
        return Roles.ADMIN.equals(CurrentUser.type());
    }

    /**
     * **MCP 的权限闸门**：这三个工具读的都是店家专属数据，所以与 REST 的
     * {@code @PreAuthorize(Roles.SHOP_OR_ADMIN)} 一一对应。
     *
     * 角色取自 {@link CurrentUser#isShop()}——就是调用者在 `/mcp` 上出示的那张令牌，
     * **没有另造一套鉴权上下文**。「管理员算店家」这条口径（跨表决策 24）也在 `isShop()` 里，
     * 所以这里不会漏掉管理员。
     *
     * 抛业务异常而不是返回空列表：MCP 会把它变成 `isError=true` + 这句可读文本；
     * 文案里带上错误码，调用方（或 AI）能直接查到 40300 的含义，和 REST 的响应对得上。
     */
    private void assertShopRole() {
        if (!CurrentUser.isShop()) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "没有权限（" + ErrorCode.FORBIDDEN.code() + "）：MCP 工具与 REST 同源，"
                            + "只对店家/管理员开放");
        }
    }

    private String toJson(Object value) {
        return objectMapper.writeValueAsString(value);
    }
}
