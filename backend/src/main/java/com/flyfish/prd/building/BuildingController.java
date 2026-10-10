package com.flyfish.prd.building;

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
 * 建筑接口（定义侧，`/api/buildings/**`）。
 *
 * 落位那四条在 `/api/maps/{mapId}/buildings/**`，归 {@link MapBuildingController}——
 * 按**路径前缀**分工，两边不会互相抢路由。
 *
 * 类里没有一处从请求体读 `ownerId`：归属由服务端按当前登录用户填（校验第 8 条），
 * 从根上就没有"把建筑建到别人名下"这条路。
 */
@RestController
@RequestMapping("/api/buildings")
public class BuildingController {

    private final BuildingService buildingService;

    public BuildingController(BuildingService buildingService) {
        this.buildingService = buildingService;
    }

    /** 建建筑：属性 + 形状 `cells[]`（至少一个 `isEntrance=1`）。 */
    @PostMapping
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BuildingDtos.BuildingDetailView> create(
            @Valid @RequestBody BuildingDtos.CreateBuildingRequest request) {
        return ApiResponse.ok(buildingService.detail(
                buildingService.create(CurrentUser.id(), request)));
    }

    /** 我创建的建筑（不含形状格子）。 */
    @GetMapping("/mine")
    public ApiResponse<List<BuildingDtos.BuildingView>> mine() {
        return ApiResponse.ok(buildingService.listMine(CurrentUser.id()).stream()
                .map(BuildingDtos.BuildingView::of)
                .toList());
    }

    /** **被授权给我复制**的建筑。 */
    @GetMapping("/copyable")
    public ApiResponse<List<BuildingDtos.CopyableBuildingView>> copyable() {
        return ApiResponse.ok(buildingService.listCopyable(CurrentUser.id()));
    }

    /** 详情（含形状）。所有者或被授权者可见；其他人 404。 */
    @GetMapping("/{buildingId}")
    public ApiResponse<BuildingDtos.BuildingDetailView> get(@PathVariable String buildingId) {
        return ApiResponse.ok(buildingService.detail(
                buildingService.requireVisibleBy(buildingId, CurrentUser.id())));
    }

    /** 改名称 / 说明 / 可摧毁。**形状不可改**（入参里就没有形状字段）。 */
    @PutMapping("/{buildingId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BuildingDtos.BuildingView> update(
            @PathVariable String buildingId,
            @Valid @RequestBody BuildingDtos.UpdateBuildingRequest request) {
        return ApiResponse.ok(BuildingDtos.BuildingView.of(
                buildingService.update(buildingId, CurrentUser.id(), request)));
    }

    /** 启用。 */
    @PostMapping("/{buildingId}/enable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BuildingDtos.BuildingView> enable(@PathVariable String buildingId) {
        return ApiResponse.ok(BuildingDtos.BuildingView.of(
                buildingService.enable(buildingId, CurrentUser.id())));
    }

    /** 停用：停用的建筑**不能被摆放**（40902）。 */
    @PostMapping("/{buildingId}/disable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BuildingDtos.BuildingView> disable(@PathVariable String buildingId) {
        return ApiResponse.ok(BuildingDtos.BuildingView.of(
                buildingService.disable(buildingId, CurrentUser.id())));
    }

    /** 转让：只换 `owner_id`，**不影响已落位**（Q-65）。 */
    @PostMapping("/{buildingId}/transfer")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BuildingDtos.BuildingView> transfer(
            @PathVariable String buildingId,
            @Valid @RequestBody BuildingDtos.TransferRequest request) {
        return ApiResponse.ok(BuildingDtos.BuildingView.of(
                buildingService.transfer(buildingId, CurrentUser.id(), request.toUserId())));
    }

    /** 授权某店家复制（持久授权）。 */
    @PostMapping("/{buildingId}/shares")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BuildingDtos.BuildingShareView> share(
            @PathVariable String buildingId,
            @Valid @RequestBody BuildingDtos.ShareRequest request) {
        return ApiResponse.ok(BuildingDtos.BuildingShareView.of(
                buildingService.share(buildingId, CurrentUser.id(), request.toUserId())));
    }

    /** 授权列表（只有所有者能看）。 */
    @GetMapping("/{buildingId}/shares")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<BuildingDtos.BuildingShareView>> shares(@PathVariable String buildingId) {
        return ApiResponse.ok(buildingService.listShares(buildingId, CurrentUser.id()).stream()
                .map(BuildingDtos.BuildingShareView::of)
                .toList());
    }

    /** 撤回授权：**撤回之后就不能再复制了**（40304）。 */
    @PostMapping("/{buildingId}/shares/{shareId}/revoke")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BuildingDtos.BuildingShareView> revoke(
            @PathVariable String buildingId,
            @PathVariable String shareId) {
        return ApiResponse.ok(BuildingDtos.BuildingShareView.of(
                buildingService.revoke(buildingId, shareId, CurrentUser.id())));
    }

    /** 复制成自己的新建筑（独立、不记来源）。 */
    @PostMapping("/{buildingId}/copy")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BuildingDtos.BuildingDetailView> copy(@PathVariable String buildingId) {
        return ApiResponse.ok(buildingService.detail(
                buildingService.copy(buildingId, CurrentUser.id())));
    }
}
