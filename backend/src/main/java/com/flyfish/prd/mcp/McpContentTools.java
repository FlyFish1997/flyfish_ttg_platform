package com.flyfish.prd.mcp;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.scenario.ChapterService;
import com.flyfish.prd.scenario.ContentTransferService;
import com.flyfish.prd.scenario.ScenarioDtos;
import com.flyfish.prd.scenario.ScenarioService;
import com.flyfish.prd.scenario.forbidden.ScenarioForbiddenDtos;
import com.flyfish.prd.scenario.forbidden.ScenarioForbiddenService;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.shelf.BookshelfService;
import com.flyfish.prd.shelf.ScenarioShareService;
import com.flyfish.prd.shelf.ShelfDtos;
import com.flyfish.prd.shelf.ShelfStatuses;
import com.flyfish.prd.worldview.ScenarioWorldviewService;
import com.flyfish.prd.worldview.WorldviewDtos;
import com.flyfish.prd.worldview.WorldviewService;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

/**
 * MCP 适配层：**内容创作域**工具（45 个）——剧本 / 独立章节与章节 / 世界观 / 书架与上架 / 分享 / 禁用清单。
 *
 * ## 这一层同样刻意做得很薄
 *
 * 每个工具都是既有 Service 的一层包装，调用方式与 {@code ScenarioController} /
 * {@code ChapterController} / {@code WorldviewController} / {@code ScenarioWorldviewController} /
 * {@code ScenarioForbiddenController} / {@code ScenarioShareController} /
 * {@code BookshelfController} 一一对应：**权限判定、可见性、归属、状态机全都不在这里重写**，
 * 只做 Controller 同款的调用与 DTO 视图映射。在这里再实现一遍就是第二套真源，早晚漂移。
 *
 * ## 身份与权限：与 REST 同源
 *
 * - 每个工具**第一行**都调 {@link #assertShopRole()}，与 {@link McpTools} 用的是同一句判据与同一段文案。
 * - 身份一律取 {@link CurrentUser#id()}，**请求体里没有 `creatorId` / `ownerId` / `status`**
 *   （见 {@link McpContentInputs}）；归属与状态由 Service 判定。
 * - 本域这批不需要「管理员放行」布尔（如技能 / 天赋列表那种），所以没有 `isAdmin()` 调用。
 *
 * ## 异常：一律往外抛
 *
 * 这里**没有一处 try/catch**。{@link BizException}（`40300` / `40302` / `40400` …）直接冒到 MCP 层，
 * 由它转成 `isError=true` 的可读结果——MCP 层没有绕开业务校验。
 *
 * ## 返回：既有 View 的 JSON 字符串
 *
 * 每个工具返回既有出参（`ScenarioView` / `ChapterView` / `ChapterSummary` / `WorldviewView` /
 * `WorldviewShareView` / `ScenarioWorldviewView` / `ForbiddenView` / `ForbiddenEntryView` /
 * `ShareView` / `SharedToMeView` / `BookshelfView` / `BookshelfDetailView` / `ShelfItemView`）
 * 序列化后的字符串，与 REST 响应的 `data` 同形。MCP 层不定义新的响应形状。
 *
 * ## 标注：按 Service 的真实语义写
 *
 * - 只读（`list_*` / `get_*`）：`readOnlyHint=true, destructiveHint=false, idempotentHint=true`；
 * - 纯新增（`create_worldview` / `create_standalone_chapter` / `create_bookshelf`）：
 *   `readOnlyHint=false, destructiveHint=false, idempotentHint=false`（建两次就是两条）；
 * - 修改 / 状态变更 / 分享 / 转让 / 撤回：`readOnlyHint=false, destructiveHint=true`；
 *   `idempotentHint` 按 Service 文档如实写——文档明确「幂等 / 同值不写库」的（如世界观启停、
 *   授权、撤回，剧本挂载世界观）标 `true`；要求特定前置状态、重复调用会被拒的状态流转
 *   （发布 / 撤回发布 / 归档 / 解除归档 / 挂载 / 摘除 / 转让）标 `false`。
 */
@Component
public class McpContentTools {

    private final ScenarioService scenarioService;
    private final ChapterService chapterService;
    private final ContentTransferService transferService;
    private final ScenarioWorldviewService scenarioWorldviewService;
    private final ScenarioForbiddenService forbiddenService;
    private final ScenarioShareService shareService;
    private final WorldviewService worldviewService;
    private final BookshelfService bookshelfService;
    private final ObjectMapper objectMapper;

    public McpContentTools(ScenarioService scenarioService,
                           ChapterService chapterService,
                           ContentTransferService transferService,
                           ScenarioWorldviewService scenarioWorldviewService,
                           ScenarioForbiddenService forbiddenService,
                           ScenarioShareService shareService,
                           WorldviewService worldviewService,
                           BookshelfService bookshelfService,
                           ObjectMapper objectMapper) {
        this.scenarioService = scenarioService;
        this.chapterService = chapterService;
        this.transferService = transferService;
        this.scenarioWorldviewService = scenarioWorldviewService;
        this.forbiddenService = forbiddenService;
        this.shareService = shareService;
        this.worldviewService = worldviewService;
        this.bookshelfService = bookshelfService;
        this.objectMapper = objectMapper;
    }

