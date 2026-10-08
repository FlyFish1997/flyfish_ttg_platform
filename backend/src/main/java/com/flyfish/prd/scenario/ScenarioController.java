package com.flyfish.prd.scenario;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 内容接口：剧本与章节。
 *
 * **所有写接口都挂 {@code @PreAuthorize(Roles.SHOP_OR_ADMIN)}**——这就是应用层校验第 16 条
 * （「只有店家能创建剧本与章节」）的落点。店家自己不能改别人的剧本，那是服务层的
 * {@link ScenarioService#requireOwnedBy} 判的（错误码 40302，与"不是店家"40300 区分开）。
 *
 * 读接口要求登录，并按**可见性口径**（Q-53）过滤：拥有者看得到全部，其他人只看得到已发布。
 * 看不到时返回 **404 而不是 403**——403 等于承认"这东西存在"。
 */
@RestController
@RequestMapping("/api")
public class ScenarioController {

    private final ScenarioService scenarioService;
    private final ChapterService chapterService;
    private final ContentTransferService transferService;

    public ScenarioController(ScenarioService scenarioService,
                              ChapterService chapterService,
                              ContentTransferService transferService) {
        this.scenarioService = scenarioService;
        this.chapterService = chapterService;
        this.transferService = transferService;
    }

    // ---------- 剧本 ----------

    @PostMapping("/scenarios")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioDtos.ScenarioView> create(
            @Valid @RequestBody ScenarioDtos.CreateScenarioRequest request) {
        // 创建人由服务端按当前登录用户填，绝不从请求体收
        ScenarioEntity scenario = scenarioService.create(
                request.scenarioName(), request.scenarioSummary(), CurrentUser.id());
        return ApiResponse.ok(ScenarioDtos.ScenarioView.of(scenario));
    }

    @GetMapping("/scenarios/mine")
    public ApiResponse<List<ScenarioDtos.ScenarioView>> mine() {
        return ApiResponse.ok(scenarioService.listMine(CurrentUser.id()).stream()
                .map(ScenarioDtos.ScenarioView::of)
                .toList());
    }

    @GetMapping("/scenarios/{scenarioId}")
    public ApiResponse<ScenarioDtos.ScenarioView> get(@PathVariable String scenarioId) {
        return ApiResponse.ok(ScenarioDtos.ScenarioView.of(
                scenarioService.requireVisibleBy(scenarioId, CurrentUser.id())));
    }

    @PutMapping("/scenarios/{scenarioId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioDtos.ScenarioView> update(
            @PathVariable String scenarioId,
            @Valid @RequestBody ScenarioDtos.UpdateScenarioRequest request) {
        return ApiResponse.ok(ScenarioDtos.ScenarioView.of(
                scenarioService.update(scenarioId, CurrentUser.id(),
                        request.scenarioName(), request.scenarioSummary())));
    }

    @PostMapping("/scenarios/{scenarioId}/publish")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioDtos.ScenarioView> publish(@PathVariable String scenarioId) {
        return ApiResponse.ok(ScenarioDtos.ScenarioView.of(
                scenarioService.publish(scenarioId, CurrentUser.id())));
    }

    @PostMapping("/scenarios/{scenarioId}/archive")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioDtos.ScenarioView> archive(@PathVariable String scenarioId) {
        return ApiResponse.ok(ScenarioDtos.ScenarioView.of(
                scenarioService.archive(scenarioId, CurrentUser.id())));
    }

    /** 状态可回退（Q-52）：已发布 → 草稿。 */
    @PostMapping("/scenarios/{scenarioId}/unpublish")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioDtos.ScenarioView> unpublish(@PathVariable String scenarioId) {
        return ApiResponse.ok(ScenarioDtos.ScenarioView.of(
                scenarioService.unpublish(scenarioId, CurrentUser.id())));
    }

    /** 状态可回退（Q-52）：已归档 → 已发布。 */
    @PostMapping("/scenarios/{scenarioId}/unarchive")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioDtos.ScenarioView> unarchive(@PathVariable String scenarioId) {
        return ApiResponse.ok(ScenarioDtos.ScenarioView.of(
                scenarioService.unarchive(scenarioId, CurrentUser.id())));
    }

    /**
     * 转让（Q-51 / Q-54）：**即刻生效**，不需要对方接受；只有已发布的能转让；
     * 接收方必须是店家；**它的章节一并跟随**。
     */
    @PostMapping("/scenarios/{scenarioId}/transfer")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioDtos.ScenarioView> transfer(
            @PathVariable String scenarioId,
            @Valid @RequestBody ScenarioDtos.TransferRequest request) {
        return ApiResponse.ok(ScenarioDtos.ScenarioView.of(
                transferService.transferScenario(scenarioId, CurrentUser.id(), request.toUserId())));
    }

    // ---------- 章节 ----------

    @PostMapping("/scenarios/{scenarioId}/chapters")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioDtos.ChapterView> createChapter(
            @PathVariable String scenarioId,
            @Valid @RequestBody ScenarioDtos.CreateChapterRequest request) {
        ChapterEntity chapter = chapterService.create(scenarioId, CurrentUser.id(),
                request.chapterNo(), request.chapterName(), request.chapterContent());
        return ApiResponse.ok(ScenarioDtos.ChapterView.of(chapter));
    }

    /** 列表**不带正文**——一章两万字，列表带上它纯属自伤。也只返回调用方看得到的那些。 */
    @GetMapping("/scenarios/{scenarioId}/chapters")
    public ApiResponse<List<ScenarioDtos.ChapterSummary>> listChapters(@PathVariable String scenarioId) {
        return ApiResponse.ok(chapterService.listVisibleByScenario(scenarioId, CurrentUser.id()).stream()
                .map(ScenarioDtos.ChapterSummary::of)
                .toList());
    }

    @GetMapping("/chapters/{chapterId}")
    public ApiResponse<ScenarioDtos.ChapterView> getChapter(@PathVariable String chapterId) {
        return ApiResponse.ok(ScenarioDtos.ChapterView.of(
                chapterService.requireVisibleBy(chapterId, CurrentUser.id())));
    }

    @PutMapping("/chapters/{chapterId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioDtos.ChapterView> updateChapter(
            @PathVariable String chapterId,
            @Valid @RequestBody ScenarioDtos.UpdateChapterRequest request) {
        return ApiResponse.ok(ScenarioDtos.ChapterView.of(chapterService.update(
                chapterId, CurrentUser.id(), request.chapterName(), request.chapterContent())));
    }

    @PostMapping("/chapters/{chapterId}/publish")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioDtos.ChapterView> publishChapter(@PathVariable String chapterId) {
        return ApiResponse.ok(ScenarioDtos.ChapterView.of(
                chapterService.publish(chapterId, CurrentUser.id())));
    }

    /** 状态可回退（Q-52）：章节 已发布 → 草稿。 */
    @PostMapping("/chapters/{chapterId}/unpublish")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioDtos.ChapterView> unpublishChapter(@PathVariable String chapterId) {
        return ApiResponse.ok(ScenarioDtos.ChapterView.of(
                chapterService.unpublish(chapterId, CurrentUser.id())));
    }
}
