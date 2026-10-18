package com.flyfish.prd.shopgroup;

import com.flyfish.prd.common.ApiResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 店家分组接口（批次 22，契约 §29.3）。**7 个新端点**（接口数 109 → 116）：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/shop-groups?keyword=` | **匿名**（注册页组下拉） |
 * | GET | `/api/admin/shop-groups?keyword=` | 管理员（含停用） |
 * | POST | `/api/admin/shop-groups` | 管理员（新建） |
 * | PUT | `/api/admin/shop-groups/{groupId}` | 管理员（改名） |
 * | POST | `/api/admin/shop-groups/{groupId}/enable` `/disable` | 管理员（幂等） |
 *
 * 写入口一律 `hasRole('ADMIN')`：与 `AdminController` 同一条口径（这里要的恰恰是「只有管理员」，
 * 不是 `Roles.SHOP_OR_ADMIN`）。匿名读只多放行一条路径，见 `SecurityConfig` 的 `permitAll`
 * 与它旁边的注释——**全站匿名面从 3 条变 4 条，是契约 §29.3 明确要求的**（注册页要在未登录时选组）。
 *
 * 改组（`POST /api/admin/users/{userId}/group`）**不在这里**：它改的是用户行，
 * 落在 `AdminController`（与账号管理同一处），本控制器只管分组定义本身。
 */
@RestController
@RequestMapping("/api")
public class ShopGroupController {

    private final ShopGroupService shopGroupService;

    public ShopGroupController(ShopGroupService shopGroupService) {
        this.shopGroupService = shopGroupService;
    }

    /** 公开列表（匿名）：只出启用项，`{groupId, groupName}` 两个字段。 */
    @GetMapping("/shop-groups")
    public ApiResponse<List<ShopGroupDtos.ShopGroupPublicView>> publicList(
            @RequestParam(name = "keyword", required = false) String keyword) {
        return ApiResponse.ok(shopGroupService.listEnabled(keyword));
    }

    @GetMapping("/admin/shop-groups")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<List<ShopGroupDtos.ShopGroupView>> adminList(
            @RequestParam(name = "keyword", required = false) String keyword) {
        return ApiResponse.ok(shopGroupService.listAll(keyword));
    }

    @PostMapping("/admin/shop-groups")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<ShopGroupDtos.ShopGroupView> create(
            @RequestBody ShopGroupDtos.SaveShopGroupRequest request) {
        return ApiResponse.ok(shopGroupService.create(request));
    }

    @PutMapping("/admin/shop-groups/{groupId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<ShopGroupDtos.ShopGroupView> rename(
            @PathVariable String groupId,
            @RequestBody ShopGroupDtos.SaveShopGroupRequest request) {
        return ApiResponse.ok(shopGroupService.rename(groupId, request));
    }

    @PostMapping("/admin/shop-groups/{groupId}/enable")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<ShopGroupDtos.ShopGroupView> enable(@PathVariable String groupId) {
        return ApiResponse.ok(shopGroupService.enable(groupId));
    }

    @PostMapping("/admin/shop-groups/{groupId}/disable")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<ShopGroupDtos.ShopGroupView> disable(@PathVariable String groupId) {
        return ApiResponse.ok(shopGroupService.disable(groupId));
    }
}