    // ---------- 剧本 ----------

    @McpTool(name = "get_scenario",
            description = "读取一个剧本的详情（含生效封面 coverUrl 与 coverIsDefault、挂载的世界观、状态等）。"
                    + "可见性由服务端判定：拥有者看得到全部，其他人只看得到已发布的，看不到时按剧本不存在处理。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getScenario(
            @McpToolParam(description = "剧本ID（必填）", required = true) String scenarioId) {
        assertShopRole();
        ScenarioDtos.ScenarioView view = ScenarioDtos.ScenarioView.of(
                scenarioService.requireVisibleBy(scenarioId, CurrentUser.id()));
        return toJson(view);
    }

    @McpTool(name = "update_scenario",
            description = "部分更新自己创建的剧本：只改传入的字段，null / 不传 = 该字段不变；"
                    + "scenarioSummary 传空串 = 清空简介；coverUrl 传空串 = 清空自定义封面、回到默认封面"
                    + "（null / 不传 = 不改封面）；空白名称会被服务层忽略（不改名）。"
                    + "只有剧本创建者可改。返回更新后的剧本视图。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String updateScenario(
            @McpToolParam(description = "剧本部分更新内容（一个对象）：scenarioId 必填；"
                    + "scenarioName / scenarioSummary / coverUrl 可选（null / 不传 = 不改）", required = true)
            McpContentInputs.UpdateScenarioInput input) {
        assertShopRole();
        ScenarioDtos.ScenarioView view = ScenarioDtos.ScenarioView.of(scenarioService.update(
                input.scenarioId(), CurrentUser.id(),
                input.scenarioName(), input.scenarioSummary(), input.coverUrl()));
        return toJson(view);
    }

    @McpTool(name = "publish_scenario",
            description = "发布剧本（草稿 → 已发布）：要求当前是草稿，且该剧本下所有章节均已发布"
                    + "（零章节视为通过）；首次发布时会同步固化世界观快照。只有剧本创建者可发布。"
                    + "重复发布第二次会因当前状态不是草稿而被拒。返回发布后的剧本视图。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String publishScenario(
            @McpToolParam(description = "剧本ID（必填，必须是当前身份创建的剧本）", required = true)
            String scenarioId) {
        assertShopRole();
        ScenarioDtos.ScenarioView view = ScenarioDtos.ScenarioView.of(
                scenarioService.publish(scenarioId, CurrentUser.id()));
        return toJson(view);
    }

    @McpTool(name = "unpublish_scenario",
            description = "撤回剧本（已发布 → 草稿，状态可回退）。只有剧本创建者可操作，"
                    + "当前不是已发布状态会报状态流转错误。返回撤回后的剧本视图。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String unpublishScenario(
            @McpToolParam(description = "剧本ID（必填，必须是当前身份创建的剧本）", required = true)
            String scenarioId) {
        assertShopRole();
        ScenarioDtos.ScenarioView view = ScenarioDtos.ScenarioView.of(
                scenarioService.unpublish(scenarioId, CurrentUser.id()));
        return toJson(view);
    }

    @McpTool(name = "archive_scenario",
            description = "归档剧本（已发布 → 已归档）。只有剧本创建者可操作，"
                    + "当前不是已发布状态会报状态流转错误。返回归档后的剧本视图。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String archiveScenario(
            @McpToolParam(description = "剧本ID（必填，必须是当前身份创建的剧本）", required = true)
            String scenarioId) {
        assertShopRole();
        ScenarioDtos.ScenarioView view = ScenarioDtos.ScenarioView.of(
                scenarioService.archive(scenarioId, CurrentUser.id()));
        return toJson(view);
    }

    @McpTool(name = "unarchive_scenario",
            description = "恢复已归档的剧本（已归档 → 已发布），不重拍世界观快照。只有剧本创建者可操作，"
                    + "当前不是已归档状态会报状态流转错误。返回恢复后的剧本视图。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String unarchiveScenario(
            @McpToolParam(description = "剧本ID（必填，必须是当前身份创建的剧本）", required = true)
            String scenarioId) {
        assertShopRole();
        ScenarioDtos.ScenarioView view = ScenarioDtos.ScenarioView.of(
                scenarioService.unarchive(scenarioId, CurrentUser.id()));
        return toJson(view);
    }

