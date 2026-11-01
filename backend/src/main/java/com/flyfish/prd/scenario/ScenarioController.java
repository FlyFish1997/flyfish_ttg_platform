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
 * **读写接口都挂 {@code @PreAuthorize(Roles.SHOP_OR_ADMIN)}**：
 * - 写：这是应用层校验第 16 条（「只有店家能创建剧本与章节」）的落点；
 * - 读：2026-10-11 用户要求「**玩家不能有这些权限**」后收紧的（原来只要求登录）。
 *   店家自己不能改别人的剧本，那是服务层的 {@link ScenarioService#requireOwnedBy} 判的
 *   （错误码 40302，与"不是店家"40300 区分开）；读的可见性口径（Q-53）不变——
 *   拥有者看得到全部，其他人只看得到已发布，看不到时 **404 而不是 403**。
 *
 * ⚠️ **已知推论（用户已知悉）**：玩家**看不到剧本内容**——包括他自己参与的战役所用的剧本。
 * 将来若要"玩家可读剧本"，请**另开一个只读口**（例如 `/api/player/scenarios/{id}`），
 * **不要把这里重新放开**：这两个接口是按店家的编辑视角设计的，放开会把整条内容链都暴露给玩家。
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
        // 创建人由服务端按当前登录用户填，绝不从请求体收；
        // worldviewId 可选，非空时按 §42.4.2 校验后「创建即挂载」（批次 35 / D31）；
        // coverUrl 可选，空白 = 用默认封面（批次 63 / 契约 §2.2，生效值由视图补）
        ScenarioEntity scenario = scenarioService.create(
                request.scenarioName(), request.scenarioSummary(), CurrentUser.id(),
                request.worldviewId(), request.coverUrl());
        return ApiResponse.ok(ScenarioDtos.ScenarioView.of(scenario));
    }

    /** 我创建的剧本。玩家 → 40300（店家专属模块，读也收紧）。 */
    @GetMapping("/scenarios/mine")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<ScenarioDtos.ScenarioView>> mine() {
        return ApiResponse.ok(scenarioService.listMine(CurrentUser.id()).stream()
                .map(ScenarioDtos.ScenarioView::of)
                .toList());
    }

    /** 剧本详情。玩家 → 40300；店家不是作者且未发布 → 404。 */
    @GetMapping("/scenarios/{scenarioId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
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
                        request.scenarioName(), request.scenarioSummary(), request.coverUrl())));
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

    /**
     * 列表**不带正文**——一章两万字，列表带上它纯属自伤。也只返回调用方看得到的那些。
     * 玩家 → 40300（剧本内容对玩家不可读，见类注释的已知推论）。
     */
    @GetMapping("/scenarios/{scenarioId}/chapters")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<ScenarioDtos.ChapterSummary>> listChapters(@PathVariable String scenarioId) {
        return ApiResponse.ok(chapterService.listVisibleByScenario(scenarioId, CurrentUser.id()).stream()
                .map(ScenarioDtos.ChapterSummary::of)
                .toList());
    }
}
