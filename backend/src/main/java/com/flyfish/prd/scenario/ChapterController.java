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
 * 章节接口。
 *
 * 与 {@link ScenarioController} 按**路径前缀**分工：`/api/scenarios/**` 归那边，
 * `/api/chapters/**` 归这里。所以「建在某个剧本下」「列出某个剧本的章节」两条
 * 仍然留在 ScenarioController（它们的路径是 `/api/scenarios/{id}/chapters`）。
 *
 * Q-55 带来的独立章节在这里：**章节可以先于剧本创建**，之后再挂到剧本上。
 *
 * **读写都要求店家/管理员**：写是应用层校验第 16 条；读是 2026-10-11 用户要求
 * 「**玩家不能有这些权限**」后收紧的（原来只要求登录）。玩家读得到章节等于读得到剧本内容，
 * 而按 §14.1 的口径玩家**看不到剧本内容**（含自己参与的战役所用的剧本）——
 * 将来若要"玩家可读剧本"，**另开只读口**，不要把这些接口重新放开。
 */
@RestController
@RequestMapping("/api/chapters")
public class ChapterController {

    private final ChapterService chapterService;

    public ChapterController(ChapterService chapterService) {
        this.chapterService = chapterService;
    }

    /**
     * 建**独立章节**（Q-55）：不指定剧本、也不需要序号。
     * 之后用 `/attach` 挂到某个剧本上。
     */
    @PostMapping
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioDtos.ChapterView> createStandalone(
            @Valid @RequestBody ScenarioDtos.CreateStandaloneChapterRequest request) {
        return ApiResponse.ok(ScenarioDtos.ChapterView.of(
                chapterService.createStandalone(CurrentUser.id(),
                        request.chapterName(), request.chapterContent())));
    }

    /** 我创建的、**还没被任何剧本使用**的独立章节。玩家 → 40300。 */
    @GetMapping("/mine")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<ScenarioDtos.ChapterSummary>> mine() {
        return ApiResponse.ok(chapterService.listMyStandalone(CurrentUser.id()).stream()
                .map(ScenarioDtos.ChapterSummary::of)
                .toList());
    }

    /** 章节详情。玩家 → 40300；店家看不到的章节 → 404。 */
    @GetMapping("/{chapterId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioDtos.ChapterView> get(@PathVariable String chapterId) {
        return ApiResponse.ok(ScenarioDtos.ChapterView.of(
                chapterService.requireVisibleBy(chapterId, CurrentUser.id())));
    }

    @PutMapping("/{chapterId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioDtos.ChapterView> update(
            @PathVariable String chapterId,
            @Valid @RequestBody ScenarioDtos.UpdateChapterRequest request) {
        return ApiResponse.ok(ScenarioDtos.ChapterView.of(chapterService.update(
                chapterId, CurrentUser.id(), request.chapterName(), request.chapterContent())));
    }

    /** 把独立章节挂到某个剧本上（Q-55）：这时才需要序号。 */
    @PostMapping("/{chapterId}/attach")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioDtos.ChapterView> attach(
            @PathVariable String chapterId,
            @Valid @RequestBody ScenarioDtos.AttachChapterRequest request) {
        return ApiResponse.ok(ScenarioDtos.ChapterView.of(chapterService.attach(
                chapterId, CurrentUser.id(), request.scenarioId(), request.chapterNo())));
    }

    /**
     * 把已挂载的章节**摘下来**，变回独立章节（Q-56）。
     * 摘除不改变归属人——已挂载章节的主人是剧本的创建者，摘下来之后还是同一个。
     *
     * 批次 23（D37，契约 §30.3）：**所属剧本已发布 → `40902`**（Q-57），且成功摘除后
     * 同剧本其余章节的 `chapter_no` 会被重排成连续的 1..n（响应形状不变）。
     */
    @PostMapping("/{chapterId}/detach")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioDtos.ChapterView> detach(@PathVariable String chapterId) {
        return ApiResponse.ok(ScenarioDtos.ChapterView.of(
                chapterService.detach(chapterId, CurrentUser.id())));
    }

    @PostMapping("/{chapterId}/publish")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioDtos.ChapterView> publish(@PathVariable String chapterId) {
        return ApiResponse.ok(ScenarioDtos.ChapterView.of(
                chapterService.publish(chapterId, CurrentUser.id())));
    }

    /** 状态可回退（Q-52）：章节 已发布 → 草稿。 */
    @PostMapping("/{chapterId}/unpublish")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioDtos.ChapterView> unpublish(@PathVariable String chapterId) {
        return ApiResponse.ok(ScenarioDtos.ChapterView.of(
                chapterService.unpublish(chapterId, CurrentUser.id())));
    }

    /**
     * 单独转让**独立章节**（Q-51 / Q-55）。已构成剧本的章节不能单独转让——
     * 那种情况请转让整个剧本。
     */
    @PostMapping("/{chapterId}/transfer")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioDtos.ChapterView> transfer(
            @PathVariable String chapterId,
            @Valid @RequestBody ScenarioDtos.TransferRequest request) {
        return ApiResponse.ok(ScenarioDtos.ChapterView.of(chapterService.transferStandalone(
                chapterId, CurrentUser.id(), request.toUserId())));
    }
}