    @McpTool(name = "transfer_scenario",
            description = "把自己的剧本转让给另一个店家（即刻生效，不需要对方接受）：只有已发布的剧本能转让，"
                    + "接收方必须是店家账号；章节与世界观挂载关系一并跟随，旧分享作废，"
                    + "除新作者外其他店家书架上的该剧本会自动下架。转让不可撤销，"
                    + "且转让后原作者不再是拥有者（重复调用会被拒）。返回转让后的剧本视图。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String transferScenario(
            @McpToolParam(description = "剧本ID（必填，必须是当前身份创建的已发布剧本）", required = true)
            String scenarioId,
            @McpToolParam(description = "接收方用户ID（必填，必须是店家账号，不能是自己）", required = true)
            String toUserId) {
        assertShopRole();
        ScenarioDtos.ScenarioView view = ScenarioDtos.ScenarioView.of(
                transferService.transferScenario(scenarioId, CurrentUser.id(), toUserId));
        return toJson(view);
    }

    @McpTool(name = "set_scenario_worldview",
            description = "给剧本挂载 / 换挂 / 解挂世界观（只有剧本作者可操作）。worldviewId 传 id = 挂载或换挂"
                    + "（要求世界观存在、处于启用状态、且当前身份是其创建者或有效被授权者）；"
                    + "worldviewId 传 null 或不传 = 解挂。已存在世界观快照（已冻结）的剧本不可变更（40940）；"
                    + "同值重复提交幂等（200 且不写库）。返回更新后的剧本视图（worldviewId 在视图里）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String setScenarioWorldview(
            @McpToolParam(description = "剧本ID（必填，必须是当前身份创建的剧本）", required = true)
            String scenarioId,
            @McpToolParam(description = "要挂载的世界观ID（可选）；传 id = 挂载 / 换挂；"
                    + "null 或不传 = 解挂。可先用 list_attachable_worldviews 拿到可挂载的 id",
                    required = false) String worldviewId) {
        assertShopRole();
        ScenarioDtos.ScenarioView view = ScenarioDtos.ScenarioView.of(
                scenarioWorldviewService.setWorldview(scenarioId, CurrentUser.id(), worldviewId));
        return toJson(view);
    }

    @McpTool(name = "get_scenario_worldview",
            description = "读取剧本当前挂载的世界观视图。source 三态：NONE 未挂载 / LIVE 实时读世界观 / "
                    + "SNAPSHOT 读首次发布时固化的世界观快照。能看该剧本的人即可读。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getScenarioWorldview(
            @McpToolParam(description = "剧本ID（必填）", required = true) String scenarioId) {
        assertShopRole();
        WorldviewDtos.ScenarioWorldviewView view =
                scenarioWorldviewService.get(scenarioId, CurrentUser.id());
        return toJson(view);
    }

    // ---------- 剧本禁用清单 ----------

    @McpTool(name = "get_scenario_forbidden",
            description = "读取剧本的禁用清单：天赋 / 技能 / 物品三份，每条带定义视图（targetId / targetName 等）。"
                    + "只有剧本创建者能读（管理员不特殊）。返回 ForbiddenView。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getScenarioForbidden(
            @McpToolParam(description = "剧本ID（必填，必须是当前身份创建的剧本）", required = true)
            String scenarioId) {
        assertShopRole();
        ScenarioForbiddenDtos.ForbiddenView view =
                forbiddenService.view(scenarioId, CurrentUser.id());
        return toJson(view);
    }

    @McpTool(name = "list_scenario_forbidden_candidates",
            description = "列出某个剧本禁用清单的候选定义（用于拿到要加入清单的 targetId）：按 forbiddenType 过滤、"
                    + "只返回启用中的定义，并已按该剧本的候选范围过滤。forbiddenType 必填，"
                    + "取字典 FORBIDDEN_TYPE（TALENT / SKILL / ITEM）；非法取值由服务端报 40000。"
                    + "只有剧本创建者可读。返回 ForbiddenEntryView 数组。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listScenarioForbiddenCandidates(
            @McpToolParam(description = "剧本ID（必填，必须是当前身份创建的剧本）", required = true)
            String scenarioId,
            @McpToolParam(description = "禁用类型（必填，取字典 FORBIDDEN_TYPE）：TALENT / SKILL / ITEM",
                    required = true) String forbiddenType) {
        assertShopRole();
        List<ScenarioForbiddenDtos.ForbiddenEntryView> views =
                forbiddenService.candidates(scenarioId, forbiddenType, CurrentUser.id());
        return toJson(views);
    }

    @McpTool(name = "save_scenario_forbidden",
            description = "整体替换剧本的禁用清单：传入的三份列表就是该剧本最终应禁用的全部内容（不是增量），"
                    + "不在列表里的旧条目会被移除。三个列表均必填，清空某一列必须显式传 []"
                    + "（防漏传误清空；服务层对 null 与 [] 同按清空处理，所以 schema 层要求三列必填）。"
                    + "服务端逐项校验 id 非空 / 不重复、定义存在且处于候选范围。"
                    + "同一请求重复提交读回的目标集合一致（幂等，行 id 会变）。"
                    + "返回替换后的 ForbiddenView。只有剧本创建者可写。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String saveScenarioForbidden(
            @McpToolParam(description = "禁用清单整体替换内容（一个对象）：scenarioId、talentIds、skillIds、"
                    + "itemIds 均必填（清空某列传 []）", required = true)
            McpContentInputs.SaveScenarioForbiddenInput input) {
        assertShopRole();
        ScenarioForbiddenDtos.SaveForbiddenRequest request = new ScenarioForbiddenDtos.SaveForbiddenRequest(
                input.talentIds(), input.skillIds(), input.itemIds());
        ScenarioForbiddenDtos.ForbiddenView view =
                forbiddenService.replace(input.scenarioId(), CurrentUser.id(), request);
        return toJson(view);
    }

