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
 * 读接口只要求登录——**草稿剧本别人能不能看还没口径**（Q-53），暂时不设可见性限制。
 */
@RestController
@RequestMapping("/api")
public class ScenarioController {

    private final ScenarioService scenarioService;
    private final ChapterService chapterService;

    public ScenarioController(ScenarioService scenarioService, ChapterService chapterService) {
        this.scenarioService = scenarioService;
        this.chapterService = chapterService;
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
        return ApiResponse.ok(ScenarioDtos.ScenarioView.of(scenarioService.requireById(scenarioId)));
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

    /** 列表**不带正文**——一章两万字，列表带上它纯属自伤。 */
    @GetMapping("/scenarios/{scenarioId}/chapters")
    public ApiResponse<List<ScenarioDtos.ChapterSummary>> listChapters(@PathVariable String scenarioId) {
        return ApiResponse.ok(chapterService.listByScenario(scenarioId).stream()
                .map(ScenarioDtos.ChapterSummary::of)
                .toList());
    }

    @GetMapping("/chapters/{chapterId}")
    public ApiResponse<ScenarioDtos.ChapterView> getChapter(@PathVariable String chapterId) {
        return ApiResponse.ok(ScenarioDtos.ChapterView.of(chapterService.requireById(chapterId)));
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
}
