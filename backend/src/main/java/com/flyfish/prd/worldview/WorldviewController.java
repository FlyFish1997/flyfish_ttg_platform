package com.flyfish.prd.worldview;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.aicenter.AiCenterWorldviewSyncService;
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
 * 世界观接口（D31，契约 §42.3，12 个端点）。
 *
 * 整个模块**读写都挂 {@code @PreAuthorize(Roles.SHOP_OR_ADMIN)}**：玩家 → `40300`。
 * 写操作的「不是创建者」由服务层判 `40302`；读详情「看不到」判 `40425`（不泄露存在性）。
 * `creatorId` 一律由服务端按当前登录用户填，绝不从请求体收。
 */
@RestController
@RequestMapping("/api")
public class WorldviewController {

    private final WorldviewService worldviewService;
    private final AiCenterWorldviewSyncService aiCenterWorldviewSyncService;

    public WorldviewController(WorldviewService worldviewService,
                               AiCenterWorldviewSyncService aiCenterWorldviewSyncService) {
        this.worldviewService = worldviewService;
        this.aiCenterWorldviewSyncService = aiCenterWorldviewSyncService;
    }

    // ---------- 定义 ----------

    @PostMapping("/worldviews")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<WorldviewDtos.WorldviewView> create(
            @Valid @RequestBody WorldviewDtos.CreateWorldviewRequest request) {
        return ApiResponse.ok(WorldviewDtos.WorldviewView.of(
                worldviewService.create(CurrentUser.id(), request.worldviewTitle(),
                        request.worldviewContent(), request.coverUrl())));
    }

    /** **我创建的**列表（含停用）。 */
    @GetMapping("/worldviews")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<WorldviewDtos.WorldviewView>> mine() {
        return ApiResponse.ok(worldviewService.listMine(CurrentUser.id()).stream()
                .map(WorldviewDtos.WorldviewView::of)
                .toList());
    }

    /** **授权给我的**（有效授权：状态有效且授权者 = 该世界观当前创建者）。 */
    @GetMapping("/worldviews/shared")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<WorldviewDtos.WorldviewView>> shared() {
        return ApiResponse.ok(worldviewService.listSharedToMe(CurrentUser.id()).stream()
                .map(WorldviewDtos.WorldviewView::of)
                .toList());
    }

    /** **可挂载候选**：我创建的 ∪ 被有效授权的，仅启用（剧本表单下拉用）。 */
    @GetMapping("/worldviews/attachable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<WorldviewDtos.WorldviewView>> attachable() {
        return ApiResponse.ok(worldviewService.listAttachable(CurrentUser.id()).stream()
                .map(WorldviewDtos.WorldviewView::of)
                .toList());
    }

    /** 详情：创建者或被有效授权者；其它人 → `40425`。 */
    @GetMapping("/worldviews/{worldviewId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<WorldviewDtos.WorldviewView> get(@PathVariable String worldviewId) {
        return ApiResponse.ok(WorldviewDtos.WorldviewView.of(
                worldviewService.requireVisibleBy(worldviewId, CurrentUser.id())));
    }

    /** 部分更新标题 / 正文 / 封面；仅创建者；停用也可编辑。 */
    @PutMapping("/worldviews/{worldviewId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<WorldviewDtos.WorldviewView> update(
            @PathVariable String worldviewId,
            @Valid @RequestBody WorldviewDtos.UpdateWorldviewRequest request) {
        return ApiResponse.ok(WorldviewDtos.WorldviewView.of(
                worldviewService.update(worldviewId, CurrentUser.id(),
                        request.worldviewTitle(), request.worldviewContent(), request.coverUrl())));
    }

    // ---------- 启停（幂等）----------

    @PostMapping("/worldviews/{worldviewId}/enable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<WorldviewDtos.WorldviewView> enable(@PathVariable String worldviewId) {
        return ApiResponse.ok(WorldviewDtos.WorldviewView.of(
                worldviewService.enable(worldviewId, CurrentUser.id())));
    }

    @PostMapping("/worldviews/{worldviewId}/disable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<WorldviewDtos.WorldviewView> disable(@PathVariable String worldviewId) {
        return ApiResponse.ok(WorldviewDtos.WorldviewView.of(
                worldviewService.disable(worldviewId, CurrentUser.id())));
    }

    // ---------- 授权 / 撤回 / 转让 ----------

    /** 授权给同组店家；重复提交复用同一行并置回有效（幂等）。 */
    @PostMapping("/worldviews/{worldviewId}/shares")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<WorldviewDtos.WorldviewShareView> share(
            @PathVariable String worldviewId,
            @Valid @RequestBody WorldviewDtos.ShareRequest request) {
        return ApiResponse.ok(WorldviewDtos.WorldviewShareView.of(
                worldviewService.share(worldviewId, CurrentUser.id(), request.toUserId())));
    }

    /** 该世界观的授权记录（含已撤回），只有创建者能看。 */
    @GetMapping("/worldviews/{worldviewId}/shares")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<WorldviewDtos.WorldviewShareView>> listShares(
            @PathVariable String worldviewId) {
        return ApiResponse.ok(worldviewService.listShares(worldviewId, CurrentUser.id()).stream()
                .map(WorldviewDtos.WorldviewShareView::of)
                .toList());
    }

    /** 撤回；幂等；`shareId` 不属于该世界观 → `40426`。 */
    @PostMapping("/worldviews/{worldviewId}/shares/{shareId}/revoke")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<WorldviewDtos.WorldviewShareView> revoke(
            @PathVariable String worldviewId,
            @PathVariable String shareId) {
        return ApiResponse.ok(WorldviewDtos.WorldviewShareView.of(
                worldviewService.revoke(worldviewId, shareId, CurrentUser.id())));
    }

    /** 转让给同组店家；管理员不接、不能发起（无组 → `40000`）。 */
    @PostMapping("/worldviews/{worldviewId}/transfer")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<WorldviewDtos.WorldviewView> transfer(
            @PathVariable String worldviewId,
            @Valid @RequestBody WorldviewDtos.TransferRequest request) {
        return ApiResponse.ok(WorldviewDtos.WorldviewView.of(
                worldviewService.transfer(worldviewId, CurrentUser.id(), request.toUserId())));
    }

    /**
     * 创建者本人或管理员把世界观同步到平台级 AI 中心连接；成功后保存返回的 aicenter worldviewId。
     * 平台未配置 → 40000；非创建者店家 40302；AI 中心连接/超时/回执错误 → 50200 / 50201 / 50202；失败不改已保存 id。
     */
    @PostMapping("/worldviews/{worldviewId}/sync-ai-center")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<WorldviewDtos.WorldviewView> syncAiCenter(@PathVariable String worldviewId) {
        return ApiResponse.ok(WorldviewDtos.WorldviewView.of(
                aiCenterWorldviewSyncService.sync(worldviewId, CurrentUser.id())));
    }
}