    // ---------- 剧本分享 ----------

    @McpTool(name = "list_scenario_shares",
            description = "列出某个剧本的分享记录（含已撤回的记录），只有剧本当前作者能看。"
                    + "返回 ShareView 数组。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listScenarioShares(
            @McpToolParam(description = "剧本ID（必填，必须是当前身份创建的剧本）", required = true)
            String scenarioId) {
        assertShopRole();
        List<ShelfDtos.ShareView> views = shareService.listByScenario(scenarioId, CurrentUser.id())
                .stream()
                .map(ShelfDtos.ShareView::of)
                .toList();
        return toJson(views);
    }

    @McpTool(name = "share_scenario",
            description = "把剧本分享给另一个店家（单向授权、即刻生效，不需要对方同意）。只有剧本当前作者可发起；"
                    + "目标必须是店家账号且不能是自己。重复分享给同一人会复用同一条记录并恢复为 ACTIVE（幂等）。"
                    + "返回分享记录视图 ShareView（含 shareId，撤回时要用）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String shareScenario(
            @McpToolParam(description = "剧本ID（必填，必须是当前身份创建的剧本）", required = true)
            String scenarioId,
            @McpToolParam(description = "被分享的店家用户ID（必填，必须是店家账号，不能是自己）", required = true)
            String toUserId) {
        assertShopRole();
        ShelfDtos.ShareView view = ShelfDtos.ShareView.of(
                shareService.share(scenarioId, CurrentUser.id(), toUserId));
        return toJson(view);
    }

    @McpTool(name = "revoke_scenario_share",
            description = "撤回剧本的一条分享（只有剧本当前作者能撤回）。同一事务内会把接收方所有书架上"
                    + "该剧本的已上架条目自动下架。shareId 必须属于该剧本，否则按分享不存在处理。"
                    + "重复撤回同一 shareId 仍返回 REVOKED 记录（幂等）。返回撤回后的分享记录视图 ShareView。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String revokeScenarioShare(
            @McpToolParam(description = "剧本ID（必填，必须是当前身份创建的剧本）", required = true)
            String scenarioId,
            @McpToolParam(description = "分享记录ID（必填，来自 list_scenario_shares / share_scenario，"
                    + "且必须属于该剧本）", required = true) String shareId) {
        assertShopRole();
        ShelfDtos.ShareView view = ShelfDtos.ShareView.of(
                shareService.revoke(scenarioId, shareId, CurrentUser.id()));
        return toJson(view);
    }

    @McpTool(name = "list_shares_to_me",
            description = "列出别人分享给我、且分享者仍是剧本当前作者的有效分享（含 shareId / scenarioId / "
                    + "scenarioName / fromUserId / status）。不需要参数。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listSharesToMe() {
        assertShopRole();
        List<ShelfDtos.SharedToMeView> views = shareService.listSharedToMeViews(CurrentUser.id());
        return toJson(views);
    }

    // ---------- 独立章节 / 章节 ----------

    @McpTool(name = "create_standalone_chapter",
            description = "新建一个独立章节（不挂任何剧本、没有章节序号；之后可用 attach_chapter 挂到剧本上）。"
                    + "创建者/归属由令牌决定，初始状态为草稿。返回章节视图（含 chapterId）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String createStandaloneChapter(
            @McpToolParam(description = "新独立章节内容（一个对象）：chapterName 必填；chapterContent 可选",
                    required = true)
            McpContentInputs.CreateStandaloneChapterInput input) {
        assertShopRole();
        ScenarioDtos.ChapterView view = ScenarioDtos.ChapterView.of(
                chapterService.createStandalone(CurrentUser.id(), input.chapterName(), input.chapterContent()));
        return toJson(view);
    }

    @McpTool(name = "list_my_standalone_chapters",
            description = "列出我创建的、尚未被任何剧本使用的独立章节（不含正文，只有章节序号 / 名称 / 状态 / 字数）。"
                    + "不需要参数。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listMyStandaloneChapters() {
        assertShopRole();
        List<ScenarioDtos.ChapterSummary> views = chapterService.listMyStandalone(CurrentUser.id())
                .stream()
                .map(ScenarioDtos.ChapterSummary::of)
                .toList();
        return toJson(views);
    }

