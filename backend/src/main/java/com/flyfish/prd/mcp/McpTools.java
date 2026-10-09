package com.flyfish.prd.mcp;

import com.flyfish.prd.scenario.ChapterService;
import com.flyfish.prd.scenario.ScenarioDtos;
import com.flyfish.prd.scenario.ScenarioService;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.shelf.BookshelfService;
import com.flyfish.prd.shelf.ShelfDtos;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

/**
 * MCP 适配层：把业务动作暴露给 AI 客户端。
 *
 * ## 这一层刻意做得很薄
 *
 * 每个工具都是**既有 Service 的一层包装**——权限判定、可见性、状态机全都不在这里重写。
 * 理由很直接：那套规则已经有 162 个测试盯着，在这里再实现一遍就是第二套真源，
 * 早晚会和第一套漂移。
 *
 * ## 身份：以**调用者令牌**行事
 *
 * 工具里取身份用 {@link CurrentUser}，它读的是 Spring Security 的上下文——
 * 也就是调用方在 `/mcp` 上出示的那张令牌。所以**权限规则与 REST 接口完全一致**：
 * 玩家调 `list_shelvable_scenarios` 拿不到东西（那是店家才有的视角），
 * 调 `list_my_scenarios` 只会看到自己的。
 *
 * > 这里**不引入服务账号**。用一个高权限身份代跑，就等于在业务规则旁边开了一条后门，
 * > 而这条后门正是 MCP 最容易出的问题（AI 客户端能调的东西比调用者本人能做的多）。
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
    private final ObjectMapper objectMapper;

    public McpTools(ScenarioService scenarioService,
                    ChapterService chapterService,
                    BookshelfService bookshelfService,
                    ObjectMapper objectMapper) {
        this.scenarioService = scenarioService;
        this.chapterService = chapterService;
        this.bookshelfService = bookshelfService;
        this.objectMapper = objectMapper;
    }

    @McpTool(name = "list_my_scenarios",
            description = "列出**当前身份创建**的剧本，含状态（DRAFT/PUBLISHED/ARCHIVED）。不需要参数。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listMyScenarios() {
        List<ScenarioDtos.ScenarioView> views = scenarioService.listMine(CurrentUser.id()).stream()
                .map(ScenarioDtos.ScenarioView::of)
                .toList();
        return toJson(views);
    }

    @McpTool(name = "list_scenario_chapters",
            description = "列出某个剧本下的章节（**不含正文**，只有序号、名称、状态与字数）。"
                    + "可见性规则与接口一致：拥有者看得到全部，其他人只看得到已发布的。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listScenarioChapters(
            @McpToolParam(description = "剧本ID", required = true) String scenarioId) {
        List<ScenarioDtos.ChapterSummary> chapters =
                chapterService.listVisibleByScenario(scenarioId, CurrentUser.id()).stream()
                        .map(ScenarioDtos.ChapterSummary::of)
                        .toList();
        return toJson(chapters);
    }

    @McpTool(name = "list_shelvable_scenarios",
            description = "列出**我能上架的剧本** = 自己创作的 ∪ 别人分享给我的（只含已发布的）。"
                    + "这是店家视角；玩家调用会因为没有内容而得到空列表。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listShelvableScenarios() {
        List<ShelfDtos.ShelvableScenarioView> views = bookshelfService.listShelvable(CurrentUser.id());
        return toJson(views);
    }

    private String toJson(Object value) {
        return objectMapper.writeValueAsString(value);
    }
}
