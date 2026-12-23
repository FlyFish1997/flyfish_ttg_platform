package com.flyfish.prd.rulebook;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.Roles;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 业务规则书只读接口（4 个端点）。
 *
 * 权限与「内容创作」菜单一致：仅店家 / 管理员（{@code SHOP_OR_ADMIN}）；玩家调用 → {@code 40300}。
 * 规则书是系统内置只读数据，没有写端点。
 */
@RestController
@RequestMapping("/api/rule-book")
public class RuleBookController {

    private final RuleBookService ruleBookService;
    private final RuleBookQaService ruleBookQaService;

    public RuleBookController(RuleBookService ruleBookService, RuleBookQaService ruleBookQaService) {
        this.ruleBookService = ruleBookService;
        this.ruleBookQaService = ruleBookQaService;
    }

    /** 书籍信息 + 卷章目录（不含正文）。 */
    @GetMapping("/toc")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<RuleBookDtos.RuleBookToc> toc() {
        return ApiResponse.ok(ruleBookService.toc());
    }

    /** 某一章的正文。 */
    @GetMapping("/chapters/{chapterId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<RuleBookDtos.RuleBookChapter> chapter(@PathVariable String chapterId) {
        return ApiResponse.ok(ruleBookService.chapter(chapterId));
    }

    /** 模糊查询：标题与正文的子串匹配；空白分隔的多关键词为 AND；空关键词返回空结果。 */
    @GetMapping("/search")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<RuleBookDtos.RuleBookSearchResult> search(
            @RequestParam(name = "q", required = false) String q) {
        return ApiResponse.ok(ruleBookService.search(q));
    }

    /**
     * 语义问答（只读）：本地检索切片 → AI 中心模型作答与引用校验；未配置 / 超时 / 远端失败时
     * 降级为派生关键词的既有模糊查询结果，不向界面抛 5xx。
     */
    @PostMapping("/qa")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<RuleBookDtos.RuleQaResponse> qa(@RequestBody RuleBookDtos.RuleQaRequest request) {
        return ApiResponse.ok(ruleBookQaService.qa(request));
    }
}