    @McpTool(name = "get_chapter",
            description = "读取章节详情（含正文 chapterContent）。可见性由服务端判定：拥有者看得到全部，"
                    + "其他人只看得到已发布且所属剧本也已发布的章节，看不到时按章节不存在处理。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getChapter(
            @McpToolParam(description = "章节ID（必填）", required = true) String chapterId) {
        assertShopRole();
        ScenarioDtos.ChapterView view = ScenarioDtos.ChapterView.of(
                chapterService.requireVisibleBy(chapterId, CurrentUser.id()));
        return toJson(view);
    }

    @McpTool(name = "update_chapter",
            description = "部分更新章节：只改传入的字段，chapterName / chapterContent 为 null 或不传 = 不改；"
                    + "chapterContent 传空串 = 清空正文（最长 20000 字）；空白 chapterName 会被服务层忽略（不改名）。"
                    + "只有章节归属人可改（独立章节看创建者，已挂载章节看所属剧本创建者）。"
                    + "返回更新后的章节视图。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String updateChapter(
            @McpToolParam(description = "章节部分更新内容（一个对象）：chapterId 必填；"
                    + "chapterName / chapterContent 可选（null / 不传 = 不改）", required = true)
            McpContentInputs.UpdateChapterInput input) {
        assertShopRole();
        ScenarioDtos.ChapterView view = ScenarioDtos.ChapterView.of(chapterService.update(
                input.chapterId(), CurrentUser.id(), input.chapterName(), input.chapterContent()));
        return toJson(view);
    }

    @McpTool(name = "attach_chapter",
            description = "把独立章节挂到自己的剧本上，此时才需要 chapterNo：要求章节尚未属于任何剧本、"
                    + "目标剧本是自己的，chapterNo 为 ≥ 1 的整数且在同一剧本内唯一。"
                    + "挂载后章节归属跟随剧本创建者。返回挂载后的章节视图。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String attachChapter(
            @McpToolParam(description = "章节挂载参数（一个对象）：chapterId、scenarioId、chapterNo 均必填",
                    required = true)
            McpContentInputs.AttachChapterInput input) {
        assertShopRole();
        // 服务层入参是原始类型 int（"没填"没法表达），所以「必填」这条只能在这里拦一次。
        // 拦成 40000 而不是默认 0：默认成「第 0 章」会把缺参变成一个看起来成功的错误数据。
        if (input.chapterNo() == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "章节序号 chapterNo 必填");
        }
        ScenarioDtos.ChapterView view = ScenarioDtos.ChapterView.of(chapterService.attach(
                input.chapterId(), CurrentUser.id(), input.scenarioId(), input.chapterNo()));
        return toJson(view);
    }

    @McpTool(name = "detach_chapter",
            description = "把已挂载的章节摘下来、变回独立章节：仅所属剧本为草稿时允许（所属剧本已发布或已归档会报 40902）；"
                    + "摘除后同一剧本其余章节的序号会被重排为连续 1..n，归属人不变。"
                    + "对本来就是独立章节的章节重复摘除会被拒。返回摘除后的章节视图。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String detachChapter(
            @McpToolParam(description = "章节ID（必填，必须是当前身份拥有且已挂载到草稿剧本的章节）",
                    required = true) String chapterId) {
        assertShopRole();
        ScenarioDtos.ChapterView view = ScenarioDtos.ChapterView.of(
                chapterService.detach(chapterId, CurrentUser.id()));
        return toJson(view);
    }

    @McpTool(name = "publish_chapter",
            description = "发布章节（草稿 → 已发布）。只有章节归属人可操作，当前不是草稿会报状态流转错误"
                    + "（重复发布会被拒）。返回发布后的章节视图。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String publishChapter(
            @McpToolParam(description = "章节ID（必填，必须是当前身份拥有的章节）", required = true)
            String chapterId) {
        assertShopRole();
        ScenarioDtos.ChapterView view = ScenarioDtos.ChapterView.of(
                chapterService.publish(chapterId, CurrentUser.id()));
        return toJson(view);
    }

    @McpTool(name = "unpublish_chapter",
            description = "撤回章节（已发布 → 草稿，状态可回退）。只有章节归属人可操作，"
                    + "当前不是已发布会报状态流转错误。返回撤回后的章节视图。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String unpublishChapter(
            @McpToolParam(description = "章节ID（必填，必须是当前身份拥有的章节）", required = true)
            String chapterId) {
        assertShopRole();
        ScenarioDtos.ChapterView view = ScenarioDtos.ChapterView.of(
                chapterService.unpublish(chapterId, CurrentUser.id()));
        return toJson(view);
    }

    @McpTool(name = "transfer_chapter",
            description = "单独转让一个独立章节给另一个店家（即刻生效，不需要对方接受）：只有已发布的独立章节能转让，"
                    + "已构成剧本的章节不能单独转让（请用 transfer_scenario 转让整个剧本）；"
                    + "接收方必须是店家账号。转让不可撤销，且转让后原作者不再是拥有者（重复调用会被拒）。"
                    + "返回转让后的章节视图。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String transferChapter(
            @McpToolParam(description = "章节ID（必填，必须是当前身份拥有的已发布独立章节）", required = true)
            String chapterId,
            @McpToolParam(description = "接收方用户ID（必填，必须是店家账号，不能是自己）", required = true)
            String toUserId) {
        assertShopRole();
        ScenarioDtos.ChapterView view = ScenarioDtos.ChapterView.of(
                chapterService.transferStandalone(chapterId, CurrentUser.id(), toUserId));
        return toJson(view);
    }

    // ---------- 世界观 ----------

    @McpTool(name = "list_my_worldviews",
            description = "列出我创建的世界观（含已停用的）。返回 WorldviewView 数组。不需要参数。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listMyWorldviews() {
        assertShopRole();
        List<WorldviewDtos.WorldviewView> views = worldviewService.listMine(CurrentUser.id()).stream()
                .map(WorldviewDtos.WorldviewView::of)
                .toList();
        return toJson(views);
    }

    @McpTool(name = "list_shared_worldviews",
            description = "列出别人授权给我、且授权者仍是该世界观当前创建者的有效授权世界观（含已停用的）。"
                    + "返回 WorldviewView 数组。不需要参数。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listSharedWorldviews() {
        assertShopRole();
        List<WorldviewDtos.WorldviewView> views = worldviewService.listSharedToMe(CurrentUser.id()).stream()
                .map(WorldviewDtos.WorldviewView::of)
                .toList();
        return toJson(views);
    }

    @McpTool(name = "list_attachable_worldviews",
            description = "列出我当前可挂载到剧本的世界观候选：我创建的 ∪ 被有效授权的，且仅启用（ENABLED）；"
                    + "自己创建的在前。用于拿 worldviewId 给 set_scenario_worldview。不需要参数。"
                    + "返回 WorldviewView 数组。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listAttachableWorldviews() {
        assertShopRole();
        List<WorldviewDtos.WorldviewView> views = worldviewService.listAttachable(CurrentUser.id()).stream()
                .map(WorldviewDtos.WorldviewView::of)
                .toList();
        return toJson(views);
    }

    @McpTool(name = "get_worldview",
            description = "读取世界观详情（含正文与生效封面 coverUrl / coverIsDefault）：仅创建者或被有效授权的店家可见，"
                    + "其他人按 40425 处理。返回 WorldviewView。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getWorldview(
            @McpToolParam(description = "世界观ID（必填）", required = true) String worldviewId) {
        assertShopRole();
        WorldviewDtos.WorldviewView view = WorldviewDtos.WorldviewView.of(
                worldviewService.requireVisibleBy(worldviewId, CurrentUser.id()));
        return toJson(view);
    }

    @McpTool(name = "create_worldview",
            description = "新建一个世界观：固定以启用状态起步，创建者 = 当前身份。worldviewTitle 必填，"
                    + "worldviewContent / coverUrl 可选（coverUrl 不传或为空 = 用默认封面）。"
                    + "返回世界观视图（含 worldviewId，挂载到剧本时要用）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String createWorldview(
            @McpToolParam(description = "新世界观内容（一个对象）：worldviewTitle 必填；"
                    + "worldviewContent / coverUrl 可选", required = true)
            McpContentInputs.CreateWorldviewInput input) {
        assertShopRole();
        WorldviewDtos.WorldviewView view = WorldviewDtos.WorldviewView.of(
                worldviewService.create(CurrentUser.id(), input.worldviewTitle(),
                        input.worldviewContent(), input.coverUrl()));
        return toJson(view);
    }

    @McpTool(name = "update_worldview",
            description = "部分更新自己创建的世界观：worldviewTitle / worldviewContent / coverUrl 为 null 或不传 = 不改；"
                    + "worldviewContent 传空串 = 清空正文；coverUrl 传空串 = 清空自定义封面、回到默认封面；"
                    + "worldviewTitle 不能传空白（会报 40000）。停用状态下也可编辑；只有创建者可改。"
                    + "返回更新后的世界观视图。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String updateWorldview(
            @McpToolParam(description = "世界观部分更新内容（一个对象）：worldviewId 必填；"
                    + "worldviewTitle / worldviewContent / coverUrl 可选（null / 不传 = 不改）", required = true)
            McpContentInputs.UpdateWorldviewInput input) {
        assertShopRole();
        WorldviewDtos.WorldviewView view = WorldviewDtos.WorldviewView.of(worldviewService.update(
                input.worldviewId(), CurrentUser.id(),
                input.worldviewTitle(), input.worldviewContent(), input.coverUrl()));
        return toJson(view);
    }

    @McpTool(name = "enable_worldview",
            description = "启用世界观（已是启用状态则幂等、不写库）。只有创建者可操作。"
                    + "返回更新后的世界观视图。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String enableWorldview(
            @McpToolParam(description = "世界观ID（必填，必须是当前身份创建的）", required = true)
            String worldviewId) {
        assertShopRole();
        WorldviewDtos.WorldviewView view = WorldviewDtos.WorldviewView.of(
                worldviewService.enable(worldviewId, CurrentUser.id()));
        return toJson(view);
    }

    @McpTool(name = "disable_worldview",
            description = "停用世界观（已是停用状态则幂等、不写库）；停用只拦新挂载，不影响已挂载剧本的发布 / 读取 / 快照。"
                    + "只有创建者可操作。返回更新后的世界观视图。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String disableWorldview(
            @McpToolParam(description = "世界观ID（必填，必须是当前身份创建的）", required = true)
            String worldviewId) {
        assertShopRole();
        WorldviewDtos.WorldviewView view = WorldviewDtos.WorldviewView.of(
                worldviewService.disable(worldviewId, CurrentUser.id()));
        return toJson(view);
    }

    @McpTool(name = "list_worldview_shares",
            description = "列出某个世界观的授权记录（含已撤回的记录），只有世界观创建者能看。"
                    + "返回 WorldviewShareView 数组。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listWorldviewShares(
            @McpToolParam(description = "世界观ID（必填，必须是当前身份创建的）", required = true)
            String worldviewId) {
        assertShopRole();
        List<WorldviewDtos.WorldviewShareView> views = worldviewService
                .listShares(worldviewId, CurrentUser.id()).stream()
                .map(WorldviewDtos.WorldviewShareView::of)
                .toList();
        return toJson(views);
    }

    @McpTool(name = "share_worldview",
            description = "把世界观授权给同组店家（单向授权、即刻生效）。只有世界观创建者可发起；"
                    + "目标必须是店家账号、与创建者在同一个店家组、不能是自己（管理员无组，不能作为目标）。"
                    + "重复授权给同一人复用同一行并置回有效（幂等）。返回授权记录视图 WorldviewShareView"
                    + "（含 shareId，撤回时要用）。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String shareWorldview(
            @McpToolParam(description = "世界观ID（必填，必须是当前身份创建的）", required = true)
            String worldviewId,
            @McpToolParam(description = "被授权的同组店家用户ID（必填，店家账号、与创建者同组、不能是自己）",
                    required = true) String toUserId) {
        assertShopRole();
        WorldviewDtos.WorldviewShareView view = WorldviewDtos.WorldviewShareView.of(
                worldviewService.share(worldviewId, CurrentUser.id(), toUserId));
        return toJson(view);
    }

    @McpTool(name = "revoke_worldview_share",
            description = "撤回世界观的一条授权（幂等：已是撤回状态仍返回该记录）；shareId 不属于该世界观时"
                    + "按 40426 处理。只有世界观创建者可操作。返回授权记录视图 WorldviewShareView。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String revokeWorldviewShare(
            @McpToolParam(description = "世界观ID（必填，必须是当前身份创建的）", required = true)
            String worldviewId,
            @McpToolParam(description = "授权记录ID（必填，来自 list_worldview_shares / share_worldview，"
                    + "且必须属于该世界观）", required = true) String shareId) {
        assertShopRole();
        WorldviewDtos.WorldviewShareView view = WorldviewDtos.WorldviewShareView.of(
                worldviewService.revoke(worldviewId, shareId, CurrentUser.id()));
        return toJson(view);
    }

    @McpTool(name = "transfer_worldview",
            description = "把世界观转让给同组店家（即刻生效）：只有创建者可发起；目标必须是店家账号、与创建者同组、"
                    + "不能是自己（管理员不接、不能发起）。转让后旧的有效授权自动失效，不可撤销；"
                    + "转让后原作者不再是创建者（重复调用会被拒）。返回转让后的世界观视图。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String transferWorldview(
            @McpToolParam(description = "世界观ID（必填，必须是当前身份创建的）", required = true)
            String worldviewId,
            @McpToolParam(description = "接收方用户ID（必填，同组店家账号，不能是自己）", required = true)
            String toUserId) {
        assertShopRole();
        WorldviewDtos.WorldviewView view = WorldviewDtos.WorldviewView.of(
                worldviewService.transfer(worldviewId, CurrentUser.id(), toUserId));
        return toJson(view);
    }

    // ---------- 书架与上架 ----------

    @McpTool(name = "list_my_bookshelves",
            description = "列出我名下的书架（含启停状态 ENABLED / DISABLED）。返回 BookshelfView 数组。"
                    + "不需要参数。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listMyBookshelves() {
        assertShopRole();
        List<ShelfDtos.BookshelfView> views = bookshelfService.listMine(CurrentUser.id()).stream()
                .map(ShelfDtos.BookshelfView::of)
                .toList();
        return toJson(views);
    }

    @McpTool(name = "get_bookshelf",
            description = "读取书架详情：书架本身 + 其上的条目列表（含已下架条目，每条目带剧本名 scenarioName）。"
                    + "只有书架主人能看。返回 BookshelfDetailView。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getBookshelf(
            @McpToolParam(description = "书架ID（必填，必须是当前身份名下的书架）", required = true)
            String bookshelfId) {
        assertShopRole();
        ShelfDtos.BookshelfDetailView view = new ShelfDtos.BookshelfDetailView(
                ShelfDtos.BookshelfView.of(bookshelfService.requireOwned(bookshelfId, CurrentUser.id())),
                bookshelfService.items(bookshelfId, CurrentUser.id()));
        return toJson(view);
    }

    @McpTool(name = "create_bookshelf",
            description = "新建一个书架（固定以启用状态起步，主人 = 当前身份）。bookshelfName 必填。"
                    + "返回书架视图（含 bookshelfId，上架剧本时要用）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String createBookshelf(
            @McpToolParam(description = "书架名称（必填，最长 200 字）", required = true) String bookshelfName) {
        assertShopRole();
        ShelfDtos.BookshelfView view = ShelfDtos.BookshelfView.of(
                bookshelfService.create(CurrentUser.id(), bookshelfName));
        return toJson(view);
    }

    @McpTool(name = "update_bookshelf",
            description = "重命名自己的书架（bookshelfName 必填，最长 200 字）。只有书架主人可改。"
                    + "返回更新后的书架视图。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String updateBookshelf(
            @McpToolParam(description = "书架ID（必填，必须是当前身份名下的书架）", required = true)
            String bookshelfId,
            @McpToolParam(description = "新书架名称（必填，最长 200 字）", required = true)
            String bookshelfName) {
        assertShopRole();
        ShelfDtos.BookshelfView view = ShelfDtos.BookshelfView.of(
                bookshelfService.rename(bookshelfId, CurrentUser.id(), bookshelfName));
        return toJson(view);
    }

    @McpTool(name = "enable_bookshelf",
            description = "启用书架（状态置为 ENABLED；该状态字段目前不产生其它副作用）。只有书架主人可操作。"
                    + "重复启用结果一致（幂等）。返回更新后的书架视图。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String enableBookshelf(
            @McpToolParam(description = "书架ID（必填，必须是当前身份名下的书架）", required = true)
            String bookshelfId) {
        assertShopRole();
        ShelfDtos.BookshelfView view = ShelfDtos.BookshelfView.of(
                bookshelfService.setStatus(bookshelfId, CurrentUser.id(), ShelfStatuses.BOOKSHELF_ENABLED));
        return toJson(view);
    }

    @McpTool(name = "disable_bookshelf",
            description = "停用书架（状态置为 DISABLED；该状态字段目前不产生其它副作用）。只有书架主人可操作。"
                    + "重复停用结果一致（幂等）。返回更新后的书架视图。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String disableBookshelf(
            @McpToolParam(description = "书架ID（必填，必须是当前身份名下的书架）", required = true)
            String bookshelfId) {
        assertShopRole();
        ShelfDtos.BookshelfView view = ShelfDtos.BookshelfView.of(
                bookshelfService.setStatus(bookshelfId, CurrentUser.id(), ShelfStatuses.BOOKSHELF_DISABLED));
        return toJson(view);
    }

    @McpTool(name = "shelve_scenario",
            description = "把剧本上架到自己的某个书架：要求剧本已发布，且属于「自己创作的 ∪ 别人有效分享给我的」。"
                    + "上架是 upsert（下架后再上架复用同一条目），重复上架结果一致（幂等）。"
                    + "返回书架条目视图 ShelfItemView。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String shelveScenario(
            @McpToolParam(description = "书架ID（必填，必须是当前身份名下的书架）", required = true)
            String bookshelfId,
            @McpToolParam(description = "要上架的剧本ID（必填，必须已发布且当前身份可上架它）", required = true)
            String scenarioId) {
        assertShopRole();
        ShelfDtos.ShelfItemView view = bookshelfService.shelve(bookshelfId, CurrentUser.id(), scenarioId);
        return toJson(view);
    }

    @McpTool(name = "delist_scenario",
            description = "把剧本从自己的某个书架下架：条目置为 UNSHELVED（不删除记录，之后可再次上架）；"
                    + "重复下架结果一致（幂等）。条目不存在会报错。返回书架条目视图 ShelfItemView。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String delistScenario(
            @McpToolParam(description = "书架ID（必填，必须是当前身份名下的书架）", required = true)
            String bookshelfId,
            @McpToolParam(description = "要下架的剧本ID（必填，必须已在该书架上有条目）", required = true)
            String scenarioId) {
        assertShopRole();
        ShelfDtos.ShelfItemView view = bookshelfService.delist(bookshelfId, CurrentUser.id(), scenarioId);
        return toJson(view);
    }

    // ---------- 权限闸门 / 序列化 ----------

    /**
     * **MCP 的权限闸门**，与 {@link McpTools#assertShopRole()} 同一句判据、同一段文案。
     *
     * 角色取自 {@link CurrentUser#isShop()}——就是调用者在 `/mcp` 上出示的那张令牌，
     * **没有另造一套鉴权上下文**。「管理员算店家」这条口径（跨表决策 24）也在 `isShop()` 里，
     * 所以这里不会漏掉管理员。
     *
     * 抛业务异常而不是返回空结果：MCP 会把它变成 `isError=true` + 这句可读文本；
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
